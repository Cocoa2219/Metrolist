package com.metrolist.music.eq

import com.metrolist.music.eq.data.ParametricEQ
import com.metrolist.music.eq.data.ParametricEQBand
import com.metrolist.music.eq.data.SavedEQProfile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EqualizerServiceTest {
    private class FakeSink : EqualizerSink {
        var applied: ParametricEQ? = null

        override fun applyProfile(parametricEQ: ParametricEQ) {
            applied = parametricEQ
        }

        override fun disable() {
            applied = null
        }

        override fun isEnabled() = applied != null
    }

    private val profile =
        SavedEQProfile(
            id = "id",
            name = "name",
            deviceModel = "model",
            bands = listOf(ParametricEQBand(frequency = 1000.0, gain = 3.0)),
            preamp = -3.0,
        )

    @Test
    fun profileSetBeforeAnySinkIsAppliedToLaterSinks() {
        val service = EqualizerService()
        assertTrue(service.applyProfile(profile).isSuccess)
        assertFalse(service.isInitialized())

        val first = FakeSink().also(service::addAudioProcessor)
        val second = FakeSink().also(service::addAudioProcessor)

        val expected = ParametricEQ(preamp = -3.0, bands = profile.bands)
        assertEquals(expected, first.applied)
        assertEquals(expected, second.applied)
        assertTrue(service.isEnabled())
    }

    @Test
    fun disableReachesEverySinkAndSticksForNewOnes() {
        val service = EqualizerService()
        val first = FakeSink().also(service::addAudioProcessor)
        service.applyProfile(profile)
        service.disable()
        assertNull(first.applied)
        assertFalse(service.isEnabled())

        val removed = FakeSink().also(service::addAudioProcessor)
        service.removeAudioProcessor(removed)
        service.applyProfile(profile)
        assertNull(removed.applied)
        assertEquals(profile.bands, first.applied?.bands)
    }
}
