import ImageIO
import Shared
import SwiftUI
import UIKit
import UniformTypeIdentifiers

// MARK: - Artwork

/// A remote image that fills whatever frame it is given; `pixels` is the longest edge it will be shown at.
struct RemoteImage: View {
    let url: String?
    let pixels: Int
    /// A music video's frame: its 16:9 source in place of the square crop.
    var video: Bool = false

    @Environment(\.morphAnchor) private var anchor: MorphAnchor?
    /// Loads started again after a failure.
    @State private var attempt: Int = 0
    /// The last picture loaded and the `url` it is of: it stays while a sharper one of the same artwork loads.
    @State private var loaded: (url: String?, image: UIImage)?
    /// The thumbnail found for a video while this view was on screen, with the `url` it is for.
    @State private var videoSource: (url: String?, source: URL)?

    var body: some View {
        let source: URL? = video ? (videoSource?.url == url ? videoSource?.source : nil) ?? VideoArtwork.shared.url(for: url, pixels: pixels) : resolved
        // Read in place, so that a cell scrolled back into view has its picture on its first frame.
        let shown: UIImage? = source.flatMap(RemoteImageCache.image(for:)) ?? (loaded?.url == url ? loaded?.image : nil)
        Group {
            if let shown {
                let image: Image = Image(uiImage: shown)
                image.resizable().aspectRatio(contentMode: .fill)
                    .onChange(of: ObjectIdentifier(shown), initial: true) {
                        anchor?.loaded(image, url: url)
                    }
            } else {
                placeholder
            }
        }
        .onChange(of: url, initial: true) { (_: String?, new: String?) in
            anchor?.show(url: new)
        }
        .task(id: LoadKey(source: source, attempt: attempt)) {
            guard let source else { return }
            let requested: String? = url
            // Held here too, as the cache may let it go while the view is on screen.
            if let cached: UIImage = RemoteImageCache.image(for: source) {
                loaded = (requested, cached)
                return
            }
            if let image: UIImage = await RemoteImageCache.load(source) {
                loaded = (requested, image)
            } else if !Task.isCancelled, attempt < 2 {
                attempt += 1
            }
        }
        .task(id: video ? url : nil) {
            if video, let url, let found: URL = await VideoArtwork.shared.resolve(url, pixels: pixels) {
                videoSource = (url, found)
            }
        }
    }

    private struct LoadKey: Equatable {
        let source: URL?
        let attempt: Int
    }

    @ViewBuilder
    private var placeholder: some View {
        // The image a flight arrived with stands in until this size of it has loaded; with no image at
        // all (nothing playing) it would show the last track's.
        // A page's skeleton cover (no URL yet) keeps the picture its tile's flight left.
        if url != nil || anchor?.role == MorphRole.header, let held: Image = anchor?.placeholder {
            held.resizable().aspectRatio(contentMode: .fill)
        } else if url == nil {
            Rectangle().fill(.quaternary)
                .overlay {
                    Image(systemName: "music.note")
                        .font(.system(size: CGFloat(pixels) / 6))
                        .foregroundStyle(.secondary)
                }
        } else {
            Rectangle().fill(.quaternary)
        }
    }

    private var resolved: URL? {
        guard let sized: String = BrowseKt.artworkUrl(url: url, pixels: Int32(pixels)) else { return nil }
        return URL(string: sized)
    }
}

/// Decoded pictures kept in memory, so that a view made again for the same artwork shows it at once.
enum RemoteImageCache {
    private static let images: NSCache<NSURL, UIImage> = {
        let cache: NSCache<NSURL, UIImage> = NSCache<NSURL, UIImage>()
        cache.totalCostLimit = 64 * 1024 * 1024
        return cache
    }()

    static func image(for url: URL) -> UIImage? {
        images.object(forKey: url as NSURL)
    }

    /// Downloads and decodes the picture, then keeps it; nil when it could not be loaded.
    static func load(_ url: URL) async -> UIImage? {
        guard let response: (Data, URLResponse) = try? await URLSession.shared.data(from: url),
              let image: UIImage = UIImage(data: response.0) else { return nil }
        let decoded: UIImage = await image.byPreparingForDisplay() ?? image
        let cost: Int = (decoded.cgImage?.bytesPerRow ?? 0) * (decoded.cgImage?.height ?? 0)
        images.setObject(decoded, forKey: url as NSURL, cost: cost)
        return decoded
    }
}

/// Which thumbnail of a music video to show, asked once per video: the sharper ones are not published
/// for every video, and a missing one answers with a grey stand-in picture instead of failing to load.
/// Not observed: a view reads what is known when it is made and is told of its own video's answer.
@MainActor
final class VideoArtwork {
    static let shared: VideoArtwork = VideoArtwork()

    private var urls: [String: URL] = [:]

    /// The thumbnail found for [source], else the smallest one, which every video has, while the others are asked about.
    func url(for source: String?, pixels: Int) -> URL? {
        guard let source else { return nil }
        return urls[source] ?? candidates(source, pixels: pixels).last
    }

    /// The thumbnail to show; nil when the asking was cut short.
    func resolve(_ source: String, pixels: Int) async -> URL? {
        if let known: URL = urls[source] {
            return known
        }
        let candidates: [URL] = self.candidates(source, pixels: pixels)
        var found: URL? = candidates.last
        for candidate: URL in candidates.dropLast() {
            var request: URLRequest = URLRequest(url: candidate)
            request.httpMethod = "HEAD"
            let answer: (Data, URLResponse)? = try? await URLSession.shared.data(for: request)
            if (answer?.1 as? HTTPURLResponse)?.statusCode == 200 {
                found = candidate
                break
            }
        }
        // A cancelled request also ends up here; it says nothing about which thumbnails exist.
        guard !Task.isCancelled else { return nil }
        urls[source] = found
        return found
    }

    private func candidates(_ source: String, pixels: Int) -> [URL] {
        BrowseKt.videoArtworkUrls(url: source, widthPixels: Int32(pixels))
            .compactMap { (candidate: String) -> URL? in URL(string: candidate) }
    }
}

/// Square (or circular) artwork at a fixed size; a video frame is `size` high and 16:9 wide.
struct Artwork: View {
    let url: String?
    let size: CGFloat
    var radius: CGFloat = Theme.Radius.card
    var circular: Bool = false
    var shadow: Bool = false
    var video: Bool = false

    @Environment(\.displayScale) private var displayScale: CGFloat
    @Environment(\.colorScheme) private var colorScheme: ColorScheme

    var body: some View {
        let width: CGFloat = video ? size * 16 / 9 : size
        RemoteImage(url: url, pixels: Int(width * displayScale))
            .frame(width: width, height: size)
            .clipShape(ArtworkShape(radius: radius, circular: circular))
            .shadow(color: shadow ? Theme.cardShadow(colorScheme) : Color.clear, radius: 15, x: 0, y: 8)
    }
}

/// Artwork that takes the width it is offered (grids); square, or 16:9 for a video frame.
struct FlexibleArtwork: View {
    let url: String?
    var radius: CGFloat = Theme.Radius.card
    var circular: Bool = false
    var video: Bool = false

    var body: some View {
        Color.clear
            .aspectRatio(video ? 16.0 / 9.0 : 1, contentMode: .fit)
            .overlay {
                RemoteImage(url: url, pixels: 500)
            }
            .clipShape(ArtworkShape(radius: radius, circular: circular))
    }
}

struct ArtworkShape: Shape {
    let radius: CGFloat
    let circular: Bool

    func path(in rect: CGRect) -> Path {
        if circular {
            return Circle().path(in: rect)
        }
        return RoundedRectangle(cornerRadius: radius, style: .continuous).path(in: rect)
    }
}

/// A built-in playlist's tile (the star for the liked songs): an accent symbol on a pale fill, the same in light and dark.
struct LikedSongsArtwork: View {
    var radius: CGFloat = Theme.Radius.card
    var symbol: String = "star.fill"

    @Environment(\.morphAnchor) private var anchor: MorphAnchor?

    var body: some View {
        Color(hex: 0xF2F2F7)
            .aspectRatio(1, contentMode: .fit)
            .overlay {
                GeometryReader { proxy in
                    Image(systemName: symbol)
                        .font(.system(size: proxy.size.width * 0.45))
                        .foregroundStyle(Theme.accent)
                        .frame(width: proxy.size.width, height: proxy.size.height)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
            .onAppear {
                // A tile without a picture does not fly: hand the morph a still of this one.
                guard let anchor else { return }
                let key: String = "tile:" + symbol
                anchor.show(url: key)
                if let image: Image = LikedSongsArtwork.still(symbol) {
                    anchor.loaded(image, url: key)
                }
            }
    }

    @MainActor private static var stills: [String: Image] = [:]

    private static func still(_ symbol: String) -> Image? {
        if let cached: Image = stills[symbol] {
            return cached
        }
        let side: CGFloat = 240
        let renderer: ImageRenderer = ImageRenderer(
            content: Color(hex: 0xF2F2F7)
                .frame(width: side, height: side)
                .overlay {
                    Image(systemName: symbol)
                        .font(.system(size: side * 0.45))
                        .foregroundStyle(Theme.accent)
                }
        )
        renderer.scale = 3
        guard let image: UIImage = renderer.uiImage else { return nil }
        let still: Image = Image(uiImage: image)
        stills[symbol] = still
        return still
    }
}

/// An item's artwork: circular for artists, an icon tile for the liked and downloaded songs. `size` nil fills the width.
struct ItemArtwork: View {
    let item: Item
    var size: CGFloat? = nil
    var radius: CGFloat = Theme.Radius.card
    var shadow: Bool = false

    var body: some View {
        if Route(item) != nil {
            artwork.morphLink(MorphID.item(item.id), radius: radius, circular: item.kind == ItemKind.artist)
        } else {
            artwork
        }
    }

    private var tileSymbol: String? { builtInTileSymbol(id: item.id, thumbnail: item.thumbnail) }

    @ViewBuilder
    private var artwork: some View {
        if let symbol: String = tileSymbol {
            LikedSongsArtwork(radius: radius, symbol: symbol).frame(width: size, height: size)
        } else if let size {
            Artwork(url: item.thumbnail, size: size, radius: radius, circular: item.kind == ItemKind.artist, shadow: shadow, video: item.hasVideoFrame)
        } else {
            FlexibleArtwork(url: item.thumbnail, radius: radius, circular: item.kind == ItemKind.artist, video: item.hasVideoFrame)
        }
    }
}

// MARK: - Artwork colours

/// Colours taken from an artwork, for tinted pages, card footers and the player background.
struct ArtworkPalette: Equatable {
    /// 3 x 3 colours sampled across the artwork, row by row from the top-left (ready for a MeshGradient).
    let grid: [Color]
    let hue: Double
    let saturation: Double
    let brightness: Double
    /// The artwork's mean luminance, 0...1.
    let luminance: Double
    private let bottom: PaletteSample

    var dominant: Color {
        Color(hue: hue, saturation: saturation, brightness: brightness)
    }

    /// Greyscale covers keep no tint instead of picking up a random hue.
    private var isGrey: Bool { saturation < 0.08 }

    /// The flat page colour of album, playlist and artist pages.
    func pageBackground(_ scheme: ColorScheme) -> Color {
        if scheme == .dark {
            return Color(hue: hue, saturation: isGrey ? saturation : min(max(saturation, 0.35), 0.65), brightness: 0.30)
        }
        return Color(hue: hue, saturation: isGrey ? saturation : min(saturation, 0.5) * 0.3, brightness: 0.96)
    }

    /// Now Playing background, top and bottom.
    var playerTop: Color {
        Color(hue: hue, saturation: isGrey ? saturation : 0.45, brightness: 0.45)
    }

    var playerBottom: Color {
        Color(hue: hue, saturation: isGrey ? saturation : 0.55, brightness: 0.28)
    }

    /// A pale shade of the hue for secondary text and control fills on dark tinted surfaces.
    var paleTint: Color {
        Color(hue: hue, saturation: isGrey ? 0 : 0.25, brightness: 1.0)
    }

    /// The colour under white text at the foot of a card: the artwork's lower edge, kept dark enough to read on.
    var footer: Color {
        Color(hue: bottom.hue, saturation: bottom.saturation, brightness: min(bottom.brightness, 0.55))
    }

    @MainActor private static var cache: [String: ArtworkPalette] = [:]

    /// The palette already sampled for the artwork, if any.
    @MainActor
    static func cached(_ url: String?) -> ArtworkPalette? {
        BrowseKt.artworkUrl(url: url, pixels: 120).flatMap { (small: String) -> ArtworkPalette? in cache[small] }
    }

    /// Downloads a thumbnail of the artwork and samples it; nil when there is no usable image.
    @MainActor
    static func load(_ url: String?) async -> ArtworkPalette? {
        guard let small: String = BrowseKt.artworkUrl(url: url, pixels: 120),
              let address: URL = URL(string: small) else { return nil }
        if let known: ArtworkPalette = cached(url) {
            return known
        }
        let response: (Data, URLResponse)? = try? await URLSession.shared.data(from: address)
        guard let response, let palette: ArtworkPalette = decode(response.0) else { return nil }
        cache[small] = palette
        return palette
    }

    private static func decode(_ data: Data) -> ArtworkPalette? {
        guard let source: CGImageSource = CGImageSourceCreateWithData(data as CFData, nil),
              let image: CGImage = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return nil }
        let side: Int = 3
        var pixels: [UInt8] = [UInt8](repeating: 0, count: side * side * 4)
        // Drawing into a 3 x 3 bitmap lets Core Graphics do the averaging.
        let drawn: Bool = pixels.withUnsafeMutableBytes { (buffer: UnsafeMutableRawBufferPointer) -> Bool in
            guard let context: CGContext = CGContext(
                data: buffer.baseAddress,
                width: side,
                height: side,
                bitsPerComponent: 8,
                bytesPerRow: side * 4,
                space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
            ) else { return false }
            context.interpolationQuality = .high
            context.draw(image, in: CGRect(x: 0, y: 0, width: side, height: side))
            return true
        }
        guard drawn else { return nil }

        var samples: [PaletteSample] = []
        for cell in 0..<(side * side) {
            samples.append(PaletteSample(
                red: Double(pixels[cell * 4]) / 255.0,
                green: Double(pixels[cell * 4 + 1]) / 255.0,
                blue: Double(pixels[cell * 4 + 2]) / 255.0
            ))
        }
        // Vivid areas decide the tint; near-grey ones barely count.
        var red: Double = 0
        var green: Double = 0
        var blue: Double = 0
        var total: Double = 0
        for sample in samples {
            let weight: Double = sample.saturation * sample.saturation + 0.02
            red += sample.red * weight
            green += sample.green * weight
            blue += sample.blue * weight
            total += weight
        }
        let dominant: PaletteSample = PaletteSample(red: red / total, green: green / total, blue: blue / total)
        let lower: [PaletteSample] = Array(samples[6..<9])
        let bottom: PaletteSample = PaletteSample(
            red: lower.map(\.red).reduce(0, +) / 3.0,
            green: lower.map(\.green).reduce(0, +) / 3.0,
            blue: lower.map(\.blue).reduce(0, +) / 3.0
        )
        return ArtworkPalette(
            grid: samples.map { Color(red: $0.red, green: $0.green, blue: $0.blue) },
            hue: dominant.hue,
            saturation: dominant.saturation,
            brightness: dominant.brightness,
            luminance: samples.map { (sample: PaletteSample) -> Double in 0.299 * sample.red + 0.587 * sample.green + 0.114 * sample.blue }.reduce(0, +) / Double(samples.count),
            bottom: bottom
        )
    }
}

struct PaletteSample: Equatable {
    let red: Double
    let green: Double
    let blue: Double

    var brightness: Double { max(red, green, blue) }

    var saturation: Double {
        let high: Double = max(red, green, blue)
        let low: Double = min(red, green, blue)
        return high <= 0 ? 0 : (high - low) / high
    }

    /// 0...1
    var hue: Double {
        let high: Double = max(red, green, blue)
        let low: Double = min(red, green, blue)
        let delta: Double = high - low
        if delta <= 0 { return 0 }
        var sixth: Double
        if high == red {
            sixth = (green - blue) / delta
        } else if high == green {
            sixth = 2 + (blue - red) / delta
        } else {
            sixth = 4 + (red - green) / delta
        }
        if sixth < 0 { sixth += 6 }
        return sixth / 6.0
    }
}

// MARK: - Text pieces

struct ExplicitBadge: View {
    var body: some View {
        Image(systemName: "e.square.fill")
            .font(.system(size: Theme.Size.explicitBadge))
            .foregroundStyle(.secondary)
            .accessibilityLabel(Text("song_explicit"))
    }
}

/// A shelf or section title; with a route it becomes a link with a chevron. A YouTube shelf can add a
/// small line above the title ("Similar to") and a picture beside it.
struct SectionHeader: View {
    let title: String
    var route: Route? = nil
    var label: String? = nil
    var thumbnail: String? = nil
    var roundThumbnail: Bool = false

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        Group {
            if let route {
                // A plain button: a NavigationLink in a List row can take the whole row's tap.
                Button {
                    app.open(route)
                } label: {
                    heading(showsChevron: true)
                }
                .buttonStyle(.plain)
            } else {
                heading(showsChevron: false)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.horizontal, Theme.Spacing.margin)
    }

    private func heading(showsChevron: Bool) -> some View {
        HStack(spacing: 6) {
            if let thumbnail {
                Artwork(url: thumbnail, size: Theme.Size.rowArtwork, radius: Theme.Radius.rowArtwork, circular: roundThumbnail)
                    .padding(.trailing, 4)
            }
            VStack(alignment: .leading, spacing: 0) {
                if let label, !label.isEmpty {
                    Text(verbatim: label)
                        .font(Theme.Fonts.rowSubtitle)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                Text(verbatim: title)
                    .font(Theme.Fonts.sectionHeader)
                    .foregroundStyle(.primary)
                    .lineLimit(1)
            }
            if showsChevron {
                Image(systemName: "chevron.right")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }
}

/// A filter chip of Home and Search: Liquid Glass, tinted with the accent while selected, with a
/// spinner while what it selects is on its way. Put a row of them in a `GlassEffectContainer`.
struct GlassChipLabel: View {
    let title: Text
    let isSelected: Bool
    var isLoading: Bool = false

    var body: some View {
        HStack(spacing: 6) {
            if isLoading {
                ProgressView()
                    .controlSize(.mini)
                    .tint(ink)
            }
            title
                .font(Font.subheadline.weight(.semibold))
                .foregroundStyle(ink)
                .lineLimit(1)
        }
        .padding(.horizontal, 14.5)
        .frame(minHeight: 34)
        .glassEffect(isSelected ? Glass.regular.tint(Theme.accent).interactive() : Glass.regular.interactive(), in: .capsule)
        .contentShape(Capsule())
    }

    private var ink: Color {
        isSelected ? Color.white : Color.primary
    }
}

// MARK: - Cards

/// Artwork with a title and subtitle underneath. `size` nil fills the offered width (grids).
struct SquareCard: View {
    let item: Item
    var size: CGFloat? = Theme.Size.card
    /// Centres a 16:9 frame in a square-tall slot, for a carousel that mixes both (`[Item].mixesVideoFrames`).
    var reservesSquare: Bool = false

    var body: some View {
        VStack(alignment: isArtist ? .center : .leading, spacing: Theme.Spacing.cardTextGap) {
            // Nil fills the card's width, so a video frame keeps the card width at 16:9.
            ItemArtwork(item: item, size: item.hasVideoFrame ? nil : size)
                .frame(height: reservesSquare && item.hasVideoFrame ? size : nil)
            VStack(alignment: isArtist ? .center : .leading, spacing: 2) {
                HStack(spacing: 6) {
                    DownloadMark(item: item)
                    Text(verbatim: item.title)
                        .font(Theme.Fonts.cardTitle)
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    if item.isExplicit {
                        ExplicitBadge()
                    }
                }
                // Always two lines tall: a lazy carousel sizes its height from the first cards it lays
                // out, so a shorter card there let the taller ones spill into the next shelf.
                Text(verbatim: isArtist ? " " : item.subtitle ?? " ")
                    .font(Theme.Fonts.cardTitle)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .accessibilityHidden(isArtist || item.subtitle == nil)
            }
            .frame(maxWidth: .infinity, alignment: isArtist ? .center : .leading)
        }
        .frame(width: size)
        .contentShape(.rect)
    }

    private var isArtist: Bool { item.kind == ItemKind.artist }
}

extension [Item] {
    /// Some but not all items are 16:9 video frames: a lazy carousel sizes from the first cards it
    /// lays out, so its cards must all be as tall as a square one.
    var mixesVideoFrames: Bool {
        contains { (item: Item) -> Bool in item.hasVideoFrame } && !allSatisfy { (item: Item) -> Bool in item.hasVideoFrame }
    }
}

/// The tall home card: a caption above, square (or 16:9 video) artwork and a footer in the artwork's colour.
struct TopPickCard: View {
    let item: Item

    @State private var palette: ArtworkPalette?
    @Environment(\.colorScheme) private var colorScheme: ColorScheme
    @Environment(\.displayScale) private var displayScale: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(verbatim: item.caption ?? " ")
                .font(Theme.Fonts.cardTitle)
                .foregroundStyle(.secondary)
                .lineLimit(1)
            card
        }
        .frame(width: Theme.Size.topPickWidth, alignment: .leading)
        .task(id: item.thumbnail) {
            palette = await ArtworkPalette.load(item.thumbnail)
        }
    }

    private var card: some View {
        VStack(spacing: 0) {
            RemoteImage(url: item.thumbnail, pixels: Int(Theme.Size.topPickWidth * displayScale))
                .frame(width: Theme.Size.topPickWidth, height: Theme.Size.topPickWidth * (item.hasVideoFrame ? 9.0 / 16.0 : 1))
                .clipped()
                .morphLink(Route(item) == nil ? nil : MorphID.item(item.id), radius: Theme.Radius.topPick)
            footer
        }
        .frame(width: Theme.Size.topPickWidth, height: Theme.Size.topPickHeight)
        .background(footerColor)
        .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.topPick, style: .continuous))
        .shadow(color: Theme.cardShadow(colorScheme), radius: 15, x: 0, y: 8)
    }

    private var footer: some View {
        VStack(spacing: 2) {
            Text(verbatim: item.title)
                .font(Theme.Fonts.cardFooter)
                .lineLimit(1)
            if let subtitle: String = item.subtitle {
                Text(verbatim: subtitle)
                    .font(Theme.Fonts.footnote)
                    .opacity(0.85)
                    .lineLimit(2)
            }
        }
        .multilineTextAlignment(.center)
        .foregroundStyle(Color.white)
        .padding(.horizontal, 12)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private var footerColor: Color {
        // A card made again shows its colour on its first frame.
        (palette ?? ArtworkPalette.cached(item.thumbnail))?.footer ?? Color(white: 0.25)
    }
}

// MARK: - Rows

/// A list row for any item: songs get a menu button, everything else a chevron.
/// The row is the content only; wrap it in `ItemLink` (or a Button) to make it act.
/// Offline, a song that is neither downloaded nor cached is shown faded: it cannot play.
struct OfflineDim: ViewModifier {
    let item: Item

    @Environment(AppModel.self) private var app: AppModel

    func body(content: Content) -> some View {
        content.opacity(isUnplayable ? 0.4 : 1)
    }

    private var isUnplayable: Bool {
        !app.isOnline
            && item.kind == ItemKind.song
            && !DetailDownloadStore.shared.isDownloaded(item.id)
            && !IosPlayer.shared.isCached(id: item.id)
    }
}

extension View {
    func offlineDimmed(_ item: Item) -> some View {
        modifier(OfflineDim(item: item))
    }
}

extension EnvironmentValues {
    /// Inside the downloads, where every row is downloaded: only rows on their way or failed carry a mark.
    @Entry var hidesCompletedDownloadMark: Bool = false
}

/// A song's download state before its artist name; an album or playlist is marked once every song is downloaded.
/// A song that is only cached, or not downloaded, has no mark.
struct DownloadMark: View {
    let item: Item

    @Environment(\.hidesCompletedDownloadMark) private var hidesCompleted: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion: Bool

    private enum Mark {
        case downloaded
        case downloading
        case queued
        case failed
    }

    var body: some View {
        if let mark: Mark = mark {
            symbol(mark)
                .font(Font.caption2.weight(.semibold))
                .foregroundStyle(mark == Mark.failed ? Color.red : Color.secondary)
                .accessibilityLabel(Text(label(mark)))
        }
    }

    private var mark: Mark? {
        let store: DetailDownloadStore = DetailDownloadStore.shared
        if item.kind == ItemKind.song {
            guard let state: DownloadState = store.state(item.id) else { return nil }
            switch state {
            case .completed: return hidesCompleted ? nil : Mark.downloaded
            case .downloading: return Mark.downloading
            case .queued: return Mark.queued
            case .failed, .stopped: return Mark.failed
            case .removing: return nil
            }
        }
        if item.kind == ItemKind.album || item.kind == ItemKind.playlist {
            return !hidesCompleted && store.isFullyDownloaded(item) ? Mark.downloaded : nil
        }
        return nil
    }

    @ViewBuilder
    private func symbol(_ mark: Mark) -> some View {
        switch mark {
        case .downloaded: Image(systemName: "arrow.down.circle.fill")
        // A ring: the repository reports no byte progress.
        case .downloading: Image(systemName: "circle.dotted").symbolEffect(.rotate, isActive: !reduceMotion)
        case .queued: Image(systemName: "arrow.down.circle.dotted")
        case .failed: Image(systemName: "exclamationmark.circle")
        }
    }

    private func label(_ mark: Mark) -> LocalizedStringKey {
        switch mark {
        case .downloaded: return "filter_downloaded"
        case .downloading: return "downloading"
        case .queued: return "download_mark_queued"
        case .failed: return "download_mark_failed"
        }
    }
}

/// VoiceOver's value on a song row's title: playing and liked. The download state is `DownloadMark`'s label.
enum SongRowState {
    @MainActor static func value(_ item: Item, isCurrent: Bool, player: PlayerModel) -> Text {
        var states: [String] = []
        if isCurrent {
            states.append(String(localized: "now_playing"))
        }
        if item.kind == ItemKind.song && player.isFavourite(item.id) {
            states.append(String(localized: "liked"))
        }
        return Text(verbatim: states.joined(separator: ", "))
    }
}

struct ItemRow: View {
    let item: Item
    var artworkSize: CGFloat = Theme.Size.rowArtwork
    /// Replaces the item's own subtitle ("Song · Artist" in search results).
    var subtitle: String? = nil
    var showsAccessory: Bool = true

    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        HStack(spacing: Theme.Spacing.rowTextGap) {
            ItemArtwork(item: item, size: artworkSize, radius: Theme.Radius.rowArtwork)
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(verbatim: item.title)
                        .font(Theme.Fonts.rowTitle)
                        .foregroundStyle(isCurrent ? Theme.accent : Color.primary)
                        .lineLimit(1)
                        .accessibilityValue(SongRowState.value(item, isCurrent: isCurrent, player: player))
                    if item.isExplicit {
                        ExplicitBadge()
                    }
                    if (subtitle ?? item.subtitle) == nil {
                        DownloadMark(item: item)
                    }
                }
                if let line: String = subtitle ?? item.subtitle {
                    HStack(spacing: 4) {
                        DownloadMark(item: item)
                        Text(verbatim: line)
                            .font(Theme.Fonts.rowSubtitle)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                }
            }
            Spacer(minLength: 8)
            if showsAccessory {
                accessory
            }
        }
        .frame(minHeight: artworkSize + 8)
        .contentShape(.rect)
        .offlineDimmed(item)
    }

    @ViewBuilder
    private var accessory: some View {
        if item.kind == ItemKind.song {
            ItemMenuButton(item: item)
        } else {
            Image(systemName: "chevron.right")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.tertiary)
        }
    }

    private var isCurrent: Bool {
        item.kind == ItemKind.song && player.currentID == item.id
    }
}

/// An album track row: number, title (and artist when it differs from the album's), menu button.
struct TrackRow: View {
    let number: Int
    let item: Item
    var showsArtist: Bool = false

    @Environment(PlayerModel.self) private var player: PlayerModel
    @Environment(\.accessibilityReduceMotion) private var reduceMotion: Bool

    var body: some View {
        HStack(spacing: 14) {
            leading.frame(width: 24, alignment: .trailing)
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(verbatim: item.title)
                        .font(Theme.Fonts.rowTitle)
                        .foregroundStyle(isCurrent ? Theme.accent : Color.primary)
                        .lineLimit(1)
                        .accessibilityValue(SongRowState.value(item, isCurrent: isCurrent, player: player))
                    if item.isExplicit {
                        ExplicitBadge()
                    }
                }
                if showsArtist, let artist: String = item.artist {
                    Text(verbatim: artist)
                        .font(Theme.Fonts.rowSubtitle)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }
            Spacer(minLength: 8)
            ItemMenuButton(item: item)
        }
        .frame(minHeight: Theme.Size.trackRowHeight)
        .contentShape(.rect)
        .offlineDimmed(item)
    }

    @ViewBuilder
    private var leading: some View {
        if isCurrent {
            Image(systemName: "waveform")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(Theme.accent)
                .symbolEffect(.variableColor.iterative, isActive: player.isPlaying && !reduceMotion)
                .accessibilityHidden(true)
        } else {
            Text(verbatim: String(number))
                .font(Theme.Fonts.rowTitle)
                .foregroundStyle(.secondary)
                .monospacedDigit()
        }
    }

    private var isCurrent: Bool { player.currentID == item.id }
}

/// The swipe actions for VoiceOver, where a row's own button carries them.
struct SongAccessibilityActions: ViewModifier {
    let item: Item
    var onRemove: (() -> Void)? = nil

    func body(content: Content) -> some View {
        if item.kind != ItemKind.other {
            content
                .accessibilityAction(named: Text("play_next")) {
                    ItemActions.playNext(item)
                }
                .accessibilityAction(named: onRemove != nil ? Text("remove_from_playlist") : Text("add_to_queue")) {
                    if let onRemove {
                        onRemove()
                    } else {
                        ItemActions.addToQueue(item)
                    }
                }
        } else {
            content
        }
    }
}

/// System swipe actions, so only inside a List: Play next and Add to queue from the leading edge. From the
/// trailing edge, remove where `onRemove` is given, else the library toggle of an album, playlist or artist.
struct ItemSwipeActions: ViewModifier {
    let item: Item
    var onRemove: (() -> Void)? = nil

    @Environment(PlayerModel.self) private var player: PlayerModel

    // Each swipe button sets its style and colour back: the album, playlist and Search lists give their rows
    // borderless buttons (in those lists the swipe actions never came up) and album pages their tint's colours.
    func body(content: Content) -> some View {
        content
            .swipeHighlight()
            .swipeActions(edge: .leading, allowsFullSwipe: true) {
                if item.kind != ItemKind.other {
                    Button {
                        ItemActions.playNext(item)
                    } label: {
                        Label("play_next", systemImage: "text.line.first.and.arrowtriangle.forward")
                            .labelStyle(.iconOnly)
                    }
                    .tint(Theme.accent)
                    .buttonStyle(.automatic)
                    .foregroundStyle(Color.white)
                    Button {
                        ItemActions.addToQueue(item)
                    } label: {
                        Label("add_to_queue", systemImage: "text.line.last.and.arrowtriangle.forward")
                            .labelStyle(.iconOnly)
                    }
                    .tint(Color.orange)
                    .buttonStyle(.automatic)
                    .foregroundStyle(Color.white)
                }
            }
            .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                if let onRemove {
                    // Not destructive: that role takes the row away before the playlist answers.
                    Button {
                        onRemove()
                    } label: {
                        Label("remove_from_playlist", systemImage: "trash")
                            .labelStyle(.iconOnly)
                    }
                    .tint(Color.red)
                    .buttonStyle(.automatic)
                    .foregroundStyle(Color.white)
                } else if item.kind != ItemKind.song && item.kind != ItemKind.other && LibraryActionsKt.canLike(item: item) {
                    libraryButton
                }
            }
    }

    /// As the item menu's Add to library or Subscribe, and their undoing.
    private var libraryButton: some View {
        let added: Bool = player.isFavourite(item.id)
        let title: LocalizedStringKey
        let symbol: String
        if item.kind == ItemKind.artist {
            title = added ? "unsubscribe" : "subscribe"
            symbol = added ? "person.crop.circle.badge.minus" : "person.crop.circle.badge.plus"
        } else {
            title = added ? "remove_from_library" : "add_to_library"
            symbol = added ? "rectangle.stack.badge.minus" : "rectangle.stack.badge.plus"
        }
        return Button {
            player.toggleFavourite(item)
        } label: {
            Label(title, systemImage: symbol)
                .labelStyle(.iconOnly)
        }
        .tint(added ? Color.red : Theme.accent)
        .buttonStyle(.automatic)
        .foregroundStyle(Color.white)
    }
}

extension View {
    func songSwipeActions(_ item: Item, onRemove: (() -> Void)? = nil) -> some View {
        modifier(ItemSwipeActions(item: item, onRemove: onRemove))
    }

    /// A List row that draws itself: no inset, background or separator of the List's own.
    func plainListRow() -> some View {
        listRowInsets(EdgeInsets())
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
    }

    /// A List of rows that draw themselves, over the page's own background.
    func plainList() -> some View {
        listStyle(.plain)
            .scrollContentBackground(.hidden)
            .environment(\.defaultMinListRowHeight, 1)
    }

    /// Experiment (Search and album and playlist pages): the List starts where the iPad sidebar ends instead of under it. A cell
    /// reaching under the sidebar has the sidebar as its leading safe area, and a leading swipe moves the row by
    /// that much on top of its buttons' width (FB19785883).
    func clearsSidebar() -> some View {
        modifier(SidebarClearance())
    }

    func songAccessibilityActions(_ item: Item, onRemove: (() -> Void)? = nil) -> some View {
        modifier(SongAccessibilityActions(item: item, onRemove: onRemove))
    }
}

/// A library category row: icon, label, chevron. Pass an already localized title.
struct CategoryRow: View {
    let title: String
    let systemImage: String

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: systemImage)
                .font(.title3)
                .foregroundStyle(.primary)
                .frame(width: 28)
            Text(verbatim: title)
                .font(Theme.Fonts.rowTitle)
                .foregroundStyle(.primary)
            Spacer(minLength: 8)
            Image(systemName: "chevron.right")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.tertiary)
        }
        .frame(minHeight: Theme.Size.categoryRowHeight)
        .contentShape(.rect)
    }
}

// MARK: - Actions on items

/// Navigates for albums, artists and playlists; plays songs within `siblings`. Adds the item context menu.
struct ItemLink<Label: View>: View {
    let item: Item
    let siblings: [Item]
    @ViewBuilder let label: () -> Label

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        Group {
            if let route: Route = Route(item) {
                MorphSource { (slot: MorphSlot) in
                    Button {
                        app.open(route, from: slot.anchor)
                    } label: {
                        label()
                    }
                }
            } else {
                Button {
                    ItemActions.play(item, among: siblings)
                } label: {
                    label()
                }
            }
        }
        .buttonStyle(.plain)
        .itemContextMenu(item)
    }
}

/// A red entry that takes the item out of the list it is shown in, supplied by that list.
struct ItemRemoval {
    let title: LocalizedStringKey
    let action: () -> Void
}

/// A destructive action's label. Menus colour only the text of a destructive button and template
/// the symbol in the primary colour, so the symbol is drawn red as an original-rendered image.
struct DestructiveLabel: View {
    let title: LocalizedStringKey
    let systemImage: String

    /// A disabled entry keeps the menu's dimmed template symbol rather than a red one.
    @Environment(\.isEnabled) private var isEnabled: Bool

    init(_ title: LocalizedStringKey, systemImage: String) {
        self.title = title
        self.systemImage = systemImage
    }

    var body: some View {
        Label {
            Text(title)
        } icon: {
            if isEnabled, let image: UIImage = UIImage(systemName: systemImage)?.withTintColor(UIColor.systemRed, renderingMode: .alwaysOriginal) {
                Image(uiImage: image)
            } else {
                Image(systemName: systemImage)
            }
        }
    }
}

/// The standard actions for an item, as menu content. Takes the models as arguments because menu
/// content is built outside the view that declares it.
struct ItemMenu: View {
    let item: Item
    let app: AppModel
    let player: PlayerModel
    /// Off where the surrounding menu has its own download row.
    var showsDownload: Bool = true
    /// The menu of the item's own page: no Play / Shuffle, and for an artist no Follow or Shuffle.
    var isOnOwnPage: Bool = false
    /// Now Playing's ellipsis: the like, Go to, Play next and Add to queue are elsewhere on the player.
    var inNowPlaying: Bool = false
    var showsAddToQueue: Bool = true
    /// Off for the playing song itself (the mini player), which is already in the queue.
    var showsPlayNext: Bool = true
    /// Replaces the default Play next (a queue row moves instead of being queued again).
    var onPlayNext: (() -> Void)? = nil
    var removal: ItemRemoval? = nil
    /// Playing actions first, then Share with Copy link, then Edit details (a pinned library tile).
    var actionsFirst: Bool = false

    var body: some View {
        if hasTopRow && !actionsFirst {
            ControlGroup {
                topRow
            }
        }
        if item.kind == ItemKind.song {
            songSections
        } else {
            collectionSections
        }
        if actionsFirst {
            Section {
                topRow
                copyLinkButton
            }
            editSection
        } else if !inNowPlaying {
            shareSection
        }
        if let removal {
            Section {
                Button(role: .destructive) {
                    removal.action()
                } label: {
                    DestructiveLabel(removal.title, systemImage: "trash")
                }
            }
        }
    }

    private var isSong: Bool { item.kind == ItemKind.song }

    private var isArtist: Bool { item.kind == ItemKind.artist }

    private var showsLike: Bool {
        LibraryActionsKt.canLike(item: item) && !(isArtist && isOnOwnPage) && !(isSong && inNowPlaying)
    }

    private var showsLibrary: Bool { isSong }

    private var showsPlay: Bool { (item.kind == ItemKind.album || item.kind == ItemKind.playlist) && !isOnOwnPage && !player.isGuest }

    private var hasTopRow: Bool {
        showsLike || showsLibrary || ItemActions.shareURL(for: item) != nil
    }

    @ViewBuilder
    private var topRow: some View {
        if showsLike {
            favouriteButton
        }
        if showsLibrary {
            libraryButton
        }
        if let url: URL = ItemActions.shareURL(for: item) {
            ShareLink(item: url, preview: SharePreview(shareTitle, image: ShareCover(url: item.thumbnail))) {
                Label("share", systemImage: "square.and.arrow.up")
            }
        }
    }

    /// SharePreview has no subtitle line: the artist goes after the title.
    private var shareTitle: String {
        guard let artist: String = item.artist, !artist.isEmpty, !isArtist else { return item.title }
        return item.title + " · " + artist
    }

    @ViewBuilder
    private var shareSection: some View {
        // The song menu leaves Copy link out; a song's share sheet has its own Copy.
        let url: URL? = isSong ? nil : ItemActions.shareURL(for: item)
        if url != nil || isSong {
            Section {
                if url != nil {
                    copyLinkButton
                }
                if isSong {
                    Button {
                        ItemActions.shareLyrics(item, app: app)
                    } label: {
                        Label("share_lyrics", systemImage: "quote.bubble")
                    }
                }
            }
        }
    }

    @ViewBuilder
    private var copyLinkButton: some View {
        if let url: URL = ItemActions.shareURL(for: item) {
            Button {
                UIPasteboard.general.string = url.absoluteString
                NoticeCenter.shared.show(String(localized: "link_copied"), symbol: "link")
            } label: {
                Label("copy_link", systemImage: "link")
            }
        }
    }

    @ViewBuilder
    private var editSection: some View {
        if item.kind == ItemKind.playlist, item.isEditable {
            Section {
                Button {
                    app.editingPlaylist = item
                } label: {
                    Label("edit_details", systemImage: "pencil")
                }
            }
        }
    }

    @ViewBuilder
    private var songSections: some View {
        Section {
            addToPlaylistButton
        }
        Section {
            // A guest suggests songs instead; the host decides what plays.
            if !player.isGuest {
                if !inNowPlaying {
                    if showsPlayNext {
                        playNextButton
                    }
                    if showsAddToQueue {
                        addToQueueButton
                    }
                }
                Button {
                    PlaybackKt.startRadio(item: item)
                } label: {
                    Label("start_radio", systemImage: "dot.radiowaves.left.and.right")
                }
            } else {
                Button {
                    ListenTogetherModel.shared.suggest(item)
                } label: {
                    Label("suggest_to_host", systemImage: "person.2")
                }
            }
        }
        if !inNowPlaying {
            Section {
                albumButton
                artistButtons
            }
        }
        if showsDownload {
            Section {
                downloadButton
            }
        }
    }

    @ViewBuilder
    private var collectionSections: some View {
        Section {
            if showsPlay {
                Button {
                    ItemActions.playAll(of: item, shuffled: false)
                } label: {
                    Label("play", systemImage: "play")
                }
            }
            if showsPlay || (isArtist && !isOnOwnPage && !player.isGuest) {
                Button {
                    ItemActions.playAll(of: item, shuffled: true)
                } label: {
                    Label("shuffle", systemImage: "shuffle")
                }
            }
            if !player.isGuest {
                playNextButton
                addToQueueButton
            }
        }
        if !isArtist {
            Section {
                addToPlaylistButton
                if item.kind == ItemKind.album {
                    artistButtons
                }
            }
        }
        if showsDownload, !isArtist, !isBuiltInPlaylist(item.id) || item.id == likedSongsID {
            Section {
                downloadButton
            }
        }
        if !actionsFirst {
            editSection
        }
    }

    private var playNextButton: some View {
        Button {
            if let onPlayNext {
                onPlayNext()
            } else {
                ItemActions.playNext(item)
            }
        } label: {
            Label("play_next", systemImage: "text.line.first.and.arrowtriangle.forward")
        }
    }

    private var addToQueueButton: some View {
        Button {
            ItemActions.addToQueue(item)
        } label: {
            Label("add_to_queue", systemImage: "text.line.last.and.arrowtriangle.forward")
        }
    }

    private var addToPlaylistButton: some View {
        Button {
            app.playlistPickerItem = item
        } label: {
            Label("add_to_playlist", systemImage: "text.badge.plus")
        }
    }

    @ViewBuilder
    private var albumButton: some View {
        if let albumId: String = item.albumId {
            Button {
                app.open(Route.album(albumId))
            } label: {
                Text("view_album")
                if let album: String = item.album {
                    Text(verbatim: album)
                }
                Image(systemName: "square.stack")
            }
        }
    }

    private var artistButtons: some View {
        ArtistLinks(artists: item.artists, fallbackId: item.artistId, fallbackName: item.artist, app: app)
    }

    /// A song shows its state and toggles; an album or a playlist can only be sent to download, as its tracks are not known here.
    @ViewBuilder
    private var downloadButton: some View {
        if item.kind == ItemKind.song {
            let store: DetailDownloadStore = DetailDownloadStore.shared
            let status: DetailDownloadStore.Status = store.status(ids: [item.id])
            let downloaded: Bool = status == DetailDownloadStore.Status.done || status == DetailDownloadStore.Status.running
            Button {
                store.toggle(items: [item])
            } label: {
                Label(DetailDownloadButton.title(status), systemImage: downloaded ? "checkmark.circle" : "arrow.down.circle")
            }
        } else if item.kind == ItemKind.album || item.kind == ItemKind.playlist {
            Button {
                DownloadsKt.download(items: [item])
            } label: {
                Label("action_download", systemImage: "arrow.down.circle")
            }
        }
    }

    /// Like for a song, Add to library for an album or playlist, Subscribe for an artist.
    private var favouriteButton: some View {
        let liked: Bool = player.isFavourite(item.id)
        let title: LocalizedStringKey
        let symbol: String
        if isSong {
            title = liked ? "action_remove_like" : "action_like"
            symbol = liked ? "star.fill" : "star"
        } else if isArtist {
            title = liked ? "unsubscribe" : "subscribe"
            symbol = liked ? "person.crop.circle.badge.minus" : "person.crop.circle.badge.plus"
        } else {
            title = liked ? "remove_from_library" : "add_to_library"
            symbol = liked ? "rectangle.stack.badge.minus" : "rectangle.stack.badge.plus"
        }
        return Button {
            player.toggleFavourite(item)
        } label: {
            Label(title, systemImage: symbol)
        }
    }

    private var libraryButton: some View {
        let added: Bool = player.isInLibrary(item.id)
        let title: LocalizedStringKey = added ? "remove_from_library" : "add_to_library"
        return Button {
            LibraryActionsKt.toggleSongInLibrary(item: item)
        } label: {
            Label(title, systemImage: added ? "rectangle.stack.badge.minus" : "rectangle.stack.badge.plus")
        }
    }
}

/// An item's cover for the share sheet's header, fetched only when the sheet asks for it.
struct ShareCover: Transferable {
    let url: String?

    static var transferRepresentation: some TransferRepresentation {
        DataRepresentation(exportedContentType: UTType.jpeg) { (cover: ShareCover) async throws -> Data in
            guard let image: UIImage = await LyricsShareSheet.loadCover(cover.url),
                  let data: Data = image.jpegData(compressionQuality: 0.9) else {
                throw CocoaError(CocoaError.Code.fileReadUnknown)
            }
            return data
        }
    }
}

/// The lyrics share card asked for from an item menu, with the song's lines.
struct LyricsShareRequest {
    let track: PlayerTrack
    let lines: [String]
}

/// "View artist": one button, or a submenu with an entry per artist when there are several.
struct ArtistLinks: View {
    let artists: [ArtistRef]
    let fallbackId: String?
    let fallbackName: String?
    let app: AppModel

    var body: some View {
        if artists.count > 1 {
            Menu {
                ForEach(Array(artists.enumerated()), id: \.offset) { _, artist in
                    Button {
                        app.open(Route.artist(artist.id))
                    } label: {
                        Label(artist.name, systemImage: "music.microphone")
                    }
                }
            } label: {
                Label("view_artist", systemImage: "music.microphone")
            }
        } else if let id: String = artists.first?.id ?? fallbackId {
            Button {
                app.open(Route.artist(id))
            } label: {
                Text("view_artist")
                if let name: String = artists.first?.name ?? fallbackName {
                    Text(verbatim: name)
                }
                Image(systemName: "music.microphone")
            }
        }
    }
}

/// The trailing ellipsis that opens the item menu.
struct ItemMenuButton: View {
    let item: Item
    var removal: ItemRemoval? = nil

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel

    var body: some View {
        Menu {
            ItemMenu(item: item, app: app, player: player, removal: removal)
        } label: {
            Image(systemName: "ellipsis")
                .font(.body.weight(.semibold))
                .frame(width: 36, height: 36)
                .contentShape(.rect)
        }
        .foregroundStyle(.primary)
    }
}

private struct ItemContextMenuModifier: ViewModifier {
    let item: Item
    let removal: ItemRemoval?
    let onAlbumPage: Bool

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel

    /// A held song shrinks to its preview card; songs, albums and playlists can then be dragged
    /// onto a sidebar playlist or the mini player.
    func body(content: Content) -> some View {
        // The lifted and dragged preview is the row itself, not the list cell, which reaches under the iPad sidebar.
        let shape: RoundedRectangle = RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous)
        let shaped = content.contentShape([.contextMenuPreview, .dragPreview], shape)
        if item.kind == ItemKind.song {
            // Not shaped for the drag: the row's shape would cut the dragged card down to a strip of the row.
            content
                .contentShape(.contextMenuPreview, shape)
                .draggable(ItemDrag(item)) {
                    // The card the hold shrank the row to is what moves, not the row.
                    SongPreviewCard(item: item, showsAlbumArrow: false)
                        .background(Color(uiColor: .secondarySystemBackground), in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                }
                .contextMenu {
                    ItemMenu(item: item, app: app, player: player, removal: removal)
                } preview: {
                    SongPreviewCard(item: item, showsAlbumArrow: !onAlbumPage && item.albumId != nil)
                }
        } else if item.kind == ItemKind.album || item.kind == ItemKind.playlist {
            shaped
                .draggable(ItemDrag(item))
                .contextMenu {
                    ItemMenu(item: item, app: app, player: player, removal: removal)
                }
        } else {
            shaped.contextMenu {
                ItemMenu(item: item, app: app, player: player, removal: removal)
            }
        }
    }
}

extension View {
    /// Long-press menu with the standard item actions. `onAlbumPage` drops the preview's arrow to the album.
    func itemContextMenu(_ item: Item, removal: ItemRemoval? = nil, onAlbumPage: Bool = false) -> some View {
        modifier(ItemContextMenuModifier(item: item, removal: removal, onAlbumPage: onAlbumPage))
    }
}

/// The card a held song shrinks to: cover, title, artist and album. The arrow only marks the way to
/// the album (the menu's "View album"); a context menu preview takes no taps of its own.
private struct SongPreviewCard: View {
    let item: Item
    let showsAlbumArrow: Bool

    var body: some View {
        HStack(spacing: 14) {
            Artwork(url: item.thumbnail, size: item.hasVideoFrame ? 72 : 92, radius: 8, video: item.hasVideoFrame)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: item.title)
                    .font(Font.headline)
                    .lineLimit(2)
                if let artist: String = item.artists.count > 1 ? item.artists.map({ (ref: ArtistRef) -> String in ref.name }).joined(separator: ", ") : item.artist ?? item.subtitle {
                    Text(verbatim: artist)
                        .font(Font.subheadline)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
                if let album: String = item.album {
                    HStack(spacing: 4) {
                        Text(verbatim: album)
                            .lineLimit(1)
                        if showsAlbumArrow {
                            Image(systemName: "chevron.right")
                                .font(Font.caption.weight(.semibold))
                        }
                    }
                    .font(Font.subheadline)
                    .foregroundStyle(.secondary)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(12)
        .frame(width: 320)
    }
}

extension UTType {
    /// Declared in Info.plist; only this app reads it.
    static let metrolistItem: UTType = UTType(exportedAs: "com.metrolist.music.item")
}

/// What a dragged song, album or playlist carries: its id. Drags stay inside the app, so the item
/// itself waits in `held` for the drop to read back.
struct ItemDrag: Codable, Transferable {
    let id: String

    // ponytail: dropped wholesale past 50 entries; a drop lands long before that many more drags start.
    private static var held: [String: Item] = [:]

    init(_ item: Item) {
        id = item.id
        if ItemDrag.held.count > 50 {
            ItemDrag.held.removeAll()
        }
        ItemDrag.held[item.id] = item
    }

    static func items(_ drags: [ItemDrag]) -> [Item] {
        drags.compactMap { (drag: ItemDrag) -> Item? in held[drag.id] }
    }

    static var transferRepresentation: some TransferRepresentation {
        CodableRepresentation(contentType: UTType.metrolistItem)
    }
}

/// The mini player as a drop target: what is dropped on it is added to the queue. Outlined while a drag is over it.
private struct QueueDrop: ViewModifier {
    @State private var targeted: Bool = false

    func body(content: Content) -> some View {
        content
            .overlay {
                Capsule()
                    .strokeBorder(Theme.accent, lineWidth: 2)
                    .opacity(targeted ? 1 : 0)
                    .allowsHitTesting(false)
            }
            .animation(.snappy(duration: 0.2), value: targeted)
            .dropDestination(for: ItemDrag.self) { (drags: [ItemDrag], _: CGPoint) -> Bool in
                let items: [Item] = ItemDrag.items(drags)
                guard !items.isEmpty else { return false }
                ItemActions.addToQueue(items)
                return true
            } isTargeted: { (now: Bool) in
                targeted = now
            }
    }
}

extension View {
    func queueDrop() -> some View {
        modifier(QueueDrop())
    }
}

// MARK: - Shelves

/// A titled shelf drawn according to its style: card carousel, top-pick carousel or paged song columns.
struct ShelfView: View {
    let shelf: Shelf

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Spacing.headerToContent) {
            // A shelf YouTube sends without a title (New releases' featured item) has no heading.
            if !shelf.title.isEmpty {
                SectionHeader(
                    title: shelf.title,
                    route: shelf.moreEndpoint.map { (more: String) -> Route in Route.items(title: shelf.title, items: shelf.items, more: more) },
                    label: shelf.label,
                    thumbnail: shelf.thumbnail,
                    roundThumbnail: shelf.isThumbnailRound
                )
            }
            content
        }
    }

    @ViewBuilder
    private var content: some View {
        if shelf.style == ShelfStyle.songs {
            SongColumns(items: shelf.items)
        } else if shelf.style == ShelfStyle.topPicks {
            Carousel(spacing: Theme.Spacing.topPickGap) {
                ForEach(Array(shelf.items.enumerated()), id: \.offset) { _, item in
                    ItemLink(item: item, siblings: shelf.items) {
                        TopPickCard(item: item)
                    }
                }
            }
        } else {
            let reservesSquare: Bool = shelf.items.mixesVideoFrames
            Carousel(spacing: Theme.Spacing.cardGap) {
                ForEach(Array(shelf.items.enumerated()), id: \.offset) { _, item in
                    ItemLink(item: item, siblings: shelf.items) {
                        SquareCard(item: item, reservesSquare: reservesSquare)
                    }
                }
            }
        }
    }
}

struct ShelfList: View {
    let shelves: [Shelf]

    var body: some View {
        LazyVStack(alignment: .leading, spacing: Theme.Spacing.section) {
            ForEach(Array(shelves.enumerated()), id: \.offset) { _, shelf in
                ShelfView(shelf: shelf)
            }
        }
    }
}

/// A horizontal row that bleeds off the trailing edge and snaps to its items.
struct Carousel<Content: View>: View {
    var spacing: CGFloat = Theme.Spacing.cardGap
    @ViewBuilder let content: () -> Content

    var body: some View {
        ScrollView(.horizontal) {
            LazyHStack(alignment: .top, spacing: spacing) {
                content()
            }
            .scrollTargetLayout()
        }
        .contentMargins(.horizontal, Theme.Spacing.margin, for: .scrollContent)
        .scrollTargetBehavior(.viewAligned)
        .scrollIndicators(.hidden)
        // Card shadows must not be cut off at the scroll view's edge.
        .scrollClipDisabled()
    }
}

/// Songs in columns of four that page horizontally.
struct SongColumns: View {
    let items: [Item]
    var rowsPerColumn: Int = 4

    var body: some View {
        Carousel(spacing: Theme.Spacing.cardGap) {
            ForEach(Array(columns.enumerated()), id: \.offset) { _, column in
                VStack(spacing: 0) {
                    ForEach(Array(column.enumerated()), id: \.offset) { _, item in
                        ItemLink(item: item, siblings: items) {
                            ItemRow(item: item, artworkSize: Theme.Size.mediumRowArtwork)
                        }
                    }
                }
                .containerRelativeFrame(.horizontal) { length, _ in
                    min(max(length - 60, 240), 420)
                }
            }
        }
    }

    private var columns: [[Item]] {
        stride(from: 0, to: items.count, by: rowsPerColumn).map { start in
            Array(items[start..<min(start + rowsPerColumn, items.count)])
        }
    }
}

/// The "see all" page behind a section header: song rows under Play and Shuffle, or a grid of cards.
struct ItemListView: View {
    let title: String
    let items: [Item]
    /// Shows a spinner at the end that calls `onEnd` as it comes on screen.
    var hasMore: Bool = false
    /// Restarts the spinner's load when it changes; a page can add no items once filtered.
    var pageKey: String? = nil
    var onEnd: (() -> Void)? = nil

    var body: some View {
        Group {
            if items.isEmpty && !hasMore {
                ContentUnavailableView("no_results_found", systemImage: "music.note.list")
            } else if !items.isEmpty && items.allSatisfy({ (item: Item) -> Bool in item.kind == ItemKind.song }) {
                // A List for the system swipe actions; it builds the spinner (which asks for a page) only once it is scrolled to.
                List {
                    LibraryPlayButtons(items: items)
                        .padding(.vertical, 8)
                        .padding(.horizontal, Theme.Spacing.listMargin)
                        .plainListRow()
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
                    spinner
                        .plainListRow()
                }
                .plainList()
            } else {
                ScrollView {
                    // Lazy, so that the spinner is only built (and asks for a page) once it is scrolled to.
                    LazyVStack(spacing: 0) {
                        ItemGrid(items: items)
                        spinner
                    }
                }
            }
        }
        .navigationTitle(Text(verbatim: title))
        .navigationBarTitleDisplayMode(.large)
    }

    @ViewBuilder
    private var spinner: some View {
        if hasMore, let onEnd {
            ProgressView()
                .frame(maxWidth: .infinity)
                .padding(.vertical, 16)
                .task(id: pageKey ?? String(items.count)) {
                    onEnd()
                }
        }
    }
}

/// An artist section's "see all": the section's items until the full list arrives, then that list,
/// continued page by page as its end is reached. A list that cannot be loaded leaves the section's items.
struct ArtistItemsView: View {
    let title: String
    let preview: [Item]
    let endpoint: String

    @State private var box: ScreenBox<ArtistItemsModel>
    /// nil until the model has answered.
    @State private var state: ArtistItemsState?
    /// Bumped by Retry, which starts over with a new model.
    @State private var attempt: Int = 0

    init(title: String, preview: [Item], endpoint: String) {
        self.title = title
        self.preview = preview
        self.endpoint = endpoint
        _box = State(initialValue: ScreenBox<ArtistItemsModel> { ArtistItemsModel(endpoint: endpoint) })
    }

    var body: some View {
        let loaded: [Item] = state?.items ?? []
        let items: [Item] = loaded.isEmpty ? preview : loaded
        Group {
            if !items.isEmpty || state?.loaded == true {
                ItemListView(title: title, items: items, hasMore: state?.hasMore == true, pageKey: state?.continuation) {
                    box.model.loadMore()
                }
            } else if state?.failed == true {
                ContentUnavailableView {
                    Label(ScreenModelKt.isOnline() ? String(localized: "page_load_failed") : String(localized: "error_no_internet"), systemImage: "wifi.exclamationmark")
                } actions: {
                    Button("retry") {
                        let again: String = endpoint
                        box = ScreenBox<ArtistItemsModel> { ArtistItemsModel(endpoint: again) }
                        state = nil
                        attempt += 1
                    }
                }
            } else {
                SkeletonRows()
            }
        }
        .navigationTitle(Text(verbatim: title))
        .navigationBarTitleDisplayMode(.large)
        .task(id: attempt) {
            for await next in box.model.state {
                state = next
            }
        }
    }
}

/// Cards in as many 180 pt columns as fit (two on an iPhone).
struct ItemGrid: View {
    let items: [Item]

    var body: some View {
        LazyVGrid(
            columns: [GridItem(
                .adaptive(minimum: AppSettings.shared.gridMinimum(regular: false), maximum: 240),
                spacing: Theme.Spacing.gridGap,
                alignment: .top
            )],
            spacing: 20
        ) {
            ForEach(Array(items.enumerated()), id: \.offset) { _, item in
                ItemLink(item: item, siblings: items) {
                    SquareCard(item: item, size: nil)
                }
            }
        }
        .padding(.horizontal, Theme.Spacing.listMargin)
    }
}

// MARK: - Navigation

extension View {
    /// Registers the pages behind `Route`; applied by the shell to every tab's root.
    func browseDestinations(tab: AppTab) -> some View {
        navigationDestination(for: Route.self) { route in
            RouteView(route: route, tab: tab)
        }
    }
}

struct RouteView: View {
    let route: Route

    @Environment(AppModel.self) private var app: AppModel
    /// Album, playlist and artist pages: their header and the tile they grew from (`PageReveal`).
    @State private var morphPage: MorphPage

    init(route: Route, tab: AppTab) {
        self.route = route
        _morphPage = State(initialValue: MorphPage(route: route, tab: tab))
    }

    var body: some View {
        let id: MorphID? = MorphID(route)
        page
            .offlineBanner()
            .environment(\.morphHeaderID, id)
            .environment(\.morphPage, morphPage)
            .background {
                if id != nil {
                    BackAction {
                        app.closePage(morphPage)
                    }
                    .frame(width: 0, height: 0)
                    .accessibilityHidden(true)
                }
            }
            .onAppear {
                app.reveal.adopt(morphPage)
            }
    }

    @ViewBuilder
    private var page: some View {
        switch route {
        case .album(let id):
            AlbumView(id: id)
        case .artist(let id):
            ArtistView(id: id)
        case .playlist(let id):
            PlaylistView(id: id)
        case .items(let title, let items, let more):
            if let more {
                ArtistItemsView(title: title, preview: items, endpoint: more)
            } else {
                ItemListView(title: title, items: items)
            }
        case .library(let kind):
            if kind == LibraryKind.downloaded {
                PlaylistView(id: downloadedSongsID)
            } else {
                LibraryListView(kind: kind)
            }
        case .category(let id, let title):
            CategoryView(id: id, title: title)
        case .recognition:
            RecognitionView()
        case .podcasts:
            PodcastsView(isRoot: false)
        }
    }
}

// MARK: - Account button

/// The round account button for a screen's toolbar: `.toolbar { AccountToolbarItem() }`.
struct AccountToolbarItem: ToolbarContent {
    var body: some ToolbarContent {
        ToolbarItem(placement: .topBarTrailing) {
            AccountButton()
        }
        .sharedBackgroundVisibility(.hidden)
    }
}

/// Phone only: on iPad the Account row at the foot of the sidebar is the entry, and this draws nothing.
struct AccountButton: View {
    var size: CGFloat = Theme.Size.avatar

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        if !app.padLayout {
            Button {
                app.showAccount = true
            } label: {
                AccountAvatar(size: size)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text("account"))
        }
    }
}

// MARK: - Root screen titles

extension View {
    /// The title of a tab's root screen, as in Apple Music: large, in the bar row at the leading edge
    /// (beside the account button on Phone), fixed while the content is pulled down and gone once it
    /// is scrolled. Under the iPad top tab bar the selected tab is the title and the page has none.
    func rootTitle(_ title: Text, titled: Bool = true) -> some View {
        modifier(RootTitle(title: title, titled: titled))
    }

    /// Pull to refresh. The refresh lasts long enough for the refresh control to settle (ending it
    /// at once left the content pushed down), and the reload runs unstructured so that a cancelled
    /// refresh task cannot drop its state update.
    func reloadable(_ reload: @escaping @MainActor () async -> Void) -> some View {
        refreshable {
            let work: Task<Void, Never> = Task { @MainActor in
                await reload()
            }
            try? await Task.sleep(for: .milliseconds(600))
            await work.value
        }
    }
}

private struct RootTitle: ViewModifier {
    let title: Text
    /// False for a screen whose content is its own header (Search): no title beside a sidebar either.
    let titled: Bool

    @Environment(\.tabBarPlacement) private var placement: TabBarPlacement?
    @Environment(\.horizontalSizeClass) private var sizeClass: UserInterfaceSizeClass?
    @State private var scrolled: Bool = false
    /// True while the sidebar lies over the page (Mid) instead of beside it, covering the title.
    @State private var atEdge: Bool = false

    func body(content: Content) -> some View {
        // The system title is never shown: it sits a row below the bar when large and turns into a
        // small centred one when scrolled. The bar itself stays, for the safe area.
        content
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(NavigationBarItem.TitleDisplayMode.inline)
            .toolbar(removing: ToolbarDefaultItemKind.title)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    if showsTitle {
                        label
                    }
                }
                .sharedBackgroundVisibility(.hidden)
            }
            .scrollEdgeEffectStyle(.soft, for: .top)
            .onScrollGeometryChange(
                for: Bool.self,
                of: { (geometry: ScrollGeometry) -> Bool in
                    geometry.contentOffset.y + geometry.contentInsets.top > 4
                },
                action: { (_: Bool, now: Bool) in
                    scrolled = now
                }
            )
    }

    private var covered: Bool { atEdge && placement == TabBarPlacement.sidebar }

    private var showsTitle: Bool {
        placement != TabBarPlacement.topBar && (titled || placement != TabBarPlacement.sidebar)
    }

    private var label: some View {
        title
            .font(Theme.Fonts.largeTitle)
            .foregroundStyle(.primary)
            .lineLimit(1)
            .fixedSize()
            // The bar insets its items less than the pages inset their content.
            .padding(.leading, sizeClass == .regular ? 12 : 4)
            .opacity(scrolled || covered ? 0 : 1)
            .animation(.easeOut(duration: 0.15), value: scrolled)
            .onGeometryChange(
                for: Bool.self,
                of: { (geometry: GeometryProxy) -> Bool in
                    // Beside the sidebar the title starts past it; under an overlaid one it starts
                    // at the window's edge.
                    geometry.frame(in: .global).minX < 200
                },
                action: { (now: Bool) in
                    atEdge = now
                }
            )
            .allowsHitTesting(false)
            .accessibilityAddTraits(.isHeader)
    }
}

/// The YouTube profile picture when signed in (initials on a gradient until it loads), a plain person glyph otherwise.
struct AccountAvatar: View {
    var size: CGFloat = Theme.Size.avatar

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        if app.account == nil {
            Image(systemName: "person.crop.circle.fill")
                .resizable()
                .foregroundStyle(.secondary)
                .frame(width: size, height: size)
        } else {
            ZStack {
                Circle().fill(LinearGradient(
                    colors: [Color(hex: 0xA8BCD9), Color(hex: 0x8B95BD), Color(hex: 0x7D83B0)],
                    startPoint: .top,
                    endPoint: .bottom
                ))
                if let initials: String = initials {
                    Text(verbatim: initials)
                        .font(.system(size: size * 0.39, weight: .semibold))
                        .foregroundStyle(Color.white)
                }
                if let photo: String = app.accountPhoto {
                    AsyncImage(url: BrowseKt.artworkUrl(url: photo, pixels: Int32(size * 3)).flatMap { URL(string: $0) }) { (image: Image) in
                        image.resizable().aspectRatio(contentMode: .fill)
                    } placeholder: {
                        Color.clear
                    }
                }
            }
            .frame(width: size, height: size)
            .clipShape(Circle())
        }
    }

    private var initials: String? {
        guard let name: String = app.account, !name.isEmpty else { return nil }
        let letters: [String] = name.split(separator: " ").prefix(2).compactMap { word in
            word.first.map { String($0).uppercased() }
        }
        return letters.isEmpty ? nil : letters.joined()
    }
}

/// Offers sign-in while signed out; nothing in the app waits for it. Dismissing it hides it for good
/// on its screen, which keeps the choice in `dismissed`.
struct SignInCard: View {
    let compact: Bool
    /// Outside the card, so that a hidden card leaves no gap.
    let margin: CGFloat
    let spaceBelow: CGFloat
    @Binding var dismissed: Bool

    @Environment(AppModel.self) private var app: AppModel

    var body: some View {
        if app.account == nil && !dismissed {
            HStack(alignment: .top, spacing: compact ? 10 : 14) {
                Image(systemName: "person.crop.circle.fill")
                    .font(.system(size: compact ? 28 : 40))
                    .foregroundStyle(.secondary)
                VStack(alignment: .leading, spacing: compact ? 8 : 12) {
                    Text("login_prompt")
                        .font(compact ? Theme.Fonts.footnote : Font.subheadline)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                    Button("sign_in") {
                        app.signIn()
                    }
                    .buttonStyle(.glassProminent)
                    .controlSize(compact ? .small : .regular)
                }
                Spacer(minLength: 0)
                Button {
                    withAnimation {
                        dismissed = true
                    }
                } label: {
                    Image(systemName: "xmark")
                        .font(Font.footnote.weight(.semibold))
                        .foregroundStyle(.secondary)
                        .frame(width: 28, height: 28)
                        .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("dismiss"))
            }
            .padding(compact ? 12 : 16)
            .background(Color.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: Theme.Radius.topPick, style: .continuous))
            .padding(.horizontal, margin)
            .padding(.bottom, spaceBelow)
            .transition(.opacity)
        }
    }
}

// MARK: - Add to playlist

/// The sheet behind "Add to playlist": pick one of the user's playlists, several with Select, or create one.
struct PlaylistPickerView: View {
    let items: [Item]

    @Environment(\.dismiss) private var dismiss: DismissAction
    @Environment(\.colorScheme) private var colorScheme: ColorScheme
    @State private var showCreate: Bool = false
    /// nil until the library has answered.
    @State private var playlists: [Item]?
    /// The songs of `items`; nil until they are known, empty when they could not be fetched.
    @State private var songs: [Item]?
    @State private var songCount: Int = 0
    /// How many of the songs each playlist has already.
    @State private var duplicates: [String: Int] = [:]
    @State private var query: String = ""
    @State private var selecting: Bool = false
    @State private var chosen: Set<String> = []
    /// The playlists waiting for the duplicates question.
    @State private var asking: [Item] = []
    /// The playlists the songs could not be added to, offered again with Retry.
    @State private var failed: [Item] = []
    /// Set while the songs are being added, so that a second tap does not add them twice.
    @State private var adding: Bool = false

    var body: some View {
        NavigationStack {
            Group {
                if let playlists {
                    if playlists.count > 10 {
                        list(playlists)
                            .searchable(text: $query, prompt: Text("search"))
                    } else {
                        list(playlists)
                    }
                } else {
                    SkeletonRows(artwork: Theme.Size.playlistRowArtwork)
                }
            }
            .task {
                for await found in LibraryKt.addablePlaylists() {
                    // A playlist is not offered as a place for its own songs.
                    playlists = found.filter { (playlist: Item) -> Bool in
                        !items.contains { (item: Item) -> Bool in item.id == playlist.id }
                    }
                }
            }
            .task {
                await loadSongs()
            }
            .navigationTitle("add_to_playlist")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button {
                        dismiss()
                    } label: {
                        Image(systemName: "xmark")
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if selecting {
                        Button("add") {
                            add(to: (playlists ?? []).filter { (playlist: Item) -> Bool in chosen.contains(playlist.id) })
                        }
                        .disabled(chosen.isEmpty || songs == nil || adding)
                    } else {
                        Button("select_playlists") {
                            selecting = true
                        }
                    }
                }
            }
            .sheet(isPresented: $showCreate) {
                PlaylistDetailsSheet(onCreated: { (created: Item) in
                    add(to: [created])
                })
                // This sheet's own scheme, which Now Playing may have pinned against its dark window.
                .preferredColorScheme(colorScheme)
            }
            .alert(
                "duplicates",
                isPresented: Binding<Bool>(
                    get: { !asking.isEmpty },
                    set: { (shown: Bool) in
                        if !shown {
                            asking = []
                        }
                    }
                )
            ) {
                let targets: [Item] = asking
                Button("add_anyway") {
                    perform(targets, skipDuplicates: false)
                }
                if songCount > 1 {
                    Button("skip_duplicates") {
                        perform(targets, skipDuplicates: true)
                    }
                }
                Button("cancel", role: .cancel) {}
            } message: {
                Text(verbatim: duplicatesMessage)
            }
            .alert(
                Text(verbatim: String(format: String(localized: "add_to_playlist_failed"), titles(failed))),
                isPresented: Binding<Bool>(
                    get: { !failed.isEmpty },
                    set: { (shown: Bool) in
                        if !shown {
                            failed = []
                        }
                    }
                )
            ) {
                let targets: [Item] = failed
                Button("retry") {
                    retry(targets)
                }
                Button("cancel", role: .cancel) {}
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func list(_ playlists: [Item]) -> some View {
        let shown: [Item] = query.isEmpty ? playlists : playlists.filter { (playlist: Item) -> Bool in
            playlist.title.localizedStandardContains(query)
        }
        return List {
            if !selecting {
                Button {
                    showCreate = true
                } label: {
                    Label("new_playlist", systemImage: "plus")
                }
                .disabled(songs == nil || adding)
            }
            ForEach(shown, id: \.id) { (playlist: Item) in
                Button {
                    if selecting {
                        if chosen.contains(playlist.id) {
                            chosen.remove(playlist.id)
                        } else {
                            chosen.insert(playlist.id)
                        }
                    } else {
                        add(to: [playlist])
                    }
                } label: {
                    HStack(spacing: 12) {
                        ItemRow(item: playlist, artworkSize: Theme.Size.rowArtwork, showsAccessory: false)
                        if selecting {
                            Image(systemName: chosen.contains(playlist.id) ? "checkmark.circle.fill" : "circle")
                                .foregroundStyle(chosen.contains(playlist.id) ? Theme.accent : Color.secondary)
                        } else if songCount > 0, duplicates[playlist.id] == songCount {
                            Image(systemName: "checkmark")
                                .foregroundStyle(Theme.accent)
                        }
                    }
                    .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .disabled(songs == nil || adding)
            }
        }
        .listStyle(.plain)
    }

    private var duplicatesMessage: String {
        let count: Int = asking.map { (playlist: Item) -> Int in duplicates[playlist.id] ?? 0 }.max() ?? 0
        return count == 1
            ? String(localized: "duplicates_description_single")
            : String(format: String(localized: "duplicates_description_multiple"), count)
    }

    private func titles(_ playlists: [Item]) -> String {
        ListFormatter.localizedString(byJoining: playlists.map { (playlist: Item) -> String in playlist.title })
    }

    private func loadSongs() async {
        let found: [Item] = await ItemActions.tracks(of: items)
        let ids: [String] = found.map { (song: Item) -> String in song.id }
        if let counts: [String: KotlinInt] = try? await LibraryActionsKt.playlistDuplicateCounts(songIds: ids) {
            duplicates = counts.mapValues { (count: KotlinInt) -> Int in Int(count.intValue) }
        }
        songCount = Set(ids).count
        songs = found
    }

    /// Asks first when any of `targets` has some of the songs already.
    private func add(to targets: [Item]) {
        guard let songs, !songs.isEmpty else {
            failed = targets
            return
        }
        if targets.contains(where: { (playlist: Item) -> Bool in (duplicates[playlist.id] ?? 0) > 0 }) {
            asking = targets
        } else {
            perform(targets, skipDuplicates: false)
        }
    }

    private func perform(_ targets: [Item], skipDuplicates: Bool) {
        guard let songs else { return }
        adding = true
        Task {
            var missed: [Item] = []
            for playlist in targets {
                do {
                    try await LibraryActionsKt.addToPlaylist(playlistId: playlist.id, songs: songs, skipDuplicates: skipDuplicates)
                } catch {
                    missed.append(playlist)
                }
            }
            let added: [Item] = targets.filter { (playlist: Item) -> Bool in
                !missed.contains { (other: Item) -> Bool in other.id == playlist.id }
            }
            if !added.isEmpty {
                NoticeCenter.shared.show(String(format: String(localized: "added_to_playlist_notice"), titles(added)), symbol: "text.badge.plus")
            }
            adding = false
            if missed.isEmpty {
                dismiss()
            } else {
                failed = missed
            }
        }
    }

    private func retry(_ targets: [Item]) {
        Task {
            // The songs of an album or playlist could not be fetched; they are asked for again.
            if songs?.isEmpty == true {
                await loadSongs()
            }
            add(to: targets)
        }
    }
}

private struct PlaylistPickerSheet: ViewModifier {
    let inNowPlaying: Bool

    @Environment(AppModel.self) private var app: AppModel
    @Environment(PlayerModel.self) private var player: PlayerModel

    func body(content: Content) -> some View {
        content.sheet(isPresented: isPresented) {
            if let item: Item = app.playlistPickerItem {
                PlaylistPickerView(items: [item])
                    .environment(app)
                    .environment(player)
                    .preferredColorScheme(NowPlayingStatusBar.sheetScheme(app))
            }
        }
        .sheet(isPresented: sharesLyrics) {
            if let request: LyricsShareRequest = app.lyricsShare {
                LyricsShareSheet(lines: request.lines, start: 0, track: request.track)
                    .preferredColorScheme(NowPlayingStatusBar.sheetScheme(app))
            }
        }
    }

    private var sharesLyrics: Binding<Bool> {
        Binding<Bool>(
            get: { app.lyricsShare != nil && app.showNowPlaying == inNowPlaying },
            set: { (shown: Bool) in
                if !shown {
                    app.lyricsShare = nil
                }
            }
        )
    }

    private var isPresented: Binding<Bool> {
        Binding<Bool>(
            get: { app.playlistPickerItem != nil && app.showNowPlaying == inNowPlaying },
            set: { shown in
                if !shown {
                    app.playlistPickerItem = nil
                }
            }
        )
    }
}

/// Songs dropped on a sidebar playlist, waiting for the duplicates question or offered again after a failure.
struct PlaylistDrop {
    let items: [Item]
    let playlist: SidebarPlaylist
    var songs: [Item] = []
    var duplicates: Int = 0
    var failed: Bool = false
}

extension AppModel {
    /// A drop on a sidebar playlist follows the picker's rules: asks when the playlist has some of the
    /// songs already, offers Retry when they cannot be added. Ignored on a playlist the user cannot edit.
    func drop(_ items: [Item], on playlist: SidebarPlaylist) {
        guard playlist.isEditable, !items.isEmpty,
              !items.contains(where: { (item: Item) -> Bool in item.id == playlist.id }) else { return }
        Task {
            let songs: [Item] = await ItemActions.tracks(of: items)
            guard !songs.isEmpty else {
                await raise(PlaylistDrop(items: items, playlist: playlist, failed: true))
                return
            }
            let ids: [String] = songs.map { (song: Item) -> String in song.id }
            let counts: [String: KotlinInt] = (try? await LibraryActionsKt.playlistDuplicateCounts(songIds: ids)) ?? [:]
            let found: PlaylistDrop = PlaylistDrop(items: items, playlist: playlist, songs: songs, duplicates: Int(counts[playlist.id]?.intValue ?? 0))
            if found.duplicates > 0 {
                await raise(found)
            } else {
                await addDropped(found, skipDuplicates: false)
            }
        }
    }

    func addDropped(_ drop: PlaylistDrop, skipDuplicates: Bool) async {
        do {
            try await LibraryActionsKt.addToPlaylist(playlistId: drop.playlist.id, songs: drop.songs, skipDuplicates: skipDuplicates)
            NoticeCenter.shared.show(String(format: String(localized: "added_to_playlist_notice"), drop.playlist.title), symbol: "text.badge.plus")
        } catch {
            var failed: PlaylistDrop = drop
            failed.failed = true
            await raise(failed)
        }
    }

    /// Waits out the dismissal of the alert that may have started this (its binding clears
    /// `playlistDrop`, and SwiftUI skips an alert asked for while another is still on screen).
    private func raise(_ drop: PlaylistDrop) async {
        try? await Task.sleep(for: .milliseconds(350))
        playlistDrop = drop
    }
}

/// The questions a drop on a sidebar playlist can raise, attached by the root.
private struct PlaylistDropAlerts: ViewModifier {
    @Environment(AppModel.self) private var app: AppModel

    func body(content: Content) -> some View {
        content
            .alert("duplicates", isPresented: isPresented(failed: false)) {
                if let drop: PlaylistDrop = app.playlistDrop {
                    Button("add_anyway") {
                        Task { await app.addDropped(drop, skipDuplicates: false) }
                    }
                    if Set(drop.songs.map { (song: Item) -> String in song.id }).count > 1 {
                        Button("skip_duplicates") {
                            Task { await app.addDropped(drop, skipDuplicates: true) }
                        }
                    }
                }
                Button("cancel", role: .cancel) {}
            } message: {
                let count: Int = app.playlistDrop?.duplicates ?? 0
                Text(verbatim: count == 1
                    ? String(localized: "duplicates_description_single")
                    : String(format: String(localized: "duplicates_description_multiple"), count))
            }
            .alert(
                Text(verbatim: String(format: String(localized: "add_to_playlist_failed"), app.playlistDrop?.playlist.title ?? "")),
                isPresented: isPresented(failed: true)
            ) {
                if let drop: PlaylistDrop = app.playlistDrop {
                    Button("retry") {
                        app.drop(drop.items, on: drop.playlist)
                    }
                }
                Button("cancel", role: .cancel) {}
            }
    }

    private func isPresented(failed: Bool) -> Binding<Bool> {
        Binding<Bool>(
            get: { app.playlistDrop?.failed == failed },
            set: { (shown: Bool) in
                if !shown {
                    app.playlistDrop = nil
                }
            }
        )
    }
}

extension View {
    func playlistDropAlerts() -> some View {
        modifier(PlaylistDropAlerts())
    }
}

extension View {
    /// Presents the "add to playlist" sheet and the lyrics share card when an item menu asks for them. The root attaches it with
    /// `inNowPlaying: false`, the Now Playing cover with `true`, so that exactly one of them presents.
    func playlistPickerSheet(inNowPlaying: Bool) -> some View {
        modifier(PlaylistPickerSheet(inNowPlaying: inNowPlaying))
    }
}

// MARK: - Swiped row highlight

/// Apple Music's look for a row swiped open: the row lights up beside its buttons, so that the two read as one.
/// SwiftUI does not say whether a row is swiped; its List cell does (`UICellConfigurationState.isSwiped`).
private struct SwipeHighlight: ViewModifier {
    @State private var swiped: Bool = false
    /// Temporary: the measurements of a swiped row's cell, shown over it.
    @State private var report: String? = nil

    func body(content: Content) -> some View {
        content
            .background {
                RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous)
                    .fill(Color.primary.opacity(0.08))
                    .opacity(swiped ? 1 : 0)
                    .animation(.easeOut(duration: 0.2), value: swiped)
                    .background {
                        SwipeStateProbe { (isSwiped: Bool, measured: String?) in
                            if isSwiped != swiped {
                                swiped = isSwiped
                            }
                            report = isSwiped ? measured ?? report : nil
                        }
                    }
            }
            .overlay(alignment: .trailing) {
                if let report {
                    Text(verbatim: report)
                        .font(Font.system(size: 9, design: .monospaced))
                        .fixedSize()
                        .foregroundStyle(Color.black)
                        .padding(4)
                        .background(Color.yellow)
                        .allowsHitTesting(false)
                }
            }
    }
}

private struct SwipeStateProbe: UIViewRepresentable {
    let changed: (Bool, String?) -> Void

    func makeUIView(context: Context) -> SwipeStateProbeView {
        let view: SwipeStateProbeView = SwipeStateProbeView()
        view.changed = changed
        return view
    }

    func updateUIView(_ view: SwipeStateProbeView, context: Context) {
        view.changed = changed
    }
}

final class SwipeStateProbeView: UIView {
    var changed: ((Bool, String?) -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) is not used")
    }

    /// Hooked again whenever the row lands in a cell, which the List reuses for other rows.
    override func didMoveToWindow() {
        super.didMoveToWindow()
        guard window != nil else { return }
        var ancestor: UIView? = superview
        while let view: UIView = ancestor, !(view is UICollectionViewCell) {
            ancestor = view.superview
        }
        guard let cell: UICollectionViewCell = ancestor as? UICollectionViewCell else { return }
        SwipeStateProbeView.hook(cell)
        SwipeStateProbeView.probes.setObject(self, forKey: cell)
    }

    /// The probe now in each cell; weak both ways, so that neither outlives its row.
    private static let probes: NSMapTable<UICollectionViewCell, SwipeStateProbeView> = NSMapTable.weakToWeakObjects()
    private static let hooked: NSHashTable<UICollectionViewCell> = NSHashTable.weakObjects()

    /// Keeps whatever handler the List gave the cell, and runs it first.
    private static func hook(_ cell: UICollectionViewCell) {
        guard !hooked.contains(cell) else { return }
        hooked.add(cell)
        let original: UICollectionViewCell.ConfigurationUpdateHandler? = cell.configurationUpdateHandler
        cell.configurationUpdateHandler = { (cell: UICollectionViewCell, state: UICellConfigurationState) in
            original?(cell, state)
            let swiped: Bool = state.isSwiped
            let probe: SwipeStateProbeView? = probes.object(forKey: cell)
            // After the cell's own update, which may run inside one of SwiftUI's.
            Task { @MainActor in
                probe?.changed?(swiped, nil)
                guard swiped else { return }
                // Once the swipe has settled.
                try? await Task.sleep(for: .milliseconds(600))
                probe?.changed?(true, probe?.measure(cell))
            }
        }
    }

    /// Temporary diagnostics: x positions in the window and leading insets, in points.
    func measure(_ cell: UICollectionViewCell) -> String {
        var ancestor: UIView? = cell.superview
        while let view: UIView = ancestor, !(view is UICollectionView) {
            ancestor = view.superview
        }
        func x(_ view: UIView?) -> String {
            guard let view, let window else { return "-" }
            return String(format: "%.0f", view.convert(view.bounds, to: window).minX)
        }
        func w(_ view: UIView?) -> String {
            String(format: "%.0f", view?.bounds.width ?? -1)
        }
        var lines: [String] = []
        if let list: UICollectionView = ancestor as? UICollectionView {
            lines.append("list x \(x(list)) w \(w(list)) safe \(Int(list.safeAreaInsets.left)) inset \(Int(list.adjustedContentInset.left)) margin \(Int(list.layoutMargins.left))")
            for sub in list.subviews where String(describing: type(of: sub)).contains("Swipe") {
                lines.append("\(String(describing: type(of: sub)).prefix(28)) x \(x(sub)) w \(w(sub))")
            }
        }
        lines.append("cell x \(x(cell)) w \(w(cell)) safe \(Int(cell.safeAreaInsets.left)) margin \(Int(cell.layoutMargins.left))")
        lines.append("contentView x \(x(cell.contentView)) row x \(x(self))")
        // The swipe buttons' container: a cell subview that is not the content view.
        for sub in cell.subviews where sub !== cell.contentView && sub.bounds.width > 1 {
            lines.append("\(String(describing: type(of: sub)).prefix(28)) x \(x(sub)) w \(w(sub))")
        }
        lines.append("window w \(w(window))")
        return lines.joined(separator: "\n")
    }
}

extension View {
    /// Lights the row up while its swipe actions are open. Only inside a List row that has swipe actions.
    func swipeHighlight() -> some View {
        modifier(SwipeHighlight())
    }
}

/// The leading safe area becomes padding: the same place on screen, but the List's frame no longer under it.
/// SwiftUI's geometry reports no inset for the iPad sidebar, though UIKit gives the List one; so a UIKit view
/// behind the List, which the padding does not move, reports its own.
private struct SidebarClearance: ViewModifier {
    @State private var leading: CGFloat = 0

    func body(content: Content) -> some View {
        content
            .padding(.leading, leading)
            .ignoresSafeArea(.container, edges: .leading)
            .background {
                LeadingSafeAreaProbe { (inset: CGFloat) in
                    if inset != leading {
                        leading = inset
                    }
                }
                .ignoresSafeArea(.container, edges: .leading)
            }
    }
}

private struct LeadingSafeAreaProbe: UIViewRepresentable {
    let changed: (CGFloat) -> Void

    func makeUIView(context: Context) -> LeadingSafeAreaProbeView {
        let view: LeadingSafeAreaProbeView = LeadingSafeAreaProbeView()
        view.changed = changed
        return view
    }

    func updateUIView(_ view: LeadingSafeAreaProbeView, context: Context) {
        view.changed = changed
    }
}

final class LeadingSafeAreaProbeView: UIView {
    var changed: ((CGFloat) -> Void)?

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) is not used")
    }

    override func safeAreaInsetsDidChange() {
        super.safeAreaInsetsDidChange()
        report()
    }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        report()
    }

    /// Outside the layout pass that changed it.
    private func report() {
        let inset: CGFloat = window == nil ? 0 : safeAreaInsets.left
        DispatchQueue.main.async { [weak self] in
            self?.changed?(inset)
        }
    }
}
