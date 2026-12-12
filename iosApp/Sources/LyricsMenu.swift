import Shared
import SwiftUI
import UIKit

/// The sheets of the lyrics menu (Android's LyricsMenu), each holding the track it was opened for,
/// so that a track change behind it does not change what it writes to.
enum LyricsSheet: Identifiable {
    case search(PlayerTrack)
    /// With the offset in ms when opened.
    case timing(PlayerTrack, offset: Int)
    case edit(PlayerTrack)
    /// The lines' texts, shared from index `start`.
    case share(PlayerTrack, lines: [String], start: Int)

    var id: String {
        switch self {
        case .search(let track): "search" + track.id
        case .timing(let track, _): "timing" + track.id
        case .edit(let track): "edit" + track.id
        case .share(let track, _, let start): "share\(start)" + track.id
        }
    }
}

/// What holding a line offers: Copy line, and Share lyrics from it.
struct LyricsLineMenu: View {
    let line: LyricLine
    let onShare: ((LyricLine) -> Void)?

    var body: some View {
        Button {
            UIPasteboard.general.string = line.text
            NoticeCenter.shared.show(String(localized: "copied_to_clipboard"), symbol: "doc.on.doc")
        } label: {
            Label("copy_line", systemImage: "doc.on.doc")
        }
        if let onShare {
            Button {
                onShare(line)
            } label: {
                Label("share_lyrics", systemImage: "square.and.arrow.up")
            }
        }
    }
}

// MARK: - Search

/// Android's lyrics search: title, artists and an optional ISRC, then every enabled provider's results.
/// The chosen result becomes the song's lyrics.
struct LyricsSearchSheet: View {
    let trackId: String

    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var title: String
    @State private var artist: String
    @State private var isrc: String = ""
    /// Bumped by Search; 0 before the first search.
    @State private var request: Int = 0
    @State private var results: [LyricsSearchResult] = []
    @State private var loading: Bool = false
    @State private var expanded: Int?

    init(trackId: String, title: String, artist: String) {
        self.trackId = trackId
        _title = State(initialValue: title)
        _artist = State(initialValue: artist)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("song_title", text: $title)
                    TextField("song_artists", text: $artist)
                    TextField("lyrics_search_isrc", text: $isrc)
                        .textInputAutocapitalization(.characters)
                        .autocorrectionDisabled()
                } footer: {
                    Text(isrcFooter)
                        .foregroundStyle(isrcInvalid ? Color.red : Color.secondary)
                }
                if request > 0 {
                    resultsSection
                }
            }
            .navigationTitle("search_lyrics")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(role: .close) {
                        dismiss()
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("search", role: .confirm) {
                        request += 1
                    }
                    .disabled(isrcInvalid || title.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .task(id: request) {
                guard request > 0 else { return }
                results = []
                expanded = nil
                loading = true
                for await state in LyricsKt.searchLyrics(trackId: trackId, title: title, artist: artist, isrc: isrc) {
                    results = state.results
                    loading = state.isLoading
                }
            }
        }
        .presentationDragIndicator(.visible)
    }

    private var isrcInvalid: Bool {
        !isrc.trimmingCharacters(in: .whitespaces).isEmpty && !LyricsKt.isValidIsrc(isrc: isrc)
    }

    private var isrcFooter: LocalizedStringKey {
        isrcInvalid ? "lyrics_search_isrc_invalid" : "lyrics_search_isrc_hint"
    }

    @ViewBuilder
    private var resultsSection: some View {
        Section {
            ForEach(results.indices, id: \.self) { (index: Int) in
                row(results[index], index: index)
            }
            if loading {
                ProgressView()
                    .frame(maxWidth: .infinity)
            } else if results.isEmpty {
                Text("lyrics_not_found")
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity)
            }
        }
    }

    private func row(_ result: LyricsSearchResult, index: Int) -> some View {
        HStack(alignment: .top, spacing: 8) {
            Button {
                choose(result)
            } label: {
                VStack(alignment: .leading, spacing: 4) {
                    Text(verbatim: result.preview)
                        .lineLimit(expanded == index ? nil : 2)
                        .foregroundStyle(.primary)
                    HStack(spacing: 8) {
                        Text(verbatim: result.provider)
                        Label(LyricsSearchSheet.syncTitle(result.sync), systemImage: LyricsSearchSheet.syncSymbol(result.sync))
                    }
                    .font(Theme.Fonts.caption)
                    .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            Button {
                expanded = expanded == index ? nil : index
            } label: {
                Image(systemName: expanded == index ? "chevron.up" : "chevron.down")
            }
            .buttonStyle(.borderless)
        }
    }

    private func choose(_ result: LyricsSearchResult) {
        let id: String = trackId
        Task {
            try? await LyricsKt.saveLyrics(trackId: id, lyrics: result.lyrics, provider: result.provider)
        }
        dismiss()
    }

    private static func syncTitle(_ sync: LyricsSync) -> LocalizedStringKey {
        if sync == LyricsSync.word {
            return "lyrics_sync_word"
        }
        return sync == LyricsSync.line ? "lyrics_sync_line" : "lyrics_sync_none"
    }

    private static func syncSymbol(_ sync: LyricsSync) -> String {
        if sync == LyricsSync.word {
            return "music.mic"
        }
        return sync == LyricsSync.line ? "text.alignleft" : "note.text"
    }
}

// MARK: - Timing

/// The song's lyrics offset in 0.1 s steps, saved as Android's per-song lyricsOffset. The lyrics behind
/// the sheet follow each step.
struct LyricsTimingSheet: View {
    let trackId: String

    @State private var offset: Int
    /// Steps are written one after another, so that the last one is what stays stored.
    @State private var write: Task<Void, Never>?

    private static let step: Int = 100
    /// Android's limit, in ms.
    private static let limit: Int = 15_000

    init(trackId: String, offset: Int) {
        self.trackId = trackId
        _offset = State(initialValue: offset)
    }

    var body: some View {
        VStack(spacing: 16) {
            Text("lyrics_offset")
                .font(Theme.Fonts.headline)
            VStack(spacing: 2) {
                Text(verbatim: LyricsTimingSheet.label(offset))
                    .font(.system(size: 34, weight: .bold).monospacedDigit())
                Text(direction)
                    .font(Theme.Fonts.caption)
                    .foregroundStyle(.secondary)
            }
            HStack(spacing: 12) {
                Button {
                    change(to: offset - LyricsTimingSheet.step)
                } label: {
                    Image(systemName: "minus")
                        .frame(width: 44, height: 32)
                }
                .accessibilityLabel(Text("lyrics_offset_later"))
                Button("reset") {
                    change(to: 0)
                }
                .disabled(offset == 0)
                Button {
                    change(to: offset + LyricsTimingSheet.step)
                } label: {
                    Image(systemName: "plus")
                        .frame(width: 44, height: 32)
                }
                .accessibilityLabel(Text("lyrics_offset_earlier"))
            }
            .buttonStyle(.glass)
        }
        .padding(24)
        .presentationDetents([.height(240)])
        .presentationDragIndicator(.visible)
    }

    private var direction: LocalizedStringKey {
        if offset > 0 {
            return "lyrics_offset_earlier"
        }
        return offset < 0 ? "lyrics_offset_later" : "lyrics_offset_in_sync"
    }

    /// Seconds with a sign: "+0.3 s" shows the lyrics earlier.
    static func label(_ offset: Int) -> String {
        let seconds: String = String(format: "%.1f s", Double(abs(offset)) / 1000)
        if offset == 0 {
            return seconds
        }
        return (offset > 0 ? "+" : "−") + seconds
    }

    private func change(to value: Int) {
        let next: Int = min(LyricsTimingSheet.limit, max(-LyricsTimingSheet.limit, value))
        guard next != offset else { return }
        offset = next
        let previous: Task<Void, Never>? = write
        let id: String = trackId
        write = Task {
            await previous?.value
            try? await LyricsKt.setLyricsOffset(trackId: id, offsetMs: Int32(next))
        }
    }
}

// MARK: - Edit

/// Android's lyrics editor: the stored lyrics as text (TTML as LRC), saved over them.
struct LyricsEditSheet: View {
    let trackId: String
    let title: String

    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var text: String = ""
    @State private var original: String = ""
    @State private var loaded: Bool = false
    @State private var saving: Bool = false

    var body: some View {
        NavigationStack {
            TextEditor(text: $text)
                .font(.system(.body, design: .monospaced))
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .padding(.horizontal, 12)
                .disabled(!loaded)
                .navigationTitle(Text(verbatim: title))
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(role: .close) {
                            dismiss()
                        }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("save", role: .confirm) {
                            save()
                        }
                        .disabled(!loaded || saving)
                    }
                }
        }
        .task {
            do {
                let stored: String = try await LyricsKt.editableLyrics(trackId: trackId)
                text = stored
                original = stored
                loaded = true
            } catch {
                dismiss()
            }
        }
    }

    private func save() {
        // Saving unchanged word-synced lyrics would replace them with their LRC form.
        guard text != original else {
            dismiss()
            return
        }
        saving = true
        let id: String = trackId
        let lyrics: String = text
        Task {
            try? await LyricsKt.saveLyrics(trackId: id, lyrics: lyrics, provider: nil)
            dismiss()
        }
    }
}

// MARK: - Share

/// Up to five lines, starting from the chosen one, shared as a card with the cover and title.
struct LyricsShareSheet: View {
    let lines: [String]
    let start: Int
    let track: PlayerTrack

    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var selected: Set<Int>
    @State private var cover: UIImage?

    /// Android's limit.
    private static let maxLines: Int = 5

    init(lines: [String], start: Int, track: PlayerTrack) {
        self.lines = lines
        self.start = min(max(0, start), max(0, lines.count - 1))
        self.track = track
        _selected = State(initialValue: lines.isEmpty ? [] : [min(max(0, start), lines.count - 1)])
    }

    var body: some View {
        let image: Image? = rendered
        NavigationStack {
            ScrollViewReader { proxy in
                List {
                    if let image {
                        Section {
                            image
                                .resizable()
                                .scaledToFit()
                                .frame(maxWidth: .infinity, maxHeight: 340)
                                .listRowBackground(Color.clear)
                        }
                    }
                    Section {
                        ForEach(lines.indices, id: \.self) { (index: Int) in
                            lineRow(index)
                                .id(index)
                        }
                    } footer: {
                        if selected.count >= LyricsShareSheet.maxLines {
                            Text("max_selection_limit")
                        }
                    }
                }
                .onAppear {
                    proxy.scrollTo(start, anchor: .center)
                }
            }
            .navigationTitle("share_lyrics")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(role: .close) {
                        dismiss()
                    }
                }
                if let image {
                    ToolbarItem(placement: .confirmationAction) {
                        ShareLink(item: image, preview: SharePreview(track.title, image: image)) {
                            Label("share", systemImage: "square.and.arrow.up")
                        }
                    }
                }
            }
        }
        .task {
            cover = await LyricsShareSheet.loadCover(track.artworkUrl)
        }
    }

    private func lineRow(_ index: Int) -> some View {
        let isSelected: Bool = selected.contains(index)
        return Button {
            if isSelected {
                // One line always stays chosen, as on Android.
                if selected.count > 1 {
                    selected.remove(index)
                }
            } else if selected.count < LyricsShareSheet.maxLines {
                selected.insert(index)
            }
        } label: {
            HStack {
                Text(verbatim: lines[index])
                    .foregroundStyle(.primary)
                Spacer(minLength: 8)
                if isSelected {
                    Image(systemName: "checkmark")
                        .foregroundStyle(.tint)
                }
            }
        }
        .disabled(!isSelected && selected.count >= LyricsShareSheet.maxLines)
    }

    /// The card as an image, drawn from plain values: ImageRenderer loads no remote images.
    private var rendered: Image? {
        let chosen: [String] = selected.sorted().map { (index: Int) -> String in lines[index] }
        guard !chosen.isEmpty else { return nil }
        let renderer: ImageRenderer<LyricsShareCard> = ImageRenderer(
            content: LyricsShareCard(lines: chosen, title: track.title, artist: track.artist ?? "", cover: cover)
        )
        renderer.scale = 3
        guard let image: UIImage = renderer.uiImage else { return nil }
        return Image(uiImage: image)
    }

    private static func loadCover(_ url: String?) async -> UIImage? {
        guard let sized: String = BrowseKt.artworkUrl(url: url, pixels: 300),
              let address: URL = URL(string: sized),
              let response: (Data, URLResponse) = try? await URLSession.shared.data(from: address) else { return nil }
        return UIImage(data: response.0)
    }
}

/// The shared card: cover and title over the chosen lines, on the blurred cover.
struct LyricsShareCard: View {
    let lines: [String]
    let title: String
    let artist: String
    let cover: UIImage?

    var body: some View {
        VStack(alignment: .leading, spacing: 20) {
            HStack(spacing: 12) {
                artwork
                    .frame(width: 52, height: 52)
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: title)
                        .font(.system(size: 17, weight: .bold))
                        .lineLimit(1)
                    if !artist.isEmpty {
                        Text(verbatim: artist)
                            .font(.system(size: 15))
                            .opacity(0.7)
                            .lineLimit(1)
                    }
                }
            }
            VStack(alignment: .leading, spacing: 10) {
                ForEach(lines.indices, id: \.self) { (index: Int) in
                    Text(verbatim: lines[index])
                        .font(LyricsFont.font(size: 24, text: lines[index]))
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            Text(verbatim: "Metrolist")
                .font(.system(size: 13, weight: .semibold))
                .opacity(0.6)
        }
        .foregroundStyle(Color.white)
        .padding(24)
        .frame(width: 360, alignment: .leading)
        .background {
            ZStack {
                Color(white: 0.12)
                if let cover {
                    Image(uiImage: cover)
                        .resizable()
                        .aspectRatio(contentMode: .fill)
                        .blur(radius: 40)
                        .opacity(0.8)
                }
                Color.black.opacity(0.35)
            }
        }
        .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
    }

    @ViewBuilder
    private var artwork: some View {
        if let cover {
            Image(uiImage: cover)
                .resizable()
                .aspectRatio(contentMode: .fill)
        } else {
            Rectangle()
                .fill(Color.white.opacity(0.15))
        }
    }
}
