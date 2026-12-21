import Shared
import SwiftUI

/// The Podcasts destination, a sidebar tab on iPad and a Library row on Phone: the "New episodes" and
/// "Episodes for later" playlists, then the subscribed shows. Each row opens as a playlist.
struct PodcastsView: View {
    /// False when pushed on the Library tab, where the page keeps its large title.
    let isRoot: Bool

    @State private var box: ScreenBox<PodcastsModel> = ScreenBox<PodcastsModel> { PodcastsModel() }
    /// nil until the model has answered.
    @State private var items: [Item]?

    var body: some View {
        titled(
            // A List for the system swipe actions.
            List {
                if let items, items.isEmpty {
                    ContentUnavailableView {
                        Label(AppTab.podcasts.titleKey, systemImage: AppTab.podcasts.symbol)
                    }
                    .padding(.top, 80)
                    .plainListRow()
                } else if let items {
                    ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                        VStack(spacing: 0) {
                            ItemLink(item: item, siblings: items) {
                                ItemRow(item: item)
                            }
                            .songAccessibilityActions(item)
                            Divider().padding(.leading, Theme.Size.rowArtwork + Theme.Spacing.rowTextGap)
                        }
                        .padding(.horizontal, Theme.Spacing.listMargin)
                        .plainListRow()
                        .songSwipeActions(item)
                    }
                }
            }
            .plainList()
            .reloadable {
                // Only cancellation throws; what was fetched arrives through the items.
                try? await box.model.refresh()
            }
            .task {
                for await next in box.model.items {
                    items = next
                }
            }
        )
    }

    @ViewBuilder
    private func titled(_ content: some View) -> some View {
        let title: Text = Text(AppTab.podcasts.titleKey)
        if isRoot {
            content.rootTitle(title)
        } else {
            content.navigationTitle(title).navigationBarTitleDisplayMode(.large)
        }
    }
}

/// The Moods and genres sidebar destination: the Search tiles under their section titles, each opening its page.
struct MoodsView: View {
    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?

    var body: some View {
        Loader {
            try await app.browseCategories()
        } content: { (categories: [BrowseCategory]) in
            if categories.isEmpty {
                ContentUnavailableView {
                    Label(AppTab.moods.titleKey, systemImage: AppTab.moods.symbol)
                }
            } else {
                ScrollView {
                    SearchCategoriesView(categories: categories, margin: sizeClass == .regular ? Theme.Spacing.padMargin : Theme.Spacing.listMargin)
                }
            }
        }
        .rootTitle(Text(AppTab.moods.titleKey))
    }
}

/// The Charts sidebar destination: the chart sections as shelves.
struct ChartsView: View {
    @State private var box: ScreenBox<ChartsModel> = ScreenBox<ChartsModel> { ChartsModel() }
    @State private var state: ChartsState?

    var body: some View {
        Group {
            if let state, !state.isLoading {
                if state.shelves.isEmpty {
                    ContentUnavailableView {
                        Label(state.error ?? String(localized: "no_results_found"), systemImage: AppTab.charts.symbol)
                    } actions: {
                        Button("retry") {
                            box.model.reload()
                        }
                    }
                } else {
                    ScrollView {
                        ShelfList(shelves: state.shelves).padding(.vertical)
                        // Not lazy, so it is on screen at once and after each page: the few further
                        // chart sections are fetched one after another without waiting for a scroll.
                        Color.clear
                            .frame(height: 1)
                            .task(id: state.shelves.count) {
                                box.model.loadMore()
                            }
                    }
                }
            } else {
                HomeSkeleton()
            }
        }
        .task {
            for await next in box.model.state {
                state = next
            }
        }
        .rootTitle(Text(AppTab.charts.titleKey))
    }
}

/// The Stats sidebar destination: the most played songs, artists and albums of a period.
struct StatsView: View {
    @State private var box: ScreenBox<StatsModel> = ScreenBox<StatsModel> { StatsModel() }
    @State private var state: StatsState?

    private static let periods: [StatsPeriod] = [
        StatsPeriod.week,
        StatsPeriod.month,
        StatsPeriod.threeMonths,
        StatsPeriod.sixMonths,
        StatsPeriod.year,
        StatsPeriod.all,
    ]

    var body: some View {
        Group {
            if let state, !state.isLoading {
                if state.shelves.isEmpty {
                    ContentUnavailableView {
                        Label(AppTab.stats.titleKey, systemImage: AppTab.stats.symbol)
                    }
                } else {
                    ScrollView {
                        ShelfList(shelves: state.shelves).padding(.vertical)
                    }
                }
            } else {
                HomeSkeleton()
            }
        }
        .task {
            for await next in box.model.state {
                state = next
            }
        }
        .rootTitle(Text(AppTab.stats.titleKey))
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Picker(selection: period) {
                        ForEach(StatsView.periods, id: \.self) { (option: StatsPeriod) in
                            Text(verbatim: StatsView.title(option)).tag(option)
                        }
                    } label: {
                        Text(AppTab.stats.titleKey)
                    }
                } label: {
                    Image(systemName: "calendar")
                }
                .accessibilityLabel(Text(verbatim: StatsView.title(period.wrappedValue)))
            }
        }
    }

    private var period: Binding<StatsPeriod> {
        Binding<StatsPeriod>(
            get: { state?.period ?? StatsPeriod.week },
            set: { (chosen: StatsPeriod) in box.model.setPeriod(period: chosen) }
        )
    }

    /// The labels of Android's period chips: "1 week", "3 months", "All".
    private static func title(_ period: StatsPeriod) -> String {
        switch period {
        case .week: return counted("n_week", 1)
        case .month: return counted("n_month", 1)
        case .threeMonths: return counted("n_month", 3)
        case .sixMonths: return counted("n_month", 6)
        case .year: return counted("n_year", 1)
        case .all: return String(localized: "filter_all")
        }
    }

    private static func counted(_ key: String, _ count: Int) -> String {
        String.localizedStringWithFormat(NSLocalizedString(key, comment: ""), count)
    }
}

/// The New releases sidebar destination: YouTube Music's featured release and new music videos.
struct NewReleasesView: View {
    var body: some View {
        Loader {
            try await ExploreKt.releaseShelves()
        } content: { (shelves: [Shelf]) in
            if shelves.isEmpty {
                ContentUnavailableView {
                    Label("new_releases_unavailable", systemImage: AppTab.newReleases.symbol)
                }
            } else {
                ScrollView {
                    ShelfList(shelves: shelves).padding(.vertical)
                }
            }
        }
        .rootTitle(Text(AppTab.newReleases.titleKey))
    }
}
