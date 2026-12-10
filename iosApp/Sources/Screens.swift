import Shared
import SwiftUI

struct HomeView: View {
    @Binding var account: String?

    var body: some View {
        Loader {
            try await BrowseKt.home()
        } content: { shelves in
            ScrollView {
                ShelfList(shelves: shelves).padding(.vertical)
            }
        }
        // Recommendations differ per account, so reload when it changes.
        .id(account)
        .navigationTitle("home")
        .toolbar {
            AccountMenu(account: $account)
        }
    }
}

struct DetailView: View {
    let route: Route

    var body: some View {
        Loader(load: load) { detail in
            ScrollView {
                VStack(spacing: 8) {
                    Artwork(url: detail.thumbnail, size: 220, circular: isArtist)
                    Text(detail.title).font(.title2.bold()).multilineTextAlignment(.center)
                    if let subtitle = detail.subtitle {
                        Text(subtitle).font(.subheadline).foregroundStyle(.secondary)
                    }
                }
                .padding()
                LazyVStack(alignment: .leading, spacing: 12) {
                    ForEach(Array(detail.tracks.enumerated()), id: \.offset) { _, track in
                        ItemLink(item: track, siblings: detail.tracks) {
                            ItemRow(item: track)
                        }
                    }
                }
                .padding(.horizontal)
                ShelfList(shelves: detail.shelves).padding(.vertical)
            }
        }
        .navigationBarTitleDisplayMode(.inline)
    }

    private func load() async throws -> Detail {
        switch route {
        case .album(let id): return try await BrowseKt.album(browseId: id)
        case .artist(let id): return try await BrowseKt.artist(browseId: id)
        case .playlist(let id): return try await BrowseKt.playlist(playlistId: id)
        }
    }

    private var isArtist: Bool {
        if case .artist = route { return true }
        return false
    }
}

struct SearchView: View {
    @State private var query = ""
    @State private var submitted = ""
    @State private var suggestions: [String] = []

    var body: some View {
        Group {
            if submitted.isEmpty {
                ContentUnavailableView("search", systemImage: "magnifyingglass")
            } else {
                Loader {
                    try await BrowseKt.search(query: submitted)
                } content: { shelves in
                    List {
                        ForEach(Array(shelves.enumerated()), id: \.offset) { _, shelf in
                            Section(shelf.title) {
                                ForEach(Array(shelf.items.enumerated()), id: \.offset) { _, item in
                                    ItemLink(item: item, siblings: shelf.items) {
                                        ItemRow(item: item)
                                    }
                                }
                            }
                        }
                    }
                }
                .id(submitted)
            }
        }
        .navigationTitle("search")
        .searchable(text: $query)
        .searchSuggestions {
            ForEach(suggestions, id: \.self) { suggestion in
                Text(suggestion).searchCompletion(suggestion)
            }
        }
        .onSubmit(of: .search) {
            submitted = query
        }
        .task(id: query) {
            guard !query.isEmpty, query != submitted else {
                suggestions = []
                return
            }
            // Debounce typing; a newer query cancels this task.
            try? await Task.sleep(for: .milliseconds(250))
            guard !Task.isCancelled else { return }
            suggestions = (try? await BrowseKt.searchSuggestions(query: query)) ?? []
        }
    }
}
