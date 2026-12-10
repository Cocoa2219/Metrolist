package com.metrolist.music.constants

import android.net.ConnectivityManager
import com.metrolist.innertubex.extraction.AudioQuality as InnerTubeXAudioQuality
import java.time.LocalDateTime

fun AudioQuality.toInnerTubeX(connectivityManager: ConnectivityManager): InnerTubeXAudioQuality =
    when (this) {
        AudioQuality.HIGH -> InnerTubeXAudioQuality.HIGH
        AudioQuality.LOW -> InnerTubeXAudioQuality.LOW
        AudioQuality.AUTO ->
            if (connectivityManager.isActiveNetworkMetered) {
                InnerTubeXAudioQuality.LOW
            } else {
                InnerTubeXAudioQuality.AUTO
            }
    }

fun MyTopFilter.toLocalDateTime(): LocalDateTime =
    when (this) {
        MyTopFilter.DAY -> {
            LocalDateTime.now()
                .minusDays(1)
        }

        MyTopFilter.WEEK -> {
            LocalDateTime.now()
                .minusWeeks(1)
        }

        MyTopFilter.MONTH -> {
            LocalDateTime.now()
                .minusMonths(1)
        }

        MyTopFilter.YEAR -> {
            LocalDateTime.now()
                .minusMonths(12)
        }

        MyTopFilter.ALL_TIME -> {
            LocalDateTime.of(1970, 1, 1, 0, 0)
        }
    }
