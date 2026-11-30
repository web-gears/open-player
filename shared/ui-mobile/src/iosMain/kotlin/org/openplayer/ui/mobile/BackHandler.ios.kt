package org.openplayer.ui.mobile

import androidx.compose.runtime.Composable

@Composable
actual fun BackHandler(enabled: Boolean, onBack: () -> Unit) {
    // No-op on iOS: iOS handles navigation gestures via UINavigationController or custom gestures
}
