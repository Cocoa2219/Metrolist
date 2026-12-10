import Shared
import SwiftUI

struct SearchView: View {
    @State private var query = ""
    @State private var sections: [SearchSummary] = []
    @State private var failure: String?

    var body: some View {
        NavigationStack {
            List {
                ForEach(sections, id: \.title) { section in
                    Section(section.title) {
                        ForEach(section.items, id: \.id) { item in
                            HStack {
                                AsyncImage(url: item.thumbnail.flatMap { URL(string: $0) }) { image in
                                    image.resizable()
                                } placeholder: {
                                    Color.secondary.opacity(0.2)
                                }
                                .frame(width: 48, height: 48)
                                .clipShape(.rect(cornerRadius: 6))
                                Text(item.title).lineLimit(1)
                            }
                        }
                    }
                }
            }
            .overlay {
                if let failure {
                    ContentUnavailableView(failure, systemImage: "wifi.exclamationmark")
                }
            }
            .navigationTitle(Text("search"))
            .searchable(text: $query)
            .onSubmit(of: .search) {
                Task { await search() }
            }
        }
    }

    private func search() async {
        do {
            sections = try await SearchBridgeKt.searchSummary(query: query)
            failure = nil
        } catch {
            failure = error.localizedDescription
        }
    }
}
