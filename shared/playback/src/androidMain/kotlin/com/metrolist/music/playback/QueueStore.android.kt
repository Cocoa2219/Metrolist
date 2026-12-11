/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.models.PersistPlayerState
import com.metrolist.music.models.PersistQueue
import java.io.File
import java.io.ObjectInputStream
import java.io.ObjectOutputStream

/** Java-serialized files in [filesDir]; the format must stay readable by older app versions' backups. */
class AndroidQueueStore(
    private val filesDir: File,
) : QueueStore {
    override fun loadQueue(): PersistQueue? = read(PERSISTENT_QUEUE_FILE) as PersistQueue?

    override fun loadAutomix(): PersistQueue? = read(PERSISTENT_AUTOMIX_FILE) as PersistQueue?

    override fun loadQueueSections(): IntArray? = read(PERSISTENT_QUEUE_SECTIONS_FILE) as IntArray?

    override fun loadPlayerState(): PersistPlayerState? = read(PERSISTENT_PLAYER_STATE_FILE) as PersistPlayerState?

    override fun saveQueue(queue: PersistQueue) = write(PERSISTENT_QUEUE_FILE, queue)

    override fun saveAutomix(automix: PersistQueue) = write(PERSISTENT_AUTOMIX_FILE, automix)

    override fun saveQueueSections(sections: IntArray) = write(PERSISTENT_QUEUE_SECTIONS_FILE, sections)

    override fun savePlayerState(state: PersistPlayerState) = write(PERSISTENT_PLAYER_STATE_FILE, state)

    override fun clear() {
        listOf(
            PERSISTENT_QUEUE_FILE,
            PERSISTENT_AUTOMIX_FILE,
            PERSISTENT_PLAYER_STATE_FILE,
            PERSISTENT_QUEUE_SECTIONS_FILE,
        ).forEach { runCatching { filesDir.resolve(it).delete() } }
    }

    private fun read(name: String): Any? {
        val file = filesDir.resolve(name)
        if (!file.exists()) return null
        return file.inputStream().use { fis ->
            ObjectInputStream(fis).use { it.readObject() }
        }
    }

    private fun write(
        name: String,
        value: Any,
    ) {
        filesDir.resolve(name).outputStream().use { fos ->
            ObjectOutputStream(fos).use { it.writeObject(value) }
        }
    }
}
