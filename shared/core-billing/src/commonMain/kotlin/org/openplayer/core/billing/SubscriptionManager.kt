package org.openplayer.core.billing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.datetime.Clock
import org.openplayer.core.model.BillingAvailability
import org.openplayer.core.model.EntitlementSource
import org.openplayer.core.model.ProEntitlementState
import org.openplayer.core.model.ProFeature
import org.openplayer.core.model.SubscriptionPlanOffer
import org.openplayer.core.model.SubscriptionPlanTier
import org.openplayer.core.model.SubscriptionUiState

/**
 * Coordinates OpenPlayer Pro subscription offers, purchases, offline grace caching,
 * entitlement checks, and AAOS phone QR fallback across platforms.
 */
class SubscriptionManager(
    private val clockEpochMs: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {
    companion object {
        const val SUBSCRIPTION_OFFLINE_GRACE_MS = 7L * 24L * 60L * 60L * 1000L

        val shared: SubscriptionManager = SubscriptionManager()

        fun defaultFallbackOffers(): List<SubscriptionPlanOffer> = listOf(
            SubscriptionPlanOffer(
                tier = SubscriptionPlanTier.ANNUAL,
                productId = BillingProductIds.PRO_SUBSCRIPTION_ID,
                basePlanId = BillingProductIds.BASE_PLAN_ANNUAL,
                offerId = BillingProductIds.OFFER_TRIAL_14D,
                offerToken = null,
                title = "Annual Pro",
                formattedPrice = "$14.99",
                billingPeriodLabel = "/ year",
                hasFreeTrial = true,
                trialDays = 14,
                savingsBadge = "Save 37%",
                isStoreBacked = false
            ),
            SubscriptionPlanOffer(
                tier = SubscriptionPlanTier.MONTHLY,
                productId = BillingProductIds.PRO_SUBSCRIPTION_ID,
                basePlanId = BillingProductIds.BASE_PLAN_MONTHLY,
                offerId = BillingProductIds.OFFER_TRIAL_14D,
                offerToken = null,
                title = "Monthly Pro",
                formattedPrice = "$1.99",
                billingPeriodLabel = "/ month",
                hasFreeTrial = true,
                trialDays = 14,
                savingsBadge = null,
                isStoreBacked = false
            ),
            SubscriptionPlanOffer(
                tier = SubscriptionPlanTier.LIFETIME,
                productId = BillingProductIds.PRO_LIFETIME_PRODUCT_ID,
                basePlanId = null,
                offerId = null,
                offerToken = null,
                title = "Lifetime Pro",
                formattedPrice = "$34.99",
                billingPeriodLabel = "one-time",
                hasFreeTrial = false,
                trialDays = 0,
                savingsBadge = "Pay Once",
                isStoreBacked = false
            )
        )
    }

    private var bridge: PlatformBillingBridge? = null
    private var storage: EntitlementStorage? = null
    private val revocationListeners = mutableListOf<() -> Unit>()

    private val _state = MutableStateFlow(
        SubscriptionUiState(offers = defaultFallbackOffers())
    )
    val state: StateFlow<SubscriptionUiState> = _state.asStateFlow()

    private val _isPro = MutableStateFlow(false)
    val isPro: StateFlow<Boolean> = _isPro.asStateFlow()

    fun addEntitlementRevokedListener(listener: () -> Unit) {
        if (listener !in revocationListeners) {
            revocationListeners.add(listener)
        }
    }

    fun attachBridge(
        bridge: PlatformBillingBridge,
        storage: EntitlementStorage?
    ) {
        this.bridge = bridge
        this.storage = storage

        bridge.setPurchaseUpdateCallback { update ->
            handlePurchaseUpdate(update)
        }

        val cached = storage?.load()
        if (cached != null && isWithinOfflineGrace(cached)) {
            applyEntitlement(
                cached.copy(source = EntitlementSource.CACHED_OFFLINE),
                persist = false
            )
        }

        refreshEntitlements(isUserInitiated = false)
    }

    fun hasAccess(feature: ProFeature): Boolean = _isPro.value

    fun refreshEntitlements(isUserInitiated: Boolean = false) {
        val activeBridge = bridge ?: return
        _state.update {
            it.copy(
                isLoadingProducts = true,
                errorMessage = if (isUserInitiated) null else it.errorMessage,
                statusMessage = if (isUserInitiated) "Checking Google Play entitlement..." else it.statusMessage
            )
        }
        activeBridge.connectAndRefresh(
            onOffersLoaded = { storeOffers, availability ->
                val mergedOffers = mergeWithFallbackOffers(storeOffers)
                _state.update {
                    it.copy(
                        offers = mergedOffers,
                        availability = availability,
                        isLoadingProducts = false
                    )
                }
            },
            onPurchasesEvaluated = { outcome ->
                handleQueryOutcome(outcome, isUserInitiated)
            }
        )
    }

    fun purchase(tier: SubscriptionPlanTier, platformActivity: Any? = null) {
        val activeBridge = bridge
        val currentState = _state.value
        val offer = currentState.offers.firstOrNull { it.tier == tier }
            ?: defaultFallbackOffers().first { it.tier == tier }

        _state.update {
            it.copy(
                errorMessage = null,
                statusMessage = null
            )
        }

        if (activeBridge == null) {
            _state.update {
                it.copy(
                    isPurchasing = false,
                    errorMessage = "Billing service is not initialized on this platform."
                )
            }
            return
        }

        if (activeBridge.isAutomotiveDevice &&
            (currentState.availability != BillingAvailability.READY || !offer.isStoreBacked)
        ) {
            _state.update {
                it.copy(
                    isPurchasing = false,
                    requiresPhoneQrFallback = true,
                    errorMessage = null,
                    statusMessage = "Complete your subscription on your phone using the QR code."
                )
            }
            return
        }

        if (currentState.availability == BillingAvailability.FLOW_UNSUPPORTED_USE_PHONE_QR) {
            _state.update {
                it.copy(
                    isPurchasing = false,
                    requiresPhoneQrFallback = true,
                    errorMessage = null,
                    statusMessage = "Complete your subscription on your phone using the QR code."
                )
            }
            return
        }

        if (!offer.isStoreBacked || currentState.availability != BillingAvailability.READY) {
            _state.update {
                it.copy(
                    isPurchasing = true,
                    errorMessage = null,
                    statusMessage = "Connecting to Google Play..."
                )
            }
            activeBridge.connectAndRefresh(
                onOffersLoaded = { storeOffers, availability ->
                    val mergedOffers = mergeWithFallbackOffers(storeOffers)
                    _state.update {
                        it.copy(
                            offers = mergedOffers,
                            availability = availability,
                            isLoadingProducts = false
                        )
                    }
                    val refreshedOffer = mergedOffers.firstOrNull { it.tier == tier }
                    if (refreshedOffer != null && refreshedOffer.isStoreBacked && availability == BillingAvailability.READY) {
                        startBridgePurchase(activeBridge, platformActivity, refreshedOffer)
                    } else if (availability == BillingAvailability.FLOW_UNSUPPORTED_USE_PHONE_QR) {
                        _state.update {
                            it.copy(
                                isPurchasing = false,
                                requiresPhoneQrFallback = true,
                                errorMessage = null,
                                statusMessage = "Complete your subscription on your phone using the QR code."
                            )
                        }
                    } else {
                        val detailError = activeBridge.lastCatalogError
                        _state.update {
                            it.copy(
                                isPurchasing = false,
                                statusMessage = null,
                                errorMessage = detailError?.let { msg ->
                                    "Google Play checkout unavailable: $msg"
                                } ?: "Google Play did not return '$tier' product details. Ensure products are Active in Play Console and the app was installed via Google Play."
                            )
                        }
                    }
                },
                onPurchasesEvaluated = { outcome ->
                    if (outcome is PlayPurchaseQueryOutcome.VerifiedActive ||
                        outcome is PlayPurchaseQueryOutcome.PendingPayment
                    ) {
                        handleQueryOutcome(outcome, isUserInitiated = false)
                    }
                }
            )
            return
        }

        startBridgePurchase(activeBridge, platformActivity, offer)
    }

    private fun startBridgePurchase(
        activeBridge: PlatformBillingBridge,
        platformActivity: Any?,
        offer: SubscriptionPlanOffer
    ) {
        _state.update {
            it.copy(
                isPurchasing = true,
                errorMessage = null,
                statusMessage = null
            )
        }

        activeBridge.launchPurchase(platformActivity, offer) { result ->
            when (result) {
                PurchaseLaunchResult.Launched -> Unit
                is PurchaseLaunchResult.FallbackToPhoneQr -> {
                    _state.update {
                        it.copy(
                            isPurchasing = false,
                            requiresPhoneQrFallback = true,
                            errorMessage = null,
                            statusMessage = result.reason
                        )
                    }
                }
                is PurchaseLaunchResult.Error -> {
                    _state.update {
                        it.copy(
                            isPurchasing = false,
                            statusMessage = null,
                            errorMessage = result.message
                        )
                    }
                }
            }
        }
    }

    fun clearMessages() {
        _state.update {
            it.copy(
                statusMessage = null,
                errorMessage = null
            )
        }
    }

    fun resetPhoneQrFallback() {
        _state.update {
            it.copy(requiresPhoneQrFallback = false)
        }
    }

    private fun handleQueryOutcome(
        outcome: PlayPurchaseQueryOutcome,
        isUserInitiated: Boolean
    ) {
        when (outcome) {
            is PlayPurchaseQueryOutcome.VerifiedActive -> {
                val stamped = outcome.entitlement.copy(
                    isPro = true,
                    verifiedAtEpochMs = clockEpochMs()
                )
                applyEntitlement(stamped, persist = true)
                _state.update {
                    it.copy(
                        isLoadingProducts = false,
                        isPurchasing = false,
                        isPendingPurchase = false,
                        requiresPhoneQrFallback = false,
                        errorMessage = null,
                        statusMessage = if (isUserInitiated) "OpenPlayer Pro is active." else null
                    )
                }
            }
            PlayPurchaseQueryOutcome.VerifiedNone -> {
                revokeEntitlement(clearPersistedStorage = true)
                _state.update {
                    it.copy(
                        isLoadingProducts = false,
                        isPurchasing = false,
                        isPendingPurchase = false,
                        errorMessage = if (isUserInitiated) null else it.errorMessage,
                        statusMessage = if (isUserInitiated) "No active OpenPlayer Pro subscription found on this Google account." else it.statusMessage
                    )
                }
            }
            PlayPurchaseQueryOutcome.PendingPayment -> {
                _state.update {
                    it.copy(
                        isLoadingProducts = false,
                        isPurchasing = false,
                        isPendingPurchase = true,
                        statusMessage = "Your Google Play payment is pending confirmation."
                    )
                }
            }
            is PlayPurchaseQueryOutcome.StoreUnavailable -> {
                val cached = storage?.load()
                if (cached != null && isWithinOfflineGrace(cached)) {
                    applyEntitlement(
                        cached.copy(source = EntitlementSource.CACHED_OFFLINE),
                        persist = false
                    )
                } else if (cached != null && !isWithinOfflineGrace(cached)) {
                    revokeEntitlement(clearPersistedStorage = true)
                }
                _state.update {
                    it.copy(
                        isLoadingProducts = false,
                        isPurchasing = false,
                        statusMessage = if (isUserInitiated) outcome.reason else it.statusMessage
                    )
                }
            }
        }
    }

    private fun handlePurchaseUpdate(update: PlayPurchaseUpdate) {
        when (update) {
            is PlayPurchaseUpdate.Purchased -> {
                val stamped = update.entitlement.copy(
                    isPro = true,
                    verifiedAtEpochMs = clockEpochMs()
                )
                applyEntitlement(stamped, persist = true)
                _state.update {
                    it.copy(
                        isPurchasing = false,
                        isPendingPurchase = false,
                        requiresPhoneQrFallback = false,
                        errorMessage = null,
                        statusMessage = "OpenPlayer Pro unlocked!"
                    )
                }
            }
            PlayPurchaseUpdate.Pending -> {
                _state.update {
                    it.copy(
                        isPurchasing = false,
                        isPendingPurchase = true,
                        errorMessage = null,
                        statusMessage = "Payment pending in Google Play. Pro unlocks automatically once confirmed."
                    )
                }
            }
            PlayPurchaseUpdate.Cancelled -> {
                _state.update {
                    it.copy(
                        isPurchasing = false,
                        statusMessage = null,
                        errorMessage = null
                    )
                }
            }
            is PlayPurchaseUpdate.Error -> {
                _state.update {
                    it.copy(
                        isPurchasing = false,
                        statusMessage = null,
                        errorMessage = update.message
                    )
                }
            }
            is PlayPurchaseUpdate.BillingUnavailableUseQr -> {
                _state.update {
                    it.copy(
                        isPurchasing = false,
                        requiresPhoneQrFallback = true,
                        errorMessage = null,
                        statusMessage = update.reason
                    )
                }
            }
        }
    }

    private fun isWithinOfflineGrace(cached: ProEntitlementState): Boolean {
        if (!cached.isPro) return false
        if (cached.activeTier == SubscriptionPlanTier.LIFETIME) return true
        if (cached.verifiedAtEpochMs <= 0L) return false
        val ageMs = clockEpochMs() - cached.verifiedAtEpochMs
        return ageMs in 0L..SUBSCRIPTION_OFFLINE_GRACE_MS
    }

    private fun applyEntitlement(
        entitlement: ProEntitlementState,
        persist: Boolean
    ) {
        val wasPro = _isPro.value
        if (persist) {
            storage?.save(entitlement)
        }
        _isPro.value = entitlement.isPro
        _state.update { it.copy(entitlement = entitlement) }
        if (wasPro && !entitlement.isPro) {
            notifyRevoked()
        }
    }

    private fun revokeEntitlement(clearPersistedStorage: Boolean) {
        val wasPro = _isPro.value
        if (clearPersistedStorage) {
            storage?.clear()
        }
        _isPro.value = false
        _state.update {
            it.copy(entitlement = ProEntitlementState())
        }
        if (wasPro) {
            notifyRevoked()
        }
    }

    private fun notifyRevoked() {
        revocationListeners.forEach { listener ->
            runCatching { listener() }
        }
    }

    private fun mergeWithFallbackOffers(storeOffers: List<SubscriptionPlanOffer>): List<SubscriptionPlanOffer> {
        if (storeOffers.isEmpty()) return defaultFallbackOffers()
        val byTier = storeOffers.associateBy { it.tier }
        return listOf(
            SubscriptionPlanTier.ANNUAL,
            SubscriptionPlanTier.MONTHLY,
            SubscriptionPlanTier.LIFETIME
        ).map { tier ->
            byTier[tier] ?: defaultFallbackOffers().first { it.tier == tier }
        }
    }
}
