package org.openplayer.core.cache

import org.openplayer.core.model.*
import org.openplayer.core.provider.MusicServerProvider
import org.openplayer.core.provider.ServerConnectionConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Manages OpenPlayer's two-tier audio storage:
 * 1. **Tier 1 — Rolling LRU Cache:** Automatically stores streamed tracks and evicts
 *    least-recently-played items when [StreamingQualityConfig.rollingCacheMaxBytes],
 *    [StreamingQualityConfig.rollingCacheMaxTrackCount], or [StreamingQualityConfig.maxOverallCacheBytes]
 *    is exceeded.
 * 2. **Tier 2 — Pinned Permanent Cache:** Immediately downloads and stores user-selected
 *    Playlists, Albums, and Favorites permanently offline upon confirmation. Pinned tracks
 *    are never evicted by the rolling LRU cleaner.
 */
class DualTierCacheManager(
    initialConfig: StreamingQualityConfig = StreamingQualityConfig()
) {
    private val mutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var persister: ((String?) -> Unit)? = null
    private var cacheDirectoryProvider: (() -> String)? = null
    private var trackDownloader: (suspend (streamUrl: String, targetFilePath: String, estimatedSizeBytes: Long) -> Long)? = null
    private var fileDeleter: ((localFilePath: String) -> Unit)? = null
    private var cachedTrackIdsListener: ((Set<String>) -> Unit)? = null

    private val _qualityConfig = MutableStateFlow(initialConfig)
    val qualityConfig: StateFlow<StreamingQualityConfig> = _qualityConfig.asStateFlow()

    private val _entriesByTrackId = MutableStateFlow<Map<String, CachedAudioEntry>>(emptyMap())
    val entriesByTrackId: StateFlow<Map<String, CachedAudioEntry>> = _entriesByTrackId.asStateFlow()

    private val _pinnedPlaylists = MutableStateFlow<Set<String>>(emptySet())
    val pinnedPlaylists: StateFlow<Set<String>> = _pinnedPlaylists.asStateFlow()

    private val _pinnedAlbums = MutableStateFlow<Set<String>>(emptySet())
    val pinnedAlbums: StateFlow<Set<String>> = _pinnedAlbums.asStateFlow()

    private val _pinnedPlaylistTrackIds = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val pinnedPlaylistTrackIds: StateFlow<Map<String, Set<String>>> = _pinnedPlaylistTrackIds.asStateFlow()

    private val _pinnedAlbumTrackIds = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val pinnedAlbumTrackIds: StateFlow<Map<String, Set<String>>> = _pinnedAlbumTrackIds.asStateFlow()

    private val _favoritePinnedTrackIds = MutableStateFlow<Set<String>>(emptySet())
    val favoritePinnedTrackIds: StateFlow<Set<String>> = _favoritePinnedTrackIds.asStateFlow()

    private val _pinFavoritesEnabled = MutableStateFlow(false)
    val pinFavoritesEnabled: StateFlow<Boolean> = _pinFavoritesEnabled.asStateFlow()

    private val _activeDownloads = MutableStateFlow<Map<String, CollectionDownloadProgress>>(emptyMap())
    val activeDownloads: StateFlow<Map<String, CollectionDownloadProgress>> = _activeDownloads.asStateFlow()

    fun registerPersister(
        persister: (String?) -> Unit,
        loadInitial: () -> String?,
        onCachedTrackIdsChanged: ((Set<String>) -> Unit)? = null,
        loadInitialQualityConfig: (() -> StreamingQualityConfig?)? = null
    ) {
        this.persister = persister
        this.cachedTrackIdsListener = onCachedTrackIdsChanged
        val initialJson = loadInitial()
        var loadedFromSnapshot = false
        if (!initialJson.isNullOrBlank() && _entriesByTrackId.value.isEmpty()) {
            runCatching {
                val snapshot = json.decodeFromString<CacheStateSnapshot>(initialJson)
                _qualityConfig.value = snapshot.qualityConfig
                _entriesByTrackId.value = snapshot.entries.associateBy { it.trackId }
                _pinnedPlaylists.value = snapshot.pinnedPlaylists
                _pinnedAlbums.value = snapshot.pinnedAlbums
                _pinnedPlaylistTrackIds.value = snapshot.pinnedPlaylistTrackIds
                _pinnedAlbumTrackIds.value = snapshot.pinnedAlbumTrackIds
                _favoritePinnedTrackIds.value = snapshot.favoritePinnedTrackIds
                _pinFavoritesEnabled.value = snapshot.pinFavoritesEnabled
                cachedTrackIdsListener?.invoke(_entriesByTrackId.value.keys)
                loadedFromSnapshot = true
            }
        }
        if (!loadedFromSnapshot) {
            loadInitialQualityConfig?.invoke()?.let { savedConfig ->
                _qualityConfig.value = savedConfig
            }
        }
    }

    fun registerFileStore(
        cacheDirectoryProvider: () -> String,
        trackDownloader: suspend (streamUrl: String, targetFilePath: String, estimatedSizeBytes: Long) -> Long,
        fileDeleter: (localFilePath: String) -> Unit
    ) {
        this.cacheDirectoryProvider = cacheDirectoryProvider
        this.trackDownloader = trackDownloader
        this.fileDeleter = fileDeleter
    }

    private fun persistCurrentStateLocked() {
        cachedTrackIdsListener?.invoke(_entriesByTrackId.value.keys)
        val p = persister ?: return
        val snapshot = CacheStateSnapshot(
            qualityConfig = _qualityConfig.value,
            entries = _entriesByTrackId.value.values.toList(),
            pinnedPlaylists = _pinnedPlaylists.value,
            pinnedAlbums = _pinnedAlbums.value,
            pinnedPlaylistTrackIds = _pinnedPlaylistTrackIds.value,
            pinnedAlbumTrackIds = _pinnedAlbumTrackIds.value,
            favoritePinnedTrackIds = _favoritePinnedTrackIds.value,
            pinFavoritesEnabled = _pinFavoritesEnabled.value
        )
        runCatching {
            p(json.encodeToString(snapshot))
        }
    }

    suspend fun updateQualityConfig(config: StreamingQualityConfig) = mutex.withLock {
        val normalizedRollingBytes = config.rollingCacheMaxBytes.coerceAtMost(config.maxOverallCacheBytes)
        _qualityConfig.value = config.copy(rollingCacheMaxBytes = normalizedRollingBytes)
        evictRollingLruIfNeededLocked()
        persistCurrentStateLocked()
    }

    /**
     * Resolves the playback URI for [track] along with its [CacheTier] and [AudioStreamPreset]:
     * 1. Checks Pinned storage first (zero network).
     * 2. Checks Rolling LRU cache second (zero network + updates LRU access timestamp).
     * 3. Otherwise builds the adaptive streaming URL from [provider] for [networkType].
     */
    suspend fun resolvePlaybackSource(
        provider: MusicServerProvider,
        serverConfig: ServerConnectionConfig,
        track: Track,
        networkType: NetworkTransportType
    ): ResolvedPlaybackSource = mutex.withLock {
        val nowMs = Clock.System.now().toEpochMilliseconds()
        val existing = _entriesByTrackId.value[track.id]
        if (existing != null) {
            val touched = existing.copy(lastAccessedEpochMs = nowMs)
            _entriesByTrackId.value = _entriesByTrackId.value + (track.id to touched)
            persistCurrentStateLocked()
            return@withLock ResolvedPlaybackSource(
                uri = touched.localFilePath,
                tier = touched.tier,
                preset = touched.preset,
                isLocalFile = true
            )
        }

        val config = _qualityConfig.value
        if (config.offlineOnlyMode || networkType == NetworkTransportType.OFFLINE) {
            throw IllegalStateException("Track '${track.title}' is not cached for offline playback.")
        }

        val activePreset = config.presetFor(networkType)
        val streamUrl = provider.buildAudioStreamUrl(serverConfig, track, activePreset)
        ResolvedPlaybackSource(
            uri = streamUrl,
            tier = CacheTier.NONE,
            preset = activePreset,
            isLocalFile = false
        )
    }

    /**
     * Records a newly streamed track into the Rolling LRU cache and evicts old rolling entries
     * if the byte budget, track count limit, or overall storage limit is exceeded.
     * Never downgrades an already-pinned track.
     */
    suspend fun recordRollingCacheEntry(
        track: Track,
        localFilePath: String,
        sizeBytes: Long,
        preset: AudioStreamPreset
    ) = mutex.withLock {
        val config = _qualityConfig.value
        if (config.rollingCacheMaxTrackCount <= 0 || config.rollingCacheMaxBytes <= 0L) {
            return@withLock
        }

        val nowMs = Clock.System.now().toEpochMilliseconds()
        val current = _entriesByTrackId.value[track.id]
        val targetTier = if (current?.tier == CacheTier.PINNED_PERMANENT) {
            CacheTier.PINNED_PERMANENT
        } else {
            CacheTier.ROLLING_LRU
        }

        val entry = CachedAudioEntry(
            trackId = track.id,
            serverId = track.serverId,
            localFilePath = localFilePath,
            tier = targetTier,
            sizeBytes = sizeBytes,
            preset = preset,
            lastAccessedEpochMs = nowMs,
            createdAtEpochMs = current?.createdAtEpochMs ?: nowMs
        )
        _entriesByTrackId.value = _entriesByTrackId.value + (track.id to entry)
        evictRollingLruIfNeededLocked()
        persistCurrentStateLocked()
    }

    /**
     * Caches a played/prebuffered track into the Rolling LRU cache on device if not already cached.
     */
    suspend fun cacheStreamedTrackToRolling(
        track: Track,
        provider: MusicServerProvider? = null,
        serverConfig: ServerConnectionConfig? = null,
        networkType: NetworkTransportType = NetworkTransportType.WIFI_OR_ETHERNET
    ) {
        val config = _qualityConfig.value
        if (config.offlineOnlyMode || config.rollingCacheMaxTrackCount <= 0 || config.rollingCacheMaxBytes <= 0L) {
            return
        }
        val existing = mutex.withLock { _entriesByTrackId.value[track.id] }
        if (existing != null) {
            mutex.withLock {
                val nowMs = Clock.System.now().toEpochMilliseconds()
                _entriesByTrackId.value = _entriesByTrackId.value + (track.id to existing.copy(lastAccessedEpochMs = nowMs))
                persistCurrentStateLocked()
            }
            return
        }

        val preset = config.presetFor(networkType)
        val cacheDir = cacheDirectoryProvider?.invoke() ?: "/data/openplayer/rolling"
        val targetPath = "$cacheDir/${track.id}.audio"
        val estimatedBytes = track.sizeBytes ?: 8_000_000L
        val downloader = trackDownloader
        val actualBytes = if (downloader != null && provider != null && serverConfig != null) {
            val streamUrl = provider.buildAudioStreamUrl(cacheDownloadConfig(serverConfig), track, preset)
            runCatching {
                downloader(streamUrl, targetPath, estimatedBytes)
            }.getOrDefault(0L)
        } else {
            estimatedBytes
        }

        if (actualBytes <= 0L) {
            return
        }

        recordRollingCacheEntry(
            track = track,
            localFilePath = targetPath,
            sizeBytes = actualBytes,
            preset = preset
        )
    }

    /**
     * Pins a collection of tracks (e.g., from a Playlist, Album, or Favorites) into
     * permanent offline storage and immediately downloads all uncached tracks to on-device
     * storage without waiting for playback/streaming.
     */
    suspend fun pinTracksOffline(
        tracks: List<Track>,
        targetType: PinTargetType,
        targetId: String? = null,
        cacheDirectoryPath: String = cacheDirectoryProvider?.invoke() ?: "/data/openplayer/pinned",
        provider: MusicServerProvider? = null,
        serverConfig: ServerConnectionConfig? = null
    ) {
        val progressKey = downloadKey(targetType, targetId)
        val trackIdSet = tracks.map { it.id }.toSet()

        mutex.withLock {
            when (targetType) {
                PinTargetType.FAVORITES_COLLECTION -> {
                    _pinFavoritesEnabled.value = true
                    _favoritePinnedTrackIds.value = trackIdSet
                }
                PinTargetType.PLAYLIST -> targetId?.let { id ->
                    _pinnedPlaylists.value = _pinnedPlaylists.value + id
                    _pinnedPlaylistTrackIds.value = _pinnedPlaylistTrackIds.value + (id to trackIdSet)
                }
                PinTargetType.ALBUM -> targetId?.let { id ->
                    _pinnedAlbums.value = _pinnedAlbums.value + id
                    _pinnedAlbumTrackIds.value = _pinnedAlbumTrackIds.value + (id to trackIdSet)
                }
                PinTargetType.TRACK -> Unit
            }

            _activeDownloads.value = _activeDownloads.value + (
                progressKey to CollectionDownloadProgress(
                    targetType = targetType,
                    targetId = targetId ?: "favorites",
                    totalTracks = tracks.size,
                    completedTracks = 0,
                    isDownloading = tracks.isNotEmpty(),
                    downloadedBytes = 0L
                )
            )
            persistCurrentStateLocked()
        }

        var completedCount = 0
        var totalBytesAccumulated = 0L

        for (track in tracks) {
            // Check if collection was unpinned/cancelled mid-download
            val stillPinned = mutex.withLock {
                when (targetType) {
                    PinTargetType.FAVORITES_COLLECTION -> _pinFavoritesEnabled.value
                    PinTargetType.PLAYLIST -> targetId != null && targetId in _pinnedPlaylists.value
                    PinTargetType.ALBUM -> targetId != null && targetId in _pinnedAlbums.value
                    PinTargetType.TRACK -> true
                }
            }
            if (!stillPinned) break

            val existingEntry = mutex.withLock { _entriesByTrackId.value[track.id] }
            val preset = _qualityConfig.value.offlineDownloadPreset
            val estimatedBytes = track.sizeBytes ?: 8_000_000L
            val targetPath = existingEntry?.localFilePath ?: "$cacheDirectoryPath/${track.id}.audio"

            // If not already cached on disk, download immediately if downloader & server are provided
            val actualSizeBytes = if (existingEntry != null && existingEntry.sizeBytes > 0L) {
                existingEntry.sizeBytes
            } else {
                val downloader = trackDownloader
                if (downloader != null && provider != null && serverConfig != null) {
                    val streamUrl = provider.buildAudioStreamUrl(cacheDownloadConfig(serverConfig), track, preset)
                    runCatching {
                        downloader(streamUrl, targetPath, estimatedBytes)
                    }.getOrDefault(0L)
                } else {
                    estimatedBytes
                }
            }

            mutex.withLock {
                val nowMs = Clock.System.now().toEpochMilliseconds()
                val current = _entriesByTrackId.value[track.id]
                val maxOverall = _qualityConfig.value.maxOverallCacheBytes

                if (actualSizeBytes > 0L) {
                    // Make room in Rolling LRU if overall storage limit would be exceeded
                    val existingContribution = current?.sizeBytes ?: 0L
                    val netIncrease = (actualSizeBytes - existingContribution).coerceAtLeast(0L)
                    if (totalCacheUsedBytesLocked() + netIncrease > maxOverall) {
                        evictRollingLruForTargetBytesLocked((maxOverall - netIncrease).coerceAtLeast(0L))
                    }

                    // Store pinned entry if within overall storage budget
                    if (totalCacheUsedBytesLocked() + netIncrease <= maxOverall) {
                        val updated = _entriesByTrackId.value.toMutableMap()
                        updated[track.id] = CachedAudioEntry(
                            trackId = track.id,
                            serverId = track.serverId,
                            localFilePath = targetPath,
                            tier = CacheTier.PINNED_PERMANENT,
                            sizeBytes = actualSizeBytes,
                            preset = current?.preset ?: preset,
                            lastAccessedEpochMs = nowMs,
                            createdAtEpochMs = current?.createdAtEpochMs ?: nowMs
                        )
                        _entriesByTrackId.value = updated
                        totalBytesAccumulated += actualSizeBytes
                    }
                }

                completedCount += 1
                _activeDownloads.value = _activeDownloads.value + (
                    progressKey to CollectionDownloadProgress(
                        targetType = targetType,
                        targetId = targetId ?: "favorites",
                        totalTracks = tracks.size,
                        completedTracks = completedCount,
                        isDownloading = completedCount < tracks.size,
                        downloadedBytes = totalBytesAccumulated
                    )
                )
                persistCurrentStateLocked()
            }
        }

        mutex.withLock {
            val currentProgress = _activeDownloads.value[progressKey]
            if (currentProgress != null) {
                _activeDownloads.value = _activeDownloads.value + (
                    progressKey to currentProgress.copy(isDownloading = false)
                )
            }
        }
    }

    suspend fun unpinPlaylist(playlistId: String, playlistTrackIds: Set<String> = emptySet()) = mutex.withLock {
        val recordedIds = _pinnedPlaylistTrackIds.value[playlistId].orEmpty()
        val candidateIds = playlistTrackIds + recordedIds
        _pinnedPlaylists.value = _pinnedPlaylists.value - playlistId
        _pinnedPlaylistTrackIds.value = _pinnedPlaylistTrackIds.value - playlistId
        _activeDownloads.value = _activeDownloads.value - downloadKey(PinTargetType.PLAYLIST, playlistId)
        removeUnreferencedPinnedTracksLocked(candidateIds)
        persistCurrentStateLocked()
    }

    suspend fun unpinAlbum(albumId: String, albumTrackIds: Set<String> = emptySet()) = mutex.withLock {
        val recordedIds = _pinnedAlbumTrackIds.value[albumId].orEmpty()
        val candidateIds = albumTrackIds + recordedIds
        _pinnedAlbums.value = _pinnedAlbums.value - albumId
        _pinnedAlbumTrackIds.value = _pinnedAlbumTrackIds.value - albumId
        _activeDownloads.value = _activeDownloads.value - downloadKey(PinTargetType.ALBUM, albumId)
        removeUnreferencedPinnedTracksLocked(candidateIds)
        persistCurrentStateLocked()
    }

    suspend fun setPinFavoritesEnabled(
        enabled: Boolean,
        favoriteTracks: List<Track> = emptyList(),
        provider: MusicServerProvider? = null,
        serverConfig: ServerConnectionConfig? = null
    ) {
        if (enabled) {
            pinTracksOffline(
                tracks = favoriteTracks,
                targetType = PinTargetType.FAVORITES_COLLECTION,
                targetId = "favorites",
                provider = provider,
                serverConfig = serverConfig
            )
        } else {
            mutex.withLock {
                val candidateIds = _favoritePinnedTrackIds.value + favoriteTracks.map { it.id }.toSet()
                _pinFavoritesEnabled.value = false
                _favoritePinnedTrackIds.value = emptySet()
                _activeDownloads.value = _activeDownloads.value - downloadKey(PinTargetType.FAVORITES_COLLECTION, "favorites")
                removeUnreferencedPinnedTracksLocked(candidateIds)
                persistCurrentStateLocked()
            }
        }
    }

    suspend fun clearAllPinnedPlaylists() = mutex.withLock {
        val allPlaylistTrackIds = _pinnedPlaylistTrackIds.value.values.flatten().toSet()
        val playlistIds = _pinnedPlaylists.value
        _pinnedPlaylists.value = emptySet()
        _pinnedPlaylistTrackIds.value = emptyMap()
        val updatedDownloads = _activeDownloads.value.toMutableMap()
        playlistIds.forEach { id -> updatedDownloads.remove(downloadKey(PinTargetType.PLAYLIST, id)) }
        _activeDownloads.value = updatedDownloads
        removeUnreferencedPinnedTracksLocked(allPlaylistTrackIds)
        persistCurrentStateLocked()
    }

    suspend fun clearAllPinnedAlbums() = mutex.withLock {
        val allAlbumTrackIds = _pinnedAlbumTrackIds.value.values.flatten().toSet()
        val albumIds = _pinnedAlbums.value
        _pinnedAlbums.value = emptySet()
        _pinnedAlbumTrackIds.value = emptyMap()
        val updatedDownloads = _activeDownloads.value.toMutableMap()
        albumIds.forEach { id -> updatedDownloads.remove(downloadKey(PinTargetType.ALBUM, id)) }
        _activeDownloads.value = updatedDownloads
        removeUnreferencedPinnedTracksLocked(allAlbumTrackIds)
        persistCurrentStateLocked()
    }

    suspend fun clearAllPinnedAlbumsAndPlaylists() = mutex.withLock {
        val candidateIds = (_pinnedAlbumTrackIds.value.values.flatten() + _pinnedPlaylistTrackIds.value.values.flatten()).toSet()
        _pinnedAlbums.value = emptySet()
        _pinnedAlbumTrackIds.value = emptyMap()
        _pinnedPlaylists.value = emptySet()
        _pinnedPlaylistTrackIds.value = emptyMap()
        _activeDownloads.value = _activeDownloads.value.filterKeys { key ->
            !key.startsWith("ALBUM:") && !key.startsWith("PLAYLIST:")
        }
        removeUnreferencedPinnedTracksLocked(candidateIds)
        persistCurrentStateLocked()
    }

    suspend fun clearRollingCache() = mutex.withLock {
        val currentMap = _entriesByTrackId.value.toMutableMap()
        val rollingEntries = currentMap.values.filter { it.tier == CacheTier.ROLLING_LRU }
        for (entry in rollingEntries) {
            currentMap.remove(entry.trackId)
            fileDeleter?.invoke(entry.localFilePath)
        }
        _entriesByTrackId.value = currentMap
        persistCurrentStateLocked()
    }

    fun rollingCacheUsedBytes(): Long =
        _entriesByTrackId.value.values
            .filter { it.tier == CacheTier.ROLLING_LRU }
            .sumOf { it.sizeBytes }

    fun rollingCacheTrackCount(): Int =
        _entriesByTrackId.value.values
            .count { it.tier == CacheTier.ROLLING_LRU }

    fun pinnedCacheUsedBytes(): Long =
        _entriesByTrackId.value.values
            .filter { it.tier == CacheTier.PINNED_PERMANENT }
            .sumOf { it.sizeBytes }

    fun pinnedCacheTrackCount(): Int =
        _entriesByTrackId.value.values
            .count { it.tier == CacheTier.PINNED_PERMANENT }

    fun totalCacheUsedBytes(): Long =
        _entriesByTrackId.value.values.sumOf { it.sizeBytes }

    fun collectionCachedBytes(trackIds: Collection<String>): Long {
        val entries = _entriesByTrackId.value
        return trackIds.sumOf { id -> entries[id]?.sizeBytes ?: 0L }
    }

    fun collectionCachedTrackCount(trackIds: Collection<String>): Int {
        val entries = _entriesByTrackId.value
        return trackIds.count { id -> id in entries }
    }

    private fun totalCacheUsedBytesLocked(): Long =
        _entriesByTrackId.value.values.sumOf { it.sizeBytes }

    private fun allReferencedPinnedTrackIdsLocked(): Set<String> {
        val refs = mutableSetOf<String>()
        _pinnedPlaylistTrackIds.value.values.forEach { refs.addAll(it) }
        _pinnedAlbumTrackIds.value.values.forEach { refs.addAll(it) }
        if (_pinFavoritesEnabled.value) {
            refs.addAll(_favoritePinnedTrackIds.value)
        }
        return refs
    }

    private fun removeUnreferencedPinnedTracksLocked(candidateTrackIds: Set<String>) {
        val stillReferenced = allReferencedPinnedTrackIdsLocked()
        val updated = _entriesByTrackId.value.toMutableMap()
        val targetIds = if (candidateTrackIds.isNotEmpty()) {
            candidateTrackIds
        } else {
            updated.values.filter { it.tier == CacheTier.PINNED_PERMANENT }.map { it.trackId }.toSet()
        }
        for (id in targetIds) {
            if (id in stillReferenced) continue
            val removed = updated.remove(id)
            if (removed != null) {
                fileDeleter?.invoke(removed.localFilePath)
            }
        }
        _entriesByTrackId.value = updated
    }

    private fun evictRollingLruForTargetBytesLocked(maxAllowedTotalBytes: Long) {
        val map = _entriesByTrackId.value.toMutableMap()
        val rollingSortedOldestFirst = map.values
            .filter { it.tier == CacheTier.ROLLING_LRU }
            .sortedBy { it.lastAccessedEpochMs }

        var currentTotalBytes = map.values.sumOf { it.sizeBytes }
        for (candidate in rollingSortedOldestFirst) {
            if (currentTotalBytes <= maxAllowedTotalBytes) break
            map.remove(candidate.trackId)
            fileDeleter?.invoke(candidate.localFilePath)
            currentTotalBytes -= candidate.sizeBytes
        }
        _entriesByTrackId.value = map
    }

    private fun evictRollingLruIfNeededLocked() {
        val config = _qualityConfig.value
        val maxRollingBytes = config.rollingCacheMaxBytes
        val maxRollingTracks = config.rollingCacheMaxTrackCount
        val maxOverallBytes = config.maxOverallCacheBytes

        val map = _entriesByTrackId.value.toMutableMap()
        val rollingSortedOldestFirst = map.values
            .filter { it.tier == CacheTier.ROLLING_LRU }
            .sortedBy { it.lastAccessedEpochMs }

        var currentRollingBytes = rollingSortedOldestFirst.sumOf { it.sizeBytes }
        var currentRollingCount = rollingSortedOldestFirst.size
        var currentTotalBytes = map.values.sumOf { it.sizeBytes }

        for (candidate in rollingSortedOldestFirst) {
            val exceedsRollingBytes = currentRollingBytes > maxRollingBytes
            val exceedsRollingCount = currentRollingCount > maxRollingTracks
            val exceedsOverallBytes = currentTotalBytes > maxOverallBytes
            if (!exceedsRollingBytes && !exceedsRollingCount && !exceedsOverallBytes) break

            map.remove(candidate.trackId)
            fileDeleter?.invoke(candidate.localFilePath)
            currentRollingBytes -= candidate.sizeBytes
            currentRollingCount -= 1
            currentTotalBytes -= candidate.sizeBytes
        }
        _entriesByTrackId.value = map
    }

    /**
     * Reconciles already-pinned collections (Favorites, Playlists, Albums) after a catalog sync
     * so any newly added tracks are downloaded without re-fetching already cached tracks.
     */
    suspend fun reconcilePinnedCollections(
        favoriteTracksProvider: () -> List<Track>,
        playlistTracksProvider: (String) -> List<Track>,
        albumTracksProvider: (String) -> List<Track>,
        provider: MusicServerProvider,
        serverConfig: ServerConnectionConfig
    ) {
        val (pinFavs, favKnownIds, pinnedPlIds, plKnownIds, pinnedAlbIds, albKnownIds, entries) = mutex.withLock {
            PinnedSnapshot(
                pinFavs = _pinFavoritesEnabled.value,
                favKnownIds = _favoritePinnedTrackIds.value,
                pinnedPlIds = _pinnedPlaylists.value.toSet(),
                plKnownIds = _pinnedPlaylistTrackIds.value,
                pinnedAlbIds = _pinnedAlbums.value.toSet(),
                albKnownIds = _pinnedAlbumTrackIds.value,
                entries = _entriesByTrackId.value
            )
        }

        fun needsSync(tracks: List<Track>, knownIds: Set<String>): Boolean {
            if (tracks.isEmpty()) return false
            val targetIds = tracks.map { it.id }.toSet()
            if (targetIds != knownIds) return true
            return tracks.any { t ->
                val entry = entries[t.id]
                entry == null || entry.sizeBytes <= 0L || entry.tier != CacheTier.PINNED_PERMANENT
            }
        }

        if (pinFavs) {
            val favTracks = favoriteTracksProvider()
            if (needsSync(favTracks, favKnownIds)) {
                pinTracksOffline(
                    tracks = favTracks,
                    targetType = PinTargetType.FAVORITES_COLLECTION,
                    targetId = "favorites",
                    provider = provider,
                    serverConfig = serverConfig
                )
            }
        }
        for (playlistId in pinnedPlIds) {
            val tracks = playlistTracksProvider(playlistId)
            if (needsSync(tracks, plKnownIds[playlistId].orEmpty())) {
                pinTracksOffline(
                    tracks = tracks,
                    targetType = PinTargetType.PLAYLIST,
                    targetId = playlistId,
                    provider = provider,
                    serverConfig = serverConfig
                )
            }
        }
        for (albumId in pinnedAlbIds) {
            val tracks = albumTracksProvider(albumId)
            if (needsSync(tracks, albKnownIds[albumId].orEmpty())) {
                pinTracksOffline(
                    tracks = tracks,
                    targetType = PinTargetType.ALBUM,
                    targetId = albumId,
                    provider = provider,
                    serverConfig = serverConfig
                )
            }
        }
    }

    private fun cacheDownloadConfig(config: ServerConnectionConfig): ServerConnectionConfig =
        if (config.deviceId.endsWith("-cache")) config else config.copy(deviceId = "${config.deviceId}-cache")

    private data class PinnedSnapshot(
        val pinFavs: Boolean,
        val favKnownIds: Set<String>,
        val pinnedPlIds: Set<String>,
        val plKnownIds: Map<String, Set<String>>,
        val pinnedAlbIds: Set<String>,
        val albKnownIds: Map<String, Set<String>>,
        val entries: Map<String, CachedAudioEntry>
    )

    fun downloadKey(targetType: PinTargetType, targetId: String?): String =
        "${targetType.name}:${targetId ?: "favorites"}"

    companion object {
        val shared = DualTierCacheManager()
    }
}

data class ResolvedPlaybackSource(
    val uri: String,
    val tier: CacheTier,
    val preset: AudioStreamPreset,
    val isLocalFile: Boolean
)
