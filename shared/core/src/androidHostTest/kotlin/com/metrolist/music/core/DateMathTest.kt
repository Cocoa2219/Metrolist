package com.metrolist.music.core

import java.time.DayOfWeek
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import com.metrolist.music.core.minusYears as commonMinusYears
import com.metrolist.music.core.plusMonths as commonPlusMonths
import com.metrolist.music.core.withDayOfMonth as commonWithDayOfMonth
import com.metrolist.music.core.withMonth as commonWithMonth

class DateMathTest {
    @Test
    fun matchesJavaTime() {
        val random = Random(38)
        repeat(20_000) {
            // 1600..2400, including leap days and month ends
            val date = localDateTimeOfEpochMillisUtc(random.nextLong(-11_676_096_000_000, 13_569_465_600_000))
            val other = localDateTimeOfEpochMillisUtc(random.nextLong(-11_676_096_000_000, 13_569_465_600_000))
            val months = random.nextLong(-500, 500)
            val day = random.nextInt(1, 29)
            val month = random.nextInt(1, 13)

            assertEquals(date.plusMonths(months), date.commonPlusMonths(months))
            assertEquals(date.minusYears(months), date.commonMinusYears(months))
            assertEquals(date.withDayOfMonth(day), date.commonWithDayOfMonth(day))
            assertEquals(date.withMonth(month), date.commonWithMonth(month))
            assertEquals(date.toLocalDate().atStartOfDay(), date.startOfDay())
            assertEquals(date.toLocalDate().with(DayOfWeek.MONDAY).atStartOfDay(), date.startOfWeek())
            assertEquals(ChronoUnit.DAYS.between(date.toLocalDate(), other.toLocalDate()), date.daysUntil(other))
            assertEquals(date.toEpochSecond(ZoneOffset.UTC), date.toEpochSecondsUtc())
            assertEquals(
                java.time.LocalDateTime.of(date.year, date.monthValue, date.dayOfMonth, date.hour, date.minute),
                localDateTimeOf(date.year, date.monthValue, date.dayOfMonth, date.hour, date.minute),
            )
        }
    }
}
