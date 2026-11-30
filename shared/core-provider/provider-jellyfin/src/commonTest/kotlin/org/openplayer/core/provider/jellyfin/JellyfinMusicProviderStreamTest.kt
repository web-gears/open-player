package org.openplayer.core.provider.jellyfin

import kotlinx.serialization.json.Json
import org.openplayer.core.model.AudioStreamPreset
import org.openplayer.core.model.ServerType
import org.openplayer.core.model.Track
import org.openplayer.core.provider.ServerConnectionConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JellyfinMusicProviderStreamTest {

    private val provider = JellyfinMusicProvider()

    private val config = ServerConnectionConfig(
        serverId = "srv-123",
        serverName = "Jellyfin Test",
        baseUrl = "https://jf.example.com",
        providerType = ServerType.JELLYFIN,
        userId = "usr-456",
        username = "tester",
        accessToken = "token-secret-789",
        deviceId = "device-auto-01",
        deviceName = "Car Cockpit"
    )

    private val track = Track(
        id = "track-abc-1",
        serverId = config.serverId,
        providerType = ServerType.JELLYFIN,
        title = "Time",
        albumId = "album-1",
        albumTitle = "The Dark Side Of The Moon",
        artistName = "Pink Floyd",
        durationMs = 425000,
        container = "flac"
    )

    @Test
    fun testBuildAudioStreamUrlDirectPlay() {
        val url = provider.buildAudioStreamUrl(config, track, AudioStreamPreset.ORIGINAL_DIRECT)
        assertTrue(url.startsWith("https://jf.example.com/Audio/track-abc-1/universal"))
        assertTrue(url.contains("Container="))
        assertTrue(url.contains("%7C"), "Pipe separators inside Container must be percent-encoded for URL parsers")
        assertFalse(url.contains("|"), "Raw pipe characters break strict RFC 3986 URL parsers such as iOS NSURL")
        assertTrue(url.contains("TranscodingProtocol=http"))
        assertTrue(url.contains("MaxStreamingBitrate=140000000"))
        assertTrue(url.contains("AudioCodec=mp3"))
        assertTrue(url.contains("TranscodingContainer=mp3"))
        assertTrue(url.contains("AudioBitRate=320000"))
        assertTrue(url.contains("DeviceId=device-auto-01"))
        assertTrue(url.contains("UserId=usr-456"))
        assertTrue(url.contains("ApiKey=token-secret-789"), "Must contain ApiKey for modern Jellyfin 12.x+")
        assertTrue(url.contains("api_key=token-secret-789"), "Must contain api_key for backwards compatibility")
        assertTrue(url.contains("X-Emby-Token=token-secret-789"))
        assertTrue(url.contains("token=token-secret-789"))
    }

    @Test
    fun testBuildAudioStreamUrlTranscoded() {
        val url = provider.buildAudioStreamUrl(config, track, AudioStreamPreset.BALANCED_192)
        assertTrue(url.startsWith("https://jf.example.com/Audio/track-abc-1/universal"))
        assertTrue(url.contains("Container="))
        assertTrue(url.contains("%7C"))
        assertFalse(url.contains("|"))
        assertTrue(url.contains("TranscodingProtocol=http"))
        assertTrue(url.contains("AudioCodec=opus"))
        assertTrue(url.contains("TranscodingContainer=ogg"))
        assertTrue(url.contains("MaxStreamingBitrate=192000"))
        assertTrue(url.contains("AudioBitRate=192000"))
        assertTrue(url.contains("UserId=usr-456"))
        assertTrue(url.contains("ApiKey=token-secret-789"))
        assertTrue(url.contains("api_key=token-secret-789"))
        assertTrue(url.contains("X-Emby-Token=token-secret-789"))
        assertTrue(url.contains("token=token-secret-789"))
    }

    @Test
    fun testBuildFallbackTranscodeStreamUrl() {
        val url = provider.buildFallbackTranscodeStreamUrl(config, track, bitrateKbps = 192)
        assertTrue(url.startsWith("https://jf.example.com/Audio/track-abc-1/stream.mp3"))
        assertTrue(url.contains("static=false"))
        assertTrue(url.contains("audioCodec=mp3"))
        assertTrue(url.contains("audioBitRate=192000"))
        assertTrue(url.contains("UserId=usr-456"))
        assertTrue(url.contains("DeviceId=device-auto-01"))
        assertTrue(url.contains("ApiKey=token-secret-789"))
        assertTrue(url.contains("api_key=token-secret-789"))
        assertTrue(url.contains("X-Emby-Token=token-secret-789"))
        assertTrue(url.contains("token=token-secret-789"))
    }

    @Test
    fun testBuildDirectStaticStreamUrl() {
        val url = provider.buildDirectStaticStreamUrl(config, track)
        assertTrue(url.startsWith("https://jf.example.com/Audio/track-abc-1/stream"))
        assertTrue(url.contains("static=true"))
        assertTrue(url.contains("UserId=usr-456"))
        assertTrue(url.contains("DeviceId=device-auto-01"))
        assertTrue(url.contains("ApiKey=token-secret-789"))
        assertTrue(url.contains("api_key=token-secret-789"))
        assertTrue(url.contains("X-Emby-Token=token-secret-789"))
        assertTrue(url.contains("token=token-secret-789"))
    }

    @Test
    fun testBuildArtworkUrlContainsBothApiKeyVariants() {
        val url = provider.buildArtworkUrl(config, "album-1", 300)
        assertTrue(url.startsWith("https://jf.example.com/Items/album-1/Images/Primary"))
        assertTrue(url.contains("maxWidth=300"))
        assertTrue(url.contains("ApiKey=token-secret-789"))
        assertTrue(url.contains("api_key=token-secret-789"))
    }

    @Test
    fun testBuildAudioStreamUrlIncludesStartTimeTicksWhenOffsetPositive() {
        val urlWithoutOffset = provider.buildAudioStreamUrl(config, track, AudioStreamPreset.BALANCED_192, startPositionMs = 0L)
        assertFalse(urlWithoutOffset.contains("StartTimeTicks"))

        val urlWithOffset = provider.buildAudioStreamUrl(config, track, AudioStreamPreset.BALANCED_192, startPositionMs = 95_000L)
        assertTrue(urlWithOffset.contains("StartTimeTicks=950000000"))
    }

    @Test
    fun testBuildFallbackTranscodeStreamUrlIncludesStartTimeTicksWhenOffsetPositive() {
        val urlWithoutOffset = provider.buildFallbackTranscodeStreamUrl(config, track, bitrateKbps = 192, startPositionMs = 0L)
        assertFalse(urlWithoutOffset.contains("StartTimeTicks"))

        val urlWithOffset = provider.buildFallbackTranscodeStreamUrl(config, track, bitrateKbps = 192, startPositionMs = 45_000L)
        assertTrue(urlWithOffset.contains("StartTimeTicks=450000000"))
    }

    @Test
    fun testResolveTrackArtworkIdPrefersTrackImageTagWhenAlbumIdIsShared() {
        assertEquals(
            "track-1",
            JellyfinMusicProvider.resolveTrackArtworkId(
                trackId = "track-1",
                albumId = "shared-folder-album",
                imageTags = mapOf("Primary" to "hash-track-1"),
                albumPrimaryImageTag = "hash-album"
            )
        )
        assertEquals(
            "shared-folder-album",
            JellyfinMusicProvider.resolveTrackArtworkId(
                trackId = "track-2",
                albumId = "shared-folder-album",
                imageTags = emptyMap(),
                albumPrimaryImageTag = "hash-album"
            )
        )
        assertEquals(
            "track-3",
            JellyfinMusicProvider.resolveTrackArtworkId(
                trackId = "track-3",
                albumId = null,
                imageTags = emptyMap(),
                albumPrimaryImageTag = null
            )
        )
    }

    @Test
    fun testJellyfinPlaylistTrackDeserializationUsesPerTrackImageTagsWhenPresent() {
        val payload = """
            {
              "Items": [
                {
                  "Id": "tr-atlas",
                  "Name": "Prelude: The Atlas March",
                  "AlbumId": "shared-misc-album",
                  "Album": "Various Singles",
                  "Artists": ["Tom Tykwer"],
                  "ImageTags": { "Primary": "img-atlas" },
                  "AlbumPrimaryImageTag": "img-shared"
                },
                {
                  "Id": "tr-devil",
                  "Name": "The Devil Wears a Suit and Tie",
                  "AlbumId": "shared-misc-album",
                  "Album": "Various Singles",
                  "Artists": ["Colter Wall"],
                  "ImageTags": { "Primary": "img-devil" },
                  "AlbumPrimaryImageTag": "img-shared"
                },
                {
                  "Id": "tr-album-only",
                  "Name": "Exit Music (for a Film)",
                  "AlbumId": "ok-computer-id",
                  "Album": "OK Computer",
                  "Artists": ["Radiohead"],
                  "ImageTags": {},
                  "AlbumPrimaryImageTag": "img-okc"
                }
              ],
              "TotalRecordCount": 3,
              "StartIndex": 0
            }
        """.trimIndent()

        val json = Json { ignoreUnknownKeys = true }
        val response = json.decodeFromString<JellyfinItemsResponse>(payload)
        val mapped = with(provider) {
            response.items.map { it.toDomainTrack(config.serverId, 1_000L) }
        }

        assertEquals("tr-atlas", mapped[0].artworkId)
        assertEquals("tr-devil", mapped[1].artworkId)
        assertEquals("ok-computer-id", mapped[2].artworkId)
    }
}
