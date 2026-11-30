package org.openplayer.automotive

import org.openplayer.core.model.SubscriptionPlanTier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutomotiveExternalLinkTest {

    @Test
    fun testTryLaunchExternalUrlSucceedsWithoutFallback() {
        var launchedUrl: String? = null
        var fallbackTriggered = false

        val launched = AutomotiveExternalLinks.tryLaunchExternalUrl(
            url = AutomotiveExternalLinks.PRIVACY_POLICY_URL,
            launcher = { launchedUrl = it },
            onFallback = { fallbackTriggered = true }
        )

        assertTrue(launched)
        assertEquals("https://openplayer.org/privacy", launchedUrl)
        assertFalse(fallbackTriggered)
    }

    @Test
    fun testTryLaunchExternalUrlShowsQrFallbackWhenNoBrowserAvailable() {
        var fallbackTriggered = false

        val launched = AutomotiveExternalLinks.tryLaunchExternalUrl(
            url = AutomotiveExternalLinks.PRIVACY_POLICY_URL,
            launcher = { throw IllegalStateException("No Activity found to handle Intent") },
            onFallback = { fallbackTriggered = true }
        )

        assertFalse(launched)
        assertTrue(fallbackTriggered)
    }

    @Test
    fun testProUpgradeUrlEncodesTierAndAutomotiveSource() {
        assertEquals(
            "https://openplayer.org/pro?plan=annual&source=automotive",
            AutomotiveExternalLinks.proUpgradeUrlFor(SubscriptionPlanTier.ANNUAL)
        )
        assertEquals(
            "https://openplayer.org/pro?plan=monthly&source=automotive",
            AutomotiveExternalLinks.proUpgradeUrlFor(SubscriptionPlanTier.MONTHLY)
        )
        assertEquals(
            "https://openplayer.org/pro?plan=lifetime&source=automotive",
            AutomotiveExternalLinks.proUpgradeUrlFor(SubscriptionPlanTier.LIFETIME)
        )
        assertEquals(
            "https://openplayer.org/pro?source=automotive",
            AutomotiveExternalLinks.proUpgradeUrlFor(null)
        )
    }
}
