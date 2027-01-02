package com.metrolist.music.core

// Calendar arithmetic on the UTC-millis form, so both platforms share one implementation.
// On Android the java.time members of the same name win in platform code and give the same results.

private const val DAY_MILLIS = 86_400_000L

private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
    val y = (if (month <= 2) year - 1 else year).toLong()
    val era = y.floorDiv(400)
    val yearOfEra = y - era * 400
    val dayOfYear = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
    val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
    return era * 146_097 + dayOfEra - 719_468
}

private fun civilFromDays(days: Long): Triple<Int, Int, Int> {
    val z = days + 719_468
    val era = z.floorDiv(146_097)
    val dayOfEra = z - era * 146_097
    val yearOfEra = (dayOfEra - dayOfEra / 1_460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
    val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
    val mp = (5 * dayOfYear + 2) / 153
    val day = (dayOfYear - (153 * mp + 2) / 5 + 1).toInt()
    val month = (if (mp < 10) mp + 3 else mp - 9).toInt()
    val year = (yearOfEra + era * 400 + if (month <= 2) 1 else 0).toInt()
    return Triple(year, month, day)
}

private fun daysInMonth(year: Int, month: Int): Int =
    when (month) {
        2 -> if (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

private val LocalDateTime.epochDay: Long get() = toEpochMillisUtc().floorDiv(DAY_MILLIS)

private fun LocalDateTime.plusMillis(millis: Long) = localDateTimeOfEpochMillisUtc(toEpochMillisUtc() + millis)

fun localDateTimeOf(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0): LocalDateTime =
    localDateTimeOfEpochMillisUtc(daysFromCivil(year, month, day) * DAY_MILLIS + hour * 3_600_000L + minute * 60_000L)

fun LocalDateTime.toEpochSecondsUtc(): Long = toEpochMillisUtc().floorDiv(1000)

operator fun LocalDateTime.compareTo(other: LocalDateTime): Int = toEpochMillisUtc().compareTo(other.toEpochMillisUtc())

fun LocalDateTime.minusSeconds(seconds: Long): LocalDateTime = plusMillis(-seconds * 1000)

fun LocalDateTime.plusDays(days: Long): LocalDateTime = plusMillis(days * DAY_MILLIS)

fun LocalDateTime.minusDays(days: Long): LocalDateTime = plusDays(-days)

fun LocalDateTime.plusWeeks(weeks: Long): LocalDateTime = plusDays(weeks * 7)

fun LocalDateTime.minusWeeks(weeks: Long): LocalDateTime = plusDays(-weeks * 7)

/** Keeps the day of month, clamped to the length of the target month. */
fun LocalDateTime.plusMonths(months: Long): LocalDateTime {
    val millis = toEpochMillisUtc()
    val (year, month, day) = civilFromDays(epochDay)
    val monthIndex = year * 12L + (month - 1) + months
    val newYear = monthIndex.floorDiv(12).toInt()
    val newMonth = monthIndex.mod(12) + 1
    val newDay = minOf(day, daysInMonth(newYear, newMonth))
    return localDateTimeOfEpochMillisUtc(daysFromCivil(newYear, newMonth, newDay) * DAY_MILLIS + millis.mod(DAY_MILLIS))
}

fun LocalDateTime.minusMonths(months: Long): LocalDateTime = plusMonths(-months)

fun LocalDateTime.minusYears(years: Long): LocalDateTime = plusMonths(-years * 12)

fun LocalDateTime.withDayOfMonth(day: Int): LocalDateTime = plusDays((day - civilFromDays(epochDay).third).toLong())

fun LocalDateTime.withMonth(month: Int): LocalDateTime = plusMonths((month - civilFromDays(epochDay).second).toLong())

fun LocalDateTime.startOfDay(): LocalDateTime = localDateTimeOfEpochMillisUtc(epochDay * DAY_MILLIS)

/** Midnight of the Monday that starts this date's week. */
fun LocalDateTime.startOfWeek(): LocalDateTime = startOfDay().minusDays((epochDay + 3).mod(7L))

/** Whole calendar days from this date to [other], ignoring the time of day. */
fun LocalDateTime.daysUntil(other: LocalDateTime): Long = other.epochDay - epochDay
