/**
 * Music Recognition Feature
 *
 * This feature is based on the original MusicRecognizer project by Aleksey Saenko.
 * Original project: https://github.com/aleksey-saenko/MusicRecognizer
 *
 * Special thanks to Aleksey Saenko for the music recognition implementation.
 */

package com.metrolist.music.recognition

import co.touchlab.kermit.Logger
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.db.DatabaseDao
import com.metrolist.music.db.entities.RecognitionHistory
import com.metrolist.shazamkit.Shazam
import com.metrolist.shazamkit.models.RecognitionResult
import com.metrolist.shazamkit.models.RecognitionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Platform microphone capture. */
interface AudioRecorder {
    fun hasPermission(): Boolean

    /** Records [durationMs] of mono 16-bit little-endian PCM at [sampleRate]. */
    suspend fun record(durationMs: Long, sampleRate: Int): ByteArray
}

/**
 * Records audio through an [AudioRecorder], generates a Shazam-compatible fingerprint,
 * and sends it to the Shazam API for recognition.
 */
object MusicRecognizer {
    private const val RECORDING_SAMPLE_RATE = 44100

    // Same value as android.media.AudioFormat.ENCODING_PCM_16BIT
    private const val PCM_16BIT = 2

    // Recording duration: 12 seconds for better recognition accuracy
    // We use 12s directly to match the fallback duration for maximum compatibility
    private const val RECORDING_DURATION_MS = 12000L
    private const val TAG = "MusicRecognitionService"

    private val _recognitionStatus = MutableStateFlow<RecognitionStatus>(RecognitionStatus.Ready)
    val recognitionStatus: StateFlow<RecognitionStatus> = _recognitionStatus.asStateFlow()

    /**
     * Set to true by the widget service after it has already persisted the result to the
     * database, so that the recognition screen skips the duplicate insert.
     * Reset to false by [reset].
     */
    var resultSavedExternally: Boolean = false

    suspend fun recognize(recorder: AudioRecorder): RecognitionStatus = withContext(ioDispatcher) {
        if (!recorder.hasPermission()) {
            Logger.w(tag = TAG) { "Microphone permission not granted, aborting recognition" }
            return@withContext RecognitionStatus.Error("Microphone permission not granted")
        }

        _recognitionStatus.value = RecognitionStatus.Listening
        Logger.d(tag = TAG) { "Starting music recognition" }

        try {
            val audioData = recorder.record(RECORDING_DURATION_MS, RECORDING_SAMPLE_RATE)
            Logger.d(tag = TAG) { "Audio recorded: ${audioData.size} bytes" }

            _recognitionStatus.value = RecognitionStatus.Processing

            Logger.d(tag = TAG) { "Resampling audio from ${RECORDING_SAMPLE_RATE}Hz to ${VibraSignature.REQUIRED_SAMPLE_RATE}Hz" }
            val decodedAudio = DecodedAudio(
                data = audioData,
                channelCount = 1,
                sampleRate = RECORDING_SAMPLE_RATE,
                pcmEncoding = PCM_16BIT,
            )

            val resampledAudio = AudioResampler.resample(
                decodedAudio,
                VibraSignature.REQUIRED_SAMPLE_RATE,
            ).getOrElse { error ->
                Logger.e(error, TAG) { "Audio resampling failed" }
                _recognitionStatus.value = RecognitionStatus.Error("Failed to resample audio: ${error.message}")
                return@withContext _recognitionStatus.value
            }
            Logger.d(tag = TAG) {
                "Resampled audio: ${resampledAudio.data.size} bytes, ${resampledAudio.channelCount} channels, ${resampledAudio.sampleRate}Hz"
            }

            require(
                resampledAudio.channelCount == 1 &&
                    resampledAudio.sampleRate == VibraSignature.REQUIRED_SAMPLE_RATE &&
                    resampledAudio.pcmEncoding == PCM_16BIT &&
                    resampledAudio.data.isNotEmpty() &&
                    resampledAudio.data.size % 2 == 0,
            ) { "Invalid audio format for fingerprint generation" }

            val signature = try {
                VibraSignature.fromI16(resampledAudio.data)
            } catch (e: Exception) {
                Logger.e(e, TAG) { "Fingerprint generation failed" }
                _recognitionStatus.value = RecognitionStatus.Error("Failed to generate fingerprint: ${e.message}")
                return@withContext _recognitionStatus.value
            }

            val sampleDurationMs = (resampledAudio.data.size / 2) * 1000L / VibraSignature.REQUIRED_SAMPLE_RATE
            Logger.d(tag = TAG) { "Fingerprint generated, sampleDurationMs=$sampleDurationMs" }

            val result = Shazam.recognize(signature, sampleDurationMs)

            result.fold(
                onSuccess = { recognitionResult ->
                    Logger.i(tag = TAG) { "Recognition successful: '${recognitionResult.title}' by ${recognitionResult.artist}" }
                    _recognitionStatus.value = RecognitionStatus.Success(recognitionResult)
                },
                onFailure = { error ->
                    val message = error.message ?: "Unknown error"
                    Logger.w(error, TAG) { "Recognition API returned failure: $message" }
                    _recognitionStatus.value = if (message.contains("No match", ignoreCase = true)) {
                        RecognitionStatus.NoMatch("No matches found. Try again with clearer audio.")
                    } else {
                        RecognitionStatus.Error(message)
                    }
                },
            )

            _recognitionStatus.value
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Logger.e(e, TAG) { "Recognition failed with exception" }
            _recognitionStatus.value = RecognitionStatus.Error(e.message ?: "Recognition failed")
            _recognitionStatus.value
        }
    }

    fun reset() {
        Logger.d(tag = TAG) { "Recognition state reset" }
        _recognitionStatus.value = RecognitionStatus.Ready
        resultSavedExternally = false
    }
}

fun RecognitionResult.toRecognitionHistory() = RecognitionHistory(
    trackId = trackId,
    title = title,
    artist = artist,
    album = album,
    coverArtUrl = coverArtUrl,
    coverArtHqUrl = coverArtHqUrl,
    genre = genre,
    releaseDate = releaseDate,
    label = label,
    shazamUrl = shazamUrl,
    appleMusicUrl = appleMusicUrl,
    spotifyUrl = spotifyUrl,
    isrc = isrc,
    youtubeVideoId = youtubeVideoId,
)

suspend fun DatabaseDao.insertRecognition(result: RecognitionResult): Long = insert(result.toRecognitionHistory())
