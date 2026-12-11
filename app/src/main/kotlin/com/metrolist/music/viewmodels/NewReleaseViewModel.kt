/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase

class NewReleaseViewModel(
    val context: Context,
    database: MusicDatabase,
) : ViewModel() {
    private val holder = NewReleaseStateHolder(viewModelScope, context, database)

    val newReleaseAlbums = holder.newReleaseAlbums
}
