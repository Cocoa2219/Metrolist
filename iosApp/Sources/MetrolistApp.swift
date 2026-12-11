import Shared
import SwiftUI
import UIKit

@main
struct MetrolistApp: App {
    init() {
        ConnectCryptoPrimitives.shared.bridge = CryptoKitConnectBridge()
        DependenciesKt.doInitKoin()
    }

    var body: some Scene {
        WindowGroup {
            RootView().tint(Theme.accent)
        }
    }
}

struct RootView: View {
    @State private var app: AppModel = AppModel()
    @State private var player: PlayerModel = PlayerModel()
    @State private var restored: Bool = false
    /// "system", "on" or "off"; the same key the appearance settings write.
    @AppStorage("settings.darkTheme") private var darkTheme: String = "system"

    var body: some View {
        Group {
            if restored {
                MainTabs()
            } else {
                ProgressView().task {
                    try? await SessionKt.startSettingsSync(conjunction: String(localized: "and"))
                    app.account = try? await SessionKt.restoreSession()
                    restored = true
                }
            }
        }
        .environment(app)
        .environment(player)
        .preferredColorScheme(preferredScheme)
    }

    private var preferredScheme: ColorScheme? {
        if darkTheme == "on" {
            return ColorScheme.dark
        }
        if darkTheme == "off" {
            return ColorScheme.light
        }
        return nil
    }
}

/// The shell: the fixed tabs (Search in the search role), the sidebar sections, the mini player and the
/// sheets owned by the root. Compact width gets the bottom tab bar with the mini player as its
/// accessory; an iPad at regular width gets the top tab bar / sidebar and a floating mini player
/// inside each tab.
struct MainTabs: View {
    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @Namespace private var transition: Namespace.ID
    @AppStorage("tabs.customization") private var customization: TabViewCustomization
    @State private var showNewPlaylist: Bool = false

    var body: some View {
        sheets
            .onChange(of: usesPadLayout, initial: true) { (_: Bool, pad: Bool) in
                app.setPadLayout(pad)
            }
            .task(id: app.reloadKey) {
                await app.reloadPlaylists()
            }
    }

    private var sheets: some View {
        @Bindable var app: AppModel = app
        return layout
            // Now Playing is an overlay, not a cover: only inside one hierarchy can its artwork fly
            // out of the mini player's and back.
            .overlay {
                if app.showNowPlaying {
                    NowPlayingView(heroSpace: transition)
                        .contentShape(.rect)
                        .accessibilityAddTraits(.isModal)
                        .transition(AnyTransition.opacity)
                }
            }
            .overlay {
                if !app.showNowPlaying && player.hasTrack && !app.miniArtworkFrame.isEmpty {
                    // An exact copy over the mini player's artwork: the end the cover flies from and to.
                    let frame: CGRect = app.miniArtworkFrame
                    NowPlayingCover(url: player.current?.artworkUrl, radius: 5)
                        .matchedGeometryEffect(id: "nowPlayingCover", in: transition)
                        .frame(width: frame.width, height: frame.height)
                        .position(x: frame.midX, y: frame.midY)
                        .ignoresSafeArea()
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
            }
            .sheet(isPresented: $app.showAccount) {
                AccountView()
                    .environment(app)
                    .environment(player)
            }
            .sheet(isPresented: $showNewPlaylist) {
                LibraryNewPlaylistSheet(onCreated: { (created: Item) in
                    playlistCreated(created)
                })
                .environment(app)
                .environment(player)
            }
            .playlistPickerSheet(inNowPlaying: false)
    }

    @ViewBuilder
    private var layout: some View {
        if usesPadLayout {
            tabs
        } else {
            tabs.tabViewBottomAccessory {
                MiniPlayer().matchedTransitionSource(id: transitionID, in: transition)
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
        TabSection("filter_library") {
            sidebarTab(AppTab.playlists, shown: true)
            sidebarTab(AppTab.artists, shown: true)
            sidebarTab(AppTab.albums, shown: true)
            sidebarTab(AppTab.songs, shown: true)
            sidebarTab(AppTab.downloaded, shown: true)
            sidebarTab(AppTab.history, shown: true)
            sidebarTab(AppTab.liked, shown: false)
            sidebarTab(AppTab.podcasts, shown: false)
            sidebarTab(AppTab.stats, shown: false)
        }
        .customizationID("section.library")
        .defaultVisibility(.hidden, for: .tabBar)
        .hidden(!usesPadLayout)
    }

    private var exploreSection: some TabContent<AppTab> {
        TabSection("explore") {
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
        TabSection("playlists") {
            Tab(AppTab.allPlaylists.titleKey, systemImage: AppTab.allPlaylists.symbol, value: AppTab.allPlaylists) {
                root(AppTab.allPlaylists)
            }
            .customizationID(AppTab.allPlaylists.customizationID)
            .tabPlacement(.sidebarOnly)
            ForEach(app.sidebarPlaylists) { (playlist: SidebarPlaylist) in
                playlistTab(playlist)
            }
        }
        .sectionActions {
            Button {
                showNewPlaylist = true
            } label: {
                Label("create_playlist", systemImage: "plus")
            }
        }
        .customizationID("section.playlists")
        .customizationBehavior(.disabled, for: .tabBar)
        .defaultVisibility(.hidden, for: .tabBar)
        .hidden(!usesPadLayout)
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
                Image(systemName: tab.symbol)
            }
        }
        .customizationID(tab.customizationID)
        .tabPlacement(.sidebarOnly)
    }

    private func root(_ tab: AppTab) -> TabRoot {
        TabRoot(tab: tab, showsPadMiniPlayer: usesPadLayout, transition: transition)
    }

    private func playlistCreated(_ created: Item) {
        Task {
            await app.reloadPlaylists()
            // Selecting a tab that is not in the sidebar would leave the window blank.
            if app.sidebarPlaylists.contains(where: { (playlist: SidebarPlaylist) -> Bool in playlist.id == created.id }) {
                app.selectedTab = AppTab.playlist(created.id)
            }
        }
    }

    private var usesPadLayout: Bool {
        UIDevice.current.userInterfaceIdiom == .pad && sizeClass == .regular
    }

    /// The mini player that Now Playing zooms out of: the accessory, or the selected tab's floating bar.
    private var transitionID: String {
        usesPadLayout ? TabRoot.transitionID(app.selectedTab) : "nowPlaying"
    }
}

/// One tab: its navigation stack, bound to the tab's path in `AppModel`, around the tab's root screen.
struct TabRoot: View {
    let tab: AppTab
    let showsPadMiniPlayer: Bool
    let transition: Namespace.ID

    @Environment(AppModel.self) private var app: AppModel
    @Namespace private var zoom: Namespace.ID

    static func transitionID(_ tab: AppTab) -> String {
        "nowPlaying-" + String(describing: tab)
    }

    var body: some View {
        NavigationStack(path: path) {
            screen.browseDestinations()
        }
        .environment(\.zoomNamespace, zoom)
        // A different account or data source invalidates everything that was loaded.
        .id(app.reloadKey)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if showsPadMiniPlayer {
                // Only the room for the mini player: the player itself is in the overlay below.
                Color.clear
                    .frame(height: Theme.Size.padMiniPlayerHeight)
                    .allowsHitTesting(false)
            }
        }
        .overlay {
            if showsPadMiniPlayer {
                VStack(spacing: 0) {
                    Spacer(minLength: 0)
                    PadMiniPlayer()
                        .matchedTransitionSource(id: TabRoot.transitionID(tab), in: transition)
                        .padding(.horizontal, Theme.Spacing.padMargin)
                        .padding(.bottom, 14)
                }
                // Pinned near the bottom edge of the window, over the home indicator's margin as in Apple
                // Music: the keyboard covers it instead of lifting it.
                .ignoresSafeArea(.all, edges: .bottom)
            }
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
        if let kind: LibraryKind = tab.libraryKind {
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
            case .podcasts, .stats, .charts, .newReleases:
                ComingSoonView(tab: tab)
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
    }
}
