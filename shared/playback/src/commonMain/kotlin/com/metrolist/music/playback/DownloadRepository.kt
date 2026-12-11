/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.models.MediaMetadata
import kotlinx.coroutines.flow.StateFlow

enum class DownloadState {
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    STOPPED,
    FAILED,
    REMOVING,
}

interface DownloadRepository {
    val states: StateFlow<Map<String, DownloadState>>

    fun download(mediaMetadata: MediaMetadata)

    fun remove(songId: String)
}
