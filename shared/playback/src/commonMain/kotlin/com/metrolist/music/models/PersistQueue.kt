/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.models

import com.metrolist.music.core.JvmSerializable

// The serialVersionUIDs in this file are the ones the JVM computed for the released classes, which
// the persisted queue files and backups carry. Never change them.
data class PersistQueue(
    val title: String?,
    val items: List<MediaMetadata>,
    val mediaItemIndex: Int,
    val position: Long,
    val queueType: QueueType = QueueType.LIST,
    val queueData: QueueData? = null,
) : JvmSerializable {
    companion object {
        private const val serialVersionUID = -8948321821791932325L
    }
}

sealed class QueueType : JvmSerializable {
    companion object {
        private const val serialVersionUID = -2601797453040631130L
    }

    object LIST : QueueType() {
        private const val serialVersionUID = -1435047597210485984L
    }

    object YOUTUBE : QueueType() {
        private const val serialVersionUID = 5539714439827264288L
    }

    object YOUTUBE_ALBUM_RADIO : QueueType() {
        private const val serialVersionUID = 349609078790210584L
    }

    object LOCAL_ALBUM_RADIO : QueueType() {
        private const val serialVersionUID = -3158935391735159171L
    }
}

sealed class QueueData : JvmSerializable {
    companion object {
        private const val serialVersionUID = -1384077986412396008L
    }

    data class YouTubeData(
        val endpoint: String,
        val continuation: String? = null
    ) : QueueData() {
        companion object {
            private const val serialVersionUID = -4099223806612293677L
        }
    }

    data class YouTubeAlbumRadioData(
        val playlistId: String,
        val albumSongCount: Int = 0,
        val continuation: String? = null,
        val firstTimeLoaded: Boolean = false
    ) : QueueData() {
        companion object {
            private const val serialVersionUID = -3555181971872078186L
        }
    }

    data class LocalAlbumRadioData(
        val albumId: String,
        val startIndex: Int = 0,
        val playlistId: String? = null,
        val continuation: String? = null,
        val firstTimeLoaded: Boolean = false
    ) : QueueData() {
        companion object {
            private const val serialVersionUID = 3321196511497849619L
        }
    }
}
