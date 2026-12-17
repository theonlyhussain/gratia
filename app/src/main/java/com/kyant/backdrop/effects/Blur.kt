/*
 * Copyright 2025 Kyant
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
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.isRenderEffectSupported

fun BackdropEffectScope.blur(
    @FloatRange(from = 0.0) radius: Float,
    edgeTreatment: TileMode = TileMode.Clamp
) {
    if (!isRenderEffectSupported() || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    if (radius <= 0f) return

    if (radius > padding) {
        padding = radius
    }

    val androidTileMode = when (edgeTreatment) {
        TileMode.Clamp -> android.graphics.Shader.TileMode.CLAMP
        TileMode.Repeated -> android.graphics.Shader.TileMode.REPEAT
        TileMode.Mirror -> android.graphics.Shader.TileMode.MIRROR
        TileMode.Decal -> android.graphics.Shader.TileMode.DECAL
        else -> android.graphics.Shader.TileMode.CLAMP
    }

    val current = renderEffect?.asAndroidRenderEffect()
    renderEffect = if (current != null) {
        android.graphics.RenderEffect.createBlurEffect(
            radius,
            radius,
            current,
            androidTileMode
        ).asComposeRenderEffect()
    } else {
        android.graphics.RenderEffect.createBlurEffect(
            radius,
            radius,
            androidTileMode
        ).asComposeRenderEffect()
    }
}
