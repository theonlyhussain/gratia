package com.gratia.music.ui.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop

enum class GlassPreset {
    NAVIGATION_BAR,
    NAVIGATION_INDICATOR,
    MINI_PLAYER,
    HEADER_CONTROL,
    FLOATING_BUTTON,
    SEARCH_SURFACE,
    FILTER_CHIP,
    PANEL_CARD,
    PLAYER_CONTROL,
    SHEET_SURFACE,
}

@Immutable
data class LiquidGlassSpec(
    val blurRadius: Dp,
    val refractionHeight: Dp,
    val refractionAmount: Dp,
    val chromaticAberration: Boolean,
    val surfaceColor: Color,
    val accessibleOpaqueColor: Color,
    val highlightColor: Color,
    val borderColorStart: Color,
    val borderColorEnd: Color,
    val shadowRadius: Dp,
    val shadowAlpha: Float,
    val innerShadowRadius: Dp = 0.dp,
    val innerShadowAlpha: Float = 0f,
    val useVibrancy: Boolean = true,
    val frostedBlurRadius: Dp = 16.dp,
    val resolutionScale: Float = 0.33f,
    val frostedResolutionScale: Float = 0.25f,
    val saturation: Float = 1.5f,
    val depthEffect: Boolean = true,
    val hairlineWidth: Dp = 0.5.dp,
    val hairlineColor: Color = Color.White.copy(alpha = 0.12f),
    val useDarkSpecularHighlight: Boolean = false,
)

@Immutable
data class LiquidGlassState(
    val isEnabled: Boolean = false,
    val isFeatureSupported: Boolean = false,
    val renderTier: LiquidGlassRenderTier = LiquidGlassRenderTier.NONE,
    val isDark: Boolean = false,
    val isOled: Boolean = false,
    val reduceMotion: Boolean = false,
    val appBackdrop: LayerBackdrop? = null,
) {
    val isActive: Boolean
        get() = isEnabled && isFeatureSupported && renderTier != LiquidGlassRenderTier.NONE

    val usesBackdropCapture: Boolean
        get() = isActive &&
            (renderTier == LiquidGlassRenderTier.FROSTED_BLUR_GPU ||
                renderTier == LiquidGlassRenderTier.FULL_REFRACTION_SHADER) &&
            appBackdrop != null

    val usesLensShader: Boolean
        get() = isActive && renderTier == LiquidGlassRenderTier.FULL_REFRACTION_SHADER

    fun specFor(preset: GlassPreset): LiquidGlassSpec =
        LiquidGlassConfig.specFor(
            preset = preset,
            isDark = isDark,
            isOled = isOled,
        )

    companion object {
        val Disabled = LiquidGlassState()
    }
}

val LocalLiquidGlassState = staticCompositionLocalOf { LiquidGlassState.Disabled }

/** Screen-content backdrop captured outside floating glass surfaces to avoid recursive sampling. */
val LocalLiquidGlassBackdrop = staticCompositionLocalOf<LayerBackdrop?> { null }

/** Optional exported glass layer recorded without rim/shadow for elevated travelling lenses. */
val LocalLiquidGlassExport = compositionLocalOf<LayerBackdrop?> { null }

/** Foreground icon/label color over a refractive glass surface. */
fun glassContentColor(isDark: Boolean): Color =
    if (isDark) Color.White else Color.Black

@Composable
fun glassContentColor(): Color = glassContentColor(isDark = LocalLiquidGlassState.current.isDark)

/** Selected-tab indicator fill inside the floating glass navigation pill. */
fun glassIndicatorColor(isDark: Boolean): Color =
    if (isDark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.50f)

@Composable
fun glassIndicatorColor(): Color = glassIndicatorColor(isDark = LocalLiquidGlassState.current.isDark)

object LiquidGlassConfig {
    const val VIBRANCY = 1f
    const val BLUR_RADIUS_DP = 8f
    const val FROST_BLUR_RADIUS_DP = 16f
    const val LENS_HEIGHT_FACTOR = 0.5f
    const val LENS_AMOUNT_FACTOR = 0.5f
    const val LENS_MAX_DP = 48f
    const val SURFACE_OPACITY = 0.40f
    const val GLASS_RESOLUTION_SCALE = 0.33f
    const val FROST_RESOLUTION_SCALE = 0.25f

    val HairlineWidth: Dp = 0.5.dp
    val HairlineColor: Color = Color.White.copy(alpha = 0.12f)
    val LightHairlineWidth: Dp = 0.75.dp
    val LightHairlineColor: Color = Color(0xFF0F172A).copy(alpha = 0.13f)

    private val LightGlassBase = Color(0xFFFAFAFA)
    private val DarkGlassBase = Color(0xFF121212)

    fun specFor(
        preset: GlassPreset,
        isDark: Boolean,
        isOled: Boolean,
    ): LiquidGlassSpec {
        val highlight = if (isDark) {
            Color.White.copy(alpha = 0.50f)
        } else {
            Color(0xFF0F172A).copy(alpha = 0.16f)
        }
        val borderStart = if (isDark) {
            Color.White.copy(alpha = 0.22f)
        } else {
            Color.White.copy(alpha = 0.85f)
        }
        val borderEnd = if (isDark) {
            Color.White.copy(alpha = 0.10f)
        } else {
            Color(0xFF0F172A).copy(alpha = 0.14f)
        }
        val hairlineWidth = if (isDark) HairlineWidth else LightHairlineWidth
        val hairlineColor = if (isDark) HairlineColor else LightHairlineColor

        val glassBase = if (isDark) DarkGlassBase else LightGlassBase
        val darkOpaque = if (isOled) Color(0xFF101014) else Color(0xFF1C1C22)
        val lightOpaque = Color(0xFFFFFFFF)
        val opaqueBase = if (isDark) darkOpaque else lightOpaque
        val saturationBoost = 1f + 0.5f * VIBRANCY
        val defaultLensHeight = (LENS_HEIGHT_FACTOR * LENS_MAX_DP).dp
        val defaultLensAmount = (LENS_AMOUNT_FACTOR * LENS_MAX_DP).dp

        return when (preset) {
            GlassPreset.NAVIGATION_BAR -> LiquidGlassSpec(
                blurRadius = BLUR_RADIUS_DP.dp,
                refractionHeight = defaultLensHeight,
                refractionAmount = defaultLensAmount,
                chromaticAberration = true,
                surfaceColor = glassBase.copy(alpha = if (isDark) SURFACE_OPACITY else 0.62f),
                accessibleOpaqueColor = opaqueBase,
                highlightColor = highlight,
                borderColorStart = borderStart,
                borderColorEnd = borderEnd,
                shadowRadius = 24.dp,
                shadowAlpha = if (isDark) 0.10f else 0.14f,
                innerShadowRadius = 0.dp,
                innerShadowAlpha = 0f,
                useVibrancy = true,
                frostedBlurRadius = FROST_BLUR_RADIUS_DP.dp,
                resolutionScale = GLASS_RESOLUTION_SCALE,
                frostedResolutionScale = FROST_RESOLUTION_SCALE,
                saturation = saturationBoost,
                depthEffect = true,
                hairlineWidth = hairlineWidth,
                hairlineColor = hairlineColor,
                useDarkSpecularHighlight = !isDark,
            )

            GlassPreset.NAVIGATION_INDICATOR -> LiquidGlassSpec(
                blurRadius = 0.dp,
                refractionHeight = 12.dp,
                refractionAmount = 14.dp,
                chromaticAberration = true,
                surfaceColor = glassIndicatorColor(isDark),
                accessibleOpaqueColor = opaqueBase,
                highlightColor = highlight,
                borderColorStart = if (isDark) Color.White.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.90f),
                borderColorEnd = borderEnd,
                shadowRadius = 12.dp,
                shadowAlpha = if (isDark) 0.30f else 0.16f,
                innerShadowRadius = 0.dp,
                innerShadowAlpha = 0f,
                useVibrancy = false,
                frostedBlurRadius = 0.dp,
                resolutionScale = 1f,
                frostedResolutionScale = 1f,
                saturation = 1f,
                depthEffect = false,
                hairlineWidth = hairlineWidth,
                hairlineColor = if (isDark) Color.White.copy(alpha = 0.16f) else Color(0xFF0F172A).copy(alpha = 0.15f),
                useDarkSpecularHighlight = !isDark,
            )

            GlassPreset.MINI_PLAYER -> LiquidGlassSpec(
                blurRadius = BLUR_RADIUS_DP.dp,
                refractionHeight = defaultLensHeight,
                refractionAmount = defaultLensAmount,
                chromaticAberration = true,
                surfaceColor = glassBase.copy(alpha = if (isDark) SURFACE_OPACITY else 0.62f),
                accessibleOpaqueColor = opaqueBase,
                highlightColor = highlight,
                borderColorStart = borderStart,
                borderColorEnd = borderEnd,
                shadowRadius = 24.dp,
                shadowAlpha = if (isDark) 0.10f else 0.14f,
                innerShadowRadius = 0.dp,
                innerShadowAlpha = 0f,
                useVibrancy = true,
                frostedBlurRadius = FROST_BLUR_RADIUS_DP.dp,
                resolutionScale = GLASS_RESOLUTION_SCALE,
                frostedResolutionScale = FROST_RESOLUTION_SCALE,
                saturation = saturationBoost,
                depthEffect = true,
                hairlineWidth = hairlineWidth,
                hairlineColor = hairlineColor,
                useDarkSpecularHighlight = !isDark,
            )

            GlassPreset.HEADER_CONTROL -> LiquidGlassSpec(
                blurRadius = BLUR_RADIUS_DP.dp,
                refractionHeight = defaultLensHeight,
                refractionAmount = defaultLensAmount,
                chromaticAberration = true,
                surfaceColor = glassBase.copy(alpha = if (isDark) SURFACE_OPACITY else 0.62f),
                accessibleOpaqueColor = opaqueBase,
                highlightColor = highlight,
                borderColorStart = borderStart,
                borderColorEnd = borderEnd,
                shadowRadius = 20.dp,
                shadowAlpha = if (isDark) 0.10f else 0.12f,
                useVibrancy = true,
                frostedBlurRadius = FROST_BLUR_RADIUS_DP.dp,
                resolutionScale = GLASS_RESOLUTION_SCALE,
                frostedResolutionScale = FROST_RESOLUTION_SCALE,
                saturation = saturationBoost,
                depthEffect = true,
                hairlineWidth = hairlineWidth,
                hairlineColor = hairlineColor,
                useDarkSpecularHighlight = !isDark,
            )

            GlassPreset.FLOATING_BUTTON -> LiquidGlassSpec(
                blurRadius = BLUR_RADIUS_DP.dp,
                refractionHeight = defaultLensHeight,
                refractionAmount = defaultLensAmount,
                chromaticAberration = true,
                surfaceColor = glassBase.copy(alpha = if (isDark) SURFACE_OPACITY else 0.64f),
                accessibleOpaqueColor = opaqueBase,
                highlightColor = highlight,
                borderColorStart = borderStart,
                borderColorEnd = borderEnd,
                shadowRadius = 20.dp,
                shadowAlpha = if (isDark) 0.10f else 0.12f,
                useVibrancy = true,
                frostedBlurRadius = FROST_BLUR_RADIUS_DP.dp,
                resolutionScale = GLASS_RESOLUTION_SCALE,
                frostedResolutionScale = FROST_RESOLUTION_SCALE,
                saturation = saturationBoost,
                depthEffect = true,
                hairlineWidth = hairlineWidth,
                hairlineColor = hairlineColor,
                useDarkSpecularHighlight = !isDark,
            )

            GlassPreset.SEARCH_SURFACE -> LiquidGlassSpec(
                blurRadius = BLUR_RADIUS_DP.dp,
                refractionHeight = defaultLensHeight,
                refractionAmount = defaultLensAmount,
                chromaticAberration = false,
                surfaceColor = glassBase.copy(alpha = if (isDark) 0.44f else 0.68f),
                accessibleOpaqueColor = opaqueBase,
                highlightColor = highlight,
                borderColorStart = borderStart,
                borderColorEnd = borderEnd,
                shadowRadius = 12.dp,
                shadowAlpha = if (isDark) 0.08f else 0.10f,
                useVibrancy = true,
                frostedBlurRadius = FROST_BLUR_RADIUS_DP.dp,
                resolutionScale = GLASS_RESOLUTION_SCALE,
                frostedResolutionScale = FROST_RESOLUTION_SCALE,
                saturation = saturationBoost,
                depthEffect = true,
                hairlineWidth = hairlineWidth,
                hairlineColor = hairlineColor,
                useDarkSpecularHighlight = !isDark,
            )

            GlassPreset.FILTER_CHIP -> LiquidGlassSpec(
                blurRadius = BLUR_RADIUS_DP.dp,
                refractionHeight = 16.dp,
                refractionAmount = 18.dp,
                chromaticAberration = false,
                surfaceColor = glassBase.copy(alpha = if (isDark) SURFACE_OPACITY else 0.66f),
                accessibleOpaqueColor = opaqueBase,
                highlightColor = highlight,
                borderColorStart = borderStart,
                borderColorEnd = borderEnd,
                shadowRadius = 8.dp,
                shadowAlpha = if (isDark) 0.06f else 0.09f,
                useVibrancy = true,
                frostedBlurRadius = FROST_BLUR_RADIUS_DP.dp,
                resolutionScale = GLASS_RESOLUTION_SCALE,
                frostedResolutionScale = FROST_RESOLUTION_SCALE,
                saturation = saturationBoost,
                depthEffect = true,
                hairlineWidth = hairlineWidth,
                hairlineColor = hairlineColor,
                useDarkSpecularHighlight = !isDark,
            )

            GlassPreset.PANEL_CARD -> LiquidGlassSpec(
                blurRadius = BLUR_RADIUS_DP.dp,
                refractionHeight = 18.dp,
                refractionAmount = 18.dp,
                chromaticAberration = false,
                surfaceColor = glassBase.copy(alpha = if (isDark) 0.46f else 0.72f),
                accessibleOpaqueColor = opaqueBase,
                highlightColor = highlight,
                borderColorStart = borderStart,
                borderColorEnd = borderEnd,
                shadowRadius = 16.dp,
                shadowAlpha = if (isDark) 0.08f else 0.10f,
                useVibrancy = true,
                frostedBlurRadius = FROST_BLUR_RADIUS_DP.dp,
                resolutionScale = GLASS_RESOLUTION_SCALE,
                frostedResolutionScale = FROST_RESOLUTION_SCALE,
                saturation = saturationBoost,
                depthEffect = true,
                hairlineWidth = hairlineWidth,
                hairlineColor = hairlineColor,
                useDarkSpecularHighlight = !isDark,
            )

            GlassPreset.PLAYER_CONTROL -> LiquidGlassSpec(
                blurRadius = BLUR_RADIUS_DP.dp,
                refractionHeight = 20.dp,
                refractionAmount = 22.dp,
                chromaticAberration = true,
                surfaceColor = DarkGlassBase.copy(alpha = SURFACE_OPACITY),
                accessibleOpaqueColor = Color(0xFF20222A),
                highlightColor = Color.White.copy(alpha = 0.50f),
                borderColorStart = Color.White.copy(alpha = 0.22f),
                borderColorEnd = Color.White.copy(alpha = 0.08f),
                shadowRadius = 16.dp,
                shadowAlpha = 0.12f,
                useVibrancy = true,
                frostedBlurRadius = FROST_BLUR_RADIUS_DP.dp,
                resolutionScale = GLASS_RESOLUTION_SCALE,
                frostedResolutionScale = FROST_RESOLUTION_SCALE,
                saturation = saturationBoost,
                depthEffect = true,
                hairlineWidth = HairlineWidth,
                hairlineColor = HairlineColor,
                useDarkSpecularHighlight = false,
            )

            GlassPreset.SHEET_SURFACE -> LiquidGlassSpec(
                blurRadius = FROST_BLUR_RADIUS_DP.dp,
                refractionHeight = 0.dp,
                refractionAmount = 0.dp,
                chromaticAberration = false,
                surfaceColor = glassBase.copy(alpha = if (isDark) 0.88f else 0.92f),
                accessibleOpaqueColor = opaqueBase,
                highlightColor = highlight,
                borderColorStart = borderStart,
                borderColorEnd = borderEnd,
                shadowRadius = 24.dp,
                shadowAlpha = if (isDark) 0.22f else 0.16f,
                useVibrancy = false,
                frostedBlurRadius = FROST_BLUR_RADIUS_DP.dp,
                resolutionScale = FROST_RESOLUTION_SCALE,
                frostedResolutionScale = FROST_RESOLUTION_SCALE,
                saturation = 1.15f,
                depthEffect = false,
                hairlineWidth = hairlineWidth,
                hairlineColor = hairlineColor,
                useDarkSpecularHighlight = !isDark,
            )
        }
    }
}
