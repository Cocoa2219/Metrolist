package com.metrolist.music.core

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarIdentifierGregorian
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.localTimeZone
import platform.Foundation.secondsFromGMT
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeZoneForSecondsFromGMT

/** Holds the wall-clock time as the epoch milliseconds it would have in UTC, the form the database stores. */
actual class LocalDateTime(val epochMillisUtc: Long) : Comparable<LocalDateTime> {
    override fun compareTo(other: LocalDateTime): Int = epochMillisUtc.compareTo(other.epochMillisUtc)

    override fun equals(other: Any?): Boolean = other is LocalDateTime && other.epochMillisUtc == epochMillisUtc

    override fun hashCode(): Int = epochMillisUtc.hashCode()

    override fun toString(): String = NSDate.dateWithTimeIntervalSince1970(epochMillisUtc / 1000.0).toString()
}

actual fun nowLocalDateTime(): LocalDateTime {
    val now = NSDate()
    val offsetSeconds = NSTimeZone.localTimeZone.secondsFromGMT
    return LocalDateTime((now.timeIntervalSince1970 * 1000).toLong() + offsetSeconds * 1000)
}

actual fun LocalDateTime.toEpochMillisUtc(): Long = epochMillisUtc

actual fun localDateTimeOfEpochMillisUtc(millis: Long): LocalDateTime = LocalDateTime(millis)

actual fun localDateTimeOfEpochMillis(millis: Long): LocalDateTime {
    val offsetSeconds = NSTimeZone.localTimeZone.secondsFromGMTForDate(NSDate.dateWithTimeIntervalSince1970(millis / 1000.0))
    return LocalDateTime(millis + offsetSeconds * 1000)
}

private fun LocalDateTime.component(unit: ULong): Int {
    val calendar = NSCalendar(calendarIdentifier = NSCalendarIdentifierGregorian)
    calendar.timeZone = NSTimeZone.timeZoneForSecondsFromGMT(0)
    return calendar.component(unit, fromDate = NSDate.dateWithTimeIntervalSince1970(epochMillisUtc / 1000.0)).toInt()
}

actual val LocalDateTime.yearValue: Int get() = component(NSCalendarUnitYear)
actual val LocalDateTime.monthNumber: Int get() = component(NSCalendarUnitMonth)

// Unlike CLOCK_UPTIME_RAW, this clock keeps counting while the device sleeps.
actual fun elapsedRealtimeMillis(): Long = (platform.posix.clock_gettime_nsec_np(platform.posix.CLOCK_MONOTONIC_RAW.toUInt()) / 1_000_000uL).toLong()
