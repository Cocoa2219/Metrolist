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
    // Snapshots of the queue, refreshed only when it changes; `player.state` itself changes twice a
    // second, which would rebuild the list under a drag.
    @State private var history: [PlayerTrack] = IosPlayer.shared.state.value.history
    @State private var upcoming: [PlayerTrack] = IosPlayer.shared.state.value.upcoming
    @State private var autoplayQueue: [PlayerTrack] = IosPlayer.shared.state.value.autoplayQueue

    private static let nextID: String = "queue-next-up"

    var body: some View {
        VStack(spacing: 0) {
            if !wide {
                QueueModeButtons()
                    .padding(.horizontal, margin)
                    .padding(.top, 34)
                    .padding(.bottom, 20)
            }
            list
        }
        .task {
            for await state in IosPlayer.shared.state {
                let newHistory: [PlayerTrack] = state.history
                if newHistory != history {
                    history = newHistory
                }
                let newUpcoming: [PlayerTrack] = state.upcoming
                if newUpcoming != upcoming {
                    upcoming = newUpcoming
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
                QueueHeader(subtitle: player.current?.album, wide: wide, canClear: !upcoming.isEmpty)
                    .modifier(chrome(separator: false, vertical: 10))
                    .id(QueueView.nextID)
                upcomingRows
                autoplayRows
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .scrollIndicators(.hidden)
            .environment(\.defaultMinListRowHeight, 1)
            // A short fixed fade: a share of the height hid a whole row on a tall list.
            .mask {
                VStack(spacing: 0) {
                    Color.black
                    LinearGradient(colors: [Color.black, Color.clear], startPoint: .top, endPoint: .bottom)
                        .frame(height: 24)
                }
            }
            .task {
                // The list opens on "Next up"; history is above it.
                try? await Task.sleep(for: .milliseconds(60))
                proxy.scrollTo(QueueView.nextID, anchor: .top)
            }
            .onChange(of: history.count) { _, _ in
                proxy.scrollTo(QueueView.nextID, anchor: .top)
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
            ForEach(QueueEntry.entries(history)) { (entry: QueueEntry) in
                QueueRow(track: entry.track, wide: wide, showsHandle: false)
                    .opacity(0.6)
                    .onTapGesture {
                        IosPlayer.shared.jumpTo(index: Int32(entry.index))
                    }
                    .contextMenu {
                        historyMenu(entry)
                    }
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
            removal: ItemRemoval(title: "remove_from_queue") {
                IosPlayer.shared.removeQueueItem(index: index)
            }
        )
    }

    @ViewBuilder
    private var upcomingRows: some View {
        if upcoming.isEmpty {
            Text(verbatim: "Nothing queued")
                .font(Theme.Fonts.rowSubtitle)
                .foregroundStyle(Color.white.opacity(0.5))
                .frame(maxWidth: .infinity, alignment: .leading)
                .modifier(chrome(separator: false, vertical: 8))
        }
        ForEach(QueueEntry.entries(upcoming)) { (entry: QueueEntry) in
            QueueRow(track: entry.track, wide: wide, showsHandle: true)
                .onTapGesture {
                    player.jump(toUpcoming: entry.index)
                }
                .contextMenu {
                    upcomingMenu(entry)
                }
                .modifier(chrome(separator: wide, vertical: rowPadding))
        }
        .onMove { source, destination in
            upcoming.move(fromOffsets: source, toOffset: destination)
            player.moveUpcoming(fromOffsets: source, toOffset: destination)
        }
        .onDelete { offsets in
            upcoming.remove(atOffsets: offsets)
            player.removeUpcoming(at: offsets)
        }
    }

    /// Play next moves the row up to right after the current song instead of queueing it again.
    private func upcomingMenu(_ entry: QueueEntry) -> some View {
        let offsets: IndexSet = IndexSet(integer: entry.index)
        return ItemMenu(
            item: PlaybackKt.itemOf(track: entry.track),
            app: app,
            player: player,
            showsAddToQueue: false,
            onPlayNext: {
                upcoming.move(fromOffsets: offsets, toOffset: 0)
                player.moveUpcoming(fromOffsets: offsets, toOffset: 0)
            },
            removal: ItemRemoval(title: "remove_from_queue") {
                upcoming.remove(atOffsets: offsets)
                player.removeUpcoming(at: offsets)
            }
        )
    }

    @ViewBuilder
    private var autoplayRows: some View {
        if player.autoplay && !autoplayQueue.isEmpty {
            QueueSectionLabel(title: Text("autoplay"), systemImage: "infinity")
                .modifier(chrome(separator: false, vertical: 10))
            ForEach(QueueEntry.entries(autoplayQueue)) { (entry: QueueEntry) in
                QueueRow(track: entry.track, wide: wide, showsHandle: false)
                    .opacity(0.8)
                    .onTapGesture {
                        IosPlayer.shared.playNext(tracks: [entry.track])
                        IosPlayer.shared.next()
                    }
                    .contextMenu {
                        ItemMenu(item: PlaybackKt.itemOf(track: entry.track), app: app, player: player, showsAddToQueue: false)
                    }
                    .modifier(chrome(separator: wide, vertical: rowPadding))
            }
        }
    }
}

/// A queue row with an identity that survives edits: the track id plus which occurrence of that
/// track it is, since a queue may hold the same track more than once.
struct QueueEntry: Identifiable {
    let id: String
    let index: Int
    let track: PlayerTrack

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

/// "Next up", the album the queue came from, Clear and (iPad) the mode pills.
struct QueueHeader: View {
    let subtitle: String?
    let wide: Bool
    let canClear: Bool

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text("next_up")
                    .font(Theme.Fonts.headline)
                    .foregroundStyle(Color.white)
                if let subtitle {
                    Text(verbatim: "From " + subtitle)
                        .font(wide ? Theme.Fonts.rowSubtitle : Theme.Fonts.rowTitle)
                        .foregroundStyle(Color.white.opacity(0.5))
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 8)
            Button {
                withAnimation(.snappy) {
                    player.clearUpcoming()
                }
            } label: {
                Text("clear")
                    .font(Theme.Fonts.rowTitle)
                    .foregroundStyle(Color.white.opacity(canClear ? 0.5 : 0.2))
                    .padding(.vertical, 6)
                    .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .disabled(!canClear)
            if wide {
                QueueModeButtons(pillWidth: 76)
            }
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

    var body: some View {
        HStack(spacing: Theme.Spacing.rowTextGap) {
            Artwork(url: track.artworkUrl, size: Theme.Size.rowArtwork, radius: 6)
            VStack(alignment: .leading, spacing: 3) {
                Text(verbatim: track.title)
                    .font(wide ? Font.subheadline : Font.subheadline.weight(.medium))
                    .foregroundStyle(Color.white)
                    .lineLimit(1)
                Text(verbatim: track.artist ?? "")
                    .font(wide ? Theme.Fonts.footnote : Theme.Fonts.rowSubtitle)
                    .foregroundStyle(Color.white.opacity(0.55))
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            if showsHandle {
                Image(systemName: "line.3.horizontal")
                    .font(.system(size: 20))
                    .foregroundStyle(Color.white.opacity(0.45))
                    .accessibilityHidden(true)
            }
        }
        .contentShape(.rect)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
    }
}

/// Shuffle, repeat (off / all / one) and autoplay as flat translucent pills; filled while on.
struct QueueModeButtons: View {
    /// nil: the pills share the width equally.
    var pillWidth: CGFloat? = nil

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        HStack(spacing: 12) {
            pill(systemImage: "shuffle", isOn: player.shuffle, label: "shuffle") {
                player.toggleShuffle()
            }
            pill(systemImage: repeatSymbol, isOn: player.repeatMode != RepeatMode.off, label: repeatLabel) {
                player.cycleRepeatMode()
            }
            pill(systemImage: "infinity", isOn: player.autoplay, label: "autoplay") {
                player.toggleAutoplay()
            }
        }
    }

    private var repeatSymbol: String {
        player.repeatMode == RepeatMode.one ? "repeat.1" : "repeat"
    }

    private var repeatLabel: LocalizedStringKey {
        if player.repeatMode == RepeatMode.one {
            return "repeat_mode_one"
        }
        if player.repeatMode == RepeatMode.all {
            return "repeat_mode_all"
        }
        return "repeat_mode_off"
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
