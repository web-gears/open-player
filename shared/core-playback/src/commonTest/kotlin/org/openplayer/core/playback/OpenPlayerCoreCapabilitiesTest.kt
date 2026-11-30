package org.openplayer.core.playback

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.database.OpenPlayerCatalogRepository
import org.openplayer.core.model.*
import org.openplayer.core.provider.*
import kotlin.test.*

class OpenPlayerCoreCapabilitiesTest {

    private val sampleTracks = listOf(
        Track(
            id = "t1",
            serverId = "s1",
            title = "Track One",
            albumId = "alb1",
            artistId = "art1",
            artistName = "Daft Punk",
            trackNumber = 1,
            discNumber = 1,
            releaseYear = 1977,
            genres = listOf("Rock", "Classic"),
            isFavorite = false,
            playCount = 5,
            communityRating = 7.0f,
            replayGain = ReplayGainInfo(trackGainDb = -6.0f, albumGainDb = -4.0f)
        ),
        Track(
            id = "t2",
            serverId = "s1",
            title = "Track Two",
            albumId = "alb1",
            artistId = "art1",
            artistName = "Daft Punk",
            trackNumber = 2,
            discNumber = 1,
            releaseYear = 1984,
            genres = listOf("Synthwave"),
            isFavorite = true,
            playCount = 120,
            communityRating = 9.8f,
            replayGain = ReplayGainInfo(trackGainDb = -3.0f, albumGainDb = -4.0f)
        ),
        Track(
            id = "t3",
            serverId = "s1",
            title = "Track Three",
            albumId = "alb2",
            artistId = "art1",
            artistName = "Daft Punk",
            trackNumber = 1,
            discNumber = 1,
            releaseYear = 2016,
            genres = listOf("Synthwave", "Electronic"),
            isFavorite = true,
            playCount = 40,
            communityRating = 8.9f
        )
    )

    @Test
    fun playFromParticularTrackInAlbumAndPreserveQueueOrder() {
        val controller = PlaybackQueueController()
        controller.playTrackList(
            tracks = sampleTracks,
            startIndex = 1, // Start at Track 2 ("t2")
            startShuffled = false,
            sourceType = QueueSourceType.ALBUM,
            sourceTitle = "Test Album"
        )

        val state = controller.state.value
        assertEquals(3, state.queue.size)
        assertEquals(1, state.currentIndex)
        assertEquals("t2", state.currentTrack?.id)

        // Previous returns to Track 1 ("t1")
        controller.skipToPrevious()
        assertEquals("t1", controller.state.value.currentTrack?.id)

        // Next goes to "t2" then "t3"
        controller.skipToNext()
        assertEquals("t2", controller.state.value.currentTrack?.id)
        controller.skipToNext()
        assertEquals("t3", controller.state.value.currentTrack?.id)
    }

    @Test
    fun togglingShuffleKeepsCurrentPlayingTrackAnchored() {
        val controller = PlaybackQueueController()
        controller.playTrackList(sampleTracks, startIndex = 1, startShuffled = false)
        assertEquals("t2", controller.state.value.currentTrack?.id)

        controller.setShuffleEnabled(true)
        assertTrue(controller.state.value.shuffleEnabled)
        assertEquals(0, controller.state.value.currentIndex)
        assertEquals("t2", controller.state.value.currentTrack?.id)
        assertEquals(3, controller.state.value.queue.size)

        // Turning shuffle off restores canonical album position (index 1)
        controller.setShuffleEnabled(false)
        assertFalse(controller.state.value.shuffleEnabled)
        assertEquals(1, controller.state.value.currentIndex)
        assertEquals("t2", controller.state.value.currentTrack?.id)
    }

    @Test
    fun startShuffledRandomizesFirstTrackInsteadOfAnchoringIndexZero() {
        // Create 20 tracks
        val tracks = (1..20).map { i ->
            Track(
                id = "t$i",
                serverId = "s1",
                title = "Track $i",
                albumId = "alb1",
                artistId = "art1",
                artistName = "Artist",
                trackNumber = i,
                discNumber = 1
            )
        }
        val firstTrackIds = mutableSetOf<String>()
        for (seed in 1..30) {
            val random = kotlin.random.Random(seed)
            val controller = PlaybackQueueController(random)
            controller.playTrackList(tracks, startShuffled = true)
            val firstTrack = controller.state.value.currentTrack
            assertNotNull(firstTrack)
            firstTrackIds.add(firstTrack.id)
        }
        // Over 30 trials with different seeds, the first track must vary and not be stuck on "t1"
        assertTrue(firstTrackIds.size > 5, "Expected various starting tracks, but got: $firstTrackIds")
        assertFalse(firstTrackIds.size == 1 && firstTrackIds.contains("t1"))
    }

    @Test
    fun genreDecadeAndArtistBestOfShufflesWorkCorrectly() = runTest {
        val repo = OpenPlayerCatalogRepository()
        repo.upsertCatalogBatch(tracks = sampleTracks)

        val seventies = repo.getDecadeShuffle(setOf(1970))
        assertEquals(1, seventies.size)
        assertEquals("t1", seventies.first().id)

        val synthwave = repo.getGenreShuffle(setOf("synthwave"))
        assertEquals(2, synthwave.size)

        // Artist "Best Of" should rank t2 first (favorite + highest playCount 120 + 9.8 rating), then t3, then t1
        val bestOf = repo.getArtistBestOf("art1", shuffleTopTracks = false)
        assertEquals(listOf("t2", "t3", "t1"), bestOf.map { it.id })
    }

    @Test
    fun smartAlbumCrossfadeSkipsConsecutiveAlbumTracksAndAppliesOtherwise() {
        val dsp = DspConfig(crossfadeDurationSeconds = 5, smartAlbumCrossfade = true)
        // t1 -> t2 are Track 1 and Track 2 on the same album ("alb1")
        assertFalse(dsp.shouldCrossfade(sampleTracks[0], sampleTracks[1], isShuffling = false))
        // When shuffling, crossfade SHOULD apply even if they happen to be from the same album
        assertTrue(dsp.shouldCrossfade(sampleTracks[0], sampleTracks[1], isShuffling = true))
        // Different albums ("alb1" -> "alb2") should crossfade
        assertTrue(dsp.shouldCrossfade(sampleTracks[1], sampleTracks[2], isShuffling = false))
    }

    @Test
    fun dualTierCacheEvictsRollingLruButProtectsPinnedTracks() = runTest {
        val cache = DualTierCacheManager(
            StreamingQualityConfig(rollingCacheMaxBytes = 10_000_000L) // 10 MB rolling cap
        )

        // Pin track t1 (8 MB) - should NEVER count toward or be evicted by rolling LRU
        cache.pinTracksOffline(listOf(sampleTracks[0]), PinTargetType.FAVORITES_COLLECTION)

        // Add t2 (6 MB) and t3 (6 MB) to rolling cache -> total 12 MB > 10 MB cap -> t2 should be evicted
        cache.recordRollingCacheEntry(sampleTracks[1], "/cache/t2.ogg", 6_000_000L, AudioStreamPreset.BALANCED_192)
        cache.recordRollingCacheEntry(sampleTracks[2], "/cache/t3.ogg", 6_000_000L, AudioStreamPreset.BALANCED_192)

        val entries = cache.entriesByTrackId.value
        assertTrue("t1" in entries, "Pinned track t1 must remain protected")
        assertEquals(CacheTier.PINNED_PERMANENT, entries["t1"]?.tier)
        assertFalse("t2" in entries, "Oldest rolling track t2 should be evicted when exceeding rolling cap")
        assertTrue("t3" in entries, "Newest rolling track t3 should remain in cache")
    }

    @Test
    fun dualTierCacheEnforcesRollingTrackCountAndOverallStorageLimits() = runTest {
        val cache = DualTierCacheManager(
            StreamingQualityConfig(
                maxOverallCacheBytes = 50_000_000L,
                rollingCacheMaxBytes = 50_000_000L,
                rollingCacheMaxTrackCount = 2
            )
        )

        cache.recordRollingCacheEntry(sampleTracks[0], "/cache/t1.ogg", 3_000_000L, AudioStreamPreset.BALANCED_192)
        cache.recordRollingCacheEntry(sampleTracks[1], "/cache/t2.ogg", 3_000_000L, AudioStreamPreset.BALANCED_192)
        cache.recordRollingCacheEntry(sampleTracks[2], "/cache/t3.ogg", 3_000_000L, AudioStreamPreset.BALANCED_192)

        // Because rollingCacheMaxTrackCount = 2, oldest rolling track t1 must be evicted
        assertEquals(2, cache.rollingCacheTrackCount())
        assertFalse("t1" in cache.entriesByTrackId.value)
        assertTrue("t2" in cache.entriesByTrackId.value)
        assertTrue("t3" in cache.entriesByTrackId.value)
    }

    @Test
    fun albumAndPlaylistPinningDownloadsImmediatelyAndReferenceCountsSharedTracks() = runTest {
        val cache = DualTierCacheManager(
            StreamingQualityConfig(
                maxOverallCacheBytes = 100_000_000L,
                rollingCacheMaxBytes = 50_000_000L,
                rollingCacheMaxTrackCount = 50
            )
        )
        val downloadedPaths = mutableListOf<String>()
        val deletedPaths = mutableListOf<String>()
        cache.registerFileStore(
            cacheDirectoryProvider = { "/offline" },
            trackDownloader = { _, targetFilePath, _ ->
                downloadedPaths.add(targetFilePath)
                5_000_000L
            },
            fileDeleter = { path ->
                deletedPaths.add(path)
            }
        )

        // Pin Album "alb1" containing t1 and t2 -> should store both immediately without waiting for streaming
        cache.pinTracksOffline(
            tracks = listOf(sampleTracks[0], sampleTracks[1]),
            targetType = PinTargetType.ALBUM,
            targetId = "alb1"
        )
        assertTrue("alb1" in cache.pinnedAlbums.value)
        assertEquals(2, cache.pinnedCacheTrackCount())

        // Pin Playlist "pl1" containing t2 (shared with alb1) and t3 -> 3 total unique pinned tracks
        cache.pinTracksOffline(
            tracks = listOf(sampleTracks[1], sampleTracks[2]),
            targetType = PinTargetType.PLAYLIST,
            targetId = "pl1"
        )
        assertTrue("pl1" in cache.pinnedPlaylists.value)
        assertEquals(3, cache.pinnedCacheTrackCount())

        // Unpin Album "alb1" -> t1 is only in alb1 so it is removed, while t2 is still in pl1 so it stays pinned!
        cache.unpinAlbum("alb1")
        assertFalse("alb1" in cache.pinnedAlbums.value)
        assertFalse("t1" in cache.entriesByTrackId.value)
        assertTrue("t2" in cache.entriesByTrackId.value)
        assertTrue("t3" in cache.entriesByTrackId.value)
        assertTrue("/offline/t1.audio" in deletedPaths)

        // Clear all cached playlists -> removes pl1 and cleans up t2 and t3
        cache.clearAllPinnedPlaylists()
        assertTrue(cache.pinnedPlaylists.value.isEmpty())
        assertTrue(cache.entriesByTrackId.value.isEmpty())
    }

    @Test
    fun searchCatalogMatchesTitlesArtistsAlbumsGenres() = runTest {
        val repo = OpenPlayerCatalogRepository()
        repo.upsertCatalogBatch(tracks = sampleTracks)

        // Title search
        val byTitle = repo.searchCatalog("One")
        assertEquals(1, byTitle.size)
        assertEquals("t1", byTitle.first().id)

        // Artist search
        val byArtist = repo.searchCatalog("Daft Punk")
        assertEquals(3, byArtist.size)

        // Genre search
        val byGenre = repo.searchCatalog("Electronic")
        assertEquals(1, byGenre.size)
        assertEquals("t3", byGenre.first().id)

        // Empty query returns all tracks
        val all = repo.searchCatalog("")
        assertEquals(3, all.size)
    }

    @Test
    fun favoriteToggleUpdatesQueueAndMaintainsOrder() = runTest {
        val controller = PlaybackQueueController()
        controller.playTrackList(sampleTracks, startIndex = 0)
        assertFalse(controller.state.value.queue[0].track.isFavorite)

        // Toggle favorite on track t1
        controller.updateTrackFavorite("t1", isFavorite = true)
        assertTrue(controller.state.value.queue[0].track.isFavorite)
        assertTrue(controller.state.value.currentTrack?.isFavorite == true)

        // Toggle back off
        controller.updateTrackFavorite("t1", isFavorite = false)
        assertFalse(controller.state.value.queue[0].track.isFavorite)
        assertFalse(controller.state.value.currentTrack?.isFavorite == true)
    }

    @Test
    fun repeatModeCyclesCorrectlyThroughOffAllOne() {
        val controller = PlaybackQueueController()
        assertEquals(RepeatMode.OFF, controller.state.value.repeatMode)

        val mode1 = controller.cycleRepeatMode()
        assertEquals(RepeatMode.REPEAT_ALL, mode1)
        assertEquals(RepeatMode.REPEAT_ALL, controller.state.value.repeatMode)

        val mode2 = controller.cycleRepeatMode()
        assertEquals(RepeatMode.REPEAT_ONE, mode2)
        assertEquals(RepeatMode.REPEAT_ONE, controller.state.value.repeatMode)

        val mode3 = controller.cycleRepeatMode()
        assertEquals(RepeatMode.OFF, mode3)
        assertEquals(RepeatMode.OFF, controller.state.value.repeatMode)
    }

    @Test
    fun playbackResumptionFallbackLoadsShuffleWhenQueueIsEmpty() {
        val controller = PlaybackQueueController()
        assertEquals(0, controller.state.value.queue.size)

        // Simulate resumption fallback logic
        val fallbackTracks = sampleTracks.shuffled()
        controller.playTrackList(
            tracks = fallbackTracks,
            startShuffled = true,
            sourceType = QueueSourceType.FULL_LIBRARY_SHUFFLE,
            sourceTitle = "Resumed Shuffle"
        )

        val state = controller.state.value
        assertEquals(3, state.queue.size)
        assertTrue(state.isPlaying)
        assertNotNull(state.currentTrack)
        assertEquals(QueueSourceType.FULL_LIBRARY_SHUFFLE, state.sourceType)
    }

    @Test
    fun sessionPersisterSavesQueueStateAndPosition() {
        val controller = PlaybackQueueController()
        var savedSession: SavedPlaybackSession? = null
        var savedPos: Long = -1L

        controller.registerSessionPersister(
            sessionPersister = { savedSession = it },
            positionPersister = { savedPos = it },
            loadInitial = { null }
        )

        controller.playTrackList(
            tracks = sampleTracks,
            startIndex = 1,
            sourceType = QueueSourceType.ALBUM,
            sourceTitle = "Daft Punk Discovery"
        )

        assertNotNull(savedSession)
        assertEquals(3, savedSession?.snapshot?.queue?.size)
        assertEquals(1, savedSession?.snapshot?.currentIndex)
        assertEquals("t2", savedSession?.snapshot?.currentTrack?.id)
        assertTrue(savedSession?.wasPlaying == true)
        assertEquals("Daft Punk Discovery", savedSession?.snapshot?.sourceTitle)

        // Live position updates
        controller.updatePlaybackPosition(45_000L)
        assertEquals(45_000L, savedPos)
        assertEquals(45_000L, controller.state.value.positionMs)

        // Pause saves wasPlaying = false
        controller.pause()
        assertFalse(controller.state.value.isPlaying)
        assertEquals(false, savedSession?.wasPlaying)

        // Clear clears session
        controller.clear()
        assertNull(savedSession)
        assertEquals(0, controller.state.value.queue.size)
    }

    @Test
    fun restoreSessionRestoresTrackTimestampAndPlaybackState() {
        val controller = PlaybackQueueController()
        val snapshot = PlaybackStateSnapshot(
            queue = sampleTracks.mapIndexed { i, t -> QueueItem(queueItemId = "q-$i", track = t) },
            currentIndex = 1,
            isPlaying = false,
            positionMs = 32_500L,
            sourceType = QueueSourceType.ALBUM,
            sourceTitle = "Restored Album"
        )
        val session = SavedPlaybackSession(
            snapshot = snapshot,
            canonicalQueue = snapshot.queue,
            wasPlaying = true
        )

        // Restore session with wasPlaying = true
        controller.restoreSession(session)

        val state = controller.state.value
        assertEquals(3, state.queue.size)
        assertEquals(1, state.currentIndex)
        assertEquals("t2", state.currentTrack?.id)
        assertEquals(32_500L, state.positionMs)
        assertTrue(state.isPlaying) // Resumes playback!
        assertEquals("Restored Album", state.sourceTitle)
    }

    @Test
    fun restoreSessionRestoresPausedStateWhenWasNotPlaying() {
        val controller = PlaybackQueueController()
        val snapshot = PlaybackStateSnapshot(
            queue = sampleTracks.mapIndexed { i, t -> QueueItem(queueItemId = "q-$i", track = t) },
            currentIndex = 2,
            isPlaying = false,
            positionMs = 12_000L
        )
        val session = SavedPlaybackSession(
            snapshot = snapshot,
            canonicalQueue = snapshot.queue,
            wasPlaying = false
        )

        controller.restoreSession(session)

        val state = controller.state.value
        assertEquals(3, state.queue.size)
        assertEquals(2, state.currentIndex)
        assertEquals("t3", state.currentTrack?.id)
        assertEquals(12_000L, state.positionMs)
        assertFalse(state.isPlaying) // Stays paused ready to play
    }

    @Test
    fun pauseAndPlayWithPositionUpdatesStateAtomically() {
        val controller = PlaybackQueueController()
        var savedPos: Long = -1L
        controller.registerSessionPersister(
            sessionPersister = {},
            positionPersister = { savedPos = it },
            loadInitial = { null }
        )

        controller.playTrackList(tracks = sampleTracks, startIndex = 0)
        assertTrue(controller.state.value.isPlaying)

        // Pause with position updates isPlaying and positionMs in a single atomic update
        controller.pause(positionMs = 75_000L)
        assertFalse(controller.state.value.isPlaying)
        assertEquals(75_000L, controller.state.value.positionMs)
        assertEquals(75_000L, savedPos)

        // Play with position resumes at given position
        controller.play(positionMs = 80_000L)
        assertTrue(controller.state.value.isPlaying)
        assertEquals(80_000L, controller.state.value.positionMs)
        assertEquals(80_000L, savedPos)
    }

    @Test
    fun podcastsAreDetectedByGenreAndExcludedFromShuffledMixes() = runTest {
        val podcastTrack = Track(
            id = "pod1",
            serverId = "s1",
            title = "Episode 42: Kotlin Architecture",
            albumId = "show1",
            albumTitle = "Tech Daily",
            artistId = "host1",
            artistName = "Tech Podcast Network",
            trackNumber = 42,
            discNumber = 1,
            releaseYear = 2024,
            durationMs = 45 * 60 * 1000L,
            genres = listOf("Technology", "Podcast")
        )
        assertTrue(podcastTrack.isPodcast)
        assertFalse(sampleTracks[0].isPodcast)

        val repo = OpenPlayerCatalogRepository()
        repo.upsertCatalogBatch(tracks = sampleTracks + podcastTrack)

        // Full library shuffle MUST exclude podcasts
        val fullShuffle = repo.getFullLibraryShuffle(limit = 100)
        assertTrue(fullShuffle.none { it.isPodcast })
        assertEquals(3, fullShuffle.size)

        // Decade shuffle MUST exclude podcasts
        val decadeShuffle = repo.getDecadeShuffle(setOf(2020))
        assertTrue(decadeShuffle.none { it.isPodcast })

        // Direct catalog search and raw track listing MUST still include podcasts for explicit access
        val allTracks = repo.getTracks()
        assertTrue(allTracks.any { it.id == "pod1" })
        val search = repo.searchCatalog("Kotlin Architecture")
        assertEquals(1, search.size)
        assertEquals("pod1", search.first().id)
    }

    @Test
    fun podcastsAreNotShuffledWhenExplicitlyPlayed() {
        val controller = PlaybackQueueController()
        val pod1 = Track(
            id = "pod1",
            serverId = "s1",
            title = "Episode 1",
            genres = listOf("Podcast"),
            trackNumber = 1
        )
        val pod2 = Track(
            id = "pod2",
            serverId = "s1",
            title = "Episode 2",
            genres = listOf("Podcast"),
            trackNumber = 2
        )
        val podcastEpisodes = listOf(pod1, pod2)

        // Explicitly starting playback with startShuffled = true MUST be overridden to false
        controller.playTrackList(tracks = podcastEpisodes, startIndex = 0, startShuffled = true)
        assertFalse(controller.state.value.shuffleEnabled)
        assertEquals(listOf("pod1", "pod2"), controller.state.value.queue.map { it.track.id })

        // Attempting to toggle shuffle on active podcast playback MUST be ignored
        controller.setShuffleEnabled(true)
        assertFalse(controller.state.value.shuffleEnabled)
        assertEquals(listOf("pod1", "pod2"), controller.state.value.queue.map { it.track.id })

        // Standard music tracks DO shuffle when requested
        controller.playTrackList(tracks = sampleTracks, startIndex = 0, startShuffled = true)
        assertTrue(controller.state.value.shuffleEnabled)
    }

    @Test
    fun audiobooksAreDetectedAndTreatedTheSameAsPodcasts() = runTest {
        val audiobook1 = Track(
            id = "ab1",
            serverId = "s1",
            title = "Chapter 1",
            genres = listOf("Audio-Book"),
            trackNumber = 1
        )
        val audiobook2 = Track(
            id = "ab2",
            serverId = "s1",
            title = "Chapter 2",
            genres = listOf("Sci-Fi"),
            container = "m4b",
            trackNumber = 2
        )
        val audiobook3 = Track(
            id = "ab3",
            serverId = "s1",
            title = "Chapter 3",
            genres = listOf("Audio Books"),
            trackNumber = 3
        )

        assertTrue(audiobook1.isAudiobook)
        assertTrue(audiobook1.isPodcast)
        assertTrue(audiobook2.isAudiobook)
        assertTrue(audiobook2.isPodcast)
        assertTrue(audiobook3.isAudiobook)
        assertTrue(audiobook3.isPodcast)

        val repo = OpenPlayerCatalogRepository()
        repo.upsertCatalogBatch(tracks = sampleTracks + listOf(audiobook1, audiobook2, audiobook3))

        // Full library shuffle MUST exclude audiobooks
        val fullShuffle = repo.getFullLibraryShuffle(limit = 100)
        assertTrue(fullShuffle.none { it.isPodcast })
        assertEquals(3, fullShuffle.size)

        // Queue controller must enforce sequential playback on audiobooks
        val controller = PlaybackQueueController()
        controller.playTrackList(listOf(audiobook1, audiobook2), startShuffled = true)
        assertFalse(controller.state.value.shuffleEnabled)
        assertEquals(listOf("ab1", "ab2"), controller.state.value.queue.map { it.track.id })

        // Shuffling must be blocked
        controller.setShuffleEnabled(true)
        assertFalse(controller.state.value.shuffleEnabled)
    }

    @Test
    fun favoriteAndLibraryShufflesSkipPodcastsAndAudiobooks() = runTest {
        val favMusic1 = sampleTracks[0].copy(id = "fav-m1", isFavorite = true)
        val favMusic2 = sampleTracks[1].copy(id = "fav-m2", isFavorite = true)
        val nonFavMusic = sampleTracks[2].copy(id = "nonfav-m3", isFavorite = false)
        val favPodcast = Track(
            id = "fav-pod",
            serverId = "s1",
            title = "Starred Podcast Episode",
            genres = listOf("Podcast"),
            isFavorite = true
        )
        val favAudiobookGenre = Track(
            id = "fav-ab-genre",
            serverId = "s1",
            title = "Starred Audiobook Chapter",
            genres = listOf("Audiobook"),
            isFavorite = true
        )
        val favAudiobookM4b = Track(
            id = "fav-ab-m4b",
            serverId = "s1",
            title = "Starred M4B Chapter",
            container = "m4b",
            isFavorite = true
        )

        val repo = OpenPlayerCatalogRepository()
        repo.upsertCatalogBatch(
            tracks = listOf(favMusic1, favMusic2, nonFavMusic, favPodcast, favAudiobookGenre, favAudiobookM4b)
        )

        val favShuffle = repo.getFavoriteShuffle()
        assertEquals(setOf("fav-m1", "fav-m2"), favShuffle.map { it.id }.toSet())
        assertTrue(favShuffle.none { it.isPodcast })

        val libraryShuffle = repo.getFullLibraryShuffle(limit = 100)
        assertEquals(setOf("fav-m1", "fav-m2", "nonfav-m3"), libraryShuffle.map { it.id }.toSet())
        assertTrue(libraryShuffle.none { it.isPodcast })
    }

    @Test
    fun dspAndQueueBehaviorDefaultToOffAndRespectProEntitlement() {
        val defaultDsp = DspConfig()
        assertEquals(ReplayGainMode.OFF, defaultDsp.replayGainMode)
        assertEquals(0, defaultDsp.crossfadeDurationSeconds)

        val defaultQueueBehavior = QueueBehaviorConfig()
        assertFalse(defaultQueueBehavior.autoAddToQueueEnabled)
        assertFalse(defaultQueueBehavior.autoPlayAddedTrack)

        val controller = PlaybackQueueController()
        controller.updateDspConfig(
            DspConfig(
                replayGainMode = ReplayGainMode.TRACK,
                crossfadeDurationSeconds = 6
            )
        )
        controller.playTrackList(sampleTracks, startIndex = 0)

        // When NOT entitled, ReplayGain stays unity (1.0f) and Crossfade stays 0s
        assertEquals(1.0f, controller.computeCurrentReplayGainLinearScale(isEntitled = false))
        assertEquals(0, controller.effectiveCrossfadeDurationSeconds(isEntitled = false))

        // When entitled, ReplayGain attenuates (-6.0 dB ~ 0.501) and Crossfade returns configured 6s
        assertTrue(controller.computeCurrentReplayGainLinearScale(isEntitled = true) < 0.6f)
        assertEquals(6, controller.effectiveCrossfadeDurationSeconds(isEntitled = true))
    }

    @Test
    fun autoAddToQueueDisabledOrUnentitledReplacesQueueNormally() {
        val tapped = Track(id = "t_new", serverId = "s1", title = "Tapped Track")
        val albumTracks = listOf(tapped, sampleTracks[2])

        // 1. Disabled even when Pro -> replaces queue
        val c1 = PlaybackQueueController()
        c1.playTrackList(sampleTracks, startIndex = 0)
        c1.updateQueueBehaviorConfig(QueueBehaviorConfig(autoAddToQueueEnabled = false, autoPlayAddedTrack = false))
        val out1 = c1.handleTrackTap(tapped, albumTracks, 0, isAutoAddEntitled = true)
        assertEquals(TrackTapOutcome.REPLACED_QUEUE, out1)
        assertEquals(listOf("t_new", "t3"), c1.state.value.queue.map { it.track.id })

        // 2. Enabled in config but NOT Pro -> replaces queue
        val c2 = PlaybackQueueController()
        c2.playTrackList(sampleTracks, startIndex = 0)
        c2.updateQueueBehaviorConfig(QueueBehaviorConfig(autoAddToQueueEnabled = true, autoPlayAddedTrack = true))
        val out2 = c2.handleTrackTap(tapped, albumTracks, 0, isAutoAddEntitled = false)
        assertEquals(TrackTapOutcome.REPLACED_QUEUE, out2)
        assertEquals(listOf("t_new", "t3"), c2.state.value.queue.map { it.track.id })
    }

    @Test
    fun autoAddToQueueInsertsNextAndPreservesPlayingAndPausedStateWithoutAutoPlay() {
        val t4 = Track(id = "t4", serverId = "s1", title = "Track Four")
        val tapped = Track(id = "t_added", serverId = "s1", title = "Added Next")
        val initialTracks = sampleTracks + t4 // [t1, t2, t3, t4]

        // Case A: Playing at t2 (index 1, pos 42s) -> inserts t_added after t2, keeps playing t2 at 42s
        val playingCtrl = PlaybackQueueController()
        playingCtrl.playTrackList(initialTracks, startIndex = 1)
        playingCtrl.updatePlaybackPosition(42_000L)
        playingCtrl.updateQueueBehaviorConfig(QueueBehaviorConfig(autoAddToQueueEnabled = true, autoPlayAddedTrack = false))

        val outcomePlaying = playingCtrl.handleTrackTap(tapped, listOf(tapped), 0, isAutoAddEntitled = true)
        assertEquals(TrackTapOutcome.ADDED_NEXT_KEPT_PLAYING, outcomePlaying)
        assertEquals(listOf("t1", "t2", "t_added", "t3", "t4"), playingCtrl.state.value.queue.map { it.track.id })
        assertEquals(1, playingCtrl.state.value.currentIndex)
        assertEquals("t2", playingCtrl.state.value.currentTrack?.id)
        assertEquals(42_000L, playingCtrl.state.value.positionMs)
        assertTrue(playingCtrl.state.value.isPlaying)

        // Case B: Paused at t2 (index 1, pos 18s) -> inserts t_added after t2, MUST STAY PAUSED!
        val pausedCtrl = PlaybackQueueController()
        pausedCtrl.playTrackList(initialTracks, startIndex = 1)
        pausedCtrl.pause(positionMs = 18_000L)
        pausedCtrl.updateQueueBehaviorConfig(QueueBehaviorConfig(autoAddToQueueEnabled = true, autoPlayAddedTrack = false))

        val outcomePaused = pausedCtrl.handleTrackTap(tapped, listOf(tapped), 0, isAutoAddEntitled = true)
        assertEquals(TrackTapOutcome.ADDED_NEXT_KEPT_PLAYING, outcomePaused)
        assertEquals(listOf("t1", "t2", "t_added", "t3", "t4"), pausedCtrl.state.value.queue.map { it.track.id })
        assertEquals(1, pausedCtrl.state.value.currentIndex)
        assertEquals("t2", pausedCtrl.state.value.currentTrack?.id)
        assertEquals(18_000L, pausedCtrl.state.value.positionMs)
        assertFalse(pausedCtrl.state.value.isPlaying, "Paused playback must NOT unpause when autoPlayAddedTrack is false")

        // Next plays t_added, then t3, then t4
        pausedCtrl.skipToNext()
        assertEquals("t_added", pausedCtrl.state.value.currentTrack?.id)
        pausedCtrl.skipToNext()
        assertEquals("t3", pausedCtrl.state.value.currentTrack?.id)
        pausedCtrl.skipToNext()
        assertEquals("t4", pausedCtrl.state.value.currentTrack?.id)
    }

    @Test
    fun autoAddToQueueWithAutoPlayInsertsNextAndPlaysImmediatelyWhilePreservingRestOfQueue() {
        val t4 = Track(id = "t4", serverId = "s1", title = "Track Four")
        val tapped = Track(id = "t_added", serverId = "s1", title = "Auto-Play Track")
        val controller = PlaybackQueueController()
        controller.playTrackList(sampleTracks + t4, startIndex = 1) // Playing t2
        controller.pause(positionMs = 15_000L) // Even when paused!
        controller.updateQueueBehaviorConfig(QueueBehaviorConfig(autoAddToQueueEnabled = true, autoPlayAddedTrack = true))

        val outcome = controller.handleTrackTap(tapped, listOf(tapped), 0, isAutoAddEntitled = true)
        assertEquals(TrackTapOutcome.ADDED_NEXT_AND_PLAYED, outcome)
        assertEquals(listOf("t1", "t2", "t_added", "t3", "t4"), controller.state.value.queue.map { it.track.id })
        assertEquals(2, controller.state.value.currentIndex)
        assertEquals("t_added", controller.state.value.currentTrack?.id)
        assertEquals(0L, controller.state.value.positionMs)
        assertTrue(controller.state.value.isPlaying)

        // Rest of queue plays in exact order afterwards, and previous returns to t2
        controller.skipToNext()
        assertEquals("t3", controller.state.value.currentTrack?.id)
        controller.skipToPrevious()
        assertEquals("t_added", controller.state.value.currentTrack?.id)
        controller.skipToPrevious()
        assertEquals("t2", controller.state.value.currentTrack?.id)
    }

    @Test
    fun autoAddToQueueWhenEmptyQueueStartsNormallyAndDuplicateTapsHaveUniqueIds() {
        val controller = PlaybackQueueController()
        controller.updateQueueBehaviorConfig(QueueBehaviorConfig(autoAddToQueueEnabled = true, autoPlayAddedTrack = false))
        val emptyOutcome = controller.handleTrackTap(sampleTracks[0], sampleTracks, 0, isAutoAddEntitled = true)
        assertEquals(TrackTapOutcome.REPLACED_QUEUE, emptyOutcome)
        assertEquals(3, controller.state.value.queue.size)

        // Tap same track twice consecutively -> unique queueItemIds and preserved canonical order
        controller.handleTrackTap(sampleTracks[2], listOf(sampleTracks[2]), 0, isAutoAddEntitled = true)
        controller.handleTrackTap(sampleTracks[2], listOf(sampleTracks[2]), 0, isAutoAddEntitled = true)
        val ids = controller.state.value.queue.map { it.queueItemId }
        assertEquals(5, ids.size)
        assertEquals(5, ids.toSet().size)

        // Toggle shuffle on and off preserves current track
        controller.setShuffleEnabled(true)
        assertEquals("t1", controller.state.value.currentTrack?.id)
        controller.setShuffleEnabled(false)
        assertEquals("t1", controller.state.value.currentTrack?.id)
        assertEquals(5, controller.state.value.queue.size)
    }

    @Test
    fun registerSessionPersisterDoesNotOverwriteActiveNonEmptyQueue() {
        val controller = PlaybackQueueController()
        controller.playTrackList(sampleTracks, startIndex = 1)
        controller.updatePlaybackPosition(42_000L)

        val staleSnapshot = PlaybackStateSnapshot(
            queue = listOf(QueueItem(queueItemId = "stale-0", track = sampleTracks[0])),
            currentIndex = 0,
            isPlaying = false,
            positionMs = 1_000L
        )
        val staleSession = SavedPlaybackSession(
            snapshot = staleSnapshot,
            canonicalQueue = staleSnapshot.queue,
            wasPlaying = false
        )

        controller.registerSessionPersister(
            sessionPersister = {},
            positionPersister = {},
            loadInitial = { staleSession }
        )

        val activeState = controller.state.value
        assertEquals(3, activeState.queue.size)
        assertEquals(1, activeState.currentIndex)
        assertEquals("t2", activeState.currentTrack?.id)
        assertEquals(42_000L, activeState.positionMs)
        assertTrue(activeState.isPlaying)

        // Fresh empty controller DOES restore on first registration
        val emptyController = PlaybackQueueController()
        emptyController.registerSessionPersister(
            sessionPersister = {},
            positionPersister = {},
            loadInitial = { staleSession }
        )
        assertEquals("t1", emptyController.state.value.currentTrack?.id)
        assertEquals(1_000L, emptyController.state.value.positionMs)
    }

    @Test
    fun seekRequestEmitsOnlyOnExplicitSeekRewindOrSameTrackRepeat() {
        val controller = PlaybackQueueController()
        assertNull(controller.seekRequest.value)

        controller.playTrackList(sampleTracks, startIndex = 0)
        assertNull(controller.seekRequest.value)

        // Regular UI/lifecycle mutations must NOT emit seekRequest
        controller.updatePlaybackPosition(12_000L)
        controller.pause(15_000L)
        controller.play(15_000L)
        controller.setShuffleEnabled(true)
        controller.setShuffleEnabled(false)
        controller.setRepeatMode(RepeatMode.REPEAT_ALL)
        controller.enqueueTracksNext(listOf(sampleTracks[2]), autoPlay = false)
        controller.updateTrackFavorite("t1", isFavorite = true)
        assertNull(controller.seekRequest.value)

        // Explicit seekTo emits seekRequest #1
        controller.seekTo(50_000L)
        val firstSeek = controller.seekRequest.value
        assertNotNull(firstSeek)
        assertEquals(1L, firstSeek.seq)
        assertEquals("t1", firstSeek.trackId)
        assertEquals(50_000L, firstSeek.positionMs)

        // Progress ticks must NOT increment seekRequest.seq
        controller.updatePlaybackPosition(55_000L)
        assertEquals(1L, controller.seekRequest.value?.seq)

        // skipToPrevious > 3s rewinds current track to 0:00 and emits seekRequest #2
        controller.skipToPrevious()
        val rewindSeek = controller.seekRequest.value
        assertNotNull(rewindSeek)
        assertEquals(2L, rewindSeek.seq)
        assertEquals("t1", rewindSeek.trackId)
        assertEquals(0L, rewindSeek.positionMs)

        // REPEAT_ONE skipToNext repeats same track and emits seekRequest #3
        controller.setRepeatMode(RepeatMode.REPEAT_ONE)
        controller.skipToNext()
        val repeatOneSeek = controller.seekRequest.value
        assertNotNull(repeatOneSeek)
        assertEquals(3L, repeatOneSeek.seq)
        assertEquals("t1", repeatOneSeek.trackId)
        assertEquals(0L, repeatOneSeek.positionMs)

        // Single-track REPEAT_ALL emits seekRequest #4
        controller.playTrackList(listOf(sampleTracks[0]), startIndex = 0)
        controller.setRepeatMode(RepeatMode.REPEAT_ALL)
        controller.skipToNext()
        val singleRepeatAllSeek = controller.seekRequest.value
        assertNotNull(singleRepeatAllSeek)
        assertEquals(4L, singleRepeatAllSeek.seq)
        assertEquals("t1", singleRepeatAllSeek.trackId)
        assertEquals(0L, singleRepeatAllSeek.positionMs)
    }

    @Test
    fun rollingCacheAppendsCacheSuffixToDeviceId() = runTest {
        val cache = DualTierCacheManager()
        val recordedDeviceIds = mutableListOf<String>()
        cache.registerFileStore(
            cacheDirectoryProvider = { "/offline-cache" },
            trackDownloader = { _, _, _ -> 12_000L },
            fileDeleter = {}
        )
        val recordingProvider = object : MusicServerProvider {
            override val providerType: ServerType = ServerType.JELLYFIN
            override suspend fun authenticateByName(baseUrl: String, username: String, password: String, deviceId: String, deviceName: String) =
                Result.failure<ServerConnectionConfig>(UnsupportedOperationException())
            override suspend fun initiateQuickConnect(baseUrl: String, deviceId: String, deviceName: String) =
                Result.failure<QuickConnectChallenge>(UnsupportedOperationException())
            override suspend fun pollQuickConnect(baseUrl: String, secret: String, deviceId: String, deviceName: String) =
                Result.success<ServerConnectionConfig?>(null)
            override suspend fun fetchArtistsPage(config: ServerConnectionConfig, startIndex: Int, limit: Int) =
                Result.success(PaginatedResult<Artist>(emptyList(), 0, startIndex, false))
            override suspend fun fetchAlbumsPage(config: ServerConnectionConfig, startIndex: Int, limit: Int, minDateLastSavedEpochMs: Long?) =
                Result.success(PaginatedResult<Album>(emptyList(), 0, startIndex, false))
            override suspend fun fetchTracksPage(config: ServerConnectionConfig, startIndex: Int, limit: Int, minDateLastSavedEpochMs: Long?) =
                Result.success(PaginatedResult<Track>(emptyList(), 0, startIndex, false))
            override suspend fun fetchArtistTopTracks(config: ServerConnectionConfig, artistId: String, limit: Int) =
                Result.success(emptyList<Track>())
            override suspend fun fetchPlaylists(config: ServerConnectionConfig) =
                Result.success(emptyList<Playlist>())
            override suspend fun fetchPlaylistTracks(config: ServerConnectionConfig, playlistId: String) =
                Result.success(emptyList<Track>())
            override suspend fun createPlaylist(config: ServerConnectionConfig, name: String, trackIds: List<String>) =
                Result.failure<Playlist>(UnsupportedOperationException())
            override suspend fun addTracksToPlaylist(config: ServerConnectionConfig, playlistId: String, trackIds: List<String>) =
                Result.success(Unit)
            override suspend fun setFavorite(config: ServerConnectionConfig, itemId: String, isFavorite: Boolean) =
                Result.success(Unit)
            override fun buildAudioStreamUrl(
                config: ServerConnectionConfig,
                track: Track,
                preset: AudioStreamPreset,
                startPositionMs: Long
            ): String {
                recordedDeviceIds.add(config.deviceId)
                return "https://jf.example.com/Audio/${track.id}/universal?DeviceId=${config.deviceId}"
            }
            override fun buildArtworkUrl(config: ServerConnectionConfig, itemId: String, maxWidthPx: Int) = ""
            override suspend fun reportPlaybackStarted(config: ServerConnectionConfig, trackId: String, positionMs: Long) = Result.success(Unit)
            override suspend fun reportPlaybackProgress(config: ServerConnectionConfig, trackId: String, positionMs: Long, isPaused: Boolean) = Result.success(Unit)
            override suspend fun reportPlaybackStopped(config: ServerConnectionConfig, trackId: String, positionMs: Long) = Result.success(Unit)
            override suspend fun createPartyJamSession(config: ServerConnectionConfig, permissions: JamPermissions) =
                Result.failure<JamSessionState>(UnsupportedOperationException())
            override suspend fun joinPartyJamSession(config: ServerConnectionConfig, qrPayload: JamQrPayload) =
                Result.failure<JamSessionState>(UnsupportedOperationException())
            override suspend fun sendJamCommand(config: ServerConnectionConfig, hostSessionId: String, command: JamRemoteCommand) = Result.success(Unit)
            override suspend fun broadcastHostJamState(config: ServerConnectionConfig, snapshot: PlaybackStateSnapshot) = Result.success(Unit)
            override fun observeJamEvents(config: ServerConnectionConfig): Flow<JamWireEvent> = emptyFlow()
        }

        val serverConfig = ServerConnectionConfig(
            serverId = "s1",
            serverName = "Jellyfin",
            baseUrl = "https://jf.example.com",
            providerType = ServerType.JELLYFIN,
            userId = "u1",
            username = "driver",
            accessToken = "tok",
            deviceId = "aaos-unit"
        )

        cache.cacheStreamedTrackToRolling(sampleTracks[0], recordingProvider, serverConfig)
        assertEquals(listOf("aaos-unit-cache"), recordedDeviceIds)

        // Already suffixed deviceId should not double-append "-cache"
        cache.cacheStreamedTrackToRolling(sampleTracks[1], recordingProvider, serverConfig.copy(deviceId = "aaos-unit-cache"))
        assertEquals(listOf("aaos-unit-cache", "aaos-unit-cache"), recordedDeviceIds)
    }

    @Test
    fun skipToNextRespectRepeatOneDifferentiatesAutoEndAndManualSkip() {
        val controller = PlaybackQueueController()
        controller.playTrackList(sampleTracks, startIndex = 0)
        controller.setRepeatMode(RepeatMode.REPEAT_ONE)

        // Auto-end (respectRepeatOne = true) repeats the current track
        assertTrue(controller.skipToNext(respectRepeatOne = true))
        assertEquals(0, controller.state.value.currentIndex)
        assertEquals("t1", controller.state.value.currentTrack?.id)

        // Manual Next (respectRepeatOne = false) advances to the next track when available
        assertTrue(controller.skipToNext(respectRepeatOne = false))
        assertEquals(1, controller.state.value.currentIndex)
        assertEquals("t2", controller.state.value.currentTrack?.id)

        assertTrue(controller.skipToNext(respectRepeatOne = false))
        assertEquals(2, controller.state.value.currentIndex)
        assertEquals("t3", controller.state.value.currentTrack?.id)

        // On the last track in REPEAT_ONE, manual Next restarts cleanly
        assertTrue(controller.skipToNext(respectRepeatOne = false))
        assertEquals(2, controller.state.value.currentIndex)
        assertEquals("t3", controller.state.value.currentTrack?.id)
        assertEquals(0L, controller.state.value.positionMs)
    }

    @Test
    fun peekNextQueueItemForCrossfadePreservesQueueItemIdAcrossModes() {
        val controller = PlaybackQueueController()
        controller.playTrackList(sampleTracks, startIndex = 1)

        // Sequential next item
        val nextSequential = controller.peekNextQueueItemForCrossfade()
        assertNotNull(nextSequential)
        assertEquals("t3", nextSequential.track.id)
        assertEquals(controller.state.value.queue[2].queueItemId, nextSequential.queueItemId)

        // End of queue with REPEAT_OFF returns null
        controller.skipToQueueIndex(2)
        assertNull(controller.peekNextQueueItemForCrossfade())

        // End of queue with REPEAT_ALL wraps around to item 0
        controller.setRepeatMode(RepeatMode.REPEAT_ALL)
        val wrapped = controller.peekNextQueueItemForCrossfade()
        assertNotNull(wrapped)
        assertEquals("t1", wrapped.track.id)
        assertEquals(controller.state.value.queue[0].queueItemId, wrapped.queueItemId)

        // REPEAT_ONE disables crossfade peeking
        controller.setRepeatMode(RepeatMode.REPEAT_ONE)
        assertNull(controller.peekNextQueueItemForCrossfade())
    }

    @Test
    fun restoredFullLibraryShuffleWithRepeatAllAdvancesPastCurrentTrack() {
        val qItems = sampleTracks.mapIndexed { idx, track ->
            QueueItem(queueItemId = "restored-$idx-${track.id}", track = track)
        }
        val restoredSession = SavedPlaybackSession(
            snapshot = PlaybackStateSnapshot(
                queue = qItems,
                currentIndex = 1,
                isPlaying = true,
                positionMs = 45_000L,
                shuffleEnabled = true,
                repeatMode = RepeatMode.REPEAT_ALL,
                sourceType = QueueSourceType.FULL_LIBRARY_SHUFFLE,
                sourceTitle = "Full Library Shuffle"
            ),
            canonicalQueue = qItems,
            wasPlaying = true
        )

        val controller = PlaybackQueueController()
        controller.restoreSession(restoredSession)
        assertEquals("t2", controller.state.value.currentTrack?.id)
        assertEquals(RepeatMode.REPEAT_ALL, controller.state.value.repeatMode)
        assertTrue(controller.state.value.shuffleEnabled)

        // Natural track-end advances to index 2, NOT looping t2
        assertTrue(controller.skipToNext(respectRepeatOne = true))
        assertEquals(2, controller.state.value.currentIndex)
        assertEquals("t3", controller.state.value.currentTrack?.id)
        assertEquals(0L, controller.state.value.positionMs)

        // Natural track-end at end of queue wraps to index 0
        assertTrue(controller.skipToNext(respectRepeatOne = true))
        assertEquals(0, controller.state.value.currentIndex)
        assertEquals("t1", controller.state.value.currentTrack?.id)
    }
}
