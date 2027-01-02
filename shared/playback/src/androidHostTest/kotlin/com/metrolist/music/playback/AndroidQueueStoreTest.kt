/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.PersistPlayerState
import com.metrolist.music.models.PersistQueue
import com.metrolist.music.models.QueueData
import com.metrolist.music.models.QueueType
import java.io.ObjectStreamClass
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AndroidQueueStoreTest {
    private val dir = Files.createTempDirectory("queue-store").toFile()
    private val store = AndroidQueueStore(dir)

    private val queue =
        PersistQueue(
            title = "Mix",
            items =
                listOf(
                    MediaMetadata(
                        id = "a",
                        title = "Song",
                        artists = listOf(MediaMetadata.Artist(id = "x", name = "Artist")),
                        duration = 120,
                    ),
                ),
            mediaItemIndex = 0,
            position = 4200L,
            queueType = QueueType.YOUTUBE,
            queueData = QueueData.YouTubeData(endpoint = "youtube_queue"),
        )

    @Test
    fun `nothing saved loads as null`() {
        assertNull(store.loadQueue())
        assertNull(store.loadAutomix())
        assertNull(store.loadQueueSections())
        assertNull(store.loadPlayerState())
    }

    @Test
    fun `saved values round trip`() {
        val state =
            PersistPlayerState(
                playWhenReady = true,
                repeatMode = 1,
                shuffleModeEnabled = false,
                volume = 0.5f,
                currentPosition = 4200L,
                currentMediaItemIndex = 0,
                playbackState = 3,
            )
        store.saveQueue(queue)
        store.saveAutomix(queue.copy(title = "automix"))
        store.saveQueueSections(intArrayOf(0, 1, 2))
        store.savePlayerState(state)

        val loaded = store.loadQueue()
        assertEquals(queue.copy(queueType = QueueType.LIST), loaded?.copy(queueType = QueueType.LIST))
        assertTrue(loaded?.queueType is QueueType.YOUTUBE)
        assertEquals("automix", store.loadAutomix()?.title)
        assertContentEquals(intArrayOf(0, 1, 2), store.loadQueueSections())
        assertEquals(state, store.loadPlayerState())
    }

    @Test
    fun `unreadable file throws and clear removes every file`() {
        store.saveQueue(queue)
        store.saveQueueSections(intArrayOf(0))
        dir.resolve(PERSISTENT_PLAYER_STATE_FILE).writeText("not a serialized object")
        assertFailsWith<Exception> { store.loadPlayerState() }

        store.clear()
        assertFalse(dir.list().orEmpty().isNotEmpty())
    }

    // A different value makes the queue files written by released versions (and the ones inside
    // backups) unreadable.
    @Test
    fun `serialized form matches released versions`() {
        val expected =
            mapOf(
                MediaMetadata::class.java to -3488332219501634879L,
                MediaMetadata.Artist::class.java to -5753938581616557140L,
                MediaMetadata.Album::class.java to -340567020922195858L,
                PersistQueue::class.java to -8948321821791932325L,
                PersistPlayerState::class.java to 7679990162732123562L,
                QueueType::class.java to -2601797453040631130L,
                QueueType.LIST::class.java to -1435047597210485984L,
                QueueType.YOUTUBE::class.java to 5539714439827264288L,
                QueueType.YOUTUBE_ALBUM_RADIO::class.java to 349609078790210584L,
                QueueType.LOCAL_ALBUM_RADIO::class.java to -3158935391735159171L,
                QueueData::class.java to -1384077986412396008L,
                QueueData.YouTubeData::class.java to -4099223806612293677L,
                QueueData.YouTubeAlbumRadioData::class.java to -3555181971872078186L,
                QueueData.LocalAlbumRadioData::class.java to 3321196511497849619L,
            )
        expected.forEach { (type, uid) ->
            assertEquals(uid, ObjectStreamClass.lookup(type).serialVersionUID, type.name)
        }
    }
}
