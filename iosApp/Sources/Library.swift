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
    static let titleToPinned: CGFloat = 9
    static let pinnedToCategories: CGFloat = 14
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
                pinnedGrid
                // On iPad the sidebar lists the categories.
                if !app.padLayout {
                    LibraryCategoryList(editing: editing)
                        .padding(.horizontal, margin)
                        .padding(.top, LibraryMetrics.pinnedToCategories)
                }
                recentSection
            }
            .padding(.bottom, Theme.Spacing.section)
        }
        // The flow keeps the page current; a pull syncs the library with the account, if there is one.
        .reloadable {
            try? await LibraryActionsKt.syncNow()
        }
        .task {
            for await overview in LibraryKt.libraryOverview() {
                pinned = overview.pinned
                recent = overview.recentlyAdded
            }
        }
        .rootTitle(Text("filter_library"))
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                toolbarButtons
            }
            AccountToolbarItem()
        }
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

    @ViewBuilder
    private var toolbarButtons: some View {
        if editing {
            Button(role: .confirm) {
                withAnimation {
                    editing = false
                }
            }
        } else {
            Button {
                showNewPlaylist = true
            } label: {
                Label("create_playlist", systemImage: "text.badge.plus")
            }
            Menu {
                menuItems
            } label: {
                Label {
                    Text(verbatim: "More")
                } icon: {
                    Image(systemName: "ellipsis")
                }
            }
        }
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
        if !unpinned.isEmpty {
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

    private var shownPins: [Item] {
        pinned.filter { (item: Item) -> Bool in !unpinned.contains(item.id) }
    }

    @ViewBuilder
    private var pinnedGrid: some View {
        let pins: [Item] = shownPins
        if !pins.isEmpty {
            if app.padLayout {
                sectionHeader("library_pinned")
                    .padding(.top, LibraryMetrics.titleToPinned)
            }
            LazyVGrid(
                columns: [GridItem(
                    .adaptive(minimum: LibraryMetrics.pinnedMinimum, maximum: LibraryMetrics.pinnedMaximum),
                    spacing: LibraryMetrics.pinnedGap,
                    alignment: .top
                )],
                alignment: .leading,
                spacing: LibraryMetrics.pinnedRowGap
            ) {
                ForEach(pins, id: \.id) { (item: Item) in
                    pinnedButton(item)
                }
            }
            .padding(.horizontal, margin)
            .padding(.top, app.padLayout ? Theme.Spacing.headerToContent : LibraryMetrics.titleToPinned)
        }
    }

    private func pinnedButton(_ item: Item) -> some View {
        MorphSource { (slot: MorphSlot) in
            Button {
                pinnedTapped(item, from: slot.anchor)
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
    }

    @ViewBuilder
    private var recentSection: some View {
        if !recent.isEmpty {
            VStack(alignment: .leading, spacing: Theme.Spacing.headerToContent) {
                sectionHeader("library_recently_added")
                LibraryGrid(items: recent, regular: sizeClass == .regular)
            }
            .padding(.top, Theme.Spacing.section)
        }
    }

    private func sectionHeader(_ title: LocalizedStringKey) -> some View {
        Text(title)
            .font(Theme.Fonts.sectionHeader)
            .foregroundStyle(.primary)
            .accessibilityAddTraits(.isHeader)
            .padding(.horizontal, margin)
    }

    private func pinnedTapped(_ item: Item, from anchor: MorphAnchor?) {
        if editing {
            unpin(item)
        } else if let route: Route = Route(item) {
            app.open(route, from: anchor)
        } else {
            ItemActions.playSong(item)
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
        app.open(Route.playlist(created.id))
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
            if editing || !hidden.contains(LibraryCategoryList.podcastsKey) {
                row(
                    key: LibraryCategoryList.podcastsKey,
                    title: String(localized: "filter_podcasts"),
                    symbol: AppTab.podcasts.symbol,
                    route: Route.podcasts
                )
            }
        }
    }

    /// Podcasts are a page of their own, not a library kind.
    private static let podcastsKey: String = "podcasts"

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
        row(
            key: LibraryListView.key(kind),
            title: LibraryListView.title(kind),
            symbol: LibraryListView.symbol(kind),
            route: Route.library(kind)
        )
    }

    private func row(key: String, title: String, symbol: String, route: Route) -> some View {
        VStack(spacing: 0) {
            if editing {
                Button {
                    toggle(key)
                } label: {
                    LibraryCategoryEditRow(title: title, systemImage: symbol, isOn: !hidden.contains(key))
                }
                .buttonStyle(.plain)
            } else {
                NavigationLink(value: route) {
                    CategoryRow(title: title, systemImage: symbol)
                }
                .buttonStyle(.plain)
            }
            Divider()
                .padding(.leading, LibraryMetrics.categoryIconWidth + LibraryMetrics.categoryIconGap)
        }
    }

    private func toggle(_ key: String) {
        var off: Set<String> = hidden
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

    /// Whether the order without a chosen direction is descending: newest first.
    var descendingByDefault: Bool {
        self == .recent || self == .year
    }
}

/// The items under one index letter.
struct LibrarySection {
    let letter: String
    let items: [Item]
}

/// One library category: playlists, artists, albums, songs, downloads or history.
/// Also the root of the sidebar-only tabs on iPad.
struct LibraryListView: View {
    let kind: LibraryKind
    /// Whether this is a tab's root screen rather than a pushed page.
    let isRoot: Bool

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?

    @AppStorage private var layout: LibraryLayout
    @AppStorage private var sort: LibrarySort
    /// Whether the sort's natural direction is turned around, so a missing value keeps the natural order.
    @AppStorage private var reversed: Bool

    @State private var items: [Item] = []
    @State private var loaded: Bool = false
    /// Rows taken out in this session (delete, clear); the sample library itself is not changed.
    @State private var removed: Set<String> = []
    @State private var query: String = ""
    @State private var editMode: EditMode = .inactive
    /// Ids of the items checked while editing.
    @State private var selection: Set<String> = []
    /// The checked items, while the playlist picker adds them.
    @State private var pickerItems: [Item] = []
    @State private var showNewPlaylist: Bool = false
    @State private var confirmClear: Bool = false
    /// The artists waiting for the Unfollow question.
    @State private var unfollowing: [Item] = []

    init(kind: LibraryKind, isRoot: Bool = false) {
        self.kind = kind
        self.isRoot = isRoot
        let key: String = LibraryListView.key(kind)
        _layout = AppStorage(wrappedValue: LibraryListView.defaultLayout(kind), "library.layout." + key)
        _sort = AppStorage(wrappedValue: LibraryListView.defaultSort(kind), "library.sort." + key)
        _reversed = AppStorage(wrappedValue: false, "library.reversed." + key)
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

    private var isGrid: Bool { hasLayoutChoice && layout == LibraryLayout.grid }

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
            .animation(.default, value: layout)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if editMode.isEditing {
                    selectionBar
                }
            }
            // The flow keeps the list current; a pull asks the account, if there is one, for what it lists.
            .reloadable {
                LibraryActionsKt.syncLibrary(kind: kind)
            }
            .modifier(LibraryListTitleMode(isRoot: isRoot, title: Text(verbatim: LibraryListView.title(kind))))
            .searchable(text: $query, prompt: Text("search"))
            .toolbar {
                ToolbarItemGroup(placement: .topBarTrailing) {
                    toolbarButtons
                }
            }
            .task {
                if kind == LibraryKind.albums {
                    LibraryActionsKt.syncAlbumsOnOpen()
                }
                await observe()
            }
            .onChange(of: sort) {
                reversed = false
            }
            .sheet(isPresented: $showNewPlaylist) {
                LibraryNewPlaylistSheet(onCreated: { (created: Item) in
                    playlistCreated(created)
                })
                .environment(app)
                .environment(player)
            }
            .sheet(isPresented: Binding<Bool>(
                get: { !pickerItems.isEmpty },
                set: { (shown: Bool) in
                    if !shown {
                        pickerItems = []
                    }
                }
            )) {
                PlaylistPickerView(items: pickerItems)
                    .environment(app)
                    .environment(player)
            }
            .alert(
                Text(verbatim: String(
                    format: String(localized: "unfollow_confirm"),
                    ListFormatter.localizedString(byJoining: unfollowing.map { (item: Item) -> String in item.title })
                )),
                isPresented: Binding<Bool>(
                    get: { !unfollowing.isEmpty },
                    set: { (shown: Bool) in
                        if !shown {
                            unfollowing = []
                        }
                    }
                ),
                presenting: unfollowing
            ) { (artists: [Item]) in
                Button("unfollow", role: .destructive) {
                    withAnimation {
                        remove(IndexSet(integersIn: 0..<artists.count), from: artists)
                    }
                    stopEditing()
                }
                Button("cancel", role: .cancel) {}
            }
    }

    @ViewBuilder
    private var content: some View {
        let shown: [Item] = visible
        if !loaded {
            SkeletonRows(artwork: rowArtwork)
        } else if shown.isEmpty {
            emptyState
        } else if isGrid && !isSectioned {
            ScrollView {
                LibraryGrid(items: shown, regular: sizeClass == .regular, selection: editMode.isEditing ? $selection : nil)
                    .padding(.vertical, 8)
            }
            .transition(.opacity)
        } else {
            list(shown)
                .transition(.opacity)
        }
    }

    /// In a scroll view filled by the message, so that pull to refresh works on an empty list too.
    private var emptyState: some View {
        ScrollView {
            Group {
                if query.trimmingCharacters(in: .whitespaces).isEmpty {
                    ContentUnavailableView(LibraryListView.emptyText(kind), systemImage: LibraryListView.symbol(kind))
                } else {
                    ContentUnavailableView.search(text: query)
                }
            }
            .containerRelativeFrame([.horizontal, .vertical])
        }
    }

    private func list(_ shown: [Item]) -> some View {
        List {
            if isSongKind && !editMode.isEditing {
                LibraryPlayButtons(items: shown)
                    .listRowInsets(EdgeInsets(top: 8, leading: margin, bottom: 8, trailing: margin))
                    .listRowSeparator(.hidden)
            }
            if isSectioned {
                ForEach(sections(shown), id: \.letter) { (section: LibrarySection) in
                    Section {
                        if isGrid {
                            LibraryGrid(items: section.items, regular: sizeClass == .regular, selection: editMode.isEditing ? $selection : nil)
                                .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 12, trailing: 0))
                                .listRowSeparator(.hidden)
                        } else {
                            rows(section.items, siblings: shown)
                        }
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
    }

    private func rows(_ group: [Item], siblings: [Item]) -> some View {
        ForEach(group, id: \.id) { (item: Item) in
            if kind == LibraryKind.artists {
                row(item, siblings: siblings)
                    .swipeActions(edge: .trailing) {
                        if !editMode.isEditing {
                            // Not destructive: that role would take the row away before the question is answered.
                            Button {
                                unfollowing = [item]
                            } label: {
                                Label("unfollow", systemImage: "person.crop.circle.badge.minus")
                            }
                            .tint(Color.red)
                        }
                    }
            } else {
                row(item, siblings: siblings)
            }
        }
        .onDelete { (offsets: IndexSet) in
            remove(offsets, from: group)
        }
    }

    private func row(_ item: Item, siblings: [Item]) -> some View {
        Group {
            if editMode.isEditing {
                selectableRow(item)
            } else {
                LibraryRowButton(item: item, siblings: siblings, artworkSize: rowArtwork, removal: historyRemoval(item))
            }
        }
        .listRowInsets(rowInsets)
        // Artists are unfollowed from their own swipe action, after a question.
        .deleteDisabled(editMode.isEditing || item.id == likedSongsID || kind == LibraryKind.artists)
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            if item.kind == ItemKind.song && !editMode.isEditing {
                Button {
                    ItemActions.playNext(item)
                } label: {
                    Label("play_next", systemImage: "text.line.first.and.arrowtriangle.forward")
                        .labelStyle(.iconOnly)
                }
                .tint(Theme.accent)
                Button {
                    ItemActions.addToQueue(item)
                } label: {
                    Label("add_to_queue", systemImage: "text.line.last.and.arrowtriangle.forward")
                        .labelStyle(.iconOnly)
                }
                .tint(Color.orange)
            }
        }
    }

    private func historyRemoval(_ item: Item) -> ItemRemoval? {
        guard kind == LibraryKind.history else { return nil }
        return ItemRemoval(title: "remove_from_history") {
            withAnimation {
                remove(IndexSet(integer: 0), from: [item])
            }
        }
    }

    /// A row while editing: tapping checks it. The liked songs cannot be removed, so they cannot be checked.
    @ViewBuilder
    private func selectableRow(_ item: Item) -> some View {
        let selectable: Bool = item.id != likedSongsID
        let selected: Bool = selection.contains(item.id)
        Button {
            LibraryGrid.toggle(item.id, in: $selection)
        } label: {
            HStack(spacing: Theme.Spacing.rowTextGap) {
                LibrarySelectionMark(selected: selected)
                    .opacity(selectable ? 1 : 0)
                ItemRow(item: item, artworkSize: rowArtwork, showsAccessory: false)
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .disabled(!selectable)
        .accessibilityAddTraits(selected ? .isSelected : [])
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
                stopEditing()
            }
        } else {
            viewMenu
            Button {
                startEditing()
            } label: {
                Text("edit")
            }
            .disabled(libraryEmpty)
            if isPlaylists {
                Button {
                    showNewPlaylist = true
                } label: {
                    Label("create_playlist", systemImage: "plus")
                }
            }
            if clearQuestion != nil {
                moreMenu
            }
        }
    }

    /// Whether the library has nothing of this kind, whatever the search.
    private var libraryEmpty: Bool {
        items.allSatisfy { (item: Item) -> Bool in removed.contains(item.id) }
    }

    private var viewMenu: some View {
        Menu {
            if hasLayoutChoice {
                Picker(selection: $layout) {
                    Label("library_view_grid", systemImage: "square.grid.2x2")
                        .tag(LibraryLayout.grid)
                    Label("library_view_list", systemImage: "list.bullet")
                        .tag(LibraryLayout.list)
                } label: {
                    EmptyView()
                }
                .pickerStyle(.inline)
            }
            Group {
                Picker(selection: $sort) {
                    ForEach(LibraryListView.sortOptions(kind), id: \.self) { (option: LibrarySort) in
                        Text(option.titleKey).tag(option)
                    }
                } label: {
                    EmptyView()
                }
                .pickerStyle(.inline)
                Picker(selection: Binding<Bool>(
                    get: { reversed != sort.descendingByDefault },
                    set: { (descending: Bool) in reversed = descending != sort.descendingByDefault }
                )) {
                    Label("sort_ascending", systemImage: "arrow.up").tag(false)
                    Label("sort_descending", systemImage: "arrow.down").tag(true)
                } label: {
                    EmptyView()
                }
                .pickerStyle(.inline)
            }
            .disabled(libraryEmpty)
        } label: {
            Image(systemName: "line.3.horizontal")
        }
        .accessibilityLabel(Text("library_sort_and_view"))
    }

    /// Only where the whole list can be cleared.
    private var moreMenu: some View {
        Menu {
            Button(role: .destructive) {
                confirmClear = true
            } label: {
                Label(clearTitle, systemImage: "trash")
            }
            .disabled(libraryEmpty)
        } label: {
            Image(systemName: "ellipsis")
        }
        .accessibilityLabel(Text("more_options"))
        // On the menu, so that on iPad the question points at it rather than at the middle of the list.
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

    /// The bulk actions for the checked items, under the list while editing.
    private var selectionBar: some View {
        let chosen: [Item] = selectedItems
        return HStack(spacing: 0) {
            Button {
                ItemActions.playNext(chosen)
                stopEditing()
            } label: {
                Label("play_next", systemImage: "text.line.first.and.arrowtriangle.forward")
                    .frame(maxWidth: .infinity)
            }
            if kind != LibraryKind.artists {
                Button {
                    pickerItems = chosen
                    stopEditing()
                } label: {
                    Label("add_to_playlist", systemImage: "text.badge.plus")
                        .frame(maxWidth: .infinity)
                }
            }
            Button(role: .destructive) {
                if kind == LibraryKind.artists {
                    unfollowing = chosen
                } else {
                    withAnimation {
                        remove(IndexSet(integersIn: 0..<chosen.count), from: chosen)
                    }
                    stopEditing()
                }
            } label: {
                Label(removeTitle, systemImage: kind == LibraryKind.artists ? "person.crop.circle.badge.minus" : "trash")
                    .frame(maxWidth: .infinity)
            }
        }
        .labelStyle(.iconOnly)
        .font(.title3)
        .frame(height: Theme.Size.buttonHeight)
        .glassEffect(.regular, in: .capsule)
        .disabled(chosen.isEmpty)
        .padding(.horizontal, margin)
        .padding(.bottom, 10)
    }

    private var removeTitle: LocalizedStringKey {
        switch kind {
        case .downloaded: return "remove_download"
        case .history: return "remove_from_history"
        case .artists: return "unfollow"
        case .playlists, .albums, .songs: return "remove_from_library"
        }
    }

    /// The checked items in the order shown, each once (the history can list a song more than once).
    private var selectedItems: [Item] {
        var seen: Set<String> = []
        return visible.filter { (item: Item) -> Bool in
            selection.contains(item.id) && seen.insert(item.id).inserted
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
        let ordered: [Item] = sorted(result)
        guard reversed else { return ordered }
        // Turned around, with the liked songs still first.
        let flipped: [Item] = ordered.reversed()
        return flipped.filter { (item: Item) -> Bool in item.id == likedSongsID }
            + flipped.filter { (item: Item) -> Bool in item.id != likedSongsID }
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

    /// Follows the library for as long as the page is on screen.
    private func observe() async {
        for await fresh in LibraryKt.libraryItems(kind: kind) {
            // Animated once shown, so that a row the library took out leaves in place instead of the list jumping.
            withAnimation(loaded ? Animation.default : nil) {
                items = fresh
            }
            if isLikedSongs && app.sampleMode {
                // The sample's songs are its liked songs: the fresh list already leaves out what was unliked.
                removed = []
            }
            loaded = true
        }
    }

    // MARK: Actions

    private func remove(_ offsets: IndexSet, from group: [Item]) {
        for offset in offsets where offset < group.count {
            let item: Item = group[offset]
            removeOne(item)
            // A removed download is gone for good.
            guard kind != LibraryKind.downloaded else { continue }
            let action: String = kind == LibraryKind.history
                ? String(localized: "remove_from_history")
                : kind == LibraryKind.artists ? String(localized: "unfollow") : String(localized: "remove_from_library")
            NoticeCenter.shared.removed(item.title, action: action) {
                withAnimation {
                    if removed.remove(item.id) == nil {
                        LibraryActionsKt.restoreToLibrary(kind: kind, item: item)
                    }
                }
            } remove: {
                withAnimation {
                    removeOne(item)
                }
            }
        }
    }

    private func removeOne(_ item: Item) {
        if app.sampleMode && isLikedSongs && player.isFavourite(item.id) {
            player.toggleFavourite(item)
        }
        // What the library can take out for good leaves the list with its next answer.
        if !LibraryActionsKt.removeFromLibrary(kind: kind, item: item) {
            removed.insert(item.id)
        }
    }

    private func clearAll() {
        let cleared: Bool = LibraryActionsKt.clearLibrary(kind: kind)
        withAnimation {
            if !cleared {
                removed.formUnion(items.map { (item: Item) -> String in item.id })
            }
        }
        stopEditing()
    }

    private func startEditing() {
        selection = []
        withAnimation {
            editMode = EditMode.active
        }
    }

    private func stopEditing() {
        withAnimation {
            editMode = EditMode.inactive
        }
        selection = []
    }

    private func playlistCreated(_ created: Item) {
        app.open(Route.playlist(created.id))
    }
}

/// A pushed list keeps its large title everywhere; a tab's root follows the root title rule.
private struct LibraryListTitleMode: ViewModifier {
    let isRoot: Bool
    let title: Text

    func body(content: Content) -> some View {
        if isRoot {
            content.rootTitle(title)
        } else {
            content.navigationTitle(title).navigationBarTitleDisplayMode(.large)
        }
    }
}

/// Cards in a wrapping grid: two 180 pt columns with a 10 pt gap on an iPhone; 170 pt minimum with a
/// 14 pt gap and 24 pt margins at regular width.
struct LibraryGrid: View {
    let items: [Item]
    let regular: Bool
    /// While editing: tapping a card checks it instead of opening it.
    var selection: Binding<Set<String>>? = nil

    static func toggle(_ id: String, in selection: Binding<Set<String>>) {
        if selection.wrappedValue.contains(id) {
            selection.wrappedValue.remove(id)
        } else {
            selection.wrappedValue.insert(id)
        }
    }

    var body: some View {
        LazyVGrid(
            columns: [GridItem(
                .adaptive(minimum: AppSettings.shared.gridMinimum(regular: regular), maximum: 240),
                spacing: regular ? Theme.Spacing.cardGap : Theme.Spacing.gridGap,
                alignment: .top
            )],
            spacing: 20
        ) {
            // By id, so that a card never keeps another item's artwork when the list changes under it.
            ForEach(items, id: \.id) { (item: Item) in
                if let selection {
                    selectableCard(item, selection: selection)
                } else {
                    ItemLink(item: item, siblings: items) {
                        SquareCard(item: item, size: nil)
                    }
                }
            }
        }
        .padding(.horizontal, regular ? Theme.Spacing.padMargin : Theme.Spacing.listMargin)
    }

    /// The liked songs cannot be removed, so they cannot be checked.
    private func selectableCard(_ item: Item, selection: Binding<Set<String>>) -> some View {
        let selectable: Bool = item.id != likedSongsID
        let selected: Bool = selection.wrappedValue.contains(item.id)
        return Button {
            LibraryGrid.toggle(item.id, in: selection)
        } label: {
            SquareCard(item: item, size: nil)
                .overlay(alignment: .topTrailing) {
                    if selectable {
                        LibrarySelectionMark(selected: selected, onArtwork: item.kind != ItemKind.artist)
                            .padding(8)
                    }
                }
        }
        .buttonStyle(.plain)
        .disabled(!selectable)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// The check circle of an item while editing.
struct LibrarySelectionMark: View {
    let selected: Bool
    /// Over artwork the empty circle is white, with a shadow to stand out.
    var onArtwork: Bool = false

    var body: some View {
        Image(systemName: selected ? "checkmark.circle.fill" : "circle")
            .font(.title2)
            .symbolRenderingMode(.palette)
            .foregroundStyle(selected ? Color.white : (onArtwork ? Color.white : Color.secondary), Theme.accent)
            .shadow(color: onArtwork ? Color.black.opacity(0.3) : Color.clear, radius: 2)
            .accessibilityHidden(true)
    }
}

/// A list row that opens the item or plays the song. A plain button, because a NavigationLink in a
/// List draws its own chevron next to the row's.
struct LibraryRowButton: View {
    let item: Item
    let siblings: [Item]
    let artworkSize: CGFloat
    var removal: ItemRemoval? = nil

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        MorphSource { (slot: MorphSlot) in
            Button {
                if let route: Route = Route(item) {
                    app.open(route, from: slot.anchor)
                } else {
                    ItemActions.play(item, among: siblings)
                }
            } label: {
                ItemRow(item: item, artworkSize: artworkSize)
            }
            .buttonStyle(.plain)
            // The lifted preview is the row itself, not the list cell, which reaches under the iPad sidebar.
            .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous))
            .itemContextMenu(item, removal: removal)
        }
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
                    Text("error_unknown")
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
            let created: Item? = try? await LibraryActionsKt.createPlaylist(name: title)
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
