/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.playback

import com.metrolist.music.core.currentTimeMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.minutes

/**
 * The player-independent sleep timer. [durationMs] returns null while the duration of the current
 * song is unknown.
 */
class SleepTimerCore(
    private val scope: CoroutineScope,
    private val durationMs: () -> Long?,
    private val positionMs: () -> Long,
    private val pause: () -> Unit,
    private val onVolumeMultiplierChanged: (Float) -> Unit = {},
) {
    private companion object {
        private const val TIMER_TICK_MS = 1000L
        private const val FADE_OUT_WINDOW_MS = 60_000L
    }

    private var sleepTimerJob: Job? = null
    private val _triggerTime = MutableStateFlow(-1L)
    val triggerTime: StateFlow<Long> = _triggerTime.asStateFlow()
    private val _pauseWhenSongEnd = MutableStateFlow(false)
    val pauseWhenSongEnd: StateFlow<Boolean> = _pauseWhenSongEnd.asStateFlow()
    private val _stopAfterCurrentSongOnTimeout = MutableStateFlow(false)
    val stopAfterCurrentSongOnTimeout: StateFlow<Boolean> = _stopAfterCurrentSongOnTimeout.asStateFlow()
    private val _fadeOutEnabled = MutableStateFlow(false)
    val fadeOutEnabled: StateFlow<Boolean> = _fadeOutEnabled.asStateFlow()
    val isActive: Boolean
        get() = _triggerTime.value != -1L || _pauseWhenSongEnd.value

    fun start(
        minute: Int,
        stopAfterCurrentSong: Boolean,
        fadeOut: Boolean,
    ) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        updateVolumeMultiplier(1f)
        _fadeOutEnabled.value = fadeOut

        if (minute == -1) {
            _pauseWhenSongEnd.value = true
            _stopAfterCurrentSongOnTimeout.value = false
            _triggerTime.value = -1L
            if (fadeOut) {
                sleepTimerJob =
                    scope.launch {
                        while (this@SleepTimerCore.isActive) {
                            updateVolumeMultiplierForCurrentSong()
                            delay(TIMER_TICK_MS)
                        }
                    }
            }
        } else {
            _pauseWhenSongEnd.value = false
            _stopAfterCurrentSongOnTimeout.value = stopAfterCurrentSong
            _triggerTime.value = currentTimeMillis() + minute.minutes.inWholeMilliseconds
            sleepTimerJob =
                scope.launch {
                    while (this@SleepTimerCore.isActive) {
                        val triggerTime = _triggerTime.value
                        if (triggerTime != -1L) {
                            val remainingMs = triggerTime - currentTimeMillis()
                            if (remainingMs <= 0L) {
                                _triggerTime.value = -1L
                                if (_stopAfterCurrentSongOnTimeout.value) {
                                    _pauseWhenSongEnd.value = true
                                    _stopAfterCurrentSongOnTimeout.value = false
                                    if (!_fadeOutEnabled.value) {
                                        break
                                    }
                                } else {
                                    completeTimerAndPause()
                                    break
                                }
                            } else if (_fadeOutEnabled.value && !_stopAfterCurrentSongOnTimeout.value) {
                                updateVolumeMultiplierForRemainingTime(remainingMs)
                            }
                        } else if (_pauseWhenSongEnd.value && _fadeOutEnabled.value) {
                            updateVolumeMultiplierForCurrentSong()
                        }

                        delay(TIMER_TICK_MS)
                    }
                }
        }
    }

    /**
     * Notify the sleep timer that the current song ended or changed. If "end of song" mode
     * is active, this will pause the player and deactivate the timer.
     */
    fun notifySongTransition() {
        if (_pauseWhenSongEnd.value) {
            completeTimerAndPause()
        }
    }

    fun clear() {
        reset()
    }

    private fun reset() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _pauseWhenSongEnd.value = false
        _stopAfterCurrentSongOnTimeout.value = false
        _fadeOutEnabled.value = false
        _triggerTime.value = -1L
        updateVolumeMultiplier(1f)
    }

    private fun completeTimerAndPause() {
        reset()
        pause()
    }

    private fun updateVolumeMultiplierForRemainingTime(remainingMs: Long) {
        updateVolumeMultiplier(volumeMultiplierForRemainingTime(remainingMs))
    }

    private fun updateVolumeMultiplierForCurrentSong() {
        val duration = durationMs()
        if (duration == null || duration <= 0) {
            updateVolumeMultiplier(1f)
            return
        }

        val remainingMs = (duration - positionMs()).coerceAtLeast(0L)
        updateVolumeMultiplierForRemainingTime(remainingMs)
    }

    private fun volumeMultiplierForRemainingTime(remainingMs: Long): Float {
        if (remainingMs >= FADE_OUT_WINDOW_MS) return 1f
        return (remainingMs.toFloat() / FADE_OUT_WINDOW_MS).coerceIn(0f, 1f)
    }

    private fun updateVolumeMultiplier(multiplier: Float) {
        onVolumeMultiplierChanged(multiplier)
    }
}

/** The stored automatic sleep timer preferences; times are "HH:mm". */
data class AutoSleepTimerSettings(
    val repeat: String,
    val startTime: String,
    val endTime: String,
    val defaultMinutes: Int,
    val customDays: String,
    val dayTimes: String,
)

/** Parses "0=09:00-23:00;1=22:00-06:00" into Map<dayIndex, Pair<start, end>>. */
fun parseDayTimes(raw: String): Map<Int, Pair<String, String>> {
    if (raw.isBlank()) return emptyMap()
    return raw
        .split(";")
        .mapNotNull { entry ->
            val parts = entry.split("=")
            if (parts.size != 2) return@mapNotNull null
            val dayIndex = parts[0].toIntOrNull() ?: return@mapNotNull null
            val times = parts[1].split("-")
            if (times.size != 2) return@mapNotNull null
            dayIndex to (times[0] to times[1])
        }.toMap()
}

private const val NANOS_PER_MINUTE = 60_000_000_000L
private val HH_MM = Regex("""(\d{2}):(\d{2})""")

private fun parseNanoOfDay(time: String): Long? {
    val (hour, minute) = HH_MM.matchEntire(time)?.destructured ?: return null
    if (hour.toInt() > 23 || minute.toInt() > 59) return null
    return (hour.toInt() * 60 + minute.toInt()) * NANOS_PER_MINUTE
}

/**
 * The minutes to start the automatic sleep timer with, or null when the current moment is outside
 * the configured window. [dayIndex] is 0 for Monday up to 6 for Sunday.
 */
fun shouldAutoStartSleepTimer(
    settings: AutoSleepTimerSettings,
    nowNanoOfDay: Long,
    dayIndex: Int,
): Int? {
    val isDayAllowed =
        when (settings.repeat) {
            "daily" -> true
            "weekdays" -> dayIndex in 0..4
            "weekends" -> dayIndex in 5..6
            // both groups active; per-day time handles the distinction
            "weekdays_weekends" -> true
            "custom" -> dayIndex in settings.customDays.split(",").mapNotNull { it.trim().toIntOrNull() }
            else -> false
        }
    if (!isDayAllowed) return null

    // "daily" uses the single global time window. All other modes store per-day times in the
    // dayTimes map so that e.g. weekdays and weekends can have different windows.
    val (startStr, endStr) =
        if (settings.repeat != "daily") {
            parseDayTimes(settings.dayTimes)[dayIndex] ?: (settings.startTime to settings.endTime)
        } else {
            settings.startTime to settings.endTime
        }
    val start = parseNanoOfDay(startStr) ?: return null
    val end = parseNanoOfDay(endStr) ?: return null

    // Support overnight ranges (e.g. 22:00-06:00) in addition to normal ranges
    val isTimeInRange =
        if (end > start) {
            nowNanoOfDay > start && nowNanoOfDay < end
        } else {
            nowNanoOfDay > start || nowNanoOfDay < end
        }
    return settings.defaultMinutes.takeIf { isTimeInRange }
}
