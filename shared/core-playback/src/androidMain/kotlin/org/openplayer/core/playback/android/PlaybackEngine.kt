package org.openplayer.core.playback.android

import android.content.Context
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.openplayer.core.billing.SubscriptionManager
import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.model.AudioStreamPreset
import org.openplayer.core.model.NetworkTransportType
import org.openplayer.core.model.PlaybackStateSnapshot
import org.openplayer.core.model.QueueItem
import org.openplayer.core.model.RepeatMode
import org.openplayer.core.model.ServerType
import org.openplayer.core.model.Track
import org.openplayer.core.database.ServerConfigRepository
import org.openplayer.core.playback.PlaybackQueueController
import org.openplayer.core.provider.isDemo
import org.openplayer.core.provider.jellyfin.JellyfinMusicProvider
import org.openplayer.core.provider.navidrome.NavidromeMusicProvider
import org.openplayer.core.provider.resolveProvider
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

import org.openplayer.core.playback.PlaybackEngineState
import org.openplayer.core.playback.PlaybackEngineStatus

typealias PlaybackEngineState = org.openplayer.core.playback.PlaybackEngineState
typealias PlaybackEngineStatus = org.openplayer.core.playback.PlaybackEngineStatus

internal enum class StreamPlaybackMode {
    PRIMARY,
    TRANSCODE_MP3,
    DIRECT_STATIC
}

/**
 * The one and only audio engine for OpenPlayer on Android Automotive.
 *
 * It mirrors [PlaybackQueueController.shared] onto a single [ExoPlayer] that is also the
 * `MediaLibrarySession` player, so the cockpit Activity, the OEM Media Center, the
 * instrument cluster and steering-wheel keys all drive and observe the same playback.
 * It lives in the service, so playback survives the Activity being closed.
 */
internal class PlaybackEngine(
    private val context: Context,
    initialPlayer: ExoPlayer,
    standbyPlayer: ExoPlayer,
    private val audioAttributes: AudioAttributes,
    private val scope: CoroutineScope,
    private val queue: PlaybackQueueController = PlaybackQueueController.shared,
    private val onActivePlayerSwapped: (ExoPlayer) -> Unit = {}
) {
    private val jellyfinProvider = JellyfinMusicProvider()
    private val navidromeProvider = NavidromeMusicProvider()

    private var activePlayer: ExoPlayer = initialPlayer
    private var secondaryPlayer: ExoPlayer = standbyPlayer
    private var activeDeckDeviceSuffix: String = ""
    private var standbyDeckDeviceSuffix: String = "-deck2"
    private var crossfadeJob: Job? = null
    private var rollingCacheJob: Job? = null
    private var preloadedNextTrackId: String? = null

    private var loadedTrackId: String? = null
    private var loadedQueueItemId: String? = null
    private var lastAppliedPositionMs: Long = 0L
    private var streamStartOffsetMs: Long = 0L
    private var lastHandledSeekSeq: Long = 0L
    private var isAdvancingAfterEnd: Boolean = false
    private var hasRetriedLocalFallback = false
    private var hasRetriedWithMp3Transcode = false
    private var hasRetriedWithDirectStatic = false
    private var hasRetriedAudioTrackInit = false
    private var activeStreamMode: StreamPlaybackMode = StreamPlaybackMode.PRIMARY
    private var isApplyingState = false
    private var isDisposed = false
    private var playerListener: Player.Listener? = null

    fun currentStreamStartOffsetMs(): Long = streamStartOffsetMs

    fun currentTrackDurationMs(): Long {
        val trackDur = queue.state.value.currentTrack?.durationMs?.takeIf { it > 0L }
        val playerDur = activePlayer.duration.takeIf { it > 0L && it != C.TIME_UNSET }
        if (streamStartOffsetMs > 0L) {
            return trackDur ?: playerDur?.let { streamStartOffsetMs + it } ?: 0L
        }
        return playerDur ?: trackDur ?: 0L
    }

    fun currentTrackPositionMs(): Long = resolveOffsetAdjustedPositionMs(
        rawPositionMs = activePlayer.currentPosition,
        streamStartOffsetMs = streamStartOffsetMs,
        durationMs = currentTrackDurationMs()
    )

    fun isCurrentTrackNativelySeekable(): Boolean =
        activePlayer.isCurrentMediaItemSeekable && streamStartOffsetMs == 0L

    fun canServerSideSeekCurrentTrack(): Boolean {
        if (loadedTrackId == null) return false
        val track = queue.state.value.currentTrack ?: return false
        if (track.id != loadedTrackId || track.durationMs <= 0L) return false
        val config = ServerConfigRepository.shared.activeConfig.value
        val isDemoTrack = track.serverId == "openplayer-demo" || track.id.startsWith("demo-") || config?.isDemo == true
        if (isDemoTrack || config == null) return false
        return localFileFor(track) == null
    }

    fun seekCurrentTrack(targetPosMs: Long) {
        if (isDisposed || queue.isLocalAudioSuppressed.value) return
        val duration = currentTrackDurationMs()
        val clamped = if (duration > 0L) targetPosMs.coerceIn(0L, duration) else targetPosMs.coerceAtLeast(0L)
        lastAppliedPositionMs = clamped
        queue.updatePlaybackPosition(clamped)
        cancelCrossfade()

        if (isCurrentTrackNativelySeekable()) {
            android.util.Log.d("PlaybackEngine", "seekCurrentTrack($clamped): native ExoPlayer seek")
            activePlayer.seekTo(clamped)
            return
        }

        val track = queue.state.value.currentTrack
        if (track != null && canServerSideSeekCurrentTrack()) {
            val seekItem = buildMediaItem(
                track = track,
                streamMode = activeStreamMode,
                ignoreLocalCache = true,
                startPositionMs = clamped
            )
            if (seekItem != null) {
                val wasPlaying = activePlayer.playWhenReady || queue.state.value.isPlaying
                android.util.Log.d("PlaybackEngine", "seekCurrentTrack($clamped): server-side seek reload in mode=$activeStreamMode")
                streamStartOffsetMs = clamped
                PlaybackEngineStatus.update {
                    it.copy(trackId = track.id, isPreparing = true, isPrepared = false, errorMessage = null)
                }
                isApplyingState = true
                try {
                    activePlayer.setMediaItem(seekItem, 0L)
                    activePlayer.prepare()
                    activePlayer.playWhenReady = wasPlaying
                } finally {
                    isApplyingState = false
                }
            }
        } else {
            android.util.Log.d("PlaybackEngine", "seekCurrentTrack($clamped): unseekable and cannot server-side seek; skipping native seekTo")
        }
    }

    fun start() {
        PlaybackEngineStatus.positionProvider = { currentTrackPositionMs() }
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (isDisposed) return
                when (playbackState) {
                    Player.STATE_READY -> {
                        hasRetriedAudioTrackInit = false
                        android.util.Log.d(
                            "PlaybackEngine",
                            "onPlaybackStateChanged(STATE_READY): track=$loadedTrackId mediaItems=${activePlayer.mediaItemCount} playerRepeat=${activePlayer.repeatMode} queueRepeat=${queue.state.value.repeatMode} offset=$streamStartOffsetMs"
                        )
                        PlaybackEngineStatus.update {
                            it.copy(isPreparing = false, isPrepared = true)
                        }
                    }
                    Player.STATE_BUFFERING -> PlaybackEngineStatus.update { it.copy(isPreparing = true) }
                    Player.STATE_ENDED -> {
                        val s = queue.state.value
                        android.util.Log.d(
                            "PlaybackEngine",
                            "onPlaybackStateChanged(STATE_ENDED): track=$loadedTrackId mediaItems=${activePlayer.mediaItemCount} playerRepeat=${activePlayer.repeatMode} queueRepeat=${s.repeatMode} idx=${s.currentIndex}/${s.queue.size} offset=$streamStartOffsetMs"
                        )
                        advanceAfterTrackEnd()
                    }
                    else -> Unit
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (isDisposed) return
                android.util.Log.d(
                    "PlaybackEngine",
                    "onMediaItemTransition: mediaId=${mediaItem?.mediaId} reason=$reason playerRepeat=${activePlayer.repeatMode} playerShuffle=${activePlayer.shuffleModeEnabled}"
                )
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                    android.util.Log.w(
                        "PlaybackEngine",
                        "Unexpected ExoPlayer internal REPEAT transition on single-item deck; enforcing REPEAT_MODE_OFF."
                    )
                    ensureSingleItemPlaybackModes()
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (isDisposed || isApplyingState || queue.isLocalAudioSuppressed.value) {
                    android.util.Log.d("PlaybackEngine", "onPlayWhenReadyChanged: ignored (isDisposed=$isDisposed isApplyingState=$isApplyingState suppressed=${queue.isLocalAudioSuppressed.value})")
                    return
                }
                // Play/pause issued by the OEM media UI, steering wheel or audio focus changes.
                val curPos = currentTrackPositionMs().takeIf { it > 0L }
                if (curPos != null) {
                    lastAppliedPositionMs = curPos
                }
                android.util.Log.d("PlaybackEngine", "onPlayWhenReadyChanged: playWhenReady=$playWhenReady reason=$reason curPos=$curPos")
                // Only sync queue state for explicit user/remote actions or when becoming noisy.
                // Transient audio focus loss/regain is managed directly by ExoPlayer so focus return resumes smoothly.
                if (reason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                    if (loadedTrackId != null && playWhenReady != queue.state.value.isPlaying) {
                        if (playWhenReady) {
                            queue.play()
                        } else {
                            queue.pause(curPos)
                        }
                    }
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                if (isDisposed) return
                android.util.Log.d("PlaybackEngine", "onPositionDiscontinuity: isApplyingState=$isApplyingState oldPos=${oldPosition.positionMs} newPos=${newPosition.positionMs} reason=$reason")
            }

            override fun onPlayerError(error: PlaybackException) {
                if (isDisposed || queue.isLocalAudioSuppressed.value) return
                val causeMsg = error.cause?.let { "${it::class.java.simpleName}: ${it.message}" } ?: error.message
                android.util.Log.e("PlaybackEngine", "ExoPlayer playback error [${error.errorCodeName}] ($causeMsg)", error)

                // If AudioTrack failed to initialize (e.g. transient audio session ID -1 race condition), retry prepare once
                if (error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED && !hasRetriedAudioTrackInit) {
                    hasRetriedAudioTrackInit = true
                    android.util.Log.w("PlaybackEngine", "AudioTrack init failed ($causeMsg). Retrying player.prepare()...")
                    activePlayer.prepare()
                    activePlayer.playWhenReady = queue.state.value.isPlaying
                    return
                }

                val currentTrack = queue.state.value.currentTrack
                val isContainerOrCodec = isContainerOrCodecError(error.errorCode)
                val resumePosMs = currentTrackPositionMs().takeIf { it > 0L }
                    ?: lastAppliedPositionMs.coerceAtLeast(0L)
                // If playback failed on a local file, it may be corrupted or an unsupported format. Delete it and fall back to streaming.
                if (currentTrack != null && !hasRetriedLocalFallback && localFileFor(currentTrack) != null) {
                    hasRetriedLocalFallback = true
                    android.util.Log.w("PlaybackEngine", "Local file unreadable (${error.errorCodeName}). Deleting and streaming from server at ${resumePosMs}ms...")
                    runCatching { localFileFor(currentTrack)?.delete() }
                    DualTierCacheManager.shared.entriesByTrackId.value[currentTrack.id]?.let { entry ->
                        runCatching { File(entry.localFilePath).delete() }
                    }
                    val nextMode = if (isContainerOrCodec) {
                        hasRetriedWithMp3Transcode = true
                        StreamPlaybackMode.TRANSCODE_MP3
                    } else {
                        StreamPlaybackMode.PRIMARY
                    }
                    if (attemptStreamRetry(currentTrack, nextMode, resumePosMs)) return
                }

                // Fallback ladder: for container/codec errors try guaranteed MP3 transcode first then Direct Static;
                // for network/transcode rejections try Direct Static first then MP3 transcode.
                if (currentTrack != null) {
                    val nextMode: StreamPlaybackMode? = if (isContainerOrCodec) {
                        when {
                            !hasRetriedWithMp3Transcode -> {
                                hasRetriedWithMp3Transcode = true
                                StreamPlaybackMode.TRANSCODE_MP3
                            }
                            !hasRetriedWithDirectStatic -> {
                                hasRetriedWithDirectStatic = true
                                StreamPlaybackMode.DIRECT_STATIC
                            }
                            else -> null
                        }
                    } else {
                        when {
                            !hasRetriedWithDirectStatic -> {
                                hasRetriedWithDirectStatic = true
                                StreamPlaybackMode.DIRECT_STATIC
                            }
                            !hasRetriedWithMp3Transcode -> {
                                hasRetriedWithMp3Transcode = true
                                StreamPlaybackMode.TRANSCODE_MP3
                            }
                            else -> null
                        }
                    }
                    if (nextMode != null) {
                        android.util.Log.w(
                            "PlaybackEngine",
                            "Stream failed in $activeStreamMode (${error.errorCodeName}) at ${resumePosMs}ms. Retrying with $nextMode..."
                        )
                        if (attemptStreamRetry(currentTrack, nextMode, resumePosMs)) return
                    }
                }

                val userMessage = "Audio stream interrupted (${error.errorCodeName}). Check connection or try another track."
                queue.reportPlaybackError(userMessage)
                PlaybackEngineStatus.update {
                    it.copy(
                        isPreparing = false,
                        isPrepared = false,
                        errorMessage = userMessage
                    )
                }
            }
        }
        playerListener = listener
        activePlayer.addListener(listener)
        ensureSingleItemPlaybackModes()
        scope.launch {
            var wasSuppressed = queue.isLocalAudioSuppressed.value
            queue.isLocalAudioSuppressed.collect { suppressed ->
                if (suppressed) {
                    android.util.Log.i("PlaybackEngine", "Local audio output suppressed. Stopping local ExoPlayer.")
                    cancelCrossfade()
                    rollingCacheJob?.cancel()
                    activePlayer.volume = 0f
                    activePlayer.playWhenReady = false
                    activePlayer.stop()
                    activePlayer.clearMediaItems()
                    loadedTrackId = null
                    loadedQueueItemId = null
                    streamStartOffsetMs = 0L
                    PlaybackEngineStatus.update { PlaybackEngineState() }
                } else {
                    if (wasSuppressed) {
                        PlaybackEngineStatus.positionProvider = { currentTrackPositionMs() }
                    }
                    if (crossfadeJob == null) {
                        val gain = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
                        activePlayer.volume = gain
                    }
                    if (wasSuppressed && queue.state.value.currentTrack != null) {
                        apply(queue.state.value)
                    }
                }
                wasSuppressed = suppressed
            }
        }
        scope.launch {
            SubscriptionManager.shared.isPro.collect { isPro ->
                if (!isPro) {
                    cancelCrossfade()
                }
                if (!queue.isLocalAudioSuppressed.value && crossfadeJob == null) {
                    val gain = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
                    activePlayer.volume = gain
                }
            }
        }
        scope.launch {
            queue.state.collect { apply(it) }
        }
        scope.launch {
            queue.seekRequest.collect { req ->
                if (req == null || req.seq <= lastHandledSeekSeq) return@collect
                lastHandledSeekSeq = req.seq
                if (isAdvancingAfterEnd || queue.isLocalAudioSuppressed.value) return@collect
                if (req.trackId != null && req.trackId == loadedTrackId) {
                    seekCurrentTrack(req.positionMs)
                }
            }
        }
        scope.launch {
            queue.dspConfig.collect {
                if (queue.effectiveCrossfadeDurationSeconds() <= 0) {
                    cancelCrossfade()
                }
                if (!queue.isLocalAudioSuppressed.value && crossfadeJob == null) {
                    val gain = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
                    activePlayer.volume = gain
                }
            }
        }
        scope.launch {
            PlaybackEngineStatus.retryTick.drop(1).collect {
                if (queue.isLocalAudioSuppressed.value) return@collect
                cancelCrossfade()
                rollingCacheJob?.cancel()
                loadedTrackId = null
                loadedQueueItemId = null
                streamStartOffsetMs = 0L
                activePlayer.stop()
                activePlayer.clearMediaItems()
                queue.clearPlaybackError()
                queue.play()
                apply(queue.state.value.copy(isPlaying = true), forceReload = true)
            }
        }
        scope.launch {
            while (isActive) {
                val cfSec = queue.effectiveCrossfadeDurationSeconds()
                val curPosSnapshot = if (!queue.isLocalAudioSuppressed.value && activePlayer.isPlaying) {
                    currentTrackPositionMs()
                } else null
                val durSnapshot = currentTrackDurationMs()
                val nearEnd = cfSec > 0 && curPosSnapshot != null && durSnapshot > 0L &&
                    (durSnapshot - curPosSnapshot) <= (cfSec * 1000L + 10_000L)
                delay(if (nearEnd) 150 else 500)
                if (!queue.isLocalAudioSuppressed.value && activePlayer.isPlaying) {
                    val pos = currentTrackPositionMs()
                    lastAppliedPositionMs = pos
                    queue.updatePlaybackPosition(pos)
                    evaluateCrossfade(pos, cfSec)
                }
            }
        }
    }

    fun stop() {
        isDisposed = true
        cancelCrossfade()
        rollingCacheJob?.cancel()
        playerListener?.let {
            runCatching { activePlayer.removeListener(it) }
            runCatching { secondaryPlayer.removeListener(it) }
        }
        playerListener = null
        PlaybackEngineStatus.positionProvider = null
        PlaybackEngineStatus.update { PlaybackEngineState() }
    }

    private fun advanceAfterTrackEnd() {
        if (queue.isLocalAudioSuppressed.value) return
        cancelCrossfade()
        val before = queue.state.value.currentTrack?.id
        isAdvancingAfterEnd = true
        val advanced = try {
            queue.skipToNext(respectRepeatOne = true)
        } finally {
            queue.seekRequest.value?.seq?.let { seq ->
                lastHandledSeekSeq = maxOf(lastHandledSeekSeq, seq)
            }
            isAdvancingAfterEnd = false
        }
        val postState = queue.state.value
        val after = postState.currentTrack?.id
        android.util.Log.d(
            "PlaybackEngine",
            "advanceAfterTrackEnd: before=$before after=$after advanced=$advanced idx=${postState.currentIndex}/${postState.queue.size} repeat=${postState.repeatMode}"
        )
        if (advanced && before != null && before == after) {
            // Repeat-one or single-track repeat-all: same track id, so restart cleanly from 0:00.
            val currentTrack = postState.currentTrack
            if (streamStartOffsetMs > 0L || !activePlayer.isCurrentMediaItemSeekable) {
                if (currentTrack != null) {
                    loadTrack(currentTrack, postState.copy(positionMs = 0L, isPlaying = true))
                }
            } else {
                streamStartOffsetMs = 0L
                lastAppliedPositionMs = 0L
                activePlayer.seekTo(0L)
                activePlayer.playWhenReady = true
            }
        }
    }

    private fun apply(snapshot: PlaybackStateSnapshot, forceReload: Boolean = false) {
        if (queue.isLocalAudioSuppressed.value) {
            if (loadedTrackId != null || activePlayer.playbackState != Player.STATE_IDLE) {
                android.util.Log.d("PlaybackEngine", "apply(): local audio suppressed; ensuring player stopped.")
                cancelCrossfade()
                rollingCacheJob?.cancel()
                loadedTrackId = null
                loadedQueueItemId = null
                streamStartOffsetMs = 0L
                activePlayer.volume = 0f
                activePlayer.playWhenReady = false
                activePlayer.stop()
                activePlayer.clearMediaItems()
                PlaybackEngineStatus.update { PlaybackEngineState() }
            }
            return
        }
        android.util.Log.d("PlaybackEngine", "apply(): track='${snapshot.currentTrack?.title}' pos=${snapshot.positionMs} isPlaying=${snapshot.isPlaying} lastPos=$lastAppliedPositionMs playerPos=${activePlayer.currentPosition} offset=$streamStartOffsetMs playerState=${activePlayer.playbackState} forceReload=$forceReload")
        isApplyingState = true
        try {
            val track = snapshot.currentTrack
            if (track == null) {
                if (loadedTrackId != null) {
                    cancelCrossfade()
                    rollingCacheJob?.cancel()
                    loadedTrackId = null
                    loadedQueueItemId = null
                    streamStartOffsetMs = 0L
                    activePlayer.stop()
                    activePlayer.clearMediaItems()
                }
                PlaybackEngineStatus.update { PlaybackEngineState() }
                return
            }

            val targetQueueItemId = snapshot.currentItem?.queueItemId

            // An OEM browse action may already have loaded this exact track into the player.
            if (!forceReload && loadedTrackId != track.id && activePlayer.currentMediaItem?.mediaId == track.id) {
                loadedTrackId = track.id
                loadedQueueItemId = targetQueueItemId
                lastAppliedPositionMs = snapshot.positionMs
                PlaybackEngineStatus.update {
                    it.copy(trackId = track.id, isPrepared = activePlayer.playbackState == Player.STATE_READY)
                }
            }

            if (forceReload ||
                loadedTrackId != track.id ||
                loadedQueueItemId != targetQueueItemId ||
                (snapshot.isPlaying && activePlayer.playbackState == Player.STATE_IDLE)
            ) {
                cancelCrossfade()
                loadTrack(track, snapshot)
                return
            }

            lastAppliedPositionMs = snapshot.positionMs
            if (activePlayer.playWhenReady != snapshot.isPlaying) {
                android.util.Log.d("PlaybackEngine", "apply(): set playWhenReady=${snapshot.isPlaying} [was ${activePlayer.playWhenReady}]")
                if (!snapshot.isPlaying) {
                    cancelCrossfade()
                }
                activePlayer.playWhenReady = snapshot.isPlaying
            }
            ensureSingleItemPlaybackModes()
        } finally {
            isApplyingState = false
        }
    }

    /**
     * Keeps both underlying ExoPlayer decks permanently in single-item non-repeating, non-shuffled mode.
     * [PlaybackQueueController] is the single source of truth for repeat and shuffle so tracks always
     * reach [Player.STATE_ENDED] and advance cleanly through the shared queue.
     */
    private fun ensureSingleItemPlaybackModes() {
        enforceSingleItemPlaybackModes(activePlayer)
        enforceSingleItemPlaybackModes(secondaryPlayer)
    }

    internal fun prepareResumptionItem(
        track: Track,
        queueItemId: String?,
        savedPositionMs: Long
    ): Pair<MediaItem, Long>? {
        val config = ServerConfigRepository.shared.activeConfig.value
        val isDemoTrack = track.serverId == "openplayer-demo" || track.id.startsWith("demo-") || config?.isDemo == true
        val cacheManager = DualTierCacheManager.shared
        val preset = cacheManager.qualityConfig.value.presetFor(NetworkTransportType.AUTOMOTIVE_CELLULAR)
        val isLocalOrDirect = isLocallyCached(track) || isDemoTrack || preset.isDirectPlay
        val serverStartOffset = if (!isLocalOrDirect && savedPositionMs > 0L) savedPositionMs else 0L
        val item = buildMediaItem(track, startPositionMs = serverStartOffset)
        if ((config == null && !isDemoTrack) || item == null) {
            return null
        }

        cancelCrossfade()
        rollingCacheJob?.cancel()
        loadedTrackId = track.id
        loadedQueueItemId = queueItemId
        lastAppliedPositionMs = savedPositionMs
        streamStartOffsetMs = serverStartOffset
        hasRetriedLocalFallback = false
        hasRetriedWithMp3Transcode = false
        hasRetriedWithDirectStatic = false
        hasRetriedAudioTrackInit = false
        activeStreamMode = StreamPlaybackMode.PRIMARY
        ensureSingleItemPlaybackModes()
        activePlayer.volume = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
        scheduleRollingCache(track)
        PlaybackEngineStatus.update {
            PlaybackEngineState(trackId = track.id, isPreparing = true, isPrepared = false, errorMessage = null)
        }
        val playerStartPos = if (serverStartOffset > 0L) 0L else savedPositionMs.coerceAtLeast(0L)
        return item to playerStartPos
    }

    private fun loadTrack(track: Track, snapshot: PlaybackStateSnapshot) {
        rollingCacheJob?.cancel()
        loadedTrackId = track.id
        loadedQueueItemId = snapshot.currentItem?.queueItemId
        lastAppliedPositionMs = snapshot.positionMs
        hasRetriedLocalFallback = false
        hasRetriedWithMp3Transcode = false
        hasRetriedWithDirectStatic = false
        hasRetriedAudioTrackInit = false
        activeStreamMode = StreamPlaybackMode.PRIMARY
        android.util.Log.d("PlaybackEngine", "loadTrack: title='${track.title}' pos=${snapshot.positionMs} isPlaying=${snapshot.isPlaying}")
        PlaybackEngineStatus.update {
            PlaybackEngineState(trackId = track.id, isPreparing = true, isPrepared = false, errorMessage = null)
        }

        val config = ServerConfigRepository.shared.activeConfig.value
        val isDemoTrack = track.serverId == "openplayer-demo" || track.id.startsWith("demo-") || config?.isDemo == true
        val cacheManager = DualTierCacheManager.shared
        val preset = cacheManager.qualityConfig.value.presetFor(NetworkTransportType.AUTOMOTIVE_CELLULAR)
        val isLocalOrDirect = isLocallyCached(track) || isDemoTrack || preset.isDirectPlay
        val serverStartOffset = if (!isLocalOrDirect && snapshot.positionMs > 0L) snapshot.positionMs else 0L
        streamStartOffsetMs = serverStartOffset
        val item = buildMediaItem(track, startPositionMs = serverStartOffset)
        if ((config == null && !isDemoTrack) || item == null) {
            streamStartOffsetMs = 0L
            activePlayer.stop()
            activePlayer.clearMediaItems()
            queue.pause()
            PlaybackEngineStatus.update {
                it.copy(
                    isPreparing = false,
                    errorMessage = "Track unavailable offline. Disable Offline Mode or connect to stream."
                )
            }
            return
        }

        scheduleRollingCache(track)

        val gain = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
        activePlayer.volume = gain
        ensureSingleItemPlaybackModes()
        activePlayer.setMediaItem(item, if (serverStartOffset > 0L) 0L else snapshot.positionMs)
        activePlayer.prepare()
        activePlayer.playWhenReady = snapshot.isPlaying
    }

    private fun evaluateCrossfade(posMs: Long, cfSec: Int) {
        if (cfSec <= 0 || crossfadeJob != null) {
            if (cfSec <= 0 && preloadedNextTrackId != null) {
                preloadedNextTrackId = null
                secondaryPlayer.playWhenReady = false
                secondaryPlayer.stop()
                secondaryPlayer.clearMediaItems()
            }
            return
        }
        val snapshot = queue.state.value
        val currentTrack = snapshot.currentTrack ?: return
        val nextQueueItem = queue.peekNextQueueItemForCrossfade() ?: return
        val nextTrack = nextQueueItem.track
        val dsp = queue.dspConfig.value
        if (!dsp.shouldCrossfade(currentTrack, nextTrack, snapshot.shuffleEnabled)) return

        val durationMs = currentTrackDurationMs()
        val cfMs = cfSec * 1000L
        if (durationMs <= cfMs * 2L) return

        val remainingMs = durationMs - posMs
        if (remainingMs in (cfMs + 500L)..(cfMs + 8_000L) && preloadedNextTrackId != nextTrack.id) {
            val nextItem = buildMediaItem(nextTrack, deviceIdSuffix = standbyDeckDeviceSuffix) ?: return
            preloadedNextTrackId = nextTrack.id
            secondaryPlayer.volume = 0f
            secondaryPlayer.playWhenReady = false
            secondaryPlayer.setMediaItem(nextItem, 0L)
            secondaryPlayer.prepare()
        } else if (remainingMs in 50L..cfMs &&
            preloadedNextTrackId == nextTrack.id &&
            secondaryPlayer.playbackState == Player.STATE_READY
        ) {
            startCrossfadeToPreloaded(nextQueueItem, cfMs)
        }
    }

    private fun startCrossfadeToPreloaded(nextQueueItem: QueueItem, cfMs: Long) {
        val nextTrack = nextQueueItem.track
        val outgoing = activePlayer
        val incoming = secondaryPlayer
        val gainOut = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)

        playerListener?.let { runCatching { outgoing.removeListener(it) } }
        outgoing.setAudioAttributes(audioAttributes, false)
        incoming.setAudioAttributes(audioAttributes, true)

        val outSuffix = activeDeckDeviceSuffix
        val inSuffix = standbyDeckDeviceSuffix
        val prevLoadedTrackId = loadedTrackId
        val prevLoadedQueueItemId = loadedQueueItemId
        activePlayer = incoming
        secondaryPlayer = outgoing
        activeDeckDeviceSuffix = inSuffix
        standbyDeckDeviceSuffix = outSuffix
        playerListener?.let { incoming.addListener(it) }
        PlaybackEngineStatus.positionProvider = { currentTrackPositionMs() }

        rollingCacheJob?.cancel()
        preloadedNextTrackId = null
        // Update both loadedTrackId and loadedQueueItemId BEFORE skipToNext() so the Main.immediate
        // queue.state collector in apply() sees the incoming item already loaded instead of cancelling crossfade.
        loadedTrackId = nextTrack.id
        loadedQueueItemId = nextQueueItem.queueItemId
        lastAppliedPositionMs = 0L
        streamStartOffsetMs = 0L
        hasRetriedLocalFallback = false
        hasRetriedWithMp3Transcode = false
        hasRetriedWithDirectStatic = false
        hasRetriedAudioTrackInit = false
        activeStreamMode = StreamPlaybackMode.PRIMARY

        isApplyingState = true
        val advanced = try {
            val skipResult = queue.skipToNext(respectRepeatOne = true)
            if (skipResult) {
                loadedQueueItemId = queue.state.value.currentItem?.queueItemId ?: loadedQueueItemId
                ensureSingleItemPlaybackModes()
                incoming.volume = 0f
                incoming.playWhenReady = true
            }
            skipResult
        } finally {
            isApplyingState = false
        }
        if (!advanced) {
            playerListener?.let { runCatching { incoming.removeListener(it) } }
            incoming.setAudioAttributes(audioAttributes, false)
            outgoing.setAudioAttributes(audioAttributes, true)
            activePlayer = outgoing
            secondaryPlayer = incoming
            activeDeckDeviceSuffix = outSuffix
            standbyDeckDeviceSuffix = inSuffix
            loadedTrackId = prevLoadedTrackId
            loadedQueueItemId = prevLoadedQueueItemId
            playerListener?.let { outgoing.addListener(it) }
            PlaybackEngineStatus.positionProvider = { currentTrackPositionMs() }
            return
        }

        val gainIn = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
        onActivePlayerSwapped(incoming)

        scheduleRollingCache(nextTrack)

        PlaybackEngineStatus.update {
            PlaybackEngineState(trackId = nextTrack.id, isPreparing = false, isPrepared = true, errorMessage = null)
        }

        crossfadeJob = scope.launch {
            val stepMs = 50L
            var elapsed = 0L
            while (isActive && elapsed < cfMs) {
                val progress = (elapsed.toDouble() / cfMs.toDouble()).coerceIn(0.0, 1.0)
                val outCurve = cos(progress * (PI / 2.0)).toFloat()
                val inCurve = sin(progress * (PI / 2.0)).toFloat()
                outgoing.volume = (gainOut * outCurve).coerceIn(0f, 1f)
                incoming.volume = (gainIn * inCurve).coerceIn(0f, 1f)
                delay(stepMs)
                elapsed += stepMs
            }
            outgoing.volume = 0f
            outgoing.playWhenReady = false
            outgoing.stop()
            outgoing.clearMediaItems()
            outgoing.volume = 1f
            incoming.volume = gainIn
            crossfadeJob = null
        }
    }

    private fun cancelCrossfade() {
        crossfadeJob?.cancel()
        crossfadeJob = null
        preloadedNextTrackId = null
        secondaryPlayer.playWhenReady = false
        secondaryPlayer.stop()
        secondaryPlayer.clearMediaItems()
        secondaryPlayer.volume = 1f
        if (!queue.isLocalAudioSuppressed.value) {
            val gain = queue.computeCurrentReplayGainLinearScale().coerceIn(0.1f, 1.0f)
            activePlayer.volume = gain
        }
    }

    private fun attemptStreamRetry(
        track: Track,
        nextMode: StreamPlaybackMode,
        resumePosMs: Long
    ): Boolean {
        val preset = DualTierCacheManager.shared.qualityConfig.value.presetFor(NetworkTransportType.AUTOMOTIVE_CELLULAR)
        val useServerOffset = resumePosMs > 0L && (
            nextMode == StreamPlaybackMode.TRANSCODE_MP3 ||
                (nextMode == StreamPlaybackMode.PRIMARY && !preset.isDirectPlay)
            )
        val retryItem = buildMediaItem(
            track = track,
            streamMode = nextMode,
            ignoreLocalCache = true,
            startPositionMs = if (useServerOffset) resumePosMs else 0L
        ) ?: return false

        activeStreamMode = nextMode
        streamStartOffsetMs = if (useServerOffset) resumePosMs else 0L
        val shouldPlay = queue.state.value.isPlaying || activePlayer.playWhenReady
        isApplyingState = true
        try {
            activePlayer.setMediaItem(retryItem, if (useServerOffset) 0L else resumePosMs)
            activePlayer.prepare()
            activePlayer.playWhenReady = shouldPlay
        } finally {
            isApplyingState = false
        }
        return true
    }

    private fun scheduleRollingCache(track: Track) {
        rollingCacheJob?.cancel()
        val config = ServerConfigRepository.shared.activeConfig.value ?: return
        val isDemoTrack = track.serverId == "openplayer-demo" || track.id.startsWith("demo-") || config.isDemo
        val cacheManager = DualTierCacheManager.shared
        if (isLocallyCached(track) || cacheManager.qualityConfig.value.offlineOnlyMode || isDemoTrack) return
        val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
        rollingCacheJob = scope.launch {
            // Delay briefly so primary stream playback stabilizes before background rolling cache downloads.
            delay(4_000L)
            if (isDisposed || loadedTrackId != track.id || queue.isLocalAudioSuppressed.value) return@launch
            cacheManager.cacheStreamedTrackToRolling(
                track = track,
                provider = provider,
                serverConfig = config,
                networkType = NetworkTransportType.AUTOMOTIVE_CELLULAR
            )
        }
    }

    private fun localFileFor(track: Track): File? {
        val entry = DualTierCacheManager.shared.entriesByTrackId.value[track.id] ?: return null
        val file = File(entry.localFilePath)
        return if (file.exists() && file.length() >= 8192L) {
            file
        } else {
            if (file.exists() && file.length() < 8192L) {
                runCatching { file.delete() }
            }
            null
        }
    }

    private fun isLocallyCached(track: Track): Boolean = localFileFor(track) != null

    /**
     * Resolves a playable item for [track]: cached local file first (unless [ignoreLocalCache] is true),
     * otherwise a server stream (unless Offline Mode is on, in which case null is returned).
     */
    fun buildMediaItem(
        track: Track,
        streamMode: StreamPlaybackMode = StreamPlaybackMode.PRIMARY,
        ignoreLocalCache: Boolean = false,
        startPositionMs: Long = 0L,
        deviceIdSuffix: String? = activeDeckDeviceSuffix
    ): MediaItem? {
        val config = ServerConfigRepository.shared.activeConfig.value
        val isDemoTrack = track.serverId == "openplayer-demo" || track.id.startsWith("demo-") || config?.isDemo == true
        if (config == null && !isDemoTrack) return null
        val cacheManager = DualTierCacheManager.shared
        val localFile = if (ignoreLocalCache) null else localFileFor(track)
        val preset = if (streamMode == StreamPlaybackMode.DIRECT_STATIC) {
            AudioStreamPreset.ORIGINAL_DIRECT
        } else {
            cacheManager.qualityConfig.value.presetFor(NetworkTransportType.AUTOMOTIVE_CELLULAR)
        }
        val effectiveConfig = if (config != null && !deviceIdSuffix.isNullOrBlank() && !config.deviceId.endsWith(deviceIdSuffix)) {
            config.copy(deviceId = "${config.deviceId}$deviceIdSuffix")
        } else {
            config
        }
        val uri: String = when {
            localFile != null -> Uri.fromFile(localFile).toString()
            cacheManager.qualityConfig.value.offlineOnlyMode && !isDemoTrack -> return null
            isDemoTrack -> "asset:///demo/${track.id}.ogg"
            else -> {
                val cfg = effectiveConfig!!
                val provider = cfg.resolveProvider(jellyfinProvider, navidromeProvider)
                when (streamMode) {
                    StreamPlaybackMode.PRIMARY -> provider.buildAudioStreamUrl(cfg, track, preset, startPositionMs)
                    StreamPlaybackMode.TRANSCODE_MP3 -> provider.buildFallbackTranscodeStreamUrl(
                        config = cfg,
                        track = track,
                        bitrateKbps = preset.maxBitrateKbps ?: 192,
                        startPositionMs = startPositionMs
                    )
                    StreamPlaybackMode.DIRECT_STATIC -> provider.buildDirectStaticStreamUrl(cfg, track)
                }
            }
        }
        val artId = track.artworkId?.takeIf { it.isNotBlank() }
            ?: track.albumId?.takeIf { it.isNotBlank() }
            ?: track.id
        val artUri = ArtworkContentProvider.getArtworkContentUri(context, artId)
        val metadata = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artistName)
            .setAlbumTitle(track.albumTitle)
            .apply {
                if (track.durationMs > 0L) setDurationMs(track.durationMs)
                if (artUri != null) setArtworkUri(artUri)
            }
            .build()
        val builder = MediaItem.Builder()
            .setMediaId(track.id)
            .setUri(uri)
            .setMediaMetadata(metadata)
        if (isDemoTrack) {
            // Demo assets are packaged as .ogg without HTTP Content-Type headers; server & cached streams are auto-sniffed by DefaultExtractorsFactory.
            builder.setMimeType(MimeTypes.AUDIO_OGG)
        }
        return builder.build()
    }

    companion object {
        internal fun enforceSingleItemPlaybackModes(player: Player) {
            if (player.repeatMode != Player.REPEAT_MODE_OFF) {
                player.repeatMode = Player.REPEAT_MODE_OFF
            }
            if (player.shuffleModeEnabled) {
                player.shuffleModeEnabled = false
            }
        }

        internal fun resolveOffsetAdjustedPositionMs(
            rawPositionMs: Long,
            streamStartOffsetMs: Long,
            durationMs: Long
        ): Long {
            val safeRaw = rawPositionMs.coerceAtLeast(0L)
            val safeOffset = streamStartOffsetMs.coerceAtLeast(0L)
            val combined = safeOffset + safeRaw
            return if (durationMs > 0L) combined.coerceIn(0L, durationMs) else combined
        }

        fun resolveMimeType(container: String?): String? = when (container?.lowercase()?.trim()) {
            "mp3" -> MimeTypes.AUDIO_MPEG
            "m4a", "mp4", "m4b" -> MimeTypes.AUDIO_MP4
            "aac" -> MimeTypes.AUDIO_AAC
            "flac" -> MimeTypes.AUDIO_FLAC
            "ogg", "opus" -> MimeTypes.AUDIO_OGG
            "wav" -> MimeTypes.AUDIO_WAV
            "webm", "mka", "mkv" -> MimeTypes.AUDIO_WEBM
            else -> null
        }

        internal fun isContainerOrCodecError(errorCode: Int): Boolean = when (errorCode) {
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> true
            else -> false
        }
    }
}
