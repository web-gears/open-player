package org.openplayer.ui.mobile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.SpeakerGroup
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.openplayer.core.playback.CastBridge
import org.openplayer.core.playback.CastConnectionState
import org.openplayer.core.playback.CastDevice
import org.openplayer.core.playback.CastDeviceType
import org.openplayer.core.playback.CastPlaybackState
import org.openplayer.core.playback.CastStreamResolver
import org.openplayer.core.provider.ServerConnectionConfig
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CastDevicePickerSheet(
    castState: CastPlaybackState,
    serverConfig: ServerConnectionConfig?,
    isOfflineMode: Boolean,
    isJamGuest: Boolean,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    DisposableEffect(Unit) {
        CastBridge.setDiscoveryActive(true)
        onDispose {
            CastBridge.setDiscoveryActive(false)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = CockpitTokens.AnodizedCharcoal,
        contentColor = CockpitTokens.PhosphorWhite
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (castState.isConnected) {
                            "Casting to ${castState.activeDevice?.name}"
                        } else {
                            "Cast to Speaker"
                        },
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = CockpitTokens.PhosphorWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = when {
                            castState.isConnecting -> "Connecting to speaker..."
                            castState.isConnected && castState.isBuffering -> "Buffering remote stream..."
                            castState.isConnected -> "Connected on Wi-Fi"
                            else -> "Select a nearby Chromecast speaker or group"
                        },
                        fontSize = 12.sp,
                        color = if (castState.isConnected) CockpitTokens.InstrumentAmber else CockpitTokens.InstrumentGrey
                    )
                }

                IconButton(onClick = { CastBridge.refreshDevices() }) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Refresh nearby speakers",
                        tint = CockpitTokens.PhosphorWhite
                    )
                }
            }

            // Contextual Warnings / Errors
            if (isJamGuest) {
                CastNoticeBanner(
                    message = "You're in Party Jam Guest Controller mode. Leave the Jam to cast from this phone.",
                    isError = false
                )
            } else if (isOfflineMode || !CastStreamResolver.isCastSupportedServer(serverConfig)) {
                CastNoticeBanner(
                    message = "Casting requires an online Jellyfin or Navidrome server connection.",
                    isError = false
                )
            }

            val castError = castState.errorMessage
            if (!castError.isNullOrBlank()) {
                CastNoticeBanner(
                    message = castError,
                    isError = true,
                    onDismiss = { CastBridge.clearError() }
                )
            }

            // Active Cast Controls (Volume, Mute, Transfer, Stop)
            val activeDevice = castState.activeDevice
            if (castState.isConnected && activeDevice != null) {
                Surface(
                    color = CockpitTokens.MachinedGraphite,
                    shape = RoundedCornerShape(14.dp),
                    border = CockpitTokens.HeroBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CastConnected,
                                contentDescription = null,
                                tint = CockpitTokens.SignalOrange,
                                modifier = Modifier.size(22.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = activeDevice.name,
                                    color = CockpitTokens.PhosphorWhite,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (activeDevice.description.isNotBlank()) {
                                    Text(
                                        text = activeDevice.description,
                                        color = CockpitTokens.InstrumentGrey,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Text(
                                text = "${(castState.volume * 100f).roundToInt()}%",
                                style = CockpitTokens.TabularStyle,
                                color = CockpitTokens.InstrumentAmber,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            IconButton(
                                onClick = { CastBridge.setMuted(!castState.isMuted) },
                                modifier = Modifier.size(36.dp)
                            ) {
                                Icon(
                                    imageVector = if (castState.isMuted || castState.volume <= 0.001f) {
                                        Icons.AutoMirrored.Filled.VolumeOff
                                    } else {
                                        Icons.AutoMirrored.Filled.VolumeUp
                                    },
                                    contentDescription = if (castState.isMuted) "Unmute speaker" else "Mute speaker",
                                    tint = if (castState.isMuted) CockpitTokens.CrimsonPulse else CockpitTokens.PhosphorWhite
                                )
                            }

                            Slider(
                                value = castState.volume.coerceIn(0f, 1f),
                                onValueChange = { CastBridge.setVolume(it) },
                                valueRange = 0f..1f,
                                modifier = Modifier.weight(1f),
                                colors = SliderDefaults.colors(
                                    thumbColor = CockpitTokens.SignalOrange,
                                    activeTrackColor = CockpitTokens.SignalOrange,
                                    inactiveTrackColor = CockpitTokens.CarbonObsidian
                                )
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    CastBridge.disconnect(transferToLocal = true)
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                border = CockpitTokens.HairlineBorder,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = CockpitTokens.PhosphorWhite
                                )
                            ) {
                                Text(
                                    text = "Switch to Phone",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            OutlinedButton(
                                onClick = {
                                    CastBridge.disconnect(transferToLocal = false)
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                border = CockpitTokens.CrimsonBorder,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = CockpitTokens.CrimsonPulse
                                )
                            ) {
                                Text(
                                    text = "Stop Casting",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = CockpitTokens.SpecularHairline, thickness = 1.dp)

            // Available Outputs List ("This Phone" + Discovered Cast Speakers)
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "this_phone") {
                    val isPhoneActive = !castState.isConnected && !castState.isConnecting
                    CastDeviceRow(
                        icon = Icons.Filled.PhoneAndroid,
                        name = "This Phone",
                        subtitle = if (isPhoneActive) "Active audio output" else "Transfer playback back to phone",
                        isSelected = isPhoneActive,
                        isConnecting = false,
                        enabled = true,
                        onClick = {
                            if (castState.isConnected || castState.isConnecting) {
                                CastBridge.disconnect(transferToLocal = true)
                            }
                            onDismiss()
                        }
                    )
                }

                if (castState.availableDevices.isEmpty()) {
                    item(key = "scanning_empty") {
                        Surface(
                            color = CockpitTokens.MachinedGraphite,
                            shape = RoundedCornerShape(12.dp),
                            border = CockpitTokens.HairlineBorder,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                CircularProgressIndicator(
                                    color = CockpitTokens.SignalOrange,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column {
                                    Text(
                                        text = "Scanning for nearby speakers...",
                                        color = CockpitTokens.PhosphorWhite,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "Make sure your phone and speaker share the same Wi-Fi network.",
                                        color = CockpitTokens.InstrumentGrey,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                } else {
                    items(castState.availableDevices, key = { it.id }) { device ->
                        val isActive = device.isSelected && castState.isConnected
                        val isConnectingRow = device.isSelected && castState.connectionState == CastConnectionState.CONNECTING
                        CastDeviceRow(
                            icon = deviceIcon(device.type),
                            name = device.name,
                            subtitle = device.description.ifBlank { deviceSubtitle(device.type) },
                            isSelected = isActive,
                            isConnecting = isConnectingRow,
                            enabled = !isJamGuest,
                            onClick = {
                                if (!isActive) {
                                    CastBridge.selectDevice(device.id)
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CastDeviceRow(
    icon: ImageVector,
    name: String,
    subtitle: String,
    isSelected: Boolean,
    isConnecting: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        color = CockpitTokens.MachinedGraphite,
        shape = RoundedCornerShape(12.dp),
        border = if (isSelected) BorderStroke(1.dp, CockpitTokens.SignalOrange) else CockpitTokens.HairlineBorder,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(CockpitTokens.AnodizedCharcoal)
                    .border(1.dp, CockpitTokens.SpecularHairline, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (isSelected) CockpitTokens.SignalOrange else CockpitTokens.PhosphorWhite,
                    modifier = Modifier.size(18.dp)
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    color = CockpitTokens.PhosphorWhite,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    color = if (isSelected) CockpitTokens.InstrumentAmber else CockpitTokens.InstrumentGrey,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            when {
                isConnecting -> CircularProgressIndicator(
                    color = CockpitTokens.SignalOrange,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                )
                isSelected -> Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "Selected",
                    tint = CockpitTokens.SignalOrange,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun CastNoticeBanner(
    message: String,
    isError: Boolean,
    onDismiss: (() -> Unit)? = null
) {
    Surface(
        color = if (isError) CockpitTokens.CrimsonSurface else CockpitTokens.MachinedGraphite,
        shape = RoundedCornerShape(10.dp),
        border = if (isError) CockpitTokens.CrimsonBorder else CockpitTokens.HeroBorder,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = message,
                color = if (isError) CockpitTokens.CrimsonPulse else CockpitTokens.InstrumentAmber,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            if (onDismiss != null) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Dismiss",
                        tint = CockpitTokens.InstrumentGrey,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

private fun deviceIcon(type: CastDeviceType): ImageVector = when (type) {
    CastDeviceType.CHROMECAST_GROUP -> Icons.Filled.SpeakerGroup
    CastDeviceType.CHROMECAST_TV -> Icons.Filled.Tv
    else -> Icons.Filled.Speaker
}

private fun deviceSubtitle(type: CastDeviceType): String = when (type) {
    CastDeviceType.CHROMECAST_GROUP -> "Speaker group"
    CastDeviceType.CHROMECAST_TV -> "Cast display"
    CastDeviceType.AIRPLAY -> "AirPlay speaker"
    else -> "Cast speaker"
}
