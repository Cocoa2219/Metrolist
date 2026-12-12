import AVFoundation
import MediaToolbox
import Shared
import SwiftUI
import Synchronization
import UniformTypeIdentifiers

// MARK: - Audio processing

// The filters of the shared equalizer (Android's BiquadFilter and CustomEqualizerAudioProcessor), run
// in an audio processing tap that the shared player puts on its items while a profile is applied.
// The tap's callbacks run on the audio render thread: they must not allocate, lock, or touch Swift
// or Kotlin objects, so everything they use is plain memory behind pointers.

/// ParametricEQ.MAX_BANDS.
private let equalizerMaxBands: Int = 20

/// The address of the applied profile, 0 for none: the band count, the preamp as a linear gain, then
/// each band's kind, frequency, gain in dB and Q. Written on the main thread, read by the taps.
private let equalizerProfile: Atomic<Int> = Atomic<Int>(0)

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
    state.pointee.coefficients.deallocate()
    state.pointee.delays.deallocate()
    state.deallocate()
}

private let equalizerTapPrepare: MTAudioProcessingTapPrepareCallback = { tap, _, format in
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
}

private let equalizerTapUnprepare: MTAudioProcessingTapUnprepareCallback = { _ in }

private let equalizerTapProcess: MTAudioProcessingTapProcessCallback = { tap, frames, _, buffers, framesOut, flagsOut in
    let status: OSStatus = MTAudioProcessingTapGetSourceAudio(tap, frames, buffers, flagsOut, nil, framesOut)
    guard status == noErr else {
        framesOut.pointee = 0
        return
    }
    guard let state: UnsafeMutablePointer<EqualizerTapState> = equalizerTapState(tap), state.pointee.isSupported else {
        return
    }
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
    let frameCount: Int = Int(framesOut.pointee)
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

/// The equalizer profiles: none, or one of the imported AutoEq profiles, as on Android's equalizer screen.
struct EqualizerSettingsPage: View {
    @State private var state: EqualizerState?
    @State private var importing: Bool = false
    @State private var failure: String?

    var body: some View {
        Form {
            Section {
                row(id: nil, title: Text("eq_disabled"), detail: nil)
                ForEach(profiles, id: \.id) { (profile: EqualizerProfile) in
                    row(id: profile.id, title: Text(verbatim: profile.name), detail: bandCount(Int(profile.bandCount)))
                        .swipeActions(edge: .trailing) {
                            Button("delete", role: .destructive) {
                                EqualizerKt.deleteEqualizerProfile(id: profile.id)
                            }
                        }
                }
            } footer: {
                if state != nil && profiles.isEmpty {
                    Text("no_profiles")
                }
            }
            Section {
                Button("import_from_file") {
                    importing = true
                }
            }
        }
        .navigationTitle("equalizer_header")
        .navigationBarTitleDisplayMode(.inline)
        .task {
            for await next in EqualizerKt.equalizerState() {
                state = next
            }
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

    private func bandCount(_ count: Int) -> String {
        String.localizedStringWithFormat(NSLocalizedString("band_count", comment: ""), count)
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
