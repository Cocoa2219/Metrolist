import Shared
import SwiftUI

/// The playlist id of the liked songs (mirrors LIKED_SONGS_ID in Browse.kt); it has no artwork of its own.
let likedSongsID: String = "liked"

enum AppTab: Hashable {
    case home
    case library
    case search
    // Sidebar-only destinations on iPad.
    case playlists
    case artists
    case albums
    case songs
    case downloaded
    case history

    var libraryKind: LibraryKind? {
        switch self {
        case .playlists: return LibraryKind.playlists
        case .artists: return LibraryKind.artists
        case .albums: return LibraryKind.albums
        case .songs: return LibraryKind.songs
        case .downloaded: return LibraryKind.downloaded
        case .history: return LibraryKind.history
        case .home, .library, .search: return nil
        }
    }
}

enum Route: Hashable {
    case album(String)
    case artist(String)
    case playlist(String)
    /// A plain "see all" list of items that are already loaded.
    case items(title: String, items: [Item])
    case library(LibraryKind)
    case category(id: String, title: String)

    /// The page an item opens; nil for songs, which play instead.
    init?(_ item: Item) {
        if item.kind == ItemKind.album {
            self = .album(item.id)
        } else if item.kind == ItemKind.artist {
            self = .artist(item.id)
        } else if item.kind == ItemKind.playlist {
            self = .playlist(item.id)
        } else {
            return nil
        }
    }
}

enum NowPlayingPanel: Hashable {
    case artwork
    case lyrics
    case queue
}

/// App-wide UI state: the account, the sample-data switch, navigation and the sheets owned by the root.
@MainActor
@Observable
final class AppModel {
    var account: String?
    private(set) var sampleMode: Bool = BrowseKt.isSampleMode()

    var selectedTab: AppTab = .home
    /// One navigation path per tab.
    var paths: [AppTab: [Route]] = [:]

    var showNowPlaying: Bool = false
    var nowPlayingPanel: NowPlayingPanel = .artwork
    var showAccount: Bool = false
    /// Set to offer the "add to playlist" sheet for an item.
    var playlistPickerItem: Item?

    /// Changes whenever loaded content is stale (other account, other data source); use it as a view id.
    var reloadKey: String {
        (sampleMode ? "sample:" : "live:") + (account ?? "")
    }

    func setSampleMode(_ enabled: Bool) {
        guard enabled != sampleMode else { return }
        // Ids from one source mean nothing in the other.
        paths = [:]
        showNowPlaying = false
        BrowseKt.setSampleMode(enabled: enabled)
        sampleMode = enabled
    }

    /// Pushes a page on the current tab, closing Now Playing if it is up.
    func open(_ route: Route) {
        showNowPlaying = false
        showAccount = false
        var path: [Route] = paths[selectedTab] ?? []
        if path.last != route {
            path.append(route)
        }
        paths[selectedTab] = path
    }

    func openNowPlaying(_ panel: NowPlayingPanel) {
        nowPlayingPanel = panel
        showNowPlaying = true
    }
}

/// The Kotlin player state for SwiftUI. `state` changes twice a second while playing, so views that do
/// not show progress should read the narrower properties below, which only change when they differ.
@MainActor
@Observable
final class PlayerModel {
    private(set) var state: PlayerState = IosPlayer.shared.state.value
    private(set) var current: PlayerTrack?
    private(set) var isPlaying: Bool = false
    private(set) var isLoading: Bool = false
    private(set) var shuffle: Bool = false
    private(set) var repeatMode: RepeatMode = RepeatMode.off
    private(set) var autoplay: Bool = true
    private(set) var favouriteIds: Set<String> = []
    private(set) var hasTrack: Bool = false

    init() {
        apply(IosPlayer.shared.state.value)
        Task { [weak self] in
            for await state in IosPlayer.shared.state {
                self?.apply(state)
            }
        }
    }

    private func apply(_ new: PlayerState) {
        state = new
        let track: PlayerTrack? = new.current
        if track != current {
            current = track
            hasTrack = track != nil
        }
        if new.isPlaying != isPlaying {
            isPlaying = new.isPlaying
        }
        if new.isLoading != isLoading {
            isLoading = new.isLoading
        }
        if new.shuffle != shuffle {
            shuffle = new.shuffle
        }
        if new.repeatMode != repeatMode {
            repeatMode = new.repeatMode
        }
        if new.autoplay != autoplay {
            autoplay = new.autoplay
        }
        if new.favouriteIds != favouriteIds {
            favouriteIds = new.favouriteIds
        }
    }

    var currentID: String? { current?.id }

    /// 0...1
    var progress: Double {
        state.durationSeconds > 0 ? min(1, max(0, state.positionSeconds / state.durationSeconds)) : 0
    }

    func isFavourite(_ id: String) -> Bool {
        favouriteIds.contains(id)
    }

    func toggleFavourite(_ id: String) {
        IosPlayer.shared.toggleFavourite(id: id)
    }

    func togglePlayPause() {
        IosPlayer.shared.togglePlayPause()
    }

    func next() {
        IosPlayer.shared.next()
    }

    func previous() {
        IosPlayer.shared.previous()
    }

    func seek(to seconds: Double) {
        IosPlayer.shared.seek(seconds: seconds)
    }

    func toggleShuffle() {
        IosPlayer.shared.toggleShuffle()
    }

    /// Off, all, one.
    func cycleRepeatMode() {
        IosPlayer.shared.cycleRepeatMode()
    }

    func toggleAutoplay() {
        IosPlayer.shared.toggleAutoplay()
    }

    // Queue editing in terms of `state.upcoming` (offset 0 is the track after the current one).

    func jump(toUpcoming offset: Int) {
        IosPlayer.shared.jumpTo(index: state.index + 1 + Int32(offset))
    }

    func removeUpcoming(at offsets: IndexSet) {
        // Highest first, so earlier removals do not shift the later ones.
        for offset in offsets.sorted(by: >) {
            IosPlayer.shared.removeQueueItem(index: state.index + 1 + Int32(offset))
        }
    }

    /// Takes the arguments of `onMove`.
    func moveUpcoming(fromOffsets source: IndexSet, toOffset destination: Int) {
        guard let from: Int = source.first else { return }
        let to: Int = destination > from ? destination - 1 : destination
        let base: Int32 = state.index + 1
        IosPlayer.shared.moveQueueItem(from: base + Int32(from), to: base + Int32(to))
    }

    func clearUpcoming() {
        IosPlayer.shared.clearUpcoming()
    }
}

/// Playing and queueing browse items.
@MainActor
enum ItemActions {
    /// Plays the song at `index` of `items`, queueing the songs around it.
    static func play(_ items: [Item], at index: Int) {
        PlaybackKt.playItems(items: items, startIndex: Int32(index))
    }

    /// Plays a song within the songs shown around it.
    static func play(_ item: Item, among siblings: [Item]) {
        let index: Int = siblings.firstIndex(of: item) ?? 0
        if siblings.isEmpty {
            play([item], at: 0)
        } else {
            play(siblings, at: index)
        }
    }

    /// Play and Shuffle buttons: all songs from the start, or shuffled from a random one.
    static func play(_ items: [Item], shuffled: Bool) {
        guard !items.isEmpty else { return }
        if IosPlayer.shared.state.value.shuffle != shuffled {
            IosPlayer.shared.toggleShuffle()
        }
        play(items, at: shuffled ? Int.random(in: 0..<items.count) : 0)
    }

    /// Plays whatever the item stands for: the song, or the songs of an album, playlist or artist.
    static func playAll(of item: Item, shuffled: Bool) {
        Task {
            let songs: [Item] = (try? await BrowseKt.tracksOf(item: item)) ?? []
            play(songs, shuffled: shuffled)
        }
    }

    static func playNext(_ item: Item) {
        Task {
            let songs: [Item] = (try? await BrowseKt.tracksOf(item: item)) ?? []
            PlaybackKt.playItemsNext(items: songs)
        }
    }

    static func addToQueue(_ item: Item) {
        Task {
            let songs: [Item] = (try? await BrowseKt.tracksOf(item: item)) ?? []
            PlaybackKt.addItemsToQueue(items: songs)
        }
    }

    static func shareURL(for item: Item) -> URL? {
        if item.kind == ItemKind.song {
            return URL(string: "https://music.youtube.com/watch?v=" + item.id)
        } else if item.kind == ItemKind.artist {
            return URL(string: "https://music.youtube.com/channel/" + item.id)
        } else if item.kind == ItemKind.album {
            return URL(string: "https://music.youtube.com/browse/" + item.id)
        } else {
            return URL(string: "https://music.youtube.com/playlist?list=" + item.id)
        }
    }
}
