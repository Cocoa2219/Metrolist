package com.metrolist.music.playback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SleepTimerCoreTest {
    private fun settings(
        repeat: String = "daily",
        start: String = "09:00",
        end: String = "23:00",
        customDays: String = "0,1,2,3,4",
        dayTimes: String = "",
    ) = AutoSleepTimerSettings(repeat, start, end, 30, customDays, dayTimes)

    private fun at(hour: Int, minute: Int = 0) = (hour * 60L + minute) * 60_000_000_000L

    @Test
    fun `parseDayTimes skips malformed entries`() {
        assertEquals(
            mapOf(0 to ("09:00" to "23:00"), 1 to ("22:00" to "06:00")),
            parseDayTimes("0=09:00-23:00;1=22:00-06:00;x=1-2;3=09:00;"),
        )
        assertEquals(emptyMap(), parseDayTimes(" "))
    }

    @Test
    fun `daily window excludes its bounds`() {
        assertEquals(30, shouldAutoStartSleepTimer(settings(), at(12), 6))
        assertNull(shouldAutoStartSleepTimer(settings(), at(9), 0))
        assertEquals(30, shouldAutoStartSleepTimer(settings(), at(9) + 1, 0))
        assertNull(shouldAutoStartSleepTimer(settings(), at(23), 0))
    }

    @Test
    fun `overnight window wraps past midnight`() {
        val overnight = settings(start = "22:00", end = "06:00")
        assertEquals(30, shouldAutoStartSleepTimer(overnight, at(23), 0))
        assertEquals(30, shouldAutoStartSleepTimer(overnight, at(5), 0))
        assertNull(shouldAutoStartSleepTimer(overnight, at(12), 0))
    }

    @Test
    fun `repeat modes filter the day and use per-day times`() {
        assertNull(shouldAutoStartSleepTimer(settings("weekdays"), at(12), 5))
        assertNull(shouldAutoStartSleepTimer(settings("weekends"), at(12), 4))
        assertNull(shouldAutoStartSleepTimer(settings("custom", customDays = "0, 2"), at(12), 1))
        assertEquals(30, shouldAutoStartSleepTimer(settings("custom", customDays = "0, 2"), at(12), 2))
        assertNull(shouldAutoStartSleepTimer(settings("unknown"), at(12), 0))
        val perDay = settings("weekdays_weekends", dayTimes = "5=13:00-14:00")
        assertNull(shouldAutoStartSleepTimer(perDay, at(12), 5))
        assertEquals(30, shouldAutoStartSleepTimer(perDay, at(12), 4))
        // "daily" ignores the per-day map
        assertEquals(30, shouldAutoStartSleepTimer(settings(dayTimes = "5=13:00-14:00"), at(12), 5))
    }

    @Test
    fun `malformed times never start the timer`() {
        assertNull(shouldAutoStartSleepTimer(settings(start = "9:00"), at(12), 0))
        assertNull(shouldAutoStartSleepTimer(settings(end = "24:00"), at(12), 0))
    }

    @Test
    fun `end of song mode pauses on the next transition`() {
        var pauses = 0
        val multipliers = mutableListOf<Float>()
        val timer = SleepTimerCore(CoroutineScope(Job()), { null }, { 0L }, { pauses++ }, { multipliers += it })
        timer.notifySongTransition()
        assertEquals(0, pauses)

        timer.start(minute = -1, stopAfterCurrentSong = false, fadeOut = false)
        assertTrue(timer.isActive)
        assertTrue(timer.pauseWhenSongEnd.value)
        assertEquals(-1L, timer.triggerTime.value)

        timer.notifySongTransition()
        assertEquals(1, pauses)
        assertFalse(timer.isActive)
        assertEquals(listOf(1f, 1f), multipliers)
    }

    @Test
    fun `clear deactivates a timed timer without pausing`() {
        var pauses = 0
        val scope = CoroutineScope(Job())
        val timer = SleepTimerCore(scope, { null }, { 0L }, { pauses++ })
        timer.start(minute = 5, stopAfterCurrentSong = true, fadeOut = true)
        assertTrue(timer.isActive)
        assertTrue(timer.triggerTime.value > 0)
        assertTrue(timer.stopAfterCurrentSongOnTimeout.value)

        timer.clear()
        assertFalse(timer.isActive)
        assertFalse(timer.fadeOutEnabled.value)
        assertEquals(0, pauses)
        scope.coroutineContext[Job]?.cancel()
    }
}
