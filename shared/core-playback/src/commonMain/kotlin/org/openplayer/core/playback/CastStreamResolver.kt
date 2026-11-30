package org.openplayer.core.playback

import org.openplayer.core.model.PlaybackStateSnapshot
import org.openplayer.core.model.QueueItem
import org.openplayer.core.model.Track
import org.openplayer.core.provider.MusicServerProvider
import org.openplayer.core.provider.ServerConnectionConfig
import org.openplayer.core.provider.isDemo

data class ResolvedCastMedia(
    val streamUrl: String,
    val contentType: String,
    val artworkUrl: String?,
    val isTranscoded: Boolean
)

/**
 * Resolves Cast-receiver-safe HTTP(S) audio streams, MIME types, artwork URLs, and bounded queue windows.
 * Never returns `file://`, `content://`, or `asset://` URIs because Cast receivers fetch media directly.
 */
object CastStreamResolver {

    val CAST_DIRECT_CONTAINERS: Set<String> = setOf("mp3", "m4a", "mp4", "m4b", "aac", "flac", "wav")

    fun isCastSupportedServer(config: ServerConnectionConfig?): Boolean {
        if (config == null || config.isDemo) return false
        return isHttpUrl(config.baseUrl)
    }

    fun resolveCastMimeType(container: String?): String? = when (container?.lowercase()?.trim()) {
        "mp3" -> "audio/mpeg"
        "m4a", "mp4", "m4b", "aac" -> "audio/mp4"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> null
    }

    fun resolveCastMedia(
        track: Track,
        config: ServerConnectionConfig,
        provider: MusicServerProvider,
        forceFallbackMp3: Boolean = false,
        transcodeBitrateKbps: Int = 320
    ): ResolvedCastMedia? {
        if (!isCastSupportedServer(config)) return null
        if (track.serverId == "openplayer-demo" || track.id.startsWith("demo-")) return null

        val containerKey = track.container?.lowercase()?.trim()
        val directMime = if (!forceFallbackMp3 && containerKey in CAST_DIRECT_CONTAINERS) {
            resolveCastMimeType(containerKey)
        } else {
            null
        }

        val isTranscoded = directMime == null
        val contentType = directMime ?: "audio/mpeg"
        val streamUrl = if (directMime != null) {
            provider.buildDirectStaticStreamUrl(config, track)
        } else {
            provider.buildFallbackTranscodeStreamUrl(
                config = config,
                track = track,
                bitrateKbps = transcodeBitrateKbps,
                startPositionMs = 0L
            )
        }
        if (!isHttpUrl(streamUrl)) return null

        val artId = track.artworkId?.takeIf { it.isNotBlank() }
            ?: track.albumId?.takeIf { it.isNotBlank() }
            ?: track.id
        val artworkUrl = provider.buildArtworkUrl(config, artId, 800)
            .takeIf { isHttpUrl(it) }

        return ResolvedCastMedia(
            streamUrl = streamUrl,
            contentType = contentType,
            artworkUrl = artworkUrl,
            isTranscoded = isTranscoded
        )
    }

    /**
     * Slices [snapshot.queue] into a bounded Cast queue window centered around [PlaybackStateSnapshot.currentIndex],
     * preserving up to [lookbehindCount] prior tracks so previous/next work smoothly on the speaker.
     */
    fun buildCastQueueWindow(
        snapshot: PlaybackStateSnapshot,
        maxWindowSize: Int = 25,
        lookbehindCount: Int = 3
    ): Pair<List<QueueItem>, Int> {
        val queue = snapshot.queue
        if (queue.isEmpty() || maxWindowSize <= 0) return emptyList<QueueItem>() to -1

        val currentIdx = snapshot.currentIndex.coerceIn(0, queue.lastIndex)
        if (queue.size <= maxWindowSize) {
            return queue to currentIdx
        }

        val safeLookbehind = lookbehindCount.coerceIn(0, maxWindowSize - 1)
        val maxStart = (queue.size - maxWindowSize).coerceAtLeast(0)
        val start = (currentIdx - safeLookbehind).coerceIn(0, maxStart)
        val endExclusive = (start + maxWindowSize).coerceAtMost(queue.size)
        val window = queue.subList(start, endExclusive)
        val startIndexInWindow = (currentIdx - start).coerceIn(0, window.lastIndex)
        return window to startIndexInWindow
    }

    private fun isHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
    }
}
