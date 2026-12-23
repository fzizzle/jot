package com.fzizzle.epapernotes.ui

import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.geometry.Pt
import com.fzizzle.epapernotes.ink.Box
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageGeometryTest {
    private val sheet = SizePt(595f, 842f)
    private val slide = SizePt(960f, 540f)

    private fun upright(size: SizePt) = PagePlacement(size, Affine(1f, 0f, 0f, -1f, 0f, size.h))

    /** A sheet of [size] (as stored) turned 90° clockwise: as shown it's as wide as it was tall. */
    private fun turned(size: SizePt) = PagePlacement(SizePt(size.h, size.w), Affine(0f, 1f, 1f, 0f, 0f, 0f))

    @Test fun nothingIsKnownBeforeTheFirstLayout() {
        assertTrue(PageGeometry.NONE.sizes.isEmpty())
        assertFalse(PageGeometry.NONE.knows(0))
        assertEquals(emptyList<Int>(), PageGeometry.NONE.nextToRead(0, 5))
    }

    @Test fun pagesNotReadHaveTheEstimateAndAreNotKnown() {
        val g = PageGeometry(100, sheet)
        g.fill(mapOf(40 to upright(sheet)))
        assertEquals(100, g.sizes.size)
        assertEquals(sheet, g.sizes[99])
        assertTrue(g.knows(40))
        assertFalse(g.knows(41))
        assertFalse(g.knows(-1))
        assertFalse(g.knows(100))
        assertFalse(g.complete)
    }

    @Test fun partialReadsAndJumpsStillFindTheClosestGap() {
        val g = PageGeometry(80, sheet)
        g.fill((10..50).associateWith { upright(sheet) })
        assertEquals(listOf(51, 9, 52), g.nextToRead(30, 3))
        g.fill(mapOf(51 to upright(sheet)))
        assertEquals(listOf(9, 52), g.nextToRead(30, 2))
        assertEquals(listOf(52, 53), g.nextToRead(50, 2))
        assertEquals(listOf(2, 3, 1), g.nextToRead(2, 3))
        assertTrue(g.nextToRead(15, 0).isEmpty())
    }

    @Test fun nearestPagesAreReadFirst() {
        val g = PageGeometry(10, sheet)
        g.fill(listOf(4, 5, 6).associateWith { upright(sheet) })
        assertEquals(listOf(7, 3, 8, 2), g.nextToRead(around = 5, limit = 4))
        assertEquals(listOf(9, 8, 7), g.nextToRead(around = 9, limit = 3))
        assertEquals(listOf(0, 1), g.nextToRead(around = -3, limit = 2))
    }

    @Test fun readingInChunksEndsWithEveryPageExactlyAsReadingThemAllAtOnce() {
        val all = List(57) { if (it % 5 == 0) turned(slide) else if (it % 2 == 0) upright(slide) else upright(sheet) }
        val g = PageGeometry(all.size, all[20].size)
        val reads = ArrayList<Int>()
        while (!g.complete) {
            val next = g.nextToRead(around = 20, limit = 8)
            assertTrue(next.isNotEmpty())
            reads += next
            g.fill(next.associateWith { all[it] })
        }
        assertEquals(all.indices.toList(), reads.sorted()) // each page read once
        assertEquals(all.map { it.size }, g.sizes)
        assertEquals(all.map { it.pdfToDisplay }, g.pdfToDisplay)
        assertEquals(all.map { it.displayToPdf }, g.displayToPdf)
        assertEquals(emptyList<Int>(), g.nextToRead(0, 8))
    }

    /** A chunk read before a page was turned must not undo the turn. */
    @Test fun aLateReadDoesNotReplaceAKnownPage() {
        val g = PageGeometry(3, sheet)
        g.fill(mapOf(1 to upright(sheet)))
        g.put(mapOf(1 to turned(sheet)))
        assertEquals(setOf(2), g.fill(mapOf(1 to upright(sheet), 2 to upright(slide), 3 to upright(slide))))
        assertEquals(SizePt(842f, 595f), g.sizes[1])
        assertEquals(slide, g.sizes[2])
    }

    @Test fun completeCountsEachPageOnce() {
        val g = PageGeometry(2, sheet)
        g.put(mapOf(0 to upright(sheet)))
        g.put(mapOf(0 to turned(sheet)))
        assertFalse(g.complete)
        g.fill(mapOf(1 to upright(sheet)))
        assertTrue(g.complete)
    }

    /** The page on show, zoomed and moved, must not shift as the rest of the document is read. */
    @Test fun pagesArrivingLeaveTheViewportWhereItIs() {
        val g = PageGeometry(4, sheet)
        g.fill(listOf(0, 1).associateWith { upright(sheet) })
        val v = Viewport(g.sizes, 1000, 1400, g.boxes(emptyMap()))
        v.zoomAround(2f, 300f, 500f)
        v.panBy(40f, 60f)
        val before = v.pageToScreen()
        g.fill(mapOf(2 to turned(sheet), 3 to upright(slide)))
        assertEquals(before, v.pageToScreen())

        // And a page read since is placed as a viewport made from the real sizes places it.
        val real = Viewport(listOf(sheet, sheet, SizePt(842f, 595f), slide), 1000, 1400)
        for (page in 2..3) {
            v.goTo(page)
            real.goTo(page)
            assertEquals(real.pageToScreen(), v.pageToScreen())
        }
    }

    @Test fun boxesFollowSizesButNotLaterMeasures() {
        val g = PageGeometry(2, sheet)
        g.fill(mapOf(0 to upright(sheet)))
        val trimmed = Box(50f, 60f, 500f, 700f)
        val printed = HashMap(mapOf(0 to trimmed))
        val boxes = g.boxes(printed)
        printed[0] = Box(0f, 0f, 10f, 10f)
        g.fill(mapOf(1 to upright(slide)))
        assertEquals(trimmed, boxes[0])
        assertEquals(Box(0f, 0f, 960f, 540f), boxes[1])
    }

    @Test fun aTurnWaitsForTheFirstPageOnItsWayNotReadYet() {
        val g = PageGeometry(6, sheet)
        g.fill(listOf(2, 3, 4).associateWith { upright(sheet) })
        assertNull(g.firstUnreadBetween(2, 4))
        assertNull(g.firstUnreadBetween(4, 2))
        assertNull(g.firstUnreadBetween(5, 5))
        assertEquals(5, g.firstUnreadBetween(3, 5))
        assertEquals(1, g.firstUnreadBetween(3, 0))
    }

    @Test fun aPointGoesToThePageAndBack() {
        val p = turned(sheet)
        val at = p.displayToPdf.map(p.pdfToDisplay.map(Pt(100f, 200f)))
        assertEquals(100f, at.x, 0.01f)
        assertEquals(200f, at.y, 0.01f)
    }
}
