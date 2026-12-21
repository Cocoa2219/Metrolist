package com.metrolist.music.playback

import com.metrolist.music.core.appSupportDirectory
import com.metrolist.music.models.PersistPlayerState
import com.metrolist.music.models.PersistQueue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/** JSON files in [directory], by default Application Support. */
class IosQueueStore(
    private val directory: String = appSupportDirectory(),
) : QueueStore {
    override fun loadQueue(): PersistQueue? = read(PERSISTENT_QUEUE_FILE)?.let(::persistQueueOfJson)

    override fun loadAutomix(): PersistQueue? = read(PERSISTENT_AUTOMIX_FILE)?.let(::persistQueueOfJson)

    override fun loadQueueSections(): IntArray? =
        read(PERSISTENT_QUEUE_SECTIONS_FILE)?.let { text ->
            Json.parseToJsonElement(text).jsonArray.map { it.jsonPrimitive.int }.toIntArray()
        }

    override fun loadPlayerState(): PersistPlayerState? = read(PERSISTENT_PLAYER_STATE_FILE)?.let(::persistPlayerStateOfJson)

    override fun saveQueue(queue: PersistQueue) = write(PERSISTENT_QUEUE_FILE, queue.toJson())

    override fun saveAutomix(automix: PersistQueue) = write(PERSISTENT_AUTOMIX_FILE, automix.toJson())

    override fun saveQueueSections(sections: IntArray) =
        write(PERSISTENT_QUEUE_SECTIONS_FILE, JsonArray(sections.map(::JsonPrimitive)).toString())

    override fun savePlayerState(state: PersistPlayerState) = write(PERSISTENT_PLAYER_STATE_FILE, state.toJson())

    override fun clear() {
        listOf(PERSISTENT_QUEUE_FILE, PERSISTENT_AUTOMIX_FILE, PERSISTENT_PLAYER_STATE_FILE, PERSISTENT_QUEUE_SECTIONS_FILE)
            .forEach { NSFileManager.defaultManager.removeItemAtPath(path(it), error = null) }
    }

    private fun path(name: String) = "$directory/${name.removeSuffix(".data")}.json"

    private fun read(name: String): String? {
        val path = path(name)
        if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return null
        return checkNotNull(NSString.stringWithContentsOfFile(path, encoding = NSUTF8StringEncoding, error = null)) { "Cannot read $path" }
    }

    private fun write(name: String, text: String) {
        @Suppress("CAST_NEVER_SUCCEEDS")
        val written = (text as NSString).writeToFile(path(name), atomically = true, encoding = NSUTF8StringEncoding, error = null)
        check(written) { "Cannot write ${path(name)}" }
    }
}
