/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.db.entities.FormatEntity
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.db.entities.Song
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.queues.Queue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class PlaybackState { IDLE, BUFFERING, READY, ENDED }

data class PlaybackError(
    val code: Int,
    val message: String?,
)

/** [uid] identifies this queue entry even when the same song is queued more than once. */
data class QueueItem(
    val uid: Any,
    val metadata: MediaMetadata,
    val isUserQueued: Boolean,
)

enum class TransitionReason { REPEAT, AUTO, SEEK, PLAYLIST_CHANGED }

sealed interface PlayerEvent {
    data class PlayWhenReadyChanged(val playWhenReady: Boolean) : PlayerEvent

    data class PlaybackStateChanged(val state: PlaybackState) : PlayerEvent

    data class MediaItemTransition(
        val metadata: MediaMetadata?,
        val reason: TransitionReason,
    ) : PlayerEvent

    /** A seek asked for by a caller, as opposed to the position moving on by itself. */
    data class Seek(val positionMs: Long) : PlayerEvent

    data object TimelineChanged : PlayerEvent

    data class PlaybackParametersChanged(
        val speed: Float,
        val pitch: Float,
    ) : PlayerEvent
}

/**
 * The player as the UI, Connect and Listen Together see it.
 *
 * [queue] and [queueIndex] are in playback order (shuffle applied). The item functions
 * ([itemCount], [itemAt], [setQueue], [insertItems], [removeItems], [currentMediaItemIndex]) use
 * the unshuffled order.
 */
interface PlayerController {
    val mediaMetadata: StateFlow<MediaMetadata?>
    val currentSong: StateFlow<Song?>
    val currentLyrics: StateFlow<LyricsEntity?>
    val currentFormat: StateFlow<FormatEntity?>

    val state: StateFlow<PlaybackState>
    val isPlaying: StateFlow<Boolean>

    /** [isPlaying], or the state of the remote device while playback is cast to one. */
    val isEffectivelyPlaying: StateFlow<Boolean>
    val playbackError: StateFlow<PlaybackError?>
    val waitingForNetworkConnection: StateFlow<Boolean>
    val currentStreamClient: StateFlow<String?>

    val queueTitle: StateFlow<String?>
    val queue: StateFlow<List<QueueItem>>
    val queueIndex: StateFlow<Int>
    val currentMediaItemIndex: StateFlow<Int>

    /** Number of user-queued songs following the current one in [queue]. */
    val userQueueSize: StateFlow<Int>
    val shuffleModeEnabled: StateFlow<Boolean>
    val repeat: StateFlow<RepeatMode>
    val canSkipPrevious: StateFlow<Boolean>
    val canSkipNext: StateFlow<Boolean>

    val isMuted: StateFlow<Boolean>
    val volume: StateFlow<Float>

    val events: Flow<PlayerEvent>

    /** Read from the player, so already the new item while the events of a transition are still being delivered. */
    val currentMediaId: String?
    val positionMs: Long
    val durationMs: Long?
    var playWhenReady: Boolean
    val speed: Float
    val pitch: Float
    val itemCount: Int

    /** Set by Listen Together: a guest may not change playback unless [allowInternalSync] is on. */
    var shouldBlockPlaybackChanges: (() -> Boolean)?
    var allowInternalSync: Boolean
    var onSkipPrevious: (() -> Unit)?
    var onSkipNext: (() -> Unit)?
    var onRestartSong: (() -> Unit)?

    fun playQueue(queue: Queue)

    fun playNext(items: List<MediaMetadata>)

    fun addToQueue(items: List<MediaMetadata>)

    fun startRadioSeamlessly()

    fun togglePlayPause()

    fun play()

    fun pause()

    fun stop()

    fun seekTo(position: Long)

    fun seekToNext()

    fun seekToPrevious()

    fun setShuffle(enabled: Boolean)

    fun setRepeatMode(mode: RepeatMode)

    fun setPlaybackSpeed(
        speed: Float,
        pitch: Float,
    )

    fun setVolume(volume: Float)

    fun toggleMute()

    fun setMuted(muted: Boolean)

    fun clearUserQueue()

    fun skipToQueueItem(index: Int)

    fun moveQueueItem(
        from: Int,
        to: Int,
        toUserQueue: Boolean,
    )

    fun restoreQueueItem(
        index: Int,
        item: MediaMetadata,
    )

    fun itemAt(index: Int): MediaMetadata?

    fun setQueue(
        items: List<MediaMetadata>,
        startIndex: Int,
        positionMs: Long,
    )

    fun insertItems(
        index: Int,
        items: List<MediaMetadata>,
    )

    /** Removes the items from [fromIndex] (inclusive) to [toIndex] (exclusive). */
    fun removeItems(
        fromIndex: Int,
        toIndex: Int,
    )

    fun clearQueue()

    fun setQueueTitle(title: String?)

    fun toggleLike()

    fun toggleLibrary()

    fun refreshSongMetadata(song: Song)

    fun dispose()
}
