package com.fzizzle.epapernotes.doc

import com.fzizzle.epapernotes.ink.Box
import com.fzizzle.epapernotes.ink.Item
import java.io.Closeable
import java.io.File

/**
 * The parts of an open PDF the document session needs. PdfFile is the real one. Tests use a
 * fake, so the saving rules can be checked on the laptop without MuPDF.
 */
interface PdfPages : Closeable {
    companion object {
        const val MAX_HITS_PER_PAGE = 100
    }

    fun searchPage(page: Int, query: String, maxHits: Int = MAX_HITS_PER_PAGE): List<List<Box>>

    /** Whether [page] holds any text at all. */
    fun hasText(page: Int): Boolean

    val pageCount: Int
    val wasRepaired: Boolean

    /** The app's own items on the page, in drawing order. Annotations from other apps are left out. */
    fun items(page: Int): List<Item>

    /**
     * Writes [change] into the document. An id that isn't found is skipped, which makes a
     * replay after a half-finished save harmless. Never touches an annotation the app didn't make.
     */
    fun apply(change: Change)

    /**
     * Draws again, in place, up to [limit] of the app's strokes on [page] that an earlier
     * version saved with a faulty drawing (mirrored in its box, or with holes at its ends). Ids and drawing order stay the
     * same. A stroke that can't be redrawn is skipped, and not tried again while the file is
     * open. [InkRedraw.redrawn] > 0 means the file needs saving even though nothing was journaled.
     */
    fun redrawFaultyInk(page: Int, limit: Int): InkRedraw

    /** Whether [page] holds any of the app's own items, without decoding them: cheap enough to ask of every page. */
    fun hasOwnItems(page: Int): Boolean

    /** The page's rotation: 0, 90, 180 or 270. */
    fun rotation(page: Int): Int

    /**
     * Puts a new page of dotted paper right after page [after], as wide and tall as that page
     * is shown, and marks it as one the app added. Every page after it moves up by one, with
     * its items.
     */
    fun addDottedPage(after: Int)

    /** Whether [page] is one the app added with [addDottedPage], in this session or an earlier one. */
    fun isAddedPage(page: Int): Boolean

    /**
     * Deletes [page], which must be one the app added ([isAddedPage]), and not the document's
     * only page: a page that came with the PDF is never removed. Every page after it moves
     * down by one, with its items.
     *
     * @throws IllegalArgumentException for any other page.
     */
    fun removeAddedPage(page: Int)

    fun saveTo(target: File)
}

/** What one [PdfPages.redrawFaultyInk] did: how many strokes it drew again, and whether the page has more to try. */
data class InkRedraw(val redrawn: Int, val more: Boolean)
