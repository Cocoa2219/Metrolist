import Shared
import SwiftUI
import UniformTypeIdentifiers

// Album, playlist and artist pages. The shell reaches them through `Route` (RouteView in Components.swift).

struct AlbumView: View {
    let id: String

    var body: some View {
        DetailLoader(kind: ItemKind.album, id: id, make: { AlbumModel(browseId: id) }) { (detail: Detail, state: DetailState, model: DetailModel) in
            DetailPage(detail: detail, numbered: true, state: state, loadMore: { model.loadMore() }, toggleLibrary: { model.toggleLibrary() })
        }
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct PlaylistView: View {
    let id: String

    var body: some View {
        DetailLoader(kind: ItemKind.playlist, id: id, make: { PlaylistModel(playlistId: id) }) { (detail: Detail, state: DetailState, model: DetailModel) in
            DetailPage(detail: detail, numbered: false, state: state, loadMore: { model.loadMore() }, toggleLibrary: { model.toggleLibrary() })
        }
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct ArtistView: View {
    let id: String

    var body: some View {
        DetailLoader(kind: ItemKind.artist, id: id, make: { ArtistModel(browseId: id) }) { (detail: Detail, state: DetailState, model: DetailModel) in
            ArtistDetailPage(
                detail: detail,
                state: state,
                toggleLibrary: { model.toggleLibrary() },
                playShuffle: { (model as? ArtistModel)?.playShuffle() ?? false },
                hasRadio: (model as? ArtistModel)?.hasRadio ?? false,
                playRadio: { (model as? ArtistModel)?.playRadio() ?? false }
            )
        }
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Makes a page's model, waits for its first load behind `Loader` (progress, retryable error), then
/// hands the content every later state: library changes, more tracks, a failed refresh. A page opened
/// lately shows what it had at once and refreshes behind it.
struct DetailLoader<Content: View>: View {
    let kind: ItemKind
    let id: String
    let make: () -> DetailModel
    @ViewBuilder let content: (Detail, DetailState, DetailModel) -> Content

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        let key: String = String(describing: kind) + ":" + id
        // Read before the first frame, so a cached page never shows the skeleton. The box is made on first use: a spare one costs nothing.
        let cached: DetailState? = app.cachedPage(key) as? DetailState
        Loader(
            load: { () async throws -> (box: ScreenBox<DetailModel>, cached: DetailState?) in
                // A box whose load failed is dropped here, which closes its model; retrying makes a new one.
                let box: ScreenBox<DetailModel> = ScreenBox<DetailModel>(make)
                try await box.model.awaitLoaded()
                return (box, nil)
            },
            content: { (loaded: (box: ScreenBox<DetailModel>, cached: DetailState?)) in
                DetailObserver(box: loaded.box, make: make, cached: loaded.cached, cacheKey: key, content: content)
            },
            loading: AnyView(DetailSkeleton(kind: kind)),
            initial: cached.map { (page: DetailState) -> (box: ScreenBox<DetailModel>, cached: DetailState?) in
                (box: ScreenBox<DetailModel>(make), cached: page)
            }
        )
    }
}

/// The header artwork in its final place while the page loads.
struct DetailSkeleton: View {
    let kind: ItemKind

    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @Environment(\.colorScheme) private var colorScheme: ColorScheme
    @Environment(\.morphHeaderID) private var headerID: MorphID?

    var body: some View {
        // Item pages show the header artwork in place, without the shimmer.
        if headerID == nil {
            shape.skeleton()
        } else {
            shape
        }
    }

    @ViewBuilder
    private var shape: some View {
        let wide: Bool = sizeClass == .regular
        if kind == ItemKind.artist {
            ScrollView {
                VStack(spacing: 0) {
                    DetailHeroImage(url: nil, height: DetailMetrics.heroHeight, horizontal: wide, morphs: true)
                        .frame(width: wide ? DetailMetrics.heroHeight : nil)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    SkeletonRows(count: 8).padding(.top, 24)
                }
            }
            .ignoresSafeArea(.container, edges: .top)
        } else {
            let playlist: Bool = kind == ItemKind.playlist
            ScrollView {
                VStack(spacing: 0) {
                    artwork(wide: wide, playlist: playlist)
                        .padding(.top, DetailHeader.artworkTop(wide: wide, playlist: playlist))
                        .padding(.leading, wide ? DetailMetrics.padMargin : 0)
                        .frame(maxWidth: .infinity, alignment: wide ? Alignment.leading : Alignment.center)
                    SkeletonRows(count: 8).padding(.top, 24)
                }
            }
        }
    }

    private func artwork(wide: Bool, playlist: Bool) -> some View {
        let size: CGFloat = DetailHeader.artworkSize(wide: wide)
        let radius: CGFloat = DetailHeader.artworkRadius(playlist: playlist)
        let tile: String? = headerID.flatMap { (header: MorphID) -> String? in
            guard case .item(let id) = header else { return nil }
            return builtInTileSymbol(id: id, thumbnail: nil)
        }
        return Group {
            if let tile {
                LikedSongsArtwork(radius: radius, symbol: tile).frame(width: size, height: size)
            } else {
                Artwork(url: nil, size: size, radius: radius, shadow: true)
            }
        }
        // Where the tile's cover lands before the page has loaded; the page's header takes over in the same place.
        .morphAnchor(headerID, role: MorphRole.header, style: DetailHeader.morphStyle(radius: radius, scheme: colorScheme))
    }
}

private struct DetailObserver<Content: View>: View {
    let make: () -> DetailModel
    /// What the page showed when it was last open; it stays up until the model has content of its own.
    let cached: DetailState?
    let cacheKey: String
    let content: (Detail, DetailState, DetailModel) -> Content

    @Environment(AppModel.self) private var app: AppModel
    @State private var box: ScreenBox<DetailModel>
    /// Bumped to observe a new model in place of one whose refresh failed.
    @State private var attempt: Int = 0
    @State private var state: DetailState?
    /// A refresh with fewer tracks than the cached page, held while it may still grow: a long playlist loads its pages one by one.
    @State private var held: DetailState?
    /// The cached page is up because its refresh failed; the model is tried again when the connection is back.
    @State private var refreshFailed: Bool = false
    /// A page that had content and has none left, no longer loading, was deleted elsewhere (a library playlist).
    @State private var hadDetail: Bool = false
    /// The kind of that page: only a playlist is said to be unavailable.
    @State private var lastKind: ItemKind?

    init(
        box: ScreenBox<DetailModel>,
        make: @escaping () -> DetailModel,
        cached: DetailState?,
        cacheKey: String,
        content: @escaping (Detail, DetailState, DetailModel) -> Content
    ) {
        _box = State(initialValue: box)
        self.make = make
        self.cached = cached
        self.cacheKey = cacheKey
        self.content = content
    }

    var body: some View {
        let current: DetailState = state ?? cached ?? box.model.state.value
        Group {
            if let detail: Detail = current.detail {
                content(detail, current, box.model)
            } else if (hadDetail || cached != nil) && !current.isLoading && (lastKind ?? cached?.detail?.kind) == ItemKind.playlist {
                ContentUnavailableView("playlist_unavailable", systemImage: "music.note.list")
            }
        }
        .task(id: attempt) {
            let generation: String = app.reloadKey
            for await next in box.model.state {
                if state == nil, let cached {
                    // The cached page stays while it refreshes (an artist first comes from the library alone), and when the refresh fails.
                    if next.isLoading || next.error != nil {
                        refreshFailed = !next.isLoading
                        continue
                    }
                    if let live: Detail = next.detail, let shown: Detail = cached.detail, live.tracks.count < shown.tracks.count {
                        held = next
                        continue
                    }
                }
                show(next, generation: generation)
            }
        }
        .task(id: held?.detail?.tracks.count) {
            // A shorter refresh that stopped growing is the page as it now is (tracks removed elsewhere).
            guard held != nil else { return }
            let generation: String = app.reloadKey
            try? await Task.sleep(for: .seconds(2))
            if !Task.isCancelled && state == nil, let held {
                show(held, generation: generation)
            }
        }
        .onChange(of: app.isOnline) { (_: Bool, online: Bool) in
            if online && refreshFailed {
                refreshFailed = false
                held = nil
                box = ScreenBox<DetailModel>(make)
                attempt += 1
            }
        }
    }

    private func show(_ next: DetailState, generation: String) {
        if let detail: Detail = next.detail {
            hadDetail = true
            lastKind = detail.kind
            // Only a clean page is kept: a failed refresh would replace good content with its error.
            if !next.isLoading && next.error == nil {
                app.cachePage(cacheKey, next, under: generation)
            }
        } else {
            app.forgetPage(cacheKey)
        }
        refreshFailed = false
        held = nil
        state = next
    }
}

/// The pull-down search field of a track list, where the page has one.
private struct DetailSearch: ViewModifier {
    let enabled: Bool
    @Binding var query: String

    func body(content: Content) -> some View {
        if enabled {
            content.searchable(text: $query, placement: .navigationBarDrawer(displayMode: .automatic), prompt: Text("search"))
        } else {
            content
        }
    }
}

/// A failed refresh or page, shown in line with the content it could not update.
struct DetailErrorRow: View {
    let message: String

    var body: some View {
        Label(message, systemImage: "wifi.exclamationmark")
            .font(Theme.Fonts.rowSubtitle)
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, Theme.Spacing.margin)
            .padding(.vertical, 12)
    }
}

// MARK: - Metrics, colours, text

/// Measured in detail.md and ipad.md; only what Theme does not already carry.
enum DetailMetrics {
    static let playWidth: CGFloat = 154
    static let roundButton: CGFloat = 50
    static let albumRadius: CGFloat = 19
    static let playlistRadius: CGFloat = 12
    /// Row pitch minus the separator.
    static let albumRowHeight: CGFloat = 51
    static let albumTallRowHeight: CGFloat = 71
    static let artworkRowHeight: CGFloat = 55.5
    static let numberLeading: CGFloat = 10
    static let numberColumn: CGFloat = 37
    static let numberGap: CGFloat = 10
    static let artworkGap: CGFloat = 12
    static let menuButton: CGFloat = 44
    /// Leading edge of the header on iPad, and how far its rows move in.
    static let padMargin: CGFloat = 29
    static let padRowInset: CGFloat = 28
    static let padHeaderGap: CGFloat = 21
    static let padArtwork: CGFloat = 300
    static let heroHeight: CGFloat = 420
    static let heroPlay: CGFloat = 73
    static let heroButtonGap: CGFloat = 24
    static let latestArtwork: CGFloat = 90
    static let latestRadius: CGFloat = 20
    static let latestMaxWidth: CGFloat = 420
    static let songsPerColumn: Int = 4
    /// From this many tracks an album gets the search field.
    static let searchableAlbumLength: Int = 30
}

/// The colours of a tinted page, derived from the artwork and the colour scheme.
struct DetailTint {
    let isDark: Bool
    let background: Color
    let secondary: Color
    let separator: Color
    let buttonFill: Color
    let cardFill: Color
    /// Laid over the page colour behind the shelves under a track list.
    let band: Color
    let glow: Color

    init(palette: ArtworkPalette?, scheme: ColorScheme) {
        let dark: Bool = scheme == .dark
        isDark = dark
        separator = Color.primary.opacity(dark ? 0.13 : 0.10)
        buttonFill = Color.primary.opacity(dark ? 0.12 : 0.075)
        cardFill = Color.primary.opacity(dark ? 0.15 : 0.06)
        band = dark ? Color.black.opacity(0.18) : Color.white.opacity(0.4)
        glow = Color.white.opacity(dark ? 0.06 : 0.5)
        if let palette {
            let grey: Bool = palette.saturation < 0.08
            background = palette.pageBackground(scheme)
            if dark {
                secondary = Color(hue: palette.hue, saturation: grey ? 0 : 0.14, brightness: 0.85)
            } else {
                secondary = Color(hue: palette.hue, saturation: grey ? 0 : 0.2, brightness: 0.42)
            }
        } else {
            background = Color(uiColor: .systemBackground)
            secondary = Color.secondary
        }
    }
}

enum DetailText {
    static func songCount(_ count: Int) -> String {
        counted("n_song", count)
    }

    static func duration(seconds: Int) -> String {
        let minutes: Int = seconds / 60
        let hours: Int = minutes / 60
        let rest: Int = minutes % 60
        let minuteText: String = counted("minute", rest)
        if hours == 0 {
            return minuteText
        }
        let hourText: String = counted("n_hour", hours)
        return rest == 0 ? hourText : hourText + " " + minuteText
    }

    static func counted(_ key: String, _ count: Int) -> String {
        String.localizedStringWithFormat(NSLocalizedString(key, comment: ""), count)
    }

    /// "12 songs, 43 minutes"
    static func countAndDuration(_ detail: Detail) -> String {
        let songs: String = songCount(Int(detail.trackCount))
        let seconds: Int = Int(detail.durationSeconds)
        return seconds < 60 ? songs : songs + ", " + duration(seconds: seconds)
    }

    /// "Album · Year" under an artist's top song.
    static func songSubtitle(_ item: Item) -> String? {
        var parts: [String] = []
        if let album: String = item.album {
            parts.append(album)
        }
        if let year: KotlinInt = item.year {
            parts.append(String(year.intValue))
        }
        return parts.isEmpty ? item.subtitle : parts.joined(separator: " · ")
    }
}

/// Mirrors the shared download states.
@MainActor
@Observable
final class DetailDownloadStore {
    static let shared: DetailDownloadStore = DetailDownloadStore()

    enum Status {
        case none
        case running
        case done
        case failed
    }

    private var states: [String: DownloadState] = [:]
    private var downloadedCollections: Set<String> = []

    /// Follows the downloads for as long as the app runs; the first answer also brings the song rows in line with the files.
    func observe() async {
        for await next in DownloadsKt.downloadStates() {
            states = next
        }
    }

    func isDownloaded(_ id: String) -> Bool {
        state(id) == DownloadState.completed
    }

    /// The state of one song's download; nil for a song that is not downloaded or on its way.
    /// A song inside a video ("id#245") plays from the download of the video.
    func state(_ id: String) -> DownloadState? {
        states[id] ?? states[String(id.prefix { (character: Character) -> Bool in character != "#" })]
    }

    /// Follows the albums and library playlists whose every song is downloaded.
    func observeCollections() async {
        for await ids in DownloadsKt.downloadedCollectionIds() {
            downloadedCollections = Set<String>(ids)
        }
    }

    func isFullyDownloaded(_ item: Item) -> Bool {
        downloadedCollections.contains(item.id)
    }

    /// `ids` are the songs the button stands for.
    func status(ids: [String]) -> Status {
        var done: Int = 0
        var failed: Bool = false
        for id in ids {
            guard let state: DownloadState = state(id) else { continue }
            switch state {
            case .queued, .downloading, .removing: return Status.running
            case .completed: done += 1
            case .failed, .stopped: failed = true
            }
        }
        if failed {
            return Status.failed
        }
        return !ids.isEmpty && done == ids.count ? Status.done : Status.none
    }

    /// Downloads `items`, or removes them when they are downloaded or on their way.
    func toggle(items: [Item]) {
        let ids: [String] = items.map { (item: Item) -> String in item.id }
        switch status(ids: ids) {
        case .done, .running:
            for id in ids {
                DownloadsKt.removeDownload(id: id)
            }
        case .none, .failed:
            DownloadsKt.download(items: items)
        }
    }
}

/// A row of a playlist in song edit mode; `position` is its place in the playlist when the page last answered.
struct DetailEditRow: Identifiable {
    let id: String
    let item: Item
    let position: Int
}

extension Detail {
    var trackIds: [String] {
        tracks.map { (item: Item) -> String in item.id }
    }
}

// MARK: - Album and playlist page

struct DetailPage: View {
    let detail: Detail
    let numbered: Bool
    let state: DetailState
    /// Called when the end of the track list comes on screen.
    let loadMore: () -> Void
    /// Saves the page to the library or takes it out.
    let toggleLibrary: () -> Void

    @State private var palette: ArtworkPalette?
    @State private var showsTitle: Bool = false
    @State private var showsAbout: Bool = false
    @State private var deleting: Bool = false
    @State private var addingSongs: Bool = false
    @State private var editMode: EditMode = .inactive
    @State private var editRows: [DetailEditRow] = []
    /// The playlist places of the rows while editing, in the order shown: a moved row takes the place of the row it lands on.
    @State private var slots: [Int] = []
    @State private var selection: Set<String> = []
    @State private var query: String = ""
    @Environment(\.dismiss) private var dismiss: DismissAction
    @Environment(\.padMiniPlayerRoom) private var padMiniPlayerRoom: CGFloat
    @Environment(\.colorScheme) private var colorScheme: ColorScheme
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        let tint: DetailTint = DetailTint(palette: palette, scheme: colorScheme)
        return list(tint)
        .onScrollGeometryChange(for: Bool.self) { (geometry: ScrollGeometry) -> Bool in
            geometry.contentOffset.y + geometry.contentInsets.top > titleThreshold
        } action: { (_: Bool, shown: Bool) in
            withAnimation(.easeInOut(duration: 0.2)) {
                showsTitle = shown
            }
        }
        .background(tint.background.ignoresSafeArea())
        .modifier(DetailSearch(enabled: isSearchable && !editMode.isEditing, query: $query))
        .onChange(of: needle.isEmpty) {
            // The search covers the whole playlist, so the pages not yet loaded are fetched.
            if !needle.isEmpty {
                loadMore()
            }
        }
        .environment(\.hidesCompletedDownloadMark, detail.id == downloadedSongsID)
        .navigationTitle(Text(verbatim: showsTitle || editMode.isEditing ? detail.title : ""))
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if editMode.isEditing {
                selectionBar
            }
        }
        .onChange(of: detail.trackIds) {
            if editMode.isEditing {
                syncEditRows()
            }
        }
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if editMode.isEditing {
                    Button(role: .confirm) {
                        stopEditing()
                    }
                } else {
                    pageButtons
                }
            }
        }
        .tint(Color.primary)
        .sheet(isPresented: $showsAbout) {
            DetailAboutSheet(detail: detail)
        }
        .sheet(isPresented: $addingSongs) {
            AddSongsSheet(playlistId: detail.id, present: Set(detail.trackIds))
        }
        .task(id: detail.thumbnail) {
            let loaded: ArtworkPalette? = await ArtworkPalette.load(detail.thumbnail)
            withAnimation(.easeInOut(duration: 0.3)) {
                palette = loaded
            }
        }
    }

    @ViewBuilder
    private var pageButtons: some View {
        if detail.id == likedSongsID || detail.id == downloadedSongsID {
            sortMenu
        } else if !isBuiltIn && !detail.isEditable {
            // The user's own playlists are deleted, never unsaved.
            libraryButton
        }
        if canEditSongs {
            Button {
                startEditing()
            } label: {
                Label("edit", systemImage: "pencil")
            }
            // No reordering while the rows are filtered.
            .disabled(detail.tracks.isEmpty || !needle.isEmpty)
        }
        DetailMoreMenu(
            detail: detail,
            app: app,
            player: player,
            showsAbout: $showsAbout,
            onDelete: deleteAction
        )
        // On the menu, so that on iPad the question points at it rather than at the middle of the page.
        .confirmationDialog(
            Text(verbatim: playlistDeleteQuestion([detail.title], synced: detail.browseId != nil)),
            isPresented: $deleting,
            titleVisibility: .visible
        ) {
            Button(role: .destructive) {
                LibraryActionsKt.deletePlaylist(playlistId: detail.id)
                PlaylistDetailsSheet.removeCover(detail.thumbnail)
                dismiss()
            } label: {
                Text("delete_playlist")
            }
        }
    }

    private var isWide: Bool { sizeClass == .regular }

    /// Only a playlist of the user's own can be deleted.
    private var deleteAction: (() -> Void)? {
        guard detail.isEditable else { return nil }
        return {
            deleting = true
        }
    }

    private var removeTitle: LocalizedStringKey {
        switch detail.id {
        case likedSongsID: return "unlike"
        case downloadedSongsID: return "remove_download"
        default: return "remove_from_playlist"
        }
    }

    private var removeSymbol: String {
        detail.id == likedSongsID ? "heart.slash" : "trash"
    }

    /// Only a playlist of the user's own can lose a song; Liked songs unlikes it, Downloaded drops its download.
    private func removal(of track: Item) -> (() -> Void)? {
        if detail.id == likedSongsID {
            return { player.toggleFavourite(track) }
        }
        if detail.id == downloadedSongsID {
            return { _ = LibraryActionsKt.removeFromLibrary(kind: LibraryKind.downloaded, item: track) }
        }
        guard detail.isEditable else { return nil }
        let playlistId: String = detail.id
        return {
            Task { @MainActor in
                guard let position: KotlinInt = try? await DetailKt.removeSongFromPlaylist(playlistId: playlistId, songId: track.id)
                else { return }
                // A redo removes the first entry again, which is the restored one unless the song was in twice.
                NoticeCenter.shared.removed(track.title, action: String(localized: "remove_from_playlist")) {
                    LibraryActionsKt.restoreSongToPlaylist(playlistId: playlistId, item: track, position: position.int32Value)
                } remove: {
                    Task {
                        _ = try? await DetailKt.removeSongFromPlaylist(playlistId: playlistId, songId: track.id)
                    }
                }
            }
        }
    }

    // MARK: Song edit mode

    /// A playlist of the user's own whose rows know their places in it.
    private var canEditSongs: Bool {
        detail.isEditable && !isBuiltIn && detail.trackPositions.count == detail.tracks.count
    }

    /// Rows can be moved only while they are shown in the playlist's own order (not sorted).
    private var canReorder: Bool {
        let positions: [Int] = detail.trackPositions.map { (position: KotlinInt) -> Int in Int(position.intValue) }
        return zip(positions, positions.dropFirst()).allSatisfy { (pair: (Int, Int)) -> Bool in pair.0 < pair.1 }
    }

    /// One List for the page and for song edit mode, which shows only the rows; a List for the system swipe actions.
    private func list(_ tint: DetailTint) -> some View {
        let shown: [(offset: Int, element: Item)] = shownTracks
        let tracks: [Item] = shown.map { (row: (offset: Int, element: Item)) -> Item in row.element }
        // A selection only in edit mode: outside it a plain List, like the Library lists, whose rows swipe.
        return Group {
            if editMode.isEditing {
                List(selection: $selection) {
                    editRowsList
                }
            } else {
                List {
                    Group {
                        // As in a ScrollView: a button of the default style must not turn its whole row into the
                        // button. Not on the List, where it would reach the rows' swipe buttons too.
                        DetailHeader(detail: detail, tracks: tracks, tint: tint, wide: isWide, showsAbout: $showsAbout)
                            .buttonStyle(.borderless)
                        trackList(tint, shown: shown, tracks: tracks)
                        footer
                            .buttonStyle(.borderless)
                        shelves(tint)
                            .buttonStyle(.borderless)
                    }
                    .foregroundStyle(Color.primary, tint.secondary, tint.secondary.opacity(0.6))
                    .plainListRow()
                }
            }
        }
        .plainList()
        .contentMargins(.bottom, detail.shelves.isEmpty && !editMode.isEditing ? 40 : 0, for: .scrollContent)
        .environment(\.editMode, $editMode)
        // A new List for edit mode, as before: no diff of a long playlist's rows under the animation.
        .id(editMode.isEditing)
    }

    private var editRowsList: some View {
        ForEach(editRows) { (row: DetailEditRow) in
            ItemRow(item: row.item, showsAccessory: false)
                .listRowInsets(EdgeInsets(top: 4, leading: margin, bottom: 4, trailing: margin))
                .listRowBackground(Color.clear)
        }
        .onMove(perform: canReorder ? { (source: IndexSet, destination: Int) in move(source, destination) } : nil)
        .onDelete { (offsets: IndexSet) in
            remove(at: Array(offsets))
        }
    }

    /// Takes the checked rows out, behind one notice.
    private var selectionBar: some View {
        Button(role: .destructive) {
            let checked: [Int] = editRows.indices.filter { (index: Int) -> Bool in selection.contains(editRows[index].id) }
            remove(at: checked)
        } label: {
            Label("remove_from_playlist", systemImage: "trash")
                .frame(maxWidth: .infinity)
        }
        .font(Theme.Fonts.headline)
        .frame(height: Theme.Size.buttonHeight)
        .glassEffect(.regular, in: .capsule)
        .disabled(selection.isEmpty)
        .padding(.horizontal, margin)
        .padding(.bottom, 10 + padMiniPlayerRoom)
    }

    private func startEditing() {
        selection = []
        syncEditRows()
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

    /// Rebuilds the rows from the page. A row is named by its song and which of that song's entries it is,
    /// so that rows and checks stay put when the playlist answers with its new order.
    private func syncEditRows() {
        var seen: [String: Int] = [:]
        var rows: [DetailEditRow] = []
        for (item, position) in zip(detail.tracks, detail.trackPositions) {
            let entry: Int = seen[item.id, default: 0]
            seen[item.id] = entry + 1
            rows.append(DetailEditRow(id: item.id + "#" + String(entry), item: item, position: Int(position.intValue)))
        }
        editRows = rows
        slots = canReorder ? rows.map { (row: DetailEditRow) -> Int in row.position } : []
        selection.formIntersection(rows.map { (row: DetailEditRow) -> String in row.id })
    }

    /// The place in the playlist of the row shown at `index`.
    private func position(at index: Int) -> Int {
        slots.indices.contains(index) ? slots[index] : editRows[index].position
    }

    private func move(_ source: IndexSet, _ destination: Int) {
        guard source.count == 1, let from: Int = source.first else { return }
        // `destination` counts the rows before the move; the row ends up where the row at `target` was.
        let target: Int = destination > from ? destination - 1 : destination
        guard target != from, editRows.indices.contains(target) else { return }
        LibraryActionsKt.movePlaylistSong(playlistId: detail.id, from: Int32(position(at: from)), to: Int32(position(at: target)))
        editRows.move(fromOffsets: source, toOffset: destination)
    }

    /// Single and checked removals alike never ask; the notice offers Undo for all of them at once.
    private func remove(at indices: [Int]) {
        let chosen: [Int] = indices.filter { (index: Int) -> Bool in editRows.indices.contains(index) }.sorted()
        guard !chosen.isEmpty else { return }
        let playlistId: String = detail.id
        let items: [Item] = chosen.map { (index: Int) -> Item in editRows[index].item }
        let removed: [Int] = chosen.map { (index: Int) -> Int in position(at: index) }
        let positions: [KotlinInt] = removed.map { (place: Int) -> KotlinInt in KotlinInt(int: Int32(place)) }
        let songIds: [String] = items.map { (item: Item) -> String in item.id }
        LibraryActionsKt.removePlaylistSongs(playlistId: playlistId, positions: positions, songIds: songIds)
        // Later places move up by the removed places before them; hidden songs keep theirs in between.
        let shifted: (Int) -> Int = { (place: Int) -> Int in
            place - removed.filter { (gone: Int) -> Bool in gone < place }.count
        }
        withAnimation {
            slots = slots.enumerated()
                .filter { (entry: (offset: Int, element: Int)) -> Bool in !chosen.contains(entry.offset) }
                .map { (entry: (offset: Int, element: Int)) -> Int in shifted(entry.element) }
            editRows = editRows.enumerated()
                .filter { (entry: (offset: Int, element: DetailEditRow)) -> Bool in !chosen.contains(entry.offset) }
                .map { (entry: (offset: Int, element: DetailEditRow)) -> DetailEditRow in
                    DetailEditRow(id: entry.element.id, item: entry.element.item, position: shifted(entry.element.position))
                }
        }
        selection = []
        let title: String = items.count == 1 ? items[0].title : DetailText.songCount(items.count)
        NoticeCenter.shared.removed(title, quoted: items.count == 1, action: String(localized: "remove_from_playlist")) {
            LibraryActionsKt.restorePlaylistSongs(playlistId: playlistId, items: items, positions: positions)
        } remove: {
            LibraryActionsKt.removePlaylistSongs(playlistId: playlistId, positions: positions, songIds: songIds)
        }
    }

    /// Above the songs of a playlist of the user's own, as in Music.
    private func addSongsRow(_ tint: DetailTint, inset: CGFloat) -> some View {
        let leading: CGFloat = inset + Theme.Spacing.listMargin
        return VStack(spacing: 0) {
            Button {
                addingSongs = true
            } label: {
                HStack(spacing: DetailMetrics.artworkGap) {
                    RoundedRectangle(cornerRadius: Theme.Radius.rowArtwork, style: .continuous)
                        .fill(Color.secondary.opacity(0.15))
                        .frame(width: Theme.Size.rowArtwork, height: Theme.Size.rowArtwork)
                        .overlay {
                            Image(systemName: "plus")
                                .font(Font.title3.weight(.medium))
                        }
                    Text("add_songs")
                    Spacer(minLength: 0)
                }
                .foregroundStyle(Theme.accent)
                .padding(.leading, leading)
                .frame(minHeight: DetailMetrics.artworkRowHeight)
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            Rectangle()
                .fill(tint.separator)
                .frame(height: 0.5)
                .padding(.leading, leading + Theme.Size.rowArtwork + DetailMetrics.artworkGap)
                .padding(.trailing, leading)
        }
    }

    /// The scroll distance after which the big title is under the bar.
    private var titleThreshold: CGFloat { isWide ? 120 : 330 }

    private var margin: CGFloat {
        if isWide {
            return DetailMetrics.padMargin
        }
        return numbered ? Theme.Spacing.margin : Theme.Spacing.listMargin
    }

    /// The built-in playlists: always in the library; Liked and Downloaded are ordered by the shared song sort.
    private var isBuiltIn: Bool { isBuiltInPlaylist(detail.id) }

    /// Playlists and long albums can be searched.
    private var isSearchable: Bool {
        detail.kind == ItemKind.playlist || detail.tracks.count >= DetailMetrics.searchableAlbumLength
    }

    private var needle: String { query.trimmingCharacters(in: .whitespaces) }

    /// The tracks that match the search, with their places on the page.
    private var shownTracks: [(offset: Int, element: Item)] {
        let all: [(offset: Int, element: Item)] = Array(detail.tracks.enumerated())
        let text: String = needle
        guard !text.isEmpty else { return all }
        return all.filter { (row: (offset: Int, element: Item)) -> Bool in row.element.matches(text) }
    }

    /// The songs come from the database already in this order, so playing a row follows what is shown.
    private var sortMenu: some View {
        let settings: AppSettings = AppSettings.shared
        return Menu {
            Picker(selection: settings.binding(TextSetting.songSortType)) {
                Text("sort_by_create_date").tag("CREATE_DATE")
                Text("sort_by_name").tag("NAME")
                Text("sort_by_artist").tag("ARTIST")
                Text("sort_by_play_time").tag("PLAY_TIME")
            } label: {
                EmptyView()
            }
            .pickerStyle(.inline)
            Picker(selection: settings.binding(BoolSetting.songSortDescending)) {
                Label("sort_ascending", systemImage: "arrow.up").tag(false)
                Label("sort_descending", systemImage: "arrow.down").tag(true)
            } label: {
                EmptyView()
            }
            .pickerStyle(.inline)
        } label: {
            Image(systemName: "arrow.up.arrow.down")
        }
        .accessibilityLabel(Text("sort"))
    }

    private var libraryButton: some View {
        let added: Bool = state.inLibrary || player.isFavourite(detail.id)
        let label: LocalizedStringKey = added ? "remove_from_library" : "add_to_library"
        return Button {
            toggleLibrary()
        } label: {
            Image(systemName: added ? "checkmark" : "plus")
                .contentTransition(.symbolEffect(.replace))
        }
        .accessibilityLabel(Text(label))
    }

    /// List rows: each track, then what stands at the end of the list.
    @ViewBuilder
    private func trackList(_ tint: DetailTint, shown: [(offset: Int, element: Item)], tracks: [Item]) -> some View {
        let inset: CGFloat = isWide ? DetailMetrics.padRowInset : 0
        if numbered && !isWide {
            Rectangle()
                .fill(tint.separator)
                .frame(height: 1)
                .padding(.horizontal, margin)
        }
        if detail.isEditable && !isBuiltIn && needle.isEmpty {
            addSongsRow(tint, inset: inset)
        }
        ForEach(Array(shown.enumerated()), id: \.element.offset) { index, row in
            let track: Item = row.element
            DetailTrackRow(
                item: track,
                number: numbered ? row.offset + 1 : nil,
                subtitle: rowSubtitle(track),
                tint: tint,
                leadingInset: inset,
                fullSeparator: index == tracks.count - 1,
                showsDuration: isWide,
                onRemove: removal(of: track),
                removeTitle: removeTitle,
                removeSymbol: removeSymbol,
                removalInMenu: !isBuiltIn
            ) {
                ItemActions.play(tracks, at: index)
            }
        }
        if tracks.isEmpty && !needle.isEmpty {
            ContentUnavailableView.search(text: needle)
        }
        if state.isLoadingMore {
            ProgressView()
                .frame(maxWidth: .infinity)
                .padding(.vertical, 12)
        }
        if let failure: String = state.error {
            DetailErrorRow(message: failure)
        }
        Color.clear
            .frame(height: 1)
            // On the whole page's count: a page that adds no match must still ask for the next.
            .task(id: detail.tracks.count) {
                loadMore()
            }
    }

    /// Album rows name the artist only when it is not the album's own.
    private func rowSubtitle(_ track: Item) -> String? {
        if !numbered {
            return track.subtitle
        }
        guard let artists: String = track.subtitle, artists != detail.artist else { return nil }
        return artists
    }

    private var footer: some View {
        VStack(alignment: .leading, spacing: 2) {
            if let date: String = detail.releaseDate {
                Text(verbatim: date)
            }
            Text(verbatim: DetailText.countAndDuration(detail))
            if let label: String = detail.label {
                Text(verbatim: "℗ " + label)
            }
        }
        .font(Theme.Fonts.rowSubtitle)
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, margin)
        .padding(.top, numbered ? 24 : 14)
    }

    @ViewBuilder
    private func shelves(_ tint: DetailTint) -> some View {
        if !detail.shelves.isEmpty {
            ShelfList(shelves: detail.shelves)
                .padding(.top, 20)
                .padding(.bottom, 30)
                .frame(maxWidth: .infinity, alignment: .leading)
                // The band runs on below the content, under the tab bar.
                .background {
                    tint.band.padding(.bottom, -800)
                }
                .padding(.top, 33)
        }
    }
}

/// Artwork, title, artist, meta line, buttons and description: stacked on compact width, side by side on iPad.
struct DetailHeader: View {
    let detail: Detail
    /// What Play and Shuffle play: the tracks that match the search.
    let tracks: [Item]
    let tint: DetailTint
    let wide: Bool
    @Binding var showsAbout: Bool

    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.colorScheme) private var colorScheme: ColorScheme
    @Environment(\.morphHeaderID) private var headerID: MorphID?

    // Shared with `DetailSkeleton`, which must put the artwork exactly where this header does.

    static func artworkSize(wide: Bool) -> CGFloat { wide ? DetailMetrics.padArtwork : Theme.Size.detailArtwork }
    static func artworkRadius(playlist: Bool) -> CGFloat { playlist ? DetailMetrics.playlistRadius : DetailMetrics.albumRadius }
    static func artworkTop(wide: Bool, playlist: Bool) -> CGFloat { wide ? 16 : (playlist ? 12 : 18) }
    static func morphStyle(radius: CGFloat, scheme: ColorScheme) -> MorphStyle {
        MorphStyle(radius: radius, shadow: MorphShadow(color: Theme.cardShadow(scheme), radius: 15, y: 8))
    }

    var body: some View {
        if wide {
            wideLayout
        } else {
            compactLayout
        }
    }

    private var isPlaylist: Bool { detail.kind == ItemKind.playlist }

    private var aboutText: String? {
        guard let about: String = detail.about, !about.isEmpty else { return nil }
        return about
    }

    private var compactLayout: some View {
        VStack(spacing: 0) {
            artwork
                .padding(.top, DetailHeader.artworkTop(wide: wide, playlist: isPlaylist))
            titleBlock(centered: true)
                .padding(.top, isPlaylist ? 16 : 34)
            DetailPlayButtons(detail: detail, tracks: tracks, tint: tint)
                .padding(.top, 17)
            if let about: String = aboutText {
                DetailDescription(text: about, tint: tint, showsAbout: $showsAbout)
                    .padding(.top, 16)
            }
        }
        .padding(.horizontal, Theme.Spacing.margin)
        .padding(.bottom, isPlaylist ? 12 : 8)
        .frame(maxWidth: .infinity)
    }

    private var wideLayout: some View {
        HStack(alignment: .bottom, spacing: DetailMetrics.padHeaderGap) {
            artwork
            VStack(alignment: .leading, spacing: 0) {
                titleBlock(centered: false)
                if let about: String = aboutText {
                    DetailDescription(text: about, tint: tint, showsAbout: $showsAbout)
                        .padding(.top, 10)
                }
                DetailPlayButtons(detail: detail, tracks: tracks, tint: tint)
                    .padding(.top, 16)
            }
            Spacer(minLength: 0)
        }
        .padding(.leading, DetailMetrics.padMargin)
        .padding(.trailing, Theme.Spacing.padMargin)
        .padding(.top, DetailHeader.artworkTop(wide: wide, playlist: isPlaylist))
        .padding(.bottom, 16)
    }

    private var artwork: some View {
        let radius: CGFloat = DetailHeader.artworkRadius(playlist: isPlaylist)
        let size: CGFloat = DetailHeader.artworkSize(wide: wide)
        return ItemArtwork(item: detail.asItem(), size: size, radius: radius, shadow: true)
            .overlay {
                // Keeps a white cover apart from a pale page.
                RoundedRectangle(cornerRadius: radius, style: .continuous)
                    .strokeBorder(Color.primary.opacity(0.08), lineWidth: 0.5)
            }
            // Inside the glow, which stays while the cover is flying.
            .morphAnchor(headerID, role: MorphRole.header, style: DetailHeader.morphStyle(radius: radius, scheme: colorScheme))
            .background {
                RadialGradient(
                    colors: [tint.glow, tint.glow.opacity(0)],
                    center: .center,
                    startRadius: 60,
                    endRadius: 250
                )
                .frame(width: 500, height: 500)
                .allowsHitTesting(false)
            }
    }

    private func titleBlock(centered: Bool) -> some View {
        VStack(alignment: centered ? .center : .leading, spacing: 0) {
            HStack(spacing: 6) {
                Text(verbatim: detail.title)
                    .font(wide ? Theme.Fonts.largeTitle : Font.title.bold())
                    .multilineTextAlignment(centered ? .center : .leading)
                    .lineLimit(2)
                if detail.isExplicit {
                    ExplicitBadge()
                }
            }
            byline
                .padding(.top, 2)
            if let meta: String = metaLine {
                Text(verbatim: meta)
                    .font(Font.caption2.weight(.semibold))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .padding(.top, 5)
            }
        }
    }

    @ViewBuilder
    private var byline: some View {
        if let name: String = detail.artist ?? detail.subtitle {
            if let artistId: String = detail.artistId, detail.kind == ItemKind.album {
                // A plain button: a NavigationLink in a List row can take the whole row's tap.
                Button {
                    app.open(Route.artist(artistId))
                } label: {
                    bylineText(name)
                }
                .buttonStyle(.plain)
            } else {
                bylineText(name)
            }
        }
    }

    private func bylineText(_ name: String) -> some View {
        Text(verbatim: name)
            .font(wide ? Font.body : Font.callout)
            .foregroundStyle(.secondary)
            .lineLimit(1)
    }

    private var metaLine: String? {
        if isPlaylist {
            return DetailText.songCount(Int(detail.trackCount))
        }
        var parts: [String] = []
        if let genre: String = detail.genre {
            parts.append(genre)
        }
        if let year: KotlinInt = detail.year {
            parts.append(String(year.intValue))
        }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }
}

/// Shuffle, Play and Download in one row.
struct DetailPlayButtons: View {
    let detail: Detail
    let tracks: [Item]
    let tint: DetailTint

    var body: some View {
        HStack(spacing: Theme.Spacing.buttonGap) {
            DetailRoundButton(systemImage: "shuffle", label: "shuffle", tint: tint) {
                ItemActions.play(tracks, shuffled: true)
            }
            playButton
            // Of the built-in playlists only Liked can be downloaded; Downloaded keeps its button to remove them all.
            if !isBuiltInPlaylist(detail.id) || detail.id == likedSongsID || detail.id == downloadedSongsID {
                DetailDownloadButton(detail: detail, tint: tint)
            }
        }
    }

    private var playButton: some View {
        Button {
            ItemActions.play(tracks, shuffled: false)
        } label: {
            HStack(spacing: 6) {
                Image(systemName: "play.fill")
                Text("play")
            }
            .font(Font.body.weight(.medium))
            .foregroundStyle(tint.background)
            .frame(width: DetailMetrics.playWidth, height: DetailMetrics.roundButton)
            .background(Color.primary, in: Capsule())
            .contentShape(Capsule())
        }
        .buttonStyle(.plain)
    }
}

/// A round secondary button on the page tint.
struct DetailRoundButton: View {
    let systemImage: String
    let label: LocalizedStringKey
    let tint: DetailTint
    let action: @MainActor () -> Void

    var body: some View {
        Button {
            action()
        } label: {
            Image(systemName: systemImage)
                .font(Font.body.weight(.semibold))
                .foregroundStyle(Color.primary)
                .contentTransition(.symbolEffect(.replace))
                .frame(width: DetailMetrics.roundButton, height: DetailMetrics.roundButton)
                .background(tint.buttonFill, in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(label))
    }
}

struct DetailDownloadButton: View {
    let detail: Detail
    let tint: DetailTint

    @State private var removing: Bool = false

    var body: some View {
        let store: DetailDownloadStore = DetailDownloadStore.shared
        let status: DetailDownloadStore.Status = store.status(ids: detail.trackIds)
        return Button {
            if status == DetailDownloadStore.Status.done || status == DetailDownloadStore.Status.running {
                removing = true
            } else {
                store.toggle(items: detail.tracks)
            }
        } label: {
            ZStack {
                if status == DetailDownloadStore.Status.running {
                    ProgressView()
                } else {
                    Image(systemName: DetailDownloadButton.symbol(status))
                        .font(Font.body.weight(.semibold))
                        .foregroundStyle(Color.primary)
                }
            }
            .frame(width: DetailMetrics.roundButton, height: DetailMetrics.roundButton)
            .background(tint.buttonFill, in: Circle())
            .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(DetailDownloadButton.title(status)))
        .confirmationDialog(
            Text(verbatim: String(format: String(localized: "remove_download_confirm"), detail.title)),
            isPresented: $removing,
            titleVisibility: .visible
        ) {
            Button(role: .destructive) {
                store.toggle(items: detail.tracks)
            } label: {
                Text("remove_download")
            }
        }
    }

    static func title(_ status: DetailDownloadStore.Status) -> LocalizedStringKey {
        switch status {
        case .none: return "action_download"
        case .running: return "downloading"
        case .done: return "remove_download"
        case .failed: return "retry"
        }
    }

    private static func symbol(_ status: DetailDownloadStore.Status) -> String {
        switch status {
        case .none, .running: return "arrow.down"
        case .done: return "checkmark"
        case .failed: return "arrow.clockwise"
        }
    }
}

/// The truncated description; tapping it opens the full text.
struct DetailDescription: View {
    let text: String
    let tint: DetailTint
    var lines: Int = 2
    @Binding var showsAbout: Bool

    var body: some View {
        Button {
            showsAbout = true
        } label: {
            Text(verbatim: text)
                .font(Theme.Fonts.rowSubtitle)
                .foregroundStyle(tint.isDark ? Color.primary : tint.secondary)
                .lineLimit(lines)
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                .overlay(alignment: .bottomTrailing) {
                    more
                }
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }

    private var more: some View {
        Text("description_more")
            .textCase(.uppercase)
            .font(Font.footnote.weight(.bold))
            .foregroundStyle(Color.primary)
            .padding(.leading, 32)
            .background(
                LinearGradient(
                    stops: [
                        Gradient.Stop(color: tint.background.opacity(0), location: 0),
                        Gradient.Stop(color: tint.background, location: 0.4),
                        Gradient.Stop(color: tint.background, location: 1)
                    ],
                    startPoint: .leading,
                    endPoint: .trailing
                )
            )
    }
}

/// The page's ellipsis menu: the standard item actions plus download and, when there is one, the description.
/// Takes the models as arguments because toolbar content is hosted outside the page.
struct DetailMoreMenu: View {
    let detail: Detail
    let app: AppModel
    let player: PlayerModel
    @Binding var showsAbout: Bool
    /// Set for a playlist of the user's own.
    var onDelete: (() -> Void)? = nil

    @State private var removingDownload: Bool = false
    @State private var playlistFile: ExportFile?
    @State private var exporting: Bool = false

    var body: some View {
        let store: DetailDownloadStore = DetailDownloadStore.shared
        let status: DetailDownloadStore.Status = store.status(ids: detail.trackIds)
        let downloaded: Bool = status == DetailDownloadStore.Status.done || status == DetailDownloadStore.Status.running
        let downloadTitle: LocalizedStringKey = downloaded ? "remove_download" : "action_download"
        let isArtist: Bool = detail.kind == ItemKind.artist
        return Menu {
            ItemMenu(item: detail.asItem(), app: app, player: player, showsDownload: false, isOnOwnPage: true)
            Section {
                if !isArtist && (!isBuiltInPlaylist(detail.id) || detail.id == likedSongsID) {
                    Button {
                        if downloaded {
                            removingDownload = true
                        } else {
                            store.toggle(items: detail.tracks)
                        }
                    } label: {
                        Label(downloadTitle, systemImage: downloaded ? "checkmark.circle" : "arrow.down.circle")
                    }
                }
                if let about: String = detail.about, !about.isEmpty {
                    Button {
                        showsAbout = true
                    } label: {
                        Label("about", systemImage: "info.circle")
                    }
                }
                if detail.kind == ItemKind.playlist && !detail.tracks.isEmpty {
                    Button {
                        Task {
                            // The page may hold only the first part of an online playlist.
                            let tracks: [Item] = (try? await DetailKt.tracksOf(item: detail.asItem())) ?? detail.tracks
                            playlistFile = ExportFile(data: Data(m3u(tracks).utf8))
                            exporting = true
                        }
                    } label: {
                        Label("export_as_m3u", systemImage: "square.and.arrow.up")
                    }
                }
            }
            if let delete: (() -> Void) = onDelete {
                Section {
                    Button(role: .destructive) {
                        delete()
                    } label: {
                        DestructiveLabel("delete_playlist", systemImage: "trash")
                    }
                }
            }
        } label: {
            Image(systemName: "ellipsis")
        }
        .confirmationDialog(
            Text(verbatim: String(format: String(localized: "remove_download_confirm"), detail.title)),
            isPresented: $removingDownload,
            titleVisibility: .visible
        ) {
            Button(role: .destructive) {
                store.toggle(items: detail.tracks)
            } label: {
                Text("remove_download")
            }
        }
        .fileExporter(isPresented: $exporting, document: playlistFile, contentType: UTType.m3uPlaylist, defaultFilename: detail.title) { (result: Result<URL, Error>) in
            playlistFile = nil
            if case .failure = result {
                NoticeCenter.shared.show(String(localized: "export_failed"), symbol: "exclamationmark.triangle")
            }
        }
    }

    /// Android's M3U layout: duration, artists split by ";", title, then the song's watch link.
    private func m3u(_ tracks: [Item]) -> String {
        var text: String = "#EXTM3U\n"
        for item: Item in tracks where item.kind == ItemKind.song {
            let artists: String = item.artistNames.joined(separator: ";")
            text += "#EXTINF:\(item.durationSeconds),\(artists) - \(item.title)\nhttps://youtube.com/watch?v=\(item.id)\n"
        }
        return text
    }
}

// MARK: - Track row

/// A row of a track list: a number (albums) or artwork (playlists, top songs), the title, and the menu.
/// The current track shows the playing indicator in place of the number or over the artwork.
struct DetailTrackRow: View {
    let item: Item
    /// nil shows the artwork instead.
    let number: Int?
    let subtitle: String?
    let tint: DetailTint
    /// Moves the whole row in (iPad).
    var leadingInset: CGFloat = 0
    var artworkLeading: CGFloat = Theme.Spacing.listMargin
    /// The last row's separator starts at the page margin instead of the text.
    var fullSeparator: Bool = false
    /// Artist page: 13 pt subtitle and a tinted ellipsis.
    var artistStyle: Bool = false
    var showsDuration: Bool = false
    /// Set where a swipe can take the row out of its playlist.
    var onRemove: (() -> Void)? = nil
    /// Liked songs unlike and Downloaded removes the download instead; their menus have those already.
    var removeTitle: LocalizedStringKey = "remove_from_playlist"
    var removeSymbol: String = "trash"
    var removalInMenu: Bool = true
    let action: @MainActor () -> Void

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion: Bool

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                Button {
                    action()
                } label: {
                    label
                }
                .buttonStyle(.plain)
                // On the button, as in the Library rows, whose swipes work; not on the whole row with its insets.
                // Only album pages number their rows.
                .itemContextMenu(item, removal: removal, onAlbumPage: isNumbered)
                .accessibilityValue(SongRowState.value(item, isCurrent: isCurrent, player: player))
                .songAccessibilityActions(item, onRemove: onRemove, removeTitle: removeTitle)
                menu
            }
            .padding(.leading, leadingInset)
            Rectangle()
                .fill(tint.separator)
                .frame(height: isNumbered ? 1 : 0.5)
                .padding(.leading, separatorLeading)
                .padding(.trailing, blockMargin)
        }
        .buttonStyle(.borderless)
        .offlineDimmed(item)
        // Only in a List (playlist and album pages), not in the artist page's carousel.
        .songSwipeActions(item, onRemove: onRemove, removeTitle: removeTitle, removeSymbol: removeSymbol)
    }

    private var removal: ItemRemoval? {
        guard let onRemove, removalInMenu else { return nil }
        return ItemRemoval(title: removeTitle, action: onRemove)
    }

    private var isNumbered: Bool { number != nil }

    private var isCurrent: Bool { player.currentID == item.id }

    private var rowHeight: CGFloat {
        if !isNumbered {
            return DetailMetrics.artworkRowHeight
        }
        return subtitle == nil ? DetailMetrics.albumRowHeight : DetailMetrics.albumTallRowHeight
    }

    private var textLeading: CGFloat {
        if isNumbered {
            return DetailMetrics.numberLeading + DetailMetrics.numberColumn + DetailMetrics.numberGap
        }
        return artworkLeading + Theme.Size.rowArtwork * (item.hasVideoFrame ? 16.0 / 9.0 : 1) + DetailMetrics.artworkGap
    }

    /// The list's margin on both sides: the separators and the ellipsis end here.
    private var blockMargin: CGFloat {
        leadingInset + (isNumbered ? Theme.Spacing.margin : artworkLeading)
    }

    private var separatorLeading: CGFloat {
        fullSeparator ? blockMargin : leadingInset + textLeading
    }

    private var label: some View {
        HStack(spacing: 0) {
            leading
            texts
            Spacer(minLength: 8)
            if showsDuration && item.durationSeconds > 0 {
                Text(verbatim: Theme.time(Double(item.durationSeconds)))
                    .font(Theme.Fonts.rowSubtitle)
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        .frame(minHeight: rowHeight)
        .contentShape(.rect)
    }

    @ViewBuilder
    private var leading: some View {
        if let number: Int = number {
            numberView(number)
                .frame(width: DetailMetrics.numberColumn)
                .padding(.leading, DetailMetrics.numberLeading)
                .padding(.trailing, DetailMetrics.numberGap)
        } else {
            ItemArtwork(item: item, size: Theme.Size.rowArtwork, radius: Theme.Radius.rowArtwork)
                .overlay {
                    if isCurrent {
                        playingOverlay
                    }
                }
                .padding(.leading, artworkLeading)
                .padding(.trailing, DetailMetrics.artworkGap)
        }
    }

    @ViewBuilder
    private func numberView(_ number: Int) -> some View {
        if isCurrent {
            playingGlyph
                .foregroundStyle(Theme.accent)
        } else {
            Text(verbatim: String(number))
                .font(Font.body.weight(.medium))
                .foregroundStyle(.secondary)
                .monospacedDigit()
                .lineLimit(1)
                .minimumScaleFactor(0.7)
        }
    }

    private var playingGlyph: some View {
        Image(systemName: "waveform")
            .font(Font.footnote.weight(.semibold))
            .symbolEffect(.variableColor.iterative, isActive: player.isPlaying && !reduceMotion)
            .accessibilityHidden(true)
    }

    private var playingOverlay: some View {
        ZStack {
            RoundedRectangle(cornerRadius: Theme.Radius.rowArtwork, style: .continuous)
                .fill(Color.black.opacity(0.45))
            playingGlyph
                .foregroundStyle(Color.white)
        }
    }

    private var texts: some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack(spacing: 7) {
                Text(verbatim: item.title)
                    .font(Theme.Fonts.rowTitle)
                    .foregroundStyle(isCurrent ? Theme.accent : Color.primary)
                    .lineLimit(1)
                if item.isExplicit {
                    ExplicitBadge()
                }
                if subtitle == nil {
                    DownloadMark(item: item)
                }
            }
            if let subtitle: String = subtitle {
                HStack(spacing: 4) {
                    DownloadMark(item: item)
                    Text(verbatim: subtitle)
                        .font(artistStyle ? Theme.Fonts.footnote : Theme.Fonts.rowSubtitle)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
        }
    }

    private var menu: some View {
        Menu {
            ItemMenu(item: item, app: app, player: player, removal: removal)
        } label: {
            Image(systemName: "ellipsis")
                .font(.system(size: isNumbered ? 13 : 17, weight: .bold))
                .foregroundStyle(artistStyle ? tint.secondary : Color.primary)
                .frame(width: DetailMetrics.menuButton, height: DetailMetrics.menuButton, alignment: .trailing)
                .contentShape(.rect)
        }
        .padding(.trailing, blockMargin)
    }
}

// MARK: - Artist page

struct ArtistDetailPage: View {
    let detail: Detail
    let state: DetailState
    /// Subscribes to the artist or unsubscribes.
    let toggleLibrary: () -> Void
    /// Plays YouTube Music's shuffle of the whole artist; false when there is none (offline, library only).
    let playShuffle: () -> Bool
    /// The online page offers the artist's radio.
    let hasRadio: Bool
    /// Plays the artist's radio; false when there is none.
    let playRadio: () -> Bool

    @State private var palette: ArtworkPalette?
    @State private var showsTitle: Bool = false
    @State private var showsAbout: Bool = false
    @State private var unfollowing: Bool = false
    @Environment(\.colorScheme) private var colorScheme: ColorScheme
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        let tint: DetailTint = DetailTint(palette: palette, scheme: colorScheme)
        return ScrollView {
            content(tint)
        }
        .ignoresSafeArea(.container, edges: .top)
        .onScrollGeometryChange(for: Bool.self) { (geometry: ScrollGeometry) -> Bool in
            geometry.contentOffset.y + geometry.contentInsets.top > DetailMetrics.heroHeight - 120
        } action: { (_: Bool, shown: Bool) in
            withAnimation(.easeInOut(duration: 0.2)) {
                showsTitle = shown
            }
        }
        .background(tint.background.ignoresSafeArea())
        .navigationTitle(Text(verbatim: showsTitle ? detail.title : ""))
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                DetailMoreMenu(detail: detail, app: app, player: player, showsAbout: $showsAbout)
            }
        }
        .tint(Color.primary)
        .sheet(isPresented: $showsAbout) {
            DetailAboutSheet(detail: detail)
        }
        .task(id: detail.thumbnail) {
            let loaded: ArtworkPalette? = await ArtworkPalette.load(detail.thumbnail)
            withAnimation(.easeInOut(duration: 0.3)) {
                palette = loaded
            }
        }
    }

    private var isWide: Bool { sizeClass == .regular }

    /// The newest album, when the page lists albums; not one of the library's, which are in no particular order.
    private var latestRelease: Item? {
        let fromLibrary: String = String(localized: "from_your_library")
        for shelf in detail.shelves where !shelf.title.hasPrefix(fromLibrary) {
            if let first: Item = shelf.items.first, first.kind == ItemKind.album {
                return first
            }
        }
        return nil
    }

    private func content(_ tint: DetailTint) -> some View {
        VStack(spacing: 0) {
            if isWide {
                wideHero(tint)
            } else {
                compactHero(tint)
                buttons(tint)
                    .padding(.top, 6)
            }
            if let latest: Item = latestRelease {
                // Under a heading like the shelves, so that it reads as a section rather than a stray card.
                VStack(alignment: .leading, spacing: Theme.Spacing.headerToContent) {
                    SectionHeader(title: String(localized: "latest_release"))
                    DetailLatestReleaseCard(item: latest, tint: tint)
                        .frame(maxWidth: isWide ? DetailMetrics.latestMaxWidth : CGFloat.infinity)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, Theme.Spacing.margin)
                }
                .padding(.top, Theme.Spacing.section)
            }
            if !detail.tracks.isEmpty {
                DetailTopSongs(
                    title: detail.tracksFromLibrary ? String(localized: "from_your_library") : String(localized: "artist_top_songs"),
                    tracks: detail.tracks,
                    more: detail.tracksMoreEndpoint,
                    tint: tint
                )
                    .padding(.top, Theme.Spacing.section)
            } else if detail.id == downloadedSongsID {
                ContentUnavailableView(LibraryListView.emptyText(LibraryKind.downloaded), systemImage: LibraryListView.symbol(LibraryKind.downloaded))
                    .padding(.top, Theme.Spacing.section)
            }
            ShelfList(shelves: detail.shelves)
                .padding(.top, Theme.Spacing.section)
            if let failure: String = state.error {
                DetailErrorRow(message: failure)
            }
            about(tint)
        }
        .padding(.bottom, 40)
        .foregroundStyle(Color.primary, tint.secondary, tint.secondary.opacity(0.6))
    }

    private func compactHero(_ tint: DetailTint) -> some View {
        DetailHeroImage(url: detail.thumbnail, height: DetailMetrics.heroHeight, horizontal: false, morphs: true)
            .overlay(alignment: .bottom) {
                nameBlock(tint)
                    .padding(.horizontal, Theme.Spacing.margin)
                    .padding(.bottom, 12)
            }
    }

    /// The picture stays square on the leading side (artist pictures are often square, and a wide
    /// crop would cut the face); a blurred copy fills the rest, with the name and buttons at the
    /// bottom of it, leading aligned.
    private func wideHero(_ tint: DetailTint) -> some View {
        HStack(alignment: .bottom, spacing: 0) {
            DetailHeroImage(url: detail.thumbnail, height: DetailMetrics.heroHeight, horizontal: true, morphs: true)
                .frame(width: DetailMetrics.heroHeight)
            VStack(alignment: .leading, spacing: 22) {
                wideNameBlock(tint)
                HStack(spacing: 14) {
                    playButton(tint)
                    sideButtons(tint)
                }
            }
            .padding(.leading, 8)
            .padding(.trailing, Theme.Spacing.padMargin)
            .padding(.bottom, 28)
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .background {
            DetailHeroImage(url: detail.thumbnail, height: DetailMetrics.heroHeight, horizontal: false)
                .blur(radius: 70)
                .opacity(0.55)
                .clipped()
                .accessibilityHidden(true)
        }
    }

    private func wideNameBlock(_ tint: DetailTint) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(verbatim: detail.title)
                .font(.system(size: 56, weight: .bold))
                .lineLimit(2)
                .minimumScaleFactor(0.5)
            if let subtitle: String = detail.subtitle {
                Text(verbatim: subtitle)
                    .font(Font.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        .shadow(color: tint.background.opacity(0.7), radius: 8, x: 0, y: 0)
    }

    private func nameBlock(_ tint: DetailTint) -> some View {
        VStack(spacing: 4) {
            Text(verbatim: detail.title)
                .font(Theme.Fonts.largeTitle)
                .multilineTextAlignment(.center)
                .lineLimit(2)
                .minimumScaleFactor(0.6)
            if let subtitle: String = detail.subtitle {
                Text(verbatim: subtitle)
                    .font(Theme.Fonts.footnote)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        .shadow(color: tint.background.opacity(0.7), radius: 8, x: 0, y: 0)
    }

    private func buttons(_ tint: DetailTint) -> some View {
        HStack(spacing: DetailMetrics.heroButtonGap) {
            radioButton(tint)
            DetailRoundButton(systemImage: "shuffle", label: "shuffle", tint: tint) {
                shuffle()
            }
            playButton(tint)
            followButton(tint)
        }
    }

    @ViewBuilder
    private func sideButtons(_ tint: DetailTint) -> some View {
        radioButton(tint)
        DetailRoundButton(systemImage: "shuffle", label: "shuffle", tint: tint) {
            shuffle()
        }
        followButton(tint)
    }

    /// The artist's whole catalogue, as on Android; the songs shown here when there is no online page. A guest
    /// goes the shown songs' way, which tells that only the host can change what plays.
    private func shuffle() {
        if ListenTogetherModel.shared.isGuest || !playShuffle() {
            ItemActions.play(detail.tracks, shuffled: true)
        }
    }

    /// As on Android, only when the online page has the artist's radio; a guest cannot change what plays.
    @ViewBuilder
    private func radioButton(_ tint: DetailTint) -> some View {
        if hasRadio && !player.isGuest {
            DetailRoundButton(systemImage: "dot.radiowaves.left.and.right", label: "radio", tint: tint) {
                _ = playRadio()
            }
        }
    }

    /// A person with a plus or a tick, so that it does not read as the song star; unfollowing asks first.
    private func followButton(_ tint: DetailTint) -> some View {
        let following: Bool = state.inLibrary || player.isFavourite(detail.id)
        let label: LocalizedStringKey = following ? "unfollow" : "follow"
        return DetailRoundButton(
            systemImage: following ? "person.crop.circle.badge.checkmark" : "person.crop.circle.badge.plus",
            label: label,
            tint: tint
        ) {
            if following {
                unfollowing = true
            } else {
                toggleLibrary()
            }
        }
        .confirmationDialog(
            Text(verbatim: String(format: String(localized: "unfollow_confirm"), detail.title)),
            isPresented: $unfollowing,
            titleVisibility: .visible
        ) {
            Button(role: .destructive) {
                toggleLibrary()
            } label: {
                Text("unfollow")
            }
        }
    }

    private func playButton(_ tint: DetailTint) -> some View {
        Button {
            ItemActions.play(detail.tracks, shuffled: false)
        } label: {
            Image(systemName: "play.fill")
                .font(.system(size: 32))
                .foregroundStyle(tint.background)
                // The triangle looks off-centre unless nudged.
                .offset(x: 2)
                .frame(width: DetailMetrics.heroPlay, height: DetailMetrics.heroPlay)
                .background(Color.primary, in: Circle())
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("play"))
    }

    @ViewBuilder
    private func about(_ tint: DetailTint) -> some View {
        if let text: String = detail.about, !text.isEmpty {
            VStack(alignment: .leading, spacing: Theme.Spacing.headerToContent) {
                SectionHeader(title: String(localized: "about"))
                DetailDescription(text: text, tint: tint, lines: 4, showsAbout: $showsAbout)
                    .padding(.horizontal, Theme.Spacing.margin)
            }
            .padding(.top, Theme.Spacing.section)
        }
    }
}

/// The artist picture, edge to edge, fading out towards the page colour.
struct DetailHeroImage: View {
    let url: String?
    let height: CGFloat
    /// Fades towards the trailing edge instead of the bottom (iPad, where the name sits beside it).
    let horizontal: Bool
    /// The picture at the top of an artist page, where the round tile's picture lands.
    var morphs: Bool = false

    @Environment(\.morphHeaderID) private var headerID: MorphID?

    var body: some View {
        Color.clear
            .frame(height: height)
            .overlay {
                RemoteImage(url: url, pixels: 1200)
                    .allowsHitTesting(false)
            }
            .clipped()
            .mask {
                LinearGradient(
                    stops: [
                        Gradient.Stop(color: Color.black, location: 0),
                        Gradient.Stop(color: Color.black, location: 0.6),
                        Gradient.Stop(color: Color.black.opacity(0), location: 1)
                    ],
                    startPoint: horizontal ? UnitPoint.leading : UnitPoint.top,
                    endPoint: horizontal ? UnitPoint.trailing : UnitPoint.bottom
                )
            }
            .morphAnchor(
                morphs ? headerID : nil,
                role: MorphRole.header,
                style: MorphStyle(fade: horizontal ? MorphFade.trailing(from: 0.6) : MorphFade.bottom(from: 0.6))
            )
    }
}

/// The card under the artist's buttons that opens the newest album.
struct DetailLatestReleaseCard: View {
    let item: Item
    let tint: DetailTint

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        MorphSource { (slot: MorphSlot) in
            Button {
                app.open(Route.album(item.id), from: slot.anchor)
            } label: {
                label
            }
        }
        .buttonStyle(.plain)
        .itemContextMenu(item)
    }

    private var label: some View {
        HStack(spacing: 17) {
            ItemArtwork(item: item, size: DetailMetrics.latestArtwork, radius: 8)
            VStack(alignment: .leading, spacing: 3) {
                if let year: KotlinInt = item.year {
                    Text(verbatim: String(year.intValue))
                        .font(Theme.Fonts.footnote)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                HStack(spacing: 6) {
                    Text(verbatim: item.title)
                        .font(Font.callout.weight(.semibold))
                        .lineLimit(2)
                    if item.isExplicit {
                        ExplicitBadge()
                    }
                }
                if let artist: String = item.subtitle {
                    Text(verbatim: artist)
                        .font(Theme.Fonts.footnote)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(12)
        .background(tint.cardFill, in: RoundedRectangle(cornerRadius: DetailMetrics.latestRadius, style: .continuous))
        .contentShape(.rect)
    }
}

/// The artist's top songs in columns of four that page sideways; the header opens the full list.
struct DetailTopSongs: View {
    let title: String
    let tracks: [Item]
    /// Where the full list is, when the page shows only the first songs.
    let more: String?
    let tint: DetailTint

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Spacing.headerToContent) {
            SectionHeader(title: title, route: more.map { (more: String) -> Route in Route.items(title: title, items: tracks, more: more) })
            Carousel(spacing: Theme.Spacing.cardGap) {
                ForEach(Array(columns.enumerated()), id: \.offset) { _, column in
                    DetailTopSongsColumn(tracks: tracks, column: column.items, firstIndex: column.start, tint: tint)
                        .containerRelativeFrame(.horizontal) { length, _ in
                            min(max(length - 56, 240), 420)
                        }
                }
            }
        }
    }

    /// At most four songs a column, spread evenly so that no column is left with one or two (10 songs: 4, 3, 3).
    private var columns: [(start: Int, items: [Item])] {
        let perColumn: Int = DetailMetrics.songsPerColumn
        let count: Int = (tracks.count + perColumn - 1) / perColumn
        guard count > 0 else { return [] }
        let base: Int = tracks.count / count
        let extra: Int = tracks.count % count
        var result: [(start: Int, items: [Item])] = []
        var start: Int = 0
        for index in 0..<count {
            let size: Int = base + (index < extra ? 1 : 0)
            result.append((start: start, items: Array(tracks[start..<start + size])))
            start += size
        }
        return result
    }
}

struct DetailTopSongsColumn: View {
    let tracks: [Item]
    let column: [Item]
    /// Index in `tracks` of the column's first song.
    let firstIndex: Int
    let tint: DetailTint

    var body: some View {
        VStack(spacing: 0) {
            ForEach(Array(column.enumerated()), id: \.offset) { offset, track in
                DetailTrackRow(
                    item: track,
                    number: nil,
                    subtitle: DetailText.songSubtitle(track),
                    tint: tint,
                    artworkLeading: 0,
                    artistStyle: true
                ) {
                    ItemActions.play(tracks, at: firstIndex + offset)
                }
            }
        }
    }
}

// MARK: - Description sheet

/// The full description of a playlist or album, or an artist's picture, facts and biography; the text
/// can be selected, and a line under it says where it came from.
struct DetailAboutSheet: View {
    let detail: Detail

    @Environment(\.dismiss) private var dismiss: DismissAction

    var body: some View {
        let detents: Set<PresentationDetent> = isArtist ? [.large] : [.medium, .large]
        return NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    if isArtist {
                        DetailHeroImage(url: detail.thumbnail, height: 320, horizontal: false)
                        artistFacts
                            .padding(.horizontal, Theme.Spacing.listMargin)
                            .padding(.bottom, 20)
                    } else if !facts.isEmpty {
                        VStack(alignment: .leading, spacing: 2) {
                            ForEach(facts, id: \.self) { (fact: String) in
                                Text(verbatim: fact)
                            }
                        }
                        .font(Theme.Fonts.rowSubtitle)
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, Theme.Spacing.listMargin)
                        .padding(.top, 12)
                    }
                    Text(verbatim: detail.about ?? "")
                        .font(isArtist ? Font.callout : Font.body)
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, Theme.Spacing.listMargin)
                        .padding(.top, isArtist ? 0 : 16)
                    Text("about_source_youtube_music")
                        .font(Theme.Fonts.footnote)
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, Theme.Spacing.listMargin)
                        .padding(.top, 16)
                        .padding(.bottom, 24)
                }
            }
            .navigationTitle(Text(verbatim: detail.title))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button {
                        dismiss()
                    } label: {
                        Image(systemName: "xmark")
                    }
                    .accessibilityLabel(Text("close"))
                }
            }
        }
        .presentationDetents(detents)
        .tint(Color.primary)
    }

    private var isArtist: Bool { detail.kind == ItemKind.artist }

    /// Album or playlist: who made it, genre and year, release date, songs and length, label.
    private var facts: [String] {
        var lines: [String] = []
        if let artist: String = detail.artist ?? detail.subtitle {
            lines.append(artist)
        }
        var genreYear: [String] = []
        if let genre: String = detail.genre {
            genreYear.append(genre)
        }
        if let year: KotlinInt = detail.year {
            genreYear.append(String(year.intValue))
        }
        if !genreYear.isEmpty {
            lines.append(genreYear.joined(separator: " · "))
        }
        if let date: String = detail.releaseDate {
            lines.append(date)
        }
        if detail.trackCount > 0 {
            lines.append(DetailText.countAndDuration(detail))
        }
        if let label: String = detail.label {
            lines.append("℗ " + label)
        }
        return lines
    }

    private var artistFacts: some View {
        VStack(alignment: .leading, spacing: 14) {
            Text(verbatim: detail.title)
                .font(Font.title.bold())
            if let subtitle: String = detail.subtitle {
                Text(verbatim: subtitle)
                    .font(Theme.Fonts.headline)
                    .foregroundStyle(.secondary)
            }
            Text("about")
                .font(Font.title3.bold())
                .padding(.top, 6)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}
