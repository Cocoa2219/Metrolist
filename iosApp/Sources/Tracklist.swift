import Shared
import SwiftUI

/// The songs inside the playing long video. Tapping one plays from it; the list can be written by hand where
/// none was found or the one found is wrong.
struct TracklistSheet: View {
    let track: PlayerTrack

    @Environment(\.dismiss) private var dismiss: DismissAction
    @Environment(PlayerModel.self) private var player: PlayerModel
    @State private var status: TracklistStatus = TracklistStatus.loading
    @State private var writing: Bool = false

    var body: some View {
        NavigationStack {
            content
                .navigationTitle("tracklist")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button {
                            dismiss()
                        } label: {
                            Image(systemName: "xmark")
                        }
                        .accessibilityLabel(Text("close"))
                    }
                    ToolbarItem(placement: .primaryAction) {
                        Menu {
                            Button {
                                writing = true
                            } label: {
                                Label("tracklist_write", systemImage: "pencil")
                            }
                            Button {
                                TracklistsKt.detectTracklist(trackId: track.id)
                            } label: {
                                Label("tracklist_detect", systemImage: "arrow.clockwise")
                            }
                        } label: {
                            Image(systemName: "ellipsis")
                        }
                        .accessibilityLabel(Text("more_options"))
                    }
                }
                .navigationDestination(isPresented: $writing) {
                    TracklistEditor(trackId: track.id, text: player.tracklist.map { (list: Tracklist) -> String in TracklistsKt.tracklistText(tracklist: list) } ?? "")
                }
        }
        .presentationDetents([.medium, .large])
        .task {
            for await next in TracklistsKt.tracklistStatus() {
                status = next
            }
        }
    }

    @ViewBuilder
    private var content: some View {
        if let tracklist: Tracklist = player.tracklist {
            list(tracklist)
        } else if status == TracklistStatus.loading {
            ProgressView()
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if status == TracklistStatus.failed {
            ContentUnavailableView {
                Label("tracklist_load_failed", systemImage: "exclamationmark.triangle")
            } actions: {
                Button("retry") {
                    TracklistsKt.retryTracklist()
                }
                writeButton
            }
        } else {
            ContentUnavailableView {
                Label("tracklist_not_found", systemImage: "list.number")
            } description: {
                Text("tracklist_not_found_desc")
            } actions: {
                writeButton
            }
        }
    }

    private var writeButton: some View {
        Button("tracklist_write") {
            writing = true
        }
    }

    private func list(_ tracklist: Tracklist) -> some View {
        let entries: [TracklistEntry] = tracklist.entries
        return ScrollViewReader { (proxy: ScrollViewProxy) in
            List {
                Section {
                    ForEach(entries.indices, id: \.self) { (index: Int) in
                        row(entries[index], index: index)
                            .id(index)
                    }
                }
                Section {
                    Toggle(isOn: AppSettings.shared.binding(BoolSetting.skipWithinVideo)) {
                        Text("skip_within_video")
                        Text("skip_within_video_desc")
                    }
                }
            }
            .listStyle(.plain)
            .onAppear {
                if let index: Int = player.songIndex {
                    proxy.scrollTo(index, anchor: .center)
                }
            }
        }
    }

    private func row(_ entry: TracklistEntry, index: Int) -> some View {
        let playing: Bool = player.songIndex == index
        return Button {
            player.play(from: Int(entry.startSeconds))
        } label: {
            HStack(spacing: 14) {
                Group {
                    if playing {
                        Image(systemName: "waveform")
                            .foregroundStyle(Theme.accent)
                            .accessibilityHidden(true)
                    } else {
                        Text(verbatim: String(index + 1))
                            .foregroundStyle(.secondary)
                    }
                }
                .frame(width: 28, alignment: .trailing)
                Text(verbatim: entry.title)
                    .font(Theme.Fonts.rowTitle)
                    .foregroundStyle(playing ? Theme.accent : Color.primary)
                    .lineLimit(2)
                Spacer(minLength: 8)
                Text(verbatim: Theme.time(Double(entry.startSeconds)))
                    .foregroundStyle(.secondary)
            }
            .monospacedDigit()
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .disabled(player.isGuest)
        .accessibilityAddTraits(playing ? AccessibilityTraits.isSelected : AccessibilityTraits())
    }
}

/// A tracklist as text, one timed line per song.
private struct TracklistEditor: View {
    let trackId: String

    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var text: String
    @State private var invalid: Bool = false
    @State private var saving: Bool = false

    init(trackId: String, text: String) {
        self.trackId = trackId
        _text = State(initialValue: text)
    }

    var body: some View {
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
        .navigationTitle("tracklist_write")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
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

    private var hint: LocalizedStringKey {
        invalid ? "tracklist_write_invalid" : "tracklist_write_hint"
    }

    private func save() {
        saving = true
        let id: String = trackId
        let written: String = text
        Task {
            let result: KotlinBoolean? = try? await TracklistsKt.writeTracklist(trackId: id, text: written)
            saving = false
            if result?.boolValue == true {
                dismiss()
            } else {
                invalid = true
            }
        }
    }
}
