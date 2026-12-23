package com.fzizzle.epapernotes.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.geometry.Pt
import com.fzizzle.epapernotes.ink.Box
import com.fzizzle.epapernotes.ink.ImageItem
import com.fzizzle.epapernotes.ink.InkItem
import com.fzizzle.epapernotes.ink.Item
import com.fzizzle.epapernotes.tools.PenButton
import com.fzizzle.epapernotes.tools.SelectionBox
import kotlin.math.max
import kotlin.math.min

/** Where the page on show is: PDF space to display points to screen pixels, its size, and the view's. */
class PageFrame(val pdfToDisplay: Affine, val displayToScreen: Affine, val size: SizePt, val viewWidth: Int, val viewHeight: Int) {
    val pdfToScreen: Affine get() = pdfToDisplay.then(displayToScreen)
}

/**
 * What the pen does while fast-ink is paused (plan decisions 6 and 8): the selection box with
 * its grips and Copy/Delete bar, the snip rectangle, and the tap that places a paste. It draws
 * them on the page view and works out what a pen point hits.
 *
 * It never changes the document. It tells [listener] what happened, and the writing screen
 * turns that into changes, then hands back the items to show with [select]. UI thread only.
 */
class SelectionLayer(private val handlePx: Float, private val listener: Listener, private val redraw: () -> Unit) {

    interface Listener {
        /** A drag or resize finished. [pdfTransform] is in the page's PDF space. */
        fun moved(pdfTransform: Affine)
        fun copy()
        /** A copy of the selection, beside it, which becomes the selection. */
        fun duplicate()
        fun delete()

        /**
         * The pen came down outside the selection: let go of it. If it goes on to write, that
         * stroke comes at its lift ([traced]); a tap brings nothing more.
         */
        fun cleared()

        /** A snip rectangle, in display points of the page (top-left origin), at least [MIN_SNIP_PT] a side. */
        fun snipped(displayBox: Box)

        /** A tap while a paste is armed, in display points of the page. */
        fun pasteAt(at: Pt)

        /**
         * A stroke traced here because fast-ink is off: one with a side button held, or one
         * written with no selection, snip or paste (the one that lets go of a selection, or one
         * just after it, before fast-ink is back). `[x, y, rawPressure]` in screen pixels, as Onyx reports them.
         */
        fun traced(button: PenButton, points: List<FloatArray>)
    }

    /** True while the snip tool is chosen. */
    var snipping = false

    /** True while Paste waits for its tap. */
    var pasteArmed = false

    private var items: List<Item> = emptyList()
    private var bounds: Box? = null // PDF space

    // A finished move is shown grey where it went until the page is drawn again with it there.
    private var previewUntilRedrawn = false

    // The grey preview's line for each of [items], in PDF space, made once when the selection
    // is set ([select]). A drag redraws on every pen move, and building every line again from
    // its points each time made a big selection drag in jerks; now each line is only shifted
    // to where the drag has it ([drawPreviews]). Being in PDF space, they stay right through
    // zooming and moving the page. Null for an item of a single point: see [previewPath].
    private var previewPaths: List<Path?> = emptyList()
    private val previewMatrix = Matrix()
    private val previewOnScreen = Path()

    private sealed interface Gesture
    private class Drag(val grip: SelectionBox.Grip, val box: SelectionBox, val frame: PageFrame, val start: Pt) : Gesture {
        var transform = Affine.IDENTITY // screen pixels
    }
    private class Snip(val start: Pt) : Gesture {
        var end = start
    }
    private class Paste(val at: Pt) : Gesture
    private class Trace(val pen: PenTrace) : Gesture {
        // The grey line through the points, kept between draws: each draw adds only the points
        // that came since the last one, rather than building the whole line again from its start.
        private val line = Path()
        private var inLine = 0

        fun line(): Path {
            while (inLine < pen.points.size) {
                val p = pen.points[inLine]
                if (inLine == 0) line.moveTo(p[0], p[1]) else line.lineTo(p[0], p[1])
                inLine++
            }
            return line
        }

        /** The event's points, batched ones first. */
        fun add(event: MotionEvent) {
            for (i in 0 until event.historySize) pen.add(event.getHistoricalX(i), event.getHistoricalY(i), event.getHistoricalPressure(i))
            pen.addLatest(event.x, event.y, event.pressure)
        }
    }
    private object Swallow : Gesture

    private var gesture: Gesture? = null

    /** A button-2 press reported only as hover, while fast-ink is paused for a tool. */
    private var hoverTrail: Path? = null

    fun hoverEraseTo(x: Float, y: Float) {
        val path = hoverTrail
        if (path == null) hoverTrail = Path().apply { moveTo(x, y) } else path.lineTo(x, y)
        redraw()
    }

    fun clearHoverTrail() {
        if (hoverTrail == null) return
        hoverTrail = null
        redraw()
    }

    val hasSelection: Boolean get() = items.isNotEmpty()

    /** Shows a selection of [items] (PDF space). [justMoved]: the page doesn't show them there yet. */
    fun select(items: List<Item>, justMoved: Boolean = false) {
        this.items = items
        previewPaths = items.map { previewPath(it) }
        bounds = union(items)
        previewUntilRedrawn = justMoved && items.isNotEmpty()
        redraw()
    }

    fun clearSelection() {
        items = emptyList()
        previewPaths = emptyList()
        bounds = null
        previewUntilRedrawn = false
        if (gesture is Drag) gesture = Swallow
        redraw()
    }

    /** The page was drawn again from the PDF, so a finished move no longer needs its preview. */
    fun pageRedrawn() {
        if (!previewUntilRedrawn) return
        previewUntilRedrawn = false
        redraw()
    }

    /**
     * A pen event while fast-ink is paused. [button] is the one held at touch-down. Events from a
     * stroke that started before this layer took over (no down seen) are ignored.
     */
    fun onPen(event: MotionEvent, button: PenButton, frame: PageFrame): Boolean {
        val here = Pt(event.x, event.y)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gesture = startGesture(here, event.pressure, button, frame)
                redraw()
            }
            MotionEvent.ACTION_MOVE -> when (val g = gesture) {
                is Drag -> {
                    g.transform = g.box.drag(g.grip, here.x - g.start.x, here.y - g.start.y)
                    redraw()
                }
                is Snip -> {
                    g.end = here
                    redraw()
                }
                is Trace -> {
                    g.add(event)
                    if (g.pen.isStroke) redraw() // a tap letting go of the selection shows no trace
                }
                else -> Unit
            }
            MotionEvent.ACTION_UP -> {
                // The lift is where the stroke ends: it keeps that point, as Onyx's strokes do.
                (gesture as? Trace)?.add(event)
                finish(gesture, here, frame)
            }
            MotionEvent.ACTION_CANCEL -> {
                gesture = null
                redraw()
            }
        }
        return true
    }

    /** A finger tap: only the Copy and Delete bar answers fingers. */
    fun onFingerTap(x: Float, y: Float, frame: PageFrame): Boolean {
        if (!hasSelection || gesture != null) return false
        return pressBar(x, y, frame)
    }

    private fun startGesture(at: Pt, pressure: Float, button: PenButton, frame: PageFrame): Gesture {
        // A side button always does its own thing: button 2 erases, button 1 lassos afresh.
        if (button != PenButton.NONE) {
            if (hasSelection) listener.cleared()
            return trace(button, at, pressure)
        }
        if (pasteArmed) return Paste(at)
        if (snipping) return Snip(at)
        // Nothing to work on: the selection was let go and fast-ink is about to come back.
        // This is writing, so it's traced and recorded like any stroke, never thrown away.
        val b = bounds ?: return trace(PenButton.NONE, at, pressure)
        if (pressBar(at.x, at.y, frame)) return Swallow
        val box = SelectionBox(screenBox(b, frame.pdfToScreen))
        val grip = box.gripAt(at.x, at.y, handlePx)
        if (grip == SelectionBox.Grip.NONE) {
            // A tap here only lets go of the selection: it draws no dot. A longer stroke is
            // the chosen tool's, from this first point (PenTrace tells which it is).
            listener.cleared()
            return trace(PenButton.NONE, at, pressure, letsGo = true)
        }
        return Drag(grip, box, frame, at)
    }

    private fun trace(button: PenButton, at: Pt, pressure: Float, letsGo: Boolean = false) =
        Trace(PenTrace(button, letsGo).also { it.add(at.x, at.y, pressure) })

    private fun finish(g: Gesture?, at: Pt, frame: PageFrame) {
        gesture = null
        when (g) {
            is Drag -> if (g.transform != Affine.IDENTITY) {
                // Screen pixels, with the view as it was when the drag started, into PDF space.
                val toScreen = g.frame.pdfToScreen
                listener.moved(toScreen.then(g.transform).then(toScreen.inverse()))
            }
            is Snip -> {
                val toDisplay = frame.displayToScreen.inverse()
                val a = toDisplay.map(g.start)
                val b = toDisplay.map(at)
                val box = Box(
                    min(a.x, b.x).coerceIn(0f, frame.size.w), min(a.y, b.y).coerceIn(0f, frame.size.h),
                    max(a.x, b.x).coerceIn(0f, frame.size.w), max(a.y, b.y).coerceIn(0f, frame.size.h),
                )
                if (box.x1 - box.x0 >= MIN_SNIP_PT && box.y1 - box.y0 >= MIN_SNIP_PT) listener.snipped(box)
            }
            is Paste -> listener.pasteAt(frame.displayToScreen.inverse().map(g.at))
            is Trace -> if (g.pen.isStroke) listener.traced(g.pen.button, g.pen.points.toList())
            Swallow, null -> Unit
        }
        redraw()
    }

    /** Copy, Duplicate or Delete, if [x],[y] is on one of them. */
    private fun pressBar(x: Float, y: Float, frame: PageFrame): Boolean {
        val b = bounds ?: return false
        val (copy, duplicate, delete) = barRects(screenBox(b, frame.pdfToScreen), frame)
        when {
            copy.contains(x, y) -> listener.copy()
            duplicate.contains(x, y) -> listener.duplicate()
            delete.contains(x, y) -> listener.delete()
            else -> return false
        }
        return true
    }

    /**
     * The bar's three buttons, Copy, Duplicate, Delete: above the box, or below it if there's no room above. Kept a grip's
     * width clear of the box so a corner drag never lands on them. Always inside the view, even
     * if that means on top of the box (a selection as tall as the page).
     */
    private fun barRects(box: Box, frame: PageFrame): List<RectF> {
        val h = handlePx * 1.8f
        val gap = handlePx
        // Each as wide as its word needs: "Duplicate" is the long one.
        val widths = listOf(2.6f, 3.6f, 2.6f).map { it * h }
        val whole = widths.sum() + gap
        val wanted = if (box.y0 - gap - h >= 0f) box.y0 - gap - h else box.y1 + gap
        val top = wanted.coerceIn(0f, max(0f, frame.viewHeight - h))
        var left = box.x0.coerceIn(0f, max(0f, frame.viewWidth - whole))
        return widths.map { w -> RectF(left, top, left + w, top + h).also { left += w + gap / 2 } }
    }

    fun draw(canvas: Canvas, frame: PageFrame) {
        hoverTrail?.let { canvas.drawPath(it, grey) }
        val toScreen = frame.pdfToScreen
        val drag = gesture as? Drag
        bounds?.let { b ->
            val t = drag?.transform ?: Affine.IDENTITY
            val box = screenBox(b, toScreen.then(t))
            if (drag != null || previewUntilRedrawn) drawPreviews(canvas, toScreen.then(t))
            canvas.drawRect(box.x0, box.y0, box.x1, box.y1, dashed)
            val s = handlePx / 2
            for (x in floatArrayOf(box.x0, box.x1)) for (y in floatArrayOf(box.y0, box.y1)) canvas.drawRect(x - s, y - s, x + s, y + s, filled)
            if (drag == null) drawBar(canvas, box, frame)
        }
        when (val g = gesture) {
            is Snip -> canvas.drawRect(min(g.start.x, g.end.x), min(g.start.y, g.end.y), max(g.start.x, g.end.x), max(g.start.y, g.end.y), dashed)
            is Trace -> if (g.pen.isStroke && g.pen.points.size > 1) canvas.drawPath(g.line(), grey)
            else -> Unit
        }
    }

    private fun drawBar(canvas: Canvas, box: Box, frame: PageFrame) {
        val rects = barRects(box, frame)
        label.textSize = rects[0].height() * 0.45f
        for ((r, text) in rects.zip(listOf("Copy", "Duplicate", "Delete"))) {
            canvas.drawRect(r, white)
            canvas.drawRect(r, outline)
            canvas.drawText(text, r.centerX(), r.centerY() - (label.ascent() + label.descent()) / 2, label)
        }
    }

    /**
     * An item's preview line in PDF space: a stroke's points joined up, a picture's outline.
     * Null for a stroke of one point. Its dot is a line one screen pixel long whatever the
     * zoom, which can't be made ahead in PDF space, so [drawPreview] still draws it each time.
     */
    private fun previewPath(item: Item): Path? {
        val pts = when (item) {
            is InkItem -> item.stroke.points.map { Pt(it.x, it.y) }
            is ImageItem -> with(item.box) { listOf(Pt(x0, y0), Pt(x1, y0), Pt(x1, y1), Pt(x0, y1), Pt(x0, y0)) }
        }
        if (pts.size < 2) return null
        val path = Path()
        path.moveTo(pts[0].x, pts[0].y)
        for (i in 1 until pts.size) path.lineTo(pts[i].x, pts[i].y)
        return path
    }

    /**
     * The whole selection in grey, where [pdfToScreen] puts it. Each ready-made line is moved
     * to the screen in one step and drawn there with the same 2-pixel grey as before. (Drawing
     * the PDF-space lines under a canvas transform instead would also scale the line's width.)
     */
    private fun drawPreviews(canvas: Canvas, pdfToScreen: Affine) {
        // Android's Matrix lists its numbers row by row: x' = a·x + c·y + e, y' = b·x + d·y + f.
        with(pdfToScreen) { previewMatrix.setValues(floatArrayOf(a, c, e, b, d, f, 0f, 0f, 1f)) }
        for (i in items.indices) {
            val path = previewPaths.getOrNull(i)
            if (path == null) {
                drawPreview(canvas, items[i], pdfToScreen)
                continue
            }
            path.transform(previewMatrix, previewOnScreen)
            canvas.drawPath(previewOnScreen, grey)
        }
    }

    /** The preview of a stroke of one point, the only item without a ready-made line ([previewPath]): its dot. */
    private fun drawPreview(canvas: Canvas, item: Item, pdfToScreen: Affine) {
        val dot = (item as? InkItem)?.stroke?.points?.first() ?: return
        val at = pdfToScreen.map(Pt(dot.x, dot.y))
        canvas.drawLine(at.x, at.y, at.x + 1f, at.y, grey)
    }

    private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.BLACK
        strokeWidth = 2f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val filled = Paint().apply { color = Color.BLACK }
    private val white = Paint().apply { color = Color.WHITE }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.BLACK
        strokeWidth = 2f
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
    }
    private val grey = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.GRAY
        strokeWidth = 2f
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    companion object {
        /** A snip smaller than this on a side (display points) is a slip, not a snip. */
        const val MIN_SNIP_PT = 10f

        private fun union(items: List<Item>): Box? {
            if (items.isEmpty()) return null
            return Box(items.minOf { it.box.x0 }, items.minOf { it.box.y0 }, items.maxOf { it.box.x1 }, items.maxOf { it.box.y1 })
        }

        /** A PDF box on screen: the corners can swap under rotation, so take the extremes. */
        private fun screenBox(b: Box, pdfToScreen: Affine): Box {
            val c = listOf(Pt(b.x0, b.y0), Pt(b.x1, b.y0), Pt(b.x0, b.y1), Pt(b.x1, b.y1)).map { pdfToScreen.map(it) }
            return Box(c.minOf { it.x }, c.minOf { it.y }, c.maxOf { it.x }, c.maxOf { it.y })
        }
    }
}
