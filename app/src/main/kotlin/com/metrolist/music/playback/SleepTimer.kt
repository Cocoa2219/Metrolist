/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SleepTimer(
    scope: CoroutineScope,
    var player: Player,
    onVolumeMultiplierChanged: (Float) -> Unit = {},
) : Player.Listener {
    private val core =
        SleepTimerCore(
            scope = scope,
            durationMs = { player.duration.takeIf { it != C.TIME_UNSET } },
            positionMs = { player.currentPosition },
            pause = { player.pause() },
            onVolumeMultiplierChanged = onVolumeMultiplierChanged,
        )

    // The Compose states only make readers recompose; the value always comes from the core, so a
    // read right after a change never sees a collector that has not run yet.
    private var triggerTimeState by mutableLongStateOf(-1L)
    private var pauseWhenSongEndState by mutableStateOf(false)
    val triggerTime: Long
        get() {
            triggerTimeState
            return core.triggerTime.value
        }
    val pauseWhenSongEnd: Boolean
        get() {
            pauseWhenSongEndState
            return core.pauseWhenSongEnd.value
        }
    val isActive: Boolean
        get() = triggerTime != -1L || pauseWhenSongEnd

    init {
        scope.launch(Dispatchers.Main.immediate, CoroutineStart.UNDISPATCHED) {
            core.triggerTime.collect { triggerTimeState = it }
        }
        scope.launch(Dispatchers.Main.immediate, CoroutineStart.UNDISPATCHED) {
            core.pauseWhenSongEnd.collect { pauseWhenSongEndState = it }
        }
    }

    fun start(minute: Int) {
        start(
            minute = minute,
            stopAfterCurrentSong = false,
            fadeOut = false,
        )
    }

    fun start(
        minute: Int,
        stopAfterCurrentSong: Boolean,
        fadeOut: Boolean,
    ) = core.start(minute, stopAfterCurrentSong, fadeOut)

    /**
     * Notify the sleep timer that a song transition has occurred outside of normal
     * player callbacks (e.g. during crossfade player swap). If "end of song" mode
     * is active, this will pause the player and deactivate the timer.
     */
    fun notifySongTransition() = core.notifySongTransition()

    fun clear() = core.clear()

    override fun onMediaItemTransition(
        mediaItem: MediaItem?,
        reason: Int,
    ) = core.notifySongTransition()

    override fun onPlaybackStateChanged(
        @Player.State playbackState: Int,
    ) {
        if (playbackState == Player.STATE_ENDED) {
            core.notifySongTransition()
        }
    }
}
