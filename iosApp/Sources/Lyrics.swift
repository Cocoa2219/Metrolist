import Shared
import SwiftUI

/// Lyrics of the current track, embedded in Now Playing (white on the artwork colours).
struct LyricsView: View {
    var margin: CGFloat = Theme.Spacing.nowPlayingMargin

    @Environment(PlayerModel.self) private var player: PlayerModel
    @State private var lines: [LyricLine] = []
    @State private var synced: Bool = true
    @State private var loaded: Bool = false

    var body: some View {
        Group {
            if lines.isEmpty {
                placeholder
            } else {
                LyricsLines(lines: lines, synced: synced, margin: margin)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .task(id: player.currentID) {
            loaded = false
            lines = []
            guard let id: String = player.currentID else {
                loaded = true
                return
            }
            for await state in LyricsKt.lyrics(trackId: id) {
                lines = state.lines
                synced = state.isSynced
                loaded = !state.isLoading
            }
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
/// is only redrawn when the line changes, not on every position tick. Lines without times are plain
/// text: nothing is highlighted, followed or seekable.
struct LyricsLines: View {
    let lines: [LyricLine]
    var synced: Bool = true
    var margin: CGFloat = Theme.Spacing.nowPlayingMargin

    @Environment(PlayerModel.self) private var player: PlayerModel
    @State private var active: Int = -1
    /// True while the user scrolls by hand: lines sharpen and the view stops following playback.
    @State private var browsing: Bool = false

    private static let anchor: UnitPoint = UnitPoint(x: 0.5, y: 0.22)
    /// The line spacing setting is a multiple of the line height; at this one the lines sit as designed.
    private static let designSpacing: CGFloat = 1.3

    private var spacing: CGFloat {
        CGFloat(AppSettings.shared.float(FloatSetting.lyricsLineSpacing))
    }

    private var textSize: CGFloat {
        CGFloat(AppSettings.shared.float(FloatSetting.lyricsTextSize))
    }

    var body: some View {
        // Android's LyricsPosition names: LEFT, CENTER or RIGHT.
        let position: String = AppSettings.shared.text(TextSetting.lyricsTextPosition)
        let tapToSeek: Bool = AppSettings.shared.isOn(BoolSetting.lyricsClick)
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 28 * spacing / LyricsLines.designSpacing) {
                    ForEach(Array(lines.enumerated()), id: \.offset) { index, line in
                        Button {
                            guard synced, tapToSeek else { return }
                            browsing = false
                            player.seek(to: line.startSeconds)
                        } label: {
                            LyricsLineLabel(
                                text: line.text,
                                distance: synced ? distance(of: index) : 0,
                                sharp: browsing || !synced,
                                position: position,
                                size: textSize,
                                lineSpacing: max(0, spacing - LyricsLines.designSpacing) * textSize
                            )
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
            guard synced else { return }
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
        guard AppSettings.shared.isOn(BoolSetting.lyricsScroll) else { return }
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
    /// LEFT, CENTER or RIGHT.
    var position: String = "LEFT"
    var size: CGFloat = LyricsLineLabel.designSize
    var lineSpacing: CGFloat = 0

    /// The point size of `Theme.Fonts.lyric`, which also follows Dynamic Type and so is kept for it.
    private static let designSize: CGFloat = 34

    var body: some View {
        Text(verbatim: text)
            .font(size == LyricsLineLabel.designSize ? Theme.Fonts.lyric : Font.system(size: size, weight: .bold))
            .tracking(-0.4)
            .lineSpacing(lineSpacing)
            .multilineTextAlignment(position == "CENTER" ? TextAlignment.center : (position == "RIGHT" ? TextAlignment.trailing : TextAlignment.leading))
            .foregroundStyle(Color.white.opacity(distance == 0 ? 1.0 : 0.35))
            .blur(radius: sharp ? 0 : blurRadius)
            .frame(maxWidth: .infinity, alignment: position == "CENTER" ? Alignment.center : (position == "RIGHT" ? Alignment.trailing : Alignment.leading))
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
