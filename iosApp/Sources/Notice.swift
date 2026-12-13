import SwiftUI

/// A short message above the mini player: what a swipe or menu action did, or why it failed.
struct Notice: Identifiable {
    let id: UUID = UUID()
    let text: String
    let symbol: String
    let undo: (@MainActor () -> Void)?
}

private struct Removal {
    static let lifetime: TimeInterval = 600

    let title: String
    /// False for a count ("3 albums"), which is not a name to quote.
    let quoted: Bool
    let action: String
    let restore: @MainActor () -> Void
    let remove: @MainActor () -> Void
    let at: Date

    func renewed() -> Removal {
        Removal(title: title, quoted: quoted, action: action, restore: restore, remove: remove, at: Date.now)
    }

    var removedText: String {
        String(format: String(localized: quoted ? "removed_notice" : "removed_count_notice"), title)
    }

    var restoredText: String {
        String(format: String(localized: quoted ? "restored_notice" : "restored_count_notice"), title)
    }
}

/// The one notice on screen; a new one replaces it.
@MainActor
@Observable
final class NoticeCenter {
    static let shared: NoticeCenter = NoticeCenter()

    private(set) var current: Notice?
    @ObservationIgnored private var dismissal: Task<Void, Never>?
    /// The undo manager of the window showing the banner.
    // ponytail: one for the app; with two iPad windows the last one to show a banner holds it.
    @ObservationIgnored weak var undoManager: UndoManager?

    /// A removal the notice and the undo manager (shake, three-finger swipe, Cmd-Z) can take back and redo,
    /// each for 10 minutes. `restore` and `remove` do nothing when their target is gone.
    func removed(
        _ title: String,
        quoted: Bool = true,
        action: String,
        restore: @escaping @MainActor () -> Void,
        remove: @escaping @MainActor () -> Void
    ) {
        let removal: Removal = Removal(title: title, quoted: quoted, action: action, restore: restore, remove: remove, at: Date.now)
        registerUndo(removal)
        show(removal.removedText, symbol: "trash") { [weak self] in
            guard let self else { return }
            if let manager: UndoManager = undoManager, manager.canUndo {
                manager.undo()
            } else {
                undo(removal)
            }
        }
    }

    private func registerUndo(_ removal: Removal) {
        undoManager?.registerUndo(withTarget: self) { (center: NoticeCenter) in
            MainActor.assumeIsolated { center.undo(removal) }
        }
        undoManager?.setActionName(removal.action)
    }

    private func undo(_ removal: Removal) {
        guard Date.now.timeIntervalSince(removal.at) < Removal.lifetime else { return }
        removal.restore()
        show(removal.restoredText, symbol: "arrow.uturn.backward")
        // Registered while undoing, so it is the redo.
        undoManager?.registerUndo(withTarget: self) { (center: NoticeCenter) in
            MainActor.assumeIsolated {
                removal.remove()
                center.registerUndo(removal.renewed())
                center.show(removal.removedText, symbol: "trash")
            }
        }
        undoManager?.setActionName(removal.action)
    }

    func show(_ text: String, symbol: String, undo: (@MainActor () -> Void)? = nil) {
        let notice: Notice = Notice(text: text, symbol: symbol, undo: undo)
        current = notice
        AccessibilityNotification.Announcement(text).post()
        dismissal?.cancel()
        dismissal = Task { [weak self] in
            // Longer when there is something to undo.
            try? await Task.sleep(for: .seconds(undo == nil ? 2.5 : 5))
            if !Task.isCancelled {
                self?.dismiss(notice.id)
            }
        }
    }

    func dismiss(_ id: UUID) {
        if current?.id == id {
            current = nil
        }
    }
}

/// Shows the current notice as a glass capsule; place it just above the mini player.
struct NoticeBanner: View {
    private let center: NoticeCenter = NoticeCenter.shared
    @Environment(\.undoManager) private var undoManager: UndoManager?

    var body: some View {
        ZStack {
            if let notice: Notice = center.current {
                HStack(spacing: 10) {
                    Image(systemName: notice.symbol)
                        .foregroundStyle(Theme.accent)
                    Text(verbatim: notice.text)
                        .lineLimit(2)
                    if let undo = notice.undo {
                        Button("undo") {
                            center.dismiss(notice.id)
                            undo()
                        }
                        .fontWeight(.semibold)
                        .foregroundStyle(Theme.accent)
                    }
                }
                .font(.subheadline.weight(.medium))
                .padding(.horizontal, 16)
                .padding(.vertical, 10)
                .glassEffect(.regular, in: .capsule)
                .id(notice.id)
                .transition(.move(edge: .bottom).combined(with: .opacity))
                .onTapGesture {
                    center.dismiss(notice.id)
                }
            }
        }
        .animation(.snappy, value: center.current?.id)
        .frame(maxWidth: .infinity)
        .onAppear {
            center.undoManager = undoManager
        }
        .onChange(of: undoManager) {
            center.undoManager = undoManager
        }
    }
}

/// While offline, a line under the top bar says so.
struct OfflineBanner: ViewModifier {
    @Environment(AppModel.self) private var app: AppModel

    func body(content: Content) -> some View {
        content
            .safeAreaInset(edge: .top, spacing: 0) {
                if !app.isOnline {
                    Label("offline_banner", systemImage: "wifi.slash")
                        .font(.footnote.weight(.medium))
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 6)
                        .glassEffect(.regular, in: .capsule)
                        .padding(.vertical, 4)
                        .transition(.move(edge: .top).combined(with: .opacity))
                }
            }
            .animation(.snappy, value: app.isOnline)
    }
}

extension View {
    func offlineBanner() -> some View {
        modifier(OfflineBanner())
    }
}
