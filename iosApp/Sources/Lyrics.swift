import Shared
import SwiftUI
import UIKit

/// Lyrics of the current track, embedded in Now Playing (white on the artwork colours).
struct LyricsView: View {
    var margin: CGFloat

    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.systemColorScheme) private var systemColorScheme: ColorScheme
    @Environment(\.nowPlayingShown) private var shown: Bool
    @State private var lines: [LyricLine] = []
    @State private var synced: Bool = true
    @State private var status: LyricsStatus = LyricsStatus.loading
    /// Bumped by Retry: a failed lookup has ended and is started again.
    @State private var attempt: Int = 0
    /// The song's lyrics offset in ms, already applied to the lines' times.
    @State private var offset: Int = 0
    @State private var sheet: LyricsSheet?
    @AppStorage("lyrics.showsTranslation") private var showsTranslation: Bool = true
    @AppStorage("lyrics.showsRomanization") private var showsRomanization: Bool = true
    /// An AI translation of this track under way, done or failed.
    @State private var translating: LyricsTranslationState?

    /// `PlayerModel.songOrTrack`'s id, for the initialiser, which has no environment yet.
    private static var playingID: String? {
        let state: PlayerState = IosPlayer.shared.state.value
        guard let track: PlayerTrack = state.current else { return nil }
        guard let list: Tracklist = IosPlayer.shared.tracklist.value, list.trackId == track.id else { return track.id }
        return list.song(index: list.indexAt(seconds: state.positionSeconds), video: track, videoSeconds: state.durationSeconds)?.id ?? track.id
    }

    /// Opens on the lyrics last shown for this track, if any, rather than on the loading state.
    init(margin: CGFloat = Theme.Spacing.nowPlayingMargin) {
        self.margin = margin
        if let cached = NowPlayingSession.shared.lyrics, cached.id == LyricsView.playingID {
            _lines = State(initialValue: cached.lines)
            _synced = State(initialValue: cached.synced)
            _status = State(initialValue: cached.status)
            _offset = State(initialValue: cached.offset)
        }
    }

    @Environment(\.nowPlayingControlsInset) private var controlsInset: CGFloat

    var body: some View {
        Group {
            if lines.isEmpty {
                LyricsStatusView(status: status, margin: margin, retry: retry) {
                    present { (track: PlayerTrack) -> LyricsSheet in LyricsSheet.search(track) }
                }
            } else if synced && AppSettings.shared.isOn(BoolSetting.accompanistLyrics) {
                AccompanistLyricsLines(lines: lines, showsTranslation: showsTranslation, showsRomanization: showsRomanization, showsFurigana: AppSettings.shared.isOn(BoolSetting.lyricsFurigana), margin: max(margin, 16), onShare: { (line: LyricLine) in share(from: line) })
                    // On under the controls, which are drawn over it.
                    .padding(.bottom, -controlsInset)
                    .opacity(PerfMonitor.shared.off == PerfEffect.lyrics ? 0 : 1)
            } else {
                LyricsLines(
                    lines: LyricsView.flattened(lines),
                    synced: synced,
                    margin: margin,
                    showsTranslation: showsTranslation,
                    showsRomanization: showsRomanization,
                    onShare: { (line: LyricLine) in share(from: line) }
                )
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .overlay(alignment: .topTrailing) {
            buttons
        }
        .overlay(alignment: .top) {
            translationNotice
                .padding(.top, NowPlayingMetrics.hitTarget + 8)
                .animation(.smooth(duration: 0.3), value: translating)
        }
        .task(id: player.songOrTrack?.id) {
            translating = nil
            guard let id: String = player.songOrTrack?.id else { return }
            for await state in TranslationKt.lyricsTranslation(trackId: id) {
                // A translation that arrives is shown, even if translations were turned off.
                if state.done && !showsTranslation {
                    showsTranslation = true
                }
                translating = state
            }
        }
        // Kept subscribed while closed once this track's lyrics are cached, so a reopen does not look them up again.
        .task(id: LyricsRequest(track: player.songOrTrack?.id, attempt: attempt, shown: shown || NowPlayingSession.shared.lyrics?.id == player.songOrTrack?.id)) {
            let session: NowPlayingSession = NowPlayingSession.shared
            // Closed on a track not loaded yet: nothing is looked up, and the previous track's lines are not shown on opening.
            guard shown || session.lyrics?.id == player.songOrTrack?.id else {
                if !lines.isEmpty {
                    lines = []
                    status = LyricsStatus.loading
                }
                return
            }
            guard let id: String = player.songOrTrack?.id else {
                lines = []
                status = LyricsStatus.notFound
                return
            }
            if session.lyrics?.id != id {
                status = LyricsStatus.loading
                lines = []
            }
            // Only what changed, so an equal emission does not diff the lines again.
            for await state in LyricsKt.lyrics(trackId: id) {
                if state.lines != lines {
                    lines = state.lines
                }
                if state.isSynced != synced {
                    synced = state.isSynced
                }
                if state.status != status {
                    status = state.status
                }
                if Int(state.offsetMs) != offset {
                    offset = Int(state.offsetMs)
                }
                session.lyrics = (id: id, lines: lines, synced: synced, status: status, offset: offset)
            }
        }
        .sheet(item: $sheet) { (sheet: LyricsSheet) in
            sheetContent(sheet)
                .foregroundStyle(Color.primary)
                .preferredColorScheme(systemColorScheme)
        }
    }

    @ViewBuilder
    private func sheetContent(_ sheet: LyricsSheet) -> some View {
        switch sheet {
        case .search(let track):
            let names: SongNames = TracklistsKt.songNames(track: track)
            LyricsSearchSheet(trackId: track.id, title: names.title, artist: names.artist)
        case .timing(let track, let offset):
            LyricsTimingSheet(trackId: track.id, offset: offset)
        case .edit(let track):
            LyricsEditSheet(trackId: track.id, title: track.title)
        case .share(let track, let texts, let start):
            LyricsShareSheet(lines: texts, start: start, track: track)
        }
    }

    private func present(_ make: (PlayerTrack) -> LyricsSheet) {
        guard let track: PlayerTrack = player.songOrTrack else { return }
        sheet = make(track)
    }

    /// Apple Music's round buttons, each only when the lyrics have what it shows.
    private var buttons: some View {
        HStack(spacing: 4) {
            if lines.contains(where: { (line: LyricLine) -> Bool in line.romanization != nil }) {
                LyricsCircleToggle(isOn: $showsRomanization, systemImage: "character.phonetic", label: "lyrics_romanize_chip")
            }
            // Furigana is laid out by Accompanist only.
            if synced && AppSettings.shared.isOn(BoolSetting.accompanistLyrics) && lines.contains(where: { (line: LyricLine) -> Bool in !line.furigana.isEmpty }) {
                LyricsCircleToggle(isOn: AppSettings.shared.binding(BoolSetting.lyricsFurigana), systemImage: "textformat.superscript", label: "lyrics_furigana_chip")
            }
            if lines.contains(where: { (line: LyricLine) -> Bool in line.translation != nil }) {
                LyricsCircleToggle(isOn: $showsTranslation, systemImage: "translate", label: "lyrics_translation")
            }
            if player.songOrTrack?.id != nil {
                menu
            }
        }
        .padding(.top, 4)
        .padding(.trailing, max(0, margin - 6))
    }

    /// Android's lyrics menu, as a third round button.
    private var menu: some View {
        Menu {
            Section {
                Button {
                    present { (track: PlayerTrack) -> LyricsSheet in LyricsSheet.search(track) }
                } label: {
                    Label("search_lyrics", systemImage: "magnifyingglass")
                }
                Button(action: refetch) {
                    Label("refetch", systemImage: "arrow.clockwise")
                }
                Button {
                    present { (track: PlayerTrack) -> LyricsSheet in LyricsSheet.timing(track, offset: offset) }
                } label: {
                    Text("lyrics_offset")
                    Text(verbatim: LyricsTimingSheet.label(offset))
                    Image(systemName: "timer")
                }
                .disabled(lines.isEmpty || !synced)
            }
            Section {
                Button {
                    guard let id: String = player.songOrTrack?.id else { return }
                    TranslationKt.translateLyrics(trackId: id)
                } label: {
                    Label("translate_with_ai", systemImage: "character.bubble")
                }
                .disabled(lines.isEmpty || translating?.translating == true)
            }
            Section {
                Button(action: copyAll) {
                    Label("copy", systemImage: "doc.on.doc")
                }
                .disabled(lines.isEmpty)
                Button {
                    share(from: nil)
                } label: {
                    Label("share_lyrics", systemImage: "square.and.arrow.up")
                }
                .disabled(lines.isEmpty)
                Button {
                    present { (track: PlayerTrack) -> LyricsSheet in LyricsSheet.edit(track) }
                } label: {
                    Label("edit_lyrics", systemImage: "pencil")
                }
            }
        } label: {
            Image(systemName: "ellipsis")
                .font(.system(size: 13, weight: .bold))
                .foregroundStyle(Color.white)
                .frame(width: NowPlayingMetrics.circleButton, height: NowPlayingMetrics.circleButton)
                .background {
                    Circle().fill(Color.white.opacity(0.15))
                }
                .frame(width: NowPlayingMetrics.hitTarget, height: NowPlayingMetrics.hitTarget)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("more_options"))
        .accessibilityActions {
            if !lines.isEmpty {
                Button("lyrics_read_line", action: readLine)
            }
        }
    }

    /// VoiceOver reads the lyrics only when asked: the line being sung, or all of lyrics without times.
    private func readLine() {
        let flat: [LyricLine] = LyricsView.flattened(lines)
        let text: String
        if synced {
            let index: Int = LyricsLines.activeIndex(in: flat, at: player.state.positionSeconds)
            // Before the first line or in a gap, the next line to be sung.
            text = flat[max(index, 0)...].first { (line: LyricLine) -> Bool in !line.text.isEmpty }?.text ?? ""
        } else {
            text = flat.map { (line: LyricLine) -> String in line.text }.joined(separator: "\n")
        }
        guard !text.isEmpty else { return }
        AccessibilityNotification.Announcement(text).post()
    }

    private func copyAll() {
        UIPasteboard.general.string = LyricsView.flattened(lines).map { (line: LyricLine) -> String in line.text }.joined(separator: "\n")
        NoticeCenter.shared.show(String(localized: "copied_to_clipboard"), symbol: "doc.on.doc")
    }

    /// Shares from a held line, else from the first; a background vocal starts from the line it is sung with.
    private func share(from line: LyricLine?) {
        let texts: [String] = lines.map { (line: LyricLine) -> String in line.text }
        let start: Int? = line.flatMap { (held: LyricLine) -> Int? in
            lines.firstIndex { (candidate: LyricLine) -> Bool in
                // By identity: repeated lines (a chorus) are equal as Kotlin data classes.
                candidate === held || candidate.background.contains { (vocal: LyricLine) -> Bool in vocal === held }
            }
        }
        present { (track: PlayerTrack) -> LyricsSheet in LyricsSheet.share(track, lines: texts, start: start ?? 0) }
    }

    private func retry() {
        status = LyricsStatus.loading
        attempt += 1
    }

    /// Android's translation status: while it works, and briefly once done or failed.
    @ViewBuilder
    private var translationNotice: some View {
        if let state: LyricsTranslationState = translating, state.translating || state.done || state.error != nil {
            HStack(spacing: 8) {
                if state.translating {
                    ProgressView()
                        .controlSize(.small)
                        .tint(Color.white)
                    Text("ai_translating_lyrics")
                } else if let error: String = state.error {
                    Image(systemName: "exclamationmark.triangle.fill")
                    Text(LocalizedStringKey(error))
                } else {
                    Image(systemName: "checkmark")
                    Text("ai_lyrics_translated")
                }
            }
            .font(.footnote.weight(.semibold))
            .foregroundStyle(Color.white)
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .glassEffect(.regular, in: .capsule)
            .transition(.opacity.combined(with: .scale(scale: 0.9)))
            .task(id: state.error) {
                // An error is not cleared by the helper; it goes after a while, as the success notice does.
                guard state.error != nil else { return }
                try? await Task.sleep(for: .seconds(4))
                if !Task.isCancelled {
                    translating = nil
                }
            }
            .accessibilityElement(children: .combine)
        }
    }

    /// Forgets the stored answer and looks again, also when nothing was stored to forget.
    private func refetch() {
        guard let id: String = player.songOrTrack?.id else { return }
        Task {
            try? await LyricsKt.refetchLyrics(trackId: id)
            attempt += 1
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
}

private struct LyricsRequest: Equatable {
    let track: String?
    let attempt: Int
    let shown: Bool
}

/// A round toggle in the lyrics' corner, filled while on.
private struct LyricsCircleToggle: View {
    @Binding var isOn: Bool
    let systemImage: String
    let label: LocalizedStringKey

    var body: some View {
        let session: NowPlayingSession = NowPlayingSession.shared
        Button {
            isOn.toggle()
        } label: {
            Image(systemName: systemImage)
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(isOn ? session.knockout : Color.white)
                .frame(width: NowPlayingMetrics.circleButton, height: NowPlayingMetrics.circleButton)
                .background {
                    Circle().fill(isOn ? session.tint : Color.white.opacity(0.15))
                }
                .frame(width: NowPlayingMetrics.hitTarget, height: NowPlayingMetrics.hitTarget)
                .contentShape(.rect)
        }
        .buttonStyle(NowPlayingPressStyle(halo: 0))
        .accessibilityLabel(Text(label))
        .accessibilityAddTraits(isOn ? AccessibilityTraits.isSelected : AccessibilityTraits())
    }
}

/// The panel without lines: grey lines while the lyrics load, else why there are none.
private struct LyricsStatusView: View {
    let status: LyricsStatus
    let margin: CGFloat
    let retry: () -> Void
    let search: () -> Void

    private static let widths: [CGFloat] = [250, 190, 280, 150, 230, 200]

    var body: some View {
        if status == LyricsStatus.loading {
            VStack(alignment: .leading, spacing: 26) {
                ForEach(LyricsStatusView.widths.indices, id: \.self) { (index: Int) in
                    SkeletonLine(width: LyricsStatusView.widths[index], height: 28)
                }
            }
            .foregroundStyle(Color.white)
            .padding(.horizontal, max(margin, 16))
            .padding(.top, 56)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .clipped()
            .skeleton()
        } else {
            VStack(spacing: 10) {
                Image(systemName: symbol)
                    .font(.system(size: 34))
                Text(title)
                    .font(Theme.Fonts.headline)
                if status == LyricsStatus.offline {
                    Text("lyrics_offline_desc")
                        .font(Theme.Fonts.caption)
                }
                Button(actionTitle, action: status == LyricsStatus.notFound ? search : retry)
                    .buttonStyle(.glass)
                    .padding(.top, 6)
            }
            .multilineTextAlignment(.center)
            .foregroundStyle(Color.white.opacity(0.6))
            .padding(.horizontal, margin)
        }
    }

    private var symbol: String {
        if status == LyricsStatus.offline {
            return "wifi.slash"
        }
        return status == LyricsStatus.failed ? "exclamationmark.triangle" : "quote.bubble"
    }

    private var actionTitle: LocalizedStringKey {
        status == LyricsStatus.notFound ? "search_lyrics" : "retry"
    }

    private var title: LocalizedStringKey {
        if status == LyricsStatus.offline {
            return "error_no_internet"
        }
        return status == LyricsStatus.failed ? "lyrics_load_failed" : "lyrics_not_found"
    }
}

/// The lyrics typeface: the system font at heavy weight. The system's CJK fallbacks stop short of
/// heavy, so CJK names its heaviest font per script. A line with kana uses Hiragino Sans for all of
/// its CJK, keeping kana and kanji at one weight; Hiragino is kept off Chinese-only lines so their
/// Han keeps Chinese glyph shapes.
enum LyricsFont {
    /// By size and cascade: a lyrics layout asks for the same few fonts once per line. Only used on the main thread.
    nonisolated(unsafe) private static var fonts: [String: UIFont] = [:]

    static func uiFont(size: CGFloat, text: String) -> UIFont {
        let names: [String] = cascadeNames(text)
        let key: String = "\(size)|" + names.joined(separator: ",")
        if let cached: UIFont = fonts[key] {
            return cached
        }
        // Pretendard (bundled) for Latin, Hangul and kana alike; the system's for what it lacks.
        let font: UIFont = UIFont(name: "Pretendard-ExtraBold", size: size) ?? UIFont.systemFont(ofSize: size, weight: UIFont.Weight.heavy)
        guard !names.isEmpty else {
            fonts[key] = font
            return font
        }
        let cascade: [UIFontDescriptor] = names.map { (name: String) -> UIFontDescriptor in
            UIFontDescriptor(name: name, size: size)
        }
        let descriptor: UIFontDescriptor = font.fontDescriptor.addingAttributes([UIFontDescriptor.AttributeName.cascadeList: cascade])
        let made: UIFont = UIFont(descriptor: descriptor, size: size)
        fonts[key] = made
        return made
    }

    /// Pretendard has no Han characters: Japanese ones from Hiragino, Chinese ones from PingFang, heaviest first.
    private static func cascadeNames(_ text: String) -> [String] {
        var kana: Bool = false
        var han: Bool = false
        for scalar: Unicode.Scalar in text.unicodeScalars {
            switch scalar.value {
            case 0x3040...0x30FF: kana = true
            case 0x4E00...0x9FFF, 0x3400...0x4DBF: han = true
            default: break
            }
        }
        guard han else { return [] }
        return kana ? ["HiraginoSans-W7", "HiraginoSans-W6"] : ["PingFangSC-Semibold"]
    }

    static func font(size: CGFloat, text: String) -> Font {
        Font(uiFont(size: size, text: text) as CTFont)
    }
}

/// The scrolling lines. The active line is found by watching the player's flow directly, so the list
/// is only redrawn when the line changes, not on every position tick; within the active line the
/// words are drawn once a frame from `clock`. Lines without times are plain text at full brightness,
/// under a "not synced" note: nothing is highlighted, followed or seekable.
struct LyricsLines: View {
    let lines: [LyricLine]
    var synced: Bool = true
    var margin: CGFloat = Theme.Spacing.nowPlayingMargin
    var showsTranslation: Bool = true
    var showsRomanization: Bool = true
    /// Share lyrics from a held line.
    var onShare: ((LyricLine) -> Void)?

    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.nowPlayingShown) private var shown: Bool
    @State private var active: Int
    /// True while the user scrolls by hand: lines sharpen and the view stops following playback.
    @State private var browsing: Bool = false
    @State private var clock: LyricsClock = LyricsClock()

    private static let anchor: UnitPoint = UnitPoint(x: 0.5, y: 0.22)

    /// Starts on the line playing now, so that the list opens there rather than scrolling to it a report later.
    init(
        lines: [LyricLine],
        synced: Bool = true,
        margin: CGFloat = Theme.Spacing.nowPlayingMargin,
        showsTranslation: Bool = true,
        showsRomanization: Bool = true,
        onShare: ((LyricLine) -> Void)? = nil
    ) {
        self.lines = lines
        self.synced = synced
        self.margin = margin
        self.showsTranslation = showsTranslation
        self.showsRomanization = showsRomanization
        self.onShare = onShare
        _active = State(initialValue: synced ? LyricsLines.activeIndex(in: lines, at: IosPlayer.shared.state.value.positionSeconds) : -1)
    }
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
        let running: Bool = player.isPlaying && shown
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 28 * spacing / LyricsLines.designSpacing) {
                    if !synced {
                        Text("lyrics_not_synced")
                            .font(Theme.Fonts.caption)
                            .foregroundStyle(Color.white.opacity(0.6))
                    }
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
                                romanization: showsRomanization ? line.romanization : nil,
                                translation: showsTranslation ? line.translation : nil,
                                start: line.startSeconds,
                                style: LyricsLines.style(of: line, synced: synced, wordStyle: wordStyle, glow: glow),
                                running: running,
                                clock: clock
                            )
                        }
                        .buttonStyle(.plain)
                        .contextMenu {
                            LyricsLineMenu(line: line, onShare: onShare)
                        }
                        .id(index)
                    }
                }
                .padding(.horizontal, margin)
                .padding(.top, 56)
                .padding(.bottom, 280)
            }
            .scrollIndicators(.hidden)
            .nowPlayingPanelList()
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
        // Not while Now Playing is closed: nothing on screen follows playback then.
        .task(id: shown ? lines : nil) {
            guard synced, shown else { return }
            for await state in IosPlayer.shared.state {
                clock.report(position: state.positionSeconds, running: state.isPlaying && !state.isLoading)
                let index: Int = LyricsLines.activeIndex(in: lines, at: NowPlayingSession.shared.scrubSeconds ?? state.positionSeconds)
                if index != active {
                    active = index
                }
            }
        }
        .onChange(of: NowPlayingSession.shared.scrubSeconds) { (_: Double?, scrub: Double?) in
            guard synced else { return }
            let index: Int = LyricsLines.activeIndex(in: lines, at: scrub ?? IosPlayer.shared.state.value.positionSeconds)
            if index != active {
                active = index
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
        if let scrub: Double = NowPlayingSession.shared.scrubSeconds {
            return scrub
        }
        return running ? position + min(1, max(0, date.timeIntervalSince(reported))) : position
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
    var romanization: String?
    var translation: String?
    var start: Double = 0
    var style: LyricsWordStyle?
    /// Whether playback is moving; the line is only redrawn every frame while it is.
    var running: Bool = false
    var clock: LyricsClock?

    /// The default size, which follows Dynamic Type as a large title does.
    private static let designSize: CGFloat = 38
    /// How long the whole-line glow takes to fill a line, as on Android.
    private static let lineFill: Double = 1.2

    @ScaledMetric(relativeTo: .largeTitle) private var scaledDesignSize: CGFloat = LyricsLineLabel.designSize
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency: Bool
    @Environment(\.colorSchemeContrast) private var contrast: ColorSchemeContrast

    var body: some View {
        VStack(alignment: position == "CENTER" ? HorizontalAlignment.center : (position == "RIGHT" ? HorizontalAlignment.trailing : HorizontalAlignment.leading), spacing: 4) {
            line
            if let romanization {
                caption(romanization, size: 0.62 * CGFloat(AppSettings.shared.float(FloatSetting.lyricsRomanizationScale)))
            }
            if let translation {
                caption(translation, size: 0.55 * CGFloat(AppSettings.shared.float(FloatSetting.lyricsTranslationScale)))
            }
        }
        .lineSpacing(lineSpacing)
        .multilineTextAlignment(position == "CENTER" ? TextAlignment.center : (position == "RIGHT" ? TextAlignment.trailing : TextAlignment.leading))
        .blur(radius: sharp || reduceTransparency || contrast == ColorSchemeContrast.increased ? 0 : blurRadius)
        .frame(maxWidth: .infinity, alignment: position == "CENTER" ? Alignment.center : (position == "RIGHT" ? Alignment.trailing : Alignment.leading))
        .contentShape(.rect)
        .animation(.easeInOut(duration: 0.35), value: distance)
        .animation(.easeInOut(duration: 0.25), value: sharp)
    }

    private var line: some View {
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
                    .foregroundStyle(Color.white.opacity(distance == 0 ? 1.0 : (contrast == ColorSchemeContrast.increased ? 0.6 : 0.35)))
            }
        }
    }

    /// A romanization or translation under the line, dimmed with it.
    private func caption(_ text: String, size scale: CGFloat) -> some View {
        Text(verbatim: text)
            .font(.system(size: size * scale, weight: .semibold))
            .foregroundStyle(Color.white.opacity(distance == 0 ? 0.7 : (contrast == ColorSchemeContrast.increased ? 0.55 : 0.3)))
    }

    private var content: Text {
        attributed
            .font(LyricsFont.font(size: size == LyricsLineLabel.designSize ? scaledDesignSize : size, text: text))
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
