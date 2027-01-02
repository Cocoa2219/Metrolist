package com.metrolist.music.core

import kotlin.time.Clock

/** A wall-clock date and time without a zone: `java.time.LocalDateTime` on Android. */
expect class LocalDateTime

/** The current date and time in the device's time zone. */
expect fun nowLocalDateTime(): LocalDateTime

/** Milliseconds since the epoch, reading this date and time as UTC. This is how the database stores it. */
expect fun LocalDateTime.toEpochMillisUtc(): Long

expect fun localDateTimeOfEpochMillisUtc(millis: Long): LocalDateTime

/** The wall-clock date and time the device's time zone shows at this instant. */
expect fun localDateTimeOfEpochMillis(millis: Long): LocalDateTime

/** The calendar year and month (1-12). */
expect val LocalDateTime.yearValue: Int
expect val LocalDateTime.monthNumber: Int

/** Milliseconds since the epoch, like `System.currentTimeMillis()`. */
fun currentTimeMillis(): Long = Clock.System.now().toEpochMilliseconds()

/** Milliseconds on a clock that never jumps and keeps counting while the device sleeps, like `SystemClock.elapsedRealtime()`. */
expect fun elapsedRealtimeMillis(): Long
