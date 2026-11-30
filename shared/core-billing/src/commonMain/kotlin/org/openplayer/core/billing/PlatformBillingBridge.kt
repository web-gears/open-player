package org.openplayer.core.billing

import org.openplayer.core.model.BillingAvailability
import org.openplayer.core.model.ProEntitlementState
import org.openplayer.core.model.SubscriptionPlanOffer

sealed class PurchaseLaunchResult {
    data object Launched : PurchaseLaunchResult()
    data class FallbackToPhoneQr(val reason: String) : PurchaseLaunchResult()
    data class Error(val message: String) : PurchaseLaunchResult()
}

interface EntitlementStorage {
    fun load(): ProEntitlementState?
    fun save(state: ProEntitlementState)
    fun clear()
}

sealed class PlayPurchaseQueryOutcome {
    data class VerifiedActive(val entitlement: ProEntitlementState) : PlayPurchaseQueryOutcome()
    data object VerifiedNone : PlayPurchaseQueryOutcome()
    data object PendingPayment : PlayPurchaseQueryOutcome()
    data class StoreUnavailable(val reason: String) : PlayPurchaseQueryOutcome()
}

sealed class PlayPurchaseUpdate {
    data class Purchased(val entitlement: ProEntitlementState) : PlayPurchaseUpdate()
    data object Pending : PlayPurchaseUpdate()
    data object Cancelled : PlayPurchaseUpdate()
    data class Error(val message: String) : PlayPurchaseUpdate()
    data class BillingUnavailableUseQr(val reason: String) : PlayPurchaseUpdate()
}

interface PlatformBillingBridge {
    val isAutomotiveDevice: Boolean
    val lastCatalogError: String?
        get() = null

    fun connectAndRefresh(
        onOffersLoaded: (List<SubscriptionPlanOffer>, BillingAvailability) -> Unit,
        onPurchasesEvaluated: (PlayPurchaseQueryOutcome) -> Unit
    )

    fun launchPurchase(
        activityOrContext: Any?,
        offer: SubscriptionPlanOffer,
        onResult: (PurchaseLaunchResult) -> Unit
    )

    fun setPurchaseUpdateCallback(callback: (PlayPurchaseUpdate) -> Unit)
}
