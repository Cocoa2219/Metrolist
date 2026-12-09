package com.metrolist.music.ui.menu

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlin.math.roundToInt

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

/**
 * Settings shown under the lyrics, so their effect is visible while they change. [contentColor] is
 * the player's text color; selected pills use [accentColor] with [onAccentColor].
 */
@Composable
fun LyricsQuickSettings(
    lyricsProvider: () -> LyricsEntity?,
    song: SongEntity?,
    contentColor: Color,
    accentColor: Color,
    onAccentColor: Color,
    onMoreOptions: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val database = LocalDatabase.current
    val translations = rememberLyricsTranslations(lyricsProvider)
    val (furigana, onFuriganaChange) = rememberPreference(LyricsFuriganaKey, defaultValue = true)
    val romanize = song?.romanizeLyrics ?: true
    var offset by remember(song?.id) { mutableIntStateOf(song?.lyricsOffset ?: 0) }
    fun saveOffset() {
        song?.takeIf { it.lyricsOffset != offset }?.let { database.query { upsert(it.copy(lyricsOffset = offset)) } }
    }
    fun setOffset(value: Int) {
        offset = value.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)
        saveOffset()
    }
    val stepColors = IconButtonDefaults.filledIconButtonColors(
        containerColor = contentColor.copy(alpha = 0.12f),
        contentColor = contentColor,
    )

    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Column(modifier = modifier.padding(vertical = 12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TogglePill(romanize, accentColor, onAccentColor, contentColor, stringResource(R.string.lyrics_romanize_chip), onClick = {
                    song?.let { database.query { upsert(it.copy(romanizeLyrics = !romanize, lyricsOffset = offset)) } }
                }) {
                    Icon(painterResource(R.drawable.language_japanese_kana), contentDescription = null, modifier = Modifier.size(PillIconSize))
                }
                TogglePill(furigana, accentColor, onAccentColor, contentColor, stringResource(R.string.lyrics_furigana_chip), onClick = {
                    onFuriganaChange(!furigana)
                }) {
                    FuriganaGlyph()
                }
                if (translations.available) {
                    TranslationPicker(translations, accentColor, onAccentColor, contentColor, Modifier.weight(1f, fill = false))
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onMoreOptions) {
                    Icon(painterResource(R.drawable.more_horiz), contentDescription = stringResource(R.string.more_options), modifier = Modifier.size(PillIconSize))
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 16.dp),
            ) {
                Text(
                    text = stringResource(R.string.lyrics_offset),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { setOffset(0) }, enabled = offset != 0) {
                    Icon(
                        painterResource(R.drawable.replay),
                        contentDescription = stringResource(R.string.reset),
                        tint = if (offset != 0) contentColor else contentColor.copy(alpha = 0.38f),
                        modifier = Modifier.size(PillIconSize),
                    )
                }
                IconButton(onClick = onDone, colors = stepColors, modifier = Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.check), contentDescription = stringResource(R.string.close), modifier = Modifier.size(PillIconSize))
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(top = 8.dp),
            ) {
                IconButton(onClick = { setOffset(offset - OFFSET_STEP_MS) }, colors = stepColors, modifier = Modifier.size(StepButtonSize)) {
                    Icon(painterResource(R.drawable.remove), contentDescription = null, modifier = Modifier.size(28.dp))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = if (offset > 0) "+$offset" else "$offset",
                            style = MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "ms",
                            style = MaterialTheme.typography.titleMedium,
                            color = contentColor.copy(alpha = 0.7f),
                            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                        )
                    }
                    Text(
                        text = stringResource(
                            when {
                                offset > 0 -> R.string.lyrics_offset_earlier
                                offset < 0 -> R.string.lyrics_offset_later
                                else -> R.string.lyrics_offset_in_sync
                            },
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = contentColor.copy(alpha = 0.7f),
                    )
                }
                IconButton(onClick = { setOffset(offset + OFFSET_STEP_MS) }, colors = stepColors, modifier = Modifier.size(StepButtonSize)) {
                    Icon(painterResource(R.drawable.add), contentDescription = null, modifier = Modifier.size(28.dp))
                }
            }

            // Dragging only moves the number; the lyrics follow once the thumb is let go.
            Slider(
                value = offset.coerceIn(-SLIDER_RANGE_MS, SLIDER_RANGE_MS).toFloat(),
                onValueChange = { offset = (it / OFFSET_STEP_MS).roundToInt() * OFFSET_STEP_MS },
                onValueChangeFinished = ::saveOffset,
                valueRange = -SLIDER_RANGE_MS.toFloat()..SLIDER_RANGE_MS.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = contentColor,
                    activeTrackColor = contentColor,
                    inactiveTrackColor = contentColor.copy(alpha = 0.24f),
                ),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun TogglePill(
    selected: Boolean,
    accentColor: Color,
    onAccentColor: Color,
    contentColor: Color,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        selected = selected,
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) accentColor else Color.Transparent,
        contentColor = if (selected) onAccentColor else contentColor,
        border = if (selected) null else BorderStroke(1.dp, contentColor.copy(alpha = 0.4f)),
        modifier = modifier.height(PillHeight).semantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 16.dp)) { content() }
    }
}

/** 振り仮名 with its reading over the kanji, the way furigana looks in the lyrics. */
@Composable
private fun FuriganaGlyph() {
    Row(verticalAlignment = Alignment.Bottom) {
        listOf("振" to "ふ", "り" to "", "仮" to "が", "名" to "な").forEach { (base, ruby) ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(ruby, fontSize = 8.sp, lineHeight = 9.sp)
                Text(base, fontSize = 15.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

/** Translation opens a selector, so its pill carries a dropdown arrow and the chosen translation. */
@Composable
private fun TranslationPicker(
    translations: LyricsTranslations,
    accentColor: Color,
    onAccentColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val stored = translations.stored
    val fromLyrics = stringResource(R.string.translation_from_lyrics)
    val off = stringResource(R.string.saved_translations_off)
    Box(modifier) {
        TogglePill(translations.shown, accentColor, onAccentColor, contentColor, stringResource(R.string.lyrics_translation), onClick = { expanded = true }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(painterResource(R.drawable.translate), contentDescription = null, modifier = Modifier.size(PillIconSize))
                Text(
                    text = if (!translations.shown) off else stored.active?.let { translationLabel(it) } ?: fromLyrics,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(painterResource(R.drawable.expand_more), contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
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
            item(off, !translations.shown) { translations.hide() }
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

private val PillHeight = 44.dp
private val PillIconSize = 24.dp
private val StepButtonSize = 64.dp
private const val OFFSET_STEP_MS = 50
private const val SLIDER_RANGE_MS = 2_000
private const val MAX_OFFSET_MS = 15_000
