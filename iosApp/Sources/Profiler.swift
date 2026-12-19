import Darwin
import MachO
import Metal
import os
import QuartzCore
import Shared
import SwiftUI
import UIKit

// The debug performance overlay (Settings > About): frame pacing, CPU, heat, time spent in the
// lyrics' own sections, and a sampling profiler of the main thread. A recording names the system's functions
// on the device; the app's own are named afterwards from the build's symbols, which CI uploads with the IPA.
// The render server's work is in no thread of the app: a sweep records while one effect after another is not
// drawn, and the frames that reach the screen are timed, to see what each costs it. A recording also lists what
// the server is given to draw, and how long the main thread spent in RenderBox's draws of SwiftUI's Metal layers.

enum PerfSection: Int, CaseIterable {
    case layout, scroll, rows, text

    var label: String {
        switch self {
        case .layout: return "layout"
        case .scroll: return "scroll"
        case .rows: return "rows"
        case .text: return "text"
        }
    }
}

enum PerfTrack: Int, CaseIterable {
    /// The main thread's frame pacing, from a display link the profiler alone runs: it is called late for a frame
    /// the thread was busy through.
    case main
    /// The follow scroll's display link.
    case scroll
    /// The render server's frame pacing: when the frames of a pixel the profiler presents on every refresh
    /// reached the screen.
    case glass

    var label: String { String(describing: self) }
}

/// What a sweep draws without, one at a time.
enum PerfEffect: Int, CaseIterable {
    /// The dynamic background's warp: it stays, still.
    case background
    /// Everything under Now Playing.
    case shell
    /// Now Playing's artwork, controls and lyrics: its backdrop stays.
    case player
    /// The whole list of lines.
    case lyrics
    /// The sung row's Core Animation view: SwiftUI draws the row instead, its fill in steps.
    case platform
    /// The blur of the lines that are not sung.
    case blur
    /// The clock read by a line when it is drawn: a timeline is around every line instead, as it was.
    case timeline
    /// The backdrop over a clear view of its own: it is laid out with the player instead, as it was.
    case backdrop
    /// A line blurred as one layer: each of its texts is blurred on its own instead, as it was.
    case group
    /// The sung words' glow.
    case glow
    /// The sung row's fill.
    case fill
    /// Only the lines by the screen built: every line of the song is instead, as it was. Only a captions sweep
    /// draws without it.
    case lines
    /// A break's dots over a clear view: their timeline sets the row's height instead, as it did. Only a dots
    /// sweep draws without it.
    case dots

    var label: String { String(describing: self) }
}

/// What a sweep compares. A window is drawn for a second before it is measured for three.
enum PerfSweep {
    /// All effects drawn, then without each in turn, and all of that twice, so that a passage of the song is not
    /// taken for an effect.
    case effects
    /// The word captions switched off and on again in every window, four times with only the lines by the screen
    /// built and four with every line.
    case captions
    /// A break's dots as they are laid out now and as they were, twice: it takes a break of 17 s.
    case dots
}

/// The overlay's parts, each shown unless it is switched off in the settings.
enum PerfRow: String, CaseIterable {
    case frames
    case graphs
    case cpu
    case gpu
    case sections

    var title: String {
        switch self {
        case .frames: return "Frame pacing"
        case .graphs: return "Graphs"
        case .cpu: return "CPU and heat"
        case .gpu: return "GPU and draws"
        case .sections: return "Sections"
        }
    }
}

/// A metric's last half minute, a value each half second.
struct PerfGraph {
    static let span: Int = 60
    let label: String
    /// The value that fills the graph's height.
    let ceiling: Double
    var values: [Double] = []
    /// 0 for a half second without a slow frame, 1 with a late one, 2 with a dropped one.
    var marks: [Int] = []

    mutating func add(_ value: Double, mark: Int) {
        values.append(value)
        marks.append(mark)
        if values.count > PerfGraph.span {
            values.removeFirst()
            marks.removeFirst()
        }
    }

    /// The values marked `mark`, and nothing in the others' places.
    func marked(_ mark: Int) -> [Double] {
        values.indices.map { (index: Int) -> Double in marks[index] == mark ? values[index] : 0 }
    }
}

/// Counters written on the main thread and read and cleared by the overlay twice a second; free while off.
enum Perf {
    nonisolated(unsafe) static var enabled: Bool = UserDefaults.standard.bool(forKey: PerfMonitor.key)
    nonisolated(unsafe) static var time: [Double] = Array(repeating: 0, count: PerfSection.allCases.count)
    nonisolated(unsafe) static var count: [Int] = Array(repeating: 0, count: PerfSection.allCases.count)
    nonisolated(unsafe) static var last: [Double] = Array(repeating: 0, count: PerfTrack.allCases.count)
    nonisolated(unsafe) static var frames: [Int] = Array(repeating: 0, count: PerfTrack.allCases.count)
    /// Frames later than one 120 Hz frame and a half, and than one 60 Hz frame and a half.
    nonisolated(unsafe) static var late: [Int] = Array(repeating: 0, count: PerfTrack.allCases.count)
    nonisolated(unsafe) static var dropped: [Int] = Array(repeating: 0, count: PerfTrack.allCases.count)
    nonisolated(unsafe) static var worst: [Double] = Array(repeating: 0, count: PerfTrack.allCases.count)
    /// RenderBox's draws on the main thread, by the layer's size (width << 20 | height, in pixels): how many,
    /// the seconds they took and the longest.
    nonisolated(unsafe) static var draws: [Int: (count: Int, time: Double, worst: Double)] = [:]
    /// How long the GPU took to start on the profiler's own frames: how many, the seconds in all and the longest.
    nonisolated(unsafe) static var gpu: (count: Int, time: Double, worst: Double) = (count: 0, time: 0, worst: 0)
    /// All processes' CPU on all cores over the last half second, the app's included, in percent of one core: what
    /// is not the app's is mostly the render server's. Negative where the system does not tell.
    nonisolated(unsafe) static var system: Double = -1
    /// How many of the lyrics' lines are built, and how many there are.
    nonisolated(unsafe) static var lines: (built: Int, all: Int) = (built: 0, all: 0)

    /// Times `-[RBLayer display]`: SwiftUI's Metal-drawn layers (shader effects, mesh gradients, canvases) are
    /// drawn there, inside Core Animation's commit, and that is where a draw waits for a surface to draw into.
    /// False where RenderBox has no such method to time.
    static let timesDraws: Bool = {
        let display: Selector = #selector(CALayer.display)
        guard let type: AnyClass = NSClassFromString("RBLayer"),
              let method: Method = class_getInstanceMethod(type, display),
              let plain: Method = class_getInstanceMethod(CALayer.self, display),
              method_getImplementation(method) != method_getImplementation(plain) else { return false }
        typealias Display = @convention(c) (CALayer, Selector) -> Void
        let original: Display = unsafeBitCast(method_getImplementation(method), to: Display.self)
        let timed: @convention(block) (CALayer) -> Void = { (layer: CALayer) in
            guard Perf.enabled, Thread.isMainThread else {
                original(layer, display)
                return
            }
            let start: CFTimeInterval = CACurrentMediaTime()
            original(layer, display)
            let seconds: Double = CACurrentMediaTime() - start
            let width: CGFloat = layer.bounds.width * layer.contentsScale
            let height: CGFloat = layer.bounds.height * layer.contentsScale
            guard width >= 0, width < 1_000_000, height >= 0, height < 1_000_000 else { return }
            let key: Int = Int(width) << 20 | Int(height)
            let old: (count: Int, time: Double, worst: Double) = Perf.draws[key] ?? (count: 0, time: 0, worst: 0)
            Perf.draws[key] = (count: old.count + 1, time: old.time + seconds, worst: max(old.worst, seconds))
        }
        _ = method_setImplementation(method, imp_implementationWithBlock(unsafeBitCast(timed, to: AnyObject.self)))
        return true
    }()

    /// "2732x2048 px" for a key of `draws`.
    static func size(_ key: Int) -> String {
        "\(key >> 20)x\(key & 0xFFFFF) px"
    }

    @inline(__always)
    static func measure<T>(_ section: PerfSection, _ body: () throws -> T) rethrows -> T {
        guard enabled else { return try body() }
        let start: CFTimeInterval = CACurrentMediaTime()
        defer {
            time[section.rawValue] += CACurrentMediaTime() - start
            count[section.rawValue] += 1
        }
        return try body()
    }

    @inline(__always)
    static func begin() -> CFTimeInterval {
        enabled ? CACurrentMediaTime() : 0
    }

    @inline(__always)
    static func end(_ section: PerfSection, since start: CFTimeInterval) {
        guard enabled, start > 0 else { return }
        time[section.rawValue] += CACurrentMediaTime() - start
        count[section.rawValue] += 1
    }

    @inline(__always)
    static func tick(_ section: PerfSection) {
        guard enabled else { return }
        count[section.rawValue] += 1
    }

    static func frame(_ track: PerfTrack, at time: CFTimeInterval? = nil) {
        guard enabled else { return }
        let index: Int = track.rawValue
        let now: CFTimeInterval = time ?? CACurrentMediaTime()
        let interval: Double = now - last[index]
        // Two lines sung together tick in the same frame.
        guard interval > 0.002 else { return }
        last[index] = now
        // A pause, not a slow frame.
        guard interval < 0.25 else { return }
        frames[index] += 1
        if interval > 1.5 / 120 { late[index] += 1 }
        if interval > 1.5 / 60 { dropped[index] += 1 }
        worst[index] = max(worst[index], interval)
    }

    fileprivate static func reset() {
        for index in time.indices {
            time[index] = 0
            count[index] = 0
        }
        for index in frames.indices {
            frames[index] = 0
            late[index] = 0
            dropped[index] = 0
            worst[index] = 0
        }
        draws.removeAll(keepingCapacity: true)
        gpu = (count: 0, time: 0, worst: 0)
    }
}

/// Totals over a recording, written at the head of its file.
private struct PerfSummary {
    var seconds: Double = 0
    var frames: [Int] = Array(repeating: 0, count: PerfTrack.allCases.count)
    var late: [Int] = Array(repeating: 0, count: PerfTrack.allCases.count)
    var dropped: [Int] = Array(repeating: 0, count: PerfTrack.allCases.count)
    var worst: [Double] = Array(repeating: 0, count: PerfTrack.allCases.count)
    var time: [Double] = Array(repeating: 0, count: PerfSection.allCases.count)
    var count: [Int] = Array(repeating: 0, count: PerfSection.allCases.count)
    var cpu: Double = 0
    var mainCPU: Double = 0
    var system: Double = 0
    var systemSeconds: Double = 0
    var thermal: [String] = []
    var draws: [Int: (count: Int, time: Double, worst: Double)] = [:]
    var gpu: (count: Int, time: Double, worst: Double) = (count: 0, time: 0, worst: 0)

    mutating func add(seconds elapsed: Double, cpu total: Double, main: Double, thermal state: String) {
        seconds += elapsed
        cpu += total * elapsed
        mainCPU += main * elapsed
        if Perf.system >= 0 {
            system += Perf.system * elapsed
            systemSeconds += elapsed
        }
        if thermal.last != state { thermal.append(state) }
        for index in frames.indices {
            frames[index] += Perf.frames[index]
            late[index] += Perf.late[index]
            dropped[index] += Perf.dropped[index]
            worst[index] = max(worst[index], Perf.worst[index])
        }
        for index in time.indices {
            time[index] += Perf.time[index]
            count[index] += Perf.count[index]
        }
        for (size, draw) in Perf.draws {
            let old: (count: Int, time: Double, worst: Double) = draws[size] ?? (count: 0, time: 0, worst: 0)
            draws[size] = (count: old.count + draw.count, time: old.time + draw.time, worst: max(old.worst, draw.worst))
        }
        gpu = (count: gpu.count + Perf.gpu.count, time: gpu.time + Perf.gpu.time, worst: max(gpu.worst, Perf.gpu.worst))
    }

    var text: String {
        let span: Double = max(0.001, seconds)
        var lines: [String] = [String(format: "seconds %.1f", seconds)]
        for track in PerfTrack.allCases {
            let index: Int = track.rawValue
            lines.append(String(format: "frames %@ %.1f fps, late %d, dropped %d, worst %.1f ms, of %d", track.label, Double(frames[index]) / span, late[index], dropped[index], worst[index] * 1000, frames[index]))
        }
        let all: String = systemSeconds > 0 ? String(format: "%.0f%%", system / systemSeconds) : "?"
        lines.append(String(format: "cpu app %.0f%%, main %.0f%%, system %@", cpu / span, mainCPU / span, all))
        lines.append("thermal \(thermal.joined(separator: " > "))")
        for section in PerfSection.allCases {
            let index: Int = section.rawValue
            lines.append(String(format: "section %@ %.2f ms/s, %.1f /s", section.label, time[index] * 1000 / span, Double(count[index]) / span))
        }
        lines.append(String(format: "gpu wait %.2f ms, worst %.1f ms, of %d", gpu.time * 1000 / Double(max(1, gpu.count)), gpu.worst * 1000, gpu.count))
        let drawn: Int = draws.values.reduce(0) { (sum: Int, draw: (count: Int, time: Double, worst: Double)) -> Int in sum + draw.count }
        let spent: Double = draws.values.reduce(0) { (sum: Double, draw: (count: Int, time: Double, worst: Double)) -> Double in sum + draw.time }
        lines.append(String(format: "draws %.1f /s, %.1f ms/s", Double(drawn) / span, spent * 1000 / span))
        // The sizes most time went to: the same few layers are drawn again and again.
        for (size, draw) in draws.sorted(by: { $0.value.time > $1.value.time }).prefix(4) {
            lines.append(String(format: "draw %@ %.1f /s, %.2f ms each, worst %.1f ms", Perf.size(size), Double(draw.count) / span, draw.time * 1000 / Double(draw.count), draw.worst * 1000))
        }
        return lines.joined(separator: "\n")
    }
}

@MainActor
@Observable
final class PerfMonitor {
    static let shared: PerfMonitor = PerfMonitor()
    nonisolated static let key: String = "debugPerformance"
    private nonisolated static let hiddenKey: String = "debugPerformanceHidden"

    var enabled: Bool = UserDefaults.standard.bool(forKey: PerfMonitor.key) {
        didSet {
            UserDefaults.standard.set(enabled, forKey: PerfMonitor.key)
            Perf.enabled = enabled
            if enabled { show() } else { hide() }
        }
    }
    /// The overlay's parts that are switched off.
    var hidden: Set<PerfRow> = Set((UserDefaults.standard.stringArray(forKey: PerfMonitor.hiddenKey) ?? []).compactMap { (name: String) -> PerfRow? in PerfRow(rawValue: name) }) {
        didSet {
            UserDefaults.standard.set(hidden.map { (row: PerfRow) -> String in row.rawValue }, forKey: PerfMonitor.hiddenKey)
        }
    }
    private(set) var lines: [String] = []
    /// Each track's frames a second, then the main thread's CPU in percent.
    // ponytail: scaled to 120 Hz, as the late frames are counted; take the screen's rate if 60 Hz devices matter.
    private(set) var graphs: [PerfGraph] = PerfTrack.allCases.map { (track: PerfTrack) -> PerfGraph in PerfGraph(label: track.label, ceiling: 120) } + [PerfGraph(label: "cpu", ceiling: 100)]
    private(set) var recording: Bool = false
    private(set) var saving: Bool = false
    private(set) var recorded: URL?
    /// The effect a sweep is drawing without; the views that draw it read this.
    private(set) var off: PerfEffect?
    private(set) var sweeping: Bool = false
    /// Where the overlay's box is on screen: its window takes touches there only.
    @ObservationIgnored var overlayFrame: CGRect = CGRect.zero

    @ObservationIgnored private var window: UIWindow?
    @ObservationIgnored private var timer: Timer?
    @ObservationIgnored private var lastUpdate: CFTimeInterval = 0
    @ObservationIgnored private var lastTicks: (busy: Double, all: Double)?
    @ObservationIgnored private var summary: PerfSummary = PerfSummary()
    @ObservationIgnored private var glass: PerfGlass?
    @ObservationIgnored private var beat: PerfBeat?
    /// A sweep's measured windows so far, the window being drawn, and the half seconds it has been.
    @ObservationIgnored private var windows: [PerfSummary] = []
    /// What the render server was given to draw: in each of a sweep's windows, or when a recording stopped.
    @ObservationIgnored private var censuses: [String] = []
    @ObservationIgnored private var sweepWindow: Int = 0
    @ObservationIgnored private var sweepPhase: Int = 0
    /// What the sweep's windows draw without, in turn, and how many times it goes through them.
    @ObservationIgnored private var variants: [PerfEffect?] = []
    @ObservationIgnored private var rounds: Int = 0
    /// A captions sweep, and whether it has switched the word captions and not yet back.
    @ObservationIgnored private var flips: Bool = false
    @ObservationIgnored private var flipped: Bool = false
    /// Taken on the main thread, which the profiler samples.
    @ObservationIgnored private let mainThread: thread_act_t = mach_thread_self()

    /// A window's second before it is measured, and its four seconds, in the overlay's half seconds.
    private static let settle: Int = 2
    private static let period: Int = 8

    /// Shows the overlay at launch when it was left on.
    func attach() {
        if enabled { show() }
    }

    func shows(_ row: PerfRow) -> Bool {
        !hidden.contains(row)
    }

    func display(_ row: PerfRow, _ shown: Bool) {
        if shown {
            hidden.remove(row)
        } else {
            hidden.insert(row)
        }
    }

    /// Records through every window, then stops by itself.
    func sweep(_ kind: PerfSweep) {
        guard !recording, !saving else { return }
        toggleRecording()
        sweeping = true
        flips = kind == PerfSweep.captions
        switch kind {
        case .effects:
            variants = [nil] + PerfEffect.allCases
                .filter { (effect: PerfEffect) -> Bool in effect != PerfEffect.lines && effect != PerfEffect.dots }
                .map { (effect: PerfEffect) -> PerfEffect? in effect }
            rounds = 2
        case .captions:
            variants = [nil, PerfEffect.lines]
            rounds = 4
        case .dots:
            variants = [nil, PerfEffect.dots]
            rounds = 2
        }
    }

    func toggleRecording() {
        if recording {
            recording = false
            saving = true
            if flipped {
                flipCaptions()
            }
            if censuses.isEmpty {
                censuses.append(census("none"))
            }
            let head: [String] = [device, settings] + censuses + [summary.text]
            let header: String = head.joined(separator: "\n") + windows.enumerated().map { (entry: (offset: Int, element: PerfSummary)) -> String in
                "\nwindow \(entry.offset + 1) \(variant(entry.offset)?.label ?? "none"): " + entry.element.text.replacingOccurrences(of: "\n", with: "; ")
            }.joined()
            sweeping = false
            off = nil
            StackSampler.shared.tag = 0
            Task.detached {
                let url: URL? = StackSampler.shared.stop(header: header)
                await MainActor.run {
                    PerfMonitor.shared.recorded = url
                    PerfMonitor.shared.saving = false
                }
            }
        } else if !saving {
            recorded = nil
            summary = PerfSummary()
            windows = []
            censuses = []
            sweepWindow = 0
            sweepPhase = 0
            StackSampler.shared.start(thread: mainThread)
            recording = true
        }
    }

    private func variant(_ window: Int) -> PerfEffect? {
        variants[window % variants.count]
    }

    private func flipCaptions() {
        let key: String = "lyrics.showsRomanization"
        UserDefaults.standard.set(!(UserDefaults.standard.object(forKey: key) as? Bool ?? true), forKey: key)
        flipped.toggle()
    }

    /// What a recording ran on: Low Power Mode, a 60 Hz screen or a smaller window change every number in it.
    private var device: String {
        var system: utsname = utsname()
        uname(&system)
        let model: String = withUnsafeBytes(of: &system.machine) { (raw: UnsafeRawBufferPointer) -> String in
            String(decoding: raw.prefix { (byte: UInt8) -> Bool in byte != 0 }, as: UTF8.self)
        }
        let screen: UIScreen? = window?.windowScene?.screen
        let pixels: CGSize = screen?.nativeBounds.size ?? CGSize.zero
        let points: CGSize = window?.bounds.size ?? CGSize.zero
        return "device \(model), \(ProcessInfo.processInfo.operatingSystemVersionString), low power \(ProcessInfo.processInfo.isLowPowerModeEnabled ? "on" : "off"), "
            + "screen \(screen?.maximumFramesPerSecond ?? 0) Hz \(Int(pixels.width))x\(Int(pixels.height)) px, window \(Int(points.width))x\(Int(points.height)) pt"
    }

    /// The settings that decide which effects are drawn at all.
    private var settings: String {
        let app: AppSettings = AppSettings.shared
        let style: AccompanistStyle = AccompanistStyle.current
        func shown(_ key: String) -> Bool {
            UserDefaults.standard.object(forKey: key) as? Bool ?? true
        }
        // A row with furigana or word captions is drawn unit by unit.
        let parts: [String] = [
            "background \(app.text(TextSetting.playerBackgroundStyle))",
            "accompanist \(app.isOn(BoolSetting.accompanistLyrics) ? "on" : "off")",
            "blur \(style.blur ? "on" : "off") \(style.blurStrength)",
            "additive \(style.additive ? "on" : "off")",
            "font \(style.fontSize)",
            "furigana \(app.isOn(BoolSetting.lyricsFurigana) ? "on" : "off")",
            "romanization \(shown("lyrics.showsRomanization") ? "on" : "off")",
            "translation \(shown("lyrics.showsTranslation") ? "on" : "off")",
            "draws \(Perf.timesDraws ? "timed" : "not timed")",
        ]
        return "settings " + parts.joined(separator: ", ")
    }

    /// What the render server is given to draw in the app's windows, as `name`: how many layers, how many of them
    /// under no hidden or clear layer, how many of the lyrics' lines are built, those that cost it more than a blend
    /// (how many, how many of them on screen, the megapixels they cover there and the largest's pixels) and the
    /// commonest classes. A sweep's windows tell whose each is.
    private func census(_ name: String) -> String {
        let renderBox: AnyClass? = NSClassFromString("RBLayer")
        let backdrop: AnyClass? = NSClassFromString("CABackdropLayer")
        var total: Int = 0
        var drawn: Int = 0
        struct Kind {
            var count: Int = 0
            var shown: Int = 0
            var pixels: Double = 0
            var largest: CGSize = CGSize.zero
        }
        var kinds: [String: Kind] = [:]
        var classes: [String: Int] = [:]
        // A layer without a size of its own, as a group's may be, covers what is in it.
        func extent(_ layer: CALayer, _ root: CALayer) -> CGRect {
            let own: CGRect = layer.convert(layer.bounds, to: root)
            if !own.isEmpty { return own }
            return (layer.sublayers ?? []).reduce(CGRect.null) { (rect: CGRect, sublayer: CALayer) -> CGRect in rect.union(extent(sublayer, root)) }
        }
        func walk(_ layer: CALayer, _ root: CALayer, _ scale: CGFloat, _ parent: Bool) {
            total += 1
            let visible: Bool = parent && !layer.isHidden && layer.opacity > 0
            if visible {
                drawn += 1
                classes[NSStringFromClass(Swift.type(of: layer)), default: 0] += 1
                var found: [String] = (layer.filters ?? []).map { (filter: Any) -> String in "filter " + PerfMonitor.name(of: filter) }
                if let blend: Any = layer.compositingFilter { found.append("blend " + PerfMonitor.name(of: blend)) }
                if layer.mask != nil { found.append("mask") }
                if layer.shadowOpacity > 0 && layer.shadowPath == nil { found.append("shadow") }
                if layer.shouldRasterize { found.append("rasterized") }
                if let renderBox, layer.isKind(of: renderBox) { found.append("RBLayer") }
                if let backdrop, layer.isKind(of: backdrop) { found.append("CABackdropLayer") }
                if !found.isEmpty {
                    let rect: CGRect = extent(layer, root).intersection(root.bounds)
                    let seen: Bool = !rect.isNull && rect.width.isFinite && rect.height.isFinite
                    let size: CGSize = seen ? CGSize(width: rect.width * scale, height: rect.height * scale) : CGSize.zero
                    let pixels: Double = Double(size.width * size.height)
                    for kind in found {
                        var entry: Kind = kinds[kind] ?? Kind()
                        entry.count += 1
                        entry.shown += pixels > 0 ? 1 : 0
                        entry.pixels += pixels
                        if pixels > Double(entry.largest.width * entry.largest.height) {
                            entry.largest = size
                        }
                        kinds[kind] = entry
                    }
                }
            }
            for sublayer in layer.sublayers ?? [] {
                walk(sublayer, root, scale, visible)
            }
        }
        for window in self.window?.windowScene?.windows ?? [] where window !== self.window {
            walk(window.layer, window.layer, window.traitCollection.displayScale, true)
        }
        var parts: [String] = kinds.sorted(by: { $0.value.pixels > $1.value.pixels }).map { (kind: (key: String, value: Kind)) -> String in
            let largest: String = "\(Int(kind.value.largest.width))x\(Int(kind.value.largest.height))"
            return String(format: "%@ %d (%d on screen, %.1f MP, largest %@)", kind.key, kind.value.count, kind.value.shown, kind.value.pixels / 1_000_000, largest)
        }
        // Swift's class names end in what tells them apart.
        let common: [String] = classes.sorted(by: { $0.value > $1.value }).prefix(10).map { (entry: (key: String, value: Int)) -> String in
            "\(entry.key.suffix(40)) \(entry.value)"
        }
        parts.append("classes " + common.joined(separator: ", "))
        return "layers \(name): \(total), drawn \(drawn); lines \(Perf.lines.built) of \(Perf.lines.all) built; " + parts.joined(separator: "; ")
    }

    /// A filter as Core Animation names it: "gaussianBlur", "plusL".
    private static func name(of filter: Any) -> String {
        if let text: String = filter as? String { return text }
        if let object: NSObject = filter as? NSObject, object.responds(to: NSSelectorFromString("type")), let type: String = object.value(forKey: "type") as? String {
            return type
        }
        return String(describing: Swift.type(of: filter))
    }

    /// The half second that just ended was drawn as the sweep's window was.
    private func advanceSweep(seconds: Double, cpu: Double, main: Double, thermal: String) {
        if sweepPhase >= PerfMonitor.settle {
            windows[windows.count - 1].add(seconds: seconds, cpu: cpu, main: main, thermal: thermal)
        }
        sweepPhase += 1
        // Half a second into a window of the first round: its effect is gone, and the walk is over before it is measured.
        if sweepPhase == PerfMonitor.settle - 1, sweepWindow < variants.count {
            censuses.append(census(off?.label ?? "none"))
        }
        // As a window's measure starts, and back a second and a half on: it has both ways, and ends as it began.
        if flips, sweepPhase == PerfMonitor.settle || sweepPhase == PerfMonitor.settle + 3 {
            flipCaptions()
        }
        if sweepPhase == PerfMonitor.settle {
            windows.append(PerfSummary())
            StackSampler.shared.tag = UInt64(sweepWindow + 1)
        } else if sweepPhase == PerfMonitor.period {
            sweepPhase = 0
            sweepWindow += 1
            StackSampler.shared.tag = 0
            if sweepWindow == variants.count * rounds {
                toggleRecording()
            } else {
                off = variant(sweepWindow)
            }
        }
    }

    private func show() {
        guard window == nil else { return }
        let scene: UIWindowScene? = UIApplication.shared.connectedScenes
            .compactMap { (scene: UIScene) -> UIWindowScene? in scene as? UIWindowScene }
            .first { (scene: UIWindowScene) -> Bool in scene.activationState == .foregroundActive }
            ?? UIApplication.shared.connectedScenes.compactMap { (scene: UIScene) -> UIWindowScene? in scene as? UIWindowScene }.first
        guard let scene else { return }
        let window: PerfWindow = PerfWindow(windowScene: scene)
        let controller: UIHostingController<PerfOverlay> = UIHostingController(rootView: PerfOverlay())
        controller.view.backgroundColor = UIColor.clear
        window.rootViewController = controller
        window.windowLevel = UIWindow.Level.alert + 1
        window.backgroundColor = UIColor.clear
        window.isHidden = false
        self.window = window
        glass = PerfGlass(in: window.layer)
        beat = PerfBeat()
        _ = Perf.timesDraws
        Perf.reset()
        lastUpdate = CACurrentMediaTime()
        timer = Timer.scheduledTimer(withTimeInterval: 0.5, repeats: true) { (_: Timer) in
            MainActor.assumeIsolated {
                PerfMonitor.shared.update()
            }
        }
    }

    private func hide() {
        timer?.invalidate()
        timer = nil
        glass?.stop()
        glass = nil
        beat?.stop()
        beat = nil
        window?.isHidden = true
        window = nil
        if recording { toggleRecording() }
    }

    private func update() {
        let now: CFTimeInterval = CACurrentMediaTime()
        let elapsed: Double = max(0.001, now - lastUpdate)
        lastUpdate = now
        let probe: (shown: [CFTimeInterval], waits: [Double])? = glass?.drain()
        for time in probe?.shown ?? [] {
            Perf.frame(PerfTrack.glass, at: time)
        }
        for wait in probe?.waits ?? [] {
            Perf.gpu = (count: Perf.gpu.count + 1, time: Perf.gpu.time + wait, worst: max(Perf.gpu.worst, wait))
        }
        let usage: (total: Double, main: Double) = PerfMonitor.cpu(main: mainThread)
        let ticks: (busy: Double, all: Double)? = PerfMonitor.systemTicks()
        if let ticks, let last: (busy: Double, all: Double) = lastTicks, ticks.all > last.all {
            Perf.system = (ticks.busy - last.busy) / (ticks.all - last.all) * Double(ProcessInfo.processInfo.activeProcessorCount) * 100
        } else {
            Perf.system = -1
        }
        lastTicks = ticks
        let thermal: String = PerfMonitor.label(ProcessInfo.processInfo.thermalState)
        var out: [String] = []
        for track in PerfTrack.allCases {
            let index: Int = track.rawValue
            let rate: Double = Double(Perf.frames[index]) / elapsed
            graphs[index].add(rate, mark: Perf.dropped[index] > 0 ? 2 : (Perf.late[index] > 0 ? 1 : 0))
            if shows(PerfRow.frames) {
                out.append(String(format: "%@ %3.0f fps late %d drop %d worst %.0fms", track.label, rate, Perf.late[index], Perf.dropped[index], Perf.worst[index] * 1000))
            }
        }
        graphs[PerfTrack.allCases.count].add(usage.main, mark: 0)
        if shows(PerfRow.cpu) {
            let system: String = Perf.system < 0 ? "?" : String(format: "%.0f%%", Perf.system)
            out.append(String(format: "cpu %3.0f%% main %3.0f%% system %@ %@", usage.total, usage.main, system, thermal))
        }
        if shows(PerfRow.gpu) {
            out.append(String(format: "gpu wait %.1fms worst %.1fms", Perf.gpu.time * 1000 / Double(max(1, Perf.gpu.count)), Perf.gpu.worst * 1000))
            if let top: (key: Int, value: (count: Int, time: Double, worst: Double)) = Perf.draws.max(by: { $0.value.time < $1.value.time }) {
                out.append(String(format: "draw %@ %.0f /s %.1fms", Perf.size(top.key), Double(top.value.count) / elapsed, top.value.time * 1000 / Double(top.value.count)))
            }
        }
        if shows(PerfRow.sections) {
            out.append(PerfSection.allCases.map { (section: PerfSection) -> String in
                String(format: "%@ %.1fms %.0f", section.label, Perf.time[section.rawValue] * 1000 / elapsed, Double(Perf.count[section.rawValue]) / elapsed)
            }.joined(separator: "  "))
        }
        if recording {
            summary.add(seconds: elapsed, cpu: usage.total, main: usage.main, thermal: thermal)
            out.append("rec \(StackSampler.shared.samples) samples\(StackSampler.shared.full ? " (full)" : "")")
            if sweeping {
                out.append("sweep \(sweepWindow + 1)/\(variants.count * rounds) without \(off?.label ?? "none")")
                advanceSweep(seconds: elapsed, cpu: usage.total, main: usage.main, thermal: thermal)
            }
        }
        Perf.reset()
        lines = out
    }

    private static func label(_ state: ProcessInfo.ThermalState) -> String {
        switch state {
        case .nominal: return "nominal"
        case .fair: return "fair"
        case .serious: return "serious"
        case .critical: return "critical"
        @unknown default: return "unknown"
        }
    }

    /// The app's CPU over all its threads and the main thread's, in percent of one core.
    private static func cpu(main: thread_act_t) -> (total: Double, main: Double) {
        var list: thread_act_array_t?
        var count: mach_msg_type_number_t = 0
        guard task_threads(mach_task_self_, &list, &count) == KERN_SUCCESS, let list else { return (0, 0) }
        var total: Double = 0
        for index in 0..<Int(count) {
            total += usage(of: list[index])
            mach_port_deallocate(mach_task_self_, list[index])
        }
        vm_deallocate(mach_task_self_, vm_address_t(UInt(bitPattern: list)), vm_size_t(Int(count) * MemoryLayout<thread_act_t>.stride))
        return (total, usage(of: main))
    }

    private static let host: mach_port_t = mach_host_self()

    /// The ticks all cores have been busy and have run in all; nil where the system does not tell.
    private static func systemTicks() -> (busy: Double, all: Double)? {
        var load: host_cpu_load_info = host_cpu_load_info()
        var count: mach_msg_type_number_t = mach_msg_type_number_t(MemoryLayout<host_cpu_load_info>.size / MemoryLayout<integer_t>.size)
        let result: kern_return_t = withUnsafeMutablePointer(to: &load) { (pointer: UnsafeMutablePointer<host_cpu_load_info>) -> kern_return_t in
            pointer.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { (raw: UnsafeMutablePointer<integer_t>) -> kern_return_t in
                host_statistics(PerfMonitor.host, host_flavor_t(HOST_CPU_LOAD_INFO), raw, &count)
            }
        }
        guard result == KERN_SUCCESS else { return nil }
        // User, system, idle, nice.
        let busy: Double = Double(load.cpu_ticks.0) + Double(load.cpu_ticks.1) + Double(load.cpu_ticks.3)
        return (busy: busy, all: busy + Double(load.cpu_ticks.2))
    }

    private static func usage(of thread: thread_act_t) -> Double {
        var info: thread_basic_info = thread_basic_info()
        var count: mach_msg_type_number_t = mach_msg_type_number_t(MemoryLayout<thread_basic_info>.size / MemoryLayout<integer_t>.size)
        let result: kern_return_t = withUnsafeMutablePointer(to: &info) { (pointer: UnsafeMutablePointer<thread_basic_info>) -> kern_return_t in
            pointer.withMemoryRebound(to: integer_t.self, capacity: Int(count)) { (raw: UnsafeMutablePointer<integer_t>) -> kern_return_t in
                thread_info(thread, thread_flavor_t(THREAD_BASIC_INFO), raw, &count)
            }
        }
        guard result == KERN_SUCCESS, info.flags & TH_FLAGS_IDLE == 0 else { return 0 }
        return Double(info.cpu_usage) / Double(TH_USAGE_SCALE) * 100
    }
}

/// Lets touches through everywhere but on the overlay's box. SwiftUI takes its touches on the hosting view
/// itself, so the box's frame, not the view hit, decides.
private final class PerfWindow: UIWindow {
    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        guard PerfMonitor.shared.overlayFrame.contains(point) else { return nil }
        return super.hitTest(point, with: event)
    }
}

private struct PerfOverlay: View {
    @State private var monitor: PerfMonitor = PerfMonitor.shared
    @State private var offset: CGSize = CGSize(width: 12, height: 60)
    @GestureState private var drag: CGSize = CGSize.zero

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            ForEach(monitor.lines.indices, id: \.self) { (index: Int) in
                Text(verbatim: monitor.lines[index])
            }
            if monitor.shows(PerfRow.graphs) {
                ForEach(monitor.graphs.indices, id: \.self) { (index: Int) in
                    PerfGraphRow(graph: monitor.graphs[index])
                }
            }
            HStack(spacing: 12) {
                Button {
                    monitor.toggleRecording()
                } label: {
                    Text(verbatim: monitor.recording ? "Stop" : (monitor.saving ? "Saving…" : "Record"))
                        .foregroundStyle(monitor.recording ? Color.red : Color.white)
                }
                .disabled(monitor.saving)
                Button {
                    monitor.sweep(PerfSweep.effects)
                } label: {
                    Text(verbatim: "Sweep")
                }
                .disabled(monitor.recording || monitor.saving)
                Button {
                    monitor.sweep(PerfSweep.captions)
                } label: {
                    Text(verbatim: "Captions")
                }
                .disabled(monitor.recording || monitor.saving)
                Button {
                    monitor.sweep(PerfSweep.dots)
                } label: {
                    Text(verbatim: "Dots")
                }
                .disabled(monitor.recording || monitor.saving)
                if let url = monitor.recorded {
                    ShareLink(item: url) {
                        Text(verbatim: "Share")
                    }
                }
            }
            .font(.system(size: 13, weight: .semibold))
        }
        .font(.system(size: 11, design: .monospaced))
        .foregroundStyle(Color.white)
        .padding(8)
        .background(Color.black.opacity(0.65), in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        // Measured inside the offset, which moves only what is drawn: outside it, the frame stays where layout put
        // the box, and the window let taps on the box's buttons through to the app.
        .onGeometryChange(for: CGRect.self) { (geometry: GeometryProxy) -> CGRect in
            geometry.frame(in: .global)
        } action: { (frame: CGRect) in
            monitor.overlayFrame = frame
        }
        .offset(x: offset.width + drag.width, y: offset.height + drag.height)
        .gesture(
            DragGesture()
                .updating($drag) { (value: DragGesture.Value, state: inout CGSize, _: inout Transaction) in
                    state = value.translation
                }
                .onEnded { (value: DragGesture.Value) in
                    offset.width += value.translation.width
                    offset.height += value.translation.height
                }
        )
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
}

/// A graph's half minute, the newest half second at the right: white without a slow frame, orange with a late
/// one, red with a dropped one.
private struct PerfGraphRow: View {
    let graph: PerfGraph

    var body: some View {
        HStack(spacing: 6) {
            Text(verbatim: graph.label)
                .frame(width: 44, alignment: .leading)
            ZStack {
                PerfBars(values: graph.marked(0), ceiling: graph.ceiling).fill(Color.white.opacity(0.8))
                PerfBars(values: graph.marked(1), ceiling: graph.ceiling).fill(Color.orange)
                PerfBars(values: graph.marked(2), ceiling: graph.ceiling).fill(Color.red)
            }
            .frame(width: CGFloat(PerfGraph.span) * 3, height: 16)
            .background(Color.white.opacity(0.12))
            Text(verbatim: String(format: "%.0f", graph.values.last ?? 0))
        }
    }
}

private struct PerfBars: Shape {
    let values: [Double]
    let ceiling: Double

    func path(in rect: CGRect) -> Path {
        var path: Path = Path()
        let width: CGFloat = rect.width / CGFloat(PerfGraph.span)
        let first: Int = PerfGraph.span - values.count
        for (index, value) in values.enumerated() where value > 0 {
            let height: CGFloat = rect.height * CGFloat(min(1, value / max(1, ceiling)))
            path.addRect(CGRect(x: rect.minX + CGFloat(first + index) * width, y: rect.maxY - height, width: max(1, width - 1), height: height))
        }
        return path
    }
}

/// The main track's display link.
private final class PerfBeat: NSObject {
    private var link: CADisplayLink?

    override init() {
        super.init()
        let link: CADisplayLink = CADisplayLink(target: self, selector: #selector(PerfBeat.step(_:)))
        link.preferredFrameRateRange = CAFrameRateRange(minimum: 80, maximum: 120, preferred: 120)
        link.add(to: RunLoop.main, forMode: RunLoop.Mode.common)
        self.link = link
    }

    func stop() {
        link?.invalidate()
        link = nil
    }

    @objc private func step(_ link: CADisplayLink) {
        Perf.frame(PerfTrack.main)
    }
}

/// A pixel of Metal in the overlay, presented on every refresh from a thread of its own. The system reports when
/// each of its frames was shown: frames further apart than a refresh are frames the render server was late with,
/// whatever the main thread was doing. It also reports when the GPU started on each: drawing a pixel takes the
/// GPU no time, so a frame it starts on late waited behind other work, which is how busy the GPU is.
private final class PerfGlass: NSObject, @unchecked Sendable {
    private let layer: CAMetalLayer = CAMetalLayer()
    private var queue: MTLCommandQueue?
    private var running: Bool = true
    private let shown: OSAllocatedUnfairLock<[CFTimeInterval]> = OSAllocatedUnfairLock(initialState: [])
    private let waits: OSAllocatedUnfairLock<[Double]> = OSAllocatedUnfairLock(initialState: [])

    init(in host: CALayer) {
        super.init()
        guard let device: MTLDevice = MTLCreateSystemDefaultDevice() else { return }
        queue = device.makeCommandQueue()
        layer.device = device
        layer.frame = CGRect(x: 0, y: 0, width: 1, height: 1)
        layer.drawableSize = CGSize(width: 1, height: 1)
        layer.isOpaque = false
        host.addSublayer(layer)
        let thread: Thread = Thread { [self] in
            let link: CADisplayLink = CADisplayLink(target: self, selector: #selector(PerfGlass.step(_:)))
            link.preferredFrameRateRange = CAFrameRateRange(minimum: 120, maximum: 120, preferred: 120)
            link.add(to: RunLoop.current, forMode: RunLoop.Mode.default)
            CFRunLoopRun()
        }
        thread.name = "Metrolist profiler glass"
        thread.start()
    }

    func stop() {
        running = false
        layer.removeFromSuperlayer()
    }

    /// Since the last call: the times frames were shown, on the clock of `CACurrentMediaTime`, and the seconds
    /// from handing each frame to the GPU until it started on it.
    func drain() -> (shown: [CFTimeInterval], waits: [Double]) {
        (shown: PerfGlass.take(shown), waits: PerfGlass.take(waits))
    }

    private static func take(_ values: OSAllocatedUnfairLock<[Double]>) -> [Double] {
        values.withLock { (kept: inout [Double]) -> [Double] in
            let taken: [Double] = kept
            kept.removeAll(keepingCapacity: true)
            return taken
        }
    }

    @objc private func step(_ link: CADisplayLink) {
        guard running else {
            link.invalidate()
            CFRunLoopStop(CFRunLoopGetCurrent())
            return
        }
        guard let queue, let drawable: CAMetalDrawable = layer.nextDrawable(), let buffer: MTLCommandBuffer = queue.makeCommandBuffer() else { return }
        let pass: MTLRenderPassDescriptor = MTLRenderPassDescriptor()
        pass.colorAttachments[0].texture = drawable.texture
        pass.colorAttachments[0].loadAction = MTLLoadAction.clear
        pass.colorAttachments[0].clearColor = MTLClearColor(red: 0, green: 0, blue: 0, alpha: 0)
        pass.colorAttachments[0].storeAction = MTLStoreAction.store
        buffer.makeRenderCommandEncoder(descriptor: pass)?.endEncoding()
        let record: OSAllocatedUnfairLock<[CFTimeInterval]> = shown
        drawable.addPresentedHandler { (frame: MTLDrawable) in
            // Zero for a frame that was never shown.
            let time: CFTimeInterval = frame.presentedTime
            if time > 0 {
                record.withLock { (times: inout [CFTimeInterval]) in times.append(time) }
            }
        }
        let handed: CFTimeInterval = CACurrentMediaTime()
        let delays: OSAllocatedUnfairLock<[Double]> = waits
        buffer.addCompletedHandler { (done: MTLCommandBuffer) in
            // Zero for a frame the GPU never ran.
            let started: CFTimeInterval = done.gpuStartTime
            if started > handed {
                delays.withLock { (kept: inout [Double]) in kept.append(started - handed) }
            }
        }
        buffer.present(drawable)
        buffer.commit()
    }
}

/// Samples the main thread's stack about 1000 times a second: suspends it, reads its registers, walks its
/// frame pointers, resumes it. Nothing is allocated or locked while it is suspended, which could deadlock.
final class StackSampler: @unchecked Sendable {
    static let shared: StackSampler = StackSampler()
    /// The sweep's window the samples are taken in, 0 outside any; kept with each sample.
    var tag: UInt64 = 0

    /// Words of [depth, pc, return addresses...]: 32 MB, a minute or more.
    private let capacity: Int = 4_000_000
    private static let maxDepth: Int = 128
    private var buffer: UnsafeMutablePointer<UInt64>?
    private var used: Int = 0
    private var running: Bool = false
    private var thread: thread_act_t = 0
    private var stackLow: UInt64 = 0
    private var stackHigh: UInt64 = 0
    private var started: CFTimeInterval = 0
    private let finished: DispatchSemaphore = DispatchSemaphore(value: 0)
    private(set) var samples: Int = 0
    private(set) var full: Bool = false

    /// On the thread to sample, whose stack bounds it takes.
    func start(thread: thread_act_t) {
        guard !running else { return }
        let me: pthread_t = pthread_self()
        stackHigh = UInt64(UInt(bitPattern: pthread_get_stackaddr_np(me)))
        stackLow = stackHigh - UInt64(pthread_get_stacksize_np(me))
        self.thread = thread
        buffer = UnsafeMutablePointer<UInt64>.allocate(capacity: capacity)
        used = 0
        samples = 0
        full = false
        tag = 0
        running = true
        started = CACurrentMediaTime()
        let sampler: Thread = Thread { [self] in
            self.run()
        }
        sampler.name = "Metrolist profiler"
        sampler.qualityOfService = QualityOfService.userInteractive
        sampler.start()
    }

    private func run() {
        defer { finished.signal() }
        guard let buffer else { return }
        let target: thread_act_t = thread
        let low: UInt64 = stackLow
        let high: UInt64 = stackHigh
        let words: mach_msg_type_number_t = mach_msg_type_number_t(MemoryLayout<arm_thread_state64_t>.size / MemoryLayout<natural_t>.size)
        var state: arm_thread_state64_t = arm_thread_state64_t()
        while running {
            if used + StackSampler.maxDepth + 2 > capacity {
                full = true
                break
            }
            if thread_suspend(target) == KERN_SUCCESS {
                var count: mach_msg_type_number_t = words
                let result: kern_return_t = withUnsafeMutablePointer(to: &state) { (pointer: UnsafeMutablePointer<arm_thread_state64_t>) -> kern_return_t in
                    pointer.withMemoryRebound(to: natural_t.self, capacity: Int(words)) { (raw: UnsafeMutablePointer<natural_t>) -> kern_return_t in
                        thread_get_state(target, thread_state_flavor_t(ARM_THREAD_STATE64), raw, &count)
                    }
                }
                if result == KERN_SUCCESS {
                    let head: Int = used
                    used += 1
                    var depth: UInt64 = 1
                    buffer[used] = StackSampler.strip(state.__pc)
                    used += 1
                    var fp: UInt64 = state.__fp
                    while depth < UInt64(StackSampler.maxDepth), fp >= low, fp + 16 <= high, fp & 7 == 0 {
                        guard let frame = UnsafePointer<UInt64>(bitPattern: UInt(fp)) else { break }
                        let next: UInt64 = frame[0]
                        let ret: UInt64 = StackSampler.strip(frame[1])
                        if ret == 0 { break }
                        buffer[used] = ret
                        used += 1
                        depth += 1
                        if next <= fp { break }
                        fp = next
                    }
                    buffer[head] = depth | (tag << 32)
                    samples += 1
                }
                thread_resume(target)
            }
            usleep(1000)
        }
    }

    /// Return addresses saved by arm64e code carry a pointer signature in their top bits.
    @inline(__always)
    private static func strip(_ address: UInt64) -> UInt64 {
        address & 0x0000_007F_FFFF_FFFF
    }

    /// Stops sampling and writes the recording: its totals, the images its addresses fall in, the stacks with how
    /// often each was seen, leaf first, and what the device could name of each address. A sweep's stacks are
    /// listed by window, as `stacks 3`; those taken while a window settled, or outside a sweep, as `stacks`.
    func stop(header: String) -> URL? {
        guard running else { return nil }
        running = false
        finished.wait()
        guard let buffer else { return nil }
        defer {
            buffer.deallocate()
            self.buffer = nil
        }
        let seconds: Double = CACurrentMediaTime() - started
        var stacks: [UInt64: [[UInt64]: Int]] = [:]
        var addresses: Set<UInt64> = []
        var index: Int = 0
        let end: Int = used
        while index < end {
            let depth: Int = Int(buffer[index] & 0xFFFF_FFFF)
            let stack: [UInt64] = Array(UnsafeBufferPointer(start: buffer + index + 1, count: depth))
            stacks[buffer[index] >> 32, default: [:]][stack, default: 0] += 1
            addresses.formUnion(stack)
            index += depth + 1
        }
        var images: [UInt: (slide: Int, name: String, uuid: String)] = [:]
        for image in 0..<_dyld_image_count() {
            guard let header = _dyld_get_image_header(image) else { continue }
            images[UInt(bitPattern: header)] = (_dyld_get_image_vmaddr_slide(image), String(cString: _dyld_get_image_name(image)), StackSampler.uuid(of: header))
        }
        var referenced: Set<UInt> = []
        var symbols: [String] = []
        // The system's functions whose names it keeps out of the process: their lines and their unslid starts.
        var stripped: [(line: Int, start: UInt64)] = []
        for address in addresses.sorted() {
            var info: Dl_info = Dl_info()
            guard dladdr(UnsafeRawPointer(bitPattern: UInt(address)), &info) != 0 else {
                symbols.append(String(format: "%llx ? ? ?", address))
                continue
            }
            let base: UInt = UInt(bitPattern: info.dli_fbase)
            referenced.insert(base)
            let slide: Int = images[base]?.slide ?? 0
            let image: String = info.dli_fname.map { (name: UnsafePointer<CChar>) -> String in (String(cString: name) as NSString).lastPathComponent } ?? "?"
            let symbol: String = info.dli_sname.map { (name: UnsafePointer<CChar>) -> String in String(cString: name) } ?? "?"
            if symbol == "<redacted>", let found = info.dli_saddr {
                stripped.append((symbols.count, UInt64(UInt(bitPattern: found)) &- UInt64(bitPattern: Int64(slide))))
            }
            symbols.append(String(format: "%llx %llx %@ %@", address, UInt64(bitPattern: Int64(bitPattern: address) &- Int64(slide)), image, symbol))
        }
        let names: [UInt64: String] = StackSampler.systemNames(Set(stripped.map { (entry: (line: Int, start: UInt64)) -> UInt64 in entry.start }))
        for entry in stripped {
            if let name: String = names[entry.start] {
                symbols[entry.line] = symbols[entry.line].replacingOccurrences(of: "<redacted>", with: name)
            }
        }
        let info: [String: Any] = Bundle.main.infoDictionary ?? [:]
        var out: [String] = [
            "# Metrolist profile 1",
            "commit \((info["MetrolistCommit"] as? String) ?? "?")",
            String(format: "sampled %.1f s, %d samples, %.0f /s%@", seconds, samples, Double(samples) / max(0.001, seconds), full ? ", buffer full" : ""),
            header,
        ]
        out.append("system names \(names.count) of \(stripped.count)")
        for path in StackSampler.symbolFiles {
            let magic: Data? = try? FileHandle(forReadingAtPath: path)?.read(upToCount: 15)
            let found: String = magic.map { (data: Data) -> String in String(decoding: data, as: UTF8.self) } ?? "unreadable"
            out.append("system names \(path): \(found)")
        }
        out.append("images")
        for base in referenced.sorted() {
            guard let image = images[base] else { continue }
            out.append(String(format: "%lx %lx %@ %@", base, image.slide, image.uuid, image.name))
        }
        for window in stacks.keys.sorted() {
            out.append(window == 0 ? "stacks" : "stacks \(window)")
            for (stack, count) in (stacks[window] ?? [:]).sorted(by: { $0.value > $1.value }) {
                out.append("\(count) " + stack.map { String($0, radix: 16) }.joined(separator: " "))
            }
        }
        out.append("symbols")
        out.append(contentsOf: symbols)
        let formatter: DateFormatter = DateFormatter()
        formatter.dateFormat = "yyyyMMdd-HHmmss"
        let url: URL = FileManager.default.temporaryDirectory.appendingPathComponent("metrolist-profile-\(formatter.string(from: Date())).txt")
        do {
            try out.joined(separator: "\n").write(to: url, atomically: true, encoding: .utf8)
            return url
        } catch {
            return nil
        }
    }

    /// Where the system keeps the names of the functions it strips from its shared cache.
    private static let symbolFiles: [String] = ["/System/Library/Caches/com.apple.dyld", "/private/preboot/Cryptexes/OS/System/Library/Caches/com.apple.dyld"]
        .map { (directory: String) -> String in directory + "/dyld_shared_cache_arm64e.symbols" }

    /// The names of the stripped functions that start at these unslid addresses. Empty when the system's file
    /// cannot be read from the app.
    private static func systemNames(_ starts: Set<UInt64>) -> [UInt64: String] {
        var names: [UInt64: String] = [:]
        for path in symbolFiles where names.isEmpty && !starts.isEmpty {
            guard let file: Data = try? Data(contentsOf: URL(fileURLWithPath: path), options: Data.ReadingOptions.alwaysMapped) else { continue }
            file.withUnsafeBytes { (raw: UnsafeRawBufferPointer) in
                let size: UInt64 = UInt64(raw.count)
                func read(_ offset: UInt64, bytes: UInt64) -> UInt64? {
                    guard offset < size, size - offset >= bytes else { return nil }
                    return bytes == 4 ? UInt64(raw.loadUnaligned(fromByteOffset: Int(offset), as: UInt32.self)) : raw.loadUnaligned(fromByteOffset: Int(offset), as: UInt64.self)
                }
                // dyld_cache_header.localSymbolsOffset, then dyld_cache_local_symbols_info: where its nlist_64s
                // are, how many, and where their strings are, all from there.
                guard let chunk: UInt64 = read(72, bytes: 8), chunk < size,
                      let nlists: UInt64 = read(chunk, bytes: 4), let count: UInt64 = read(chunk + 4, bytes: 4),
                      let strings: UInt64 = read(chunk + 8, bytes: 4), chunk + nlists + count * 16 <= size else { return }
                for symbol in 0..<count {
                    // nlist_64: its name's offset in the strings, then its address.
                    let nlist: UInt64 = chunk + nlists + symbol * 16
                    guard let address: UInt64 = read(nlist + 8, bytes: 8), starts.contains(address),
                          let name: UInt64 = read(nlist, bytes: 4), chunk + strings + name < size else { continue }
                    let text: String = String(decoding: raw[Int(chunk + strings + name)...].prefix { (byte: UInt8) -> Bool in byte != 0 }, as: UTF8.self)
                    // As `dladdr` names them: without the linker's underscore.
                    names[address] = text.hasPrefix("_") ? String(text.dropFirst()) : text
                }
            }
        }
        return names
    }

    private static func uuid(of header: UnsafePointer<mach_header>) -> String {
        var command: UnsafeRawPointer = UnsafeRawPointer(header).advanced(by: MemoryLayout<mach_header_64>.size)
        for _ in 0..<header.pointee.ncmds {
            let load: load_command = command.load(as: load_command.self)
            if load.cmd == UInt32(LC_UUID) {
                return UUID(uuid: command.load(as: uuid_command.self).uuid).uuidString
            }
            command = command.advanced(by: Int(load.cmdsize))
        }
        return "?"
    }
}
