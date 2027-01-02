/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase

class LocalSearchViewModel(
    context: Context,
    database: MusicDatabase,
) : ViewModel() {
    private val holder = LocalSearchStateHolder(viewModelScope, context, database)

    val query = holder.query
    val filter = holder.filter
    val result = holder.result
}
