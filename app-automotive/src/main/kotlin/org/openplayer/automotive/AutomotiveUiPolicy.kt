package org.openplayer.automotive

import org.openplayer.core.provider.ServerConnectionConfig

/**
 * Policy governing UI delegation on Android Automotive OS (AAOS).
 *
 * Per Google Play AAOS media app quality guidelines (Parked Experiences), all media browsing and
 * playback must be rendered exclusively by the system OEM Media Center (or Car App Library templates),
 * while custom activities are restricted strictly to setup, settings, and log-in.
 */
object AutomotiveUiPolicy {

    /**
     * Custom player UI inside an AAOS Activity is disabled for Play Store compliance.
     */
    fun isEligibleUser(config: ServerConnectionConfig): Boolean = false

    /**
     * Always returns false so AAOS routes all browsing and playback to the system Media Center.
     */
    fun shouldUseCustomUi(config: ServerConnectionConfig?): Boolean = false
}
