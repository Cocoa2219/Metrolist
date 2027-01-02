package com.metrolist.music.constants

import com.metrolist.innertubex.extraction.AudioQuality as InnerTubeXAudioQuality
import kotlin.test.Test
import kotlin.test.assertEquals

class AudioQualityTest {
    @Test
    fun `explicit settings ignore the network`() {
        for (metered in listOf(false, true)) {
            assertEquals(InnerTubeXAudioQuality.HIGH, AudioQuality.HIGH.toInnerTubeX(metered))
            assertEquals(InnerTubeXAudioQuality.LOW, AudioQuality.LOW.toInnerTubeX(metered))
        }
    }

    @Test
    fun `auto drops to low on a metered network`() {
        assertEquals(InnerTubeXAudioQuality.AUTO, AudioQuality.AUTO.toInnerTubeX(isMetered = false))
        assertEquals(InnerTubeXAudioQuality.LOW, AudioQuality.AUTO.toInnerTubeX(isMetered = true))
    }
}
