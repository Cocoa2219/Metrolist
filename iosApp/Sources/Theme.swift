import SwiftUI

/// Metrics, colours and type styles measured from the design specs; screens share these instead of literals.
enum Theme {
    /// The app tint (#FF2D55).
    static let accent: Color = Color(red: 1.0, green: 45.0 / 255.0, blue: 85.0 / 255.0)

    enum Size {
        /// Square carousel card (album, playlist, artist circle).
        static let card: CGFloat = 154
        static let topPickWidth: CGFloat = 242
        static let topPickHeight: CGFloat = 323
        static let topPickFooter: CGFloat = 81
        /// Library pinned grid cell.
        static let pinnedCell: CGFloat = 112
        /// Two-column grid cell on a 402 pt screen; use a flexible grid and treat this as the ideal.
        static let gridCell: CGFloat = 180
        /// Song, artist and recent-search rows.
        static let rowArtwork: CGFloat = 48
        /// Search results and carousel song rows.
        static let mediumRowArtwork: CGFloat = 52
        static let playlistRowArtwork: CGFloat = 60
        static let rowHeight: CGFloat = 56
        static let mediumRowHeight: CGFloat = 60
        static let searchRowHeight: CGFloat = 66
        static let playlistRowHeight: CGFloat = 76
        static let categoryRowHeight: CGFloat = 52
        static let trackRowHeight: CGFloat = 48
        static let miniPlayerArtwork: CGFloat = 32
        static let miniPlayerHeight: CGFloat = 48
        static let padMiniPlayerWidth: CGFloat = 700
        static let padMiniPlayerHeight: CGFloat = 66
        static let padMiniPlayerArtwork: CGFloat = 40
        /// Play / Shuffle buttons.
        static let buttonHeight: CGFloat = 50
        static let avatar: CGFloat = 44
        static let glassButton: CGFloat = 44
        static let searchTileHeight: CGFloat = 105
        static let explicitBadge: CGFloat = 14
        /// Album cover on the album page (iPhone) and in the iPad header.
        static let detailArtwork: CGFloat = 250
        static let nowPlayingArtwork: CGFloat = 354
        static let nowPlayingThumbnail: CGFloat = 60
        /// Scrubber and volume track thickness.
        static let sliderTrack: CGFloat = 7
    }

    enum Spacing {
        /// Content margin on compact width (large titles use the system's 16).
        static let margin: CGFloat = 20
        static let listMargin: CGFloat = 16
        static let padMargin: CGFloat = 24
        static let nowPlayingMargin: CGFloat = 32
        static let cardGap: CGFloat = 14
        static let topPickGap: CGFloat = 10
        static let gridGap: CGFloat = 10
        static let cardTextGap: CGFloat = 8
        /// Between the bottom of one shelf and the header of the next.
        static let section: CGFloat = 30
        static let headerToContent: CGFloat = 12
        static let rowTextGap: CGFloat = 11
        static let buttonGap: CGFloat = 10
    }

    enum Radius {
        static let card: CGFloat = 10
        static let topPick: CGFloat = 16
        static let rowArtwork: CGFloat = 4
        static let miniPlayerArtwork: CGFloat = 7
        static let button: CGFloat = 10
        static let searchTile: CGFloat = 14
        static let explicitBadge: CGFloat = 3
        static let nowPlayingArtwork: CGFloat = 12
    }

    /// Type styles; each is the Dynamic Type style whose default size is the measured one.
    enum Fonts {
        /// 34 bold
        static let largeTitle: Font = Font.largeTitle.bold()
        /// 22 bold
        static let sectionHeader: Font = Font.title2.bold()
        /// 20 semibold (album page title)
        static let detailTitle: Font = Font.title3.weight(.semibold)
        /// 17 regular
        static let rowTitle: Font = Font.body
        /// 17 semibold (inline titles, button labels)
        static let headline: Font = Font.body.weight(.semibold)
        /// 15 regular
        static let rowSubtitle: Font = Font.subheadline
        /// 15 regular
        static let cardTitle: Font = Font.subheadline
        /// 15 medium (top-pick footer)
        static let cardFooter: Font = Font.subheadline.weight(.medium)
        /// 13 regular
        static let footnote: Font = Font.footnote
        /// 13 semibold
        static let miniPlayerTitle: Font = Font.footnote.weight(.semibold)
        /// 12 medium (pinned captions, meta lines)
        static let caption: Font = Font.caption.weight(.medium)
        /// 11 regular
        static let miniPlayerSubtitle: Font = Font.caption2
        /// 11 medium (time labels)
        static let time: Font = Font.caption2.weight(.medium).monospacedDigit()
        /// 34 bold (active lyric line)
        static let lyric: Font = Font.largeTitle.bold()
    }

    /// Card shadows exist in light mode only.
    static func cardShadow(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color.clear : Color.black.opacity(0.14)
    }

    static func time(_ seconds: Double) -> String {
        let total: Int = max(0, Int(seconds.rounded(.down)))
        let minutes: Int = total / 60
        let rest: Int = total % 60
        return rest < 10 ? "\(minutes):0\(rest)" : "\(minutes):\(rest)"
    }
}

extension Color {
    /// 0xRRGGBB
    init(hex: Int64) {
        self.init(
            red: Double((hex >> 16) & 0xFF) / 255.0,
            green: Double((hex >> 8) & 0xFF) / 255.0,
            blue: Double(hex & 0xFF) / 255.0
        )
    }
}
