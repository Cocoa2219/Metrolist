package com.metrolist.music.ios

import com.metrolist.music.lyrics.LyricsTranslationHelper
import com.metrolist.music.lyrics.LyricsTranslationHelper.TranslationStatus
import com.metrolist.music.viewmodels.parseLyricsEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * An AI translation of a track's lyrics under way, done or failed. [error] is an Android string name
 * (ai_error_…); [message] the provider's own words, when it gave any.
 */
data class LyricsTranslationState(val translating: Boolean, val done: Boolean = false, val error: String? = null, val message: String? = null)

private val translationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** The helper's status is one for the app: it is only this track's while this track asked last. */
private val translatingTrack = MutableStateFlow<String?>(null)

fun lyricsTranslation(trackId: String): Flow<LyricsTranslationState> =
    combine(LyricsTranslationHelper.status, translatingTrack) { status, track ->
        if (track != trackId) return@combine LyricsTranslationState(translating = false)
        when (status) {
            is TranslationStatus.Translating -> LyricsTranslationState(translating = true)
            is TranslationStatus.Success -> LyricsTranslationState(translating = false, done = true)
            is TranslationStatus.Error -> LyricsTranslationState(translating = false, error = "ai_error_" + status.reason.name.lowercase(), message = status.message)
            else -> LyricsTranslationState(translating = false)
        }
    }

/**
 * Translates [trackId]'s stored lyrics with the AI settings, as Android's lyrics menu does. The helper
 * saves the translation on the lyrics row, so [lyrics] shows it; one made before in the same language
 * and mode is shown again without asking the provider.
 */
fun translateLyrics(trackId: String) {
    translationScope.launch {
        val database = SharedDependencies.database
        val stored = database.lyrics(trackId).first() ?: return@launch
        val settings = currentSettings()
        translatingTrack.value = trackId
        LyricsTranslationHelper.translateLyrics(
            lyrics = parseLyricsEntries(stored.lyrics),
            targetLanguage = settings.text(TextSetting.TRANSLATE_LANGUAGE),
            apiKey = settings.text(TextSetting.AI_API_KEY),
            baseUrl = settings.text(TextSetting.AI_BASE_URL),
            model = settings.text(TextSetting.AI_MODEL),
            mode = settings.text(TextSetting.TRANSLATE_MODE),
            scope = translationScope,
            provider = settings.text(TextSetting.AI_PROVIDER),
            deeplApiKey = settings.text(TextSetting.DEEPL_API_KEY),
            deeplFormality = settings.text(TextSetting.DEEPL_FORMALITY),
            songId = trackId,
            database = database,
        )
    }
}

fun cancelLyricsTranslation() {
    LyricsTranslationHelper.cancelTranslation()
}
