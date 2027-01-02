package com.metrolist.music.playback

import com.metrolist.music.core.localDateTimeOfEpochMillisUtc
import com.metrolist.music.core.toEpochMillisUtc
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.PersistPlayerState
import com.metrolist.music.models.PersistQueue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

// The JSON form of the persisted queue, for platforms without Java serialization. The queue type is
// not stored: PersistQueue.toQueue() restores every type as a plain list.

fun PersistQueue.toJson(): String =
    buildJsonObject {
        put("title", title)
        put("mediaItemIndex", mediaItemIndex)
        put("position", position)
        put("items", buildJsonArray { items.forEach { add(it.toJsonObject()) } })
    }.toString()

fun persistQueueOfJson(json: String): PersistQueue {
    val root = Json.parseToJsonElement(json).jsonObject
    return PersistQueue(
        title = root.string("title"),
        items = root.getValue("items").jsonArray.map { it.jsonObject.toMediaMetadata() },
        mediaItemIndex = root.getValue("mediaItemIndex").jsonPrimitive.int,
        position = root.getValue("position").jsonPrimitive.long,
    )
}

fun PersistPlayerState.toJson(): String =
    buildJsonObject {
        put("playWhenReady", playWhenReady)
        put("repeatMode", repeatMode)
        put("shuffleModeEnabled", shuffleModeEnabled)
        put("volume", volume)
        put("currentPosition", currentPosition)
        put("currentMediaItemIndex", currentMediaItemIndex)
        put("playbackState", playbackState)
        put("timestamp", timestamp)
    }.toString()

fun persistPlayerStateOfJson(json: String): PersistPlayerState {
    val root = Json.parseToJsonElement(json).jsonObject
    fun primitive(key: String) = root.getValue(key).jsonPrimitive
    return PersistPlayerState(
        playWhenReady = primitive("playWhenReady").boolean,
        repeatMode = primitive("repeatMode").int,
        shuffleModeEnabled = primitive("shuffleModeEnabled").boolean,
        volume = primitive("volume").float,
        currentPosition = primitive("currentPosition").long,
        currentMediaItemIndex = primitive("currentMediaItemIndex").int,
        playbackState = primitive("playbackState").int,
        timestamp = primitive("timestamp").long,
    )
}

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

private fun JsonObject.boolean(key: String): Boolean = (get(key) as? JsonPrimitive)?.booleanOrNull ?: false

private fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject

private fun MediaMetadata.toJsonObject(): JsonElement =
    buildJsonObject {
        put("id", id)
        put("title", title)
        put(
            "artists",
            buildJsonArray {
                artists.forEach { artist ->
                    add(
                        buildJsonObject {
                            put("id", artist.id)
                            put("name", artist.name)
                        },
                    )
                }
            },
        )
        put("duration", duration)
        put("thumbnailUrl", thumbnailUrl)
        put(
            "album",
            album?.let {
                buildJsonObject {
                    put("id", it.id)
                    put("title", it.title)
                }
            } ?: JsonNull,
        )
        put("setVideoId", setVideoId)
        put("musicVideoType", musicVideoType)
        put("explicit", explicit)
        put("liked", liked)
        put("likedDate", likedDate?.toEpochMillisUtc())
        put("inLibrary", inLibrary?.toEpochMillisUtc())
        put("libraryAddToken", libraryAddToken)
        put("libraryRemoveToken", libraryRemoveToken)
        put("suggestedBy", suggestedBy)
        put("isEpisode", isEpisode)
        put("uploadEntityId", uploadEntityId)
    }

private fun JsonObject.toMediaMetadata(): MediaMetadata {
    fun date(key: String) = (get(key) as? JsonPrimitive)?.longOrNull?.let(::localDateTimeOfEpochMillisUtc)
    return MediaMetadata(
        id = getValue("id").jsonPrimitive.content,
        title = getValue("title").jsonPrimitive.content,
        artists =
            (get("artists") as? JsonArray).orEmpty().map {
                MediaMetadata.Artist(id = it.jsonObject.string("id"), name = it.jsonObject.string("name").orEmpty())
            },
        duration = getValue("duration").jsonPrimitive.int,
        thumbnailUrl = string("thumbnailUrl"),
        album = obj("album")?.let { MediaMetadata.Album(id = it.string("id").orEmpty(), title = it.string("title").orEmpty()) },
        setVideoId = string("setVideoId"),
        musicVideoType = string("musicVideoType"),
        explicit = boolean("explicit"),
        liked = boolean("liked"),
        likedDate = date("likedDate"),
        inLibrary = date("inLibrary"),
        libraryAddToken = string("libraryAddToken"),
        libraryRemoveToken = string("libraryRemoveToken"),
        suggestedBy = string("suggestedBy"),
        isEpisode = boolean("isEpisode"),
        uploadEntityId = string("uploadEntityId"),
    )
}
