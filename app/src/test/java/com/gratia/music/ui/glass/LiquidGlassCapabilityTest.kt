package com.gratia.music.ui.glass

import android.os.Build
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.RuntimeShaderHealth
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassCapabilityTest {

    @After
    fun tearDown() {
        RuntimeShaderHealth.resetForTest()
    }

    @Test
    fun `android version detection strictly gates on API 31 and shader tier on API 33`() {
        assertFalse(LiquidGlassCapability.isSupportedOnDevice(Build.VERSION_CODES.O)) // API 26
        assertFalse(LiquidGlassCapability.isSupportedOnDevice(Build.VERSION_CODES.Q)) // API 29
        assertFalse(LiquidGlassCapability.isSupportedOnDevice(Build.VERSION_CODES.R)) // API 30

        assertTrue(LiquidGlassCapability.isSupportedOnDevice(Build.VERSION_CODES.S)) // API 31
        assertTrue(LiquidGlassCapability.isSupportedOnDevice(Build.VERSION_CODES.S_V2)) // API 32
        assertTrue(LiquidGlassCapability.isSupportedOnDevice(Build.VERSION_CODES.TIRAMISU)) // API 33
        assertTrue(LiquidGlassCapability.isSupportedOnDevice(35)) // API 35
        assertTrue(LiquidGlassCapability.isSupportedOnDevice(36)) // API 36

        assertFalse(LiquidGlassCapability.isLensShaderSupportedOnSdk(Build.VERSION_CODES.R))
        assertFalse(LiquidGlassCapability.isLensShaderSupportedOnSdk(Build.VERSION_CODES.S))
        assertFalse(LiquidGlassCapability.isLensShaderSupportedOnSdk(Build.VERSION_CODES.S_V2))
        assertTrue(LiquidGlassCapability.isLensShaderSupportedOnSdk(Build.VERSION_CODES.TIRAMISU))
        assertTrue(LiquidGlassCapability.isLensShaderSupportedOnSdk(36))
    }

    @Test
    fun `disabled state resolves to NONE on every API level`() {
        listOf(30, 31, 32, 33, 35, 36).forEach { sdk ->
            val env = LiquidGlassEnvironment(sdkInt = sdk)
            val tier = LiquidGlassCapability.resolveRenderTier(enabled = false, env = env)
            assertEquals("Expected NONE when disabled on API $sdk", LiquidGlassRenderTier.NONE, tier)

            val state = LiquidGlassState(
                isEnabled = false,
                isFeatureSupported = env.isFeatureSupported,
                renderTier = tier,
            )
            assertFalse(state.isActive)
            assertFalse(state.usesBackdropCapture)
            assertFalse(state.usesLensShader)
        }
    }

    @Test
    fun `enabled state selects frosted blur on API 31-32 and full refraction shader on API 33+`() {
        assertEquals(
            LiquidGlassRenderTier.NONE,
            LiquidGlassCapability.resolveRenderTier(true, LiquidGlassEnvironment(sdkInt = 30)),
        )
        assertEquals(
            LiquidGlassRenderTier.FROSTED_BLUR_GPU,
            LiquidGlassCapability.resolveRenderTier(true, LiquidGlassEnvironment(sdkInt = 31)),
        )
        assertEquals(
            LiquidGlassRenderTier.FROSTED_BLUR_GPU,
            LiquidGlassCapability.resolveRenderTier(true, LiquidGlassEnvironment(sdkInt = 32)),
        )
        assertEquals(
            LiquidGlassRenderTier.FULL_REFRACTION_SHADER,
            LiquidGlassCapability.resolveRenderTier(true, LiquidGlassEnvironment(sdkInt = 33)),
        )
        assertEquals(
            LiquidGlassRenderTier.FULL_REFRACTION_SHADER,
            LiquidGlassCapability.resolveRenderTier(true, LiquidGlassEnvironment(sdkInt = 36)),
        )
    }

    @Test
    fun `accessibility, power save, software rendering, and shader failure degrade safely without crashing`() {
        val api33Baseline = LiquidGlassEnvironment(sdkInt = 33)

        assertEquals(
            LiquidGlassRenderTier.ACCESSIBILITY_OPAQUE,
            LiquidGlassCapability.resolveRenderTier(true, api33Baseline.copy(prefersReducedTransparency = true)),
        )
        assertEquals(
            LiquidGlassRenderTier.ACCESSIBILITY_OPAQUE,
            LiquidGlassCapability.resolveRenderTier(true, api33Baseline.copy(isHardwareAccelerated = false)),
        )
        assertEquals(
            LiquidGlassRenderTier.FROSTED_BLUR_GPU,
            LiquidGlassCapability.resolveRenderTier(true, api33Baseline.copy(isPowerSaveMode = true)),
        )

        RuntimeShaderHealth.markBroken(IllegalStateException("Simulated AGSL driver error"))
        assertTrue(RuntimeShaderHealth.isShaderBroken)
        assertEquals(
            LiquidGlassRenderTier.FROSTED_BLUR_GPU,
            LiquidGlassCapability.resolveRenderTier(
                enabled = true,
                env = api33Baseline.copy(isShaderBroken = RuntimeShaderHealth.isShaderBroken),
            ),
        )
    }

    @Test
    fun `adaptive lens scaling protects small controls and zero bounds`() {
        assertEquals(0f, adaptiveLensFactorPx(0f, 330f), 0.0001f)
        assertEquals(0f, adaptiveLensFactorPx(120f, 0f), 0.0001f)
        assertEquals(0.32f, adaptiveLensFactorPx(48f, 330f), 0.0001f)
        assertEquals(144f / 330f, adaptiveLensFactorPx(144f, 330f), 0.001f)
        assertEquals(1f, adaptiveLensFactorPx(600f, 330f), 0.0001f)
    }

    @Test
    fun `centralized preset specs are coherent in light, dark, and OLED modes`() {
        val modes = listOf(false to false, true to false, true to true)
        modes.forEach { (isDark, isOled) ->
            GlassPreset.entries.forEach { preset ->
                val spec = LiquidGlassConfig.specFor(preset, isDark = isDark, isOled = isOled)
                assertTrue("Blur radius negative for $preset", spec.blurRadius.value >= 0f)
                assertTrue("Surface alpha out of range for $preset", spec.surfaceColor.alpha in 0f..1f)
                assertTrue("Accessible fill too transparent for $preset", spec.accessibleOpaqueColor.alpha >= 0.99f)
                assertTrue("Inner shadow radius negative for $preset", spec.innerShadowRadius.value >= 0f)
                assertTrue("Inner shadow alpha out of range for $preset", spec.innerShadowAlpha in 0f..1f)
            }
            val navSpec = LiquidGlassConfig.specFor(GlassPreset.NAVIGATION_BAR, isDark, isOled)
            assertEquals(8.dp, navSpec.blurRadius)
            assertTrue(navSpec.frostedBlurRadius >= 16.dp)
            assertTrue(navSpec.refractionHeight >= 16.dp)
            assertTrue(navSpec.saturation >= 1.4f)
            assertTrue(navSpec.resolutionScale in 0.2f..0.4f)
            val miniSpec = LiquidGlassConfig.specFor(GlassPreset.MINI_PLAYER, isDark, isOled)
            assertTrue(miniSpec.blurRadius >= 8.dp)
            assertTrue(miniSpec.refractionHeight >= 16.dp)
            assertTrue(miniSpec.depthEffect)
            assertTrue(miniSpec.chromaticAberration)
            val playerSpec = LiquidGlassConfig.specFor(GlassPreset.PLAYER_CONTROL, isDark, isOled)
            assertTrue(playerSpec.blurRadius >= 8.dp)
            assertTrue(playerSpec.refractionHeight >= 16.dp)
            assertTrue(playerSpec.chromaticAberration)
        }
    }
}
