package org.openplayer.android.cast

import android.content.Context
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.media3.common.PlaybackException
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import androidx.mediarouter.media.MediaRouterParams
import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.database.ServerConfigRepository
import org.openplayer.core.model.PlaybackStateSnapshot
import org.openplayer.core.model.RepeatMode
import org.openplayer.core.playback.CastBridge
import org.openplayer.core.playback.CastConnectionState
import org.openplayer.core.playback.CastControllerDelegate
import org.openplayer.core.playback.CastDevice
import org.openplayer.core.playback.CastDeviceType
import org.openplayer.core.playback.CastStreamResolver
import org.openplayer.core.playback.LocalAudioSuppressionReason
import org.openplayer.core.playback.PlaybackEngineStatus
import org.openplayer.core.playback.PlaybackQueueController
import org.openplayer.core.provider.jellyfin.JellyfinMusicProvider
import org.openplayer.core.provider.navidrome.NavidromeMusicProvider
import org.openplayer.core.provider.resolveProvider

/**
 * Manages Chromecast / Nest speaker discovery and remote queue playback on Android mobile,
 * bridging Google Cast SDK & AndroidX MediaRouter to KMP [CastBridge] and [PlaybackQueueController].
 */
object AndroidCastManager : CastControllerDelegate {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val jellyfinProvider = JellyfinMusicProvider()
    private val navidromeProvider = NavidromeMusicProvider()

    private var isInitialized = false
    private var appContext: Context? = null
    private var castContext: CastContext? = null
    private var mediaRouter: MediaRouter? = null
    private var routeSelector: MediaRouteSelector? = null

    private val routeById = linkedMapOf<String, MediaRouter.RouteInfo>()
    private var isActiveDiscovery = false

    private var activeSession: CastSession? = null
    private var sessionObservationJob: Job? = null
    private var isApplyingRemoteState = false
    private var pendingTransferToLocal = false

    private var lastLoadedTrackId: String? = null
    private var lastLoadedQueueItemId: String? = null
    private var lastLoadedWindowQueueIds: List<String> = emptyList()
    private var lastSentIsPlaying: Boolean? = null
    private var lastSentRepeatMode: RepeatMode? = null
    private var lastHandledSeekSeq: Long = 0L
    private var retriedFallbackForQueueItemId: String? = null
    private val castItemIdByQueueItemId = mutableMapOf<String, Int>()

    private val mediaRouterCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) {
            publishAvailableDevices()
        }

        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) {
            publishAvailableDevices()
        }

        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) {
            publishAvailableDevices()
        }

        override fun onRouteSelected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
            publishAvailableDevices()
        }

        override fun onRouteUnselected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) {
            publishAvailableDevices()
            val conn = CastBridge.state.value.connectionState
            if (conn == CastConnectionState.CONNECTING && activeSession == null) {
                CastBridge.updateState {
                    it.copy(connectionState = CastConnectionState.DISCONNECTED, isBuffering = false)
                }
            }
        }
    }

    private val castDeviceListener = object : Cast.Listener() {
        override fun onVolumeChanged() {
            val session = activeSession ?: return
            CastBridge.updateState {
                it.copy(
                    volume = session.volume.toFloat().coerceIn(0f, 1f),
                    isMuted = session.isMute
                )
            }
        }
    }

    private val progressListener = RemoteMediaClient.ProgressListener { progressMs, _ ->
        val client = activeSession?.remoteMediaClient ?: return@ProgressListener
        val status = client.mediaStatus ?: return@ProgressListener
        if (status.playerState == MediaStatus.PLAYER_STATE_PLAYING) {
            val item = status.getQueueItemById(status.currentItemId)
            val customData = item?.customData
            val remoteQueueItemId = customData?.optString("queueItemId")?.takeIf { it.isNotBlank() }
            val remoteTrackId = customData?.optString("trackId")?.takeIf { it.isNotBlank() }
                ?: item?.media?.metadata?.getString(KEY_TRACK_ID)
            isApplyingRemoteState = true
            try {
                PlaybackQueueController.shared.syncRemotePlaybackState(
                    queueItemId = remoteQueueItemId,
                    trackId = remoteTrackId,
                    positionMs = progressMs.coerceAtLeast(0L),
                    isPlaying = true
                )
            } finally {
                isApplyingRemoteState = false
            }
        }
    }

    private val remoteMediaClientCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val session = activeSession ?: return
            val client = session.remoteMediaClient ?: return
            val status = client.mediaStatus ?: return
            handleRemoteStatusUpdated(client, status)
        }

        override fun onQueueStatusUpdated() {
            val session = activeSession ?: return
            val client = session.remoteMediaClient ?: return
            val status = client.mediaStatus ?: return
            updateCastQueueMapping(status)
        }

        override fun onMetadataUpdated() {
            publishAvailableDevices()
        }
    }

    private val sessionManagerListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) {
            CastBridge.updateState {
                it.copy(
                    connectionState = CastConnectionState.CONNECTING,
                    errorMessage = null
                )
            }
        }

        override fun onSessionStarted(session: CastSession, sessionId: String) {
            attachSession(session, isResume = false)
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) {
            detachSession(transferToLocal = false, clearPosition = false)
            CastBridge.updateState {
                it.copy(
                    connectionState = CastConnectionState.DISCONNECTED,
                    activeDevice = null,
                    isBuffering = false,
                    errorMessage = "Could not connect to Cast speaker (code $error). Verify both devices are on the same Wi-Fi network."
                )
            }
        }

        override fun onSessionEnding(session: CastSession) {
            CastBridge.updateState {
                it.copy(connectionState = CastConnectionState.DISCONNECTING)
            }
        }

        override fun onSessionEnded(session: CastSession, error: Int) {
            val shouldTransfer = pendingTransferToLocal
            pendingTransferToLocal = false
            detachSession(transferToLocal = shouldTransfer, clearPosition = true)
            if (error != 0) {
                CastBridge.updateState {
                    it.copy(
                        errorMessage = "Cast session ended unexpectedly (code $error)."
                    )
                }
            }
        }

        override fun onSessionResuming(session: CastSession, sessionId: String) {
            CastBridge.updateState {
                it.copy(connectionState = CastConnectionState.CONNECTING, errorMessage = null)
            }
        }

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            attachSession(session, isResume = true)
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            detachSession(transferToLocal = false, clearPosition = false)
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) {
            CastBridge.updateState {
                it.copy(connectionState = CastConnectionState.CONNECTING, isBuffering = true)
            }
        }
    }

    fun setup(context: Context) {
        if (isInitialized) return
        isInitialized = true
        val appCtx = context.applicationContext
        this.appContext = appCtx
        CastBridge.registerDelegate(this)

        val executor = ContextCompat.getMainExecutor(appCtx)
        runCatching {
            CastContext.getSharedInstance(appCtx, executor)
                .addOnSuccessListener { ctx ->
                    onCastContextReady(appCtx, ctx)
                }
                .addOnFailureListener { err ->
                    android.util.Log.w("AndroidCastManager", "Google Cast unavailable on this device: ${err.message}")
                    CastBridge.updateState { it.copy(isSupported = false) }
                }
        }.onFailure { err ->
            android.util.Log.w("AndroidCastManager", "Failed to initialize CastContext: ${err.message}")
            CastBridge.updateState { it.copy(isSupported = false) }
        }
    }

    private fun onCastContextReady(appCtx: Context, ctx: CastContext) {
        castContext = ctx
        val router = MediaRouter.getInstance(appCtx)
        mediaRouter = router
        runCatching {
            router.setRouterParams(
                MediaRouterParams.Builder()
                    .setOutputSwitcherEnabled(true)
                    .setTransferToLocalEnabled(true)
                    .build()
            )
        }

        routeSelector = ctx.mergedSelector
        registerRouterCallback(activeScan = false)
        ctx.sessionManager.addSessionManagerListener(sessionManagerListener, CastSession::class.java)

        CastBridge.updateState {
            it.copy(isSupported = true, usesNativePicker = false)
        }
        publishAvailableDevices()

        val existing = ctx.sessionManager.currentCastSession
        if (existing != null && existing.isConnected) {
            attachSession(existing, isResume = true)
        }
    }

    private fun registerRouterCallback(activeScan: Boolean) {
        val router = mediaRouter ?: return
        val selector = routeSelector ?: return
        router.removeCallback(mediaRouterCallback)
        val flags = if (activeScan) {
            MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY or MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
        } else {
            MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY
        }
        router.addCallback(selector, mediaRouterCallback, flags)
    }

    override fun refreshDevices() {
        scope.launch {
            registerRouterCallback(activeScan = true)
            publishAvailableDevices()
        }
    }

    override fun setDiscoveryActive(active: Boolean) {
        if (isActiveDiscovery == active) return
        isActiveDiscovery = active
        scope.launch {
            registerRouterCallback(activeScan = active)
            publishAvailableDevices()
        }
    }

    override fun selectDevice(deviceId: String) {
        scope.launch {
            val queue = PlaybackQueueController.shared
            if (queue.isLocalAudioSuppressedFor(LocalAudioSuppressionReason.JAM_GUEST)) {
                CastBridge.updateState {
                    it.copy(errorMessage = "Leave Party Jam to cast to a speaker.")
                }
                return@launch
            }
            val serverConfig = ServerConfigRepository.shared.activeConfig.value
            val qualityConfig = DualTierCacheManager.shared.qualityConfig.value
            if (qualityConfig.offlineOnlyMode || !CastStreamResolver.isCastSupportedServer(serverConfig)) {
                CastBridge.updateState {
                    it.copy(errorMessage = "Casting requires a live connection to your Jellyfin or Navidrome server.")
                }
                return@launch
            }

            val router = mediaRouter ?: return@launch
            val route = routeById[deviceId] ?: router.routes.firstOrNull { it.id == deviceId }
            if (route == null) {
                CastBridge.updateState {
                    it.copy(errorMessage = "Selected speaker is no longer available. Refresh and try again.")
                }
                publishAvailableDevices()
                return@launch
            }

            if (activeSession?.castDevice?.deviceId != null && route.isSelected) {
                return@launch
            }

            CastBridge.updateState {
                it.copy(connectionState = CastConnectionState.CONNECTING, errorMessage = null)
            }
            router.selectRoute(route)
        }
    }

    override fun disconnect(transferToLocal: Boolean) {
        scope.launch {
            pendingTransferToLocal = transferToLocal
            val ctx = castContext
            val router = mediaRouter
            if (ctx?.sessionManager?.currentCastSession != null) {
                ctx.sessionManager.endCurrentSession(true)
            } else {
                detachSession(transferToLocal = transferToLocal, clearPosition = true)
            }
            if (router != null && !router.selectedRoute.isDefault) {
                router.unselect(MediaRouter.UNSELECT_REASON_STOPPED)
            }
        }
    }

    override fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        scope.launch {
            runCatching {
                activeSession?.volume = clamped.toDouble()
            }
            CastBridge.updateState { it.copy(volume = clamped) }
        }
    }

    override fun setMuted(muted: Boolean) {
        scope.launch {
            runCatching {
                activeSession?.isMute = muted
            }
            CastBridge.updateState { it.copy(isMuted = muted) }
        }
    }

    override fun clearError() {
        CastBridge.updateState { it.copy(errorMessage = null) }
    }

    private fun publishAvailableDevices() {
        val router = mediaRouter ?: return
        val selector = routeSelector ?: return
        val selectedRouteId = router.selectedRoute.id

        routeById.clear()
        val devices = router.routes
            .filter { route -> !route.isDefault && route.isEnabled && route.matchesSelector(selector) }
            .sortedWith(compareByDescending<MediaRouter.RouteInfo> { it.id == selectedRouteId }.thenBy { it.name.lowercase() })
            .map { route ->
                routeById[route.id] = route
                CastDevice(
                    id = route.id,
                    name = route.name.ifBlank { "Cast Speaker" },
                    description = route.description.orEmpty(),
                    type = classifyRouteType(route),
                    isSelected = route.id == selectedRouteId
                )
            }

        val currentActive = activeSession?.let { buildActiveDevice(it) }
        CastBridge.updateState { prev ->
            prev.copy(
                isSupported = true,
                availableDevices = devices,
                activeDevice = currentActive ?: if (prev.connectionState == CastConnectionState.CONNECTED) prev.activeDevice else null
            )
        }
    }

    private fun classifyRouteType(route: MediaRouter.RouteInfo): CastDeviceType {
        val desc = route.description.orEmpty()
        return when {
            route.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_TV -> CastDeviceType.CHROMECAST_TV
            desc.contains("group", ignoreCase = true) -> CastDeviceType.CHROMECAST_GROUP
            else -> CastDeviceType.CHROMECAST_SPEAKER
        }
    }

    private fun buildActiveDevice(session: CastSession): CastDevice? {
        val selectedRoute = mediaRouter?.selectedRoute?.takeIf { !it.isDefault }
        val gmsDevice = session.castDevice
        val name = gmsDevice?.friendlyName?.takeIf { it.isNotBlank() }
            ?: selectedRoute?.name?.takeIf { it.isNotBlank() }
            ?: return null
        val type = when {
            selectedRoute != null -> classifyRouteType(selectedRoute)
            gmsDevice?.hasCapability(com.google.android.gms.cast.CastDevice.CAPABILITY_VIDEO_OUT) == true &&
                gmsDevice.hasCapability(com.google.android.gms.cast.CastDevice.CAPABILITY_AUDIO_OUT) -> CastDeviceType.CHROMECAST_TV
            else -> CastDeviceType.CHROMECAST_SPEAKER
        }
        return CastDevice(
            id = selectedRoute?.id ?: gmsDevice?.deviceId ?: name,
            name = name,
            description = gmsDevice?.modelName ?: selectedRoute?.description.orEmpty(),
            type = type,
            isSelected = true
        )
    }

    private fun attachSession(session: CastSession, isResume: Boolean) {
        val prev = activeSession
        if (prev != null && prev !== session) {
            runCatching { prev.removeCastListener(castDeviceListener) }
            runCatching { prev.remoteMediaClient?.unregisterCallback(remoteMediaClientCallback) }
            runCatching { prev.remoteMediaClient?.removeProgressListener(progressListener) }
        }
        activeSession = session
        retriedFallbackForQueueItemId = null
        castItemIdByQueueItemId.clear()

        val queue = PlaybackQueueController.shared
        queue.setLocalAudioSuppressionReason(LocalAudioSuppressionReason.REMOTE_CAST, true)

        runCatching { session.addCastListener(castDeviceListener) }
        val remoteClient = session.remoteMediaClient
        remoteClient?.registerCallback(remoteMediaClientCallback)
        remoteClient?.addProgressListener(progressListener, 500L)

        PlaybackEngineStatus.positionProvider = {
            val pos = activeSession?.remoteMediaClient?.approximateStreamPosition
            if (pos != null && pos >= 0L) pos else queue.state.value.positionMs
        }

        val activeDev = buildActiveDevice(session)
        CastBridge.updateState {
            it.copy(
                isSupported = true,
                connectionState = CastConnectionState.CONNECTED,
                activeDevice = activeDev,
                volume = runCatching { session.volume.toFloat().coerceIn(0f, 1f) }.getOrDefault(0.5f),
                isMuted = runCatching { session.isMute }.getOrDefault(false),
                isBuffering = false,
                errorMessage = null
            )
        }
        publishAvailableDevices()

        lastHandledSeekSeq = queue.seekRequest.value?.seq ?: 0L
        lastLoadedTrackId = null
        lastLoadedQueueItemId = null
        lastLoadedWindowQueueIds = emptyList()
        lastSentIsPlaying = null
        lastSentRepeatMode = null

        val currentSnapshot = queue.state.value
        val remoteHasActiveMedia = isResume && remoteClient?.hasMediaSession() == true
        if (!remoteHasActiveMedia && currentSnapshot.currentTrack != null) {
            loadQueueWindowToCast(currentSnapshot, forceFallbackMp3 = false)
        } else if (remoteHasActiveMedia) {
            remoteClient?.mediaStatus?.let { status ->
                handleRemoteStatusUpdated(remoteClient, status)
            }
        }

        sessionObservationJob?.cancel()
        sessionObservationJob = scope.launch {
            launch {
                queue.state.collectLatest { snapshot ->
                    if (!isApplyingRemoteState && activeSession === session) {
                        handleLocalQueueStateChange(snapshot)
                    }
                }
            }
            launch {
                queue.seekRequest.collect { req ->
                    if (req == null || req.seq <= lastHandledSeekSeq) return@collect
                    lastHandledSeekSeq = req.seq
                    if (isApplyingRemoteState || activeSession !== session) return@collect
                    val client = session.remoteMediaClient ?: return@collect
                    if (req.trackId != null && req.trackId == queue.state.value.currentTrack?.id) {
                        client.seek(MediaSeekOptions.Builder().setPosition(req.positionMs.coerceAtLeast(0L)).build())
                    }
                }
            }
        }
    }

    private fun detachSession(transferToLocal: Boolean, clearPosition: Boolean) {
        val queue = PlaybackQueueController.shared
        val finalPos = activeSession?.remoteMediaClient?.approximateStreamPosition
            ?.takeIf { it > 0L }
            ?: queue.state.value.positionMs

        sessionObservationJob?.cancel()
        sessionObservationJob = null

        activeSession?.let { session ->
            runCatching { session.removeCastListener(castDeviceListener) }
            runCatching { session.remoteMediaClient?.unregisterCallback(remoteMediaClientCallback) }
            runCatching { session.remoteMediaClient?.removeProgressListener(progressListener) }
        }
        activeSession = null
        lastLoadedTrackId = null
        lastLoadedQueueItemId = null
        lastLoadedWindowQueueIds = emptyList()
        lastSentIsPlaying = null
        lastSentRepeatMode = null
        retriedFallbackForQueueItemId = null
        castItemIdByQueueItemId.clear()

        if (clearPosition && queue.state.value.currentTrack != null) {
            if (transferToLocal) {
                queue.play(finalPos)
            } else {
                queue.pause(finalPos)
            }
        }
        queue.setLocalAudioSuppressionReason(LocalAudioSuppressionReason.REMOTE_CAST, false)

        CastBridge.updateState { prev ->
            prev.copy(
                connectionState = CastConnectionState.DISCONNECTED,
                activeDevice = null,
                isBuffering = false
            )
        }
        publishAvailableDevices()
    }

    private fun handleLocalQueueStateChange(snapshot: PlaybackStateSnapshot) {
        val client = activeSession?.remoteMediaClient ?: return
        val track = snapshot.currentTrack
        if (track == null) {
            if (lastLoadedTrackId != null) {
                lastLoadedTrackId = null
                lastLoadedQueueItemId = null
                lastLoadedWindowQueueIds = emptyList()
                client.stop()
            }
            return
        }

        val targetQueueItemId = snapshot.currentItem?.queueItemId
        if (targetQueueItemId != lastLoadedQueueItemId || track.id != lastLoadedTrackId) {
            val mappedCastItemId = targetQueueItemId?.let { castItemIdByQueueItemId[it] }
            val (windowItems, _) = CastStreamResolver.buildCastQueueWindow(snapshot)
            val windowIds = windowItems.map { it.queueItemId }
            if (mappedCastItemId != null && windowIds == lastLoadedWindowQueueIds) {
                lastLoadedQueueItemId = targetQueueItemId
                lastLoadedTrackId = track.id
                lastSentIsPlaying = snapshot.isPlaying
                CastBridge.updateState { it.copy(isBuffering = true, errorMessage = null) }
                client.queueJumpToItem(mappedCastItemId, snapshot.positionMs.coerceAtLeast(0L), null)
                    .setResultCallback { result ->
                        if (result.status.isSuccess && !snapshot.isPlaying) {
                            client.pause()
                        }
                    }
            } else {
                loadQueueWindowToCast(snapshot, forceFallbackMp3 = false)
            }
            return
        }

        if (lastSentIsPlaying != snapshot.isPlaying) {
            lastSentIsPlaying = snapshot.isPlaying
            if (snapshot.isPlaying) {
                client.play()
            } else {
                client.pause()
            }
        }

        if (lastSentRepeatMode != snapshot.repeatMode) {
            lastSentRepeatMode = snapshot.repeatMode
            client.queueSetRepeatMode(mapRepeatMode(snapshot.repeatMode), null)
        }
    }

    private fun loadQueueWindowToCast(snapshot: PlaybackStateSnapshot, forceFallbackMp3: Boolean) {
        val client = activeSession?.remoteMediaClient ?: return
        val serverConfig = ServerConfigRepository.shared.activeConfig.value
        val qualityConfig = DualTierCacheManager.shared.qualityConfig.value
        if (qualityConfig.offlineOnlyMode || serverConfig == null || !CastStreamResolver.isCastSupportedServer(serverConfig)) {
            CastBridge.updateState {
                it.copy(
                    isBuffering = false,
                    errorMessage = "Casting requires a live connection to your Jellyfin or Navidrome server."
                )
            }
            PlaybackQueueController.shared.pause()
            return
        }

        val provider = serverConfig.resolveProvider(jellyfinProvider, navidromeProvider)
        val (windowItems, startIndex) = CastStreamResolver.buildCastQueueWindow(snapshot)
        if (windowItems.isEmpty() || startIndex !in windowItems.indices) return

        val currentItem = windowItems[startIndex]
        val castQueueItems = windowItems.mapIndexedNotNull { idx, qItem ->
            val useFallback = forceFallbackMp3 && idx == startIndex
            val resolved = CastStreamResolver.resolveCastMedia(
                track = qItem.track,
                config = serverConfig,
                provider = provider,
                forceFallbackMp3 = useFallback
            ) ?: return@mapIndexedNotNull null

            val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
                putString(MediaMetadata.KEY_TITLE, qItem.track.title)
                if (qItem.track.artistName.isNotBlank()) {
                    putString(MediaMetadata.KEY_ARTIST, qItem.track.artistName)
                }
                if (qItem.track.albumTitle.isNotBlank()) {
                    putString(MediaMetadata.KEY_ALBUM_TITLE, qItem.track.albumTitle)
                }
                if (qItem.track.trackNumber > 0) {
                    putInt(MediaMetadata.KEY_TRACK_NUMBER, qItem.track.trackNumber)
                }
                putString(KEY_TRACK_ID, qItem.track.id)
                if (!resolved.artworkUrl.isNullOrBlank()) {
                    addImage(WebImage(Uri.parse(resolved.artworkUrl)))
                }
            }

            val mediaInfo = MediaInfo.Builder(resolved.streamUrl)
                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(resolved.contentType)
                .setStreamDuration(
                    qItem.track.durationMs.takeIf { it > 0L } ?: MediaInfo.UNKNOWN_DURATION
                )
                .setMetadata(metadata)
                .build()

            val customData = JSONObject().apply {
                put("queueItemId", qItem.queueItemId)
                put("trackId", qItem.track.id)
            }

            MediaQueueItem.Builder(mediaInfo)
                .setAutoplay(true)
                .setCustomData(customData)
                .build()
        }

        val adjustedStartIndex = castQueueItems.indexOfFirst {
            it.customData?.optString("queueItemId") == currentItem.queueItemId
        }
        if (castQueueItems.isEmpty() || adjustedStartIndex !in castQueueItems.indices) {
            CastBridge.updateState {
                it.copy(
                    isBuffering = false,
                    errorMessage = "This track cannot be streamed over Chromecast."
                )
            }
            PlaybackQueueController.shared.pause()
            return
        }

        lastLoadedTrackId = currentItem.track.id
        lastLoadedQueueItemId = currentItem.queueItemId
        lastLoadedWindowQueueIds = castQueueItems.mapNotNull { it.customData?.optString("queueItemId") }
        lastSentIsPlaying = snapshot.isPlaying
        lastSentRepeatMode = snapshot.repeatMode
        castItemIdByQueueItemId.clear()

        CastBridge.updateState { it.copy(isBuffering = true, errorMessage = null) }
        client.queueLoad(
            castQueueItems.toTypedArray(),
            adjustedStartIndex,
            mapRepeatMode(snapshot.repeatMode),
            snapshot.positionMs.coerceAtLeast(0L),
            null
        ).setResultCallback { result ->
            if (!result.status.isSuccess) {
                CastBridge.updateState {
                    it.copy(
                        isBuffering = false,
                        errorMessage = "Failed to load track on speaker (code ${result.status.statusCode})."
                    )
                }
            } else if (!snapshot.isPlaying) {
                client.pause()
            }
        }
    }

    private fun updateCastQueueMapping(status: MediaStatus) {
        val items = status.queueItems ?: return
        castItemIdByQueueItemId.clear()
        for (item in items) {
            val qId = item.customData?.optString("queueItemId")?.takeIf { it.isNotBlank() } ?: continue
            castItemIdByQueueItemId[qId] = item.itemId
        }
    }

    private fun handleRemoteStatusUpdated(client: RemoteMediaClient, status: MediaStatus) {
        updateCastQueueMapping(status)

        val playerState = status.playerState
        val isBuffering = playerState == MediaStatus.PLAYER_STATE_BUFFERING ||
            playerState == MediaStatus.PLAYER_STATE_LOADING
        CastBridge.updateState { it.copy(isBuffering = isBuffering) }

        val currentItem = status.getQueueItemById(status.currentItemId)
        val customData = currentItem?.customData
        val remoteQueueItemId = customData?.optString("queueItemId")?.takeIf { it.isNotBlank() }
        val remoteTrackId = customData?.optString("trackId")?.takeIf { it.isNotBlank() }
            ?: currentItem?.media?.metadata?.getString(KEY_TRACK_ID)

        if (playerState == MediaStatus.PLAYER_STATE_IDLE && status.idleReason == MediaStatus.IDLE_REASON_ERROR) {
            val queueSnapshot = PlaybackQueueController.shared.state.value
            val currentQId = remoteQueueItemId ?: queueSnapshot.currentItem?.queueItemId
            if (currentQId != null && retriedFallbackForQueueItemId != currentQId && queueSnapshot.currentTrack != null) {
                retriedFallbackForQueueItemId = currentQId
                android.util.Log.w("AndroidCastManager", "Receiver reported IDLE_REASON_ERROR; retrying with MP3 transcode fallback.")
                loadQueueWindowToCast(queueSnapshot, forceFallbackMp3 = true)
                return
            }
            val msg = "Speaker couldn't play this track. Make sure your speaker can reach your server over HTTP or trusted HTTPS."
            isApplyingRemoteState = true
            try {
                PlaybackQueueController.shared.reportPlaybackError(msg)
            } finally {
                isApplyingRemoteState = false
            }
            CastBridge.updateState { it.copy(isBuffering = false, errorMessage = msg) }
            PlaybackEngineStatus.update {
                it.copy(
                    isPreparing = false,
                    isPrepared = false,
                    errorMessage = "${PlaybackException.ERROR_CODE_IO_UNSPECIFIED}: $msg"
                )
            }
            return
        }

        val queue = PlaybackQueueController.shared
        val currentSnapshot = queue.state.value

        if (playerState == MediaStatus.PLAYER_STATE_IDLE && status.idleReason == MediaStatus.IDLE_REASON_FINISHED) {
            // Check if the local queue actually has more tracks beyond the Cast window.
            val nextIdx = currentSnapshot.currentIndex + 1
            if (nextIdx in currentSnapshot.queue.indices) {
                isApplyingRemoteState = true
                try {
                    queue.skipToQueueIndex(nextIdx)
                } finally {
                    isApplyingRemoteState = false
                }
                loadQueueWindowToCast(queue.state.value, forceFallbackMp3 = false)
                return
            } else {
                isApplyingRemoteState = true
                try {
                    lastSentIsPlaying = false
                    queue.syncRemotePlaybackState(
                        queueItemId = currentSnapshot.currentItem?.queueItemId,
                        trackId = currentSnapshot.currentTrack?.id,
                        positionMs = currentSnapshot.currentTrack?.durationMs ?: currentSnapshot.positionMs,
                        isPlaying = false
                    )
                } finally {
                    isApplyingRemoteState = false
                }
                return
            }
        }

        val remoteIsPlaying = when (playerState) {
            MediaStatus.PLAYER_STATE_PLAYING -> true
            MediaStatus.PLAYER_STATE_PAUSED -> false
            else -> currentSnapshot.isPlaying
        }

        val remotePosMs = client.approximateStreamPosition.coerceAtLeast(0L)
        isApplyingRemoteState = true
        try {
            if (!remoteTrackId.isNullOrBlank()) {
                lastLoadedTrackId = remoteTrackId
            }
            if (!remoteQueueItemId.isNullOrBlank()) {
                lastLoadedQueueItemId = remoteQueueItemId
            }
            lastSentIsPlaying = remoteIsPlaying
            queue.syncRemotePlaybackState(
                queueItemId = remoteQueueItemId,
                trackId = remoteTrackId,
                positionMs = remotePosMs,
                isPlaying = remoteIsPlaying
            )
            PlaybackEngineStatus.update {
                it.copy(
                    trackId = queue.state.value.currentTrack?.id,
                    isPreparing = isBuffering,
                    isPrepared = !isBuffering,
                    errorMessage = null
                )
            }
        } finally {
            isApplyingRemoteState = false
        }
    }

    private fun mapRepeatMode(mode: RepeatMode): Int = when (mode) {
        RepeatMode.OFF -> MediaStatus.REPEAT_MODE_REPEAT_OFF
        RepeatMode.REPEAT_ALL -> MediaStatus.REPEAT_MODE_REPEAT_ALL
        RepeatMode.REPEAT_ONE -> MediaStatus.REPEAT_MODE_REPEAT_SINGLE
    }

    private const val KEY_TRACK_ID = "org.openplayer.cast.TRACK_ID"
}
