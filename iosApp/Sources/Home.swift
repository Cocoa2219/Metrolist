import Shared
import SwiftUI

/// The Home tab: the home shelves under the system title.
struct HomeView: View {
    @State private var box: ScreenBox<HomeModel> = ScreenBox<HomeModel> { HomeModel() }
    @State private var state: HomeState?
    /// Moods and genres, offered when the home has nothing else; nil until asked for.
    @State private var categories: [BrowseCategory]?
    @Environment(AppModel.self) private var app: AppModel
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @AppStorage("home.signInCardDismissed") private var signInCardDismissed: Bool = false

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                SignInCard(compact: false, margin: metrics.margin, spaceBelow: HomeMetrics.chipsToContent, dismissed: $signInCardDismissed)
                if let state, !state.chips.isEmpty {
                    HomeChipsBar(chips: state.chips, selected: state.selectedChip, loading: state.loadingChip, margin: metrics.margin) { (chip: String) in
                        box.model.toggleChip(title: chip)
                    }
                    .padding(.bottom, HomeMetrics.chipsToContent)
                }
                content
            }
            .padding(.top, HomeMetrics.titleToContent)
            .padding(.bottom, Theme.Spacing.section)
        }
        .reloadable {
            await refresh()
        }
        .task {
            for await state in box.model.state {
                self.state = state
            }
        }
        .rootTitle(Text("home"))
        .toolbar {
            AccountToolbarItem()
        }
    }

    @ViewBuilder
    private var content: some View {
        // While a filter's feed loads, the shelves on screen are the previous feed's: grey shapes instead.
        if let state, !state.isLoading, state.loadingChip == nil {
            if let failure: String = state.error {
                HomeStatusView(
                    title: String(localized: "error_title"),
                    message: failure,
                    systemImage: "wifi.exclamationmark",
                    retry: { retry() }
                )
            } else if state.shelves.isEmpty {
                // Under a filter the tiles would read as its result.
                if state.selectedChip == nil, let categories, !categories.isEmpty {
                    SearchCategoriesView(categories: categories, margin: metrics.margin)
                } else {
                    HomeStatusView(
                        title: String(localized: "home_empty_title"),
                        message: String(localized: "home_empty_desc"),
                        systemImage: "music.note.house",
                        retry: { retry() }
                    )
                    .task(id: state.selectedChip == nil) {
                        if state.selectedChip == nil {
                            await loadCategories()
                        }
                    }
                }
            } else {
                LazyVStack(alignment: .leading, spacing: 0) {
                    ForEach(Array(state.shelves.enumerated()), id: \.offset) { _, shelf in
                        HomeShelfSection(shelf: shelf, metrics: metrics)
                    }
                    // Reaching the end asks for the next page of the feed, and again after each page
                    // that leaves the end on screen.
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

    private var metrics: HomeMetrics {
        HomeMetrics(regular: sizeClass == .regular)
    }

    private func retry() {
        Task {
            await refresh()
            if state?.shelves.isEmpty == true, state?.selectedChip == nil {
                await loadCategories()
            }
        }
    }

    private func loadCategories() async {
        guard categories?.isEmpty ?? true else { return }
        categories = try? await app.browseCategories()
    }

    private func refresh() async {
        // Only cancellation throws; the outcome arrives through the state.
        try? await box.model.refresh()
    }
}

/// Home measurements that differ between compact width and iPad (ipad.md section 3).
struct HomeMetrics {
    let regular: Bool

    static let rankWidth: CGFloat = 24
    static let titleToContent: CGFloat = 9
    static let chipGap: CGFloat = 8
    static let chipsToContent: CGFloat = 16

    var margin: CGFloat { regular ? Theme.Spacing.padMargin : Theme.Spacing.margin }
    var card: CGFloat { regular ? 170 : Theme.Size.card }
    var topPickGap: CGFloat { regular ? 12 : Theme.Spacing.topPickGap }
}

/// The feed's filters in one scrolling row, sized as the Search chips. Tapping the selected one clears it.
struct HomeChipsBar: View {
    let chips: [String]
    let selected: String?
    /// The chip whose feed is on its way.
    let loading: String?
    let margin: CGFloat
    let toggle: (String) -> Void

    var body: some View {
        ScrollView(.horizontal) {
            GlassEffectContainer(spacing: HomeMetrics.chipGap) {
                HStack(spacing: HomeMetrics.chipGap) {
                    ForEach(chips, id: \.self) { (chip: String) in
                        button(chip)
                    }
                }
            }
        }
        .contentMargins(.horizontal, margin, for: .scrollContent)
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
    }

    private func button(_ chip: String) -> some View {
        let isSelected: Bool = chip == selected
        return Button {
            toggle(chip)
        } label: {
            GlassChipLabel(title: Text(verbatim: chip), isSelected: isSelected, isLoading: chip == loading)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(isSelected ? AccessibilityTraits.isSelected : AccessibilityTraits())
    }
}

/// One home shelf: its header and its carousel.
struct HomeShelfSection: View {
    let shelf: Shelf
    let metrics: HomeMetrics

    var body: some View {
        VStack(alignment: .leading, spacing: headerGap) {
            // No "see all" link: a home shelf already shows all of its items.
            SectionHeader(title: shelf.title, label: shelf.label, thumbnail: shelf.thumbnail, roundThumbnail: shelf.isThumbnailRound)
                // SectionHeader brings the compact margin itself.
                .padding(.horizontal, metrics.margin - Theme.Spacing.margin)
            carousel
        }
        .padding(.bottom, gapBelow)
    }

    // Measured on the Home frames: a top-pick card's caption sits close under the shelf title, and a
    // square card's two text lines are followed almost directly by the next title.
    private var headerGap: CGFloat {
        shelf.style == ShelfStyle.topPicks ? 4 : 16
    }

    private var gapBelow: CGFloat {
        shelf.style == ShelfStyle.cards ? 10 : 24
    }

    @ViewBuilder
    private var carousel: some View {
        if shelf.style == ShelfStyle.songs {
            HomeSongPages(items: shelf.items, ranked: isChart, margin: metrics.margin)
        } else if shelf.style == ShelfStyle.topPicks {
            HomeCarousel(spacing: metrics.topPickGap, margin: metrics.margin) {
                ForEach(Array(shelf.items.enumerated()), id: \.offset) { _, item in
                    ItemLink(item: item, siblings: shelf.items) {
                        TopPickCard(item: item)
                    }
                }
            }
        } else {
            let reservesSquare: Bool = shelf.items.mixesVideoFrames
            HomeCarousel(spacing: Theme.Spacing.cardGap, margin: metrics.margin) {
                ForEach(Array(shelf.items.enumerated()), id: \.offset) { _, item in
                    ItemLink(item: item, siblings: shelf.items) {
                        SquareCard(item: item, size: metrics.card, reservesSquare: reservesSquare)
                    }
                }
            }
        }
    }

    /// The shelf model has no chart flag; the sample home names its chart shelf "Charts".
    private var isChart: Bool {
        shelf.title == "Charts"
    }
}

/// The shared carousel with a margin that can follow the size class.
struct HomeCarousel<Content: View>: View {
    let spacing: CGFloat
    let margin: CGFloat
    @ViewBuilder let content: () -> Content

    var body: some View {
        ScrollView(.horizontal) {
            LazyHStack(alignment: .top, spacing: spacing) {
                content()
            }
            .scrollTargetLayout()
        }
        .contentMargins(.horizontal, margin, for: .scrollContent)
        .scrollTargetBehavior(.viewAligned)
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
    }
}

/// Songs in columns of four that page horizontally; a chart shows each song's position.
struct HomeSongPages: View {
    let items: [Item]
    let ranked: Bool
    let margin: CGFloat

    private static let rowsPerPage: Int = 4

    var body: some View {
        HomeCarousel(spacing: Theme.Spacing.cardGap, margin: margin) {
            ForEach(Array(pages.enumerated()), id: \.offset) { pageIndex, page in
                VStack(spacing: 0) {
                    ForEach(Array(page.enumerated()), id: \.offset) { rowIndex, item in
                        HomeSongRow(
                            item: item,
                            rank: ranked ? pageIndex * HomeSongPages.rowsPerPage + rowIndex + 1 : nil,
                            showsSeparator: rowIndex < page.count - 1
                        )
                    }
                }
                .containerRelativeFrame(.horizontal) { length, _ in
                    min(max(length - 60, 240), 420)
                }
            }
        }
    }

    private var pages: [[Item]] {
        let size: Int = HomeSongPages.rowsPerPage
        return stride(from: 0, to: items.count, by: size).map { (start: Int) -> [Item] in
            Array(items[start..<min(start + size, items.count)])
        }
    }
}

struct HomeSongRow: View {
    let item: Item
    let rank: Int?
    let showsSeparator: Bool

    var body: some View {
        // No siblings: as on Android, a tapped song plays its radio, not the shelf.
        ItemLink(item: item, siblings: []) {
            HStack(spacing: Theme.Spacing.rowTextGap) {
                if let rank {
                    Text(verbatim: String(rank))
                        .font(Theme.Fonts.headline)
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                        .frame(width: HomeMetrics.rankWidth)
                }
                ItemRow(item: item, artworkSize: Theme.Size.mediumRowArtwork)
            }
        }
        .overlay(alignment: .bottom) {
            if showsSeparator {
                Divider().padding(.leading, separatorInset)
            }
        }
    }

    /// The separator runs under the text only.
    private var separatorInset: CGFloat {
        let artwork: CGFloat = Theme.Size.mediumRowArtwork + Theme.Spacing.rowTextGap
        return rank == nil ? artwork : artwork + HomeMetrics.rankWidth + Theme.Spacing.rowTextGap
    }
}

/// Error and empty states.
struct HomeStatusView: View {
    let title: String
    let message: String
    let systemImage: String
    let retry: () -> Void

    var body: some View {
        ContentUnavailableView {
            Label {
                Text(verbatim: title)
            } icon: {
                Image(systemName: systemImage)
            }
        } description: {
            Text(verbatim: message)
        } actions: {
            Button("retry", action: retry)
                .buttonStyle(.glass)
        }
        .frame(maxWidth: .infinity)
        .padding(.top, 80)
    }
}

/// Grey stand-ins in the shape of the first shelves while the home loads.
struct HomeSkeleton: View {
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?

    var body: some View {
        let metrics: HomeMetrics = HomeMetrics(regular: sizeClass == .regular)
        return VStack(alignment: .leading, spacing: Theme.Spacing.section) {
            shelf(width: Theme.Size.topPickWidth, height: Theme.Size.topPickHeight, radius: Theme.Radius.topPick)
            shelf(width: metrics.card, height: metrics.card, radius: Theme.Radius.card)
            shelf(width: metrics.card, height: metrics.card, radius: Theme.Radius.card)
        }
        .padding(.leading, metrics.margin)
        .frame(maxWidth: .infinity, alignment: .leading)
        .clipped()
        .frame(maxHeight: .infinity, alignment: .top)
        .skeleton()
    }

    private func shelf(width: CGFloat, height: CGFloat, radius: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: Theme.Spacing.headerToContent) {
            RoundedRectangle(cornerRadius: 6, style: .continuous)
                .fill(.quaternary)
                .frame(width: 180, height: 24)
            // An overlay, so the placeholders run off the trailing edge without widening the page.
            Color.clear
                .frame(height: height)
                .overlay(alignment: .leading) {
                    HStack(spacing: Theme.Spacing.cardGap) {
                        ForEach(0..<4, id: \.self) { _ in
                            RoundedRectangle(cornerRadius: radius, style: .continuous)
                                .fill(.quaternary)
                                .frame(width: width, height: height)
                        }
                    }
                    .fixedSize()
                }
        }
    }
}
