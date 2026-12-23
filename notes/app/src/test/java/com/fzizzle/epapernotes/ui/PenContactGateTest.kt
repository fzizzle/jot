package com.fzizzle.epapernotes.ui

import android.view.MotionEvent.ACTION_CANCEL
import android.view.MotionEvent.ACTION_DOWN
import android.view.MotionEvent.ACTION_MOVE
import android.view.MotionEvent.ACTION_UP
import com.fzizzle.epapernotes.ui.PenContactGate.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PenContactGateTest {
    private var nibDown = false
    private val gate = PenContactGate { nibDown }

    @Test fun delayedTouchFromDuringTheStrokeIsDroppedButATapAtLiftWorks() {
        val delayed = PenContactGate({ 25L }) { false }
        assertEquals(Step.DROP, delayed.touch(ACTION_DOWN, 20L))
        assertEquals(Step.DROP, delayed.touch(ACTION_UP, 26L))
        assertEquals(Step.PASS, delayed.touch(ACTION_DOWN, 25L))
        assertEquals(Step.PASS, delayed.touch(ACTION_UP, 30L))
        assertTrue(delayed.mayFire())
    }

    @Test fun restingFingerWithNoMoveEventsDuringAStrokeCannotUndoIt() {
        var lift = 10L
        val held = PenContactGate({ lift }) { false }
        assertEquals(Step.PASS, held.touch(ACTION_DOWN, 12L))
        lift = 20L
        assertFalse(held.mayFire())
        assertEquals(Step.CANCEL, held.touch(ACTION_UP, 24L))
    }

    @Test fun aTapWithTheNibUpGoesThrough() {
        assertEquals(Step.PASS, gate.touch(ACTION_DOWN))
        assertEquals(Step.PASS, gate.touch(ACTION_MOVE))
        assertEquals(Step.PASS, gate.touch(ACTION_UP))
        assertTrue(gate.mayFire())
    }

    @Test fun aTouchBegunUnderTheNibIsDroppedEvenWhenItEndsAfterTheLift() {
        nibDown = true
        assertEquals(Step.DROP, gate.touch(ACTION_DOWN))
        nibDown = false
        assertEquals(Step.DROP, gate.touch(ACTION_MOVE))
        assertEquals(Step.DROP, gate.touch(ACTION_UP))
    }

    @Test fun theFirstTapAfterTheLiftGoesThroughAtOnce() {
        nibDown = true
        gate.touch(ACTION_DOWN)
        nibDown = false
        gate.touch(ACTION_UP)
        assertEquals(Step.PASS, gate.touch(ACTION_DOWN))
        assertEquals(Step.PASS, gate.touch(ACTION_UP))
    }

    /** A palm still resting on one button mustn't hold up a tap on another. */
    @Test fun aDroppedTouchOnOneButtonLeavesTheOthersAlone() {
        val other = PenContactGate { nibDown }
        nibDown = true
        gate.touch(ACTION_DOWN)
        nibDown = false
        assertEquals(Step.PASS, other.touch(ACTION_DOWN))
        assertEquals(Step.PASS, other.touch(ACTION_UP))
        assertEquals(Step.DROP, gate.touch(ACTION_UP))
    }

    @Test fun theNibLandingDuringATouchCancelsItForGood() {
        gate.touch(ACTION_DOWN)
        nibDown = true
        assertEquals(Step.CANCEL, gate.touch(ACTION_MOVE))
        assertEquals(Step.DROP, gate.touch(ACTION_MOVE))
        nibDown = false
        assertEquals(Step.DROP, gate.touch(ACTION_UP))
    }

    @Test fun aLiftOfTheFingerUnderTheNibIsNoTap() {
        gate.touch(ACTION_DOWN)
        nibDown = true
        assertEquals(Step.CANCEL, gate.touch(ACTION_UP))
    }

    /** Android fires a hold from a timer, with no touch event to stop it by. */
    @Test fun aHoldComingDueUnderTheNibDoesNotFire() {
        gate.touch(ACTION_DOWN)
        nibDown = true
        assertFalse(gate.mayFire())
    }

    /** Android queues the click at the lift, so the nib can land before it runs. */
    @Test fun aClickStillQueuedWhenTheNibLandsDoesNotFire() {
        gate.touch(ACTION_DOWN)
        gate.touch(ACTION_UP)
        nibDown = true
        assertFalse(gate.mayFire())
    }

    /** An accessibility service or a keyboard clicks without touching. */
    @Test fun aClickWithoutATouchIsLeftAlone() {
        nibDown = true
        assertTrue(gate.mayFire())
        nibDown = false
        gate.touch(ACTION_DOWN)
        gate.touch(ACTION_UP)
        gate.settled(gate.press)
        nibDown = true
        assertTrue(gate.mayFire())
    }

    @Test fun anEarlierTapFinishingCannotUnblockANewerHold() {
        gate.touch(ACTION_DOWN)
        gate.touch(ACTION_UP)
        val first = gate.press
        gate.touch(ACTION_DOWN)
        gate.settled(first)
        nibDown = true
        assertFalse(gate.mayFire())
    }

    @Test fun aTouchTheSystemCancelledLeavesNothingBehind() {
        nibDown = true
        gate.touch(ACTION_DOWN)
        gate.touch(ACTION_CANCEL)
        nibDown = false
        assertEquals(Step.PASS, gate.touch(ACTION_DOWN))
    }
}
