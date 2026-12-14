/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import com.metrolist.music.extensions.getCurrentQueueIndex
import com.metrolist.music.extensions.getQueueWindows
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.models.MediaMetadata
import com.metrolist.music.playback.MusicService
import com.metrolist.music.playback.RepeatMode
import com.metrolist.music.playback.queues.ListQueue
import kotlinx.coroutines.flow.StateFlow

/** Connect talks to the service's player directly: it has to work while no activity is bound. */
class MusicServiceConnectPlayer(
    private val service: MusicService,
) : ConnectPlayer {
    private val player get() = service.player

    override var playWhenReady: Boolean
        get() = player.playWhenReady
        set(value) {
            player.playWhenReady = value
        }
    override val isReady: Boolean get() = player.playbackState == Player.STATE_READY
    override val positionMs: Long get() = player.currentPosition
    override val currentMediaId: String? get() = player.currentMediaItem?.mediaId
    override val currentMetadata: MediaMetadata? get() = player.currentMediaItem?.metadata
    override val speed: Float get() = player.playbackParameters.speed
    override val volume: StateFlow<Float> get() = service.playerVolume
    override var shuffle: Boolean
        get() = player.shuffleModeEnabled
        set(value) {
            player.shuffleModeEnabled = value
        }
    override var queueTitle: String?
        get() = service.queueTitle
        set(value) {
            service.queueTitle = value
        }
    override var repeat: RepeatMode
        get() =
            when (player.repeatMode) {
                Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                else -> RepeatMode.OFF
            }
        set(value) {
            player.repeatMode =
                when (value) {
                    RepeatMode.OFF -> Player.REPEAT_MODE_OFF
                    RepeatMode.ALL -> Player.REPEAT_MODE_ALL
                    RepeatMode.ONE -> Player.REPEAT_MODE_ONE
                }
        }

    override fun queue(limit: Int): List<MediaMetadata> {
        val windows = player.getQueueWindows()
        val current = player.getCurrentQueueIndex().coerceAtLeast(0)
        return windows.drop(current).take(limit).mapNotNull { it.mediaItem.metadata }
    }

    override fun setSpeed(speed: Float) {
        player.playbackParameters = PlaybackParameters(speed, player.playbackParameters.pitch)
    }

    override fun setVolume(volume: Float) {
        service.playerVolume.value = volume
    }

    override fun seekTo(positionMs: Long) = player.seekTo(positionMs)

    override fun seekToNext() = player.seekToNext()

    override fun seekToPrevious() = player.seekToPrevious()

    override fun seekToItem(
        mediaId: String,
        positionMs: Long,
    ): Boolean {
        val index = (0 until player.mediaItemCount).firstOrNull { player.getMediaItemAt(it).mediaId == mediaId } ?: return false
        player.seekTo(index, positionMs)
        return true
    }

    override fun playQueue(
        items: List<MediaMetadata>,
        positionMs: Long,
        play: Boolean,
        title: String?,
    ) = service.playQueue(ListQueue(title = title, items = items, position = positionMs), playWhenReady = play)

    override fun playNext(items: List<MediaMetadata>) = service.playNext(items.map { it.toMediaItem() })

    override fun addToQueue(items: List<MediaMetadata>) = service.addToQueue(items.map { it.toMediaItem() })

    companion object {
        /** The player events after which linked devices are told the new state. */
        val STATE_EVENTS =
            intArrayOf(
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED,
            )
    }
}
