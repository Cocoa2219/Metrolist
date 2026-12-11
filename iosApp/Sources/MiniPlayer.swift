import Shared
import SwiftUI

/// The mini player inside the tab bar's bottom accessory (compact width). The system draws the glass
/// capsule; this is its content, which drops the skip button when the tab bar is minimized.
struct MiniPlayer: View {
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.tabViewBottomAccessoryPlacement) private var placement
    @State private var pull: CGFloat = 0

    var body: some View {
        HStack(spacing: 9) {
            HStack(spacing: 9) {
                Artwork(
                    url: player.current?.artworkUrl,
                    size: Theme.Size.miniPlayerArtwork,
                    radius: Theme.Radius.miniPlayerArtwork
                )
                MiniPlayerLabels(titleFont: Theme.Fonts.miniPlayerTitle, subtitleFont: Theme.Fonts.miniPlayerSubtitle)
                Spacer(minLength: 0)
            }
            .miniPlayerGestures(pull: $pull)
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
        .miniPlayerPull(pull)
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
    @State private var pull: CGFloat = 0

    var body: some View {
        GlassEffectContainer {
            HStack(spacing: 0) {
                transport
                track
                trailingButtons
            }
            .padding(.leading, 15)
            .padding(.trailing, 19)
            .frame(height: Theme.Size.padMiniPlayerHeight)
            .frame(maxWidth: Theme.Size.padMiniPlayerWidth)
            // The material keeps the bar legible over any content, and on screen should the system
            // drop the glass layer.
            .background(.regularMaterial, in: .capsule)
            .glassEffect(.regular.interactive(), in: .capsule)
        }
        .miniPlayerPull(pull)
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

    private var track: some View {
        HStack(spacing: 8) {
            Artwork(url: player.current?.artworkUrl, size: Theme.Size.padMiniPlayerArtwork, radius: 5)
            MiniPlayerLabels(titleFont: Font.subheadline.weight(.semibold), subtitleFont: Font.subheadline)
            Spacer(minLength: 0)
        }
        .padding(.leading, 14)
        .miniPlayerGestures(pull: $pull)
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

extension View {
    /// The mini player's track area (artwork and labels): tap or swipe up opens Now Playing, swipe
    /// down stops playback, swipe left / right skips, and a long press lifts the track with its menu.
    /// `pull` reports how far the bar is being dragged down.
    func miniPlayerGestures(pull: Binding<CGFloat>) -> some View {
        modifier(MiniPlayerGestures(pull: pull))
    }

    /// Applied to the whole bar: it follows a downward drag a little and fades.
    func miniPlayerPull(_ pull: CGFloat) -> some View {
        offset(y: pull)
            .opacity(1 - min(0.5, Double(pull) / 120))
            .animation(.snappy(duration: 0.3), value: pull == 0)
    }
}

/// The live translation of a drag on the mini player, locked to the axis it started on.
private struct MiniPlayerDrag: Equatable {
    var horizontal: Bool?
    var x: CGFloat = 0
    var y: CGFloat = 0
}

private struct MiniPlayerGestures: ViewModifier {
    @Binding var pull: CGFloat

    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(AppModel.self) private var app: AppModel
    // A cancelled drag (the system takes the touch) resets by itself.
    @GestureState(resetTransaction: Transaction(animation: Animation.snappy(duration: 0.3)))
    private var drag: MiniPlayerDrag = MiniPlayerDrag()
    /// The axis of the drag that began at `dragStart`, for when it ends.
    @State private var dragStart: CGPoint?
    @State private var dragHorizontal: Bool = false
    @State private var width: CGFloat = 0
    /// The direction the next track change slides in.
    @State private var forward: Bool = true
    @State private var skips: Int = 0

    func body(content: Content) -> some View {
        ZStack {
            content
                .id(player.currentID)
                .transition(slide)
        }
        .offset(x: drag.x)
        .animation(.snappy(duration: 0.3), value: player.currentID)
        .frame(maxHeight: .infinity)
        .clipped()
        .contentShape(.rect)
        .onGeometryChange(
            for: CGFloat.self,
            of: { (proxy: GeometryProxy) -> CGFloat in proxy.size.width },
            action: { (new: CGFloat) in width = new }
        )
        .onTapGesture {
            if player.hasTrack {
                app.openNowPlaying(.artwork)
            }
        }
        .simultaneousGesture(dragGesture)
        .onChange(of: drag.y) { (_: CGFloat, y: CGFloat) in
            pull = y
        }
        // A change that is not a swipe right (the skip button, the track ending) slides forward.
        .task(id: player.currentID) {
            try? await Task.sleep(for: .milliseconds(400))
            if !Task.isCancelled {
                forward = true
            }
        }
        .sensoryFeedback(.impact(weight: .light), trigger: skips)
        .accessibilityAddTraits(.isButton)
        .contextMenu {
            if let track: PlayerTrack = player.current {
                ItemMenu(item: PlaybackKt.itemOf(track: track), app: app, player: player)
            }
        } preview: {
            MiniPlayerPreview(track: player.current)
        }
    }

    private var slide: AnyTransition {
        AnyTransition.asymmetric(
            insertion: AnyTransition.move(edge: forward ? Edge.trailing : Edge.leading).combined(with: AnyTransition.opacity),
            removal: AnyTransition.move(edge: forward ? Edge.leading : Edge.trailing).combined(with: AnyTransition.opacity)
        )
    }

    private var dragGesture: some Gesture {
        DragGesture(minimumDistance: 12)
            .updating($drag) { (value: DragGesture.Value, drag: inout MiniPlayerDrag, _: inout Transaction) in
                follow(value.translation, drag: &drag)
            }
            .onChanged { (value: DragGesture.Value) in
                if dragStart != value.startLocation {
                    dragStart = value.startLocation
                    dragHorizontal = abs(value.translation.width) > abs(value.translation.height)
                }
            }
            .onEnded { (value: DragGesture.Value) in
                ended(value)
            }
    }

    private func follow(_ translation: CGSize, drag: inout MiniPlayerDrag) {
        guard player.hasTrack else { return }
        let horizontal: Bool = drag.horizontal ?? (abs(translation.width) > abs(translation.height))
        drag.horizontal = horizontal
        if horizontal {
            let canSkip: Bool = translation.width < 0 ? player.hasNext : player.hasPrevious
            // Rubber band where the queue ends.
            drag.x = canSkip ? translation.width : translation.width / 4
        } else {
            drag.y = max(0, translation.height) / 2
        }
    }

    private func ended(_ value: DragGesture.Value) {
        let translation: CGSize = value.translation
        let predicted: CGSize = value.predictedEndTranslation
        // `dragStart` is missing only if no change was reported before the end.
        let horizontal: Bool = dragStart == value.startLocation
            ? dragHorizontal
            : abs(translation.width) > abs(translation.height)
        dragStart = nil
        guard player.hasTrack else { return }
        if horizontal {
            let far: Bool = abs(translation.width) > width / 3
            let flicked: Bool = abs(predicted.width) > width * 2 / 3 && predicted.width * translation.width > 0
            guard far || flicked else { return }
            if translation.width < 0 && player.hasNext {
                forward = true
                skips += 1
                player.next()
            } else if translation.width > 0 && player.hasPrevious {
                forward = false
                skips += 1
                player.skipToPrevious()
            }
        } else if translation.height < -24 {
            app.openNowPlaying(.artwork)
        } else if translation.height > 40 || (translation.height > 12 && predicted.height > 160) {
            player.stop()
        }
    }
}

/// The card a long press on the mini player lifts: artwork, title, artist and album.
private struct MiniPlayerPreview: View {
    let track: PlayerTrack?

    var body: some View {
        HStack(spacing: 14) {
            Artwork(url: track?.artworkUrl, size: 92, radius: 8)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: track?.title ?? "")
                    .font(Font.headline)
                    .lineLimit(2)
                if let artist: String = track?.artist {
                    Text(verbatim: artist)
                        .font(Font.subheadline)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                if let album: String = track?.album {
                    Text(verbatim: album)
                        .font(Font.subheadline)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(12)
        .frame(width: 320)
    }
}
