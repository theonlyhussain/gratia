package com.gratia.music

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.media.AudioDeviceInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.PlayerTheme
import com.gratia.music.data.SettingsDataStore
import com.gratia.music.data.ThemeOption
import com.gratia.music.player.AudioHardwareDescriptor
import com.gratia.music.player.AudioOutputPolicy
import com.gratia.music.player.AudioRoute
import com.gratia.music.player.MediaOutputManager
import com.gratia.music.player.transition.PlaybackEnginePolicy
import com.gratia.music.ui.components.AppleLargeTitleHeader
import com.gratia.music.ui.components.CollectionHeaderButton
import com.gratia.music.ui.components.CreditPerson
import com.gratia.music.ui.components.CreditsCard
import com.gratia.music.ui.components.CreditsSheet
import com.gratia.music.ui.components.SimpSongSelectionState
import com.gratia.music.ui.components.SimpSongSelectionTopAppBar
import com.gratia.music.ui.components.rememberGroupedCredits
import com.gratia.music.ui.glass.GlassPreset
import com.gratia.music.ui.glass.LiquidGlassRenderTier
import com.gratia.music.ui.glass.LiquidGlassState
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.glassHighlightFor
import com.gratia.music.ui.onboarding.PermissionCard
import com.gratia.music.ui.onboarding.PermissionItem
import com.gratia.music.ui.onboarding.PermissionStatus
import com.gratia.music.ui.onboarding.WelcomeScreen
import com.gratia.music.ui.onboarding.resolveWelcomeThemeOptionColors
import com.gratia.music.ui.player.MediaOutputBottomSheet
import com.gratia.music.ui.player.MediaOutputSheetContent
import com.gratia.music.ui.player.MiniPlayerPull
import com.gratia.music.ui.player.expandedHeaderCollapseGesture
import com.gratia.music.ui.player.glassNowPlayingGestures
import com.gratia.music.ui.player.paletteOf
import com.gratia.music.ui.screens.SettingsPlaybackScreen
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.darkGratiaColors
import com.gratia.music.ui.theme.lightGratiaColors
import com.kyant.backdrop.highlight.HighlightStyle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class Gratia240FixesTest {

    @get:Rule
    val compose = createComposeRule()

    private fun lightGlassState() = LiquidGlassState(
        isEnabled = true,
        isFeatureSupported = true,
        renderTier = LiquidGlassRenderTier.FULL_REFRACTION_SHADER,
        isDark = false,
        isOled = false,
        reduceMotion = true,
    )

    private fun darkGlassState() = LiquidGlassState(
        isEnabled = true,
        isFeatureSupported = true,
        renderTier = LiquidGlassRenderTier.FULL_REFRACTION_SHADER,
        isDark = true,
        isOled = false,
        reduceMotion = true,
    )

    @Test
    fun `light liquid glass presets apply visible hairline outline and dark highlight style`() {
        val lightState = lightGlassState()
        val darkState = darkGlassState()

        listOf(
            GlassPreset.NAVIGATION_BAR,
            GlassPreset.MINI_PLAYER,
            GlassPreset.HEADER_CONTROL,
            GlassPreset.PANEL_CARD,
        ).forEach { preset ->
            val lightSpec = lightState.specFor(preset)
            assertTrue("Expected positive hairlineWidth in light mode for $preset", lightSpec.hairlineWidth > 0.dp)
            assertTrue("Expected visible hairline alpha in light mode for $preset", lightSpec.hairlineColor.alpha > 0.05f)
            assertTrue("Expected dark specular highlight for light $preset", lightSpec.useDarkSpecularHighlight)

            val hlStyle = glassHighlightFor(lightSpec).style
            assertTrue("Light glass highlight should be HighlightStyle.Default", hlStyle is HighlightStyle.Default)
            assertEquals(BlendMode.SrcOver, (hlStyle as HighlightStyle.Default).blendMode)

            val darkSpec = darkState.specFor(preset)
            assertFalse("Dark mode should not enable useDarkSpecularHighlight for $preset", darkSpec.useDarkSpecularHighlight)
            assertTrue("Light mode hairline should be crisper than dark mode for $preset", lightSpec.hairlineWidth > darkSpec.hairlineWidth)
            assertTrue("Light mode hairline alpha should be higher than dark mode for $preset", lightSpec.hairlineColor.alpha > darkSpec.hairlineColor.alpha)
        }
    }

    @Test
    fun `glass mini-player gestures capture vertical expand swipe without breaking horizontal or tap controls`() {
        val dragDeltas = mutableListOf<Float>()
        var releasedVelocity: Float? = null
        var nextClicks = 0
        var buttonClicks = 0

        val pull = object : MiniPlayerPull {
            override fun drag(delta: Float) {
                dragDeltas += delta
            }

            override fun release(velocity: Float) {
                releasedVelocity = velocity
            }

            override fun cancel() = Unit
        }

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                CompositionLocalProvider(LocalLiquidGlassState provides darkGlassState()) {
                    Box(
                        modifier = Modifier
                            .size(width = 320.dp, height = 64.dp)
                            .testTag("mini_bar")
                            .glassNowPlayingGestures(
                                pull = pull,
                                reduceMotion = true,
                                onPullStartPrefetch = {},
                                onNext = { nextClicks++ },
                                onPrevious = {},
                            )
                    ) {
                        Button(
                            onClick = { buttonClicks++ },
                            modifier = Modifier.testTag("play_btn"),
                        ) {
                            Text("Play")
                        }
                    }
                }
            }
        }

        // Direct tap on control still fires without triggering pull
        compose.onNodeWithTag("play_btn").performClick()
        assertEquals(1, buttonClicks)
        assertTrue(dragDeltas.isEmpty())

        // Upward swipe starting on mini-player surface drives pull deltas & release
        compose.onNodeWithTag("mini_bar").performTouchInput {
            swipeUp(startY = bottom - 8f, endY = top + 4f, durationMillis = 120L)
        }
        assertTrue("Upward swipe should drive negative vertical pull deltas", dragDeltas.any { it < 0f })
        assertNotNull("Upward swipe should release with fling velocity", releasedVelocity)

        // Horizontal swipe triggers track switch rather than collapsing queue
        compose.onNodeWithTag("mini_bar").performTouchInput {
            swipeLeft(startX = right - 20f, endX = left + 20f, durationMillis = 120L)
        }
        assertEquals(1, nextClicks)
    }

    @Test
    fun `expanded player collapse gesture captures downward swipe over glass surfaces`() {
        var collapseStarts = 0
        val collapseDeltas = mutableListOf<Float>()
        var collapseEndVelocity: Float? = null

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                CompositionLocalProvider(LocalLiquidGlassState provides darkGlassState()) {
                    Box(
                        modifier = Modifier
                            .size(width = 360.dp, height = 560.dp)
                            .testTag("expanded_surface")
                            .expandedHeaderCollapseGesture(
                                enabled = true,
                                currentOffsetPx = { 0f },
                                onStart = { collapseStarts++ },
                                onDelta = { collapseDeltas += it },
                                onEnd = { collapseEndVelocity = it },
                                onCancel = {},
                            )
                    ) {
                        Text("Hero artwork area")
                    }
                }
            }
        }

        compose.onNodeWithTag("expanded_surface").performTouchInput {
            swipeDown(startY = 80f, endY = 420f, durationMillis = 120L)
        }
        assertEquals(1, collapseStarts)
        assertTrue("Downward collapse swipe should emit positive vertical deltas", collapseDeltas.any { it > 0f })
        assertNotNull(collapseEndVelocity)
    }

    @Test
    fun `PlayerTheme parses persisted values cleanly and legacy mesh palette handles solid black and monochrome`() {
        assertEquals(PlayerTheme.SIMPLE, PlayerTheme.fromValue("simple"))
        assertEquals(PlayerTheme.DEFAULT, PlayerTheme.fromValue("default"))
        assertEquals(PlayerTheme.LEGACY, PlayerTheme.fromValue("legacy"))
        assertEquals(PlayerTheme.SIMPLE, PlayerTheme.fromValue("unknown"))

        val blackBmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.BLACK)
        }
        val blackPalette = paletteOf(blackBmp)
        assertEquals(4, blackPalette.size)
        assertTrue(blackPalette.all { it.alpha >= 0.99f })

        val monoBmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.rgb(120, 120, 120))
        }
        val monoPalette = paletteOf(monoBmp)
        assertEquals(4, monoPalette.size)
        assertTrue(monoPalette.all { it.alpha >= 0.99f })
    }

    @Test
    fun `PlaybackEnginePolicy keeps retained back-buffer and avoids offload or unrequested float stalls`() {
        assertEquals(15_000, PlaybackEnginePolicy.BACK_BUFFER_DURATION_MS)
        assertTrue(PlaybackEnginePolicy.RETAIN_BACK_BUFFER_FROM_KEYFRAME)
        assertTrue(PlaybackEnginePolicy.BUFFER_FOR_PLAYBACK_MS <= 500)
        assertFalse(PlaybackEnginePolicy.isHardwareOffloadEnabled())
        assertEquals(
            AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
            PlaybackEnginePolicy.audioOffloadMode(),
        )
        assertFalse(
            PlaybackEnginePolicy.resolveFloatOutputEnabled(
                requestedMode = AudioOutputPolicy.OutputPcmMode.PCM_16,
                preferredDevice = null,
            )
        )
    }

    @Test
    fun `Library selection state and toolbar support Select All toggle and Glass OFF vs Light ON`() {
        val selectionState = SimpSongSelectionState()
        selectionState.start("song_1")
        assertTrue(selectionState.isActive)
        assertEquals(1, selectionState.count)

        val visibleIds = listOf("song_1", "song_2", "song_3")
        selectionState.toggleSelectAll(visibleIds)
        assertEquals(3, selectionState.count)

        // Tapping Select All again clears all selected items while keeping selection mode controllable
        selectionState.toggleSelectAll(visibleIds)
        assertEquals(0, selectionState.count)

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.LIGHT) {
                CompositionLocalProvider(LocalLiquidGlassState provides lightGlassState()) {
                    SimpSongSelectionTopAppBar(
                        state = selectionState,
                        onSelectAll = { selectionState.toggleSelectAll(visibleIds) },
                        onOpenActions = {},
                    )
                }
            }
        }
        compose.onNodeWithText("0 songs selected").assertIsDisplayed()
        compose.onNodeWithContentDescription("Select all").performClick()
        compose.onNodeWithText("3 songs selected").assertIsDisplayed()
        compose.onNodeWithContentDescription("Exit selection").performClick()
        assertFalse(selectionState.isActive)
    }

    @Test
    fun `CollectionHeaderButton and AppleLargeTitleHeader top-bar action display cleanly in Light theme`() {
        var backClicks = 0
        var clearClicks = 0
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.LIGHT) {
                CompositionLocalProvider(LocalLiquidGlassState provides lightGlassState()) {
                    androidx.compose.foundation.layout.Column {
                        CollectionHeaderButton(
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            onClick = { backClicks++ },
                        )
                        AppleLargeTitleHeader(
                            title = "Listening History",
                            onBack = null,
                            action = {
                                com.gratia.music.ui.glass.LiquidGlassPillButton(
                                    text = "Clear",
                                    onClick = { clearClicks++ },
                                )
                            },
                        )
                    }
                }
            }
        }

        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, backClicks)
        compose.onNodeWithText("Listening History").assertIsDisplayed()
        compose.onNodeWithText("Clear").performClick()
        assertEquals(1, clearClicks)
    }

    @Test
    fun `SettingsPlaybackScreen renders Crossfade AutoPlay Quality and Sources in Glass mode`() {
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.LIGHT) {
                CompositionLocalProvider(LocalLiquidGlassState provides lightGlassState()) {
                    SettingsPlaybackScreen(onNavigateBack = {})
                }
            }
        }
        compose.onNodeWithText("Crossfade Duration").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("AutoPlay"))
        compose.onNodeWithText("AutoPlay").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("On Wi-Fi"))
        compose.onNodeWithText("On Wi-Fi").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("On Mobile Data"))
        compose.onNodeWithText("On Mobile Data").assertIsDisplayed()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("JioSaavn better renditions"))
        compose.onNodeWithText("JioSaavn better renditions").assertIsDisplayed()
    }

    @Test
    fun `MediaOutputBottomSheet separates Cast routes from Android hardware outputs`() {
        val hwClassification = MediaOutputManager.classifyHardwareRoutes(
            descriptors = listOf(
                AudioHardwareDescriptor(deviceId = 1, name = "Phone", deviceType = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
                AudioHardwareDescriptor(deviceId = 2, name = "WH-1000XM5", deviceType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, address = "AA:BB:CC"),
                AudioHardwareDescriptor(deviceId = 3, name = "WH-1000XM5", deviceType = AudioDeviceInfo.TYPE_BLUETOOTH_SCO, address = "AA:BB:CC"),
            ),
            preferredDeviceId = null,
            activeCastRouteId = null,
            bluetoothNamesAllowed = true,
        )
        assertEquals(2, hwClassification.routes.size)

        var selectedCastId: String? = null
        var switcherOpened = false
        val routes = listOf(
            AudioRoute(
                id = "phone_speaker",
                name = "This phone",
                type = AudioRoute.RouteType.PHONE,
                isSelected = true,
                deviceId = 1,
            ),
            AudioRoute(
                id = "bt_1",
                name = "WH-1000XM5",
                type = AudioRoute.RouteType.BLUETOOTH,
                isSelected = false,
                deviceId = 2,
            ),
            AudioRoute(
                id = "cast_1",
                name = "Living Room Speaker",
                type = AudioRoute.RouteType.CAST,
                isSelected = false,
                mediaRoute = null,
            ),
        )

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                CompositionLocalProvider(LocalLiquidGlassState provides darkGlassState()) {
                    MediaOutputSheetContent(
                        routes = routes,
                        onRouteSelected = { selectedCastId = it.id },
                        onDismiss = {},
                        onOpenSystemSwitcher = { switcherOpened = true },
                    )
                }
            }
        }

        compose.onNodeWithText("CAST & SWITCH").assertIsDisplayed()
        compose.onNodeWithText("CONNECTED HARDWARE (ANDROID SYSTEM)").assertIsDisplayed()
        compose.onNodeWithTag("route_item_bt_1").performScrollTo().assertHasClickAction().performClick()
        assertTrue(switcherOpened)
        assertEquals(null, selectedCastId)

        compose.onNodeWithTag("route_item_cast_1").performScrollTo().assertHasClickAction().performClick()
        assertEquals("cast_1", selectedCastId)
    }

    @Test
    fun `CreditsCard and CreditsSheet preserve multi-roles and contributor pictureUrls without synthesis`() {
        val people = listOf(
            CreditPerson("Dolores O'Riordan", listOf("Vocals", "Songwriter"), "https://example.com/dolores.jpg"),
            CreditPerson("Noel Hogan", listOf("Guitar", "Composer"), "https://example.com/noel.jpg"),
            CreditPerson("Stephen Street", listOf("Producer")),
            CreditPerson("Mike Hogan", listOf("Bass")),
            CreditPerson("Fergal Lawler", listOf("Drums")),
            CreditPerson("Howie Weinberg", listOf("Mastering Engineer")),
        )

        var groupedNames: List<String> = emptyList()
        var preservedPic: String? = null
        var showAllClicks = 0

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                var showSheet by remember { mutableStateOf(false) }
                val grouped = rememberGroupedCredits(people)
                groupedNames = grouped.first { it.first == "Vocals" }.second.map { it.name }
                preservedPic = grouped.first { it.first == "Vocals" }.second.first().pictureUrl
                androidx.compose.foundation.layout.Column {
                    CreditsCard(
                        credits = people,
                        onShowAllClick = {
                            showAllClicks++
                            showSheet = true
                        },
                    )
                    if (showSheet) {
                        CreditsSheet(
                            credits = people,
                            sources = listOf("Credits.fm"),
                            onDismiss = { showSheet = false },
                        )
                    }
                }
            }
        }

        assertEquals(listOf("Dolores O'Riordan"), groupedNames)
        assertEquals("https://example.com/dolores.jpg", preservedPic)
        compose.onNodeWithText("Show all").performClick()
        assertEquals(1, showAllClicks)
        compose.onNodeWithTag("credits_sheet_list")
            .performScrollToNode(hasText("Source: Credits.fm (CC-BY-4.0)"))
        compose.onNodeWithText("Source: Credits.fm (CC-BY-4.0)").assertExists()
    }

    @Test
    fun `PermissionCard renders cleanly inside active Liquid Glass mode`() {
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.LIGHT) {
                CompositionLocalProvider(LocalLiquidGlassState provides lightGlassState()) {
                    PermissionCard(
                        item = PermissionItem(
                            permission = android.Manifest.permission.READ_MEDIA_AUDIO,
                            title = "Music Library",
                            description = "Read music stored on your device.",
                            icon = Icons.Default.LibraryMusic,
                            status = PermissionStatus.PENDING,
                        )
                    )
                }
            }
        }
        compose.onNodeWithText("Music Library").assertIsDisplayed()
        compose.onNodeWithText("Read music stored on your device.").assertIsDisplayed()
    }

    @Test
    fun `WelcomeScreen removes background gradient and keeps appearance buttons non-red in Light Dark and Glass modes`() {
        // Verify pure style helper never paints the selected button container accent red.
        listOf(darkGratiaColors, lightGratiaColors).forEach { palette ->
            val selectedColors = resolveWelcomeThemeOptionColors(selected = true, colors = palette)
            val unselectedColors = resolveWelcomeThemeOptionColors(selected = false, colors = palette)
            assertEquals(palette.surfaceHover, selectedColors.containerColor)
            assertEquals(palette.surface, unselectedColors.containerColor)
            assertTrue(selectedColors.containerColor != palette.accent)
            assertEquals(palette.accent, selectedColors.borderColor)
            assertEquals(palette.accent, selectedColors.iconTint)
            assertEquals(palette.accent, selectedColors.indicatorDot)
            assertEquals(Color.Transparent, unselectedColors.indicatorDot)
        }

        val context = ApplicationProvider.getApplicationContext<Application>()
        val settingsDataStore = SettingsDataStore(context)
        runBlocking {
            settingsDataStore.setThemeOption(ThemeOption.DARK)
            settingsDataStore.setLiquidGlassEnabled(true)
        }

        var latestTheme = ThemeOption.DARK
        var latestGlass = true

        compose.setContent {
            val chosenTheme by settingsDataStore.themeOptionFlow.collectAsState(initial = ThemeOption.DARK)
            val glassOn by settingsDataStore.liquidGlassEnabledFlow.collectAsState(initial = true)
            latestTheme = chosenTheme
            latestGlass = glassOn
            val glassState = if (glassOn) {
                if (chosenTheme == ThemeOption.LIGHT) lightGlassState() else darkGlassState()
            } else {
                LiquidGlassState(isEnabled = false)
            }
            GratiaTheme(themeOption = chosenTheme) {
                CompositionLocalProvider(LocalLiquidGlassState provides glassState) {
                    WelcomeScreen(
                        selectedTheme = chosenTheme,
                        settingsDataStore = settingsDataStore,
                        onContinue = {},
                        showLiquidGlassOption = true,
                    )
                }
            }
        }

        // Advance staggered Welcome animations so all theme cards appear.
        compose.mainClock.advanceTimeBy(1_200L)
        compose.waitForIdle()

        fun renderRootToBitmap(): Bitmap {
            val rootView = (compose.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
            assertTrue("Expected laid-out root view", rootView.width > 0 && rootView.height > 0)
            return Bitmap.createBitmap(rootView.width, rootView.height, Bitmap.Config.ARGB_8888).also { bmp ->
                rootView.draw(AndroidCanvas(bmp))
            }
        }

        // In Dark Glass ON mode, verify background layer + theme cards render and switch cleanly.
        compose.onNodeWithTag("onboarding_bg_layer").assertExists()
        compose.onNodeWithTag("onboarding_theme_dark").assertIsDisplayed()
        compose.onNodeWithTag("onboarding_theme_light").assertIsDisplayed()
        compose.onNodeWithTag("onboarding_theme_system").assertIsDisplayed()

        // Switch to Light theme while Glass ON (live theme + DataStore persistence check), then switch to Glass OFF
        // so Compose draws purely without hardware RenderNode layers, allowing pixel inspection of background & card fill.
        compose.onNodeWithTag("onboarding_theme_light").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { latestTheme == ThemeOption.LIGHT }
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        assertEquals(ThemeOption.LIGHT, runBlocking { settingsDataStore.themeOptionFlow.first() })

        compose.onNodeWithTag("onboarding_keep_appearance").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { !latestGlass }
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        assertFalse(runBlocking { settingsDataStore.liquidGlassEnabledFlow.first() })

        val lightBmp = renderRootToBitmap()
        val lightTopLeft = lightBmp.getPixel(2, 2)
        val lightBottomRight = lightBmp.getPixel(lightBmp.width - 3, lightBmp.height - 3)
        assertEquals(
            "Onboarding background should be uniform in Light Glass OFF",
            lightTopLeft,
            lightBottomRight,
        )
        assertTrue(
            "Light background should remain light (rgb=${android.graphics.Color.red(lightTopLeft)},${android.graphics.Color.green(lightTopLeft)},${android.graphics.Color.blue(lightTopLeft)})",
            android.graphics.Color.red(lightTopLeft) > 220 &&
                android.graphics.Color.green(lightTopLeft) > 220 &&
                android.graphics.Color.blue(lightTopLeft) > 220,
        )

        val lightBounds = compose.onNodeWithTag("onboarding_theme_light").fetchSemanticsNode().boundsInRoot
        val cardSampleX = (lightBounds.left.toInt() + 10).coerceIn(0, lightBmp.width - 1)
        val cardSampleY = (lightBounds.top.toInt() + 10).coerceIn(0, lightBmp.height - 1)
        val lightCardPixel = lightBmp.getPixel(cardSampleX, cardSampleY)
        val lr = android.graphics.Color.red(lightCardPixel)
        val lg = android.graphics.Color.green(lightCardPixel)
        val lb = android.graphics.Color.blue(lightCardPixel)
        assertFalse(
            "Selected Light button with Glass OFF must not turn solid red (rgb=$lr,$lg,$lb)",
            lr > 180 && lg < 80 && lb < 80,
        )

        // Switch back to Dark Glass OFF and verify uniform dark background & non-red selected Dark button.
        compose.onNodeWithTag("onboarding_theme_dark").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { latestTheme == ThemeOption.DARK }
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        assertEquals(ThemeOption.DARK, runBlocking { settingsDataStore.themeOptionFlow.first() })

        val darkSolidBmp = renderRootToBitmap()
        val darkTopLeft = darkSolidBmp.getPixel(2, 2)
        val darkBottomRight = darkSolidBmp.getPixel(darkSolidBmp.width - 3, darkSolidBmp.height - 3)
        assertEquals(
            "Onboarding background should be uniform without gradient in Dark mode",
            darkTopLeft,
            darkBottomRight,
        )
        assertTrue(
            "Dark background should remain dark (rgb=${android.graphics.Color.red(darkTopLeft)},${android.graphics.Color.green(darkTopLeft)},${android.graphics.Color.blue(darkTopLeft)})",
            android.graphics.Color.red(darkTopLeft) < 35 &&
                android.graphics.Color.green(darkTopLeft) < 35 &&
                android.graphics.Color.blue(darkTopLeft) < 35,
        )
        val darkBounds = compose.onNodeWithTag("onboarding_theme_dark").fetchSemanticsNode().boundsInRoot
        val darkSampleX = (darkBounds.left.toInt() + 10).coerceIn(0, darkSolidBmp.width - 1)
        val darkSampleY = (darkBounds.top.toInt() + 10).coerceIn(0, darkSolidBmp.height - 1)
        val darkCardPixel = darkSolidBmp.getPixel(darkSampleX, darkSampleY)
        val dr = android.graphics.Color.red(darkCardPixel)
        val dg = android.graphics.Color.green(darkCardPixel)
        val db = android.graphics.Color.blue(darkCardPixel)
        assertFalse(
            "Selected Dark button with Glass OFF must not turn solid red (rgb=$dr,$dg,$db)",
            dr > 160 && dg < 60 && db < 60,
        )

        // Switch to System theme + re-enable Glass and verify persistence.
        compose.onNodeWithTag("onboarding_enable_liquid_glass").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { latestGlass }
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        assertTrue(runBlocking { settingsDataStore.liquidGlassEnabledFlow.first() })

        compose.onNodeWithTag("onboarding_theme_system").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000L) { latestTheme == ThemeOption.SYSTEM }
        compose.mainClock.advanceTimeBy(600L)
        compose.waitForIdle()
        assertEquals(ThemeOption.SYSTEM, runBlocking { settingsDataStore.themeOptionFlow.first() })
    }
}
