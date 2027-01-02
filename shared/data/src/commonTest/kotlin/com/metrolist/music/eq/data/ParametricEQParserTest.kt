package com.metrolist.music.eq.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ParametricEQParserTest {
    @Test
    fun parsesAutoEqFile() {
        val eq =
            ParametricEQParser.parseText(
                """
                Preamp: -5.2 dB
                Filter 1: ON LSC Fc 105 Hz Gain 8.8 dB Q 0.70
                Filter 2: ON PK Fc 70 Hz Gain -6.7 dB Q 0.29
                Filter 3: OFF PK Fc 1000 Hz Gain 2.0 dB Q 1.00
                Filter 4: ON HSC Fc 10000 Hz Gain +3 dB Q 0.70
                Filter 5: ON XX Fc 500 Hz Gain 1.0 dB Q 1.00
                Device: Example
                """.trimIndent(),
            )

        assertEquals(-5.2, eq.preamp)
        assertEquals(
            listOf(
                ParametricEQBand(105.0, 8.8, 0.70, FilterType.LSC),
                ParametricEQBand(70.0, -6.7, 0.29, FilterType.PK),
                ParametricEQBand(10000.0, 3.0, 0.70, FilterType.HSC),
            ),
            eq.bands,
        )
        assertEquals(mapOf("Device" to "Example"), eq.metadata)
        assertTrue(ParametricEQParser.validate(eq).isEmpty())
    }

    @Test
    fun validateReportsOutOfRangeValues() {
        assertEquals(
            listOf("EQ profile must have at least one band"),
            ParametricEQParser.validate(ParametricEQParser.parseText("")),
        )
        val errors =
            ParametricEQParser.validate(
                ParametricEQ(preamp = 60.0, bands = listOf(ParametricEQBand(frequency = 0.0, gain = 40.0, q = 0.0))),
            )
        assertEquals(4, errors.size)
    }
}
