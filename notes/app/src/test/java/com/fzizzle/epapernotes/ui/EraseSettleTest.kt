package com.fzizzle.epapernotes.ui

import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.geometry.Pt
import com.fzizzle.epapernotes.ink.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EraseSettleTest {
    private val word = Box(10f, 10f, 40f, 20f)

    @Test fun noEraseNoWait() = assertEquals(0L, EraseSettle().waitMs(1_000))

    @Test fun aShowWaitsOutTheRest() {
        val s = EraseSettle()
        s.erased(1_000, 0, listOf(word))
        assertEquals(340L, s.waitMs(1_060))
        assertEquals(0L, s.waitMs(1_400))
        assertEquals(0L, s.waitMs(9_000))
    }

    @Test fun aNewEraseStartsTheWaitAgain() {
        val s = EraseSettle()
        s.erased(1_000, 0, listOf(word))
        s.erased(1_300, 0, listOf(word))
        assertEquals(400L, s.waitMs(1_300))
    }

    /** The owner's erases come about 1.3 s apart with button 2 held throughout: the rest alone would show each one. */
    @Test fun whileTheEraserIsHeldTheShowWaits() {
        val s = EraseSettle()
        s.erased(1_000, 0, listOf(word))
        assertEquals(EraseSettle.CHECK_MS, s.waitMs(2_000, eraserHeld = true))
        assertEquals(0L, s.waitMs(2_000, eraserHeld = false))
    }

    @Test fun heldOrNotTheRestIsWaitedOut() {
        val s = EraseSettle()
        s.erased(1_000, 0, listOf(word))
        assertEquals(340L, s.waitMs(1_060, eraserHeld = true))
    }

    /** A pen left lying near the screen with the button down mustn't keep erased ink on show for good. */
    @Test fun butNeverLongerThanThreeSecondsFromTheFirstErase() {
        val s = EraseSettle()
        s.erased(1_000, 0, listOf(word))
        s.erased(3_900, 0, listOf(word))
        assertEquals(100L, s.waitMs(3_900, eraserHeld = true))
        assertEquals(0L, s.waitMs(4_000, eraserHeld = true))
    }

    @Test fun onceShownTheNextRunStartsAfresh() {
        val s = EraseSettle()
        s.erased(1_000, 0, listOf(word))
        s.shown()
        assertEquals(0L, s.waitMs(1_100, eraserHeld = true))
        s.erased(5_000, 0, listOf(word))
        assertEquals(EraseSettle.CHECK_MS, s.waitMs(7_500, eraserHeld = true)) // counted from 5,000, not 1,000
    }

    @Test fun theAreaTakesInEveryEraseOfTheRun() {
        val s = EraseSettle()
        s.erased(1_000, 0, listOf(word, Box(38f, 5f, 39f, 25f)))
        s.erased(1_300, 0, listOf(Box(200f, 300f, 220f, 310f)))
        assertEquals(Box(10f, 5f, 220f, 310f), s.areaOn(0))
        s.shown()
        assertNull(s.areaOn(0))
        s.erased(5_000, 0, listOf(word))
        assertEquals(word, s.areaOn(0)) // nothing left over from the first run
    }

    @Test fun anotherPageHasNoAreaOfItsOwn() {
        val s = EraseSettle()
        s.erased(1_000, 0, listOf(word))
        assertNull(s.areaOn(1))
        s.erased(1_100, 1, listOf(word)) // a run over two pages
        assertNull(s.areaOn(0))
        assertNull(s.areaOn(1))
    }

    @Test fun anotherChangeDuringTheRunNeedsTheWholePage() {
        val s = EraseSettle()
        s.otherChange() // before any erase: shown by itself
        s.erased(1_000, 0, listOf(word))
        assertEquals(word, s.areaOn(0))
        s.otherChange()
        s.erased(1_100, 0, listOf(word))
        assertNull(s.areaOn(0))
        s.shown()
        s.erased(5_000, 0, listOf(word))
        assertEquals(word, s.areaOn(0))
    }

    @Test fun aPictureThatNeverComesIsNotWaitedForForEver() {
        val s = EraseSettle()
        s.erased(1_000, 0, listOf(word))
        assertFalse(s.overdue(3_999))
        assertTrue(s.overdue(4_000))
        s.erased(3_900, 0, listOf(word)) // its picture gets a moment, though the run is at its limit
        assertFalse(s.overdue(4_899))
        assertTrue(s.overdue(4_900))
    }

    @Test fun aBoxStaysABoxOnAFlippedAndATurnedPage() {
        assertEquals(Box(10f, 80f, 40f, 90f), word.mapped(Affine(1f, 0f, 0f, -1f, 0f, 100f)))
        assertEquals(Box(10f, 10f, 20f, 40f), word.mapped(Affine(0f, 1f, 1f, 0f, 0f, 0f)))
    }

    @Test fun theBoxRoundATrail() {
        assertNull(boxAround(emptyList()))
        assertEquals(Box(1f, 2f, 5f, 9f), boxAround(listOf(Pt(5f, 2f), Pt(1f, 9f), Pt(3f, 3f))))
    }
}
