package com.fzizzle.epapernotes.ui

import com.fzizzle.epapernotes.tools.PenButton
import com.fzizzle.epapernotes.tools.TapSelect
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PenTraceTest {
    private val span = TapSelect.TAP_SPAN_PX
    private fun lettingGo() = PenTrace(PenButton.NONE, letsGo = true).apply { add(100f, 100f, 0.5f) }

    @Test fun aTapThatLetsGoIsNoStroke() {
        val tap = lettingGo()
        assertFalse(tap.isStroke)
        tap.add(101f, 99f, 0.6f)
        tap.addLatest(100f, 101f, 0f)
        assertFalse(tap.isStroke)
    }

    /** A pen that rests or trembles in one spot goes a long way in all, but never far from it. */
    @Test fun aLongTremblingTapIsNoStroke() {
        val tap = lettingGo()
        repeat(500) { tap.add(100f + it % 5, 100f - it % 4, 0.5f) }
        assertFalse(tap.isStroke)
    }

    /** The first stroke after moving a selection used to be thrown away whole. */
    @Test fun aLongerStrokeKeepsEveryPointFromTheFirst() {
        val stroke = lettingGo()
        stroke.add(110f, 100f, 0.25f)
        assertFalse(stroke.isStroke)
        stroke.add(140f, 105f, 0.75f)
        assertTrue(stroke.isStroke)
        assertEquals(listOf(100f, 110f, 140f), stroke.points.map { it[0] })
        assertEquals(listOf(0.5f, 0.25f, 0.75f).map { it * PenPoints.MAX_PRESSURE }, stroke.points.map { it[2] })
    }

    @Test fun eitherDirectionAloneMakesAStroke() {
        assertFalse(lettingGo().apply { add(100f + span - 1f, 100f, 0.5f) }.isStroke)
        assertTrue(lettingGo().apply { add(100f + span, 100f, 0.5f) }.isStroke)
        assertTrue(lettingGo().apply { add(100f, 100f - span, 0.5f) }.isStroke)
    }

    /** A lasso loop or a letter o ends where it began: how far it went counts, not where it ended. */
    @Test fun aLoopBackToItsStartStaysAStroke() {
        val loop = lettingGo()
        loop.add(150f, 100f, 0.5f)
        loop.add(150f, 150f, 0.5f)
        loop.addLatest(100f, 100f, 0f)
        assertTrue(loop.isStroke)
    }

    /** With no selection to let go of, a dot is a dot; and a side button's tap is its tool's. */
    @Test fun otherTracesCountFromTheFirstPoint() {
        for (button in PenButton.entries) {
            assertTrue(PenTrace(button).apply { add(100f, 100f, 0.5f) }.isStroke)
        }
    }

    @Test fun aLiftWithoutPressureKeepsTheLast() {
        val stroke = lettingGo()
        stroke.add(140f, 100f, 0.4f)
        stroke.addLatest(150f, 100f, 0f)
        assertArrayEquals(floatArrayOf(150f, 100f, 0.4f * PenPoints.MAX_PRESSURE), stroke.points.last(), 0f)
        stroke.addLatest(160f, 100f, 0.2f)
        assertEquals(0.2f * PenPoints.MAX_PRESSURE, stroke.points.last()[2], 0f)
    }
}
