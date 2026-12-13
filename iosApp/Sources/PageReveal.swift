import SwiftUI
import UIKit

// Album, playlist and artist pages open as a card that grows out of the tapped tile, the page at its real
// size inside it, while the tile's artwork flies to the page cover (`MorphCoordinator`). The navigation
// stack pushes and pops without its own animation; a snapshot of what it showed before lies on top of it
// with a card-shaped hole (open), or a snapshot of the closing page shrinks into the tile over the page
// underneath (close). Live content is never masked or scaled.

@MainActor
@Observable
final class PageReveal {
    enum Kind {
        /// The snapshot is of the page underneath; the card is a hole in it.
        case open
        /// The snapshot is of the closing page; the card is what is left of it.
        case close
        /// Reduce Motion: the snapshot fades out whole.
        case fade
    }

    struct Phase {
        let serial: Int
        let tab: AppTab
        let kind: Kind
        let snapshot: UIView
        /// Global, like `MorphAnchor.frame`: the navigation stack's view.
        let stack: CGRect
        var card: CGRect
        var radius: CGFloat
        var opacity: Double = 1
    }

    /// Read by `PageRevealLayer` only.
    private(set) var phase: Phase?
    /// A close is waiting for its snapshot: further back taps are ignored.
    @ObservationIgnored var closing: Bool = false
    /// Runs once the snapshot is on screen: an animation started in the update that inserts it would not run.
    @ObservationIgnored var onShown: (() -> Void)?

    @ObservationIgnored private var stacks: [AppTab: WeakNavigation] = [:]
    @ObservationIgnored private var pendingRoute: Route?
    @ObservationIgnored private var pendingTab: AppTab?
    @ObservationIgnored private weak var pendingTile: MorphAnchor?
    /// The tile a close shrinks into; its frame may change once the page under the snapshot lays out.
    @ObservationIgnored private weak var closeTile: MorphAnchor?
    @ObservationIgnored private var target: CGRect = CGRect.null
    @ObservationIgnored private var grown: Bool = false
    /// The serial of the phase whose snapshot is on screen.
    @ObservationIgnored private var appeared: Int = 0
    @ObservationIgnored private var growsOnAppear: Bool = false
    @ObservationIgnored private var serial: Int = 0
    @ObservationIgnored private var runs: Int = 0
    @ObservationIgnored private var timer: Task<Void, Never>?

    // MARK: Stacks

    func register(_ navigation: UINavigationController, for tab: AppTab) {
        if stacks[tab]?.controller !== navigation {
            stacks[tab] = WeakNavigation(controller: navigation)
        }
    }

    /// Global frame of the tab's stack, nil when it is not in a window.
    func stackFrame(_ tab: AppTab) -> CGRect? {
        guard let view: UIView = stacks[tab]?.controller?.view, view.window != nil else { return nil }
        return view.convert(view.bounds, to: nil)
    }

    func snapshot(_ tab: AppTab, afterUpdates: Bool) -> UIView? {
        stacks[tab]?.controller?.view.snapshotView(afterScreenUpdates: afterUpdates)
    }

    // MARK: Phases

    /// Puts a snapshot up at once. Every phase ends within 1.5 s, so the layer never keeps swallowing touches.
    @discardableResult
    func show(tab: AppTab, kind: Kind, snapshot: UIView, stack: CGRect, card: CGRect, radius: CGFloat) -> Int {
        finishNow()
        serial += 1
        let number: Int = serial
        var transaction: Transaction = Transaction()
        transaction.disablesAnimations = true
        withTransaction(transaction) {
            phase = Phase(serial: number, tab: tab, kind: kind, snapshot: snapshot, stack: stack, card: card, radius: radius)
        }
        timer = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(1500))
            guard let self, !Task.isCancelled else { return }
            self.finish(number)
        }
        return number
    }

    /// A pushed page with this route on this tab learns its tile through `adopt`.
    func expect(_ route: Route, tab: AppTab, tile: MorphAnchor) {
        pendingRoute = route
        pendingTab = tab
        pendingTile = tile
    }

    func adopt(_ page: MorphPage) {
        guard pendingRoute == page.route, pendingTab == page.tab else { return }
        page.source = pendingTile
        pendingRoute = nil
        pendingTab = nil
        pendingTile = nil
    }

    /// Open: the hole grows to the whole stack. Runs once per phase, on the flight's first frame or after a short wait.
    func grow(_ number: Int) {
        guard !grown, let shown: Phase = phase, shown.serial == number, shown.kind == Kind.open else { return }
        // Before the snapshot is on screen the hole would jump open instead of growing.
        guard appeared == number else {
            growsOnAppear = true
            return
        }
        grown = true
        animate(card: shown.stack, radius: 0)
    }

    /// Open without a flight to wait for: the page lays out first, then the hole grows.
    func growSoon(_ number: Int) {
        Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(60))
            self?.grow(number)
        }
    }

    /// Close: the card shrinks into the tile, following it if the page underneath moves it.
    func shrink(into tile: MorphAnchor) {
        closeTile = tile
        animate(card: tile.frame, radius: tile.geometry.radius)
    }

    func tileMoved(_ anchor: MorphAnchor) {
        guard closeTile === anchor, let shown: Phase = phase, shown.kind == Kind.close,
              anchor.frame.width > 1, anchor.frame != target else { return }
        animate(card: anchor.frame, radius: anchor.geometry.radius)
    }

    func shown(_ number: Int) {
        guard phase?.serial == number else { return }
        appeared = number
        if growsOnAppear {
            growsOnAppear = false
            grow(number)
        }
        guard let start: () -> Void = onShown else { return }
        onShown = nil
        start()
    }

    func fade() {
        guard var faded: Phase = phase else { return }
        let number: Int = faded.serial
        faded.opacity = 0
        withAnimation(.easeInOut(duration: 0.25)) {
            phase = faded
        } completion: {
            self.finish(number)
        }
    }

    func finishNow() {
        timer?.cancel()
        timer = nil
        onShown = nil
        closing = false
        closeTile = nil
        target = CGRect.null
        grown = false
        growsOnAppear = false
        pendingRoute = nil
        pendingTab = nil
        pendingTile = nil
        guard phase != nil else { return }
        var transaction: Transaction = Transaction()
        transaction.disablesAnimations = true
        withTransaction(transaction) {
            phase = nil
        }
    }

    private func animate(card: CGRect, radius: CGFloat) {
        guard let number: Int = phase?.serial else { return }
        target = card
        runs += 1
        let run: Int = runs
        withAnimation(MorphCoordinator.pageAnimation) {
            phase?.card = card
            phase?.radius = radius
        } completion: {
            // A retarget runs on; only the last animation ends the phase.
            if run == self.runs {
                self.finish(number)
            }
        }
    }

    private func finish(_ number: Int) {
        if phase?.serial == number {
            finishNow()
        }
    }
}

private final class WeakNavigation {
    weak var controller: UINavigationController?

    init(controller: UINavigationController) {
        self.controller = controller
    }
}

// MARK: - Views

/// Over one tab's navigation stack, under the tab bar, sidebar and mini player.
struct PageRevealLayer: View {
    let tab: AppTab

    @Environment(AppModel.self) private var app: AppModel
    @State private var bounds: CGRect = CGRect.zero

    var body: some View {
        let phase: PageReveal.Phase? = app.reveal.phase.flatMap { (shown: PageReveal.Phase) -> PageReveal.Phase? in
            shown.tab == tab ? shown : nil
        }
        ZStack(alignment: .topLeading) {
            if let phase {
                SnapshotHost(snapshot: phase.snapshot)
                    .frame(width: phase.stack.width, height: phase.stack.height)
                    .mask(alignment: .topLeading) {
                        RevealShape(
                            card: phase.card.offsetBy(dx: -phase.stack.minX, dy: -phase.stack.minY),
                            radius: phase.radius,
                            inverted: phase.kind == PageReveal.Kind.open
                        )
                        .fill(style: FillStyle(eoFill: true))
                    }
                    .opacity(phase.opacity)
                    .offset(x: phase.stack.minX - bounds.minX, y: phase.stack.minY - bounds.minY)
                    .id(phase.serial)
                    .transition(AnyTransition.identity)
                    .onAppear {
                        app.reveal.shown(phase.serial)
                    }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        // Measured where the snapshot is placed: on the frame that ignores the safe area.
        .onGeometryChange(
            for: CGRect.self,
            of: { (proxy: GeometryProxy) -> CGRect in proxy.frame(in: .global) },
            action: { (next: CGRect) in
                // A resize mid-animation (rotation, sidebar, Stage Manager) leaves the snapshot wrong: end it.
                if next.size != bounds.size, app.reveal.phase?.tab == tab {
                    app.reveal.finishNow()
                }
                bounds = next
            }
        )
        .contentShape(Rectangle())
        // Swallows taps and swipes while the card moves.
        .allowsHitTesting(phase != nil)
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }
}

private struct SnapshotHost: UIViewRepresentable {
    let snapshot: UIView

    func makeUIView(context: Context) -> UIView {
        let container: UIView = UIView()
        container.isUserInteractionEnabled = false
        container.clipsToBounds = true
        place(in: container)
        return container
    }

    func updateUIView(_ view: UIView, context: Context) {
        if snapshot.superview !== view {
            for old: UIView in view.subviews {
                old.removeFromSuperview()
            }
            place(in: view)
        }
    }

    /// A snapshot may keep the source view's origin (an iPad detail column starts past the sidebar).
    private func place(in container: UIView) {
        snapshot.frame = CGRect(origin: CGPoint.zero, size: snapshot.bounds.size)
        container.addSubview(snapshot)
    }
}

/// The card, or with `inverted` everything but the card (filled even-odd).
private struct RevealShape: Shape {
    var card: CGRect
    var radius: CGFloat
    let inverted: Bool

    var animatableData: AnimatablePair<CGRect.AnimatableData, CGFloat> {
        get { AnimatablePair<CGRect.AnimatableData, CGFloat>(card.animatableData, radius) }
        set {
            card.animatableData = newValue.first
            radius = newValue.second
        }
    }

    func path(in rect: CGRect) -> Path {
        var path: Path = Path()
        if inverted {
            path.addRect(rect)
        }
        path.addPath(MorphClip.path(card, radius: radius))
        return path
    }
}

// MARK: - UIKit probes

/// Finds the tab's navigation controller from its root screen.
struct NavigationProbe: UIViewControllerRepresentable {
    let found: (UINavigationController) -> Void

    func makeUIViewController(context: Context) -> NavigationProbeController {
        let controller: NavigationProbeController = NavigationProbeController()
        controller.found = found
        return controller
    }

    func updateUIViewController(_ controller: NavigationProbeController, context: Context) {
        controller.found = found
    }
}

final class NavigationProbeController: UIViewController {
    var found: ((UINavigationController) -> Void)?

    override func viewDidLoad() {
        super.viewDidLoad()
        view.isUserInteractionEnabled = false
    }

    override func didMove(toParent parent: UIViewController?) {
        super.didMove(toParent: parent)
        report()
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        report()
    }

    private func report() {
        if let navigation: UINavigationController = navigationController {
            // Swiping right anywhere on a pushed page would go back, taking the swipe from list rows (Play next,
            // Add to queue); the swipe from the leading edge still goes back.
            navigation.interactiveContentPopGestureRecognizer?.isEnabled = false
            found?(navigation)
        }
    }
}

/// Replaces the tap on the page's system back button (keeping the button, its history menu and the swipe).
struct BackAction: UIViewControllerRepresentable {
    let onBack: () -> Void

    func makeUIViewController(context: Context) -> BackActionController {
        let controller: BackActionController = BackActionController()
        controller.onBack = onBack
        return controller
    }

    func updateUIViewController(_ controller: BackActionController, context: Context) {
        controller.onBack = onBack
        controller.install()
    }
}

final class BackActionController: UIViewController {
    var onBack: (() -> Void)?

    /// The ancestor that is the navigation controller's child: the page.
    private var host: UIViewController? {
        var top: UIViewController = self
        while let parent: UIViewController = top.parent {
            if parent is UINavigationController {
                return top
            }
            top = parent
        }
        return nil
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.isUserInteractionEnabled = false
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        install()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        // Again after SwiftUI has configured the item.
        install()
    }

    private var action: UIAction?

    /// Idempotent: a new action on every SwiftUI update would rebuild the bar's back button each time.
    func install() {
        guard let item: UINavigationItem = host?.navigationItem else { return }
        if let action, item.backAction === action {
            return
        }
        let next: UIAction = action ?? UIAction { [weak self] (_: UIAction) in
            self?.onBack?()
        }
        action = next
        item.backAction = next
    }
}
