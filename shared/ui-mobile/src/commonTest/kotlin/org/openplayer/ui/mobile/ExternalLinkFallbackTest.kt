package org.openplayer.ui.mobile

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExternalLinkFallbackTest {

    @Test
    fun testOpenExternalLinkSucceedsWithoutShowingQrFallback() {
        var openedUrl: String? = null
        var modalState: ExternalLinkQrModalState? = null

        val opened = openExternalLinkWithFallback(
            title = "Privacy Policy",
            url = PRIVACY_POLICY_URL,
            description = "Scan QR",
            openUri = { openedUrl = it },
            onShowQrFallback = { modalState = it }
        )

        assertTrue(opened)
        assertEquals("https://openplayer.org/privacy", openedUrl)
        assertNull(modalState)
    }

    @Test
    fun testOpenExternalLinkFailureShowsQrFallbackModalState() {
        var modalState: ExternalLinkQrModalState? = null

        val opened = openExternalLinkWithFallback(
            title = "Privacy Policy",
            url = PRIVACY_POLICY_URL,
            description = "Unable to open browser",
            openUri = { throw IllegalStateException("No browser available") },
            onShowQrFallback = { modalState = it }
        )

        assertFalse(opened)
        assertEquals(
            ExternalLinkQrModalState(
                title = "Privacy Policy",
                url = "https://openplayer.org/privacy",
                description = "Unable to open browser"
            ),
            modalState
        )
    }
}
