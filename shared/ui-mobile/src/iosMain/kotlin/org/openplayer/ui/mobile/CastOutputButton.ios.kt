package org.openplayer.ui.mobile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AVKit.AVRoutePickerView
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIColor

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun PlatformCastButton(
    isConnected: Boolean,
    isConnecting: Boolean,
    onOpenCastSheet: () -> Unit,
    modifier: Modifier,
    compact: Boolean
) {
    val buttonSize = if (compact) 36.dp else 44.dp
    val cornerRadius = if (compact) 10.dp else 12.dp
    val border = if (isConnected) {
        BorderStroke(1.dp, CockpitTokens.SignalOrange)
    } else {
        CockpitTokens.HairlineBorder
    }

    val defaultTint = UIColor.colorWithRed(248.0 / 255.0, green = 250.0 / 255.0, blue = 252.0 / 255.0, alpha = 1.0)
    val activeTint = UIColor.colorWithRed(249.0 / 255.0, green = 115.0 / 255.0, blue = 22.0 / 255.0, alpha = 1.0)

    Surface(
        color = CockpitTokens.MachinedGraphite,
        shape = RoundedCornerShape(cornerRadius),
        border = border,
        modifier = modifier.size(buttonSize)
    ) {
        Box(contentAlignment = Alignment.Center) {
            UIKitView(
                factory = {
                    AVRoutePickerView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)).apply {
                        prioritizesVideoDevices = false
                        tintColor = defaultTint
                        activeTintColor = activeTint
                        backgroundColor = UIColor.clearColor
                    }
                },
                update = { picker ->
                    picker.tintColor = if (isConnected) activeTint else defaultTint
                    picker.activeTintColor = activeTint
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
