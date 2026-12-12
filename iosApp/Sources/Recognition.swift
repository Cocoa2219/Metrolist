import Shared
import SwiftUI
import UIKit

private enum RecognitionMetrics {
    static let statusHeight: CGFloat = 440
    static let orb: CGFloat = 132
    static let artwork: CGFloat = 220
    static let cardWidth: CGFloat = 420
    static let cardRadius: CGFloat = 24
}

/// Song recognition: listens through the microphone, names what is playing nearby and offers it on
/// YouTube Music. Earlier matches are listed below.
struct RecognitionView: View {
    @State private var state: RecognitionState? = nil
    @State private var history: [Item] = []
    @State private var confirmClear: Bool = false
    /// The history row whose song is being looked up.
    @State private var findingID: String? = nil

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                status
                    .frame(maxWidth: .infinity, minHeight: RecognitionMetrics.statusHeight)
                    .animation(.snappy(duration: 0.3), value: state?.phase)
                if !history.isEmpty {
                    historySection
                }
            }
        }
        .navigationTitle(Text("recognize_music"))
        .navigationBarTitleDisplayMode(.inline)
        .task {
            for await next in RecognitionKt.recognitionState() {
                state = next
            }
        }
        .task {
            for await next in RecognitionKt.recognitionHistory() {
                history = next
            }
        }
        .onDisappear {
            RecognitionKt.resetRecognition()
        }
        .confirmationDialog(
            Text("clear_recognition_history_confirm"),
            isPresented: $confirmClear,
            titleVisibility: .visible
        ) {
            Button(role: .destructive) {
                Task {
                    try? await RecognitionKt.clearRecognitionHistory()
                }
            } label: {
                Text("clear_recognition_history")
            }
        }
    }

    // MARK: States

    @ViewBuilder
    private var status: some View {
        let phase: RecognitionPhase = state?.phase ?? RecognitionPhase.ready
        if phase == RecognitionPhase.listening || phase == RecognitionPhase.processing {
            orb(active: true, caption: phase == RecognitionPhase.listening ? LocalizedStringKey("listening") : LocalizedStringKey("processing")) {
                RecognitionKt.resetRecognition()
            }
        } else if phase == RecognitionPhase.match, let state {
            match(state)
                .transition(.scale(scale: 0.9).combined(with: .opacity))
        } else if phase == RecognitionPhase.noMatch {
            ContentUnavailableView {
                Label("no_match_found", systemImage: "questionmark.circle")
            } actions: {
                retryButton
            }
        } else if phase == RecognitionPhase.error {
            ContentUnavailableView {
                Label("recognition_error", systemImage: "exclamationmark.triangle")
            } description: {
                Text(ScreenModelKt.isOnline() ? LocalizedStringKey("error_unknown") : LocalizedStringKey("error_no_internet"))
            } actions: {
                retryButton
            }
            // The recognizer's own words are for copying, not for showing.
            .contextMenu {
                if let message: String = state?.message {
                    Button {
                        UIPasteboard.general.string = message
                    } label: {
                        Label("copy", systemImage: "doc.on.doc")
                    }
                }
            }
        } else if phase == RecognitionPhase.permissionDenied {
            ContentUnavailableView {
                Label("recognition_microphone_denied", systemImage: "mic.slash")
            } actions: {
                Button("settings") {
                    if let url: URL = URL(string: UIApplication.openSettingsURLString) {
                        UIApplication.shared.open(url)
                    }
                }
                .buttonStyle(.glass)
            }
        } else {
            orb(active: false, caption: "tap_to_recognize") {
                RecognitionKt.recognize()
            }
        }
    }

    /// The big microphone: tapped it starts listening, or stops while it listens.
    private func orb(active: Bool, caption: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        VStack(spacing: 28) {
            RecognitionOrb(active: active, action: action)
            Text(caption)
                .font(Theme.Fonts.detailTitle)
                .foregroundStyle(active ? Color.primary : Color.secondary)
                .contentTransition(.opacity)
        }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityLabel(Text(caption))
        .accessibilityHint(Text(active ? LocalizedStringKey("cancel") : LocalizedStringKey("recognize_music")))
        .accessibilityAction {
            action()
        }
    }

    private var retryButton: some View {
        Button("try_again") {
            RecognitionKt.recognize()
        }
        .buttonStyle(.glassProminent)
    }

    /// What was heard, on a card: cover, title, artist and album, then what can be done with it.
    private func match(_ state: RecognitionState) -> some View {
        VStack(spacing: 20) {
            Artwork(url: state.artworkUrl, size: RecognitionMetrics.artwork, radius: Theme.Radius.topPick, shadow: true)
            VStack(spacing: 4) {
                Text(verbatim: state.title)
                    .font(Font.title2.bold())
                Text(verbatim: state.artist)
                    .font(Theme.Fonts.rowTitle)
                    .foregroundStyle(.secondary)
                if let album: String = state.album {
                    Text(verbatim: album)
                        .font(Theme.Fonts.rowSubtitle)
                        .foregroundStyle(.tertiary)
                }
            }
            .multilineTextAlignment(.center)
            .accessibilityElement(children: .combine)
            matchActions(state)
            Button("try_again") {
                RecognitionKt.recognize()
            }
            .font(Theme.Fonts.rowSubtitle)
        }
        .padding(24)
        .frame(maxWidth: RecognitionMetrics.cardWidth)
        .background(Color.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: RecognitionMetrics.cardRadius, style: .continuous))
        .padding(.horizontal, Theme.Spacing.margin)
        .padding(.vertical, 24)
    }

    /// Play, add to the library and open the album, once the song has been found on YouTube Music.
    @ViewBuilder
    private func matchActions(_ state: RecognitionState) -> some View {
        if let song: Item = state.song {
            let added: Bool = player.isInLibrary(song.id)
            HStack(spacing: Theme.Spacing.buttonGap) {
                Button {
                    ItemActions.playSong(song)
                } label: {
                    Label("play", systemImage: "play.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.glassProminent)
                if !app.sampleMode {
                    Button {
                        LibraryActionsKt.toggleSongInLibrary(item: song)
                    } label: {
                        Label(added ? LocalizedStringKey("remove_from_library") : LocalizedStringKey("add_to_library"), systemImage: added ? "checkmark" : "plus")
                    }
                    .buttonStyle(.glass)
                    .labelStyle(.iconOnly)
                }
                if let albumId: String = song.albumId {
                    Button {
                        app.open(Route.album(albumId))
                    } label: {
                        Label("open", systemImage: "square.stack")
                    }
                    .buttonStyle(.glass)
                    .labelStyle(.iconOnly)
                }
            }
            .controlSize(.large)
        } else if state.isFindingSong {
            ProgressView()
                .frame(height: 50)
        }
    }

    // MARK: History

    private var historySection: some View {
        VStack(spacing: 0) {
            HStack {
                Text("recognition_history")
                    .font(Theme.Fonts.sectionHeader)
                Spacer(minLength: 8)
                Button("clear") {
                    confirmClear = true
                }
            }
            .padding(.bottom, Theme.Spacing.headerToContent)
            ForEach(history, id: \.id) { (row: Item) in
                Button {
                    play(row)
                } label: {
                    ItemRow(item: row, showsAccessory: false)
                        .overlay(alignment: .trailing) {
                            if findingID == row.id {
                                ProgressView()
                            }
                        }
                }
                .buttonStyle(.plain)
                .disabled(findingID != nil)
                Divider().padding(.leading, Theme.Size.rowArtwork + Theme.Spacing.rowTextGap)
            }
        }
        .padding(.horizontal, Theme.Spacing.listMargin)
    }

    /// A history row holds what was heard, not a song: the song is searched for when the row is tapped.
    private func play(_ row: Item) {
        findingID = row.id
        Task {
            let song: Item? = try? await RecognitionKt.findRecognizedSong(row: row)
            findingID = nil
            if let song {
                ItemActions.playSong(song)
            }
        }
    }
}

/// A red Liquid Glass microphone; while it listens, rings pulse out of it (a still halo under Reduce Motion).
private struct RecognitionOrb: View {
    let active: Bool
    let action: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion: Bool
    @State private var pulsing: Bool = false

    private static let rings: Int = 3
    private static let period: Double = 2.4

    var body: some View {
        Button(action: action) {
            ZStack {
                if active {
                    ForEach(0..<RecognitionOrb.rings, id: \.self) { (ring: Int) in
                        Circle()
                            .fill(Color.red.opacity(0.22))
                            .scaleEffect(reduceMotion ? 1.3 : (pulsing ? 2.1 : 1))
                            .opacity(reduceMotion ? 0.6 : (pulsing ? 0 : 1))
                            .animation(
                                Animation.easeOut(duration: RecognitionOrb.period)
                                    .repeatForever(autoreverses: false)
                                    .delay(RecognitionOrb.period / Double(RecognitionOrb.rings) * Double(ring)),
                                value: pulsing
                            )
                    }
                }
                Image(systemName: "mic.fill")
                    .font(.system(size: 52, weight: .semibold))
                    .foregroundStyle(Color.white)
                    .frame(width: RecognitionMetrics.orb, height: RecognitionMetrics.orb)
                    .glassEffect(Glass.regular.tint(Color.red).interactive(), in: .circle)
                    .scaleEffect(active && !reduceMotion ? 1.06 : 1)
                    .animation(.spring(duration: 0.4), value: active)
            }
            .frame(width: RecognitionMetrics.orb, height: RecognitionMetrics.orb)
            .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityHidden(true)
        .onChange(of: active, initial: true) { (_: Bool, now: Bool) in
            pulsing = now && !reduceMotion
        }
    }
}
