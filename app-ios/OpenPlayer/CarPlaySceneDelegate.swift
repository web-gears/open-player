import CarPlay
import Foundation
import shared

/**
 * Apple CarPlay integration exposing OpenPlayer's car-safe templates:
 * 1. Home / Quick Mixes (Full Library Shuffle, Favorites Shuffle, Active Party Jam)
 * 2. Shuffles (By Genre, By Decade)
 * 3. Library (Playlists, Artists, Albums)
 */
class CarPlaySceneDelegate: UIResponder, CPTemplateApplicationSceneDelegate {
    var interfaceController: CPInterfaceController?

    func templateApplicationScene(
        _ templateApplicationScene: CPTemplateApplicationScene,
        didConnect interfaceController: CPInterfaceController
    ) {
        self.interfaceController = interfaceController
        MainViewControllerKt.setupOpenPlayerIos()
        IosSyncScheduler.shared.triggerForegroundSyncIfDue()

        let catalog = OpenPlayerCatalogRepository.companion.shared
        let queue = PlaybackQueueController.companion.shared

        let fullShuffleItem = CPListItem(text: "Full Library Shuffle", detailText: "Shuffle every song in your library")
        fullShuffleItem.handler = { _, completion in
            let tracks = catalog.getTracks(offlineOnly: false)
            if !tracks.isEmpty {
                queue.playTrackList(
                    tracks: tracks,
                    startIndex: nil,
                    startShuffled: true,
                    sourceType: QueueSourceType.custom,
                    sourceTitle: "Full Library Shuffle",
                    addedByUserId: nil,
                    addedByUserName: nil
                )
            }
            completion()
        }

        let favoritesShuffleItem = CPListItem(text: "Favorites Shuffle", detailText: "Shuffle starred & favorite tracks")
        favoritesShuffleItem.handler = { _, completion in
            let tracks = catalog.getTracks(offlineOnly: false).filter { $0.isFavorite }
            if !tracks.isEmpty {
                queue.playTrackList(
                    tracks: tracks,
                    startIndex: nil,
                    startShuffled: true,
                    sourceType: QueueSourceType.custom,
                    sourceTitle: "Favorites Shuffle",
                    addedByUserId: nil,
                    addedByUserName: nil
                )
            }
            completion()
        }

        let partyJamItem = CPListItem(text: "Car Party Jam", detailText: "Synchronized passenger queue")

        let mixesTab = CPListTemplate(
            title: "Home",
            sections: [
                CPListSection(items: [fullShuffleItem, favoritesShuffleItem, partyJamItem])
            ]
        )

        let genreItem = CPListItem(text: "Genre Shuffle", detailText: "Browse & shuffle by genre")
        let decadeItem = CPListItem(text: "Decade Shuffle", detailText: "1970s, 1980s, 1990s, 2000s, 2010s, 2020s")

        let shufflesTab = CPListTemplate(
            title: "Shuffles",
            sections: [
                CPListSection(items: [genreItem, decadeItem])
            ]
        )

        let playlistsItem = CPListItem(text: "Playlists", detailText: "Synced Jellyfin & Navidrome playlists")
        let artistsItem = CPListItem(text: "Artists", detailText: "Play Best Of or Shuffle Artist")
        let albumsItem = CPListItem(text: "Albums", detailText: "Full albums")

        let libraryTab = CPListTemplate(
            title: "Library",
            sections: [
                CPListSection(items: [playlistsItem, artistsItem, albumsItem])
            ]
        )

        let tabBar = CPTabBarTemplate(templates: [mixesTab, shufflesTab, libraryTab])
        interfaceController.setRootTemplate(tabBar, animated: true, completion: nil)
    }

    func templateApplicationScene(
        _ templateApplicationScene: CPTemplateApplicationScene,
        didDisconnect interfaceController: CPInterfaceController
    ) {
        self.interfaceController = nil
    }
}
