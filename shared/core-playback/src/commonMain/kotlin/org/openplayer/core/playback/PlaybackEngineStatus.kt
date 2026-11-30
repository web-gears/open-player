package org.openplayer.core.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.Volatile

/** Live engine status the UI and system integration can observe. */
data class PlaybackEngineState(
    val trackId: String? = null,
    val isPreparing: Boolean = false,
    val isPrepared: Boolean = false,
    val errorMessage: String? = null
)

/** Process-wide bridge exposing the active audio playback engine status. */
object PlaybackEngineStatus {
    private val _state = MutableStateFlow(PlaybackEngineState())
    val state: StateFlow<PlaybackEngineState> = _state.asStateFlow()

    @Volatile
    var positionProvider: (() -> Long)? = null

    /** Current playback position of the unified player, or null when no engine is running. */
    fun currentPositionMs(): Long? = positionProvider?.invoke()

    val retryTick = MutableStateFlow(0)

    /** Asks the engine to reload the current track (e.g. after a stream error). */
    fun retry() {
        retryTick.value = retryTick.value + 1
    }

    fun clearError() {
        _state.value = _state.value.copy(errorMessage = null)
    }

    fun update(transform: (PlaybackEngineState) -> PlaybackEngineState) {
        _state.value = transform(_state.value)
    }
}
