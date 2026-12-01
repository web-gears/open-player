package org.openplayer.automotive

import android.app.Activity
import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.openplayer.core.billing.AndroidPlayBillingBridge
import org.openplayer.core.billing.SubscriptionManager
import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.database.AndroidCatalogStorage
import org.openplayer.core.database.CatalogSyncState
import org.openplayer.core.database.OpenPlayerCatalogRepository
import org.openplayer.core.database.ServerConfigRepository
import org.openplayer.core.jam.PartyJamCoordinator
import org.openplayer.core.model.AudioStreamPreset
import org.openplayer.core.model.ProFeature
import org.openplayer.core.model.ReplayGainMode
import org.openplayer.core.model.ServerType
import org.openplayer.core.model.SubscriptionPlanTier
import org.openplayer.core.model.SubscriptionUiState
import org.openplayer.core.playback.PlaybackQueueController
import org.openplayer.core.playback.android.AndroidPeriodicSyncScheduler
import org.openplayer.core.playback.android.AndroidPlaybackStorage
import org.openplayer.core.playback.android.OpenPlayerMediaLibraryService
import org.openplayer.core.provider.DemoMusicProvider
import org.openplayer.core.provider.MusicServerProvider
import org.openplayer.core.provider.QuickConnectChallenge
import org.openplayer.core.provider.ServerConnectionConfig
import org.openplayer.core.provider.isDemo
import org.openplayer.core.provider.isDifferentServerFrom
import org.openplayer.core.provider.jellyfin.JellyfinMusicProvider
import org.openplayer.core.provider.navidrome.NavidromeMusicProvider
import org.openplayer.core.provider.isInsecurePublicHttpUrl
import org.openplayer.core.provider.normalizeServerUrl
import org.openplayer.core.provider.resolveProvider
import org.openplayer.core.provider.supportsPartyJam

internal enum class AutomotiveLaunchMode {
    SETUP,
    SETTINGS,
    SETTINGS_PARTY_JAM
}

internal fun resolveAutomotiveLaunchMode(
    action: String?,
    dataString: String?,
    openSetupExtra: Boolean,
    isConfigured: Boolean
): AutomotiveLaunchMode = when {
    openSetupExtra || !isConfigured -> AutomotiveLaunchMode.SETUP
    action == Intent.ACTION_VIEW && !dataString.isNullOrBlank() -> AutomotiveLaunchMode.SETTINGS_PARTY_JAM
    else -> AutomotiveLaunchMode.SETTINGS
}

/**
 * Parked-only Setup, Sign-In, and Settings Activity for Android Automotive OS (AAOS).
 *
 * Per Google Play AAOS media app quality guidelines (Parked Experiences):
 * - Media browsing, library views, and playback UI are rendered exclusively by the system OEM Media Center
 *   via [OpenPlayerMediaLibraryService].
 * - This Activity is marked `distractionOptimized="false"` and renders only setup, sign-in, and
 *   settings screens (including Car Party Jam setup inside Settings).
 */
class CarSignInAndJamActivity : Activity() {

    private val activityScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val jellyfinProvider = JellyfinMusicProvider()
    private val navidromeProvider = NavidromeMusicProvider()
    private val queueController: PlaybackQueueController get() = PlaybackQueueController.shared
    private val jamCoordinator: PartyJamCoordinator get() = sharedJamCoordinator

    private var stateObservationJob: Job? = null
    private var pollingJob: Job? = null
    private var syncClearJob: Job? = null
    private var settingsSyncStatusView: TextView? = null
    private var settingsSyncButton: Button? = null

    private var showSetupScreen = false
    private var openedSetupFromSettings = false
    private var pendingDisconnectConfirm = false
    private var showPartyJamSetup = false
    private var scrollToPartyJamOnRender = false
    private var isInitialSyncing = false
    private var statusBannerMessage: String? = null
    private var isSessionExpired = false
    private var isQuickConnectingInSettings = false
    private var quickConnectChallengeInSettings: QuickConnectChallenge? = null
    private var showAdvancedCache = false
    private var pendingClearTarget: String? = null
    private var activeLinkQrDialog: Dialog? = null
    private var subscriptionDialog: Dialog? = null
    private var subscriptionDialogRenderCallback: ((SubscriptionUiState, Boolean) -> Unit)? = null
    private var qrPollingJob: Job? = null

    private val scrollPositions = mutableMapOf<String, Int>()
    private var isRestoringScroll = false

    private var isServiceBound = false
    private val mediaServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) = Unit
        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }

    companion object {
        private val C_CARBON_OBSIDIAN = Color.parseColor("#0A0B0E")
        private val C_ANODIZED_CHARCOAL = Color.parseColor("#12141A")
        private val C_MACHINED_GRAPHITE = Color.parseColor("#1A1D26")
        private val C_SPECULAR_HAIRLINE = Color.parseColor("#262A36")
        private val C_WARM_HAIRLINE = Color.parseColor("#38261A")
        private val C_SIGNAL_ORANGE = Color.parseColor("#F97316")
        private val C_BURNT_AMBER = Color.parseColor("#EA580C")
        private val C_INSTRUMENT_AMBER = Color.parseColor("#FBBF24")
        private val C_CRIMSON_PULSE = Color.parseColor("#F43F5E")
        private val C_CRIMSON_SURFACE = Color.parseColor("#4C0519")
        private val C_PHOSPHOR_WHITE = Color.parseColor("#F8FAFC")
        private val C_INSTRUMENT_GREY = Color.parseColor("#94A3B8")
        private val C_ETCHED_SLATE = Color.parseColor("#64748B")

        private val sessionScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        private val sharedJamCoordinator = PartyJamCoordinator.shared
        private var isHostingStarted = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AndroidCatalogStorage.setup(this)
        AndroidPlaybackStorage.setup(this)
        AndroidPlayBillingBridge.setup(this)
        AndroidPeriodicSyncScheduler.schedule(this)
        runCatching {
            val serviceIntent = Intent(this, OpenPlayerMediaLibraryService::class.java)
            startService(serviceIntent)
            isServiceBound = bindService(serviceIntent, mediaServiceConnection, Context.BIND_AUTO_CREATE)
        }

        handleIntent(intent)
        renderCurrentState()

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ) {
                if (!popNavigationState()) finish()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        SubscriptionManager.shared.refreshEntitlements(isUserInitiated = false)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
        renderCurrentState()
    }

    private fun handleIntent(incomingIntent: Intent?) {
        val isConfigured = ServerConfigRepository.shared.activeConfig.value != null
        val mode = resolveAutomotiveLaunchMode(
            action = incomingIntent?.action,
            dataString = incomingIntent?.dataString,
            openSetupExtra = incomingIntent?.getBooleanExtra(OpenPlayerMediaLibraryService.EXTRA_OPEN_SETUP, false) == true,
            isConfigured = isConfigured
        )
        when (mode) {
            AutomotiveLaunchMode.SETUP -> {
                showSetupScreen = true
                openedSetupFromSettings = false
            }
            AutomotiveLaunchMode.SETTINGS_PARTY_JAM -> {
                showSetupScreen = false
                openedSetupFromSettings = false
                showPartyJamSetup = true
                scrollToPartyJamOnRender = true
            }
            AutomotiveLaunchMode.SETTINGS -> {
                showSetupScreen = false
                openedSetupFromSettings = false
            }
        }
    }

    private fun popNavigationState(): Boolean {
        if (subscriptionDialog?.isShowing == true) {
            subscriptionDialog?.dismiss()
            return true
        }
        if (activeLinkQrDialog?.isShowing == true) {
            activeLinkQrDialog?.dismiss()
            return true
        }
        val activeConfig = ServerConfigRepository.shared.activeConfig.value
        if (showSetupScreen && openedSetupFromSettings && activeConfig != null) {
            pollingJob?.cancel()
            pollingJob = null
            showSetupScreen = false
            openedSetupFromSettings = false
            renderCurrentState()
            return true
        }
        return false
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!popNavigationState()) {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        qrPollingJob?.cancel()
        qrPollingJob = null
        subscriptionDialogRenderCallback = null
        subscriptionDialog?.dismiss()
        subscriptionDialog = null
        activeLinkQrDialog?.dismiss()
        activeLinkQrDialog = null
        settingsSyncStatusView = null
        settingsSyncButton = null
        pollingJob?.cancel()
        syncClearJob?.cancel()
        stateObservationJob?.cancel()
        if (isServiceBound) {
            runCatching { unbindService(mediaServiceConnection) }
            isServiceBound = false
        }
        activityScope.cancel()
        super.onDestroy()
    }

    private fun exitToCarMediaCenter() {
        pollingJob?.cancel()
        CarMediaLauncherActivity.launchCarMediaCenter(this)
        finish()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun focusKey(view: View): String =
        "${view.javaClass.simpleName}|${view.contentDescription ?: (view as? TextView)?.text ?: ""}"

    private fun findFocusable(root: View, key: String): View? {
        if (root.isFocusable && root.visibility == View.VISIBLE && focusKey(root) == key) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                findFocusable(root.getChildAt(i), key)?.let { return it }
            }
        }
        return null
    }

    /**
     * Swaps the screen while keeping rotary/D-pad focus on the matching control.
     */
    private fun showScreen(root: View) {
        val previousKey = currentFocus?.takeIf { it.hasFocus() }?.let { focusKey(it) }
        setContentView(root)
        if (previousKey != null) {
            root.post { findFocusable(root, previousKey)?.requestFocus() }
        }
    }

    private fun cockpitSurface(
        fillColor: Int = C_ANODIZED_CHARCOAL,
        strokeColor: Int = C_SPECULAR_HAIRLINE,
        radiusDp: Int = 12,
        strokeWidthDp: Int = 1
    ): StateListDrawable {
        fun buildShape(strokeCol: Int, strokeW: Int) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(fillColor)
            if (strokeW > 0) {
                setStroke(dp(strokeW), strokeCol)
            }
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), buildShape(C_SIGNAL_ORANGE, 2))
            addState(intArrayOf(android.R.attr.state_pressed), buildShape(C_SIGNAL_ORANGE, 2))
            addState(intArrayOf(), buildShape(strokeColor, strokeWidthDp))
        }
    }

    private fun styleCockpitButton(
        button: Button,
        fillColor: Int,
        textColor: Int,
        strokeColor: Int = C_SPECULAR_HAIRLINE,
        radiusDp: Int = 12,
        minHeightDp: Int = 76
    ) {
        button.isAllCaps = false
        button.stateListAnimator = null
        button.setTextColor(textColor)
        button.background = cockpitSurface(
            fillColor = fillColor,
            strokeColor = strokeColor,
            radiusDp = radiusDp
        )
        button.minimumHeight = dp(minHeightDp)
        button.minHeight = dp(minHeightDp)
        button.setPadding(dp(20), dp(12), dp(20), dp(12))
    }

    private fun createCockpitCard(
        strokeColor: Int = C_SPECULAR_HAIRLINE,
        fillColor: Int = C_ANODIZED_CHARCOAL,
        radiusDp: Int = 12,
        marginBottomDp: Int = 20
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = cockpitSurface(
            fillColor = fillColor,
            strokeColor = strokeColor,
            radiusDp = radiusDp
        )
        setPadding(dp(24), dp(20), dp(24), dp(20))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            if (marginBottomDp > 0) setMargins(0, 0, 0, dp(marginBottomDp))
        }
    }

    private fun createHeaderBar(
        titleText: String,
        backContentDescription: String,
        badgeText: String? = null,
        onBackClick: () -> Unit
    ): LinearLayout {
        val headerBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_ANODIZED_CHARCOAL)
            setPadding(dp(28), dp(20), dp(28), dp(20))
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val backBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_arrow_back)
            setColorFilter(C_PHOSPHOR_WHITE)
            background = cockpitSurface(
                fillColor = C_MACHINED_GRAPHITE,
                strokeColor = C_SPECULAR_HAIRLINE,
                radiusDp = 12
            )
            minimumWidth = dp(76)
            minimumHeight = dp(76)
            layoutParams = LinearLayout.LayoutParams(dp(76), dp(76)).apply {
                setMargins(0, 0, dp(16), 0)
            }
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = backContentDescription
            setOnClickListener { onBackClick() }
        }
        val titleView = TextView(this).apply {
            text = titleText
            textSize = 32f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(backBtn)
        titleRow.addView(titleView)

        if (!badgeText.isNullOrBlank()) {
            titleRow.addView(TextView(this).apply {
                text = badgeText
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                setTextColor(C_INSTRUMENT_AMBER)
                background = cockpitSurface(
                    fillColor = C_MACHINED_GRAPHITE,
                    strokeColor = C_SPECULAR_HAIRLINE,
                    radiusDp = 999
                )
                setPadding(dp(20), dp(12), dp(20), dp(12))
            })
        }

        headerBar.addView(titleRow)
        return headerBar
    }

    private fun friendlyErrorMessage(err: Throwable): String {
        val raw = (err.message ?: "").lowercase()
        val msg = when {
            "401" in raw || "unauthorized" in raw || "password" in raw || "invalid" in raw ->
                "Authentication failed. Verify your username and password or approve QuickConnect."
            "cleartext" in raw ->
                "Cleartext HTTP blocked. Use https:// or verify local network server address."
            "ssl" in raw || "cert" in raw ->
                "TLS certificate error. Check server HTTPS configuration or use local LAN HTTP."
            "connect" in raw || "refused" in raw || "timeout" in raw || "unreachable" in raw || "host" in raw ->
                "Cannot reach server. Verify the URL/port and confirm the car has network access."
            else ->
                "Connection error. Verify server address and network connectivity, then try again."
        }
        return if (msg.length <= 120) msg else msg.take(117) + "..."
    }

    private fun generateQrBitmap(content: String, sizePx: Int): Bitmap {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val bitMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val width = bitMatrix.width
        val height = bitMatrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val offset = y * width
            for (x in 0 until width) {
                pixels[offset + x] = if (bitMatrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }

    private fun ensureJamHosting(config: ServerConnectionConfig, forceRestart: Boolean = false) {
        if (!config.supportsPartyJam) return
        if (isHostingStarted && jamCoordinator.jamState.value.isActive && !forceRestart) return
        isHostingStarted = true
        sessionScope.launch {
            val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
            val res = jamCoordinator.startHostingJam(provider, config)
            if (res.isFailure) {
                isHostingStarted = false
            }
        }
    }

    private fun startObservingState() {
        if (stateObservationJob != null) return
        stateObservationJob = activityScope.launch {
            launch {
                var lastIsActive = jamCoordinator.jamState.value.isActive
                var lastGuestCount = jamCoordinator.jamState.value.guestCount
                var lastGuestNames = jamCoordinator.jamState.value.participants.filter { !it.isHost }.map { it.userId }
                var lastQrDeepLinkUri = jamCoordinator.jamState.value.qrDeepLinkUri
                var lastJamGroupId = jamCoordinator.jamState.value.jamGroupId
                jamCoordinator.jamState.collect { jam ->
                    val currentGuests = jam.participants.filter { !it.isHost }.map { it.userId }
                    if (jam.isActive != lastIsActive ||
                        jam.guestCount != lastGuestCount ||
                        currentGuests != lastGuestNames ||
                        jam.qrDeepLinkUri != lastQrDeepLinkUri ||
                        jam.jamGroupId != lastJamGroupId
                    ) {
                        lastIsActive = jam.isActive
                        lastGuestCount = jam.guestCount
                        lastGuestNames = currentGuests
                        lastQrDeepLinkUri = jam.qrDeepLinkUri
                        lastJamGroupId = jam.jamGroupId
                        val currentConfig = ServerConfigRepository.shared.activeConfig.value
                        if (currentConfig != null && !showSetupScreen) {
                            renderSettingsScreen(currentConfig)
                        }
                    }
                }
            }
            launch {
                var lastProgress = -1
                DualTierCacheManager.shared.activeDownloads.collect { downloads ->
                    val signature = downloads.size * 100_000 + downloads.values.sumOf { it.completedTracks }
                    if (lastProgress != -1 && signature != lastProgress) {
                        val currentConfig = ServerConfigRepository.shared.activeConfig.value
                        if (currentConfig != null && !showSetupScreen) {
                            renderSettingsScreen(currentConfig)
                        }
                    }
                    lastProgress = signature
                }
            }
            launch {
                var wasSyncing = OpenPlayerCatalogRepository.shared.syncState.value.isSyncing
                var lastCompletedAt = 0L
                OpenPlayerCatalogRepository.shared.syncState.collect { sync ->
                    val transitionedFromSyncing = wasSyncing && !sync.isSyncing
                    wasSyncing = sync.isSyncing
                    if (!sync.isSyncing &&
                        sync.completedAtEpochMs > 0L &&
                        sync.completedAtEpochMs != lastCompletedAt &&
                        !sync.lastResultMessage.isNullOrBlank()
                    ) {
                        lastCompletedAt = sync.completedAtEpochMs
                        syncClearJob?.cancel()
                        syncClearJob = activityScope.launch {
                            delay(4000)
                            OpenPlayerCatalogRepository.shared.clearSyncResultMessage()
                            settingsSyncStatusView?.visibility = View.GONE
                        }
                    }
                    val currentConfig = ServerConfigRepository.shared.activeConfig.value
                    if (currentConfig != null && !showSetupScreen) {
                        applySyncStateToSettingsViews(sync, currentConfig)
                        if (isInitialSyncing || transitionedFromSyncing) {
                            renderSettingsScreen(currentConfig)
                        }
                    }
                }
            }
            launch {
                var lastPro = SubscriptionManager.shared.isPro.value
                var lastQrFallback = SubscriptionManager.shared.state.value.requiresPhoneQrFallback
                var lastPurchasing = SubscriptionManager.shared.state.value.isPurchasing
                var lastOffersSig = SubscriptionManager.shared.state.value.offers.joinToString("|") {
                    "${it.tier}:${it.formattedPrice}:${it.hasFreeTrial}"
                }
                var lastStatus = SubscriptionManager.shared.state.value.statusMessage
                var lastError = SubscriptionManager.shared.state.value.errorMessage
                SubscriptionManager.shared.state.collect { subState ->
                    val offersSig = subState.offers.joinToString("|") {
                        "${it.tier}:${it.formattedPrice}:${it.hasFreeTrial}"
                    }
                    val changed = subState.isPro != lastPro ||
                        subState.requiresPhoneQrFallback != lastQrFallback ||
                        subState.isPurchasing != lastPurchasing ||
                        offersSig != lastOffersSig ||
                        subState.statusMessage != lastStatus ||
                        subState.errorMessage != lastError
                    val newlyUnlocked = !lastPro && subState.isPro
                    val newlyEnteredQr = !lastQrFallback && subState.requiresPhoneQrFallback
                    lastPro = subState.isPro
                    lastQrFallback = subState.requiresPhoneQrFallback
                    lastPurchasing = subState.isPurchasing
                    lastOffersSig = offersSig
                    lastStatus = subState.statusMessage
                    lastError = subState.errorMessage

                    if (newlyUnlocked) {
                        qrPollingJob?.cancel()
                        qrPollingJob = null
                        if (subscriptionDialog?.isShowing == true) {
                            subscriptionDialog?.dismiss()
                        }
                        statusBannerMessage = "OpenPlayer Pro unlocked! All cockpit & audio features are active."
                    } else if (changed && subscriptionDialog?.isShowing == true) {
                        subscriptionDialogRenderCallback?.invoke(subState, newlyEnteredQr)
                    }

                    val currentConfig = ServerConfigRepository.shared.activeConfig.value
                    if (currentConfig != null && !showSetupScreen && (newlyUnlocked || (changed && subscriptionDialog?.isShowing != true))) {
                        renderSettingsScreen(currentConfig)
                    }
                }
            }
        }
    }

    private fun checkSessionValidity(config: ServerConnectionConfig) {
        activityScope.launch {
            val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
            val isValid = provider.validateSession(config).getOrDefault(true)
            val changed = (isSessionExpired != !isValid)
            isSessionExpired = !isValid
            if (!isValid) {
                statusBannerMessage = "Server session expired (HTTP 401). Please re-authenticate your account."
                if (changed && !showSetupScreen) renderSettingsScreen(config)
            } else if (changed) {
                if (statusBannerMessage?.contains("401") == true) {
                    statusBannerMessage = null
                }
                if (!showSetupScreen) renderSettingsScreen(config)
            }
        }
    }

    private fun renderCurrentState() {
        pollingJob?.cancel()
        val currentConfig = ServerConfigRepository.shared.activeConfig.value
        if (currentConfig == null || showSetupScreen) {
            settingsSyncStatusView = null
            settingsSyncButton = null
            renderSetupScreen()
        } else {
            startObservingState()
            checkSessionValidity(currentConfig)
            val needsInitialSync = OpenPlayerCatalogRepository.shared.getTracks().isEmpty()
            isInitialSyncing = needsInitialSync
            renderSettingsScreen(currentConfig)
            if (needsInitialSync) {
                activityScope.launch {
                    val provider = currentConfig.resolveProvider(jellyfinProvider, navidromeProvider)
                    val res = OpenPlayerCatalogRepository.shared.syncWithServer(provider, currentConfig)
                    isInitialSyncing = false
                    if (!showSetupScreen) {
                        if (res.isFailure) {
                            statusBannerMessage = res.exceptionOrNull()?.let { friendlyErrorMessage(it) }
                        }
                        renderSettingsScreen(currentConfig)
                    }
                }
            }
        }
    }

    private fun applySyncStateToSettingsViews(
        syncState: CatalogSyncState,
        config: ServerConnectionConfig
    ) {
        val statusView = settingsSyncStatusView
        if (statusView != null) {
            when {
                syncState.isSyncing -> {
                    statusView.visibility = View.VISIBLE
                    statusView.setTextColor(C_INSTRUMENT_AMBER)
                    statusView.text = syncState.phase.ifBlank { "Syncing with ${config.providerType.name}..." }
                }
                !syncState.lastResultMessage.isNullOrBlank() -> {
                    statusView.visibility = View.VISIBLE
                    statusView.setTextColor(if (syncState.isError) C_CRIMSON_PULSE else C_INSTRUMENT_AMBER)
                    statusView.text = syncState.lastResultMessage
                }
                else -> {
                    statusView.visibility = View.GONE
                }
            }
        }
        val syncBtn = settingsSyncButton
        if (syncBtn != null) {
            syncBtn.text = if (syncState.isSyncing) "Syncing Library..." else "Sync Library Now"
            syncBtn.isEnabled = !syncState.isSyncing
            styleCockpitButton(
                button = syncBtn,
                fillColor = if (syncState.isSyncing) C_MACHINED_GRAPHITE else C_BURNT_AMBER,
                textColor = if (syncState.isSyncing) C_INSTRUMENT_GREY else C_PHOSPHOR_WHITE,
                strokeColor = if (syncState.isSyncing) C_SPECULAR_HAIRLINE else C_BURNT_AMBER,
                radiusDp = 12,
                minHeightDp = 76
            )
        }
    }

    // =========================================================================
    // 1. PARKED SETTINGS VIEW (with integrated Car Party Jam Setup)
    // =========================================================================

    private fun renderSettingsScreen(config: ServerConnectionConfig) {
        val repo = OpenPlayerCatalogRepository.shared
        val tracks = repo.getTracks().size
        val albums = repo.getAlbums().size
        val artists = repo.getArtists().size

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_CARBON_OBSIDIAN)
        }

        val badgeLabel = if (config.isDemo) "Demo Mode" else config.providerType.displayName
        rootLayout.addView(
            createHeaderBar(
                titleText = "OpenPlayer Settings",
                backContentDescription = "Exit to Car Media Center",
                badgeText = badgeLabel,
                onBackClick = { exitToCarMediaCenter() }
            )
        )

        rootLayout.addView(View(this).apply {
            setBackgroundColor(C_SPECULAR_HAIRLINE)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        })

        val scrollContent = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            isFillViewport = true
            viewTreeObserver.addOnScrollChangedListener {
                if (!isRestoringScroll && isAttachedToWindow && height > 0) {
                    scrollPositions["SETTINGS"] = scrollY
                }
            }
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(20), dp(28), dp(28))
        }

        if (isInitialSyncing) {
            val syncBanner = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = cockpitSurface(
                    fillColor = C_ANODIZED_CHARCOAL,
                    strokeColor = C_INSTRUMENT_AMBER,
                    radiusDp = 12
                )
                setPadding(dp(20), dp(16), dp(20), dp(16))
                minimumHeight = dp(76)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, dp(16)) }
            }
            syncBanner.addView(TextView(this).apply {
                text = "Syncing music catalog from ${config.serverName}..."
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                setTextColor(C_INSTRUMENT_AMBER)
            })
            layout.addView(syncBanner)
        }

        statusBannerMessage?.let { errText ->
            val errCard = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = cockpitSurface(
                    fillColor = C_CRIMSON_SURFACE,
                    strokeColor = C_CRIMSON_PULSE,
                    radiusDp = 12
                )
                setPadding(dp(20), dp(14), dp(20), dp(14))
                minimumHeight = dp(76)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, dp(16)) }
            }
            errCard.addView(TextView(this).apply {
                text = errText
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                setTextColor(C_PHOSPHOR_WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(0, 0, dp(16), 0)
                }
            })
            errCard.addView(Button(this).apply {
                text = "Dismiss"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = C_MACHINED_GRAPHITE,
                    textColor = C_PHOSPHOR_WHITE,
                    strokeColor = C_SPECULAR_HAIRLINE
                )
                setOnClickListener {
                    statusBannerMessage = null
                    renderSettingsScreen(config)
                }
            })
            layout.addView(errCard)
        }

        val subState = SubscriptionManager.shared.state.value
        val isPro = subState.isPro

        // =====================================================================
        // OPENPLAYER PRO BANNER CARD
        // =====================================================================
        val proCard = createCockpitCard(
            strokeColor = if (isPro) C_INSTRUMENT_AMBER else C_WARM_HAIRLINE
        )
        proCard.addView(createProSectionHeaderRow("OpenPlayer Pro", isPro) {
            showSubscriptionModal()
        })
        if (!isPro) {
            proCard.addView(TextView(this).apply {
                text = "Unlock Party Jam (Jellyfin), Auto-Add to Queue, Smart Crossfade & ReplayGain (14-day free trial)."
                textSize = 24f
                setTextColor(C_INSTRUMENT_GREY)
                setPadding(0, dp(6), 0, dp(16))
            })
            proCard.addView(Button(this).apply {
                text = "View Pro Plans & Start Free Trial"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = C_BURNT_AMBER,
                    textColor = C_PHOSPHOR_WHITE,
                    strokeColor = C_SIGNAL_ORANGE
                )
                setOnClickListener { showSubscriptionModal() }
            })
            proCard.setOnClickListener { showSubscriptionModal() }
        } else {
            val activePlanLabel = when (subState.entitlement.activeTier) {
                SubscriptionPlanTier.MONTHLY -> "Monthly Pro"
                SubscriptionPlanTier.ANNUAL -> "Annual Pro"
                SubscriptionPlanTier.LIFETIME -> "Lifetime Pro"
                null -> "Active Pro License"
            }
            proCard.addView(TextView(this).apply {
                text = "$activePlanLabel active on this Google account."
                textSize = 24f
                setTextColor(C_INSTRUMENT_AMBER)
                setPadding(0, dp(6), 0, dp(16))
            })
            val activeActionsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            activeActionsRow.addView(Button(this).apply {
                text = "View Plans"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = C_MACHINED_GRAPHITE,
                    textColor = C_PHOSPHOR_WHITE,
                    strokeColor = C_SPECULAR_HAIRLINE
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (subState.entitlement.activeTier != SubscriptionPlanTier.LIFETIME) {
                        setMargins(0, 0, dp(16), 0)
                    }
                }
                setOnClickListener { showSubscriptionModal() }
            })
            if (subState.entitlement.activeTier != SubscriptionPlanTier.LIFETIME) {
                activeActionsRow.addView(Button(this).apply {
                    text = "Manage Subscription"
                    textSize = 24f
                    setTypeface(null, Typeface.BOLD)
                    styleCockpitButton(
                        button = this,
                        fillColor = C_MACHINED_GRAPHITE,
                        textColor = C_INSTRUMENT_AMBER,
                        strokeColor = C_WARM_HAIRLINE
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        openExternalUrlOrShowQrModal(
                            "Manage Subscription",
                            AutomotiveExternalLinks.MANAGE_SUBSCRIPTIONS_URL
                        )
                    }
                })
            }
            proCard.addView(activeActionsRow)
        }
        layout.addView(proCard)

        if (config.isDemo) {
            val demoNoticeCard = createCockpitCard(strokeColor = C_SIGNAL_ORANGE)
            demoNoticeCard.addView(TextView(this).apply {
                text = "Demo Mode Active (Sample Music)"
                textSize = 28f
                setTypeface(null, Typeface.BOLD)
                setTextColor(C_SIGNAL_ORANGE)
            })
            demoNoticeCard.addView(TextView(this).apply {
                text = "You are currently previewing OpenPlayer with bundled offline sample music. Connect your self-hosted Jellyfin or Navidrome server anytime."
                textSize = 24f
                setTextColor(C_INSTRUMENT_GREY)
                setPadding(0, dp(6), 0, dp(14))
            })
            demoNoticeCard.addView(Button(this).apply {
                text = "Connect Your Music Server (Setup)"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = C_SIGNAL_ORANGE,
                    textColor = C_CARBON_OBSIDIAN,
                    strokeColor = C_BURNT_AMBER
                )
                setOnClickListener {
                    showSetupScreen = true
                    openedSetupFromSettings = true
                    renderCurrentState()
                }
            })
            layout.addView(demoNoticeCard)
        }

        // Server Status & Re-authentication Card
        val serverCard = createCockpitCard()
        serverCard.addView(TextView(this).apply {
            text = config.serverName
            textSize = 32f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
        })
        serverCard.addView(TextView(this).apply {
            text = "${config.providerType.name} • ${config.baseUrl} • ${config.username}"
            textSize = 24f
            setTextColor(C_INSTRUMENT_AMBER)
            setPadding(0, dp(4), 0, dp(12))
        })
        serverCard.addView(TextView(this).apply {
            text = "Offline Index: $tracks Tracks • $albums Albums • $artists Artists"
            textSize = 24f
            fontFeatureSettings = "tnum"
            setTextColor(C_INSTRUMENT_GREY)
        })

        if (isSessionExpired) {
            val expiredCard = createCockpitCard(
                strokeColor = C_CRIMSON_PULSE,
                fillColor = C_CRIMSON_SURFACE,
                marginBottomDp = 0
            ).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, dp(16), 0, 0) }
            }
            expiredCard.addView(TextView(this).apply {
                text = "Session Expired (HTTP 401)"
                textSize = 28f
                setTypeface(null, Typeface.BOLD)
                setTextColor(C_PHOSPHOR_WHITE)
            })
            expiredCard.addView(TextView(this).apply {
                text = if (config.supportsPartyJam) {
                    "Authentication token expired on ${config.providerType.displayName}. Re-authenticate to host Car Jam and sync."
                } else {
                    "Authentication token expired on ${config.providerType.displayName}. Re-authenticate to resume syncing and playback."
                }
                textSize = 22f
                setTextColor(C_PHOSPHOR_WHITE)
                setPadding(0, dp(4), 0, dp(12))
            })

            if (config.providerType == ServerType.JELLYFIN) {
                val qcCodeView = TextView(this).apply {
                    textSize = 44f
                    fontFeatureSettings = "tnum"
                    setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                    setTextColor(C_INSTRUMENT_AMBER)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(12), 0, dp(12))
                    visibility = if (quickConnectChallengeInSettings != null) View.VISIBLE else View.GONE
                    text = quickConnectChallengeInSettings?.code.orEmpty()
                }
                val qcStatusView = TextView(this).apply {
                    textSize = 20f
                    setTextColor(C_INSTRUMENT_AMBER)
                    gravity = Gravity.CENTER
                    setPadding(0, 0, 0, dp(12))
                    visibility = if (quickConnectChallengeInSettings != null) View.VISIBLE else View.GONE
                    text = "Enter this code in Jellyfin (User Profile → Quick Connect) to approve..."
                }
                val qcBtn = Button(this).apply {
                    text = if (isQuickConnectingInSettings) "Cancel QuickConnect" else "1-Tap QuickConnect Re-Authentication"
                    textSize = 24f
                    setTypeface(null, Typeface.BOLD)
                    styleCockpitButton(
                        button = this,
                        fillColor = if (isQuickConnectingInSettings) C_MACHINED_GRAPHITE else C_SIGNAL_ORANGE,
                        textColor = if (isQuickConnectingInSettings) C_PHOSPHOR_WHITE else C_CARBON_OBSIDIAN,
                        strokeColor = C_BURNT_AMBER
                    )
                    setOnClickListener {
                        if (isQuickConnectingInSettings) {
                            pollingJob?.cancel()
                            pollingJob = null
                            isQuickConnectingInSettings = false
                            quickConnectChallengeInSettings = null
                            renderSettingsScreen(config)
                        } else {
                            isQuickConnectingInSettings = true
                            activityScope.launch {
                                val devId = ServerConfigRepository.shared.resolveDeviceId("openplayer-automotive")
                                val res = jellyfinProvider.initiateQuickConnect(
                                    baseUrl = config.baseUrl,
                                    deviceId = devId,
                                    deviceName = "OpenPlayer Automotive"
                                )
                                res.fold(
                                    onSuccess = { challenge ->
                                        quickConnectChallengeInSettings = challenge
                                        renderSettingsScreen(config)
                                        pollingJob?.cancel()
                                        pollingJob = activityScope.launch {
                                            while (isActive) {
                                                delay(3000)
                                                val poll = jellyfinProvider.pollQuickConnect(
                                                    baseUrl = config.baseUrl,
                                                    secret = challenge.secret,
                                                    deviceId = devId,
                                                    deviceName = "OpenPlayer Automotive"
                                                )
                                                val auth = poll.getOrNull()
                                                if (auth != null) {
                                                    isSessionExpired = false
                                                    isQuickConnectingInSettings = false
                                                    quickConnectChallengeInSettings = null
                                                    statusBannerMessage = null
                                                    val finalConfig = auth.copy(preferCustomUi = false)
                                                    ServerConfigRepository.shared.setServerConfig(finalConfig)
                                                    if (isHostingStarted) {
                                                        ensureJamHosting(finalConfig, forceRestart = true)
                                                    }
                                                    renderSettingsScreen(finalConfig)
                                                    break
                                                }
                                            }
                                        }
                                    },
                                    onFailure = { err ->
                                        isQuickConnectingInSettings = false
                                        statusBannerMessage = friendlyErrorMessage(err)
                                        renderSettingsScreen(config)
                                    }
                                )
                            }
                        }
                    }
                }
                expiredCard.addView(qcCodeView)
                expiredCard.addView(qcStatusView)
                expiredCard.addView(qcBtn)
            }
            serverCard.addView(expiredCard)
        }
        layout.addView(serverCard)

        // Library Sync Controls
        val statusView = TextView(this).apply {
            textSize = 24f
            fontFeatureSettings = "tnum"
            setPadding(0, dp(4), 0, dp(12))
            gravity = Gravity.CENTER
        }
        settingsSyncStatusView = statusView
        layout.addView(statusView)

        val syncBtn = Button(this).apply {
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
        }
        settingsSyncButton = syncBtn
        applySyncStateToSettingsViews(repo.syncState.value, config)
        syncBtn.setOnClickListener {
            if (repo.syncState.value.isSyncing) return@setOnClickListener
            activityScope.launch(Dispatchers.IO) {
                val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
                val res = repo.syncWithServer(provider, config, forceFullSync = true)
                res.onFailure { err ->
                    val errStr = err.message.orEmpty()
                    if ("401" in errStr || "unauthorized" in errStr.lowercase()) {
                        withContext(Dispatchers.Main) {
                            isSessionExpired = true
                            statusBannerMessage = "Server session expired (HTTP 401). Please re-authenticate your account."
                            renderSettingsScreen(config)
                        }
                    }
                }
            }
        }
        layout.addView(syncBtn)
        layout.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(20)) })

        // =====================================================================
        // CAR PARTY JAM SETUP (Hosted within Settings — Pro Feature)
        // =====================================================================
        val isJamSupported = config.supportsPartyJam
        val jamCard = createCockpitCard(strokeColor = if (!isJamSupported || isPro) C_SPECULAR_HAIRLINE else C_WARM_HAIRLINE)
        val jamState = jamCoordinator.jamState.value
        val guests = jamState.participants.filter { !it.isHost }
        val guestCount = guests.size

        if (isJamSupported) {
            jamCard.addView(createProSectionHeaderRow("Car Party Jam Setup", isPro) {
                showSubscriptionModal(ProFeature.PARTY_JAM)
            })
            if (!isPro && !jamState.isActive) {
                jamCard.setOnClickListener { showSubscriptionModal(ProFeature.PARTY_JAM) }
            }
        } else {
            jamCard.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@CarSignInAndJamActivity).apply {
                    text = "Car Party Jam Setup"
                    textSize = 32f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(C_PHOSPHOR_WHITE)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(0, 0, dp(16), 0)
                    }
                })
                addView(createNeutralBadgeView("JELLYFIN ONLY"))
            })
        }
        jamCard.addView(TextView(this).apply {
            text = when {
                !isJamSupported ->
                    "Party Jam hosting requires a Jellyfin server. Navidrome / Subsonic servers are not supported yet."
                !isPro ->
                    "OpenPlayer Pro required to host. Passengers scan a QR code to control the car queue for free."
                jamState.isActive && guestCount > 0 ->
                    "Hosting active • $guestCount ${if (guestCount == 1) "guest" else "guests"} connected to the Media Center queue."
                jamState.isActive ->
                    "Hosting active • Waiting for passengers to scan the QR code."
                else ->
                    "Start a collaborative Car Jam session and share a QR code so passengers can add tracks from their phones."
            }
            textSize = 22f
            fontFeatureSettings = "tnum"
            setTextColor(if (isJamSupported && jamState.isActive) C_INSTRUMENT_AMBER else C_INSTRUMENT_GREY)
            setPadding(0, dp(4), 0, dp(16))
        })

        val jamActionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val jamToggleBtn = Button(this).apply {
            text = when {
                !isJamSupported -> "Unavailable on Navidrome (Jellyfin Only)"
                !isPro -> "Unlock Party Jam (Pro)"
                showPartyJamSetup -> "Hide Party Jam QR Code"
                else -> "Host Car Party Jam (Show QR Code)"
            }
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            if (!isJamSupported) {
                isEnabled = false
                alpha = 0.55f
                styleCockpitButton(
                    button = this,
                    fillColor = C_MACHINED_GRAPHITE,
                    textColor = C_INSTRUMENT_GREY,
                    strokeColor = C_SPECULAR_HAIRLINE
                )
            } else {
                styleCockpitButton(
                    button = this,
                    fillColor = if (isPro) C_MACHINED_GRAPHITE else C_BURNT_AMBER,
                    textColor = if (isPro) C_INSTRUMENT_AMBER else C_PHOSPHOR_WHITE,
                    strokeColor = if (isPro) C_WARM_HAIRLINE else C_SIGNAL_ORANGE
                )
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (jamState.isActive) setMargins(0, 0, dp(16), 0)
            }
        }
        jamActionsRow.addView(jamToggleBtn)

        if (jamState.isActive) {
            jamActionsRow.addView(Button(this).apply {
                text = "Stop Jam"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = C_CRIMSON_SURFACE,
                    textColor = C_PHOSPHOR_WHITE,
                    strokeColor = C_CRIMSON_PULSE
                )
                setOnClickListener {
                    activityScope.launch {
                        jamCoordinator.leaveOrEndJam()
                        isHostingStarted = false
                        showPartyJamSetup = false
                        renderSettingsScreen(config)
                    }
                }
            })
        }
        jamCard.addView(jamActionsRow)

        val qrContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = cockpitSurface(
                fillColor = C_MACHINED_GRAPHITE,
                strokeColor = C_WARM_HAIRLINE,
                radiusDp = 16
            )
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = if (showPartyJamSetup && isJamSupported) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(16), 0, 0) }
        }
        qrContainer.addView(TextView(this).apply {
            text = "Scan with Phone to Join Car Jam"
            textSize = 28f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        })
        qrContainer.addView(TextView(this).apply {
            text = "Passengers scan to join the car queue. Share only with people you trust with your Jellyfin session."
            textSize = 22f
            setTextColor(C_INSTRUMENT_GREY)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(16))
        })

        val screenWidthDp = resources.configuration.screenWidthDp
        val qrSizeDp = if (screenWidthDp > 0) {
            minOf(420, maxOf(300, screenWidthDp - 140))
        } else {
            400
        }

        val qrImageView = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(qrSizeDp), dp(qrSizeDp)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            background = cockpitSurface(
                fillColor = Color.WHITE,
                strokeColor = C_INSTRUMENT_AMBER,
                radiusDp = 16,
                strokeWidthDp = 2
            )
            setPadding(dp(16), dp(16), dp(16), dp(16))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val jamLiveReadout = TextView(this).apply {
            textSize = 22f
            fontFeatureSettings = "tnum"
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(C_INSTRUMENT_AMBER)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(16))
        }
        val refreshQrBtn = Button(this).apply {
            text = "Refresh Jam QR Session"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_ANODIZED_CHARCOAL,
                textColor = C_INSTRUMENT_AMBER,
                strokeColor = C_INSTRUMENT_AMBER
            )
        }
        qrContainer.addView(qrImageView)
        qrContainer.addView(jamLiveReadout)
        qrContainer.addView(refreshQrBtn)

        fun populateQrCode() {
            if (isSessionExpired) {
                qrImageView.visibility = View.GONE
                refreshQrBtn.visibility = View.GONE
                jamLiveReadout.text = "Session Expired (HTTP 401) • Re-authenticate your server account above to host Car Jam."
                jamLiveReadout.setTextColor(C_CRIMSON_PULSE)
                return
            }
            ensureJamHosting(config)
            val qrUri = jamCoordinator.jamState.value.qrDeepLinkUri
            if (qrUri.isNullOrBlank()) {
                qrImageView.visibility = View.GONE
                refreshQrBtn.visibility = View.VISIBLE
                jamLiveReadout.setTextColor(C_INSTRUMENT_AMBER)
                jamLiveReadout.text = "Starting Car Party Jam session..."
                return
            }
            qrImageView.visibility = View.VISIBLE
            refreshQrBtn.visibility = View.VISIBLE
            jamLiveReadout.setTextColor(C_INSTRUMENT_AMBER)
            val qrPixelSize = maxOf(512, dp(qrSizeDp))
            qrImageView.setImageBitmap(generateQrBitmap(qrUri, qrPixelSize))
            val currentGuests = jamCoordinator.jamState.value.participants.filter { !it.isHost }
            val currentGuestCount = currentGuests.size
            val guestSummary = if (currentGuests.isNotEmpty()) {
                " (${currentGuests.joinToString(", ") { "${it.userName} (${it.deviceName})" }})"
            } else {
                ""
            }
            jamLiveReadout.text = if (currentGuestCount > 0) {
                "Host Active • $currentGuestCount ${if (currentGuestCount == 1) "Guest" else "Guests"} Connected$guestSummary • Audio Output: Car Media Center"
            } else {
                "Host Active • No Guests Connected • Audio Output: Car Media Center"
            }
        }

        if (showPartyJamSetup && isJamSupported) {
            populateQrCode()
        }
        if (showPartyJamSetup && scrollToPartyJamOnRender) {
            scrollToPartyJamOnRender = false
            jamCard.post {
                scrollContent.smoothScrollTo(0, maxOf(0, jamCard.top - dp(16)))
            }
        }

        refreshQrBtn.setOnClickListener {
            checkSessionValidity(config)
            jamLiveReadout.text = "Refreshing Jam QR session..."
            ensureJamHosting(config, forceRestart = true)
        }

        jamToggleBtn.setOnClickListener {
            if (!isJamSupported) return@setOnClickListener
            if (!isPro) {
                showSubscriptionModal(ProFeature.PARTY_JAM)
                return@setOnClickListener
            }
            showPartyJamSetup = !showPartyJamSetup
            if (showPartyJamSetup) {
                scrollToPartyJamOnRender = true
                ensureJamHosting(config)
            }
            renderSettingsScreen(config)
        }
        jamCard.addView(qrContainer)
        layout.addView(jamCard)

        // =====================================================================
        // AUTO-ADD TO QUEUE (Pro Feature)
        // =====================================================================
        val queueBehavior = queueController.queueBehaviorConfig.value
        val effectiveAutoAdd = isPro && queueBehavior.autoAddToQueueEnabled
        val effectiveAutoPlay = effectiveAutoAdd && queueBehavior.autoPlayAddedTrack

        val autoAddCard = createCockpitCard(strokeColor = if (isPro) C_SPECULAR_HAIRLINE else C_WARM_HAIRLINE)
        autoAddCard.addView(createProSectionHeaderRow("Auto-Add to Queue", isPro) {
            showSubscriptionModal(ProFeature.AUTO_ADD_TO_QUEUE)
        })
        if (!isPro) {
            autoAddCard.setOnClickListener { showSubscriptionModal(ProFeature.AUTO_ADD_TO_QUEUE) }
        }
        autoAddCard.addView(TextView(this).apply {
            text = "Tapping a track while playing or paused queues it next without losing your queue."
            textSize = 22f
            setTextColor(C_INSTRUMENT_GREY)
            setPadding(0, dp(4), 0, dp(16))
        })

        autoAddCard.addView(Button(this).apply {
            text = when {
                !isPro -> "Auto-Add to Queue (Pro)"
                effectiveAutoAdd -> "Auto-Add to Queue: ON"
                else -> "Auto-Add to Queue: OFF"
            }
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = if (effectiveAutoAdd) C_SIGNAL_ORANGE else C_MACHINED_GRAPHITE,
                textColor = if (effectiveAutoAdd) C_CARBON_OBSIDIAN else C_PHOSPHOR_WHITE,
                strokeColor = if (effectiveAutoAdd) C_BURNT_AMBER else C_SPECULAR_HAIRLINE
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(14)) }
            setOnClickListener {
                if (!isPro) {
                    showSubscriptionModal(ProFeature.AUTO_ADD_TO_QUEUE)
                } else {
                    queueController.updateQueueBehaviorConfig(
                        queueBehavior.copy(autoAddToQueueEnabled = !queueBehavior.autoAddToQueueEnabled)
                    )
                    renderSettingsScreen(config)
                }
            }
        })

        val autoPlayButtonActive = !isPro || queueBehavior.autoAddToQueueEnabled
        autoAddCard.addView(TextView(this).apply {
            text = if (isPro && !queueBehavior.autoAddToQueueEnabled) {
                "Enable Auto-Add above to play newly added tracks immediately."
            } else {
                "Play the added track right away, then continue the rest of your queue."
            }
            textSize = 20f
            setTextColor(if (autoPlayButtonActive) C_INSTRUMENT_GREY else C_ETCHED_SLATE)
            setPadding(dp(12), 0, 0, dp(10))
        })
        autoAddCard.addView(Button(this).apply {
            text = when {
                !isPro -> "Auto-Play Added Track (Pro)"
                effectiveAutoPlay -> "Auto-Play Added Track: ON"
                else -> "Auto-Play Added Track: OFF"
            }
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            isEnabled = autoPlayButtonActive
            styleCockpitButton(
                button = this,
                fillColor = when {
                    effectiveAutoPlay -> C_SIGNAL_ORANGE
                    autoPlayButtonActive -> C_MACHINED_GRAPHITE
                    else -> C_ANODIZED_CHARCOAL
                },
                textColor = when {
                    effectiveAutoPlay -> C_CARBON_OBSIDIAN
                    autoPlayButtonActive -> C_PHOSPHOR_WHITE
                    else -> C_ETCHED_SLATE
                },
                strokeColor = if (effectiveAutoPlay) C_BURNT_AMBER else C_SPECULAR_HAIRLINE
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), 0, 0, 0) }
            setOnClickListener {
                if (!isPro) {
                    showSubscriptionModal(ProFeature.AUTO_ADD_TO_QUEUE)
                } else if (queueBehavior.autoAddToQueueEnabled) {
                    queueController.updateQueueBehaviorConfig(
                        queueBehavior.copy(autoPlayAddedTrack = !queueBehavior.autoPlayAddedTrack)
                    )
                    renderSettingsScreen(config)
                }
            }
        })
        layout.addView(autoAddCard)

        // =====================================================================
        // AUDIO DSP SUITE (ReplayGain & Smart Crossfade — Pro Feature)
        // =====================================================================
        val dspCard = createCockpitCard(strokeColor = if (isPro) C_SPECULAR_HAIRLINE else C_WARM_HAIRLINE)
        dspCard.addView(createProSectionHeaderRow("Audio DSP Suite", isPro) {
            showSubscriptionModal(ProFeature.SMART_CROSSFADE)
        })
        if (!isPro) {
            dspCard.setOnClickListener { showSubscriptionModal(ProFeature.SMART_CROSSFADE) }
        }
        val dspConfig = queueController.dspConfig.value
        val effectiveRgMode = if (isPro) dspConfig.replayGainMode else ReplayGainMode.OFF
        val effectiveCfSec = if (isPro) dspConfig.crossfadeDurationSeconds else 0
        val rgSummary = when (effectiveRgMode) {
            ReplayGainMode.OFF -> "RG Off"
            ReplayGainMode.TRACK -> "RG Track Mode (-14 LUFS)"
            ReplayGainMode.ALBUM -> "RG Album Mode (Dynamics Preserved)"
        }
        val cfSummary = if (effectiveCfSec == 0) {
            "Crossfade Off (Gapless)"
        } else {
            "${effectiveCfSec}s Smart Crossfade"
        }
        dspCard.addView(TextView(this).apply {
            text = "Non-destructive DSP • $rgSummary • $cfSummary"
            textSize = 24f
            fontFeatureSettings = "tnum"
            setTextColor(C_INSTRUMENT_AMBER)
            setPadding(0, dp(4), 0, dp(16))
        })

        dspCard.addView(TextView(this).apply {
            text = "ReplayGain Volume Leveling"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            setPadding(0, dp(4), 0, dp(4))
        })
        dspCard.addView(TextView(this).apply {
            text = "Levels perceived loudness across tracks and albums without clipping or dynamic range compression."
            textSize = 20f
            setTextColor(C_INSTRUMENT_GREY)
            setPadding(0, 0, 0, dp(12))
        })

        val rgOptionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(20))
        }
        val rgModes = listOf(
            ReplayGainMode.OFF to "Off (Unity Gain)",
            ReplayGainMode.TRACK to "Track Mode",
            ReplayGainMode.ALBUM to "Album Mode"
        )
        rgModes.forEachIndexed { idx, (mode, label) ->
            val selected = effectiveRgMode == mode
            rgOptionsRow.addView(Button(this).apply {
                text = if (!isPro && mode != ReplayGainMode.OFF) "$label (Pro)" else label
                textSize = 24f
                fontFeatureSettings = "tnum"
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = if (selected) C_SIGNAL_ORANGE else C_MACHINED_GRAPHITE,
                    textColor = if (selected) C_CARBON_OBSIDIAN else C_PHOSPHOR_WHITE,
                    strokeColor = if (selected) C_BURNT_AMBER else C_SPECULAR_HAIRLINE
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < rgModes.lastIndex) setMargins(0, 0, dp(16), 0)
                }
                setOnClickListener {
                    if (!isPro && mode != ReplayGainMode.OFF) {
                        showSubscriptionModal(ProFeature.REPLAY_GAIN)
                    } else if (isPro) {
                        queueController.updateDspConfig(dspConfig.copy(replayGainMode = mode))
                        renderSettingsScreen(config)
                    }
                }
            })
        }
        dspCard.addView(rgOptionsRow)

        dspCard.addView(TextView(this).apply {
            text = "Smart Crossfade Duration"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            setPadding(0, dp(4), 0, dp(4))
        })
        dspCard.addView(TextView(this).apply {
            text = "Smoothly blends track transitions. Automatically bypassed when playing consecutive tracks of the same album."
            textSize = 20f
            setTextColor(C_INSTRUMENT_GREY)
            setPadding(0, 0, 0, dp(12))
        })

        val cfOptionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(8))
        }
        val cfDurations = listOf(
            0 to "Off (Gapless)",
            3 to "3 Seconds",
            6 to "6 Seconds",
            10 to "10 Seconds"
        )
        cfDurations.forEachIndexed { idx, (sec, label) ->
            val selected = effectiveCfSec == sec
            cfOptionsRow.addView(Button(this).apply {
                text = if (!isPro && sec != 0) "$label (Pro)" else label
                textSize = 24f
                fontFeatureSettings = "tnum"
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = if (selected) C_SIGNAL_ORANGE else C_MACHINED_GRAPHITE,
                    textColor = if (selected) C_CARBON_OBSIDIAN else C_PHOSPHOR_WHITE,
                    strokeColor = if (selected) C_BURNT_AMBER else C_SPECULAR_HAIRLINE
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < cfDurations.lastIndex) setMargins(0, 0, dp(16), 0)
                }
                setOnClickListener {
                    if (!isPro && sec != 0) {
                        showSubscriptionModal(ProFeature.SMART_CROSSFADE)
                    } else if (isPro) {
                        queueController.updateDspConfig(dspConfig.copy(crossfadeDurationSeconds = sec))
                        renderSettingsScreen(config)
                    }
                }
            })
        }
        dspCard.addView(cfOptionsRow)
        layout.addView(dspCard)

        // =====================================================================
        // STREAMING QUALITY PRESET
        // =====================================================================
        val cacheManager = DualTierCacheManager.shared
        val qualityConfig = cacheManager.qualityConfig.value
        val qualityCard = createCockpitCard()
        val currentPreset = qualityConfig.automotivePreset

        qualityCard.addView(TextView(this).apply {
            text = "Streaming Quality Preset"
            textSize = 32f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
        })
        qualityCard.addView(TextView(this).apply {
            text = "Car Streaming: ${currentPreset.label}\nWi-Fi always streams original lossless bitstream. This preset controls vehicle cellular streaming."
            textSize = 24f
            fontFeatureSettings = "tnum"
            setTextColor(C_INSTRUMENT_AMBER)
            setPadding(0, dp(4), 0, dp(16))
        })

        fun addQualityRow(presets: List<Pair<AudioStreamPreset, String>>, bottomPadDp: Int) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, dp(bottomPadDp))
            }
            presets.forEachIndexed { idx, (preset, label) ->
                val selected = currentPreset == preset
                row.addView(Button(this).apply {
                    text = label
                    textSize = 24f
                    fontFeatureSettings = "tnum"
                    setTypeface(null, Typeface.BOLD)
                    styleCockpitButton(
                        button = this,
                        fillColor = if (selected) C_SIGNAL_ORANGE else C_MACHINED_GRAPHITE,
                        textColor = if (selected) C_CARBON_OBSIDIAN else C_PHOSPHOR_WHITE,
                        strokeColor = if (selected) C_BURNT_AMBER else C_SPECULAR_HAIRLINE
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx < presets.lastIndex) setMargins(0, 0, dp(16), 0)
                    }
                    setOnClickListener {
                        activityScope.launch {
                            cacheManager.updateQualityConfig(
                                qualityConfig.copy(
                                    automotivePreset = preset,
                                    cellularPreset = preset,
                                    wifiPreset = preset
                                )
                            )
                            renderSettingsScreen(config)
                        }
                    }
                })
            }
            qualityCard.addView(row)
        }

        addQualityRow(
            listOf(
                AudioStreamPreset.ORIGINAL_DIRECT to "Original Lossless",
                AudioStreamPreset.HIGH_320 to "High (320k)",
                AudioStreamPreset.BALANCED_192 to "Balanced (192k)"
            ),
            bottomPadDp = 14
        )
        addQualityRow(
            listOf(
                AudioStreamPreset.DATA_SAVER_128 to "Car Saver (128k Opus)",
                AudioStreamPreset.ULTRA_SAVER_96 to "Ultra Saver (96k Opus)"
            ),
            bottomPadDp = 8
        )
        layout.addView(qualityCard)

        // =====================================================================
        // OFFLINE PLAYBACK & DUAL-TIER CACHE SETTINGS
        // =====================================================================
        val pinnedPlaylistIds = cacheManager.pinnedPlaylists.value
        val pinnedAlbumIds = cacheManager.pinnedAlbums.value
        val cachedPlaylists = repo.getPlaylists().filter { it.id in pinnedPlaylistIds }
        val cachedAlbums = repo.getAlbums().filter { it.id in pinnedAlbumIds }

        val cacheCard = createCockpitCard()
        cacheCard.addView(TextView(this).apply {
            text = "Offline Playback & Dual-Tier Cache"
            textSize = 32f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
        })

        val overallUsedMb = cacheManager.totalCacheUsedBytes() / (1024L * 1024L)
        val overallMaxGb = qualityConfig.maxOverallCacheBytes / (1024L * 1024L * 1024L)
        val rollingUsedMb = cacheManager.rollingCacheUsedBytes() / (1024L * 1024L)
        val rollingMaxMb = qualityConfig.rollingCacheMaxBytes / (1024L * 1024L)
        val rollingTrackCount = cacheManager.rollingCacheTrackCount()
        val pinnedTrackCount = cacheManager.pinnedCacheTrackCount()
        cacheCard.addView(TextView(this).apply {
            text = "Overall: ${overallUsedMb} MB / ${overallMaxGb} GB • Rolling: ${rollingUsedMb} MB / ${rollingMaxMb} MB ($rollingTrackCount/${qualityConfig.rollingCacheMaxTrackCount} tracks) • Pinned: $pinnedTrackCount tracks"
            textSize = 24f
            fontFeatureSettings = "tnum"
            setTextColor(C_INSTRUMENT_AMBER)
            setPadding(0, dp(6), 0, dp(16))
        })

        val togglesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(16))
        }
        togglesRow.addView(Button(this).apply {
            text = if (qualityConfig.offlineOnlyMode) "Offline Mode: ON (Cached Only)" else "Offline Mode: OFF"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = if (qualityConfig.offlineOnlyMode) C_INSTRUMENT_AMBER else C_MACHINED_GRAPHITE,
                textColor = if (qualityConfig.offlineOnlyMode) C_CARBON_OBSIDIAN else C_PHOSPHOR_WHITE,
                strokeColor = if (qualityConfig.offlineOnlyMode) C_BURNT_AMBER else C_SPECULAR_HAIRLINE
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, dp(16), 0)
            }
            setOnClickListener {
                activityScope.launch {
                    cacheManager.updateQualityConfig(
                        qualityConfig.copy(offlineOnlyMode = !qualityConfig.offlineOnlyMode)
                    )
                    renderSettingsScreen(config)
                }
            }
        })

        val isFavPinned = cacheManager.pinFavoritesEnabled.value
        togglesRow.addView(Button(this).apply {
            text = when {
                config.isDemo -> "Favourites: Bundled Offline (Demo)"
                isFavPinned -> "Favourites Caching: ON"
                else -> "Favourites Caching: OFF"
            }
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = if (isFavPinned && !config.isDemo) C_SIGNAL_ORANGE else C_MACHINED_GRAPHITE,
                textColor = if (isFavPinned && !config.isDemo) C_CARBON_OBSIDIAN else C_PHOSPHOR_WHITE,
                strokeColor = if (isFavPinned && !config.isDemo) C_BURNT_AMBER else C_SPECULAR_HAIRLINE
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                if (config.isDemo) {
                    statusBannerMessage = "Bundled sample tracks are already stored offline. Connect your Jellyfin or Navidrome server to cache your own favorites."
                    renderSettingsScreen(config)
                    scrollContent.post { scrollContent.smoothScrollTo(0, 0) }
                    return@setOnClickListener
                }
                val enable = !isFavPinned
                val provider = config.resolveProvider(jellyfinProvider, navidromeProvider)
                isEnabled = false
                text = if (enable) "Favourites Caching: ON (Syncing...)" else "Favourites Caching: OFF"
                activityScope.launch {
                    withContext(Dispatchers.IO) {
                        cacheManager.setPinFavoritesEnabled(
                            enabled = enable,
                            favoriteTracks = repo.getFavoriteTracks(),
                            provider = provider,
                            serverConfig = config
                        )
                    }
                    renderSettingsScreen(config)
                }
            }
        })
        cacheCard.addView(togglesRow)

        cacheCard.addView(TextView(this).apply {
            text = "Max Overall Cache Storage Limit"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            setPadding(0, dp(6), 0, dp(8))
        })
        val overallOptionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(16))
        }
        listOf(2L to "2 GB", 5L to "5 GB", 10L to "10 GB", 25L to "25 GB").forEachIndexed { idx, (gb, label) ->
            val bytes = gb * 1024L * 1024L * 1024L
            val selected = qualityConfig.maxOverallCacheBytes == bytes
            overallOptionsRow.addView(Button(this).apply {
                text = label
                textSize = 24f
                fontFeatureSettings = "tnum"
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = if (selected) C_SIGNAL_ORANGE else C_MACHINED_GRAPHITE,
                    textColor = if (selected) C_CARBON_OBSIDIAN else C_PHOSPHOR_WHITE,
                    strokeColor = if (selected) C_BURNT_AMBER else C_SPECULAR_HAIRLINE
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < 3) setMargins(0, 0, dp(16), 0)
                }
                setOnClickListener {
                    val cappedRolling = qualityConfig.rollingCacheMaxBytes.coerceAtMost(bytes)
                    activityScope.launch {
                        cacheManager.updateQualityConfig(
                            qualityConfig.copy(
                                maxOverallCacheBytes = bytes,
                                rollingCacheMaxBytes = cappedRolling
                            )
                        )
                        renderSettingsScreen(config)
                    }
                }
            })
        }
        cacheCard.addView(overallOptionsRow)

        cacheCard.addView(Button(this).apply {
            text = if (showAdvancedCache) "Hide Rolling Cache Limits" else "Configure Rolling Cache Limits"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(button = this, fillColor = C_MACHINED_GRAPHITE, textColor = C_PHOSPHOR_WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(16)) }
            setOnClickListener {
                showAdvancedCache = !showAdvancedCache
                renderSettingsScreen(config)
            }
        })

        if (showAdvancedCache) {
            cacheCard.addView(TextView(this).apply {
                text = "Rolling Cache Max Storage"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                setTextColor(C_PHOSPHOR_WHITE)
                setPadding(0, dp(6), 0, dp(8))
            })
            val rollingBytesRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, dp(16))
            }
            listOf(
                512L * 1024L * 1024L to "512 MB",
                1024L * 1024L * 1024L to "1 GB",
                2L * 1024L * 1024L * 1024L to "2 GB",
                5L * 1024L * 1024L * 1024L to "5 GB"
            ).forEachIndexed { idx, (bytes, label) ->
                val selected = qualityConfig.rollingCacheMaxBytes == bytes
                rollingBytesRow.addView(Button(this).apply {
                    text = label
                    textSize = 24f
                    fontFeatureSettings = "tnum"
                    setTypeface(null, Typeface.BOLD)
                    styleCockpitButton(
                        button = this,
                        fillColor = if (selected) C_SIGNAL_ORANGE else C_MACHINED_GRAPHITE,
                        textColor = if (selected) C_CARBON_OBSIDIAN else C_PHOSPHOR_WHITE,
                        strokeColor = if (selected) C_BURNT_AMBER else C_SPECULAR_HAIRLINE
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx < 3) setMargins(0, 0, dp(16), 0)
                    }
                    setOnClickListener {
                        val effectiveOverall = qualityConfig.maxOverallCacheBytes.coerceAtLeast(bytes)
                        activityScope.launch {
                            cacheManager.updateQualityConfig(
                                qualityConfig.copy(
                                    rollingCacheMaxBytes = bytes,
                                    maxOverallCacheBytes = effectiveOverall
                                )
                            )
                            renderSettingsScreen(config)
                        }
                    }
                })
            }
            cacheCard.addView(rollingBytesRow)

            cacheCard.addView(TextView(this).apply {
                text = "Rolling Cache Max Tracks"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                setTextColor(C_PHOSPHOR_WHITE)
                setPadding(0, dp(6), 0, dp(8))
            })
            val rollingCountRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, dp(16))
            }
            listOf(25, 50, 100, 250).forEachIndexed { idx, count ->
                val selected = qualityConfig.rollingCacheMaxTrackCount == count
                rollingCountRow.addView(Button(this).apply {
                    text = "$count Tracks"
                    textSize = 24f
                    fontFeatureSettings = "tnum"
                    setTypeface(null, Typeface.BOLD)
                    styleCockpitButton(
                        button = this,
                        fillColor = if (selected) C_SIGNAL_ORANGE else C_MACHINED_GRAPHITE,
                        textColor = if (selected) C_CARBON_OBSIDIAN else C_PHOSPHOR_WHITE,
                        strokeColor = if (selected) C_BURNT_AMBER else C_SPECULAR_HAIRLINE
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx < 3) setMargins(0, 0, dp(16), 0)
                    }
                    setOnClickListener {
                        activityScope.launch {
                            cacheManager.updateQualityConfig(
                                qualityConfig.copy(rollingCacheMaxTrackCount = count)
                            )
                            renderSettingsScreen(config)
                        }
                    }
                })
            }
            cacheCard.addView(rollingCountRow)
        }

        if (pendingClearTarget == "rolling") {
            addClearConfirmCard(
                cacheCard,
                config,
                "Clear $rollingTrackCount streamed tracks from the rolling cache? They will stream again next time."
            ) { cacheManager.clearRollingCache() }
        } else {
            cacheCard.addView(Button(this).apply {
                text = "Clear Rolling Cache ($rollingTrackCount Tracks)"
                textSize = 24f
                fontFeatureSettings = "tnum"
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = C_MACHINED_GRAPHITE,
                    textColor = C_PHOSPHOR_WHITE,
                    strokeColor = C_SPECULAR_HAIRLINE
                )
                setOnClickListener {
                    pendingClearTarget = "rolling"
                    renderSettingsScreen(config)
                }
            })
        }

        cacheCard.addView(TextView(this).apply {
            text = "Cached Playlists (${cachedPlaylists.size}) & Cached Albums (${cachedAlbums.size})"
            textSize = 24f
            fontFeatureSettings = "tnum"
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            setPadding(0, dp(18), 0, dp(10))
        })

        if (cachedPlaylists.isNotEmpty() || cachedAlbums.isNotEmpty()) {
            val clearActionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, dp(16))
            }
            if (cachedPlaylists.isNotEmpty()) {
                clearActionsRow.addView(Button(this).apply {
                    text = "Clear All Cached Playlists (${cachedPlaylists.size})"
                    textSize = 24f
                    fontFeatureSettings = "tnum"
                    setTypeface(null, Typeface.BOLD)
                    styleCockpitButton(
                        button = this,
                        fillColor = C_CRIMSON_SURFACE,
                        textColor = C_PHOSPHOR_WHITE,
                        strokeColor = C_CRIMSON_PULSE
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (cachedAlbums.isNotEmpty()) setMargins(0, 0, dp(16), 0)
                    }
                    setOnClickListener {
                        pendingClearTarget = "playlists"
                        renderSettingsScreen(config)
                    }
                })
            }
            if (cachedAlbums.isNotEmpty()) {
                clearActionsRow.addView(Button(this).apply {
                    text = "Clear All Cached Albums (${cachedAlbums.size})"
                    textSize = 24f
                    fontFeatureSettings = "tnum"
                    setTypeface(null, Typeface.BOLD)
                    styleCockpitButton(
                        button = this,
                        fillColor = C_CRIMSON_SURFACE,
                        textColor = C_PHOSPHOR_WHITE,
                        strokeColor = C_CRIMSON_PULSE
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener {
                        pendingClearTarget = "albums"
                        renderSettingsScreen(config)
                    }
                })
            }
            when (pendingClearTarget) {
                "playlists" -> addClearConfirmCard(
                    cacheCard,
                    config,
                    "Remove all ${cachedPlaylists.size} offline playlists? Downloaded music will be deleted from this car."
                ) { cacheManager.clearAllPinnedPlaylists() }
                "albums" -> addClearConfirmCard(
                    cacheCard,
                    config,
                    "Remove all ${cachedAlbums.size} offline albums? Downloaded music will be deleted from this car."
                ) { cacheManager.clearAllPinnedAlbums() }
                else -> cacheCard.addView(clearActionsRow)
            }

            cachedPlaylists.forEach { pl ->
                addCachedCollectionRow(cacheCard, "Playlist • ${pl.name} (${pl.trackCount} Tracks)") {
                    activityScope.launch {
                        cacheManager.unpinPlaylist(pl.id)
                        renderSettingsScreen(config)
                    }
                }
            }
            cachedAlbums.forEach { alb ->
                addCachedCollectionRow(cacheCard, "Album • ${alb.title} — ${alb.artistName}") {
                    activityScope.launch {
                        cacheManager.unpinAlbum(alb.id)
                        renderSettingsScreen(config)
                    }
                }
            }
        } else {
            cacheCard.addView(TextView(this).apply {
                text = "No pinned playlists or albums cached. Enable Favourites Caching above or stream tracks to populate your rolling offline cache."
                textSize = 24f
                setTextColor(C_INSTRUMENT_GREY)
            })
        }
        layout.addView(cacheCard)

        // Two-Step Destructive Disconnect / Switch Server Confirmation
        if (!pendingDisconnectConfirm) {
            layout.addView(Button(this).apply {
                text = "Disconnect / Switch Server"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = C_CRIMSON_SURFACE,
                    textColor = C_PHOSPHOR_WHITE,
                    strokeColor = C_CRIMSON_PULSE
                )
                setOnClickListener {
                    pendingDisconnectConfirm = true
                    renderSettingsScreen(config)
                }
            })
        } else {
            val confirmDisconnectCard = createCockpitCard(
                strokeColor = C_CRIMSON_PULSE,
                fillColor = C_CRIMSON_SURFACE,
                marginBottomDp = 0
            )
            confirmDisconnectCard.addView(TextView(this).apply {
                text = "Disconnect Server & Clear Local Catalog?"
                textSize = 28f
                setTypeface(null, Typeface.BOLD)
                setTextColor(C_PHOSPHOR_WHITE)
            })
            confirmDisconnectCard.addView(TextView(this).apply {
                text = "This will stop playback, end any active Car Party Jam session, and clear your local server index."
                textSize = 24f
                setTextColor(C_INSTRUMENT_GREY)
                setPadding(0, dp(6), 0, dp(16))
            })
            val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actionRow.addView(Button(this).apply {
                text = "Confirm Disconnect & Wipe Cache"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = C_CRIMSON_PULSE,
                    textColor = C_PHOSPHOR_WHITE,
                    strokeColor = C_PHOSPHOR_WHITE
                )
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(0, 0, dp(16), 0)
                }
                setOnClickListener {
                    pendingDisconnectConfirm = false
                    showSetupScreen = false
                    openedSetupFromSettings = false
                    activityScope.launch {
                        jamCoordinator.leaveOrEndJam()
                        queueController.clear()
                        isHostingStarted = false
                        stateObservationJob?.cancel()
                        stateObservationJob = null
                        ServerConfigRepository.shared.clearServerConfig()
                        repo.clear()
                        renderCurrentState()
                    }
                }
            })
            actionRow.addView(Button(this).apply {
                text = "Cancel"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = C_MACHINED_GRAPHITE,
                    textColor = C_PHOSPHOR_WHITE,
                    strokeColor = C_SPECULAR_HAIRLINE
                )
                layoutParams = LinearLayout.LayoutParams(dp(180), LinearLayout.LayoutParams.WRAP_CONTENT)
                setOnClickListener {
                    pendingDisconnectConfirm = false
                    renderSettingsScreen(config)
                }
            })
            confirmDisconnectCard.addView(actionRow)
            layout.addView(confirmDisconnectCard)
        }

        // Privacy & Data Disclosure Card
        val privacyCard = createCockpitCard(marginBottomDp = 0).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(20), 0, 0) }
        }
        privacyCard.addView(TextView(this).apply {
            text = "Privacy & Data Disclosure"
            textSize = 28f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
        })
        privacyCard.addView(TextView(this).apply {
            text = "OpenPlayer connects directly to your self-hosted Jellyfin or Navidrome server. Credentials are encrypted using Android Keystore on this vehicle and never shared with third parties.\nPrivacy Policy: https://openplayer.org/privacy"
            textSize = 24f
            setTextColor(C_INSTRUMENT_GREY)
            setPadding(0, dp(8), 0, dp(16))
        })
        privacyCard.addView(Button(this).apply {
            text = "View Privacy Policy"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_MACHINED_GRAPHITE,
                textColor = C_PHOSPHOR_WHITE,
                strokeColor = C_SPECULAR_HAIRLINE
            )
            setOnClickListener {
                openExternalUrlOrShowQrModal("Privacy Policy", AutomotiveExternalLinks.PRIVACY_POLICY_URL)
            }
        })
        layout.addView(privacyCard)

        scrollContent.addView(layout)
        val targetScrollY = scrollPositions["SETTINGS"] ?: 0
        if (targetScrollY > 0 && !scrollToPartyJamOnRender) {
            isRestoringScroll = true
            val restoreAction = Runnable {
                scrollContent.scrollTo(0, targetScrollY)
                scrollContent.post { isRestoringScroll = false }
            }
            scrollContent.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    scrollContent.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    restoreAction.run()
                }
            })
            scrollContent.post(restoreAction)
        } else {
            isRestoringScroll = false
        }
        rootLayout.addView(scrollContent)
        showScreen(rootLayout)
    }

    private fun addCachedCollectionRow(
        container: LinearLayout,
        labelText: String,
        onClear: () -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cockpitSurface(
                fillColor = C_MACHINED_GRAPHITE,
                strokeColor = C_SPECULAR_HAIRLINE,
                radiusDp = 12
            )
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, dp(16)) }
        }
        row.addView(TextView(this).apply {
            text = labelText
            textSize = 24f
            fontFeatureSettings = "tnum"
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(Button(this).apply {
            text = "Clear"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_ANODIZED_CHARCOAL,
                textColor = C_CRIMSON_PULSE,
                strokeColor = C_CRIMSON_PULSE
            )
            setOnClickListener { onClear() }
        })
        container.addView(row)
    }

    private fun addClearConfirmCard(
        container: LinearLayout,
        config: ServerConnectionConfig,
        message: String,
        onConfirm: suspend () -> Unit
    ) {
        val card = createCockpitCard(
            strokeColor = C_CRIMSON_PULSE,
            fillColor = C_CRIMSON_SURFACE,
            marginBottomDp = 16
        )
        card.addView(TextView(this).apply {
            text = message
            textSize = 24f
            setTextColor(C_PHOSPHOR_WHITE)
            setPadding(0, 0, 0, dp(16))
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(this).apply {
            text = "Keep"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(button = this, fillColor = C_MACHINED_GRAPHITE, textColor = C_PHOSPHOR_WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(0, 0, dp(16), 0) }
            setOnClickListener {
                pendingClearTarget = null
                renderSettingsScreen(config)
            }
        })
        row.addView(Button(this).apply {
            text = "Confirm Clear"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_CRIMSON_PULSE,
                textColor = C_CARBON_OBSIDIAN,
                strokeColor = C_CRIMSON_PULSE
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                activityScope.launch {
                    onConfirm()
                    pendingClearTarget = null
                    renderSettingsScreen(config)
                }
            }
        })
        card.addView(row)
        container.addView(card)
    }

    private fun openExternalUrlOrShowQrModal(title: String, url: String) {
        AutomotiveExternalLinks.tryLaunchExternalUrl(
            url = url,
            launcher = { targetUrl ->
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(intent)
            },
            onFallback = {
                showExternalLinkQrDialog(title = title, url = url)
            }
        )
    }

    private fun showExternalLinkQrDialog(title: String, url: String) {
        activeLinkQrDialog?.dismiss()

        val dialog = Dialog(this).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(true)
            setCanceledOnTouchOutside(true)
        }

        val metrics = resources.displayMetrics
        val minScreenDp = minOf(
            (metrics.widthPixels / metrics.density).toInt(),
            (metrics.heightPixels / metrics.density).toInt()
        )
        val qrSizeDp = minOf(300, maxOf(200, (minScreenDp * 0.36f).toInt()))
        val qrBitmap = generateQrBitmap(url, maxOf(512, dp(qrSizeDp)))

        val scrollWrapper = ScrollView(this).apply {
            isFillViewport = true
            background = cockpitSurface(
                fillColor = C_ANODIZED_CHARCOAL,
                strokeColor = C_WARM_HAIRLINE,
                radiusDp = 16
            )
        }
        val modalLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(24), dp(28), dp(24))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        headerRow.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_arrow_back)
            setColorFilter(C_PHOSPHOR_WHITE)
            background = cockpitSurface(
                fillColor = C_MACHINED_GRAPHITE,
                strokeColor = C_SPECULAR_HAIRLINE,
                radiusDp = 12
            )
            minimumWidth = dp(76)
            minimumHeight = dp(76)
            layoutParams = LinearLayout.LayoutParams(dp(76), dp(76)).apply {
                setMargins(0, 0, dp(16), 0)
            }
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Close"
            setOnClickListener { dialog.dismiss() }
        })
        headerRow.addView(TextView(this).apply {
            text = title
            textSize = 32f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })

        val doneBtn = Button(this).apply {
            text = "Done"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_SIGNAL_ORANGE,
                textColor = C_CARBON_OBSIDIAN,
                strokeColor = C_BURNT_AMBER
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(18), 0, 0) }
            setOnClickListener { dialog.dismiss() }
        }

        modalLayout.addView(headerRow)
        modalLayout.addView(TextView(this).apply {
            text = "Link unavailable in car. Scan this QR code with your phone:"
            textSize = 24f
            setTextColor(C_INSTRUMENT_GREY)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(18))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })
        modalLayout.addView(ImageView(this).apply {
            setImageBitmap(qrBitmap)
            layoutParams = LinearLayout.LayoutParams(dp(qrSizeDp), dp(qrSizeDp)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            background = cockpitSurface(
                fillColor = Color.WHITE,
                strokeColor = C_INSTRUMENT_AMBER,
                radiusDp = 16,
                strokeWidthDp = 2
            )
            setPadding(dp(16), dp(16), dp(16), dp(16))
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "$title QR Code"
        })
        modalLayout.addView(TextView(this).apply {
            text = url
            textSize = 24f
            fontFeatureSettings = "tnum"
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(C_INSTRUMENT_AMBER)
            gravity = Gravity.CENTER
            background = cockpitSurface(
                fillColor = C_MACHINED_GRAPHITE,
                strokeColor = C_SPECULAR_HAIRLINE,
                radiusDp = 12
            )
            setPadding(dp(20), dp(14), dp(20), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(18), 0, 0) }
        })
        modalLayout.addView(doneBtn)
        scrollWrapper.addView(modalLayout)

        dialog.setContentView(scrollWrapper)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.72f)
            setLayout(
                minOf(dp(640), (metrics.widthPixels * 0.90f).toInt()),
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        dialog.setOnDismissListener {
            if (activeLinkQrDialog === dialog) {
                activeLinkQrDialog = null
            }
        }
        activeLinkQrDialog = dialog
        dialog.show()
        doneBtn.requestFocus()
    }

    private fun createProBadgeView(isProActive: Boolean): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = cockpitSurface(
            fillColor = if (isProActive) C_INSTRUMENT_AMBER else C_MACHINED_GRAPHITE,
            strokeColor = C_INSTRUMENT_AMBER,
            radiusDp = 999
        )
        setPadding(dp(16), dp(8), dp(16), dp(8))
        addView(ImageView(this@CarSignInAndJamActivity).apply {
            setImageResource(if (isProActive) R.drawable.ic_check else R.drawable.ic_lock)
            setColorFilter(if (isProActive) C_CARBON_OBSIDIAN else C_INSTRUMENT_AMBER)
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply {
                setMargins(0, 0, dp(8), 0)
            }
        })
        addView(TextView(this@CarSignInAndJamActivity).apply {
            text = if (isProActive) "PRO ACTIVE" else "PRO"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (isProActive) C_CARBON_OBSIDIAN else C_INSTRUMENT_AMBER)
        })
    }

    private fun createNeutralBadgeView(label: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = cockpitSurface(
            fillColor = C_MACHINED_GRAPHITE,
            strokeColor = C_SPECULAR_HAIRLINE,
            radiusDp = 999
        )
        setPadding(dp(16), dp(8), dp(16), dp(8))
        addView(TextView(this@CarSignInAndJamActivity).apply {
            text = label
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_INSTRUMENT_GREY)
        })
    }

    private fun createProSectionHeaderRow(
        titleText: String,
        isProActive: Boolean,
        onLockedTap: (() -> Unit)? = null
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(TextView(this@CarSignInAndJamActivity).apply {
            text = titleText
            textSize = 32f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, dp(16), 0)
            }
        })
        addView(createProBadgeView(isProActive))
        if (!isProActive && onLockedTap != null) {
            setOnClickListener { onLockedTap() }
        }
    }

    private fun showSubscriptionModal(
        highlightedFeature: ProFeature? = null,
        initialTier: SubscriptionPlanTier = SubscriptionPlanTier.ANNUAL
    ) {
        subscriptionDialog?.dismiss()
        qrPollingJob?.cancel()
        qrPollingJob = null
        SubscriptionManager.shared.clearMessages()
        SubscriptionManager.shared.resetPhoneQrFallback()

        val dialog = Dialog(this).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setCancelable(true)
            setCanceledOnTouchOutside(true)
        }

        val metrics = resources.displayMetrics
        val minScreenDp = minOf(
            (metrics.widthPixels / metrics.density).toInt(),
            (metrics.heightPixels / metrics.density).toInt()
        )
        val qrSizeDp = minOf(320, maxOf(220, (minScreenDp * 0.36f).toInt()))

        var selectedTier = initialTier
        var showQrView = false

        val scrollWrapper = ScrollView(this).apply {
            isFillViewport = true
            background = cockpitSurface(
                fillColor = C_ANODIZED_CHARCOAL,
                strokeColor = C_WARM_HAIRLINE,
                radiusDp = 16
            )
        }
        val modalLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(24), dp(28), dp(24))
        }
        scrollWrapper.addView(modalLayout)

        fun stopQrPolling() {
            qrPollingJob?.cancel()
            qrPollingJob = null
        }

        fun ensureQrPolling() {
            if (qrPollingJob != null) return
            qrPollingJob = activityScope.launch {
                while (isActive) {
                    delay(5_000)
                    SubscriptionManager.shared.refreshEntitlements(isUserInitiated = false)
                }
            }
        }

        fun rebuildDialogContent(subState: SubscriptionUiState, requestInitialFocus: Boolean = false) {
            modalLayout.removeAllViews()
            val shouldShowQr = showQrView || subState.requiresPhoneQrFallback

            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            headerRow.addView(ImageButton(this).apply {
                setImageResource(R.drawable.ic_arrow_back)
                setColorFilter(C_PHOSPHOR_WHITE)
                background = cockpitSurface(
                    fillColor = C_MACHINED_GRAPHITE,
                    strokeColor = C_SPECULAR_HAIRLINE,
                    radiusDp = 12
                )
                minimumWidth = dp(76)
                minimumHeight = dp(76)
                layoutParams = LinearLayout.LayoutParams(dp(76), dp(76)).apply {
                    setMargins(0, 0, dp(16), 0)
                }
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                contentDescription = "Close"
                setOnClickListener { dialog.dismiss() }
            })
            headerRow.addView(TextView(this).apply {
                text = if (shouldShowQr) "Subscribe on Phone" else "OpenPlayer Pro"
                textSize = 32f
                setTypeface(null, Typeface.BOLD)
                setTextColor(C_PHOSPHOR_WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            headerRow.addView(createProBadgeView(subState.isPro))
            modalLayout.addView(headerRow)

            if (shouldShowQr) {
                ensureQrPolling()
                val upgradeUrl = AutomotiveExternalLinks.proUpgradeUrlFor(selectedTier)
                val qrBitmap = generateQrBitmap(upgradeUrl, maxOf(512, dp(qrSizeDp)))
                val selectedOffer = subState.offers.firstOrNull { it.tier == selectedTier }

                modalLayout.addView(TextView(this).apply {
                    text = "Scan with your phone to subscribe in OpenPlayer with the same Google account."
                    textSize = 24f
                    setTextColor(C_INSTRUMENT_GREY)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(16), 0, dp(8))
                })
                if (selectedOffer != null) {
                    modalLayout.addView(TextView(this).apply {
                        val trialNote = if (selectedOffer.hasFreeTrial) " • ${selectedOffer.trialDays}-Day Free Trial" else ""
                        text = "${selectedOffer.title}: ${selectedOffer.formattedPrice} ${selectedOffer.billingPeriodLabel}$trialNote"
                        textSize = 24f
                        fontFeatureSettings = "tnum"
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(C_INSTRUMENT_AMBER)
                        gravity = Gravity.CENTER
                        setPadding(0, 0, 0, dp(16))
                    })
                }
                modalLayout.addView(ImageView(this).apply {
                    setImageBitmap(qrBitmap)
                    layoutParams = LinearLayout.LayoutParams(dp(qrSizeDp), dp(qrSizeDp)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                    }
                    background = cockpitSurface(
                        fillColor = Color.WHITE,
                        strokeColor = C_INSTRUMENT_AMBER,
                        radiusDp = 16,
                        strokeWidthDp = 2
                    )
                    setPadding(dp(16), dp(16), dp(16), dp(16))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = "OpenPlayer Pro Phone Subscription QR Code"
                })
                modalLayout.addView(TextView(this).apply {
                    text = upgradeUrl
                    textSize = 22f
                    fontFeatureSettings = "tnum"
                    setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                    setTextColor(C_INSTRUMENT_AMBER)
                    gravity = Gravity.CENTER
                    background = cockpitSurface(
                        fillColor = C_MACHINED_GRAPHITE,
                        strokeColor = C_SPECULAR_HAIRLINE,
                        radiusDp = 12
                    )
                    setPadding(dp(18), dp(12), dp(18), dp(12))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, dp(16), 0, dp(16)) }
                })

                val feedbackText = subState.errorMessage ?: subState.statusMessage
                if (!feedbackText.isNullOrBlank()) {
                    modalLayout.addView(TextView(this).apply {
                        text = feedbackText
                        textSize = 22f
                        setTextColor(if (subState.errorMessage != null) C_CRIMSON_PULSE else C_INSTRUMENT_AMBER)
                        gravity = Gravity.CENTER
                        setPadding(0, 0, 0, dp(14))
                    })
                }

                val refreshBtn = Button(this).apply {
                    text = "I've Subscribed — Refresh Status"
                    textSize = 24f
                    setTypeface(null, Typeface.BOLD)
                    styleCockpitButton(
                        button = this,
                        fillColor = C_BURNT_AMBER,
                        textColor = C_PHOSPHOR_WHITE,
                        strokeColor = C_SIGNAL_ORANGE
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 0, 0, dp(14)) }
                    setOnClickListener {
                        SubscriptionManager.shared.refreshEntitlements(isUserInitiated = true)
                    }
                }
                val backBtn = Button(this).apply {
                    text = "Back to Plans"
                    textSize = 24f
                    setTypeface(null, Typeface.BOLD)
                    styleCockpitButton(
                        button = this,
                        fillColor = C_MACHINED_GRAPHITE,
                        textColor = C_PHOSPHOR_WHITE,
                        strokeColor = C_SPECULAR_HAIRLINE
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    setOnClickListener {
                        showQrView = false
                        stopQrPolling()
                        SubscriptionManager.shared.resetPhoneQrFallback()
                        SubscriptionManager.shared.clearMessages()
                        rebuildDialogContent(SubscriptionManager.shared.state.value, requestInitialFocus = true)
                    }
                }
                modalLayout.addView(refreshBtn)
                modalLayout.addView(backBtn)
                if (requestInitialFocus) {
                    refreshBtn.requestFocus()
                }
                return
            }

            stopQrPolling()
            modalLayout.addView(TextView(this).apply {
                text = "One Google Play purchase unlocks Pro across your Android phone, Android Auto, and car."
                textSize = 22f
                setTextColor(C_INSTRUMENT_GREY)
                setPadding(0, dp(14), 0, dp(14))
            })

            // Pro Features List
            val featuresCard = createCockpitCard(
                fillColor = C_CARBON_OBSIDIAN,
                strokeColor = C_SPECULAR_HAIRLINE,
                marginBottomDp = 16
            )
            ProFeature.entries.forEachIndexed { idx, feature ->
                val isTarget = feature == highlightedFeature
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    if (isTarget) {
                        background = cockpitSurface(
                            fillColor = C_MACHINED_GRAPHITE,
                            strokeColor = C_SIGNAL_ORANGE,
                            radiusDp = 10
                        )
                    }
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx < ProFeature.entries.lastIndex) setMargins(0, 0, 0, dp(8))
                    }
                }
                row.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_check)
                    setColorFilter(if (isTarget) C_SIGNAL_ORANGE else C_INSTRUMENT_AMBER)
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                        setMargins(0, 0, dp(14), 0)
                    }
                })
                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                textCol.addView(TextView(this).apply {
                    text = feature.displayName
                    textSize = 24f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(C_PHOSPHOR_WHITE)
                })
                textCol.addView(TextView(this).apply {
                    text = feature.summary
                    textSize = 20f
                    setTextColor(C_INSTRUMENT_GREY)
                })
                row.addView(textCol)
                featuresCard.addView(row)
            }
            modalLayout.addView(featuresCard)

            // Tier Selection
            if (!subState.isPro) {
                val offersRow = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, 0, 0, dp(14))
                }
                subState.offers.forEachIndexed { idx, offer ->
                    val isSelected = offer.tier == selectedTier
                    val badgePart = if (!offer.savingsBadge.isNullOrBlank()) " (${offer.savingsBadge})" else ""
                    val trialPart = when {
                        offer.hasFreeTrial -> "${offer.trialDays}-Day Free Trial"
                        offer.tier == SubscriptionPlanTier.LIFETIME -> "Pay once, own forever"
                        else -> "Cancel anytime"
                    }
                    offersRow.addView(Button(this).apply {
                        text = "${offer.title}$badgePart — ${offer.formattedPrice} ${offer.billingPeriodLabel} • $trialPart"
                        textSize = 24f
                        fontFeatureSettings = "tnum"
                        setTypeface(null, Typeface.BOLD)
                        styleCockpitButton(
                            button = this,
                            fillColor = if (isSelected) C_SIGNAL_ORANGE else C_MACHINED_GRAPHITE,
                            textColor = if (isSelected) C_CARBON_OBSIDIAN else C_PHOSPHOR_WHITE,
                            strokeColor = if (isSelected) C_BURNT_AMBER else C_SPECULAR_HAIRLINE
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            if (idx < subState.offers.lastIndex) setMargins(0, 0, 0, dp(12))
                        }
                        setOnClickListener {
                            selectedTier = offer.tier
                            rebuildDialogContent(SubscriptionManager.shared.state.value, requestInitialFocus = false)
                        }
                    })
                }
                modalLayout.addView(offersRow)
            }

            val feedbackText = subState.errorMessage ?: subState.statusMessage
            if (!feedbackText.isNullOrBlank()) {
                modalLayout.addView(TextView(this).apply {
                    text = feedbackText
                    textSize = 22f
                    setTextColor(if (subState.errorMessage != null) C_CRIMSON_PULSE else C_INSTRUMENT_AMBER)
                    setPadding(0, 0, 0, dp(14))
                })
            }

            val selectedOffer = subState.offers.firstOrNull { it.tier == selectedTier } ?: subState.offers.firstOrNull()
            val primaryCta = Button(this).apply {
                text = when {
                    subState.isPro -> "Done"
                    subState.isPurchasing -> "Starting Checkout..."
                    selectedOffer == null -> "Continue"
                    selectedOffer.tier == SubscriptionPlanTier.LIFETIME ->
                        "Unlock Lifetime for ${selectedOffer.formattedPrice}"
                    selectedOffer.hasFreeTrial ->
                        "Start ${selectedOffer.trialDays}-Day Free Trial (${selectedOffer.formattedPrice} ${selectedOffer.billingPeriodLabel})"
                    else ->
                        "Subscribe for ${selectedOffer.formattedPrice} ${selectedOffer.billingPeriodLabel}"
                }
                textSize = 24f
                fontFeatureSettings = "tnum"
                setTypeface(null, Typeface.BOLD)
                isEnabled = !subState.isPurchasing
                styleCockpitButton(
                    button = this,
                    fillColor = C_BURNT_AMBER,
                    textColor = C_PHOSPHOR_WHITE,
                    strokeColor = C_SIGNAL_ORANGE
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, dp(14)) }
                setOnClickListener {
                    if (subState.isPro) {
                        dialog.dismiss()
                    } else {
                        SubscriptionManager.shared.purchase(selectedTier, this@CarSignInAndJamActivity)
                        val updated = SubscriptionManager.shared.state.value
                        if (updated.requiresPhoneQrFallback) {
                            rebuildDialogContent(updated, requestInitialFocus = true)
                        }
                    }
                }
            }
            modalLayout.addView(primaryCta)

            if (!subState.isPro) {
                modalLayout.addView(Button(this).apply {
                    text = "Continue on Phone (QR Code)"
                    textSize = 24f
                    setTypeface(null, Typeface.BOLD)
                    styleCockpitButton(
                        button = this,
                        fillColor = C_MACHINED_GRAPHITE,
                        textColor = C_INSTRUMENT_AMBER,
                        strokeColor = C_WARM_HAIRLINE
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { setMargins(0, 0, 0, dp(14)) }
                    setOnClickListener {
                        showQrView = true
                        rebuildDialogContent(SubscriptionManager.shared.state.value, requestInitialFocus = true)
                    }
                })
            }

            modalLayout.addView(Button(this).apply {
                text = "Restore / Refresh Status"
                textSize = 24f
                setTypeface(null, Typeface.BOLD)
                styleCockpitButton(
                    button = this,
                    fillColor = C_MACHINED_GRAPHITE,
                    textColor = C_PHOSPHOR_WHITE,
                    strokeColor = C_SPECULAR_HAIRLINE
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, dp(14)) }
                setOnClickListener {
                    SubscriptionManager.shared.refreshEntitlements(isUserInitiated = true)
                }
            })

            if (!subState.isPro && selectedOffer != null) {
                modalLayout.addView(TextView(this).apply {
                    text = if (selectedOffer.tier == SubscriptionPlanTier.LIFETIME) {
                        "One-time Google Play purchase. Try Pro free for 14 days via Monthly or Annual first."
                    } else if (selectedOffer.hasFreeTrial) {
                        "14-day free trial, then ${selectedOffer.formattedPrice} ${selectedOffer.billingPeriodLabel}. Auto-renews until canceled in Google Play."
                    } else {
                        "Billed ${selectedOffer.formattedPrice} ${selectedOffer.billingPeriodLabel}. Auto-renews until canceled in Google Play."
                    }
                    textSize = 18f
                    setTextColor(C_ETCHED_SLATE)
                })
            }
            if (requestInitialFocus) {
                primaryCta.requestFocus()
            }
        }

        subscriptionDialogRenderCallback = { updatedState, requestFocus ->
            rebuildDialogContent(updatedState, requestInitialFocus = requestFocus)
        }
        rebuildDialogContent(SubscriptionManager.shared.state.value, requestInitialFocus = true)

        dialog.setContentView(scrollWrapper)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.72f)
            setLayout(
                minOf(dp(760), (metrics.widthPixels * 0.92f).toInt()),
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        dialog.setOnDismissListener {
            qrPollingJob?.cancel()
            qrPollingJob = null
            if (subscriptionDialog === dialog) {
                subscriptionDialog = null
                subscriptionDialogRenderCallback = null
            }
        }
        subscriptionDialog = dialog
        dialog.show()
    }

    // =========================================================================
    // 2. PARKED SETUP & SIGN-IN WIZARD (Always returns to Car Media Center)
    // =========================================================================

    private suspend fun completeSignInAndRoute(
        auth: ServerConnectionConfig,
        provider: MusicServerProvider,
        statusView: TextView
    ) {
        val finalConfig = auth.copy(preferCustomUi = false)
        val previousConfig = ServerConfigRepository.shared.activeConfig.value
        val isSwitchingServer = previousConfig != null && previousConfig.isDifferentServerFrom(finalConfig)

        statusView.visibility = View.VISIBLE
        statusView.setTextColor(C_INSTRUMENT_AMBER)
        statusView.text = "Authenticated! Syncing music library..."

        if (isSwitchingServer) {
            jamCoordinator.leaveOrEndJam()
            isHostingStarted = false
            queueController.clear()
            OpenPlayerCatalogRepository.shared.clear()
        }

        ServerConfigRepository.shared.setServerConfig(finalConfig)
        withContext(Dispatchers.IO) {
            OpenPlayerCatalogRepository.shared.syncWithServer(provider, finalConfig)
        }

        statusView.text = "Library synced! Returning to Car Media Center..."
        val launched = CarMediaLauncherActivity.launchCarMediaCenter(this@CarSignInAndJamActivity)
        if (launched) {
            finish()
        } else {
            showSetupScreen = false
            openedSetupFromSettings = false
            renderCurrentState()
        }
    }

    private fun renderSetupScreen() {
        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C_CARBON_OBSIDIAN)
        }

        val canReturnToSettings = openedSetupFromSettings && ServerConfigRepository.shared.activeConfig.value != null
        rootLayout.addView(
            createHeaderBar(
                titleText = "OpenPlayer Server Setup",
                backContentDescription = if (canReturnToSettings) "Back to Settings" else "Exit to Car Media Center",
                onBackClick = {
                    if (canReturnToSettings) {
                        pollingJob?.cancel()
                        pollingJob = null
                        showSetupScreen = false
                        openedSetupFromSettings = false
                        renderCurrentState()
                    } else {
                        exitToCarMediaCenter()
                    }
                }
            )
        )
        rootLayout.addView(View(this).apply {
            setBackgroundColor(C_SPECULAR_HAIRLINE)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1))
        })

        val rootScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            isFillViewport = true
        }
        val mainLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28), dp(20), dp(28), dp(28))
        }

        mainLayout.addView(TextView(this).apply {
            text = "Connect your self-hosted Jellyfin or Navidrome server to browse and play music in the Car Media Center."
            textSize = 24f
            setTextColor(C_INSTRUMENT_GREY)
            setPadding(0, dp(4), 0, dp(20))
        })

        val statusView = TextView(this).apply {
            textSize = 24f
            setTextColor(C_INSTRUMENT_AMBER)
            setPadding(0, 0, 0, dp(16))
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        mainLayout.addView(statusView)

        val authFeedbackView = TextView(this).apply {
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_CRIMSON_PULSE)
            setPadding(0, dp(14), 0, dp(4))
            gravity = Gravity.CENTER
            visibility = View.GONE
        }

        fun showSetupStatus(message: String, color: Int, scrollToTop: Boolean = true) {
            statusView.visibility = View.VISIBLE
            statusView.setTextColor(color)
            statusView.text = message
            authFeedbackView.visibility = View.VISIBLE
            authFeedbackView.setTextColor(color)
            authFeedbackView.text = message
            if (scrollToTop) {
                rootScroll.post { rootScroll.smoothScrollTo(0, 0) }
            }
        }

        // Demo / Evaluation Card
        val demoCard = createCockpitCard(strokeColor = C_BURNT_AMBER, marginBottomDp = 24)
        demoCard.addView(TextView(this).apply {
            text = "Explore Without an Account"
            textSize = 28f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            setPadding(0, 0, 0, dp(6))
        })
        demoCard.addView(TextView(this).apply {
            text = "Preview OpenPlayer in the Car Media Center with bundled offline sample music and albums."
            textSize = 22f
            setTextColor(C_INSTRUMENT_GREY)
            setPadding(0, 0, 0, dp(14))
        })
        val demoActionsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        demoActionsRow.addView(Button(this).apply {
            text = "Explore Sample Library (Demo Mode)"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_SIGNAL_ORANGE,
                textColor = C_CARBON_OBSIDIAN,
                strokeColor = C_BURNT_AMBER
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, dp(16), 0)
            }
            setOnClickListener {
                isEnabled = false
                statusView.visibility = View.VISIBLE
                statusView.setTextColor(C_INSTRUMENT_AMBER)
                statusView.text = "Loading sample library..."
                activityScope.launch {
                    completeSignInAndRoute(DemoMusicProvider.demoServerConfig, DemoMusicProvider, statusView)
                }
            }
        })
        demoActionsRow.addView(Button(this).apply {
            text = "Jellyfin Public Demo"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_MACHINED_GRAPHITE,
                textColor = C_PHOSPHOR_WHITE,
                strokeColor = C_SPECULAR_HAIRLINE
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                isEnabled = false
                statusView.visibility = View.VISIBLE
                statusView.setTextColor(C_INSTRUMENT_AMBER)
                statusView.text = "Connecting to Jellyfin demo server..."
                val automotiveDeviceId = ServerConfigRepository.shared.resolveDeviceId("openplayer-automotive")
                activityScope.launch {
                    val res = jellyfinProvider.authenticateByName(
                        baseUrl = "https://demo.jellyfin.org/stable",
                        username = "demo",
                        password = "",
                        deviceId = automotiveDeviceId,
                        deviceName = "OpenPlayer Automotive"
                    )
                    res.fold(
                        onSuccess = { auth ->
                            completeSignInAndRoute(auth, jellyfinProvider, statusView)
                        },
                        onFailure = {
                            statusView.text = "Remote demo unreachable. Loading bundled offline sample library..."
                            completeSignInAndRoute(DemoMusicProvider.demoServerConfig, DemoMusicProvider, statusView)
                        }
                    )
                }
            }
        })
        demoCard.addView(demoActionsRow)
        mainLayout.addView(demoCard)

        var selectedProvider = ServerType.JELLYFIN
        var useQuickConnect = true

        // 1. Server Provider
        val providerCard = createCockpitCard()
        providerCard.addView(TextView(this).apply {
            text = "1. Server Provider"
            textSize = 32f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            setPadding(0, 0, 0, dp(14))
        })
        val providerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val jellyfinBtn = Button(this).apply {
            text = "Jellyfin (Selected)"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_SIGNAL_ORANGE,
                textColor = C_CARBON_OBSIDIAN,
                strokeColor = C_BURNT_AMBER
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, dp(16), 0)
            }
        }
        val navidromeBtn = Button(this).apply {
            text = "Navidrome / Subsonic"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_MACHINED_GRAPHITE,
                textColor = C_INSTRUMENT_GREY,
                strokeColor = C_SPECULAR_HAIRLINE
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        providerRow.addView(jellyfinBtn)
        providerRow.addView(navidromeBtn)
        providerCard.addView(providerRow)
        mainLayout.addView(providerCard)

        // 2. Server Address
        val urlCard = createCockpitCard()
        urlCard.addView(TextView(this).apply {
            text = "2. Server Address (URL)"
            textSize = 32f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            setPadding(0, 0, 0, dp(14))
        })
        val urlInput = EditText(this).apply {
            hint = "https://"
            setText("https://")
            setSelection(text.length)
            textSize = 24f
            fontFeatureSettings = "tnum"
            setTextColor(C_PHOSPHOR_WHITE)
            setHintTextColor(C_ETCHED_SLATE)
            background = cockpitSurface(fillColor = C_MACHINED_GRAPHITE, strokeColor = C_SPECULAR_HAIRLINE)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            minimumHeight = dp(76)
            minHeight = dp(76)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val publicHttpWarning = TextView(this).apply {
            text = "Warning: http:// on a public host is unencrypted. Prefer https://."
            textSize = 24f
            setTextColor(C_INSTRUMENT_AMBER)
            setPadding(0, dp(12), 0, 0)
            visibility = View.GONE
        }
        urlInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) {
                publicHttpWarning.visibility =
                    if (isInsecurePublicHttpUrl(s?.toString().orEmpty())) View.VISIBLE else View.GONE
            }
        })
        urlCard.addView(urlInput)
        urlCard.addView(publicHttpWarning)
        val urlChipsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(16), 0, 0)
        }
        listOf("http://", "https://", ":8096", ":4533").forEachIndexed { idx, chip ->
            urlChipsRow.addView(Button(this).apply {
                text = chip
                textSize = 24f
                fontFeatureSettings = "tnum"
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                styleCockpitButton(button = this, fillColor = C_MACHINED_GRAPHITE, textColor = C_PHOSPHOR_WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < 3) setMargins(0, 0, dp(16), 0)
                }
                setOnClickListener {
                    val current = urlInput.text.toString()
                    val updated = if (chip.startsWith(":")) {
                        current.replace(Regex(":\\d+$"), "") + chip
                    } else {
                        chip + current.replace(Regex("^https?://"), "")
                    }
                    urlInput.setText(updated)
                    urlInput.setSelection(updated.length)
                }
            })
        }
        urlCard.addView(urlChipsRow)
        mainLayout.addView(urlCard)

        // 3. Authentication
        val authCard = createCockpitCard()
        authCard.addView(TextView(this).apply {
            text = "3. Authentication"
            textSize = 32f
            setTypeface(null, Typeface.BOLD)
            setTextColor(C_PHOSPHOR_WHITE)
            setPadding(0, 0, 0, dp(14))
        })

        val authMethodRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(16))
        }
        val quickConnectTabBtn = Button(this).apply {
            text = "QuickConnect (Selected)"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_SIGNAL_ORANGE,
                textColor = C_CARBON_OBSIDIAN,
                strokeColor = C_BURNT_AMBER
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, dp(16), 0)
            }
        }
        val passwordTabBtn = Button(this).apply {
            text = "Username & Password"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_MACHINED_GRAPHITE,
                textColor = C_INSTRUMENT_GREY,
                strokeColor = C_SPECULAR_HAIRLINE
            )
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        authMethodRow.addView(quickConnectTabBtn)
        authMethodRow.addView(passwordTabBtn)
        authCard.addView(authMethodRow)

        val quickConnectContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        quickConnectContainer.addView(TextView(this).apply {
            text = "In your Jellyfin phone or web app: open User Profile → Quick Connect and enter the 6-digit code."
            textSize = 24f
            setTextColor(C_INSTRUMENT_GREY)
            setPadding(0, 0, 0, dp(14))
        })
        val generateCodeBtn = Button(this).apply {
            text = "Generate 6-Digit QuickConnect Code"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_SIGNAL_ORANGE,
                textColor = C_CARBON_OBSIDIAN,
                strokeColor = C_BURNT_AMBER
            )
        }
        val codeDisplayView = TextView(this).apply {
            textSize = 48f
            fontFeatureSettings = "tnum"
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(C_INSTRUMENT_AMBER)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(16))
            visibility = View.GONE
        }
        quickConnectContainer.addView(generateCodeBtn)
        quickConnectContainer.addView(codeDisplayView)
        authCard.addView(quickConnectContainer)

        val passwordContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val userInput = EditText(this).apply {
            hint = "Username"
            textSize = 24f
            setTextColor(C_PHOSPHOR_WHITE)
            setHintTextColor(C_ETCHED_SLATE)
            background = cockpitSurface(fillColor = C_MACHINED_GRAPHITE, strokeColor = C_SPECULAR_HAIRLINE)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            minimumHeight = dp(76)
            minHeight = dp(76)
        }
        val passInput = EditText(this).apply {
            hint = "Password"
            textSize = 24f
            setTextColor(C_PHOSPHOR_WHITE)
            setHintTextColor(C_ETCHED_SLATE)
            background = cockpitSurface(fillColor = C_MACHINED_GRAPHITE, strokeColor = C_SPECULAR_HAIRLINE)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            minimumHeight = dp(76)
            minHeight = dp(76)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val connectBtn = Button(this).apply {
            text = "Connect & Sync Library"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            styleCockpitButton(
                button = this,
                fillColor = C_SIGNAL_ORANGE,
                textColor = C_CARBON_OBSIDIAN,
                strokeColor = C_BURNT_AMBER
            )
        }
        passwordContainer.addView(userInput)
        passwordContainer.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(16)) })
        passwordContainer.addView(passInput)
        passwordContainer.addView(Space(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(16)) })
        passwordContainer.addView(connectBtn)
        authCard.addView(passwordContainer)
        authCard.addView(authFeedbackView)
        mainLayout.addView(authCard)

        fun updateAuthUi() {
            authFeedbackView.visibility = View.GONE
            if (selectedProvider == ServerType.NAVIDROME) {
                pollingJob?.cancel()
                authMethodRow.visibility = View.GONE
                quickConnectContainer.visibility = View.GONE
                passwordContainer.visibility = View.VISIBLE
            } else {
                authMethodRow.visibility = View.VISIBLE
                if (useQuickConnect) {
                    quickConnectContainer.visibility = View.VISIBLE
                    passwordContainer.visibility = View.GONE
                } else {
                    pollingJob?.cancel()
                    quickConnectContainer.visibility = View.GONE
                    passwordContainer.visibility = View.VISIBLE
                }
            }
        }

        jellyfinBtn.setOnClickListener {
            selectedProvider = ServerType.JELLYFIN
            jellyfinBtn.text = "Jellyfin (Selected)"
            styleCockpitButton(jellyfinBtn, C_SIGNAL_ORANGE, C_CARBON_OBSIDIAN, C_BURNT_AMBER)
            navidromeBtn.text = "Navidrome / Subsonic"
            styleCockpitButton(navidromeBtn, C_MACHINED_GRAPHITE, C_INSTRUMENT_GREY, C_SPECULAR_HAIRLINE)
            updateAuthUi()
        }

        navidromeBtn.setOnClickListener {
            selectedProvider = ServerType.NAVIDROME
            navidromeBtn.text = "Navidrome (Selected)"
            styleCockpitButton(navidromeBtn, C_SIGNAL_ORANGE, C_CARBON_OBSIDIAN, C_BURNT_AMBER)
            jellyfinBtn.text = "Jellyfin"
            styleCockpitButton(jellyfinBtn, C_MACHINED_GRAPHITE, C_INSTRUMENT_GREY, C_SPECULAR_HAIRLINE)
            updateAuthUi()
        }

        quickConnectTabBtn.setOnClickListener {
            useQuickConnect = true
            quickConnectTabBtn.text = "QuickConnect (Selected)"
            styleCockpitButton(quickConnectTabBtn, C_SIGNAL_ORANGE, C_CARBON_OBSIDIAN, C_BURNT_AMBER)
            passwordTabBtn.text = "Username & Password"
            styleCockpitButton(passwordTabBtn, C_MACHINED_GRAPHITE, C_INSTRUMENT_GREY, C_SPECULAR_HAIRLINE)
            updateAuthUi()
        }

        passwordTabBtn.setOnClickListener {
            useQuickConnect = false
            passwordTabBtn.text = "Username & Password (Selected)"
            styleCockpitButton(passwordTabBtn, C_SIGNAL_ORANGE, C_CARBON_OBSIDIAN, C_BURNT_AMBER)
            quickConnectTabBtn.text = "QuickConnect"
            styleCockpitButton(quickConnectTabBtn, C_MACHINED_GRAPHITE, C_INSTRUMENT_GREY, C_SPECULAR_HAIRLINE)
            updateAuthUi()
        }

        generateCodeBtn.setOnClickListener {
            if (pollingJob?.isActive == true) {
                pollingJob?.cancel()
                pollingJob = null
                codeDisplayView.visibility = View.GONE
                generateCodeBtn.text = "Generate 6-Digit QuickConnect Code"
                styleCockpitButton(generateCodeBtn, C_SIGNAL_ORANGE, C_CARBON_OBSIDIAN, C_BURNT_AMBER)
                showSetupStatus(
                    message = "QuickConnect polling cancelled. You can edit the URL or request a new code.",
                    color = C_INSTRUMENT_GREY,
                    scrollToTop = false
                )
                return@setOnClickListener
            }

            val normalized = normalizeServerUrl(urlInput.text.toString().trim())
            if (normalized.isBlank()) {
                showSetupStatus(
                    message = "Please enter your Jellyfin Server URL above.",
                    color = C_CRIMSON_PULSE,
                    scrollToTop = true
                )
                return@setOnClickListener
            }
            showSetupStatus(
                message = "Requesting QuickConnect code...",
                color = C_INSTRUMENT_AMBER,
                scrollToTop = false
            )
            generateCodeBtn.isEnabled = false

            val automotiveDeviceId = ServerConfigRepository.shared.resolveDeviceId("openplayer-automotive")
            activityScope.launch {
                val res = jellyfinProvider.initiateQuickConnect(
                    baseUrl = normalized,
                    deviceId = automotiveDeviceId,
                    deviceName = "OpenPlayer Automotive"
                )
                res.fold(
                    onSuccess = { challenge ->
                        generateCodeBtn.isEnabled = true
                        generateCodeBtn.text = "Cancel / Request New Code"
                        styleCockpitButton(generateCodeBtn, C_MACHINED_GRAPHITE, C_PHOSPHOR_WHITE, C_SPECULAR_HAIRLINE)
                        codeDisplayView.visibility = View.VISIBLE
                        codeDisplayView.text = challenge.code
                        showSetupStatus(
                            message = "Waiting for approval in your Jellyfin app...",
                            color = C_INSTRUMENT_AMBER,
                            scrollToTop = false
                        )
                        pollingJob?.cancel()
                        pollingJob = activityScope.launch {
                            while (isActive) {
                                delay(3000)
                                val poll = jellyfinProvider.pollQuickConnect(
                                    baseUrl = normalized,
                                    secret = challenge.secret,
                                    deviceId = automotiveDeviceId,
                                    deviceName = "OpenPlayer Automotive"
                                )
                                val auth = poll.getOrNull()
                                if (auth != null) {
                                    completeSignInAndRoute(auth, jellyfinProvider, statusView)
                                    break
                                }
                            }
                        }
                    },
                    onFailure = { err ->
                        generateCodeBtn.isEnabled = true
                        generateCodeBtn.text = "Generate 6-Digit QuickConnect Code"
                        styleCockpitButton(generateCodeBtn, C_SIGNAL_ORANGE, C_CARBON_OBSIDIAN, C_BURNT_AMBER)
                        showSetupStatus(
                            message = friendlyErrorMessage(err),
                            color = C_CRIMSON_PULSE,
                            scrollToTop = true
                        )
                    }
                )
            }
        }

        connectBtn.setOnClickListener {
            val effectiveUrl = normalizeServerUrl(urlInput.text.toString().trim())
            val user = userInput.text.toString().trim()
            val pass = passInput.text.toString().trim()
            if (effectiveUrl.isBlank() || user.isBlank()) {
                showSetupStatus(
                    message = "Please enter both your Server URL and Username.",
                    color = C_CRIMSON_PULSE,
                    scrollToTop = true
                )
                return@setOnClickListener
            }
            showSetupStatus(
                message = "Connecting to server...",
                color = C_INSTRUMENT_AMBER,
                scrollToTop = false
            )
            connectBtn.isEnabled = false

            val automotiveDeviceId = ServerConfigRepository.shared.resolveDeviceId("openplayer-automotive")
            activityScope.launch {
                val provider = if (selectedProvider == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                val res = provider.authenticateByName(
                    baseUrl = effectiveUrl,
                    username = user,
                    password = pass,
                    deviceId = automotiveDeviceId,
                    deviceName = "OpenPlayer Automotive"
                )
                res.fold(
                    onSuccess = { auth ->
                        completeSignInAndRoute(auth, provider, statusView)
                    },
                    onFailure = { err ->
                        android.util.Log.e("CarSignIn", "Authentication failed for $effectiveUrl user=$user", err)
                        connectBtn.isEnabled = true
                        val detail = err.message?.takeIf { it.isNotBlank() } ?: err::class.java.simpleName
                        showSetupStatus(
                            message = "${friendlyErrorMessage(err)}\n[$detail]",
                            color = C_CRIMSON_PULSE,
                            scrollToTop = true
                        )
                    }
                )
            }
        }

        rootScroll.addView(mainLayout)
        rootLayout.addView(rootScroll)
        showScreen(rootLayout)
    }
}
