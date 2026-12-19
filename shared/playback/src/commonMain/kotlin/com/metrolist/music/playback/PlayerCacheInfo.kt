/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

/** What the Cache Playlist needs to know about the player's on-disk stream cache. */
interface PlayerCacheInfo {
    fun isCached(songId: String, contentLength: Long): Boolean

    /** Length recorded by the cache itself, or null when it does not know one. */
    fun contentLength(songId: String): Long?

    fun remove(songId: String)
}
