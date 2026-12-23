package com.fzizzle.epapernotes.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.fzizzle.epapernotes.ui.StripButton.Glyph

class FindBar(
    context: Context, side: Int, touches: PenContactGuard, onQueryTap: () -> Unit,
    onPrevious: () -> Unit, onNext: () -> Unit, onClose: () -> Unit,
) : LinearLayout(context) {
    private val query = TextView(context)
    private val count = TextView(context)
    private val previous = StripButton(context, Glyph.PREVIOUS, "Previous match")
    private val next = StripButton(context, Glyph.NEXT, "Next match")
    private val rule = Paint().apply { color = LibraryLook.RULE }

    init {
        setBackgroundColor(Color.WHITE)
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
        query.setTextColor(Color.BLACK)
        query.setPadding(side / 4, 0, side / 4, 0)
        query.isSingleLine = true
        query.ellipsize = TextUtils.TruncateAt.END
        query.gravity = Gravity.CENTER_VERTICAL
        touches.listen(query) { onQueryTap() }
        addView(query, LayoutParams(0, side, 1f))
        count.setTextColor(LibraryLook.GRAPHITE)
        count.fontFeatureSettings = "tnum"
        addView(count)
        val close = StripButton(context, Glyph.CLOSE, "Close find")
        for ((button, action) in listOf(previous to onPrevious, next to onNext, close to onClose)) {
            button.showsPress = false
            touches.listen(button) { action() }
            addView(button, LayoutParams(side, side))
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        canvas.drawRect(0f, height - 1f, width.toFloat(), height.toFloat(), rule)
    }

    fun show(query: String, status: String, canStep: Boolean) {
        if (this.query.text.toString() != query) this.query.text = query
        if (count.text.toString() != status) count.text = status
        previous.isEnabled = canStep
        next.isEnabled = canStep
        visibility = VISIBLE
    }

    fun hide() {
        visibility = GONE
    }
}
