import Shared
import SwiftUI

/// A sidebar destination whose screen does not exist yet.
struct ComingSoonView: View {
    let tab: AppTab

    var body: some View {
        ContentUnavailableView {
            Label(tab.titleKey, systemImage: tab.symbol)
        }
        .navigationTitle(tab.titleKey)
        .rootTitleDisplayMode()
    }
}

/// The Moods and genres sidebar destination: the browse categories, each opening its page.
struct MoodsView: View {
    var body: some View {
        Loader {
            try await BrowseKt.browseCategories()
        } content: { (categories: [BrowseCategory]) in
            if categories.isEmpty {
                ContentUnavailableView {
                    Label(AppTab.moods.titleKey, systemImage: AppTab.moods.symbol)
                }
            } else {
                List(categories, id: \.id) { (category: BrowseCategory) in
                    NavigationLink(value: Route.category(id: category.id, title: category.title)) {
                        Text(verbatim: category.title)
                    }
                }
            }
        }
        .navigationTitle(AppTab.moods.titleKey)
        .rootTitleDisplayMode()
    }
}
