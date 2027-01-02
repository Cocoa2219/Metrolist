/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

class MoodAndGenresViewModel() : ViewModel() {
    val moodAndGenres = MoodAndGenresStateHolder(viewModelScope).moodAndGenres
}
