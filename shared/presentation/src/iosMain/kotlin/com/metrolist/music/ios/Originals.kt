package com.metrolist.music.ios

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.lyrics.LyricsWithProvider
import com.metrolist.music.lyrics.YouTubeLyricsProvider
import com.metrolist.music.lyrics.YouTubeSubtitleLyricsProvider
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.isSongInVideo
import com.metrolist.music.playback.IosPlayer
import com.metrolist.music.playback.toPlayerTrack
import com.metrolist.music.viewmodels.isCover
import com.metrolist.music.viewmodels.originalSongQuery
import com.metrolist.music.viewmodels.pickOriginal
import kotlin.math.abs

// The original a cover, or a song inside a video, takes its lyrics from.

/** The song a cover or a song inside a video goes by, found from its title; null for any other. */
internal suspend fun originalOf(metadata: MediaMetadata): Item? {
    val inVideo = isSongInVideo(metadata.id)
    if (!inVideo && !isCover(metadata.title)) return null
    val names = metadata.artists.map { it.name }
    val artists = if (inVideo) emptyList() else names
    val line = if (inVideo) (names + metadata.title).joinToString(" - ") else metadata.title
    // The video's title or channel often names the artist its tracklist leaves out.
    val title = if (inVideo) IosPlayer.videoOf(metadata.toPlayerTrack()).let { "$line - ${it.title} - ${it.artist.orEmpty()}" } else line
    val query = originalSongQuery(line, artists)
    // Some originals, and in some countries all of them, are there only as videos.
    return listOf(YouTube.SearchFilter.FILTER_SONG, YouTube.SearchFilter.FILTER_VIDEO).firstNotNullOfOrNull { filter ->
        pickOriginal(title, artists, YouTube.search(query, filter).getOrThrow().items.filterIsInstance<SongItem>())
    }?.toItem()
}

/** The song to ask the lyrics providers for; the id stays a cover's, whose own subtitles fit it best. */
internal fun MediaMetadata.withSongOf(original: Item): MediaMetadata {
    val song = original.toMediaMetadata()
    return copy(id = if (isSongInVideo(id)) song.id else id, title = song.title, artists = song.artists, duration = song.duration.takeIf { it > 0 } ?: -1, album = song.album)
}

/** A song inside a video without the channel for its artist, who seldom is the one who performs it. */
internal fun MediaMetadata.withPerformer(): MediaMetadata =
    if (isSongInVideo(id) && IosPlayer.performerOf(toPlayerTrack()) == null) copy(artists = emptyList()) else this

internal fun MediaMetadata.withNamesSwapped(): MediaMetadata =
    copy(title = artists.joinToString { it.name }, artists = listOf(MediaMetadata.Artist(null, title)))

/** [found] for the original, without its times when they cannot fit the cover. */
internal fun LyricsWithProvider.fittedTo(cover: MediaMetadata, original: Item): LyricsWithProvider {
    // YouTube's own come by the cover's id, which a song inside a video does not have.
    if (!isSongInVideo(cover.id) && (provider == YouTubeLyricsProvider.name || provider == YouTubeSubtitleLyricsProvider.name)) return this
    val fits = cover.duration > 0 && original.durationSeconds > 0 && abs(cover.duration - original.durationSeconds) <= MAX_DURATION_DIFFERENCE
    return if (fits) this else copy(lyrics = lyricsPreview(lyrics))
}

/** In seconds; the lyrics offset can make up for as much. */
private const val MAX_DURATION_DIFFERENCE = 10
