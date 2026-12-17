package com.gratia.music.ui

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.navigation.navigation
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.ThemeOption
import com.gratia.music.ui.components.GratiaNavigationBar
import com.gratia.music.ui.player.PlayerDock
import com.gratia.music.ui.player.PlayerExpansionController
import com.gratia.music.ui.theme.GratiaTheme
import kotlinx.coroutines.MainScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class GratiaNavigationAndStartupTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `navigation bar pill consumes gap taps without triggering underlying content or blocking tab clicks`() {
        var underlyingClicks = 0
        var aboveBarClicks = 0
        val selected = mutableListOf<Screen>()
        var currentIndex by mutableIntStateOf(0)

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                Box(modifier = Modifier.fillMaxSize()) {
                    // Underlying clickable spanning behind the navigation bar area
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(100.dp)
                            .testTag("underlying_target")
                            .clickable { underlyingClicks++ }
                    )
                    // Clickable clearly outside the navigation pill
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .height(120.dp)
                            .testTag("above_bar_target")
                            .clickable { aboveBarClicks++ }
                    )

                    GratiaNavigationBar(
                        items = listOf(Screen.Home, Screen.Browse, Screen.Library, Screen.Search),
                        selectedIndex = currentIndex,
                        onItemSelected = { screen ->
                            selected.add(screen)
                            currentIndex = listOf(Screen.Home, Screen.Browse, Screen.Library, Screen.Search).indexOf(screen)
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .testTag("nav_bar"),
                    )
                }
            }
        }
        compose.waitForIdle()

        // Tapping between the center-right items inside the pill (between Browse and Library / Search)
        val navBounds = compose.onNodeWithTag("nav_bar").fetchSemanticsNode().boundsInRoot
        val centerY = (navBounds.top + navBounds.bottom) / 2f
        val homeBounds = compose.onNodeWithContentDescription("Home").fetchSemanticsNode().boundsInRoot
        val exploreBounds = compose.onNodeWithContentDescription("Explore").fetchSemanticsNode().boundsInRoot
        val libraryBounds = compose.onNodeWithContentDescription("Library").fetchSemanticsNode().boundsInRoot
        val searchBounds = compose.onNodeWithContentDescription("Search").fetchSemanticsNode().boundsInRoot

        val gapPoints = listOf(
            Offset((homeBounds.right + exploreBounds.left) / 2f - navBounds.left, centerY - navBounds.top),
            Offset((exploreBounds.right + libraryBounds.left) / 2f - navBounds.left, centerY - navBounds.top),
            Offset((libraryBounds.right + searchBounds.left) / 2f - navBounds.left, centerY - navBounds.top),
        )

        gapPoints.forEach { pt ->
            compose.onNodeWithTag("nav_bar").performTouchInput { click(pt) }
            compose.waitForIdle()
        }

        assertEquals(
            "Taps in gaps between nav items must never leak to content behind the pill",
            0,
            underlyingClicks,
        )

        // Child tabs still work reliably
        compose.onNodeWithContentDescription("Explore").performClick()
        compose.onNodeWithContentDescription("Library").performClick()
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        assertEquals(listOf(Screen.Browse, Screen.Library, Screen.Search, Screen.Home), selected)
        assertEquals(0, underlyingClicks)

        // Content outside the pill still handles normal clicks
        compose.onNodeWithTag("above_bar_target").performClick()
        compose.waitForIdle()
        assertEquals(1, aboveBarClicks)
    }

    @Test
    fun `PlayerExpansionController syncTravel settles cold start expanded or collapsed without animation jump`() {
        var shownCollapsed = false
        val dockCollapsed = PlayerDock()
        val collapsedController = PlayerExpansionController(
            scope = MainScope(),
            dock = dockCollapsed,
            isShownState = { shownCollapsed },
            setShownState = { shownCollapsed = it },
        )
        collapsedController.syncTravel(1800f, startExpanded = false)
        assertEquals(1800f, collapsedController.offsetPx, 0.001f)
        assertEquals(0f, collapsedController.openFraction, 0.001f)
        assertFalse(collapsedController.isDragging)
        assertFalse(collapsedController.isClosing)

        var shownExpanded = false
        val dockExpanded = PlayerDock()
        val expandedController = PlayerExpansionController(
            scope = MainScope(),
            dock = dockExpanded,
            isShownState = { shownExpanded },
            setShownState = { shownExpanded = it },
        )
        dockExpanded.sheetOffset = { expandedController.offsetPx }
        expandedController.syncTravel(1800f, startExpanded = true)
        assertTrue(shownExpanded)
        assertEquals(0f, expandedController.offsetPx, 0.001f)
        assertEquals(1f, expandedController.openFraction, 0.001f)
        assertTrue(dockExpanded.openFraction() >= 0.999f)
    }

    @Test
    fun `tapping Home always returns Home from You Search Browse Library Artist Album and Listening History without stale nav indicator`() {
        var latestNavIndex = -99
        var latestRoute: String? = null

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                val navController = rememberNavController()
                val backStackEntry by navController.currentBackStackEntryAsState()
                val navIndex = remember(backStackEntry?.destination) {
                    resolveBottomTabIndex(backStackEntry?.destination)
                }
                latestNavIndex = navIndex
                latestRoute = backStackEntry?.destination?.route

                Box(modifier = Modifier.fillMaxSize()) {
                    NavHost(
                        navController = navController,
                        startDestination = Screen.Home.route,
                    ) {
                        composable(Screen.Home.route) {
                            Column {
                                Text("Screen: Home")
                                Button(onClick = { navController.navigate("you") }) { Text("Open You") }
                                Button(onClick = { navController.navigate("remote_artist/uc123") }) { Text("Open Artist") }
                                Button(onClick = { navController.navigate("remote_album/alb1") }) { Text("Open Album") }
                            }
                        }
                        composable(Screen.Browse.route) {
                            var browseCounter by rememberSaveable { mutableIntStateOf(0) }
                            Column {
                                Text("Screen: Browse count=$browseCounter")
                                Button(onClick = { browseCounter++ }) { Text("Inc Browse") }
                            }
                        }
                        navigation(startDestination = "library_main", route = Screen.Library.route) {
                            composable(
                                "library_main?tab={tab}",
                                arguments = listOf(navArgument("tab") { type = NavType.StringType; nullable = true }),
                            ) {
                                Text("Screen: Library")
                            }
                        }
                        navigation(startDestination = "search_main", route = Screen.Search.route) {
                            composable("search_main") {
                                var searchCounter by rememberSaveable { mutableIntStateOf(0) }
                                Column {
                                    Text("Screen: Search count=$searchCounter")
                                    Button(onClick = { searchCounter++ }) { Text("Inc Search") }
                                    Button(onClick = { navController.navigate("remote_artist/uc999") }) { Text("Search Open Artist") }
                                }
                            }
                        }
                        composable("you") {
                            Column {
                                Text("Screen: You")
                                Button(onClick = { navController.navigate("listeningHistory") }) { Text("Open History") }
                            }
                        }
                        composable("listeningHistory") { Text("Screen: History") }
                        composable("remote_artist/{id}") { Text("Screen: Artist") }
                        composable("remote_album/{id}") { Text("Screen: Album") }
                    }

                    GratiaNavigationBar(
                        items = bottomNavItems,
                        selectedIndex = navIndex,
                        onItemSelected = { screen -> navigateToRootTab(navController, screen) },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(Screen.Home.route, latestRoute)
        assertEquals(0, latestNavIndex)

        // Core repro: Home -> You -> Search -> Home
        compose.onNodeWithText("Open You").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: You").assertIsDisplayed()
        assertEquals(-1, latestNavIndex) // Nested route must not falsely claim Home selected

        compose.onNodeWithContentDescription("Search").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Search count=0").assertIsDisplayed()
        compose.onNodeWithText("Inc Search").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Search count=1").assertIsDisplayed()
        assertEquals(3, latestNavIndex)

        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Home").assertIsDisplayed()
        assertEquals(0, latestNavIndex)

        // Saved Search tab state remains intact when returning to Search directly, then back Home
        compose.onNodeWithContentDescription("Search").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Search count=1").assertIsDisplayed()
        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Home").assertIsDisplayed()

        // You -> Browse -> Home & Browse -> Home scroll/state restoration
        compose.onNodeWithText("Open You").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Explore").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Inc Browse").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Home").assertIsDisplayed()

        // You -> Library -> Home
        compose.onNodeWithText("Open You").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Library").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Library").assertIsDisplayed()
        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Home").assertIsDisplayed()

        // Direct You -> Home, History -> Home, Artist -> Home, Album -> Home
        compose.onNodeWithText("Open You").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Open History").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: History").assertIsDisplayed()
        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Home").assertIsDisplayed()

        compose.onNodeWithText("Open Artist").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Artist").assertIsDisplayed()
        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Home").assertIsDisplayed()

        compose.onNodeWithText("Open Album").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Album").assertIsDisplayed()
        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Home").assertIsDisplayed()

        // Rapid repeated tab switching always settles on target screen without stale restoration
        compose.onNodeWithContentDescription("Explore").performClick()
        compose.onNodeWithContentDescription("Library").performClick()
        compose.onNodeWithContentDescription("Search").performClick()
        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Screen: Home").assertIsDisplayed()
        assertEquals(0, latestNavIndex)
    }

    @Test
    fun `retained root tabs switch instantly with preserved state and pop nested You and Artist back to Home`() {
        var latestNavIndex = -99
        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                val navController = rememberNavController()
                val backStackEntry by navController.currentBackStackEntryAsState()
                val currentDest = backStackEntry?.destination
                var activeTabIndex by rememberSaveable { mutableIntStateOf(0) }
                var visitedMask by rememberSaveable { mutableIntStateOf(1 shl 0) }
                val isOnRoot = currentDest?.route == ROOT_TABS_ROUTE
                val navIndex = if (isOnRoot) activeTabIndex else resolveBottomTabIndex(currentDest)
                latestNavIndex = navIndex

                Box(modifier = Modifier.fillMaxSize()) {
                    NavHost(
                        navController = navController,
                        startDestination = ROOT_TABS_ROUTE,
                    ) {
                        composable(ROOT_TABS_ROUTE) {
                            val isOnRootTabs = currentDest?.route == ROOT_TABS_ROUTE
                            Box(modifier = Modifier.fillMaxSize()) {
                                if ((visitedMask and (1 shl 0)) != 0) {
                                    RetainedTabSlot(
                                        isVisible = activeTabIndex == 0,
                                        isActive = activeTabIndex == 0 && isOnRootTabs,
                                    ) {
                                        Column {
                                            var homeCounter by rememberSaveable { mutableIntStateOf(0) }
                                            Text("Retained: Home count=$homeCounter")
                                            Button(onClick = { homeCounter++ }) { Text("Inc Retained Home") }
                                            Button(onClick = { navController.navigate("you") }) { Text("Retained Open You") }
                                        }
                                    }
                                }
                                if ((visitedMask and (1 shl 1)) != 0) {
                                    RetainedTabSlot(
                                        isVisible = activeTabIndex == 1,
                                        isActive = activeTabIndex == 1 && isOnRootTabs,
                                    ) {
                                        Text("Retained: Explore")
                                    }
                                }
                                if ((visitedMask and (1 shl 2)) != 0) {
                                    RetainedTabSlot(
                                        isVisible = activeTabIndex == 2,
                                        isActive = activeTabIndex == 2 && isOnRootTabs,
                                    ) {
                                        Text("Retained: Library")
                                    }
                                }
                                if ((visitedMask and (1 shl 3)) != 0) {
                                    RetainedTabSlot(
                                        isVisible = activeTabIndex == 3,
                                        isActive = activeTabIndex == 3 && isOnRootTabs,
                                    ) {
                                        Column {
                                            var searchCounter by rememberSaveable { mutableIntStateOf(0) }
                                            Text("Retained: Search count=$searchCounter")
                                            Button(onClick = { searchCounter++ }) { Text("Inc Retained Search") }
                                        }
                                    }
                                }
                            }
                        }
                        composable("you") { Text("Screen: You") }
                    }

                    GratiaNavigationBar(
                        items = bottomNavItems,
                        selectedIndex = navIndex,
                        onItemSelected = { screen ->
                            handleRootTabSelection(
                                navController = navController,
                                screen = screen,
                                onSelectTabIndex = { idx ->
                                    visitedMask = visitedMask or (1 shl idx)
                                    activeTabIndex = idx
                                },
                            )
                        },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(0, latestNavIndex)
        compose.onNodeWithText("Inc Retained Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Retained: Home count=1").assertIsDisplayed()

        // Switch across Explore -> Library -> Search -> Home without losing state
        compose.onNodeWithContentDescription("Explore").performClick()
        compose.waitForIdle()
        assertEquals(1, latestNavIndex)
        compose.onNodeWithText("Retained: Explore").assertIsDisplayed()

        compose.onNodeWithContentDescription("Library").performClick()
        compose.waitForIdle()
        assertEquals(2, latestNavIndex)
        compose.onNodeWithText("Retained: Library").assertIsDisplayed()

        compose.onNodeWithContentDescription("Search").performClick()
        compose.waitForIdle()
        assertEquals(3, latestNavIndex)
        compose.onNodeWithText("Inc Retained Search").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Retained: Search count=1").assertIsDisplayed()

        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        assertEquals(0, latestNavIndex)
        compose.onNodeWithText("Retained: Home count=1").assertIsDisplayed()

        // Home -> You (-1 indicator) -> Search -> Home
        compose.onNodeWithText("Retained Open You").performClick()
        compose.waitForIdle()
        assertEquals(-1, latestNavIndex)
        compose.onNodeWithText("Screen: You").assertIsDisplayed()

        compose.onNodeWithContentDescription("Search").performClick()
        compose.waitForIdle()
        assertEquals(3, latestNavIndex)
        compose.onNodeWithText("Retained: Search count=1").assertIsDisplayed()

        compose.onNodeWithContentDescription("Home").performClick()
        compose.waitForIdle()
        assertEquals(0, latestNavIndex)
        compose.onNodeWithText("Retained: Home count=1").assertIsDisplayed()
    }
}
