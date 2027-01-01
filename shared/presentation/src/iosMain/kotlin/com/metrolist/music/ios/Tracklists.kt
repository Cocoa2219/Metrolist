@file:OptIn(ExperimentalForeignApi::class)

package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.music.core.appSupportDirectory
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.PlayerState
import com.metrolist.music.playback.PlayerTrack
import com.metrolist.music.playback.Tracklist
import com.metrolist.music.playback.TracklistEntry
import com.metrolist.music.playback.parseTracklist
import com.metrolist.music.playback.parseWrittenTracklist
import com.metrolist.music.playback.songStartOf
import com.metrolist.music.playback.toText
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import kotlin.math.max

// Finds the songs inside the long video that plays, and keeps what the user wrote about them.

/** Shorter tracks are one song, unless the user wrote a tracklist. */
private const val MIN_SECONDS = 600.0

enum class TracklistStatus { IDLE, LOADING, FAILED }

private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
private val mutableStatus = MutableStateFlow(TracklistStatus.IDLE)

/** Of the search for the playing video's tracklist, which itself is [IosPlayer.tracklist]. */
fun tracklistStatus(): StateFlow<TracklistStatus> = mutableStatus.asStateFlow()

/** Bumped to look again for the same video. */
private val attempts = MutableStateFlow(0)

/** Whether [state]'s track is long enough to be looked at. */
fun mayHaveTracklist(state: PlayerState): Boolean {
    val track = state.current ?: return false
    return state.seconds >= MIN_SECONDS && track.metadata?.let { it.uploadEntityId == null && !it.isEpisode } != false
}

private val PlayerState.seconds: Double get() = max(durationSeconds, current?.durationSeconds ?: 0.0)

/** Follows the player for as long as the app runs, so that the lock screen has the songs too. */
internal fun startTracklists() {
    scope.launch {
        val playing = IosPlayer.state.map { it.current?.id to mayHaveTracklist(it) }.distinctUntilChanged()
        combine(playing, attempts) { (id, isLong), _ -> id to isLong }.collectLatest { (id, isLong) ->
            if (IosPlayer.tracklist.value?.trackId != id) IosPlayer.showTracklist(null)
            mutableStatus.value = TracklistStatus.IDLE
            val written = id?.let { stored.value.written[it] }
            when {
                id == null -> Unit
                // An empty one says that the video has none.
                written != null -> IosPlayer.showTracklist(Tracklist(id, written, isManual = true).takeIf { written.isNotEmpty() })
                isLong -> find(id)
                else -> IosPlayer.showTracklist(null)
            }
        }
    }
}

private suspend fun find(id: String) {
    mutableStatus.value = TracklistStatus.LOADING
    try {
        SharedDependencies.networkConnectivity.networkStatus.first { it }
        val seconds = IosPlayer.state.value.seconds.toInt()
        // Long descriptions are not read on the main thread.
        val entries =
            withContext(Dispatchers.Default) {
                YouTube.description(id).getOrThrow()?.let { parseTracklist(it, seconds) }
                    ?: YouTube.commentsPage(id).getOrThrow().comments
                        .mapNotNull { comment -> comment.properties?.content?.content?.let { parseTracklist(it, seconds) } }
                        .maxByOrNull { it.size }
            }
        IosPlayer.showTracklist(entries?.let { Tracklist(id, it) })
        mutableStatus.value = TracklistStatus.IDLE
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w("Could not look for the tracklist of $id", e, "Tracklists")
        mutableStatus.value = TracklistStatus.FAILED
    }
}

/** Looks again for the playing video, also after a failure. */
fun retryTracklist() = attempts.update { it + 1 }

fun tracklistText(tracklist: Tracklist): String = tracklist.entries.toText()

/**
 * Makes [text] the tracklist of [trackId]; blank says that the video has none. False, changing nothing, when no
 * line has a time and a title. Songs whose title changed have their lyrics looked up anew.
 */
@Throws(Throwable::class)
suspend fun writeTracklist(trackId: String, text: String): Boolean {
    val state = IosPlayer.state.value
    val seconds = if (state.current?.id == trackId) state.seconds.toInt() else 0
    val entries = parseWrittenTracklist(text, seconds)
    if (entries.isEmpty() && text.isNotBlank()) return false
    val before = IosPlayer.tracklist.value?.takeIf { it.trackId == trackId }?.entries.orEmpty().associate { it.startSeconds to it.title }
    store { it.copy(written = it.written + (trackId to entries)) }
    for (entry in entries) {
        if (before[entry.startSeconds].let { it != null && it != entry.title }) refetchLyrics("$trackId#${entry.startSeconds}")
    }
    retryTracklist()
    return true
}

/** Drops what the user wrote for [trackId] and looks for its tracklist again. */
fun detectTracklist(trackId: String) {
    store { it.copy(written = it.written - trackId) }
    IosPlayer.showTracklist(null)
    retryTracklist()
}

/** The playing song with [id] inside the playing video. */
internal fun songInVideo(id: String): PlayerTrack? {
    val state = IosPlayer.state.value
    val video = state.current ?: return null
    val tracklist = IosPlayer.tracklist.value?.takeIf { it.trackId == video.id } ?: return null
    val index = tracklist.entries.indexOfFirst { it.startSeconds == songStartOf(id) }
    return tracklist.song(index, video, state.seconds)?.takeIf { it.id == id }
}

data class SongNames(val title: String, val artist: String)

/** What to search lyrics for: a line of a tracklist mostly reads "Artist - Title". */
fun songNames(track: PlayerTrack): SongNames {
    val parts = if (songStartOf(track.id) != null) track.title.split(" - ", " – ", " — ", limit = 2) else emptyList()
    return if (parts.size == 2) SongNames(parts[1].trim(), parts[0].trim()) else SongNames(track.title, track.artist.orEmpty())
}

// What the user wrote, in a file in Application Support. The offsets are of songs inside videos, which have no row in the database.

@Serializable
private data class StoredTracklists(
    val written: Map<String, List<TracklistEntry>> = emptyMap(),
    val lyricsOffsets: Map<String, Int> = emptyMap(),
)

private val json = Json { ignoreUnknownKeys = true }
private val path get() = "${appSupportDirectory()}/tracklists.json"

private val stored by lazy {
    MutableStateFlow(
        runCatching {
            NSString.stringWithContentsOfFile(path, encoding = NSUTF8StringEncoding, error = null)?.let { json.decodeFromString<StoredTracklists>(it) }
        }.getOrNull() ?: StoredTracklists(),
    )
}

private fun store(change: (StoredTracklists) -> StoredTracklists) {
    stored.update(change)
    @Suppress("CAST_NEVER_SUCCEEDS")
    val saved = (json.encodeToString(stored.value) as NSString).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    if (!saved) Logger.w("The tracklists could not be stored", tag = "Tracklists")
}

internal fun songLyricsOffset(id: String): Flow<Int> = stored.map { it.lyricsOffsets[id] ?: 0 }.distinctUntilChanged()

internal fun setSongLyricsOffset(id: String, offsetMs: Int) = store { it.copy(lyricsOffsets = it.lyricsOffsets + (id to offsetMs)) }
