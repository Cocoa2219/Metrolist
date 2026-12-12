import SwiftUI

/// A short message above the mini player: what a swipe or menu action did, or why it failed.
struct Notice: Identifiable {
    let id: UUID = UUID()
    let text: String
    let symbol: String
    let undo: (@MainActor () -> Void)?
}

/// The one notice on screen; a new one replaces it.
@MainActor
@Observable
final class NoticeCenter {
    static let shared: NoticeCenter = NoticeCenter()

    private(set) var current: Notice?
    @ObservationIgnored private var dismissal: Task<Void, Never>?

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
    }
}
