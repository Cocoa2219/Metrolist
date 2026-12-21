package com.metrolist.music.eq.data

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class SavedEQProfileTest {
    // The JSON shape existing installs have under "eq_profiles"; it must keep decoding.
    @Test
    fun decodesProfilesSavedByEarlierVersions() {
        val stored =
            """
            [
                {
                    "id": "sony_wh1000xm4_0",
                    "name": "Sony WH-1000XM4",
                    "deviceModel": "Sony WH-1000XM4",
                    "bands": [
                        { "frequency": 105.0, "gain": 8.8, "q": 0.7, "filterType": "LSC" },
                        { "frequency": 70.0, "gain": -6.7 }
                    ],
                    "preamp": -5.2,
                    "source": "oratory1990",
                    "rig": "GRAS 43AG-7",
                    "isCustom": true,
                    "addedTimestamp": 1700000000000
                }
            ]
            """.trimIndent()

        val profiles = Json { ignoreUnknownKeys = true }.decodeFromString<List<SavedEQProfile>>(stored)

        assertEquals(
            listOf(
                SavedEQProfile(
                    id = "sony_wh1000xm4_0",
                    name = "Sony WH-1000XM4",
                    deviceModel = "Sony WH-1000XM4",
                    bands =
                        listOf(
                            ParametricEQBand(105.0, 8.8, 0.7, FilterType.LSC),
                            ParametricEQBand(70.0, -6.7),
                        ),
                    preamp = -5.2,
                    source = "oratory1990",
                    rig = "GRAS 43AG-7",
                    isCustom = true,
                    addedTimestamp = 1700000000000,
                ),
            ),
            profiles,
        )
    }
}
