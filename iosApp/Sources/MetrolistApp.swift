import Shared
import SwiftUI
import UIKit

@main
struct MetrolistApp: App {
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

/// The shell: three tabs (Search in the search role), the mini player and the sheets owned by the root.
/// Compact width gets the bottom tab bar with the mini player as its accessory; an iPad at regular
/// width gets the top tab bar / sidebar and a floating mini player inside each tab.
struct MainTabs: View {
    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @Namespace private var transition: Namespace.ID

    var body: some View {
        @Bindable var app: AppModel = app
        layout
            .fullScreenCover(isPresented: $app.showNowPlaying) {
                NowPlayingView()
                    .environment(app)
                    .environment(player)
                    .navigationTransition(.zoom(sourceID: transitionID, in: transition))
            }
            .sheet(isPresented: $app.showAccount) {
                AccountView()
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
            Tab("home", systemImage: "house.fill", value: AppTab.home) {
                root(AppTab.home)
            }
            Tab("filter_library", systemImage: "square.stack.fill", value: AppTab.library) {
                root(AppTab.library)
            }
            Tab(value: AppTab.search, role: .search) {
                root(AppTab.search)
            }
            TabSection("filter_library") {
                Tab("playlists", systemImage: "music.note.list", value: AppTab.playlists) {
                    root(AppTab.playlists)
                }
                Tab("artists", systemImage: "music.microphone", value: AppTab.artists) {
                    root(AppTab.artists)
                }
                Tab("albums", systemImage: "square.stack", value: AppTab.albums) {
                    root(AppTab.albums)
                }
                Tab("songs", systemImage: "music.note", value: AppTab.songs) {
                    root(AppTab.songs)
                }
                Tab("filter_downloaded", systemImage: "arrow.down.circle", value: AppTab.downloaded) {
                    root(AppTab.downloaded)
                }
                Tab("history", systemImage: "clock", value: AppTab.history) {
                    root(AppTab.history)
                }
            }
            .defaultVisibility(.hidden, for: .tabBar)
        }
        .tabViewStyle(.sidebarAdaptable)
        .tabViewSidebarBottomBar {
            SidebarAccountRow()
        }
        .tabBarMinimizeBehavior(.onScrollDown)
    }

    private func root(_ tab: AppTab) -> TabRoot {
        TabRoot(tab: tab, showsPadMiniPlayer: usesPadLayout, transition: transition)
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

    static func transitionID(_ tab: AppTab) -> String {
        "nowPlaying-" + String(describing: tab)
    }

    var body: some View {
        NavigationStack(path: path) {
            screen.browseDestinations()
        }
        // A different account or data source invalidates everything that was loaded.
        .id(app.reloadKey)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if showsPadMiniPlayer {
                PadMiniPlayer()
                    .matchedTransitionSource(id: TabRoot.transitionID(tab), in: transition)
                    .padding(.horizontal, Theme.Spacing.padMargin)
                    .padding(.bottom, Theme.Spacing.padMargin)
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
            LibraryListView(kind: kind)
        } else if tab == AppTab.search {
            SearchView()
        } else if tab == AppTab.library {
            LibraryView()
        } else {
            HomeView()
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
            .padding(.horizontal, 13)
            .padding(.vertical, 8)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }
}
