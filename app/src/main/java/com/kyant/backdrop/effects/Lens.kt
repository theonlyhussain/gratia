/*
 * Copyright 2025 Kyant
 * Modified by Gratia Music (2026) to use Compose 1.7 CornerBasedShape directly and add driver-safe shader fallback.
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
package com.kyant.backdrop.effects

import android.os.Build
import androidx.annotation.FloatRange
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.fastCoerceAtLeast
import androidx.compose.ui.util.fastCoerceAtMost
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.RuntimeShaderHealth
import com.kyant.backdrop.internal.RoundedRectRefractionShaderString
import com.kyant.backdrop.internal.RoundedRectRefractionWithDispersionShaderString
import com.kyant.backdrop.internal.RuntimeShaderEffectOrNull
import com.kyant.backdrop.isRuntimeShaderSupported

fun BackdropEffectScope.lens(
    @FloatRange(from = 0.0) refractionHeight: Float,
    @FloatRange(from = 0.0) refractionAmount: Float,
    depthEffect: Boolean = false,
    chromaticAberration: Boolean = false
) {
    if (!isRuntimeShaderSupported() || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    if (refractionHeight <= 0f || refractionAmount <= 0f) return
    if (!size.isSpecified || size.width <= 0f || size.height <= 0f) return

    if (padding > 0f) {
        padding = (padding - refractionHeight).fastCoerceAtLeast(0f)
    }

    val cornerRadii = resolveCornerRadii()
    val shader =
        if (!chromaticAberration) {
            obtainRuntimeShaderOrNull("Refraction", RoundedRectRefractionShaderString)
        } else {
            obtainRuntimeShaderOrNull("RefractionWithDispersion", RoundedRectRefractionWithDispersionShaderString)
        } ?: return

    try {
        shader.apply {
            setFloatUniform("size", size.width, size.height)
            setFloatUniform("offset", -padding, -padding)
            setFloatUniform("cornerRadii", cornerRadii)
            setFloatUniform("refractionHeight", refractionHeight)
            setFloatUniform("refractionAmount", -refractionAmount)
            setFloatUniform("depthEffect", if (depthEffect) 1f else 0f)
            if (chromaticAberration) {
                setFloatUniform("chromaticAberration", 1f)
            }
        }
        val lensEffect = RuntimeShaderEffectOrNull(shader, "content") ?: return
        effect(lensEffect)
    } catch (t: Throwable) {
        RuntimeShaderHealth.markBroken(t)
    }
}

private fun BackdropEffectScope.resolveCornerRadii(): FloatArray {
    val sz = size
    val maxRadius = (sz.minDimension / 2f).coerceAtLeast(0f)
    return when (val s = shape) {
        is AbsoluteRoundedCornerShape -> {
            val topLeft = s.topStart.toPx(sz, this).coerceIn(0f, maxRadius)
            val topRight = s.topEnd.toPx(sz, this).coerceIn(0f, maxRadius)
            val bottomRight = s.bottomEnd.toPx(sz, this).coerceIn(0f, maxRadius)
            val bottomLeft = s.bottomStart.toPx(sz, this).coerceIn(0f, maxRadius)
            floatArrayOf(topLeft, topRight, bottomRight, bottomLeft)
        }
        is CornerBasedShape -> {
            val isLtr = layoutDirection == LayoutDirection.Ltr
            val topLeft = (if (isLtr) s.topStart else s.topEnd).toPx(sz, this).fastCoerceAtMost(maxRadius).coerceAtLeast(0f)
            val topRight = (if (isLtr) s.topEnd else s.topStart).toPx(sz, this).fastCoerceAtMost(maxRadius).coerceAtLeast(0f)
            val bottomRight = (if (isLtr) s.bottomEnd else s.bottomStart).toPx(sz, this).fastCoerceAtMost(maxRadius).coerceAtLeast(0f)
            val bottomLeft = (if (isLtr) s.bottomStart else s.bottomEnd).toPx(sz, this).fastCoerceAtMost(maxRadius).coerceAtLeast(0f)
            floatArrayOf(topLeft, topRight, bottomRight, bottomLeft)
        }
        else -> floatArrayOf(maxRadius, maxRadius, maxRadius, maxRadius)
    }
}
