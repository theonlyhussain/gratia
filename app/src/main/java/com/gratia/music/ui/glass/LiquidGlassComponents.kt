package com.gratia.music.ui.glass

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.ui.components.bounceClick
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.RuntimeShaderHealth
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.highlight.HighlightStyle
import com.kyant.backdrop.highlight.backdropHighlight
import com.kyant.backdrop.isRuntimeShaderSupported
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow

@Composable
fun rememberOptionalLayerBackdrop(
    enabled: Boolean,
    onDraw: ContentDrawScope.() -> Unit = { drawContent() },
): LayerBackdrop? {
    if (!enabled) return null
    return rememberLayerBackdrop(onDraw = onDraw)
}

fun Modifier.optionalLayerBackdrop(backdrop: LayerBackdrop?): Modifier =
    if (backdrop != null) this.layerBackdrop(backdrop) else this

/**
 * Scales edge lens refraction proportionally for controls narrower than the full-width bar
 * so circular buttons and compact badges never wrap refraction across the full radius.
 */
internal fun adaptiveLensFactorPx(minDimensionPx: Float, reference110DpPx: Float): Float {
    if (minDimensionPx <= 0f || reference110DpPx <= 0f) return 0f
    return (minDimensionPx / reference110DpPx).coerceIn(0.32f, 1f)
}

internal fun glassHighlightFor(spec: LiquidGlassSpec): Highlight =
    if (spec.useDarkSpecularHighlight) {
        Highlight(
            width = 0.75.dp,
            blurRadius = 0.4.dp,
            alpha = 0.85f,
            style = HighlightStyle.Default(
                color = spec.highlightColor,
                blendMode = BlendMode.SrcOver,
            ),
        )
    } else {
        Highlight.Default
    }

internal fun glassPerimeterBrush(spec: LiquidGlassSpec): Brush =
    Brush.linearGradient(listOf(spec.borderColorStart, spec.borderColorEnd))

/**
 * Draws only the directional specular rim of liquid glass around a filled control without
 * performing a full backdrop capture pass.
 */
@Composable
fun Modifier.liquidGlassRim(shape: CornerBasedShape): Modifier {
    val state = LocalLiquidGlassState.current
    if (!state.isActive || state.renderTier == LiquidGlassRenderTier.ACCESSIBILITY_OPAQUE) {
        return this
    }
    val spec = state.specFor(GlassPreset.HEADER_CONTROL)
    return backdropHighlight(
        shape = { shape },
        highlight = { glassHighlightFor(spec) },
    )
}

/**
 * Lightweight crystal glass surface match over a uniform page background where backdrop
 * sampling is unnecessary. Preserves [fallbackColor] strictly when Liquid Glass is disabled.
 */
@Composable
fun Modifier.lightweightLiquidGlass(
    shape: CornerBasedShape,
    fallbackColor: Color,
): Modifier {
    val state = LocalLiquidGlassState.current
    val spec = state.specFor(GlassPreset.PANEL_CARD)
    return if (state.isActive && state.renderTier != LiquidGlassRenderTier.ACCESSIBILITY_OPAQUE) {
        this
            .clip(shape)
            .background(spec.surfaceColor, shape)
            .backdropHighlight(
                shape = { shape },
                highlight = { glassHighlightFor(spec) },
            )
            .border(BorderStroke(spec.hairlineWidth, glassPerimeterBrush(spec)), shape)
    } else {
        this
            .clip(shape)
            .background(fallbackColor.copy(alpha = 1f), shape)
            .border(0.5.dp, GratiaTheme.colors.glassBorder, shape)
    }
}

@Composable
fun Modifier.liquidGlassChrome(
    shape: Shape,
    preset: GlassPreset = GlassPreset.PANEL_CARD,
    tintColor: Color = Color.Unspecified,
    opaqueFallbackColor: Color = Color.Unspecified,
    shadowEnabled: Boolean = true,
    innerShadowEnabled: Boolean = true,
    lensEnabled: Boolean = true,
    useBackdropCapture: Boolean = true,
    backdropOverride: Backdrop? = null,
    exportedBackdrop: LayerBackdrop? = LocalLiquidGlassExport.current,
): Modifier {
    val state = LocalLiquidGlassState.current
    val appBackdrop = LocalLiquidGlassBackdrop.current

    val spec = remember(state.isDark, state.isOled, preset) { state.specFor(preset) }
    val resolvedSurfaceColor = if (tintColor.isSpecified && tintColor.alpha > 0f) {
        tintColor
    } else {
        spec.surfaceColor
    }

    if (!state.isActive) {
        val opaqueColor = (if (opaqueFallbackColor.isSpecified) {
            opaqueFallbackColor
        } else {
            spec.accessibleOpaqueColor
        }).copy(alpha = 1f)
        return this
            .clip(shape)
            .background(opaqueColor, shape)
    }

    if (state.renderTier == LiquidGlassRenderTier.ACCESSIBILITY_OPAQUE) {
        return this
            .clip(shape)
            .background(spec.accessibleOpaqueColor.copy(alpha = 1f), shape)
            .border(spec.hairlineWidth, spec.borderColorStart, shape)
    }

    val backdrop: Backdrop? = if (useBackdropCapture && (state.usesBackdropCapture || backdropOverride != null)) {
        backdropOverride ?: appBackdrop
    } else {
        null
    }

    val shapeLambda: () -> Shape = remember(shape) { { shape } }
    val highlightLambda: () -> Highlight = remember(spec) {
        val cached = glassHighlightFor(spec)
        val fn: () -> Highlight = { cached }
        fn
    }
    val perimeterBrush = remember(spec) { glassPerimeterBrush(spec) }

    if (backdrop == null) {
        val baseModifier = this
            .then(
                if (shadowEnabled && spec.shadowAlpha > 0f) {
                    Modifier.shadow(
                        elevation = (spec.shadowRadius * 0.25f).coerceAtLeast(2.dp),
                        shape = shape,
                        ambientColor = Color.Black.copy(alpha = spec.shadowAlpha),
                        spotColor = Color.Black.copy(alpha = spec.shadowAlpha),
                    )
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(resolvedSurfaceColor, shape)
            .then(
                if (shape is CornerBasedShape) {
                    Modifier.backdropHighlight(
                        shape = shapeLambda,
                        highlight = highlightLambda,
                    )
                } else {
                    Modifier
                },
            )
            .border(BorderStroke(spec.hairlineWidth, perimeterBrush), shape)
        return baseModifier
    }

    val usesLens = state.usesLensShader &&
        lensEnabled &&
        spec.refractionHeight > 0.dp &&
        spec.refractionAmount > 0.dp &&
        shape is CornerBasedShape &&
        !RuntimeShaderHealth.isShaderBroken

    val resolutionScale = if (usesLens) spec.resolutionScale else spec.frostedResolutionScale
    val blurRadiusDp = if (usesLens) spec.blurRadius else spec.frostedBlurRadius

    val effectsLambda: com.kyant.backdrop.BackdropEffectScope.() -> Unit = remember(
        spec,
        usesLens,
        blurRadiusDp,
        resolutionScale,
    ) {
        {
            val blurPx = blurRadiusDp.toPx() * resolutionScale
            if (spec.useVibrancy && spec.saturation != 1f) {
                colorControls(saturation = spec.saturation)
            }
            if (blurPx > 0f) {
                blur(blurPx)
            }
            if (usesLens &&
                size.isSpecified &&
                size.minDimension > 0f &&
                isRuntimeShaderSupported() &&
                !RuntimeShaderHealth.isShaderBroken
            ) {
                val rawHeight = spec.refractionHeight.toPx() * resolutionScale
                val rawAmount = spec.refractionAmount.toPx() * resolutionScale
                val maxHeight = size.minDimension * 0.48f
                val maxAmount = size.minDimension * 0.65f
                val h = rawHeight.coerceAtMost(maxHeight)
                val a = rawAmount.coerceAtMost(maxAmount)
                if (h > 0.5f && a > 0.5f) {
                    lens(
                        refractionHeight = h,
                        refractionAmount = a,
                        depthEffect = spec.depthEffect,
                        chromaticAberration = spec.chromaticAberration,
                    )
                }
            }
        }
    }
    val shadowLambda: () -> Shadow? = remember(shadowEnabled, spec) {
        if (shadowEnabled && spec.shadowAlpha > 0f) {
            val cached = Shadow(
                radius = spec.shadowRadius,
                offset = DpOffset(0.dp, spec.shadowRadius / 6f),
                color = Color.Black.copy(alpha = spec.shadowAlpha),
            )
            val fn: () -> Shadow? = { cached }
            fn
        } else {
            val fn: () -> Shadow? = { null }
            fn
        }
    }
    val innerShadowLambda: (() -> InnerShadow?)? = remember(innerShadowEnabled, spec) {
        if (innerShadowEnabled && spec.innerShadowAlpha > 0f && spec.innerShadowRadius > 0.dp) {
            val cached = InnerShadow(
                radius = spec.innerShadowRadius,
                color = Color.White.copy(alpha = spec.innerShadowAlpha),
            )
            val fn: () -> InnerShadow? = { cached }
            fn
        } else {
            null
        }
    }
    val surfaceLambda: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit = remember(resolvedSurfaceColor) {
        { drawRect(color = resolvedSurfaceColor, size = size) }
    }

    return this
        .drawBackdrop(
            backdrop = backdrop,
            shape = shapeLambda,
            effects = effectsLambda,
            highlight = highlightLambda,
            shadow = shadowLambda,
            innerShadow = innerShadowLambda,
            exportedBackdrop = exportedBackdrop,
            onDrawSurface = surfaceLambda,
            backdropScale = resolutionScale,
        )
        .border(BorderStroke(spec.hairlineWidth, perimeterBrush), shape)
}

@Composable
fun LiquidGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    preset: GlassPreset = GlassPreset.PANEL_CARD,
    tintColor: Color = Color.Unspecified,
    backdropOverride: Backdrop? = null,
    useBackdropCapture: Boolean = true,
    normalBackgroundColor: Color = GratiaTheme.colors.surface,
    normalBorderColor: Color = Color.Transparent,
    normalBorderWidth: Dp = 0.dp,
    normalElevation: Dp = 0.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val state = LocalLiquidGlassState.current
    val resolvedModifier = if (state.isActive) {
        modifier.liquidGlassChrome(
            shape = shape,
            preset = preset,
            tintColor = tintColor,
            opaqueFallbackColor = normalBackgroundColor,
            lensEnabled = useBackdropCapture && state.usesLensShader,
            useBackdropCapture = useBackdropCapture,
            backdropOverride = if (useBackdropCapture) backdropOverride else null,
            exportedBackdrop = null,
        )
    } else {
        modifier
            .then(
                if (normalElevation > 0.dp) {
                    Modifier.shadow(elevation = normalElevation, shape = shape)
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(normalBackgroundColor.copy(alpha = 1f), shape)
            .then(
                if (normalBorderWidth > 0.dp && normalBorderColor != Color.Transparent) {
                    Modifier.border(BorderStroke(normalBorderWidth, normalBorderColor), shape)
                } else {
                    Modifier
                },
            )
    }

    Box(
        modifier = resolvedModifier,
        propagateMinConstraints = true,
        content = content,
    )
}

@Composable
fun LiquidGlassOverlayContainerColor(
    defaultColor: Color = GratiaTheme.colors.surface,
): Color {
    val state = LocalLiquidGlassState.current
    if (!state.isActive) return defaultColor.copy(alpha = 1f)
    val spec = state.specFor(GlassPreset.SHEET_SURFACE)
    return if (state.renderTier == LiquidGlassRenderTier.ACCESSIBILITY_OPAQUE) {
        spec.accessibleOpaqueColor.copy(alpha = 1f)
    } else {
        spec.surfaceColor
    }
}

@Composable
fun LiquidGlassIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp,
    preset: GlassPreset = GlassPreset.HEADER_CONTROL,
    tint: Color = GratiaTheme.colors.textPrimary,
    normalBackgroundColor: Color = GratiaTheme.colors.surface,
    glassTintColor: Color = Color.Unspecified,
    backdropOverride: Backdrop? = null,
    enabled: Boolean = true,
) {
    val state = LocalLiquidGlassState.current
    val surfaceModifier = if (state.isActive) {
        Modifier.liquidGlassChrome(
            shape = CircleShape,
            preset = preset,
            tintColor = glassTintColor,
            opaqueFallbackColor = normalBackgroundColor,
            backdropOverride = backdropOverride,
            exportedBackdrop = null,
        )
    } else {
        Modifier
            .clip(CircleShape)
            .background(normalBackgroundColor.copy(alpha = 1f))
            .border(0.5.dp, GratiaTheme.colors.glassBorder, CircleShape)
    }

    val effectiveTint = if (state.isActive && preset == GlassPreset.HEADER_CONTROL && !glassTintColor.isSpecified) {
        glassContentColor(state.isDark)
    } else {
        tint
    }

    Box(
        modifier = modifier
            .size(size)
            .then(surfaceModifier)
            .then(
                if (enabled) {
                    Modifier.bounceClick(onClick = onClick)
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = effectiveTint.copy(alpha = if (enabled) effectiveTint.alpha else 0.4f),
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
fun LiquidGlassPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    shape: Shape = RoundedCornerShape(12.dp),
    preset: GlassPreset = GlassPreset.PANEL_CARD,
    normalBackgroundColor: Color = GratiaTheme.colors.surfaceHover,
    contentColor: Color = GratiaTheme.colors.textPrimary,
    glassTintColor: Color = Color.Unspecified,
    backdropOverride: Backdrop? = null,
    contentPadding: PaddingValues = PaddingValues(
        horizontal = GratiaTheme.spacing.medium,
        vertical = 10.dp,
    ),
) {
    val state = LocalLiquidGlassState.current
    val surfaceModifier = if (state.isActive) {
        Modifier.liquidGlassChrome(
            shape = shape,
            preset = preset,
            tintColor = glassTintColor,
            opaqueFallbackColor = normalBackgroundColor,
            backdropOverride = backdropOverride,
            exportedBackdrop = null,
        )
    } else {
        SurfaceFallbackModifier(shape = shape, backgroundColor = normalBackgroundColor)
    }

    Row(
        modifier = modifier
            .then(surfaceModifier)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(contentPadding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            fontFamily = Inter,
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SurfaceFallbackModifier(
    shape: Shape,
    backgroundColor: Color,
): Modifier = Modifier
    .clip(shape)
    .background(backgroundColor.copy(alpha = 1f), shape)
    .border(0.5.dp, GratiaTheme.colors.glassBorder, shape)
