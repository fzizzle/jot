package com.fzizzle.epapernotes.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import com.fzizzle.epapernotes.doc.AddItems
import com.fzizzle.epapernotes.doc.Change
import com.fzizzle.epapernotes.doc.CopyReason
import com.fzizzle.epapernotes.doc.DocumentFind
import com.fzizzle.epapernotes.doc.FindHit
import com.fzizzle.epapernotes.doc.FindSnapshot
import com.fzizzle.epapernotes.doc.DocumentSession
import com.fzizzle.epapernotes.doc.RemoveItems
import com.fzizzle.epapernotes.doc.ReplaceItems
import com.fzizzle.epapernotes.doc.SessionEvent
import com.fzizzle.epapernotes.doc.WorkerScheduler
import com.fzizzle.epapernotes.geometry.Affine
import com.fzizzle.epapernotes.geometry.Pt
import com.fzizzle.epapernotes.ink.Box
import com.fzizzle.epapernotes.ink.ImageItem
import com.fzizzle.epapernotes.ink.Item
import com.fzizzle.epapernotes.ink.ItemIds
import com.fzizzle.epapernotes.ink.StrokePresets
import com.fzizzle.epapernotes.ink.StrokeKind
import com.fzizzle.epapernotes.ink.transformed
import com.fzizzle.epapernotes.pdf.PdfFile
import com.fzizzle.epapernotes.tools.Clipboard
import com.fzizzle.epapernotes.tools.PenButton
import com.fzizzle.epapernotes.tools.TapSelect
import com.fzizzle.epapernotes.tools.Tool
import com.fzizzle.epapernotes.tools.duplicateOf
import com.fzizzle.epapernotes.tools.onPage
import com.fzizzle.epapernotes.tools.ToolState
import com.fzizzle.epapernotes.tools.placedOn
import com.fzizzle.epapernotes.ui.StripButton.Glyph
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The writing screen (spec §6.2): one page at a time fills the screen under one thin strip:
 * ← library at the left; in the middle an island with the tools, undo and redo, and Paste (only
 * once there's something to paste); at the right the ⋯ page menu and ‹ page indicator ›. The
 * status bar is hidden here, so the strip sits at the very top of the screen.
 */
class WritingActivity : Activity() {

    private lateinit var session: DocumentSession
    private lateinit var findBar: FindBar

    /** The strip's and the find bar's buttons ignore touches while the nib is on the page. */
    private val barTouches = PenContactGuard { nibDown }
    private var find: DocumentFind? = null
    private var findFirstShowPending = false
    private var findClosing = false
    private val findActionsOnResume = mutableListOf<() -> Unit>()
    private var lastFindQuery = ""
    private lateinit var pages: PageView
    private lateinit var indicator: TextView
    private val progressRule by lazy { ProgressRule(this) }

    /** The pages with writing on them, for [progressRule]'s ticks: read once after opening, then kept up as pages change. UI thread. */
    private val writtenPages = HashSet<Int>()
    private lateinit var lastPages: LastPageStore

    private val readingPrefs by lazy { ReadingPrefs(this) }

    /**
     * How much darker page pictures are drawn ([Contrast]). Set on the UI thread from
     * [readingPrefs], read on the worker as each picture is made.
     */
    @Volatile private var contrast = Contrast.NORMAL

    /** Dark text as black (PageLook), like [contrast]: set on the UI thread, read on the worker. */
    @Volatile private var darkTextAsBlack = true

    /** Trim margins: pages fitted to their printed area, not the whole sheet. From [readingPrefs]. UI thread. */
    private var trimMargins = false

    /** A page's box to fit (ContentBounds.trim), in display points, and the page's ink version it was measured at. */
    private class PrintedArea(val box: Box, val inkVersion: Int)

    /**
     * Each page's printed area once measured, kept for the session, and the pages being
     * measured now. Only the page on show and its neighbours are measured, as pages are
     * arrived at ([measureAround]), not the whole document at open. UI thread.
     */
    private val printedAreas = HashMap<Int, PrintedArea>()
    private val measuring = HashSet<Int>()

    /** Pages whose measure has come back, with a box or without: their pictures may be made ahead (PageView.mayReadyAhead). */
    private val measuredOnce = HashSet<Int>()

    /**
     * True from a page being arrived at until the pen or a finger gesture first touches it.
     * Only until then may its printed area, arriving, refit it: a page never moves under the
     * pen. UI thread.
     */
    private var shownPageUntouched = false

    /** The file being written into. It changes once, if the owner saves a damaged file's writing to a copy. */
    private lateinit var path: String
    /** A strip button's side in pixels: the Paste bubble is as tall. */
    private var stripSide = 0
    /** The open file's name, in the strip beside ←. */
    private lateinit var fileName: TextView
    /** Why writing isn't reaching a file right now, in full, or null: see [setNotSaving]. */
    private var notSaving: String? = null
    private var failedSaves = 0 // in a row
    private var writingStopped = false // SessionEvent.WritingStopped: it lasts until the file is closed
    private val pageCount get() = geometry.pageCount
    private lateinit var pen: PenInput
    private lateinit var toolButtons: Map<Tool, StripButton>
    private lateinit var undoButton: StripButton
    private lateinit var redoButton: StripButton
    private lateinit var pasteButton: StripButton
    private lateinit var menuButton: StripButton
    private lateinit var fitButton: StripButton
    private lateinit var stripView: View
    private lateinit var previousButton: StripButton
    private lateinit var nextButton: StripButton
    private val toolState = ToolState()
    private lateinit var layer: SelectionLayer

    /** The button the pen last showed while hovering or landing. UI thread. */
    private var hoverButton = PenButton.NONE

    /**
     * Each page's size and placement, as far as they've been read ([layOutPages]). A page it
     * doesn't know yet is never put on show, measured, drawn ahead or written on. UI thread.
     */
    private var geometry = PageGeometry.NONE
    /** For each page, PDF space to display points, inverted: how a pen point finds its place in the PDF. */
    private val displayToPdf get() = geometry.displayToPdf
    private val pdfToDisplay get() = geometry.pdfToDisplay
    private val pageSizes get() = geometry.sizes

    /**
     * True from a layout until the page on show has its picture: the rest of the document's
     * pages aren't read before that ([readRestOfPages]), so they don't hold it up. UI thread.
     */
    private var restWaiting = false
    private val restWaitOver = Runnable { readRestOfPages() }

    /** The page ‹ or › is to reach once the pages on the way are read ([turnNow]), or NO_PAGE. UI thread. */
    private var turnWaiting = NO_PAGE
    private val turnWhenIdle = Runnable { turnNow(waited = true) }

    /** Whether to offer to rotate the pages ([offerRotation]) once all of them are read. UI thread. */
    private var rotationOfferDue = false
    private val offerWhenIdle = Runnable { offerRotationWhenIdle() }

    private val handler = Handler(Looper.getMainLooper())

    private var jumpWaiting = NO_PAGE
    private val jumpNow: Runnable = object : Runnable {
        override fun run() {
            val page = jumpWaiting
            if (page == NO_PAGE || !resumed || !geometry.knows(page)) return
            handler.removeCallbacks(this)
            if (busy()) {
                handler.postDelayed(this, SHOW_PAUSE_MS)
                return
            }
            jumpWaiting = NO_PAGE
            pages.goTo(page)
            showWithoutFastInk()
        }
    }

    /** True once the pages are laid out. The pen stays off until then: a stroke would have nowhere to go. */
    private var documentShown = false

    /** True between onResume and onPause: the only time the pen may be switched on. UI thread. */
    private var resumed = false

    /**
     * Screen pixels to PDF space for the page on show, published by the UI thread whenever the
     * view changes, and copied by the pen thread when the pen touches down. Each stroke is
     * placed with the view as it was when it started, even if the owner zooms or turns the
     * page before Onyx hands the stroke over.
     *
     * It carries the session's page numbering the layout was read under ([laidOutNumbering]):
     * a stroke Onyx hands over after a page was added or removed carries its page's old number,
     * and the session moves it, or refuses an erase or a lasso, by this. Published together, so
     * a pen landing just as the pages are renumbered can't pair a new numbering with an old page.
     */
    @Volatile private var penMapping: PenMapping? = null
    @Volatile private var strokeMapping: PenMapping? = null

    /**
     * The session's page numbering (DocumentSession.pageNumbering) when the pages now laid out
     * were read, on the worker. It changes only with a new layout, in the same step as
     * [displayToPdf], so [publishPenMapping] always pairs the two. UI thread.
     */
    private var laidOutNumbering = 0

    /**
     * The same for the tool: what a stroke would be if the pen landed now, worked out by the
     * UI thread from [toolState], and the one the current stroke got. A button counts only if
     * it's held at touch-down (spec §6.3). Onyx's pen-down and Android's touch-down race by a
     * few ms (probe results §4), so both latch it; the touch-down carries the button for sure.
     */
    private data class PenChoice(val button: PenButton, val tool: Tool, val widthScale: Float, val colour: Int?)
    @Volatile private var penChoice = PenChoice(PenButton.NONE, Tool.PEN, 1f, null)
    @Volatile private var strokeChoice: PenChoice? = null
    private var screenStrokeChoice = penChoice

    /**
     * Pages with a change on its way that the page view can't show by itself, like an erase.
     * [SessionEvent.PageChanged] also follows every pen stroke, and redrawing then would pause
     * fast-ink after each one (plan 2, problem 1), so only these pages are redrawn. UI thread.
     */
    private val redrawWhenChanged = HashSet<Int>()

    /** An undo or redo changed this page, not the one on show: go there once it's changed (decision 10). UI thread. */
    private var goToWhenChanged = NO_PAGE

    /**
     * A show was skipped because the pen was down: say, an erased page arrived while the owner
     * was already writing again. It runs once the pen has rested for [SHOW_RETRY_IDLE_MS], so
     * erased strokes and grey trails don't stay on the panel. The next pen-down cancels the
     * wait, and the next lift starts it again.
     */
    @Volatile private var showPending = false
    private val retryShow = object : Runnable {
        override fun run() {
            if (!showPending || pen.isWriting) return
            showAfterErasing() // still in a run of erases, it looks again when the wait is up
        }
    }

    /** A run of erases is shown once, when the eraser rests. UI thread. */
    private val eraseSettle = EraseSettle()

    /** When the pen was last seen hovering or landing ([hoverButton] is from then). UI thread. */
    private var penSeenAt = 0L

    /** Button 2 is held with the pen near the screen right now: the owner is still erasing. */
    private fun eraserHeld() =
        hoverButton == PenButton.ERASER_END && SystemClock.uptimeMillis() - penSeenAt < PEN_GONE_MS

    /**
     * The selection, as the PDF has it now: always the items of the change that was journaled
     * (DocumentSession.record), whose ids can differ from the ones asked for. UI thread.
     */
    private var selected: List<Item> = emptyList()
    private var selectedPage = -1

    /**
     * A moved or pasted selection is previewed grey until a rendering asked for after its
     * change was recorded is on screen: one at this ink version or later. The worker handles
     * things in order, so any rendering asked for after `record` contains the change.
     */
    private var previewShownFrom = 0

    /** The page last on show: turning it lets go of the selection and an armed paste. */
    private var shownPage = -1
    /**
     * How many menus, pads and questions are open. A count, not a flag: the damaged-file question
     * can come from the session while a menu or the page pad is open, and the first of the two to
     * close must not turn fast-ink back on under the other.
     */
    private var windowsOpen = 0
    private val dialogOpen get() = windowsOpen > 0

    /**
     * True from asking the session to add or remove a page until the pages are laid out again
     * under their new numbers ([pagesRenumbered]), or the session says it didn't happen. The
     * journal, the undo list and every request to the session go by page number, and the
     * session can't tell an old number from a new one: an erase sent meanwhile would land on
     * the neighbouring page. So nothing that names a page is sent while this is set: no ink,
     * erase, lasso, paste, move, undo, rotation, page turn or second page change. Fast-ink
     * stays paused throughout ([fastInkWanted]). Set and cleared on the UI thread; Onyx's
     * thread reads it.
     */
    @Volatile private var pageChangeUnderWay = false

    /**
     * The file changed elsewhere ([SessionEvent.ChangedElsewhere]) and its new version is to be
     * opened once the pen is held ([holdForReload]), until the session answers. A second notice
     * meanwhile changes nothing. UI thread.
     */
    private var reloadWanted = false
    private val retryReload = Runnable { holdForReload() }

    /**
     * Goes up by one each time the pages are renumbered. Answers from the worker that were
     * asked for under older numbers (a page's printed area, its writing, a layout) are
     * thrown away when they come. Set on the UI thread; Onyx's thread reads it.
     */
    @Volatile private var numbering = 0

    /** When the page on show arrived ([pageArrived]): + ignores a tap just after the last page arrives. UI thread. */
    private var shownPageArrivedAt = 0L

    /** Whether the page on show is one the app added (session.isAddedPage): only then does ⋯ offer to remove it. UI thread. */
    private var shownPageAdded = false

    /**
     * True while the screen, not Onyx, follows a pen stroke (fast-ink off for a tool). Fast-ink
     * must not come back then, or Onyx would pick the stroke up halfway. UI thread.
     */
    private var screenPenDown = false

    /** Button 2 can report pressure through hover alone. Plain hovering leaves the bars usable. */
    private val nibDown get() = pen.isWriting || screenPenDown || pages.hoverErasing

    /** Whether the screen follows the pen stroke under way, rather than Onyx (see [screenPen]). UI thread. */
    private var screenStroke = false

    /** [penMapping] when the screen's stroke began: a traced stroke is placed with the view as it was then. UI thread. */
    private var screenStrokeMapping: PenMapping? = null

    /** [penMapping] where the hover erase under way began, as [strokeMapping] is for Onyx's strokes. UI thread. */
    private var hoverEraseMapping: PenMapping? = null

    /** Some of that erase's trail was drawn on the panel, so it's to be wiped even if it missed. UI thread. */
    private var hoverEraseDrawn = false

    /** Whether the app records the stroke Onyx is following (see where it's set, in onPenDown). */
    @Volatile private var onyxOwnsStroke = true

    /** True from a finger gesture starting to pinch or move the page until its last finger lifts. */
    private var fingerGesture = false

    /** Fast-ink had to go off for a tool while the pen was down; the lift does it. */
    @Volatile private var pauseWhenLifted = false

    /**
     * Turns fast-ink back on if it's wanted now ([fastInkWanted]). Every resume goes through
     * here, so a show, a finger gesture or a dialog closing can't turn it on under a selection
     * or a dialog. Not while the screen has the pen down; its lift tries again.
     */
    private val resumeFastInk = Runnable {
        if (screenPenDown || pages.hoverErasing) return@Runnable
        // A page shown mid-pinch (its picture arrived) mustn't turn fast-ink on under the
        // fingers: the panel would stop following the page. The gesture's end resumes it.
        if (fingerGesture) return@Runnable
        if (toolState.fastInkOn()) {
            pages.penHandler = null
        }
        // Onyx writing means fast-ink is on already. Switching it on again when it was never
        // paused (choosing another tool) makes Onyx refresh the whole screen, so not then.
        if (fastInkWanted() && !pen.isWriting && !pen.drawsInk) {
            Log.i(TAG, "resume fast-ink")
            pen.resume()
        }
    }

    /**
     * The clean refresh after a zoom or a move, held for the sharp patch on its way
     * (PageView.sharpPatchComing): it goes when the patch is shown ([PageView.onPageShown]), or
     * after [PATCH_WAIT_MS] at the latest, so a zoom ends in one panel update, not two.
     */
    private var cleanRefreshHeld = false
    private val heldCleanRefresh = Runnable {
        cleanRefreshHeld = false
        // Fast-ink's own copy of the strokes can stay on the panel while the page moves under
        // it, as stretched, skewed ghosts (owner's writing session): this wipes them.
        PanelRefresh.gentle(pages)
        resumeFastInkSoon(CLEAN_REFRESH_MS)
    }

    /** Fast-ink comes back in [afterMs], once the screen has drawn the page as it is now. Only the latest one asked for counts. */
    private fun resumeFastInkSoon(afterMs: Long = SHOW_PAUSE_MS) {
        handler.removeCallbacks(resumeFastInk)
        handler.postDelayed(resumeFastInk, afterMs)
    }

    /** A menu, pad or question opens over the page: fast-ink would freeze it on the panel, so it's off meanwhile. */
    private fun windowOpened() {
        windowsOpen++
        pausePenAndRedraw()
    }

    /** It closed. After the usual pause, not at once: the screen must first draw the page without it. */
    private fun windowClosed() {
        windowsOpen = (windowsOpen - 1).coerceAtLeast(0)
        resumeFastInkSoon()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Only once onCreate got as far as having a path.
        if (this::path.isInitialized) outState.putString(STATE_PATH, path)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android rebuilds a screen from the intent it was first started with, which still names
        // the original file. After "saved to a copy" the session writes into the copy, so the
        // path is kept in the saved state ([onSaveInstanceState]) and read back first.
        path = savedInstanceState?.getString(STATE_PATH) ?: intent.getStringExtra(EXTRA_PATH) ?: return finish()
        lastPages = LastPageStore(this)
        toolState.penSize = readingPrefs.penSize
        toolState.penColour = readingPrefs.penColour
        toolState.highlighterSize = readingPrefs.highlighterSize
        toolState.highlighterColour = readingPrefs.highlighterColour
        contrast = readingPrefs.contrast
        darkTextAsBlack = readingPrefs.darkTextAsBlack
        trimMargins = readingPrefs.trimMargins

        pages = PageView(this)
        pages.keepZoom = readingPrefs.keepZoom
        indicator = TextView(this).apply {
            textSize = 20f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            fontFeatureSettings = "tnum" // even-width digits, so the number doesn't jiggle as pages turn
            barTouches.listen(this) { askForPage() } // tap the number to jump to a page
        }
        // A little under 5% of the height (spec §6.2): the owner asked for it slightly thinner.
        val stripHeight = (resources.displayMetrics.heightPixels * 0.044f).toInt()
        // The selection's handles keep the size they had with the 5% strip.
        layer = SelectionLayer(handlePx = resources.displayMetrics.heightPixels * 0.05f / 3f, listener = selectionListener) { pages.invalidate() }
        pages.selectionLayer = layer
        pages.onFingerTap = { x, y -> pages.frame()?.let { layer.onFingerTap(x, y, it) } }
        pages.onFingerLongPress = { x, y -> offerPaste(x, y) }
        val gap = stripHeight / 8
        val side = stripHeight - 2 * gap
        stripSide = side
        val left = StripRow(this, side = side, gap = gap)
        val island = IslandRow(this, side = side, gap = gap / 3)
        val right = StripRow(this, side = side, gap = gap)
        fun button(row: StripRow, glyph: Glyph, description: String, gaps: Int = 1, onHold: (() -> Unit)? = null, onClick: () -> Unit) =
            StripButton(this, glyph, description).also {
                it.showsPress = false
                barTouches.listen(it, onHold, onClick)
                row.addSquare(it, gaps)
            }
        button(left, Glyph.BACK, "Back to the list") { leave() }
        // Find, beside the name of the file it searches. On this side it only shortens the file
        // name: another square on the right would push the island off centre on an upright screen.
        button(left, Glyph.SEARCH, "Find in document", gaps = 0) { askForFind() }
        toolButtons = mapOf(
            Tool.PEN to button(island, Glyph.PEN, "Pen") { tapInkTool(Tool.PEN) },
            Tool.HIGHLIGHTER to button(island, Glyph.HIGHLIGHTER, "Highlighter") { tapInkTool(Tool.HIGHLIGHTER) },
            Tool.ERASER to button(island, Glyph.ERASER, "Eraser") { choose(Tool.ERASER) },
            Tool.LASSO to button(island, Glyph.LASSO, "Lasso select") { choose(Tool.LASSO) },
            Tool.SNIP to button(island, Glyph.SNIP, "Snip", gaps = 0) { choose(Tool.SNIP) },
        )
        island.addDivider(height = side * 2 / 5, gap = gap)
        undoButton = button(island, Glyph.UNDO, "Undo") { undoOrRedo(undo = true) }.apply { isEnabled = false }
        redoButton = button(island, Glyph.REDO, "Redo") { undoOrRedo(undo = false) }.apply { isEnabled = false }
        // Always on the island, greyed out until something is copied, so the tools never move (UI review, decision 3).
        pasteButton = button(island, Glyph.PASTE, "Paste") { togglePaste() }.apply { isEnabled = false }
        // Always there, grey at normal size, so nothing on the strip moves (as Paste). It only
        // changes with a zoom, which refreshes the screen anyway.
        fitButton = button(right, Glyph.FIT, "Fit the whole page") { fitPage() }.apply { isEnabled = false }
        menuButton = button(right, Glyph.MENU, "Page menu", gaps = 2) { openPageMenu() }
        previousButton = button(right, Glyph.PREVIOUS, "Previous page. Hold for the first page.", onHold = { goToEnd(first = true) }) { turn(forward = false) }
        right.addView(indicator, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT).apply { marginEnd = gap })
        // On the last page it's + instead, and adds a page after it (updateIndicator).
        nextButton = button(right, Glyph.NEXT, NEXT_DESCRIPTION, gaps = 0, onHold = { goToEnd(first = false) }) { nextOrAdd() }
        // The arrow's tip sits closer to its tile's edge than the chevron's does (0.28 of the
        // tile against 0.40), so ← gets that much more room and the two marks sit evenly in from
        // the screen's edges.
        left.setPadding(gap + (side * 0.12f).toInt(), 0, 0, 0)
        right.setPadding(0, 0, gap, 0)
        // The open file's name, cut from the front when long so its end ("workbook") shows. Set
        // once here (and when writing moves to a copy): a strip redraw flashes while fast-ink is on.
        fileName = TextView(this).apply {
            text = File(path).nameWithoutExtension
            textSize = 16f
            setTextColor(LibraryLook.GRAPHITE)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.START
            setPadding(gap, 0, 0, 0)
            // Only does anything while it says "Not saved" ([notSaving]).
            barTouches.listen(this) { explainNotSaving() }
        }
        val strip = CentredStrip(this, gap = gap, start = left, middle = island, end = right, middleHeight = side, title = fileName).apply {
            setBackgroundColor(Color.WHITE)
        }
        stripView = strip
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            addView(strip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, stripHeight))
            // The line between the strip and the page, which also shows where the owner is (ProgressRule).
            addView(progressRule, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ProgressRule.HEIGHT_PX))
            findBar = FindBar(this@WritingActivity, side, barTouches, ::askForFind, { stepFind(-1) }, { stepFind(1) }, { closeFindWhenIdle() })
            addView(findBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, side))
            addView(pages, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            // The status bar is hidden (hideStatusBar), but a swipe can bring it back for a
            // moment, and other bars may stay: keep the strip clear of whatever is left.
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        })
        hideStatusBar()

        session = DocumentSession(
            pdf = File(path),
            journalDir = File(filesDir, "journals"),
            open = { PdfFile.open(it, inMemory = true) }, // the open document can't be changed under us
            scheduler = WorkerScheduler(),
            events = { e ->
                // On the worker. After leaving, this is how a check sees the last save land.
                if (e == SessionEvent.Saved) Log.i(TAG, "saved")
                runOnUiThread { show(e) }
            },
        )
        session.start()

        pages.requestRender = { page, width ->
            session.runOnDocument { pdf ->
                try {
                    val bitmap = (pdf as PdfFile).render(page, width)
                    // Here, once per picture: on screen only. The PDF and snips keep their true colours.
                    // A picture made while either setting changes is dropped when it comes
                    // (dropAllRenderings), so reading the two one after the other is enough.
                    PageLook.applyTo(bitmap, contrast, darkTextAsBlack)
                    runOnUiThread {
                        pages.pageRendered(page, width, bitmap)
                        if (page == pages.viewport?.page) readRestOfPages()
                    }
                } catch (e: Throwable) {
                    // Throwable, not Exception: running out of memory for one picture must still reach
                    // renderFailed, or that page at that width is never asked for again and stays grey.
                    Log.w(TAG, "render failed page=$page", e)
                    runOnUiThread {
                        pages.renderFailed(page, width)
                        if (page == pages.viewport?.page) readRestOfPages()
                    }
                }
            }
        }
        pages.requestRegionRender = { page, part, pxPerPt, token ->
            // Read now, on the UI thread: every stroke counted reached the PDF before this request.
            val version = pages.inkVersion(page)
            session.runOnDocument { pdf ->
                try {
                    val started = SystemClock.uptimeMillis()
                    // Ink solid, like the page's own picture under it; snips keep theirs smoothed.
                    val bitmap = (pdf as PdfFile).renderRegion(page, part, pxPerPt, smoothInk = false)
                    // Like the page's picture under it (requestRender), or the patch would stand out.
                    PageLook.applyTo(bitmap, contrast, darkTextAsBlack)
                    Log.i(TAG, "region rendered page=$page ${bitmap.width}x${bitmap.height} ms=${SystemClock.uptimeMillis() - started}")
                    runOnUiThread { pages.regionRendered(page, part, token, version, bitmap) }
                } catch (e: Throwable) {
                    // The scaled-up page stays on show; the next zoom or move asks again.
                    Log.w(TAG, "region render failed page=$page", e)
                    runOnUiThread { pages.regionFailed(token) }
                }
            }
        }
        pages.onViewportChanged = {
            eraseSettle.otherChange()
            // A pinch comes here on every finger movement, and the line width and the writing
            // area are each a call into Onyx's SDK. Fast-ink is paused for the gesture, so Onyx
            // only needs them once the fingers lift: both are told then, once (onFingerGestureEnd).
            // A finger that only rests on the page starts no gesture, so it holds nothing back.
            pageMaybeTurned()
            updateIndicator()
            if (!fingerGesture) updatePenWidth()
            publishPenMapping()
            if (!fingerGesture && documentShown) pen.setLimit(penLimit())
        }
        // Read now, before anything stores a page for this file: was it ever opened before?
        val openedBefore = lastPages.has(path)
        layOutPages(startPage = lastPages.get(path)) {
            // Not over another question (a damaged file's): then it isn't asked at all.
            rotationOfferDue = !openedBefore && !dialogOpen
            pages.post {
                documentShown = true
                // If the app opened this document by itself at its start (LaunchOpen): it got here.
                LibraryPrefs(this).let { if (it.launchOpenUnfinished) it.launchOpenUnfinished = false }
                publishPenMapping()
                // A slow document can finish opening after the screen was left. The pen must not
                // come on for a screen in the background; onResume turns it on if the screen comes back.
                if (resumed) penOn()
            }
        }

        pen = PenInput(
            pages,
            onPenDown = {
                strokeMapping = penMapping // with its numbering
                strokeChoice = penChoice
                // The rule: whatever Onyx draws, the app records. Onyx draws while fast-ink is
                // on, whoever is meant to have the pen, so only a stroke that lands with fast-ink
                // paused and the screen holding the pen is left to the screen, which traces it.
                onyxOwnsStroke = pen.drawsInk || pages.penHandler == null
                handler.removeCallbacks(retryShow)
            },
            onStroke = { points -> onPenStroke(points) },
            onEraseTrail = { points -> onEraseTrail(points) },
            onPenUp = {
                barTouches.penLifted(SystemClock.uptimeMillis())
                if (showPending) retryShowWhenIdle()
                if (pauseWhenLifted) runOnUiThread { toolStateChanged() }
            },
        )
        pages.onStylusHover = { button ->
            penSeenAt = SystemClock.uptimeMillis()
            if (button != hoverButton) {
                hoverButton = button
                publishPenChoice()
            }
        }
        pages.onHoverEraseMove = { x, y, first ->
            if (first) {
                hoverEraseMapping = penMapping
                hoverEraseDrawn = false
                shownPageUntouched = false
                if (toolState.hasSelection) selectionListener.cleared()
            }
            if (pen.hoverEraseTo(x, y)) hoverEraseDrawn = true
            else if (!pen.drawsInk) layer.hoverEraseTo(x, y)
        }
        pages.onHoverEraseTrail = { points -> onHoverEraseTrail(points) }
        pages.onHoverEraseDropped = { points -> onHoverEraseDropped(points) }
        pages.onStylusDown = { button ->
            penSeenAt = SystemClock.uptimeMillis()
            shownPageUntouched = false
            hoverButton = button
            publishPenChoice()
            strokeChoice = penChoice
        }
        // A palm that lands while the pen is writing must not pause fast-ink (that cuts the
        // stroke) or move the page. Fingers work again as soon as the pen lifts.
        // Nor while pages are renumbered: a push past a zoomed page's edge turns the page.
        // Nor, for the same reason, in the moment before the pages either side have been read.
        pages.fingersAllowed = { !nibDown && !pageChangeUnderWay && neighboursRead() }
        pages.onFingerGestureStart = {
            Log.i(TAG, "fingers down: pause fast-ink")
            fingerGesture = true
            shownPageUntouched = false
            handler.removeCallbacks(resumeFastInk) // a show's resume mustn't land mid-gesture
            // Nor the last gesture's refresh: this one's end brings its own.
            handler.removeCallbacks(heldCleanRefresh)
            cleanRefreshHeld = false
            pausePenAndRedraw()
        }
        pages.onFingerGestureEnd = { moved ->
            fingerGesture = false
            // Moving a zoomed page with one finger changes where the page is without telling
            // onViewportChanged (that would call Onyx on every finger movement). Fast-ink is
            // off until here anyway, so telling the pen now is in time for the next stroke.
            publishPenMapping()
            // What onViewportChanged left out during the gesture. Still before fast-ink comes back.
            updatePenWidth()
            if (documentShown) pen.setLimit(penLimit())
            pages.viewport?.let { Log.i(TAG, "fingers up: pen mapping page=${it.page} zoom=${it.zoom}") }
            if (moved) {
                // Wipe fast-ink's leftover copy of the strokes, then hand the pen back.
                Log.i(TAG, "fingers up after moving: clean refresh, then resume fast-ink")
                pages.invalidate()
                // Fast-ink stays off until the refresh is done, up to PATCH_WAIT_MS +
                // CLEAN_REFRESH_MS: as for a show, the screen takes the pen meanwhile, so a
                // stroke begun then is traced and kept, not lost (resumeFastInk waits for its lift).
                pages.penHandler = screenPen
                // A page shown mid-gesture left its resume waiting: the refresh below brings its own.
                handler.removeCallbacks(resumeFastInk)
                if (pages.sharpPatchComing) {
                    Log.i(TAG, "clean refresh held for the sharp patch")
                    cleanRefreshHeld = true
                    handler.postDelayed(heldCleanRefresh, PATCH_WAIT_MS)
                } else {
                    handler.post(heldCleanRefresh) // on the handler, so a new gesture or leaving cancels it
                }
            } else {
                Log.i(TAG, "fingers up: resume fast-ink")
                resumeFastInk.run()
            }
        }
        pages.quietTime = { pen.drawsInk && !pen.isWriting }
        pages.mayReadyAhead = { geometry.knows(it) && (!trimMargins || (it in measuredOnce && it !in measuring)) }
        // Its picture then reaches the panel the usual way (onPageShown, below).
        pages.onRefitReady = { refitShownPage() }
        pages.onPictureReady = { if (it == jumpWaiting) jumpNow.run() }
        pages.onPageShown = { page, version ->
            if (page == pages.viewport?.page) {
                if (version >= previewShownFrom) layer.pageRedrawn()
                if (cleanRefreshHeld) {
                    // The sharp patch after a zoom: the held refresh shows it, in the same
                    // update. A page picture coming first is drawn under the patch still on its
                    // way, and waits with it: showing it now would make the patch a second update.
                    if (!pages.sharpPatchComing) {
                        handler.removeCallbacks(heldCleanRefresh)
                        heldCleanRefresh.run()
                    }
                } else if (!findFirstShowPending && jumpWaiting == NO_PAGE) {
                    // Not while Find holds its first show, nor while a jump waits, even one to
                    // another page: the page on show may get a new picture meanwhile (the bar
                    // changed its size), and the jump's own show is the one update.
                    showAfterErasing()
                }
            }
        }
        choose(Tool.PEN)
    }

    /**
     * Lays the pages out at [startPage], or the page on show: at the start, and again once pages
     * are renumbered. Only that page and its neighbours are read first, on the worker, so a long
     * document is on screen as soon as a short one. The rest are read once the page on show has
     * its picture ([readRestOfPages]), or as they're asked for ([readAround]).
     */
    private fun layOutPages(startPage: Int? = null, then: () -> Unit) {
        val asked = startPage ?: pages.viewport?.page ?: lastPages.get(path)
        // At open with Trim margins, the first page's printed area is measured with the layout,
        // so the page is fitted to it from the first draw instead of refitting a moment later.
        val measureFirst = trimMargins && pageSizes.isEmpty()
        val firstInk = pages.inkVersion(asked)
        val askedUnder = numbering
        val started = SystemClock.uptimeMillis()
        session.runOnDocument { pdf ->
            val file = pdf as PdfFile
            // Throwable: running out of memory too. The worker would swallow it, and the screen,
            // waiting for this answer (a page change holds the pen until it comes), would never hear.
            // On the worker, where pages are added and removed: exactly the numbering these pages have.
            val readUnder = session.pageNumbering
            val count: Int
            val first: Int
            val read: Map<Int, PagePlacement>
            try {
                count = file.pageCount
                first = asked.coerceIn(0, count - 1)
                read = readPlacements(file, listOf(first, first + 1, first - 1).filter { it in 0 until count })
            } catch (e: Throwable) {
                Log.w(TAG, "laying out the pages failed", e)
                runOnUiThread { if (askedUnder == numbering) layoutFailed() }
                return@runOnDocument
            }
            val firstSize = read.getValue(first).size
            val firstArea = if (measureFirst) printedAreaOf(file, first, firstSize) else null
            runOnUiThread {
                // Asked for before the pages were renumbered: the renumbering has asked for a
                // layout since, so this one has nothing to add.
                if (askedUnder != numbering) {
                    Log.i(TAG, "layout from before the pages were renumbered: dropped")
                    return@runOnUiThread
                }
                if (isFinishing || isDestroyed) return@runOnUiThread
                val fresh = PageGeometry(count, estimate = firstSize).also { it.put(read) }
                // Whatever was kept of a page that isn't known to be the same goes.
                pageSizes.indices.filter { geometry.knows(it) && !(fresh.knows(it) && fresh.pdfToDisplay[it] == pdfToDisplay[it]) }
                    .forEach { forgetLook(it) }
                if (firstArea != null) {
                    printedAreas[first] = PrintedArea(firstArea, firstInk)
                    measuredOnce += first
                }
                geometry = fresh
                turnWaiting = NO_PAGE
                laidOutNumbering = readUnder // before setPages, which publishes the pen's mapping
                // The rest waits for the page's picture, but not for ever: the view may not be
                // drawn at all for now (the screen off, say).
                restWaiting = true
                handler.removeCallbacks(restWaitOver)
                handler.postDelayed(restWaitOver, REST_WAIT_MS)
                Log.i(TAG, "laid out: page ${first + 1} of $count, ${read.size} read, ms=${SystemClock.uptimeMillis() - started}")
                pages.setPages(pageSizes, pdfToDisplay, first, fitBoxes())
                // The page on show is laid out anew. (At open the view may have no size yet; then
                // setPages waits for it, and pageMaybeTurned does this.)
                pages.viewport?.let { pageArrived(it.page) }
                then()
            }
        }
    }

    /**
     * The [turned] pages were rotated: reads them again and lays the pages out on the page on
     * show, the rest keeping the size and placement they have. In a 200-page file, turning one
     * page then loads one page, not all of them.
     *
     * A page not read yet needs nothing: the PDF has the rotation by now, so it's read as
     * turned. The same goes for a rotation replayed at open, before the first layout: that
     * layout's answer comes before this one's, read with the rotation in place.
     */
    private fun layOutTurned(turned: Set<Int>, then: () -> Unit) {
        val again = turned.filter { geometry.knows(it) }
        val askedUnder = numbering
        session.runOnDocument { pdf ->
            val file = pdf as PdfFile
            val readUnder = session.pageNumbering
            val count: Int
            val read: Map<Int, PagePlacement>
            try {
                count = file.pageCount
                read = readPlacements(file, again.filter { it in 0 until count })
            } catch (e: Throwable) {
                Log.w(TAG, "laying out the turned pages failed", e)
                runOnUiThread { if (askedUnder == numbering) layoutFailed() }
                return@runOnDocument
            }
            runOnUiThread {
                // The renumbering has asked for a layout since, so this one has nothing to add.
                if (askedUnder != numbering) {
                    Log.i(TAG, "layout from before the pages were renumbered: dropped")
                    return@runOnUiThread
                }
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (pageCount != count) {
                    // What was kept doesn't match the file. It shouldn't happen (the page count only changes through pagesRenumbered), but then start over.
                    layOutPages(then = then)
                    return@runOnUiThread
                }
                if (read.isNotEmpty()) {
                    // A page that turned has renderings, and a printed area, the wrong way round.
                    // One being measured is dropped when it comes (printedAreaFound).
                    read.filter { (page, placement) -> placement.pdfToDisplay != pdfToDisplay[page] }.keys.forEach { forgetLook(it) }
                    geometry.put(read)
                    laidOutNumbering = readUnder // before setPages, which publishes the pen's mapping
                    pages.setPages(pageSizes, pdfToDisplay, pages.viewport?.page ?: lastPages.get(path), fitBoxes())
                    pages.viewport?.let { pageArrived(it.page) }
                }
                then()
            }
        }
    }

    /** [page] isn't laid out as it was: its pictures and its printed area go. UI thread. */
    private fun forgetLook(page: Int) {
        pages.pageRotated(page)
        printedAreas.remove(page)
        measuredOnce.remove(page)
        measuring.remove(page)
    }

    /** On the worker: [wanted] pages' sizes and placements, in that order, stopping early once [budgetMs] is spent (never before the first). */
    private fun readPlacements(file: PdfFile, wanted: List<Int>, budgetMs: Long = Long.MAX_VALUE): Map<Int, PagePlacement> {
        val started = SystemClock.uptimeMillis()
        val read = LinkedHashMap<Int, PagePlacement>()
        for (page in wanted) {
            if (read.isNotEmpty() && SystemClock.uptimeMillis() - started >= budgetMs) break
            val (size, transform) = file.layout(page)
            read[page] = PagePlacement(SizePt(size.width, size.height), transform)
        }
        return read
    }

    /**
     * UI thread. The page on show has its picture (or won't get one soon): now what waited for
     * it. The neighbours are measured (Trim margins), and the pages not read yet are read.
     */
    private fun readRestOfPages() {
        if (!restWaiting || isFinishing || isDestroyed) return
        restWaiting = false
        handler.removeCallbacks(restWaitOver)
        if (trimMargins) pages.viewport?.let { v -> listOf(v.page + 1, v.page - 1).filter { geometry.knows(it) }.forEach { measure(it) } }
        readNextPages(SystemClock.uptimeMillis())
    }

    /**
     * Reads a few more pages, those nearest the page on show first, and so on until all are
     * known. A few at a time, each asked for once the last have come: page pictures, strokes and
     * saves get their turn on the worker in between.
     */
    private fun readNextPages(started: Long) {
        if (isFinishing || isDestroyed) return
        val next = geometry.nextToRead(around = pages.viewport?.page ?: 0, limit = READ_CHUNK_PAGES)
        if (next.isNotEmpty()) return readPages(next) { readNextPages(started) }
        Log.i(TAG, "all $pageCount pages read, ms=${SystemClock.uptimeMillis() - started}")
        findWrittenPages()
        offerRotationWhenIdle()
    }

    /** UI thread. [page] is wanted on show, or is there: it and its neighbours are read next, if they haven't been. */
    private fun readAround(page: Int) {
        val wanted = listOf(page, page + 1, page - 1).filter { it in pageSizes.indices && !geometry.knows(it) }
        if (wanted.isNotEmpty()) readPages(wanted)
    }

    /** Reads [wanted] pages on the worker and takes them in ([pagesRead]), then [then]. Dropped if the pages have been laid out anew meanwhile. */
    private fun readPages(wanted: List<Int>, then: () -> Unit = {}) {
        val into = geometry
        val askedUnder = numbering
        fun stale() = into !== geometry || askedUnder != numbering || isFinishing || isDestroyed
        session.runOnDocument { pdf ->
            val read = try {
                readPlacements(pdf as PdfFile, wanted, READ_CHUNK_MS)
            } catch (e: Throwable) {
                // Under old numbers a page may be gone: that's no failure, and the new layout is on its way.
                Log.w(TAG, "reading pages failed", e)
                runOnUiThread { if (!stale()) layoutFailed() }
                return@runOnDocument
            }
            runOnUiThread {
                if (stale()) return@runOnUiThread
                pagesRead(into.fill(read))
                then()
            }
        }
    }

    /** UI thread. [fresh] pages are known now: whatever waited for one of them goes on. */
    private fun pagesRead(fresh: Set<Int>) {
        pages.viewport?.page?.let { here ->
            if (here in fresh) {
                // On show before it was read (see publishPenMapping): placed properly now.
                fitPagesAgain()
                pageArrived(here)
            } else {
                val beside = listOf(here + 1, here - 1).filter { it in fresh }
                if (beside.isNotEmpty()) {
                    if (trimMargins && !restWaiting) beside.forEach { measure(it) }
                    pages.readyAhead()
                }
            }
        }
        if (turnWaiting != NO_PAGE) turnNow(waited = true)
        if (jumpWaiting in fresh) jumpTo(jumpWaiting)
    }

    /** Whether the pages either side of the one on show are read: a finger pushing a zoomed page past its edge turns to one at once. */
    private fun neighboursRead(): Boolean {
        val here = pages.viewport?.page ?: return true
        return listOf(here + 1, here - 1).all { it !in pageSizes.indices || geometry.knows(it) }
    }

    /**
     * UI thread. The pages couldn't be read to lay them out: the screen can't place a stroke or
     * show a page without that, and after a page change it would still have the old numbers.
     * Said, and the screen closes; the writing so far is saved and kept as ever (onPause).
     */
    private fun layoutFailed() {
        if (isFinishing || isDestroyed) return
        toast("The pages couldn't be read, so this file was closed. Your writing is kept safe.")
        finish()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // Checked again when it runs: the screen may have been left in between.
        if (documentShown) pages.post {
            if (!resumed) return@post
            penOn()
            val actions = findActionsOnResume.toList()
            findActionsOnResume.clear()
            actions.forEach { it() }
            if (jumpWaiting != NO_PAGE) jumpTo(jumpWaiting)
            if (turnWaiting != NO_PAGE) turnNow(waited = true)
            offerRotationWhenIdle()
        }
        if (showPending) retryShowWhenIdle()
        // A sync app may have changed the file while the screen was away (spec §7.4).
        if (documentShown) session.checkFile()
    }

    /**
     * Where the pen may write: the page itself, as far as it's on screen. Ink written beside
     * the page would be saved outside it and vanish at the next redraw. Rounded inwards, so
     * not even a pixel's width lies off the page. Cut to the view (pageBoundsPx is), so a page
     * fitted to its printed area, bigger than the view, still gives Onyx a rect on the screen.
     */
    private fun penLimit(): Rect {
        val b = pages.viewport?.pageBoundsPx() ?: return Rect(0, 0, pages.width, pages.height)
        return Rect(ceil(b[0]).toInt(), ceil(b[1]).toInt(), floor(b[2]).toInt(), floor(b[3]).toInt())
    }

    /** The pen is limited to the page ([penLimit]). Fast-ink stays off if a tool needs it off. */
    private fun penOn() {
        pen.on(penLimit())
        if (!fastInkWanted()) {
            pen.pause()
            // A tool's pause waiting for a lift that never came (the app was left mid-stroke):
            // the screen takes the pen now, as the lift would have done.
            if (!toolState.fastInkOn()) {
                pauseWhenLifted = false
                pages.penHandler = screenPen
            }
        } else {
            // A resume that onPause cancelled can leave the screen holding the pen.
            pages.penHandler = null
        }
    }

    /**
     * The one place that decides whether fast-ink should be on: the pages are up, no dialog
     * covers them, no page is being added or removed, and the tool draws with fast-ink
     * ([ToolState.fastInkOn]). The page change counts on its own: the menu or question it
     * came from clears [dialogOpen] as it closes, after the change has begun.
     */
    private fun fastInkWanted() = documentShown && !dialogOpen && !pageChangeUnderWay && toolState.fastInkOn()

    /**
     * Trim margins: the box to fit each page to, the whole page for those not measured yet; or
     * null, whole pages, with it off. The boxes are in display points, as the pen's mapping is.
     */
    private fun fitBoxes(): List<Box>? {
        if (!trimMargins) return null
        return geometry.boxes(printedAreas.mapValues { it.value.box })
    }

    /**
     * Lays the pages out again with the boxes there are now, on the page on show at normal
     * size. Like every layout it tells the pen the new mapping, limit and line width
     * (setPages calls onViewportChanged).
     */
    private fun fitPagesAgain() {
        val v = pages.viewport ?: return
        pages.setPages(pageSizes, pdfToDisplay, v.page, fitBoxes())
    }

    /** UI thread. [page] is on show anew: turned to, or laid out again. Nothing has touched it yet. */
    private fun pageArrived(page: Int) {
        find?.let { setFindPage(it.snapshot(), page) }
        shownPageArrivedAt = SystemClock.uptimeMillis()
        shownPageUntouched = true
        measureAround(page)
        askWhetherAdded(page)
    }

    /** Asks whether [page], just arrived at, is one the app added, for ⋯'s Remove item. Until the answer comes, it isn't. UI thread. */
    private fun askWhetherAdded(page: Int) {
        shownPageAdded = false
        val askedUnder = numbering
        session.isAddedPage(page) { added ->
            runOnUiThread { if (askedUnder == numbering && page == pages.viewport?.page) shownPageAdded = added }
        }
    }

    /**
     * Measures the printed area of [page] and its neighbours, where there's none yet or the
     * page's ink has changed since. A page whose ink changes while it's on show is measured
     * again only once it's left (as a neighbour) or arrived at again, so it never jumps under the
     * pen. UI thread.
     */
    private fun measureAround(page: Int) {
        if (!trimMargins) return
        // The page on show first: the worker answers in order, and it's the one in view. Its
        // neighbours not before it has a picture (readRestOfPages), nor before they're read (pagesRead).
        for (p in if (restWaiting) listOf(page) else listOf(page, page + 1, page - 1)) if (geometry.knows(p)) measure(p)
    }

    private fun measure(page: Int) {
        val inkVersion = pages.inkVersion(page)
        if (printedAreas[page]?.inkVersion == inkVersion || page in measuring) return
        measuring += page
        val size = pageSizes[page]
        val turnedAs = pdfToDisplay[page]
        val askedUnder = numbering
        // Every stroke counted in inkVersion reached the PDF before this, as for a page picture.
        session.runOnDocument { pdf ->
            val box = printedAreaOf(pdf as PdfFile, page, size)
            // Measured under older numbers: maybe another page's area. The renumbering asked again.
            runOnUiThread { if (askedUnder == numbering) printedAreaFound(page, turnedAs, inkVersion, box) }
        }
    }

    /**
     * On the worker: [page]'s box to fit (ContentBounds), [size] as shown, from one small
     * picture of it. Null if it couldn't be drawn.
     */
    private fun printedAreaOf(file: PdfFile, page: Int, size: SizePt): Box? = try {
        val started = SystemClock.uptimeMillis()
        // Smoothed, unlike the page pictures: at this size a pen stroke is under a pixel
        // wide, and drawn solid it could vanish, where smoothed it still leaves a grey.
        // No contrast step either: this picture is never shown.
        val bitmap = file.render(page, MEASURE_WIDTH_PX, smoothInk = true)
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
        bitmap.recycle()
        ContentBounds.trim(size, ContentBounds.of(pixels, w, h), w / size.w).also {
            Log.i(TAG, "printed area page=$page box=$it ms=${SystemClock.uptimeMillis() - started}")
        }
    } catch (e: Exception) {
        Log.w(TAG, "measuring the printed area failed page=$page", e)
        null
    }

    /**
     * UI thread. A page's printed area arrived, measured with the page turned as [turnedAs] and
     * its ink at [inkVersion]; null if it couldn't be measured (it's tried again next time). The page
     * on show is refitted to it only if nothing has touched it since it was arrived at; any
     * other page takes it at the next page turn.
     */
    private fun printedAreaFound(page: Int, turnedAs: Affine, inkVersion: Int, box: Box?) {
        // The page turned since: layOutTurned dropped this one and has asked again.
        if (page !in pdfToDisplay.indices || pdfToDisplay[page] != turnedAs) return
        measuring -= page
        measuredOnce += page
        if (box == null) return pages.readyAhead() // not measurable: its picture is made ahead at the whole page's width
        // The box in use until now: the whole page if it hadn't been measured. A page that comes
        // out whole (blank, full-bleed) is then no change, and costs no refit or panel update.
        val had = printedAreas[page]?.box ?: Box(0f, 0f, pageSizes[page].w, pageSizes[page].h)
        printedAreas[page] = PrintedArea(box, inkVersion)
        // A neighbour's picture waited for this measure (PageView.mayReadyAhead). With the box
        // unchanged it's asked for here; a changed box is handed over below, which asks too.
        if (!trimMargins || box == had) return pages.readyAhead()
        val v = pages.viewport ?: return
        val boxes = fitBoxes() ?: return
        if (page == v.page && mayRefitShownPage()) {
            // Not yet: the layout, and the pen's mapping with it, change only once the page's
            // picture for the new box is here (pages.onRefitReady), so what the panel shows and
            // where the pen writes change together. If that picture is kept already (from an
            // earlier visit with this box), the page refits and is shown now. With a menu or
            // dialog open fast-ink is paused anyway.
            if (pages.refitWhenDrawn(boxes) && refitShownPage() && !dialogOpen) showWithoutFastInk()
        } else {
            pages.refitLater(boxes)
        }
    }

    /** Only a page nothing has touched since it was arrived at, with the pen up, may be refitted: it must never move under the pen. */
    // Nor a zoomed page: a refit lays it out whole again, and a page turned to zoomed in
    // (PageView.keepZoom) would snap back to the whole page as its measure came in. It takes
    // its box at the next turn instead (PageView.refitLater).
    private fun mayRefitShownPage() =
        trimMargins && shownPageUntouched && !nibDown && (pages.viewport?.zoom ?: 1f) <= 1.05f

    /**
     * UI thread. Fits the page on show to its new box, if it still may be: returns false, and
     * changes nothing, once the owner has started on the page (it takes the box when next
     * arrived at, PageView.refitLater).
     */
    private fun refitShownPage(): Boolean {
        if (!mayRefitShownPage()) return false
        Log.i(TAG, "refit page=${pages.viewport?.page} to its printed area")
        fitPagesAgain()
        return true
    }

    private fun publishPenMapping() {
        val v = pages.viewport ?: return
        if (displayToPdf.isEmpty()) return
        // Everything that turns a page waits until it's read, so this shouldn't happen. But ink
        // placed by a guess would be saved in the wrong spot: the pen writes nowhere until it is (pagesRead).
        if (!geometry.knows(v.page)) {
            Log.w(TAG, "page ${v.page + 1} is on show before it was read: the pen waits")
            penMapping = null
            return
        }
        penMapping = PenMapping(v.page, v.pageToScreen().inverse().then(displayToPdf[v.page]), laidOutNumbering)
    }

    /** UI thread: whenever the chosen tool or the held button changes. Also sets the live line to match. */
    private fun publishPenChoice() {
        val tool = toolState.strokeTool(hoverButton)
        val kind = if (tool == Tool.HIGHLIGHTER) StrokeKind.HIGHLIGHTER else StrokeKind.PEN
        penChoice = PenChoice(hoverButton, tool, toolState.widthScaleFor(kind), toolState.colourFor(kind))
        updatePenWidth()
    }

    /**
     * A finished pen stroke, on Onyx's thread. What it does depends on the tool it got at
     * touch-down. Ink is queued for journaling immediately. The page isn't redrawn:
     * Onyx's ink stays on screen, and the page view keeps its own copy of the stroke for
     * whenever it redraws ([write]). Redrawing here used to pause fast-ink and cut off the next
     * stroke (owner's first writing session).
     *
     * Ink must be recorded before this returns, never posted for later: a reload of a changed
     * file waits only until this returns (PenInput.strokeComing), so a stroke recorded after
     * that could land on the new version's pages.
     */
    private fun onPenStroke(points: List<FloatArray>) {
        val (page, screenToPdf, numberedUnder) = strokeMapping ?: penMapping ?: return
        val choice = strokeChoice ?: penChoice
        val (button, tool) = choice
        if (!onyxOwnsStroke) {
            // Fast-ink was paused and the screen had the pen (a selection, snip or paste) when
            // this stroke began: Onyx drew nothing, and the screen has handled it already.
            Log.i(TAG, "stroke from Onyx ignored: the screen had the pen")
            return
        }
        Log.i(TAG, "stroke page=$page tool=$tool button=$button points=${points.size}")
        // A stroke that began before a page was added or removed and that Onyx hands over late,
        // during the change or after it, still carries its page's old number, with the session's
        // numbering from when it began. Ink is recorded whenever it comes: the session moves it
        // to its page's new number, or, if its page was removed, doesn't record it. An erase or
        // a lasso from before the change is refused by the session; during one it isn't even sent.
        if (pageChangeUnderWay) {
            if (tool != Tool.PEN && tool != Tool.HIGHLIGHTER) {
                Log.i(TAG, "stroke dropped: a page change is under way")
                return
            }
            Log.i(TAG, "stroke came during a page change: recorded, the session puts it on its page")
        }
        when (tool) {
            Tool.PEN, Tool.HIGHLIGHTER -> write(page, screenToPdf, choice, points, numberedUnder)
            Tool.ERASER -> erase(page, points.map { screenToPdf.map(Pt(it[0], it[1])) }, numberedUnder)
            Tool.LASSO -> lasso(page, screenToPdf, points, numberedUnder)
            Tool.SNIP -> Unit // fast-ink is off while snipping (ToolState.fastInkOn): the selection layer has it
        }
    }

    /**
     * A pen or highlighter stroke, `[x, y, rawPressure]` in screen pixels, recorded as ink: into
     * the journal queue, then onto the page view's own copy. Any thread.
     *
     * The page view only draws itself again for it when the panel is showing the view, that is
     * when Onyx isn't drawing the ink (asked on the UI thread, where fast-ink is paused and
     * resumed). With fast-ink on, that draw would show nothing new on the panel and would take
     * longer with every stroke on the page. So everything that turns fast-ink off must redraw
     * the page view: [pausePenAndRedraw], [toolStateChanged], [onPause].
     *
     * [numberedUnder]: the session's page numbering when the stroke began (see [penMapping]).
     */
    private fun write(page: Int, screenToPdf: Affine, choice: PenChoice, points: List<FloatArray>, numberedUnder: Int) {
        val kind = if (choice.tool == Tool.HIGHLIGHTER) StrokeKind.HIGHLIGHTER else StrokeKind.PEN
        // The zoom the stroke was written at, from the same mapping its points go through.
        val pxPerPt = 1f / screenToPdf.uniformScale()
        val stroke = PenPoints.toStroke(kind, pxPerPt, points, screenToPdf, choice.widthScale, choice.colour) ?: return
        val placed = session.addStroke(page, stroke, numberedUnder)
        runOnUiThread {
            // A page was added or removed since the stroke began: [page] is an old number. The
            // session put the stroke on its page's new number. If the screen is laid out under
            // the new numbers already, its picture may have been asked for before the stroke
            // came, so the page is drawn again if it's on show; otherwise the layout still to
            // come asks for fresh pictures anyway. Asked for now, after the stroke was recorded,
            // the picture has it (the worker goes in order).
            if (numberedUnder != session.pageNumbering) {
                val movedTo = (placed as? AddItems)?.page
                if (movedTo != null && laidOutNumbering == session.pageNumbering && movedTo == pages.viewport?.page) {
                    Log.i(TAG, "late stroke: page ${movedTo + 1} drawn again")
                    pages.pageChanged(movedTo)
                }
                return@runOnUiThread
            }
            pages.addStroke(page, stroke, redraw = !pen.drawsInk)
            // A page's first writing gives it its tick. Under fast-ink the panel takes the
            // new line at the next page turn or refresh; nothing is forced for it.
            if (writtenPages.add(page)) showProgressIfSafe()
        }
    }

    /** Button 2's trail, from Onyx's erase callbacks, on Onyx's thread. */
    private fun onEraseTrail(points: List<FloatArray>) {
        val (page, screenToPdf, numberedUnder) = strokeMapping ?: penMapping ?: return
        if (!onyxOwnsStroke) return // fast-ink was paused and the screen had the pen; it traced this itself
        if (pageChangeUnderWay) {
            Log.i(TAG, "erase dropped: a page change is under way") // see onPenStroke
            return
        }
        Log.i(TAG, "stroke page=$page tool=${Tool.ERASER} button=${PenButton.ERASER_END} points=${points.size} (erase callback)")
        erase(page, points.map { screenToPdf.map(Pt(it[0], it[1])) }, numberedUnder)
    }

    /**
     * UI thread. Button 2 pressed with the pen already close, then dragged: the pen never
     * reported a touch, so neither Onyx nor the screen saw a stroke ([HoverErase]). It's placed
     * with the view as it was when it began. A miss needs a wipe only if the trail was drawn.
     */
    private fun onHoverEraseTrail(points: List<FloatArray>) {
        pen.endHoverErase()
        layer.clearHoverTrail()
        barTouches.penLifted(penSeenAt)
        if (!pen.drawsInk && toolState.fastInkOn()) resumeFastInkSoon()
        // Hover events come whether fast-ink is paused or not: no erase under the old numbers.
        if (pageChangeUnderWay) {
            Log.i(TAG, "hover erase dropped: a page change is under way")
            return
        }
        val (page, screenToPdf, numberedUnder) = hoverEraseMapping ?: return
        Log.i(TAG, "stroke page=$page tool=${Tool.ERASER} button=${PenButton.ERASER_END} points=${points.size} (button pressed while hovering)")
        erase(page, points.map { screenToPdf.map(Pt(it[0], it[1])) }, numberedUnder, wipeIfMissed = hoverEraseDrawn)
    }

    /** UI thread. The pen touched after all: Onyx or the screen has the stroke, and what was drawn of the hover trail goes once the pen rests. */
    private fun onHoverEraseDropped(points: List<FloatArray>) {
        pen.endHoverErase()
        layer.clearHoverTrail()
        val (page, screenToPdf, numberedUnder) = hoverEraseMapping ?: return
        if (!hoverEraseDrawn || page != pages.viewport?.page || numberedUnder != laidOutNumbering) return
        noteErased(page, listOfNotNull(boxAround(points.map { screenToPdf.map(Pt(it[0], it[1])) })))
        showAfterErasing()
    }

    /**
     * Removes what the [trail] (PDF space) touched once the pen has lifted (plan decision 5).
     * The page is then redrawn without it, which also wipes the grey trail. If nothing was
     * hit, no change comes, but the trail is wiped all the same. Either way it's shown once the
     * eraser rests ([showAfterErasing]). One drawn before a page was added or removed
     * ([numberedUnder] is older) removes nothing (DocumentSession.erase).
     */
    private fun erase(page: Int, trail: List<Pt>, numberedUnder: Int, wipeIfMissed: Boolean = true) {
        val started = SystemClock.uptimeMillis()
        session.erase(page, trail, numberedUnder) { removed ->
            Log.i(TAG, "erase page=$page hits=${removed.size} ms=${SystemClock.uptimeMillis() - started}")
            // Posted before the PageChanged that follows a hit, so it's marked in time.
            runOnUiThread {
                if (removed.isEmpty() && !wipeIfMissed) return@runOnUiThread
                // The page was left, or renumbered, since: the show that brought wiped the trail.
                if (page != pages.viewport?.page || numberedUnder != laidOutNumbering) {
                    if (removed.isNotEmpty()) redrawWhenChanged += page
                    return@runOnUiThread
                }
                noteErased(page, removed + listOfNotNull(boxAround(trail)))
                // Not expectRedraw: that is for changes the erases' own refresh doesn't cover.
                if (removed.isNotEmpty()) redrawWhenChanged += page
                showAfterErasing()
            }
        }
    }

    /**
     * UI thread. The page on show, [page], is to lose what's in [areas] (PDF space): strokes
     * erased, and the eraser's trail. If something else was still to be shown when the run
     * began, the run ends in a refresh of the whole page, not just of its own area.
     */
    private fun noteErased(page: Int, areas: List<Box>) {
        val othersToShow = !eraseSettle.running && (showPending || page in redrawWhenChanged || !pages.pictureUpToDate())
        eraseSettle.erased(SystemClock.uptimeMillis(), page, areas)
        if (othersToShow) eraseSettle.otherChange()
    }

    /** Any thread. The items a lasso [loop] (PDF space) picks up become the selection. */
    private fun lasso(page: Int, screenToPdf: Affine, points: List<FloatArray>, numberedUnder: Int) {
        val onScreen = points.map { Pt(it[0], it[1]) }
        // Tap or loop is told on the screen, where the hand made it, and a tap reaches as far
        // on the screen at any zoom (TapSelect): both would be wrong measured on the page.
        val tapReachPt = if (TapSelect.isTap(onScreen, TapSelect.TAP_SPAN_PX)) TapSelect.TAP_REACH_PX * screenToPdf.uniformScale() else null
        session.select(page, onScreen.map { screenToPdf.map(it) }, tapReachPt, numberedUnder) { items ->
            Log.i(TAG, "lasso page=$page selected=${items.size}")
            runOnUiThread {
                // Nothing caught, or the page turned meanwhile: just wipe the grey loop. Nor a
                // selection while pages are being renumbered: its items carry the old number.
                if (items.isEmpty() || page != pages.viewport?.page || pageChangeUnderWay) showWithoutFastInk() else setSelection(page, items)
            }
        }
    }

    /** UI thread. [notShownYet]: the page doesn't show them there yet (a paste, a move), so preview them. */
    private fun setSelection(page: Int, items: List<Item>, notShownYet: Boolean = false) {
        selected = items
        selectedPage = page
        toolState.hasSelection = true
        // Asked for after the change was recorded means a version above today's (see previewShownFrom).
        if (notShownYet) previewShownFrom = pages.inkVersion(page) + 1
        layer.select(items, notShownYet)
        toolStateChanged()
    }

    /** UI thread. Lets go of the selection; the caller then calls [toolStateChanged]. */
    private fun letGo() {
        selected = emptyList()
        selectedPage = -1
        toolState.hasSelection = false
        layer.clearSelection()
    }

    /** UI thread. A new page on show lets go of the selection and cancels an armed paste. */
    private fun pageMaybeTurned() {
        val page = pages.viewport?.page ?: return
        if (page == shownPage) return
        shownPage = page
        turnWaiting = NO_PAGE
        if (jumpWaiting != NO_PAGE) forgetJump()
        letGoOfAll()
        pageArrived(page)
        readAround(page)
    }

    /** UI thread. Lets go of the selection and cancels an armed paste, if there's either. */
    private fun letGoOfAll() {
        if (!toolState.hasSelection && !toolState.pasteArmed) return
        letGo()
        toolState.pasteArmed = false
        toolStateChanged()
    }

    /**
     * The Paste button (black while [ToolState.showPaste], grey before): arms a paste for the next pen
     * tap on the page, or cancels one already armed.
     */
    private fun togglePaste() {
        if (toolState.clipboard == null || pageChangeUnderWay) return
        toolState.pasteArmed = !toolState.pasteArmed
        Log.i(TAG, "paste armed=${toolState.pasteArmed}")
        toolStateChanged()
    }

    /**
     * A finger long-press on the page while something is copied: a small Paste button at that
     * spot, and tapping it pastes there (owner, 2026-11-10: paste with a finger, confirmed so a
     * stray press can't). Fast-ink is off while it shows, as for the page menu.
     */
    private fun offerPaste(x: Float, y: Float) {
        if (toolState.clipboard == null || pen.isWriting || dialogOpen || pageChangeUnderWay) return
        val frame = pages.frame() ?: return
        val at = frame.displayToScreen.inverse().map(Pt(x, y))
        if (at.x < 0 || at.y < 0 || at.x > frame.size.w || at.y > frame.size.h) return // beside the page
        // Straight after Copy the selection is still there: let go of it, as a tap outside would.
        if (toolState.hasSelection) {
            letGo()
            toolStateChanged()
        }
        // As tall as a strip button, with round ends like the island (UI review, finding 8).
        val button = TextView(this).apply {
            text = "Paste"
            textSize = 18f
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            val pad = (resources.displayMetrics.density * 20).toInt()
            setPadding(pad, 0, pad, 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke((resources.displayMetrics.density * 2).toInt(), Color.BLACK)
                cornerRadius = stripSide / 2f
            }
        }
        val popup = android.widget.PopupWindow(button, LinearLayout.LayoutParams.WRAP_CONTENT, stripSide, true)
        button.setOnClickListener {
            popup.dismiss()
            Log.i(TAG, "paste by long-press")
            selectionListener.pasteAt(at)
        }
        windowOpened()
        popup.setOnDismissListener { windowClosed() }
        val origin = IntArray(2).also { pages.getLocationOnScreen(it) }
        // Just above the finger, so the finger doesn't hide it.
        button.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        popup.showAtLocation(pages, Gravity.NO_GRAVITY,
            (origin[0] + x - button.measuredWidth / 2f).toInt(), (origin[1] + y - stripSide * 1.5f).toInt())
    }

    /** What the selection layer reports, turned into changes. UI thread. */
    private val selectionListener = object : SelectionLayer.Listener {
        override fun moved(pdfTransform: Affine) {
            val page = selectedPage
            val before = selected
            // Kept on the page: what lies beside it wouldn't be saved.
            val size = pageSizes[page]
            val after = onPage(before.map { it.transformed(pdfTransform, pdfTransform.uniformScale()) }, pdfToDisplay[page], size.w, size.h)
            val done = recordFromScreen(ReplaceItems(page, before, after)) as? ReplaceItems ?: return
            Log.i(TAG, "moved page=$page items=${done.after.size} scale=${pdfTransform.uniformScale()}")
            setSelection(page, done.after, notShownYet = true)
        }

        override fun copy() {
            toolState.clipboard = Clipboard(selected, pdfToDisplay[selectedPage])
            Log.i(TAG, "copied page=$selectedPage items=${selected.size}")
            showStripChange(updateStrip()) // Paste turns black
            showCopied()
        }

        override fun duplicate() {
            val page = selectedPage
            val size = pageSizes[page]
            val copies = duplicateOf(selected, pdfToDisplay[page], size.w, size.h)
            val done = recordFromScreen(AddItems(page, copies)) as? AddItems ?: return
            Log.i(TAG, "duplicated page=$page items=${done.items.size}")
            // As after a paste: the copy is what's selected, ready to be dragged to its place.
            setSelection(page, done.items, notShownYet = true)
        }

        override fun delete() {
            recordFromScreen(RemoveItems(selectedPage, selected))
            Log.i(TAG, "deleted page=$selectedPage items=${selected.size}")
            letGo()
            toolStateChanged()
        }

        override fun cleared() {
            letGo()
            toolStateChanged()
        }

        override fun snipped(displayBox: Box) {
            if (pageChangeUnderWay) return
            val page = pages.viewport?.page ?: return
            toolState.snipDone()
            toolChosen()
            captureSnip(page, displayBox)
        }

        override fun pasteAt(at: Pt) {
            val clip = toolState.clipboard ?: return
            val page = pages.viewport?.page ?: return
            toolState.pasteArmed = false
            val size = pageSizes[page]
            val placed = onPage(clip.placedOn(displayToPdf[page], at), pdfToDisplay[page], size.w, size.h)
            val done = recordFromScreen(AddItems(page, placed)) as? AddItems
            Log.i(TAG, "pasted page=$page items=${done?.items?.size ?: 0}")
            if (done != null) setSelection(page, done.items, notShownYet = true) else toolStateChanged()
        }

        override fun traced(button: PenButton, points: List<FloatArray>) {
            val (page, screenToPdf, numberedUnder) = screenStrokeMapping ?: penMapping ?: return
            val choice = screenStrokeChoice
            val tool = choice.tool
            Log.i(TAG, "stroke page=$page tool=$tool button=$button points=${points.size} (traced, fast-ink off)")
            when (tool) {
                // The stroke that let go of a selection, or one in the moment before fast-ink came
                // back: ink like any other, recorded the way an Onyx stroke is. Except one wholly
                // beside the page, where Onyx takes no ink: it would add an undo step nobody can see.
                Tool.PEN, Tool.HIGHLIGHTER -> {
                    val size = pageSizes[page]
                    val screenToDisplay = screenToPdf.then(pdfToDisplay[page])
                    val onPage = points.any {
                        val at = screenToDisplay.map(Pt(it[0], it[1]))
                        at.x in 0f..size.w && at.y in 0f..size.h
                    }
                    if (onPage) write(page, screenToPdf, choice, points, numberedUnder)
                }
                Tool.ERASER -> erase(page, points.map { screenToPdf.map(Pt(it[0], it[1])) }, numberedUnder)
                Tool.LASSO -> lasso(page, screenToPdf, points, numberedUnder)
                Tool.SNIP -> Unit // the snip tool never traces: the layer has its rectangle
            }
        }
    }

    /**
     * The snip's picture (plan decision 9): the region as shown, ink and all, at 2 pixels per
     * point, but at most 2000 pixels on the long side, as PNG. It's rendered straight at the
     * smaller scale rather than rendered large and scaled down. Its box is the region in PDF
     * space, and it's upright on a page turned the way this one is (Ruling R1).
     */
    private fun captureSnip(page: Int, displayBox: Box) {
        val started = SystemClock.uptimeMillis()
        session.runOnDocument { pdf ->
            try {
                val file = pdf as PdfFile
                val longSide = max(displayBox.x1 - displayBox.x0, displayBox.y1 - displayBox.y0)
                val bitmap = file.renderRegion(page, displayBox, min(SNIP_PX_PER_PT, SNIP_MAX_PX / longSide))
                val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                val size = "${bitmap.width}x${bitmap.height}"
                bitmap.recycle()
                val toDisplay = file.pdfToDisplay(page)
                val toPdf = toDisplay.inverse()
                val corners = with(displayBox) { listOf(Pt(x0, y0), Pt(x1, y0), Pt(x0, y1), Pt(x1, y1)) }.map { toPdf.map(it) }
                val box = Box(corners.minOf { it.x }, corners.minOf { it.y }, corners.maxOf { it.x }, corners.maxOf { it.y })
                val item = ImageItem(ItemIds.next(), box, file.rotation(page) / 90, png)
                Log.i(TAG, "snip page=$page px=$size bytes=${png.size} ms=${SystemClock.uptimeMillis() - started}")
                runOnUiThread {
                    toolState.clipboard = Clipboard(listOf(item), toDisplay)
                    // Paste turns black. The snip may finish after fast-ink is back, so it's put on the panel.
                    showStripChange(updateStrip())
                    showCopied()
                }
            } catch (e: Exception) {
                Log.w(TAG, "snip failed page=$page", e)
                runOnUiThread { toast("Couldn't take the snip.") }
            }
        }
    }

    /**
     * Records a change made from the screen, marking its pages to be redrawn first (see
     * [expectRedraw]). Returns the change as journaled: keep the selection on its items.
     */
    private fun recordFromScreen(change: Change): Change? {
        // Every move, paste, duplicate and delete comes through here: none under the old numbers.
        if (pageChangeUnderWay) {
            Log.i(TAG, "change dropped: a page change is under way")
            return null
        }
        val fresh = change.pages.filter { it !in redrawWhenChanged }
        change.pages.forEach { expectRedraw(it) }
        val done = session.record(change)
        // Nothing was recorded, so no PageChanged comes for it.
        if (done == null) redrawWhenChanged -= fresh.toSet()
        return done
    }

    /**
     * UI thread, after any change to [toolState]. The selection layer follows it, and fast-ink
     * goes off while a tool needs it off (a selection, a snip, an armed paste), or comes back.
     * Never while the pen is down: then the lift does it.
     */
    private fun toolStateChanged() {
        val stripChanged = updateStrip()
        layer.snipping = toolState.chosen == Tool.SNIP
        layer.pasteArmed = toolState.pasteArmed
        if (toolState.fastInkOn()) {
            pauseWhenLifted = false
            showStripChange(stripChanged)
            // Fast-ink on before and after (one drawing tool for another): the page has nothing
            // new to show, and redrawing it would make the panel refresh the whole screen.
            if (pen.drawsInk) return
            pages.invalidate()
            resumeFastInkSoon() // once the screen has drawn the page without the box or rectangle
            return
        }
        handler.removeCallbacks(resumeFastInk)
        pages.invalidate()
        // Set before the check, so a lift from here on sees it and does the pause.
        pauseWhenLifted = true
        if (pen.isWriting) {
            // Onyx keeps the pen, and the next stroke too if it lands before the pause: Onyx
            // draws it, so it must reach onPenStroke, not the screen.
            Log.i(TAG, "fast-ink off for the tool once the pen lifts")
            return
        }
        pauseWhenLifted = false
        Log.i(TAG, "fast-ink off for the tool")
        pen.pause()
        // Only now, with fast-ink paused, does the screen take the pen.
        pages.penHandler = screenPen
    }

    /**
     * Pen events while fast-ink is off for a tool. UI thread. A stroke that lands while Onyx
     * draws after all (fast-ink back on with the screen still holding the pen) is Onyx's, and
     * Onyx's callback records it (see onPenDown); the screen leaves it alone, or it would count twice.
     */
    private val screenPen: (MotionEvent) -> Boolean = screen@{ e ->
        val m = e.actionMasked
        // While pages are renumbered the screen takes no stroke: whatever it traced (ink, an
        // erase, a lasso, a snip, a paste, a drag) would be sent under the old numbers.
        if (m == MotionEvent.ACTION_DOWN) screenStroke = !pen.drawsInk && !pageChangeUnderWay
        if (!screenStroke) return@screen false
        if (m == MotionEvent.ACTION_DOWN) {
            screenPenDown = true
            screenStrokeChoice = penChoice
            screenStrokeMapping = penMapping // with its numbering
            handler.removeCallbacks(retryShow)
        }
        if (m == MotionEvent.ACTION_UP || m == MotionEvent.ACTION_CANCEL) {
            screenPenDown = false
            barTouches.penLifted(e.eventTime)
        }
        val frame = pages.frame()
        val used = frame != null && layer.onPen(e, hoverButton, frame)
        if (m == MotionEvent.ACTION_UP || m == MotionEvent.ACTION_CANCEL) {
            if (showPending) retryShowWhenIdle()
            // The stroke may have let go of the tool (a tap outside, a snip, a paste).
            if (toolState.fastInkOn()) resumeFastInkSoon()
        }
        used
    }

    /**
     * [page] has a change on its way that the page view can't show by itself, so redraw it
     * when the change reaches the PDF (the [SessionEvent.PageChanged] handler in [show]).
     * Every change made from the screen must call this: erases, moves, resizes, deletes,
     * pastes, undo and redo ([undoOrRedo]), and rotations ([rotate]). Plain pen strokes must
     * not: the page view already shows them, and a redraw would pause fast-ink after each one.
     * UI thread.
     */
    private fun expectRedraw(page: Int) {
        redrawWhenChanged += page
        eraseSettle.otherChange()
    }

    /** The strip's magnifier, or a tap on the query in the find bar: asks for the words to find. */
    private fun askForFind() {
        // Not before the document is on screen, not over another window (a style popup, the page menu),
        // and not while fingers are zooming or moving the page.
        if (!documentShown || dialogOpen || nibDown || fingerGesture || pageChangeUnderWay) return
        windowOpened()
        val input = EditText(this).apply {
            textSize = 22f
            setSingleLine(true)
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setText(lastFindQuery)
            selectAll()
        }
        val pad = LibraryLook.dp(this, 20)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        var queryToFind: String? = null
        val dialog = AlertDialog.Builder(this).setTitle("Find in document").setView(body)
            .setPositiveButton("Find") { _, _ ->
                queryToFind = input.text.toString().trim().takeIf { it.isNotEmpty() }
            }.setNegativeButton("Cancel", null).create()
        input.setOnEditorActionListener { _, action, _ ->
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) false
            else dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        }
        dialog.setOnDismissListener {
            windowClosed()
            queryToFind?.let(::startFind)
        }
        input.requestFocus()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        dialog.show()
    }

    private fun startFind(query: String) {
        val started = SystemClock.uptimeMillis()
        val page = pages.viewport?.page ?: return
        forgetJump()
        // The search before this one stops now, not when this one is asked for a moment later.
        session.cancelFind()
        findClosing = false
        lastFindQuery = query
        val search = DocumentFind(query, page, pageCount)
        find = search
        Log.i(TAG, "find start from page ${page + 1}")

        var answerArrived = false
        var firstHitWaiting = false
        var pendingOverlayPage: Int? = null
        var noText = false
        val showSearching = Runnable {
            whenFindIdle(search) {
                if (!answerArrived) {
                    findFirstShowPending = false
                    showPageOnShowOnce()
                }
            }
        }

        val onPage: (Int, List<List<Box>>) -> Unit = { number, boxes ->
            runOnUiThread {
                if (find !== search || findClosing || isFinishing || isDestroyed) return@runOnUiThread
                val first = search.addPageHits(number, boxes)
                if (first != null) {
                    answerArrived = true
                    handler.removeCallbacks(showSearching)
                    Log.i(TAG, "find first hit page=${first.page + 1} ms=${SystemClock.uptimeMillis() - started}")
                    firstHitWaiting = true
                    whenFindIdle(search) {
                        firstHitWaiting = false
                        val firstShow = findFirstShowPending
                        findFirstShowPending = false
                        showFindHit(search.snapshot(), first, null, firstShow = firstShow)
                    }
                } else if (pages.viewport?.page == number) {
                    pendingOverlayPage = number
                }
            }
        }
        val onNoText: () -> Unit = { noText = true }
        val onDone: (Boolean) -> Unit = { cancelled ->
            runOnUiThread {
                if (find !== search || findClosing || isFinishing || isDestroyed) return@runOnUiThread
                answerArrived = true
                handler.removeCallbacks(showSearching)
                if (cancelled) {
                    whenFindIdle(search) { closeFind() }
                } else {
                    search.finish(noText)
                    val done = search.snapshot()
                    Log.i(TAG, "find done hits=${done.hits.size} capped=${done.capped} ms=${SystemClock.uptimeMillis() - started}")
                    // The waiting hit takes the latest count with it.
                    if (firstHitWaiting) return@runOnUiThread
                    whenFindIdle(search) {
                        val state = search.snapshot()
                        updateFindBar(state)
                        if (findFirstShowPending) {
                            findFirstShowPending = false
                            showPageOnShowOnce()
                        } else if (jumpWaiting == NO_PAGE) {
                            val dirty = pendingOverlayPage?.takeIf { it == pages.viewport?.page }?.let {
                                setFindPage(state, it)
                                pages.hitScreenRect(state.hitsOn(it).flatMap { hit -> hit.boxes })
                            }
                            refreshFind(dirty)
                        }
                    }
                }
            }
        }

        whenFindIdle(search) {
            val barWasVisible = findBar.visibility == View.VISIBLE
            findFirstShowPending = true
            // The screen follows any stroke begun before the dialog's fast-ink resume.
            pages.penHandler = screenPen
            pages.clearFindHits()
            findBar.show(query, "Searching…", false)
            val deadline = SystemClock.uptimeMillis() + FIRST_ANSWER_WAIT_MS
            if (barWasVisible) {
                session.find(query, page, onPage = onPage, onNoText = onNoText, onDone = onDone)
            } else {
                val afterLayout = object : View.OnLayoutChangeListener, Runnable {
                    override fun onLayoutChange(
                        view: View, left: Int, top: Int, right: Int, bottom: Int,
                        oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
                    ) {
                        if (bottom - top != oldBottom - oldTop) run()
                    }

                    override fun run() {
                        pages.removeOnLayoutChangeListener(this)
                        handler.removeCallbacks(this)
                        whenFindIdle(search) {
                            session.find(query, page, onPage = onPage, onNoText = onNoText, onDone = onDone)
                        }
                    }
                }
                pages.addOnLayoutChangeListener(afterLayout)
                handler.postAtTime(afterLayout, deadline)
            }
            handler.postAtTime(showSearching, deadline)
        }
    }

    /**
     * A search's first show when it has no hit to show yet: the bar and the page on show, once
     * that page's picture at its new size is here (the bar may have changed it), as for a hit.
     */
    private fun showPageOnShowOnce() {
        val page = pages.viewport?.page ?: return showWithoutFastInk()
        jumpTo(page)
    }

    /**
     * × on the bar, or Back: the bar goes once the pen and the fingers are up. Hiding it gives the
     * page its height back, which moves the page and the pen's mapping: never under a stroke.
     */
    private fun closeFindWhenIdle() {
        val search = find ?: return
        if (findClosing) return
        findClosing = true
        forgetJump()
        session.cancelFind()
        whenFindIdle(search, whileClosing = true) { closeFind() }
    }

    // A search can answer while the owner is writing or away. Wait before moving the page.
    private fun whenFindIdle(search: DocumentFind, whileClosing: Boolean = false, action: () -> Unit) {
        if (find !== search || findClosing != whileClosing || isFinishing || isDestroyed) return
        if (!resumed) {
            findActionsOnResume += { whenFindIdle(search, whileClosing, action) }
        } else if (nibDown || pageChangeUnderWay || fingerGesture || dialogOpen) {
            handler.postDelayed({ whenFindIdle(search, whileClosing, action) }, SHOW_PAUSE_MS)
        } else action()
    }

    private fun setFindPage(state: FindSnapshot, page: Int) {
        pages.setFindHits(page, state.hitsOn(page).map { it.boxes }, state.activeIndexOn(page))
    }

    private fun updateFindBar(state: FindSnapshot) {
        findBar.show(state.query, state.statusText(), state.hits.size > 1)
    }

    private fun stepFind(delta: Int) {
        if (!resumed || findClosing || nibDown || pageChangeUnderWay ||
            fingerGesture || dialogOpen
        ) return
        val search = find ?: return
        val step = search.step(delta) ?: return
        showFindHit(search.snapshot(), step.hit, step.previousOnSamePage)
    }

    private fun showFindHit(state: FindSnapshot, hit: FindHit, previous: FindHit?, firstShow: Boolean = false) {
        if (state.active != hit) return
        forgetJump()
        updateFindBar(state)
        val samePage = pages.viewport?.page == hit.page
        if (samePage) setFindPage(state, hit.page)
        if (firstShow || !samePage) {
            if (samePage) pages.ensureHitVisible(hit.boxes)
            jumpTo(hit.page)
        } else if (pages.ensureHitVisible(hit.boxes)) {
            showTurnedPage()
        } else {
            val boxes = if (previous == null) state.hitsOn(hit.page).flatMap { it.boxes }
                else previous.boxes + hit.boxes
            refreshFind(pages.hitScreenRect(boxes))
        }
    }

    /** Goes to [page]: at once if it has been read, or else as soon as it is ([pagesRead]) and the pen is up. */
    private fun goToPage(page: Int) {
        if (!geometry.knows(page)) return jumpTo(page)
        turnWaiting = NO_PAGE
        forgetJump()
        pages.goTo(page)
        showWithoutFastInk()
    }

    private fun jumpTo(page: Int) {
        turnWaiting = NO_PAGE
        jumpWaiting = page
        if (!geometry.knows(page)) return readAround(page) // pagesRead comes back here
        if (pages.readyFor(page)) jumpNow.run()
        else handler.postDelayed(jumpNow, JUMP_WAIT_MS)
    }

    private fun forgetJump() {
        jumpWaiting = NO_PAGE
        handler.removeCallbacks(jumpNow)
    }

    private fun refreshFind(dirty: Rect?) {
        if (pages.hasUndrawnStrokes) return showWithoutFastInk(resumeInk = !cleanRefreshHeld)
        pen.pause()
        pages.penHandler = screenPen
        if (dirty != null) PanelRefresh.area(pages, dirty)
        PanelRefresh.line(findBar)
        handler.removeCallbacks(resumeFastInk)
        if (!cleanRefreshHeld) handler.postDelayed(resumeFastInk, SHOW_PAUSE_MS)
    }

    private fun closeFind(refresh: Boolean = true) {
        forgetJump()
        findClosing = false
        findActionsOnResume.clear()
        if (find == null) return
        session.cancelFind()
        find = null
        findFirstShowPending = false
        pages.clearFindHits()
        findBar.hide()
        if (refresh) showWithoutFastInk()
    }

    /** "Go to page": type a number, which is quicker than tapping › through a long deck. */
    private fun askForPage() {
        if (pageChangeUnderWay) return
        val v = pages.viewport ?: return
        // Fast-ink would freeze the pad on screen, so it's off while the pad is open. It comes
        // back after the usual pause, not at once, or it would freeze bits of the pad (or the
        // old page) on the panel.
        windowOpened()
        showPagePad(this, current = v.page, pageCount = pageCount, onDismiss = { windowClosed() }) { page ->
            Log.i(TAG, "go to page ${page + 1}")
            goToPage(page)
        }
    }

    /**
     * Undo or redo (spec §6.3). The session says what it recorded, so its pages are marked
     * for a redraw before its PageChanged can come: that comes through the UI thread's queue,
     * behind this. A change on another page is undone there, in view (decision 10): the page
     * is gone to once the change has reached the PDF ([pagesChanged]), so it shows it.
     */
    private fun undoOrRedo(undo: Boolean) {
        if (pageChangeUnderWay) return // the session empties the list once the pages are renumbered
        letGoOfAll() // the selection may be what's undone
        val change = (if (undo) session.undo() else session.redo()) ?: return
        Log.i(TAG, "${if (undo) "undo" else "redo"} pages=${change.pages}")
        change.pages.forEach { expectRedraw(it) }
        val here = pages.viewport?.page ?: return
        goToWhenChanged = if (here in change.pages) NO_PAGE else change.pages.min()
    }

    /** ⋯: the page menu (spec §6.4). Fast-ink is off while it's open, as for "Go to page". */
    private fun openPageMenu() {
        if (pen.isWriting) return // pausing fast-ink now would cut the stroke
        if (pageChangeUnderWay) return // every item here names a page, or lays the pages out again
        val menu = PopupMenu(this, menuButton)
        // Two groups with a line between: rotating changes the PDF, the rest only the screen (UI review, decision 4).
        menu.menu.add(ROTATE_GROUP, Menu.NONE, Menu.NONE, "Rotate this page").setOnMenuItemClickListener { rotate(all = false); true }
        menu.menu.add(ROTATE_GROUP, Menu.NONE, Menu.NONE, "Rotate all pages").setOnMenuItemClickListener { rotate(all = true); true }
        menu.menu.add(ROTATE_GROUP, Menu.NONE, Menu.NONE, "Add a dotted page after this one").setOnMenuItemClickListener { addPageAfterShown(); true }
        if (shownPageAdded) {
            menu.menu.add(ROTATE_GROUP, Menu.NONE, Menu.NONE, "Remove this added page").setOnMenuItemClickListener { removeShownPage(); true }
        }
        // A submenu, not a second menu: it stays one menu to Android, so the dismiss below
        // comes once, when the last of it closes, and fast-ink stays paused in between.
        val looks = menu.menu.addSubMenu(LOOK_GROUP, Menu.NONE, Menu.NONE, "Contrast: ${contrast.label()}")
        Contrast.values().forEach { c ->
            looks.add(c.label()).setChecked(c == contrast).setOnMenuItemClickListener { chooseContrast(c); true }
        }
        looks.setGroupCheckable(0, true, true) // the one in use is ticked
        menu.menu.add(LOOK_GROUP, Menu.NONE, Menu.NONE, "Dark text as black").setCheckable(true).setChecked(darkTextAsBlack)
            .setOnMenuItemClickListener { chooseDarkTextAsBlack(!darkTextAsBlack); true }
        menu.menu.add(LOOK_GROUP, Menu.NONE, Menu.NONE, "Trim margins").setCheckable(true).setChecked(trimMargins)
            .setOnMenuItemClickListener { chooseTrimMargins(!trimMargins); true }
        menu.menu.add(LOOK_GROUP, Menu.NONE, Menu.NONE, "Keep zoom when turning").setCheckable(true).setChecked(pages.keepZoom)
            .setOnMenuItemClickListener {
                readingPrefs.keepZoom = !pages.keepZoom
                pages.keepZoom = readingPrefs.keepZoom
                Log.i(TAG, "keep zoom ${pages.keepZoom}")
                true
            }
        menu.menu.setGroupDividerEnabled(true)
        windowOpened()
        menu.setOnDismissListener { windowClosed() }
        menu.show()
    }

    /** The page pictures are made again with [chosen], which is kept for next time. */
    private fun chooseContrast(chosen: Contrast) {
        if (chosen == contrast) return
        Log.i(TAG, "contrast $chosen")
        readingPrefs.contrast = chosen
        contrast = chosen // before asking again, so every picture asked for from now on has it
        pages.dropAllRenderings()
    }

    /** The page pictures are made again with dark text as black ([on]) or not, which is kept for next time. */
    private fun chooseDarkTextAsBlack(on: Boolean) {
        Log.i(TAG, "dark text as black $on")
        readingPrefs.darkTextAsBlack = on
        darkTextAsBlack = on // before asking again, as for contrast
        pages.dropAllRenderings()
    }

    private fun Contrast.label() = name.lowercase().replaceFirstChar { it.uppercase() }

    /**
     * Fits pages to their printed area ([on]) or to the whole sheet again, and keeps the
     * choice for next time. Screen only: the PDF is the same either way.
     */
    private fun chooseTrimMargins(on: Boolean) {
        Log.i(TAG, "trim margins $on")
        readingPrefs.trimMargins = on
        trimMargins = on
        fitPagesAgain()
        pages.viewport?.let { pageArrived(it.page) }
    }

    /**
     * [offerRotation], if it's still due, once every page has been read: it goes by most of
     * them. The owner may be writing by then, so it waits for the pen, the fingers and any window.
     */
    private fun offerRotationWhenIdle() {
        handler.removeCallbacks(offerWhenIdle)
        if (!rotationOfferDue || !geometry.complete || !resumed || isFinishing || isDestroyed) return // onResume tries again
        val screen = resources.displayMetrics
        if (!RotateOffer.shouldOffer(pageSizes, screen.widthPixels, screen.heightPixels, openedBefore = false)) {
            rotationOfferDue = false
            return
        }
        if (busy()) {
            handler.postDelayed(offerWhenIdle, SHOW_RETRY_IDLE_MS)
            return
        }
        rotationOfferDue = false
        offerRotation()
    }

    /**
     * A deck of sideways slides, opened for the first time with the tablet upright: offers to
     * rotate all its pages (RotateOffer), once. Whatever the answer, the file now counts as
     * opened, so it isn't asked again. Not if another question was open as the pages came up (a
     * damaged file's), nor once the owner has rotated a page: then it isn't asked at all, and
     * Rotate all pages is under ⋯ as ever.
     */
    private fun offerRotation() {
        lastPages.set(path, pages.viewport?.page ?: 0, pageCount)
        Log.i(TAG, "offering to rotate all pages")
        val dialog = AlertDialog.Builder(this)
            .setMessage("These pages are sideways. Rotate all pages?")
            .setPositiveButton("Rotate all") { _, _ -> rotate(all = true) }
            .setNegativeButton("Leave them", null)
            .create()
        windowOpened()
        dialog.setOnDismissListener { windowClosed() }
        dialog.show()
    }

    /** Turns the page on show, or every page, 90° clockwise from where it is (spec §6.4), as one undo step. */
    private fun rotate(all: Boolean) {
        if (pageChangeUnderWay) return
        val here = pages.viewport?.page ?: return
        letGoOfAll()
        rotationOfferDue = false
        val turning = if (all) (0 until pageCount).toList() else listOf(here)
        Log.i(TAG, "rotate ${if (all) "all $pageCount pages" else "page ${here + 1}"}")
        turning.forEach { expectRedraw(it) }
        session.rotate(turning)
    }

    /** ›, or on the last page + (updateIndicator): a page of dotted paper after it. */
    private fun nextOrAdd() {
        val v = pages.viewport ?: return
        if (v.page != pageCount - 1) return turn(forward = true)
        if (SystemClock.uptimeMillis() - shownPageArrivedAt < ADD_TAP_GUARD_MS) {
            Log.i(TAG, "+ ignored: the last page has only just arrived")
            return
        }
        addPageAfterShown()
    }

    /** ⋯ "Add a dotted page after this one", and + on the last page. */
    private fun addPageAfterShown() {
        val page = pages.viewport?.page ?: return
        if (!holdForPageChange("add a page after page ${page + 1}")) return
        toast("Adding a page…", Toast.LENGTH_SHORT) // the save can take a moment on a big file, with the pen held
        session.addPageAfter(page)
    }

    /**
     * ⋯ "Remove this added page". A page with writing on it is asked about first: its ink goes
     * with it, and there's no undo. The session is asked for the page's items (strokes already
     * in the PDF), and the page view for strokes not counted there yet. The pen is held from
     * this tap ([holdForPageChange]), so no stroke can be written in the meantime that neither
     * answer has seen.
     */
    private fun removeShownPage() {
        val page = pages.viewport?.page ?: return
        if (!holdForPageChange("remove page ${page + 1}")) return
        session.items(page) { items ->
            runOnUiThread {
                // The screen closed while the answer came: nothing is done.
                if (isFinishing || page != pages.viewport?.page) return@runOnUiThread releasePageChangeHold()
                if (items.isEmpty() && pages.inkVersion(page) == 0) startRemoving(page) else askBeforeRemoving(page)
            }
        }
    }

    /**
     * "Remove this page and the writing on it?", opened like the other questions, with the pen
     * held for the page change already. Cancel lets it go.
     */
    private fun askBeforeRemoving(page: Int) {
        // A dialog can't be shown on a screen that is gone; the page change is let go.
        if (isFinishing || isDestroyed) return releasePageChangeHold()
        Log.i(TAG, "asking before removing page ${page + 1}: it has writing")
        var removing = false
        val dialog = AlertDialog.Builder(this)
            .setMessage("Remove this page and the writing on it?")
            .setPositiveButton("Remove") { _, _ ->
                removing = true
                startRemoving(page)
            }
            .setNegativeButton("Cancel", null)
            .create()
        windowOpened()
        dialog.setOnDismissListener {
            windowsOpen = (windowsOpen - 1).coerceAtLeast(0)
            if (!removing) {
                Log.i(TAG, "page ${page + 1} kept")
                releasePageChangeHold()
            }
        }
        dialog.show()
    }

    /** With the pen held already: the removal starts, and the owner sees that it has (the save can take a moment). */
    private fun startRemoving(page: Int) {
        toast("Removing the page…", Toast.LENGTH_SHORT)
        session.removeAddedPage(page)
    }

    /**
     * Holds the pen for a page change: fast-ink paused, and every request that names a page
     * refused, until the answer has been laid out ([pageChangeUnderWay]): [pagesRenumbered], or
     * [releasePageChangeHold]. Returns false, holding nothing, if it can't be now: with the pen
     * down (pausing would cut the stroke, and the stroke would carry the old numbers), fingers
     * moving the page, or a change already under way.
     */
    private fun holdForPageChange(what: String): Boolean {
        val why = when {
            pageChangeUnderWay -> "a page change is under way"
            !documentShown -> "the pages aren't laid out yet"
            nibDown -> "the pen is down"
            fingerGesture -> "fingers are moving the page"
            else -> null
        }
        if (why != null) {
            Log.i(TAG, "$what: refused, $why")
            return false
        }
        Log.i(TAG, what)
        pageChangeUnderWay = true
        letGoOfAll() // a selection, or an armed paste, names the page by its old number
        handler.removeCallbacks(resumeFastInk)
        pausePenAndRedraw()
        return true
    }

    /**
     * Holds the pen as for a page change, then asks the session to open the file's new version:
     * opened under a live pen, a stroke written on the old pages could land on the new ones.
     * With the pen down or fingers on the page, it waits and tries again, so a stroke in
     * progress is never cut. It waits too while a lifted stroke's points are still to come
     * ([PenInput.strokeComing]): Onyx reports the lift before it hands them over, and a stroke
     * recorded after the reload would be put on the new version's page of that number. (The
     * session's renumbering, DocumentSession.reload, is the second line of defence: a stroke
     * from a page the new version lacks isn't recorded there.) Page changes don't wait for
     * this: their renumbering moves a late stroke to its own page. In the background it's
     * dropped: coming back looks at the file again.
     */
    private fun holdForReload() {
        if (!resumed) {
            reloadWanted = false
            return
        }
        if (pen.strokeComing) {
            Log.i(TAG, "reload: refused, a lifted stroke is still to be handed over")
            handler.postDelayed(retryReload, RELOAD_RETRY_MS)
            return
        }
        if (holdForPageChange("reload")) session.reload() else handler.postDelayed(retryReload, RELOAD_RETRY_MS)
    }

    /**
     * The session added or removed a page and saved: every page after it has a new number.
     * Everything kept by page number is forgotten, the pages are read and laid out again, and
     * [showPage] is shown. Only then may anything name a page again. UI thread.
     */
    private fun pagesRenumbered(showPage: Int) {
        closeFind(refresh = false)
        Log.i(TAG, "pages renumbered: show page ${showPage + 1}")
        numbering++ // answers on their way under the old numbers are dropped when they come
        letGoOfAll()
        printedAreas.clear()
        measuring.clear()
        measuredOnce.clear()
        redrawWhenChanged.clear()
        goToWhenChanged = NO_PAGE
        writtenPages.clear()
        turnWaiting = NO_PAGE
        shownPageAdded = false
        // The layout below arrives at showPage itself (layOutPages calls pageArrived): set as
        // shown now, so the viewport changing doesn't arrive at it a second time.
        shownPage = showPage
        pages.pagesRenumbered()
        layOutPages(startPage = showPage) {
            pageChangeUnderWay = false
            Log.i(TAG, "pages laid out again: ${pageCount} pages, page ${(pages.viewport?.page ?: 0) + 1} on show")
            showWithoutFastInk()
        }
    }

    /**
     * UI thread. No page change after all: the session said why it didn't make one, or the
     * owner kept the page. The pen comes back, unless a dialog is open (its closing resumes it).
     */
    private fun releasePageChangeHold() {
        if (!pageChangeUnderWay) return
        Log.i(TAG, "page change let go: the pen comes back")
        pageChangeUnderWay = false
        resumeFastInkSoon()
    }

    /**
     * Which pages have writing, for the progress line's ticks: one pass over the document on
     * the worker, which decodes nothing (PdfPages.hasOwnItems). After opening, once every page's
     * size is read, and in short stretches like that ([readNextPages]). The line is drawn once, at the end.
     */
    private fun findWrittenPages(from: Int = 0) {
        if (isFinishing || isDestroyed) return
        val askedUnder = numbering
        session.runOnDocument { pdf ->
            val started = SystemClock.uptimeMillis()
            val count = pdf.pageCount
            val found = ArrayList<Int>()
            var next = from
            while (next < count && (next == from || SystemClock.uptimeMillis() - started < READ_CHUNK_MS)) {
                if (pdf.hasOwnItems(next)) found += next
                next++
            }
            runOnUiThread {
                if (askedUnder != numbering) return@runOnUiThread // the renumbering asks again
                writtenPages += found
                if (next < count) return@runOnUiThread findWrittenPages(next)
                Log.i(TAG, "written pages n=${writtenPages.size} of $count")
                showProgressIfSafe()
            }
        }
    }

    /** [changed] pages may have gained or lost their writing (an erase can empty one): asked again, for their ticks. */
    private fun recheckWritten(changed: Set<Int>) {
        val askedUnder = numbering
        session.runOnDocument { pdf ->
            val now = changed.filter { it in 0 until pdf.pageCount }.associateWith { pdf.hasOwnItems(it) }
            runOnUiThread {
                if (askedUnder != numbering) return@runOnUiThread // old numbers: the renumbering asked again
                now.forEach { (page, has) -> if (has) writtenPages += page else writtenPages -= page }
                showProgressIfSafe()
            }
        }
    }

    /** UI thread: changes have reached the PDF on [changed] pages. */
    private fun pagesChanged(changed: Set<Int>) {
        // Not after a plain pen stroke (write() gave its page a tick already): this comes after
        // every stroke, and asking the worker each time would be work for nothing.
        changed.filter { it in redrawWhenChanged }.toSet().takeIf { it.isNotEmpty() }?.let(::recheckWritten)
        // Redrawn the usual way: once rendered, onPageShown shows it without fast-ink.
        changed.forEach { if (redrawWhenChanged.remove(it)) pages.pageChanged(it) }
        val target = goToWhenChanged
        if (target !in changed) return
        goToWhenChanged = NO_PAGE
        // An undo made just before a page change: no turn now, the renumbering shows its own page.
        if (pageChangeUnderWay) return
        Log.i(TAG, "go to page ${target + 1}: the undo or redo changed it")
        goToPage(target)
    }

    private fun turn(forward: Boolean) {
        if (pageChangeUnderWay) return
        Log.i(TAG, "turn forward=$forward")
        val here = pages.viewport?.page ?: return
        // Pressed again while an earlier press waits for its page to be read: one further.
        val from = if (turnWaiting != NO_PAGE) turnWaiting else here
        val to = if (forward) from + 1 else from - 1
        if (to !in 0 until pageCount) return
        turnWaiting = to
        turnNow(waited = false)
    }

    /**
     * Turns to [turnWaiting], page by page as if each had been pressed for, once every page on the
     * way has been read ([pagesRead] calls this again). Nearly always that's at once. If it
     * [waited], the owner may have started something since: then not before that's over, or in the background.
     */
    private fun turnNow(waited: Boolean) {
        val to = turnWaiting
        val here = pages.viewport?.page ?: return
        if (to == NO_PAGE) return
        geometry.firstUnreadBetween(here, to)?.let {
            if (!waited) forgetJump() // the latest of the two asked for is the one that counts
            return readAround(it)
        }
        handler.removeCallbacks(turnWhenIdle)
        if (waited) {
            if (!resumed) return // onResume tries again
            if (busy()) {
                handler.postDelayed(turnWhenIdle, SHOW_PAUSE_MS)
                return
            }
        }
        turnWaiting = NO_PAGE
        var turned = false
        repeat(abs(to - here)) { turned = pages.turn(forward = to > here) || turned }
        if (turned) showTurnedPage()
    }

    /** The pen or fingers are on the page, a window is over it, or pages are being renumbered: the page mustn't change by itself. */
    private fun busy() = nibDown || fingerGesture || dialogOpen || pageChangeUnderWay

    /**
     * Shows the page just turned to. Still zoomed in (PageView.keepZoom), its sharp patch is
     * on its way: the refresh waits for it, as after a pinch ([heldCleanRefresh]), so the turn
     * ends in one panel update with the text sharp, not two.
     */
    private fun showTurnedPage() {
        if (!pages.sharpPatchComing || pen.isWriting) return showWithoutFastInk()
        Log.i(TAG, "show: pause fast-ink, refresh held for the sharp patch")
        showPending = false
        eraseSettle.shown()
        handler.removeCallbacks(retryShow)
        pausePenAndRedraw()
        // As in showWithoutFastInk: the screen takes the pen for the pause, so a stroke begun in it is kept.
        pages.penHandler = screenPen
        handler.removeCallbacks(resumeFastInk)
        handler.removeCallbacks(heldCleanRefresh)
        cleanRefreshHeld = true
        handler.postDelayed(heldCleanRefresh, PATCH_WAIT_MS)
    }

    /** Holding ‹ or ›: the first or the last page, with one refresh. Not while the pen is down: the stroke would land on the new page. */
    private fun goToEnd(first: Boolean) {
        if (!documentShown || nibDown || pageChangeUnderWay) return
        val target = if (first) 0 else pageCount - 1
        if (pages.viewport?.page == target) return
        Log.i(TAG, "held arrow: go to page ${target + 1}")
        goToPage(target)
    }

    /** The Fit button: the whole page again, with one refresh. */
    private fun fitPage() {
        if (nibDown) return
        Log.i(TAG, "fit")
        if (pages.fitPage()) showWithoutFastInk()
    }

    /**
     * The screen ignores normal drawing while fast-ink is on, so a new page needs fast-ink
     * paused for a moment to appear. Never while the pen is down: that would cut the stroke.
     */
    private fun showWithoutFastInk(resumeInk: Boolean = true) {
        if (pen.isWriting) {
            Log.i(TAG, "show skipped: pen is down")
            showPending = true
            eraseSettle.otherChange()
            // The pen may have lifted while this was being decided, too late for its lift to see it.
            if (!pen.isWriting) retryShowWhenIdle()
            return
        }
        showPending = false
        eraseSettle.shown()
        handler.removeCallbacks(retryShow)
        Log.i(TAG, "show: pause fast-ink")
        // As pausePenAndRedraw, with the panel update chosen for a new look of the page.
        pen.pause()
        showProgressIfSafe() // a tick held back while fast-ink was on
        PanelRefresh.gentle(pages)
        // While fast-ink is paused Onyx doesn't follow the pen. With the pen or highlighter
        // chosen nothing else did either, so a stroke begun in this short pause (erase a word,
        // carry straight on writing) was lost or cut. The screen takes the pen for the pause:
        // it traces such a stroke and records it as ink, and resumeFastInk waits for its lift.
        pages.penHandler = screenPen
        handler.removeCallbacks(resumeFastInk)
        if (resumeInk) handler.postDelayed(resumeFastInk, SHOW_PAUSE_MS)
    }

    /**
     * Shows a page picture that has just arrived, unless a run of erases is still going
     * ([EraseSettle]): then once the eraser rests. Each show pauses fast-ink and flashes, and
     * five erases in six seconds were five flashes. The wait goes through [retryShow], so a
     * stroke begun meanwhile puts it off until the pen has lifted and rested, as for any show.
     */
    private fun showAfterErasing() {
        val now = SystemClock.uptimeMillis()
        var wait = eraseSettle.waitMs(now, eraserHeld())
        // The eraser rests, but the page isn't drawn without the last strokes yet: shown now, they'd
        // come back for a moment and take a second refresh to go.
        if (wait <= 0 && eraseSettle.running && !erasedPageReady() && !eraseSettle.overdue(now)) wait = EraseSettle.CHECK_MS
        if (wait <= 0) return showErased()
        showPending = true
        handler.removeCallbacks(retryShow)
        handler.postDelayed(retryShow, wait)
    }

    /** The page view's own picture has every erase in it, and every stroke written since. UI thread. */
    private fun erasedPageReady(): Boolean =
        pages.viewport?.page !in redrawWhenChanged && pages.pictureUpToDate() && !pages.hasUndrawnStrokes

    /**
     * Shows the page after a run of erases by refreshing only the area it touched, as Find does
     * between two hits on a page ([refreshFind]). The whole page is refreshed instead whenever that
     * might not be enough: no run, something else to show as well, or a picture that never came.
     */
    private fun showErased() {
        // Nor before a stroke just lifted has been handed over: a pause then could lose it.
        if (nibDown || pen.strokeComing) {
            showPending = true
            // As in showWithoutFastInk: the lift may have come too soon to see this.
            if (!pen.isWriting) retryShowWhenIdle()
            return
        }
        val dirty = if (erasedPageReady() && !cleanRefreshHeld && !findFirstShowPending && jumpWaiting == NO_PAGE) erasedOnScreen() else null
        if (dirty == null) return showWithoutFastInk()
        showPending = false
        eraseSettle.shown()
        handler.removeCallbacks(retryShow)
        Log.i(TAG, "show: pause fast-ink, refresh what was erased $dirty")
        pen.pause()
        PanelRefresh.area(pages, dirty)
        pages.penHandler = screenPen // as in showWithoutFastInk: a stroke begun in the pause is kept
        resumeFastInkSoon()
    }

    /** Where the run of erases is on screen, at today's zoom and place; null if it can't be told, or needs the whole page. */
    private fun erasedOnScreen(): Rect? {
        val page = pages.viewport?.page ?: return null
        if (!geometry.knows(page)) return null
        val area = eraseSettle.areaOn(page) ?: return null
        return pages.hitScreenRect(listOf(area.mapped(pdfToDisplay[page])))
    }

    /** Any thread. Starts (or restarts) the wait before a skipped show runs. */
    private fun retryShowWhenIdle() {
        handler.removeCallbacks(retryShow)
        handler.postDelayed(retryShow, SHOW_RETRY_IDLE_MS)
    }

    /**
     * Pausing fast-ink hands the screen back to normal drawing, which shows the page view's
     * last picture. That picture is from before the latest strokes: the page view doesn't
     * draw itself for a new stroke while fast-ink is on ([write]), and the screen ignores normal
     * drawing then anyway. So draw it again right away, with the strokes. Everything that
     * pauses fast-ink comes through here or redraws the page view itself.
     */
    private fun pausePenAndRedraw() {
        eraseSettle.otherChange()
        pen.pause()
        pages.invalidate()
        showProgressIfSafe() // a tick held back while fast-ink was on
    }

    private fun tapInkTool(tool: Tool) {
        if (tool != toolState.chosen || toolState.hasSelection || toolState.pasteArmed) {
            choose(tool)
            return
        }
        if (nibDown || dialogOpen || pageChangeUnderWay) return
        val kind = if (tool == Tool.PEN) StrokeKind.PEN else StrokeKind.HIGHLIGHTER
        windowOpened()
        showStylePopup(this, toolButtons.getValue(tool), kind, toolState.sizeFor(kind), toolState.colourFor(kind),
            onDismiss = { windowClosed() },
        ) { size, colour ->
            if (tool == Tool.PEN) {
                toolState.penSize = size
                toolState.penColour = colour
                readingPrefs.penSize = size
                readingPrefs.penColour = colour
            } else {
                toolState.highlighterSize = size
                toolState.highlighterColour = colour
                readingPrefs.highlighterSize = size
                readingPrefs.highlighterColour = colour
            }
            toolChosen()
        }
    }

    /** Choosing a tool lets go of the selection and cancels an armed paste. */
    private fun choose(newTool: Tool) {
        if (toolState.hasSelection) letGo()
        toolState.pasteArmed = false
        toolState.chosen = newTool
        toolChosen()
    }

    /** The strip, the live line and the pen's next stroke follow [ToolState.chosen]. */
    private fun toolChosen() {
        publishPenChoice()
        toolStateChanged()
    }

    /**
     * The chosen tool picked out, and Paste black once there's something to paste (grey before),
     * picked out while armed. Holding a pen button doesn't change it: showing that would flash the screen
     * at every press (owner's choice, 2026-11-10). Returns whether anything changed.
     */
    private fun updateStrip(): Boolean {
        val shown = toolState.chosen
        var changed = toolButtons.any { (tool, button) -> button.isSelected != (tool == shown) } ||
            pasteButton.isEnabled != toolState.showPaste || pasteButton.isSelected != toolState.pasteArmed
        toolButtons.forEach { (tool, button) ->
            button.isSelected = tool == shown
            if (tool == Tool.PEN || tool == Tool.HIGHLIGHTER) {
                val kind = if (tool == Tool.PEN) StrokeKind.PEN else StrokeKind.HIGHLIGHTER
                val colour = toolState.colourFor(kind)
                val accent = colour?.let { 0xff000000.toInt() or it }
                if (accent != button.accentColour) {
                    button.accentColour = accent
                    changed = true
                }
                val label = if (tool == Tool.PEN) "Pen" else "Highlighter"
                val swatch = StrokePresets.swatchName(kind, colour).lowercase()
                val description = "$label, $swatch, ${toolState.sizeFor(kind).label.lowercase()}"
                if (button.contentDescription != description) button.contentDescription = description
            }
        }
        pasteButton.isEnabled = toolState.showPaste
        pasteButton.isSelected = toolState.pasteArmed
        return changed
    }

    /**
     * The screen ignores normal drawing while fast-ink is on, so a strip that [changed] then
     * is put on the panel by itself, with one quick flash (owner-tested). No pause: a stroke
     * begun in a pause gets no live line. With fast-ink off it's on screen already.
     */
    private fun showStripChange(changed: Boolean) {
        if (changed && fastInkWanted()) {
            Log.i(TAG, "strip shown alone")
            pen.showAlone(stripView)
        }
    }

    /** Full screen while writing: the status bar comes back for a moment with a swipe down from the top. */
    private fun hideStatusBar() {
        window.insetsController?.let {
            it.hide(android.view.WindowInsets.Type.statusBars())
            it.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /**
     * Onyx's live line for the tool the pen would get now: grey from the first point for a
     * lasso drawn with button 1. Ink is as wide as the saved ink will be, at this zoom.
     */
    private fun updatePenWidth() {
        val v = pages.viewport
        pen.setLiveLine(toolState.liveStroke(penChoice.tool), v?.pxPerPt() ?: 1f)
    }

    /** ← in the strip. Leaving is timed from here or the back key (the "leave:" logs). */
    private fun leave() {
        Log.i(TAG, "leave: back")
        finish()
    }

    /**
     * The volume buttons turn the page (owner, 2026-11-10): down for the next page, up for the
     * previous one; Page Down and Up too, as a clip-on page turner sends. Held down, a key
     * repeats; only the first press turns. Not while the pen is writing: the stroke would land
     * on the new page.
     */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        val forward = when (keyCode) {
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent.KEYCODE_PAGE_DOWN -> true
            android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent.KEYCODE_PAGE_UP -> false
            else -> return super.onKeyDown(keyCode, event)
        }
        if (event.repeatCount == 0 && documentShown && !nibDown) turn(forward)
        return true // taken, so the system's volume panel doesn't open over the page
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        keyCode in PAGE_KEYS || super.onKeyUp(keyCode, event)

    @Deprecated("Logged for the leave timings; then the usual back.")
    override fun onBackPressed() {
        // A selection goes first, as a tap outside it would: Back again closes Find or leaves.
        if (toolState.hasSelection) {
            letGoOfAll()
            return
        }
        if (find != null) {
            closeFindWhenIdle()
            return
        }
        Log.i(TAG, "leave: back")
        @Suppress("DEPRECATION") super.onBackPressed()
    }

    /** Logged only, to learn which other windows (shade, menus) take focus from the page. */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        Log.i(TAG, "focus=$hasFocus fast-ink=${pen.drawsInk} dialog=$dialogOpen")
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        val start = SystemClock.uptimeMillis()
        handler.removeCallbacks(jumpNow)
        handler.removeCallbacks(turnWhenIdle)
        handler.removeCallbacks(offerWhenIdle)
        // Nothing may turn fast-ink back on in the background; onResume starts it afresh.
        handler.removeCallbacks(retryShow)
        handler.removeCallbacks(resumeFastInk)
        handler.removeCallbacks(heldCleanRefresh) // it would resume fast-ink after its refresh
        cleanRefreshHeld = false
        // A reload still waiting for the pen: coming back looks at the file again (onResume).
        handler.removeCallbacks(retryReload)
        reloadWanted = false
        pages.cancelHoverErase()
        pen.off()
        // The page view's picture may lack the latest strokes ([write]). The screen can stay
        // in view after this (the tablet going to sleep, another window on top), so draw them.
        pages.invalidate()
        val penOff = SystemClock.uptimeMillis()
        pages.viewport?.let { lastPages.set(path, it.page, pageCount) }
        storeContinuePicture()
        // Going to the background or leaving: save now, not in a few seconds (spec §7.2).
        session.saveNow()
        val end = SystemClock.uptimeMillis()
        Log.i(TAG, "${if (isFinishing) "leave: " else ""}pause ms=${end - start} pen-off=${penOff - start} save-request=${end - penOff}")
    }

    /**
     * The library's Continue row shows the page being left, with its ink: drawn small here, on
     * the document's worker, where the PDF is open anyway, so leaving waits for nothing. In the
     * page's true colours (no contrast step), like a thumbnail.
     */
    private fun storeContinuePicture() {
        val page = pages.viewport?.page ?: return
        val pdfFile = File(path)
        val picture = ContinuePicture(cacheDir, LibraryPrefs(this))
        session.runOnDocument { pdf ->
            try {
                val bitmap = (pdf as PdfFile).render(page, CONTINUE_WIDTH_PX, smoothInk = true)
                bitmap.setHasAlpha(false) // so it's read back at 16-bit
                val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                bitmap.recycle()
                picture.store(pdfFile, png)
            } catch (e: Throwable) {
                Log.w(TAG, "the Continue picture couldn't be made", e) // the row then shows the name alone
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (::pages.isInitialized) pages.trimMemory()
    }

    override fun onDestroy() {
        super.onDestroy()
        val start = SystemClock.uptimeMillis()
        handler.removeCallbacksAndMessages(null)
        if (::pages.isInitialized) pages.release()
        // onPause has done this already; once more in case anything turned the pen on since.
        if (::pen.isInitialized) pen.off()
        if (::session.isInitialized) session.close()
        Log.i(TAG, "leave: destroy ms=${SystemClock.uptimeMillis() - start}")
    }

    /**
     * A page gained or lost its tick on the progress line. The line is only redrawn now if
     * the panel is showing the app's drawing anyway (fast-ink off): with fast-ink on, any
     * redraw is a refresh of the whole screen, and a tick isn't worth one while the owner
     * writes or erases. Otherwise it's drawn with the next page turn, zoom or show.
     */
    private fun showProgressIfSafe() {
        if (pen.drawsInk) return
        val v = pages.viewport ?: return
        progressRule.show(v.page, pageCount, writtenPages)
    }

    private fun updateIndicator() {
        val v = pages.viewport ?: return
        progressRule.show(v.page, pageCount, writtenPages)
        // Only when it changed: setting a text, even the same one, draws it again, and a
        // redraw of anything while fast-ink is on is a refresh of the whole screen.
        val shown = "${v.page + 1} / $pageCount"
        if (indicator.text.toString() != shown) indicator.text = shown
        indicator.contentDescription = "Page ${v.page + 1} of $pageCount. Tap to go to a page."
        previousButton.isEnabled = v.page > 0
        // On the last page, + adds a page. It only changes at a page turn or a renumbering,
        // each shown without fast-ink: a strip redraw with fast-ink on refreshes the screen.
        val last = v.page == pageCount - 1
        nextButton.glyph = if (last) Glyph.ADD_PAGE else Glyph.NEXT
        nextButton.contentDescription = if (last) ADD_DESCRIPTION else NEXT_DESCRIPTION
        fitButton.isEnabled = v.zoom > 1.05f
    }

    private fun show(event: SessionEvent) {
        // The last save lands after the screen is left, so events still come once it's closing
        // or closed. Messages are still shown then: a failed save must never be silent. But
        // nothing touches the screen any more, and a question shown on a closed screen crashes.
        val needsTheScreen = event is SessionEvent.NeedsRepairDecision || event is SessionEvent.InkRedrawn ||
            event is SessionEvent.PageChanged || event is SessionEvent.HistoryChanged || event is SessionEvent.PagesRenumbered ||
            event is SessionEvent.Reloaded || event is SessionEvent.ChangedElsewhere
        if (needsTheScreen && (isFinishing || isDestroyed)) return
        when (event) {
            SessionEvent.Saved -> {
                // Saving is silent when it works. It also ends what a failed save or a full
                // tablet put in the strip; a change that couldn't be written stays to the end.
                failedSaves = 0
                if (!writingStopped) setNotSaving(null)
            }
            is SessionEvent.SaveFailed -> {
                toast("Couldn't save: ${event.message}. Your writing is kept safe and will be saved again.")
                // Once can be a passing thing, and the message says so. Twice running is a
                // state the owner should be able to see for as long as it lasts.
                if (++failedSaves >= 2) {
                    setNotSaving("Saving keeps failing: ${event.message}.\n\nYour writing is kept safe in the app, and saving is tried again every half minute.")
                }
            }
            SessionEvent.JournalFailed -> {
                toast("Storage is full: writing can't be kept safe until there's room.")
                setNotSaving("The tablet's own storage is full, so new writing can't be kept safe against a crash until there's room.\n\nIt is still saved into the file as you go.")
            }
            SessionEvent.WritingStopped -> {
                toast("A change couldn't be written into this file, so it isn't being saved into. Your writing is kept safe in the app.")
                writingStopped = true
                setNotSaving("A change couldn't be written into this file, so it isn't being saved into.\n\nEverything you've written is kept safe in the app. Close the file and open it again to bring it back.")
            }
            SessionEvent.ChangedElsewhere -> if (!reloadWanted) {
                reloadWanted = true
                holdForReload()
            }
            SessionEvent.Reloaded -> {
                reloadWanted = false
                toast("This file was changed elsewhere. This is the new version.")
                // Its pages may be other pages now: everything is laid out again, as after a page is added.
                pagesRenumbered(pages.viewport?.page ?: 0)
            }
            SessionEvent.NotReloaded -> {
                reloadWanted = false
                releasePageChangeHold()
            }
            SessionEvent.NeedsRepairDecision -> askAboutRepair()
            is SessionEvent.Replayed -> toast("Recovered ${event.count} change(s) that hadn't been saved.")
            // A page that turned has a new size and place on screen: lay the pages out again first.
            is SessionEvent.InkRedrawn -> {
                eraseSettle.otherChange()
                pages.pageChanged(event.page) // drawn again if it's showing
            }
            is SessionEvent.PageChanged -> if (event.rotated) {
                closeFind(refresh = false)
                layOutTurned(event.pages) { pagesChanged(event.pages) }
            } else pagesChanged(event.pages)
            is SessionEvent.HistoryChanged -> {
                undoButton.isEnabled = event.canUndo
                redoButton.isEnabled = event.canRedo
            }
            is SessionEvent.PagesRenumbered -> pagesRenumbered(event.showPage)
            is SessionEvent.PageNotChanged -> {
                toast(event.message)
                releasePageChangeHold()
            }
            is SessionEvent.EarlierWritingKept -> toast("Unsaved writing from before this file changed was kept safe.")
            is SessionEvent.SavedToCopy -> {
                // The session writes into the copy from here on, so the copy is what "Continue"
                // and the remembered page must follow, not the original.
                path = event.copy.path
                pages.viewport?.let { lastPages.set(path, it.page, pageCount) }
                LibraryPrefs(this).lastOpened = event.copy
                val name = event.copy.nameWithoutExtension
                val aside = if (event.notPlaced > 0) " ${event.notPlaced} change(s) were on pages it no longer has, and are kept aside." else ""
                toast(
                    when (event.why) {
                        CopyReason.DAMAGED -> "Saved to ${event.copy.name}."
                        CopyReason.CHANGED_WHILE_OPEN -> "This file was changed elsewhere. Both are kept: your writing continues in \"$name\"."
                        CopyReason.RESCUED -> "This file was changed elsewhere before your last writing was saved. That writing is in \"$name\", now open.$aside"
                    },
                )
                // The strip's name follows, on the panel too, unless the screen is closing.
                if (!isFinishing && !isDestroyed) {
                    failedSaves = 0
                    if (!writingStopped) notSaving = null
                    showFileName()
                }
            }
            is SessionEvent.OpenFailed -> {
                // Said plainly that it can't be opened: not the silent failure LaunchOpen guards against.
                LibraryPrefs(this).let { if (it.launchOpenUnfinished) it.launchOpenUnfinished = false }
                toast(event.message)
                finish()
            }
        }
    }

    /**
     * UI thread. Writing isn't reaching a file, for the reason [why] (null: it is again). While
     * it lasts, the strip says "Not saved" where the file's name is, and a tap there says why:
     * a toast alone is gone in seconds, and the owner could write on for an hour unaware.
     */
    private fun setNotSaving(why: String?) {
        if (isFinishing || isDestroyed) return
        val was = notSaving
        notSaving = why
        // Only the first reason and the end change the strip: each change is a flash while fast-ink is on.
        if ((was == null) != (why == null)) showFileName()
    }

    /** The strip's name: the open file's, or the "Not saved" mark. Put on the panel at once, with fast-ink on too. */
    private fun showFileName() {
        val notSaved = notSaving != null
        fileName.text = if (notSaved) "Not saved · tap" else File(path).nameWithoutExtension
        fileName.setTextColor(if (notSaved) Color.BLACK else LibraryLook.GRAPHITE)
        fileName.typeface = if (notSaved) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
        showStripChange(true)
    }

    /** A tap on "Not saved": why, in full. Nothing happens on a tap on the file's name. */
    private fun explainNotSaving() {
        val why = notSaving ?: return
        if (dialogOpen || nibDown) return
        val dialog = AlertDialog.Builder(this)
            .setTitle("Not saved")
            .setMessage(why)
            .setPositiveButton("OK", null)
            .create()
        windowOpened()
        dialog.setOnDismissListener { windowClosed() }
        dialog.show()
    }

    /** Spec §7.3: a repaired file is never written to until the owner chooses. */
    private fun askAboutRepair() {
        val dialog = AlertDialog.Builder(this)
            .setTitle("This file was damaged")
            .setMessage("It was repaired when it opened. Saving into it would replace the original with the repaired version.")
            .setPositiveButton("Save into this file") { _, _ -> session.saveIntoRepairedFile() }
            .setNegativeButton("Save my writing to a copy") { _, _ -> session.saveRepairedToCopy() }
            .setCancelable(false)
            .create()
        // Fast-ink off as for any window: pen taps on its buttons would also mark the page underneath.
        windowOpened()
        dialog.setOnDismissListener { windowClosed() }
        dialog.show()
    }

    /** With the app's context, not the screen's: a message can come after the screen has closed (see [show]). */
    private fun toast(text: String, length: Int = Toast.LENGTH_LONG) = Toast.makeText(applicationContext, text, length).show()

    /** After a copy or snip: how to paste the first few times, then just "Copied." (UI review, decision 6). */
    private fun showCopied() {
        val shown = readingPrefs.copyHintsShown
        toast(copyMessage(shown), if (shown < COPY_HINTS) Toast.LENGTH_LONG else Toast.LENGTH_SHORT)
        if (shown < COPY_HINTS) readingPrefs.copyHintsShown = shown + 1
    }

    companion object {
        const val EXTRA_PATH = "path"
        private const val STATE_PATH = "path"

        /**
         * + ignores a tap this soon after the last page arrives. A quick double tap on › at the
         * page before it turns to the last page, and its second tap lands on + before the panel
         * has even shown it: without this, a page nobody asked for is added and saved, and the
         * undo list emptied. ⋯'s "Add a dotted page" item isn't held up.
         */
        private const val ADD_TAP_GUARD_MS = 600L

        /** What › and, on the last page, + say they do. */
        private const val NEXT_DESCRIPTION = "Next page. Hold for the last page."
        private const val ADD_DESCRIPTION = "Add a dotted page after this one"

        /** The ⋯ menu's groups: what changes the PDF, then what changes only the screen. */
        private const val ROTATE_GROUP = 1
        private const val LOOK_GROUP = 2
        private val PAGE_KEYS = setOf(
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_UP,
            android.view.KeyEvent.KEYCODE_PAGE_DOWN, android.view.KeyEvent.KEYCODE_PAGE_UP,
        )
        private const val NO_PAGE = -1
        const val SHOW_PAUSE_MS = 150L
        const val JUMP_WAIT_MS = 300L
        const val FIRST_ANSWER_WAIT_MS = 200L

        /** The rest of the pages are read this long after a layout at the latest, picture or not (see restWaiting). */
        private const val REST_WAIT_MS = 1500L

        /** One stretch of reading pages in the background: at most this many, and none begun after this long, so nothing waits long behind it. */
        private const val READ_CHUNK_PAGES = 16
        private const val READ_CHUNK_MS = 30L

        /** How long the pen must rest before a show skipped while writing is tried again. */
        const val SHOW_RETRY_IDLE_MS = 500L

        /** How soon a reload waiting for the pen to lift, or the fingers to stop, tries again. */
        const val RELOAD_RETRY_MS = 300L

        /** No hover or touch from the pen for this long: it has left the screen's range (hover events come many times a second). */
        const val PEN_GONE_MS = 300L

        /** How wide a page is drawn to find its printed area (Trim margins): small, so it's quick. */
        private const val MEASURE_WIDTH_PX = 200

        /** How wide the Continue row's picture of the page is made: as wide as a thumbnail. */
        private const val CONTINUE_WIDTH_PX = 300

        /** Snips (plan decision 9): 2 pixels per point, at most 2000 pixels on the long side. */
        const val SNIP_PX_PER_PT = 2f
        const val SNIP_MAX_PX = 2000f

        /** The refresh after a zoom (REGAL) takes about this long; the pen comes back after it. The owner found the wait fine (2026-11-10). */
        const val CLEAN_REFRESH_MS = 450L

        /** How long the clean refresh after a zoom waits for the sharp patch (see heldCleanRefresh). */
        const val PATCH_WAIT_MS = 300L
        private const val TAG = "Notes"
    }
}

/** [penMapping]: the page on show, screen pixels to its PDF space, and the page numbering both were laid out under. */
private data class PenMapping(val page: Int, val screenToPdf: Affine, val numbering: Int)
