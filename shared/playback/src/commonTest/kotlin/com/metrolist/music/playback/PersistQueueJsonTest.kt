package com.metrolist.music.playback

import com.metrolist.music.core.localDateTimeOfEpochMillisUtc
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.models.PersistPlayerState
import com.metrolist.music.models.PersistQueue
import kotlin.test.Test
import kotlin.test.assertEquals

class PersistQueueJsonTest {
    @Test
    fun aQueueSurvivesTheRoundTrip() {
        val full =
            MediaMetadata(
                id = "a",
                title = "Title \"quoted\"",
                artists = listOf(MediaMetadata.Artist("1", "One"), MediaMetadata.Artist(null, "Two")),
                duration = 200,
                thumbnailUrl = "thumb",
                album = MediaMetadata.Album("al", "Album"),
                setVideoId = "set",
                musicVideoType = "MUSIC_VIDEO_TYPE_OMV",
                explicit = true,
                liked = true,
                likedDate = localDateTimeOfEpochMillisUtc(1_700_000_000_000),
                inLibrary = localDateTimeOfEpochMillisUtc(1_600_000_000_000),
                libraryAddToken = "add",
                libraryRemoveToken = "remove",
                suggestedBy = "someone",
                isEpisode = true,
                uploadEntityId = "upload",
            )
        val bare = MediaMetadata(id = "b", title = "B", artists = emptyList(), duration = -1)
        val queue = PersistQueue(title = "Queue", items = listOf(full, bare), mediaItemIndex = 1, position = 12_345)
        assertEquals(queue, persistQueueOfJson(queue.toJson()))
        assertEquals(queue.copy(title = null, items = emptyList()), persistQueueOfJson(queue.copy(title = null, items = emptyList()).toJson()))
    }

    @Test
    fun thePlayerStateSurvivesTheRoundTrip() {
        val state =
            PersistPlayerState(
                playWhenReady = true,
                repeatMode = 2,
                shuffleModeEnabled = true,
                volume = 0.5f,
                currentPosition = 9_000,
                currentMediaItemIndex = 3,
                playbackState = 3,
                timestamp = 42,
            )
        assertEquals(state, persistPlayerStateOfJson(state.toJson()))
    }
}
