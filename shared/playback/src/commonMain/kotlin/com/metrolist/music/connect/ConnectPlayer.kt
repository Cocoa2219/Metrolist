/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.PlaybackState
import com.metrolist.music.playback.PlayerController
import com.metrolist.music.playback.RepeatMode
import com.metrolist.music.playback.queues.ListQueue
import kotlinx.coroutines.flow.StateFlow

/**
 * The player as [ConnectPlayback] drives it for a linked device. These are the bare operations:
 * unlike the buttons behind [PlayerController], skipping does not start playback and nothing is
 * routed to Cast or held back for a Listen Together guest.
 */
interface ConnectPlayer {
    var playWhenReady: Boolean
    val isReady: Boolean
    val positionMs: Long
    val currentMediaId: String?
    val currentMetadata: MediaMetadata?
    val speed: Float
    val volume: StateFlow<Float>
    var shuffle: Boolean
    var repeat: RepeatMode

    /** Where the queue came from, such as an album's name. */
    var queueTitle: String?

    /** In playback order, starting at the current item; [limit] counts items before those without metadata are dropped. */
    fun queue(limit: Int): List<MediaMetadata>

    /** Leaves the pitch as it is. */
    fun setSpeed(speed: Float)

    fun setVolume(volume: Float)

    fun seekTo(positionMs: Long)

    fun seekToNext()

    fun seekToPrevious()

    /** False when [mediaId] is not in the queue. */
    fun seekToItem(
        mediaId: String,
        positionMs: Long,
    ): Boolean

    fun playQueue(
        items: List<MediaMetadata>,
        positionMs: Long,
        play: Boolean,
        title: String?,
    )

    fun playNext(items: List<MediaMetadata>)

    fun addToQueue(items: List<MediaMetadata>)
}

/** For a platform whose only player is a [PlayerController]; its commands then behave like the player's buttons. */
internal class ControllerConnectPlayer(
    private val controller: PlayerController,
) : ConnectPlayer {
    override var playWhenReady: Boolean
        get() = controller.playWhenReady
        set(value) {
            controller.playWhenReady = value
        }
    override val isReady: Boolean get() = controller.state.value == PlaybackState.READY
    override var shuffle: Boolean
        get() = controller.shuffleModeEnabled.value
        set(value) = controller.setShuffle(value)
    override var repeat: RepeatMode
        get() = controller.repeat.value
        set(value) = controller.setRepeatMode(value)
    override var queueTitle: String?
        get() = controller.queueTitle.value
        set(value) = controller.setQueueTitle(value)
    override val positionMs: Long get() = controller.positionMs
    override val currentMediaId: String? get() = currentMetadata?.id
    override val currentMetadata: MediaMetadata? get() = controller.mediaMetadata.value
    override val speed: Float get() = controller.speed
    override val volume: StateFlow<Float> get() = controller.volume

    override fun queue(limit: Int): List<MediaMetadata> =
        controller.queue.value.drop(controller.queueIndex.value.coerceAtLeast(0)).take(limit).map { it.metadata }

    override fun setSpeed(speed: Float) = controller.setPlaybackSpeed(speed, controller.pitch)

    override fun setVolume(volume: Float) = controller.setVolume(volume)

    override fun seekTo(positionMs: Long) = controller.seekTo(positionMs)

    override fun seekToNext() = controller.seekToNext()

    override fun seekToPrevious() = controller.seekToPrevious()

    override fun seekToItem(
        mediaId: String,
        positionMs: Long,
    ): Boolean {
        val index = controller.queue.value.indexOfFirst { it.metadata.id == mediaId }
        if (index < 0) return false
        controller.skipToQueueItem(index)
        if (positionMs > 0L) controller.seekTo(positionMs)
        return true
    }

    override fun playQueue(
        items: List<MediaMetadata>,
        positionMs: Long,
        play: Boolean,
        title: String?,
    ) {
        controller.playQueue(ListQueue(title = title, items = items, position = positionMs))
        if (!play) controller.playWhenReady = false
    }

    override fun playNext(items: List<MediaMetadata>) = controller.playNext(items)

    override fun addToQueue(items: List<MediaMetadata>) = controller.addToQueue(items)
}
