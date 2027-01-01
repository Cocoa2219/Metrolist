import Shared
import SwiftUI

/// The queue, embedded in Now Playing (white on the artwork colours): mode pills, the tracks already
/// played (above the fold; scroll up), "Next up" with drag to reorder and swipe to remove, and the
/// autoplay continuation.
struct QueueView: View {
    var margin: CGFloat = 30
    /// iPad: the pills sit in the header, rows are 56 pt apart and separated by hairlines.
    var wide: Bool = false

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.nowPlayingShown) private var shown: Bool
    // Snapshots of the queue, refreshed only when it changes; `player.state` itself changes twice a
    // second, which would rebuild the list under a drag.
    @State private var history: [PlayerTrack] = IosPlayer.shared.state.value.history
    @State private var upcoming: [PlayerTrack] = IosPlayer.shared.state.value.upcoming
    @State private var autoplayQueue: [PlayerTrack] = IosPlayer.shared.state.value.autoplayQueue
    /// The rows of the two, with each run of songs of one video under a row for it, and the videos that are folded.
    /// Made as the view appears: an initial value would be made again each time the view is described.
    @State private var historyTree: [QueueTreeRow] = []
    @State private var upcomingTree: [QueueTreeRow] = []
    @State private var foldedHistory: Set<String> = []
    @State private var foldedUpcoming: Set<String> = []
    /// The open video folded while it is held to be dragged, so that its songs go with it.
    @State private var lifted: String?
    @State private var lift: QueueLift = QueueLift()

    private static let nextID: String = "queue-next-up"

    var body: some View {
        list
        .onAppear {
            historyTree = IosPlayer.shared.queueRows(tracks: history, folded: foldedHistory)
            setUpcoming(upcoming)
        }
        // Not while Now Playing is closed (it stays built): the queue is read again when it opens.
        .task(id: shown) {
            guard shown else { return }
            for await state in IosPlayer.shared.state {
                let newHistory: [PlayerTrack] = state.history
                if newHistory != history {
                    history = newHistory
                    historyTree = IosPlayer.shared.queueRows(tracks: newHistory, folded: foldedHistory)
                }
                let newUpcoming: [PlayerTrack] = state.upcoming
                if newUpcoming != upcoming {
                    setUpcoming(newUpcoming)
                }
                let newAutoplay: [PlayerTrack] = state.autoplayQueue
                if newAutoplay != autoplayQueue {
                    autoplayQueue = newAutoplay
                }
            }
        }
    }

    private var list: some View {
        ScrollViewReader { proxy in
            List {
                historyRows
                QueueHeader(canClear: !upcoming.isEmpty)
                    .modifier(chrome(separator: false, vertical: 10))
                    .id(QueueView.nextID)
                upcomingRows
                autoplayRows
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .scrollIndicators(.hidden)
            .environment(\.defaultMinListRowHeight, 1)
            .nowPlayingPanelList()
            // A short fixed fade: a share of the height hid a whole row on a tall list.
            .mask {
                VStack(spacing: 0) {
                    Color.black
                    LinearGradient(colors: [Color.black, Color.clear], startPoint: .top, endPoint: .bottom)
                        .frame(height: 24)
                }
            }
            .task {
                // The list opens on "Next up"; history is above it. One turn of the run loop, once the list is laid out.
                await Task.yield()
                proxy.scrollTo(QueueView.nextID, anchor: .top)
            }
            .onChange(of: history.count) { _, _ in
                proxy.scrollTo(QueueView.nextID, anchor: .top)
            }
            // The list stays built while Now Playing is closed: each open lands on "Next up" again.
            .onChange(of: shown) { _, now in
                if now {
                    proxy.scrollTo(QueueView.nextID, anchor: .top)
                }
            }
        }
    }

    private func chrome(separator: Bool, vertical: CGFloat) -> QueueRowChrome {
        QueueRowChrome(margin: margin, vertical: vertical, showsSeparator: separator)
    }

    private var rowPadding: CGFloat {
        wide ? 4 : 8
    }

    @ViewBuilder
    private var historyRows: some View {
        if !history.isEmpty {
            QueueSectionLabel(title: Text("history"), systemImage: "clock")
                .modifier(chrome(separator: false, vertical: 8))
            ForEach(historyTree, id: \.id) { (row: QueueTreeRow) in
                QueueTreeRowView(row: row, wide: wide, showsHandle: false)
                    .opacity(0.6)
                    .onTapGesture {
                        if row.isVideo {
                            foldedHistory.formSymmetricDifference([row.id])
                            withAnimation(.snappy) {
                                historyTree = IosPlayer.shared.queueRows(tracks: history, folded: foldedHistory)
                            }
                        } else if !player.isGuest {
                            IosPlayer.shared.jumpTo(index: row.index)
                        }
                    }
                    .modifier(QueueRowCard(track: row.track) {
                        if row.isVideo {
                            ItemMenu(item: PlaybackKt.itemOf(track: row.track), app: app, player: player, showsAddToQueue: false, showsPlayNext: false, splitVideo: row.track)
                        } else {
                            historyMenu(QueueEntry(row: row))
                        }
                    })
                    .modifier(chrome(separator: wide, vertical: rowPadding))
            }
        }
    }

    /// A played track moves to right after the current one, or leaves the queue.
    private func historyMenu(_ entry: QueueEntry) -> some View {
        let index: Int32 = Int32(entry.index)
        return ItemMenu(
            item: PlaybackKt.itemOf(track: entry.track),
            app: app,
            player: player,
            showsAddToQueue: false,
            onPlayNext: {
                IosPlayer.shared.moveQueueItem(from: index, to: IosPlayer.shared.state.value.index)
            },
            removal: player.isGuest ? nil : ItemRemoval(title: "remove_from_queue") {
                removeFromQueue(at: index, track: entry.track)
            }
        )
    }

    @ViewBuilder
    private var upcomingRows: some View {
        if upcoming.isEmpty {
            Text("queue_nothing_queued")
                .font(Theme.Fonts.rowSubtitle)
                .foregroundStyle(Color.white.opacity(0.5))
                .frame(maxWidth: .infinity, alignment: .leading)
                .modifier(chrome(separator: false, vertical: 8))
        }
        ForEach(upcomingTree, id: \.id) { (row: QueueTreeRow) in
            QueueTreeRowView(row: row, wide: wide, showsHandle: true)
                .modifier(QueueVideoLift(isActive: row.isVideo && !player.isGuest, lift: lift) {
                    fold(row)
                })
                .onTapGesture {
                    if row.isVideo {
                        lifted = nil
                        foldedUpcoming.formSymmetricDifference([row.id])
                        withAnimation(.snappy) {
                            setUpcoming(upcoming)
                        }
                    } else {
                        player.jump(toUpcoming: Int(row.index))
                    }
                }
                .modifier(QueueRowCard(track: row.track, onPreview: row.isVideo ? { (shown: Bool) in lift.menuShown = shown } : nil) {
                    upcomingMenu(row)
                })
                // An icon, unlike the list's own delete action, which always reads "Delete".
                .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                    if !player.isGuest {
                        Button {
                            removeUpcoming(QueueView.offsets(of: row))
                        } label: {
                            Label("remove_from_queue", systemImage: "trash")
                                .labelStyle(.iconOnly)
                        }
                        .tint(Color.red)
                        .buttonStyle(.automatic)
                        .foregroundStyle(Color.white)
                    }
                }
                .accessibilityActions {
                    if !player.isGuest {
                        if row.index > 0 {
                            Button("queue_move_up") {
                                move(QueueMove(index: row.index, count: row.count, to: row.index - 1))
                            }
                        }
                        if Int(row.index + row.count) < upcoming.count {
                            Button("queue_move_down") {
                                move(QueueMove(index: row.index, count: row.count, to: row.index + row.count + 1))
                            }
                        }
                    }
                }
                .modifier(chrome(separator: wide, vertical: rowPadding))
        }
        .onMove { source, destination in
            guard let from: Int = source.first else { return }
            if let change: QueueMove = QueueTreeKt.moveInTree(rows: upcomingTree, from: Int32(from), to: Int32(destination)) {
                move(change)
            }
        }
        // A Listen Together guest's queue is the host's.
        .moveDisabled(player.isGuest)
    }

    private func setUpcoming(_ tracks: [PlayerTrack]) {
        upcoming = tracks
        upcomingTree = IosPlayer.shared.queueRows(tracks: tracks, folded: lifted.map { (id: String) -> Set<String> in foldedUpcoming.union([id]) } ?? foldedUpcoming)
    }

    /// Folds an open video that is held, before the list lifts its row, and opens it again once it was dropped,
    /// let go, or its menu is closed.
    private func fold(_ row: QueueTreeRow) {
        guard !row.isFolded else { return }
        lifted = row.id
        withAnimation(.snappy(duration: 0.2)) {
            setUpcoming(upcoming)
        }
        lift.wait?.cancel()
        lift.wait = Task { @MainActor in
            // The list lifts a row, or opens its menu, half a second into the hold; a menu can turn into a drag.
            try? await Task.sleep(for: .milliseconds(700))
            var idle: Int = 0
            while idle < 3 && !Task.isCancelled {
                idle = lift.dragging || lift.menuShown ? 0 : idle + 1
                try? await Task.sleep(for: .milliseconds(100))
            }
            guard !Task.isCancelled, lifted != nil else { return }
            lifted = nil
            withAnimation(.snappy) {
                setUpcoming(upcoming)
            }
        }
    }

    /// Shown at once; the player's own answer is the same.
    private func move(_ change: QueueMove) {
        guard !player.isGuest else { return }
        setUpcoming(QueueTreeKt.movedTracks(tracks: upcoming, move: change))
        player.moveUpcoming(change)
    }

    /// The tracks a row stands for: a video's are all the songs under it.
    private static func offsets(of row: QueueTreeRow) -> IndexSet {
        IndexSet(integersIn: Int(row.index)..<Int(row.index + row.count))
    }

    /// Play next moves the row up to right after the current song instead of queueing it again.
    private func upcomingMenu(_ row: QueueTreeRow) -> some View {
        ItemMenu(
            item: PlaybackKt.itemOf(track: row.track),
            app: app,
            player: player,
            showsAddToQueue: false,
            onPlayNext: {
                if row.index > 0 {
                    move(QueueMove(index: row.index, count: row.count, to: 0))
                }
            },
            removal: player.isGuest ? nil : ItemRemoval(title: "remove_from_queue") {
                removeUpcoming(QueueView.offsets(of: row))
            },
            splitVideo: row.isVideo ? row.track : nil
        )
    }

    private func removeUpcoming(_ offsets: IndexSet) {
        let base: Int32 = player.state.index + 1
        let removedTracks: [(Int32, PlayerTrack)] = offsets.sorted().compactMap { (offset: Int) -> (Int32, PlayerTrack)? in
            offset < upcoming.count ? (base + Int32(offset), upcoming[offset]) : nil
        }
        var left: [PlayerTrack] = upcoming
        left.remove(atOffsets: offsets)
        setUpcoming(left)
        player.removeUpcoming(at: offsets)
        // One undo group per event, undone in reverse: the highest goes in first so it comes back last.
        for (index, track) in removedTracks.reversed() {
            registerQueueUndo(index: index, track: track, upcoming: true)
        }
    }

    private func removeFromQueue(at index: Int32, track: PlayerTrack) {
        IosPlayer.shared.removeQueueItem(index: index)
        registerQueueUndo(index: index, track: track)
    }

    /// An upcoming row comes back still upcoming, even when playback has moved past its old place.
    private func registerQueueUndo(index: Int32, track: PlayerTrack, upcoming: Bool = false) {
        var restoredAt: Int32 = index
        NoticeCenter.shared.removed(track.title, action: String(localized: "remove_from_queue")) {
            let current: Int32 = IosPlayer.shared.state.value.index
            restoredAt = upcoming ? max(index, current + 1) : index
            IosPlayer.shared.insertQueueItem(index: restoredAt, track: track)
        } remove: {
            let queue: [PlayerTrack] = IosPlayer.shared.state.value.queue
            if restoredAt < queue.count, queue[Int(restoredAt)].id == track.id {
                IosPlayer.shared.removeQueueItem(index: restoredAt)
            }
        }
    }

    @ViewBuilder
    private var autoplayRows: some View {
        if player.autoplay && !autoplayQueue.isEmpty {
            QueueSectionLabel(title: Text("autoplay"), systemImage: "infinity")
                .modifier(chrome(separator: false, vertical: 10))
            ForEach(QueueEntry.entries(autoplayQueue)) { (entry: QueueEntry) in
                QueueRow(track: entry.track, wide: wide, showsHandle: true)
                    .opacity(0.8)
                    .onTapGesture {
                        if !player.isGuest {
                            IosPlayer.shared.playAutoplayItem(offset: Int32(entry.index))
                        }
                    }
                    .modifier(QueueRowCard(track: entry.track) {
                        ItemMenu(item: PlaybackKt.itemOf(track: entry.track), app: app, player: player, showsAddToQueue: false)
                    })
                    .modifier(chrome(separator: wide, vertical: rowPadding))
            }
            .onMove { source, destination in
                guard let from: Int = source.first else { return }
                autoplayQueue.move(fromOffsets: source, toOffset: destination)
                let to: Int = destination > from ? destination - 1 : destination
                IosPlayer.shared.moveAutoplayItem(from: Int32(from), to: Int32(to))
            }
            .moveDisabled(player.isGuest)
        }
    }
}

/// What a held video's row is doing; not observed, as nothing is drawn from it.
@MainActor
final class QueueLift {
    var dragging: Bool = false
    var menuShown: Bool = false
    var wait: Task<Void, Never>?
}

/// Tells when a video's row is held, a little before the list lifts it, and follows its drag.
struct QueueVideoLift: ViewModifier {
    let isActive: Bool
    let lift: QueueLift
    let onHold: () -> Void

    func body(content: Content) -> some View {
        if isActive {
            content
                .onRowDrag { (dragging: Bool) in
                    lift.dragging = dragging
                }
                .simultaneousGesture(LongPressGesture(minimumDuration: 0.2).onEnded { (_: Bool) in onHold() })
        } else {
            content
        }
    }
}

/// What can be done to a split video as a whole.
struct QueueVideoMenu: View {
    let video: PlayerTrack

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        if !player.isGuest {
            Section {
                Button {
                    NowPlayingSession.shared.songsVideo = video
                } label: {
                    Label("video_edit_songs", systemImage: "pencil")
                }
                Button {
                    TracklistsKt.playAsOneTrack(track: video)
                } label: {
                    Label("video_one_track", systemImage: "rectangle.compress.vertical")
                }
                Button(role: .destructive) {
                    IosPlayer.shared.removeVideo(videoId: video.id)
                } label: {
                    Label("video_remove_songs", systemImage: "trash")
                }
            }
        }
    }
}

/// A track of the queue, a video over its songs, which looks like any other, or a song under it.
struct QueueTreeRowView: View {
    let row: QueueTreeRow
    var wide: Bool = false
    var showsHandle: Bool = true

    var body: some View {
        if row.isVideo {
            QueueRow(track: row.track, wide: wide, showsHandle: showsHandle, folded: row.isFolded)
        } else if row.track.isInVideo {
            QueueSongRow(row: row, wide: wide, showsHandle: showsHandle)
        } else {
            QueueRow(track: row.track, wide: wide, showsHandle: showsHandle)
        }
    }
}

/// The line from a video to one of its songs: down past it to the next, or round the corner to the last.
struct QueueBranch: Shape {
    let isFirst: Bool
    let isLast: Bool
    /// The room the list leaves over and under a row, which the line crosses to meet the next one's.
    let gap: CGFloat

    private static let x: CGFloat = 24
    private static let corner: CGFloat = 8

    func path(in rect: CGRect) -> Path {
        let x: CGFloat = QueueBranch.x
        let corner: CGFloat = QueueBranch.corner
        // The first one's also crosses the room under the video's cover.
        let top: CGFloat = rect.minY - gap * (isFirst ? 2 : 1)
        var path: Path = Path()
        path.move(to: CGPoint(x: x, y: top))
        if !isLast {
            path.addLine(to: CGPoint(x: x, y: rect.maxY + gap))
            path.move(to: CGPoint(x: x, y: rect.midY - corner))
        }
        path.addLine(to: CGPoint(x: x, y: rect.midY - corner))
        path.addQuadCurve(to: CGPoint(x: x + corner, y: rect.midY), control: CGPoint(x: x, y: rect.midY))
        path.addLine(to: CGPoint(x: rect.maxX, y: rect.midY))
        return path
    }
}

/// A song under its video: a branch in the place of the cover, which is the video's, and its text under the video's.
struct QueueSongRow: View {
    let row: QueueTreeRow
    var wide: Bool = false
    var showsHandle: Bool = true

    @Environment(\.colorSchemeContrast) private var contrast: ColorSchemeContrast

    private var track: PlayerTrack { row.track }

    var body: some View {
        HStack(spacing: Theme.Spacing.rowTextGap) {
            QueueBranch(isFirst: row.isFirst, isLast: row.isLast, gap: wide ? 4 : 8)
                .stroke(Color.white.opacity(0.35), style: StrokeStyle(lineWidth: 2, lineCap: .butt, lineJoin: .round))
                // As wide as the video's cover.
                .frame(width: track.hasVideoFrame ? Theme.Size.rowArtwork * 16 / 9 : Theme.Size.rowArtwork)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: track.title)
                    .font(wide ? Font.subheadline : Font.subheadline.weight(.medium))
                    .foregroundStyle(Color.white)
                    .lineLimit(1)
                // The channel stands on the video's row.
                if let performer: String = IosPlayer.shared.performerOf(track: track) {
                    Text(verbatim: performer)
                        .font(wide ? Theme.Fonts.footnote : Theme.Fonts.rowSubtitle)
                        .foregroundStyle(Color.white.opacity(contrast == ColorSchemeContrast.increased ? 0.8 : 0.55))
                        .lineLimit(1)
                }
            }
            .padding(.vertical, 6)
            Spacer(minLength: 8)
            Text(verbatim: Theme.time(track.durationSeconds))
                .font(Theme.Fonts.footnote)
                .monospacedDigit()
                .foregroundStyle(Color.white.opacity(0.45))
            if showsHandle {
                QueueRowHandle()
            }
        }
        .contentShape(.rect)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
    }
}

struct QueueRowHandle: View {
    var body: some View {
        Image(systemName: "line.3.horizontal")
            .font(.system(size: 20))
            .foregroundStyle(Color.white.opacity(0.45))
            .accessibilityHidden(true)
    }
}

/// A queue row with an identity that survives edits: the track id plus which occurrence of that
/// track it is, since a queue may hold the same track more than once.
struct QueueEntry: Identifiable {
    let id: String
    let index: Int
    let track: PlayerTrack

    init(id: String, index: Int, track: PlayerTrack) {
        self.id = id
        self.index = index
        self.track = track
    }

    init(row: QueueTreeRow) {
        self.init(id: row.id, index: Int(row.index), track: row.track)
    }

    static func entries(_ tracks: [PlayerTrack]) -> [QueueEntry] {
        var seen: [String: Int] = [:]
        var result: [QueueEntry] = []
        result.reserveCapacity(tracks.count)
        for (index, track) in tracks.enumerated() {
            let occurrence: Int = seen[track.id, default: 0]
            seen[track.id] = occurrence + 1
            result.append(QueueEntry(id: track.id + "#" + String(occurrence), index: index, track: track))
        }
        return result
    }
}

/// A held queue row shrinks to its song's card, as songs do everywhere else.
struct QueueRowCard<Menu: View>: ViewModifier {
    let track: PlayerTrack
    /// Told as the menu opens and closes.
    var onPreview: ((Bool) -> Void)? = nil
    @ViewBuilder let menu: () -> Menu

    func body(content: Content) -> some View {
        content
            .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous))
            .contextMenu {
                menu()
            } preview: {
                SongPreviewCard(item: PlaybackKt.itemOf(track: track), showsAlbumArrow: false)
                    .onAppear { onPreview?(true) }
                    .onDisappear { onPreview?(false) }
            }
    }
}

/// Clears the list's own row look: no background, optional hairline, the queue's margins.
struct QueueRowChrome: ViewModifier {
    let margin: CGFloat
    let vertical: CGFloat
    let showsSeparator: Bool

    func body(content: Content) -> some View {
        content
            .listRowBackground(Color.clear)
            .listRowSeparator(showsSeparator ? Visibility.visible : Visibility.hidden)
            .listRowSeparatorTint(Color.white.opacity(0.15))
            .listRowInsets(EdgeInsets(top: vertical, leading: margin, bottom: vertical, trailing: margin))
    }
}

/// "Next up", then Clear and the autoplay switch; shuffle and repeat live in the player's controls.
struct QueueHeader: View {
    let canClear: Bool

    @Environment(PlayerModel.self) private var player: PlayerModel
    @State private var confirmClear: Bool = false

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            Text("next_up")
                .font(Theme.Fonts.headline)
                .foregroundStyle(Color.white)
            Spacer(minLength: 8)
            Button {
                confirmClear = true
            } label: {
                Text("clear")
                    .font(Theme.Fonts.rowTitle)
                    .foregroundStyle(Color.white.opacity(canClear && !player.isGuest ? 0.5 : 0.2))
                    .padding(.vertical, 6)
                    .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .disabled(!canClear || player.isGuest)
            .confirmationDialog(Text("clear_queue_confirm"), isPresented: $confirmClear, titleVisibility: .visible) {
                Button("clear_queue", role: .destructive) {
                    withAnimation(.snappy) {
                        player.clearUpcoming()
                    }
                }
            }
            QueueModeButtons(pillWidth: 52)
                .disabled(player.isGuest)
                .opacity(player.isGuest ? 0.5 : 1)
        }
        .accessibilityAddTraits(.isHeader)
    }
}

struct QueueSectionLabel: View {
    let title: Text
    let systemImage: String

    var body: some View {
        HStack(spacing: 6) {
            Image(systemName: systemImage)
                .font(.system(size: 13, weight: .semibold))
            title
                .font(Theme.Fonts.miniPlayerTitle)
        }
        .foregroundStyle(Color.white.opacity(0.5))
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityAddTraits(.isHeader)
    }
}

struct QueueRow: View {
    let track: PlayerTrack
    var wide: Bool = false
    var showsHandle: Bool = true
    /// Whether the songs under a video are hidden; nil for a track without any.
    var folded: Bool? = nil

    @Environment(\.colorSchemeContrast) private var contrast: ColorSchemeContrast

    var body: some View {
        HStack(spacing: Theme.Spacing.rowTextGap) {
            Artwork(url: track.artworkUrl, size: Theme.Size.rowArtwork, radius: 6, video: track.hasVideoFrame)
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: track.title)
                    .font(wide ? Font.subheadline : Font.subheadline.weight(.medium))
                    .foregroundStyle(Color.white)
                    .lineLimit(1)
                Text(verbatim: track.artist ?? "")
                    .font(wide ? Theme.Fonts.footnote : Theme.Fonts.rowSubtitle)
                    .foregroundStyle(Color.white.opacity(contrast == ColorSchemeContrast.increased ? 0.8 : 0.55))
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            if let folded {
                Image(systemName: "chevron.down")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(Color.white.opacity(0.45))
                    .rotationEffect(.degrees(folded ? -90 : 0))
                    .accessibilityHidden(true)
            }
            if showsHandle {
                QueueRowHandle()
            }
        }
        .contentShape(.rect)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityHint(folded == nil ? Text(verbatim: "") : Text("queue_fold_hint"))
    }
}

/// The autoplay switch as a flat translucent pill; filled while on.
struct QueueModeButtons: View {
    /// nil: the pill takes the width it is given.
    var pillWidth: CGFloat? = nil

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        pill(systemImage: "infinity", isOn: player.autoplay, label: "autoplay") {
            player.toggleAutoplay()
        }
    }

    private func pill(systemImage: String, isOn: Bool, label: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(isOn ? NowPlayingSession.shared.knockout : Color.white)
                .contentTransition(.symbolEffect(.replace))
                .frame(minWidth: pillWidth, maxWidth: pillWidth ?? CGFloat.infinity)
                .frame(height: 34)
                .background {
                    Capsule().fill(Color.white.opacity(isOn ? 0.65 : 0.1))
                }
                .contentShape(.capsule)
        }
        .buttonStyle(NowPlayingPressStyle(halo: 0))
        .accessibilityLabel(Text(label))
        .accessibilityAddTraits(isOn ? AccessibilityTraits.isSelected : AccessibilityTraits())
    }
}
