package org.openplayer.automotive

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import org.openplayer.core.database.AndroidCatalogStorage
import org.openplayer.core.database.ServerConfigRepository
import org.openplayer.core.playback.android.AndroidPlaybackStorage
import org.openplayer.core.playback.android.OpenPlayerMediaLibraryService

/**
 * Distraction-optimized launcher trampoline for Android Automotive OS (AAOS).
 *
 * Per Google Play AAOS media app guidelines (`CAR-I1`):
 * - Media apps must launch into the system's templated Media Center (`android.car.intent.action.MEDIA_TEMPLATE`)
 *   targeting the app's `MediaLibraryService` (`android.car.intent.extra.MEDIA_COMPONENT`).
 * - Custom activities (`CarSignInAndJamActivity`) are reserved for parked-only sign-in, server setup,
 *   and settings (`APPLICATION_PREFERENCES`).
 */
class CarMediaLauncherActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AndroidCatalogStorage.setup(applicationContext)
        AndroidPlaybackStorage.setup(applicationContext)

        val serviceIntent = Intent(applicationContext, OpenPlayerMediaLibraryService::class.java)
        runCatching {
            startService(serviceIntent)
        }

        val activeConfig = ServerConfigRepository.shared.activeConfig.value
        val isConfigured = activeConfig != null
        val shouldUseCustomUi = AutomotiveUiPolicy.shouldUseCustomUi(activeConfig)

        val launchedSuccessfully = if (isConfigured && !shouldUseCustomUi) {
            launchCarMediaCenter(this)
        } else {
            false
        }

        if (!launchedSuccessfully) {
            startActivity(
                Intent(this, CarSignInAndJamActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                }
            )
        }
        finish()
    }

    companion object {
        const val ACTION_CAR_MEDIA_TEMPLATE = "android.car.intent.action.MEDIA_TEMPLATE"
        const val EXTRA_MEDIA_COMPONENT = "android.car.intent.extra.MEDIA_COMPONENT"

        /**
         * Launches the vehicle's native OEM Media Center targeting [OpenPlayerMediaLibraryService].
         * Returns true if a Media Center activity resolved and started successfully.
         */
        fun launchCarMediaCenter(context: Context): Boolean = runCatching {
            val serviceComponent = ComponentName(
                context.applicationContext,
                OpenPlayerMediaLibraryService::class.java
            )
            val mediaCenterIntent = Intent(ACTION_CAR_MEDIA_TEMPLATE).apply {
                putExtra(EXTRA_MEDIA_COMPONENT, serviceComponent.flattenToString())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (mediaCenterIntent.resolveActivity(context.packageManager) != null) {
                context.startActivity(mediaCenterIntent)
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }
}
