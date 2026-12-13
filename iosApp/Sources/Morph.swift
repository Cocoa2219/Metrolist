import SwiftUI
import UIKit

// Artwork morphs: the artwork flies between the mini player and the Now Playing cover, and between a
// tile and the cover of the page it opens, as one copy drawn above everything. Both real ones are hidden
// while it flies. The page itself is revealed around the flight by `PageReveal`.

enum MorphID: Hashable {
    case item(String)
    case nowPlaying

    /// The item a page shows.
    init?(_ route: Route) {
        switch route {
        case .album(let id), .playlist(let id), .artist(let id):
            self = MorphID.item(id)
        default:
            return nil
        }
    }
}

enum MorphRole {
    case mini
    case cover
    /// A tile's artwork, inside an opener.
    case link
    /// The cover (or artist picture) at the top of an item's page.
    case header
}

struct MorphShadow: Equatable {
    var color: Color = Color.clear
    var radius: CGFloat = 0
    var y: CGFloat = 0
}

enum MorphFade: Equatable {
    case bottom(from: CGFloat)
    case trailing(from: CGFloat)
}

struct MorphStyle: Equatable {
    var radius: CGFloat = 0
    var shadow: MorphShadow = MorphShadow()
    var fade: MorphFade? = nil
}

struct MorphGeometry: Equatable {
    var frame: CGRect
    var radius: CGFloat
    var shadow: MorphShadow
    /// 0: no edge fade; 1: the fading end's full fade.
    var fade: CGFloat
}

struct MorphFlight {
    let serial: Int
    let id: MorphID
    let from: MorphGeometry
    /// nil until the landing element has a frame.
    var to: MorphGeometry?
    var image: Image?
    var fade: MorphFade?
}

@MainActor
@Observable
final class MorphAnchor {
    /// The only observed property; read by the anchor's own view.
    var isHidden: Bool = false
    @ObservationIgnored var id: MorphID?
    @ObservationIgnored var role: MorphRole = MorphRole.mini
    @ObservationIgnored var style: MorphStyle = MorphStyle()
    @ObservationIgnored var isActive: Bool = true
    /// Global.
    @ObservationIgnored var frame: CGRect = CGRect.zero
    @ObservationIgnored weak var morph: MorphCoordinator?
    @ObservationIgnored private var url: String?
    @ObservationIgnored private var image: Image?
    @ObservationIgnored private var imageURL: String?

    var geometry: MorphGeometry {
        let half: CGFloat = min(frame.width, frame.height) / 2
        let radius: CGFloat = min(style.radius, half)
        return MorphGeometry(frame: frame, radius: radius, shadow: style.shadow, fade: style.fade == nil ? 0 : 1)
    }

    /// What the element shows now: its own loaded image, else the image a flight left for it.
    var picture: Image? {
        if let own: Image = image, imageURL == url {
            return own
        }
        return placeholder
    }

    var placeholder: Image? {
        // A tile always shows its own image.
        guard role != MorphRole.link, let id: MorphID = id else { return nil }
        return morph?.heldImage(for: id)
    }

    /// Called by the `RemoteImage` inside the anchor.
    func show(url: String?) {
        if let old: String = self.url, old != url, role != MorphRole.link, let id: MorphID = id {
            morph?.dropHeld(id)
        }
        self.url = url
    }

    func loaded(_ image: Image, url: String?) {
        self.image = image
        imageURL = url
        morph?.imageLoaded(self)
    }
}

/// An opener's handle on the artwork inside its label.
@MainActor
final class MorphSlot {
    weak var anchor: MorphAnchor?
}

/// One pushed album, playlist or artist page.
@MainActor
final class MorphPage {
    let route: Route
    let tab: AppTab
    weak var header: MorphAnchor?
    /// The tile the page was opened from; it closes back into it.
    weak var source: MorphAnchor?

    init(route: Route, tab: AppTab) {
        self.route = route
        self.tab = tab
    }
}

@MainActor
@Observable
final class MorphCoordinator {
    /// A curve, not a spring: it is exactly at its end when the completion runs, so the swap cannot jump.
    static let animation: Animation = Animation.timingCurve(0.3, 0.0, 0.1, 1.0, duration: 0.5)
    /// Album, playlist and artist pages: their reveal and cover flights.
    static let pageAnimation: Animation = Animation.timingCurve(0.3, 0.0, 0.1, 1.0, duration: 0.35)

    /// Read by `MorphLayer` only.
    private(set) var flight: MorphFlight?
    /// Read by mini and cover anchors: hides them from their first body.
    private(set) var hiddenID: MorphID?

    /// The overlay's global frame.
    @ObservationIgnored var bounds: CGRect = CGRect.zero
    @ObservationIgnored private weak var mini: MorphAnchor?
    @ObservationIgnored private weak var cover: MorphAnchor?
    @ObservationIgnored private var start: MorphAnchor?
    @ObservationIgnored private var landing: MorphAnchor?
    @ObservationIgnored private var landingRole: MorphRole = MorphRole.cover
    /// Close: the landing element is known and fixed.
    @ObservationIgnored private var reverse: Bool = false
    /// The end a reverse flight left; hidden until its overlay is gone.
    @ObservationIgnored private weak var lingering: MorphAnchor?
    @ObservationIgnored private var held: (id: MorphID, image: Image)?
    @ObservationIgnored private var serial: Int = 0
    @ObservationIgnored private var timer: Task<Void, Never>?
    /// Runs once, when a forward flight's landing element first has a frame: the page reveal starts on the same frame.
    @ObservationIgnored var onLanding: (() -> Void)?
    /// Runs once, right after a flight lands, in the same update that removes the copy.
    @ObservationIgnored var onLanded: (() -> Void)?

    // MARK: Anchors

    func register(_ anchor: MorphAnchor) {
        switch anchor.role {
        case .mini:
            if anchor.isActive {
                mini = anchor
            } else if mini === anchor {
                mini = nil
            }
        case .cover:
            cover = anchor
        case .link, .header:
            break
        }
        moved(anchor)
    }

    /// A frame or style changed. Costs one comparison unless a flight is waiting for this element.
    func moved(_ anchor: MorphAnchor) {
        guard var next: MorphFlight = flight, anchor.id == next.id, anchor.role == landingRole,
              anchor !== start, anchor.isActive, !reverse || anchor === landing, usable(anchor) else { return }
        let target: MorphGeometry = anchor.geometry
        if landing === anchor, let to: MorphGeometry = next.to, MorphCoordinator.same(to, target) {
            return
        }
        if next.to == nil, let start: () -> Void = onLanding {
            onLanding = nil
            start()
        }
        landing = anchor
        next.to = target
        if let fade: MorphFade = anchor.style.fade {
            next.fade = fade
        }
        if !reverse, let image: Image = anchor.picture {
            next.image = image
        }
        flight = next
    }

    func heldImage(for id: MorphID) -> Image? {
        guard let held, held.id == id else { return nil }
        return held.image
    }

    func dropHeld(_ id: MorphID) {
        if held?.id == id {
            held = nil
        }
    }

    func imageLoaded(_ anchor: MorphAnchor) {
        if anchor.role == MorphRole.cover || anchor.role == MorphRole.header, let id: MorphID = anchor.id {
            dropHeld(id)
        }
        guard var next: MorphFlight = flight, let image: Image = anchor.picture else { return }
        // Forward flights grow: the landing element's image is the sharper one.
        if (anchor === landing && !reverse) || (anchor === start && next.image == nil) {
            next.image = image
            flight = next
        }
    }

    /// Without a flight: lends the mini player's picture to the Now Playing cover until its own size has loaded.
    func lendMiniPicture() {
        guard let picture: Image = mini?.picture else { return }
        held = (id: MorphID.nowPlaying, image: picture)
    }

    // MARK: Flights

    func beginOpen() {
        finishNow()
        guard let from: MorphAnchor = mini, from.isActive else { return }
        begin(MorphID.nowPlaying, from: from, to: nil, landingRole: MorphRole.cover)
    }

    func beginClose() {
        finishNow()
        guard let from: MorphAnchor = cover, let to: MorphAnchor = mini, to.isActive else { return }
        begin(MorphID.nowPlaying, from: from, to: to, landingRole: MorphRole.mini)
    }

    /// A tile's artwork flies to the cover of the page it opened. False when nothing flies.
    @discardableResult
    func beginPage(_ id: MorphID, from tile: MorphAnchor) -> Bool {
        begin(id, from: tile, to: nil, landingRole: MorphRole.header)
    }

    /// The page's cover flies back into the tile it was opened from.
    @discardableResult
    func beginPageClose(from header: MorphAnchor, to tile: MorphAnchor) -> Bool {
        guard let id: MorphID = header.id, begin(id, from: header, to: tile, landingRole: MorphRole.link) else { return false }
        // Tiles do not read `hiddenID`.
        setHidden(tile, true)
        return true
    }

    func landed(_ serial: Int) {
        guard flight?.serial == serial else { return }
        let after: (() -> Void)? = onLanded
        finishNow()
        after?()
    }

    /// Ends whatever is flying within one frame: the copy goes and the real elements show.
    func finishNow() {
        timer?.cancel()
        timer = nil
        onLanding = nil
        onLanded = nil
        let flew: Bool = flight != nil
        let leaving: MorphAnchor? = flew && reverse ? start : nil
        var transaction: Transaction = Transaction()
        transaction.disablesAnimations = true
        withTransaction(transaction) {
            setHidden(lingering, false)
            if flew {
                flight = nil
            }
            if hiddenID != nil {
                hiddenID = nil
            }
            setHidden(landing, false)
            setHidden(start, leaving != nil)
        }
        lingering = leaving
        start = nil
        landing = nil
        reverse = false
        if leaving != nil {
            timer = Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(700))
                guard let self, !Task.isCancelled else { return }
                self.finishNow()
            }
        }
    }

    @discardableResult
    private func begin(_ id: MorphID, from origin: MorphAnchor, to fixed: MorphAnchor?, landingRole role: MorphRole) -> Bool {
        finishNow()
        guard !UIAccessibility.isReduceMotionEnabled, usable(origin) else { return false }
        if let fixed, !usable(fixed) {
            return false
        }
        let image: Image? = origin.picture
        serial += 1
        let number: Int = serial
        start = origin
        landing = fixed
        landingRole = role
        reverse = fixed != nil
        if let image, fixed == nil {
            held = (id: id, image: image)
        } else {
            held = nil
        }
        let next: MorphFlight = MorphFlight(
            serial: number,
            id: id,
            from: origin.geometry,
            to: fixed?.geometry,
            image: image,
            fade: origin.style.fade ?? fixed?.style.fade
        )
        var transaction: Transaction = Transaction()
        transaction.disablesAnimations = true
        withTransaction(transaction) {
            flight = next
            hiddenID = id
        }
        timer = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(300))
            guard let self, !Task.isCancelled, self.flight?.serial == number else { return }
            if self.flight?.to == nil {
                // Nothing to land on: the copy sits exactly on the start element, so it can just go.
                self.finishNow()
                return
            }
            try? await Task.sleep(for: .milliseconds(1200))
            guard !Task.isCancelled, self.flight?.serial == number else { return }
            self.finishNow()
        }
        return true
    }

    private func setHidden(_ anchor: MorphAnchor?, _ hidden: Bool) {
        if let anchor, anchor.isHidden != hidden {
            anchor.isHidden = hidden
        }
    }

    /// Laid out and at least half on screen: what a flight starts from or lands on.
    func usable(_ anchor: MorphAnchor) -> Bool {
        let frame: CGRect = anchor.frame
        guard frame.width > 1, frame.height > 1 else { return false }
        guard !bounds.isEmpty else { return true }
        let seen: CGRect = frame.intersection(bounds)
        return !seen.isNull && seen.width * seen.height >= frame.width * frame.height / 2
    }

    private static func same(_ a: MorphGeometry, _ b: MorphGeometry) -> Bool {
        abs(a.frame.minX - b.frame.minX) < 0.5 && abs(a.frame.minY - b.frame.minY) < 0.5
            && abs(a.frame.width - b.frame.width) < 0.5 && abs(a.frame.height - b.frame.height) < 0.5
            && a.radius == b.radius
            && a.shadow == b.shadow && a.fade == b.fade
    }
}

// MARK: - Environment and modifiers

extension EnvironmentValues {
    /// Set by the anchor modifier; `RemoteImage` reports what it loaded to it.
    @Entry var morphAnchor: MorphAnchor? = nil
    /// Set by openers on their label.
    @Entry var morphSlot: MorphSlot? = nil
    /// Set by `RouteView` on album, playlist and artist pages.
    @Entry var morphHeaderID: MorphID? = nil
    /// Set by `RouteView` on album, playlist and artist pages; their header anchor registers with it.
    @Entry var morphPage: MorphPage? = nil
    /// Set on the mini player's neighbour rows: they are never the element that flies.
    @Entry var morphDisabled: Bool = false
}

extension View {
    /// Marks an element that morphs.
    func morphAnchor(_ id: MorphID?, role: MorphRole, style: MorphStyle, active: Bool = true) -> some View {
        modifier(MorphAnchorModifier(id: id, role: role, style: style, active: active))
    }

    /// Marks an opener's artwork as where its page grows from. Does nothing outside an opener (`MorphSource`) or with a nil id.
    func morphLink(_ id: MorphID?, radius: CGFloat, circular: Bool = false) -> some View {
        modifier(MorphLinkModifier(id: id, radius: radius, circular: circular))
    }
}

private struct MorphAnchorModifier: ViewModifier {
    let id: MorphID?
    let role: MorphRole
    let style: MorphStyle
    let active: Bool

    @Environment(AppModel.self) private var app: AppModel?
    @Environment(\.morphDisabled) private var disabled: Bool

    func body(content: Content) -> some View {
        if !disabled, let id, let morph: MorphCoordinator = app?.morph {
            content.modifier(MorphAnchored(id: id, role: role, style: style, active: active, morph: morph))
        } else {
            content
        }
    }
}

private struct MorphLinkModifier: ViewModifier {
    let id: MorphID?
    let radius: CGFloat
    let circular: Bool

    @Environment(AppModel.self) private var app: AppModel?
    @Environment(\.morphSlot) private var slot: MorphSlot?
    @Environment(\.morphDisabled) private var disabled: Bool

    func body(content: Content) -> some View {
        if let id, !disabled, let slot, let app {
            // A radius past half the size clamps to a circle.
            content.modifier(TileSource(slot: slot, id: id, style: MorphStyle(radius: circular ? 10_000 : radius), app: app))
        } else {
            content
        }
    }
}

/// A tile's artwork: where its page grows from and its cover flies from, and where both return on close.
private struct TileSource: ViewModifier {
    let slot: MorphSlot
    let id: MorphID
    let style: MorphStyle
    let app: AppModel

    @State private var anchor: MorphAnchor = MorphAnchor()

    func body(content: Content) -> some View {
        let anchor: MorphAnchor = configured()
        return content
            // `RemoteImage` reports its image to it: the picture that flies.
            .environment(\.morphAnchor, anchor)
            .opacity(anchor.isHidden ? 0 : 1)
            .animation(nil, value: anchor.isHidden)
            .onGeometryChange(
                for: CGRect.self,
                of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .global) },
                action: { (frame: CGRect) in
                    // Unobserved; the two calls cost a nil check unless a close is landing on this tile.
                    anchor.frame = frame
                    app.morph.moved(anchor)
                    app.reveal.tileMoved(anchor)
                }
            )
            .onAppear {
                slot.anchor = anchor
            }
    }

    private func configured() -> MorphAnchor {
        anchor.id = id
        anchor.role = MorphRole.link
        anchor.style = style
        anchor.isActive = true
        anchor.morph = app.morph
        return anchor
    }
}

private struct MorphSpec: Equatable {
    let id: MorphID
    let style: MorphStyle
    let active: Bool
}

private struct MorphAnchored: ViewModifier {
    let id: MorphID
    let role: MorphRole
    let style: MorphStyle
    let active: Bool
    let morph: MorphCoordinator

    @Environment(\.morphPage) private var page: MorphPage?
    @State private var anchor: MorphAnchor = MorphAnchor()

    func body(content: Content) -> some View {
        let anchor: MorphAnchor = configured()
        let hidden: Bool = anchor.isHidden || (active && morph.hiddenID == id)
        return content
            .environment(\.morphAnchor, anchor)
            .opacity(hidden ? 0 : 1)
            .animation(nil, value: hidden)
            .onGeometryChange(
                for: CGRect.self,
                of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .global) },
                action: { (frame: CGRect) in
                    anchor.frame = frame
                    morph.moved(anchor)
                }
            )
            .onAppear {
                morph.register(anchor)
            }
            .onChange(of: MorphSpec(id: id, style: style, active: active)) {
                morph.register(anchor)
            }
    }

    /// Unobserved and idempotent, and needed before the children's first body (the placeholder lookup).
    private func configured() -> MorphAnchor {
        anchor.id = id
        anchor.role = role
        anchor.style = style
        anchor.isActive = active
        anchor.morph = morph
        if role == MorphRole.header {
            page?.header = anchor
        }
        return anchor
    }
}

/// An opener built by hand (a Button that calls `AppModel.open`): its page grows from the artwork in it.
struct MorphSource<Content: View>: View {
    @ViewBuilder let content: (MorphSlot) -> Content

    @State private var slot: MorphSlot = MorphSlot()

    var body: some View {
        content(slot).environment(\.morphSlot, slot)
    }
}

// MARK: - The flying copy

/// Above everything in the window: the tab bar and its accessory, the glass bar, navigation bars, Now Playing.
struct MorphLayer: View {
    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        let morph: MorphCoordinator = app.morph
        let flight: MorphFlight? = morph.flight
        GeometryReader { (proxy: GeometryProxy) in
            if let flight {
                MorphCopy(flight: flight, origin: proxy.frame(in: .global).origin, morph: morph)
                    .id(flight.serial)
                    .transition(AnyTransition.identity)
            }
        }
        .onGeometryChange(
            for: CGRect.self,
            of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .global) },
            action: { (frame: CGRect) in morph.bounds = frame }
        )
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

private struct MorphCopy: View {
    let flight: MorphFlight
    let origin: CGPoint
    let morph: MorphCoordinator

    @State private var shown: MorphGeometry
    @State private var runs: Int = 0

    init(flight: MorphFlight, origin: CGPoint, morph: MorphCoordinator) {
        self.flight = flight
        self.origin = origin
        self.morph = morph
        _shown = State(initialValue: flight.from)
    }

    var body: some View {
        Color.clear
            .frame(width: shown.frame.width, height: shown.frame.height)
            .overlay {
                picture
            }
            .clipShape(MorphClip(radius: shown.radius))
            .mask {
                fadeMask
            }
            .shadow(color: shown.shadow.color, radius: shown.shadow.radius, x: 0, y: shown.shadow.y)
            .position(x: shown.frame.midX - origin.x, y: shown.frame.midY - origin.y)
            .onAppear {
                fly(to: flight.to)
            }
            .onChange(of: flight.to) { (_: MorphGeometry?, to: MorphGeometry?) in
                fly(to: to)
            }
    }

    @ViewBuilder
    private var picture: some View {
        if let image: Image = flight.image {
            image.resizable().aspectRatio(contentMode: .fill)
        } else {
            Rectangle().fill(.quaternary)
        }
    }

    private var fadeMask: some View {
        ZStack {
            if let fade: MorphFade = flight.fade {
                MorphCopy.gradient(fade)
            }
            // Covers the gradient at the end that has no fade.
            Rectangle()
                .fill(Color.black)
                .opacity(flight.fade == nil ? 1.0 : 1.0 - Double(shown.fade))
        }
    }

    private static func gradient(_ fade: MorphFade) -> LinearGradient {
        let from: CGFloat
        let horizontal: Bool
        switch fade {
        case .bottom(let start):
            from = start
            horizontal = false
        case .trailing(let start):
            from = start
            horizontal = true
        }
        return LinearGradient(
            stops: [
                Gradient.Stop(color: Color.black, location: 0),
                Gradient.Stop(color: Color.black, location: from),
                Gradient.Stop(color: Color.black.opacity(0), location: 1)
            ],
            startPoint: horizontal ? UnitPoint.leading : UnitPoint.top,
            endPoint: horizontal ? UnitPoint.trailing : UnitPoint.bottom
        )
    }

    /// The first frame is drawn on the start element; a landing frame that changes mid-flight retargets.
    private func fly(to target: MorphGeometry?) {
        guard let target else { return }
        runs += 1
        let run: Int = runs
        let curve: Animation = flight.id == MorphID.nowPlaying ? MorphCoordinator.animation : MorphCoordinator.pageAnimation
        withAnimation(curve) {
            shown = target
        } completion: {
            if run == runs {
                morph.landed(flight.serial)
            }
        }
    }
}

/// Rounded corners, and an exact circle once the radius reaches half the side (an artist's round tile).
struct MorphClip: Shape {
    var radius: CGFloat

    var animatableData: CGFloat {
        get { radius }
        set { radius = newValue }
    }

    func path(in rect: CGRect) -> Path {
        MorphClip.path(rect, radius: radius)
    }

    static func path(_ rect: CGRect, radius: CGFloat) -> Path {
        let half: CGFloat = min(rect.width, rect.height) / 2
        if radius >= half - 0.5 {
            return RoundedRectangle(cornerRadius: half, style: .circular).path(in: rect)
        }
        return RoundedRectangle(cornerRadius: max(radius, 0), style: .continuous).path(in: rect)
    }
}
