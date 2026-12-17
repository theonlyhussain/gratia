package com.gratia.music.ui.lyrics

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gratia.music.lyrics.LyricLine
import com.gratia.music.lyrics.LyricWord
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Measures the real thing on the JVM: the production lyric components and a
 * real lazy list, laid out by Compose itself, so the centreing claims are
 * checked against actual measured geometry instead of read out of the code.
 *
 * sdk 30 keeps every blur/RenderEffect path off (the app gates it behind API
 * 31), which is the one part Robolectric cannot draw; layout is identical.
 * The framework Application stands in for [com.gratia.music.GratiaApp], whose
 * WorkManager startup has nothing to do with a layout measurement.
 *
 * Native graphics mode is what makes text layout real here: the legacy
 * shadowed graphics give glyphs a zero advance, so nothing could ever wrap
 * and every centering measurement would be a rounding artifact.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class)
class LyricLayoutBehaviorTest {

    @get:Rule
    val compose = createComposeRule()

    /** A panel the size of a small lyrics area: 300 wide, 500 tall. */
    private val panelWidth = 300.dp
    private val panelHeight = 500.dp

    /** The reading anchor — 22% of the panel, as [SyncedLyricsView] sets it. */
    private val anchor = panelHeight * LYRIC_ANCHOR_FRACTION

    private fun shortWordSyncedLine() = LyricLine(
        startMs = 0,
        text = "Oh",
        words = listOf(LyricWord(0, 1_000, "Oh")),
    )

    // ── §3: the production components fill the row so the row can centre ──

    @Test
    fun theWordSyncedLineFillsTheRowSoTheCentreCanAct() {
        val clock = mutableStateOf(500L)
        compose.setContent {
            Box(Modifier.size(width = panelWidth, height = 120.dp)) {
                SweptLyricsLine(
                    line = shortWordSyncedLine(),
                    clock = clock,
                    style = lyricTextStyle(synced = true, textAlign = TextAlign.Center),
                    textAlign = TextAlign.Center,
                    glowAlpha = 0f,
                )
            }
        }
        compose.waitForIdle()

        // The bloom is off on this sdk, so the unsung and lit copies remain.
        val copies = compose.onAllNodes(hasText("Oh"), useUnmergedTree = true)
        assertTrue("expected the stacked copies of the line", copies.fetchSemanticsNodes().size >= 2)
        for (index in 0 until copies.fetchSemanticsNodes().size) {
            val bounds = copies[index].getUnclippedBoundsInRoot()
            assertEquals(
                "copy $index does not span the row, so the row cannot centre it",
                panelWidth.value, (bounds.right - bounds.left).value, 0.5f
            )
        }
    }

    @Test
    fun thePlainLinePathFillsTheRowTheSameWay() {
        val clock = mutableStateOf(0L)
        val plainLine = LyricLine(startMs = 0, text = "Oh") // no word timings: plain path
        compose.setContent {
            Box(Modifier.size(width = panelWidth, height = 120.dp)) {
                LyricsLine(
                    line = plainLine,
                    isActiveLine = true,
                    nextLineStartMs = null,
                    clock = clock,
                    focusSide = LyricFocusSide.Active,
                    textAlign = TextAlign.Center,
                )
            }
        }
        compose.waitForIdle()

        val bounds = compose.onAllNodes(hasText("Oh"), useUnmergedTree = true)[0]
            .getUnclippedBoundsInRoot()
        assertEquals(
            "the plain path does not span the row",
            panelWidth.value, (bounds.right - bounds.left).value, 0.5f
        )
    }

    // ── §3: why full width is what makes the centreing real ──────────────

    @Test
    fun aCentredGlyphRunIsMeasuredAgainstTheRowNotItsOwnWidestLine() {
        var filled: TextLayoutResult? = null
        var shrinkWrapped: TextLayoutResult? = null

        compose.setContent {
            Column(Modifier.width(300.dp)) {
                Text(
                    text = "Oh",
                    textAlign = TextAlign.Center,
                    onTextLayout = { filled = it },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "Oh",
                    textAlign = TextAlign.Center,
                    onTextLayout = { shrinkWrapped = it },
                )
            }
        }
        compose.waitForIdle()

        val filledLayout = requireNotNull(filled) { "the full-width text never laid out" }
        val wrapLayout = requireNotNull(shrinkWrapped) { "the shrink-wrapped text never laid out" }

        // Full width: the box is the row, so the glyphs sit inside it with the
        // inset centreing implies.
        assertEquals(300f, filledLayout.size.width.toFloat(), 1f)
        val inset = filledLayout.getLineLeft(0)
        assertTrue("a centred line sits flush left: $inset", inset > 1f)
        val lineWidth = filledLayout.getLineRight(0) - filledLayout.getLineLeft(0)
        assertEquals(
            "the line is not centred in the row",
            (filledLayout.size.width - lineWidth) / 2f,
            inset,
            1f,
        )

        // Without full width the box IS the text, so the line starts at its own
        // left edge — left-aligned whatever TextAlign says. This is the state
        // the lyric line used to be in, and the reason short lines sat left.
        assertTrue(
            "shrink-wrapped box should hug the text",
            wrapLayout.size.width < filledLayout.size.width
        )
        assertEquals("shrink-wrapped glyphs cannot centre", 0f, wrapLayout.getLineLeft(0), 1f)
    }

    @Test
    fun wrappingIsIdenticalWithAndWithoutTheFullWidthModifier() {
        // Long enough to wrap under any font metrics: Robolectric's synthetic
        // glyph advances come to well under a tenth of a pixel per character,
        // so a paragraph many screens wide is needed before the 300px row
        // actually breaks — a real font would wrap this dozens of times.
        val longLine = List(400) { "every little light we carry" }.joinToString(" ")

        var filled: TextLayoutResult? = null
        var shrinkWrapped: TextLayoutResult? = null

        compose.setContent {
            Column(Modifier.width(300.dp)) {
                Text(
                    text = longLine,
                    textAlign = TextAlign.Center,
                    onTextLayout = { filled = it },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = longLine,
                    textAlign = TextAlign.Center,
                    onTextLayout = { shrinkWrapped = it },
                )
            }
        }
        compose.waitForIdle()

        val a = requireNotNull(filled)
        val b = requireNotNull(shrinkWrapped)
        assertTrue(
            "the long line should wrap at all: lineCount=${a.lineCount} " +
                "size=${a.size} constraints=${a.layoutInput.constraints} " +
                "textLen=${a.layoutInput.text.length} " +
                "maxIntrinsic=? lines=[" + (0 until a.lineCount).joinToString(",") { i ->
                    "${a.getLineStart(i)}..${a.getLineEnd(i)}"
                } + "]",
            a.lineCount > 1
        )
        // Both texts were laid out against the same bounded width — the whole
        // reason full width cannot change where a line breaks.
        assertEquals(
            "the two paths were not wrapped against the same width",
            b.layoutInput.constraints.maxWidth, a.layoutInput.constraints.maxWidth
        )
        assertEquals(
            "full width changed how the line wraps",
            b.lineCount, a.lineCount
        )
        for (lineIndex in 0 until a.lineCount) {
            assertEquals(
                "break $lineIndex moved",
                b.getLineStart(lineIndex), a.getLineStart(lineIndex)
            )
            assertEquals(
                "break $lineIndex moved",
                b.getLineEnd(lineIndex), a.getLineEnd(lineIndex)
            )
        }
    }

    // ── §1/scroll: the real list places the row where the anchor says ────

    @Test
    fun theRealListLandsARowAtTheAnchorSpace() {
        val listState = LazyListState()

        compose.setContent {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = anchor, bottom = panelHeight - anchor),
            ) {
                items(10) { index ->
                    Box(Modifier.fillMaxWidth().height(60.dp)) {
                        Text("row $index", Modifier.align(Alignment.TopStart))
                    }
                }
            }
        }
        compose.waitForIdle()

        // At rest the first row sits below the leading padding, at the anchor —
        // this is where a lyric line waits for the singing to start.
        assertEquals(
            "the resting first row is not at the anchor",
            anchor.value,
            compose.onAllNodes(hasText("row 0"), useUnmergedTree = true)[0]
                .getUnclippedBoundsInRoot().top.value,
            0.5f,
        )

        // Exactly what production runs: anchorOffset comes back 0 because the
        // list's own leading padding IS the anchor, so the scroll asks for no
        // extra offset — and the row still has to arrive at the anchor, not at
        // the top edge of the panel.
        val anchorOffset = lyricAnchorOffset(
            viewportHeight = panelHeight.value.toInt(),
            beforeContentPadding = anchor.value.toInt(),
        )
        assertEquals("the anchor should be carried by the padding alone", 0, anchorOffset)
        runBlocking { listState.scrollToItem(5, -anchorOffset) }
        compose.waitForIdle()

        assertEquals(
            "the scrolled-to row missed the anchor",
            anchor.value,
            compose.onAllNodes(hasText("row 5"), useUnmergedTree = true)[0]
                .getUnclippedBoundsInRoot().top.value,
            0.5f,
        )
    }
}
