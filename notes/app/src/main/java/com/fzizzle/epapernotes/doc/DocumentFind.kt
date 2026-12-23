package com.fzizzle.epapernotes.doc

import com.fzizzle.epapernotes.ink.Box

data class FindHit(val page: Int, val boxes: List<Box>)
data class FindStep(val hit: FindHit, val previousOnSamePage: FindHit?)

data class FindSnapshot(
    val query: String,
    val hits: List<FindHit>,
    val currentIndex: Int,
    val searching: Boolean,
    val capped: Boolean,
    val noText: Boolean = false,
) {
    val active get() = hits.getOrNull(currentIndex)
    fun hitsOn(page: Int) = hits.filter { it.page == page }
    fun activeIndexOn(page: Int) = if (active?.page == page) currentIndex - hits.indexOfFirst { it.page == page } else -1
    fun statusText() = when {
        hits.isEmpty() && searching -> "Searching…"
        hits.isEmpty() && noText -> "Nothing found: this looks like a scan, with no text"
        hits.isEmpty() -> "Nothing found"
        searching -> "${currentIndex + 1} / ${hits.size}…"
        capped -> "${currentIndex + 1} / ${hits.size}+"
        else -> "${currentIndex + 1} / ${hits.size}"
    }
}

class DocumentFind(val query: String, val startPage: Int, val pageCount: Int, val maxTotalHits: Int = MAX_HITS_TOTAL) {
    private val hits = mutableListOf<FindHit>()
    private var current = -1
    private var searching = true
    private var noText = false
    private var pageCapped = false
    val isCapped get() = pageCapped || hits.size >= maxTotalHits

    fun pageOrder(): List<Int> {
        val start = startPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        // The worker may stop after the first page. Avoid boxing an entire book up front.
        return object : AbstractList<Int>() {
            override val size = pageCount.coerceAtLeast(0)
            override fun get(index: Int): Int {
                if (index !in indices) throw IndexOutOfBoundsException()
                val tail = size - start
                return if (index < tail) start + index else index - tail
            }
        }
    }

    fun addPageHits(page: Int, occurrences: List<List<Box>>): FindHit? {
        if (occurrences.size >= PdfPages.MAX_HITS_PER_PAGE) pageCapped = true
        val added = occurrences.asSequence().filter { it.isNotEmpty() }
            .take((maxTotalHits - hits.size).coerceAtLeast(0)).map { FindHit(page, it) }.toList()
        if (added.isEmpty()) return null
        val at = hits.indexOfFirst { it.page > page }.let { if (it < 0) hits.size else it }
        hits.addAll(at, added)
        if (current < 0) {
            current = at
            return hits[current]
        }
        if (at <= current) current += added.size
        return null
    }

    fun finish(noText: Boolean = false) {
        searching = false
        this.noText = noText
    }

    fun step(delta: Int): FindStep? {
        val old = hits.getOrNull(current) ?: return null
        current = Math.floorMod(current + delta, hits.size)
        val next = hits[current]
        return FindStep(next, old.takeIf { it.page == next.page })
    }

    fun snapshot() = FindSnapshot(query, hits.toList(), current, searching, isCapped, noText)

    companion object {
        const val MAX_HITS_TOTAL = 500
    }
}
