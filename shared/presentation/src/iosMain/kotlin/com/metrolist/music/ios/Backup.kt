package com.metrolist.music.ios

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import co.touchlab.kermit.Logger
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.music.constants.AccountChannelHandleKey
import com.metrolist.music.constants.AccountEmailKey
import com.metrolist.music.constants.AccountNameKey
import com.metrolist.music.constants.DataSyncIdKey
import com.metrolist.music.constants.DeeplApiKey
import com.metrolist.music.constants.DiscordAvatarKey
import com.metrolist.music.constants.DiscordNameKey
import com.metrolist.music.constants.DiscordUsernameKey
import com.metrolist.music.constants.InnerTubeAuthUserKey
import com.metrolist.music.constants.InnerTubeCookieKey
import com.metrolist.music.constants.LastFMSessionKey
import com.metrolist.music.constants.LastFMUsernameKey
import com.metrolist.music.constants.ListenTogetherIsHostKey
import com.metrolist.music.constants.ListenTogetherRoomCodeKey
import com.metrolist.music.constants.ListenTogetherSessionTokenKey
import com.metrolist.music.constants.ListenTogetherUserIdKey
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.constants.ProxyPasswordKey
import com.metrolist.music.constants.VisitorDataKey
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.appSupportDirectory
import com.metrolist.music.core.crc32
import com.metrolist.music.core.currentTimeMillis
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.db.InternalDatabase
import com.metrolist.music.db.copyDatabase
import com.metrolist.music.db.databaseVersion
import com.metrolist.music.db.entities.Song
import com.metrolist.music.playback.IosQueueStore
import com.metrolist.music.utils.ArtistNameAliases
import com.metrolist.music.utils.dataStore
import com.metrolist.music.viewmodels.CsvImportState
import com.metrolist.music.viewmodels.parseCsvLine
import com.metrolist.music.viewmodels.parseCsvPlaylist
import com.metrolist.music.viewmodels.parseM3uPlaylist
import com.metrolist.music.viewmodels.previewCsv
import io.ktor.http.decodeURLQueryComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.openZip
import okio.use
import platform.Foundation.NSTemporaryDirectory

// Backups in Android's format: a zip with the Room database, the DataStore settings file and the
// artist name aliases, under the names Android's BackupRestoreViewModel writes and reads.

private const val SETTINGS_FILE = "settings.preferences_pb"
private const val READY_MARKER = "ready"

private val files = FileSystem.SYSTEM
private fun supportFile(name: String): Path = "${appSupportDirectory()}/$name".toPath()
private val pendingDirectory: Path get() = supportFile("restore_pending")
private val safetyDirectory: Path get() = supportFile("restore_safety")

/** The sign-ins, API keys and session state a backup leaves out unless the account is included. */
private val accountKeys: List<Preferences.Key<*>> =
    listOf(
        InnerTubeCookieKey, VisitorDataKey, DataSyncIdKey, InnerTubeAuthUserKey, AccountNameKey, AccountEmailKey,
        AccountChannelHandleKey, LastFMSessionKey, LastFMUsernameKey, ListenTogetherSessionTokenKey, ListenTogetherUserIdKey,
        ListenTogetherRoomCodeKey, ListenTogetherIsHostKey, ProxyPasswordKey, OpenRouterApiKey, DeeplApiKey, DiscordUsernameKey,
        DiscordNameKey, DiscordAvatarKey,
    )

private fun temporaryDirectory(prefix: String): Path =
    "${NSTemporaryDirectory()}$prefix-${currentTimeMillis()}".toPath().also { files.createDirectories(it) }

/**
 * Writes a backup to a new temporary folder and returns the file's path; the caller deletes the
 * folder once the file is saved. No downloads or cache.
 */
@Throws(Throwable::class)
suspend fun writeBackup(includeAccount: Boolean): String =
    withContext(ioDispatcher) {
        val directory = temporaryDirectory("backup")
        try {
            val database = directory / InternalDatabase.DB_NAME
            copyDatabase(database.toString())
            val settings = directory / SETTINGS_FILE
            writeSettings(settings, includeAccount)
            ArtistNameAliases.initialize(PlatformContext.INSTANCE)
            val entries =
                listOf(
                    SETTINGS_FILE to files.read(settings) { readByteArray() },
                    ArtistNameAliases.BACKUP_FILENAME to ArtistNameAliases.serialize().encodeToByteArray(),
                    InternalDatabase.DB_NAME to files.read(database) { readByteArray() },
                )
            files.delete(database)
            files.delete(settings)
            val backup = directory / "Metrolist.backup"
            writeStoredZip(backup, entries)
            backup.toString()
        } catch (e: Throwable) {
            // The folder holds a copy of the library and maybe the sign-ins.
            runCatching { files.deleteRecursively(directory, mustExist = false) }
            throw e
        }
    }

private suspend fun writeSettings(target: Path, includeAccount: Boolean) {
    val current = PlatformContext.INSTANCE.dataStore.data.first()
    val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    try {
        PreferenceDataStoreFactory.createWithPath(scope = scope) { target }.updateData {
            current.toMutablePreferences().apply { if (!includeAccount) accountKeys.forEach { this -= it } }
        }
    } finally {
        scope.cancel()
    }
    // DataStore writes nothing for empty settings; an empty file is what Android has then.
    if (!files.exists(target)) files.write(target) {}
}

// Stored (uncompressed) entries with their sizes and CRC in the local header, which Android's
// ZipInputStream needs for an entry that is not deflated.
internal fun writeStoredZip(target: Path, entries: List<Pair<String, ByteArray>>) {
    val dosDate = 0x21 // 1980-01-01
    files.write(target) {
        val central = okio.Buffer()
        var offset = 0L
        for ((name, bytes) in entries) {
            val nameBytes = name.encodeToByteArray()
            val crc = crc32(bytes)
            writeIntLe(0x04034b50)
            writeShortLe(20)
            writeShortLe(0)
            writeShortLe(0)
            writeShortLe(0)
            writeShortLe(dosDate)
            writeIntLe(crc)
            writeIntLe(bytes.size)
            writeIntLe(bytes.size)
            writeShortLe(nameBytes.size)
            writeShortLe(0)
            write(nameBytes)
            write(bytes)

            central.writeIntLe(0x02014b50)
            central.writeShortLe(20)
            central.writeShortLe(20)
            central.writeShortLe(0)
            central.writeShortLe(0)
            central.writeShortLe(0)
            central.writeShortLe(dosDate)
            central.writeIntLe(crc)
            central.writeIntLe(bytes.size)
            central.writeIntLe(bytes.size)
            central.writeShortLe(nameBytes.size)
            central.writeShortLe(0)
            central.writeShortLe(0)
            central.writeShortLe(0)
            central.writeShortLe(0)
            central.writeIntLe(0)
            central.writeIntLe(offset.toInt())
            central.write(nameBytes)
            offset += 30 + nameBytes.size + bytes.size
        }
        val centralSize = central.size
        writeAll(central)
        writeIntLe(0x06054b50)
        writeShortLe(0)
        writeShortLe(0)
        writeShortLe(entries.size)
        writeShortLe(entries.size)
        writeIntLe(centralSize.toInt())
        writeIntLe(offset.toInt())
        writeShortLe(0)
    }
}

enum class RestoreCheck { READY, INCOMPATIBLE, INVALID }

/**
 * Unpacks the backup at [path] beside the live files and checks it. Nothing changes until
 * [confirmRestore] and the next launch; [discardRestore] drops it.
 */
@Throws(Throwable::class)
suspend fun stageRestore(path: String): RestoreCheck =
    withContext(ioDispatcher) {
        discardRestore()
        files.createDirectories(pendingDirectory)
        val zip = runCatching { files.openZip(path.toPath()) }.getOrNull() ?: return@withContext RestoreCheck.INVALID
        val names = listOf(InternalDatabase.DB_NAME, SETTINGS_FILE, ArtistNameAliases.BACKUP_FILENAME)
        for (name in names) {
            val entry = "/$name".toPath()
            if (zip.exists(entry)) files.write(pendingDirectory / name) { zip.source(entry).use { writeAll(it) } }
        }
        val aliases = pendingDirectory / ArtistNameAliases.BACKUP_FILENAME
        if (files.exists(aliases) && runCatching { ArtistNameAliases.deserialize(files.read(aliases) { readUtf8() }) }.isFailure) {
            return@withContext RestoreCheck.INVALID
        }
        if (!readableSettings(pendingDirectory / SETTINGS_FILE)) return@withContext RestoreCheck.INVALID
        val staged = pendingDirectory / InternalDatabase.DB_NAME
        if (!files.exists(staged)) {
            return@withContext if (files.exists(pendingDirectory / SETTINGS_FILE)) RestoreCheck.READY else RestoreCheck.INVALID
        }
        val version = runCatching { databaseVersion(staged.toString()) }.getOrNull() ?: return@withContext RestoreCheck.INVALID
        // The iOS migration specs are stubs, so only a backup at this install's schema is taken.
        if (version == databaseVersion(supportFile(InternalDatabase.DB_NAME).toString())) RestoreCheck.READY else RestoreCheck.INCOMPATIBLE
    }

// The iOS settings store has no corruption handler, so a settings file it cannot read would break
// every launch.
private suspend fun readableSettings(path: Path): Boolean {
    if (!files.exists(path) || files.metadata(path).size == 0L) return true
    // Joined, not just cancelled: a DataStore holds its file until its scope completes, and a
    // second check of the same staged file would otherwise fail as a duplicate.
    val job = SupervisorJob()
    return try {
        runCatching { PreferenceDataStoreFactory.createWithPath(scope = CoroutineScope(job + ioDispatcher)) { path }.data.first() }.isSuccess
    } finally {
        job.cancelAndJoin()
    }
}

@Throws(Throwable::class)
fun confirmRestore() {
    files.write(pendingDirectory / READY_MARKER) {}
}

@Throws(Throwable::class)
fun discardRestore() {
    files.deleteRecursively(pendingDirectory, mustExist = false)
}

/**
 * Puts a confirmed restore in place of the live files. Call first at launch, before anything opens
 * the database or the settings. The replaced files are kept in Application Support/restore_safety.
 */
fun applyPendingRestore() {
    // Runs at every launch before anything else: nothing may escape into Swift, where it would end the app.
    runCatching { applyRestoreIfReady() }.onFailure { Logger.e(it, "Backup") { "Checking for a pending restore failed" } }
}

private fun applyRestoreIfReady() {
    if (!files.exists(pendingDirectory / READY_MARKER)) {
        runCatching { discardRestore() }
        return
    }
    val staged = listOf(InternalDatabase.DB_NAME, SETTINGS_FILE).filter { files.exists(pendingDirectory / it) }
    val replaced =
        staged.flatMap { name ->
            if (name == InternalDatabase.DB_NAME) listOf(name, "$name-wal", "$name-shm") else listOf(name)
        }.filter { files.exists(supportFile(it)) }
    try {
        files.deleteRecursively(safetyDirectory, mustExist = false)
        files.createDirectories(safetyDirectory)
        replaced.forEach { files.atomicMove(supportFile(it), safetyDirectory / it) }
        staged.forEach { files.atomicMove(pendingDirectory / it, supportFile(it)) }
        val aliases = pendingDirectory / ArtistNameAliases.BACKUP_FILENAME
        val restoredAliases = if (files.exists(aliases)) ArtistNameAliases.deserialize(files.read(aliases) { readUtf8() }) else emptyMap()
        ArtistNameAliases.restore(PlatformContext.INSTANCE, restoredAliases)
        IosQueueStore().clear()
    } catch (e: Throwable) {
        Logger.e(e, "Backup") { "The restore could not be applied; the previous files are put back" }
        runCatching {
            replaced.filter { files.exists(safetyDirectory / it) }.forEach { files.atomicMove(safetyDirectory / it, supportFile(it)) }
        }.onFailure { Logger.e(it, "Backup") { "The previous files could not be put back" } }
    }
    // A marker left behind would retry the restore at every launch.
    runCatching { discardRestore() }
}

data class PlaylistImport(val playlist: Item?, val matched: List<Item>, val missed: List<String>)

/**
 * Reads an M3U or CSV playlist, finds each song on YouTube Music as Android's import does (the
 * first song result for "title - artists"), and saves the matches as a new playlist named [name].
 */
@Throws(Throwable::class)
suspend fun importPlaylist(path: String, name: String): PlaylistImport =
    withContext(ioDispatcher) {
        val lines = files.read(path.toPath()) { readUtf8() }.removePrefix("﻿").lines()
        val songs = if (lines.firstOrNull()?.startsWith("#EXTM3U") == true) parseM3uPlaylist(lines) else parseCsvPlaylist(lines, csvColumns(lines))
        val semaphore = Semaphore(8)
        val found = coroutineScope { songs.map { song -> async { semaphore.withPermit { match(song) } } }.awaitAll() }
        val matched = found.filterNotNull().distinctBy { it.id }
        val missed =
            songs.zip(found).filter { it.second == null }.map { (song, _) ->
                listOf(song.artists.joinToString(", ") { it.name.trim() }, song.title.trim()).filter(String::isNotEmpty).joinToString(" - ")
            }
        val playlist = if (matched.isEmpty()) null else createPlaylist(name, null, syncWithYouTube = false)
        playlist?.let { addToPlaylist(it.id, matched, skipDuplicates = false) }
        PlaylistImport(playlist, matched, missed)
    }

// ponytail: Android asks which columns hold the title and artist; here a header that names them is
// used, and otherwise Android's defaults (artist first, title second). A mapping sheet is the upgrade.
private fun csvColumns(lines: List<String>): CsvImportState {
    val header = parseCsvLine(lines.firstOrNull().orEmpty()).map { it.lowercase() }
    val title = header.indexOfFirst { it == "title" || it == "track name" || it == "song" || it == "name" }
    val artist = header.indexOfFirst { it.startsWith("artist") }
    return if (title >= 0 && artist >= 0) CsvImportState(artistColumnIndex = artist, titleColumnIndex = title) else previewCsv(lines)
}

private suspend fun match(song: Song): Item? {
    val artists = song.artists.joinToString(" ") { runCatching { it.name.decodeURLQueryComponent() }.getOrDefault(it.name) }
    return YouTube.search("${song.title} - $artists", YouTube.SearchFilter.FILTER_SONG).getOrNull()
        ?.items?.distinctBy { it.id }?.firstOrNull()?.let { it as? SongItem }?.toItem()
}
