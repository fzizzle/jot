package com.fzizzle.epapernotes.pdf

import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.StructuredText
import com.artifex.mupdf.fitz.StructuredTextWalker
import com.fzizzle.epapernotes.ink.Box

/** MuPDF 1.28.5 Page.search materializes all matches. Its walker stops on a callback exception. */
internal class TextSearch private constructor(private val matches: PageMatches<Quad>?) : StructuredTextWalker {
    constructor(bounds: Rect, query: String, limit: Int) : this(PageMatches<Quad>(query, limit) { quad ->
        val r = quad.toRect()
        if (r.x0.isFinite() && r.y0.isFinite() && r.x1.isFinite() && r.y1.isFinite() &&
            r.x1 > r.x0 && r.y1 > r.y0
        ) Box(r.x0 - bounds.x0, r.y0 - bounds.y0, r.x1 - bounds.x0, r.y1 - bounds.y0) else null
    })

    private class LimitReached : RuntimeException(null, null, false, false)

    fun find(text: StructuredText): List<List<Box>> {
        val search = checkNotNull(matches)
        if (!search.done) walkUntilLimit(text)
        return search.hits
    }

    // No full-page text export. Scan detection can stop at the first non-blank character.
    private fun walkUntilLimit(text: StructuredText): Boolean = try {
        text.walk(this)
        false
    } catch (_: LimitReached) {
        true
    }

    companion object {
        fun hasText(text: StructuredText) = TextSearch(null).walkUntilLimit(text)
    }

    override fun onChar(code: Int, origin: Point, font: Font, size: Float, quad: Quad, color: Int, flags: Int, bidi: Int) {
        // The binding creates a new, retained Font wrapper for each character.
        font.destroy()
        if (matches == null) {
            if (!Character.isWhitespace(code) && !Character.isSpaceChar(code)) throw LimitReached()
            return
        }
        matches.glyph(code, quad)
        if (matches.done) throw LimitReached()
    }

    override fun endLine() { matches?.newLine() }
    override fun beginLine(bounds: Rect, mode: Int, dir: Point) {}
    override fun beginTextBlock(bounds: Rect, flags: Int) {}
    override fun endTextBlock() {}
    override fun onImageBlock(bounds: Rect, transform: Matrix, image: Image) = image.destroy()
    override fun beginStruct(standard: String?, raw: String?, index: Int) {}
    override fun endStruct() {}
    override fun onVector(bounds: Rect, info: StructuredTextWalker.VectorInfo, color: Int) {}
}
