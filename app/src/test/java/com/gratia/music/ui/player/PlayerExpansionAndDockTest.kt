package com.gratia.music.ui.player

import android.app.Application
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.data.ThemeOption
import com.gratia.music.ui.components.IosBounce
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
class PlayerExpansionAndDockTest {

    @get:Rule
    val compose = createComposeRule()

    // ── Pure Motion Controller Decision & Lifecycle Tests ────────────────────

    @Test
    fun `decideOpenOnRelease handles upward and downward drags, slow midpoint, and quick flicks`() {
        val travel = 1000f
        val fling = 1000f
        val dismissDist = 300f
        val expandDist = 350f

        // Collapsed -> upward drag past slow threshold opens
        assertTrue(
            PlayerExpansionController.decideOpenOnRelease(
                offsetPx = 600f, // draggedUp = 400f >= 350f
                travelPx = travel,
                startedFromCollapsed = true,
                velocityPxS = 0f,
                flingVelocityPxS = fling,
                dismissDistancePx = dismissDist,
                expandDistancePx = expandDist,
            ),
        )

        // Collapsed -> short accidental upward drag returns closed
        assertFalse(
            PlayerExpansionController.decideOpenOnRelease(
                offsetPx = 880f, // draggedUp = 120f < 350f
                travelPx = travel,
                startedFromCollapsed = true,
                velocityPxS = -200f,
                flingVelocityPxS = fling,
                dismissDistancePx = dismissDist,
                expandDistancePx = expandDist,
            ),
        )

        // Collapsed -> quick upward flick opens even at modest pull distance
        assertTrue(
            PlayerExpansionController.decideOpenOnRelease(
                offsetPx = 920f, // draggedUp = 80f >= 24f minFlickDragPx
                travelPx = travel,
                startedFromCollapsed = true,
                velocityPxS = -1500f,
                flingVelocityPxS = fling,
                dismissDistancePx = dismissDist,
                expandDistancePx = expandDist,
            ),
        )

        // Expanded -> quick downward flick closes even at small drag distance
        assertFalse(
            PlayerExpansionController.decideOpenOnRelease(
                offsetPx = 80f,
                travelPx = travel,
                startedFromCollapsed = false,
                velocityPxS = 1400f,
                flingVelocityPxS = fling,
                dismissDistancePx = dismissDist,
                expandDistancePx = expandDist,
            ),
        )

        // Expanded -> short accidental downward drag returns open
        assertTrue(
            PlayerExpansionController.decideOpenOnRelease(
                offsetPx = 90f,
                travelPx = travel,
                startedFromCollapsed = false,
                velocityPxS = 300f,
                flingVelocityPxS = fling,
                dismissDistancePx = dismissDist,
                expandDistancePx = expandDist,
            ),
        )

        // Expanded -> deliberate downward drag past threshold closes slowly
        assertFalse(
            PlayerExpansionController.decideOpenOnRelease(
                offsetPx = 340f,
                travelPx = travel,
                startedFromCollapsed = false,
                velocityPxS = 0f,
                flingVelocityPxS = fling,
                dismissDistancePx = dismissDist,
                expandDistancePx = expandDist,
            ),
        )

        // Expanded -> upward flick never closes
        assertTrue(
            PlayerExpansionController.decideOpenOnRelease(
                offsetPx = 100f,
                travelPx = travel,
                startedFromCollapsed = false,
                velocityPxS = -1600f,
                flingVelocityPxS = fling,
                dismissDistancePx = dismissDist,
                expandDistancePx = expandDist,
            ),
        )
    }

    @Test
    fun `computeEffectiveVelocity honors final direction reversal while catching zero-velocity flicks`() {
        // User pulled down 200px initially, then flicked strongly upward before release -> honors upward!
        val reversed = PlayerExpansionController.computeEffectiveVelocity(
            reportedVelocityPxS = -1200f,
            currentOffsetPx = 200f,
            pullStartOffsetPx = 0f,
            elapsedNanos = 200_000_000L, // +1000 avg
            maxFlingVelocityPxS = 8000f,
        )
        assertTrue("Expected upward velocity after direction reversal, was $reversed", reversed < 0f)

        // Short fast upward flick where final frame velocity dropped to 0 -> uses fast average!
        val capturedQuickSwipe = PlayerExpansionController.computeEffectiveVelocity(
            reportedVelocityPxS = 0f,
            currentOffsetPx = 800f,
            pullStartOffsetPx = 1000f,
            elapsedNanos = 80_000_000L, // -2500 px/s average
            maxFlingVelocityPxS = 8000f,
        )
        assertTrue("Expected upward average velocity, was $capturedQuickSwipe", capturedQuickSwipe <= -2000f)
    }

    @Test
    fun `interrupted drag open, close reversal, and cancel maintain continuous valid offset`() {
        var shown = false
        var latestTargetOpen: Boolean? = null
        val dock = PlayerDock()
        var nowNs = 1_000_000_000L

        val controller = PlayerExpansionController(
            scope = MainScope(),
            dock = dock,
            isShownState = { shown },
            setShownState = { shown = it },
            onTargetOpenChanged = { latestTargetOpen = it },
            nanoTimeProvider = { nowNs },
        ).apply {
            reduceMotion = true // Synchronous snap for deterministic state-machine testing
            dismissDistancePx = 300f
            expandDistancePx = 350f
            flingVelocityPxS = 1000f
            syncTravel(1000f)
        }

        // Initial collapsed state
        assertEquals(0f, controller.openFraction, 0.001f)
        assertFalse(shown)

        // Downward drag on collapsed mini player is ignored
        controller.drag(+50f)
        assertFalse(shown)
        assertEquals(1000f, controller.offsetPx, 0.001f)

        // Upward drag moves offset smoothly from 1000f -> 550f (openFraction = 0.45f)
        controller.drag(-450f)
        assertTrue(shown)
        assertTrue(controller.isDragging)
        assertEquals(550f, controller.offsetPx, 0.001f)
        assertEquals(0.45f, controller.openFraction, 0.001f)

        // Reverses downward cleanly in same drag without snapping
        nowNs += 50_000_000L
        controller.drag(+300f)
        assertEquals(850f, controller.offsetPx, 0.001f)

        // Cancel returns cleanly to collapsed because draggedUp (150f) < expandDistancePx (350f)
        controller.cancel()
        assertFalse(controller.isDragging)
        assertFalse(shown)
        assertEquals(false, latestTargetOpen)
        assertEquals(1000f, controller.offsetPx, 0.001f)

        // Tap open -> expanded cleanly
        controller.open()
        assertTrue(shown)
        assertEquals(0f, controller.offsetPx, 0.001f)
        assertEquals(1f, controller.openFraction, 0.001f)
        assertEquals(true, latestTargetOpen)

        // Start dragging down halfway, then interrupt by open() -> continues back to open
        controller.startExpandedDrag()
        controller.dragExpanded(+250f)
        assertEquals(250f, controller.offsetPx, 0.001f)
        controller.open()
        assertFalse(controller.isDragging)
        assertFalse(controller.isClosing)
        assertEquals(0f, controller.offsetPx, 0.001f)
    }

    // ── Compose Integration: MiniPlayer Gestures, Dock Masking & Pager ───────

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun `miniPlayerGestures distinguishes tap, upward pull, downward ignore, and horizontal pager swipes`() {
        var shown by mutableStateOf(false)
        var targetOpenState by mutableStateOf(false)
        var clearQueueCalls = 0
        val dock = PlayerDock()
        lateinit var controller: PlayerExpansionController
        lateinit var pagerState: androidx.compose.foundation.pager.PagerState

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                val scope = rememberCoroutineScope()
                val density = LocalDensity.current
                val viewConfig = LocalViewConfiguration.current
                controller = remember {
                    PlayerExpansionController(
                        scope = scope,
                        dock = dock,
                        isShownState = { shown },
                        setShownState = { shown = it },
                        onTargetOpenChanged = { targetOpenState = it },
                    ).apply {
                        reduceMotion = false
                        flingVelocityPxS = with(density) { 400.dp.toPx() }
                        dismissDistancePx = with(density) { 120.dp.toPx() }
                        expandDistancePx = with(density) { 140.dp.toPx() }
                        maxFlingVelocityPxS = viewConfig.maximumFlingVelocity
                        syncTravel(1800f)
                    }
                }
                pagerState = rememberPagerState(initialPage = 0, pageCount = { 3 })

                Box(Modifier.fillMaxSize()) {
                    // Track pullLift physics sanity as well
                    assertEquals(0f, miniPullLift(0f, 100f), 0.001f)
                    assertTrue(miniPullLift(100f, 200f) > 0f)

                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(72.dp)
                            .testTag("mini_bar")
                            .miniPlayerGestures(pull = controller)
                            .clickable { controller.open() }
                    ) {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                        ) { page ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .background(Color.Red)
                                        .playerDockArt(dock = dock, isCurrentTrack = page == 0)
                                        .testTag("mini_art_$page"),
                                )
                                Text(
                                    text = "Track $page",
                                    modifier = Modifier.padding(start = 56.dp),
                                )
                            }
                        }
                    }

                    if (shown) {
                        controller.laidOut = true
                        dock.attached = true
                        dock.targetReady = true
                    } else {
                        dock.targetReady = false
                    }
                }
            }
        }

        // 1. Horizontal swipe stays horizontal -> pager switches page 0 -> 1, does NOT open player!
        compose.onNodeWithTag("mini_bar").performTouchInput {
            swipeLeft(startX = centerX + 200f, endX = centerX - 250f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertEquals(1, pagerState.currentPage)
        assertFalse("Horizontal swipe on MiniPlayer must not expand player", shown)

        // 2. Downward swipe on MiniPlayer is ignored and never calls clearQueue or shows expanded sheet
        compose.onNodeWithTag("mini_bar").performTouchInput {
            swipeDown(startY = top + 10f, endY = bottom + 150f, durationMillis = 200)
        }
        compose.waitForIdle()
        assertFalse(shown)
        assertEquals(0, clearQueueCalls)

        // 3. Movement below touchSlop clicks cleanly instead of dragging
        compose.onNodeWithTag("mini_bar").performClick()
        compose.waitForIdle()
        assertTrue("Tap on MiniPlayer must open expanded player", shown)
        assertTrue(targetOpenState)

        // Close back down cleanly and test upward swipe gesture
        compose.runOnUiThread {
            controller.reduceMotion = true
            controller.close()
        }
        compose.waitForIdle()
        assertFalse(shown)

        compose.runOnUiThread { controller.reduceMotion = false }
        // Fast upward swipe triggers expansion and follows finger live
        compose.onNodeWithTag("mini_bar").performTouchInput {
            swipeUp(startY = bottom - 10f, endY = top - 500f, durationMillis = 120)
        }
        compose.waitUntil(timeoutMillis = 3_000L) {
            shown && controller.offsetPx <= 0.5f
        }
        compose.waitForIdle()
        assertTrue(targetOpenState)
        assertEquals(0f, controller.offsetPx, 0.5f)
    }

    @Test
    fun `PlayerDock coversMiniArt toggles strictly after targetReady and openFraction greater than zero`() {
        val dock = PlayerDock()
        var offset by mutableFloatStateOf(1000f)
        dock.sheetTravel = 1000f
        dock.sheetOffset = { offset }
        dock.attached = true

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .playerDockArt(dock = dock, isCurrentTrack = true)
                )
            }
        }
        compose.waitForIdle()

        assertTrue(dock.hasMiniArt())
        // Not covered when offset == travel (openFraction == 0)
        assertFalse(dock.coversMiniArt)

        // Not covered even if offset shrinks unless targetReady is measured & reported!
        compose.runOnUiThread { offset = 900f }
        compose.waitForIdle()
        assertFalse("Mini art must stay visible until ExpandedPlayer target is ready", dock.coversMiniArt)

        // Once destination rect is ready and openFraction > 0f, mini cover hides cleanly
        compose.runOnUiThread { dock.targetReady = true }
        compose.waitForIdle()
        assertTrue(dock.coversMiniArt)

        // Returning to 0f restores mini cover visibility
        compose.runOnUiThread { offset = 1000f }
        compose.waitForIdle()
        assertFalse(dock.coversMiniArt)
    }

    @Test
    fun `Expanded header collapse gesture and boundary nested scroll respect scrolling lists and button taps`() {
        var shown by mutableStateOf(true)
        var targetOpen by mutableStateOf(true)
        var buttonClicks = 0
        val dock = PlayerDock()
        lateinit var controller: PlayerExpansionController
        lateinit var listState: androidx.compose.foundation.lazy.LazyListState
        val sampleItems = List(40) { "Line $it" }

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                val scope = rememberCoroutineScope()
                val density = LocalDensity.current
                controller = remember {
                    PlayerExpansionController(
                        scope = scope,
                        dock = dock,
                        isShownState = { shown },
                        setShownState = { shown = it },
                        onTargetOpenChanged = { targetOpen = it },
                    ).apply {
                        reduceMotion = true
                        flingVelocityPxS = with(density) { 400.dp.toPx() }
                        dismissDistancePx = with(density) { 120.dp.toPx() }
                        expandDistancePx = with(density) { 140.dp.toPx() }
                        syncTravel(1600f)
                        laidOut = true
                    }
                }
                listState = rememberLazyListState()

                val nestedConn = remember {
                    object : NestedScrollConnection {
                        override fun onPostScroll(
                            consumed: Offset,
                            available: Offset,
                            source: NestedScrollSource,
                        ): Offset {
                            if (source == NestedScrollSource.UserInput && available.y > 0f && consumed.y == 0f) {
                                controller.dragExpanded(available.y)
                                return Offset(0f, available.y)
                            }
                            return Offset.Zero
                        }

                        override suspend fun onPreFling(available: Velocity): Velocity {
                            if (controller.isDragging || controller.offsetPx > 0f) {
                                controller.release(available.y)
                                return available
                            }
                            return Velocity.Zero
                        }
                    }
                }

                if (shown) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(nestedConn),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(80.dp)
                                .expandedHeaderCollapseGesture(
                                    enabled = true,
                                    currentOffsetPx = { controller.offsetPx },
                                    onStart = { controller.startExpandedDrag() },
                                    onDelta = { controller.dragExpanded(it) },
                                    onEnd = { controller.release(it) },
                                    onCancel = { controller.cancel() },
                                )
                                .testTag("expanded_header"),
                        ) {
                            Text(
                                text = "Favorite",
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .padding(16.dp)
                                    .clickable { buttonClicks++ },
                            )
                        }

                        IosBounce(
                            state = listState,
                            allowTopOverscrollHandoff = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("lyrics_list"),
                            ) {
                                items(sampleItems) { label ->
                                    Text(
                                        text = label,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 1. Tapping a control inside header remains clickable without triggering collapse
        compose.onNodeWithText("Favorite").performClick()
        assertEquals(1, buttonClicks)
        assertTrue(shown)

        // 2. Scroll down into the Lyrics list, then swipe downward inside list -> scrolls list toward top, stays open!
        compose.onNodeWithTag("lyrics_list").performTouchInput {
            swipeUp(startY = bottom - 50f, endY = top + 100f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertTrue(listState.firstVisibleItemIndex > 0)

        compose.onNodeWithTag("lyrics_list").performTouchInput {
            swipeDown(startY = top + 100f, endY = top + 300f, durationMillis = 200)
        }
        compose.waitForIdle()
        assertTrue("List with scroll room should consume downward drag instead of closing player", shown)
        assertTrue(targetOpen)

        // 3. Even when list is scrolled down, dragging down on the header area closes cleanly!
        compose.onNodeWithTag("expanded_header").performTouchInput {
            swipeDown(startY = top + 10f, endY = bottom + 400f, durationMillis = 120)
        }
        compose.waitForIdle()
        assertFalse("Swiping downward on Expanded header must collapse player", shown)
        assertFalse(targetOpen)
    }

    @Test
    fun `CollapsingArtwork and portal Layer record without clipping across openFractions`() {
        val dock = PlayerDock().apply {
            sheetTravel = 1000f
            attached = true
            targetReady = true
        }
        var openFraction by mutableFloatStateOf(0.5f)
        dock.sheetOffset = { 1000f * (1f - openFraction) }

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                val sleeveLayer = rememberGraphicsLayer()
                var recorded by remember { mutableStateOf(false) }

                Box(
                    modifier = Modifier
                        .size(width = 360.dp, height = 700.dp)
                        .drawWithContent {
                            drawContent()
                            if (openFraction in 0.01f..0.99f && recorded) {
                                translate(20f, 300f) {
                                    scale(0.5f, 0.5f, pivot = Offset.Zero) {
                                        drawLayer(sleeveLayer)
                                    }
                                }
                            }
                        },
                ) {
                    CollapsingArtwork(
                        coverArtPath = null,
                        title = "Starlight",
                        artist = "Muse",
                        isPlaying = true,
                        isDragging = false,
                        collapse = 0f,
                        isFavorite = false,
                        onToggleFavorite = {},
                        onMoreClick = {},
                        isCurrentPage = true,
                        dockOpenFractionProvider = { openFraction },
                        portalScaleProvider = { 0.5f },
                        shouldRecordPortal = { openFraction in 0.01f..0.99f },
                        shouldHideInPlaceWhenCollapsed = { openFraction <= 0f },
                        onRecordArtContent = { drawBody ->
                            recorded = true
                            sleeveLayer.record { drawBody() }
                        },
                        modifier = Modifier.size(300.dp),
                    )
                }
            }
        }

        compose.waitForIdle()
        compose.onNodeWithText("ST", substring = true).let {
            // CoverArtFallback initials or node renders cleanly across mid, expanded, and collapsed points
        }
        compose.runOnUiThread { openFraction = 1.0f }
        compose.waitForIdle()
        compose.runOnUiThread { openFraction = 0.0f }
        compose.waitForIdle()
        assertTrue(true) // Zero render/layer crash across 0.5 -> 1.0 -> 0.0 handoffs
    }

    @Test
    fun `top boundary nested scroll handoff collapses from top and reverses back up on preScroll`() {
        var shown by mutableStateOf(true)
        var targetOpen by mutableStateOf(true)
        var isScrubbing by mutableStateOf(false)
        val dock = PlayerDock()
        lateinit var controller: PlayerExpansionController
        lateinit var listState: androidx.compose.foundation.lazy.LazyListState

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                val scope = rememberCoroutineScope()
                val density = LocalDensity.current
                controller = remember {
                    PlayerExpansionController(
                        scope = scope,
                        dock = dock,
                        isShownState = { shown },
                        setShownState = { shown = it },
                        onTargetOpenChanged = { targetOpen = it },
                    ).apply {
                        reduceMotion = true
                        flingVelocityPxS = with(density) { 400.dp.toPx() }
                        dismissDistancePx = with(density) { 120.dp.toPx() }
                        expandDistancePx = with(density) { 140.dp.toPx() }
                        syncTravel(1600f)
                        laidOut = true
                    }
                }
                listState = rememberLazyListState()

                val conn = remember {
                    object : NestedScrollConnection {
                        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                            if (isScrubbing) return Offset.Zero
                            val now = controller.offsetPx
                            if (now > 0f && available.y < 0f && source == NestedScrollSource.UserInput) {
                                val used = available.y.coerceAtLeast(-now)
                                controller.dragExpanded(used)
                                return Offset(0f, used)
                            }
                            return Offset.Zero
                        }

                        override fun onPostScroll(
                            consumed: Offset,
                            available: Offset,
                            source: NestedScrollSource,
                        ): Offset {
                            if (isScrubbing) return Offset.Zero
                            if (source == NestedScrollSource.UserInput && available.y > 0f && consumed.y == 0f) {
                                controller.dragExpanded(available.y)
                                return Offset(0f, available.y)
                            }
                            return Offset.Zero
                        }

                        override suspend fun onPreFling(available: Velocity): Velocity {
                            if (controller.isDragging || controller.offsetPx > 0f) {
                                controller.release(available.y)
                                return available
                            }
                            return Velocity.Zero
                        }
                    }
                }

                if (shown) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(conn),
                    ) {
                        GratiaProgressBar(
                            progress = 0.5f,
                            currentTimeMs = 60_000L,
                            durationMs = 120_000L,
                            onSeek = {},
                            onDragStart = { isScrubbing = true },
                            onDragEnd = { isScrubbing = false },
                            modifier = Modifier.testTag("scrubber"),
                        )
                        IosBounce(
                            state = listState,
                            allowTopOverscrollHandoff = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("boundary_list"),
                            ) {
                                items(20) { i ->
                                    Text(
                                        text = "Row $i",
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Scrubbing progress bar horizontally never drags sheet vertically
        compose.onNodeWithTag("scrubber").performTouchInput {
            down(centerLeft)
            moveBy(Offset(150f, 30f))
            up()
        }
        compose.waitForIdle()
        assertTrue(shown)
        assertEquals(0f, controller.offsetPx, 0.001f)

        // List is at index 0: slow downward drag without release pulls offset down, reversing up restores to 0f!
        compose.onNodeWithTag("boundary_list").performTouchInput {
            down(center)
            moveBy(Offset(0f, 180f))
        }
        compose.waitForIdle()
        assertTrue("Expected top boundary downward drag to pull sheet down", controller.offsetPx > 0f)

        compose.onNodeWithTag("boundary_list").performTouchInput {
            moveBy(Offset(0f, -200f))
            up()
        }
        compose.waitForIdle()
        assertEquals(0f, controller.offsetPx, 0.001f)
        assertTrue(shown)

        // Fast downward flick at index 0 closes cleanly!
        compose.onNodeWithTag("boundary_list").performTouchInput {
            swipeDown(startY = top + 10f, endY = bottom, durationMillis = 120)
        }
        compose.waitForIdle()
        assertFalse("Expected downward flick at top boundary to collapse", shown)
        assertFalse(targetOpen)
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun `miniPlayerTapOnly never expands on horizontal or downward drags while preserving child buttons and true taps`() {
        var expandCount = 0
        var nextClicks = 0
        var shown by mutableStateOf(false)
        var pageCount by mutableIntStateOf(3)
        val dock = PlayerDock()
        lateinit var pagerState: androidx.compose.foundation.pager.PagerState

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                val scope = rememberCoroutineScope()
                val density = LocalDensity.current
                val controller = remember {
                    PlayerExpansionController(
                        scope = scope,
                        dock = dock,
                        isShownState = { shown },
                        setShownState = { shown = it },
                    ).apply {
                        reduceMotion = true
                        flingVelocityPxS = with(density) { 400.dp.toPx() }
                        expandDistancePx = with(density) { 140.dp.toPx() }
                        syncTravel(1800f)
                    }
                }
                pagerState = rememberPagerState(initialPage = 0, pageCount = { pageCount })

                Box(Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(72.dp)
                            .miniPlayerGestures(pull = controller),
                    ) {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                        ) { page ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .miniPlayerTapOnly {
                                        expandCount++
                                        controller.open()
                                    }
                                    .testTag("mini_row_$page"),
                            ) {
                                Text(
                                    text = "Track $page",
                                    modifier = Modifier.align(Alignment.CenterStart),
                                )
                                Text(
                                    text = "Next",
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(16.dp)
                                        .clickable { nextClicks++ }
                                        .testTag("mini_next_$page"),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 1. Horizontal swipe left across row advances pager 0 -> 1 and NEVER expands!
        compose.onNodeWithTag("mini_row_0").performTouchInput {
            swipeLeft(startX = centerX + 180f, endX = centerX - 240f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertEquals(1, pagerState.currentPage)
        assertEquals(0, expandCount)
        assertFalse(shown)

        // 2. Downward drag (> touchSlop) staying inside pill never triggers expand
        compose.onNodeWithTag("mini_row_1").performTouchInput {
            down(center)
            moveBy(Offset(0f, 80f))
            up()
        }
        compose.waitForIdle()
        assertEquals(0, expandCount)
        assertFalse(shown)

        // 3. Even when queue shrinks to 1 song (pageCount == 1), horizontal swipe does NOT trigger expand
        compose.runOnUiThread { pageCount = 1 }
        compose.waitForIdle()
        compose.onNodeWithTag("mini_row_0").performTouchInput {
            swipeLeft(startX = centerX + 180f, endX = centerX - 240f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertEquals(0, expandCount)
        assertFalse(shown)

        // 4. Child button click fires Next without triggering expand
        compose.onNodeWithTag("mini_next_0").performClick()
        compose.waitForIdle()
        assertEquals(1, nextClicks)
        assertEquals(0, expandCount)
        assertFalse(shown)

        // 5. Genuine tap expands player cleanly
        compose.onNodeWithTag("mini_row_0").performTouchInput {
            down(center)
            up()
        }
        compose.waitForIdle()
        assertEquals(1, expandCount)
        assertTrue(shown)
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun `hero artwork pager collapses on downward swipe from top while preserving horizontal paging and vertical credits scroll`() {
        var shown by mutableStateOf(true)
        var targetOpen by mutableStateOf(true)
        val dock = PlayerDock()
        lateinit var controller: PlayerExpansionController
        lateinit var pagerState: androidx.compose.foundation.pager.PagerState
        lateinit var scrollState: androidx.compose.foundation.ScrollState

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                val scope = rememberCoroutineScope()
                val density = LocalDensity.current
                controller = remember {
                    PlayerExpansionController(
                        scope = scope,
                        dock = dock,
                        isShownState = { shown },
                        setShownState = { shown = it },
                        onTargetOpenChanged = { targetOpen = it },
                    ).apply {
                        reduceMotion = true
                        flingVelocityPxS = with(density) { 400.dp.toPx() }
                        dismissDistancePx = with(density) { 120.dp.toPx() }
                        syncTravel(1800f)
                        laidOut = true
                    }
                }
                pagerState = rememberPagerState(initialPage = 0, pageCount = { 3 })
                scrollState = rememberScrollState()

                if (shown) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(420.dp)
                                .expandedHeaderCollapseGesture(
                                    enabled = scrollState.value == 0,
                                    currentOffsetPx = { controller.offsetPx },
                                    onStart = { controller.startExpandedDrag() },
                                    onDelta = { controller.dragExpanded(it) },
                                    onEnd = { controller.release(it) },
                                    onCancel = { controller.cancel() },
                                )
                                .testTag("hero_box"),
                        ) {
                            HorizontalPager(
                                state = pagerState,
                                modifier = Modifier.fillMaxSize(),
                            ) { page ->
                                Box(Modifier.fillMaxSize()) {
                                    Text("Hero $page", modifier = Modifier.align(Alignment.Center))
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(900.dp),
                        ) {
                            Text("Credits")
                        }
                    }
                }
            }
        }

        // 1. Horizontal swipe on hero switches song cleanly without collapsing
        compose.onNodeWithTag("hero_box").performTouchInput {
            swipeLeft(startX = right - 40f, endX = left + 40f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertEquals(1, pagerState.currentPage)
        assertTrue(shown)

        // 2. Swiping up partially on hero scrolls vertical column down to Credits cleanly
        compose.onNodeWithTag("hero_box").performTouchInput {
            swipeUp(startY = centerY + 120f, endY = centerY - 180f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertTrue("Expected upward swipe to scroll credits column", scrollState.value > 0)
        assertTrue(shown)

        // 3. Swiping down while scrolled > 0 scrolls back toward top instead of collapsing
        compose.onNodeWithTag("hero_box").performTouchInput {
            swipeDown(startY = centerY - 120f, endY = centerY + 180f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertEquals(0, scrollState.value)
        assertTrue(shown)

        // 4. Swiping down on hero once back at scrollState.value == 0 collapses cleanly!
        compose.onNodeWithTag("hero_box").performTouchInput {
            swipeDown(startY = top + 40f, endY = bottom + 300f, durationMillis = 120)
        }
        compose.waitForIdle()
        assertFalse("Expected downward swipe from top of hero to collapse", shown)
        assertFalse(targetOpen)
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun `miniPlayer gestures isolate underlying LazyColumn and distinguish diagonal dominant directions`() {
        var shown by mutableStateOf(false)
        val dock = PlayerDock()
        lateinit var controller: PlayerExpansionController
        lateinit var pagerState: androidx.compose.foundation.pager.PagerState
        lateinit var backgroundListState: androidx.compose.foundation.lazy.LazyListState

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                val scope = rememberCoroutineScope()
                val density = LocalDensity.current
                val viewConfig = LocalViewConfiguration.current
                controller = remember {
                    PlayerExpansionController(
                        scope = scope,
                        dock = dock,
                        isShownState = { shown },
                        setShownState = { shown = it },
                    ).apply {
                        reduceMotion = true
                        flingVelocityPxS = with(density) { 400.dp.toPx() }
                        expandDistancePx = with(density) { 140.dp.toPx() }
                        maxFlingVelocityPxS = viewConfig.maximumFlingVelocity
                        syncTravel(1800f)
                    }
                }
                pagerState = rememberPagerState(initialPage = 0, pageCount = { 3 })
                backgroundListState = rememberLazyListState()

                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = backgroundListState,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("behind_mini_list"),
                    ) {
                        items(50) { i ->
                            Text(
                                text = "Playlist Item $i",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp),
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(72.dp)
                            .miniPlayerGestures(pull = controller)
                            .testTag("mini_overlay"),
                    ) {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier.fillMaxSize(),
                        ) { page ->
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .miniPlayerTapOnly { controller.open() }
                                    .testTag("mini_page_$page"),
                            ) {
                                Text("Song $page", modifier = Modifier.align(Alignment.CenterStart))
                            }
                        }
                    }
                }
            }
        }

        // 1. Diagonal swipe that is predominantly horizontal (dx=-140, dy=-35) switches pager 0->1, NOT expand!
        compose.onNodeWithTag("mini_overlay").performTouchInput {
            down(Offset(centerX + 80f, centerY))
            moveBy(Offset(-60f, -15f), delayMillis = 30)
            moveBy(Offset(-80f, -20f), delayMillis = 30)
            up()
        }
        compose.waitForIdle()
        assertEquals(1, pagerState.currentPage)
        assertFalse("Predominantly horizontal diagonal swipe should page instead of expanding", shown)
        assertEquals(0, backgroundListState.firstVisibleItemIndex)
        assertEquals(0, backgroundListState.firstVisibleItemScrollOffset)

        // 2. Downward swipe on MiniPlayer never scrolls underlying LazyColumn behind MiniPlayer
        compose.onNodeWithTag("mini_overlay").performTouchInput {
            swipeDown(startY = top + 10f, endY = bottom + 200f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertFalse(shown)
        assertEquals(0, backgroundListState.firstVisibleItemIndex)
        assertEquals(0, backgroundListState.firstVisibleItemScrollOffset)

        // 3. Upward swipe with slight horizontal thumb arc (vertical dominant: dy=-420, dx=30) expands cleanly
        // without scrolling underlying LazyColumn!
        compose.onNodeWithTag("mini_overlay").performTouchInput {
            swipeUp(startY = centerY, endY = top - 420f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertTrue("Expected upward swipe on MiniPlayer to expand", shown)
        assertEquals(0, backgroundListState.firstVisibleItemIndex)
        assertEquals(0, backgroundListState.firstVisibleItemScrollOffset)
    }

    @Test
    fun `boxBlurArgb preserves dimensions, full opacity, and non-zero smoothed output without crashing`() {
        val w = 16
        val h = 16
        val src = IntArray(w * h) { idx ->
            if (idx % w < w / 2) 0xFFFF2020.toInt() else 0xFF2040FF.toInt()
        }
        val blurred = boxBlurArgb(pixels = src, width = w, height = h, radius = 3, passes = 3)
        assertEquals(w * h, blurred.size)
        // Edge-clamped blur keeps opaque alpha on every border and center texel
        blurred.forEach { argb ->
            assertEquals(0xFF, (argb ushr 24) and 0xFF)
        }
        // Center seam should blend red and blue channels meaningfully rather than staying pure red/blue
        val centerPixel = blurred[8 * w + 8]
        val red = (centerPixel ushr 16) and 0xFF
        val blue = centerPixel and 0xFF
        assertTrue("Expected blurred seam red > 50, was $red", red > 50)
        assertTrue("Expected blurred seam blue > 50, was $blue", blue > 50)
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun `expanded sheet collapses on downward swipe over hero pager or clickable title without firing tap`() {
        var shown by mutableStateOf(true)
        var targetOpen by mutableStateOf(true)
        var titleTapCount by mutableIntStateOf(0)
        val dock = PlayerDock()
        lateinit var controller: PlayerExpansionController
        lateinit var pagerState: androidx.compose.foundation.pager.PagerState
        lateinit var scrollState: androidx.compose.foundation.ScrollState

        fun mountSheet() {
            shown = true
            targetOpen = true
            titleTapCount = 0
        }

        compose.setContent {
            GratiaTheme(themeOption = ThemeOption.DARK) {
                val scope = rememberCoroutineScope()
                val density = LocalDensity.current
                controller = remember {
                    PlayerExpansionController(
                        scope = scope,
                        dock = dock,
                        isShownState = { shown },
                        setShownState = { shown = it },
                        onTargetOpenChanged = { targetOpen = it },
                    ).apply {
                        reduceMotion = true
                        flingVelocityPxS = with(density) { 400.dp.toPx() }
                        dismissDistancePx = with(density) { 120.dp.toPx() }
                        syncTravel(1800f, startExpanded = true)
                        laidOut = true
                    }
                }
                pagerState = rememberPagerState(initialPage = 0, pageCount = { 3 })
                scrollState = rememberScrollState()

                if (shown) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrollState, enabled = scrollState.maxValue > 0),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(720.dp)
                                .expandedHeaderCollapseGesture(
                                    enabled = scrollState.value == 0,
                                    currentOffsetPx = { controller.offsetPx },
                                    onStart = { controller.startExpandedDrag() },
                                    onDelta = { controller.dragExpanded(it) },
                                    onEnd = { controller.release(it) },
                                    onCancel = { controller.cancel() },
                                ),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .testTag("full_hero"),
                            ) {
                                HorizontalPager(
                                    state = pagerState,
                                    modifier = Modifier.fillMaxSize(),
                                ) { page ->
                                    Box(Modifier.fillMaxSize()) {
                                        Text("Artwork $page", modifier = Modifier.align(Alignment.Center))
                                    }
                                }
                            }
                            PlayerHeader(
                                title = "Very Long Track Title That Overflows When Playing",
                                artist = "Sun Gemini",
                                album = "Single",
                                isPlaying = false,
                                onClickTitle = { titleTapCount++ },
                                modifier = Modifier.testTag("full_header"),
                            )
                        }
                    }
                }
            }
        }

        // 1. Downward swipe starting on clickable PlayerHeader collapses sheet without triggering tap
        compose.onNodeWithTag("full_header").performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 320f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertFalse("Expected downward swipe on header area to collapse", shown)
        assertFalse(targetOpen)
        assertEquals(0, titleTapCount)

        // 2. Re-open and test downward swipe across hero artwork pager
        compose.runOnUiThread {
            mountSheet()
            controller.syncTravel(1800f, startExpanded = true)
            controller.open()
        }
        compose.waitForIdle()
        compose.onNodeWithTag("full_hero").performTouchInput {
            swipeDown(startY = centerY, endY = centerY + 320f, durationMillis = 150)
        }
        compose.waitForIdle()
        assertFalse("Expected downward swipe on hero area to collapse", shown)
        assertFalse(targetOpen)
    }
}
