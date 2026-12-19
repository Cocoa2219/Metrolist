/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.recordResolvedSong
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class RecordResolvedSongTest {
    private lateinit var database: MusicDatabase

    private val video =
        MediaMetadata(
            id = "song",
            title = "Title",
            artists = listOf(MediaMetadata.Artist("a1", "First"), MediaMetadata.Artist(null, "Second")),
            duration = -1,
            thumbnailUrl = null,
            musicVideoType = "MUSIC_VIDEO_TYPE_OMV",
        )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            MusicDatabase(
                Room
                    .inMemoryDatabaseBuilder(context, InternalDatabase::class.java)
                    .allowMainThreadQueries()
                    .build(),
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `a missing song is inserted with all artists and the reported length`() =
        runBlocking {
            recordResolvedSong(database, video, lengthSeconds = 215)

            val song = requireNotNull(database.song("song").first())
            assertEquals(215, song.song.duration)
            assertTrue(song.song.isVideo)
            assertEquals(listOf("First", "Second"), song.orderedArtists.map { it.name })
        }

    @Test
    fun `a stored song only gets its unknown duration and video flag fixed`() =
        runBlocking {
            database.insert(video.copy(title = "Edited", duration = -1, musicVideoType = null))

            recordResolvedSong(database, video, lengthSeconds = 215)

            val song = requireNotNull(database.song("song").first())
            assertEquals("Edited", song.song.title)
            assertEquals(215, song.song.duration)
            assertTrue(song.song.isVideo)
            assertEquals(2, song.orderedArtists.size)
        }

    @Test
    fun `a known duration is kept and a row without artists gets them`() =
        runBlocking {
            database.insert(SongEntity(id = "song", title = "Stored", duration = 100))

            recordResolvedSong(database, video.copy(duration = 200), lengthSeconds = 215)

            val song = requireNotNull(database.song("song").first())
            assertEquals(100, song.song.duration)
            assertEquals(listOf("First", "Second"), song.orderedArtists.map { it.name })
        }
}
