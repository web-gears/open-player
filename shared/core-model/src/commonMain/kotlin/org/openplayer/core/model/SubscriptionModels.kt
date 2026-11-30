package org.openplayer.core.model

import kotlinx.serialization.Serializable

/**
 * Features gated behind an OpenPlayer Pro subscription or lifetime unlock.
 */
enum class ProFeature(val displayName: String, val summary: String) {
    PARTY_JAM(
        displayName = "Party Jam Hosting (Jellyfin)",
        summary = "Host collaborative car & home sessions via QR code on Jellyfin servers while keeping guests on free accounts."
    ),
    SMART_CROSSFADE(
        displayName = "Smart Crossfade",
        summary = "Smooth equal-power transitions that automatically stay gapless across sequential album tracks."
    ),
    REPLAY_GAIN(
        displayName = "ReplayGain Volume Leveling",
        summary = "Consistent perceived loudness across tracks and albums with peak clipping protection."
    ),
    AUTO_ADD_TO_QUEUE(
        displayName = "Auto-Add to Queue",
        summary = "Tapping a track queues it next without losing your queue, with optional Auto-Play."
    )
}

@Serializable
enum class SubscriptionPlanTier(val queryParamValue: String) {
    MONTHLY("monthly"),
    ANNUAL("annual"),
    LIFETIME("lifetime")
}

@Serializable
enum class EntitlementSource {
    NONE,
    GOOGLE_PLAY,
    APP_STORE,
    CACHED_OFFLINE
}

@Serializable
data class ProEntitlementState(
    val isPro: Boolean = false,
    val activeTier: SubscriptionPlanTier? = null,
    val isInTrial: Boolean = false,
    val isAutoRenewing: Boolean = false,
    val verifiedAtEpochMs: Long = 0L,
    val source: EntitlementSource = EntitlementSource.NONE
)

data class SubscriptionPlanOffer(
    val tier: SubscriptionPlanTier,
    val productId: String,
    val basePlanId: String?,
    val offerId: String?,
    val offerToken: String?,
    val title: String,
    val formattedPrice: String,
    val billingPeriodLabel: String,
    val hasFreeTrial: Boolean,
    val trialDays: Int,
    val savingsBadge: String?,
    val isStoreBacked: Boolean
)

enum class BillingAvailability {
    UNKNOWN,
    READY,
    STORE_UNAVAILABLE,
    FLOW_UNSUPPORTED_USE_PHONE_QR,
    ERROR
}

data class SubscriptionUiState(
    val entitlement: ProEntitlementState = ProEntitlementState(),
    val offers: List<SubscriptionPlanOffer> = emptyList(),
    val availability: BillingAvailability = BillingAvailability.UNKNOWN,
    val isLoadingProducts: Boolean = false,
    val isPurchasing: Boolean = false,
    val isPendingPurchase: Boolean = false,
    val requiresPhoneQrFallback: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null
) {
    val isPro: Boolean
        get() = entitlement.isPro
}
