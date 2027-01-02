package com.metrolist.music.playback.alarm

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

data class MusicAlarmEntry(
    val id: String,
    val enabled: Boolean,
    val hour: Int,
    val minute: Int,
    val playlistId: String,
    val randomSong: Boolean,
    val nextTriggerAt: Long = -1L
)

@OptIn(ExperimentalUuidApi::class)
fun newAlarmId(): String = Uuid.random().toString()

/** The next moment, in epoch milliseconds, at which the device's wall clock reads [hour]:[minute]. */
expect fun nextTriggerMillis(hour: Int, minute: Int): Long

// The stored entries were written by org.json, whose reader also accepts unquoted and string-typed values.
private val alarmJson = Json { isLenient = true }

fun serializeAlarms(entries: List<MusicAlarmEntry>): String =
    buildJsonArray {
        entries.forEach { entry ->
            add(
                buildJsonObject {
                    put("id", entry.id)
                    put("enabled", entry.enabled)
                    put("hour", entry.hour)
                    put("minute", entry.minute)
                    put("playlistId", entry.playlistId)
                    put("randomSong", entry.randomSong)
                    put("nextTriggerAt", entry.nextTriggerAt)
                },
            )
        }
    }.toString()

fun parseAlarms(raw: String): List<MusicAlarmEntry>? {
    val array = runCatching { alarmJson.parseToJsonElement(raw) as JsonArray }.getOrElse { return null }
    return array.mapNotNull { item ->
        if (item !is JsonObject) return@mapNotNull null
        fun primitive(key: String) = item[key] as? JsonPrimitive
        fun long(key: String) = primitive(key)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
        MusicAlarmEntry(
            id = primitive("id")?.contentOrNull.orEmpty().ifBlank { newAlarmId() },
            enabled = primitive("enabled")?.booleanOrNull ?: true,
            hour = (long("hour")?.toInt() ?: 7).coerceIn(0, 23),
            minute = (long("minute")?.toInt() ?: 0).coerceIn(0, 59),
            playlistId = primitive("playlistId")?.contentOrNull.orEmpty(),
            randomSong = primitive("randomSong")?.booleanOrNull ?: false,
            nextTriggerAt = long("nextTriggerAt") ?: -1L,
        )
    }
}
