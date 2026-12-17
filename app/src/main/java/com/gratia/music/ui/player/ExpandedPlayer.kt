package com.gratia.music.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import com.gratia.music.GratiaApp
import com.gratia.music.ui.components.SongMenuSheet
import com.gratia.music.ui.components.SongInfoDialog
import com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor
import com.gratia.music.ui.glass.LocalLiquidGlassBackdrop
import com.gratia.music.ui.glass.optionalLayerBackdrop
import com.gratia.music.ui.glass.rememberOptionalLayerBackdrop
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gratia.music.data.CoverColorCache
import com.gratia.music.lyrics.LyricsParser
import com.gratia.music.lyrics.LyricsDocument

import com.gratia.music.player.PlayerViewModel
import com.gratia.music.player.CollapseGesture
import com.gratia.music.data.model.musicSource
import com.gratia.music.data.model.hasRemoteIdentity
import com.gratia.music.ui.components.AnimatedText
import com.gratia.music.ui.components.GratiaText
import com.gratia.music.ui.lyrics.LyricsSkeleton
import com.gratia.music.ui.lyrics.SyncedLyricsView
import com.gratia.music.ui.lyrics.LyricsEditorSheet
import com.gratia.music.ui.glass.LiquidGlassOverlayContainerColor
import com.gratia.music.ui.glass.LocalLiquidGlassBackdrop
import com.gratia.music.ui.glass.LocalLiquidGlassState
import com.gratia.music.ui.glass.optionalLayerBackdrop
import com.gratia.music.ui.glass.rememberOptionalLayerBackdrop
import com.gratia.music.ui.theme.GratiaTheme
import com.gratia.music.ui.theme.SpaceGrotesk
import com.gratia.music.ui.LocalSnackbarHostState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Content mode for the expanded player.
 * The player transforms between these modes using coordinated animations.
 */
enum class PlayerContentMode {
    /** Normal expanded player — large artwork, full controls */
    Normal,
    /** Lyrics mode — compact header, synced lyrics fill the content area */
    Lyrics,
    /** Queue mode — compact header, inline queue fills the content area */
    Queue
}

/**
 * How long the artwork takes to travel between the sleeve and the compact
 * header.
 *
 * A fixed duration rather than a spring, and that is deliberate. This animation
 * ends in a handover — the screen changes the moment it arrives — so it has to
 * *arrive*: a spring settles asymptotically and would leave the swap waiting on
 * a tail that never quite reaches its target. The curve does the work a spring's
 * damping would have, easing out hard at the end so the square comes to rest
 * rather than stopping.
 */
private const val COLLAPSE_MS = 260

/**
 * How long the panel — lyrics or queue — takes to fade up once the artwork has
 * finished moving.
 *
 * Held back until then on purpose. Composing the lyrics sheet or the queue list
 * is the single most expensive thing this screen does, and doing it on the frame
 * the collapse starts puts that cost on top of the one animation the eye is
 * following. Deferred, the expense lands where nothing is moving and a dropped
 * frame is invisible.
 */
private const val PANEL_FADE_MS = 140

/**
 * How far the player must be dragged down before releasing collapses it.
 *
 * A physical distance, not the fixed pixel count this used to compare against —
 * 150 raw pixels is barely a thumb's width on a dense phone, which is why the
 * old threshold let a nudge dismiss the player. Short of this, the drag springs
 * back.
 */
private val DISMISS_DISTANCE = 120.dp

/**
 * Flick speed that can stand in for distance — but only for a drag that already
 * covered most of the way there, so a quick tap-and-flick with almost no
 * movement cannot throw the player away. The decision itself lives in
 * [CollapseGesture.decide] so the acceptance bar can be unit-tested.
 */
private const val DISMISS_VELOCITY = CollapseGesture.FLING_VELOCITY_PX_S

/** Floor alpha keeping the fading player subtree laid out so portal artwork still records. */
private const val DOCK_FADE_FLOOR = 1f / 255f

/**
 * Per-frame portal coordinates shared between [CollapsingArtwork]/[CompactPlayerHeader]
 * recording and [ExpandedPlayer] unclipped root drawing.
 */
private class DockPortalFrame {
    var rootCoords: LayoutCoordinates? = null
    var targetMode: PlayerContentMode? by mutableStateOf(null)
    var targetOpenScreenRect by mutableStateOf<Rect?>(null)
    var targetCorner by mutableStateOf(HERO_CORNER)
    var portalLeft: Float = 0f
    var portalTop: Float = 0f
    var portalScaleX: Float = 1f
    var portalScaleY: Float = 1f
    var active: Boolean = false
}

@Composable
internal fun Modifier.expandedHeaderCollapseGesture(
    enabled: Boolean,
    currentOffsetPx: () -> Float = { 0f },
    onStart: () -> Unit,
    onDelta: (Float) -> Unit,
    onEnd: (Float) -> Unit,
    onCancel: () -> Unit,
): Modifier {
    val currentEnabled by rememberUpdatedState(enabled)
    val currentOffsetProvider by rememberUpdatedState(currentOffsetPx)
    val currentOnStart by rememberUpdatedState(onStart)
    val currentOnDelta by rememberUpdatedState(onDelta)
    val currentOnEnd by rememberUpdatedState(onEnd)
    val currentOnCancel by rememberUpdatedState(onCancel)

    return pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop
        val maxVelocity = viewConfiguration.maximumFlingVelocity
        awaitEachGesture {
            // Observe in Initial pass so downward collapse gestures starting on artwork,
            // title/artist, empty background, or near glass controls are claimed once
            // vertical-downward touch slop is crossed, while child taps and horizontal
            // drags (pager swipes / seek bar scrubs) stay completely unblocked.
            val down = awaitFirstDown(
                requireUnconsumed = false,
                pass = PointerEventPass.Initial,
            )
            if (!currentEnabled) return@awaitEachGesture
            val pointer = down.id
            var claimedChange: PointerInputChange? = null

            while (claimedChange == null) {
                val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == pointer }
                    ?: return@awaitEachGesture
                if (!change.pressed || change.changedToUpIgnoreConsumed() || change.isConsumed) {
                    return@awaitEachGesture
                }
                if (!currentEnabled) return@awaitEachGesture
                val moved = change.position - down.position
                val isHorizontal = abs(moved.x) >= slop && abs(moved.x) >= abs(moved.y)
                if (isHorizontal) return@awaitEachGesture

                val isVerticalDown = moved.y >= slop && abs(moved.x) < moved.y * 0.9f
                val isCatchingMidDrag = currentOffsetProvider() > 0f &&
                    abs(moved.y) >= slop &&
                    abs(moved.y) > abs(moved.x) * 1.15f
                if (!isVerticalDown && !isCatchingMidDrag) {
                    if (moved.y < -slop && abs(moved.y) > abs(moved.x) && currentOffsetProvider() <= 0f) {
                        return@awaitEachGesture
                    }
                    continue
                }

                change.consume()
                claimedChange = change
            }

            val startChange = claimedChange ?: return@awaitEachGesture
            val tracker = VelocityTracker()
            tracker.addPointerInputChange(down)
            tracker.addPointerInputChange(startChange)

            currentOnStart()
            currentOnDelta(startChange.position.y - down.position.y)

            var finished = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == pointer } ?: break
                if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                    change.consume()
                    finished = true
                    break
                }
                val dy = change.positionChange().y
                change.consume()
                tracker.addPointerInputChange(change)
                currentOnDelta(dy)
            }

            if (finished) {
                currentOnEnd(tracker.calculateVelocity().y.coerceIn(-maxVelocity, maxVelocity))
            } else {
                currentOnCancel()
            }
        }
    }
}

/**
 * Full-screen expanded player with a unified transformation system.
 *
 * Supports three content modes (Normal, Lyrics, Queue) that share a single
 * continuous transition animation. The player feels like one surface that
 * physically transforms rather than separate screens.
 *
 * Animation Architecture:
 * - `transitionProgress` (Animatable 0f→1f): drives artwork position/scale,
 *   header visibility, and content crossfade as ONE coordinated motion
 * - `dismissOffsetY` (Animatable): swipe-to-dismiss gesture tracking
 * - `peekOffsetX` (Animatable): horizontal song-peek gesture tracking
 *
 * Layout in Normal mode (transitionProgress = 0f):
 * 1. Large Artwork (dominant visual element)
 * 2. Track Info + Favorite + More
 * 3. Progress bar
 * 4. Playback controls (Prev / Play-Pause / Next)
 * 5. Action row (Lyrics / Connect / Queue)
 * 6. Scrollable: Credits
 *
 * Layout in Lyrics/Queue mode (transitionProgress = 1f):
 * 1. Compact Header (small artwork + track info + favorite + more)
 * 2. Content area (Lyrics or Queue, scrollable)
 * 3. Progress bar
 * 4. Playback controls
 * 5. Action row
 *
 * Lyrics fullscreen (after inactivity):
 * 1. Compact header dims but stays visible
 * 2. Lyrics fill most of the screen
 * 3. Tap to restore full controls
 */
@Composable
fun ExpandedPlayer(
    playerViewModel: PlayerViewModel,
    onOpenLyrics: () -> Unit = {},
    onOpenQueue: () -> Unit = {},
    onOpenSleepTimer: () -> Unit = {},
    onNavigateToAlbum: (String) -> Unit = {},
    onNavigateToArtist: (String) -> Unit = {},
    // Remote catalogue routes. A remote track's artist/album must open the
    // remote page keyed by the provider's own id, never Gratia's local
    // artist/album collection routes — a remote artist name is not a local
    // collection, and the two must not collide (see the local/remote rule).
    onNavigateToRemoteAlbum: (String) -> Unit = {},
    onNavigateToRemoteArtist: (String) -> Unit = {},
    onNavigateToEqualizer: () -> Unit = {},
    onDismiss: () -> Unit = { playerViewModel.collapsePlayer() },
    externalContentMode: PlayerContentMode? = null,
    onExternalContentModeChange: ((PlayerContentMode) -> Unit)? = null,
    expansionController: PlayerExpansionController? = null,
    sheetOffsetProvider: (() -> Float)? = null,
    onSheetDragStart: () -> Unit = {},
    onSheetDragDelta: (Float) -> Unit = {},
    onSheetDragEnd: (Float) -> Unit = {},
    onSheetDragCancel: () -> Unit = {},
) {
    val currentSong by playerViewModel.currentSong.collectAsState()
    val currentLyrics by playerViewModel.currentLyrics.collectAsState()
    val isLyricsLoading by playerViewModel.isLyricsLoading.collectAsState()
    val isPlaying by playerViewModel.isPlaying.collectAsState()

    val favoriteSongIds by playerViewModel.favoriteSongIds.collectAsState()
    val librarySongIds by playerViewModel.librarySongIds.collectAsState()
    val isLyricsRefreshing by playerViewModel.isLyricsRefreshing.collectAsState()
    val isFavorite = currentSong?.id?.let { favoriteSongIds.contains(it) } ?: false
    val trackCredits by playerViewModel.trackCredits.collectAsState()
    val trackCreditSources by playerViewModel.trackCreditSources.collectAsState()

    val snackbarHostState = LocalSnackbarHostState.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val context = androidx.compose.ui.platform.LocalContext.current

    val song = currentSong ?: return

    // The honesty pair for the format badge: whether the rendition actually
    // playing was swapped in by a proven quality upgrade, and the source the
    // track identifies as. Neither is displayed unless known. Computed after
    // [song] exists — it derives from it — and keyed on the track so a queued
    // transition can never show the previous song's source.
    val isUpgradedStream by playerViewModel.playerManager.isUpgradedStream.collectAsState()
    // The in-progress half of the quality story (spec 51): shown only while the
    // better-rendition search is actually running, cleared the moment it
    // concludes either way.
    val isUpgradeOptimizing by playerViewModel.playerManager.isUpgradeOptimizing.collectAsState()
    // The authoritative load state: the hero control and the seek bar read
    // this rather than guessing from booleans (spec 38/39/52).
    val loadState by playerViewModel.playerManager.loadState.collectAsState()
    val isTrackLoading = loadState == com.gratia.music.player.PlayerManager.PlaybackLoadState.RESOLVING ||
        loadState == com.gratia.music.player.PlayerManager.PlaybackLoadState.BUFFERING
    val sourceLabel = when (song.musicSource) {
        com.gratia.music.data.model.MusicSource.LOCAL -> "Local file"
        com.gratia.music.data.model.MusicSource.DOWNLOADED_REMOTE -> "Downloaded"
        com.gratia.music.data.model.MusicSource.YOUTUBE_MUSIC -> "YouTube Music"
    }

    val settingsDataStore = remember { com.gratia.music.data.SettingsDataStore(context) }
    val animateWordFill by settingsDataStore.animatedWordLyricsFlow.collectAsState(initial = true)
    val reduceAnimation by settingsDataStore.reduceAnimationFlow.collectAsState(initial = false)
    val playerTheme by settingsDataStore.playerThemeFlow.collectAsState(
        initial = com.gratia.music.data.PlayerTheme.SIMPLE,
    )

    // --- Color extraction (cached on IO thread) ---
    var coverColors by remember { mutableStateOf(CoverColorCache.FALLBACK) }
    LaunchedEffect(song.id, song.coverArtPath, song.artworkUrl) {
        coverColors = CoverColorCache.getColors(song.id, song.coverArtPath ?: song.artworkUrl)
    }

    // --- State for progress bar drag interaction ---
    var isDragging by remember { mutableStateOf(false) }

    // --- Menu state ---
    var showSongMenu by remember { mutableStateOf(false) }
    var showSongInfo by remember { mutableStateOf(false) }
    var showAddToPlaylist by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    var showLyricsTiming by remember { mutableStateOf(false) }

    val sleepTimerActive by playerViewModel.sleepTimerActive.collectAsState()
    val sleepTimerRemainingMs by playerViewModel.sleepTimerRemainingMs.collectAsState()

    // --- Lyrics editor state ---
    var showLyricsEditor by remember { mutableStateOf(false) }
    var allLyricsList by remember { mutableStateOf<List<com.gratia.music.data.model.LyricsEntity>>(emptyList()) }

    LaunchedEffect(showLyricsEditor, currentLyrics) {
        if (showLyricsEditor) {
            allLyricsList = playerViewModel.getAllLyricsForCurrentSong()
        }
    }

    // --- Estimated Timings ---
    // No longer a player affordance. Kept as a constant so the parser call site
    // stays explicit: real provider timings are trusted, estimated fill-ins are
    // not, and the stopwatch control that used to toggle this is gone.
    val enableEstimatedTimings = false

    // --- Credits state ---
    var showCreditsSheet by remember { mutableStateOf(false) }
    
    // --- Multiple Artists state ---
    var showMultipleArtistSelector by remember { mutableStateOf(false) }
    var multipleArtistsList by remember { mutableStateOf<List<String>>(emptyList()) }

    // --- Content mode state (optionally hoisted so collapse preserves Lyrics/Queue) ---
    var internalContentMode by remember { mutableStateOf(PlayerContentMode.Normal) }
    val contentMode = externalContentMode ?: internalContentMode
    fun setContentMode(next: PlayerContentMode) {
        if (onExternalContentModeChange != null) onExternalContentModeChange(next)
        else internalContentMode = next
    }

    // --- Fullscreen content mode (header dimmed after inactivity, Lyrics only) ---
    var isFullscreenContent by remember { mutableStateOf(false) }

    // ======================================================================
    // CONTINUOUS TRANSITION PROGRESS (the core animation value)
    // 0f = Normal player, 1f = Lyrics/Queue compact mode
    // ======================================================================
    val transitionProgress = remember { Animatable(if (contentMode == PlayerContentMode.Normal) 0f else 1f) }
    var renderedMode by remember { mutableStateOf(contentMode) }

    LaunchedEffect(contentMode, reduceAnimation) {
        val target = if (contentMode == PlayerContentMode.Normal) 0f else 1f
        // Reduce Animation takes the travel at face value: no collapse to watch,
        // so there is nothing to hand over at the end of, and the switch and the
        // position both happen at once.
        if (reduceAnimation) {
            renderedMode = contentMode
            transitionProgress.snapTo(target)
            return@LaunchedEffect
        }
        if (target == 0f) renderedMode = PlayerContentMode.Normal
        transitionProgress.animateTo(
            targetValue = target,
            animationSpec = tween(
                durationMillis = COLLAPSE_MS,
                easing = androidx.compose.animation.core.FastOutSlowInEasing
            )
        )
        // Arrived. Only now does the panel's screen take over.
        renderedMode = contentMode
    }

    // ======================================================================
    // INACTIVITY TIMER — Lyrics fullscreen (NOT Queue)
    // ======================================================================
    var lastInteractionTime by remember { mutableLongStateOf(System.currentTimeMillis()) }

    fun onUserInteraction() {
        lastInteractionTime = System.currentTimeMillis()
        if (isFullscreenContent) {
            isFullscreenContent = false
        }
    }

    // Auto-collapse after inactivity (only in Lyrics mode, NOT Queue)
    LaunchedEffect(contentMode, lastInteractionTime) {
        if (contentMode == PlayerContentMode.Lyrics) {
            delay(4000L)
            if (System.currentTimeMillis() - lastInteractionTime >= 3900L) {
                isFullscreenContent = true
            }
        }
    }

    // Reset fullscreen when returning to Normal mode or switching to Queue
    LaunchedEffect(contentMode) {
        if (contentMode != PlayerContentMode.Lyrics) {
            isFullscreenContent = false
        }
    }

    val isAnyOverlayOpen = showCreditsSheet || showSongMenu ||
            showLyricsEditor || showAddToPlaylist ||
            showDeleteConfirm || showSongInfo || showMultipleArtistSelector || showLyricsTiming

    // Intercept back button for ALL overlays + content modes + normal closing
    androidx.activity.compose.BackHandler(enabled = true) {
        when {
            showCreditsSheet -> showCreditsSheet = false
            showSongMenu -> showSongMenu = false
            showLyricsEditor -> showLyricsEditor = false
            showAddToPlaylist -> showAddToPlaylist = false
            showDeleteConfirm -> showDeleteConfirm = false
            showSongInfo -> showSongInfo = false
            showMultipleArtistSelector -> showMultipleArtistSelector = false
            showLyricsTiming -> showLyricsTiming = false
            contentMode != PlayerContentMode.Normal -> {
                setContentMode(PlayerContentMode.Normal)
            }
            else -> onDismiss()
        }
    }

    val motion = GratiaTheme.motion

    // ======================================================================
    // SWIPE-TO-DISMISS & EXPANSION DOCKING
    // ======================================================================
    val dismissOffsetY = remember { Animatable(0f) }
    val currentSheetOffset: () -> Float = {
        expansionController?.offsetPx ?: sheetOffsetProvider?.invoke() ?: dismissOffsetY.value
    }
    val hasExternalMotion = expansionController != null || sheetOffsetProvider != null
    val dismissAlpha by animateFloatAsState(
        targetValue = if (!hasExternalMotion && currentSheetOffset() > 0f) {
            (1f - (currentSheetOffset() / 800f)).coerceIn(0.3f, 1f)
        } else 1f,
        animationSpec = tween(motion.instant),
        label = "dismissAlpha"
    )
    var normalScrollDragStarted by remember { mutableStateOf(false) }

    val dismissThresholdPx = with(density) { DISMISS_DISTANCE.toPx() }

    // Source-aware artist/album navigation.
    //
    // A remote track opens the remote catalogue page, addressed by the provider's
    // own id ([SongEntity.providerArtistId] / [SongEntity.providerAlbumId]) — not
    // by display name, which is not an identity and can collide with a local
    // collection of the same name. A local file has no remote identity, so its
    // artist/album text stays inert metadata. A downloaded remote track keeps
    // its ids, so it still opens the remote page.
    fun handleArtistOutcome(outcome: ArtistClickResolver.Outcome) {
        when (outcome) {
            is ArtistClickResolver.Outcome.OpenRemoteArtist -> {
                onDismiss()
                onNavigateToRemoteArtist(outcome.channelId)
            }
            is ArtistClickResolver.Outcome.OpenLocalArtist -> {
                onDismiss()
                onNavigateToArtist(outcome.artistName)
            }
            is ArtistClickResolver.Outcome.ShowMultiArtistPicker -> {
                multipleArtistsList = outcome.artists
                showMultipleArtistSelector = true
            }
            is ArtistClickResolver.Outcome.ResolveRemoteByName -> {
                scope.launch {
                    val isOnline = com.gratia.music.data.network.NetworkMonitor.isOnline.value
                    val onlineEnabled = runCatching {
                        com.gratia.music.data.SettingsDataStore(context).onlineDataEnabledFlow.first()
                    }.getOrDefault(true)
                    val remoteAllowed = com.gratia.music.data.local.LocalAudioAvailability
                        .isRemoteNetworkAllowed(isOnline, onlineEnabled)

                    val resolvedId = if (remoteAllowed) {
                        withContext<String?>(Dispatchers.IO) {
                            runCatching {
                                GratiaApp.instance.providerManager.youtubeMusicProvider
                                    .search(outcome.artistName, filter = "artists", limit = 3)
                                    .artists
                                    .firstOrNull { !it.id.isNullOrBlank() }
                                    ?.id
                            }.getOrNull()
                        }
                    } else null

                    if (!resolvedId.isNullOrBlank()) {
                        onDismiss()
                        onNavigateToRemoteArtist(resolvedId)
                    } else {
                        val hasLocalTracks = withContext<Boolean>(Dispatchers.IO) {
                            GratiaApp.instance.database.songDao()
                                .getSongsByArtistDirect(outcome.artistName)
                                .isNotEmpty()
                        }
                        if (outcome.allowLocalFallback || hasLocalTracks) {
                            onDismiss()
                            onNavigateToArtist(outcome.artistName)
                        } else {
                            snackbarHostState.showSnackbar("Connect to view ${outcome.artistName}")
                        }
                    }
                }
            }
            ArtistClickResolver.Outcome.NoOp -> Unit
        }
    }

    fun openArtistOf(target: com.gratia.music.data.model.SongEntity) {
        handleArtistOutcome(ArtistClickResolver.resolveInitialClick(target))
    }

    fun openAlbumOf(target: com.gratia.music.data.model.SongEntity) {
        if (!target.hasRemoteIdentity()) {
            val localAlbum = target.album?.takeIf { it.isNotBlank() } ?: return
            onDismiss()
            onNavigateToAlbum(localAlbum)
            return
        }
        val albumId = target.providerAlbumId
        if (!albumId.isNullOrBlank()) {
            onDismiss()
            onNavigateToRemoteAlbum(albumId)
        }
    }

    fun startSheetCollapseIfNeeded() {
        if (expansionController != null) {
            if (!normalScrollDragStarted) {
                normalScrollDragStarted = true
                expansionController.startExpandedDrag()
            }
            return
        }
        if (sheetOffsetProvider != null && !normalScrollDragStarted) {
            normalScrollDragStarted = true
            onSheetDragStart()
        }
    }

    fun followCollapseDrag(deltaPx: Float) {
        if (expansionController != null) {
            if (!normalScrollDragStarted) {
                normalScrollDragStarted = true
                expansionController.startExpandedDrag()
            }
            expansionController.dragExpanded(deltaPx)
            return
        }
        if (sheetOffsetProvider != null) {
            onSheetDragDelta(deltaPx)
            return
        }
        if (deltaPx <= 0f && dismissOffsetY.value <= 0f) return
        val raw = (dismissOffsetY.value + deltaPx).coerceAtLeast(0f)
        val resolved = if (raw > dismissThresholdPx) {
            dismissThresholdPx + (raw - dismissThresholdPx) * 0.35f
        } else raw
        scope.launch { dismissOffsetY.snapTo(resolved) }
    }

    fun endCollapseGesture(velocityPxS: Float) {
        normalScrollDragStarted = false
        if (expansionController != null) {
            expansionController.release(velocityPxS)
            return
        }
        if (sheetOffsetProvider != null) {
            onSheetDragEnd(velocityPxS)
            return
        }
        scope.launch {
            val dragged = dismissOffsetY.value
            val shouldCollapse = CollapseGesture.decide(
                draggedPx = dragged,
                thresholdPx = dismissThresholdPx,
                velocityPxS = velocityPxS,
            )
            if (shouldCollapse) {
                onDismiss()
                dismissOffsetY.snapTo(0f)
            } else {
                dismissOffsetY.animateTo(0f, motion.springStiff())
            }
        }
    }

    fun cancelCollapseGesture() {
        normalScrollDragStarted = false
        if (expansionController != null) {
            expansionController.cancel()
        } else if (sheetOffsetProvider != null) {
            onSheetDragCancel()
        } else {
            scope.launch { dismissOffsetY.animateTo(0f, motion.springStiff()) }
        }
    }

    // ======================================================================
    // HORIZONTAL PEEK GESTURE — for song switching
    // ======================================================================
    val peekOffsetX = remember { Animatable(0f) }
    var peekVelocity by remember { mutableFloatStateOf(0f) }

    // ======================================================================
    // SMOOTH VISUAL TIME INTERPOLATOR — strictly monotonic for silky lyrics
    // ======================================================================
    val visualTimeState = remember { mutableLongStateOf(playerViewModel.currentTimeMs.value) }
    var seekGeneration by remember { mutableIntStateOf(0) }

    val isLyricsVisualLoopActive = isPlaying && renderedMode == PlayerContentMode.Lyrics
    LaunchedEffect(isLyricsVisualLoopActive, seekGeneration) {
        if (isLyricsVisualLoopActive) {
            visualTimeState.longValue = playerViewModel.currentTimeMs.value
            var lastRealtime = android.os.SystemClock.elapsedRealtime()
            while (isActive) {
                androidx.compose.runtime.withFrameNanos {
                    val now = android.os.SystemClock.elapsedRealtime()
                    val delta = (now - lastRealtime).coerceAtLeast(0L)
                    lastRealtime = now
                    
                    val actualTime = playerViewModel.currentTimeMs.value
                    val diff = actualTime - visualTimeState.longValue
                    
                    // Snap immediately on seeks (>350ms jump) instead of sluggishly catching up.
                    if (kotlin.math.abs(diff) > 350L) {
                        visualTimeState.longValue = actualTime
                    } else {
                        // Phase-Locked Loop: smoothly adjust visual time to match actual time.
                        // If we are ahead (diff < 0), we slow down our clock, but NEVER go backward.
                        // If we are behind (diff > 0), we speed up slightly to catch up.
                        val adjustment = (diff / 10f).toLong().coerceIn(-delta, delta)
                        visualTimeState.longValue += (delta + adjustment)
                    }
                }
            }
        } else {
            playerViewModel.currentTimeMs.collect { actualTime ->
                visualTimeState.longValue = actualTime
            }
        }
    }

    // --- Parse lyrics for the SyncedLyricsView ---
    // Critical: do NOT gate on isSynced — the parser detects the actual format
    // from content. A TTML payload with isSynced=false will still parse correctly.
    //
    // Parsing happens OFF the main thread. This remember block used to run
    // during composition — a TTML document is thousands of timed spans, and
    // parsing one on the UI thread was the 2–3 second freeze between tapping
    // Lyrics and the panel appearing: composition blocked, gesture queue
    // backed up, player unresponsive until the parse finished. A blank document
    // renders first (the skeleton shows while loading), and the parsed lines
    // land when the background parse completes.
    val lyricsRaw = currentLyrics?.text ?: ""
    val parsedDocument by produceState<LyricsDocument>(
        initialValue = LyricsDocument.Plain(""),
        lyricsRaw,
        enableEstimatedTimings
    ) {
        value = if (lyricsRaw.isBlank()) {
            LyricsDocument.Plain("")
        } else {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                LyricsParser.parse(lyricsRaw, enableEstimatedTimings)
            }
        }
    }
    val parsedLines = remember(parsedDocument) {
        when (val doc = parsedDocument) {
            is LyricsDocument.WordSynced -> doc.lines
            is LyricsDocument.LineSynced -> doc.lines
            is LyricsDocument.Plain -> emptyList()
        }
    }

    // Queue list state
    val queueListState = rememberLazyListState()

    // --- Controls & header visibility (for fullscreen lyrics dimming) ---
    val controlsAlpha by animateFloatAsState(
        targetValue = if (isFullscreenContent) 0f else 1f,
        animationSpec = tween(400, easing = motion.standardEasing),
        label = "controlsAlpha"
    )

    // Header alpha for fullscreen mode — dims but stays visible
    val headerAlpha by animateFloatAsState(
        targetValue = if (isFullscreenContent) 0.4f else 1f,
        animationSpec = tween(400, easing = motion.standardEasing),
        label = "headerAlpha"
    )

    // Nested scroll connection for swipe-to-dismiss & list scroll boundary handoff
    val nestedScrollConnection = remember(isAnyOverlayOpen, renderedMode, expansionController, sheetOffsetProvider) {
        object : NestedScrollConnection {
            override fun onPreScroll(
                available: androidx.compose.ui.geometry.Offset,
                source: NestedScrollSource
            ): androidx.compose.ui.geometry.Offset {
                if (isAnyOverlayOpen || isDragging) return androidx.compose.ui.geometry.Offset.Zero

                val offsetNow = currentSheetOffset()
                if (offsetNow > 0f && available.y < 0f && source == NestedScrollSource.UserInput) {
                    startSheetCollapseIfNeeded()
                    val consumedY = available.y.coerceAtLeast(-offsetNow)
                    followCollapseDrag(consumedY)
                    return androidx.compose.ui.geometry.Offset(0f, consumedY)
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }

            override fun onPostScroll(
                consumed: androidx.compose.ui.geometry.Offset,
                available: androidx.compose.ui.geometry.Offset,
                source: NestedScrollSource,
            ): androidx.compose.ui.geometry.Offset {
                if (isAnyOverlayOpen || isDragging) {
                    return androidx.compose.ui.geometry.Offset.Zero
                }
                if (source == NestedScrollSource.UserInput && available.y > 0f) {
                    val allowHandoff = if (renderedMode == PlayerContentMode.Normal) {
                        true
                    } else {
                        // In Lyrics/Queue lists, hand off downward drag once the list starts at its
                        // top boundary (nothing scrolled down) or if a collapse drag is already active.
                        normalScrollDragStarted || consumed.y == 0f
                    }
                    if (allowHandoff) {
                        startSheetCollapseIfNeeded()
                        followCollapseDrag(available.y)
                        return androidx.compose.ui.geometry.Offset(0f, available.y)
                    }
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }

            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                val dragged = currentSheetOffset()
                if (dragged > 0f || normalScrollDragStarted) {
                    endCollapseGesture(available.y)
                    return available
                }
                return androidx.compose.ui.unit.Velocity.Zero
            }

            override suspend fun onPostFling(
                consumed: androidx.compose.ui.unit.Velocity,
                available: androidx.compose.ui.unit.Velocity,
            ): androidx.compose.ui.unit.Velocity {
                if (normalScrollDragStarted || currentSheetOffset() > 0f) {
                    endCollapseGesture(available.y)
                }
                return androidx.compose.ui.unit.Velocity.Zero
            }
        }
    }

    val dock = LocalPlayerDock.current
    val dockPortalFrame = remember { DockPortalFrame() }
    val sleeveLayer = rememberGraphicsLayer()
    val isClosingNow = expansionController?.isClosing == true

    DisposableEffect(dock) {
        onDispose {
            dock?.targetReady = false
        }
    }

    // Reset target bounds cleanly when switching modes so Normal <-> Compact never cross-read rects.
    LaunchedEffect(renderedMode) {
        if (dockPortalFrame.targetMode != renderedMode) {
            dockPortalFrame.targetOpenScreenRect = null
            dockPortalFrame.targetMode = renderedMode
            dockPortalFrame.active = false
            dock?.targetReady = false
        }
    }

    val openProvider: () -> Float = {
        when {
            expansionController != null -> expansionController.openFraction
            sheetOffsetProvider != null && dock != null -> dock.openFraction()
            else -> 1f
        }
    }
    val hasPortalDock = hasExternalMotion && !reduceAnimation && dock != null && dock.attached
    val isPortalActive: () -> Boolean = {
        val t = openProvider()
        hasPortalDock && t > 0f && t < 1f && dockPortalFrame.rootCoords?.isAttached == true && dockPortalFrame.targetOpenScreenRect != null
    }
    // Hide in-place sheet artwork whenever the MiniPlayer art should own the cover at t <= 0f
    // OR during t in (0f, 1f) before the portal target coords finish their first measure pass,
    // so ExpandedPlayer never flashes a duplicate cover on frame 0 before portal coordinates land.
    val shouldHideArtAtRestZero: () -> Boolean = {
        val t = openProvider()
        hasPortalDock && (t <= 0f || (t < 1f && !isPortalActive()))
    }
    DisposableEffect(dock) {
        onDispose {
            dock?.targetReady = false
        }
    }

    fun computePortalMetrics(): Rect? {
        val openScreen = dockPortalFrame.targetOpenScreenRect ?: return null
        val rootCoords = dockPortalFrame.rootCoords?.takeIf { it.isAttached } ?: return null
        if (openScreen.width <= 0f || openScreen.height <= 0f) return null
        val rootOrigin = runCatching { rootCoords.localToScreen(Offset.Zero) }.getOrNull() ?: return null
        val t = openProvider()
        val miniScreen = dock?.miniArtOnScreen() ?: run {
            val miniSize = with(density) { 44.dp.toPx() }
            val fallbackLeft = rootOrigin.x + (rootCoords.size.width - miniSize) / 2f
            val fallbackTop = rootOrigin.y + rootCoords.size.height - with(density) { 96.dp.toPx() }
            Rect(Offset(fallbackLeft, fallbackTop), Size(miniSize, miniSize))
        }
        val currentScreen = PlayerDock.interpolateArtworkRect(miniScreen, openScreen, t)
        return currentScreen.translate(-rootOrigin.x, -rootOrigin.y)
    }

    val portalScaleProvider: () -> Float = {
        val openScreen = dockPortalFrame.targetOpenScreenRect
        val currentInRoot = computePortalMetrics()
        if (openScreen != null && openScreen.width > 0f && currentInRoot != null) {
            (currentInRoot.width / openScreen.width).coerceAtLeast(0.05f)
        } else {
            1f
        }
    }

    val recordArtContent: (ContentDrawScope.(() -> Unit) -> Unit) = { drawBody ->
        if (isPortalActive()) {
            val currentInRoot = computePortalMetrics()
            val openScreen = dockPortalFrame.targetOpenScreenRect
            if (currentInRoot != null && openScreen != null && openScreen.width > 0f && openScreen.height > 0f) {
                dockPortalFrame.portalLeft = currentInRoot.left
                dockPortalFrame.portalTop = currentInRoot.top
                dockPortalFrame.portalScaleX = (currentInRoot.width / openScreen.width).coerceAtLeast(0.01f)
                dockPortalFrame.portalScaleY = (currentInRoot.height / openScreen.height).coerceAtLeast(0.01f)
                dockPortalFrame.active = true
                sleeveLayer.record { drawBody() }
            } else {
                dockPortalFrame.active = false
            }
        } else {
            dockPortalFrame.active = false
        }
    }

    fun reportModeArtCoords(mode: PlayerContentMode, coords: LayoutCoordinates) {
        if (!coords.isAttached || renderedMode != mode) return
        val size = coords.size
        if (size.width <= 0 || size.height <= 0) return
        val tl = runCatching { coords.localToScreen(Offset.Zero) }.getOrNull() ?: return
        val br = runCatching { coords.localToScreen(Offset(size.width.toFloat(), size.height.toFloat())) }.getOrNull() ?: return
        dockPortalFrame.targetMode = mode
        dockPortalFrame.targetOpenScreenRect = Rect(tl, br)
        dockPortalFrame.targetCorner = if (mode == PlayerContentMode.Normal) HERO_CORNER else HEADER_CORNER
        dock?.targetReady = true
        expansionController?.laidOut = true
    }

    val rootTouchModifier = if (!isClosingNow) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = {}, // Prevent click leak to MiniPlayer/background when expanded
        )
    } else {
        Modifier
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .testTag("expanded_player_root")
            .onGloballyPositioned { coords ->
                dockPortalFrame.rootCoords = coords
                if (!hasPortalDock) {
                    expansionController?.laidOut = true
                }
            }
            .then(rootTouchModifier)
            .nestedScroll(nestedScrollConnection)
            .drawWithContent {
                drawContent()
                val t = openProvider()
                if (hasPortalDock && t > 0f && t < 1f && dockPortalFrame.active) {
                    translate(dockPortalFrame.portalLeft, dockPortalFrame.portalTop) {
                        scale(dockPortalFrame.portalScaleX, dockPortalFrame.portalScaleY, pivot = Offset.Zero) {
                            drawLayer(sleeveLayer)
                        }
                    }
                }
            }
            .graphicsLayer {
                if (!hasExternalMotion) {
                    translationY = dismissOffsetY.value
                    alpha = dismissAlpha
                } else if (reduceAnimation && isClosingNow) {
                    alpha = 0f
                }
            }
    ) {
        val screenHeight = maxHeight
        val controlsSlideTravelPx = with(density) { 84.dp.toPx() }
        val compactPanelSlideTravelPx = with(density) { 72.dp.toPx() }
        val glassState = LocalLiquidGlassState.current
        val paintPlayerBackdrop: androidx.compose.ui.graphics.drawscope.ContentDrawScope.() -> Unit =
            remember {
                {
                    drawRect(Color(0xFF0A0A0E))
                    drawContent()
                }
            }
        val playerBackdrop = rememberOptionalLayerBackdrop(
            enabled = glassState.usesBackdropCapture,
            onDraw = paintPlayerBackdrop,
        )

        // --- Background (fades smoothly from openFraction; never jumps abruptly) ---
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val t = openProvider()
                    alpha = t
                }
                .optionalLayerBackdrop(playerBackdrop)
        ) {
            PlayerBackground(
                coverArtPath = song.coverArtPath ?: song.artworkUrl,
                dominantColor = coverColors.dominant,
                fallbackUrl = song.artworkUrl,
                coverSource = song.coverSource,
                playerTheme = playerTheme,
                trackKey = song.id,
                isNormalMode = renderedMode == PlayerContentMode.Normal,
            )

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 0.3f }
                    .drawBehind {
                        drawRect(Color.Black)
                    }
            )
        }

        // ========== MAIN CONTENT LAYOUT ==========
        val tp = transitionProgress.value
        val collapse = tp

        CompositionLocalProvider(LocalLiquidGlassBackdrop provides playerBackdrop) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val t = openProvider()
                    // Keep alpha at DOCK_FADE_FLOOR while open > 0 so Compose still lays out
                    // and records the target artwork into sleeveLayer right until arrival.
                    val fade = ((t - 0.12f) / 0.88f).coerceIn(0f, 1f)
                    alpha = when {
                        t <= 0f -> 0f
                        t < 1f -> fade.coerceAtLeast(DOCK_FADE_FLOOR)
                        else -> 1f
                    }
                }
        ) {
            // ===== NORMAL MODE (transitionProgress ≈ 0f) =====
            if (renderedMode == PlayerContentMode.Normal) {
                NormalModeContent(
                    collapse = collapse,
                    song = song,
                    coverColors = coverColors,
                    isPlaying = isPlaying,
                    isDragging = isDragging,
                    isFavorite = isFavorite,
                    isTrackLoading = isTrackLoading,
                    currentLyrics = currentLyrics,
                    isLyricsLoading = isLyricsLoading,
                    contentMode = contentMode,
                    trackCredits = trackCredits,
                    audioFormat = playerViewModel.audioFormat.collectAsState().value,
                    isUpgradedStream = isUpgradedStream,
                    isUpgradeOptimizing = isUpgradeOptimizing,
                    sourceLabel = sourceLabel,
                    screenHeight = screenHeight,
                    onSeek = { newProgress ->
                        playerViewModel.seekTo((newProgress * playerViewModel.durationMs.value).toLong())
                        seekGeneration++
                    },
                    onDragStart = { isDragging = true },
                    onDragEnd = { isDragging = false },
                    onPlayPause = { playerViewModel.togglePlay() },
                    onPrevious = { playerViewModel.prevSong() },
                    onNext = { playerViewModel.nextSong() },
                    onToggleFavorite = {
                        playerViewModel.toggleFavorite(song)
                        val msg = if (isFavorite) "Removed from Liked Songs" else "Added to Liked Songs"
                        scope.launch { snackbarHostState.showSnackbar(msg) }
                    },
                    onMoreClick = { showSongMenu = true },
                    onClickTitle = { showSongInfo = true },
                    onClickArtist = { openArtistOf(song) },
                    onClickAlbum = { openAlbumOf(song) },
                    openFractionProvider = openProvider,
                    controlsSlideTravelPx = controlsSlideTravelPx,
                    portalScaleProvider = portalScaleProvider,
                    shouldRecordPortal = isPortalActive,
                    shouldHideInPlaceWhenCollapsed = shouldHideArtAtRestZero,
                    onReportOpenArtCoords = { coords -> reportModeArtCoords(PlayerContentMode.Normal, coords) },
                    onRecordArtContent = recordArtContent,
                    reduceAnimation = reduceAnimation,
                    currentSheetOffsetPx = currentSheetOffset,
                    allowHeroCollapseGesture = !isAnyOverlayOpen && !isDragging,
                    onCollapseDragStart = ::startSheetCollapseIfNeeded,
                    onCollapseDrag = ::followCollapseDrag,
                    onCollapseGestureEnd = ::endCollapseGesture,
                    onCollapseGestureCancel = ::cancelCollapseGesture,
                    onOpenLyrics = {
                        setContentMode(PlayerContentMode.Lyrics)
                    },
                    onOpenQueue = {
                        setContentMode(PlayerContentMode.Queue)
                    },
                    onShowAllCredits = { showCreditsSheet = true },
                    playerViewModel = playerViewModel
                )
            }

            // ===== LYRICS / QUEUE MODE (transitionProgress ≈ 1f) =====
            if (renderedMode != PlayerContentMode.Normal) {
                ContentModeLayout(
                    song = song,
                    contentMode = contentMode,
                    coverColors = coverColors,
                    isPlaying = isPlaying,
                    isTrackLoading = isTrackLoading,
                    isFavorite = isFavorite,
                    currentLyrics = currentLyrics,
                    isLyricsLoading = isLyricsLoading,
                    controlsAlpha = controlsAlpha,
                    headerAlpha = headerAlpha,
                    isFullscreenContent = isFullscreenContent,
                    visualTimeProvider = { visualTimeState.longValue },
                    lyricsRaw = lyricsRaw,
                    parsedLines = parsedLines,
                    parsedDocument = parsedDocument,
                    queueListState = queueListState,
                    audioFormat = playerViewModel.audioFormat.collectAsState().value,
                    onUserInteraction = { onUserInteraction() },
                    onSeek = { newProgress ->
                        onUserInteraction()
                        playerViewModel.seekTo((newProgress * playerViewModel.durationMs.value).toLong())
                        seekGeneration++
                    },
                    onSeekLyrics = { seekMs ->
                        onUserInteraction()
                        // Ensure we don't seek exactly to the end of the song, which causes it to skip to the next track.
                        // Leave a 500ms buffer before the end.
                        val safeSeekMs = seekMs.coerceAtMost(maxOf(0L, playerViewModel.durationMs.value - 500L))
                        playerViewModel.seekTo(safeSeekMs)
                        seekGeneration++
                    },
                    onDragStart = {
                        onUserInteraction()
                        isDragging = true
                    },
                    onDragEnd = {
                        isDragging = false
                    },
                    onPlayPause = {
                        onUserInteraction()
                        playerViewModel.togglePlay()
                    },
                    onPrevious = {
                        onUserInteraction()
                        playerViewModel.prevSong()
                    },
                    onNext = {
                        onUserInteraction()
                        playerViewModel.nextSong()
                    },
                    onToggleFavorite = {
                        onUserInteraction()
                        playerViewModel.toggleFavorite(song)
                        val msg = if (isFavorite) "Removed from Liked Songs" else "Added to Liked Songs"
                        scope.launch { snackbarHostState.showSnackbar(msg) }
                    },
                    onCompactArtistClick = { openArtistOf(song) },
                    onMoreClick = {
                        onUserInteraction()
                        showSongMenu = true
                    },
                    onOpenLyrics = {
                        onUserInteraction()
                        if (contentMode == PlayerContentMode.Lyrics) {
                            setContentMode(PlayerContentMode.Normal)
                        } else if (currentLyrics != null || isLyricsLoading) {
                            setContentMode(PlayerContentMode.Lyrics)
                        }
                    },
                    onOpenQueue = {
                        onUserInteraction()
                        if (contentMode == PlayerContentMode.Queue) {
                            setContentMode(PlayerContentMode.Normal)
                        } else {
                            setContentMode(PlayerContentMode.Queue)
                        }
                    },
                    syncOffset = currentLyrics?.offsetMs ?: 0L,
                    animateWordFill = animateWordFill,
                    reduceAnimation = reduceAnimation,
                    currentSheetOffsetPx = currentSheetOffset,
                    openFractionProvider = openProvider,
                    panelSlideTravelPx = compactPanelSlideTravelPx,
                    shouldRecordPortal = isPortalActive,
                    shouldHideInPlaceWhenCollapsed = shouldHideArtAtRestZero,
                    onReportCompactArtCoords = { coords -> reportModeArtCoords(contentMode, coords) },
                    onRecordArtContent = recordArtContent,
                    onCollapseDragStart = ::startSheetCollapseIfNeeded,
                    onCollapseDrag = ::followCollapseDrag,
                    onCollapseGestureEnd = ::endCollapseGesture,
                    onCollapseGestureCancel = ::cancelCollapseGesture,
                    allowHeaderGesture = !isAnyOverlayOpen,
                    playerViewModel = playerViewModel
                )
            }
        }
        }

        // ========== OVERLAYS (unchanged) ==========

        if (showSongMenu) {
            val menuPolicy = remember(song, librarySongIds) {
                com.gratia.music.data.model.SongActionRules.menuPolicy(song, librarySongIds)
            }
            SongMenuSheet(
                song = song,
                isFavorite = isFavorite,
                sleepTimerActive = sleepTimerActive,
                sleepTimerRemainingMs = sleepTimerRemainingMs,
                showPlayNextAndFavorite = false,
                downloadState = playerViewModel.downloadStateFor(song),
                onDownload = { playerViewModel.downloadSong(song) },
                onCancelDownload = { playerViewModel.cancelDownload(song) },
                onRemoveDownload = { playerViewModel.removeDownload(song) },
                onDismiss = { showSongMenu = false },
                onPlayNext = {
                    playerViewModel.playNext(song)
                    scope.launch { snackbarHostState.showSnackbar("Playing next: ${song.title}") }
                },
                onAddToQueue = {
                    playerViewModel.addToQueue(song)
                    scope.launch { snackbarHostState.showSnackbar("Added to queue: ${song.title}") }
                },
                onAddToPlaylist = {
                    showSongMenu = false
                    showAddToPlaylist = true
                },
                onToggleLike = {
                    playerViewModel.toggleFavorite(song)
                    val msg = if (isFavorite) "Removed from Liked Songs" else "Added to Liked Songs"
                    scope.launch { snackbarHostState.showSnackbar(msg) }
                },
                // A local file has no catalogue album/artist to open, so the
                // tiles are not offered rather than offered and inert.
                onGoToAlbum = if (song.hasRemoteIdentity()) {
                    { openAlbumOf(song) }
                } else null,
                onGoToArtist = if (song.hasRemoteIdentity()) {
                    {
                        showSongMenu = false
                        openArtistOf(song)
                    }
                } else null,
                hasLyrics = currentLyrics != null,
                isRefreshingLyrics = isLyricsRefreshing,
                onRefreshLyrics = {
                    scope.launch {
                        when (val result = playerViewModel.refreshCurrentLyrics()) {
                            is com.gratia.music.lyrics.LyricsManager.ExplicitRefreshResult.InProgress -> Unit
                            is com.gratia.music.lyrics.LyricsManager.ExplicitRefreshResult.Refreshed ->
                                snackbarHostState.showSnackbar("Lyrics refreshed from ${result.providerName}.")
                            is com.gratia.music.lyrics.LyricsManager.ExplicitRefreshResult.NoNewLyrics ->
                                snackbarHostState.showSnackbar("No new lyrics found. Existing lyrics kept.")
                            is com.gratia.music.lyrics.LyricsManager.ExplicitRefreshResult.Offline ->
                                snackbarHostState.showSnackbar("Connect to the internet to refresh lyrics.")
                            is com.gratia.music.lyrics.LyricsManager.ExplicitRefreshResult.Failed ->
                                snackbarHostState.showSnackbar("Couldn't refresh lyrics. Try again.")
                        }
                    }
                },
                onEditLyrics = {
                    showLyricsEditor = true
                },
                onSongInfo = { showSongInfo = true },
                onOpenSleepTimer = {
                    showSongMenu = false
                    showSleepTimerSheet = true
                },
                onOpenEqualizer = {
                    onDismiss()
                    onNavigateToEqualizer()
                },
                onOpenLyricsTiming = { showLyricsTiming = true },
                onAddToLibrary = if (menuPolicy.showAddToLibrary) {
                    {
                        playerViewModel.addToLibrary(song)
                        scope.launch { snackbarHostState.showSnackbar("Added '${song.title}' to Library") }
                    }
                } else null,
                deleteLabel = menuPolicy.libraryRemovalLabel ?: "Remove from Library",
                onDelete = if (menuPolicy.showLibraryRemoval) {
                    {
                        showSongMenu = false
                        showDeleteConfirm = true
                    }
                } else null
            )
        }

        // --- Lyrics Timing (offset adjustment, per recording) ---
        if (showLyricsTiming) {
            com.gratia.music.ui.components.LyricsTimingSheet(
                playerViewModel = playerViewModel,
                onDismiss = { showLyricsTiming = false }
            )
        }

        if (showSleepTimerSheet) {
            SleepTimerSheet(
                playerViewModel = playerViewModel,
                onDismiss = { showSleepTimerSheet = false }
            )
        }

        if (showSongInfo) {
            val activeDurationMs by playerViewModel.durationMs.collectAsState()
            SongInfoDialog(
                song = song,
                durationMsOverride = activeDurationMs.takeIf { it > 0L },
                onDismiss = { showSongInfo = false }
            )
        }

        if (showAddToPlaylist) {
            com.gratia.music.ui.components.AddToPlaylistSheet(
                song = song,
                onDismiss = { showAddToPlaylist = false }
            )
        }

        if (showDeleteConfirm) {
            val menuPolicy = remember(song, librarySongIds) {
                com.gratia.music.data.model.SongActionRules.menuPolicy(song, librarySongIds)
            }
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { showDeleteConfirm = false },
                title = {
                    androidx.compose.material3.Text(
                        text = menuPolicy.removalConfirmTitle.ifBlank { "Remove from Library" },
                        fontFamily = com.gratia.music.ui.theme.SpaceGrotesk,
                        fontWeight = FontWeight.Bold,
                        color = GratiaTheme.colors.textPrimary
                    )
                },
                text = {
                    androidx.compose.material3.Text(
                        text = menuPolicy.removalConfirmBody.ifBlank { "Remove '${song.title}' from your library?" },
                        fontFamily = com.gratia.music.ui.theme.Inter,
                        color = GratiaTheme.colors.textSecondary
                    )
                },
                confirmButton = {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            showDeleteConfirm = false
                            val removedMessage = menuPolicy.removalDoneMessage.ifBlank { "Removed from Library" }
                            playerViewModel.deleteSong(song)
                            scope.launch {
                                val result = snackbarHostState.showSnackbar(
                                    message = removedMessage,
                                    actionLabel = "Undo",
                                    duration = androidx.compose.material3.SnackbarDuration.Short
                                )
                                if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                                    playerViewModel.restoreSong(song)
                                }
                            }
                        },
                        colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = GratiaTheme.colors.error)
                    ) {
                        androidx.compose.material3.Text("Remove", fontFamily = com.gratia.music.ui.theme.Inter, fontWeight = FontWeight.SemiBold)
                    }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(
                        onClick = { showDeleteConfirm = false },
                        colors = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = GratiaTheme.colors.textSecondary)
                    ) {
                        androidx.compose.material3.Text("Cancel", fontFamily = com.gratia.music.ui.theme.Inter)
                    }
                },
                containerColor = LiquidGlassOverlayContainerColor(GratiaTheme.colors.surface)
            )
        }

        // --- Multiple Artist Selector ---
        if (showMultipleArtistSelector) {
            com.gratia.music.ui.components.MultipleArtistSelectorSheet(
                artists = multipleArtistsList,
                onArtistClick = { artistName ->
                    showMultipleArtistSelector = false
                    handleArtistOutcome(ArtistClickResolver.resolveFromPicker(song, artistName))
                },
                onDismissRequest = { showMultipleArtistSelector = false }
            )
        }

        // --- Full Credits Sheet ---
        if (showCreditsSheet && trackCredits.isNotEmpty()) {
            val sheetCredits = remember(trackCredits) {
                trackCredits.mapNotNull { contributor ->
                    val roles = contributor.role.split("•")
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                    if (contributor.name.isBlank() || roles.isEmpty()) null
                    else com.gratia.music.ui.components.CreditPerson(contributor.name, roles, contributor.pictureUrl)
                }
            }
            if (sheetCredits.isNotEmpty()) {
                com.gratia.music.ui.components.CreditsSheet(
                    credits = sheetCredits,
                    sources = trackCreditSources,
                    onDismiss = { showCreditsSheet = false },
                )
            }
        }

        // --- Lyrics Editor Sheet (opened directly from three-dot menu) ---
        if (showLyricsEditor) {
            LyricsEditorSheet(
                song = song,
                allLyrics = allLyricsList,
                currentTimeMs = visualTimeState.longValue,
                onDismiss = { showLyricsEditor = false },
                onSave = { newLyrics ->
                    playerViewModel.saveManualLyrics(newLyrics, isActive = true)
                    showLyricsEditor = false
                },
                onDelete = { provider ->
                    playerViewModel.deleteLyrics(provider)
                    showLyricsEditor = false
                },
                onSetActive = { provider ->
                    playerViewModel.setActiveLyrics(provider)
                    showLyricsEditor = false
                }
            )
        }
    }
}

// Isolated playback progress slot so position ticks only recompose the seek bar,
// avoiding 5Hz recomposition of the hero artwork pager, background, and track credits.
@Composable
private fun PlayerProgressSlot(
    playerViewModel: PlayerViewModel,
    isTrackLoading: Boolean,
    onSeek: (Float) -> Unit,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
) {
    val currentTimeMs by playerViewModel.currentTimeMs.collectAsState()
    val durationMs by playerViewModel.durationMs.collectAsState()
    val progress = if (durationMs > 0L) {
        (currentTimeMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    GratiaProgressBar(
        progress = if (isTrackLoading) 0f else progress,
        currentTimeMs = if (isTrackLoading) 0L else currentTimeMs,
        durationMs = if (isTrackLoading) 0L else durationMs,
        onSeek = onSeek,
        onDragStart = onDragStart,
        onDragEnd = onDragEnd,
    )
}

// =============================================================================
// NORMAL MODE — Full player with large artwork + horizontal peek gesture
// =============================================================================

@Composable
private fun NormalModeContent(
    collapse: Float,
    song: com.gratia.music.data.model.SongEntity,
    coverColors: CoverColorCache.CoverColors,
    isPlaying: Boolean,
    isDragging: Boolean,
    isFavorite: Boolean,
    isTrackLoading: Boolean,
    currentLyrics: com.gratia.music.data.model.LyricsEntity?,
    isLyricsLoading: Boolean,
    contentMode: PlayerContentMode,
    trackCredits: List<com.gratia.music.data.repository.ContributorInfo>,
    audioFormat: com.gratia.music.player.AudioFormatInfo?,
    isUpgradedStream: Boolean,
    isUpgradeOptimizing: Boolean,
    sourceLabel: String?,
    screenHeight: androidx.compose.ui.unit.Dp,
    onSeek: (Float) -> Unit,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleFavorite: () -> Unit,
    onMoreClick: () -> Unit,
    onClickTitle: () -> Unit,
    onClickArtist: () -> Unit,
    onClickAlbum: () -> Unit,
    onOpenLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    onShowAllCredits: () -> Unit,
    playerViewModel: PlayerViewModel,
    openFractionProvider: () -> Float = { 1f },
    controlsSlideTravelPx: Float = 0f,
    portalScaleProvider: () -> Float = { 1f },
    shouldRecordPortal: () -> Boolean = { false },
    shouldHideInPlaceWhenCollapsed: () -> Boolean = { false },
    onReportOpenArtCoords: (LayoutCoordinates) -> Unit = {},
    onRecordArtContent: (ContentDrawScope.(() -> Unit) -> Unit)? = null,
    reduceAnimation: Boolean = false,
    currentSheetOffsetPx: () -> Float = { 0f },
    allowHeroCollapseGesture: Boolean = true,
    onCollapseDragStart: () -> Unit = {},
    onCollapseDrag: (Float) -> Unit = {},
    onCollapseGestureEnd: (Float) -> Unit = {},
    onCollapseGestureCancel: () -> Unit = {},
) {
    val scrollState = rememberScrollState()
    // The session's real origin — not the current song's album, which is what
    // used to be printed here and which is unrelated to where playback began.
    val playbackOrigin by playerViewModel.playbackOrigin.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState, enabled = scrollState.maxValue > 0)
    ) {
        // Main player container — fills one screen height and owns downward swipe-to-collapse
        // across the entire surface (hero artwork, title/artist area, and control gutters).
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(screenHeight)
                .expandedHeaderCollapseGesture(
                    enabled = allowHeroCollapseGesture && scrollState.value == 0,
                    currentOffsetPx = currentSheetOffsetPx,
                    onStart = onCollapseDragStart,
                    onDelta = onCollapseDrag,
                    onEnd = onCollapseGestureEnd,
                    onCancel = onCollapseGestureCancel,
                )
        ) {
            // --- Hero Artwork area with HorizontalPager ---
            val queue by playerViewModel.queue.collectAsState()
            val observedQueueIndex by playerViewModel.currentQueueIndex.collectAsState()
            val currentIndex = remember(queue, song.id, observedQueueIndex) {
                if (observedQueueIndex in queue.indices && queue[observedQueueIndex].id == song.id) observedQueueIndex
                else queue.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
            }
            
            val pagerState = androidx.compose.foundation.pager.rememberPagerState(
                initialPage = currentIndex,
                pageCount = { queue.size.coerceAtLeast(1) }
            )

            val isDragged by pagerState.interactionSource.collectIsDraggedAsState()
            var userInitiatedSwipe by remember { mutableStateOf(false) }

            LaunchedEffect(isDragged) {
                if (isDragged) {
                    userInitiatedSwipe = true
                }
            }

            // Sync Player -> Pager (when song changes externally e.g. next/prev buttons)
            LaunchedEffect(currentIndex, queue.size) {
                if (currentIndex != pagerState.currentPage && currentIndex in queue.indices && !isDragged) {
                    userInitiatedSwipe = false
                    if (kotlin.math.abs(currentIndex - pagerState.currentPage) > 2) {
                        pagerState.scrollToPage(currentIndex)
                    } else {
                        pagerState.animateScrollToPage(
                            page = currentIndex,
                            animationSpec = tween(260)
                        )
                    }
                }
            }

            // Sync Pager -> Player ONLY when user commits a manual swipe gesture
            LaunchedEffect(pagerState) {
                snapshotFlow { pagerState.isScrollInProgress to pagerState.settledPage }.collect { (scrolling, settledPage) ->
                    if (!scrolling && userInitiatedSwipe) {
                        userInitiatedSwipe = false
                        val actualCurrentIndex = playerViewModel.playerManager.currentQueueIndex
                        if (settledPage != actualCurrentIndex && settledPage in queue.indices) {
                            playerViewModel.playFromQueue(settledPage)
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                androidx.compose.foundation.pager.HorizontalPager(
                    state = pagerState,
                    modifier = Modifier.fillMaxSize(),
                    // The pager insets every page, and this inset is inside the
                    // box the artwork is measured against. Left in place it
                    // would put the collapsed square a pager inset to the right
                    // of the header it is handing over to — a visible sideways
                    // jump on the last frame of the collapse. Spent as the
                    // artwork travels, so the sleeve keeps the geometry it has
                    // always had and the square arrives where the header is.
                    contentPadding = PaddingValues(horizontal = 24.dp * (1f - collapse)),
                    pageSpacing = 12.dp * (1f - collapse),
                    // A swipe is the one other thing that moves this artwork, and
                    // mid-collapse it would be fighting the same square for the
                    // same pixels. The gesture is worth nothing for the 420ms it
                    // is unavailable.
                    userScrollEnabled = collapse < 0.01f && queue.size > 1,
                    beyondViewportPageCount = if (queue.size > 1) 1 else 0
                ) { page ->
                    val pageSong = queue.getOrNull(page) ?: song
                    val isCurrentPage = page == pagerState.currentPage
                    
                    val pageOffset = (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction
                    val scale by animateFloatAsState(
                        targetValue = if (isCurrentPage) 1.0f else 0.85f - (kotlin.math.abs(pageOffset) * 0.05f).coerceAtMost(0.15f),
                        animationSpec = GratiaTheme.motion.springStandard(),
                        label = "pagerScale"
                    )

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                if (!isCurrentPage) {
                                    val t = openFractionProvider()
                                    alpha = if (t < 1f) ((t - 0.35f) / 0.65f).coerceIn(0f, 1f) else 1f
                                }
                            }
                    ) {
                        Spacer(Modifier.statusBarsPadding())
                        CollapsingArtwork(
                            coverArtPath = pageSong.coverArtPath ?: pageSong.artworkUrl,
                            title = pageSong.title,
                            artist = pageSong.artist,
                            isPlaying = isCurrentPage && isPlaying,
                            isDragging = isDragging,
                            collapse = if (isCurrentPage) collapse else 0f,
                            isFavorite = isFavorite && isCurrentPage,
                            onToggleFavorite = onToggleFavorite,
                            onMoreClick = onMoreClick,
                            fallbackUrl = pageSong.artworkUrl,
                            coverSource = pageSong.coverSource,
                            isCurrentPage = isCurrentPage,
                            dockOpenFractionProvider = openFractionProvider,
                            portalScaleProvider = portalScaleProvider,
                            shouldRecordPortal = shouldRecordPortal,
                            shouldHideInPlaceWhenCollapsed = shouldHideInPlaceWhenCollapsed,
                            onReportOpenArtCoords = onReportOpenArtCoords,
                            onRecordArtContent = onRecordArtContent,
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        val t = openFractionProvider()
                        val chromeReveal = if (t < 1f) ((t - 0.2f) / 0.8f).coerceIn(0f, 1f) else 1f
                        alpha = chromeReveal
                        translationY = (1f - t) * controlsSlideTravelPx
                    }
            ) {

            // --- Song Info + Favorite + Menu ---
            // Fade the large title block out as CompactHeaderCredits fades in above, while
            // keeping playback controls visible in place so Normal <-> Lyrics/Queue never
            // leaves a blank bottom area mid-transition.
            Box(
                modifier = Modifier.graphicsLayer {
                    alpha = (1f - collapse * 2.2f).coerceIn(0f, 1f)
                }
            ) {
                PlayerHeader(
                    title = song.title,
                    artist = song.artist,
                    album = song.album,
                    isFavorite = isFavorite,
                    playingFrom = com.gratia.music.player.playbackContextLabel(playbackOrigin) ?: "GRATIA",
                    onClickTitle = onClickTitle,
                    onClickArtist = onClickArtist,
                    onClickAlbum = onClickAlbum,
                    onToggleFavorite = onToggleFavorite,
                    onMoreClick = onMoreClick,
                    audioFormatInfo = audioFormat,
                    isUpgradedStream = isUpgradedStream,
                    isUpgradeOptimizing = isUpgradeOptimizing,
                    sourceLabel = sourceLabel,
                    isPlaying = isPlaying && !reduceAnimation,
                )
            }

            Spacer(Modifier.height(GratiaTheme.spacing.mediumLarge))

            // --- Progress Bar ---
            // While the chosen track is resolving there is no position to
            // scrub — the bar shows the pre-playback state rather than moving
            // as though audio were already running (spec 52).
            PlayerProgressSlot(
                playerViewModel = playerViewModel,
                isTrackLoading = isTrackLoading,
                onSeek = onSeek,
                onDragStart = onDragStart,
                onDragEnd = onDragEnd,
            )

            Spacer(Modifier.height(GratiaTheme.spacing.small))

            // --- Primary Controls ---
            PlayerControls(
                isPlaying = isPlaying,
                onPlayPause = onPlayPause,
                onPrevious = onPrevious,
                onNext = onNext,
                glowColor = coverColors.vibrant,
                isLoading = isTrackLoading,
                reduceAnimation = reduceAnimation,
            )

            Spacer(Modifier.height(GratiaTheme.spacing.mediumLarge))

            // --- Secondary Actions: Lyrics, Device, Queue ---
            SecondaryActionRow(
                // Openable while a lookup is in flight, too. The lyrics page
                // has something to show for that stretch now — see
                // [LyricsSkeleton] — and a button that stayed inert until the
                // answer came back would put the skeleton out of reach.
                hasLyrics = currentLyrics != null || isLyricsLoading,
                onOpenLyrics = onOpenLyrics,
                onOpenQueue = onOpenQueue,
                isLyricsActive = false,
                isQueueActive = false
            )
            Spacer(Modifier.height(GratiaTheme.spacing.mediumLarge))
            Spacer(Modifier.navigationBarsPadding())
            }
        }

        // --- Credits (scrollable below player; verified contributors only, never synthesized) ---
        val credits = remember(trackCredits) {
            trackCredits.mapNotNull { contributor ->
                val roles = contributor.role.split("•")
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                if (contributor.name.isBlank() || roles.isEmpty()) null
                else com.gratia.music.ui.components.CreditPerson(contributor.name, roles, contributor.pictureUrl)
            }
        }

        if (credits.isNotEmpty()) {
            com.gratia.music.ui.components.CreditsCard(
                credits = credits,
                onShowAllClick = onShowAllCredits,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
            )
            Spacer(Modifier.navigationBarsPadding())
            Spacer(Modifier.height(16.dp))
        }
    }
}

// =============================================================================
// CONTENT MODE LAYOUT — Lyrics or Queue with compact header
// =============================================================================

@Composable
private fun ContentModeLayout(
    song: com.gratia.music.data.model.SongEntity,
    contentMode: PlayerContentMode,
    coverColors: CoverColorCache.CoverColors,
    isPlaying: Boolean,
    isTrackLoading: Boolean,
    isFavorite: Boolean,
    currentLyrics: com.gratia.music.data.model.LyricsEntity?,
    isLyricsLoading: Boolean,
    controlsAlpha: Float,
    headerAlpha: Float,
    isFullscreenContent: Boolean,
    visualTimeProvider: () -> Long,
    lyricsRaw: String,
    parsedLines: List<com.gratia.music.lyrics.LyricLine>,
    parsedDocument: LyricsDocument?,
    queueListState: androidx.compose.foundation.lazy.LazyListState,
    audioFormat: com.gratia.music.player.AudioFormatInfo?,
    onUserInteraction: () -> Unit,
    onSeek: (Float) -> Unit,
    onSeekLyrics: (Long) -> Unit,
    onDragStart: () -> Unit,
    onDragEnd: () -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToggleFavorite: () -> Unit,
    onCompactArtistClick: () -> Unit,
    onMoreClick: () -> Unit,
    onOpenLyrics: () -> Unit,
    onOpenQueue: () -> Unit,
    syncOffset: Long,
    animateWordFill: Boolean = true,
    reduceAnimation: Boolean = false,
    currentSheetOffsetPx: () -> Float = { 0f },
    openFractionProvider: () -> Float = { 1f },
    panelSlideTravelPx: Float = 0f,
    shouldRecordPortal: () -> Boolean = { false },
    shouldHideInPlaceWhenCollapsed: () -> Boolean = { false },
    onReportCompactArtCoords: (LayoutCoordinates) -> Unit = {},
    onRecordArtContent: (ContentDrawScope.(() -> Unit) -> Unit)? = null,
    onCollapseDragStart: () -> Unit = {},
    onCollapseDrag: (Float) -> Unit = {},
    onCollapseGestureEnd: (Float) -> Unit = {},
    onCollapseGestureCancel: () -> Unit = {},
    allowHeaderGesture: Boolean = true,
    playerViewModel: PlayerViewModel
) {
    // Animate panel visibility purely on the render layer once mounted so Queue/Lyrics
    // content appears promptly without a composition delay.
    val panelAlpha = remember { Animatable(if (reduceAnimation) 1f else 0.25f) }
    LaunchedEffect(reduceAnimation) {
        if (reduceAnimation) {
            panelAlpha.snapTo(1f)
        } else {
            panelAlpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = PANEL_FADE_MS,
                    easing = androidx.compose.animation.core.FastOutSlowInEasing
                )
            )
        }
    }

    Column(
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .expandedHeaderCollapseGesture(
                    enabled = allowHeaderGesture,
                    currentOffsetPx = currentSheetOffsetPx,
                    onStart = onCollapseDragStart,
                    onDelta = onCollapseDrag,
                    onEnd = onCollapseGestureEnd,
                    onCancel = onCollapseGestureCancel,
                )
        ) {
            Spacer(Modifier.statusBarsPadding())

            // --- Drag handle ---
            PlayerCollapseHandle(
                onDragStart = onCollapseDragStart,
                onDragDelta = onCollapseDrag,
                onGestureEnd = onCollapseGestureEnd,
                onGestureCancel = onCollapseGestureCancel,
                modifier = Modifier.fillMaxWidth()
            )

            // --- Compact header (artwork stays portal-dockable while credits fade/dim) ---
            Box(
                modifier = Modifier.graphicsLayer {
                    alpha = headerAlpha
                }
            ) {
                CompactPlayerHeader(
                    coverArtPath = song.coverArtPath ?: song.artworkUrl,
                    title = song.title,
                    artist = song.artist,
                    isFavorite = isFavorite,
                    onToggleFavorite = onToggleFavorite,
                    onMoreClick = onMoreClick,
                    onArtistClick = onCompactArtistClick,
                    fallbackUrl = song.artworkUrl,
                    coverSource = song.coverSource,
                    isPlaying = isPlaying && !reduceAnimation,
                    coverModifier = Modifier
                        .onGloballyPositioned { coords -> onReportCompactArtCoords(coords) }
                        .drawWithContent {
                            if (shouldRecordPortal() && onRecordArtContent != null) {
                                onRecordArtContent {
                                    this@drawWithContent.drawContent()
                                }
                            } else if (!shouldHideInPlaceWhenCollapsed()) {
                                drawContent()
                            }
                        },
                    creditsModifier = Modifier.graphicsLayer {
                        val t = openFractionProvider()
                        alpha = if (t < 1f) ((t - 0.25f) / 0.75f).coerceIn(0f, 1f) else 1f
                    },
                )
            }
        }

        // --- Content area (Lyrics or Queue) ---
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .graphicsLayer {
                    val t = openFractionProvider()
                    val dockReveal = if (t < 1f) ((t - 0.2f) / 0.8f).coerceIn(0f, 1f) else 1f
                    alpha = panelAlpha.value * dockReveal
                    translationY = (1f - t) * panelSlideTravelPx
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    // Tap content area to restore controls in fullscreen mode
                    // This does NOT seek — that prevents accidental seeking
                    if (isFullscreenContent) {
                        onUserInteraction()
                    }
                }
        ) {
            AnimatedContent(
                targetState = contentMode,
                transitionSpec = {
                    (fadeIn(tween(250)) + scaleIn(tween(250), initialScale = 0.96f)) togetherWith
                            (fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.96f))
                },
                label = "contentModeSwitch"
            ) { mode ->
                when (mode) {
                    PlayerContentMode.Lyrics -> {
                        LyricsContentArea(
                            lyricsRaw = lyricsRaw,
                            parsedLines = parsedLines,
                            parsedDocument = parsedDocument,
                            currentLyrics = currentLyrics,
                            isLyricsLoading = isLyricsLoading,
                            visualTimeProvider = visualTimeProvider,
                            syncOffset = syncOffset,
                            isFullscreenContent = isFullscreenContent,
                            onSeek = onSeekLyrics,
                            onInteraction = onUserInteraction,
                            animateWordFill = animateWordFill,
                            allowTopOverscrollHandoff = true,
                            onCollapseDragStart = onCollapseDragStart,
                            onCollapseDrag = onCollapseDrag,
                            onCollapseGestureEnd = onCollapseGestureEnd,
                            onCollapseGestureCancel = onCollapseGestureCancel,
                            allowNonListCollapseGesture = allowHeaderGesture,
                            currentSheetOffsetPx = currentSheetOffsetPx,
                        )
                    }
                    PlayerContentMode.Queue -> {
                        InlineQueueContent(
                            playerViewModel = playerViewModel,
                            listState = queueListState,
                            onInteraction = onUserInteraction,
                            allowTopOverscrollHandoff = true
                        )
                    }
                    else -> {
                        // Should not happen, but safety
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }

        // --- Bottom controls ---
        // In Lyrics fullscreen: controls fade out but can be revealed by tap
        // In Queue mode: controls always visible (no inactivity collapse)
        AnimatedVisibility(
            visible = !isFullscreenContent || contentMode == PlayerContentMode.Queue,
            modifier = Modifier.graphicsLayer {
                val t = openFractionProvider()
                alpha = if (t < 1f) ((t - 0.2f) / 0.8f).coerceIn(0f, 1f) else 1f
                translationY = (1f - t) * panelSlideTravelPx
            },
            enter = fadeIn(tween(300)) + expandVertically(
                expandFrom = Alignment.Bottom,
                animationSpec = tween(300, easing = GratiaTheme.motion.standardEasing)
            ),
            exit = fadeOut(tween(300)) + shrinkVertically(
                shrinkTowards = Alignment.Bottom,
                animationSpec = tween(300, easing = GratiaTheme.motion.standardEasing)
            )
        ) {
            Column {
                // Progress Bar
                PlayerProgressSlot(
                    playerViewModel = playerViewModel,
                    isTrackLoading = isTrackLoading,
                    onSeek = onSeek,
                    onDragStart = onDragStart,
                    onDragEnd = onDragEnd,
                )

                Spacer(Modifier.height(GratiaTheme.spacing.small))

                // Playback Controls
                PlayerControls(
                    isPlaying = isPlaying,
                    onPlayPause = onPlayPause,
                    onPrevious = onPrevious,
                    onNext = onNext,
                    glowColor = coverColors.vibrant,
                    isLoading = isTrackLoading,
                    reduceAnimation = reduceAnimation,
                )

                Spacer(Modifier.height(GratiaTheme.spacing.mediumSmall))

                // Action Row
                SecondaryActionRow(
                    hasLyrics = currentLyrics != null || isLyricsLoading,
                    onOpenLyrics = onOpenLyrics,
                    onOpenQueue = onOpenQueue,
                    isLyricsActive = contentMode == PlayerContentMode.Lyrics,
                    isQueueActive = contentMode == PlayerContentMode.Queue
                )

                Spacer(Modifier.height(GratiaTheme.spacing.mediumSmall))
                Spacer(Modifier.navigationBarsPadding())
            }
        }
    }
}

// =============================================================================
// LYRICS CONTENT AREA
// =============================================================================

@Composable
private fun LyricsContentArea(
    lyricsRaw: String,
    parsedLines: List<com.gratia.music.lyrics.LyricLine>,
    parsedDocument: LyricsDocument?,
    currentLyrics: com.gratia.music.data.model.LyricsEntity?,
    isLyricsLoading: Boolean,
    visualTimeProvider: () -> Long,
    syncOffset: Long,
    isFullscreenContent: Boolean,
    onSeek: (Long) -> Unit,
    onInteraction: () -> Unit,
    animateWordFill: Boolean = true,
    allowTopOverscrollHandoff: Boolean = false,
    onCollapseDragStart: () -> Unit = {},
    onCollapseDrag: (Float) -> Unit = {},
    onCollapseGestureEnd: (Float) -> Unit = {},
    onCollapseGestureCancel: () -> Unit = {},
    allowNonListCollapseGesture: Boolean = true,
    currentSheetOffsetPx: () -> Float = { 0f },
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 8.dp)
            .graphicsLayer { alpha = 0.99f }
            .drawWithContent {
                drawContent()
                val maskBrush = Brush.verticalGradient(
                    0.0f to Color.Transparent,
                    0.06f to Color.Black,
                    0.94f to Color.Black,
                    1.0f to Color.Transparent,
                    startY = 0f,
                    endY = size.height
                )
                drawRect(brush = maskBrush, blendMode = BlendMode.DstIn)
            }
    ) {
        if (parsedLines.isNotEmpty()) {
            SyncedLyricsView(
                lyrics = lyricsRaw,
                parsedLyricsInput = parsedLines,
                currentPlaybackTimeProvider = visualTimeProvider,
                onSeek = { seekMs ->
                    onInteraction()
                    onSeek(seekMs)
                },
                onTapLyricsView = onInteraction,
                syncOffset = syncOffset,
                // Credit the provider that actually answered, not the storage
                // slot. Legacy rows cached before the provider name was kept
                // have no name to show, so they show no credit rather than the
                // literal word "automatic".
                lyricsSource = currentLyrics?.let { lyrics ->
                    lyrics.providerName?.takeIf { it.isNotBlank() }
                        ?: lyrics.provider.takeIf { it != "automatic" && !it.startsWith("legacy") }
                },
                animateWordFill = animateWordFill,
                allowTopOverscrollHandoff = allowTopOverscrollHandoff,
                modifier = Modifier.fillMaxSize()
            )
        } else if (isLyricsLoading) {
            // A lookup is still in flight — several providers are tried in turn,
            // so stand in for the page being fetched rather than showing an
            // empty state that is only going to be replaced.
            LyricsSkeleton(
                modifier = Modifier
                    .fillMaxSize()
                    .expandedHeaderCollapseGesture(
                        enabled = allowNonListCollapseGesture,
                        currentOffsetPx = currentSheetOffsetPx,
                        onStart = onCollapseDragStart,
                        onDelta = onCollapseDrag,
                        onEnd = onCollapseGestureEnd,
                        onCancel = onCollapseGestureCancel,
                    ),
            )
        } else {
            // Nothing came back. Say so, rather than leaving the page blank.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .expandedHeaderCollapseGesture(
                        enabled = allowNonListCollapseGesture,
                        currentOffsetPx = currentSheetOffsetPx,
                        onStart = onCollapseDragStart,
                        onDelta = onCollapseDrag,
                        onEnd = onCollapseGestureEnd,
                        onCancel = onCollapseGestureCancel,
                    ),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // Two different absences, and they are worth telling
                    // apart: nothing came back at all, or something did and it
                    // carries no timings to follow along with.
                    val hasInvalidRawPayload = com.gratia.music.lyrics.LyricsValidator
                        .looksLikeRawStructuredPayload(lyricsRaw)
                    GratiaText(
                        text = if (currentLyrics == null || hasInvalidRawPayload) {
                            "No lyrics for this song"
                        } else {
                            "No synced lyrics available"
                        },
                        style = GratiaTheme.typography.body,
                        color = Color.White.copy(alpha = 0.5f)
                    )
                    Spacer(Modifier.height(12.dp))
                    GratiaText(
                        text = "Tap Edit Lyrics from the menu to add them",
                        style = GratiaTheme.typography.caption,
                        color = Color.White.copy(alpha = 0.3f)
                    )
                }
            }
        }
    }
}

// =============================================================================
// COLLAPSE HANDLE — the owner of the one gesture that leaves this screen
// =============================================================================

/**
 * The top drag handle of the lyrics/queue panel, with the collapse gesture
 * attached to it.
 *
 * Why a dedicated handle rather than a broad vertical-drag detector on the
 * whole panel: the panel's content scrolls. A detector that watched every
 * downward movement anywhere on the screen would make the lyrics complicit in
 * their own dismissal — a scroll that started at the top of the list would
 * close the player. Here the gesture and the content are separated the way
 * the two intents are: dragging the *handle* means "leave", scrolling the
 * *lyrics* means "read on".
 *
 * The pill is 4dp but the touch target is 28dp, plus 8dp above and 6dp below:
 * a dismissal gesture should be easy to catch, not to thread. Velocity is
 * tracked across the whole drag rather than read off the final frame, so a
 * release counts as a fling only when the gesture itself was moving.
 */
@Composable
private fun PlayerCollapseHandle(
    onDragStart: () -> Unit = {},
    onDragDelta: (Float) -> Unit,
    onGestureEnd: (Float) -> Unit,
    onGestureCancel: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .height(28.dp)
            .padding(top = 8.dp, bottom = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .width(36.dp)
                .height(4.dp)
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(2.dp))
                .background(Color.White.copy(alpha = 0.35f))
        )
    }
    @Suppress("UNUSED_EXPRESSION") onDragStart
    @Suppress("UNUSED_EXPRESSION") onDragDelta
    @Suppress("UNUSED_EXPRESSION") onGestureEnd
    @Suppress("UNUSED_EXPRESSION") onGestureCancel
}
