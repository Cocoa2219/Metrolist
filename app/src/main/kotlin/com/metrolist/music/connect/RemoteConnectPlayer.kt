/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.metrolist.music.connect.proto.DeviceState
import com.metrolist.music.extensions.metadata
import com.metrolist.music.extensions.toMediaItem
import com.metrolist.music.playback.RepeatMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Stands in for the local player while this device controls [deviceId]: it plays nothing itself,
 * mirrors what that device reports and sends it every command. Given to the media session, it also
 * makes the notification, lock screen and volume keys act on that device, as a Cast session does.
 */
@UnstableApi
class RemoteConnectPlayer(
    private val playback: ConnectPlayback,
    val deviceId: String,
    looper: Looper,
    scope: CoroutineScope,
) : SimpleBasePlayer(looper) {
    private var remote: DeviceState? = playback.remoteStates.value[deviceId]

    /** Where the next [setMediaItems] comes from; media items alone do not say. */
    var nextQueueTitle: String? = null
    private val handler = Handler(looper)

    // Commands complete once the device reports back, so the UI does not flick back to the old state meanwhile.
    private val pending = mutableListOf<SettableFuture<Any?>>()

    private val job =
        scope.launch {
            playback.remoteStates
                .map { it[deviceId] }
                .distinctUntilChanged()
                .collect { state ->
                    if (state == null) return@collect
                    remote = state
                    invalidateState()
                    pending.forEach { it.set(null) }
                    pending.clear()
                }
        }

    override fun getState(): State {
        val state = remote
        val queue = state?.queue.orEmpty().ifEmpty { listOfNotNull(state?.track) }
        val builder =
            State
                .Builder()
                .setAvailableCommands(COMMANDS)
                .setDeviceInfo(DEVICE_INFO)
                .setDeviceVolume(((state?.volume ?: 1f) * MAX_VOLUME).toInt())
        if (state == null || queue.isEmpty()) return builder.setPlaybackState(STATE_IDLE).build()
        val position = ConnectPlayback.interpolatedPosition(state)
        return builder
            .setPlaylist(
                queue.mapIndexed { index, track ->
                    MediaItemData
                        .Builder("$index:${track.id}")
                        .setMediaItem(track.toMediaMetadata().toMediaItem())
                        .setDurationUs(if (track.duration_ms > 0) track.duration_ms * 1000 else C.TIME_UNSET)
                        .setIsSeekable(true)
                        .build()
                },
            ).setCurrentMediaItemIndex(0)
            .setPlaybackState(STATE_READY)
            .setPlayWhenReady(state.playing, PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setPlaylistMetadata(
                androidx.media3.common.MediaMetadata
                    .Builder()
                    .setTitle(state.queue_title.takeIf(String::isNotEmpty))
                    .build(),
            )
            // The queue already comes in the device's playback order, and the playlist's own shuffle order is the identity.
            .setShuffleModeEnabled(state.shuffle)
            .setRepeatMode(
                when (state.repeat.toMode()) {
                    RepeatMode.ALL -> REPEAT_MODE_ALL
                    RepeatMode.ONE -> REPEAT_MODE_ONE
                    RepeatMode.OFF -> REPEAT_MODE_OFF
                },
            )
            .setContentPositionMs(PositionSupplier.getExtrapolating(position, if (state.playing) 1f else 0f))
            .build()
    }

    private fun sent(): ListenableFuture<*> {
        val future = SettableFuture.create<Any?>()
        pending += future
        handler.postDelayed({ if (pending.remove(future)) future.set(null) }, REPLY_TIMEOUT_MS)
        return future
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) playback.play(deviceId) else playback.pause(deviceId)
        return sent()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        when (seekCommand) {
            COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> playback.next(deviceId)
            COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> playback.previous(deviceId)
            COMMAND_SEEK_TO_MEDIA_ITEM -> {
                val track = remote?.queue?.getOrNull(mediaItemIndex) ?: return Futures.immediateVoidFuture()
                if (mediaItemIndex == 0) playback.seek(deviceId, positionMs.coerceAtLeast(0)) else playback.skipTo(deviceId, track)
            }
            else -> playback.seek(deviceId, positionMs.coerceAtLeast(0))
        }
        return sent()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        playback.setShuffle(deviceId, shuffleModeEnabled)
        return sent()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        playback.setRepeat(
            deviceId,
            when (repeatMode) {
                REPEAT_MODE_ALL -> RepeatMode.ALL
                REPEAT_MODE_ONE -> RepeatMode.ONE
                else -> RepeatMode.OFF
            },
        )
        return sent()
    }

    override fun handleSetDeviceVolume(
        deviceVolume: Int,
        flags: Int,
    ): ListenableFuture<*> {
        playback.setVolume(deviceId, deviceVolume.toFloat() / MAX_VOLUME)
        return sent()
    }

    override fun handleIncreaseDeviceVolume(flags: Int) = handleSetDeviceVolume((state.deviceVolume + VOLUME_STEP).coerceAtMost(MAX_VOLUME), flags)

    override fun handleDecreaseDeviceVolume(flags: Int) = handleSetDeviceVolume((state.deviceVolume - VOLUME_STEP).coerceAtLeast(0), flags)

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        val tracks = mediaItems.drop(startIndex.coerceAtLeast(0)).mapNotNull { it.metadata?.toTrack() }
        playback.playQueue(deviceId, tracks, if (startPositionMs == C.TIME_UNSET) 0L else startPositionMs, nextQueueTitle)
        nextQueueTitle = null
        return sent()
    }

    override fun handleAddMediaItems(
        index: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> {
        playback.addToQueue(deviceId, mediaItems.mapNotNull { it.metadata?.toTrack() }, playNext = index <= 1)
        return sent()
    }

    // The protocol cannot edit another device's queue beyond adding to it.
    override fun handleRemoveMediaItems(
        fromIndex: Int,
        toIndex: Int,
    ): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleMoveMediaItems(
        fromIndex: Int,
        toIndex: Int,
        newIndex: Int,
    ): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleReplaceMediaItems(
        fromIndex: Int,
        toIndex: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleStop(): ListenableFuture<*> = handleSetPlayWhenReady(false)

    override fun handleRelease(): ListenableFuture<*> {
        job.cancel()
        handler.removeCallbacksAndMessages(null)
        pending.forEach { it.set(null) }
        pending.clear()
        return Futures.immediateVoidFuture()
    }

    private companion object {
        const val MAX_VOLUME = 100
        const val VOLUME_STEP = 5
        const val REPLY_TIMEOUT_MS = 2_000L
        val DEVICE_INFO = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).setMaxVolume(MAX_VOLUME).build()
        val COMMANDS =
            Player.Commands
                .Builder()
                .addAll(
                    COMMAND_PLAY_PAUSE,
                    COMMAND_PREPARE,
                    COMMAND_STOP,
                    COMMAND_RELEASE,
                    COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    COMMAND_SEEK_TO_DEFAULT_POSITION,
                    COMMAND_SEEK_TO_MEDIA_ITEM,
                    COMMAND_SEEK_TO_NEXT,
                    COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    COMMAND_SEEK_TO_PREVIOUS,
                    COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    COMMAND_SET_SHUFFLE_MODE,
                    COMMAND_SET_REPEAT_MODE,
                    COMMAND_SET_MEDIA_ITEM,
                    COMMAND_CHANGE_MEDIA_ITEMS,
                    COMMAND_GET_TIMELINE,
                    COMMAND_GET_CURRENT_MEDIA_ITEM,
                    COMMAND_GET_METADATA,
                    COMMAND_GET_DEVICE_VOLUME,
                    COMMAND_SET_DEVICE_VOLUME,
                    COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                    COMMAND_ADJUST_DEVICE_VOLUME,
                    COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
                ).build()
    }
}
