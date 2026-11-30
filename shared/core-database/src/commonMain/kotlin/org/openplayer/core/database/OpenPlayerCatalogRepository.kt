package org.openplayer.core.database

import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.model.*
import org.openplayer.core.provider.MusicServerProvider
import org.openplayer.core.provider.ServerConnectionConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.random.Random

@Serializable
data class CatalogSyncState(
    val isSyncing: Boolean = false,
    val phase: String = "",
    val artistsSynced: Int = 0,
    val albumsSynced: Int = 0,
    val tracksSynced: Int = 0,
    val playlistsSynced: Int = 0,
    val totalPlaylists: Int = 0,
    val lastResultMessage: String? = null,
    val isError: Boolean = false,
    val completedAtEpochMs: Long = 0L
)

@Serializable
data class CatalogSnapshot(
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val playlistTracks: Map<String, List<Track>> = emptyMap(),
    val cachedTrackIds: Set<String> = emptySet(),
    val lastSyncTimestamps: Map<String, Long> = emptyMap(),
    val lastFullSyncTimestamps: Map<String, Long> = emptyMap(),
    val serverScanFingerprints: Map<String, String> = emptyMap(),
    val recentlyPlayed: List<RecentlyPlayedItem> = emptyList(),
    val ownerServerId: String? = null
)

data class CatalogSearchResults(
    val artists: List<Artist> = emptyList(),
    val albums: List<Album> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val tracks: List<Track> = emptyList()
) {
    val isEmpty: Boolean get() = artists.isEmpty() && albums.isEmpty() && playlists.isEmpty() && tracks.isEmpty()
    val totalCount: Int get() = artists.size + albums.size + playlists.size + tracks.size
}

class OpenPlayerCatalogRepository(
    private val clockMs: () -> Long = { kotlinx.datetime.Clock.System.now().toEpochMilliseconds() }
) {

    private val mutex = Mutex()
    private val syncMutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private var persister: ((String?) -> Unit)? = null

    private val _tracksById = MutableStateFlow<Map<String, Track>>(emptyMap())
    private val _albumsById = MutableStateFlow<Map<String, Album>>(emptyMap())
    private val _artistsById = MutableStateFlow<Map<String, Artist>>(emptyMap())
    private val _playlistsById = MutableStateFlow<Map<String, Playlist>>(emptyMap())
    private val _playlistTracks = MutableStateFlow<Map<String, List<Track>>>(emptyMap())
    private val _cachedTrackIds = MutableStateFlow<Set<String>>(emptySet())
    private val _recentlyPlayed = MutableStateFlow<List<RecentlyPlayedItem>>(emptyList())
    private val _lastSyncTimestampByServer = mutableMapOf<String, Long>()
    private val _lastFullSyncTimestampByServer = mutableMapOf<String, Long>()
    private val _serverScanFingerprintByServer = mutableMapOf<String, String>()
    private var _ownerServerId: String? = null
    private val _syncState = MutableStateFlow(CatalogSyncState())
    private val _isBackgroundSyncRunning = MutableStateFlow(false)
    private val _catalogRevision = MutableStateFlow(0L)

    val allTracksFlow: Flow<List<Track>> = _tracksById.asStateFlow().map { it.values.toList() }
    val allAlbumsFlow: Flow<List<Album>> = _albumsById.asStateFlow().map { it.values.sortedBy { a -> a.title } }
    val allArtistsFlow: Flow<List<Artist>> = _artistsById.asStateFlow().map { it.values.sortedBy { a -> a.name } }
    val allPlaylistsFlow: Flow<List<Playlist>> = _playlistsById.asStateFlow().map { it.values.sortedBy { p -> p.name } }
    val playlistTracksFlow: StateFlow<Map<String, List<Track>>> = _playlistTracks.asStateFlow()
    val cachedTrackIdsFlow = _cachedTrackIds.asStateFlow()
    val recentlyPlayedFlow: Flow<List<RecentlyPlayedItem>> = _recentlyPlayed.asStateFlow()
    val syncState: StateFlow<CatalogSyncState> = _syncState.asStateFlow()
    val catalogRevision: StateFlow<Long> = _catalogRevision.asStateFlow()
    val isAnySyncRunning: Boolean get() = _syncState.value.isSyncing || _isBackgroundSyncRunning.value

    fun lastSyncTimestamp(serverId: String): Long? = _lastSyncTimestampByServer[serverId]
    fun lastFullSyncTimestamp(serverId: String): Long? = _lastFullSyncTimestampByServer[serverId]
    fun serverScanFingerprint(serverId: String): String? = _serverScanFingerprintByServer[serverId]

    suspend fun updateServerScanFingerprint(serverId: String, fingerprint: String) = mutex.withLock {
        if (_serverScanFingerprintByServer[serverId] != fingerprint) {
            _serverScanFingerprintByServer[serverId] = fingerprint
            persistCurrentCatalog()
        }
    }

    fun clearSyncResultMessage() {
        val cur = _syncState.value
        if (cur.lastResultMessage != null || cur.isError) {
            _syncState.value = cur.copy(lastResultMessage = null, isError = false)
        }
    }

    fun registerPersister(
        persister: (String?) -> Unit,
        loadInitial: () -> String?
    ) {
        this.persister = persister
        val initialJson = loadInitial()
        if (!initialJson.isNullOrBlank() && _tracksById.value.isEmpty()) {
            runCatching {
                val snapshot = json.decodeFromString<CatalogSnapshot>(initialJson)
                _tracksById.value = snapshot.tracks.associateBy { it.id }
                _albumsById.value = snapshot.albums.associateBy { it.id }
                _artistsById.value = snapshot.artists.associateBy { it.id }
                _playlistsById.value = snapshot.playlists.associateBy { it.id }
                _playlistTracks.value = snapshot.playlistTracks
                _cachedTrackIds.value = snapshot.cachedTrackIds
                _recentlyPlayed.value = snapshot.recentlyPlayed
                _lastSyncTimestampByServer.putAll(snapshot.lastSyncTimestamps)
                _lastFullSyncTimestampByServer.putAll(snapshot.lastFullSyncTimestamps)
                _serverScanFingerprintByServer.putAll(snapshot.serverScanFingerprints)
                _ownerServerId = snapshot.ownerServerId
            }
        }
    }

    private fun persistCurrentCatalog() {
        val p = persister ?: return
        val snapshot = CatalogSnapshot(
            tracks = _tracksById.value.values.toList(),
            albums = _albumsById.value.values.toList(),
            artists = _artistsById.value.values.toList(),
            playlists = _playlistsById.value.values.toList(),
            playlistTracks = _playlistTracks.value,
            cachedTrackIds = _cachedTrackIds.value,
            lastSyncTimestamps = _lastSyncTimestampByServer.toMap(),
            lastFullSyncTimestamps = _lastFullSyncTimestampByServer.toMap(),
            serverScanFingerprints = _serverScanFingerprintByServer.toMap(),
            recentlyPlayed = _recentlyPlayed.value,
            ownerServerId = _ownerServerId
        )
        runCatching {
            val encoded = json.encodeToString(snapshot)
            p(encoded)
        }
    }

    fun getAlbums(offlineOnly: Boolean = false, pinnedAlbumIds: Set<String> = emptySet()): List<Album> {
        val sorted = _albumsById.value.values.sortedBy { it.title }
        if (!offlineOnly) return sorted
        val targetPinned = pinnedAlbumIds.ifEmpty { DualTierCacheManager.shared.pinnedAlbums.value }
        return sorted.filter { album -> album.id in targetPinned }
    }

    fun getArtists(offlineOnly: Boolean = false): List<Artist> {
        val sorted = _artistsById.value.values.sortedBy { it.name }
        if (!offlineOnly) return sorted
        return sorted.filter { artist -> getArtistTracks(artist.id, offlineOnly = true).isNotEmpty() }
    }

    fun getPlaylists(offlineOnly: Boolean = false, pinnedPlaylistIds: Set<String> = emptySet()): List<Playlist> {
        val sorted = _playlistsById.value.values.sortedBy { it.name }
        if (!offlineOnly) return sorted
        val targetPinned = pinnedPlaylistIds.ifEmpty { DualTierCacheManager.shared.pinnedPlaylists.value }
        return sorted.filter { pl -> pl.id in targetPinned }
    }

    fun getTracks(offlineOnly: Boolean = false): List<Track> = filterTracks(offlineOnly)
    fun getRecentlyPlayed(limit: Int = MAX_RECENTLY_PLAYED): List<RecentlyPlayedItem> = _recentlyPlayed.value.take(limit)

    suspend fun recordPlayedCollection(
        id: String,
        type: String,
        title: String,
        subtitle: String = "",
        artworkId: String? = null
    ) = mutex.withLock {
        val now = clockMs()
        val current = _recentlyPlayed.value.filterNot { it.id == id }.toMutableList()
        current.add(
            0,
            RecentlyPlayedItem(
                id = id,
                type = type,
                title = title,
                subtitle = subtitle,
                artworkId = artworkId,
                lastPlayedEpochMs = now
            )
        )
        _recentlyPlayed.value = current.take(MAX_RECENTLY_PLAYED)
        persistCurrentCatalog()
    }

    private fun Album.contentEquals(other: Album): Boolean =
        this.copy(updatedAtEpochMs = 0L) == other.copy(updatedAtEpochMs = 0L)

    private fun Track.contentEquals(other: Track): Boolean =
        this.copy(updatedAtEpochMs = 0L) == other.copy(updatedAtEpochMs = 0L)

    private fun Playlist.contentEquals(other: Playlist): Boolean =
        this.copy(updatedAtEpochMs = 0L) == other.copy(updatedAtEpochMs = 0L)

    private fun List<Track>.playlistContentEquals(other: List<Track>): Boolean {
        if (this.size != other.size) return false
        for (i in indices) {
            if (!this[i].contentEquals(other[i])) return false
        }
        return true
    }

    suspend fun upsertCatalogBatch(
        artists: List<Artist> = emptyList(),
        albums: List<Album> = emptyList(),
        tracks: List<Track> = emptyList(),
        playlists: List<Playlist> = emptyList(),
        persist: Boolean = true
    ) {
        val changed = upsertCatalogBatchTrackingChanges(
            artists = artists,
            albums = albums,
            tracks = tracks,
            playlists = playlists,
            persist = persist
        )
        if (persist && changed) {
            _catalogRevision.value += 1L
        }
    }

    private suspend fun upsertCatalogBatchTrackingChanges(
        artists: List<Artist> = emptyList(),
        albums: List<Album> = emptyList(),
        tracks: List<Track> = emptyList(),
        playlists: List<Playlist> = emptyList(),
        persist: Boolean = true
    ): Boolean = mutex.withLock {
        var changed = false
        if (artists.isNotEmpty()) {
            val current = _artistsById.value
            val updated = current.toMutableMap()
            for (item in artists) {
                val prev = current[item.id]
                if (prev == null || prev != item) {
                    changed = true
                }
                updated[item.id] = item
            }
            _artistsById.value = updated
        }
        if (albums.isNotEmpty()) {
            val current = _albumsById.value
            val updated = current.toMutableMap()
            for (item in albums) {
                val prev = current[item.id]
                if (prev == null || !prev.contentEquals(item)) {
                    changed = true
                }
                updated[item.id] = item
            }
            _albumsById.value = updated
        }
        if (tracks.isNotEmpty()) {
            val current = _tracksById.value
            val updated = current.toMutableMap()
            for (item in tracks) {
                val prev = current[item.id]
                if (prev == null || !prev.contentEquals(item)) {
                    changed = true
                }
                updated[item.id] = item
            }
            _tracksById.value = updated
        }
        if (playlists.isNotEmpty()) {
            val current = _playlistsById.value
            val updated = current.toMutableMap()
            for (item in playlists) {
                val prev = current[item.id]
                if (prev == null || !prev.contentEquals(item)) {
                    changed = true
                }
                updated[item.id] = item
            }
            _playlistsById.value = updated
        }
        if (persist) {
            persistCurrentCatalog()
        }
        changed
    }

    suspend fun setPlaylistTracks(
        playlistId: String,
        tracks: List<Track>,
        persist: Boolean = true
    ) {
        val changed = setPlaylistTracksTrackingChanges(playlistId, tracks, persist)
        if (persist && changed) {
            _catalogRevision.value += 1L
        }
    }

    private suspend fun setPlaylistTracksTrackingChanges(
        playlistId: String,
        tracks: List<Track>,
        persist: Boolean = true
    ): Boolean = mutex.withLock {
        val existingTracks = _playlistTracks.value[playlistId]
        var changed = existingTracks == null || !existingTracks.playlistContentEquals(tracks)
        _playlistTracks.value = _playlistTracks.value.toMutableMap().apply {
            put(playlistId, tracks)
        }
        val existingPlaylist = _playlistsById.value[playlistId]
        if (existingPlaylist != null && existingPlaylist.trackCount == 0 && tracks.isNotEmpty()) {
            _playlistsById.value = _playlistsById.value.toMutableMap().apply {
                put(playlistId, existingPlaylist.copy(trackCount = tracks.size))
            }
            changed = true
        }
        if (persist) {
            persistCurrentCatalog()
        }
        changed
    }

    suspend fun ensurePlaylistTracksLoaded(
        provider: MusicServerProvider,
        config: ServerConnectionConfig,
        playlistId: String,
        offlineOnly: Boolean = false
    ): List<Track> {
        val existing = getPlaylistTracksOrdered(playlistId, offlineOnly)
            .ifEmpty { getPlaylistTracksOrdered(playlistId, false) }
        if (existing.isNotEmpty() || config.serverId == "openplayer-demo") {
            return existing
        }
        val fetched = withContext(Dispatchers.Default) {
            provider.fetchPlaylistTracks(config, playlistId).getOrDefault(emptyList())
        }
        if (fetched.isNotEmpty()) {
            setPlaylistTracks(playlistId, fetched, persist = true)
        }
        return getPlaylistTracksOrdered(playlistId, offlineOnly)
            .ifEmpty { getPlaylistTracksOrdered(playlistId, false) }
    }

    suspend fun updateCachedTrackIds(trackIds: Set<String>) = mutex.withLock {
        _cachedTrackIds.value = trackIds
        persistCurrentCatalog()
    }

    fun setCachedTrackIdsImmediate(trackIds: Set<String>) {
        _cachedTrackIds.value = trackIds
        persistCurrentCatalog()
    }

    suspend fun syncWithServer(
        provider: MusicServerProvider,
        config: ServerConnectionConfig,
        pageSize: Int = 250,
        forceFullSync: Boolean = false,
        silent: Boolean = false,
        reconcileDeletions: Boolean = forceFullSync
    ): Result<Int> = withContext(Dispatchers.Default) {
        syncMutex.withLock {
            var switchedServer = false
            mutex.withLock {
                val hasForeignOwner = _ownerServerId != null && _ownerServerId != config.serverId
                val hasForeignData = _tracksById.value.values.any { it.serverId != config.serverId } ||
                    _albumsById.value.values.any { it.serverId != config.serverId } ||
                    _artistsById.value.values.any { it.serverId != config.serverId } ||
                    _playlistsById.value.values.any { it.serverId != config.serverId }
                if (hasForeignOwner || hasForeignData) {
                    clearStateLocked()
                    persistCurrentCatalog()
                    switchedServer = true
                }
                _ownerServerId = config.serverId
            }
            val rawLastSync = if (forceFullSync) null else _lastSyncTimestampByServer[config.serverId]
            val minDate = rawLastSync?.let { (it - CLOCK_SKEW_OVERLAP_MS).coerceAtLeast(0L) }
            val isFullFetch = (minDate == null)
            var totalSynced = 0
            var artistsSynced = 0
            var albumsSynced = 0
            var hasPartialChanges = false
            var hasCatalogContentChanges = switchedServer

            val seenArtistIds = mutableSetOf<String>()
            val seenAlbumIds = mutableSetOf<String>()
            val seenTrackIds = mutableSetOf<String>()
            val seenPlaylistIds = mutableSetOf<String>()

            if (silent) {
                _isBackgroundSyncRunning.value = true
            } else {
                _syncState.value = CatalogSyncState(
                    isSyncing = true,
                    phase = "Syncing artists...",
                    lastResultMessage = null,
                    isError = false
                )
            }

            try {
                var startIndex = 0
                while (true) {
                    val page = provider.fetchArtistsPage(config, startIndex, pageSize).getOrThrow()
                    page.items.forEach { seenArtistIds.add(it.id) }
                    if (upsertCatalogBatchTrackingChanges(artists = page.items, persist = false)) {
                        hasCatalogContentChanges = true
                    }
                    artistsSynced += page.items.size
                    hasPartialChanges = hasPartialChanges || page.items.isNotEmpty()
                    if (!silent) {
                        _syncState.value = _syncState.value.copy(
                            phase = "Syncing artists ($artistsSynced)...",
                            artistsSynced = artistsSynced
                        )
                    }
                    startIndex += page.items.size
                    if (!page.hasMore || page.items.isEmpty()) break
                }

                startIndex = 0
                if (!silent) {
                    _syncState.value = _syncState.value.copy(phase = "Syncing albums...")
                }
                while (true) {
                    val page = provider.fetchAlbumsPage(config, startIndex, pageSize, minDate).getOrThrow()
                    page.items.forEach { seenAlbumIds.add(it.id) }
                    if (upsertCatalogBatchTrackingChanges(albums = page.items, persist = false)) {
                        hasCatalogContentChanges = true
                    }
                    albumsSynced += page.items.size
                    hasPartialChanges = hasPartialChanges || page.items.isNotEmpty()
                    if (!silent) {
                        _syncState.value = _syncState.value.copy(
                            phase = "Syncing albums ($albumsSynced)...",
                            albumsSynced = albumsSynced
                        )
                    }
                    startIndex += page.items.size
                    if (!page.hasMore || page.items.isEmpty()) break
                }

                startIndex = 0
                if (!silent) {
                    _syncState.value = _syncState.value.copy(phase = "Syncing tracks...")
                }
                while (true) {
                    val page = provider.fetchTracksPage(config, startIndex, pageSize, minDate).getOrThrow()
                    page.items.forEach { seenTrackIds.add(it.id) }
                    if (upsertCatalogBatchTrackingChanges(tracks = page.items, persist = false)) {
                        hasCatalogContentChanges = true
                    }
                    totalSynced += page.items.size
                    hasPartialChanges = hasPartialChanges || page.items.isNotEmpty()
                    if (!silent) {
                        _syncState.value = _syncState.value.copy(
                            phase = "Syncing tracks ($totalSynced)...",
                            tracksSynced = totalSynced
                        )
                    }
                    startIndex += page.items.size
                    if (!page.hasMore || page.items.isEmpty()) break
                }

                if (!silent) {
                    _syncState.value = _syncState.value.copy(phase = "Fetching playlists...")
                }
                val playlists = provider.fetchPlaylists(config).getOrDefault(emptyList())
                playlists.forEach { seenPlaylistIds.add(it.id) }
                if (upsertCatalogBatchTrackingChanges(playlists = playlists, persist = false)) {
                    hasCatalogContentChanges = true
                }
                if (playlists.isNotEmpty()) {
                    hasPartialChanges = true
                }
                if (!silent) {
                    _syncState.value = _syncState.value.copy(totalPlaylists = playlists.size)
                }

                for ((idx, playlist) in playlists.withIndex()) {
                    if (!silent) {
                        _syncState.value = _syncState.value.copy(
                            phase = "Syncing playlists (${idx + 1}/${playlists.size}): ${playlist.name}...",
                            playlistsSynced = idx
                        )
                    }
                    val pTracksResult = provider.fetchPlaylistTracks(config, playlist.id)
                    val pTracks = pTracksResult.getOrNull()
                    if (pTracks != null) {
                        val existingTracks = _playlistTracks.value[playlist.id].orEmpty()
                        if (pTracks.isNotEmpty() || playlist.trackCount == 0 || existingTracks.isEmpty()) {
                            if (setPlaylistTracksTrackingChanges(playlist.id, pTracks, persist = false)) {
                                hasCatalogContentChanges = true
                            }
                            hasPartialChanges = true
                        }
                    }
                }

                val nowMs = clockMs()
                mutex.withLock {
                    if (isFullFetch && reconcileDeletions) {
                        val filteredArtists = _artistsById.value.filter { (id, artist) ->
                            artist.serverId != config.serverId || id in seenArtistIds
                        }
                        if (filteredArtists.size != _artistsById.value.size) {
                            _artistsById.value = filteredArtists
                            hasCatalogContentChanges = true
                        }

                        val filteredAlbums = _albumsById.value.filter { (id, album) ->
                            album.serverId != config.serverId || id in seenAlbumIds
                        }
                        if (filteredAlbums.size != _albumsById.value.size) {
                            _albumsById.value = filteredAlbums
                            hasCatalogContentChanges = true
                        }

                        if (seenTrackIds.isNotEmpty() || (seenAlbumIds.isEmpty() && seenArtistIds.isEmpty())) {
                            val filteredTracks = _tracksById.value.filter { (id, track) ->
                                track.serverId != config.serverId || id in seenTrackIds
                            }
                            if (filteredTracks.size != _tracksById.value.size) {
                                _tracksById.value = filteredTracks
                                hasCatalogContentChanges = true
                            }
                        }

                        val filteredPlaylists = _playlistsById.value.filter { (id, pl) ->
                            pl.serverId != config.serverId || id in seenPlaylistIds
                        }
                        if (filteredPlaylists.size != _playlistsById.value.size) {
                            _playlistsById.value = filteredPlaylists
                            val activePlaylistIds = filteredPlaylists.keys
                            _playlistTracks.value = _playlistTracks.value.filterKeys { it in activePlaylistIds }
                            hasCatalogContentChanges = true
                        }
                    }

                    _lastSyncTimestampByServer[config.serverId] = nowMs
                    if (isFullFetch) {
                        _lastFullSyncTimestampByServer[config.serverId] = nowMs
                    }
                    persistCurrentCatalog()
                }

                if (hasCatalogContentChanges) {
                    _catalogRevision.value += 1L
                }

                if (!silent) {
                    val summaryMessage =
                        "Sync complete • ${_tracksById.value.size} tracks, ${_albumsById.value.size} albums, ${_playlistsById.value.size} playlists"
                    _syncState.value = CatalogSyncState(
                        isSyncing = false,
                        phase = "",
                        artistsSynced = artistsSynced,
                        albumsSynced = albumsSynced,
                        tracksSynced = totalSynced,
                        playlistsSynced = playlists.size,
                        totalPlaylists = playlists.size,
                        lastResultMessage = summaryMessage,
                        isError = false,
                        completedAtEpochMs = nowMs
                    )
                }
                Result.success(totalSynced)
            } catch (ce: CancellationException) {
                if (hasPartialChanges) {
                    withContext(NonCancellable) {
                        mutex.withLock { persistCurrentCatalog() }
                    }
                    if (hasCatalogContentChanges) {
                        _catalogRevision.value += 1L
                    }
                }
                if (!silent) {
                    _syncState.value = _syncState.value.copy(
                        isSyncing = false,
                        phase = ""
                    )
                }
                throw ce
            } catch (err: Throwable) {
                if (hasPartialChanges) {
                    mutex.withLock { persistCurrentCatalog() }
                    if (hasCatalogContentChanges) {
                        _catalogRevision.value += 1L
                    }
                }
                if (!silent) {
                    val nowMs = clockMs()
                    _syncState.value = _syncState.value.copy(
                        isSyncing = false,
                        phase = "",
                        lastResultMessage = "Sync failed: ${err.message ?: "Connection error"}",
                        isError = true,
                        completedAtEpochMs = nowMs
                    )
                }
                Result.failure(err)
            } finally {
                if (silent) {
                    _isBackgroundSyncRunning.value = false
                }
            }
        }
    }

    fun getAlbumTracksOrdered(albumId: String, offlineOnly: Boolean = false): List<Track> =
        filterTracks(offlineOnly)
            .filter { it.albumId == albumId }
            .sortedWith(compareBy<Track> { it.discNumber }.thenBy { it.trackNumber })

    fun getArtistTracks(artistId: String, offlineOnly: Boolean = false): List<Track> {
        val artist = _artistsById.value[artistId]
        val artistName = artist?.name?.lowercase()?.trim()
        return filterTracks(offlineOnly)
            .filter { track ->
                track.artistId == artistId ||
                    (artistName != null && track.artistName.lowercase().trim() == artistName) ||
                    (artistName != null && track.albumArtistName.lowercase().trim() == artistName) ||
                    (artistName != null && track.featuredArtists.any { it.lowercase().trim() == artistName })
            }
            .sortedWith(compareBy<Track> { it.albumTitle }.thenBy { it.trackNumber })
    }

    fun getGenreTracks(genre: String, offlineOnly: Boolean = false): List<Track> {
        val target = genre.lowercase().trim()
        return filterTracks(offlineOnly)
            .filter { track -> track.genres.any { it.lowercase().trim() == target } }
            .sortedWith(compareBy<Track> { it.artistName }.thenBy { it.albumTitle }.thenBy { it.trackNumber })
    }

    fun getFavoriteTracks(offlineOnly: Boolean = false): List<Track> =
        filterTracks(offlineOnly).filter { it.isFavorite }

    fun getFavoriteShuffle(
        offlineOnly: Boolean = false,
        random: Random = Random.Default,
        excludePodcasts: Boolean = true
    ): List<Track> =
        getFavoriteTracks(offlineOnly)
            .filter { if (excludePodcasts) !it.isPodcast else true }
            .shuffled(random)

    suspend fun updateTrackFavorite(trackId: String, isFavorite: Boolean) {
        val changed = mutex.withLock {
            val existing = _tracksById.value[trackId] ?: return@withLock false
            if (existing.isFavorite == isFavorite) return@withLock false
            val updated = existing.copy(isFavorite = isFavorite)
            _tracksById.value = _tracksById.value + (trackId to updated)
            val updatedPlaylistTracks = _playlistTracks.value.mapValues { (_, tracks) ->
                tracks.map { if (it.id == trackId) it.copy(isFavorite = isFavorite) else it }
            }
            _playlistTracks.value = updatedPlaylistTracks
            persistCurrentCatalog()
            true
        }
        if (changed) {
            _catalogRevision.value += 1L
        }
    }

    fun getPlaylistTracksOrdered(playlistId: String, offlineOnly: Boolean = false): List<Track> {
        val raw = _playlistTracks.value[playlistId].orEmpty()
        return if (offlineOnly) {
            val cached = _cachedTrackIds.value
            raw.filter { it.id in cached }
        } else {
            raw
        }
    }

    fun getFullLibraryShuffle(
        limit: Int = 500,
        offlineOnly: Boolean = false,
        random: Random = Random.Default,
        excludePodcasts: Boolean = true
    ): List<Track> =
        filterTracks(offlineOnly)
            .filter { if (excludePodcasts) !it.isPodcast else true }
            .shuffled(random)
            .take(limit)

    fun getAvailableGenres(offlineOnly: Boolean = false): List<GenreSummary> {
        val tracks = filterTracks(offlineOnly)
        val genreToTracks = mutableMapOf<String, MutableList<Track>>()
        for (track in tracks) {
            for (genre in track.genres) {
                val normalized = genre.trim()
                if (normalized.isNotEmpty()) {
                    genreToTracks.getOrPut(normalized) { mutableListOf() }.add(track)
                }
            }
        }
        return genreToTracks.entries
            .map { (genre, list) ->
                GenreSummary(
                    name = genre,
                    trackCount = list.size,
                    albumCount = list.mapNotNull { it.albumId }.distinct().size
                )
            }
            .sortedByDescending { it.trackCount }
    }

    fun getGenreShuffle(
        genres: Set<String>,
        limit: Int = 300,
        offlineOnly: Boolean = false,
        random: Random = Random.Default
    ): List<Track> {
        val normalizedTargets = genres.map { it.lowercase().trim().replace("-", "").replace(" ", "") }.toSet()
        val isExplicitSpokenTarget = normalizedTargets.any { it.contains("podcast") || it.contains("audiobook") }
        return filterTracks(offlineOnly)
            .filter { track ->
                (isExplicitSpokenTarget || !track.isPodcast) &&
                    track.genres.any { it.lowercase().trim().replace("-", "").replace(" ", "") in normalizedTargets }
            }
            .let { if (isExplicitSpokenTarget) it else it.shuffled(random) }
            .take(limit)
    }

    fun getAvailableDecades(offlineOnly: Boolean = false): List<DecadeSummary> {
        val tracks = filterTracks(offlineOnly).filterNot { it.isPodcast }
        return tracks
            .mapNotNull { t -> t.decade?.let { it to t } }
            .groupBy({ it.first }, { it.second })
            .map { (decade, list) ->
                DecadeSummary(
                    decade = decade,
                    label = "${decade}s",
                    trackCount = list.size,
                    albumCount = list.mapNotNull { it.albumId }.distinct().size
                )
            }
            .sortedBy { it.decade }
    }

    fun getDecadeShuffle(
        decades: Set<Int>,
        limit: Int = 300,
        offlineOnly: Boolean = false,
        random: Random = Random.Default
    ): List<Track> =
        filterTracks(offlineOnly)
            .filter { track -> !track.isPodcast && track.decade != null && track.decade in decades }
            .shuffled(random)
            .take(limit)

    fun getArtistBestOf(
        artistIdOrName: String,
        limit: Int = 50,
        shuffleTopTracks: Boolean = false,
        offlineOnly: Boolean = false,
        random: Random = Random.Default
    ): List<Track> {
        val targetLower = artistIdOrName.lowercase().trim()
        val matching = filterTracks(offlineOnly).filter { track ->
            track.artistId == artistIdOrName ||
                track.artistName.lowercase() == targetLower ||
                track.albumArtistName.lowercase() == targetLower ||
                track.featuredArtists.any { it.lowercase() == targetLower }
        }
        val ranked = matching
            .sortedWith(
                compareByDescending<Track> { it.bestOfScore }
                    .thenByDescending { it.playCount }
                    .thenBy { it.trackNumber }
            )
            .take(limit)
        return if (shuffleTopTracks && matching.none { it.isPodcast }) ranked.shuffled(random) else ranked
    }

    fun getArtistShuffle(
        artistIdOrName: String,
        offlineOnly: Boolean = false,
        random: Random = Random.Default
    ): List<Track> {
        val targetLower = artistIdOrName.lowercase().trim()
        val matching = filterTracks(offlineOnly)
            .filter { track ->
                track.artistId == artistIdOrName ||
                    track.artistName.lowercase() == targetLower ||
                    track.albumArtistName.lowercase() == targetLower ||
                    track.featuredArtists.any { it.lowercase() == targetLower }
            }
        return if (matching.any { it.isPodcast }) {
            matching.sortedWith(compareBy<Track> { it.discNumber }.thenBy { it.trackNumber })
        } else {
            matching.shuffled(random)
        }
    }

    fun searchCatalog(query: String, offlineOnly: Boolean = false): List<Track> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return filterTracks(offlineOnly)
        return filterTracks(offlineOnly).filter { track ->
            track.title.lowercase().contains(q) ||
                track.artistName.lowercase().contains(q) ||
                track.albumTitle.lowercase().contains(q) ||
                track.genres.any { it.lowercase().contains(q) }
        }
    }

    fun searchAll(
        query: String,
        offlineOnly: Boolean = false,
        pinnedAlbumIds: Set<String> = emptySet(),
        pinnedPlaylistIds: Set<String> = emptySet()
    ): CatalogSearchResults {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return CatalogSearchResults()
        val matchingArtists = getArtists(offlineOnly).filter { artist ->
            artist.name.lowercase().contains(q) ||
                artist.genres.any { it.lowercase().contains(q) }
        }
        val matchingAlbums = getAlbums(offlineOnly, pinnedAlbumIds).filter { album ->
            album.title.lowercase().contains(q) ||
                album.artistName.lowercase().contains(q) ||
                album.genres.any { it.lowercase().contains(q) }
        }
        val matchingPlaylists = getPlaylists(offlineOnly, pinnedPlaylistIds).filter { playlist ->
            playlist.name.lowercase().contains(q) ||
                (playlist.description?.lowercase()?.contains(q) == true)
        }
        val matchingTracks = searchCatalog(q, offlineOnly)
        return CatalogSearchResults(
            artists = matchingArtists,
            albums = matchingAlbums,
            playlists = matchingPlaylists,
            tracks = matchingTracks
        )
    }

    private fun filterTracks(offlineOnly: Boolean): List<Track> {
        val all = _tracksById.value.values.toList()
        if (!offlineOnly) return all
        val cached = _cachedTrackIds.value
        return all.filter { it.id in cached }
    }

    private fun clearStateLocked() {
        _tracksById.value = emptyMap()
        _albumsById.value = emptyMap()
        _artistsById.value = emptyMap()
        _playlistsById.value = emptyMap()
        _playlistTracks.value = emptyMap()
        _cachedTrackIds.value = emptySet()
        _recentlyPlayed.value = emptyList()
        _lastSyncTimestampByServer.clear()
        _lastFullSyncTimestampByServer.clear()
        _serverScanFingerprintByServer.clear()
        _ownerServerId = null
    }

    suspend fun clearPlayHistory() = mutex.withLock {
        if (_recentlyPlayed.value.isNotEmpty()) {
            _recentlyPlayed.value = emptyList()
            persistCurrentCatalog()
        }
    }

    /**
     * Removes any leftover offline demo catalog entries and demo play history when connected to a real server.
     */
    suspend fun purgeDemoEntries() {
        val changed = mutex.withLock {
            val demoCollectionIds = setOf(
                "demo-alb-1", "demo-alb-2", "demo-alb-3", "demo-alb-4",
                "demo-pl-1", "demo-pl-2", "demo-pl-custom"
            )
            val filteredTracks = _tracksById.value.filterValues { it.serverId != "openplayer-demo" }
            val filteredAlbums = _albumsById.value.filterValues { it.serverId != "openplayer-demo" }
            val filteredArtists = _artistsById.value.filterValues { it.serverId != "openplayer-demo" }
            val filteredPlaylists = _playlistsById.value.filterValues { it.serverId != "openplayer-demo" }
            val filteredPlaylistTracks = _playlistTracks.value.filter { (key, tracks) ->
                key !in demoCollectionIds && tracks.none { it.serverId == "openplayer-demo" }
            }
            val filteredRecents = _recentlyPlayed.value.filterNot { it.id in demoCollectionIds }
            val hadDemoTimestamp = _lastSyncTimestampByServer.remove("openplayer-demo") != null
            val hadDemoFullTimestamp = _lastFullSyncTimestampByServer.remove("openplayer-demo") != null
            val hadDemoFingerprint = _serverScanFingerprintByServer.remove("openplayer-demo") != null
            val anyChanged = hadDemoTimestamp ||
                hadDemoFullTimestamp ||
                hadDemoFingerprint ||
                filteredTracks.size != _tracksById.value.size ||
                filteredAlbums.size != _albumsById.value.size ||
                filteredArtists.size != _artistsById.value.size ||
                filteredPlaylists.size != _playlistsById.value.size ||
                filteredPlaylistTracks.size != _playlistTracks.value.size ||
                filteredRecents.size != _recentlyPlayed.value.size
            if (anyChanged) {
                _tracksById.value = filteredTracks
                _albumsById.value = filteredAlbums
                _artistsById.value = filteredArtists
                _playlistsById.value = filteredPlaylists
                _playlistTracks.value = filteredPlaylistTracks
                _recentlyPlayed.value = filteredRecents
                persistCurrentCatalog()
            }
            anyChanged
        }
        if (changed) {
            _catalogRevision.value += 1L
        }
    }

    suspend fun clear() {
        mutex.withLock {
            clearStateLocked()
            _syncState.value = CatalogSyncState()
            persister?.invoke(null)
        }
        _catalogRevision.value += 1L
    }

    companion object {
        const val MAX_RECENTLY_PLAYED = 100
        private const val CLOCK_SKEW_OVERLAP_MS = 300_000L
        val shared = OpenPlayerCatalogRepository()
    }
}
