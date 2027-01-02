import Accelerate
import AudioToolbox
import AVFoundation
import Darwin
import Shared
import SwiftUI
import Synchronization

// Singing along: the vocals are turned down live. Apple's sound isolation finds the voice in what plays, and the
// equalizer's tap takes it off the song. The voice comes out later than it went in, so the song is held back by as
// much; the two must match to the sample, or taking one off the other leaves an echo, so the delay is measured.
//
// ponytail: a trial of whether Apple's isolation, made for speech, is good enough for songs. The panel shows what it does.

// MARK: - Between the app and the render thread

/// How much of the voice is left, 0 to 1, as Float bits.
private let singLevel: Atomic<UInt32> = Atomic<UInt32>(Float(0.2).bitPattern)
/// 0 off, 1 the plain voice isolation, 2 the high quality one. Read when a tap is prepared.
private let singMode: Atomic<Int> = Atomic<Int>(0)
/// How many samples the voice is late.
private let singDelay: Atomic<Int> = Atomic<Int>(0)
/// What the unit says it is late by, and how its last setup and render went.
private let singReported: Atomic<Int> = Atomic<Int>(0)
private let singUnits: Atomic<Int> = Atomic<Int>(0)
private let singStatus: Atomic<Int> = Atomic<Int>(0)
/// The share of real time the isolation takes, as Float bits.
private let singLoad: Atomic<UInt32> = Atomic<UInt32>(0)
/// Host ticks per second, as Double bits.
private let singTicks: Atomic<UInt64> = Atomic<UInt64>(0)

private let singRingSize: Int = 1 << 16
private let singMaxDelay: Int = 1 << 14
private let singCaptureSize: Int = 1 << 16

/// The song and the voice found in it, a second and a half of each, for measuring the delay. One pair for the app,
/// never freed: the render thread fills it while `singCaptured` is below its size, the app reads it once it is full.
private let singSong: UnsafeMutablePointer<Float> = {
    let memory: UnsafeMutablePointer<Float> = UnsafeMutablePointer<Float>.allocate(capacity: singCaptureSize)
    memory.initialize(repeating: 0, count: singCaptureSize)
    return memory
}()
private let singVoice: UnsafeMutablePointer<Float> = {
    let memory: UnsafeMutablePointer<Float> = UnsafeMutablePointer<Float>.allocate(capacity: singCaptureSize)
    memory.initialize(repeating: 0, count: singCaptureSize)
    return memory
}()
private let singCaptured: Atomic<Int> = Atomic<Int>(0)
/// The tap that fills them, by its address: two play during a crossfade.
private let singOwner: Atomic<Int> = Atomic<Int>(0)

// MARK: - The tap's part

/// One isolation unit and the channels it is fed: both, or one of two units a channel each.
private struct SingUnit {
    let unit: AudioUnit
    let channels: Int
    let maxFrames: Int
    /// The first of its channels; the next one is `maxFrames` on.
    let input: UnsafeMutablePointer<Float>
    let voice: UnsafeMutablePointer<Float>
    let output: UnsafeMutableAudioBufferListPointer
}

/// Everything a tap needs to take the voice off; made and freed off the render thread.
struct SingTap {
    private let channels: Int
    private let maxFrames: Int
    private let sampleRate: Double
    private let units: UnsafeMutablePointer<SingUnit>
    private let unitCount: Int
    private let input: UnsafeMutablePointer<Float>
    private let voice: UnsafeMutablePointer<Float>
    private let ring: UnsafeMutablePointer<Float>
    private var written: Int = 0
    private var sampleTime: Double = 0
    private var level: Float = 1

    /// Nil while singing along is off, or when the system has no such unit for this audio.
    init?(sampleRate: Double, channels: Int, maxFrames: Int) {
        let mode: Int = singMode.load(ordering: .acquiring)
        guard mode != 0, channels == 1 || channels == 2, maxFrames > 0 else {
            return nil
        }
        self.channels = channels
        self.maxFrames = maxFrames
        self.sampleRate = sampleRate
        input = UnsafeMutablePointer<Float>.allocate(capacity: 2 * maxFrames)
        voice = UnsafeMutablePointer<Float>.allocate(capacity: 2 * maxFrames)
        ring = UnsafeMutablePointer<Float>.allocate(capacity: 2 * singRingSize)
        units = UnsafeMutablePointer<SingUnit>.allocate(capacity: 2)
        input.initialize(repeating: 0, count: 2 * maxFrames)
        voice.initialize(repeating: 0, count: 2 * maxFrames)
        ring.initialize(repeating: 0, count: 2 * singRingSize)

        var made: Int = 0
        // Both channels in one unit keep their places; where it takes one only, each gets its own.
        if let whole: SingUnit = SingTap.makeUnit(mode: mode, sampleRate: sampleRate, channels: channels, maxFrames: maxFrames, input: input, voice: voice) {
            units.initialize(to: whole)
            made = 1
        } else if channels == 2 {
            for channel in 0..<2 {
                guard let single: SingUnit = SingTap.makeUnit(mode: mode, sampleRate: sampleRate, channels: 1, maxFrames: maxFrames, input: input + channel * maxFrames, voice: voice + channel * maxFrames) else {
                    break
                }
                (units + channel).initialize(to: single)
                made += 1
            }
        }
        unitCount = made
        // One unit for both channels, or one for each.
        guard made > 0, made * units[0].channels == channels else {
            free()
            return nil
        }
        for index in 0..<made {
            // The unit asks for its input while it is rendered; `units` stays where it is until `free`.
            var callback: AURenderCallbackStruct = AURenderCallbackStruct(inputProc: singFeed, inputProcRefCon: UnsafeMutableRawPointer(units + index))
            let status: OSStatus = AudioUnitSetProperty(units[index].unit, kAudioUnitProperty_SetRenderCallback, kAudioUnitScope_Input, 0, &callback, UInt32(MemoryLayout<AURenderCallbackStruct>.size))
            if status != noErr {
                singStatus.store(Int(status), ordering: .relaxed)
            }
        }
        var latency: Float64 = 0
        var size: UInt32 = UInt32(MemoryLayout<Float64>.size)
        AudioUnitGetProperty(units[0].unit, kAudioUnitProperty_Latency, kAudioUnitScope_Global, 0, &latency, &size)
        let late: Int = min(max(Int((latency * sampleRate).rounded()), 0), singMaxDelay - 1)
        singReported.store(late, ordering: .relaxed)
        singDelay.store(late, ordering: .relaxed)
        singUnits.store(made, ordering: .relaxed)
        singOwner.store(0, ordering: .relaxed)
        singCaptured.store(0, ordering: .releasing)
        var timebase: mach_timebase_info_data_t = mach_timebase_info_data_t()
        mach_timebase_info(&timebase)
        singTicks.store((1e9 * Double(timebase.denom) / Double(max(timebase.numer, 1))).bitPattern, ordering: .relaxed)
    }

    private static func makeUnit(mode: Int, sampleRate: Double, channels: Int, maxFrames: Int, input: UnsafeMutablePointer<Float>, voice: UnsafeMutablePointer<Float>) -> SingUnit? {
        var description: AudioComponentDescription = AudioComponentDescription(
            componentType: kAudioUnitType_Effect,
            componentSubType: kAudioUnitSubType_AUSoundIsolation,
            componentManufacturer: kAudioUnitManufacturer_Apple,
            componentFlags: 0,
            componentFlagsMask: 0
        )
        guard let component: AudioComponent = AudioComponentFindNext(nil, &description) else {
            singStatus.store(-1, ordering: .relaxed)
            return nil
        }
        var made: AudioUnit?
        var status: OSStatus = AudioComponentInstanceNew(component, &made)
        guard status == noErr, let unit: AudioUnit = made else {
            singStatus.store(Int(status), ordering: .relaxed)
            return nil
        }
        var format: AudioStreamBasicDescription = AudioStreamBasicDescription(
            mSampleRate: sampleRate,
            mFormatID: kAudioFormatLinearPCM,
            mFormatFlags: kAudioFormatFlagIsFloat | kAudioFormatFlagIsPacked | kAudioFormatFlagIsNonInterleaved,
            mBytesPerPacket: 4,
            mFramesPerPacket: 1,
            mBytesPerFrame: 4,
            mChannelsPerFrame: UInt32(channels),
            mBitsPerChannel: 32,
            mReserved: 0
        )
        let formatSize: UInt32 = UInt32(MemoryLayout<AudioStreamBasicDescription>.size)
        var slice: UInt32 = UInt32(maxFrames)
        status = AudioUnitSetProperty(unit, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Input, 0, &format, formatSize)
        if status == noErr {
            status = AudioUnitSetProperty(unit, kAudioUnitProperty_StreamFormat, kAudioUnitScope_Output, 0, &format, formatSize)
        }
        if status == noErr {
            status = AudioUnitSetProperty(unit, kAudioUnitProperty_MaximumFramesPerSlice, kAudioUnitScope_Global, 0, &slice, UInt32(MemoryLayout<UInt32>.size))
        }
        if status == noErr {
            status = AudioUnitInitialize(unit)
        }
        guard status == noErr else {
            singStatus.store(Int(status), ordering: .relaxed)
            AudioComponentInstanceDispose(unit)
            return nil
        }
        // The voice alone; the song is mixed here.
        let kind: Int = mode == 2 ? Int(kAUSoundIsolationSoundType_HighQualityVoice) : Int(kAUSoundIsolationSoundType_Voice)
        AudioUnitSetParameter(unit, kAUSoundIsolationParam_WetDryMixPercent, kAudioUnitScope_Global, 0, 100, 0)
        status = AudioUnitSetParameter(unit, kAUSoundIsolationParam_SoundToIsolate, kAudioUnitScope_Global, 0, AudioUnitParameterValue(kind), 0)
        singStatus.store(Int(status), ordering: .relaxed)
        return SingUnit(unit: unit, channels: channels, maxFrames: maxFrames, input: input, voice: voice, output: AudioBufferList.allocate(maximumBuffers: channels))
    }

    func free() {
        for index in 0..<unitCount {
            AudioUnitUninitialize(units[index].unit)
            AudioComponentInstanceDispose(units[index].unit)
            Darwin.free(units[index].output.unsafeMutablePointer)
        }
        units.deallocate()
        input.deallocate()
        voice.deallocate()
        ring.deallocate()
    }

    /// Takes the voice off `buffers`, which come out as late as the unit is. Runs on the render thread; `id` tells the taps apart.
    mutating func apply(_ buffers: UnsafeMutablePointer<AudioBufferList>, _ frameCount: Int, starts: Bool, id: Int) {
        let list: UnsafeMutableAudioBufferListPointer = UnsafeMutableAudioBufferListPointer(buffers)
        guard frameCount > 0, frameCount <= maxFrames, list.count >= channels else {
            return
        }
        if starts {
            for index in 0..<unitCount {
                AudioUnitReset(units[index].unit, kAudioUnitScope_Global, 0)
            }
            vDSP_vclr(ring, 1, vDSP_Length(2 * singRingSize))
        }
        let bytes: Int = frameCount * MemoryLayout<Float>.size
        for channel in 0..<channels {
            guard let data: UnsafeMutableRawPointer = list[channel].mData, Int(list[channel].mDataByteSize) >= bytes else {
                return
            }
            memcpy(input + channel * maxFrames, data, bytes)
        }

        let started: UInt64 = mach_absolute_time()
        var stamp: AudioTimeStamp = AudioTimeStamp()
        stamp.mSampleTime = sampleTime
        stamp.mFlags = AudioTimeStampFlags.sampleTimeValid
        sampleTime += Double(frameCount)
        var found: Bool = true
        for index in 0..<unitCount {
            let unit: SingUnit = units[index]
            for channel in 0..<unit.channels {
                unit.output[channel] = AudioBuffer(mNumberChannels: 1, mDataByteSize: UInt32(bytes), mData: UnsafeMutableRawPointer(unit.voice + channel * maxFrames))
            }
            var flags: AudioUnitRenderActionFlags = AudioUnitRenderActionFlags()
            let status: OSStatus = AudioUnitRender(unit.unit, &flags, &stamp, 0, UInt32(frameCount), unit.output.unsafeMutablePointer)
            if status != noErr {
                singStatus.store(Int(status), ordering: .relaxed)
                found = false
                continue
            }
            // The unit may hand back memory of its own.
            for channel in 0..<unit.channels {
                let wanted: UnsafeMutableRawPointer = UnsafeMutableRawPointer(unit.voice + channel * maxFrames)
                if let data: UnsafeMutableRawPointer = unit.output[channel].mData, data != wanted {
                    memcpy(wanted, data, bytes)
                }
            }
        }
        let ticks: Double = Double(bitPattern: singTicks.load(ordering: .relaxed))
        if ticks > 0 {
            let load: Float = Float(Double(mach_absolute_time() &- started) / ticks * sampleRate / Double(frameCount))
            let before: Float = Float(bitPattern: singLoad.load(ordering: .relaxed))
            singLoad.store((before + 0.1 * (load - before)).bitPattern, ordering: .relaxed)
        }
        if found {
            capture(frameCount, id: id)
        }

        let delay: Int = singDelay.load(ordering: .relaxed)
        let wanted: Float = Float(bitPattern: singLevel.load(ordering: .relaxed))
        let mask: Int = singRingSize - 1
        // Over about 50 ms, so that the slider does not click.
        let step: Float = 1 / Float(0.05 * sampleRate)
        var level: Float = self.level
        for channel in 0..<channels {
            guard let data: UnsafeMutableRawPointer = list[channel].mData else {
                continue
            }
            let samples: UnsafeMutablePointer<Float> = data.assumingMemoryBound(to: Float.self)
            let song: UnsafeMutablePointer<Float> = input + channel * maxFrames
            let sung: UnsafeMutablePointer<Float> = voice + channel * maxFrames
            let line: UnsafeMutablePointer<Float> = ring + channel * singRingSize
            level = self.level
            for frame in 0..<frameCount {
                let at: Int = written + frame
                line[at & mask] = song[frame]
                level += min(max(wanted - level, -step), step)
                let late: Float = line[(at - delay) & mask]
                samples[frame] = found ? late - (1 - level) * sung[frame] : late
            }
        }
        self.level = level
        written += frameCount
    }

    /// Keeps a stretch of the song and its voice for the app to measure, while it waits for one.
    private func capture(_ frameCount: Int, id: Int) {
        let filled: Int = singCaptured.load(ordering: .acquiring)
        guard filled < singCaptureSize else {
            return
        }
        if filled == 0 {
            singOwner.store(id, ordering: .relaxed)
        } else if singOwner.load(ordering: .relaxed) != id {
            return
        }
        let count: Int = min(frameCount, singCaptureSize - filled)
        memcpy(singSong + filled, input, count * MemoryLayout<Float>.size)
        memcpy(singVoice + filled, voice, count * MemoryLayout<Float>.size)
        singCaptured.store(filled + count, ordering: .releasing)
    }
}

/// Hands a unit the buffer the tap was given.
private let singFeed: AURenderCallback = { refCon, _, _, _, frames, data in
    let unit: SingUnit = refCon.assumingMemoryBound(to: SingUnit.self).pointee
    guard let data: UnsafeMutablePointer<AudioBufferList> = data, Int(frames) <= unit.maxFrames else {
        return kAudioUnitErr_TooManyFramesToProcess
    }
    let list: UnsafeMutableAudioBufferListPointer = UnsafeMutableAudioBufferListPointer(data)
    let bytes: Int = Int(frames) * MemoryLayout<Float>.size
    for channel in 0..<min(list.count, unit.channels) {
        let source: UnsafeMutableRawPointer = UnsafeMutableRawPointer(unit.input + channel * unit.maxFrames)
        if let target: UnsafeMutableRawPointer = list[channel].mData {
            memcpy(target, source, bytes)
        } else {
            list[channel].mData = source
        }
        list[channel].mDataByteSize = UInt32(bytes)
    }
    return noErr
}

// MARK: - The app's part

/// Singing along, as the panel shows and sets it. Off at every launch.
@MainActor
@Observable
final class SingModel {
    static let shared: SingModel = SingModel()

    private(set) var isOn: Bool = false
    /// How much of the vocals is left, 0 to 1.
    var vocals: Double = 0.2 {
        didSet {
            singLevel.store(Float(vocals).bitPattern, ordering: .relaxed)
        }
    }
    var highQuality: Bool = true {
        didSet {
            if isOn && highQuality != oldValue {
                apply()
            }
        }
    }
    /// What the trial shows of itself.
    private(set) var report: String = ""

    /// The measured delay, and how well the voice matched the song there, 0 to 1.
    private var match: (delay: Int, quality: Float)?
    @ObservationIgnored private var follow: Task<Void, Never>?

    func set(_ on: Bool) {
        guard on != isOn else { return }
        isOn = on
        apply()
    }

    private func apply() {
        let mode: Int = isOn ? (highQuality ? 2 : 1) : 0
        singMode.store(mode, ordering: .releasing)
        singStatus.store(0, ordering: .relaxed)
        singUnits.store(0, ordering: .relaxed)
        singLoad.store(0, ordering: .relaxed)
        match = nil
        report = ""
        follow?.cancel()
        // The player gives what it plays a new tap, which has the units or not.
        IosEqualizer.shared.setSing(mode: Int32(mode))
        guard isOn else { return }
        follow = Task { @MainActor [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(500))
                guard let self, !Task.isCancelled else { return }
                if singCaptured.load(ordering: .acquiring) >= singCaptureSize {
                    let found: (delay: Int, quality: Float)? = await Task.detached(priority: .utility) { SingModel.measure() }.value
                    // Kept unless a clearer passage says otherwise: one without singing tells nothing.
                    if let found, found.quality > 0.15, found.quality > (self.match?.quality ?? 0) {
                        self.match = found
                        singDelay.store(found.delay, ordering: .relaxed)
                    }
                    singCaptured.store(0, ordering: .releasing)
                }
                self.describe()
            }
        }
    }

    private func describe() {
        let units: Int = singUnits.load(ordering: .relaxed)
        let status: Int = singStatus.load(ordering: .relaxed)
        var parts: [String] = [units == 0 ? "no unit" : (units == 1 ? "1 unit" : "2 units")]
        parts.append("reported \(singReported.load(ordering: .relaxed))")
        if let match {
            parts.append("measured \(match.delay) (\(Int(match.quality * 100))%)")
        } else {
            parts.append("measuring")
        }
        parts.append("load \(Int(Float(bitPattern: singLoad.load(ordering: .relaxed)) * 100))%")
        if status != 0 {
            parts.append("status \(status)")
        }
        report = parts.joined(separator: " · ")
    }

    /// The shift at which the voice is most like the song it was found in, and how alike they are there.
    nonisolated private static func measure() -> (delay: Int, quality: Float)? {
        let length: Int = singCaptureSize - singMaxDelay
        var scores: [Float] = [Float](repeating: 0, count: singMaxDelay)
        vDSP_conv(singVoice, 1, singSong, 1, &scores, 1, vDSP_Length(singMaxDelay), vDSP_Length(length))
        var best: Float = 0
        var at: vDSP_Length = 0
        vDSP_maxvi(scores, 1, &best, &at, vDSP_Length(singMaxDelay))
        var song: Float = 0
        var voice: Float = 0
        vDSP_svesq(singSong, 1, &song, vDSP_Length(length))
        vDSP_svesq(singVoice + Int(at), 1, &voice, vDSP_Length(length))
        // Near silence has no voice to go by.
        guard voice > 1e-3, song > 1e-3, best > 0 else { return nil }
        return (Int(at), min(best / (song * voice).squareRoot(), 1))
    }
}

/// The microphone beside the lyrics' other buttons: turns the vocals down and opens what to set.
struct SingButton: View {
    @State private var shown: Bool = false

    var body: some View {
        let sing: SingModel = SingModel.shared
        Button {
            shown = true
        } label: {
            Image(systemName: "music.microphone")
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(sing.isOn ? NowPlayingSession.shared.knockout : Color.white)
                .frame(width: NowPlayingMetrics.circleButton, height: NowPlayingMetrics.circleButton)
                .background {
                    Circle().fill(Color.white.opacity(sing.isOn ? 0.65 : 0.15))
                }
                .frame(width: NowPlayingMetrics.hitTarget, height: NowPlayingMetrics.hitTarget)
                .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text("sing_along"))
        .popover(isPresented: $shown) {
            SingPanel()
                .presentationCompactAdaptation(.popover)
        }
    }
}

private struct SingPanel: View {
    var body: some View {
        @Bindable var sing: SingModel = SingModel.shared
        VStack(alignment: .leading, spacing: 14) {
            Toggle("sing_along", isOn: Binding<Bool>(
                get: { sing.isOn },
                set: { (on: Bool) in sing.set(on) }
            ))
            .font(Theme.Fonts.headline)
            VStack(alignment: .leading, spacing: 4) {
                HStack {
                    Text("sing_vocals")
                    Spacer()
                    Text(verbatim: "\(Int((sing.vocals * 100).rounded()))%")
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                }
                Slider(value: $sing.vocals, in: 0...1)
                    .accessibilityLabel(Text("sing_vocals"))
            }
            .disabled(!sing.isOn)
            Toggle("sing_high_quality", isOn: $sing.highQuality)
            if sing.isOn {
                // The trial's numbers, for a report.
                Text(verbatim: sing.report)
                    .font(.caption2)
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
                    .textSelection(.enabled)
            }
        }
        .padding(20)
        .frame(width: 320)
    }
}
