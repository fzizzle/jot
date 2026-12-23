package com.fzizzle.epapernotes.ui

import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.geometry.Pt
import com.fzizzle.epapernotes.ink.Box
import com.fzizzle.epapernotes.ink.InkItem
import com.fzizzle.epapernotes.ink.Stroke
import com.fzizzle.epapernotes.ink.StrokeKind
import com.fzizzle.epapernotes.ink.StrokePoint
import com.fzizzle.epapernotes.tools.PenButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What the pen does round a selection, on real MotionEvents. A page of 1000 by 1000 points, one pixel each. */
@RunWith(AndroidJUnit4::class)
class SelectionLayerTest {
    private val heard = mutableListOf<String>()
    private var trace: List<FloatArray> = emptyList()
    private val frame = PageFrame(Affine.IDENTITY, Affine.IDENTITY, SizePt(1000f, 1000f), 1000, 1000)

    private val layer: SelectionLayer = SelectionLayer(20f, object : SelectionLayer.Listener {
        override fun moved(pdfTransform: Affine) { heard += "moved" }
        override fun copy() { heard += "copy" }
        override fun duplicate() { heard += "duplicate" }
        override fun delete() { heard += "delete" }
        override fun cleared() { heard += "cleared"; letGo() }
        override fun snipped(displayBox: Box) { heard += "snipped" }
        override fun pasteAt(at: Pt) { heard += "paste" }
        override fun traced(button: PenButton, points: List<FloatArray>) { heard += "traced $button"; trace = points }
    }) {}

    private fun letGo() = layer.clearSelection()

    @Before fun selectAStroke() {
        val points = listOf(StrokePoint(400f, 400f, 0.5f), StrokePoint(600f, 500f, 0.5f))
        layer.select(listOf(InkItem("s", Stroke(StrokeKind.PEN, points))))
    }

    private fun event(action: Int, x: Float, y: Float, pressure: Float = 0.5f) = MotionEvent.obtain(0, 0, action, x, y, pressure, 1f, 0, 1f, 1f, 0, 0)

    private fun send(event: MotionEvent, button: PenButton = PenButton.NONE) {
        layer.onPen(event, button, frame)
        event.recycle()
    }

    private fun stroke(vararg at: Pair<Float, Float>, button: PenButton = PenButton.NONE) {
        send(event(MotionEvent.ACTION_DOWN, at.first().first, at.first().second), button)
        for ((x, y) in at.drop(1)) send(event(MotionEvent.ACTION_MOVE, x, y), button)
        send(event(MotionEvent.ACTION_UP, at.last().first, at.last().second, 0f), button)
    }

    @Test fun aTapOutsideOnlyLetsGo() {
        stroke(100f to 800f, 102f to 801f)
        assertEquals(listOf("cleared"), heard)
        assertFalse(layer.hasSelection)
    }

    @Test fun aStrokeOutsideLetsGoAndIsTracedWholeOnce() {
        send(event(MotionEvent.ACTION_DOWN, 100f, 800f, 0.25f))
        send(event(MotionEvent.ACTION_MOVE, 110f, 800f).apply { addBatch(10, 200f, 810f, 0.75f, 1f, 0) }) // one batched point
        send(event(MotionEvent.ACTION_UP, 210f, 810f, 0f))
        assertEquals(listOf("cleared", "traced NONE"), heard)
        assertEquals(listOf(100f, 110f, 200f, 210f), trace.map { it[0] })
        assertEquals(listOf(0.25f, 0.5f, 0.75f, 0.75f).map { it * PenPoints.MAX_PRESSURE }, trace.map { it[2] })
    }

    @Test fun aCancelledStrokeOutsideWritesNothing() {
        send(event(MotionEvent.ACTION_DOWN, 100f, 800f))
        send(event(MotionEvent.ACTION_MOVE, 200f, 800f))
        send(event(MotionEvent.ACTION_CANCEL, 200f, 800f))
        send(event(MotionEvent.ACTION_UP, 200f, 800f))
        assertEquals(listOf("cleared"), heard)
    }

    @Test fun aDotJustAfterLettingGoIsWritten() {
        stroke(100f to 800f)
        stroke(100f to 850f)
        assertEquals(listOf("cleared", "traced NONE"), heard)
    }

    @Test fun aSideButtonsTapIsStillItsTools() {
        stroke(100f to 800f, button = PenButton.LASSO_BUTTON)
        assertEquals(listOf("cleared", "traced LASSO_BUTTON"), heard)
    }

    @Test fun draggingTheBoxStillMovesIt() {
        stroke(500f to 450f, 560f to 480f)
        assertEquals(listOf("moved"), heard)
        assertTrue(layer.hasSelection)
    }

    /** Copy is the bar's first button, above the box. Sliding off it writes nothing. */
    @Test fun aSlideFromTheBarWritesNothing() {
        stroke(420f to 360f, 100f to 800f)
        assertEquals(listOf("copy"), heard)
        assertTrue(layer.hasSelection)
    }
}
