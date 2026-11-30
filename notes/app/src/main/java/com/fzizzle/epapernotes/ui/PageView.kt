package com.fzizzle.epapernotes.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.geometry.Pt
import com.fzizzle.epapernotes.ink.Box
import com.fzizzle.epapernotes.ink.Stroke
import com.fzizzle.epapernotes.ink.StrokeStyle
import com.fzizzle.epapernotes.tools.PenButton
import kotlin.math.abs

/**
 * Shows one page at a time (spec §6.2) and moves it with fingers: two fingers pinch-zoom;
 * zoomed in, one finger moves around the page, and pushing on past the top or bottom edge
 * turns the page. While fast-ink is on, Onyx handles the pen and it's ignored here; while it's
 * paused for a selection, a snip or a paste, the pen goes to [penHandler].
 *
 * New strokes are drawn here too, on top of any page rendering that doesn't contain them yet
 * (see InkOverlay). That keeps them on screen whenever the view redraws, at any zoom, without
 * re-rendering while the owner is writing.
 *
 * While fast-ink is on, the view isn't redrawn for each new stroke ([addStroke]): the panel
 * shows Onyx's ink, not this view. It catches up when the pen rests ([whenPenRests]), and
 * whoever pauses fast-ink redraws it first.
 */
class PageView(context: Context) : View(context) {

    /**
     * Fast-ink must pause while fingers move the page, so these tell the screen when. Only a
     * gesture that starts to pinch or to move a zoomed page counts: a touch that stays put, as
     * a palm's does, says nothing, so it doesn't pause fast-ink and redraw the page (owner,
     * 2026-11-10: palm touches made the screen refresh). [onFingerGestureEnd] follows every
     * [onFingerGestureStart], when the last finger lifts.
     */
    var onFingerGestureStart: () -> Unit = {}
    /** [moved] is true when the gesture zoomed or moved the page. */
    var onFingerGestureEnd: (moved: Boolean) -> Unit = {}
    var onViewportChanged: () -> Unit = {}

    /**
     * The pen touched down, or started or went on hovering, with this button held. Hover
     * comes first, often 100–500 ms before touch-down (probe results §2), so the live line can
     * be set before the first point. Called before the finger handling, for pen events only.
     */
    var onStylusDown: (PenButton) -> Unit = {}
    var onStylusHover: (PenButton) -> Unit = {}

    /** Button 2 pressed while hovering close, then dragged: an eraser trail in view pixels ([HoverErase]). */
    var onHoverEraseTrail: (List<FloatArray>) -> Unit = {}
    private val hoverErase = HoverErase()

    /**
     * While set, pen events go here instead of being ignored. Set only while fast-ink is off
     * for a tool (ToolState.fastInkOn is false): with fast-ink on, Onyx has the pen.
     */
    var penHandler: ((MotionEvent) -> Boolean)? = null

    /**
     * Asked when a finger lands. False means fingers are ignored for now: that whole gesture,
     * until the last finger lifts, does nothing at all. The screen says false while the pen is
     * writing, so a palm that lands mid-stroke neither pauses fast-ink nor moves the page (spec §6.2).
     */
    var fingersAllowed: () -> Boolean = { true }

    /** True from a finger landing while [fingersAllowed] said no, until the next finger gesture begins. */
    private var ignoringFingers = false

    /** A one-finger tap, in view pixels. */
    var onFingerTap: (x: Float, y: Float) -> Unit = { _, _ -> }

    /** A finger held still on the page for about half a second, in view pixels. */
    var onFingerLongPress: (x: Float, y: Float) -> Unit = { _, _ -> }

    /** The selection box, snip rectangle and so on, drawn on top of the page. */
    var selectionLayer: SelectionLayer? = null

    /**
     * The picture a refit of the page on show waited for has come ([refitWhenDrawn]). The
     * screen lays the page out with its new box now, so the pen's mapping changes with what
     * the panel shows, and returns true; or false if the owner has started on the page since,
     * and then nothing in view changes. UI thread.
     */
    var onRefitReady: () -> Boolean = { false }

    /** Called after a fresh page rendering, made at the page's ink [version], is put on screen. */
    var onPageShown: (page: Int, version: Int) -> Unit = { _, _ -> }

    /**
     * A picture asked for ahead of a jump ([readyFor]) has arrived or failed. Called after the
     * picture is kept, if it was. UI thread.
     */
    var onPictureReady: (page: Int) -> Unit = {}

    /** Asks for [page] to be drawn [widthPx] wide. The answer comes back through [pageRendered]. */
    var requestRender: (page: Int, widthPx: Int) -> Unit = { _, _ -> }

    /**
     * Asks for [part] of [page], in display points, drawn at [pxPerPt]: the sharp patch (see
     * [Patch]). The answer comes back through [regionRendered] with the same [token].
     */
    var requestRegionRender: (page: Int, part: Box, pxPerPt: Float, token: Int) -> Unit = { _, _, _, _ -> }

    /**
     * True while Onyx has the panel (fast-ink is on) and the pen is up. Only then may a page's
     * picture be swapped for a fresher one without anyone seeing ([bakeIfFull]): the panel isn't
     * showing this view, and no stroke is under way. The screen says; until it does, never.
     */
    var quietTime: () -> Boolean = { false }

    /**
     * Whether a neighbour [page]'s picture may be made ahead now ([readyNeighbours]). With
     * Trim margins the screen says no until the page's printed area is measured: asked for
     * before, the picture came at the whole page's width and again at the trimmed one, two
     * drawings and two pictures kept for every page turned to. The screen calls [readyAhead]
     * once the measure is in.
     */
    var mayReadyAhead: (page: Int) -> Boolean = { true }

    var viewport: Viewport? = null
        private set
    private var sizes: List<SizePt> = emptyList()
    private var toDisplay: List<Affine> = emptyList()

    /** Trim margins: each page's box to fit (see Viewport), or null to fit whole pages. */
    private var fit: List<Box>? = null

    /** [fit] has boxes the viewport doesn't have yet ([refitLater]): it takes them at the next page turn. */
    private var fitWaiting = false

    // The page on show and the picture width its new box needs, while that picture is on its
    // way for a refit ([refitWhenDrawn]). Forgotten if the page is left, turned or laid out
    // again first: the box then waits for the next page turn, as [refitLater] keeps it.
    private var refitPage = NO_REFIT
    private var refitWidth = 0

    // Meanwhile a picture for the page's present layout came, and showing it was held (its ink
    // version), so the panel goes straight to the refitted page: shown after all if the refit is
    // given up. Null when none was held.
    private var heldForRefit: Int? = null

    private fun forgetRefit() {
        refitPage = NO_REFIT
        heldForRefit = null
    }

    /** A page rendering, and the page's ink version it contains. */
    private class Rendered(val bitmap: Bitmap, val version: Int)

    // A picture that leaves the cache has its memory freed at once (see PageBitmaps). That is
    // safe because the cache is the only thing that keeps page pictures, and it's only touched
    // on the UI thread: a rendering belongs to nobody else from the moment pageRendered gets
    // it, and onDraw takes a picture out and draws it in one go, with no put or invalidate in
    // between, so it never holds one that has been freed.
    private val bitmaps = PageBitmaps<Rendered>(200L * 1024 * 1024, { it.bitmap.byteCount.toLong() }) { it.bitmap.recycle() }

    // Renders on their way, and the ink version each will contain. A render that was on its
    // way when its page changed arrives stale (InkOverlay.isStale): it's kept for showing,
    // and asked for again.
    private val inFlight = mutableMapOf<Pair<Int, Int>, Int>()

    // Renders on their way when their page was left or rotated: thrown away when they come.
    // The worker answers in order, so each comes before any asked for again at that width.
    private val dropped = mutableListOf<Pair<Int, Int>>()

    // Renders on their way that nothing on screen is waiting for (see bakeIfFull): when one
    // comes, the view isn't redrawn and the screen isn't told.
    private val quietRenders = HashSet<Pair<Int, Int>>()

    // Renders on their way that a jump is waiting on (readyFor): when one arrives or fails,
    // onPictureReady is called once for its page.
    private val awaitedRenders = HashSet<Pair<Int, Int>>()

    /**
     * Zoomed in, the page's picture is the whole page at its fitted size, scaled up, so small
     * text is blurry. Once the fingers lift, the part on screen ([Viewport.visiblePagePart]) is
     * drawn again at its true size and laid over it: the sharp patch. At most the view's size,
     * so it costs less memory than a bigger whole-page picture would. It's made at the page's
     * ink [version], like a page picture (see InkOverlay).
     */
    private class Patch(val page: Int, val part: Box, val bitmap: Bitmap, val version: Int)

    // Only one, for the page and part on show: any zoom, move, turn or rotation drops it at
    // once ([dropPatch]), and its memory goes back then. Like the page pictures it's touched
    // on the UI thread only, so onDraw never holds one that has been freed.
    private var patch: Patch? = null

    // Goes up with every patch asked for and every one dropped: an answer carrying an older
    // token was asked for a view that has gone, and is thrown away.
    private var patchToken = 0

    // The token of a quiet patch on its way ([bakeIfFull]): when it comes, it replaces the patch
    // on show without a redraw and without telling the screen. NO_QUIET_PATCH when none is.
    private var quietPatchToken = NO_QUIET_PATCH

    /**
     * True from asking for a sharp patch until it arrives or is dropped. The screen holds the
     * clean refresh after a zoom for it, so the zoom ends in one panel update, not two.
     */
    var sharpPatchComing = false
        private set

    private val ink = InkOverlay()

    private var pinching = false

    /** True from the first finger landing until the last one lifts ([onFingerGestureStart] to [onFingerGestureEnd]). */
    var fingersDown = false
        private set
    private var pastEdge = 0f
    private var movedThisGesture = false

    /** True once this finger gesture has begun to pinch or move the page ([onFingerGestureStart] said so). */
    private var gestureStarted = false

    /**
     * When the pen was last seen, hovering or touching. Hover events keep coming while it's in
     * range. A finger landing while the pen is near, or just after, is taken for the palm and
     * ignored (probe results §4: a palm leaks short touches just after the pen lifts).
     */
    private var penSeenAt = Long.MIN_VALUE / 2

    private val placeholder = Paint().apply { color = Color.rgb(235, 235, 235) }
    private val pagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    // Pixel for pixel: for a picture drawn at its true size (the page at normal size, the
    // sharp patch) on whole pixels, smoothing would only blur it.
    private val unscaledPaint = Paint().apply { isFilterBitmap = false }
    // Not smoothed: solid, like Onyx's live ink and the page's renderings of it (PdfFile.render).
    // This is what the panel shows of a new stroke once Onyx hands it back after a pause.
    private val inkPaint = Paint().apply { strokeCap = Paint.Cap.ROUND }
    private val inkPath = Path() // used again for each see-through stroke, rather than made anew

    /**
     * Lays out the document. [pdfToDisplay] is each page's PDF-to-display transform; [fit] each
     * page's box to fit the view to (Trim margins), or null for whole pages. UI thread.
     */
    fun setPages(pageSizes: List<SizePt>, pdfToDisplay: List<Affine>, startPage: Int, fit: List<Box>? = null) {
        if (width == 0) {
            post { setPages(pageSizes, pdfToDisplay, startPage, fit) }
            return
        }
        sizes = pageSizes
        toDisplay = pdfToDisplay
        this.fit = fit
        fitWaiting = false
        layoutWaiting = false
        forgetRefit()
        awaitedRenders.clear()
        dropPatch()
        viewport = Viewport(pageSizes, width, height, fit).also { it.goTo(startPage) }
        invalidate()
        onViewportChanged()
    }

    /**
     * New boxes to fit pages to (Trim margins found some), for the same pages. Each page is
     * fitted to its box from the next page turn: the page on show stays where it is, so it
     * never moves under the pen. UI thread.
     */
    fun refitLater(fit: List<Box>?) {
        this.fit = fit
        fitWaiting = true
        // The neighbours' pictures made ahead were for their old boxes: made again for the new
        // ones now, so turning to one finds its picture ready and costs one panel update.
        // Asked for here, not by a redraw, which the panel could show for nothing.
        val v = viewport ?: return
        if (!pinching) readyNeighbours(v)
    }

    /**
     * [fit] has a new box for the page on show, and nothing has touched the page since it was
     * arrived at. Its picture at the width that box needs is asked for first; the layout, and
     * with it the pen's mapping and limit, stay as they are until it comes, then
     * [onRefitReady] makes the change and the picture shows it, in one panel update. Returns
     * true if that picture is here already: the screen refits and shows it now. Like
     * [refitLater], the next page turn takes the new boxes in any case. UI thread.
     */
    fun refitWhenDrawn(fit: List<Box>): Boolean {
        refitLater(fit)
        val v = viewport ?: return false
        val w = widthWithBox(v.page)
        val have = bitmaps.get(v.page, w)
        if (have != null && !ink.isStale(v.page, have.version)) return true
        refitPage = v.page
        refitWidth = w
        ensureRendered(v.page, w)
        return false
    }

    /**
     * Lays the pages out with boxes [refitLater] kept, if any, on the page just turned to.
     * A page turned to zoomed in ([keepZoom]) stays as zoomed, about the same middle.
     */
    private fun takeWaitingFit() {
        if (!fitWaiting) return
        fitWaiting = false
        val old = viewport ?: return
        val fresh = Viewport(sizes, width, height, fit).also { it.goTo(old.page) }
        if (old.zoom > 1.05f) {
            // What was in the middle of the view goes back to the middle, at the same zoom.
            val middle = old.screenToPage(width / 2f, height / 2f)
            val at = fresh.pageToScreen().map(Pt(middle.x, middle.y))
            fresh.zoomAround(old.zoom, at.x, at.y)
            fresh.panBy(at.x - width / 2f, at.y - height / 2f)
        }
        viewport = fresh
    }

    /**
     * Whether a page turn keeps the zoom and the place on the page (owner, 2026-11-12), for
     * slides laid out alike; off, a turn always shows the whole page. The screen sets it from
     * the reading settings.
     */
    var keepZoom = true

    /** Back to the whole page, on the same page: the Fit button. False if it's whole already. UI thread. */
    fun fitPage(): Boolean {
        val v = viewport ?: return false
        if (v.zoom <= 1.05f) return false
        v.fit()
        forgetRefit()
        dropPatch()
        invalidate()
        onViewportChanged()
        return true
    }

    /**
     * Previous or next page. Returns false at either end of the document. Zoomed in, with
     * [keepZoom], the new page is shown as zoomed, at the same place or where [land] says, and
     * the part on screen is asked for sharp at once ([sharpPatchComing]).
     */
    fun turn(forward: Boolean, land: Land = Land.SAME_PLACE): Boolean {
        val v = viewport ?: return false
        val leaving = v.page
        val zoomed = keepZoom && v.zoom > 1.05f
        if (!v.turn(forward, keepZoom = zoomed, land = land)) return false
        forgetRefit()
        takeWaitingFit()
        dropPatch()
        forget(leaving)
        invalidate()
        onViewportChanged()
        if (zoomed && !fingersDown) askForPatch()
        return true
    }

    /**
     * True if a fresh picture of [page] at the width it will be shown at is kept already, or if
     * the pages aren't laid out yet. Otherwise asks for it without changing the page on show, the
     * zoom or the sharp patch, and calls [onPictureReady] once when it arrives or fails. UI thread.
     */
    fun readyFor(page: Int): Boolean {
        val v = viewport ?: return true
        val w = renderWidth(v, page)
        val have = bitmaps.get(page, w)
        if (have != null && !ink.isStale(page, have.version)) return true
        awaitedRenders += page to w
        ensureRendered(page, w)
        return false
    }

    /** Jumps straight to [page] (kept within the document). */
    fun goTo(page: Int) {
        val v = viewport ?: return
        val leaving = v.page
        if (page == leaving) return
        v.goTo(page)
        forgetRefit()
        takeWaitingFit()
        dropPatch()
        forget(leaving)
        invalidate()
        onViewportChanged()
    }

    /** Next time [page] is visited, render it afresh so its new ink comes from the PDF. */
    private fun forget(page: Int) {
        if (ink.version(page) == 0) return
        dropRenderings(page)
        // A rendering still on its way may lack strokes this drops, so dropRenderings came first.
        ink.left(page)
    }

    /** [page] turned: its renderings are the wrong way round. Call before [setPages] lays it out anew. UI thread. */
    fun pageRotated(page: Int) {
        dropRenderings(page)
        dropPatch()
    }

    /**
     * True from [pagesRenumbered] until the pages are laid out again ([setPages]): until then
     * this view still has the old page numbers and sizes, so it asks for no picture at all. UI thread.
     */
    private var layoutWaiting = false

    /**
     * A page was added or removed, and the file saved with it: every page after it has a new
     * number. Every picture kept, the sharp patch, and every stroke drawn by hand belong to the
     * old numbers, so all of it goes; renders on their way are thrown away when they come. Safe
     * to drop the strokes: the save just put every one of them into the PDF. Nothing is
     * redrawn, and no picture asked for, until the screen lays the pages out again. UI thread.
     */
    fun pagesRenumbered() {
        forgetRefit()
        fitWaiting = false
        layoutWaiting = true
        removeCallbacks(whenPenRests)
        bitmaps.clear()
        dropped += inFlight.keys
        inFlight.clear()
        quietRenders.clear()
        awaitedRenders.clear()
        dropPatch()
        ink.clear()
    }

    private fun dropRenderings(page: Int) {
        if (page == refitPage) forgetRefit() // that picture is dropped when it comes, and fresh ones asked for
        bitmaps.invalidate(page)
        inFlight.keys.filter { it.first == page }.forEach {
            inFlight.remove(it)
            quietRenders.remove(it)
            // A jump waiting on it (readyFor) is still told when it comes: pageRendered, renderFailed.
            dropped += it
        }
    }

    /** The page's ink version now (see InkOverlay): a rendering asked for from now on contains everything up to it. */
    fun inkVersion(page: Int): Int = ink.version(page)

    private var undrawnStrokes = false

    /** True while new strokes kept for fast-ink are waiting for the view to draw them. */
    val hasUndrawnStrokes: Boolean get() = undrawnStrokes

    /**
     * A stroke just written on [page]: show it until the page's rendering includes it. UI thread.
     *
     * [redraw] is false while Onyx draws the pen's ink on the panel itself (fast-ink is on).
     * The panel doesn't show this view then, so drawing the page again, with every stroke
     * written on it so far, after each new stroke was work nobody saw, and it got slower the
     * fuller the page was. The stroke is kept and drawn the next time the view draws:
     *  - whoever pauses fast-ink must call invalidate(), or the panel would show the page
     *    without the newest strokes (WritingActivity.pausePenAndRedraw and toolStateChanged do);
     *  - and the view catches up by itself once the pen has rested ([whenPenRests]).
     */
    fun addStroke(page: Int, stroke: Stroke, redraw: Boolean) {
        ink.add(page, stroke)
        if (redraw) invalidate() else undrawnStrokes = true
        removeCallbacks(whenPenRests)
        postDelayed(whenPenRests, PEN_REST_MS)
    }

    /**
     * No new stroke for [PEN_REST_MS]. The view draws itself again, so its own picture has the
     * strokes it skipped ([addStroke]) even if nothing pauses fast-ink for a long while: should
     * the tablet ever show this view without the app pausing fast-ink first (a system panel
     * sliding over it, say), the strokes are there. With fast-ink on the panel ignores this
     * draw, as it ignored the one after every stroke before.
     */
    private val whenPenRests = Runnable {
        invalidate()
        bakeIfFull()
    }

    /**
     * The page on show has more than [InkOverlay.BAKE_AFTER] strokes drawn by hand on top of
     * its picture: ask for a fresh picture with them in it, so later redraws (a pinch, a
     * dragged selection) don't draw them one by one. Unlike [pageChanged], nothing is waiting
     * to see this picture, so it's a quiet render: see [pageRendered] for why its arrival
     * neither redraws the view nor pauses fast-ink.
     */
    private fun bakeIfFull() {
        if (layoutWaiting) return
        val v = viewport ?: return
        if (pinching || fingersDown || !quietTime()) return
        val page = v.page
        // Zoomed in and still, the sharp patch is what's on top, and strokes are drawn by hand
        // over it from its version (onDraw), so it's baked too. The page picture under it still
        // is as well: it's what's drawn the moment the page moves and the patch goes.
        bakePatchIfFull(v)
        val w = renderWidth(v, page)
        // No picture at this width, a stale one, or one on its way: the usual path has it in hand.
        val have = bitmaps.get(page, w) ?: return
        if (ink.isStale(page, have.version) || inFlight.containsKey(page to w)) return
        val byHand = ink.count(page, have.version)
        if (byHand <= InkOverlay.BAKE_AFTER) return
        // As in ensureRendered: every stroke counted now reached the PDF before this request.
        inFlight[page to w] = ink.version(page)
        quietRenders += page to w
        android.util.Log.i("Notes", "render requested page=$page width=$w version=${ink.version(page)} (quiet: $byHand strokes drawn by hand)")
        requestRender(page, w)
    }

    /**
     * [bakeIfFull] for the sharp patch on show: when more than [InkOverlay.BAKE_AFTER] strokes
     * are drawn by hand over it, a fresh one with them in it is asked for, quietly.
     */
    private fun bakePatchIfFull(v: Viewport) {
        val p = patch ?: return
        val part = v.visiblePagePart()
        if (!patchCovers(v.page) || p.part != part) return
        if (sharpPatchComing || quietPatchToken == patchToken) return // one on its way
        val byHand = ink.count(v.page, p.version)
        if (byHand <= InkOverlay.BAKE_AFTER) return
        patchToken++ // the patch on show stays; anything that drops it drops this one too
        quietPatchToken = patchToken
        android.util.Log.i("Notes", "patch requested page=${v.page} (quiet: $byHand strokes drawn by hand)")
        requestRegionRender(v.page, part, v.pxPerPt(), patchToken)
    }

    /**
     * The patch asked for with [token] couldn't be made. It's no longer on its way, so the
     * next rest or gesture can ask again; the scaled-up page, or the patch on show, stays. UI thread.
     */
    fun regionFailed(token: Int) {
        if (token != patchToken) return // asked for a view that has gone anyway
        if (token == quietPatchToken) quietPatchToken = NO_QUIET_PATCH else sharpPatchComing = false
    }

    // True once the document has been left ([release]). UI thread.
    private var released = false

    /**
     * The document is being left: every page picture and the sharp patch are freed now. Left
     * to the garbage collector they stayed for minutes (about 135 MB after ten page turns),
     * since it only sees their small Java side. A picture still being made arrives later and
     * is freed as it comes; nothing is drawn from here on but the background. UI thread.
     */
    fun release() {
        released = true
        removeCallbacks(whenPenRests)
        awaitedRenders.clear()
        dropPatch()
        bitmaps.clear()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(whenPenRests)
    }

    /**
     * [page]'s ink changed in a way the overlay can't show, like an erase or a move, and the
     * change has reached the PDF: render it afresh. The old rendering stays on screen until
     * the fresh one arrives, so nothing is redrawn now. UI thread.
     */
    fun pageChanged(page: Int) {
        ink.changed(page)
        val v = viewport ?: return
        if (page != v.page) return
        // The patch, and any on its way, are from before the change: never shown again.
        dropPatch()
        // Fingers down: the gesture's end asks for it, for wherever the page is left.
        // The patch first: it's what the owner sees, and the page's picture under it isn't.
        if (!fingersDown) askForPatch()
        if (!pinching) ensureRendered(page, renderWidth(v, page))
    }

    /**
     * Every page now looks different (the contrast changed): forget every page picture and the
     * sharp patch, and ask again for what's on show, as [pageChanged] does. Renders already on
     * their way were made the old way: dropped when they come (see [pageRendered], and the
     * patch's token). Nothing is redrawn now: the panel keeps the old look until the new one
     * arrives and goes to it the usual way ([onPageShown]). UI thread.
     */
    fun dropAllRenderings() {
        sizes.indices.forEach { dropRenderings(it) }
        awaitedRenders.clear()
        dropPatch()
        val v = viewport ?: return
        if (!fingersDown) askForPatch()
        if (!pinching) ensureRendered(v.page, renderWidth(v, v.page))
    }

    /** Rendering failed (a damaged page, say). Forget it, so it's asked for again next time. UI thread. */
    fun renderFailed(page: Int, widthPx: Int) {
        if (dropped.remove(page to widthPx)) {
            // As in pageRendered: a jump that waited on a dropped picture is still told.
            answerDroppedWait(page, widthPx)
            return
        }
        inFlight.remove(page to widthPx)
        quietRenders.remove(page to widthPx)
        val awaited = awaitedRenders.remove(page to widthPx)
        if (page == refitPage && widthPx == refitWidth) {
            // No refit then: the page stays as it is, with the picture held for it, if any.
            val held = heldForRefit
            forgetRefit()
            if (held != null) showPicture(page, held)
        }
        if (awaited) onPictureReady(page)
    }

    /** Where the page on show is, for the selection layer. Null until the pages are laid out. */
    fun frame(): PageFrame? {
        val v = viewport ?: return null
        return PageFrame(toDisplay[v.page], v.pageToScreen(), sizes[v.page], width, height)
    }

    /**
     * The view changed size: when only the height changed (the find bar appeared or went), keep
     * the zoom and the place; when the width changed (the tablet turned), refit the same page.
     */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // Pictures a jump waits on (readyFor) were asked for at the old size: forgotten at any
        // change of size, to no size too.
        awaitedRenders.clear()
        val old = viewport ?: return
        if (w == 0 || h == 0) return
        dropPatch()
        forgetRefit()
        val next = if (w == oldw) {
            old.resized(w, h)
        } else {
            // The page refits anyway, so boxes waiting for a page turn come in now too.
            fitWaiting = false
            Viewport(sizes, w, h, fit).also { it.goTo(old.page) }
        }
        viewport = next
        if (w == oldw && next.zoom > 1.05f && !fingersDown) askForPatch()
        invalidate()
        onViewportChanged()
    }

    /**
     * A dropped picture came, or failed: a jump waiting on it ([readyFor]) is told. Not while the
     * same picture has been asked for again since: then the wait is for that one, which answers
     * when it comes.
     */
    private fun answerDroppedWait(page: Int, widthPx: Int) {
        val key = page to widthPx
        if (!inFlight.containsKey(key) && awaitedRenders.remove(key)) onPictureReady(page)
    }

    /** A rendering arrived from the worker. UI thread. */
    fun pageRendered(page: Int, widthPx: Int, bitmap: Bitmap) {
        if (released) return bitmap.recycle()
        if (dropped.remove(page to widthPx)) {
            // Asked for before the page was left or rotated: never shown, so its memory goes back at once.
            bitmap.recycle()
            // A jump that waited on it is told all the same, and goes on without the picture.
            answerDroppedWait(page, widthPx)
            return
        }
        val awaited = awaitedRenders.remove(page to widthPx)
        acceptRendered(page, widthPx, bitmap)
        if (awaited) onPictureReady(page)
    }

    private fun acceptRendered(page: Int, widthPx: Int, bitmap: Bitmap) {
        val version = inFlight.remove(page to widthPx) ?: 0
        val quiet = quietRenders.remove(page to widthPx)
        val forRefit = page == refitPage && widthPx == refitWidth
        val held = if (forRefit) heldForRefit else null
        if (forRefit) forgetRefit()
        val stale = ink.isStale(page, version)
        android.util.Log.i("Notes", "rendered page=$page width=$widthPx version=$version of ${ink.version(page)}${if (stale) " (stale, asking again)" else ""}${if (quiet) " (quiet)" else ""}")
        if (quiet && !stale && page == viewport?.page) {
            val have = bitmaps.get(page, widthPx)
            if (have != null && !ink.isStale(page, have.version)) {
                // A quiet render (bakeIfFull), and the picture it was to replace is still good,
                // so nothing on screen waits for this one. It shows the same page as that
                // picture plus the strokes drawn by hand, so it's swapped in without a redraw
                // and without telling the screen: no pause of fast-ink, nothing new on the
                // panel. The next draw, whenever something else asks for one, uses it.
                // Only while Onyx still has the panel, though. If fast-ink has gone off since
                // (a selection, a dialog), the view is what the panel shows, and its strokes
                // must not change their look under the owner's eyes: thrown away, asked for
                // again at a later rest.
                if (quietTime()) bitmaps.put(page, widthPx, Rendered(bitmap, version)) else bitmap.recycle()
                return
            }
            // The picture it was to replace has gone or is stale: this one is needed after all.
        }
        // A stale one for a page that was left may lack strokes InkOverlay.left dropped: not kept.
        if (stale && page != viewport?.page) {
            bitmap.recycle()
            return
        }
        // Otherwise even a stale one is kept: it's closer to the page than what's showing. Drawing asks again.
        bitmaps.put(page, widthPx, Rendered(bitmap, version))
        // A refit is waiting for its picture (refitWhenDrawn): this one, for the layout on
        // show, is kept but not shown, so the panel goes once, straight to the refitted page.
        if (page == refitPage) {
            if (!stale) heldForRefit = version
            return
        }
        // The picture the refit waited for: it's for the new layout, so it's shown only along
        // with it. If the page changed meanwhile, or the screen won't refit it now, it's kept
        // for later, and what was held is shown instead (nothing, if nothing was).
        if (forRefit && (stale || !onRefitReady())) {
            if (held != null) showPicture(page, held)
            return
        }
        // Under a good sharp patch this picture isn't seen (onDraw), so nothing in view changes:
        // showing it would be a second panel update after the patch's own. Used once the patch goes.
        if (!stale && patchCovers(page)) return
        // A picture at a width the page no longer has (one asked for before a refit, say), while
        // a good one at today's width is kept: it isn't drawn (onDraw takes today's), so it
        // isn't shown either, which would cost a panel update for nothing.
        val v = viewport
        if (v != null && page == v.page && widthPx != renderWidth(v, page)) {
            val current = bitmaps.get(page, renderWidth(v, page))
            if (current != null && !ink.isStale(page, current.version)) return
        }
        // Only the page on show: a neighbour got ready for the next page turn changes nothing in view.
        if (page == viewport?.page) invalidate()
        if (!stale) onPageShown(page, version)
    }

    /** A picture of the page on show, made at ink [version], held back until now: on screen and to the panel. */
    private fun showPicture(page: Int, version: Int) {
        invalidate()
        onPageShown(page, version)
    }

    /** A sharp patch arrived from the worker, asked for with [token] at the page's ink [version]. UI thread. */
    fun regionRendered(page: Int, part: Box, token: Int, version: Int, bitmap: Bitmap) {
        val v = viewport
        // Asked for a view that has gone since (a zoom, a move, a turn, a change): never shown.
        if (released || token != patchToken || v == null || page != v.page || part != v.visiblePagePart()) {
            bitmap.recycle()
            return
        }
        if (token == quietPatchToken) {
            quietPatchToken = NO_QUIET_PATCH
            // As a quiet page picture (pageRendered): the same view plus the strokes drawn by
            // hand, swapped in without a redraw, and only while Onyx has the panel. Otherwise
            // the view is what the panel shows: thrown away, asked for again at a later rest.
            val old = patch
            if (quietTime() && old != null && patchCovers(page)) {
                patch = Patch(page, part, bitmap, version)
                old.bitmap.recycle()
            } else {
                bitmap.recycle()
            }
            return
        }
        sharpPatchComing = false
        patch?.bitmap?.recycle() // none is kept while one is on its way; freed all the same if so
        patch = Patch(page, part, bitmap, version)
        invalidate()
        // To the panel the way a fresh page picture goes.
        onPageShown(page, version)
    }

    /**
     * Zoomed in, with the page still: asks for the part on screen at its true size, unless the
     * patch drawn now is that already. UI thread.
     */
    private fun askForPatch() {
        if (layoutWaiting) return // asked again once laid out
        val v = viewport ?: return
        // Not at normal size, nor while one is on its way: that one is for this very view, as
        // anything that changed the view dropped it.
        if (v.zoom <= 1.05f || sharpPatchComing) return
        val part = v.visiblePagePart()
        if (patchCovers(v.page) && patch?.part == part) return
        dropPatch()
        sharpPatchComing = true
        requestRegionRender(v.page, part, v.pxPerPt(), patchToken)
    }

    /** Lets go of the patch, freeing its memory, and of any on its way. UI thread. */
    private fun dropPatch() {
        patch?.bitmap?.recycle()
        patch = null
        patchToken++
        quietPatchToken = NO_QUIET_PATCH
        sharpPatchComing = false
    }

    /** True when a sharp patch from since [page]'s last change lies over it. */
    private fun patchCovers(page: Int): Boolean {
        val p = patch ?: return false
        return p.page == page && !ink.isStale(page, p.version)
    }

    /**
     * How wide to render the page: its fitted width, zoomed in or not. Zoomed in it's scaled
     * up, and that is what shows while fingers move; once they lift, the sharp patch ([Patch])
     * draws the part on screen at its true size. A full page at 4x would need about 285 MB.
     *
     * Each page at its own fitted scale, so a neighbour got ready ahead is at the width it will
     * be shown at: the page on show as the viewport fits it now, any other with the box it
     * will get when turned to ([fit], which may have come since: [refitLater]). Fitted to a
     * trimmed box (Trim margins) the whole page is wider than the view; it's kept to
     * [MAX_PICTURE_WIDTH] views wide all the same, for memory, and the sharp patch makes up
     * for it once zoomed in.
     */
    private fun renderWidth(v: Viewport, page: Int): Int =
        if (page == v.page) pictureWidth(page, v.fittedPxPerPt(page)) else widthWithBox(page)

    /** [page]'s picture width with the box it gets from [fit] when next laid out or turned to. */
    private fun widthWithBox(page: Int): Int =
        pictureWidth(page, Viewport.scaleToFit(fit?.get(page) ?: Box(0f, 0f, sizes[page].w, sizes[page].h), width, height))

    private fun pictureWidth(page: Int, pxPerPt: Float): Int =
        minOf(Math.round(sizes[page].w * pxPerPt), Math.round(width * MAX_PICTURE_WIDTH))

    /** At normal size, the pages either side of the one on show are made ahead, so turning to one is instant. */
    private fun readyNeighbours(v: Viewport) {
        // Zoomed in, a turn usually comes after zooming out, so nothing is made ahead; unless
        // the zoom stays through a turn. The pictures are at their fitted width either way.
        if (v.zoom > 1.05f && !keepZoom) return
        for (page in listOf(v.page + 1, v.page - 1)) {
            if (page in 0 until v.pageCount && mayReadyAhead(page)) ensureRendered(page, renderWidth(v, page))
        }
    }

    /** Asks for the neighbours' pictures now, as a draw would: something they waited for has come ([mayReadyAhead]). UI thread. */
    fun readyAhead() {
        val v = viewport ?: return
        if (!pinching) readyNeighbours(v)
    }


    private fun ensureRendered(page: Int, widthPx: Int) {
        if (layoutWaiting) return // the old page numbers: asked again once laid out (pagesRenumbered)
        val have = bitmaps.get(page, widthPx)
        if ((have != null && !ink.isStale(page, have.version)) || inFlight.containsKey(page to widthPx)) return
        // Strokes counted now were all sent to the PDF before this request, and the worker
        // handles things in order, so this rendering will contain them.
        inFlight[page to widthPx] = ink.version(page)
        android.util.Log.i("Notes", "render requested page=$page width=$widthPx version=${ink.version(page)}")
        requestRender(page, widthPx)
    }

    private var findPage = -1
    private var findHits = emptyList<List<Box>>()
    private var findActive = -1
    private val hitFill = Paint()
    private val hitBorder = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    fun setFindHits(page: Int, hits: List<List<Box>>, activeIndex: Int) {
        findPage = page
        findHits = hits
        findActive = activeIndex
    }

    fun clearFindHits() = setFindHits(-1, emptyList(), -1)

    private fun bounds(boxes: List<Box>) = Box(boxes.minOf { it.x0 }, boxes.minOf { it.y0 },
        boxes.maxOf { it.x1 }, boxes.maxOf { it.y1 })

    fun ensureHitVisible(boxes: List<Box>): Boolean {
        if (boxes.isEmpty() || viewport?.panToShow(bounds(boxes)) != true) return false
        dropPatch()
        askForPatch()
        invalidate()
        onViewportChanged()
        return true
    }

    fun hitScreenRect(boxes: List<Box>): android.graphics.Rect? {
        val transform = viewport?.pageToScreen() ?: return null
        if (boxes.isEmpty()) return null
        val box = bounds(boxes)
        val start = transform.map(Pt(box.x0, box.y0))
        val end = transform.map(Pt(box.x1, box.y1))
        val rect = android.graphics.Rect(start.x.toInt() - 6, start.y.toInt() - 6,
            end.x.toInt() + 7, end.y.toInt() + 7)
        return rect.takeIf { it.intersect(0, 0, width, height) }
    }

    private fun drawFindHits(canvas: Canvas, transform: Affine) {
        findHits.forEachIndexed { i, boxes ->
            hitFill.color = if (i == findActive) Color.argb(120, 255, 160, 0) else Color.argb(90, 255, 224, 60)
            for (box in boxes) {
                val start = transform.map(Pt(box.x0, box.y0))
                val end = transform.map(Pt(box.x1, box.y1))
                canvas.drawRect(start.x, start.y, end.x, end.y, hitFill)
                if (i == findActive) canvas.drawRect(start.x - 2, start.y - 2, end.x + 2, end.y + 2, hitBorder)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val started = System.nanoTime()
        if (released) return canvas.drawColor(BESIDE_PAGE) // its pictures are gone
        val v = viewport ?: return canvas.drawColor(Color.WHITE)
        // Beside the page is shaded, so it's clear where the page, and writing, ends (owner,
        // 2026-11-10: the white band at the sides looked like page the pen wouldn't write on).
        canvas.drawColor(BESIDE_PAGE)
        val page = v.page
        val toScreen = v.pageToScreen()
        val topLeft = toScreen.map(Pt(0f, 0f))
        val bottomRight = toScreen.map(Pt(sizes[page].w, sizes[page].h))
        val dst = RectF(topLeft.x, topLeft.y, bottomRight.x, bottomRight.y)

        val w = renderWidth(v, page)
        // A stale rendering is still drawn: an old page for a moment is calmer than a blank one.
        // Taken from the cache and drawn straight away, and nothing below puts a picture into
        // the cache or drops one (a render asked for here comes back later, in a message of
        // its own), so this one can't have been freed. Checked all the same: drawing a freed
        // picture would crash the app, and a grey page until the fresh picture comes wouldn't.
        var shown = bitmaps.get(page, w) ?: bitmaps.anyFor(page)
        if (shown != null && shown.bitmap.isRecycled) {
            android.util.Log.w("Notes", "page=$page: its picture was freed while still kept; rendering it again")
            bitmaps.invalidate(page) // so ensureRendered below asks for a fresh one
            shown = null
        }
        when {
            shown == null -> canvas.drawRect(dst, placeholder)
            // The picture is the page's size on screen (normal size, or a zoom that happens to
            // match): drawn as it is, at the page's corner, which is on a whole pixel (Viewport).
            abs(shown.bitmap.width - dst.width()) <= 1f && abs(shown.bitmap.height - dst.height()) <= 1f ->
                canvas.drawBitmap(shown.bitmap, dst.left, dst.top, unscaledPaint)
            // Zoomed in, or a picture kept from another size: scaled to fit the page.
            else -> canvas.drawBitmap(shown.bitmap, null, dst, pagePaint)
        }

        // Zoomed in and still, the sharp patch goes over it, at its own place and size. Only
        // while it's this view's part: it's dropped as soon as the page moves, so this is a check.
        val sharp = patch?.takeIf { patchCovers(page) && it.part == v.visiblePagePart() }
        if (sharp != null) {
            val at = toScreen.map(Pt(sharp.part.x0, sharp.part.y0))
            canvas.drawBitmap(sharp.bitmap, Math.round(at.x).toFloat(), Math.round(at.y).toFloat(), unscaledPaint)
        }

        if (page == findPage) drawFindHits(canvas, toScreen)

        // Whatever the picture on top is missing, whenever it was made. The patch covers all
        // of the page that's on screen, so what's under it doesn't count.
        val missing = ink.newerThan(page, sharp?.version ?: shown?.version ?: 0)
        val pdfToScreen = toDisplay[page].then(toScreen)
        val pxPerPt = v.pxPerPt()
        missing.forEach { drawStroke(canvas, it, pdfToScreen, pxPerPt) }
        undrawnStrokes = false

        selectionLayer?.draw(canvas, PageFrame(toDisplay[page], toScreen, sizes[page], width, height))

        // Don't render mid-pinch: the width keeps changing. It's asked for once the pinch ends.
        if (!pinching) {
            ensureRendered(page, w)
            readyNeighbours(v)
        }

        // Only the slow ones, so the log shows the draws that could make the pen or a drag
        // stutter. "overlay" is how many strokes were drawn here on top of the page's picture.
        val ms = (System.nanoTime() - started) / 1_000_000
        if (ms > SLOW_DRAW_MS) android.util.Log.i("Notes", "draw ms=$ms overlay=${missing.size}")
    }

    /**
     * A close version of the saved ink, standing in until the page re-renders. Each point is
     * mapped to the screen as it's drawn (the same sum as Affine.map), with no list of mapped
     * points made first: on a full page this runs for thousands of points per redraw.
     */
    internal fun drawStroke(canvas: Canvas, stroke: Stroke, pdfToScreen: Affine, pxPerPt: Float) {
        val points = stroke.points
        if (points.isEmpty()) return
        val t = pdfToScreen
        val style = StrokeStyle.of(stroke.kind)
        val rgb = stroke.rgb()
        inkPaint.color = Color.rgb((rgb[0] * 255).toInt(), (rgb[1] * 255).toInt(), (rgb[2] * 255).toInt())
        inkPaint.alpha = (style.opacity * 255).toInt()
        if (style.opacity < 1f) {
            // See-through ink is drawn as one path, once: overlapping pieces would show darker.
            val path = inkPath
            path.reset()
            for (i in points.indices) {
                val p = points[i]
                val x = t.a * p.x + t.c * p.y + t.e
                val y = t.b * p.x + t.d * p.y + t.f
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                if (points.size == 1) path.lineTo(x + 0.01f, y)
            }
            inkPaint.strokeWidth = overlayStrokeWidthPx(stroke, 1f, pxPerPt)
            inkPaint.style = Paint.Style.STROKE
            inkPaint.strokeJoin = Paint.Join.ROUND
            canvas.drawPath(path, inkPaint)
            return
        }
        var fromX = 0f
        var fromY = 0f
        for (i in points.indices) {
            val p = points[i]
            val x = t.a * p.x + t.c * p.y + t.e
            val y = t.b * p.x + t.d * p.y + t.f
            // The first point is drawn as a dot: a line from itself to itself.
            if (i == 0) {
                fromX = x
                fromY = y
            }
            inkPaint.strokeWidth = overlayStrokeWidthPx(stroke, p.pressure, pxPerPt)
            canvas.drawLine(fromX, fromY, x, y, inkPaint)
            fromX = x
            fromY = y
        }
    }

    private val scroller = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            onFingerTap(e.x, e.y)
            return true
        }

        override fun onLongPress(e: MotionEvent) = onFingerLongPress(e.x, e.y)

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            val v = viewport ?: return true
            // At normal size the whole page is showing: a swipe does nothing (spec §6.2).
            if (v.zoom <= 1.05f) return true
            startGesture()
            movedThisGesture = true
            dropPatch()
            val beyond = v.panBy(dx, dy)
            pastEdge = if (beyond != 0f && (pastEdge == 0f || (beyond > 0) == (pastEdge > 0))) pastEdge + beyond else 0f
            invalidate()
            return true
        }
    })

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            startGesture()
            pinching = true
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            movedThisGesture = true
            dropPatch()
            viewport?.zoomAround(d.scaleFactor, d.focusX, d.focusY)
            invalidate()
            onViewportChanged()
            return true
        }

        override fun onScaleEnd(d: ScaleGestureDetector) {
            pinching = false
            invalidate() // now render at the new width
        }
    })

    // Diagnostics for the owner's "have to wait 2 seconds to zoom after a stroke": when does the
    // pen leave the screen's range, and how late do finger touches arrive?
    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (isPen(event)) penSeenAt = event.eventTime
        if (event.actionMasked == MotionEvent.ACTION_HOVER_ENTER || event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
            android.util.Log.i("Notes", "pen ${MotionEvent.actionToString(event.actionMasked)} tool=${event.getToolType(0)} button=${penButtonOf(event)}")
        }
        // Not on exit: the pen leaves hover just as it lands, and a missing button there must
        // not turn a grey lasso line back into ink.
        if (isPen(event) && event.actionMasked != MotionEvent.ACTION_HOVER_EXIT) onStylusHover(penButtonOf(event))
        if (isPen(event)) feedHoverErase(event)
        return super.onHoverEvent(event)
    }

    private fun feedHoverErase(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
            hoverErase.ended()?.let(onHoverEraseTrail)
            return
        }
        val held = event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS && event.isButtonPressed(MotionEvent.BUTTON_STYLUS_SECONDARY)
        for (h in 0 until event.historySize) {
            hoverErase.sample(held, event.getHistoricalPressure(h), event.getHistoricalX(h), event.getHistoricalY(h))?.let(onHoverEraseTrail)
        }
        hoverErase.sample(held, event.pressure, event.x, event.y)?.let(onHoverEraseTrail)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val m = event.actionMasked
        if (isPen(event)) penSeenAt = event.eventTime
        if (m == MotionEvent.ACTION_DOWN && isPen(event)) {
            hoverErase.cancel() // a real touch: Onyx's eraser or the screen has this one
            onStylusDown(penButtonOf(event))
        }
        if (m == MotionEvent.ACTION_DOWN || m == MotionEvent.ACTION_POINTER_DOWN) {
            val lag = android.os.SystemClock.uptimeMillis() - event.eventTime
            android.util.Log.i("Notes", "touch ${MotionEvent.actionToString(m)} tool=${event.getToolType(event.actionIndex)} pointers=${event.pointerCount} deliveredLateMs=$lag")
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // The pen never moves the page (spec §6.2). While fast-ink is off for a tool, it works the tool.
        if (isPen(event)) return penHandler?.invoke(event) ?: false
        if (event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER) return false

        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val penNear = event.eventTime - penSeenAt < PEN_NEAR_MS
            ignoringFingers = penNear || !fingersAllowed()
            if (ignoringFingers) android.util.Log.i("Notes", "fingers ignored: ${if (penNear) "the pen is near" else "the pen is writing"}")
        }
        // A second finger is never the palm, whose leaks are one still touch of 20-35 ms
        // (probe results §4). Ignored only because the pen was just near, a pinch begun 0.3 s
        // after writing was dropped whole (owner, 2026-11-10): it starts here instead, as if its
        // first finger had just landed. Still never while the pen is writing.
        if (ignoringFingers && event.actionMasked == MotionEvent.ACTION_POINTER_DOWN && fingersAllowed()) {
            android.util.Log.i("Notes", "second finger: a pinch, not the palm")
            ignoringFingers = false
            pastEdge = 0f
            movedThisGesture = false
            gestureStarted = false
            fingersDown = true
        }
        // Taken (true), so the rest of the gesture comes here too and is dropped the same way.
        if (ignoringFingers) return true

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pastEdge = 0f
                movedThisGesture = false
                gestureStarted = false
                fingersDown = true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // Pushed well past the top or bottom of a zoomed page: turn the page.
                // Pushed on past the bottom lands at the next page's top, past the top at the previous page's bottom.
                if (abs(pastEdge) > height * TURN_PUSH_FRACTION && turn(forward = pastEdge > 0, land = if (pastEdge > 0) Land.TOP else Land.BOTTOM)) movedThisGesture = true
                pastEdge = 0f
                fingersDown = false
                // The page is still now: the part on screen, sharp, if zoomed in. Asked before
                // the screen hears of the gesture's end, so it can wait for it (sharpPatchComing).
                askForPatch()
                if (gestureStarted) {
                    gestureStarted = false
                    onFingerGestureEnd(movedThisGesture)
                }
            }
        }
        scaler.onTouchEvent(event)
        if (!scaler.isInProgress) scroller.onTouchEvent(event)
        return true
    }

    /** The gesture begins to pinch or move the page: fast-ink pauses now, before the page moves. */
    private fun startGesture() {
        if (gestureStarted) return
        gestureStarted = true
        onFingerGestureStart()
    }

    private fun isPen(event: MotionEvent): Boolean = when (event.getToolType(0)) {
        MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_ERASER -> true
        else -> false
    }

    companion object {
        private const val NO_REFIT = -1

        /** No quiet patch on its way (see quietPatchToken); tokens start at 0 and only go up. */
        private const val NO_QUIET_PATCH = -1

        /** A page's picture is at most this many times the view's width (see renderWidth). */
        private const val MAX_PICTURE_WIDTH = 1.5f

        /** Beside the page: a light grey, darker than [placeholder]'s page-not-drawn-yet grey. */
        private val BESIDE_PAGE = Color.rgb(215, 215, 215)

        /** A draw is only logged when it takes longer than this: half of a 60-a-second frame. */
        private const val SLOW_DRAW_MS = 8L

        /** How long after the last new stroke the pen counts as resting (see [whenPenRests]). */
        private const val PEN_REST_MS = 500L

        /**
         * Button 1 is an ordinary button flag. Button 2 is too while it's pressed with the pen
         * already in range; held as the pen comes into range, it makes the pen report as an
         * eraser instead (probe results §1, a two-button pen with no eraser end). Either way
         * button 2 means the eraser, and it wins over button 1.
         */
        fun penButtonOf(event: MotionEvent): PenButton = when {
            event.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER -> PenButton.ERASER_END
            event.isButtonPressed(MotionEvent.BUTTON_STYLUS_SECONDARY) -> PenButton.ERASER_END
            event.isButtonPressed(MotionEvent.BUTTON_STYLUS_PRIMARY) -> PenButton.LASSO_BUTTON
            else -> PenButton.NONE
        }

        /** A finger landing this soon after the pen was last seen is taken for the palm. */
        const val PEN_NEAR_MS = 500L

        /** How far past the edge a zoomed page must be pushed to turn, as a share of the screen height. */
        const val TURN_PUSH_FRACTION = 0.15f
    }
}

internal fun overlayStrokeWidthPx(stroke: Stroke, pressure: Float, pxPerPt: Float): Float =
    stroke.widthAt(pressure) * pxPerPt
