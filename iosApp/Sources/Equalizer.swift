import AVFoundation
import MediaToolbox
import Shared
import SwiftUI
import Synchronization
import UniformTypeIdentifiers

// MARK: - Audio processing

// The filters of the shared equalizer (Android's BiquadFilter and CustomEqualizerAudioProcessor), run
// in an audio processing tap that the shared player puts on its items while a profile is applied or
// the Now Playing background reacts to the beat, which the same tap detects after the filters.
// The tap's callbacks run on the audio render thread: they must not allocate, lock, or touch Swift
// or Kotlin objects, so everything they use is plain memory behind pointers.

/// ParametricEQ.MAX_BANDS.
private let equalizerMaxBands: Int = 20

/// The address of the applied profile, 0 for none: the band count, the preamp as a linear gain, then
/// each band's kind, frequency, gain in dB and Q. Written on the main thread, read by the taps.
private let equalizerProfile: Atomic<Int> = Atomic<Int>(0)

/// Samples per step of the beat analysis, about 12 ms at 44.1 kHz.
private let beatHop: Int = 512
/// How far a step's energy must rise over the running average to count as an onset.
private let beatThreshold: Float = 1.45
/// Below this energy nothing counts, so that silence never triggers.
private let beatFloor: Float = 1e-6
/// Host time of the last background frame that wants the pulse; the taps analyse only while it is recent.
private let beatHeartbeat: Atomic<UInt64> = Atomic<UInt64>(0)
/// Host time at which the last onset sounds, and its strength as Float bits. Written by the taps, read per frame.
private let beatOnsetTime: Atomic<UInt64> = Atomic<UInt64>(0)
private let beatOnsetStrength: Atomic<UInt32> = Atomic<UInt32>(0)

/// Low-frequency onset detection on the tap's output; plain values only, as the rest of the tap state.
private struct BeatTapState {
    /// False for audio that is not 32-bit float; it is then not analysed.
    var isSupported: Bool = false
    var isInterleaved: Bool = false
    var channels: Int = 0
    var lowPassCoefficient: Float = 0
    var averageCoefficient: Float = 0
    var refractoryFrames: Int = 0
    /// How long after the last background frame the analysis goes on, in host ticks.
    var heartbeatTicks: UInt64 = 0
    var ticksPerFrame: Double = 0
    /// Steps skipped after a start, so that the running average settles before anything counts.
    var warmUpReset: Int = 0
    var warmUp: Int = 0
    var lowPass: Float = 0
    var hopSum: Float = 0
    var hopCount: Int = 0
    var average: Float = 0
    var previous: Float = 0
    var sinceOnset: Int = 0
}

private struct EqualizerTapState {
    var sampleRate: Double = 0
    /// False for audio that is not one or two channels of non-interleaved 32-bit float; it is passed on untouched.
    var isSupported: Bool = false
    /// The profile address the coefficients were made from.
    var applied: Int = 0
    var bandCount: Int = 0
    var gain: Float = 1
    /// b0, b1, b2, a1, a2 for each band, normalized by a0.
    let coefficients: UnsafeMutablePointer<Double>
    /// Two delay values for each band and channel.
    let delays: UnsafeMutablePointer<Double>
    var beat: BeatTapState = BeatTapState()
    /// Takes the vocals off; nil unless singing along was on when the tap was prepared.
    var sing: SingTap?
}

private func equalizerTapState(_ tap: MTAudioProcessingTap) -> UnsafeMutablePointer<EqualizerTapState>? {
    let storage: UnsafeMutableRawPointer? = MTAudioProcessingTapGetStorage(tap)
    return storage?.assumingMemoryBound(to: EqualizerTapState.self)
}

private let equalizerTapInit: MTAudioProcessingTapInitCallback = { _, _, storageOut in
    let state: UnsafeMutablePointer<EqualizerTapState> = UnsafeMutablePointer<EqualizerTapState>.allocate(capacity: 1)
    let coefficients: UnsafeMutablePointer<Double> = UnsafeMutablePointer<Double>.allocate(capacity: equalizerMaxBands * 5)
    let delays: UnsafeMutablePointer<Double> = UnsafeMutablePointer<Double>.allocate(capacity: equalizerMaxBands * 4)
    coefficients.initialize(repeating: 0, count: equalizerMaxBands * 5)
    delays.initialize(repeating: 0, count: equalizerMaxBands * 4)
    state.initialize(to: EqualizerTapState(coefficients: coefficients, delays: delays))
    storageOut.pointee = UnsafeMutableRawPointer(state)
}

private let equalizerTapFinalize: MTAudioProcessingTapFinalizeCallback = { tap in
    guard let state: UnsafeMutablePointer<EqualizerTapState> = equalizerTapState(tap) else {
        return
    }
    state.pointee.sing?.free()
    state.pointee.coefficients.deallocate()
    state.pointee.delays.deallocate()
    state.deinitialize(count: 1)
    state.deallocate()
}

private let equalizerTapPrepare: MTAudioProcessingTapPrepareCallback = { tap, maxFrames, format in
    guard let state: UnsafeMutablePointer<EqualizerTapState> = equalizerTapState(tap) else {
        return
    }
    let description: AudioStreamBasicDescription = format.pointee
    let wanted: AudioFormatFlags = kAudioFormatFlagIsFloat | kAudioFormatFlagIsNonInterleaved
    state.pointee.sampleRate = description.mSampleRate
    state.pointee.isSupported = description.mFormatID == kAudioFormatLinearPCM
        && description.mFormatFlags & wanted == wanted
        && description.mBitsPerChannel == 32
        && description.mChannelsPerFrame <= 2
        && description.mSampleRate > 0
    // The coefficients depend on the sample rate, so they are made again on the next buffer.
    state.pointee.applied = 0
    state.pointee.bandCount = 0

    // Not on the render thread, so the timebase and exp are fine here and nowhere in process.
    var timebase: mach_timebase_info_data_t = mach_timebase_info_data_t()
    mach_timebase_info(&timebase)
    let ticksPerSecond: Double = timebase.numer > 0 ? 1e9 * Double(timebase.denom) / Double(timebase.numer) : 0
    let rate: Double = description.mSampleRate
    var beat: BeatTapState = BeatTapState()
    beat.isSupported = description.mFormatID == kAudioFormatLinearPCM
        && description.mFormatFlags & kAudioFormatFlagIsFloat != 0
        && description.mBitsPerChannel == 32
        && description.mChannelsPerFrame >= 1
        && rate > 0
        && ticksPerSecond > 0
    if beat.isSupported {
        beat.isInterleaved = description.mFormatFlags & kAudioFormatFlagIsNonInterleaved == 0
        beat.channels = Int(description.mChannelsPerFrame)
        // A one-pole low-pass at about 150 Hz, and a running average over about a second.
        beat.lowPassCoefficient = Float(1 - exp(-2 * Double.pi * 150 / rate))
        beat.averageCoefficient = Float(1 - exp(-Double(beatHop) / rate))
        // At most one onset per 300 ms: 200 BPM, and a flash rate safe for photosensitivity.
        beat.refractoryFrames = Int(rate * 0.3)
        beat.heartbeatTicks = UInt64(0.5 * ticksPerSecond)
        beat.ticksPerFrame = ticksPerSecond / rate
        beat.warmUpReset = Int(rate * 0.5) / beatHop
        beat.warmUp = beat.warmUpReset
    }
    state.pointee.beat = beat
    state.pointee.sing?.free()
    state.pointee.sing = state.pointee.isSupported
        ? SingTap(sampleRate: rate, channels: Int(description.mChannelsPerFrame), maxFrames: Int(maxFrames))
        : nil
}

private let equalizerTapUnprepare: MTAudioProcessingTapUnprepareCallback = { tap in
    guard let state: UnsafeMutablePointer<EqualizerTapState> = equalizerTapState(tap) else {
        return
    }
    state.pointee.sing?.free()
    state.pointee.sing = nil
}

private let equalizerTapProcess: MTAudioProcessingTapProcessCallback = { tap, frames, _, buffers, framesOut, flagsOut in
    let status: OSStatus = MTAudioProcessingTapGetSourceAudio(tap, frames, buffers, flagsOut, nil, framesOut)
    guard status == noErr else {
        framesOut.pointee = 0
        return
    }
    guard let state: UnsafeMutablePointer<EqualizerTapState> = equalizerTapState(tap) else {
        return
    }
    let frameCount: Int = Int(framesOut.pointee)
    // Before the filters, which are for what is heard.
    let starts: Bool = flagsOut.pointee & kMTAudioProcessingTapFlag_StartOfStream != 0
    state.pointee.sing?.apply(buffers, frameCount, starts: starts, id: Int(bitPattern: state))
    if state.pointee.isSupported {
        equalizerApply(state, buffers, frameCount)
    }
    beatAnalyse(state, buffers, frameCount)
}

/// Filters the buffers with the applied profile, making its coefficients first if it has changed.
private func equalizerApply(_ state: UnsafeMutablePointer<EqualizerTapState>, _ buffers: UnsafeMutablePointer<AudioBufferList>, _ frameCount: Int) {
    let address: Int = equalizerProfile.load(ordering: .acquiring)
    if address != state.pointee.applied {
        equalizerConfigure(state, address)
    }
    // As on Android, a profile with no usable band changes nothing, not even by its preamp.
    let bandCount: Int = state.pointee.bandCount
    guard bandCount > 0 else {
        return
    }
    let gain: Float = state.pointee.gain
    let channels: UnsafeMutableAudioBufferListPointer = UnsafeMutableAudioBufferListPointer(buffers)
    for channel in 0..<min(channels.count, 2) {
        guard let data: UnsafeMutableRawPointer = channels[channel].mData else {
            continue
        }
        let samples: UnsafeMutablePointer<Float> = data.assumingMemoryBound(to: Float.self)
        let count: Int = min(frameCount, Int(channels[channel].mDataByteSize) / MemoryLayout<Float>.size)
        for band in 0..<bandCount {
            let coefficients: UnsafeMutablePointer<Double> = state.pointee.coefficients + band * 5
            let delays: UnsafeMutablePointer<Double> = state.pointee.delays + (band * 2 + channel) * 2
            let b0: Double = coefficients[0]
            let b1: Double = coefficients[1]
            let b2: Double = coefficients[2]
            let a1: Double = coefficients[3]
            let a2: Double = coefficients[4]
            var z1: Double = delays[0]
            var z2: Double = delays[1]
            // Transposed direct form II: the same transfer function as Android's direct form I.
            for index in 0..<count {
                let input: Double = Double(samples[index])
                let output: Double = b0 * input + z1
                z1 = b1 * input - a1 * output + z2
                z2 = b2 * input - a2 * output
                samples[index] = Float(output)
            }
            delays[0] = z1
            delays[1] = z2
        }
        for index in 0..<count {
            samples[index] *= gain
        }
    }
}

/// Finds bass onsets in what the tap passes on, without changing it, and publishes them for the
/// background. Runs on the render thread: arithmetic and atomics only.
private func beatAnalyse(_ state: UnsafeMutablePointer<EqualizerTapState>, _ buffers: UnsafeMutablePointer<AudioBufferList>, _ frameCount: Int) {
    var beat: BeatTapState = state.pointee.beat
    guard beat.isSupported else {
        return
    }
    // The heartbeat is read first so that it is never later than now.
    let heartbeat: UInt64 = beatHeartbeat.load(ordering: .relaxed)
    let now: UInt64 = mach_absolute_time()
    guard now &- heartbeat < beat.heartbeatTicks else {
        // Unseen: start again from silence, so that a stale average cannot fire when the background comes back.
        if beat.average != 0 || beat.hopCount != 0 || beat.warmUp != beat.warmUpReset {
            beat.lowPass = 0
            beat.hopSum = 0
            beat.hopCount = 0
            beat.average = 0
            beat.previous = 0
            beat.warmUp = beat.warmUpReset
            state.pointee.beat = beat
        }
        return
    }
    let list: UnsafeMutableAudioBufferListPointer = UnsafeMutableAudioBufferListPointer(buffers)
    guard list.count > 0, let first: UnsafeMutableRawPointer = list[0].mData else {
        return
    }
    let stride: Int = beat.isInterleaved ? beat.channels : 1
    let left: UnsafeMutablePointer<Float> = first.assumingMemoryBound(to: Float.self)
    // Mono is mixed with itself, so that the two channels need no branch per sample.
    var right: UnsafeMutablePointer<Float> = left
    if beat.isInterleaved {
        if beat.channels > 1 {
            right = left + 1
        }
    } else if list.count > 1, let second: UnsafeMutableRawPointer = list[1].mData, list[1].mDataByteSize >= list[0].mDataByteSize {
        right = second.assumingMemoryBound(to: Float.self)
    }
    let available: Int = Int(list[0].mDataByteSize) / (MemoryLayout<Float>.size * stride)
    let count: Int = min(frameCount, available)
    let hop: Int = beatHop
    for frame in 0..<count {
        let sample: Float = (left[frame * stride] + right[frame * stride]) * 0.5
        beat.lowPass += beat.lowPassCoefficient * (sample - beat.lowPass)
        beat.hopSum += beat.lowPass * beat.lowPass
        beat.hopCount += 1
        guard beat.hopCount == hop else {
            continue
        }
        let energy: Float = beat.hopSum / Float(hop)
        beat.hopSum = 0
        beat.hopCount = 0
        beat.sinceOnset += hop
        if beat.warmUp > 0 {
            beat.warmUp -= 1
            // A plain mean while warming up: the running average, starting from 0, would still be far
            // below the level when detection starts and let every rise count.
            beat.average += (energy - beat.average) / Float(beat.warmUpReset - beat.warmUp)
        } else {
            if energy > beatFloor && energy > beat.previous && energy > beat.average * beatThreshold
                && beat.sinceOnset >= beat.refractoryFrames {
                beat.sinceOnset = 0
                let ratio: Float = energy / max(beat.average, beatFloor)
                let strength: Float = min(max((ratio - beatThreshold) / 2 + 0.4, 0.4), 1)
                // This frame sounds about frame / rate after the buffer's; the background adds the output latency.
                let at: UInt64 = now &+ UInt64(Double(frame) * beat.ticksPerFrame)
                beatOnsetStrength.store(strength.bitPattern, ordering: .relaxed)
                beatOnsetTime.store(at, ordering: .releasing)
            }
            beat.average += beat.averageCoefficient * (energy - beat.average)
        }
        beat.previous = energy
    }
    state.pointee.beat = beat
}

/// Makes the tap's coefficients from the profile at `address` for the tap's sample rate. Runs on the
/// render thread when the profile has changed: arithmetic only.
private func equalizerConfigure(_ state: UnsafeMutablePointer<EqualizerTapState>, _ address: Int) {
    state.pointee.applied = address
    state.pointee.bandCount = 0
    guard let profile: UnsafeMutablePointer<Double> = UnsafeMutablePointer<Double>(bitPattern: address) else {
        return
    }
    let sampleRate: Double = state.pointee.sampleRate
    var count: Int = 0
    for index in 0..<min(Int(profile[0]), equalizerMaxBands) {
        let band: UnsafeMutablePointer<Double> = profile + 2 + index * 4
        let kind: Double = band[0]
        let frequency: Double = band[1]
        let gain: Double = band[2]
        let q: Double = band[3]
        if frequency >= sampleRate / 2 {
            continue
        }
        // Robert Bristow-Johnson's Audio EQ Cookbook, as in the shared BiquadFilter.
        let omega: Double = 2 * Double.pi * frequency / sampleRate
        let sine: Double = sin(omega)
        let cosine: Double = cos(omega)
        let b0: Double
        let b1: Double
        let b2: Double
        let a0: Double
        let a1: Double
        let a2: Double
        if kind == 0 {
            let amplitude: Double = pow(10, gain / 40)
            let alpha: Double = sine / (2 * q)
            b0 = 1 + alpha * amplitude
            b1 = -2 * cosine
            b2 = 1 - alpha * amplitude
            a0 = 1 + alpha / amplitude
            a1 = -2 * cosine
            a2 = 1 - alpha / amplitude
        } else {
            // A shelf with slope 1; the low shelf and the high shelf differ only in these signs.
            let sign: Double = kind == 1 ? 1 : -1
            let amplitude: Double = sqrt(pow(10, gain / 20))
            let alpha: Double = sine / 2 * sqrt(2)
            let slope: Double = 2 * sqrt(amplitude) * alpha
            let plus: Double = amplitude + 1
            let minus: Double = amplitude - 1
            b0 = amplitude * (plus - sign * minus * cosine + slope)
            b1 = 2 * sign * amplitude * (minus - sign * plus * cosine)
            b2 = amplitude * (plus - sign * minus * cosine - slope)
            a0 = plus + sign * minus * cosine + slope
            a1 = -2 * sign * (minus + sign * plus * cosine)
            a2 = plus + sign * minus * cosine - slope
        }
        let coefficients: UnsafeMutablePointer<Double> = state.pointee.coefficients + count * 5
        coefficients[0] = b0 / a0
        coefficients[1] = b1 / a0
        coefficients[2] = b2 / a0
        coefficients[3] = a1 / a0
        coefficients[4] = a2 / a0
        count += 1
    }
    for index in 0..<(equalizerMaxBands * 4) {
        state.pointee.delays[index] = 0
    }
    state.pointee.gain = Float(profile[1])
    state.pointee.bandCount = count
}

/// The beat the taps hear, for the Now Playing background.
enum BeatPulse {
    /// Called on every frame of a background that wants the pulse; the taps analyse only while these keep coming.
    static func heartbeat() {
        beatHeartbeat.store(mach_absolute_time(), ordering: .relaxed)
    }

    /// The latest onset: the host time at which it sounds, 0 for none yet, and its strength, 0 to 1.
    static func latest() -> (ticks: UInt64, strength: Float) {
        let ticks: UInt64 = beatOnsetTime.load(ordering: .acquiring)
        return (ticks, Float(bitPattern: beatOnsetStrength.load(ordering: .relaxed)))
    }
}

/// The app's side of the shared equalizer.
enum EqualizerTap {
    /// Hands the shared player the tap's callbacks and follows the applied profile. Call once at
    /// launch on the main thread, before the player makes its first item.
    static func install() {
        let callbacks: UnsafeMutablePointer<MTAudioProcessingTapCallbacks> =
            UnsafeMutablePointer<MTAudioProcessingTapCallbacks>.allocate(capacity: 1)
        callbacks.initialize(
            to: MTAudioProcessingTapCallbacks(
                version: kMTAudioProcessingTapCallbacksVersion_0,
                clientInfo: nil,
                init: equalizerTapInit,
                finalize: equalizerTapFinalize,
                prepare: equalizerTapPrepare,
                unprepare: equalizerTapUnprepare,
                process: equalizerTapProcess
            )
        )
        IosEqualizer.shared.tapCallbacks = Int64(Int(bitPattern: callbacks))
        Task { @MainActor in
            for await profile in IosEqualizer.shared.profile {
                publish(profile)
            }
        }
    }

    private static func publish(_ profile: [KotlinDouble]?) {
        guard let profile: [KotlinDouble] = profile, profile.count >= 5 else {
            equalizerProfile.store(0, ordering: .releasing)
            return
        }
        let bandCount: Int = min((profile.count - 1) / 4, equalizerMaxBands)
        // ponytail: never freed, because a tap may still be reading the profile it replaces; a
        // profile is under 1 KB and only changes when the user picks one. Reclaim it if that ever matters.
        let values: UnsafeMutablePointer<Double> = UnsafeMutablePointer<Double>.allocate(capacity: 2 + bandCount * 4)
        values[0] = Double(bandCount)
        values[1] = pow(10, profile[0].doubleValue / 20)
        for index in 0..<(bandCount * 4) {
            values[2 + index] = profile[1 + index].doubleValue
        }
        equalizerProfile.store(Int(bitPattern: values), ordering: .releasing)
    }
}

// MARK: - Settings page

/// The equalizer profiles: none, or one of the AutoEq profiles found or imported, as on Android's
/// equalizer screen. Until there is a profile the equalizer is simply off.
struct EqualizerSettingsPage: View {
    @State private var state: EqualizerState?
    @State private var importing: Bool = false
    @State private var searching: Bool = false
    @State private var failure: String?

    var body: some View {
        Form {
            if state != nil {
                if profiles.isEmpty {
                    Section {
                        LabeledContent {
                            Text("eq_off")
                        } label: {
                            Text("equalizer")
                        }
                    } footer: {
                        Text("no_profiles")
                    }
                } else {
                    Section {
                        row(id: nil, title: Text("eq_disabled"), detail: nil)
                        ForEach(profiles, id: \.id) { (profile: EqualizerProfile) in
                            row(id: profile.id, title: Text(verbatim: profile.name), detail: detail(of: profile))
                                .swipeActions(edge: .trailing) {
                                    Button(role: .destructive) {
                                        EqualizerKt.deleteEqualizerProfile(id: profile.id)
                                    } label: {
                                        Label("delete", systemImage: "trash")
                                            .labelStyle(.iconOnly)
                                    }
                                }
                        }
                    }
                }
            }
            Section {
                Button("eq_wizard") {
                    searching = true
                }
                Button("import_from_file") {
                    importing = true
                }
            } footer: {
                Text("eq_import_format_desc")
            }
        }
        .navigationTitle("equalizer_header")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            for await next in EqualizerKt.equalizerState() {
                state = next
            }
        }
        .sheet(isPresented: $searching) {
            AutoEqSearchSheet()
        }
        .fileImporter(isPresented: $importing, allowedContentTypes: [UTType.plainText]) { (result: Result<URL, Error>) in
            importProfile(result)
        }
        .alert(
            Text("import_error_title"),
            isPresented: Binding<Bool>(
                get: { failure != nil },
                set: { (shown: Bool) in
                    if !shown {
                        failure = nil
                    }
                }
            )
        ) {} message: {
            Text(verbatim: failure ?? "")
        }
    }

    private var profiles: [EqualizerProfile] {
        state?.profiles ?? []
    }

    private func row(id: String?, title: Text, detail: String?) -> some View {
        Button {
            EqualizerKt.selectEqualizerProfile(id: id)
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    title
                    if let detail: String = detail {
                        Text(verbatim: detail)
                            .font(Theme.Fonts.footnote)
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer(minLength: 8)
                if let state: EqualizerState = state, state.activeId == id {
                    Image(systemName: "checkmark")
                        .foregroundStyle(Theme.accent)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    /// Who measured it, if it came from AutoEQ, and its band count.
    private func detail(of profile: EqualizerProfile) -> String {
        let bands: String = String.localizedStringWithFormat(NSLocalizedString("band_count", comment: ""), Int(profile.bandCount))
        guard let source: String = profile.source else {
            return bands
        }
        return "\(source) · \(bands)"
    }

    private func importProfile(_ result: Result<URL, Error>) {
        guard case .success(let url) = result else {
            failure = String(localized: "error_file_read")
            return
        }
        let scoped: Bool = url.startAccessingSecurityScopedResource()
        defer {
            if scoped {
                url.stopAccessingSecurityScopedResource()
            }
        }
        guard let content: String = try? String(contentsOf: url, encoding: .utf8) else {
            failure = String(localized: "error_file_read")
            return
        }
        Task {
            do {
                try await EqualizerKt.importEqualizerProfile(fileName: url.lastPathComponent, content: content)
            } catch {
                failure = error.localizedDescription
            }
        }
    }
}

// MARK: - AutoEQ search

/// Android's AutoEQ wizard: find a headphone model in the AutoEQ database, then keep one or more of
/// its measurements as profiles.
private struct AutoEqSearchSheet: View {
    @Environment(\.dismiss) private var dismiss: DismissAction
    @State private var isReady: Bool = false
    @State private var isLoading: Bool = false
    @State private var failed: Bool = false
    @State private var query: String = ""
    @State private var models: [AutoEqModel] = []

    var body: some View {
        NavigationStack {
            content
                .navigationTitle("eq_wizard")
                .navigationBarTitleDisplayMode(.inline)
                .navigationDestination(for: String.self) { (model: String) in
                    AutoEqVariantsPage(model: model) {
                        dismiss()
                    }
                }
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("cancel") {
                            dismiss()
                        }
                    }
                }
        }
        .task {
            // As on Android, the download is only asked for the first time.
            if EqualizerKt.isAutoEqDownloaded() {
                await load()
            }
        }
    }

    @ViewBuilder
    private var content: some View {
        if isReady {
            List(models, id: \.name) { (model: AutoEqModel) in
                NavigationLink(value: model.name) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(verbatim: model.name)
                        if model.variantCount > 1 {
                            Text("wizard_multiple_variants")
                                .font(Theme.Fonts.footnote)
                                .foregroundStyle(.secondary)
                        }
                    }
                }
            }
            .overlay {
                if models.isEmpty && !query.isEmpty {
                    ContentUnavailableView("wizard_no_models", systemImage: "headphones")
                }
            }
            .searchable(text: $query, prompt: Text("wizard_model_placeholder"))
            .task(id: query) {
                if !query.isEmpty {
                    try? await Task.sleep(for: .milliseconds(300))
                }
                guard !Task.isCancelled, let found: [AutoEqModel] = try? await EqualizerKt.searchAutoEq(query: query) else {
                    return
                }
                models = found
            }
        } else if isLoading {
            ProgressView {
                Text("eq_downloading")
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ContentUnavailableView {
                Label("wizard_search_model_hint", systemImage: "headphones")
            } description: {
                if failed {
                    Text("eq_autoeq_failed")
                }
            } actions: {
                Button("eq_download_db") {
                    Task {
                        await load()
                    }
                }
                .buttonStyle(.glass)
            }
        }
    }

    private func load() async {
        isLoading = true
        failed = false
        let loaded: Bool = (try? await EqualizerKt.loadAutoEq())?.boolValue ?? false
        isReady = loaded
        failed = !loaded
        isLoading = false
    }
}

/// The measurements of one model to pick from; saving them closes the search.
private struct AutoEqVariantsPage: View {
    let model: String
    let done: () -> Void

    @State private var variants: [AutoEqVariant]?
    @State private var selected: Set<Int> = []
    @State private var isSaving: Bool = false
    @State private var failed: Bool = false

    var body: some View {
        List {
            Section {
                ForEach(Array((variants ?? []).enumerated()), id: \.offset) { index, variant in
                    variantRow(variant, at: index)
                }
            } header: {
                Text(verbatim: String(format: String(localized: "wizard_select_eq_profiles"), model))
            } footer: {
                if failed {
                    Text("eq_autoeq_failed")
                }
            }
        }
        .overlay {
            if variants == nil {
                ProgressView()
            }
        }
        .navigationTitle(model)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                if isSaving {
                    ProgressView()
                } else {
                    Button("wizard_save_profiles") {
                        save()
                    }
                    .disabled(selected.isEmpty)
                }
            }
        }
        .task {
            variants = (try? await EqualizerKt.autoEqVariants(model: model)) ?? []
        }
    }

    private func variantRow(_ variant: AutoEqVariant, at index: Int) -> some View {
        Button {
            if selected.contains(index) {
                selected.remove(index)
            } else {
                selected.insert(index)
            }
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: variant.label)
                    Text(verbatim: variant.rig == "unknown" ? variant.source : "\(variant.source) · \(variant.rig)")
                        .font(Theme.Fonts.footnote)
                        .foregroundStyle(.secondary)
                }
                Spacer(minLength: 8)
                if selected.contains(index) {
                    Image(systemName: "checkmark")
                        .foregroundStyle(Theme.accent)
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func save() {
        isSaving = true
        failed = false
        let indices: [KotlinInt] = selected.sorted().map { (index: Int) -> KotlinInt in KotlinInt(int: Int32(index)) }
        Task {
            let saved: Int = (try? await EqualizerKt.saveAutoEqProfiles(model: model, indices: indices))?.intValue ?? 0
            isSaving = false
            if saved > 0 {
                done()
            } else {
                failed = true
            }
        }
    }
}
