package org.openplayer.ui.mobile

import androidx.compose.animation.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.openplayer.core.billing.BillingProductIds
import org.openplayer.core.billing.SubscriptionManager
import org.openplayer.core.cache.DualTierCacheManager
import org.openplayer.core.database.CatalogSearchResults
import org.openplayer.core.database.CatalogSyncCoordinator
import org.openplayer.core.database.CatalogSyncState
import org.openplayer.core.database.OpenPlayerCatalogRepository
import org.openplayer.core.database.PeriodicSyncPolicy
import org.openplayer.core.database.ServerConfigRepository
import org.openplayer.core.jam.PartyJamCoordinator
import org.openplayer.core.model.*
import org.openplayer.core.playback.CastBridge
import org.openplayer.core.playback.CastPlaybackState
import org.openplayer.core.playback.PlaybackEngineStatus
import org.openplayer.core.playback.PlaybackQueueController
import org.openplayer.core.playback.TrackTapOutcome
import org.openplayer.core.provider.QuickConnectChallenge
import org.openplayer.core.provider.ServerConnectionConfig
import org.openplayer.core.provider.JamRemoteCommand
import org.openplayer.core.provider.isDemo
import org.openplayer.core.provider.jellyfin.JellyfinMusicProvider
import org.openplayer.core.provider.navidrome.NavidromeMusicProvider
import org.openplayer.core.provider.isInsecurePublicHttpUrl
import org.openplayer.core.provider.normalizeServerUrl
import org.openplayer.core.provider.resolveProvider
import org.openplayer.core.provider.supportsPartyJam
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Normative tokens from DESIGN.md ("The Night Cockpit Studio").
 */
internal object CockpitTokens {
    val SignalOrange = Color(0xFFF97316)
    val BurntAmber = Color(0xFFEA580C)
    val InstrumentAmber = Color(0xFFFBBF24)
    val CrimsonPulse = Color(0xFFF43F5E)
    val CarbonObsidian = Color(0xFF0A0B0E)
    val AnodizedCharcoal = Color(0xFF12141A)
    val MachinedGraphite = Color(0xFF1A1D26)
    val SpecularHairline = Color(0xFF262A36)
    val WarmAmberHairline = Color(0xFF38261A)
    val PhosphorWhite = Color(0xFFF8FAFC)
    val InstrumentGrey = Color(0xFF94A3B8)
    val EtchedSlate = Color(0xFF64748B)

    val HairlineBorder = BorderStroke(1.dp, SpecularHairline)
    val HeroBorder = BorderStroke(1.dp, WarmAmberHairline)
    val AmberBorder = BorderStroke(1.dp, InstrumentAmber)
    val CrimsonSurface = Color(0xFF2A1215)
    val CrimsonBorder = BorderStroke(1.dp, CrimsonPulse)

    val TabularStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum"
    )
}

internal const val PRIVACY_POLICY_URL = "https://openplayer.org/privacy"

internal data class ExternalLinkQrModalState(
    val title: String,
    val url: String,
    val description: String
)

internal fun openExternalLinkWithFallback(
    title: String,
    url: String,
    description: String,
    openUri: (String) -> Unit,
    onShowQrFallback: (ExternalLinkQrModalState) -> Unit
): Boolean {
    return runCatching {
        openUri(url)
        true
    }.getOrElse {
        onShowQrFallback(
            ExternalLinkQrModalState(
                title = title,
                url = url,
                description = description
            )
        )
        false
    }
}

enum class MobileNavTab(val label: String) {
    HOME("Home"),
    LIBRARY("Library"),
    FAVOURITES("Favourites"),
    SETTINGS("Settings")
}

sealed class LibraryViewDetail {
    data object None : LibraryViewDetail()
    data object RecentlyPlayedList : LibraryViewDetail()
    data class AlbumDetail(val album: Album) : LibraryViewDetail()
    data class ArtistDetail(val artist: Artist) : LibraryViewDetail()
    data class PlaylistDetail(val playlist: Playlist) : LibraryViewDetail()
    data class GenreDetail(val genre: String) : LibraryViewDetail()
}

enum class LibrarySubCategory(val label: String) {
    PLAYLISTS("Playlists"),
    ARTISTS("Artists"),
    ALBUMS("Albums"),
    GENRES("Genres")
}

internal val DEFAULT_LIBRARY_SUBCATEGORY = LibrarySubCategory.PLAYLISTS

@Composable
fun OpenPlayerAppRoot(
    initialJamUri: String? = null,
    onJamUriConsumed: (() -> Unit)? = null,
    initialOpenSubscriptionModal: Boolean = false,
    initialSubscriptionTier: SubscriptionPlanTier? = null,
    onSubscriptionDeepLinkConsumed: (() -> Unit)? = null,
    onPurchaseSubscriptionTier: ((SubscriptionPlanTier) -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val catalogRepo = remember { OpenPlayerCatalogRepository.shared }
    val cacheManager = remember { DualTierCacheManager.shared }
    val queueController = remember { PlaybackQueueController.shared }
    val jamCoordinator = remember { PartyJamCoordinator.shared }
    val jellyfinProvider = remember { JellyfinMusicProvider() }
    val navidromeProvider = remember { NavidromeMusicProvider() }

    val activeServerConfig by ServerConfigRepository.shared.activeConfig.collectAsState()

    val nav = remember { MobileNavigationState() }

    // Jam UI & Dialog State
    var showJoinJamDialog by remember { mutableStateOf(false) }
    var showHostJamQrDialog by remember { mutableStateOf(false) }
    var jamBannerMessage by remember { mutableStateOf<String?>(null) }
    var isJamBannerError by remember { mutableStateOf(false) }

    // Cast UI State
    val castState by CastBridge.state.collectAsState()
    var showCastSheet by remember { mutableStateOf(false) }

    // Subscription Modal State
    var showSubscriptionModal by remember { mutableStateOf(false) }
    var subscriptionModalTier by remember { mutableStateOf(SubscriptionPlanTier.ANNUAL) }
    var subscriptionModalFeature by remember { mutableStateOf<ProFeature?>(null) }

    // Library drill-down state
    var librarySubCategory by remember { mutableStateOf(DEFAULT_LIBRARY_SUBCATEGORY) }

    // Hoisted scroll states so drill-down into albums/playlists and back preserves scroll position
    val homeListState = rememberLazyListState()
    val albumsListState = rememberLazyListState()
    val playlistsListState = rememberLazyListState()
    val artistsListState = rememberLazyListState()
    val genresListState = rememberLazyListState()
    val favouritesListState = rememberLazyListState()
    val searchListState = rememberLazyListState()
    var searchQuery by remember { mutableStateOf("") }

    val onSwitchTab: (MobileNavTab) -> Unit = { tab ->
        nav.switchTab(tab) {
            scope.launch {
                when (tab) {
                    MobileNavTab.HOME -> homeListState.animateScrollToItem(0)
                    MobileNavTab.FAVOURITES -> favouritesListState.animateScrollToItem(0)
                    MobileNavTab.LIBRARY -> {
                        when (librarySubCategory) {
                            LibrarySubCategory.ALBUMS -> albumsListState.animateScrollToItem(0)
                            LibrarySubCategory.PLAYLISTS -> playlistsListState.animateScrollToItem(0)
                            LibrarySubCategory.ARTISTS -> artistsListState.animateScrollToItem(0)
                            LibrarySubCategory.GENRES -> genresListState.animateScrollToItem(0)
                        }
                    }
                    MobileNavTab.SETTINGS -> Unit
                }
            }
        }
    }

    val playbackState by queueController.state.collectAsState()
    val dspConfig by queueController.dspConfig.collectAsState()
    val queueBehaviorConfig by queueController.queueBehaviorConfig.collectAsState()
    val subscriptionState by SubscriptionManager.shared.state.collectAsState()
    val isPro = subscriptionState.isPro
    val qualityConfig by cacheManager.qualityConfig.collectAsState()
    val cachedEntries by cacheManager.entriesByTrackId.collectAsState()
    val pinnedPlaylists by cacheManager.pinnedPlaylists.collectAsState()
    val pinnedAlbums by cacheManager.pinnedAlbums.collectAsState()
    val pinFavoritesEnabled by cacheManager.pinFavoritesEnabled.collectAsState()
    val activeDownloads by cacheManager.activeDownloads.collectAsState()
    val jamState by jamCoordinator.jamState.collectAsState()

    val allAlbums by catalogRepo.allAlbumsFlow.collectAsState(initial = emptyList())
    val allPlaylists by catalogRepo.allPlaylistsFlow.collectAsState(initial = emptyList())
    val allArtists by catalogRepo.allArtistsFlow.collectAsState(initial = emptyList())
    val allTracks by catalogRepo.allTracksFlow.collectAsState(initial = emptyList())
    val playlistTracksMap by catalogRepo.playlistTracksFlow.collectAsState()
    val syncState by catalogRepo.syncState.collectAsState()

    val cachedTrackIds = remember(cachedEntries) { cachedEntries.keys }

    LaunchedEffect(cachedTrackIds) {
        catalogRepo.updateCachedTrackIds(cachedTrackIds)
    }

    // Automatically switch Library subcategory to Playlists when Offline Mode is enabled
    LaunchedEffect(qualityConfig.offlineOnlyMode) {
        if (qualityConfig.offlineOnlyMode) {
            librarySubCategory = LibrarySubCategory.PLAYLISTS
            nav.libraryDetail = LibraryViewDetail.None
        }
    }

    // Rolling LRU cache: automatically cache played track & prebuffer upcoming tracks
    LaunchedEffect(playbackState.currentTrack?.id, playbackState.isPlaying) {
        val currentTrack = playbackState.currentTrack ?: return@LaunchedEffect
        val server = activeServerConfig ?: return@LaunchedEffect
        if (playbackState.isPlaying && !qualityConfig.offlineOnlyMode) {
            val provider = if (server.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
            cacheManager.cacheStreamedTrackToRolling(currentTrack, provider, server)
            val prebufferCount = qualityConfig.prebufferNextTrackCount.coerceAtLeast(0)
            val nextTracks = playbackState.queue
                .drop(playbackState.currentIndex + 1)
                .take(prebufferCount)
            for (next in nextTracks) {
                cacheManager.cacheStreamedTrackToRolling(next.track, provider, server)
            }
        }
    }

    val favoriteTracks = remember(allTracks, qualityConfig.offlineOnlyMode, cachedTrackIds) {
        allTracks.filter { it.isFavorite && (!qualityConfig.offlineOnlyMode || it.id in cachedTrackIds) }
    }
    val shuffleableTracksCount = remember(allTracks, qualityConfig.offlineOnlyMode, cachedTrackIds) {
        allTracks.count { !it.isPodcast && (!qualityConfig.offlineOnlyMode || it.id in cachedTrackIds) }
    }
    val shuffleableFavoriteTracksCount = remember(favoriteTracks) {
        favoriteTracks.count { !it.isPodcast }
    }

    val displayedPlaylists = remember(allPlaylists, qualityConfig.offlineOnlyMode, pinnedPlaylists, cachedTrackIds) {
        if (!qualityConfig.offlineOnlyMode) {
            allPlaylists
        } else {
            allPlaylists.filter { pl ->
                pl.id in pinnedPlaylists || catalogRepo.getPlaylistTracksOrdered(pl.id, offlineOnly = true).isNotEmpty()
            }
        }
    }

    val displayedAlbums = remember(allAlbums, qualityConfig.offlineOnlyMode, pinnedAlbums, cachedTrackIds) {
        if (!qualityConfig.offlineOnlyMode) {
            allAlbums
        } else {
            allAlbums.filter { alb ->
                alb.id in pinnedAlbums || catalogRepo.getAlbumTracksOrdered(alb.id, offlineOnly = true).isNotEmpty()
            }
        }
    }

    val displayedArtists = remember(allArtists, qualityConfig.offlineOnlyMode, cachedTrackIds) {
        if (!qualityConfig.offlineOnlyMode) {
            allArtists
        } else {
            allArtists.filter { art -> catalogRepo.getArtistTracks(art.id, offlineOnly = true).isNotEmpty() }
        }
    }

    val getArtworkUrl: (artworkId: String?, sizePx: Int) -> String? = remember(activeServerConfig) {
        { artworkId, sizePx ->
            val config = activeServerConfig
            if (config != null && !artworkId.isNullOrBlank()) {
                val provider = if (config.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                provider.buildArtworkUrl(config, artworkId, sizePx)
            } else null
        }
    }

    val nowPlayingArtworkUrl = remember(activeServerConfig, playbackState.currentTrack) {
        val track = playbackState.currentTrack
        val artId = track?.artworkId ?: track?.albumId ?: track?.id
        getArtworkUrl(artId, 600)
    }

    val onToggleFavorite: (Track) -> Unit = { track ->
        val newFav = !track.isFavorite
        scope.launch {
            catalogRepo.updateTrackFavorite(track.id, newFav)
            queueController.updateTrackFavorite(track.id, newFav)
            if (pinFavoritesEnabled) {
                val server = activeServerConfig
                val provider = server?.let { if (it.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider }
                cacheManager.setPinFavoritesEnabled(
                    enabled = true,
                    favoriteTracks = catalogRepo.getFavoriteTracks(offlineOnly = false),
                    provider = provider,
                    serverConfig = server
                )
            }
        }
    }

    val onJoinJamByLinkOrCode: (String) -> Unit = { rawInput ->
        val server = activeServerConfig
        val decodeResult = runCatching { jamCoordinator.decodeQrDeepLink(rawInput) }
        val payload = decodeResult.getOrNull()
        if (decodeResult.isFailure || payload == null) {
            jamBannerMessage = "Could not join Jam: ${decodeResult.exceptionOrNull()?.message ?: "Invalid Jam link"}"
            isJamBannerError = true
        } else if (payload.providerType != ServerType.JELLYFIN) {
            jamBannerMessage = "Party Jam requires a Jellyfin server. Navidrome / Subsonic sessions are not supported yet."
            isJamBannerError = true
        } else {
            val resolvedServer = if (payload.serverUrl.isNotBlank() && payload.relayToken.isNotBlank()) {
                val shouldUpdateGuestConfig = server == null ||
                    server.baseUrl != payload.serverUrl ||
                    server.providerType != payload.providerType ||
                    server.accessToken.isBlank() ||
                    server.deviceName == "Guest Controller"
                if (shouldUpdateGuestConfig) {
                    val guestConfig = ServerConnectionConfig(
                        serverId = payload.serverId.ifBlank { "jam-guest-session" },
                        serverName = "${payload.hostUserName.ifBlank { "Host" }}'s Library",
                        baseUrl = payload.serverUrl,
                        providerType = payload.providerType,
                        userId = payload.hostUserId.ifBlank { "guest-user" },
                        username = "Guest (${payload.hostUserName.ifBlank { "Host" }})",
                        accessToken = payload.relayToken,
                        deviceId = ServerConfigRepository.shared.resolveDeviceId("openplayer-guest"),
                        deviceName = "Guest Controller"
                    )
                    ServerConfigRepository.shared.setServerConfig(guestConfig)
                    guestConfig
                } else {
                    server
                }
            } else {
                server
            }

            if (resolvedServer != null) {
                val effectiveProviderType = payload.providerType
                val provider = if (effectiveProviderType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                scope.launch {
                    val res = jamCoordinator.joinJamFromQrUri(provider, resolvedServer, rawInput)
                    res.onSuccess { state ->
                        jamBannerMessage = "Connected to Party Jam (${state.jamGroupId}) as Guest Controller!"
                        isJamBannerError = false
                        showJoinJamDialog = false
                    }.onFailure { err ->
                        jamBannerMessage = "Could not join Jam: ${err.message ?: "Invalid Jam link"}"
                        isJamBannerError = true
                    }
                }
            } else {
                jamBannerMessage = "Connect your music server first to join Party Jam."
                isJamBannerError = true
            }
        }
    }

    // Auto-join if launched via Jam Deep Link intent.
    // IMPORTANT: Delegate to `onJoinJamByLinkOrCode(uri)` which launches inside `scope` (not inside
    // `LaunchedEffect(initialJamUri)`), so calling `onJamUriConsumed?.invoke()` and updating
    // `activeServerConfig` never cancels the in-flight `joinJamFromQrUri` coroutine.
    LaunchedEffect(initialJamUri) {
        val uri = initialJamUri
        if (!uri.isNullOrBlank()) {
            onJamUriConsumed?.invoke()
            onJoinJamByLinkOrCode(uri)
        }
    }

    // Guest controller playback interception when Jam is active
    val handleTogglePlayPause: () -> Unit = {
        if (jamState.isActive && jamState.role == JamRole.GUEST_CONTROLLER) {
            val server = activeServerConfig
            if (server != null) {
                val provider = if (server.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                scope.launch {
                    jamCoordinator.sendGuestPlaybackControl(provider, server, JamRemoteCommand.TogglePlayPause)
                }
            }
        } else {
            if (playbackState.errorMessage != null) {
                queueController.clearPlaybackError()
                queueController.play()
            } else {
                queueController.togglePlayPause()
            }
        }
    }

    val handleNext: () -> Unit = {
        if (jamState.isActive && jamState.role == JamRole.GUEST_CONTROLLER) {
            val server = activeServerConfig
            if (server != null) {
                val provider = if (server.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                scope.launch {
                    jamCoordinator.sendGuestPlaybackControl(provider, server, JamRemoteCommand.SkipNext)
                }
            }
        } else {
            queueController.skipToNext(respectRepeatOne = false)
        }
    }

    val handlePrevious: () -> Unit = {
        if (jamState.isActive && jamState.role == JamRole.GUEST_CONTROLLER) {
            val server = activeServerConfig
            if (server != null) {
                val provider = if (server.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                scope.launch {
                    jamCoordinator.sendGuestPlaybackControl(provider, server, JamRemoteCommand.SkipPrevious)
                }
            }
        } else {
            queueController.skipToPrevious()
        }
    }

    val handleSeek: (Long) -> Unit = { posMs ->
        if (jamState.isActive && jamState.role == JamRole.GUEST_CONTROLLER) {
            val server = activeServerConfig
            if (server != null) {
                val provider = if (server.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                scope.launch {
                    jamCoordinator.sendGuestPlaybackControl(provider, server, JamRemoteCommand.SeekTo(posMs))
                }
            }
        } else {
            queueController.seekTo(posMs)
        }
    }

    val openPaywall: (ProFeature?, SubscriptionPlanTier) -> Unit = { feature, tier ->
        SubscriptionManager.shared.clearMessages()
        subscriptionModalFeature = feature
        subscriptionModalTier = tier
        showSubscriptionModal = true
    }

    LaunchedEffect(initialOpenSubscriptionModal, initialSubscriptionTier) {
        if (initialOpenSubscriptionModal) {
            subscriptionModalTier = initialSubscriptionTier ?: SubscriptionPlanTier.ANNUAL
            subscriptionModalFeature = null
            SubscriptionManager.shared.clearMessages()
            showSubscriptionModal = true
            onSubscriptionDeepLinkConsumed?.invoke()
        }
    }

    LaunchedEffect(jamBannerMessage) {
        val msg = jamBannerMessage
        if (msg != null && msg.startsWith("Added \"")) {
            delay(2500)
            if (jamBannerMessage == msg) {
                jamBannerMessage = null
            }
        }
    }

    val handleTrackTap: (Track, List<Track>, Int, String, QueueSourceType) -> Unit = { tappedTrack, fallbackTracks, fallbackStartIndex, title, sourceType ->
        if (jamState.isActive && jamState.role == JamRole.GUEST_CONTROLLER) {
            val server = activeServerConfig
            if (server != null) {
                val provider = if (server.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                scope.launch {
                    val res = jamCoordinator.playTrackListInJam(
                        provider = provider,
                        config = server,
                        tracks = fallbackTracks,
                        startIndex = fallbackStartIndex,
                        shuffled = false,
                        title = title,
                        isSingleTrackTap = true
                    )
                    res.onSuccess {
                        jamBannerMessage = "Sent \"${tappedTrack.title}\" to Jam Host!"
                        isJamBannerError = false
                    }.onFailure { err ->
                        jamBannerMessage = "Could not play on Jam Host: ${err.message}"
                        isJamBannerError = true
                    }
                }
            }
        } else {
            val outcome = queueController.handleTrackTap(
                tappedTrack = tappedTrack,
                fallbackTracks = fallbackTracks,
                fallbackStartIndex = fallbackStartIndex,
                sourceType = sourceType,
                sourceTitle = title
            )
            if (outcome == TrackTapOutcome.ADDED_NEXT_KEPT_PLAYING) {
                jamBannerMessage = "Added \"${tappedTrack.title}\" to play next"
                isJamBannerError = false
            }
        }
    }

    val handlePlayTrackList: (List<Track>, Int?, Boolean, String, QueueSourceType) -> Unit = { tracks, startIndex, shuffled, title, sourceType ->
        if (jamState.isActive && jamState.role == JamRole.GUEST_CONTROLLER) {
            val server = activeServerConfig
            if (server != null) {
                val provider = if (server.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                scope.launch {
                    val res = jamCoordinator.playTrackListInJam(
                        provider = provider,
                        config = server,
                        tracks = tracks,
                        startIndex = startIndex ?: 0,
                        shuffled = shuffled,
                        title = title
                    )
                    res.onSuccess {
                        jamBannerMessage = "Playing \"$title\" on Jam Host (${tracks.size} tracks)!"
                        isJamBannerError = false
                    }.onFailure { err ->
                        jamBannerMessage = "Could not play on Jam Host: ${err.message}"
                        isJamBannerError = true
                    }
                }
            }
        } else {
            queueController.playTrackList(
                tracks = tracks,
                startIndex = startIndex,
                startShuffled = shuffled,
                sourceType = sourceType,
                sourceTitle = title
            )
        }
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = CockpitTokens.SignalOrange,
            onPrimary = CockpitTokens.CarbonObsidian,
            secondary = CockpitTokens.InstrumentAmber,
            tertiary = CockpitTokens.CrimsonPulse,
            background = CockpitTokens.CarbonObsidian,
            surface = CockpitTokens.AnodizedCharcoal,
            surfaceVariant = CockpitTokens.MachinedGraphite,
            onSurface = CockpitTokens.PhosphorWhite,
            onSurfaceVariant = CockpitTokens.InstrumentGrey
        )
    ) {
        val server = activeServerConfig
        val uriHandler = LocalUriHandler.current
        var externalLinkQrModal by remember { mutableStateOf<ExternalLinkQrModalState?>(null) }
        val openExternalLinkOrQr: (title: String, url: String, description: String) -> Unit = { title, url, description ->
            openExternalLinkWithFallback(
                title = title,
                url = url,
                description = description,
                openUri = { uriHandler.openUri(it) },
                onShowQrFallback = { externalLinkQrModal = it }
            )
        }

        LaunchedEffect(server?.serverId) {
            val s = server ?: return@LaunchedEffect
            if (!s.isDemo) {
                catalogRepo.purgeDemoEntries()
            }
            if (!qualityConfig.offlineOnlyMode) {
                val provider = s.resolveProvider(jellyfinProvider, navidromeProvider)
                if (catalogRepo.getTracks().none { it.serverId == s.serverId }) {
                    catalogRepo.syncWithServer(provider, s, silent = false)
                } else {
                    CatalogSyncCoordinator.shared.runPeriodicSyncIfDue(
                        provider = provider,
                        config = s,
                        policy = PeriodicSyncPolicy(
                            incrementalIntervalMs = CatalogSyncCoordinator.DEFAULT_FOREGROUND_WIFI_INTERVAL_MS,
                            fullReconcileIntervalMs = CatalogSyncCoordinator.DEFAULT_FULL_RECONCILE_INTERVAL_MS,
                            allowFullReconciliation = false,
                            reconcilePinnedCache = false
                        ),
                        isUnmeteredNetwork = false,
                        silent = true
                    )
                }
            }
        }

        if (server == null) {
            ServerSetupWizardScreen(
                onConnectSuccess = { config ->
                    nav.reset()
                    ServerConfigRepository.shared.setServerConfig(config)
                },
                onLoadDemo = {
                    nav.reset()
                    ServerConfigRepository.shared.setServerConfig(org.openplayer.core.provider.DemoMusicProvider.demoServerConfig)
                },
                onOpenExternalLink = openExternalLinkOrQr
            )
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
                Scaffold(
                    containerColor = CockpitTokens.CarbonObsidian,
                    topBar = {
                    Surface(
                        color = CockpitTokens.AnodizedCharcoal,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f, fill = false)) {
                                        Text(
                                            text = "OpenPlayer",
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = CockpitTokens.PhosphorWhite
                                        )
                                        Text(
                                            text = server.providerType.displayName +
                                                if (qualityConfig.offlineOnlyMode) " • OFFLINE" else "",
                                            fontSize = 12.sp,
                                            color = CockpitTokens.InstrumentGrey,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Spacer(Modifier.width(12.dp))

                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (castState.isSupported) {
                                            PlatformCastButton(
                                                isConnected = castState.isConnected,
                                                isConnecting = castState.isConnecting,
                                                onOpenCastSheet = { showCastSheet = true },
                                                compact = true
                                            )
                                        }

                                        Surface(
                                            onClick = {
                                                if (nav.showSearch) nav.closeSearch() else nav.openSearch()
                                            },
                                            color = if (nav.showSearch) CockpitTokens.SignalOrange else CockpitTokens.MachinedGraphite,
                                            shape = RoundedCornerShape(10.dp),
                                            border = if (nav.showSearch) BorderStroke(1.dp, CockpitTokens.SignalOrange) else CockpitTokens.HairlineBorder,
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Icon(
                                                    imageVector = Icons.Filled.Search,
                                                    contentDescription = if (nav.showSearch) "Close Search" else "Search Library",
                                                    tint = if (nav.showSearch) CockpitTokens.CarbonObsidian else CockpitTokens.PhosphorWhite,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }

                                        FilterChip(
                                            selected = qualityConfig.offlineOnlyMode,
                                            onClick = {
                                                scope.launch {
                                                    cacheManager.updateQualityConfig(
                                                        qualityConfig.copy(offlineOnlyMode = !qualityConfig.offlineOnlyMode)
                                                    )
                                                }
                                            },
                                            colors = FilterChipDefaults.filterChipColors(
                                                containerColor = CockpitTokens.MachinedGraphite,
                                                labelColor = CockpitTokens.PhosphorWhite,
                                                selectedContainerColor = CockpitTokens.SignalOrange,
                                                selectedLabelColor = CockpitTokens.CarbonObsidian
                                            ),
                                            border = FilterChipDefaults.filterChipBorder(
                                                enabled = true,
                                                selected = qualityConfig.offlineOnlyMode,
                                                borderColor = CockpitTokens.SpecularHairline,
                                                selectedBorderColor = CockpitTokens.SignalOrange
                                            ),
                                            label = { Text(if (qualityConfig.offlineOnlyMode) "Offline" else "Online", fontWeight = FontWeight.SemiBold) }
                                        )

                                        FilterChip(
                                            selected = jamState.isActive,
                                            onClick = {
                                                if (jamState.isActive) {
                                                    jamCoordinator.leaveOrEndJam()
                                                } else {
                                                    showJoinJamDialog = true
                                                }
                                            },
                                            colors = FilterChipDefaults.filterChipColors(
                                                containerColor = CockpitTokens.MachinedGraphite,
                                                labelColor = CockpitTokens.PhosphorWhite,
                                                selectedContainerColor = CockpitTokens.SignalOrange,
                                                selectedLabelColor = CockpitTokens.CarbonObsidian
                                            ),
                                            border = FilterChipDefaults.filterChipBorder(
                                                enabled = true,
                                                selected = jamState.isActive,
                                                borderColor = CockpitTokens.SpecularHairline,
                                                selectedBorderColor = CockpitTokens.SignalOrange
                                            ),
                                            label = { Text(if (jamState.isActive) "In Jam" else "Join Jam", fontWeight = FontWeight.SemiBold) }
                                        )
                                    }
                                }

                                if (playbackState.errorMessage != null) {
                                    Spacer(Modifier.height(8.dp))
                                    Surface(
                                        color = CockpitTokens.CrimsonSurface,
                                        shape = RoundedCornerShape(8.dp),
                                        border = CockpitTokens.CrimsonBorder,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                playbackState.errorMessage ?: "",
                                                color = CockpitTokens.CrimsonPulse,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            TextButton(
                                                onClick = {
                                                    queueController.clearPlaybackError()
                                                    queueController.play()
                                                    PlaybackEngineStatus.retry()
                                                },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                                modifier = Modifier.height(28.dp)
                                            ) {
                                                Text("Retry", color = CockpitTokens.SignalOrange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                            }
                                            IconButton(
                                                onClick = { queueController.clearPlaybackError() },
                                                modifier = Modifier.size(24.dp)
                                            ) {
                                                Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = CockpitTokens.InstrumentGrey, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }

                                if (jamBannerMessage != null) {
                                    Spacer(Modifier.height(8.dp))
                                    Surface(
                                        color = if (isJamBannerError) CockpitTokens.CrimsonSurface else CockpitTokens.MachinedGraphite,
                                        shape = RoundedCornerShape(8.dp),
                                        border = if (isJamBannerError) CockpitTokens.CrimsonBorder else CockpitTokens.HeroBorder,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                jamBannerMessage ?: "",
                                                color = if (isJamBannerError) CockpitTokens.CrimsonPulse else CockpitTokens.InstrumentAmber,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.weight(1f)
                                            )
                                            IconButton(
                                                onClick = { jamBannerMessage = null },
                                                modifier = Modifier.size(24.dp)
                                            ) {
                                                Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = CockpitTokens.InstrumentGrey, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }

                                if (jamState.isActive) {
                                    Spacer(Modifier.height(10.dp))
                                    Surface(
                                        color = CockpitTokens.MachinedGraphite,
                                        shape = RoundedCornerShape(10.dp),
                                        border = CockpitTokens.HeroBorder,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    "Active Party Jam (${if (jamState.role == JamRole.HOST_SPEAKER) "Jam Host" else "Guest Controller"})",
                                                    color = CockpitTokens.InstrumentAmber,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                Text(
                                                    if (jamState.role == JamRole.HOST_SPEAKER) "Jam Host Mode: Audio active"
                                                    else "Guest Controller Mode: Audio muted locally",
                                                    color = CockpitTokens.InstrumentGrey,
                                                    fontSize = 11.sp
                                                )
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                if (jamState.role == JamRole.HOST_SPEAKER && !jamState.qrDeepLinkUri.isNullOrBlank()) {
                                                    OutlinedButton(
                                                        onClick = { showHostJamQrDialog = true },
                                                        shape = RoundedCornerShape(8.dp),
                                                        border = CockpitTokens.AmberBorder,
                                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                                    ) {
                                                        Icon(Icons.Default.QrCode, contentDescription = "QR Code", tint = CockpitTokens.InstrumentAmber, modifier = Modifier.size(14.dp))
                                                        Spacer(Modifier.width(4.dp))
                                                        Text("QR Code", color = CockpitTokens.InstrumentAmber, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                                    }
                                                }
                                                TextButton(onClick = { jamCoordinator.leaveOrEndJam() }) {
                                                    Text(if (jamState.role == JamRole.HOST_SPEAKER) "End" else "Leave", color = CockpitTokens.CrimsonPulse, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(color = CockpitTokens.SpecularHairline, thickness = 1.dp)
                        }
                    }
                },
                bottomBar = {
                    if (!nav.showNowPlayingFull && !nav.showQueueSheet) {
                        Column(modifier = Modifier.background(CockpitTokens.CarbonObsidian)) {
                            // --- Persistent Bottom "Now Playing" Bar ---
                            if (playbackState.currentTrack != null) {
                                NowPlayingMiniBar(
                                    state = playbackState,
                                    artworkUrl = nowPlayingArtworkUrl,
                                    castDeviceName = if (castState.isConnected) castState.activeDevice?.name else null,
                                    onOpenFullScreen = { nav.showNowPlayingFull = true },
                                    onTogglePlayPause = handleTogglePlayPause,
                                    onNext = handleNext,
                                    onToggleFavorite = {
                                        playbackState.currentTrack?.let { onToggleFavorite(it) }
                                    }
                                )
                            }

                            HorizontalDivider(color = CockpitTokens.SpecularHairline, thickness = 1.dp)

                            // Bottom Navigation Bar
                            NavigationBar(
                                containerColor = CockpitTokens.CarbonObsidian,
                                tonalElevation = 0.dp
                            ) {
                                MobileNavTab.entries.forEach { tab ->
                                    val isSelected = nav.currentTab == tab
                                    NavigationBarItem(
                                        selected = isSelected,
                                        onClick = { onSwitchTab(tab) },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = CockpitTokens.SignalOrange,
                                            selectedTextColor = CockpitTokens.SignalOrange,
                                            indicatorColor = CockpitTokens.MachinedGraphite,
                                            unselectedIconColor = CockpitTokens.InstrumentGrey,
                                            unselectedTextColor = CockpitTokens.InstrumentGrey
                                        ),
                                        icon = {
                                            when (tab) {
                                                MobileNavTab.HOME -> Icon(Icons.Filled.Home, contentDescription = tab.label)
                                                MobileNavTab.LIBRARY -> Icon(Icons.Filled.LibraryMusic, contentDescription = tab.label)
                                                MobileNavTab.FAVOURITES -> Icon(Icons.Filled.Favorite, contentDescription = tab.label)
                                                MobileNavTab.SETTINGS -> Icon(Icons.Filled.Settings, contentDescription = tab.label)
                                            }
                                        },
                                        label = { Text(tab.label, fontSize = 11.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium) }
                                    )
                                }
                            }
                        }
                    }
                }
            ) { padding ->
                Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                    if (nav.showSearch) {
                        SearchScreen(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            detail = nav.searchDetail,
                            onSelectDetail = { nav.searchDetail = it },
                            onBackFromDetail = { nav.searchDetail = LibraryViewDetail.None },
                            onCloseSearch = { nav.closeSearch() },
                            catalogRepo = catalogRepo,
                            cacheManager = cacheManager,
                            serverConfig = server,
                            jellyfinProvider = jellyfinProvider,
                            navidromeProvider = navidromeProvider,
                            offlineOnly = qualityConfig.offlineOnlyMode,
                            allTracksCount = if (qualityConfig.offlineOnlyMode) cachedTrackIds.size else allTracks.size,
                            artistsCount = displayedArtists.size,
                            albumsCount = displayedAlbums.size,
                            playlistsCount = displayedPlaylists.size,
                            pinnedAlbums = pinnedAlbums,
                            pinnedPlaylists = pinnedPlaylists,
                            cachedTrackIds = cachedTrackIds,
                            playlistTracksMap = playlistTracksMap,
                            activeDownloads = activeDownloads,
                            getArtworkUrl = getArtworkUrl,
                            onPlayTrackList = handlePlayTrackList,
                            onTrackTap = handleTrackTap,
                            onToggleFavorite = onToggleFavorite,
                            searchListState = searchListState
                        )
                    } else {
                        when (nav.currentTab) {
                            MobileNavTab.HOME -> HomeScreen(
                                catalogRepo = catalogRepo,
                                cacheManager = cacheManager,
                                serverConfig = server,
                                jellyfinProvider = jellyfinProvider,
                                navidromeProvider = navidromeProvider,
                                offlineOnly = qualityConfig.offlineOnlyMode,
                                pinnedAlbums = pinnedAlbums,
                                pinnedPlaylists = pinnedPlaylists,
                                cachedTrackIds = cachedTrackIds,
                                playlistTracksMap = playlistTracksMap,
                                activeDownloads = activeDownloads,
                                tracksCount = shuffleableTracksCount,
                                favoriteTracksCount = shuffleableFavoriteTracksCount,
                                getArtworkUrl = getArtworkUrl,
                                onPlayTrackList = handlePlayTrackList,
                                onTrackTap = handleTrackTap,
                                onToggleFavorite = onToggleFavorite,
                                homeListState = homeListState,
                                detail = nav.homeDetail,
                                onSelectDetail = { nav.pushHomeDetail(it) },
                                onBackToHome = { nav.handleBack() }
                            )

                        MobileNavTab.LIBRARY -> LibraryScreen(
                            catalogRepo = catalogRepo,
                            cacheManager = cacheManager,
                            serverConfig = server,
                            jellyfinProvider = jellyfinProvider,
                            navidromeProvider = navidromeProvider,
                            subCategory = librarySubCategory,
                            onSelectSubCategory = {
                                librarySubCategory = it
                                nav.libraryDetail = LibraryViewDetail.None
                            },
                            detail = nav.libraryDetail,
                            onSelectDetail = { nav.libraryDetail = it },
                            onBackToLibrary = { nav.libraryDetail = LibraryViewDetail.None },
                            albums = displayedAlbums,
                            artists = displayedArtists,
                            playlists = displayedPlaylists,
                            pinnedAlbums = pinnedAlbums,
                            pinnedPlaylists = pinnedPlaylists,
                            cachedTrackIds = cachedTrackIds,
                            playlistTracksMap = playlistTracksMap,
                            activeDownloads = activeDownloads,
                            offlineOnly = qualityConfig.offlineOnlyMode,
                            getArtworkUrl = getArtworkUrl,
                            onPlayTrackList = handlePlayTrackList,
                            onTrackTap = handleTrackTap,
                            onToggleFavorite = onToggleFavorite,
                            albumsListState = albumsListState,
                            playlistsListState = playlistsListState,
                            artistsListState = artistsListState,
                            genresListState = genresListState
                        )

                        MobileNavTab.FAVOURITES -> FavouritesScreen(
                            favoriteTracks = favoriteTracks,
                            pinFavoritesEnabled = pinFavoritesEnabled,
                            cachedTrackIds = cachedTrackIds,
                            downloadProgress = activeDownloads[cacheManager.downloadKey(PinTargetType.FAVORITES_COLLECTION, "favorites")],
                            onTogglePinFavorites = { enabled ->
                                scope.launch {
                                    val provider = if (server.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                                    cacheManager.setPinFavoritesEnabled(
                                        enabled = enabled,
                                        favoriteTracks = catalogRepo.getFavoriteTracks(offlineOnly = false),
                                        provider = provider,
                                        serverConfig = server
                                    )
                                }
                            },
                            onPlayTrackList = { tracks, startIndex, shuffled ->
                                handlePlayTrackList(
                                    tracks,
                                    startIndex,
                                    shuffled,
                                    "Favourites",
                                    QueueSourceType.FAVORITES
                                )
                            },
                            onTrackTap = { tappedTrack, fallbackTracks, fallbackStartIndex ->
                                handleTrackTap(
                                    tappedTrack,
                                    fallbackTracks,
                                    fallbackStartIndex,
                                    "Favourites",
                                    QueueSourceType.FAVORITES
                                )
                            },
                            onToggleFavorite = onToggleFavorite,
                            favouritesListState = favouritesListState
                        )

                        MobileNavTab.SETTINGS -> SettingsAndDspScreen(
                            serverConfig = server,
                            catalogRepo = catalogRepo,
                            cacheManager = cacheManager,
                            jellyfinProvider = jellyfinProvider,
                            navidromeProvider = navidromeProvider,
                            syncState = syncState,
                            onSyncLibrary = {
                                scope.launch {
                                    val provider = server.resolveProvider(jellyfinProvider, navidromeProvider)
                                    catalogRepo.syncWithServer(provider, server, forceFullSync = true)
                                }
                            },
                            onDisconnectServer = {
                                scope.launch {
                                    searchQuery = ""
                                    nav.reset()
                                    ServerConfigRepository.shared.clearServerConfig()
                                    catalogRepo.clear()
                                }
                            },
                            qualityConfig = qualityConfig,
                            onUpdateQuality = { scope.launch { cacheManager.updateQualityConfig(it) } },
                            dspConfig = dspConfig,
                            onUpdateDsp = { queueController.updateDspConfig(it) },
                            queueBehaviorConfig = queueBehaviorConfig,
                            onUpdateQueueBehavior = { queueController.updateQueueBehaviorConfig(it) },
                            subscriptionState = subscriptionState,
                            onOpenPaywall = { feature -> openPaywall(feature, SubscriptionPlanTier.ANNUAL) },
                            onManageSubscription = {
                                openExternalLinkOrQr(
                                    "Manage Subscription",
                                    BillingProductIds.PLAY_STORE_MANAGE_SUBS_URL,
                                    "Open Google Play Subscriptions on a phone or browser:"
                                )
                            },
                            rollingBytes = cacheManager.rollingCacheUsedBytes(),
                            rollingTrackCount = cacheManager.rollingCacheTrackCount(),
                            pinnedBytes = cacheManager.pinnedCacheUsedBytes(),
                            pinnedTrackCount = cacheManager.pinnedCacheTrackCount(),
                            allAlbums = allAlbums,
                            allPlaylists = allPlaylists,
                            pinnedAlbums = pinnedAlbums,
                            pinnedPlaylists = pinnedPlaylists,
                            pinFavoritesEnabled = pinFavoritesEnabled,
                            cachedTrackIds = cachedTrackIds,
                            activeDownloads = activeDownloads,
                            tracksCount = allTracks.size,
                            albumsCount = allAlbums.size,
                            artistsCount = allArtists.size,
                            jamState = jamState,
                            onStartHostingJam = {
                                if (!server.supportsPartyJam) {
                                    jamBannerMessage = "Party Jam hosting requires a Jellyfin server. Navidrome / Subsonic servers are not supported yet."
                                    isJamBannerError = true
                                } else if (!isPro) {
                                    openPaywall(ProFeature.PARTY_JAM, SubscriptionPlanTier.ANNUAL)
                                } else {
                                    scope.launch {
                                        val provider = server.resolveProvider(jellyfinProvider, navidromeProvider)
                                        val result = jamCoordinator.startHostingJam(provider, server)
                                        if (result.isSuccess) {
                                            showHostJamQrDialog = true
                                        } else {
                                            jamBannerMessage = result.exceptionOrNull()?.message ?: "Could not start Party Jam."
                                            isJamBannerError = true
                                        }
                                    }
                                }
                            },
                            onOpenJoinJamDialog = { showJoinJamDialog = true },
                            onLeaveJam = { jamCoordinator.leaveOrEndJam() },
                            onOpenExternalLink = openExternalLinkOrQr
                        )
                        }
                    }
                }
            }

            // --- Full "Now Playing" Modal Screen ---
            AnimatedVisibility(
                visible = nav.showNowPlayingFull,
                enter = slideInVertically(initialOffsetY = { it }),
                exit = slideOutVertically(targetOffsetY = { it })
            ) {
                NowPlayingFullScreen(
                    playbackState = playbackState,
                    dspConfig = dspConfig,
                    isPro = isPro,
                    artworkUrl = nowPlayingArtworkUrl,
                    castState = castState,
                    onOpenCastSheet = { showCastSheet = true },
                    onClose = { nav.showNowPlayingFull = false },
                    onOpenQueue = { nav.showQueueSheet = true },
                    onTogglePlayPause = handleTogglePlayPause,
                    onNext = handleNext,
                    onPrevious = handlePrevious,
                    onToggleShuffle = { queueController.setShuffleEnabled(!playbackState.shuffleEnabled) },
                    onCycleRepeat = { queueController.cycleRepeatMode() },
                    onSeek = handleSeek,
                    onToggleFavorite = {
                        playbackState.currentTrack?.let { onToggleFavorite(it) }
                    }
                )
            }

            // --- Queue Modal View ---
            AnimatedVisibility(
                visible = nav.showQueueSheet,
                enter = slideInVertically(initialOffsetY = { it }),
                exit = slideOutVertically(targetOffsetY = { it })
            ) {
                QueueScreen(
                    playbackState = playbackState,
                    onClose = { nav.showQueueSheet = false },
                    onSkipToQueueIndex = { idx ->
                        if (jamState.isActive && jamState.role == JamRole.GUEST_CONTROLLER) {
                            val server = activeServerConfig
                            if (server != null) {
                                val provider = if (server.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                                scope.launch {
                                    jamCoordinator.sendGuestPlaybackControl(provider, server, JamRemoteCommand.PlayTrackAt(idx))
                                }
                            }
                        } else {
                            queueController.skipToQueueIndex(idx)
                        }
                    }
                )
            }

            // --- Join Party Jam Input Dialog ---
            if (showJoinJamDialog) {
                JoinJamDialog(
                    onDismiss = { showJoinJamDialog = false },
                    onJoin = onJoinJamByLinkOrCode
                )
            }

            // --- Host Party Jam QR Dialog ---
            if (showHostJamQrDialog && jamState.isActive && jamState.role == JamRole.HOST_SPEAKER) {
                jamState.qrDeepLinkUri?.let { uri ->
                    HostJamQrDialog(
                        qrUri = uri,
                        guestCount = jamState.guestCount,
                        onDismiss = { showHostJamQrDialog = false }
                    )
                }
            }

            // --- OpenPlayer Pro Subscription Modal ---
            if (showSubscriptionModal) {
                SubscriptionModal(
                    uiState = subscriptionState,
                    initialTier = subscriptionModalTier,
                    highlightedFeature = subscriptionModalFeature,
                    onSelectPurchase = { tier ->
                        val handler = onPurchaseSubscriptionTier
                        if (handler != null) {
                            handler(tier)
                        } else {
                            SubscriptionManager.shared.purchase(tier, null)
                        }
                    },
                    onRestorePurchases = {
                        SubscriptionManager.shared.refreshEntitlements(isUserInitiated = true)
                    },
                    onManageSubscription = {
                        openExternalLinkOrQr(
                            "Manage Subscription",
                            BillingProductIds.PLAY_STORE_MANAGE_SUBS_URL,
                            "Open Google Play Subscriptions on a phone or browser:"
                        )
                    },
                    onOpenPrivacyPolicy = {
                        openExternalLinkOrQr(
                            "Privacy Policy",
                            PRIVACY_POLICY_URL,
                            "Unable to open a web browser on this device. Scan this QR code with another device or copy the link to view the Privacy Policy:"
                        )
                    },
                    onDismiss = { showSubscriptionModal = false }
                )
            }

            // --- Cast Device Picker Sheet ---
            if (showCastSheet && !castState.usesNativePicker) {
                CastDevicePickerSheet(
                    castState = castState,
                    serverConfig = activeServerConfig,
                    isOfflineMode = qualityConfig.offlineOnlyMode,
                    isJamGuest = jamState.isActive && jamState.role == JamRole.GUEST_CONTROLLER,
                    onDismiss = { showCastSheet = false }
                )
            }

            // --- System Back Navigation ---
            BackHandler(enabled = showCastSheet || showSubscriptionModal || nav.canGoBack) {
                when {
                    showCastSheet -> showCastSheet = false
                    showSubscriptionModal -> showSubscriptionModal = false
                    else -> nav.handleBack()
                }
            }
        }
    }

    // --- Fallback QR Modal when external links cannot be opened on device ---
    externalLinkQrModal?.let { modal ->
        ExternalLinkQrDialog(
            title = modal.title,
            url = modal.url,
            description = modal.description,
            onDismiss = { externalLinkQrModal = null }
        )
    }
}
}

// =========================================================================
// 1. HOME TAB SCREEN: Options to play/shuffle music different ways
// =========================================================================

@Composable
private fun HomeScreen(
    catalogRepo: OpenPlayerCatalogRepository,
    cacheManager: DualTierCacheManager,
    serverConfig: ServerConnectionConfig,
    jellyfinProvider: JellyfinMusicProvider,
    navidromeProvider: NavidromeMusicProvider,
    offlineOnly: Boolean,
    pinnedAlbums: Set<String>,
    pinnedPlaylists: Set<String>,
    cachedTrackIds: Set<String>,
    playlistTracksMap: Map<String, List<Track>> = emptyMap(),
    activeDownloads: Map<String, CollectionDownloadProgress>,
    tracksCount: Int,
    favoriteTracksCount: Int,
    getArtworkUrl: (artworkId: String?, sizePx: Int) -> String?,
    onPlayTrackList: (tracks: List<Track>, startIndex: Int?, shuffled: Boolean, title: String, sourceType: QueueSourceType) -> Unit,
    onTrackTap: (tappedTrack: Track, fallbackTracks: List<Track>, fallbackStartIndex: Int, title: String, sourceType: QueueSourceType) -> Unit = { _, tracks, startIdx, title, sourceType ->
        onPlayTrackList(tracks, startIdx, false, title, sourceType)
    },
    onToggleFavorite: (Track) -> Unit,
    homeListState: LazyListState = rememberLazyListState(),
    detail: LibraryViewDetail = LibraryViewDetail.None,
    onSelectDetail: (LibraryViewDetail) -> Unit = {},
    onBackToHome: () -> Unit = {}
) {
    val genres = remember(offlineOnly, cachedTrackIds) { catalogRepo.getAvailableGenres(offlineOnly) }
    val decades = remember(offlineOnly, cachedTrackIds) { catalogRepo.getAvailableDecades(offlineOnly) }
    val artists = remember(offlineOnly, cachedTrackIds) { catalogRepo.getArtists(offlineOnly).take(8) }
    val cachedPlaylists = remember(offlineOnly, pinnedPlaylists, cachedTrackIds) {
        catalogRepo.getPlaylists(offlineOnly = true, pinnedPlaylistIds = pinnedPlaylists)
    }
    val recentlyPlayedRaw by catalogRepo.recentlyPlayedFlow.collectAsState(initial = catalogRepo.getRecentlyPlayed())
    val recentlyPlayed = remember(recentlyPlayedRaw, offlineOnly, pinnedAlbums, pinnedPlaylists, cachedTrackIds) {
        if (!offlineOnly) {
            recentlyPlayedRaw
        } else {
            recentlyPlayedRaw.filter { item ->
                if (item.type == "PLAYLIST") {
                    item.id in pinnedPlaylists || catalogRepo.getPlaylistTracksOrdered(item.id, offlineOnly = true).isNotEmpty()
                } else {
                    item.id in pinnedAlbums || catalogRepo.getAlbumTracksOrdered(item.id, offlineOnly = true).isNotEmpty()
                }
            }
        }
    }
    val resolveRecentDetail: (RecentlyPlayedItem) -> LibraryViewDetail = { item ->
        if (item.type == "ALBUM") {
            val album = catalogRepo.getAlbums().find { it.id == item.id } ?: Album(
                id = item.id,
                serverId = "",
                title = item.title,
                artistName = item.subtitle,
                artworkId = item.artworkId
            )
            LibraryViewDetail.AlbumDetail(album)
        } else {
            val playlist = catalogRepo.getPlaylists().find { it.id == item.id } ?: Playlist(
                id = item.id,
                serverId = "",
                name = item.title,
                artworkId = item.artworkId
            )
            LibraryViewDetail.PlaylistDetail(playlist)
        }
    }

    if (detail is LibraryViewDetail.RecentlyPlayedList) {
        RecentlyPlayedFullListView(
            items = recentlyPlayed,
            getArtworkUrl = getArtworkUrl,
            onOpenItem = { item -> onSelectDetail(resolveRecentDetail(item)) },
            onBack = onBackToHome
        )
        return
    }

    if (detail != LibraryViewDetail.None) {
        ResolvedCollectionDetailView(
            detail = detail,
            catalogRepo = catalogRepo,
            cacheManager = cacheManager,
            serverConfig = serverConfig,
            jellyfinProvider = jellyfinProvider,
            navidromeProvider = navidromeProvider,
            offlineOnly = offlineOnly,
            pinnedAlbums = pinnedAlbums,
            pinnedPlaylists = pinnedPlaylists,
            cachedTrackIds = cachedTrackIds,
            playlistTracksMap = playlistTracksMap,
            activeDownloads = activeDownloads,
            onPlayTrackList = onPlayTrackList,
            onTrackTap = onTrackTap,
            onToggleFavorite = onToggleFavorite,
            onBack = onBackToHome
        )
        return
    }

    LazyColumn(
        state = homeListState,
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        // When Offline Mode is enabled, show Cached Playlists front-and-center
        if (offlineOnly) {
            item {
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                "Cached Playlists (Offline Mode)",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = CockpitTokens.InstrumentAmber
                            )
                            Text(
                                "Only cached playlists are shown while Offline Mode is enabled",
                                fontSize = 12.sp,
                                color = CockpitTokens.InstrumentGrey
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    if (cachedPlaylists.isEmpty()) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                            shape = RoundedCornerShape(12.dp),
                            border = CockpitTokens.HairlineBorder,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "No playlists cached yet. Open any Playlist and tap 'Cache Offline' to download all tracks to device.",
                                color = CockpitTokens.InstrumentGrey,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            cachedPlaylists.forEach { playlist ->
                                val plTracks = catalogRepo.getPlaylistTracksOrdered(playlist.id, offlineOnly = true)
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                                    shape = RoundedCornerShape(12.dp),
                                    border = CockpitTokens.HeroBorder,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectDetail(LibraryViewDetail.PlaylistDetail(playlist)) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(CockpitTokens.MachinedGraphite)
                                                .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(8.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            AsyncArtworkImage(
                                                artworkUrl = getArtworkUrl(playlist.artworkId ?: playlist.id, 150),
                                                contentDescription = playlist.name,
                                                modifier = Modifier.fillMaxSize()
                                            ) {
                                                Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = CockpitTokens.SignalOrange)
                                            }
                                        }
                                        Spacer(Modifier.width(14.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(playlist.name, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite)
                                            Text(
                                                "${plTracks.size} Cached Tracks • Available Offline",
                                                style = CockpitTokens.TabularStyle,
                                                color = CockpitTokens.InstrumentAmber,
                                                fontSize = 12.sp
                                            )
                                        }
                                        Icon(Icons.Filled.PlayArrow, contentDescription = "Open", tint = CockpitTokens.SignalOrange)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // --- Hero Deck: Full Library Shuffle ---
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitTokens.MachinedGraphite),
                shape = RoundedCornerShape(16.dp),
                border = CockpitTokens.HeroBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            if (offlineOnly) "Offline Cached Shuffle" else "Library Shuffle",
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = CockpitTokens.PhosphorWhite
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (offlineOnly) "$tracksCount Tracks Cached Offline" else "$tracksCount Tracks Indexed",
                            style = CockpitTokens.TabularStyle,
                            fontSize = 12.sp,
                            color = CockpitTokens.InstrumentAmber
                        )
                    }

                    Spacer(Modifier.height(16.dp))

                    // Two distinct shuffle action buttons: Library Shuffle & Favorites Shuffle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                val tracks = catalogRepo.getFullLibraryShuffle(limit = 500, offlineOnly = offlineOnly)
                                if (tracks.isNotEmpty()) {
                                    onPlayTrackList(tracks, 0, true, "Full Library Shuffle", QueueSourceType.FULL_LIBRARY_SHUFFLE)
                                }
                            },
                            enabled = tracksCount > 0,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CockpitTokens.SignalOrange,
                                contentColor = CockpitTokens.CarbonObsidian
                            ),
                            modifier = Modifier.weight(1f).height(48.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Filled.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp), tint = CockpitTokens.CarbonObsidian)
                            Spacer(Modifier.width(6.dp))
                            Text("Library Shuffle", fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }

                        OutlinedButton(
                            onClick = {
                                val favs = catalogRepo.getFavoriteShuffle(offlineOnly = offlineOnly)
                                if (favs.isNotEmpty()) {
                                    onPlayTrackList(favs, 0, true, "Favorites Shuffle", QueueSourceType.FAVORITES)
                                }
                            },
                            enabled = favoriteTracksCount > 0,
                            shape = RoundedCornerShape(12.dp),
                            border = CockpitTokens.HairlineBorder,
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = CockpitTokens.AnodizedCharcoal,
                                contentColor = CockpitTokens.PhosphorWhite
                            ),
                            modifier = Modifier.weight(1f).height(48.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Filled.Favorite, contentDescription = null, modifier = Modifier.size(16.dp), tint = CockpitTokens.CrimsonPulse)
                            Spacer(Modifier.width(6.dp))
                            Text("Favorites ($favoriteTracksCount)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        // --- Recently Played (Past Played Playlists or Albums) ---
        if (recentlyPlayed.isNotEmpty()) {
            item {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSelectDetail(LibraryViewDetail.RecentlyPlayedList) }
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Recently Played",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = CockpitTokens.PhosphorWhite
                            )
                            Text(
                                "Resume your recent albums & playlists",
                                fontSize = 12.sp,
                                color = CockpitTokens.InstrumentGrey
                            )
                        }
                        Icon(
                            Icons.Filled.ChevronRight,
                            contentDescription = "View all recently played",
                            tint = CockpitTokens.InstrumentGrey,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.height(10.dp))

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(recentlyPlayed.take(12)) { item ->
                            val typeLabel = if (item.type == "ALBUM") "Album" else "Playlist"
                            val detailLine = if (item.subtitle.isNotBlank()) "$typeLabel • ${item.subtitle}" else typeLabel
                            Card(
                                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                                shape = RoundedCornerShape(12.dp),
                                border = CockpitTokens.HairlineBorder,
                                modifier = Modifier
                                    .width(156.dp)
                                    .clickable { onSelectDetail(resolveRecentDetail(item)) }
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(84.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(CockpitTokens.MachinedGraphite)
                                            .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(8.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        AsyncArtworkImage(
                                            artworkUrl = getArtworkUrl(item.artworkId, 240),
                                            contentDescription = item.title,
                                            modifier = Modifier.fillMaxSize()
                                        ) {
                                            Icon(
                                                if (item.type == "ALBUM") Icons.Filled.Album else Icons.AutoMirrored.Filled.QueueMusic,
                                                contentDescription = null,
                                                modifier = Modifier.size(34.dp),
                                                tint = if (item.type == "ALBUM") CockpitTokens.InstrumentAmber else CockpitTokens.SignalOrange
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        item.title,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = CockpitTokens.PhosphorWhite,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        detailLine,
                                        fontSize = 12.sp,
                                        color = CockpitTokens.InstrumentGrey,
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

        // --- Decade Radios (Time Travel Shuffles) ---
        if (!offlineOnly) {
            item {
                Column {
                    Text(
                        "Decade Radios",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = CockpitTokens.PhosphorWhite
                    )
                    Text(
                        "One-tap era stations grouped by release year",
                        fontSize = 12.sp,
                        color = CockpitTokens.InstrumentGrey
                    )
                    Spacer(Modifier.height(10.dp))

                    if (decades.isEmpty()) {
                        Text("No release year tags found yet.", color = CockpitTokens.EtchedSlate, fontSize = 13.sp)
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(decades) { decade ->
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                                    shape = RoundedCornerShape(12.dp),
                                    border = CockpitTokens.HairlineBorder,
                                    modifier = Modifier
                                        .width(136.dp)
                                        .clickable {
                                            val tracks = catalogRepo.getDecadeShuffle(setOf(decade.decade), offlineOnly = offlineOnly)
                                            if (tracks.isNotEmpty()) {
                                                onPlayTrackList(tracks, 0, true, "${decade.label} Radio", QueueSourceType.DECADE_SHUFFLE)
                                            }
                                        }
                                ) {
                                    Column(modifier = Modifier.padding(14.dp)) {
                                        Text(
                                            decade.label,
                                            style = CockpitTokens.TabularStyle,
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = CockpitTokens.InstrumentAmber
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            "${decade.trackCount} Songs",
                                            style = CockpitTokens.TabularStyle,
                                            fontSize = 12.sp,
                                            color = CockpitTokens.InstrumentGrey
                                        )
                                        Spacer(Modifier.height(10.dp))
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Filled.Shuffle, contentDescription = null, modifier = Modifier.size(14.dp), tint = CockpitTokens.SignalOrange)
                                            Spacer(Modifier.width(4.dp))
                                            Text("Shuffle", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = CockpitTokens.SignalOrange)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // --- Genre Shuffles ---
            item {
                Column {
                    Text(
                        "Mix by Genre",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = CockpitTokens.PhosphorWhite
                    )
                    Text(
                        "Normalized genre stations",
                        fontSize = 12.sp,
                        color = CockpitTokens.InstrumentGrey
                    )
                    Spacer(Modifier.height(10.dp))

                    if (genres.isEmpty()) {
                        Text("No genre tags found.", color = CockpitTokens.EtchedSlate, fontSize = 13.sp)
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(genres) { genre ->
                                FilterChip(
                                    selected = false,
                                    onClick = {
                                        val tracks = catalogRepo.getGenreShuffle(setOf(genre.name), offlineOnly = offlineOnly)
                                        if (tracks.isNotEmpty()) {
                                            onPlayTrackList(tracks, 0, true, "${genre.name} Mix", QueueSourceType.GENRE_SHUFFLE)
                                        }
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = CockpitTokens.AnodizedCharcoal,
                                        labelColor = CockpitTokens.PhosphorWhite
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = false,
                                        borderColor = CockpitTokens.SpecularHairline
                                    ),
                                    leadingIcon = {
                                        Icon(Icons.Filled.Shuffle, contentDescription = null, modifier = Modifier.size(14.dp), tint = CockpitTokens.SignalOrange)
                                    },
                                    label = {
                                        Text("${genre.name} (${genre.trackCount})", fontWeight = FontWeight.Medium)
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // --- Artist Spotlight (Best-Of Mixes) ---
            if (artists.isNotEmpty()) {
                item {
                    Column {
                        Text(
                            "Artist Spotlight",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = CockpitTokens.PhosphorWhite
                        )
                        Text(
                            "Ranked composite Best-Of mixes",
                            fontSize = 12.sp,
                            color = CockpitTokens.InstrumentGrey
                        )
                        Spacer(Modifier.height(10.dp))

                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            artists.forEach { artist ->
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                                    shape = RoundedCornerShape(12.dp),
                                    border = CockpitTokens.HairlineBorder,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(artist.name, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite, fontSize = 15.sp)
                                            Text(
                                                artist.genres.joinToString(" • ").ifEmpty { "Artist" },
                                                fontSize = 12.sp,
                                                color = CockpitTokens.InstrumentGrey,
                                                maxLines = 1
                                            )
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            FilledTonalButton(
                                                onClick = {
                                                    val bestOf = catalogRepo.getArtistBestOf(artist.id, limit = 50, offlineOnly = offlineOnly)
                                                    if (bestOf.isNotEmpty()) {
                                                        onPlayTrackList(bestOf, 0, false, "Best Of ${artist.name}", QueueSourceType.ARTIST_BEST_OF)
                                                    }
                                                },
                                                shape = RoundedCornerShape(10.dp),
                                                colors = ButtonDefaults.filledTonalButtonColors(
                                                    containerColor = CockpitTokens.MachinedGraphite,
                                                    contentColor = CockpitTokens.InstrumentAmber
                                                ),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                            ) {
                                                Text("Best Of", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                            }
                                            OutlinedButton(
                                                onClick = {
                                                    val allArtistTracks = catalogRepo.getArtistShuffle(artist.id, offlineOnly = offlineOnly)
                                                    if (allArtistTracks.isNotEmpty()) {
                                                        onPlayTrackList(allArtistTracks, 0, true, "${artist.name} Shuffle", QueueSourceType.ARTIST_SHUFFLE)
                                                    }
                                                },
                                                shape = RoundedCornerShape(10.dp),
                                                border = CockpitTokens.HairlineBorder,
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                            ) {
                                                Icon(Icons.Filled.Shuffle, contentDescription = "Shuffle ${artist.name}", modifier = Modifier.size(15.dp), tint = CockpitTokens.SignalOrange)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// 2. LIBRARY TAB SCREEN: Playlists, Artists, Albums, Genres with Detail Views
// =========================================================================

@Composable
private fun LibraryScreen(
    catalogRepo: OpenPlayerCatalogRepository,
    cacheManager: DualTierCacheManager,
    serverConfig: ServerConnectionConfig,
    jellyfinProvider: JellyfinMusicProvider,
    navidromeProvider: NavidromeMusicProvider,
    subCategory: LibrarySubCategory,
    onSelectSubCategory: (LibrarySubCategory) -> Unit,
    detail: LibraryViewDetail,
    onSelectDetail: (LibraryViewDetail) -> Unit,
    onBackToLibrary: () -> Unit,
    albums: List<Album>,
    artists: List<Artist>,
    playlists: List<Playlist>,
    pinnedAlbums: Set<String>,
    pinnedPlaylists: Set<String>,
    cachedTrackIds: Set<String>,
    playlistTracksMap: Map<String, List<Track>> = emptyMap(),
    activeDownloads: Map<String, CollectionDownloadProgress>,
    offlineOnly: Boolean,
    getArtworkUrl: (artworkId: String?, sizePx: Int) -> String?,
    onPlayTrackList: (tracks: List<Track>, startIndex: Int?, shuffled: Boolean, title: String, sourceType: QueueSourceType) -> Unit,
    onTrackTap: (tappedTrack: Track, fallbackTracks: List<Track>, fallbackStartIndex: Int, title: String, sourceType: QueueSourceType) -> Unit = { _, tracks, startIdx, title, sourceType ->
        onPlayTrackList(tracks, startIdx, false, title, sourceType)
    },
    onToggleFavorite: (Track) -> Unit,
    albumsListState: LazyListState = rememberLazyListState(),
    playlistsListState: LazyListState = rememberLazyListState(),
    artistsListState: LazyListState = rememberLazyListState(),
    genresListState: LazyListState = rememberLazyListState()
) {
    val visibleCategories = remember(offlineOnly) {
        if (offlineOnly) {
            listOf(LibrarySubCategory.PLAYLISTS, LibrarySubCategory.ALBUMS)
        } else {
            LibrarySubCategory.entries
        }
    }

    if (detail is LibraryViewDetail.None) {
        Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            if (offlineOnly) {
                Surface(
                    color = CockpitTokens.MachinedGraphite,
                    shape = RoundedCornerShape(10.dp),
                    border = CockpitTokens.HeroBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "Offline Mode Active — Showing Only Cached Playlists & Albums",
                        color = CockpitTokens.InstrumentAmber,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
                Spacer(Modifier.height(10.dp))
            }

            // Subcategory Selection Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                visibleCategories.forEach { cat ->
                    val isSelected = subCategory == cat
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectSubCategory(cat) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = CockpitTokens.AnodizedCharcoal,
                            labelColor = CockpitTokens.PhosphorWhite,
                            selectedContainerColor = CockpitTokens.SignalOrange,
                            selectedLabelColor = CockpitTokens.CarbonObsidian
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = isSelected,
                            borderColor = CockpitTokens.SpecularHairline,
                            selectedBorderColor = CockpitTokens.SignalOrange
                        ),
                        label = { Text(if (offlineOnly && cat == LibrarySubCategory.PLAYLISTS) "Cached Playlists" else cat.label, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium) }
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            when (subCategory) {
                LibrarySubCategory.ALBUMS -> {
                    if (albums.isEmpty()) {
                        EmptyStateView(
                            if (offlineOnly) "No cached albums available offline.\nOpen an album while online and tap 'Cache Offline'."
                            else "No albums found. Sync your library in Settings."
                        )
                    } else {
                        LazyColumn(state = albumsListState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(albums, key = { it.id }) { album ->
                                val isPinned = album.id in pinnedAlbums
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                                    shape = RoundedCornerShape(12.dp),
                                    border = if (isPinned) CockpitTokens.HeroBorder else CockpitTokens.HairlineBorder,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectDetail(LibraryViewDetail.AlbumDetail(album)) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(CockpitTokens.MachinedGraphite)
                                                .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(8.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            AsyncArtworkImage(
                                                artworkUrl = getArtworkUrl(album.artworkId ?: album.id, 150),
                                                contentDescription = album.title,
                                                modifier = Modifier.fillMaxSize()
                                            ) {
                                                Icon(Icons.Filled.Album, contentDescription = null, tint = CockpitTokens.InstrumentAmber)
                                            }
                                        }
                                        Spacer(Modifier.width(14.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(album.title, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite, maxLines = 1)
                                            Text(
                                                "${album.artistName} • ${album.releaseYear ?: ""}" + if (isPinned) " • CACHED" else "",
                                                color = if (isPinned) CockpitTokens.InstrumentAmber else CockpitTokens.InstrumentGrey,
                                                fontSize = 12.sp,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                LibrarySubCategory.ARTISTS -> {
                    if (artists.isEmpty()) {
                        EmptyStateView("No artists found. Sync your library in Settings.")
                    } else {
                        LazyColumn(state = artistsListState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(artists, key = { it.id }) { artist ->
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                                    shape = RoundedCornerShape(12.dp),
                                    border = CockpitTokens.HairlineBorder,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectDetail(LibraryViewDetail.ArtistDetail(artist)) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(CircleShape)
                                                .background(CockpitTokens.MachinedGraphite)
                                                .border(1.dp, CockpitTokens.SpecularHairline, CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Filled.Person, contentDescription = null, tint = CockpitTokens.SignalOrange)
                                        }
                                        Spacer(Modifier.width(14.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(artist.name, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite)
                                            Text(
                                                artist.genres.joinToString(" • ").ifEmpty { "Artist" },
                                                color = CockpitTokens.InstrumentGrey,
                                                fontSize = 12.sp,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                LibrarySubCategory.PLAYLISTS -> {
                    if (playlists.isEmpty()) {
                        EmptyStateView(
                            if (offlineOnly) "No cached playlists available offline.\nOpen a playlist while online and tap 'Cache Offline'."
                            else "No playlists found. Sync your library in Settings."
                        )
                    } else {
                        LazyColumn(state = playlistsListState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(playlists, key = { it.id }) { playlist ->
                                val isPinned = playlist.id in pinnedPlaylists
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                                    shape = RoundedCornerShape(12.dp),
                                    border = if (isPinned) CockpitTokens.HeroBorder else CockpitTokens.HairlineBorder,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectDetail(LibraryViewDetail.PlaylistDetail(playlist)) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(CockpitTokens.MachinedGraphite)
                                                .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(8.dp)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            AsyncArtworkImage(
                                                artworkUrl = getArtworkUrl(playlist.artworkId ?: playlist.id, 150),
                                                contentDescription = playlist.name,
                                                modifier = Modifier.fillMaxSize()
                                            ) {
                                                Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = CockpitTokens.SignalOrange)
                                            }
                                        }
                                        Spacer(Modifier.width(14.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            val plTrackCount = playlistTracksMap[playlist.id]?.size?.takeIf { it > 0 } ?: playlist.trackCount
                                            Text(playlist.name, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite)
                                            Text(
                                                "$plTrackCount Tracks" + if (isPinned) " • CACHED OFFLINE" else "",
                                                style = CockpitTokens.TabularStyle,
                                                color = if (isPinned) CockpitTokens.InstrumentAmber else CockpitTokens.InstrumentGrey,
                                                fontSize = 12.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                LibrarySubCategory.GENRES -> {
                    val genres = catalogRepo.getAvailableGenres(offlineOnly)
                    if (genres.isEmpty()) {
                        EmptyStateView("No genres found.")
                    } else {
                        LazyColumn(state = genresListState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(genres, key = { it.name }) { genre ->
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                                    shape = RoundedCornerShape(12.dp),
                                    border = CockpitTokens.HairlineBorder,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectDetail(LibraryViewDetail.GenreDetail(genre.name)) }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(14.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(genre.name, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite)
                                            Text(
                                                "${genre.trackCount} Tracks • ${genre.albumCount} Albums",
                                                style = CockpitTokens.TabularStyle,
                                                color = CockpitTokens.InstrumentGrey,
                                                fontSize = 12.sp
                                            )
                                        }
                                        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = CockpitTokens.SignalOrange)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    } else {
        ResolvedCollectionDetailView(
            detail = detail,
            catalogRepo = catalogRepo,
            cacheManager = cacheManager,
            serverConfig = serverConfig,
            jellyfinProvider = jellyfinProvider,
            navidromeProvider = navidromeProvider,
            offlineOnly = offlineOnly,
            pinnedAlbums = pinnedAlbums,
            pinnedPlaylists = pinnedPlaylists,
            cachedTrackIds = cachedTrackIds,
            playlistTracksMap = playlistTracksMap,
            activeDownloads = activeDownloads,
            onPlayTrackList = onPlayTrackList,
            onTrackTap = onTrackTap,
            onToggleFavorite = onToggleFavorite,
            onBack = onBackToLibrary
        )
    }
}

@Composable
private fun ResolvedCollectionDetailView(
    detail: LibraryViewDetail,
    catalogRepo: OpenPlayerCatalogRepository,
    cacheManager: DualTierCacheManager,
    serverConfig: ServerConnectionConfig,
    jellyfinProvider: JellyfinMusicProvider,
    navidromeProvider: NavidromeMusicProvider,
    offlineOnly: Boolean,
    pinnedAlbums: Set<String>,
    pinnedPlaylists: Set<String>,
    cachedTrackIds: Set<String>,
    playlistTracksMap: Map<String, List<Track>>,
    activeDownloads: Map<String, CollectionDownloadProgress>,
    onPlayTrackList: (tracks: List<Track>, startIndex: Int?, shuffled: Boolean, title: String, sourceType: QueueSourceType) -> Unit,
    onTrackTap: (tappedTrack: Track, fallbackTracks: List<Track>, fallbackStartIndex: Int, title: String, sourceType: QueueSourceType) -> Unit = { _, tracks, startIdx, title, sourceType ->
        onPlayTrackList(tracks, startIdx, false, title, sourceType)
    },
    onToggleFavorite: (Track) -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val tracks: List<Track>
    val allCollectionTracks: List<Track>
    val title: String
    val subtitle: String
    val sourceType: QueueSourceType
    val canPinOffline: Boolean
    val isPinnedOffline: Boolean
    val downloadProgress: CollectionDownloadProgress?
    val onConfirmPin: () -> Unit
    val onUnpin: () -> Unit
    var isLoadingTracks = false

    when (detail) {
        is LibraryViewDetail.AlbumDetail -> {
            allCollectionTracks = remember(detail.album.id, cachedTrackIds) { catalogRepo.getAlbumTracksOrdered(detail.album.id, offlineOnly = false) }
            tracks = remember(detail.album.id, offlineOnly, cachedTrackIds) { catalogRepo.getAlbumTracksOrdered(detail.album.id, offlineOnly) }
            title = detail.album.title
            subtitle = listOfNotNull(
                detail.album.artistName.takeIf { it.isNotBlank() },
                detail.album.releaseYear?.toString()
            ).joinToString(" • ")
            sourceType = QueueSourceType.ALBUM
            canPinOffline = true
            isPinnedOffline = detail.album.id in pinnedAlbums
            downloadProgress = activeDownloads[cacheManager.downloadKey(PinTargetType.ALBUM, detail.album.id)]
            onConfirmPin = {
                scope.launch {
                    val provider = if (serverConfig.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                    cacheManager.pinTracksOffline(
                        tracks = allCollectionTracks,
                        targetType = PinTargetType.ALBUM,
                        targetId = detail.album.id,
                        provider = provider,
                        serverConfig = serverConfig
                    )
                }
            }
            onUnpin = {
                scope.launch {
                    cacheManager.unpinAlbum(detail.album.id, allCollectionTracks.map { it.id }.toSet())
                }
            }
        }
        is LibraryViewDetail.ArtistDetail -> {
            allCollectionTracks = emptyList()
            tracks = remember(detail.artist.id, offlineOnly, cachedTrackIds) { catalogRepo.getArtistTracks(detail.artist.id, offlineOnly) }
            title = detail.artist.name
            subtitle = detail.artist.genres.joinToString(" • ")
            sourceType = QueueSourceType.ARTIST_SHUFFLE
            canPinOffline = false
            isPinnedOffline = false
            downloadProgress = null
            onConfirmPin = {}
            onUnpin = {}
        }
        is LibraryViewDetail.PlaylistDetail -> {
            val plTracksKey = playlistTracksMap[detail.playlist.id]
            allCollectionTracks = remember(detail.playlist.id, cachedTrackIds, plTracksKey) {
                catalogRepo.getPlaylistTracksOrdered(detail.playlist.id, offlineOnly = false)
            }
            tracks = remember(detail.playlist.id, offlineOnly, cachedTrackIds, plTracksKey) {
                catalogRepo.getPlaylistTracksOrdered(detail.playlist.id, offlineOnly)
            }
            var loadingPlaylistTracks by remember(detail.playlist.id) { mutableStateOf(false) }
            LaunchedEffect(detail.playlist.id, offlineOnly) {
                if (!offlineOnly && allCollectionTracks.isEmpty() && !serverConfig.isDemo) {
                    loadingPlaylistTracks = true
                    try {
                        val provider = serverConfig.resolveProvider(jellyfinProvider, navidromeProvider)
                        catalogRepo.ensurePlaylistTracksLoaded(provider, serverConfig, detail.playlist.id, offlineOnly = false)
                    } finally {
                        loadingPlaylistTracks = false
                    }
                }
            }
            isLoadingTracks = loadingPlaylistTracks
            title = detail.playlist.name
            subtitle = "${tracks.size} Tracks"
            sourceType = QueueSourceType.PLAYLIST
            canPinOffline = true
            isPinnedOffline = detail.playlist.id in pinnedPlaylists
            downloadProgress = activeDownloads[cacheManager.downloadKey(PinTargetType.PLAYLIST, detail.playlist.id)]
            onConfirmPin = {
                scope.launch {
                    val provider = if (serverConfig.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                    cacheManager.pinTracksOffline(
                        tracks = allCollectionTracks,
                        targetType = PinTargetType.PLAYLIST,
                        targetId = detail.playlist.id,
                        provider = provider,
                        serverConfig = serverConfig
                    )
                }
            }
            onUnpin = {
                scope.launch {
                    cacheManager.unpinPlaylist(detail.playlist.id, allCollectionTracks.map { it.id }.toSet())
                }
            }
        }
        is LibraryViewDetail.GenreDetail -> {
            allCollectionTracks = emptyList()
            tracks = remember(detail.genre, offlineOnly, cachedTrackIds) { catalogRepo.getGenreTracks(detail.genre, offlineOnly) }
            title = "${detail.genre} Music"
            subtitle = "${tracks.size} Tracks"
            sourceType = QueueSourceType.GENRE_SHUFFLE
            canPinOffline = false
            isPinnedOffline = false
            downloadProgress = null
            onConfirmPin = {}
            onUnpin = {}
        }
        LibraryViewDetail.None,
        LibraryViewDetail.RecentlyPlayedList -> return
    }

    val recordPlayedIfNeeded = {
        if (detail is LibraryViewDetail.AlbumDetail) {
            scope.launch { catalogRepo.recordPlayedCollection(detail.album.id, "ALBUM", detail.album.title, detail.album.artistName, detail.album.artworkId) }
        } else if (detail is LibraryViewDetail.PlaylistDetail) {
            scope.launch { catalogRepo.recordPlayedCollection(detail.playlist.id, "PLAYLIST", detail.playlist.name, "${tracks.size} Tracks", detail.playlist.artworkId) }
        }
    }

    CollectionDetailView(
        title = title,
        subtitle = subtitle,
        tracks = tracks,
        allCollectionTrackCount = allCollectionTracks.size.takeIf { it > 0 } ?: tracks.size,
        cachedTrackIds = cachedTrackIds,
        isLoadingTracks = isLoadingTracks,
        canPinOffline = canPinOffline,
        isPinnedOffline = isPinnedOffline,
        downloadProgress = downloadProgress,
        onConfirmPinOffline = onConfirmPin,
        onUnpinOffline = onUnpin,
        onBack = onBack,
        onPlayAll = {
            if (tracks.isNotEmpty()) {
                recordPlayedIfNeeded()
                onPlayTrackList(tracks, 0, false, title, sourceType)
            }
        },
        onShufflePlay = {
            if (tracks.isNotEmpty()) {
                recordPlayedIfNeeded()
                onPlayTrackList(tracks, 0, true, "$title (Shuffle)", sourceType)
            }
        },
        onPlayFromTrackIndex = { index ->
            val sublist = tracks.drop(index)
            if (sublist.isNotEmpty()) {
                recordPlayedIfNeeded()
                onTrackTap(tracks[index], sublist, 0, title, sourceType)
            }
        },
        onToggleFavorite = onToggleFavorite
    )
}

@Composable
private fun RecentlyPlayedFullListView(
    items: List<RecentlyPlayedItem>,
    getArtworkUrl: (artworkId: String?, sizePx: Int) -> String?,
    onOpenItem: (RecentlyPlayedItem) -> Unit,
    onBack: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = CockpitTokens.PhosphorWhite)
            }
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    "Recently Played",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = CockpitTokens.PhosphorWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${items.size} Recent Albums & Playlists",
                    style = CockpitTokens.TabularStyle,
                    fontSize = 12.sp,
                    color = CockpitTokens.InstrumentAmber
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        if (items.isEmpty()) {
            EmptyStateView("No recently played albums or playlists yet.")
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(items, key = { idx, item -> "${item.type}_${item.id}_$idx" }) { _, item ->
                    val detailLine = buildList {
                        add(if (item.type == "ALBUM") "Album" else "Playlist")
                        item.subtitle.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                    }.joinToString(" • ")

                    Card(
                        colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                        shape = RoundedCornerShape(12.dp),
                        border = CockpitTokens.HairlineBorder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenItem(item) }
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(CockpitTokens.MachinedGraphite)
                                    .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                AsyncArtworkImage(
                                    artworkUrl = getArtworkUrl(item.artworkId ?: item.id, 150),
                                    contentDescription = item.title,
                                    modifier = Modifier.fillMaxSize()
                                ) {
                                    Icon(
                                        if (item.type == "ALBUM") Icons.Filled.Album else Icons.AutoMirrored.Filled.QueueMusic,
                                        contentDescription = null,
                                        tint = if (item.type == "ALBUM") CockpitTokens.InstrumentAmber else CockpitTokens.SignalOrange
                                    )
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    item.title,
                                    fontWeight = FontWeight.Bold,
                                    color = CockpitTokens.PhosphorWhite,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    detailLine,
                                    color = CockpitTokens.InstrumentGrey,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                Icons.Filled.ChevronRight,
                                contentDescription = "Open",
                                tint = CockpitTokens.InstrumentGrey,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    detail: LibraryViewDetail,
    onSelectDetail: (LibraryViewDetail) -> Unit,
    onBackFromDetail: () -> Unit,
    onCloseSearch: () -> Unit,
    catalogRepo: OpenPlayerCatalogRepository,
    cacheManager: DualTierCacheManager,
    serverConfig: ServerConnectionConfig,
    jellyfinProvider: JellyfinMusicProvider,
    navidromeProvider: NavidromeMusicProvider,
    offlineOnly: Boolean,
    allTracksCount: Int,
    artistsCount: Int,
    albumsCount: Int,
    playlistsCount: Int,
    pinnedAlbums: Set<String>,
    pinnedPlaylists: Set<String>,
    cachedTrackIds: Set<String>,
    playlistTracksMap: Map<String, List<Track>>,
    activeDownloads: Map<String, CollectionDownloadProgress>,
    getArtworkUrl: (artworkId: String?, sizePx: Int) -> String?,
    onPlayTrackList: (tracks: List<Track>, startIndex: Int?, shuffled: Boolean, title: String, sourceType: QueueSourceType) -> Unit,
    onTrackTap: (tappedTrack: Track, fallbackTracks: List<Track>, fallbackStartIndex: Int, title: String, sourceType: QueueSourceType) -> Unit = { _, tracks, startIdx, title, sourceType ->
        onPlayTrackList(tracks, startIdx, false, title, sourceType)
    },
    onToggleFavorite: (Track) -> Unit,
    searchListState: LazyListState = rememberLazyListState()
) {
    if (detail !is LibraryViewDetail.None && detail !is LibraryViewDetail.RecentlyPlayedList) {
        ResolvedCollectionDetailView(
            detail = detail,
            catalogRepo = catalogRepo,
            cacheManager = cacheManager,
            serverConfig = serverConfig,
            jellyfinProvider = jellyfinProvider,
            navidromeProvider = navidromeProvider,
            offlineOnly = offlineOnly,
            pinnedAlbums = pinnedAlbums,
            pinnedPlaylists = pinnedPlaylists,
            cachedTrackIds = cachedTrackIds,
            playlistTracksMap = playlistTracksMap,
            activeDownloads = activeDownloads,
            onPlayTrackList = onPlayTrackList,
            onTrackTap = onTrackTap,
            onToggleFavorite = onToggleFavorite,
            onBack = onBackFromDetail
        )
        return
    }

    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (query.isEmpty()) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    val results: CatalogSearchResults = remember(query, offlineOnly, pinnedAlbums, pinnedPlaylists, cachedTrackIds, allTracksCount) {
        catalogRepo.searchAll(
            query = query,
            offlineOnly = offlineOnly,
            pinnedAlbumIds = pinnedAlbums,
            pinnedPlaylistIds = pinnedPlaylists
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onCloseSearch) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close Search", tint = CockpitTokens.PhosphorWhite)
            }
            Spacer(Modifier.width(4.dp))
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                placeholder = {
                    Text(
                        "Search songs, artists, albums, playlists...",
                        color = CockpitTokens.EtchedSlate,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = CockpitTokens.InstrumentGrey)
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear search", tint = CockpitTokens.InstrumentGrey)
                        }
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = CockpitTokens.PhosphorWhite,
                    unfocusedTextColor = CockpitTokens.PhosphorWhite,
                    focusedContainerColor = CockpitTokens.AnodizedCharcoal,
                    unfocusedContainerColor = CockpitTokens.AnodizedCharcoal,
                    focusedBorderColor = CockpitTokens.SignalOrange,
                    unfocusedBorderColor = CockpitTokens.SpecularHairline,
                    cursorColor = CockpitTokens.SignalOrange
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.weight(1f).focusRequester(focusRequester)
            )
        }

        Spacer(Modifier.height(14.dp))

        when {
            query.isBlank() -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = null,
                            tint = CockpitTokens.SignalOrange,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (offlineOnly) "Search Offline Cache" else "Search Your Library",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = CockpitTokens.PhosphorWhite
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "$artistsCount Artists • $albumsCount Albums • $playlistsCount Playlists • $allTracksCount Tracks",
                            style = CockpitTokens.TabularStyle,
                            color = CockpitTokens.InstrumentGrey,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
            results.isEmpty -> {
                EmptyStateView("No matches found for \"${query.trim()}\".")
            }
            else -> {
                LazyColumn(
                    state = searchListState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (results.artists.isNotEmpty()) {
                        item {
                            Text(
                                "Artists (${results.artists.size})",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = CockpitTokens.PhosphorWhite,
                                modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                            )
                        }
                        items(results.artists, key = { "search_artist_${it.id}" }) { artist ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                                shape = RoundedCornerShape(12.dp),
                                border = CockpitTokens.HairlineBorder,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectDetail(LibraryViewDetail.ArtistDetail(artist)) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .background(CockpitTokens.MachinedGraphite)
                                            .border(1.dp, CockpitTokens.SpecularHairline, CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Filled.Person, contentDescription = null, tint = CockpitTokens.SignalOrange)
                                    }
                                    Spacer(Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(artist.name, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            artist.genres.joinToString(" • ").ifEmpty { "Artist" },
                                            color = CockpitTokens.InstrumentGrey,
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (results.albums.isNotEmpty()) {
                        item {
                            Text(
                                "Albums (${results.albums.size})",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = CockpitTokens.PhosphorWhite,
                                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                            )
                        }
                        items(results.albums, key = { "search_album_${it.id}" }) { album ->
                            val isPinned = album.id in pinnedAlbums
                            val albumSubtitle = listOfNotNull(
                                album.artistName.trim().takeIf { it.isNotEmpty() },
                                album.releaseYear?.toString(),
                                "CACHED".takeIf { isPinned }
                            ).joinToString(" • ")
                            Card(
                                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                                shape = RoundedCornerShape(12.dp),
                                border = if (isPinned) CockpitTokens.HeroBorder else CockpitTokens.HairlineBorder,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectDetail(LibraryViewDetail.AlbumDetail(album)) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(CockpitTokens.MachinedGraphite)
                                            .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(8.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        AsyncArtworkImage(
                                            artworkUrl = getArtworkUrl(album.artworkId ?: album.id, 150),
                                            contentDescription = album.title,
                                            modifier = Modifier.fillMaxSize()
                                        ) {
                                            Icon(Icons.Filled.Album, contentDescription = null, tint = CockpitTokens.InstrumentAmber)
                                        }
                                    }
                                    Spacer(Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(album.title, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (albumSubtitle.isNotEmpty()) {
                                            Text(
                                                albumSubtitle,
                                                color = if (isPinned) CockpitTokens.InstrumentAmber else CockpitTokens.InstrumentGrey,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (results.playlists.isNotEmpty()) {
                        item {
                            Text(
                                "Playlists (${results.playlists.size})",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = CockpitTokens.PhosphorWhite,
                                modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                            )
                        }
                        items(results.playlists, key = { "search_playlist_${it.id}" }) { playlist ->
                            val isPinned = playlist.id in pinnedPlaylists
                            val plTrackCount = playlistTracksMap[playlist.id]?.size?.takeIf { it > 0 } ?: playlist.trackCount
                            Card(
                                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                                shape = RoundedCornerShape(12.dp),
                                border = if (isPinned) CockpitTokens.HeroBorder else CockpitTokens.HairlineBorder,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectDetail(LibraryViewDetail.PlaylistDetail(playlist)) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(CockpitTokens.MachinedGraphite)
                                            .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(8.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        AsyncArtworkImage(
                                            artworkUrl = getArtworkUrl(playlist.artworkId ?: playlist.id, 150),
                                            contentDescription = playlist.name,
                                            modifier = Modifier.fillMaxSize()
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = CockpitTokens.SignalOrange)
                                        }
                                    }
                                    Spacer(Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(playlist.name, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "$plTrackCount Tracks" + if (isPinned) " • CACHED OFFLINE" else "",
                                            style = CockpitTokens.TabularStyle,
                                            color = if (isPinned) CockpitTokens.InstrumentAmber else CockpitTokens.InstrumentGrey,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (results.tracks.isNotEmpty()) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Tracks (${results.tracks.size})",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = CockpitTokens.PhosphorWhite
                                )
                                TextButton(
                                    onClick = {
                                        onPlayTrackList(results.tracks, 0, false, "Search: ${query.trim()}", QueueSourceType.CUSTOM)
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.height(30.dp)
                                ) {
                                    Text("Play All", color = CockpitTokens.SignalOrange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        itemsIndexed(results.tracks, key = { idx, t -> "search_track_${t.id}_$idx" }) { idx, track ->
                            TrackListItemRow(
                                trackNumber = idx + 1,
                                track = track,
                                isCached = track.id in cachedTrackIds,
                                onTrackClick = {
                                    onTrackTap(track, results.tracks.drop(idx), 0, "Search: ${query.trim()}", QueueSourceType.CUSTOM)
                                },
                                onToggleFavorite = { onToggleFavorite(track) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CollectionDetailView(
    title: String,
    subtitle: String,
    tracks: List<Track>,
    allCollectionTrackCount: Int = tracks.size,
    cachedTrackIds: Set<String> = emptySet(),
    isLoadingTracks: Boolean = false,
    canPinOffline: Boolean = false,
    isPinnedOffline: Boolean = false,
    downloadProgress: CollectionDownloadProgress? = null,
    onConfirmPinOffline: () -> Unit = {},
    onUnpinOffline: () -> Unit = {},
    onBack: () -> Unit,
    onPlayAll: () -> Unit,
    onShufflePlay: () -> Unit,
    onPlayFromTrackIndex: (Int) -> Unit,
    onToggleFavorite: (Track) -> Unit
) {
    var showConfirmOfflineDialog by remember { mutableStateOf(false) }

    if (showConfirmOfflineDialog) {
        val estimatedMb = (allCollectionTrackCount * 8).coerceAtLeast(1)
        AlertDialog(
            onDismissRequest = { showConfirmOfflineDialog = false },
            containerColor = CockpitTokens.AnodizedCharcoal,
            titleContentColor = CockpitTokens.PhosphorWhite,
            textContentColor = CockpitTokens.InstrumentGrey,
            title = {
                Text("Download for Offline Playback?", fontWeight = FontWeight.Bold)
            },
            text = {
                Text(
                    "Download all $allCollectionTrackCount tracks of \"$title\" (~$estimatedMb MB) immediately to your device storage? Tracks will be downloaded right away without waiting for playback."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showConfirmOfflineDialog = false
                        onConfirmPinOffline()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CockpitTokens.SignalOrange,
                        contentColor = CockpitTokens.CarbonObsidian
                    )
                ) {
                    Text("Download All Now", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmOfflineDialog = false }) {
                    Text("Cancel", color = CockpitTokens.InstrumentGrey)
                }
            }
        )
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        // Top Back Navigation
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(CockpitTokens.MachinedGraphite)
                    .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(10.dp))
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = CockpitTokens.PhosphorWhite)
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite, maxLines = 1)
                Text(subtitle, fontSize = 12.sp, color = CockpitTokens.InstrumentGrey, maxLines = 1)
            }
        }

        Spacer(Modifier.height(14.dp))

        // --- List Play Controls (Play All & Shuffle Play) ---
        ListPlayControls(
            onPlayAll = onPlayAll,
            onShufflePlay = onShufflePlay,
            showShuffle = tracks.none { it.isPodcast }
        )

        // --- Album / Playlist Offline Caching Control ---
        if (canPinOffline) {
            Spacer(Modifier.height(10.dp))
            val cachedInCollection = tracks.count { it.id in cachedTrackIds }
            Surface(
                color = CockpitTokens.AnodizedCharcoal,
                shape = RoundedCornerShape(12.dp),
                border = if (isPinnedOffline) CockpitTokens.HeroBorder else CockpitTokens.HairlineBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                downloadProgress?.isDownloading == true ->
                                    "Downloading Offline (${downloadProgress.completedTracks} / ${downloadProgress.totalTracks} tracks)..."
                                isPinnedOffline ->
                                    "Cached Offline ($cachedInCollection / $allCollectionTrackCount tracks on device)"
                                else ->
                                    "Offline Availability"
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (isPinnedOffline) CockpitTokens.InstrumentAmber else CockpitTokens.PhosphorWhite
                        )
                        Text(
                            text = if (isPinnedOffline) {
                                "Protected from rolling cache eviction"
                            } else {
                                "Download all $allCollectionTrackCount tracks to device immediately"
                            },
                            fontSize = 11.sp,
                            color = CockpitTokens.InstrumentGrey
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    if (isPinnedOffline) {
                        OutlinedButton(
                            onClick = onUnpinOffline,
                            shape = RoundedCornerShape(10.dp),
                            border = CockpitTokens.CrimsonBorder,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Remove Cache", color = CockpitTokens.CrimsonPulse, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        Button(
                            onClick = { showConfirmOfflineDialog = true },
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CockpitTokens.MachinedGraphite,
                                contentColor = CockpitTokens.InstrumentAmber
                            ),
                            border = CockpitTokens.AmberBorder,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Cache Offline", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Track List
        if (tracks.isEmpty()) {
            if (isLoadingTracks) {
                Box(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = CockpitTokens.SignalOrange,
                            strokeWidth = 3.dp,
                            modifier = Modifier.size(32.dp)
                        )
                        Text("Loading tracks...", color = CockpitTokens.InstrumentGrey, fontSize = 14.sp)
                    }
                }
            } else {
                EmptyStateView("No tracks available in this collection.")
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(tracks, key = { idx, track -> "${track.id}_$idx" }) { idx, track ->
                    TrackListItemRow(
                        trackNumber = idx + 1,
                        track = track,
                        isCached = track.id in cachedTrackIds,
                        onTrackClick = { onPlayFromTrackIndex(idx) },
                        onToggleFavorite = { onToggleFavorite(track) }
                    )
                }
            }
        }
    }
}

// =========================================================================
// 3. FAVOURITES TAB SCREEN: List of favorite tracks with list play controls
// =========================================================================

@Composable
private fun FavouritesScreen(
    favoriteTracks: List<Track>,
    pinFavoritesEnabled: Boolean,
    cachedTrackIds: Set<String>,
    downloadProgress: CollectionDownloadProgress?,
    onTogglePinFavorites: (Boolean) -> Unit,
    onPlayTrackList: (tracks: List<Track>, startIndex: Int?, shuffled: Boolean) -> Unit,
    onTrackTap: (tappedTrack: Track, fallbackTracks: List<Track>, fallbackStartIndex: Int) -> Unit = { _, tracks, startIdx ->
        onPlayTrackList(tracks, startIdx, false)
    },
    onToggleFavorite: (Track) -> Unit,
    favouritesListState: LazyListState = rememberLazyListState()
) {
    val cachedFavCount = remember(favoriteTracks, cachedTrackIds) {
        favoriteTracks.count { it.id in cachedTrackIds }
    }
    val shuffleableFavorites = remember(favoriteTracks) {
        favoriteTracks.filterNot { it.isPodcast }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Favourites", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite)
                Text(
                    "${favoriteTracks.size} Tracks Starred" +
                        if (pinFavoritesEnabled) " • $cachedFavCount Cached Offline" else "",
                    style = CockpitTokens.TabularStyle,
                    fontSize = 12.sp,
                    color = if (pinFavoritesEnabled) CockpitTokens.InstrumentAmber else CockpitTokens.InstrumentGrey
                )
            }
            FilterChip(
                selected = pinFavoritesEnabled,
                onClick = { onTogglePinFavorites(!pinFavoritesEnabled) },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = CockpitTokens.AnodizedCharcoal,
                    labelColor = CockpitTokens.PhosphorWhite,
                    selectedContainerColor = CockpitTokens.SignalOrange,
                    selectedLabelColor = CockpitTokens.CarbonObsidian
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = pinFavoritesEnabled,
                    borderColor = CockpitTokens.SpecularHairline,
                    selectedBorderColor = CockpitTokens.SignalOrange
                ),
                label = {
                    Text(
                        when {
                            downloadProgress?.isDownloading == true ->
                                "Caching ${downloadProgress.completedTracks}/${downloadProgress.totalTracks}"
                            pinFavoritesEnabled -> "Cached Offline"
                            else -> "Cache Favourites"
                        },
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp
                    )
                }
            )
        }

        Spacer(Modifier.height(14.dp))

        if (favoriteTracks.isNotEmpty()) {
            // --- List Play Controls for Favourites ---
            ListPlayControls(
                onPlayAll = { onPlayTrackList(favoriteTracks, 0, false) },
                onShufflePlay = {
                    if (shuffleableFavorites.isNotEmpty()) {
                        onPlayTrackList(shuffleableFavorites, 0, true)
                    }
                },
                showShuffle = shuffleableFavorites.isNotEmpty()
            )

            Spacer(Modifier.height(14.dp))

            LazyColumn(
                state = favouritesListState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                itemsIndexed(favoriteTracks, key = { idx, track -> "${track.id}_$idx" }) { idx, track ->
                    TrackListItemRow(
                        trackNumber = idx + 1,
                        track = track,
                        isCached = track.id in cachedTrackIds,
                        onTrackClick = {
                            // Rule: Play starting from this track and all tracks below it (or Auto-Add next if enabled)
                            val sublist = favoriteTracks.drop(idx)
                            onTrackTap(track, sublist, 0)
                        },
                        onToggleFavorite = { onToggleFavorite(track) }
                    )
                }
            }
        } else {
            EmptyStateView("No favourite tracks yet.\nTap the heart icon on any song to add it here.")
        }
    }
}

// Reusable List Play Controls Header
@Composable
private fun ListPlayControls(
    onPlayAll: () -> Unit,
    onShufflePlay: () -> Unit,
    showShuffle: Boolean = true
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Button(
            onClick = onPlayAll,
            shape = RoundedCornerShape(12.dp),
            modifier = if (showShuffle) Modifier.weight(1f).height(48.dp) else Modifier.fillMaxWidth().height(48.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = CockpitTokens.SignalOrange,
                contentColor = CockpitTokens.CarbonObsidian
            )
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp), tint = CockpitTokens.CarbonObsidian)
            Spacer(Modifier.width(6.dp))
            Text(if (showShuffle) "Play All" else "Play in Order", color = CockpitTokens.CarbonObsidian, fontWeight = FontWeight.Bold)
        }
        if (showShuffle) {
            OutlinedButton(
                onClick = onShufflePlay,
                shape = RoundedCornerShape(12.dp),
                border = CockpitTokens.HairlineBorder,
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = CockpitTokens.MachinedGraphite,
                    contentColor = CockpitTokens.PhosphorWhite
                ),
                modifier = Modifier.weight(1f).height(48.dp)
            ) {
                Icon(Icons.Filled.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp), tint = CockpitTokens.SignalOrange)
                Spacer(Modifier.width(6.dp))
                Text("Shuffle Play", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private fun formatTrackSubtitle(track: Track, isCached: Boolean = false): String =
    listOfNotNull(
        track.artistName.trim().takeIf { it.isNotEmpty() },
        track.albumTitle.trim().takeIf { it.isNotEmpty() },
        "CACHED".takeIf { isCached }
    ).joinToString(" • ")

// Reusable Track Item Row
@Composable
private fun TrackListItemRow(
    trackNumber: Int,
    track: Track,
    isCached: Boolean = false,
    onTrackClick: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    Surface(
        color = CockpitTokens.AnodizedCharcoal,
        shape = RoundedCornerShape(10.dp),
        border = CockpitTokens.HairlineBorder,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onTrackClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$trackNumber",
                style = CockpitTokens.TabularStyle,
                fontSize = 12.sp,
                color = CockpitTokens.InstrumentGrey,
                modifier = Modifier.width(28.dp),
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(track.title, fontWeight = FontWeight.SemiBold, color = CockpitTokens.PhosphorWhite, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val subtitle = formatTrackSubtitle(track, isCached = isCached)
                if (subtitle.isNotEmpty()) {
                    Text(
                        subtitle,
                        color = if (isCached) CockpitTokens.InstrumentAmber else CockpitTokens.InstrumentGrey,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (track.durationMs > 0) {
                Text(
                    formatDuration(track.durationMs),
                    style = CockpitTokens.TabularStyle,
                    color = CockpitTokens.InstrumentGrey,
                    fontSize = 12.sp
                )
                Spacer(Modifier.width(4.dp))
            }
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    imageVector = if (track.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = "Favorite",
                    tint = if (track.isFavorite) CockpitTokens.CrimsonPulse else CockpitTokens.InstrumentGrey,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

// =========================================================================
// 4. PERSISTENT BOTTOM NOW PLAYING MINI-BAR
// =========================================================================

@Composable
private fun NowPlayingMiniBar(
    state: PlaybackStateSnapshot,
    artworkUrl: String? = null,
    castDeviceName: String? = null,
    onOpenFullScreen: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    val track = state.currentTrack ?: return
    val progress = if (track.durationMs > 0) {
        (state.positionMs.toFloat() / track.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    // Sizing configuration: Expanded (~1.5x vertical footprint) for enhanced touch ergonomics & readability.
    // Set USE_EXPANDED_MINI_BAR = false to instantly revert to original compact dimensions.
    val USE_EXPANDED_MINI_BAR = true

    val outerPadHoriz = 12.dp
    val outerPadTop = if (USE_EXPANDED_MINI_BAR) 12.dp else 6.dp
    val outerPadBottom = if (USE_EXPANDED_MINI_BAR) 8.dp else 6.dp
    val rowPadHoriz = 12.dp
    val rowPadVert = if (USE_EXPANDED_MINI_BAR) 15.dp else 10.dp
    val barCornerRadius = if (USE_EXPANDED_MINI_BAR) 18.dp else 16.dp

    val artSize = if (USE_EXPANDED_MINI_BAR) 60.dp else 44.dp
    val artRadius = if (USE_EXPANDED_MINI_BAR) 10.dp else 8.dp
    val artSpacerWidth = if (USE_EXPANDED_MINI_BAR) 14.dp else 12.dp

    val titleFontSize = if (USE_EXPANDED_MINI_BAR) 15.sp else 14.sp
    val artistFontSize = if (USE_EXPANDED_MINI_BAR) 13.sp else 12.sp
    val textVerticalSpacing = if (USE_EXPANDED_MINI_BAR) 3.dp else 0.dp

    val favIconSize = if (USE_EXPANDED_MINI_BAR) 24.dp else 22.dp
    val playPauseBtnSize = if (USE_EXPANDED_MINI_BAR) 48.dp else 38.dp
    val playPauseIconSize = if (USE_EXPANDED_MINI_BAR) 28.dp else 22.dp
    val nextIconSize = if (USE_EXPANDED_MINI_BAR) 26.dp else 24.dp
    val progressBarHeight = if (USE_EXPANDED_MINI_BAR) 3.dp else 2.dp

    Surface(
        color = CockpitTokens.MachinedGraphite,
        shape = RoundedCornerShape(barCornerRadius),
        border = CockpitTokens.HairlineBorder,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = outerPadHoriz, end = outerPadHoriz, top = outerPadTop, bottom = outerPadBottom)
            .clickable(onClick = onOpenFullScreen)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .padding(horizontal = rowPadHoriz, vertical = rowPadVert)
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Recessed Album Art Well
                Box(
                    modifier = Modifier
                        .size(artSize)
                        .clip(RoundedCornerShape(artRadius))
                        .background(CockpitTokens.AnodizedCharcoal)
                        .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(artRadius)),
                    contentAlignment = Alignment.Center
                ) {
                    AsyncArtworkImage(
                        artworkUrl = artworkUrl,
                        contentDescription = track.title,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Icon(
                            Icons.Filled.MusicNote,
                            contentDescription = null,
                            tint = CockpitTokens.SignalOrange,
                            modifier = Modifier.size(if (USE_EXPANDED_MINI_BAR) 28.dp else 24.dp)
                        )
                    }
                }

                Spacer(Modifier.width(artSpacerWidth))

                // Track info
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        fontWeight = FontWeight.Bold,
                        color = CockpitTokens.PhosphorWhite,
                        fontSize = titleFontSize,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val miniSubtitle = formatTrackSubtitle(track)
                    if (miniSubtitle.isNotEmpty()) {
                        if (textVerticalSpacing > 0.dp) {
                            Spacer(Modifier.height(textVerticalSpacing))
                        }
                        Text(
                            text = miniSubtitle,
                            fontSize = artistFontSize,
                            color = CockpitTokens.InstrumentGrey,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!castDeviceName.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CastConnected,
                                contentDescription = null,
                                tint = CockpitTokens.SignalOrange,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "Casting to $castDeviceName",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CockpitTokens.InstrumentAmber,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Controls: Favorite, Play/Pause, Next (Pure Icons)
                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        imageVector = if (track.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = "Favorite",
                        tint = if (track.isFavorite) CockpitTokens.CrimsonPulse else CockpitTokens.InstrumentGrey,
                        modifier = Modifier.size(favIconSize)
                    )
                }

                FilledIconButton(
                    onClick = onTogglePlayPause,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = CockpitTokens.SignalOrange),
                    modifier = Modifier.size(playPauseBtnSize)
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (state.isPlaying) "Pause" else "Play",
                        tint = CockpitTokens.CarbonObsidian,
                        modifier = Modifier.size(playPauseIconSize)
                    )
                }

                IconButton(onClick = onNext) {
                    Icon(
                        imageVector = Icons.Filled.SkipNext,
                        contentDescription = "Next Track",
                        tint = CockpitTokens.PhosphorWhite,
                        modifier = Modifier.size(nextIconSize)
                    )
                }
            }

            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(progressBarHeight),
                color = CockpitTokens.SignalOrange,
                trackColor = CockpitTokens.AnodizedCharcoal
            )
        }
    }
}

// =========================================================================
// 5. FULL NOW PLAYING SCREEN: Art, Scrubber, Full Controls, Top-Right Queue
// =========================================================================

@Composable
private fun NowPlayingFullScreen(
    playbackState: PlaybackStateSnapshot,
    dspConfig: DspConfig,
    isPro: Boolean = false,
    artworkUrl: String? = null,
    castState: CastPlaybackState = CastPlaybackState(),
    onOpenCastSheet: () -> Unit = {},
    onClose: () -> Unit,
    onOpenQueue: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleFavorite: () -> Unit
) {
    val track = playbackState.currentTrack ?: return
    val durationMs = track.durationMs

    var isDragging by remember { mutableStateOf(false) }
    var dragPos by remember { mutableStateOf(0f) }
    val currentPosition = if (isDragging) dragPos else playbackState.positionMs.toFloat()
    val maxRange = if (durationMs > 0) durationMs.toFloat() else 100f

    Surface(
        color = CockpitTokens.CarbonObsidian,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // --- Top Bar: Collapse (left), Source Context (center), Queue Button (top-right) ---
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(CockpitTokens.MachinedGraphite)
                        .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(12.dp))
                ) {
                    Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Minimize", modifier = Modifier.size(28.dp), tint = CockpitTokens.PhosphorWhite)
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(
                        playbackState.sourceTitle.ifEmpty { track.albumTitle.ifEmpty { "Active Queue" } },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = CockpitTokens.PhosphorWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "ReplayGain: ${(if (isPro) dspConfig.replayGainMode else ReplayGainMode.OFF).name}",
                        style = CockpitTokens.TabularStyle,
                        fontSize = 11.sp,
                        color = CockpitTokens.InstrumentAmber,
                        maxLines = 1
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (castState.isSupported) {
                        PlatformCastButton(
                            isConnected = castState.isConnected,
                            isConnecting = castState.isConnecting,
                            onOpenCastSheet = onOpenCastSheet,
                            compact = false
                        )
                    }

                    // Standard queue button at top right
                    IconButton(
                        onClick = onOpenQueue,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(CockpitTokens.MachinedGraphite)
                            .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(12.dp))
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = "Play Queue",
                            modifier = Modifier.size(24.dp),
                            tint = CockpitTokens.PhosphorWhite
                        )
                    }
                }
            }

            val activeCastName = castState.activeDevice?.name
            if (castState.isConnected && !activeCastName.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    onClick = { if (!castState.usesNativePicker) onOpenCastSheet() },
                    enabled = !castState.usesNativePicker,
                    color = CockpitTokens.MachinedGraphite,
                    shape = RoundedCornerShape(999.dp),
                    border = CockpitTokens.HeroBorder
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CastConnected,
                            contentDescription = null,
                            tint = CockpitTokens.SignalOrange,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Casting to $activeCastName",
                            color = CockpitTokens.InstrumentAmber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            // --- Studio Framed Artwork Well ---
            Box(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .sizeIn(maxWidth = 272.dp, maxHeight = 272.dp)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(CockpitTokens.MachinedGraphite)
                    .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(20.dp)),
                contentAlignment = Alignment.Center
            ) {
                AsyncArtworkImage(
                    artworkUrl = artworkUrl,
                    contentDescription = track.title,
                    modifier = Modifier.fillMaxSize()
                ) {
                    Icon(
                        Icons.Filled.Album,
                        contentDescription = null,
                        modifier = Modifier.size(104.dp),
                        tint = CockpitTokens.SignalOrange
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            // --- Track Title & Favorite Button ---
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        track.title,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = CockpitTokens.PhosphorWhite,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val fullSubtitle = formatTrackSubtitle(track)
                    if (fullSubtitle.isNotEmpty()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            fullSubtitle,
                            fontSize = 14.sp,
                            color = CockpitTokens.InstrumentGrey,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                IconButton(onClick = onToggleFavorite) {
                    Icon(
                        imageVector = if (track.isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = "Favorite",
                        tint = if (track.isFavorite) CockpitTokens.CrimsonPulse else CockpitTokens.InstrumentGrey,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // --- Progress Scrubber / Seek Bar ---
            Column(modifier = Modifier.fillMaxWidth()) {
                Slider(
                    value = currentPosition.coerceIn(0f, maxRange),
                    onValueChange = {
                        isDragging = true
                        dragPos = it
                    },
                    onValueChangeFinished = {
                        isDragging = false
                        onSeek(dragPos.toLong())
                    },
                    valueRange = 0f..maxRange,
                    colors = SliderDefaults.colors(
                        thumbColor = CockpitTokens.SignalOrange,
                        activeTrackColor = CockpitTokens.SignalOrange,
                        inactiveTrackColor = CockpitTokens.MachinedGraphite
                    )
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        formatDuration(currentPosition.toLong()),
                        style = CockpitTokens.TabularStyle,
                        fontSize = 12.sp,
                        color = CockpitTokens.InstrumentGrey
                    )
                    Text(
                        formatDuration(durationMs),
                        style = CockpitTokens.TabularStyle,
                        fontSize = 12.sp,
                        color = CockpitTokens.InstrumentGrey
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // --- Full Playback Controls Row at the bottom ---
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Shuffle Toggle
                val isPodcastActive = playbackState.currentItem?.track?.isPodcast == true
                IconButton(
                    onClick = onToggleShuffle,
                    enabled = !isPodcastActive
                ) {
                    Icon(
                        Icons.Filled.Shuffle,
                        contentDescription = if (isPodcastActive) "Shuffle disabled for podcasts & audiobooks" else "Shuffle",
                        tint = when {
                            isPodcastActive -> CockpitTokens.EtchedSlate
                            playbackState.shuffleEnabled -> CockpitTokens.SignalOrange
                            else -> CockpitTokens.InstrumentGrey
                        },
                        modifier = Modifier.size(26.dp)
                    )
                }

                // Previous
                IconButton(onClick = onPrevious) {
                    Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous", tint = CockpitTokens.PhosphorWhite, modifier = Modifier.size(36.dp))
                }

                // Large Play/Pause
                FilledIconButton(
                    onClick = onTogglePlayPause,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = CockpitTokens.SignalOrange),
                    modifier = Modifier.size(72.dp)
                ) {
                    Icon(
                        imageVector = if (playbackState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                        tint = CockpitTokens.CarbonObsidian,
                        modifier = Modifier.size(36.dp)
                    )
                }

                // Next
                IconButton(onClick = onNext) {
                    Icon(Icons.Filled.SkipNext, contentDescription = "Next", tint = CockpitTokens.PhosphorWhite, modifier = Modifier.size(36.dp))
                }

                // Repeat Mode Cycle
                IconButton(onClick = onCycleRepeat) {
                    Icon(
                        imageVector = when (playbackState.repeatMode) {
                            RepeatMode.REPEAT_ONE -> Icons.Filled.RepeatOne
                            else -> Icons.Filled.Repeat
                        },
                        contentDescription = "Repeat",
                        tint = if (playbackState.repeatMode != RepeatMode.OFF) CockpitTokens.SignalOrange else CockpitTokens.InstrumentGrey,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

// =========================================================================
// 6. QUEUE SCREEN / MODAL
// =========================================================================

@Composable
private fun QueueScreen(
    playbackState: PlaybackStateSnapshot,
    onClose: () -> Unit,
    onSkipToQueueIndex: (Int) -> Unit
) {
    Surface(
        color = CockpitTokens.CarbonObsidian,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(16.dp)
        ) {
            // Top Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(CockpitTokens.MachinedGraphite)
                        .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(10.dp))
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = CockpitTokens.PhosphorWhite)
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Playing Queue", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite)
                    Text(
                        "${playbackState.queue.size} Tracks Queued",
                        style = CockpitTokens.TabularStyle,
                        fontSize = 12.sp,
                        color = CockpitTokens.InstrumentGrey
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            if (playbackState.queue.isEmpty()) {
                EmptyStateView("Queue is empty.")
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(playbackState.queue, key = { idx, item -> "${item.queueItemId}_$idx" }) { idx, item ->
                        val isCurrent = idx == playbackState.currentIndex
                        val track = item.track

                        Surface(
                            color = if (isCurrent) CockpitTokens.MachinedGraphite else CockpitTokens.AnodizedCharcoal,
                            shape = RoundedCornerShape(10.dp),
                            border = if (isCurrent) CockpitTokens.HeroBorder else CockpitTokens.HairlineBorder,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSkipToQueueIndex(idx) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isCurrent) {
                                    Icon(
                                        Icons.Filled.PlayArrow,
                                        contentDescription = "Now Playing",
                                        tint = CockpitTokens.SignalOrange,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Text(
                                        "${idx + 1}",
                                        style = CockpitTokens.TabularStyle,
                                        fontSize = 12.sp,
                                        color = CockpitTokens.InstrumentGrey,
                                        modifier = Modifier.width(20.dp),
                                        textAlign = TextAlign.Center
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        track.title,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isCurrent) CockpitTokens.SignalOrange else CockpitTokens.PhosphorWhite,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val queueSubtitle = formatTrackSubtitle(track)
                                    if (queueSubtitle.isNotEmpty()) {
                                        Text(
                                            queueSubtitle,
                                            fontSize = 12.sp,
                                            color = CockpitTokens.InstrumentGrey,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (track.durationMs > 0) {
                                    Text(
                                        formatDuration(track.durationMs),
                                        style = CockpitTokens.TabularStyle,
                                        fontSize = 12.sp,
                                        color = CockpitTokens.InstrumentGrey
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// =========================================================================
// 7. SETTINGS, QUALITY & DSP SCREEN
// =========================================================================

@Composable
private fun SettingsAndDspScreen(
    serverConfig: ServerConnectionConfig,
    catalogRepo: OpenPlayerCatalogRepository,
    cacheManager: DualTierCacheManager,
    jellyfinProvider: JellyfinMusicProvider,
    navidromeProvider: NavidromeMusicProvider,
    syncState: CatalogSyncState = CatalogSyncState(),
    onSyncLibrary: () -> Unit,
    onDisconnectServer: () -> Unit,
    qualityConfig: StreamingQualityConfig,
    onUpdateQuality: (StreamingQualityConfig) -> Unit,
    dspConfig: DspConfig,
    onUpdateDsp: (DspConfig) -> Unit,
    queueBehaviorConfig: QueueBehaviorConfig,
    onUpdateQueueBehavior: (QueueBehaviorConfig) -> Unit,
    subscriptionState: SubscriptionUiState,
    onOpenPaywall: (ProFeature?) -> Unit,
    onManageSubscription: () -> Unit,
    rollingBytes: Long,
    rollingTrackCount: Int,
    pinnedBytes: Long,
    pinnedTrackCount: Int,
    allAlbums: List<Album>,
    allPlaylists: List<Playlist>,
    pinnedAlbums: Set<String>,
    pinnedPlaylists: Set<String>,
    pinFavoritesEnabled: Boolean,
    cachedTrackIds: Set<String>,
    activeDownloads: Map<String, CollectionDownloadProgress>,
    tracksCount: Int,
    albumsCount: Int,
    artistsCount: Int,
    jamState: JamSessionState,
    onStartHostingJam: () -> Unit,
    onOpenJoinJamDialog: () -> Unit,
    onLeaveJam: () -> Unit,
    onOpenExternalLink: (title: String, url: String, description: String) -> Unit
) {
    val scope = rememberCoroutineScope()

    LaunchedEffect(syncState.isSyncing, syncState.completedAtEpochMs) {
        if (!syncState.isSyncing && syncState.lastResultMessage != null) {
            delay(5000)
            catalogRepo.clearSyncResultMessage()
        }
    }

    val cachedPlaylistItems = remember(allPlaylists, pinnedPlaylists) {
        allPlaylists.filter { it.id in pinnedPlaylists }
    }
    val cachedAlbumItems = remember(allAlbums, pinnedAlbums) {
        allAlbums.filter { it.id in pinnedAlbums }
    }
    val totalUsedBytes = rollingBytes + pinnedBytes
    val isPro = subscriptionState.isPro

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // OpenPlayer Pro Banner Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                shape = RoundedCornerShape(12.dp),
                border = if (isPro) CockpitTokens.AmberBorder else CockpitTokens.HeroBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenPaywall(null) }
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "OpenPlayer Pro",
                            fontWeight = FontWeight.Bold,
                            color = CockpitTokens.PhosphorWhite,
                            fontSize = 18.sp
                        )
                        ProBadgePill(isProActive = isPro)
                    }

                    if (!isPro) {
                        Text(
                            text = "Unlock Party Jam hosting (Jellyfin), Auto-Add to Queue, Smart Crossfade, and ReplayGain across your phone and car with a 14-day free trial.",
                            fontSize = 13.sp,
                            color = CockpitTokens.InstrumentGrey
                        )
                        Button(
                            onClick = { onOpenPaywall(null) },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CockpitTokens.SignalOrange,
                                contentColor = CockpitTokens.CarbonObsidian
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Start 14-Day Free Trial", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    } else {
                        val activePlanName = when (subscriptionState.entitlement.activeTier) {
                            SubscriptionPlanTier.MONTHLY -> "Monthly Pro"
                            SubscriptionPlanTier.ANNUAL -> "Annual Pro"
                            SubscriptionPlanTier.LIFETIME -> "Lifetime Pro"
                            null -> "Active Subscription"
                        }
                        Text(
                            text = "$activePlanName active on this Google account.",
                            fontSize = 13.sp,
                            color = CockpitTokens.InstrumentAmber,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { onOpenPaywall(null) },
                                shape = RoundedCornerShape(12.dp),
                                border = CockpitTokens.HairlineBorder,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("View Plans", color = CockpitTokens.PhosphorWhite, fontWeight = FontWeight.SemiBold)
                            }
                            if (subscriptionState.entitlement.activeTier != SubscriptionPlanTier.LIFETIME) {
                                OutlinedButton(
                                    onClick = onManageSubscription,
                                    shape = RoundedCornerShape(12.dp),
                                    border = CockpitTokens.AmberBorder,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Manage Subscription", color = CockpitTokens.InstrumentAmber, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Connected Server Section
        item {
            Text("Connected Music Server", fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite, fontSize = 18.sp)
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                shape = RoundedCornerShape(12.dp),
                border = CockpitTokens.HairlineBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Server: ${serverConfig.serverName}", fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite)
                    Text("Provider: ${serverConfig.providerType.name}", fontSize = 13.sp, color = CockpitTokens.InstrumentGrey)
                    Text("URL: ${serverConfig.baseUrl}", fontSize = 13.sp, color = CockpitTokens.InstrumentGrey)
                    Text("User: ${serverConfig.username}", fontSize = 13.sp, color = CockpitTokens.InstrumentGrey)

                    Surface(
                        color = CockpitTokens.MachinedGraphite,
                        shape = RoundedCornerShape(8.dp),
                        border = CockpitTokens.HairlineBorder,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "$tracksCount Tracks • $albumsCount Albums • $artistsCount Artists in Local Database",
                            style = CockpitTokens.TabularStyle,
                            modifier = Modifier.padding(10.dp),
                            fontSize = 12.sp,
                            color = CockpitTokens.InstrumentAmber
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { onSyncLibrary() },
                            enabled = !syncState.isSyncing,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(if (syncState.isSyncing) "Syncing..." else "Sync Library Now", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = onDisconnectServer,
                            shape = RoundedCornerShape(12.dp),
                            border = CockpitTokens.HairlineBorder,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Disconnect", color = CockpitTokens.CrimsonPulse, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    if (syncState.isSyncing) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                                color = CockpitTokens.SignalOrange,
                                trackColor = CockpitTokens.MachinedGraphite
                            )
                            Text(
                                text = syncState.phase.ifBlank { "Syncing library..." },
                                color = CockpitTokens.InstrumentAmber,
                                fontSize = 12.sp
                            )
                        }
                    } else if (syncState.lastResultMessage != null) {
                        Text(
                            text = syncState.lastResultMessage!!,
                            color = if (syncState.isError) CockpitTokens.CrimsonPulse else CockpitTokens.InstrumentAmber,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        // Offline Mode & Cache Controls
        item {
            Text("Offline Mode & Cache Limits", fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite, fontSize = 18.sp)
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                shape = RoundedCornerShape(12.dp),
                border = CockpitTokens.HairlineBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    // 1. Offline Mode Switch
                    Surface(
                        color = CockpitTokens.MachinedGraphite,
                        shape = RoundedCornerShape(10.dp),
                        border = if (qualityConfig.offlineOnlyMode) CockpitTokens.HeroBorder else CockpitTokens.HairlineBorder,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Offline Mode",
                                    fontWeight = FontWeight.Bold,
                                    color = if (qualityConfig.offlineOnlyMode) CockpitTokens.InstrumentAmber else CockpitTokens.PhosphorWhite,
                                    fontSize = 14.sp
                                )
                                Text(
                                    "Show only cached playlists in player UI and play strictly from on-device cache",
                                    fontSize = 12.sp,
                                    color = CockpitTokens.InstrumentGrey
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Switch(
                                checked = qualityConfig.offlineOnlyMode,
                                onCheckedChange = { enabled ->
                                    onUpdateQuality(qualityConfig.copy(offlineOnlyMode = enabled))
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = CockpitTokens.CarbonObsidian,
                                    checkedTrackColor = CockpitTokens.SignalOrange
                                )
                            )
                        }
                    }

                    // 2. Favourites Caching Toggle
                    val favTracksAll = remember(tracksCount) { catalogRepo.getFavoriteTracks(offlineOnly = false) }
                    val favDownloadProgress = activeDownloads[cacheManager.downloadKey(PinTargetType.FAVORITES_COLLECTION, "favorites")]
                    Surface(
                        color = CockpitTokens.MachinedGraphite,
                        shape = RoundedCornerShape(10.dp),
                        border = if (pinFavoritesEnabled) CockpitTokens.HeroBorder else CockpitTokens.HairlineBorder,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Cache Favourites Offline",
                                    fontWeight = FontWeight.Bold,
                                    color = if (pinFavoritesEnabled) CockpitTokens.InstrumentAmber else CockpitTokens.PhosphorWhite,
                                    fontSize = 14.sp
                                )
                                Text(
                                    when {
                                        favDownloadProgress?.isDownloading == true ->
                                            "Downloading ${favDownloadProgress.completedTracks} / ${favDownloadProgress.totalTracks} favourite tracks..."
                                        pinFavoritesEnabled ->
                                            "Enabled • ${favTracksAll.count { it.id in cachedTrackIds }} / ${favTracksAll.size} favourite tracks cached on device"
                                        else ->
                                            "Automatically download and keep all starred tracks offline (${favTracksAll.size} tracks)"
                                    },
                                    fontSize = 12.sp,
                                    color = CockpitTokens.InstrumentGrey
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Switch(
                                checked = pinFavoritesEnabled,
                                onCheckedChange = { enabled ->
                                    scope.launch {
                                        val provider = if (serverConfig.providerType == ServerType.JELLYFIN) jellyfinProvider else navidromeProvider
                                        cacheManager.setPinFavoritesEnabled(
                                            enabled = enabled,
                                            favoriteTracks = catalogRepo.getFavoriteTracks(offlineOnly = false),
                                            provider = provider,
                                            serverConfig = serverConfig
                                        )
                                    }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = CockpitTokens.CarbonObsidian,
                                    checkedTrackColor = CockpitTokens.SignalOrange
                                )
                            )
                        }
                    }

                    // 3. Storage Usage Summary
                    Surface(
                        color = CockpitTokens.MachinedGraphite,
                        shape = RoundedCornerShape(8.dp),
                        border = CockpitTokens.HairlineBorder,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "Total Cache Used: ${totalUsedBytes / 1_000_000} MB / ${qualityConfig.maxOverallCacheBytes / (1024L * 1024L * 1024L)} GB Max",
                                style = CockpitTokens.TabularStyle,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = CockpitTokens.InstrumentAmber
                            )
                            Text(
                                "Pinned Offline: ${pinnedBytes / 1_000_000} MB ($pinnedTrackCount tracks) • Rolling LRU: ${rollingBytes / 1_000_000} MB ($rollingTrackCount / ${qualityConfig.rollingCacheMaxTrackCount} tracks)",
                                style = CockpitTokens.TabularStyle,
                                fontSize = 11.sp,
                                color = CockpitTokens.InstrumentGrey
                            )
                        }
                    }

                    // 4. Maximum Overall Cache Storage Limit
                    Text(
                        "Maximum Overall Storage Limit: ${qualityConfig.maxOverallCacheBytes / (1024L * 1024L * 1024L)} GB",
                        color = CockpitTokens.PhosphorWhite,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    val overallLimitGbOptions = listOf(1L, 2L, 5L, 10L, 20L, 50L)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(overallLimitGbOptions) { gb ->
                            val bytes = gb * 1024L * 1024L * 1024L
                            FilterChip(
                                selected = qualityConfig.maxOverallCacheBytes == bytes,
                                onClick = {
                                    onUpdateQuality(
                                        qualityConfig.copy(
                                            maxOverallCacheBytes = bytes,
                                            rollingCacheMaxBytes = qualityConfig.rollingCacheMaxBytes.coerceAtMost(bytes)
                                        )
                                    )
                                },
                                label = { Text("$gb GB") }
                            )
                        }
                    }

                    // 5. Maximum Rolling Cache Storage Limit
                    val rollingLimitMbDisplay = if (qualityConfig.rollingCacheMaxBytes >= 1024L * 1024L * 1024L) {
                        "${qualityConfig.rollingCacheMaxBytes / (1024L * 1024L * 1024L)} GB"
                    } else {
                        "${qualityConfig.rollingCacheMaxBytes / (1024L * 1024L)} MB"
                    }
                    Text(
                        "Rolling Cache Storage Limit: $rollingLimitMbDisplay",
                        color = CockpitTokens.PhosphorWhite,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    val rollingOptionsBytes = listOf(
                        256L * 1024L * 1024L to "256 MB",
                        512L * 1024L * 1024L to "512 MB",
                        1L * 1024L * 1024L * 1024L to "1 GB",
                        2L * 1024L * 1024L * 1024L to "2 GB",
                        5L * 1024L * 1024L * 1024L to "5 GB",
                        10L * 1024L * 1024L * 1024L to "10 GB"
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(rollingOptionsBytes) { (bytes, label) ->
                            val enabled = bytes <= qualityConfig.maxOverallCacheBytes
                            FilterChip(
                                selected = qualityConfig.rollingCacheMaxBytes == bytes,
                                enabled = enabled,
                                onClick = { onUpdateQuality(qualityConfig.copy(rollingCacheMaxBytes = bytes)) },
                                label = { Text(label) }
                            )
                        }
                    }

                    // 6. Number of Tracks Cached in Rolling Cache
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Rolling Cache Track Limit: ${qualityConfig.rollingCacheMaxTrackCount} tracks",
                            color = CockpitTokens.PhosphorWhite,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (rollingTrackCount > 0) {
                            TextButton(
                                onClick = { scope.launch { cacheManager.clearRollingCache() } },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("Clear Rolling ($rollingTrackCount)", color = CockpitTokens.CrimsonPulse, fontSize = 12.sp)
                            }
                        }
                    }
                    val trackLimitOptions = listOf(10, 25, 50, 100, 250, 500)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(trackLimitOptions) { count ->
                            FilterChip(
                                selected = qualityConfig.rollingCacheMaxTrackCount == count,
                                onClick = { onUpdateQuality(qualityConfig.copy(rollingCacheMaxTrackCount = count)) },
                                label = { Text("$count tracks") }
                            )
                        }
                    }

                    // 7. Streaming Quality Preset
                    Text("Streaming Quality Preset: ${qualityConfig.cellularPreset.label}", color = CockpitTokens.PhosphorWhite, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(AudioStreamPreset.entries) { preset ->
                            FilterChip(
                                selected = qualityConfig.cellularPreset == preset,
                                onClick = {
                                    onUpdateQuality(
                                        qualityConfig.copy(
                                            cellularPreset = preset,
                                            automotivePreset = preset,
                                            wifiPreset = preset
                                        )
                                    )
                                },
                                label = {
                                    Text(
                                        when (preset) {
                                            AudioStreamPreset.ORIGINAL_DIRECT -> "Original"
                                            AudioStreamPreset.HIGH_320 -> "High (320k)"
                                            AudioStreamPreset.BALANCED_192 -> "Balanced (192k)"
                                            AudioStreamPreset.DATA_SAVER_128 -> "Data Saver (128k)"
                                            AudioStreamPreset.ULTRA_SAVER_96 -> "Ultra Saver (96k)"
                                        }
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }

        // Cached Playlists & Cached Albums Management Section
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Cached Playlists & Albums", fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite, fontSize = 18.sp)
                if (cachedPlaylistItems.isNotEmpty() || cachedAlbumItems.isNotEmpty()) {
                    TextButton(
                        onClick = { scope.launch { cacheManager.clearAllPinnedAlbumsAndPlaylists() } }
                    ) {
                        Text("Clear All", color = CockpitTokens.CrimsonPulse, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                shape = RoundedCornerShape(12.dp),
                border = CockpitTokens.HairlineBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Cached Playlists Sub-section
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Cached Playlists (${cachedPlaylistItems.size})",
                            fontWeight = FontWeight.Bold,
                            color = CockpitTokens.InstrumentAmber,
                            fontSize = 14.sp
                        )
                        if (cachedPlaylistItems.isNotEmpty()) {
                            TextButton(
                                onClick = { scope.launch { cacheManager.clearAllPinnedPlaylists() } },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("Clear All Playlists", color = CockpitTokens.CrimsonPulse, fontSize = 12.sp)
                            }
                        }
                    }

                    if (cachedPlaylistItems.isEmpty()) {
                        Text(
                            "No cached playlists. Enable offline caching from any Playlist view.",
                            fontSize = 12.sp,
                            color = CockpitTokens.InstrumentGrey
                        )
                    } else {
                        cachedPlaylistItems.forEach { playlist ->
                            val plTrackIds = remember(playlist.id, cachedTrackIds) {
                                catalogRepo.getPlaylistTracksOrdered(playlist.id, offlineOnly = false).map { it.id }.toSet()
                            }
                            val plBytes = cacheManager.collectionCachedBytes(plTrackIds)
                            val plCachedCount = cacheManager.collectionCachedTrackCount(plTrackIds)
                            Surface(
                                color = CockpitTokens.MachinedGraphite,
                                shape = RoundedCornerShape(8.dp),
                                border = CockpitTokens.HairlineBorder,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(playlist.name, fontWeight = FontWeight.SemiBold, color = CockpitTokens.PhosphorWhite, fontSize = 13.sp)
                                        Text(
                                            "$plCachedCount / ${plTrackIds.size} tracks • ${plBytes / 1_000_000} MB",
                                            style = CockpitTokens.TabularStyle,
                                            fontSize = 11.sp,
                                            color = CockpitTokens.InstrumentGrey
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                cacheManager.unpinPlaylist(playlist.id, plTrackIds)
                                            }
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        border = CockpitTokens.CrimsonBorder,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text("Clear", color = CockpitTokens.CrimsonPulse, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = CockpitTokens.SpecularHairline, thickness = 1.dp)

                    // Cached Albums Sub-section
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Cached Albums (${cachedAlbumItems.size})",
                            fontWeight = FontWeight.Bold,
                            color = CockpitTokens.InstrumentAmber,
                            fontSize = 14.sp
                        )
                        if (cachedAlbumItems.isNotEmpty()) {
                            TextButton(
                                onClick = { scope.launch { cacheManager.clearAllPinnedAlbums() } },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("Clear All Albums", color = CockpitTokens.CrimsonPulse, fontSize = 12.sp)
                            }
                        }
                    }

                    if (cachedAlbumItems.isEmpty()) {
                        Text(
                            "No cached albums. Enable offline caching from any Album view.",
                            fontSize = 12.sp,
                            color = CockpitTokens.InstrumentGrey
                        )
                    } else {
                        cachedAlbumItems.forEach { album ->
                            val albTrackIds = remember(album.id, cachedTrackIds) {
                                catalogRepo.getAlbumTracksOrdered(album.id, offlineOnly = false).map { it.id }.toSet()
                            }
                            val albBytes = cacheManager.collectionCachedBytes(albTrackIds)
                            val albCachedCount = cacheManager.collectionCachedTrackCount(albTrackIds)
                            Surface(
                                color = CockpitTokens.MachinedGraphite,
                                shape = RoundedCornerShape(8.dp),
                                border = CockpitTokens.HairlineBorder,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(album.title, fontWeight = FontWeight.SemiBold, color = CockpitTokens.PhosphorWhite, fontSize = 13.sp)
                                        Text(
                                            "${album.artistName} • $albCachedCount / ${albTrackIds.size} tracks • ${albBytes / 1_000_000} MB",
                                            style = CockpitTokens.TabularStyle,
                                            fontSize = 11.sp,
                                            color = CockpitTokens.InstrumentGrey
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                cacheManager.unpinAlbum(album.id, albTrackIds)
                                            }
                                        },
                                        shape = RoundedCornerShape(8.dp),
                                        border = CockpitTokens.CrimsonBorder,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text("Clear", color = CockpitTokens.CrimsonPulse, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Auto-Add to Queue Section (Pro)
        item {
            ProFeatureHighlightHeader(
                title = "Auto-Add to Queue",
                isPro = isPro,
                onUpgradeClick = { onOpenPaywall(ProFeature.AUTO_ADD_TO_QUEUE) }
            )
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                shape = RoundedCornerShape(12.dp),
                border = if (isPro) CockpitTokens.HairlineBorder else CockpitTokens.HeroBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (!isPro) Modifier.clickable { onOpenPaywall(ProFeature.AUTO_ADD_TO_QUEUE) } else Modifier)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Built for driving and seamless listening: tapping a track while another track is playing or paused inserts it next in the queue without clearing upcoming songs.",
                        fontSize = 12.sp,
                        color = CockpitTokens.InstrumentGrey
                    )

                    val effectiveAutoAdd = isPro && queueBehaviorConfig.autoAddToQueueEnabled
                    Surface(
                        color = CockpitTokens.MachinedGraphite,
                        shape = RoundedCornerShape(10.dp),
                        border = if (effectiveAutoAdd) CockpitTokens.HeroBorder else CockpitTokens.HairlineBorder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (!isPro) {
                                    onOpenPaywall(ProFeature.AUTO_ADD_TO_QUEUE)
                                } else {
                                    onUpdateQueueBehavior(
                                        queueBehaviorConfig.copy(autoAddToQueueEnabled = !queueBehaviorConfig.autoAddToQueueEnabled)
                                    )
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "Auto-Add to Queue",
                                        fontWeight = FontWeight.Bold,
                                        color = if (effectiveAutoAdd) CockpitTokens.InstrumentAmber else CockpitTokens.PhosphorWhite,
                                        fontSize = 14.sp
                                    )
                                    if (!isPro) {
                                        ProBadgePill(isProActive = false)
                                    }
                                }
                                Text(
                                    text = if (effectiveAutoAdd) {
                                        "Enabled • Tapped tracks are queued next without interrupting playback or unpausing."
                                    } else {
                                        "Default Off • Tapping a track replaces the active queue immediately."
                                    },
                                    fontSize = 12.sp,
                                    color = CockpitTokens.InstrumentGrey
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Switch(
                                checked = effectiveAutoAdd,
                                onCheckedChange = { enabled ->
                                    if (!isPro) {
                                        onOpenPaywall(ProFeature.AUTO_ADD_TO_QUEUE)
                                    } else {
                                        onUpdateQueueBehavior(
                                            queueBehaviorConfig.copy(autoAddToQueueEnabled = enabled)
                                        )
                                    }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = CockpitTokens.CarbonObsidian,
                                    checkedTrackColor = CockpitTokens.SignalOrange
                                )
                            )
                        }
                    }

                    val effectiveAutoPlay = isPro && queueBehaviorConfig.autoAddToQueueEnabled && queueBehaviorConfig.autoPlayAddedTrack
                    val autoPlayRowEnabled = !isPro || queueBehaviorConfig.autoAddToQueueEnabled
                    Surface(
                        color = CockpitTokens.MachinedGraphite,
                        shape = RoundedCornerShape(10.dp),
                        border = if (effectiveAutoPlay) CockpitTokens.HeroBorder else CockpitTokens.HairlineBorder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp)
                            .clickable {
                                if (!isPro) {
                                    onOpenPaywall(ProFeature.AUTO_ADD_TO_QUEUE)
                                } else if (queueBehaviorConfig.autoAddToQueueEnabled) {
                                    onUpdateQueueBehavior(
                                        queueBehaviorConfig.copy(autoPlayAddedTrack = !queueBehaviorConfig.autoPlayAddedTrack)
                                    )
                                }
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "Auto-Play Added Track",
                                        fontWeight = FontWeight.Bold,
                                        color = when {
                                            effectiveAutoPlay -> CockpitTokens.InstrumentAmber
                                            autoPlayRowEnabled -> CockpitTokens.PhosphorWhite
                                            else -> CockpitTokens.EtchedSlate
                                        },
                                        fontSize = 14.sp
                                    )
                                    if (!isPro) {
                                        ProBadgePill(isProActive = false)
                                    }
                                }
                                Text(
                                    text = if (isPro && !queueBehaviorConfig.autoAddToQueueEnabled) {
                                        "Enable Auto-Add to Queue above to play newly added tracks immediately."
                                    } else {
                                        "After inserting next in the queue, play the added track right away while keeping the rest of your queue intact."
                                    },
                                    fontSize = 12.sp,
                                    color = if (autoPlayRowEnabled) CockpitTokens.InstrumentGrey else CockpitTokens.EtchedSlate
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Switch(
                                checked = effectiveAutoPlay,
                                enabled = autoPlayRowEnabled,
                                onCheckedChange = { enabled ->
                                    if (!isPro) {
                                        onOpenPaywall(ProFeature.AUTO_ADD_TO_QUEUE)
                                    } else if (queueBehaviorConfig.autoAddToQueueEnabled) {
                                        onUpdateQueueBehavior(
                                            queueBehaviorConfig.copy(autoPlayAddedTrack = enabled)
                                        )
                                    }
                                },
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = CockpitTokens.CarbonObsidian,
                                    checkedTrackColor = CockpitTokens.SignalOrange
                                )
                            )
                        }
                    }
                }
            }
        }

        // Party Jam Section
        item {
            val isJamHostingSupported = serverConfig.supportsPartyJam
            if (isJamHostingSupported) {
                ProFeatureHighlightHeader(
                    title = "Party Jam (Host & Group Sharing)",
                    isPro = isPro,
                    onUpgradeClick = { onOpenPaywall(ProFeature.PARTY_JAM) }
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Party Jam (Host & Group Sharing)",
                        fontWeight = FontWeight.Bold,
                        color = CockpitTokens.PhosphorWhite,
                        fontSize = 18.sp,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        color = CockpitTokens.MachinedGraphite,
                        shape = RoundedCornerShape(999.dp),
                        border = CockpitTokens.HairlineBorder
                    ) {
                        Text(
                            text = "JELLYFIN ONLY",
                            color = CockpitTokens.InstrumentGrey,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.4.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                shape = RoundedCornerShape(12.dp),
                border = if (isJamHostingSupported && !isPro) CockpitTokens.HeroBorder else CockpitTokens.HairlineBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (isJamHostingSupported && !isPro && !jamState.isActive) Modifier.clickable { onOpenPaywall(ProFeature.PARTY_JAM) } else Modifier)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = when {
                            !isJamHostingSupported ->
                                "Hosting a Party Jam requires a Jellyfin server (Navidrome / Subsonic hosting is not supported yet). You can still join a Jellyfin host's Jam as a free guest."
                            isPro ->
                                "Guests can scan your Jam QR code to control the playback queue in real time. All Pro audio & queue features apply on the host."
                            else ->
                                "Hosting a Party Jam requires OpenPlayer Pro on a Jellyfin server. Guests can scan a Pro host's QR code and join for free."
                        },
                        fontSize = 13.sp,
                        color = CockpitTokens.InstrumentGrey
                    )
                    if (!jamState.isActive) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(
                                onClick = onStartHostingJam,
                                enabled = isJamHostingSupported,
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isPro) CockpitTokens.SignalOrange else CockpitTokens.MachinedGraphite,
                                    contentColor = if (isPro) CockpitTokens.CarbonObsidian else CockpitTokens.InstrumentAmber,
                                    disabledContainerColor = CockpitTokens.MachinedGraphite,
                                    disabledContentColor = CockpitTokens.EtchedSlate
                                ),
                                border = when {
                                    !isJamHostingSupported -> CockpitTokens.HairlineBorder
                                    isPro -> null
                                    else -> CockpitTokens.AmberBorder
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                if (isJamHostingSupported && !isPro) {
                                    Icon(
                                        imageVector = Icons.Filled.Lock,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                }
                                Text(
                                    text = if (isJamHostingSupported) "Host Jam" else "Host (Jellyfin)",
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OutlinedButton(
                                onClick = onOpenJoinJamDialog,
                                shape = RoundedCornerShape(12.dp),
                                border = CockpitTokens.AmberBorder,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Join Jam", color = CockpitTokens.InstrumentAmber, fontWeight = FontWeight.Bold, maxLines = 1)
                            }
                        }
                    } else if (jamState.role == JamRole.HOST_SPEAKER) {
                        val uri = jamState.qrDeepLinkUri.orEmpty()
                        val clipboardManager = LocalClipboardManager.current
                        var copied by remember { mutableStateOf(false) }
                        LaunchedEffect(copied) {
                            if (copied) {
                                delay(2000)
                                copied = false
                            }
                        }
                        val qrBitmap = remember(uri) {
                            if (uri.isNotBlank()) generateQrCodeBitmap(uri, 512) else null
                        }

                        val connectedGuests = jamState.guestCount
                        Text(
                            "Host Mode Active • ${if (connectedGuests == 0) "No Guests" else "$connectedGuests ${if (connectedGuests == 1) "Guest" else "Guests"}"} Connected",
                            color = if (connectedGuests > 0) CockpitTokens.SignalOrange else CockpitTokens.InstrumentAmber,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )

                        Text(
                            "Guests can scan this QR code or use the Jam Link to join and control the playlist:",
                            color = CockpitTokens.InstrumentGrey,
                            fontSize = 12.sp
                        )

                        if (qrBitmap != null) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .background(Color.White, RoundedCornerShape(12.dp))
                                    .padding(12.dp)
                            ) {
                                Image(
                                    bitmap = qrBitmap,
                                    contentDescription = "Party Jam QR Code",
                                    modifier = Modifier.size(200.dp)
                                )
                            }
                        }

                        if (uri.isNotBlank()) {
                            Button(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(uri))
                                    copied = true
                                },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (copied) CockpitTokens.SignalOrange else CockpitTokens.MachinedGraphite,
                                    contentColor = if (copied) CockpitTokens.CarbonObsidian else CockpitTokens.InstrumentAmber
                                ),
                                border = CockpitTokens.AmberBorder,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = if (copied) "Jam Link Copied to Clipboard!" else "Copy Jam Link",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                            }
                        }

                        OutlinedButton(
                            onClick = onLeaveJam,
                            shape = RoundedCornerShape(12.dp),
                            border = CockpitTokens.CrimsonBorder,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("End Jam Session", color = CockpitTokens.CrimsonPulse, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        Text(
                            "Guest Controller Mode Active",
                            color = CockpitTokens.SignalOrange,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Text(
                            "You are currently connected to Party Jam (${jamState.jamGroupId ?: "Session"}). Audio output is muted locally.",
                            color = CockpitTokens.InstrumentGrey,
                            fontSize = 12.sp
                        )
                        OutlinedButton(
                            onClick = onLeaveJam,
                            shape = RoundedCornerShape(12.dp),
                            border = CockpitTokens.CrimsonBorder,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Leave Jam Session", color = CockpitTokens.CrimsonPulse, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // Audio DSP
        item {
            ProFeatureHighlightHeader(
                title = "Audio DSP Suite",
                isPro = isPro,
                onUpgradeClick = { onOpenPaywall(ProFeature.SMART_CROSSFADE) }
            )
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                shape = RoundedCornerShape(12.dp),
                border = if (isPro) CockpitTokens.HairlineBorder else CockpitTokens.HeroBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (!isPro) Modifier.clickable { onOpenPaywall(ProFeature.SMART_CROSSFADE) } else Modifier)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val effectiveRgMode = if (isPro) dspConfig.replayGainMode else ReplayGainMode.OFF
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("ReplayGain Mode:", fontSize = 13.sp, color = CockpitTokens.PhosphorWhite)
                        if (!isPro) {
                            ProBadgePill(isProActive = false)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReplayGainMode.entries.forEach { mode ->
                            FilterChip(
                                selected = effectiveRgMode == mode,
                                onClick = {
                                    if (!isPro && mode != ReplayGainMode.OFF) {
                                        onOpenPaywall(ProFeature.REPLAY_GAIN)
                                    } else if (isPro) {
                                        onUpdateDsp(dspConfig.copy(replayGainMode = mode))
                                    }
                                },
                                leadingIcon = if (!isPro && mode != ReplayGainMode.OFF) {
                                    {
                                        Icon(
                                            imageVector = Icons.Filled.Lock,
                                            contentDescription = null,
                                            tint = CockpitTokens.InstrumentAmber,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                } else null,
                                label = { Text(mode.name) }
                            )
                        }
                    }

                    val effectiveCrossfadeSec = if (isPro) dspConfig.crossfadeDurationSeconds else 0
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Smart Crossfade Duration:", fontSize = 13.sp, color = CockpitTokens.PhosphorWhite)
                        if (!isPro) {
                            ProBadgePill(isProActive = false)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0, 3, 6, 10).forEach { sec ->
                            FilterChip(
                                selected = effectiveCrossfadeSec == sec,
                                onClick = {
                                    if (!isPro && sec != 0) {
                                        onOpenPaywall(ProFeature.SMART_CROSSFADE)
                                    } else if (isPro) {
                                        onUpdateDsp(dspConfig.copy(crossfadeDurationSeconds = sec))
                                    }
                                },
                                leadingIcon = if (!isPro && sec != 0) {
                                    {
                                        Icon(
                                            imageVector = Icons.Filled.Lock,
                                            contentDescription = null,
                                            tint = CockpitTokens.InstrumentAmber,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                } else null,
                                label = { Text(if (sec == 0) "Off" else "${sec}s") }
                            )
                        }
                    }
                }
            }
        }

        // --- Privacy Policy & Data Disclosure (Google Play User Data Compliance) ---
        item {
            Text("About & Privacy", fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite, fontSize = 18.sp)
            Spacer(Modifier.height(8.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                shape = RoundedCornerShape(12.dp),
                border = CockpitTokens.HairlineBorder,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Privacy & Data Disclosure", fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite)
                    Text(
                        "OpenPlayer connects directly to your self-hosted Jellyfin or Navidrome server. Server credentials and tokens are stored encrypted on your device using Android Keystore and are never sent to third-party analytics servers.",
                        fontSize = 12.sp,
                        color = CockpitTokens.InstrumentGrey
                    )
                    TextButton(
                        onClick = {
                            onOpenExternalLink(
                                "Privacy Policy",
                                PRIVACY_POLICY_URL,
                                "Unable to open a web browser on this device. Scan this QR code with another device or copy the link to view the Privacy Policy:"
                            )
                        }
                    ) {
                        Text(
                            "View Privacy Policy (openplayer.org/privacy)",
                            color = CockpitTokens.InstrumentAmber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

// =========================================================================
// 8. SETUP WIZARD & HELPERS
// =========================================================================

@Composable
private fun EmptyStateView(message: String) {
    Box(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = message,
            color = CockpitTokens.InstrumentGrey,
            textAlign = TextAlign.Center,
            fontSize = 14.sp
        )
    }
}

private fun formatDuration(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "$minutes:${if (seconds < 10) "0$seconds" else "$seconds"}"
}

@Composable
private fun ServerSetupWizardScreen(
    onConnectSuccess: (ServerConnectionConfig) -> Unit,
    onLoadDemo: () -> Unit,
    onOpenExternalLink: (title: String, url: String, description: String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val jellyfinProvider = remember { JellyfinMusicProvider() }
    val navidromeProvider = remember { NavidromeMusicProvider() }

    var selectedProvider by remember { mutableStateOf(ServerType.JELLYFIN) }
    var useQuickConnect by remember { mutableStateOf(true) }

    var serverUrl by remember { mutableStateOf("https://") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    var isLoading by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var quickConnectChallenge by remember { mutableStateOf<QuickConnectChallenge?>(null) }
    val phoneDeviceId = remember { ServerConfigRepository.shared.resolveDeviceId("openplayer-phone") }
    val syncState by OpenPlayerCatalogRepository.shared.syncState.collectAsState()

    LaunchedEffect(quickConnectChallenge) {
        val challenge = quickConnectChallenge ?: return@LaunchedEffect
        val normalizedUrl = normalizeServerUrl(serverUrl)
        while (isActive) {
            delay(3000)
            val poll = jellyfinProvider.pollQuickConnect(
                baseUrl = normalizedUrl,
                secret = challenge.secret,
                deviceId = phoneDeviceId,
                deviceName = "OpenPlayer Mobile"
            )
            val auth = poll.getOrNull()
            if (auth != null) {
                statusMessage = "Authenticated as ${auth.username}! Syncing library..."
                isLoading = true
                OpenPlayerCatalogRepository.shared.syncWithServer(jellyfinProvider, auth)
                isLoading = false
                onConnectSuccess(auth)
                break
            }
        }
    }

    BackHandler(enabled = quickConnectChallenge != null) {
        quickConnectChallenge = null
        statusMessage = null
        isLoading = false
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = CockpitTokens.CarbonObsidian
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Text(
                    text = "Welcome to OpenPlayer",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = CockpitTokens.PhosphorWhite
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "No music server configured. Connect your Jellyfin or Navidrome instance to stream your music library.",
                    fontSize = 14.sp,
                    color = CockpitTokens.InstrumentGrey,
                    textAlign = TextAlign.Center
                )
            }

            // Server Type Picker
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                    shape = RoundedCornerShape(12.dp),
                    border = CockpitTokens.HairlineBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("1. Server Provider", fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = selectedProvider == ServerType.JELLYFIN,
                                onClick = {
                                    selectedProvider = ServerType.JELLYFIN
                                    serverUrl = "https://"
                                    errorMessage = null
                                    quickConnectChallenge = null
                                },
                                label = { Text("Jellyfin") }
                            )
                            FilterChip(
                                selected = selectedProvider == ServerType.NAVIDROME,
                                onClick = {
                                    selectedProvider = ServerType.NAVIDROME
                                    serverUrl = "https://"
                                    errorMessage = null
                                    quickConnectChallenge = null
                                },
                                label = { Text("Navidrome / Subsonic") }
                            )
                        }
                    }
                }
            }

            // Server URL Input
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                    shape = RoundedCornerShape(12.dp),
                    border = CockpitTokens.HairlineBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("2. Server Address", fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite)
                        OutlinedTextField(
                            value = serverUrl,
                            onValueChange = { serverUrl = it; errorMessage = null },
                            label = { Text("Server URL (defaults to https://)") },
                            placeholder = { Text("music.example.com") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        if (isInsecurePublicHttpUrl(serverUrl)) {
                            Text(
                                "Warning: Unencrypted http:// on a public host exposes your credentials. Prefer https://.",
                                fontSize = 12.sp,
                                color = CockpitTokens.InstrumentAmber
                            )
                        }
                    }
                }
            }

            // Authentication options
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = CockpitTokens.AnodizedCharcoal),
                    shape = RoundedCornerShape(12.dp),
                    border = CockpitTokens.HairlineBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("3. Authentication", fontWeight = FontWeight.Bold, color = CockpitTokens.PhosphorWhite)

                        if (selectedProvider == ServerType.JELLYFIN) {
                            Text(
                                "Sign-In Method:",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CockpitTokens.InstrumentGrey
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = useQuickConnect,
                                    onClick = { useQuickConnect = true; errorMessage = null },
                                    label = { Text("Sign In with Code") }
                                )
                                FilterChip(
                                    selected = !useQuickConnect,
                                    onClick = { useQuickConnect = false; errorMessage = null },
                                    label = { Text("Username & Password") }
                                )
                            }

                            if (useQuickConnect) {
                                Text(
                                    "QuickConnect pairs your device without typing your password. Generate a 6-digit code and approve it in your Jellyfin web client or mobile app.",
                                    fontSize = 12.sp,
                                    color = CockpitTokens.InstrumentGrey
                                )
                                if (quickConnectChallenge == null) {
                                    Button(
                                        onClick = {
                                            val normalized = normalizeServerUrl(serverUrl)
                                            if (normalized.isBlank()) {
                                                errorMessage = "Please enter your Server URL"
                                                return@Button
                                            }
                                            serverUrl = normalized
                                            isLoading = true
                                            errorMessage = null
                                            statusMessage = "Requesting QuickConnect code..."
                                            scope.launch {
                                                val res = jellyfinProvider.initiateQuickConnect(
                                                    baseUrl = normalized,
                                                    deviceId = phoneDeviceId,
                                                    deviceName = "OpenPlayer Mobile"
                                                )
                                                isLoading = false
                                                res.fold(
                                                    onSuccess = { challenge ->
                                                        quickConnectChallenge = challenge
                                                        statusMessage = "Waiting for authorization from your Jellyfin web app / client..."
                                                    },
                                                    onFailure = { err ->
                                                        errorMessage = err.message ?: "Could not reach Jellyfin server"
                                                        statusMessage = null
                                                    }
                                                )
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !isLoading
                                    ) {
                                        Text("Generate 6-Digit Code", fontWeight = FontWeight.Bold)
                                    }
                                } else {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(CockpitTokens.MachinedGraphite, RoundedCornerShape(12.dp))
                                            .border(1.dp, CockpitTokens.SpecularHairline, RoundedCornerShape(12.dp))
                                            .padding(16.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Text("Enter this code in your Jellyfin App / Dashboard:", fontSize = 12.sp, color = CockpitTokens.InstrumentGrey)
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            quickConnectChallenge!!.code,
                                            style = CockpitTokens.TabularStyle,
                                            fontSize = 32.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = CockpitTokens.InstrumentAmber,
                                            letterSpacing = 4.sp
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        Text("Waiting for approval...", fontSize = 12.sp, color = CockpitTokens.SignalOrange)
                                    }
                                }
                            } else {
                                OutlinedTextField(
                                    value = username,
                                    onValueChange = { username = it; errorMessage = null },
                                    label = { Text("Username") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = password,
                                    onValueChange = { password = it; errorMessage = null },
                                    label = { Text("Password") },
                                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                    trailingIcon = {
                                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                            Icon(
                                                imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                contentDescription = if (passwordVisible) "Hide password" else "Show password"
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                                Button(
                                    onClick = {
                                        val normalized = normalizeServerUrl(serverUrl)
                                        if (normalized.isBlank() || username.isBlank()) {
                                            errorMessage = "Please enter Server URL and Username"
                                            return@Button
                                        }
                                        serverUrl = normalized
                                        isLoading = true
                                        errorMessage = null
                                        statusMessage = "Authenticating with Jellyfin..."
                                        scope.launch {
                                            val res = jellyfinProvider.authenticateByName(
                                                baseUrl = normalized,
                                                username = username,
                                                password = password,
                                                deviceId = phoneDeviceId,
                                                deviceName = "OpenPlayer Mobile"
                                            )
                                            res.fold(
                                                onSuccess = { config ->
                                                    statusMessage = "Syncing music library..."
                                                    OpenPlayerCatalogRepository.shared.syncWithServer(jellyfinProvider, config)
                                                    isLoading = false
                                                    onConnectSuccess(config)
                                                },
                                                onFailure = { err ->
                                                    isLoading = false
                                                    statusMessage = null
                                                    errorMessage = "Authentication failed: ${err.message}"
                                                }
                                            )
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !isLoading
                                ) {
                                    Text("Connect & Sync Library")
                                }
                            }
                        } else {
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it; errorMessage = null },
                                label = { Text("Navidrome Username") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it; errorMessage = null },
                                label = { Text("Password / Token") },
                                visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                trailingIcon = {
                                    IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                        Icon(
                                            imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                            contentDescription = if (passwordVisible) "Hide password" else "Show password"
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            Button(
                                onClick = {
                                    val normalized = normalizeServerUrl(serverUrl)
                                    if (normalized.isBlank() || username.isBlank()) {
                                        errorMessage = "Please enter Server URL and Username"
                                        return@Button
                                    }
                                    serverUrl = normalized
                                    isLoading = true
                                    errorMessage = null
                                    statusMessage = "Connecting to Navidrome..."
                                    scope.launch {
                                        val res = navidromeProvider.authenticateByName(
                                            baseUrl = normalized,
                                            username = username,
                                            password = password,
                                            deviceId = phoneDeviceId,
                                            deviceName = "OpenPlayer Mobile"
                                        )
                                        res.fold(
                                            onSuccess = { config ->
                                                statusMessage = "Syncing library..."
                                                OpenPlayerCatalogRepository.shared.syncWithServer(navidromeProvider, config)
                                                isLoading = false
                                                onConnectSuccess(config)
                                            },
                                            onFailure = { err ->
                                                isLoading = false
                                                statusMessage = null
                                                errorMessage = "Connection failed: ${err.message}"
                                            }
                                        )
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !isLoading
                            ) {
                                Text("Connect Navidrome & Sync")
                            }
                        }
                    }
                }
            }

            // Error Message Banner
            if (errorMessage != null) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFF450A0A)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text("Connection Error", fontWeight = FontWeight.Bold, color = Color(0xFFFCA5A5))
                            Text(errorMessage!!, fontSize = 13.sp, color = Color(0xFFFECACA))
                        }
                    }
                }
            }

            // Status Message
            if (statusMessage != null && errorMessage == null) {
                item {
                    val displayedStatus = if (isLoading && syncState.isSyncing && syncState.phase.isNotBlank()) {
                        syncState.phase
                    } else {
                        statusMessage!!
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.secondary
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(displayedStatus, color = MaterialTheme.colorScheme.secondary, fontSize = 13.sp)
                    }
                }
            }

            // Demo Mode & Privacy Policy Link
            item {
                Spacer(Modifier.height(16.dp))
                TextButton(onClick = onLoadDemo) {
                    Text("Explore with Sample Library (Demo Mode)", color = CockpitTokens.SignalOrange, fontSize = 14.sp)
                }
                TextButton(
                    onClick = {
                        onOpenExternalLink(
                            "Privacy Policy",
                            PRIVACY_POLICY_URL,
                            "Unable to open a web browser on this device. Scan this QR code with another device or copy the link to view the Privacy Policy:"
                        )
                    }
                ) {
                    Text("Privacy Policy", color = CockpitTokens.InstrumentGrey, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun JoinJamDialog(
    initialText: String = "",
    onDismiss: () -> Unit,
    onJoin: (String) -> Unit
) {
    var text by remember { mutableStateOf(initialText) }
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current

    LaunchedEffect(Unit) {
        if (text.isBlank()) {
            val clip = clipboardManager.getText()?.text?.trim()
            if (!clip.isNullOrBlank() && (clip.startsWith("openplayer://") || clip.startsWith("webgears://") || clip.startsWith("http") || clip.startsWith("{"))) {
                text = clip
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CockpitTokens.AnodizedCharcoal,
        titleContentColor = CockpitTokens.PhosphorWhite,
        textContentColor = CockpitTokens.InstrumentGrey,
        title = {
            Text("Join Jam", fontWeight = FontWeight.Bold, fontSize = 20.sp)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Scan the QR code displayed by a Jellyfin Jam host using your camera to join instantly, or paste the Jam Link below:",
                    fontSize = 13.sp,
                    color = CockpitTokens.InstrumentGrey
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Jam Link") },
                    placeholder = { Text("https://openplayer.org/jam#server=...") },
                    singleLine = false,
                    maxLines = 4,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = CockpitTokens.PhosphorWhite,
                        unfocusedTextColor = CockpitTokens.PhosphorWhite,
                        focusedBorderColor = CockpitTokens.SignalOrange,
                        unfocusedBorderColor = CockpitTokens.SpecularHairline,
                        focusedLabelColor = CockpitTokens.SignalOrange,
                        unfocusedLabelColor = CockpitTokens.InstrumentGrey
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        val clip = clipboardManager.getText()?.text
                        if (!clip.isNullOrBlank()) {
                            text = clip.trim()
                        }
                    },
                    shape = RoundedCornerShape(8.dp),
                    border = CockpitTokens.AmberBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Paste From Clipboard", color = CockpitTokens.InstrumentAmber, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onJoin(text.trim()) },
                enabled = text.isNotBlank(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CockpitTokens.SignalOrange,
                    contentColor = CockpitTokens.CarbonObsidian
                )
            ) {
                Text("Join Jam", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = CockpitTokens.InstrumentGrey)
            }
        }
    )
}

@Composable
private fun HostJamQrDialog(
    qrUri: String,
    guestCount: Int,
    onDismiss: () -> Unit
) {
    val guestStatusText = when (guestCount) {
        0 -> "No Guests Connected"
        1 -> "1 Guest Connected"
        else -> "$guestCount Guests Connected"
    }
    CockpitQrCodeDialog(
        title = "Host Party Jam",
        description = "Guests can scan this QR code or use the Jam Link to join. Only share with people you trust with your active Jellyfin session.",
        qrContent = qrUri,
        qrContentDescription = "Jam Host QR Code",
        copyButtonLabel = "Copy Jam Link",
        copiedButtonLabel = "Jam Link Copied to Clipboard!",
        statusText = guestStatusText,
        statusColor = if (guestCount > 0) CockpitTokens.SignalOrange else CockpitTokens.InstrumentGrey,
        onDismiss = onDismiss
    )
}

@Composable
private fun ExternalLinkQrDialog(
    title: String,
    url: String,
    description: String,
    onDismiss: () -> Unit
) {
    CockpitQrCodeDialog(
        title = title,
        description = description,
        qrContent = url,
        qrContentDescription = "$title QR Code",
        copyButtonLabel = "Copy Link",
        copiedButtonLabel = "Link Copied to Clipboard!",
        statusText = url,
        statusColor = CockpitTokens.InstrumentAmber,
        onDismiss = onDismiss
    )
}

@Composable
private fun CockpitQrCodeDialog(
    title: String,
    description: String,
    qrContent: String,
    qrContentDescription: String,
    copyButtonLabel: String,
    copiedButtonLabel: String,
    statusText: String? = null,
    statusColor: Color = CockpitTokens.InstrumentGrey,
    onDismiss: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2000)
            copied = false
        }
    }

    val qrBitmap = remember(qrContent) { generateQrCodeBitmap(qrContent, 512) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CockpitTokens.AnodizedCharcoal,
        titleContentColor = CockpitTokens.PhosphorWhite,
        textContentColor = CockpitTokens.InstrumentGrey,
        title = {
            Text(title, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    description,
                    fontSize = 13.sp,
                    color = CockpitTokens.InstrumentGrey,
                    modifier = Modifier.fillMaxWidth()
                )

                if (qrBitmap != null) {
                    Box(
                        modifier = Modifier
                            .background(Color.White, RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        Image(
                            bitmap = qrBitmap,
                            contentDescription = qrContentDescription,
                            modifier = Modifier.size(200.dp)
                        )
                    }
                }

                if (!statusText.isNullOrBlank()) {
                    Text(
                        text = statusText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor
                    )
                }

                Button(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(qrContent))
                        copied = true
                    },
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (copied) CockpitTokens.SignalOrange else CockpitTokens.MachinedGraphite,
                        contentColor = if (copied) CockpitTokens.CarbonObsidian else CockpitTokens.InstrumentAmber
                    ),
                    border = CockpitTokens.AmberBorder,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (copied) copiedButtonLabel else copyButtonLabel,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CockpitTokens.SignalOrange,
                    contentColor = CockpitTokens.CarbonObsidian
                )
            ) {
                Text("Done", fontWeight = FontWeight.Bold)
            }
        }
    )
}
