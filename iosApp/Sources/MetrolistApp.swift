import Shared
import SwiftUI
import UIKit

@main
struct MetrolistApp: App {
    init() {
        // Before anything opens the database or the settings.
        BackupKt.applyPendingRestore()
        ConnectCryptoPrimitives.shared.bridge = CryptoKitConnectBridge()
        EqualizerTap.install()
        DependenciesKt.doInitKoin()
    }

    var body: some Scene {
        WindowGroup {
            RootView().tint(Theme.accent)
        }
        .commands {
            AppCommands()
        }
    }
}

struct RootView: View {
    @State private var app: AppModel = AppModel()
    @State private var player: PlayerModel = PlayerModel()
    @State private var restored: Bool = false

    var body: some View {
        Group {
            if restored {
                MainTabs()
            } else {
                // Home's own grey shapes while the session comes back, so that the launch screen gives way to the page.
                NavigationStack {
                    ScrollView {
                        if app.selectedTab == AppTab.home {
                            HomeSkeleton()
                                .padding(.top, HomeMetrics.titleToContent)
                        }
                    }
                    .scrollDisabled(true)
                    .rootTitle(Text(app.selectedTab.titleKey))
                }
                .task {
                    try? await SessionKt.startSettingsSync(conjunction: String(localized: "and"))
                    app.account = try? await SessionKt.restoreSession()
                    restored = true
                }
            }
        }
        .environment(app)
        .environment(player)
        .focusedSceneValue(\.appModel, app)
        .focusedSceneValue(\.playerModel, player)
        // In AUTO the window override that NowPlayingStatusBar sets does the work alone; a chosen theme is
        // switched to dark meanwhile so that it does not undo that override. The preference never goes from a
        // value back to nil, which SwiftUI may not clear.
        .preferredColorScheme(app.nowPlayingCovers && AppSettings.shared.colorScheme != nil ? ColorScheme.dark : AppSettings.shared.colorScheme)
        // Not while the card is dragged: the app behind shows.
        .onChange(of: app.showNowPlaying && app.nowPlayingOpened && !NowPlayingSession.shared.lifted) { (_: Bool, covers: Bool) in
            NowPlayingStatusBar.update(app, covers: covers)
        }
        // Here rather than on the tabs, which wait for the session: a link that launched the app is kept in the model.
        .onOpenURL { (url: URL) in
            app.openURL(url)
        }
        .task {
            await AppSettings.shared.observe()
        }
        .task {
            await NowPlayingSession.shared.observeSleepTimer()
        }
        .task {
            await NowPlayingSession.shared.observeOutput()
        }
        .task {
            await NowPlayingSession.shared.observeLinkFailures()
        }
        .task {
            await NowPlayingSession.shared.observeRoute()
        }
        .task {
            NowPlayingSession.shared.observeSystemVolume()
        }
        .task {
            for await title in IosPlayer.shared.playbackFailures {
                NoticeCenter.shared.show(String(format: String(localized: "playback_failed_notice"), title), symbol: "exclamationmark.triangle")
            }
        }
        .task {
            await ListenTogetherModel.shared.observe()
        }
        .task {
            await ListenTogetherModel.shared.observeHostVolume()
        }
        .task {
            await DetailDownloadStore.shared.observe()
        }
        .task {
            await DetailDownloadStore.shared.observeCollections()
        }
        .task {
            await app.observeNetwork()
        }
        .task {
            await app.followTextEditing(UITextField.textDidBeginEditingNotification, editing: true)
        }
        .task {
            await app.followTextEditing(UITextField.textDidEndEditingNotification, editing: false)
        }
        .task {
            await app.followTextEditing(UITextView.textDidBeginEditingNotification, editing: true)
        }
        .task {
            await app.followTextEditing(UITextView.textDidEndEditingNotification, editing: false)
        }
        .onChange(of: AppSettings.shared.int(IntSetting.maxImageCacheSize), initial: true) { (_: Int, megabytes: Int) in
            // Artwork is loaded through the shared URL cache.
            URLCache.shared.diskCapacity = megabytes * 1024 * 1024
        }
    }
}

/// The shell: the fixed tabs (Search in the search role), the sidebar sections, the mini player and the
/// sheets owned by the root. Compact width gets the bottom tab bar with the mini player as its
/// accessory; an iPad at regular width gets the top tab bar / sidebar and a floating mini player
/// over the tabs, beside the sidebar.
struct MainTabs: View {
    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @Environment(\.accessibilityReduceMotion) private var reduceMotion: Bool
    @AppStorage("tabs.customization") private var customization: TabViewCustomization

    var body: some View {
        sheets
            .onChange(of: usesPadLayout, initial: true) { (_: Bool, pad: Bool) in
                app.setPadLayout(pad)
            }
            .onChange(of: app.selectedTab) {
                app.endTransitions()
            }
            .task(id: app.reloadKey) {
                await app.observePlaylists()
            }
            .task(id: app.reloadKey) {
                await app.refreshAccount()
            }
    }

    private var sheets: some View {
        @Bindable var app: AppModel = app
        return layout
            // Now Playing is an overlay, not a cover: a card that grows out of the mini player and shrinks back into it.
            .overlay {
                ZStack {
                    if app.showNowPlaying {
                        NowPlayingView()
                            .contentShape(.rect)
                            .accessibilityAddTraits(.isModal)
                            .transition(AnyTransition.nowPlayingCard(reduceMotion: reduceMotion))
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                // Outside the card's transforms, and measured before the first open.
                .onGeometryChange(
                    for: CGRect.self,
                    of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .global) },
                    action: { (frame: CGRect) in app.nowPlayingStage.bounds = frame }
                )
                .background {
                    // Measured inside the ignore, as `MorphLayer` does: outside it the frame is still the safe area's.
                    Color.clear
                        .onGeometryChange(
                            for: CGRect.self,
                            of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .global) },
                            action: { (frame: CGRect) in app.nowPlayingStage.window = frame }
                        )
                        .ignoresSafeArea()
                        .allowsHitTesting(false)
                }
            }
            .overlay {
                MorphLayer()
            }
            .sheet(isPresented: $app.showAccount) {
                AccountView()
                    .environment(app)
                    .environment(player)
                    .presentationSizing(.page)
            }
            .sheet(isPresented: Binding<Bool>(
                get: { app.showLogin && !app.showAccount },
                set: { (shown: Bool) in
                    if !shown {
                        app.showLogin = false
                    }
                }
            )) {
                // An expired session can ask while Now Playing is up.
                LoginView()
                    .environment(app)
                    .preferredColorScheme(NowPlayingStatusBar.sheetScheme(app))
            }
            .sheet(isPresented: $app.showNewPlaylist) {
                // The New Playlist command works over Now Playing too.
                PlaylistDetailsSheet(onCreated: { (created: Item) in
                    playlistCreated(created)
                })
                .environment(app)
                .environment(player)
                .preferredColorScheme(NowPlayingStatusBar.sheetScheme(app))
            }
            .sheet(isPresented: Binding<Bool>(
                get: { app.editingPlaylist != nil },
                set: { (shown: Bool) in
                    if !shown {
                        app.editingPlaylist = nil
                    }
                }
            )) {
                if let playlist: Item = app.editingPlaylist {
                    PlaylistDetailsSheet(playlist: playlist)
                }
            }
            // From the phone mini player's menu; Now Playing and the iPad mini player present their own popover.
            .sheet(isPresented: Binding<Bool>(
                get: { NowPlayingSession.shared.showSleepTimer && !app.showNowPlaying && !usesPadLayout },
                set: { (shown: Bool) in
                    if !shown {
                        NowPlayingSession.shared.showSleepTimer = false
                    }
                }
            )) {
                NowPlayingSleepSheet()
            }
            .sheet(isPresented: Binding<Bool>(
                get: { app.linkedSong != nil },
                set: { (shown: Bool) in
                    if !shown {
                        app.linkedSong = nil
                    }
                }
            )) {
                if let song: Item = app.linkedSong {
                    LinkedSongSheet(item: song)
                        .environment(app)
                        .environment(player)
                }
            }
            .playlistPickerSheet(inNowPlaying: false)
            .playlistDropAlerts()
            .modifier(ConnectLinkAlerts(isActive: !app.showAccount))
    }

    @ViewBuilder
    private var layout: some View {
        if usesPadLayout {
            tabs.overlay {
                PadMiniPlayerOverlay()
            }
        } else {
            tabs.tabViewBottomAccessory {
                MiniPlayer()
            }
        }
    }

    private var tabs: some View {
        @Bindable var app: AppModel = app
        return TabView(selection: $app.selectedTab) {
            Tab(AppTab.home.titleKey, systemImage: AppTab.home.symbol, value: AppTab.home) {
                root(AppTab.home)
            }
            .customizationBehavior(.disabled, for: .sidebar, .tabBar)
            Tab(AppTab.library.titleKey, systemImage: AppTab.library.symbol, value: AppTab.library) {
                root(AppTab.library)
            }
            .customizationBehavior(.disabled, for: .sidebar, .tabBar)
            Tab(value: AppTab.search, role: .search) {
                root(AppTab.search)
            }
            .customizationBehavior(.disabled, for: .sidebar, .tabBar)
            librarySection
            exploreSection
            playlistsSection
        }
        .tabViewStyle(.sidebarAdaptable)
        .tabViewCustomization($customization)
        .tabViewSidebarBottomBar {
            SidebarAccountRow()
        }
        .tabBarMinimizeBehavior(.onScrollDown)
    }

    // The sections exist on iPad only: on Phone their tabs would spill into the tab bar and "More".

    private var librarySection: some TabContent<AppTab> {
        // Not "Library", which would read as a second Library tab wherever the header shows the section's name.
        TabSection(sectionTitle("sidebar_collection", holds: [
            AppTab.playlists, AppTab.artists, AppTab.albums, AppTab.songs, AppTab.liked,
            AppTab.downloaded, AppTab.history, AppTab.podcasts, AppTab.stats,
        ].contains(app.selectedTab))) {
            sidebarTab(AppTab.playlists, shown: true)
            sidebarTab(AppTab.artists, shown: true)
            sidebarTab(AppTab.albums, shown: true)
            sidebarTab(AppTab.songs, shown: true)
            sidebarTab(AppTab.liked, shown: true)
            sidebarTab(AppTab.downloaded, shown: true)
            sidebarTab(AppTab.history, shown: true)
            sidebarTab(AppTab.podcasts, shown: false)
            sidebarTab(AppTab.stats, shown: false)
        }
        .customizationID("section.library")
        .defaultVisibility(.hidden, for: .tabBar)
        .hidden(!usesPadLayout)
    }

    private var exploreSection: some TabContent<AppTab> {
        TabSection(sectionTitle("explore", holds: [AppTab.charts, AppTab.newReleases, AppTab.moods].contains(app.selectedTab))) {
            sidebarTab(AppTab.charts, shown: false)
            sidebarTab(AppTab.newReleases, shown: false)
            // Shown, so that the section is not an empty header until something is ticked on.
            sidebarTab(AppTab.moods, shown: true)
        }
        .customizationID("section.explore")
        .defaultVisibility(.hidden, for: .tabBar)
        .hidden(!usesPadLayout)
    }

    private var playlistsSection: some TabContent<AppTab> {
        TabSection(sectionTitle("playlists", holds: isPlaylistsSectionTab(app.selectedTab))) {
            Tab(AppTab.allPlaylists.titleKey, systemImage: AppTab.allPlaylists.symbol, value: AppTab.allPlaylists) {
                root(AppTab.allPlaylists)
            }
            .customizationID(AppTab.allPlaylists.customizationID)
            .tabPlacement(.sidebarOnly)
            ForEach(app.sidebarPlaylists) { (playlist: SidebarPlaylist) in
                playlistTab(playlist)
                    .dropDestination(for: ItemDrag.self) { (drags: [ItemDrag]) in
                        app.drop(ItemDrag.items(drags), on: playlist)
                    }
            }
        }
        .sectionActions {
            Button {
                app.showNewPlaylist = true
            } label: {
                Label("create_playlist", systemImage: "plus")
            }
        }
        .customizationID("section.playlists")
        .customizationBehavior(.disabled, for: .tabBar)
        .defaultVisibility(.hidden, for: .tabBar)
        .hidden(!usesPadLayout)
    }

    /// iPadOS puts a section on the top tab bar, labelled by its title, while one of its tabs is selected:
    /// there it is named after that tab. The sidebar, where the tab bar is hidden, keeps the section's name.
    /// A plain String title, because the tab bar ignores a header view.
    private func sectionTitle(_ key: String, holds selected: Bool) -> String {
        if app.sidebarShown || !selected {
            return String(localized: String.LocalizationValue(key))
        }
        if case .playlist(let id) = app.selectedTab,
           let playlist: SidebarPlaylist = app.sidebarPlaylists.first(where: { (candidate: SidebarPlaylist) -> Bool in candidate.id == id }) {
            return playlist.title
        }
        return String(localized: String.LocalizationValue(app.selectedTab.titleName))
    }

    private func isPlaylistsSectionTab(_ tab: AppTab) -> Bool {
        if case .playlist = tab {
            return true
        }
        return tab == AppTab.allPlaylists
    }

    /// A sidebar destination; the user can tick it on or off and drag it to the top tab bar.
    private func sidebarTab(_ tab: AppTab, shown: Bool) -> some TabContent<AppTab> {
        Tab(tab.titleKey, systemImage: tab.symbol, value: tab) {
            root(tab)
        }
        .customizationID(tab.customizationID)
        .defaultVisibility(shown ? Visibility.visible : Visibility.hidden, for: .sidebar)
        .defaultVisibility(.hidden, for: .tabBar)
    }

    private func playlistTab(_ playlist: SidebarPlaylist) -> some TabContent<AppTab> {
        let tab: AppTab = AppTab.playlist(playlist.id)
        return Tab(value: tab) {
            root(tab)
        } label: {
            Label {
                Text(verbatim: playlist.title)
            } icon: {
                if let cover: UIImage = playlist.thumbnail == nil ? AppModel.emptyPlaylistTile : app.sidebarCovers[playlist.thumbnail ?? ""] {
                    Image(uiImage: cover).renderingMode(.original)
                } else {
                    Image(systemName: tab.symbol)
                }
            }
        }
        .customizationID(tab.customizationID)
        .tabPlacement(.sidebarOnly)
    }

    private func root(_ tab: AppTab) -> TabRoot {
        TabRoot(tab: tab, showsPadMiniPlayer: usesPadLayout)
    }

    private func playlistCreated(_ created: Item) {
        // Selecting a tab that is not in the sidebar would leave the window blank, so it waits for the list.
        // Phone has no playlist tabs: the New Playlist command leaves the page where it is there.
        if usesPadLayout {
            app.playlistToSelect = created.id
        }
    }

    private var usesPadLayout: Bool {
        UIDevice.current.userInterfaceIdiom == .pad && sizeClass == .regular
    }
}

/// Reports whether the sidebar is shown, from the tab on screen only. A view of its own so that tab
/// switches, which it observes, do not re-evaluate the whole tab.
private struct SidebarReporter: View {
    let tab: AppTab

    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.tabBarPlacement) private var placement: TabBarPlacement?

    var body: some View {
        Color.clear.onChange(of: app.selectedTab == tab ? placement == TabBarPlacement.sidebar : nil, initial: true) { (_: Bool?, shown: Bool?) in
            if let shown {
                app.sidebarShown = shown
            }
        }
    }
}

/// One tab: its navigation stack, bound to the tab's path in `AppModel`, around the tab's root screen.
struct TabRoot: View {
    let tab: AppTab
    let showsPadMiniPlayer: Bool

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        NavigationStack(path: path) {
            screen.offlineBanner().browseDestinations(tab: tab)
                .background {
                    NavigationProbe { (navigation: UINavigationController) in
                        app.reveal.register(navigation, for: tab)
                    }
                    .frame(width: 0, height: 0)
                    .accessibilityHidden(true)
                }
        }
        // Pages opened from a tile grow out of it over the stack's own (un-animated) push.
        .overlay {
            PageRevealLayer(tab: tab)
        }
        // A different account or data source invalidates everything that was loaded.
        .id(app.reloadKey)

        // On Phone the tab's safe area already ends above the tab bar and its mini player.
        .overlay(alignment: .bottom) {
            if !showsPadMiniPlayer {
                NoticeBanner()
                    .padding(.bottom, 10)
            }
        }
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if showsPadMiniPlayer {
                // Only the room for the mini player: the player itself is in the shell's overlay.
                Color.clear
                    .frame(height: Theme.Size.padMiniPlayerHeight)
                    .allowsHitTesting(false)
            }
        }
        .background {
            SidebarReporter(tab: tab)
        }
    }

    private var path: Binding<[Route]> {
        Binding<[Route]>(
            get: { app.paths[tab] ?? [] },
            set: { app.paths[tab] = $0 }
        )
    }

    @ViewBuilder
    private var screen: some View {
        if tab == AppTab.downloaded {
            PlaylistView(id: downloadedSongsID)
        } else if let kind: LibraryKind = tab.libraryKind {
            LibraryListView(kind: kind, isRoot: true)
        } else {
            switch tab {
            case .search:
                SearchView()
            case .library:
                LibraryView()
            case .liked:
                PlaylistView(id: likedSongsID)
            case .playlist(let id):
                PlaylistView(id: id)
            case .moods:
                MoodsView()
            case .charts:
                ChartsView()
            case .newReleases:
                NewReleasesView()
            case .stats:
                StatsView()
            case .podcasts:
                PodcastsView(isRoot: true)
            default:
                HomeView()
            }
        }
    }
}

/// The account entry pinned to the foot of the iPad sidebar.
struct SidebarAccountRow: View {
    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        Button {
            app.showAccount = true
        } label: {
            HStack(spacing: 9) {
                AccountAvatar(size: 30)
                if let name: String = app.account {
                    Text(verbatim: name)
                } else {
                    Text("account")
                }
                Spacer(minLength: 0)
            }
            .font(Theme.Fonts.miniPlayerTitle)
            .padding(.horizontal, 24)
            .padding(.top, 10)
            .padding(.bottom, 18)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        // The row spans the sidebar: its trailing edge is where the iPad mini player may start.
        .onGeometryChange(
            for: CGFloat.self,
            of: { (proxy: GeometryProxy) -> CGFloat in max(0, proxy.frame(in: .global).maxX) },
            action: { (trailing: CGFloat) in app.sidebarTrailing = trailing }
        )
    }
}
