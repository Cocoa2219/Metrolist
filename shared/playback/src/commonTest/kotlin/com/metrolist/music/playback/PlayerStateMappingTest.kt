package com.metrolist.music.playback

import com.metrolist.music.models.MediaMetadata
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class PlayerStateMappingTest {
    private fun track(id: String) = PlayerTrack(id, id, null, null)

    private fun state(ids: String, index: Int) = PlayerState(queue = ids.map { track(it.toString()) }, index = index)

    private val PlayerState.ids get() = queue.joinToString("") { it.id }

    private val metadata =
        MediaMetadata(
            id = "a",
            title = "Title",
            artists = listOf(MediaMetadata.Artist("1", "One"), MediaMetadata.Artist(null, "Two")),
            duration = 200,
            thumbnailUrl = "thumb",
            album = MediaMetadata.Album("al", "Album"),
            setVideoId = "set",
            explicit = true,
        )

    @Test
    fun aTrackMadeFromMetadataGivesItBackUntouched() {
        val track = metadata.toPlayerTrack()
        assertEquals("One, Two", track.artist)
        assertEquals("1", track.artistId)
        assertEquals("Album", track.album)
        assertEquals(200.0, track.durationSeconds)
        assertSame(metadata, track.toMediaMetadata())
    }

    @Test
    fun anArtistWithoutAPageIsNotLinked() {
        val stored = metadata.copy(artists = listOf(MediaMetadata.Artist("LA1a2b3c4d", "Local")))
        assertEquals("Local", stored.toPlayerTrack().artist)
        assertEquals(null, stored.toPlayerTrack().artistId)
    }

    @Test
    fun aTrackWithoutMetadataIsConverted() {
        val converted = PlayerTrack("x", "X", "Artist", "art", 12.0, "ar", "Album", "al", true).toMediaMetadata()
        assertEquals(
            MediaMetadata(
                id = "x",
                title = "X",
                artists = listOf(MediaMetadata.Artist("ar", "Artist")),
                duration = 12,
                thumbnailUrl = "art",
                album = MediaMetadata.Album("al", "Album"),
                explicit = true,
            ),
            converted,
        )
    }

    @Test
    fun playbackStateFollowsLoadingAndErrors() {
        assertEquals(PlaybackState.IDLE, PlayerState().playbackState)
        assertEquals(PlaybackState.BUFFERING, state("a", 0).copy(isLoading = true).playbackState)
        assertEquals(PlaybackState.READY, state("a", 0).playbackState)
        assertEquals(PlaybackState.IDLE, state("a", 0).copy(error = "x").playbackState)
    }

    @Test
    fun queueItemUidsTellRepeatedSongsApart() {
        assertEquals(listOf("a#0", "b#0", "a#1"), state("aba", 0).queue.toQueueItems().map { it.uid })
    }

    @Test
    fun insertingKeepsTheCurrentTrack() {
        assertEquals("b", state("abc", 1).withInserted(0, listOf(track("x"))).also { assertEquals("xabc", it.ids) }.current?.id)
        assertEquals("b", state("abc", 1).withInserted(1, listOf(track("x"))).also { assertEquals("axbc", it.ids) }.current?.id)
        assertEquals("b", state("abc", 1).withInserted(9, listOf(track("x"))).also { assertEquals("abcx", it.ids) }.current?.id)
        assertEquals("x", PlayerState().withInserted(0, listOf(track("x"))).current?.id)
    }

    @Test
    fun removingARange() {
        assertEquals("d", state("abcde", 3).withRemovedRange(0, 2).also { assertEquals("cde", it.ids) }.current?.id)
        assertEquals("d", state("abcde", 1).withRemovedRange(1, 3).also { assertEquals("ade", it.ids) }.current?.id)
        assertEquals("ab", state("abcde", 0).withRemovedRange(2, 9).ids)
    }

    @Test
    fun editsWhileShuffledUseTheOriginalOrder() {
        val shuffled = state("abcde", 0).withShuffle(true, Random(1))
        val edited = shuffled.editUnshuffled(Random(2)) { it.withRemovedRange(3, 5).withInserted(1, listOf(track("x"))) }
        assertEquals(true, edited.shuffle)
        assertEquals("a", edited.current?.id)
        assertEquals("axbc", edited.withShuffle(false).ids)
    }

    @Test
    fun refreshingMetadataReplacesEveryEntryOfTheSong() {
        val state = PlayerState(queue = listOf(track("a"), track("b"), track("a")), index = 1)
        val refreshed = state.withMetadataRefreshed(metadata)
        assertEquals(listOf("Title", "b", "Title"), refreshed.queue.map { it.title })
        assertEquals("b", refreshed.current?.id)
    }

    @Test
    fun persistedValuesAreTheMedia3Constants() {
        assertEquals(listOf(0, 2, 1), RepeatMode.entries.map { it.persisted })
        assertEquals(listOf(1, 2, 3, 4), PlaybackState.entries.map { it.persisted })
    }

    @Test
    fun whatIsKnownAboutASongDecidesItsVideoFrame() {
        val frame = "https://i.ytimg.com/vi/a/hq720.jpg"
        val untyped = PlayerState(queue = listOf(metadata.copy(thumbnailUrl = frame).toPlayerTrack()), index = 0)
        val typed = PlayerState(queue = listOf(metadata.copy(thumbnailUrl = frame, musicVideoType = "MUSIC_VIDEO_TYPE_OMV").toPlayerTrack()), index = 0)

        assertEquals(false, untyped.currentHasVideoFrame)
        assertEquals(true, untyped.copy(knownVideo = mapOf("a" to true)).currentHasVideoFrame)
        assertEquals(true, typed.currentHasVideoFrame)
        assertEquals(false, typed.copy(knownVideo = mapOf("a" to false)).currentHasVideoFrame)
        assertEquals(false, PlayerState(queue = listOf(metadata.toPlayerTrack()), index = 0, knownVideo = mapOf("a" to true)).currentHasVideoFrame)
    }
}
