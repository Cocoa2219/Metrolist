/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.constants

import com.metrolist.music.ui.screens.OptionStats
import com.metrolist.music.core.LocalDateTime
import com.metrolist.music.core.localDateTimeOf
import com.metrolist.music.core.minusDays
import com.metrolist.music.core.minusMonths
import com.metrolist.music.core.minusWeeks
import com.metrolist.music.core.minusYears
import com.metrolist.music.core.nowLocalDateTime
import com.metrolist.music.core.withDayOfMonth
import com.metrolist.music.core.withMonth

enum class StatPeriod {
    WEEK_1,
    MONTH_1,
    MONTH_3,
    MONTH_6,
    YEAR_1,
    ALL,
    ;

    fun toLocalDateTime(): LocalDateTime =
        when (this) {
            WEEK_1 ->
                nowLocalDateTime()
                    .minusWeeks(1)

            MONTH_1 ->
                nowLocalDateTime()
                    .minusMonths(1)

            MONTH_3 ->
                nowLocalDateTime()
                    .minusMonths(3)

            MONTH_6 ->
                nowLocalDateTime()
                    .minusMonths(6)

            YEAR_1 ->
                nowLocalDateTime()
                    .minusMonths(12)

            ALL -> localDateTimeOf(1970, 1, 1)
        }
}

fun statToPeriod(
    selection: OptionStats,
    test: Int,
): LocalDateTime =
    when (selection) {
        OptionStats.WEEKS -> {
            nowLocalDateTime()
                .minusWeeks(test.toLong())
                .minusDays(1)
        }

        OptionStats.MONTHS -> {
            nowLocalDateTime()
                .withDayOfMonth(1)
                .minusMonths(test.toLong())
        }

        OptionStats.YEARS -> {
            nowLocalDateTime()
                .withDayOfMonth(1)
                .withMonth(1)
                .minusYears(test.toLong())
        }

        OptionStats.CONTINUOUS -> {
            val index = if (test >= StatPeriod.entries.size) 0 else test
            StatPeriod.entries[index].toLocalDateTime()
        }
    }

fun MyTopFilter.toLocalDateTime(): LocalDateTime =
    when (this) {
        MyTopFilter.DAY -> {
            nowLocalDateTime()
                .minusDays(1)
        }

        MyTopFilter.WEEK -> {
            nowLocalDateTime()
                .minusWeeks(1)
        }

        MyTopFilter.MONTH -> {
            nowLocalDateTime()
                .minusMonths(1)
        }

        MyTopFilter.YEAR -> {
            nowLocalDateTime()
                .minusMonths(12)
        }

        MyTopFilter.ALL_TIME -> {
            localDateTimeOf(1970, 1, 1)
        }
    }
