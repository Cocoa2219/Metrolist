import Shared
import SwiftUI
import UIKit

/// The playlist id of the liked songs (mirrors LIKED_SONGS_ID in Browse.kt); it has no artwork of its own.
let likedSongsID: String = "liked"
/// The playlist id of the downloaded songs (mirrors DOWNLOADED_SONGS_ID in Library.kt).
let downloadedSongsID: String = "downloaded"
/// The playlist ids of the cached songs and of My Top (mirror CACHED_SONGS_ID and TOP_SONGS_ID in Library.kt).
let cachedSongsID: String = "cached"
let topSongsID: String = "top"

/// The playlists the app makes itself: never saved, liked, shared, edited or deleted.
func isBuiltInPlaylist(_ id: String) -> Bool {
    LibraryKt.isAutoPlaylist(id: id)
}

/// The symbol of the icon tile that stands in for a built-in playlist without artwork; nil for anything else.
/// YouTube Music's own Liked Music playlist also gets the Liked tile in place of its cover.
func builtInTileSymbol(id: String, thumbnail: String?) -> String? {
    if id == "LM" || id == "VLLM" { return "star.fill" }
    guard thumbnail == nil else { return nil }
    switch id {
    case likedSongsID: return "star.fill"
    case downloadedSongsID: return "arrow.down"
    case cachedSongsID: return "externaldrive"
    case topSongsID: return "chart.line.uptrend.xyaxis"
    default: return nil
    }
}

extension Item {
    /// Whether the title, artists or album contain `text`, for the search inside a list.
    func matches(_ text: String) -> Bool {
        [title, subtitle, artist, album].contains { (field: String?) -> Bool in
            field?.localizedCaseInsensitiveContains(text) == true
        }
    }

    /// A video whose artwork is its 16:9 frame (as PlayerTrack.hasVideoFrame); uploads keep a square cover.
    var hasVideoFrame: Bool { isVideo && thumbnail?.contains("ytimg.com/vi") == true }
}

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
        // The tab shows the playlist page, not the library list of that kind.
        if self == AppTab.downloaded {
            return Route.playlist(downloadedSongsID)
        }
        if let kind: LibraryKind = libraryKind {
            return Route.library(kind)
        }
        switch self {
        case .liked: return Route.playlist(likedSongsID)
        case .playlist(let id): return Route.playlist(id)
        case .podcasts: return Route.podcasts
        default: return nil
        }
    }

    var titleKey: LocalizedStringKey { LocalizedStringKey(titleName) }

    /// The string-catalog key of the tab's name.
    var titleName: String {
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
        case .newReleases: return "new_releases"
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
    /// A "see all" list: the items already loaded, replaced by the full list behind `more` (a
    /// `Shelf.moreEndpoint`) when there is one.
    case items(title: String, items: [Item], more: String? = nil)
    case library(LibraryKind)
    case category(id: String, title: String)
    case recognition
    case podcasts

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
    let thumbnail: String?
    let isEditable: Bool
}

enum NowPlayingPanel: String, Hashable {
    case artwork
    case lyrics
    case queue
}

/// The Listen Together room, as the shared manager reports it.
@MainActor
@Observable
final class ListenTogetherModel {
    static let shared: ListenTogetherModel = ListenTogetherModel()

    /// Nil until the first report.
    private(set) var state: ListenTogetherUiState?

    /// A guest follows the host: what plays and the queue are the host's to change.
    var isGuest: Bool {
        state?.isGuest == true
    }

    /// The people connected to the room, this device included; nil outside a room.
    var listenerCount: Int? {
        guard let state: ListenTogetherUiState = state, state.roomCode != nil else { return nil }
        return state.users.filter { (user: RoomUser) -> Bool in user.isConnected }.count
    }

    /// Asks the host to queue `item`; a guest's pick of a song ends here instead of playing.
    func suggest(_ item: Item) {
        ListenTogetherKt.suggestTrack(item: item)
        NoticeCenter.shared.show(String(localized: "listen_together_suggestion_sent"), symbol: "person.2")
    }

    /// Returns only when cancelled.
    func observe() async {
        for await next in ListenTogetherKt.listenTogetherState() {
            state = next
        }
    }

    /// Shows the host's volume changes to a guest; returns only when cancelled.
    func observeHostVolume() async {
        for await text in ListenTogetherKt.hostVolumeNotices() {
            NoticeCenter.shared.show(text, symbol: "speaker.wave.2")
        }
    }
}

/// The settings, stored in the shared preferences under the keys Android uses and kept current for SwiftUI.
@MainActor
@Observable
final class AppSettings {
    static let shared: AppSettings = AppSettings()

    private var snapshot: SettingsSnapshot = SettingsKt.currentSettings()

    /// Follows changes made outside the settings pages; returns only when cancelled.
    func observe() async {
        for await next in SettingsKt.settingsSnapshots() {
            snapshot = next
        }
    }

    func isOn(_ setting: BoolSetting) -> Bool {
        snapshot.isOn(setting: setting)
    }

    func text(_ setting: TextSetting) -> String {
        snapshot.text(setting: setting)
    }

    func int(_ setting: IntSetting) -> Int {
        Int(snapshot.number(setting: setting))
    }

    func float(_ setting: FloatSetting) -> Float {
        snapshot.decimal(setting: setting)
    }

    // A setter has taken effect in Kotlin when it returns, so the new snapshot is read straight back.

    func set(_ setting: BoolSetting, to value: Bool) {
        SettingsKt.setBool(setting: setting, value: value)
        snapshot = SettingsKt.currentSettings()
    }

    func set(_ setting: TextSetting, to value: String) {
        SettingsKt.setText(setting: setting, value: value)
        snapshot = SettingsKt.currentSettings()
    }

    func set(_ setting: IntSetting, to value: Int) {
        SettingsKt.setInt(setting: setting, value: Int32(value))
        snapshot = SettingsKt.currentSettings()
    }

    func set(_ setting: FloatSetting, to value: Float) {
        SettingsKt.setFloat(setting: setting, value: value)
        snapshot = SettingsKt.currentSettings()
    }

    func binding(_ setting: BoolSetting) -> Binding<Bool> {
        Binding<Bool>(
            get: { self.isOn(setting) },
            set: { (value: Bool) in self.set(setting, to: value) }
        )
    }

    func binding(_ setting: TextSetting) -> Binding<String> {
        Binding<String>(
            get: { self.text(setting) },
            set: { (value: String) in self.set(setting, to: value) }
        )
    }

    func binding(_ setting: IntSetting) -> Binding<Int> {
        Binding<Int>(
            get: { self.int(setting) },
            set: { (value: Int) in self.set(setting, to: value) }
        )
    }

    /// The dark theme setting holds Android's DarkMode names: ON, OFF or AUTO.
    var colorScheme: ColorScheme? {
        let mode: String = text(TextSetting.darkMode)
        if mode == "ON" {
            return ColorScheme.dark
        }
        if mode == "OFF" {
            return ColorScheme.light
        }
        return nil
    }

    /// The narrowest a card of an adaptive grid may get; the setting holds Android's GridItemSize names, BIG or SMALL.
    func gridMinimum(regular: Bool) -> CGFloat {
        if text(TextSetting.gridItemSize) == "SMALL" {
            return regular ? 120 : 104
        }
        return regular ? 170 : 150
    }
}

/// App-wide UI state: the account, navigation and the sheets owned by the root.
@MainActor
@Observable
final class AppModel {
    var account: String?
    /// The account's YouTube profile picture.
    private(set) var accountPhoto: String?

    /// Starts on the tab the settings name (Android's NavigationTab names).
    var selectedTab: AppTab = AppModel.defaultTab()
    /// One navigation path per tab.
    var paths: [AppTab: [Route]] = [:]
    let morph: MorphCoordinator = MorphCoordinator()
    let reveal: PageReveal = PageReveal()
    /// Whether the iPad shell (sidebar or top tab bar) is up rather than the Phone tab bar.
    private(set) var padLayout: Bool = UIDevice.current.userInterfaceIdiom == .pad
    /// The library playlists listed in the sidebar.
    private(set) var sidebarPlaylists: [SidebarPlaylist] = []
    /// The sidebar playlists' covers by thumbnail URL, ready to draw as tab icons.
    private(set) var sidebarCovers: [String: UIImage] = [:]
    /// The icon tile of a playlist without a cover.
    static let emptyPlaylistTile: UIImage? = sidebarTile("music.note.list")

    private static func sidebarTile(_ symbol: String) -> UIImage? {
        let side: CGFloat = AppModel.sidebarCoverSide
        let renderer: ImageRenderer<AnyView> = ImageRenderer(content: AnyView(LikedSongsArtwork(radius: 6, symbol: symbol).frame(width: side, height: side)))
        renderer.scale = 3
        return renderer.uiImage?.withRenderingMode(.alwaysOriginal)
    }
    /// A playlist to select as a sidebar tab once the library lists it (one that was just created).
    var playlistToSelect: String?
    var showNewPlaylist: Bool = false
    /// Set by the Search command; the search page focuses its field and clears it.
    var focusSearch: Bool = false
    /// A text field or view is being edited: Space then types rather than playing or pausing.
    private(set) var isEditingText: Bool = false

    /// Also set directly (a page opened from inside Now Playing): what follows from it is derived here.
    var showNowPlaying: Bool = false {
        didSet {
            if !showNowPlaying {
                nowPlayingOpened = false
            }
        }
    }
    /// Now Playing is open and at rest: its open animation has finished and no close has started.
    var nowPlayingOpened: Bool = false
    /// The cover is drawn by `NowPlayingSurface` between the mini player and Now Playing; both real ones are hidden.
    var nowPlayingFlight: Bool = false
    /// 1 while Now Playing's card keeps its foot on the window's: open, and through a close until its top lands.
    var nowPlayingFoot: CGFloat = 0
    /// Bumped by each open and close, so that a stale animation's completion is ignored.
    @ObservationIgnored private var nowPlayingOpenRun: Int = 0
    /// Read only by `NowPlayingSurface`.
    var nowPlayingStage: NowPlayingStage = NowPlayingStage()
    /// The phone and iPad mini player bars' global frames. Kept apart: on iOS 26.1 the phone bar stays built, out
    /// of sight, in the iPad layout. Read by `NowPlayingSurface` on its animation frames only, so not observed.
    @ObservationIgnored var phoneMiniPlayerFrame: CGRect = CGRect.zero
    @ObservationIgnored var padMiniPlayerFrame: CGRect = CGRect.zero
    /// The bar on screen, which Now Playing grows out of and shrinks into.
    var miniPlayerFrame: CGRect {
        padLayout ? padMiniPlayerFrame : phoneMiniPlayerFrame
    }
    /// Set by `observeNetwork`, which starts once the shared dependencies are up.
    private(set) var isOnline: Bool = true
    /// True while the mini player's pager is off its resting place.
    var miniPlayerSliding: Bool = false
    /// The mini player's long-press card is showing.
    var miniPlayerLifted: Bool = false
    /// Kept across closes and launches: the mini player reopens Now Playing on the lyrics or queue left showing.
    var nowPlayingPanel: NowPlayingPanel = NowPlayingPanel(rawValue: UserDefaults.standard.string(forKey: AppModel.nowPlayingPanelKey) ?? "") ?? .artwork {
        didSet {
            UserDefaults.standard.set(nowPlayingPanel.rawValue, forKey: AppModel.nowPlayingPanelKey)
        }
    }
    private static let nowPlayingPanelKey: String = "now_playing_panel"
    var showAccount: Bool = false
    /// The login sheet: shown by the account sheet while that is up, by the root otherwise.
    var showLogin: Bool = false
    /// The login sheet opens on the current session's channel chooser instead of Google sign-in.
    private(set) var loginSwitchesChannel: Bool = false
    /// Set to offer the "add to playlist" sheet for an item.
    var playlistPickerItem: Item?
    /// Set to open the lyrics share card from an item menu.
    var lyricsShare: LyricsShareRequest?
    /// Set to offer Edit details for a playlist of the user's own.
    var editingPlaylist: Item?
    /// A song opened from a link, offered in a small card to play or queue.
    var linkedSong: Item?
    /// A drop on a sidebar playlist that asks about duplicates or offers Retry.
    var playlistDrop: PlaylistDrop?
    /// Whether the sidebar is shown (beside the page on Wide, over it on Mid).
    var sidebarShown: Bool = false
    /// The trailing edge of the sidebar in the window, where the iPad mini player starts while it is shown.
    var sidebarTrailing: CGFloat = 0

    /// Moods and genres shared by Search and Explore, with the reloadKey they were loaded under.
    @ObservationIgnored private var browseCategoriesCache: (key: String, value: [BrowseCategory])?

    /// Loaded once per reloadKey; a failure or an empty result is not kept, so the next caller retries.
    func browseCategories() async throws -> [BrowseCategory] {
        let key: String = reloadKey
        if let cache = browseCategoriesCache, cache.key == key {
            return cache.value
        }
        let value: [BrowseCategory] = try await ExploreKt.browseCategories()
        if !value.isEmpty, key == reloadKey {
            browseCategoriesCache = (key, value)
        }
        return value
    }

    /// The last content of pages opened lately by kind and id, shown at once when one opens again; kept for one reloadKey.
    @ObservationIgnored private var pageCache: (key: String, pages: [String: Any], order: [String]) = ("", [:], [])

    func cachedPage(_ id: String) -> Any? {
        pageCache.key == reloadKey ? pageCache.pages[id] : nil
    }

    /// `key` is the reloadKey the page was loaded under: a page that arrives after an account switch is not kept.
    func cachePage(_ id: String, _ page: Any, under key: String) {
        guard key == reloadKey else { return }
        if pageCache.key != reloadKey {
            pageCache = (reloadKey, [:], [])
        }
        pageCache.order.removeAll { (each: String) -> Bool in each == id }
        pageCache.order.append(id)
        pageCache.pages[id] = page
        if pageCache.order.count > 30 {
            let oldest: String = pageCache.order.removeFirst()
            pageCache.pages[oldest] = nil
        }
    }

    func forgetPage(_ id: String) {
        pageCache.pages[id] = nil
        pageCache.order.removeAll { (each: String) -> Bool in each == id }
    }

    /// The Default open tab setting.
    private static func defaultTab() -> AppTab {
        let name: String = AppSettings.shared.text(TextSetting.defaultOpenTab)
        if name == "SEARCH" {
            return AppTab.search
        }
        if name == "LIBRARY" {
            return AppTab.library
        }
        return AppTab.home
    }

    /// Changes whenever loaded content is stale (other account, new session); use it as a view id.
    var reloadKey: String {
        (account ?? "") + ":" + String(sessionGeneration)
    }

    /// Bumped by every sign-in: signing in again as the same account still brings a new session.
    private(set) var sessionGeneration: Int = 0

    func signedIn(_ name: String) {
        account = name
        sessionGeneration += 1
    }

    func signIn(switchingChannel: Bool = false) {
        loginSwitchesChannel = switchingChannel
        showLogin = true
    }

    func signOut() async {
        try? await SessionKt.logout()
        accountPhoto = nil
        account = nil
    }

    /// Loads the profile picture; when YouTube no longer accepts the session the login sheet reopens. The
    /// stored session is kept, as the check is a guess from the shape of YouTube's reply.
    func refreshAccount() async {
        guard account != nil else {
            accountPhoto = nil
            return
        }
        guard let profile: AccountProfile = try? await SessionKt.accountProfile() else { return }
        if profile.expired {
            signIn()
        } else if let photo: String = profile.photo {
            accountPhoto = photo
        }
    }

    /// Only on a change: the tab placement and the sidebar's own row both report, on every layout of the row.
    func setSidebarShown(_ shown: Bool) {
        if sidebarShown != shown {
            sidebarShown = shown
        }
    }

    /// Phone has only the fixed tabs, so a sidebar destination moves onto the Library tab's stack.
    func setPadLayout(_ pad: Bool) {
        if pad != padLayout {
            endTransitions()
            padLayout = pad
        }
        let tab: AppTab = selectedTab
        guard !pad, !tab.isFixed else { return }
        // A page without a route of its own (Charts, Stats) cannot be carried over: Library keeps its own stack.
        if let route: Route = tab.route {
            paths[AppTab.library] = [route] + (paths[tab] ?? [])
        }
        paths[tab] = nil
        selectedTab = AppTab.library
    }

    /// Follows the network for the offline banner, offline search and reloads; returns only when cancelled.
    func observeNetwork() async {
        // The flow only signals the change; the value is read as a Swift Bool.
        for await _ in ScreenModelKt.networkStatus() {
            isOnline = ScreenModelKt.isOnline()
        }
    }

    /// Sets `isEditingText` on each `name`; returns only when cancelled.
    func followTextEditing(_ name: Notification.Name, editing: Bool) async {
        for await _ in NotificationCenter.default.notifications(named: name) {
            isEditingText = editing
        }
    }

    /// Selects a fixed tab from the keyboard, over whatever covers it.
    func select(_ tab: AppTab) {
        showAccount = false
        closeNowPlaying()
        selectedTab = tab
    }

    func showSearch() {
        paths[AppTab.search] = nil
        select(AppTab.search)
        focusSearch = true
    }

    /// Keeps the sidebar playlists in step with the library; returns only when cancelled.
    func observePlaylists() async {
        for await items in LibraryKt.libraryItems(kind: LibraryKind.playlists) {
            // The liked and downloaded songs have their tabs in the Library section; the other built-ins take no songs.
            let fresh: [SidebarPlaylist] = items
                .filter { (item: Item) -> Bool in !isBuiltInPlaylist(item.id) }
                .map { (item: Item) -> SidebarPlaylist in SidebarPlaylist(id: item.id, title: item.title, thumbnail: item.thumbnail, isEditable: item.isEditable) }
            if fresh != sidebarPlaylists {
                sidebarPlaylists = fresh
                for playlist: SidebarPlaylist in fresh {
                    if let thumbnail: String = playlist.thumbnail, sidebarCovers[thumbnail] == nil {
                        Task { await loadSidebarCover(thumbnail) }
                    }
                }
            }
            if let wanted: String = playlistToSelect, fresh.contains(where: { (playlist: SidebarPlaylist) -> Bool in playlist.id == wanted }) {
                playlistToSelect = nil
                selectedTab = AppTab.playlist(wanted)
            }
            // The tab of a playlist that no longer exists is gone with it.
            if case .playlist(let id) = selectedTab, !fresh.contains(where: { (playlist: SidebarPlaylist) -> Bool in playlist.id == id }) {
                selectedTab = padLayout ? AppTab.allPlaylists : AppTab.library
            }
        }
    }

    private static let sidebarCoverSide: CGFloat = 28

    /// Fetched as `ArtworkPalette.load` does, which also finds covers chosen on this device; a failed
    /// load leaves the playlist on its symbol.
    private func loadSidebarCover(_ thumbnail: String) async {
        let side: CGFloat = AppModel.sidebarCoverSide
        guard let small: String = BrowseKt.artworkUrl(url: thumbnail, pixels: Int32(side * 3)),
              let address: URL = URL(string: small),
              let response: (Data, URLResponse) = try? await URLSession.shared.data(from: address),
              let image: UIImage = UIImage(data: response.0) else { return }
        let bounds: CGRect = CGRect(x: 0, y: 0, width: side, height: side)
        let cover: UIImage = UIGraphicsImageRenderer(size: bounds.size).image { (_: UIGraphicsImageRendererContext) in
            UIBezierPath(roundedRect: bounds, cornerRadius: 6).addClip()
            // Video thumbnails are wide: fill the square from the centre rather than squash them.
            let scale: CGFloat = max(side / max(image.size.width, 1), side / max(image.size.height, 1))
            let width: CGFloat = image.size.width * scale
            let height: CGFloat = image.size.height * scale
            image.draw(in: CGRect(x: (side - width) / 2, y: (side - height) / 2, width: width, height: height))
        }
        sidebarCovers[thumbnail] = cover.withRenderingMode(.alwaysOriginal)
    }

    /// Ends page reveals and artwork flights within one frame.
    func endTransitions() {
        morph.finishNow()
        reveal.finishNow()
    }

    /// Pushes a page on the current tab, closing Now Playing if it is up.
    /// `anchor` is the artwork that was tapped: an album, playlist or artist page grows out of it as a card.
    func open(_ route: Route, from anchor: MorphAnchor? = nil) {
        // A tile in Now Playing or a sheet is not on the tab's stack.
        let covered: Bool = showNowPlaying || showAccount
        showNowPlaying = false
        showAccount = false
        let tab: AppTab = selectedTab
        var path: [Route] = paths[tab] ?? []
        guard path.last != route else { return }
        path.append(route)
        reveal.finishNow()
        // A close's flight may still be landing: it must not end this reveal.
        morph.onLanded = nil
        guard !covered, let tile: MorphAnchor = anchor, let id: MorphID = MorphID(route), tile.id == id,
              let stack: CGRect = reveal.stackFrame(tab), tile.frame.width > 1, stack.intersects(tile.frame),
              let snapshot: UIView = reveal.snapshot(tab, afterUpdates: false) else {
            paths[tab] = path
            return
        }
        let reduce: Bool = UIAccessibility.isReduceMotionEnabled
        // The hole starts exactly on the tile, under its flying copy.
        let serial: Int = reveal.show(
            tab: tab,
            kind: reduce ? PageReveal.Kind.fade : PageReveal.Kind.open,
            snapshot: snapshot,
            stack: stack,
            card: reduce ? stack : tile.frame,
            radius: reduce ? 0 : tile.geometry.radius
        )
        reveal.expect(route, tab: tab, tile: tile)
        var transaction: Transaction = Transaction()
        transaction.disablesAnimations = true
        withTransaction(transaction) {
            paths[tab] = path
        }
        if reduce {
            reveal.onShown = { [weak self] in
                self?.reveal.fade()
            }
        } else if tile.picture != nil, morph.beginPage(id, from: tile) {
            // One clock: the hole grows from the frame the cover starts flying on.
            morph.onLanding = { [weak self] in
                self?.reveal.grow(serial)
            }
            reveal.growSoon(serial)
        } else {
            reveal.growSoon(serial)
        }
    }

    /// The back button of a page opened from a tile: the page shrinks back into the tile while its cover
    /// flies home, then it is gone. Always pops once (or plainly) unless a close is already under way.
    func closePage(_ page: MorphPage) {
        let tab: AppTab = page.tab
        guard !reveal.closing, var path: [Route] = paths[tab], !path.isEmpty else { return }
        path.removeLast()
        endTransitions()
        let reduce: Bool = UIAccessibility.isReduceMotionEnabled
        let tile: MorphAnchor? = page.source
        guard page.route == paths[tab]?.last, let stack: CGRect = reveal.stackFrame(tab),
              reduce || tile.map({ (t: MorphAnchor) -> Bool in t.frame.width > 1 && stack.intersects(t.frame) }) == true else {
            paths[tab] = path
            return
        }
        // Only a cover that will fly is hidden from the snapshot: `beginPageClose` needs both ends usable.
        let flies: Bool = !reduce && tile.map({ (t: MorphAnchor) -> Bool in morph.usable(t) }) == true
        // Strong: the page and its header leave with the pop, the flight starts before it.
        let header: MorphAnchor? = !flies ? nil : page.header.flatMap { (h: MorphAnchor) -> MorphAnchor? in
            h.picture != nil && h.id != nil && morph.usable(h) && stack.intersects(h.frame) ? h : nil
        }
        reveal.closing = true
        // The copy goes up, held on the cover, in the same update that hides the cover (`hiddenID`), so it is hidden in the
        // snapshot without a frame with no cover at all. When it lands the card, a frame or two behind it,
        // goes with it: left alone it would cover the shown tile with a scrap of the page.
        if let header, let tile, morph.beginPageClose(from: header, to: tile) {
            morph.onLanded = { [weak self] in
                self?.reveal.finishNow()
            }
        }
        Task { @MainActor [weak self] in
            // One frame, for the hidden cover to reach the screen.
            try? await Task.sleep(for: .milliseconds(17))
            guard let self else { return }
            let stillClosing: Bool = self.reveal.closing && self.paths[tab]?.last == page.route
            guard stillClosing, let snapshot: UIView = self.reveal.snapshot(tab, afterUpdates: true) else {
                if let header, self.morph.flight?.id == header.id {
                    self.morph.finishNow()
                    // Not lingering: the page is still up.
                    header.isHidden = false
                }
                self.reveal.closing = false
                if self.paths[tab]?.last == page.route {
                    self.paths[tab] = path
                }
                return
            }
            self.reveal.show(tab: tab, kind: reduce ? PageReveal.Kind.fade : PageReveal.Kind.close, snapshot: snapshot, stack: stack, card: stack, radius: 0)
            var transaction: Transaction = Transaction()
            transaction.disablesAnimations = true
            withTransaction(transaction) {
                self.paths[tab] = path
            }
            if reduce {
                self.reveal.onShown = { [weak self] in
                    self?.reveal.fade()
                }
                return
            }
            guard let tile else {
                self.reveal.finishNow()
                return
            }
            self.reveal.onShown = { [weak self] in
                self?.reveal.shrink(into: tile)
                self?.morph.releaseClose()
            }
        }
    }

    /// `panel` nil reopens on the panel left showing.
    func openNowPlaying(_ panel: NowPlayingPanel? = nil) {
        if let panel {
            nowPlayingPanel = panel
        }
        guard !showNowPlaying else { return }
        nowPlayingOpenRun += 1
        let run: Int = nowPlayingOpenRun
        nowPlayingFlight = coverFlies
        // One transaction for the size and a drag-to-close's offset: a reopen mid-close retargets both.
        // The reverse of a close: the foot drops to the window's first, and the top rises after it.
        withAnimation(Animation.spring(duration: 0.25, bounce: 0)) {
            nowPlayingFoot = 1
        }
        withAnimation(UIAccessibility.isReduceMotionEnabled ? Animation.easeInOut(duration: 0.25) : Animation.spring(duration: 0.45, bounce: 0.18)) {
            showNowPlaying = true
            NowPlayingSession.shared.dragOffset = 0
        } completion: {
            if run == self.nowPlayingOpenRun {
                self.nowPlayingFlight = false
                self.nowPlayingOpened = self.showNowPlaying
            }
        }
    }

    /// `velocity`: a drag's downward speed in points per second, carried into the spring.
    func closeNowPlaying(velocity: CGFloat = 0) {
        guard showNowPlaying else { return }
        nowPlayingOpenRun += 1
        let run: Int = nowPlayingOpenRun
        nowPlayingFlight = coverFlies
        let animation: Animation
        if UIAccessibility.isReduceMotionEnabled {
            animation = .easeInOut(duration: 0.25)
        } else {
            // The speed as a share of the way left to the bar per second, which is what the spring takes.
            let top: CGFloat = nowPlayingStage.window.minY + NowPlayingSession.shared.dragOffset
            let distance: CGFloat = max(miniPlayerFrame.minY - top, 1)
            // Bouncy enough to carry the bar a little past its place (`NowPlayingSurface.bulge`) and back.
            animation = .interpolatingSpring(duration: 0.45, bounce: 0.2, initialVelocity: Double(min(max(velocity / distance, 0), 6)))
        }
        // The drag's offset is left as it is: the card goes straight from where it was let go into the bar.
        withAnimation(animation) {
            showNowPlaying = false
        }
        // Apple Music's close in two steps: the top lands, dipping past the bar, with the foot held on the window's;
        // then the foot springs up to the bar as the dip springs back. The flight ends once the foot is home.
        let reduced: Bool = UIAccessibility.isReduceMotionEnabled
        withAnimation(reduced ? Animation.easeInOut(duration: 0.25) : Animation.spring(duration: 0.45, bounce: 0.3).delay(0.22), completionCriteria: .removed) {
            nowPlayingFoot = 0
        } completion: {
            if run == self.nowPlayingOpenRun {
                self.nowPlayingFlight = false
                var transaction: Transaction = Transaction()
                transaction.disablesAnimations = true
                withTransaction(transaction) {
                    NowPlayingSession.shared.dragOffset = 0
                }
            }
        }
    }

    /// Whether the cover can travel between the bar and Now Playing: both are laid out and the bar is at rest.
    private var coverFlies: Bool {
        let session: NowPlayingSession = NowPlayingSession.shared
        return !UIAccessibility.isReduceMotionEnabled && !miniPlayerSliding && !miniPlayerLifted
            && NowPlayingStage.source(miniPlayerFrame, in: nowPlayingStage) != nil
            && !session.miniCover(pad: padLayout).frame.isEmpty && !session.bigCover.frame.isEmpty
    }
}

/// The Kotlin player state for SwiftUI. `state` changes twice a second while playing, so views that do
/// not show progress should read the narrower properties below, which only change when they differ.
@MainActor
@Observable
final class PlayerModel {
    /// The one model, made by `MetrolistApp.init`. Never in a view's or scene's body: SwiftUI takes what the
    /// initialiser reads for that body's own, so a change right after it ran the body again, which made another
    /// model, without end while a tracklist was there.
    static let shared: PlayerModel = PlayerModel()

    private(set) var state: PlayerState = IosPlayer.shared.state.value
    private(set) var current: PlayerTrack?
    /// Whether the current track's cover is a 16:9 video frame.
    private(set) var currentHasVideoFrame: Bool = false
    private(set) var isPlaying: Bool = false
    private(set) var isLoading: Bool = false
    private(set) var shuffle: Bool = false
    private(set) var repeatMode: RepeatMode = RepeatMode.off
    private(set) var autoplay: Bool = true
    /// What the library has liked, saved or subscribed to.
    private(set) var likedIds: Set<String> = []
    /// The songs added to the library.
    private(set) var libraryIds: Set<String> = []
    private(set) var hasTrack: Bool = false
    /// Whether a skip forward / back has a track to go to.
    private(set) var hasNext: Bool = false
    private(set) var hasPrevious: Bool = false
    /// The tracks a skip forward / back goes to, for the mini player's pager.
    private(set) var nextTrack: PlayerTrack?
    private(set) var previousTrack: PlayerTrack?
    /// The songs inside the current track, when it is a long video with a known tracklist.
    private(set) var tracklist: Tracklist?
    /// The playing one of them; nil before the first.
    private(set) var songIndex: Int?
    /// The playing one as a track of its own, for its lyrics; it cannot be queued.
    private(set) var song: PlayerTrack?
    /// Where each of them starts, in seconds.
    private(set) var songStarts: [Double] = []
    /// Whether the current track is long enough to hold several songs.
    private(set) var mayHaveTracklist: Bool = false
    /// 0.5...2; not stored, so 1 at every launch. Listen Together and Connect can change it too.
    private(set) var speed: Float = 1

    private init() {
        apply(IosPlayer.shared.state.value)
        Task { [weak self] in
            for await state in IosPlayer.shared.state {
                self?.apply(state)
            }
        }
        Task { [weak self] in
            for await list in IosPlayer.shared.tracklist {
                self?.apply(list)
            }
        }
        Task { [weak self] in
            for await ids in LibraryActionsKt.likedIds() {
                self?.likedIds = Set<String>(ids)
            }
        }
        Task { [weak self] in
            for await ids in LibraryActionsKt.librarySongIds() {
                self?.libraryIds = Set<String>(ids)
            }
        }
    }

    private func apply(_ list: Tracklist?) {
        tracklist = list
        songStarts = list.map { (found: Tracklist) -> [Double] in
            found.entries.map { (entry: TracklistEntry) -> Double in Double(entry.startSeconds) }
        } ?? []
        // Rebuilt even at the same index: the list may have been rewritten.
        songIndex = nil
        song = nil
        updateSong()
    }

    private func updateSong() {
        var index: Int?
        if let tracklist, let track: PlayerTrack = current, tracklist.trackId == track.id {
            let found: Int = Int(tracklist.indexAt(seconds: state.positionSeconds))
            index = found >= 0 ? found : nil
        }
        guard index != songIndex else { return }
        songIndex = index
        if let index, let track: PlayerTrack = current {
            song = tracklist?.song(index: Int32(index), video: track, videoSeconds: state.durationSeconds)
        } else {
            song = nil
        }
    }

    private func apply(_ new: PlayerState) {
        state = new
        let track: PlayerTrack? = new.current
        if track != current {
            current = track
            hasTrack = track != nil
        }
        updateSong()
        let long: Bool = TracklistsKt.mayHaveTracklist(state: new)
        if long != mayHaveTracklist {
            mayHaveTracklist = long
        }
        if new.currentHasVideoFrame != currentHasVideoFrame {
            currentHasVideoFrame = new.currentHasVideoFrame
        }
        // Each read of a Kotlin list bridges it again: once per report.
        let queue: [PlayerTrack] = new.queue
        let autoplayQueue: [PlayerTrack] = new.autoplayQueue
        let next: Bool = track != nil && (
            Int(new.index) + 1 < queue.count
                || new.repeatMode != RepeatMode.off
                || (new.autoplay && !autoplayQueue.isEmpty)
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
            if index + 1 < queue.count {
                upcoming = queue[index + 1]
            } else if new.repeatMode != RepeatMode.off {
                upcoming = queue.first
            } else if new.autoplay {
                upcoming = autoplayQueue.first
            }
        }
        if upcoming != nextTrack {
            nextTrack = upcoming
        }
        let before: PlayerTrack? = index > 0 && index - 1 < queue.count ? queue[index - 1] : nil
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
        // The speed is not part of the state; a change made elsewhere shows with the next state.
        let playerSpeed: Float = IosPlayerController.shared.speed
        if playerSpeed != speed {
            speed = playerSpeed
        }
    }

    var currentID: String? { current?.id }

    /// What the lyrics are of: the song inside a long video, else the track.
    var songOrTrack: PlayerTrack? { song ?? current }

    /// Where the playing song starts inside the current video, in seconds; 0 for a track of its own.
    var songStart: Double {
        songIndex.map { (index: Int) -> Double in songStarts[index] } ?? 0
    }

    /// The title to show for `track`: the playing song's when it is the current video.
    func title(of track: PlayerTrack?) -> String {
        guard let track else { return "" }
        return track.id == currentID ? (song?.title ?? track.title) : track.title
    }

    /// The line under it: the artist, or the place in the tracklist and the video's title.
    func subtitle(of track: PlayerTrack?) -> String? {
        guard let track else { return nil }
        guard track.id == currentID, let index: Int = songIndex else { return track.artist }
        return String(format: String(localized: "tracklist_position"), String(index + 1), String(songStarts.count)) + " · " + track.title
    }

    /// Whether the Next button has a song or a track to go to.
    var canSkipForward: Bool {
        hasNext || (!songStarts.isEmpty && (songIndex ?? -1) + 1 < songStarts.count)
    }

    /// Whether a track's artwork is shown 16:9; the current track follows `currentHasVideoFrame` so every spot agrees with Now Playing.
    func hasVideoFrame(_ track: PlayerTrack?) -> Bool {
        guard let track else { return false }
        return track.id == currentID ? currentHasVideoFrame : track.hasVideoFrame
    }

    /// 0...1
    var progress: Double {
        state.durationSeconds > 0 ? min(1, max(0, state.positionSeconds / state.durationSeconds)) : 0
    }

    func isFavourite(_ id: String) -> Bool {
        likedIds.contains(id)
    }

    func isInLibrary(_ id: String) -> Bool {
        libraryIds.contains(id)
    }

    /// Likes a song, saves an album or playlist, subscribes to an artist, or undoes that.
    func toggleFavourite(_ item: Item) {
        LibraryActionsKt.toggleLike(item: item)
    }

    /// A Listen Together guest: the host decides what plays, so skipping, seeking and the queue are
    /// left alone (as on Android) and play / pause mutes this device instead.
    var isGuest: Bool {
        ListenTogetherModel.shared.isGuest
    }

    var isMuted: Bool {
        ListenTogetherModel.shared.state?.isMuted == true
    }

    func togglePlayPause() {
        if isGuest {
            IosPlayerController.shared.toggleMute()
        } else {
            IosPlayer.shared.togglePlayPause()
        }
    }

    /// The Next button: the next song inside a video with a tracklist, else the next track.
    func next() {
        if !isGuest {
            IosPlayer.shared.skipForward()
        }
    }

    /// The Previous button, inside a video as `next()`.
    func previous() {
        if !isGuest {
            IosPlayer.shared.skipBack()
        }
    }

    /// The next track, past whatever songs the current one holds.
    func skipToNext() {
        if !isGuest {
            IosPlayer.shared.next()
        }
    }

    /// Plays the current track from `seconds`.
    func play(from seconds: Int) {
        if !isGuest {
            IosPlayer.shared.playFrom(seconds: Int32(seconds))
        }
    }

    /// The track before the current one, where `previous()` may only restart the current one.
    func skipToPrevious() {
        if hasPrevious && !isGuest {
            IosPlayer.shared.jumpTo(index: state.index - 1)
        }
    }

    /// Stops playback and empties the queue.
    func stop() {
        if !isGuest {
            IosPlayer.shared.stop()
        }
    }

    func seek(to seconds: Double) {
        if !isGuest {
            IosPlayer.shared.seek(seconds: seconds)
        }
    }

    func toggleShuffle() {
        if !isGuest {
            IosPlayer.shared.toggleShuffle()
        }
    }

    /// Off, all, one.
    func cycleRepeatMode() {
        if !isGuest {
            IosPlayer.shared.cycleRepeatMode()
        }
    }

    func toggleAutoplay() {
        if !isGuest {
            IosPlayer.shared.toggleAutoplay()
        }
    }

    func setSpeed(_ value: Float) {
        guard !isGuest else { return }
        IosPlayerController.shared.setPlaybackSpeed(speed: value, pitch: 1)
        speed = value
    }

    // Queue editing in terms of `state.upcoming` (offset 0 is the track after the current one).

    func jump(toUpcoming offset: Int) {
        if !isGuest {
            IosPlayer.shared.jumpTo(index: state.index + 1 + Int32(offset))
        }
    }

    func removeUpcoming(at offsets: IndexSet) {
        guard !isGuest else { return }
        // Highest first, so earlier removals do not shift the later ones.
        for offset in offsets.sorted(by: >) {
            IosPlayer.shared.removeQueueItem(index: state.index + 1 + Int32(offset))
        }
    }

    /// Takes the arguments of `onMove`.
    func moveUpcoming(fromOffsets source: IndexSet, toOffset destination: Int) {
        guard !isGuest, let from: Int = source.first else { return }
        let to: Int = destination > from ? destination - 1 : destination
        let base: Int32 = state.index + 1
        IosPlayer.shared.moveQueueItem(from: base + Int32(from), to: base + Int32(to))
    }

    func clearUpcoming() {
        if !isGuest {
            IosPlayer.shared.clearUpcoming()
        }
    }
}

/// Playing and queueing browse items.
@MainActor
enum ItemActions {
    /// A Listen Together guest cannot change what plays or the queue; true, with a notice, when refused.
    private static func refusedForGuest() -> Bool {
        guard ListenTogetherModel.shared.isGuest else { return false }
        NoticeCenter.shared.show(String(localized: "listen_together_host_only_notice"), symbol: "person.2")
        return true
    }

    /// Plays the song at `index` of `items`, queueing the songs around it. A guest suggests that song instead.
    static func play(_ items: [Item], at index: Int) {
        if ListenTogetherModel.shared.isGuest {
            if items.indices.contains(index) {
                ListenTogetherModel.shared.suggest(items[index])
            }
            return
        }
        PlaybackKt.playItems(items: items, startIndex: Int32(index))
    }

    /// Plays a song tapped on its own, which continues with its radio. A guest suggests it instead.
    static func playSong(_ item: Item) {
        if ListenTogetherModel.shared.isGuest {
            ListenTogetherModel.shared.suggest(item)
            return
        }
        PlaybackKt.playSong(item: item)
    }

    /// Plays a song within the songs shown around it.
    static func play(_ item: Item, among siblings: [Item]) {
        let index: Int = siblings.firstIndex(of: item) ?? 0
        if siblings.isEmpty {
            playSong(item)
        } else {
            play(siblings, at: index)
        }
    }

    /// Play and Shuffle buttons: all songs from the start, or shuffled from a random one.
    static func play(_ items: [Item], shuffled: Bool) {
        guard !items.isEmpty, !refusedForGuest() else { return }
        let index: Int = shuffled ? Int.random(in: 0..<items.count) : 0
        PlaybackKt.playItems(items: items, startIndex: Int32(index), shuffled: shuffled)
    }

    /// Plays whatever the item stands for: the song, or the songs of an album, playlist or artist.
    static func playAll(of item: Item, shuffled: Bool) {
        guard !refusedForGuest() else { return }
        Task {
            let songs: [Item] = (try? await DetailKt.tracksOf(item: item)) ?? []
            guard !songs.isEmpty else {
                NoticeCenter.shared.show(String(format: String(localized: "playback_failed_notice"), item.title), symbol: "exclamationmark.triangle")
                return
            }
            play(songs, shuffled: shuffled)
        }
    }

    /// The songs of all `items`, in their order.
    static func tracks(of items: [Item]) async -> [Item] {
        var songs: [Item] = []
        for item in items {
            songs += (try? await DetailKt.tracksOf(item: item)) ?? []
        }
        return songs
    }

    static func playNext(_ item: Item) {
        playNext([item])
    }

    static func playNext(_ items: [Item]) {
        guard !refusedForGuest() else { return }
        Task {
            let songs: [Item] = await tracks(of: items)
            guard !songs.isEmpty else {
                NoticeCenter.shared.show(String(localized: "queue_failed_notice"), symbol: "exclamationmark.triangle")
                return
            }
            PlaybackKt.playItemsNext(items: songs)
            NoticeCenter.shared.show(String(localized: "playing_next_notice"), symbol: "text.line.first.and.arrowtriangle.forward")
        }
    }

    static func addToQueue(_ item: Item) {
        addToQueue([item])
    }

    static func addToQueue(_ items: [Item]) {
        guard !refusedForGuest() else { return }
        Task {
            let songs: [Item] = await tracks(of: items)
            guard !songs.isEmpty else {
                NoticeCenter.shared.show(String(localized: "queue_failed_notice"), symbol: "exclamationmark.triangle")
                return
            }
            PlaybackKt.addItemsToQueue(items: songs)
            NoticeCenter.shared.show(String(localized: "added_to_queue_notice"), symbol: "text.line.last.and.arrowtriangle.forward")
        }
    }

    /// Opens the lyrics share card. A song that is not playing only has the lyrics stored for it.
    static func shareLyrics(_ item: Item, app: AppModel) {
        Task {
            for await state in LyricsKt.lyrics(trackId: item.id) where !state.isLoading {
                if state.lines.isEmpty {
                    NoticeCenter.shared.show(String(localized: "lyrics_not_found"), symbol: "quote.bubble")
                } else {
                    let lines: [String] = state.lines.map { (line: LyricLine) -> String in line.text }
                    app.lyricsShare = LyricsShareRequest(track: PlaybackKt.trackOf(item: item), lines: lines)
                }
                return
            }
        }
    }

    /// nil for the built-in playlists and for a library playlist (database id "LP...") with no YouTube id.
    static func shareURL(for item: Item) -> URL? {
        if item.kind == ItemKind.playlist {
            if isBuiltInPlaylist(item.id) { return nil }
            let listId: String = item.browseId ?? item.id
            if listId.hasPrefix("LP") { return nil }
            return URL(string: "https://music.youtube.com/playlist?list=" + listId)
        }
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
