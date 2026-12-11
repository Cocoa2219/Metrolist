package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.db.entities.RecognitionHistory
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.recognition.IosAudioRecorder
import com.metrolist.music.recognition.MusicRecognizer
import com.metrolist.music.recognition.insertRecognition
import com.metrolist.shazamkit.models.RecognitionResult
import com.metrolist.shazamkit.models.RecognitionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class RecognitionPhase { READY, LISTENING, PROCESSING, MATCH, NO_MATCH, ERROR, PERMISSION_DENIED }

/**
 * Where a song recognition stands, and for a [RecognitionPhase.MATCH] what was heard.
 *
 * ponytail: one flat class instead of the shared sealed RecognitionStatus, which Swift reads without a switch.
 */
data class RecognitionState(
    val phase: RecognitionPhase = RecognitionPhase.READY,
    val title: String = "",
    val artist: String = "",
    val album: String? = null,
    val artworkUrl: String? = null,
    /** The match as a song on YouTube Music; null while [isFindingSong], when there is none, and in sample mode. */
    val song: Item? = null,
    val isFindingSong: Boolean = false,
    /** What went wrong, as the recognizer words it (English). */
    val message: String? = null,
)

private class Lookup(val result: RecognitionResult, val song: Item?, val isRunning: Boolean)

private val recognitionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
private var recognitionJob: Job? = null
private val permissionDenied = MutableStateFlow(false)
private val lookup = MutableStateFlow<Lookup?>(null)

fun recognitionState(): Flow<RecognitionState> =
    combine(MusicRecognizer.recognitionStatus, permissionDenied, lookup) { status, denied, lookup ->
        when {
            denied -> RecognitionState(RecognitionPhase.PERMISSION_DENIED)
            status is RecognitionStatus.Listening -> RecognitionState(RecognitionPhase.LISTENING)
            status is RecognitionStatus.Processing -> RecognitionState(RecognitionPhase.PROCESSING)
            status is RecognitionStatus.NoMatch -> RecognitionState(RecognitionPhase.NO_MATCH)
            status is RecognitionStatus.Error -> RecognitionState(RecognitionPhase.ERROR, message = status.message)
            status is RecognitionStatus.Success -> {
                val result = status.result
                val found = lookup?.takeIf { it.result == result }
                RecognitionState(
                    RecognitionPhase.MATCH,
                    title = result.title,
                    artist = result.artist,
                    album = result.album,
                    artworkUrl = result.coverArtHqUrl ?: result.coverArtUrl,
                    song = found?.song,
                    isFindingSong = found?.isRunning == true,
                )
            }
            else -> RecognitionState()
        }
    }

/**
 * Asks for the microphone if needed, listens for twelve seconds and looks the recording up; the
 * answer arrives through [recognitionState]. Playback pauses first, so that the app does not hear itself.
 *
 * ponytail: playback stays paused afterwards; resuming it would need the audio session switch back
 * to playback to have been tried on a device.
 */
fun recognize() {
    recognitionJob?.cancel()
    permissionDenied.value = false
    lookup.value = null
    MusicRecognizer.reset()
    recognitionJob =
        recognitionScope.launch {
            val recorder = SharedDependencies.audioRecorder
            if (recorder is IosAudioRecorder && !recorder.requestPermission()) {
                permissionDenied.value = true
                return@launch
            }
            if (IosPlayer.state.value.isPlaying) IosPlayer.pause()
            val result = (MusicRecognizer.recognize(recorder) as? RecognitionStatus.Success)?.result ?: return@launch
            if (sampleMode) return@launch
            // Android stores a match when its screen shows it.
            runCatching { SharedDependencies.database.insertRecognition(result) }
                .onFailure { if (it is CancellationException) throw it else Logger.w("Could not store the match", it, "Recognition") }
            lookup.value = Lookup(result, null, isRunning = true)
            lookup.value = Lookup(result, findSong(result.title, result.artist), isRunning = false)
        }
}

/** Stops a recognition that is running and goes back to [RecognitionPhase.READY]. */
fun resetRecognition() {
    recognitionJob?.cancel()
    recognitionJob = null
    permissionDenied.value = false
    lookup.value = null
    MusicRecognizer.reset()
}

/** Earlier matches, newest first, as rows; they are not songs that can be played until [findRecognizedSong] has found one. */
fun recognitionHistory(): Flow<List<Item>> =
    if (sampleMode) {
        flowOf(emptyList())
    } else {
        SharedDependencies.database.recognitionHistory()
            .map { rows -> rows.map { it.toItem() } }
            .catch {
                Logger.w("Could not read the recognition history", it, "Recognition")
                emit(emptyList())
            }
    }

/** The song on YouTube Music for a row of [recognitionHistory], or null when the search finds none. */
@Throws(Throwable::class)
suspend fun findRecognizedSong(row: Item): Item? = findSong(row.title, row.artist.orEmpty())

@Throws(Throwable::class)
suspend fun clearRecognitionHistory() = SharedDependencies.database.clearRecognitionHistory()

/** The first song of the search Android opens for a match. */
private suspend fun findSong(title: String, artist: String): Item? =
    withContext(ioDispatcher) {
        YouTube.search("$title $artist", YouTube.SearchFilter.FILTER_SONG)
            .onFailure { if (it is CancellationException) throw it else Logger.w("Could not look up $title", it, "Recognition") }
            .getOrNull()
            ?.items
            ?.firstOrNull { it is SongItem }
            ?.toItem()
    }

private fun RecognitionHistory.toItem(): Item =
    Item("recognition:$id", ItemKind.OTHER, title, artist, coverArtUrl ?: coverArtHqUrl, false, artist = artist)
