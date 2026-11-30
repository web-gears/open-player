package org.openplayer.core.playback

import org.openplayer.core.model.PlaybackStateSnapshot
import org.openplayer.core.model.QueueItem
import org.openplayer.core.model.ServerType
import org.openplayer.core.model.Track
import org.openplayer.core.provider.DemoMusicProvider
import org.openplayer.core.provider.ServerConnectionConfig
import org.openplayer.core.provider.jellyfin.JellyfinMusicProvider
import org.openplayer.core.provider.navidrome.NavidromeMusicProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CastCapabilitiesTest {

    private val jellyfinConfig = ServerConnectionConfig(
        serverId = "jf-1",
        serverName = "Home Jellyfin",
        baseUrl = "https://music.example.com",
        providerType = ServerType.JELLYFIN,
        userId = "user-1",
        username = "alex",
        accessToken = "jf-secret-token",
        deviceId = "dev-phone",
        deviceName = "Pixel"
    )

    private val navidromeConfig = ServerConnectionConfig(
        serverId = "nd-1",
        serverName = "Home Navidrome",
        baseUrl = "http://192.168.1.50:4533",
        providerType = ServerType.NAVIDROME,
        userId = "alex",
        username = "alex",
        accessToken = "md5token",
        subsonicSalt = "salty",
        subsonicTokenMd5 = "md5token",
        deviceId = "dev-phone",
        deviceName = "Pixel"
    )

    @Test
    fun multiReasonLocalAudioSuppressionTracksJamGuestAndRemoteCastIndependently() {
        val controller = PlaybackQueueController()
        assertFalse(controller.isLocalAudioSuppressed.value)

        // Enabling REMOTE_CAST suppresses local playback
        controller.setLocalAudioSuppressionReason(LocalAudioSuppressionReason.REMOTE_CAST, true)
        assertTrue(controller.isLocalAudioSuppressed.value)
        assertTrue(controller.isLocalAudioSuppressedFor(LocalAudioSuppressionReason.REMOTE_CAST))
        assertFalse(controller.isLocalAudioSuppressedFor(LocalAudioSuppressionReason.JAM_GUEST))

        // Enabling legacy setLocalAudioSuppressed(true) marks JAM_GUEST too
        controller.setLocalAudioSuppressed(true)
        assertTrue(controller.isLocalAudioSuppressedFor(LocalAudioSuppressionReason.JAM_GUEST))

        // Clearing REMOTE_CAST must keep JAM_GUEST active
        controller.setLocalAudioSuppressionReason(LocalAudioSuppressionReason.REMOTE_CAST, false)
        assertTrue(controller.isLocalAudioSuppressed.value)
        assertFalse(controller.isLocalAudioSuppressedFor(LocalAudioSuppressionReason.REMOTE_CAST))
        assertTrue(controller.isLocalAudioSuppressedFor(LocalAudioSuppressionReason.JAM_GUEST))

        // Clearing JAM_GUEST unsuppresses local audio
        controller.setLocalAudioSuppressed(false)
        assertFalse(controller.isLocalAudioSuppressed.value)
    }

    @Test
    fun syncRemotePlaybackStateUpdatesIndexPositionAndPlayingWithoutEmittingSeekRequest() {
        val controller = PlaybackQueueController()
        val tracks = (1..3).map { idx ->
            Track(
                id = "tr-$idx",
                serverId = "jf-1",
                title = "Song $idx",
                durationMs = 200_000L
            )
        }
        controller.playTrackList(tracks, startIndex = 0)
        val initialSeekSeq = controller.seekRequest.value?.seq ?: 0L

        val secondQueueItemId = controller.state.value.queue[1].queueItemId
        controller.syncRemotePlaybackState(
            queueItemId = secondQueueItemId,
            trackId = "tr-2",
            positionMs = 45_000L,
            isPlaying = false
        )

        val updated = controller.state.value
        assertEquals(1, updated.currentIndex)
        assertEquals("tr-2", updated.currentTrack?.id)
        assertEquals(45_000L, updated.positionMs)
        assertFalse(updated.isPlaying)
        assertEquals(initialSeekSeq, controller.seekRequest.value?.seq ?: 0L)
    }

    @Test
    fun castStreamResolverUsesDirectStaticForCastNativeJellyfinTracksAndMp3TranscodeOtherwise() {
        val provider = JellyfinMusicProvider()

        val flacTrack = Track(
            id = "tr-flac",
            serverId = "jf-1",
            title = "Lossless Track",
            albumId = "alb-1",
            container = "flac",
            artworkId = "art-1"
        )
        val direct = CastStreamResolver.resolveCastMedia(flacTrack, jellyfinConfig, provider)
        assertNotNull(direct)
        assertEquals("audio/flac", direct.contentType)
        assertFalse(direct.isTranscoded)
        assertTrue(direct.streamUrl.startsWith("https://music.example.com/Audio/tr-flac/stream?static=true"))
        assertTrue(direct.streamUrl.contains("ApiKey=jf-secret-token"))
        assertTrue(direct.artworkUrl?.startsWith("https://music.example.com/Items/art-1/Images/Primary") == true)

        val opusTrack = Track(
            id = "tr-opus",
            serverId = "jf-1",
            title = "Opus Track",
            albumId = "alb-1",
            container = "opus"
        )
        val transcoded = CastStreamResolver.resolveCastMedia(opusTrack, jellyfinConfig, provider)
        assertNotNull(transcoded)
        assertEquals("audio/mpeg", transcoded.contentType)
        assertTrue(transcoded.isTranscoded)
        assertTrue(transcoded.streamUrl.startsWith("https://music.example.com/Audio/tr-opus/stream.mp3"))

        val forcedFallback = CastStreamResolver.resolveCastMedia(
            track = flacTrack,
            config = jellyfinConfig,
            provider = provider,
            forceFallbackMp3 = true
        )
        assertNotNull(forcedFallback)
        assertEquals("audio/mpeg", forcedFallback.contentType)
        assertTrue(forcedFallback.isTranscoded)
    }

    @Test
    fun castStreamResolverResolvesNavidromeStreamsWithSubsonicAuthAndRejectsDemoTracks() {
        val navProvider = NavidromeMusicProvider()
        val m4aTrack = Track(
            id = "nd-song-1",
            serverId = "nd-1",
            providerType = ServerType.NAVIDROME,
            title = "Subsonic M4A",
            container = "m4a",
            artworkId = "cv-9"
        )
        val resolvedDirect = CastStreamResolver.resolveCastMedia(m4aTrack, navidromeConfig, navProvider)
        assertNotNull(resolvedDirect)
        assertEquals("audio/mp4", resolvedDirect.contentType)
        assertFalse(resolvedDirect.isTranscoded)
        assertTrue(resolvedDirect.streamUrl.contains("/rest/stream.view?id=nd-song-1"))
        assertTrue(resolvedDirect.streamUrl.contains("format=raw"))
        assertTrue(resolvedDirect.artworkUrl?.contains("/rest/getCoverArt.view?id=cv-9") == true)

        val fallback = CastStreamResolver.resolveCastMedia(
            track = m4aTrack,
            config = navidromeConfig,
            provider = navProvider,
            forceFallbackMp3 = true,
            transcodeBitrateKbps = 320
        )
        assertNotNull(fallback)
        assertEquals("audio/mpeg", fallback.contentType)
        assertTrue(fallback.isTranscoded)
        assertTrue(fallback.streamUrl.contains("maxBitRate=320"))
        assertTrue(fallback.streamUrl.contains("format=mp3"))

        // Demo tracks & demo servers must be rejected for direct speaker casting
        val demoTrack = DemoMusicProvider.tracks.first()
        assertFalse(CastStreamResolver.isCastSupportedServer(DemoMusicProvider.demoServerConfig))
        assertNull(CastStreamResolver.resolveCastMedia(demoTrack, DemoMusicProvider.demoServerConfig, DemoMusicProvider))
        assertNull(CastStreamResolver.resolveCastMedia(demoTrack, jellyfinConfig, JellyfinMusicProvider()))
    }

    @Test
    fun buildCastQueueWindowSlicesCenteredBoundedWindow() {
        val items = (0 until 60).map { idx ->
            QueueItem(
                queueItemId = "q-$idx",
                track = Track(id = "t-$idx", serverId = "jf-1", title = "Track $idx")
            )
        }

        // Start of large queue
        val (startWin, startIdx) = CastStreamResolver.buildCastQueueWindow(
            PlaybackStateSnapshot(queue = items, currentIndex = 1),
            maxWindowSize = 25,
            lookbehindCount = 3
        )
        assertEquals(25, startWin.size)
        assertEquals("q-0", startWin.first().queueItemId)
        assertEquals(1, startIdx)
        assertEquals("q-1", startWin[startIdx].queueItemId)

        // Middle of large queue
        val (midWin, midIdx) = CastStreamResolver.buildCastQueueWindow(
            PlaybackStateSnapshot(queue = items, currentIndex = 30),
            maxWindowSize = 25,
            lookbehindCount = 3
        )
        assertEquals(25, midWin.size)
        assertEquals("q-27", midWin.first().queueItemId)
        assertEquals(3, midIdx)
        assertEquals("q-30", midWin[midIdx].queueItemId)

        // Near end of large queue clamps cleanly to tail
        val (endWin, endIdx) = CastStreamResolver.buildCastQueueWindow(
            PlaybackStateSnapshot(queue = items, currentIndex = 58),
            maxWindowSize = 25,
            lookbehindCount = 3
        )
        assertEquals(25, endWin.size)
        assertEquals("q-59", endWin.last().queueItemId)
        assertEquals("q-58", endWin[endIdx].queueItemId)
    }
}
