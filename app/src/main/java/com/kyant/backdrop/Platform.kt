/*
 * Copyright 2025 Kyant
 * Modified by Gratia Music (2026) for Kotlin 2.0 / Compose 1.7 compatibility and driver-safe AGSL fallback.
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
package com.kyant.backdrop

import android.os.Build
import android.util.Log
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Tracks runtime AGSL shader health so a GPU driver rejecting shader compilation
 * permanently degrades to the API 31 RenderEffect blur tier rather than crashing.
 * Pattern adapted from QWEA0 Liquid-Glass-Android (`shaderBroken` guard).
 */
object RuntimeShaderHealth {
    private const val TAG = "KyantBackdropShader"

    var isShaderBroken: Boolean by mutableStateOf(false)
        private set

    internal fun markBroken(reason: Throwable? = null) {
        if (!isShaderBroken) {
            isShaderBroken = true
            runCatching {
                Log.w(TAG, "AGSL RuntimeShader disabled after driver failure; falling back to blur tier: ${reason?.message}")
            }
        }
    }

    internal fun resetForTest() {
        isShaderBroken = false
    }
}

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
fun isRenderEffectSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
fun isRuntimeShaderSupported(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !RuntimeShaderHealth.isShaderBroken
