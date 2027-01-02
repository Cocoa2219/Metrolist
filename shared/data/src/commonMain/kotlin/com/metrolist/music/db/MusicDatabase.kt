/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.db

import androidx.room.AutoMigration
import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.DeleteColumn
import androidx.room.DeleteTable
import androidx.room.RenameColumn
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.TypeConverters
import androidx.room.migration.AutoMigrationSpec
import com.metrolist.music.db.daos.SpeedDialDao
import com.metrolist.music.db.entities.AlbumArtistMap
import com.metrolist.music.db.entities.AlbumEntity
import com.metrolist.music.db.entities.ArtistEntity
import com.metrolist.music.db.entities.Event
import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.db.entities.PlayCountEntity
import com.metrolist.music.db.entities.PlaylistEntity
import com.metrolist.music.db.entities.PlaylistSongMap
import com.metrolist.music.db.entities.PlaylistSongMapPreview
import com.metrolist.music.db.entities.PodcastEntity
import com.metrolist.music.db.entities.RecognitionHistory
import com.metrolist.music.db.entities.RelatedSongMap
import com.metrolist.music.db.entities.SearchHistory
import com.metrolist.music.db.entities.SetVideoIdEntity
import com.metrolist.music.db.entities.SongAlbumMap
import com.metrolist.music.db.entities.SongArtistMap
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.db.entities.SortedSongAlbumMap
import com.metrolist.music.db.entities.SortedSongArtistMap
import com.metrolist.music.db.entities.SpeedDialItem
import com.metrolist.music.core.ioDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MusicDatabase(
    internal val delegate: InternalDatabase,
) : DatabaseDao by delegate.dao {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    val speedDialDao: SpeedDialDao
        get() = delegate.speedDialDao

    /** Runs [block] in the background, outside a transaction. */
    fun query(block: suspend MusicDatabase.() -> Unit) {
        scope.launch { block(this@MusicDatabase) }
    }

    /** Runs [block] in the background inside one transaction. */
    fun transaction(block: suspend MusicDatabase.() -> Unit) {
        scope.launch { withTransaction(block) }
    }

    suspend fun withTransaction(block: suspend MusicDatabase.() -> Unit) =
        delegate.inTransaction {
            block(this@MusicDatabase)
        }

    fun close() = delegate.close()
}

@Database(
    entities = [
        SongEntity::class,
        ArtistEntity::class,
        AlbumEntity::class,
        PlaylistEntity::class,
        SongArtistMap::class,
        SongAlbumMap::class,
        AlbumArtistMap::class,
        PlaylistSongMap::class,
        SearchHistory::class,
        FormatEntity::class,
        LyricsEntity::class,
        Event::class,
        RelatedSongMap::class,
        SetVideoIdEntity::class,
        PlayCountEntity::class,
        RecognitionHistory::class,
        SpeedDialItem::class,
        PodcastEntity::class,
    ],
    views = [
        SortedSongArtistMap::class,
        SortedSongAlbumMap::class,
        PlaylistSongMapPreview::class,
    ],
    version = 38,
    exportSchema = true,
    autoMigrations = [
        AutoMigration(from = 2, to = 3),
        AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5),
        AutoMigration(from = 5, to = 6, spec = Migration5To6::class),
        AutoMigration(from = 6, to = 7, spec = Migration6To7::class),
        AutoMigration(from = 7, to = 8, spec = Migration7To8::class),
        AutoMigration(from = 8, to = 9),
        AutoMigration(from = 9, to = 10, spec = Migration9To10::class),
        AutoMigration(from = 10, to = 11, spec = Migration10To11::class),
        AutoMigration(from = 11, to = 12, spec = Migration11To12::class),
        AutoMigration(from = 12, to = 13, spec = Migration12To13::class),
        AutoMigration(from = 13, to = 14, spec = Migration13To14::class),
        AutoMigration(from = 14, to = 15),
        AutoMigration(from = 15, to = 16),
        AutoMigration(from = 16, to = 17, spec = Migration16To17::class),
        AutoMigration(from = 17, to = 18),
        AutoMigration(from = 18, to = 19, spec = Migration18To19::class),
        AutoMigration(from = 19, to = 20, spec = Migration19To20::class),
        AutoMigration(from = 20, to = 21, spec = Migration20To21::class),
        AutoMigration(from = 21, to = 22, spec = Migration21To22::class),
        AutoMigration(from = 22, to = 23, spec = Migration22To23::class),
        AutoMigration(from = 23, to = 24, spec = Migration23To24::class),
        AutoMigration(from = 24, to = 25),
        AutoMigration(from = 25, to = 26),
        AutoMigration(from = 26, to = 27),
        AutoMigration(from = 27, to = 28),
        AutoMigration(from = 28, to = 29),
        AutoMigration(from = 29, to = 30, spec = Migration29To30::class),
        AutoMigration(from = 30, to = 31),
        AutoMigration(from = 31, to = 32),
        AutoMigration(from = 32, to = 33),
        AutoMigration(from = 33, to = 34),
        AutoMigration(from = 34, to = 35),
        AutoMigration(from = 35, to = 36, spec = Migration35To36::class),
        AutoMigration(from = 36, to = 37),
        AutoMigration(from = 37, to = 38),
    ],
)
@TypeConverters(Converters::class)
@ConstructedBy(InternalDatabaseConstructor::class)
abstract class InternalDatabase : RoomDatabase() {
    abstract val dao: DatabaseDao
    abstract val speedDialDao: SpeedDialDao

    companion object {
        const val DB_NAME = "song.db"
    }
}

// Room generates the actual object for each platform.
@Suppress("NO_ACTUAL_FOR_EXPECT", "KotlinNoActualForExpect")
expect object InternalDatabaseConstructor : RoomDatabaseConstructor<InternalDatabase> {
    override fun initialize(): InternalDatabase
}

internal expect suspend fun <R> InternalDatabase.inTransaction(block: suspend () -> R): R

// ===== AutoMigration Specs =====
// Only Android has databases older than the current schema, so the migration code lives there.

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
expect class Migration5To6() : AutoMigrationSpec

expect class Migration6To7() : AutoMigrationSpec

@DeleteColumn(tableName = "song", columnName = "createDate")
@DeleteColumn(tableName = "song", columnName = "modifyDate")
expect class Migration7To8() : AutoMigrationSpec

@DeleteTable(tableName = "download")
expect class Migration9To10() : AutoMigrationSpec

@DeleteColumn(tableName = "song", columnName = "downloadState")
@DeleteColumn(tableName = "artist", columnName = "bannerUrl")
@DeleteColumn(tableName = "artist", columnName = "description")
@DeleteColumn(tableName = "artist", columnName = "createDate")
expect class Migration10To11() : AutoMigrationSpec

@DeleteColumn(tableName = "album", columnName = "createDate")
expect class Migration11To12() : AutoMigrationSpec

expect class Migration12To13() : AutoMigrationSpec

expect class Migration13To14() : AutoMigrationSpec

@DeleteColumn(tableName = "song", columnName = "isLocal")
@DeleteColumn(tableName = "song", columnName = "localPath")
@DeleteColumn(tableName = "artist", columnName = "isLocal")
@DeleteColumn(tableName = "playlist", columnName = "isLocal")
expect class Migration16To17() : AutoMigrationSpec

expect class Migration18To19() : AutoMigrationSpec

expect class Migration19To20() : AutoMigrationSpec

@DeleteColumn(tableName = "song", columnName = "artistName")
expect class Migration20To21() : AutoMigrationSpec

expect class Migration21To22() : AutoMigrationSpec

expect class Migration22To23() : AutoMigrationSpec

expect class Migration23To24() : AutoMigrationSpec

expect class Migration29To30() : AutoMigrationSpec

expect class Migration35To36() : AutoMigrationSpec
