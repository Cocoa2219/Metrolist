package com.metrolist.music.db

import androidx.room.DeleteColumn
import androidx.room.DeleteTable
import androidx.room.RenameColumn
import androidx.room.Room
import androidx.room.immediateTransaction
import androidx.room.migration.AutoMigrationSpec
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.metrolist.music.core.ioDispatcher
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask

internal actual suspend fun <R> InternalDatabase.inTransaction(block: suspend () -> R): R =
    useWriterConnection { transactor -> transactor.immediateTransaction { block() } }

/** Opens (creating it on first launch) the database in Application Support. */
fun createMusicDatabase(dbName: String = InternalDatabase.DB_NAME): MusicDatabase {
    val directory = NSFileManager.defaultManager.URLForDirectory(
        directory = NSApplicationSupportDirectory,
        inDomain = NSUserDomainMask,
        appropriateForURL = null,
        create = true,
        error = null,
    )
    val path = requireNotNull(directory?.path) { "No Application Support directory" } + "/" + dbName
    return MusicDatabase(
        Room.databaseBuilder<InternalDatabase>(name = path)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(ioDispatcher)
            .build(),
    )
}

// iOS installs start at the current schema; these only satisfy the shared declarations.

@DeleteColumn(tableName = "song", columnName = "isTrash")
@DeleteColumn(tableName = "playlist", columnName = "author")
@DeleteColumn(tableName = "playlist", columnName = "authorId")
@DeleteColumn(tableName = "playlist", columnName = "year")
@DeleteColumn(tableName = "playlist", columnName = "thumbnailUrl")
@DeleteColumn(tableName = "playlist", columnName = "createDate")
@DeleteColumn(tableName = "playlist", columnName = "lastUpdateTime")
@RenameColumn(tableName = "song", fromColumnName = "download_state", toColumnName = "downloadState")
@RenameColumn(tableName = "song", fromColumnName = "create_date", toColumnName = "createDate")
@RenameColumn(tableName = "song", fromColumnName = "modify_date", toColumnName = "modifyDate")
actual class Migration5To6 actual constructor() : AutoMigrationSpec

actual class Migration6To7 actual constructor() : AutoMigrationSpec

@DeleteColumn(tableName = "song", columnName = "createDate")
@DeleteColumn(tableName = "song", columnName = "modifyDate")
actual class Migration7To8 actual constructor() : AutoMigrationSpec

@DeleteTable(tableName = "download")
actual class Migration9To10 actual constructor() : AutoMigrationSpec

@DeleteColumn(tableName = "song", columnName = "downloadState")
@DeleteColumn(tableName = "artist", columnName = "bannerUrl")
@DeleteColumn(tableName = "artist", columnName = "description")
@DeleteColumn(tableName = "artist", columnName = "createDate")
actual class Migration10To11 actual constructor() : AutoMigrationSpec

@DeleteColumn(tableName = "album", columnName = "createDate")
actual class Migration11To12 actual constructor() : AutoMigrationSpec

actual class Migration12To13 actual constructor() : AutoMigrationSpec

actual class Migration13To14 actual constructor() : AutoMigrationSpec

@DeleteColumn(tableName = "song", columnName = "isLocal")
@DeleteColumn(tableName = "song", columnName = "localPath")
@DeleteColumn(tableName = "artist", columnName = "isLocal")
@DeleteColumn(tableName = "playlist", columnName = "isLocal")
actual class Migration16To17 actual constructor() : AutoMigrationSpec

actual class Migration18To19 actual constructor() : AutoMigrationSpec

actual class Migration19To20 actual constructor() : AutoMigrationSpec

@DeleteColumn(tableName = "song", columnName = "artistName")
actual class Migration20To21 actual constructor() : AutoMigrationSpec

actual class Migration21To22 actual constructor() : AutoMigrationSpec

actual class Migration22To23 actual constructor() : AutoMigrationSpec

actual class Migration23To24 actual constructor() : AutoMigrationSpec

actual class Migration29To30 actual constructor() : AutoMigrationSpec

actual class Migration35To36 actual constructor() : AutoMigrationSpec
