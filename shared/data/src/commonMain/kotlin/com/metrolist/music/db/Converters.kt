/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.db

import androidx.room.TypeConverter
import com.metrolist.music.core.LocalDateTime
import com.metrolist.music.core.localDateTimeOfEpochMillisUtc
import com.metrolist.music.core.toEpochMillisUtc

class Converters {
    @TypeConverter
    fun fromTimestamp(value: Long?): LocalDateTime? = value?.let(::localDateTimeOfEpochMillisUtc)

    @TypeConverter
    fun dateToTimestamp(date: LocalDateTime?): Long? = date?.toEpochMillisUtc()
}
