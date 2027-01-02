/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.playback.PlayerCacheInfo

class CachePlaylistViewModel(
    context: Context,
    database: MusicDatabase,
    playerCache: Cache,
) : ViewModel() {
    private val holder =
        CachePlaylistStateHolder(
            viewModelScope,
            context,
            database,
            object : PlayerCacheInfo {
                override fun isCached(songId: String, contentLength: Long) =
                    playerCache.isCached(songId, 0, contentLength)

                override fun contentLength(songId: String) =
                    ContentMetadata
                        .getContentLength(playerCache.getContentMetadata(songId))
                        .takeIf { it > 0L }

                override fun remove(songId: String) = playerCache.removeResource(songId)
            },
        )

    val cachedSongs = holder.cachedSongs

    fun removeSongFromCache(songId: String) = holder.removeSongFromCache(songId)

    fun removeSongsFromCache(songIds: Collection<String>) = holder.removeSongsFromCache(songIds)
}
