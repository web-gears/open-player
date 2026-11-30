package org.openplayer.core.model

import kotlinx.serialization.Serializable

/**
 * Identifies the backend music server family.
 * Designed around Jellyfin first and Navidrome (Subsonic + Native API) second.
 */
@Serializable
enum class ServerType(val displayName: String) {
    JELLYFIN("Jellyfin"),
    NAVIDROME("Navidrome")
}

/**
 * Composite identifier that scopes any entity to its server instance so a user
 * can switch between or combine Jellyfin and Navidrome servers cleanly.
 */
@Serializable
data class ServerScopedId(
    val serverId: String,
    val remoteId: String,
    val providerType: ServerType = ServerType.JELLYFIN
) {
    val compositeKey: String get() = "$serverId:${providerType.name}:$remoteId"
}

/**
 * ReplayGain / Loudness metadata supported by both Jellyfin (`NormalizationGain` LUFS)
 * and Navidrome/OpenSubsonic (`replayGain` trackGain, albumGain, trackPeak, albumPeak).
 */
@Serializable
data class ReplayGainInfo(
    val trackGainDb: Float? = null,
    val albumGainDb: Float? = null,
    val trackPeak: Float? = null,
    val albumPeak: Float? = null,
    val fallbackNormalizationDb: Float? = null
) {
    fun resolveGainDb(mode: ReplayGainMode, preAmpDb: Float = 0f): Float {
        val base = when (mode) {
            ReplayGainMode.OFF -> return 0f
            ReplayGainMode.TRACK -> trackGainDb ?: albumGainDb ?: fallbackNormalizationDb ?: 0f
            ReplayGainMode.ALBUM -> albumGainDb ?: trackGainDb ?: fallbackNormalizationDb ?: 0f
        }
        return (base + preAmpDb).coerceIn(-18f, 12f)
    }
}

@Serializable
enum class ReplayGainMode {
    OFF,
    TRACK,
    ALBUM
}

@Serializable
data class Track(
    val id: String,
    val serverId: String,
    val providerType: ServerType = ServerType.JELLYFIN,
    val title: String,
    val albumId: String? = null,
    val albumTitle: String = "",
    val artistId: String? = null,
    val artistName: String = "",
    val albumArtistName: String = artistName,
    val featuredArtists: List<String> = emptyList(),
    val trackNumber: Int = 1,
    val discNumber: Int = 1,
    val durationMs: Long = 0L,
    val genres: List<String> = emptyList(),
    val releaseYear: Int? = null,
    val container: String? = null,
    val audioCodec: String? = null,
    val bitrateKbps: Int? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val sizeBytes: Long? = null,
    val isFavorite: Boolean = false,
    val userRating: Int? = null, // 1..5 stars (Navidrome/Subsonic)
    val communityRating: Float? = null, // 0..10 scale (Jellyfin)
    val playCount: Int = 0,
    val replayGain: ReplayGainInfo = ReplayGainInfo(),
    val artworkId: String? = null,
    val artworkBlurHash: String? = null,
    val updatedAtEpochMs: Long = 0L
) {
    /**
     * Computed decade (e.g. 1970, 1980, 1990, 2000, 2010, 2020) for Decade Shuffle.
     */
    val decade: Int?
        get() = releaseYear?.takeIf { it in 1900..2100 }?.let { (it / 10) * 10 }

    val decadeLabel: String?
        get() = decade?.let { "${it}s" }

    /**
     * Identifies whether this track is an audiobook based on genre tags or .m4b container.
     */
    val isAudiobook: Boolean
        get() = container?.lowercase()?.trim() == "m4b" || genres.any { g ->
            val clean = g.trim().lowercase().replace("-", "").replace(" ", "")
            clean.contains("audiobook")
        }

    /**
     * Identifies whether this track is a spoken-word entity (podcast or audiobook) based on genre tags or container.
     */
    val isPodcast: Boolean
        get() = isAudiobook || genres.any { g ->
            val clean = g.trim().lowercase().replace("-", "").replace(" ", "")
            clean.contains("podcast")
        }

    /**
     * Composite score used for Artist "Best Of" ranking across both Jellyfin and Navidrome.
     */
    val bestOfScore: Double
        get() {
            val favBoost = if (isFavorite) 40.0 else 0.0
            val starBoost = (userRating ?: 0) * 8.0
            val communityBoost = (communityRating ?: 0f) * 4.0
            val playBoost = kotlin.math.ln((playCount + 1).toDouble()) * 15.0
            return favBoost + starBoost + communityBoost + playBoost
        }
}

@Serializable
data class Album(
    val id: String,
    val serverId: String,
    val providerType: ServerType = ServerType.JELLYFIN,
    val title: String,
    val artistId: String? = null,
    val artistName: String = "",
    val releaseYear: Int? = null,
    val genres: List<String> = emptyList(),
    val trackCount: Int = 0,
    val durationMs: Long = 0L,
    val isFavorite: Boolean = false,
    val artworkId: String? = null,
    val updatedAtEpochMs: Long = 0L
) {
    val decade: Int?
        get() = releaseYear?.takeIf { it in 1900..2100 }?.let { (it / 10) * 10 }
}

@Serializable
data class Artist(
    val id: String,
    val serverId: String,
    val providerType: ServerType = ServerType.JELLYFIN,
    val name: String,
    val genres: List<String> = emptyList(),
    val albumCount: Int = 0,
    val trackCount: Int = 0,
    val isFavorite: Boolean = false,
    val biography: String? = null,
    val artworkId: String? = null
)

@Serializable
data class Playlist(
    val id: String,
    val serverId: String,
    val providerType: ServerType = ServerType.JELLYFIN,
    val name: String,
    val description: String? = null,
    val ownerName: String? = null,
    val isPublic: Boolean = false,
    val trackCount: Int = 0,
    val durationMs: Long = 0L,
    val isPinnedOffline: Boolean = false,
    val artworkId: String? = null,
    val updatedAtEpochMs: Long = 0L
)

@Serializable
data class GenreSummary(
    val name: String,
    val trackCount: Int,
    val albumCount: Int
)

@Serializable
data class DecadeSummary(
    val decade: Int, // e.g., 1980
    val label: String, // e.g., "1980s"
    val trackCount: Int,
    val albumCount: Int
)

@Serializable
data class RecentlyPlayedItem(
    val id: String,
    val type: String, // "ALBUM" or "PLAYLIST"
    val title: String,
    val subtitle: String = "",
    val artworkId: String? = null,
    val lastPlayedEpochMs: Long = 0L
)
