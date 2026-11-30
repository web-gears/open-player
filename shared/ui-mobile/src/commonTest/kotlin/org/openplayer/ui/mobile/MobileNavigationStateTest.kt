package org.openplayer.ui.mobile

import org.openplayer.core.model.Album
import org.openplayer.core.model.Artist
import org.openplayer.core.model.Playlist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MobileNavigationStateTest {

    @Test
    fun testInitialStateCannotGoBack() {
        val nav = MobileNavigationState()
        assertEquals(MobileNavTab.HOME, nav.currentTab)
        assertFalse(nav.canGoBack)
        assertFalse(nav.handleBack())
    }

    @Test
    fun testTabSwitchingAndBackNavigation() {
        val nav = MobileNavigationState()

        // Home -> Library
        nav.switchTab(MobileNavTab.LIBRARY)
        assertEquals(MobileNavTab.LIBRARY, nav.currentTab)
        assertTrue(nav.canGoBack)

        // Library -> Settings
        nav.switchTab(MobileNavTab.SETTINGS)
        assertEquals(MobileNavTab.SETTINGS, nav.currentTab)
        assertTrue(nav.canGoBack)

        // Back from Settings -> Library
        assertTrue(nav.handleBack())
        assertEquals(MobileNavTab.LIBRARY, nav.currentTab)
        assertTrue(nav.canGoBack)

        // Back from Library -> Home
        assertTrue(nav.handleBack())
        assertEquals(MobileNavTab.HOME, nav.currentTab)
        assertFalse(nav.canGoBack)

        // Back from Home -> exits app (returns false)
        assertFalse(nav.handleBack())
        assertEquals(MobileNavTab.HOME, nav.currentTab)
    }

    @Test
    fun testTappingHomeTabClearsBackStack() {
        val nav = MobileNavigationState()

        nav.switchTab(MobileNavTab.LIBRARY)
        nav.switchTab(MobileNavTab.SETTINGS)
        assertEquals(MobileNavTab.SETTINGS, nav.currentTab)

        // Tapping Home directly resets backstack
        nav.switchTab(MobileNavTab.HOME)
        assertEquals(MobileNavTab.HOME, nav.currentTab)
        assertFalse(nav.canGoBack)
        assertFalse(nav.handleBack())
    }

    @Test
    fun testLibraryDetailBackNavigation() {
        val nav = MobileNavigationState()
        val dummyAlbum = Album(id = "alb-1", serverId = "srv-1", title = "Test Album", artistName = "Test Artist")

        // Switch to Library tab
        nav.switchTab(MobileNavTab.LIBRARY)
        assertEquals(MobileNavTab.LIBRARY, nav.currentTab)

        // Drill down into Album
        nav.libraryDetail = LibraryViewDetail.AlbumDetail(dummyAlbum)
        assertTrue(nav.canGoBack)

        // Press back: should dismiss Album detail, staying on Library tab
        assertTrue(nav.handleBack())
        assertEquals(LibraryViewDetail.None, nav.libraryDetail)
        assertEquals(MobileNavTab.LIBRARY, nav.currentTab)
        assertTrue(nav.canGoBack) // Can still go back to Home

        // Press back: should return to Home tab
        assertTrue(nav.handleBack())
        assertEquals(MobileNavTab.HOME, nav.currentTab)
        assertFalse(nav.canGoBack)
    }

    @Test
    fun testHomeDetailBackNavigation() {
        val nav = MobileNavigationState()
        val dummyPlaylist = Playlist(id = "pl-1", serverId = "srv-1", name = "Test Playlist")

        // On Home, drill down into Playlist
        nav.homeDetail = LibraryViewDetail.PlaylistDetail(dummyPlaylist)
        assertTrue(nav.canGoBack)

        // Press back: should dismiss Playlist detail, staying on Home
        assertTrue(nav.handleBack())
        assertEquals(LibraryViewDetail.None, nav.homeDetail)
        assertEquals(MobileNavTab.HOME, nav.currentTab)
        assertFalse(nav.canGoBack)
    }

    @Test
    fun testModalOverlaysTakePriorityOverTabsAndDetails() {
        val nav = MobileNavigationState()
        val dummyArtist = Artist(id = "art-1", serverId = "srv-1", name = "Test Artist")

        nav.switchTab(MobileNavTab.LIBRARY)
        nav.libraryDetail = LibraryViewDetail.ArtistDetail(dummyArtist)
        nav.showNowPlayingFull = true
        nav.showQueueSheet = true

        // 1. Back should close Queue sheet first
        assertTrue(nav.handleBack())
        assertFalse(nav.showQueueSheet)
        assertTrue(nav.showNowPlayingFull)
        assertEquals(LibraryViewDetail.ArtistDetail(dummyArtist), nav.libraryDetail)

        // 2. Back should close Now Playing full screen next
        assertTrue(nav.handleBack())
        assertFalse(nav.showNowPlayingFull)
        assertEquals(LibraryViewDetail.ArtistDetail(dummyArtist), nav.libraryDetail)

        // 3. Back should close Artist detail next
        assertTrue(nav.handleBack())
        assertEquals(LibraryViewDetail.None, nav.libraryDetail)
        assertEquals(MobileNavTab.LIBRARY, nav.currentTab)

        // 4. Back should return to Home tab
        assertTrue(nav.handleBack())
        assertEquals(MobileNavTab.HOME, nav.currentTab)

        // 5. Back on Home root cannot go back
        assertFalse(nav.canGoBack)
        assertFalse(nav.handleBack())
    }

    @Test
    fun testResetClearsEverything() {
        val nav = MobileNavigationState()
        nav.switchTab(MobileNavTab.SETTINGS)
        nav.showNowPlayingFull = true
        nav.showQueueSheet = true

        nav.reset()
        assertEquals(MobileNavTab.HOME, nav.currentTab)
        assertEquals(LibraryViewDetail.None, nav.homeDetail)
        assertEquals(LibraryViewDetail.None, nav.libraryDetail)
        assertEquals(LibraryViewDetail.None, nav.searchDetail)
        assertFalse(nav.showSearch)
        assertFalse(nav.showNowPlayingFull)
        assertFalse(nav.showQueueSheet)
        assertFalse(nav.canGoBack)
    }

    @Test
    fun testRecentlyPlayedNestedBackNavigation() {
        val nav = MobileNavigationState()
        val dummyAlbum = Album(id = "alb-1", serverId = "srv-1", title = "Test Album", artistName = "Test Artist")

        nav.pushHomeDetail(LibraryViewDetail.RecentlyPlayedList)
        assertEquals(LibraryViewDetail.RecentlyPlayedList, nav.homeDetail)
        assertTrue(nav.canGoBack)

        nav.pushHomeDetail(LibraryViewDetail.AlbumDetail(dummyAlbum))
        assertEquals(LibraryViewDetail.AlbumDetail(dummyAlbum), nav.homeDetail)
        assertTrue(nav.canGoBack)

        // Back from Album -> RecentlyPlayedList
        assertTrue(nav.handleBack())
        assertEquals(LibraryViewDetail.RecentlyPlayedList, nav.homeDetail)
        assertTrue(nav.canGoBack)

        // Back from RecentlyPlayedList -> Home root
        assertTrue(nav.handleBack())
        assertEquals(LibraryViewDetail.None, nav.homeDetail)
        assertFalse(nav.canGoBack)
    }

    @Test
    fun testSearchAndSearchDetailBackNavigation() {
        val nav = MobileNavigationState()
        val dummyAlbum = Album(id = "alb-2", serverId = "srv-1", title = "Discovery", artistName = "Daft Punk")

        nav.openSearch()
        assertTrue(nav.showSearch)
        assertTrue(nav.canGoBack)

        nav.searchDetail = LibraryViewDetail.AlbumDetail(dummyAlbum)
        assertTrue(nav.handleBack())
        assertEquals(LibraryViewDetail.None, nav.searchDetail)
        assertTrue(nav.showSearch)

        assertTrue(nav.handleBack())
        assertFalse(nav.showSearch)
        assertFalse(nav.canGoBack)

        // Switching to the same tab while in search closes search and reveals the tab
        nav.openSearch()
        nav.searchDetail = LibraryViewDetail.AlbumDetail(dummyAlbum)
        nav.switchTab(MobileNavTab.HOME)
        assertFalse(nav.showSearch)
        assertEquals(LibraryViewDetail.None, nav.searchDetail)
        assertEquals(MobileNavTab.HOME, nav.currentTab)

        // Reset clears search and home detail backstack
        nav.pushHomeDetail(LibraryViewDetail.RecentlyPlayedList)
        nav.pushHomeDetail(LibraryViewDetail.AlbumDetail(dummyAlbum))
        nav.openSearch()
        nav.reset()
        assertFalse(nav.showSearch)
        assertEquals(LibraryViewDetail.None, nav.homeDetail)
        assertFalse(nav.canGoBack)
    }

    @Test
    fun testLibrarySubCategoryDefaultsToPlaylistsFirst() {
        assertEquals(
            listOf(
                LibrarySubCategory.PLAYLISTS,
                LibrarySubCategory.ARTISTS,
                LibrarySubCategory.ALBUMS,
                LibrarySubCategory.GENRES
            ),
            LibrarySubCategory.entries
        )
        assertEquals(LibrarySubCategory.PLAYLISTS, DEFAULT_LIBRARY_SUBCATEGORY)
    }
}
