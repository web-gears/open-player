package org.openplayer.core.provider.navidrome

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.datetime.Clock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.openplayer.core.model.*
import org.openplayer.core.provider.*
import kotlin.random.Random

/**
 * Second provider implementation targeting Navidrome / OpenSubsonic servers (Subsonic REST API v1.16.1 JSON).
 * Supports:
 * - Token + salt MD5 authentication verified via `/rest/ping.view`
 * - Paginated Artists (`/rest/getArtists.view`), Albums (`/rest/getAlbumList2.view`), and Tracks (`/rest/search3.view`)
 * - OpenSubsonic `replayGain` (`trackGain`, `albumGain`, `trackPeak`, `albumPeak`)
 * - `/rest/stream.view` with `maxBitRate` & `format` for adaptive transcoding
 * - `/rest/getTopSongs.view` + starred/playCount scoring for Artist "Best Of"
 * - `/rest/scrobble.view` for live Now Playing and play history
 * - Playlists (`/rest/getPlaylists.view`, `/rest/getPlaylist.view`, `/rest/createPlaylist.view`, `/rest/updatePlaylist.view`)
 * - Favorites (`/rest/star.view`, `/rest/unstar.view`)
 */
class NavidromeMusicProvider(
    private val httpClient: HttpClient = createDefaultNavidromeHttpClient()
) : MusicServerProvider {

    override val providerType: ServerType = ServerType.NAVIDROME
    override val supportsPartyJam: Boolean = false

    private fun HttpRequestBuilder.applySubsonicAuth(config: ServerConnectionConfig) {
        val salt = config.subsonicSalt ?: "openplayer"
        val token = config.subsonicTokenMd5 ?: config.accessToken
        parameter("u", config.username)
        parameter("t", token)
        parameter("s", salt)
        parameter("v", SUBSONIC_API_VERSION)
        parameter("c", CLIENT_NAME)
        parameter("f", "json")
    }

    override suspend fun authenticateByName(
        baseUrl: String,
        username: String,
        password: String,
        deviceId: String,
        deviceName: String
    ): Result<ServerConnectionConfig> = runCatching {
        val cleanUrl = normalizeServerUrl(baseUrl)
        require(cleanUrl.isNotBlank()) { "Server URL cannot be empty." }
        require(username.isNotBlank()) { "Username cannot be empty." }
        require(password.isNotBlank()) { "Password cannot be empty." }

        val salt = generateRandomSalt()
        val tokenMd5 = md5Hex(password + salt)

        val response = httpClient.get("$cleanUrl/rest/ping.view") {
            parameter("u", username)
            parameter("t", tokenMd5)
            parameter("s", salt)
            parameter("v", SUBSONIC_API_VERSION)
            parameter("c", CLIENT_NAME)
            parameter("f", "json")
        }

        if (!response.status.isSuccess()) {
            throw IllegalStateException("Navidrome server returned HTTP ${response.status.value}")
        }

        val wrapper: SubsonicEnvelope = response.body()
        val body = wrapper.subsonicResponse
        if (!body.status.equals("ok", ignoreCase = true)) {
            val errMsg = body.error?.message ?: "Invalid Subsonic/Navidrome credentials"
            throw IllegalStateException(errMsg)
        }

        ServerConnectionConfig(
            serverId = "navidrome-${cleanUrl.hashCode().toUInt().toString(16)}",
            serverName = "Navidrome (${cleanUrl.substringAfter("://")})",
            baseUrl = cleanUrl,
            providerType = ServerType.NAVIDROME,
            userId = username,
            username = username,
            accessToken = tokenMd5,
            subsonicSalt = salt,
            subsonicTokenMd5 = tokenMd5,
            deviceId = deviceId,
            deviceName = deviceName
        )
    }

    override suspend fun initiateQuickConnect(
        baseUrl: String,
        deviceId: String,
        deviceName: String
    ): Result<QuickConnectChallenge> =
        Result.failure(UnsupportedOperationException("Navidrome uses Username & Password login."))

    override suspend fun pollQuickConnect(
        baseUrl: String,
        secret: String,
        deviceId: String,
        deviceName: String
    ): Result<ServerConnectionConfig?> = Result.success(null)

    override suspend fun validateSession(config: ServerConnectionConfig): Result<Boolean> = runCatching {
        val cleanUrl = normalizeServerUrl(config.baseUrl)
        val response = httpClient.get("$cleanUrl/rest/ping.view") {
            applySubsonicAuth(config)
        }
        response.status.isSuccess()
    }

    override suspend fun fetchLibraryFingerprint(config: ServerConnectionConfig): Result<String?> = runCatching {
        val cleanUrl = normalizeServerUrl(config.baseUrl)
        val response = httpClient.get("$cleanUrl/rest/getScanStatus.view") {
            applySubsonicAuth(config)
        }
        if (!response.status.isSuccess()) return@runCatching null
        val wrapper: SubsonicEnvelope = response.body()
        val scan = wrapper.subsonicResponse.scanStatus ?: return@runCatching null
        if (scan.scanning == true) return@runCatching null
        "${scan.count ?: 0}:${scan.folderCount ?: 0}:${scan.lastScan.orEmpty()}"
    }

    override suspend fun fetchArtistsPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int
    ): Result<PaginatedResult<Artist>> = runCatching {
        if (startIndex > 0) {
            return@runCatching PaginatedResult(emptyList(), startIndex, startIndex, false)
        }
        val wrapper: SubsonicEnvelope = httpClient.get("${config.baseUrl}/rest/getArtists.view") {
            applySubsonicAuth(config)
        }.body()
        val rawArtists = wrapper.subsonicResponse.artists?.index.orEmpty().flatMap { it.artist }
        val artists = rawArtists.map { dto ->
            Artist(
                id = dto.id,
                serverId = config.serverId,
                providerType = ServerType.NAVIDROME,
                name = dto.name,
                albumCount = dto.albumCount ?: 0,
                isFavorite = !dto.starred.isNullOrBlank(),
                artworkId = dto.coverArt?.takeIf { it.isNotBlank() } ?: dto.id
            )
        }
        PaginatedResult(
            items = artists,
            totalCount = artists.size,
            startIndex = 0,
            hasMore = false
        )
    }

    override suspend fun fetchAlbumsPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int,
        minDateLastSavedEpochMs: Long?
    ): Result<PaginatedResult<Album>> = runCatching {
        val pageSize = limit.coerceIn(1, 500)
        val wrapper: SubsonicEnvelope = httpClient.get("${config.baseUrl}/rest/getAlbumList2.view") {
            applySubsonicAuth(config)
            parameter("type", "alphabeticalByName")
            parameter("offset", startIndex)
            parameter("size", pageSize)
        }.body()

        val nowMs = Clock.System.now().toEpochMilliseconds()
        val rawAlbums = wrapper.subsonicResponse.albumList2?.album.orEmpty()
        val albums = rawAlbums.map { dto ->
            Album(
                id = dto.id,
                serverId = config.serverId,
                providerType = ServerType.NAVIDROME,
                title = dto.name ?: dto.title ?: "Unknown Album",
                artistId = dto.artistId,
                artistName = dto.artist.orEmpty(),
                releaseYear = dto.year,
                genres = listOfNotNull(dto.genre?.takeIf { it.isNotBlank() }),
                trackCount = dto.songCount ?: 0,
                durationMs = (dto.duration ?: 0L) * 1000L,
                isFavorite = !dto.starred.isNullOrBlank(),
                artworkId = dto.coverArt?.takeIf { it.isNotBlank() } ?: dto.id,
                updatedAtEpochMs = nowMs
            )
        }
        val hasMore = albums.size >= pageSize
        PaginatedResult(
            items = albums,
            totalCount = if (hasMore) startIndex + albums.size + 1 else startIndex + albums.size,
            startIndex = startIndex,
            hasMore = hasMore
        )
    }

    override suspend fun fetchTracksPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int,
        minDateLastSavedEpochMs: Long?
    ): Result<PaginatedResult<Track>> = runCatching {
        val pageSize = limit.coerceIn(1, 500)
        val wrapper: SubsonicEnvelope = httpClient.get("${config.baseUrl}/rest/search3.view") {
            applySubsonicAuth(config)
            parameter("query", "")
            parameter("artistCount", 0)
            parameter("albumCount", 0)
            parameter("songCount", pageSize)
            parameter("songOffset", startIndex)
        }.body()

        val nowMs = Clock.System.now().toEpochMilliseconds()
        val rawSongs = wrapper.subsonicResponse.searchResult3?.song.orEmpty()
        val tracks = rawSongs.map { it.toDomainTrack(config.serverId, nowMs) }
        val hasMore = tracks.size >= pageSize
        PaginatedResult(
            items = tracks,
            totalCount = if (hasMore) startIndex + tracks.size + 1 else startIndex + tracks.size,
            startIndex = startIndex,
            hasMore = hasMore
        )
    }

    override suspend fun fetchArtistTopTracks(
        config: ServerConnectionConfig,
        artistId: String,
        limit: Int
    ): Result<List<Track>> = runCatching {
        val wrapper: SubsonicEnvelope = httpClient.get("${config.baseUrl}/rest/getTopSongs.view") {
            applySubsonicAuth(config)
            parameter("artist", artistId)
            parameter("count", limit)
        }.body()
        val nowMs = Clock.System.now().toEpochMilliseconds()
        wrapper.subsonicResponse.topSongs?.song.orEmpty()
            .map { it.toDomainTrack(config.serverId, nowMs) }
            .sortedByDescending { it.bestOfScore }
    }

    override suspend fun fetchPlaylists(config: ServerConnectionConfig): Result<List<Playlist>> = runCatching {
        val wrapper: SubsonicEnvelope = httpClient.get("${config.baseUrl}/rest/getPlaylists.view") {
            applySubsonicAuth(config)
        }.body()
        val nowMs = Clock.System.now().toEpochMilliseconds()
        wrapper.subsonicResponse.playlists?.playlist.orEmpty().map { dto ->
            Playlist(
                id = dto.id,
                serverId = config.serverId,
                providerType = ServerType.NAVIDROME,
                name = dto.name,
                description = dto.comment,
                ownerName = dto.owner,
                isPublic = dto.public == true,
                trackCount = dto.songCount ?: 0,
                durationMs = (dto.duration ?: 0L) * 1000L,
                artworkId = dto.coverArt?.takeIf { it.isNotBlank() } ?: dto.id,
                updatedAtEpochMs = nowMs
            )
        }
    }

    override suspend fun fetchPlaylistTracks(
        config: ServerConnectionConfig,
        playlistId: String
    ): Result<List<Track>> = runCatching {
        val wrapper: SubsonicEnvelope = httpClient.get("${config.baseUrl}/rest/getPlaylist.view") {
            applySubsonicAuth(config)
            parameter("id", playlistId)
        }.body()
        val nowMs = Clock.System.now().toEpochMilliseconds()
        wrapper.subsonicResponse.playlist?.entry.orEmpty().mapIndexed { idx, dto ->
            dto.toDomainTrack(config.serverId, nowMs).copy(trackNumber = idx + 1)
        }
    }

    override suspend fun createPlaylist(
        config: ServerConnectionConfig,
        name: String,
        trackIds: List<String>
    ): Result<Playlist> = runCatching {
        val wrapper: SubsonicEnvelope = httpClient.get("${config.baseUrl}/rest/createPlaylist.view") {
            applySubsonicAuth(config)
            parameter("name", name)
            trackIds.forEach { id -> parameter("songId", id) }
        }.body()
        val createdId = wrapper.subsonicResponse.playlist?.id ?: "pl-${Clock.System.now().toEpochMilliseconds()}"
        Playlist(
            id = createdId,
            serverId = config.serverId,
            providerType = ServerType.NAVIDROME,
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
        httpClient.get("${config.baseUrl}/rest/updatePlaylist.view") {
            applySubsonicAuth(config)
            parameter("playlistId", playlistId)
            trackIds.forEach { id -> parameter("songIdToAdd", id) }
        }
    }

    override suspend fun setFavorite(
        config: ServerConnectionConfig,
        itemId: String,
        isFavorite: Boolean
    ): Result<Unit> = runCatching {
        val endpoint = if (isFavorite) "star.view" else "unstar.view"
        httpClient.get("${config.baseUrl}/rest/$endpoint") {
            applySubsonicAuth(config)
            parameter("id", itemId)
        }
    }

    override fun buildAudioStreamUrl(
        config: ServerConnectionConfig,
        track: Track,
        preset: AudioStreamPreset,
        startPositionMs: Long
    ): String {
        val base = "${config.baseUrl.trimEnd('/')}/rest/stream.view"
        val maxBitRate = preset.maxBitrateKbps ?: 0
        val format = if (preset.isDirectPlay) {
            "raw"
        } else {
            val codec = preset.preferredCodec.substringBefore(",").trim()
            if (codec == "opus") "mp3" else codec
        }
        val token = config.subsonicTokenMd5 ?: config.accessToken
        val salt = config.subsonicSalt ?: "openplayer"
        val timeOffsetParam = if (startPositionMs > 0L && !preset.isDirectPlay) {
            "&timeOffset=${startPositionMs / 1000L}"
        } else {
            ""
        }
        return "$base?id=${track.id}&maxBitRate=$maxBitRate&format=$format$timeOffsetParam&u=${config.username}&t=$token&s=$salt&v=$SUBSONIC_API_VERSION&c=$CLIENT_NAME"
    }

    override fun buildFallbackTranscodeStreamUrl(
        config: ServerConnectionConfig,
        track: Track,
        bitrateKbps: Int,
        startPositionMs: Long
    ): String {
        val base = "${config.baseUrl.trimEnd('/')}/rest/stream.view"
        val token = config.subsonicTokenMd5 ?: config.accessToken
        val salt = config.subsonicSalt ?: "openplayer"
        val timeOffsetParam = if (startPositionMs > 0L) {
            "&timeOffset=${startPositionMs / 1000L}"
        } else {
            ""
        }
        return "$base?id=${track.id}&maxBitRate=$bitrateKbps&format=mp3$timeOffsetParam&u=${config.username}&t=$token&s=$salt&v=$SUBSONIC_API_VERSION&c=$CLIENT_NAME"
    }

    override fun buildArtworkUrl(
        config: ServerConnectionConfig,
        itemId: String,
        maxWidthPx: Int
    ): String {
        val token = config.subsonicTokenMd5 ?: config.accessToken
        val salt = config.subsonicSalt ?: "openplayer"
        return "${config.baseUrl.trimEnd('/')}/rest/getCoverArt.view?id=$itemId&size=$maxWidthPx&u=${config.username}&t=$token&s=$salt&v=$SUBSONIC_API_VERSION&c=$CLIENT_NAME"
    }

    override suspend fun reportPlaybackStarted(
        config: ServerConnectionConfig,
        trackId: String,
        positionMs: Long
    ): Result<Unit> = runCatching {
        httpClient.get("${config.baseUrl}/rest/scrobble.view") {
            applySubsonicAuth(config)
            parameter("id", trackId)
            parameter("submission", false)
        }
    }

    override suspend fun reportPlaybackProgress(
        config: ServerConnectionConfig,
        trackId: String,
        positionMs: Long,
        isPaused: Boolean
    ): Result<Unit> = Result.success(Unit)

    override suspend fun reportPlaybackStopped(
        config: ServerConnectionConfig,
        trackId: String,
        positionMs: Long
    ): Result<Unit> = runCatching {
        httpClient.get("${config.baseUrl}/rest/scrobble.view") {
            applySubsonicAuth(config)
            parameter("id", trackId)
            parameter("submission", true)
        }
    }

    override suspend fun createPartyJamSession(
        config: ServerConnectionConfig,
        permissions: JamPermissions
    ): Result<JamSessionState> = Result.failure(
        UnsupportedOperationException(
            "Party Jam hosting requires a Jellyfin server. Navidrome / Subsonic servers are not supported yet."
        )
    )

    override suspend fun joinPartyJamSession(
        config: ServerConnectionConfig,
        qrPayload: JamQrPayload
    ): Result<JamSessionState> = Result.failure(
        UnsupportedOperationException(
            "Party Jam requires a Jellyfin server. Navidrome / Subsonic sessions are not supported yet."
        )
    )

    override suspend fun sendJamCommand(
        config: ServerConnectionConfig,
        hostSessionId: String,
        command: JamRemoteCommand
    ): Result<Unit> = Result.failure(
        UnsupportedOperationException("Party Jam requires a Jellyfin server.")
    )

    override suspend fun broadcastHostJamState(
        config: ServerConnectionConfig,
        snapshot: PlaybackStateSnapshot
    ): Result<Unit> = Result.failure(
        UnsupportedOperationException("Party Jam requires a Jellyfin server.")
    )

    override fun observeJamEvents(config: ServerConnectionConfig): Flow<JamWireEvent> = emptyFlow()

    private fun SubsonicSongDto.toDomainTrack(serverId: String, nowMs: Long): Track {
        val rg = replayGain
        return Track(
            id = id,
            serverId = serverId,
            providerType = ServerType.NAVIDROME,
            title = title ?: "Unknown Track",
            albumId = albumId,
            albumTitle = album.orEmpty(),
            artistId = artistId,
            artistName = artist.orEmpty(),
            albumArtistName = artist.orEmpty(),
            trackNumber = track ?: 1,
            discNumber = discNumber ?: 1,
            durationMs = (duration ?: 0L) * 1000L,
            genres = listOfNotNull(genre?.takeIf { it.isNotBlank() }),
            releaseYear = year,
            container = suffix,
            bitrateKbps = bitRate,
            sizeBytes = size,
            isFavorite = !starred.isNullOrBlank(),
            userRating = userRating,
            playCount = playCount ?: 0,
            replayGain = ReplayGainInfo(
                trackGainDb = rg?.trackGain,
                albumGainDb = rg?.albumGain,
                trackPeak = rg?.trackPeak,
                albumPeak = rg?.albumPeak,
                fallbackNormalizationDb = rg?.fallbackGain
            ),
            artworkId = coverArt?.takeIf { it.isNotBlank() } ?: albumId?.takeIf { it.isNotBlank() } ?: id,
            updatedAtEpochMs = nowMs
        )
    }

    companion object {
        private const val SUBSONIC_API_VERSION = "1.16.1"
        private const val CLIENT_NAME = "OpenPlayer"

        fun createDefaultNavidromeHttpClient(): HttpClient = HttpClient {
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        isLenient = true
                        encodeDefaults = true
                    }
                )
            }
        }

        internal fun generateRandomSalt(length: Int = 8): String {
            val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
            return (1..length).map { chars[Random.nextInt(chars.length)] }.joinToString("")
        }

        /**
         * Pure-Kotlin RFC 1321 MD5 implementation for Subsonic token authentication (`md5(password + salt)`).
         */
        internal fun md5Hex(input: String): String {
            val bytes = input.encodeToByteArray()
            val s = intArrayOf(
                7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
                5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
                4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
                6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21
            )
            val k = IntArray(64) { i ->
                ((1L shl 32) * kotlin.math.abs(kotlin.math.sin((i + 1).toDouble()))).toLong().toInt()
            }

            var a0 = 0x67452301
            var b0 = 0xefcdab89.toInt()
            var c0 = 0x98badcfe.toInt()
            var d0 = 0x10325476

            val origLenBits = bytes.size.toLong() * 8L
            val padLen = ((56 - (bytes.size + 1) % 64) + 64) % 64
            val padded = ByteArray(bytes.size + 1 + padLen + 8)
            bytes.copyInto(padded, 0)
            padded[bytes.size] = 0x80.toByte()
            for (i in 0 until 8) {
                padded[padded.size - 8 + i] = ((origLenBits ushr (8 * i)) and 0xFFL).toByte()
            }

            val m = IntArray(16)
            for (offset in padded.indices step 64) {
                for (i in 0 until 16) {
                    val idx = offset + i * 4
                    m[i] = (padded[idx].toInt() and 0xFF) or
                        ((padded[idx + 1].toInt() and 0xFF) shl 8) or
                        ((padded[idx + 2].toInt() and 0xFF) shl 16) or
                        ((padded[idx + 3].toInt() and 0xFF) shl 24)
                }

                var a = a0
                var b = b0
                var c = c0
                var d = d0

                for (i in 0 until 64) {
                    val f: Int
                    val g: Int
                    when (i) {
                        in 0..15 -> {
                            f = (b and c) or (b.inv() and d)
                            g = i
                        }
                        in 16..31 -> {
                            f = (d and b) or (d.inv() and c)
                            g = (5 * i + 1) % 16
                        }
                        in 32..47 -> {
                            f = b xor c xor d
                            g = (3 * i + 5) % 16
                        }
                        else -> {
                            f = c xor (b or d.inv())
                            g = (7 * i) % 16
                        }
                    }
                    val temp = d
                    d = c
                    c = b
                    val sum = a + f + k[i] + m[g]
                    b += sum.rotateLeft(s[i])
                    a = temp
                }

                a0 += a
                b0 += b
                c0 += c
                d0 += d
            }

            val out = ByteArray(16)
            intArrayOf(a0, b0, c0, d0).forEachIndexed { idx, value ->
                out[idx * 4] = (value and 0xFF).toByte()
                out[idx * 4 + 1] = ((value ushr 8) and 0xFF).toByte()
                out[idx * 4 + 2] = ((value ushr 16) and 0xFF).toByte()
                out[idx * 4 + 3] = ((value ushr 24) and 0xFF).toByte()
            }
            val hexChars = "0123456789abcdef"
            return buildString(32) {
                for (b in out) {
                    val v = b.toInt() and 0xFF
                    append(hexChars[v ushr 4])
                    append(hexChars[v and 0x0F])
                }
            }
        }
    }
}

@Serializable
internal data class SubsonicEnvelope(
    @SerialName("subsonic-response")
    val subsonicResponse: SubsonicResponseDto = SubsonicResponseDto()
)

@Serializable
internal data class SubsonicResponseDto(
    val status: String = "ok",
    val version: String? = null,
    val error: SubsonicErrorDto? = null,
    val artists: SubsonicArtistsContainerDto? = null,
    val albumList2: SubsonicAlbumList2Dto? = null,
    val searchResult3: SubsonicSearchResult3Dto? = null,
    val topSongs: SubsonicTopSongsDto? = null,
    val playlists: SubsonicPlaylistsDto? = null,
    val playlist: SubsonicPlaylistDetailDto? = null,
    val scanStatus: SubsonicScanStatusDto? = null
)

@Serializable
internal data class SubsonicScanStatusDto(
    val scanning: Boolean? = null,
    val count: Int? = null,
    val folderCount: Int? = null,
    val lastScan: String? = null
)

@Serializable
internal data class SubsonicErrorDto(
    val code: Int = 0,
    val message: String = ""
)

@Serializable
internal data class SubsonicArtistsContainerDto(
    val index: List<SubsonicArtistIndexDto> = emptyList()
)

@Serializable
internal data class SubsonicArtistIndexDto(
    val name: String = "",
    val artist: List<SubsonicArtistDto> = emptyList()
)

@Serializable
internal data class SubsonicArtistDto(
    val id: String,
    val name: String,
    val albumCount: Int? = null,
    val coverArt: String? = null,
    val starred: String? = null
)

@Serializable
internal data class SubsonicAlbumList2Dto(
    val album: List<SubsonicAlbumDto> = emptyList()
)

@Serializable
internal data class SubsonicAlbumDto(
    val id: String,
    val name: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val artistId: String? = null,
    val coverArt: String? = null,
    val songCount: Int? = null,
    val duration: Long? = null,
    val year: Int? = null,
    val genre: String? = null,
    val starred: String? = null
)

@Serializable
internal data class SubsonicSearchResult3Dto(
    val song: List<SubsonicSongDto> = emptyList()
)

@Serializable
internal data class SubsonicTopSongsDto(
    val song: List<SubsonicSongDto> = emptyList()
)

@Serializable
internal data class SubsonicPlaylistsDto(
    val playlist: List<SubsonicPlaylistDto> = emptyList()
)

@Serializable
internal data class SubsonicPlaylistDto(
    val id: String,
    val name: String,
    val comment: String? = null,
    val owner: String? = null,
    val public: Boolean? = null,
    val songCount: Int? = null,
    val duration: Long? = null,
    val coverArt: String? = null
)

@Serializable
internal data class SubsonicPlaylistDetailDto(
    val id: String? = null,
    val name: String? = null,
    val entry: List<SubsonicSongDto> = emptyList()
)

@Serializable
internal data class SubsonicSongDto(
    val id: String,
    val title: String? = null,
    val album: String? = null,
    val albumId: String? = null,
    val artist: String? = null,
    val artistId: String? = null,
    val track: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val genre: String? = null,
    val coverArt: String? = null,
    val size: Long? = null,
    val suffix: String? = null,
    val duration: Long? = null,
    val bitRate: Int? = null,
    val playCount: Int? = null,
    val userRating: Int? = null,
    val starred: String? = null,
    val replayGain: SubsonicReplayGainDto? = null
)

@Serializable
internal data class SubsonicReplayGainDto(
    val trackGain: Float? = null,
    val albumGain: Float? = null,
    val trackPeak: Float? = null,
    val albumPeak: Float? = null,
    val fallbackGain: Float? = null
)
