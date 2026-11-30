package org.openplayer.core.database

import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.model.*
import org.openplayer.core.provider.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class OpenPlayerCatalogRepositoryTest {

    @Test
    fun testRecentlyPlayedRecordingAndOrdering() = runTest {
        val repo = OpenPlayerCatalogRepository()

        // Initially empty
        assertTrue(repo.getRecentlyPlayed().isEmpty())

        // Record album 1
        repo.recordPlayedCollection("alb1", "ALBUM", "Discovery", "Daft Punk")
        val recents1 = repo.getRecentlyPlayed()
        assertEquals(1, recents1.size)
        assertEquals("alb1", recents1[0].id)
        assertEquals("ALBUM", recents1[0].type)
        assertEquals("Discovery", recents1[0].title)

        // Record playlist 1
        repo.recordPlayedCollection("pl1", "PLAYLIST", "Road Trip Hits", "25 Tracks")
        val recents2 = repo.getRecentlyPlayed()
        assertEquals(2, recents2.size)
        assertEquals("pl1", recents2[0].id) // Most recent first
        assertEquals("alb1", recents2[1].id)

        // Re-record album 1: moves to front
        repo.recordPlayedCollection("alb1", "ALBUM", "Discovery", "Daft Punk")
        val recents3 = repo.getRecentlyPlayed()
        assertEquals(2, recents3.size)
        assertEquals("alb1", recents3[0].id)
        assertEquals("pl1", recents3[1].id)
    }

    @Test
    fun testRecentlyPlayedPersistenceWithSnapshot() = runTest {
        var storedJson: String? = null
        val repo1 = OpenPlayerCatalogRepository()
        repo1.registerPersister(
            persister = { storedJson = it },
            loadInitial = { storedJson }
        )

        repo1.recordPlayedCollection("alb-jazz", "ALBUM", "Kind of Blue", "Miles Davis")
        repo1.recordPlayedCollection("pl-favs", "PLAYLIST", "Chill Beats", "50 Tracks")

        assertNotNull(storedJson)
        assertTrue(storedJson!!.contains("Kind of Blue"))
        assertTrue(storedJson!!.contains("Chill Beats"))

        // Create new repository instance simulating app relaunch
        val repo2 = OpenPlayerCatalogRepository()
        repo2.registerPersister(
            persister = { storedJson = it },
            loadInitial = { storedJson }
        )

        val restored = repo2.getRecentlyPlayed()
        assertEquals(2, restored.size)
        assertEquals("pl-favs", restored[0].id)
        assertEquals("Chill Beats", restored[0].title)
        assertEquals("alb-jazz", restored[1].id)
        assertEquals("Kind of Blue", restored[1].title)
    }

    @Test
    fun testOfflineAlbumsAndPlaylistsOnlyShowPinnedNotRollingCache() = runTest {
        val repo = OpenPlayerCatalogRepository()
        val album = Album(id = "alb_bondage", serverId = "srv1", title = "Bondage Fairies", artistName = "Bondage Fairies", trackCount = 10)
        val playlist = Playlist(id = "pl_selected", serverId = "srv1", name = "Bandage Fairies (Selected Tracks)", trackCount = 5)
        val track1 = Track(id = "t_1_0", serverId = "srv1", title = "1-0", artistName = "Bondage Fairies", albumId = "alb_bondage")

        repo.registerPersister(
            persister = {},
            loadInitial = {
                val snapshot = CatalogSnapshot(
                    tracks = listOf(track1),
                    albums = listOf(album),
                    playlists = listOf(playlist),
                    playlistTracks = mapOf("pl_selected" to listOf(track1)),
                    cachedTrackIds = setOf("t_1_0") // 1 track in cache (e.g. rolling cache)
                )
                kotlinx.serialization.json.Json.encodeToString(CatalogSnapshot.serializer(), snapshot)
            }
        )

        // Without explicit pinning, offline albums and playlists must be empty
        // to avoid misleading "Cached Playlists (0) & Cached Albums (0)" discrepancy
        val offlineAlbums = repo.getAlbums(offlineOnly = true, pinnedAlbumIds = emptySet())
        val offlinePlaylists = repo.getPlaylists(offlineOnly = true, pinnedPlaylistIds = emptySet())
        assertTrue(offlineAlbums.isEmpty(), "Albums without pinned status should not show in offline mode")
        assertTrue(offlinePlaylists.isEmpty(), "Playlists without pinned status should not show in offline mode")

        // When pinned, they are included
        val pinnedAlbums = repo.getAlbums(offlineOnly = true, pinnedAlbumIds = setOf("alb_bondage"))
        assertEquals(1, pinnedAlbums.size)
        assertEquals("alb_bondage", pinnedAlbums[0].id)

        val pinnedPlaylists = repo.getPlaylists(offlineOnly = true, pinnedPlaylistIds = setOf("pl_selected"))
        assertEquals(1, pinnedPlaylists.size)
        assertEquals("pl_selected", pinnedPlaylists[0].id)
    }

    @Test
    fun testSyncWithServerEmitsPhasesAndCompletesWithClearableMessage() = runTest {
        val repo = OpenPlayerCatalogRepository()
        val observedStates = mutableListOf<CatalogSyncState>()
        val collectJob = launch {
            repo.syncState.collect { observedStates.add(it) }
        }

        val config = ServerConnectionConfig(
            serverId = "srv-test",
            serverName = "Test Server",
            baseUrl = "https://music.example.com",
            providerType = ServerType.JELLYFIN,
            userId = "u1",
            username = "tester",
            accessToken = "tok"
        )
        val provider = FakeCatalogProvider(
            artists = listOf(Artist(id = "art1", serverId = "srv-test", name = "Artist 1")),
            albums = listOf(Album(id = "alb1", serverId = "srv-test", title = "Album 1", artistName = "Artist 1")),
            tracks = listOf(Track(id = "tr1", serverId = "srv-test", title = "Song 1", albumId = "alb1", artistName = "Artist 1")),
            playlists = listOf(Playlist(id = "pl1", serverId = "srv-test", name = "Road Trip", trackCount = 1)),
            playlistTracks = mapOf(
                "pl1" to listOf(Track(id = "tr1", serverId = "srv-test", title = "Song 1", albumId = "alb1", artistName = "Artist 1"))
            )
        )

        val result = repo.syncWithServer(provider, config)
        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrNull())

        val finalState = repo.syncState.value
        assertFalse(finalState.isSyncing)
        assertFalse(finalState.isError)
        assertEquals("", finalState.phase)
        assertNotNull(finalState.lastResultMessage)
        assertTrue(finalState.lastResultMessage!!.contains("Sync complete"))
        assertTrue(finalState.completedAtEpochMs > 0L)

        // Ensure intermediate states captured phases or at least final transition
        assertTrue(
            observedStates.any { it.isSyncing } || finalState.playlistsSynced == 1,
            "Sync state should track completion and playlist count"
        )

        repo.clearSyncResultMessage()
        assertNull(repo.syncState.value.lastResultMessage)
        assertFalse(repo.syncState.value.isSyncing)
        collectJob.cancel()
    }

    @Test
    fun testSetPlaylistTracksUpdatesTrackCountAndEnsurePlaylistTracksLoadedFetchesMissing() = runTest {
        val repo = OpenPlayerCatalogRepository()
        val config = ServerConnectionConfig(
            serverId = "srv-test",
            serverName = "Test Server",
            baseUrl = "https://music.example.com",
            providerType = ServerType.JELLYFIN,
            userId = "u1",
            username = "tester",
            accessToken = "tok"
        )

        val existingTrack = Track(
            id = "tr-full",
            serverId = "srv-test",
            title = "Midnight City",
            albumId = "alb-99",
            albumTitle = "Hurry Up",
            artistId = "art-99",
            artistName = "M83",
            durationMs = 243_000L,
            container = "flac",
            isFavorite = true
        )
        repo.upsertCatalogBatch(
            tracks = listOf(existingTrack),
            playlists = listOf(
                Playlist(id = "pl-enriched", serverId = "srv-test", name = "Favorites Mix", trackCount = 0),
                Playlist(id = "pl-lazy", serverId = "srv-test", name = "Lazy Playlist", trackCount = 1)
            )
        )

        // Setting playlist tracks should store tracks in _playlistTracks and update zero trackCount without mutating _tracksById
        repo.setPlaylistTracks(
            playlistId = "pl-enriched",
            tracks = listOf(
                Track(id = "tr-full", serverId = "srv-test", title = "Midnight City"),
                Track(id = "tr-pl-only", serverId = "srv-test", title = "Playlist Only Track", artistName = "Guest")
            )
        )
        val storedPlaylistTracks = repo.getPlaylistTracksOrdered("pl-enriched")
        assertEquals(2, storedPlaylistTracks.size)
        assertEquals(listOf("tr-full", "tr-pl-only"), storedPlaylistTracks.map { it.id })
        assertFalse(repo.getTracks().any { it.id == "tr-pl-only" })
        assertEquals(2, repo.getPlaylists().first { it.id == "pl-enriched" }.trackCount)

        // On-demand fetch for a playlist whose tracks haven't been cached locally yet
        val provider = FakeCatalogProvider(
            playlistTracks = mapOf(
                "pl-lazy" to listOf(Track(id = "tr-lazy-1", serverId = "srv-test", title = "Lazy Song"))
            )
        )
        val loaded = repo.ensurePlaylistTracksLoaded(provider, config, "pl-lazy")
        assertEquals(1, loaded.size)
        assertEquals("tr-lazy-1", loaded[0].id)
        assertEquals(1, provider.playlistTrackFetchCalls["pl-lazy"])

        // Second call uses cached repository data without hitting provider again
        val cachedSecond = repo.ensurePlaylistTracksLoaded(provider, config, "pl-lazy")
        assertEquals(1, cachedSecond.size)
        assertEquals(1, provider.playlistTrackFetchCalls["pl-lazy"])
    }

    @Test
    fun testSyncWithServerClearsPreviousServerCatalogAndPlayHistoryOnSwitch() = runTest {
        val repo = OpenPlayerCatalogRepository()
        val demoConfig = DemoMusicProvider.demoServerConfig
        repo.syncWithServer(DemoMusicProvider, demoConfig)
        repo.recordPlayedCollection("demo-pl-2", "PLAYLIST", "Cockpit Chillout", "4 tracks", "demo-pl-2")
        assertEquals(1, repo.getRecentlyPlayed().size)
        assertTrue(repo.getPlaylists().any { it.id == "demo-pl-2" })

        val myServer = ServerConnectionConfig(
            serverId = "srv-home",
            serverName = "Home Server",
            baseUrl = "https://jf.example.com",
            providerType = ServerType.JELLYFIN,
            userId = "u1",
            username = "driver",
            accessToken = "tok"
        )
        val myProvider = FakeCatalogProvider(
            artists = listOf(Artist(id = "art-home", serverId = "srv-home", name = "Mumiy Troll")),
            albums = listOf(Album(id = "alb-home", serverId = "srv-home", title = "Memories", artistName = "Ace of Base")),
            tracks = listOf(Track(id = "tr-home", serverId = "srv-home", title = "Track", albumId = "alb-home", artistName = "Ace of Base")),
            playlists = listOf(Playlist(id = "pl-home", serverId = "srv-home", name = "My Mix", trackCount = 1))
        )

        repo.syncWithServer(myProvider, myServer)

        // Demo catalog and demo play history must be cleared when switching to a different server
        assertTrue(repo.getRecentlyPlayed().isEmpty(), "Play history from previous server should be cleared on switch")
        assertFalse(repo.getPlaylists().any { it.id == "demo-pl-2" })
        assertEquals(listOf("pl-home"), repo.getPlaylists().map { it.id })

        // Re-syncing the SAME server preserves play history
        repo.recordPlayedCollection("alb-home", "ALBUM", "Memories", "Ace of Base")
        repo.syncWithServer(myProvider, myServer)
        assertEquals(listOf("alb-home"), repo.getRecentlyPlayed().map { it.id })
    }

    @Test
    fun testPurgeDemoEntriesRemovesOnlyLeftoverDemoCatalogAndHistory() = runTest {
        val repo = OpenPlayerCatalogRepository()
        val snapshot = CatalogSnapshot(
            tracks = listOf(
                Track(id = "demo-tr-1", serverId = "openplayer-demo", title = "Demo Song"),
                Track(id = "tr-real", serverId = "srv-home", title = "Real Song")
            ),
            albums = listOf(
                Album(id = "demo-alb-1", serverId = "openplayer-demo", title = "Demo Album"),
                Album(id = "alb-real", serverId = "srv-home", title = "Memories")
            ),
            playlists = listOf(
                Playlist(id = "demo-pl-2", serverId = "openplayer-demo", name = "Cockpit Chillout"),
                Playlist(id = "pl-real", serverId = "srv-home", name = "Road Trip")
            ),
            recentlyPlayed = listOf(
                RecentlyPlayedItem(id = "alb-real", type = "ALBUM", title = "Memories"),
                RecentlyPlayedItem(id = "demo-pl-2", type = "PLAYLIST", title = "Cockpit Chillout")
            )
        )
        var persisted: String? = kotlinx.serialization.json.Json.encodeToString(CatalogSnapshot.serializer(), snapshot)
        repo.registerPersister(persister = { persisted = it }, loadInitial = { persisted })

        repo.purgeDemoEntries()

        assertEquals(listOf("tr-real"), repo.getTracks().map { it.id })
        assertEquals(listOf("alb-real"), repo.getAlbums().map { it.id })
        assertEquals(listOf("pl-real"), repo.getPlaylists().map { it.id })
        assertEquals(listOf("alb-real"), repo.getRecentlyPlayed().map { it.id })
        assertNotNull(persisted)
        assertFalse(persisted!!.contains("Cockpit Chillout"))
    }

    @Test
    fun testRecentlyPlayedRetainsUpTo100Items() = runTest {
        val repo = OpenPlayerCatalogRepository()
        for (i in 1..115) {
            repo.recordPlayedCollection(
                id = "alb-$i",
                type = "ALBUM",
                title = "Album $i",
                subtitle = "Artist $i"
            )
        }

        val allRecents = repo.getRecentlyPlayed()
        assertEquals(100, allRecents.size)
        assertEquals("alb-115", allRecents.first().id)
        assertEquals("alb-16", allRecents.last().id)

        val limited = repo.getRecentlyPlayed(limit = 6)
        assertEquals(6, limited.size)
        assertEquals("alb-115", limited.first().id)
    }

    @Test
    fun testSearchAllMatchesArtistsAlbumsPlaylistsAndTracks() = runTest {
        val repo = OpenPlayerCatalogRepository()
        val daft = Artist(id = "art-daft", serverId = "srv1", name = "Daft Punk", genres = listOf("Electronic"))
        val bjork = Artist(id = "art-bjork", serverId = "srv1", name = "Björk", genres = listOf("Art Pop"))
        val discovery = Album(id = "alb-disc", serverId = "srv1", title = "Discovery", artistId = "art-daft", artistName = "Daft Punk")
        val debut = Album(id = "alb-debut", serverId = "srv1", title = "Debut", artistId = "art-bjork", artistName = "Björk")
        val plElectronic = Playlist(id = "pl-elec", serverId = "srv1", name = "Electronic Drive", description = "Late night synth")
        val plAcoustic = Playlist(id = "pl-aco", serverId = "srv1", name = "Sunday Acoustic")
        val track1 = Track(id = "tr-1", serverId = "srv1", title = "One More Time", albumId = "alb-disc", albumTitle = "Discovery", artistId = "art-daft", artistName = "Daft Punk", genres = listOf("Electronic"))
        val track2 = Track(id = "tr-2", serverId = "srv1", title = "Human Behaviour", albumId = "alb-debut", albumTitle = "Debut", artistId = "art-bjork", artistName = "Björk")

        repo.upsertCatalogBatch(
            artists = listOf(daft, bjork),
            albums = listOf(discovery, debut),
            playlists = listOf(plElectronic, plAcoustic),
            tracks = listOf(track1, track2)
        )

        assertTrue(repo.searchAll("   ").isEmpty)

        val elecResults = repo.searchAll("electronic")
        assertEquals(listOf("art-daft"), elecResults.artists.map { it.id })
        assertTrue(elecResults.albums.isEmpty())
        assertEquals(listOf("pl-elec"), elecResults.playlists.map { it.id })
        assertEquals(listOf("tr-1"), elecResults.tracks.map { it.id })

        val daftResults = repo.searchAll("DAFT")
        assertEquals(listOf("art-daft"), daftResults.artists.map { it.id })
        assertEquals(listOf("alb-disc"), daftResults.albums.map { it.id })
        assertEquals(listOf("tr-1"), daftResults.tracks.map { it.id })

        // Offline filtering respects pinned albums/playlists and cached tracks
        repo.updateCachedTrackIds(setOf("tr-2"))
        val offlineEmpty = repo.searchAll("daft", offlineOnly = true, pinnedAlbumIds = emptySet(), pinnedPlaylistIds = emptySet())
        assertTrue(offlineEmpty.isEmpty)

        val offlinePinned = repo.searchAll(
            query = "debut",
            offlineOnly = true,
            pinnedAlbumIds = setOf("alb-debut"),
            pinnedPlaylistIds = emptySet()
        )
        assertEquals(listOf("alb-debut"), offlinePinned.albums.map { it.id })
        assertEquals(listOf("tr-2"), offlinePinned.tracks.map { it.id })
    }

    @Test
    fun testSilentSyncUpdatesCatalogWithoutEmittingUiSyncStateAndTracksRevision() = runTest {
        var now = 1_700_000_000_000L
        val repo = OpenPlayerCatalogRepository(clockMs = { now })
        val config = ServerConnectionConfig(
            serverId = "srv-silent",
            serverName = "Silent Server",
            baseUrl = "https://music.example.com",
            providerType = ServerType.JELLYFIN,
            userId = "u1",
            username = "tester",
            accessToken = "tok"
        )
        var currentTracks = listOf(
            Track(
                id = "tr1",
                serverId = "srv-silent",
                title = "Opening",
                albumId = "alb1",
                artistName = "Artist 1",
                updatedAtEpochMs = 100L
            )
        )
        val provider = FakeCatalogProvider(
            artists = listOf(Artist(id = "art1", serverId = "srv-silent", name = "Artist 1")),
            albums = listOf(Album(id = "alb1", serverId = "srv-silent", title = "Album 1", artistName = "Artist 1", updatedAtEpochMs = 100L)),
            tracksFetcher = { Result.success(PaginatedResult(currentTracks, currentTracks.size, 0, false)) },
            playlists = listOf(Playlist(id = "pl1", serverId = "srv-silent", name = "Drive", trackCount = 1, updatedAtEpochMs = 100L)),
            playlistTracks = mapOf("pl1" to currentTracks)
        )

        val firstRes = repo.syncWithServer(provider, config, silent = true)
        assertTrue(firstRes.isSuccess)
        assertEquals(1, repo.getTracks().size)
        assertEquals(1L, repo.catalogRevision.value)
        // Silent sync must never mutate user-visible syncState
        assertFalse(repo.syncState.value.isSyncing)
        assertNull(repo.syncState.value.lastResultMessage)
        assertEquals(0L, repo.syncState.value.completedAtEpochMs)

        // Identical content with newer server updatedAtEpochMs must NOT bump catalogRevision
        now += 60_000L
        currentTracks = listOf(
            Track(
                id = "tr1",
                serverId = "srv-silent",
                title = "Opening",
                albumId = "alb1",
                artistName = "Artist 1",
                updatedAtEpochMs = 999L
            )
        )
        val secondRes = repo.syncWithServer(provider, config, silent = true)
        assertTrue(secondRes.isSuccess)
        assertEquals(1L, repo.catalogRevision.value, "No-op silent sync must not trigger UI/browse refresh")

        // Real catalog addition increments revision once
        now += 60_000L
        currentTracks = currentTracks + Track(
            id = "tr2",
            serverId = "srv-silent",
            title = "Second Track",
            albumId = "alb1",
            artistName = "Artist 1",
            updatedAtEpochMs = 1_200L
        )
        val thirdRes = repo.syncWithServer(provider, config, silent = true)
        assertTrue(thirdRes.isSuccess)
        assertEquals(2L, repo.catalogRevision.value)
    }

    @Test
    fun testFullSyncWithReconcileDeletionsPrunesRemovedItems() = runTest {
        val repo = OpenPlayerCatalogRepository()
        val config = ServerConnectionConfig(
            serverId = "srv-prune",
            serverName = "Prune Server",
            baseUrl = "https://music.example.com",
            providerType = ServerType.JELLYFIN,
            userId = "u1",
            username = "tester",
            accessToken = "tok"
        )
        val tr1 = Track(id = "tr1", serverId = "srv-prune", title = "Keep", albumId = "alb1", artistName = "Keep Artist")
        val tr2 = Track(id = "tr2", serverId = "srv-prune", title = "Delete", albumId = "alb2", artistName = "Gone Artist")

        val initialProvider = FakeCatalogProvider(
            artists = listOf(
                Artist(id = "art1", serverId = "srv-prune", name = "Keep Artist"),
                Artist(id = "art2", serverId = "srv-prune", name = "Gone Artist")
            ),
            albums = listOf(
                Album(id = "alb1", serverId = "srv-prune", title = "Keep Album", artistName = "Keep Artist"),
                Album(id = "alb2", serverId = "srv-prune", title = "Gone Album", artistName = "Gone Artist")
            ),
            tracks = listOf(tr1, tr2),
            playlists = listOf(
                Playlist(id = "pl1", serverId = "srv-prune", name = "Keep Mix", trackCount = 1),
                Playlist(id = "pl2", serverId = "srv-prune", name = "Gone Mix", trackCount = 1)
            ),
            playlistTracks = mapOf("pl1" to listOf(tr1), "pl2" to listOf(tr2))
        )
        repo.syncWithServer(initialProvider, config, forceFullSync = true, silent = true)
        assertEquals(2, repo.getTracks().size)
        assertEquals(2, repo.getPlaylists().size)

        val prunedProvider = FakeCatalogProvider(
            artists = listOf(Artist(id = "art1", serverId = "srv-prune", name = "Keep Artist")),
            albums = listOf(Album(id = "alb1", serverId = "srv-prune", title = "Keep Album", artistName = "Keep Artist")),
            tracks = listOf(tr1),
            playlists = listOf(Playlist(id = "pl1", serverId = "srv-prune", name = "Keep Mix", trackCount = 1)),
            playlistTracks = mapOf("pl1" to listOf(tr1))
        )
        repo.syncWithServer(prunedProvider, config, forceFullSync = true, silent = true, reconcileDeletions = true)

        assertEquals(listOf("art1"), repo.getArtists().map { it.id })
        assertEquals(listOf("alb1"), repo.getAlbums().map { it.id })
        assertEquals(listOf("tr1"), repo.getTracks().map { it.id })
        assertEquals(listOf("pl1"), repo.getPlaylists().map { it.id })
        assertTrue(repo.getPlaylistTracksOrdered("pl2").isEmpty())
    }

    @Test
    fun testCatalogSyncCoordinatorEnforcesMinimum24HourFullFloorAndProviders() = runTest {
        var now = 1_700_000_000_000L
        val jfRepo = OpenPlayerCatalogRepository(clockMs = { now })
        val jfCache = DualTierCacheManager()
        val jfCoordinator = CatalogSyncCoordinator(jfRepo, jfCache, clockMs = { now })

        val jfConfig = ServerConnectionConfig(
            serverId = "srv-jf",
            serverName = "Jellyfin",
            baseUrl = "https://jf.example.com",
            providerType = ServerType.JELLYFIN,
            userId = "u1",
            username = "tester",
            accessToken = "tok-jf"
        )
        val jfTrack = Track(id = "jf-t1", serverId = "srv-jf", title = "JF Song")
        val jfProvider = FakeCatalogProvider(
            providerType = ServerType.JELLYFIN,
            tracks = listOf(jfTrack)
        )

        // Caller requests aggressive 1s full reconcile; effective floor must still be >= 24h
        val aggressivePolicy = PeriodicSyncPolicy(
            incrementalIntervalMs = 1_000L,
            fullReconcileIntervalMs = 1_000L,
            allowFullReconciliation = true,
            reconcilePinnedCache = false
        )
        assertEquals(
            CatalogSyncCoordinator.MIN_FULL_AUTO_SYNC_INTERVAL_MS,
            aggressivePolicy.effectiveFullReconcileIntervalMs
        )

        // Initial run (no lastFullSync) performs full sync
        assertEquals(
            PeriodicSyncOutcome.SYNCED_FULL,
            jfCoordinator.runPeriodicSyncIfDue(jfProvider, jfConfig, aggressivePolicy, isUnmeteredNetwork = true)
        )
        assertEquals(listOf<Long?>(null), jfProvider.recordedTrackMinDates)

        // After 12h (< 24h), coordinator MUST NOT run full sync; uses incremental minDate instead
        now += 12L * 60L * 60L * 1000L
        assertEquals(
            PeriodicSyncOutcome.SYNCED_INCREMENTAL,
            jfCoordinator.runPeriodicSyncIfDue(jfProvider, jfConfig, aggressivePolicy, isUnmeteredNetwork = true)
        )
        assertNotNull(jfProvider.recordedTrackMinDates.last())

        // After 24h from initial full sync, full sync becomes due again on unmetered Wi-Fi
        now += 12L * 60L * 60L * 1000L
        assertEquals(
            PeriodicSyncOutcome.SYNCED_FULL,
            jfCoordinator.runPeriodicSyncIfDue(jfProvider, jfConfig, aggressivePolicy, isUnmeteredNetwork = true)
        )
        assertNull(jfProvider.recordedTrackMinDates.last())

        // Navidrome: strict >= 24h crawl floor + scan fingerprint preflight skip
        var ndNow = 1_700_000_000_000L
        val ndRepo = OpenPlayerCatalogRepository(clockMs = { ndNow })
        val ndCache = DualTierCacheManager()
        val ndCoordinator = CatalogSyncCoordinator(ndRepo, ndCache, clockMs = { ndNow })
        val ndConfig = jfConfig.copy(serverId = "srv-nd", providerType = ServerType.NAVIDROME)
        var fingerprint = "420:12:2026-11-22T00:00:00Z"
        val ndProvider = FakeCatalogProvider(
            providerType = ServerType.NAVIDROME,
            tracks = listOf(jfTrack.copy(serverId = "srv-nd")),
            fingerprintProvider = { Result.success(fingerprint) }
        )

        assertEquals(
            PeriodicSyncOutcome.SYNCED_FULL,
            ndCoordinator.runPeriodicSyncIfDue(ndProvider, ndConfig, aggressivePolicy, isUnmeteredNetwork = true)
        )
        assertEquals(1, ndProvider.tracksFetchCalls)

        // 6h later (< 24h): Navidrome MUST skip even though incrementalIntervalMs = 1s
        ndNow += 6L * 60L * 60L * 1000L
        assertEquals(
            PeriodicSyncOutcome.SKIPPED_NOT_STALE,
            ndCoordinator.runPeriodicSyncIfDue(ndProvider, ndConfig, aggressivePolicy, isUnmeteredNetwork = true)
        )
        assertEquals(1, ndProvider.tracksFetchCalls)

        // 25h after initial sync with 7d full reconcile policy & unchanged fingerprint: skips full crawl
        val weeklyPolicy = PeriodicSyncPolicy(
            incrementalIntervalMs = CatalogSyncCoordinator.DEFAULT_INCREMENTAL_WIFI_INTERVAL_MS,
            fullReconcileIntervalMs = CatalogSyncCoordinator.DEFAULT_FULL_RECONCILE_INTERVAL_MS,
            allowFullReconciliation = true,
            reconcilePinnedCache = false
        )
        ndNow += 19L * 60L * 60L * 1000L
        assertEquals(
            PeriodicSyncOutcome.SKIPPED_UNCHANGED_FINGERPRINT,
            ndCoordinator.runPeriodicSyncIfDue(ndProvider, ndConfig, weeklyPolicy, isUnmeteredNetwork = true)
        )
        assertEquals(1, ndProvider.tracksFetchCalls)

        // Once scan fingerprint changes after >= 24h, full crawl runs
        fingerprint = "425:12:2026-11-23T01:00:00Z"
        assertEquals(
            PeriodicSyncOutcome.SYNCED_FULL,
            ndCoordinator.runPeriodicSyncIfDue(ndProvider, ndConfig, weeklyPolicy, isUnmeteredNetwork = true)
        )
        assertEquals(2, ndProvider.tracksFetchCalls)
    }

    @Test
    fun testCatalogSyncCoordinatorSkipsDemoOfflineNotStaleAndTripsAuthCircuitBreaker() = runTest {
        var now = 1_700_000_000_000L
        val repo = OpenPlayerCatalogRepository(clockMs = { now })
        val cache = DualTierCacheManager()
        val coordinator = CatalogSyncCoordinator(repo, cache, clockMs = { now })
        val policy = PeriodicSyncPolicy(
            incrementalIntervalMs = 6L * 60L * 60L * 1000L,
            fullReconcileIntervalMs = 7L * 24L * 60L * 60L * 1000L,
            allowFullReconciliation = true,
            reconcilePinnedCache = false
        )
        var failWithAuthError = false
        val provider = FakeCatalogProvider(
            tracksFetcher = {
                if (failWithAuthError) {
                    Result.failure(IllegalStateException("HTTP 401 Unauthorized"))
                } else {
                    Result.success(
                        PaginatedResult(
                            listOf(Track(id = "tr1", serverId = "srv-auth", title = "Song")),
                            1,
                            0,
                            false
                        )
                    )
                }
            }
        )
        val config = ServerConnectionConfig(
            serverId = "srv-auth",
            serverName = "Auth Server",
            baseUrl = "https://jf.example.com",
            providerType = ServerType.JELLYFIN,
            userId = "u1",
            username = "tester",
            accessToken = "tok-1"
        )

        assertEquals(
            PeriodicSyncOutcome.SKIPPED_NOT_CONFIGURED,
            coordinator.runPeriodicSyncIfDue(provider, null, policy, isUnmeteredNetwork = true)
        )
        assertEquals(
            PeriodicSyncOutcome.SKIPPED_DEMO,
            coordinator.runPeriodicSyncIfDue(provider, DemoMusicProvider.demoServerConfig, policy, isUnmeteredNetwork = true)
        )

        cache.updateQualityConfig(StreamingQualityConfig(offlineOnlyMode = true))
        assertEquals(
            PeriodicSyncOutcome.SKIPPED_OFFLINE,
            coordinator.runPeriodicSyncIfDue(provider, config, policy, isUnmeteredNetwork = true)
        )
        cache.updateQualityConfig(StreamingQualityConfig(offlineOnlyMode = false))

        // Initial sync succeeds
        assertEquals(
            PeriodicSyncOutcome.SYNCED_FULL,
            coordinator.runPeriodicSyncIfDue(provider, config, policy, isUnmeteredNetwork = true)
        )
        // Immediate retry is not stale
        assertEquals(
            PeriodicSyncOutcome.SKIPPED_NOT_STALE,
            coordinator.runPeriodicSyncIfDue(provider, config, policy, isUnmeteredNetwork = true)
        )

        // Advance past incremental interval and trigger 401 -> trips circuit breaker
        now += 7L * 60L * 60L * 1000L
        failWithAuthError = true
        val callsBeforeAuthFail = provider.tracksFetchCalls
        assertEquals(
            PeriodicSyncOutcome.FAILED_AUTH,
            coordinator.runPeriodicSyncIfDue(provider, config, policy, isUnmeteredNetwork = true)
        )
        assertEquals(callsBeforeAuthFail + 1, provider.tracksFetchCalls)

        // Subsequent call with same accessToken is short-circuited without hitting network
        now += 7L * 60L * 60L * 1000L
        assertEquals(
            PeriodicSyncOutcome.SKIPPED_AUTH_BLOCKED,
            coordinator.runPeriodicSyncIfDue(provider, config, policy, isUnmeteredNetwork = true)
        )
        assertEquals(callsBeforeAuthFail + 1, provider.tracksFetchCalls)

        // Rotating accessToken clears circuit breaker
        failWithAuthError = false
        val rotatedConfig = config.copy(accessToken = "tok-2")
        assertEquals(
            PeriodicSyncOutcome.SYNCED_INCREMENTAL,
            coordinator.runPeriodicSyncIfDue(provider, rotatedConfig, policy, isUnmeteredNetwork = true)
        )
    }

    private class FakeCatalogProvider(
        override val providerType: ServerType = ServerType.JELLYFIN,
        private val artists: List<Artist> = emptyList(),
        private val albums: List<Album> = emptyList(),
        private val tracks: List<Track> = emptyList(),
        private val playlists: List<Playlist> = emptyList(),
        private val playlistTracks: Map<String, List<Track>> = emptyMap(),
        private val fingerprintProvider: () -> Result<String?> = { Result.success(null) },
        private val tracksFetcher: (minDate: Long?) -> Result<PaginatedResult<Track>> = {
            Result.success(PaginatedResult(tracks, tracks.size, 0, false))
        }
    ) : MusicServerProvider {
        val playlistTrackFetchCalls = mutableMapOf<String, Int>()
        val recordedTrackMinDates = mutableListOf<Long?>()
        var tracksFetchCalls = 0

        override suspend fun authenticateByName(baseUrl: String, username: String, password: String, deviceId: String, deviceName: String) =
            Result.failure<ServerConnectionConfig>(UnsupportedOperationException())
        override suspend fun initiateQuickConnect(baseUrl: String, deviceId: String, deviceName: String) =
            Result.failure<QuickConnectChallenge>(UnsupportedOperationException())
        override suspend fun pollQuickConnect(baseUrl: String, secret: String, deviceId: String, deviceName: String) =
            Result.success<ServerConnectionConfig?>(null)
        override suspend fun fetchLibraryFingerprint(config: ServerConnectionConfig): Result<String?> =
            fingerprintProvider()
        override suspend fun fetchArtistsPage(config: ServerConnectionConfig, startIndex: Int, limit: Int) =
            Result.success(PaginatedResult(artists, artists.size, startIndex, false))
        override suspend fun fetchAlbumsPage(config: ServerConnectionConfig, startIndex: Int, limit: Int, minDateLastSavedEpochMs: Long?) =
            Result.success(PaginatedResult(albums, albums.size, startIndex, false))
        override suspend fun fetchTracksPage(config: ServerConnectionConfig, startIndex: Int, limit: Int, minDateLastSavedEpochMs: Long?): Result<PaginatedResult<Track>> {
            tracksFetchCalls += 1
            recordedTrackMinDates.add(minDateLastSavedEpochMs)
            return tracksFetcher(minDateLastSavedEpochMs)
        }
        override suspend fun fetchArtistTopTracks(config: ServerConnectionConfig, artistId: String, limit: Int) =
            Result.success(emptyList<Track>())
        override suspend fun fetchPlaylists(config: ServerConnectionConfig) =
            Result.success(playlists)
        override suspend fun fetchPlaylistTracks(config: ServerConnectionConfig, playlistId: String): Result<List<Track>> {
            playlistTrackFetchCalls[playlistId] = (playlistTrackFetchCalls[playlistId] ?: 0) + 1
            return Result.success(playlistTracks[playlistId].orEmpty())
        }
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
        ) = ""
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
}
