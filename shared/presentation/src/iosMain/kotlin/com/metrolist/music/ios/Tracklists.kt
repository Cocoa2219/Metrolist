@file:OptIn(ExperimentalForeignApi::class)

package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.music.core.appSupportDirectory
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.isSongInVideo
import com.metrolist.music.models.songInVideoId
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.IosPlayerController
import com.metrolist.music.playback.PlayerState
import com.metrolist.music.playback.PlayerTrack
import com.metrolist.music.playback.TracklistEntry
import com.metrolist.music.playback.parseTracklist
import com.metrolist.music.playback.parseWrittenTracklist
import com.metrolist.music.playback.toPlayerTrack
import com.metrolist.music.playback.toText
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

// Finds the songs inside the long video that plays and has the player split it, and keeps what the user wrote about them.

/** Shorter tracks are one song, unless the user wrote their songs down. */
private const val MIN_SECONDS = 600.0

enum class TracklistStatus { IDLE, LOADING, FAILED }

private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
private val mutableStatus = MutableStateFlow(TracklistStatus.IDLE)

/** Of the search for the playing video's songs. */
fun tracklistStatus(): StateFlow<TracklistStatus> = mutableStatus.asStateFlow()

/** Bumped to look again for the same video. */
private val attempts = MutableStateFlow(0)

/** What was found since launch, by video: the queue may have lost songs of it. */
private val found = mutableMapOf<String, List<TracklistEntry>>()

/** Whether [state]'s track is a whole video long enough to hold several songs. */
fun mayHoldSongs(state: PlayerState): Boolean {
    val track = state.current ?: return false
    val seconds = max(state.durationSeconds, track.durationSeconds)
    return !track.isInVideo && seconds >= MIN_SECONDS && track.metadata?.let { it.uploadEntityId == null && !it.isEpisode } != false
}

/** A long video whose [songs] songs are known, for the user to say whether it is split into them. */
data class SplitOffer(val videoId: String, val title: String, val songs: Int)

private val mutableOffer = MutableStateFlow<SplitOffer?>(null)

/** The question to ask about the playing video; null when there is none. It plays whole until it is answered. */
fun splitOffer(): StateFlow<SplitOffer?> = mutableOffer.asStateFlow()

/** What the user said about a video since launch, by its id. */
private val answers = mutableMapOf<String, Boolean>()

/** [remember] makes it the setting, for every video. */
fun answerSplit(offer: SplitOffer, split: Boolean, remember: Boolean) {
    answers[offer.videoId] = split
    mutableOffer.value = null
    if (remember) setText(TextSetting.LONG_VIDEOS, if (split) "SPLIT" else "KEEP")
    retry()
}

private fun retry() = attempts.update { it + 1 }

/** Follows the player for as long as the app runs, also behind the lock screen. */
internal fun startTracklists() {
    stored.value.videos.forEach { (id, video) -> IosPlayer.rememberVideo(video.toTrack(id)) }
    scope.launch {
        val playing = IosPlayer.state.map { it.current?.id to mayHoldSongs(it) }.distinctUntilChanged()
        val setting = settingsSnapshots().map { it.text(TextSetting.LONG_VIDEOS) }.distinctUntilChanged()
        combine(playing, setting, attempts) { (id, isLong), setting, _ -> Triple(id, isLong, setting) }.collectLatest { (id, isLong, setting) ->
            mutableStatus.value = TracklistStatus.IDLE
            mutableOffer.value = null
            // A Listen Together guest plays what the host's queue says.
            if (id == null || isSongInVideo(id) || IosPlayerController.shouldBlockPlaybackChanges?.invoke() == true) return@collectLatest
            val written = stored.value.written[id]
            // An empty one says that the video is one track.
            if (written != null) return@collectLatest split(id, written)
            val answer = answers[id] ?: when (setting) { "SPLIT" -> true; "KEEP" -> false; else -> null }
            if (!isLong || answer == false) return@collectLatest
            val entries = (found[id] ?: find(id)).ifEmpty { return@collectLatest }
            if (answer == true) split(id, entries) else mutableOffer.value = SplitOffer(id, IosPlayer.state.value.current?.title.orEmpty(), entries.size)
        }
    }
}

/** Once the video is open: until then its length may be unknown. */
private suspend fun split(id: String, entries: List<TracklistEntry>) {
    if (entries.isEmpty()) return
    IosPlayer.state.first { it.current?.id == id && !it.isLoading && it.durationSeconds > 0 }
    splitNow(id, entries)
}

private fun splitNow(id: String, entries: List<TracklistEntry>) {
    if (!IosPlayer.splitVideo(id, entries)) return
    val song = IosPlayer.state.value.queue.find { it.isInVideo && it.streamId == id } ?: IosPlayer.state.value.current ?: return
    val video = IosPlayer.videoOf(song).takeIf { it.id == id } ?: return
    store { it.copy(videos = it.videos + (id to StoredVideo(video.title, video.artist, video.artistId, video.artworkUrl, video.durationSeconds.toInt(), video.isVideo))) }
}

private suspend fun find(id: String): List<TracklistEntry> {
    mutableStatus.value = TracklistStatus.LOADING
    try {
        SharedDependencies.networkConnectivity.networkStatus.first { it }
        val seconds = IosPlayer.state.value.let { max(it.durationSeconds, it.current?.durationSeconds ?: 0.0) }.toInt()
        // Long descriptions are not read on the main thread.
        val entries =
            withContext(Dispatchers.Default) {
                YouTube.description(id).getOrThrow()?.let { parseTracklist(it, seconds) }
                    ?: YouTube.commentsPage(id).getOrThrow().comments
                        .mapNotNull { comment -> comment.properties?.content?.content?.let { parseTracklist(it, seconds) } }
                        .maxByOrNull { it.size }
            }.orEmpty()
        found[id] = entries
        mutableStatus.value = TracklistStatus.IDLE
        return entries
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w("Could not look for the songs of $id", e, "Tracklists")
        mutableStatus.value = TracklistStatus.FAILED
        return emptyList()
    }
}

/** The songs of [track]'s video as the editor shows them, a timed line each; empty when none are known. */
fun songsText(track: PlayerTrack): String {
    val id = track.streamId
    val known = stored.value.written[id] ?: found[id]
    if (!known.isNullOrEmpty()) return known.toText()
    // Restored with the queue: what it still has of them.
    return IosPlayer.state.value.queue
        .filter { it.isInVideo && it.streamId == id }
        .map { song -> TracklistEntry(song.startSeconds, (song.metadata?.artists.orEmpty().map { it.name } + song.title).joinToString(" - ")) }
        .distinctBy { it.startSeconds }
        .sortedBy { it.startSeconds }
        .toText()
}

/**
 * Splits [track]'s video by [text]; blank makes it one track. False, changing nothing, when no line has a time
 * and a title. A song with another title has its lyrics looked up anew.
 */
@Throws(Throwable::class)
suspend fun writeSongs(track: PlayerTrack, text: String): Boolean {
    val id = track.streamId
    val seconds = IosPlayer.videoOf(track).durationSeconds.toInt()
    val entries = parseWrittenTracklist(text, seconds)
    if (entries.isEmpty() && text.isNotBlank()) return false
    val before = parseWrittenTracklist(songsText(track), seconds).associate { it.startSeconds to it.title }
    store { it.copy(written = it.written + (id to entries)) }
    for (entry in entries) {
        if (before[entry.startSeconds].let { it != null && it != entry.title }) refetchLyrics(songInVideoId(id, entry.startSeconds))
    }
    splitAgain(id)
    return true
}

/** Drops what the user wrote about [track]'s video and splits it by the songs that are found again. */
fun detectSongs(track: PlayerTrack) {
    store { it.copy(written = it.written - track.streamId) }
    found -= track.streamId
    answers[track.streamId] = true
    splitAgain(track.streamId)
}

/** Puts [track]'s video back together for good; [detectSongs] or [writeSongs] split it again. */
fun playAsOneTrack(track: PlayerTrack) {
    store { it.copy(written = it.written + (track.streamId to emptyList())) }
    splitAgain(track.streamId)
}

private fun splitAgain(id: String) {
    IosPlayer.joinVideo(id)
    // One that waits in the queue is split here; the playing one, and one whose songs must be found, when it plays.
    if (IosPlayer.state.value.current?.streamId == id) retry() else stored.value.written[id]?.let { splitNow(id, it) }
}

// What the user wrote and the videos that were split, in a file in Application Support.

@Serializable
private data class StoredTracklists(
    val written: Map<String, List<TracklistEntry>> = emptyMap(),
    val videos: Map<String, StoredVideo> = emptyMap(),
)

/** What the songs of a video do not tell of it. */
@Serializable
private data class StoredVideo(val title: String, val channel: String?, val channelId: String?, val artworkUrl: String?, val seconds: Int, val isVideo: Boolean) {
    fun toTrack(id: String): PlayerTrack =
        MediaMetadata(
            id = id,
            title = title,
            artists = listOfNotNull(channel?.let { MediaMetadata.Artist(channelId, it) }),
            duration = seconds,
            thumbnailUrl = artworkUrl,
            musicVideoType = if (isVideo) "MUSIC_VIDEO_TYPE_UGC" else null,
        ).toPlayerTrack()
}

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
