// Ported from @kawarp/core (https://github.com/better-lyrics/kawarp):
//
// MIT License
//
// Copyright (c) 2026 Better Lyrics
//
// Permission is hereby granted, free of charge, to any person obtaining a copy
// of this software and associated documentation files (the "Software"), to deal
// in the Software without restriction, including without limitation the rights
// to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
// copies of the Software, and to permit persons to whom the Software is
// furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all
// copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
// IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
// FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
// AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
// LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
// SOFTWARE.
//

import ImageIO
import Shared
import SwiftUI

// Android's Dynamic player background: the cover, tinted and blurred once into a small texture, then
// warped every frame by `dynamicBackground` in DynamicBackground.metal.

/// Draws nothing until the first cover's texture is ready, so whatever is under it shows until then.
struct DynamicBackground: View {
    let url: String?
    let paused: Bool
    let speed: Float
    let warp: Float
    let saturation: Float
    let brightness: Float
    /// Kawase passes, 0 to 16.
    let blurPasses: Int
    /// False for a picture other than the playing song's: it then keeps its own texture and clock.
    let sharesNowPlaying: Bool

    /// Stays under the current texture while it fades in, so that it fades in over the old one and not over nothing.
    @State private var previous: CGImage?
    @State private var current: CGImage?
    @State private var generation: Int = 0
    @State private var fadeStart: Date = Date.distantPast
    @State private var ownClock: DynamicBackgroundClock = DynamicBackgroundClock()

    init(url: String?, paused: Bool, speed: Float, warp: Float, saturation: Float, brightness: Float, blurPasses: Int, sharesNowPlaying: Bool = true) {
        self.url = url
        self.paused = paused
        self.speed = speed
        self.warp = warp
        self.saturation = saturation
        self.brightness = brightness
        self.blurPasses = blurPasses
        self.sharesNowPlaying = sharesNowPlaying
        _current = State(initialValue: sharesNowPlaying ? NowPlayingSession.shared.dynamicBackgroundTexture?.image : nil)
    }

    var body: some View {
        let key: String = "\(blurPasses) \(url ?? "")"
        TimelineView(.animation(minimumInterval: 1.0 / 60.0, paused: paused)) { context in
            let clock: DynamicBackgroundClock = sharesNowPlaying ? NowPlayingSession.shared.dynamicBackgroundClock : ownClock
            let time: Float = clock.advance(to: context.date, speed: speed)
            ZStack {
                if let previous {
                    warped(previous, time: time)
                }
                if let current {
                    warped(current, time: time)
                        .id(generation)
                        .transition(.opacity)
                }
            }
        }
        .task(id: key) {
            let session: NowPlayingSession = NowPlayingSession.shared
            if sharesNowPlaying, let cached: (key: String, image: CGImage) = session.dynamicBackgroundTexture, cached.key == key {
                current = cached.image
                return
            }
            let loaded: CGImage? = await DynamicBackgroundTexture.load(url, blurPasses: blurPasses)
            guard !Task.isCancelled else {
                return
            }
            guard let texture: CGImage = loaded else {
                previous = nil
                return
            }
            if sharesNowPlaying {
                session.dynamicBackgroundTexture = (key: key, image: texture)
            }
            // As Android does, a fade still in progress keeps whichever texture shows more.
            if Date().timeIntervalSince(fadeStart) >= 0.5 {
                previous = current
            }
            fadeStart = Date()
            withAnimation(.linear(duration: 1)) {
                current = texture
                generation += 1
            }
            try? await Task.sleep(for: .seconds(1))
            if !Task.isCancelled {
                previous = nil
            }
        }
    }

    /// The shader draws straight from the 128 x 128 texture, so no full-screen layer is rendered first.
    private func warped(_ texture: CGImage, time: Float) -> some View {
        Rectangle().colorEffect(
            ShaderLibrary.dynamicBackground(
                .boundingRect,
                .image(Image(decorative: texture, scale: 1)),
                .float(time),
                .float(warp),
                .float(saturation),
                .float(brightness)
            )
        )
    }
}

/// Adds each frame's time times the speed, as Android does, so that a new speed or a resume does not jump.
@MainActor
final class DynamicBackgroundClock {
    private var time: Double = 0
    private var last: Date?

    func advance(to date: Date, speed: Float) -> Float {
        if let last {
            let step: Double = date.timeIntervalSince(last)
            // A longer gap is a pause, which Android does not count either.
            if step > 0 && step < 0.25 {
                time += step * Double(speed)
            }
        }
        last = date
        return Float(time)
    }
}

/// Android's `dynamicBackgroundTexture`: a 128 x 128 copy of the cover whose dark areas are tinted,
/// then blurred with Kawase passes. Built once per cover; the shader only warps it.
enum DynamicBackgroundTexture {
    private static let side: Int = 128
    private static let tintIntensity: Float = 0.15
    private static let tintColor: SIMD3<Float> = SIMD3<Float>(0.157, 0.157, 0.235)

    @MainActor
    static func load(_ url: String?, blurPasses: Int) async -> CGImage? {
        guard let small: String = BrowseKt.artworkUrl(url: url, pixels: 256),
              let address: URL = URL(string: small) else { return nil }
        let response: (Data, URLResponse)? = try? await URLSession.shared.data(from: address)
        guard let data: Data = response?.0 else { return nil }
        let work: Task<CGImage?, Never> = Task.detached(priority: .userInitiated) {
            make(data, blurPasses: blurPasses)
        }
        return await withTaskCancellationHandler {
            await work.value
        } onCancel: {
            work.cancel()
        }
    }

    private static func make(_ data: Data, blurPasses: Int) -> CGImage? {
        guard let source: CGImageSource = CGImageSourceCreateWithData(data as CFData, nil),
              let image: CGImage = CGImageSourceCreateImageAtIndex(source, 0, nil) else { return nil }
        let n: Int = side
        var bytes: [UInt8] = [UInt8](repeating: 0, count: n * n * 4)
        let drawn: Bool = bytes.withUnsafeMutableBytes { (buffer: UnsafeMutableRawBufferPointer) -> Bool in
            guard let context: CGContext = CGContext(
                data: buffer.baseAddress,
                width: n,
                height: n,
                bitsPerComponent: 8,
                bytesPerRow: n * 4,
                space: CGColorSpaceCreateDeviceRGB(),
                bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
            ) else { return false }
            context.interpolationQuality = .high
            context.draw(image, in: CGRect(x: 0, y: 0, width: n, height: n))
            return true
        }
        guard drawn else { return nil }

        var read: [SIMD3<Float>] = (0..<(n * n)).map { (i: Int) -> SIMD3<Float> in
            var color: SIMD3<Float> = SIMD3<Float>(Float(bytes[i * 4]), Float(bytes[i * 4 + 1]), Float(bytes[i * 4 + 2])) / 255
            let t: Float = min(max((0.299 * color.x + 0.587 * color.y + 0.114 * color.z) / 0.5, 0), 1)
            let k: Float = (1 - t * t * (3 - 2 * t)) * tintIntensity
            color += (tintColor - color) * k
            return color
        }
        var write: [SIMD3<Float>] = read
        for pass in 0..<min(max(blurPasses, 0), 16) {
            if Task.isCancelled {
                return nil
            }
            let offset: Float = Float(pass) + 0.5
            for y in 0..<n {
                for x in 0..<n {
                    let px: Float = Float(x)
                    let py: Float = Float(y)
                    let sum: SIMD3<Float> = sample(read, px - offset, py - offset)
                        + sample(read, px + offset, py - offset)
                        + sample(read, px - offset, py + offset)
                        + sample(read, px + offset, py + offset)
                    write[y * n + x] = sum * 0.25
                }
            }
            swap(&read, &write)
        }

        for i in 0..<(n * n) {
            let color: SIMD3<Float> = read[i] * 255 + 0.5
            bytes[i * 4] = UInt8(min(max(color.x, 0), 255))
            bytes[i * 4 + 1] = UInt8(min(max(color.y, 0), 255))
            bytes[i * 4 + 2] = UInt8(min(max(color.z, 0), 255))
            bytes[i * 4 + 3] = 255
        }
        guard let provider: CGDataProvider = CGDataProvider(data: Data(bytes) as CFData) else { return nil }
        return CGImage(
            width: n,
            height: n,
            bitsPerComponent: 8,
            bitsPerPixel: 32,
            bytesPerRow: n * 4,
            space: CGColorSpaceCreateDeviceRGB(),
            bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.noneSkipLast.rawValue),
            provider: provider,
            decode: nil,
            shouldInterpolate: true,
            intent: CGColorRenderingIntent.defaultIntent
        )
    }

    /// Clamp-to-edge bilinear sample with texel centres on integer coordinates.
    private static func sample(_ image: [SIMD3<Float>], _ px: Float, _ py: Float) -> SIMD3<Float> {
        let n: Int = side
        let fx0: Float = px.rounded(.down)
        let fy0: Float = py.rounded(.down)
        let fx: Float = px - fx0
        let fy: Float = py - fy0
        let x0: Int = min(max(Int(fx0), 0), n - 1)
        let x1: Int = min(max(Int(fx0) + 1, 0), n - 1)
        let y0: Int = min(max(Int(fy0), 0), n - 1)
        let y1: Int = min(max(Int(fy0) + 1, 0), n - 1)
        let top: SIMD3<Float> = image[y0 * n + x0] + (image[y0 * n + x1] - image[y0 * n + x0]) * fx
        let bottom: SIMD3<Float> = image[y1 * n + x0] + (image[y1 * n + x1] - image[y1 * n + x0]) * fx
        return top + (bottom - top) * fy
    }
}
