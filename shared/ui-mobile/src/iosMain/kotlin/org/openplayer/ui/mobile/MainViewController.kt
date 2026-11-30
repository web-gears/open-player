package org.openplayer.ui.mobile

import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.openplayer.core.billing.IosBillingSetup
import org.openplayer.core.database.CatalogSyncCoordinator
import org.openplayer.core.database.IosCatalogStorage
import org.openplayer.core.database.PeriodicSyncOutcome
import org.openplayer.core.database.PeriodicSyncPolicy
import org.openplayer.core.database.ServerConfigRepository
import org.openplayer.core.playback.ios.IosPlaybackEngine
import org.openplayer.core.playback.ios.IosPlaybackStorage
import org.openplayer.core.provider.isDemo
import org.openplayer.core.provider.jellyfin.JellyfinMusicProvider
import org.openplayer.core.provider.navidrome.NavidromeMusicProvider
import org.openplayer.core.provider.resolveProvider
import platform.UIKit.UIViewController

private val iosSyncScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
private val iosJellyfinProvider by lazy { JellyfinMusicProvider() }
private val iosNavidromeProvider by lazy { NavidromeMusicProvider() }

class IosSyncTaskHandle(private val job: Job) {
    fun cancel() {
        job.cancel()
    }
}

/**
 * Ensures persistence, audio caching, billing entitlements, and the native AVPlayer playback engine are initialized.
 * Can be called repeatedly; subsequent calls are idempotent no-ops.
 */
fun setupOpenPlayerIos() {
    IosCatalogStorage.setup()
    IosPlaybackStorage.setup()
    IosBillingSetup.setup()
    IosPlaybackEngine.start()
}

/**
 * Silently triggers an incremental sync (or >= 24h full reconciliation on Wi-Fi) if stale.
 */
fun triggerIosForegroundSyncIfDue(isUnmetered: Boolean) {
    setupOpenPlayerIos()
    val config = ServerConfigRepository.shared.activeConfig.value ?: return
    if (config.isDemo) return
    val provider = config.resolveProvider(iosJellyfinProvider, iosNavidromeProvider)
    val policy = PeriodicSyncPolicy(
        incrementalIntervalMs = if (isUnmetered) {
            CatalogSyncCoordinator.DEFAULT_FOREGROUND_WIFI_INTERVAL_MS
        } else {
            CatalogSyncCoordinator.DEFAULT_INCREMENTAL_CELLULAR_INTERVAL_MS
        },
        fullReconcileIntervalMs = CatalogSyncCoordinator.DEFAULT_FULL_RECONCILE_INTERVAL_MS,
        allowFullReconciliation = isUnmetered,
        reconcilePinnedCache = isUnmetered
    )
    iosSyncScope.launch {
        CatalogSyncCoordinator.shared.runPeriodicSyncIfDue(
            provider = provider,
            config = config,
            policy = policy,
            isUnmeteredNetwork = isUnmetered,
            silent = true
        )
    }
}

/**
 * Runs a lightweight incremental background sync for `BGAppRefreshTask`.
 */
fun startIosBackgroundRefreshSync(
    isUnmetered: Boolean,
    onSuccess: () -> Unit,
    onFailure: () -> Unit
): IosSyncTaskHandle = launchIosBackgroundSync(
    isUnmetered = isUnmetered,
    policy = PeriodicSyncPolicy(
        incrementalIntervalMs = if (isUnmetered) {
            CatalogSyncCoordinator.DEFAULT_INCREMENTAL_WIFI_INTERVAL_MS
        } else {
            CatalogSyncCoordinator.DEFAULT_INCREMENTAL_CELLULAR_INTERVAL_MS
        },
        fullReconcileIntervalMs = CatalogSyncCoordinator.DEFAULT_FULL_RECONCILE_INTERVAL_MS,
        allowFullReconciliation = false,
        reconcilePinnedCache = false
    ),
    onSuccess = onSuccess,
    onFailure = onFailure
)

/**
 * Runs a full catalog reconciliation (>= 24h floor) and pinned-cache sync for `BGProcessingTask`.
 */
fun startIosBackgroundProcessingSync(
    isUnmetered: Boolean,
    onSuccess: () -> Unit,
    onFailure: () -> Unit
): IosSyncTaskHandle = launchIosBackgroundSync(
    isUnmetered = isUnmetered,
    policy = PeriodicSyncPolicy(
        incrementalIntervalMs = CatalogSyncCoordinator.DEFAULT_INCREMENTAL_WIFI_INTERVAL_MS,
        fullReconcileIntervalMs = CatalogSyncCoordinator.DEFAULT_FULL_RECONCILE_INTERVAL_MS,
        allowFullReconciliation = isUnmetered,
        reconcilePinnedCache = isUnmetered
    ),
    onSuccess = onSuccess,
    onFailure = onFailure
)

private fun launchIosBackgroundSync(
    isUnmetered: Boolean,
    policy: PeriodicSyncPolicy,
    onSuccess: () -> Unit,
    onFailure: () -> Unit
): IosSyncTaskHandle {
    setupOpenPlayerIos()
    val job = iosSyncScope.launch {
        val config = ServerConfigRepository.shared.activeConfig.value
        if (config == null || config.isDemo) {
            withContext(Dispatchers.Main) { onSuccess() }
            return@launch
        }
        val provider = config.resolveProvider(iosJellyfinProvider, iosNavidromeProvider)
        val outcome = try {
            CatalogSyncCoordinator.shared.runPeriodicSyncIfDue(
                provider = provider,
                config = config,
                policy = policy,
                isUnmeteredNetwork = isUnmetered,
                silent = true
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            PeriodicSyncOutcome.FAILED_TRANSIENT
        }
        withContext(Dispatchers.Main) {
            if (outcome == PeriodicSyncOutcome.FAILED_TRANSIENT) {
                onFailure()
            } else {
                onSuccess()
            }
        }
    }
    return IosSyncTaskHandle(job)
}

/**
 * Top-level view controller wrapping Compose Multiplatform [OpenPlayerAppRoot] for SwiftUI / UIKit.
 */
fun MainViewController(): UIViewController {
    setupOpenPlayerIos()
    return ComposeUIViewController {
        OpenPlayerAppRoot()
    }
}
