import Shared
import SwiftUI

/// Library measurements from library_search.md that the shared theme does not carry.
private enum LibraryMetrics {
    static let pinnedMinimum: CGFloat = 104
    static let pinnedMaximum: CGFloat = 150
    static let pinnedGap: CGFloat = 17
    static let pinnedRowGap: CGFloat = 12
    static let pinnedRadius: CGFloat = 9
    static let pinnedCaptionGap: CGFloat = 6
    static let titleToPinned: CGFloat = 26
    static let pinnedToCategories: CGFloat = 14
    /// One icon slot of the two-icon glass capsule (104 x 44).
    static let capsuleSlot: CGFloat = 52
    static let categoryIconWidth: CGFloat = 28
    static let categoryIconGap: CGFloat = 10
    static let coverSize: CGFloat = 180
    static let coverGap: CGFloat = 10
    static let coverDot: CGFloat = 7
    static let coverDotGap: CGFloat = 9
    /// Extra space above and below a 60 pt playlist row, for the 76 pt pitch.
    static let playlistRowInset: CGFloat = 4
}

// MARK: - Library root

/// The Library tab: pinned items, the category rows and the recently added grid.
struct LibraryView: View {
    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?

    @State private var pinned: [Item] = []
    @State private var recent: [Item] = []
    /// Pins taken off in this session; the sample library itself is not changed.
    @State private var unpinned: Set<String> = []
    @State private var editing: Bool = false
    @State private var showNewPlaylist: Bool = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                LibraryTitleRow(
                    editing: $editing,
                    showNewPlaylist: $showNewPlaylist,
                    canResetPins: !unpinned.isEmpty,
                    resetPins: { resetPins() }
                )
                .padding(.horizontal, margin)
                pinnedGrid
                LibraryCategoryList(editing: editing)
                    .padding(.horizontal, margin)
                    .padding(.top, LibraryMetrics.pinnedToCategories)
                recentSection
            }
            .padding(.bottom, Theme.Spacing.section)
        }
        .scrollEdgeEffectStyle(.soft, for: .top)
        // Runs on every appearance, so that changes made on pushed pages show up on return.
        .task {
            await load()
        }
        .navigationTitle("filter_library")
        // The title is drawn in the content so that the buttons share its line.
        .toolbar(.hidden, for: .navigationBar)
        .sheet(isPresented: $showNewPlaylist) {
            LibraryNewPlaylistSheet(onCreated: { (created: Item) in
                playlistCreated(created)
            })
            .environment(app)
            .environment(player)
        }
    }

    private var margin: CGFloat {
        sizeClass == .regular ? Theme.Spacing.padMargin : Theme.Spacing.listMargin
    }

    private var shownPins: [Item] {
        pinned.filter { (item: Item) -> Bool in !unpinned.contains(item.id) }
    }

    @ViewBuilder
    private var pinnedGrid: some View {
        let pins: [Item] = shownPins
        if !pins.isEmpty {
            LazyVGrid(
                columns: [GridItem(
                    .adaptive(minimum: LibraryMetrics.pinnedMinimum, maximum: LibraryMetrics.pinnedMaximum),
                    spacing: LibraryMetrics.pinnedGap,
                    alignment: .top
                )],
                alignment: .leading,
                spacing: LibraryMetrics.pinnedRowGap
            ) {
                ForEach(Array(pins.enumerated()), id: \.offset) { _, item in
                    pinnedButton(item)
                }
            }
            .padding(.horizontal, margin)
            .padding(.top, LibraryMetrics.titleToPinned)
        }
    }

    private func pinnedButton(_ item: Item) -> some View {
        Button {
            pinnedTapped(item)
        } label: {
            LibraryPinnedCell(item: item, editing: editing)
        }
        .buttonStyle(.plain)
        .contextMenu {
            Button {
                unpin(item)
            } label: {
                Label("unpin", systemImage: "pin.slash")
            }
            ItemMenu(item: item, app: app, player: player)
        }
    }

    @ViewBuilder
    private var recentSection: some View {
        if !recent.isEmpty {
            VStack(alignment: .leading, spacing: Theme.Spacing.headerToContent) {
                Text(verbatim: "Recently added")
                    .font(Theme.Fonts.sectionHeader)
                    .foregroundStyle(.primary)
                    .accessibilityAddTraits(.isHeader)
                    .padding(.horizontal, margin)
                LibraryGrid(items: recent, regular: sizeClass == .regular)
            }
            .padding(.top, Theme.Spacing.section)
        }
    }

    private func pinnedTapped(_ item: Item) {
        if editing {
            unpin(item)
        } else if let route: Route = Route(item) {
            app.open(route)
        } else {
            ItemActions.play(item, among: [item])
        }
    }

    private func unpin(_ item: Item) {
        withAnimation {
            _ = unpinned.insert(item.id)
        }
    }

    private func resetPins() {
        withAnimation {
            unpinned = []
        }
    }

    private func playlistCreated(_ created: Item) {
        Task {
            await load()
        }
        app.open(Route.playlist(created.id))
    }

    private func load() async {
        let overview: LibraryOverview? = try? await BrowseKt.libraryOverview()
        if let overview {
            pinned = overview.pinned
            recent = overview.recentlyAdded
        }
    }
}

/// "Library" in the large-title style with the new-playlist / more capsule and the account button.
struct LibraryTitleRow: View {
    @Binding var editing: Bool
    @Binding var showNewPlaylist: Bool
    let canResetPins: Bool
    let resetPins: () -> Void

    @Environment(\.colorScheme) private var colorScheme: ColorScheme

    var body: some View {
        HStack(alignment: .center, spacing: Theme.Spacing.buttonGap) {
            Text("filter_library")
                .font(Theme.Fonts.largeTitle)
                .foregroundStyle(colorScheme == .dark ? Color.white : Color(white: 0.2))
                .lineLimit(1)
                .minimumScaleFactor(0.7)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 0)
            if editing {
                doneButton
            } else {
                capsule
            }
            AccountButton()
        }
        .frame(minHeight: Theme.Size.avatar)
    }

    private var doneButton: some View {
        Button {
            withAnimation {
                editing = false
            }
        } label: {
            Image(systemName: "checkmark")
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(Color.white)
                .frame(width: Theme.Size.glassButton, height: Theme.Size.glassButton)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .glassEffect(.regular.tint(Theme.accent).interactive(), in: .circle)
        .accessibilityLabel(Text(verbatim: "Done"))
    }

    private var capsule: some View {
        HStack(spacing: 0) {
            Button {
                showNewPlaylist = true
            } label: {
                slot("text.badge.plus")
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text("create_playlist"))
            Menu {
                menuItems
            } label: {
                slot("ellipsis")
            }
            .accessibilityLabel(Text(verbatim: "More"))
        }
        .foregroundStyle(.primary)
        .glassEffect(.regular.interactive(), in: .capsule)
    }

    private func slot(_ systemImage: String) -> some View {
        Image(systemName: systemImage)
            .font(.system(size: 19, weight: .medium))
            .frame(width: LibraryMetrics.capsuleSlot, height: Theme.Size.glassButton)
            .contentShape(.rect)
    }

    @ViewBuilder
    private var menuItems: some View {
        Button {
            withAnimation {
                editing = true
            }
        } label: {
            Label("edit", systemImage: "pencil")
        }
        Button {
            showNewPlaylist = true
        } label: {
            Label("create_playlist", systemImage: "text.badge.plus")
        }
        if canResetPins {
            Button {
                resetPins()
            } label: {
                Label {
                    Text(verbatim: "Reset pins")
                } icon: {
                    Image(systemName: "pin")
                }
            }
        }
    }
}

/// One pinned item: artwork (a circle for artists) over a centred one-line caption.
struct LibraryPinnedCell: View {
    let item: Item
    let editing: Bool

    @Environment(\.colorScheme) private var colorScheme: ColorScheme

    var body: some View {
        VStack(spacing: LibraryMetrics.pinnedCaptionGap) {
            ItemArtwork(item: item, size: nil, radius: LibraryMetrics.pinnedRadius)
                .shadow(color: Theme.cardShadow(colorScheme), radius: 6, x: 0, y: 2)
                .overlay(alignment: .topLeading) {
                    if editing {
                        removeBadge
                    }
                }
            Text(verbatim: item.title)
                .font(Theme.Fonts.caption)
                .foregroundStyle(.primary)
                .lineLimit(1)
                .frame(maxWidth: .infinity)
        }
        .contentShape(.rect)
    }

    private var removeBadge: some View {
        Image(systemName: "minus.circle.fill")
            .font(.title3)
            .symbolRenderingMode(.palette)
            .foregroundStyle(Color.white, Color.red)
            .offset(x: -6, y: -6)
            .accessibilityLabel(Text("unpin"))
    }
}

/// The category rows of the Library root. While editing, each row toggles whether it is shown.
struct LibraryCategoryList: View {
    var editing: Bool = false

    /// Comma-separated keys of the categories the user has switched off.
    @AppStorage("library.hiddenCategories") private var hiddenKeys: String = ""

    var body: some View {
        VStack(spacing: 0) {
            ForEach(shownKinds, id: \.self) { (kind: LibraryKind) in
                row(kind)
            }
        }
    }

    private var hidden: Set<String> {
        Set<String>(hiddenKeys.split(separator: ",").map { (part: Substring) -> String in String(part) })
    }

    private var shownKinds: [LibraryKind] {
        if editing {
            return LibraryListView.allKinds
        }
        let off: Set<String> = hidden
        return LibraryListView.allKinds.filter { (kind: LibraryKind) -> Bool in
            !off.contains(LibraryListView.key(kind))
        }
    }

    private func row(_ kind: LibraryKind) -> some View {
        VStack(spacing: 0) {
            if editing {
                Button {
                    toggle(kind)
                } label: {
                    LibraryCategoryEditRow(
                        title: LibraryListView.title(kind),
                        systemImage: LibraryListView.symbol(kind),
                        isOn: !hidden.contains(LibraryListView.key(kind))
                    )
                }
                .buttonStyle(.plain)
            } else {
                NavigationLink(value: Route.library(kind)) {
                    CategoryRow(title: LibraryListView.title(kind), systemImage: LibraryListView.symbol(kind))
                }
                .buttonStyle(.plain)
            }
            Divider()
                .padding(.leading, LibraryMetrics.categoryIconWidth + LibraryMetrics.categoryIconGap)
        }
    }

    private func toggle(_ kind: LibraryKind) {
        var off: Set<String> = hidden
        let key: String = LibraryListView.key(kind)
        if off.contains(key) {
            off.remove(key)
        } else {
            off.insert(key)
        }
        hiddenKeys = off.sorted().joined(separator: ",")
    }
}

/// A category row in edit mode: a check mark instead of the chevron.
struct LibraryCategoryEditRow: View {
    let title: String
    let systemImage: String
    let isOn: Bool

    var body: some View {
        HStack(spacing: LibraryMetrics.categoryIconGap) {
            Image(systemName: systemImage)
                .font(.title3)
                .frame(width: LibraryMetrics.categoryIconWidth)
            Text(verbatim: title)
                .font(Theme.Fonts.rowTitle)
            Spacer(minLength: 8)
            Image(systemName: isOn ? "checkmark.circle.fill" : "circle")
                .font(.title3)
                .foregroundStyle(isOn ? Theme.accent : Color.secondary)
        }
        .foregroundStyle(isOn ? Color.primary : Color.secondary)
        .frame(minHeight: Theme.Size.categoryRowHeight)
        .contentShape(.rect)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}

// MARK: - Category pages

enum LibraryLayout: String {
    case list
    case grid
}

enum LibrarySort: String {
    /// The order the library returns, which is newest first.
    case recent
    case title
    case artist
    case year

    var titleKey: LocalizedStringKey {
        switch self {
        case .recent: return "sort_by_create_date"
        case .title: return "sort_by_name"
        case .artist: return "sort_by_artist"
        case .year: return "sort_by_year"
        }
    }
}

/// The items under one index letter.
struct LibrarySection {
    let letter: String
    let items: [Item]
}

/// One library category: playlists, artists, albums, liked songs, downloads or history.
/// Also the root of the sidebar-only tabs on iPad.
struct LibraryListView: View {
    let kind: LibraryKind

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?

    @AppStorage private var layout: LibraryLayout
    @AppStorage private var sort: LibrarySort

    @State private var items: [Item] = []
    @State private var loaded: Bool = false
    /// Rows taken out in this session (delete, clear); the sample library itself is not changed.
    @State private var removed: Set<String> = []
    @State private var query: String = ""
    @State private var editMode: EditMode = .inactive
    @State private var showNewPlaylist: Bool = false
    @State private var confirmClear: Bool = false

    init(kind: LibraryKind) {
        self.kind = kind
        let key: String = LibraryListView.key(kind)
        _layout = AppStorage(wrappedValue: LibraryListView.defaultLayout(kind), "library.layout." + key)
        _sort = AppStorage(wrappedValue: LibraryListView.defaultSort(kind), "library.sort." + key)
    }

    // MARK: Per-kind facts

    static let allKinds: [LibraryKind] = [
        LibraryKind.playlists,
        LibraryKind.artists,
        LibraryKind.albums,
        LibraryKind.songs,
        LibraryKind.downloaded,
        LibraryKind.history,
    ]

    static func title(_ kind: LibraryKind) -> String {
        switch kind {
        case .playlists: return String(localized: "playlists")
        case .artists: return String(localized: "artists")
        case .albums: return String(localized: "albums")
        case .songs: return String(localized: "songs")
        case .downloaded: return String(localized: "filter_downloaded")
        case .history: return String(localized: "history")
        }
    }

    static func symbol(_ kind: LibraryKind) -> String {
        switch kind {
        case .playlists: return "music.note.list"
        case .artists: return "music.microphone"
        case .albums: return "square.stack"
        case .songs: return "music.note"
        case .downloaded: return "arrow.down.circle"
        case .history: return "clock"
        }
    }

    /// A stable name for stored preferences.
    static func key(_ kind: LibraryKind) -> String {
        switch kind {
        case .playlists: return "playlists"
        case .artists: return "artists"
        case .albums: return "albums"
        case .songs: return "songs"
        case .downloaded: return "downloaded"
        case .history: return "history"
        }
    }

    static func emptyText(_ kind: LibraryKind) -> String {
        switch kind {
        case .playlists: return String(localized: "library_playlist_empty")
        case .artists: return String(localized: "library_artist_empty")
        case .albums: return String(localized: "library_album_empty")
        case .songs: return String(localized: "library_song_empty")
        case .downloaded: return "Downloaded songs will show up here"
        case .history: return "Songs you play will show up here"
        }
    }

    static func defaultLayout(_ kind: LibraryKind) -> LibraryLayout {
        switch kind {
        case .albums: return LibraryLayout.grid
        case .playlists, .artists, .songs, .downloaded, .history: return LibraryLayout.list
        }
    }

    static func defaultSort(_ kind: LibraryKind) -> LibrarySort {
        switch kind {
        case .playlists, .history: return LibrarySort.recent
        case .artists, .albums, .songs, .downloaded: return LibrarySort.title
        }
    }

    static func sortOptions(_ kind: LibraryKind) -> [LibrarySort] {
        switch kind {
        case .playlists: return [LibrarySort.recent, LibrarySort.title]
        case .artists: return [LibrarySort.title]
        case .albums: return [LibrarySort.title, LibrarySort.artist, LibrarySort.year, LibrarySort.recent]
        case .songs, .downloaded: return [LibrarySort.title, LibrarySort.artist, LibrarySort.recent]
        case .history: return [LibrarySort.recent]
        }
    }

    private var isSongKind: Bool {
        switch kind {
        case .songs, .downloaded, .history: return true
        case .playlists, .artists, .albums: return false
        }
    }

    private var hasLayoutChoice: Bool { !isSongKind }

    private var hasSortChoice: Bool { LibraryListView.sortOptions(kind).count > 1 }

    /// A-Z sections for artists and songs while they are in alphabetical order.
    private var isSectioned: Bool {
        guard sort == LibrarySort.title || sort == LibrarySort.artist else { return false }
        switch kind {
        case .artists, .songs, .downloaded: return true
        case .playlists, .albums, .history: return false
        }
    }

    private var isPlaylists: Bool {
        switch kind {
        case .playlists: return true
        case .artists, .albums, .songs, .downloaded, .history: return false
        }
    }

    private var isLikedSongs: Bool {
        switch kind {
        case .songs: return true
        case .playlists, .artists, .albums, .downloaded, .history: return false
        }
    }

    /// The question asked before everything is cleared; nil where there is nothing to clear.
    private var clearQuestion: LocalizedStringKey? {
        switch kind {
        case .history: return "clear_listen_history_confirm"
        case .downloaded: return "clear_downloads_dialog"
        case .playlists, .artists, .albums, .songs: return nil
        }
    }

    private var clearTitle: LocalizedStringKey {
        switch kind {
        case .downloaded: return "clear_all_downloads"
        case .playlists, .artists, .albums, .songs, .history: return "clear_listen_history"
        }
    }

    private var margin: CGFloat {
        sizeClass == .regular ? Theme.Spacing.padMargin : Theme.Spacing.listMargin
    }

    // MARK: Body

    var body: some View {
        content
            .navigationTitle(Text(verbatim: LibraryListView.title(kind)))
            .navigationBarTitleDisplayMode(.large)
            .searchable(text: $query, prompt: Text("search"))
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    toolbarButtons
                }
            }
            // Liked songs follow the favourites; every kind reloads when the page comes back.
            .task(id: isLikedSongs ? player.favouriteIds : Set<String>()) {
                await load()
            }
            .sheet(isPresented: $showNewPlaylist) {
                LibraryNewPlaylistSheet(onCreated: { (created: Item) in
                    playlistCreated(created)
                })
                .environment(app)
                .environment(player)
            }
            .confirmationDialog(
                Text(clearQuestion ?? "clear"),
                isPresented: $confirmClear,
                titleVisibility: .visible
            ) {
                Button(role: .destructive) {
                    clearAll()
                } label: {
                    Text(clearTitle)
                }
            }
    }

    @ViewBuilder
    private var content: some View {
        let shown: [Item] = visible
        if !loaded {
            ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if shown.isEmpty {
            emptyState
        } else if hasLayoutChoice && layout == LibraryLayout.grid && !editMode.isEditing {
            ScrollView {
                LibraryGrid(items: shown, regular: sizeClass == .regular)
                    .padding(.vertical, 8)
            }
        } else {
            list(shown)
        }
    }

    @ViewBuilder
    private var emptyState: some View {
        if query.trimmingCharacters(in: .whitespaces).isEmpty {
            ContentUnavailableView(LibraryListView.emptyText(kind), systemImage: LibraryListView.symbol(kind))
        } else {
            ContentUnavailableView.search(text: query)
        }
    }

    private func list(_ shown: [Item]) -> some View {
        List {
            if isSongKind {
                LibraryPlayButtons(items: shown)
                    .listRowInsets(EdgeInsets(top: 8, leading: margin, bottom: 8, trailing: margin))
                    .listRowSeparator(.hidden)
            }
            if isSectioned {
                ForEach(sections(shown), id: \.letter) { (section: LibrarySection) in
                    Section {
                        rows(section.items, siblings: shown)
                    } header: {
                        Text(verbatim: section.letter)
                            .font(Theme.Fonts.headline)
                            .foregroundStyle(.secondary)
                            .padding(.leading, Theme.Spacing.listMargin)
                    }
                    .sectionIndexLabel(Text(verbatim: section.letter))
                }
            } else {
                rows(shown, siblings: shown)
            }
        }
        .listStyle(.plain)
        .listSectionIndexVisibility(isSectioned ? Visibility.visible : Visibility.hidden)
        .environment(\.editMode, $editMode)
    }

    private func rows(_ group: [Item], siblings: [Item]) -> some View {
        ForEach(Array(group.enumerated()), id: \.offset) { _, item in
            LibraryRowButton(item: item, siblings: siblings, artworkSize: rowArtwork)
                .listRowInsets(rowInsets)
                .deleteDisabled(item.id == likedSongsID)
        }
        .onDelete { (offsets: IndexSet) in
            remove(offsets, from: group)
        }
    }

    private var rowArtwork: CGFloat {
        isPlaylists ? Theme.Size.playlistRowArtwork : Theme.Size.rowArtwork
    }

    private var rowInsets: EdgeInsets {
        let vertical: CGFloat = isPlaylists ? LibraryMetrics.playlistRowInset : 0
        return EdgeInsets(top: vertical, leading: margin, bottom: vertical, trailing: margin)
    }

    // MARK: Toolbar

    @ViewBuilder
    private var toolbarButtons: some View {
        if editMode.isEditing {
            Button(role: .confirm) {
                withAnimation {
                    editMode = EditMode.inactive
                }
            }
        } else {
            if hasLayoutChoice || hasSortChoice {
                filterMenu
            }
            moreMenu
        }
    }

    private var filterMenu: some View {
        Menu {
            if hasLayoutChoice {
                Picker(selection: $layout) {
                    Label {
                        Text(verbatim: "List")
                    } icon: {
                        Image(systemName: "list.bullet")
                    }
                    .tag(LibraryLayout.list)
                    Label {
                        Text(verbatim: "Grid")
                    } icon: {
                        Image(systemName: "square.grid.2x2")
                    }
                    .tag(LibraryLayout.grid)
                } label: {
                    Text(verbatim: "View")
                }
                .pickerStyle(.palette)
            }
            if hasSortChoice {
                Picker(selection: $sort) {
                    ForEach(LibraryListView.sortOptions(kind), id: \.self) { (option: LibrarySort) in
                        Text(option.titleKey).tag(option)
                    }
                } label: {
                    Text(verbatim: "Sort")
                }
                .pickerStyle(.inline)
            }
        } label: {
            Image(systemName: "line.3.horizontal.decrease")
        }
        .accessibilityLabel(Text(verbatim: "Sort and view"))
    }

    private var moreMenu: some View {
        Menu {
            moreItems
        } label: {
            Image(systemName: "ellipsis")
        }
        .accessibilityLabel(Text(verbatim: "More"))
    }

    @ViewBuilder
    private var moreItems: some View {
        let shown: [Item] = visible
        if isPlaylists {
            Button {
                showNewPlaylist = true
            } label: {
                Label("create_playlist", systemImage: "text.badge.plus")
            }
        }
        if isSongKind {
            Button {
                ItemActions.play(shown, shuffled: false)
            } label: {
                Label("play", systemImage: "play")
            }
            .disabled(shown.isEmpty)
            Button {
                ItemActions.play(shown, shuffled: true)
            } label: {
                Label("shuffle", systemImage: "shuffle")
            }
            .disabled(shown.isEmpty)
        }
        Button {
            startEditing()
        } label: {
            Label("edit", systemImage: "pencil")
        }
        .disabled(shown.isEmpty)
        if clearQuestion != nil {
            Button(role: .destructive) {
                confirmClear = true
            } label: {
                Label(clearTitle, systemImage: "trash")
            }
            .disabled(shown.isEmpty)
        }
    }

    // MARK: Data

    private var visible: [Item] {
        let needle: String = query.trimmingCharacters(in: .whitespaces)
        var result: [Item] = items.filter { (item: Item) -> Bool in !removed.contains(item.id) }
        if !needle.isEmpty {
            result = result.filter { (item: Item) -> Bool in
                item.title.localizedCaseInsensitiveContains(needle)
                    || (item.subtitle ?? "").localizedCaseInsensitiveContains(needle)
            }
        }
        return sorted(result)
    }

    private func sorted(_ list: [Item]) -> [Item] {
        switch sort {
        case .recent:
            return list
        case .title:
            return list.sorted { (a: Item, b: Item) -> Bool in
                LibraryListView.precedes(a, b, keyA: a.title, keyB: b.title)
            }
        case .artist:
            return list.sorted { (a: Item, b: Item) -> Bool in
                LibraryListView.precedes(a, b, keyA: a.subtitle ?? "", keyB: b.subtitle ?? "")
            }
        case .year:
            return list.sorted { (a: Item, b: Item) -> Bool in
                let yearA: Int = Int(a.year?.intValue ?? 0)
                let yearB: Int = Int(b.year?.intValue ?? 0)
                if yearA != yearB {
                    return yearA > yearB
                }
                return LibraryListView.precedes(a, b, keyA: a.title, keyB: b.title)
            }
        }
    }

    /// Alphabetical by key, then by title; the liked songs stay first.
    private static func precedes(_ a: Item, _ b: Item, keyA: String, keyB: String) -> Bool {
        let likedA: Bool = a.id == likedSongsID
        let likedB: Bool = b.id == likedSongsID
        if likedA != likedB {
            return likedA
        }
        let order: ComparisonResult = keyA.localizedCaseInsensitiveCompare(keyB)
        if order == ComparisonResult.orderedSame {
            return a.title.localizedCaseInsensitiveCompare(b.title) == ComparisonResult.orderedAscending
        }
        return order == ComparisonResult.orderedAscending
    }

    private func sections(_ list: [Item]) -> [LibrarySection] {
        var order: [String] = []
        var groups: [String: [Item]] = [:]
        for item in list {
            let text: String = sort == LibrarySort.artist ? (item.subtitle ?? "") : item.title
            let letter: String = LibraryListView.indexLetter(text)
            if groups[letter] == nil {
                order.append(letter)
            }
            groups[letter, default: []].append(item)
        }
        return order.map { (letter: String) -> LibrarySection in
            LibrarySection(letter: letter, items: groups[letter] ?? [])
        }
    }

    /// "A"..."Z" (accents folded), or "#" for digits and symbols.
    private static func indexLetter(_ text: String) -> String {
        guard let first: Character = text.trimmingCharacters(in: .whitespaces).first else { return "#" }
        let folded: String = String(first).folding(options: .diacriticInsensitive, locale: nil).uppercased()
        guard let head: Character = folded.first, head.isLetter else { return "#" }
        return String(head)
    }

    private func load() async {
        let fresh: [Item]? = try? await BrowseKt.libraryItems(kind: kind)
        if let fresh {
            items = fresh
            if isLikedSongs {
                // The fresh list already leaves out what was unliked.
                removed = []
            }
        }
        loaded = true
    }

    // MARK: Actions

    private func remove(_ offsets: IndexSet, from group: [Item]) {
        for offset in offsets where offset < group.count {
            let item: Item = group[offset]
            if isLikedSongs && player.isFavourite(item.id) {
                player.toggleFavourite(item.id)
            }
            removed.insert(item.id)
        }
    }

    private func clearAll() {
        withAnimation {
            removed.formUnion(items.map { (item: Item) -> String in item.id })
            editMode = EditMode.inactive
        }
    }

    private func startEditing() {
        // Rows can only be edited in the list; `content` shows it while editing.
        withAnimation {
            editMode = EditMode.active
        }
    }

    private func playlistCreated(_ created: Item) {
        Task {
            await load()
        }
        app.open(Route.playlist(created.id))
    }
}

/// Cards in a wrapping grid: two 180 pt columns with a 10 pt gap on an iPhone; 170 pt minimum with a
/// 14 pt gap and 24 pt margins at regular width.
struct LibraryGrid: View {
    let items: [Item]
    let regular: Bool

    var body: some View {
        LazyVGrid(
            columns: [GridItem(
                .adaptive(minimum: regular ? 170 : 150, maximum: 240),
                spacing: regular ? Theme.Spacing.cardGap : Theme.Spacing.gridGap,
                alignment: .top
            )],
            spacing: 20
        ) {
            ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                ItemLink(item: item, siblings: items) {
                    SquareCard(item: item, size: nil)
                }
            }
        }
        .padding(.horizontal, regular ? Theme.Spacing.padMargin : Theme.Spacing.listMargin)
    }
}

/// A list row that opens the item or plays the song. A plain button, because a NavigationLink in a
/// List draws its own chevron next to the row's.
struct LibraryRowButton: View {
    let item: Item
    let siblings: [Item]
    let artworkSize: CGFloat

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        Button {
            if let route: Route = Route(item) {
                app.open(route)
            } else {
                ItemActions.play(item, among: siblings)
            }
        } label: {
            ItemRow(item: item, artworkSize: artworkSize)
        }
        .buttonStyle(.plain)
        .itemContextMenu(item)
    }
}

/// Play and Shuffle as flat capsules (not glass), above the song lists.
struct LibraryPlayButtons: View {
    let items: [Item]

    @Environment(\.colorScheme) private var colorScheme: ColorScheme

    var body: some View {
        HStack(spacing: Theme.Spacing.buttonGap) {
            button("play", systemImage: "play.fill", shuffled: false)
            button("shuffle", systemImage: "shuffle", shuffled: true)
        }
    }

    private func button(_ title: LocalizedStringKey, systemImage: String, shuffled: Bool) -> some View {
        Button {
            ItemActions.play(items, shuffled: shuffled)
        } label: {
            HStack(spacing: 6) {
                Image(systemName: systemImage)
                Text(title)
            }
            .font(Font.body.weight(.medium))
            .foregroundStyle(Color.primary)
            .frame(maxWidth: .infinity)
            .frame(height: Theme.Size.buttonHeight)
            .background(fill, in: Capsule())
            .contentShape(Capsule())
        }
        // Plain, so that each button in the shared list row takes only its own taps.
        .buttonStyle(.plain)
    }

    /// #EEEEEF on white, #1C1C1F on black.
    private var fill: Color {
        Color.primary.opacity(colorScheme == .dark ? 0.11 : 0.065)
    }
}

// MARK: - New playlist

/// The New Playlist sheet: a cover carousel, page dots and the title field.
struct LibraryNewPlaylistSheet: View {
    let onCreated: (Item) -> Void

    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var name: String = ""
    @State private var cover: Int? = 0
    @State private var saving: Bool = false
    @State private var unavailable: Bool = false
    @FocusState private var focused: Bool

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                carousel
                    .padding(.top, 20)
                dots
                    .padding(.top, 18)
                field
                    .padding(.top, 26)
                Divider()
                    .padding(.horizontal, Theme.Spacing.listMargin)
                    .padding(.top, 14)
                if unavailable {
                    Text(verbatim: "Playlists can only be created with sample data for now.")
                        .font(Theme.Fonts.footnote)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .padding(.horizontal, Theme.Spacing.listMargin)
                        .padding(.top, 14)
                }
                Spacer(minLength: 0)
            }
            .navigationTitle("create_playlist")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(role: .close) {
                        dismiss()
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(role: .confirm) {
                        create()
                    }
                    .disabled(saving)
                }
            }
        }
        .presentationDragIndicator(.visible)
        .onAppear {
            focused = true
        }
    }

    private var coverTitle: String {
        let trimmed: String = name.trimmingCharacters(in: .whitespaces)
        return trimmed.isEmpty ? String(localized: "playlist_name") : trimmed
    }

    private var carousel: some View {
        GeometryReader { (proxy: GeometryProxy) in
            ScrollView(.horizontal) {
                HStack(spacing: LibraryMetrics.coverGap) {
                    ForEach(0..<LibraryPlaylistCover.styleCount, id: \.self) { (index: Int) in
                        LibraryPlaylistCover(style: index, title: coverTitle)
                            .frame(width: LibraryMetrics.coverSize, height: LibraryMetrics.coverSize)
                    }
                }
                .scrollTargetLayout()
            }
            .scrollTargetBehavior(.viewAligned)
            .scrollPosition(id: $cover, anchor: .center)
            .scrollIndicators(.hidden)
            // Side margins that put the selected cover in the middle, its neighbours peeking in.
            .contentMargins(
                .horizontal,
                max(0, (proxy.size.width - LibraryMetrics.coverSize) / 2),
                for: .scrollContent
            )
        }
        .frame(height: LibraryMetrics.coverSize)
    }

    private var dots: some View {
        HStack(spacing: LibraryMetrics.coverDotGap) {
            ForEach(0..<LibraryPlaylistCover.styleCount, id: \.self) { (index: Int) in
                Button {
                    withAnimation {
                        cover = index
                    }
                } label: {
                    Circle()
                        .fill(index == (cover ?? 0) ? Color.primary : Color.secondary.opacity(0.45))
                        .frame(width: LibraryMetrics.coverDot, height: LibraryMetrics.coverDot)
                        .contentShape(.rect)
                }
                .buttonStyle(.plain)
            }
        }
        .accessibilityHidden(true)
    }

    private var field: some View {
        TextField("playlist_name", text: $name)
            .font(Theme.Fonts.rowTitle)
            .multilineTextAlignment(.center)
            .focused($focused)
            .submitLabel(.done)
            .onSubmit {
                create()
            }
            .padding(.horizontal, Theme.Spacing.listMargin)
    }

    private func create() {
        guard !saving else { return }
        saving = true
        let title: String = name
        Task {
            let created: Item? = try? await BrowseKt.createPlaylist(name: title)
            saving = false
            if let created {
                dismiss()
                onCreated(created)
            } else {
                unavailable = true
            }
        }
    }
}

/// A generated playlist cover: a two-colour gradient with the title in the corner.
struct LibraryPlaylistCover: View {
    let style: Int
    let title: String

    static let styleCount: Int = 7

    private static let tops: [Int64] = [0x1C1C1E, 0xFF5E7A, 0x7A5AF8, 0x1F9D8B, 0xF2A33A, 0x2D7FF9, 0xC2409F]
    private static let bottoms: [Int64] = [0xD9D9DE, 0xFF2D55, 0x2B1E6B, 0x0B3D3A, 0xE0452B, 0x12306B, 0x4A1240]

    var body: some View {
        let index: Int = min(max(style, 0), LibraryPlaylistCover.styleCount - 1)
        LinearGradient(
            colors: [Color(hex: LibraryPlaylistCover.tops[index]), Color(hex: LibraryPlaylistCover.bottoms[index])],
            startPoint: index % 2 == 0 ? UnitPoint.top : UnitPoint.topLeading,
            endPoint: index % 2 == 0 ? UnitPoint.bottom : UnitPoint.bottomTrailing
        )
        .overlay(alignment: .topLeading) {
            Text(verbatim: title)
                .font(Theme.Fonts.detailTitle)
                .foregroundStyle(Color.white)
                .lineLimit(2)
                .padding(14)
        }
        .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous))
    }
}
