/**
 * Music Recognition Feature
 * 
 * This feature is based on the original MusicRecognizer project by Aleksey Saenko.
 * Original project: https://github.com/aleksey-saenko/MusicRecognizer
 * 
 * Special thanks to Aleksey Saenko for the music recognition implementation.
 */

package com.metrolist.music.recognition

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.metrolist.shazamkit.models.RecognitionStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ByteArrayOutputStream

/**
 * Android entry point of the shared [MusicRecognizer]: records from the microphone
 * with [AudioRecord] and delegates the fingerprint + Shazam pipeline to the recognizer.
 */
object MusicRecognitionService {
    private const val TAG = "MusicRecognitionService"

    val recognitionStatus: StateFlow<RecognitionStatus> get() = MusicRecognizer.recognitionStatus

    var resultSavedExternally: Boolean by MusicRecognizer::resultSavedExternally

    fun hasRecordPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun recognize(context: Context): RecognitionStatus =
        MusicRecognizer.recognize(AndroidAudioRecorder(context))

    fun reset() = MusicRecognizer.reset()

    private class AndroidAudioRecorder(private val context: Context) : AudioRecorder {
        override fun hasPermission(): Boolean = hasRecordPermission(context)

        @SuppressLint("MissingPermission")
        override suspend fun record(durationMs: Long, sampleRate: Int): ByteArray = withContext(Dispatchers.IO) {
            val channelConfig = AudioFormat.CHANNEL_IN_MONO
            val audioFormat = AudioFormat.ENCODING_PCM_16BIT
            val bufferSize = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
            Timber.tag(TAG).d("Recording audio: sampleRate=%d, bufferSize=%d, durationMs=%d", sampleRate, bufferSize, durationMs)

            val audioRecord = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                channelConfig,
                audioFormat,
                bufferSize
            )

            val outputStream = ByteArrayOutputStream()
            val buffer = ByteArray(bufferSize)
            val startTime = System.currentTimeMillis()

            try {
                audioRecord.startRecording()
                Timber.tag(TAG).d("AudioRecord started, recording for %dms", durationMs)

                while (System.currentTimeMillis() - startTime < durationMs && isActive) {
                    val bytesRead = audioRecord.read(buffer, 0, bufferSize)
                    if (bytesRead > 0) {
                        outputStream.write(buffer, 0, bytesRead)
                    }
                }
            } finally {
                audioRecord.stop()
                audioRecord.release()
            }

            val totalBytes = outputStream.size()
            Timber.tag(TAG).d("Audio recording complete: %d bytes collected", totalBytes)
            outputStream.toByteArray()
        }
    }
}
