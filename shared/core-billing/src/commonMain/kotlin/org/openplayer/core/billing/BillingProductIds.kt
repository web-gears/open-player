package org.openplayer.core.billing

import org.openplayer.core.model.SubscriptionPlanTier

/**
 * Canonical Google Play product identifiers and deep-link URLs for OpenPlayer Pro.
 *
 * Both `:app-android` and `:app-automotive` share `applicationId = "org.openplayer"`,
 * allowing Google Play purchases to sync seamlessly across mobile and car head units.
 */
object BillingProductIds {
    const val PRO_SUBSCRIPTION_ID = "openplayer_pro"
    const val BASE_PLAN_MONTHLY = "monthly"
    const val BASE_PLAN_ANNUAL = "annual"
    const val OFFER_TRIAL_14D = "trial-14d"
    const val PRO_LIFETIME_PRODUCT_ID = "openplayer_pro_lifetime"

    const val PHONE_UPGRADE_WEB_URL = "https://openplayer.org/pro"
    const val PHONE_UPGRADE_APP_URI = "openplayer://pro"
    const val PLAY_STORE_LISTING_URL = "https://play.google.com/store/apps/details?id=org.openplayer"
    const val PLAY_STORE_MANAGE_SUBS_URL =
        "https://play.google.com/store/account/subscriptions?sku=openplayer_pro&package=org.openplayer"

    fun buildPhoneUpgradeUrl(
        tier: SubscriptionPlanTier? = null,
        source: String = "automotive"
    ): String {
        val params = mutableListOf<String>()
        if (tier != null) {
            params.add("plan=${tier.queryParamValue}")
        }
        if (source.isNotBlank()) {
            params.add("source=$source")
        }
        return if (params.isEmpty()) {
            PHONE_UPGRADE_WEB_URL
        } else {
            "$PHONE_UPGRADE_WEB_URL?${params.joinToString("&")}"
        }
    }

    /**
     * Parses incoming `/pro` web links, `openplayer://pro` custom scheme links, or `intent://pro` links.
     * Returns `(true, optionalTier)` when the URI targets OpenPlayer Pro checkout, or `(false, null)`
     * for unrelated links such as `/jam`.
     */
    fun parseProDeepLinkTier(uri: String?): Pair<Boolean, SubscriptionPlanTier?> {
        val trimmed = uri?.trim()?.takeIf { it.isNotBlank() } ?: return false to null
        val lower = trimmed.lowercase()
        val isProLink = lower.startsWith("https://openplayer.org/pro") ||
            lower.startsWith("http://openplayer.org/pro") ||
            lower.startsWith("https://www.openplayer.org/pro") ||
            lower.startsWith("http://www.openplayer.org/pro") ||
            lower.startsWith("openplayer://pro") ||
            lower.startsWith("intent://pro")

        if (!isProLink) return false to null

        val query = trimmed.substringAfter("?", "").substringBefore("#")
        var matchedTier: SubscriptionPlanTier? = null
        if (query.isNotBlank()) {
            for (pair in query.split("&")) {
                val key = pair.substringBefore("=").lowercase()
                val value = pair.substringAfter("=", "").lowercase()
                if (key == "plan" || key == "tier") {
                    matchedTier = when (value) {
                        SubscriptionPlanTier.MONTHLY.queryParamValue -> SubscriptionPlanTier.MONTHLY
                        SubscriptionPlanTier.ANNUAL.queryParamValue -> SubscriptionPlanTier.ANNUAL
                        SubscriptionPlanTier.LIFETIME.queryParamValue -> SubscriptionPlanTier.LIFETIME
                        else -> null
                    }
                    if (matchedTier != null) break
                }
            }
        }
        return true to matchedTier
    }
}
