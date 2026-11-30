package org.openplayer.core.model

import kotlinx.serialization.Serializable

/**
 * Defines a participant's role in a Car Party / Home Party Jam.
 * In Party Mode, ONLY [HOST_SPEAKER] outputs audio locally; [GUEST_CONTROLLER] devices
 * act as live synchronized queue & playback controllers.
 */
@Serializable
enum class JamRole {
    NONE,
    HOST_SPEAKER,
    GUEST_CONTROLLER
}

@Serializable
data class JamPermissions(
    val guestsCanAddTracks: Boolean = true,
    val guestsCanReorderQueue: Boolean = true,
    val guestsCanSkipAndPause: Boolean = true
)

@Serializable
data class JamParticipant(
    val userId: String,
    val userName: String,
    val deviceName: String,
    val isHost: Boolean,
    val joinedAtEpochMs: Long
)

/**
 * Compact QR payload encoded into `openplayer://jam?...` so passengers in a car
 * or friends at a party can scan and join immediately using their own server login.
 */
@Serializable
data class JamQrPayload(
    val version: Int = 1,
    val providerType: ServerType = ServerType.JELLYFIN,
    val serverUrl: String = "",
    val serverId: String = "",
    val jamGroupId: String = "car-jam-group",
    val hostSessionId: String = "car-host-session",
    val hostUserName: String = "Car Host",
    val hostDeviceName: String = "Car Cockpit",
    val permissions: JamPermissions = JamPermissions(),
    val hostUserId: String = "",
    val relayToken: String = "",
    val hostDeviceId: String = ""
)

@Serializable
data class JamSessionState(
    val isActive: Boolean = false,
    val role: JamRole = JamRole.NONE,
    val jamGroupId: String? = null,
    val hostSessionId: String? = null,
    val hostDisplayName: String = "",
    val serverType: ServerType = ServerType.JELLYFIN,
    val participants: List<JamParticipant> = emptyList(),
    val permissions: JamPermissions = JamPermissions(),
    val qrDeepLinkUri: String? = null,
    val playbackSnapshot: PlaybackStateSnapshot = PlaybackStateSnapshot(),
    val hostUserId: String? = null,
    val relayToken: String? = null,
    val hostDeviceId: String? = null
) {
    /**
     * Number of connected guests (excluding the host device).
     */
    val guestCount: Int
        get() = participants.count { !it.isHost }

    val guests: List<JamParticipant>
        get() = participants.filter { !it.isHost }

    /**
     * True when this device should output physical audio through its speakers / car system.
     * False when acting as a Guest Controller in Car/Party mode.
     */
    val shouldOutputAudioLocally: Boolean
        get() = !isActive || role == JamRole.HOST_SPEAKER
}
