/*
 * Adapted from BitChord's PlayerPlayPauseMotion.kt (https://github.com/kushagrasinghx/BitChord),
 * licensed under the GNU General Public License v3.0 (GPL-3.0).
 */
package com.gratia.music.ui.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorNode
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.sqrt

private object MorphGeometry {
    const val OutlineSamples = 1024
    const val OuterChainSamples = 256
    const val SplitFraction = 0.5f
    const val FaceTop = 7f / 24f
    const val FaceBottom = 17f / 24f
}

private object PlayPauseMotionSpec {
    const val Threshold = 0.0001f
    const val MorphDamping = Spring.DampingRatioLowBouncy
    const val MorphStiffness = Spring.StiffnessLow
    const val DipScale = 0.12f
    const val DipStiffness = 2500f
    const val DipDamping = 1f
    const val DipReturnThreshold = 0.03f
    const val ReturnStiffness = 322f
    const val ReturnDamping = 0.68f
    const val CircleRemaining = 0.20f
    const val CircleHoldMs = 85
}

@Composable
internal fun rememberIsLifecycleForeground(): Boolean {
    val lifecycleOwner = runCatching { LocalLifecycleOwner.current }.getOrNull() ?: return true
    var isStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return isStarted
}

class PlayerPlayPauseMotion internal constructor(
    internal val playing: State<Boolean>,
    internal val visible: State<Boolean>,
    internal val reduceMotion: State<Boolean>,
) {
    internal val morph = Animatable(
        if (playing.value) 1f else 0f,
        visibilityThreshold = PlayPauseMotionSpec.Threshold,
    )
    internal val pulse = Animatable(1f, visibilityThreshold = PlayPauseMotionSpec.Threshold)
    internal var previousPlaying = playing.value
    internal var wasVisible = visible.value
    internal var morphVelocity = 0f
    internal var pulseVelocity = 0f
    internal var morphStart = morph.value
    internal var taps by mutableIntStateOf(0)

    fun onTap() {
        taps++
    }
}

@Composable
fun rememberPlayerPlayPauseMotion(
    isPlaying: Boolean,
    active: Boolean,
    reduceMotion: Boolean,
): PlayerPlayPauseMotion {
    val foreground = rememberIsLifecycleForeground()
    val playingState = rememberUpdatedState(isPlaying)
    val visibleState = rememberUpdatedState(active && foreground)
    val reduceState = rememberUpdatedState(reduceMotion)
    val motion = remember { PlayerPlayPauseMotion(playingState, visibleState, reduceState) }

    LaunchedEffect(isPlaying, active, foreground, reduceMotion) {
        val changed = isPlaying != motion.previousPlaying
        val animate = changed && motion.wasVisible && active && foreground && !reduceMotion
        motion.previousPlaying = isPlaying
        motion.wasVisible = active && foreground
        val target = if (isPlaying) 1f else 0f
        if (!animate) {
            motion.morph.snapTo(target)
            motion.pulse.snapTo(1f)
            motion.morphVelocity = 0f
            motion.pulseVelocity = 0f
            motion.morphStart = target
        } else {
            motion.morphStart = motion.morph.value
            coroutineScope {
                launch {
                    motion.morph.animateTo(
                        target,
                        spring(
                            PlayPauseMotionSpec.MorphDamping,
                            PlayPauseMotionSpec.MorphStiffness,
                            visibilityThreshold = PlayPauseMotionSpec.Threshold,
                        ),
                        initialVelocity = motion.morphVelocity,
                    ) {
                        motion.morphVelocity = velocity
                    }
                    motion.morphVelocity = 0f
                }
                launch {
                    launch {
                        motion.pulse.animateTo(
                            PlayPauseMotionSpec.DipScale,
                            spring(
                                PlayPauseMotionSpec.DipDamping,
                                PlayPauseMotionSpec.DipStiffness,
                                visibilityThreshold = PlayPauseMotionSpec.Threshold,
                            ),
                            initialVelocity = motion.pulseVelocity,
                        ) {
                            motion.pulseVelocity = velocity
                        }
                    }
                    snapshotFlow {
                        abs(motion.pulse.value - PlayPauseMotionSpec.DipScale) <=
                            PlayPauseMotionSpec.DipReturnThreshold
                    }.first { it }
                    motion.pulse.animateTo(
                        1f,
                        spring(
                            PlayPauseMotionSpec.ReturnDamping,
                            PlayPauseMotionSpec.ReturnStiffness,
                            visibilityThreshold = PlayPauseMotionSpec.Threshold,
                        ),
                        initialVelocity = motion.pulseVelocity,
                    ) {
                        motion.pulseVelocity = velocity
                    }
                    motion.pulseVelocity = 0f
                }
            }
        }
    }
    return motion
}

@Composable
fun PlayerPlayPauseGlyph(
    motion: PlayerPlayPauseMotion,
    play: ImageVector,
    pause: ImageVector,
    playPainter: Painter,
    pausePainter: Painter,
    contentDescription: String,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val geometry = remember(play, pause) {
        if (play.root.size == 0 || pause.root.size == 0) null else morphContours(play, pause)
    }
    Icon(
        painter = if (motion.playing.value) pausePainter else playPainter,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.drawWithCache {
            val path = Path()
            onDrawWithContent {
                val visible = motion.visible.value && motion.wasVisible && !motion.reduceMotion.value
                val p = if (visible) {
                    motion.morph.value.coerceIn(0f, 1f)
                } else {
                    if (motion.playing.value) 1f else 0f
                }
                val pulse = if (visible) motion.pulse.value else 1f
                scale(pulse) {
                    if (geometry == null || geometry.isEmpty()) {
                        this@onDrawWithContent.drawContent()
                    } else if (p == 0f || p == 1f) {
                        if ((p == 1f) == motion.playing.value) {
                            this@onDrawWithContent.drawContent()
                        } else {
                            with(if (p == 0f) playPainter else pausePainter) {
                                draw(size = size, colorFilter = ColorFilter.tint(tint))
                            }
                        }
                    } else {
                        path.rewind()
                        for (contour in geometry) {
                            val from = contour.first
                            val to = contour.second
                            var i = 0
                            while (i < from.size) {
                                val x = from[i] + (to[i] - from[i]) * p
                                val y = from[i + 1] + (to[i + 1] - from[i + 1]) * p
                                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                i += 2
                            }
                            path.close()
                        }
                        scale(
                            size.width / play.viewportWidth,
                            size.height / play.viewportHeight,
                            pivot = Offset.Zero,
                        ) { drawPath(path, tint) }
                    }
                }
            }
        },
    )
}

@Composable
internal fun Modifier.playerPlayPausePressCircle(
    motion: PlayerPlayPauseMotion,
    interactionSource: MutableInteractionSource,
    tint: Color,
    glyphSize: Dp,
    diameter: Dp,
): Modifier = playerPressCircle(
    interactionSource = interactionSource,
    trigger = motion.taps,
    enabled = motion.visible.value,
    reduceMotion = motion.reduceMotion.value,
    tint = tint,
    glyphSize = glyphSize,
    diameter = diameter,
    minimumHoldMs = PlayPauseMotionSpec.CircleHoldMs,
    hasMotion = { false },
    settled = {
        val target = if (motion.playing.value) 1f else 0f
        abs(motion.morph.value - target) <=
            abs(motion.morphStart - target) * PlayPauseMotionSpec.CircleRemaining
    },
)

private val morphContourCache =
    ConcurrentHashMap<Pair<ImageVector, ImageVector>, List<Pair<FloatArray, FloatArray>>>()

internal fun morphContours(play: ImageVector, pause: ImageVector): List<Pair<FloatArray, FloatArray>> =
    morphContourCache.getOrPut(Pair(play, pause)) { buildMorphContours(play, pause) }

internal fun extractVectorSubpaths(vector: ImageVector): List<List<PathNode>> {
    val paths = mutableListOf<List<PathNode>>()
    fun walk(node: VectorNode) {
        when (node) {
            is VectorPath -> {
                val nodes = node.pathData
                var current = mutableListOf<PathNode>()
                var curX = 0f
                var curY = 0f
                var startX = 0f
                var startY = 0f
                for (n in nodes) {
                    when (n) {
                        is PathNode.MoveTo -> {
                            if (current.isNotEmpty()) {
                                paths.add(current)
                                current = mutableListOf()
                            }
                            curX = n.x
                            curY = n.y
                            startX = curX
                            startY = curY
                            current.add(n)
                        }
                        is PathNode.RelativeMoveTo -> {
                            val nx = curX + n.dx
                            val ny = curY + n.dy
                            if (current.isNotEmpty()) {
                                paths.add(current)
                                current = mutableListOf()
                                current.add(PathNode.MoveTo(nx, ny))
                            } else {
                                current.add(PathNode.MoveTo(nx, ny))
                            }
                            curX = nx
                            curY = ny
                            startX = nx
                            startY = ny
                        }
                        else -> {
                            current.add(n)
                            when (n) {
                                is PathNode.LineTo -> { curX = n.x; curY = n.y }
                                is PathNode.RelativeLineTo -> { curX += n.dx; curY += n.dy }
                                is PathNode.HorizontalTo -> curX = n.x
                                is PathNode.RelativeHorizontalTo -> curX += n.dx
                                is PathNode.VerticalTo -> curY = n.y
                                is PathNode.RelativeVerticalTo -> curY += n.dy
                                is PathNode.CurveTo -> { curX = n.x3; curY = n.y3 }
                                is PathNode.RelativeCurveTo -> { curX += n.dx3; curY += n.dy3 }
                                is PathNode.ReflectiveCurveTo -> { curX = n.x2; curY = n.y2 }
                                is PathNode.RelativeReflectiveCurveTo -> { curX += n.dx2; curY += n.dy2 }
                                is PathNode.QuadTo -> { curX = n.x2; curY = n.y2 }
                                is PathNode.RelativeQuadTo -> { curX += n.dx2; curY += n.dy2 }
                                is PathNode.ReflectiveQuadTo -> { curX = n.x; curY = n.y }
                                is PathNode.RelativeReflectiveQuadTo -> { curX += n.dx; curY += n.dy }
                                is PathNode.ArcTo -> { curX = n.arcStartX; curY = n.arcStartY }
                                is PathNode.RelativeArcTo -> { curX += n.arcStartDx; curY += n.arcStartDy }
                                PathNode.Close -> { curX = startX; curY = startY }
                                is PathNode.MoveTo, is PathNode.RelativeMoveTo -> Unit
                            }
                        }
                    }
                }
                if (current.isNotEmpty()) paths.add(current)
            }
            is VectorGroup -> {
                for (i in 0 until node.size) walk(node[i])
            }
        }
    }
    walk(vector.root)
    return paths
}

private fun buildMorphContours(play: ImageVector, pause: ImageVector): List<Pair<FloatArray, FloatArray>> {
    val playSubpaths = extractVectorSubpaths(play)
    val pauseSubpaths = extractVectorSubpaths(pause)
    if (playSubpaths.size != 1 || pauseSubpaths.size != 2) return emptyList()

    val triangle = sampleOutline(playSubpaths[0].toPath())
    if (triangle.isEmpty()) return emptyList()
    var left = triangle[0].x
    var right = left
    for (point in triangle) {
        left = minOf(left, point.x)
        right = maxOf(right, point.x)
    }
    val cut = left + (right - left) * MorphGeometry.SplitFraction
    val barPolygons = pauseSubpaths.map { sampleOutline(it.toPath()) }
        .sortedBy { poly -> poly.minOf { p -> p.x } }

    val result = ArrayList<Pair<FloatArray, FloatArray>>(2)
    for (side in 0..1) {
        val half = clipAtCut(triangle, cut, side == 0)
        if (half.isEmpty()) return emptyList()
        var top = half[0]
        var bottom = half[0]
        for (point in half) {
            if (point.x == cut) {
                if (top.x != cut || point.y < top.y) top = point
                if (bottom.x != cut || point.y > bottom.y) bottom = point
            }
        }
        val bar = barPolygons[side]
        var faceX = bar[0].x
        for (point in bar) faceX = if (side == 0) maxOf(faceX, point.x) else minOf(faceX, point.x)
        val faceTop = Offset(faceX, pause.viewportHeight * MorphGeometry.FaceTop)
        val faceBottom = Offset(faceX, pause.viewportHeight * MorphGeometry.FaceBottom)
        val from = if (side == 0) outerChain(half, bottom, top) else outerChain(half, top, bottom)
        val to = if (side == 0) outerChain(bar, faceBottom, faceTop) else outerChain(bar, faceTop, faceBottom)
        result.add(Pair(from, to))
    }
    return result
}

private fun sampleOutline(path: Path): List<Offset> {
    val measure = PathMeasure()
    measure.setPath(path, forceClosed = true)
    val length = measure.length
    if (length <= 0f) return emptyList()
    val points = List(MorphGeometry.OutlineSamples) {
        measure.getPosition(length * it / MorphGeometry.OutlineSamples)
    }
    var area = 0f
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i + 1) % points.size]
        area += a.x * b.y - a.y * b.x
    }
    return if (area < 0f) points.asReversed() else points
}

private fun clipAtCut(points: List<Offset>, cut: Float, left: Boolean): List<Offset> {
    val result = ArrayList<Offset>()
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i + 1) % points.size]
        val aInside = if (left) a.x <= cut else a.x >= cut
        val bInside = if (left) b.x <= cut else b.x >= cut
        if (aInside) result.add(a)
        if (aInside != bInside && b.x != a.x) {
            val t = (cut - a.x) / (b.x - a.x)
            result.add(Offset(cut, a.y + (b.y - a.y) * t))
        }
    }
    return result
}

private fun outerChain(points: List<Offset>, start: Offset, end: Offset): FloatArray {
    fun nearest(target: Offset): Int {
        var best = 0
        var distance = Float.POSITIVE_INFINITY
        for (i in points.indices) {
            val dx = points[i].x - target.x
            val dy = points[i].y - target.y
            val candidate = dx * dx + dy * dy
            if (candidate < distance) {
                distance = candidate
                best = i
            }
        }
        return best
    }
    val chain = ArrayList<Offset>()
    chain.add(start)
    var i = nearest(start)
    val last = nearest(end)
    while (i != last) {
        chain.add(points[i])
        i = (i + 1) % points.size
    }
    chain.add(end)
    val distances = FloatArray(chain.size)
    for (j in 1 until chain.size) {
        val dx = chain[j].x - chain[j - 1].x
        val dy = chain[j].y - chain[j - 1].y
        distances[j] = distances[j - 1] + sqrt(dx * dx + dy * dy)
    }
    val result = FloatArray(MorphGeometry.OuterChainSamples * 2)
    var segment = 1
    for (j in 0 until MorphGeometry.OuterChainSamples) {
        val d = distances[distances.size - 1] * j / (MorphGeometry.OuterChainSamples - 1)
        while (segment < distances.size - 1 && distances[segment] < d) segment++
        val span = distances[segment] - distances[segment - 1]
        val t = if (span > 0f) (d - distances[segment - 1]) / span else 0f
        result[2 * j] = chain[segment - 1].x + (chain[segment].x - chain[segment - 1].x) * t
        result[2 * j + 1] = chain[segment - 1].y + (chain[segment].y - chain[segment - 1].y) * t
    }
    return result
}
