/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.metrolist.music.db.MusicDatabase

class AccountViewModel(
    context: Context,
    database: MusicDatabase,
) : ViewModel() {
    private val holder = AccountStateHolder(viewModelScope, context, database)

    val playlists = holder.playlists
    val albums = holder.albums
    val artists = holder.artists
    val sePlaylist = holder.sePlaylist
    val rdpnPlaylist = holder.rdpnPlaylist
    val podcastPlaylists = holder.podcastPlaylists
    val podcastChannels = holder.podcastChannels
    val selectedContentType = holder.selectedContentType

    fun setSelectedContentType(contentType: AccountContentType) = holder.setSelectedContentType(contentType)
}
