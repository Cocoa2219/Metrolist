import AVFoundation
import AVKit
import MediaPlayer
import Shared
import SwiftUI
import UIKit

// Now Playing: the full-screen cover opened from the mini player. Always white content on an
// artwork-coloured surface. Four arrangements: stacked (iPhone portrait; narrow or portrait iPad
// windows), iPhone landscape (artwork left, controls right) and wide iPad windows (a player column
// plus a pane).

enum NowPlayingMetrics {
    static let phoneMargin: CGFloat = Theme.Spacing.nowPlayingMargin
    static let padMargin: CGFloat = 50
    /// The title / scrubber / transport column of the wide layout, wider than the artwork.
    static let padColumn: CGFloat = 566
    /// With a pane open the column takes this share of the window, so the pane starts just right of centre.
    static let padSplitFraction: CGFloat = 0.42
    static let padSplitGap: CGFloat = 70
    static let padMinimumSplitWidth: CGFloat = 900
    static let artworkMargin: CGFloat = 20
    static let pausedScale: CGFloat = 0.774
    static let phoneGrabber: CGFloat = 54
    static let padGrabber: CGFloat = 79
    static let toggle: CGFloat = 41
    static let circleButton: CGFloat = 28
    static let hitTarget: CGFloat = 40
    static let barHitHeight: CGFloat = 28
    static let barDragHeight: CGFloat = 12
    static let transportHeight: CGFloat = 56
    static let phoneTransportPitch: CGFloat = 97
    static let padTransportPitch: CGFloat = 103
    static let landscapeTransportPitch: CGFloat = 122
    static let phoneBottomPitch: CGFloat = 110
    static let landscapeBottomPitch: CGFloat = 130
    static let routePickerWidth: CGFloat = 301
    static let routeRowHeight: CGFloat = 48
    /// The picker's width less its padding.
    static let routeRowWidth: CGFloat = routePickerWidth - 28
    static let routeThumbnail: CGFloat = 50
    static let detailsArtwork: CGFloat = 200
    static let coverPixels: Int = 1200
    /// The thumbnail over lyrics and the queue: 60 pt at up to 3x.
    static let thumbnailPixels: Int = 180

    @MainActor static var isPad: Bool {
        UIDevice.current.userInterfaceIdiom == .pad
    }

    /// The player's corners while it is dragged or between the mini player and full screen: about the display's own.
    @MainActor static var cardRadius: CGFloat {
        isPad ? 24 : 55
    }

    /// Elapsed / remaining labels: 12 pt on iPhone, 11 pt on iPad.
    @MainActor static var timeFont: Font {
        isPad ? Theme.Fonts.time : Font.caption.weight(.medium).monospacedDigit()
    }
}

enum NowPlayingLayoutKind {
    case phonePortrait
    case phoneLandscape
    case padPortrait
    case padLandscape
}

/// UI state of the player that outlives one presentation of the cover: the volume and the Connect
/// devices, the sleep timer, the artwork palette, the Dynamic background and the sheets opened from the
/// track menu.
@MainActor
@Observable
final class NowPlayingSession {
    static let shared: NowPlayingSession = NowPlayingSession()

    static let sleepMinuteChoices: [Int] = [5, 10, 15, 30, 45, 60]

    var palette: ArtworkPalette?
    /// The Dynamic background's last texture, keyed by cover and blur, and its warp clock, so that
    /// reopening the player shows them at once and the pattern carries on (Android keeps both too).
    @ObservationIgnored var dynamicBackgroundTexture: (key: String, image: CGImage)?
    let dynamicBackgroundClock: DynamicBackgroundClock = DynamicBackgroundClock()
    /// The system volume, 0...1. The player's own level stays at full.
    private(set) var volume: Double = 1
    /// The other Metrolist devices Connect knows, linked or just nearby.
    private(set) var devices: [ConnectDeviceRow] = []
    /// A Connect link waiting for its code to be compared.
    var linkPrompt: ConnectLinkPrompt?
    var linkFailure: String?
    /// How far a drag to close has moved the player down; read only by `NowPlayingHost`.
    var dragOffset: CGFloat = 0
    /// Over lyrics the controls fade after a while without a touch, as in Apple Music; a touch or a scroll brings them back.
    var controlsHidden: Bool = false
    /// Where the scrubber is held or was let go, until the player gets there; the lyrics follow it.
    var scrubSeconds: Double?
    /// Counts touches and scrolls, each of which restarts the wait before the controls fade.
    private(set) var inputs: Int = 0

    func wake() {
        inputs += 1
        if controlsHidden {
            withAnimation(.smooth(duration: 0.35)) { controlsHidden = false }
        }
    }

    /// A drag to close is under way, or the lyrics / queue panel is changing: the Dynamic background holds still.
    var dragging: Bool = false
    var panelChanging: Bool = false
    /// The lyrics or queue list is scrolled to its top, so a drag down there closes rather than scrolls.
    @ObservationIgnored var panelAtTop: Bool = true
    /// Where the lyrics or queue list is on screen.
    @ObservationIgnored var panelListFrame: CGRect = CGRect.zero
    /// The mini players' covers (global; phone and iPad apart, as `AppModel.miniPlayerFrame`) and Now Playing's
    /// (in `NowPlayingSurface.space`), which the moving cover travels between; and the pictures they last loaded.
    @ObservationIgnored var phoneMiniCover: NowPlayingCoverSlot = NowPlayingCoverSlot()
    @ObservationIgnored var padMiniCover: NowPlayingCoverSlot = NowPlayingCoverSlot()
    @ObservationIgnored var bigCover: NowPlayingCoverSlot = NowPlayingCoverSlot()
    @ObservationIgnored let miniPicture: MorphAnchor = MorphAnchor.keeper()
    @ObservationIgnored let coverPicture: MorphAnchor = MorphAnchor.keeper()

    func miniCover(pad: Bool) -> NowPlayingCoverSlot {
        pad ? padMiniCover : phoneMiniCover
    }

    /// The sideways swipe on the big cover; it slides the title as the mini player's pager does.
    let pager: TrackPager = TrackPager()
    /// The last lyrics shown, so that reopening the panel on the same track shows them at once.
    @ObservationIgnored var lyrics: (id: String, lines: [LyricLine], synced: Bool, status: LyricsStatus, offset: Int)?
    var showSleepTimer: Bool = false
    var showDetails: Bool = false
    var showSpeed: Bool = false
    var showComments: Bool = false
    var showVersions: Bool = false
    var showTracklist: Bool = false

    /// The local audio route: this device, headphones, a Bluetooth or AirPlay speaker.
    private(set) var outputName: String = NowPlayingRouteRow.thisDeviceName
    private(set) var outputImage: String = NowPlayingRouteRow.thisDeviceImage

    private(set) var sleepDeadline: Date?
    private(set) var sleepMinutes: Int?
    private(set) var sleepsAtEndOfSong: Bool = false

    /// The system volume views on screen (Now Playing's bar, the output picker); any one sets the volume.
    @ObservationIgnored let volumeViews: NSHashTable<MPVolumeView> = NSHashTable<MPVolumeView>.weakObjects()
    @ObservationIgnored weak var routePicker: AVRoutePickerView?
    @ObservationIgnored private var volumeObservation: NSKeyValueObservation?
    /// The route picker had no control to send the tap to, so its own glyph has to take touches.
    private(set) var routeListUnreachable: Bool = false

    /// The synced group this device is in, and how far ahead it plays there.
    private(set) var ownGroupId: String?
    private(set) var ownSyncOffsetMs: Int32 = 0

    /// The linked device the app plays on: Now Playing shows and controls it, and the volume is its own.
    func remoteDevice() -> ConnectDeviceRow? {
        devices.first { (device: ConnectDeviceRow) -> Bool in device.isTarget }
    }

    /// Linked devices playing right now, offered by the mini player while nothing plays here.
    var devicesPlaying: Int {
        devices.filter { (device: ConnectDeviceRow) -> Bool in device.linked && device.online && device.isPlaying }.count
    }

    /// Sets the system volume, or the volume of `remote` when a Connect device plays.
    func setVolume(_ value: Double, remote: ConnectDeviceRow?) {
        if let remote: ConnectDeviceRow = remote {
            ConnectKt.setRemoteVolume(deviceId: remote.id, volume: Float(value))
            return
        }
        // There is no public setter: the system volume follows the slider inside an MPVolumeView on screen.
        let view: MPVolumeView? = volumeViews.allObjects.first { (candidate: MPVolumeView) -> Bool in candidate.window != nil }
        guard let slider: UISlider = NowPlayingSession.firstSubview(of: UISlider.self, in: view) else { return }
        volume = value
        slider.value = Float(value)
        slider.sendActions(for: .valueChanged)
    }

    /// Opens the system's list of AirPlay and Bluetooth outputs, as a tap on its AirPlay glyph would.
    func showSystemRoutes() {
        guard let control: UIControl = NowPlayingSession.firstSubview(of: UIControl.self, in: routePicker) else {
            routeListUnreachable = true
            return
        }
        control.sendActions(for: .touchUpInside)
    }

    private static func firstSubview<T: UIView>(of type: T.Type, in view: UIView?) -> T? {
        for subview: UIView in view?.subviews ?? [] {
            if let match: T = subview as? T ?? firstSubview(of: type, in: subview) {
                return match
            }
        }
        return nil
    }

    /// Follows the system volume, also when the hardware buttons change it.
    func observeSystemVolume() {
        refreshSystemVolume()
        volumeObservation = AVAudioSession.sharedInstance().observe(\.outputVolume) { (_: AVAudioSession, _: NSKeyValueObservedChange<Float>) in
            Task { @MainActor in
                NowPlayingSession.shared.refreshSystemVolume()
            }
        }
    }

    /// The observation only reports while the audio session is active.
    func refreshSystemVolume() {
        volume = Double(AVAudioSession.sharedInstance().outputVolume)
        ListenTogetherKt.reportHostVolume(volume: Float(volume))
    }

    /// Follows the Connect devices; returns only when cancelled.
    func observeOutput() async {
        for await state in ConnectKt.outputState() {
            devices = state.devices
            linkPrompt = state.linkPrompt
            ownGroupId = state.ownGroupId
            ownSyncOffsetMs = state.ownSyncOffsetMs
        }
    }

    /// Follows the system's audio route; returns only when cancelled.
    func observeRoute() async {
        updateRoute()
        for await _ in NotificationCenter.default.notifications(named: AVAudioSession.routeChangeNotification) {
            updateRoute()
        }
    }

    private func updateRoute() {
        guard let output: AVAudioSessionPortDescription = AVAudioSession.sharedInstance().currentRoute.outputs.first else {
            outputName = NowPlayingRouteRow.thisDeviceName
            outputImage = NowPlayingRouteRow.thisDeviceImage
            return
        }
        // The built-in ports are called "Speaker" and "Receiver"; Apple Music shows the device instead.
        let builtIn: Bool = output.portType == .builtInSpeaker || output.portType == .builtInReceiver
        outputName = builtIn ? NowPlayingRouteRow.thisDeviceName : output.portName
        outputImage = NowPlayingSession.symbol(for: output)
    }

    private static func symbol(for output: AVAudioSessionPortDescription) -> String {
        switch output.portType {
        case .builtInSpeaker, .builtInReceiver:
            return NowPlayingRouteRow.thisDeviceImage
        case .airPlay:
            return "airplayaudio"
        case .carAudio:
            return "car"
        case .HDMI:
            return "tv"
        case .headphones, .bluetoothA2DP, .bluetoothLE, .bluetoothHFP:
            let name: String = output.portName
            if name.contains("AirPods Max") {
                return "airpodsmax"
            }
            if name.contains("AirPods Pro") {
                return "airpodspro"
            }
            return name.contains("AirPods") ? "airpods" : "headphones"
        default:
            return NowPlayingRouteRow.remoteImage
        }
    }

    /// Returns only when cancelled.
    func observeLinkFailures() async {
        for await text in ConnectKt.linkFailures() {
            linkFailure = text
        }
    }

    /// The pale artwork shade used for secondary glyphs, time labels and the active toggle fill.
    var tint: Color {
        palette?.paleTint ?? Color.white
    }

    /// The dark colour of glyphs drawn on a filled (active) control.
    var knockout: Color {
        palette?.playerBottom ?? Color(white: 0.16)
    }

    var isSleepTimerActive: Bool {
        sleepDeadline != nil || sleepsAtEndOfSong
    }

    /// Mirrors the shared sleep timer; returns only when cancelled.
    func observeSleepTimer() async {
        for await state in SleepTimerKt.sleepTimerState() {
            let millis: Int64 = state.triggerTimeMillis
            sleepDeadline = millis == -1 ? nil : Date(timeIntervalSince1970: Double(millis) / 1000.0)
            sleepMinutes = state.minutes == 0 ? nil : Int(state.minutes)
            sleepsAtEndOfSong = state.pauseWhenSongEnd
        }
    }

    func startSleepTimer(minutes: Int) {
        let settings: AppSettings = AppSettings.shared
        SleepTimerKt.startSleepTimer(
            minutes: Int32(minutes),
            stopAfterCurrentSong: settings.isOn(BoolSetting.sleepTimerStopAfterCurrentSong),
            fadeOut: settings.isOn(BoolSetting.sleepTimerFadeOut)
        )
    }

    func sleepAtEndOfSong() {
        startSleepTimer(minutes: -1)
    }

    func cancelSleepTimer() {
        SleepTimerKt.clearSleepTimer()
    }

    /// A short animation, with the Dynamic background held still meanwhile: the panel answers at once.
    func showPanel(_ panel: NowPlayingPanel, app: AppModel) {
        panelChanging = true
        withAnimation(.snappy(duration: 0.3)) {
            app.nowPlayingPanel = panel
        } completion: {
            self.panelChanging = false
        }
    }
}

// MARK: - Root

struct NowPlayingView: View {
    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass: UserInterfaceSizeClass?
    @Environment(\.verticalSizeClass) private var verticalSizeClass: UserInterfaceSizeClass?
    @Environment(\.colorScheme) private var colorScheme: ColorScheme
    /// The cover moves between the big artwork and the header thumbnail when the panel changes.
    @Namespace private var artworkSpace: Namespace.ID

    /// As on Android: only while something plays.
    private var keepsScreenOn: Bool {
        app.showNowPlaying && player.isPlaying && AppSettings.shared.isOn(BoolSetting.keepScreenOn)
    }

    var body: some View {
        @Bindable var session: NowPlayingSession = NowPlayingSession.shared
        GeometryReader { proxy in
            layout(in: proxy)
                // The shell's banner is under this overlay; a playback failure must still be seen here.
                .overlay(alignment: .bottom) {
                    NoticeBanner()
                        .padding(.bottom, 64)
                }
        }
        // Another app's keyboard must not push the controls, lyrics or queue up.
        .ignoresSafeArea(.keyboard)
        .foregroundStyle(Color.white)
        // Inside the surface's moves: the covers measured in it stay put while the player is dragged or resized.
        .coordinateSpace(.named(NowPlayingSurface.space))
        // Dark in light mode too; the sheets below are outside it and follow the app.
        .environment(\.colorScheme, ColorScheme.dark)
        .environment(\.systemColorScheme, colorScheme)
        .task(id: player.current?.artworkUrl) {
            let palette: ArtworkPalette? = await ArtworkPalette.load(player.current?.artworkUrl)
            // A cancelled load returns nil after the next track's palette may already be set.
            if !Task.isCancelled {
                NowPlayingSession.shared.palette = palette
            }
        }
        .onChange(of: keepsScreenOn, initial: true) { (_: Bool, on: Bool) in
            UIApplication.shared.isIdleTimerDisabled = on
        }
        .accessibilityAction(.escape) {
            app.closeNowPlaying()
        }
        // Built while closed too: the mini player's menu sets the same flags for its own sheets.
        .sheet(isPresented: whileShown(NowPlayingMetrics.isPad ? .constant(false) : $session.showSleepTimer)) {
            NowPlayingSleepSheet()
        }
        .sheet(isPresented: whileShown($session.showDetails)) {
            NowPlayingDetailsSheet()
                .environment(app)
                .environment(player)
        }
        .sheet(isPresented: whileShown($session.showSpeed)) {
            NowPlayingSpeedSheet()
                .environment(player)
        }
        .sheet(isPresented: whileShown($session.showComments)) {
            if let track: PlayerTrack = player.current {
                CommentsSheet(videoId: track.id)
                    .id(track.id)
            }
        }
        .sheet(isPresented: whileShown($session.showVersions)) {
            if let track: PlayerTrack = player.songOrTrack {
                VersionsSheet(track: track)
                    .environment(app)
                    .environment(player)
            }
        }
        .sheet(isPresented: whileShown($session.showTracklist)) {
            if let track: PlayerTrack = player.current {
                TracklistSheet(track: track)
                    .environment(player)
                    .id(track.id)
            }
        }
        .playlistPickerSheet(inNowPlaying: true)
    }

    private func whileShown(_ flag: Binding<Bool>) -> Binding<Bool> {
        Binding<Bool>(
            get: { app.showNowPlaying && flag.wrappedValue },
            set: { (shown: Bool) in flag.wrappedValue = shown }
        )
    }

    private var isPad: Bool {
        horizontalSizeClass == .regular && verticalSizeClass == .regular
    }

    /// Regular in both size classes: the split layout from 900 pt when wider than tall, otherwise
    /// the stacked one with the blended header. Everything else is a phone layout.
    private func kind(for size: CGSize) -> NowPlayingLayoutKind {
        let wide: Bool = size.width > size.height
        if isPad {
            let split: Bool = wide && size.width >= NowPlayingMetrics.padMinimumSplitWidth
            return split ? NowPlayingLayoutKind.padLandscape : NowPlayingLayoutKind.padPortrait
        }
        if verticalSizeClass == .compact && wide {
            return NowPlayingLayoutKind.phoneLandscape
        }
        return NowPlayingLayoutKind.phonePortrait
    }

    @ViewBuilder
    private func layout(in proxy: GeometryProxy) -> some View {
        switch kind(for: proxy.size) {
        case .phonePortrait:
            NowPlayingStackedLayout(isPad: false, width: proxy.size.width, namespace: artworkSpace)
        case .padPortrait:
            NowPlayingStackedLayout(isPad: true, width: proxy.size.width, namespace: artworkSpace)
        case .phoneLandscape:
            NowPlayingPhoneLandscapeLayout(size: proxy.size, insets: proxy.safeAreaInsets, namespace: nil)
        case .padLandscape:
            NowPlayingPadLandscapeLayout(width: proxy.size.width, namespace: nil)
        }
    }
}

// MARK: - Surface

/// Now Playing, built once there has been a track and kept: a tap on the mini player only changes the
/// surface's progress, so it moves on the next frame. Over the whole window, the iPad sidebar included.
struct NowPlayingHost: View {
    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @State private var built: Bool = false

    var body: some View {
        ZStack {
            if built {
                NowPlayingView()
                    .modifier(NowPlayingSurface(progress: app.showNowPlaying ? 1 : 0, lift: NowPlayingSession.shared.dragOffset, foot: app.nowPlayingFoot))
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        // Here too, so that Search's keyboard does not change the stage and lay the hidden player out again.
        .ignoresSafeArea(.keyboard)
        .onChange(of: player.hasTrack, initial: true) { (_: Bool, hasTrack: Bool) in
            if hasTrack {
                built = true
            } else {
                app.closeNowPlaying()
            }
        }
        // Outside the surface's moves, and measured before the first open.
        .onGeometryChange(
            for: CGRect.self,
            of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .global) },
            action: { (frame: CGRect) in app.nowPlayingStage.bounds = frame }
        )
        .background {
            // Measured inside the ignore, as `MorphLayer` does: outside it the frame is still the safe area's.
            Color.clear
                .onGeometryChange(
                    for: CGRect.self,
                    of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .global) },
                    action: { (frame: CGRect) in app.nowPlayingStage.window = frame }
                )
                .ignoresSafeArea()
                .allowsHitTesting(false)
        }
    }
}

/// Where Now Playing sits, in global coordinates.
struct NowPlayingStage: Equatable {
    /// The window.
    var window: CGRect = CGRect.zero
    /// The frame Now Playing is laid out in (the safe area): the origin of its local coordinates.
    var bounds: CGRect = CGRect.zero

    /// A clip that keeps everything.
    static let unclipped: CGRect = CGRect(x: -5000, y: -5000, width: 10000, height: 10000)

    /// The window in Now Playing's local coordinates; very large until measured, so nothing is clipped away.
    var localWindow: CGRect {
        guard !window.isEmpty else { return NowPlayingStage.unclipped }
        return local(window)
    }

    func local(_ rect: CGRect) -> CGRect {
        rect.offsetBy(dx: -bounds.minX, dy: -bounds.minY)
    }

    /// The mini player's frame in local coordinates when it is laid out and mostly on screen.
    static func source(_ frame: CGRect, in stage: NowPlayingStage) -> CGRect? {
        let seen: CGRect = frame.intersection(stage.window)
        guard !stage.window.isEmpty, frame.width > 1, frame.height > 1, !seen.isNull,
              seen.width * seen.height >= frame.width * frame.height / 2 else { return nil }
        return stage.local(frame)
    }
}

/// A cover the moving cover starts from or lands on.
struct NowPlayingCoverSlot {
    var frame: CGRect = CGRect.zero
    var radius: CGFloat = 0
    /// The shadow's blur; its offset is half of it.
    var shadow: CGFloat = 0
}

/// Now Playing between the mini player (0) and the window (1), plus a drag to close (`lift`). The player is laid
/// out once at full size and only scaled, moved and clipped here, so no frame relays it out. The card starts as
/// the bar's own rect and is transparent there, so the real bar shows through and darkens into the player as the
/// backdrop fades in; the controls come late. The cover is one picture that travels between the bar's and Now
/// Playing's while both real ones are hidden. The spring's overshoot shows: an open lifts the player a few points
/// past the window, a close carries the bar a few points below its place (`bulge`). Geometry is read per frame,
/// so a close after a rotation, or with the tab bar changing size, lands on the bar where it is.
struct NowPlayingSurface: ViewModifier, Animatable {
    static let space: String = "nowPlaying"
    /// The most either overshoot may reach, approached softly.
    static let overshootLimit: CGFloat = 28

    var progress: CGFloat
    var lift: CGFloat
    /// 1 holds the card's foot on the window's foot, as Apple Music's does until its top has landed.
    var foot: CGFloat

    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion: Bool

    var animatableData: AnimatablePair<CGFloat, AnimatablePair<CGFloat, CGFloat>> {
        get { AnimatablePair(progress, AnimatablePair(lift, foot)) }
        set {
            progress = newValue.first
            lift = newValue.second.first
            foot = newValue.second.second
        }
    }

    func body(content: Content) -> some View {
        let stage: NowPlayingStage = app.nowPlayingStage
        let window: CGRect = stage.localWindow
        let settled: CGFloat = min(max(progress, 0), 1)
        let resting: CGRect = window.offsetBy(dx: 0, dy: lift)
        let mini: CGRect? = reduceMotion ? nil : NowPlayingStage.source(app.miniPlayerFrame, in: stage)
        // Under Reduce Motion it fades in place; without a bar it slides up from below at full size.
        let start: CGRect = mini ?? (reduceMotion ? resting : resting.offsetBy(dx: 0, dy: window.height))
        let card: CGRect = NowPlayingSurface.card(from: start, to: resting, progress: progress, foot: mini == nil ? 0 : foot)
        let measured: Bool = !stage.window.isEmpty
        // Not below 0.85: smaller, the player read as a tiny copy of itself. The card clips what is wider.
        let scale: CGFloat = measured && mini != nil ? max(card.width / window.width, 0.85) : 1
        let moving: Bool = progress != 1 || lift != 0
        let cardRadius: CGFloat = NowPlayingMetrics.cardRadius
        let radius: CGFloat = min(
            NowPlayingSurface.lerp(mini.map { (bar: CGRect) -> CGFloat in bar.height / 2 } ?? cardRadius, cardRadius, settled),
            min(card.width, card.height) / 2
        )
        let fades: Bool = mini == nil && reduceMotion
        let backdrop: Double = mini == nil ? (fades ? Double(settled) : 1) : NowPlayingSurface.smoothstep(0, 0.2, settled)
        let foreground: Double = mini == nil ? (fades ? Double(settled) : 1) : NowPlayingSurface.smoothstep(0.3, 0.8, settled)
        return ZStack {
            NowPlayingBackdrop()
                // Past the window's foot, under the player that an open's overshoot lifts.
                .padding(.bottom, -NowPlayingSurface.overshootLimit)
                .ignoresSafeArea()
                .environment(\.colorScheme, ColorScheme.dark)
                .opacity(backdrop)
            content
                .opacity(PerfMonitor.shared.off == PerfEffect.player ? 0 : foreground)
        }
        .contentShape(.rect)
        .modifier(NowPlayingDrag())
        // Top-anchored and centred on the card.
        .scaleEffect(scale, anchor: .topLeading)
        .offset(x: card.midX - scale * window.midX, y: card.minY - scale * window.minY)
        // At rest nothing is clipped, whatever the measurements say: the player is edge to edge.
        .clipShape(NowPlayingCardShape(rect: moving && measured ? card : NowPlayingStage.unclipped, radius: moving ? radius : 0))
        .overlay(alignment: .topLeading) {
            // The iPad bar's own glass reaches down instead (`MiniPlayerGlass`).
            if let mini, !app.padLayout, !app.showNowPlaying, app.nowPlayingFlight {
                phoneBar(card: card, bar: mini)
                    .opacity(1 - backdrop)
            }
        }
        .overlay(alignment: .topLeading) {
            cover(settled: settled, stage: stage, bulge: app.padLayout ? NowPlayingSurface.bulge(progress: progress, travel: start.minY - resting.minY) : 0)
        }
        .opacity(progress <= 0 && !app.nowPlayingFlight ? 0 : 1)
        // A closing player lets taps through to the bar, which reopens it.
        .allowsHitTesting(app.showNowPlaying && progress > 0.95)
        .accessibilityHidden(!app.showNowPlaying)
        .accessibilityAddTraits(app.showNowPlaying ? AccessibilityTraits.isModal : AccessibilityTraits())
        // Turns false at the end of a close, not at its start; the margin ignores the spring's rebound.
        .environment(\.nowPlayingShown, app.showNowPlaying || progress > 0.01)
        // The status bar turns light while the dark card is under it, mid-move and mid-drag included.
        .onChange(of: measured && progress > 0 && backdrop > 0.5 && card.minY - window.minY < 20) { (_: Bool, covers: Bool) in
            NowPlayingStatusBar.update(covers: covers)
        }
    }

    /// The phone bar's capsule is the system's and cannot reach down, so a close draws a copy of the bar over it as
    /// `MiniPlayerGlass` draws the iPad's: one glass shape from the bar's top to the card's foot, the bar's content in
    /// it, until the foot is home and the copy is the bar. It never lifts above the bar's foot: the real one would show.
    private func phoneBar(card: CGRect, bar: CGRect) -> some View {
        let top: CGFloat = min(card.minY, bar.minY)
        let bottom: CGFloat = max(card.maxY, bar.maxY)
        return ZStack(alignment: .topLeading) {
            Color.clear
                .frame(width: max(card.width, bar.width), height: max(bottom - top, 0))
                .glassEffect(.regular, in: RoundedRectangle(cornerRadius: bar.height / 2, style: .continuous))
                .offset(x: min(card.minX, bar.minX), y: top)
            MiniPlayer()
                .environment(\.miniPlayerStandIn, true)
                .frame(width: bar.width, height: bar.height)
                .offset(x: bar.minX, y: max(card.minY, bar.minY))
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    /// The one cover between the bar's and Now Playing's; mounted throughout so that it never starts empty.
    /// `bulge`: how far the iPad bar, which `MiniPlayerBulge` moves with the card, is below its place.
    private func cover(settled: CGFloat, stage: NowPlayingStage, bulge: CGFloat) -> some View {
        let session: NowPlayingSession = NowPlayingSession.shared
        let from: NowPlayingCoverSlot = session.miniCover(pad: app.padLayout)
        let to: NowPlayingCoverSlot = session.bigCover
        let frame: CGRect = NowPlayingSurface.lerp(stage.local(from.frame), to.frame.offsetBy(dx: 0, dy: lift), settled)
            .offsetBy(dx: 0, dy: bulge)
        let picture: Image? = session.coverPicture.picture ?? session.miniPicture.picture
        return ZStack {
            if let picture {
                picture.resizable().aspectRatio(contentMode: .fill)
            } else {
                Rectangle().fill(.quaternary)
            }
        }
        .frame(width: max(frame.width, 0), height: max(frame.height, 0))
        .clipShape(RoundedRectangle(cornerRadius: NowPlayingSurface.lerp(from.radius, to.radius, settled), style: .continuous))
        .shadow(color: Color.black.opacity(0.3 * Double(settled)), radius: to.shadow * settled, x: 0, y: to.shadow / 2 * settled)
        .offset(x: frame.minX, y: frame.minY)
        .opacity(app.nowPlayingFlight ? 1 : 0)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    /// The card from the bar (`start`) to the window (`rest`). The top leads and the other edges trail a little;
    /// every edge only moves outwards, so the card always covers the bar. Past 1 the top rises with the foot held,
    /// so the page never shows below the player; under 0 the top dips below the bar's place (`bulge`).
    /// `foot` holds the bottom on the window's and the sides at 94 % of their way in, as Apple Music's close does
    /// until its top has landed; then the foot springs up to the bar's and the sides close in, while the top's
    /// dip springs back.
    static func card(from start: CGRect, to rest: CGRect, progress: CGFloat, foot: CGFloat) -> CGRect {
        let t: CGFloat = min(max(progress, 0), 1)
        let grow: CGFloat = t * (0.8 + 0.2 * t)
        let travel: CGFloat = start.minY - rest.minY
        let down: CGFloat = bulge(progress: progress, travel: travel)
        let over: CGFloat = softened(max(progress - 1, 0) * max(travel, 0))
        let side: CGFloat = max(grow, 0.06 * foot)
        let minX: CGFloat = lerp(start.minX, rest.minX, side)
        let maxX: CGFloat = lerp(start.maxX, rest.maxX, side)
        let minY: CGFloat = lerp(start.minY, rest.minY, t) + down - over
        let maxY: CGFloat = max(lerp(start.maxY + down, rest.maxY, max(grow, foot)), minY + 1)
        return CGRect(x: minX, y: minY, width: maxX - minX, height: maxY - minY)
    }

    /// How far below the bar's place a close's rebound (progress under 0) carries it; `travel` is the card's way
    /// from the window's top to the bar. The iPad bar moves by as much, so it seems to land with the player's speed.
    static func bulge(progress: CGFloat, travel: CGFloat) -> CGFloat {
        softened(max(-progress, 0) * max(travel, 0))
    }

    /// `distance` up to `overshootLimit`: nearly itself when small, never past the limit, with no hard stop.
    private static func softened(_ distance: CGFloat) -> CGFloat {
        distance / (1 + distance / overshootLimit)
    }

    private static func lerp(_ a: CGFloat, _ b: CGFloat, _ t: CGFloat) -> CGFloat {
        a + (b - a) * t
    }

    private static func lerp(_ a: CGRect, _ b: CGRect, _ t: CGFloat) -> CGRect {
        CGRect(
            x: lerp(a.minX, b.minX, t),
            y: lerp(a.minY, b.minY, t),
            width: lerp(a.width, b.width, t),
            height: lerp(a.height, b.height, t)
        )
    }

    private static func smoothstep(_ from: CGFloat, _ to: CGFloat, _ x: CGFloat) -> Double {
        let t: CGFloat = min(max((x - from) / (to - from), 0), 1)
        return Double(t * t * (3 - 2 * t))
    }
}

/// A rounded rect drawn where `rect` says rather than in the view's bounds: Now Playing's backdrop reaches past
/// its safe-area bounds, so its clip must too. Not animatable: `NowPlayingSurface` gives it every frame's values.
struct NowPlayingCardShape: Shape {
    var rect: CGRect
    var radius: CGFloat

    func path(in _: CGRect) -> Path {
        RoundedRectangle(cornerRadius: radius, style: RoundedCornerStyle.continuous).path(in: rect)
    }
}

/// Reports one of Now Playing's covers as where the moving cover lands, keeps its picture for it, and hides it
/// while that flies.
struct NowPlayingCoverReporter: ViewModifier {
    let radius: CGFloat
    var shadow: CGFloat = 0
    /// In the stacked layouts the cover is either the big artwork (true) or the header's (false), and both exist
    /// while the panel changes: only the one for the panel now chosen reports, not the one on its way out.
    var artworkPanel: Bool? = nil

    @Environment(AppModel.self) private var app: AppModel

    func body(content: Content) -> some View {
        content
            .environment(\.morphAnchor, NowPlayingSession.shared.coverPicture)
            .opacity(app.nowPlayingFlight ? 0 : 1)
            .animation(nil, value: app.nowPlayingFlight)
            .onGeometryChange(
                for: CGRect.self,
                of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .named(NowPlayingSurface.space)) },
                action: { (frame: CGRect) in
                    if let artworkPanel, artworkPanel != (app.nowPlayingPanel == NowPlayingPanel.artwork) {
                        return
                    }
                    NowPlayingSession.shared.bigCover = NowPlayingCoverSlot(frame: frame, radius: radius, shadow: shadow)
                }
            )
    }
}

// MARK: - Dismiss drag

/// Dragging down anywhere on Now Playing moves the whole player with the finger, at full size with rounded
/// corners; letting go far enough or with a flick shrinks it into the mini player at the drag's speed. A drag
/// takes part only if it starts downwards rather than sideways (sliders, the artwork's track swipe), and over
/// the lyrics or the queue only while that list is at its top.
private struct NowPlayingDrag: ViewModifier {
    @Environment(AppModel.self) private var app: AppModel
    /// Also reset by a drag the system cancelled (Control Center, a call), which never reaches `onEnded`.
    @GestureState private var active: Bool = false
    @State private var decided: Bool = false
    /// The translation when the drag took part: the player follows from there, without a jump.
    @State private var engaged: CGSize?

    func body(content: Content) -> some View {
        content.simultaneousGesture(
            // Global: the player moves with the drag, which would feed back into a local translation.
            DragGesture(minimumDistance: 10, coordinateSpace: .global)
                .updating($active) { (_: DragGesture.Value, state: inout Bool, _: inout Transaction) in
                    state = true
                }
                .onChanged { (value: DragGesture.Value) in
                    if !decided {
                        decided = true
                        if starts(value) {
                            engaged = value.translation
                            NowPlayingSession.shared.dragging = true
                        }
                    }
                    guard let engaged else { return }
                    let down: CGFloat = value.translation.height - engaged.height
                    // Upwards it only gives a little.
                    NowPlayingSession.shared.dragOffset = down >= 0 ? down : -pow(-down, 0.7)
                }
                .onEnded { (value: DragGesture.Value) in
                    if let engaged {
                        let lift: CGFloat = NowPlayingSession.shared.dragOffset
                        let predicted: CGFloat = value.predictedEndTranslation.height - engaged.height
                        let speed: CGFloat = value.velocity.height
                        // Not on an upward flick, even past the distance.
                        if (lift > 120 && speed > -300) || (predicted > 320 && speed > 0) {
                            app.closeNowPlaying(velocity: speed)
                            // Still frozen: the close has already cleared `nowPlayingOpened`.
                            NowPlayingDrag.stopDragging()
                        } else {
                            NowPlayingDrag.springBack(speed: speed)
                        }
                    }
                    end()
                }
        )
        .onChange(of: active) { (_: Bool, now: Bool) in
            guard !now else { return }
            if engaged != nil {
                if app.showNowPlaying {
                    NowPlayingDrag.springBack(speed: 0)
                } else {
                    NowPlayingDrag.stopDragging()
                }
            }
            end()
        }
    }

    /// `dragging` is left set here: the background stays frozen until the spring back or the close takes over.
    private func end() {
        decided = false
        engaged = nil
    }

    private static func stopDragging() {
        if NowPlayingSession.shared.dragging {
            NowPlayingSession.shared.dragging = false
        }
    }

    private func starts(_ value: DragGesture.Value) -> Bool {
        let translation: CGSize = value.translation
        guard app.showNowPlaying, translation.height > 0, translation.height > abs(translation.width) else { return false }
        if app.nowPlayingPanel == NowPlayingPanel.artwork {
            return true
        }
        let session: NowPlayingSession = NowPlayingSession.shared
        return session.panelAtTop || !session.panelListFrame.contains(value.startLocation)
    }

    /// `speed` is downwards, away from rest: the spring starts against it, as a share of the way back per second.
    private static func springBack(speed: CGFloat) {
        let lift: CGFloat = NowPlayingSession.shared.dragOffset
        let velocity: CGFloat = lift > 1 ? min(max(-speed / lift, -6), 6) : 0
        withAnimation(.interpolatingSpring(duration: 0.35, bounce: 0.1, initialVelocity: Double(velocity))) {
            NowPlayingSession.shared.dragOffset = 0
        } completion: {
            // A new drag that has moved the player keeps it frozen.
            if NowPlayingSession.shared.dragOffset == 0 {
                NowPlayingDrag.stopDragging()
            }
        }
    }
}

extension EnvironmentValues {
    /// The scheme outside Now Playing's dark environment, for sheets opened from inside it.
    @Entry var systemColorScheme: ColorScheme = ColorScheme.dark
    /// False while Now Playing is closed (it stays built): lyrics and the queue stop following playback.
    @Entry var nowPlayingShown: Bool = true
    /// The height of the controls under the lyrics, which Accompanist's lines run on under: hiding the controls
    /// shows those lines without moving the focus line.
    @Entry var nowPlayingControlsInset: CGFloat = 0
    @Entry var nowPlayingControlsShown: Bool = true
}

/// Now Playing is dark in light mode too, but a SwiftUI scheme does not reach the status bar. While its card is
/// under the status bar, a window above the app's that takes no touches asks for a light one, crossfading from
/// the app's own style. Installed on the first open and then kept shown on the app's style: showing and hiding
/// it with each open and close made the home indicator flash.
@MainActor
enum NowPlayingStatusBar {
    private static var window: UIWindow?
    private static var covers: Bool = false

    static func update(covers: Bool) {
        guard covers != self.covers else { return }
        self.covers = covers
        if covers && window == nil {
            let scenes: [UIWindowScene] = UIApplication.shared.connectedScenes.compactMap { (scene: UIScene) -> UIWindowScene? in scene as? UIWindowScene }
            guard let scene: UIWindowScene = scenes.first(where: { (scene: UIWindowScene) -> Bool in scene.activationState == .foregroundActive }) ?? scenes.first else { return }
            let overlay: UIWindow = NowPlayingStatusWindow(windowScene: scene)
            overlay.windowLevel = UIWindow.Level(rawValue: UIWindow.Level.normal.rawValue + 1)
            overlay.isUserInteractionEnabled = false
            overlay.accessibilityElementsHidden = true
            overlay.rootViewController = NowPlayingStatusController()
            // Shown on the app's style first, so that appearing changes nothing and only the crossfade is seen.
            overlay.isHidden = false
            overlay.rootViewController?.setNeedsStatusBarAppearanceUpdate()
            window = overlay
        }
        guard let controller: NowPlayingStatusController = window?.rootViewController as? NowPlayingStatusController else { return }
        UIView.animate(withDuration: 0.2) {
            controller.light = covers
            controller.setNeedsStatusBarAppearanceUpdate()
        }
    }

    /// The app's theme changed: the window, which follows it, is not told.
    static func refresh() {
        Task { @MainActor in
            window?.rootViewController?.setNeedsStatusBarAppearanceUpdate()
        }
    }

    /// For sheets inside Now Playing; nothing overrides the app's scheme any more.
    static func sheetScheme(_: AppModel) -> ColorScheme? {
        nil
    }
}

private final class NowPlayingStatusWindow: UIWindow {
    override func hitTest(_: CGPoint, with _: UIEvent?) -> UIView? {
        nil
    }
}

private final class NowPlayingStatusController: UIViewController {
    var light: Bool = false

    override var preferredStatusBarStyle: UIStatusBarStyle {
        if light {
            return UIStatusBarStyle.lightContent
        }
        // The app's own: its window carries the chosen theme.
        guard let app: UIWindow = view.window?.windowScene?.keyWindow else { return UIStatusBarStyle.default }
        return app.traitCollection.userInterfaceStyle == UIUserInterfaceStyle.dark ? UIStatusBarStyle.lightContent : UIStatusBarStyle.darkContent
    }

    override func loadView() {
        view = UIView()
        view.backgroundColor = UIColor.clear
        view.isUserInteractionEnabled = false
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        // The system's appearance, which the app follows unless a theme is chosen.
        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (controller: NowPlayingStatusController, _: UITraitCollection) in
            controller.setNeedsStatusBarAppearanceUpdate()
        }
    }
}

// MARK: - Background

/// The flat-to-dark artwork gradient (GRADIENT), the blurred cover (BLUR), or Android's warped cover over a
/// still mesh of the artwork's colours (DYNAMIC; the mesh shows while the cover loads or if the shader fails).
/// DEFAULT follows the theme on Android; Now Playing stays dark here, so it is a fixed near-black.
/// Pale covers are darkened so that white text stays readable.
struct NowPlayingBackdrop: View {
    private static let plain: Color = Color(white: 0.07)
    /// The brightest the backdrop may look under white text.
    private static let maximumLuminance: Double = 0.35
    private static let increasedContrastLuminance: Double = 0.2

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion: Bool
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency: Bool
    @Environment(\.colorSchemeContrast) private var contrast: ColorSchemeContrast

    var body: some View {
        // Over a clear view of its own size, the backdrop takes no part in what the player beside it is laid out
        // with. Laid out with the player, every frame the warp draws had SwiftUI go over the player's layout:
        // 30 to 37 % of the main thread's samples were AttributeGraph's own, and 14 to 21 % this way (52d7571's
        // sweep, whose `backdrop` window lays the backdrop out as it was).
        if PerfMonitor.shared.off == PerfEffect.backdrop {
            layers
        } else {
            Color.clear.overlay {
                layers
            }
        }
    }

    @ViewBuilder
    private var layers: some View {
        let palette: ArtworkPalette? = NowPlayingSession.shared.palette
        let settings: AppSettings = AppSettings.shared
        let chosen: String = settings.text(TextSetting.playerBackgroundStyle)
        // The blurred and warped covers give way to the plain gradient.
        let style: String = reduceTransparency && (chosen == "BLUR" || chosen == "DYNAMIC") ? "GRADIENT" : chosen
        // Still while the player moves or its panel changes: the shader is not redrawn under every frame of that.
        let session: NowPlayingSession = NowPlayingSession.shared
        let still: Bool = !app.nowPlayingOpened || session.dragging || session.panelChanging
        let brightness: Float = settings.float(FloatSetting.dynamicBackgroundBrightness)
        let beat: Float = settings.isOn(BoolSetting.dynamicBackgroundBeat) && !reduceMotion
            ? settings.float(FloatSetting.dynamicBackgroundBeatStrength) : 0
        ZStack {
            if style == "DEFAULT" {
                NowPlayingBackdrop.plain
            } else {
                LinearGradient(
                    stops: [
                        Gradient.Stop(color: palette?.playerTop ?? Color(white: 0.3), location: 0),
                        Gradient.Stop(color: palette?.playerTop ?? Color(white: 0.3), location: 0.58),
                        Gradient.Stop(color: palette?.playerBottom ?? Color(white: 0.12), location: 1)
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
            }
            if style == "BLUR" {
                Color.clear
                    .overlay {
                        RemoteImage(url: player.current?.artworkUrl, pixels: 200)
                    }
                    .clipped()
                    .blur(radius: 50, opaque: true)
                    .overlay {
                        Color.black.opacity(0.42)
                    }
                    .transition(.opacity)
            } else if style == "DYNAMIC", let palette, palette.grid.count == 9 {
                NowPlayingMesh(colors: palette.grid, paused: true)
                    .transition(.opacity)
            }
            if style == "DYNAMIC" {
                DynamicBackground(
                    url: player.current?.artworkUrl,
                    paused: !player.isPlaying || reduceMotion || still || PerfMonitor.shared.off == PerfEffect.background,
                    speed: settings.float(FloatSetting.dynamicBackgroundSpeed),
                    warp: settings.float(FloatSetting.dynamicBackgroundWarp),
                    saturation: settings.float(FloatSetting.dynamicBackgroundSaturation),
                    brightness: brightness,
                    blurPasses: Int(settings.float(FloatSetting.dynamicBackgroundBlur).rounded()),
                    beat: beat
                )
                .transition(.opacity)
            }
            Color.black.opacity(NowPlayingBackdrop.scrim(
                style: style,
                palette: palette,
                // Allows for the brightest a beat can make the picture.
                brightness: Double(brightness * (1 + DynamicBackground.beatBrightnessBoost * beat)),
                maximum: contrast == ColorSchemeContrast.increased ? NowPlayingBackdrop.increasedContrastLuminance : NowPlayingBackdrop.maximumLuminance
            ))
        }
        .animation(.easeInOut(duration: 0.6), value: palette)
        .animation(.easeInOut(duration: 0.6), value: style)
    }

    /// The extra darkening that keeps a pale cover at `maximumLuminance`; 0 for most covers.
    private static func scrim(style: String, palette: ArtworkPalette?, brightness: Double, maximum: Double) -> Double {
        // No palette yet (or none could be read): the cover may still be white.
        let luminance: Double = palette?.luminance ?? 1
        let shown: Double
        switch style {
        case "BLUR":
            shown = luminance * 0.58
        case "DYNAMIC":
            // The mesh under the shader (0.58 after its own scrim) shows while the cover loads.
            shown = luminance * max(brightness, 0.58)
        case "GRADIENT":
            shown = NowPlayingBackdrop.luminance(of: palette?.playerTop ?? Color(white: 0.3))
        default:
            return 0
        }
        return shown > maximum ? 1 - maximum / shown : 0
    }

    private static func luminance(of color: Color) -> Double {
        var red: CGFloat = 0
        var green: CGFloat = 0
        var blue: CGFloat = 0
        UIColor(color).getRed(&red, green: &green, blue: &blue, alpha: nil)
        return 0.299 * Double(red) + 0.587 * Double(green) + 0.114 * Double(blue)
    }
}

struct NowPlayingMesh: View {
    let colors: [Color]
    let paused: Bool

    var body: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 20.0, paused: paused)) { context in
            MeshGradient(
                width: 3,
                height: 3,
                points: NowPlayingMesh.points(at: context.date.timeIntervalSinceReferenceDate),
                colors: colors
            )
        }
        .overlay {
            Color.black.opacity(0.42)
        }
    }

    /// Corners stay put; the edge midpoints slide along their edges and the centre wanders.
    static func points(at time: Double) -> [SIMD2<Float>] {
        let a: Float = Float(sin(time * 0.31)) * 0.18
        let b: Float = Float(cos(time * 0.23)) * 0.18
        return [
            SIMD2<Float>(0, 0), SIMD2<Float>(0.5 + a, 0), SIMD2<Float>(1, 0),
            SIMD2<Float>(0, 0.5 + b), SIMD2<Float>(0.5 + b, 0.5 + a), SIMD2<Float>(1, 0.5 - a),
            SIMD2<Float>(0, 1), SIMD2<Float>(0.5 - b, 1), SIMD2<Float>(1, 1)
        ]
    }
}

// MARK: - Layouts

/// Grabber, then artwork or header + lyrics / queue, then the control stack that never moves.
struct NowPlayingStackedLayout: View {
    let isPad: Bool
    let width: CGFloat
    let namespace: Namespace.ID

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @State private var controlsHeight: CGFloat = 0

    var body: some View {
        let session: NowPlayingSession = NowPlayingSession.shared
        let lyrics: Bool = app.nowPlayingPanel == NowPlayingPanel.lyrics
        VStack(spacing: 0) {
            NowPlayingGrabber(width: isPad ? NowPlayingMetrics.padGrabber : NowPlayingMetrics.phoneGrabber)
                .padding(.top, showsArtwork ? 0 : 7)
            // The cover stays under the grabber; the spare height goes between it and the title.
            top
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                .environment(\.nowPlayingControlsInset, controlsHeight)
                .environment(\.nowPlayingControlsShown, !(lyrics && session.controlsHidden))
            if showsArtwork {
                NowPlayingTitleRow(dimsArtist: false, showsCircles: isPad, large: true)
                    .padding(.horizontal, columnMargin)
                    .padding(.bottom, isPad ? 15.5 : 10)
                    .transition(.opacity)
            }
            VStack(spacing: 0) {
                NowPlayingControlStack(
                    showsModes: true,
                    // Tighter on Phone so that shuffle and repeat fit beside the transport; with the modes the row is
                    // 4.32 pitches wide, and narrow Stage Manager windows shrink it, or it widens the whole stack.
                    pitch: min(isPad ? NowPlayingMetrics.padTransportPitch : 76, max(0, width - 2 * (showsArtwork ? columnMargin : margin)) / 4.32)
                )
                .padding(.horizontal, showsArtwork ? columnMargin : margin)
                NowPlayingBottomBar(isPad: isPad, pitch: min(NowPlayingMetrics.phoneBottomPitch, max(0, width - 2 * margin) / 3))
                    .padding(.horizontal, margin)
                    .padding(.top, isPad ? 16 : 10)
                    .padding(.bottom, isPad ? 14 : 4)
            }
            .onGeometryChange(for: CGFloat.self) { (proxy: GeometryProxy) -> CGFloat in
                proxy.size.height
            } action: { (height: CGFloat) in
                controlsHeight = height
            }
            // Faded, not removed: the lyrics keep their height, so their focus line stays where it is.
            .opacity(lyrics && session.controlsHidden ? 0 : 1)
            .allowsHitTesting(!(lyrics && session.controlsHidden))
        }
        // Where the faded controls were, a tap only brings them back.
        .contentShape(.rect)
        .simultaneousGesture(TapGesture().onEnded { session.wake() })
        .task(id: [session.inputs, lyrics ? 1 : 0, player.isPlaying ? 1 : 0, app.showNowPlaying ? 1 : 0]) {
            guard app.showNowPlaying, lyrics, player.isPlaying, !UIAccessibility.isVoiceOverRunning else {
                if session.controlsHidden {
                    withAnimation(.smooth(duration: 0.35)) { session.controlsHidden = false }
                }
                return
            }
            try? await Task.sleep(for: .seconds(3))
            if !Task.isCancelled {
                withAnimation(.smooth(duration: 0.6)) { session.controlsHidden = true }
            }
        }
    }

    private var margin: CGFloat {
        isPad ? NowPlayingMetrics.padMargin : NowPlayingMetrics.phoneMargin
    }

    /// On Phone the title and controls are one column the width of the artwork.
    private var columnMargin: CGFloat {
        isPad ? NowPlayingMetrics.padMargin : NowPlayingMetrics.artworkMargin
    }

    private var showsArtwork: Bool {
        app.nowPlayingPanel == NowPlayingPanel.artwork
    }

    @ViewBuilder
    private var top: some View {
        if showsArtwork {
            // On iPad the cover takes the column's width, as the title and controls do; it shrinks only when the height runs out.
            NowPlayingArtwork(namespace: namespace, maxSide: isPad ? CGFloat.infinity : Theme.Size.nowPlayingArtwork + 160)
                .padding(.horizontal, columnMargin)
                .padding(.top, 24)
                .padding(.bottom, 8)
        } else {
            panel
        }
    }

    private var panel: some View {
        VStack(spacing: 0) {
            NowPlayingCompactHeader(namespace: namespace, showsCircles: isPad)
                .padding(.horizontal, margin - 2)
                .padding(.top, 24)
            if app.nowPlayingPanel == NowPlayingPanel.lyrics {
                LyricsView(margin: margin)
                    .transition(.opacity)
            } else {
                QueueView(margin: margin - 2, wide: isPad)
                    .transition(.opacity)
            }
        }
    }
}

/// iPhone landscape: the artwork on the left, everything else on the right.
struct NowPlayingPhoneLandscapeLayout: View {
    let size: CGSize
    let insets: EdgeInsets
    let namespace: Namespace.ID?

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        HStack(spacing: 28) {
            side
                .frame(width: artSide)
                .frame(maxHeight: .infinity)
            column
        }
        .padding(.leading, max(0, 20 - insets.leading))
        .padding(.trailing, max(0, 41 - insets.trailing))
    }

    private var artSide: CGFloat {
        max(120, min(size.height - 16, size.width * 0.42))
    }

    /// With lyrics on the right, the scrubber and transport sit under a smaller cover, as in Apple Music.
    private var side: some View {
        let controls: Bool = app.nowPlayingPanel == NowPlayingPanel.lyrics
        return VStack(spacing: 8) {
            NowPlayingArtwork(namespace: namespace, maxSide: artSide)
                .frame(maxHeight: .infinity)
            if controls {
                NowPlayingScrubber()
                    .transition(.opacity)
                // With the modes the row is 4.32 pitches wide; narrow covers shrink it to fit.
                NowPlayingTransport(showsModes: true, pitch: min(76, artSide / 4.32))
                    .transition(.opacity)
            }
        }
        .padding(.vertical, controls ? 8 : 0)
    }

    private var column: some View {
        VStack(spacing: 0) {
            NowPlayingGrabber(width: NowPlayingMetrics.phoneGrabber)
                .padding(.top, 2)
            NowPlayingTitleRow(dimsArtist: false, showsCircles: false)
                .padding(.top, 10)
            middle
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            NowPlayingBottomBar(isPad: false, pitch: NowPlayingMetrics.landscapeBottomPitch)
                .padding(.bottom, 2)
        }
    }

    @ViewBuilder
    private var middle: some View {
        switch app.nowPlayingPanel {
        case .artwork:
            VStack(spacing: 0) {
                Spacer(minLength: 0)
                NowPlayingScrubber()
                Spacer(minLength: 0)
                NowPlayingTransport(showsModes: true, pitch: NowPlayingMetrics.landscapeTransportPitch)
                Spacer(minLength: 0)
                NowPlayingVolume()
                Spacer(minLength: 0)
            }
            .transition(.opacity)
        case .lyrics:
            LyricsView(margin: 0)
                .transition(.opacity)
        case .queue:
            QueueView(margin: 0, wide: false)
                .transition(.opacity)
        }
    }
}

/// Wide iPad windows: the player column, centred alone or on the left of the lyrics / queue pane.
/// The artwork takes the height the controls leave.
struct NowPlayingPadLandscapeLayout: View {
    let width: CGFloat
    let namespace: Namespace.ID?

    @Environment(AppModel.self) private var app: AppModel
    @State private var columnHeight: CGFloat = 0
    @State private var controlsHeight: CGFloat = 0

    var body: some View {
        VStack(spacing: 0) {
            NowPlayingGrabber(width: NowPlayingMetrics.padGrabber)
                .padding(.top, 6)
            HStack(alignment: .top, spacing: NowPlayingMetrics.padSplitGap) {
                column
                    .frame(width: artSide)
                    .frame(maxHeight: .infinity)
                    .onGeometryChange(for: CGFloat.self) { (proxy: GeometryProxy) -> CGFloat in
                        proxy.size.height
                    } action: { (height: CGFloat) in
                        columnHeight = height
                    }
                pane
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .padding(.top, 8)
            NowPlayingBottomBar(isPad: true, pitch: NowPlayingMetrics.phoneBottomPitch)
                .padding(.top, 24)
                .padding(.bottom, 14)
        }
        .padding(.horizontal, NowPlayingMetrics.padMargin)
    }

    private var columnWidth: CGFloat {
        let available: CGFloat = max(200, width - 2 * NowPlayingMetrics.padMargin)
        if app.nowPlayingPanel == NowPlayingPanel.artwork {
            return min(NowPlayingMetrics.padColumn, available)
        }
        return min(NowPlayingMetrics.padColumn, (width * NowPlayingMetrics.padSplitFraction).rounded())
    }

    /// The artwork takes the height the controls leave, and the title, scrubber and transport take its width.
    private var artSide: CGFloat {
        guard columnHeight > 0, controlsHeight > 0 else { return columnWidth }
        return max(160, min(columnWidth, columnHeight - controlsHeight - 2 * NowPlayingPadLandscapeLayout.artworkGap))
    }

    private static let artworkGap: CGFloat = 12

    private var column: some View {
        VStack(spacing: 0) {
            NowPlayingArtwork(namespace: namespace, maxSide: artSide)
                .padding(.vertical, NowPlayingPadLandscapeLayout.artworkGap)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            VStack(spacing: 0) {
                NowPlayingTitleRow(dimsArtist: false, showsCircles: true, large: true)
                    .padding(.bottom, 8)
                // With the modes the row is 4.32 pitches wide; a narrow column shrinks it to fit.
                NowPlayingControlStack(showsModes: true, pitch: min(NowPlayingMetrics.padTransportPitch, artSide / 4.32))
            }
            .onGeometryChange(for: CGFloat.self) { (proxy: GeometryProxy) -> CGFloat in
                proxy.size.height
            } action: { (height: CGFloat) in
                controlsHeight = height
            }
        }
    }

    @ViewBuilder
    private var pane: some View {
        switch app.nowPlayingPanel {
        case .artwork:
            EmptyView()
        case .lyrics:
            LyricsView(margin: 0)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .transition(.opacity)
        case .queue:
            QueueView(margin: 0, wide: true)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .transition(.opacity)
        }
    }
}

// MARK: - Artwork

/// The current cover as a rounded square that takes the width it is offered; a music video keeps its 16:9 frame.
struct NowPlayingCoverImage: View {
    let radius: CGFloat
    let namespace: Namespace.ID?
    var pixels: Int = NowPlayingMetrics.coverPixels

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        if let namespace {
            base.matchedGeometryEffect(id: "nowPlayingCover", in: namespace)
        } else {
            base
        }
    }

    private var base: NowPlayingCover {
        NowPlayingCover(url: player.current?.artworkUrl, radius: radius, video: player.currentHasVideoFrame, pixels: pixels)
    }
}

/// A cover as a rounded square that takes the width it is offered; a music video's is 16:9 and fits the same space.
struct NowPlayingCover: View {
    let url: String?
    let radius: CGFloat
    var video: Bool = false
    var pixels: Int = NowPlayingMetrics.coverPixels

    var body: some View {
        Color.clear
            .aspectRatio(video ? 16.0 / 9.0 : 1, contentMode: .fit)
            .overlay {
                RemoteImage(url: url, pixels: pixels, video: video)
            }
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
    }
}

/// The big artwork; it shrinks while paused. A sideways drag skips to the next (left) or previous (right)
/// track: the title slides as in the mini player and the cover cross-fades.
struct NowPlayingArtwork: View {
    var namespace: Namespace.ID? = nil
    var maxSide: CGFloat = Theme.Size.nowPlayingArtwork + 160

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        // The paused cover is drawn scaled; its radius and shadow scale with it.
        let scale: CGFloat = player.isPlaying ? 1.0 : NowPlayingMetrics.pausedScale
        let shadow: CGFloat = player.isPlaying ? 24 : 14
        // The slot stays square; a music video's 16:9 cover is centred in it and is the frame the moving cover lands on.
        Color.clear
            .aspectRatio(1, contentMode: .fit)
            .overlay {
                // The reporter and the matched geometry sit on the container: during a cross-fade two covers exist at once.
                // With a namespace it is the stacked layout's, which gives way to the header.
                let reported = covers.modifier(NowPlayingCoverReporter(radius: Theme.Radius.nowPlayingArtwork * scale, shadow: shadow * scale, artworkPanel: namespace == nil ? nil : true))
                if let namespace {
                    reported.matchedGeometryEffect(id: "nowPlayingCover", in: namespace)
                } else {
                    reported
                }
            }
            .frame(maxWidth: maxSide, maxHeight: maxSide)
            .shadow(color: Color.black.opacity(0.3), radius: shadow, x: 0, y: shadow / 2)
            .scaleEffect(scale)
            .animation(.spring(duration: 0.45, bounce: 0.25), value: player.isPlaying)
            .contentShape(.rect)
            .nowPlayingTrackSwipe()
            .accessibilityHidden(true)
    }

    private var covers: some View {
        ZStack {
            NowPlayingCover(url: player.current?.artworkUrl, radius: Theme.Radius.nowPlayingArtwork, video: player.currentHasVideoFrame)
                // Keyed by the artwork: the next song of the same album leaves the cover still.
                .id(player.current?.artworkUrl ?? player.currentID ?? "")
                .transition(.opacity)
        }
        .animation(.easeInOut(duration: 0.3), value: player.current?.artworkUrl ?? player.currentID)
    }
}

extension View {
    /// A sideways drag here skips tracks through `NowPlayingSession.pager`; a downward one is left to the drag to close.
    func nowPlayingTrackSwipe() -> some View {
        modifier(NowPlayingTrackSwipe())
    }
}

private struct NowPlayingTrackSwipe: ViewModifier {
    @Environment(PlayerModel.self) private var player: PlayerModel
    /// Decided by the first movement of a drag and kept until the finger lifts.
    @State private var horizontal: Bool?
    /// The translation when the swipe was decided: the title follows from there, without a jump.
    @State private var startX: CGFloat = 0
    /// Also reset by a cancelled drag, which never reaches `onEnded`.
    @GestureState private var dragging: Bool = false

    func body(content: Content) -> some View {
        content
            .gesture(
                // Global: the whole player moves while it is dragged closed.
                DragGesture(minimumDistance: 12, coordinateSpace: .global)
                    .updating($dragging) { (_: DragGesture.Value, state: inout Bool, _: inout Transaction) in
                        state = true
                    }
                    .onChanged { (value: DragGesture.Value) in
                        if horizontal == nil {
                            horizontal = AppSettings.shared.isOn(BoolSetting.swipeThumbnail)
                                && abs(value.translation.width) > abs(value.translation.height) * 1.5
                            startX = value.translation.width
                        }
                        if horizontal == true {
                            NowPlayingSession.shared.pager.changed(value.translation.width - startX, player: player)
                        }
                    }
                    .onEnded { (value: DragGesture.Value) in
                        if horizontal == true {
                            NowPlayingSession.shared.pager.ended(value, player: player)
                        }
                    }
            )
            .onChange(of: dragging) { (_: Bool, now: Bool) in
                guard !now else { return }
                horizontal = nil
                NowPlayingSession.shared.pager.release()
            }
    }
}

// MARK: - Grabber, header, title

struct NowPlayingGrabber: View {
    let width: CGFloat

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        VStack(spacing: 4) {
            Button {
                app.closeNowPlaying()
            } label: {
                Capsule()
                    .fill(NowPlayingSession.shared.tint.opacity(0.4))
                    .frame(width: width, height: 5)
                    .padding(.vertical, 6)
                    .frame(maxWidth: .infinity)
                    .contentShape(.rect)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text("close"))
            // Under the grabber in every layout, so it can't be missed.
            NowPlayingConnectBanner()
        }
    }
}

/// Says plainly that Now Playing controls another device rather than this one, with a way back to this one.
struct NowPlayingConnectBanner: View {
    var body: some View {
        if let remote: ConnectDeviceRow = NowPlayingSession.shared.remoteDevice() {
            HStack(spacing: 8) {
                Image(systemName: NowPlayingRouteRow.remoteImage)
                    .accessibilityHidden(true)
                Text(ConnectKt.controllingText(deviceName: remote.name))
                    .lineLimit(1)
                Button("disconnect") {
                    ConnectKt.controlThisDevice()
                }
                .buttonStyle(.plain)
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .background(Capsule().fill(Color.white.opacity(0.2)))
            }
            .font(.subheadline.weight(.semibold))
            .padding(.leading, 12)
            .padding(.trailing, 4)
            .padding(.vertical, 4)
            .background(Capsule().fill(NowPlayingSession.shared.tint.opacity(0.25)))
            .transition(.opacity)
        }
    }
}

/// The 60 pt thumbnail with title, artist, star and menu shown above lyrics and the queue.
struct NowPlayingCompactHeader: View {
    let namespace: Namespace.ID?
    let showsCircles: Bool

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        HStack(spacing: 12) {
            // The reporter is inside the frame, so that the cover itself (16:9 for a music video) is where the moving cover lands.
            NowPlayingCoverImage(radius: 8, namespace: namespace, pixels: NowPlayingMetrics.thumbnailPixels)
                .modifier(NowPlayingCoverReporter(radius: 8, shadow: 8, artworkPanel: false))
                .shadow(color: Color.black.opacity(0.25), radius: 8, x: 0, y: 4)
                .frame(
                    width: Theme.Size.nowPlayingThumbnail * (player.currentHasVideoFrame ? 16.0 / 9.0 : 1),
                    height: Theme.Size.nowPlayingThumbnail
                )
                .accessibilityHidden(true)
            NowPlayingTitleRow(dimsArtist: true, showsCircles: showsCircles)
        }
    }
}

/// Title and artist (tap: "go to" menu) with the favourite toggle and the track menu.
struct NowPlayingTitleRow: View {
    var dimsArtist: Bool = false
    var showsCircles: Bool = false
    /// The bigger title and artist under the full-size artwork.
    var large: Bool = false

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        HStack(spacing: 0) {
            if large {
                // Under the artwork the title and artist skip tracks too, like the cover.
                NowPlayingTitleMenu(dimsArtist: dimsArtist, large: large)
                    .contentShape(.rect)
                    .nowPlayingTrackSwipe()
            } else {
                NowPlayingTitleMenu(dimsArtist: dimsArtist, large: large)
            }
            Spacer(minLength: 8)
            ListenTogetherBadge()
                .foregroundStyle(NowPlayingSession.shared.tint)
                .padding(.trailing, 6)
            if let track: PlayerTrack = player.current {
                NowPlayingFavouriteButton(trackID: track.id, showsCircle: showsCircles)
                NowPlayingMoreMenu(track: track, showsCircle: showsCircles)
            }
        }
        // The 40 pt hit targets overhang the margin so that the glyphs sit where the spec has them.
        .padding(.trailing, -6)
    }
}

struct NowPlayingTitleMenu: View {
    let dimsArtist: Bool
    var large: Bool = false

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        let pager: TrackPager = NowPlayingSession.shared.pager
        Group {
            if let track: PlayerTrack = player.current, track.albumId != nil || track.artistId != nil {
                // The menu's label is an empty area over the text: a menu hides the label it opens from.
                // Over the visible text only, so the menu opens beside the words and not mid-row.
                NowPlayingTitleLabels(dimsArtist: dimsArtist, large: large).overlay {
                    Menu {
                        destinations(track)
                    } label: {
                        Color.clear.contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(Text(verbatim: [player.title(of: track), player.subtitle(of: track)].compactMap { $0 }.joined(separator: ", ")))
                }
            } else {
                NowPlayingTitleLabels(dimsArtist: dimsArtist, large: large)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        // Only sideways: accents and descenders may still reach past the line.
        .padding(.vertical, 8)
        .clipped()
        .padding(.vertical, -8)
        .onGeometryChange(
            for: CGFloat.self,
            of: { (proxy: GeometryProxy) -> CGFloat in proxy.size.width },
            action: { (width: CGFloat) in pager.width = width }
        )
        .onChange(of: player.currentID) {
            pager.settle()
        }
    }

    @ViewBuilder
    private func destinations(_ track: PlayerTrack) -> some View {
        if let albumId: String = track.albumId {
            Button {
                app.open(Route.album(albumId))
            } label: {
                Text("view_album")
                Text(verbatim: track.album ?? "")
                Image(systemName: "square.stack")
            }
        }
        ArtistLinks(artists: PlaybackKt.itemOf(track: track).artists, fallbackId: track.artistId, fallbackName: track.artist, app: app)
    }
}

/// The title and artist, apart from the menu over them: a swipe's samples re-render these only.
private struct NowPlayingTitleLabels: View {
    let dimsArtist: Bool
    let large: Bool

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        labels(NowPlayingSession.shared.pager)
    }

    /// While the cover is swiped the labels slide as the mini player's do, the neighbour's following; only the
    /// title moves when the neighbour is by the same artist.
    private func labels(_ pager: TrackPager) -> some View {
        let offset: CGFloat = pager.offset
        let neighbour: PlayerTrack? = offset > 0 ? player.previousTrack : (offset < 0 ? player.nextTrack : nil)
        let side: CGFloat = offset > 0 ? -pager.width : pager.width
        let sameArtist: Bool = neighbour != nil && neighbour?.artist == player.current?.artist
        return ZStack(alignment: .leading) {
            lines(player.current, shift: offset, artistShift: sameArtist ? 0 : offset)
            if let neighbour {
                lines(neighbour, shift: offset + side, artistShift: sameArtist ? nil : offset + side)
            }
        }
        // Only a label whose text differs fades; after a swipe the neighbour is already in place.
        .animation(pager.committing ? nil : Animation.snappy(duration: 0.3), value: player.currentID)
        .dynamicTypeSize(...DynamicTypeSize.xxLarge)
    }

    /// `artistShift` nil: the artist line is left to the current track's.
    private func lines(_ track: PlayerTrack?, shift: CGFloat, artistShift: CGFloat?) -> some View {
        VStack(alignment: .leading, spacing: 1) {
            Text(verbatim: player.title(of: track))
                .font(titleFont)
                .foregroundStyle(Color.white)
                .lineLimit(1)
                .contentTransition(.opacity)
                .offset(x: shift)
            Text(verbatim: player.subtitle(of: track) ?? "")
                .font(large ? Font.title3 : Theme.Fonts.rowTitle)
                .foregroundStyle(Color.white.opacity(large ? 0.65 : (dimsArtist ? 0.5 : 1.0)))
                .lineLimit(1)
                .contentTransition(.opacity)
                .offset(x: artistShift ?? 0)
                .opacity(artistShift == nil ? 0 : 1)
        }
    }

    private var titleFont: Font {
        if !large {
            return Theme.Fonts.headline
        }
        return NowPlayingMetrics.isPad ? Theme.Fonts.sectionHeader : Font.title3.bold()
    }
}

struct NowPlayingFavouriteButton: View {
    let trackID: String
    let showsCircle: Bool

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        let liked: Bool = player.isFavourite(trackID)
        let label: LocalizedStringKey = liked ? "action_remove_like" : "action_like"
        Button {
            if let track: PlayerTrack = player.current, track.id == trackID {
                player.toggleFavourite(PlaybackKt.itemOf(track: track))
            }
        } label: {
            Image(systemName: liked ? "star.fill" : "star")
                .font(.system(size: showsCircle ? 13 : 17, weight: .semibold))
                .contentTransition(.symbolEffect(.replace))
                .frame(width: NowPlayingMetrics.circleButton, height: NowPlayingMetrics.circleButton)
                .background {
                    Circle().fill(Color.white.opacity(showsCircle ? 0.15 : 0.0))
                }
                .frame(width: NowPlayingMetrics.hitTarget, height: NowPlayingMetrics.hitTarget)
                .contentShape(.rect)
        }
        .buttonStyle(NowPlayingPressStyle(halo: 0))
        .accessibilityLabel(Text(label))
    }
}

/// The ellipsis: the shared song actions that the player does not show elsewhere, plus its own (lyrics, details, sleep timer).
struct NowPlayingMoreMenu: View {
    let track: PlayerTrack
    let showsCircle: Bool

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.systemColorScheme) private var systemColorScheme: ColorScheme

    var body: some View {
        let item: Item = PlaybackKt.itemOf(track: track)
        let timerActive: Bool = NowPlayingSession.shared.isSleepTimerActive
        Menu {
            ItemMenu(item: item, app: app, player: player, inNowPlaying: true)
            Section {
                Button {
                    NowPlayingSession.shared.showPanel(NowPlayingPanel.lyrics, app: app)
                } label: {
                    Label("lyrics", systemImage: "quote.bubble")
                }
                Button {
                    NowPlayingSession.shared.showDetails = true
                } label: {
                    Label("details", systemImage: "info.circle")
                }
                Button {
                    ItemActions.shareLyrics(item, app: app)
                } label: {
                    Label("share_lyrics", systemImage: "quote.bubble")
                }
                Button {
                    NowPlayingSession.shared.showSleepTimer = true
                } label: {
                    Text("sleep_timer")
                    if let remaining: String = NowPlayingSleepSheet.remainingShort() {
                        Text(verbatim: remaining)
                    }
                    Image(systemName: timerActive ? "moon.zzz.fill" : "moon.zzz")
                }
                Button {
                    NowPlayingSession.shared.showSpeed = true
                } label: {
                    Text("speed")
                    if player.speed != 1 && !player.isGuest {
                        Text(verbatim: NowPlayingSpeedSheet.label(player.speed))
                    }
                    Image(systemName: "gauge.with.dots.needle.67percent")
                }
                // The Listen Together host sets the speed.
                .disabled(player.isGuest)
                if player.mayHaveTracklist || player.tracklist != nil {
                    Button {
                        NowPlayingSession.shared.showTracklist = true
                    } label: {
                        Label("tracklist", systemImage: "list.number")
                    }
                }
                if VersionsKt.hasVersions(track: track) {
                    Button {
                        NowPlayingSession.shared.showVersions = true
                    } label: {
                        Label("versions", systemImage: "square.stack")
                    }
                }
                if CommentsKt.hasComments(track: track) {
                    Button {
                        NowPlayingSession.shared.showComments = true
                    } label: {
                        Label("comments", systemImage: "text.bubble")
                    }
                }
            }
        } label: {
            Image(systemName: "ellipsis")
                .font(.system(size: showsCircle ? 13 : 17, weight: .bold))
                .foregroundStyle(Color.white)
                .frame(width: NowPlayingMetrics.circleButton, height: NowPlayingMetrics.circleButton)
                .background {
                    Circle().fill(Color.white.opacity(showsCircle ? 0.15 : 0.0))
                }
                .frame(width: NowPlayingMetrics.hitTarget, height: NowPlayingMetrics.hitTarget)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("more_options"))
        // On iPad the sleep timer opens from this button; Phone keeps the sheet.
        .popover(isPresented: sleepPopover) {
            NowPlayingSleepSheet()
                .frame(minWidth: 320, minHeight: 440)
                .foregroundStyle(Color.primary)
                .preferredColorScheme(systemColorScheme)
                .presentationCompactAdaptation(.popover)
        }
    }

    private var sleepPopover: Binding<Bool> {
        Binding<Bool>(
            // Built while closed too: the iPad mini player's own popover shows the timer then.
            get: { app.showNowPlaying && NowPlayingMetrics.isPad && NowPlayingSession.shared.showSleepTimer },
            set: { NowPlayingSession.shared.showSleepTimer = $0 }
        )
    }
}

// MARK: - Controls

/// Press feedback for the chrome-less player buttons: the glyph dips and, for transport, a halo shows.
struct NowPlayingPressStyle: ButtonStyle {
    let halo: CGFloat

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background {
                Circle()
                    .fill(Color.white.opacity(configuration.isPressed ? 0.16 : 0.0))
                    .frame(width: halo, height: halo)
            }
            .scaleEffect(configuration.isPressed ? 0.86 : 1.0)
            .animation(.spring(duration: 0.25, bounce: 0.4), value: configuration.isPressed)
    }
}

/// A 7 pt capsule track with a flat-ended fill and no thumb; dragging anywhere on it moves the value
/// relative to where it was, and the track thickens while dragged.
struct NowPlayingBar: View {
    /// 0...1
    let value: Double
    let fill: Color
    let track: Color
    /// Where songs inside the track start, 0...1, shown as gaps in the bar.
    var marks: [Double] = []
    let onDrag: (Double) -> Void
    let onEnded: (Double) -> Void
    /// A drag the system cancelled (Control Center, a call) ends without `onEnded`.
    var onCancel: () -> Void = {}

    /// Unlike `dragOrigin`, also reset by a cancelled drag.
    @GestureState private var isDragging: Bool = false
    /// Where the running drag began; nil once it has ended.
    @State private var dragOrigin: CGPoint?
    @State private var startValue: Double = 0

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .leading) {
                Rectangle().fill(track)
                Rectangle()
                    .fill(fill)
                    .frame(width: proxy.size.width * CGFloat(min(1, max(0, value))))
                ForEach(marks.indices, id: \.self) { (index: Int) in
                    Rectangle()
                        .fill(Color.black.opacity(0.5))
                        .frame(width: 1.5)
                        .offset(x: proxy.size.width * CGFloat(marks[index]))
                }
            }
            .frame(height: isDragging ? NowPlayingMetrics.barDragHeight : Theme.Size.sliderTrack)
            .clipShape(Capsule())
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(.rect)
            .gesture(drag(width: max(proxy.size.width, 1)))
        }
        .frame(height: NowPlayingMetrics.barHitHeight)
        .animation(.spring(duration: 0.25), value: isDragging)
        .onChange(of: isDragging) { (_: Bool, now: Bool) in
            if !now && dragOrigin != nil {
                dragOrigin = nil
                onCancel()
            }
        }
    }

    private func drag(width: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .updating($isDragging) { (_: DragGesture.Value, state: inout Bool, _: inout Transaction) in
                state = true
            }
            .onChanged { gesture in
                if dragOrigin != gesture.startLocation {
                    dragOrigin = gesture.startLocation
                    startValue = min(1, max(0, value))
                }
                onDrag(moved(by: gesture.translation.width, width: width))
            }
            .onEnded { gesture in
                onEnded(moved(by: gesture.translation.width, width: width))
                dragOrigin = nil
            }
    }

    private func moved(by translation: CGFloat, width: CGFloat) -> Double {
        min(1, max(0, startValue + Double(translation / width)))
    }
}

/// Scrubber with elapsed / remaining times. Reads `player.state`, so it redraws as the position advances.
struct NowPlayingScrubber: View {
    @Environment(PlayerModel.self) private var player: PlayerModel
    /// The fraction under the finger while scrubbing.
    @State private var scrub: Double?
    /// The fraction a seek was released at, shown until the player reports a position near it:
    /// the old position would flash in between.
    @State private var seeking: Double?

    /// Where the songs inside a long video start, as shares of its length.
    private func songMarks(_ duration: Double) -> [Double] {
        guard player.state.durationSeconds > 0 else { return [] }
        return player.songStarts
            .filter { (start: Double) -> Bool in start > 0 && start < duration }
            .map { (start: Double) -> Double in start / duration }
    }

    var body: some View {
        let duration: Double = max(player.state.durationSeconds, 1)
        // While the length is unknown (a track loading) the bar stays empty, not full.
        let live: Double = player.state.durationSeconds > 0 ? min(1, max(0, player.state.positionSeconds / duration)) : 0
        let fraction: Double = scrub ?? seeking ?? live
        let tint: Color = NowPlayingSession.shared.tint
        VStack(spacing: 2) {
            NowPlayingBar(
                value: fraction,
                fill: Color.white,
                track: Color.white.opacity(0.3),
                marks: songMarks(duration),
                onDrag: { (value: Double) in
                    scrub = value
                    NowPlayingSession.shared.wake()
                },
                onEnded: { (value: Double) in
                    seeking = value
                    player.seek(to: value * duration)
                    scrub = nil
                },
                onCancel: {
                    scrub = nil
                }
            )
            // A Listen Together guest follows the host's position.
            .allowsHitTesting(!player.isGuest)
            .onChange(of: scrub ?? seeking) { (_: Double?, held: Double?) in
                NowPlayingSession.shared.scrubSeconds = held.map { (value: Double) -> Double in value * duration }
            }
            .onDisappear {
                NowPlayingSession.shared.scrubSeconds = nil
            }
            .onChange(of: live) { (_: Double, now: Double) in
                if let target: Double = seeking, abs(now - target) * duration < 2 {
                    seeking = nil
                }
            }
            .task(id: seeking) {
                guard seeking != nil else { return }
                try? await Task.sleep(for: .milliseconds(1500))
                if !Task.isCancelled {
                    seeking = nil
                }
            }
            HStack {
                Text(verbatim: Theme.time(fraction * duration))
                Spacer()
                // A guest's speed is the host's plus drift correction, which would flicker here.
                if player.speed != 1 && !player.isGuest {
                    Text(verbatim: NowPlayingSpeedSheet.label(player.speed))
                        .padding(.horizontal, 6)
                        .background(Capsule().fill(Color.white.opacity(0.15)))
                    Spacer()
                }
                Text(verbatim: "-" + Theme.time(duration - fraction * duration))
            }
            .font(NowPlayingMetrics.timeFont)
            .dynamicTypeSize(...DynamicTypeSize.xxLarge)
            .foregroundStyle(tint.opacity(scrub == nil ? 0.65 : 1.0))
            if let error: String = player.state.error {
                Text(verbatim: error)
                    .font(Theme.Fonts.footnote)
                    .multilineTextAlignment(.center)
                    .padding(.top, 4)
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text("playback_position"))
        .accessibilityValue(Text(verbatim: player.state.durationSeconds > 0 ? Theme.time(fraction * duration) + " / " + Theme.time(duration) : Theme.time(0)))
        .accessibilityAdjustableAction { (direction: AccessibilityAdjustmentDirection) in
            guard !player.isGuest, player.state.durationSeconds > 0 else { return }
            let step: Double
            switch direction {
            case .increment:
                step = 10
            case .decrement:
                step = -10
            @unknown default:
                return
            }
            let target: Double = min(duration, max(0, fraction * duration + step))
            seeking = target / duration
            player.seek(to: target)
        }
    }
}

/// Previous, play / pause, next; with shuffle and repeat at the ends.
struct NowPlayingTransport: View {
    var showsModes: Bool = false
    var pitch: CGFloat = NowPlayingMetrics.phoneTransportPitch

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        HStack(spacing: 0) {
            if showsModes {
                modeButton(systemImage: "shuffle", isOn: player.shuffle, label: "shuffle") {
                    player.toggleShuffle()
                }
            }
            skipButton(systemImage: "backward.fill", label: "previous") {
                player.previous()
            }
            playButton
            skipButton(systemImage: "forward.fill", label: "next") {
                player.next()
            }
            if showsModes {
                modeButton(systemImage: repeatSymbol, isOn: player.repeatMode != RepeatMode.off, label: "repeat") {
                    player.cycleRepeatMode()
                }
                .accessibilityValue(Text(NowPlayingTransport.repeatValue(player.repeatMode)))
            }
        }
        .frame(maxWidth: .infinity)
    }

    private var repeatSymbol: String {
        player.repeatMode == RepeatMode.one ? "repeat.1" : "repeat"
    }

    static func repeatValue(_ mode: RepeatMode) -> LocalizedStringKey {
        switch mode {
        case .one: return "repeat_mode_one"
        case .all: return "repeat_mode_all"
        default: return "repeat_mode_off"
        }
    }

    private var playButton: some View {
        let label: LocalizedStringKey = PlayPauseButton.label(player)
        return Button {
            player.togglePlayPause()
        } label: {
            ZStack {
                if player.isLoading && !player.isGuest {
                    ProgressView()
                        .controlSize(.large)
                        .tint(Color.white)
                } else {
                    Image(systemName: PlayPauseButton.symbol(player))
                        .font(.system(size: 44, weight: .bold))
                        .contentTransition(.symbolEffect(.replace))
                }
            }
            .frame(width: pitch, height: NowPlayingMetrics.transportHeight)
            .contentShape(.rect)
        }
        .buttonStyle(NowPlayingPressStyle(halo: 84))
        .accessibilityLabel(Text(label))
    }

    private func skipButton(systemImage: String, label: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: 30))
                .frame(width: pitch, height: NowPlayingMetrics.transportHeight)
                .contentShape(.rect)
        }
        .buttonStyle(NowPlayingPressStyle(halo: 76))
        .accessibilityLabel(Text(label))
        .disabled(player.isGuest)
        .opacity(player.isGuest ? 0.5 : 1)
    }

    private func modeButton(systemImage: String, isOn: Bool, label: LocalizedStringKey, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemImage)
                .font(.system(size: 20, weight: .medium))
                .foregroundStyle(Color.white.opacity(isOn ? 1.0 : 0.45))
                .frame(width: min(67, pitch * 0.66), height: NowPlayingMetrics.transportHeight)
                .contentShape(.rect)
        }
        .buttonStyle(NowPlayingPressStyle(halo: 52))
        .accessibilityLabel(Text(label))
        .accessibilityAddTraits(isOn ? AccessibilityTraits.isSelected : AccessibilityTraits())
        .disabled(player.isGuest)
        .opacity(player.isGuest ? 0.5 : 1)
    }
}

/// Scrubber, transport and volume at the measured distances; identical in every stacked variant.
struct NowPlayingControlStack: View {
    var showsModes: Bool = false
    var pitch: CGFloat = NowPlayingMetrics.phoneTransportPitch

    var body: some View {
        VStack(spacing: 0) {
            NowPlayingScrubber()
            NowPlayingTransport(showsModes: showsModes, pitch: pitch)
                .padding(.top, NowPlayingMetrics.isPad ? 20 : 16)
            NowPlayingVolume()
                .padding(.top, 24)
        }
    }
}

/// The system volume, or the Connect device's while one plays; the end glyphs jump to the limits.
struct NowPlayingVolume: View {
    @Environment(PlayerModel.self) private var player: PlayerModel
    /// The level under the finger, until the system or the remote device reports it.
    @State private var dragLevel: Double?
    /// While the finger is on the bar, the level it set is kept however long it rests.
    @State private var dragging: Bool = false

    var body: some View {
        let session: NowPlayingSession = NowPlayingSession.shared
        let remote: ConnectDeviceRow? = session.remoteDevice()
        let level: Double = dragLevel ?? remote.map { (device: ConnectDeviceRow) -> Double in Double(device.volume) } ?? session.volume
        HStack(spacing: 10) {
            endButton(systemImage: "speaker.fill", target: 0, remote: remote)
                .frame(width: 15, alignment: .leading)
            NowPlayingBar(
                value: level,
                fill: Color.white.opacity(0.6),
                track: Color.white.opacity(0.22),
                onDrag: { (value: Double) in
                    dragging = true
                    set(value, remote: remote)
                },
                onEnded: { (value: Double) in
                    dragging = false
                    set(value, remote: remote)
                    finish(remote: remote)
                },
                onCancel: {
                    dragging = false
                    finish(remote: remote)
                }
            )
            endButton(systemImage: "speaker.wave.3.fill", target: 1, remote: remote)
                .frame(width: 26, alignment: .trailing)
        }
        .background {
            SystemVolumeView()
                .frame(width: 1, height: 1)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text("volume"))
        .accessibilityValue(Text(verbatim: String(Int((level * 100).rounded())) + " %"))
        .accessibilityAdjustableAction { (direction: AccessibilityAdjustmentDirection) in
            switch direction {
            case .increment:
                set(min(1, level + 0.0625), remote: remote)
                finish(remote: remote)
            case .decrement:
                set(max(0, level - 0.0625), remote: remote)
                finish(remote: remote)
            @unknown default:
                break
            }
        }
        // A remote device's report is debounced; its old level would flash in between.
        .task(id: dragging ? nil : dragLevel) {
            guard !dragging, dragLevel != nil else { return }
            try? await Task.sleep(for: .milliseconds(1500))
            if !Task.isCancelled {
                dragLevel = nil
            }
        }
    }

    private func set(_ value: Double, remote: ConnectDeviceRow?) {
        // Whole percents, so that a remote device gets a command per step rather than per frame.
        let next: Double = (value * 100).rounded() / 100
        guard next != dragLevel else { return }
        dragLevel = next
        NowPlayingSession.shared.setVolume(next, remote: remote)
    }

    private func finish(remote: ConnectDeviceRow?) {
        guard remote == nil else { return }
        NowPlayingSession.shared.refreshSystemVolume()
        // A linked device may have lowered the player's own level; setting the volume here brings it back
        // to full. A Listen Together guest keeps the host's level.
        if ListenTogetherModel.shared.state?.isGuest != true {
            IosPlayerController.shared.setVolume(volume: 1)
        }
    }

    private func endButton(systemImage: String, target: Double, remote: ConnectDeviceRow?) -> some View {
        Button {
            withAnimation(.spring(duration: 0.3)) {
                set(target, remote: remote)
            }
            finish(remote: remote)
        } label: {
            Image(systemName: systemImage)
                .font(.system(size: 15))
                .frame(height: NowPlayingMetrics.barHitHeight)
                .contentShape(.rect)
        }
        .buttonStyle(NowPlayingPressStyle(halo: 0))
    }
}

// MARK: - Bottom bar

/// Lyrics toggle, output route, queue toggle. iPhone: three centred slots with the route name under
/// the middle one; iPad: route at the leading edge, toggles trailing.
struct NowPlayingBottomBar: View {
    let isPad: Bool
    var pitch: CGFloat = NowPlayingMetrics.phoneBottomPitch

    var body: some View {
        if isPad {
            HStack(spacing: 15) {
                NowPlayingRouteButton(inline: true)
                Spacer(minLength: 0)
                lyricsToggle
                queueToggle
            }
        } else {
            HStack(alignment: .top, spacing: 0) {
                lyricsToggle.frame(width: pitch)
                NowPlayingRouteButton(inline: false).frame(width: pitch)
                queueToggle.frame(width: pitch)
            }
            .frame(maxWidth: .infinity)
        }
    }

    private var lyricsToggle: NowPlayingPanelToggle {
        NowPlayingPanelToggle(panel: NowPlayingPanel.lyrics, systemImage: "quote.bubble", activeImage: "quote.bubble.fill", label: "lyrics")
    }

    private var queueToggle: NowPlayingPanelToggle {
        NowPlayingPanelToggle(panel: NowPlayingPanel.queue, systemImage: "list.bullet", activeImage: "list.bullet", label: "queue")
    }
}

/// Shows its panel; tapping it while active returns to the artwork.
struct NowPlayingPanelToggle: View {
    let panel: NowPlayingPanel
    let systemImage: String
    let activeImage: String
    let label: LocalizedStringKey

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        let isOn: Bool = app.nowPlayingPanel == panel
        let session: NowPlayingSession = NowPlayingSession.shared
        Button {
            session.showPanel(isOn ? NowPlayingPanel.artwork : panel, app: app)
        } label: {
            Image(systemName: isOn ? activeImage : systemImage)
                .font(.system(size: 21, weight: .medium))
                .foregroundStyle(isOn ? session.knockout : session.tint)
                .frame(width: NowPlayingMetrics.toggle, height: NowPlayingMetrics.toggle)
                .background {
                    Circle().fill(isOn ? session.tint : Color.clear)
                }
                .contentShape(.rect)
        }
        .buttonStyle(NowPlayingPressStyle(halo: 0))
        .accessibilityLabel(Text(label))
        .accessibilityAddTraits(isOn ? AccessibilityTraits.isSelected : AccessibilityTraits())
    }
}

struct NowPlayingRouteButton: View {
    let inline: Bool

    @Environment(PlayerModel.self) private var player: PlayerModel
    @State private var showPicker: Bool = false

    var body: some View {
        Button {
            showPicker = true
        } label: {
            content
                .dynamicTypeSize(...DynamicTypeSize.xxLarge)
                .foregroundStyle(NowPlayingSession.shared.tint)
                .contentShape(.rect)
        }
        .buttonStyle(NowPlayingPressStyle(halo: 0))
        .popover(isPresented: $showPicker) {
            NowPlayingRoutePicker()
                .environment(player)
                .presentationCompactAdaptation(.popover)
                .presentationBackground(NowPlayingSession.shared.knockout.opacity(0.8))
        }
    }

    @ViewBuilder
    private var content: some View {
        let session: NowPlayingSession = NowPlayingSession.shared
        let remote: ConnectDeviceRow? = session.remoteDevice()
        let name: String = remote?.name ?? session.outputName
        let systemImage: String = remote == nil ? session.outputImage : NowPlayingRouteRow.remoteImage
        if inline {
            HStack(spacing: 10) {
                Image(systemName: systemImage)
                    .font(.system(size: 21, weight: .medium))
                Text(verbatim: name)
                    .font(Theme.Fonts.time)
            }
            .frame(height: NowPlayingMetrics.toggle)
        } else {
            VStack(spacing: -4) {
                Image(systemName: systemImage)
                    .font(.system(size: 21, weight: .medium))
                    .frame(height: NowPlayingMetrics.toggle)
                Text(verbatim: name)
                    .font(Font.caption)
                    .lineLimit(1)
                    .frame(maxWidth: NowPlayingMetrics.phoneBottomPitch)
            }
        }
    }
}

/// The output picker: the track, this device (with the system's AirPlay and Bluetooth routes) and the
/// linked Connect devices that are online as 48 pt capsules. The selected row shows the volume of where
/// the music plays and a sideways drag on it sets that volume.
struct NowPlayingRoutePicker: View {
    @Environment(PlayerModel.self) private var player: PlayerModel
    /// The level under the finger, then the level released at until a remote device reports it.
    @State private var dragLevel: Double?
    /// Decided by the first movement of a drag and kept until the finger lifts.
    @State private var dragAxis: Axis?
    /// Where the drag that chose `dragAxis` began; a cancelled drag never reaches `onEnded`.
    @State private var dragOrigin: CGPoint?
    @State private var startLevel: Double = 0
    /// Unlike `dragAxis`, also reset by a cancelled drag.
    @GestureState private var isDragging: Bool = false

    var body: some View {
        let session: NowPlayingSession = NowPlayingSession.shared
        let remote: ConnectDeviceRow? = session.remoteDevice()
        let online: [ConnectDeviceRow] = session.devices.filter { (device: ConnectDeviceRow) -> Bool in device.linked && device.online }
        let level: Double = dragLevel ?? remote.map { (device: ConnectDeviceRow) -> Double in Double(device.volume) } ?? session.volume
        VStack(alignment: .leading, spacing: 0) {
            header
            VStack(spacing: 10) {
                Button {
                    if remote != nil {
                        ConnectKt.selectThisDevice()
                    } else {
                        session.showSystemRoutes()
                    }
                } label: {
                    NowPlayingRouteRow(
                        name: session.outputName,
                        systemImage: session.outputImage,
                        isSelected: remote == nil,
                        level: level
                    )
                }
                .buttonStyle(.plain)
                .overlay(alignment: .trailing) {
                    SystemRoutePicker()
                        .frame(width: 44, height: NowPlayingMetrics.routeRowHeight)
                        // Left of the row's checkmark.
                        .padding(.trailing, remote == nil ? 40 : 6)
                        // While this device plays the whole row opens the list and the glyph must not take the drag.
                        .allowsHitTesting(remote != nil || session.routeListUnreachable)
                }
                .modifier(volumeControl(isActive: remote == nil, remote: nil, level: level))
                .contextMenu {
                    if session.ownGroupId != nil {
                        Button(role: .destructive) {
                            ConnectKt.leaveGroup()
                        } label: {
                            Label("connect_leave_group", systemImage: "minus.circle")
                        }
                        syncOffsetMenu(deviceId: nil, current: session.ownSyncOffsetMs)
                    }
                }
                ForEach(online, id: \.id) { (device: ConnectDeviceRow) in
                    Button {
                        if !device.isTarget {
                            ConnectKt.selectDevice(deviceId: device.id)
                        }
                    } label: {
                        NowPlayingRouteRow(
                            name: device.name,
                            systemImage: NowPlayingRouteRow.remoteImage,
                            isSelected: device.isTarget,
                            level: level,
                            subtitle: subtitle(of: device)
                        )
                    }
                    .buttonStyle(.plain)
                    .modifier(volumeControl(isActive: device.isTarget, remote: device, level: level))
                    .contextMenu {
                        deviceMenu(device)
                    }
                }
            }
            .animation(.snappy, value: remote?.id)
            .padding(.top, 34)
        }
        .padding(14)
        .frame(width: NowPlayingMetrics.routePickerWidth)
        .foregroundStyle(Color.white)
        .background {
            SystemVolumeView()
                .frame(width: 1, height: 1)
        }
        .onAppear {
            session.refreshSystemVolume()
            // A linked device may have lowered the player's own level, which the row does not show.
            if remote == nil && ListenTogetherModel.shared.state?.isGuest != true {
                IosPlayerController.shared.setVolume(volume: 1)
            }
        }
        // A remote device's report is debounced; its old level would flash in between.
        .task(id: isDragging ? nil : dragLevel) {
            guard !isDragging && dragLevel != nil else { return }
            try? await Task.sleep(for: .milliseconds(1500))
            if !Task.isCancelled {
                dragLevel = nil
            }
        }
        .onChange(of: remote?.volume) {
            // A report sent during the drag can arrive after it with a level in between.
            if !isDragging, let reported: Float = remote?.volume, let released: Double = dragLevel, abs(Double(reported) - released) < 0.011 {
                dragLevel = nil
            }
        }
    }

    /// What the device plays, or that it is in this device's synced group.
    private func subtitle(of device: ConnectDeviceRow) -> String? {
        if let group: String = device.groupId, group == NowPlayingSession.shared.ownGroupId {
            return String(localized: "connect_group")
        }
        guard let title: String = device.trackTitle else { return nil }
        guard let artist: String = device.trackArtist, !artist.isEmpty else { return title }
        return title + " · " + artist
    }

    /// A long press on a device: its own play / pause and skip, copying what plays here to it, and syncing.
    @ViewBuilder
    private func deviceMenu(_ device: ConnectDeviceRow) -> some View {
        if !device.isTarget {
            Button {
                ConnectKt.controlDevice(deviceId: device.id)
            } label: {
                Label("connect_open_remote", systemImage: "slider.horizontal.3")
            }
        }
        if device.trackTitle != nil {
            Button {
                ConnectKt.togglePlayPauseOn(deviceId: device.id)
            } label: {
                Label(LocalizedStringKey(device.isPlaying ? "pause" : "play"), systemImage: device.isPlaying ? "pause.fill" : "play.fill")
            }
            Button {
                ConnectKt.nextOn(deviceId: device.id)
            } label: {
                Label("next", systemImage: "forward.fill")
            }
        }
        if remoteIsNone && player.hasTrack {
            Button {
                ConnectKt.sendPlaybackTo(deviceId: device.id)
            } label: {
                Label(String(format: String(localized: "connect_copy_to"), device.name), systemImage: "plus.square.on.square")
            }
        }
        if let group: String = device.groupId, group == NowPlayingSession.shared.ownGroupId {
            Button(role: .destructive) {
                ConnectKt.removeFromGroup(deviceId: device.id)
            } label: {
                Label("connect_remove_from_group", systemImage: "minus.circle")
            }
            syncOffsetMenu(deviceId: device.id, current: device.syncOffsetMs)
        } else {
            Button {
                ConnectKt.syncWith(deviceId: device.id)
            } label: {
                Label("connect_sync_with", systemImage: "link")
            }
        }
    }

    /// Copying only makes sense while this device plays itself.
    private var remoteIsNone: Bool {
        NowPlayingSession.shared.remoteDevice() == nil
    }

    /// How far ahead a device plays in a synced group, to make up for output latency such as Bluetooth.
    private func syncOffsetMenu(deviceId: String?, current: Int32) -> some View {
        let limit: Int32 = ConnectKt.MAX_SYNC_OFFSET_MS
        let choices: [Int32] = Array(Set(Array(stride(from: -limit, through: limit, by: 50)) + [current])).sorted()
        return Menu {
            Picker(
                selection: Binding<Int32>(
                    get: { current },
                    set: { (value: Int32) in ConnectKt.setSyncOffset(deviceId: deviceId, offsetMs: value) }
                )
            ) {
                ForEach(choices, id: \.self) { (ms: Int32) in
                    Text(verbatim: (ms > 0 ? "+" : "") + String(ms) + " ms").tag(ms)
                }
            } label: {
                EmptyView()
            }
        } label: {
            Label(String(format: String(localized: "connect_sync_offset"), current), systemImage: "timer")
        }
    }

    private func volumeControl(isActive: Bool, remote: ConnectDeviceRow?, level: Double) -> some ViewModifier {
        NowPlayingVolumeDrag(
            isActive: isActive,
            level: level,
            gesture: volumeDrag(remote: remote, level: level),
            adjust: { (value: Double) in
                dragLevel = value
                NowPlayingSession.shared.setVolume(value, remote: remote)
            }
        )
    }

    private func volumeDrag(remote: ConnectDeviceRow?, level: Double) -> some Gesture {
        DragGesture(minimumDistance: 10)
            .updating($isDragging) { (_: DragGesture.Value, state: inout Bool, _: inout Transaction) in
                state = true
            }
            .onChanged { (value: DragGesture.Value) in
                if dragAxis == nil || dragOrigin != value.startLocation {
                    dragOrigin = value.startLocation
                    let horizontal: Bool = abs(value.translation.width) > abs(value.translation.height)
                    dragAxis = horizontal ? Axis.horizontal : Axis.vertical
                    startLevel = level
                }
                guard dragAxis == Axis.horizontal else { return }
                let raw: Double = min(1, max(0, startLevel + Double(value.translation.width / NowPlayingMetrics.routeRowWidth)))
                // Whole percents, so that a remote device gets a command per step rather than per frame.
                let next: Double = (raw * 100).rounded() / 100
                guard next != dragLevel else { return }
                dragLevel = next
                NowPlayingSession.shared.setVolume(next, remote: remote)
            }
            .onEnded { (_: DragGesture.Value) in
                let horizontal: Bool = dragAxis == Axis.horizontal
                dragAxis = nil
                if horizontal {
                    finishVolumeChange(remote: remote)
                }
            }
    }

    private func finishVolumeChange(remote: ConnectDeviceRow?) {
        guard remote == nil else { return }
        dragLevel = nil
        NowPlayingSession.shared.refreshSystemVolume()
        // A linked device may have lowered the player's own level; setting it here brings it back to full.
        // A Listen Together guest keeps the host's level.
        if ListenTogetherModel.shared.state?.isGuest != true {
            IosPlayerController.shared.setVolume(volume: 1)
        }
    }

    private var header: some View {
        HStack(spacing: 9) {
            Artwork(url: player.current?.artworkUrl, size: NowPlayingMetrics.routeThumbnail, radius: 8, video: player.currentHasVideoFrame)
            VStack(alignment: .leading, spacing: 1) {
                Text(verbatim: player.current?.title ?? "")
                    .font(Theme.Fonts.headline)
                    .lineLimit(1)
                Text(verbatim: player.current?.artist ?? "")
                    .font(Theme.Fonts.rowTitle)
                    .lineLimit(1)
            }
            Spacer(minLength: 8)
            Image(systemName: "waveform")
                .font(.system(size: 20))
                .foregroundStyle(Color.white.opacity(0.5))
                .symbolEffect(.variableColor.iterative, isActive: player.isPlaying)
        }
    }
}

/// The volume drag of the selected output row. High priority, so it wins over the row's tap.
struct NowPlayingVolumeDrag<Drag: Gesture>: ViewModifier {
    let isActive: Bool
    let level: Double
    let gesture: Drag
    /// Sets the level a VoiceOver swipe steps to.
    let adjust: (Double) -> Void

    @ViewBuilder
    func body(content: Content) -> some View {
        if isActive {
            content
                .highPriorityGesture(gesture)
                .accessibilityValue(Text(verbatim: String(Int((level * 100).rounded())) + " %"))
                .accessibilityAdjustableAction { (direction: AccessibilityAdjustmentDirection) in
                    switch direction {
                    case .increment:
                        adjust(min(1, level + 0.0625))
                    case .decrement:
                        adjust(max(0, level - 0.0625))
                    @unknown default:
                        break
                    }
                }
        } else {
            content
        }
    }
}

/// The system's own output menu (AirPlay, Bluetooth, the speaker) behind its AirPlay glyph; the
/// session also opens it for a tap on the row.
private struct SystemRoutePicker: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let view: AVRoutePickerView = AVRoutePickerView()
        view.prioritizesVideoDevices = false
        view.tintColor = UIColor.white
        view.activeTintColor = UIColor.white
        NowPlayingSession.shared.routePicker = view
        return view
    }

    func updateUIView(_ view: AVRoutePickerView, context: Context) {}
}

/// The system volume view whose slider sets the system volume. Nearly transparent rather than hidden or
/// detached: those show the system's volume HUD or ignore the slider.
struct SystemVolumeView: UIViewRepresentable {
    func makeUIView(context: Context) -> MPVolumeView {
        let view: MPVolumeView = MPVolumeView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
        view.alpha = 0.01
        view.isUserInteractionEnabled = false
        NowPlayingSession.shared.volumeViews.add(view)
        return view
    }

    func updateUIView(_ view: MPVolumeView, context: Context) {}
}

struct NowPlayingRouteRow: View {
    static let thisDeviceName: String = UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : "iPhone"
    static let thisDeviceImage: String = UIDevice.current.userInterfaceIdiom == .pad ? "ipad" : "iphone"
    static let remoteImage: String = "hifispeaker"

    let name: String
    let systemImage: String
    let isSelected: Bool
    /// The output's volume, 0...1; drawn as a fill on the selected row.
    var level: Double = 0
    /// For a Connect device: what it plays.
    var subtitle: String?

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: systemImage)
                .font(.system(size: 17))
                .frame(width: 24)
            VStack(alignment: .leading, spacing: 0) {
                Text(verbatim: name)
                    .font(isSelected ? Font.body.weight(.medium) : Font.body)
                    .lineLimit(1)
                if let subtitle: String {
                    Text(verbatim: subtitle)
                        .font(Font.caption)
                        .foregroundStyle(Color.white.opacity(0.7))
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 8)
            if isSelected {
                Image(systemName: "checkmark")
                    .font(.system(size: 17, weight: .medium))
            }
        }
        .foregroundStyle(Color.white)
        .padding(.horizontal, 16)
        .frame(height: NowPlayingMetrics.routeRowHeight)
        // The glass is drawn behind the content, this fill included.
        .background(alignment: .leading) {
            if isSelected {
                GeometryReader { (proxy: GeometryProxy) in
                    Rectangle()
                        .fill(Color.white.opacity(0.3))
                        .frame(width: proxy.size.width * CGFloat(min(1, max(0, level))))
                }
                .clipShape(.capsule)
            }
        }
        .glassEffect(.regular, in: .capsule)
        .contentShape(.capsule)
        .accessibilityAddTraits(isSelected ? AccessibilityTraits.isSelected : AccessibilityTraits())
    }
}

// MARK: - Sheets

/// The sleep timer: pick a duration or the end of the song; playback pauses when it runs out.
struct NowPlayingSleepSheet: View {
    @Environment(\.dismiss) private var dismiss: DismissAction

    var body: some View {
        let session: NowPlayingSession = NowPlayingSession.shared
        let settings: AppSettings = AppSettings.shared
        NavigationStack {
            List {
                if session.isSleepTimerActive {
                    Section {
                        HStack(alignment: .firstTextBaseline) {
                            if let deadline: Date = session.sleepDeadline {
                                Text("sleep_timer_stops_in")
                                Text(deadline, style: .timer)
                                    .monospacedDigit()
                            } else {
                                Text("sleep_timer_stops_at_song_end")
                            }
                        }
                        .font(.title2.weight(.semibold))
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                Section {
                    ForEach(NowPlayingSession.sleepMinuteChoices, id: \.self) { minutes in
                        row(title: Text(verbatim: Duration.seconds(minutes * 60).formatted(.units(allowed: [.minutes], width: .abbreviated))), isOn: session.sleepMinutes == minutes) {
                            session.startSleepTimer(minutes: minutes)
                            dismiss()
                        }
                    }
                    row(title: Text("end_of_song"), isOn: session.sleepsAtEndOfSong) {
                        session.sleepAtEndOfSong()
                        dismiss()
                    }
                }
                Section {
                    Toggle(isOn: settings.binding(BoolSetting.sleepTimerStopAfterCurrentSong)) {
                        Text("sleep_timer_finish_song_first")
                    }
                    Toggle(isOn: settings.binding(BoolSetting.sleepTimerFadeOut)) {
                        Text("sleep_timer_fade_out_title")
                    }
                }
                if session.isSleepTimerActive {
                    Section {
                        Button(role: .destructive) {
                            session.cancelSleepTimer()
                            dismiss()
                        } label: {
                            Label("disable", systemImage: "moon.zzz")
                        }
                    }
                }
            }
            .navigationTitle("sleep_timer")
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
            }
            // The sheet is only as tall as its rows.
            .onScrollGeometryChange(for: CGFloat.self) { (geometry: ScrollGeometry) -> CGFloat in
                geometry.contentSize.height
            } action: { (_: CGFloat, height: CGFloat) in
                contentHeight = height
            }
        }
        .presentationDetents(contentHeight > 0 ? [.height(contentHeight + 64)] : [.medium])
    }

    @State private var contentHeight: CGFloat = 0

    /// The time left, short ("4m"), for the menu entry; nil when off or set to the end of the song.
    @MainActor static func remainingShort() -> String? {
        guard let deadline: Date = NowPlayingSession.shared.sleepDeadline else { return nil }
        let minutes: Int = max(1, Int((deadline.timeIntervalSinceNow / 60).rounded(.up)))
        return Duration.seconds(minutes * 60).formatted(.units(allowed: [.minutes], width: .narrow))
    }

    private func row(title: Text, isOn: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                title.foregroundStyle(Color.primary)
                Spacer(minLength: 8)
                if isOn {
                    Image(systemName: "checkmark")
                        .font(.body.weight(.semibold))
                }
            }
            .contentShape(.rect)
        }
    }
}

/// Playback speed, 0.5× to 2×: presets and a slider. Not stored, so every launch starts at 1×.
struct NowPlayingSpeedSheet: View {
    @Environment(\.dismiss) private var dismiss: DismissAction
    @Environment(PlayerModel.self) private var player: PlayerModel

    static let presets: [Float] = [0.5, 0.75, 1, 1.25, 1.5, 2]

    var body: some View {
        NavigationStack {
            List {
                Section {
                    VStack(spacing: 12) {
                        Text(verbatim: NowPlayingSpeedSheet.label(player.speed))
                            .font(.title2.weight(.semibold))
                            .monospacedDigit()
                        Slider(value: speed, in: 0.5...2, step: 0.05) {
                            Text("speed")
                        } minimumValueLabel: {
                            Text(verbatim: NowPlayingSpeedSheet.label(0.5))
                        } maximumValueLabel: {
                            Text(verbatim: NowPlayingSpeedSheet.label(2))
                        }
                    }
                    .frame(maxWidth: .infinity)
                }
                Section {
                    ForEach(NowPlayingSpeedSheet.presets, id: \.self) { (preset: Float) in
                        Button {
                            player.setSpeed(preset)
                        } label: {
                            HStack {
                                Text(verbatim: NowPlayingSpeedSheet.label(preset))
                                    .foregroundStyle(Color.primary)
                                Spacer(minLength: 8)
                                if player.speed == preset {
                                    Image(systemName: "checkmark")
                                        .font(.body.weight(.semibold))
                                }
                            }
                            .contentShape(.rect)
                        }
                    }
                }
            }
            .navigationTitle("speed")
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
                ToolbarItem(placement: .confirmationAction) {
                    Button("reset") {
                        player.setSpeed(1)
                    }
                    .disabled(player.speed == 1)
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    /// Snapped to the slider's 0.05 steps, so that sliding back lands on exactly 1×.
    private var speed: Binding<Float> {
        Binding<Float>(
            get: { player.speed },
            set: { (value: Float) in player.setSpeed((value * 20).rounded() / 20) }
        )
    }

    /// "1.25×"
    static func label(_ speed: Float) -> String {
        Double(speed).formatted(.number.precision(.fractionLength(0...2))) + "×"
    }
}

/// "Details" for the current track: a header whose parts lead to the album and artists, what the library
/// knows about the song, the stream last stored for it, its id, and Refetch. Holding a row copies it.
struct NowPlayingDetailsSheet: View {
    @Environment(\.dismiss) private var dismiss: DismissAction
    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel

    @State private var details: SongDetails?
    @State private var refetching: Bool = false
    /// Counts copies, for the haptic and the notice; the app's notice banner is under the sheet.
    @State private var copies: Int = 0
    @State private var showsCopied: Bool = false

    var body: some View {
        NavigationStack {
            List {
                if let track: PlayerTrack = player.current {
                    let item: Item = details?.item ?? PlaybackKt.itemOf(track: track)
                    Section {
                        header(item, track: track)
                            .frame(maxWidth: .infinity)
                            .listRowBackground(Color.clear)
                            .listRowInsets(EdgeInsets(top: 8, leading: 0, bottom: 8, trailing: 0))
                    }
                    Section {
                        about(item, track: track)
                    } header: {
                        Text("song_details_about")
                    }
                    Section {
                        audio(track.id)
                    } header: {
                        Text("song_details_audio")
                    }
                    Section {
                        row("media_id", value: track.id)
                    }
                    Section {
                        refetchButton(track.id)
                    } footer: {
                        Text("refetch_desc")
                    }
                }
            }
            .navigationTitle("details")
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
            }
            .overlay(alignment: .bottom) {
                if showsCopied {
                    Label("copied_to_clipboard", systemImage: "doc.on.doc")
                        .font(.subheadline.weight(.medium))
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                        .glassEffect(.regular, in: .capsule)
                        .padding(.bottom, 12)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
            .sensoryFeedback(.success, trigger: copies)
            .task(id: copies) {
                guard copies > 0 else { return }
                // A newer copy cancels this task; its capsule must stay up.
                guard (try? await Task.sleep(for: .seconds(1.5))) != nil else { return }
                withAnimation(.snappy) {
                    showsCopied = false
                }
            }
        }
        .presentationDetents([.large])
        .task(id: player.current?.id) {
            await load()
        }
    }

    private func load() async {
        guard let id: String = player.current?.id else { return }
        if details?.item?.id != id {
            details = nil
        }
        details = try? await SongDetailsKt.songDetails(id: id)
    }

    // MARK: Header

    private func header(_ item: Item, track: PlayerTrack) -> some View {
        let url: String? = item.thumbnail ?? track.artworkUrl
        return VStack(spacing: 6) {
            Button {
                openAlbum(item)
            } label: {
                if player.hasVideoFrame(track) && url?.contains("ytimg.com/vi") == true {
                    // Takes the row's width up to 320, so the 16:9 frame never overflows the sheet.
                    NowPlayingCover(url: url, radius: Theme.Radius.nowPlayingArtwork, video: true)
                        .frame(maxWidth: 320)
                } else {
                    Artwork(url: url, size: NowPlayingMetrics.detailsArtwork, radius: Theme.Radius.nowPlayingArtwork)
                }
            }
            .buttonStyle(.plain)
            .padding(.bottom, 14)
            Button {
                openAlbum(item)
            } label: {
                Text(verbatim: item.title)
                    .font(Theme.Fonts.headline)
                    .foregroundStyle(Color.primary)
                    .multilineTextAlignment(.center)
            }
            .buttonStyle(.plain)
            artistLine(item)
            albumLine(item)
        }
        .padding(.horizontal, Theme.Spacing.margin)
    }

    /// One button per artist with a page; a name without one is shown as text.
    @ViewBuilder
    private func artistLine(_ item: Item) -> some View {
        if !item.artists.isEmpty {
            HStack(spacing: 4) {
                ForEach(Array(item.artists.enumerated()), id: \.offset) { index, artist in
                    Button {
                        open(Route.artist(artist.id))
                    } label: {
                        Text(verbatim: index < item.artists.count - 1 ? artist.name + "," : artist.name)
                            .foregroundStyle(Theme.accent)
                    }
                    .buttonStyle(.plain)
                }
            }
            .font(Theme.Fonts.rowSubtitle)
            .lineLimit(1)
        } else if let artist: String = item.subtitle ?? item.artist {
            Text(verbatim: artist)
                .font(Theme.Fonts.rowSubtitle)
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
    }

    /// "Album · Year", both leading to the album.
    @ViewBuilder
    private func albumLine(_ item: Item) -> some View {
        let parts: [String] = [item.album, item.year.map { (year: KotlinInt) -> String in String(year.intValue) }]
            .compactMap { (part: String?) -> String? in part }
        if !parts.isEmpty {
            Button {
                openAlbum(item)
            } label: {
                Text(verbatim: parts.joined(separator: " · "))
                    .font(Font.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }
            .buttonStyle(.plain)
        }
    }

    private func openAlbum(_ item: Item) {
        guard let albumId: String = item.albumId else { return }
        open(Route.album(albumId))
    }

    /// Leaves the sheet and Now Playing for the page.
    private func open(_ route: Route) {
        dismiss()
        app.open(route)
    }

    // MARK: Sections

    @ViewBuilder
    private func about(_ item: Item, track: PlayerTrack) -> some View {
        let seconds: Double = item.durationSeconds > 0 ? Double(item.durationSeconds) : track.durationSeconds
        if seconds > 0 {
            row("sort_by_length", value: Theme.time(seconds))
        }
        if item.isExplicit || track.isExplicit {
            LabeledContent {
                ExplicitBadge()
            } label: {
                Text("song_explicit")
            }
        }
        if let details: SongDetails = details {
            if details.playCount > 0 {
                row("song_play_count", value: String(details.playCount))
            }
            if let lastPlayed: String = NowPlayingDetailsSheet.date(details.lastPlayedMillis) {
                row("song_last_played", value: lastPlayed)
            }
            if let added: String = NowPlayingDetailsSheet.date(details.addedMillis) {
                row("sort_by_create_date", value: added)
            }
        }
        if player.isFavourite(track.id) {
            if let liked: String = NowPlayingDetailsSheet.date(details?.likedMillis) {
                row("liked", value: liked)
            } else {
                LabeledContent {
                    Image(systemName: "star.fill")
                        .foregroundStyle(Theme.accent)
                } label: {
                    Text("liked")
                }
            }
        }
    }

    @ViewBuilder
    private func audio(_ id: String) -> some View {
        if let format: SongFormat = details?.format {
            row("mime_type", value: format.mimeType)
            if !format.codecs.isEmpty {
                row("codecs", value: format.codecs)
            }
            if format.bitrate > 0 {
                row("bitrate", value: String(format.bitrate / 1000) + " kbps")
            }
            if let rate: KotlinInt = format.sampleRate {
                let kilohertz: Double = Double(rate.intValue) / 1000
                row("sample_rate", value: kilohertz.formatted(.number.precision(.fractionLength(0...1))) + " kHz")
            }
            if let loudness: KotlinDouble = format.loudnessDb {
                row("loudness", value: String(format: "%.1f dB", loudness.doubleValue))
            }
            if format.sizeBytes > 0 {
                row("file_size", value: ByteCountFormatter.string(fromByteCount: format.sizeBytes, countStyle: .file))
            }
        }
        row("storage", value: storage(id))
    }

    /// Downloaded, else cached, else played from the stream.
    private func storage(_ id: String) -> String {
        if DetailDownloadStore.shared.isDownloaded(id) {
            return String(localized: "offline")
        }
        if details?.isCached == true {
            return String(localized: "cached_playlist")
        }
        return String(localized: "song_streaming")
    }

    private func refetchButton(_ id: String) -> some View {
        Button {
            refetching = true
            Task {
                _ = try? await SongDetailsKt.refetchSong(id: id)
                await load()
                refetching = false
            }
        } label: {
            HStack {
                Label("refetch", systemImage: "arrow.clockwise")
                Spacer(minLength: 8)
                if refetching {
                    ProgressView()
                }
            }
        }
        .disabled(refetching)
    }

    private func row(_ title: LocalizedStringKey, value: String) -> some View {
        LabeledContent {
            Text(verbatim: value)
                .multilineTextAlignment(.trailing)
        } label: {
            Text(title)
        }
        .contentShape(.rect)
        .onLongPressGesture {
            UIPasteboard.general.string = value
            copies += 1
            withAnimation(.snappy) {
                showsCopied = true
            }
        }
    }

    /// A stored date: wall-clock time kept as UTC milliseconds, so it is shown in UTC.
    static func date(_ millis: KotlinLong?) -> String? {
        guard let millis else { return nil }
        let date: Date = Date(timeIntervalSince1970: Double(millis.int64Value) / 1000)
        return date.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted, timeZone: TimeZone.gmt))
    }
}

/// The Connect link code and the notice of a link that failed. Another device can ask at any time, so
/// this goes on whatever is in front; `isActive` is false while something covers the view.
struct ConnectLinkAlerts: ViewModifier {
    let isActive: Bool

    func body(content: Content) -> some View {
        let session: NowPlayingSession = NowPlayingSession.shared
        content
            .alert(
                Text(verbatim: session.linkPrompt?.title ?? ""),
                isPresented: Binding<Bool>(
                    get: { isActive && session.linkPrompt != nil },
                    set: { (_: Bool) in }
                ),
                presenting: session.linkPrompt
            ) { (prompt: ConnectLinkPrompt) in
                if prompt.incoming {
                    Button("connect_link") {
                        session.linkPrompt = nil
                        ConnectKt.confirmLink()
                    }
                }
                Button("cancel", role: .cancel) {
                    session.linkPrompt = nil
                    ConnectKt.cancelLink()
                }
            } message: { (prompt: ConnectLinkPrompt) in
                Text(verbatim: prompt.message)
            }
            .alert(
                Text(verbatim: session.linkFailure ?? ""),
                isPresented: Binding<Bool>(
                    get: { isActive && session.linkFailure != nil },
                    set: { (shown: Bool) in
                        if !shown {
                            session.linkFailure = nil
                        }
                    }
                )
            ) {}
    }
}

extension View {
    /// On the lyrics and queue lists: lets Now Playing's drag to close know whether the list is at its top and where it is.
    func nowPlayingPanelList() -> some View {
        onScrollGeometryChange(for: Bool.self) { (geometry: ScrollGeometry) -> Bool in
            geometry.contentOffset.y <= -geometry.contentInsets.top + 1
        } action: { (_: Bool, top: Bool) in
            NowPlayingSession.shared.panelAtTop = top
        }
        .onGeometryChange(for: CGRect.self) { (proxy: GeometryProxy) -> CGRect in
            proxy.frame(in: .global)
        } action: { (frame: CGRect) in
            NowPlayingSession.shared.panelListFrame = frame
        }
        .onScrollPhaseChange { (_: ScrollPhase, phase: ScrollPhase) in
            if phase == ScrollPhase.interacting {
                NowPlayingSession.shared.wake()
            }
        }
    }
}
