package com.fzizzle.epapernotes.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.ink.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageViewDrawStrokeTest {
    @Test fun aStrokeKeptWithoutRedrawIsPendingUntilTheViewDraws() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val view = PageView(instrumentation.targetContext)
            val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            try {
                view.layout(0, 0, 100, 100)
                view.setPages(listOf(SizePt(100f, 100f)), listOf(Affine.IDENTITY), startPage = 0)
                assertFalse(view.hasUndrawnStrokes)
                val stroke = Stroke(StrokeKind.PEN, listOf(StrokePoint(25f, 25f, 1f)))
                view.addStroke(0, stroke, redraw = false)
                assertTrue(view.hasUndrawnStrokes)
                view.draw(Canvas(bitmap))
                assertFalse(view.hasUndrawnStrokes)
            } finally {
                view.release()
                bitmap.recycle()
            }
        }
    }

    @Test fun resizedHighlighterBandIsTwiceAsTall() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val view = PageView(instrumentation.targetContext)
            val points = listOf(StrokePoint(10f, 30f, 1f), StrokePoint(90f, 30f, 1f))
            fun height(scale: Float): Int {
                val bitmap = Bitmap.createBitmap(100, 60, Bitmap.Config.ARGB_8888)
                view.drawStroke(Canvas(bitmap), Stroke(StrokeKind.HIGHLIGHTER, points, scale), Affine.IDENTITY, 1f)
                return (0 until bitmap.height).count { Color.alpha(bitmap.getPixel(50, it)) > 0 }
            }
            assertEquals(12, height(1f))
            assertEquals(24, height(2f))
        }
    }
}
