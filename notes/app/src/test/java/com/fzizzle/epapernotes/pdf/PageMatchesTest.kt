package com.fzizzle.epapernotes.pdf

import com.fzizzle.epapernotes.ink.Box
import org.junit.Assert.*
import org.junit.Test

class PageMatchesTest {
    private fun matching(query: String, limit: Int) = PageMatches<Box>(query, limit) { it }

    private fun PageMatches<Box>.line(text: String, y: Float = 0f) {
        text.forEachIndexed { x, c -> glyph(c.code, Box(x.toFloat(), y, x + 1f, y + 1)) }
        newLine()
    }

    @Test fun stopsAtTheRequestedOccurrenceOnADensePage() {
        val search = matching("aa", 3)
        var read = 0
        while (!search.done && read < 10_000) {
            search.glyph('a'.code, Box(0f, 0f, 1f, 1f))
            read++
        }
        assertEquals(6, read)
        assertEquals(3, search.hits.size)
    }

    @Test fun phraseHasOneBoxPerLineIncludingAccentsAndSpaceRuns() {
        val search = matching("résumé  of heat", 10)
        search.line("A RÉSUMÉ  of")
        search.line("heat transfer", 2f)
        assertEquals(listOf(Box(2f, 0f, 12f, 1f), Box(0f, 2f, 4f, 3f)), search.hits.single())
    }

    @Test fun partialPrefixesAndLigaturesUseTheRightGlyphs() {
        val search = matching("aabfi", 10)
        search.line("aaabﬁ")
        assertEquals(Box(1f, 0f, 5f, 1f), search.hits.single().single())
    }

    @Test fun convertsGeometryOnlyForCompleteHits() {
        var converted = 0
        val search = PageMatches<Box>("abc", 1) { converted++; it }
        search.line("abx".repeat(1000))
        assertEquals(0, converted)
        search.line("abc")
        assertEquals(3, converted)
    }

    @Test fun noGeometryOrOnlyCombiningMarksProducesNoHit() {
        val search = matching("x", 1)
        search.glyph('x'.code, null)
        assertTrue(search.hits.isEmpty())
        assertTrue(matching("\u0301", 1).done)
    }
}
