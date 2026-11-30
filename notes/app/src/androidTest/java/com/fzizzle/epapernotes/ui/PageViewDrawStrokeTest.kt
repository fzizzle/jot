package com.fzizzle.epapernotes.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.ink.*
import org.junit.Assert.assertEquals
import org.junit.Test

class PageViewDrawStrokeTest {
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
