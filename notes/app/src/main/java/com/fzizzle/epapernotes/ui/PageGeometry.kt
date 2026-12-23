package com.fzizzle.epapernotes.ui

import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.ink.Box

/** One page as read from the PDF: its [size] as shown, and how PDF space and display points map to each other. */
class PagePlacement(val size: SizePt, val pdfToDisplay: Affine) {
    val displayToPdf: Affine = pdfToDisplay.inverse()
}

/**
 * Every page's size and placement, filled in as pages are read. Reading one means loading the
 * page, so a long document is shown from the page it opens at and its neighbours, and the
 * rest follow ([nextToRead]).
 *
 * [sizes], [pdfToDisplay], [displayToPdf] and [boxes] are live: whoever was handed one (the page
 * view and its viewport) sees a page's real values as soon as they're read, with no new layout,
 * so the zoom, the place on the page and the pen's mapping stay as they are. A page not read yet
 * has the [estimate] size and no transform, only so the lists have a value to give: it must not be
 * put on show, drawn or written on until [knows] says so. UI thread only.
 */
class PageGeometry(val pageCount: Int, private val estimate: SizePt) {
    private val placed = arrayOfNulls<PagePlacement>(pageCount)
    private var unread = pageCount

    /** True once every page has been read. */
    val complete: Boolean get() = unread == 0

    val sizes: List<SizePt> = live { placed[it]?.size ?: estimate }
    val pdfToDisplay: List<Affine> = live { placed[it]?.pdfToDisplay ?: Affine.IDENTITY }
    val displayToPdf: List<Affine> = live { placed[it]?.displayToPdf ?: Affine.IDENTITY }

    /** Whether [page] has been read. False for a page the document doesn't have. */
    fun knows(page: Int): Boolean = placed.getOrNull(page) != null

    /** Takes the pages in [read] that weren't known yet, and returns those. A known page keeps what it has. */
    fun fill(read: Map<Int, PagePlacement>): Set<Int> {
        val fresh = read.filterKeys { it in placed.indices && placed[it] == null }
        put(fresh)
        return fresh.keys
    }

    /** Takes every page in [read], known or not: they were read again because they turned. */
    fun put(read: Map<Int, PagePlacement>) {
        for ((page, placement) in read) {
            if (placed[page] == null) unread--
            placed[page] = placement
        }
    }

    /**
     * Trim margins: the box to fit each page to, from the [printed] areas known now, and the
     * whole page for the rest. The areas are copied: one measured later must not move the page on
     * show until the page view is told of it (PageView.refitLater).
     */
    fun boxes(printed: Map<Int, Box>): List<Box> {
        val known = HashMap(printed)
        return live { known[it] ?: sizes[it].let { s -> Box(0f, 0f, s.w, s.h) } }
    }

    // Known pages never become unread. Remember the distance to the nearest gap so
    // successive chunks skip the growing run of pages already read, even after a turn.
    private var centre = 0
    private var radius = 0

    /** Nearest unread pages first, preferring the following page when distances tie. */
    fun nextToRead(around: Int, limit: Int): List<Int> {
        if (complete || limit <= 0) return emptyList()
        val from = around.coerceIn(0, pageCount - 1)
        val start = (radius - kotlin.math.abs(from - centre)).coerceAtLeast(0)
        val found = ArrayList<Int>()
        for (away in start..maxOf(from, pageCount - 1 - from)) {
            if (away < pageCount - from && placed[from + away] == null) found.add(from + away)
            if (away in 1..from && found.size < limit && placed[from - away] == null) found.add(from - away)
            if (found.size == limit || found.size == unread) break
        }
        // A time-limited worker might fill only part of this batch.
        centre = from
        radius = kotlin.math.abs(found.first() - from)
        return found
    }

    /** The first page not read yet on the way from [from] (not counted) to [to] (counted), or null. */
    fun firstUnreadBetween(from: Int, to: Int): Int? =
        (if (to >= from) from + 1..to else from - 1 downTo to).firstOrNull { !knows(it) }

    private fun <T> live(value: (Int) -> T): List<T> = object : AbstractList<T>() {
        override val size: Int get() = pageCount
        override fun get(index: Int): T = value(index)
    }

    companion object {
        /** Before the document is laid out. */
        val NONE = PageGeometry(0, SizePt(1f, 1f))
    }
}
