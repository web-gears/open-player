package org.openplayer.core.database

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.Clock
import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.model.ServerType
import org.openplayer.core.provider.MusicServerProvider
import org.openplayer.core.provider.ServerConnectionConfig
import org.openplayer.core.provider.isDemo

enum class PeriodicSyncOutcome {
    SKIPPED_NOT_CONFIGURED,
    SKIPPED_DEMO,
    SKIPPED_OFFLINE,
    SKIPPED_AUTH_BLOCKED,
    SKIPPED_ALREADY_SYNCING,
    SKIPPED_NOT_STALE,
    SKIPPED_UNCHANGED_FINGERPRINT,
    SYNCED_INCREMENTAL,
    SYNCED_FULL,
    FAILED_AUTH,
    FAILED_TRANSIENT
}

data class PeriodicSyncPolicy(
    val incrementalIntervalMs: Long = CatalogSyncCoordinator.DEFAULT_INCREMENTAL_WIFI_INTERVAL_MS,
    val fullReconcileIntervalMs: Long = CatalogSyncCoordinator.DEFAULT_FULL_RECONCILE_INTERVAL_MS,
    val allowFullReconciliation: Boolean = true,
    val reconcilePinnedCache: Boolean = true
) {
    /**
     * Hard minimum floor: automatic full library syncs never run more often than once every 24 hours.
     */
    val effectiveFullReconcileIntervalMs: Long
        get() = fullReconcileIntervalMs.coerceAtLeast(CatalogSyncCoordinator.MIN_FULL_AUTO_SYNC_INTERVAL_MS)
}

/**
 * Coordinates silent background & foreground periodic library synchronization across platforms.
 *
 * Enforces:
 * - Zero visible sync indicators during periodic runs (`silent = true`).
 * - Minimum 24-hour floor on automatic full library syncs (`MIN_FULL_AUTO_SYNC_INTERVAL_MS`).
 * - Lightweight scan-fingerprint pre-flight check for Navidrome/Subsonic servers.
 * - Incremental `MinDateLastSaved` deltas on Jellyfin with weekly unmetered Wi-Fi full reconciliation.
 * - Auth-failure circuit breaker (stops background retries on HTTP 401/403 until token changes).
 */
class CatalogSyncCoordinator(
    private val catalogRepo: OpenPlayerCatalogRepository = OpenPlayerCatalogRepository.shared,
    private val cacheManager: DualTierCacheManager = DualTierCacheManager.shared,
    private val clockMs: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {
    private val runMutex = Mutex()
    private var authBlockedToken: String? = null

    suspend fun runPeriodicSyncIfDue(
        provider: MusicServerProvider,
        config: ServerConnectionConfig?,
        policy: PeriodicSyncPolicy,
        isUnmeteredNetwork: Boolean,
        silent: Boolean = true
    ): PeriodicSyncOutcome {
        if (config == null) return PeriodicSyncOutcome.SKIPPED_NOT_CONFIGURED
        if (config.isDemo) return PeriodicSyncOutcome.SKIPPED_DEMO
        if (cacheManager.qualityConfig.value.offlineOnlyMode) return PeriodicSyncOutcome.SKIPPED_OFFLINE
        if (catalogRepo.isAnySyncRunning) return PeriodicSyncOutcome.SKIPPED_ALREADY_SYNCING

        return runMutex.withLock {
            if (config.isDemo) return@withLock PeriodicSyncOutcome.SKIPPED_DEMO
            if (cacheManager.qualityConfig.value.offlineOnlyMode) return@withLock PeriodicSyncOutcome.SKIPPED_OFFLINE
            if (catalogRepo.isAnySyncRunning) return@withLock PeriodicSyncOutcome.SKIPPED_ALREADY_SYNCING
            if (authBlockedToken != null && authBlockedToken == config.accessToken) {
                return@withLock PeriodicSyncOutcome.SKIPPED_AUTH_BLOCKED
            }
            if (authBlockedToken != null && authBlockedToken != config.accessToken) {
                authBlockedToken = null
            }

            val nowMs = clockMs()
            val lastSync = catalogRepo.lastSyncTimestamp(config.serverId)
            val lastFullSync = catalogRepo.lastFullSyncTimestamp(config.serverId) ?: lastSync

            if (lastSync != null && nowMs - lastSync < policy.incrementalIntervalMs) {
                return@withLock PeriodicSyncOutcome.SKIPPED_NOT_STALE
            }

            val fullDue = lastFullSync == null ||
                (nowMs - lastFullSync >= policy.effectiveFullReconcileIntervalMs)

            if (config.providerType == ServerType.NAVIDROME) {
                // Navidrome has no track-level delta endpoint and performs a full catalog crawl.
                // Enforce the >= 24h full auto-sync floor strictly so it never crawls more often.
                if (lastFullSync != null && nowMs - lastFullSync < MIN_FULL_AUTO_SYNC_INTERVAL_MS) {
                    return@withLock PeriodicSyncOutcome.SKIPPED_NOT_STALE
                }

                val fingerprint = provider.fetchLibraryFingerprint(config).getOrNull()
                val previousFingerprint = catalogRepo.serverScanFingerprint(config.serverId)
                if (fingerprint != null && previousFingerprint == fingerprint && !fullDue) {
                    return@withLock PeriodicSyncOutcome.SKIPPED_UNCHANGED_FINGERPRINT
                }

                val result = try {
                    catalogRepo.syncWithServer(
                        provider = provider,
                        config = config,
                        forceFullSync = true,
                        silent = silent,
                        reconcileDeletions = true
                    )
                } catch (ce: CancellationException) {
                    throw ce
                }

                val err = result.exceptionOrNull()
                if (err != null) {
                    return@withLock classifySyncFailure(err, config)
                }

                if (fingerprint != null) {
                    catalogRepo.updateServerScanFingerprint(config.serverId, fingerprint)
                }
                maybeReconcilePinnedCache(provider, config, policy, isUnmeteredNetwork)
                return@withLock PeriodicSyncOutcome.SYNCED_FULL
            }

            // Jellyfin (and other providers supporting MinDateLastSaved incremental fetch):
            val doFullReconcile = policy.allowFullReconciliation && isUnmeteredNetwork && fullDue
            val result = try {
                catalogRepo.syncWithServer(
                    provider = provider,
                    config = config,
                    forceFullSync = doFullReconcile,
                    silent = silent,
                    reconcileDeletions = doFullReconcile
                )
            } catch (ce: CancellationException) {
                throw ce
            }

            val err = result.exceptionOrNull()
            if (err != null) {
                return@withLock classifySyncFailure(err, config)
            }

            maybeReconcilePinnedCache(provider, config, policy, isUnmeteredNetwork)
            if (doFullReconcile) PeriodicSyncOutcome.SYNCED_FULL else PeriodicSyncOutcome.SYNCED_INCREMENTAL
        }
    }

    private fun classifySyncFailure(err: Throwable, config: ServerConnectionConfig): PeriodicSyncOutcome {
        val msg = err.message.orEmpty().lowercase()
        val isAuthError = "401" in msg ||
            "403" in msg ||
            "unauthorized" in msg ||
            "forbidden" in msg
        return if (isAuthError) {
            authBlockedToken = config.accessToken
            PeriodicSyncOutcome.FAILED_AUTH
        } else {
            PeriodicSyncOutcome.FAILED_TRANSIENT
        }
    }

    private suspend fun maybeReconcilePinnedCache(
        provider: MusicServerProvider,
        config: ServerConnectionConfig,
        policy: PeriodicSyncPolicy,
        isUnmeteredNetwork: Boolean
    ) {
        if (!policy.reconcilePinnedCache || !isUnmeteredNetwork || cacheManager.qualityConfig.value.offlineOnlyMode) {
            return
        }
        runCatching {
            cacheManager.reconcilePinnedCollections(
                favoriteTracksProvider = { catalogRepo.getFavoriteTracks(offlineOnly = false) },
                playlistTracksProvider = { plId -> catalogRepo.getPlaylistTracksOrdered(plId, offlineOnly = false) },
                albumTracksProvider = { albId -> catalogRepo.getAlbumTracksOrdered(albId, offlineOnly = false) },
                provider = provider,
                serverConfig = config
            )
        }
    }

    companion object {
        const val MIN_FULL_AUTO_SYNC_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L
        const val DEFAULT_FULL_RECONCILE_INTERVAL_MS: Long = 7L * 24L * 60L * 60L * 1000L
        const val DEFAULT_INCREMENTAL_WIFI_INTERVAL_MS: Long = 6L * 60L * 60L * 1000L
        const val DEFAULT_FOREGROUND_WIFI_INTERVAL_MS: Long = 60L * 60L * 1000L
        const val DEFAULT_INCREMENTAL_CELLULAR_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L

        val shared: CatalogSyncCoordinator = CatalogSyncCoordinator()
    }
}
