package org.openplayer.ui.mobile

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Encapsulates the complete mobile back-stack navigation state and transitions.
 * Ensures that the system back button / back gesture pops views in predictable order:
 * 1. Queue sheet modal
 * 2. Full-screen Now Playing modal
 * 3. Search drill-down detail, then Search overlay
 * 4. Library drill-down detail (Album, Artist, Playlist, Genre)
 * 5. Home drill-down detail stack (e.g., Recently Played list -> Album -> Back to Recently Played -> Home)
 * 6. Tab navigation history (returns to previous tab until Home)
 * 7. Root Home tab: allows the system back action to close the app
 */
class MobileNavigationState {
    var currentTab by mutableStateOf(MobileNavTab.HOME)
    var showNowPlayingFull by mutableStateOf(false)
    var showQueueSheet by mutableStateOf(false)
    var showSearch by mutableStateOf(false)
    var searchDetail by mutableStateOf<LibraryViewDetail>(LibraryViewDetail.None)
    var libraryDetail by mutableStateOf<LibraryViewDetail>(LibraryViewDetail.None)
    var homeDetail by mutableStateOf<LibraryViewDetail>(LibraryViewDetail.None)
    private val homeDetailBackStack = mutableStateListOf<LibraryViewDetail>()
    val tabBackStack = mutableStateListOf<MobileNavTab>()

    val canGoBack: Boolean
        get() = showQueueSheet ||
            showNowPlayingFull ||
            showSearch ||
            searchDetail !is LibraryViewDetail.None ||
            (currentTab == MobileNavTab.LIBRARY && libraryDetail !is LibraryViewDetail.None) ||
            (currentTab == MobileNavTab.HOME && homeDetail !is LibraryViewDetail.None) ||
            tabBackStack.isNotEmpty()

    fun pushHomeDetail(detail: LibraryViewDetail) {
        if (homeDetail !is LibraryViewDetail.None) {
            homeDetailBackStack.add(homeDetail)
        }
        homeDetail = detail
    }

    fun clearHomeDetail() {
        homeDetailBackStack.clear()
        homeDetail = LibraryViewDetail.None
    }

    fun openSearch() {
        showSearch = true
    }

    fun closeSearch() {
        searchDetail = LibraryViewDetail.None
        showSearch = false
    }

    fun handleBack(): Boolean {
        if (showQueueSheet) {
            showQueueSheet = false
            return true
        }
        if (showNowPlayingFull) {
            showNowPlayingFull = false
            return true
        }
        if (showSearch && searchDetail !is LibraryViewDetail.None) {
            searchDetail = LibraryViewDetail.None
            return true
        }
        if (showSearch) {
            showSearch = false
            return true
        }
        if (currentTab == MobileNavTab.LIBRARY && libraryDetail !is LibraryViewDetail.None) {
            libraryDetail = LibraryViewDetail.None
            return true
        }
        if (currentTab == MobileNavTab.HOME && homeDetail !is LibraryViewDetail.None) {
            homeDetail = homeDetailBackStack.removeLastOrNull() ?: LibraryViewDetail.None
            return true
        }
        if (tabBackStack.isNotEmpty()) {
            val previousTab = tabBackStack.removeLastOrNull() ?: MobileNavTab.HOME
            currentTab = previousTab
            return true
        }
        return false
    }

    fun switchTab(tab: MobileNavTab, onReselectTab: (() -> Unit)? = null) {
        if (showSearch) {
            val wasSameTab = currentTab == tab
            closeSearch()
            if (wasSameTab) {
                return
            }
        }
        if (currentTab == tab) {
            if (tab == MobileNavTab.LIBRARY && libraryDetail !is LibraryViewDetail.None) {
                libraryDetail = LibraryViewDetail.None
            } else if (tab == MobileNavTab.HOME && homeDetail !is LibraryViewDetail.None) {
                clearHomeDetail()
            } else {
                onReselectTab?.invoke()
            }
            return
        }
        if (tab == MobileNavTab.HOME) {
            tabBackStack.clear()
        } else {
            tabBackStack.remove(currentTab)
            tabBackStack.remove(tab)
            tabBackStack.add(currentTab)
        }
        currentTab = tab
        if (tab == MobileNavTab.LIBRARY) {
            libraryDetail = LibraryViewDetail.None
        }
    }

    fun reset() {
        tabBackStack.clear()
        homeDetailBackStack.clear()
        currentTab = MobileNavTab.HOME
        homeDetail = LibraryViewDetail.None
        libraryDetail = LibraryViewDetail.None
        searchDetail = LibraryViewDetail.None
        showSearch = false
        showNowPlayingFull = false
        showQueueSheet = false
    }
}
