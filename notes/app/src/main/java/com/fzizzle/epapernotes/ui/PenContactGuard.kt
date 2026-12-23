package com.fzizzle.epapernotes.ui

import android.view.MotionEvent
import android.view.View

/**
 * Keeps a hand resting on the writing screen's bars from pressing their buttons while the nib is
 * on the page ([penDown]): a turn or an undo there cuts the stroke. There's no wait after the
 * lift, so changing tools stays quick.
 *
 * Each button has its own [PenContactGate], so a palm still lying on one doesn't hold up a tap on
 * another. Only touches are stopped: a click from an accessibility service or a keyboard goes
 * through as before.
 */
class PenContactGuard(private val penDown: () -> Boolean) {
    // The pen thread can finish a stroke before Android delivers a resting hand's touch.
    @Volatile private var lastLift = 0L

    fun penLifted(uptimeMs: Long) {
        lastLift = uptimeMs
    }

    /** Makes [view] run [onTap] when tapped and, if given, [onHold] when held. */
    fun listen(view: View, onHold: (() -> Unit)? = null, onTap: () -> Unit) {
        val gate = PenContactGate({ lastLift }, penDown)
        view.setOnClickListener { if (gate.mayFire()) onTap() }
        if (onHold != null) view.setOnLongClickListener {
            if (gate.mayFire()) onHold()
            true // so the lift isn't a tap as well
        }
        view.setOnTouchListener { v, event ->
            when (gate.touch(event.actionMasked, event.eventTime)) {
                PenContactGate.Step.PASS -> v.onTouchEvent(event)
                PenContactGate.Step.CANCEL -> MotionEvent.obtain(event).run {
                    action = MotionEvent.ACTION_CANCEL
                    v.onTouchEvent(this)
                    recycle()
                }
                PenContactGate.Step.DROP -> Unit
            }
            // Behind the queued click. Another press can start before this one settles.
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                val press = gate.press
                v.post { gate.settled(press) }
            }
            true
        }
    }
}

/**
 * Which touches on one button count, given whether the nib is on the page ([penDown]). One that
 * begins under the nib never does, even if it ends after the lift; nor does one the nib lands
 * during. Apart from the views, so it's tested on the laptop. UI thread.
 */
class PenContactGate(private val lastLift: () -> Long = { 0L }, private val penDown: () -> Boolean) {

    /** What to do with a touch event: hand it to the button, keep it from it, or call off the press it has begun. */
    enum class Step { PASS, DROP, CANCEL }

    /** The touch under way met the nib: nothing more of it counts. */
    private var blocked = false

    /** A touch is under way, or its click is still queued. */
    private var touching = false

    private var beganAt = 0L
    var press = 0
        private set

    fun touch(action: Int, eventTime: Long = 0L): Step {
        val begins = action == MotionEvent.ACTION_DOWN
        if (begins) {
            press++
            blocked = false
            // A second finger can land on a different button after the lift. Android's
            // downTime belongs to the first finger, eventTime to this one.
            beganAt = eventTime
        }
        if (blocked) return Step.DROP
        if (metPen()) {
            blocked = true
            return if (begins) Step.DROP else Step.CANCEL
        }
        touching = true
        return Step.PASS
    }

    /**
     * Whether a click or a hold may act now. Android runs both from its queue, after the last
     * touch event, so the nib may have landed since. One without a touch always may.
     */
    fun mayFire(): Boolean = !(touching && metPen())

    private fun metPen() = penDown() || beganAt < lastLift()

    /** The touch is over and its click, if any, has run. */
    fun settled(finished: Int) {
        if (finished == press) touching = false
    }
}
