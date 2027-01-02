/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.runtime.getValue
import androidx.compose.runtime.State
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloatAsState
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.emptyBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.metrolist.music.constants.AppBarHeight

/**
 * The layer that glass refracts: the screens, recorded behind the floating bars. It must stay null inside the
 * screens themselves, because drawing a layer into itself recurses in the render thread and crashes.
 */
val LocalGlassBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/**
 * Liquid Glass over [LocalGlassBackdrop]: refraction from Android 13, blur only on 12, nearly opaque below.
 * Without a backdrop it is a translucent fill with the same rim light. With an [interactionSource] it swells
 * and brightens under a press.
 */
@Composable
fun Modifier.liquidGlass(
    shape: CornerBasedShape = CircleShape,
    tint: Color = Color.Unspecified,
    exportedBackdrop: LayerBackdrop? = null,
    interactionSource: InteractionSource? = null,
): Modifier {
    val press = if (interactionSource != null) pressAmount(interactionSource) else null
    val backdrop = LocalGlassBackdrop.current
    val live = backdrop != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colors = MaterialTheme.colorScheme
    val fill =
        when {
            tint.isSpecified -> tint
            live -> if (colors.surface.luminance() < 0.5f) Color(0xFF1C1C1E).copy(alpha = 0.7f) else Color.White.copy(alpha = 0.7f)
            backdrop != null -> colors.surfaceContainerHigh.copy(alpha = 0.96f)
            else -> colors.onSurface.copy(alpha = 0.08f)
        }
    return drawBackdrop(
        backdrop = backdrop?.takeIf { live } ?: emptyBackdrop(),
        shape = { shape },
        effects = {
            if (live) {
                vibrancy()
                blur(6.dp.toPx())
                lens(refractionHeight = 14.dp.toPx(), refractionAmount = 28.dp.toPx())
            }
        },
        // A shadow would show through the translucent fill of glass without a backdrop.
        shadow = if (backdrop != null) ({ com.kyant.backdrop.shadow.Shadow.Default }) else null,
        exportedBackdrop = exportedBackdrop,
        layerBlock =
            press?.let {
                {
                    // The same few dp on every side, whatever the shape's proportions.
                    scaleX = 1f + 6.dp.toPx() * it.value / size.width.coerceAtLeast(1f)
                    scaleY = 1f + 6.dp.toPx() * it.value / size.height.coerceAtLeast(1f)
                }
            },
        onDrawSurface = {
            drawRect(fill)
            if (press != null) drawRect(Color.White, alpha = (0.15f * press.value).coerceIn(0f, 1f))
        },
    )
}

@Composable
private fun pressAmount(interactionSource: InteractionSource): State<Float> {
    val pressed by interactionSource.collectIsPressedAsState()
    return animateFloatAsState(if (pressed) 1f else 0f, spring(dampingRatio = 0.45f, stiffness = 450f), label = "glassPress")
}

/**
 * The root screens' header: a large title that leaves with the scroll, and glass buttons that stay.
 * The page fades out behind the status bar instead of meeting an opaque bar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LargeTitleTopBar(
    title: String,
    state: TopAppBarState,
    windowInsets: WindowInsets,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit,
    account: @Composable () -> Unit,
) {
    val heightPx = with(LocalDensity.current) { AppBarHeight.toPx() }
    SideEffect { state.heightOffsetLimit = -heightPx }
    val surface = MaterialTheme.colorScheme.surface
    Box(
        modifier
            .fillMaxWidth()
            .drawBehind { drawRect(Brush.verticalGradient(0f to surface, 0.45f to surface.copy(alpha = 0.8f), 1f to surface.copy(alpha = 0f))) }
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(windowInsets)
            .height(AppBarHeight)
            .padding(horizontal = 16.dp),
    ) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineLarge.copy(fontSize = 34.sp),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f)
                        .graphicsLayer {
                            translationY = state.heightOffset
                            alpha = 1f - state.collapsedFraction
                        }.semantics { heading() },
            )
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                Row(Modifier.height(44.dp).liquidGlass(), verticalAlignment = Alignment.CenterVertically, content = actions)
                Spacer(Modifier.width(10.dp))
                Box(Modifier.height(44.dp).liquidGlass(), contentAlignment = Alignment.Center) { account() }
            }
        }
    }
}
