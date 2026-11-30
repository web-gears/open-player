package org.openplayer.automotive

import android.content.Intent
import org.openplayer.core.model.ServerType
import org.openplayer.core.provider.DemoMusicProvider
import org.openplayer.core.provider.ServerConnectionConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class AutomotiveUiPolicyTest {

    private fun createConfig(
        baseUrl: String,
        username: String,
        preferCustomUi: Boolean = false
    ): ServerConnectionConfig {
        return ServerConnectionConfig(
            serverId = "srv-test",
            serverName = "Test Server",
            baseUrl = baseUrl,
            providerType = ServerType.JELLYFIN,
            userId = "usr-123",
            username = username,
            accessToken = "token-xyz",
            preferCustomUi = preferCustomUi
        )
    }

    @Test
    fun testCustomUiAlwaysDisabledForMediaCenterCompliance() {
        val configCustom = createConfig(
            baseUrl = "https://jf.example.com:8096/",
            username = "admin",
            preferCustomUi = true
        )
        val configOther = createConfig(
            baseUrl = "https://demo.jellyfin.org",
            username = "admin",
            preferCustomUi = true
        )
        val demoConfig = DemoMusicProvider.demoServerConfig

        assertFalse(AutomotiveUiPolicy.isEligibleUser(configCustom))
        assertFalse(AutomotiveUiPolicy.shouldUseCustomUi(configCustom))
        assertFalse(AutomotiveUiPolicy.isEligibleUser(configOther))
        assertFalse(AutomotiveUiPolicy.shouldUseCustomUi(configOther))
        assertFalse(AutomotiveUiPolicy.isEligibleUser(demoConfig))
        assertFalse(AutomotiveUiPolicy.shouldUseCustomUi(demoConfig))
        assertFalse(demoConfig.preferCustomUi)
        assertFalse(AutomotiveUiPolicy.shouldUseCustomUi(null))
    }

    @Test
    fun testResolveAutomotiveLaunchModeRoutesOnlySetupOrSettings() {
        assertEquals(
            AutomotiveLaunchMode.SETUP,
            resolveAutomotiveLaunchMode(
                action = Intent.ACTION_APPLICATION_PREFERENCES,
                dataString = null,
                openSetupExtra = false,
                isConfigured = false
            )
        )
        assertEquals(
            AutomotiveLaunchMode.SETUP,
            resolveAutomotiveLaunchMode(
                action = Intent.ACTION_APPLICATION_PREFERENCES,
                dataString = null,
                openSetupExtra = true,
                isConfigured = true
            )
        )
        assertEquals(
            AutomotiveLaunchMode.SETTINGS,
            resolveAutomotiveLaunchMode(
                action = Intent.ACTION_APPLICATION_PREFERENCES,
                dataString = null,
                openSetupExtra = false,
                isConfigured = true
            )
        )
        assertEquals(
            AutomotiveLaunchMode.SETTINGS_PARTY_JAM,
            resolveAutomotiveLaunchMode(
                action = Intent.ACTION_VIEW,
                dataString = "openplayer://jam?host=1",
                openSetupExtra = false,
                isConfigured = true
            )
        )
    }
}
