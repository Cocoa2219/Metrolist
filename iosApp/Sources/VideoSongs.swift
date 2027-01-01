import Shared
import SwiftUI

/// The songs of the playing long video as text, a timed line each: written where none were found, or put right.
struct VideoSongsSheet: View {
    @Environment(\.dismiss) private var dismiss: DismissAction
    /// Kept as opened while the video plays on into other songs.
    @State private var track: PlayerTrack
    @State private var text: String
    @State private var invalid: Bool = false
    @State private var saving: Bool = false

    init(track: PlayerTrack) {
        _track = State(initialValue: track)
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
            .navigationTitle(Text(title))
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

    private var title: LocalizedStringKey {
        track.isInVideo ? "video_edit_songs" : "video_split"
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
