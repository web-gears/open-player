package org.openplayer.core.jam

import org.openplayer.core.billing.SubscriptionManager
import org.openplayer.core.database.OpenPlayerCatalogRepository
import org.openplayer.core.model.*
import org.openplayer.core.playback.PlaybackQueueController
import org.openplayer.core.provider.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Coordinates Car Party & Home Party Group Jams:
 * - **Host Mode ([JamRole.HOST_SPEAKER]):** This device (e.g., Android Automotive car head unit
 *   or party speaker phone) outputs the actual audio, displays a QR code for guests, executes
 *   incoming guest commands on [queueController], and broadcasts updated queue snapshots.
 * - **Guest Mode ([JamRole.GUEST_CONTROLLER]):** Joins by scanning the Host's QR code using the
 *   guest's own server account. Local speaker output is suppressed (`shouldOutputAudioLocally = false`)
 *   while the guest's UI stays synchronized with the Host and sends queue/playback commands.
 */
class PartyJamCoordinator(
    private val catalogRepository: OpenPlayerCatalogRepository = OpenPlayerCatalogRepository.shared,
    private val queueController: PlaybackQueueController = PlaybackQueueController.shared,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
    private val isProHostEntitled: () -> Boolean = { SubscriptionManager.shared.hasAccess(ProFeature.PARTY_JAM) }
) {
    companion object {
        val shared by lazy {
            PartyJamCoordinator()
        }
    }
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val compactJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val _jamState = MutableStateFlow(JamSessionState())
    val jamState: StateFlow<JamSessionState> = _jamState.asStateFlow()

    private var eventSubscriptionJob: Job? = null
    private var queueObservationJob: Job? = null

    init {
        scope.launch {
            _jamState.collect { state ->
                val shouldSuppress = state.isActive && !state.shouldOutputAudioLocally
                queueController.setLocalAudioSuppressed(shouldSuppress)
                queueController.updateActiveJamState(state)
            }
        }
        scope.launch {
            SubscriptionManager.shared.isPro.collect { isPro ->
                val current = _jamState.value
                if (current.isActive && current.role == JamRole.HOST_SPEAKER && !isPro && !isProHostEntitled()) {
                    leaveOrEndJam()
                }
            }
        }
    }

    suspend fun startHostingJam(
        provider: MusicServerProvider,
        config: ServerConnectionConfig,
        permissions: JamPermissions = JamPermissions()
    ): Result<JamSessionState> {
        if (!provider.supportsPartyJam || !config.supportsPartyJam) {
            return Result.failure(
                UnsupportedOperationException(
                    "Party Jam hosting requires a Jellyfin server. Navidrome / Subsonic servers are not supported yet."
                )
            )
        }
        if (!isProHostEntitled()) {
            return Result.failure(
                IllegalStateException("OpenPlayer Pro subscription required to host a Party Jam.")
            )
        }
        val created = provider.createPartyJamSession(config, permissions)
        created.onSuccess { session ->
            val effectiveQrUri = session.qrDeepLinkUri ?: run {
                val fallbackPayload = JamQrPayload(
                    providerType = session.serverType,
                    serverUrl = config.baseUrl,
                    serverId = config.serverId,
                    jamGroupId = session.jamGroupId ?: "jam-group",
                    hostSessionId = session.hostSessionId ?: "${config.deviceId}-${config.userId}",
                    hostUserName = config.username,
                    hostDeviceName = config.deviceName,
                    permissions = permissions,
                    hostUserId = config.userId,
                    relayToken = config.accessToken,
                    hostDeviceId = session.hostDeviceId ?: config.deviceId
                )
                encodeQrDeepLink(fallbackPayload)
            }
            val withPlayback = session.copy(
                playbackSnapshot = queueController.state.value,
                qrDeepLinkUri = effectiveQrUri
            )
            _jamState.value = withPlayback
            subscribeToWireEvents(provider, config)
            provider.broadcastHostJamState(config, queueController.state.value)

            queueObservationJob?.cancel()
            queueObservationJob = scope.launch {
                var lastTrackId: String? = null
                var lastPlaying: Boolean? = null
                var lastQueueSize = -1
                queueController.state.collect { snapshot ->
                    val current = _jamState.value
                    if (current.isActive && current.role == JamRole.HOST_SPEAKER) {
                        val trackChanged = snapshot.currentTrack?.id != lastTrackId
                        val playingChanged = snapshot.isPlaying != lastPlaying
                        val queueSizeChanged = snapshot.queue.size != lastQueueSize
                        if (trackChanged || playingChanged || queueSizeChanged) {
                            lastTrackId = snapshot.currentTrack?.id
                            lastPlaying = snapshot.isPlaying
                            lastQueueSize = snapshot.queue.size
                            syncHostSnapshot(provider, config)
                        }
                    }
                }
            }
        }
        return created
    }

    suspend fun joinJamFromQrUri(
        provider: MusicServerProvider,
        config: ServerConnectionConfig,
        qrDeepLinkUri: String
    ): Result<JamSessionState> = runCatching {
        val payload = decodeQrDeepLink(qrDeepLinkUri)
        if (payload.providerType != ServerType.JELLYFIN || !provider.supportsPartyJam) {
            throw UnsupportedOperationException(
                "Party Jam requires a Jellyfin server. Navidrome / Subsonic sessions are not supported yet."
            )
        }
        val joined = provider.joinPartyJamSession(config, payload).getOrThrow()
        _jamState.value = joined
        queueController.setLocalAudioSuppressed(!joined.shouldOutputAudioLocally)
        joined.playbackSnapshot?.let { snapshot ->
            queueController.applyRemoteSnapshot(snapshot)
        }
        subscribeToWireEvents(provider, config)
        joined
    }

    /**
     * Invoked by either Host or Guest to immediately play a track list (playlist, album, mix)
     * in the Party Jam, starting playback immediately from [startIndex].
     */
    suspend fun playTrackListInJam(
        provider: MusicServerProvider,
        config: ServerConnectionConfig,
        tracks: List<Track>,
        startIndex: Int = 0,
        shuffled: Boolean = false,
        title: String = "Jam Queue",
        isSingleTrackTap: Boolean = false
    ): Result<Unit> = runCatching {
        val session = _jamState.value
        require(session.isActive) { "No active Party Jam session." }

        if (session.role == JamRole.HOST_SPEAKER) {
            if (isSingleTrackTap && tracks.isNotEmpty()) {
                val clampedIdx = startIndex.coerceIn(0, tracks.lastIndex)
                queueController.handleTrackTap(
                    tappedTrack = tracks[clampedIdx],
                    fallbackTracks = tracks,
                    fallbackStartIndex = clampedIdx,
                    sourceType = QueueSourceType.CUSTOM,
                    sourceTitle = title,
                    isAutoAddEntitled = isProHostEntitled(),
                    addedByUserId = config.userId,
                    addedByUserName = config.username
                )
            } else {
                queueController.playTrackList(
                    tracks = tracks,
                    startIndex = startIndex,
                    startShuffled = shuffled,
                    sourceType = QueueSourceType.CUSTOM,
                    sourceTitle = title,
                    addedByUserId = config.userId,
                    addedByUserName = config.username
                )
            }
            syncHostSnapshot(provider, config)
        } else {
            require(session.permissions.guestsCanAddTracks) { "Host disabled guest queue control." }
            val hostSessionId = session.hostSessionId.orEmpty()
            provider.sendJamCommand(
                config = config,
                hostSessionId = hostSessionId,
                command = JamRemoteCommand.PlayTrackList(
                    trackIds = tracks.map { it.id },
                    startIndex = startIndex,
                    shuffled = shuffled,
                    sourceTitle = title,
                    requestedByUserId = config.userId,
                    requestedByUserName = config.username,
                    tracks = tracks.take(100),
                    isSingleTrackTap = isSingleTrackTap
                )
            ).getOrThrow()
        }
    }

    /**
     * Invoked by either the Host or a Guest to add tracks to the Party Jam queue.
     * - If we are the Host, modifies the local [PlaybackQueueController] directly and broadcasts.
     * - If we are a Guest, sends [JamRemoteCommand.AddTracks] over the server session channel.
     */
    suspend fun addTracksToJam(
        provider: MusicServerProvider,
        config: ServerConnectionConfig,
        tracks: List<Track>,
        playNext: Boolean = false
    ): Result<Unit> = runCatching {
        val session = _jamState.value
        require(session.isActive) { "No active Party Jam session." }

        if (session.role == JamRole.HOST_SPEAKER) {
            queueController.enqueueTracks(
                tracks = tracks,
                playNext = playNext,
                addedByUserId = config.userId,
                addedByUserName = config.username
            )
            syncHostSnapshot(provider, config)
        } else {
            require(session.permissions.guestsCanAddTracks) { "Host disabled guest track additions." }
            val hostSessionId = requireNotNull(session.hostSessionId)
            provider.sendJamCommand(
                config = config,
                hostSessionId = hostSessionId,
                command = JamRemoteCommand.AddTracks(
                    trackIds = tracks.map { it.id },
                    playNext = playNext,
                    requestedByUserId = config.userId,
                    requestedByUserName = config.username
                )
            ).getOrThrow()
        }
    }

    suspend fun sendGuestPlaybackControl(
        provider: MusicServerProvider,
        config: ServerConnectionConfig,
        command: JamRemoteCommand
    ): Result<Unit> = runCatching {
        val session = _jamState.value
        require(session.isActive) { "No active Party Jam session." }
        if (session.role == JamRole.HOST_SPEAKER) {
            applyCommandOnHost(command)
            syncHostSnapshot(provider, config)
        } else {
            val hostSessionId = requireNotNull(session.hostSessionId)
            provider.sendJamCommand(config, hostSessionId, command).getOrThrow()
        }
    }

    fun leaveOrEndJam() {
        queueObservationJob?.cancel()
        queueObservationJob = null
        eventSubscriptionJob?.cancel()
        eventSubscriptionJob = null
        _jamState.value = JamSessionState()
        queueController.setLocalAudioSuppressed(false)
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun encodeQrDeepLink(payload: JamQrPayload): String {
        val rawJson = compactJson.encodeToString(payload)
        val encodedPayload = Base64.UrlSafe.encode(rawJson.encodeToByteArray())
        val server = simpleUrlEncode(payload.serverId)
        val hostSession = simpleUrlEncode(payload.hostSessionId)
        val group = simpleUrlEncode(payload.jamGroupId)
        val relayParam = if (payload.relayToken.isNotBlank()) "&relayToken=${simpleUrlEncode(payload.relayToken)}" else ""
        val hostDevParam = if (payload.hostDeviceId.isNotBlank()) "&hostDeviceId=${simpleUrlEncode(payload.hostDeviceId)}" else ""
        return "https://openplayer.org/jam#server=$server&group=$group&hostSession=$hostSession$relayParam$hostDevParam&payload=$encodedPayload"
    }

    fun decodeQrDeepLink(uri: String): JamQrPayload {
        val trimmed = uri.trim()
        require(trimmed.isNotBlank()) { "Jam link cannot be blank." }

        // 1. Direct JSON payload: {"serverId":"...", ...}
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return json.decodeFromString<JamQrPayload>(trimmed)
        }

        // 2. Query & fragment parameter parsing from openplayer://, https://, http://, or intent://
        val queryString = if ("?" in trimmed) {
            trimmed.substringAfter("?").substringBefore("#")
        } else {
            ""
        }
        val rawFragment = if ("#" in trimmed) {
            trimmed.substringAfter("#")
        } else {
            ""
        }
        val fragmentString = if (rawFragment.startsWith("Intent;", ignoreCase = true)) {
            ""
        } else {
            rawFragment
        }

        val params = mutableMapOf<String, String>()
        fun parseParams(rawSegment: String) {
            if (rawSegment.isBlank()) return
            rawSegment.split("&").forEach { pair ->
                val eqIdx = pair.indexOf('=')
                if (eqIdx != -1) {
                    val key = pair.substring(0, eqIdx)
                    val value = pair.substring(eqIdx + 1)
                    params[key] = simpleUrlDecode(value)
                }
            }
        }
        parseParams(queryString)
        parseParams(fragmentString)

        val queryRelayToken = params["relayToken"]
        val queryHostDeviceId = params["hostDeviceId"]
        val queryHostSession = params["hostSession"] ?: params["hostSessionId"]

        fun JamQrPayload.enrich(): JamQrPayload {
            val token = if (relayToken.isBlank() && !queryRelayToken.isNullOrBlank()) queryRelayToken else relayToken
            val devId = if (hostDeviceId.isNotBlank()) {
                hostDeviceId
            } else if (!queryHostDeviceId.isNullOrBlank()) {
                queryHostDeviceId
            } else if (hostUserId.isNotBlank() && hostSessionId.endsWith("-$hostUserId")) {
                hostSessionId.removeSuffix("-$hostUserId")
            } else if (!queryHostSession.isNullOrBlank() && hostUserId.isNotBlank() && queryHostSession.endsWith("-$hostUserId")) {
                queryHostSession.removeSuffix("-$hostUserId")
            } else {
                hostSessionId
            }
            return copy(relayToken = token, hostDeviceId = devId)
        }

        // Prefer embedded full payload JSON if present (supports Base64Url or raw JSON)
        val payloadParam = params["payload"]
        if (!payloadParam.isNullOrBlank()) {
            if (payloadParam.startsWith("{") && payloadParam.endsWith("}")) {
                runCatching {
                    return json.decodeFromString<JamQrPayload>(payloadParam).enrich()
                }
            }
            @OptIn(ExperimentalEncodingApi::class)
            runCatching {
                val decodedJson = Base64.UrlSafe.decode(payloadParam).decodeToString()
                return json.decodeFromString<JamQrPayload>(decodedJson).enrich()
            }
            runCatching {
                return json.decodeFromString<JamQrPayload>(payloadParam).enrich()
            }
        }

        if (trimmed.contains("://") && params.isEmpty()) {
            throw IllegalArgumentException(
                "Jam link is missing session parameters. Make sure OpenPlayer is updated on both devices and scan the QR code again."
            )
        }

        // Otherwise construct payload from query parameters
        val serverId = params["server"] ?: params["serverId"] ?: ""
        val hostSessionId = queryHostSession ?: "car-host-session"
        val jamGroupId = params["group"] ?: params["jamGroupId"] ?: "car-jam-group"
        val serverUrl = params["serverUrl"] ?: ""
        val hostUserName = params["hostName"] ?: params["hostUserName"] ?: "Car Host"
        val hostDeviceName = params["hostDevice"] ?: params["hostDeviceName"] ?: "Car Cockpit"
        val hostUserId = params["hostUserId"] ?: params["hostUser"] ?: ""
        val relayToken = queryRelayToken ?: ""
        val hostDeviceId = if (!queryHostDeviceId.isNullOrBlank()) {
            queryHostDeviceId
        } else if (hostUserId.isNotBlank() && hostSessionId.endsWith("-$hostUserId")) {
            hostSessionId.removeSuffix("-$hostUserId")
        } else {
            hostSessionId
        }
        val providerType = when (params["providerType"]?.uppercase()) {
            "NAVIDROME" -> ServerType.NAVIDROME
            else -> ServerType.JELLYFIN
        }

        // If no query parameters existed, treat the trimmed text as a direct server/code token
        val effectiveServerId = if (serverId.isBlank() && !trimmed.contains("://") && !trimmed.contains("?") && !trimmed.contains("#")) {
            trimmed
        } else {
            serverId.ifBlank { "car-server" }
        }

        return JamQrPayload(
            version = 1,
            providerType = providerType,
            serverUrl = serverUrl,
            serverId = effectiveServerId,
            jamGroupId = jamGroupId,
            hostSessionId = hostSessionId,
            hostUserName = hostUserName,
            hostDeviceName = hostDeviceName,
            hostUserId = hostUserId,
            relayToken = relayToken,
            hostDeviceId = hostDeviceId
        )
    }

    private fun subscribeToWireEvents(provider: MusicServerProvider, config: ServerConnectionConfig) {
        eventSubscriptionJob?.cancel()
        eventSubscriptionJob = scope.launch {
            provider.observeJamEvents(config).collect { event ->
                val current = _jamState.value
                if (!current.isActive) return@collect
                when (event) {
                    is JamWireEvent.CommandReceived -> {
                        if (current.role == JamRole.HOST_SPEAKER) {
                            applyCommandOnHost(event.command)
                            syncHostSnapshot(provider, config)
                        }
                    }
                    is JamWireEvent.StateUpdated -> {
                        if (current.role == JamRole.GUEST_CONTROLLER) {
                            queueController.applyRemoteSnapshot(event.snapshot)
                            _jamState.value = current.copy(playbackSnapshot = event.snapshot)
                        }
                    }
                    is JamWireEvent.ParticipantsChanged -> {
                        _jamState.value = current.copy(participants = event.participants)
                    }
                }
            }
        }
    }

    internal fun applyCommandOnHost(command: JamRemoteCommand) {
        val permissions = _jamState.value.permissions
        when (command) {
            is JamRemoteCommand.PlayTrackList -> {
                if (!permissions.guestsCanAddTracks) return
                val localTracks = catalogRepository.getTracks()
                val trackMap = localTracks.associateBy { it.id }
                val resolvedTracks = if (command.tracks.isNotEmpty()) {
                    command.tracks
                } else {
                    command.trackIds.map { id ->
                        trackMap[id] ?: Track(
                            id = id,
                            serverId = "jam",
                            title = "Track #$id",
                            artistName = command.requestedByUserName
                        )
                    }
                }
                if (command.isSingleTrackTap && resolvedTracks.isNotEmpty()) {
                    val clampedIdx = command.startIndex.coerceIn(0, resolvedTracks.lastIndex)
                    queueController.handleTrackTap(
                        tappedTrack = resolvedTracks[clampedIdx],
                        fallbackTracks = resolvedTracks,
                        fallbackStartIndex = clampedIdx,
                        sourceType = QueueSourceType.CUSTOM,
                        sourceTitle = command.sourceTitle,
                        isAutoAddEntitled = isProHostEntitled(),
                        addedByUserId = command.requestedByUserId,
                        addedByUserName = command.requestedByUserName
                    )
                } else {
                    queueController.playTrackList(
                        tracks = resolvedTracks,
                        startIndex = command.startIndex,
                        startShuffled = command.shuffled,
                        sourceType = QueueSourceType.CUSTOM,
                        sourceTitle = command.sourceTitle,
                        addedByUserId = command.requestedByUserId,
                        addedByUserName = command.requestedByUserName
                    )
                }
            }
            is JamRemoteCommand.AddTracks -> {
                if (!permissions.guestsCanAddTracks) return
                val allById = catalogRepository.searchCatalog("")
                val resolved = command.trackIds.mapNotNull { id ->
                    allById.find { it.id == id } ?: Track(
                        id = id,
                        serverId = "jam",
                        title = "Track #$id",
                        artistName = command.requestedByUserName
                    )
                }
                queueController.enqueueTracks(
                    tracks = resolved,
                    playNext = command.playNext,
                    addedByUserId = command.requestedByUserId,
                    addedByUserName = command.requestedByUserName
                )
            }
            is JamRemoteCommand.ReorderQueue -> {
                if (!permissions.guestsCanReorderQueue) return
                queueController.moveQueueItem(command.fromIndex, command.toIndex)
            }
            is JamRemoteCommand.PlayTrackAt -> {
                if (!permissions.guestsCanSkipAndPause) return
                queueController.skipToQueueIndex(command.queueIndex)
            }
            JamRemoteCommand.TogglePlayPause -> {
                if (!permissions.guestsCanSkipAndPause) return
                queueController.togglePlayPause()
            }
            JamRemoteCommand.SkipNext -> {
                if (!permissions.guestsCanSkipAndPause) return
                queueController.skipToNext(respectRepeatOne = false)
            }
            JamRemoteCommand.SkipPrevious -> {
                if (!permissions.guestsCanSkipAndPause) return
                queueController.skipToPrevious()
            }
            is JamRemoteCommand.SeekTo -> {
                if (!permissions.guestsCanSkipAndPause) return
                queueController.seekTo(command.positionMs)
            }
        }
    }

    private suspend fun syncHostSnapshot(provider: MusicServerProvider, config: ServerConnectionConfig) {
        val latest = queueController.state.value
        _jamState.value = _jamState.value.copy(playbackSnapshot = latest)
        provider.broadcastHostJamState(config, latest)
    }

    private fun simpleUrlEncode(raw: String): String {
        val sb = StringBuilder()
        val bytes = raw.encodeToByteArray()
        for (b in bytes) {
            val unsigned = b.toInt() and 0xFF
            val ch = unsigned.toChar()
            if ((ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
                sb.append(ch)
            } else {
                val hex = unsigned.toString(16).uppercase()
                sb.append('%').append(if (hex.length == 1) "0$hex" else hex)
            }
        }
        return sb.toString()
    }

    private fun simpleUrlDecode(encoded: String): String {
        val bytes = mutableListOf<Byte>()
        var i = 0
        while (i < encoded.length) {
            val c = encoded[i]
            if (c == '+') {
                bytes.add(' '.code.toByte())
                i++
            } else if (c == '%' && i + 2 < encoded.length) {
                val hex = encoded.substring(i + 1, i + 3)
                val code = hex.toIntOrNull(16)
                if (code != null) {
                    bytes.add(code.toByte())
                    i += 3
                } else {
                    val rawBytes = c.toString().encodeToByteArray()
                    for (b in rawBytes) bytes.add(b)
                    i++
                }
            } else {
                val rawBytes = c.toString().encodeToByteArray()
                for (b in rawBytes) bytes.add(b)
                i++
            }
        }
        return bytes.toByteArray().decodeToString()
    }
}
