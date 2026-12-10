package com.metrolist.music.constants

import android.net.ConnectivityManager
import com.metrolist.innertubex.extraction.AudioQuality as InnerTubeXAudioQuality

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
