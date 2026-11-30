package com.fzizzle.epapernotes.ink

enum class StrokeKind { PEN, HIGHLIGHTER }

/**
 * One sampled pen position.
 *
 * [x] and [y] are in PDF user space: points, y pointing up, in the page's own unrotated
 * coordinates (the same space as its MediaBox). Keeping strokes in this space is what makes
 * ink turn with the page for free: rotating a page only changes how it's displayed.
 * [pressure] runs from 0 (barely touching) to 1 (full pressure).
 */
data class StrokePoint(val x: Float, val y: Float, val pressure: Float)

/**
 * A single pen or highlighter stroke. Always has at least one point (a tap makes a dot).
 *
 * [widthScale] multiplies the style's width. Medium ink starts at 1; resizing a selection
 * multiplies it, so enlarged writing keeps its look instead of getting thin lines.
 *
 * [minWidth], when set, is the stroke's own width at no pressure, in points, in place of the
 * style's: pen ink written on a page shown small keeps the width the live line had
 * ([StrokeStyle.writtenMinWidth]). Null for everything else, and for all ink saved before it.
 */
data class Stroke(val kind: StrokeKind, val points: List<StrokePoint>, val widthScale: Float = 1f, val minWidth: Float? = null, val colour: Int? = null) {
    init {
        require(colour == null || colour in 0..0xFFFFFF)
        require(points.isNotEmpty()) { "a stroke needs at least one point" }
    }

    fun rgb(): FloatArray {
        val c = colour ?: return StrokeStyle.of(kind).rgb
        return floatArrayOf((c shr 16) / 255f, ((c shr 8) and 255) / 255f, (c and 255) / 255f)
    }

    fun argb(): Int = 0xff000000.toInt() or (colour ?: StrokePresets.defaultColour(kind))

    /** The stroke's width in points at [pressure]. */
    fun widthAt(pressure: Float): Float = StrokeStyle.of(kind).widthAt(pressure, widthScale, minWidth)
}
