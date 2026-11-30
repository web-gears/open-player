package org.openplayer.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import org.openplayer.android.cast.AndroidCastManager
import org.openplayer.core.billing.AndroidPlayBillingBridge
import org.openplayer.core.billing.BillingProductIds
import org.openplayer.core.billing.SubscriptionManager
import org.openplayer.core.database.AndroidCatalogStorage
import org.openplayer.core.model.SubscriptionPlanTier
import org.openplayer.core.playback.android.AndroidPeriodicSyncScheduler
import org.openplayer.core.playback.android.AndroidPlaybackStorage
import org.openplayer.core.playback.android.OpenPlayerMediaLibraryService
import org.openplayer.ui.mobile.OpenPlayerAppRoot

class MainActivity : ComponentActivity() {

    private val jamDeepLinkUri = mutableStateOf<String?>(null)
    private val openSubscriptionModal = mutableStateOf(false)
    private val initialSubscriptionTier = mutableStateOf<SubscriptionPlanTier?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AndroidCatalogStorage.setup(this)
        AndroidPlaybackStorage.setup(this)
        AndroidPlayBillingBridge.setup(this)
        AndroidCastManager.setup(this)
        AndroidPeriodicSyncScheduler.schedule(this)
        runCatching {
            startService(Intent(this, OpenPlayerMediaLibraryService::class.java))
        }
        handleDeepLink(intent)

        setContent {
            OpenPlayerAppRoot(
                initialJamUri = jamDeepLinkUri.value,
                onJamUriConsumed = {
                    jamDeepLinkUri.value = null
                    setIntent(Intent(Intent.ACTION_MAIN))
                },
                initialOpenSubscriptionModal = openSubscriptionModal.value,
                initialSubscriptionTier = initialSubscriptionTier.value,
                onSubscriptionDeepLinkConsumed = {
                    openSubscriptionModal.value = false
                    initialSubscriptionTier.value = null
                    setIntent(Intent(Intent.ACTION_MAIN))
                },
                onPurchaseSubscriptionTier = { tier ->
                    SubscriptionManager.shared.purchase(tier, this@MainActivity)
                }
            )
        }
    }

    override fun onStart() {
        super.onStart()
        AndroidPeriodicSyncScheduler.triggerForegroundOrSessionSyncIfDue(
            context = this,
            scope = lifecycleScope,
            isForegroundMobile = true
        )
    }

    override fun onResume() {
        super.onResume()
        SubscriptionManager.shared.refreshEntitlements(isUserInitiated = false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    private fun handleDeepLink(intent: Intent?) {
        val clipText = if (intent?.clipData != null && intent.clipData!!.itemCount > 0) {
            val item = intent.clipData!!.getItemAt(0)
            item.uri?.toString() ?: item.text?.toString()
        } else null

        val uri = intent?.dataString
            ?: intent?.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent?.getStringExtra("jamUri")
            ?: intent?.getStringExtra("uri")
            ?: clipText
        if (!uri.isNullOrBlank()) {
            val (isProLink, tier) = BillingProductIds.parseProDeepLinkTier(uri)
            if (isProLink) {
                initialSubscriptionTier.value = tier
                openSubscriptionModal.value = true
            } else {
                jamDeepLinkUri.value = uri
            }
        }
    }
}
