package com.metrolist.music.viewmodels

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.lyrics.LyricsHelper
import com.metrolist.music.lyrics.LyricsUtils
import com.metrolist.music.lyrics.LyricsWithProvider
import com.metrolist.music.lyrics.YouTubeLyricsProvider
import com.metrolist.music.lyrics.YouTubeSubtitleLyricsProvider
import com.metrolist.music.lyrics.isTtml
import com.metrolist.music.lyrics.lyricsTextLooksSynced
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.isSongInVideo
import com.metrolist.music.models.toMediaMetadata
import kotlin.math.abs

// The original a cover, or a song inside a video, takes its lyrics from.

/** The lyrics of [metadata]; of its original for a cover or a song inside [video], whose artists are then only who performs it. */
suspend fun LyricsHelper.getSongLyrics(metadata: MediaMetadata, video: MediaMetadata): LyricsWithProvider {
    val original = originalOf(metadata, video)
    if (original != null) return getLyrics(metadata.withSongOf(original)).fittedTo(metadata, original)
    val first = getLyrics(metadata)
    // "Title - Artist" is as common in tracklists as "Artist - Title".
    val mayBeSwapped = first.lyrics == LyricsEntity.LYRICS_NOT_FOUND && isSongInVideo(metadata.id) && metadata.artists.isNotEmpty()
    return if (mayBeSwapped) getLyrics(metadata.withNamesSwapped()) else first
}

/** The song a cover or a song inside [video] goes by, found from its title; null for any other. */
private suspend fun originalOf(metadata: MediaMetadata, video: MediaMetadata): SongItem? {
    val inVideo = isSongInVideo(metadata.id)
    if (!inVideo && !isCover(metadata.title)) return null
    val names = metadata.artists.map { it.name }
    val artists = if (inVideo) emptyList() else names
    val line = if (inVideo) (names + metadata.title).joinToString(" - ") else metadata.title
    // The video's title or channel often names the artist its tracklist leaves out.
    val title = if (inVideo) "$line - ${video.title} - ${video.artists.joinToString { it.name }}" else line
    val query = originalSongQuery(line, artists)
    // Some originals, and in some countries all of them, are there only as videos.
    return listOf(YouTube.SearchFilter.FILTER_SONG, YouTube.SearchFilter.FILTER_VIDEO).firstNotNullOfOrNull { filter ->
        pickOriginal(title, artists, YouTube.search(query, filter).getOrThrow().items.filterIsInstance<SongItem>())
    }
}

/** The song to ask the lyrics providers for; the id stays a cover's, whose own subtitles fit it best. */
private fun MediaMetadata.withSongOf(original: SongItem): MediaMetadata {
    val song = original.toMediaMetadata()
    return copy(id = if (isSongInVideo(id)) song.id else id, title = song.title, artists = song.artists, duration = song.duration.takeIf { it > 0 } ?: -1, album = song.album)
}

private fun MediaMetadata.withNamesSwapped(): MediaMetadata =
    copy(title = artists.joinToString { it.name }, artists = listOf(MediaMetadata.Artist(null, title)))

/** What was found for [original], without its times when they cannot fit the cover. */
private fun LyricsWithProvider.fittedTo(cover: MediaMetadata, original: SongItem): LyricsWithProvider {
    // YouTube's own come by the cover's id, which a song inside a video does not have.
    if (!isSongInVideo(cover.id) && (provider == YouTubeLyricsProvider.name || provider == YouTubeSubtitleLyricsProvider.name)) return this
    val seconds = original.duration ?: 0
    val fits = cover.duration > 0 && seconds > 0 && abs(cover.duration - seconds) <= MAX_DURATION_DIFFERENCE
    return if (fits) this else copy(lyrics = lyricsPreview(lyrics))
}

/** In seconds; the lyrics offset can make up for as much. */
private const val MAX_DURATION_DIFFERENCE = 10

internal fun lyricsPreview(lyrics: String): String =
    if (isTtml(lyrics) || lyricsTextLooksSynced(lyrics)) LyricsUtils.parseLyrics(lyrics).joinToString("\n") { it.text } else lyrics
