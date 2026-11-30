package org.openplayer.ui.mobile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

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
    val iconSize = if (compact) 20.dp else 22.dp
    val containerColor = if (isConnected) CockpitTokens.SignalOrange else CockpitTokens.MachinedGraphite
    val contentTint = if (isConnected) CockpitTokens.CarbonObsidian else CockpitTokens.PhosphorWhite
    val border = if (isConnected) BorderStroke(1.dp, CockpitTokens.SignalOrange) else CockpitTokens.HairlineBorder

    Surface(
        onClick = onOpenCastSheet,
        color = containerColor,
        shape = RoundedCornerShape(cornerRadius),
        border = border,
        modifier = modifier.size(buttonSize)
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (isConnecting) {
                CircularProgressIndicator(
                    color = CockpitTokens.InstrumentAmber,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(iconSize - 2.dp)
                )
            } else {
                Icon(
                    imageVector = if (isConnected) Icons.Filled.CastConnected else Icons.Filled.Cast,
                    contentDescription = if (isConnected) "Casting active" else "Cast to nearby speaker",
                    tint = contentTint,
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }
}
