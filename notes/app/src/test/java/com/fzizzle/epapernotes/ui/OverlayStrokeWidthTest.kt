package com.fzizzle.epapernotes.ui

import com.fzizzle.epapernotes.ink.*
import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayStrokeWidthTest {
    private val points = listOf(StrokePoint(1f, 1f, 1f))
    @Test fun aResizedHighlighterScalesItsOverlayWidth() {
        for (scale in listOf(.5f, 1f, 2f)) {
            assertEquals(24f * scale, overlayStrokeWidthPx(Stroke(StrokeKind.HIGHLIGHTER, points, scale), 1f, 2f), .001f)
        }
    }

    @Test fun aPenStrokeUsesPressureAndWidthScale() {
        val pen = Stroke(StrokeKind.PEN, points, 2f)
        for (p in listOf(0f, .5f, 1f)) assertEquals(pen.widthAt(p) * 3f, overlayStrokeWidthPx(pen, p, 3f), .001f)
    }
}
