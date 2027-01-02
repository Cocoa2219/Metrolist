/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import com.metrolist.music.constants.GlassBarMargin
import com.metrolist.music.constants.SlimTabBarHeight
import com.metrolist.music.constants.TabBarHeight
import com.metrolist.music.ui.screens.Screens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Stable
private fun isRouteSelected(currentRoute: String?, screenRoute: String, navigationItems: List<Screens>): Boolean {
    if (currentRoute == null) return false
    if (currentRoute == screenRoute) return true
    if (navigationItems.any { it.route == screenRoute } &&
        currentRoute.startsWith("$screenRoute/")) return true

    // Fix: match the route template, not the resolved route
    if (screenRoute == "search_input" &&
        (currentRoute.startsWith("search/") || currentRoute == "search/{query}")) return true

    return false
}

/** How long Home has to be held to open the account dialog. */
private const val HOME_HOLD_MILLIS = 15_000L

private class TabPress(
    val interactionSource: MutableInteractionSource,
    val onClick: () -> Unit,
)

/** A tab's click, with an optional [onHold] that fires after [holdMillis] and takes the place of the click. */
@Composable
private fun rememberTabPress(
    holdMillis: Long,
    onHold: (() -> Unit)?,
    onClick: () -> Unit,
): TabPress {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val currentOnHold by rememberUpdatedState(onHold)
    val currentOnClick by rememberUpdatedState(onClick)
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(pressed) {
        if (pressed && currentOnHold != null) {
            held = false
            delay(holdMillis)
            held = true
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            currentOnHold?.invoke()
        }
    }
    return remember(interactionSource) {
        TabPress(interactionSource) { if (held) held = false else currentOnClick() }
    }
}

@Composable
fun AppNavigationRail(
    navigationItems: List<Screens>,
    currentRoute: String?,
    onItemClick: (Screens, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    pureBlack: Boolean = false,
    onSearchLongClick: (() -> Unit)? = null,
    onHomeLongHold: (() -> Unit)? = null,
) {
    val containerColor = if (pureBlack) Color.Black else MaterialTheme.colorScheme.surface
    val viewConfiguration = LocalViewConfiguration.current

    NavigationRail(
        modifier = modifier,
        containerColor = containerColor
    ) {
        Spacer(modifier = Modifier.weight(1f))

        navigationItems.forEach { screen ->
            val isSelected = remember(currentRoute, screen.route) {
                isRouteSelected(currentRoute, screen.route, navigationItems)
            }
            val currentIsSelected by rememberUpdatedState(isSelected)
            val iconRes = remember(isSelected, screen) {
                if (isSelected) screen.iconIdActive else screen.iconIdInactive
            }

            val isSearchItem = screen == Screens.Search && onSearchLongClick != null
            val isHomeHoldItem = screen == Screens.Home && onHomeLongHold != null
            val tab =
                rememberTabPress(
                    holdMillis = if (isHomeHoldItem) HOME_HOLD_MILLIS else viewConfiguration.longPressTimeoutMillis,
                    onHold = if (isHomeHoldItem) onHomeLongHold else onSearchLongClick.takeIf { isSearchItem },
                    onClick = { onItemClick(screen, currentIsSelected) },
                )

            NavigationRailItem(
                selected = isSelected,
                onClick = tab.onClick,
                interactionSource = tab.interactionSource,
                icon = {
                    Icon(
                        painter = painterResource(id = iconRes),
                        contentDescription = stringResource(screen.titleId)
                    )
                }
            )
        }

        Spacer(modifier = Modifier.weight(1f))
    }
}

/** The narrowest the bar and its Search button get: the size of both while the bar is minimized. */
private val MinimizedTabSize = 48.dp
private val TabWidth = 104.dp

/**
 * The floating glass tab bar: the tabs in one capsule at the start and Search in its own circle at the end.
 * As [minimize] goes to 1 the capsule shrinks to the current tab, which leaves the row between the two to the
 * mini player; a tap on it calls [onRestore].
 */
@Composable
fun AppNavigationBar(
    navigationItems: List<Screens>,
    currentRoute: String?,
    onItemClick: (Screens, Boolean) -> Unit,
    minimize: () -> Float,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
    slimNav: Boolean = false,
    onSearchLongClick: (() -> Unit)? = null,
    onHomeLongHold: (() -> Unit)? = null,
) {
    val tabs = remember(navigationItems) { navigationItems.filter { it != Screens.Search } }
    val selectedIndex =
        remember(currentRoute, tabs) { tabs.indexOfFirst { isRouteSelected(currentRoute, it.route, navigationItems) } }
    val currentSelectedIndex by rememberUpdatedState(selectedIndex)
    val barHeight = if (slimNav) SlimTabBarHeight else TabBarHeight
    val scope = rememberCoroutineScope()
    val isMinimized by remember(minimize) { derivedStateOf { minimize() > 0.5f } }

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal))
            .padding(horizontal = GlassBarMargin),
    ) {
        val tabWidth = minOf(TabWidth, (maxWidth - barHeight - 8.dp) / tabs.size)
        val inset = 4.dp
        val barWidth = tabWidth * tabs.size
        val slot = (barWidth - inset * 2) / tabs.size
        val slotPx = with(LocalDensity.current) { slot.toPx() }
        val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val position = remember { Animatable(selectedIndex.coerceAtLeast(0).toFloat()) }
        var dragging by remember { mutableStateOf(false) }
        val lift by animateFloatAsState(if (dragging) 1f else 0f, spring(stiffness = Spring.StiffnessMedium), label = "tabLens")
        val barBackdrop = rememberLayerBackdrop()
        val tabsBackdrop = rememberLayerBackdrop()

        LaunchedEffect(selectedIndex) {
            if (selectedIndex >= 0) position.animateTo(selectedIndex.toFloat(), spring(dampingRatio = 0.75f, stiffness = 400f))
        }

        Box(
            Modifier
                .tabBarSize(barWidth, barHeight, minimize)
                .liquidGlass(exportedBackdrop = barBackdrop)
                .pointerInput(tabs, slotPx, isRtl) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragging = !isMinimized && currentSelectedIndex >= 0 },
                        onDragCancel = {
                            dragging = false
                            scope.launch { position.animateTo(currentSelectedIndex.coerceAtLeast(0).toFloat()) }
                        },
                        onDragEnd = {
                            if (dragging) {
                                dragging = false
                                val target = position.value.roundToInt()
                                scope.launch { position.animateTo(target.toFloat()) }
                                if (target != currentSelectedIndex) onItemClick(tabs[target], false)
                            }
                        },
                    ) { change, amount ->
                        if (dragging) {
                            change.consume()
                            val delta = (if (isRtl) -amount else amount) / slotPx
                            scope.launch { position.snapTo((position.value + delta).coerceIn(0f, tabs.lastIndex.toFloat())) }
                        }
                    }
                },
        ) {
            Row(
                Modifier
                    .wrapContentSize(Alignment.CenterStart, unbounded = true)
                    .layerBackdrop(tabsBackdrop)
                    .graphicsLayer { alpha = (1f - minimize() * 2f).coerceAtLeast(0f) }
                    .size(barWidth, barHeight)
                    .padding(inset)
                    .selectableGroup(),
            ) {
                if (!isMinimized) {
                    tabs.forEachIndexed { index, screen ->
                        GlassTab(
                            screen = screen,
                            selected = index == selectedIndex,
                            showLabel = !slimNav,
                            onHold = onHomeLongHold.takeIf { screen == Screens.Home },
                            holdMillis = HOME_HOLD_MILLIS,
                            onClick = { onItemClick(screen, index == currentSelectedIndex) },
                            modifier = Modifier.width(slot).fillMaxHeight(),
                        )
                    }
                }
            }
            if (isMinimized) {
                GlassTab(
                    screen = tabs.getOrElse(selectedIndex) { tabs.first() },
                    selected = selectedIndex >= 0,
                    showLabel = false,
                    onHold = null,
                    holdMillis = 0L,
                    onClick = onRestore,
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .size(MinimizedTabSize)
                            .graphicsLayer { alpha = (minimize() * 2f - 1f).coerceAtLeast(0f) },
                )
            }
        }

        // Beside the capsule rather than in it, so that the lifted lens may reach past its edge. At rest it
        // repeats the bar under it; while dragged it refracts the bar and the tabs.
        if (!isMinimized && selectedIndex >= 0) {
            val highlight = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
            Box(
                Modifier
                    .offset { IntOffset((inset.toPx() + position.value * slotPx).roundToInt(), inset.roundToPx()) }
                    .size(slot, barHeight - inset * 2)
                    .graphicsLayer { alpha = (1f - minimize() * 4f).coerceAtLeast(0f) }
                    .drawBackdrop(
                        backdrop = rememberCombinedBackdrop(barBackdrop, tabsBackdrop),
                        shape = { CircleShape },
                        effects = {
                            if (lift > 0f) lens(10.dp.toPx() * lift, 14.dp.toPx() * lift, chromaticAberration = true)
                        },
                        highlight = { Highlight.Default.copy(alpha = lift) },
                        shadow = { Shadow(alpha = lift) },
                        layerBlock = {
                            scaleX = 1f + 0.1f * lift
                            scaleY = 1f + 0.2f * lift
                        },
                        onDrawSurface = { drawRect(highlight, alpha = 1f - 0.5f * lift) },
                    ),
            )
        }

        if (Screens.Search in navigationItems) {
            GlassTab(
                screen = Screens.Search,
                selected = isRouteSelected(currentRoute, Screens.Search.route, navigationItems),
                showLabel = false,
                onHold = onSearchLongClick,
                holdMillis = LocalViewConfiguration.current.longPressTimeoutMillis,
                onClick = { onItemClick(Screens.Search, isRouteSelected(currentRoute, Screens.Search.route, navigationItems)) },
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .tabBarSize(barHeight, barHeight, minimize),
                glass = true,
            )
        }
    }
}

/** [width] x [height], shrinking to a [MinimizedTabSize] circle at the foot of that space; measured without recomposing. */
private fun Modifier.tabBarSize(
    width: Dp,
    height: Dp,
    minimize: () -> Float,
) = layout { measurable, _ ->
    val fraction = minimize()
    val w = lerp(width, MinimizedTabSize, fraction).roundToPx()
    val h = lerp(height, MinimizedTabSize, fraction).roundToPx()
    val placeable = measurable.measure(Constraints.fixed(w, h))
    layout(w, height.roundToPx()) { placeable.place(0, height.roundToPx() - h) }
}

@Composable
private fun GlassTab(
    screen: Screens,
    selected: Boolean,
    showLabel: Boolean,
    onHold: (() -> Unit)?,
    holdMillis: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    glass: Boolean = false,
) {
    val tab = rememberTabPress(holdMillis, onHold, onClick)
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    val title = stringResource(screen.titleId)
    Column(
        modifier =
            modifier.then(if (glass) Modifier.liquidGlass(interactionSource = tab.interactionSource) else Modifier).selectable(
                selected = selected,
                interactionSource = tab.interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = tab.onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            painter = painterResource(if (selected) screen.iconIdActive else screen.iconIdInactive),
            contentDescription = title.takeUnless { showLabel },
            tint = color,
            modifier = Modifier.size(26.dp),
        )
        if (showLabel) {
            Text(
                text = title,
                color = color,
                fontSize = 11.sp,
                lineHeight = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
