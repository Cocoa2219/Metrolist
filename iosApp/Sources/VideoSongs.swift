import Shared
import SwiftUI

/// The songs of a long video as text, a timed line each: written where none were found, or put right.
struct VideoSongsSheet: View {
    @Environment(\.dismiss) private var dismiss: DismissAction
    /// The video.
    private let track: PlayerTrack
    @State private var text: String
    @State private var invalid: Bool = false
    @State private var saving: Bool = false

    init(track: PlayerTrack) {
        self.track = track
        _text = State(initialValue: TracklistsKt.songsText(track: track))
    }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 8) {
                Text(hint)
                    .font(Theme.Fonts.footnote)
                    .foregroundStyle(invalid ? Color.red : Color.secondary)
                    .padding(.horizontal, 16)
                TextEditor(text: $text)
                    .autocorrectionDisabled()
                    .padding(.horizontal, 12)
            }
            .padding(.top, 8)
            .navigationTitle("video_edit_songs")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(role: .close) {
                        dismiss()
                    }
                }
                ToolbarItem(placement: .primaryAction) {
                    Button {
                        TracklistsKt.detectSongs(track: track)
                        dismiss()
                    } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                    .accessibilityLabel(Text("video_detect_songs"))
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("save", role: .confirm) {
                        save()
                    }
                    .disabled(saving)
                }
            }
            .onChange(of: text) {
                invalid = false
            }
        }
        .presentationDetents([.medium, .large])
    }

    private var hint: LocalizedStringKey {
        invalid ? "video_songs_invalid" : "video_songs_hint"
    }

    private func save() {
        saving = true
        let track: PlayerTrack = track
        let written: String = text
        Task {
            let result: KotlinBoolean? = try? await TracklistsKt.writeSongs(track: track, text: written)
            saving = false
            if result?.boolValue == true {
                dismiss()
            } else {
                invalid = true
            }
        }
    }
}

/// Asks whether a long video is split into the songs that were found in it.
struct SplitOfferSheet: View {
    let offer: SplitOffer

    @State private var remember: Bool = false

    var body: some View {
        VStack(spacing: 16) {
            VStack(spacing: 6) {
                Text("split_offer_title")
                    .font(Theme.Fonts.headline)
                Text(verbatim: String(format: String(localized: "split_offer_message"), offer.title, String(offer.songs)))
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .lineLimit(4)
            }
            .multilineTextAlignment(.center)
            Toggle(isOn: $remember) {
                Text("split_offer_remember")
                Text("split_offer_remember_desc")
            }
            VStack(spacing: 10) {
                Button {
                    answer(true)
                } label: {
                    Text("video_split")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.glassProminent)
                Button {
                    answer(false)
                } label: {
                    Text("split_offer_keep")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.glass)
            }
            .controlSize(.large)
        }
        .padding(24)
        .presentationDetents([.height(360), .large])
        .presentationDragIndicator(.visible)
    }

    private func answer(_ split: Bool) {
        TracklistsKt.answerSplit(offer: offer, split: split, remember: remember)
    }
}
