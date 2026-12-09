package com.metrolist.music.ui.menu

import androidx.annotation.DrawableRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.music.LocalDatabase
import com.metrolist.music.R
import com.metrolist.music.constants.AiProviderKey
import com.metrolist.music.constants.DeeplApiKey
import com.metrolist.music.constants.LyricsFuriganaKey
import com.metrolist.music.constants.OpenRouterApiKey
import com.metrolist.music.db.MusicDatabase
import com.metrolist.music.db.entities.LyricsEntity
import com.metrolist.music.db.entities.SongEntity
import com.metrolist.music.lyrics.LyricsTranslationHelper
import com.metrolist.music.lyrics.StoredTranslations
import com.metrolist.music.lyrics.TtmlLyrics
import com.metrolist.music.lyrics.isTtml
import com.metrolist.music.lyrics.storedTranslations
import com.metrolist.music.lyrics.withTranslations
import com.metrolist.music.utils.rememberPreference

internal class LyricsTranslations(
    val stored: StoredTranslations,
    val hasSource: Boolean,
    val canTranslate: Boolean,
    val shown: Boolean,
    private val lyricsProvider: () -> LyricsEntity?,
    private val database: MusicDatabase,
) {
    val available: Boolean get() = canTranslate || hasSource || stored.translations.isNotEmpty()

    // The lyrics views reload translations whenever the lyrics row changes.
    fun update(update: (StoredTranslations) -> StoredTranslations) {
        val lyrics = lyricsProvider() ?: return
        database.query { upsert(lyrics.withTranslations(update(lyrics.storedTranslations()))) }
    }

    // A chosen translation, or the one the lyrics came with, shows again; otherwise one is made.
    fun show() {
        if (stored.selected >= 0 || hasSource) update { it.copy(shown = true) }
        else LyricsTranslationHelper.triggerManualTranslation()
    }

    fun hide() = update { it.copy(shown = false) }

    fun select(index: Int) = update { it.copy(selected = index, shown = true) }
}

@Composable
internal fun rememberLyricsTranslations(lyricsProvider: () -> LyricsEntity?): LyricsTranslations {
    val database = LocalDatabase.current
    val openRouterApiKey by rememberPreference(OpenRouterApiKey, "")
    val deeplApiKey by rememberPreference(DeeplApiKey, "")
    val aiProvider by rememberPreference(AiProviderKey, "OpenRouter")
    // The helper holds whether translations are on, which survives the menu closing.
    val shown by LyricsTranslationHelper.hasActiveTranslations.collectAsStateWithLifecycle()
    val lyrics = lyricsProvider()
    val stored = remember(lyrics?.translatedLyrics) { lyrics?.storedTranslations() ?: StoredTranslations() }
    val hasSource = remember(lyrics?.lyrics) {
        lyrics?.lyrics?.takeIf(::isTtml)?.let { ttml ->
            TtmlLyrics.parse(ttml).any { it.sourceTranslation != null }
        } == true
    }
    val canTranslate = if (aiProvider == "DeepL") deeplApiKey.isNotBlank() else openRouterApiKey.isNotBlank()
    return LyricsTranslations(stored, hasSource, canTranslate, shown, lyricsProvider, database)
}

/** Settings shown over the lyrics, so their effect is visible while they change. */
@Composable
fun LyricsQuickSettings(
    lyricsProvider: () -> LyricsEntity?,
    song: SongEntity?,
    onMoreOptions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val database = LocalDatabase.current
    val translations = rememberLyricsTranslations(lyricsProvider)
    val (furigana, onFuriganaChange) = rememberPreference(LyricsFuriganaKey, defaultValue = true)
    val romanize = song?.romanizeLyrics ?: true
    var offset by remember(song?.id) { mutableIntStateOf(song?.lyricsOffset ?: 0) }
    fun setOffset(value: Int) {
        offset = value.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)
        song?.let { database.query { upsert(it.copy(lyricsOffset = offset)) } }
    }

    Column(
        modifier = modifier.padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingChip(R.drawable.language_korean_latin, stringResource(R.string.lyrics_romanize_chip), romanize) {
                song?.let { database.query { upsert(it.copy(romanizeLyrics = !romanize, lyricsOffset = offset)) } }
            }
            SettingChip(R.drawable.language_japanese_kana, stringResource(R.string.lyrics_furigana_chip), furigana) {
                onFuriganaChange(!furigana)
            }
            if (translations.available) TranslationPicker(translations)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.lyrics_offset_chip),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { setOffset(offset - OFFSET_STEP_MS) }) {
                Icon(painterResource(R.drawable.remove), contentDescription = null)
            }
            Text(
                text = "${if (offset >= 0) "+" else ""}${offset}ms",
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 64.dp),
            )
            IconButton(onClick = { setOffset(offset + OFFSET_STEP_MS) }) {
                Icon(painterResource(R.drawable.add), contentDescription = null)
            }
            IconButton(onClick = { setOffset(0) }, enabled = offset != 0) {
                Icon(painterResource(R.drawable.replay), contentDescription = stringResource(R.string.reset))
            }
            IconButton(onClick = onMoreOptions) {
                Icon(painterResource(R.drawable.more_horiz), contentDescription = stringResource(R.string.more_options))
            }
        }
    }
}

@Composable
private fun SettingChip(@DrawableRes icon: Int, description: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Icon(painterResource(icon), contentDescription = description, modifier = Modifier.size(FilterChipDefaults.IconSize)) },
    )
}

/** Translation opens a selector, so its chip carries a dropdown arrow and the chosen translation. */
@Composable
private fun TranslationPicker(translations: LyricsTranslations) {
    var expanded by remember { mutableStateOf(false) }
    val stored = translations.stored
    val fromLyrics = stringResource(R.string.translation_from_lyrics)
    Box {
        FilterChip(
            selected = translations.shown,
            onClick = { expanded = true },
            label = {
                Text(
                    if (!translations.shown) stringResource(R.string.saved_translations_off)
                    else stored.active?.let { translationLabel(it) } ?: fromLyrics,
                )
            },
            leadingIcon = {
                Icon(painterResource(R.drawable.translate), contentDescription = stringResource(R.string.lyrics_translation), modifier = Modifier.size(FilterChipDefaults.IconSize))
            },
            trailingIcon = {
                Icon(painterResource(R.drawable.expand_more), contentDescription = null, modifier = Modifier.size(FilterChipDefaults.IconSize))
            },
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            @Composable
            fun item(text: String, checked: Boolean, onClick: () -> Unit) = DropdownMenuItem(
                text = { Text(text) },
                onClick = {
                    onClick()
                    expanded = false
                },
                trailingIcon = if (checked) {
                    { Icon(painterResource(R.drawable.check), contentDescription = null) }
                } else null,
            )
            item(stringResource(R.string.saved_translations_off), !translations.shown) { translations.hide() }
            if (translations.hasSource) {
                item(fromLyrics, translations.shown && stored.active == null) { translations.select(-1) }
            }
            stored.translations.forEachIndexed { index, translation ->
                item(translationLabel(translation), translations.shown && stored.active == translation) { translations.select(index) }
            }
            if (translations.canTranslate) {
                item(stringResource(R.string.translate_with_ai), false) { LyricsTranslationHelper.triggerManualTranslation() }
            }
        }
    }
}

private const val OFFSET_STEP_MS = 50
private const val MAX_OFFSET_MS = 15_000
