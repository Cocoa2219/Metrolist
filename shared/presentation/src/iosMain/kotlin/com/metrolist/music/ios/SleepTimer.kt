package com.metrolist.music.ios

import com.metrolist.music.playback.IosPlayer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/** The player's sleep timer, which is the shared SleepTimerCore Android runs. */
data class SleepTimerState(
    /** When the countdown pauses playback, in milliseconds since 1970; -1 without a countdown. */
    val triggerTimeMillis: Long,
    /** Playback pauses when the current song ends or is left. */
    val pauseWhenSongEnd: Boolean,
    /** The length the countdown was started with; 0 without a countdown or when the player started it itself. */
    val minutes: Int,
) {
    val isActive: Boolean get() = triggerTimeMillis != -1L || pauseWhenSongEnd
}

/** The trigger time of the countdown [startSleepTimer] began, and its length. */
private val started = MutableStateFlow(-1L to 0)

fun sleepTimerState(): Flow<SleepTimerState> =
    combine(IosPlayer.sleepTimer.triggerTime, IosPlayer.sleepTimer.pauseWhenSongEnd, started) { triggerTime, pauseWhenSongEnd, started ->
        SleepTimerState(triggerTime, pauseWhenSongEnd, if (triggerTime != -1L && started.first == triggerTime) started.second else 0)
    }

/**
 * Replaces a running timer. [minutes] -1 pauses at the end of the current song; otherwise
 * [stopAfterCurrentSong] lets the song that plays when the time is up finish first. [fadeOut] lowers
 * the volume over the last minute.
 */
fun startSleepTimer(minutes: Int, stopAfterCurrentSong: Boolean, fadeOut: Boolean) {
    IosPlayer.sleepTimer.start(minutes, stopAfterCurrentSong, fadeOut)
    started.value = IosPlayer.sleepTimer.triggerTime.value to minutes
}

fun clearSleepTimer() = IosPlayer.sleepTimer.clear()
