package org.openplayer.core.playback.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.openplayer.core.database.AndroidCatalogStorage
import org.openplayer.core.database.CatalogSyncCoordinator
import org.openplayer.core.database.PeriodicSyncOutcome
import org.openplayer.core.database.PeriodicSyncPolicy
import org.openplayer.core.database.ServerConfigRepository
import org.openplayer.core.provider.isDemo
import org.openplayer.core.provider.jellyfin.JellyfinMusicProvider
import org.openplayer.core.provider.navidrome.NavidromeMusicProvider
import org.openplayer.core.provider.resolveProvider
import java.util.concurrent.TimeUnit

/**
 * Silent background WorkManager worker that performs incremental metadata syncs and
 * unmetered Wi-Fi catalog reconciliation (respecting the >= 24h full auto-sync floor).
 */
class CatalogSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        AndroidCatalogStorage.setup(applicationContext)
        val config = ServerConfigRepository.shared.activeConfig.value ?: return Result.success()
        if (config.isDemo) return Result.success()
        if (!AndroidPeriodicSyncScheduler.isOnline(applicationContext)) return Result.retry()

        val isUnmetered = AndroidPeriodicSyncScheduler.isUnmeteredNetwork(applicationContext)
        val jellyfin = JellyfinMusicProvider()
        val navidrome = NavidromeMusicProvider()
        val provider = config.resolveProvider(jellyfin, navidrome)

        val policy = PeriodicSyncPolicy(
            incrementalIntervalMs = if (isUnmetered) {
                CatalogSyncCoordinator.DEFAULT_INCREMENTAL_WIFI_INTERVAL_MS
            } else {
                CatalogSyncCoordinator.DEFAULT_INCREMENTAL_CELLULAR_INTERVAL_MS
            },
            fullReconcileIntervalMs = CatalogSyncCoordinator.DEFAULT_FULL_RECONCILE_INTERVAL_MS,
            allowFullReconciliation = isUnmetered,
            reconcilePinnedCache = isUnmetered
        )

        val outcome = CatalogSyncCoordinator.shared.runPeriodicSyncIfDue(
            provider = provider,
            config = config,
            policy = policy,
            isUnmeteredNetwork = isUnmetered,
            silent = true
        )

        return if (outcome == PeriodicSyncOutcome.FAILED_TRANSIENT && runAttemptCount < 3) {
            Result.retry()
        } else {
            Result.success()
        }
    }
}

object AndroidPeriodicSyncScheduler {
    private const val UNIQUE_WORK_NAME = "openplayer_periodic_catalog_sync"

    fun isOnline(context: Context): Boolean = runCatching {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching false
        val network = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }.getOrDefault(false)

    fun isUnmeteredNetwork(context: Context): Boolean = runCatching {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching false
        val network = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

    fun schedule(context: Context) {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<CatalogSyncWorker>(
                12L, TimeUnit.HOURS,
                2L, TimeUnit.HOURS
            )
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15L, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }

    suspend fun runStalenessCheck(
        context: Context,
        isForegroundMobile: Boolean
    ): PeriodicSyncOutcome {
        val appContext = context.applicationContext
        AndroidCatalogStorage.setup(appContext)
        if (!isOnline(appContext)) return PeriodicSyncOutcome.FAILED_TRANSIENT
        val config = ServerConfigRepository.shared.activeConfig.value
            ?: return PeriodicSyncOutcome.SKIPPED_NOT_CONFIGURED
        if (config.isDemo) return PeriodicSyncOutcome.SKIPPED_DEMO

        val isUnmetered = isUnmeteredNetwork(appContext)
        val incrementalMs = when {
            !isUnmetered -> CatalogSyncCoordinator.DEFAULT_INCREMENTAL_CELLULAR_INTERVAL_MS
            isForegroundMobile -> CatalogSyncCoordinator.DEFAULT_FOREGROUND_WIFI_INTERVAL_MS
            else -> CatalogSyncCoordinator.DEFAULT_INCREMENTAL_WIFI_INTERVAL_MS
        }
        val policy = PeriodicSyncPolicy(
            incrementalIntervalMs = incrementalMs,
            fullReconcileIntervalMs = CatalogSyncCoordinator.DEFAULT_FULL_RECONCILE_INTERVAL_MS,
            allowFullReconciliation = isUnmetered,
            reconcilePinnedCache = isUnmetered
        )
        val provider = config.resolveProvider(JellyfinMusicProvider(), NavidromeMusicProvider())
        return CatalogSyncCoordinator.shared.runPeriodicSyncIfDue(
            provider = provider,
            config = config,
            policy = policy,
            isUnmeteredNetwork = isUnmetered,
            silent = true
        )
    }

    fun triggerForegroundOrSessionSyncIfDue(
        context: Context,
        scope: CoroutineScope,
        isForegroundMobile: Boolean
    ) {
        val appContext = context.applicationContext
        scope.launch(Dispatchers.IO) {
            runStalenessCheck(appContext, isForegroundMobile = isForegroundMobile)
        }
    }
}
