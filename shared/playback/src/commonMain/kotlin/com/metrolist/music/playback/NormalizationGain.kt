package com.metrolist.music.playback

import com.metrolist.music.constants.LoudnessLevel
import kotlin.math.pow

fun normalizationGainMb(
    loudnessDb: Double?,
    perceptualLoudnessDb: Double?,
    targetLufs: Float,
): Int? {
    val measuredLufs = perceptualLoudnessDb ?: loudnessDb?.let { it + LoudnessLevel.AGGRESSIVE.targetLufs }
    return measuredLufs
        ?.let { (-(it - targetLufs) * 100.0).toInt() }
        ?.coerceIn(-1500, 300)
}

/** [gainMb] as a share of full volume, for a player that can only turn a track down: a boost is left out. */
fun attenuationOf(gainMb: Int?): Float = 10f.pow((gainMb ?: 0).coerceAtMost(0) / 2000f)
