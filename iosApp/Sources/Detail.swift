import Shared
import SwiftUI

// Album, playlist and artist pages. The shell reaches them through `Route` (RouteView in Components.swift).

struct AlbumView: View {
    let id: String

    var body: some View {
        DetailLoader(kind: ItemKind.album, make: { AlbumModel(browseId: id) }) { (detail: Detail, state: DetailState, model: DetailModel) in
            DetailPage(detail: detail, numbered: true, state: state, loadMore: { model.loadMore() }, toggleLibrary: { model.toggleLibrary() })
        }
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct PlaylistView: View {
    let id: String

    var body: some View {
        DetailLoader(kind: ItemKind.playlist, make: { PlaylistModel(playlistId: id) }) { (detail: Detail, state: DetailState, model: DetailModel) in
            DetailPage(detail: detail, numbered: false, state: state, loadMore: { model.loadMore() }, toggleLibrary: { model.toggleLibrary() })
        }
        .navigationBarTitleDisplayMode(.inline)
    }
}

struct ArtistView: View {
    let id: String

    var body: some View {
        DetailLoader(kind: ItemKind.artist, make: { ArtistModel(browseId: id) }) { (detail: Detail, state: DetailState, model: DetailModel) in
            ArtistDetailPage(detail: detail, state: state, toggleLibrary: { model.toggleLibrary() })
        }
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Makes a page's model, waits for its first load behind `Loader` (progress, retryable error), then
/// hands the content every later state: library changes, more tracks, a failed refresh.
struct DetailLoader<Content: View>: View {
    let kind: ItemKind
    let make: () -> DetailModel
    @ViewBuilder let content: (Detail, DetailState, DetailModel) -> Content

    var body: some View {
        Loader(
            load: { () async throws -> ScreenBox<DetailModel> in
                // A box whose load failed is dropped here, which closes its model; retrying makes a new one.
                let box: ScreenBox<DetailModel> = ScreenBox<DetailModel>(make)
                try await box.model.awaitLoaded()
                return box
            },
            content: { (box: ScreenBox<DetailModel>) in
                DetailObserver(box: box, content: content)
            },
            loading: AnyView(DetailSkeleton(kind: kind))
        )
    }
}

/// The header artwork in its final place while the page loads: where a morph lands before the content exists.
struct DetailSkeleton: View {
    let kind: ItemKind

    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @Environment(\.colorScheme) private var colorScheme: ColorScheme
    @Environment(\.morphHeaderID) private var headerID: MorphID?

    var body: some View {
        // Without a tile to grow from, the cover is a placeholder like the rest and waits as long.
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
        .morphAnchor(headerID, role: MorphRole.header, style: DetailHeader.morphStyle(radius: radius, scheme: colorScheme, tile: tile))
    }
}

private struct DetailObserver<Content: View>: View {
    let box: ScreenBox<DetailModel>
    let content: (Detail, DetailState, DetailModel) -> Content

    @State private var state: DetailState?

    var body: some View {
        let current: DetailState = state ?? box.model.state.value
        Group {
            if let detail: Detail = current.detail {
                content(detail, current, box.model)
            }
        }
        .task {
            for await next in box.model.state {
                state = next
            }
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
        count == 1 ? "1 song" : "\(count) songs"
    }

    static func duration(seconds: Int) -> String {
        let minutes: Int = seconds / 60
        let hours: Int = minutes / 60
        let rest: Int = minutes % 60
        let minuteText: String = rest == 1 ? "1 minute" : "\(rest) minutes"
        if hours == 0 {
            return minuteText
        }
        let hourText: String = hours == 1 ? "1 hour" : "\(hours) hours"
        return rest == 0 ? hourText : hourText + " " + minuteText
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

/// Mirrors the shared download states. In sample mode nothing is stored: the buttons only keep a state for the session.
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
    private var sampleFinished: Set<String> = []
    private var sampleRunning: Set<String> = []

    /// Follows the downloads for as long as the app runs; the first answer also brings the song rows in line with the files.
    func observe() async {
        for await next in DownloadsKt.downloadStates() {
            states = next
        }
    }

    func isDownloaded(_ id: String) -> Bool {
        states[id] == DownloadState.completed
    }

    /// `key` names the button in sample mode; `ids` are the songs it stands for.
    func status(key: String, ids: [String]) -> Status {
        if BrowseKt.isSampleMode() {
            if sampleFinished.contains(key) {
                return Status.done
            }
            return sampleRunning.contains(key) ? Status.running : Status.none
        }
        var done: Int = 0
        var failed: Bool = false
        for id in ids {
            guard let state: DownloadState = states[id] else { continue }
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
    func toggle(key: String, items: [Item]) {
        if BrowseKt.isSampleMode() {
            toggleSample(key)
            return
        }
        let ids: [String] = items.map { (item: Item) -> String in item.id }
        switch status(key: key, ids: ids) {
        case .done, .running:
            for id in ids {
                DownloadsKt.removeDownload(id: id)
            }
        case .none, .failed:
            DownloadsKt.download(items: items)
        }
    }

    private func toggleSample(_ id: String) {
        if sampleFinished.contains(id) {
            sampleFinished.remove(id)
            return
        }
        if sampleRunning.contains(id) {
            sampleRunning.remove(id)
            return
        }
        sampleRunning.insert(id)
        Task {
            try? await Task.sleep(for: .seconds(1.5))
            if self.sampleRunning.contains(id) {
                self.sampleRunning.remove(id)
                self.sampleFinished.insert(id)
            }
        }
    }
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
    @Environment(\.dismiss) private var dismiss: DismissAction
    @Environment(\.colorScheme) private var colorScheme: ColorScheme
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        let tint: DetailTint = DetailTint(palette: palette, scheme: colorScheme)
        return ScrollView {
            content(tint)
        }
        .onScrollGeometryChange(for: Bool.self) { (geometry: ScrollGeometry) -> Bool in
            geometry.contentOffset.y + geometry.contentInsets.top > titleThreshold
        } action: { (_: Bool, shown: Bool) in
            withAnimation(.easeInOut(duration: 0.2)) {
                showsTitle = shown
            }
        }
        .background(tint.background.ignoresSafeArea())
        .navigationTitle(Text(verbatim: showsTitle ? detail.title : ""))
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if isBuiltIn {
                    sortMenu
                } else {
                    libraryButton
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

    /// Only a playlist of the user's own can be deleted.
    private var deleteAction: (() -> Void)? {
        guard detail.isEditable, !app.sampleMode else { return nil }
        return {
            deleting = true
        }
    }

    /// Only a playlist of the user's own can lose a song.
    private func removal(of track: Item) -> (() -> Void)? {
        guard detail.isEditable, !app.sampleMode else { return nil }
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

    /// The scroll distance after which the big title is under the bar.
    private var titleThreshold: CGFloat { isWide ? 120 : 330 }

    private var margin: CGFloat {
        if isWide {
            return DetailMetrics.padMargin
        }
        return numbered ? Theme.Spacing.margin : Theme.Spacing.listMargin
    }

    private func content(_ tint: DetailTint) -> some View {
        VStack(spacing: 0) {
            DetailHeader(detail: detail, tint: tint, wide: isWide, showsAbout: $showsAbout)
            trackList(tint)
            footer
            shelves(tint)
        }
        .padding(.bottom, detail.shelves.isEmpty ? 40 : 0)
        .foregroundStyle(Color.primary, tint.secondary, tint.secondary.opacity(0.6))
    }

    /// The liked and downloaded songs: always in the library, ordered by the shared song sort.
    private var isBuiltIn: Bool { detail.id == likedSongsID || detail.id == downloadedSongsID }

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

    private func trackList(_ tint: DetailTint) -> some View {
        let tracks: [Item] = detail.tracks
        let inset: CGFloat = isWide ? DetailMetrics.padRowInset : 0
        return LazyVStack(spacing: 0) {
            if numbered && !isWide {
                Rectangle()
                    .fill(tint.separator)
                    .frame(height: 1)
                    .padding(.horizontal, margin)
            }
            ForEach(Array(tracks.enumerated()), id: \.offset) { index, track in
                DetailTrackRow(
                    item: track,
                    number: numbered ? index + 1 : nil,
                    subtitle: rowSubtitle(track),
                    tint: tint,
                    leadingInset: inset,
                    fullSeparator: index == tracks.count - 1,
                    showsDuration: isWide,
                    onRemove: removal(of: track)
                ) {
                    ItemActions.play(tracks, at: index)
                }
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
                .task(id: tracks.count) {
                    loadMore()
                }
        }
    }

    /// Album rows name the artist only when it is not the album's own.
    private func rowSubtitle(_ track: Item) -> String? {
        if !numbered {
            return track.subtitle
        }
        guard let artist: String = track.artist, artist != detail.artist else { return nil }
        return artist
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
    let tint: DetailTint
    let wide: Bool
    @Binding var showsAbout: Bool

    @Environment(\.morphHeaderID) private var headerID: MorphID?
    @Environment(\.colorScheme) private var colorScheme: ColorScheme

    // Shared with `DetailSkeleton`, which must put the artwork exactly where this header does.

    static func artworkSize(wide: Bool) -> CGFloat { wide ? DetailMetrics.padArtwork : Theme.Size.detailArtwork }
    static func artworkRadius(playlist: Bool) -> CGFloat { playlist ? DetailMetrics.playlistRadius : DetailMetrics.albumRadius }
    static func artworkTop(wide: Bool, playlist: Bool) -> CGFloat { wide ? 16 : (playlist ? 12 : 18) }
    static func morphStyle(radius: CGFloat, scheme: ColorScheme, tile: String?) -> MorphStyle {
        MorphStyle(radius: radius, shadow: tile != nil ? MorphShadow() : MorphShadow(color: Theme.cardShadow(scheme), radius: 15, y: 8), tileSymbol: tile)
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
            DetailPlayButtons(detail: detail, tint: tint)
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
                DetailPlayButtons(detail: detail, tint: tint)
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
            .morphAnchor(
                headerID,
                role: MorphRole.header,
                style: DetailHeader.morphStyle(radius: radius, scheme: colorScheme, tile: builtInTileSymbol(id: detail.id, thumbnail: detail.thumbnail))
            )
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
                    .font(wide ? Font.title3.bold() : Font.title2.weight(.semibold))
                    .lineLimit(wide ? 2 : 1)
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
                NavigationLink(value: Route.artist(artistId)) {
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
    let tint: DetailTint

    var body: some View {
        HStack(spacing: Theme.Spacing.buttonGap) {
            DetailRoundButton(systemImage: "shuffle", label: "shuffle", tint: tint) {
                ItemActions.play(detail.tracks, shuffled: true)
            }
            playButton
            DetailDownloadButton(detail: detail, tint: tint)
        }
    }

    private var playButton: some View {
        Button {
            ItemActions.play(detail.tracks, shuffled: false)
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
        let status: DetailDownloadStore.Status = store.status(key: detail.id, ids: detail.trackIds)
        return Button {
            if status == DetailDownloadStore.Status.done || status == DetailDownloadStore.Status.running {
                removing = true
            } else {
                store.toggle(key: detail.id, items: detail.tracks)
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
                store.toggle(key: detail.id, items: detail.tracks)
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
        Text(verbatim: "MORE")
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

    var body: some View {
        let store: DetailDownloadStore = DetailDownloadStore.shared
        let status: DetailDownloadStore.Status = store.status(key: detail.id, ids: detail.trackIds)
        let downloaded: Bool = status == DetailDownloadStore.Status.done || status == DetailDownloadStore.Status.running
        let downloadTitle: LocalizedStringKey = downloaded ? "remove_download" : "action_download"
        let isArtist: Bool = detail.kind == ItemKind.artist
        return Menu {
            ItemMenu(item: detail.asItem(), app: app, player: player, showsDownload: false, isOnOwnPage: true)
            Section {
                if !isArtist && detail.id != downloadedSongsID {
                    Button {
                        if downloaded {
                            removingDownload = true
                        } else {
                            store.toggle(key: detail.id, items: detail.tracks)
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
            }
            if let delete: (() -> Void) = onDelete {
                Section {
                    Button(role: .destructive) {
                        delete()
                    } label: {
                        Label("delete_playlist", systemImage: "trash")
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
                store.toggle(key: detail.id, items: detail.tracks)
            } label: {
                Text("remove_download")
            }
        }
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
    let action: @MainActor () -> Void

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 0) {
                Button {
                    action()
                } label: {
                    label
                }
                .buttonStyle(.plain)
                menu
            }
            .padding(.leading, leadingInset)
            Rectangle()
                .fill(tint.separator)
                .frame(height: isNumbered ? 1 : 0.5)
                .padding(.leading, separatorLeading)
                .padding(.trailing, blockMargin)
        }
        .offlineDimmed(item)
        .songSwipe(item, onRemove: onRemove)
        .itemContextMenu(item, removal: removal)
    }

    private var removal: ItemRemoval? {
        guard let onRemove else { return nil }
        return ItemRemoval(title: "remove_from_playlist", action: onRemove)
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
        return artworkLeading + Theme.Size.rowArtwork + DetailMetrics.artworkGap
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
            .symbolEffect(.variableColor.iterative, isActive: player.isPlaying)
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
            }
            if let subtitle: String = subtitle {
                Text(verbatim: subtitle)
                    .font(artistStyle ? Theme.Fonts.footnote : Theme.Fonts.rowSubtitle)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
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

    @State private var palette: ArtworkPalette?
    @State private var showsTitle: Bool = false
    @State private var showsAbout: Bool = false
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

    /// The newest album, when the page lists albums.
    private var latestRelease: Item? {
        for shelf in detail.shelves {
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
                DetailLatestReleaseCard(item: latest, tint: tint)
                    .frame(maxWidth: isWide ? DetailMetrics.latestMaxWidth : CGFloat.infinity)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, Theme.Spacing.margin)
                    .padding(.top, 16)
            }
            if !detail.tracks.isEmpty {
                DetailTopSongs(tracks: detail.tracks, more: detail.tracksMoreEndpoint, tint: tint)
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
        let liked: Bool = state.inLibrary || player.isFavourite(detail.id)
        let likeLabel: LocalizedStringKey = liked ? "action_remove_like" : "action_like"
        return HStack(spacing: DetailMetrics.heroButtonGap) {
            DetailRoundButton(systemImage: "shuffle", label: "shuffle", tint: tint) {
                ItemActions.play(detail.tracks, shuffled: true)
            }
            playButton(tint)
            DetailRoundButton(systemImage: liked ? "star.fill" : "star", label: likeLabel, tint: tint) {
                toggleLibrary()
            }
        }
    }

    @ViewBuilder
    private func sideButtons(_ tint: DetailTint) -> some View {
        let liked: Bool = state.inLibrary || player.isFavourite(detail.id)
        let likeLabel: LocalizedStringKey = liked ? "action_remove_like" : "action_like"
        DetailRoundButton(systemImage: "shuffle", label: "shuffle", tint: tint) {
            ItemActions.play(detail.tracks, shuffled: true)
        }
        DetailRoundButton(systemImage: liked ? "star.fill" : "star", label: likeLabel, tint: tint) {
            toggleLibrary()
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
    /// True for the picture at the top of an artist page, which is where a morph lands.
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
                Text(verbatim: caption)
                    .font(Theme.Fonts.footnote)
                    .foregroundStyle(.secondary)
                    .textCase(.uppercase)
                    .lineLimit(1)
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

    private var caption: String {
        if let year: KotlinInt = item.year {
            return "Latest release · " + String(year.intValue)
        }
        return "Latest release"
    }
}

/// The artist's top songs in columns of four that page sideways; the header opens the full list.
struct DetailTopSongs: View {
    let tracks: [Item]
    /// Where the full list is, when the page shows only the first songs.
    let more: String?
    let tint: DetailTint

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Spacing.headerToContent) {
            SectionHeader(title: "Top Songs", route: more.map { (more: String) -> Route in Route.items(title: "Top Songs", items: tracks, more: more) })
            Carousel(spacing: Theme.Spacing.cardGap) {
                ForEach(Array(columns.enumerated()), id: \.offset) { columnIndex, column in
                    DetailTopSongsColumn(tracks: tracks, column: column, firstIndex: columnIndex * DetailMetrics.songsPerColumn, tint: tint)
                        .containerRelativeFrame(.horizontal) { length, _ in
                            min(max(length - 56, 240), 420)
                        }
                }
            }
        }
    }

    private var columns: [[Item]] {
        let size: Int = DetailMetrics.songsPerColumn
        return stride(from: 0, to: tracks.count, by: size).map { (start: Int) -> [Item] in
            Array(tracks[start..<min(start + size, tracks.count)])
        }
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

/// The full description of a playlist or album, or an artist's picture, facts and biography.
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
                    }
                    Text(verbatim: detail.about ?? "")
                        .font(isArtist ? Font.callout : Font.body)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, Theme.Spacing.listMargin)
                        .padding(.top, isArtist ? 0 : 12)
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
