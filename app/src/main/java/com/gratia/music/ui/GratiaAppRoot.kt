package com.gratia.music.ui

import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.scale
import androidx.compose.animation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.clickable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navigation
import androidx.navigation.navArgument
import com.gratia.music.player.PlayerViewModel
import com.gratia.music.ui.player.ExpandedPlayer
import com.gratia.music.ui.player.LocalPlayerDock
import com.gratia.music.ui.player.MiniPlayer
import com.gratia.music.ui.player.PlayerContentMode
import com.gratia.music.ui.player.PlayerDock
import com.gratia.music.ui.player.PlayerExpansionController

import com.gratia.music.ui.screens.*
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.Inter
import com.gratia.music.ui.glass.LiquidGlassCapability
import com.gratia.music.ui.glass.LiquidGlassRenderTier
import com.gratia.music.ui.glass.LiquidGlassState
import com.gratia.music.ui.glass.LocalLiquidGlassBackdrop
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.optionalLayerBackdrop
import com.gratia.music.ui.glass.rememberLiquidGlassEnvironment
import com.gratia.music.ui.glass.rememberOptionalLayerBackdrop

sealed class Screen(val route: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    data object Home : Screen("home", "Home", Icons.Outlined.Home, Icons.Filled.Home)
    data object Browse : Screen("browse", "Explore", Icons.Outlined.Explore, Icons.Filled.Explore)
    data object Library : Screen("library", "Library", Icons.Outlined.LibraryMusic, Icons.Filled.LibraryMusic)
    data object Search : Screen("search", "Search", Icons.Outlined.Search, Icons.Filled.Search)
}

val bottomNavItems = listOf(Screen.Home, Screen.Browse, Screen.Library, Screen.Search)

val LocalBottomPadding = compositionLocalOf { 0.dp }

internal const val ROOT_TABS_ROUTE = "root_tabs"

/** True when the enclosing root tab slot is currently visible and unobstructed (no player/child overlay). */
val LocalIsTabActive = compositionLocalOf { true }

/** Cached effective network permission for artwork requests to avoid per-item StateFlow collectors. */
val LocalIsRemoteNetworkAllowed = compositionLocalOf<Boolean?> { null }

/** Tracks which tab slot is selected inside [ROOT_TABS_ROUTE]. */
internal fun handleRootTabSelection(
    navController: NavHostController,
    screen: Screen,
    onSelectTabIndex: (Int) -> Unit,
) {
    val targetIdx = bottomNavItems.indexOf(screen).coerceAtLeast(0)
    onSelectTabIndex(targetIdx)
    val routeNow = navController.currentDestination?.route
    if (routeNow != ROOT_TABS_ROUTE) {
        val poppedToRoot = navController.popBackStack(ROOT_TABS_ROUTE, inclusive = false)
        if (!poppedToRoot) {
            val startDestId = navController.graph.findStartDestination().id
            navController.navigate(ROOT_TABS_ROUTE) {
                popUpTo(startDestId) {
                    inclusive = false
                    saveState = false
                }
                launchSingleTop = true
                restoreState = false
            }
        }
    }
}

/**
 * Which bottom-bar tab a back-stack entry belongs to, or -1 for anything
 * deeper (a playlist, an album, the profile hub, a Settings page).
 *
 * Tab switches and pushes are different moves: tabs are siblings on one
 * level, so they cross-slide sideways; everything else is a push onto the
 * stack. The nav host has to tell them apart to animate them as what they are.
 */
private fun NavBackStackEntry.topLevelTabIndex(): Int =
    resolveBottomTabIndex(destination)

internal fun resolveBottomTabIndex(destination: NavDestination?): Int =
    bottomNavItems.indexOfFirst { tab ->
        destination?.hierarchy?.any { it.route == tab.route } == true
    }

private fun isOnTabRoot(
    destination: NavDestination?,
    entry: NavBackStackEntry?,
    tab: Screen,
): Boolean {
    val expectedRootRoute = when (tab) {
        Screen.Home -> Screen.Home.route
        Screen.Browse -> Screen.Browse.route
        Screen.Library -> "library_main?tab={tab}"
        Screen.Search -> "search_main"
    }
    return destination?.route == expectedRootRoute &&
        (tab != Screen.Library || entry?.arguments?.getString("tab") == null)
}

/**
 * Navigates cleanly from any tab or nested screen (You/Profile, Artist, Album, History, etc.)
 * to a root bottom-bar destination.
 *
 * - Tapping [Screen.Home] always clears nested/tab routes back to the actual Home screen
 *   and never restores transient child screens previously pushed onto Home.
 * - Switching away from a nested non-tab screen (`currentTabIndex == -1`) pops with
 *   `saveState = false` so transient screens (such as You) are never saved onto a tab stack.
 */
internal fun navigateToRootTab(
    navController: NavHostController,
    screen: Screen,
) {
    val currentEntry = navController.currentBackStackEntry
    val currentDestination = currentEntry?.destination
    val currentTabIndex = resolveBottomTabIndex(currentDestination)
    val targetTabIndex = bottomNavItems.indexOf(screen)
    val isSameTab = currentTabIndex != -1 && currentTabIndex == targetTabIndex
    val onCurrentRoot = isSameTab && isOnTabRoot(currentDestination, currentEntry, screen)
    if (onCurrentRoot) return

    val startDestId = navController.graph.findStartDestination().id
    val currentTab = bottomNavItems.getOrNull(currentTabIndex)
    val canSaveCurrentTab = currentTabIndex > 0 &&
        currentTab != null &&
        isOnTabRoot(currentDestination, currentEntry, currentTab)

    if (screen == Screen.Home) {
        navController.navigate(Screen.Home.route) {
            popUpTo(startDestId) {
                saveState = canSaveCurrentTab
            }
            launchSingleTop = true
            restoreState = false
        }
        return
    }

    if (isSameTab) {
        navController.navigate(screen.route) {
            popUpTo(startDestId) {
                saveState = false
            }
            launchSingleTop = true
            restoreState = false
        }
    } else {
        navController.navigate(screen.route) {
            popUpTo(startDestId) {
                saveState = canSaveCurrentTab
            }
            launchSingleTop = true
            restoreState = true
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GratiaAppRoot(
    /**
     * Called once the app has its own first frame ready to draw. The system
     * splash is held until then, so the branded launch is the app *arriving*
     * rather than a logo pasted over a still-loading screen.
     */
    onReady: () -> Unit = {}
) {
    val navController = rememberNavController()
    val playerViewModel: PlayerViewModel = viewModel()
    val hasCurrentSong by remember(playerViewModel) {
        playerViewModel.currentSong.map { it != null }.distinctUntilChanged()
    }.collectAsState(initial = playerViewModel.currentSong.value != null)
    val isPlayerExpanded by remember(playerViewModel) {
        playerViewModel.presentation
            .map { it is com.gratia.music.player.PlayerPresentationState.Expanded }
            .distinctUntilChanged()
    }.collectAsState(initial = playerViewModel.presentation.value is com.gratia.music.player.PlayerPresentationState.Expanded)

    var sleepTimerSheetOpen by remember { mutableStateOf(false) }

    val context = androidx.compose.ui.platform.LocalContext.current
    val appInstance = remember(context) { context.applicationContext as? com.gratia.music.GratiaApp }
    val settingsDataStore = remember { com.gratia.music.data.SettingsDataStore(context) }
    val themeOption by settingsDataStore.themeOptionFlow.collectAsState(initial = com.gratia.music.data.ThemeOption.SYSTEM)
    val isSystemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val isDark = when (themeOption) {
        com.gratia.music.data.ThemeOption.LIGHT -> false
        com.gratia.music.data.ThemeOption.DARK -> true
        com.gratia.music.data.ThemeOption.SYSTEM -> isSystemDark
    }
    val oledThemeEnabled by settingsDataStore.oledThemeEnabledFlow.collectAsState(initial = false)
    val reduceAnimation by settingsDataStore.reduceAnimationFlow.collectAsState(initial = false)
    val liquidGlassEnabled by settingsDataStore.liquidGlassEnabledFlow.collectAsState(initial = false)
    val onboardingCompleted by settingsDataStore.onboardingCompletedFlow.collectAsState(initial = null)
    val notificationPermissionRequested by settingsDataStore.notificationPermissionRequestedFlow.collectAsState(initial = true)
    val onlineDataEnabled by if (appInstance != null) {
        appInstance.onlineDataEnabledState.collectAsState()
    } else {
        settingsDataStore.onlineDataEnabledFlow.collectAsState(initial = true)
    }
    val isNetworkOnline by com.gratia.music.data.network.NetworkMonitor.isOnline.collectAsState()
    val isRemoteNetworkAllowed = remember(isNetworkOnline, onlineDataEnabled) {
        com.gratia.music.data.local.LocalAudioAvailability.isRemoteNetworkAllowed(isNetworkOnline, onlineDataEnabled)
    }
    val snackbarHostState = remember { SnackbarHostState() }

    NotificationPermissionPromptEffect(
        onboardingCompleted = onboardingCompleted,
        notificationPermissionRequested = notificationPermissionRequested,
        playerViewModel = playerViewModel,
        settingsDataStore = settingsDataStore,
    )

    // The one moment the launch screen is waiting for: the onboarding state has
    // resolved, so the app can decide what to draw. Until then the system
    // splash stays up (see MainActivity) — there is no second, in-app splash.
    LaunchedEffect(onboardingCompleted) {
        if (onboardingCompleted != null) onReady()
    }

    PlaybackErrorSnackbarEffect(
        playerViewModel = playerViewModel,
        snackbarHostState = snackbarHostState,
    )

    // No automatic update check. Updates start from Settings → Updates, because
    // someone asked for one — that is the whole policy now.

    val playerDock = remember { PlayerDock() }
    var playerContentMode by rememberSaveable { mutableStateOf(PlayerContentMode.Normal) }

    GratiaTheme(themeOption = themeOption, isOledThemeEnabled = oledThemeEnabled) {
        val glassEnvironment = rememberLiquidGlassEnvironment(userReduceMotion = reduceAnimation)
        val glassRenderTier = LiquidGlassCapability.resolveRenderTier(
            enabled = liquidGlassEnabled,
            env = glassEnvironment,
        )
        val shouldCaptureBackdrop = liquidGlassEnabled &&
            glassEnvironment.isFeatureSupported &&
            (glassRenderTier == LiquidGlassRenderTier.FROSTED_BLUR_GPU ||
                glassRenderTier == LiquidGlassRenderTier.FULL_REFRACTION_SHADER)
        val windowBackground = GratiaTheme.colors.background
        val paintBackdrop: androidx.compose.ui.graphics.drawscope.ContentDrawScope.() -> Unit =
            remember(windowBackground) {
                {
                    drawRect(windowBackground)
                    drawContent()
                }
            }
        val appBackdrop = rememberOptionalLayerBackdrop(
            enabled = shouldCaptureBackdrop,
            onDraw = paintBackdrop,
        )
        val navBarScroll = com.gratia.music.ui.glass.rememberGlassFloatingTabBarScrollConnection()
        val liquidGlassState = remember(
            liquidGlassEnabled,
            glassEnvironment,
            glassRenderTier,
            isDark,
            oledThemeEnabled,
            reduceAnimation,
            appBackdrop,
        ) {
            LiquidGlassState(
                isEnabled = liquidGlassEnabled,
                isFeatureSupported = glassEnvironment.isFeatureSupported,
                renderTier = glassRenderTier,
                isDark = isDark,
                isOled = oledThemeEnabled,
                reduceMotion = reduceAnimation,
                appBackdrop = appBackdrop,
            )
        }

        CompositionLocalProvider(
            LocalSnackbarHostState provides snackbarHostState,
            LocalNavController provides navController,
            LocalPlayerViewModel provides playerViewModel,
            LocalPlayerDock provides playerDock,
            LocalLiquidGlassState provides liquidGlassState,
            LocalLiquidGlassBackdrop provides appBackdrop,
            LocalIsRemoteNetworkAllowed provides isRemoteNetworkAllowed,
            com.gratia.music.ui.glass.LocalGlassFloatingTabBarScrollConnection provides navBarScroll,
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val dockDensity = androidx.compose.ui.platform.LocalDensity.current
                val viewConfig = androidx.compose.ui.platform.LocalViewConfiguration.current
                val containerHeightPx = with(dockDensity) { maxHeight.toPx().coerceAtLeast(1f) }
                val dockScope = rememberCoroutineScope()

                var isSheetMounted by remember { mutableStateOf(isPlayerExpanded) }
                val expansionController = remember {
                    PlayerExpansionController(
                        scope = dockScope,
                        dock = playerDock,
                        isShownState = { isSheetMounted },
                        setShownState = { isSheetMounted = it },
                        onTargetOpenChanged = { open ->
                            if (open) playerViewModel.expandPlayer() else playerViewModel.collapsePlayer()
                        },
                    )
                }

                LaunchedEffect(
                    containerHeightPx,
                    reduceAnimation,
                    viewConfig.maximumFlingVelocity,
                    dockDensity,
                ) {
                    expansionController.reduceMotion = reduceAnimation
                    expansionController.flingVelocityPxS = with(dockDensity) { 400.dp.toPx() }
                    expansionController.dismissDistancePx = with(dockDensity) { 120.dp.toPx() }
                    expansionController.expandDistancePx = with(dockDensity) { 140.dp.toPx() }
                    expansionController.minFlickDragPx = with(dockDensity) { 24.dp.toPx() }
                    expansionController.maxFlingVelocityPxS = viewConfig.maximumFlingVelocity
                    expansionController.syncTravel(containerHeightPx, startExpanded = isPlayerExpanded)
                }
                SideEffect {
                    if (expansionController.travelPx <= 0f) {
                        expansionController.syncTravel(containerHeightPx, startExpanded = isPlayerExpanded)
                    }
                    playerDock.sheetTravel = expansionController.travelPx
                    playerDock.sheetOffset = { expansionController.offsetPx }
                    playerDock.attached = hasCurrentSong
                }

                LaunchedEffect(!hasCurrentSong) {
                    if (!hasCurrentSong) {
                        expansionController.resetClosed()
                        playerDock.targetReady = false
                    }
                }

                var hasSettledInitialPresentation by remember { mutableStateOf(false) }
                LaunchedEffect(isPlayerExpanded) {
                    if (!hasCurrentSong) {
                        hasSettledInitialPresentation = true
                        return@LaunchedEffect
                    }
                    if (!hasSettledInitialPresentation) {
                        hasSettledInitialPresentation = true
                        // Cold start / process recreation must settle silently in its current state
                        // without playing a spurious close or open animation across the first frames.
                        if (!isPlayerExpanded && !expansionController.isDragging) {
                            expansionController.resetClosed()
                            playerDock.targetReady = false
                            return@LaunchedEffect
                        }
                    }
                    if (isPlayerExpanded) {
                        expansionController.open()
                    } else {
                        expansionController.close()
                    }
                }

                if (onboardingCompleted == null) {
                    Box(modifier = Modifier.fillMaxSize().background(GratiaTheme.colors.background))
                } else if (onboardingCompleted == false) {
                    com.gratia.music.ui.onboarding.WelcomeScreen(
                        selectedTheme = themeOption,
                        settingsDataStore = settingsDataStore,
                        onContinue = { /* Flow updates onboardingCompletedFlow -> enters Main App */ }
                    )
                } else {
                    val navBackStackEntry by navController.currentBackStackEntryAsState()
                    val currentDestination = navBackStackEntry?.destination
                    var activeTabIndex by rememberSaveable { mutableIntStateOf(0) }
                    var visitedTabMask by rememberSaveable { mutableIntStateOf(1 shl 0) }
                    val isOnRootTabs = currentDestination?.route == ROOT_TABS_ROUTE
                    val navIndex = if (isOnRootTabs) {
                        activeTabIndex
                    } else {
                        resolveBottomTabIndex(currentDestination)
                    }

                    BackHandler(
                        enabled = isOnRootTabs && activeTabIndex != 0 && !isSheetMounted && !sleepTimerSheetOpen,
                    ) {
                        navBarScroll.expand()
                        activeTabIndex = 0
                    }

                    LaunchedEffect(currentDestination?.route, activeTabIndex) {
                        navBarScroll.expand()
                    }

                    val handleTabSelected: (Screen) -> Unit = remember(navBarScroll, navController) {
                        { screen ->
                            navBarScroll.expand()
                            handleRootTabSelection(
                                navController = navController,
                                screen = screen,
                                onSelectTabIndex = { idx ->
                                    visitedTabMask = visitedTabMask or (1 shl idx)
                                    activeTabIndex = idx
                                },
                            )
                        }
                    }

                    Scaffold(
                    containerColor = GratiaTheme.colors.background,
                    snackbarHost = { 
                        SnackbarHost(hostState = snackbarHostState) { data ->
                            Snackbar(
                                snackbarData = data,
                                containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
                                contentColor = GratiaTheme.colors.textPrimary,
                                shape = RoundedCornerShape(12.dp)
                            )
                        }
                    },
                    bottomBar = {
                        if (!liquidGlassState.isActive) {
                            com.gratia.music.ui.components.GratiaNavigationBar(
                                items = bottomNavItems,
                                selectedIndex = navIndex,
                                onItemSelected = handleTabSelected,
                            )
                        }
                    }
        ) { innerPadding ->
            val motion = GratiaTheme.motion
            val systemNavBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            // Keep bottom inset stable across expand/collapse so screens behind the player do not relayout.
            val miniPlayerHeight = if (hasCurrentSong) 88.dp else 0.dp
            val totalBottomPadding = if (liquidGlassState.isActive) {
                (if (hasCurrentSong) 148.dp else 88.dp) + systemNavBottom
            } else {
                innerPadding.calculateBottomPadding() + miniPlayerHeight
            }

            CompositionLocalProvider(LocalBottomPadding provides totalBottomPadding) {
                Box(modifier = Modifier.fillMaxSize()) {
                    NavHost(
                        navController = navController,
                        startDestination = ROOT_TABS_ROUTE,
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (liquidGlassState.isActive) Modifier.nestedScroll(navBarScroll) else Modifier)
                            .optionalLayerBackdrop(appBackdrop), // Sample screen content behind glass chrome without recursion
                // Primary tabs swap instantaneously in memory inside ROOT_TABS_ROUTE.
                // Nested child pushes/pops keep subtle depth transitions.
                enterTransition = {
                    val from = initialState.topLevelTabIndex()
                    val to = targetState.topLevelTabIndex()
                    if (from >= 0 && to >= 0) {
                        EnterTransition.None
                    } else {
                        slideIntoContainer(
                            AnimatedContentTransitionScope.SlideDirection.Left,
                            animationSpec = tween(motion.slow, easing = motion.emphasizedEasing)
                        ) + fadeIn(animationSpec = tween(motion.slow, easing = motion.emphasizedEasing))
                    }
                },
                exitTransition = {
                    val from = initialState.topLevelTabIndex()
                    val to = targetState.topLevelTabIndex()
                    if (from >= 0 && to >= 0) {
                        ExitTransition.None
                    } else {
                        slideOutOfContainer(
                            AnimatedContentTransitionScope.SlideDirection.Left,
                            animationSpec = tween(motion.normal, easing = motion.standardEasing)
                        ) { offset -> offset / 4 } +
                            fadeOut(animationSpec = tween(motion.normal))
                    }
                },
                popEnterTransition = {
                    val from = initialState.topLevelTabIndex()
                    val to = targetState.topLevelTabIndex()
                    if (from >= 0 && to >= 0) {
                        EnterTransition.None
                    } else {
                        slideIntoContainer(
                            AnimatedContentTransitionScope.SlideDirection.Right,
                            animationSpec = tween(motion.normal, easing = motion.emphasizedEasing)
                        ) { offset -> offset / 4 } +
                            fadeIn(animationSpec = tween(motion.normal, easing = motion.emphasizedEasing))
                    }
                },
                popExitTransition = {
                    val from = initialState.topLevelTabIndex()
                    val to = targetState.topLevelTabIndex()
                    if (from >= 0 && to >= 0) {
                        ExitTransition.None
                    } else {
                        slideOutOfContainer(
                            AnimatedContentTransitionScope.SlideDirection.Right,
                            animationSpec = tween(motion.slow, easing = motion.emphasizedEasing)
                        ) + fadeOut(animationSpec = tween(motion.normal))
                    }
                }
            ) {
                composable(ROOT_TABS_ROUTE) {
                    val scope = rememberCoroutineScope()
                    val animationsVisible = isOnRootTabs && !isSheetMounted
                    Box(modifier = Modifier.fillMaxSize()) {
                        if ((visitedTabMask and (1 shl 0)) != 0) {
                            RetainedTabSlot(
                                isVisible = activeTabIndex == 0,
                                isActive = activeTabIndex == 0 && animationsVisible,
                            ) {
                                HomeScreen(
                                    playerViewModel = playerViewModel,
                                    isDark = isDark,
                                    onToggleTheme = {
                                        scope.launch {
                                            val nextTheme = if (isDark) com.gratia.music.data.ThemeOption.LIGHT else com.gratia.music.data.ThemeOption.DARK
                                            settingsDataStore.setThemeOption(nextTheme)
                                        }
                                    },
                                    onNavigateToUpload = { navController.navigate("upload") },
                                    onNavigateToYou = { navController.navigate("you") },
                                    onNavigateToRemotePlaylist = { navController.navigate("remote_playlist/${android.net.Uri.encode(it)}") },
                                    onNavigateToRemoteAlbum = { navController.navigate("remote_album/${android.net.Uri.encode(it)}") },
                                    onNavigateToRemoteArtist = { navController.navigate("remote_artist/${android.net.Uri.encode(it)}") },
                                    onNavigateToStats = { navController.navigate("replay") },
                                    onNavigateToHistory = { navController.navigate("listeningHistory") },
                                    onNavigateToLibraryTab = { tab ->
                                        navController.navigate("library_main?tab=${android.net.Uri.encode(tab)}")
                                    }
                                )
                            }
                        }
                        if ((visitedTabMask and (1 shl 1)) != 0) {
                            RetainedTabSlot(
                                isVisible = activeTabIndex == 1,
                                isActive = activeTabIndex == 1 && animationsVisible,
                            ) {
                                BrowseScreen(
                                    onNavigateToCategory = { browseId, params, title ->
                                        navController.navigate(
                                            "explore_category/${android.net.Uri.encode(browseId)}" +
                                                "?params=${android.net.Uri.encode(params ?: "")}" +
                                                "&title=${android.net.Uri.encode(title)}"
                                        )
                                    }
                                )
                            }
                        }
                        if ((visitedTabMask and (1 shl 2)) != 0) {
                            RetainedTabSlot(
                                isVisible = activeTabIndex == 2,
                                isActive = activeTabIndex == 2 && animationsVisible,
                            ) {
                                LibraryScreen(
                                    playerViewModel = playerViewModel,
                                    onNavigateToAlbum = { navController.navigate("album?name=${android.net.Uri.encode(it)}") },
                                    onNavigateToArtist = { navController.navigate("artist?name=${android.net.Uri.encode(it)}") },
                                    onNavigateToRemoteArtist = { navController.navigate("remote_artist/${android.net.Uri.encode(it)}") },
                                    onNavigateToRemoteAlbum = { navController.navigate("remote_album/${android.net.Uri.encode(it)}") },
                                    onNavigateToFolder = { navController.navigate("folder/${android.net.Uri.encode(it)}") },
                                    onNavigateToGenre = { navController.navigate("genre/${android.net.Uri.encode(it)}") },
                                    onNavigateToStats = { navController.navigate("replay") },
                                    initialTab = null
                                )
                            }
                        }
                        if ((visitedTabMask and (1 shl 3)) != 0) {
                            RetainedTabSlot(
                                isVisible = activeTabIndex == 3,
                                isActive = activeTabIndex == 3 && animationsVisible,
                            ) {
                                SearchScreen(
                                    playerViewModel = playerViewModel,
                                    onNavigateToGenre = { navController.navigate("genre/${android.net.Uri.encode(it)}") },
                                    onNavigateToRemoteArtist = { navController.navigate("remote_artist/${android.net.Uri.encode(it)}") },
                                    onNavigateToRemoteAlbum = { navController.navigate("remote_album/${android.net.Uri.encode(it)}") },
                                    onNavigateToRemotePlaylist = { navController.navigate("remote_playlist/${android.net.Uri.encode(it)}") }
                                )
                            }
                        }
                    }
                }
                composable(Screen.Home.route) {
                    val scope = rememberCoroutineScope()
                    HomeScreen(
                        playerViewModel = playerViewModel,
                        isDark = isDark,
                        onToggleTheme = {
                            scope.launch {
                                val nextTheme = if (isDark) com.gratia.music.data.ThemeOption.LIGHT else com.gratia.music.data.ThemeOption.DARK
                                settingsDataStore.setThemeOption(nextTheme)
                            }
                        },
                        onNavigateToUpload = { navController.navigate("upload") },
                        onNavigateToYou = { navController.navigate("you") },
                        onNavigateToRemotePlaylist = { navController.navigate("remote_playlist/${android.net.Uri.encode(it)}") },
                        onNavigateToRemoteAlbum = { navController.navigate("remote_album/${android.net.Uri.encode(it)}") },
                        onNavigateToRemoteArtist = { navController.navigate("remote_artist/${android.net.Uri.encode(it)}") },
                        onNavigateToStats = { navController.navigate("replay") },
                        onNavigateToHistory = { navController.navigate("listeningHistory") },
                        onNavigateToLibraryTab = { tab ->
                            navController.navigate("library_main?tab=${android.net.Uri.encode(tab)}")
                        }
                    )
                }
                navigation(startDestination = "search_main", route = Screen.Search.route) {
                    composable("search_main") {
                        SearchScreen(
                            playerViewModel = playerViewModel,
                            onNavigateToGenre = { navController.navigate("genre/${android.net.Uri.encode(it)}") },
                            onNavigateToRemoteArtist = { navController.navigate("remote_artist/${android.net.Uri.encode(it)}") },
                            onNavigateToRemoteAlbum = { navController.navigate("remote_album/${android.net.Uri.encode(it)}") },
                            onNavigateToRemotePlaylist = { navController.navigate("remote_playlist/${android.net.Uri.encode(it)}") }
                        )
                    }
                }
                
                // Global Search Destinations
                composable(
                    "genre/{genreName}",
                    arguments = listOf(navArgument("genreName") { type = NavType.StringType })
                ) { backStackEntry ->
                    val genre = backStackEntry.arguments?.getString("genreName") ?: return@composable
                    GenreDetailScreen(
                        genre = genre,
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() }
                    )
                }

                // Remote Content Destinations (YouTube Music)
                composable(
                    "remote_artist/{channelId}",
                    arguments = listOf(navArgument("channelId") { type = NavType.StringType })
                ) { backStackEntry ->
                    val channelId = backStackEntry.arguments?.getString("channelId") ?: return@composable
                    RemoteArtistScreen(
                        channelId = channelId,
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() },
                        onNavigateToAlbum = { navController.navigate("remote_album/${android.net.Uri.encode(it)}") },
                        onNavigateToArtist = { navController.navigate("remote_artist/${android.net.Uri.encode(it)}") },
                        // "Show all" is real navigation now, not in-page state —
                        // so Android Back returns to the list that was opened,
                        // and the list is a genuine stack entry (spec G/H/K).
                        onShowAllSongs = { playlistId, artistName ->
                            navController.navigate(
                                "remote_artist_collection/${android.net.Uri.encode(channelId)}" +
                                    "?kind=topSongs" +
                                    "&playlistId=${android.net.Uri.encode(playlistId ?: "")}" +
                                    "&title=${android.net.Uri.encode(artistName ?: "")}"
                            )
                        },
                        onShowAllAlbums = { artistName ->
                            navController.navigate(
                                "remote_artist_collection/${android.net.Uri.encode(channelId)}" +
                                    "?kind=albums&title=${android.net.Uri.encode(artistName ?: "")}"
                            )
                        },
                        onShowAllSingles = { artistName ->
                            navController.navigate(
                                "remote_artist_collection/${android.net.Uri.encode(channelId)}" +
                                    "?kind=singles&title=${android.net.Uri.encode(artistName ?: "")}"
                            )
                        }
                    )
                }

                composable(
                    "remote_artist_collection/{channelId}?kind={kind}&playlistId={playlistId}&title={title}",
                    arguments = listOf(
                        navArgument("channelId") { type = NavType.StringType },
                        navArgument("kind") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                        navArgument("playlistId") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                        navArgument("title") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    )
                ) { backStackEntry ->
                    val channelId = backStackEntry.arguments?.getString("channelId") ?: return@composable
                    RemoteArtistCollectionScreen(
                        channelId = channelId,
                        kind = ArtistCollectionKind.fromKey(backStackEntry.arguments?.getString("kind")),
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() },
                        onNavigateToAlbum = { navController.navigate("remote_album/${android.net.Uri.encode(it)}") },
                        songsPlaylistId = backStackEntry.arguments?.getString("playlistId")
                            ?.takeIf { it.isNotBlank() },
                        knownArtistName = backStackEntry.arguments?.getString("title")
                            ?.takeIf { it.isNotBlank() },
                    )
                }

                composable(
                    "remote_album/{browseId}?title={title}",
                    arguments = listOf(
                        navArgument("browseId") { type = NavType.StringType },
                        // The display title rides along when the caller has it,
                        // so the page can show the name the listener tapped
                        // before the network answers (spec 27).
                        navArgument("title") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    )
                ) { backStackEntry ->
                    val browseId = backStackEntry.arguments?.getString("browseId") ?: return@composable
                    RemoteAlbumScreen(
                        browseId = browseId,
                        knownTitle = backStackEntry.arguments?.getString("title"),
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() },
                        onNavigateToArtist = { navController.navigate("remote_artist/${android.net.Uri.encode(it)}") }
                    )
                }

                composable(
                    "remote_playlist/{playlistId}?title={title}",
                    arguments = listOf(
                        navArgument("playlistId") { type = NavType.StringType },
                        navArgument("title") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                    )
                ) { backStackEntry ->
                    val playlistId = backStackEntry.arguments?.getString("playlistId") ?: return@composable
                    RemotePlaylistScreen(
                        playlistId = playlistId,
                        knownTitle = backStackEntry.arguments?.getString("title"),
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() },
                        onNavigateToArtist = { navController.navigate("remote_artist/${android.net.Uri.encode(it)}") },
                        onNavigateToAlbum = { navController.navigate("remote_album/${android.net.Uri.encode(it)}") }
                    )
                }
                navigation(startDestination = "library_main", route = Screen.Library.route) {
                    composable(
                        "library_main?tab={tab}",
                        arguments = listOf(navArgument("tab") { type = NavType.StringType; nullable = true })
                    ) { backStackEntry ->
                        val tab = backStackEntry.arguments?.getString("tab")
                        LibraryScreen(
                            playerViewModel = playerViewModel,
                            onNavigateToAlbum = { navController.navigate("album?name=${android.net.Uri.encode(it)}") },
                            onNavigateToArtist = { navController.navigate("artist?name=${android.net.Uri.encode(it)}") },
                            onNavigateToRemoteArtist = { navController.navigate("remote_artist/${android.net.Uri.encode(it)}") },
                            // Saved albums are remote catalogue entries, so their
                            // rows open the remote album page — the same page
                            // that offered the save, with the same identity.
                            onNavigateToRemoteAlbum = { navController.navigate("remote_album/${android.net.Uri.encode(it)}") },
                            onNavigateToFolder = { navController.navigate("folder/${android.net.Uri.encode(it)}") },
                            onNavigateToGenre = { navController.navigate("genre/${android.net.Uri.encode(it)}") },
                            onNavigateToStats = { navController.navigate("replay") },
                            initialTab = tab
                        )
                    }
                }

                // Global Library Destinations
                composable("favorites") { // Favorites is still accessible from Home and Library
                    FavoritesScreen(playerViewModel = playerViewModel)
                }

                // Dedicated Local Music collection — local files only, with
                // its own Songs / Artists / Albums views. Reached from Library
                // → On Device → Local Music.
                composable("local_music") {
                    LocalMusicScreen(
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() },
                        onNavigateToAlbum = { navController.navigate("album?name=${android.net.Uri.encode(it)}") },
                        onNavigateToArtist = { navController.navigate("artist?name=${android.net.Uri.encode(it)}") }
                    )
                }
                composable(
                    "playlists?create={create}",
                    arguments = listOf(navArgument("create") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    })
                ) { backStackEntry ->
                    PlaylistsScreen(
                        autoOpenCreate = backStackEntry.arguments?.getString("create") == "true",
                        onNavigateToPlaylist = { navController.navigate("playlist/$it") },
                        onNavigateToAddMusic = { navController.navigate("playlist/$it?addMusic=true") }
                    )
                }
                composable(
                    "album?name={albumName}",
                    arguments = listOf(navArgument("albumName") { type = NavType.StringType; defaultValue = "" })
                ) { backStackEntry ->
                    val name = backStackEntry.arguments?.getString("albumName") ?: ""
                    AlbumDetailScreen(
                        albumName = name,
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() }
                    )
                }
                composable(
                    "artist?name={artistName}",
                    arguments = listOf(navArgument("artistName") { type = NavType.StringType; defaultValue = "" })
                ) { backStackEntry ->
                    val name = backStackEntry.arguments?.getString("artistName") ?: ""
                    ArtistDetailScreen(
                        artistName = name,
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() },
                        onNavigateToAlbum = { album ->
                            navController.navigate("album?name=${android.net.Uri.encode(album)}")
                        }
                    )
                }
                composable(
                    "folder/{folderName}",
                    arguments = listOf(navArgument("folderName") { type = NavType.StringType })
                ) { backStackEntry ->
                    val name = backStackEntry.arguments?.getString("folderName") ?: ""
                    FolderDetailScreen(
                        folderName = name,
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() }
                    )
                }
                composable(
                    // addMusic=true is the create-flow continuation: a playlist
                    // made from the Playlists screen lands here with Add Music
                    // already open, so "what do I do now" is answered by the
                    // screen itself (playlist spec 16/27).
                    "playlist/{playlistId}?addMusic={addMusic}",
                    arguments = listOf(
                        navArgument("playlistId") { type = NavType.StringType },
                        navArgument("addMusic") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        }
                    )
                ) { backStackEntry ->
                    val id = backStackEntry.arguments?.getString("playlistId") ?: ""
                    PlaylistDetailScreen(
                        playlistId = id,
                        autoOpenAddMusic = backStackEntry.arguments?.getString("addMusic") == "true",
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() }
                    )
                }
                composable("upload") {
                    UploadScreen(onNavigateBack = { navController.popBackStack() })
                }
                composable(Screen.Browse.route) {
                    BrowseScreen(
                        onNavigateToCategory = { browseId, params, title ->
                            navController.navigate(
                                "explore_category/${android.net.Uri.encode(browseId)}" +
                                    "?params=${android.net.Uri.encode(params ?: "")}" +
                                    "&title=${android.net.Uri.encode(title)}"
                            )
                        }
                    )
                }

                // Explore category page (Hindi, Chill, 1990s, …)
                composable(
                    "explore_category/{browseId}?params={params}&title={title}",
                    arguments = listOf(
                        navArgument("browseId") { type = NavType.StringType },
                        navArgument("params") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        },
                        navArgument("title") {
                            type = NavType.StringType
                            nullable = true
                            defaultValue = null
                        }
                    )
                ) { backStackEntry ->
                    val browseId = backStackEntry.arguments?.getString("browseId") ?: return@composable
                    val params = backStackEntry.arguments?.getString("params")?.takeIf { it.isNotBlank() }
                    val title = backStackEntry.arguments?.getString("title")?.takeIf { it.isNotBlank() }
                        ?: "Explore"
                    BrowseCategoryScreen(
                        browseId = browseId,
                        params = params,
                        title = title,
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() },
                        onNavigateToAlbum = { navController.navigate("remote_album/${android.net.Uri.encode(it)}") },
                        onNavigateToArtist = { navController.navigate("remote_artist/${android.net.Uri.encode(it)}") },
                        onNavigateToPlaylist = { navController.navigate("remote_playlist/${android.net.Uri.encode(it)}") }
                    )
                }
                composable(
                    "editSong/{songId}",
                    arguments = listOf(navArgument("songId") { type = NavType.StringType })
                ) { backStackEntry ->
                    val songId = backStackEntry.arguments?.getString("songId")
                    UploadScreen(
                        onNavigateBack = { navController.popBackStack() },
                        editSongId = songId
                    )
                }

                composable("you") {
                    YouScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToStorage = { navController.navigate("storage") },
                        onNavigateToListeningHistory = { navController.navigate("listeningHistory") },
                        onNavigateToAppearance = { navController.navigate("settings/appearance") },
                        onNavigateToEqualizer = { navController.navigate("equalizer") },
                        onNavigateToUpdate = { navController.navigate("update") },
                        onNavigateToLibrarySettings = { navController.navigate("settings/library") },
                        onNavigateToAbout = { navController.navigate("about") },
                        onNavigateToPlayback = { navController.navigate("settings/playback") },
                        onNavigateToLyrics = { navController.navigate("settings/lyrics") },
                        onNavigateToDownloads = { navController.navigate("settings/downloads") },
                        onNavigateToLicenses = { navController.navigate("licenses") },
                        onNavigateToStats = { navController.navigate("replay") },
                    )
                }
                composable("listeningHistory") {
                    ListeningHistoryScreen(
                        playerViewModel = playerViewModel,
                        onNavigateBack = { navController.popBackStack() }
                    )
                }
                composable("replay") {
                    ReplayScreen(
                        playerViewModel = playerViewModel,
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToAlbum = { navController.navigate("album?name=${android.net.Uri.encode(it)}") }
                    )
                }
                composable("storage") {
                    StorageScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToDownloads = { navController.navigate("settings/downloads") },
                    )
                }
                composable("settings/appearance") {
                    SettingsAppearanceScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }
                composable("settings/playback") {
                    SettingsPlaybackScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }
                composable("settings/lyrics") {
                    SettingsLyricsScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }
                composable("settings/downloads") {
                    SettingsDownloadsScreen(
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToStorage = { navController.navigate("storage") }
                    )
                }
                composable("settings/library") {
                    SettingsLibraryScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }
                composable("update") {
                    UpdateScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }
                composable("equalizer") {
                    EqualizerScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }
                composable("about") {
                    AboutScreen(
                        playerViewModel = playerViewModel,
                        onNavigateBack = { navController.popBackStack() },
                        onNavigateToLicenses = { navController.navigate("licenses") },
                        onNavigateToDiagnostics = { navController.navigate("diagnostics") }
                    )
                }
                composable("diagnostics") {
                    PlaybackDiagnosticsScreen(
                        playerViewModel = playerViewModel,
                        onBack = { navController.popBackStack() }
                    )
                }
                composable("licenses") {
                    LicensesScreen(
                        onNavigateBack = { navController.popBackStack() }
                    )
                }
            }

            if (liquidGlassState.isActive) {
                com.gratia.music.ui.glass.BottomFadeScrim(
                    withMiniPlayer = hasCurrentSong,
                    pageColor = GratiaTheme.colors.background,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )

                val floatingBarsHeightPx = remember { mutableIntStateOf(0) }
                com.gratia.music.ui.glass.FloatingBarsTapGuard(
                    barsHeightPx = { floatingBarsHeightPx.intValue },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .widthIn(max = 560.dp)
                        .fillMaxWidth()
                        .onSizeChanged { floatingBarsHeightPx.intValue = it.height }
                        .graphicsLayer {
                            val open = expansionController.openFraction
                            alpha = (1f - open * 2.2f).coerceIn(0f, 1f)
                        },
                ) {
                    com.gratia.music.ui.components.GratiaNavigationBar(
                        items = bottomNavItems,
                        selectedIndex = navIndex,
                        onItemSelected = handleTabSelected,
                        playerViewModel = playerViewModel,
                        scrollConnection = navBarScroll,
                        pull = expansionController,
                        onExpand = { expansionController.open() },
                        animationsActive = !isSheetMounted,
                    )
                }
            } else {
                // MiniPlayer remains laid out underneath so PlayerDock always has exact screen bounds
                // for continuous artwork coordinate interpolation during expand and collapse.
                if (hasCurrentSong) {
                    val miniPlayerHeightPx = remember { mutableIntStateOf(0) }
                    com.gratia.music.ui.glass.FloatingBarsTapGuard(
                        barsHeightPx = {
                            val h = miniPlayerHeightPx.intValue
                            if (h > 0) h else 0
                        },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = innerPadding.calculateBottomPadding()),
                    )
                    MiniPlayer(
                        playerViewModel = playerViewModel,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = innerPadding.calculateBottomPadding())
                            .onSizeChanged { miniPlayerHeightPx.intValue = it.height }
                            .graphicsLayer {
                                val open = expansionController.openFraction
                                alpha = (1f - open * 2.2f).coerceIn(0f, 1f)
                            },
                        pull = expansionController,
                        onExpand = {
                            expansionController.open()
                        },
                    )
                }
            }
            }
        }
        }

        if (hasCurrentSong && isSheetMounted) {
            ExpandedPlayer(
                playerViewModel = playerViewModel,
                externalContentMode = playerContentMode,
                onExternalContentModeChange = { playerContentMode = it },
                expansionController = expansionController,
                onOpenSleepTimer = {
                    sleepTimerSheetOpen = true
                },
                onNavigateToAlbum = { albumName ->
                    expansionController.close()
                    navController.navigate("album?name=${android.net.Uri.encode(albumName)}")
                },
                onNavigateToArtist = { artistName ->
                    expansionController.close()
                    navController.navigate("artist?name=${android.net.Uri.encode(artistName)}")
                },
                onNavigateToRemoteAlbum = { browseId ->
                    expansionController.close()
                    navController.navigate("remote_album/${android.net.Uri.encode(browseId)}")
                },
                onNavigateToRemoteArtist = { channelId ->
                    expansionController.close()
                    navController.navigate("remote_artist/${android.net.Uri.encode(channelId)}")
                },
                onNavigateToEqualizer = {
                    expansionController.close()
                    navController.navigate("equalizer")
                },
                onDismiss = {
                    expansionController.close()
                }
            )
        }

        // Queue is now handled inline inside ExpandedPlayer

        // Sleep Timer Bottom Sheet
        if (sleepTimerSheetOpen) {
            androidx.compose.material3.ModalBottomSheet(
                onDismissRequest = { sleepTimerSheetOpen = false },
                containerColor = com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface),
                scrimColor = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f),
                shape = GratiaTheme.shapes.sheet
            ) {
                com.gratia.music.ui.player.SleepTimerSheet(
                    playerViewModel = playerViewModel,
                    onDismiss = { sleepTimerSheetOpen = false }
                )
            }
        }


        } // end of main app else block
    }
}
}
}

@Composable
internal fun RetainedTabSlot(
    isVisible: Boolean,
    isActive: Boolean,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalIsTabActive provides isActive,
        LocalLiquidGlassBackdrop provides null,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(if (isVisible) 1f else -1f)
                .then(
                    if (isVisible) {
                        Modifier
                    } else {
                        Modifier
                            .drawWithContent { /* Skip drawing hidden retained tabs while preserving scroll position. */ }
                            .clearAndSetSemantics { }
                    }
                )
        ) {
            content()
        }
    }
}

@Composable
private fun PlaybackErrorSnackbarEffect(
    playerViewModel: PlayerViewModel,
    snackbarHostState: SnackbarHostState,
) {
    val playbackError by playerViewModel.playbackError.collectAsState()
    LaunchedEffect(playbackError) {
        playbackError?.let { message ->
            snackbarHostState.showSnackbar(message)
            playerViewModel.clearError()
        }
    }
}

@Composable
private fun NotificationPermissionPromptEffect(
    onboardingCompleted: Boolean?,
    notificationPermissionRequested: Boolean,
    playerViewModel: PlayerViewModel,
    settingsDataStore: com.gratia.music.data.SettingsDataStore,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val currentSongId by remember(playerViewModel) {
        playerViewModel.currentSong.map { it?.id }.distinctUntilChanged()
    }.collectAsState(initial = playerViewModel.currentSong.value?.id)
    val isPlaying by playerViewModel.isPlaying.collectAsState()
    val notificationPermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { _ ->
        // Permission outcome is handled gracefully whether granted or denied; PlaybackService never crashes if denied.
    }

    LaunchedEffect(onboardingCompleted, notificationPermissionRequested, currentSongId, isPlaying) {
        val perm = com.gratia.music.ui.onboarding.PermissionManager.notificationsPermission() ?: return@LaunchedEffect
        if (onboardingCompleted == true &&
            !notificationPermissionRequested &&
            (isPlaying || currentSongId != null) &&
            !com.gratia.music.ui.onboarding.PermissionManager.isPermissionGranted(context, perm)
        ) {
            settingsDataStore.setNotificationPermissionRequested(true)
            notificationPermissionLauncher.launch(perm)
        }
    }
}
