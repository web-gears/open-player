package org.openplayer.core.provider.jellyfin

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import org.openplayer.core.model.*
import org.openplayer.core.provider.JamRemoteCommand
import org.openplayer.core.provider.ServerConnectionConfig
import kotlin.test.*

class JellyfinPartyJamTest {

    private val provider = JellyfinMusicProvider()

    private val hostConfig = ServerConnectionConfig(
        serverId = "srv-example-1001",
        serverName = "Jellyfin Example",
        baseUrl = "https://jf.example.com",
        providerType = ServerType.JELLYFIN,
        userId = "usr-example-1001",
        username = "alice",
        accessToken = "host-secret-token-12345",
        deviceId = "openplayer-automotive-dev001",
        deviceName = "OpenPlayer Automotive"
    )

    private val guestConfig = ServerConnectionConfig(
        serverId = "srv-example-1001",
        serverName = "Jellyfin Example",
        baseUrl = "https://jf.example.com",
        providerType = ServerType.JELLYFIN,
        userId = "guest-user-8888",
        username = "passenger_bob",
        accessToken = "guest-token-9999",
        deviceId = "openplayer-phone-d4e5f6a1b2c3",
        deviceName = "Pixel 8 Pro"
    )

    @Test
    fun testCreatePartyJamSessionIncludesRelayTokenInQrPayloadAndDeepLink() = runTest {
        val permissions = JamPermissions(
            guestsCanAddTracks = true,
            guestsCanReorderQueue = true,
            guestsCanSkipAndPause = true
        )

        val result = provider.createPartyJamSession(hostConfig, permissions)
        assertTrue(result.isSuccess, "Party Jam creation should succeed")

        val state = result.getOrThrow()
        assertTrue(state.isActive)
        assertEquals(JamRole.HOST_SPEAKER, state.role)
        assertEquals("host-secret-token-12345", state.relayToken)
        assertEquals("usr-example-1001", state.hostUserId)
        assertEquals("openplayer-automotive-dev001", state.hostDeviceId)

        val deepLink = state.qrDeepLinkUri
        assertNotNull(deepLink, "QR deep link uri must not be null")
        assertTrue(deepLink.startsWith("https://openplayer.org/jam#"), "QR deep link uri must start with https://openplayer.org/jam#: $deepLink")
        assertFalse(deepLink.contains("?"), "QR deep link must place sensitive session parameters in fragment rather than query string: $deepLink")
        assertTrue(deepLink.contains("relayToken=host-secret-token-12345"), "Deep link must contain relayToken parameter")
        assertTrue(deepLink.contains("hostDeviceId=openplayer-automotive-dev001"), "Deep link must contain hostDeviceId parameter")
        assertTrue(deepLink.contains("server=srv-example-1001"))
        assertTrue(deepLink.contains("hostSession=openplayer-automotive-dev001-usr-example-1001"))
    }

    @Test
    fun testGuestJoinPartyJamSessionResolvesHostDeviceIdAndSetsState() = runTest {
        val capturedRequests = mutableListOf<HttpRequestData>()
        val mockHttpClient = HttpClient(MockEngine { request ->
            capturedRequests.add(request)
            respond(
                content = """{"Id":"openplayer_jam_guests_car-jam-group","CustomPrefs":{},"Client":"OpenPlayer"}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }) {
            install(ContentNegotiation) {
                json(kotlinx.serialization.json.Json { ignoreUnknownKeys = true })
            }
        }

        val testProvider = JellyfinMusicProvider(httpClient = mockHttpClient)
        val qrPayload = JamQrPayload(
            providerType = ServerType.JELLYFIN,
            serverUrl = "https://jf.example.com",
            serverId = "srv-example-1001",
            jamGroupId = "jam-g0yq-avkt",
            hostSessionId = "openplayer-automotive-dev001-usr-example-1001",
            hostUserName = "alice",
            hostDeviceName = "OpenPlayer Automotive",
            hostUserId = "usr-example-1001",
            relayToken = "host-secret-token-12345"
            // hostDeviceId intentionally omitted to test fallback resolution from hostSessionId
        )

        val joinResult = testProvider.joinPartyJamSession(guestConfig, qrPayload)
        assertTrue(joinResult.isSuccess, "Guest should join Party Jam successfully")

        val state = joinResult.getOrThrow()
        assertEquals(JamRole.GUEST_CONTROLLER, state.role)
        assertEquals("openplayer-automotive-dev001", state.hostDeviceId)
        assertEquals("host-secret-token-12345", state.relayToken)
        assertEquals("usr-example-1001", state.hostUserId)

        // Verify that registerGuestPresence authenticated using the host's DeviceId and relayToken
        val presenceReq = capturedRequests.firstOrNull { it.url.encodedPath.contains("openplayer_jam_guests") }
        assertNotNull(presenceReq, "Guest should register presence on host channel")
        assertNull(presenceReq.url.parameters["api_key"], "DisplayPreferences requests must not leak token in URL query string")
        val authHeader = presenceReq.headers[HttpHeaders.Authorization] ?: ""
        assertTrue(authHeader.contains("DeviceId=\"openplayer-automotive-dev001\""), "Presence request must use host's DeviceId")
        assertTrue(authHeader.contains("Token=\"host-secret-token-12345\""), "Presence request must use host's relay token")
        assertEquals("host-secret-token-12345", presenceReq.headers["X-Emby-Token"])
    }

    @Test
    fun testGuestSendingCommandUsesHostDeviceIdInAuthHeaderAndGuestDeviceIdInPayload() = runTest {
        val capturedRequests = mutableListOf<HttpRequestData>()
        val capturedBodies = mutableListOf<String>()
        val mockHttpClient = HttpClient(MockEngine { request ->
            capturedRequests.add(request)
            val bodyText = (request.body as? io.ktor.http.content.OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString() ?: ""
            capturedBodies.add(bodyText)
            respond(
                content = """{"Id":"openplayer_jam_cmd_jam-g0yq-avkt","CustomPrefs":{},"Client":"OpenPlayer"}""",
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }) {
            install(ContentNegotiation) {
                json(kotlinx.serialization.json.Json { ignoreUnknownKeys = true })
            }
        }

        val testProvider = JellyfinMusicProvider(httpClient = mockHttpClient)
        val qrPayload = JamQrPayload(
            providerType = ServerType.JELLYFIN,
            serverUrl = "https://jf.example.com",
            serverId = "srv-example-1001",
            jamGroupId = "jam-g0yq-avkt",
            hostSessionId = "openplayer-automotive-dev001-usr-example-1001",
            hostUserName = "alice",
            hostDeviceName = "OpenPlayer Automotive",
            hostUserId = "usr-example-1001",
            relayToken = "host-secret-token-12345",
            hostDeviceId = "openplayer-automotive-dev001"
        )

        testProvider.joinPartyJamSession(guestConfig, qrPayload).getOrThrow()

        val command = JamRemoteCommand.TogglePlayPause
        val cmdResult = testProvider.sendJamCommand(guestConfig, qrPayload.hostSessionId, command)
        assertTrue(cmdResult.isSuccess, "sendJamCommand should succeed")

        val cmdReq = capturedRequests.lastOrNull { it.url.encodedPath.contains("openplayer_jam_cmd") }
        assertNotNull(cmdReq, "Command request must be sent")

        // 1. URL targeting host user without leaking api_key in query string
        assertEquals("usr-example-1001", cmdReq.url.parameters["userId"])
        assertNull(cmdReq.url.parameters["api_key"], "DisplayPreferences request must not include api_key in query string")

        // 2. Auth Header targeting host DeviceId to pass Jellyfin AuthFilter session check
        val authHeader = cmdReq.headers[HttpHeaders.Authorization] ?: ""
        assertTrue(authHeader.contains("DeviceId=\"openplayer-automotive-dev001\""), "Must authenticate with host DeviceId to prevent HTTP 401")
        assertEquals("host-secret-token-12345", cmdReq.headers["X-Emby-Token"])

        // 3. Body must preserve guest's senderDeviceId so host recognizes it came from guest
        val cmdBody = capturedBodies.lastOrNull() ?: ""
        assertTrue(cmdBody.contains("\"senderDeviceId\":\"openplayer-phone-d4e5f6a1b2c3\""), "Command body must identify guest sender")
        assertTrue(cmdBody.contains("TogglePlayPause"), "Command body must contain serialized command")
    }
}
