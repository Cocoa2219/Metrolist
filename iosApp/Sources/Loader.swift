import SwiftUI

/// Runs `load` once, showing progress, then the content or a retryable error.
struct Loader<Value, Content: View>: View {
    let load: @MainActor () async throws -> Value
    @ViewBuilder let content: (Value) -> Content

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
