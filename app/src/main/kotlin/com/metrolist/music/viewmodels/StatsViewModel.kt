/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.R
import com.metrolist.music.db.MusicDatabase

class StatsViewModel(
    private val context: Context,
    val database: MusicDatabase,
) : ViewModel() {
    private val holder = StatsStateHolder(viewModelScope, context, database)

    val selectedOption = holder.selectedOption
    val indexChips = holder.indexChips
    val mostPlayedSongsStats = holder.mostPlayedSongsStats
    val mostPlayedSongs = holder.mostPlayedSongs
    val mostPlayedArtists = holder.mostPlayedArtists
    val mostPlayedAlbums = holder.mostPlayedAlbums
    val firstEvent = holder.firstEvent
    val selectedArtists = holder.selectedArtists
    val filteredSongs = holder.filteredSongs
    val filteredArtists = holder.filteredArtists
    val filteredAlbums = holder.filteredAlbums
    val weeklyMostPlaylist = holder.weeklyMostPlaylist
    val monthlyMostPlaylist = holder.monthlyMostPlaylist
    val recapPlaylists = holder.recapPlaylists

    fun transferSongStats(fromSongId: String, toSongId: String, onDone: (() -> Unit)? = null) =
        holder.transferSongStats(
            fromSongId,
            toSongId,
            context.getString(R.string.weekly_most_playlist_name),
            context.getString(R.string.monthly_most_playlist_name),
            onDone,
        )

    fun syncMostPlaylistsIfNeeded(force: Boolean = false) =
        holder.syncMostPlaylistsIfNeeded(
            context.getString(R.string.weekly_most_playlist_name),
            context.getString(R.string.monthly_most_playlist_name),
            force,
        )
}
