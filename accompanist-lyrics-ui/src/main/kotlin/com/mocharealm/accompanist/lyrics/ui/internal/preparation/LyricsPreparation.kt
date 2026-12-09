// Modified by Metrolist: keeps a space between adjacent word captions, starts captions of
// end-aligned words after their leading space, moves a caption that would be split across
// wrapped rows to a line caption, times each caption by the source syllables it reads, splits
// words only when wider than the full width, never breaks rows inside a captioned syllable, and
// lets a caption span every part of its syllable. Draws ruby above the text, growing a row only by
// as much as its ruby would otherwise overlap the row above.
package com.mocharealm.accompanist.lyrics.ui.internal.preparation

import com.mocharealm.accompanist.lyrics.ui.internal.text.*
import com.mocharealm.accompanist.lyrics.ui.preparation.*

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.isSpecified
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.core.model.karaoke.copy
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import com.mocharealm.accompanist.lyrics.ui.profile.LyricsProfile
import com.mocharealm.accompanist.lyrics.ui.preparation.MeasuredLyricsLine
import com.mocharealm.accompanist.lyrics.ui.internal.text.resolveProfiles
import com.mocharealm.accompanist.lyrics.ui.internal.text.isRtl

private data class PreparedAtom(
    val profile: LyricsProfile,
    val group: PreparedGroup,
    val sourceText: String,
    val phoneticGapBefore: Float = 0f,
)

private const val RubyScale = 0.42f
private const val RubyGap = 2f
/** How far, in dp, a first row's ruby may rise into the line's vertical padding. */
private const val FirstRowRubyAllowance = 6f

/** Measured ruby of one line, with where each unit's layout text starts in the line. */
private class RubyLayout(
    val spans: List<Pair<LyricsRuby, TextLayoutResult>>,
    val unitOffsets: Map<PreparedTextUnit, Int>,
    val fontPx: Float,
    val rubyPx: Float,
) {
    fun lineRange(unit: PreparedTextUnit): IntRange? {
        val offset = unitOffsets[unit] ?: return null
        val range = unit.text.sourceRange ?: return null
        return offset + range.min until offset + range.max
    }
}

/** Row assembly products, including the per-unit row index and x used to blend both variants. */
private class PreparedRowLayout(
    val rows: List<PreparedRow>,
    val rowOf: IntArray,
    val xOf: FloatArray,
    val height: Float,
)

/**
 * Prepare the entire scene before publishing it. The cache also shares nested/top-level
 * accompaniment.
 */
internal fun prepareLyricsInternal(
    lyrics: SyncedLyrics,
    profiles: List<LyricsProfile>,
    measurer: TextMeasurer,
    normalStyle: TextStyle,
    accompanimentStyle: TextStyle,
    phoneticStyle: TextStyle,
    width: Float,
    density: Float,
    showPhonetic: Boolean,
    fontScale: Float = 1f,
    translationStyle: TextStyle,
    ruby: LyricsRubyProvider? = null,
): PreparedLyrics {
    val cache = mutableMapOf<KaraokeLine, PreparedLine>()
    val sweepWidths = mutableMapOf<TextStyle, Float>()
    val sides =
        lyrics.lines.map { line ->
            val rtl =
                when (line) {
                    is KaraokeLine -> line.syllables.joinToString("") { it.content }.isRtl()
                    is SyncedLine -> line.content.isRtl()
                    else -> false
                }
            if (line is KaraokeLine && line.alignment == KaraokeAlignment.End) !rtl else rtl
        }
    val layoutWidth = if (sides.any { it } && sides.any { !it }) width * 0.8f else width
    return PreparedLyrics(
        lyrics.lines.map { line ->
            when (line) {
                is KaraokeLine ->
                    prepareLine(
                        line,
                        profiles,
                        measurer,
                        normalStyle,
                        accompanimentStyle,
                        phoneticStyle,
                        translationStyle,
                        width,
                        density,
                        showPhonetic,
                        true,
                        cache,
                        sweepWidths,
                        layoutWidth,
                        fontScale,
                        ruby,
                    )
                is SyncedLine ->
                    prepareLine(
                        KaraokeLine.MainKaraokeLine(
                            listOf(KaraokeSyllable(line.content, line.start, line.end, languageTag = line.languageTag)),
                            line.translation,
                            KaraokeAlignment.Start,
                            line.start,
                            line.end,
                            phonetic = line.phonetic,
                            languageTag = line.languageTag,
                        ),
                        profiles,
                        measurer,
                        normalStyle,
                        accompanimentStyle,
                        phoneticStyle,
                        translationStyle,
                        width,
                        density,
                        showPhonetic,
                        false,
                        mutableMapOf(),
                        sweepWidths,
                        layoutWidth,
                        fontScale,
                        ruby,
                    )
                else -> null
            }
        }
    )
}

/** All shaping, grouping, wrapping and geometry is completed before this value is published. */
internal fun prepareLyricsLineInternal(
    line: KaraokeLine,
    profiles: List<LyricsProfile>,
    measurer: TextMeasurer,
    normalStyle: TextStyle,
    accompanimentStyle: TextStyle,
    phoneticStyle: TextStyle,
    width: Float,
    density: Float,
    showPhonetic: Boolean,
    animate: Boolean = true,
    fontScale: Float = 1f,
    translationStyle: TextStyle,
    ruby: LyricsRubyProvider? = null,
): PreparedLine =
    prepareLine(
        line,
        profiles,
        measurer,
        normalStyle,
        accompanimentStyle,
        phoneticStyle,
        translationStyle,
        width,
        density,
        showPhonetic,
        animate,
        mutableMapOf(),
        mutableMapOf(),
        fontScale = fontScale,
        ruby = ruby,
    )

private fun prepareLine(
    line: KaraokeLine,
    profiles: List<LyricsProfile>,
    measurer: TextMeasurer,
    normalStyle: TextStyle,
    accompanimentStyle: TextStyle,
    phoneticStyle: TextStyle,
    translationStyle: TextStyle,
    width: Float,
    density: Float,
    showPhonetic: Boolean,
    animate: Boolean,
    cache: MutableMap<KaraokeLine, PreparedLine>,
    sweepWidths: MutableMap<TextStyle, Float>,
    layoutWidth: Float = width,
    fontScale: Float = 1f,
    ruby: LyricsRubyProvider? = null,
): PreparedLine {
    cache[line]?.let {
        return it
    }
    require(width.isFinite() && width > 0f) { "Prepared lyrics require a finite, positive width" }
    val accompaniment = line is KaraokeLine.AccompanimentKaraokeLine
    val style =
        (if (accompaniment) accompanimentStyle else normalStyle).copy(
            textMotion = TextMotion.Animated,
            lineBreak = LineBreak.Paragraph,
        )
    val animatedPhoneticStyle = phoneticStyle.copy(textMotion = TextMotion.Animated)
    val animatedTranslationStyle =
        translationStyle.copy(
            textMotion = TextMotion.Animated,
            lineBreak = LineBreak.Paragraph,
        )
    val sweepFadeWidth =
        sweepWidths.getOrPut(style) {
            measurer
                .measure("M", style, softWrap = false)
                .size
                .width
                .toFloat()
                .takeIf { it.isFinite() && it > 0f }
                ?: 0.001f
        }
    val rtl = line.syllables.joinToString("") { it.content }.isRtl()
    val rightAligned = if (line.alignment == KaraokeAlignment.End) !rtl else rtl
    val measuredLine =
        MeasuredLyricsLine(
            measurer.measure(
                line.syllables.joinToString("") { it.content },
                style,
                softWrap = false,
            ),
            line.syllables,
        )
    val localeTag = style.localeList?.firstOrNull()?.toLanguageTag()
    val groupAccompaniment = accompaniment || !animate
    // Captions belong to the aligned variant only; the compact variant reuses the same shaping
    // with phonetic-free units, so no text is measured twice.
    val runs = mutableListOf<PreparedProfileRun>()
    val compactRuns = mutableListOf<PreparedProfileRun>()
    var captionSplit = false
    val lineText = measuredLine.layout.layoutInput.text.text
    // Where each unit's layout text starts in the line, so ruby can find the units it reads.
    val unitOffsets = java.util.IdentityHashMap<PreparedTextUnit, Int>()
    var sourceOffset = 0
    for (run in resolveProfiles(line.syllables, profiles, leadingWhitespace = rightAligned)) {
        val groups = mutableListOf<PreparedGroup>()
        val compactGroups = mutableListOf<PreparedGroup>()
        for (source in run.groups) {
            val sourceText = source.joinToString("") { it.content }
            val groupOffset = sourceOffset.takeIf { lineText.startsWith(sourceText, it) }
            sourceOffset += sourceText.length
            // Duet lines wrap at a narrower layout width, but a word that still fits the full
            // width overflows it as its own row instead of being split.
            val fragments =
                run.profile.wrap(
                    run.profile.prepare(measuredLine, source, measurer, style),
                    measurer,
                    width,
                )
            // A caption joined onto a group's first unit cannot follow its text onto later rows.
            if (
                fragments.size > 1 &&
                    fragments.first().any { !it.phonetic.isNullOrBlank() } &&
                    fragments.drop(1).all { row -> row.all { it.phonetic.isNullOrBlank() } }
            ) captionSplit = true
            for (fragment in fragments) {
                val units =
                    fragment.map { text ->
                        PreparedTextUnit(
                            text,
                            if (showPhonetic)
                                text.phonetic
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let {
                                        measurer.measure(
                                            it,
                                            animatedPhoneticStyle,
                                            softWrap = true,
                                            constraints =
                                                Constraints(
                                                    maxWidth =
                                                        layoutWidth.toInt().coerceAtLeast(1)
                                                ),
                                        )
                                    }
                            else null,
                        )
                    }
                if (units.isEmpty()) continue
                val compactUnits = units.map { PreparedTextUnit(it.text, null) }
                if (groupOffset != null) for (index in units.indices) {
                    if (units[index].text.layout.layoutInput.text.text != sourceText) continue
                    unitOffsets[units[index]] = groupOffset
                    unitOffsets[compactUnits[index]] = groupOffset
                }
                groups.add(PreparedGroup(units, groupAccompaniment, run.profile))
                compactGroups.add(PreparedGroup(compactUnits, groupAccompaniment, run.profile))
            }
        }
        runs.add(PreparedProfileRun(run.profile, groups))
        compactRuns.add(PreparedProfileRun(run.profile, compactGroups))
    }
    if (captionSplit && showPhonetic && line.phonetic.isNullOrBlank()) {
        // Such a line shows its pronunciation as one caption below all of its rows, which wraps.
        val caption = buildString {
            for (syllable in line.syllables) {
                val text = syllable.phonetic?.takeIf { it.isNotBlank() } ?: continue
                if (isNotEmpty()) append(syllable.phoneticSeparatorBefore.ifEmpty { " " })
                append(text)
            }
        }
        val captioned =
            line.copy(
                syllables = line.syllables.map { it.copy(phonetic = null, phoneticSeparatorBefore = "") },
                phonetic = caption,
            )
        return prepareLine(
            captioned, profiles, measurer, normalStyle, accompanimentStyle, phoneticStyle,
            translationStyle, width, density, showPhonetic, animate, cache, sweepWidths,
            layoutWidth, fontScale, ruby,
        ).also { cache[line] = it }
    }
    // A syllable split by script (2人 is 2 + 人) has its caption on the first group. The caption
    // spans the following parts, so it widens the whole syllable rather than the first part alone.
    fun sourceSyllable(unit: PreparedTextUnit) = measuredLine.sourceFor(unit.text.start, unit.text.end)?.source
    val orderedGroups = runs.flatMap { it.groups }
    for ((index, group) in orderedGroups.withIndex()) {
        if (group.phoneticWidth <= 0f) continue
        val source = group.units.lastOrNull()?.let(::sourceSyllable) ?: continue
        for (next in orderedGroups.subList(index + 1, orderedGroups.size)) {
            if (next.phoneticWidth > 0f || next.units.firstOrNull()?.let(::sourceSyllable) !== source) break
            group.captionCredit += next.textWidth
            next.captionOwner = group
        }
    }
    val phoneticSpaceWidth by lazy(LazyThreadSafetyMode.NONE) {
        measurer.measure(" ", animatedPhoneticStyle, softWrap = false).size.width.toFloat()
    }
    fun atomsOf(runs: List<PreparedProfileRun>) = buildList {
        for (run in runs) for (group in run.groups) {
            val atom = PreparedAtom(run.profile, group, group.preparedSourceText())
            // End-aligned lines move spaces to the front of words; captions start at the word.
            val leading = atom.sourceText.takeWhile { it.isWhitespace() }
            if (rightAligned && leading.isNotEmpty() && group.phoneticWidth > 0f &&
                !atom.sourceText.isRtl(fallback = rtl)
            ) {
                group.captionInset =
                    measurer.measure(leading, style, softWrap = false).size.width.toFloat()
                        .coerceAtMost(group.width - group.phoneticWidth)
                        .coerceAtLeast(0f)
            }
            val previous = lastOrNull()
            add(
                atom.copy(
                    phoneticGapBefore =
                        if (previous != null)
                            phoneticWordGap(previous, atom, rtl) { phoneticSpaceWidth }
                        else 0f,
                )
            )
        }
    }
    val atoms = atomsOf(runs)
    // A caption that fits inside its word reserves no width, so hiding pronunciation cannot move
    // a unit or change a break; those lines keep the single geometry they always had.
    val captionsReserveWidth =
        runs.any { run -> run.groups.any { it.width > it.textWidth } } ||
            atoms.any { it.phoneticGapBefore > 0f }
    val compactAtoms = if (captionsReserveWidth) atomsOf(compactRuns) else emptyList()
    val rubyLayout = ruby?.ruby(line)?.takeIf { it.isNotEmpty() }?.let { spans ->
        val rubyStyle = style.copy(
            fontSize = if (style.fontSize.isSpecified) style.fontSize * RubyScale else phoneticStyle.fontSize,
            lineHeight = TextUnit.Unspecified,
            lineHeightStyle = null,
        )
        fun TextLayoutResult.fontPx(fallback: Float) =
            layoutInput.style.fontSize.takeIf { it.isSpecified }?.let { with(layoutInput.density) { it.toPx() } }
                ?: fallback
        val measured = spans.filter { it.text.isNotBlank() && it.start < it.end && it.end <= lineText.length }
            .map { it to measurer.measure(it.text, rubyStyle, softWrap = false) }
        if (measured.isEmpty()) null
        else RubyLayout(
            measured,
            unitOffsets,
            measuredLine.layout.fontPx(measuredLine.layout.firstBaseline),
            measured.first().second.fontPx(measured.first().second.firstBaseline),
        )
    }
    val primary = layoutRows(
        atoms, measuredLine, width, rightAligned, rtl, density, animate, sweepFadeWidth, layoutWidth,
        localeTag, rubyLayout,
    )
    val compactLayout =
        if (compactAtoms.isEmpty()) null
        else
            layoutRows(
                compactAtoms, measuredLine, width, rightAligned, rtl, density, animate,
                sweepFadeWidth, layoutWidth, localeTag, rubyLayout,
            )
    val unitCount = primary.xOf.size
    val binding =
        compactLayout?.let { compact ->
            LineVariantBinding(
                slide = FloatArray(unitCount) { compact.xOf[it] - primary.xOf[it] },
                reflow = BooleanArray(unitCount) { compact.rowOf[it] != primary.rowOf[it] },
            )
        }
    val nested =
        (line as? KaraokeLine.MainKaraokeLine)?.accompanimentLines.orEmpty().map {
            prepareLine(
                it, profiles, measurer, normalStyle, accompanimentStyle, phoneticStyle,
                translationStyle, width, density, showPhonetic, animate, cache, sweepWidths,
                layoutWidth, fontScale, ruby,
            )
        }
    val mainTextStart = line.syllables.minOfOrNull { it.start } ?: line.start
    fun textStart(nestedLine: PreparedLine) =
        nestedLine.source.syllables.minOfOrNull { it.start } ?: nestedLine.source.start
    val orderedNested = nested.sortedBy { textStart(it) }
    val before = orderedNested.filter { textStart(it) < mainTextStart }
    val after = orderedNested.filter { textStart(it) >= mainTextStart }
    val translationText = line.translation?.takeIf { it.isNotBlank() }
    val wrappedTranslation =
        translationText?.let {
            wrapTextWithBalancedLineBreaks(it, animatedTranslationStyle, layoutWidth, measurer)
        }
    val linePhoneticText = line.phonetic?.takeIf { showPhonetic && it.isNotBlank() }
    val wrappedPhonetic =
        linePhoneticText?.let { phonetic ->
            val translationRows = wrappedTranslation?.split(Regex("\\r\\n|\\r|\\n")).orEmpty()
            val aligned = alignPhoneticLineBreaks(phonetic, translationRows)
            wrapTextWithBalancedLineBreaks(aligned, animatedPhoneticStyle, layoutWidth, measurer)
        }
    fun captionLayout(text: String?, style: TextStyle) =
        text?.let {
            measurer.measure(
                it,
                style.copy(textAlign = if (rightAligned) TextAlign.Right else TextAlign.Left),
                constraints = Constraints(maxWidth = layoutWidth.toInt().coerceAtLeast(1)),
            )
        }
    val translationLayout = captionLayout(wrappedTranslation, animatedTranslationStyle)
    val phoneticLayout = captionLayout(wrappedPhonetic, animatedPhoneticStyle)
    val compactLine =
        compactLayout?.let { compact ->
            PreparedLine(
                line,
                compactRuns,
                compact.rows,
                width,
                compact.height,
                rightAligned,
                before.map { it.compact ?: it },
                after.map { it.compact ?: it },
                translationLayout,
                phoneticLayout,
            )
        }
    return PreparedLine(
            line,
            runs,
            primary.rows,
            width,
            primary.height,
            rightAligned,
            before,
            after,
            translationLayout,
            phoneticLayout,
            compactLine,
            binding,
        )
        .also { cache[line] = it }
}

/** Assemble rows from atoms: breaks, row geometry, sweep arrays and per-unit positions. */
private fun layoutRows(
    atoms: List<PreparedAtom>,
    measuredLine: MeasuredLyricsLine,
    width: Float,
    rightAligned: Boolean,
    rtl: Boolean,
    density: Float,
    animate: Boolean,
    sweepFadeWidth: Float,
    layoutWidth: Float,
    localeTag: String?,
    rubyLayout: RubyLayout? = null,
): PreparedRowLayout {
    val rows = mutableListOf<PreparedRow>()
    val rowOf = IntArray(atoms.sumOf { it.group.units.size }) { -1 }
    val xOf = FloatArray(rowOf.size)
    var rowUnitStart = 0
    var rowRuns = mutableListOf<PreparedProfileRun>()
    var rowGroups = mutableListOf<PreparedGroup>()
    val rowGaps = mutableListOf<Float>()
    var rowProfile: LyricsProfile? = null
    var rowWidth = 0f
    var top = 0f
    val wrappedRowSpacing = 8f * density
    var previousPhoneticSpacing = 0f
    var previousRow: PreparedRow? = null
    var previousBaseline = 0f
    fun flushRun() {
        if (rowGroups.isNotEmpty()) rowRuns.add(PreparedProfileRun(rowProfile!!, rowGroups))
        rowGroups = mutableListOf()
    }
    fun flushRow() {
        flushRun()
        if (rowRuns.isEmpty()) {
            rowProfile = null
            return
        }
        val rowIndex = rows.size
        var baseline = 0f
        var descent = 0f
        var phoneticTextHeight = 0f
        var hasPhonetics = false
        for (run in rowRuns) for (group in run.groups) for (unit in group.units) {
            baseline = maxOf(baseline, unit.text.baseline)
            descent = maxOf(descent, unit.text.height - unit.text.baseline)
            unit.phonetic?.let {
                hasPhonetics = true
                phoneticTextHeight = maxOf(phoneticTextHeight, it.size.height.toFloat())
            }
        }
        val phoneticGap = if (hasPhonetics) 4f * density else 0f
        val phoneticHeight = phoneticTextHeight + phoneticGap
        // Ruby belongs to the row holding its first character.
        val rowRuby = rubyLayout?.let { layout ->
            layout.spans.indices.filter { index ->
                val start = layout.spans[index].first.start
                rowRuns.any { run -> run.groups.any { group -> group.units.any { unit ->
                    layout.lineRange(unit)?.let { start >= it.first && start < it.last + 1 } == true
                } } }
            }
        }.orEmpty()
        var rubySpacing = 0f
        var rubySpacingBare = 0f
        var rubyBaseline = 0f
        if (rubyLayout != null && rowRuby.isNotEmpty()) {
            val fontPx = rubyLayout.fontPx
            val rubyPx = rubyLayout.rubyPx
            // Glyph ink is estimated from the em box: CJK glyphs rise about 0.88em above the
            // baseline and kana descend about 0.12em below it.
            rubyBaseline = baseline - 0.88f * fontPx - RubyGap * density - 0.12f * rubyPx
            val inkTop = rubyBaseline - 0.88f * rubyPx
            val previous = previousRow
            if (previous == null) {
                // The first row reads into the line's own padding before it needs more room.
                rubySpacing = (-inkTop - FirstRowRubyAllowance * density).coerceAtLeast(0f)
                rubySpacingBare = rubySpacing
            } else {
                val textBottom = previous.top + previousBaseline + 0.2f * fontPx
                val captionBottom =
                    if (previous.phoneticHeight > 0f) previous.top + previous.height else textBottom
                fun spacing(obstacle: Float, rowTop: Float) =
                    (obstacle + RubyGap * density - inkTop - rowTop).coerceAtLeast(0f)
                rubySpacing = spacing(captionBottom, top)
                rubySpacingBare = spacing(textBottom, previous.top + previous.height - previous.phoneticHeight)
            }
            top += rubySpacing
        }
        val left = if (rightAligned) width - rowWidth else 0f
        var x = if (rtl) left + rowWidth else left
        val starts = mutableListOf<Int>()
        val ends = mutableListOf<Int>()
        val lefts = mutableListOf<Float>()
        val rights = mutableListOf<Float>()
        val captionGroups = mutableListOf<PreparedGroup>()
        val captionStarts = mutableListOf<Int>()
        val captionEnds = mutableListOf<Int>()
        val captionLefts = mutableListOf<Float>()
        val captionRights = mutableListOf<Float>()
        var start = Int.MAX_VALUE
        var end = Int.MIN_VALUE
        var sweepEnd = Int.MIN_VALUE
        val windows = mutableListOf<RenderWindow>()
        var groupIndex = 0
        var flat = 0
        for (run in rowRuns) for (group in run.groups) {
            val gap = rowGaps[groupIndex++]
            x += if (rtl) -gap else gap
            val groupLeft = if (rtl) x - group.width else x
            val groupRtl = group.preparedSourceText().isRtl(fallback = rtl)
            val textLeft = groupLeft + if (groupRtl) group.width - group.textWidth else 0f
            val unitEffects =
                group.effects.scale || (group.effects.glow && !group.effects.glowAsGroup)
            val groupGlowEnd =
                if (group.effects.glow && group.effects.glowAsGroup)
                    group.start + group.animationDuration
                else Float.NEGATIVE_INFINITY
            group.pivot =
                Offset(textLeft + group.textWidth / 2f, top + baseline + descent)
            var localX = textLeft + if (groupRtl) group.textWidth else 0f
            for ((index, unit) in group.units.withIndex()) {
                val unitX =
                    if (group.sharedLayout)
                        textLeft + unit.text.left - group.shapingLeft
                    else if (groupRtl) localX - unit.width else localX
                unit.position = Offset(unitX, top + baseline - unit.text.baseline)
                rowOf[rowUnitStart + flat] = rowIndex
                xOf[rowUnitStart + flat] = unitX
                flat++
                unit.phoneticPosition =
                    Offset(
                        groupLeft +
                            (if (groupRtl) group.width - (unit.phonetic?.size?.width ?: 0)
                            else group.captionInset) -
                            unitX,
                        unit.text.baseline + descent + phoneticGap,
                    )
                unit.phonetic?.let { caption ->
                    val captionLeft = unitX + unit.phoneticPosition.x
                    captionGroups.add(group)
                    captionStarts.add(unit.text.start)
                    captionEnds.add(unit.text.end)
                    captionLefts.add(captionLeft)
                    captionRights.add(captionLeft + caption.size.width)
                }
                unit.animationStart =
                    if (unitEffects && group.units.size > 1)
                        group.start +
                            (group.duration - group.animationDuration) * index /
                                (group.units.size - 1)
                    else unit.text.sourceStart.toFloat()
                for (timing in unit.text.timing) {
                    starts.add(timing.start)
                    ends.add(timing.end)
                    if (timing.end > timing.start)
                        windows.add(RenderWindow(timing.start, timing.end))
                    lefts.add(unitX + timing.left)
                    rights.add(unitX + timing.right)
                }
                if (group.effects.lift)
                    windows.add(
                        RenderWindow(
                            unit.text.animation.start,
                            (unit.text.animation.start.toLong() + 700)
                                .coerceAtMost(Int.MAX_VALUE.toLong())
                                .toInt(),
                        )
                    )
                if (unitEffects)
                    windows.add(
                        RenderWindow(
                            unit.animationStart.toInt(),
                            (unit.animationStart + group.animationDuration).toInt(),
                        )
                    )
                start =
                    minOf(
                        start,
                        unit.text.start,
                        if (group.effects.lift) unit.text.animation.start else unit.text.start,
                    )
                sweepEnd = maxOf(sweepEnd, unit.text.end)
                end =
                    maxOf(
                        end,
                        unit.text.end,
                        if (unitEffects) (unit.animationStart + group.animationDuration).toInt()
                        else Int.MIN_VALUE,
                        if (group.effects.lift)
                            (unit.text.animation.start.toLong() + 700)
                                .coerceAtMost(Int.MAX_VALUE.toLong())
                                .toInt()
                        else Int.MIN_VALUE,
                    )
                localX += if (groupRtl) -unit.width else unit.width
            }
            if (groupGlowEnd.isFinite()) {
                windows.add(RenderWindow(group.start, groupGlowEnd.toInt()))
                end = maxOf(end, groupGlowEnd.toInt())
            }
            group.staticPosition =
                Offset(
                    textLeft,
                    group.units.first().position.y,
                )
            group.effectsEnd =
                maxOf(
                    group.start.toFloat(),
                    groupGlowEnd,
                    group.units.maxOf {
                        maxOf(
                            if (unitEffects) it.animationStart + group.animationDuration
                            else Float.NEGATIVE_INFINITY,
                            if (group.effects.lift) it.text.animation.start + 700f
                            else Float.NEGATIVE_INFINITY,
                        )
                    },
                )
            x += if (rtl) -group.width else group.width
        }
        // Timing arrays are an index into physical geometry; hierarchy remains intact for drawing.
        val order = starts.indices.sortedBy { starts[it] }
        // A caption is drawn on the first piece of its group, but a source syllable is split into
        // pieces by character and by script, sometimes across groups (2人 is 2 + 人). The caption
        // sweeps while every piece on this row of the syllables it reads is sung.
        if (captionGroups.isNotEmpty()) {
            val rowUnits = rowRuns.flatMap { run -> run.groups.flatMap { it.units } }
            fun sourceOf(unit: PreparedTextUnit) = measuredLine.sourceFor(unit.text.start, unit.text.end)?.source
            for (index in captionGroups.indices) {
                // End-aligned lines move the previous syllable's space to the front of a group.
                val sources = captionGroups[index].units
                    .filterNot { it.isBlank() }
                    .mapNotNullTo(HashSet()) { sourceOf(it) }
                for (unit in rowUnits) if (sourceOf(unit) in sources) {
                    captionStarts[index] = minOf(captionStarts[index], unit.text.start)
                    captionEnds[index] = maxOf(captionEnds[index], unit.text.end)
                }
            }
        }
        val captionOrder = captionStarts.indices.sortedBy { captionStarts[it] }
        val mergedWindows = mutableListOf<RenderWindow>()
        for (window in windows.sortedBy { it.start }) {
            val previous = mergedWindows.lastOrNull()
            if (previous != null && window.start <= previous.end)
                mergedWindows[mergedWindows.lastIndex] =
                    RenderWindow(previous.start, maxOf(previous.end, window.end))
            else mergedWindows.add(window)
        }
        val rubies = rubyLayout?.let { layout ->
            rowRuby.mapNotNull { index ->
                val (span, text) = layout.spans[index]
                var left = Float.POSITIVE_INFINITY
                var right = Float.NEGATIVE_INFINITY
                for (run in rowRuns) for (group in run.groups) for (unit in group.units) {
                    val range = layout.lineRange(unit) ?: continue
                    val offset = layout.unitOffsets[unit] ?: continue
                    val from = maxOf(span.start, range.first)
                    val to = minOf(span.end, range.last + 1)
                    if (from >= to) continue
                    fun x(at: Int) = unit.position.x - unit.text.left +
                        unit.text.layout.getHorizontalPosition(at - offset, usePrimaryDirection = true)
                    left = minOf(left, x(from), x(to))
                    right = maxOf(right, x(from), x(to))
                }
                if (left > right) null
                else PreparedRuby(
                    text,
                    (left + right - text.size.width) / 2f,
                    top + rubyBaseline - text.firstBaseline,
                )
            }
        }.orEmpty()
        val padding = maxOf(32f * density, rowWidth * 0.15f)
        rows.add(
            PreparedRow(
                rowRuns,
                Rect(
                    left - padding,
                    top - padding,
                    left + rowWidth + padding,
                    top + phoneticHeight + baseline + descent + padding,
                ),
                rtl,
                start,
                end,
                sweepEnd,
                animate,
                mergedWindows,
                IntArray(order.size) { starts[order[it]] },
                IntArray(order.size) { ends[order[it]] },
                FloatArray(order.size) { lefts[order[it]] },
                FloatArray(order.size) { rights[order[it]] },
                top,
                phoneticHeight + baseline + descent,
                phoneticHeight,
                sweepFadeWidth,
                previousPhoneticSpacing,
                width = rowWidth,
                captionSweepStarts = IntArray(captionOrder.size) { captionStarts[captionOrder[it]] },
                captionSweepEnds = IntArray(captionOrder.size) { captionEnds[captionOrder[it]] },
                captionSweepLeft = FloatArray(captionOrder.size) { captionLefts[captionOrder[it]] },
                captionSweepRight = FloatArray(captionOrder.size) { captionRights[captionOrder[it]] },
                unitStart = rowUnitStart,
                ruby = rubies,
                rubySpacingBefore = rubySpacing,
                rubySpacingBeforeBare = rubySpacingBare,
            )
        )
        previousRow = rows.last()
        previousBaseline = baseline
        rowUnitStart += flat
        previousPhoneticSpacing = if (hasPhonetics) wrappedRowSpacing else 0f
        top += phoneticHeight + baseline + descent + previousPhoneticSpacing
        rowRuns = mutableListOf()
        rowGaps.clear()
        rowWidth = 0f
        rowProfile = null
    }
    fun appendRows(start: Int, end: Int) {
        var current = start
        while (current < end) {
            val profile = atoms[current].profile
            if (rowProfile !== profile) {
                flushRun()
                rowProfile = profile
            }
            val group = atoms[current].group
            val gap = if (current > start) atoms[current].phoneticGapBefore else 0f
            rowGroups.add(group)
            rowGaps.add(gap)
            rowWidth += gap + group.width
            current++
        }
        flushRow()
    }
    // A syllable split by script (2人 is 2 + 人) keeps its caption on the first group; a break
    // between the groups would leave the rest of it on the next row without its reading.
    fun splitsCaptionedSyllable(before: PreparedAtom, after: PreparedAtom): Boolean {
        val last = before.group.units.lastOrNull() ?: return false
        val first = after.group.units.firstOrNull() ?: return false
        val source = measuredLine.sourceFor(first.text.start, first.text.end)?.source ?: return false
        return !source.phonetic.isNullOrBlank() &&
            measuredLine.sourceFor(last.text.start, last.text.end)?.source === source
    }
    var segmentStart = 0
    for (index in atoms.indices) {
        if (index > segmentStart && atoms[index].group.units.first().text.breakBefore) {
            appendBalancedRows(
                atoms,
                segmentStart,
                index,
                layoutWidth,
                localeTag,
                ::splitsCaptionedSyllable,
                ::appendRows,
            )
            segmentStart = index
        }
    }
    appendBalancedRows(
        atoms,
        segmentStart,
        atoms.size,
        layoutWidth,
        localeTag,
        ::splitsCaptionedSyllable,
        ::appendRows,
    )
    return PreparedRowLayout(
        rows,
        rowOf,
        xOf,
        (top - previousPhoneticSpacing).coerceAtLeast(0f),
    )
}

/** Add only the missing caption separation when either word is wider in pronunciation. */
private fun phoneticWordGap(
    previous: PreparedAtom,
    next: PreparedAtom,
    rtl: Boolean,
    spaceWidth: () -> Float,
): Float {
    // After the last part of a syllable sharing a caption, the gap is measured from that caption.
    val before = previous.group.captionOwner ?: previous.group
    val after = next.group
    if (before.phoneticWidth <= 0f || after.phoneticWidth <= 0f) return 0f
    // Captions align to their own script's reading edge, including within a mixed-direction row.
    // Captions that fit inside their words can still touch, since a word's width includes its
    // trailing space, so the gap is measured between the captions themselves.
    val trailingSlack =
        if (previous.sourceText.isRtl(fallback = rtl) == rtl)
            before.width + before.captionCredit - before.captionInset - before.phoneticWidth
        else 0f
    val leadingSlack =
        if (next.sourceText.isRtl(fallback = rtl) != rtl) after.width - after.phoneticWidth
        else after.captionInset
    return (spaceWidth() - trailingSlack - leadingSlack).coerceAtLeast(0f)
}

/** Keep line-level phonetic captions on the same rows as their translation. */
private fun alignPhoneticLineBreaks(phonetic: String, translationRows: List<String>): String {
    if (translationRows.size < 2 || phonetic.any { it == '\n' || it == '\r' }) return phonetic
    val rowCount = translationRows.size
    val weights = translationRows.map { it.count { char -> !char.isWhitespace() }.coerceAtLeast(1) }
    val totalWeight = weights.sum().toFloat()
    val words = phonetic.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (words.isEmpty()) return phonetic

    if (words.size >= rowCount) {
        val result = ArrayList<String>(rowCount)
        var wordStart = 0
        var accumulatedWeight = 0
        for (row in 0 until rowCount - 1) {
            accumulatedWeight += weights[row]
            val remainingRows = rowCount - row - 1
            val target = (words.size * accumulatedWeight / totalWeight).toInt()
            val wordEnd = target.coerceIn(wordStart + 1, words.size - remainingRows)
            result.add(words.subList(wordStart, wordEnd).joinToString(" "))
            wordStart = wordEnd
        }
        result.add(words.subList(wordStart, words.size).joinToString(" "))
        return result.joinToString("\n")
    }

    // Kana romanization may not contain spaces. Split it at grapheme boundaries in proportion
    // to the translation row lengths rather than letting it ignore authored translation rows.
    val boundaries = graphemeBoundaries(phonetic)
    val candidates = (1 until phonetic.length).filter { boundaries[it] }
    if (candidates.size < rowCount - 1) return phonetic
    val result = ArrayList<String>(rowCount)
    var start = 0
    var accumulatedWeight = 0
    for (row in 0 until rowCount - 1) {
        accumulatedWeight += weights[row]
        val remainingRows = rowCount - row - 1
        val target = (phonetic.length * accumulatedWeight / totalWeight).toInt()
        val firstCandidate = candidates.indexOfFirst { it > start }
        val lastCandidate = candidates.size - remainingRows
        if (firstCandidate < 0 || firstCandidate > lastCandidate) return phonetic
        val end =
            candidates
                .subList(firstCandidate, lastCandidate + 1)
                .filter { phonetic.substring(start, it).isNotBlank() }
                .minByOrNull { kotlin.math.abs(it - target) }
                ?: return phonetic
        result.add(phonetic.substring(start, end).trim())
        start = end
    }
    result.add(phonetic.substring(start).trim())
    return result.joinToString("\n")
}

private fun appendBalancedRows(
    atoms: List<PreparedAtom>,
    start: Int,
    end: Int,
    maxWidth: Float,
    localeTag: String?,
    keepTogether: (PreparedAtom, PreparedAtom) -> Boolean,
    appendRows: (Int, Int) -> Unit,
) {
    if (start >= end) return
    val text = buildString { for (index in start until end) append(atoms[index].sourceText) }
    val legalOffsets = lineBreakBoundaries(text, localeTag).toSet()
    val atomOffsets = IntArray(end - start + 1)
    for (index in start until end) {
        atomOffsets[index - start + 1] =
            atomOffsets[index - start] + atoms[index].sourceText.length
    }
    val candidates = mutableListOf<LineBreakCandidate>()
    for (offset in 1 until end - start) {
        if (keepTogether(atoms[start + offset - 1], atoms[start + offset])) continue
        val textOffset = atomOffsets[offset]
        val nextText = atoms[start + offset].sourceText
        var whitespaceEnd = textOffset
        while (whitespaceEnd < text.length && text[whitespaceEnd].isWhitespace()) whitespaceEnd++
        val legal =
            textOffset in legalOffsets ||
                (nextText.firstOrNull()?.isWhitespace() == true &&
                    legalOffsets.any { it in textOffset..whitespaceEnd })
        candidates.add(
            LineBreakCandidate(
                offset,
                if (legal) 0.0 else EmergencyBreakPenalty,
            )
        )
    }
    val widths = FloatArray(end - start + 1)
    for (index in start until end) {
        widths[index - start + 1] =
            widths[index - start] + atoms[index].phoneticGapBefore + atoms[index].group.width
    }
    // A word wider than a duet line's layout width, though within the full width, takes a row
    // of its own; counting it as exactly full keeps the rest of the line balanced.
    fun rowWidth(from: Int, to: Int, measured: Float) =
        if (to - from == 1) minOf(measured, maxWidth) else measured
    val selected =
        balancedLineBreaks(end - start, candidates, maxWidth) { from, to ->
            // A caption gap belongs between words, never before the first word of a new row.
            rowWidth(from, to, widths[to] - widths[from] - atoms[start + from].phoneticGapBefore)
        }
    if (selected != null) {
        var rowStart = start
        for (rowEnd in selected) {
            appendRows(rowStart, start + rowEnd)
            rowStart = start + rowEnd
        }
        return
    }

    // A single indivisible drawable can exceed the viewport. Preserve it as an overflow row,
    // while keeping ordinary rows within the available width.
    var rowStart = start
    var rowWidth = 0f
    for (index in start until end) {
        val group = atoms[index].group
        var gap = if (index > rowStart) atoms[index].phoneticGapBefore else 0f
        if (index > rowStart && rowWidth + gap + group.width > maxWidth) {
            appendRows(rowStart, index)
            rowStart = index
            rowWidth = 0f
            gap = 0f
        }
        rowWidth += gap + group.width
    }
    appendRows(rowStart, end)
}

private fun PreparedTextUnit.isBlank(): Boolean {
    val text = text.layout.layoutInput.text.text
    val range = this.text.sourceRange ?: return false
    return range.min >= 0 && range.max <= text.length && text.substring(range.min, range.max).isBlank()
}

private fun PreparedGroup.preparedSourceText(): String =
    units.joinToString("") { unit ->
        val text = unit.text.layout.layoutInput.text.text
        val range = unit.text.sourceRange
        if (range != null && range.min >= 0 && range.max <= text.length) {
            text.substring(range.min, range.max)
        } else {
            var first = -1
            var last = -1
            for (index in text.indices) {
                val bounds = unit.text.layout.getBoundingBox(index)
                if (bounds.right > unit.text.left && bounds.left < unit.text.right) {
                    if (first < 0) first = index
                    last = index
                }
            }
            if (first >= 0) text.substring(first, last + 1) else text
        }
    }
