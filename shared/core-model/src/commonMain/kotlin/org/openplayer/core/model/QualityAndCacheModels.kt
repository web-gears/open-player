package org.openplayer.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class AudioStreamPreset(
    val label: String,
    val maxBitrateKbps: Int?,
    val preferredCodec: String,
    val preferredContainer: String
) {
    ORIGINAL_DIRECT("Original (Direct Play / Lossless)", null, "flac,alac,mp3,aac,opus", "flac,m4a,mp3,ogg"),
    HIGH_320("High (320 kbps)", 320, "opus,aac,mp3", "ogg,m4a,mp3"),
    BALANCED_192("Balanced (192 kbps Opus)", 192, "opus,aac,mp3", "ogg,m4a,mp3"),
    DATA_SAVER_128("Car / Cellular Saver (128 kbps Opus)", 128, "opus,aac", "ogg,m4a"),
    ULTRA_SAVER_96("Ultra Data Saver (96 kbps Opus)", 96, "opus", "ogg");

    val isDirectPlay: Boolean get() = maxBitrateKbps == null
}

@Serializable
enum class NetworkTransportType {
    WIFI_OR_ETHERNET,
    CELLULAR,
    AUTOMOTIVE_CELLULAR,
    OFFLINE
}

@Serializable
data class StreamingQualityConfig(
    val wifiPreset: AudioStreamPreset = AudioStreamPreset.BALANCED_192,
    val cellularPreset: AudioStreamPreset = AudioStreamPreset.BALANCED_192,
    val automotivePreset: AudioStreamPreset = AudioStreamPreset.BALANCED_192,
    val offlineDownloadPreset: AudioStreamPreset = AudioStreamPreset.HIGH_320,
    val maxOverallCacheBytes: Long = 10L * 1024L * 1024L * 1024L, // 10 GB default overall limit
    val rollingCacheMaxBytes: Long = 5L * 1024L * 1024L * 1024L, // 5 GB default rolling limit
    val rollingCacheMaxTrackCount: Int = 100, // 100 tracks default rolling cache limit
    val prebufferNextTrackCount: Int = 2,
    val offlineOnlyMode: Boolean = false
) {
    fun presetFor(network: NetworkTransportType): AudioStreamPreset = when (network) {
        NetworkTransportType.WIFI_OR_ETHERNET -> wifiPreset
        NetworkTransportType.CELLULAR -> cellularPreset
        NetworkTransportType.AUTOMOTIVE_CELLULAR -> automotivePreset
        NetworkTransportType.OFFLINE -> offlineDownloadPreset
    }
}

@Serializable
enum class CacheTier {
    NONE,
    ROLLING_LRU,
    PINNED_PERMANENT
}

@Serializable
enum class PinTargetType {
    FAVORITES_COLLECTION,
    PLAYLIST,
    ALBUM,
    TRACK
}

@Serializable
data class CachedAudioEntry(
    val trackId: String,
    val serverId: String,
    val localFilePath: String,
    val tier: CacheTier,
    val sizeBytes: Long,
    val preset: AudioStreamPreset,
    val lastAccessedEpochMs: Long,
    val createdAtEpochMs: Long
)

@Serializable
data class CollectionDownloadProgress(
    val targetType: PinTargetType,
    val targetId: String,
    val totalTracks: Int,
    val completedTracks: Int,
    val isDownloading: Boolean,
    val downloadedBytes: Long = 0L
)

@Serializable
data class CacheStateSnapshot(
    val qualityConfig: StreamingQualityConfig = StreamingQualityConfig(),
    val entries: List<CachedAudioEntry> = emptyList(),
    val pinnedPlaylists: Set<String> = emptySet(),
    val pinnedAlbums: Set<String> = emptySet(),
    val pinnedPlaylistTrackIds: Map<String, Set<String>> = emptyMap(),
    val pinnedAlbumTrackIds: Map<String, Set<String>> = emptyMap(),
    val favoritePinnedTrackIds: Set<String> = emptySet(),
    val pinFavoritesEnabled: Boolean = false
)
