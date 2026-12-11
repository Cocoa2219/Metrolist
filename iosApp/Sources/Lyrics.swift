import Shared
import SwiftUI

/// Lyrics of the current track, embedded in Now Playing (white on the artwork colours).
struct LyricsView: View {
    var margin: CGFloat = Theme.Spacing.nowPlayingMargin

    @Environment(PlayerModel.self) private var player: PlayerModel
    @State private var lines: [LyricLine] = []
    @State private var loaded: Bool = false

    var body: some View {
        Group {
            if lines.isEmpty {
                placeholder
            } else {
                LyricsLines(lines: lines, margin: margin)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: player.currentID) {
            loaded = false
            lines = []
            if let id: String = player.currentID {
                lines = (try? await BrowseKt.lyrics(trackId: id)) ?? []
            }
            loaded = true
        }
    }

    @ViewBuilder
    private var placeholder: some View {
        if loaded {
            VStack(spacing: 10) {
                Image(systemName: "quote.bubble")
                    .font(.system(size: 34))
                Text("lyrics_not_found")
                    .font(Theme.Fonts.headline)
            }
            .foregroundStyle(Color.white.opacity(0.6))
        } else {
            ProgressView().tint(Color.white)
        }
    }
}

/// The scrolling lines. The active line is found by watching the player's flow directly, so the list
/// is only redrawn when the line changes, not on every position tick.
struct LyricsLines: View {
    let lines: [LyricLine]
    var margin: CGFloat = Theme.Spacing.nowPlayingMargin

    @Environment(PlayerModel.self) private var player: PlayerModel
    @State private var active: Int = -1
    /// True while the user scrolls by hand: lines sharpen and the view stops following playback.
    @State private var browsing: Bool = false

    private static let anchor: UnitPoint = UnitPoint(x: 0.5, y: 0.22)

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 28) {
                    ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                        Button {
                            browsing = false
                            player.seek(to: line.startSeconds)
                        } label: {
                            LyricsLineLabel(text: line.text, distance: distance(of: index), sharp: browsing)
                        }
                        .buttonStyle(.plain)
                        .id(index)
                    }
                }
                .padding(.horizontal, margin)
                .padding(.top, 56)
                .padding(.bottom, 280)
            }
            .scrollIndicators(.hidden)
            .onScrollPhaseChange { _, phase in
                if phase == ScrollPhase.interacting || phase == ScrollPhase.decelerating {
                    browsing = true
                }
            }
            .onChange(of: active) { _, index in
                follow(index, proxy: proxy, animated: true)
            }
            .onAppear {
                follow(active, proxy: proxy, animated: false)
            }
        }
        .mask {
            LinearGradient(
                stops: [
                    Gradient.Stop(color: Color.clear, location: 0),
                    Gradient.Stop(color: Color.black, location: 0.1),
                    Gradient.Stop(color: Color.black, location: 0.82),
                    Gradient.Stop(color: Color.clear, location: 1)
                ],
                startPoint: .top,
                endPoint: .bottom
            )
        }
        .task(id: lines.count) {
            for await state in IosPlayer.shared.state {
                let index: Int = LyricsLines.activeIndex(in: lines, at: state.positionSeconds)
                if index != active {
                    active = index
                }
            }
        }
        .task(id: browsing) {
            // Hand scrolling is given a few quiet seconds before the view follows playback again.
            guard browsing else { return }
            try? await Task.sleep(for: .seconds(4))
            if !Task.isCancelled {
                browsing = false
            }
        }
    }

    private func follow(_ index: Int, proxy: ScrollViewProxy, animated: Bool) {
        guard !browsing, index >= 0, index < lines.count else { return }
        if animated {
            withAnimation(.easeInOut(duration: 0.5)) {
                proxy.scrollTo(index, anchor: LyricsLines.anchor)
            }
        } else {
            proxy.scrollTo(index, anchor: LyricsLines.anchor)
        }
    }

    /// Lines from the active one: 0 is active, negative already sung. Before the first line starts
    /// every line counts as upcoming.
    private func distance(of index: Int) -> Int {
        active < 0 ? index + 1 : index - active
    }

    /// The last line that has started, or -1 before the first one.
    static func activeIndex(in lines: [LyricLine], at position: Double) -> Int {
        (lines.lastIndex { (line: LyricLine) -> Bool in line.startSeconds <= position }) ?? -1
    }
}

/// One lyric line: white when active, dimmed otherwise and blurred the further it is from the active one.
struct LyricsLineLabel: View {
    let text: String
    let distance: Int
    let sharp: Bool

    var body: some View {
        Text(verbatim: text)
            .font(Theme.Fonts.lyric)
            .tracking(-0.4)
            .multilineTextAlignment(.leading)
            .foregroundStyle(Color.white.opacity(distance == 0 ? 1.0 : 0.35))
            .blur(radius: sharp ? 0 : blurRadius)
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(.rect)
            .animation(.easeInOut(duration: 0.35), value: distance)
            .animation(.easeInOut(duration: 0.25), value: sharp)
    }

    private var blurRadius: CGFloat {
        if distance == 0 || distance == 1 {
            return 0
        }
        if distance == 2 || distance == -1 {
            return 2
        }
        return 3.5
    }
}
