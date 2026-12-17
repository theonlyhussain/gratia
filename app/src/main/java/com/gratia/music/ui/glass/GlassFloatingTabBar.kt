@file:OptIn(ExperimentalSharedTransitionApi::class)

/*
 * FloatingTabBar v1.0.1 by Elyes Mansour
 * https://github.com/elyesmansour/compose-floating-tab-bar
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Adapted for inline/expanded centered morphing, LocalLiquidGlassExport integration,
 * merged expanded standalone tab, and lifted refractive pill navigation.
 */
package com.gratia.music.ui.glass

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.EaseInCubic
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Indication
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.ui.theme.GratiaTheme
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlin.math.roundToInt

internal val PILL_INSET = 4.dp
internal val NAV_BAR_GUTTER = 19.dp
internal val NAV_BAR_LIFT = 6.dp
internal val TAB_VERTICAL_PADDING = 6.5.dp
internal val TAB_ICON_LABEL_GAP = 1.dp
internal val TAB_ICON_SIZE = 28.dp
internal val INLINE_GUTTER = 28.dp
internal val INLINE_SPACING = 14.dp
internal val INLINE_LIFT = 7.dp
private val GESTURE_BAR_FLOOR = 15.dp

internal val floatingBarInsets: WindowInsets
    @Composable get() = WindowInsets.navigationBars.union(WindowInsets(bottom = GESTURE_BAR_FLOOR))

internal val GlassSpring = spring<Float>(dampingRatio = 0.72f, stiffness = 320f)

val LocalGlassFloatingTabBarScrollConnection =
    compositionLocalOf<GlassFloatingTabBarScrollConnection?> { null }

interface GlassFloatingTabBarScope {
    fun tab(
        key: Any,
        title: @Composable () -> Unit,
        icon: @Composable () -> Unit,
        onClick: () -> Unit,
        indication: (@Composable () -> Indication)? = null,
    )

    fun standaloneTab(
        key: Any,
        icon: @Composable () -> Unit,
        onClick: () -> Unit,
        indication: (@Composable () -> Indication)? = null,
        title: @Composable () -> Unit = {},
    )
}

@Composable
fun GlassFloatingTabBar(
    selectedTabKey: Any?,
    scrollConnection: GlassFloatingTabBarScrollConnection,
    modifier: Modifier = Modifier,
    tabBarContentModifier: @Composable () -> Modifier = { Modifier },
    inlineAccessory: (@Composable SharedTransitionScope.(Modifier, AnimatedVisibilityScope) -> Unit)? = null,
    expandedAccessory: (@Composable SharedTransitionScope.(Modifier, AnimatedVisibilityScope) -> Unit)? = null,
    colors: GlassFloatingTabBarColors = GlassFloatingTabBarDefaults.colors(),
    shapes: GlassFloatingTabBarShapes = GlassFloatingTabBarDefaults.shapes(),
    sizes: GlassFloatingTabBarSizes = GlassFloatingTabBarDefaults.sizes(),
    elevations: GlassFloatingTabBarElevations = GlassFloatingTabBarDefaults.elevations(),
    contentKey: Any? = null,
    mergeStandaloneWhenExpanded: Boolean = true,
    content: GlassFloatingTabBarScope.() -> Unit,
) {
    val scope = remember(contentKey) { GlassFloatingTabBarScopeImpl().apply(content) }
    val isAccessoryShared = inlineAccessory != null && expandedAccessory != null

    SharedTransitionLayout(modifier = modifier) {
        AnimatedContent(
            targetState = scrollConnection.isInline,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            contentAlignment = Alignment.BottomCenter,
            label = "glassFloatingTabBarFold",
        ) { isInline ->
            if (isInline) {
                InlineBar(
                    scope = scope,
                    selectedTabKey = selectedTabKey,
                    accessory = inlineAccessory,
                    isAccessoryShared = isAccessoryShared,
                    onInlineTabClick = { scrollConnection.expand() },
                    colors = colors,
                    shapes = shapes,
                    sizes = sizes,
                    elevations = elevations,
                    tabBarContentModifier = tabBarContentModifier,
                    animatedVisibilityScope = this@AnimatedContent,
                )
            } else {
                ExpandedBar(
                    scope = scope,
                    selectedTabKey = selectedTabKey,
                    mergeStandalone = mergeStandaloneWhenExpanded,
                    accessory = expandedAccessory,
                    isAccessoryShared = isAccessoryShared,
                    colors = colors,
                    shapes = shapes,
                    sizes = sizes,
                    elevations = elevations,
                    tabBarContentModifier = tabBarContentModifier,
                    animatedVisibilityScope = this@AnimatedContent,
                )
            }
        }
    }
}

class GlassFloatingTabBarScrollConnection(
    initialIsInline: Boolean = false,
    private val scrollThresholdPx: Float,
    private val inlineBehavior: GlassFloatingTabBarInlineBehavior = GlassFloatingTabBarInlineBehavior.OnScrollDown,
) : NestedScrollConnection {
    var isInline by mutableStateOf(initialIsInline)
        private set

    private var accumulatedScroll = 0f

    fun expand() {
        isInline = false
        accumulatedScroll = 0f
    }

    fun inline() {
        isInline = true
        accumulatedScroll = 0f
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (inlineBehavior == GlassFloatingTabBarInlineBehavior.Never) {
            return Offset.Zero
        }

        val scrollDelta = available.y
        if ((accumulatedScroll > 0 && scrollDelta < 0) || (accumulatedScroll < 0 && scrollDelta > 0)) {
            accumulatedScroll = 0f
        }
        accumulatedScroll += scrollDelta

        when (inlineBehavior) {
            GlassFloatingTabBarInlineBehavior.OnScrollDown -> {
                if (accumulatedScroll <= -scrollThresholdPx && !isInline) {
                    isInline = true
                    accumulatedScroll = 0f
                } else if (accumulatedScroll >= scrollThresholdPx && isInline) {
                    isInline = false
                    accumulatedScroll = 0f
                }
            }

            GlassFloatingTabBarInlineBehavior.OnScrollUp -> {
                if (accumulatedScroll >= scrollThresholdPx && !isInline) {
                    isInline = true
                    accumulatedScroll = 0f
                } else if (accumulatedScroll <= -scrollThresholdPx && isInline) {
                    isInline = false
                    accumulatedScroll = 0f
                }
            }

            GlassFloatingTabBarInlineBehavior.Never -> Unit
        }
        return Offset.Zero
    }
}

@Composable
fun rememberGlassFloatingTabBarScrollConnection(
    initialIsInline: Boolean = false,
    scrollThreshold: Dp = 50.dp,
    inlineBehavior: GlassFloatingTabBarInlineBehavior = GlassFloatingTabBarInlineBehavior.OnScrollDown,
): GlassFloatingTabBarScrollConnection = with(LocalDensity.current) {
    val scrollThresholdPx = scrollThreshold.toPx()
    remember(scrollThresholdPx, inlineBehavior, initialIsInline) {
        GlassFloatingTabBarScrollConnection(initialIsInline, scrollThresholdPx, inlineBehavior)
    }
}

enum class GlassFloatingTabBarInlineBehavior {
    Never,
    OnScrollDown,
    OnScrollUp,
}

@Composable
private fun SharedTransitionScope.InlineBar(
    scope: GlassFloatingTabBarScopeImpl,
    selectedTabKey: Any?,
    accessory: (@Composable SharedTransitionScope.(Modifier, AnimatedVisibilityScope) -> Unit)?,
    isAccessoryShared: Boolean,
    onInlineTabClick: () -> Unit,
    colors: GlassFloatingTabBarColors,
    shapes: GlassFloatingTabBarShapes,
    sizes: GlassFloatingTabBarSizes,
    elevations: GlassFloatingTabBarElevations,
    tabBarContentModifier: @Composable () -> Modifier,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    val inlineTab = scope.getInlineTab(selectedTabKey)
    val standaloneTab = scope.standaloneTab
    val hasInlineTab = inlineTab != null

    Row(
        horizontalArrangement = Arrangement.spacedBy(sizes.inlineComponentSpacing),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(sizes.inlineBarPadding)
            .then(if (accessory == null) Modifier.wrapContentWidth() else Modifier)
            .height(IntrinsicSize.Max),
    ) {
        if (hasInlineTab) {
            InlineTab(
                inlineTab = inlineTab,
                onInlineTabClick = onInlineTabClick,
                shapes = shapes,
                sizes = sizes,
                colors = colors,
                elevations = elevations,
                animatedVisibilityScope = animatedVisibilityScope,
                tabBarContentModifier = tabBarContentModifier,
                modifier = Modifier,
            )
        }

        if (accessory != null) {
            InlineAccessory(
                accessory = accessory,
                isAccessoryShared = isAccessoryShared,
                shapes = shapes,
                colors = colors,
                elevations = elevations,
                animatedVisibilityScope = animatedVisibilityScope,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }

        if (standaloneTab != null) {
            InlineStandaloneTab(
                standaloneTab = standaloneTab,
                shapes = shapes,
                colors = colors,
                elevations = elevations,
                animatedVisibilityScope = animatedVisibilityScope,
                tabBarContentModifier = tabBarContentModifier,
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(1f),
            )
        }
    }
}

@Composable
private fun SharedTransitionScope.InlineTab(
    inlineTab: GlassFloatingTabBarTab,
    onInlineTabClick: () -> Unit,
    shapes: GlassFloatingTabBarShapes,
    sizes: GlassFloatingTabBarSizes,
    colors: GlassFloatingTabBarColors,
    elevations: GlassFloatingTabBarElevations,
    animatedVisibilityScope: AnimatedVisibilityScope,
    modifier: Modifier,
    tabBarContentModifier: @Composable () -> Modifier,
) {
    Box(
        modifier = modifier
            .sharedElement(
                state = rememberSharedContentState("tabGroup"),
                animatedVisibilityScope = animatedVisibilityScope,
                zIndexInOverlay = 1f,
            )
            .then(
                if (elevations.inlineElevation > 0.dp) {
                    Modifier.shadow(shape = shapes.tabBarShape, elevation = elevations.inlineElevation)
                } else {
                    Modifier
                },
            )
            .background(color = colors.backgroundColor, shape = shapes.tabBarShape)
            .clip(shapes.tabBarShape)
            .then(tabBarContentModifier())
            .clickable(
                onClick = {
                    onInlineTabClick()
                    inlineTab.onClick()
                },
                indication = inlineTab.indication?.invoke(),
                interactionSource = remember { MutableInteractionSource() },
            )
            .padding(sizes.tabInlineContentPadding),
    ) {
        TabCell(
            icon = {
                Box(
                    Modifier.sharedElement(
                        state = rememberSharedContentState("tab#${inlineTab.key}-icon"),
                        animatedVisibilityScope = animatedVisibilityScope,
                        zIndexInOverlay = 1f,
                    ),
                ) {
                    inlineTab.icon()
                }
            },
            title = { inlineTab.title() },
            isInline = true,
        )
    }
}

@Composable
private fun SharedTransitionScope.InlineStandaloneTab(
    standaloneTab: GlassFloatingTabBarTab,
    shapes: GlassFloatingTabBarShapes,
    colors: GlassFloatingTabBarColors,
    elevations: GlassFloatingTabBarElevations,
    animatedVisibilityScope: AnimatedVisibilityScope,
    modifier: Modifier,
    tabBarContentModifier: @Composable () -> Modifier,
) {
    TabCell(
        icon = standaloneTab.icon,
        title = standaloneTab.title,
        isInline = true,
        isStandalone = true,
        modifier = modifier
            .sharedElement(
                state = rememberSharedContentState("standaloneTab"),
                animatedVisibilityScope = animatedVisibilityScope,
                zIndexInOverlay = 1f,
            )
            .then(
                if (elevations.inlineElevation > 0.dp) {
                    Modifier.shadow(shape = shapes.standaloneTabShape, elevation = elevations.inlineElevation)
                } else {
                    Modifier
                },
            )
            .background(color = colors.backgroundColor, shape = shapes.standaloneTabShape)
            .clip(shapes.standaloneTabShape)
            .then(tabBarContentModifier())
            .clickable(
                onClick = standaloneTab.onClick,
                indication = standaloneTab.indication?.invoke(),
                interactionSource = remember { MutableInteractionSource() },
            ),
    )
}

@Composable
private fun SharedTransitionScope.InlineAccessory(
    accessory: (@Composable SharedTransitionScope.(Modifier, AnimatedVisibilityScope) -> Unit)?,
    isAccessoryShared: Boolean,
    colors: GlassFloatingTabBarColors,
    shapes: GlassFloatingTabBarShapes,
    elevations: GlassFloatingTabBarElevations,
    animatedVisibilityScope: AnimatedVisibilityScope,
    modifier: Modifier,
) {
    accessory?.let { acc ->
        Box(
            modifier = modifier.then(
                if (isAccessoryShared) {
                    Modifier.sharedElement(
                        state = rememberSharedContentState("accessory"),
                        animatedVisibilityScope = animatedVisibilityScope,
                    )
                } else {
                    Modifier.animateEnterExitAccessory(
                        sharedTransitionScope = this,
                        animatedVisibilityScope = animatedVisibilityScope,
                    )
                },
            ),
        ) {
            acc(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (elevations.inlineElevation > 0.dp) {
                            Modifier.shadow(shape = shapes.accessoryShape, elevation = elevations.inlineElevation)
                        } else {
                            Modifier
                        },
                    )
                    .background(color = colors.accessoryBackgroundColor, shapes.accessoryShape)
                    .clip(shapes.accessoryShape),
                animatedVisibilityScope,
            )
        }
    }
}

@Composable
private fun SharedTransitionScope.ExpandedBar(
    scope: GlassFloatingTabBarScopeImpl,
    selectedTabKey: Any?,
    mergeStandalone: Boolean,
    accessory: (@Composable SharedTransitionScope.(Modifier, AnimatedVisibilityScope) -> Unit)?,
    isAccessoryShared: Boolean,
    colors: GlassFloatingTabBarColors,
    shapes: GlassFloatingTabBarShapes,
    sizes: GlassFloatingTabBarSizes,
    elevations: GlassFloatingTabBarElevations,
    tabBarContentModifier: @Composable () -> Modifier,
    animatedVisibilityScope: AnimatedVisibilityScope,
) {
    val standaloneTab = scope.standaloneTab.takeUnless { mergeStandalone }
    val pillTabs = scope.standaloneTab
        ?.takeIf { mergeStandalone }
        ?.let { scope.tabs + it }
        ?: scope.tabs
    val hasTabGroup = pillTabs.isNotEmpty()

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(sizes.componentSpacing),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (accessory != null) {
            ExpandedAccessory(
                accessory = accessory,
                isAccessoryShared = isAccessoryShared,
                shapes = shapes,
                colors = colors,
                elevations = elevations,
                animatedVisibilityScope = animatedVisibilityScope,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(sizes.componentSpacing),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Max),
        ) {
            if (hasTabGroup) {
                ExpandedTabs(
                    scope = scope,
                    tabs = pillTabs,
                    selectedTabKey = selectedTabKey,
                    shapes = shapes,
                    sizes = sizes,
                    colors = colors,
                    elevations = elevations,
                    animatedVisibilityScope = animatedVisibilityScope,
                    tabBarContentModifier = tabBarContentModifier,
                    modifier = Modifier.weight(1f),
                )
            }

            if (standaloneTab != null) {
                ExpandedStandaloneTab(
                    standaloneTab = standaloneTab,
                    shapes = shapes,
                    colors = colors,
                    elevations = elevations,
                    animatedVisibilityScope = animatedVisibilityScope,
                    tabBarContentModifier = tabBarContentModifier,
                    modifier = Modifier
                        .fillMaxHeight()
                        .aspectRatio(1f),
                )
            }
        }
    }
}

@Composable
private fun SharedTransitionScope.ExpandedAccessory(
    accessory: @Composable SharedTransitionScope.(Modifier, AnimatedVisibilityScope) -> Unit,
    isAccessoryShared: Boolean,
    colors: GlassFloatingTabBarColors,
    shapes: GlassFloatingTabBarShapes,
    elevations: GlassFloatingTabBarElevations,
    animatedVisibilityScope: AnimatedVisibilityScope,
    modifier: Modifier,
) {
    Box(
        modifier = modifier.then(
            if (isAccessoryShared) {
                Modifier.sharedElement(
                    state = rememberSharedContentState("accessory"),
                    animatedVisibilityScope = animatedVisibilityScope,
                )
            } else {
                Modifier.animateEnterExitAccessory(
                    sharedTransitionScope = this,
                    animatedVisibilityScope = animatedVisibilityScope,
                )
            },
        ),
    ) {
        accessory(
            Modifier
                .then(
                    if (elevations.expandedElevation > 0.dp) {
                        Modifier.shadow(shape = shapes.accessoryShape, elevation = elevations.expandedElevation)
                    } else {
                        Modifier
                    },
                )
                .background(color = colors.accessoryBackgroundColor, shapes.accessoryShape)
                .clip(shapes.accessoryShape),
            animatedVisibilityScope,
        )
    }
}

@Composable
private fun SharedTransitionScope.ExpandedTabs(
    scope: GlassFloatingTabBarScopeImpl,
    tabs: List<GlassFloatingTabBarTab>,
    selectedTabKey: Any?,
    shapes: GlassFloatingTabBarShapes,
    sizes: GlassFloatingTabBarSizes,
    colors: GlassFloatingTabBarColors,
    elevations: GlassFloatingTabBarElevations,
    animatedVisibilityScope: AnimatedVisibilityScope,
    modifier: Modifier,
    tabBarContentModifier: @Composable () -> Modifier,
) {
    val glassState = LocalLiquidGlassState.current
    val inlineTab = scope.getInlineTab(selectedTabKey)
    val selectedTabIndex = tabs.indexOfFirst { it.key == selectedTabKey }
    val currentSelectedTabIndex by rememberUpdatedState(selectedTabIndex)
    val currentTabs by rememberUpdatedState(tabs)
    val reduceAnimation = glassState.reduceMotion
    val selectionSpec: AnimationSpec<Float> = if (reduceAnimation) snap() else GlassSpring
    val haptics = LocalHapticFeedback.current

    val coroutineScope = rememberCoroutineScope()
    val pill = remember { GlassPillMotion(coroutineScope, selectedTabIndex.coerceAtLeast(0)) }
    pill.reduceMotion = reduceAnimation

    val glassPill = glassState.isActive &&
        glassState.usesBackdropCapture &&
        glassState.renderTier != LiquidGlassRenderTier.ACCESSIBILITY_OPAQUE
    val barGlass = rememberLayerBackdrop()
    val tabRow = rememberLayerBackdrop()

    var rowSize by remember { mutableStateOf(IntSize.Zero) }
    var lastHapticTab by remember { mutableIntStateOf(selectedTabIndex) }
    var lastSelectedTabIndex by remember { mutableIntStateOf(selectedTabIndex) }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val isRtl = layoutDirection == LayoutDirection.Rtl
    val tabCount = tabs.size
    val tabSpacingPx = with(density) { sizes.tabSpacing.toPx() }
    val tabWidthPx = if (rowSize.width > 0 && tabCount > 0) {
        (rowSize.width - tabSpacingPx * (tabCount - 1)) / tabCount
    } else {
        0f
    }
    val tabStepPx = if (rowSize.width > 0 && tabCount > 0) {
        (rowSize.width + tabSpacingPx) / tabCount
    } else {
        0f
    }
    pill.stepDp = tabStepPx / density.density
    val currentTabStepPx by rememberUpdatedState(tabStepPx)
    val currentIsRtl by rememberUpdatedState(isRtl)

    val contentPadding = sizes.tabBarContentPadding
    val padLeftPx = with(density) { contentPadding.calculateLeftPadding(layoutDirection).toPx() }
    val padTopPx = with(density) { contentPadding.calculateTopPadding().toPx() }
    val padBottomPx = with(density) { contentPadding.calculateBottomPadding().toPx() }
    val rowHeightPx = rowSize.height.toFloat()
    val restSize = Size(tabWidthPx, rowHeightPx)
    val liftedHeightPx = rowHeightPx + padTopPx + padBottomPx +
        with(density) { PILL_GROW_HEIGHT.toPx() }
    val liftedSize = if (rowHeightPx > 0f) {
        Size(liftedHeightPx * tabWidthPx / rowHeightPx, liftedHeightPx)
    } else {
        restSize
    }
    val pillCenterInRow: (Float) -> Offset = { position ->
        val x = position * tabStepPx + tabWidthPx / 2f
        Offset(if (isRtl) rowSize.width - x else x, rowHeightPx / 2f)
    }
    val showPill = selectedTabIndex >= 0 && tabWidthPx > 0f

    LaunchedEffect(selectedTabIndex) {
        if (selectedTabIndex >= 0) {
            if (lastSelectedTabIndex < 0) {
                pill.snapTo(selectedTabIndex)
            } else {
                pill.animateTo(selectedTabIndex)
            }
        }
        lastSelectedTabIndex = selectedTabIndex
        lastHapticTab = selectedTabIndex
    }

    Box(
        modifier = modifier.sharedElement(
            state = rememberSharedContentState("tabGroup"),
            animatedVisibilityScope = animatedVisibilityScope,
            zIndexInOverlay = 1f,
        ),
    ) {
        CompositionLocalProvider(LocalLiquidGlassExport provides barGlass) {
            Box(
                modifier = Modifier
                    .then(
                        if (elevations.expandedElevation > 0.dp) {
                            Modifier.shadow(shape = shapes.tabBarShape, elevation = elevations.expandedElevation)
                        } else {
                            Modifier
                        },
                    )
                    .background(color = colors.backgroundColor, shape = shapes.tabBarShape)
                    .clip(shapes.tabBarShape)
                    .then(tabBarContentModifier())
                    .padding(contentPadding),
            ) {
                if (showPill && (!glassPill || pill.isFlat)) {
                    FlatSelectionPill(
                        color = colors.indicatorColor,
                        modifier = Modifier
                            .matchParentSize()
                            .pillPlacement(
                                center = { pillCenterInRow(pill.position) },
                                size = { pill.liveSize(restSize, liftedSize) },
                            ),
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(sizes.tabSpacing),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { rowSize = it }
                        .layerBackdrop(tabRow)
                        .pointerInput(Unit) {
                            val touchSlop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down = awaitFirstDown(
                                    requireUnconsumed = false,
                                    pass = PointerEventPass.Initial,
                                )
                                val step = currentTabStepPx
                                val startIdx = currentSelectedTabIndex
                                if (startIdx < 0 || step <= 0f || currentTabs.isEmpty()) {
                                    return@awaitEachGesture
                                }
                                val pointer = down.id
                                var totalDx = 0f
                                var totalDy = 0f
                                var dragging = false
                                var completedNormally = false
                                val direction = if (currentIsRtl) -1f else 1f
                                var accumulatedTabDrag = 0f
                                var lastPointerPos = down.position

                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == pointer }
                                        ?: break
                                    if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                                        completedNormally = true
                                        if (dragging) {
                                            change.consume()
                                            val finalIdxFloat = (startIdx + accumulatedTabDrag / step)
                                                .coerceIn(0f, currentTabs.lastIndex.toFloat())
                                            val newIndex = finalIdxFloat.roundToInt()
                                            pill.release(newIndex)
                                            if (newIndex != currentSelectedTabIndex && newIndex in currentTabs.indices) {
                                                currentTabs[newIndex].onClick()
                                            }
                                        }
                                        break
                                    }

                                    val delta = change.position - lastPointerPos
                                    lastPointerPos = change.position
                                    if (!dragging) {
                                        totalDx += delta.x
                                        totalDy += delta.y
                                        if (kotlin.math.abs(totalDx) >= touchSlop &&
                                            kotlin.math.abs(totalDx) > kotlin.math.abs(totalDy)
                                        ) {
                                            dragging = true
                                            change.consume()
                                            pill.startDrag()
                                            accumulatedTabDrag = totalDx * direction
                                            val approxFloat = (startIdx + accumulatedTabDrag / step)
                                                .coerceIn(0f, currentTabs.lastIndex.toFloat())
                                            pill.dragTo(approxFloat)
                                            val approxTab = approxFloat.roundToInt()
                                            if (approxTab != lastHapticTab) {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                lastHapticTab = approxTab
                                            }
                                        }
                                    } else {
                                        change.consume()
                                        accumulatedTabDrag += delta.x * direction
                                        val approxFloat = (startIdx + accumulatedTabDrag / step)
                                            .coerceIn(0f, currentTabs.lastIndex.toFloat())
                                        pill.dragTo(approxFloat)
                                        val approxTab = approxFloat.roundToInt()
                                        if (approxTab != lastHapticTab) {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            lastHapticTab = approxTab
                                        }
                                    }
                                }
                                if (dragging && !completedNormally) {
                                    pill.release(currentSelectedTabIndex)
                                }
                            }
                        },
                ) {
                    tabs.forEach { tab ->
                        val isSelected = tab.key == selectedTabKey
                        val iconScale by animateFloatAsState(
                            targetValue = if (isSelected) 1.08f else 1f,
                            animationSpec = selectionSpec,
                            label = "glassTabScale",
                        )
                        TabCell(
                            icon = {
                                Box(
                                    modifier = (if (tab.key == inlineTab?.key) {
                                        Modifier.sharedElement(
                                            state = rememberSharedContentState("tab#${tab.key}-icon"),
                                            animatedVisibilityScope = animatedVisibilityScope,
                                            zIndexInOverlay = 1f,
                                        )
                                    } else {
                                        Modifier.animateEnterExitTab(
                                            sharedTransitionScope = this@ExpandedTabs,
                                            animatedVisibilityScope = animatedVisibilityScope,
                                        )
                                    }).graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                                ) {
                                    tab.icon()
                                }
                            },
                            title = {
                                Box(
                                    Modifier.animateEnterExitTab(
                                        sharedTransitionScope = this@ExpandedTabs,
                                        animatedVisibilityScope = animatedVisibilityScope,
                                    ),
                                ) {
                                    tab.title()
                                }
                            },
                            isInline = false,
                            modifier = Modifier
                                .weight(1f)
                                .skipToLookaheadSize()
                                .clip(shapes.tabShape)
                                .semantics(mergeDescendants = true) {
                                    selected = isSelected
                                    role = Role.Tab
                                }
                                .clickable(
                                    onClick = tab.onClick,
                                    indication = tab.indication?.invoke(),
                                    interactionSource = remember { MutableInteractionSource() },
                                )
                                .padding(sizes.tabExpandedContentPadding),
                        )
                    }
                }
            }
        }

        if (glassPill && showPill && !pill.isFlat) {
            GlassSelectionPill(
                motion = pill,
                fillColor = colors.indicatorColor,
                barGlass = barGlass,
                tabRow = tabRow,
                modifier = Modifier
                    .matchParentSize()
                    .pillPlacement(
                        center = { pillCenterInRow(pill.position) + Offset(padLeftPx, padTopPx) },
                        size = { pill.liveSize(restSize, liftedSize) },
                    ),
            )
        }
    }
}

@Composable
private fun SharedTransitionScope.ExpandedStandaloneTab(
    standaloneTab: GlassFloatingTabBarTab,
    shapes: GlassFloatingTabBarShapes,
    colors: GlassFloatingTabBarColors,
    elevations: GlassFloatingTabBarElevations,
    animatedVisibilityScope: AnimatedVisibilityScope,
    modifier: Modifier,
    tabBarContentModifier: @Composable () -> Modifier,
) {
    TabCell(
        icon = standaloneTab.icon,
        title = standaloneTab.title,
        isInline = false,
        isStandalone = true,
        modifier = modifier
            .sharedElement(
                state = rememberSharedContentState("standaloneTab"),
                animatedVisibilityScope = animatedVisibilityScope,
                zIndexInOverlay = 1f,
            )
            .then(
                if (elevations.expandedElevation > 0.dp) {
                    Modifier.shadow(shape = shapes.standaloneTabShape, elevation = elevations.expandedElevation)
                } else {
                    Modifier
                },
            )
            .background(color = colors.backgroundColor, shape = shapes.standaloneTabShape)
            .clip(shapes.standaloneTabShape)
            .then(tabBarContentModifier())
            .clickable(
                onClick = standaloneTab.onClick,
                indication = standaloneTab.indication?.invoke(),
                interactionSource = remember { MutableInteractionSource() },
            ),
    )
}

@Composable
private fun TabCell(
    icon: @Composable () -> Unit,
    title: @Composable () -> Unit,
    isInline: Boolean,
    modifier: Modifier = Modifier,
    isStandalone: Boolean = false,
) {
    Column(
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier,
    ) {
        icon()
        if (!isStandalone && !isInline) {
            title()
        }
    }
}

@Composable
private fun Modifier.animateEnterExitAccessory(
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
): Modifier = with(sharedTransitionScope) {
    with(animatedVisibilityScope) {
        val animatedAlpha by transition.animateFloat(label = "accessoryAlpha") { targetState ->
            when (targetState) {
                EnterExitState.Visible -> 1f
                else -> 0f
            }
        }
        this@animateEnterExitAccessory
            .renderInSharedTransitionScopeOverlay()
            .graphicsLayer(
                compositingStrategy = CompositingStrategy.ModulateAlpha,
                alpha = animatedAlpha,
            )
    }
}

@Composable
private fun Modifier.animateEnterExitTab(
    sharedTransitionScope: SharedTransitionScope,
    animatedVisibilityScope: AnimatedVisibilityScope,
): Modifier = with(sharedTransitionScope) {
    with(animatedVisibilityScope) {
        val enterStartFraction = 0.5f
        val enterEndFraction = 0.8f
        val durationMs = 150

        val animatedAlpha by transition.animateFloat(
            transitionSpec = {
                keyframes {
                    durationMillis = durationMs
                    if (targetState == EnterExitState.Visible) {
                        0f atFraction enterStartFraction using FastOutSlowInEasing
                        1f atFraction enterEndFraction
                    }
                }
            },
            label = "tabEnterExitAlpha",
        ) { targetState ->
            when (targetState) {
                EnterExitState.Visible -> 1f
                else -> 0f
            }
        }

        val blurRadius = with(LocalDensity.current) { 12.dp.toPx() }
        val animatedBlur by transition.animateFloat(
            transitionSpec = {
                keyframes {
                    durationMillis = durationMs
                    if (targetState == EnterExitState.Visible) {
                        blurRadius atFraction enterStartFraction using FastOutSlowInEasing
                        0f atFraction enterEndFraction
                    }
                }
            },
            label = "tabEnterExitBlur",
        ) { targetState ->
            when (targetState) {
                EnterExitState.Visible -> 0f
                else -> blurRadius
            }
        }

        graphicsLayer {
            alpha = animatedAlpha
            renderEffect = if (animatedBlur > 0f && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BlurEffect(animatedBlur, animatedBlur)
            } else {
                null
            }
        }
    }
}

private class GlassFloatingTabBarScopeImpl : GlassFloatingTabBarScope {
    val tabs = mutableStateListOf<GlassFloatingTabBarTab>()
    var standaloneTab: GlassFloatingTabBarTab? by mutableStateOf(null)
        private set
    private var inlineTab: GlassFloatingTabBarTab? = null

    fun getInlineTab(selectedTabKey: Any?): GlassFloatingTabBarTab? {
        return if (selectedTabKey != standaloneTab?.key) {
            val selectedTab = tabs.find { it.key == selectedTabKey }
            if (selectedTab != null) {
                inlineTab = selectedTab
                selectedTab
            } else {
                inlineTab ?: tabs.firstOrNull()
            }
        } else {
            inlineTab ?: tabs.firstOrNull()
        }
    }

    override fun tab(
        key: Any,
        title: @Composable () -> Unit,
        icon: @Composable () -> Unit,
        onClick: () -> Unit,
        indication: (@Composable () -> Indication)?,
    ) {
        tabs.add(
            GlassFloatingTabBarTab(
                key = key,
                title = title,
                icon = icon,
                onClick = onClick,
                indication = indication,
            ),
        )
    }

    override fun standaloneTab(
        key: Any,
        icon: @Composable () -> Unit,
        onClick: () -> Unit,
        indication: (@Composable () -> Indication)?,
        title: @Composable () -> Unit,
    ) {
        standaloneTab = GlassFloatingTabBarTab(
            key = key,
            title = title,
            icon = icon,
            onClick = onClick,
            indication = indication,
        )
    }
}

private data class GlassFloatingTabBarTab(
    val key: Any,
    val title: @Composable () -> Unit,
    val icon: @Composable () -> Unit,
    val onClick: () -> Unit,
    val indication: (@Composable () -> Indication)?,
)

@Immutable
data class GlassFloatingTabBarColors(
    val backgroundColor: Color,
    val standaloneTabBackgroundColor: Color,
    val indicatorColor: Color,
    val accessoryBackgroundColor: Color,
)

@Immutable
data class GlassFloatingTabBarShapes(
    val tabBarShape: Shape,
    val standaloneTabShape: Shape,
    val tabShape: Shape,
    val indicatorShape: Shape,
    val accessoryShape: Shape,
)

@Immutable
data class GlassFloatingTabBarElevations(
    val inlineElevation: Dp,
    val expandedElevation: Dp,
)

@Immutable
data class GlassFloatingTabBarSizes(
    val tabBarContentPadding: PaddingValues,
    val tabInlineContentPadding: PaddingValues,
    val tabExpandedContentPadding: PaddingValues,
    val inlineBarPadding: PaddingValues,
    val componentSpacing: Dp,
    val inlineComponentSpacing: Dp,
    val tabSpacing: Dp,
)

object GlassFloatingTabBarDefaults {
    @Composable
    fun colors(
        backgroundColor: Color = Color.Transparent,
        standaloneTabBackgroundColor: Color = backgroundColor,
        indicatorColor: Color = glassIndicatorColor(),
        accessoryBackgroundColor: Color = Color.Transparent,
    ): GlassFloatingTabBarColors = GlassFloatingTabBarColors(
        backgroundColor = backgroundColor,
        standaloneTabBackgroundColor = standaloneTabBackgroundColor,
        indicatorColor = indicatorColor,
        accessoryBackgroundColor = accessoryBackgroundColor,
    )

    fun shapes(
        tabBarShape: Shape = CircleShape,
        standaloneTabShape: Shape = CircleShape,
        tabShape: Shape = CircleShape,
        indicatorShape: Shape = CircleShape,
        accessoryShape: Shape = CircleShape,
    ): GlassFloatingTabBarShapes = GlassFloatingTabBarShapes(
        tabBarShape = tabBarShape,
        standaloneTabShape = standaloneTabShape,
        tabShape = tabShape,
        indicatorShape = indicatorShape,
        accessoryShape = accessoryShape,
    )

    fun sizes(
        tabBarContentPadding: PaddingValues = PaddingValues(PILL_INSET),
        tabInlineContentPadding: PaddingValues = PaddingValues(10.dp),
        tabExpandedContentPadding: PaddingValues = PaddingValues(vertical = TAB_VERTICAL_PADDING),
        inlineBarPadding: PaddingValues = PaddingValues(
            start = INLINE_GUTTER - NAV_BAR_GUTTER,
            end = INLINE_GUTTER - NAV_BAR_GUTTER,
            bottom = INLINE_LIFT,
        ),
        componentSpacing: Dp = 8.dp,
        inlineComponentSpacing: Dp = INLINE_SPACING,
        tabSpacing: Dp = 6.dp,
    ): GlassFloatingTabBarSizes = GlassFloatingTabBarSizes(
        tabBarContentPadding = tabBarContentPadding,
        tabInlineContentPadding = tabInlineContentPadding,
        tabExpandedContentPadding = tabExpandedContentPadding,
        inlineBarPadding = inlineBarPadding,
        componentSpacing = componentSpacing,
        inlineComponentSpacing = inlineComponentSpacing,
        tabSpacing = tabSpacing,
    )

    fun elevations(
        inlineElevation: Dp = 0.dp,
        expandedElevation: Dp = 0.dp,
    ): GlassFloatingTabBarElevations = GlassFloatingTabBarElevations(
        inlineElevation = inlineElevation,
        expandedElevation = expandedElevation,
    )
}

@Composable
internal fun glassTabLabelStyle(): androidx.compose.ui.text.TextStyle =
    MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, letterSpacing = 0.5.sp)

private val FADE_HEIGHT = 180.dp
private val FADE_HEIGHT_WITH_MINI_PLAYER = 254.dp
private const val FADE_STOPS = 16
private val TAP_GUARD_MARGIN = 8.dp

/** Smooth eased bottom gradient behind floating chrome so scrolled items transition softly under crystal glass. */
@Composable
fun BottomFadeScrim(
    modifier: Modifier = Modifier,
    withMiniPlayer: Boolean = false,
    pageColor: Color = GratiaTheme.colors.background,
) {
    val inset = floatingBarInsets.asPaddingValues().calculateBottomPadding()
    val height by animateDpAsState(
        targetValue = inset + if (withMiniPlayer) FADE_HEIGHT_WITH_MINI_PLAYER else FADE_HEIGHT,
        animationSpec = tween(220),
        label = "bottomFadeScrimHeight",
    )
    val brush = remember(pageColor) {
        Brush.verticalGradient(
            colorStops = Array(FADE_STOPS) { i ->
                val t = i / (FADE_STOPS - 1f)
                t to pageColor.copy(alpha = EaseInCubic.transform(t))
            },
        )
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(brush),
    )
}

/**
 * Blocks clicks and drags across gaps and side gutters behind the floating bars so near misses
 * never trigger underlying list items or album cards.
 */
@Composable
fun FloatingBarsTapGuard(
    barsHeightPx: () -> Int,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .layout { measurable, constraints ->
                val bars = barsHeightPx()
                val height = if (bars <= 0) 0 else (bars + TAP_GUARD_MARGIN.roundToPx())
                val placeable = measurable.measure(
                    Constraints.fixed(
                        width = constraints.maxWidth,
                        height = height.coerceAtMost(constraints.maxHeight),
                    ),
                )
                layout(placeable.width, placeable.height) {
                    placeable.place(0, 0)
                }
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            },
    )
}
