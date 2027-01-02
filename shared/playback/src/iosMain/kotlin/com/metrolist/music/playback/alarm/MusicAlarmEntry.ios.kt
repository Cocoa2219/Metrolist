package com.metrolist.music.playback.alarm

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarMatchNextTime
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

actual fun nextTriggerMillis(hour: Int, minute: Int): Long {
    val next =
        NSCalendar.currentCalendar.nextDateAfterDate(
            NSDate(),
            matchingHour = hour.toLong(),
            minute = minute.toLong(),
            second = 0,
            options = NSCalendarMatchNextTime,
        ) ?: return -1L
    return (next.timeIntervalSince1970 * 1000).toLong()
}
