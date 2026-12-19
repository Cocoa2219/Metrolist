/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import com.metrolist.music.db.MusicDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn

class ArtistAlbumsStateHolder(
    scope: CoroutineScope,
    database: MusicDatabase,
    artistId: String,
) {
    val artist = database.artist(artistId)
        .stateIn(scope, SharingStarted.Lazily, null)

    val albums = database.artistAlbumsPreview(artistId)
        .stateIn(scope, SharingStarted.Lazily, emptyList())
}
