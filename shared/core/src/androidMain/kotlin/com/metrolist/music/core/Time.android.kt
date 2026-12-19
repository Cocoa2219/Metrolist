package com.metrolist.music.core

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

actual typealias LocalDateTime = java.time.LocalDateTime

actual fun nowLocalDateTime(): LocalDateTime = LocalDateTime.now()

actual fun LocalDateTime.toEpochMillisUtc(): Long = atZone(ZoneOffset.UTC).toInstant().toEpochMilli()

actual fun localDateTimeOfEpochMillisUtc(millis: Long): LocalDateTime =
    LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC)

actual fun localDateTimeOfEpochMillis(millis: Long): LocalDateTime =
    LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault())

actual val LocalDateTime.yearValue: Int get() = year
actual val LocalDateTime.monthNumber: Int get() = monthValue

actual fun elapsedRealtimeMillis(): Long = android.os.SystemClock.elapsedRealtime()
