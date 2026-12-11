import Shared
import SwiftUI

/// Runs `load` once, showing progress, then the content or a retryable error.
struct Loader<Value, Content: View>: View {
    let load: @MainActor () async throws -> Value
    @ViewBuilder let content: (Value) -> Content
    /// Shown instead of the spinner while loading.
    var loading: AnyView? = nil

    @State private var value: Value?
    @State private var failure: String?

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
            } else if let loading {
                loading
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .task {
            if value == nil {
                await run()
            }
        }
    }

    private func run() async {
        failure = nil
        do {
            value = try await load()
        } catch {
            failure = error.localizedDescription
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
