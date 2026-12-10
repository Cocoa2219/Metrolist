import Shared
import SwiftUI

@main
struct MetrolistApp: App {
    var body: some Scene {
        WindowGroup {
            RootView()
        }
    }
}

struct RootView: View {
    @State private var account: String?
    @State private var restored = false
    @State private var player = PlayerModel()

    var body: some View {
        if restored {
            tabs
        } else {
            ProgressView().task {
                try? await SessionKt.startSettingsSync(conjunction: String(localized: "and"))
                account = try? await SessionKt.restoreSession()
                restored = true
            }
        }
    }

    private var tabs: some View {
        TabView {
            Tab("home", systemImage: "house.fill") {
                NavigationStack {
                    HomeView(account: $account).browseDestinations()
                }
            }
            Tab(role: .search) {
                NavigationStack {
                    SearchView().browseDestinations()
                }
            }
        }
        .tabBarMinimizeBehavior(.onScrollDown)
        .tabViewBottomAccessory {
            MiniPlayer()
        }
        .environment(player)
    }
}
