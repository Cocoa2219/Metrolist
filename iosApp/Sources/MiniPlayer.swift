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
            MiniPlayerPager { (track: PlayerTrack?) in
                HStack(spacing: 9) {
                    Artwork(
                        url: track?.artworkUrl,
                        size: Theme.Size.miniPlayerArtwork,
                        radius: Theme.Radius.miniPlayerArtwork,
                        video: player.hasVideoFrame(track)
                    )
                    .id(track?.artworkUrl)
                    .transition(.opacity)
                    .miniPlayerSharedPart()
                    .morphAnchor(
                        MorphID.nowPlaying,
                        role: MorphRole.mini,
                        style: MorphStyle(radius: Theme.Radius.miniPlayerArtwork),
                        // The pager's neighbours carry other tracks.
                        active: track != nil && track?.id == player.currentID
                    )
                    MiniPlayerLabels(track: track, titleFont: Theme.Fonts.miniPlayerTitle, subtitleFont: Theme.Fonts.miniPlayerSubtitle)
                    Spacer(minLength: 0)
                }
            }
            if !isInline {
                ListenTogetherBadge()
                    .foregroundStyle(.secondary)
            }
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
                .disabled(!player.hasTrack || player.isGuest)
                .accessibilityLabel(Text("next"))
            }
        }
        .padding(.leading, isInline ? 12 : 16)
        .padding(.trailing, isInline ? 8 : 10)
        .queueDrop()
        .miniPlayerBarDrag()
        .reportsMiniPlayerFrame()
        .accessibilityElement(children: .contain)
    }

    private var isInline: Bool { placement == .inline }
}

/// Title and artist of the current track, or the idle text.
struct MiniPlayerLabels: View {
    let track: PlayerTrack?
    let titleFont: Font
    let subtitleFont: Font

    @Environment(\.miniPlayerTitleShift) private var titleShift: CGFloat?

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let track: PlayerTrack {
                Text(verbatim: track.title)
                    .font(titleFont)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .contentTransition(.opacity)
                    .offset(x: titleShift ?? 0)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    // Only sideways: accents and descenders may still reach past the line.
                    .mask(Rectangle().padding(.vertical, -8))
                if let artist: String = track.artist {
                    Text(verbatim: artist)
                        .font(subtitleFont)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .contentTransition(.opacity)
                        .miniPlayerSharedPart()
                }
            } else {
                Text("not_playing")
                    .font(titleFont)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
    }
}

/// Play / pause for the current track; a spinner while a stream is being resolved. A Listen Together
/// guest mutes and unmutes instead, as on Android.
struct PlayPauseButton: View {
    let glyphSize: CGFloat

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        Button {
            player.togglePlayPause()
        } label: {
            ZStack {
                if player.isLoading && !player.isGuest {
                    ProgressView()
                } else {
                    Image(systemName: PlayPauseButton.symbol(player))
                        .font(.system(size: glyphSize))
                        .contentTransition(.symbolEffect(.replace))
                }
            }
            .frame(width: max(36, glyphSize * 1.6), height: max(36, glyphSize * 1.6))
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .disabled(!player.hasTrack)
        .accessibilityLabel(Text(PlayPauseButton.label(player)))
    }

    static func symbol(_ player: PlayerModel) -> String {
        if player.isGuest {
            return player.isMuted ? "speaker.slash.fill" : "speaker.wave.2.fill"
        }
        return player.isPlaying ? "pause.fill" : "play.fill"
    }

    static func label(_ player: PlayerModel) -> LocalizedStringKey {
        if player.isGuest {
            return player.isMuted ? "unmute" : "mute"
        }
        return player.isPlaying ? "pause" : "play"
    }
}

/// While in a Listen Together room: a people glyph with the number of people in it.
struct ListenTogetherBadge: View {
    var body: some View {
        if let count: Int = ListenTogetherModel.shared.listenerCount {
            HStack(spacing: 3) {
                Image(systemName: "person.2.fill")
                Text(verbatim: String(count))
                    .monospacedDigit()
            }
            .font(.caption.weight(.semibold))
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(Text("connected_users"))
            .accessibilityValue(Text(verbatim: String(count)))
        }
    }
}

/// The notice and the iPad mini player, laid over the whole tab view so that the sidebar laid over the
/// page (Mid) neither covers the bar nor takes its taps; the bar moves beside the sidebar while it is shown.
struct PadMiniPlayerOverlay: View {
    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        VStack(spacing: 10) {
            Spacer(minLength: 0)
            NoticeBanner()
            PadMiniPlayer()
                .padding(.horizontal, Theme.Spacing.padMargin)
                .padding(.bottom, 14)
        }
        .padding(.leading, app.sidebarShown ? app.sidebarTrailing : 0)
        .animation(.snappy(duration: 0.3), value: app.sidebarShown)
        // Pinned near the bottom edge of the window, over the home indicator's margin as in Apple
        // Music: the keyboard covers it instead of lifting it.
        .ignoresSafeArea(.all, edges: .bottom)
    }
}

/// The wide mini player of the iPad layout: full transport on the leading side, the track in the
/// middle, and menu / lyrics / queue buttons trailing. A floating glass capsule above the content.
struct PadMiniPlayer: View {
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(AppModel.self) private var app: AppModel
    /// Beside the Mid sidebar there is no room for shuffle and repeat.
    @State private var narrow: Bool = false

    var body: some View {
        HStack(spacing: 0) {
            transport
            track
            ListenTogetherBadge()
                .foregroundStyle(.secondary)
                .padding(.horizontal, 8)
            trailingButtons
        }
        .padding(.leading, 15)
        .padding(.trailing, 19)
        .frame(height: Theme.Size.padMiniPlayerHeight)
        .frame(maxWidth: Theme.Size.padMiniPlayerWidth)
        .onGeometryChange(
            for: Bool.self,
            of: { (proxy: GeometryProxy) -> Bool in proxy.size.width < 560 },
            action: { (now: Bool) in narrow = now }
        )
        .glassEffect(.regular.interactive(), in: .capsule)
        .queueDrop()
        // The menu button sits over the glass, not in it: a menu opened from inside the capsule
        // morphs the whole bar into the menu and the bar disappears.
        .overlay(alignment: .trailing) {
            trackMenu
                .padding(.trailing, 19 + 2 * (40 + 14))
        }
        .miniPlayerBarDrag()
        .reportsMiniPlayerFrame()
    }

    private var transport: some View {
        HStack(spacing: 6) {
            if !narrow {
                modeButton(systemImage: "shuffle", isOn: player.shuffle) {
                    player.toggleShuffle()
                }
                .disabled(player.isGuest)
                .accessibilityLabel(Text("shuffle"))
            }
            glyphButton(systemImage: "backward.fill", size: 20) {
                player.previous()
            }
            .disabled(player.isGuest)
            .accessibilityLabel(Text("previous"))
            PlayPauseButton(glyphSize: 28)
            glyphButton(systemImage: "forward.fill", size: 20) {
                player.next()
            }
            .disabled(player.isGuest)
            .accessibilityLabel(Text("next"))
            if !narrow {
                modeButton(systemImage: player.repeatMode == RepeatMode.one ? "repeat.1" : "repeat", isOn: player.repeatMode != RepeatMode.off) {
                    player.cycleRepeatMode()
                }
                .disabled(player.isGuest)
                .accessibilityLabel(Text("repeat"))
                .accessibilityValue(Text(NowPlayingTransport.repeatValue(player.repeatMode)))
            }
        }
        .disabled(!player.hasTrack)
    }

    private var track: some View {
        MiniPlayerPager { (track: PlayerTrack?) in
            HStack(spacing: 8) {
                Artwork(url: track?.artworkUrl, size: Theme.Size.padMiniPlayerArtwork, radius: 5, video: player.hasVideoFrame(track))
                    .id(track?.artworkUrl)
                    .transition(.opacity)
                    .miniPlayerSharedPart()
                    .morphAnchor(
                        MorphID.nowPlaying,
                        role: MorphRole.mini,
                        style: MorphStyle(radius: 5),
                        active: track != nil && track?.id == player.currentID
                    )
                MiniPlayerLabels(track: track, titleFont: Font.subheadline.weight(.semibold), subtitleFont: Font.subheadline)
                Spacer(minLength: 0)
            }
            .padding(.leading, 14)
        }
    }

    private var trailingButtons: some View {
        HStack(spacing: 14) {
            if player.hasTrack {
                // Room for `trackMenu`.
                Color.clear.frame(width: 40, height: 40)
            }
            glyphButton(systemImage: "quote.bubble", size: 20) {
                app.openNowPlaying(.lyrics)
            }
            .accessibilityLabel(Text("lyrics"))
            glyphButton(systemImage: "list.bullet", size: 20) {
                app.openNowPlaying(.queue)
            }
            .accessibilityLabel(Text("queue"))
        }
        .disabled(!player.hasTrack)
    }

    @ViewBuilder
    private var trackMenu: some View {
        if let track: PlayerTrack = player.current {
            Menu {
                MiniPlayerTrackMenu(track: track, app: app, player: player)
            } label: {
                Image(systemName: "ellipsis")
                    .font(.system(size: 20))
                    .frame(width: 40, height: 40)
                    .contentShape(.rect)
            }
            .foregroundStyle(.primary)
            .accessibilityLabel(Text("more_options"))
            // Never while Now Playing is open: its ellipsis presents the same timer.
            .popover(isPresented: Binding<Bool>(
                get: { NowPlayingSession.shared.showSleepTimer && !app.showNowPlaying },
                set: { (shown: Bool) in
                    if !shown {
                        NowPlayingSession.shared.showSleepTimer = false
                    }
                }
            )) {
                NowPlayingSleepSheet()
                    .frame(minWidth: 320, minHeight: 440)
                    .presentationCompactAdaptation(.popover)
            }
        }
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
        .accessibilityAddTraits(isOn ? AccessibilityTraits.isSelected : AccessibilityTraits())
    }
}

extension View {
    /// Applied to the whole bar, so the drag can start anywhere on it: a swipe up opens Now Playing,
    /// a short swipe down stops playback, and the bar follows the downward drag and fades.
    func miniPlayerBarDrag() -> some View {
        modifier(MiniPlayerBarDrag())
    }

    /// The whole bar's frame, which Now Playing grows out of. Outside `miniPlayerBarDrag`'s offset.
    func reportsMiniPlayerFrame() -> some View {
        modifier(MiniPlayerFrameReporter())
    }
}

private struct MiniPlayerFrameReporter: ViewModifier {
    @Environment(AppModel.self) private var app: AppModel

    func body(content: Content) -> some View {
        content.onGeometryChange(
            for: CGRect.self,
            of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .global) },
            action: { (frame: CGRect) in app.miniPlayerFrame = frame }
        )
    }
}

private struct MiniPlayerBarDrag: ViewModifier {
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(AppModel.self) private var app: AppModel
    // A cancelled drag (the system takes the touch) resets by itself.
    @GestureState(resetTransaction: Transaction(animation: Animation.snappy(duration: 0.3)))
    private var pull: CGFloat = 0

    func body(content: Content) -> some View {
        content
            .contentShape(.rect)
            .offset(y: pull)
            // Gone while the long-press card is up: only the card shows.
            .opacity(app.miniPlayerLifted ? 0 : 1 - min(0.5, Double(pull) / 80))
            .simultaneousGesture(drag)
    }

    private var drag: some Gesture {
        DragGesture(minimumDistance: 10)
            .updating($pull) { (value: DragGesture.Value, pull: inout CGFloat, _: inout Transaction) in
                let translation: CGSize = value.translation
                if player.hasTrack && abs(translation.height) > abs(translation.width) {
                    pull = max(0, translation.height) * 0.6
                }
            }
            .onEnded { (value: DragGesture.Value) in
                let translation: CGSize = value.translation
                guard player.hasTrack, abs(translation.height) > abs(translation.width) else { return }
                if translation.height < -24 {
                    app.openNowPlaying()
                } else if translation.height > 20 || value.predictedEndTranslation.height > 80 {
                    // The bar sits at the screen edge, so there is little room to drag: a short
                    // pull or a flick is enough.
                    player.stop()
                }
            }
    }
}

/// The mini player's track area (artwork and labels) as a pager: the previous and next tracks sit
/// beside the current one and follow the finger, and letting go past a third (or a flick) settles
/// on the neighbour and skips to it. A tap opens Now Playing; a long press lifts the track's menu.
struct MiniPlayerPager<Row: View>: View {
    @ViewBuilder let row: (PlayerTrack?) -> Row

    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(AppModel.self) private var app: AppModel
    @GestureState private var dragging: Bool = false
    @State private var offset: CGFloat = 0
    /// The axis the running drag started on.
    @State private var horizontal: Bool?
    /// True from the moment a swipe settles on a neighbour until the player reports the new track.
    @State private var committing: Bool = false
    @State private var width: CGFloat = 0
    @State private var skips: Int = 0

    var body: some View {
        let neighbour: PlayerTrack? = offset > 0 ? player.previousTrack : (offset < 0 ? player.nextTrack : nil)
        // The neighbour shares the artwork and artist (the same album): those stay put and only the title slides.
        let titleOnly: Bool = neighbour.map { (track: PlayerTrack) -> Bool in
            MiniPlayerPager.sharesLook(player.current, track)
        } ?? false
        let side: CGFloat = offset > 0 ? -width : width
        ZStack {
            // Not keyed by the track: the artwork and each label change on their own, only when they differ.
            row(player.current)
                .environment(\.miniPlayerTitleShift, titleOnly ? offset : nil)
            if let neighbour {
                row(neighbour)
                    .offset(x: titleOnly ? 0 : side)
                    .environment(\.miniPlayerTitleShift, titleOnly ? offset + side : nil)
                    .environment(\.miniPlayerSharedHidden, titleOnly)
                    .environment(\.morphDisabled, true)
            }
        }
        .offset(x: titleOnly ? 0 : offset)
        // A change that is not a swipe (the skip button, the track ending) cross-fades; after a
        // swipe the neighbour is already in place, so nothing may animate.
        .animation(committing ? nil : Animation.snappy(duration: 0.3), value: player.currentID)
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
                app.openNowPlaying()
            }
        }
        .simultaneousGesture(drag)
        .onChange(of: dragging) { (_: Bool, now: Bool) in
            guard !now else { return }
            horizontal = nil
            if !committing && offset != 0 {
                withAnimation(.snappy(duration: 0.3)) {
                    offset = 0
                }
            }
        }
        .onChange(of: player.currentID) {
            settle()
        }
        .onChange(of: offset != 0 || committing) { (_: Bool, now: Bool) in
            app.miniPlayerSliding = now
            if now {
                // A cover in flight is drawn above the bar and would follow the artwork out of its clip.
                app.morph.finishNow()
            }
        }
        // The track may not change (repeat one, a failed skip): do not stay on the neighbour.
        .task(id: committing) {
            guard committing else { return }
            try? await Task.sleep(for: .milliseconds(1200))
            if !Task.isCancelled {
                settle()
            }
        }
        .sensoryFeedback(.impact(weight: .light), trigger: skips)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityAction {
            if player.hasTrack {
                app.openNowPlaying()
            }
        }
        // The swipes to the neighbouring tracks.
        .accessibilityActions {
            if player.hasTrack && !player.isGuest {
                if player.nextTrack != nil {
                    Button("next") {
                        player.next()
                    }
                }
                if player.previousTrack != nil {
                    Button("previous") {
                        player.skipToPrevious()
                    }
                }
            }
        }
        .contextMenu {
            if let track: PlayerTrack = player.current {
                MiniPlayerTrackMenu(track: track, app: app, player: player)
            }
        } preview: {
            MiniPlayerPreview(track: player.current, video: player.currentHasVideoFrame)
                .onAppear {
                    app.miniPlayerLifted = true
                }
                .onDisappear {
                    app.miniPlayerLifted = false
                }
        }
    }

    private var drag: some Gesture {
        DragGesture(minimumDistance: 12)
            .updating($dragging) { (_: DragGesture.Value, dragging: inout Bool, _: inout Transaction) in
                dragging = true
            }
            .onChanged { (value: DragGesture.Value) in
                guard player.hasTrack, !committing else { return }
                let translation: CGSize = value.translation
                let isHorizontal: Bool = horizontal ?? (abs(translation.width) > abs(translation.height))
                horizontal = isHorizontal
                guard isHorizontal else { return }
                let neighbour: PlayerTrack? = player.isGuest ? nil : (translation.width < 0 ? player.nextTrack : player.previousTrack)
                // Rubber band where the queue ends, and for a Listen Together guest, who may not skip.
                offset = neighbour != nil ? translation.width : translation.width / 4
            }
            .onEnded { (value: DragGesture.Value) in
                ended(value)
            }
    }

    private func ended(_ value: DragGesture.Value) {
        guard player.hasTrack, !player.isGuest, !committing, horizontal == true, width > 0 else { return }
        let x: CGFloat = value.translation.width
        let predicted: CGFloat = value.predictedEndTranslation.width
        let far: Bool = abs(x) > width / 3
        let flicked: Bool = abs(predicted) > width * 2 / 3 && predicted * x > 0
        guard far || flicked else { return }
        let forward: Bool = x < 0
        guard (forward ? player.nextTrack : player.previousTrack) != nil else { return }
        committing = true
        skips += 1
        withAnimation(.snappy(duration: 0.25)) {
            offset = forward ? -width : width
        } completion: {
            guard committing else { return }
            if forward {
                player.next()
            } else {
                player.skipToPrevious()
            }
        }
    }

    static func sharesLook(_ a: PlayerTrack?, _ b: PlayerTrack) -> Bool {
        guard let a, let artwork: String = a.artworkUrl else { return false }
        return artwork == b.artworkUrl && a.artist == b.artist
    }

    private func settle() {
        guard committing else { return }
        var transaction: Transaction = Transaction()
        transaction.disablesAnimations = true
        withTransaction(transaction) {
            offset = 0
            committing = false
        }
    }
}

/// The card a long press on the mini player lifts: artwork, title, artist and album.
private struct MiniPlayerPreview: View {
    let track: PlayerTrack?
    let video: Bool

    var body: some View {
        HStack(spacing: 14) {
            Artwork(url: track?.artworkUrl, size: video ? 72 : 92, radius: 8, video: video)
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

/// The playing song's menu in the mini player: the song menu without the queue entries, plus the sleep timer.
private struct MiniPlayerTrackMenu: View {
    let track: PlayerTrack
    let app: AppModel
    let player: PlayerModel

    var body: some View {
        ItemMenu(item: PlaybackKt.itemOf(track: track), app: app, player: player, showsAddToQueue: false, showsPlayNext: false)
        Section {
            Button {
                NowPlayingSession.shared.showSleepTimer = true
            } label: {
                Text("sleep_timer")
                if let remaining: String = NowPlayingSleepSheet.remainingShort() {
                    Text(verbatim: remaining)
                }
                Image(systemName: NowPlayingSession.shared.isSleepTimerActive ? "moon.zzz.fill" : "moon.zzz")
            }
        }
    }
}

extension EnvironmentValues {
    /// Set while the mini player pages to a track with the same artwork and artist: how far its title slides.
    @Entry var miniPlayerTitleShift: CGFloat? = nil
    /// The paged-in neighbour's artwork and artist, drawn by the current track's row instead.
    @Entry var miniPlayerSharedHidden: Bool = false
}

private struct MiniPlayerSharedPart: ViewModifier {
    @Environment(\.miniPlayerSharedHidden) private var hidden: Bool

    func body(content: Content) -> some View {
        content.opacity(hidden ? 0 : 1)
    }
}

extension View {
    /// The artwork or artist line, which a same-album neighbour leaves to the current row.
    func miniPlayerSharedPart() -> some View {
        modifier(MiniPlayerSharedPart())
    }
}
