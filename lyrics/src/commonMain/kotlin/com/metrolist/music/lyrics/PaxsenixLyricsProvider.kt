/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.lyrics

import com.metrolist.music.core.PlatformContext
import com.metrolist.paxsenix.Paxsenix
import com.metrolist.paxsenix.ResultFilter
import co.touchlab.kermit.Logger

object PaxsenixLyricsProvider : LyricsProvider {
    private const val TAG = "PaxsenixProvider"
    
    override val name = "Paxsenix"

    override suspend fun getLyrics(
        context: PlatformContext,
        id: String,
        title: String,
        artist: String,
        duration: Int,
        album: String?,
    ): Result<String> {
        Logger.d("getLyrics called: title='$title', artist='$artist', duration=$duration", tag = TAG)
        
        try {
            Paxsenix.init(context)
            // Apple's catalog often lists K-pop and J-pop under English names.
            val result = Paxsenix.getLyrics(title, artist, duration, album, context.resultFilter(title))
                .recoverCatching { error ->
                    if (!context.lyricsSearchOptions().englishNames) throw error
                    val english = EnglishSongNames.get(id, title, artist) ?: throw error
                    Paxsenix.getLyrics(
                        english.title, english.artist, duration, english.album ?: album, context.resultFilter(english.title),
                    ).getOrThrow()
                }

            result.onSuccess { lyrics ->
                Logger.i("Success! Got ${lyrics.length} chars of lyrics", tag = TAG)
            }.onFailure { e ->
                Logger.e("Failed to get lyrics", e, TAG)
            }
            
            return result
        } catch (e: Exception) {
            Logger.e("Exception in getLyrics", e, TAG)
            return Result.failure(e)
        }
    }

    override suspend fun getAllLyrics(
        context: PlatformContext,
        id: String,
        title: String,
        artist: String,
        duration: Int,
        album: String?,
        callback: (String) -> Unit,
    ) {
        Logger.d("getAllLyrics called", tag = TAG)
        try {
            Paxsenix.init(context)
            Paxsenix.getAllLyrics(title, artist, duration, album, callback, context.resultFilter(title))
        } catch (e: Exception) {
            Logger.e("Error fetching lyrics from Paxsenix", e, TAG)
            callback("")
        }
    }

    private fun PlatformContext.resultFilter(title: String): ResultFilter {
        val rules = matchRules(name)
        return ResultFilter(
            requireDuration = rules.duration.required,
            toleranceSeconds = rules.duration.toleranceSeconds,
            exactTitle = rules.exactTitle,
            matchArtist = rules.matchArtist,
            rejectsTitle = { rules.rejectsVersion(title, it) },
        )
    }
}
