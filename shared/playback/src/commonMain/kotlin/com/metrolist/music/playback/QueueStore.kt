/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.models.PersistPlayerState
import com.metrolist.music.models.PersistQueue

const val PERSISTENT_QUEUE_FILE = "persistent_queue.data"
const val PERSISTENT_AUTOMIX_FILE = "persistent_automix.data"
const val PERSISTENT_QUEUE_SECTIONS_FILE = "persistent_queue_sections.data"
const val PERSISTENT_PLAYER_STATE_FILE = "persistent_player_state.data"

/**
 * Persists the play queue across restarts. The load functions return null when nothing was saved
 * and throw when the saved data cannot be read; the save functions throw on failure.
 */
interface QueueStore {
    fun loadQueue(): PersistQueue?

    fun loadAutomix(): PersistQueue?

    fun loadQueueSections(): IntArray?

    fun loadPlayerState(): PersistPlayerState?

    fun saveQueue(queue: PersistQueue)

    fun saveAutomix(automix: PersistQueue)

    fun saveQueueSections(sections: IntArray)

    fun savePlayerState(state: PersistPlayerState)

    fun clear()
}
