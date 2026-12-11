/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.viewmodels

import com.metrolist.music.constants.HideVideoSongsKey
import com.metrolist.music.constants.MyTopFilter
import com.metrolist.music.constants.toLocalDateTime
import com.metrolist.music.core.PlatformContext
import com.metrolist.music.core.nowLocalDateTime
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.utils.dataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

class TopPlaylistStateHolder(
    scope: CoroutineScope,
    context: PlatformContext,
    database: MusicDatabase,
    val top: String,
) {
    val topPeriod = MutableStateFlow(MyTopFilter.ALL_TIME)

    @OptIn(ExperimentalCoroutinesApi::class)
    val topSongs =
        combine(
            topPeriod,
            context.dataStore.data.map { it[HideVideoSongsKey] ?: false }.distinctUntilChanged()
        ) { period, hideVideoSongs -> period to hideVideoSongs }
            .flatMapLatest { (period, hideVideoSongs) ->
                val now = nowLocalDateTime()
                database.mostPlayedSongs(
                    fromTimeStamp = period.toLocalDateTime(),
                    limit = top.toInt(),
                    offset = 0,
                    toTimeStamp = now
                ).map { songs ->
                    if (hideVideoSongs) songs.filter { !it.song.isVideo } else songs
                }
            }.stateIn(scope, SharingStarted.Lazily, emptyList())
}
