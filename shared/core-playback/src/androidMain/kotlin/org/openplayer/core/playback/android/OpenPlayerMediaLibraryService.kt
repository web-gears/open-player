package org.openplayer.core.playback.android

import android.app.PendingIntent
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.extractor.mp3.Mp3Extractor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.openplayer.core.billing.AndroidPlayBillingBridge
import org.openplayer.core.playback.CastBridge
import org.openplayer.core.playback.PlaybackEngineStatus
import org.openplayer.core.playback.PlaybackQueueController
import org.openplayer.core.playback.R
import org.openplayer.core.playback.TrackTapOutcome
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.database.AndroidCatalogStorage
import org.openplayer.core.database.OpenPlayerCatalogRepository
import org.openplayer.core.database.ServerConfigRepository
import org.openplayer.core.model.*
import org.openplayer.core.provider.DemoMusicProvider
import org.openplayer.core.provider.ServerConnectionConfig
import org.openplayer.core.provider.isDemo
import org.openplayer.core.provider.jellyfin.JellyfinMusicProvider
import org.openplayer.core.provider.navidrome.NavidromeMusicProvider
import org.openplayer.core.provider.resolveProvider
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.File

/**
 * Shared Android Media3 `MediaLibraryService` powering:
 * 1. **Android Automotive OS (AAOS)** native car media center (`:app-automotive`)
 * 2. **Android Auto** phone projection (`:app-android`)
 * 3. **Android Phone/Tablet** background playback & system media notification (`:app-android`)
 *
 * Implements Google's Android for Cars "Design for Driving" guidelines (https://developers.google.com/cars/design):
 * - Exactly 4 top-level browse tabs (AAOS maximum limit)
 * - CONTENT_STYLE_BROWSABLE_HINT & CONTENT_STYLE_PLAYABLE_HINT (Grid vs List hints)
 * - ERROR_RESOLUTION_ACTION_INTENT + ERROR_RESOLUTION_ACTION_LABEL when unauthenticated
 * - Distraction-optimized hierarchy
 * - ContentProvider backed local content:// artwork URIs compliant with Android for Cars sandbox guidelines
 */
open class OpenPlayerMediaLibraryService : MediaLibraryService() {

    internal enum class AutoAddPlayAction {
        ALLOW,
        SUPPRESS_KEEP_PAUSED,
        SUPPRESS_KEEP_PLAYING
    }

    internal class AutoAddPreservationState(
        private val clockMs: () -> Long = { System.currentTimeMillis() },
        private val windowMs: Long = 1_500L
    ) {
        @Volatile private var preservedTrackId: String? = null
        @Volatile private var preservedWasPlaying: Boolean = false
        @Volatile private var suppressPlayAttempt: Boolean = true
        @Volatile private var armedAtMs: Long = 0L

        fun arm(preservedTrackId: String, wasPlaying: Boolean, suppressPlay: Boolean = true) {
            this.preservedTrackId = preservedTrackId
            this.preservedWasPlaying = wasPlaying
            this.suppressPlayAttempt = suppressPlay
            this.armedAtMs = clockMs()
        }

        fun clear() {
            preservedTrackId = null
            suppressPlayAttempt = false
            armedAtMs = 0L
        }

        fun isActive(): Boolean {
            val id = preservedTrackId ?: return false
            if (id.isBlank()) return false
            if (clockMs() - armedAtMs > windowMs) {
                clear()
                return false
            }
            return true
        }

        fun shouldSuppressSetMediaItems(mediaIds: List<String>): Boolean {
            if (!isActive()) return false
            return mediaIds.size == 1 && mediaIds.first() == preservedTrackId
        }

        fun consumeOnPlayAttempt(): AutoAddPlayAction {
            if (!isActive()) return AutoAddPlayAction.ALLOW
            if (!suppressPlayAttempt) {
                clear()
                return AutoAddPlayAction.ALLOW
            }
            val wasPlaying = preservedWasPlaying
            clear()
            return if (wasPlaying) {
                AutoAddPlayAction.SUPPRESS_KEEP_PLAYING
            } else {
                AutoAddPlayAction.SUPPRESS_KEEP_PAUSED
            }
        }
    }

    private var player: ExoPlayer? = null
    private var secondaryPlayer: ExoPlayer? = null
    private var remoteCastPlayer: RemoteCastMedia3Player? = null
    private var activeQueuePlayer: QueueDrivenPlayer? = null
    private var engine: PlaybackEngine? = null
    private var engineScope: CoroutineScope? = null
    private var mediaLibrarySession: MediaLibrarySession? = null
    private var delayedPeriodicSyncJob: Job? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val autoAddPreservation = AutoAddPreservationState()
    private val browsedCollectionNodeIds = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    )
    private val jellyfinProvider = JellyfinMusicProvider()
    private val navidromeProvider = NavidromeMusicProvider()

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()

        AndroidCatalogStorage.setup(this)
        AndroidPlaybackStorage.setup(this)
        AndroidPlayBillingBridge.setup(this)
        runCatching {
            startService(Intent(this, OpenPlayerMediaLibraryService::class.java))
        }

        // On Android Automotive OS / Car Media Center, ensure a playable demo catalog is immediately available
        // out-of-the-box so reviewers and users without existing server credentials can immediately load and play audio,
        // fully complying with Google Play Android Automotive OS audio app quality guidelines (CAR-I1, CAR-I2).
        if (!ServerConfigRepository.shared.isConfigured) {
            ServerConfigRepository.shared.setServerConfig(DemoMusicProvider.demoServerConfig)
        }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val baseHttpFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setUserAgent("OpenPlayer/1.0 (Android Automotive)")
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
            .setAllowCrossProtocolRedirects(true)

        val audioTrackProvider = androidx.media3.exoplayer.audio.DefaultAudioSink.AudioTrackProvider { config, attributes, audioSessionId ->
            val safeSessionId = if (audioSessionId < 0) android.media.AudioManager.AUDIO_SESSION_ID_GENERATE else audioSessionId
            androidx.media3.exoplayer.audio.DefaultAudioTrackProvider().getAudioTrack(config, attributes, safeSessionId)
        }

        val renderersFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): androidx.media3.exoplayer.audio.AudioSink {
                return androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioTrackProvider(audioTrackProvider)
                    .build()
            }
        }

        val extractorsFactory = androidx.media3.extractor.DefaultExtractorsFactory()
            .setMp4ExtractorFlags(androidx.media3.extractor.mp4.Mp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)
            .setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)

        fun buildDeckExoPlayer(handleAudioFocus: Boolean, deviceIdSuffix: String): ExoPlayer {
            val deckHttpDataSourceFactory = androidx.media3.datasource.DataSource.Factory {
                val dataSource = baseHttpFactory.createDataSource()
                val config = ServerConfigRepository.shared.activeConfig.value
                if (config != null && config.providerType == ServerType.JELLYFIN) {
                    val effectiveDeviceId = "${config.deviceId}$deviceIdSuffix"
                    val auth = "MediaBrowser Client=\"OpenPlayer\", Device=\"${config.deviceName}\", DeviceId=\"$effectiveDeviceId\", Version=\"1.0.0\", Token=\"${config.accessToken}\""
                    dataSource.setRequestProperty("Authorization", auth)
                    dataSource.setRequestProperty("X-Emby-Authorization", auth)
                    dataSource.setRequestProperty("X-Emby-Token", config.accessToken)
                }
                dataSource
            }
            val deckDataSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(this, deckHttpDataSourceFactory)
            return ExoPlayer.Builder(this, renderersFactory)
                .setAudioAttributes(audioAttributes, handleAudioFocus)
                .setHandleAudioBecomingNoisy(handleAudioFocus)
                .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(deckDataSourceFactory, extractorsFactory))
                .build()
        }

        val exoPlayer = buildDeckExoPlayer(handleAudioFocus = true, deviceIdSuffix = "")
        val standbyExoPlayer = buildDeckExoPlayer(handleAudioFocus = false, deviceIdSuffix = "-deck2")
        player = exoPlayer
        secondaryPlayer = standbyExoPlayer

        val unified = runCatching {
            packageManager
                .getServiceInfo(ComponentName(this, javaClass), PackageManager.GET_META_DATA)
                .metaData
                ?.getBoolean(META_UNIFIED_QUEUE_ENGINE, true) ?: true
        }.getOrDefault(true)

        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        this.engineScope = scope

        val sessionPlayer: Player = if (unified) {
            val queue = PlaybackQueueController.shared
            lateinit var createdEngine: PlaybackEngine
            createdEngine = PlaybackEngine(
                context = this,
                initialPlayer = exoPlayer,
                standbyPlayer = standbyExoPlayer,
                audioAttributes = audioAttributes,
                scope = scope,
                queue = queue,
                onActivePlayerSwapped = { swappedActive ->
                    val previousActive = player
                    player = swappedActive
                    if (previousActive != null && previousActive !== swappedActive) {
                        secondaryPlayer = previousActive
                    }
                    if (remoteCastPlayer == null) {
                        val queuePlayer = QueueDrivenPlayer(swappedActive, queue, autoAddPreservation, createdEngine)
                        activeQueuePlayer = queuePlayer
                        mediaLibrarySession?.setPlayer(queuePlayer)
                    }
                }
            ).also { it.start() }
            engine = createdEngine
            scope.launch {
                combine(CastBridge.state, queue.state) { castState, _ ->
                    castState
                }.collect { castState ->
                    val shouldUseRemote = castState.isConnected && !castState.usesNativePicker
                    if (shouldUseRemote) {
                        activeQueuePlayer = null
                        val activeRemote = remoteCastPlayer ?: RemoteCastMedia3Player(
                            context = this@OpenPlayerMediaLibraryService,
                            looper = Looper.getMainLooper(),
                            queue = queue
                        ).also { remote ->
                            remoteCastPlayer = remote
                            mediaLibrarySession?.setPlayer(remote)
                        }
                        activeRemote.notifyStateChanged()
                    } else if (remoteCastPlayer != null) {
                        remoteCastPlayer = null
                        val activeLocal = player ?: exoPlayer
                        val queuePlayer = QueueDrivenPlayer(activeLocal, queue, autoAddPreservation, createdEngine)
                        activeQueuePlayer = queuePlayer
                        mediaLibrarySession?.setPlayer(queuePlayer)
                    }
                }
            }
            QueueDrivenPlayer(exoPlayer, queue, autoAddPreservation, createdEngine).also {
                activeQueuePlayer = it
            }
        } else {
            exoPlayer
        }

        val initialLayout = buildCustomLayout()
        mediaLibrarySession = MediaLibrarySession.Builder(this, sessionPlayer, LibrarySessionCallback())
            .setSessionActivity(buildSignInPendingIntent())
            .setCustomLayout(initialLayout)
            .setMediaButtonPreferences(initialLayout)
            .build()

        scope.launch {
            var lastTrackId: String? = null
            var lastFav: Boolean? = null
            var lastShuffle: Boolean? = null
            var lastRepeatMode: RepeatMode? = null
            PlaybackQueueController.shared.state.collect { state ->
                val track = state.currentTrack
                if (
                    track?.id != lastTrackId ||
                    track?.isFavorite != lastFav ||
                    state.shuffleEnabled != lastShuffle ||
                    state.repeatMode != lastRepeatMode
                ) {
                    val shuffleChanged = lastShuffle != null && state.shuffleEnabled != lastShuffle
                    val repeatChanged = lastRepeatMode != null && state.repeatMode != lastRepeatMode
                    lastTrackId = track?.id
                    lastFav = track?.isFavorite
                    lastShuffle = state.shuffleEnabled
                    lastRepeatMode = state.repeatMode
                    updateCustomLayout()
                    if (shuffleChanged || repeatChanged) {
                        activeQueuePlayer?.notifyQueueModesChanged(
                            repeatChanged = repeatChanged,
                            shuffleChanged = shuffleChanged
                        )
                    }
                }
            }
        }

        scope.launch {
            PlaybackQueueController.shared.activeJamState.collect {
                mediaLibrarySession?.notifyChildrenChanged(NODE_TAB_HOME, Int.MAX_VALUE, null)
            }
        }

        scope.launch {
            var lastServerId: String? = null
            var lastAccessToken: String? = null
            ServerConfigRepository.shared.activeConfig.collect { config ->
                val changed = config?.serverId != lastServerId || config?.accessToken != lastAccessToken
                lastServerId = config?.serverId
                lastAccessToken = config?.accessToken
                if (config != null && !config.isDemo) {
                    OpenPlayerCatalogRepository.shared.purgeDemoEntries()
                }
                if (changed) {
                    notifyAllBrowseNodesChanged()
                }
                if (config != null &&
                    OpenPlayerCatalogRepository.shared.getTracks().isEmpty() &&
                    !OpenPlayerCatalogRepository.shared.isAnySyncRunning
                ) {
                    launch(Dispatchers.IO) {
                        val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
                        OpenPlayerCatalogRepository.shared.syncWithServer(provider, config)
                    }
                }
            }
        }

        scope.launch {
            OpenPlayerCatalogRepository.shared.recentlyPlayedFlow.collect {
                mediaLibrarySession?.notifyChildrenChanged(NODE_TAB_HOME, Int.MAX_VALUE, null)
            }
        }

        scope.launch {
            // Notify AAOS once when catalog content actually changes (never per 250-item batch mid-sync).
            OpenPlayerCatalogRepository.shared.catalogRevision.drop(1).collect {
                notifyAllBrowseNodesChanged()
            }
        }

        scope.launch {
            combine(
                DualTierCacheManager.shared.pinnedAlbums,
                DualTierCacheManager.shared.pinnedPlaylists,
                DualTierCacheManager.shared.qualityConfig
            ) { alb, pl, q ->
                "${alb.size}:${pl.size}:${q.offlineOnlyMode}"
            }.collect {
                notifyAllBrowseNodesChanged()
            }
        }

        AndroidPeriodicSyncScheduler.schedule(this)

        // Periodic silent background sync for AAOS / long-running playback sessions.
        scope.launch(Dispatchers.IO) {
            delay(8_000L)
            while (isActive) {
                AndroidPeriodicSyncScheduler.runStalenessCheck(
                    context = this@OpenPlayerMediaLibraryService,
                    isForegroundMobile = false
                )
                delay(6L * 60L * 60L * 1000L)
            }
        }

        runCatching {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        scheduleDelayedSessionSync(delayMs = 8_000L)
                    }
                }
                cm.registerDefaultNetworkCallback(cb)
                connectivityManager = cm
                networkCallback = cb
            }
        }
    }

    private fun scheduleDelayedSessionSync(delayMs: Long) {
        val scope = engineScope ?: return
        delayedPeriodicSyncJob?.cancel()
        delayedPeriodicSyncJob = scope.launch(Dispatchers.IO) {
            delay(delayMs)
            AndroidPeriodicSyncScheduler.runStalenessCheck(
                context = this@OpenPlayerMediaLibraryService,
                isForegroundMobile = false
            )
        }
    }

    fun buildSignInPendingIntent(openSetup: Boolean = false): PendingIntent {
        val prefsIntent = Intent(Intent.ACTION_APPLICATION_PREFERENCES).apply {
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val resolvedPrefs = runCatching { packageManager.resolveActivity(prefsIntent, 0) }.getOrNull()
        val targetIntent = if (resolvedPrefs?.activityInfo != null) {
            Intent(Intent.ACTION_APPLICATION_PREFERENCES).apply {
                component = ComponentName(packageName, resolvedPrefs.activityInfo.name)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        } else {
            packageManager.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            } ?: Intent().apply {
                setClassName(packageName, "org.openplayer.automotive.CarSignInAndJamActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
        if (openSetup) {
            targetIntent.putExtra(EXTRA_OPEN_SETUP, true)
        }
        return PendingIntent.getActivity(
            this,
            if (openSetup) 1 else 0,
            targetIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun buildSignInResolutionExtras(): Bundle {
        val pendingIntent = buildSignInPendingIntent(openSetup = true)
        return Bundle().apply {
            putParcelable(EXTRA_ERROR_RESOLUTION_ACTION_INTENT, pendingIntent)
            putString(EXTRA_ERROR_RESOLUTION_ACTION_LABEL, "Sign In")
        }
    }

    private fun rememberBrowsedCollectionNode(parentId: String) {
        if (parentId.startsWith("album_") ||
            parentId.startsWith("playlist_") ||
            parentId.startsWith("artist_")
        ) {
            if (browsedCollectionNodeIds.size >= 128 && parentId !in browsedCollectionNodeIds) {
                browsedCollectionNodeIds.clear()
            }
            browsedCollectionNodeIds.add(parentId)
        }
    }

    fun notifyAllBrowseNodesChanged() {
        val session = mediaLibrarySession ?: return
        if (ServerConfigRepository.shared.isConfigured) {
            runCatching { session.clearReplicatedLibraryError() }
        }
        val playlistIds = OpenPlayerCatalogRepository.shared.getPlaylists(false).map { it.id }
        val nodes = collectBrowseNodesToNotify(
            playlistIds = playlistIds,
            browsedCollectionNodes = browsedCollectionNodeIds
        )
        for (node in nodes) {
            runCatching { session.notifyChildrenChanged(node, Int.MAX_VALUE, null) }
        }
    }

    @OptIn(UnstableApi::class)
    private class DurationAwareTimeline(
        timeline: Timeline,
        private val fallbackDurationUs: Long,
        private val forceSeekable: Boolean,
        private val overrideDuration: Boolean = false
    ) : ForwardingTimeline(timeline) {
        override fun getWindow(
            windowIndex: Int,
            window: Window,
            defaultPositionProjectionUs: Long
        ): Window {
            super.getWindow(windowIndex, window, defaultPositionProjectionUs)
            if ((overrideDuration || window.durationUs == C.TIME_UNSET || window.durationUs <= 0L) && fallbackDurationUs > 0L) {
                window.durationUs = fallbackDurationUs
            }
            if (forceSeekable) {
                window.isSeekable = true
            }
            return window
        }

        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
            super.getPeriod(periodIndex, period, setIds)
            if ((overrideDuration || period.durationUs == C.TIME_UNSET || period.durationUs <= 0L) && fallbackDurationUs > 0L) {
                period.durationUs = fallbackDurationUs
            }
            return period
        }
    }

    /**
     * Routes next/previous, duration/position metadata, and seeking from the OEM Media Center,
     * instrument cluster and steering-wheel keys to the shared queue & [PlaybackEngine].
     */
    @OptIn(UnstableApi::class)
    private class QueueDrivenPlayer(
        player: Player,
        private val queue: PlaybackQueueController,
        private val preservation: AutoAddPreservationState,
        private val engine: PlaybackEngine
    ) : ForwardingPlayer(player) {

        private val listeners = java.util.concurrent.CopyOnWriteArrayList<Player.Listener>()

        private fun enrichCommands(base: Player.Commands): Player.Commands {
            val builder = base.buildUpon()
                .addAll(
                    Player.COMMAND_SET_SHUFFLE_MODE,
                    Player.COMMAND_SET_REPEAT_MODE
                )
            if (hasNextMediaItem()) {
                builder.addAll(
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
                )
            } else {
                builder.remove(Player.COMMAND_SEEK_TO_NEXT)
                    .remove(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            }
            if (hasPreviousMediaItem()) {
                builder.addAll(
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
                )
            } else {
                builder.remove(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .remove(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            }
            if (isCurrentMediaItemSeekable) {
                builder.add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            }
            return builder.build()
        }

        private fun wrapTimelineIfNeeded(timeline: Timeline): Timeline {
            if (timeline.isEmpty) return timeline
            val window = timeline.getWindow(0, Timeline.Window())
            val fallbackMs = queue.state.value.currentTrack?.durationMs?.takeIf { it > 0L } ?: 0L
            val fallbackUs = fallbackMs * 1_000L
            val hasOffset = engine.currentStreamStartOffsetMs() > 0L
            val needsDuration = (hasOffset || window.durationUs == C.TIME_UNSET || window.durationUs <= 0L) && fallbackUs > 0L
            val needsSeekable = !window.isSeekable && engine.canServerSideSeekCurrentTrack()
            return if (needsDuration || needsSeekable) {
                DurationAwareTimeline(
                    timeline = timeline,
                    fallbackDurationUs = fallbackUs,
                    forceSeekable = isCurrentMediaItemSeekable,
                    overrideDuration = hasOffset
                )
            } else {
                timeline
            }
        }

        private fun wrapListener(listener: Player.Listener): Player.Listener =
            ForwardingPlayerListener(
                delegate = listener,
                onAvailableCommandsTransform = ::enrichCommands,
                onTimelineTransform = ::wrapTimelineIfNeeded,
                onEventsTargetPlayer = { this@QueueDrivenPlayer },
                onRepeatModeTransform = { this@QueueDrivenPlayer.repeatMode },
                onShuffleModeTransform = { this@QueueDrivenPlayer.shuffleModeEnabled }
            )

        override fun addListener(listener: Player.Listener) {
            if (!listeners.contains(listener)) {
                listeners.add(listener)
            }
            super.addListener(wrapListener(listener))
        }

        override fun removeListener(listener: Player.Listener) {
            listeners.remove(listener)
            super.removeListener(wrapListener(listener))
        }

        fun notifyQueueModesChanged(repeatChanged: Boolean, shuffleChanged: Boolean) {
            if (!repeatChanged && !shuffleChanged) return
            val events = Player.Events(
                FlagSet.Builder()
                    .addIf(Player.EVENT_REPEAT_MODE_CHANGED, repeatChanged)
                    .addIf(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, shuffleChanged)
                    .add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED)
                    .build()
            )
            val currentRepeat = repeatMode
            val currentShuffle = shuffleModeEnabled
            val currentCommands = availableCommands
            for (listener in listeners) {
                if (repeatChanged) {
                    listener.onRepeatModeChanged(currentRepeat)
                }
                if (shuffleChanged) {
                    listener.onShuffleModeEnabledChanged(currentShuffle)
                }
                listener.onAvailableCommandsChanged(currentCommands)
                listener.onEvents(this, events)
            }
        }

        override fun getAvailableCommands(): Player.Commands =
            enrichCommands(super.getAvailableCommands())

        override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

        override fun getDuration(): Long {
            if (engine.currentStreamStartOffsetMs() > 0L) {
                return engine.currentTrackDurationMs().takeIf { it > 0L } ?: C.TIME_UNSET
            }
            val superDur = super.getDuration()
            if (superDur > 0L && superDur != C.TIME_UNSET) return superDur
            return queue.state.value.currentTrack?.durationMs?.takeIf { it > 0L } ?: C.TIME_UNSET
        }

        override fun getContentDuration(): Long = duration

        override fun getCurrentPosition(): Long =
            if (queue.state.value.currentTrack != null) engine.currentTrackPositionMs() else super.getCurrentPosition()

        override fun getContentPosition(): Long = currentPosition

        override fun getBufferedPosition(): Long {
            val rawBuf = super.getBufferedPosition().coerceAtLeast(0L)
            val combined = engine.currentStreamStartOffsetMs() + rawBuf
            val dur = duration
            return if (dur > 0L && dur != C.TIME_UNSET) combined.coerceIn(currentPosition, dur) else combined
        }

        override fun getContentBufferedPosition(): Long = bufferedPosition

        override fun isCurrentMediaItemSeekable(): Boolean =
            super.isCurrentMediaItemSeekable() || engine.canServerSideSeekCurrentTrack()

        override fun getCurrentTimeline(): Timeline =
            wrapTimelineIfNeeded(super.getCurrentTimeline())

        override fun hasNextMediaItem(): Boolean {
            val s = queue.state.value
            return s.queue.isNotEmpty() && (s.currentIndex + 1 < s.queue.size || s.repeatMode != RepeatMode.OFF)
        }

        override fun hasPreviousMediaItem(): Boolean = queue.state.value.queue.isNotEmpty()

        override fun seekToNext() {
            preservation.clear()
            android.util.Log.d("QueueDrivenPlayer", "seekToNext()")
            queue.skipToNext(respectRepeatOne = false)
        }
        override fun seekToNextMediaItem() {
            preservation.clear()
            android.util.Log.d("QueueDrivenPlayer", "seekToNextMediaItem()")
            queue.skipToNext(respectRepeatOne = false)
        }
        override fun seekToPrevious() {
            preservation.clear()
            android.util.Log.d("QueueDrivenPlayer", "seekToPrevious()")
            queue.skipToPrevious()
        }
        override fun seekToPreviousMediaItem() {
            preservation.clear()
            android.util.Log.d("QueueDrivenPlayer", "seekToPreviousMediaItem()")
            queue.skipToPrevious()
        }

        override fun getShuffleModeEnabled(): Boolean =
            queue.state.value.shuffleEnabled

        override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
            android.util.Log.d("QueueDrivenPlayer", "setShuffleModeEnabled($shuffleModeEnabled)")
            queue.setShuffleEnabled(shuffleModeEnabled)
        }

        override fun getRepeatMode(): Int = when (queue.state.value.repeatMode) {
            RepeatMode.REPEAT_ONE -> Player.REPEAT_MODE_ONE
            RepeatMode.REPEAT_ALL -> Player.REPEAT_MODE_ALL
            RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        }

        override fun setRepeatMode(repeatMode: Int) {
            android.util.Log.d("QueueDrivenPlayer", "setRepeatMode($repeatMode)")
            val mode = when (repeatMode) {
                Player.REPEAT_MODE_ONE -> RepeatMode.REPEAT_ONE
                Player.REPEAT_MODE_ALL -> RepeatMode.REPEAT_ALL
                else -> RepeatMode.OFF
            }
            queue.setRepeatMode(mode)
        }

        override fun play() {
            when (preservation.consumeOnPlayAttempt()) {
                AutoAddPlayAction.SUPPRESS_KEEP_PAUSED -> {
                    android.util.Log.d("QueueDrivenPlayer", "play() suppressed to keep paused state after Auto-Add")
                    return
                }
                AutoAddPlayAction.SUPPRESS_KEEP_PLAYING -> {
                    android.util.Log.d("QueueDrivenPlayer", "play() suppressed to avoid interrupting current track after Auto-Add")
                    return
                }
                AutoAddPlayAction.ALLOW -> Unit
            }
            android.util.Log.d("QueueDrivenPlayer", "play() queuePos=${queue.state.value.positionMs}")
            queue.play()
            super.play()
        }

        override fun pause() {
            preservation.clear()
            val curPos = currentPosition.takeIf { it > 0L }
            android.util.Log.d("QueueDrivenPlayer", "pause() curPos=$curPos queuePos=${queue.state.value.positionMs}")
            queue.pause(curPos)
            super.pause()
        }

        override fun setPlayWhenReady(playWhenReady: Boolean) {
            if (playWhenReady) {
                when (preservation.consumeOnPlayAttempt()) {
                    AutoAddPlayAction.SUPPRESS_KEEP_PAUSED -> {
                        android.util.Log.d("QueueDrivenPlayer", "setPlayWhenReady(true) suppressed to keep paused state after Auto-Add")
                        return
                    }
                    AutoAddPlayAction.SUPPRESS_KEEP_PLAYING -> {
                        android.util.Log.d("QueueDrivenPlayer", "setPlayWhenReady(true) suppressed to avoid interrupting current track after Auto-Add")
                        return
                    }
                    AutoAddPlayAction.ALLOW -> Unit
                }
            } else {
                preservation.clear()
            }
            val curPos = currentPosition.takeIf { it > 0L }
            android.util.Log.d("QueueDrivenPlayer", "setPlayWhenReady($playWhenReady) curPos=$curPos queuePos=${queue.state.value.positionMs}")
            if (playWhenReady) {
                queue.play()
            } else {
                queue.pause(curPos)
            }
            super.setPlayWhenReady(playWhenReady)
        }

        override fun prepare() {
            if (preservation.isActive()) {
                android.util.Log.d("QueueDrivenPlayer", "prepare() suppressed during Auto-Add preservation")
                return
            }
            android.util.Log.d("QueueDrivenPlayer", "prepare() called")
            super.prepare()
        }

        override fun stop() {
            preservation.clear()
            android.util.Log.d("QueueDrivenPlayer", "stop() called")
            super.stop()
        }

        override fun seekTo(positionMs: Long) {
            preservation.clear()
            val clamped = positionMs.coerceAtLeast(0L)
            android.util.Log.d("QueueDrivenPlayer", "seekTo($clamped) called")
            engine.seekCurrentTrack(clamped)
        }

        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            preservation.clear()
            val clamped = positionMs.coerceAtLeast(0L)
            android.util.Log.d("QueueDrivenPlayer", "seekTo(idx=$mediaItemIndex, pos=$clamped) called")
            engine.seekCurrentTrack(clamped)
        }

        override fun seekBack() {
            preservation.clear()
            val target = (currentPosition - seekBackIncrement).coerceAtLeast(0L)
            android.util.Log.d("QueueDrivenPlayer", "seekBack() -> $target")
            engine.seekCurrentTrack(target)
        }

        override fun seekForward() {
            preservation.clear()
            val dur = duration
            val rawTarget = currentPosition + seekForwardIncrement
            val target = if (dur > 0L && dur != C.TIME_UNSET) rawTarget.coerceAtMost(dur) else rawTarget
            android.util.Log.d("QueueDrivenPlayer", "seekForward() -> $target")
            engine.seekCurrentTrack(target)
        }

        override fun seekToDefaultPosition() {
            if (preservation.isActive()) {
                android.util.Log.d("QueueDrivenPlayer", "seekToDefaultPosition() suppressed during preservation")
                return
            }
            android.util.Log.d("QueueDrivenPlayer", "seekToDefaultPosition() called")
            engine.seekCurrentTrack(0L)
        }

        override fun seekToDefaultPosition(mediaItemIndex: Int) {
            if (preservation.isActive()) {
                android.util.Log.d("QueueDrivenPlayer", "seekToDefaultPosition(idx=$mediaItemIndex) suppressed during preservation")
                return
            }
            android.util.Log.d("QueueDrivenPlayer", "seekToDefaultPosition(idx=$mediaItemIndex) called")
            engine.seekCurrentTrack(0L)
        }

        override fun addMediaItem(mediaItem: MediaItem) {
            if (preservation.isActive()) {
                android.util.Log.d("QueueDrivenPlayer", "addMediaItem(${mediaItem.mediaId}) suppressed during preservation")
                return
            }
            super.addMediaItem(mediaItem)
        }

        override fun addMediaItem(index: Int, mediaItem: MediaItem) {
            if (preservation.isActive()) {
                android.util.Log.d("QueueDrivenPlayer", "addMediaItem($index, ${mediaItem.mediaId}) suppressed during preservation")
                return
            }
            super.addMediaItem(index, mediaItem)
        }

        override fun addMediaItems(mediaItems: MutableList<MediaItem>) {
            if (preservation.isActive()) {
                android.util.Log.d("QueueDrivenPlayer", "addMediaItems suppressed during preservation")
                return
            }
            super.addMediaItems(mediaItems)
        }

        override fun addMediaItems(index: Int, mediaItems: MutableList<MediaItem>) {
            if (preservation.isActive()) {
                android.util.Log.d("QueueDrivenPlayer", "addMediaItems(idx=$index) suppressed during preservation")
                return
            }
            super.addMediaItems(index, mediaItems)
        }

        override fun replaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: MutableList<MediaItem>) {
            if (preservation.isActive()) {
                android.util.Log.d("QueueDrivenPlayer", "replaceMediaItems suppressed during preservation")
                return
            }
            super.replaceMediaItems(fromIndex, toIndex, mediaItems)
        }

        override fun clearMediaItems() {
            if (preservation.isActive()) {
                android.util.Log.d("QueueDrivenPlayer", "clearMediaItems suppressed during preservation")
                return
            }
            super.clearMediaItems()
        }

        override fun setMediaItem(mediaItem: MediaItem) {
            if (preservation.shouldSuppressSetMediaItems(listOf(mediaItem.mediaId))) {
                android.util.Log.d("QueueDrivenPlayer", "setMediaItem(${mediaItem.mediaId}) suppressed during Auto-Add preservation")
                return
            }
            android.util.Log.d("QueueDrivenPlayer", "setMediaItem(${mediaItem.mediaId}) called")
            super.setMediaItem(mediaItem)
        }

        override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) {
            if (preservation.shouldSuppressSetMediaItems(listOf(mediaItem.mediaId))) {
                android.util.Log.d("QueueDrivenPlayer", "setMediaItem(${mediaItem.mediaId}, startPos=$startPositionMs) suppressed during Auto-Add preservation")
                return
            }
            android.util.Log.d("QueueDrivenPlayer", "setMediaItem(${mediaItem.mediaId}, startPos=$startPositionMs) called")
            super.setMediaItem(mediaItem, startPositionMs)
        }

        override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) {
            if (preservation.shouldSuppressSetMediaItems(listOf(mediaItem.mediaId))) {
                android.util.Log.d("QueueDrivenPlayer", "setMediaItem(${mediaItem.mediaId}, resetPos=$resetPosition) suppressed during Auto-Add preservation")
                return
            }
            android.util.Log.d("QueueDrivenPlayer", "setMediaItem(${mediaItem.mediaId}, resetPos=$resetPosition) called")
            super.setMediaItem(mediaItem, resetPosition)
        }

        override fun setMediaItems(mediaItems: MutableList<MediaItem>) {
            if (preservation.shouldSuppressSetMediaItems(mediaItems.map { it.mediaId })) {
                android.util.Log.d("QueueDrivenPlayer", "setMediaItems(${mediaItems.map { it.mediaId }}) suppressed during Auto-Add preservation")
                return
            }
            android.util.Log.d("QueueDrivenPlayer", "setMediaItems(${mediaItems.map { it.mediaId }}) called")
            super.setMediaItems(mediaItems)
        }

        override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) {
            if (preservation.shouldSuppressSetMediaItems(mediaItems.map { it.mediaId })) {
                android.util.Log.d("QueueDrivenPlayer", "setMediaItems(resetPos=$resetPosition) suppressed during Auto-Add preservation")
                return
            }
            android.util.Log.d("QueueDrivenPlayer", "setMediaItems(resetPos=$resetPosition) called")
            super.setMediaItems(mediaItems, resetPosition)
        }

        override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) {
            if (preservation.shouldSuppressSetMediaItems(mediaItems.map { it.mediaId })) {
                android.util.Log.d("QueueDrivenPlayer", "setMediaItems(startIdx=$startIndex, startPos=$startPositionMs) suppressed during Auto-Add preservation")
                return
            }
            android.util.Log.d("QueueDrivenPlayer", "setMediaItems(startIdx=$startIndex, startPos=$startPositionMs) called")
            super.setMediaItems(mediaItems, startIndex, startPositionMs)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onDestroy() {
        delayedPeriodicSyncJob?.cancel()
        delayedPeriodicSyncJob = null
        networkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        connectivityManager = null
        engine?.stop()
        engine = null
        activeQueuePlayer = null
        remoteCastPlayer = null
        engineScope?.cancel()
        engineScope = null
        mediaLibrarySession?.run {
            release()
            mediaLibrarySession = null
        }
        val active = player
        val standby = secondaryPlayer
        runCatching { active?.release() }
        if (standby != null && standby !== active) {
            runCatching { standby.release() }
        }
        player = null
        secondaryPlayer = null
        super.onDestroy()
    }

    private inner class LibrarySessionCallback : MediaLibrarySession.Callback {

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            if (controller.packageName == "com.google.android.projection.gearhead" ||
                controller.packageName != packageName
            ) {
                scheduleDelayedSessionSync(delayMs = 6_000L)
            }
            val connectionResult = super.onConnect(session, controller)
            val availableSessionCommands = connectionResult.availableSessionCommands.buildUpon()
                .add(SessionCommand(CUSTOM_ACTION_TOGGLE_FAVORITE, Bundle.EMPTY))
                .add(SessionCommand(CUSTOM_ACTION_TOGGLE_SHUFFLE, Bundle.EMPTY))
                .add(SessionCommand(CUSTOM_ACTION_CYCLE_REPEAT, Bundle.EMPTY))
                .add(SessionCommand(SessionCommand.COMMAND_CODE_SESSION_SET_RATING))
                .build()
            val availablePlayerCommands = connectionResult.availablePlayerCommands.buildUpon()
                .add(Player.COMMAND_SET_SHUFFLE_MODE)
                .add(Player.COMMAND_SET_REPEAT_MODE)
                .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                .add(Player.COMMAND_GET_DEVICE_VOLUME)
                .add(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS)
                .add(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)
                .build()
            val layout = buildCustomLayout()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailablePlayerCommands(availablePlayerCommands)
                .setAvailableSessionCommands(availableSessionCommands)
                .setCustomLayout(layout)
                .setMediaButtonPreferences(layout)
                .build()
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val config = ServerConfigRepository.shared.activeConfig.value
            val isDemo = config?.isDemo == true
            val hasCustomServer = config != null && !isDemo
            val rootExtras = Bundle().apply {
                // Google Design for Driving content style hints
                putInt(EXTRA_CONTENT_STYLE_BROWSABLE, CONTENT_STYLE_GRID)
                putInt(EXTRA_CONTENT_STYLE_PLAYABLE, CONTENT_STYLE_LIST)
                putBoolean(EXTRA_SEARCH_SUPPORTED, true)

                // Google Automotive Sign-In Error Resolution Intent (available when not connected to a custom server)
                if (!hasCustomServer) {
                    putAll(buildSignInResolutionExtras())
                }
            }

            val outParams = LibraryParams.Builder()
                .setExtras(rootExtras)
                .setRecent(params?.isRecent == true)
                .setOffline(params?.isOffline == true)
                .setSuggested(params?.isSuggested == true)
                .build()

            val rootItem = MediaItem.Builder()
                .setMediaId(NODE_ROOT)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle("OpenPlayer")
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setExtras(rootExtras)
                        .build()
                )
                .build()
            return Futures.immediateFuture(LibraryResult.ofItem(rootItem, outParams))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (!ServerConfigRepository.shared.isConfigured) {
                ServerConfigRepository.shared.setServerConfig(DemoMusicProvider.demoServerConfig)
            }

            val catalogRepo = OpenPlayerCatalogRepository.shared
            val offlineOnly = DualTierCacheManager.shared.qualityConfig.value.offlineOnlyMode

            val resolved: MediaItem? = when {
                mediaId == NODE_ROOT -> MediaItem.Builder()
                    .setMediaId(NODE_ROOT)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle("OpenPlayer")
                            .setIsBrowsable(true)
                            .setIsPlayable(false)
                            .build()
                    )
                    .build()
                mediaId == NODE_TAB_HOME ||
                    mediaId == NODE_TAB_SHUFFLES ||
                    mediaId == NODE_TAB_LIBRARY ||
                    mediaId == NODE_TAB_OFFLINE -> buildRootTabItem(mediaId)
                mediaId == NODE_GENRE_SHUFFLES -> browsableNode(
                    NODE_GENRE_SHUFFLES,
                    "Genre Shuffle",
                    "Pick a genre to shuffle",
                    isGrid = true,
                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_genre_shuffle")
                )
                mediaId == NODE_DECADE_SHUFFLES -> browsableNode(
                    NODE_DECADE_SHUFFLES,
                    "Decade Shuffle",
                    "1960s to 2020s",
                    isGrid = true,
                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_decade_shuffle")
                )
                mediaId == NODE_PLAYLISTS -> browsableNode(
                    NODE_PLAYLISTS,
                    "Playlists",
                    "Synced playlists",
                    isGrid = true,
                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_playlists")
                )
                mediaId == NODE_ARTISTS -> browsableNode(
                    NODE_ARTISTS,
                    "Artists",
                    "Play Best Of or Shuffle by Artist",
                    isGrid = false,
                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_artists")
                )
                mediaId == NODE_ALBUMS -> browsableNode(
                    NODE_ALBUMS,
                    "Albums",
                    "Browse full albums",
                    isGrid = true,
                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_albums")
                )
                mediaId == ACTION_FULL_SHUFFLE -> playableActionNode(
                    ACTION_FULL_SHUFFLE,
                    "Full Library Shuffle",
                    "Shuffle all tracks",
                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_full_shuffle")
                )
                mediaId == ACTION_FAVORITES_SHUFFLE -> playableActionNode(
                    ACTION_FAVORITES_SHUFFLE,
                    "Favorites Shuffle",
                    "Shuffle starred tracks",
                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_favorites_shuffle")
                )
                mediaId == ACTION_PARTY_JAM -> playableActionNode(
                    ACTION_PARTY_JAM,
                    "Active Car Party Jam",
                    "Collaborative queue",
                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_party_jam")
                )
                mediaId.startsWith("album_") && mediaId.contains("_track_") -> {
                    val payload = mediaId.removePrefix("album_")
                    val parts = payload.split("_track_", limit = 2)
                    val trackId = parts.getOrNull(1)?.substringAfter("_") ?: ""
                    val track = catalogRepo.getTracks(false).firstOrNull { it.id == trackId }
                    track?.let {
                        val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, resolveBrowseTrackArtworkId(it))
                        playableTrackNode(it, artUri, mediaId = mediaId)
                    }
                }
                mediaId.startsWith("playlist_") && mediaId.contains("_track_") -> {
                    val payload = mediaId.removePrefix("playlist_")
                    val parts = payload.split("_track_", limit = 2)
                    val playlistId = parts[0]
                    val trackId = parts.getOrNull(1)?.substringAfter("_") ?: ""
                    val track = catalogRepo.getPlaylistTracksOrdered(playlistId, false).firstOrNull { it.id == trackId }
                        ?: catalogRepo.getTracks(false).firstOrNull { it.id == trackId }
                    track?.let {
                        val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, resolveBrowseTrackArtworkId(it))
                        playableTrackNode(it, artUri, mediaId = mediaId)
                    }
                }
                mediaId.startsWith("album_") -> {
                    val albumId = mediaId.removePrefix("album_")
                    val alb = catalogRepo.getAlbums(false).firstOrNull { it.id == albumId }
                    alb?.let {
                        val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, it.artworkId ?: it.id)
                        browsableNode(mediaId, it.title, "${it.artistName} • ${it.trackCount} tracks", isGrid = true, artworkUri = artUri)
                    }
                }
                mediaId.startsWith("playlist_") -> {
                    val playlistId = mediaId.removePrefix("playlist_")
                    val pl = catalogRepo.getPlaylists(false).firstOrNull { it.id == playlistId }
                    pl?.let {
                        val playlistTracks = catalogRepo.getPlaylistTracksOrdered(playlistId, offlineOnly)
                            .ifEmpty { catalogRepo.getPlaylistTracksOrdered(playlistId, false) }
                        val trackCount = playlistTracks.size.takeIf { count -> count > 0 } ?: it.trackCount
                        val fallbackTrackArtId = playlistTracks.firstOrNull { t -> !t.artworkId.isNullOrBlank() || !t.albumId.isNullOrBlank() }
                            ?.let { t -> t.artworkId ?: t.albumId }
                        val artId = if (it.artworkId != null && it.artworkId != it.id) {
                            it.artworkId
                        } else {
                            fallbackTrackArtId ?: it.artworkId ?: it.id
                        }
                        val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                            ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_playlists")
                        browsableNode(mediaId, it.name, "$trackCount tracks", isGrid = true, artworkUri = artUri)
                    }
                }
                mediaId.startsWith("artist_") -> {
                    val artistId = mediaId.removePrefix("artist_")
                    val art = catalogRepo.getArtists(false).firstOrNull { it.id == artistId }
                    art?.let {
                        val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, it.artworkId ?: it.id)
                        browsableNode(mediaId, it.name, "${it.albumCount} albums", isGrid = false, artworkUri = artUri)
                    }
                }
                mediaId.startsWith("track_") || mediaId.startsWith("offline_track_") -> {
                    val trackId = mediaId.removePrefix("track_").removePrefix("offline_track_")
                    val track = catalogRepo.getTracks(offlineOnly).firstOrNull { it.id == trackId }
                        ?: catalogRepo.getTracks(false).firstOrNull { it.id == trackId }
                    track?.let {
                        val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, resolveBrowseTrackArtworkId(it))
                        playableTrackNode(it, artUri, mediaId = mediaId)
                    }
                }
                mediaId.startsWith("genre_") -> {
                    val genre = mediaId.removePrefix("genre_")
                    val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_genre_shuffle")
                    playableActionNode(mediaId, "$genre Shuffle", "Shuffle $genre tracks", artworkUri = artUri)
                }
                mediaId.startsWith("action_decade_") -> {
                    val decade = mediaId.removePrefix("action_decade_").toIntOrNull() ?: 2020
                    val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "badge_decade_$decade")
                    playableActionNode(mediaId, "${decade}s Shuffle", "Shuffle tracks from the ${decade}s", artworkUri = artUri)
                }
                parseCollectionAction(mediaId) != null -> {
                    val action = parseCollectionAction(mediaId)!!
                    val tracks = if (action.isPlaylist) {
                        catalogRepo.getPlaylistTracksOrdered(action.collectionId, offlineOnly)
                            .ifEmpty { catalogRepo.getPlaylistTracksOrdered(action.collectionId, false) }
                    } else {
                        catalogRepo.getAlbumTracksOrdered(action.collectionId, offlineOnly)
                            .ifEmpty { catalogRepo.getAlbumTracksOrdered(action.collectionId, false) }
                    }
                    buildCollectionActionItem(action, tracks.size)
                }
                else -> null
            }

            return if (resolved != null) {
                Futures.immediateFuture(LibraryResult.ofItem(resolved, null))
            } else {
                Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
            }
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val scope = engineScope
                ?: return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), params))
            return scope.future(Dispatchers.Default) {
                val paged = buildChildrenPaged(parentId, page, pageSize)
                LibraryResult.ofItemList(ImmutableList.copyOf(paged), params)
            }
        }

        private fun buildChildrenPaged(
            parentId: String,
            page: Int,
            pageSize: Int
        ): List<MediaItem> {
            if (!ServerConfigRepository.shared.isConfigured) {
                ServerConfigRepository.shared.setServerConfig(DemoMusicProvider.demoServerConfig)
            }

            val catalogRepo = OpenPlayerCatalogRepository.shared
            val cacheManager = DualTierCacheManager.shared
            val offlineOnly = cacheManager.qualityConfig.value.offlineOnlyMode
            val pinnedAlbums = cacheManager.pinnedAlbums.value
            val pinnedPlaylists = cacheManager.pinnedPlaylists.value
            val fullShuffleArt = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_full_shuffle")

            // If configured but catalog hasn't finished initial sync yet, trigger background sync
            val activeConfig = ServerConfigRepository.shared.activeConfig.value
            if (activeConfig != null && catalogRepo.getTracks(false).isEmpty() && !catalogRepo.isAnySyncRunning) {
                engineScope?.launch(Dispatchers.IO) {
                    val provider = activeConfig.resolveProvider(jellyfinProvider, navidromeProvider)
                    catalogRepo.syncWithServer(provider, activeConfig)
                }
            }

            return when (parentId) {
                NODE_ROOT -> paginateList(buildRootTabNodes(), page, pageSize)
                NODE_SETUP_REQUIRED -> paginateList(
                    listOf(
                        playableActionNode(
                            id = ACTION_LAUNCH_SETUP,
                            title = "Connect Your Music Server",
                            subtitle = "Sign in to your Jellyfin or Navidrome server",
                            artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_tab_library")
                        )
                    ),
                    page,
                    pageSize
                )
                NODE_TAB_HOME -> {
                    val tracks = catalogRepo.getTracks(offlineOnly).ifEmpty { catalogRepo.getTracks(false) }
                    val items = if (tracks.isEmpty()) {
                        listOf(
                            playableActionNode(
                                id = ACTION_FULL_SHUFFLE,
                                title = "Full Library Shuffle",
                                subtitle = "Tap to sync and shuffle your music library",
                                artworkUri = fullShuffleArt
                            )
                        )
                    } else {
                        val musicTracks = tracks.filterNot { it.isPodcast }
                        val musicFavoriteTracks = catalogRepo.getFavoriteTracks(offlineOnly)
                            .filterNot { it.isPodcast }
                            .ifEmpty { catalogRepo.getFavoriteTracks(false).filterNot { it.isPodcast } }
                        val favArtId = musicFavoriteTracks.firstOrNull { !it.artworkId.isNullOrBlank() || !it.albumId.isNullOrBlank() }
                            ?.let { it.artworkId ?: it.albumId }
                        val favArtUri = favArtId?.let { ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, it) }
                            ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_favorites_shuffle")

                        val partyJamArt = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_party_jam")

                        val items = mutableListOf<MediaItem>()
                        items.add(playableActionNode(ACTION_FULL_SHUFFLE, "Full Library Shuffle", "Shuffle ${musicTracks.size} tracks", artworkUri = fullShuffleArt))
                        items.add(playableActionNode(ACTION_FAVORITES_SHUFFLE, "Favorites Shuffle", "Shuffle ${if (musicFavoriteTracks.isNotEmpty()) "${musicFavoriteTracks.size} starred tracks" else "top tracks"}", artworkUri = favArtUri))

                        val jamState = PlaybackQueueController.shared.activeJamState.value
                        if (jamState.isActive && jamState.guestCount > 0) {
                            items.add(
                                playableActionNode(
                                    ACTION_PARTY_JAM,
                                    "Active Car Party Jam",
                                    "${jamState.guestCount} guests connected • Collaborative queue",
                                    artworkUri = partyJamArt
                                )
                            )
                        }

                        // Handful of Last Played items (albums & playlists)
                        val recentItems = catalogRepo.getRecentlyPlayed(limit = 6).filter { item ->
                            if (!offlineOnly) true
                            else {
                                if (item.type == "ALBUM") item.id in pinnedAlbums || catalogRepo.getAlbumTracksOrdered(item.id, offlineOnly = true).isNotEmpty()
                                else item.id in pinnedPlaylists || catalogRepo.getPlaylistTracksOrdered(item.id, offlineOnly = true).isNotEmpty()
                            }
                        }

                        for (recent in recentItems) {
                            val artId = if (recent.type == "PLAYLIST") {
                                val pTracks = catalogRepo.getPlaylistTracksOrdered(recent.id, offlineOnly)
                                val pl = catalogRepo.getPlaylists().firstOrNull { it.id == recent.id }
                                val trackArt = pTracks.firstOrNull { !it.artworkId.isNullOrBlank() }?.artworkId
                                    ?: pTracks.firstOrNull { !it.albumId.isNullOrBlank() }?.albumId
                                resolveRecentItemArtworkId(recent, catalogAlbumArtworkId = pl?.artworkId, trackArtworkId = trackArt)
                            } else {
                                val aTracks = catalogRepo.getAlbumTracksOrdered(recent.id, offlineOnly)
                                val alb = catalogRepo.getAlbums().firstOrNull { it.id == recent.id }
                                val trackArt = aTracks.firstOrNull { !it.artworkId.isNullOrBlank() }?.artworkId
                                    ?: aTracks.firstOrNull { !it.albumId.isNullOrBlank() }?.albumId
                                resolveRecentItemArtworkId(recent, catalogAlbumArtworkId = alb?.artworkId, trackArtworkId = trackArt)
                            }
                            val fallbackIcon = if (recent.type == "ALBUM") "icon_albums" else "icon_playlists"
                            val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, fallbackIcon)
                            val prefix = if (recent.type == "ALBUM") "Last Played Album" else "Last Played Playlist"
                            val subtitle = if (recent.subtitle.isNotBlank()) "$prefix • ${recent.subtitle}" else prefix

                            if (recent.type == "ALBUM") {
                                items.add(browsableNode("album_${recent.id}", recent.title, subtitle, isGrid = true, artworkUri = artUri))
                            } else {
                                items.add(browsableNode("playlist_${recent.id}", recent.title, subtitle, isGrid = true, artworkUri = artUri))
                            }
                        }

                        // If no recently played items exist yet, surface a few top albums/playlists so Mixes tab feels rich
                        if (recentItems.isEmpty()) {
                            catalogRepo.getPlaylists(offlineOnly, pinnedPlaylists).ifEmpty { catalogRepo.getPlaylists(false) }.take(2).forEach { pl ->
                                val pTracks = catalogRepo.getPlaylistTracksOrdered(pl.id, offlineOnly)
                                    .ifEmpty { catalogRepo.getPlaylistTracksOrdered(pl.id, false) }
                                val trackCount = pTracks.size.takeIf { it > 0 } ?: pl.trackCount
                                val fallbackTrackArtId = pTracks.firstOrNull { !it.artworkId.isNullOrBlank() || !it.albumId.isNullOrBlank() }
                                    ?.let { it.artworkId ?: it.albumId }
                                val artId = if (pl.artworkId != null && pl.artworkId != pl.id) pl.artworkId else (fallbackTrackArtId ?: pl.artworkId ?: pl.id)
                                val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                    ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_playlists")
                                items.add(browsableNode("playlist_${pl.id}", pl.name, "Playlist • $trackCount tracks", isGrid = true, artworkUri = artUri))
                            }
                            catalogRepo.getAlbums(offlineOnly, pinnedAlbums).ifEmpty { catalogRepo.getAlbums(false) }.take(4).forEach { alb ->
                                val artId = alb.artworkId ?: alb.id
                                val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                    ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_albums")
                                items.add(browsableNode("album_${alb.id}", alb.title, "${alb.artistName} • ${alb.trackCount} tracks", isGrid = true, artworkUri = artUri))
                            }
                        }

                        items
                    }
                    paginateList(items, page, pageSize)
                }
                NODE_TAB_SHUFFLES -> {
                    val genreArt = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_genre_shuffle")
                    val decadeArt = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_decade_shuffle")
                    paginateList(
                        listOf(
                            browsableNode(NODE_GENRE_SHUFFLES, "Genre Shuffle", "Pick a genre to shuffle", isGrid = true, artworkUri = genreArt),
                            browsableNode(NODE_DECADE_SHUFFLES, "Decade Shuffle", "1960s to 2020s", isGrid = true, artworkUri = decadeArt)
                        ),
                        page,
                        pageSize
                    )
                }
                NODE_DECADE_SHUFFLES -> {
                    val availableDecades = catalogRepo.getAvailableDecades(offlineOnly)
                        .ifEmpty { catalogRepo.getAvailableDecades(false) }
                    if (availableDecades.isEmpty()) {
                        paginateList(
                            listOf(
                                playableActionNode(
                                    ACTION_FULL_SHUFFLE,
                                    "All Era Shuffle",
                                    "Shuffle all tracks in library",
                                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_decade_shuffle") ?: fullShuffleArt
                                )
                            ),
                            page,
                            pageSize
                        )
                    } else {
                        val pagedDecades = paginateList(availableDecades, page, pageSize)
                        val decadeSet = pagedDecades.map { it.decade }.toSet()
                        val tracks = catalogRepo.getTracks(offlineOnly)
                            .ifEmpty { catalogRepo.getTracks(false) }
                        val firstArtByDecade = mutableMapOf<Int, String>()
                        for (t in tracks) {
                            val d = t.decade ?: continue
                            if (d in decadeSet && d !in firstArtByDecade) {
                                val artId = t.artworkId?.takeIf { it.isNotBlank() } ?: t.albumId?.takeIf { it.isNotBlank() }
                                if (artId != null) firstArtByDecade[d] = artId
                            }
                        }
                        pagedDecades.map { summary ->
                            val decade = summary.decade
                            val decadeArtId = firstArtByDecade[decade]
                            val decadeArtUri = decadeArtId?.let { ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, it) }
                                ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "badge_decade_$decade")
                            playableActionNode("action_decade_$decade", "${decade}s Shuffle", "Shuffle tracks from the ${decade}s (${summary.trackCount} tracks)", artworkUri = decadeArtUri)
                        }
                    }
                }
                NODE_GENRE_SHUFFLES -> {
                    val genres = catalogRepo.getAvailableGenres(offlineOnly)
                        .ifEmpty { catalogRepo.getAvailableGenres(false) }
                    if (genres.isEmpty()) {
                        paginateList(
                            listOf(
                                playableActionNode(
                                    ACTION_FULL_SHUFFLE,
                                    "All Genres Shuffle",
                                    "Shuffle all tracks in library",
                                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_genre_shuffle") ?: fullShuffleArt
                                )
                            ),
                            page,
                            pageSize
                        )
                    } else {
                        val pagedGenres = paginateList(genres, page, pageSize)
                        val targetGenres = pagedGenres.map { it.name.lowercase().trim() }.toSet()
                        val tracks = catalogRepo.getTracks(offlineOnly)
                            .ifEmpty { catalogRepo.getTracks(false) }
                        val firstArtByGenre = mutableMapOf<String, String>()
                        for (t in tracks) {
                            if (firstArtByGenre.size >= targetGenres.size) break
                            val artId = t.artworkId?.takeIf { it.isNotBlank() } ?: t.albumId?.takeIf { it.isNotBlank() } ?: continue
                            for (gName in t.genres) {
                                val key = gName.lowercase().trim()
                                if (key in targetGenres && key !in firstArtByGenre) {
                                    firstArtByGenre[key] = artId
                                }
                            }
                        }
                        pagedGenres.map { g ->
                            val genreArtId = firstArtByGenre[g.name.lowercase().trim()]
                            val genreArtUri = genreArtId?.let { ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, it) }
                                ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_genre_shuffle")
                            playableActionNode("genre_${g.name}", "${g.name} Shuffle", "${g.trackCount} tracks", artworkUri = genreArtUri)
                        }
                    }
                }
                NODE_TAB_LIBRARY -> {
                    val playlistsArt = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_playlists")
                    val artistsArt = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_artists")
                    val albumsArt = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_albums")
                    val items = if (offlineOnly) {
                        listOf(
                            browsableNode(NODE_PLAYLISTS, "Cached Playlists", "Offline playlists", isGrid = true, artworkUri = playlistsArt),
                            browsableNode(NODE_ALBUMS, "Cached Albums", "Offline albums", isGrid = true, artworkUri = albumsArt)
                        )
                    } else {
                        listOf(
                            browsableNode(NODE_PLAYLISTS, "Playlists", "Synced playlists", isGrid = true, artworkUri = playlistsArt),
                            browsableNode(NODE_ARTISTS, "Artists", "Play Best Of or Shuffle by Artist", isGrid = false, artworkUri = artistsArt),
                            browsableNode(NODE_ALBUMS, "Albums", "Browse full albums", isGrid = true, artworkUri = albumsArt)
                        )
                    }
                    paginateList(items, page, pageSize)
                }
                NODE_ALBUMS -> {
                    val albums = catalogRepo.getAlbums(offlineOnly, pinnedAlbums)
                        .ifEmpty { catalogRepo.getAlbums(false) }
                    if (albums.isEmpty()) {
                        paginateList(
                            listOf(
                                playableActionNode(
                                    ACTION_FULL_SHUFFLE,
                                    "Full Library Shuffle",
                                    "Shuffle all tracks in library",
                                    artworkUri = fullShuffleArt
                                )
                            ),
                            page,
                            pageSize
                        )
                    } else {
                        paginateList(albums, page, pageSize).map { a ->
                            val artId = a.artworkId ?: a.id
                            val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_albums")
                            browsableNode("album_${a.id}", a.title, "${a.artistName} • ${a.trackCount} tracks", isGrid = true, artworkUri = artUri)
                        }
                    }
                }
                NODE_ARTISTS -> {
                    val artists = catalogRepo.getArtists(offlineOnly)
                        .ifEmpty { catalogRepo.getArtists(false) }
                    if (artists.isEmpty()) {
                        paginateList(
                            listOf(
                                playableActionNode(
                                    ACTION_FULL_SHUFFLE,
                                    "Full Library Shuffle",
                                    "Shuffle all tracks in library",
                                    artworkUri = fullShuffleArt
                                )
                            ),
                            page,
                            pageSize
                        )
                    } else {
                        val pagedArtists = paginateList(artists, page, pageSize)
                        val albumsByArtistId = catalogRepo.getAlbums(false).groupBy { it.artistId }
                        val artistsNeedingTrackArt = pagedArtists.filter { art ->
                            art.artworkId == null && albumsByArtistId[art.id].isNullOrEmpty()
                        }
                        val fallbackTrackArtByArtistId = mutableMapOf<String, String>()
                        if (artistsNeedingTrackArt.isNotEmpty()) {
                            val neededById = artistsNeedingTrackArt.associateBy { it.id }
                            val neededByName = artistsNeedingTrackArt.associateBy { it.name.lowercase().trim() }
                            for (track in catalogRepo.getTracks(false)) {
                                if (fallbackTrackArtByArtistId.size >= artistsNeedingTrackArt.size) break
                                val artId = track.artworkId ?: track.albumId ?: continue
                                val matched = neededById[track.artistId]
                                    ?: neededByName[track.artistName.lowercase().trim()]
                                    ?: neededByName[track.albumArtistName.lowercase().trim()]
                                if (matched != null && matched.id !in fallbackTrackArtByArtistId) {
                                    fallbackTrackArtByArtistId[matched.id] = artId
                                }
                            }
                        }
                        pagedArtists.map { art ->
                            val fallbackArtId = albumsByArtistId[art.id]?.firstOrNull()?.let { it.artworkId ?: it.id }
                                ?: fallbackTrackArtByArtistId[art.id]
                            val artId = art.artworkId ?: fallbackArtId ?: art.id
                            val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_artists")
                            browsableNode("artist_${art.id}", art.name, "${art.albumCount} albums", isGrid = false, artworkUri = artUri)
                        }
                    }
                }
                NODE_PLAYLISTS -> {
                    val playlists = catalogRepo.getPlaylists(offlineOnly, pinnedPlaylists)
                        .ifEmpty { catalogRepo.getPlaylists(false) }
                    if (playlists.isEmpty()) {
                        paginateList(
                            listOf(
                                playableActionNode(
                                    ACTION_FULL_SHUFFLE,
                                    "Full Library Shuffle",
                                    "Shuffle all tracks in library",
                                    artworkUri = fullShuffleArt
                                )
                            ),
                            page,
                            pageSize
                        )
                    } else {
                        paginateList(playlists, page, pageSize).map { pl ->
                            val playlistTracks = catalogRepo.getPlaylistTracksOrdered(pl.id, offlineOnly)
                                .ifEmpty { catalogRepo.getPlaylistTracksOrdered(pl.id, false) }
                            val trackCount = playlistTracks.size.takeIf { it > 0 } ?: pl.trackCount
                            val fallbackTrackArtId = playlistTracks.firstOrNull { !it.artworkId.isNullOrBlank() || !it.albumId.isNullOrBlank() }
                                ?.let { it.artworkId ?: it.albumId }
                            val artId = if (pl.artworkId != null && pl.artworkId != pl.id) {
                                pl.artworkId
                            } else {
                                fallbackTrackArtId ?: pl.artworkId ?: pl.id
                            }
                            val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_playlists")
                            browsableNode("playlist_${pl.id}", pl.name, "$trackCount tracks", isGrid = true, artworkUri = artUri)
                        }
                    }
                }
                NODE_TAB_OFFLINE -> {
                    val cachedPlaylists = catalogRepo.getPlaylists(offlineOnly = true, pinnedPlaylistIds = pinnedPlaylists)
                    val cachedAlbums = catalogRepo.getAlbums(offlineOnly = true, pinnedAlbumIds = pinnedAlbums)
                    val cachedTracks = catalogRepo.getTracks(offlineOnly = true).take(100)
                    if (cachedPlaylists.isEmpty() && cachedAlbums.isEmpty() && cachedTracks.isEmpty()) {
                        val fallbackItems = mutableListOf(
                            playableActionNode(
                                ACTION_FULL_SHUFFLE,
                                "Stream & Auto-Cache Shuffle",
                                "Tracks automatically cache for offline playback as you listen",
                                artworkUri = fullShuffleArt
                            )
                        )
                        catalogRepo.getAlbums(false).take(8).forEach { a ->
                            val artId = a.artworkId ?: a.id
                            val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_albums")
                            fallbackItems.add(browsableNode("album_${a.id}", a.title, "${a.artistName} • ${a.trackCount} tracks", isGrid = true, artworkUri = artUri))
                        }
                        paginateList(fallbackItems, page, pageSize)
                    } else {
                        val allEntries = buildList<Any>(cachedPlaylists.size + cachedAlbums.size + cachedTracks.size) {
                            addAll(cachedPlaylists)
                            addAll(cachedAlbums)
                            addAll(cachedTracks)
                        }
                        paginateList(allEntries, page, pageSize).mapNotNull { entry ->
                            when (entry) {
                                is Playlist -> {
                                    val playlistTracks = catalogRepo.getPlaylistTracksOrdered(entry.id, offlineOnly = true)
                                        .ifEmpty { catalogRepo.getPlaylistTracksOrdered(entry.id, false) }
                                    val trackCount = playlistTracks.size.takeIf { it > 0 } ?: entry.trackCount
                                    val fallbackTrackArtId = playlistTracks.firstOrNull { !it.artworkId.isNullOrBlank() || !it.albumId.isNullOrBlank() }
                                        ?.let { it.artworkId ?: it.albumId }
                                    val artId = if (entry.artworkId != null && entry.artworkId != entry.id) {
                                        entry.artworkId
                                    } else {
                                        fallbackTrackArtId ?: entry.artworkId ?: entry.id
                                    }
                                    val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                        ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_playlists")
                                    browsableNode("playlist_${entry.id}", entry.name, "Cached Playlist • $trackCount tracks", isGrid = true, artworkUri = artUri)
                                }
                                is Album -> {
                                    val artId = entry.artworkId ?: entry.id
                                    val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                        ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_albums")
                                    browsableNode("album_${entry.id}", entry.title, "Cached Album • ${entry.artistName}", isGrid = true, artworkUri = artUri)
                                }
                                is Track -> {
                                    val artId = resolveBrowseTrackArtworkId(entry)
                                    val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                    playableActionNode("offline_track_${entry.id}", entry.title, entry.artistName, artworkUri = artUri)
                                }
                                else -> null
                            }
                        }
                    }
                }
                else -> {
                    rememberBrowsedCollectionNode(parentId)
                    val items = when {
                        parentId.startsWith("album_") -> {
                            val albumId = parentId.removePrefix("album_")
                            val tracks = catalogRepo.getAlbumTracksOrdered(albumId, offlineOnly)
                                .ifEmpty { catalogRepo.getAlbumTracksOrdered(albumId, false) }
                            buildCollectionChildren(isPlaylist = false, collectionId = albumId, tracks = tracks)
                        }
                        parentId.startsWith("playlist_") -> {
                            val playlistId = parentId.removePrefix("playlist_")
                            val tracks = catalogRepo.getPlaylistTracksOrdered(playlistId, offlineOnly)
                                .ifEmpty { catalogRepo.getPlaylistTracksOrdered(playlistId, false) }
                            if (tracks.isEmpty() && activeConfig != null && !activeConfig.isDemo) {
                                engineScope?.launch(Dispatchers.IO) {
                                    val provider = activeConfig.resolveProvider(jellyfinProvider, navidromeProvider)
                                    val loaded = runCatching {
                                        catalogRepo.ensurePlaylistTracksLoaded(provider, activeConfig, playlistId, offlineOnly)
                                    }.getOrDefault(emptyList())
                                    if (loaded.isNotEmpty()) {
                                        withContext(Dispatchers.Main) {
                                            mediaLibrarySession?.notifyChildrenChanged(parentId, Int.MAX_VALUE, null)
                                        }
                                    }
                                }
                            }
                            buildCollectionChildren(isPlaylist = true, collectionId = playlistId, tracks = tracks)
                        }
                        parentId.startsWith("artist_") -> {
                            val artistId = parentId.removePrefix("artist_")
                            val artistAlbums = catalogRepo.getAlbums(offlineOnly, pinnedAlbums).filter { it.artistId == artistId }
                                .ifEmpty { catalogRepo.getAlbums(false).filter { it.artistId == artistId } }
                            if (artistAlbums.isNotEmpty()) {
                                artistAlbums.map { a ->
                                    val artId = a.artworkId ?: a.id
                                    val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                    browsableNode("album_${a.id}", a.title, "${a.artistName} • ${a.trackCount} tracks", isGrid = true, artworkUri = artUri)
                                }
                            } else {
                                val tracks = catalogRepo.getArtistTracks(artistId, offlineOnly)
                                    .ifEmpty { catalogRepo.getArtistTracks(artistId, false) }
                                tracks.map { t ->
                                    val artId = resolveBrowseTrackArtworkId(t)
                                    val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                                    playableTrackNode(t, artUri)
                                }
                            }
                        }
                        else -> emptyList()
                    }
                    paginateList(items, page, pageSize)
                }
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            val batch = resolveMediaItemsInternal(mediaItems)
            if (batch.preservedTrackId != null) {
                autoAddPreservation.arm(
                    preservedTrackId = batch.preservedTrackId,
                    wasPlaying = batch.preservedWasPlaying,
                    suppressPlay = !batch.preservedWasPlaying
                )
            } else {
                val firstItem = batch.items.firstOrNull()
                if (engine != null && firstItem != null && player?.currentMediaItem?.mediaId == firstItem.mediaId) {
                    autoAddPreservation.arm(
                        preservedTrackId = firstItem.mediaId,
                        wasPlaying = PlaybackQueueController.shared.state.value.isPlaying,
                        suppressPlay = false
                    )
                }
            }
            return Futures.immediateFuture(batch.items)
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val previousMediaId = player?.currentMediaItem?.mediaId
            val batch = resolveMediaItemsInternal(mediaItems)
            if (batch.preservedTrackId != null) {
                autoAddPreservation.arm(
                    preservedTrackId = batch.preservedTrackId,
                    wasPlaying = batch.preservedWasPlaying,
                    suppressPlay = !batch.preservedWasPlaying
                )
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(
                        batch.items,
                        0,
                        batch.preservedPosMs
                    )
                )
            }
            val firstItem = batch.items.firstOrNull()
            val unifiedEngine = engine
            if (unifiedEngine != null && firstItem != null && player?.currentMediaItem?.mediaId == firstItem.mediaId) {
                val snap = PlaybackQueueController.shared.state.value
                autoAddPreservation.arm(
                    preservedTrackId = firstItem.mediaId,
                    wasPlaying = snap.isPlaying,
                    suppressPlay = false
                )
                val preservedStartPos = if (previousMediaId == firstItem.mediaId) {
                    unifiedEngine.currentTrackPositionMs()
                } else {
                    0L
                }
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(
                        batch.items,
                        0,
                        preservedStartPos
                    )
                )
            }
            val resolvedIndex = if (startIndex == C.INDEX_UNSET) {
                0
            } else {
                startIndex.coerceIn(0, maxOf(0, batch.items.lastIndex))
            }
            val resolvedPosition = if (startPositionMs == C.TIME_UNSET) 0L else startPositionMs.coerceAtLeast(0L)
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(
                    batch.items,
                    resolvedIndex,
                    resolvedPosition
                )
            )
        }

        private fun resolveMediaItemsInternal(
            mediaItems: List<MediaItem>
        ): ResolvedMediaBatch {
            val config = ServerConfigRepository.shared.activeConfig.value ?: DemoMusicProvider.demoServerConfig
            val catalogRepo = OpenPlayerCatalogRepository.shared
            val cacheManager = DualTierCacheManager.shared
            val offlineOnly = cacheManager.qualityConfig.value.offlineOnlyMode
            val resolvedItems = mutableListOf<MediaItem>()
            var preservedTrackId: String? = null
            var preservedPosMs = 0L
            var preservedWasPlaying = false
            android.util.Log.d("OpenPlayerMediaLibrary", "onAddMediaItems: ${mediaItems.map { it.mediaId }}")

            for (requested in mediaItems) {
                val mediaId = requested.mediaId
                val searchQuery = requested.requestMetadata.searchQuery?.trim()
                val unifiedEngine = engine

                when {
                    searchQuery != null -> {
                        val tracks = if (searchQuery.isEmpty()) {
                            catalogRepo.getFullLibraryShuffle(offlineOnly = offlineOnly)
                                .ifEmpty { catalogRepo.getFullLibraryShuffle(offlineOnly = false) }
                        } else {
                            catalogRepo.searchCatalog(searchQuery, offlineOnly = offlineOnly)
                                .ifEmpty { catalogRepo.searchCatalog(searchQuery, offlineOnly = false) }
                                .ifEmpty { catalogRepo.getFullLibraryShuffle(offlineOnly = false) }
                        }
                        if (unifiedEngine != null && tracks.isNotEmpty() && config != null) {
                            PlaybackQueueController.shared.playTrackList(
                                tracks = tracks,
                                startIndex = 0,
                                sourceType = QueueSourceType.CUSTOM,
                                sourceTitle = if (searchQuery.isEmpty()) "Shuffle All" else "Search: $searchQuery"
                            )
                            val currentTarget = PlaybackQueueController.shared.state.value.currentTrack ?: tracks.first()
                            val first = unifiedEngine.buildMediaItem(currentTarget)
                            if (first != null) resolvedItems.add(first)
                            continue
                        }
                    }
                    mediaId.startsWith("track_") -> {
                        val trackId = mediaId.removePrefix("track_")
                        val clicked = catalogRepo.getTracks(offlineOnly).firstOrNull { it.id == trackId }
                            ?: catalogRepo.getTracks(false).firstOrNull { it.id == trackId }
                            ?: catalogRepo.getFavoriteTracks(false).firstOrNull { it.id == trackId }
                            ?: catalogRepo.getPlaylists().firstNotNullOfOrNull { pl ->
                                catalogRepo.getPlaylistTracksOrdered(pl.id, false).firstOrNull { it.id == trackId }
                            }
                        if (clicked != null) {
                            val albumId = clicked.albumId
                            val albumTracks = if (albumId != null) {
                                catalogRepo.getAlbumTracksOrdered(albumId, offlineOnly)
                                    .ifEmpty { catalogRepo.getAlbumTracksOrdered(albumId, false) }
                            } else emptyList()
                            val idx = albumTracks.indexOfFirst { it.id == trackId }
                            val tracksToLoad = if (albumTracks.isNotEmpty() && idx >= 0) albumTracks else listOf(clicked)
                            val startIdx = if (idx >= 0) idx else 0

                            if (albumId != null) {
                                val alb = catalogRepo.getAlbums(offlineOnly).firstOrNull { it.id == albumId }
                                    ?: catalogRepo.getAlbums(false).firstOrNull { it.id == albumId }
                                if (alb != null) {
                                    val albumArtId = alb.artworkId?.takeIf { it.isNotBlank() && it != alb.id }
                                        ?: clicked.artworkId?.takeIf { it.isNotBlank() }
                                        ?: albumTracks.firstOrNull { !it.artworkId.isNullOrBlank() }?.artworkId
                                        ?: clicked.albumId?.takeIf { it.isNotBlank() }
                                        ?: alb.artworkId
                                        ?: alb.id
                                    engineScope?.launch {
                                        catalogRepo.recordPlayedCollection(alb.id, "ALBUM", alb.title, alb.artistName, albumArtId)
                                        mediaLibrarySession?.notifyChildrenChanged(NODE_TAB_HOME, Int.MAX_VALUE, null)
                                    }
                                }
                            }

                            if (unifiedEngine != null && config != null) {
                                val outcome = PlaybackQueueController.shared.handleTrackTap(
                                    tappedTrack = clicked,
                                    fallbackTracks = tracksToLoad,
                                    fallbackStartIndex = startIdx,
                                    sourceType = if (albumId != null) QueueSourceType.ALBUM else QueueSourceType.CUSTOM,
                                    sourceTitle = clicked.albumTitle
                                )
                                val snap = PlaybackQueueController.shared.state.value
                                val currentTarget = snap.currentTrack ?: clicked
                                if (outcome == TrackTapOutcome.ADDED_NEXT_KEPT_PLAYING) {
                                    preservedTrackId = currentTarget.id
                                    preservedPosMs = PlaybackEngineStatus.currentPositionMs() ?: snap.positionMs
                                    preservedWasPlaying = snap.isPlaying
                                }
                                val first = unifiedEngine.buildMediaItem(currentTarget)
                                if (first != null) resolvedItems.add(first)
                                continue
                            }
                        }
                    }
                    mediaId.startsWith("offline_track_") -> {
                        val trackId = mediaId.removePrefix("offline_track_")
                        val clicked = catalogRepo.getTracks(offlineOnly = true).firstOrNull { it.id == trackId }
                            ?: catalogRepo.getTracks(offlineOnly = false).firstOrNull { it.id == trackId }
                        if (clicked != null) {
                            val albumId = clicked.albumId
                            val albumTracks = if (albumId != null) {
                                catalogRepo.getAlbumTracksOrdered(albumId, offlineOnly = true)
                                    .ifEmpty { catalogRepo.getAlbumTracksOrdered(albumId, offlineOnly = false) }
                            } else emptyList()
                            val idx = albumTracks.indexOfFirst { it.id == trackId }
                            val tracksToLoad = if (albumTracks.isNotEmpty() && idx >= 0) albumTracks else listOf(clicked)
                            val startIdx = if (idx >= 0) idx else 0

                            if (albumId != null) {
                                val alb = catalogRepo.getAlbums(false).firstOrNull { it.id == albumId }
                                if (alb != null) {
                                    val albumArtId = alb.artworkId?.takeIf { it.isNotBlank() && it != alb.id }
                                        ?: clicked.artworkId?.takeIf { it.isNotBlank() }
                                        ?: albumTracks.firstOrNull { !it.artworkId.isNullOrBlank() }?.artworkId
                                        ?: clicked.albumId?.takeIf { it.isNotBlank() }
                                        ?: alb.artworkId
                                        ?: alb.id
                                    engineScope?.launch {
                                        catalogRepo.recordPlayedCollection(alb.id, "ALBUM", alb.title, alb.artistName, albumArtId)
                                        mediaLibrarySession?.notifyChildrenChanged(NODE_TAB_HOME, Int.MAX_VALUE, null)
                                    }
                                }
                            }

                            if (unifiedEngine != null && config != null) {
                                val outcome = PlaybackQueueController.shared.handleTrackTap(
                                    tappedTrack = clicked,
                                    fallbackTracks = tracksToLoad,
                                    fallbackStartIndex = startIdx,
                                    sourceType = if (albumId != null) QueueSourceType.ALBUM else QueueSourceType.CUSTOM,
                                    sourceTitle = clicked.albumTitle
                                )
                                val snap = PlaybackQueueController.shared.state.value
                                val currentTarget = snap.currentTrack ?: clicked
                                if (outcome == TrackTapOutcome.ADDED_NEXT_KEPT_PLAYING) {
                                    preservedTrackId = currentTarget.id
                                    preservedPosMs = PlaybackEngineStatus.currentPositionMs() ?: snap.positionMs
                                    preservedWasPlaying = snap.isPlaying
                                }
                                val first = unifiedEngine.buildMediaItem(currentTarget)
                                if (first != null) resolvedItems.add(first)
                                continue
                            }
                        }
                    }
                    parseCollectionAction(mediaId) != null -> {
                        val action = parseCollectionAction(mediaId)!!
                        val (first, _) = resolveCollectionPlayback(
                            catalogRepo = catalogRepo,
                            offlineOnly = offlineOnly,
                            unifiedEngine = unifiedEngine,
                            config = config,
                            isPlaylist = action.isPlaylist,
                            collectionId = action.collectionId,
                            trackIndex = 0,
                            startShuffled = action.shuffle,
                            forceRepeatAll = action.repeatAll,
                            isSingleTrackTap = false
                        )
                        if (first != null) {
                            resolvedItems.add(first)
                            continue
                        }
                    }
                    mediaId.startsWith("album_") -> {
                        val payload = mediaId.removePrefix("album_")
                        val (albumId, trackIndex) = parseCollectionTrackPayload(payload)
                        val (first, outcome) = resolveCollectionPlayback(
                            catalogRepo = catalogRepo,
                            offlineOnly = offlineOnly,
                            unifiedEngine = unifiedEngine,
                            config = config,
                            isPlaylist = false,
                            collectionId = albumId,
                            trackIndex = trackIndex,
                            startShuffled = false,
                            forceRepeatAll = false,
                            isSingleTrackTap = payload.contains("_track_")
                        )
                        if (outcome == TrackTapOutcome.ADDED_NEXT_KEPT_PLAYING) {
                            val snap = PlaybackQueueController.shared.state.value
                            preservedTrackId = snap.currentTrack?.id
                            preservedPosMs = PlaybackEngineStatus.currentPositionMs() ?: snap.positionMs
                            preservedWasPlaying = snap.isPlaying
                        }
                        if (first != null) {
                            resolvedItems.add(first)
                            continue
                        }
                    }
                    mediaId.startsWith("playlist_") -> {
                        val payload = mediaId.removePrefix("playlist_")
                        val (playlistId, trackIndex) = parseCollectionTrackPayload(payload)
                        val (first, outcome) = resolveCollectionPlayback(
                            catalogRepo = catalogRepo,
                            offlineOnly = offlineOnly,
                            unifiedEngine = unifiedEngine,
                            config = config,
                            isPlaylist = true,
                            collectionId = playlistId,
                            trackIndex = trackIndex,
                            startShuffled = false,
                            forceRepeatAll = false,
                            isSingleTrackTap = payload.contains("_track_")
                        )
                        if (outcome == TrackTapOutcome.ADDED_NEXT_KEPT_PLAYING) {
                            val snap = PlaybackQueueController.shared.state.value
                            preservedTrackId = snap.currentTrack?.id
                            preservedPosMs = PlaybackEngineStatus.currentPositionMs() ?: snap.positionMs
                            preservedWasPlaying = snap.isPlaying
                        }
                        if (first != null) {
                            resolvedItems.add(first)
                            continue
                        }
                    }
                    mediaId.startsWith("artist_") -> {
                        val artistId = mediaId.removePrefix("artist_")
                        val tracks = catalogRepo.getArtistTracks(artistId, offlineOnly)
                            .ifEmpty { catalogRepo.getArtistTracks(artistId, false) }
                        val art = catalogRepo.getArtists(false).firstOrNull { it.id == artistId }
                        if (unifiedEngine != null && tracks.isNotEmpty() && config != null) {
                            PlaybackQueueController.shared.playTrackList(
                                tracks = tracks,
                                startIndex = 0,
                                sourceType = QueueSourceType.ARTIST_SHUFFLE,
                                sourceTitle = art?.name ?: "Artist"
                            )
                            val currentTarget = PlaybackQueueController.shared.state.value.currentTrack ?: tracks.first()
                            val first = unifiedEngine.buildMediaItem(currentTarget)
                            if (first != null) resolvedItems.add(first)
                            continue
                        }
                    }
                    mediaId.startsWith("genre_") -> {
                        val genre = mediaId.removePrefix("genre_")
                        val tracks = catalogRepo.getGenreShuffle(setOf(genre), offlineOnly = offlineOnly)
                            .ifEmpty { catalogRepo.getGenreShuffle(setOf(genre), offlineOnly = false) }
                            .ifEmpty { catalogRepo.getFullLibraryShuffle(offlineOnly = false) }
                        if (unifiedEngine != null && tracks.isNotEmpty() && config != null) {
                            PlaybackQueueController.shared.playTrackList(
                                tracks = tracks,
                                startIndex = 0,
                                startShuffled = true,
                                sourceType = QueueSourceType.GENRE_SHUFFLE,
                                sourceTitle = "Genre: $genre"
                            )
                            val currentTarget = PlaybackQueueController.shared.state.value.currentTrack ?: tracks.first()
                            val first = unifiedEngine.buildMediaItem(currentTarget)
                            if (first != null) resolvedItems.add(first)
                            continue
                        }
                    }
                    mediaId.startsWith("action_decade_") -> {
                        val decade = mediaId.removePrefix("action_decade_").toIntOrNull() ?: 2020
                        val tracks = catalogRepo.getDecadeShuffle(setOf(decade), offlineOnly = offlineOnly)
                            .ifEmpty { catalogRepo.getDecadeShuffle(setOf(decade), offlineOnly = false) }
                            .ifEmpty { catalogRepo.getFullLibraryShuffle(offlineOnly = false) }
                        if (unifiedEngine != null && tracks.isNotEmpty() && config != null) {
                            PlaybackQueueController.shared.playTrackList(
                                tracks = tracks,
                                startIndex = 0,
                                startShuffled = true,
                                sourceType = QueueSourceType.DECADE_SHUFFLE,
                                sourceTitle = "Decade: ${decade}s"
                            )
                            val currentTarget = PlaybackQueueController.shared.state.value.currentTrack ?: tracks.first()
                            val first = unifiedEngine.buildMediaItem(currentTarget)
                            if (first != null) resolvedItems.add(first)
                            continue
                        }
                    }
                    mediaId == ACTION_FULL_SHUFFLE -> {
                        val tracks = catalogRepo.getFullLibraryShuffle(offlineOnly = offlineOnly)
                            .ifEmpty { catalogRepo.getFullLibraryShuffle(offlineOnly = false) }
                        if (unifiedEngine != null && tracks.isNotEmpty() && config != null) {
                            PlaybackQueueController.shared.playTrackList(
                                tracks = tracks,
                                startIndex = 0,
                                startShuffled = true,
                                sourceType = QueueSourceType.FULL_LIBRARY_SHUFFLE,
                                sourceTitle = "Full Library Shuffle"
                            )
                            val currentTarget = PlaybackQueueController.shared.state.value.currentTrack ?: tracks.first()
                            val first = unifiedEngine.buildMediaItem(currentTarget)
                            if (first != null) resolvedItems.add(first)
                            continue
                        }
                    }
                    mediaId == ACTION_FAVORITES_SHUFFLE -> {
                        val tracks = catalogRepo.getFavoriteShuffle(offlineOnly = offlineOnly)
                            .ifEmpty { catalogRepo.getFavoriteShuffle(offlineOnly = false) }
                            .ifEmpty { catalogRepo.getFullLibraryShuffle(offlineOnly = false) }
                        if (unifiedEngine != null && tracks.isNotEmpty() && config != null) {
                            PlaybackQueueController.shared.playTrackList(
                                tracks = tracks,
                                startIndex = 0,
                                startShuffled = true,
                                sourceType = QueueSourceType.FAVORITES,
                                sourceTitle = "Favorites Shuffle"
                            )
                            val currentTarget = PlaybackQueueController.shared.state.value.currentTrack ?: tracks.first()
                            val first = unifiedEngine.buildMediaItem(currentTarget)
                            if (first != null) resolvedItems.add(first)
                            continue
                        }
                    }
                    mediaId == ACTION_PARTY_JAM -> {
                        val snap = PlaybackQueueController.shared.state.value
                        val jamQueue = snap.queue.map { it.track }
                        val tracks = jamQueue
                            .ifEmpty { catalogRepo.getFullLibraryShuffle(offlineOnly = offlineOnly) }
                            .ifEmpty { catalogRepo.getFullLibraryShuffle(offlineOnly = false) }
                        if (unifiedEngine != null && tracks.isNotEmpty() && config != null) {
                            val currentTarget = snap.currentTrack ?: tracks.first()
                            if (snap.currentTrack != null) {
                                if (!snap.isPlaying) {
                                    PlaybackQueueController.shared.play()
                                }
                                preservedTrackId = currentTarget.id
                                preservedPosMs = unifiedEngine.currentTrackPositionMs()
                                preservedWasPlaying = true
                            }
                            val first = unifiedEngine.buildMediaItem(currentTarget)
                            if (first != null) resolvedItems.add(first)
                            continue
                        }
                    }
                    mediaId == ACTION_LAUNCH_SETUP -> {
                        runCatching {
                            val pending = buildSignInPendingIntent(openSetup = true)
                            if (android.os.Build.VERSION.SDK_INT >= 34) {
                                val options = android.app.ActivityOptions.makeBasic()
                                    .setPendingIntentBackgroundActivityStartMode(
                                        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                                    )
                                    .toBundle()
                                pending.send(this@OpenPlayerMediaLibraryService, 0, null, null, null, null, options)
                            } else {
                                pending.send()
                            }
                        }
                        val fallbackTracks = catalogRepo.getFullLibraryShuffle(offlineOnly = false)
                        if (unifiedEngine != null && fallbackTracks.isNotEmpty() && config != null) {
                            PlaybackQueueController.shared.playTrackList(
                                tracks = fallbackTracks,
                                startIndex = 0,
                                sourceType = QueueSourceType.FULL_LIBRARY_SHUFFLE,
                                sourceTitle = "Full Library Shuffle"
                            )
                            val currentTarget = PlaybackQueueController.shared.state.value.currentTrack ?: fallbackTracks.first()
                            val first = unifiedEngine.buildMediaItem(currentTarget)
                            if (first != null) resolvedItems.add(first)
                        }
                        continue
                    }
                    else -> {
                        if (requested.localConfiguration != null) {
                            resolvedItems.add(requested)
                        } else if (unifiedEngine != null && config != null) {
                            val fallbackTracks = catalogRepo.getFullLibraryShuffle(offlineOnly = false)
                            if (fallbackTracks.isNotEmpty()) {
                                PlaybackQueueController.shared.playTrackList(
                                    tracks = fallbackTracks,
                                    startIndex = 0,
                                    sourceType = QueueSourceType.FULL_LIBRARY_SHUFFLE,
                                    sourceTitle = "Full Library Shuffle"
                                )
                                val currentTarget = PlaybackQueueController.shared.state.value.currentTrack ?: fallbackTracks.first()
                                val first = unifiedEngine.buildMediaItem(currentTarget)
                                if (first != null) resolvedItems.add(first)
                            }
                        }
                    }
                }
            }
            return ResolvedMediaBatch(
                items = resolvedItems,
                preservedTrackId = preservedTrackId,
                preservedPosMs = preservedPosMs,
                preservedWasPlaying = preservedWasPlaying
            )
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val queue = PlaybackQueueController.shared
            val currentItem = queue.state.value.currentItem
            val currentTrack = currentItem?.track
            val currentPos = queue.state.value.positionMs
            val unifiedEngine = engine
            android.util.Log.d("OpenPlayerMediaLibrary", "onPlaybackResumption called from ${controller.packageName}: track=${currentTrack?.title} pos=$currentPos")

            if (currentTrack != null && unifiedEngine != null) {
                val prepared = unifiedEngine.prepareResumptionItem(
                    track = currentTrack,
                    queueItemId = currentItem.queueItemId,
                    savedPositionMs = currentPos
                )
                if (prepared != null) {
                    val (mediaItem, playerStartPos) = prepared
                    return Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(
                            listOf(mediaItem),
                            0,
                            playerStartPos
                        )
                    )
                }
            } else if (unifiedEngine != null) {
                val fallbackTracks = OpenPlayerCatalogRepository.shared.getFullLibraryShuffle(limit = 50)
                if (fallbackTracks.isNotEmpty()) {
                    queue.playTrackList(
                        tracks = fallbackTracks,
                        startShuffled = true,
                        sourceType = QueueSourceType.FULL_LIBRARY_SHUFFLE,
                        sourceTitle = "Shuffle All"
                    )
                    val currentTarget = queue.state.value.currentTrack ?: fallbackTracks.first()
                    val firstItem = unifiedEngine.buildMediaItem(currentTarget)
                    if (firstItem != null) {
                        if (player?.currentMediaItem?.mediaId == firstItem.mediaId) {
                            autoAddPreservation.arm(
                                preservedTrackId = firstItem.mediaId,
                                wasPlaying = true,
                                suppressPlay = false
                            )
                        }
                        return Futures.immediateFuture(
                            MediaSession.MediaItemsWithStartPosition(listOf(firstItem), 0, 0L)
                        )
                    }
                }
            }
            return Futures.immediateFailedFuture(UnsupportedOperationException("No playback session to resume"))
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                CUSTOM_ACTION_TOGGLE_FAVORITE -> {
                    toggleCurrentTrackFavorite()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CUSTOM_ACTION_TOGGLE_SHUFFLE -> {
                    val queue = PlaybackQueueController.shared
                    queue.setShuffleEnabled(!queue.state.value.shuffleEnabled)
                    updateCustomLayout()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                CUSTOM_ACTION_CYCLE_REPEAT -> {
                    PlaybackQueueController.shared.cycleRepeatMode()
                    updateCustomLayout()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onSetRating(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            rating: androidx.media3.common.Rating
        ): ListenableFuture<SessionResult> {
            val isFav = if (rating is HeartRating) rating.isHeart else null
            if (isFav != null) {
                setFavoriteForCurrentTrack(isFav)
            } else {
                toggleCurrentTrackFavorite()
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onSetRating(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaId: String,
            rating: androidx.media3.common.Rating
        ): ListenableFuture<SessionResult> {
            val trackId = when {
                mediaId.contains("_track_") -> mediaId.substringAfter("_track_").substringAfter("_")
                else -> mediaId.removePrefix("track_").removePrefix("offline_track_")
            }
            val track = OpenPlayerCatalogRepository.shared.getTracks().firstOrNull { it.id == trackId }
            val newFav = if (rating is HeartRating) rating.isHeart else !(track?.isFavorite ?: false)
            if (track != null) {
                setTrackFavorite(track, newFav)
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<Void>> {
            val catalogRepo = OpenPlayerCatalogRepository.shared
            val offlineOnly = DualTierCacheManager.shared.qualityConfig.value.offlineOnlyMode
            val results = buildSearchResults(catalogRepo, query, offlineOnly)
            session.notifySearchResultChanged(browser, query, results.size, params)
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val catalogRepo = OpenPlayerCatalogRepository.shared
            val offlineOnly = DualTierCacheManager.shared.qualityConfig.value.offlineOnlyMode
            val results = buildSearchResults(catalogRepo, query, offlineOnly)
            val paged = paginateList(results, page, pageSize)
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(paged), params))
        }

        private fun buildSearchResults(
            catalogRepo: OpenPlayerCatalogRepository,
            query: String,
            offlineOnly: Boolean
        ): List<MediaItem> {
            val q = query.trim().lowercase()
            if (q.isBlank()) return emptyList()

            val pinnedPlaylists = DualTierCacheManager.shared.pinnedPlaylists.value
            val pinnedAlbums = DualTierCacheManager.shared.pinnedAlbums.value

            // 1. Matching Playlists
            val matchingPlaylists = catalogRepo.getPlaylists(offlineOnly, pinnedPlaylists)
                .filter { it.name.lowercase().contains(q) }
                .take(10)
                .map { pl ->
                    val playlistTracks = catalogRepo.getPlaylistTracksOrdered(pl.id, offlineOnly)
                        .ifEmpty { catalogRepo.getPlaylistTracksOrdered(pl.id, false) }
                    val trackCount = playlistTracks.size.takeIf { it > 0 } ?: pl.trackCount
                    val fallbackTrackArtId = playlistTracks.firstOrNull { !it.artworkId.isNullOrBlank() || !it.albumId.isNullOrBlank() }
                        ?.let { it.artworkId ?: it.albumId }
                    val artId = if (pl.artworkId != null && pl.artworkId != pl.id) {
                        pl.artworkId
                    } else {
                        fallbackTrackArtId ?: pl.artworkId ?: pl.id
                    }
                    val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                        ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_playlists")
                    browsableNode("playlist_${pl.id}", pl.name, "Playlist • $trackCount tracks", isGrid = false, artworkUri = artUri)
                }

            // 2. Matching Artists
            val matchingArtists = catalogRepo.getArtists(offlineOnly)
                .filter { it.name.lowercase().contains(q) }
                .take(10)
                .map { art ->
                    val fallbackArtId = catalogRepo.getAlbums(offlineOnly, pinnedAlbums).firstOrNull { it.artistId == art.id }?.let { it.artworkId ?: it.id }
                        ?: catalogRepo.getArtistTracks(art.id, offlineOnly).firstOrNull()?.let { it.artworkId ?: it.albumId }
                    val artId = art.artworkId ?: fallbackArtId ?: art.id
                    val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                        ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_artists")
                    browsableNode("artist_${art.id}", art.name, "Artist • ${art.albumCount} albums", isGrid = false, artworkUri = artUri)
                }

            // 3. Matching Albums
            val matchingAlbums = catalogRepo.getAlbums(offlineOnly, pinnedAlbums)
                .filter { it.title.lowercase().contains(q) || it.artistName.lowercase().contains(q) }
                .take(15)
                .map { a ->
                    val artId = a.artworkId ?: a.id
                    val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                        ?: ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_albums")
                    browsableNode("album_${a.id}", a.title, "Album • ${a.artistName}", isGrid = false, artworkUri = artUri)
                }

            // 4. Matching Tracks
            val matchingTracks = catalogRepo.searchCatalog(q, offlineOnly)
                .take(30)
                .map { t ->
                    val artId = resolveBrowseTrackArtworkId(t)
                    val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                    playableTrackNode(t, artUri)
                }

            return matchingPlaylists + matchingArtists + matchingAlbums + matchingTracks
        }

        private fun browsableNode(
            id: String,
            title: String,
            subtitle: String,
            isGrid: Boolean,
            artworkUri: Uri? = null
        ): MediaItem {
            val extras = Bundle().apply {
                putInt(
                    EXTRA_CONTENT_STYLE_BROWSABLE,
                    if (isGrid) CONTENT_STYLE_GRID else CONTENT_STYLE_LIST
                )
            }
            val metadataBuilder = MediaMetadata.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setExtras(extras)
            if (artworkUri != null) {
                metadataBuilder.setArtworkUri(artworkUri)
            }
            return MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(metadataBuilder.build())
                .build()
        }

        private fun playableActionNode(
            id: String,
            title: String,
            subtitle: String,
            artworkUri: Uri? = null
        ): MediaItem {
            val extras = Bundle().apply {
                putInt(EXTRA_CONTENT_STYLE_PLAYABLE, CONTENT_STYLE_LIST)
            }
            val metadataBuilder = MediaMetadata.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setExtras(extras)
            if (artworkUri != null) {
                metadataBuilder.setArtworkUri(artworkUri)
            }
            return MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(metadataBuilder.build())
                .build()
        }

        private fun playableTrackNode(
            track: Track,
            artworkUri: Uri?,
            mediaId: String = "track_${track.id}"
        ): MediaItem {
            val extras = Bundle().apply {
                putInt(EXTRA_CONTENT_STYLE_PLAYABLE, CONTENT_STYLE_LIST)
            }
            val metadataBuilder = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artistName)
                .setAlbumTitle(track.albumTitle)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setExtras(extras)
                .apply {
                    if (track.durationMs > 0L) setDurationMs(track.durationMs)
                }
            if (artworkUri != null) {
                metadataBuilder.setArtworkUri(artworkUri)
            }
            return MediaItem.Builder()
                .setMediaId(mediaId)
                .setMediaMetadata(metadataBuilder.build())
                .build()
        }

        private fun buildRootTabNodes(): List<MediaItem> = listOf(
            browsableNode(NODE_TAB_HOME, "Mixes", "Shuffle All, Favorites and Last Played", isGrid = true, artworkUri = tabIconUri(R.drawable.ic_tab_mixes)),
            browsableNode(NODE_TAB_SHUFFLES, "Shuffles", "By Genre and Decade", isGrid = true, artworkUri = tabIconUri(R.drawable.ic_tab_shuffles)),
            browsableNode(NODE_TAB_LIBRARY, "Library", "Playlists, Artists and Albums", isGrid = false, artworkUri = tabIconUri(R.drawable.ic_tab_library)),
            browsableNode(NODE_TAB_OFFLINE, "Offline", "Pinned and Cached Music", isGrid = false, artworkUri = tabIconUri(R.drawable.ic_tab_offline))
        )

        private fun buildRootTabItem(nodeId: String): MediaItem? = when (nodeId) {
            NODE_TAB_HOME -> browsableNode(NODE_TAB_HOME, "Mixes", "Shuffle All, Favorites and Last Played", isGrid = true, artworkUri = tabIconUri(R.drawable.ic_tab_mixes))
            NODE_TAB_SHUFFLES -> browsableNode(NODE_TAB_SHUFFLES, "Shuffles", "By Genre and Decade", isGrid = true, artworkUri = tabIconUri(R.drawable.ic_tab_shuffles))
            NODE_TAB_LIBRARY -> browsableNode(NODE_TAB_LIBRARY, "Library", "Playlists, Artists and Albums", isGrid = false, artworkUri = tabIconUri(R.drawable.ic_tab_library))
            NODE_TAB_OFFLINE -> browsableNode(NODE_TAB_OFFLINE, "Offline", "Pinned and Cached Music", isGrid = false, artworkUri = tabIconUri(R.drawable.ic_tab_offline))
            else -> null
        }

        private fun buildCollectionActionItem(action: ParsedCollectionAction, trackCount: Int): MediaItem {
            val countSuffix = if (trackCount > 0) "all $trackCount tracks" else "tracks"
            return when {
                action.shuffle -> playableActionNode(
                    id = action.mediaId,
                    title = if (action.isPlaylist) "Shuffle Playlist" else "Shuffle Album",
                    subtitle = "Shuffle $countSuffix",
                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_full_shuffle")
                )
                else -> playableActionNode(
                    id = action.mediaId,
                    title = "Repeat All",
                    subtitle = "Play & repeat $countSuffix",
                    artworkUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, "icon_repeat_all")
                )
            }
        }

        private fun buildCollectionChildren(
            isPlaylist: Boolean,
            collectionId: String,
            tracks: List<Track>
        ): List<MediaItem> {
            if (tracks.isEmpty()) return emptyList()
            val shuffleId = if (isPlaylist) {
                "$PREFIX_ACTION_PLAYLIST_SHUFFLE$collectionId"
            } else {
                "$PREFIX_ACTION_ALBUM_SHUFFLE$collectionId"
            }
            val repeatId = if (isPlaylist) {
                "$PREFIX_ACTION_PLAYLIST_REPEAT_ALL$collectionId"
            } else {
                "$PREFIX_ACTION_ALBUM_REPEAT_ALL$collectionId"
            }
            val prefix = if (isPlaylist) "playlist" else "album"
            val actionItems = listOf(
                buildCollectionActionItem(
                    ParsedCollectionAction(shuffleId, isPlaylist = isPlaylist, collectionId = collectionId, shuffle = true, repeatAll = false),
                    tracks.size
                ),
                buildCollectionActionItem(
                    ParsedCollectionAction(repeatId, isPlaylist = isPlaylist, collectionId = collectionId, shuffle = false, repeatAll = true),
                    tracks.size
                )
            )
            val trackItems = tracks.mapIndexed { idx, t ->
                val artId = resolveBrowseTrackArtworkId(t)
                val artUri = ArtworkContentProvider.getArtworkContentUri(this@OpenPlayerMediaLibraryService, artId)
                playableTrackNode(t, artUri, mediaId = "${prefix}_${collectionId}_track_${idx}_${t.id}")
            }
            return actionItems + trackItems
        }

        private fun resolveCollectionPlayback(
            catalogRepo: OpenPlayerCatalogRepository,
            offlineOnly: Boolean,
            unifiedEngine: PlaybackEngine?,
            config: ServerConnectionConfig?,
            isPlaylist: Boolean,
            collectionId: String,
            trackIndex: Int,
            startShuffled: Boolean,
            forceRepeatAll: Boolean,
            isSingleTrackTap: Boolean
        ): Pair<MediaItem?, TrackTapOutcome> {
            val tracks = if (isPlaylist) {
                catalogRepo.getPlaylistTracksOrdered(collectionId, offlineOnly)
                    .ifEmpty { catalogRepo.getPlaylistTracksOrdered(collectionId, false) }
            } else {
                catalogRepo.getAlbumTracksOrdered(collectionId, offlineOnly)
                    .ifEmpty { catalogRepo.getAlbumTracksOrdered(collectionId, false) }
            }
            val sourceTitle = if (isPlaylist) {
                val pl = catalogRepo.getPlaylists(offlineOnly).firstOrNull { it.id == collectionId }
                    ?: catalogRepo.getPlaylists(false).firstOrNull { it.id == collectionId }
                if (pl != null) {
                    val artId = pl.artworkId?.takeIf { it.isNotBlank() && it != pl.id }
                        ?: tracks.firstOrNull { !it.artworkId.isNullOrBlank() }?.artworkId
                        ?: tracks.firstOrNull { !it.albumId.isNullOrBlank() }?.albumId
                        ?: pl.artworkId
                        ?: pl.id
                    engineScope?.launch {
                        catalogRepo.recordPlayedCollection(pl.id, "PLAYLIST", pl.name, "${tracks.size} tracks", artId)
                        mediaLibrarySession?.notifyChildrenChanged(NODE_TAB_HOME, Int.MAX_VALUE, null)
                    }
                }
                pl?.name ?: ""
            } else {
                val alb = catalogRepo.getAlbums(offlineOnly).firstOrNull { it.id == collectionId }
                    ?: catalogRepo.getAlbums(false).firstOrNull { it.id == collectionId }
                if (alb != null) {
                    val albumArtId = alb.artworkId?.takeIf { it.isNotBlank() && it != alb.id }
                        ?: tracks.firstOrNull { !it.artworkId.isNullOrBlank() }?.artworkId
                        ?: tracks.firstOrNull { !it.albumId.isNullOrBlank() }?.albumId
                        ?: alb.artworkId
                        ?: alb.id
                    engineScope?.launch {
                        catalogRepo.recordPlayedCollection(alb.id, "ALBUM", alb.title, alb.artistName, albumArtId)
                        mediaLibrarySession?.notifyChildrenChanged(NODE_TAB_HOME, Int.MAX_VALUE, null)
                    }
                }
                alb?.title ?: ""
            }
            if (unifiedEngine != null && tracks.isNotEmpty() && config != null) {
                if (forceRepeatAll) {
                    PlaybackQueueController.shared.setRepeatMode(RepeatMode.REPEAT_ALL)
                }
                val startIndex = trackIndex.coerceIn(0, tracks.lastIndex)
                val sourceType = if (isPlaylist) QueueSourceType.PLAYLIST else QueueSourceType.ALBUM
                val outcome = if (isSingleTrackTap && !startShuffled && !forceRepeatAll) {
                    PlaybackQueueController.shared.handleTrackTap(
                        tappedTrack = tracks[startIndex],
                        fallbackTracks = tracks,
                        fallbackStartIndex = startIndex,
                        sourceType = sourceType,
                        sourceTitle = sourceTitle
                    )
                } else {
                    PlaybackQueueController.shared.playTrackList(
                        tracks = tracks,
                        startIndex = startIndex,
                        startShuffled = startShuffled,
                        sourceType = sourceType,
                        sourceTitle = sourceTitle
                    )
                    TrackTapOutcome.REPLACED_QUEUE
                }
                updateCustomLayout()
                val currentTarget = PlaybackQueueController.shared.state.value.currentTrack ?: tracks[startIndex]
                return unifiedEngine.buildMediaItem(currentTarget) to outcome
            }
            return null to TrackTapOutcome.REPLACED_QUEUE
        }
    }

    private fun tabIconUri(resId: Int): Uri = Uri.parse(
        buildDrawableResourceUriString(
            packageName = packageName,
            typeName = resources.getResourceTypeName(resId),
            entryName = resources.getResourceEntryName(resId)
        )
    )

    private fun buildCustomLayout(): ImmutableList<CommandButton> {
        val state = PlaybackQueueController.shared.state.value
        val specs = buildCustomLayoutSpecs(
            currentTrack = state.currentTrack,
            shuffleEnabled = state.shuffleEnabled,
            repeatMode = state.repeatMode
        )
        val buttons = specs.map { spec ->
            CommandButton.Builder(spec.iconConstant)
                .setDisplayName(spec.displayName)
                .setSessionCommand(SessionCommand(spec.action, Bundle.EMPTY))
                .setSlots(*spec.slots)
                .setEnabled(spec.enabled)
                .build()
        }
        return ImmutableList.copyOf(buttons)
    }

    private fun toggleCurrentTrackFavorite() {
        val current = PlaybackQueueController.shared.state.value.currentTrack ?: return
        setTrackFavorite(current, !current.isFavorite)
    }

    private fun setFavoriteForCurrentTrack(isFav: Boolean) {
        val current = PlaybackQueueController.shared.state.value.currentTrack ?: return
        setTrackFavorite(current, isFav)
    }

    private fun setTrackFavorite(track: Track, newFav: Boolean) {
        val config = ServerConfigRepository.shared.activeConfig.value
        engineScope?.launch {
            OpenPlayerCatalogRepository.shared.updateTrackFavorite(track.id, newFav)
            PlaybackQueueController.shared.updateTrackFavorite(track.id, newFav)
            if (config != null) {
                val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
                runCatching { provider.setFavorite(config, track.id, newFav) }
            }
            val cacheManager = DualTierCacheManager.shared
            if (cacheManager.pinFavoritesEnabled.value && config != null && !config.isDemo) {
                val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
                cacheManager.setPinFavoritesEnabled(
                    enabled = true,
                    favoriteTracks = OpenPlayerCatalogRepository.shared.getFavoriteTracks(),
                    provider = provider,
                    serverConfig = config
                )
            }
            track.albumId?.takeIf { it.isNotBlank() }?.let { albumId ->
                runCatching { mediaLibrarySession?.notifyChildrenChanged("album_$albumId", Int.MAX_VALUE, null) }
            }
            track.artistId?.takeIf { it.isNotBlank() }?.let { artistId ->
                runCatching { mediaLibrarySession?.notifyChildrenChanged("artist_$artistId", Int.MAX_VALUE, null) }
            }
            updateCustomLayout()
        }
    }

    private fun updateCustomLayout() {
        val layout = buildCustomLayout()
        mediaLibrarySession?.setCustomLayout(layout)
        mediaLibrarySession?.setMediaButtonPreferences(layout)
    }

    internal class ForwardingPlayerListener(
        private val delegate: Player.Listener,
        private val onAvailableCommandsTransform: (Player.Commands) -> Player.Commands = { it },
        private val onTimelineTransform: (Timeline) -> Timeline = { it },
        private val onEventsTargetPlayer: (() -> Player)? = null,
        private val onRepeatModeTransform: (Int) -> Int = { it },
        private val onShuffleModeTransform: (Boolean) -> Boolean = { it }
    ) : Player.Listener {

        override fun onEvents(player: Player, events: Player.Events) {
            delegate.onEvents(onEventsTargetPlayer?.invoke() ?: player, events)
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            delegate.onTimelineChanged(onTimelineTransform(timeline), reason)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            delegate.onMediaItemTransition(mediaItem, reason)
        }

        override fun onTracksChanged(tracks: Tracks) {
            delegate.onTracksChanged(tracks)
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            delegate.onMediaMetadataChanged(mediaMetadata)
        }

        override fun onPlaylistMetadataChanged(mediaMetadata: MediaMetadata) {
            delegate.onPlaylistMetadataChanged(mediaMetadata)
        }

        override fun onIsLoadingChanged(isLoading: Boolean) {
            delegate.onIsLoadingChanged(isLoading)
        }

        @Suppress("DEPRECATION")
        override fun onLoadingChanged(isLoading: Boolean) {
            delegate.onLoadingChanged(isLoading)
        }

        override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
            delegate.onAvailableCommandsChanged(onAvailableCommandsTransform(availableCommands))
        }

        override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
            delegate.onTrackSelectionParametersChanged(parameters)
        }

        @Suppress("DEPRECATION")
        override fun onPlayerStateChanged(playWhenReady: Boolean, playbackState: Int) {
            delegate.onPlayerStateChanged(playWhenReady, playbackState)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            delegate.onPlaybackStateChanged(playbackState)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            delegate.onPlayWhenReadyChanged(playWhenReady, reason)
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            delegate.onPlaybackSuppressionReasonChanged(playbackSuppressionReason)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            delegate.onIsPlayingChanged(isPlaying)
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            delegate.onRepeatModeChanged(onRepeatModeTransform(repeatMode))
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            delegate.onShuffleModeEnabledChanged(onShuffleModeTransform(shuffleModeEnabled))
        }

        override fun onPlayerError(error: PlaybackException) {
            delegate.onPlayerError(error)
        }

        override fun onPlayerErrorChanged(error: PlaybackException?) {
            delegate.onPlayerErrorChanged(error)
        }

        @Suppress("DEPRECATION")
        override fun onPositionDiscontinuity(reason: Int) {
            delegate.onPositionDiscontinuity(reason)
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            delegate.onPositionDiscontinuity(oldPosition, newPosition, reason)
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            delegate.onPlaybackParametersChanged(playbackParameters)
        }

        override fun onSeekBackIncrementChanged(seekBackIncrementMs: Long) {
            delegate.onSeekBackIncrementChanged(seekBackIncrementMs)
        }

        override fun onSeekForwardIncrementChanged(seekForwardIncrementMs: Long) {
            delegate.onSeekForwardIncrementChanged(seekForwardIncrementMs)
        }

        override fun onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs: Long) {
            delegate.onMaxSeekToPreviousPositionChanged(maxSeekToPreviousPositionMs)
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            delegate.onAudioSessionIdChanged(audioSessionId)
        }

        override fun onAudioAttributesChanged(audioAttributes: AudioAttributes) {
            delegate.onAudioAttributesChanged(audioAttributes)
        }

        override fun onVolumeChanged(volume: Float) {
            delegate.onVolumeChanged(volume)
        }

        override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) {
            delegate.onSkipSilenceEnabledChanged(skipSilenceEnabled)
        }

        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
            delegate.onDeviceInfoChanged(deviceInfo)
        }

        override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) {
            delegate.onDeviceVolumeChanged(volume, muted)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            delegate.onVideoSizeChanged(videoSize)
        }

        override fun onSurfaceSizeChanged(width: Int, height: Int) {
            delegate.onSurfaceSizeChanged(width, height)
        }

        override fun onRenderedFirstFrame() {
            delegate.onRenderedFirstFrame()
        }

        @Suppress("DEPRECATION")
        override fun onCues(cues: MutableList<Cue>) {
            delegate.onCues(cues)
        }

        override fun onCues(cueGroup: CueGroup) {
            delegate.onCues(cueGroup)
        }

        override fun onMetadata(metadata: Metadata) {
            delegate.onMetadata(metadata)
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ForwardingPlayerListener) return false
            return delegate == other.delegate
        }

        override fun hashCode(): Int = delegate.hashCode()
    }

    companion object {
        internal fun resolveTrackArtworkId(track: Track): String =
            track.artworkId?.takeIf { it.isNotBlank() }
                ?: track.albumId?.takeIf { it.isNotBlank() }
                ?: track.id

        internal fun resolveBrowseTrackArtworkId(track: Track): String {
            val baseId = resolveTrackArtworkId(track)
            return if (track.isFavorite) {
                ArtworkContentProvider.toFavoriteBadgedArtworkId(baseId)
            } else {
                baseId
            }
        }

        internal fun collectBrowseNodesToNotify(
            playlistIds: Collection<String>,
            browsedCollectionNodes: Collection<String>
        ): List<String> {
            val nodes = linkedSetOf(
                NODE_ROOT,
                NODE_TAB_HOME,
                NODE_TAB_SHUFFLES,
                NODE_TAB_LIBRARY,
                NODE_TAB_OFFLINE,
                NODE_GENRE_SHUFFLES,
                NODE_DECADE_SHUFFLES,
                NODE_PLAYLISTS,
                NODE_ARTISTS,
                NODE_ALBUMS
            )
            for (playlistId in playlistIds) {
                if (playlistId.isNotBlank()) {
                    nodes.add("playlist_$playlistId")
                }
            }
            for (nodeId in browsedCollectionNodes) {
                if (nodeId.isNotBlank()) {
                    nodes.add(nodeId)
                }
            }
            return nodes.toList()
        }
        private const val META_UNIFIED_QUEUE_ENGINE = "org.openplayer.UNIFIED_QUEUE_ENGINE"
        const val NODE_ROOT = "openplayer_root"
        const val NODE_SETUP_REQUIRED = "node_setup_required"
        const val NODE_TAB_HOME = "tab_home"
        const val NODE_TAB_SHUFFLES = "tab_shuffles"
        const val NODE_TAB_LIBRARY = "tab_library"
        const val NODE_TAB_OFFLINE = "tab_offline"
        const val NODE_GENRE_SHUFFLES = "node_genre_shuffles"
        const val NODE_DECADE_SHUFFLES = "node_decade_shuffles"
        const val NODE_PLAYLISTS = "node_playlists"
        const val NODE_ARTISTS = "node_artists"
        const val NODE_ALBUMS = "node_albums"

        const val ACTION_LAUNCH_SETUP = "action_launch_setup"
        const val ACTION_FULL_SHUFFLE = "action_full_library_shuffle"
        const val ACTION_FAVORITES_SHUFFLE = "action_favorites_shuffle"
        const val ACTION_PARTY_JAM = "action_party_jam"
        const val PREFIX_ACTION_ALBUM_SHUFFLE = "action_album_shuffle_"
        const val PREFIX_ACTION_ALBUM_REPEAT_ALL = "action_album_repeat_all_"
        const val PREFIX_ACTION_PLAYLIST_SHUFFLE = "action_playlist_shuffle_"
        const val PREFIX_ACTION_PLAYLIST_REPEAT_ALL = "action_playlist_repeat_all_"

        // Google Design for Driving constants
        const val EXTRA_CONTENT_STYLE_BROWSABLE = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        const val EXTRA_CONTENT_STYLE_PLAYABLE = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        const val EXTRA_SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"
        const val CONTENT_STYLE_LIST = 1
        const val CONTENT_STYLE_GRID = 2

        const val EXTRA_ERROR_RESOLUTION_ACTION_INTENT = "android.media.extras.ERROR_RESOLUTION_ACTION_INTENT"
        const val EXTRA_ERROR_RESOLUTION_ACTION_LABEL = "android.media.extras.ERROR_RESOLUTION_ACTION_LABEL"
        const val EXTRA_OPEN_SETUP = "org.openplayer.EXTRA_OPEN_SETUP"

        const val CUSTOM_ACTION_TOGGLE_FAVORITE = "org.openplayer.action.TOGGLE_FAVORITE"
        const val CUSTOM_ACTION_TOGGLE_SHUFFLE = "org.openplayer.action.TOGGLE_SHUFFLE"
        const val CUSTOM_ACTION_CYCLE_REPEAT = "org.openplayer.action.CYCLE_REPEAT"

        fun <T> paginateList(items: List<T>, page: Int, pageSize: Int): List<T> {
            if (page < 0 || pageSize <= 0) return items
            val fromIndex = page * pageSize
            if (fromIndex >= items.size) return emptyList()
            val toIndex = minOf(fromIndex + pageSize, items.size)
            return items.subList(fromIndex, toIndex)
        }

        fun resolveRecentItemArtworkId(
            recent: RecentlyPlayedItem,
            catalogAlbumArtworkId: String? = null,
            trackArtworkId: String? = null
        ): String {
            return if (recent.type == "PLAYLIST") {
                recent.artworkId?.takeIf { it.isNotBlank() && it != recent.id }
                    ?: catalogAlbumArtworkId?.takeIf { it.isNotBlank() && it != recent.id }
                    ?: trackArtworkId?.takeIf { it.isNotBlank() }
                    ?: catalogAlbumArtworkId?.takeIf { it.isNotBlank() }
                    ?: recent.artworkId?.takeIf { it.isNotBlank() }
                    ?: recent.id
            } else {
                recent.artworkId?.takeIf { it.isNotBlank() && it != recent.id }
                    ?: catalogAlbumArtworkId?.takeIf { it.isNotBlank() && it != recent.id }
                    ?: trackArtworkId?.takeIf { it.isNotBlank() }
                    ?: catalogAlbumArtworkId?.takeIf { it.isNotBlank() }
                    ?: recent.artworkId?.takeIf { it.isNotBlank() }
                    ?: recent.id
            }
        }

        internal data class CustomActionSpec(
            val action: String,
            val displayName: String,
            val iconConstant: Int,
            val slots: IntArray,
            val enabled: Boolean = true
        )

        internal data class ParsedCollectionAction(
            val mediaId: String,
            val isPlaylist: Boolean,
            val collectionId: String,
            val shuffle: Boolean,
            val repeatAll: Boolean
        )

        internal data class ResolvedMediaBatch(
            val items: MutableList<MediaItem>,
            val preservedTrackId: String? = null,
            val preservedPosMs: Long = 0L,
            val preservedWasPlaying: Boolean = false
        )

        internal fun isSingleTrackBrowseMediaId(mediaId: String): Boolean = when {
            mediaId.startsWith("track_") -> true
            mediaId.startsWith("offline_track_") -> true
            mediaId.startsWith("album_") && mediaId.contains("_track_") -> true
            mediaId.startsWith("playlist_") && mediaId.contains("_track_") -> true
            else -> false
        }

        internal fun tabDrawableResForNode(nodeId: String): Int? = when (nodeId) {
            NODE_TAB_HOME -> R.drawable.ic_tab_mixes
            NODE_TAB_SHUFFLES -> R.drawable.ic_tab_shuffles
            NODE_TAB_LIBRARY -> R.drawable.ic_tab_library
            NODE_TAB_OFFLINE -> R.drawable.ic_tab_offline
            else -> null
        }

        internal fun buildDrawableResourceUriString(
            packageName: String,
            typeName: String,
            entryName: String
        ): String = "${ContentResolver.SCHEME_ANDROID_RESOURCE}://$packageName/$typeName/$entryName"

        internal fun parseCollectionTrackPayload(payload: String): Pair<String, Int> {
            return if (payload.contains("_track_")) {
                val parts = payload.split("_track_", limit = 2)
                val collectionId = parts[0]
                val trackPart = parts[1]
                val idx = trackPart.substringBefore("_").toIntOrNull() ?: 0
                Pair(collectionId, idx)
            } else {
                Pair(payload, 0)
            }
        }

        internal fun parseCollectionAction(mediaId: String): ParsedCollectionAction? {
            return when {
                mediaId.startsWith(PREFIX_ACTION_ALBUM_SHUFFLE) -> ParsedCollectionAction(
                    mediaId = mediaId,
                    isPlaylist = false,
                    collectionId = mediaId.removePrefix(PREFIX_ACTION_ALBUM_SHUFFLE),
                    shuffle = true,
                    repeatAll = false
                )
                mediaId.startsWith(PREFIX_ACTION_ALBUM_REPEAT_ALL) -> ParsedCollectionAction(
                    mediaId = mediaId,
                    isPlaylist = false,
                    collectionId = mediaId.removePrefix(PREFIX_ACTION_ALBUM_REPEAT_ALL),
                    shuffle = false,
                    repeatAll = true
                )
                mediaId.startsWith(PREFIX_ACTION_PLAYLIST_SHUFFLE) -> ParsedCollectionAction(
                    mediaId = mediaId,
                    isPlaylist = true,
                    collectionId = mediaId.removePrefix(PREFIX_ACTION_PLAYLIST_SHUFFLE),
                    shuffle = true,
                    repeatAll = false
                )
                mediaId.startsWith(PREFIX_ACTION_PLAYLIST_REPEAT_ALL) -> ParsedCollectionAction(
                    mediaId = mediaId,
                    isPlaylist = true,
                    collectionId = mediaId.removePrefix(PREFIX_ACTION_PLAYLIST_REPEAT_ALL),
                    shuffle = false,
                    repeatAll = true
                )
                else -> null
            }
        }

        internal fun buildCustomLayoutSpecs(
            currentTrack: Track?,
            shuffleEnabled: Boolean,
            repeatMode: RepeatMode
        ): List<CustomActionSpec> {
            val isFav = currentTrack?.isFavorite == true
            val favSpec = CustomActionSpec(
                action = CUSTOM_ACTION_TOGGLE_FAVORITE,
                displayName = if (isFav) "Remove Favorite" else "Add to Favorites",
                iconConstant = if (isFav) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED,
                slots = intArrayOf(CommandButton.SLOT_BACK_SECONDARY, CommandButton.SLOT_OVERFLOW),
                enabled = currentTrack != null
            )
            val shuffleSpec = CustomActionSpec(
                action = CUSTOM_ACTION_TOGGLE_SHUFFLE,
                displayName = if (shuffleEnabled) "Shuffle On" else "Shuffle Off",
                iconConstant = if (shuffleEnabled) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF,
                slots = intArrayOf(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW),
                enabled = currentTrack != null && !currentTrack.isPodcast
            )
            val repeatSpec = when (repeatMode) {
                RepeatMode.REPEAT_ALL -> CustomActionSpec(
                    action = CUSTOM_ACTION_CYCLE_REPEAT,
                    displayName = "Repeat All",
                    iconConstant = CommandButton.ICON_REPEAT_ALL,
                    slots = intArrayOf(CommandButton.SLOT_OVERFLOW, CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_BACK_SECONDARY),
                    enabled = true
                )
                RepeatMode.REPEAT_ONE -> CustomActionSpec(
                    action = CUSTOM_ACTION_CYCLE_REPEAT,
                    displayName = "Repeat One",
                    iconConstant = CommandButton.ICON_REPEAT_ONE,
                    slots = intArrayOf(CommandButton.SLOT_OVERFLOW, CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_BACK_SECONDARY),
                    enabled = true
                )
                RepeatMode.OFF -> CustomActionSpec(
                    action = CUSTOM_ACTION_CYCLE_REPEAT,
                    displayName = "Repeat Off",
                    iconConstant = CommandButton.ICON_REPEAT_OFF,
                    slots = intArrayOf(CommandButton.SLOT_OVERFLOW, CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_BACK_SECONDARY),
                    enabled = true
                )
            }
            return listOf(favSpec, shuffleSpec, repeatSpec)
        }
    }
}
