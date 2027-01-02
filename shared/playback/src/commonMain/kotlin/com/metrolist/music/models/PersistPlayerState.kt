/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.models

import com.metrolist.music.core.JvmSerializable
import com.metrolist.music.core.currentTimeMillis

data class PersistPlayerState(
    val playWhenReady: Boolean,
    val repeatMode: Int,
    val shuffleModeEnabled: Boolean,
    val volume: Float,
    val currentPosition: Long,
    val currentMediaItemIndex: Int,
    val playbackState: Int,
    val timestamp: Long = currentTimeMillis()
) : JvmSerializable {
    // Pinned to the value computed for the released class; see PersistQueue.
    companion object {
        private const val serialVersionUID = 7679990162732123562L
    }
}
