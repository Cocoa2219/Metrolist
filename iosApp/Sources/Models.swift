import Shared
import SwiftUI
import UIKit

/// The playlist id of the liked songs (mirrors LIKED_SONGS_ID in Browse.kt); it has no artwork of its own.
let likedSongsID: String = "liked"

enum AppTab: Hashable {
    case home
    case library
    case search
    // Sidebar destinations on iPad.
    case playlists
    case artists
    case albums
    case songs
    case downloaded
    case history
    case liked
    case podcasts
    case stats
    case charts
    case newReleases
    case moods
    case allPlaylists
    case playlist(String)

    /// The tabs of the Phone tab bar; they cannot be hidden or moved on iPad either.
    var isFixed: Bool {
        self == AppTab.home || self == AppTab.library || self == AppTab.search
    }

    var libraryKind: LibraryKind? {
        switch self {
        case .playlists, .allPlaylists: return LibraryKind.playlists
        case .artists: return LibraryKind.artists
        case .albums: return LibraryKind.albums
        case .songs: return LibraryKind.songs
        case .downloaded: return LibraryKind.downloaded
        case .history: return LibraryKind.history
        default: return nil
        }
    }

    /// The page that stands for this tab when it is pushed on the Library tab instead.
    var route: Route? {
        if let kind: LibraryKind = libraryKind {
            return Route.library(kind)
        }
        switch self {
        case .liked: return Route.playlist(likedSongsID)
        case .playlist(let id): return Route.playlist(id)
        default: return nil
        }
    }

    var titleKey: LocalizedStringKey {
        switch self {
        case .home: return "home"
        case .library: return "filter_library"
        case .search: return "search"
        case .playlists, .playlist: return "playlists"
        case .artists: return "artists"
        case .albums: return "albums"
        case .songs: return "songs"
        case .downloaded: return "filter_downloaded"
        case .history: return "history"
        case .liked: return "liked_songs"
        case .podcasts: return "filter_podcasts"
        case .stats: return "stats"
        case .charts: return "charts"
        case .newReleases: return "new_release_albums"
        case .moods: return "mood_and_genres"
        case .allPlaylists: return "all_playlists"
        }
    }

    var symbol: String {
        switch self {
        case .home: return "house.fill"
        case .library: return "square.stack.fill"
        case .search: return "magnifyingglass"
        case .playlists, .playlist: return "music.note.list"
        case .artists: return "music.microphone"
        case .albums: return "square.stack"
        case .songs: return "music.note"
        case .downloaded: return "arrow.down.circle"
        case .history: return "clock"
        case .liked: return "heart"
        case .podcasts: return "mic"
        case .stats: return "chart.bar"
        case .charts: return "chart.line.uptrend.xyaxis"
        case .newReleases: return "sparkles"
        case .moods: return "theatermasks"
        case .allPlaylists: return "square.grid.2x2"
        }
    }

    /// Persisted with the sidebar customization: renaming a case resets what the user arranged.
    var customizationID: String {
        if case .playlist(let id) = self {
            return "playlist." + id
        }
        return "tab." + String(describing: self)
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

/// A library playlist as a sidebar tab.
struct SidebarPlaylist: Identifiable, Equatable {
    let id: String
    let title: String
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
    /// Whether the iPad shell (sidebar or top tab bar) is up rather than the Phone tab bar.
    private(set) var padLayout: Bool = UIDevice.current.userInterfaceIdiom == .pad
    /// The library playlists listed in the sidebar.
    private(set) var sidebarPlaylists: [SidebarPlaylist] = []

    var showNowPlaying: Bool = false
    /// Where the mini player's artwork is on screen (global), for the cover's flight to Now Playing.
    var miniArtworkFrame: CGRect = CGRect.zero
    /// The mini player's long-press card is showing.
    var miniPlayerLifted: Bool = false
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

    /// Phone has only the fixed tabs, so a sidebar destination moves onto the Library tab's stack.
    func setPadLayout(_ pad: Bool) {
        if pad != padLayout {
            padLayout = pad
        }
        let tab: AppTab = selectedTab
        guard !pad, !tab.isFixed else { return }
        var path: [Route] = paths[tab] ?? []
        if let route: Route = tab.route {
            path.insert(route, at: 0)
        }
        paths[tab] = nil
        paths[AppTab.library] = path
        selectedTab = AppTab.library
    }

    func reloadPlaylists() async {
        guard let items: [Item] = try? await BrowseKt.libraryItems(kind: LibraryKind.playlists) else { return }
        let fresh: [SidebarPlaylist] = items.map { (item: Item) -> SidebarPlaylist in
            SidebarPlaylist(id: item.id, title: item.title)
        }
        if fresh != sidebarPlaylists {
            sidebarPlaylists = fresh
        }
        // The tab of a playlist that no longer exists is gone with it.
        if case .playlist(let id) = selectedTab, !fresh.contains(where: { (playlist: SidebarPlaylist) -> Bool in playlist.id == id }) {
            selectedTab = padLayout ? AppTab.allPlaylists : AppTab.library
        }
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
        withAnimation(.spring(duration: 0.5, bounce: 0.15)) {
            showNowPlaying = true
        }
    }

    func closeNowPlaying() {
        withAnimation(.spring(duration: 0.45, bounce: 0.1)) {
            showNowPlaying = false
        }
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
    /// Whether a skip forward / back has a track to go to.
    private(set) var hasNext: Bool = false
    private(set) var hasPrevious: Bool = false
    /// The tracks a skip forward / back goes to, for the mini player's pager.
    private(set) var nextTrack: PlayerTrack?
    private(set) var previousTrack: PlayerTrack?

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
        let next: Bool = track != nil && (
            Int(new.index) + 1 < new.queue.count
                || new.repeatMode != RepeatMode.off
                || (new.autoplay && !new.autoplayQueue.isEmpty)
        )
        if next != hasNext {
            hasNext = next
        }
        let previous: Bool = new.index > 0
        if previous != hasPrevious {
            hasPrevious = previous
        }
        let index: Int = Int(new.index)
        var upcoming: PlayerTrack?
        if track != nil {
            if index + 1 < new.queue.count {
                upcoming = new.queue[index + 1]
            } else if new.repeatMode != RepeatMode.off {
                upcoming = new.queue.first
            } else if new.autoplay {
                upcoming = new.autoplayQueue.first
            }
        }
        if upcoming != nextTrack {
            nextTrack = upcoming
        }
        let before: PlayerTrack? = index > 0 && index - 1 < new.queue.count ? new.queue[index - 1] : nil
        if before != previousTrack {
            previousTrack = before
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

    /// The track before the current one, where `previous()` may only restart the current one.
    func skipToPrevious() {
        if hasPrevious {
            IosPlayer.shared.jumpTo(index: state.index - 1)
        }
    }

    /// Stops playback and empties the queue.
    func stop() {
        IosPlayer.shared.stop()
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
