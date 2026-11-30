package org.openplayer.core.playback

import org.openplayer.core.billing.SubscriptionManager
import org.openplayer.core.model.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.pow
import kotlin.random.Random

enum class TrackTapOutcome {
    REPLACED_QUEUE,
    ADDED_NEXT_KEPT_PLAYING,
    ADDED_NEXT_AND_PLAYED
}

enum class LocalAudioSuppressionReason {
    JAM_GUEST,
    REMOTE_CAST
}

data class SeekRequest(
    val seq: Long,
    val trackId: String?,
    val positionMs: Long
)

/**
 * Platform-independent Queue, Navigation, Smart Shuffle & DSP Coordinator.
 * Supports:
 * - Play All (from track 0)
 * - Shuffle All
 * - Play Starting From Track N (preserving tracks 0..N-1 before it and N+1..end after it)
 * - Anchor-preserving dynamic Shuffle toggle (current track stays at index 0 of shuffled order)
 * - ReplayGain linear volume multiplier computation + Smart Album-Aware Crossfade checks
 */
class PlaybackQueueController(
    private val random: Random = Random.Default
) {
    companion object {
        val shared: PlaybackQueueController = PlaybackQueueController()
    }

    private var canonicalQueue: List<QueueItem> = emptyList()
    private var nextQueueItemSeq: Long = 1L
    private var nextSeekSeq: Long = 0L

    private fun nextQueueItemId(trackId: String): String = "${trackId}-${nextQueueItemSeq++}"

    private val _state = MutableStateFlow(PlaybackStateSnapshot())
    val state: StateFlow<PlaybackStateSnapshot> = _state.asStateFlow()

    private val _seekRequest = MutableStateFlow<SeekRequest?>(null)
    /** Emitted only on explicit seek / track-rewind actions, never on periodic progress updates. */
    val seekRequest: StateFlow<SeekRequest?> = _seekRequest.asStateFlow()

    private fun emitSeekRequest(trackId: String?, positionMs: Long) {
        _seekRequest.value = SeekRequest(
            seq = ++nextSeekSeq,
            trackId = trackId,
            positionMs = positionMs.coerceAtLeast(0L)
        )
    }

    private val _dspConfig = MutableStateFlow(DspConfig())
    val dspConfig: StateFlow<DspConfig> = _dspConfig.asStateFlow()

    private val _queueBehaviorConfig = MutableStateFlow(QueueBehaviorConfig())
    val queueBehaviorConfig: StateFlow<QueueBehaviorConfig> = _queueBehaviorConfig.asStateFlow()

    private val suppressionReasons = MutableStateFlow<Set<LocalAudioSuppressionReason>>(emptySet())
    private val _isLocalAudioSuppressed = MutableStateFlow(false)
    /** When true (e.g. in Party Jam Guest Controller mode or active remote Cast), local audio output is completely suppressed. */
    val isLocalAudioSuppressed: StateFlow<Boolean> = _isLocalAudioSuppressed.asStateFlow()

    fun isLocalAudioSuppressedFor(reason: LocalAudioSuppressionReason): Boolean =
        reason in suppressionReasons.value

    fun setLocalAudioSuppressionReason(reason: LocalAudioSuppressionReason, active: Boolean) {
        val updated = suppressionReasons.update { current ->
            if (active) current + reason else current - reason
        }
        _isLocalAudioSuppressed.value = suppressionReasons.value.isNotEmpty()
    }

    fun setLocalAudioSuppressed(suppressed: Boolean) {
        setLocalAudioSuppressionReason(LocalAudioSuppressionReason.JAM_GUEST, suppressed)
    }

    private val _activeJamState = MutableStateFlow(JamSessionState())
    val activeJamState: StateFlow<JamSessionState> = _activeJamState.asStateFlow()

    fun updateActiveJamState(state: JamSessionState) {
        _activeJamState.value = state
    }

    /**
     * Loads a list of tracks (e.g., an Album, Playlist, or Artist Best-Of) and starts
     * playback from [startIndex] (or shuffles immediately when [startShuffled] is true).
     */
    fun playTrackList(
        tracks: List<Track>,
        startIndex: Int? = null,
        startShuffled: Boolean = false,
        sourceType: QueueSourceType = QueueSourceType.CUSTOM,
        sourceTitle: String = "",
        addedByUserId: String? = null,
        addedByUserName: String? = null
    ) {
        if (tracks.isEmpty()) return
        val items = tracks.map { track ->
            QueueItem(
                queueItemId = nextQueueItemId(track.id),
                track = track,
                addedByUserId = addedByUserId,
                addedByUserName = addedByUserName
            )
        }
        canonicalQueue = items

        val isPodcastSession = tracks.any { it.isPodcast }
        val effectiveStartShuffled = startShuffled && !isPodcastSession

        if (effectiveStartShuffled) {
            val activeQueue = if (startIndex != null && startIndex > 0 && startIndex < items.size) {
                // When an explicit non-zero track is selected to start a shuffled playlist, anchor it
                val anchor = items[startIndex]
                val others = items.filterIndexed { idx, _ -> idx != startIndex }.shuffled(random)
                listOf(anchor) + others
            } else {
                // Shuffle all tracks so a random track starts first
                items.shuffled(random)
            }
            _state.value = _state.value.copy(
                queue = activeQueue,
                currentIndex = 0,
                isPlaying = true,
                positionMs = 0L,
                shuffleEnabled = true,
                sourceType = sourceType,
                sourceTitle = sourceTitle,
                errorMessage = null
            )
        } else {
            val clampedStart = (startIndex ?: 0).coerceIn(0, items.lastIndex)
            _state.value = _state.value.copy(
                queue = items,
                currentIndex = clampedStart,
                isPlaying = true,
                positionMs = 0L,
                shuffleEnabled = false,
                sourceType = sourceType,
                sourceTitle = sourceTitle,
                errorMessage = null
            )
        }
        notifySessionChanged()
    }

    /**
     * Toggles shuffle while keeping the currently playing track seamlessly anchored.
     */
    fun setShuffleEnabled(enabled: Boolean) {
        val currentSnapshot = _state.value
        if (currentSnapshot.queue.isEmpty() || currentSnapshot.shuffleEnabled == enabled) return
        val currentItem = currentSnapshot.currentItem ?: return

        // Podcast queues must play in canonical sequential order; disallow shuffling
        if (enabled && (currentItem.track.isPodcast || currentSnapshot.queue.any { it.track.isPodcast })) {
            return
        }

        if (enabled) {
            val remaining = canonicalQueue
                .filter { it.queueItemId != currentItem.queueItemId }
                .shuffled(random)
            val newQueue = listOf(currentItem) + remaining
            _state.value = currentSnapshot.copy(
                queue = newQueue,
                currentIndex = 0,
                shuffleEnabled = true
            )
        } else {
            val restoredIndex = canonicalQueue
                .indexOfFirst { it.queueItemId == currentItem.queueItemId }
                .coerceAtLeast(0)
            _state.value = currentSnapshot.copy(
                queue = canonicalQueue,
                currentIndex = restoredIndex,
                shuffleEnabled = false
            )
        }
        notifySessionChanged()
    }

    fun setRepeatMode(mode: RepeatMode) {
        if (_state.value.repeatMode == mode) return
        _state.value = _state.value.copy(repeatMode = mode)
        notifySessionChanged()
    }

    fun cycleRepeatMode(): RepeatMode {
        val nextMode = when (_state.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.REPEAT_ALL
            RepeatMode.REPEAT_ALL -> RepeatMode.REPEAT_ONE
            RepeatMode.REPEAT_ONE -> RepeatMode.OFF
        }
        _state.value = _state.value.copy(repeatMode = nextMode)
        notifySessionChanged()
        return nextMode
    }

    fun skipToNext(respectRepeatOne: Boolean = true): Boolean {
        val s = _state.value
        if (s.queue.isEmpty()) return false
        val result = when {
            respectRepeatOne && s.repeatMode == RepeatMode.REPEAT_ONE -> {
                _state.value = s.copy(positionMs = 0L, isPlaying = true)
                emitSeekRequest(s.currentTrack?.id, 0L)
                true
            }
            s.currentIndex + 1 < s.queue.size -> {
                val nextIndex = s.currentIndex + 1
                val nextTrackId = s.queue[nextIndex].track.id
                _state.value = s.copy(currentIndex = nextIndex, positionMs = 0L, isPlaying = true)
                if (nextTrackId == s.currentTrack?.id) {
                    emitSeekRequest(nextTrackId, 0L)
                }
                true
            }
            s.repeatMode == RepeatMode.REPEAT_ALL -> {
                val nextTrackId = s.queue[0].track.id
                _state.value = s.copy(currentIndex = 0, positionMs = 0L, isPlaying = true)
                if (nextTrackId == s.currentTrack?.id) {
                    emitSeekRequest(nextTrackId, 0L)
                }
                true
            }
            s.repeatMode == RepeatMode.REPEAT_ONE -> {
                _state.value = s.copy(positionMs = 0L, isPlaying = true)
                emitSeekRequest(s.currentTrack?.id, 0L)
                true
            }
            else -> {
                _state.value = s.copy(isPlaying = false)
                false
            }
        }
        notifySessionChanged()
        return result
    }

    fun skipToPrevious(): Boolean {
        val s = _state.value
        if (s.queue.isEmpty()) return false
        if (s.positionMs > 3_000L) {
            _state.value = s.copy(positionMs = 0L)
            emitSeekRequest(s.currentTrack?.id, 0L)
            notifySessionChanged()
            return true
        }
        val result = when {
            s.currentIndex - 1 >= 0 -> {
                val prevIndex = s.currentIndex - 1
                val prevTrackId = s.queue[prevIndex].track.id
                _state.value = s.copy(currentIndex = prevIndex, positionMs = 0L, isPlaying = true)
                if (prevTrackId == s.currentTrack?.id) {
                    emitSeekRequest(prevTrackId, 0L)
                }
                true
            }
            s.repeatMode == RepeatMode.REPEAT_ALL -> {
                val lastIdx = s.queue.lastIndex
                val prevTrackId = s.queue[lastIdx].track.id
                _state.value = s.copy(currentIndex = lastIdx, positionMs = 0L, isPlaying = true)
                if (prevTrackId == s.currentTrack?.id) {
                    emitSeekRequest(prevTrackId, 0L)
                }
                true
            }
            else -> {
                _state.value = s.copy(positionMs = 0L)
                emitSeekRequest(s.currentTrack?.id, 0L)
                true
            }
        }
        notifySessionChanged()
        return result
    }

    fun skipToQueueIndex(index: Int) {
        val s = _state.value
        if (index !in s.queue.indices) return
        _state.value = s.copy(currentIndex = index, positionMs = 0L, isPlaying = true)
        notifySessionChanged()
    }

    fun enqueueTracks(
        tracks: List<Track>,
        playNext: Boolean = false,
        addedByUserId: String? = null,
        addedByUserName: String? = null
    ) {
        if (tracks.isEmpty()) return
        val s = _state.value
        val newItems = tracks.map { track ->
            QueueItem(
                queueItemId = nextQueueItemId(track.id),
                track = track,
                addedByUserId = addedByUserId,
                addedByUserName = addedByUserName
            )
        }

        if (s.queue.isEmpty()) {
            canonicalQueue = canonicalQueue + newItems
            _state.value = s.copy(queue = newItems, currentIndex = 0, isPlaying = true)
            notifySessionChanged()
            return
        }

        if (playNext) {
            val currentItemId = s.currentItem?.queueItemId
            val canonicalIdx = currentItemId?.let { id -> canonicalQueue.indexOfFirst { it.queueItemId == id } } ?: -1
            canonicalQueue = if (canonicalIdx >= 0) {
                canonicalQueue.toMutableList().apply { addAll(canonicalIdx + 1, newItems) }
            } else {
                canonicalQueue + newItems
            }
        } else {
            canonicalQueue = canonicalQueue + newItems
        }

        val updatedQueue = s.queue.toMutableList()
        if (playNext) {
            val insertAt = (s.currentIndex + 1).coerceAtMost(updatedQueue.size)
            updatedQueue.addAll(insertAt, newItems)
        } else {
            updatedQueue.addAll(newItems)
        }
        _state.value = s.copy(queue = updatedQueue)
        notifySessionChanged()
    }

    /**
     * Inserts [tracks] immediately after the current track while keeping the rest of the queue intact.
     * When [autoPlay] is false, playback state (playing or paused) and current position are preserved.
     * When [autoPlay] is true, the newly inserted track begins playing immediately.
     */
    fun enqueueTracksNext(
        tracks: List<Track>,
        autoPlay: Boolean,
        addedByUserId: String? = null,
        addedByUserName: String? = null
    ) {
        if (tracks.isEmpty()) return
        val s = _state.value
        val newItems = tracks.map { track ->
            QueueItem(
                queueItemId = nextQueueItemId(track.id),
                track = track,
                addedByUserId = addedByUserId,
                addedByUserName = addedByUserName
            )
        }

        if (s.queue.isEmpty() || s.currentTrack == null) {
            canonicalQueue = newItems
            _state.value = s.copy(
                queue = newItems,
                currentIndex = 0,
                positionMs = 0L,
                isPlaying = true,
                errorMessage = null
            )
            notifySessionChanged()
            return
        }

        val insertAt = (s.currentIndex + 1).coerceIn(0, s.queue.size)
        val updatedQueue = s.queue.toMutableList().apply {
            addAll(insertAt, newItems)
        }

        val currentItemId = s.currentItem?.queueItemId
        val canonicalIdx = currentItemId?.let { id ->
            canonicalQueue.indexOfFirst { it.queueItemId == id }
        } ?: -1
        canonicalQueue = if (canonicalIdx >= 0) {
            canonicalQueue.toMutableList().apply {
                addAll(canonicalIdx + 1, newItems)
            }
        } else {
            canonicalQueue + newItems
        }

        if (autoPlay) {
            _state.value = s.copy(
                queue = updatedQueue,
                currentIndex = insertAt,
                positionMs = 0L,
                isPlaying = true,
                errorMessage = null
            )
        } else {
            _state.value = s.copy(
                queue = updatedQueue
            )
        }
        notifySessionChanged()
    }

    /**
     * Handles tapping a single track in a list, album, playlist, search, or car browse tree.
     * When Auto-Add to Queue is enabled and entitled while a track is loaded (playing or paused),
     * inserts [tappedTrack] next in the queue instead of replacing the queue.
     */
    fun handleTrackTap(
        tappedTrack: Track,
        fallbackTracks: List<Track>,
        fallbackStartIndex: Int,
        sourceType: QueueSourceType = QueueSourceType.CUSTOM,
        sourceTitle: String = "",
        isAutoAddEntitled: Boolean = SubscriptionManager.shared.hasAccess(ProFeature.AUTO_ADD_TO_QUEUE),
        addedByUserId: String? = null,
        addedByUserName: String? = null
    ): TrackTapOutcome {
        val behavior = _queueBehaviorConfig.value
        val hasLoadedTrack = _state.value.currentTrack != null
        return if (isAutoAddEntitled && behavior.autoAddToQueueEnabled && hasLoadedTrack) {
            enqueueTracksNext(
                tracks = listOf(tappedTrack),
                autoPlay = behavior.autoPlayAddedTrack,
                addedByUserId = addedByUserId,
                addedByUserName = addedByUserName
            )
            if (behavior.autoPlayAddedTrack) {
                TrackTapOutcome.ADDED_NEXT_AND_PLAYED
            } else {
                TrackTapOutcome.ADDED_NEXT_KEPT_PLAYING
            }
        } else {
            val list = fallbackTracks.ifEmpty { listOf(tappedTrack) }
            val clampedIndex = fallbackStartIndex.coerceIn(0, list.lastIndex)
            playTrackList(
                tracks = list,
                startIndex = clampedIndex,
                startShuffled = false,
                sourceType = sourceType,
                sourceTitle = sourceTitle,
                addedByUserId = addedByUserId,
                addedByUserName = addedByUserName
            )
            TrackTapOutcome.REPLACED_QUEUE
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val s = _state.value
        if (fromIndex !in s.queue.indices || toIndex !in s.queue.indices || fromIndex == toIndex) return
        val currentItemId = s.currentItem?.queueItemId
        val mutable = s.queue.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        val newCurrentIdx = mutable.indexOfFirst { it.queueItemId == currentItemId }.coerceAtLeast(0)
        _state.value = s.copy(queue = mutable, currentIndex = newCurrentIdx)
        notifySessionChanged()
    }

    /** Stops playback and empties the queue (e.g. when disconnecting the server). */
    fun clear() {
        canonicalQueue = emptyList()
        _state.value = PlaybackStateSnapshot()
        sessionPersister?.invoke(null)
    }

    fun play(positionMs: Long? = null) {
        val s = _state.value
        val duration = s.currentTrack?.durationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
        val targetPos = positionMs?.coerceIn(0L, duration) ?: s.positionMs
        if (!s.isPlaying || s.errorMessage != null || (positionMs != null && s.positionMs != targetPos)) {
            _state.value = s.copy(
                isPlaying = true,
                positionMs = targetPos,
                errorMessage = null
            )
            notifySessionChanged()
            if (positionMs != null) {
                positionPersister?.invoke(targetPos)
            }
        }
    }

    fun pause(positionMs: Long? = null) {
        val s = _state.value
        val duration = s.currentTrack?.durationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
        val targetPos = positionMs?.coerceIn(0L, duration) ?: s.positionMs
        if (s.isPlaying || (positionMs != null && s.positionMs != targetPos)) {
            _state.value = s.copy(
                isPlaying = false,
                positionMs = targetPos
            )
            notifySessionChanged()
            if (positionMs != null) {
                positionPersister?.invoke(targetPos)
            }
        }
    }

    fun togglePlayPause(positionMs: Long? = null) {
        val s = _state.value
        val currentlyPlaying = s.isPlaying
        val duration = s.currentTrack?.durationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
        val targetPos = positionMs?.coerceIn(0L, duration) ?: s.positionMs
        _state.value = s.copy(
            isPlaying = !currentlyPlaying,
            positionMs = targetPos,
            errorMessage = if (!currentlyPlaying) null else s.errorMessage
        )
        notifySessionChanged()
        if (positionMs != null) {
            positionPersister?.invoke(targetPos)
        }
    }

    fun reportPlaybackError(message: String?) {
        _state.value = _state.value.copy(
            isPlaying = false,
            errorMessage = message
        )
        notifySessionChanged()
    }

    fun clearPlaybackError() {
        if (_state.value.errorMessage != null) {
            _state.value = _state.value.copy(errorMessage = null)
        }
    }

    fun updateTrackFavorite(trackId: String, isFavorite: Boolean) {
        val s = _state.value
        val updatedQueue = s.queue.map { item ->
            if (item.track.id == trackId) {
                item.copy(track = item.track.copy(isFavorite = isFavorite))
            } else {
                item
            }
        }
        canonicalQueue = canonicalQueue.map { item ->
            if (item.track.id == trackId) {
                item.copy(track = item.track.copy(isFavorite = isFavorite))
            } else {
                item
            }
        }
        _state.value = s.copy(queue = updatedQueue)
        notifySessionChanged()
    }

    fun seekTo(positionMs: Long) {
        val current = _state.value
        val duration = current.currentTrack?.durationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
        val targetPos = positionMs.coerceIn(0L, duration)
        _state.value = current.copy(positionMs = targetPos)
        emitSeekRequest(current.currentTrack?.id, targetPos)
        notifySessionChanged()
        positionPersister?.invoke(targetPos)
    }

    fun updatePlaybackPosition(positionMs: Long) {
        val s = _state.value
        val duration = s.currentTrack?.durationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
        val clamped = positionMs.coerceIn(0L, duration)
        if (s.positionMs != clamped) {
            _state.value = s.copy(positionMs = clamped)
            positionPersister?.invoke(clamped)
        }
    }

    fun applyRemoteSnapshot(snapshot: PlaybackStateSnapshot) {
        _state.value = snapshot
        notifySessionChanged()
    }

    /**
     * Synchronizes remote speaker (e.g. Google Cast) state back into the queue without emitting a [seekRequest]
     * feedback loop. Only persists the full session when track selection or play/pause changes.
     */
    fun syncRemotePlaybackState(
        queueItemId: String?,
        trackId: String?,
        positionMs: Long,
        isPlaying: Boolean
    ) {
        val s = _state.value
        if (s.queue.isEmpty()) return

        var targetIndex = if (!queueItemId.isNullOrBlank()) {
            s.queue.indexOfFirst { it.queueItemId == queueItemId }
        } else {
            -1
        }
        if (targetIndex < 0 && !trackId.isNullOrBlank()) {
            targetIndex = if (s.currentTrack?.id == trackId) {
                s.currentIndex
            } else {
                s.queue.indexOfFirst { it.track.id == trackId }
            }
        }
        if (targetIndex < 0) {
            targetIndex = s.currentIndex
        }

        val targetTrack = s.queue.getOrNull(targetIndex)?.track
        val duration = targetTrack?.durationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
        val clampedPos = positionMs.coerceIn(0L, duration)

        val trackOrPlayChanged = targetIndex != s.currentIndex || s.isPlaying != isPlaying
        val posChanged = s.positionMs != clampedPos
        if (!trackOrPlayChanged && !posChanged) return

        _state.value = s.copy(
            currentIndex = targetIndex,
            positionMs = clampedPos,
            isPlaying = isPlaying,
            errorMessage = if (isPlaying) null else s.errorMessage
        )
        if (trackOrPlayChanged) {
            notifySessionChanged()
        } else {
            positionPersister?.invoke(clampedPos)
        }
    }

    private var sessionPersister: ((SavedPlaybackSession?) -> Unit)? = null
    private var positionPersister: ((Long) -> Unit)? = null

    fun registerSessionPersister(
        sessionPersister: (SavedPlaybackSession?) -> Unit,
        positionPersister: (Long) -> Unit,
        loadInitial: () -> SavedPlaybackSession?
    ) {
        this.sessionPersister = sessionPersister
        this.positionPersister = positionPersister
        // Only restore persisted session on cold start when no live queue exists in memory.
        if (_state.value.queue.isEmpty()) {
            loadInitial()?.let { loaded ->
                restoreSession(loaded)
            }
        }
    }

    fun restoreSession(saved: SavedPlaybackSession) {
        if (saved.snapshot.queue.isEmpty()) return
        canonicalQueue = saved.canonicalQueue.ifEmpty { saved.snapshot.queue }
        val validIndex = saved.snapshot.currentIndex.coerceIn(0, saved.snapshot.queue.lastIndex)
        val curTrack = saved.snapshot.queue.getOrNull(validIndex)?.track
        val dur = curTrack?.durationMs?.takeIf { it > 0L } ?: Long.MAX_VALUE
        val safePos = if (dur != Long.MAX_VALUE && saved.snapshot.positionMs >= dur - 2000L) 0L else saved.snapshot.positionMs.coerceIn(0L, dur)
        _state.value = saved.snapshot.copy(
            currentIndex = validIndex,
            positionMs = safePos,
            isPlaying = saved.wasPlaying,
            errorMessage = null
        )
    }

    private fun notifySessionChanged() {
        val s = _state.value
        if (s.queue.isEmpty()) {
            sessionPersister?.invoke(null)
        } else {
            sessionPersister?.invoke(
                SavedPlaybackSession(
                    snapshot = s,
                    canonicalQueue = canonicalQueue,
                    wasPlaying = s.isPlaying
                )
            )
        }
    }

    private var dspPersister: ((DspConfig) -> Unit)? = null
    private var queueBehaviorPersister: ((QueueBehaviorConfig) -> Unit)? = null
    private var hasLoadedInitialDsp = false
    private var hasLoadedInitialQueueBehavior = false

    fun registerDspPersister(
        persister: (DspConfig) -> Unit,
        loadInitial: () -> DspConfig?
    ) {
        this.dspPersister = persister
        if (!hasLoadedInitialDsp) {
            hasLoadedInitialDsp = true
            loadInitial()?.let { loaded ->
                _dspConfig.value = loaded
            }
        }
    }

    fun updateDspConfig(config: DspConfig) {
        _dspConfig.value = config
        dspPersister?.invoke(config)
    }

    fun registerQueueBehaviorPersister(
        persister: (QueueBehaviorConfig) -> Unit,
        loadInitial: () -> QueueBehaviorConfig?
    ) {
        this.queueBehaviorPersister = persister
        if (!hasLoadedInitialQueueBehavior) {
            hasLoadedInitialQueueBehavior = true
            loadInitial()?.let { loaded ->
                _queueBehaviorConfig.value = loaded
            }
        }
    }

    fun updateQueueBehaviorConfig(config: QueueBehaviorConfig) {
        _queueBehaviorConfig.value = config
        queueBehaviorPersister?.invoke(config)
    }

    fun effectiveCrossfadeDurationSeconds(
        isEntitled: Boolean = SubscriptionManager.shared.hasAccess(ProFeature.SMART_CROSSFADE)
    ): Int {
        if (!isEntitled) return 0
        return _dspConfig.value.crossfadeDurationSeconds.coerceIn(0, 12)
    }

    fun peekNextQueueItemForCrossfade(): QueueItem? {
        val s = _state.value
        if (s.queue.isEmpty()) return null
        return when {
            s.repeatMode == RepeatMode.REPEAT_ONE -> null
            s.currentIndex + 1 < s.queue.size -> s.queue[s.currentIndex + 1]
            s.repeatMode == RepeatMode.REPEAT_ALL && s.queue.size > 1 -> s.queue.first()
            else -> null
        }
    }

    fun peekNextTrackForCrossfade(): Track? = peekNextQueueItemForCrossfade()?.track

    /**
     * Computes the linear amplitude multiplier ($10^{\text{gainDb} / 20}$) for ReplayGain
     * with peak clipping protection. Returns 1.0f when [isEntitled] is false.
     */
    fun computeCurrentReplayGainLinearScale(
        isEntitled: Boolean = SubscriptionManager.shared.hasAccess(ProFeature.REPLAY_GAIN)
    ): Float {
        if (!isEntitled) return 1.0f
        val track = _state.value.currentTrack ?: return 1.0f
        val dsp = _dspConfig.value
        val effectiveMode = if (
            dsp.replayGainMode == ReplayGainMode.ALBUM ||
            (_state.value.sourceType == QueueSourceType.ALBUM && !_state.value.shuffleEnabled && dsp.replayGainMode != ReplayGainMode.OFF)
        ) {
            ReplayGainMode.ALBUM
        } else {
            dsp.replayGainMode
        }
        val gainDb = track.replayGain.resolveGainDb(effectiveMode, dsp.replayGainPreAmpDb)
        if (gainDb == 0f) return 1.0f
        val linear = 10.0.pow(gainDb.toDouble() / 20.0).toFloat()
        val peak = track.replayGain.trackPeak ?: track.replayGain.albumPeak ?: 1.0f
        return if (peak > 0f && linear * peak > 1.0f) {
            (1.0f / peak).coerceIn(0.1f, 2.0f)
        } else {
            linear.coerceIn(0.1f, 2.0f)
        }
    }
}
