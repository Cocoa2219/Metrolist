/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.lyrics.LyricsHelper
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.utils.NetworkConnectivityObserver

class LyricsMenuViewModel(
    lyricsHelper: LyricsHelper,
    val database: MusicDatabase,
    networkConnectivity: NetworkConnectivityObserver,
) : ViewModel() {
    private val holder = LyricsMenuStateHolder(viewModelScope, lyricsHelper, database, networkConnectivity)

    val results = holder.results
    val isLoading = holder.isLoading
    val isNetworkAvailable = holder.isNetworkAvailable

    fun search(
        mediaId: String,
        title: String,
        artist: String,
        duration: Int,
        album: String? = null,
        isrc: String? = null,
    ) = holder.search(mediaId, title, artist, duration, album, isrc)

    fun cancelSearch() = holder.cancelSearch()

    fun refetchLyrics(
        mediaMetadata: MediaMetadata,
        lyricsEntity: LyricsEntity?,
    ) = holder.refetchLyrics(mediaMetadata, lyricsEntity)
}
