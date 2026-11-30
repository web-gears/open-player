package org.openplayer.core.billing

import org.openplayer.core.model.BillingAvailability
import org.openplayer.core.model.EntitlementSource
import org.openplayer.core.model.ProEntitlementState
import org.openplayer.core.model.ProFeature
import org.openplayer.core.model.SubscriptionPlanOffer
import org.openplayer.core.model.SubscriptionPlanTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubscriptionManagerTest {

    private class InMemoryEntitlementStorage(
        var current: ProEntitlementState? = null
    ) : EntitlementStorage {
        override fun load(): ProEntitlementState? = current
        override fun save(state: ProEntitlementState) {
            current = state
        }
        override fun clear() {
            current = null
        }
    }

    private class FakeBillingBridge(
        override val isAutomotiveDevice: Boolean = false
    ) : PlatformBillingBridge {
        var offers: List<SubscriptionPlanOffer> = emptyList()
        var availability: BillingAvailability = BillingAvailability.READY
        var queryOutcome: PlayPurchaseQueryOutcome = PlayPurchaseQueryOutcome.VerifiedNone
        var nextLaunchResult: PurchaseLaunchResult = PurchaseLaunchResult.Launched
        override var lastCatalogError: String? = null
        var launchCallCount: Int = 0
        var lastLaunchedOffer: SubscriptionPlanOffer? = null
        private var callback: ((PlayPurchaseUpdate) -> Unit)? = null

        override fun connectAndRefresh(
            onOffersLoaded: (List<SubscriptionPlanOffer>, BillingAvailability) -> Unit,
            onPurchasesEvaluated: (PlayPurchaseQueryOutcome) -> Unit
        ) {
            onOffersLoaded(offers, availability)
            onPurchasesEvaluated(queryOutcome)
        }

        override fun launchPurchase(
            activityOrContext: Any?,
            offer: SubscriptionPlanOffer,
            onResult: (PurchaseLaunchResult) -> Unit
        ) {
            launchCallCount++
            lastLaunchedOffer = offer
            onResult(nextLaunchResult)
        }

        override fun setPurchaseUpdateCallback(callback: (PlayPurchaseUpdate) -> Unit) {
            this.callback = callback
        }

        fun emitPurchaseUpdate(update: PlayPurchaseUpdate) {
            callback?.invoke(update)
        }
    }

    @Test
    fun defaultFallbackOffersIncludeAllThreeTiersAndCorrectTrials() {
        val manager = SubscriptionManager { 1_000_000L }
        val offers = manager.state.value.offers
        assertEquals(3, offers.size)

        val annual = offers.first { it.tier == SubscriptionPlanTier.ANNUAL }
        assertEquals("$14.99", annual.formattedPrice)
        assertTrue(annual.hasFreeTrial)
        assertEquals(14, annual.trialDays)
        assertEquals(BillingProductIds.PRO_SUBSCRIPTION_ID, annual.productId)

        val monthly = offers.first { it.tier == SubscriptionPlanTier.MONTHLY }
        assertEquals("$1.99", monthly.formattedPrice)
        assertTrue(monthly.hasFreeTrial)
        assertEquals(14, monthly.trialDays)

        val lifetime = offers.first { it.tier == SubscriptionPlanTier.LIFETIME }
        assertEquals("$34.99", lifetime.formattedPrice)
        assertFalse(lifetime.hasFreeTrial)
        assertEquals(0, lifetime.trialDays)
        assertEquals(BillingProductIds.PRO_LIFETIME_PRODUCT_ID, lifetime.productId)

        assertFalse(manager.isPro.value)
        ProFeature.entries.forEach { feature ->
            assertFalse(manager.hasAccess(feature))
        }
    }

    @Test
    fun verifiedPurchaseUnlocksAllProFeaturesAndPersists() {
        var nowMs = 10_000_000L
        val storage = InMemoryEntitlementStorage()
        val bridge = FakeBillingBridge()
        val manager = SubscriptionManager { nowMs }

        manager.attachBridge(bridge, storage)
        assertFalse(manager.isPro.value)

        bridge.emitPurchaseUpdate(
            PlayPurchaseUpdate.Purchased(
                ProEntitlementState(
                    isPro = true,
                    activeTier = SubscriptionPlanTier.ANNUAL,
                    isInTrial = true,
                    isAutoRenewing = true,
                    source = EntitlementSource.GOOGLE_PLAY
                )
            )
        )

        assertTrue(manager.isPro.value)
        assertEquals(SubscriptionPlanTier.ANNUAL, manager.state.value.entitlement.activeTier)
        assertTrue(storage.current?.isPro == true)
        ProFeature.entries.forEach { feature ->
            assertTrue(manager.hasAccess(feature))
        }
    }

    @Test
    fun offlineGracePreservesSubscriptionWithinSevenDaysAndExpiresAfterwards() {
        var nowMs = 1_000_000_000_000L
        val cachedAt = nowMs - (3L * 24L * 60L * 60L * 1000L) // 3 days ago
        val storage = InMemoryEntitlementStorage(
            ProEntitlementState(
                isPro = true,
                activeTier = SubscriptionPlanTier.MONTHLY,
                verifiedAtEpochMs = cachedAt,
                source = EntitlementSource.GOOGLE_PLAY
            )
        )
        val bridge = FakeBillingBridge().apply {
            queryOutcome = PlayPurchaseQueryOutcome.StoreUnavailable("Offline")
        }
        val manager = SubscriptionManager { nowMs }
        manager.attachBridge(bridge, storage)

        // Still within 7-day offline grace
        assertTrue(manager.isPro.value)
        assertEquals(EntitlementSource.CACHED_OFFLINE, manager.state.value.entitlement.source)

        // Advance past 7-day grace window while store stays unreachable
        nowMs += 5L * 24L * 60L * 60L * 1000L
        manager.refreshEntitlements(isUserInitiated = false)
        assertFalse(manager.isPro.value)
        assertNull(storage.current)
    }

    @Test
    fun offlineGracePreservesLifetimeIndefinitelyWhileOffline() {
        var nowMs = 1_000_000_000_000L
        val storage = InMemoryEntitlementStorage(
            ProEntitlementState(
                isPro = true,
                activeTier = SubscriptionPlanTier.LIFETIME,
                verifiedAtEpochMs = 1_000L,
                source = EntitlementSource.GOOGLE_PLAY
            )
        )
        val bridge = FakeBillingBridge().apply {
            queryOutcome = PlayPurchaseQueryOutcome.StoreUnavailable("Offline")
        }
        val manager = SubscriptionManager { nowMs }
        manager.attachBridge(bridge, storage)

        assertTrue(manager.isPro.value)
        assertEquals(SubscriptionPlanTier.LIFETIME, manager.state.value.entitlement.activeTier)
    }

    @Test
    fun verifiedNoneRevokesProAndNotifiesListeners() {
        var nowMs = 50_000_000L
        val storage = InMemoryEntitlementStorage(
            ProEntitlementState(
                isPro = true,
                activeTier = SubscriptionPlanTier.ANNUAL,
                verifiedAtEpochMs = nowMs - 1_000L,
                source = EntitlementSource.GOOGLE_PLAY
            )
        )
        val bridge = FakeBillingBridge().apply {
            queryOutcome = PlayPurchaseQueryOutcome.VerifiedNone
        }
        val manager = SubscriptionManager { nowMs }
        var revokedCallbackCount = 0
        manager.addEntitlementRevokedListener { revokedCallbackCount++ }

        manager.attachBridge(bridge, storage)

        assertFalse(manager.isPro.value)
        assertNull(storage.current)
        assertEquals(1, revokedCallbackCount)
    }

    @Test
    fun automotiveUnavailableStoreTriggersPhoneQrFallback() {
        val manager = SubscriptionManager { 1_000L }
        val bridge = FakeBillingBridge(isAutomotiveDevice = true).apply {
            availability = BillingAvailability.FLOW_UNSUPPORTED_USE_PHONE_QR
            queryOutcome = PlayPurchaseQueryOutcome.VerifiedNone
        }
        manager.attachBridge(bridge, InMemoryEntitlementStorage())

        manager.purchase(SubscriptionPlanTier.ANNUAL, platformActivity = null)

        assertTrue(manager.state.value.requiresPhoneQrFallback)
        assertFalse(manager.state.value.isPurchasing)
    }

    @Test
    fun parseProDeepLinkTierHandlesAllSchemesAndIgnoresJamLinks() {
        assertEquals(
            true to SubscriptionPlanTier.ANNUAL,
            BillingProductIds.parseProDeepLinkTier("https://openplayer.org/pro?plan=annual&source=automotive")
        )
        assertEquals(
            true to SubscriptionPlanTier.MONTHLY,
            BillingProductIds.parseProDeepLinkTier("openplayer://pro?plan=monthly")
        )
        assertEquals(
            true to SubscriptionPlanTier.LIFETIME,
            BillingProductIds.parseProDeepLinkTier("intent://pro?plan=lifetime#Intent;scheme=openplayer;end")
        )
        assertEquals(
            true to null,
            BillingProductIds.parseProDeepLinkTier("https://www.openplayer.org/pro")
        )
        assertEquals(
            false to null,
            BillingProductIds.parseProDeepLinkTier("https://openplayer.org/jam?server=abc")
        )
    }

    @Test
    fun backgroundRefreshVerifiedNonePreservesPurchaseErrorMessage() {
        val manager = SubscriptionManager { 1_000_000L }
        val bridge = FakeBillingBridge().apply {
            queryOutcome = PlayPurchaseQueryOutcome.VerifiedNone
        }
        manager.attachBridge(bridge, InMemoryEntitlementStorage())

        bridge.emitPurchaseUpdate(PlayPurchaseUpdate.Error("Billing error 5"))
        assertEquals("Billing error 5", manager.state.value.errorMessage)

        // Background/onResume refresh with VerifiedNone must NOT wipe an active purchase error
        manager.refreshEntitlements(isUserInitiated = false)
        assertEquals("Billing error 5", manager.state.value.errorMessage)

        // User-initiated Restore/refresh DOES clear stale errors
        manager.refreshEntitlements(isUserInitiated = true)
        assertNull(manager.state.value.errorMessage)
    }

    @Test
    fun purchaseRetriesCatalogLoadAndLaunchesWhenStoreOfferBecomesReady() {
        val manager = SubscriptionManager { 1_000_000L }
        val bridge = FakeBillingBridge().apply {
            offers = emptyList()
            availability = BillingAvailability.READY
            queryOutcome = PlayPurchaseQueryOutcome.VerifiedNone
        }
        manager.attachBridge(bridge, InMemoryEntitlementStorage())

        // Fallback offer is not store-backed yet
        assertFalse(manager.state.value.offers.first { it.tier == SubscriptionPlanTier.ANNUAL }.isStoreBacked)

        // Store offers arrive on next connectAndRefresh retry inside purchase()
        val storeAnnual = SubscriptionPlanOffer(
            tier = SubscriptionPlanTier.ANNUAL,
            productId = BillingProductIds.PRO_SUBSCRIPTION_ID,
            basePlanId = BillingProductIds.BASE_PLAN_ANNUAL,
            offerId = BillingProductIds.OFFER_TRIAL_14D,
            offerToken = "annual-offer-token",
            title = "Annual Pro",
            formattedPrice = "$14.99",
            billingPeriodLabel = "/ year",
            hasFreeTrial = true,
            trialDays = 14,
            savingsBadge = "Save 37%",
            isStoreBacked = true
        )
        bridge.offers = listOf(storeAnnual)

        manager.purchase(SubscriptionPlanTier.ANNUAL, platformActivity = "activity")

        assertEquals(1, bridge.launchCallCount)
        assertTrue(bridge.lastLaunchedOffer?.isStoreBacked == true)
        assertEquals("annual-offer-token", bridge.lastLaunchedOffer?.offerToken)
    }

    @Test
    fun purchaseShowsDiagnosticCatalogErrorWhenStoreOfferStillUnavailable() {
        val manager = SubscriptionManager { 1_000_000L }
        val bridge = FakeBillingBridge().apply {
            offers = emptyList()
            availability = BillingAvailability.READY
            queryOutcome = PlayPurchaseQueryOutcome.VerifiedNone
            lastCatalogError = "Product openplayer_pro not found (status=3)"
        }
        manager.attachBridge(bridge, InMemoryEntitlementStorage())

        manager.purchase(SubscriptionPlanTier.LIFETIME, platformActivity = "activity")

        assertFalse(manager.state.value.isPurchasing)
        assertEquals(0, bridge.launchCallCount)
        val err = manager.state.value.errorMessage
        assertTrue(err != null && err.contains("Product openplayer_pro not found (status=3)"))
    }
}
