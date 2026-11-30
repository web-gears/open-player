package org.openplayer.core.provider

import org.openplayer.core.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
data class ServerConnectionConfig(
    val serverId: String,
    val serverName: String,
    val baseUrl: String,
    val providerType: ServerType,
    val userId: String,
    val username: String,
    val accessToken: String,
    val subsonicSalt: String? = null,
    val subsonicTokenMd5: String? = null,
    val deviceId: String = "openplayer-default-device",
    val deviceName: String = "OpenPlayer",
    val preferCustomUi: Boolean = false
)

/**
 * Returns true if this configuration points to the offline local demo library.
 */
val ServerConnectionConfig.isDemo: Boolean
    get() = serverId == "openplayer-demo" || baseUrl.startsWith("demo://")

/**
 * Returns true when this server configuration supports multi-device Party Jam sessions.
 * Currently supported on Jellyfin servers only.
 */
val ServerConnectionConfig.supportsPartyJam: Boolean
    get() = providerType == ServerType.JELLYFIN

/**
 * Returns true when [other] targets a different server or user account than this configuration.
 * Token refreshes for the same server and user return false.
 */
fun ServerConnectionConfig.isDifferentServerFrom(other: ServerConnectionConfig?): Boolean {
    if (other == null) return true
    return serverId != other.serverId ||
        !baseUrl.trim().trimEnd('/').equals(other.baseUrl.trim().trimEnd('/'), ignoreCase = true) ||
        userId != other.userId
}

/**
 * Resolves the appropriate [MusicServerProvider] for this server configuration:
 * - [DemoMusicProvider] for offline demo mode
 * - [navidromeProvider] for Navidrome/Subsonic servers
 * - [jellyfinProvider] for Jellyfin servers
 */
fun ServerConnectionConfig.resolveProvider(
    jellyfinProvider: MusicServerProvider,
    navidromeProvider: MusicServerProvider,
    demoProvider: MusicServerProvider = DemoMusicProvider
): MusicServerProvider {
    return when {
        isDemo -> demoProvider
        providerType == ServerType.NAVIDROME -> navidromeProvider
        else -> jellyfinProvider
    }
}

/**
 * Normalizes a server URL entered by a user:
 * - Trims whitespace and trailing slashes.
 * - If no protocol (http:// or https://) is specified, defaults to https://.
 * - If pointing to demo.jellyfin.org without /stable, appends /stable.
 */
fun normalizeServerUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim().trimEnd('/')
    if (trimmed.isEmpty() ||
        trimmed.equals("http:", ignoreCase = true) ||
        trimmed.equals("https:", ignoreCase = true)
    ) {
        return ""
    }
    if (trimmed.startsWith("http://", ignoreCase = true) && trimmed.substring(7).trim().isEmpty()) {
        return ""
    }
    if (trimmed.startsWith("https://", ignoreCase = true) && trimmed.substring(8).trim().isEmpty()) {
        return ""
    }
    val withScheme = if (!trimmed.startsWith("http://", ignoreCase = true) &&
        !trimmed.startsWith("https://", ignoreCase = true)
    ) {
        "https://$trimmed"
    } else {
        trimmed
    }
    return if (withScheme.equals("https://demo.jellyfin.org", ignoreCase = true) ||
        withScheme.equals("http://demo.jellyfin.org", ignoreCase = true)
    ) {
        "https://demo.jellyfin.org/stable"
    } else {
        withScheme
    }
}

/**
 * Returns true if [rawUrl] uses HTTPS, demo://, or targets a private/LAN/Tailscale/loopback host.
 */
fun isPrivateOrLocalServerUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return true
    if (trimmed.startsWith("https://", ignoreCase = true) || trimmed.startsWith("demo://", ignoreCase = true)) {
        return true
    }
    if (!trimmed.startsWith("http://", ignoreCase = true)) {
        // normalizeServerUrl defaults bare hosts to https://
        return true
    }
    val authority = trimmed.substring(7).substringBefore("/").substringBefore("?").substringBefore("#").trim()
    if (authority.isEmpty()) return true
    val host = if (authority.startsWith("[")) {
        authority.substringAfter("[").substringBefore("]").lowercase()
    } else {
        authority.substringBefore(":").lowercase()
    }
    if (host.isEmpty()) return true
    if (host == "localhost" || host == "::1" || host.startsWith("fe80:") ||
        host.startsWith("fc") || host.startsWith("fd")
    ) {
        return true
    }
    if (host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home") ||
        host.endsWith(".home.arpa") || host.endsWith(".internal") || !host.contains(".")
    ) {
        return true
    }
    val octets = host.split(".")
    if (octets.size == 4) {
        val nums = octets.map { it.toIntOrNull() }
        if (nums.all { it != null && it in 0..255 }) {
            val a = nums[0]!!
            val b = nums[1]!!
            if (a == 127 || a == 10) return true
            if (a == 172 && b in 16..31) return true
            if (a == 192 && b == 168) return true
            if (a == 169 && b == 254) return true
            if (a == 100 && b in 64..127) return true // Tailscale / CGNAT
        }
    }
    return false
}

/**
 * Returns true if [rawUrl] explicitly uses unencrypted `http://` against a non-local public hostname or IP.
 */
fun isInsecurePublicHttpUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    return trimmed.startsWith("http://", ignoreCase = true) &&
        trimmed.substring(7).trim().isNotEmpty() &&
        !isPrivateOrLocalServerUrl(trimmed)
}

@Serializable
data class QuickConnectChallenge(
    val secret: String,
    val code: String,
    val expiresInSeconds: Int = 300
)

@Serializable
data class PaginatedResult<T>(
    val items: List<T>,
    val totalCount: Int,
    val startIndex: Int,
    val hasMore: Boolean
)

@Serializable
data class CatalogDeltaBatch(
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    val tracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val deletedItemIds: List<String> = emptyList(),
    val serverTimestampEpochMs: Long
)

@Serializable
sealed class JamWireEvent {
    @Serializable
    data class StateUpdated(val snapshot: PlaybackStateSnapshot, val hostSessionId: String) : JamWireEvent()

    @Serializable
    data class CommandReceived(val command: JamRemoteCommand) : JamWireEvent()

    @Serializable
    data class ParticipantsChanged(val participants: List<JamParticipant>) : JamWireEvent()
}

@Serializable
sealed class JamRemoteCommand {
    @Serializable
    data class AddTracks(
        val trackIds: List<String>,
        val playNext: Boolean,
        val requestedByUserId: String,
        val requestedByUserName: String
    ) : JamRemoteCommand()

    @Serializable
    data class PlayTrackList(
        val trackIds: List<String>,
        val startIndex: Int = 0,
        val shuffled: Boolean = false,
        val sourceTitle: String = "Jam Queue",
        val requestedByUserId: String = "",
        val requestedByUserName: String = "",
        val tracks: List<Track> = emptyList(),
        val isSingleTrackTap: Boolean = false
    ) : JamRemoteCommand()

    @Serializable
    data class ReorderQueue(val fromIndex: Int, val toIndex: Int) : JamRemoteCommand()

    @Serializable
    data class PlayTrackAt(val queueIndex: Int) : JamRemoteCommand()

    @Serializable
    data object TogglePlayPause : JamRemoteCommand()

    @Serializable
    data object SkipNext : JamRemoteCommand()

    @Serializable
    data object SkipPrevious : JamRemoteCommand()

    @Serializable
    data class SeekTo(val positionMs: Long) : JamRemoteCommand()
}

/**
 * Unified Music Server Provider SPI.
 * Implemented by `JellyfinMusicProvider` (primary) and `NavidromeMusicProvider` (future/second).
 */
interface MusicServerProvider {
    val providerType: ServerType
    val supportsPartyJam: Boolean
        get() = providerType == ServerType.JELLYFIN

    // --- Authentication & QuickConnect ---
    suspend fun authenticateByName(
        baseUrl: String,
        username: String,
        password: String,
        deviceId: String,
        deviceName: String
    ): Result<ServerConnectionConfig>

    /**
     * Initiates passwordless QuickConnect (supported natively by Jellyfin `/QuickConnect/Initiate`
     * for effortless Android Automotive car head-unit login).
     */
    suspend fun initiateQuickConnect(baseUrl: String, deviceId: String, deviceName: String): Result<QuickConnectChallenge>

    suspend fun pollQuickConnect(
        baseUrl: String,
        secret: String,
        deviceId: String,
        deviceName: String
    ): Result<ServerConnectionConfig?>

    /**
     * Validates whether the saved authentication token/session is still accepted by the server.
     * Returns true if valid, false if expired (HTTP 401/403) or rejected.
     */
    suspend fun validateSession(config: ServerConnectionConfig): Result<Boolean> = Result.success(true)

    /**
     * Lightweight server probe returning an opaque change fingerprint (e.g., scan timestamp + item count)
     * when supported by the server, or null if unknown / scan in progress.
     */
    suspend fun fetchLibraryFingerprint(config: ServerConnectionConfig): Result<String?> = Result.success(null)

    // --- Library & Delta Sync ---
    suspend fun fetchArtistsPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int
    ): Result<PaginatedResult<Artist>>

    suspend fun fetchAlbumsPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int,
        minDateLastSavedEpochMs: Long? = null
    ): Result<PaginatedResult<Album>>

    suspend fun fetchTracksPage(
        config: ServerConnectionConfig,
        startIndex: Int,
        limit: Int,
        minDateLastSavedEpochMs: Long? = null
    ): Result<PaginatedResult<Track>>

    suspend fun fetchArtistTopTracks(
        config: ServerConnectionConfig,
        artistId: String,
        limit: Int = 50
    ): Result<List<Track>>

    // --- Playlists & Favorites ---
    suspend fun fetchPlaylists(config: ServerConnectionConfig): Result<List<Playlist>>

    suspend fun fetchPlaylistTracks(config: ServerConnectionConfig, playlistId: String): Result<List<Track>>

    suspend fun createPlaylist(config: ServerConnectionConfig, name: String, trackIds: List<String>): Result<Playlist>

    suspend fun addTracksToPlaylist(config: ServerConnectionConfig, playlistId: String, trackIds: List<String>): Result<Unit>

    suspend fun setFavorite(config: ServerConnectionConfig, itemId: String, isFavorite: Boolean): Result<Unit>

    // --- Streaming & Artwork URLs ---
    fun buildAudioStreamUrl(
        config: ServerConnectionConfig,
        track: Track,
        preset: AudioStreamPreset,
        startPositionMs: Long = 0L
    ): String

    fun buildFallbackTranscodeStreamUrl(
        config: ServerConnectionConfig,
        track: Track,
        bitrateKbps: Int = 192,
        startPositionMs: Long = 0L
    ): String = buildAudioStreamUrl(config, track, AudioStreamPreset.BALANCED_192, startPositionMs)

    fun buildDirectStaticStreamUrl(
        config: ServerConnectionConfig,
        track: Track
    ): String = buildAudioStreamUrl(config, track, AudioStreamPreset.ORIGINAL_DIRECT)

    fun buildArtworkUrl(
        config: ServerConnectionConfig,
        itemId: String,
        maxWidthPx: Int = 600
    ): String

    // --- Playback Reporting / Scrobbling ---
    suspend fun reportPlaybackStarted(config: ServerConnectionConfig, trackId: String, positionMs: Long): Result<Unit>
    suspend fun reportPlaybackProgress(config: ServerConnectionConfig, trackId: String, positionMs: Long, isPaused: Boolean): Result<Unit>
    suspend fun reportPlaybackStopped(config: ServerConnectionConfig, trackId: String, positionMs: Long): Result<Unit>

    // --- Group Jams (SyncPlay / Remote Session Control) ---
    suspend fun createPartyJamSession(config: ServerConnectionConfig, permissions: JamPermissions): Result<JamSessionState>
    suspend fun joinPartyJamSession(config: ServerConnectionConfig, qrPayload: JamQrPayload): Result<JamSessionState>
    suspend fun leavePartyJamSession(config: ServerConnectionConfig): Result<Unit> = Result.success(Unit)
    suspend fun sendJamCommand(config: ServerConnectionConfig, hostSessionId: String, command: JamRemoteCommand): Result<Unit>
    suspend fun broadcastHostJamState(config: ServerConnectionConfig, snapshot: PlaybackStateSnapshot): Result<Unit>
    fun observeJamEvents(config: ServerConnectionConfig): Flow<JamWireEvent>
}
