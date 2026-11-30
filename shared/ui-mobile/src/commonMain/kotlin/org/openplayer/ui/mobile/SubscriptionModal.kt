package org.openplayer.ui.mobile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.openplayer.core.model.ProFeature
import org.openplayer.core.model.SubscriptionPlanOffer
import org.openplayer.core.model.SubscriptionPlanTier
import org.openplayer.core.model.SubscriptionUiState

private object SubModalTokens {
    val SignalOrange = Color(0xFFF97316)
    val BurntAmber = Color(0xFFEA580C)
    val InstrumentAmber = Color(0xFFFBBF24)
    val CrimsonPulse = Color(0xFFF43F5E)
    val CrimsonSurface = Color(0xFF2A1215)
    val CarbonObsidian = Color(0xFF0A0B0E)
    val AnodizedCharcoal = Color(0xFF12141A)
    val MachinedGraphite = Color(0xFF1A1D26)
    val SpecularHairline = Color(0xFF262A36)
    val WarmAmberHairline = Color(0xFF38261A)
    val PhosphorWhite = Color(0xFFF8FAFC)
    val InstrumentGrey = Color(0xFF94A3B8)
    val EtchedSlate = Color(0xFF64748B)

    val TabularStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum"
    )
}

@Composable
internal fun ProBadgePill(
    isProActive: Boolean = false,
    modifier: Modifier = Modifier
) {
    Surface(
        color = if (isProActive) SubModalTokens.InstrumentAmber else SubModalTokens.MachinedGraphite,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, SubModalTokens.InstrumentAmber),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (isProActive) Icons.Filled.Check else Icons.Filled.Lock,
                contentDescription = null,
                tint = if (isProActive) SubModalTokens.CarbonObsidian else SubModalTokens.InstrumentAmber,
                modifier = Modifier.size(12.dp)
            )
            Text(
                text = if (isProActive) "PRO ACTIVE" else "PRO",
                color = if (isProActive) SubModalTokens.CarbonObsidian else SubModalTokens.InstrumentAmber,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.4.sp
            )
        }
    }
}

@Composable
internal fun ProFeatureHighlightHeader(
    title: String,
    isPro: Boolean,
    onUpgradeClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (!isPro) {
                    Modifier.clickable(onClick = onUpgradeClick)
                } else {
                    Modifier
                }
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            fontWeight = FontWeight.Bold,
            color = SubModalTokens.PhosphorWhite,
            fontSize = 18.sp,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(8.dp))
        ProBadgePill(isProActive = isPro)
    }
}

private fun iconForProFeature(feature: ProFeature): ImageVector = when (feature) {
    ProFeature.PARTY_JAM -> Icons.Filled.Group
    ProFeature.SMART_CROSSFADE -> Icons.Filled.GraphicEq
    ProFeature.REPLAY_GAIN -> Icons.AutoMirrored.Filled.VolumeUp
    ProFeature.AUTO_ADD_TO_QUEUE -> Icons.AutoMirrored.Filled.QueueMusic
}

@Composable
internal fun SubscriptionModal(
    uiState: SubscriptionUiState,
    initialTier: SubscriptionPlanTier = SubscriptionPlanTier.ANNUAL,
    highlightedFeature: ProFeature? = null,
    onSelectPurchase: (SubscriptionPlanTier) -> Unit,
    onRestorePurchases: () -> Unit,
    onManageSubscription: () -> Unit,
    onOpenPrivacyPolicy: () -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTier by remember(initialTier) { mutableStateOf(initialTier) }
    val offers = uiState.offers
    val selectedOffer = offers.firstOrNull { it.tier == selectedTier } ?: offers.firstOrNull()
    val backdropInteraction = remember { MutableInteractionSource() }
    val cardInteraction = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.80f))
            .clickable(
                interactionSource = backdropInteraction,
                indication = null,
                onClick = onDismiss
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = SubModalTokens.AnodizedCharcoal,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.dp, SubModalTokens.WarmAmberHairline),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    interactionSource = cardInteraction,
                    indication = null,
                    onClick = {}
                )
        ) {
            Column(
                modifier = Modifier.fillMaxWidth()
            ) {
                // Pinned Header (always visible so Close button never scrolls away)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 12.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "OpenPlayer Pro",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = SubModalTokens.PhosphorWhite
                        )
                        ProBadgePill(isProActive = uiState.isPro)
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close",
                            tint = SubModalTokens.PhosphorWhite
                        )
                    }
                }

                HorizontalDivider(color = SubModalTokens.SpecularHairline, thickness = 1.dp)

                // Scrollable Body inside safe window insets
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(
                        start = 18.dp,
                        end = 18.dp,
                        top = 14.dp,
                        bottom = 20.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Text(
                            text = if (uiState.isPro) {
                                "All Pro cockpit & audio features are unlocked on this Google account."
                            } else {
                                "Unlock across your phone, Android Auto, and Android Automotive car head unit."
                            },
                            fontSize = 13.sp,
                            color = SubModalTokens.InstrumentGrey
                        )
                    }

                    // Feature Breakdown
                    item {
                        Surface(
                            color = SubModalTokens.CarbonObsidian,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, SubModalTokens.SpecularHairline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                ProFeature.entries.forEach { feature ->
                                    val isHighlighted = feature == highlightedFeature
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(
                                                if (isHighlighted) SubModalTokens.MachinedGraphite
                                                else Color.Transparent
                                            )
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = iconForProFeature(feature),
                                            contentDescription = null,
                                            tint = if (isHighlighted) SubModalTokens.SignalOrange else SubModalTokens.InstrumentAmber,
                                            modifier = Modifier.size(20.dp).padding(top = 2.dp)
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = feature.displayName,
                                                color = SubModalTokens.PhosphorWhite,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 14.sp
                                            )
                                            Text(
                                                text = feature.summary,
                                                color = SubModalTokens.InstrumentGrey,
                                                fontSize = 12.sp,
                                                lineHeight = 16.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Tier Picker
                    if (!uiState.isPro) {
                        items(offers, key = { it.tier.name }) { offer ->
                            val selected = offer.tier == selectedTier
                            SubscriptionTierOptionCard(
                                offer = offer,
                                selected = selected,
                                onClick = { selectedTier = offer.tier }
                            )
                        }
                    }

                    // Status / Pending / Error Feedback
                    if (!uiState.errorMessage.isNullOrBlank()) {
                        item {
                            Surface(
                                color = SubModalTokens.CrimsonSurface,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, SubModalTokens.CrimsonPulse),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = uiState.errorMessage!!,
                                    color = SubModalTokens.PhosphorWhite,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    } else if (!uiState.statusMessage.isNullOrBlank()) {
                        item {
                            Surface(
                                color = SubModalTokens.MachinedGraphite,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, SubModalTokens.InstrumentAmber),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = uiState.statusMessage!!,
                                    color = SubModalTokens.InstrumentAmber,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }

                    // Primary CTA
                    item {
                        if (uiState.isPro) {
                            val activeTierLabel = when (uiState.entitlement.activeTier) {
                                SubscriptionPlanTier.MONTHLY -> "Monthly Pro"
                                SubscriptionPlanTier.ANNUAL -> "Annual Pro"
                                SubscriptionPlanTier.LIFETIME -> "Lifetime Pro"
                                null -> "OpenPlayer Pro"
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Surface(
                                    color = SubModalTokens.MachinedGraphite,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, SubModalTokens.InstrumentAmber),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "Active Plan: $activeTierLabel",
                                            color = SubModalTokens.InstrumentAmber,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp
                                        )
                                        Text(
                                            text = if (uiState.entitlement.activeTier == SubscriptionPlanTier.LIFETIME) {
                                                "One-time lifetime license active on this Google account."
                                            } else {
                                                "Synced via Google Play across your phone and car."
                                            },
                                            color = SubModalTokens.InstrumentGrey,
                                            fontSize = 12.sp
                                        )
                                    }
                                }

                                if (uiState.entitlement.activeTier != SubscriptionPlanTier.LIFETIME) {
                                    Button(
                                        onClick = onManageSubscription,
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = SubModalTokens.SignalOrange,
                                            contentColor = SubModalTokens.CarbonObsidian
                                        ),
                                        modifier = Modifier.fillMaxWidth().height(48.dp)
                                    ) {
                                        Text("Manage Subscription in Google Play", fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        } else if (selectedOffer != null) {
                            val ctaLabel = when {
                                uiState.isPurchasing -> "Opening Google Play..."
                                selectedOffer.tier == SubscriptionPlanTier.LIFETIME ->
                                    "Unlock Lifetime for ${selectedOffer.formattedPrice}"
                                selectedOffer.hasFreeTrial ->
                                    "Start ${selectedOffer.trialDays}-Day Free Trial"
                                else ->
                                    "Subscribe for ${selectedOffer.formattedPrice} ${selectedOffer.billingPeriodLabel}"
                            }

                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { onSelectPurchase(selectedOffer.tier) },
                                    enabled = !uiState.isPurchasing,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = SubModalTokens.SignalOrange,
                                        contentColor = SubModalTokens.CarbonObsidian
                                    ),
                                    modifier = Modifier.fillMaxWidth().height(50.dp)
                                ) {
                                    Text(
                                        text = ctaLabel,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 15.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Text(
                                    text = if (selectedOffer.tier == SubscriptionPlanTier.LIFETIME) {
                                        "One-time payment via Google Play. Want to test Pro first? Start a 14-day free trial on Monthly or Annual and cancel anytime."
                                    } else if (selectedOffer.hasFreeTrial) {
                                        "14-day free trial, then ${selectedOffer.formattedPrice} ${selectedOffer.billingPeriodLabel}. Auto-renews via Google Play unless canceled at least 24 hours before renewal."
                                    } else {
                                        "Billed ${selectedOffer.formattedPrice} ${selectedOffer.billingPeriodLabel} via Google Play. Auto-renews unless canceled at least 24 hours before renewal."
                                    },
                                    color = SubModalTokens.EtchedSlate,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp
                                )
                            }
                        }
                    }

                    // Footer actions (Restore Purchases & Privacy Policy)
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp, bottom = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = onRestorePurchases,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, SubModalTokens.SpecularHairline),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = "Restore Purchases",
                                    color = SubModalTokens.InstrumentAmber,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OutlinedButton(
                                onClick = onOpenPrivacyPolicy,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, SubModalTokens.SpecularHairline),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = "Privacy Policy",
                                    color = SubModalTokens.InstrumentGrey,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubscriptionTierOptionCard(
    offer: SubscriptionPlanOffer,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = if (selected) SubModalTokens.MachinedGraphite else SubModalTokens.CarbonObsidian,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) SubModalTokens.SignalOrange else SubModalTokens.SpecularHairline
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = offer.title,
                        color = SubModalTokens.PhosphorWhite,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    if (!offer.savingsBadge.isNullOrBlank()) {
                        Surface(
                            color = SubModalTokens.WarmAmberHairline,
                            shape = RoundedCornerShape(999.dp),
                            border = BorderStroke(1.dp, SubModalTokens.InstrumentAmber)
                        ) {
                            Text(
                                text = offer.savingsBadge!!,
                                color = SubModalTokens.InstrumentAmber,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                Text(
                    text = when {
                        offer.hasFreeTrial -> "${offer.trialDays}-Day Free Trial included"
                        offer.tier == SubscriptionPlanTier.LIFETIME -> "One-time purchase · Pay once, own forever"
                        else -> "Cancel anytime in Google Play"
                    },
                    color = if (offer.hasFreeTrial) SubModalTokens.InstrumentAmber else SubModalTokens.InstrumentGrey,
                    fontSize = 12.sp
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = offer.formattedPrice,
                    style = SubModalTokens.TabularStyle,
                    color = if (selected) SubModalTokens.SignalOrange else SubModalTokens.PhosphorWhite,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
                Text(
                    text = offer.billingPeriodLabel,
                    style = SubModalTokens.TabularStyle,
                    color = SubModalTokens.InstrumentGrey,
                    fontSize = 11.sp
                )
            }
        }
    }
}
