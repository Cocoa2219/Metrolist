import Shared
import SwiftUI

private enum SearchMetrics {
    static let tileGap: CGFloat = 8
    static let tileMinWidth: CGFloat = 160
    static let tileMaxWidth: CGFloat = 260
    static let tileLabelInset: CGFloat = 12
    static let chipHeight: CGFloat = 34
    static let chipPadding: CGFloat = 14.5
    static let chipGap: CGFloat = 14
    static let suggestionRowHeight: CGFloat = 43
    static let suggestionIconWidth: CGFloat = 20
    static let suggestionTextGap: CGFloat = 13
    static let resultTextGap: CGFloat = 8.5
    static let emptyStateTop: CGFloat = 48
    /// Rows shown per result type under "All" before the header offers the rest.
    static let previewCount: Int = 4
}

/// Where a query is looked up.
enum SearchScopeChoice: Hashable {
    case remote
    case library
}

enum SearchFilterChip: Hashable, CaseIterable {
    case all
    case songs
    case videos
    case albums
    case artists
    case playlists

    var title: LocalizedStringKey {
        switch self {
        case .all: return "filter_all"
        case .songs: return "filter_songs"
        case .videos: return "filter_videos"
        case .albums: return "filter_albums"
        case .artists: return "filter_artists"
        case .playlists: return "filter_playlists"
        }
    }

    func accepts(_ kind: ItemKind) -> Bool {
        switch self {
        case .all: return true
        case .songs: return kind == ItemKind.song
        case .videos: return kind == ItemKind.other
        case .albums: return kind == ItemKind.album
        case .artists: return kind == ItemKind.artist
        case .playlists: return kind == ItemKind.playlist
        }
    }

    static func chip(for kind: ItemKind) -> SearchFilterChip {
        if kind == ItemKind.song {
            return SearchFilterChip.songs
        } else if kind == ItemKind.album {
            return SearchFilterChip.albums
        } else if kind == ItemKind.artist {
            return SearchFilterChip.artists
        } else if kind == ItemKind.playlist {
            return SearchFilterChip.playlists
        }
        return SearchFilterChip.videos
    }
}

/// What the results on screen were loaded for; a new value restarts the lookup.
struct SearchRequestKey: Hashable {
    let text: String
    let scope: SearchScopeChoice
    let attempt: Int
}

// MARK: - Search tab

struct SearchView: View {
    @Environment(AppModel.self) private var app: AppModel

    @State private var query: String = ""
    /// The query the user confirmed (return key, suggestion or "see all"); typing on makes it stale.
    @State private var committedQuery: String = ""
    @State private var searchActive: Bool = false
    @FocusState private var fieldFocused: Bool
    @State private var scope: SearchScopeChoice = SearchScopeChoice.remote
    @State private var filter: SearchFilterChip = SearchFilterChip.all
    @State private var attempt: Int = 0

    @State private var categories: [BrowseCategory]? = nil
    @State private var recents: [Item] = []
    @State private var suggestions: [String] = []
    @State private var shelves: [Shelf] = []
    @State private var libraryHits: [Item] = []
    @State private var loaded: SearchRequestKey? = nil
    @State private var failure: String? = nil

    var body: some View {
        searchField
            .onSubmit(of: .search) {
                commit(query)
            }
            .onChange(of: query) { _, _ in
                if request.text.isEmpty {
                    committedQuery = ""
                    filter = SearchFilterChip.all
                }
            }
            .onChange(of: scope) { _, _ in
                clearResults()
            }
            .onChange(of: searchActive) { _, _ in
                refreshRecents()
            }
            .onAppear {
                refreshRecents()
            }
            .task {
                if categories == nil {
                    categories = (try? await BrowseKt.browseCategories()) ?? []
                }
            }
            .task(id: request) {
                await load()
            }
    }

    private var searchField: some View {
        scroller
            .navigationTitle("search")
            .toolbar {
                AccountToolbarItem()
            }
            .searchable(text: $query, isPresented: $searchActive, prompt: prompt)
            .searchFocused($fieldFocused)
            .autocorrectionDisabled()
            .textInputAutocapitalization(.never)
    }

    private var scroller: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                if searchActive || !request.text.isEmpty {
                    SearchScopePicker(scope: $scope)
                }
                page
            }
        }
        .scrollDismissesKeyboard(.interactively)
    }

    private var prompt: Text {
        let key: LocalizedStringKey = scope == SearchScopeChoice.library ? "search_library" : "search_yt_music"
        return Text(key)
    }

    // MARK: Pages

    @ViewBuilder
    private var page: some View {
        if request.text.isEmpty {
            landing
        } else if let failure {
            ContentUnavailableView {
                Label(failure, systemImage: "wifi.exclamationmark")
            } actions: {
                Button("retry") {
                    attempt += 1
                }
            }
            .padding(.top, SearchMetrics.emptyStateTop)
        } else if loaded == nil {
            progress
        } else if scope == SearchScopeChoice.library {
            libraryResults
        } else {
            remoteResults
        }
    }

    @ViewBuilder
    private var landing: some View {
        if searchActive && !recents.isEmpty {
            SearchRecentsSection(
                items: recents,
                onOpen: { item, siblings in open(item, among: siblings) },
                onClear: { clearRecents() }
            )
        } else if let categories {
            if categories.isEmpty {
                ContentUnavailableView {
                    Label("search_yt_music", systemImage: "magnifyingglass")
                }
                .padding(.top, SearchMetrics.emptyStateTop)
            } else {
                SearchCategoriesView(categories: categories)
            }
        } else {
            progress
        }
    }

    private var progress: some View {
        ProgressView()
            .frame(maxWidth: .infinity)
            .padding(.top, SearchMetrics.emptyStateTop)
    }

    private var noResults: some View {
        ContentUnavailableView.search(text: request.text)
            .padding(.top, SearchMetrics.emptyStateTop)
    }

    @ViewBuilder
    private var libraryResults: some View {
        if libraryHits.isEmpty {
            noResults
        } else {
            SearchRowList(
                items: libraryHits,
                siblings: libraryHits,
                onOpen: { item, siblings in open(item, among: siblings) }
            )
        }
    }

    @ViewBuilder
    private var remoteResults: some View {
        if isCommitted {
            SearchChipsBar(selection: $filter)
        } else if !suggestions.isEmpty {
            SearchSuggestionList(suggestions: suggestions, typed: request.text) { suggestion in
                query = suggestion
                commit(suggestion)
            }
        }
        if activeFilter == SearchFilterChip.all {
            allResults
        } else {
            filteredResults
        }
    }

    @ViewBuilder
    private var allResults: some View {
        if shelves.isEmpty {
            noResults
        } else {
            ForEach(Array(shelves.enumerated()), id: \.offset) { _, shelf in
                SearchShelfSection(
                    shelf: shelf,
                    onShowAll: showAll(for: shelf),
                    onOpen: { item, siblings in open(item, among: siblings) }
                )
            }
        }
    }

    @ViewBuilder
    private var filteredResults: some View {
        let items: [Item] = filteredItems
        if items.isEmpty {
            noResults
        } else {
            SearchRowList(
                items: items,
                siblings: items,
                onOpen: { item, siblings in open(item, among: siblings) }
            )
        }
    }

    // MARK: State

    private var request: SearchRequestKey {
        SearchRequestKey(text: trimmed(query), scope: scope, attempt: attempt)
    }

    private var isCommitted: Bool {
        let text: String = trimmed(query)
        return !text.isEmpty && trimmed(committedQuery) == text
    }

    /// The chips only exist for a committed query; while typing everything is shown.
    private var activeFilter: SearchFilterChip {
        isCommitted ? filter : SearchFilterChip.all
    }

    /// Every result the selected chip accepts, across shelves, without the top result's duplicate.
    private var filteredItems: [Item] {
        let chip: SearchFilterChip = activeFilter
        var seen: Set<String> = []
        var found: [Item] = []
        for shelf in shelves {
            for item in shelf.items where chip.accepts(item.kind) {
                if seen.insert(item.id).inserted {
                    found.append(item)
                }
            }
        }
        return found
    }

    private func trimmed(_ text: String) -> String {
        text.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func showAll(for shelf: Shelf) -> (() -> Void)? {
        guard shelf.items.count > SearchMetrics.previewCount, let first: Item = shelf.items.first else {
            return nil
        }
        let chip: SearchFilterChip = SearchFilterChip.chip(for: first.kind)
        return {
            filter = chip
            commit(query)
        }
    }

    // MARK: Actions

    private func commit(_ text: String) {
        committedQuery = text
        fieldFocused = false
    }

    private func open(_ item: Item, among siblings: [Item]) {
        BrowseKt.rememberSearch(item: item)
        if let route: Route = Route(item) {
            app.open(route)
        } else {
            let songs: [Item] = siblings.filter { $0.kind == ItemKind.song }
            ItemActions.play(item, among: songs)
        }
        refreshRecents()
    }

    private func refreshRecents() {
        Task {
            recents = (try? await BrowseKt.recentSearches()) ?? []
        }
    }

    private func clearRecents() {
        BrowseKt.clearRecentSearches()
        withAnimation {
            recents = []
        }
    }

    private func clearResults() {
        loaded = nil
        failure = nil
        shelves = []
        libraryHits = []
        suggestions = []
    }

    private func load() async {
        let current: SearchRequestKey = request
        guard !current.text.isEmpty else {
            clearResults()
            return
        }
        let confirmed: Bool = isCommitted
        if !confirmed {
            // Debounce typing; a newer query cancels this task.
            try? await Task.sleep(for: .milliseconds(250))
        }
        guard !Task.isCancelled else { return }
        do {
            if current.scope == SearchScopeChoice.library {
                let hits: [Item] = try await BrowseKt.searchLibrary(query: current.text)
                guard !Task.isCancelled else { return }
                libraryHits = hits
                shelves = []
                suggestions = []
            } else {
                if !confirmed {
                    let completions: [String] = (try? await BrowseKt.searchSuggestions(query: current.text)) ?? []
                    guard !Task.isCancelled else { return }
                    suggestions = completions
                }
                let found: [Shelf] = try await BrowseKt.search(query: current.text)
                guard !Task.isCancelled else { return }
                shelves = found
                libraryHits = []
            }
            failure = nil
            loaded = current
        } catch {
            guard !Task.isCancelled else { return }
            failure = error.localizedDescription
            loaded = current
        }
    }
}

// MARK: - Scope and filter controls

struct SearchScopePicker: View {
    @Binding var scope: SearchScopeChoice

    var body: some View {
        Picker(selection: $scope) {
            Text(verbatim: "YouTube Music").tag(SearchScopeChoice.remote)
            Text("filter_library").tag(SearchScopeChoice.library)
        } label: {
            Text("search")
        }
        .pickerStyle(.segmented)
        .padding(.horizontal, Theme.Spacing.listMargin)
        .padding(.vertical, 8)
    }
}

struct SearchChipsBar: View {
    @Binding var selection: SearchFilterChip

    var body: some View {
        ScrollView(.horizontal) {
            HStack(spacing: SearchMetrics.chipGap) {
                ForEach(SearchFilterChip.allCases, id: \.self) { chip in
                    SearchChipButton(chip: chip, isSelected: chip == selection) {
                        withAnimation(.snappy(duration: 0.2)) {
                            selection = chip
                        }
                    }
                }
            }
        }
        .contentMargins(.horizontal, Theme.Spacing.listMargin, for: .scrollContent)
        .scrollIndicators(.hidden)
        .padding(.bottom, 8)
    }
}

struct SearchChipButton: View {
    let chip: SearchFilterChip
    let isSelected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Text(chip.title)
                .font(Font.subheadline.weight(.semibold))
                .foregroundStyle(isSelected ? Color.white : Color.primary)
                .lineLimit(1)
                .padding(.horizontal, SearchMetrics.chipPadding)
                .frame(minHeight: SearchMetrics.chipHeight)
                .background(isSelected ? Theme.accent : Color.clear, in: Capsule())
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? AccessibilityTraits.isSelected : AccessibilityTraits())
    }
}

// MARK: - Recent searches

struct SearchRecentsSection: View {
    let items: [Item]
    let onOpen: (Item, [Item]) -> Void
    let onClear: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            header
            ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                Button {
                    onOpen(item, items)
                } label: {
                    ItemRow(item: item)
                        .padding(.leading, Theme.Spacing.margin)
                        .padding(.trailing, Theme.Spacing.listMargin)
                }
                .buttonStyle(.plain)
                .itemContextMenu(item)
                Divider()
                    .padding(.leading, Theme.Spacing.margin + Theme.Size.rowArtwork + Theme.Spacing.rowTextGap)
            }
        }
    }

    private var header: some View {
        HStack(alignment: .firstTextBaseline) {
            Text("search_history")
                .font(Theme.Fonts.sectionHeader)
                .lineLimit(1)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 8)
            Button("clear") {
                onClear()
            }
            .font(Theme.Fonts.rowTitle)
        }
        .padding(.horizontal, Theme.Spacing.margin)
        .padding(.top, 14)
        .padding(.bottom, 14)
    }
}

// MARK: - Suggestions

struct SearchSuggestionList: View {
    let suggestions: [String]
    let typed: String
    let onPick: (String) -> Void

    var body: some View {
        VStack(spacing: 0) {
            ForEach(Array(suggestions.enumerated()), id: \.offset) { _, suggestion in
                Button {
                    onPick(suggestion)
                } label: {
                    SearchSuggestionRow(text: suggestion, typed: typed)
                }
                .buttonStyle(.plain)
                Divider()
                    .padding(.leading, Theme.Spacing.margin + SearchMetrics.suggestionIconWidth + SearchMetrics.suggestionTextGap)
                    .padding(.trailing, Theme.Spacing.listMargin)
            }
        }
    }
}

/// A completion with the typed part in the primary colour and the rest in grey.
struct SearchSuggestionRow: View {
    let text: String
    let typed: String

    var body: some View {
        HStack(spacing: SearchMetrics.suggestionTextGap) {
            Image(systemName: "magnifyingglass")
                .font(Font.body)
                .foregroundStyle(Color.primary)
                .frame(width: SearchMetrics.suggestionIconWidth)
            highlighted
                .font(Font.subheadline)
                .lineLimit(1)
            Spacer(minLength: 0)
        }
        .padding(.horizontal, Theme.Spacing.margin)
        .frame(minHeight: SearchMetrics.suggestionRowHeight)
        .contentShape(.rect)
    }

    private var highlighted: Text {
        let matchesPrefix: Bool = !typed.isEmpty
            && typed.count < text.count
            && text.lowercased().hasPrefix(typed.lowercased())
        guard matchesPrefix else {
            return Text(verbatim: text).foregroundColor(Color.primary)
        }
        let split: String.Index = text.index(text.startIndex, offsetBy: typed.count)
        let head: Text = Text(verbatim: String(text[..<split])).foregroundColor(Color.primary)
        let tail: Text = Text(verbatim: String(text[split...])).foregroundColor(Color.secondary)
        return Text("\(head)\(tail)")
    }
}

// MARK: - Results

/// One result type under "All": its title and the first few rows; the title opens the matching chip.
struct SearchShelfSection: View {
    let shelf: Shelf
    let onShowAll: (() -> Void)?
    let onOpen: (Item, [Item]) -> Void

    var body: some View {
        VStack(spacing: 0) {
            header
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, Theme.Spacing.margin)
                .padding(.top, 20)
                .padding(.bottom, 6)
            SearchRowList(
                items: Array(shelf.items.prefix(SearchMetrics.previewCount)),
                siblings: shelf.items,
                onOpen: onOpen
            )
        }
    }

    @ViewBuilder
    private var header: some View {
        if let onShowAll {
            Button(action: onShowAll) {
                title(showsChevron: true)
            }
            .buttonStyle(.plain)
        } else {
            title(showsChevron: false)
        }
    }

    private func title(showsChevron: Bool) -> some View {
        HStack(spacing: 6) {
            Text(verbatim: shelf.title)
                .font(Theme.Fonts.sectionHeader)
                .foregroundStyle(Color.primary)
                .lineLimit(1)
            if showsChevron {
                Image(systemName: "chevron.right")
                    .font(Font.body.weight(.semibold))
                    .foregroundStyle(Color.secondary)
            }
        }
        .contentShape(.rect)
        .accessibilityAddTraits(.isHeader)
    }
}

struct SearchRowList: View {
    let items: [Item]
    /// What a tapped song is queued with.
    let siblings: [Item]
    let onOpen: (Item, [Item]) -> Void

    var body: some View {
        VStack(spacing: 0) {
            ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                Button {
                    onOpen(item, siblings)
                } label: {
                    SearchResultRow(item: item)
                }
                .buttonStyle(.plain)
                .itemContextMenu(item)
                Divider()
                    .padding(.leading, Theme.Spacing.margin + Theme.Size.mediumRowArtwork + SearchMetrics.resultTextGap)
            }
        }
    }
}

/// The 66 pt result row: 52 pt artwork, a 15 pt title and a "Type · Artist" line.
struct SearchResultRow: View {
    let item: Item

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        HStack(spacing: SearchMetrics.resultTextGap) {
            ItemArtwork(item: item, size: Theme.Size.mediumRowArtwork, radius: Theme.Radius.rowArtwork)
            labels
            Spacer(minLength: 8)
            accessory
        }
        .padding(.leading, Theme.Spacing.margin)
        .padding(.trailing, Theme.Spacing.listMargin)
        .frame(minHeight: Theme.Size.searchRowHeight)
        .contentShape(.rect)
    }

    private var labels: some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack(spacing: 6) {
                Text(verbatim: item.title)
                    .font(Font.subheadline)
                    .foregroundStyle(isCurrent ? Theme.accent : Color.primary)
                    .lineLimit(1)
                if item.isExplicit {
                    ExplicitBadge()
                }
            }
            if let line: String = detailLine {
                Text(verbatim: line)
                    .font(Font.caption)
                    .foregroundStyle(Color.secondary)
                    .lineLimit(1)
            }
        }
    }

    @ViewBuilder
    private var accessory: some View {
        if item.kind == ItemKind.song {
            ItemMenuButton(item: item)
        } else {
            Image(systemName: "chevron.right")
                .font(Font.footnote.weight(.semibold))
                .foregroundStyle(.tertiary)
        }
    }

    private var isCurrent: Bool {
        item.kind == ItemKind.song && player.currentID == item.id
    }

    private var kindLabel: String? {
        if item.kind == ItemKind.song {
            return "Song"
        } else if item.kind == ItemKind.album {
            return "Album"
        } else if item.kind == ItemKind.artist {
            return "Artist"
        } else if item.kind == ItemKind.playlist {
            return "Playlist"
        }
        return nil
    }

    private var detailLine: String? {
        var parts: [String] = []
        if let kind: String = kindLabel {
            parts.append(kind)
        }
        if let subtitle: String = item.subtitle, !subtitle.isEmpty {
            parts.append(subtitle)
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}

// MARK: - Browse categories

struct SearchCategoriesView: View {
    let categories: [BrowseCategory]

    var body: some View {
        LazyVGrid(
            columns: [
                GridItem(
                    .adaptive(minimum: SearchMetrics.tileMinWidth, maximum: SearchMetrics.tileMaxWidth),
                    spacing: SearchMetrics.tileGap
                )
            ],
            spacing: SearchMetrics.tileGap
        ) {
            ForEach(Array(categories.enumerated()), id: \.offset) { _, category in
                NavigationLink(value: Route.category(id: category.id, title: category.title)) {
                    SearchCategoryTile(category: category)
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, Theme.Spacing.listMargin)
        .padding(.top, 8)
        .padding(.bottom, 16)
    }
}

struct SearchCategoryTile: View {
    let category: BrowseCategory

    var body: some View {
        Color(hex: category.colorHex)
            .overlay {
                LinearGradient(
                    colors: [Color.white.opacity(0.16), Color.clear, Color.black.opacity(0.24)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
            }
            .overlay(alignment: .topTrailing) {
                Image(systemName: "music.note")
                    .font(.system(size: 64, weight: .bold))
                    .foregroundStyle(Color.white.opacity(0.16))
                    .rotationEffect(.degrees(-14))
                    .offset(x: -6, y: 10)
                    .accessibilityHidden(true)
            }
            .frame(height: Theme.Size.searchTileHeight)
            .overlay(alignment: .bottomLeading) {
                Text(verbatim: category.title)
                    .font(Font.callout.weight(.semibold))
                    .foregroundStyle(Color.white)
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                    .padding(SearchMetrics.tileLabelInset)
            }
            .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.searchTile, style: .continuous))
            .contentShape(.rect)
    }
}

struct CategoryView: View {
    let id: String
    let title: String

    var body: some View {
        Loader {
            try await BrowseKt.category(id: id)
        } content: { shelves in
            if shelves.isEmpty {
                ContentUnavailableView {
                    Label("no_results_found", systemImage: "music.note.list")
                }
            } else {
                ScrollView {
                    ShelfList(shelves: shelves).padding(.vertical)
                }
            }
        }
        .navigationTitle(Text(verbatim: title))
    }
}
