/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Size
import kotlin.math.roundToInt

enum class MorphSlot { Bar, BarCover, Artwork, LyricsCover }

/**
 * The player between the mini player (progress 0) and the window (1), as on iOS: a card that grows out of the
 * bar's own shape, and one cover that travels between the bar's and Now Playing's while both of those are hidden.
 * All frames are in the sheet's own coordinates, which move with it.
 */
@Stable
class PlayerMorph(
    private val sheetProgress: () -> Float,
) {
    internal var sheet: LayoutCoordinates? = null
    private val frames = MorphSlot.entries.associateWith { mutableStateOf(Rect.Zero) }

    val progress get() = sheetProgress().coerceIn(0f, 1f)

    /** The card's colours are in well before the controls are. */
    val cardAlpha get() = smoothstep(0f, 0.2f, progress)
    val contentAlpha get() = smoothstep(0.3f, 0.8f, progress)

    internal val barCover get() = frame(MorphSlot.BarCover)
    internal val playerCover get() = frame(MorphSlot.LyricsCover).takeUnless { it.isEmpty } ?: frame(MorphSlot.Artwork)
    internal val flying get() = progress > 0.001f && progress < 0.999f && !barCover.isEmpty && !playerCover.isEmpty

    private fun frame(slot: MorphSlot) = frames.getValue(slot).value

    internal fun report(
        slot: MorphSlot,
        coordinates: LayoutCoordinates,
    ) {
        val sheet = sheet?.takeIf { it.isAttached } ?: return
        if (coordinates.isAttached) frames.getValue(slot).value = sheet.localBoundingBoxOf(coordinates, clipBounds = false)
    }

    internal fun forget(slot: MorphSlot) {
        // The controls also leave when the sheet has closed: their last frames are where the next opening aims.
        if (progress > 0.01f) frames.getValue(slot).value = Rect.Zero
    }

    /** The card in a window-sized layer that starts [top] below the window's top; [barTop] is the closed sheet's. */
    internal fun cardShape(
        density: Density,
        top: Float,
        sheetTop: Float,
        barTop: Float,
    ): Shape {
        val bar = frame(MorphSlot.Bar)
        val t = progress
        val grow = t * (0.8f + 0.2f * t)
        // Gone by the time the card fills the window, whose own corners may be square.
        val radius = lerp(bar.height / 2, with(density) { 28.dp.toPx() }, t) * ((1f - t) / 0.1f).coerceAtMost(1f)
        return GenericShape { size, _ ->
            addRoundRect(
                RoundRect(
                    left = lerp(bar.left, 0f, grow),
                    top = sheetTop + lerp(bar.top, 0f, t) - top,
                    right = lerp(if (bar.isEmpty) size.width else bar.right, size.width, grow),
                    bottom = lerp(barTop + bar.bottom, size.height, grow) - top,
                    cornerRadius = CornerRadius(radius),
                ),
            )
        }
    }
}

val LocalPlayerMorph = staticCompositionLocalOf<PlayerMorph?> { null }

private fun smoothstep(
    from: Float,
    to: Float,
    x: Float,
): Float {
    val t = ((x - from) / (to - from)).coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}

/** Tells the player's morph where [slot] is, and hides a cover while the travelling one stands in for it. */
@Composable
fun Modifier.playerMorph(slot: MorphSlot): Modifier {
    val morph = LocalPlayerMorph.current ?: return this
    DisposableEffect(morph, slot) { onDispose { morph.forget(slot) } }
    return this
        .onGloballyPositioned { morph.report(slot, it) }
        .then(if (slot == MorphSlot.Bar) Modifier else Modifier.graphicsLayer { alpha = if (morph.flying) 0f else 1f })
}

/** The cover that travels. Always composed, so that its picture is there when a flight starts. */
@Composable
fun PlayerMorphCover(
    morph: PlayerMorph,
    url: String?,
) {
    val context = LocalContext.current
    AsyncImage(
        model = remember(url) { ImageRequest.Builder(context).data(url).size(Size.ORIGINAL).build() },
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier =
            Modifier
                .layout { measurable, _ ->
                    val frame = lerp(morph.barCover, morph.playerCover, morph.progress)
                    val placeable =
                        measurable.measure(
                            Constraints.fixed(frame.width.roundToInt().coerceAtLeast(1), frame.height.roundToInt().coerceAtLeast(1)),
                        )
                    layout(0, 0) { placeable.place(frame.left.roundToInt(), frame.top.roundToInt()) }
                }.graphicsLayer {
                    alpha = if (morph.flying) 1f else 0f
                    shape = RoundedCornerShape(lerp(7f, 12f, morph.progress).dp)
                    clip = true
                },
    )
}
