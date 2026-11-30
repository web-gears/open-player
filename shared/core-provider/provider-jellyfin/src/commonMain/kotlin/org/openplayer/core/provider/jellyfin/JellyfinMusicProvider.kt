package org.openplayer.core.provider.jellyfin

import org.openplayer.core.model.*
import org.openplayer.core.provider.*
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.plugins.websocket.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.websocket.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitCancellation
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class JellyfinMusicProvider(
    private val httpClient: HttpClient = createDefaultJellyfinHttpClient()
) : MusicServerProvider {

    override val providerType: ServerType = ServerType.JELLYFIN

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var activeJamGroupId: String? = null
    private var activeJamHostUserId: String? = null
    private var activeJamRelayToken: String? = null
    private var activeJamHostSessionId: String? = null
    private var activeJamServerUrl: String? = null
    private var activeJamRole: JamRole = JamRole.NONE
    private var activeJamHostDeviceId: String? = null
    private var activeJamHostDeviceName: String? = null

    private val jamEventBus = MutableSharedFlow<JamWireEvent>(
        replay = 1,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private fun authHeader(
        deviceId: String,
        deviceName: String,
        token: String? = null
    ): String = buildString {
        val safeDevice = deviceName.replace('"', '\'')
        val safeId = deviceId.replace('"', '\'')
        append("MediaBrowser Client=\"OpenPlayer\", ")
        append("Device=\"$safeDevice\", ")
        append("DeviceId=\"$safeId\", ")
        append("Version=\"1.0.0\"")
        if (!token.isNullOrBlank()) {
            append(", Token=\"$token\"")
        }
    }

    private fun HttpRequestBuilder.applyAuth(
        deviceId: String,
        deviceName: String,
        token: String? = null
    ) {
        val auth = authHeader(deviceId, deviceName, token)
        header(HttpHeaders.Authorization, auth)
        header("X-Emby-Authorization", auth)
        if (!token.isNullOrBlank()) {
            header("X-Emby-Token", token)
            header("X-MediaBrowser-Token", token)
        }
    }

    override suspend fun authenticateByName(
        baseUrl: String,
        username: String,
        password: String,
        deviceId: String,
        deviceName: String
    ): Result<ServerConnectionConfig> = runCatching {
        val cleanUrl = normalizeServerUrl(baseUrl)
        val httpResponse = httpClient.post("$cleanUrl/Users/AuthenticateByName") {
            contentType(ContentType.Application.Json)
            applyAuth(deviceId, deviceName)
            setBody(JellyfinAuthRequest(username = username, password = password))
        }

        if (!httpResponse.status.isSuccess()) {
            val errorText = runCatching { httpResponse.bodyAsText() }.getOrDefault("")
            if (httpResponse.status == HttpStatusCode.Unauthorized) {
                throw IllegalStateException("Invalid username or password.")
            }
            throw IllegalStateException("Authentication failed (HTTP ${httpResponse.status.value}): ${errorText.ifBlank { httpResponse.status.description }}")
        }

        val response: JellyfinAuthResponse = httpResponse.body()
        ServerConnectionConfig(
            serverId = response.serverId,
            serverName = "Jellyfin (${cleanUrl.substringAfter("://")})",
            baseUrl = cleanUrl,
            providerType = ServerType.JELLYFIN,
            userId = response.user.id,
            username = response.user.name,
            accessToken = response.accessToken,
            deviceId = deviceId,
            deviceName = deviceName
        )
    }

    override suspend fun initiateQuickConnect(
        baseUrl: String,
        deviceId: String,
        deviceName: String
    ): Result<QuickConnectChallenge> = runCatching {
        val cleanUrl = normalizeServerUrl(baseUrl)
        val response = httpClient.post("$cleanUrl/QuickConnect/Initiate") {
            applyAuth(deviceId, deviceName)
        }

        if (!response.status.isSuccess()) {
            val errorText = runCatching { response.bodyAsText() }.getOrDefault("")
            if (response.status == HttpStatusCode.Unauthorized || errorText.contains("disabled", ignoreCase = true)) {
                throw IllegalStateException("QuickConnect is disabled on this Jellyfin server. Enable it in Jellyfin Dashboard > General, or sign in with Username & Password.")
            }
            throw IllegalStateException("Failed to initiate QuickConnect (HTTP ${response.status.value}): ${errorText.ifBlank { response.status.description }}")
        }

        val res: JellyfinQuickConnectResult = response.body()
        QuickConnectChallenge(secret = res.secret, code = res.code)
    }

    override suspend fun pollQuickConnect(
        baseUrl: String,
        secret: String,
        deviceId: String,
        deviceName: String
    ): Result<ServerConnectionConfig?> = runCatching {
        val cleanUrl = normalizeServerUrl(baseUrl)
        val checkResponse = httpClient.get("$cleanUrl/QuickConnect/Connect") {
            parameter("secret", secret)
            applyAuth(deviceId, deviceName)
        }

        if (!checkResponse.status.isSuccess()) return@runCatching null
        val check: JellyfinQuickConnectResult = checkResponse.body()
        if (!check.authenticated) return@runCatching null

        val authHttpResponse = httpClient.post("$cleanUrl/Users/AuthenticateWithQuickConnect") {
            contentType(ContentType.Application.Json)
            applyAuth(deviceId, deviceName)
            setBody(JellyfinQuickConnectAuthRequest(secret = secret))
        }

        if (!authHttpResponse.status.isSuccess()) {
            val errorText = runCatching { authHttpResponse.bodyAsText() }.getOrDefault("")
            throw IllegalStateException("QuickConnect login failed (HTTP ${authHttpResponse.status.value}): $errorText")
        }

        val authRes: JellyfinAuthResponse = authHttpResponse.body()
        ServerConnectionConfig(
            serverId = authRes.serverId,
            serverName = "Jellyfin (${cleanUrl.substringAfter("://")})",
            baseUrl = cleanUrl,
            providerType = ServerType.JELLYFIN,
            userId = authRes.user.id,
            username = authRes.user.name,
            accessToken = authRes.accessToken,
            deviceId = deviceId,
            deviceName = deviceName
        )
    }

    override suspend fun validateSession(config: ServerConnectionConfig): Result<Boolean> = runCatching {
        val cleanUrl = normalizeServerUrl(config.baseUrl)
        val response = httpClient.get("$cleanUrl/Users/${config.userId}") {
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
        }
        if (response.status == HttpStatusCode.Unauthorized || response.status == HttpStatusCode.Forbidden) {
            false
        } else {
            response.status.isSuccess()
        }
    }

    override suspend fun fetchArtistsPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int
    ): Result<PaginatedResult<Artist>> = runCatching {
        val res: JellyfinItemsResponse = httpClient.get("${config.baseUrl}/Artists") {
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            parameter("UserId", config.userId)
            parameter("StartIndex", startIndex)
            parameter("Limit", limit)
            parameter("Recursive", true)
            parameter("Fields", "Genres,ChildCount,Overview")
        }.body()

        val artists = res.items.map { dto ->
            Artist(
                id = dto.id,
                serverId = config.serverId,
                providerType = ServerType.JELLYFIN,
                name = dto.name,
                genres = dto.genres,
                albumCount = dto.childCount ?: 0,
                isFavorite = dto.userData?.isFavorite == true,
                artworkId = dto.id
            )
        }
        PaginatedResult(
            items = artists,
            totalCount = res.totalRecordCount,
            startIndex = startIndex,
            hasMore = startIndex + artists.size < res.totalRecordCount
        )
    }

    override suspend fun fetchAlbumsPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int,
        minDateLastSavedEpochMs: Long?
    ): Result<PaginatedResult<Album>> = runCatching {
        val res: JellyfinItemsResponse = httpClient.get("${config.baseUrl}/Users/${config.userId}/Items") {
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            parameter("IncludeItemTypes", "MusicAlbum")
            parameter("Recursive", true)
            parameter("StartIndex", startIndex)
            parameter("Limit", limit)
            parameter("Fields", "Genres,ProductionYear,ChildCount,DateLastSaved")
            minDateLastSavedEpochMs?.let {
                parameter("MinDateLastSaved", Instant.fromEpochMilliseconds(it).toString())
            }
        }.body()

        val nowMs = Clock.System.now().toEpochMilliseconds()
        val albums = res.items.map { dto ->
            Album(
                id = dto.id,
                serverId = config.serverId,
                providerType = ServerType.JELLYFIN,
                title = dto.name,
                artistId = dto.artistItems.firstOrNull()?.id,
                artistName = dto.albumArtist ?: dto.artists.firstOrNull().orEmpty(),
                releaseYear = dto.productionYear,
                genres = dto.genres,
                trackCount = dto.childCount ?: 0,
                durationMs = (dto.runTimeTicks ?: 0L) / 10_000L,
                isFavorite = dto.userData?.isFavorite == true,
                artworkId = dto.id,
                updatedAtEpochMs = nowMs
            )
        }
        PaginatedResult(
            items = albums,
            totalCount = res.totalRecordCount,
            startIndex = startIndex,
            hasMore = startIndex + albums.size < res.totalRecordCount
        )
    }

    override suspend fun fetchTracksPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int,
        minDateLastSavedEpochMs: Long?
    ): Result<PaginatedResult<Track>> = runCatching {
        val res: JellyfinItemsResponse = httpClient.get("${config.baseUrl}/Users/${config.userId}/Items") {
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            parameter("IncludeItemTypes", "Audio")
            parameter("Recursive", true)
            parameter("StartIndex", startIndex)
            parameter("Limit", limit)
            parameter("Fields", "Genres,ProductionYear,MediaSources,NormalizationGain,CommunityRating")
            minDateLastSavedEpochMs?.let {
                parameter("MinDateLastSaved", Instant.fromEpochMilliseconds(it).toString())
            }
        }.body()

        val nowMs = Clock.System.now().toEpochMilliseconds()
        val tracks = res.items.map { it.toDomainTrack(config.serverId, nowMs) }
        PaginatedResult(
            items = tracks,
            totalCount = res.totalRecordCount,
            startIndex = startIndex,
            hasMore = startIndex + tracks.size < res.totalRecordCount
        )
    }

    override suspend fun fetchArtistTopTracks(
        config: ServerConnectionConfig,
        artistId: String,
        limit: Int
    ): Result<List<Track>> = runCatching {
        val res: JellyfinItemsResponse = httpClient.get("${config.baseUrl}/Users/${config.userId}/Items") {
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            parameter("ArtistIds", artistId)
            parameter("IncludeItemTypes", "Audio")
            parameter("Recursive", true)
            parameter("SortBy", "CommunityRating,PlayCount,SortName")
            parameter("SortOrder", "Descending")
            parameter("Limit", limit)
            parameter("Fields", "Genres,ProductionYear,MediaSources,NormalizationGain,CommunityRating")
        }.body()

        val nowMs = Clock.System.now().toEpochMilliseconds()
        res.items
            .map { it.toDomainTrack(config.serverId, nowMs) }
            .sortedByDescending { it.bestOfScore }
    }

    override suspend fun fetchPlaylists(config: ServerConnectionConfig): Result<List<Playlist>> = runCatching {
        val res: JellyfinItemsResponse = httpClient.get("${config.baseUrl}/Users/${config.userId}/Items") {
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            parameter("IncludeItemTypes", "Playlist")
            parameter("Recursive", true)
            parameter("Fields", "ChildCount")
        }.body()

        val nowMs = Clock.System.now().toEpochMilliseconds()
        res.items.map { dto ->
            Playlist(
                id = dto.id,
                serverId = config.serverId,
                providerType = ServerType.JELLYFIN,
                name = dto.name,
                trackCount = dto.childCount ?: 0,
                durationMs = (dto.runTimeTicks ?: 0L) / 10_000L,
                artworkId = dto.id,
                updatedAtEpochMs = nowMs
            )
        }
    }

    override suspend fun fetchPlaylistTracks(
        config: ServerConnectionConfig,
        playlistId: String
    ): Result<List<Track>> = runCatching {
        val res: JellyfinItemsResponse = httpClient.get("${config.baseUrl}/Playlists/$playlistId/Items") {
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            parameter("UserId", config.userId)
            parameter("Fields", "Genres,ProductionYear,MediaSources,NormalizationGain,CommunityRating")
        }.body()

        val nowMs = Clock.System.now().toEpochMilliseconds()
        res.items.mapIndexed { idx, dto ->
            dto.toDomainTrack(config.serverId, nowMs).copy(trackNumber = idx + 1)
        }
    }

    override suspend fun createPlaylist(
        config: ServerConnectionConfig,
        name: String,
        trackIds: List<String>
    ): Result<Playlist> = runCatching {
        val res: JellyfinCreatePlaylistResponse = httpClient.post("${config.baseUrl}/Playlists") {
            contentType(ContentType.Application.Json)
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            setBody(
                JellyfinCreatePlaylistRequest(
                    name = name,
                    ids = trackIds,
                    userId = config.userId
                )
            )
        }.body()

        Playlist(
            id = res.id,
            serverId = config.serverId,
            providerType = ServerType.JELLYFIN,
            name = name,
            trackCount = trackIds.size,
            updatedAtEpochMs = Clock.System.now().toEpochMilliseconds()
        )
    }

    override suspend fun addTracksToPlaylist(
        config: ServerConnectionConfig,
        playlistId: String,
        trackIds: List<String>
    ): Result<Unit> = runCatching {
        httpClient.post("${config.baseUrl}/Playlists/$playlistId/Items") {
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            parameter("Ids", trackIds.joinToString(","))
            parameter("UserId", config.userId)
        }
    }

    override suspend fun setFavorite(
        config: ServerConnectionConfig,
        itemId: String,
        isFavorite: Boolean
    ): Result<Unit> = runCatching {
        val url = "${config.baseUrl}/Users/${config.userId}/FavoriteItems/$itemId"
        if (isFavorite) {
            httpClient.post(url) {
                applyAuth(config.deviceId, config.deviceName, config.accessToken)
            }
        } else {
            httpClient.delete(url) {
                applyAuth(config.deviceId, config.deviceName, config.accessToken)
            }
        }
    }

    override fun buildAudioStreamUrl(
        config: ServerConnectionConfig,
        track: Track,
        preset: AudioStreamPreset,
        startPositionMs: Long
    ): String {
        val base = "${config.baseUrl.trimEnd('/')}/Audio/${track.id}/universal"
        return buildString {
            append(base)
            append("?UserId=${config.userId}")
            append("&DeviceId=${config.deviceId}")
            append("&Container=$SUPPORTED_DIRECT_CONTAINERS")
            append("&TranscodingProtocol=http")
            append("&EnableRedirection=true")
            append("&EnableRemoteMedia=true")
            if (preset.isDirectPlay) {
                append("&MaxStreamingBitrate=140000000")
                append("&AudioCodec=mp3")
                append("&TranscodingContainer=mp3")
                append("&AudioBitRate=320000")
            } else {
                val codec = preset.preferredCodec.split(',').firstOrNull()?.trim() ?: "mp3"
                val container = preset.preferredContainer.split(',').firstOrNull()?.trim() ?: "mp3"
                append("&AudioCodec=$codec")
                append("&TranscodingContainer=$container")
                preset.maxBitrateKbps?.let { kbps ->
                    val bps = kbps * 1000
                    append("&MaxStreamingBitrate=$bps")
                    append("&AudioBitRate=$bps")
                }
            }
            if (startPositionMs > 0L) {
                append("&StartTimeTicks=${startPositionMs * 10_000L}")
            }
            appendAuthQueryParams(config)
        }
    }

    override fun buildFallbackTranscodeStreamUrl(
        config: ServerConnectionConfig,
        track: Track,
        bitrateKbps: Int,
        startPositionMs: Long
    ): String {
        val base = "${config.baseUrl.trimEnd('/')}/Audio/${track.id}/stream.mp3"
        return buildString {
            append(base)
            append("?static=false")
            append("&audioCodec=mp3")
            append("&audioBitRate=${bitrateKbps * 1000}")
            append("&UserId=${config.userId}")
            append("&DeviceId=${config.deviceId}")
            if (startPositionMs > 0L) {
                append("&StartTimeTicks=${startPositionMs * 10_000L}")
            }
            appendAuthQueryParams(config)
        }
    }

    override fun buildDirectStaticStreamUrl(
        config: ServerConnectionConfig,
        track: Track
    ): String {
        val base = "${config.baseUrl.trimEnd('/')}/Audio/${track.id}/stream"
        return buildString {
            append(base)
            append("?static=true")
            append("&UserId=${config.userId}")
            append("&DeviceId=${config.deviceId}")
            appendAuthQueryParams(config)
        }
    }

    private fun StringBuilder.appendAuthQueryParams(config: ServerConnectionConfig) {
        append("&ApiKey=${config.accessToken}")
        append("&api_key=${config.accessToken}")
        append("&X-Emby-Token=${config.accessToken}")
        append("&token=${config.accessToken}")
    }

    override fun buildArtworkUrl(
        config: ServerConnectionConfig,
        itemId: String,
        maxWidthPx: Int
    ): String =
        "${config.baseUrl.trimEnd('/')}/Items/$itemId/Images/Primary?maxWidth=$maxWidthPx&quality=85&ApiKey=${config.accessToken}&api_key=${config.accessToken}"

    override suspend fun reportPlaybackStarted(
        config: ServerConnectionConfig,
        trackId: String,
        positionMs: Long
    ): Result<Unit> = runCatching {
        httpClient.post("${config.baseUrl}/Sessions/Playing") {
            contentType(ContentType.Application.Json)
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            setBody(JellyfinPlaybackInfoReport(itemId = trackId, positionTicks = positionMs * 10_000L))
        }
    }

    override suspend fun reportPlaybackProgress(
        config: ServerConnectionConfig,
        trackId: String,
        positionMs: Long,
        isPaused: Boolean
    ): Result<Unit> = runCatching {
        httpClient.post("${config.baseUrl}/Sessions/Playing/Progress") {
            contentType(ContentType.Application.Json)
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            setBody(
                JellyfinPlaybackInfoReport(
                    itemId = trackId,
                    positionTicks = positionMs * 10_000L,
                    isPaused = isPaused
                )
            )
        }
    }

    override suspend fun reportPlaybackStopped(
        config: ServerConnectionConfig,
        trackId: String,
        positionMs: Long
    ): Result<Unit> = runCatching {
        httpClient.post("${config.baseUrl}/Sessions/Playing/Stopped") {
            contentType(ContentType.Application.Json)
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            setBody(JellyfinPlaybackInfoReport(itemId = trackId, positionTicks = positionMs * 10_000L))
        }
    }

    override suspend fun createPartyJamSession(
        config: ServerConnectionConfig,
        permissions: JamPermissions
    ): Result<JamSessionState> = runCatching {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        val randomSuffix = kotlin.random.Random.nextInt(100_000, 999_999).toString(36)
        val groupId = "jam-${(nowMs % 1_000_000).toString(36)}-$randomSuffix"
        val hostSessionId = "${config.deviceId}-${config.userId}"
        activeJamGroupId = groupId
        activeJamHostUserId = config.userId
        activeJamRelayToken = config.accessToken
        activeJamHostSessionId = hostSessionId
        activeJamHostDeviceId = config.deviceId
        activeJamHostDeviceName = config.deviceName
        activeJamServerUrl = config.baseUrl
        activeJamRole = JamRole.HOST_SPEAKER

        val payload = JamQrPayload(
            providerType = ServerType.JELLYFIN,
            serverUrl = config.baseUrl,
            serverId = config.serverId,
            jamGroupId = groupId,
            hostSessionId = hostSessionId,
            hostUserName = config.username,
            hostDeviceName = config.deviceName,
            permissions = permissions,
            hostUserId = config.userId,
            relayToken = config.accessToken,
            hostDeviceId = config.deviceId
        )
        val encodedJson = json.encodeToString(payload)
        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
        val encodedPayload = kotlin.io.encoding.Base64.UrlSafe.encode(encodedJson.encodeToByteArray())
        val deepLink = "https://openplayer.org/jam#server=${config.serverId}&group=$groupId&hostSession=$hostSessionId&relayToken=${config.accessToken}&hostDeviceId=${config.deviceId}&payload=$encodedPayload"
        JamSessionState(
            isActive = true,
            role = JamRole.HOST_SPEAKER,
            jamGroupId = groupId,
            hostSessionId = hostSessionId,
            hostDisplayName = "${config.username}'s ${config.deviceName}",
            serverType = ServerType.JELLYFIN,
            participants = listOf(
                JamParticipant(
                    userId = config.userId,
                    userName = config.username,
                    deviceName = config.deviceName,
                    isHost = true,
                    joinedAtEpochMs = nowMs
                )
            ),
            permissions = permissions,
            qrDeepLinkUri = deepLink,
            hostUserId = config.userId,
            relayToken = config.accessToken,
            hostDeviceId = config.deviceId
        )
    }

    override suspend fun joinPartyJamSession(
        config: ServerConnectionConfig,
        qrPayload: JamQrPayload
    ): Result<JamSessionState> = runCatching {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        val groupId = qrPayload.jamGroupId.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Missing Party Jam group identifier.")
        val resolvedHostDeviceId = qrPayload.hostDeviceId.ifBlank {
            if (qrPayload.hostUserId.isNotBlank() && qrPayload.hostSessionId.endsWith("-${qrPayload.hostUserId}")) {
                qrPayload.hostSessionId.removeSuffix("-${qrPayload.hostUserId}")
            } else {
                qrPayload.hostSessionId
            }
        }
        val resolvedHostDeviceName = qrPayload.hostDeviceName.ifBlank { "Host Cockpit" }
        activeJamGroupId = groupId
        activeJamHostUserId = qrPayload.hostUserId.ifBlank { config.userId }
        activeJamRelayToken = qrPayload.relayToken.ifBlank { config.accessToken }
        activeJamHostSessionId = qrPayload.hostSessionId
        activeJamHostDeviceId = resolvedHostDeviceId
        activeJamHostDeviceName = resolvedHostDeviceName
        activeJamServerUrl = qrPayload.serverUrl.ifBlank { config.baseUrl }
        activeJamRole = JamRole.GUEST_CONTROLLER

        val hostParticipant = JamParticipant(
            userId = qrPayload.hostUserId.ifBlank { "host" },
            userName = qrPayload.hostUserName,
            deviceName = qrPayload.hostDeviceName,
            isHost = true,
            joinedAtEpochMs = nowMs
        )
        val guestParticipant = JamParticipant(
            userId = config.userId,
            userName = config.username,
            deviceName = config.deviceName,
            isHost = false,
            joinedAtEpochMs = nowMs
        )

        // Register guest presence on the server so the host displays this connected guest
        registerGuestPresence(
            serverBaseUrl = activeJamServerUrl ?: config.baseUrl,
            hostUserId = activeJamHostUserId!!,
            relayToken = activeJamRelayToken!!,
            hostDeviceId = resolvedHostDeviceId,
            hostDeviceName = resolvedHostDeviceName,
            groupId = groupId,
            participant = guestParticipant
        )

        JamSessionState(
            isActive = true,
            role = JamRole.GUEST_CONTROLLER,
            jamGroupId = groupId,
            hostSessionId = qrPayload.hostSessionId,
            hostDisplayName = "${qrPayload.hostUserName} (${qrPayload.hostDeviceName})",
            serverType = ServerType.JELLYFIN,
            participants = listOf(hostParticipant, guestParticipant),
            permissions = qrPayload.permissions,
            hostUserId = activeJamHostUserId,
            relayToken = activeJamRelayToken,
            hostDeviceId = resolvedHostDeviceId
        )
    }

    override suspend fun leavePartyJamSession(config: ServerConnectionConfig): Result<Unit> = runCatching {
        val groupId = activeJamGroupId
        val hostUserId = activeJamHostUserId
        val relayToken = activeJamRelayToken
        val hostDeviceId = activeJamHostDeviceId ?: config.deviceId
        val hostDeviceName = activeJamHostDeviceName ?: config.deviceName
        if (groupId != null && hostUserId != null && relayToken != null) {
            registerGuestPresence(
                serverBaseUrl = activeJamServerUrl ?: config.baseUrl,
                hostUserId = hostUserId,
                relayToken = relayToken,
                hostDeviceId = hostDeviceId,
                hostDeviceName = hostDeviceName,
                groupId = groupId,
                participant = JamParticipant(
                    userId = config.userId,
                    userName = config.username,
                    deviceName = config.deviceName,
                    isHost = false,
                    joinedAtEpochMs = 0L
                ),
                isLeaving = true
            )
        }
        activeJamGroupId = null
        activeJamHostUserId = null
        activeJamRelayToken = null
        activeJamHostSessionId = null
        activeJamHostDeviceId = null
        activeJamHostDeviceName = null
        activeJamServerUrl = null
        activeJamRole = JamRole.NONE
    }

    private suspend fun registerGuestPresence(
        serverBaseUrl: String,
        hostUserId: String,
        relayToken: String,
        hostDeviceId: String,
        hostDeviceName: String,
        groupId: String,
        participant: JamParticipant,
        isLeaving: Boolean = false
    ) = runCatching {
        val cleanUrl = normalizeServerUrl(serverBaseUrl)
        val prefId = "openplayer_jam_guests_$groupId"
        val existingResp = httpClient.get("$cleanUrl/DisplayPreferences/$prefId?userId=$hostUserId&client=OpenPlayer") {
            applyAuth(hostDeviceId, hostDeviceName, relayToken)
        }
        val currentMap = if (existingResp.status.isSuccess()) {
            existingResp.body<JellyfinDisplayPreferencesDto>().customPrefs.toMutableMap()
        } else {
            mutableMapOf()
        }

        val guestKey = "guest_${participant.userId}_${participant.deviceName.hashCode()}"
        if (isLeaving) {
            currentMap.remove(guestKey)
        } else {
            currentMap[guestKey] = json.encodeToString(participant)
        }

        httpClient.post("$cleanUrl/DisplayPreferences/$prefId?userId=$hostUserId&client=OpenPlayer") {
            contentType(ContentType.Application.Json)
            applyAuth(hostDeviceId, hostDeviceName, relayToken)
            setBody(
                JellyfinDisplayPreferencesDto(
                    id = prefId,
                    customPrefs = currentMap,
                    client = "OpenPlayer"
                )
            )
        }
    }

    private var commandCounter = 0L
    private var stateCounter = 0L

    override suspend fun sendJamCommand(
        config: ServerConnectionConfig,
        hostSessionId: String,
        command: JamRemoteCommand
    ): Result<Unit> = runCatching {
        jamEventBus.tryEmit(JamWireEvent.CommandReceived(command))
        val groupId = activeJamGroupId ?: "car-jam-group"
        val serializedCmd = json.encodeToString(command)
        val nowMs = Clock.System.now().toEpochMilliseconds()
        val commandId = "${config.deviceId}-$nowMs-${commandCounter++}"
        val cleanUrl = normalizeServerUrl(activeJamServerUrl ?: config.baseUrl)

        val targetUserId = activeJamHostUserId ?: config.userId
        val authToken = activeJamRelayToken ?: config.accessToken
        val isGuest = (activeJamRole == JamRole.GUEST_CONTROLLER)
        val authDeviceId = if (isGuest && !activeJamHostDeviceId.isNullOrBlank()) {
            activeJamHostDeviceId!!
        } else {
            config.deviceId
        }
        val authDeviceName = if (isGuest && !activeJamHostDeviceName.isNullOrBlank()) {
            activeJamHostDeviceName!!
        } else {
            config.deviceName
        }

        val response = httpClient.post("$cleanUrl/DisplayPreferences/openplayer_jam_cmd_$groupId?userId=$targetUserId&client=OpenPlayer") {
            contentType(ContentType.Application.Json)
            applyAuth(authDeviceId, authDeviceName, authToken)
            setBody(
                JellyfinDisplayPreferencesDto(
                    id = "openplayer_jam_cmd_$groupId",
                    customPrefs = mapOf(
                        "command" to serializedCmd,
                        "seq" to commandId,
                        "senderDeviceId" to config.deviceId,
                        "timestamp" to nowMs.toString()
                    ),
                    client = "OpenPlayer"
                )
            )
        }
        if (!response.status.isSuccess()) {
            val errBody = runCatching { response.bodyAsText() }.getOrDefault("")
            val isAuthError = response.status == HttpStatusCode.Unauthorized || response.status == HttpStatusCode.Forbidden
            val hint = if (isAuthError && isGuest) {
                if (activeJamRelayToken == config.accessToken) {
                    " (Host relay token is missing from Jam link. Please refresh the QR code on the car host device and scan again.)"
                } else {
                    " (Host session has expired on Jellyfin server. Please re-authenticate on the host car device and refresh the Jam QR code.)"
                }
            } else {
                val desc = errBody.ifBlank { response.status.description }
                if (desc.isNotBlank()) " $desc" else ""
            }
            throw IllegalStateException("Failed to send Jam command to host (HTTP ${response.status.value}):$hint")
        }
    }

    override suspend fun broadcastHostJamState(
        config: ServerConnectionConfig,
        snapshot: PlaybackStateSnapshot
    ): Result<Unit> = runCatching {
        val hostSessionId = "${config.deviceId}-${config.userId}"
        jamEventBus.tryEmit(JamWireEvent.StateUpdated(snapshot, hostSessionId))
        val groupId = activeJamGroupId ?: "car-jam-group"
        val serializedSnapshot = json.encodeToString(snapshot)
        val nowMs = Clock.System.now().toEpochMilliseconds()
        val snapshotId = "${config.deviceId}-$nowMs-${stateCounter++}"
        val cleanUrl = normalizeServerUrl(activeJamServerUrl ?: config.baseUrl)

        val response = httpClient.post("$cleanUrl/DisplayPreferences/openplayer_jam_state_$groupId?userId=${config.userId}&client=OpenPlayer") {
            contentType(ContentType.Application.Json)
            applyAuth(config.deviceId, config.deviceName, config.accessToken)
            setBody(
                JellyfinDisplayPreferencesDto(
                    id = "openplayer_jam_state_$groupId",
                    customPrefs = mapOf(
                        "snapshot" to serializedSnapshot,
                        "seq" to snapshotId,
                        "hostDeviceId" to config.deviceId
                    ),
                    client = "OpenPlayer"
                )
            )
        }
        if (!response.status.isSuccess()) {
            val errBody = runCatching { response.bodyAsText() }.getOrDefault("")
            throw IllegalStateException("Failed to broadcast Host state (HTTP ${response.status.value}): ${errBody.ifBlank { response.status.description }}")
        }
    }

    override fun observeJamEvents(config: ServerConnectionConfig): Flow<JamWireEvent> = channelFlow {
        val localJob = launch {
            jamEventBus.collect { event ->
                send(event)
            }
        }

        val pollJob = launch {
            val groupId = activeJamGroupId ?: "car-jam-group"
            val cleanUrl = normalizeServerUrl(activeJamServerUrl ?: config.baseUrl)
            var lastProcessedCommandId: String? = null
            var lastProcessedSnapshotId: String? = null

            val isHost = (activeJamRole == JamRole.HOST_SPEAKER)
            val targetUserId = activeJamHostUserId ?: config.userId
            val authToken = activeJamRelayToken ?: config.accessToken
            val authDeviceId = if (!isHost && !activeJamHostDeviceId.isNullOrBlank()) {
                activeJamHostDeviceId!!
            } else {
                config.deviceId
            }
            val authDeviceName = if (!isHost && !activeJamHostDeviceName.isNullOrBlank()) {
                activeJamHostDeviceName!!
            } else {
                config.deviceName
            }
            var loopCount = 0L

            while (isActive) {
                try {
                    // 1. Host listens for Guest commands
                    if (isHost) {
                        val cmdResponse = httpClient.get("$cleanUrl/DisplayPreferences/openplayer_jam_cmd_$groupId?userId=$targetUserId&client=OpenPlayer") {
                            applyAuth(authDeviceId, authDeviceName, authToken)
                        }
                        if (cmdResponse.status.isSuccess()) {
                            val dto = cmdResponse.body<JellyfinDisplayPreferencesDto>()
                            val senderDevice = dto.customPrefs["senderDeviceId"]
                            val cmdId = dto.customPrefs["seq"]
                            if (!cmdId.isNullOrBlank() && cmdId != lastProcessedCommandId && senderDevice != config.deviceId) {
                                lastProcessedCommandId = cmdId
                                val cmdJson = dto.customPrefs["command"]
                                if (!cmdJson.isNullOrBlank()) {
                                    val cmd = json.decodeFromString<JamRemoteCommand>(cmdJson)
                                    send(JamWireEvent.CommandReceived(cmd))
                                }
                            }
                        }
                    }

                    // 2. Guest listens for Host state snapshot
                    if (!isHost) {
                        val stateResponse = httpClient.get("$cleanUrl/DisplayPreferences/openplayer_jam_state_$groupId?userId=$targetUserId&client=OpenPlayer") {
                            applyAuth(authDeviceId, authDeviceName, authToken)
                        }
                        if (stateResponse.status.isSuccess()) {
                            val dto = stateResponse.body<JellyfinDisplayPreferencesDto>()
                            val hostDevice = dto.customPrefs["hostDeviceId"]
                            val snapId = dto.customPrefs["seq"]
                            if (!snapId.isNullOrBlank() && snapId != lastProcessedSnapshotId && hostDevice != config.deviceId) {
                                lastProcessedSnapshotId = snapId
                                val snapJson = dto.customPrefs["snapshot"]
                                if (!snapJson.isNullOrBlank()) {
                                    val snap = json.decodeFromString<PlaybackStateSnapshot>(snapJson)
                                    send(JamWireEvent.StateUpdated(snap, hostSessionId = hostDevice ?: "host"))
                                }
                            }
                        }
                    }

                    // 3. Presence tracking (every ~2.4 seconds, loopCount % 3L == 0L)
                    if (loopCount % 3L == 0L) {
                        val guestsPrefId = "openplayer_jam_guests_$groupId"
                        if (isHost) {
                            val guestsResp = httpClient.get("$cleanUrl/DisplayPreferences/$guestsPrefId?userId=$targetUserId&client=OpenPlayer") {
                                applyAuth(authDeviceId, authDeviceName, authToken)
                            }
                            if (guestsResp.status.isSuccess()) {
                                val dto = guestsResp.body<JellyfinDisplayPreferencesDto>()
                                val now = Clock.System.now().toEpochMilliseconds()
                                val activeGuests = dto.customPrefs.entries
                                    .filter { it.key.startsWith("guest_") }
                                    .mapNotNull { entry ->
                                        runCatching { json.decodeFromString<JamParticipant>(entry.value) }.getOrNull()
                                    }
                                    .filter { p ->
                                        val age = now - p.joinedAtEpochMs
                                        // Tolerate reasonable clock skew between host and guest devices (up to 5 min skew or 2 min age)
                                        age in -300_000L..120_000L || p.joinedAtEpochMs <= 0L
                                    }
                                val hostParticipant = JamParticipant(
                                    userId = config.userId,
                                    userName = config.username,
                                    deviceName = config.deviceName,
                                    isHost = true,
                                    joinedAtEpochMs = now
                                )
                                send(JamWireEvent.ParticipantsChanged(listOf(hostParticipant) + activeGuests))
                            }
                        } else {
                            val now = Clock.System.now().toEpochMilliseconds()
                            val myParticipant = JamParticipant(
                                userId = config.userId,
                                userName = config.username,
                                deviceName = config.deviceName,
                                isHost = false,
                                joinedAtEpochMs = now
                            )
                            registerGuestPresence(
                                serverBaseUrl = activeJamServerUrl ?: config.baseUrl,
                                hostUserId = targetUserId,
                                relayToken = authToken,
                                hostDeviceId = authDeviceId,
                                hostDeviceName = authDeviceName,
                                groupId = groupId,
                                participant = myParticipant
                            )
                        }
                    }
                    loopCount++
                } catch (e: Exception) {
                    // Resilient to temporary network hiccups
                }
                delay(800)
            }
        }

        try {
            awaitCancellation()
        } finally {
            localJob.cancel()
            pollJob.cancel()
        }
    }

    internal fun JellyfinItemDto.toDomainTrack(serverId: String, nowMs: Long): Track {
        val primarySource = mediaSources.firstOrNull()
        val normGain = normalizationGain ?: primarySource?.normalizationGain
        val artistPrimary = artistItems.firstOrNull()
        return Track(
            id = id,
            serverId = serverId,
            providerType = ServerType.JELLYFIN,
            title = name,
            albumId = albumId,
            albumTitle = album.orEmpty(),
            artistId = artistPrimary?.id,
            artistName = artistPrimary?.name ?: artists.firstOrNull().orEmpty(),
            albumArtistName = albumArtist ?: artistPrimary?.name ?: artists.firstOrNull().orEmpty(),
            featuredArtists = if (artists.size > 1) artists.drop(1) else emptyList(),
            trackNumber = indexNumber ?: 1,
            discNumber = parentIndexNumber ?: 1,
            durationMs = (runTimeTicks ?: 0L) / 10_000L,
            genres = genres,
            releaseYear = productionYear,
            container = container ?: primarySource?.container,
            bitrateKbps = primarySource?.bitrate?.let { it / 1000 },
            sizeBytes = primarySource?.size,
            isFavorite = userData?.isFavorite == true,
            communityRating = communityRating,
            playCount = userData?.playCount ?: 0,
            replayGain = ReplayGainInfo(
                trackGainDb = normGain,
                fallbackNormalizationDb = normGain
            ),
            artworkId = resolveTrackArtworkId(
                trackId = id,
                albumId = albumId,
                imageTags = imageTags,
                albumPrimaryImageTag = albumPrimaryImageTag
            ),
            updatedAtEpochMs = nowMs
        )
    }

    companion object {
        private const val SUPPORTED_DIRECT_CONTAINERS =
            "mp3,flac,ogg,opus,aac,m4a%7Caac,m4b%7Caac,mp4%7Caac,wav,webm%7Copus"

        internal fun resolveTrackArtworkId(
            trackId: String,
            albumId: String?,
            imageTags: Map<String, String>,
            albumPrimaryImageTag: String?
        ): String = when {
            !imageTags["Primary"].isNullOrBlank() -> trackId
            !albumId.isNullOrBlank() && !albumPrimaryImageTag.isNullOrBlank() -> albumId
            !albumId.isNullOrBlank() -> albumId
            else -> trackId
        }

        fun createDefaultJellyfinHttpClient(): HttpClient = HttpClient {
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                        encodeDefaults = true
                    }
                )
            }
            install(WebSockets)
        }
    }
}
