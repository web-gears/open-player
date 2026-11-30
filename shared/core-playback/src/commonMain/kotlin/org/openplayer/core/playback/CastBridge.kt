package org.openplayer.core.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.Volatile

enum class CastDeviceType {
    CHROMECAST_SPEAKER,
    CHROMECAST_GROUP,
    CHROMECAST_TV,
    AIRPLAY,
    GENERIC
}

enum class CastConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    DISCONNECTING
}

data class CastDevice(
    val id: String,
    val name: String,
    val description: String = "",
    val type: CastDeviceType = CastDeviceType.CHROMECAST_SPEAKER,
    val isSelected: Boolean = false
)

data class CastPlaybackState(
    val isSupported: Boolean = false,
    val usesNativePicker: Boolean = false,
    val connectionState: CastConnectionState = CastConnectionState.DISCONNECTED,
    val availableDevices: List<CastDevice> = emptyList(),
    val activeDevice: CastDevice? = null,
    val volume: Float = 0.5f,
    val isMuted: Boolean = false,
    val isBuffering: Boolean = false,
    val errorMessage: String? = null
) {
    val isConnected: Boolean
        get() = connectionState == CastConnectionState.CONNECTED && activeDevice != null

    val isConnecting: Boolean
        get() = connectionState == CastConnectionState.CONNECTING
}

/**
 * Platform-specific controller (Android Google Cast / iOS AirPlay) backing [CastBridge].
 */
interface CastControllerDelegate {
    fun refreshDevices()
    fun setDiscoveryActive(active: Boolean)
    fun selectDevice(deviceId: String)
    fun disconnect(transferToLocal: Boolean)
    fun setVolume(volume: Float)
    fun setMuted(muted: Boolean)
    fun clearError()
}

/**
 * Dependency-free KMP bridge exposing nearby speaker casting state and commands to shared UI and services.
 */
object CastBridge {
    private val _state = MutableStateFlow(CastPlaybackState())
    val state: StateFlow<CastPlaybackState> = _state.asStateFlow()

    @Volatile
    private var delegate: CastControllerDelegate? = null

    fun registerDelegate(delegate: CastControllerDelegate) {
        this.delegate = delegate
    }

    fun unregisterDelegate(delegate: CastControllerDelegate) {
        if (this.delegate === delegate) {
            this.delegate = null
        }
    }

    fun updateState(transform: (CastPlaybackState) -> CastPlaybackState) {
        _state.value = transform(_state.value)
    }

    fun refreshDevices() {
        delegate?.refreshDevices()
    }

    fun setDiscoveryActive(active: Boolean) {
        delegate?.setDiscoveryActive(active)
    }

    fun selectDevice(deviceId: String) {
        delegate?.selectDevice(deviceId)
    }

    fun disconnect(transferToLocal: Boolean = true) {
        delegate?.disconnect(transferToLocal)
    }

    fun setVolume(volume: Float) {
        delegate?.setVolume(volume.coerceIn(0f, 1f))
    }

    fun setMuted(muted: Boolean) {
        delegate?.setMuted(muted)
    }

    fun clearError() {
        _state.value = _state.value.copy(errorMessage = null)
        delegate?.clearError()
    }
}
