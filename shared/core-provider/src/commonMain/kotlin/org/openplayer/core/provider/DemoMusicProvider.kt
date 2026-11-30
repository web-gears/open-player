package org.openplayer.core.provider

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.openplayer.core.model.*

/**
 * 100% Offline royalty-free demo provider for OpenPlayer.
 *
 * Provides a self-contained static catalog of fictional artists, albums, tracks,
 * and playlists with bundled asset audio and artwork. Requires zero network access,
 * enabling immediate review and testing in offline car head-units and emulator environments.
 */
object DemoMusicProvider : MusicServerProvider {

    override val providerType: ServerType = ServerType.JELLYFIN

    val demoServerConfig = ServerConnectionConfig(
        serverId = "openplayer-demo",
        serverName = "Demo Library",
        baseUrl = "demo://local",
        providerType = ServerType.JELLYFIN,
        userId = "demo-user",
        username = "Demo Driver",
        accessToken = "demo-token",
        preferCustomUi = false
    )

    val artists: List<Artist> = listOf(
        Artist(
            id = "demo-art-1",
            serverId = "openplayer-demo",
            name = "Aura Drift",
            genres = listOf("Ambient", "Chillout"),
            albumCount = 1
        ),
        Artist(
            id = "demo-art-2",
            serverId = "openplayer-demo",
            name = "Solaris Wave",
            genres = listOf("Synthwave", "Electronic"),
            albumCount = 2
        ),
        Artist(
            id = "demo-art-3",
            serverId = "openplayer-demo",
            name = "Echo Pulse",
            genres = listOf("Deep House", "Lo-Fi"),
            albumCount = 1
        )
    )

    val albums: List<Album> = listOf(
        Album(
            id = "demo-alb-1",
            serverId = "openplayer-demo",
            title = "Neon Horizon",
            artistId = "demo-art-2",
            artistName = "Solaris Wave",
            releaseYear = 2024,
            genres = listOf("Synthwave")
        ),
        Album(
            id = "demo-alb-2",
            serverId = "openplayer-demo",
            title = "Velvet Midnight",
            artistId = "demo-art-1",
            artistName = "Aura Drift",
            releaseYear = 2023,
            genres = listOf("Ambient")
        ),
        Album(
            id = "demo-alb-3",
            serverId = "openplayer-demo",
            title = "Urban Drift",
            artistId = "demo-art-3",
            artistName = "Echo Pulse",
            releaseYear = 2022,
            genres = listOf("Deep House")
        ),
        Album(
            id = "demo-alb-4",
            serverId = "openplayer-demo",
            title = "Starlight Journey",
            artistId = "demo-art-2",
            artistName = "Solaris Wave",
            releaseYear = 2021,
            genres = listOf("Electronic")
        )
    )

    val tracks: List<Track> = listOf(
        Track(
            id = "demo-tr-1",
            serverId = "openplayer-demo",
            title = "Neon Horizon",
            albumId = "demo-alb-1",
            albumTitle = "Neon Horizon",
            artistId = "demo-art-2",
            artistName = "Solaris Wave",
            trackNumber = 1,
            releaseYear = 2024,
            genres = listOf("Synthwave"),
            durationMs = 32_000L,
            isFavorite = true,
            playCount = 42,
            communityRating = 9.5f,
            container = "ogg",
            replayGain = ReplayGainInfo(trackGainDb = -5.0f, albumGainDb = -5.0f)
        ),
        Track(
            id = "demo-tr-2",
            serverId = "openplayer-demo",
            title = "Cyber Sunset",
            albumId = "demo-alb-1",
            albumTitle = "Neon Horizon",
            artistId = "demo-art-2",
            artistName = "Solaris Wave",
            trackNumber = 2,
            releaseYear = 2024,
            genres = listOf("Synthwave"),
            durationMs = 30_000L,
            isFavorite = false,
            playCount = 28,
            communityRating = 9.1f,
            container = "ogg",
            replayGain = ReplayGainInfo(trackGainDb = -5.0f, albumGainDb = -5.0f)
        ),
        Track(
            id = "demo-tr-3",
            serverId = "openplayer-demo",
            title = "Velvet Midnight",
            albumId = "demo-alb-2",
            albumTitle = "Velvet Midnight",
            artistId = "demo-art-1",
            artistName = "Aura Drift",
            trackNumber = 1,
            releaseYear = 2023,
            genres = listOf("Ambient"),
            durationMs = 35_000L,
            isFavorite = true,
            playCount = 64,
            communityRating = 9.7f,
            container = "ogg",
            replayGain = ReplayGainInfo(trackGainDb = -5.0f, albumGainDb = -5.0f)
        ),
        Track(
            id = "demo-tr-4",
            serverId = "openplayer-demo",
            title = "Silent Cascade",
            albumId = "demo-alb-2",
            albumTitle = "Velvet Midnight",
            artistId = "demo-art-1",
            artistName = "Aura Drift",
            trackNumber = 2,
            releaseYear = 2023,
            genres = listOf("Ambient"),
            durationMs = 31_000L,
            isFavorite = false,
            playCount = 19,
            communityRating = 8.8f,
            container = "ogg",
            replayGain = ReplayGainInfo(trackGainDb = -5.0f, albumGainDb = -5.0f)
        ),
        Track(
            id = "demo-tr-5",
            serverId = "openplayer-demo",
            title = "Midnight Pulse",
            albumId = "demo-alb-3",
            albumTitle = "Urban Drift",
            artistId = "demo-art-3",
            artistName = "Echo Pulse",
            trackNumber = 1,
            releaseYear = 2022,
            genres = listOf("Deep House"),
            durationMs = 28_000L,
            isFavorite = true,
            playCount = 53,
            communityRating = 9.4f,
            container = "ogg",
            replayGain = ReplayGainInfo(trackGainDb = -5.0f, albumGainDb = -5.0f)
        ),
        Track(
            id = "demo-tr-6",
            serverId = "openplayer-demo",
            title = "Subway Lights",
            albumId = "demo-alb-3",
            albumTitle = "Urban Drift",
            artistId = "demo-art-3",
            artistName = "Echo Pulse",
            trackNumber = 2,
            releaseYear = 2022,
            genres = listOf("Deep House"),
            durationMs = 33_000L,
            isFavorite = false,
            playCount = 37,
            communityRating = 9.0f,
            container = "ogg",
            replayGain = ReplayGainInfo(trackGainDb = -5.0f, albumGainDb = -5.0f)
        ),
        Track(
            id = "demo-tr-7",
            serverId = "openplayer-demo",
            title = "Starlight Velocity",
            albumId = "demo-alb-4",
            albumTitle = "Starlight Journey",
            artistId = "demo-art-2",
            artistName = "Solaris Wave",
            trackNumber = 1,
            releaseYear = 2021,
            genres = listOf("Electronic"),
            durationMs = 29_000L,
            isFavorite = false,
            playCount = 31,
            communityRating = 9.2f,
            container = "ogg",
            replayGain = ReplayGainInfo(trackGainDb = -5.0f, albumGainDb = -5.0f)
        ),
        Track(
            id = "demo-tr-8",
            serverId = "openplayer-demo",
            title = "Cosmic Mirage",
            albumId = "demo-alb-4",
            albumTitle = "Starlight Journey",
            artistId = "demo-art-2",
            artistName = "Solaris Wave",
            trackNumber = 2,
            releaseYear = 2021,
            genres = listOf("Electronic"),
            durationMs = 34_000L,
            isFavorite = true,
            playCount = 45,
            communityRating = 9.6f,
            container = "ogg",
            replayGain = ReplayGainInfo(trackGainDb = -5.0f, albumGainDb = -5.0f)
        )
    )

    val playlists: List<Playlist> = listOf(
        Playlist(
            id = "demo-pl-1",
            serverId = "openplayer-demo",
            name = "Night Drive Mix",
            trackCount = 4
        ),
        Playlist(
            id = "demo-pl-2",
            serverId = "openplayer-demo",
            name = "Cockpit Chillout",
            trackCount = 4
        )
    )

    private val playlistTracksMap = mapOf(
        "demo-pl-1" to listOf(tracks[0], tracks[2], tracks[4], tracks[6]),
        "demo-pl-2" to listOf(tracks[1], tracks[3], tracks[5], tracks[7])
    )

    override suspend fun authenticateByName(
        baseUrl: String,
        username: String,
        password: String,
        deviceId: String,
        deviceName: String
    ): Result<ServerConnectionConfig> = Result.success(demoServerConfig)

    override suspend fun initiateQuickConnect(
        baseUrl: String,
        deviceId: String,
        deviceName: String
    ): Result<QuickConnectChallenge> = Result.success(
        QuickConnectChallenge(secret = "demo-secret", code = "123456", expiresInSeconds = 300)
    )

    override suspend fun pollQuickConnect(
        baseUrl: String,
        secret: String,
        deviceId: String,
        deviceName: String
    ): Result<ServerConnectionConfig?> = Result.success(demoServerConfig)

    override suspend fun validateSession(config: ServerConnectionConfig): Result<Boolean> = Result.success(true)

    override suspend fun fetchArtistsPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int
    ): Result<PaginatedResult<Artist>> {
        val page = artists.drop(startIndex).take(limit)
        return Result.success(
            PaginatedResult(
                items = page,
                totalCount = artists.size,
                startIndex = startIndex,
                hasMore = startIndex + page.size < artists.size
            )
        )
    }

    override suspend fun fetchAlbumsPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int,
        minDateLastSavedEpochMs: Long?
    ): Result<PaginatedResult<Album>> {
        val page = albums.drop(startIndex).take(limit)
        return Result.success(
            PaginatedResult(
                items = page,
                totalCount = albums.size,
                startIndex = startIndex,
                hasMore = startIndex + page.size < albums.size
            )
        )
    }

    override suspend fun fetchTracksPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int,
        minDateLastSavedEpochMs: Long?
    ): Result<PaginatedResult<Track>> {
        val page = tracks.drop(startIndex).take(limit)
        return Result.success(
            PaginatedResult(
                items = page,
                totalCount = tracks.size,
                startIndex = startIndex,
                hasMore = startIndex + page.size < tracks.size
            )
        )
    }

    override suspend fun fetchArtistTopTracks(
        config: ServerConnectionConfig,
        artistId: String,
        limit: Int
    ): Result<List<Track>> {
        val top = tracks.filter { it.artistId == artistId }.take(limit)
        return Result.success(top)
    }

    override suspend fun fetchPlaylists(config: ServerConnectionConfig): Result<List<Playlist>> {
        return Result.success(playlists)
    }

    override suspend fun fetchPlaylistTracks(
        config: ServerConnectionConfig,
        playlistId: String
    ): Result<List<Track>> {
        return Result.success(playlistTracksMap[playlistId] ?: emptyList())
    }

    override suspend fun createPlaylist(
        config: ServerConnectionConfig,
        name: String,
        trackIds: List<String>
    ): Result<Playlist> = Result.success(
        Playlist(
            id = "demo-pl-custom",
            serverId = "openplayer-demo",
            name = name,
            trackCount = trackIds.size
        )
    )

    override suspend fun addTracksToPlaylist(
        config: ServerConnectionConfig,
        playlistId: String,
        trackIds: List<String>
    ): Result<Unit> = Result.success(Unit)

    override suspend fun setFavorite(
        config: ServerConnectionConfig,
        itemId: String,
        isFavorite: Boolean
    ): Result<Unit> = Result.success(Unit)

    override fun buildAudioStreamUrl(
        config: ServerConnectionConfig,
        track: Track,
        preset: AudioStreamPreset,
        startPositionMs: Long
    ): String = "asset:///demo/${track.id}.ogg"

    override fun buildArtworkUrl(
        config: ServerConnectionConfig,
        itemId: String,
        maxWidthPx: Int
    ): String {
        val targetId = when (itemId) {
            "demo-tr-1", "demo-tr-2" -> "demo-alb-1"
            "demo-tr-3", "demo-tr-4" -> "demo-alb-2"
            "demo-tr-5", "demo-tr-6" -> "demo-alb-3"
            "demo-tr-7", "demo-tr-8" -> "demo-alb-4"
            else -> itemId
        }
        return "asset:///demo/art_$targetId.png"
    }

    override suspend fun reportPlaybackStarted(
        config: ServerConnectionConfig,
        trackId: String,
        positionMs: Long
    ): Result<Unit> = Result.success(Unit)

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
    ): Result<Unit> = Result.success(Unit)

    override suspend fun createPartyJamSession(
        config: ServerConnectionConfig,
        permissions: JamPermissions
    ): Result<JamSessionState> = Result.success(
        JamSessionState(
            isActive = true,
            role = JamRole.HOST_SPEAKER,
            jamGroupId = "demo-jam",
            hostSessionId = "demo-host-session",
            hostDisplayName = "OpenPlayer Demo Host",
            serverType = ServerType.JELLYFIN,
            permissions = permissions
        )
    )

    override suspend fun joinPartyJamSession(
        config: ServerConnectionConfig,
        qrPayload: JamQrPayload
    ): Result<JamSessionState> = Result.success(
        JamSessionState(
            isActive = true,
            role = JamRole.GUEST_CONTROLLER,
            jamGroupId = qrPayload.jamGroupId,
            hostSessionId = qrPayload.hostSessionId,
            hostDisplayName = qrPayload.hostUserName,
            serverType = ServerType.JELLYFIN
        )
    )

    override suspend fun leavePartyJamSession(config: ServerConnectionConfig): Result<Unit> = Result.success(Unit)

    override suspend fun sendJamCommand(
        config: ServerConnectionConfig,
        hostSessionId: String,
        command: JamRemoteCommand
    ): Result<Unit> = Result.success(Unit)

    override suspend fun broadcastHostJamState(
        config: ServerConnectionConfig,
        snapshot: PlaybackStateSnapshot
    ): Result<Unit> = Result.success(Unit)

    override fun observeJamEvents(config: ServerConnectionConfig): Flow<JamWireEvent> = emptyFlow()
}
