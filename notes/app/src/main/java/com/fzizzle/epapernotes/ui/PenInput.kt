package com.fzizzle.epapernotes.ui

import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import com.fzizzle.epapernotes.ink.StrokeKind
import com.fzizzle.epapernotes.ink.StrokeStyle
import com.fzizzle.epapernotes.tools.LiveStroke
import com.fzizzle.epapernotes.tools.LiveLine
import com.onyx.android.sdk.api.device.epd.EpdController
import com.onyx.android.sdk.api.device.epd.UpdateMode
import com.onyx.android.sdk.data.note.TouchPoint
import com.onyx.android.sdk.pen.RawInputCallback
import com.onyx.android.sdk.pen.TouchHelper
import com.onyx.android.sdk.pen.data.TouchPointList

/**
 * The pen, through Boox's fast-ink mode: Onyx draws the ink straight onto the e-ink panel as
 * the pen moves, which is what makes it feel immediate (spec §5). When the pen lifts, the
 * whole stroke comes back through [onStroke] as `[x, y, rawPressure]` points in [view] pixels.
 * The eraser end (button 2 held, probe results §1) comes back the same way through [onEraseTrail].
 *
 * This is the only place in the app that uses Onyx's SDK.
 *
 * While fast-ink is on, the screen ignores normal drawing. So it's paused while fingers
 * move the page, and while a page is redrawn with saved ink.
 */
class PenInput(
    private val view: View,
    private val onPenDown: () -> Unit,
    private val onStroke: (List<FloatArray>) -> Unit,
    private val onEraseTrail: (List<FloatArray>) -> Unit,
    /** The pen lifted, after drawing or erasing. [isWriting] is already false. */
    private val onPenUp: () -> Unit = {},
) {

    private var helper: TouchHelper? = null

    /**
     * True while Onyx follows the pen on the screen. Nothing should pause fast-ink then: it
     * would cut the stroke short. If something does, the stroke is over ([pause]).
     */
    @Volatile var isWriting = false
        private set
    private var line = LiveStroke(LiveLine.PEN, Color.BLACK, 1f)
    private var pxPerPt = 1f

    private val handover = StrokeHandover()

    /**
     * True from a pen-down until its points have been handed over through [onStroke] or
     * [onEraseTrail], and those have returned (the stroke is recorded, the erase sent). Onyx
     * reports the lift ([isWriting] goes false) before it hands the points over, so in between
     * the pen is up but the stroke isn't with the app yet. A reload must wait for it: see
     * [StrokeHandover]. UI thread.
     */
    val strokeComing: Boolean get() = handover.coming(SystemClock.uptimeMillis())

    /**
     * True while Onyx draws the pen's ink on the panel: fast-ink is on and not paused. A stroke
     * that lands then is drawn by Onyx, so the app must record it. It errs towards true: set
     * before Onyx starts drawing and cleared only after it has stopped.
     */
    @Volatile var drawsInk = false
        private set

    /** A hover eraser's trail is being drawn ([hoverEraseTo]). UI thread. */
    private var hoverTrail = false

    fun on(limit: Rect) {
        if (helper != null) return
        val h = TouchHelper.create(view, callback)
        h.setLimitRect(limit, emptyList()).openRawDrawing()
        // Button 1 must reach the app as a button, not be turned into erasing by Onyx
        // (probe results §5). Button 2 arrives as the eraser end, which plan 3 makes erase.
        h.enableSideBtnErase(false)
        helper = h
        applyLine()
        startDrawing(h)
    }

    /**
     * Onyx draws the pen from here on, and button 2's trail too. Switching raw drawing on or
     * off puts the eraser's drawing back to off inside the SDK (TouchHelper.resetPenDefaultRawDrawing),
     * so it's asked for again each time, and only after. The trail takes the live line's colour and
     * width: thin grey while button 2 is held. A Boox without the feature ignores the call.
     */
    private fun startDrawing(h: TouchHelper) {
        drawsInk = true
        h.setRawDrawingEnabled(true)
        h.setEraserRawDrawingEnabled(true, ERASER_TRAIL_STYLE)
    }

    fun off() {
        val h = helper ?: return
        endHoverErase()
        h.setRawDrawingEnabled(false)
        drawsInk = false
        isWriting = false // as in pause()
        handover.cut(SystemClock.uptimeMillis())
        h.closeRawDrawing()
        helper = null
    }

    fun pause() {
        val h = helper ?: return
        endHoverErase()
        h.setRawDrawingEnabled(false)
        drawsInk = false
        // Onyx may send no end callback for a stroke this cut short. Left true, the screen
        // would wait for a lift that never comes: no page would show, and no finger would work.
        isWriting = false
        handover.cut(SystemClock.uptimeMillis()) // nor would a reload wait for ever for its points
    }

    fun resume() {
        val h = helper ?: return
        startDrawing(h)
    }

    /**
     * Button 2 pressed while hovering ([HoverErase]): Onyx sees no touch then and draws nothing,
     * so its trail is drawn on the panel point by point, through the calls the SDK's own
     * EpdPenManager uses. Panel only, like all live ink: the page never gets it. [x], [y] are
     * [view] pixels. Returns false if nothing was drawn: fast-ink is paused, or Onyx has the pen. UI thread.
     */
    fun hoverEraseTo(x: Float, y: Float): Boolean {
        if (!drawsInk || isWriting) {
            endHoverErase()
            return false
        }
        if (hoverTrail) {
            EpdController.quadTo(view, x, y, UpdateMode.DU)
        } else {
            EpdController.moveTo(view, x, y, THIN_GREY_PX)
            hoverTrail = true
        }
        return true
    }

    /** The hover eraser lifted, or something else took over: the next trail starts afresh. UI thread. */
    fun endHoverErase() {
        if (!hoverTrail) return
        hoverTrail = false
        // The raw callback can win the race with Android's DOWN. A synthetic lift then
        // would end the real stroke Onyx has just started.
        if (!isWriting) EpdController.penUp()
    }

    /**
     * Puts [view]'s new look on the panel while fast-ink stays on. While fast-ink is on, Onyx
     * stops passing the app's drawing to the panel ("post", for the whole window), which froze
     * the strip; Onyx's handwriting repaint, used before, didn't reliably get it through.
     * Posting is let through for a moment, the strip draws, and posting stops again; the pen
     * keeps working throughout. Opening posting makes the panel refresh the whole screen once
     * (owner, 2026-11-10; an explicit GU update of the strip didn't change that). If fast-ink
     * was paused in between, the pause has let posting through already, and stopping it would
     * freeze the screen.
     */
    fun showAlone(view: View) {
        if (!drawsInk) return view.invalidate()
        EpdController.leaveScribbleMode(view)
        view.invalidate()
        view.postDelayed({ if (drawsInk) EpdController.enterScribbleMode(view) }, POST_OPEN_MS)
    }

    fun setLimit(limit: Rect) {
        helper?.setLimitRect(limit, emptyList())
    }

    /**
     * How Onyx draws while the pen moves. [pxPerPt]: screen pixels per PDF point where the pen
     * is writing, so the live ink matches the saved ink. Hover events call this often, so Onyx
     * is only told when something actually changed.
     */
    fun setLiveLine(line: LiveStroke, pxPerPt: Float) {
        if (line == this.line && pxPerPt == this.pxPerPt) return
        this.line = line
        this.pxPerPt = pxPerPt
        applyLine()
    }

    private fun applyLine() {
        val h = helper ?: return
        when (line.line) {
            LiveLine.PEN -> {
                h.setStrokeStyle(TouchHelper.STROKE_STYLE_FOUNTAIN) // the line follows pressure
                h.setStrokeColor(line.argb)
                h.setStrokeWidth(StrokeStyle.of(StrokeKind.PEN).liveFountainWidth(pxPerPt, line.widthScale)) // as wide as the saved ink
            }
            LiveLine.HIGHLIGHTER -> {
                h.setStrokeStyle(TouchHelper.STROKE_STYLE_MARKER)
                h.setStrokeColor(line.argb)
                h.setStrokeWidth(StrokeStyle.of(StrokeKind.HIGHLIGHTER).maxWidth * line.widthScale * pxPerPt)
            }
            // The eraser's and the lasso's trail: just where the pen went, at any zoom. Fountain,
            // as for the pen: Onyx's pencil (a textured line) refreshed the whole screen at
            // every switch to the eraser (owner, 2026-11-10). At 2 px pressure makes no difference.
            LiveLine.THIN_GREY -> {
                h.setStrokeStyle(TouchHelper.STROKE_STYLE_FOUNTAIN)
                h.setStrokeColor(Color.GRAY)
                h.setStrokeWidth(THIN_GREY_PX)
            }
        }
    }

    private val callback = object : RawInputCallback() {
        // Comes after onEndRawDrawing: the stroke is only with the app once this returns.
        override fun onRawDrawingTouchPointListReceived(list: TouchPointList?) {
            try {
                handover.receiving() // from here it's waited for until recorded, however long that takes
                val points = list?.points ?: return
                onStroke(points.map { floatArrayOf(it.x, it.y, it.pressure) })
            } finally {
                handover.handedOver()
            }
        }

        override fun onBeginRawDrawing(shortcut: Boolean, p: TouchPoint?) {
            handover.begun()
            isWriting = true
            onPenDown()
        }

        override fun onEndRawDrawing(shortcut: Boolean, p: TouchPoint?) {
            handover.lifted(SystemClock.uptimeMillis())
            isWriting = false
            onPenUp()
        }
        override fun onRawDrawingTouchPointMoveReceived(p: TouchPoint?) = Unit

        // Button 2 (the "eraser end", probe results §1): a pen-down like any other, so the
        // trail is placed with the view as it was when it started.
        override fun onBeginRawErasing(shortcut: Boolean, p: TouchPoint?) {
            handover.begun()
            isWriting = true
            onPenDown()
        }

        override fun onEndRawErasing(shortcut: Boolean, p: TouchPoint?) {
            handover.lifted(SystemClock.uptimeMillis())
            isWriting = false
            onPenUp()
        }
        override fun onRawErasingTouchPointMoveReceived(p: TouchPoint?) = Unit
        override fun onRawErasingTouchPointListReceived(list: TouchPointList?) {
            try {
                handover.receiving() // from here it's waited for until recorded, however long that takes
                val points = list?.points ?: return
                onEraseTrail(points.map { floatArrayOf(it.x, it.y, it.pressure) })
            } finally {
                handover.handedOver()
            }
        }
    }

    companion object {
        private const val THIN_GREY_PX = 2f

        /** The eraser style the SDK itself names when it resets the pen. */
        private const val ERASER_TRAIL_STYLE = TouchHelper.STROKE_STYLE_DASH

        /** How long posting stays open for [showAlone]: the strip's frame, drawn and composed, with room to spare. */
        private const val POST_OPEN_MS = 150L
    }
}
