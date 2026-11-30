package com.fzizzle.epapernotes.ui

import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.geometry.Pt
import com.fzizzle.epapernotes.ink.Box

/** A page's size as shown (rotation applied), in PDF points. */
data class SizePt(val w: Float, val h: Float)

/** Where a zoomed page turn lands on the new page ([Viewport.turn]). */
enum class Land { SAME_PLACE, TOP, BOTTOM }

/**
 * One page at a time (spec §6.2): which page is showing, how far it's zoomed, and where it
 * sits on screen.
 *
 * At normal size the whole page fits the screen, centred. Zoomed in (up to [MAX_ZOOM]) it
 * can be moved around, but never further than its own edges.
 *
 * With Trim margins, [fit] gives each page the box to fit instead, in display points (see
 * ContentBounds): that box is what fills the screen at normal size, what zoom counts from, and
 * whose edges limit moving. Everything else still speaks of the whole page: [pageToScreen]
 * maps whole-page display points, so the pen's mapping, the selection layer and
 * [visiblePagePart] work as without a box, and the whole page's picture is drawn, cut by the view.
 */
class Viewport(
    private val sizes: List<SizePt>,
    private val viewWidthPx: Int,
    private val viewHeightPx: Int,
    private val fit: List<Box>? = null,
) {

    var page = 0
        private set
    var zoom = 1f
        private set

    // Where the page's top-left corner is on screen, in pixels. Kept to fractions of a pixel,
    // so slow drags add up, but the page is shown at [shownX0], [shownY0].
    private var x0 = 0f
    private var y0 = 0f

    // The corner on whole pixels: at normal size the picture is drawn 1:1 there, each of its
    // pixels on one of the screen's, not blended across two (half a pixel off blurs every
    // edge). Everything that says where the page is on screen reads these, so the pen, the
    // selection and the sharp patch agree with the picture.
    private val shownX0: Float get() = Math.round(x0).toFloat()
    private val shownY0: Float get() = Math.round(y0).toFloat()

    init {
        require(sizes.isNotEmpty()) { "a document has at least one page" }
        require(fit == null || fit.size == sizes.size) { "one box to fit for each page" }
        goTo(0)
    }

    val pageCount: Int get() = sizes.size

    /** Shows [page] (kept within the document), whole (or its box, see [fit]) and centred. */
    fun goTo(page: Int) {
        this.page = page.coerceIn(0, sizes.size - 1)
        zoom = 1f
        x0 = 0f
        y0 = 0f
        clamp() // at normal size, clamping is centring
    }

    /** Returns false at the last page. */
    fun next(): Boolean = turn(forward = true, keepZoom = false)

    /** Returns false at the first page. */
    fun previous(): Boolean = turn(forward = false, keepZoom = false)

    /** The same page, whole (or its box) and centred again: what the Fit button does. */
    fun fit() = goTo(page)

    /**
     * The next or previous page; false, and nothing changes, at either end. With [keepZoom]
     * the new page is shown as zoomed as this one, at the same place on the page ([land]:
     * or at its top or bottom), so a run of slides laid out alike can be read at one zoom.
     * A page of another size is never shown past its own edges. Without [keepZoom] the new
     * page is fitted, as [goTo] does.
     */
    fun turn(forward: Boolean, keepZoom: Boolean, land: Land = Land.SAME_PLACE): Boolean {
        val to = if (forward) page + 1 else page - 1
        if (to !in sizes.indices) return false
        if (!keepZoom) {
            goTo(to)
            return true
        }
        page = to
        // The same zoom of this page's own fitted size; where the page's corner is stays as
        // it was, and clamping brings a page of another size back inside its edges.
        val b = box(page)
        val s = pxPerPt()
        when (land) {
            Land.SAME_PLACE -> Unit
            Land.TOP -> y0 = -b.y0 * s
            Land.BOTTOM -> y0 = viewHeightPx - (b.y1 - b.y0) * s - b.y0 * s
        }
        clamp()
        return true
    }

    /** Screen pixels per PDF point, at the current zoom. */
    fun pxPerPt(): Float = fittedPxPerPt(page) * zoom

    /** Screen pixels per PDF point for [page] at normal size, on show or not: how big to draw its picture. */
    fun fittedPxPerPt(page: Int): Float = scaleToFit(box(page), viewWidthPx, viewHeightPx)

    /** Zooms by [factor], keeping the spot under the fingers ([focusX], [focusY]) where it is. */
    fun zoomAround(factor: Float, focusX: Float, focusY: Float) {
        val onPage = screenToPage(focusX, focusY)
        zoom = (zoom * factor).coerceIn(1f, MAX_ZOOM)
        x0 = focusX - onPage.x * pxPerPt()
        y0 = focusY - onPage.y * pxPerPt()
        clamp()
    }

    /**
     * Moves the view the way a finger drag does: positive [dy] goes further down the page.
     * Returns how far the vertical move went past the page's edge (positive past the
     * bottom, negative past the top). The screen uses that to turn the page.
     *
     * A page shorter than the screen (a zoomed landscape slide, say) stays centred and has no
     * edge to push past: it reports 0, or every up or down drag would turn the page. With a
     * box to fit ([fit]), all this is of the box's edges.
     */
    fun panBy(dx: Float, dy: Float): Float {
        x0 -= dx
        val wantedY = y0 - dy
        y0 = wantedY
        clamp()
        val b = box(page)
        return if ((b.y1 - b.y0) * pxPerPt() > viewHeightPx) y0 - wantedY else 0f
    }

    /**
     * Where the page is on screen, cut to the view: `[left, top, right, bottom]` in pixels. A
     * plain array, not Android's RectF, so it can be tested on the laptop. The whole page's,
     * even with a box to fit: the page round the box that is on screen can be written on too.
     */
    fun pageBoundsPx(): FloatArray = floatArrayOf(
        maxOf(shownX0, 0f),
        maxOf(shownY0, 0f),
        minOf(shownX0 + pageWidthPx(), viewWidthPx.toFloat()),
        minOf(shownY0 + pageHeightPx(), viewHeightPx.toFloat()),
    )

    /**
     * The part of the page on screen, in display points: the view cut to the page's edges.
     * Zoomed in, this is what is drawn again at its true size once the fingers lift (PageView's
     * sharp patch), so it is never bigger than the view in pixels.
     */
    fun visiblePagePart(): Box {
        val b = pageBoundsPx()
        val topLeft = screenToPage(b[0], b[1])
        val bottomRight = screenToPage(b[2], b[3])
        return Box(topLeft.x, topLeft.y, bottomRight.x, bottomRight.y)
    }

    fun panToShow(box: Box): Boolean {
        if (zoom <= 1.05f) return false
        val visible = visiblePagePart()
        if (box.x0 >= visible.x0 + 8 && box.x1 <= visible.x1 - 8 &&
            box.y0 >= visible.y0 + 8 && box.y1 <= visible.y1 - 8) return false
        x0 = (viewWidthPx - (box.x0 + box.x1) * pxPerPt()) / 2
        y0 = (viewHeightPx - (box.y0 + box.y1) * pxPerPt()) / 2
        clamp()
        return visible != visiblePagePart()
    }

    /**
     * A viewport for the same pages and [fit] in a view of that size, on the same page. At normal
     * size the page is fitted; zoomed in, the zoom stays and what was in the middle of this view
     * goes to the middle of the new one, as far as the page's edges allow.
     */
    fun resized(viewWidthPx: Int, viewHeightPx: Int): Viewport {
        val fresh = Viewport(sizes, viewWidthPx, viewHeightPx, fit).also { it.goTo(page) }
        if (zoom > 1.05f) {
            val middle = screenToPage(this.viewWidthPx / 2f, this.viewHeightPx / 2f)
            val at = fresh.pageToScreen().map(middle)
            fresh.zoomAround(zoom, at.x, at.y)
            fresh.panBy(at.x - viewWidthPx / 2f, at.y - viewHeightPx / 2f)
        }
        return fresh
    }

    /** Display points on the page to screen pixels: what drawing the page needs. */
    fun pageToScreen(): Affine = Affine.scale(pxPerPt()).then(Affine.translate(shownX0, shownY0))

    /** Where a screen pixel is on the page, in display points. It can be off the page's edges. */
    fun screenToPage(x: Float, y: Float): Pt = Pt((x - shownX0) / pxPerPt(), (y - shownY0) / pxPerPt())

    /** What fills the screen at normal size: [page]'s box to fit, or the whole page. */
    private fun box(page: Int): Box = fit?.get(page) ?: Box(0f, 0f, sizes[page].w, sizes[page].h)

    private fun pageWidthPx() = sizes[page].w * pxPerPt()

    private fun pageHeightPx() = sizes[page].h * pxPerPt()

    /**
     * The box (the whole page without [fit]) smaller than the screen in a direction: centred.
     * Bigger: its edges can't come inside the screen. Worked out on where the box is, then
     * turned back into where the page's corner is.
     */
    private fun clamp() {
        val b = box(page)
        val s = pxPerPt()
        x0 = clampAxis(x0 + b.x0 * s, (b.x1 - b.x0) * s, viewWidthPx.toFloat()) - b.x0 * s
        y0 = clampAxis(y0 + b.y0 * s, (b.y1 - b.y0) * s, viewHeightPx.toFloat()) - b.y0 * s
    }

    private fun clampAxis(start: Float, length: Float, view: Float): Float =
        if (length <= view) (view - length) / 2 else start.coerceIn(view - length, 0f)

    companion object {
        const val MAX_ZOOM = 4f

        /** Screen pixels per point that make [box] fill a [viewWidthPx] × [viewHeightPx] view, whole. */
        fun scaleToFit(box: Box, viewWidthPx: Int, viewHeightPx: Int): Float =
            minOf(viewWidthPx / (box.x1 - box.x0), viewHeightPx / (box.y1 - box.y0))
    }
}
