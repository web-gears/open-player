package org.openplayer.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class RepeatMode {
    OFF,
    REPEAT_ALL,
    REPEAT_ONE
}

@Serializable
enum class AudioOutputProfile {
    PHONE_SPEAKER_OR_WIRED,
    BLUETOOTH_HEADPHONES,
    ANDROID_AUTOMOTIVE_OR_CAR
}

@Serializable
data class EqualizerPreset(
    val id: String,
    val name: String,
    val bandGainsDb: List<Float>, // e.g., 10-band or 5-band gains in [-12.0, +12.0] dB
    val bassBoostStrength: Int = 0, // 0..1000
    val virtualizerStrength: Int = 0 // 0..1000
)

@Serializable
data class DspConfig(
    val gaplessEnabled: Boolean = true,
    val replayGainMode: ReplayGainMode = ReplayGainMode.OFF,
    val replayGainPreAmpDb: Float = 0f,
    val crossfadeDurationSeconds: Int = 0, // 0 = Off, 1..12 seconds
    val smartAlbumCrossfade: Boolean = true, // Skip crossfade when sequential tracks of same album play
    val activeOutputProfile: AudioOutputProfile = AudioOutputProfile.PHONE_SPEAKER_OR_WIRED,
    val eqEnabled: Boolean = false,
    val eqByOutputProfile: Map<AudioOutputProfile, EqualizerPreset> = emptyMap()
) {
    /**
     * Determines whether crossfade should be applied between [current] and [next].
     * When [smartAlbumCrossfade] is true and the user is listening to consecutive tracks
     * from the same album in order, gapless transition is used instead of crossfading.
     */
    fun shouldCrossfade(current: Track?, next: Track?, isShuffling: Boolean): Boolean {
        if (crossfadeDurationSeconds <= 0 || current == null || next == null) return false
        if (smartAlbumCrossfade && !isShuffling) {
            val sameAlbum = current.albumId != null && current.albumId == next.albumId
            val consecutiveTrack = current.discNumber == next.discNumber &&
                (next.trackNumber == current.trackNumber + 1)
            if (sameAlbum && consecutiveTrack) {
                return false
            }
        }
        return true
    }
}

@Serializable
enum class QueueSourceType {
    ALBUM,
    PLAYLIST,
    ARTIST_BEST_OF,
    ARTIST_SHUFFLE,
    FULL_LIBRARY_SHUFFLE,
    GENRE_SHUFFLE,
    DECADE_SHUFFLE,
    FAVORITES,
    PARTY_JAM,
    CUSTOM
}

@Serializable
data class QueueItem(
    val queueItemId: String,
    val track: Track,
    val addedByUserId: String? = null,
    val addedByUserName: String? = null
)

@Serializable
data class PlaybackStateSnapshot(
    val queue: List<QueueItem> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val sourceType: QueueSourceType = QueueSourceType.CUSTOM,
    val sourceTitle: String = "",
    val activeStreamPreset: AudioStreamPreset = AudioStreamPreset.ORIGINAL_DIRECT,
    val activeCacheTier: CacheTier = CacheTier.NONE,
    val errorMessage: String? = null
) {
    val currentItem: QueueItem?
        get() = queue.getOrNull(currentIndex)

    val currentTrack: Track?
        get() = currentItem?.track
}

@Serializable
data class SavedPlaybackSession(
    val snapshot: PlaybackStateSnapshot,
    val canonicalQueue: List<QueueItem> = emptyList(),
    val wasPlaying: Boolean = false,
    val savedEpochMs: Long = 0L
)

@Serializable
data class QueueBehaviorConfig(
    val autoAddToQueueEnabled: Boolean = false,
    val autoPlayAddedTrack: Boolean = false
)
