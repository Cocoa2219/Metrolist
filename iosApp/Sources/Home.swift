import Shared
import SwiftUI

/// The Home tab: a title row with the account button, then the home shelves.
struct HomeView: View {
    @State private var shelves: [Shelf]?
    @State private var failure: String?
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                HomeTitleRow(leading: metrics.titleMargin, trailing: metrics.titleTrailing)
                content
            }
            .padding(.bottom, Theme.Spacing.section)
        }
        .scrollEdgeEffectStyle(.soft, for: .top)
        .refreshable {
            await load()
        }
        .task {
            if shelves == nil {
                await load()
            }
        }
        .navigationTitle("home")
        // The title is drawn in the content so that the avatar shares its line.
        .toolbar(.hidden, for: .navigationBar)
    }

    @ViewBuilder
    private var content: some View {
        if let shelves {
            if shelves.isEmpty {
                HomeStatusView(
                    title: "Nothing to show yet",
                    message: "Pull down to refresh, or turn on sample data in the account sheet.",
                    systemImage: "music.note.house",
                    retry: { retry() }
                )
            } else {
                LazyVStack(alignment: .leading, spacing: 0) {
                    ForEach(Array(shelves.enumerated()), id: \.offset) { _, shelf in
                        HomeShelfSection(shelf: shelf, metrics: metrics)
                    }
                }
                .padding(.top, metrics.titleToContent)
            }
        } else if let failure {
            HomeStatusView(
                title: String(localized: "error_title"),
                message: failure,
                systemImage: "wifi.exclamationmark",
                retry: { retry() }
            )
        } else {
            HomeSkeleton(metrics: metrics)
                .padding(.top, metrics.titleToContent)
        }
    }

    private var metrics: HomeMetrics {
        HomeMetrics(regular: sizeClass == .regular)
    }

    private func retry() {
        failure = nil
        Task {
            await load()
        }
    }

    private func load() async {
        do {
            let loaded: [Shelf] = try await BrowseKt.home()
            shelves = loaded.filter { !$0.items.isEmpty }
            failure = nil
        } catch {
            // A failed refresh keeps what is already on screen.
            if shelves == nil && !Task.isCancelled {
                failure = error.localizedDescription
            }
        }
    }
}

/// Home measurements that differ between compact width and iPad (ipad.md section 3).
struct HomeMetrics {
    let regular: Bool

    static let rankWidth: CGFloat = 24

    var titleMargin: CGFloat { regular ? Theme.Spacing.padMargin : Theme.Spacing.listMargin }
    var titleTrailing: CGFloat { regular ? 10 : Theme.Spacing.listMargin }
    var titleToContent: CGFloat { regular ? 32 : 9 }
    var margin: CGFloat { regular ? Theme.Spacing.padMargin : Theme.Spacing.margin }
    var card: CGFloat { regular ? 170 : Theme.Size.card }
    var topPickGap: CGFloat { regular ? 12 : Theme.Spacing.topPickGap }
}

/// "Home" in the large-title style with the account button on the same line.
struct HomeTitleRow: View {
    let leading: CGFloat
    let trailing: CGFloat

    @Environment(\.colorScheme) private var colorScheme: ColorScheme

    var body: some View {
        HStack(alignment: .center, spacing: 12) {
            Text("home")
                .font(Theme.Fonts.largeTitle)
                .foregroundStyle(colorScheme == .dark ? Color.white : Color(white: 0.2))
                .lineLimit(1)
                .minimumScaleFactor(0.7)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 0)
            AccountButton()
        }
        .frame(minHeight: Theme.Size.avatar)
        .padding(.leading, leading)
        .padding(.trailing, trailing)
    }
}

/// One home shelf: its header (a "see all" link except on top picks) and its carousel.
struct HomeShelfSection: View {
    let shelf: Shelf
    let metrics: HomeMetrics

    var body: some View {
        VStack(alignment: .leading, spacing: headerGap) {
            SectionHeader(title: shelf.title, route: seeAll)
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

    private var seeAll: Route? {
        shelf.style == ShelfStyle.topPicks ? nil : Route.items(title: shelf.title, items: shelf.items)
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
            HomeCarousel(spacing: Theme.Spacing.cardGap, margin: metrics.margin) {
                ForEach(Array(shelf.items.enumerated()), id: \.offset) { _, item in
                    ItemLink(item: item, siblings: shelf.items) {
                        SquareCard(item: item, size: metrics.card)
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
                            siblings: items,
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
    let siblings: [Item]
    let rank: Int?
    let showsSeparator: Bool

    var body: some View {
        ItemLink(item: item, siblings: siblings) {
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

/// Error and empty states; the title row above stays, so the account sheet remains reachable.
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
    let metrics: HomeMetrics

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Spacing.section) {
            shelf(width: Theme.Size.topPickWidth, height: Theme.Size.topPickHeight, radius: Theme.Radius.topPick)
            shelf(width: metrics.card, height: metrics.card, radius: Theme.Radius.card)
            shelf(width: metrics.card, height: metrics.card, radius: Theme.Radius.card)
        }
        .padding(.leading, metrics.margin)
        .frame(maxWidth: .infinity, alignment: .leading)
        .clipped()
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: "Loading"))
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
