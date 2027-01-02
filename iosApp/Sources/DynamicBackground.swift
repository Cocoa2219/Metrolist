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

import AVFAudio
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
    /// How strongly it reacts to the beat of what is playing, 0 to 1; 0 for not at all.
    let beat: Float

    /// How much brighter the picture gets at the peak of a full-strength beat; the shader's BEAT_BRIGHTNESS.
    static let beatBrightnessBoost: Float = 0.12

    /// Stays under the current texture while it fades in, so that it fades in over the old one and not over nothing.
    @State private var previous: CGImage?
    @State private var current: CGImage?
    @State private var generation: Int = 0
    @State private var fadeStart: Date = Date.distantPast
    @State private var ownClock: DynamicBackgroundClock = DynamicBackgroundClock()

    init(url: String?, paused: Bool, speed: Float, warp: Float, saturation: Float, brightness: Float, blurPasses: Int, sharesNowPlaying: Bool = true, beat: Float = 0) {
        self.url = url
        self.paused = paused
        self.speed = speed
        self.warp = warp
        self.saturation = saturation
        self.brightness = brightness
        self.blurPasses = blurPasses
        self.sharesNowPlaying = sharesNowPlaying
        self.beat = sharesNowPlaying ? beat : 0
        _current = State(initialValue: sharesNowPlaying ? NowPlayingSession.shared.dynamicBackgroundTexture?.image : nil)
    }

    var body: some View {
        let key: String = "\(blurPasses) \(url ?? "")"
        TimelineView(.animation(minimumInterval: 1.0 / 60.0, paused: paused)) { context in
            let clock: DynamicBackgroundClock = sharesNowPlaying ? NowPlayingSession.shared.dynamicBackgroundClock : ownClock
            let time: Float = clock.advance(to: context.date, speed: speed, beat: beat)
            let pulse: Float = clock.pulse
            ZStack {
                if let previous {
                    warped(previous, time: time, pulse: pulse)
                }
                if let current {
                    warped(current, time: time, pulse: pulse)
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
        .task(id: beat > 0) {
            guard beat > 0 else {
                return
            }
            // Bluetooth and AirPlay play late, so a beat is shown when it is heard.
            DynamicBackgroundClock.outputLatency = AVAudioSession.sharedInstance().outputLatency
            for await _ in NotificationCenter.default.notifications(named: AVAudioSession.routeChangeNotification) {
                DynamicBackgroundClock.outputLatency = AVAudioSession.sharedInstance().outputLatency
            }
        }
    }

    /// The shader draws straight from the 128 x 128 texture, so no full-screen layer is rendered first.
    private func warped(_ texture: CGImage, time: Float, pulse: Float) -> some View {
        Rectangle().colorEffect(
            ShaderLibrary.dynamicBackground(
                .boundingRect,
                .image(Image(decorative: texture, scale: 1)),
                .float(time),
                .float(warp),
                .float(saturation),
                .float(brightness),
                .float(pulse)
            )
        )
    }
}

/// Adds each frame's time times the speed, as Android does, so that a new speed or a resume does not jump.
@MainActor
final class DynamicBackgroundClock {
    private var time: Double = 0
    private var last: Date?
    /// The onset the pulse follows.
    private var onset: (ticks: UInt64, strength: Float) = (0, 0)
    /// Onsets the taps have published that are not heard yet. The taps keep only the latest, which a
    /// slow route such as AirPlay would hear only after the next ones had replaced it.
    private var pending: [(ticks: UInt64, strength: Float)] = []
    /// The beat's effect on the latest frame, 0 to 1.
    private(set) var pulse: Float = 0

    /// Seconds from when the app hands audio over until it is heard.
    static var outputLatency: Double = 0

    private static let secondsPerTick: Double = {
        var timebase: mach_timebase_info_data_t = mach_timebase_info_data_t()
        mach_timebase_info(&timebase)
        return timebase.denom > 0 ? Double(timebase.numer) / Double(timebase.denom) / 1e9 : 0
    }()

    /// `beat` is how strongly to react to the beat, 0 for not at all.
    func advance(to date: Date, speed: Float, beat: Float) -> Float {
        pulse = beat > 0 ? envelope() * beat : 0
        if let last {
            let step: Double = date.timeIntervalSince(last)
            // A longer gap is a pause, which Android does not count either.
            if step > 0 && step < 0.25 {
                // A beat briefly speeds the warp up.
                time += step * Double(speed) * (1 + 5 * Double(pulse))
            }
        }
        last = date
        return Float(time)
    }

    /// The taps publish onsets, not a level, because they stop being called when playback pauses.
    /// Rises over 20 ms, then decays with a 90 ms time constant: gone after about 250 ms.
    private func envelope() -> Float {
        BeatPulse.heartbeat()
        let latest: (ticks: UInt64, strength: Float) = BeatPulse.latest()
        let now: UInt64 = mach_absolute_time()
        let latency: Double = DynamicBackgroundClock.outputLatency
        // Onsets are at least 300 ms apart, so a frame sees each one.
        if latest.ticks != 0 && latest.ticks != (pending.last?.ticks ?? onset.ticks) {
            if pending.count >= 8 {
                pending.removeFirst()
            }
            pending.append(latest)
        }
        while let next: (ticks: UInt64, strength: Float) = pending.first, seconds(since: next.ticks, now: now) >= latency {
            onset = next
            pending.removeFirst()
        }
        guard onset.ticks != 0 else {
            return 0
        }
        let age: Double = seconds(since: onset.ticks, now: now) - latency
        guard age >= 0 else {
            return 0
        }
        let shape: Double = age < 0.02 ? age / 0.02 : exp(-(age - 0.02) / 0.09)
        return Float(shape) * onset.strength
    }

    private func seconds(since ticks: UInt64, now: UInt64) -> Double {
        Double(Int64(bitPattern: now &- ticks)) * DynamicBackgroundClock.secondsPerTick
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
