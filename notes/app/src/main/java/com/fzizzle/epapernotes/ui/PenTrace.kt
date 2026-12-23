package com.fzizzle.epapernotes.ui

import com.fzizzle.epapernotes.tools.PenButton
import com.fzizzle.epapernotes.tools.TapSelect
import kotlin.math.max
import kotlin.math.min

/**
 * The points of a pen stroke the screen follows itself, fast-ink being off ([SelectionLayer]):
 * `[x, y, rawPressure]` in screen pixels, as Onyx reports them.
 *
 * [letsGo]: the stroke came down outside a selection and let go of it. If the pen then lifts
 * within a tap's span, letting go was all it meant, and it must leave no dot. Once it has gone
 * further it's a stroke like any other, from its first point. The span is the lasso's own for
 * telling a tap from a loop ([TapSelect.TAP_SPAN_PX]).
 *
 * Plain numbers, so it's tested on the laptop. UI thread only.
 */
class PenTrace(val button: PenButton, private val letsGo: Boolean = false) {
    private val traced = mutableListOf<FloatArray>()
    val points: List<FloatArray> get() = traced

    // How far the points spread, kept as they come: a pen resting outside a selection adds
    // hundreds, and going through them all again at each one would add up.
    private var x0 = Float.POSITIVE_INFINITY
    private var y0 = Float.POSITIVE_INFINITY
    private var x1 = Float.NEGATIVE_INFINITY
    private var y1 = Float.NEGATIVE_INFINITY

    /** Whether the chosen tool gets this. False only for a [letsGo] stroke still no bigger than a tap. */
    val isStroke: Boolean
        get() = !letsGo || x1 - x0 >= TapSelect.TAP_SPAN_PX || y1 - y0 >= TapSelect.TAP_SPAN_PX

    /** A point with Android's [pressure] (0..1), kept as the raw reading Onyx reports, so both make the same stroke. */
    fun add(x: Float, y: Float, pressure: Float) = addRaw(x, y, pressure * PenPoints.MAX_PRESSURE)

    /** An event's own point, after its batched ones. A lift often reports no pressure: it keeps the last. */
    fun addLatest(x: Float, y: Float, pressure: Float) {
        val last = traced.lastOrNull()
        if (pressure > 0f || last == null) add(x, y, pressure) else addRaw(x, y, last[2])
    }

    private fun addRaw(x: Float, y: Float, rawPressure: Float) {
        traced += floatArrayOf(x, y, rawPressure)
        x0 = min(x0, x)
        y0 = min(y0, y)
        x1 = max(x1, x)
        y1 = max(y1, y)
    }
}
