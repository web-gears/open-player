package org.openplayer.core.playback.android

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import java.lang.reflect.Proxy
import org.openplayer.core.database.CatalogSyncCoordinator
import org.openplayer.core.database.PeriodicSyncPolicy
import org.openplayer.core.model.RepeatMode
import org.openplayer.core.model.Track
import org.openplayer.core.playback.PlaybackQueueController
import org.openplayer.core.playback.R
import org.openplayer.core.provider.isDemo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpenPlayerMediaLibraryServiceTest {

    @Test
    fun testPaginationNormalPages() {
        val items = (1..25).map { "item_$it" }

        val page0 = OpenPlayerMediaLibraryService.paginateList(items, page = 0, pageSize = 10)
        assertEquals(10, page0.size)
        assertEquals("item_1", page0.first())
        assertEquals("item_10", page0.last())

        val page1 = OpenPlayerMediaLibraryService.paginateList(items, page = 1, pageSize = 10)
        assertEquals(10, page1.size)
        assertEquals("item_11", page1.first())
        assertEquals("item_20", page1.last())

        val page2 = OpenPlayerMediaLibraryService.paginateList(items, page = 2, pageSize = 10)
        assertEquals(5, page2.size)
        assertEquals("item_21", page2.first())
        assertEquals("item_25", page2.last())
    }

    @Test
    fun testPaginationOutOfBounds() {
        val items = (1..15).map { "item_$it" }
        val page3 = OpenPlayerMediaLibraryService.paginateList(items, page = 3, pageSize = 10)
        assertTrue(page3.isEmpty())
    }

    @Test
    fun testPaginationInvalidArgs() {
        val items = listOf("a", "b", "c")
        assertEquals(items, OpenPlayerMediaLibraryService.paginateList(items, page = -1, pageSize = 10))
        assertEquals(items, OpenPlayerMediaLibraryService.paginateList(items, page = 0, pageSize = 0))
        assertEquals(items, OpenPlayerMediaLibraryService.paginateList(items, page = 0, pageSize = -5))
    }

    @Test
    fun testGoogleDesignForDrivingConstants() {
        assertEquals("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", OpenPlayerMediaLibraryService.EXTRA_CONTENT_STYLE_BROWSABLE)
        assertEquals("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", OpenPlayerMediaLibraryService.EXTRA_CONTENT_STYLE_PLAYABLE)
        assertEquals("android.media.browse.SEARCH_SUPPORTED", OpenPlayerMediaLibraryService.EXTRA_SEARCH_SUPPORTED)
        assertEquals("android.media.extras.ERROR_RESOLUTION_ACTION_INTENT", OpenPlayerMediaLibraryService.EXTRA_ERROR_RESOLUTION_ACTION_INTENT)
        assertEquals("android.media.extras.ERROR_RESOLUTION_ACTION_LABEL", OpenPlayerMediaLibraryService.EXTRA_ERROR_RESOLUTION_ACTION_LABEL)
        assertEquals(1, OpenPlayerMediaLibraryService.CONTENT_STYLE_LIST)
        assertEquals(2, OpenPlayerMediaLibraryService.CONTENT_STYLE_GRID)
    }

    @Test
    fun testCustomActionsDefined() {
        assertEquals("org.openplayer.action.TOGGLE_FAVORITE", OpenPlayerMediaLibraryService.CUSTOM_ACTION_TOGGLE_FAVORITE)
        assertEquals("org.openplayer.action.TOGGLE_SHUFFLE", OpenPlayerMediaLibraryService.CUSTOM_ACTION_TOGGLE_SHUFFLE)
        assertEquals("org.openplayer.action.CYCLE_REPEAT", OpenPlayerMediaLibraryService.CUSTOM_ACTION_CYCLE_REPEAT)
    }

    @Test
    fun testBrowseNodesHierarchyConstants() {
        assertEquals("openplayer_root", OpenPlayerMediaLibraryService.NODE_ROOT)
        assertEquals("tab_home", OpenPlayerMediaLibraryService.NODE_TAB_HOME)
        assertEquals("tab_shuffles", OpenPlayerMediaLibraryService.NODE_TAB_SHUFFLES)
        assertEquals("tab_library", OpenPlayerMediaLibraryService.NODE_TAB_LIBRARY)
        assertEquals("tab_offline", OpenPlayerMediaLibraryService.NODE_TAB_OFFLINE)
    }

    @Test
    fun testResolveMimeTypeMapping() {
        assertEquals("audio/mpeg", PlaybackEngine.resolveMimeType("mp3"))
        assertEquals("audio/mp4", PlaybackEngine.resolveMimeType("m4a"))
        assertEquals("audio/mp4", PlaybackEngine.resolveMimeType("mp4"))
        assertEquals("audio/mp4", PlaybackEngine.resolveMimeType("m4b"))
        assertEquals("audio/mp4a-latm", PlaybackEngine.resolveMimeType("aac"))
        assertEquals("audio/flac", PlaybackEngine.resolveMimeType("flac"))
        assertEquals("audio/ogg", PlaybackEngine.resolveMimeType("ogg"))
        assertEquals("audio/ogg", PlaybackEngine.resolveMimeType("opus"))
        assertEquals("audio/wav", PlaybackEngine.resolveMimeType("wav"))
        assertEquals("audio/webm", PlaybackEngine.resolveMimeType("webm"))
        assertEquals(null, PlaybackEngine.resolveMimeType(null))
        assertEquals(null, PlaybackEngine.resolveMimeType("unknown_format"))
    }

    @Test
    fun testIsContainerOrCodecError() {
        assertTrue(PlaybackEngine.isContainerOrCodecError(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertTrue(PlaybackEngine.isContainerOrCodecError(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
        assertTrue(PlaybackEngine.isContainerOrCodecError(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertTrue(PlaybackEngine.isContainerOrCodecError(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertTrue(PlaybackEngine.isContainerOrCodecError(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))

        assertFalse(PlaybackEngine.isContainerOrCodecError(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertFalse(PlaybackEngine.isContainerOrCodecError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertFalse(PlaybackEngine.isContainerOrCodecError(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
    }

    @Test
    fun testResolveRecentItemArtworkId() {
        // 1. Explicit artworkId preserved
        val albItem1 = org.openplayer.core.model.RecentlyPlayedItem(
            id = "alb_1",
            type = "ALBUM",
            title = "Discovery",
            artworkId = "art_cov_1"
        )
        assertEquals("art_cov_1", OpenPlayerMediaLibraryService.resolveRecentItemArtworkId(albItem1))

        // 2. ArtworkId is null, falls back to catalog album artwork
        val albItem2 = org.openplayer.core.model.RecentlyPlayedItem(
            id = "alb_2",
            type = "ALBUM",
            title = "Random Access Memories",
            artworkId = null
        )
        assertEquals("art_from_catalog", OpenPlayerMediaLibraryService.resolveRecentItemArtworkId(
            recent = albItem2,
            catalogAlbumArtworkId = "art_from_catalog",
            trackArtworkId = "art_from_track"
        ))

        // 3. ArtworkId equals id (non-cover ID), prefers catalog or track artwork
        val albItem3 = org.openplayer.core.model.RecentlyPlayedItem(
            id = "alb_3",
            type = "ALBUM",
            title = "Human After All",
            artworkId = "alb_3"
        )
        assertEquals("art_from_track_3", OpenPlayerMediaLibraryService.resolveRecentItemArtworkId(
            recent = albItem3,
            catalogAlbumArtworkId = null,
            trackArtworkId = "art_from_track_3"
        ))

        // 4. Playlist falls back to track artwork when playlist artworkId is null
        val plItem = org.openplayer.core.model.RecentlyPlayedItem(
            id = "pl_1",
            type = "PLAYLIST",
            title = "Road Trip",
            artworkId = null
        )
        assertEquals("art_track_pl", OpenPlayerMediaLibraryService.resolveRecentItemArtworkId(
            recent = plItem,
            catalogAlbumArtworkId = null,
            trackArtworkId = "art_track_pl"
        ))
    }

    @Test
    fun testQueueDrivenPlayerSupportsShuffleAndRepeatCommands() {
        val controller = PlaybackQueueController()
        val track1 = org.openplayer.core.model.Track(id = "t1", serverId = "srv1", title = "Track 1", artistName = "Artist", durationMs = 200000L)
        val track2 = org.openplayer.core.model.Track(id = "t2", serverId = "srv1", title = "Track 2", artistName = "Artist", durationMs = 180000L)
        controller.playTrackList(listOf(track1, track2))

        // Repeat mode cycling & setting
        assertEquals(org.openplayer.core.model.RepeatMode.OFF, controller.state.value.repeatMode)
        controller.setRepeatMode(org.openplayer.core.model.RepeatMode.REPEAT_ALL)
        assertEquals(org.openplayer.core.model.RepeatMode.REPEAT_ALL, controller.state.value.repeatMode)
        controller.setRepeatMode(org.openplayer.core.model.RepeatMode.REPEAT_ONE)
        assertEquals(org.openplayer.core.model.RepeatMode.REPEAT_ONE, controller.state.value.repeatMode)

        // Shuffle toggling
        kotlin.test.assertFalse(controller.state.value.shuffleEnabled)
        controller.setShuffleEnabled(true)
        assertTrue(controller.state.value.shuffleEnabled)
        controller.setShuffleEnabled(false)
        kotlin.test.assertFalse(controller.state.value.shuffleEnabled)
    }

    @Test
    fun testActiveJamStateForwardingToQueueController() {
        val controller = PlaybackQueueController()
        val initialState = controller.activeJamState.value
        kotlin.test.assertFalse(initialState.isActive)
        assertEquals(0, initialState.guestCount)

        val hostState = org.openplayer.core.model.JamSessionState(
            isActive = true,
            role = org.openplayer.core.model.JamRole.HOST_SPEAKER,
            participants = listOf(
                org.openplayer.core.model.JamParticipant(userId = "host", userName = "Host", deviceName = "Car", isHost = true, joinedAtEpochMs = 1000L),
                org.openplayer.core.model.JamParticipant(userId = "guest1", userName = "Guest 1", deviceName = "Phone", isHost = false, joinedAtEpochMs = 2000L)
            )
        )
        controller.updateActiveJamState(hostState)
        assertTrue(controller.activeJamState.value.isActive)
        assertEquals(1, controller.activeJamState.value.guestCount)
    }

    @Test
    fun testSessionRestorationPreservesPlayingStateOnAppStart() {
        val controller = PlaybackQueueController()
        val track = org.openplayer.core.model.Track(
            id = "t_10",
            serverId = "srv1",
            title = "1-0",
            artistName = "Bondage Fairies",
            albumTitle = "Bondage Fairies",
            durationMs = 209000L
        )
        val snapshot = org.openplayer.core.model.PlaybackStateSnapshot(
            queue = listOf(org.openplayer.core.model.QueueItem(queueItemId = "q1", track = track)),
            currentIndex = 0,
            isPlaying = true,
            positionMs = 43000L
        )
        val session = org.openplayer.core.model.SavedPlaybackSession(
            snapshot = snapshot,
            canonicalQueue = snapshot.queue,
            wasPlaying = true
        )

        // Simulate app start restoration
        controller.restoreSession(session)

        val restored = controller.state.value
        assertEquals("t_10", restored.currentTrack?.id)
        assertEquals(43000L, restored.positionMs)
        assertTrue(restored.isPlaying) // Playback resumes immediately on app start
    }

    @Test
    fun testPlaybackResumptionQueueSelectionFallback() {
        val controller = PlaybackQueueController()
        val track1 = org.openplayer.core.model.Track(id = "t1", serverId = "srv1", title = "Track 1", durationMs = 120000L)
        val track2 = org.openplayer.core.model.Track(id = "t2", serverId = "srv1", title = "Track 2", durationMs = 150000L)
        controller.playTrackList(listOf(track1, track2), startIndex = 1)
        controller.updatePlaybackPosition(25000L)

        // Queue has 2 tracks, currentIndex = 1, pos = 25000L
        val snapshot = controller.state.value
        assertEquals(2, snapshot.queue.size)
        assertEquals(1, snapshot.currentIndex)
        assertEquals(25000L, snapshot.positionMs)
        assertTrue(snapshot.isPlaying)
    }

    @Test
    fun testPlaylistTrackMediaIdParsing() {
        val mediaId = "playlist_pl_roadtrip_track_5_tr_123"
        assertTrue(mediaId.startsWith("playlist_"))
        val payload = mediaId.removePrefix("playlist_")
        val parts = payload.split("_track_", limit = 2)
        assertEquals("pl_roadtrip", parts[0])
        val trackPart = parts[1]
        val idx = trackPart.substringBefore("_").toIntOrNull()
        assertEquals(5, idx)
        val extractedTrackId = mediaId.substringAfter("_track_").substringAfter("_")
        assertEquals("tr_123", extractedTrackId)
    }

    @Test
    fun testPaginateListNeverExceedsPageSize() {
        val items = (1..120).map { "item_$it" }
        for (pageSize in listOf(1, 5, 10, 12, 20, 50)) {
            for (page in 0..15) {
                val paged = OpenPlayerMediaLibraryService.paginateList(items, page, pageSize)
                assertTrue(paged.size <= pageSize, "Paged size ${paged.size} exceeded pageSize $pageSize")
            }
        }
    }

    @Test
    fun testDemoMusicProviderCatalogAndAssetUris() {
        val demoConfig = org.openplayer.core.provider.DemoMusicProvider.demoServerConfig
        assertTrue(demoConfig.isDemo)
        assertEquals("openplayer-demo", demoConfig.serverId)

        val tracks = org.openplayer.core.provider.DemoMusicProvider.tracks
        assertEquals(8, tracks.size)
        val albums = org.openplayer.core.provider.DemoMusicProvider.albums
        assertEquals(4, albums.size)
        val artists = org.openplayer.core.provider.DemoMusicProvider.artists
        assertEquals(3, artists.size)
        val playlists = org.openplayer.core.provider.DemoMusicProvider.playlists
        assertEquals(2, playlists.size)

        for (track in tracks) {
            val audioUrl = org.openplayer.core.provider.DemoMusicProvider.buildAudioStreamUrl(
                demoConfig,
                track,
                org.openplayer.core.model.AudioStreamPreset.ORIGINAL_DIRECT
            )
            assertTrue(audioUrl.startsWith("asset:///demo/"))
            assertTrue(audioUrl.endsWith(".ogg"))
        }

        val albumArtUrl = org.openplayer.core.provider.DemoMusicProvider.buildArtworkUrl(demoConfig, "demo-alb-1", 512)
        assertEquals("asset:///demo/art_demo-alb-1.png", albumArtUrl)
    }

    @Test
    fun testSetupRequiredConstantsDefined() {
        assertEquals("node_setup_required", OpenPlayerMediaLibraryService.NODE_SETUP_REQUIRED)
        assertEquals("action_launch_setup", OpenPlayerMediaLibraryService.ACTION_LAUNCH_SETUP)
        assertEquals("org.openplayer.EXTRA_OPEN_SETUP", OpenPlayerMediaLibraryService.EXTRA_OPEN_SETUP)
    }

    @Test
    fun testRootTabDrawableResourcesMappedAndResourceUriBuilt() {
        assertEquals(
            R.drawable.ic_tab_mixes,
            OpenPlayerMediaLibraryService.tabDrawableResForNode(OpenPlayerMediaLibraryService.NODE_TAB_HOME)
        )
        assertEquals(
            R.drawable.ic_tab_shuffles,
            OpenPlayerMediaLibraryService.tabDrawableResForNode(OpenPlayerMediaLibraryService.NODE_TAB_SHUFFLES)
        )
        assertEquals(
            R.drawable.ic_tab_library,
            OpenPlayerMediaLibraryService.tabDrawableResForNode(OpenPlayerMediaLibraryService.NODE_TAB_LIBRARY)
        )
        assertEquals(
            R.drawable.ic_tab_offline,
            OpenPlayerMediaLibraryService.tabDrawableResForNode(OpenPlayerMediaLibraryService.NODE_TAB_OFFLINE)
        )
        assertNull(OpenPlayerMediaLibraryService.tabDrawableResForNode("unknown_tab"))
        assertEquals(
            "android.resource://org.openplayer/drawable/ic_tab_mixes",
            OpenPlayerMediaLibraryService.buildDrawableResourceUriString("org.openplayer", "drawable", "ic_tab_mixes")
        )
    }

    @Test
    fun testBuildCustomLayoutSpecsIncludesFavoriteShuffleAndRepeatAcrossStates() {
        val sampleTrack = Track(
            id = "t1",
            serverId = "s1",
            title = "Song",
            artistName = "Artist",
            albumTitle = "Album",
            durationMs = 180_000L,
            isFavorite = false
        )

        // When no track is active: fav & shuffle are disabled, repeat stays enabled
        val idleSpecs = OpenPlayerMediaLibraryService.buildCustomLayoutSpecs(
            currentTrack = null,
            shuffleEnabled = false,
            repeatMode = RepeatMode.OFF
        )
        assertEquals(3, idleSpecs.size)
        assertEquals(OpenPlayerMediaLibraryService.CUSTOM_ACTION_TOGGLE_FAVORITE, idleSpecs[0].action)
        assertFalse(idleSpecs[0].enabled)
        assertEquals(CommandButton.ICON_HEART_UNFILLED, idleSpecs[0].iconConstant)
        assertEquals(OpenPlayerMediaLibraryService.CUSTOM_ACTION_TOGGLE_SHUFFLE, idleSpecs[1].action)
        assertFalse(idleSpecs[1].enabled)
        assertEquals(CommandButton.ICON_SHUFFLE_OFF, idleSpecs[1].iconConstant)
        assertEquals(OpenPlayerMediaLibraryService.CUSTOM_ACTION_CYCLE_REPEAT, idleSpecs[2].action)
        assertTrue(idleSpecs[2].enabled)
        assertEquals(CommandButton.ICON_REPEAT_OFF, idleSpecs[2].iconConstant)

        // Active favorite track + Shuffle On + Repeat All
        val repeatAllSpecs = OpenPlayerMediaLibraryService.buildCustomLayoutSpecs(
            currentTrack = sampleTrack.copy(isFavorite = true),
            shuffleEnabled = true,
            repeatMode = RepeatMode.REPEAT_ALL
        )
        assertTrue(repeatAllSpecs[0].enabled)
        assertTrue(repeatAllSpecs[1].enabled)
        assertEquals(CommandButton.ICON_HEART_FILLED, repeatAllSpecs[0].iconConstant)
        assertEquals("Remove Favorite", repeatAllSpecs[0].displayName)
        assertEquals(CommandButton.ICON_SHUFFLE_ON, repeatAllSpecs[1].iconConstant)
        assertEquals("Shuffle On", repeatAllSpecs[1].displayName)
        assertEquals(CommandButton.ICON_REPEAT_ALL, repeatAllSpecs[2].iconConstant)
        assertEquals("Repeat All", repeatAllSpecs[2].displayName)

        // Podcast track disables shuffle toggle
        val podcastSpecs = OpenPlayerMediaLibraryService.buildCustomLayoutSpecs(
            currentTrack = sampleTrack.copy(genres = listOf("Podcast")),
            shuffleEnabled = false,
            repeatMode = RepeatMode.OFF
        )
        assertTrue(podcastSpecs[0].enabled)
        assertFalse(podcastSpecs[1].enabled)

        // Repeat One
        val repeatOneSpecs = OpenPlayerMediaLibraryService.buildCustomLayoutSpecs(
            currentTrack = sampleTrack,
            shuffleEnabled = false,
            repeatMode = RepeatMode.REPEAT_ONE
        )
        assertEquals(CommandButton.ICON_REPEAT_ONE, repeatOneSpecs[2].iconConstant)
        assertEquals("Repeat One", repeatOneSpecs[2].displayName)
    }

    @Test
    fun testCollectionActionParsingForAlbumsAndPlaylists() {
        val albShuffle = OpenPlayerMediaLibraryService.parseCollectionAction("action_album_shuffle_alb_42")
        assertNotNull(albShuffle)
        assertFalse(albShuffle.isPlaylist)
        assertEquals("alb_42", albShuffle.collectionId)
        assertTrue(albShuffle.shuffle)
        assertFalse(albShuffle.repeatAll)

        val albRepeat = OpenPlayerMediaLibraryService.parseCollectionAction("action_album_repeat_all_alb_42")
        assertNotNull(albRepeat)
        assertFalse(albRepeat.isPlaylist)
        assertEquals("alb_42", albRepeat.collectionId)
        assertFalse(albRepeat.shuffle)
        assertTrue(albRepeat.repeatAll)

        val plShuffle = OpenPlayerMediaLibraryService.parseCollectionAction("action_playlist_shuffle_pl_9")
        assertNotNull(plShuffle)
        assertTrue(plShuffle.isPlaylist)
        assertEquals("pl_9", plShuffle.collectionId)
        assertTrue(plShuffle.shuffle)
        assertFalse(plShuffle.repeatAll)

        val plRepeat = OpenPlayerMediaLibraryService.parseCollectionAction("action_playlist_repeat_all_pl_9")
        assertNotNull(plRepeat)
        assertTrue(plRepeat.isPlaylist)
        assertEquals("pl_9", plRepeat.collectionId)
        assertFalse(plRepeat.shuffle)
        assertTrue(plRepeat.repeatAll)

        assertNull(OpenPlayerMediaLibraryService.parseCollectionAction("album_alb_42"))
        assertNull(OpenPlayerMediaLibraryService.parseCollectionAction("playlist_pl_9_track_2_t1"))

        val parsedTrack = OpenPlayerMediaLibraryService.parseCollectionTrackPayload("pl_roadtrip_track_5_tr_123")
        assertEquals("pl_roadtrip", parsedTrack.first)
        assertEquals(5, parsedTrack.second)
    }

    @Test
    fun testQueueControllerRepeatAllPreservedAcrossPlayTrackList() {
        val queue = PlaybackQueueController()
        val tracks = listOf(
            Track(id = "t1", serverId = "s1", title = "One", artistName = "A", albumTitle = "Alb", durationMs = 1000L),
            Track(id = "t2", serverId = "s1", title = "Two", artistName = "A", albumTitle = "Alb", durationMs = 1000L)
        )
        queue.setRepeatMode(RepeatMode.REPEAT_ALL)
        queue.playTrackList(tracks, startIndex = 0, startShuffled = false)
        assertEquals(RepeatMode.REPEAT_ALL, queue.state.value.repeatMode)
        assertFalse(queue.state.value.shuffleEnabled)

        queue.playTrackList(tracks, startIndex = 0, startShuffled = true)
        assertEquals(RepeatMode.REPEAT_ALL, queue.state.value.repeatMode)
        assertTrue(queue.state.value.shuffleEnabled)
    }

    @Test
    fun testIsSingleTrackBrowseMediaIdClassification() {
        assertTrue(OpenPlayerMediaLibraryService.isSingleTrackBrowseMediaId("track_123"))
        assertTrue(OpenPlayerMediaLibraryService.isSingleTrackBrowseMediaId("offline_track_456"))
        assertTrue(OpenPlayerMediaLibraryService.isSingleTrackBrowseMediaId("album_alb1_track_2_t3"))
        assertTrue(OpenPlayerMediaLibraryService.isSingleTrackBrowseMediaId("playlist_pl1_track_0_t9"))

        assertFalse(OpenPlayerMediaLibraryService.isSingleTrackBrowseMediaId("album_alb1"))
        assertFalse(OpenPlayerMediaLibraryService.isSingleTrackBrowseMediaId("playlist_pl1"))
        assertFalse(OpenPlayerMediaLibraryService.isSingleTrackBrowseMediaId("action_album_shuffle_alb1"))
        assertFalse(OpenPlayerMediaLibraryService.isSingleTrackBrowseMediaId("action_full_library_shuffle"))
        assertFalse(OpenPlayerMediaLibraryService.isSingleTrackBrowseMediaId("genre_Rock"))
    }

    @Test
    fun testAutoAddPreservationStateHandlesPlayingPausedAndExpiry() {
        var nowMs = 1_000L
        val preservation = OpenPlayerMediaLibraryService.AutoAddPreservationState(
            clockMs = { nowMs },
            windowMs = 1_500L
        )

        // Initially inactive
        assertFalse(preservation.isActive())
        assertFalse(preservation.shouldSuppressSetMediaItems(listOf("t1")))
        assertEquals(
            OpenPlayerMediaLibraryService.AutoAddPlayAction.ALLOW,
            preservation.consumeOnPlayAttempt()
        )

        // Armed while paused: suppresses matching setMediaItems & keeps paused on synthetic play()
        preservation.arm(preservedTrackId = "t_paused", wasPlaying = false)
        assertTrue(preservation.isActive())
        assertTrue(preservation.shouldSuppressSetMediaItems(listOf("t_paused")))
        assertFalse(preservation.shouldSuppressSetMediaItems(listOf("other_track")))
        assertEquals(
            OpenPlayerMediaLibraryService.AutoAddPlayAction.SUPPRESS_KEEP_PAUSED,
            preservation.consumeOnPlayAttempt()
        )
        // Consumed after play attempt
        assertFalse(preservation.isActive())

        // Armed while playing: suppresses restart without stopping playback
        preservation.arm(preservedTrackId = "t_playing", wasPlaying = true)
        assertEquals(
            OpenPlayerMediaLibraryService.AutoAddPlayAction.SUPPRESS_KEEP_PLAYING,
            preservation.consumeOnPlayAttempt()
        )

        // Normal browse load (suppressPlay = false): suppresses duplicate setMediaItems echo while allowing play()
        preservation.arm(preservedTrackId = "t_normal", wasPlaying = true, suppressPlay = false)
        assertTrue(preservation.shouldSuppressSetMediaItems(listOf("t_normal")))
        assertEquals(
            OpenPlayerMediaLibraryService.AutoAddPlayAction.ALLOW,
            preservation.consumeOnPlayAttempt()
        )
        assertFalse(preservation.isActive())

        // Expires after timeout window
        preservation.arm(preservedTrackId = "t_expired", wasPlaying = false)
        nowMs += 2_000L
        assertFalse(preservation.isActive())
        assertEquals(
            OpenPlayerMediaLibraryService.AutoAddPlayAction.ALLOW,
            preservation.consumeOnPlayAttempt()
        )
    }

    @Test
    fun testResolveOffsetAdjustedPositionMs() {
        assertEquals(
            12_000L,
            PlaybackEngine.resolveOffsetAdjustedPositionMs(
                rawPositionMs = 12_000L,
                streamStartOffsetMs = 0L,
                durationMs = 200_000L
            )
        )
        assertEquals(
            105_000L,
            PlaybackEngine.resolveOffsetAdjustedPositionMs(
                rawPositionMs = 15_000L,
                streamStartOffsetMs = 90_000L,
                durationMs = 200_000L
            )
        )
        assertEquals(
            90_000L,
            PlaybackEngine.resolveOffsetAdjustedPositionMs(
                rawPositionMs = -500L,
                streamStartOffsetMs = 90_000L,
                durationMs = 200_000L
            )
        )
        assertEquals(
            200_000L,
            PlaybackEngine.resolveOffsetAdjustedPositionMs(
                rawPositionMs = 150_000L,
                streamStartOffsetMs = 90_000L,
                durationMs = 200_000L
            )
        )
        assertEquals(
            115_000L,
            PlaybackEngine.resolveOffsetAdjustedPositionMs(
                rawPositionMs = 25_000L,
                streamStartOffsetMs = 90_000L,
                durationMs = 0L
            )
        )
    }

    @Test
    fun testPeriodicSyncPolicyEnforces24HourFullReconcileFloor() {
        val oneDayMs = 24L * 60L * 60L * 1000L
        assertEquals(oneDayMs, CatalogSyncCoordinator.MIN_FULL_AUTO_SYNC_INTERVAL_MS)

        assertEquals(
            oneDayMs,
            PeriodicSyncPolicy(fullReconcileIntervalMs = 60_000L).effectiveFullReconcileIntervalMs
        )
        assertEquals(
            oneDayMs,
            PeriodicSyncPolicy(fullReconcileIntervalMs = 0L).effectiveFullReconcileIntervalMs
        )

        val sevenDaysMs = 7L * oneDayMs
        assertEquals(
            sevenDaysMs,
            PeriodicSyncPolicy(fullReconcileIntervalMs = sevenDaysMs).effectiveFullReconcileIntervalMs
        )
    }

    @Test
    fun testForwardingPlayerListenerDeclaresAndForwardsAllPlayerListenerMethods() {
        val declaredOnWrapper = OpenPlayerMediaLibraryService.ForwardingPlayerListener::class.java
            .declaredMethods
            .map { method ->
                method.name + "(" + method.parameterTypes.joinToString(",") { it.name } + ")"
            }
            .toSet()

        val expectedFromInterface = Player.Listener::class.java
            .methods
            .filter { it.declaringClass == Player.Listener::class.java }
            .map { method ->
                method.name + "(" + method.parameterTypes.joinToString(",") { it.name } + ")"
            }

        val missing = expectedFromInterface.filterNot { it in declaredOnWrapper }
        assertTrue(
            missing.isEmpty(),
            "ForwardingPlayerListener must explicitly override every Player.Listener method so Java default methods are never dropped. Missing: $missing"
        )

        val recorded = mutableListOf<String>()
        val delegate = Proxy.newProxyInstance(
            Player.Listener::class.java.classLoader,
            arrayOf(Player.Listener::class.java)
        ) { _, method, args ->
            val argDesc = args?.joinToString(",") { arg ->
                when (arg) {
                    null -> "null"
                    is Number, is Boolean, is String -> arg.toString()
                    else -> arg::class.java.simpleName
                }
            }.orEmpty()
            recorded.add("${method.name}($argDesc)")
            null
        } as Player.Listener

        var commandsTransformed = false
        val wrapper = OpenPlayerMediaLibraryService.ForwardingPlayerListener(
            delegate = delegate,
            onAvailableCommandsTransform = { cmds ->
                commandsTransformed = true
                cmds
            }
        )

        wrapper.onPlaybackStateChanged(Player.STATE_READY)
        wrapper.onIsPlayingChanged(true)
        wrapper.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        wrapper.onIsLoadingChanged(false)
        wrapper.onRepeatModeChanged(Player.REPEAT_MODE_ALL)
        wrapper.onShuffleModeEnabledChanged(true)
        wrapper.onAudioSessionIdChanged(42)
        wrapper.onVolumeChanged(0.75f)
        wrapper.onAvailableCommandsChanged(Player.Commands.EMPTY)

        assertTrue(commandsTransformed)
        assertTrue(recorded.contains("onPlaybackStateChanged(${Player.STATE_READY})"))
        assertTrue(recorded.contains("onIsPlayingChanged(true)"))
        assertTrue(recorded.contains("onPlayWhenReadyChanged(true,${Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST})"))
        assertTrue(recorded.contains("onIsLoadingChanged(false)"))
        assertTrue(recorded.contains("onRepeatModeChanged(${Player.REPEAT_MODE_ALL})"))
        assertTrue(recorded.contains("onShuffleModeEnabledChanged(true)"))
        assertTrue(recorded.contains("onAudioSessionIdChanged(42)"))
        assertTrue(recorded.contains("onVolumeChanged(0.75)"))
        assertTrue(recorded.any { it.startsWith("onAvailableCommandsChanged(") })
    }

    @Test
    fun testEnforceSingleItemPlaybackModesResetsRepeatAndShuffleAndSkipsRedundantWrites() {
        var repeatMode = Player.REPEAT_MODE_ALL
        var shuffleEnabled = true
        var repeatSetterCalls = 0
        var shuffleSetterCalls = 0

        val proxyPlayer = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getRepeatMode" -> repeatMode
                "setRepeatMode" -> {
                    repeatSetterCalls++
                    repeatMode = args?.get(0) as Int
                    null
                }
                "getShuffleModeEnabled" -> shuffleEnabled
                "setShuffleModeEnabled" -> {
                    shuffleSetterCalls++
                    shuffleEnabled = args?.get(0) as Boolean
                    null
                }
                else -> null
            }
        } as Player

        PlaybackEngine.enforceSingleItemPlaybackModes(proxyPlayer)
        assertEquals(Player.REPEAT_MODE_OFF, repeatMode)
        assertFalse(shuffleEnabled)
        assertEquals(1, repeatSetterCalls)
        assertEquals(1, shuffleSetterCalls)

        // Second pass with REPEAT_MODE_OFF / false must not invoke setters redundantly
        PlaybackEngine.enforceSingleItemPlaybackModes(proxyPlayer)
        assertEquals(1, repeatSetterCalls)
        assertEquals(1, shuffleSetterCalls)

        // REPEAT_MODE_ONE also resets to REPEAT_MODE_OFF
        repeatMode = Player.REPEAT_MODE_ONE
        PlaybackEngine.enforceSingleItemPlaybackModes(proxyPlayer)
        assertEquals(Player.REPEAT_MODE_OFF, repeatMode)
        assertEquals(2, repeatSetterCalls)
    }

    @Test
    fun testForwardingPlayerListenerTransformsRepeatAndShuffleModes() {
        val observedRepeats = mutableListOf<Int>()
        val observedShuffles = mutableListOf<Boolean>()
        val recordedOther = mutableListOf<String>()

        val delegate = Proxy.newProxyInstance(
            Player.Listener::class.java.classLoader,
            arrayOf(Player.Listener::class.java)
        ) { _, method, args ->
            when (method.name) {
                "onRepeatModeChanged" -> observedRepeats.add(args?.get(0) as Int)
                "onShuffleModeEnabledChanged" -> observedShuffles.add(args?.get(0) as Boolean)
                else -> recordedOther.add(method.name)
            }
            null
        } as Player.Listener

        var queueRepeat = Player.REPEAT_MODE_ALL
        var queueShuffle = true

        val wrapper = OpenPlayerMediaLibraryService.ForwardingPlayerListener(
            delegate = delegate,
            onRepeatModeTransform = { queueRepeat },
            onShuffleModeTransform = { queueShuffle }
        )

        wrapper.onRepeatModeChanged(Player.REPEAT_MODE_OFF)
        wrapper.onShuffleModeEnabledChanged(false)
        wrapper.onPlaybackStateChanged(Player.STATE_READY)

        assertEquals(listOf(Player.REPEAT_MODE_ALL), observedRepeats)
        assertEquals(listOf(true), observedShuffles)
        assertTrue(recordedOther.contains("onPlaybackStateChanged"))
    }

    @Test
    fun testResolveBrowseTrackArtworkIdAddsFavoriteBadgeOnlyWhenFavorited() {
        val baseTrack = Track(
            id = "trk_1",
            serverId = "srv_1",
            title = "Track",
            artistName = "Artist",
            albumId = "alb_1",
            artworkId = "art_1",
            isFavorite = false
        )
        assertEquals("art_1", OpenPlayerMediaLibraryService.resolveBrowseTrackArtworkId(baseTrack))
        assertEquals(
            "favbadge_art_1",
            OpenPlayerMediaLibraryService.resolveBrowseTrackArtworkId(baseTrack.copy(isFavorite = true))
        )

        val albumFallbackFav = baseTrack.copy(artworkId = null, isFavorite = true)
        assertEquals("favbadge_alb_1", OpenPlayerMediaLibraryService.resolveBrowseTrackArtworkId(albumFallbackFav))

        val idFallbackFav = baseTrack.copy(artworkId = " ", albumId = null, isFavorite = true)
        assertEquals("favbadge_trk_1", OpenPlayerMediaLibraryService.resolveBrowseTrackArtworkId(idFallbackFav))
    }

    @Test
    fun testCollectBrowseNodesToNotifyIncludesCorePlaylistsAndBrowsedCollections() {
        val nodes = OpenPlayerMediaLibraryService.collectBrowseNodesToNotify(
            playlistIds = listOf("pl_1", "pl_2", "", "pl_1"),
            browsedCollectionNodes = listOf("album_a1", "playlist_pl_1", "artist_ar1", "album_a1", " ")
        )

        assertTrue(nodes.contains(OpenPlayerMediaLibraryService.NODE_ROOT))
        assertTrue(nodes.contains(OpenPlayerMediaLibraryService.NODE_TAB_HOME))
        assertTrue(nodes.contains(OpenPlayerMediaLibraryService.NODE_TAB_OFFLINE))
        assertTrue(nodes.contains(OpenPlayerMediaLibraryService.NODE_ALBUMS))
        assertTrue(nodes.contains("playlist_pl_1"))
        assertTrue(nodes.contains("playlist_pl_2"))
        assertTrue(nodes.contains("album_a1"))
        assertTrue(nodes.contains("artist_ar1"))
        assertEquals(1, nodes.count { it == "playlist_pl_1" })
        assertEquals(1, nodes.count { it == "album_a1" })
    }
}
