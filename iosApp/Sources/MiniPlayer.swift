import Shared
import SwiftUI
import UIKit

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
                    // The pager's neighbours carry other tracks.
                    .modifier(MiniPlayerCoverReporter(radius: Theme.Radius.miniPlayerArtwork, active: track != nil && track?.id == player.currentID, pad: false))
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
        .reportsMiniPlayerFrame(pad: false)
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
    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let track: PlayerTrack {
                Text(verbatim: player.title(of: track))
                    .font(titleFont)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                    .contentTransition(.opacity)
                    .offset(x: titleShift ?? 0)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    // Only sideways: accents and descenders may still reach past the line.
                    .mask(Rectangle().padding(.vertical, -8))
                if let target: ConnectDeviceRow = NowPlayingSession.shared.remoteDevice() {
                    // As Spotify: the device played on takes the artist's place.
                    Label(ConnectKt.playingOnText(deviceName: target.name), systemImage: NowPlayingRouteRow.remoteImage)
                        .font(subtitleFont)
                        .foregroundStyle(.tint)
                        .lineLimit(1)
                } else if let artist: String = player.subtitle(of: track) {
                    Text(verbatim: artist)
                        .font(subtitleFont)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .contentTransition(.opacity)
                        .miniPlayerSharedPart()
                }
            } else if NowPlayingSession.shared.devicesPlaying > 0 {
                ConnectDevicesPlayingButton(count: NowPlayingSession.shared.devicesPlaying, font: titleFont)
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

/// Stands in for the idle text while nothing plays here and linked devices do: opens the output list,
/// where one of them can be picked, so that its playback shows here without playing anything first.
struct ConnectDevicesPlayingButton: View {
    let count: Int
    let font: Font

    @Environment(PlayerModel.self) private var player: PlayerModel
    @State private var showPicker: Bool = false

    var body: some View {
        Button {
            showPicker = true
        } label: {
            Label(String.localizedStringWithFormat(NSLocalizedString("connect_devices_playing", comment: ""), count), systemImage: NowPlayingRouteRow.remoteImage)
                .font(font)
                .foregroundStyle(.tint)
                .lineLimit(1)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .popover(isPresented: $showPicker) {
            NowPlayingRoutePicker()
                .environment(player)
                .presentationCompactAdaptation(.popover)
                .presentationBackground(NowPlayingSession.shared.knockout.opacity(0.8))
        }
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

extension EnvironmentValues {
    /// The height of the iPad mini player laid over the page. The room the tab keeps for it does not reach a
    /// page's own bottom bars (edit mode's), which add it themselves.
    @Entry var padMiniPlayerRoom: CGFloat = 0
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
        .modifier(MiniPlayerGlass(foot: app.nowPlayingFoot))
        .queueDrop()
        // The menu button sits over the glass, not in it: a menu opened from inside the capsule
        // morphs the whole bar into the menu and the bar disappears.
        .overlay(alignment: .trailing) {
            trackMenu
                .padding(.trailing, 19 + 2 * (40 + 14))
        }
        .miniPlayerBarDrag()
        .modifier(MiniPlayerBulge(progress: app.showNowPlaying ? 1 : 0))
        .reportsMiniPlayerFrame(pad: true)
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
                    .modifier(MiniPlayerCoverReporter(radius: 5, active: track != nil && track?.id == player.currentID, pad: true))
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

    /// The whole bar's frame, which Now Playing grows out of. Outside `miniPlayerBarDrag`'s and `MiniPlayerBulge`'s
    /// offsets. `pad`: the iPad bar rather than the phone's.
    func reportsMiniPlayerFrame(pad: Bool) -> some View {
        modifier(MiniPlayerFrameReporter(pad: pad))
    }
}

private struct MiniPlayerFrameReporter: ViewModifier {
    let pad: Bool

    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.miniPlayerStandIn) private var standIn: Bool

    @ViewBuilder
    func body(content: Content) -> some View {
        if standIn {
            content
        } else {
            reporting(content)
        }
    }

    private func reporting(_ content: Content) -> some View {
        content.onGeometryChange(
            for: CGRect.self,
            of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .global) },
            action: { (frame: CGRect) in
                if pad {
                    app.padMiniPlayerFrame = frame
                } else {
                    app.phoneMiniPlayerFrame = frame
                }
            }
        )
    }
}

/// Carries the iPad bar below its place and back with a close's rebound, by as much as `NowPlayingSurface` carries
/// the card, so that the bar seems to land with the player's speed. The phone bar's capsule is the system's and
/// cannot move.
private struct MiniPlayerBulge: ViewModifier, Animatable {
    var progress: CGFloat

    @Environment(AppModel.self) private var app: AppModel

    var animatableData: CGFloat {
        get { progress }
        set { progress = newValue }
    }

    func body(content: Content) -> some View {
        // The drag's offset is read only during the rebound, so that a drag does not update the bar.
        let travel: CGFloat = progress < 0 && app.nowPlayingFlight
            ? app.padMiniPlayerFrame.minY - app.nowPlayingStage.window.minY - NowPlayingSession.shared.dragOffset
            : 0
        return content.offset(y: NowPlayingSurface.bulge(progress: progress, travel: travel))
    }
}

/// The bar's glass, which is also Now Playing's foot as it closes: as in Apple Music it reaches down to the window's
/// foot and out with the card's sides while the top lands, then springs up to the bar's place, a little past it and back.
private struct MiniPlayerGlass: ViewModifier, Animatable {
    var foot: CGFloat

    @Environment(AppModel.self) private var app: AppModel

    var animatableData: CGFloat {
        get { foot }
        set { foot = newValue }
    }

    func body(content: Content) -> some View {
        let height: CGFloat = Theme.Size.padMiniPlayerHeight
        let bar: CGRect = app.padMiniPlayerFrame
        let window: CGRect = app.nowPlayingStage.window
        let reaches: Bool = app.nowPlayingFlight && !bar.isEmpty && !window.isEmpty
        // The spring's rebound (a foot under 0) lifts the bottom a few points above its place.
        let down: CGFloat = reaches ? max(foot * (window.maxY - bar.maxY), -6) : 0
        // As `NowPlayingSurface.card` holds the sides, 6 % of their way out.
        let out: CGFloat = reaches ? 0.06 * max(foot, 0) : 0
        return content.background(alignment: .top) {
            Color.clear
                .frame(height: max(height + down, height / 2))
                .glassEffect(.regular.interactive(), in: RoundedRectangle(cornerRadius: height / 2, style: .continuous))
                .padding(.leading, -out * max(bar.minX - window.minX, 0))
                .padding(.trailing, -out * max(window.maxX - bar.maxX, 0))
        }
    }
}

/// The current track's cover in the bar: where Now Playing's moving cover starts and lands, with the picture it
/// shows until Now Playing's own has loaded. Hidden while that flies.
private struct MiniPlayerCoverReporter: ViewModifier {
    let radius: CGFloat
    let active: Bool
    /// The iPad bar's cover rather than the phone's; only the bar of the layout on screen lends its picture.
    let pad: Bool

    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.miniPlayerStandIn) private var standIn: Bool

    func body(content: Content) -> some View {
        let current: Bool = active && pad == app.padLayout && !standIn
        return content
            .environment(\.morphAnchor, current ? NowPlayingSession.shared.miniPicture : nil)
            // The stand-in only exists while the cover flies, which takes its place.
            .opacity(standIn || (current && app.nowPlayingFlight) ? 0 : 1)
            .animation(nil, value: app.nowPlayingFlight)
            .onGeometryChange(
                for: CGRect.self,
                of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .global) },
                action: { (frame: CGRect) in
                    // Not while the cover flies: the iPad bar's rebound moves it, and the flying cover adds that itself.
                    guard active, !app.nowPlayingFlight else { return }
                    if pad {
                        NowPlayingSession.shared.padMiniCover = NowPlayingCoverSlot(frame: frame, radius: radius)
                    } else {
                        NowPlayingSession.shared.phoneMiniCover = NowPlayingCoverSlot(frame: frame, radius: radius)
                    }
                }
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
    @State private var pager: TrackPager = TrackPager()
    /// The axis the running drag started on.
    @State private var horizontal: Bool?

    var body: some View {
        let offset: CGFloat = pager.offset
        let neighbour: PlayerTrack? = offset > 0 ? player.previousTrack : (offset < 0 ? player.nextTrack : nil)
        // The neighbour shares the artwork and artist (the same album): those stay put and only the title slides.
        let titleOnly: Bool = neighbour.map { (track: PlayerTrack) -> Bool in
            MiniPlayerPager.sharesLook(player.current, track)
        } ?? false
        let side: CGFloat = offset > 0 ? -pager.width : pager.width
        ZStack {
            // Not keyed by the track: the artwork and each label change on their own, only when they differ.
            row(player.current)
                .environment(\.miniPlayerTitleShift, titleOnly ? offset : nil)
            if let neighbour {
                row(neighbour)
                    .offset(x: titleOnly ? 0 : side)
                    .environment(\.miniPlayerTitleShift, titleOnly ? offset + side : nil)
                    .environment(\.miniPlayerSharedHidden, titleOnly)
            }
        }
        .offset(x: titleOnly ? 0 : offset)
        // A change that is not a swipe (the skip button, the track ending) cross-fades; after a
        // swipe the neighbour is already in place, so nothing may animate.
        .animation(pager.committing ? nil : Animation.snappy(duration: 0.3), value: player.currentID)
        .frame(maxHeight: .infinity)
        .clipped()
        .contentShape(.rect)
        .onGeometryChange(
            for: CGFloat.self,
            of: { (proxy: GeometryProxy) -> CGFloat in proxy.size.width },
            action: { (new: CGFloat) in pager.width = new }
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
            pager.release()
        }
        .onChange(of: player.currentID) {
            pager.settle()
        }
        .onChange(of: offset != 0 || pager.committing) { (_: Bool, now: Bool) in
            app.miniPlayerSliding = now
        }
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
                        player.skipToNext()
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
                let translation: CGSize = value.translation
                let isHorizontal: Bool = horizontal ?? (abs(translation.width) > abs(translation.height))
                horizontal = isHorizontal
                if isHorizontal {
                    pager.changed(translation.width, player: player)
                }
            }
            .onEnded { (value: DragGesture.Value) in
                if horizontal == true {
                    pager.ended(value, player: player)
                }
            }
    }

    static func sharesLook(_ a: PlayerTrack?, _ b: PlayerTrack) -> Bool {
        guard let a, let artwork: String = a.artworkUrl else { return false }
        return artwork == b.artworkUrl && a.artist == b.artist
    }
}

/// A sideways swipe between the current track and its neighbours, shared by the mini player's pager and Now
/// Playing's cover: `offset` follows the finger, and letting go past a third of `width` (or a flick) settles on the
/// neighbour and skips to it. The views slide their labels by `offset` and call `settle` when the track changes.
@MainActor
@Observable
final class TrackPager {
    var offset: CGFloat = 0
    /// True from the moment a swipe settles on a neighbour until the player reports the new track.
    private(set) var committing: Bool = false
    /// How far a neighbour sits beside the current track.
    var width: CGFloat = 0
    @ObservationIgnored private var timeout: Task<Void, Never>?

    func changed(_ x: CGFloat, player: PlayerModel) {
        guard player.hasTrack, !committing else { return }
        let neighbour: PlayerTrack? = player.isGuest ? nil : (x < 0 ? player.nextTrack : player.previousTrack)
        // Rubber band where the queue ends, and for a Listen Together guest, who may not skip.
        offset = neighbour != nil ? x : x / 4
    }

    func ended(_ value: DragGesture.Value, player: PlayerModel) {
        guard player.hasTrack, !player.isGuest, !committing, width > 0 else { return }
        let x: CGFloat = value.translation.width
        let predicted: CGFloat = value.predictedEndTranslation.width
        let far: Bool = abs(x) > width / 3
        let flicked: Bool = abs(predicted) > width * 2 / 3 && predicted * x > 0
        guard far || flicked else { return }
        let forward: Bool = x < 0
        guard (forward ? player.nextTrack : player.previousTrack) != nil else { return }
        committing = true
        UIImpactFeedbackGenerator(style: .light).impactOccurred()
        withAnimation(.snappy(duration: 0.25)) {
            offset = forward ? -width : width
        } completion: {
            guard self.committing else { return }
            if forward {
                // The neighbour is a track: not `next()`, which may stay inside a video.
                player.skipToNext()
            } else {
                // Not `previous()`, which restarts the track once it is a few seconds in.
                player.skipToPrevious()
            }
        }
        // The track may not change (repeat one, a failed skip): do not stay on the neighbour.
        timeout?.cancel()
        timeout = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(1500))
            if !Task.isCancelled {
                self?.settle()
            }
        }
    }

    /// Back to rest after a drag that did not skip, or one the system cancelled.
    func release() {
        guard !committing, offset != 0 else { return }
        withAnimation(.snappy(duration: 0.3)) {
            offset = 0
        }
    }

    /// The skip has landed: the neighbour's labels are now the current track's, in the same place.
    func settle() {
        guard committing else { return }
        timeout?.cancel()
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
    /// The copy of the phone bar that Now Playing's close draws over the system's capsule: it reports nothing.
    @Entry var miniPlayerStandIn: Bool = false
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
