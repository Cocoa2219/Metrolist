import Shared
import SwiftUI
import UIKit

private enum RecognitionMetrics {
    static let statusHeight: CGFloat = 380
    static let artwork: CGFloat = 180
}

/// Song recognition: listens through the microphone, names what is playing nearby and offers it on
/// YouTube Music. Earlier matches are listed below.
struct RecognitionView: View {
    @State private var state: RecognitionState? = nil
    @State private var history: [Item] = []
    @State private var confirmClear: Bool = false
    /// The history row whose song is being looked up.
    @State private var findingID: String? = nil

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                status
                    .frame(maxWidth: .infinity, minHeight: RecognitionMetrics.statusHeight)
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
        if let state {
            if state.phase == RecognitionPhase.listening {
                listening
            } else if state.phase == RecognitionPhase.processing {
                VStack(spacing: 16) {
                    ProgressView()
                    Text("processing")
                        .font(Theme.Fonts.rowTitle)
                        .foregroundStyle(.secondary)
                }
            } else if state.phase == RecognitionPhase.match {
                match(state)
            } else if state.phase == RecognitionPhase.noMatch {
                ContentUnavailableView {
                    Label("no_match_found", systemImage: "questionmark.circle")
                } actions: {
                    retryButton
                }
            } else if state.phase == RecognitionPhase.error {
                ContentUnavailableView {
                    Label("recognition_error", systemImage: "exclamationmark.triangle")
                } description: {
                    if let message: String = state.message {
                        Text(verbatim: message)
                    }
                } actions: {
                    retryButton
                }
            } else if state.phase == RecognitionPhase.permissionDenied {
                ContentUnavailableView {
                    Label("recognition_microphone_denied", systemImage: "mic.slash")
                } actions: {
                    Button("settings") {
                        if let url: URL = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                }
            } else {
                ready
            }
        } else {
            ProgressView()
        }
    }

    private var ready: some View {
        ContentUnavailableView {
            Label("tap_to_recognize", systemImage: "mic")
        } actions: {
            Button {
                RecognitionKt.recognize()
            } label: {
                Label("recognize_music", systemImage: "mic.fill")
            }
            .buttonStyle(.borderedProminent)
        }
    }

    private var listening: some View {
        ContentUnavailableView {
            Label {
                Text("listening")
            } icon: {
                Image(systemName: "waveform")
                    .symbolEffect(.variableColor.iterative)
            }
        } actions: {
            Button("cancel") {
                RecognitionKt.resetRecognition()
            }
        }
    }

    private var retryButton: some View {
        Button("try_again") {
            RecognitionKt.recognize()
        }
    }

    private func match(_ state: RecognitionState) -> some View {
        VStack(spacing: 16) {
            Artwork(url: state.artworkUrl, size: RecognitionMetrics.artwork, shadow: true)
            VStack(spacing: 4) {
                Text(verbatim: state.title)
                    .font(Theme.Fonts.detailTitle)
                Text(verbatim: state.artist)
                    .font(Theme.Fonts.rowTitle)
                    .foregroundStyle(.secondary)
                if let album: String = state.album {
                    Text(verbatim: album)
                        .font(Theme.Fonts.rowSubtitle)
                        .foregroundStyle(.secondary)
                }
            }
            .multilineTextAlignment(.center)
            .padding(.horizontal, Theme.Spacing.margin)
            if let song: Item = state.song {
                Button {
                    ItemActions.playSong(song)
                } label: {
                    Label("play_on_app", systemImage: "play.fill")
                }
                .buttonStyle(.borderedProminent)
            } else if state.isFindingSong {
                ProgressView()
            }
            retryButton
        }
        .padding(.vertical, 24)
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
