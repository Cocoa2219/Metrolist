/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import co.touchlab.kermit.Logger
import com.metrolist.innertube.utils.parseCookieString
import com.metrolist.innertube.utils.sha1
import com.metrolist.music.core.currentTimeMillis
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.db.entities.SongEntity
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class BackupPreviewInfo(
    val hasAuthData: Boolean = false,
    val accountName: String? = null,
    val accountEmail: String? = null,
    val accountImageUrl: String? = null,
    val cookie: String? = null,
)

data class CsvImportState(
    val previewRows: List<List<String>> = emptyList(),
    val artistColumnIndex: Int = 0,
    val titleColumnIndex: Int = 1,
    val urlColumnIndex: Int = -1,
    val hasHeader: Boolean = true,
)

data class ConvertedSongLog(
    val title: String,
    val artists: String,
)

suspend fun fetchAccountInfoFromBackup(cookie: String): BackupPreviewInfo? {
    return runCatching {
        // Parse cookie to get SAPISID for auth header
        val cookieMap = parseCookieString(cookie)
        val sapisid = cookieMap["SAPISID"] ?: return@runCatching null

        // Generate SAPISIDHASH auth header
        val origin = "https://music.youtube.com"
        val currentTime = currentTimeMillis() / 1000
        val sapisidHash = sha1("$currentTime $sapisid $origin")
        val authHeader = "SAPISIDHASH ${currentTime}_$sapisidHash"

        // A bare client: the request must carry the backup's cookie, not the signed-in session's.
        val responseBody = HttpClient().use { client ->
            client.post("https://music.youtube.com/youtubei/v1/account/account_menu?prettyPrint=false") {
                contentType(ContentType.Application.Json)
                setBody("""{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20240101.01.00"}}}""")
                header("Cookie", cookie)
                header("Authorization", authHeader)
                header("Origin", origin)
                header("Referer", "$origin/")
                header("X-Origin", origin)
                header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
            }.bodyAsText()
        }

        // Parse the JSON response
        val json = Json { ignoreUnknownKeys = true }
        val jsonResponse = json.parseToJsonElement(responseBody).jsonObject

        // Navigate to activeAccountHeaderRenderer
        val header = jsonResponse["actions"]
            ?.jsonArray?.getOrNull(0)
            ?.jsonObject?.get("openPopupAction")
            ?.jsonObject?.get("popup")
            ?.jsonObject?.get("multiPageMenuRenderer")
            ?.jsonObject?.get("header")
            ?.jsonObject?.get("activeAccountHeaderRenderer")
            ?.jsonObject

        if (header != null) {
            val name = header["accountName"]
                ?.jsonObject?.get("runs")
                ?.jsonArray?.getOrNull(0)
                ?.jsonObject?.get("text")
                ?.jsonPrimitive?.content

            val email = header["email"]
                ?.jsonObject?.get("runs")
                ?.jsonArray?.getOrNull(0)
                ?.jsonObject?.get("text")
                ?.jsonPrimitive?.content

            val thumbnailUrl = header["accountPhoto"]
                ?.jsonObject?.get("thumbnails")
                ?.jsonArray?.getOrNull(0)
                ?.jsonObject?.get("url")
                ?.jsonPrimitive?.content

            if (name != null) {
                BackupPreviewInfo(
                    hasAuthData = true,
                    accountName = name,
                    accountEmail = email,
                    accountImageUrl = thumbnailUrl,
                    cookie = cookie,
                )
            } else null
        } else null
    }.getOrElse {
        Logger.withTag("BACKUP_PREVIEW").e(it) { "Failed to fetch account info from backup" }
        null
    }
}

fun previewCsv(lines: List<String>): CsvImportState =
    CsvImportState(
        previewRows = lines.take(6).map { parseCsvLine(it) },
        hasHeader = lines.isNotEmpty() && lines[0].contains(","),
    )

fun parseCsvPlaylist(
    lines: List<String>,
    columnMapping: CsvImportState,
    onProgress: (Int) -> Unit = {},
    onLogUpdate: (List<ConvertedSongLog>) -> Unit = {},
): ArrayList<Song> {
    val songs = arrayListOf<Song>()
    val recentLogs = mutableListOf<ConvertedSongLog>()
    val startIndex = if (columnMapping.hasHeader) 1 else 0
    val totalLines = lines.size - startIndex

    lines.drop(startIndex).forEachIndexed { index, line ->
        val parts = parseCsvLine(line)

        if (parts.isNotEmpty()) {
            if (columnMapping.artistColumnIndex < parts.size && columnMapping.titleColumnIndex < parts.size) {
                val title = parts[columnMapping.titleColumnIndex].trim()
                val artistStr = parts[columnMapping.artistColumnIndex].trim()

                if (title.isNotEmpty() && artistStr.isNotEmpty()) {
                    val artists = artistStr.split(";", ",").map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .map { ArtistEntity(id = "", name = it) }

                    val mockSong = Song(
                        song = SongEntity(
                            id = "",
                            title = title,
                        ),
                        artists = artists,
                    )
                    songs.add(mockSong)

                    val logEntry = ConvertedSongLog(
                        title = title,
                        artists = artists.joinToString(", ") { it.name },
                    )
                    recentLogs.add(0, logEntry)
                    if (recentLogs.size > 3) {
                        recentLogs.removeAt(recentLogs.size - 1)
                    }
                    onLogUpdate(recentLogs.toList())
                }
            }
        }

        val progress = ((index + 1) * 100) / totalLines
        onProgress(progress)
    }
    return songs
}

fun parseCsvLine(line: String): List<String> {
    val result = mutableListOf<String>()
    var current = StringBuilder()
    var inQuotes = false

    for (char in line) {
        when {
            char == '"' -> inQuotes = !inQuotes
            char == ',' && !inQuotes -> {
                result.add(current.toString())
                current = StringBuilder()
            }
            else -> current.append(char)
        }
    }
    result.add(current.toString())
    return result.map { it.trim().trim('"') }
}

fun parseM3uPlaylist(lines: List<String>): ArrayList<Song> {
    val songs = ArrayList<Song>()
    if (lines.isNotEmpty() && lines.first().startsWith("#EXTM3U")) {
        lines.forEach { rawLine ->
            if (rawLine.startsWith("#EXTINF:")) {
                val artists =
                    rawLine.substringAfter("#EXTINF:").substringAfter(',').substringBefore(" - ").split(';')
                val title = rawLine.substringAfter("#EXTINF:").substringAfter(',').substringAfter(" - ")

                val mockSong = Song(
                    song = SongEntity(
                        id = "",
                        title = title,
                    ),
                    artists = artists.map { ArtistEntity("", it) },
                )
                songs.add(mockSong)
            }
        }
    }
    return songs
}
