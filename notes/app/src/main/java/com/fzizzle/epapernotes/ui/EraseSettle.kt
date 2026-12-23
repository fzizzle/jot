package com.fzizzle.epapernotes.ui

import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.geometry.Pt
import com.fzizzle.epapernotes.ink.Box

/**
 * When the page may be shown again after an erase, and how much of it. Showing it flashes the
 * panel (fast-ink has to pause), so a run of erases is shown once, when the eraser rests, not
 * once per erase (owner, 2026-11-12: "the erased part of the screen flashes after each erase").
 *
 * The eraser rests when [restMs] have passed since the last erase and button 2 isn't held
 * near the screen any more: the owner's erases come over a second apart with the button held
 * throughout, so time alone would show every one. A run is shown after [MAX_HOLD_MS] at the
 * latest, so erased ink never stays on the panel for long.
 *
 * Only the area the run touched needs refreshing ([areaOn]): the strokes erased, whole, and the
 * eraser's trail. It's kept in PDF space, so it's right at whatever zoom the show finds.
 *
 * Plain arithmetic, times in milliseconds, so it's tested on the laptop. UI thread only.
 */
class EraseSettle(private val restMs: Long = REST_MS) {
    /** The first and the latest erase not shown yet; null when there's none. */
    private var firstAt: Long? = null
    private var lastAt = 0L

    private var page = -1
    private var area: Box? = null

    /** Something besides the run's own erases is to be shown with it: its area isn't enough. */
    private var wholePage = false

    /** There are erases not shown yet. */
    val running: Boolean get() = firstAt != null

    /**
     * An erase just now, on [page]: [areas] (PDF space) are what it removed and its trail. A
     * miss counts too, for the trail alone.
     */
    fun erased(nowMs: Long, page: Int, areas: List<Box>) {
        if (firstAt == null) {
            firstAt = nowMs
            this.page = page
        } else if (page != this.page) {
            wholePage = true
        }
        lastAt = nowMs
        area = (areas + listOfNotNull(area)).takeIf { it.isNotEmpty() }?.let { all ->
            Box(all.minOf { it.x0 }, all.minOf { it.y0 }, all.maxOf { it.x1 }, all.maxOf { it.y1 })
        }
    }

    /** The page is changing in another way too (an undo, a zoom, a menu over it): a run under way is shown whole. */
    fun otherChange() {
        if (running) wholePage = true
    }

    /** The page has been shown: the next erase starts a new run. */
    fun shown() {
        firstAt = null
        area = null
        wholePage = false
    }

    /** All that the run touched on [page], in PDF space, or null if the whole page has to be shown. */
    fun areaOn(page: Int): Box? = area.takeIf { running && !wholePage && page == this.page }

    /**
     * How long a show must still wait: 0 when it may go now. While [eraserHeld] the answer is
     * never 0 before the limit: ask again when it's up.
     */
    fun waitMs(nowMs: Long, eraserHeld: Boolean = false): Long {
        val first = firstAt ?: return 0L
        val untilLimit = first + MAX_HOLD_MS - nowMs
        if (untilLimit <= 0) return 0L
        val rest = lastAt + restMs - nowMs
        val wait = if (eraserHeld) maxOf(rest, CHECK_MS) else maxOf(rest, 0L)
        return minOf(wait, untilLimit)
    }

    /** True once the page's fresh picture has been waited for long enough: it may have failed, so show what there is. */
    fun overdue(nowMs: Long): Boolean {
        val first = firstAt ?: return true
        return nowMs >= maxOf(first + MAX_HOLD_MS, lastAt + PICTURE_WAIT_MS)
    }

    companion object {
        const val REST_MS = 400L

        /** While button 2 is held, or the page isn't drawn afresh yet, how soon to look again. */
        const val CHECK_MS = 150L

        /** From a run's first erase to its show, at the longest. */
        const val MAX_HOLD_MS = 3000L

        /** An erase just before that limit still gets this long for its picture, or it would take a second refresh. */
        const val PICTURE_WAIT_MS = 1000L
    }
}

/** The smallest box round [points], or null for none. */
internal fun boxAround(points: List<Pt>): Box? =
    if (points.isEmpty()) null
    else Box(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })

/** The box round this one after [t], which may flip it or turn it by quarter turns. */
internal fun Box.mapped(t: Affine): Box =
    boxAround(listOf(Pt(x0, y0), Pt(x1, y0), Pt(x0, y1), Pt(x1, y1)).map(t::map))!!
