/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import com.metrolist.music.core.LruCache
import com.metrolist.music.core.ioDispatcher
import com.metrolist.innertube.YouTube
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import co.touchlab.kermit.Logger

data class EnglishSongName(val title: String, val artist: String, val album: String?)

/**
 * Apple's catalog lists most K-pop and J-pop under English titles and artists, which YouTube Music
 * also has. Sources searching that catalog retry with them, so they are fetched once per song.
 */
object EnglishSongNames {
    private const val MAX_ENTRIES = 32
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val lookups = LruCache<String, Deferred<EnglishSongName?>>(MAX_ENTRIES)

    /** The English names, or null when YouTube Music has none that differ from [title] and [artist]. */
    suspend fun get(videoId: String, title: String, artist: String): EnglishSongName? {
        val lookup = run {
            lookups.getOrPut(videoId) {
                scope.async(start = CoroutineStart.LAZY) {
                    YouTube.englishSong(videoId)
                        .onFailure { Logger.w("English lookup failed for $videoId", it, "EnglishSongNames") }
                        .getOrNull()?.let { song ->
                        EnglishSongName(
                            LyricsUtils.cleanTitleForSearch(song.title),
                            song.artists.joinToString { it.name },
                            song.album?.name,
                        )
                    }
                }
            }
        }
        val english = lookup.await()
        Logger.d(
            if (english == null) "No English names for $videoId"
            else "English names for $videoId: '${english.title}' by '${english.artist}' (album='${english.album}')", tag = "EnglishSongNames")
        return english?.takeUnless { it.title == title && it.artist == artist }
    }
}
