package org.openplayer.core.billing

import kotlinx.serialization.json.Json
import org.openplayer.core.model.BillingAvailability
import org.openplayer.core.model.ProEntitlementState
import org.openplayer.core.model.SubscriptionPlanOffer
import platform.Foundation.NSUserDefaults

/**
 * Persists cached Pro entitlement state on iOS using NSUserDefaults.
 */
class IosEntitlementStorage : EntitlementStorage {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    override fun load(): ProEntitlementState? {
        val raw = defaults.stringForKey(KEY_ENTITLEMENT_JSON) ?: return null
        return runCatching {
            json.decodeFromString(ProEntitlementState.serializer(), raw)
        }.getOrNull()
    }

    override fun save(state: ProEntitlementState) {
        runCatching {
            val encoded = json.encodeToString(ProEntitlementState.serializer(), state)
            defaults.setObject(encoded, forKey = KEY_ENTITLEMENT_JSON)
            defaults.synchronize()
        }
    }

    override fun clear() {
        defaults.removeObjectForKey(KEY_ENTITLEMENT_JSON)
        defaults.synchronize()
    }

    companion object {
        private const val KEY_ENTITLEMENT_JSON = "openplayer_pro_entitlement_json"
    }
}

/**
 * Bridge exposing optional native Swift StoreKit 2 handlers while gracefully falling back
 * to cached entitlements when StoreKit 2 callbacks are not yet attached.
 */
class IosBillingBridge : PlatformBillingBridge {
    override val isAutomotiveDevice: Boolean = false

    private var updateCallback: ((PlayPurchaseUpdate) -> Unit)? = null

    var storeKitRefreshHandler: (
        (
            onOffersLoaded: (List<SubscriptionPlanOffer>, BillingAvailability) -> Unit,
            onPurchasesEvaluated: (PlayPurchaseQueryOutcome) -> Unit
        ) -> Unit
    )? = null

    var storeKitPurchaseHandler: (
        (
            offer: SubscriptionPlanOffer,
            onResult: (PurchaseLaunchResult) -> Unit
        ) -> Unit
    )? = null

    override fun setPurchaseUpdateCallback(callback: (PlayPurchaseUpdate) -> Unit) {
        updateCallback = callback
    }

    fun emitStoreKitUpdate(update: PlayPurchaseUpdate) {
        updateCallback?.invoke(update)
    }

    override fun connectAndRefresh(
        onOffersLoaded: (List<SubscriptionPlanOffer>, BillingAvailability) -> Unit,
        onPurchasesEvaluated: (PlayPurchaseQueryOutcome) -> Unit
    ) {
        val handler = storeKitRefreshHandler
        if (handler != null) {
            handler(onOffersLoaded, onPurchasesEvaluated)
        } else {
            onOffersLoaded(SubscriptionManager.defaultFallbackOffers(), BillingAvailability.STORE_UNAVAILABLE)
            onPurchasesEvaluated(
                PlayPurchaseQueryOutcome.StoreUnavailable("App Store billing not configured in this build.")
            )
        }
    }

    override fun launchPurchase(
        activityOrContext: Any?,
        offer: SubscriptionPlanOffer,
        onResult: (PurchaseLaunchResult) -> Unit
    ) {
        val handler = storeKitPurchaseHandler
        if (handler != null) {
            handler(offer, onResult)
        } else {
            onResult(PurchaseLaunchResult.Error("App Store in-app purchases are not connected in this build."))
        }
    }
}

object IosBillingSetup {
    private var isInitialized = false
    val sharedBridge: IosBillingBridge = IosBillingBridge()

    fun setup() {
        if (isInitialized) return
        isInitialized = true
        SubscriptionManager.shared.attachBridge(sharedBridge, IosEntitlementStorage())
    }
}
