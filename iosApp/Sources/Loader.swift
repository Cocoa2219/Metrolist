import Shared
import SwiftUI
import UIKit

/// Runs `load` once, showing progress, then the content or a retryable error.
struct Loader<Value, Content: View>: View {
    let load: @MainActor () async throws -> Value
    let content: (Value) -> Content
    /// Shown instead of plain rows while loading.
    let loading: AnyView?

    @State private var value: Value?
    @State private var failure: String?
    /// The error's own text, kept for copying: it is not something to show.
    @State private var failureDetail: String = ""
    @Environment(AppModel.self) private var app: AppModel

    /// With an `initial` value (a cached page) the content shows from the first frame and `load` does not run.
    init(
        load: @escaping @MainActor () async throws -> Value,
        @ViewBuilder content: @escaping (Value) -> Content,
        loading: AnyView? = nil,
        initial: Value? = nil
    ) {
        self.load = load
        self.content = content
        self.loading = loading
        _value = State(initialValue: initial)
    }

    var body: some View {
        Group {
            if let value {
                content(value)
            } else if let failure {
                ContentUnavailableView {
                    Label(failure, systemImage: "wifi.exclamationmark")
                } actions: {
                    Button("retry") {
                        Task { await run() }
                    }
                }
                .contextMenu {
                    Button {
                        UIPasteboard.general.string = failureDetail
                    } label: {
                        Label("copy", systemImage: "doc.on.doc")
                    }
                }
            } else if let loading {
                loading
            } else {
                SkeletonRows()
            }
        }
        .task {
            if value == nil {
                await run()
            }
        }
        // A page that failed while offline loads again when the connection is back.
        .onChange(of: app.isOnline) { (_: Bool, online: Bool) in
            if online && failure != nil {
                Task { await run() }
            }
        }
    }

    private func run() async {
        failure = nil
        do {
            value = try await load()
        } catch {
            failureDetail = error.localizedDescription
            failure = ScreenModelKt.isOnline() ? String(localized: "page_load_failed") : String(localized: "error_no_internet")
        }
    }
}

/// Holds a Kotlin screen model in `@State` and closes it when the view's state goes away. The model
/// is made on first use: SwiftUI evaluates a `@State` default each time the view is initialised and
/// keeps only the first box, so the others must cost nothing.
final class ScreenBox<Model: ScreenModel> {
    private let make: () -> Model
    private var made: Model?

    init(_ make: @escaping () -> Model) {
        self.make = make
    }

    var model: Model {
        if let made {
            return made
        }
        let model: Model = make()
        made = model
        return model
    }

    deinit {
        made?.close()
    }
}
