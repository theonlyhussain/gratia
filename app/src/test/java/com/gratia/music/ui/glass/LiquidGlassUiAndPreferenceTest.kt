package com.gratia.music.ui.glass

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.gratia.music.ui.player.CompactPlayerHeader
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.ThemeOption
import com.gratia.music.data.model.SongEntity
import com.gratia.music.ui.Screen
import com.gratia.music.ui.bottomNavItems
import com.gratia.music.ui.components.CollectionDetailActions
import com.gratia.music.ui.components.CollectionDetailHeader
import com.gratia.music.ui.components.CreditPerson
import com.gratia.music.ui.components.CreditsCard
import com.gratia.music.ui.components.GratiaNavigationBar
import com.gratia.music.ui.components.SimpChip
import com.gratia.music.ui.components.SongInfoDialog
import com.gratia.music.ui.onboarding.WelcomeScreen
import com.gratia.music.ui.screens.SettingsAppearanceScreen
import com.gratia.music.ui.theme.GratiaTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class LiquidGlassUiAndPreferenceTest {

    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun resetPreference() = runBlocking {
        SettingsDataStore(context).setLiquidGlassEnabled(false)
    }

    @Test
    fun `liquid glass preference defaults to false and persists changes`() = runBlocking {
        val store = SettingsDataStore(context)
        assertFalse(store.liquidGlassEnabledFlow.first())

        store.setLiquidGlassEnabled(true)
        assertTrue(store.liquidGlassEnabledFlow.first())

        store.setLiquidGlassEnabled(false)
        assertFalse(store.liquidGlassEnabledFlow.first())
    }

    @Test
    @Config(sdk = [30])
    fun `android 11 and below hides liquid glass option in onboarding`() {
        val store = SettingsDataStore(context)
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                WelcomeScreen(
                    selectedTheme = ThemeOption.DARK,
                    settingsDataStore = store,
                    onContinue = {},
                )
            }
        }
        compose.waitUntil(timeoutMillis = 5_000L) {
            compose.onAllNodesWithText("Welcome to Gratia").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()

        compose.onAllNodesWithText("Enable Liquid Glass").assertCountEquals(0)
        compose.onAllNodesWithText("Liquid Glass").assertCountEquals(0)
    }

    @Test
    @Config(sdk = [30])
    fun `android 11 and below hides liquid glass toggle in appearance settings`() {
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.LIGHT) {
                SettingsAppearanceScreen(onNavigateBack = {})
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("Liquid Glass").assertCountEquals(0)
    }

    @Test
    @Config(sdk = [31])
    fun `android 12 exposes frosted blur tier and settings toggle`() = runBlocking {
        val store = SettingsDataStore(context)
        var latestEnabled = false
        compose.setContent {
            val enabled by store.liquidGlassEnabledFlow.collectAsState(initial = false)
            latestEnabled = enabled
            val env = LiquidGlassEnvironment(sdkInt = 31)
            val tier = LiquidGlassCapability.resolveRenderTier(enabled, env)
            val state = LiquidGlassState(
                isEnabled = enabled,
                isFeatureSupported = env.isFeatureSupported,
                renderTier = tier,
                isDark = true,
            )
            GratiaTheme(themeOption = ThemeOption.DARK) {
                CompositionLocalProvider(LocalLiquidGlassState provides state) {
                    SettingsAppearanceScreen(onNavigateBack = {})
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Liquid Glass").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("settings_liquid_glass_toggle").assertIsOff()

        compose.onNodeWithTag("settings_liquid_glass_row").performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { latestEnabled }
        compose.waitForIdle()
        compose.onNodeWithTag("settings_liquid_glass_toggle").assertIsOn()
        assertTrue(store.liquidGlassEnabledFlow.first())
    }

    @Test
    fun `onboarding recommendation on android 13 allows enabling and keeping classic appearance`() = runBlocking {
        val store = SettingsDataStore(context)
        var continued = false
        var latestEnabled = false

        compose.setContent {
            val enabled by store.liquidGlassEnabledFlow.collectAsState(initial = false)
            latestEnabled = enabled
            val state = LiquidGlassState(
                isEnabled = enabled,
                isFeatureSupported = true,
                renderTier = if (enabled) LiquidGlassRenderTier.FULL_REFRACTION_SHADER else LiquidGlassRenderTier.NONE,
                isDark = false,
            )
            GratiaTheme(themeOption = ThemeOption.LIGHT) {
                CompositionLocalProvider(LocalLiquidGlassState provides state) {
                    WelcomeScreen(
                        selectedTheme = ThemeOption.LIGHT,
                        settingsDataStore = store,
                        onContinue = { continued = true },
                    )
                }
            }
        }

        compose.waitUntil(timeoutMillis = 5_000L) {
            compose.onAllNodesWithText("Enable Liquid Glass").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()

        compose.onNodeWithTag("onboarding_liquid_glass_section").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("A softer, translucent interface with depth, blur and subtle light refraction.").assertIsDisplayed()

        // Enable Liquid Glass -> persists true
        compose.onNodeWithTag("onboarding_enable_liquid_glass").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { latestEnabled }
        compose.waitForIdle()
        assertTrue(store.liquidGlassEnabledFlow.first())

        // Choose Keep the current appearance -> persists false cleanly
        compose.onNodeWithTag("onboarding_keep_appearance").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { !latestEnabled }
        compose.waitForIdle()
        assertFalse(store.liquidGlassEnabledFlow.first())

        compose.onNodeWithText("Get Started").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { continued }
        assertTrue(continued)
    }

    @Test
    fun `chrome components, navigation bar, chips, and overlays render in light and dark when disabled or enabled`() {
        var isDark by mutableStateOf(true)
        var tier by mutableStateOf(LiquidGlassRenderTier.NONE)
        var selectedNav by mutableIntStateOf(0)
        var chipSelected by mutableStateOf(false)
        var playClicked = 0
        var backdropAllocatedWhenDisabled = false
        var backdropAllocatedWhenEnabled = false

        compose.setContent {
            val enabled = tier != LiquidGlassRenderTier.NONE
            val backdrop = rememberOptionalLayerBackdrop(enabled = enabled && tier != LiquidGlassRenderTier.ACCESSIBILITY_OPAQUE)
            if (enabled && tier != LiquidGlassRenderTier.ACCESSIBILITY_OPAQUE) {
                backdropAllocatedWhenEnabled = backdrop != null
            } else if (!enabled) {
                backdropAllocatedWhenDisabled = backdrop != null
            }
            val state = LiquidGlassState(
                isEnabled = enabled,
                isFeatureSupported = true,
                renderTier = tier,
                isDark = isDark,
                appBackdrop = backdrop,
            )
            GratiaTheme(themeOption = if (isDark) ThemeOption.DARK else ThemeOption.LIGHT) {
                CompositionLocalProvider(
                    LocalLiquidGlassState provides state,
                    LocalLiquidGlassBackdrop provides backdrop,
                ) {
                    Column(Modifier.optionalLayerBackdrop(backdrop)) {
                        CollectionDetailHeader(onBack = {})
                        CollectionDetailActions(onPlay = { playClicked++ }, onShuffle = {})
                        SimpChip(
                            isSelected = chipSelected,
                            text = "Playlists",
                            onClick = { chipSelected = !chipSelected },
                        )
                        CreditsCard(
                            credits = listOf(CreditPerson("Dolores O'Riordan", listOf("Vocals", "Lyrics"))),
                            onShowAllClick = {},
                        )
                        GratiaNavigationBar(
                            items = bottomNavItems,
                            selectedIndex = selectedNav,
                            onItemSelected = { selectedNav = bottomNavItems.indexOf(it) },
                        )
                        SongInfoDialog(
                            song = SongEntity(id = "s1", title = "Linger", artist = "The Cranberries"),
                            onDismiss = {},
                        )
                    }
                }
            }
        }

        // Disabled mode check (zero backdrop allocation)
        compose.waitForIdle()
        assertFalse(backdropAllocatedWhenDisabled)

        // Toggle cleanly through API 33 Shader (Dark), API 31 Frosted Blur (Light), and High-Contrast Opaque fallback
        listOf(
            true to LiquidGlassRenderTier.FULL_REFRACTION_SHADER,
            false to LiquidGlassRenderTier.FROSTED_BLUR_GPU,
            true to LiquidGlassRenderTier.ACCESSIBILITY_OPAQUE,
        ).forEach { (darkMode, nextTier) ->
            compose.runOnUiThread {
                isDark = darkMode
                tier = nextTier
            }
            compose.waitForIdle()
        }

        assertTrue(backdropAllocatedWhenEnabled)
        compose.onNodeWithContentDescription(Screen.Search.label).performClick()
        compose.waitForIdle()
        assertEquals(bottomNavItems.indexOf(Screen.Search), selectedNav)

        compose.onNodeWithText("Playlists").performClick()
        compose.waitForIdle()
        assertTrue(chipSelected)

        compose.onNodeWithText("Play").performClick()
        compose.waitForIdle()
        assertEquals(1, playClicked)
    }

    @Test
    fun `disabled overlay container color strips accidental translucency to stay opaque`() {
        var disabledFromTranslucent = Color.Unspecified
        var disabledFromSolid = Color.Unspecified
        var activeDarkColor = Color.Unspecified
        var activeLightColor = Color.Unspecified
        val base = Color(0xFF1C1C1E)

        compose.setContent {
            CompositionLocalProvider(LocalLiquidGlassState provides LiquidGlassState.Disabled) {
                disabledFromSolid = LiquidGlassOverlayContainerColor(base)
                disabledFromTranslucent = LiquidGlassOverlayContainerColor(base.copy(alpha = 0.72f))
            }
            CompositionLocalProvider(
                LocalLiquidGlassState provides LiquidGlassState(
                    isEnabled = true,
                    isFeatureSupported = true,
                    renderTier = LiquidGlassRenderTier.FULL_REFRACTION_SHADER,
                    isDark = true,
                )
            ) {
                activeDarkColor = LiquidGlassOverlayContainerColor(base)
            }
            CompositionLocalProvider(
                LocalLiquidGlassState provides LiquidGlassState(
                    isEnabled = true,
                    isFeatureSupported = true,
                    renderTier = LiquidGlassRenderTier.FULL_REFRACTION_SHADER,
                    isDark = false,
                )
            ) {
                activeLightColor = LiquidGlassOverlayContainerColor(Color.White)
            }
            Text("Overlay Color Check")
        }
        compose.waitForIdle()
        assertEquals(base, disabledFromSolid)
        assertEquals(base.copy(alpha = 1f), disabledFromTranslucent)
        assertTrue(activeDarkColor.alpha in 0.85f..0.95f)
        assertTrue(activeLightColor.alpha in 0.85f..0.95f)
    }

    @Test
    fun `compact queue header buttons use shared glass control and fire callbacks in both modes`() {
        var isFavorite by mutableStateOf(false)
        var moreClicks = 0
        var active by mutableStateOf(false)

        compose.setContent {
            val state = LiquidGlassState(
                isEnabled = active,
                isFeatureSupported = true,
                renderTier = if (active) LiquidGlassRenderTier.FULL_REFRACTION_SHADER else LiquidGlassRenderTier.NONE,
                isDark = true,
            )
            GratiaTheme(themeOption = ThemeOption.DARK) {
                CompositionLocalProvider(LocalLiquidGlassState provides state) {
                    CompactPlayerHeader(
                        coverArtPath = null,
                        title = "Creep",
                        artist = "Radiohead",
                        isFavorite = isFavorite,
                        onToggleFavorite = { isFavorite = !isFavorite },
                        onMoreClick = { moreClicks++ },
                    )
                }
            }
        }

        compose.waitForIdle()
        compose.onNodeWithContentDescription("Add to favorites").performClick()
        compose.waitForIdle()
        assertTrue(isFavorite)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.waitForIdle()
        assertEquals(1, moreClicks)

        compose.runOnUiThread { active = true }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Remove from favorites").performClick()
        compose.waitForIdle()
        assertFalse(isFavorite)
        compose.onNodeWithContentDescription("More options").performClick()
        compose.waitForIdle()
        assertEquals(2, moreClicks)
    }

    @Test
    fun `interactive navigation capsule supports horizontal drag selection without breaking taps`() {
        var selectedIndex by mutableIntStateOf(0)

        compose.setContent {
            val backdrop = rememberOptionalLayerBackdrop(enabled = true)
            val state = LiquidGlassState(
                isEnabled = true,
                isFeatureSupported = true,
                renderTier = LiquidGlassRenderTier.FULL_REFRACTION_SHADER,
                isDark = true,
                appBackdrop = backdrop,
            )
            GratiaTheme(themeOption = ThemeOption.DARK) {
                CompositionLocalProvider(
                    LocalLiquidGlassState provides state,
                    LocalLiquidGlassBackdrop provides backdrop,
                ) {
                    GratiaNavigationBar(
                        items = bottomNavItems,
                        selectedIndex = selectedIndex,
                        onItemSelected = { selectedIndex = bottomNavItems.indexOf(it) },
                    )
                }
            }
        }

        compose.waitForIdle()
        // Swipe horizontally across the Home pill toward Explore / Library
        compose.onNodeWithContentDescription(Screen.Home.label).performTouchInput {
            swipeRight(startX = centerX, endX = centerX + 360f, durationMillis = 180)
        }
        compose.waitUntil(timeoutMillis = 5_000L) { selectedIndex > 0 }
        assertTrue("Expected drag to advance tab beyond index 0, got $selectedIndex", selectedIndex > 0)

        // Direct tap still navigates immediately to Search
        compose.onNodeWithContentDescription(Screen.Search.label).performClick()
        compose.waitForIdle()
        assertEquals(bottomNavItems.indexOf(Screen.Search), selectedIndex)
    }

    @Test
    fun `glass navigation bar folds inline on scroll and expands back cleanly`() {
        var selectedIndex by mutableIntStateOf(0)
        val scrollConnection = com.gratia.music.ui.glass.GlassFloatingTabBarScrollConnection(
            initialIsInline = false,
            scrollThresholdPx = 40f,
        )

        compose.setContent {
            val backdrop = rememberOptionalLayerBackdrop(enabled = true)
            val state = LiquidGlassState(
                isEnabled = true,
                isFeatureSupported = true,
                renderTier = LiquidGlassRenderTier.FULL_REFRACTION_SHADER,
                isDark = true,
                appBackdrop = backdrop,
            )
            GratiaTheme(themeOption = ThemeOption.DARK) {
                CompositionLocalProvider(
                    LocalLiquidGlassState provides state,
                    LocalLiquidGlassBackdrop provides backdrop,
                ) {
                    GratiaNavigationBar(
                        items = bottomNavItems,
                        selectedIndex = selectedIndex,
                        onItemSelected = { selectedIndex = bottomNavItems.indexOf(it) },
                        scrollConnection = scrollConnection,
                    )
                }
            }
        }

        compose.waitForIdle()
        assertFalse(scrollConnection.isInline)
        compose.onNodeWithContentDescription(Screen.Browse.label).assertIsDisplayed()

        // Scrolling down folds bar inline (active tab + standalone Search remain accessible)
        scrollConnection.inline()
        compose.waitForIdle()
        assertTrue(scrollConnection.isInline)
        compose.onNodeWithContentDescription(Screen.Home.label).assertIsDisplayed()
        compose.onNodeWithContentDescription(Screen.Search.label).assertIsDisplayed()

        // Tapping inline Home button expands bar back out
        compose.onNodeWithContentDescription(Screen.Home.label).performClick()
        compose.waitForIdle()
        assertFalse(scrollConnection.isInline)
        compose.onNodeWithContentDescription(Screen.Library.label).assertIsDisplayed()
    }
}
