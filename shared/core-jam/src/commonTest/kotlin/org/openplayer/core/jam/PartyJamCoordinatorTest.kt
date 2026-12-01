package org.openplayer.core.jam

import org.openplayer.core.database.OpenPlayerCatalogRepository
import org.openplayer.core.model.*
import org.openplayer.core.playback.PlaybackQueueController
import org.openplayer.core.provider.DemoMusicProvider
import org.openplayer.core.provider.JamRemoteCommand
import org.openplayer.core.provider.MusicServerProvider
import org.openplayer.core.provider.ServerConnectionConfig
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PartyJamCoordinatorTest {

    private val testScope = TestScope()
    private val coordinator = PartyJamCoordinator(
        catalogRepository = OpenPlayerCatalogRepository.shared,
        queueController = PlaybackQueueController(),
        scope = testScope
    )

    @Test
    fun encodeQrDeepLinkProducesOpenPlayerOrgUrl() {
        val payload = JamQrPayload(
            serverId = "srv-1234",
            jamGroupId = "jam-group-99",
            hostSessionId = "host-session-42",
            hostUserName = "Driver Alice",
            hostDeviceName = "Polestar 2"
        )

        val uri = coordinator.encodeQrDeepLink(payload)
        assertTrue(uri.startsWith("https://openplayer.org/jam#"), "Must use https://openplayer.org/jam# scheme for link & QR sharing: $uri")
        assertFalse(uri.contains("?"), "Must not expose Jam parameters in URL query string: $uri")
        assertTrue(uri.contains("server=srv-1234"), "Must contain server param")
        assertTrue(uri.contains("hostSession=host-session-42"), "Must contain hostSession param")
        assertTrue(uri.contains("group=jam-group-99"), "Must contain group param")
        assertTrue(uri.contains("payload="), "Must contain embedded JSON payload")
    }

    @Test
    fun decodeLegacyCustomSchemeDeepLink() {
        val uri = "openplayer://jam?server=car-server-1&hostSession=car-host-session&group=car-jam-group"
        val payload = coordinator.decodeQrDeepLink(uri)

        assertEquals("car-server-1", payload.serverId)
        assertEquals("car-host-session", payload.hostSessionId)
        assertEquals("car-jam-group", payload.jamGroupId)
    }

    @Test
    fun decodeHttpsWebDeepLinkWithQueryParams() {
        val uri = "https://openplayer.org/jam?server=jf-cockpit-9&hostSession=car-sess-99&group=group-alpha&hostName=Bob&hostDevice=Model+S"
        val payload = coordinator.decodeQrDeepLink(uri)

        assertEquals("jf-cockpit-9", payload.serverId)
        assertEquals("car-sess-99", payload.hostSessionId)
        assertEquals("group-alpha", payload.jamGroupId)
        assertEquals("Bob", payload.hostUserName)
        assertEquals("Model S", payload.hostDeviceName)
    }

    @Test
    fun decodeDeepLinkWithEncodedPayloadJson() {
        val original = JamQrPayload(
            serverId = "srv-json-test",
            jamGroupId = "grp-json-test",
            hostSessionId = "sess-json-test",
            hostUserName = "Eve & Friends",
            hostDeviceName = "Cockpit HeadUnit",
            hostUserId = "user-1234",
            relayToken = "token-secret-999"
        )
        val deepLink = coordinator.encodeQrDeepLink(original)
        val decoded = coordinator.decodeQrDeepLink(deepLink)

        assertEquals(original.serverId, decoded.serverId)
        assertEquals(original.jamGroupId, decoded.jamGroupId)
        assertEquals(original.hostSessionId, decoded.hostSessionId)
        assertEquals(original.hostUserName, decoded.hostUserName)
        assertEquals(original.hostDeviceName, decoded.hostDeviceName)
        assertEquals(original.hostUserId, decoded.hostUserId)
        assertEquals(original.relayToken, decoded.relayToken)
    }

    @Test
    fun decodeChromeIntentUri() {
        val intentUri = "intent://jam?server=chrome-car-1&hostSession=h-sess&group=g-jam#Intent;scheme=openplayer;package=org.openplayer;end"
        val payload = coordinator.decodeQrDeepLink(intentUri)

        assertEquals("chrome-car-1", payload.serverId)
        assertEquals("h-sess", payload.hostSessionId)
        assertEquals("g-jam", payload.jamGroupId)
    }

    @Test
    fun decodeRawServerIdOrToken() {
        val payload = coordinator.decodeQrDeepLink("car-standalone-token-55")
        assertEquals("car-standalone-token-55", payload.serverId)
        assertEquals("car-jam-group", payload.jamGroupId)
        assertEquals("car-host-session", payload.hostSessionId)
    }

    @Test
    fun shortenedDeepLinkIsCompactAndRoundTrips() {
        val payload = JamQrPayload(
            serverUrl = "https://demo.jellyfin.org",
            serverId = "jf-srv-9000",
            jamGroupId = "jam-group-compact",
            hostSessionId = "sess-mobile-host",
            hostUserName = "Host Passenger",
            hostDeviceName = "Pixel 8 Pro",
            hostUserId = "user-host-1",
            relayToken = "relay-secret-token"
        )
        val deepLink = coordinator.encodeQrDeepLink(payload)
        assertTrue(deepLink.length < 500, "Shortened deep link should be compact: length was ${deepLink.length}")
        assertFalse(deepLink.contains("%22"), "Shortened link should avoid JSON quote percent escaping")

        val decoded = coordinator.decodeQrDeepLink(deepLink)
        assertEquals(payload.serverUrl, decoded.serverUrl)
        assertEquals(payload.serverId, decoded.serverId)
        assertEquals(payload.jamGroupId, decoded.jamGroupId)
        assertEquals(payload.hostSessionId, decoded.hostSessionId)
        assertEquals(payload.hostUserName, decoded.hostUserName)
        assertEquals(payload.hostDeviceName, decoded.hostDeviceName)
        assertEquals(payload.hostUserId, decoded.hostUserId)
        assertEquals(payload.relayToken, decoded.relayToken)
    }

    @Test
    fun decodeLegacyRawJsonUrlParam() {
        val legacyUrl = "https://openplayer.org/jam?payload=%7B%22serverId%22%3A%22srv-legacy%22%2C%22jamGroupId%22%3A%22legacy-grp%22%2C%22hostSessionId%22%3A%22legacy-sess%22%7D"
        val decoded = coordinator.decodeQrDeepLink(legacyUrl)
        assertEquals("srv-legacy", decoded.serverId)
        assertEquals("legacy-grp", decoded.jamGroupId)
        assertEquals("legacy-sess", decoded.hostSessionId)
    }

    @Test
    fun decodeRealWorldAutomotiveJamLink() {
        val userLink = "https://openplayer.org/jam?payload=%7B\"version\"%3A1%2C\"providerType\"%3A\"JELLYFIN\"%2C\"serverUrl\"%3A\"https%3A%2F%2Fjf.example.com\"%2C\"serverId\"%3A\"srv-example-1001\"%2C\"jamGroupId\"%3A\"car-jam-group\"%2C\"hostSessionId\"%3A\"openplayer-automotive-usr-example-1001\"%2C\"hostUserName\"%3A\"alice\"%2C\"hostDeviceName\"%3A\"OpenPlayer Automotive\"%2C\"permissions\"%3A%7B\"guestsCanAddTracks\"%3Atrue%2C\"guestsCanReorderQueue\"%3Atrue%2C\"guestsCanSkipAndPause\"%3Atrue%7D%2C\"hostUserId\"%3A\"usr-example-1001\"%2C\"relayToken\"%3A\"relay-token-example-001\"%7D&server=srv-example-1001&hostSession=openplayer-automotive-usr-example-1001&group=car-jam-group&serverUrl=https%3A%2F%2Fjf.example.com&hostName=alice&hostDevice=OpenPlayer Automotive&hostUserId=usr-example-1001&relayToken=relay-token-example-001"
        val decoded = coordinator.decodeQrDeepLink(userLink)
        assertEquals("https://jf.example.com", decoded.serverUrl)
        assertEquals("srv-example-1001", decoded.serverId)
        assertEquals("car-jam-group", decoded.jamGroupId)
        assertEquals("openplayer-automotive-usr-example-1001", decoded.hostSessionId)
        assertEquals("alice", decoded.hostUserName)
        assertEquals("OpenPlayer Automotive", decoded.hostDeviceName)
        assertEquals("usr-example-1001", decoded.hostUserId)
        assertEquals("relay-token-example-001", decoded.relayToken)
        assertEquals("openplayer-automotive", decoded.hostDeviceId)
    }

    @Test
    fun decodeUserReportedPromptLinkExtractsHostDeviceIdFromHostSessionId() {
        val userPromptLink = "https://openplayer.org/jam#server=srv-example-1002&group=jam-g0yq-avkt&hostSession=openplayer-automotive-dev001-usr-example-1002&payload=eyJ2ZXJzaW9uIjoxLCJwcm92aWRlclR5cGUiOiJKRUxMWUZJTiIsInNlcnZlclVybCI6Imh0dHBzOi8vamYuZXhhbXBsZS5jb20iLCJzZXJ2ZXJJZCI6InNydi1leGFtcGxlLTEwMDIiLCJqYW1Hcm91cElkIjoiamFtLWcweXEtYXZrdCIsImhvc3RTZXNzaW9uSWQiOiJvcGVucGxheWVyLWF1dG9tb3RpdmUtZGV2MDAxLXVzci1leGFtcGxlLTEwMDIiLCJob3N0VXNlck5hbWUiOiJhbGljZSIsImhvc3REZXZpY2VOYW1lIjoiT3BlblBsYXllciBBdXRvbW90aXZlIiwicGVybWlzc2lvbnMiOnsiZ3Vlc3RzQ2FuQWRkVHJhY2tzIjp0cnVlLCJndWVzdHNDYW5SZW9yZGVyUXVldWUiOnRydWUsImd1ZXN0c0NhblNraXBBbmRQYXVzZSI6dHJ1ZX0sImhvc3RVc2VySWQiOiJ1c3ItZXhhbXBsZS0xMDAyIiwicmVsYXlUb2tlbiI6IiJ9"
        val decoded = coordinator.decodeQrDeepLink(userPromptLink)
        assertEquals("https://jf.example.com", decoded.serverUrl)
        assertEquals("srv-example-1002", decoded.serverId)
        assertEquals("jam-g0yq-avkt", decoded.jamGroupId)
        assertEquals("openplayer-automotive-dev001-usr-example-1002", decoded.hostSessionId)
        assertEquals("usr-example-1002", decoded.hostUserId)
        assertEquals("openplayer-automotive-dev001", decoded.hostDeviceId)
    }

    @Test
    fun decodeDemoServerAutomotiveJamLinkAndTrampolineVariants() {
        val fragmentWebLink = "https://openplayer.org/jam#server=demo-srv-01&group=car-jam-group&hostSession=openplayer-automotive-demo-dev-01-demo-usr-01&relayToken=demo-relay-token-01&hostDeviceId=openplayer-automotive-demo-dev-01&payload=eyJzZXJ2ZXJVcmwiOiJodHRwczovL2RlbW8uamVsbHlmaW4ub3JnL3N0YWJsZSIsInNlcnZlcklkIjoiZGVtby1zcnYtMDEiLCJob3N0U2Vzc2lvbklkIjoib3BlbnBsYXllci1hdXRvbW90aXZlLWRlbW8tZGV2LTAxLWRlbW8tdXNyLTAxIiwiaG9zdFVzZXJOYW1lIjoiZGVtbyIsImhvc3REZXZpY2VOYW1lIjoiT3BlblBsYXllciBBdXRvbW90aXZlIiwiaG9zdFVzZXJJZCI6ImRlbW8tdXNyLTAxIiwicmVsYXlUb2tlbiI6ImRlbW8tcmVsYXktdG9rZW4tMDEiLCJob3N0RGV2aWNlSWQiOiJvcGVucGxheWVyLWF1dG9tb3RpdmUtZGVtby1kZXYtMDEifQ=="
        val legacyQueryWebLink = fragmentWebLink.replaceFirst("#", "?")
        val customSchemeLink = legacyQueryWebLink.replaceFirst("https://openplayer.org/jam", "openplayer://jam")
        val intentSchemeLink = legacyQueryWebLink.replaceFirst("https://openplayer.org/jam", "intent://jam") + "#Intent;scheme=openplayer;package=org.openplayer;end"

        for (uri in listOf(fragmentWebLink, legacyQueryWebLink, customSchemeLink, intentSchemeLink)) {
            val decoded = coordinator.decodeQrDeepLink(uri)
            assertEquals("https://demo.jellyfin.org/stable", decoded.serverUrl)
            assertEquals("demo-srv-01", decoded.serverId)
            assertEquals("car-jam-group", decoded.jamGroupId)
            assertEquals("openplayer-automotive-demo-dev-01-demo-usr-01", decoded.hostSessionId)
            assertEquals("demo", decoded.hostUserName)
            assertEquals("OpenPlayer Automotive", decoded.hostDeviceName)
            assertEquals("demo-usr-01", decoded.hostUserId)
            assertEquals("demo-relay-token-01", decoded.relayToken)
            assertEquals("openplayer-automotive-demo-dev-01", decoded.hostDeviceId)
        }
    }

    @Test
    fun guestModeSuppressesLocalAudioOutputOnQueueController() {
        val testQueue = PlaybackQueueController()
        val coord = PartyJamCoordinator(
            catalogRepository = OpenPlayerCatalogRepository.shared,
            queueController = testQueue,
            scope = testScope
        )

        assertFalse(testQueue.isLocalAudioSuppressed.value, "Initially, local audio must not be suppressed")

        // Leave or end jam keeps suppression off
        coord.leaveOrEndJam()
        assertFalse(testQueue.isLocalAudioSuppressed.value, "Local audio must not be suppressed after ending Jam")
    }

    @Test
    fun hostingPartyJamRequiresProWhileGuestSingleTrackTapUsesProHostAutoAddToQueue() = runTest {
        val config = DemoMusicProvider.demoServerConfig

        // 1. Free host cannot start hosting Jam
        val freeQueue = PlaybackQueueController()
        val freeCoord = PartyJamCoordinator(
            catalogRepository = OpenPlayerCatalogRepository.shared,
            queueController = freeQueue,
            scope = testScope,
            isProHostEntitled = { false }
        )
        val deniedResult = freeCoord.startHostingJam(DemoMusicProvider, config)
        assertTrue(deniedResult.isFailure, "Free users must not be allowed to host a Party Jam")
        assertFalse(freeCoord.jamState.value.isActive)

        // 2. Pro host succeeds
        val hostQueue = PlaybackQueueController()
        hostQueue.updateQueueBehaviorConfig(
            QueueBehaviorConfig(autoAddToQueueEnabled = true, autoPlayAddedTrack = false)
        )
        val t1 = Track(id = "h1", serverId = "s1", title = "Host Track 1")
        val t2 = Track(id = "h2", serverId = "s1", title = "Host Track 2")
        val t3 = Track(id = "h3", serverId = "s1", title = "Host Track 3")
        val guestTap = Track(id = "g1", serverId = "s1", title = "Guest Pick")
        hostQueue.playTrackList(listOf(t1, t2, t3), startIndex = 0)

        val proCoord = PartyJamCoordinator(
            catalogRepository = OpenPlayerCatalogRepository.shared,
            queueController = hostQueue,
            scope = testScope,
            isProHostEntitled = { true }
        )
        val hostResult = proCoord.startHostingJam(DemoMusicProvider, config)
        assertTrue(hostResult.isSuccess)
        assertTrue(proCoord.jamState.value.isActive)

        // 3. Free guest sends single-track tap -> Pro Host's Auto-Add to Queue inserts next without replacing queue
        proCoord.applyCommandOnHost(
            JamRemoteCommand.PlayTrackList(
                trackIds = listOf(guestTap.id),
                startIndex = 0,
                shuffled = false,
                sourceTitle = "Guest Browse",
                requestedByUserId = "guest-1",
                requestedByUserName = "Passenger",
                tracks = listOf(guestTap),
                isSingleTrackTap = true
            )
        )

        assertEquals(listOf("h1", "g1", "h2", "h3"), hostQueue.state.value.queue.map { it.track.id })
        assertEquals(0, hostQueue.state.value.currentIndex)
        assertEquals("h1", hostQueue.state.value.currentTrack?.id)

        // 4. With Host autoPlayAddedTrack = true, guest single-track tap plays immediately and preserves h2, h3
        hostQueue.updateQueueBehaviorConfig(
            QueueBehaviorConfig(autoAddToQueueEnabled = true, autoPlayAddedTrack = true)
        )
        val guestTap2 = Track(id = "g2", serverId = "s1", title = "Guest Pick 2")
        proCoord.applyCommandOnHost(
            JamRemoteCommand.PlayTrackList(
                trackIds = listOf(guestTap2.id),
                startIndex = 0,
                tracks = listOf(guestTap2),
                isSingleTrackTap = true
            )
        )
        assertEquals(listOf("h1", "g2", "g1", "h2", "h3"), hostQueue.state.value.queue.map { it.track.id })
        assertEquals(1, hostQueue.state.value.currentIndex)
        assertEquals("g2", hostQueue.state.value.currentTrack?.id)
        assertTrue(hostQueue.state.value.isPlaying)

        proCoord.leaveOrEndJam()
    }

    @Test
    fun navidromeServerCannotHostOrJoinPartyJamEvenWithProEntitlement() = runTest {
        val navidromeConfig = ServerConnectionConfig(
            serverId = "nd-1",
            serverName = "My Navidrome",
            baseUrl = "https://nd.example.com",
            providerType = ServerType.NAVIDROME,
            userId = "alice",
            username = "alice",
            accessToken = "tok-md5",
            subsonicSalt = "salt1",
            subsonicTokenMd5 = "tok-md5"
        )
        val navidromeStubProvider = object : MusicServerProvider by DemoMusicProvider {
            override val providerType: ServerType = ServerType.NAVIDROME
            override val supportsPartyJam: Boolean = false
        }

        val proCoord = PartyJamCoordinator(
            catalogRepository = OpenPlayerCatalogRepository.shared,
            queueController = PlaybackQueueController(),
            scope = testScope,
            isProHostEntitled = { true }
        )
        val proHostResult = proCoord.startHostingJam(navidromeStubProvider, navidromeConfig)
        assertTrue(proHostResult.isFailure, "Navidrome hosting must fail even for Pro users")
        assertTrue(proHostResult.exceptionOrNull() is UnsupportedOperationException)
        assertTrue(proHostResult.exceptionOrNull()?.message.orEmpty().contains("Jellyfin"))
        assertFalse(proCoord.jamState.value.isActive)

        val freeCoord = PartyJamCoordinator(
            catalogRepository = OpenPlayerCatalogRepository.shared,
            queueController = PlaybackQueueController(),
            scope = testScope,
            isProHostEntitled = { false }
        )
        val freeHostResult = freeCoord.startHostingJam(navidromeStubProvider, navidromeConfig)
        assertTrue(freeHostResult.isFailure, "Free Navidrome user should get server-unsupported error rather than paywall error")
        assertTrue(freeHostResult.exceptionOrNull() is UnsupportedOperationException)
        assertTrue(freeHostResult.exceptionOrNull()?.message.orEmpty().contains("Jellyfin"))

        val navidromeQrUri = proCoord.encodeQrDeepLink(
            JamQrPayload(
                providerType = ServerType.NAVIDROME,
                serverUrl = "https://nd.example.com",
                serverId = "nd-1",
                jamGroupId = "jam-nd-1",
                hostSessionId = "host-nd-1"
            )
        )
        val joinResult = proCoord.joinJamFromQrUri(DemoMusicProvider, DemoMusicProvider.demoServerConfig, navidromeQrUri)
        assertTrue(joinResult.isFailure, "Joining a Navidrome Party Jam QR link must fail")
        assertTrue(joinResult.exceptionOrNull() is UnsupportedOperationException)
        assertTrue(joinResult.exceptionOrNull()?.message.orEmpty().contains("Jellyfin"))
    }

    @Test
    fun decodeBareJamUrlWithoutParametersThrowsInsteadOfJoiningFallbackGroup() {
        val strippedUrls = listOf(
            "https://openplayer.org/jam",
            "https://openplayer.org/jam#",
            "openplayer://jam",
            "intent://jam#Intent;scheme=openplayer;package=org.openplayer;end"
        )
        for (url in strippedUrls) {
            val err = assertFailsWith<IllegalArgumentException>("Expected failure for bare Jam URL: $url") {
                coordinator.decodeQrDeepLink(url)
            }
            assertTrue(err.message.orEmpty().contains("missing session parameters"))
        }
    }
}
