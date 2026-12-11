import Shared
import SwiftUI

/// The mini player inside the tab bar's bottom accessory (compact width). The system draws the glass
/// capsule; this is its content, which drops the skip button when the tab bar is minimized.
struct MiniPlayer: View {
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.tabViewBottomAccessoryPlacement) private var placement

    var body: some View {
        HStack(spacing: 9) {
            Artwork(
                url: player.current?.artworkUrl,
                size: Theme.Size.miniPlayerArtwork,
                radius: Theme.Radius.miniPlayerArtwork
            )
            MiniPlayerLabels(titleFont: Theme.Fonts.miniPlayerTitle, subtitleFont: Theme.Fonts.miniPlayerSubtitle)
            Spacer(minLength: 0)
            PlayPauseButton(glyphSize: 17)
            if !isInline {
                Button {
                    player.next()
                } label: {
                    Image(systemName: "forward.fill")
                        .font(.system(size: 17))
                        .frame(width: 36, height: 36)
                        .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .disabled(!player.hasTrack)
            }
        }
        .padding(.leading, isInline ? 12 : 16)
        .padding(.trailing, isInline ? 8 : 10)
        .contentShape(.rect)
        .onTapGesture {
            if player.hasTrack {
                app.openNowPlaying(.artwork)
            }
        }
        .accessibilityElement(children: .contain)
    }

    private var isInline: Bool { placement == .inline }
}

/// Title and artist of the current track, or the idle text.
struct MiniPlayerLabels: View {
    let titleFont: Font
    let subtitleFont: Font

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let track: PlayerTrack = player.current {
                Text(verbatim: track.title)
                    .font(titleFont)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                if let artist: String = track.artist {
                    Text(verbatim: artist)
                        .font(subtitleFont)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            } else {
                Text("not_playing")
                    .font(titleFont)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
    }
}

/// Play / pause for the current track; a spinner while a stream is being resolved.
struct PlayPauseButton: View {
    let glyphSize: CGFloat

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        Button {
            player.togglePlayPause()
        } label: {
            ZStack {
                if player.isLoading {
                    ProgressView()
                } else {
                    Image(systemName: player.isPlaying ? "pause.fill" : "play.fill")
                        .font(.system(size: glyphSize))
                        .contentTransition(.symbolEffect(.replace))
                }
            }
            .frame(width: max(36, glyphSize * 1.6), height: max(36, glyphSize * 1.6))
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .disabled(!player.hasTrack)
    }
}

/// The wide mini player of the iPad layout: full transport on the leading side, the track in the
/// middle, and menu / lyrics / queue buttons trailing. A floating glass capsule above the content.
struct PadMiniPlayer: View {
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        HStack(spacing: 0) {
            transport
            trackButton
            trailingButtons
        }
        .padding(.leading, 15)
        .padding(.trailing, 19)
        .frame(height: Theme.Size.padMiniPlayerHeight)
        .frame(maxWidth: Theme.Size.padMiniPlayerWidth)
        .glassEffect(.regular.interactive(), in: .capsule)
    }

    private var transport: some View {
        HStack(spacing: 6) {
            modeButton(systemImage: "shuffle", isOn: player.shuffle) {
                player.toggleShuffle()
            }
            glyphButton(systemImage: "backward.fill", size: 20) {
                player.previous()
            }
            PlayPauseButton(glyphSize: 28)
            glyphButton(systemImage: "forward.fill", size: 20) {
                player.next()
            }
            modeButton(systemImage: player.repeatMode == RepeatMode.one ? "repeat.1" : "repeat", isOn: player.repeatMode != RepeatMode.off) {
                player.cycleRepeatMode()
            }
        }
        .disabled(!player.hasTrack)
    }

    private var trackButton: some View {
        Button {
            if player.hasTrack {
                app.openNowPlaying(.artwork)
            }
        } label: {
            HStack(spacing: 8) {
                Artwork(url: player.current?.artworkUrl, size: Theme.Size.padMiniPlayerArtwork, radius: 5)
                MiniPlayerLabels(titleFont: Font.subheadline.weight(.semibold), subtitleFont: Font.subheadline)
                Spacer(minLength: 0)
            }
            .padding(.leading, 14)
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }

    private var trailingButtons: some View {
        HStack(spacing: 14) {
            if let track: PlayerTrack = player.current {
                Menu {
                    ItemMenu(item: PlaybackKt.itemOf(track: track), app: app, player: player)
                } label: {
                    Image(systemName: "ellipsis")
                        .font(.system(size: 20))
                        .frame(width: 40, height: 40)
                        .contentShape(.rect)
                }
                .foregroundStyle(.primary)
            }
            glyphButton(systemImage: "quote.bubble", size: 20) {
                app.openNowPlaying(.lyrics)
            }
            glyphButton(systemImage: "list.bullet", size: 20) {
                app.openNowPlaying(.queue)
            }
        }
        .disabled(!player.hasTrack)
    }

    private func glyphButton(systemImage: String, size: CGFloat, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: size))
                .frame(width: 40, height: 40)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }

    /// Shuffle and repeat: dimmed while off.
    private func modeButton(systemImage: String, isOn: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(isOn ? Color.primary : Color.secondary.opacity(0.6))
                .frame(width: 36, height: 40)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
    }
}
