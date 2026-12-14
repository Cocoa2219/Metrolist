import Darwin
import MachO
import QuartzCore
import SwiftUI
import UIKit

// The debug performance overlay (Settings > About): the lyrics' frame pacing, CPU, heat, time spent in the
// lyrics' own sections, and a sampling profiler of the main thread. A recording names the system's functions
// on the device; the app's own are named afterwards from the build's symbols, which CI uploads with the IPA.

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
    /// The main thread's frame pacing while a line is sung, from a display link the profiler alone runs.
    case lyrics
    /// The follow scroll's display link.
    case scroll

    var label: String { self == .lyrics ? "lyrics" : "scroll" }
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

    static func frame(_ track: PerfTrack) {
        guard enabled else { return }
        let index: Int = track.rawValue
        let now: CFTimeInterval = CACurrentMediaTime()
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
    var thermal: [String] = []

    mutating func add(seconds elapsed: Double, cpu total: Double, main: Double, thermal state: String) {
        seconds += elapsed
        cpu += total * elapsed
        mainCPU += main * elapsed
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
    }

    var text: String {
        let span: Double = max(0.001, seconds)
        var lines: [String] = [String(format: "seconds %.1f", seconds)]
        for track in PerfTrack.allCases {
            let index: Int = track.rawValue
            lines.append(String(format: "frames %@ %.1f fps, late %d, dropped %d, worst %.1f ms, of %d", track.label, Double(frames[index]) / span, late[index], dropped[index], worst[index] * 1000, frames[index]))
        }
        lines.append(String(format: "cpu app %.0f%%, main %.0f%%", cpu / span, mainCPU / span))
        lines.append("thermal \(thermal.joined(separator: " > "))")
        for section in PerfSection.allCases {
            let index: Int = section.rawValue
            lines.append(String(format: "section %@ %.2f ms/s, %.1f /s", section.label, time[index] * 1000 / span, Double(count[index]) / span))
        }
        return lines.joined(separator: "\n")
    }
}

@MainActor
@Observable
final class PerfMonitor {
    static let shared: PerfMonitor = PerfMonitor()
    nonisolated static let key: String = "debugPerformance"

    var enabled: Bool = UserDefaults.standard.bool(forKey: PerfMonitor.key) {
        didSet {
            UserDefaults.standard.set(enabled, forKey: PerfMonitor.key)
            Perf.enabled = enabled
            if enabled { show() } else { hide() }
        }
    }
    private(set) var lines: [String] = []
    private(set) var recording: Bool = false
    private(set) var saving: Bool = false
    private(set) var recorded: URL?
    /// Where the overlay's box is on screen: its window takes touches there only.
    @ObservationIgnored var overlayFrame: CGRect = CGRect.zero

    @ObservationIgnored private var window: UIWindow?
    @ObservationIgnored private var timer: Timer?
    @ObservationIgnored private var lastUpdate: CFTimeInterval = 0
    @ObservationIgnored private var summary: PerfSummary = PerfSummary()
    /// Taken on the main thread, which the profiler samples.
    @ObservationIgnored private let mainThread: thread_act_t = mach_thread_self()

    /// Shows the overlay at launch when it was left on.
    func attach() {
        if enabled { show() }
    }

    func toggleRecording() {
        if recording {
            recording = false
            saving = true
            let header: String = summary.text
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
            StackSampler.shared.start(thread: mainThread)
            recording = true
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
        window?.isHidden = true
        window = nil
        if recording { toggleRecording() }
    }

    private func update() {
        let now: CFTimeInterval = CACurrentMediaTime()
        let elapsed: Double = max(0.001, now - lastUpdate)
        lastUpdate = now
        let usage: (total: Double, main: Double) = PerfMonitor.cpu(main: mainThread)
        let thermal: String = PerfMonitor.label(ProcessInfo.processInfo.thermalState)
        var out: [String] = []
        for track in PerfTrack.allCases {
            let index: Int = track.rawValue
            out.append(String(format: "%@ %3.0f fps late %d drop %d worst %.0fms", track.label, Double(Perf.frames[index]) / elapsed, Perf.late[index], Perf.dropped[index], Perf.worst[index] * 1000))
        }
        out.append(String(format: "cpu %3.0f%% main %3.0f%% %@", usage.total, usage.main, thermal))
        out.append(PerfSection.allCases.map { (section: PerfSection) -> String in
            String(format: "%@ %.1fms %.0f", section.label, Perf.time[section.rawValue] * 1000 / elapsed, Double(Perf.count[section.rawValue]) / elapsed)
        }.joined(separator: "  "))
        if recording {
            summary.add(seconds: elapsed, cpu: usage.total, main: usage.main, thermal: thermal)
            out.append("rec \(StackSampler.shared.samples) samples\(StackSampler.shared.full ? " (full)" : "")")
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
            HStack(spacing: 12) {
                Button {
                    monitor.toggleRecording()
                } label: {
                    Text(verbatim: monitor.recording ? "Stop" : (monitor.saving ? "Saving…" : "Record"))
                        .foregroundStyle(monitor.recording ? Color.red : Color.white)
                }
                .disabled(monitor.saving)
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

/// Samples the main thread's stack about 1000 times a second: suspends it, reads its registers, walks its
/// frame pointers, resumes it. Nothing is allocated or locked while it is suspended, which could deadlock.
final class StackSampler: @unchecked Sendable {
    static let shared: StackSampler = StackSampler()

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
                    buffer[head] = depth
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
    /// often each was seen, leaf first, and what the device could name of each address.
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
        var stacks: [[UInt64]: Int] = [:]
        var index: Int = 0
        let end: Int = used
        while index < end {
            let depth: Int = Int(buffer[index])
            let stack: [UInt64] = Array(UnsafeBufferPointer(start: buffer + index + 1, count: depth))
            stacks[stack, default: 0] += 1
            index += depth + 1
        }
        var images: [UInt: (slide: Int, name: String, uuid: String)] = [:]
        for image in 0..<_dyld_image_count() {
            guard let header = _dyld_get_image_header(image) else { continue }
            images[UInt(bitPattern: header)] = (_dyld_get_image_vmaddr_slide(image), String(cString: _dyld_get_image_name(image)), StackSampler.uuid(of: header))
        }
        var referenced: Set<UInt> = []
        var symbols: [String] = []
        for address in Set(stacks.keys.flatMap { $0 }).sorted() {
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
            symbols.append(String(format: "%llx %llx %@ %@", address, UInt64(bitPattern: Int64(bitPattern: address) &- Int64(slide)), image, symbol))
        }
        let info: [String: Any] = Bundle.main.infoDictionary ?? [:]
        var out: [String] = [
            "# Metrolist profile 1",
            "commit \((info["MetrolistCommit"] as? String) ?? "?")",
            String(format: "sampled %.1f s, %d samples, %.0f /s%@", seconds, samples, Double(samples) / max(0.001, seconds), full ? ", buffer full" : ""),
            header,
            "images",
        ]
        for base in referenced.sorted() {
            guard let image = images[base] else { continue }
            out.append(String(format: "%lx %lx %@ %@", base, image.slide, image.uuid, image.name))
        }
        out.append("stacks")
        for (stack, count) in stacks.sorted(by: { $0.value > $1.value }) {
            out.append("\(count) " + stack.map { String($0, radix: 16) }.joined(separator: " "))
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
