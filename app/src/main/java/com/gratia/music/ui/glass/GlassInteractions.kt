/*
 * Copyright 2025 Kyant
 * Adapted for Gratia Music (2026) — Kotlin 2.0.21, Compose 1.7, and safe RuntimeShader fallback.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.gratia.music.ui.glass

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastFirstOrNull
import com.kyant.backdrop.RuntimeShader
import com.kyant.backdrop.RuntimeShaderHealth
import com.kyant.backdrop.asComposeShader
import com.kyant.backdrop.createRuntimeShaderOrNull
import com.kyant.backdrop.isRuntimeShaderSupported
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Spring-damped continuous drag & selection controller for interactive glass capsules
 * (adapted from Kyant0/AndroidLiquidGlass `DampedDragAnimation`).
 */
class DampedDragAnimation(
    private val animationScope: CoroutineScope,
    val initialValue: Float,
    val valueRange: ClosedRange<Float>,
    val visibilityThreshold: Float,
    val initialScale: Float,
    val pressedScale: Float,
    val reduceMotion: Boolean = false,
    val onDragStarted: DampedDragAnimation.(position: Offset) -> Unit = {},
    val onDragStopped: DampedDragAnimation.() -> Unit = {},
    val onDrag: DampedDragAnimation.(size: IntSize, dragAmount: Offset) -> Unit = { _, _ -> },
) {
    private val valueAnimationSpec = spring(1f, 1000f, visibilityThreshold)
    private val velocityAnimationSpec = spring(0.5f, 300f, visibilityThreshold * 10f)
    private val pressProgressAnimationSpec = spring(1f, 1000f, 0.001f)
    private val scaleXAnimationSpec = spring(0.6f, 250f, 0.001f)
    private val scaleYAnimationSpec = spring(0.7f, 250f, 0.001f)

    private val valueAnimation = Animatable(initialValue, visibilityThreshold)
    private val velocityAnimation = Animatable(0f, 5f)
    private val pressProgressAnimation = Animatable(0f, 0.001f)
    private val scaleXAnimation = Animatable(initialScale, 0.001f)
    private val scaleYAnimation = Animatable(initialScale, 0.001f)

    private val mutatorMutex = MutatorMutex()
    private val velocityTracker = VelocityTracker()

    private var latestTargetValue: Float = initialValue

    val value: Float get() = valueAnimation.value
    val progress: Float get() {
        val span = valueRange.endInclusive - valueRange.start
        return if (span == 0f) 0f else ((value - valueRange.start) / span).coerceIn(0f, 1f)
    }
    val targetValue: Float get() = latestTargetValue
    val pressProgress: Float get() = pressProgressAnimation.value
    val scaleX: Float get() = scaleXAnimation.value
    val scaleY: Float get() = scaleYAnimation.value
    val velocity: Float get() = velocityAnimation.value

    val modifier: Modifier = Modifier.pointerInput(Unit) {
        inspectHorizontalDragGestures(
            onDragStart = { down ->
                onDragStarted(down.position)
                press()
            },
            onDragEnd = {
                onDragStopped()
                release()
            },
            onDragCancel = {
                onDragStopped()
                release()
            },
        ) { change, dragAmount ->
            change.consume()
            onDrag(size, dragAmount)
        }
    }

    fun press() {
        velocityTracker.resetTracking()
        if (reduceMotion) {
            animationScope.launch {
                pressProgressAnimation.snapTo(1f)
            }
            return
        }
        animationScope.launch {
            launch { pressProgressAnimation.animateTo(1f, pressProgressAnimationSpec) }
            launch { scaleXAnimation.animateTo(pressedScale, scaleXAnimationSpec) }
            launch { scaleYAnimation.animateTo(pressedScale, scaleYAnimationSpec) }
        }
    }

    fun release() {
        if (reduceMotion) {
            animationScope.launch {
                pressProgressAnimation.snapTo(0f)
                scaleXAnimation.snapTo(initialScale)
                scaleYAnimation.snapTo(initialScale)
            }
            return
        }
        animationScope.launch {
            withFrameNanos { }
            if (value != targetValue) {
                val threshold = (valueRange.endInclusive - valueRange.start) * 0.025f
                snapshotFlow { valueAnimation.value }
                    .filter { abs(it - valueAnimation.targetValue) < threshold }
                    .first()
            }
            launch { pressProgressAnimation.animateTo(0f, pressProgressAnimationSpec) }
            launch { scaleXAnimation.animateTo(initialScale, scaleXAnimationSpec) }
            launch { scaleYAnimation.animateTo(initialScale, scaleYAnimationSpec) }
        }
    }

    fun updateValue(value: Float) {
        val target = value.coerceIn(valueRange)
        latestTargetValue = target
        animationScope.launch {
            if (reduceMotion) {
                valueAnimation.snapTo(target)
            } else {
                valueAnimation.animateTo(target, valueAnimationSpec) { updateVelocity() }
            }
        }
    }

    fun snapToValue(value: Float) {
        val target = value.coerceIn(valueRange)
        latestTargetValue = target
        animationScope.launch {
            mutatorMutex.mutate {
                valueAnimation.snapTo(target)
                velocityAnimation.snapTo(0f)
            }
        }
    }

    fun animateToValue(value: Float) {
        val target = value.coerceIn(valueRange)
        latestTargetValue = target
        animationScope.launch {
            mutatorMutex.mutate {
                if (reduceMotion) {
                    valueAnimation.snapTo(target)
                    velocityAnimation.snapTo(0f)
                    pressProgressAnimation.snapTo(0f)
                    scaleXAnimation.snapTo(initialScale)
                    scaleYAnimation.snapTo(initialScale)
                } else {
                    press()
                    launch { valueAnimation.animateTo(target, valueAnimationSpec) }
                    if (velocity != 0f) {
                        launch { velocityAnimation.animateTo(0f, velocityAnimationSpec) }
                    }
                    release()
                }
            }
        }
    }

    private fun updateVelocity() {
        val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.001f)
        velocityTracker.addPosition(
            System.currentTimeMillis(),
            Offset(value, 0f)
        )
        val targetVelocity = velocityTracker.calculateVelocity().x / span
        animationScope.launch { velocityAnimation.animateTo(targetVelocity, velocityAnimationSpec) }
    }
}

/**
 * Touch-following radial glass specular highlight (adapted from Kyant0/AndroidLiquidGlass
 * `InteractiveHighlight`) with API 33 AGSL shader and clean BlendMode.Plus fallback.
 */
class InteractiveHighlight(
    val animationScope: CoroutineScope,
    val reduceMotion: Boolean = false,
    val position: (size: Size, offset: Offset) -> Offset = { _, offset -> offset },
) {
    private val pressProgressAnimationSpec = spring(0.5f, 300f, 0.001f)
    private val positionAnimationSpec = spring(0.5f, 300f, Offset.VisibilityThreshold)

    private val pressProgressAnimation = Animatable(0f, 0.001f)
    private val positionAnimation =
        Animatable(Offset.Zero, Offset.VectorConverter, Offset.VisibilityThreshold)

    private var startPosition = Offset.Zero
    val pressProgress: Float get() = pressProgressAnimation.value
    val offset: Offset get() = positionAnimation.value - startPosition

    private val shader: RuntimeShader? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && isRuntimeShaderSupported()) {
            createRuntimeShaderOrNull(
                """
uniform float2 size;
layout(color) uniform half4 color;
uniform float radius;
uniform float2 position;

half4 main(float2 coord) {
    float dist = distance(coord, position);
    float intensity = smoothstep(radius, radius * 0.5, dist);
    return color * intensity;
}"""
            )
        } else {
            null
        }

    val modifier: Modifier =
        Modifier.drawWithContent {
            val progress = pressProgressAnimation.value
            if (progress > 0f && size.width > 0f && size.height > 0f) {
                val sh = shader
                if (sh != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && isRuntimeShaderSupported()) {
                    var rendered = false
                    try {
                        sh.apply {
                            val resolvedPos = position(size, positionAnimation.value)
                            setFloatUniform("size", size.width, size.height)
                            setColorUniform("color", Color.White.copy(alpha = 0.16f * progress))
                            setFloatUniform("radius", size.minDimension * 1.5f)
                            setFloatUniform(
                                "position",
                                resolvedPos.x.fastCoerceIn(0f, size.width),
                                resolvedPos.y.fastCoerceIn(0f, size.height)
                            )
                        }
                        drawRect(
                            Color.White.copy(alpha = 0.08f * progress),
                            blendMode = BlendMode.Plus
                        )
                        drawRect(
                            ShaderBrush(sh.asComposeShader()),
                            blendMode = BlendMode.Plus
                        )
                        rendered = true
                    } catch (t: Throwable) {
                        RuntimeShaderHealth.markBroken(t)
                    }
                    if (!rendered) {
                        drawRect(
                            Color.White.copy(alpha = 0.22f * progress),
                            blendMode = BlendMode.Plus
                        )
                    }
                } else {
                    drawRect(
                        Color.White.copy(alpha = 0.22f * progress),
                        blendMode = BlendMode.Plus
                    )
                }
            }
            drawContent()
        }

    internal fun onPointerDownStart(downPosition: Offset) {
        startPosition = downPosition
        animationScope.launch {
            if (reduceMotion) {
                pressProgressAnimation.snapTo(1f)
                positionAnimation.snapTo(startPosition)
            } else {
                launch { pressProgressAnimation.animateTo(1f, pressProgressAnimationSpec) }
                launch { positionAnimation.snapTo(startPosition) }
            }
        }
    }

    internal fun onPointerMove(position: Offset) {
        animationScope.launch { positionAnimation.snapTo(position) }
    }

    internal fun onPointerFinish() {
        animationScope.launch {
            if (reduceMotion) {
                pressProgressAnimation.snapTo(0f)
                positionAnimation.snapTo(startPosition)
            } else {
                launch { pressProgressAnimation.animateTo(0f, pressProgressAnimationSpec) }
                launch { positionAnimation.animateTo(startPosition, positionAnimationSpec) }
            }
        }
    }

    val gestureModifier: Modifier =
        Modifier.pointerInput(animationScope, reduceMotion) {
            inspectHorizontalDragGestures(
                onDragStart = { down -> onPointerDownStart(down.position) },
                onDragEnd = { onPointerFinish() },
                onDragCancel = { onPointerFinish() },
            ) { change, _ ->
                onPointerMove(change.position)
            }
        }
}

/**
 * Coordinates both [InteractiveHighlight] and [DampedDragAnimation] inside a single
 * pointer input pass so they never compete to consume events.
 */
fun Modifier.liquidGlassHorizontalDragCoordinator(
    dampedDrag: DampedDragAnimation,
    interactiveHighlight: InteractiveHighlight,
): Modifier = this.pointerInput(dampedDrag, interactiveHighlight) {
    inspectHorizontalDragGestures(
        onDragStart = { down ->
            interactiveHighlight.onPointerDownStart(down.position)
            dampedDrag.onDragStarted(dampedDrag, down.position)
            dampedDrag.press()
        },
        onDragEnd = {
            interactiveHighlight.onPointerFinish()
            dampedDrag.onDragStopped(dampedDrag)
            dampedDrag.release()
        },
        onDragCancel = {
            interactiveHighlight.onPointerFinish()
            dampedDrag.onDragStopped(dampedDrag)
            dampedDrag.release()
        },
    ) { change, dragAmount ->
        change.consume()
        interactiveHighlight.onPointerMove(change.position)
        dampedDrag.onDrag(dampedDrag, size, dragAmount)
    }
}

/**
 * Waits for horizontal touch slop before claiming a drag gesture so normal icon taps
 * remain crisp and accidental micro-jitters never hijack tab clicks.
 * Runs cleanly on [PointerEventPass.Initial] throughout so child clickables never drop drag events.
 */
suspend fun PointerInputScope.inspectHorizontalDragGestures(
    onDragStart: (down: PointerInputChange) -> Unit = {},
    onDragEnd: (change: PointerInputChange) -> Unit = {},
    onDragCancel: () -> Unit = {},
    onDrag: (change: PointerInputChange, dragAmount: Offset) -> Unit
) {
    val touchSlop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val pointer = down.id
        var started: PointerInputChange? = null

        while (started == null) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.fastFirstOrNull { it.id == pointer } ?: return@awaitEachGesture
            if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                return@awaitEachGesture
            }
            val totalDelta = change.position - down.position
            if (abs(totalDelta.x) >= touchSlop && abs(totalDelta.x) > abs(totalDelta.y)) {
                change.consume()
                started = change
            }
        }

        val firstDrag = started ?: return@awaitEachGesture
        onDragStart(down)
        onDrag(firstDrag, firstDrag.position - down.position)

        val upEvent = dragLoopInitial(
            pointerId = firstDrag.id,
            onDrag = { change -> onDrag(change, change.positionChange()) }
        )
        if (upEvent == null) {
            onDragCancel()
        } else {
            onDragEnd(upEvent)
        }
    }
}

private suspend fun AwaitPointerEventScope.dragLoopInitial(
    pointerId: PointerId,
    onDrag: (PointerInputChange) -> Unit
): PointerInputChange? {
    var pointer = pointerId
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.fastFirstOrNull { it.id == pointer } ?: return null
        if (change.changedToUpIgnoreConsumed()) {
            change.consume()
            val otherDown = event.changes.fastFirstOrNull { it.pressed }
            if (otherDown == null) {
                return change
            } else {
                pointer = otherDown.id
            }
        } else {
            if (change.previousPosition != change.position) {
                onDrag(change)
            }
            change.consume()
            pointer = change.id
        }
    }
}
