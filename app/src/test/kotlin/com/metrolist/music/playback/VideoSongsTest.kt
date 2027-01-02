package com.metrolist.music.playback

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.PlaybackStatsListener
import androidx.test.core.app.ApplicationProvider
import com.metrolist.music.extensions.getCurrentQueueIndex
import com.metrolist.music.extensions.getQueueWindows
import com.metrolist.music.extensions.mediaItems
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.queues.QueueSection
import com.metrolist.music.playback.queues.arrangeUserQueue
import com.metrolist.music.playback.queues.playbackOrder
import com.metrolist.music.playback.queues.userQueueSize
import com.metrolist.music.playback.queues.withQueueSection
import com.metrolist.music.ui.player.QueueRow
import com.metrolist.music.ui.player.buildQueueRows
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class VideoSongsTest {
    private lateinit var player: ExoPlayer

    @Before
    fun setUp() {
        player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext()).build()
    }

    @After
    fun tearDown() = player.release()

    private fun item(
        id: String,
        duration: Int = 100,
    ) = MediaMetadata(id, id, listOf(MediaMetadata.Artist(null, "artist")), duration).toMediaItem()

    private val songs = listOf(item("v#0"), item("v#100"), item("v#200"))

    private fun ids() = player.mediaItems.joinToString(" ") { it.mediaId }

    private fun idsInOrder() = player.playbackOrder().joinToString(" ") { player.getMediaItemAt(it).mediaId }

    private fun rows(folded: Set<String> = emptySet()) =
        buildQueueRows(player.getQueueWindows(), player.getCurrentQueueIndex(), player.userQueueSize(), folded).joinToString(" ") {
            when (it) {
                is QueueRow.Header -> it.name
                is QueueRow.Video -> "[${it.id}"
                is QueueRow.Track -> it.window.mediaItem.metadata!!.id + if (it.isLast) "]" else ""
            }
        }

    @Test
    fun `a song inside a video plays its part of the video's stream`() {
        val song = item("v#100", duration = 50)
        assertEquals("v", song.localConfiguration?.uri.toString())
        assertEquals("v", song.localConfiguration?.customCacheKey)
        assertEquals(100_000L, song.clippingConfiguration.startPositionMs)
        assertEquals(150_000L, song.clippingConfiguration.endPositionMs)
        assertEquals(androidx.media3.common.MediaItem.ClippingConfiguration.UNSET, item("v").clippingConfiguration)
    }

    @Test
    fun `the playing video is replaced where it plays`() {
        player.setMediaItems(listOf(item("a"), item("v"), item("b")), 1, 150_000)
        player.replaceItem(1, songs, playing = 1, positionMs = 50_000)
        assertEquals("a v#0 v#100 v#200 b", ids())
        assertEquals("v#100", player.currentMediaItem?.mediaId)
        assertEquals(50_000L, player.currentPosition)
    }

    @Test
    fun `another video is replaced without touching what plays`() {
        player.setMediaItems(listOf(item("v"), item("a")), 1, 7_000)
        player.replaceItem(0, songs)
        assertEquals("v#0 v#100 v#200 a", ids())
        assertEquals("a", player.currentMediaItem?.mediaId)
        assertEquals(7_000L, player.currentPosition)
    }

    @Test
    fun `shuffle keeps the songs together also when the queue is rearranged meanwhile`() {
        player.setMediaItems(listOf(item("a"), item("b"), item("v"), item("c"), item("q").withQueueSection(QueueSection.QUEUED)), 2, 0)
        player.shuffleModeEnabled = true
        player.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(
                    mediaItem: androidx.media3.common.MediaItem?,
                    reason: Int,
                ) {
                    player.arrangeUserQueue(consumeHistory = true)
                }
            },
        )
        player.arrangeUserQueue()
        val order = idsInOrder().split(" ")
        player.replaceItem(player.currentMediaItemIndex, songs, playing = 0, positionMs = 0)
        // What the user queued plays after the song instead of after the video.
        val expected = order.filter { it != "q" }.flatMap { if (it == "v") listOf("v#0", "q", "v#100", "v#200") else listOf(it) }
        assertEquals(expected.joinToString(" "), idsInOrder())
        assertEquals("v#0", player.currentMediaItem?.mediaId)
    }

    /** Time passes between the steps, and the steps reach the listener as one batch of events. */
    private fun countingListens(steps: () -> Unit) {
        player.addAnalyticsListener(PlaybackStatsListener(false, null))
        player.addListener(
            object : Player.Listener {
                override fun onTimelineChanged(
                    timeline: Timeline,
                    reason: Int,
                ) = ShadowSystemClock.advanceBy(Duration.ofMillis(5))

                override fun onMediaItemTransition(
                    mediaItem: androidx.media3.common.MediaItem?,
                    reason: Int,
                ) {
                    ShadowSystemClock.advanceBy(Duration.ofMillis(5))
                    player.arrangeUserQueue(consumeHistory = true)
                }
            },
        )
        player.setMediaItems(listOf(item("a"), item("v"), item("q").withQueueSection(QueueSection.QUEUED), item("b")), 1, 150_000)
        shadowOf(Looper.getMainLooper()).idle()
        steps()
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `splitting what plays does not upset the count of listens`() =
        countingListens {
            player.replaceItem(1, songs, playing = 1, positionMs = 50_000)
            assertEquals("a v#0 v#100 q v#200 b", ids())
            assertEquals("v#100", player.currentMediaItem?.mediaId)
        }

    @Test
    fun `splitting upsets nothing wherever the video plays`() =
        countingListens {
            player.seekTo(1, 0)
            shadowOf(Looper.getMainLooper()).idle()
            player.replaceItem(1, songs, playing = 2, positionMs = 0)
            assertEquals("a v#0 v#100 v#200 q b", ids())
            assertEquals("v#200", player.currentMediaItem?.mediaId)
        }

    @Test
    fun `joining what plays does not upset the count of listens`() =
        countingListens {
            player.replaceItem(1, songs, playing = 1, positionMs = 50_000)
            shadowOf(Looper.getMainLooper()).idle()
            player.joinItems(item("v"), 150_000) { it.mediaId.startsWith("v#") }
            assertEquals("a v q b", ids())
            assertEquals("v", player.currentMediaItem?.mediaId)
            assertEquals(150_000L, player.currentPosition)
        }

    @Test
    fun `a video that waits is joined at its first song`() {
        player.setMediaItems(listOf(item("a"), songs[0], item("b"), songs[1]), 2, 7_000)
        player.joinItems(item("v"), 0) { it.mediaId.startsWith("v#") }
        assertEquals("a v b", ids())
        assertEquals("b", player.currentMediaItem?.mediaId)
        assertEquals(7_000L, player.currentPosition)
    }

    @Test
    fun `songs of a video hang under it`() {
        player.setMediaItems(listOf(item("a")) + songs + item("b"), 2, 0)
        assertEquals("a NowPlaying [v#0 v#0 v#100 v#200] Context b", rows())
        assertEquals("a NowPlaying [v#0 Context b", rows(folded = setOf("v#0")))
        player.moveMediaItem(3, 4)
        assertEquals("a NowPlaying [v#0 v#0 v#100] Context b [v#1 v#200]", rows())
    }

    @Test
    fun `the user queue parts a video`() {
        player.setMediaItems(listOf(songs[0], item("q").withQueueSection(QueueSection.QUEUED), songs[1], songs[2]), 0, 0)
        assertEquals("NowPlaying [v#0 v#0] UserQueue q Context [v#1 v#100 v#200]", rows())
    }
}
