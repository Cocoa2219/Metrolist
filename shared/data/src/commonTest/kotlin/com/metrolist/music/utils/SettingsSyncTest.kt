package com.metrolist.music.utils

import com.metrolist.innertube.models.YouTubeLocale
import com.metrolist.music.constants.SYSTEM_DEFAULT
import com.metrolist.music.core.LocaleInfo
import kotlin.test.Test
import kotlin.test.assertEquals

class SettingsSyncTest {
    private val german = LocaleInfo("de", "DE", "de-DE")
    private val taiwan = LocaleInfo("zh", "TW", "zh-TW")

    @Test
    fun `explicit content settings win`() {
        assertEquals(YouTubeLocale(gl = "JP", hl = "ja"), youTubeLocale("JP", "ja", taiwan, german))
    }

    @Test
    fun `system default follows the app language, then the system country`() {
        assertEquals(YouTubeLocale(gl = "TW", hl = "zh-TW"), youTubeLocale(SYSTEM_DEFAULT, SYSTEM_DEFAULT, taiwan, german))
        assertEquals(YouTubeLocale(gl = "DE", hl = "de"), youTubeLocale(null, null, LocaleInfo("de", "", "de"), german))
    }

    @Test
    fun `unknown locales fall back to US English`() {
        val unknown = LocaleInfo("xx", "XX", "xx-XX")
        assertEquals(YouTubeLocale(gl = "US", hl = "en"), youTubeLocale(null, null, unknown, unknown))
    }
}
