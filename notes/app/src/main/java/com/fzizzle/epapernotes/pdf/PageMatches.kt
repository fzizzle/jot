package com.fzizzle.epapernotes.pdf

import com.fzizzle.epapernotes.ink.Box
import java.text.Normalizer

/**
 * Match a stream of glyphs without building geometry for every occurrence on a dense page.
 * The ring holds only the last query's worth of glyphs. The prefix table allows a partial
 * match (e.g. "aa" in "aaab") to restart without rereading the page.
 */
internal class PageMatches<T : Any>(query: String, private val limit: Int, private val boxOf: (T) -> Box?) {
    private val needle = fold(query).trim()
    private val prefix = IntArray(needle.length)
    private val glyphs = MutableList<T?>(needle.length) { null }
    private val lines = IntArray(needle.length)
    private var line = 0
    private var next = 0
    private var matched = 0
    private var space = false
    val hits = mutableListOf<List<Box>>()
    val done get() = hits.size >= limit || needle.isEmpty()

    init {
        for (i in 1 until needle.length) prefix[i] = advance(prefix[i - 1], needle[i])
    }

    private fun advance(from: Int, c: Char): Int {
        var n = from
        while (n > 0 && needle[n] != c) n = prefix[n - 1]
        return if (needle[n] == c) n + 1 else n
    }

    fun newLine() {
        line++
        accept(' ', null)
    }

    fun glyph(code: Int, glyph: T?) {
        if (code in 0..127) accept(code.toChar().uppercaseChar(), glyph)
        else if (Character.isValidCodePoint(code)) fold(String(Character.toChars(code))).forEach { accept(it, glyph) }
    }

    private fun accept(char: Char, glyph: T?) {
        if (done) return
        val c = if (char.isWhitespace()) ' ' else char
        if (c == ' ' && space) return
        space = c == ' '
        matched = advance(matched, c)
        if (matched == 0) return
        glyphs[next] = glyph
        lines[next] = line
        next = (next + 1) % needle.length
        if (matched != needle.length) return
        val result = mutableListOf<Box>()
        var lastLine = -1
        for (offset in needle.indices) {
            val i = (next + offset) % needle.length
            val b = glyphs[i]?.let(boxOf) ?: continue
            if (lines[i] != lastLine) {
                result.add(b)
                lastLine = lines[i]
            } else {
                val a = result.last()
                result[result.lastIndex] = Box(minOf(a.x0, b.x0), minOf(a.y0, b.y0), maxOf(a.x1, b.x1), maxOf(a.y1, b.y1))
            }
        }
        if (result.isNotEmpty()) hits.add(result)
        matched = 0
    }

    private companion object {
        fun fold(text: String): String = buildString {
            for (c in Normalizer.normalize(text, Normalizer.Form.NFKD)) {
                when {
                    c.category == CharCategory.NON_SPACING_MARK -> continue
                    c.isWhitespace() -> if (lastOrNull() != ' ') append(' ')
                    c == '‐' || c == '‑' || c == '−' || c == '\u00ad' -> append('-')
                    else -> append(c.uppercaseChar())
                }
            }
        }
    }
}
