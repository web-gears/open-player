package org.openplayer.ui.mobile

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Platform-specific Cast / AirPlay output button.
 * On Android it opens the Night Cockpit Studio [CastDevicePickerSheet].
 * On iOS it embeds Apple's native `AVRoutePickerView` to open the system AirPlay 2 picker.
 */
@Composable
expect fun PlatformCastButton(
    isConnected: Boolean,
    isConnecting: Boolean,
    onOpenCastSheet: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false
)
