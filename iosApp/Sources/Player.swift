import Shared
import SwiftUI

@MainActor
@Observable
final class PlayerModel {
    private(set) var state: PlayerState = IosPlayer.shared.state.value

    init() {
        Task { [weak self] in
            for await state in IosPlayer.shared.state {
                self?.state = state
            }
        }
    }
}

extension Item {
    /// Plays this song within the songs shown around it.
    /// The Android app continues with a radio queue instead; that arrives with the shared queue logic.
    func play(among siblings: [Item]) {
        let songs = siblings.filter { $0.kind == ItemKind.song }
        let list = songs.isEmpty ? [self] : songs
        let index = list.firstIndex { $0.id == id } ?? 0
        let tracks = list.map { PlayerTrack(id: $0.id, title: $0.title, artist: $0.subtitle, artworkUrl: $0.thumbnail) }
        IosPlayer.shared.play(tracks: tracks, startIndex: Int32(index))
    }
}

struct MiniPlayer: View {
    @Environment(PlayerModel.self) private var model
    @State private var showNowPlaying = false

    var body: some View {
        let state = model.state
        HStack(spacing: 12) {
            Artwork(url: state.current?.artworkUrl, size: 30)
            VStack(alignment: .leading, spacing: 0) {
                Text(state.current?.title ?? "Metrolist").font(.subheadline.weight(.medium)).lineLimit(1)
                if let artist = state.current?.artist {
                    Text(artist).font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
            }
            Spacer(minLength: 0)
            if state.isLoading {
                ProgressView()
            } else {
                Button {
                    IosPlayer.shared.togglePlayPause()
                } label: {
                    Image(systemName: state.isPlaying ? "pause.fill" : "play.fill")
                }
            }
            Button {
                IosPlayer.shared.next()
            } label: {
                Image(systemName: "forward.fill")
            }
        }
        .padding(.horizontal)
        .disabled(state.current == nil)
        .contentShape(.rect)
        .onTapGesture {
            showNowPlaying = state.current != nil
        }
        .sheet(isPresented: $showNowPlaying) {
            NowPlayingView()
        }
    }
}

struct NowPlayingView: View {
    @Environment(PlayerModel.self) private var model
    @State private var scrubbing: Double?

    var body: some View {
        let state = model.state
        VStack(spacing: 24) {
            Artwork(url: state.current?.artworkUrl, size: 300)
            VStack(spacing: 4) {
                Text(state.current?.title ?? "").font(.title3.bold()).lineLimit(2).multilineTextAlignment(.center)
                Text(state.current?.artist ?? "").foregroundStyle(.secondary).lineLimit(1)
            }
            VStack(spacing: 4) {
                Slider(
                    value: Binding(get: { scrubbing ?? state.positionSeconds }, set: { scrubbing = $0 }),
                    in: 0...max(state.durationSeconds, 1)
                ) { editing in
                    if !editing, let target = scrubbing {
                        IosPlayer.shared.seek(seconds: target)
                        scrubbing = nil
                    }
                }
                HStack {
                    Text(time(scrubbing ?? state.positionSeconds))
                    Spacer()
                    Text(time(state.durationSeconds))
                }
                .font(.caption.monospacedDigit())
                .foregroundStyle(.secondary)
            }
            HStack(spacing: 44) {
                Button {
                    IosPlayer.shared.previous()
                } label: {
                    Image(systemName: "backward.fill")
                }
                Button {
                    IosPlayer.shared.togglePlayPause()
                } label: {
                    Image(systemName: state.isPlaying ? "pause.circle.fill" : "play.circle.fill").font(.system(size: 64))
                }
                Button {
                    IosPlayer.shared.next()
                } label: {
                    Image(systemName: "forward.fill")
                }
            }
            .font(.title)
            .buttonStyle(.plain)
            if let error = state.error {
                Text(error).font(.footnote).foregroundStyle(.red).multilineTextAlignment(.center)
            }
        }
        .padding(24)
        .presentationDragIndicator(.visible)
    }

    private func time(_ seconds: Double) -> String {
        Duration.seconds(seconds).formatted(.time(pattern: .minuteSecond))
    }
}
