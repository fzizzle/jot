package com.fzizzle.epapernotes.ink

/**
 * How a kind of stroke looks: colour, see-through-ness and how width follows pressure.
 * Widths are in PDF points (1/72 inch).
 *
 * The pen follows pressure squared, as Onyx's fountain pen draws its live line (FountainWidthCheck,
 * 2026-11-10), so a stroke keeps its width when the app's copy replaces the live line. With a
 * straight line firm strokes came out up to 40% thinner once saved (owner, 2026-11-10). The
 * system draws its live line wider than the SDK's own curve, though: photos before and after a
 * tool tap showed the copy at 82-87% of the live width (2026-11-12, findings log), so the saved
 * pen is 1.2 x that curve while the live line stays as it was ([liveSpan]).
 *
 * That match holds at 2.5 px/pt only: the live line's thinnest is a fixed 2.4 px at any zoom
 * ([liveFloorPx]), while saved ink is all in points. Pen ink written on a page shown smaller
 * keeps its own width at no pressure ([writtenMinWidth]), or it went thin after every redraw
 * (owner, 2026-11-28, a slide turned upright at 1.23 px/pt).
 */
class StrokeStyle(
    val rgb: FloatArray,
    val opacity: Float,
    val minWidth: Float,
    val maxWidth: Float,
    private val squared: Boolean = false,
    /** The pressure range, in points, the live line is set from; the saved range by default. */
    private val liveSpan: Float = maxWidth - minWidth,
    /** The live line's width at no pressure, in screen pixels at any zoom; 0 when it has none. */
    private val liveFloorPx: Float = 0f,
) {

    /**
     * Width at a point: between [from] (no pressure; the style's [minWidth] unless the stroke has
     * its own) and that plus the style's range (full), straight-line or by pressure squared,
     * times [scale] (the stroke's `widthScale`).
     */
    fun widthAt(pressure: Float, scale: Float = 1f, from: Float? = null): Float {
        val p = pressure.coerceIn(0f, 1f)
        return ((from ?: minWidth) + (maxWidth - minWidth) * (if (squared) p * p else p)) * scale
    }

    /**
     * The no-pressure width, in points, for ink written at [pxPerPt], so it is as wide on screen
     * as the live line was ([liveFloorPx]). Null when the style's own [minWidth] is that wide
     * already: at 2.5 px/pt and above for the pen, and always for the highlighter.
     */
    fun writtenMinWidth(pxPerPt: Float): Float? {
        if (liveFloorPx <= 0f || pxPerPt <= 0f) return null
        val needed = liveFloorPx / pxPerPt
        return needed.takeIf { it > minWidth + 1e-4f }
    }

    /**
     * The width to give Onyx's fountain pen for the live line at [pxPerPt]. Its SDK draws a point
     * 2 + (W + 1) × pressure² pixels wide for a width W, so the line grows with pressure as the
     * saved ink does, at any zoom; on the panel it comes out about a fifth wider than that.
     */
    // Size changes the pressure range. Onyx keeps its two-pixel floor at every size.
    fun liveFountainWidth(pxPerPt: Float, widthScale: Float = 1f): Float = (liveSpan * widthScale * pxPerPt - 1f).coerceAtLeast(1f)

    companion object {
        /**
         * 1.2 x 0.8 to 3.2 pt, the SDK's curve for the live line below; measured, see above. The
         * live line's floor is 1.2 x the SDK's 2 px, which is the 0.96 pt here at 2.5 px/pt.
         */
        private val PEN = StrokeStyle(floatArrayOf(0f, 0f, 0f), opacity = 1f, minWidth = 0.96f, maxWidth = 3.84f, squared = true, liveSpan = 2.4f, liveFloorPx = 2.4f)

        // Wide and see-through, so the printed text underneath stays readable.
        private val HIGHLIGHTER = StrokeStyle(floatArrayOf(1f, 0.92f, 0.23f), opacity = 0.4f, minWidth = 12f, maxWidth = 12f)

        fun of(kind: StrokeKind): StrokeStyle = when (kind) {
            StrokeKind.PEN -> PEN
            StrokeKind.HIGHLIGHTER -> HIGHLIGHTER
        }
    }
}
