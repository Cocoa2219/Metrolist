/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import com.metrolist.innertube.YouTube
import com.metrolist.innertube.pages.HistoryPage
import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.HistorySource
import com.metrolist.music.core.LocalDateTime
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.compareTo
import com.metrolist.music.core.daysUntil
import com.metrolist.music.core.ioDispatcher
import com.metrolist.music.core.minusDays
import com.metrolist.music.core.nowLocalDateTime
import com.metrolist.music.core.plusDays
import com.metrolist.music.core.startOfDay
import com.metrolist.music.core.startOfWeek
import com.metrolist.music.core.withDayOfMonth
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.utils.dataStore
import com.metrolist.music.utils.reportException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryStateHolder(
    private val scope: CoroutineScope,
    context: PlatformContext,
    database: MusicDatabase,
) {
    var historySource = MutableStateFlow(HistorySource.LOCAL)

    private val today = nowLocalDateTime().startOfDay()
    private val thisMonday = today.startOfWeek()
    private val lastMonday = thisMonday.minusDays(7)

    val historyPage = MutableStateFlow<HistoryPage?>(null)

    val events =
        context.dataStore.data
            .map { it[HideVideoSongsKey] ?: false }
            .distinctUntilChanged()
            .flatMapLatest { hideVideoSongs ->
                database
                    .historyEvents(
                        tomorrowStart = today.plusDays(1),
                        todayStart = today,
                        yesterdayStart = today.minusDays(1),
                        thisMondayStart = thisMonday,
                        lastMondayStart = lastMonday,
                    )
                    .map { events ->
                        events
                            .filter { !hideVideoSongs || !it.song.song.isVideo }
                            .groupBy { dateAgoOf(it.event.timestamp, today) }
                            .toList()
                            .sortedBy { (dateAgo, _) ->
                                when (dateAgo) {
                                    DateAgo.Today -> 0L
                                    DateAgo.Yesterday -> 1L
                                    DateAgo.ThisWeek -> 2L
                                    DateAgo.LastWeek -> 3L
                                    is DateAgo.Other -> dateAgo.date.daysUntil(today)
                                }
                            }.associate { (dateAgo, events) ->
                                dateAgo to events.distinctBy { it.song.id }
                            }
                    }
            }.stateIn(scope, SharingStarted.Lazily, emptyMap())

    init {
        fetchRemoteHistory()
    }

    fun fetchRemoteHistory() {
        scope.launch(ioDispatcher) {
            YouTube.musicHistory().onSuccess {
                historyPage.value = it
            }.onFailure {
                reportException(it)
            }
        }
    }
}

/** [today] is midnight of the current day. */
internal fun dateAgoOf(timestamp: LocalDateTime, today: LocalDateTime): DateAgo {
    val date = timestamp.startOfDay()
    val thisMonday = today.startOfWeek()
    val daysAgo = date.daysUntil(today).toInt()
    return when {
        daysAgo == 0 -> DateAgo.Today
        daysAgo == 1 -> DateAgo.Yesterday
        date >= thisMonday -> DateAgo.ThisWeek
        date >= thisMonday.minusDays(7) -> DateAgo.LastWeek
        else -> DateAgo.Other(date.withDayOfMonth(1))
    }
}

sealed class DateAgo {
    data object Today : DateAgo()

    data object Yesterday : DateAgo()

    data object ThisWeek : DateAgo()

    data object LastWeek : DateAgo()

    /** [date] is midnight of the first day of the month. */
    class Other(
        val date: LocalDateTime,
    ) : DateAgo() {
        override fun equals(other: Any?): Boolean {
            if (other is Other) return date == other.date
            return super.equals(other)
        }

        override fun hashCode(): Int = date.hashCode()
    }
}
