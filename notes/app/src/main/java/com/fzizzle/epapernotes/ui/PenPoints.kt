package com.fzizzle.epapernotes.ui

import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.geometry.Pt
import com.fzizzle.epapernotes.ink.Stroke
import com.fzizzle.epapernotes.ink.StrokeKind
import com.fzizzle.epapernotes.ink.StrokePoint
import com.fzizzle.epapernotes.ink.StrokeStyle

/** Turns the pen points Onyx reports (screen pixels, raw pressure) into a stroke on one page. */
object PenPoints {
    /** The pen's full-pressure reading. The probe logged values up to this (EMR pens report 0..4095). */
    const val MAX_PRESSURE = 4095f

    /**
     * [screen] points are `[x, y, rawPressure]` in the page view's pixels, and [toPdf] takes them
     * to the PDF space of the page the pen landed on: a stroke belongs to the page where it
     * started. [pxPerPt] is the zoom it was written at: pen ink written on a page shown small
     * keeps the live line's width ([StrokeStyle.writtenMinWidth]). Returns null for no points.
     */
    fun toStroke(kind: StrokeKind, pxPerPt: Float, screen: List<FloatArray>, toPdf: Affine,
                 widthScale: Float = 1f, colour: Int? = null): Stroke? {
        if (screen.isEmpty()) return null
        val points = screen.map { p ->
            val pdf = toPdf.map(Pt(p[0], p[1]))
            StrokePoint(pdf.x, pdf.y, (p[2] / MAX_PRESSURE).coerceIn(0f, 1f))
        }
        return Stroke(kind, points, widthScale, colour = colour, minWidth = StrokeStyle.of(kind).writtenMinWidth(pxPerPt))
    }
}
