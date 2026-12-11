/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.recognition

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.delay
import platform.AVFAudio.AVAudioRecorder
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryOptionDefaultToSpeaker
import platform.AVFAudio.AVAudioSessionCategoryPlayAndRecord
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionRecordPermissionGranted
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVLinearPCMBitDepthKey
import platform.AVFAudio.AVLinearPCMIsBigEndianKey
import platform.AVFAudio.AVLinearPCMIsFloatKey
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
import platform.AVFAudio.setActive
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.dataWithContentsOfURL
import platform.posix.memcpy
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** Records through `AVAudioRecorder` into a temporary WAV file and returns its samples. */
class IosAudioRecorder : AudioRecorder {
    private val session get() = AVAudioSession.sharedInstance()

    override fun hasPermission(): Boolean = session.recordPermission == AVAudioSessionRecordPermissionGranted

    /** Shows the system microphone prompt the first time; call it before recognizing. */
    suspend fun requestPermission(): Boolean = suspendCoroutine { cont -> session.requestRecordPermission { cont.resume(it) } }

    override suspend fun record(durationMs: Long, sampleRate: Int): ByteArray {
        val url = NSURL.fileURLWithPath(NSTemporaryDirectory() + "recognition.wav")
        val settings: Map<Any?, *> =
            mapOf(
                AVFormatIDKey to kAudioFormatLinearPCM,
                AVSampleRateKey to sampleRate,
                AVNumberOfChannelsKey to 1,
                AVLinearPCMBitDepthKey to 16,
                AVLinearPCMIsFloatKey to false,
                AVLinearPCMIsBigEndianKey to false,
            )
        session.setCategory(AVAudioSessionCategoryPlayAndRecord, AVAudioSessionCategoryOptionDefaultToSpeaker, error = null)
        session.setActive(true, error = null)
        val recorder = AVAudioRecorder(url, settings, error = null)
        try {
            if (!recorder.recordForDuration(durationMs / 1000.0)) error("Can't start recording")
            delay(durationMs)
            recorder.stop()
            return wavSamples(NSData.dataWithContentsOfURL(url) ?: error("No recording"))
        } finally {
            recorder.stop()
            session.setCategory(AVAudioSessionCategoryPlayback, error = null)
            NSFileManager.defaultManager.removeItemAtURL(url, error = null)
        }
    }

    // AVAudioRecorder pads the header with a filler chunk, so the samples don't start at a fixed offset.
    private fun wavSamples(file: NSData): ByteArray {
        val bytes = ByteArray(file.length.toInt())
        if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), file.bytes, file.length) }
        var offset = 12
        while (offset + 8 <= bytes.size) {
            val id = bytes.decodeToString(offset, offset + 4)
            val size = (0..3).fold(0) { acc, i -> acc or ((bytes[offset + 4 + i].toInt() and 0xFF) shl (8 * i)) }
            val start = offset + 8
            if (size < 0) break
            if (id == "data") return bytes.copyOfRange(start, minOf(start + size, bytes.size).coerceAtLeast(start))
            offset = start + size + (size and 1)
        }
        error("No samples in the recording")
    }
}
