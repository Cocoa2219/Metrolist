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
    var body: some View {
        TabView {
            Tab("home", systemImage: "house.fill") {
                NavigationStack {
                    HomeView().browseDestinations()
                }
            }
            Tab(role: .search) {
                NavigationStack {
                    SearchView().browseDestinations()
                }
            }
        }
        .tabBarMinimizeBehavior(.onScrollDown)
    }
}
