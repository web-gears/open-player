package org.openplayer.core.billing

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.UnfetchedProduct
import org.openplayer.core.model.BillingAvailability
import org.openplayer.core.model.EntitlementSource
import org.openplayer.core.model.ProEntitlementState
import org.openplayer.core.model.SubscriptionPlanOffer
import org.openplayer.core.model.SubscriptionPlanTier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Google Play Billing Library 9.x implementation shared by Mobile Android (`:app-android`)
 * and Android Automotive OS (`:app-automotive`).
 */
class AndroidPlayBillingBridge private constructor(
    context: Context
) : PlatformBillingBridge {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs = appContext.getSharedPreferences(PREFS_META, Context.MODE_PRIVATE)

    override val isAutomotiveDevice: Boolean =
        appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)

    @Volatile
    override var lastCatalogError: String? = null
        private set

    private val connectionLock = Any()
    private var isConnecting: Boolean = false
    private val pendingRefreshRequests = mutableListOf<
        Pair<(List<SubscriptionPlanOffer>, BillingAvailability) -> Unit, (PlayPurchaseQueryOutcome) -> Unit>
    >()

    @Volatile
    private var updateCallback: ((PlayPurchaseUpdate) -> Unit)? = null

    @Volatile
    private var subsProductDetails: ProductDetails? = null

    @Volatile
    private var lifetimeProductDetails: ProductDetails? = null

    private val purchasesUpdatedListener = PurchasesUpdatedListener { billingResult, purchases ->
        handlePurchasesUpdated(billingResult, purchases)
    }

    private val billingClient: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(purchasesUpdatedListener)
        .enableAutoServiceReconnection()
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .enablePrepaidPlans()
                .build()
        )
        .build()

    override fun setPurchaseUpdateCallback(callback: (PlayPurchaseUpdate) -> Unit) {
        updateCallback = callback
    }

    override fun connectAndRefresh(
        onOffersLoaded: (List<SubscriptionPlanOffer>, BillingAvailability) -> Unit,
        onPurchasesEvaluated: (PlayPurchaseQueryOutcome) -> Unit
    ) {
        if (billingClient.isReady) {
            queryCatalogAndPurchases(onOffersLoaded, onPurchasesEvaluated)
            return
        }

        val shouldStartConnection: Boolean
        synchronized(connectionLock) {
            pendingRefreshRequests.add(onOffersLoaded to onPurchasesEvaluated)
            if (isConnecting) {
                shouldStartConnection = false
            } else {
                isConnecting = true
                shouldStartConnection = true
            }
        }
        if (!shouldStartConnection) {
            Log.d(TAG, "Billing connection already in flight; queued refresh request.")
            return
        }

        Log.d(TAG, "Starting Google Play Billing connection (isAutomotive=$isAutomotiveDevice)")
        billingClient.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(billingResult: BillingResult) {
                val waiters = synchronized(connectionLock) {
                    isConnecting = false
                    val copy = pendingRefreshRequests.toList()
                    pendingRefreshRequests.clear()
                    copy
                }
                Log.d(
                    TAG,
                    "onBillingSetupFinished code=${billingResult.responseCode} msg=${billingResult.debugMessage} waiters=${waiters.size}"
                )
                if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                    waiters.forEach { (offersCb, purchasesCb) ->
                        queryCatalogAndPurchases(offersCb, purchasesCb)
                    }
                } else {
                    val reason = billingResult.debugMessage.ifBlank {
                        "Google Play Store unavailable (code ${billingResult.responseCode})."
                    }
                    lastCatalogError = reason
                    val availability = if (isAutomotiveDevice) {
                        BillingAvailability.FLOW_UNSUPPORTED_USE_PHONE_QR
                    } else {
                        BillingAvailability.STORE_UNAVAILABLE
                    }
                    postToMain {
                        waiters.forEach { (offersCb, purchasesCb) ->
                            offersCb(emptyList(), availability)
                            purchasesCb(PlayPurchaseQueryOutcome.StoreUnavailable(reason))
                        }
                    }
                }
            }

            override fun onBillingServiceDisconnected() {
                synchronized(connectionLock) {
                    isConnecting = false
                }
                Log.w(TAG, "Google Play Billing service disconnected.")
            }
        })
    }

    private fun queryCatalogAndPurchases(
        onOffersLoaded: (List<SubscriptionPlanOffer>, BillingAvailability) -> Unit,
        onPurchasesEvaluated: (PlayPurchaseQueryOutcome) -> Unit
    ) {
        queryAllOffers(onOffersLoaded)
        queryAllOwnedPurchases(onPurchasesEvaluated)
    }

    private fun queryAllOffers(
        onOffersLoaded: (List<SubscriptionPlanOffer>, BillingAvailability) -> Unit
    ) {
        val remaining = AtomicInteger(2)
        val collected = mutableListOf<SubscriptionPlanOffer>()
        val errors = mutableListOf<String>()
        val subsOk = AtomicBoolean(false)
        val inAppOk = AtomicBoolean(false)

        fun formatUnfetchedReason(unfetched: UnfetchedProduct): String {
            return "Product '${unfetched.productId}' (${unfetched.productType}) unfetched (status=${unfetched.statusCode})"
        }

        fun finishIfDone() {
            if (remaining.decrementAndGet() == 0) {
                val subsSupported = billingClient.isFeatureSupported(
                    BillingClient.FeatureType.SUBSCRIPTIONS
                ).responseCode == BillingClient.BillingResponseCode.OK

                val snapshot = synchronized(collected) { collected.toList() }
                val errorSummary = synchronized(errors) { errors.joinToString(" | ").ifBlank { null } }
                lastCatalogError = if (snapshot.isEmpty()) {
                    errorSummary ?: "Google Play returned no active products for org.openplayer."
                } else {
                    errorSummary
                }

                val availability = when {
                    !subsSupported && isAutomotiveDevice -> BillingAvailability.FLOW_UNSUPPORTED_USE_PHONE_QR
                    snapshot.isNotEmpty() -> BillingAvailability.READY
                    subsOk.get() || inAppOk.get() -> BillingAvailability.READY
                    isAutomotiveDevice -> BillingAvailability.FLOW_UNSUPPORTED_USE_PHONE_QR
                    else -> BillingAvailability.STORE_UNAVAILABLE
                }
                Log.d(
                    TAG,
                    "queryAllOffers finished: offers=${snapshot.size} availability=$availability subsSupported=$subsSupported lastError=$lastCatalogError"
                )
                postToMain { onOffersLoaded(snapshot, availability) }
            }
        }

        val subsParams = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(BillingProductIds.PRO_SUBSCRIPTION_ID)
                        .setProductType(BillingClient.ProductType.SUBS)
                        .build()
                )
            )
            .build()

        billingClient.queryProductDetailsAsync(subsParams) { result, queryResult ->
            val detailsList = queryResult.productDetailsList
            val unfetchedList = queryResult.unfetchedProductList
            Log.d(
                TAG,
                "SUBS query code=${result.responseCode} msg=${result.debugMessage} details=${detailsList.size} unfetched=${unfetchedList.size}"
            )
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                subsOk.set(true)
                val details = detailsList.firstOrNull {
                    it.productId == BillingProductIds.PRO_SUBSCRIPTION_ID
                }
                subsProductDetails = details
                if (details != null) {
                    val mappedSubs = mapSubscriptionOffers(details)
                    if (mappedSubs.isEmpty()) {
                        val foundBasePlans = details.subscriptionOfferDetails.orEmpty().map { it.basePlanId }.distinct()
                        val msg = "Product '${details.productId}' has no matching base plans (found: $foundBasePlans)"
                        Log.w(TAG, msg)
                        synchronized(errors) { errors.add(msg) }
                    } else {
                        synchronized(collected) { collected.addAll(mappedSubs) }
                    }
                } else {
                    val unfetched = unfetchedList.firstOrNull {
                        it.productId == BillingProductIds.PRO_SUBSCRIPTION_ID
                    }
                    val msg = if (unfetched != null) {
                        formatUnfetchedReason(unfetched)
                    } else {
                        "Subscription '${BillingProductIds.PRO_SUBSCRIPTION_ID}' not returned by Google Play."
                    }
                    Log.w(TAG, msg)
                    synchronized(errors) { errors.add(msg) }
                }
            } else {
                val msg = "SUBS query failed (code=${result.responseCode}: ${result.debugMessage})"
                Log.w(TAG, msg)
                synchronized(errors) { errors.add(msg) }
            }
            finishIfDone()
        }

        val inAppParams = QueryProductDetailsParams.newBuilder()
            .setProductList(
                listOf(
                    QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(BillingProductIds.PRO_LIFETIME_PRODUCT_ID)
                        .setProductType(BillingClient.ProductType.INAPP)
                        .build()
                )
            )
            .build()

        billingClient.queryProductDetailsAsync(inAppParams) { result, queryResult ->
            val detailsList = queryResult.productDetailsList
            val unfetchedList = queryResult.unfetchedProductList
            Log.d(
                TAG,
                "INAPP query code=${result.responseCode} msg=${result.debugMessage} details=${detailsList.size} unfetched=${unfetchedList.size}"
            )
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                inAppOk.set(true)
                val details = detailsList.firstOrNull {
                    it.productId == BillingProductIds.PRO_LIFETIME_PRODUCT_ID
                }
                lifetimeProductDetails = details
                if (details != null) {
                    val offer = mapLifetimeOffer(details)
                    if (offer != null) {
                        synchronized(collected) { collected.add(offer) }
                    } else {
                        val msg = "Product '${details.productId}' has no active one-time purchase offer."
                        Log.w(TAG, msg)
                        synchronized(errors) { errors.add(msg) }
                    }
                } else {
                    val unfetched = unfetchedList.firstOrNull {
                        it.productId == BillingProductIds.PRO_LIFETIME_PRODUCT_ID
                    }
                    val msg = if (unfetched != null) {
                        formatUnfetchedReason(unfetched)
                    } else {
                        "Product '${BillingProductIds.PRO_LIFETIME_PRODUCT_ID}' not returned by Google Play."
                    }
                    Log.w(TAG, msg)
                    synchronized(errors) { errors.add(msg) }
                }
            } else {
                val msg = "INAPP query failed (code=${result.responseCode}: ${result.debugMessage})"
                Log.w(TAG, msg)
                synchronized(errors) { errors.add(msg) }
            }
            finishIfDone()
        }
    }

    private fun mapSubscriptionOffers(details: ProductDetails): List<SubscriptionPlanOffer> {
        val offerDetailsList = details.subscriptionOfferDetails.orEmpty()
        if (offerDetailsList.isEmpty()) return emptyList()

        val result = mutableListOf<SubscriptionPlanOffer>()
        val targetPlans = listOf(
            Triple(SubscriptionPlanTier.ANNUAL, BillingProductIds.BASE_PLAN_ANNUAL, "P1Y"),
            Triple(SubscriptionPlanTier.MONTHLY, BillingProductIds.BASE_PLAN_MONTHLY, "P1M")
        )

        for ((tier, basePlanId, fallbackIsoPeriod) in targetPlans) {
            val candidates = offerDetailsList
                .filter { it.basePlanId.equals(basePlanId, ignoreCase = true) }
                .ifEmpty {
                    offerDetailsList.filter { offer ->
                        val phases = offer.pricingPhases.pricingPhaseList
                        val paidPhase = phases.lastOrNull { it.priceAmountMicros > 0L } ?: phases.lastOrNull()
                        paidPhase?.billingPeriod.equals(fallbackIsoPeriod, ignoreCase = true)
                    }
                }
            if (candidates.isEmpty()) continue

            // Prefer explicit 14-day free trial offer if Play reports eligibility for this account
            val trialOffer = candidates.firstOrNull { offer ->
                offer.offerId == BillingProductIds.OFFER_TRIAL_14D ||
                    offer.pricingPhases.pricingPhaseList.any { it.priceAmountMicros == 0L }
            }
            val selectedOffer = trialOffer ?: candidates.firstOrNull { it.offerId == null } ?: candidates.first()
            val phases = selectedOffer.pricingPhases.pricingPhaseList
            val paidPhase = phases.lastOrNull { it.priceAmountMicros > 0L } ?: phases.lastOrNull()
            val hasFreePhase = phases.any { it.priceAmountMicros == 0L }

            val formattedPrice = paidPhase?.formattedPrice
                ?: if (tier == SubscriptionPlanTier.ANNUAL) "$14.99" else "$1.99"

            Log.d(
                TAG,
                "Mapped SUBS tier=$tier basePlan=${selectedOffer.basePlanId} offerId=${selectedOffer.offerId} freeTrial=$hasFreePhase price=$formattedPrice hasToken=${selectedOffer.offerToken.isNotBlank()}"
            )

            result.add(
                SubscriptionPlanOffer(
                    tier = tier,
                    productId = details.productId,
                    basePlanId = selectedOffer.basePlanId,
                    offerId = selectedOffer.offerId,
                    offerToken = selectedOffer.offerToken,
                    title = if (tier == SubscriptionPlanTier.ANNUAL) "Annual Pro" else "Monthly Pro",
                    formattedPrice = formattedPrice,
                    billingPeriodLabel = if (tier == SubscriptionPlanTier.ANNUAL) "/ year" else "/ month",
                    hasFreeTrial = hasFreePhase,
                    trialDays = if (hasFreePhase) 14 else 0,
                    savingsBadge = if (tier == SubscriptionPlanTier.ANNUAL) "Save 37%" else null,
                    isStoreBacked = true
                )
            )
        }
        return result
    }

    private fun mapLifetimeOffer(details: ProductDetails): SubscriptionPlanOffer? {
        val oneTime = details.oneTimePurchaseOfferDetailsList?.firstOrNull()
            ?: details.oneTimePurchaseOfferDetails
            ?: return null
        val token = oneTime.offerToken
        Log.d(
            TAG,
            "Mapped INAPP LIFETIME productId=${details.productId} offerId=${oneTime.offerId} price=${oneTime.formattedPrice} hasToken=${!token.isNullOrBlank()}"
        )
        return SubscriptionPlanOffer(
            tier = SubscriptionPlanTier.LIFETIME,
            productId = details.productId,
            basePlanId = null,
            offerId = oneTime.offerId,
            offerToken = token,
            title = "Lifetime Pro",
            formattedPrice = oneTime.formattedPrice,
            billingPeriodLabel = "one-time",
            hasFreeTrial = false,
            trialDays = 0,
            savingsBadge = "Pay Once",
            isStoreBacked = true
        )
    }

    private fun queryAllOwnedPurchases(
        onPurchasesEvaluated: (PlayPurchaseQueryOutcome) -> Unit
    ) {
        val remaining = AtomicInteger(2)
        var subsResultCode: Int = BillingClient.BillingResponseCode.ERROR
        var inAppResultCode: Int = BillingClient.BillingResponseCode.ERROR
        val subsPurchases = mutableListOf<Purchase>()
        val inAppPurchases = mutableListOf<Purchase>()

        fun evaluate() {
            if (remaining.decrementAndGet() > 0) return

            val allPurchases = subsPurchases + inAppPurchases
            // Acknowledge any unacknowledged purchased items immediately to prevent Play auto-refunds
            allPurchases
                .filter { it.purchaseState == Purchase.PurchaseState.PURCHASED && !it.isAcknowledged }
                .forEach { acknowledgeIfNeeded(it) }

            val lifetimePurchase = inAppPurchases.firstOrNull {
                it.purchaseState == Purchase.PurchaseState.PURCHASED &&
                    BillingProductIds.PRO_LIFETIME_PRODUCT_ID in it.products
            }
            if (lifetimePurchase != null) {
                val entitlement = ProEntitlementState(
                    isPro = true,
                    activeTier = SubscriptionPlanTier.LIFETIME,
                    isInTrial = false,
                    isAutoRenewing = false,
                    verifiedAtEpochMs = System.currentTimeMillis(),
                    source = EntitlementSource.GOOGLE_PLAY
                )
                postToMain { onPurchasesEvaluated(PlayPurchaseQueryOutcome.VerifiedActive(entitlement)) }
                return
            }

            val subPurchase = subsPurchases.firstOrNull {
                it.purchaseState == Purchase.PurchaseState.PURCHASED &&
                    BillingProductIds.PRO_SUBSCRIPTION_ID in it.products
            }
            if (subPurchase != null) {
                val entitlement = ProEntitlementState(
                    isPro = true,
                    activeTier = resolveRecordedSubTier(),
                    isInTrial = false,
                    isAutoRenewing = subPurchase.isAutoRenewing,
                    verifiedAtEpochMs = System.currentTimeMillis(),
                    source = EntitlementSource.GOOGLE_PLAY
                )
                postToMain { onPurchasesEvaluated(PlayPurchaseQueryOutcome.VerifiedActive(entitlement)) }
                return
            }

            val anyPending = allPurchases.any { it.purchaseState == Purchase.PurchaseState.PENDING }
            if (anyPending) {
                postToMain { onPurchasesEvaluated(PlayPurchaseQueryOutcome.PendingPayment) }
                return
            }

            // Only treat as definitively unsubscribed when BOTH queries returned BillingResponseCode.OK
            val bothQueriesSucceeded = subsResultCode == BillingClient.BillingResponseCode.OK &&
                inAppResultCode == BillingClient.BillingResponseCode.OK
            val outcome = if (bothQueriesSucceeded) {
                PlayPurchaseQueryOutcome.VerifiedNone
            } else {
                PlayPurchaseQueryOutcome.StoreUnavailable(
                    "Unable to reach Google Play (SUBS=$subsResultCode, INAPP=$inAppResultCode)."
                )
            }
            postToMain { onPurchasesEvaluated(outcome) }
        }

        val subsParams = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        billingClient.queryPurchasesAsync(subsParams) { result, purchases ->
            subsResultCode = result.responseCode
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                subsPurchases.addAll(purchases)
            }
            evaluate()
        }

        val inAppParams = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        billingClient.queryPurchasesAsync(inAppParams) { result, purchases ->
            inAppResultCode = result.responseCode
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                inAppPurchases.addAll(purchases)
            }
            evaluate()
        }
    }

    override fun launchPurchase(
        activityOrContext: Any?,
        offer: SubscriptionPlanOffer,
        onResult: (PurchaseLaunchResult) -> Unit
    ) {
        val activity = activityOrContext as? Activity
        if (activity == null) {
            if (isAutomotiveDevice) {
                onResult(
                    PurchaseLaunchResult.FallbackToPhoneQr(
                        "Scan the QR code with your phone to complete your subscription."
                    )
                )
            } else {
                onResult(PurchaseLaunchResult.Error("Cannot start Google Play checkout without an active screen."))
            }
            return
        }

        if (!billingClient.isReady) {
            if (isAutomotiveDevice) {
                onResult(
                    PurchaseLaunchResult.FallbackToPhoneQr(
                        "In-car Play checkout is unavailable. Scan the QR code with your phone."
                    )
                )
            } else {
                onResult(PurchaseLaunchResult.Error("Google Play Billing is not connected yet."))
            }
            return
        }

        val isSub = offer.tier != SubscriptionPlanTier.LIFETIME
        if (isSub) {
            val featureSupported = billingClient.isFeatureSupported(
                BillingClient.FeatureType.SUBSCRIPTIONS
            ).responseCode == BillingClient.BillingResponseCode.OK
            if (!featureSupported) {
                val msg = "Subscriptions are not supported in this vehicle's Play Store. Scan the QR code with your phone."
                onResult(
                    if (isAutomotiveDevice) PurchaseLaunchResult.FallbackToPhoneQr(msg)
                    else PurchaseLaunchResult.Error("Subscriptions are not supported on this version of Google Play.")
                )
                return
            }
        }

        val productDetails = if (isSub) subsProductDetails else lifetimeProductDetails
        if (productDetails == null) {
            val msg = "Product catalog unavailable in car. Scan the QR code with your phone."
            onResult(
                if (isAutomotiveDevice) PurchaseLaunchResult.FallbackToPhoneQr(msg)
                else PurchaseLaunchResult.Error("Subscription product details unavailable from Google Play.")
            )
            return
        }

        Log.d(
            TAG,
            "Launching Play purchase tier=${offer.tier} productId=${offer.productId} hasToken=${!offer.offerToken.isNullOrBlank()} isAutomotive=$isAutomotiveDevice"
        )

        val productParamsBuilder = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(productDetails)
        if (isSub) {
            val token = offer.offerToken
            if (token.isNullOrBlank()) {
                val msg = "Subscription offer unavailable in car. Scan the QR code with your phone."
                onResult(
                    if (isAutomotiveDevice) PurchaseLaunchResult.FallbackToPhoneQr(msg)
                    else PurchaseLaunchResult.Error("Subscription offer token missing.")
                )
                return
            }
            productParamsBuilder.setOfferToken(token)
            recordAttemptedSubTier(offer.tier)
        } else {
            val oneTimeToken = offer.offerToken
            if (!oneTimeToken.isNullOrBlank()) {
                productParamsBuilder.setOfferToken(oneTimeToken)
            }
        }

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productParamsBuilder.build()))
            .build()

        postToMain {
            val result = billingClient.launchBillingFlow(activity, flowParams)
            Log.d(TAG, "launchBillingFlow result code=${result.responseCode} msg=${result.debugMessage}")
            when (result.responseCode) {
                BillingClient.BillingResponseCode.OK -> {
                    onResult(PurchaseLaunchResult.Launched)
                }
                BillingClient.BillingResponseCode.USER_CANCELED -> {
                    updateCallback?.invoke(PlayPurchaseUpdate.Cancelled)
                    onResult(PurchaseLaunchResult.Launched)
                }
                BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                    queryAllOwnedPurchases { outcome ->
                        when (outcome) {
                            is PlayPurchaseQueryOutcome.VerifiedActive -> {
                                updateCallback?.invoke(PlayPurchaseUpdate.Purchased(outcome.entitlement))
                            }
                            else -> {
                                if (isAutomotiveDevice) {
                                    updateCallback?.invoke(
                                        PlayPurchaseUpdate.BillingUnavailableUseQr(
                                            "OpenPlayer Pro status is syncing. Refresh status or verify on your phone."
                                        )
                                    )
                                } else {
                                    updateCallback?.invoke(
                                        PlayPurchaseUpdate.Error(
                                            "OpenPlayer Pro is already owned on this account. Tap Restore to refresh."
                                        )
                                    )
                                }
                            }
                        }
                    }
                    onResult(PurchaseLaunchResult.Launched)
                }
                else -> {
                    onResult(
                        if (isAutomotiveDevice) {
                            PurchaseLaunchResult.FallbackToPhoneQr(
                                "In-car checkout is unavailable here. Scan the QR code with your phone."
                            )
                        } else {
                            PurchaseLaunchResult.Error(
                                result.debugMessage.ifBlank {
                                    "Google Play checkout failed (code ${result.responseCode})."
                                }
                            )
                        }
                    )
                }
            }
        }
    }

    private fun handlePurchasesUpdated(
        billingResult: BillingResult,
        purchases: List<Purchase>?
    ) {
        Log.d(
            TAG,
            "handlePurchasesUpdated code=${billingResult.responseCode} msg=${billingResult.debugMessage} count=${purchases?.size ?: 0}"
        )
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                val list = purchases.orEmpty()
                if (list.isEmpty()) {
                    postToMain { updateCallback?.invoke(PlayPurchaseUpdate.Cancelled) }
                    return
                }
                for (purchase in list) {
                    when (purchase.purchaseState) {
                        Purchase.PurchaseState.PURCHASED -> {
                            acknowledgeIfNeeded(purchase)
                            val isLifetime = BillingProductIds.PRO_LIFETIME_PRODUCT_ID in purchase.products
                            val tier = if (isLifetime) SubscriptionPlanTier.LIFETIME else resolveRecordedSubTier()
                            val entitlement = ProEntitlementState(
                                isPro = true,
                                activeTier = tier,
                                isInTrial = false,
                                isAutoRenewing = !isLifetime && purchase.isAutoRenewing,
                                verifiedAtEpochMs = System.currentTimeMillis(),
                                source = EntitlementSource.GOOGLE_PLAY
                            )
                            postToMain { updateCallback?.invoke(PlayPurchaseUpdate.Purchased(entitlement)) }
                        }
                        Purchase.PurchaseState.PENDING -> {
                            postToMain { updateCallback?.invoke(PlayPurchaseUpdate.Pending) }
                        }
                        else -> Unit
                    }
                }
            }
            BillingClient.BillingResponseCode.USER_CANCELED -> {
                postToMain { updateCallback?.invoke(PlayPurchaseUpdate.Cancelled) }
            }
            BillingClient.BillingResponseCode.BILLING_UNAVAILABLE,
            BillingClient.BillingResponseCode.FEATURE_NOT_SUPPORTED,
            BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE -> {
                if (isAutomotiveDevice) {
                    postToMain {
                        updateCallback?.invoke(
                            PlayPurchaseUpdate.BillingUnavailableUseQr(
                                "In-car purchase unavailable. Scan the QR code with your phone to subscribe."
                            )
                        )
                    }
                } else {
                    postToMain {
                        updateCallback?.invoke(
                            PlayPurchaseUpdate.Error(
                                billingResult.debugMessage.ifBlank {
                                    "Google Play Billing unavailable (code ${billingResult.responseCode})."
                                }
                            )
                        )
                    }
                }
            }
            else -> {
                if (isAutomotiveDevice) {
                    postToMain {
                        updateCallback?.invoke(
                            PlayPurchaseUpdate.BillingUnavailableUseQr(
                                "In-car purchase unavailable. Scan the QR code with your phone to subscribe."
                            )
                        )
                    }
                } else {
                    postToMain {
                        updateCallback?.invoke(
                            PlayPurchaseUpdate.Error(
                                billingResult.debugMessage.ifBlank {
                                    "Purchase error (code ${billingResult.responseCode})."
                                }
                            )
                        )
                    }
                }
            }
        }
    }

    private fun acknowledgeIfNeeded(purchase: Purchase) {
        if (purchase.isAcknowledged) return
        val params = AcknowledgePurchaseParams.newBuilder()
            .setPurchaseToken(purchase.purchaseToken)
            .build()
        billingClient.acknowledgePurchase(params) { /* Logged implicitly; retried on next query if transient failure */ }
    }

    private fun recordAttemptedSubTier(tier: SubscriptionPlanTier) {
        if (tier == SubscriptionPlanTier.MONTHLY || tier == SubscriptionPlanTier.ANNUAL) {
            prefs.edit().putString(KEY_LAST_SUB_TIER, tier.name).apply()
        }
    }

    private fun resolveRecordedSubTier(): SubscriptionPlanTier {
        val raw = prefs.getString(KEY_LAST_SUB_TIER, null) ?: return SubscriptionPlanTier.ANNUAL
        return runCatching { SubscriptionPlanTier.valueOf(raw) }.getOrDefault(SubscriptionPlanTier.ANNUAL)
    }

    private fun postToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    companion object {
        private const val TAG = "OpenPlayerBilling"
        private const val PREFS_META = "openplayer_billing_meta"
        private const val KEY_LAST_SUB_TIER = "last_sub_tier"

        @Volatile
        private var instance: AndroidPlayBillingBridge? = null

        fun setup(context: Context): AndroidPlayBillingBridge {
            val existing = instance
            if (existing != null) return existing
            return synchronized(this) {
                instance ?: AndroidPlayBillingBridge(context).also { bridge ->
                    instance = bridge
                    val storage = AndroidEntitlementStorage(context)
                    SubscriptionManager.shared.attachBridge(bridge, storage)
                }
            }
        }
    }
}
