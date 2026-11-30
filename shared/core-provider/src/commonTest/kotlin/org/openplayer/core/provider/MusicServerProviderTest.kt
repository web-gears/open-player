package org.openplayer.core.provider

import org.openplayer.core.model.ServerType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MusicServerProviderTest {

    @Test
    fun testNormalizeServerUrl_defaultsToHttpsWhenNoProtocol() {
        assertEquals("https://music.example.com", normalizeServerUrl("music.example.com"))
        assertEquals("https://music.example.com:8096", normalizeServerUrl("music.example.com:8096"))
        assertEquals("https://192.168.1.100:8096", normalizeServerUrl("192.168.1.100:8096"))
    }

    @Test
    fun testNormalizeServerUrl_preservesExplicitProtocols() {
        assertEquals("http://192.168.1.100:8096", normalizeServerUrl("http://192.168.1.100:8096"))
        assertEquals("https://music.example.com", normalizeServerUrl("https://music.example.com"))
        assertEquals("http://myserver:8096", normalizeServerUrl("http://myserver:8096"))
        assertEquals("HTTP://MYSERVER:8096", normalizeServerUrl("HTTP://MYSERVER:8096"))
        assertEquals("HTTPS://MYSERVER:8096", normalizeServerUrl("HTTPS://MYSERVER:8096"))
    }

    @Test
    fun testNormalizeServerUrl_trimsWhitespaceAndTrailingSlashes() {
        assertEquals("https://music.example.com", normalizeServerUrl("   music.example.com/  "))
        assertEquals("http://192.168.1.100:8096", normalizeServerUrl("  http://192.168.1.100:8096/  "))
        assertEquals("https://music.example.com/api", normalizeServerUrl("music.example.com/api/"))
    }

    @Test
    fun testNormalizeServerUrl_emptyOrBlank() {
        assertEquals("", normalizeServerUrl(""))
        assertEquals("", normalizeServerUrl("   "))
        assertEquals("", normalizeServerUrl("https://"))
        assertEquals("", normalizeServerUrl("http://"))
        assertEquals("", normalizeServerUrl("https:///"))
        assertEquals("", normalizeServerUrl("HTTPS://  "))
    }

    @Test
    fun testIsDifferentServerFromDetectsServerAndUserSwitches() {
        val demo = DemoMusicProvider.demoServerConfig
        val serverAUser1 = ServerConnectionConfig(
            serverId = "srv-a",
            serverName = "Home Jellyfin",
            baseUrl = "https://music.example.com/",
            providerType = ServerType.JELLYFIN,
            userId = "user-1",
            username = "alice",
            accessToken = "token-old"
        )
        val serverAUser1Refreshed = serverAUser1.copy(
            baseUrl = "HTTPS://music.example.com",
            accessToken = "token-new"
        )
        val serverAUser2 = serverAUser1.copy(userId = "user-2", username = "bob")
        val serverB = serverAUser1.copy(serverId = "srv-b", baseUrl = "https://other.example.com")

        assertTrue(demo.isDifferentServerFrom(serverAUser1))
        assertTrue(serverAUser1.isDifferentServerFrom(serverB))
        assertTrue(serverAUser1.isDifferentServerFrom(serverAUser2))
        assertTrue(serverAUser1.isDifferentServerFrom(null))
        assertFalse(serverAUser1.isDifferentServerFrom(serverAUser1Refreshed))
    }

    @Test
    fun testSupportsPartyJamOnlyForJellyfin() {
        val jellyfinConfig = ServerConnectionConfig(
            serverId = "jf-1",
            serverName = "Home Jellyfin",
            baseUrl = "https://jf.example.com",
            providerType = ServerType.JELLYFIN,
            userId = "u1",
            username = "alice",
            accessToken = "tok"
        )
        val navidromeConfig = jellyfinConfig.copy(
            serverId = "nd-1",
            serverName = "Navidrome",
            baseUrl = "https://nd.example.com",
            providerType = ServerType.NAVIDROME
        )

        assertTrue(jellyfinConfig.supportsPartyJam)
        assertTrue(DemoMusicProvider.supportsPartyJam)
        assertTrue(DemoMusicProvider.demoServerConfig.supportsPartyJam)
        assertFalse(navidromeConfig.supportsPartyJam)
    }

    @Test
    fun testCleartextPublicHttpWarningGuardAllowsLanAndFlagsPublicHttp() {
        assertFalse(isInsecurePublicHttpUrl("https://jf.example.com"))
        assertFalse(isInsecurePublicHttpUrl("music.example.com"))
        assertFalse(isInsecurePublicHttpUrl("http://192.168.1.50:8096"))
        assertFalse(isInsecurePublicHttpUrl("http://10.0.0.12:4533"))
        assertFalse(isInsecurePublicHttpUrl("http://172.16.5.2:8096"))
        assertFalse(isInsecurePublicHttpUrl("http://100.80.12.34:8096"))
        assertFalse(isInsecurePublicHttpUrl("http://nas.local:8096"))
        assertFalse(isInsecurePublicHttpUrl("http://jellyfin:8096"))
        assertFalse(isInsecurePublicHttpUrl("http://localhost:8096"))

        assertTrue(isInsecurePublicHttpUrl("http://music.example.com"))
        assertTrue(isInsecurePublicHttpUrl("http://music.example.com:8096"))
        assertTrue(isInsecurePublicHttpUrl("HTTP://203.0.113.10:8096"))
    }
}
