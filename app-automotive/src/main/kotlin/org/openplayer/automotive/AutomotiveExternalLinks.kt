package org.openplayer.automotive

import org.openplayer.core.billing.BillingProductIds
import org.openplayer.core.model.SubscriptionPlanTier

/**
 * External URL constants and launch-with-QR-fallback helper for the automotive app.
 */
object AutomotiveExternalLinks {
    const val PRIVACY_POLICY_URL = "https://openplayer.org/privacy"
    const val PRO_UPGRADE_URL = BillingProductIds.PHONE_UPGRADE_WEB_URL
    const val MANAGE_SUBSCRIPTIONS_URL = BillingProductIds.PLAY_STORE_MANAGE_SUBS_URL

    fun proUpgradeUrlFor(tier: SubscriptionPlanTier? = null): String =
        BillingProductIds.buildPhoneUpgradeUrl(tier = tier, source = "automotive")

    fun tryLaunchExternalUrl(
        url: String,
        launcher: (String) -> Unit,
        onFallback: () -> Unit
    ): Boolean {
        return runCatching {
            launcher(url)
            true
        }.getOrElse {
            onFallback()
            false
        }
    }
}
