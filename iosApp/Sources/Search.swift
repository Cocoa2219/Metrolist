import Shared
import SwiftUI

private enum SearchMetrics {
    static let tileGap: CGFloat = 8
    static let wideTileGap: CGFloat = 14
    /// Width : height, as Apple Music's category tiles.
    static let tileAspect: CGFloat = 1.55
    static let fieldHeight: CGFloat = 44
    static let recentCardWidth: CGFloat = 270
    static let recentCardHeight: CGFloat = 68
    static let tileLabelInset: CGFloat = 12
    static let chipGap: CGFloat = 8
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

    /// What the search model filters by; nil is everything.
    var resultFilter: SearchResultFilter? {
        switch self {
        case .all: return nil
        case .songs: return SearchResultFilter.songs
        case .videos: return SearchResultFilter.videos
        case .albums: return SearchResultFilter.albums
        case .artists: return SearchResultFilter.artists
        case .playlists: return SearchResultFilter.playlists
        }
    }

    /// The chip that lists more of what `item` is; nil for a type without one.
    static func chip(for item: Item) -> SearchFilterChip? {
        if item.kind == ItemKind.song {
            return item.isVideo ? SearchFilterChip.videos : SearchFilterChip.songs
        } else if item.kind == ItemKind.album {
            return SearchFilterChip.albums
        } else if item.kind == ItemKind.artist {
            return SearchFilterChip.artists
        } else if item.kind == ItemKind.playlist {
            return SearchFilterChip.playlists
        }
        return nil
    }
}

// MARK: - Search tab

struct SearchView: View {
    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @Environment(\.tabBarPlacement) private var placement: TabBarPlacement?

    @State private var query: String = ""
    /// The query the user confirmed (return key, suggestion or "see all"); typing on makes it stale.
    @State private var committedQuery: String = ""
    /// Compact width only: set by focusing the field and cleared only by Cancel, so the scope toggle
    /// and the history stay on screen when the keyboard goes away.
    @State private var searchActive: Bool = false
    @FocusState private var fieldFocused: Bool
    @State private var scope: SearchScopeChoice = SearchScopeChoice.remote
    @State private var filter: SearchFilterChip = SearchFilterChip.all

    @State private var categories: [BrowseCategory]? = nil
    @State private var recents: [Item] = []
    @State private var box: ScreenBox<SearchModel> = ScreenBox<SearchModel> { SearchModel() }
    @State private var results: SearchState? = nil

    var body: some View {
        chrome
            .onChange(of: query) { _, _ in
                if request.text.isEmpty {
                    committedQuery = ""
                    filter = SearchFilterChip.all
                }
            }
            .onChange(of: request) { _, request in
                box.model.search(request: request)
            }
            .onChange(of: fieldFocused) { _, focused in
                guard focused else { return }
                refreshRecents()
                if !isRegular {
                    withAnimation(.snappy(duration: 0.2)) {
                        searchActive = true
                    }
                }
            }
            .onChange(of: app.focusSearch, initial: true) { _, requested in
                guard requested else { return }
                app.focusSearch = false
                fieldFocused = true
            }
            .onAppear {
                refreshRecents()
            }
            .task {
                // Also after a failed or cancelled first load, which leaves an empty list.
                if categories?.isEmpty ?? true {
                    categories = (try? await app.browseCategories()) ?? []
                }
            }
            .task {
                for await state in box.model.state {
                    results = state
                }
            }
    }

    private var chrome: some View {
        scroller
            .rootTitle(Text("search"), titled: false)
            .toolbar {
                AccountToolbarItem()
            }
            // Beside a sidebar the bar would be an empty row. Under the top tab bar it stays, as on the
            // other tabs: the tab bar shares its row, and hiding it lost the tab bar's room after a pop
            // and dropped a pushed page's bar to the row below.
            .toolbarVisibility(placement == TabBarPlacement.sidebar ? Visibility.hidden : Visibility.automatic, for: .navigationBar)
    }

    /// A List for the system swipe actions on the result rows; every piece of the page is a row of it.
    /// Wide, the field stays above, and the landing is not in the List: a List row offers one held menu,
    /// the first in it, so the recent cards side by side in one row could not each have theirs.
    @ViewBuilder
    private var scroller: some View {
        if isRegular {
            VStack(spacing: 0) {
                controls
                if request.text.isEmpty {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 0) {
                            page
                        }
                    }
                    .buttonStyle(.borderless)
                    .scrollDismissesKeyboard(.interactively)
                } else {
                    resultsList(controls: false)
                }
            }
        } else {
            resultsList(controls: true)
        }
    }

    private func resultsList(controls showsControls: Bool) -> some View {
        List {
            if showsControls {
                controls
                    .plainListRow()
            }
            Group {
                page
            }
            .plainListRow()
        }
        .plainList()
        // As in a ScrollView: a button of the default style must not turn its whole row into the button.
        .buttonStyle(.borderless)
        .scrollDismissesKeyboard(.interactively)
    }

    // MARK: Field and scope

    @ViewBuilder
    private var controls: some View {
        if isRegular {
            HStack(spacing: 12) {
                field
                recognitionButton
                SearchScopePicker(scope: $scope)
                    .fixedSize()
            }
            .padding(.horizontal, margin)
            .padding(.top, 8)
            .padding(.bottom, 12)
        } else {
            compactControls
        }
    }

    private var compactControls: some View {
        VStack(spacing: 10) {
            HStack(spacing: 12) {
                field
                if searchActive {
                    Button("cancel") {
                        cancelSearch()
                    }
                } else {
                    recognitionButton
                }
            }
            if searchActive || !request.text.isEmpty {
                SearchScopePicker(scope: $scope)
            }
        }
        .padding(.horizontal, margin)
        .padding(.vertical, 8)
    }

    private var field: some View {
        SearchFieldBar(text: $query, prompt: prompt, focused: $fieldFocused) {
            commit(query)
        }
    }

    private var recognitionButton: some View {
        Button {
            app.open(Route.recognition)
        } label: {
            Image(systemName: "mic.fill")
                .font(Font.body.weight(.semibold))
                .foregroundStyle(Color.white)
                .frame(width: SearchMetrics.fieldHeight, height: SearchMetrics.fieldHeight)
                .glassEffect(Glass.regular.tint(Color.red).interactive(), in: .circle)
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("recognize_music"))
    }

    private var prompt: LocalizedStringKey {
        searchesLibrary ? "search_library" : "search_yt_music"
    }

    private var isRegular: Bool {
        sizeClass == .regular
    }

    private var margin: CGFloat {
        isRegular ? Theme.Spacing.padMargin : Theme.Spacing.listMargin
    }

    // MARK: Pages

    @ViewBuilder
    private var page: some View {
        if request.text.isEmpty {
            landing
        } else if let failure: String = results?.error {
            ContentUnavailableView {
                Label(failure, systemImage: "wifi.exclamationmark")
            } actions: {
                Button("retry") {
                    box.model.retry()
                }
            }
            .padding(.top, SearchMetrics.emptyStateTop)
        } else if searchesLibrary {
            libraryResults
        } else {
            remoteResults
        }
    }

    @ViewBuilder
    private var landing: some View {
        if isRegular {
            if !recents.isEmpty {
                SearchRecentCards(
                    items: recents,
                    margin: margin,
                    onOpen: { item, siblings, anchor in open(item, among: siblings, from: anchor) },
                    onForget: { item in forgetRecent(item) },
                    onClear: { clearRecents() }
                )
            }
            browse(showsHeading: true)
        } else if searchActive && !recents.isEmpty {
            SearchRecentsSection(
                items: recents,
                onOpen: { item, siblings, anchor in open(item, among: siblings, from: anchor) },
                onForget: { item in forgetRecent(item) },
                onClear: { clearRecents() }
            )
        } else {
            browse(showsHeading: false)
        }
    }

    @ViewBuilder
    private func browse(showsHeading: Bool) -> some View {
        if let categories {
            if !categories.isEmpty {
                // YouTube's own section titles ("Moods & moments", "Genres") head the tiles when it sends them.
                if showsHeading && categories.allSatisfy({ (category: BrowseCategory) -> Bool in category.section.isEmpty }) {
                    SectionHeader(title: String(localized: "browse_categories"))
                        // SectionHeader brings the compact margin itself.
                        .padding(.horizontal, margin - Theme.Spacing.margin)
                        .padding(.top, 20)
                        .padding(.bottom, 6)
                }
                SearchCategoriesView(categories: categories, margin: margin)
            } else if !showsHeading || recents.isEmpty {
                ContentUnavailableView {
                    Label("search_yt_music", systemImage: "magnifyingglass")
                }
                .padding(.top, SearchMetrics.emptyStateTop)
            }
        } else {
            progress
        }
    }

    private var progress: some View {
        SkeletonRows(count: 8)
    }

    /// What stands in for a list with nothing in it: the empty state once the answer is in, progress until then.
    /// A filtered search offers all categories; offline, the search only covered the library.
    @ViewBuilder
    private var noResults: some View {
        if isSettled {
            ContentUnavailableView {
                Label("no_results_found", systemImage: "magnifyingglass")
            } description: {
                if !app.isOnline {
                    Text("offline_banner")
                }
            } actions: {
                if request.filter != nil {
                    Button("search_all_categories") {
                        filter = SearchFilterChip.all
                    }
                    .buttonStyle(.glass)
                }
            }
            .padding(.top, SearchMetrics.emptyStateTop)
        } else {
            progress
        }
    }

    @ViewBuilder
    private var libraryResults: some View {
        let libraryHits: [Item] = results?.libraryHits ?? []
        if libraryHits.isEmpty {
            noResults
        } else {
            SearchRowList(
                items: libraryHits,
                siblings: libraryHits,
                onOpen: { item, siblings, anchor in open(item, among: siblings, from: anchor) }
            )
        }
    }

    @ViewBuilder
    private var remoteResults: some View {
        if !isCommitted {
            typingResults
        } else {
            SearchChipsBar(selection: $filter)
            if filter == SearchFilterChip.all {
                allResults
            } else {
                filteredResults
            }
        }
    }

    /// While typing: direct matches, a few library matches, matching earlier queries and completions.
    @ViewBuilder
    private var typingResults: some View {
        let history: [String] = results?.history ?? []
        let suggestions: [String] = results?.suggestions ?? []
        let suggested: [Item] = results?.suggestedItems ?? []
        let library: [Item] = results?.libraryHits ?? []
        let shelves: [Shelf] = results?.shelves ?? []
        if history.isEmpty && suggestions.isEmpty && suggested.isEmpty && library.isEmpty && shelves.isEmpty {
            noResults
        } else {
            if !suggested.isEmpty {
                SearchRowList(
                    items: suggested,
                    siblings: suggested,
                    onOpen: { item, siblings, anchor in open(item, among: siblings, from: anchor) }
                )
            }
            if !library.isEmpty {
                SearchRowList(
                    items: library,
                    siblings: library,
                    onOpen: { item, siblings, anchor in open(item, among: siblings, from: anchor) }
                )
            }
            if !history.isEmpty {
                SearchSuggestionList(
                    suggestions: history,
                    typed: request.text,
                    systemImage: "clock.arrow.circlepath",
                    onPick: { (text: String) in pick(text) },
                    onFill: { (text: String) in fill(text) },
                    onForget: { (text: String) in SearchKt.forgetSearch(query: text) }
                )
            }
            if !suggestions.isEmpty {
                SearchSuggestionList(
                    suggestions: suggestions,
                    typed: request.text,
                    systemImage: "magnifyingglass",
                    onPick: { (text: String) in pick(text) },
                    onFill: { (text: String) in fill(text) }
                )
            }
            if !shelves.isEmpty {
                allResults
            }
        }
    }

    @ViewBuilder
    private var allResults: some View {
        let shelves: [Shelf] = results?.shelves ?? []
        if shelves.isEmpty {
            noResults
        } else {
            ForEach(Array(shelves.enumerated()), id: \.offset) { _, shelf in
                SearchShelfSection(
                    shelf: shelf,
                    onShowAll: showAll(for: shelf),
                    onOpen: { item, siblings, anchor in open(item, among: siblings, from: anchor) }
                )
            }
        }
    }

    @ViewBuilder
    private var filteredResults: some View {
        let items: [Item] = results?.filtered ?? []
        if items.isEmpty {
            noResults
        } else {
            SearchRowList(
                items: items,
                siblings: items,
                onOpen: { item, siblings, anchor in open(item, among: siblings, from: anchor) }
            )
            if results?.hasMore == true {
                // Scrolled into view it asks for the next page, and again for each page that arrives.
                ProgressView()
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 16)
                    .task(id: items.count) {
                        box.model.loadMore()
                    }
            }
        }
    }

    // MARK: State

    /// What is on screen to be answered; a new value is sent to the model.
    private var request: SearchRequest {
        let inLibrary: Bool = searchesLibrary
        let committed: Bool = isCommitted
        return SearchRequest(
            text: trimmed(query),
            isCommitted: committed,
            filter: committed && !inLibrary ? filter.resultFilter : nil,
            inLibrary: inLibrary
        )
    }

    /// Offline, only the library can answer.
    private var searchesLibrary: Bool {
        scope == SearchScopeChoice.library || !app.isOnline
    }

    /// The model has answered what is on screen.
    private var isSettled: Bool {
        guard let results else {
            return false
        }
        return !results.isLoading && results.request == request
    }

    private var isCommitted: Bool {
        let text: String = trimmed(query)
        return !text.isEmpty && trimmed(committedQuery) == text
    }

    private func trimmed(_ text: String) -> String {
        text.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private func showAll(for shelf: Shelf) -> (() -> Void)? {
        guard shelf.items.count > SearchMetrics.previewCount,
              let first: Item = shelf.items.first,
              let chip: SearchFilterChip = SearchFilterChip.chip(for: first)
        else {
            return nil
        }
        return {
            filter = chip
            commit(query)
        }
    }

    // MARK: Actions

    private func commit(_ text: String) {
        fieldFocused = false
        // A link opens what it points to instead of being searched for, as on Android.
        if app.openLink(trimmed(text)) {
            return
        }
        committedQuery = text
    }

    private func pick(_ text: String) {
        query = text
        commit(text)
    }

    /// Puts a completion in the field to type on from, without searching for it.
    private func fill(_ text: String) {
        committedQuery = ""
        query = text + " "
        fieldFocused = true
    }

    private func cancelSearch() {
        fieldFocused = false
        query = ""
        withAnimation(.snappy(duration: 0.2)) {
            searchActive = false
        }
    }

    private func open(_ item: Item, among siblings: [Item], from anchor: MorphAnchor?) {
        SearchKt.rememberSearch(item: item)
        if let route: Route = Route(item) {
            app.open(route, from: anchor)
        } else if LinksKt.parseLink(text: request.text) != nil {
            // The song a pasted link points to.
            app.linkedSong = item
        } else if searchesLibrary {
            // As Android's library search: the matching songs as the queue.
            let songs: [Item] = siblings.filter { $0.kind == ItemKind.song }
            ItemActions.play(item, among: songs)
        } else {
            // As Android's online results: the tapped song's radio.
            ItemActions.playSong(item)
        }
        refreshRecents()
    }

    private func forgetRecent(_ item: Item) {
        SearchKt.forgetRecent(id: item.id)
        withAnimation {
            recents.removeAll { (each: Item) -> Bool in each.id == item.id }
        }
    }

    private func refreshRecents() {
        Task {
            recents = (try? await SearchKt.recentSearches()) ?? []
        }
    }

    private func clearRecents() {
        SearchKt.clearRecentSearches()
        withAnimation {
            recents = []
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
    }
}

/// The in-content search field: unlike `.searchable` it leaves the tab bar and the page alone when focused.
struct SearchFieldBar: View {
    @Binding var text: String
    let prompt: LocalizedStringKey
    let focused: FocusState<Bool>.Binding
    let onSubmit: () -> Void

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass")
                .foregroundStyle(Color.secondary)
            input
            if !text.isEmpty {
                clearButton
            }
        }
        .font(Font.body)
        .padding(.horizontal, 14)
        .frame(height: SearchMetrics.fieldHeight)
        .frame(maxWidth: .infinity)
        .glassEffect(.regular, in: .capsule)
        .contentShape(Capsule())
        .onTapGesture {
            focused.wrappedValue = true
        }
    }

    private var input: some View {
        TextField(text: $text, prompt: Text(prompt)) {
            Text("search")
        }
        .focused(focused)
        .submitLabel(.search)
        .onSubmit {
            onSubmit()
        }
        .autocorrectionDisabled()
        .textInputAutocapitalization(.never)
    }

    private var clearButton: some View {
        Button {
            text = ""
        } label: {
            Image(systemName: "xmark.circle.fill")
                .foregroundStyle(Color.secondary)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("clear_search"))
    }
}

struct SearchChipsBar: View {
    @Binding var selection: SearchFilterChip

    var body: some View {
        ScrollView(.horizontal) {
            GlassEffectContainer(spacing: SearchMetrics.chipGap) {
                HStack(spacing: SearchMetrics.chipGap) {
                    ForEach(SearchFilterChip.allCases, id: \.self) { chip in
                        // Not in an animation: the results below would morph row by row into the new filter's.
                        SearchChipButton(chip: chip, isSelected: chip == selection) {
                            selection = chip
                        }
                    }
                }
                .animation(.snappy(duration: 0.2), value: selection)
            }
        }
        .contentMargins(.horizontal, Theme.Spacing.listMargin, for: .scrollContent)
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
        .padding(.bottom, 8)
    }
}

struct SearchChipButton: View {
    let chip: SearchFilterChip
    let isSelected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            GlassChipLabel(title: Text(chip.title), isSelected: isSelected)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? AccessibilityTraits.isSelected : AccessibilityTraits())
    }
}

// MARK: - Recent searches

struct SearchRecentsSection: View {
    let items: [Item]
    let onOpen: (Item, [Item], MorphAnchor?) -> Void
    let onForget: (Item) -> Void
    let onClear: () -> Void

    /// The header and each item are List rows of their own, for the system swipe actions.
    var body: some View {
        header
            .plainListRow()
        ForEach(items, id: \.id) { (item: Item) in
            VStack(spacing: 0) {
                MorphSource { (slot: MorphSlot) in
                    Button {
                        onOpen(item, items, slot.anchor)
                    } label: {
                        ItemRow(item: item)
                            .padding(.leading, Theme.Spacing.margin)
                            .padding(.trailing, Theme.Spacing.listMargin)
                    }
                    .buttonStyle(.plain)
                    .songAccessibilityActions(item)
                    .itemContextMenu(item, removal: ItemRemoval(title: "remove_from_history") { onForget(item) })
                }
                Divider()
                    .padding(.leading, Theme.Spacing.margin + Theme.Size.rowArtwork + Theme.Spacing.rowTextGap)
            }
            .plainListRow()
            .songSwipeActions(item, onRemove: { onForget(item) }, removeTitle: "remove_from_history")
        }
    }

    private var header: some View {
        HStack(alignment: .firstTextBaseline) {
            Text("recently_searched")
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

/// Regular width: the history as one horizontally scrolling row of cards.
struct SearchRecentCards: View {
    let items: [Item]
    let margin: CGFloat
    let onOpen: (Item, [Item], MorphAnchor?) -> Void
    let onForget: (Item) -> Void
    let onClear: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            header
            ScrollView(.horizontal) {
                LazyHStack(spacing: Theme.Spacing.gridGap) {
                    ForEach(items, id: \.id) { (item: Item) in
                        MorphSource { (slot: MorphSlot) in
                            Button {
                                onOpen(item, items, slot.anchor)
                            } label: {
                                SearchRecentCard(item: item)
                            }
                            .buttonStyle(.plain)
                            .itemContextMenu(item, removal: ItemRemoval(title: "remove_from_history") { onForget(item) })
                        }
                    }
                }
            }
            .contentMargins(.horizontal, margin, for: .scrollContent)
            .scrollIndicators(.hidden)
        }
        .padding(.top, 12)
    }

    private var header: some View {
        HStack(alignment: .firstTextBaseline) {
            Text("recently_searched")
                .font(Theme.Fonts.sectionHeader)
                .lineLimit(1)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 8)
            Button("clear") {
                onClear()
            }
            .font(Theme.Fonts.rowTitle)
        }
        .padding(.horizontal, margin)
    }
}

struct SearchRecentCard: View {
    let item: Item

    var body: some View {
        HStack(spacing: Theme.Spacing.rowTextGap) {
            ItemArtwork(item: item, size: Theme.Size.rowArtwork, radius: Theme.Radius.rowArtwork)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: item.title)
                    .font(Font.subheadline.weight(.semibold))
                    .foregroundStyle(Color.primary)
                    .lineLimit(1)
                if let line: String = searchByLine(item) {
                    Text(verbatim: line)
                        .font(Font.footnote)
                        .foregroundStyle(Color.secondary)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 10)
        .frame(width: SearchMetrics.recentCardWidth, height: SearchMetrics.recentCardHeight)
        .background(Color.secondary.opacity(0.16), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .contentShape(.rect)
    }
}

/// Only who it is by: the artists, or the channel; an artist has none.
private func searchByLine(_ item: Item) -> String? {
    if item.kind == ItemKind.artist {
        return nil
    }
    // An album's subtitle ends with its year; everything else's subtitle is already its artists or channel.
    if item.kind == ItemKind.album {
        let names: [String] = item.artists.map { (artist: ArtistRef) -> String in artist.name }
        return names.isEmpty ? item.artist : names.joined(separator: ", ")
    }
    let line: String? = item.subtitle ?? item.artist
    return line?.isEmpty == false ? line : nil
}

// MARK: - Suggestions

struct SearchSuggestionList: View {
    let suggestions: [String]
    let typed: String
    let systemImage: String
    let onPick: (String) -> Void
    /// Puts the text in the field without searching, from the arrow at the end of the row.
    var onFill: ((String) -> Void)? = nil
    /// Earlier queries: swiped to the left, or from the context menu, the query is forgotten.
    var onForget: ((String) -> Void)? = nil

    /// One List row per suggestion.
    var body: some View {
        ForEach(Array(suggestions.enumerated()), id: \.offset) { _, suggestion in
            VStack(spacing: 0) {
                row(suggestion)
                Divider()
                    .padding(.leading, Theme.Spacing.margin + SearchMetrics.suggestionIconWidth + SearchMetrics.suggestionTextGap)
                    .padding(.trailing, Theme.Spacing.listMargin)
            }
            .plainListRow()
            .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                if let onForget {
                    // Not destructive: the row goes when the history answers.
                    Button {
                        onForget(suggestion)
                    } label: {
                        Label("remove_from_history", systemImage: "trash")
                            .labelStyle(.iconOnly)
                    }
                    .tint(Color.red)
                    .buttonStyle(.automatic)
                    .foregroundStyle(Color.white)
                }
            }
        }
    }
}

extension SearchSuggestionList {
    private func row(_ suggestion: String) -> some View {
        Button {
            onPick(suggestion)
        } label: {
            SearchSuggestionRow(text: suggestion, typed: typed, systemImage: systemImage)
                .padding(.trailing, onFill == nil ? 0 : SearchMetrics.fieldHeight)
        }
        .buttonStyle(.plain)
        .overlay(alignment: .trailing) {
            if let onFill {
                Button {
                    onFill(suggestion)
                } label: {
                    Image(systemName: "arrow.up.left")
                        .font(Font.body)
                        .foregroundStyle(Color.secondary)
                        .frame(width: SearchMetrics.fieldHeight, height: SearchMetrics.suggestionRowHeight)
                        .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .padding(.trailing, Theme.Spacing.listMargin - 12)
                .accessibilityLabel(Text("search_fill_in"))
            }
        }
        .contextMenu {
            if let onForget {
                Button(role: .destructive) {
                    onForget(suggestion)
                } label: {
                    DestructiveLabel("remove_from_history", systemImage: "trash")
                }
            }
        }
        .accessibilityActions {
            if let onForget {
                Button("remove_from_history") {
                    onForget(suggestion)
                }
            }
        }
    }
}

/// A completion with the typed part in the primary colour and the rest in grey.
struct SearchSuggestionRow: View {
    let text: String
    let typed: String
    let systemImage: String

    var body: some View {
        HStack(spacing: SearchMetrics.suggestionTextGap) {
            Image(systemName: systemImage)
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
    let onOpen: (Item, [Item], MorphAnchor?) -> Void

    /// The header and each result are List rows of their own.
    var body: some View {
        header
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, Theme.Spacing.margin)
            .padding(.top, 20)
            .padding(.bottom, 6)
            .plainListRow()
        SearchRowList(
            items: Array(shelf.items.prefix(SearchMetrics.previewCount)),
            siblings: shelf.items,
            onOpen: onOpen
        )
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
    let onOpen: (Item, [Item], MorphAnchor?) -> Void

    @Environment(PlayerModel.self) private var player: PlayerModel

    /// One List row per result.
    var body: some View {
        ForEach(Array(items.enumerated()), id: \.offset) { _, item in
            VStack(spacing: 0) {
                MorphSource { (slot: MorphSlot) in
                    Button {
                        onOpen(item, siblings, slot.anchor)
                    } label: {
                        SearchResultRow(item: item)
                    }
                    .buttonStyle(.plain)
                    .accessibilityValue(SongRowState.value(item, isCurrent: item.kind == ItemKind.song && player.currentID == item.id, player: player))
                    .songAccessibilityActions(item)
                    .itemContextMenu(item)
                }
                Divider()
                    .padding(.leading, Theme.Spacing.margin + Theme.Size.mediumRowArtwork + SearchMetrics.resultTextGap)
            }
            .plainListRow()
            .songSwipeActions(item)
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
                .playingMark(item, radius: Theme.Radius.rowArtwork)
            labels
            Spacer(minLength: 8)
            accessory
        }
        .padding(.leading, Theme.Spacing.margin)
        .padding(.trailing, Theme.Spacing.listMargin)
        .frame(minHeight: Theme.Size.searchRowHeight)
        .contentShape(.rect)
        .offlineDimmed(item)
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

    private var detailLine: String? {
        searchByLine(item)
    }
}

// MARK: - Browse categories

/// The mood and genre tiles under YouTube's section titles, in as many columns as the width allows.
struct SearchCategoriesView: View {
    let categories: [BrowseCategory]
    let margin: CGFloat

    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @State private var width: CGFloat = 0

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(sections.enumerated()), id: \.offset) { _, section in
                if !section.title.isEmpty {
                    SectionHeader(title: section.title)
                        // SectionHeader brings the compact margin itself.
                        .padding(.horizontal, margin - Theme.Spacing.margin)
                        .padding(.top, 20)
                        .padding(.bottom, 6)
                }
                grid(section.items)
            }
        }
        .onGeometryChange(
            for: CGFloat.self,
            of: { (proxy: GeometryProxy) -> CGFloat in proxy.size.width },
            action: { (now: CGFloat) in width = now }
        )
    }

    private func grid(_ items: [BrowseCategory]) -> some View {
        LazyVGrid(
            columns: Array(repeating: GridItem(.flexible(), spacing: gap), count: columns),
            spacing: gap
        ) {
            ForEach(items, id: \.id) { (category: BrowseCategory) in
                // A plain button: a NavigationLink in a List row can take the whole row's tap.
                Button {
                    app.open(Route.category(id: category.id, title: category.title))
                } label: {
                    SearchCategoryTile(category: category)
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, margin)
        .padding(.top, 8)
        .padding(.bottom, 16)
    }

    /// Neighbouring categories of the same section, in order.
    private var sections: [(title: String, items: [BrowseCategory])] {
        var grouped: [(title: String, items: [BrowseCategory])] = []
        for category: BrowseCategory in categories {
            if let last: (title: String, items: [BrowseCategory]) = grouped.last, last.title == category.section {
                grouped[grouped.count - 1].items.append(category)
            } else {
                grouped.append((title: category.section, items: [category]))
            }
        }
        return grouped
    }

    /// By the width on offer, not the device: 2 in a phone-sized column, 3 in a narrow window, 5 on a full iPad.
    private var columns: Int {
        if width <= 0 {
            return sizeClass == .regular ? 3 : 2
        }
        if width < 500 {
            return 2
        }
        return width < 900 ? 3 : 5
    }

    private var gap: CGFloat {
        columns > 2 ? SearchMetrics.wideTileGap : SearchMetrics.tileGap
    }
}

struct SearchCategoryTile: View {
    let category: BrowseCategory

    var body: some View {
        // Dark text on the pale colours, where white is hard to read.
        let pale: Bool = Self.luminance(category.colorHex) > 0.62
        let ink: Color = pale ? Color.black : Color.white
        return Color(hex: category.colorHex)
            .aspectRatio(SearchMetrics.tileAspect, contentMode: .fit)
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
                    .foregroundStyle(ink.opacity(0.16))
                    .rotationEffect(.degrees(-14))
                    .offset(x: -6, y: 10)
                    .accessibilityHidden(true)
            }
            .overlay(alignment: .bottomLeading) {
                Text(verbatim: category.title)
                    .font(Font.headline.bold())
                    .foregroundStyle(ink.opacity(pale ? 0.85 : 1))
                    .lineLimit(2)
                    .multilineTextAlignment(.leading)
                    .padding(SearchMetrics.tileLabelInset)
            }
            .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.searchTile, style: .continuous))
            .contentShape(.rect)
    }

    private static func luminance(_ hex: Int64) -> Double {
        let red: Double = Double((hex >> 16) & 0xFF) / 255.0
        let green: Double = Double((hex >> 8) & 0xFF) / 255.0
        let blue: Double = Double(hex & 0xFF) / 255.0
        return 0.2126 * red + 0.7152 * green + 0.0722 * blue
    }
}

struct CategoryView: View {
    let id: String
    let title: String

    @Environment(AppModel.self) private var app: AppModel
    /// A newer load of a page first shown from the cache.
    @State private var refreshed: [Shelf]?

    var body: some View {
        let cached: [Shelf]? = app.cachedPage(cacheKey) as? [Shelf]
        Loader(
            load: { () async throws -> [Shelf] in
                try await fetch()
            },
            content: { (loaded: [Shelf]) in
                let shelves: [Shelf] = refreshed ?? loaded
                if shelves.isEmpty {
                    ContentUnavailableView {
                        Label("no_results_found", systemImage: "music.note.list")
                    }
                } else {
                    ScrollView {
                        ShelfList(shelves: shelves).padding(.vertical)
                    }
                }
            },
            initial: cached
        )
        .task {
            // A page shown from the cache loads again behind it; a failed or empty load keeps what is shown.
            if cached != nil, let shelves: [Shelf] = try? await fetch(), !shelves.isEmpty {
                refreshed = shelves
            }
        }
        .navigationTitle(Text(verbatim: title))
        .navigationBarTitleDisplayMode(.large)
    }

    private var cacheKey: String {
        "category:" + id
    }

    private func fetch() async throws -> [Shelf] {
        let generation: String = app.reloadKey
        let shelves: [Shelf] = try await ExploreKt.category(id: id)
        if !shelves.isEmpty {
            app.cachePage(cacheKey, shelves, under: generation)
        }
        return shelves
    }
}

// MARK: - Add songs

/// Songs, albums and playlists from YouTube Music (the library when offline), with completions while typing;
/// a song is added with its plus button, an album or playlist opens on its songs.
struct AddSongsSheet: View {
    let playlistId: String

    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var query: String = ""
    @State private var committed: String = ""
    /// The songs in the playlist, checked; changed at once by the rows' buttons.
    @State private var added: Set<String>
    /// Shown before anything is typed: the listening history, latest first.
    @State private var recent: [Item] = []
    @State private var box: ScreenBox<SearchModel> = ScreenBox<SearchModel> { SearchModel() }
    @State private var results: SearchState? = nil
    /// The summary has only a few songs; this model pages the rest.
    @State private var songsBox: ScreenBox<SearchModel> = ScreenBox<SearchModel> { SearchModel() }
    @State private var songResults: SearchState? = nil

    init(playlistId: String, present: Set<String>) {
        self.playlistId = playlistId
        _added = State(initialValue: present)
    }

    var body: some View {
        NavigationStack {
            List {
                if typed.isEmpty && committed.isEmpty {
                    Section("recently_played") {
                        ForEach(recent, id: \.id) { (item: Item) in
                            AddSongRow(item: item, playlistId: playlistId, added: $added)
                        }
                    }
                } else if isTyping {
                    SearchSuggestionList(
                        suggestions: results?.suggestions ?? [],
                        typed: typed,
                        systemImage: "magnifyingglass",
                        onPick: { (text: String) in
                            query = text
                            committed = text
                        },
                        onFill: { (text: String) in query = text }
                    )
                } else {
                    ForEach(items, id: \.id) { (item: Item) in
                        row(item)
                    }
                    if settledSongs?.hasMore == true {
                        ProgressView()
                            .frame(maxWidth: .infinity)
                            .task(id: items.count) {
                                songsBox.model.loadMore()
                            }
                    }
                }
            }
            .listStyle(.plain)
            .overlay {
                if isLoading {
                    ProgressView()
                } else if !isTyping && !committed.isEmpty && items.isEmpty {
                    ContentUnavailableView.search(text: committed)
                }
            }
            .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always))
            .onSubmit(of: .search) {
                committed = typed
            }
            .navigationTitle(Text("add_songs"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                Button(role: .confirm) {
                    dismiss()
                }
            }
        }
        .onChange(of: request, initial: true) { _, request in
            box.model.search(request: request)
            if let songsRequest {
                songsBox.model.search(request: songsRequest)
            }
        }
        .task {
            for await state in box.model.state {
                results = state
            }
        }
        .task {
            for await state in songsBox.model.state {
                songResults = state
            }
        }
        .task {
            for await songs in LibraryKt.libraryItems(kind: LibraryKind.history) {
                recent = Array(songs.prefix(50))
            }
        }
    }

    private var typed: String { query.trimmingCharacters(in: .whitespaces) }

    /// Text in the field that is not what the list answers.
    private var isTyping: Bool { !typed.isEmpty && typed != committed }

    private var request: SearchRequest {
        let offline: Bool = !app.isOnline
        let text: String = isTyping ? typed : committed
        return SearchRequest(text: text, isCommitted: !isTyping && !text.isEmpty, filter: nil, inLibrary: offline)
    }

    /// Online and confirmed: the same text for songs only.
    private var songsRequest: SearchRequest? {
        guard request.isCommitted && !request.inLibrary else { return nil }
        return SearchRequest(text: request.text, isCommitted: true, filter: SearchResultFilter.songs, inLibrary: false)
    }

    private var settledSongs: SearchState? {
        guard let songResults, let songsRequest, songResults.request == songsRequest else { return nil }
        return songResults
    }

    private var settled: SearchState? {
        guard let results, results.request == request else { return nil }
        return results
    }

    private var isLoading: Bool {
        !isTyping && !committed.isEmpty && (settled == nil || settled?.isLoading == true)
    }

    private var items: [Item] {
        guard let settled else { return [] }
        let all: [Item] = request.inLibrary
            ? settled.libraryHits
            : settled.shelves.flatMap { (shelf: Shelf) -> [Item] in shelf.items } + (settledSongs?.filtered ?? [])
        var seen: Set<String> = []
        return all.filter { (item: Item) -> Bool in
            [ItemKind.song, ItemKind.album, ItemKind.playlist].contains(item.kind) && seen.insert(item.id).inserted
        }
    }

    @ViewBuilder
    private func row(_ item: Item) -> some View {
        if item.kind == ItemKind.song {
            AddSongRow(item: item, playlistId: playlistId, added: $added)
        } else {
            NavigationLink {
                AddSongsSource(item: item, playlistId: playlistId, added: $added)
            } label: {
                AddSongLabel(item: item)
            }
            .listRowInsets(AddSongRow.insets)
        }
    }
}

/// An album's or playlist's songs, for the Add Songs sheet.
private struct AddSongsSource: View {
    let item: Item
    let playlistId: String
    @Binding var added: Set<String>

    var body: some View {
        let isAlbum: Bool = item.kind == ItemKind.album
        DetailLoader(
            kind: item.kind,
            id: item.id,
            make: { isAlbum ? AlbumModel(browseId: item.id) as DetailModel : PlaylistModel(playlistId: item.id) as DetailModel }
        ) { (detail: Detail, _: DetailState, _: DetailModel) in
            List {
                ForEach(Array(detail.tracks.enumerated()), id: \.offset) { _, track in
                    AddSongRow(item: track, playlistId: playlistId, added: $added)
                }
            }
            .listStyle(.plain)
        }
        .navigationTitle(Text(verbatim: item.title))
        .navigationBarTitleDisplayMode(.inline)
    }
}

private struct AddSongLabel: View {
    let item: Item

    var body: some View {
        HStack(spacing: 12) {
            ItemArtwork(item: item, size: Theme.Size.rowArtwork, radius: Theme.Radius.rowArtwork)
            VStack(alignment: .leading, spacing: 1) {
                Text(verbatim: item.title)
                    .font(Font.subheadline)
                    .lineLimit(1)
                if let line: String = searchByLine(item) {
                    Text(verbatim: line)
                        .font(Font.caption)
                        .foregroundStyle(Color.secondary)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 8)
        }
    }
}

private struct AddSongRow: View {
    static let insets: EdgeInsets = EdgeInsets(top: 6, leading: 16, bottom: 6, trailing: 16)

    let item: Item
    let playlistId: String
    @Binding var added: Set<String>

    var body: some View {
        let isAdded: Bool = added.contains(item.id)
        HStack {
            AddSongLabel(item: item)
            Button {
                toggle(isAdded)
            } label: {
                Image(systemName: isAdded ? "checkmark.circle.fill" : "plus.circle")
                    .font(Font.title2)
                    .foregroundStyle(Theme.accent)
                    .contentTransition(.symbolEffect(.replace))
            }
            .buttonStyle(.borderless)
            .accessibilityLabel(Text(isAdded ? LocalizedStringKey("in_this_playlist") : LocalizedStringKey("add")))
        }
        .listRowInsets(Self.insets)
    }

    /// Adds the song, or takes it out again (its first entry, should it be in twice); undone when that fails.
    private func toggle(_ isAdded: Bool) {
        if isAdded {
            added.remove(item.id)
        } else {
            added.insert(item.id)
        }
        Task {
            let done: Bool
            if isAdded {
                done = (try? await DetailKt.removeSongFromPlaylist(playlistId: playlistId, songId: item.id)) != nil
            } else {
                done = (try? await LibraryActionsKt.addToPlaylist(playlistId: playlistId, songs: [item], skipDuplicates: false)) != nil
            }
            if !done {
                if isAdded {
                    added.insert(item.id)
                } else {
                    added.remove(item.id)
                }
            }
        }
    }
}
