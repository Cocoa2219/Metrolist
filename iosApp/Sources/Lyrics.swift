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
            } else if synced && AppSettings.shared.isOn(BoolSetting.accompanistLyrics) {
                AccompanistLyricsLines(lines: lines)
            } else {
                LyricsLines(lines: LyricsView.flattened(lines), synced: synced, margin: margin)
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

    /// Background vocals are kept with their line for Accompanist; here they are lines of their own
    /// again, in time order (ties in source order) so that the active line moves on through them.
    static func flattened(_ lines: [LyricLine]) -> [LyricLine] {
        lines.flatMap { (line: LyricLine) -> [LyricLine] in [line] + line.background }
            .enumerated()
            .sorted { (a: (offset: Int, element: LyricLine), b: (offset: Int, element: LyricLine)) -> Bool in
                (a.element.startSeconds, a.offset) < (b.element.startSeconds, b.offset)
            }
            .map { (entry: (offset: Int, element: LyricLine)) -> LyricLine in entry.element }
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
/// is only redrawn when the line changes, not on every position tick; within the active line the
/// words are drawn once a frame from `clock`. Lines without times are plain text: nothing is
/// highlighted, followed or seekable.
struct LyricsLines: View {
    let lines: [LyricLine]
    var synced: Bool = true
    var margin: CGFloat = Theme.Spacing.nowPlayingMargin

    @Environment(PlayerModel.self) private var player: PlayerModel
    @State private var active: Int = -1
    /// True while the user scrolls by hand: lines sharpen and the view stops following playback.
    @State private var browsing: Bool = false
    @State private var clock: LyricsClock = LyricsClock()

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
        let wordStyle: LyricsWordStyle = LyricsWordStyle(rawValue: AppSettings.shared.text(TextSetting.lyricsAnimationStyle)) ?? LyricsWordStyle.apple
        let glow: Bool = AppSettings.shared.isOn(BoolSetting.lyricsGlow)
        let running: Bool = player.isPlaying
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
                                lineSpacing: max(0, spacing - LyricsLines.designSpacing) * textSize,
                                words: line.words,
                                start: line.startSeconds,
                                style: LyricsLines.style(of: line, synced: synced, wordStyle: wordStyle, glow: glow),
                                running: running,
                                clock: clock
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
                clock.report(position: state.positionSeconds, running: state.isPlaying && !state.isLoading)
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

    /// How a line is drawn while it is active: word by word in the chosen style when it has word times,
    /// else as a whole with the glow when that is switched on, else (nil) simply white, as before.
    static func style(of line: LyricLine, synced: Bool, wordStyle: LyricsWordStyle, glow: Bool) -> LyricsWordStyle? {
        guard synced else { return nil }
        if !line.words.isEmpty {
            return wordStyle
        }
        return glow ? LyricsWordStyle.line : nil
    }

    /// The last line that has started, or -1 before the first one.
    static func activeIndex(in lines: [LyricLine], at position: Double) -> Int {
        (lines.lastIndex { (line: LyricLine) -> Bool in line.startSeconds <= position }) ?? -1
    }
}

/// The playback position between the player's reports, which only come twice a second. Not observable
/// on purpose: the active line reads it once a frame, and nothing is to be redrawn when a report arrives.
@MainActor
final class LyricsClock {
    private var position: Double = 0
    private var reported: Date = Date.distantPast
    private var running: Bool = false

    /// States that repeat the last position (a change elsewhere in the player state) are not taken as new.
    func report(position: Double, running: Bool) {
        guard position != self.position || running != self.running else { return }
        self.position = position
        self.running = running
        reported = Date.now
    }

    /// Runs on for at most a second past the last report, so a stalled player does not sing ahead.
    func seconds(at date: Date) -> Double {
        running ? position + min(1, max(0, date.timeIntervalSince(reported))) : position
    }
}

/// Android's LyricsAnimationStyle names, and `line` for a line without word times that glows as a whole.
enum LyricsWordStyle: String {
    case plain = "NONE"
    case fade = "FADE"
    case glow = "GLOW"
    case slide = "SLIDE"
    case karaoke = "KARAOKE"
    case apple = "APPLE"
    case line = "LINE"

    /// Opacity of a word that has not been sung yet, on the active line.
    var unsung: Double {
        switch self {
        case .plain, .slide, .line: 0.35
        case .fade, .karaoke, .apple, .glow: 0.4
        }
    }

    /// Slide, karaoke and the whole-line glow fill the word from its leading edge; the others brighten it.
    var fills: Bool {
        self == LyricsWordStyle.slide || self == LyricsWordStyle.karaoke || self == LyricsWordStyle.line
    }

    /// Opacity and radius of the glow behind a word that is `progress` (0...1) through being sung.
    /// The radii are about half of Android's, which are in pixels.
    func glow(progress: Double, sung: Bool, time: Double) -> (Double, Double) {
        let eased: Double = progress * progress
        switch self {
        case .plain:
            return (0.0, 0.0)
        case .fade:
            return sung ? (0.15, 3.0) : (0.35 * progress, 5.0 * progress)
        case .glow, .karaoke:
            return sung ? (0.25, 4.0) : (0.5 + 0.3 * eased, 8.0 + 6.0 * eased)
        case .slide:
            return sung ? (0.4, 6.0) : (0.4 * (0.3 + 0.7 * progress), 7.0 + 2.0 * progress)
        case .apple:
            return sung ? (0.2, 4.0) : (0.2 + 0.4 * eased, 5.0 + 6.0 * eased)
        case .line:
            // Keeps breathing for as long as the line is active, three seconds a breath.
            let pulse: Double = time.isFinite ? 0.15 * abs(sin(time * Double.pi / 3)) : 0
            return (0.8 * min(1.0, progress + pulse), 12.0 * (1.0 + pulse))
        }
    }
}

/// Marks a word's `Text` with its times, for `LyricsRenderer` to read from the laid-out runs.
struct LyricWordAttribute: TextAttribute {
    let start: Double
    let end: Double
}

/// Draws a lyric line word by word. Opacity is all done here, so the line's text itself is plain white.
struct LyricsRenderer: TextRenderer {
    let style: LyricsWordStyle
    /// Stands in for runs that carry no word times: the whole line, sung in the time the fill takes.
    let line: LyricWordAttribute
    /// Playback position; infinite for a line that is over, minus infinity for one still to come.
    var time: Double
    /// 1 on the active line and 0 on the others, animated in between.
    var active: Double

    private static let dimmed: Double = 0.35

    var animatableData: Double {
        get { active }
        set { active = newValue }
    }

    /// Room for the glow, which reaches past the text's own bounds.
    var displayPadding: EdgeInsets {
        EdgeInsets(top: 20, leading: 20, bottom: 20, trailing: 20)
    }

    func draw(layout: Text.Layout, in context: inout GraphicsContext) {
        for textLine in layout {
            for run in textLine {
                draw(run, word: run[LyricWordAttribute.self] ?? line, in: context)
            }
        }
    }

    private func draw(_ run: Text.Layout.Run, word: LyricWordAttribute, in context: GraphicsContext) {
        guard active > 0 else {
            var plain: GraphicsContext = context
            plain.opacity = LyricsRenderer.dimmed
            plain.draw(run)
            return
        }
        let sung: Bool = time >= word.end
        var progress: Double = 0
        if sung {
            progress = 1
        } else if time > word.start, word.end > word.start {
            let linear: Double = (time - word.start) / (word.end - word.start)
            // Slide moves at an even pace; the other styles ease in and out of each word.
            progress = style == LyricsWordStyle.slide ? linear : linear * linear * (3 - 2 * linear)
        }
        let target: Double = style.fills ? style.unsung : style.unsung + (1 - style.unsung) * progress
        var base: GraphicsContext = context
        base.opacity = LyricsRenderer.dimmed + (target - LyricsRenderer.dimmed) * active
        let glow: (Double, Double) = time > word.start ? style.glow(progress: progress, sung: sung, time: time) : (0.0, 0.0)
        let glowOpacity: Double = glow.0 * active
        let glowRadius: CGFloat = CGFloat(glow.1)
        if glowOpacity > 0.01, !style.fills {
            base.addFilter(GraphicsContext.Filter.shadow(color: Color.white.opacity(glowOpacity), radius: glowRadius))
        }
        base.draw(run)
        guard style.fills, progress > 0 else { return }
        // ponytail: the fill always runs left to right; mirror it by the run's direction if RTL lyrics need it.
        let bounds: CGRect = run.typographicBounds.rect
        var fill: GraphicsContext = context
        fill.opacity = active
        if glowOpacity > 0.01 {
            fill.addFilter(GraphicsContext.Filter.shadow(color: Color.white.opacity(glowOpacity), radius: glowRadius))
        }
        // Taller than the run so that the clip never cuts the glow above and below it.
        fill.clip(to: Path(CGRect(x: bounds.minX - 20, y: bounds.minY - 20, width: 20 + bounds.width * progress, height: bounds.height + 40)))
        fill.draw(run)
    }
}

/// One lyric line: white when active, dimmed otherwise and blurred the further it is from the active one.
/// With a `style` the line is drawn by `LyricsRenderer`, which follows `clock` while the line is active.
struct LyricsLineLabel: View {
    let text: String
    let distance: Int
    let sharp: Bool
    /// LEFT, CENTER or RIGHT.
    var position: String = "LEFT"
    var size: CGFloat = LyricsLineLabel.designSize
    var lineSpacing: CGFloat = 0
    var words: [LyricWord] = []
    var start: Double = 0
    var style: LyricsWordStyle?
    /// Whether playback is moving; the line is only redrawn every frame while it is.
    var running: Bool = false
    var clock: LyricsClock?

    /// The point size of `Theme.Fonts.lyric`, which also follows Dynamic Type and so is kept for it.
    private static let designSize: CGFloat = 34
    /// How long the whole-line glow takes to fill a line, as on Android.
    private static let lineFill: Double = 1.2

    var body: some View {
        Group {
            if let style {
                TimelineView(.animation(paused: !(running && distance == 0))) { context in
                    content
                        .foregroundStyle(Color.white)
                        .textRenderer(
                            LyricsRenderer(
                                style: style,
                                line: LyricWordAttribute(start: start, end: start + LyricsLineLabel.lineFill),
                                time: time(at: context.date),
                                active: distance == 0 ? 1 : 0
                            )
                        )
                }
            } else {
                content
                    .foregroundStyle(Color.white.opacity(distance == 0 ? 1.0 : 0.35))
            }
        }
        .lineSpacing(lineSpacing)
        .multilineTextAlignment(position == "CENTER" ? TextAlignment.center : (position == "RIGHT" ? TextAlignment.trailing : TextAlignment.leading))
        .blur(radius: sharp ? 0 : blurRadius)
        .frame(maxWidth: .infinity, alignment: position == "CENTER" ? Alignment.center : (position == "RIGHT" ? Alignment.trailing : Alignment.leading))
        .contentShape(.rect)
        .animation(.easeInOut(duration: 0.35), value: distance)
        .animation(.easeInOut(duration: 0.25), value: sharp)
    }

    private var content: Text {
        attributed
            .font(size == LyricsLineLabel.designSize ? Theme.Fonts.lyric : Font.system(size: size, weight: .bold))
            .tracking(-0.4)
    }

    /// The words joined into one text, each carrying its times; a line without word times is its text.
    private var attributed: Text {
        guard style != nil, !words.isEmpty else {
            return Text(verbatim: text)
        }
        return words.reduce(Text(verbatim: "")) { (joined: Text, word: LyricWord) -> Text in
            let timed: Text = Text(verbatim: word.text)
                .customAttribute(LyricWordAttribute(start: word.startSeconds, end: word.endSeconds))
            return Text("\(joined)\(timed)")
        }
    }

    private func time(at date: Date) -> Double {
        if distance == 0, let clock {
            return clock.seconds(at: date)
        }
        return distance < 0 ? Double.infinity : -Double.infinity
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
