import SwiftUI
import UIKit

// The Now Playing morph: the artwork flies between the mini player and the Now Playing cover, as one
// copy drawn above everything. Both real ones are hidden while it flies. Pages use the system zoom.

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
}

struct MorphShadow: Equatable {
    var color: Color = Color.clear
    var radius: CGFloat = 0
    var y: CGFloat = 0
}

enum MorphFade: Equatable {
    case bottom(from: CGFloat)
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
    /// The opener whose zoom source this is (set by ZoomSource).
    @ObservationIgnored weak var slot: MorphSlot?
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
        guard let id: MorphID = id else { return nil }
        return morph?.heldImage(for: id)
    }

    /// Called by the `RemoteImage` inside the anchor.
    func show(url: String?) {
        if let old: String = self.url, old != url, let id: MorphID = id {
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
    /// The zoom source of this opener: unique per tile, so an item on two shelves zooms from the one tapped.
    let zoomID: UUID = UUID()
}

@MainActor
@Observable
final class MorphCoordinator {
    /// A curve, not a spring: it is exactly at its end when the completion runs, so the swap cannot jump.
    static let animation: Animation = Animation.timingCurve(0.3, 0.0, 0.1, 1.0, duration: 0.5)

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
        if anchor.role == MorphRole.cover, let id: MorphID = anchor.id {
            dropHeld(id)
        }
        guard var next: MorphFlight = flight, let image: Image = anchor.picture else { return }
        // Forward flights grow: the landing element's image is the sharper one.
        if (anchor === landing && !reverse) || (anchor === start && next.image == nil) {
            next.image = image
            flight = next
        }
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

    func landed(_ serial: Int) {
        if flight?.serial == serial {
            finishNow()
        }
    }

    /// Ends whatever is flying within one frame: the copy goes and the real elements show.
    func finishNow() {
        timer?.cancel()
        timer = nil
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

    private func begin(_ id: MorphID, from origin: MorphAnchor, to fixed: MorphAnchor?, landingRole role: MorphRole) {
        finishNow()
        guard !UIAccessibility.isReduceMotionEnabled, usable(origin) else { return }
        if let fixed, !usable(fixed) {
            return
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
    }

    private func setHidden(_ anchor: MorphAnchor?, _ hidden: Bool) {
        if let anchor, anchor.isHidden != hidden {
            anchor.isHidden = hidden
        }
    }

    /// Laid out and at least half on screen.
    private func usable(_ anchor: MorphAnchor) -> Bool {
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
    /// Set on the mini player's neighbour rows: they are never the element that flies.
    @Entry var morphDisabled: Bool = false
    /// Set by `TabRoot`: the namespace of the page zoom transitions.
    @Entry var zoomNamespace: Namespace.ID? = nil
}

extension View {
    /// Marks an element that morphs.
    func morphAnchor(_ id: MorphID?, role: MorphRole, style: MorphStyle, active: Bool = true) -> some View {
        modifier(MorphAnchorModifier(id: id, role: role, style: style, active: active))
    }

    /// Marks an opener's artwork as where its page zooms from. Does nothing outside an opener (`MorphSource`).
    func morphLink(_ enabled: Bool = true, radius: CGFloat, circular: Bool = false) -> some View {
        modifier(MorphLinkModifier(enabled: enabled, radius: radius, circular: circular))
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
    let enabled: Bool
    let radius: CGFloat
    let circular: Bool

    @Environment(\.morphSlot) private var slot: MorphSlot?
    @Environment(\.morphDisabled) private var disabled: Bool
    @Environment(\.zoomNamespace) private var zoomNamespace: Namespace.ID?

    func body(content: Content) -> some View {
        if enabled, !disabled, let slot {
            content.modifier(ZoomSource(slot: slot, namespace: zoomNamespace, radius: radius, circular: circular))
        } else {
            content
        }
    }
}

/// A tile's artwork is where its page grows from.
private struct ZoomSource: ViewModifier {
    let slot: MorphSlot
    let namespace: Namespace.ID?
    let radius: CGFloat
    let circular: Bool

    /// Gives the opener a handle on this artwork, which `AppModel.open` reads the zoom source from.
    @State private var anchor: MorphAnchor = MorphAnchor()
    /// The tile's shorter side, for a circle's radius.
    @State private var side: CGFloat = 0

    func body(content: Content) -> some View {
        Group {
            if let namespace {
                content.matchedTransitionSource(id: slot.zoomID, in: namespace) { (source: EmptyMatchedTransitionSourceConfiguration) in
                    // Only a RoundedRectangle is accepted. A circle takes exactly half the tile's side: the zoom
                    // carries the radius onto the growing page, and an oversized one kept it a capsule.
                    source.clipShape(RoundedRectangle(cornerRadius: circular ? side / 2 : radius, style: circular ? RoundedCornerStyle.circular : RoundedCornerStyle.continuous))
                }
            } else {
                content
            }
        }
        .onGeometryChange(
            for: CGFloat.self,
            of: { (proxy: GeometryProxy) -> CGFloat in circular ? min(proxy.size.width, proxy.size.height) : 0 },
            action: { (now: CGFloat) in side = now }
        )
        .onAppear {
            anchor.slot = slot
            slot.anchor = anchor
        }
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
        return anchor
    }
}

/// An opener built by hand (a Button that calls `AppModel.open`): its page zooms from the artwork in it.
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
            .clipShape(RoundedRectangle(cornerRadius: shown.radius, style: .continuous))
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
        switch fade {
        case .bottom(let start):
            from = start
        }
        return LinearGradient(
            stops: [
                Gradient.Stop(color: Color.black, location: 0),
                Gradient.Stop(color: Color.black, location: from),
                Gradient.Stop(color: Color.black.opacity(0), location: 1)
            ],
            startPoint: UnitPoint.top,
            endPoint: UnitPoint.bottom
        )
    }

    /// The first frame is drawn on the start element; a landing frame that changes mid-flight retargets.
    private func fly(to target: MorphGeometry?) {
        guard let target else { return }
        runs += 1
        let run: Int = runs
        withAnimation(MorphCoordinator.animation) {
            shown = target
        } completion: {
            if run == runs {
                morph.landed(flight.serial)
            }
        }
    }
}
