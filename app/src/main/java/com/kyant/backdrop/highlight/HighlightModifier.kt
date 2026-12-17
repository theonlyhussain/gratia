/*
 * Copyright 2025 Kyant
 * Modified by Gratia Music (2026) to guard non-positive canvas dimensions.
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
package com.kyant.backdrop.highlight

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.fastCoerceAtMost
import com.kyant.backdrop.RuntimeShaderCacheImpl
import com.kyant.backdrop.internal.ShapeProvider
import com.kyant.backdrop.internal.blur
import com.kyant.backdrop.internal.clipOutline
import com.kyant.backdrop.internal.setRuntimeShader
import com.kyant.backdrop.isRuntimeShaderSupported
import kotlin.math.ceil

/** Draws the specular directional highlight rim around [shape] without sampling a backdrop. */
fun Modifier.backdropHighlight(
    shape: () -> Shape,
    highlight: () -> Highlight? = { Highlight.Default },
): Modifier = then(HighlightElement(ShapeProvider(shape), highlight))

internal class HighlightElement(
    val shapeProvider: ShapeProvider,
    val highlight: () -> Highlight?
) : ModifierNodeElement<HighlightNode>() {

    override fun create(): HighlightNode {
        return HighlightNode(shapeProvider, highlight)
    }

    override fun update(node: HighlightNode) {
        val shapeChanged = node.shapeProvider != shapeProvider
        val highlightChanged = node.highlight != highlight
        node.shapeProvider = shapeProvider
        node.highlight = highlight
        if (shapeChanged || highlightChanged) {
            node.markDirty()
            node.invalidateDraw()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "highlight"
        properties["shapeProvider"] = shapeProvider
        properties["highlight"] = highlight
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HighlightElement) return false
        if (shapeProvider != other.shapeProvider) return false
        if (highlight != other.highlight) return false
        return true
    }

    override fun hashCode(): Int {
        var result = shapeProvider.hashCode()
        result = 31 * result + highlight.hashCode()
        return result
    }
}

internal class HighlightNode(
    var shapeProvider: ShapeProvider,
    var highlight: () -> Highlight?
) : DrawModifierNode, Modifier.Node() {

    override val shouldAutoInvalidate: Boolean = false

    private var highlightLayer: GraphicsLayer? = null

    private val paint = Paint().apply {
        style = PaintingStyle.Stroke
    }
    private var clipPath: Path? = null

    private val runtimeShaderCache = RuntimeShaderCacheImpl()

    private var cachedWidthPx = Float.NaN
    private var cachedHeightPx = Float.NaN
    private var cachedDensity = Float.NaN
    private var cachedLayoutDir: androidx.compose.ui.unit.LayoutDirection? = null
    private var cachedShape: Shape? = null
    private var cachedHighlight: Highlight? = null
    private var cacheDirty = true

    fun markDirty() {
        cacheDirty = true
    }

    override fun ContentDrawScope.draw() {
        val hl = highlight()
        if (hl == null || hl.width.value <= 0f || size.width <= 0f || size.height <= 0f) {
            return drawContent()
        }

        drawContent()

        val layer = highlightLayer ?: return
        val sz = size
        val density: Density = this
        val layoutDirection = layoutDirection
        val shape = shapeProvider.shape

        val needsRecord = cacheDirty ||
            cachedWidthPx != sz.width ||
            cachedHeightPx != sz.height ||
            cachedDensity != density.density ||
            cachedLayoutDir != layoutDirection ||
            cachedShape != shape ||
            cachedHighlight != hl

        if (needsRecord) {
            val safeSize = IntSize(
                (ceil(sz.width).toInt() + 2).coerceAtLeast(1),
                (ceil(sz.height).toInt() + 2).coerceAtLeast(1)
            )

            val outline = shape.createOutline(sz, layoutDirection, density)
            val path = if (outline is Outline.Rounded) {
                clipPath ?: Path().also { clipPath = it }
            } else {
                null
            }

            configurePaint(hl)

            layer.alpha = hl.alpha
            layer.blendMode = hl.style.blendMode
            layer.record(safeSize) {
                translate(1f, 1f) {
                    val canvas = drawContext.canvas
                    canvas.save()
                    canvas.clipOutline(outline, path)
                    canvas.drawOutline(outline, paint)
                    canvas.restore()
                }
            }

            cachedWidthPx = sz.width
            cachedHeightPx = sz.height
            cachedDensity = density.density
            cachedLayoutDir = layoutDirection
            cachedShape = shape
            cachedHighlight = hl
            cacheDirty = false
        }

        translate(-1f, -1f) {
            drawLayer(layer)
        }
    }

    override fun onAttach() {
        val graphicsContext = requireGraphicsContext()
        highlightLayer = graphicsContext.createGraphicsLayer()
    }

    override fun onDetach() {
        val graphicsContext = requireGraphicsContext()
        highlightLayer?.let { layer ->
            graphicsContext.releaseGraphicsLayer(layer)
            highlightLayer = null
        }
        clipPath = null
        runtimeShaderCache.clear()
    }

    private fun DrawScope.configurePaint(highlight: Highlight) {
        paint.color = highlight.style.color
        paint.strokeWidth = ceil(highlight.width.toPx().fastCoerceAtMost(size.minDimension / 2f)) * 2f
        paint.blur(highlight.blurRadius.toPx())
        if (isRuntimeShaderSupported()) {
            val shader = with(highlight.style) {
                createShader(
                    shape = shapeProvider.shape,
                    runtimeShaderCache = runtimeShaderCache
                )
            }
            paint.setRuntimeShader(shader)
        } else {
            paint.setRuntimeShader(null)
        }
    }
}
