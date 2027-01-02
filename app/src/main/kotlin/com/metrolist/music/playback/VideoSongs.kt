/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import android.util.AtomicFile
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import com.metrolist.music.extensions.mediaItems
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.lyrics.LyricsHelper
import com.metrolist.music.lyrics.LyricsWithProvider
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.isSongInVideo
import com.metrolist.music.models.songInVideoId
import com.metrolist.music.models.songStartOf
import com.metrolist.music.models.youTubeId
import com.metrolist.music.playback.queues.QueueSection
import com.metrolist.music.playback.queues.playbackOrder
import com.metrolist.music.playback.queues.queueSection
import com.metrolist.music.playback.queues.withQueueSection
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.safeDataStoreEdit
import com.metrolist.music.viewmodels.getSongLyrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import timber.log.Timber
import java.io.File

/** A long video whose [songs] songs are known, for the user to say whether it is split into them. */
data class SplitOffer(
    val videoId: String,
    val title: String,
    val songs: Int,
)

/**
 * Finds the songs inside the long video that plays, puts them in its place in the queue as items that clip the
 * video's stream, and keeps what the user wrote about them. To be used on the main thread.
 */
class VideoSongs(
    private val service: MusicService,
    private val scope: CoroutineScope,
) {
    private data class Playing(
        val id: String? = null,
        val seconds: Int = 0,
        val isReady: Boolean = false,
        val mayHoldSongs: Boolean = false,
        val queueHasSongs: Boolean = false,
    )

    private val playing = MutableStateFlow(Playing())

    /** Bumped to look again for the same video. */
    private val attempts = MutableStateFlow(0)

    /** What was found since launch, and what the user answered, by video. */
    private val found = mutableMapOf<String, List<TracklistEntry>>()
    private val answers = mutableMapOf<String, Boolean>()

    private val file by lazy { AtomicFile(File(service.filesDir, "tracklists.json")) }
    private val stored by lazy {
        MutableStateFlow(runCatching { StoredTracklists.ofJson(file.readFully().decodeToString()) }.getOrElse { StoredTracklists() })
    }

    private val mutableOffer = MutableStateFlow<SplitOffer?>(null)

    /** The question to ask about the playing video, which plays whole until it is answered. */
    val offer: StateFlow<SplitOffer?> = mutableOffer.asStateFlow()

    /** The video whose songs the player lets the user edit. */
    val editing = MutableStateFlow<MediaMetadata?>(null)

    /** [playsWhole] while something that knows whole videos only, such as Cast or Listen Together, follows the queue. */
    fun start(playsWhole: Flow<Boolean>) {
        scope.launch {
            combine(
                playing.map { it.copy(seconds = 0, isReady = false) }.distinctUntilChanged(),
                service.dataStore.data.map { it[LongVideosKey] }.distinctUntilChanged(),
                attempts,
                playsWhole.distinctUntilChanged(),
                service.remotePlayer,
            ) { playing, setting, _, whole, remote ->
                suspend {
                    mutableOffer.value = null
                    when {
                        remote != null -> Unit
                        whole -> if (playing.queueHasSongs) joinAll()
                        else -> playing.id?.takeUnless(::isSongInVideo)?.let { follow(it, playing.mayHoldSongs, setting) }
                    }
                }
            }.collectLatest { it() }
        }
    }

    private suspend fun follow(
        id: String,
        mayHoldSongs: Boolean,
        setting: String?,
    ) {
        // An empty one says that the video is one track.
        stored.value.written[id]?.let { return splitOnceReady(id, it) }
        val answer =
            answers[id] ?: when (setting) {
                "SPLIT" -> true
                "KEEP" -> false
                else -> null
            }
        if (!mayHoldSongs || answer == false) return
        val entries = (found[id] ?: find(id)).ifEmpty { return }
        if (answer == true) {
            splitOnceReady(id, entries)
        } else {
            mutableOffer.value = SplitOffer(id, service.player.currentMediaItem?.metadata?.title.orEmpty(), entries.size)
        }
    }

    private suspend fun find(id: String): List<TracklistEntry> {
        service.connectivityObserver.networkStatus.first { it }
        return try {
            withContext(Dispatchers.Default) { findTracklist(id, playing.value.seconds) }.also { found[id] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Could not look for the songs of $id")
            emptyList()
        }
    }

    /** Until then the video's length may be unknown. */
    private suspend fun splitOnceReady(
        id: String,
        entries: List<TracklistEntry>,
    ) {
        if (entries.isEmpty()) return
        playing.first { it.id == id && it.isReady && it.seconds > 0 }
        split(id, entries)
    }

    fun onPlayerChanged() {
        val player = service.player
        val metadata = player.currentMediaItem?.metadata
        val seconds = maxOf(metadata?.duration ?: 0, if (player.duration == C.TIME_UNSET) 0 else (player.duration / 1000).toInt())
        playing.value =
            Playing(
                id = metadata?.id,
                seconds = seconds,
                isReady = player.playbackState == Player.STATE_READY,
                mayHoldSongs = metadata != null && mayHoldSongs(metadata, seconds),
                queueHasSongs = player.mediaItems.any { isSongInVideo(it.mediaId) },
            )
    }

    /** Whether [metadata] is a whole video long enough to hold several songs. */
    fun mayHoldSongs(
        metadata: MediaMetadata,
        seconds: Int = metadata.duration,
    ): Boolean = !isSongInVideo(metadata.id) && seconds >= MIN_SECONDS && metadata.uploadEntityId == null && !metadata.isEpisode

    /** [remember] makes it the setting, for every video. */
    fun answer(
        offer: SplitOffer,
        split: Boolean,
        remember: Boolean,
    ) {
        answers[offer.videoId] = split
        mutableOffer.value = null
        if (remember) scope.launch { service.safeDataStoreEdit { it[LongVideosKey] = if (split) "SPLIT" else "KEEP" } }
        attempts.update { it + 1 }
    }

    /** The video a song is in; any other track itself. */
    fun videoOf(metadata: MediaMetadata): MediaMetadata {
        if (!isSongInVideo(metadata.id)) return metadata
        val id = youTubeId(metadata.id)
        return stored.value.videos[id]?.toMediaMetadata(id) ?: metadata.toPlayerTrack().videoOfSong().toMediaMetadata()
    }

    /** Whether the artist is who performs the song and not merely the channel of the video it is in. */
    fun hasPerformer(metadata: MediaMetadata): Boolean =
        !isSongInVideo(metadata.id) || metadata.artists.isNotEmpty() && metadata.artists.map { it.name } != videoOf(metadata).artists.map { it.name }

    /** The line under the title of a song inside a video: the video, and its channel when the artist is someone else. */
    fun videoLine(metadata: MediaMetadata): String? {
        if (!isSongInVideo(metadata.id)) return null
        val video = videoOf(metadata)
        return (listOf(video.title) + if (hasPerformer(metadata)) video.artists.map { it.name } else emptyList()).joinToString(" · ")
    }

    /** [queue] with each run of songs of one video as that video, for what knows whole videos only. */
    fun whole(queue: List<MediaMetadata>): List<MediaMetadata> =
        queue
            .filterIndexed { index, song ->
                val before = queue.getOrNull(index - 1)
                before == null || !isSongInVideo(song.id) || !isSongInVideo(before.id) || youTubeId(song.id) != youTubeId(before.id)
            }.map(::videoOf)

    suspend fun lyrics(
        helper: LyricsHelper,
        metadata: MediaMetadata,
    ): LyricsWithProvider {
        if (!isSongInVideo(metadata.id)) return helper.getLyrics(metadata)
        return helper.getSongLyrics(if (hasPerformer(metadata)) metadata else metadata.copy(artists = emptyList()), videoOf(metadata))
    }

    /** Seeks to [positionMs] of the whole video the playing song is in. */
    fun seekInVideo(positionMs: Long) {
        val player = service.player
        val current = player.currentMediaItem?.mediaId ?: return
        if (!isSongInVideo(current)) return player.seekTo(positionMs)

        fun MediaItem.holds(): Boolean {
            val start = startMs
            return youTubeId(mediaId) == youTubeId(current) && positionMs >= start && positionMs < start + (metadata?.duration ?: 0) * 1000L
        }
        val index = player.currentMediaItemIndex.takeIf { player.getMediaItemAt(it).holds() } ?: player.mediaItems.indexOfFirst { it.holds() }
        if (index >= 0) player.seekTo(index, positionMs - player.getMediaItemAt(index).startMs)
    }

    // The editor

    /** The songs of [video] as the editor shows them, a timed line each; empty when none are known. */
    fun songsText(video: MediaMetadata): String {
        val known = stored.value.written[video.id] ?: found[video.id]
        if (!known.isNullOrEmpty()) return known.toText()
        // Restored with the queue: what it still has of them.
        return service.player.mediaItems
            .filter { it.isPartOf(video.id) }
            .mapNotNull { it.metadata }
            .map { song -> TracklistEntry(songStartOf(song.id) ?: 0, (song.artists.map { it.name } + song.title).joinToString(" - ")) }
            .distinctBy { it.startSeconds }
            .sortedBy { it.startSeconds }
            .toText()
    }

    /**
     * Splits [video] by [text]; blank makes it one track. False, changing nothing, when no line has a time and a
     * title. A song with another title has its lyrics looked up anew.
     */
    fun write(
        video: MediaMetadata,
        text: String,
    ): Boolean {
        val entries = parseWrittenTracklist(text, video.duration)
        if (entries.isEmpty() && text.isNotBlank()) return false
        val before = parseWrittenTracklist(songsText(video), video.duration).associate { it.startSeconds to it.title }
        store { it.copy(written = it.written + (video.id to entries)) }
        val renamed = entries.filter { entry -> before[entry.startSeconds].let { it != null && it != entry.title } }
        if (renamed.isNotEmpty()) {
            service.database.query {
                renamed.forEach { entry -> lyrics(songInVideoId(video.id, entry.startSeconds)).first()?.let { delete(it) } }
            }
        }
        splitAgain(video.id)
        return true
    }

    /** Drops what the user wrote about the video and splits it by the songs that are found again. */
    fun detect(videoId: String) {
        store { it.copy(written = it.written - videoId) }
        found -= videoId
        answers[videoId] = true
        splitAgain(videoId)
    }

    /** Puts the video back together for good; [detect] or [write] split it again. */
    fun playAsOneTrack(videoId: String) {
        store { it.copy(written = it.written + (videoId to emptyList())) }
        splitAgain(videoId)
    }

    private fun splitAgain(videoId: String) {
        join(videoId)
        // One that waits in the queue is split here; the playing one, and one whose songs must be found, when it plays.
        if (service.player.currentMediaItem?.mediaId == videoId) attempts.update { it + 1 } else stored.value.written[videoId]?.let { split(videoId, it) }
    }

    // The queue

    private fun split(
        videoId: String,
        entries: List<TracklistEntry>,
    ) {
        val player = service.player
        val isPlaying = player.currentMediaItem?.mediaId == videoId
        val at = if (isPlaying) player.currentMediaItemIndex else player.mediaItems.indexOfFirst { it.mediaId == videoId }
        if (at < 0 || entries.isEmpty()) return
        val item = player.getMediaItemAt(at)
        val metadata = item.metadata ?: return
        val seconds = if (isPlaying) playing.value.seconds else metadata.duration
        if (seconds <= 0) return
        store {
            val channel = metadata.artists.firstOrNull()
            it.copy(
                videos = it.videos + (videoId to StoredVideo(metadata.title, channel?.name, channel?.id, metadata.thumbnailUrl, seconds, metadata.isVideoSong)),
            )
        }
        // What plays is no longer queued, and neither are the songs after it.
        val section = if (isPlaying) QueueSection.NONE else item.queueSection
        val songs = entries.toSongs(metadata.toPlayerTrack(), seconds.toDouble()).map { it.toMediaMetadata().toMediaItem().withQueueSection(section) }
        if (!isPlaying) return replace(at, songs)
        // Before the first song the first is taken to play.
        val position = player.currentPosition
        val song = songs.indexOfLast { it.startMs <= position }.coerceAtLeast(0)
        replace(at, songs, song, (position - songs[song].startMs).coerceAtLeast(0))
    }

    private fun joinAll() =
        service.player.mediaItems
            .filter { isSongInVideo(it.mediaId) }
            .map { youTubeId(it.mediaId) }
            .distinct()
            .forEach(::join)

    private fun join(videoId: String) {
        val player = service.player
        val parts = player.mediaItems.filter { it.isPartOf(videoId) }
        if (parts.isEmpty()) return
        val isPlaying = player.currentMediaItem?.isPartOf(videoId) == true
        val at = if (isPlaying) player.currentMediaItemIndex else player.mediaItems.indexOfFirst { it.isPartOf(videoId) }
        val item = player.getMediaItemAt(at)
        val known = item.metadata?.let(::videoOf) ?: return
        // A video known from its songs only ends with the last of them.
        val end = parts.maxOf { it.startMs / 1000 + (it.metadata?.duration ?: 0) }.toInt()
        val video = (if (known.duration > 0) known else known.copy(duration = end)).toMediaItem().withQueueSection(item.queueSection)
        player.joinItems(video, player.currentPosition + item.startMs) { it.isPartOf(videoId) }
        service.userQueueVersion.value++
    }

    private fun replace(
        at: Int,
        items: List<MediaItem>,
        playing: Int? = null,
        positionMs: Long = 0,
    ) {
        service.player.replaceItem(at, items, playing, positionMs)
        service.userQueueVersion.value++
    }

    private val MediaItem.startMs: Long get() = (songStartOf(mediaId) ?: 0) * 1000L

    private fun MediaItem.isPartOf(videoId: String): Boolean = isSongInVideo(mediaId) && youTubeId(mediaId) == videoId

    private fun store(change: (StoredTracklists) -> StoredTracklists) {
        stored.update(change)
        scope.launch(Dispatchers.IO) {
            synchronized(file) {
                runCatching {
                    val output = file.startWrite()
                    output.write(stored.value.toJson().encodeToByteArray())
                    file.finishWrite(output)
                }.onFailure { Timber.tag(TAG).w(it, "The tracklists could not be stored") }
            }
        }
    }

    private companion object {
        const val TAG = "VideoSongs"

        /** Shorter tracks are one song, unless the user wrote their songs down. */
        const val MIN_SECONDS = 600
    }
}

/**
 * Puts [items] in the place of the one at [at], in the shuffled order too; the one of them at [playing], if any, plays on
 * from [positionMs].
 *
 * Nothing before the item that plays on may be added or removed after the seek: the player reports all of this as one
 * batch of events, in which PlaybackStatsListener takes an index that changed for a finished song and throws.
 */
internal fun ExoPlayer.replaceItem(
    at: Int,
    items: List<MediaItem>,
    playing: Int? = null,
    positionMs: Long = 0,
) {
    val before = if (shuffleModeEnabled) playbackOrder() else null
    val replaced = currentTimeline.getWindow(at, Timeline.Window()).uid
    val ahead = if (playing == null) 0 else playing + 1
    addMediaItems(at + 1, items.drop(ahead))
    addMediaItems(at, items.take(ahead))
    // The player would scatter them.
    before?.let {
        val order = it.flatMap { index -> if (index < at) listOf(index) else if (index == at) (at..at + items.size).toList() else listOf(index + items.size) }
        setShuffleOrder(DefaultShuffleOrder(order.toIntArray(), System.currentTimeMillis()))
    }
    if (playing != null) seekTo(at + playing, positionMs)
    // Listeners may have rearranged the queue at the seek.
    (0 until mediaItemCount).firstOrNull { currentTimeline.getWindow(it, Timeline.Window()).uid == replaced }?.let(::removeMediaItem)
}

/** Puts [video] in the place of the items that are [isPart] of it: of the playing one, going on from [positionMs], or else of the first. */
internal fun ExoPlayer.joinItems(
    video: MediaItem,
    positionMs: Long,
    isPart: (MediaItem) -> Boolean,
) {
    val isPlaying = currentMediaItem?.let(isPart) == true
    val kept = if (isPlaying) currentMediaItemIndex else mediaItems.indexOfFirst(isPart)
    if (kept < 0) return
    var at = kept
    for (index in mediaItemCount - 1 downTo 0) {
        if (index == kept || !isPart(getMediaItemAt(index))) continue
        removeMediaItem(index)
        if (index < kept) at--
    }
    replaceItem(at, listOf(video), if (isPlaying) 0 else null, positionMs)
}
