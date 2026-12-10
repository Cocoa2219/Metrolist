package com.metrolist.music.eq

import com.metrolist.music.eq.data.ParametricEQ

/** A platform audio stage that [EqualizerService] drives. */
interface EqualizerSink {
    fun applyProfile(parametricEQ: ParametricEQ)

    fun disable()

    fun isEnabled(): Boolean
}
