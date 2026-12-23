package com.fzizzle.epapernotes.doc

import com.fzizzle.epapernotes.ink.Box
import org.junit.Assert.*
import org.junit.Test

class DocumentFindTest {
    private val find = DocumentFind("ion", 3, 5)
    private fun hits(count: Int) = List(count) { listOf(Box(it.toFloat(), 2f, 10f, 8f)) }

    @Test fun pageOrderStartsAtCurrentPageAndWrapsAround() {
        assertEquals(listOf(3, 4, 0, 1, 2), find.pageOrder())
        assertEquals((0..4).toList(), DocumentFind("x", 0, 5).pageOrder())
    }
    @Test fun hugePageOrderIsLazyAndWrapsWithoutOverflow() {
        val order = DocumentFind("x", Int.MAX_VALUE - 1, Int.MAX_VALUE).pageOrder()
        assertEquals(listOf(Int.MAX_VALUE - 1, 0, 1), order.take(3))
        assertEquals(Int.MAX_VALUE - 2, order.last())
    }

    @Test fun firstHitOnOrAfterStartPageBecomesActive() {
        assertEquals(FindHit(3, hits(2).first()), find.addPageHits(3, hits(2)))
        assertEquals(0, find.snapshot().currentIndex)
    }
    @Test fun earlierPageHitsInsertBeforeActiveWithoutJumping() {
        val active = find.addPageHits(3, hits(2))
        assertNull(find.addPageHits(0, hits(3)))
        assertEquals(active, find.snapshot().active)
        assertEquals("4 / 5…", find.snapshot().statusText())
    }
    @Test fun fallbackToEarlierPageWhenNoHitAtOrAfterStartPage() {
        for (p in 3..4) assertNull(find.addPageHits(p, emptyList()))
        assertEquals(0, find.addPageHits(0, hits(1))?.page)
    }
    @Test fun stepNextAndPreviousWrapAround() {
        find.addPageHits(0, hits(2))
        find.addPageHits(2, hits(1))
        assertEquals(2, find.step(-1)?.hit?.page)
        assertEquals(0, find.step(1)?.hit?.page)
    }
    @Test fun stepOnSamePageReportsOldAndNewHits() {
        val first = find.addPageHits(1, hits(2))
        find.addPageHits(2, hits(1))
        val same = find.step(1)!!
        assertEquals(first, same.previousOnSamePage)
        val next = find.step(1)!!
        assertNull(next.previousOnSamePage)
    }
    @Test fun globalCapStopsFurtherHitsAndMarksCapped() {
        val limited = DocumentFind("x", 0, 2, 3)
        for (page in 0..1) limited.addPageHits(page, hits(2))
        limited.finish()
        assertTrue(limited.isCapped)
        assertEquals("1 / 3+", limited.snapshot().statusText())
    }
    @Test fun aPageAtTheHitLimitMarksTheCountAsCapped() {
        val pageLimit = PdfPages.MAX_HITS_PER_PAGE
        val counts = (pageLimit - 1)..(pageLimit + 1)
        val statuses = counts.map { count ->
            DocumentFind("x", 0, 1).apply {
                addPageHits(0, hits(count))
                finish()
            }.snapshot().statusText()
        }
        assertEquals(listOf("1 / ${pageLimit - 1}", "1 / ${pageLimit}+", "1 / ${pageLimit + 1}+"), statuses)
    }
    @Test fun nothingFoundInAFileWithTextSaysOnlyThat() {
        assertEquals("Searching…", find.snapshot().statusText())
        find.finish()
        assertEquals("Nothing found", find.snapshot().statusText())
    }
    @Test fun nothingFoundInAFileWithoutTextSaysSo() {
        assertEquals("Searching…", find.snapshot().statusText())
        find.finish(noText = true)
        assertEquals("Nothing found: this looks like a scan, with no text", find.snapshot().statusText())
    }
}
