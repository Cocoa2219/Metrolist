// Modified by Metrolist: captions sweep along their own width, and rows carry ruby.
package com.mocharealm.accompanist.lyrics.ui.preparation

import androidx.compose.ui.geometry.Rect

class PreparedRow
internal constructor(
    val runs: List<PreparedProfileRun>,
    val bounds: Rect,
    val rtl: Boolean,
    val start: Int,
    val end: Int,
    val sweepEnd: Int,
    val animated: Boolean,
    internal val windows: List<RenderWindow>,
    val sweepStarts: IntArray,
    val sweepEnds: IntArray,
    val sweepLeft: FloatArray,
    val sweepRight: FloatArray,
    val top: Float,
    val height: Float,
    val phoneticHeight: Float,
    val sweepFadeWidth: Float,
    /** Extra space after the preceding wrapped row's inline phonetics. */
    val phoneticSpacingBefore: Float = 0f,
    /** Actual row advance, including spacing reserved between pronunciation captions. */
    val width: Float = runs.sumOf { run -> run.groups.sumOf { it.width.toDouble() } }.toFloat(),
    /** Captions keep their words' timing but sweep across their own, often wider, extent. */
    internal val captionSweepStarts: IntArray = IntArray(0),
    internal val captionSweepEnds: IntArray = IntArray(0),
    internal val captionSweepLeft: FloatArray = FloatArray(0),
    internal val captionSweepRight: FloatArray = FloatArray(0),
    /** Index of this row's first unit in the line-wide order shared by both variants. */
    val unitStart: Int = 0,
    /** Readings drawn above this row's text, in line coordinates. */
    val ruby: List<PreparedRuby> = emptyList(),
    /** Room added above this row so its ruby clears the row above and its captions. */
    val rubySpacingBefore: Float = 0f,
    /** The same room when the row above shows no captions. */
    val rubySpacingBeforeBare: Float = 0f,
)
