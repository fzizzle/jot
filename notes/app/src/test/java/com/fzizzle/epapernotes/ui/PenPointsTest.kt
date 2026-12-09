package com.fzizzle.epapernotes.ui

import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.geometry.Pt
import com.fzizzle.epapernotes.ink.StrokeKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PenPointsTest {
    @Test fun sizeAndColourArePassedThroughToTheStroke() {
        val stroke = PenPoints.toStroke(StrokeKind.PEN, 2f, listOf(floatArrayOf(1f, 2f, 3f)), toPdf,
            widthScale = 1.5f, colour = 0x1f618d)!!
        assertEquals(1.5f, stroke.widthScale, 0f)
        assertEquals(0x1f618d, stroke.colour)
        assertEquals(1.2f, stroke.minWidth!!, .001f)
    }

    /** A pretend screen: PDF point = screen pixel / 2. */
    private val toPdf = Affine.scale(0.5f)

    @Test fun pressureIsNormalised() {
        val stroke = PenPoints.toStroke(StrokeKind.PEN, 2f, listOf(floatArrayOf(10f, 10f, 2047.5f)), toPdf)!!
        assertEquals(0.5f, stroke.points.single().pressure, 1e-4f)
    }

    @Test fun pressureIsClamped() {
        val stroke = PenPoints.toStroke(StrokeKind.PEN, 2f, listOf(floatArrayOf(10f, 10f, 9000f), floatArrayOf(12f, 10f, -5f)), toPdf)!!
        assertEquals(1f, stroke.points[0].pressure, 1e-4f)
        assertEquals(0f, stroke.points[1].pressure, 1e-4f)
    }

    @Test fun everyPointIsPlacedInPdfSpace() {
        val stroke = PenPoints.toStroke(StrokeKind.HIGHLIGHTER, 2f, listOf(floatArrayOf(10f, 1200f, 100f), floatArrayOf(20f, 1300f, 100f)), toPdf)!!
        assertEquals(StrokeKind.HIGHLIGHTER, stroke.kind)
        assertEquals(listOf(Pt(5f, 600f), Pt(10f, 650f)), stroke.points.map { Pt(it.x, it.y) })
    }

    /** Written at 2 px/pt, below the usual 2.5, pen ink keeps the live line's 2.4 px at no pressure (StrokeStyle.writtenMinWidth). */
    @Test fun penInkKeepsTheWidthItWasWrittenAt() {
        val pen = PenPoints.toStroke(StrokeKind.PEN, 2f, listOf(floatArrayOf(10f, 10f, 100f)), toPdf)!!
        assertEquals(1.2f, pen.minWidth!!, 1e-4f)
        val large = PenPoints.toStroke(StrokeKind.PEN, 3f, listOf(floatArrayOf(10f, 10f, 100f)), toPdf)!!
        assertNull(large.minWidth)
        val highlighter = PenPoints.toStroke(StrokeKind.HIGHLIGHTER, 2f, listOf(floatArrayOf(10f, 10f, 100f)), toPdf)!!
        assertNull(highlighter.minWidth)
    }

    @Test fun emptyGivesNull() = assertNull(PenPoints.toStroke(StrokeKind.PEN, 2f, emptyList(), toPdf))
}
