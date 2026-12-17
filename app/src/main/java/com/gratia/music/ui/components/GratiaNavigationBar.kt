@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)

package com.gratia.music.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.ui.Screen
import com.gratia.music.ui.glass.GlassFloatingTabBar
import com.gratia.music.ui.glass.GlassFloatingTabBarDefaults
import com.gratia.music.ui.glass.GlassFloatingTabBarInlineBehavior
import com.gratia.music.ui.glass.GlassFloatingTabBarScrollConnection
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.INLINE_GUTTER
import com.gratia.music.ui.glass.INLINE_LIFT
import com.gratia.music.ui.glass.INLINE_SPACING
import com.gratia.music.ui.glass.LocalGlassFloatingTabBarScrollConnection
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.NAV_BAR_GUTTER
import com.gratia.music.ui.glass.NAV_BAR_LIFT
import com.gratia.music.ui.glass.PILL_INSET
import com.gratia.music.ui.glass.TAB_ICON_LABEL_GAP
import com.gratia.music.ui.glass.TAB_ICON_SIZE
import com.gratia.music.ui.glass.TAB_VERTICAL_PADDING
import com.gratia.music.ui.glass.floatingBarInsets
import com.gratia.music.ui.glass.glassContentColor
import com.gratia.music.ui.glass.glassIndicatorColor
import com.gratia.music.ui.glass.glassTabLabelStyle
import com.gratia.music.ui.glass.liquidGlassChrome
import com.gratia.music.ui.glass.rememberGlassFloatingTabBarScrollConnection
import com.gratia.music.ui.player.GlassNowPlaying
import com.gratia.music.ui.player.MiniPlayerPull
import com.gratia.music.ui.theme.GratiaTheme

@Composable
fun GratiaNavigationBar(
    items: List<Screen>,
    selectedIndex: Int,
    onItemSelected: (Screen) -> Unit,
    modifier: Modifier = Modifier,
    playerViewModel: PlayerViewModel? = null,
    scrollConnection: GlassFloatingTabBarScrollConnection? = LocalGlassFloatingTabBarScrollConnection.current,
    pull: MiniPlayerPull? = null,
    onExpand: (() -> Unit)? = null,
    animationsActive: Boolean = true,
    onActiveTabTap: () -> Unit = {},
) {
    val glassState = LocalLiquidGlassState.current

    if (!glassState.isActive) {
        val opaqueModifier = modifier
            .padding(horizontal = 24.dp, vertical = 12.dp)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .fillMaxWidth()
            .height(64.dp)
        OpaqueGratiaNavigationBar(
            items = items,
            selectedIndex = selectedIndex,
            onItemSelected = onItemSelected,
            modifier = opaqueModifier,
        )
        return
    }

    val resolvedScroll = scrollConnection ?: rememberGlassFloatingTabBarScrollConnection(
        inlineBehavior = GlassFloatingTabBarInlineBehavior.Never,
    )
    GlassNavBar(
        items = items,
        selectedIndex = selectedIndex,
        onItemSelected = onItemSelected,
        scrollConnection = resolvedScroll,
        playerViewModel = playerViewModel,
        pull = pull,
        onExpand = onExpand ?: { playerViewModel?.expandPlayer() ?: Unit },
        animationsActive = animationsActive,
        onActiveTabTap = onActiveTabTap,
        modifier = modifier,
    )
}

/**
 * Strictly opaque navigation pill when Liquid Glass is OFF — prevents background content
 * from bleeding through while keeping clean elevation, border, and crisp icon+label tabs.
 */
@Composable
private fun OpaqueGratiaNavigationBar(
    items: List<Screen>,
    selectedIndex: Int,
    onItemSelected: (Screen) -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = GratiaTheme.colors.isDark
    val isOled = isDark && GratiaTheme.colors.surface == Color.Black
    val topColor = when {
        isOled -> Color(0xFF17171B)
        isDark -> Color(0xFF232328)
        else -> Color(0xFFFFFFFF)
    }
    val bottomColor = when {
        isOled -> Color(0xFF101013)
        isDark -> Color(0xFF1A1A1F)
        else -> Color(0xFFF6F6FA)
    }
    val borderColor = if (isDark) {
        Color.White.copy(alpha = 0.12f)
    } else {
        Color.Black.copy(alpha = 0.08f)
    }
    val indicatorColor = when {
        isOled -> Color(0xFF26262C)
        isDark -> Color(0xFF2E2E35)
        else -> Color(0xFFEEEEF3)
    }

    Box(
        modifier = modifier
            .shadow(
                elevation = 12.dp,
                shape = CircleShape,
                ambientColor = Color.Black.copy(alpha = if (isDark) 0.45f else 0.12f),
                spotColor = Color.Black.copy(alpha = if (isDark) 0.50f else 0.16f),
            )
            .clip(CircleShape)
            .background(remember(topColor, bottomColor) { Brush.verticalGradient(listOf(topColor, bottomColor)) })
            .border(0.9.dp, borderColor, CircleShape)
            .consumeUnconsumedPointers(),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.forEachIndexed { index, screen ->
                val isSelected = index == selectedIndex
                val interactionSource = remember { MutableInteractionSource() }
                val isPressed by interactionSource.collectIsPressedAsState()
                val scale by animateFloatAsState(
                    targetValue = if (isPressed) 0.92f else 1.0f,
                    animationSpec = tween(durationMillis = 80),
                    label = "navScale",
                )
                val tint by animateColorAsState(
                    targetValue = if (isSelected) GratiaTheme.colors.accent else GratiaTheme.colors.textPrimary,
                    animationSpec = tween(durationMillis = 90),
                    label = "navTint",
                )

                val indicatorModifier = if (isSelected) {
                    Modifier
                        .padding(6.dp)
                        .clip(CircleShape)
                        .background(indicatorColor)
                        .border(0.75.dp, borderColor, CircleShape)
                } else {
                    Modifier.padding(6.dp)
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                        .then(indicatorModifier)
                        .clip(CircleShape)
                        .semantics {
                            selected = isSelected
                        }
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onItemSelected(screen) },
                        ),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (isSelected) screen.selectedIcon else screen.icon,
                        contentDescription = screen.label,
                        modifier = Modifier.size(21.dp),
                        tint = tint,
                    )
                    if (isSelected) {
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = screen.label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = tint,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Floating refractive crystal bottom navigation bar that folds inline alongside a compact
 * now-playing pill on downward scroll and lifts a refractive selection lens during tab changes
 * or horizontal drags.
 */
@Composable
private fun GlassNavBar(
    items: List<Screen>,
    selectedIndex: Int,
    onItemSelected: (Screen) -> Unit,
    scrollConnection: GlassFloatingTabBarScrollConnection,
    playerViewModel: PlayerViewModel?,
    pull: MiniPlayerPull?,
    onExpand: () -> Unit,
    animationsActive: Boolean,
    onActiveTabTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = remember { RoundedCornerShape(percent = 50) }
    val contentColor = glassContentColor()
    val selectedColor = contentColor
    val unselectedColor = contentColor.copy(alpha = 0.65f)
    val indicatorColor = glassIndicatorColor()
    val haptics = LocalHapticFeedback.current
    val currentOnItemSelected by rememberUpdatedState(onItemSelected)
    val currentItems by rememberUpdatedState(items)
    val currentSelectedIndex = rememberUpdatedState(selectedIndex)

    val currentSong = playerViewModel?.currentSong?.collectAsState()?.value
    val standaloneIndex = if (items.size > 1) items.lastIndex else -1

    val glassSurface: @Composable () -> Modifier = remember(pillShape) {
        {
            Modifier.liquidGlassChrome(
                shape = pillShape,
                preset = GlassPreset.NAVIGATION_BAR,
                shadowEnabled = true,
                innerShadowEnabled = false,
                lensEnabled = true,
            )
        }
    }

    val accessorySurface: @Composable () -> Modifier = remember(pillShape) {
        {
            Modifier.liquidGlassChrome(
                shape = pillShape,
                preset = GlassPreset.MINI_PLAYER,
                shadowEnabled = true,
                innerShadowEnabled = false,
                lensEnabled = true,
            )
        }
    }

    GlassFloatingTabBar(
        selectedTabKey = selectedIndex,
        scrollConnection = scrollConnection,
        modifier = modifier
            .windowInsetsPadding(floatingBarInsets)
            .padding(horizontal = NAV_BAR_GUTTER)
            .padding(bottom = NAV_BAR_LIFT)
            .fillMaxWidth(),
        tabBarContentModifier = glassSurface,
        inlineAccessory = if (playerViewModel != null && currentSong != null) {
            { accessoryModifier, _ ->
                GlassNowPlaying(
                    playerViewModel = playerViewModel,
                    isInline = true,
                    contentColor = contentColor,
                    pull = pull,
                    onExpand = onExpand,
                    animationsActive = animationsActive,
                    modifier = accessoryModifier.then(accessorySurface()),
                )
            }
        } else {
            null
        },
        expandedAccessory = if (playerViewModel != null && currentSong != null) {
            { accessoryModifier, _ ->
                GlassNowPlaying(
                    playerViewModel = playerViewModel,
                    isInline = false,
                    contentColor = contentColor,
                    pull = pull,
                    onExpand = onExpand,
                    animationsActive = animationsActive,
                    modifier = accessoryModifier.fillMaxWidth().then(accessorySurface()),
                )
            }
        } else {
            null
        },
        colors = GlassFloatingTabBarDefaults.colors(
            backgroundColor = Color.Transparent,
            accessoryBackgroundColor = Color.Transparent,
            indicatorColor = indicatorColor,
        ),
        elevations = GlassFloatingTabBarDefaults.elevations(
            inlineElevation = 0.dp,
            expandedElevation = 0.dp,
        ),
        sizes = GlassFloatingTabBarDefaults.sizes(
            tabBarContentPadding = PaddingValues(PILL_INSET),
            tabExpandedContentPadding = PaddingValues(vertical = TAB_VERTICAL_PADDING),
            inlineComponentSpacing = INLINE_SPACING,
            inlineBarPadding = PaddingValues(
                start = INLINE_GUTTER - NAV_BAR_GUTTER,
                end = INLINE_GUTTER - NAV_BAR_GUTTER,
                bottom = INLINE_LIFT,
            ),
        ),
        contentKey = remember(items, contentColor) {
            listOf(items, contentColor)
        },
        mergeStandaloneWhenExpanded = true,
    ) {
        items.forEachIndexed { index, screen ->
            val onClick = {
                val active = currentSelectedIndex.value
                if (index == active) {
                    onActiveTabTap()
                } else {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                val targetScreen = currentItems.getOrNull(index) ?: screen
                currentOnItemSelected(targetScreen)
            }
            val icon = @Composable {
                val isSelected = currentSelectedIndex.value == index
                val tint = if (isSelected) selectedColor else unselectedColor
                Icon(
                    imageVector = if (isSelected) screen.selectedIcon else screen.icon,
                    contentDescription = screen.label,
                    tint = tint,
                    modifier = Modifier.size(TAB_ICON_SIZE),
                )
            }
            val title = @Composable {
                val isSelected = currentSelectedIndex.value == index
                val tint = if (isSelected) selectedColor else unselectedColor
                Text(
                    text = screen.label,
                    style = glassTabLabelStyle(),
                    color = tint,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = TAB_ICON_LABEL_GAP),
                )
            }
            if (index == standaloneIndex) {
                standaloneTab(
                    key = index,
                    icon = icon,
                    onClick = onClick,
                    title = title,
                )
            } else {
                tab(
                    key = index,
                    icon = icon,
                    title = title,
                    onClick = onClick,
                )
            }
        }
    }
}

private fun Modifier.consumeUnconsumedPointers(): Modifier =
    this.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
            do {
                val event = awaitPointerEvent(PointerEventPass.Main)
                event.changes.forEach { change ->
                    if (!change.isConsumed) {
                        change.consume()
                    }
                }
            } while (event.changes.any { it.pressed })
        }
    }
