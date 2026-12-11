/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import com.metrolist.music.db.entities.LyricsEntity.Companion.LYRICS_NOT_FOUND
import com.metrolist.music.lyrics.LyricsEntry
import com.metrolist.music.lyrics.LyricsUtils
import com.metrolist.music.lyrics.isTtml
import com.metrolist.music.ui.component.LyricsListItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val timestampRegex = Regex("\\[\\d{1,2}:\\d{2}")

class LyricsStateHolder(private val scope: CoroutineScope) {
    private var processJob: kotlinx.coroutines.Job? = null

    private val _lines = MutableStateFlow<List<LyricsEntry>>(emptyList())
    val lines: StateFlow<List<LyricsEntry>> = _lines.asStateFlow()

    private val _mergedLyricsList = MutableStateFlow<List<LyricsListItem>>(emptyList())
    val mergedLyricsList: StateFlow<List<LyricsListItem>> = _mergedLyricsList.asStateFlow()

    fun processLyrics(
        lyrics: String?,
        enabledLanguages: List<String>,
        romanizeCyrillicByLine: Boolean,
        showIntervalIndicator: Boolean
    ) {
        processJob?.cancel()
        processJob = scope.launch {
            val processedLines = withContext(Dispatchers.Default) {
                parseLyricsEntries(lyrics)
            }
            
            _lines.value = processedLines
            _mergedLyricsList.value = mergeLyricsList(processedLines, showIntervalIndicator)

            // Romanize in the background after the UI has been updated
            if (lyrics != null && lyrics != LYRICS_NOT_FOUND && enabledLanguages.isNotEmpty()) {
                launch(Dispatchers.Default) {
                    // TTML markup and translations would skew language detection.
                    val detectionText = if (isTtml(lyrics)) processedLines.joinToString("\n") { it.text } else lyrics
                    processedLines.forEach { entry ->
                        if (entry == LyricsEntry.HEAD_LYRICS_ENTRY) return@forEach
                        entry.romanizedTextFlow.value = LyricsUtils.romanize(
                            text = detectionText,
                            line = entry.text,
                            enabledLanguages = enabledLanguages,
                            romanizeCyrillicByLine = romanizeCyrillicByLine,
                            preferred = entry.sourceRomanization,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The lines of stored [lyrics]. Synced ones start with [LyricsEntry.HEAD_LYRICS_ENTRY]; plain text
 * becomes lines with made-up, increasing times.
 */
internal fun parseLyricsEntries(lyrics: String?): List<LyricsEntry> =
    if (lyrics == null || lyrics == LYRICS_NOT_FOUND) {
        emptyList()
    } else {
        val isLrc = isTtml(lyrics) || timestampRegex.containsMatchIn(lyrics)
        val parsedLines = if (isLrc) LyricsUtils.parseLyrics(lyrics) else emptyList()

        if (parsedLines.isNotEmpty()) {
            listOf(LyricsEntry.HEAD_LYRICS_ENTRY) + parsedLines
        } else {
            // Fallback for unsynced or invalid LRC
            val baseTime = 1000000L
            lyrics.lines()
                .filter { it.isNotBlank() && !timestampRegex.containsMatchIn(it) }
                .mapIndexed { index, line ->
                    LyricsEntry(baseTime + index, line)
                }
        }
    }

internal fun mergeLyricsList(lines: List<LyricsEntry>, showIntervalIndicator: Boolean): List<LyricsListItem> {
    val result = mutableListOf<LyricsListItem>()
    lines.forEachIndexed { i, entry ->
        if (entry.text.isNotBlank()) {
            result.add(LyricsListItem.Line(i, entry))
        }
        if (showIntervalIndicator && i < lines.size - 1) {
            val nextStart = lines[i + 1].time
            val currentEnd = if (!entry.words.isNullOrEmpty()) {
                (entry.words.orEmpty().last().endTime * 1000).toLong()
            } else if (entry.text.isBlank()) {
                entry.time
            } else {
                null
            }

            if (currentEnd != null && currentEnd < nextStart) {
                val gap = nextStart - currentEnd
                if (gap > 4000L) {
                    result.add(LyricsListItem.Indicator(i, gap, currentEnd, nextStart, lines[i + 1].agent))
                }
            }
        }
    }
    return result
}
