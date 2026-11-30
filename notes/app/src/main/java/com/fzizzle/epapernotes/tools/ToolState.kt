package com.fzizzle.epapernotes.tools

import com.fzizzle.epapernotes.ink.StrokeKind
import com.fzizzle.epapernotes.ink.StrokePresets
import com.fzizzle.epapernotes.ink.StrokeSize

data class LiveStroke(val line: LiveLine, val argb: Int, val widthScale: Float)

enum class Tool { PEN, HIGHLIGHTER, ERASER, LASSO, SNIP }

/** Which side button is held when the pen touches down (spec §6.3). */
enum class PenButton { NONE, LASSO_BUTTON, ERASER_END }

/** What Onyx's live line looks like while the pen moves. */
enum class LiveLine { PEN, HIGHLIGHTER, THIN_GREY }

/** ERASER and LASSO show a thin grey trail. SNIP never draws with fast-ink (see [ToolState.fastInkOn]); PEN stands in. */
fun liveLine(tool: Tool): LiveLine = when (tool) {
    Tool.HIGHLIGHTER -> LiveLine.HIGHLIGHTER
    Tool.ERASER, Tool.LASSO -> LiveLine.THIN_GREY
    Tool.PEN, Tool.SNIP -> LiveLine.PEN
}

/** The tool rules in one place. UI thread only. */
class ToolState {
    var penSize = StrokeSize.MEDIUM
    var highlighterSize = StrokeSize.MEDIUM
    var penColour: Int? = null
    var highlighterColour: Int? = null

    fun sizeFor(kind: StrokeKind) = if (kind == StrokeKind.PEN) penSize else highlighterSize
    fun widthScaleFor(kind: StrokeKind) = sizeFor(kind).scaleFor(kind)
    fun colourFor(kind: StrokeKind) = if (kind == StrokeKind.PEN) penColour else highlighterColour

    fun liveStroke(tool: Tool): LiveStroke {
        val line = liveLine(tool)
        if (line == LiveLine.THIN_GREY) return LiveStroke(line, 0xff888888.toInt(), 1f)
        val kind = if (line == LiveLine.HIGHLIGHTER) StrokeKind.HIGHLIGHTER else StrokeKind.PEN
        val colour = colourFor(kind) ?: StrokePresets.defaultColour(kind)
        return LiveStroke(line, 0xff000000.toInt() or colour, widthScaleFor(kind))
    }

    private var beforeSnip = Tool.PEN

    var chosen: Tool = Tool.PEN
        set(value) {
            // Snip is a one-shot: remember where to go back to. Choosing it twice keeps the first.
            if (value == Tool.SNIP && field != Tool.SNIP) beforeSnip = field
            field = value
        }

    var hasSelection = false
    var pasteArmed = false
    var clipboard: Clipboard? = null

    /** A button counts only for the stroke it was held at touch-down; [chosen] is untouched. */
    fun strokeTool(button: PenButton): Tool = when (button) {
        PenButton.LASSO_BUTTON -> Tool.LASSO
        PenButton.ERASER_END -> Tool.ERASER
        PenButton.NONE -> chosen
    }

    /** Fast-ink would paint over the selection box, the paste ghost and the snip rectangle. */
    fun fastInkOn(): Boolean = !hasSelection && !pasteArmed && chosen != Tool.SNIP

    /** Back to the tool before the snip. Only while snipping: a late call mustn't undo a newer choice. */
    fun snipDone() {
        if (chosen == Tool.SNIP) chosen = beforeSnip
    }

    val showPaste: Boolean get() = clipboard != null
}
