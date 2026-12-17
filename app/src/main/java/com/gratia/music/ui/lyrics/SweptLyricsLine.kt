package com.gratia.music.ui.lyrics

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.gratia.music.lyrics.LyricLine

/**
 * A premium synced lyric line with a progressive gradient reveal.
 *
 * The rendering uses exactly two text copies stacked on top of each other:
 *
 * 1. **The dim base** — the full line drawn at [dimAlpha], representing the
 *    unsung portion. This is always visible and serves as the anchor for
 *    legibility.
 *
 * 2. **The lit overlay** — the same text drawn at full white, clipped from
 *    the left to the current reveal position. A feathered gradient at the
 *    leading edge softens the transition. This copy uses an offscreen
 *    compositing layer so the DstIn blending used for feathering cannot
 *    affect the dim copy beneath.
 *
 * The active word receives a subtle horizontal scale emphasis via a spring
 * animation, giving a natural, physically responsive feel as each word is
 * sung. The scale transform is applied around the word's center without
 * affecting the measured layout, preventing reflow or jitter.
 *
 * Everything is driven by [clock] in the draw phase, so a frame of animation
 * costs a clip and redraw rather than a recomposition.
 *
 * This replaces the previous 3-layer bloom approach which caused text to
 * disappear due to DstOut/DstIn blend-mode conflicts between layers that
 * lacked proper compositing isolation.
 */
@Composable
fun SweptLyricsLine(
    line: LyricLine,
    clock: State<Long>,
    style: TextStyle,
    modifier: Modifier = Modifier,
    dimAlpha: Float = UNSUNG_ALPHA,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    @Suppress("UNUSED_PARAMETER") glowAlpha: Float = GLOW_ALPHA,
    @Suppress("UNUSED_PARAMETER") glowRadius: androidx.compose.ui.unit.Dp = GLOW_RADIUS,
    rise: Boolean = true,
    textAlign: TextAlign = TextAlign.Start
) {
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }

    val density = LocalDensity.current
    val featherPx = with(density) { WIPE_FEATHER.toPx() }

    // --- Active word detection for the spring scale emphasis ---
    // Derived so it only recomposes when the active word index changes, not
    // every frame.
    val activeWordIndex by remember(line, clock) {
        derivedStateOf {
            if (!line.isWordSynced) -1
            else activeWordIndexOf(line, clock.value)
        }
    }

    // Spring-animated scale for the active word. The target flips between
    // 1.0 and WORD_SCALE_ACTIVE; the spring gives it the settling quality
    // described in the reference — a brief swell that eases back naturally.
    val wordScale by animateFloatAsState(
        targetValue = if (activeWordIndex >= 0) WORD_SCALE_ACTIVE else 1f,
        animationSpec = spring(
            dampingRatio = WORD_SCALE_DAMPING,
            stiffness = WORD_SCALE_STIFFNESS
        ),
        label = "WordScale"
    )

    // The sweep modifier: reveals the lit copy up to the current position.
    // Runs inside an offscreen layer so the DstIn feathering cannot bleed
    // into the dim base beneath.
    val sweep = Modifier
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            val position = clock.value
            when {
                // Done: the whole line is lit. Draw content without clipping.
                position >= line.computedEndMs -> drawContent()
                // Not started: nothing to reveal yet. The dim base handles it.
                position <= line.timeMs -> Unit
                // In progress: clip to the revealed portion.
                else -> layout?.let { measured ->
                    sweepTo(measured, line.revealedChars(position), featherPx)
                }
            }
        }

    // The word-emphasis modifier: scales the active word horizontally by a
    // subtle amount around its own center. Applied via drawWithContent so
    // the transform happens in draw-space without affecting layout.
    val wordEmphasis: Modifier = if (!rise || !line.isWordSynced) {
        Modifier
    } else {
        Modifier.drawWithContent {
            val position = clock.value
            val measured = layout
            val wordIdx = activeWordIndexOf(line, position)
            if (measured == null || wordIdx < 0 || wordScale <= 1.001f) {
                drawContent()
            } else {
                drawWithWordScale(measured, line, wordIdx, wordScale) {
                    this@drawWithContent.drawContent()
                }
            }
        }
    }

    Box(
        modifier = modifier,
        contentAlignment = if (textAlign == TextAlign.End) Alignment.TopEnd else Alignment.TopStart
    ) {
        // 1. The dim base: full line at reduced opacity. Always drawn, always
        //    legible. This is the layout-measuring copy.
        Text(
            text = line.text,
            style = style,
            color = Color.White.copy(alpha = dimAlpha),
            maxLines = maxLines,
            overflow = overflow,
            textAlign = textAlign,
            onTextLayout = { layout = it },
            modifier = Modifier.fillMaxWidth()
        )

        // 2. The lit overlay: full-brightness white, progressively revealed.
        //    Sits in its own offscreen layer so the feathered-edge DstIn blending
        //    cannot erase the dim base underneath. Last so it's drawn on top.
        Text(
            text = line.text,
            style = style,
            color = Color.White,
            maxLines = maxLines,
            overflow = overflow,
            textAlign = textAlign,
            modifier = Modifier.fillMaxWidth().then(sweep).then(wordEmphasis)
        )
    }
}

/**
 * Returns the index into [LyricLine.words] of the word being sung at
 * [positionMs], or -1 if no word is active (between words or outside
 * the line's window).
 */
private fun activeWordIndexOf(line: LyricLine, positionMs: Long): Int {
    line.words.forEachIndexed { index, word ->
        if (positionMs >= word.startMs && positionMs < word.endMs) return index
    }
    return -1
}

/**
 * Draws [content] with the active word scaled horizontally by [scale] around
 * its own center, without changing its layout position.
 *
 * Done by clipping the drawing into three bands per visual line:
 * - Before the active word: drawn normally
 * - The active word itself: drawn with a horizontal scale transform
 * - After the active word: drawn normally
 *
 * The scale is applied around the word's horizontal center and vertical
 * midpoint, so the word expands symmetrically and the baseline stays stable.
 * The expansion is small enough (1.5–3%) that it does not overlap neighbours.
 */
private fun ContentDrawScope.drawWithWordScale(
    layout: TextLayoutResult,
    line: LyricLine,
    wordIndex: Int,
    scale: Float,
    content: () -> Unit
) {
    val span = findWordSpan(line, wordIndex) ?: run {
        content()
        return
    }

    for (visualLine in 0 until layout.lineCount) {
        val lineStart = layout.getLineStart(visualLine)
        val lineEnd = layout.getLineEnd(visualLine, visibleEnd = true)
        if (lineEnd <= lineStart) continue
        val top = layout.getLineTop(visualLine)
        val bottom = layout.getLineBottom(visualLine)
        val left = layout.getLineLeft(visualLine)
        val right = layout.getLineRight(visualLine)

        // This visual line doesn't contain the active word — draw normally.
        if (span.last < lineStart || span.first >= lineEnd) {
            clipRect(left, top, right, bottom) { content() }
            continue
        }

        val wordStart = maxOf(span.first, lineStart)
        val wordEnd = minOf(span.last, lineEnd - 1)
        val wordLeft = layout.getBoundingBox(wordStart).left
        val wordRight = layout.getBoundingBox(wordEnd).right
        if (wordRight <= wordLeft) {
            clipRect(left, top, right, bottom) { content() }
            continue
        }

        // Before the word
        if (wordLeft > left) {
            clipRect(left, top, wordLeft, bottom) { content() }
        }
        // After the word
        if (wordRight < right) {
            clipRect(wordRight, top, right, bottom) { content() }
        }
        // The word itself, scaled horizontally around its center.
        // Uses the true glyph bounds from getBoundingBox to avoid cutting
        // or clipping glyphs.
        val wordCenterX = (wordLeft + wordRight) / 2f
        val wordCenterY = (top + bottom) / 2f
        val wordWidth = wordRight - wordLeft
        val extraX = wordWidth * (scale - 1f) / 2f
        clipRect(
            left = wordLeft - extraX,
            top = top,
            right = wordRight + extraX,
            bottom = bottom
        ) {
            val canvas = drawContext.canvas
            canvas.save()
            canvas.translate(wordCenterX, wordCenterY)
            canvas.scale(scale, 1f)
            canvas.translate(-wordCenterX, -wordCenterY)
            content()
            canvas.restore()
        }
    }
}

/**
 * Returns the character range of [wordIndex] in [line.text], walking forward
 * from the beginning to handle repeated words correctly.
 */
private fun findWordSpan(line: LyricLine, wordIndex: Int): IntRange? {
    var offset = 0
    line.words.forEachIndexed { i, w ->
        val start = line.text.indexOf(w.text, offset)
        if (start < 0) return@forEachIndexed
        if (i == wordIndex) {
            val end = (start + w.text.length).coerceAtMost(line.text.length)
            return start until end
        }
        offset = start + w.text.length
    }
    return null
}

/**
 * Reveals [revealedChars] worth of text with a feathered leading edge.
 *
 * Processed one visual line at a time: lines before the boundary are drawn
 * whole, the line at the boundary is clipped with a gradient feather, and
 * lines beyond are left undrawn (the dim base shows through).
 *
 * The feather uses a horizontal gradient from white to transparent applied
 * with DstIn — safe because this runs inside an offscreen layer, so the
 * erase affects only this copy and never the dim base.
 */
private fun ContentDrawScope.sweepTo(
    layout: TextLayoutResult,
    revealedChars: Float,
    featherPx: Float
) {
    val chars = layout.layoutInput.text.length
    if (revealedChars <= 0f) return
    if (revealedChars >= chars) {
        drawContent()
        return
    }

    for (visualLine in 0 until layout.lineCount) {
        val start = layout.getLineStart(visualLine)
        // Beyond the reveal — nothing to draw.
        if (revealedChars <= start) return
        val end = layout.getLineEnd(visualLine, visibleEnd = true)
        val isCutLine = revealedChars < end
        val right = if (isCutLine) {
            horizontalAt(layout, revealedChars, chars)
        } else {
            layout.getLineRight(visualLine)
        }
        val top = layout.getLineTop(visualLine)
        val bottom = layout.getLineBottom(visualLine)
        val left = layout.getLineLeft(visualLine)

        // Draw the revealed portion.
        clipRect(left, top, right, bottom) { this@sweepTo.drawContent() }

        // Feather only the cutting edge, not a fully-revealed visual line.
        if (!isCutLine || featherPx <= 0f) continue

        // The feather gradient: fades the lit text from opaque to transparent
        // over [featherPx] at the leading edge. Scoped to this visual line's
        // vertical band so it cannot affect lines above or below.
        clipRect(top = top, bottom = bottom) {
            drawRect(
                brush = Brush.horizontalGradient(
                    0f to Color.White,
                    1f to Color.Transparent,
                    startX = (right - featherPx).coerceAtLeast(left),
                    endX = right
                ),
                blendMode = BlendMode.DstIn
            )
        }
    }
}

/** The x position the reveal boundary sits at, interpolated between chars. */
private fun horizontalAt(layout: TextLayoutResult, index: Float, chars: Int): Float {
    val whole = index.toInt()
    val fraction = (index - whole).coerceIn(0f, 1f)
    val safe = whole.coerceIn(0, (chars - 1).coerceAtLeast(0))
    val box = layout.getBoundingBox(safe)
    return box.left + box.width * fraction
}

// =============================================================================
// WORD SCALE SPRING PARAMETERS
// =============================================================================

/**
 * The horizontal scale applied to the word being sung.
 *
 * 1.02 = 2% wider. Subtle enough to feel like emphasis rather than
 * distortion; visible enough to give the active word a sense of physical
 * weight as the vocal lands on it.
 */
private const val WORD_SCALE_ACTIVE = 1.02f

/**
 * Spring damping for the word scale animation.
 *
 * Slightly underdamped — the word overshoots a hair and settles, which is
 * the "spring-like response" the reference shows. Not so low that it
 * visibly bounces.
 */
private const val WORD_SCALE_DAMPING = 0.72f

/**
 * Spring stiffness for the word scale animation.
 *
 * Between Medium and MediumLow — quick enough to land within 160–240 ms
 * but soft enough that the settle reads as organic rather than mechanical.
 */
private const val WORD_SCALE_STIFFNESS = Spring.StiffnessMedium
