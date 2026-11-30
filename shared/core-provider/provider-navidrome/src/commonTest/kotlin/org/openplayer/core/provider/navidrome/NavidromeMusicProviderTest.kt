package org.openplayer.core.provider.navidrome

import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.openplayer.core.model.AudioStreamPreset
import org.openplayer.core.model.JamPermissions
import org.openplayer.core.model.JamQrPayload
import org.openplayer.core.model.PlaybackStateSnapshot
import org.openplayer.core.model.ServerType
import org.openplayer.core.model.Track
import org.openplayer.core.provider.JamRemoteCommand
import org.openplayer.core.provider.ServerConnectionConfig
import org.openplayer.core.provider.supportsPartyJam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NavidromeMusicProviderTest {

    @Test
    fun testMd5HexProducesStandardRfc1321Digests() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", NavidromeMusicProvider.md5Hex(""))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", NavidromeMusicProvider.md5Hex("abc"))
        assertEquals("5d41402abc4b2a76b9719d911017c592", NavidromeMusicProvider.md5Hex("hello"))
    }

    @Test
    fun testAuthenticateAndFetchCatalogViaSubsonicJsonApi() = runTest {
        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPath
            when {
                path.endsWith("/rest/ping.view") -> {
                    val user = request.url.parameters["u"]
                    if (user == "alice") {
                        respond(
                            content = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json")
                        )
                    } else {
                        respond(
                            content = """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}""",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, "application/json")
                        )
                    }
                }
                path.endsWith("/rest/getAlbumList2.view") -> {
                    respond(
                        content = """{"subsonic-response":{"status":"ok","albumList2":{"album":[{"id":"alb-1","name":"Discovery","artist":"Daft Punk","artistId":"art-1","songCount":14,"duration":3600,"year":2001,"genre":"Electronic"}]}}}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                path.endsWith("/rest/search3.view") -> {
                    respond(
                        content = """{"subsonic-response":{"status":"ok","searchResult3":{"song":[{"id":"tr-1","title":"One More Time","album":"Discovery","albumId":"alb-1","artist":"Daft Punk","artistId":"art-1","track":1,"discNumber":1,"year":2001,"genre":"Electronic","duration":320,"bitRate":320,"playCount":25,"starred":"2025-01-01T00:00:00Z","replayGain":{"trackGain":-6.2,"albumGain":-5.8,"trackPeak":0.98}}]}}}""",
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "application/json")
                    )
                }
                else -> respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }

        val client = HttpClient(mockEngine) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true; isLenient = true })
            }
        }
        val provider = NavidromeMusicProvider(client)

        // 1. Valid login succeeds and stores MD5 token instead of raw password
        val config = provider.authenticateByName(
            baseUrl = "https://navidrome.example.com",
            username = "alice",
            password = "secretPassword",
            deviceId = "openplayer-phone-123",
            deviceName = "OpenPlayer Mobile"
        ).getOrThrow()

        assertEquals(ServerType.NAVIDROME, config.providerType)
        assertEquals("alice", config.username)
        assertTrue(config.accessToken != "secretPassword", "Raw password must not be stored in accessToken")
        assertEquals(32, config.subsonicTokenMd5?.length)

        // 2. Invalid credentials fail explicitly
        assertFails {
            provider.authenticateByName(
                baseUrl = "https://navidrome.example.com",
                username = "wrong",
                password = "bad",
                deviceId = "openplayer-phone-123",
                deviceName = "OpenPlayer Mobile"
            ).getOrThrow()
        }

        // 3. Album & Track fetching maps OpenSubsonic fields and ReplayGain
        val albums = provider.fetchAlbumsPage(config, 0, 50).getOrThrow()
        assertEquals(1, albums.items.size)
        assertEquals("Discovery", albums.items.first().title)

        val tracks = provider.fetchTracksPage(config, 0, 50).getOrThrow()
        assertEquals(1, tracks.items.size)
        val track: Track = tracks.items.first()
        assertEquals("One More Time", track.title)
        assertTrue(track.isFavorite)
        assertEquals(-6.2f, track.replayGain.trackGainDb)

        val streamUrl = provider.buildAudioStreamUrl(config, track, AudioStreamPreset.BALANCED_192)
        assertTrue(streamUrl.contains("/rest/stream.view"))
        assertTrue(streamUrl.contains("maxBitRate=192"))
        assertTrue(streamUrl.contains("t=${config.subsonicTokenMd5}"))
    }

    @Test
    fun testBuildAudioStreamUrlAppendsTimeOffsetOnlyForNonDirectPositiveOffset() {
        val provider = NavidromeMusicProvider()
        val config = ServerConnectionConfig(
            serverId = "nd-1",
            serverName = "Navidrome",
            baseUrl = "https://nd.example.com",
            providerType = ServerType.NAVIDROME,
            userId = "alice",
            username = "alice",
            accessToken = "tok-md5",
            subsonicTokenMd5 = "tok-md5",
            subsonicSalt = "salt1"
        )
        val track = Track(
            id = "tr-42",
            serverId = "nd-1",
            providerType = ServerType.NAVIDROME,
            title = "Track 42",
            durationMs = 240_000L
        )

        val transcodedWithOffset = provider.buildAudioStreamUrl(
            config = config,
            track = track,
            preset = AudioStreamPreset.BALANCED_192,
            startPositionMs = 95_000L
        )
        assertTrue(transcodedWithOffset.contains("timeOffset=95"))

        val transcodedZero = provider.buildAudioStreamUrl(
            config = config,
            track = track,
            preset = AudioStreamPreset.BALANCED_192,
            startPositionMs = 0L
        )
        assertFalse(transcodedZero.contains("timeOffset="))

        val directWithOffset = provider.buildAudioStreamUrl(
            config = config,
            track = track,
            preset = AudioStreamPreset.ORIGINAL_DIRECT,
            startPositionMs = 95_000L
        )
        assertFalse(directWithOffset.contains("timeOffset="))
    }

    @Test
    fun testFetchLibraryFingerprintParsesScanStatusAndSkipsActiveScan() = runTest {
        var isScanningNow = false
        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPath
            if (path.endsWith("/rest/getScanStatus.view")) {
                val payload = if (isScanningNow) {
                    """{"subsonic-response":{"status":"ok","scanStatus":{"scanning":true,"count":421,"folderCount":12,"lastScan":"2026-11-22T10:01:00Z"}}}"""
                } else {
                    """{"subsonic-response":{"status":"ok","scanStatus":{"scanning":false,"count":420,"folderCount":12,"lastScan":"2026-11-22T10:00:00Z"}}}"""
                }
                respond(
                    content = payload,
                    status = HttpStatusCode.OK,
                    headers = headersOf(HttpHeaders.ContentType, "application/json")
                )
            } else {
                respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
            }
        }
        val client = HttpClient(mockEngine) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true; isLenient = true })
            }
        }
        val provider = NavidromeMusicProvider(client)
        val config = ServerConnectionConfig(
            serverId = "nd-1",
            serverName = "Navidrome",
            baseUrl = "https://nd.example.com",
            providerType = ServerType.NAVIDROME,
            userId = "alice",
            username = "alice",
            accessToken = "tok-md5",
            subsonicTokenMd5 = "tok-md5",
            subsonicSalt = "salt1"
        )

        val idleFingerprint = provider.fetchLibraryFingerprint(config).getOrThrow()
        assertEquals("420:12:2026-11-22T10:00:00Z", idleFingerprint)

        isScanningNow = true
        val scanningFingerprint = provider.fetchLibraryFingerprint(config).getOrThrow()
        assertNull(scanningFingerprint)
    }

    @Test
    fun testPartyJamMethodsReturnJellyfinRequiredFailure() = runTest {
        val provider = NavidromeMusicProvider()
        val config = ServerConnectionConfig(
            serverId = "nd-1",
            serverName = "Navidrome",
            baseUrl = "https://nd.example.com",
            providerType = ServerType.NAVIDROME,
            userId = "alice",
            username = "alice",
            accessToken = "tok-md5",
            subsonicTokenMd5 = "tok-md5",
            subsonicSalt = "salt1"
        )

        assertFalse(provider.supportsPartyJam)
        assertFalse(config.supportsPartyJam)

        val createRes = provider.createPartyJamSession(config, JamPermissions())
        assertTrue(createRes.isFailure)
        assertTrue(createRes.exceptionOrNull() is UnsupportedOperationException)
        assertTrue(createRes.exceptionOrNull()?.message.orEmpty().contains("Jellyfin"))

        val joinRes = provider.joinPartyJamSession(
            config,
            JamQrPayload(providerType = ServerType.NAVIDROME, serverId = "nd-1")
        )
        assertTrue(joinRes.isFailure)
        assertTrue(joinRes.exceptionOrNull() is UnsupportedOperationException)
        assertTrue(joinRes.exceptionOrNull()?.message.orEmpty().contains("Jellyfin"))

        val cmdRes = provider.sendJamCommand(config, "host-1", JamRemoteCommand.TogglePlayPause)
        assertTrue(cmdRes.isFailure)
        assertTrue(cmdRes.exceptionOrNull() is UnsupportedOperationException)
        assertTrue(cmdRes.exceptionOrNull()?.message.orEmpty().contains("Jellyfin"))

        val stateRes = provider.broadcastHostJamState(config, PlaybackStateSnapshot())
        assertTrue(stateRes.isFailure)
        assertTrue(stateRes.exceptionOrNull() is UnsupportedOperationException)
        assertTrue(stateRes.exceptionOrNull()?.message.orEmpty().contains("Jellyfin"))
    }
}
