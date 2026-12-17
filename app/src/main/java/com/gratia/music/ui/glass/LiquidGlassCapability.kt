package com.gratia.music.ui.glass

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kyant.backdrop.RuntimeShaderHealth

/**
 * Progressive rendering tiers selected from Android platform API level, driver shader
 * health, and accessibility/power-saving state.
 *
 * Accessibility/shader pattern adapted from QWEA0/Liquid-Glass-Android (`GlassAccessibility.kt`,
 * MIT License), and GPU RenderEffect/AGSL tier checks follow Kyant0/AndroidLiquidGlass
 * (`Platform.kt`, Apache License 2.0).
 */
enum class LiquidGlassRenderTier {
    /** Disabled by user or unsupported on Android 11 and below (API < 31). */
    NONE,

    /** High-contrast / reduced-transparency accessibility fallback using readable opaque fills. */
    ACCESSIBILITY_OPAQUE,

    /** Android 12 / 12L (API 31–32) GPU RenderEffect backdrop blur, vibrancy, tint & edge highlights, or safe fallback on API 33+. */
    FROSTED_BLUR_GPU,

    /** Android 13+ (API 33+) full AGSL RuntimeShader lens refraction, dispersion & frosted blur. */
    FULL_REFRACTION_SHADER,
}

@Immutable
data class LiquidGlassEnvironment(
    val sdkInt: Int = Build.VERSION.SDK_INT,
    val prefersReducedTransparency: Boolean = false,
    val prefersReducedMotion: Boolean = false,
    val isPowerSaveMode: Boolean = false,
    val isHardwareAccelerated: Boolean = true,
    val isShaderBroken: Boolean = false,
) {
    val isFeatureSupported: Boolean
        get() = sdkInt >= Build.VERSION_CODES.S

    val supportsRuntimeShaderTier: Boolean
        get() = sdkInt >= Build.VERSION_CODES.TIRAMISU && isHardwareAccelerated && !isShaderBroken
}

object LiquidGlassCapability {

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    fun isSupportedOnDevice(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= Build.VERSION_CODES.S

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
    fun isLensShaderSupportedOnSdk(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= Build.VERSION_CODES.TIRAMISU

    fun resolveRenderTier(
        enabled: Boolean,
        env: LiquidGlassEnvironment,
    ): LiquidGlassRenderTier {
        if (!enabled || !env.isFeatureSupported) {
            return LiquidGlassRenderTier.NONE
        }
        if (env.prefersReducedTransparency || !env.isHardwareAccelerated) {
            return LiquidGlassRenderTier.ACCESSIBILITY_OPAQUE
        }
        if (!env.supportsRuntimeShaderTier || env.isPowerSaveMode) {
            return LiquidGlassRenderTier.FROSTED_BLUR_GPU
        }
        return LiquidGlassRenderTier.FULL_REFRACTION_SHADER
    }

    fun readEnvironment(
        context: Context,
        userReduceMotion: Boolean = false,
        isHardwareAccelerated: Boolean = true,
    ): LiquidGlassEnvironment {
        val reducedTransparency = runCatching {
            Settings.Secure.getInt(
                context.contentResolver,
                "high_text_contrast_enabled",
                0
            ) == 1
        }.getOrDefault(false)

        val systemReducedMotion = !runCatching {
            ValueAnimator.areAnimatorsEnabled()
        }.getOrDefault(true)

        val powerSave = runCatching {
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
        }.getOrDefault(false)

        return LiquidGlassEnvironment(
            sdkInt = Build.VERSION.SDK_INT,
            prefersReducedTransparency = reducedTransparency,
            prefersReducedMotion = userReduceMotion || systemReducedMotion,
            isPowerSaveMode = powerSave,
            isHardwareAccelerated = isHardwareAccelerated,
            isShaderBroken = RuntimeShaderHealth.isShaderBroken,
        )
    }
}

@Composable
fun rememberLiquidGlassEnvironment(userReduceMotion: Boolean): LiquidGlassEnvironment {
    val context = LocalContext.current
    val view = LocalView.current
    val hwAccel = view.isHardwareAccelerated
    val shaderBroken = RuntimeShaderHealth.isShaderBroken
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    var env by remember(context, userReduceMotion, hwAccel, shaderBroken) {
        mutableStateOf(
            LiquidGlassCapability.readEnvironment(
                context = context,
                userReduceMotion = userReduceMotion,
                isHardwareAccelerated = hwAccel,
            )
        )
    }

    DisposableEffect(context, userReduceMotion, hwAccel, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                env = LiquidGlassCapability.readEnvironment(
                    context = context,
                    userReduceMotion = userReduceMotion,
                    isHardwareAccelerated = view.isHardwareAccelerated,
                )
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    return env
}
