package com.metrolist.music.eq.audio

import com.metrolist.music.eq.data.FilterType
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BiquadFilterTest {
    @Test
    fun zeroGainPeakingFilterPassesSignalThrough() {
        val filter = BiquadFilter(sampleRate = 48000, frequency = 1000.0, gain = 0.0)
        listOf(0.5, -0.25, 0.125, 1.0).forEach { assertEquals(it, filter.processSample(it), 1e-12) }
    }

    @Test
    fun lowShelfBoostsDcByItsGainOnBothChannels() {
        val filter = BiquadFilter(sampleRate = 48000, frequency = 100.0, gain = 6.0, q = 0.7, filterType = FilterType.LSC)
        var out = 0.0 to 0.0
        repeat(48000) { out = filter.processStereo(1.0, -1.0) }
        val expected = 10.0.pow(6.0 / 20.0)
        assertTrue(abs(out.first - expected) < 1e-3, "left=${out.first}")
        assertTrue(abs(out.second + expected) < 1e-3, "right=${out.second}")

        filter.reset()
        assertTrue(abs(filter.processSample(0.0)) < 1e-12)
    }
}
