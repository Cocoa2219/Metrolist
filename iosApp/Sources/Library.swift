import PhotosUI
import Shared
import SwiftUI
import UIKit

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
    /// Pins taken off in this session; the library itself is not changed.
    @State private var unpinned: Set<String> = []
    @State private var editing: Bool = false
    @State private var showNewPlaylist: Bool = false
    /// Bumped by a pull, which reads the local lists again.
    @State private var reloads: Int = 0
    /// The step of the sync a pull started, while it runs.
    @State private var syncStep: FullSyncStep?
    @AppStorage("library.signInCardDismissed") private var signInCardDismissed: Bool = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                SignInCard(compact: true, margin: margin, spaceBelow: 0, dismissed: $signInCardDismissed)
                if let syncStep {
                    syncStatus(syncStep)
                }
                pinnedGrid
                // On iPad the sidebar lists the categories; on Phone the toolbar menu does, and the
                // page shows them only while editing, to pick which the menu offers.
                if !app.padLayout && editing {
                    LibraryCategoryList(editing: editing)
                        .padding(.horizontal, margin)
                        .padding(.top, LibraryMetrics.pinnedToCategories)
                }
                recentSection
            }
            .padding(.bottom, Theme.Spacing.section)
        }
        // The flow keeps the page current; a pull reads it again and syncs the library with the account, if there is one.
        .reloadable {
            reloads += 1
            await sync()
        }
        .task(id: reloads) {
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
            PlaylistDetailsSheet(onCreated: { (created: Item) in
                playlistCreated(created)
            })
            .environment(app)
            .environment(player)
        }
    }

    private var margin: CGFloat {
        sizeClass == .regular ? Theme.Spacing.padMargin : Theme.Spacing.listMargin
    }

    private func syncStatus(_ step: FullSyncStep) -> some View {
        HStack(spacing: 6) {
            Text("login_syncing")
            Text(LocalizedStringKey(step.key))
                .contentTransition(.opacity)
            Spacer(minLength: 8)
            Text(verbatim: String(format: String(localized: "upload_progress"), Int(step.number), Int(step.count)))
                .monospacedDigit()
        }
        .font(Font.footnote)
        .foregroundStyle(.secondary)
        .lineLimit(1)
        .padding(.horizontal, margin)
        .padding(.vertical, 8)
        .animation(.default, value: step.key)
    }

    /// A full sync with the account, if there is one: its steps show until it has finished, then a notice.
    /// The auto sync shows nothing; its steps are only followed while this call runs.
    private func sync() async {
        let steps: Task<Void, Never> = Task {
            for await step in LibraryActionsKt.fullSyncProgress() {
                syncStep = step
            }
        }
        let result: ManualSyncResult? = try? await LibraryActionsKt.syncNow()
        steps.cancel()
        syncStep = nil
        if result == ManualSyncResult.done {
            NoticeCenter.shared.show(String(localized: "library_synced_notice"), symbol: "checkmark.circle")
        } else if result == ManualSyncResult.failed {
            NoticeCenter.shared.show(String(localized: "library_sync_failed_notice"), symbol: "exclamationmark.triangle")
        }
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
            if !app.padLayout {
                Menu {
                    LibraryCategoryMenu()
                } label: {
                    Label("sidebar_collection", systemImage: "square.stack")
                }
            }
            Button {
                showNewPlaylist = true
            } label: {
                Label("create_playlist", systemImage: "text.badge.plus")
            }
            Button {
                withAnimation {
                    editing = true
                }
            } label: {
                Label("edit", systemImage: "pencil")
            }
            // Only for what has no button of its own.
            if !unpinned.isEmpty {
                Menu {
                    Button {
                        resetPins()
                    } label: {
                        Label {
                            Text("library_reset_pins")
                        } icon: {
                            Image(systemName: "pin")
                        }
                    }
                } label: {
                    Label {
                        Text("more_options")
                    } icon: {
                        Image(systemName: "ellipsis")
                    }
                }
            }
        }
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
                Label("edit", systemImage: "pencil")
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
                DestructiveLabel(clearTitle, systemImage: "trash")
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
                } label: {
                    Label("add_to_playlist", systemImage: "text.badge.plus")
                        .frame(maxWidth: .infinity)
                }
                // A popover from this button on iPad, a sheet on Phone; editing ends when it closes.
                .popover(isPresented: Binding<Bool>(
                    get: { !pickerItems.isEmpty },
                    set: { (shown: Bool) in
                        if !shown {
                            pickerItems = []
                            stopEditing()
                        }
                    }
                )) {
                    PlaylistPickerView(items: pickerItems)
                        .labelStyle(.automatic)
                        .font(.body)
                        .frame(idealWidth: 360, idealHeight: 520)
                        .environment(app)
                        .environment(player)
                }
            }
            Button(role: .destructive) {
                let others: [Item] = chosen.filter { (item: Item) -> Bool in !asks(item) }
                withAnimation {
                    remove(IndexSet(integersIn: 0..<others.count), from: others)
                }
                asking = chosen.filter(asks)
                if asking.isEmpty {
                    stopEditing()
                }
            } label: {
                Label(removeTitle, systemImage: kind == LibraryKind.artists ? "person.crop.circle.badge.minus" : "trash")
                    .frame(maxWidth: .infinity)
            }
            .confirmationDialog(
                questionTitle,
                isPresented: questionShown { editMode.isEditing && !asking.isEmpty },
                titleVisibility: .visible,
                presenting: asking
            ) { (items: [Item]) in
                questionButton(items)
            }
        }
        .labelStyle(.iconOnly)
        .font(.title3)
        .frame(height: Theme.Size.buttonHeight)
        .glassEffect(.regular, in: .capsule)
        .disabled(chosen.isEmpty)
        .padding(.horizontal, margin)
        .padding(.bottom, 10 + padMiniPlayerRoom)
    }

    /// An artist is unfollowed and a playlist of the user's own deleted only once the user agrees.
    private func asks(_ item: Item) -> Bool {
        kind == LibraryKind.artists || (kind == LibraryKind.playlists && item.isEditable && item.id != likedSongsID)
    }

    private var questionTitle: Text {
        let titles: [String] = asking.map { (item: Item) -> String in item.title }
        if kind == LibraryKind.artists {
            return Text(verbatim: String(format: String(localized: "unfollow_confirm"), ListFormatter.localizedString(byJoining: titles)))
        }
        let synced: Bool = asking.contains { (item: Item) -> Bool in item.browseId != nil }
        return Text(verbatim: playlistDeleteQuestion(titles, synced: synced))
    }

    private func questionShown(_ shown: @escaping () -> Bool) -> Binding<Bool> {
        Binding<Bool>(
            get: shown,
            set: { (presented: Bool) in
                if !presented {
                    asking = []
                }
            }
        )
    }

    /// Unfollows the artists, or deletes the user's own playlists.
    private func questionButton(_ items: [Item]) -> some View {
        let title: LocalizedStringKey = kind == LibraryKind.artists ? "unfollow" : "delete_playlist"
        return Button(role: .destructive) {
            if kind == LibraryKind.artists {
                withAnimation {
                    remove(IndexSet(integersIn: 0..<items.count), from: items, undoable: false)
                }
            } else {
                for playlist in items {
                    LibraryActionsKt.deletePlaylist(playlistId: playlist.id)
                    PlaylistDetailsSheet.removeCover(playlist.thumbnail)
                }
            }
            stopEditing()
        } label: {
            Text(title)
        }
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

    /// The filtered, sorted list, kept until its inputs change: a size-class change or an edit-mode toggle re-runs body.
    private var visible: [Item] { derived().shown }

    private func derived() -> LibraryShownCache {
        let key: LibraryShownCache.Key = LibraryShownCache.Key(generation: generation, removed: removed, query: query, sort: sort, reversed: reversed)
        if cache.key != key {
            let shown: [Item] = filteredAndSorted()
            cache.shown = shown
            cache.sections = isSectioned ? sections(shown) : []
            cache.key = key
        }
        return cache
    }

    private func filteredAndSorted() -> [Item] {
        let needle: String = query.trimmingCharacters(in: .whitespaces)
        var result: [Item] = items.filter { (item: Item) -> Bool in !removed.contains(item.id) }
        if !needle.isEmpty {
            result = result.filter { (item: Item) -> Bool in item.matches(needle) }
        }
        let ordered: [Item] = sorted(result)
        guard reversed else { return ordered }
        // Turned around, with the liked songs still first.
        let flipped: [Item] = ordered.reversed()
        return flipped.filter { (item: Item) -> Bool in item.id == likedSongsID }
            + flipped.filter { (item: Item) -> Bool in item.id != likedSongsID }
    }

    /// An item with its sort keys read once: every read of a Kotlin property crosses the bridge.
    private struct SortEntry {
        let item: Item
        let liked: Bool
        let key: String
        let title: String
        let year: Int
    }

    private func sorted(_ list: [Item]) -> [Item] {
        guard sort != LibrarySort.recent else { return list }
        let byArtist: Bool = sort == LibrarySort.artist
        let byYear: Bool = sort == LibrarySort.year
        let entries: [SortEntry] = list.map { (item: Item) -> SortEntry in
            let title: String = item.title
            return SortEntry(
                item: item,
                liked: item.id == likedSongsID,
                key: byArtist ? (item.subtitle ?? "") : title,
                title: title,
                year: byYear ? Int(item.year?.intValue ?? 0) : 0
            )
        }
        return entries.sorted { (a: SortEntry, b: SortEntry) -> Bool in
            if byYear && a.year != b.year {
                return a.year > b.year
            }
            return LibraryListView.precedes(a, b)
        }.map { (entry: SortEntry) -> Item in entry.item }
    }

    /// Alphabetical by key, then by title; the liked songs stay first.
    private static func precedes(_ a: SortEntry, _ b: SortEntry) -> Bool {
        if a.liked != b.liked {
            return a.liked
        }
        let order: ComparisonResult = a.key.localizedCaseInsensitiveCompare(b.key)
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
        var caughtUp: Bool = false
        for await fresh in LibraryKt.libraryItems(kind: kind) {
            // Animated once shown, so that a row the library took out leaves in place instead of the list jumping.
            // Not the first list after coming back, nor a sync's batch: a list that differs in many rows, animated,
            // leaves a ghost row behind.
            let small: Bool = abs(fresh.count - items.count) <= 3
            LibraryListView.lastItems[kind] = fresh
            withAnimation(loaded && caughtUp && small ? Animation.default : nil) {
                items = fresh
                generation += 1
            }
            caughtUp = true
            loaded = true
        }
    }

    // MARK: Actions

    /// Takes the rows out behind one notice, so that Undo brings all of them back. A removal the user
    /// already confirmed (`undoable` off) gets none.
    private func remove(_ offsets: IndexSet, from group: [Item], undoable: Bool = true) {
        let items: [Item] = offsets.filter { (offset: Int) -> Bool in offset < group.count }.map { (offset: Int) -> Item in group[offset] }
        for item in items {
            removeOne(item)
        }
        // A removed download is gone for good.
        guard undoable, kind != LibraryKind.downloaded, let first: Item = items.first else { return }
        let action: String = kind == LibraryKind.history
            ? String(localized: "remove_from_history")
            : kind == LibraryKind.artists ? String(localized: "unfollow") : String(localized: "remove_from_library")
        NoticeCenter.shared.removed(items.count == 1 ? first.title : countText(items.count), quoted: items.count == 1, action: action) {
            withAnimation {
                for item in items {
                    if removed.remove(item.id) == nil {
                        LibraryActionsKt.restoreToLibrary(kind: kind, item: item)
                    }
                }
            }
        } remove: {
            withAnimation {
                for item in items {
                    removeOne(item)
                }
            }
        }
    }

    /// "3 albums", in the noun of this list.
    private func countText(_ count: Int) -> String {
        switch kind {
        case LibraryKind.albums: return DetailText.counted("n_album", count)
        case LibraryKind.artists: return DetailText.counted("n_artist", count)
        case LibraryKind.playlists: return DetailText.counted("n_playlist", count)
        default: return DetailText.songCount(count)
        }
    }

    private func removeOne(_ item: Item) {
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

    /// The built-in playlists cannot be removed, so they cannot be checked.
    private func selectableCard(_ item: Item, selection: Binding<Set<String>>) -> some View {
        let selectable: Bool = !isBuiltInPlaylist(item.id)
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

// MARK: - New playlist and Edit details

/// The cover chosen in the playlist sheet.
private enum PlaylistCoverChoice: Equatable {
    /// What the playlist already shows (Edit details).
    case current
    /// The first songs' artwork: nothing is stored.
    case auto
    case gradient(Int)
    case photo
}

/// New playlist, and Edit details for a playlist of the user's own. A gradient or a photo is
/// written as an image file in the app's documents, so it stays on this device.
struct PlaylistDetailsSheet: View {
    /// The playlist to edit; nil creates one.
    var playlist: Item? = nil
    var onCreated: (Item) -> Void = { (_: Item) in }

    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var name: String = ""
    @State private var cover: PlaylistCoverChoice = .auto
    @State private var photo: UIImage?
    @State private var photoItem: PhotosPickerItem?
    @State private var sync: Bool = false
    @State private var canSync: Bool = false
    @State private var saving: Bool = false
    @State private var failure: LocalizedStringKey?
    @FocusState private var focused: Bool

    /// Kept in step with the folder Browse.kt's artworkUrl looks in.
    static let coversFolder: URL = URL.documentsDirectory.appending(path: "PlaylistCovers", directoryHint: .isDirectory)

    var body: some View {
        let title: LocalizedStringKey = playlist == nil ? "new_playlist" : "edit_details"
        let confirm: LocalizedStringKey = playlist == nil ? "create" : "save"
        return NavigationStack {
            ScrollView {
                VStack(spacing: 0) {
                    preview
                        .frame(width: LibraryMetrics.coverSize, height: LibraryMetrics.coverSize)
                        .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous))
                        .padding(.top, 20)
                    TextField("playlist_name", text: $name)
                        .font(Theme.Fonts.rowTitle)
                        .multilineTextAlignment(.center)
                        .focused($focused)
                        .submitLabel(.done)
                        .onSubmit {
                            save()
                        }
                        .padding(.horizontal, Theme.Spacing.listMargin)
                        .padding(.top, 22)
                    Divider()
                        .padding(.horizontal, Theme.Spacing.listMargin)
                        .padding(.top, 14)
                    coverRow
                        .padding(.top, 18)
                    syncRow
                        .padding(.horizontal, Theme.Spacing.listMargin)
                        .padding(.top, 18)
                    if let failure {
                        Text(failure)
                            .font(Theme.Fonts.footnote)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, Theme.Spacing.listMargin)
                            .padding(.top, 14)
                    }
                }
                .padding(.bottom, 20)
            }
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(role: .close) {
                        dismiss()
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(confirm, role: .confirm) {
                        save()
                    }
                    .disabled(saving || trimmedName.isEmpty)
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationSizing(.form)
        .presentationDragIndicator(.visible)
        .onAppear {
            if let playlist {
                name = playlist.title
                cover = initialCover
            } else {
                canSync = LibraryActionsKt.canSyncPlaylists()
                focused = true
            }
        }
        .onChange(of: photoItem) { (_: PhotosPickerItem?, item: PhotosPickerItem?) in
            guard let item else { return }
            Task {
                if let data: Data = try? await item.loadTransferable(type: Data.self), let image: UIImage = UIImage(data: data) {
                    photo = image
                    cover = .photo
                    failure = nil
                } else {
                    failure = "playlist_cover_failed"
                }
                photoItem = nil
            }
        }
    }

    private var trimmedName: String {
        name.trimmingCharacters(in: .whitespaces)
    }

    private func isCustom(_ url: String?) -> Bool {
        url?.hasPrefix("file:") == true
    }

    /// What the sheet opens on: a cover chosen on this device, or else nothing stored.
    private var initialCover: PlaylistCoverChoice {
        isCustom(playlist?.thumbnail) ? .current : .auto
    }

    /// The first songs' artwork, when what the playlist shows is not a cover chosen on this device.
    private var autoArtwork: String? {
        isCustom(playlist?.thumbnail) ? nil : playlist?.thumbnail
    }

    @ViewBuilder
    private var preview: some View {
        switch cover {
        case .current:
            RemoteImage(url: playlist?.thumbnail, pixels: 600)
        case .auto:
            RemoteImage(url: autoArtwork, pixels: 600)
        case .gradient, .photo:
            chosenArt
        }
    }

    /// The gradient or photo that is written to the cover file.
    @ViewBuilder
    private var chosenArt: some View {
        if case .gradient(let style) = cover {
            LibraryPlaylistCover.gradient(style)
        } else if let photo {
            Image(uiImage: photo)
                .resizable()
                .scaledToFill()
        }
    }

    private var coverRow: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 10) {
                if initialCover == .current {
                    coverTile(.current, label: "playlist_cover_photo") {
                        RemoteImage(url: playlist?.thumbnail, pixels: 150)
                    }
                }
                coverTile(.auto, label: "audio_quality_auto") {
                    if autoArtwork != nil {
                        RemoteImage(url: autoArtwork, pixels: 150)
                            .overlay {
                                Image(systemName: "square.grid.2x2")
                                    .font(.title3)
                                    .foregroundStyle(Color.white)
                                    .shadow(radius: 2)
                            }
                    } else {
                        ZStack {
                            Rectangle().fill(.quaternary)
                            Image(systemName: "square.grid.2x2")
                                .font(.title3)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                ForEach(0..<LibraryPlaylistCover.styleCount, id: \.self) { (style: Int) in
                    coverTile(.gradient(style), label: "dynamic_background_color") {
                        LibraryPlaylistCover.gradient(style)
                    }
                }
                PhotosPicker(selection: $photoItem, matching: .images) {
                    ZStack {
                        Rectangle().fill(.quaternary)
                        Image(systemName: "photo.badge.plus")
                            .font(.title3)
                            .foregroundStyle(.secondary)
                    }
                    .frame(width: 56, height: 56)
                    .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.button, style: .continuous))
                    .overlay {
                        selectionRing(cover == .photo)
                    }
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("playlist_cover_photo"))
            }
            .padding(.horizontal, Theme.Spacing.listMargin)
            .padding(.vertical, 3)
        }
        .scrollIndicators(.hidden)
    }

    private func coverTile<Content: View>(
        _ choice: PlaylistCoverChoice,
        label: LocalizedStringKey,
        @ViewBuilder content: () -> Content
    ) -> some View {
        Button {
            withAnimation {
                cover = choice
            }
        } label: {
            content()
                .frame(width: 56, height: 56)
                .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.button, style: .continuous))
                .overlay {
                    selectionRing(cover == choice)
                }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(label))
        .accessibilityAddTraits(cover == choice ? .isSelected : [])
    }

    private func selectionRing(_ selected: Bool) -> some View {
        RoundedRectangle(cornerRadius: Theme.Radius.button + 3, style: .continuous)
            .strokeBorder(selected ? Color.primary : Color.clear, lineWidth: 2)
            .padding(-3)
    }

    /// Off by default and only offered while YouTube Music sync is possible; a playlist's sync is
    /// chosen when it is created, as on Android, so Edit details only shows it.
    @ViewBuilder
    private var syncRow: some View {
        if let playlist {
            if playlist.browseId != nil {
                Toggle("sync_with_youtube", isOn: .constant(true))
                    .disabled(true)
            }
        } else if canSync {
            Toggle("sync_with_youtube", isOn: $sync)
        }
    }

    private func save() {
        let title: String = trimmedName
        guard !saving, !title.isEmpty else { return }
        let coverChanged: Bool = cover != initialCover
        var file: String? = nil
        if coverChanged && cover != .auto {
            file = writeCover()
            if file == nil {
                failure = "playlist_cover_failed"
                return
            }
        }
        saving = true
        failure = nil
        Task {
            if let playlist {
                let problem: String?
                do {
                    problem = try await LibraryActionsKt.editPlaylist(
                        playlistId: playlist.id, name: title, cover: file, coverChanged: coverChanged
                    )
                } catch {
                    PlaylistDetailsSheet.removeCover(file)
                    saving = false
                    failure = "playlist_save_failed"
                    return
                }
                if let problem {
                    NoticeCenter.shared.show(String(localized: String.LocalizationValue(problem)), symbol: "exclamationmark.triangle")
                }
                if coverChanged {
                    PlaylistDetailsSheet.removeCover(playlist.thumbnail)
                }
                dismiss()
                return
            }
            let synced: Bool = sync && canSync
            guard let created: Item = try? await LibraryActionsKt.createPlaylist(name: title, cover: file, syncWithYouTube: synced) else {
                PlaylistDetailsSheet.removeCover(file)
                saving = false
                failure = "playlist_create_failed"
                return
            }
            if synced && created.browseId == nil {
                NoticeCenter.shared.show(String(localized: "playlist_created_locally"), symbol: "exclamationmark.triangle")
            }
            dismiss()
            onCreated(created)
        }
    }

    /// The chosen gradient or photo as a square JPEG; its file URL, or nil when it could not be written.
    private func writeCover() -> String? {
        let renderer: ImageRenderer<AnyView> = ImageRenderer(content: AnyView(chosenArt.frame(width: 600, height: 600).clipped()))
        renderer.scale = 1
        guard let data: Data = renderer.uiImage?.jpegData(compressionQuality: 0.85) else { return nil }
        // A new name each time, as images are cached by their URL.
        let file: URL = PlaylistDetailsSheet.coversFolder.appending(path: UUID().uuidString + ".jpg")
        do {
            try FileManager.default.createDirectory(at: PlaylistDetailsSheet.coversFolder, withIntermediateDirectories: true)
            try data.write(to: file)
        } catch {
            return nil
        }
        return file.absoluteString
    }

    /// Deletes a cover chosen on this device; the stored URL's folder may be out of date, its name is not.
    static func removeCover(_ url: String?) {
        guard let url, url.hasPrefix("file:"), let name: String = URL(string: url)?.lastPathComponent else { return }
        try? FileManager.default.removeItem(at: coversFolder.appending(path: name))
    }
}

/// The Delete playlist question: a device-only playlist is gone for good, a synced one also leaves YouTube Music.
func playlistDeleteQuestion(_ titles: [String], synced: Bool) -> String {
    let key: String.LocalizationValue = synced ? "delete_playlist_synced_confirm" : "delete_playlist_device_confirm"
    return String(format: String(localized: key), ListFormatter.localizedString(byJoining: titles))
}

/// The colour-gradient playlist covers.
enum LibraryPlaylistCover {
    static let styleCount: Int = 7

    private static let tops: [Int64] = [0x1C1C1E, 0xFF5E7A, 0x7A5AF8, 0x1F9D8B, 0xF2A33A, 0x2D7FF9, 0xC2409F]
    private static let bottoms: [Int64] = [0xD9D9DE, 0xFF2D55, 0x2B1E6B, 0x0B3D3A, 0xE0452B, 0x12306B, 0x4A1240]

    static func gradient(_ style: Int) -> LinearGradient {
        let index: Int = min(max(style, 0), styleCount - 1)
        return LinearGradient(
            colors: [Color(hex: tops[index]), Color(hex: bottoms[index])],
            startPoint: index % 2 == 0 ? UnitPoint.top : UnitPoint.topLeading,
            endPoint: index % 2 == 0 ? UnitPoint.bottom : UnitPoint.bottomTrailing
        )
    }
}
