package com.fzizzle.epapernotes.tools

import com.fzizzle.epapernotes.geometry.Affine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.fzizzle.epapernotes.ink.StrokeKind
import com.fzizzle.epapernotes.ink.StrokeSize
import org.junit.Test

class ToolStateTest {
    @Test fun penAndHighlighterKeepSeparateSizeAndColour() {
        val state = ToolState().apply {
            penSize = StrokeSize.BOLD
            penColour = 0xc0392b
            highlighterSize = StrokeSize.FINE
            highlighterColour = 0x4ce062
        }
        assertEquals(1.5f, state.widthScaleFor(StrokeKind.PEN), 0f)
        assertEquals(.65f, state.widthScaleFor(StrokeKind.HIGHLIGHTER), 0f)
        assertEquals(0xc0392b, state.colourFor(StrokeKind.PEN))
        assertEquals(0x4ce062, state.colourFor(StrokeKind.HIGHLIGHTER))
        assertEquals(LiveStroke(LiveLine.PEN, 0xffc0392b.toInt(), 1.5f), state.liveStroke(Tool.PEN))
        assertEquals(LiveStroke(LiveLine.HIGHLIGHTER, 0xff4ce062.toInt(), .65f), state.liveStroke(Tool.HIGHLIGHTER))
        for (tool in listOf(Tool.ERASER, Tool.LASSO))
            assertEquals(LiveStroke(LiveLine.THIN_GREY, 0xff888888.toInt(), 1f), state.liveStroke(tool))
    }

    @Test fun buttonOneMeansLassoOnlyForThatStroke() {
        val s = ToolState()
        assertEquals(Tool.LASSO, s.strokeTool(PenButton.LASSO_BUTTON))
        assertEquals(Tool.PEN, s.chosen)
        assertEquals(Tool.PEN, s.strokeTool(PenButton.NONE))
    }

    @Test fun eraserEndMeansEraser() {
        assertEquals(Tool.ERASER, ToolState().strokeTool(PenButton.ERASER_END))
    }

    @Test fun selectionPausesFastInk() {
        val s = ToolState()
        assertTrue(s.fastInkOn())
        s.hasSelection = true
        assertFalse(s.fastInkOn())
    }

    @Test fun pasteArmedPausesFastInk() {
        val s = ToolState()
        s.pasteArmed = true
        assertFalse(s.fastInkOn())
    }

    @Test fun snipReturnsToThePreviousTool() {
        val s = ToolState()
        s.chosen = Tool.HIGHLIGHTER
        s.chosen = Tool.SNIP
        assertFalse(s.fastInkOn())
        s.snipDone()
        assertEquals(Tool.HIGHLIGHTER, s.chosen)
        assertTrue(s.fastInkOn())
    }

    @Test fun snipDoneDoesNothingUnlessSnipping() {
        val s = ToolState()
        s.chosen = Tool.HIGHLIGHTER
        s.chosen = Tool.SNIP
        s.snipDone()
        s.chosen = Tool.ERASER
        s.snipDone() // a late or repeated call must not undo the owner's later choice
        assertEquals(Tool.ERASER, s.chosen)
    }

    @Test fun choosingSnipTwiceKeepsTheEarlierTool() {
        val s = ToolState()
        s.chosen = Tool.HIGHLIGHTER
        s.chosen = Tool.SNIP
        s.chosen = Tool.SNIP
        s.snipDone()
        assertEquals(Tool.HIGHLIGHTER, s.chosen)
    }

    @Test fun pasteShowsOnlyWithAClipboard() {
        val s = ToolState()
        assertFalse(s.showPaste)
        s.clipboard = Clipboard(emptyList(), Affine(1f, 0f, 0f, 1f, 0f, 0f))
        assertTrue(s.showPaste)
    }

    @Test fun eraserAndLassoDrawThinGrey() {
        assertEquals(LiveLine.THIN_GREY, liveLine(Tool.ERASER))
        assertEquals(LiveLine.THIN_GREY, liveLine(Tool.LASSO))
        assertEquals(LiveLine.PEN, liveLine(Tool.PEN))
        assertEquals(LiveLine.HIGHLIGHTER, liveLine(Tool.HIGHLIGHTER))
    }
}
