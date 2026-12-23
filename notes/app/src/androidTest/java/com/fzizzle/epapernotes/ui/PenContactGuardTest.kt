package com.fzizzle.epapernotes.ui

import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PenContactGuardTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun anInterruptedPressCancelsAndTheNextTapWorksImmediately() {
        instrumentation.runOnMainSync {
            // Use Android's own press and click handling. Keep its posted clicks in order
            // without needing an attached window or a sleep between gestures.
            val queue = ArrayDeque<Runnable>()
            val button = object : View(instrumentation.targetContext) {
                override fun post(action: Runnable): Boolean {
                    queue.addLast(action)
                    return true
                }
            }
            button.layout(0, 0, 80, 80)
            var down = false
            var clicks = 0
            val guard = PenContactGuard { down }
            guard.listen(button) { clicks++ }
            fun touch(action: Int, at: Long) {
                val event = MotionEvent.obtain(at, at, action, 25f, 25f, 0)
                try {
                    assertTrue(button.dispatchTouchEvent(event))
                } finally {
                    event.recycle()
                }
            }
            fun drain() {
                while (queue.isNotEmpty()) queue.removeFirst().run()
            }

            touch(MotionEvent.ACTION_DOWN, 1)
            assertTrue(button.isPressed)
            down = true
            touch(MotionEvent.ACTION_MOVE, 2)
            assertFalse(button.isPressed)
            down = false
            guard.penLifted(3)
            touch(MotionEvent.ACTION_UP, 4)
            drain()
            assertEquals(0, clicks)

            touch(MotionEvent.ACTION_DOWN, 5)
            touch(MotionEvent.ACTION_UP, 6)
            down = true // the click is already in Android's queue
            drain()
            assertEquals(0, clicks)

            touch(MotionEvent.ACTION_DOWN, 7)
            down = false
            guard.penLifted(8)
            touch(MotionEvent.ACTION_UP, 9)
            touch(MotionEvent.ACTION_DOWN, 10)
            touch(MotionEvent.ACTION_UP, 11)
            drain()
            assertEquals(1, clicks)

            down = true
            assertTrue(button.performClick()) // a click without a touch, e.g. accessibility
            assertEquals(2, clicks)
        }
    }
}
