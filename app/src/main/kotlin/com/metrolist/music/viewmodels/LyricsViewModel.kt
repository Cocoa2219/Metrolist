/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

class LyricsViewModel() : ViewModel() {
    private val holder = LyricsStateHolder(viewModelScope)

    val lines = holder.lines
    val mergedLyricsList = holder.mergedLyricsList

    fun processLyrics(
        lyrics: String?,
        enabledLanguages: List<String>,
        romanizeCyrillicByLine: Boolean,
        showIntervalIndicator: Boolean
    ) = holder.processLyrics(lyrics, enabledLanguages, romanizeCyrillicByLine, showIntervalIndicator)
}
