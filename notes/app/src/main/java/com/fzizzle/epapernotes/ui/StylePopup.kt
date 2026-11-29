package com.fzizzle.epapernotes.ui

import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import com.fzizzle.epapernotes.ink.StrokeKind
import com.fzizzle.epapernotes.ink.StrokePresets
import com.fzizzle.epapernotes.ink.StrokeSize

internal fun showStylePopup(
    activity: Activity, anchor: View, kind: StrokeKind, currentSize: StrokeSize, currentColour: Int?,
    onDismiss: () -> Unit, onPicked: (StrokeSize, Int?) -> Unit,
) {
    fun dp(value: Int) = LibraryLook.dp(activity, value)
    val side = dp(48)
    val padding = dp(6)
    val panel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(padding, padding, padding, padding)
        background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(dp(2), Color.BLACK)
            cornerRadius = dp(12).toFloat()
        }
    }
    val width = side * 4 + padding * 2
    val popup = PopupWindow(panel, width, side * 2 + padding * 2, true)
    popup.animationStyle = 0
    popup.isOutsideTouchable = true
    popup.setOnDismissListener(onDismiss)
    fun row() = LinearLayout(activity).apply { gravity = Gravity.CENTER }.also { panel.addView(it) }
    fun option(row: LinearLayout, label: String, rgb: Int, selected: Boolean, size: StrokeSize?, pick: () -> Unit) {
        val button = object : View(activity) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas: Canvas) {
                val middle = side / 2f
                if (selected) {
                    paint.color = Color.BLACK
                    canvas.drawCircle(middle, middle, side * .44f, paint)
                    paint.color = Color.WHITE
                    canvas.drawCircle(middle, middle, side * .39f, paint)
                }
                paint.color = 0xff000000.toInt() or rgb
                if (size == null) {
                    canvas.drawCircle(middle, middle, side * .3f, paint)
                } else {
                    paint.strokeWidth = dp(4) * size.scaleFor(kind)
                    paint.strokeCap = Paint.Cap.ROUND
                    canvas.drawLine(side * .22f, middle, side * .78f, middle, paint)
                }
            }
        }
        button.contentDescription = label
        button.isSelected = selected
        button.isFocusable = true
        button.setOnClickListener {
            pick()
            popup.dismiss()
        }
        row.addView(button, side, side)
    }
    val sizes = row()
    for (size in StrokeSize.entries) {
        option(sizes, size.label, currentColour ?: StrokePresets.defaultColour(kind), size == currentSize, size) {
            onPicked(size, currentColour)
        }
    }
    val colours = row()
    for (swatch in StrokePresets.coloursFor(kind)) {
        option(colours, swatch.name, swatch.rgb, swatch.stored == currentColour, null) {
            onPicked(currentSize, swatch.stored)
        }
    }
    val origin = IntArray(2).also { anchor.getLocationInWindow(it) }
    val left = (origin[0] + (anchor.width - width) / 2).coerceIn(0, (anchor.rootView.width - width).coerceAtLeast(0))
    popup.showAtLocation(anchor, Gravity.TOP or Gravity.LEFT, left, origin[1] + anchor.height)
}
