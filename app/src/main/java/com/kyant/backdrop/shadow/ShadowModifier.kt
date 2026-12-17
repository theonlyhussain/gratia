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
package com.kyant.backdrop.shadow

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import com.kyant.backdrop.internal.ShapeProvider
import com.kyant.backdrop.internal.blur
import kotlin.math.ceil

internal class ShadowElement(
    val shapeProvider: ShapeProvider,
    val shadow: () -> Shadow?
) : ModifierNodeElement<ShadowNode>() {

    override fun create(): ShadowNode {
        return ShadowNode(shapeProvider, shadow)
    }

    override fun update(node: ShadowNode) {
        val shapeChanged = node.shapeProvider != shapeProvider
        val shadowChanged = node.shadow != shadow
        node.shapeProvider = shapeProvider
        node.shadow = shadow
        if (shapeChanged || shadowChanged) {
            node.markDirty()
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "shadow"
        properties["shapeProvider"] = shapeProvider
        properties["shadow"] = shadow
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ShadowElement) return false
        if (shapeProvider != other.shapeProvider) return false
        if (shadow != other.shadow) return false
        return true
    }

    override fun hashCode(): Int {
        var result = shapeProvider.hashCode()
        result = 31 * result + shadow.hashCode()
        return result
    }
}

internal class ShadowNode(
    var shapeProvider: ShapeProvider,
    var shadow: () -> Shadow?
) : DrawModifierNode, Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false

    private var shadowLayer: GraphicsLayer? = null

    private val paint = Paint()

    private var cachedWidthPx = Float.NaN
    private var cachedHeightPx = Float.NaN
    private var cachedDensity = Float.NaN
    private var cachedLayoutDir: androidx.compose.ui.unit.LayoutDirection? = null
    private var cachedShape: androidx.compose.ui.graphics.Shape? = null
    private var cachedShadow: Shadow? = null
    private var cacheDirty = true

    fun markDirty() {
        cacheDirty = true
    }

    override fun ContentDrawScope.draw() {
        val sh = shadow()
        if (sh == null || size.width <= 0f || size.height <= 0f) {
            return drawContent()
        }

        val layer = shadowLayer
        if (layer != null) {
            val sz = size
            val density: Density = this
            val layoutDirection = layoutDirection

            val radius = sh.radius.toPx()
            val offsetX = sh.offset.x.toPx()
            val offsetY = sh.offset.y.toPx()
            val shape = shapeProvider.shape

            val needsRecord = cacheDirty ||
                cachedWidthPx != sz.width ||
                cachedHeightPx != sz.height ||
                cachedDensity != density.density ||
                cachedLayoutDir != layoutDirection ||
                cachedShape != shape ||
                cachedShadow != sh

            if (needsRecord) {
                val shadowSize = IntSize(
                    ceil(sz.width + radius * 4f + offsetX).toInt().coerceAtLeast(1),
                    ceil(sz.height + radius * 4f + offsetY).toInt().coerceAtLeast(1)
                )
                val outline = shape.createOutline(sz, layoutDirection, density)

                configurePaint(sh)

                layer.alpha = sh.alpha
                layer.blendMode = sh.blendMode
                layer.record(shadowSize) {
                    translate(radius * 2f + offsetX, radius * 2f + offsetY) {
                        val canvas = drawContext.canvas
                        canvas.drawOutline(outline, paint)
                        canvas.translate(-offsetX, -offsetY)
                        canvas.drawOutline(outline, ShadowMaskPaint)
                        canvas.translate(offsetX, offsetY)
                    }
                }

                cachedWidthPx = sz.width
                cachedHeightPx = sz.height
                cachedDensity = density.density
                cachedLayoutDir = layoutDirection
                cachedShape = shape
                cachedShadow = sh
                cacheDirty = false
            }

            translate(-radius * 2f, -radius * 2f) {
                drawLayer(layer)
            }
        }

        drawContent()
    }

    override fun onAttach() {
        val graphicsContext = requireGraphicsContext()
        shadowLayer = graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
        }
    }

    override fun onDetach() {
        val graphicsContext = requireGraphicsContext()
        shadowLayer?.let { layer ->
            graphicsContext.releaseGraphicsLayer(layer)
            shadowLayer = null
        }
    }

    private fun DrawScope.configurePaint(shadow: Shadow) {
        paint.color = shadow.color
        paint.blur(shadow.radius.toPx())
    }
}

private val ShadowMaskPaint = Paint().apply {
    blendMode = BlendMode.Clear
}
