@file:OptIn(ExperimentalForeignApi::class)

package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.constants.PauseSearchHistoryKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.appSupportDirectory
import com.metrolist.music.lyrics.LyricsUtils
import com.metrolist.music.lyrics.LyricsWithProvider
import com.metrolist.music.lyrics.YouTubeLyricsProvider
import com.metrolist.music.lyrics.YouTubeSubtitleLyricsProvider
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.PlayerTrack
import com.metrolist.music.playback.songStartOf
import com.metrolist.music.playback.toMediaMetadata
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.get
import com.metrolist.music.viewmodels.VersionKind
import com.metrolist.music.viewmodels.isCover
import com.metrolist.music.viewmodels.originalSongQuery
import com.metrolist.music.viewmodels.pickOriginal
import com.metrolist.music.viewmodels.versionKind
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import kotlin.math.abs

// The other versions of a song, and the original a cover takes its lyrics from.

data class SongVersions(
    /** The song itself unless it is a cover; null for a cover whose original was not found. */
    val original: Item?,
    /** The user named the original. */
    val isChosen: Boolean,
    val covers: List<Item>,
    /** The original artist's live, acoustic and other recordings. */
    val others: List<Item>,
)

/** Uploads and podcast episodes have no versions to look for. */
fun hasVersions(track: PlayerTrack): Boolean = track.metadata?.let { it.uploadEntityId == null && !it.isEpisode } ?: true

@Throws(Throwable::class)
suspend fun songVersions(track: PlayerTrack): SongVersions {
    val metadata = track.toMediaMetadata()
    val chosen = chosenOriginal(track.id)
    // A song inside a video is no item of its own to list or play.
    val item = itemOf(track).takeIf { songStartOf(track.id) == null }
    val original = originalOf(metadata) ?: item.takeIf { !isCover(track.title) }
    if (original == null) return SongVersions(null, isChosen = false, covers = listOfNotNull(item), others = emptyList())

    val title = LyricsUtils.cleanTitleForSearch(original.title).ifEmpty { original.title }
    val artists = original.artistNames
    val song = "$title ${artists.firstOrNull().orEmpty()}".trim()
    val answers = coroutineScope {
        listOf(
            "$song cover" to YouTube.SearchFilter.FILTER_SONG,
            "$song cover" to YouTube.SearchFilter.FILTER_VIDEO,
            song to YouTube.SearchFilter.FILTER_SONG,
            song to YouTube.SearchFilter.FILTER_VIDEO,
            "$song live" to YouTube.SearchFilter.FILTER_VIDEO,
        ).map { (query, filter) -> async { YouTube.search(query, filter) } }.awaitAll()
    }
    // Some of the searches are enough; none is a failure.
    if (answers.all { it.isFailure }) answers.first().getOrThrow()
    val found =
        answers.flatMap { it.getOrNull()?.items.orEmpty() }
            .filterIsInstance<SongItem>()
            .distinctBy { it.id }
            .filter { it.id != original.id && it.id != track.id }
            .groupBy { versionKind(it, original.title, artists) }
    val self = listOfNotNull(item).filter { it.id != original.id }
    return SongVersions(original, chosen != null, covers = self + found[VersionKind.COVER].orEmpty().toItems(), others = found[VersionKind.OTHER].orEmpty().toItems())
}

/**
 * Songs to name as the original, then videos: YouTube can leave the songs out altogether. Asked as the Search
 * tab asks, signed in unless the search history is paused.
 */
@Throws(Throwable::class)
suspend fun findOriginals(query: String): List<Item> {
    val recorded = !PlatformContext.INSTANCE.dataStore.get(PauseSearchHistoryKey, false)
    val answers = coroutineScope {
        listOf(YouTube.SearchFilter.FILTER_SONG, YouTube.SearchFilter.FILTER_VIDEO)
            .map { filter -> async { YouTube.search(query, filter, recordSearchHistory = recorded) } }
            .awaitAll()
    }
    if (answers.all { it.isFailure }) answers.first().getOrThrow()
    return answers.flatMap { it.getOrNull()?.items.orEmpty() }.filterIsInstance<SongItem>().distinctBy { it.id }.toItems()
}

/** Plays [item] now in the current song's place; the queue goes on after it, and Previous returns to the song before. */
fun playVersion(item: Item) {
    if (IosPlayer.state.value.current?.id == item.id) return
    playItemsNext(listOf(item))
    // With nothing playing, playNext has started it already.
    if (IosPlayer.state.value.current?.id != item.id) IosPlayer.next()
}

/** Names the original of [trackId], or leaves it to be found again (null), and looks its lyrics up anew unless the user wrote them. */
@Throws(Throwable::class)
suspend fun chooseOriginal(trackId: String, original: Item?) {
    saveChosen { if (original == null) it - trackId else it + (trackId to original) }
    if (SharedDependencies.database.lyrics(trackId).first()?.provider != "Manual") refetchLyrics(trackId)
}

/** The song [metadata] covers: the one the user named, else for a cover or a song inside a video the one its title names. */
internal suspend fun originalOf(metadata: MediaMetadata): Item? {
    chosenOriginal(metadata.id)?.let { return it }
    val inVideo = songStartOf(metadata.id) != null
    if (!inVideo && !isCover(metadata.title)) return null
    synchronized(lock) { lastFound?.takeIf { it.first == metadata.id } }?.let { return it.second }
    val uploaders = metadata.artists.map { it.name }
    // A video can be the original artist's own, so its uploader may be the one looked for.
    val artists = if (inVideo) emptyList() else uploaders
    val title = if (inVideo) "${metadata.title} - ${uploaders.joinToString()}" else metadata.title
    val query = originalSongQuery(metadata.title, artists)
    // Some originals, and in some countries all of them, are there only as videos.
    val found =
        listOf(YouTube.SearchFilter.FILTER_SONG, YouTube.SearchFilter.FILTER_VIDEO).firstNotNullOfOrNull { filter ->
            pickOriginal(title, artists, YouTube.search(query, filter).getOrThrow().items.filterIsInstance<SongItem>())
        }?.toItem()
    synchronized(lock) { lastFound = metadata.id to found }
    return found
}

/** The song to ask the lyrics providers for; the id stays the cover's, whose own subtitles fit it best. */
internal fun MediaMetadata.withSongOf(original: Item): MediaMetadata {
    val song = original.toMediaMetadata()
    return copy(title = song.title, artists = song.artists, duration = song.duration.takeIf { it > 0 } ?: -1, album = song.album)
}

/** A song inside a video under the names its line of the tracklist gives. */
internal fun MediaMetadata.withSongNames(): MediaMetadata {
    if (songStartOf(id) == null) return this
    val names = songNames(PlayerTrack(id, title, artists.joinToString { it.name }, thumbnailUrl))
    return copy(title = names.title, artists = listOf(MediaMetadata.Artist(null, names.artist)))
}

internal fun MediaMetadata.withNamesSwapped(): MediaMetadata =
    copy(title = artists.joinToString { it.name }, artists = listOf(MediaMetadata.Artist(null, title)))

/** [found] for the original, without its times when they cannot fit the cover. */
internal fun LyricsWithProvider.fittedTo(cover: MediaMetadata, original: Item): LyricsWithProvider {
    // YouTube's own come by the cover's id, which a song inside a video does not have.
    if (songStartOf(cover.id) == null && (provider == YouTubeLyricsProvider.name || provider == YouTubeSubtitleLyricsProvider.name)) return this
    val fits = cover.duration > 0 && original.durationSeconds > 0 && abs(cover.duration - original.durationSeconds) <= MAX_DURATION_DIFFERENCE
    return if (fits) this else copy(lyrics = lyricsPreview(lyrics))
}

/** In seconds; the lyrics offset can make up for as much. */
private const val MAX_DURATION_DIFFERENCE = 10

// The originals the user named, by the cover's id: a file in Application Support, like the recent searches.

private val lock = SynchronizedObject()
private val json = Json { ignoreUnknownKeys = true }
private val chosenPath get() = "${appSupportDirectory()}/cover_originals.json"
private var chosen: Map<String, Item>? = null

/** The last automatic answer, which the lyrics and the versions both ask for. */
private var lastFound: Pair<String, Item?>? = null

private fun storedChosen(): Map<String, Item> =
    chosen ?: runCatching {
        NSString.stringWithContentsOfFile(chosenPath, encoding = NSUTF8StringEncoding, error = null)
            ?.let { json.decodeFromString<Map<String, Item>>(it) }
    }.getOrNull().orEmpty().also { chosen = it }

private fun chosenOriginal(trackId: String): Item? = synchronized(lock) { storedChosen()[trackId] }

private fun saveChosen(change: (Map<String, Item>) -> Map<String, Item>) =
    synchronized(lock) {
        val changed = change(storedChosen())
        chosen = changed
        @Suppress("CAST_NEVER_SUCCEEDS")
        val saved = (json.encodeToString(changed) as NSString).writeToFile(chosenPath, atomically = true, encoding = NSUTF8StringEncoding, error = null)
        if (!saved) Logger.w("The chosen original could not be stored", tag = "Versions")
    }
