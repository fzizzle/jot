package com.fzizzle.epapernotes.doc

import com.fzizzle.epapernotes.geometry.Pt
import com.fzizzle.epapernotes.ink.ImageItem
import com.fzizzle.epapernotes.ink.InkItem
import com.fzizzle.epapernotes.ink.Item
import com.fzizzle.epapernotes.ink.ItemIds
import com.fzizzle.epapernotes.ink.Stroke
import com.fzizzle.epapernotes.storage.CopyNames
import com.fzizzle.epapernotes.storage.FileIdentity
import com.fzizzle.epapernotes.storage.SafeSave
import com.fzizzle.epapernotes.tools.Eraser
import com.fzizzle.epapernotes.tools.Lasso
import com.fzizzle.epapernotes.tools.TapSelect
import com.fzizzle.epapernotes.ink.Box
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor

/**
 * One open document, and the rules that keep its writing safe (spec §7.2, §7.3):
 *
 * - Every change (a stroke, an erase, a move, an undo...) is handed to the journal's writer
 *   ([JournalWriter]) before [record] returns, and written and synced at once on that thread.
 *   So it survives a crash from a moment after the pen lifts: one sync, or two if one was
 *   under way. Until then it's in memory only. That is the price of the pen and the screen
 *   never waiting for the storage chip.
 * - If the journal can't be written (a full tablet), the change is still kept: in memory, and
 *   saved to the PDF at once. The owner is told that writing isn't safe from a crash for now.
 * - The PDF is saved in the background a few seconds after the pen stops, and at once when
 *   the owner leaves the document or the app goes to the background.
 * - A save never writes over a file that something else has changed, or over a damaged file
 *   the owner hasn't decided about. A changed file is left as it is, and the writing goes
 *   into a "(my edits …)" copy beside it, which the session then continues in (spec §7.4); a
 *   damaged one waits in the journal for the owner's answer. "Changed" means its contents: a
 *   file whose date alone is different is the same file. The contents are checked as the very
 *   last thing before the new PDF is moved into place, since writing it can take seconds.
 * - The journal is only emptied after a save has succeeded, and changes that arrived during
 *   that save are written back into it. Just before the new PDF is swapped in, the journal
 *   notes what it looks like, so a kill between the two is understood on the next open.
 * - Undo and redo cover this session's changes. The history is in memory only; an undo is
 *   just one more change, journaled and saved like any other.
 * - A file has one owner at a time ([OpenSessions]): a new session waits until the previous
 *   one has finished saving and closed, and only then touches the file or its journal. If that
 *   takes too long it doesn't open at all, and says so. Leaving a document and opening it
 *   again at once starts a new session while the old one may still be saving its last changes,
 *   and without this the two would trip over each other's saves. A "(my edits …)" copy is
 *   owned from before it exists. (Turning the tablet starts no new session: the writing screen
 *   handles the turn itself, see configChanges in the manifest, so its session carries on.)
 *
 * Threads: [addStroke] runs on the pen's thread, [undo] and [redo] on the screen's, and
 * [record] on any. Everything that touches the PDF runs on the [scheduler]'s single worker
 * thread. The unsaved changes and the history are shared, so they're guarded by [lock], and
 * the journal is told of each change with [lock] held, so its order is theirs. The pen and the
 * screen take [lock], so nothing may wait for the disk while holding it. Events arrive on the
 * worker thread.
 */
class DocumentSession(
    pdf: File,
    private val journalDir: File,
    private val open: (File) -> PdfPages,
    private val scheduler: Scheduler,
    private val events: (SessionEvent) -> Unit,
    private val clock: () -> LocalDateTime = LocalDateTime::now,
    /** How long to wait for an earlier session on this file to close. Tests shorten it. */
    private val previousSessionWaitMs: Long = PREVIOUS_SESSION_WAIT_MS,
    /** How a file's identity is read: the whole file, every time. Tests count the reads. */
    private val identityOf: (File) -> FileIdentity = FileIdentity::of,
    /** Where the journal is written: a thread of its own if null. Tests write it straight away, or when they say. */
    journalExecutor: Executor? = null,
) {
    /** The file being written into. It becomes the copy after a "save to a copy". */
    @Volatile var file: File = pdf
        private set

    private val lock = Any()

    /** Does the journal's work, in order and off this session's threads. */
    private val journal = ChangeJournal.forDocument(journalDir, pdf).let {
        if (journalExecutor == null) JournalWriter(it, onAppendFailed = ::journalFailed)
        else JournalWriter(it, journalExecutor, ::journalFailed)
    }

    // Guarded by lock: the changes that aren't in a saved PDF yet, which are the ones the
    // journal holds, and this session's history: changes to undo (newest last) and undone
    // ones to redo.
    private val unsaved = ArrayList<Change>()
    private val undoable = ArrayDeque<Change>()
    private val redoable = ArrayDeque<Change>()

    /** What becomes of a change recorded now. */
    private enum class Phase {
        /** Journaled and saved. Also while the session waits for its turn: [journalReady] holds changes back then. */
        OPEN,

        /** Nothing: another session owns the file, and this one never did. */
        REFUSED,

        /** Closed, the file let go: see [recordAfterClose]. */
        CLOSED,
    }

    private var phase = Phase.OPEN // guarded by lock

    /**
     * How many times this session has added or removed a page, so a request can say which page
     * numbers it was made with: the screen latches it when the pen lands. It goes up, and the
     * change's mapping is kept in [pageChanges], in the same locked step that moves `unsaved`
     * to the new numbers ([restartJournal]). Written under lock, on the worker; read anywhere.
     */
    @Volatile var pageNumbering = 0
        private set

    // Guarded by lock. Each page change of this session, as old page number to new (null: the
    // page is gone). Entry k takes a page number from numbering k to numbering k + 1.
    private val pageChanges = ArrayList<(Int) -> Int?>()

    /** Opened once the journal is ready, so no stroke can be written before its header. */
    private val journalReady = CountDownLatch(1)

    /** This session's hold on the file, and on each copy it goes on in (see [continueInCopy]), until it has closed. */
    private val claim = OpenSessions.Claim()
    private val gateKey = pdf.absolutePath

    // Worker thread only.
    private var pages: PdfPages? = null
    /**
     * How many pages the document on screen has, as the session knows it: taken when a PDF is
     * opened, and moved by the session's own page adds and removes. Never read from the open
     * PDF later, because a file overwritten in place under a PDF opened by path changes what
     * that PDF counts (findings log, 2026-11-16), and a copy of it would then match.
     */
    private var knownPageCount = 0
    private var applied = 0 // how many of `unsaved` are in `pages`: always the first ones, in order
    private var applyFailed = false // the PDF no longer matches the journal, so it's never saved
    private var inkRedrawn = false // strokes were drawn again (redrawFaultyInk) since the last save: save even with nothing journaled
    private var inkPass = 0 // which pass of the ink redraw is the current one: a reload starts a new pass, and the old one stops
    private var known: FileIdentity? = null // the file as it was when opened or last saved
    private var repairDecided = false
    private var waitingForRepairDecision = false

    /** Opens the document, on the worker. Call once, before anything else. */
    fun start() {
        OpenSessions.queue(gateKey, claim)
        scheduler.post {
            try {
                // Wait for an earlier session on this file to finish its last save. If it
                // doesn't, the file and the journal are still that session's: hands off.
                if (!OpenSessions.awaitTurn(gateKey, claim, previousSessionWaitMs)) {
                    synchronized(lock) { phase = Phase.REFUSED }
                    System.err.println("DocumentSession: another session still has the file after $previousSessionWaitMs ms: not opened")
                    events(SessionEvent.OpenFailed("${file.name} is still open or being saved. Try again in a moment."))
                    return@post
                }
                openOnWorker()
            } catch (t: Throwable) {
                // Whatever went wrong (the journal couldn't be read or rewritten, memory ran
                // out), say so: otherwise the screen waits for a document that never comes.
                System.err.println("DocumentSession: opening failed: $t")
                events(SessionEvent.OpenFailed("${file.name} couldn't be opened."))
            } finally {
                journalReady.countDown()
            }
        }
    }

    private fun openOnWorker() {
        // A save that crashed can leave this file's temporary copy behind (spec §7.3). Only
        // this file's: another file's may be in the middle of being saved.
        SafeSave.tempFileFor(file).delete()

        // Timed in three parts, like a save: reading the whole file for its identity, the
        // journal, and MuPDF opening the PDF.
        val started = System.nanoTime()
        val identity = try {
            identityOf(file)
        } catch (e: Exception) {
            events(SessionEvent.OpenFailed("${file.name} couldn't be read."))
            return
        }

        val identityNs = System.nanoTime() - started
        val replay: List<Change>
        // Writing from an earlier session, drawn on a version of the file that has changed
        // since. It goes into a copy once the PDF is open ([rescueIntoCopy]).
        var earlier: List<Change>? = null
        // No lock: no change can be recorded before journalReady, so the journal is this task's.
        val old = journal.submit { it.read() }.await()
        val pending = old?.pendingSave
        fun startAt(base: FileIdentity, changes: List<Change>) = journal.submit { it.rewrite(base, changes) }.await()
        replay = when {
            // The journal was started on this very file (its date may differ: only the
            // contents count). Rewrite it anyway: a plan-2 (pnj1) journal becomes pnj2
            // with fixed item ids before anything new is appended, or the new lines would
            // be read back as plan-2 lines and dropped.
            old != null && old.base.sameContentAs(identity) -> {
                startAt(identity, old.changes)
                old.changes
            }
            // The app was killed in the middle of a save: the new PDF was swapped in, but
            // the journal never heard. The file is the one that save was writing, so it
            // already holds the first changes; only the ones after them are put back.
            old != null && pending != null && pending.result.sameContentAs(identity) -> {
                val rest = old.changes.drop(pending.count)
                startAt(identity, rest)
                rest
            }
            else -> {
                when {
                    old == null || old.changes.isEmpty() -> startAt(identity, emptyList())
                    // The app was killed while a page was added or removed: some of these
                    // changes may have page numbers the file doesn't go by. They're never
                    // put onto it or a copy of it, and never thrown away: set aside.
                    old.renumbering -> {
                        setAside()
                        startAt(identity, emptyList())
                    }
                    // Never put onto the new version, and never thrown away (spec §7.4).
                    // The journal stays as it is until the copy is safely saved.
                    else -> earlier = old.changes
                }
                emptyList()
            }
        }
        synchronized(lock) { unsaved.addAll(replay) }
        val toRescue = earlier
        // With writing to rescue, the journal isn't ready for new strokes until that's done.
        if (toRescue == null) journalReady.countDown()

        val journalNs = System.nanoTime() - started - identityNs
        val opened = try {
            open(file)
        } catch (e: Exception) {
            journalReady.countDown()
            events(SessionEvent.OpenFailed(e.message ?: "The file couldn't be opened."))
            return
        }
        val totalNs = System.nanoTime() - started
        System.err.println(
            "DocumentSession: open ms=${totalNs / 1_000_000} identity=${identityNs / 1_000_000} journal=${journalNs / 1_000_000} " +
                "pdf=${(totalNs - identityNs - journalNs) / 1_000_000}",
        )
        pages = opened
        knownPageCount = opened.pageCount
        known = identity
        if (toRescue != null) {
            try {
                rescueIntoCopy(opened, toRescue)
            } finally {
                journalReady.countDown()
            }
        }
        // Null only if the rescue had to open the file again and couldn't; the owner was told.
        val p = pages ?: return
        // The replayed changes, and any the pen has added since the journal opened.
        applyPending()
        checkRepair(p)
        scheduler.postDelayed(REDRAW_INK, REDRAW_INK_DELAY_MS) { redrawFaultyInkFrom(0) }
        if (replay.isNotEmpty() && !applyFailed) {
            events(SessionEvent.Replayed(replay.size))
            scheduleAutosave()
        }
    }

    /**
     * Worker thread only, while opening. The journal holds [earlier] writing that never reached
     * the PDF, and the file has changed since (spec §7.4). The version it was written on is
     * gone, so it's put onto the file as it is now, in memory only, and saved beside it as a
     * "(my edits …)" copy (owner's decision, 2026-11-13). The file itself is never written
     * into. The session then continues in the copy.
     *
     * A change on a page the file no longer has can't be placed: the journal is kept aside
     * for it, and the owner is told how many. If anything fails, the journal is set aside
     * whole and the file is opened plain, as before this existed.
     *
     * Two outcomes make no copy (owner's decision 4, 2026-11-16), and the file opens as it is:
     * - nothing can be placed: the journal is set aside, with its message;
     * - everything placeable is already in the file (it was saved, and the journal never heard):
     *   no message either, unless some changes were on pages the file lost, which are set aside.
     */
    private fun rescueIntoCopy(opened: PdfPages, earlier: List<Change>) {
        val placeable = earlier.filter { change -> change.pages.all { it in 0 until opened.pageCount } }
        val notPlaced = earlier.size - placeable.size
        // Nothing to put in a copy: no copy is made, and the open file is left as it is.
        if (placeable.isEmpty()) {
            setAside()
            startJournal()
            return
        }
        if (alreadyInTheFile(opened, placeable)) {
            // Changes on pages the file lost can't be placed: they stay in a kept journal.
            if (notPlaced > 0) setAside()
            startJournal()
            return
        }
        var keptAside = false
        try {
            placeable.forEach(opened::apply)
            // Kept aside before the copy is made: moving into the copy clears this journal.
            if (notPlaced > 0) setAside(copy = true)
            keptAside = notPlaced > 0
            continueInCopy(opened, CopyReason.RESCUED, notPlaced)
        } catch (e: Throwable) { // out of memory too
            System.err.println("DocumentSession: earlier writing couldn't be put into a copy: $e")
            // Already kept aside whole, and the journal hasn't changed since: once is enough.
            if (!keptAside) setAside()
            startJournal()
            // The open PDF may hold part of the writing: start again from the file.
            openAgainFromTheFile()
        }
    }

    /**
     * Worker thread only. Whether [changes] are all additions the file already holds, item for
     * item. A page that can't be read (an annotation MuPDF can't decode, memory running out)
     * counts as "not there": the copy is then made, and its own failure handling takes over.
     * Thrown on, it would fail the opening, and every opening after, the journal never changing.
     */
    private fun alreadyInTheFile(opened: PdfPages, changes: List<Change>): Boolean {
        if (changes.any { it !is AddItems }) return false
        val idsOnPage = mutableMapOf<Int, Set<String>>()
        return try {
            changes.all { change ->
                change as AddItems
                val ids = idsOnPage.getOrPut(change.page) { opened.items(change.page).map { it.id }.toSet() }
                change.items.all { it.id in ids }
            }
        } catch (t: Throwable) { // out of memory too
            System.err.println("DocumentSession: couldn't look for earlier writing in the file: $t")
            false
        }
    }

    /**
     * Strokes an earlier version saved with a faulty drawing (mirrored, or with holes at their
     * ends) are drawn again, and saved like an edit. It
     * starts a moment after opening, so the first page shows at once (owner's choice; about
     * 21 ms a stroke, 1.4 s for the test file), and goes at most [REDRAW_CHUNK] strokes per
     * task, each posting the next, so the screen's requests for pages, an erase, a lasso, an
     * autosave or [close] get in between (a full page could hold the worker for seconds). A
     * page on show is drawn again once all its strokes are fixed ([SessionEvent.InkRedrawn]).
     * A save in the middle keeps what's fixed so far; if the app stops before the last save,
     * the next opening simply finds the rest and does it. Worker thread only.
     *
     * Changes recorded meanwhile need no special care, whichever comes first on the worker. A
     * redraw changes only how a stroke is drawn (its /AP, /Rect and drawing version): never its id, its
     * recorded points, or its place in the page's list. Applying a change reads and writes
     * only those, so it does the same before or after a redraw: an erased or moved stroke
     * goes either way (redrawn first, it just cost a moment), and anything a change adds or
     * puts back is drawn the new way already. And a save in between holds whole strokes,
     * since each is redrawn within one task. So `applied`, and the ordering rule, are untouched.
     *
     * [redrawnHere] counts this page's strokes fixed by earlier chunks, for the one InkRedrawn.
     * [pass]: the [inkPass] this walk belongs to. A [reload] starts a new one on the new
     * version, and the old walk's next task then stops here, rather than going on alongside it.
     */
    private fun redrawFaultyInkFrom(page: Int, redrawnHere: Int = 0, pass: Int = inkPass) {
        if (pass != inkPass) return
        val p = pages ?: return // closed
        if (page >= p.pageCount) {
            if (inkRedrawn) scheduleAutosave()
            return
        }
        var redrawn = redrawnHere
        var more = false
        try {
            val chunk = p.redrawFaultyInk(page, REDRAW_CHUNK)
            if (chunk.redrawn > 0) inkRedrawn = true
            redrawn += chunk.redrawn
            more = chunk.more
        } catch (e: Exception) {
            // Never a reason to stop: the strokes just stay as they were.
            System.err.println("DocumentSession: redrawing ink on page $page failed: $e")
        }
        if (more) return scheduler.post { redrawFaultyInkFrom(page, redrawn, pass) }
        if (redrawn > 0) events(SessionEvent.InkRedrawn(page))
        scheduler.post { redrawFaultyInkFrom(page + 1, pass = pass) }
    }

    /**
     * A finished stroke, from the pen's thread. On its way into the journal when this returns
     * (see [record]). [numbering] is the [pageNumbering] the stroke's [page] was
     * read under, when the pen landed: a stroke handed over after a page change is moved to its
     * page's new number. Returns the change as recorded, with that number, or null if its page
     * was removed or the file isn't this session's any more.
     */
    fun addStroke(page: Int, stroke: Stroke, numbering: Int = pageNumbering): Change? =
        record(AddItems(page, listOf(InkItem(ItemIds.next(), stroke))), numbering)

    /**
     * A new change, from any thread, which never waits for the disk: when this returns the
     * change is in memory and handed to [journal], which is writing it. It reaches the PDF when
     * the worker gets to it. It can be undone, and it clears what could be redone. ([journalFailed]
     * has what happens when it can't be written.)
     *
     * The ordering rule: a change is appended to `unsaved`, handed to the journal, and posted to
     * the worker inside one `synchronized(lock)` block (see [commit]). So the order in the journal, in
     * `unsaved` and on the worker is always the same, even with the pen, the screen and the
     * worker recording at once, and `applied` says exactly which changes a save contains.
     * [erase] and [rotate] work out their change on the worker and then come through here like
     * anyone else: their change is applied after everything recorded before it.
     *
     * Returns the change as journaled, or null if it was empty and ignored. It can differ from
     * [change]: a plan-2 item gets a new id when moved (see [withFreshIds]), and a caller that
     * keeps hold of the moved items, like the selection, must use these.
     *
     * [numbering]: the [pageNumbering] the change's page numbers were read under. If pages have
     * been added or removed since, the change is moved to the new numbers here, under the lock,
     * so nothing can renumber in between; one on a page removed since has nowhere to go and
     * isn't recorded (null).
     */
    fun record(change: Change, numbering: Int = pageNumbering): Change? {
        journalReady.await()
        val fresh = withFreshIds(change)
        if (isEmpty(fresh)) return null
        val placed = synchronized(lock) {
            val placed = movedSince(fresh, numbering)
            if (placed == null) {
                System.err.println("DocumentSession: a change on page ${fresh.pages} came after its page was removed: not recorded")
                return null
            }
            when (phase) {
                Phase.OPEN -> Unit
                Phase.REFUSED -> return null
                Phase.CLOSED -> return if (recordAfterClose(placed)) placed else null
            }
            commit(placed) {
                undoable.addLast(placed)
                if (undoable.size > HISTORY_LIMIT) undoable.removeFirst()
                redoable.clear()
            }
            placed
        }
        scheduleAutosave()
        return placed
    }

    // Guarded by lock. The closing flush and all late callbacks share the session's claim.
    // Releasing it after the first write would let another session in ahead of the second.
    private var closingWrites = 0

    private fun closingWriteFinished() = synchronized(lock) {
        if (--closingWrites == 0) OpenSessions.releaseAll(claim)
    }

    /** Called with [lock] held. Reacquire the file only if no other session has taken it. */
    private fun recordAfterClose(change: Change): Boolean {
        if (!OpenSessions.tryClaim(file.absolutePath, claim)) {
            System.err.println("DocumentSession: a change came after closing, and the file is open again: not recorded")
            return false
        }
        closingWrites++
        journal.submit {
            // A moved or deleted file no longer has a journal header.
            if (it.file.exists()) it.append(change) else System.err.println("DocumentSession: a change came after its file was gone: lost")
        }.whenComplete { _, failure ->
            closingWriteFinished()
            if (failure != null) System.err.println("DocumentSession: a change that came after closing couldn't be journaled: $failure")
        }
        return true
    }

    /** Called with [lock] held. [change], made under [numbering], with the page numbers of now; null if one of its pages is gone. */
    private fun movedSince(change: Change, numbering: Int): Change? {
        var moved: Change? = change
        for (k in numbering.coerceIn(0, pageNumbering) until pageNumbering) moved = moved?.let { renumbered(it, pageChanges[k]) }
        if (moved !== change) System.err.println("DocumentSession: a change from before a page change moved from page ${change.pages} to ${moved?.pages}")
        return moved
    }

    /**
     * Takes back this session's last change, by recording its inverse. Returns that inverse,
     * or null if there was nothing to undo: the screen needs its pages, like [record]'s callers.
     */
    fun undo(): Change? {
        // No wait for the journal: a change to undo means it was ready long ago.
        val inverse = synchronized(lock) {
            if (phase != Phase.OPEN) return null
            val last = undoable.lastOrNull() ?: return null
            last.inverse().also {
                commit(it) {
                    undoable.removeLast()
                    redoable.addLast(last)
                }
            }
        }
        scheduleAutosave()
        return inverse
    }

    /** Puts back the last change [undo] took back, and returns it (null if there was none). */
    fun redo(): Change? {
        val next = synchronized(lock) {
            if (phase != Phase.OPEN) return null
            val next = redoable.lastOrNull() ?: return null
            next.also {
                commit(it) {
                    redoable.removeLast()
                    undoable.addLast(it)
                }
            }
        }
        scheduleAutosave()
        return next
    }

    /**
     * Called with [lock] held: the ordering rule. `unsaved` and the history, then the journal,
     * then the worker. None of it waits for the disk.
     */
    private fun commit(change: Change, updateHistory: () -> Unit) {
        unsaved.add(change)
        updateHistory()
        val history = SessionEvent.HistoryChanged(canUndo = undoable.isNotEmpty(), canRedo = redoable.isNotEmpty())
        journal.append(change)
        scheduler.post {
            applyPending()
            events(history)
        }
    }

    /**
     * From any thread: the journal couldn't be written (the tablet's own storage is full, most
     * likely). That doesn't stop the change, or the next ones: they're in memory like any other,
     * and the PDF is saved at once rather than in a few seconds, since until that save lands
     * memory is the only place they are. The owner is told if it's [news], not at every stroke.
     * When the session is closing, the worker takes nothing more: [close] sees to it then.
     */
    private fun journalFailed(news: Boolean) = scheduler.post {
        if (news) events(SessionEvent.JournalFailed)
        applyPending()
        save()
    }

    /**
     * Removes the items an eraser [trail] (PDF space) touches on [page]. [answer] gets the area
     * each one covered (PDF space), on the worker, before the [SessionEvent.PageChanged] the
     * removal brings: the screen needs to know whether to expect one, and where.
     *
     * [numbering]: the [pageNumbering] [page] was read under. If a page was added or removed
     * since, nothing is erased (no areas): a trail drawn on the old page isn't worth redoing on a
     * renumbered one. Checked on the worker, where page changes run, so it's exact.
     */
    fun erase(page: Int, trail: List<Pt>, numbering: Int = pageNumbering, answer: (removed: List<Box>) -> Unit = {}) {
        var removed = emptyList<Box>()
        onWorker("erase on page $page", then = { answer(removed) }) { p ->
            if (stale(numbering, "erase on page $page")) return@onWorker
            val hits = Eraser.hits(p.items(page), trail) // items() once: it's costly for snips
            if (hits.isNotEmpty()) record(RemoveItems(page, hits))
            removed = hits.map { it.box }
        }
    }

    /**
     * The items a lasso [loop] (PDF space) picks up on [page], given to [answer] on the worker.
     * Nothing, if a page was added or removed since [numbering], as for [erase].
     */
    fun select(page: Int, loop: List<Pt>, tapReachPt: Float? = null, numbering: Int = pageNumbering, answer: (List<Item>) -> Unit) {
        var found = emptyList<Item>()
        onWorker("select on page $page", then = { answer(found) }) { p ->
            if (stale(numbering, "select on page $page")) return@onWorker
            // A tap with the lasso (the screen says so by giving its reach) picks the one item
            // under it; a loop, everything inside.
            found = if (tapReachPt != null) TapSelect.pick(p.items(page), loop, tapReachPt) else Lasso.selects(p.items(page), loop)
        }
    }

    /** All of the app's items on [page], given to [answer] on the worker. */
    fun items(page: Int, answer: (List<Item>) -> Unit) {
        var found = emptyList<Item>()
        onWorker("items on page $page", then = { answer(found) }) { p -> found = p.items(page) }
    }

    /**
     * Puts a page of dotted paper after [page] and saves at once. Then
     * [SessionEvent.PagesRenumbered] shows the new page, or [SessionEvent.PageNotChanged] says
     * why it wasn't added. See [changePages].
     */
    fun addPageAfter(page: Int) = changePages(
        "added",
        page,
        pageCountChange = +1,
        newNumber = { if (it > page) it + 1 else it },
        change = { it.addDottedPage(page) },
        showPage = { page + 1 },
    )

    /**
     * Removes [page], with its ink, if it's one the app added, and saves at once. Then
     * [SessionEvent.PagesRenumbered] shows the page now in its place (the one before, if it was
     * the last), or [SessionEvent.PageNotChanged] says why it wasn't removed.
     */
    fun removeAddedPage(page: Int) = changePages(
        "removed",
        page,
        pageCountChange = -1,
        newNumber = { if (it < page) it else if (it > page) it - 1 else null },
        refuse = { p ->
            when {
                !p.isAddedPage(page) -> "Only pages you added can be removed."
                p.pageCount == 1 -> "The only page can't be removed."
                else -> null
            }
        },
        change = { it.removeAddedPage(page) },
        showPage = { p -> minOf(page, p.pageCount - 1) },
    )

    /** Whether [page] is one the app added (so it can be removed), given to [answer] on the worker. */
    fun isAddedPage(page: Int, answer: (Boolean) -> Unit) {
        var added = false
        onWorker("is page $page added", then = { answer(added) }) { p -> added = page in 0 until p.pageCount && p.isAddedPage(page) }
    }

    /**
     * Adds or removes a page, on the worker. This isn't a change in the journal like a stroke:
     * every page after it gets a new number, and the journal, the undo list and the screen all
     * go by page number. So it's saved into the file at once instead, and only then does the
     * rest of the app hear of the new numbers ([SessionEvent.PagesRenumbered]). Until then,
     * every change recorded has the old numbers.
     *
     * In order, in one task: everything recorded so far goes into the PDF under the old numbers
     * ([applyPending]); nothing is done if the file can't be saved into now; the page is added
     * or removed ([change]); the file is saved; and the undo list is emptied, its changes having
     * the old numbers. If the save fails, the open PDF holds a page the file doesn't: it's
     * opened again from the file, and the journal's changes applied again.
     *
     * The screen pauses the pen until it hears back, so nothing should be recorded meanwhile.
     * If something is (a stroke during the save), it has the old numbers, and [restartJournal]
     * gives it the new ones ([newNumber] of each old number; null for the page removed) at the
     * moment the journal moves to the new file. A save like this one also leaves a renumbering
     * note in the journal before the swap, not the usual saving note (see [save]), so a kill in
     * between can't replay old numbers onto the new file: the journal is kept aside instead.
     *
     * If something else changes the file while the new version is being written, theirs stays
     * and the document goes on in a "(my edits …)" copy, with the page change in it (see
     * [save]): the page is added or removed all the same, in the copy.
     *
     * The caller always gets an answer, whatever goes wrong: the screen waits for one.
     */
    private fun changePages(
        what: String,
        page: Int,
        pageCountChange: Int,
        newNumber: (Int) -> Int?,
        refuse: (PdfPages) -> String? = { null },
        change: (PdfPages) -> Unit,
        showPage: (PdfPages) -> Int,
    ) {
        scheduler.post {
            // Throwable, not Exception, here and below: running out of memory must still send
            // an answer, or the screen holds the pen until the owner leaves the file.
            try {
                val p = pages ?: return@post events(SessionEvent.PageNotChanged("The file isn't open, so the page wasn't $what."))
                if (page !in 0 until p.pageCount) return@post events(SessionEvent.PageNotChanged("There's no such page."))
                // Timed like a save, so the owner's wait can be read from the log: bringing the
                // PDF up to date and checking the file, changing the page, and saving.
                val started = System.nanoTime()
                applyPending()
                val why = refuse(p) ?: whyPagesCantChange(p, what) // refuse first: it doesn't read the whole file
                if (why != null) return@post events(SessionEvent.PageNotChanged(why))
                val checkNs = System.nanoTime() - started
                var changeNs = 0L
                val saved = try {
                    change(p)
                    changeNs = System.nanoTime() - started - checkNs
                    save(PageChange(pageCountChange, newNumber))
                } catch (e: Throwable) {
                    // MuPDF failed midway: the PDF may hold part of it, and it isn't saved.
                    System.err.println("DocumentSession: a page couldn't be $what: $e")
                    false
                }
                val totalNs = System.nanoTime() - started
                System.err.println(
                    "DocumentSession: page change ms=${totalNs / 1_000_000} check=${checkNs / 1_000_000} change=${changeNs / 1_000_000} " +
                        "save=${(totalNs - checkNs - changeNs) / 1_000_000} $what=$saved",
                )
                if (saved) {
                    cancelFind()
                    events(SessionEvent.HistoryChanged(canUndo = false, canRedo = false))
                    events(SessionEvent.PagesRenumbered(showPage(p)))
                } else {
                    openAgainFromTheFile()
                    events(SessionEvent.PageNotChanged("The file couldn't be saved, so the page wasn't $what."))
                }
            } catch (e: Throwable) {
                System.err.println("DocumentSession: changing pages failed: $e")
                events(SessionEvent.PageNotChanged("Something went wrong, so the page wasn't $what."))
            }
        }
    }

    /** Worker thread only. Why the file can't be saved into right now, for the owner, or null if it can. */
    private fun whyPagesCantChange(p: PdfPages, what: String): String? = when {
        applyFailed -> "A change couldn't be written into this file, so the page wasn't $what."
        checkRepair(p) -> "Answer the question about the damaged file first."
        !looksUnchanged() && !fileUnchanged() -> "This file was changed elsewhere, so the page wasn't $what. Try again."
        else -> null
    }

    /**
     * Worker thread only, after a page was added or removed in the open PDF but not saved: the
     * PDF is opened again from the file, which never had that change. None of `unsaved` is in
     * it then, so they're all applied again, in order. If it can't be opened, the owner is
     * told, and the writing waits in the journal for the next opening. So too if the file isn't
     * the version the writing is on any more: put onto that one it could land on other pages,
     * while the next opening rescues it into a copy ([rescueIntoCopy]).
     */
    private fun openAgainFromTheFile() {
        runCatching { pages?.close() }
        pages = null
        val reopened = try {
            if (!identityOf(file).sameContentAs(known)) throw IOException("it was changed elsewhere")
            open(file)
        } catch (e: Throwable) { // out of memory too: the owner must hear of it
            System.err.println("DocumentSession: opening again failed: $e")
            events(SessionEvent.OpenFailed("${file.name} couldn't be opened again. Your writing is kept safe and comes back when you open it."))
            return
        }
        pages = reopened
        knownPageCount = reopened.pageCount
        synchronized(lock) { applied = 0 }
        applyPending()
        checkRepair(reopened)
    }

    /** Turns each of [pageNumbers] by 90° clockwise, as one undo step. */
    fun rotate(pageNumbers: List<Int>) {
        cancelFind()
        onWorker("rotate $pageNumbers") { p ->
            val before = pageNumbers.associateWith { p.rotation(it) }
            record(RotatePages(before, before.mapValues { (_, degrees) -> (degrees + 90) % 360 }))
        }
    }

    /**
     * Runs [task] on the worker with the PDF brought up to date, then [then] whatever happened
     * (so a caller waiting for an answer always gets one). A failure, say a page that doesn't
     * exist, is logged and goes no further: it must never take the worker down. An Error (out
     * of memory) still gets its answer sent first, then goes on to the scheduler's report.
     */
    private fun onWorker(what: String, then: () -> Unit = {}, task: (PdfPages) -> Unit) {
        scheduler.post {
            try {
                pages?.let { p ->
                    applyPending()
                    task(p)
                }
            } catch (e: Exception) {
                // System.err reaches logcat on the tablet, and keeps this file free of Android code.
                System.err.println("DocumentSession: $what failed: $e")
            } finally {
                try {
                    then()
                } catch (e: Exception) {
                    System.err.println("DocumentSession: answering $what failed: $e")
                }
            }
        }
    }

    private val findToken = java.util.concurrent.atomic.AtomicLong()

    fun cancelFind() {
        findToken.incrementAndGet()
    }

    fun find(
        query: String,
        startPage: Int,
        onPage: (Int, List<List<Box>>) -> Unit,
        onNoText: () -> Unit = {},
        onDone: (Boolean) -> Unit,
    ) {
        val token = findToken.incrementAndGet()
        fun runFindTask(task: () -> Boolean?) {
            val cancelled = try {
                task()
            } catch (t: Throwable) {
                System.err.println("DocumentSession: search failed: $t")
                token != findToken.get()
            }
            if (cancelled != null) onDone(cancelled)
        }

        scheduler.post {
            runFindTask setup@{
                val doc = pages
                if (token != findToken.get() || doc == null) return@setup true
                val needle = query.trim()
                if (needle.isEmpty()) return@setup false
                val order = DocumentFind(needle, startPage, doc.pageCount).pageOrder().iterator()
                var remaining = DocumentFind.MAX_HITS_TOTAL

                fun chunk(): Boolean? {
                    if (pages !== doc) return true
                    var searched = 0
                    while (token == findToken.get() && order.hasNext() && remaining > 0 && searched < FIND_CHUNK_PAGES) {
                        val page = order.next()
                        val hits = try {
                            doc.searchPage(page, needle, minOf(remaining, PdfPages.MAX_HITS_PER_PAGE))
                        } catch (e: Exception) {
                            System.err.println("DocumentSession: couldn't search page $page: $e")
                            emptyList()
                        }
                        if (token == findToken.get() && hits.isNotEmpty()) {
                            remaining -= hits.size
                            onPage(page, hits)
                        }
                        searched++
                    }
                    if (token != findToken.get()) return true
                    if (remaining <= 0 || !order.hasNext()) {
                        if (remaining == DocumentFind.MAX_HITS_TOTAL) {
                            val scan = looksLikeAScan(doc, token)
                            if (token != findToken.get()) return true
                            if (scan) onNoText()
                        }
                        return false
                    }
                    scheduler.post { runFindTask { chunk() } }
                    return null // the next chunk will finish the search
                }
                chunk()
            }
        }
    }

    /**
     * Worker thread only. True when the file can be called a scan: none of the pages looked at
     * ([pagesToProbe]) has text, and every one of them could be read. A page that can't be read
     * might hold text, so then the plain "nothing found" stands. False too once this search is
     * cancelled.
     */
    private fun looksLikeAScan(doc: PdfPages, token: Long): Boolean {
        var unread = false
        for (page in pagesToProbe(doc.pageCount)) {
            if (token != findToken.get()) return false
            try {
                if (doc.hasText(page)) return false
            } catch (t: Throwable) {
                System.err.println("DocumentSession: couldn't check text on page $page: $t")
                unread = true
            }
        }
        return !unread
    }

    /**
     * Worker thread only. Brings the PDF up to date with everything recorded so far, in order.
     * Every change posts this, so usually it applies just that one. A task that works out a
     * change from the PDF ([erase], [rotate]) calls it first, so it sees every change recorded
     * before it, even one whose own task is still queued behind it: two quick erases can't
     * both remove the same stroke.
     */
    private fun applyPending() {
        val p = pages ?: return
        if (applyFailed) return
        val touched = HashSet<Int>()
        var rotated = false
        val started = System.nanoTime()
        var changes = 0
        while (true) {
            val next = synchronized(lock) { unsaved.getOrNull(applied) } ?: break
            try {
                p.apply(next)
            } catch (e: Exception) {
                // The PDF may now hold part of this change, so saving it could lose or double
                // something. Stop saving; the journal keeps everything for the next open.
                applyFailed = true
                System.err.println("DocumentSession: applying a change failed: $e")
                events(SessionEvent.WritingStopped)
                break
            }
            applied++
            changes++
            touched += next.pages
            rotated = rotated || next is RotatePages
        }
        // Only the slow ones: a line for every stroke would itself slow the pen's worker down.
        val ms = (System.nanoTime() - started) / 1_000_000
        if (ms > SLOW_APPLY_MS) System.err.println("DocumentSession: apply ms=$ms changes=$changes")
        if (rotated) cancelFind()
        if (touched.isNotEmpty()) events(SessionEvent.PageChanged(touched, rotated))
    }

    /**
     * Runs [task] with the open PDF, on the worker thread, for drawing pages or reading their
     * sizes. Nothing happens if the PDF failed to open.
     */
    fun runOnDocument(task: (PdfPages) -> Unit) {
        scheduler.post { pages?.let(task) }
    }

    /** Leaving the document or going to the background: save now rather than in a few seconds. */
    fun saveNow() {
        scheduler.cancel(AUTOSAVE)
        scheduler.post { save() }
    }

    /** The owner's answer to [SessionEvent.NeedsRepairDecision]: write into the repaired file. */
    fun saveIntoRepairedFile() {
        scheduler.post {
            repairDecided = true
            waitingForRepairDecision = false
            if (applyFailed) events(SessionEvent.WritingStopped) else save()
        }
    }

    /** The owner's other answer: leave the damaged original alone, and keep writing in a copy. */
    fun saveRepairedToCopy() {
        scheduler.post {
            val p = pages ?: return@post
            // A partly written change mustn't go into the copy either.
            if (applyFailed) return@post events(SessionEvent.WritingStopped)
            try {
                continueInCopy(p, CopyReason.DAMAGED)
            } catch (e: Throwable) { // out of memory too: the owner must hear the copy wasn't made
                System.err.println("DocumentSession: the damaged file's copy couldn't be saved: $e")
                events(SessionEvent.SaveFailed(e.message ?: "The copy couldn't be saved."))
            }
        }
    }

    /**
     * Saves anything unsaved, then closes the PDF, waits for the journal to be on the storage
     * chip, lets go of the file and stops the worker.
     */
    fun close() {
        cancelFind()
        scheduler.cancel(AUTOSAVE)
        scheduler.cancel(REDRAW_INK) // what's done so far is saved; the rest waits for the next opening
        scheduler.post {
            try {
                save()
                keepWhatTheJournalLacks()
                pages?.close()
            } finally {
                pages = null
                synchronized(lock) {
                    if (phase == Phase.OPEN) phase = Phase.CLOSED
                    closingWrites++
                }
                try {
                    journal.flush() // changes recorded during that last save too
                } finally {
                    closingWriteFinished()
                }
            }
        }
        scheduler.shutdown()
    }

    /**
     * Worker thread only, on closing. If the journal can't be trusted to hold what's still
     * unsaved, memory is about to go too: once more, into the PDF or a journal written whole.
     * (The save that [journalFailed] asks for no longer runs once [close] was called.)
     */
    private fun keepWhatTheJournalLacks() {
        journal.flush()
        if (!journal.broken || synchronized(lock) { unsaved.isEmpty() }) return
        applyPending()
        if (save() || !journal.broken) return
        rewriteJournal()
    }

    /**
     * For tests that imitate the app being killed: lets go of the file with nothing saved, as
     * the end of the process does. The journal keeps what was handed to it. The scheduler is
     * the test's to stop. A session never gives its file up like this otherwise.
     */
    internal fun abandonForTest() {
        synchronized(lock) { phase = Phase.REFUSED }
        journal.flush()
        OpenSessions.releaseAll(claim)
    }

    private fun scheduleAutosave() {
        scheduler.postDelayed(AUTOSAVE, AUTOSAVE_DELAY_MS) { save() }
    }

    /** MuPDF can repair a damaged file while opening it, or later while reading it. Ask first, either way. */
    private fun checkRepair(p: PdfPages): Boolean {
        if (repairDecided || !p.wasRepaired) return false
        if (!waitingForRepairDecision) {
            waitingForRepairDecision = true
            events(SessionEvent.NeedsRepairDecision)
        }
        return true
    }

    /**
     * Worker thread only. Any failure is reported: a failed save must never be silent (spec
     * §7.3). Returns whether the new version is in place.
     *
     * The file's contents are checked twice. A look at its size and date first, so that a new
     * PDF isn't written for nothing ([looksUnchanged]); and, once the new one is written, synced
     * and noted in the journal, the whole file, as the last thing before the swap: a sync app
     * may have changed it meanwhile. Then theirs stays, and the writing goes into a copy
     * ([fileChanged]). What's left is the instant between that check and the move itself:
     * Android has no way to move a file only if the one there is still the same.
     *
     * [pageChange] is given when the open PDF has just had a page added or removed (see
     * [changePages]): it's saved even with nothing journaled, and the journal moves to the new
     * page numbers with the file. That save leaves no [markSaving] note before the swap: the
     * note would let the next opening replay the changes after it onto the new file, and they
     * have the old numbers. It leaves a "renumbering" note instead, so after a kill between the
     * swap and [restartJournal] the next opening keeps the journal aside, and neither replays
     * it nor rescues it into a copy: nothing is lost or misplaced. If that note can't be
     * written, the save fails and the page isn't changed.
     *
     * With a [pageChange], a file changed meanwhile can't be left to [fileChanged]: the version
     * without the page change is gone, both from the disk and from the open PDF. So the PDF as
     * it is goes into the copy, the page change included, and that counts as saved.
     */
    private fun save(pageChange: PageChange? = null): Boolean {
        val p = pages ?: return false
        val inThisSave = applied
        if (inThisSave == 0 && !inkRedrawn && pageChange == null) return false
        if (applyFailed || checkRepair(p)) return false

        var swapped = false
        try {
            // Timed in three parts, to see where a slow save spends its time: checking the
            // file is still ours, writing the new PDF, and the rest (reading the new file,
            // the journal, moving it into place).
            val started = System.nanoTime()
            // A page change's caller has looked already, and must not come to fileChanged.
            if (pageChange == null && !looksUnchanged() && !fileUnchanged()) return false

            // The new version is read once, while it's still the temporary file: moving it
            // into place changes nothing about it, so the file needn't be read again after.
            val checkNs = System.nanoTime() - started
            var writeNs = 0L
            var next: FileIdentity? = null
            try {
                SafeSave.replace(file, beforeSwap = { temp ->
                    val result = identityOf(temp)
                    next = result
                    // A page change leaves a different note: see [save]'s comment.
                    if (pageChange == null) markSaving(result, inThisSave) else journal.submit { it.markRenumbering() }.await()
                    // Last, with nothing slow after it: see [save]'s comment.
                    val now = settledIdentity()
                    if (now?.sameContentAs(known) != true) throw ChangedMeanwhile(now)
                }) {
                    val writeStarted = System.nanoTime()
                    p.saveTo(it)
                    writeNs = System.nanoTime() - writeStarted
                }
            } catch (e: ChangedMeanwhile) {
                System.err.println("DocumentSession: the file was changed while the new version was written: left as it is")
                if (pageChange != null) return pageChangeIntoCopy(p, pageChange)
                fileChanged(e.now)
                return false
            }
            swapped = true
            val saved = next!!
            known = saved
            inkRedrawn = false
            restartJournal(saved, inThisSave, pageChange)
            val totalNs = System.nanoTime() - started
            System.err.println(
                "DocumentSession: save ms=${totalNs / 1_000_000} check=${checkNs / 1_000_000} write=${writeNs / 1_000_000} " +
                    "swap=${(totalNs - checkNs - writeNs) / 1_000_000} bytes=${file.length()}",
            )
            events(SessionEvent.Saved)
            return true
        } catch (e: Throwable) {
            // Throwable, not Exception: running out of memory while saving must be told and
            // tried again like any other failure. Nothing lost: the changes are still in
            // memory and in the journal. Try again later.
            if (pageChange != null && !swapped) rewriteJournal() // without the renumbering note
            events(SessionEvent.SaveFailed(e.message ?: "The file couldn't be saved."))
            scheduler.postDelayed(AUTOSAVE, RETRY_DELAY_MS) { save() }
            return swapped
        }
    }

    /** A page added (+1) or removed (-1), and each old page number's new one (null: the page is gone). */
    private class PageChange(val countChange: Int, val newNumber: (Int) -> Int?)

    /** Something else changed the file while a save was writing the new version. [now] as for [fileChanged]. */
    private class ChangedMeanwhile(val now: FileIdentity?) : IOException("the file was changed elsewhere")

    /**
     * Worker thread only. The file as it is now, or null if it can't be read or something keeps
     * writing into it. Its size and date must be the same before and after it's read, or a
     * change to a part already read would go unseen.
     */
    private fun settledIdentity(): FileIdentity? {
        repeat(3) {
            val size = file.length()
            val modified = file.lastModified()
            val now = try { identityOf(file) } catch (e: Exception) { return null }
            if (now.size == size && now.modifiedMs == modified) return now
        }
        return null
    }

    /**
     * Worker thread only. The page change's save found the file changed, and [p] is the only
     * place left with the old version. If the copy can't be made either, the journal is put
     * back as it was before the change, for the next opening ([openAgainFromTheFile]).
     */
    private fun pageChangeIntoCopy(p: PdfPages, change: PageChange): Boolean = try {
        continueInCopy(p, CopyReason.CHANGED_WHILE_OPEN, pageChange = change)
        true
    } catch (e: Throwable) { // out of memory too
        System.err.println("DocumentSession: the conflict copy couldn't be saved: $e")
        rewriteJournal() // without the renumbering note
        false
    }

    /**
     * Worker thread only. Whether the file's size and date are as they were when it was opened
     * or last saved. Quick, but it can miss a change that kept both, so it's never enough to
     * save on: [save] reads the whole file before its swap.
     */
    private fun looksUnchanged(): Boolean = known.let { it != null && file.length() == it.size && file.lastModified() == it.modifiedMs }

    /**
     * Worker thread only. Whether the file is still as it was when opened or last saved.
     * Contents only: a sync app that just reset the file's date changed nothing. If a laptop or
     * sync app changed, moved or deleted it, writing over it would lose their change, so it's
     * never saved into: [fileChanged] sorts it out, and this returns false.
     */
    private fun fileUnchanged(): Boolean {
        val now = try { identityOf(file) } catch (e: Exception) { null }
        if (now?.sameContentAs(known) == true) {
            known = now // its date may have changed: the next quick look ([checkFile]) goes by it
            return true
        }
        fileChanged(now)
        return false
    }

    /**
     * The writing screen is back in front: a sync app may have changed the file meanwhile.
     * Usually nothing has, so the file's size and date are looked at first, and the whole file
     * is read only if they differ.
     */
    fun checkFile() {
        scheduler.post {
            if (known == null || pages == null || applyFailed || waitingForRepairDecision) return@post
            if (!looksUnchanged()) fileUnchanged()
        }
    }

    /**
     * The screen's answer to [SessionEvent.ChangedElsewhere], with the pen held: opens the new
     * version in the old one's place, if that's still right. From any thread; the work runs on
     * the worker. It always answers with exactly one of [SessionEvent.Reloaded] or
     * [SessionEvent.NotReloaded], whatever goes wrong: the screen holds the pen until it hears.
     *
     * Not opened: a file that's as it was after all, or can't be read or opened (the old
     * version stays on screen), or writing that got in before the pen was held. That writing
     * is on the old version's pages, so it goes into a copy, as any unsaved writing does when
     * the file changes ([fileChanged]); it's never moved onto the new version's pages.
     *
     * Opened: page numbers go up by one ([pageNumbering]), as after a page change, so a stroke
     * the pen hands over late, read under the old numbers, keeps its page if the new version
     * has it, and isn't recorded if not. The screen asks only once a lifted stroke has been
     * handed over, so this is the second line of defence, for one that comes later still.
     */
    fun reload() {
        scheduler.post {
            val before = pages
            var answered = false
            fun answer(event: SessionEvent) {
                answered = true // before sending: a second answer must not follow a failed one
                events(event)
            }
            try {
                reloadOnWorker(::answer)
            } catch (t: Throwable) { // out of memory too: the screen must still hear
                System.err.println("DocumentSession: reloading failed: $t")
                // Once `pages` is the new version, it's the one open: the screen must lay it out.
                if (!answered) answer(if (pages !== before) SessionEvent.Reloaded else SessionEvent.NotReloaded)
            }
        }
    }

    /** Worker thread only: [reload]'s work, answering through [answer]. */
    private fun reloadOnWorker(answer: (SessionEvent) -> Unit) {
        val old = pages
        val now = try { identityOf(file) } catch (e: Exception) { null }
        if (old == null || now == null || now.sameContentAs(known)) {
            answer(SessionEvent.NotReloaded)
            return
        }
        val opened = try {
            open(file)
        } catch (e: Throwable) { // out of memory too: the old version stays, and the screen hears
            System.err.println("DocumentSession: the new version couldn't be opened: $e")
            answer(SessionEvent.NotReloaded)
            return
        }
        val newCount: Int
        val restarted: CompletableFuture<JournalWriter.Outcome>?
        try {
            // Worked out before the journal moves to the new version: once it has, nothing may
            // fail before the swap below, or the journal would be on the new version while the
            // old one stays open, and a stroke on it and a kill would replay onto the new pages.
            newCount = opened.pageCount
            // The new version's pages are other pages: a change read under the old numbers keeps
            // its page if the new version has one by that number, and goes nowhere if not.
            val toNewNumbers: (Int) -> Int? = { if (it < newCount) it else null }
            restarted = synchronized(lock) {
                if (unsaved.isNotEmpty()) return@synchronized null
                pageChanges += toNewNumbers // first: if even this fails, nothing has changed
                pageNumbering++
                undoable.clear()
                redoable.clear()
                // Last, and it throws nothing: from here the swap below always happens. If it
                // can't be written, the swap goes on all the same, and the journal counts as broken.
                journal.rewrite(now, emptyList())
            }
        } catch (t: Throwable) {
            // Never swapped in, so nothing else will close the new version. [reload] answers.
            runCatching { opened.close() }
            throw t
        }
        if (restarted == null) {
            runCatching { opened.close() }
            answer(SessionEvent.NotReloaded)
            // Writing got in before the pen was held: it's on the old pages, so it goes into a
            // copy of those, the way of any unsaved writing on a changed file. (Only the worker
            // empties `unsaved`, so it's still there.)
            fileChanged(now)
            return
        }
        // At once: the journal and the page numbers are the new version's now, and so must the PDF be.
        cancelFind()
        pages = opened
        knownPageCount = newCount
        applied = 0
        known = now
        inkRedrawn = false
        runCatching { old.close() }
        if (restarted.await().broke) events(SessionEvent.JournalFailed)
        // The old version's ink pass stops; the new version gets its own, from page 0.
        scheduler.cancel(REDRAW_INK)
        inkPass++
        scheduler.postDelayed(REDRAW_INK, REDRAW_INK_DELAY_MS) { redrawFaultyInkFrom(0) }
        checkRepair(opened)
        events(SessionEvent.HistoryChanged(canUndo = false, canRedo = false))
        answer(SessionEvent.Reloaded)
    }

    /**
     * Worker thread only. Something else changed the file while it was open (spec §7.4); [now]
     * is what it looks like, or null if it can't be read (moved or deleted).
     *
     * With no writing the new version lacks, the screen is asked to hold the pen
     * ([SessionEvent.ChangedElsewhere]), and only then is the new version opened ([reload]):
     * opened now, a stroke on its way from the pen would land on the new version's pages. Ink
     * redrawn from an earlier version ([redrawFaultyInkFrom]) isn't writing: it's done again on
     * the new version.
     *
     * With unsaved writing, both are kept: the file stays as it is, and the open PDF, which is
     * the old version with the writing, is saved beside it as a "(my edits …)" copy. The
     * session continues in the copy, undo list and all. If the copy can't be saved, the owner
     * is told and it's tried again, like any save.
     */
    private fun fileChanged(now: FileIdentity?) {
        if (applyFailed) return // told already; the journal has everything for the next opening
        if (synchronized(lock) { unsaved.isEmpty() }) {
            // The screen holds the pen, then asks for the new version ([reload]). A file that's
            // gone has no new version, and nothing needs saving: nothing to do until there's writing.
            if (now != null) events(SessionEvent.ChangedElsewhere)
            return
        }
        applyPending()
        val p = pages ?: return
        if (applyFailed) return
        try {
            continueInCopy(p, CopyReason.CHANGED_WHILE_OPEN)
        } catch (e: Throwable) {
            System.err.println("DocumentSession: the conflict copy couldn't be saved: $e")
            events(SessionEvent.SaveFailed("This file was changed elsewhere, and a copy with your writing couldn't be saved"))
            scheduler.postDelayed(AUTOSAVE, RETRY_DELAY_MS) { save() }
        }
    }

    /**
     * Worker thread only, just before a save's new PDF is swapped in: the journal notes what
     * that PDF looks like and that it holds the first [count] changes. If the app is killed
     * after the swap but before [restartJournal], the next opening can tell from this that
     * those changes are in the file (see [openOnWorker]).
     *
     * Skipped while the journal is broken: its lines may then not be the same as `unsaved`,
     * so "the first [count]" could point at the wrong ones. Without the note, a kill at that
     * moment leaves a journal on the old version of the file, which the next opening rescues
     * into a "(my edits …)" copy ([rescueIntoCopy]): nothing is lost either way. And a note
     * that can't be written must not stop the save; it's a journal failure like any other.
     */
    private fun markSaving(result: FileIdentity, count: Int) {
        if (journal.markSaving(result, count).await()) events(SessionEvent.JournalFailed)
    }

    /**
     * Worker thread only. Writes the journal whole again, with what's unsaved, on the version of
     * the file it was on. Used when a page change's save failed: the file is still the old one
     * and the changes still have its page numbers, but the journal's `renumbering` note, written
     * just before the swap, would make the next opening set them aside instead of replaying
     * them, and a rewrite drops notes.
     */
    private fun rewriteJournal() {
        val base = known ?: return
        val done = synchronized(lock) { journal.rewrite(base, unsaved.toList()) }.await()
        if (done.broke) events(SessionEvent.JournalFailed)
    }

    /**
     * After a successful save: a fresh journal holding only the changes the save didn't include.
     *
     * The PDF holds the saved changes whether or not the journal can be rewritten, so they are
     * dropped from `unsaved` either way: counting the save as failed would save the same
     * changes again and again. A journal that couldn't be rewritten still holds the old
     * version of the file and its changes; the next opening rescues those into a "(my edits …)"
     * copy ([rescueIntoCopy]), losing nothing.
     *
     * After a page was added or removed ([changePages]), the changes the save didn't include
     * were recorded with the old page numbers: they get their new ones here, under the same
     * lock as the journal's move to the new file is asked for, and the undo list (old numbers too) is
     * emptied with it. A change on the page removed has nowhere to go: the old journal, which
     * holds it, is kept aside first, so it's never lost.
     */
    private fun restartJournal(base: FileIdentity, saved: Int, pageChange: PageChange?) {
        val done = synchronized(lock) {
            val left = unsaved.drop(saved)
            val moved = if (pageChange == null) left else left.map { renumbered(it, pageChange.newNumber) }
            val remaining = moved.filterNotNull()
            if (pageChange != null) renumberFromNowOn(pageChange)
            // Whatever comes of the journal: the file is the new one now, so what's in memory
            // must match it. Otherwise changes left on old page numbers would be applied to
            // the renumbered pages.
            unsaved.clear()
            unsaved.addAll(remaining)
            applied -= saved
            journal.rewrite(base, remaining, keepOld = null in moved)
        }.await()
        done.kept?.let { events(SessionEvent.EarlierWritingKept(it)) }
        if (done.broke) events(SessionEvent.JournalFailed)
    }

    /** Worker thread only, with [lock] held: the document's pages have their new numbers from here on. */
    private fun renumberFromNowOn(change: PageChange) {
        undoable.clear()
        redoable.clear()
        // From here on, a change made under the old numbers is moved as it's recorded.
        pageChanges += change.newNumber
        pageNumbering++
        knownPageCount += change.countChange
    }

    /**
     * Worker thread only. The one way into a "(my edits …)" copy: [p], with everything applied,
     * is saved as a new file beside [file], and the session continues in it.
     *
     * All or nothing. [SafeSave.createNew] never writes over a file that is already there, or
     * that arrives meanwhile. If the copy is on disk but the session can't move into it (its
     * journal can't be started on a full tablet, say), the copy is deleted: it's this call's
     * own file, made a moment ago, and nothing refers to it yet. Left there, every retry would
     * add another full copy under a new name. The failure is then thrown on, the session just
     * as it was, and each caller handles it its own way.
     *
     * The copy is this session's own from before it exists ([OpenSessions]): the library shows
     * it as soon as it's there, and a session opened on it then must wait. From then on the
     * library must also wait before renaming, moving or deleting it, as for the original. All
     * the copies a session has moved through stay its own until it closes.
     *
     * [pageChange]: [p] has just had a page added or removed that [file] never got. The session
     * moves to the new page numbers together with the copy.
     */
    private fun continueInCopy(p: PdfPages, why: CopyReason, notPlaced: Int = 0, pageChange: PageChange? = null) {
        val copy = CopyNames.myEdits(file, clock())
        val path = copy.absolutePath
        if (!OpenSessions.tryClaim(path, claim)) throw IOException("${copy.name} is still open")
        val kept = try {
            SafeSave.createNew(copy) { p.saveTo(it) }
            try {
                checkWhole(copy, knownPageCount + (pageChange?.countChange ?: 0))
                switchTo(copy, pageChange)
            } catch (e: Throwable) {
                copy.delete()
                throw e
            }
        } catch (e: Throwable) {
            OpenSessions.release(path, claim)
            throw e
        }
        // From here the copy is the file, holding writing nothing else has: never deleted.
        inkRedrawn = false // the redrawn strokes are in the copy
        // The copy is the app's own file, so a repaired original needs no answer.
        repairDecided = true
        waitingForRepairDecision = false
        kept?.let { events(SessionEvent.EarlierWritingKept(it)) }
        events(SessionEvent.SavedToCopy(copy, why, notPlaced))
    }

    /**
     * The copy is opened once before anything relies on it: the journal that holds its
     * writing is cleared only when the copy is known to open without repair and to have the
     * pages the session knows the document has ([pageCount], from [knownPageCount]). Not the open PDF's own
     * count: for a PDF opened by path, a file overwritten in place under it changes that count
     * too, and a copy with the other file's pages would match it. What this catches: a repaired
     * copy, and a copy whose page count differs from the one the session knew. What it can't:
     * a file replaced after opening by one with the same page count. (The writing screen reads
     * files up to 64 MB into memory, so nothing can change those under the PDF; this is the
     * check for bigger ones.) Costs one more open.
     */
    private fun checkWhole(copy: File, pageCount: Int) {
        val reopened = open(copy)
        try {
            if (reopened.wasRepaired || reopened.pageCount != pageCount) {
                throw IOException("the copy of ${file.name} didn't come out whole")
            }
        } finally {
            reopened.close()
        }
    }

    /**
     * Worker thread only. Continue in [copy], which has just been saved with everything applied.
     *
     * The copy's journal is started first, and only once it holds every change the copy doesn't
     * does the session move to it, in one locked step. If it can't be started, its file is
     * removed and the session is exactly as it was, still writing into the old journal: a
     * stroke after the failure goes there, with its header, and survives a kill.
     *
     * The pen may write while that journal is being stored. Those changes are in the old
     * journal by then; they're added to the new one as part of the move, and the old one goes
     * only after that. From the locked step on nothing here fails: the copy is the file.
     *
     * With a [pageChange], every change the copy doesn't hold gets its new page number on the
     * way, and one on a removed page stays behind in the old journal, which is kept aside: that
     * file is returned then.
     */
    private fun switchTo(copy: File, pageChange: PageChange?): File? {
        val base = identityOf(copy)
        fun moved(changes: List<Change>): List<Change?> =
            if (pageChange == null) changes else changes.map { renumbered(it, pageChange.newNumber) }
        val left = synchronized(lock) { unsaved.drop(applied) }
        val first = moved(left)
        val next = ChangeJournal.forDocument(journalDir, copy)
        try {
            next.rewrite(base, first.filterNotNull())
        } catch (e: Throwable) {
            next.clear()
            throw e
        }
        return synchronized(lock) {
            val late = moved(unsaved.drop(applied + left.size))
            file = copy
            known = base
            unsaved.clear()
            unsaved.addAll(first.filterNotNull() + late.filterNotNull())
            applied = 0
            if (pageChange != null) renumberFromNowOn(pageChange)
            journal.moveTo(next, late.filterNotNull(), keepOld = null in first || null in late)
        }.await().kept
    }

    /** Worker thread only. Whether a request made under [numbering] has been overtaken by a page change. */
    private fun stale(numbering: Int, what: String): Boolean {
        if (numbering == pageNumbering) return false
        System.err.println("DocumentSession: $what was asked for before a page change: not done")
        return true
    }

    /** Worker thread only, while opening. Keeps the journal aside, and says so. See [ChangeJournal.setAside]. */
    private fun setAside(copy: Boolean = false) {
        val kept = journal.submit { it.setAside(copy) }.await()
        events(SessionEvent.EarlierWritingKept(kept))
    }

    /** Worker thread only, while opening. A fresh journal, on the file as it was found. */
    private fun startJournal() {
        val base = known!!
        journal.submit { it.start(base) }.await()
    }

    /** [change] with each page's [newNumber], or null if it touches a page that's gone. */
    private fun renumbered(change: Change, newNumber: (Int) -> Int?): Change? {
        if (change.pages.any { newNumber(it) == null }) return null
        fun moved(page: Int) = newNumber(page)!!
        return when (change) {
            is AddItems -> change.copy(page = moved(change.page))
            is RemoveItems -> change.copy(page = moved(change.page))
            is ReplaceItems -> change.copy(page = moved(change.page))
            is RotatePages -> RotatePages(change.before.mapKeys { moved(it.key) }, change.after.mapKeys { moved(it.key) })
        }
    }

    /** A change with nothing in it isn't worth a journal line or an undo step. */
    private fun isEmpty(change: Change) = when (change) {
        is AddItems -> change.items.isEmpty()
        is RemoveItems -> change.items.isEmpty()
        is ReplaceItems -> change.before == change.after // nothing, or a move by zero
        is RotatePages -> change.before == change.after
    }

    /**
     * A plan-2 stroke's id (`o<object number>`) only names the annotation it was read from. A
     * moved one is a new annotation, so it gets an id of its own before it's journaled; the
     * undo history then holds the id that is really in the file.
     */
    private fun withFreshIds(change: Change): Change {
        if (change !is ReplaceItems || change.after.none { it.id.startsWith("o") }) return change
        return change.copy(after = change.after.map { if (it.id.startsWith("o")) it.withId(ItemIds.next()) else it })
    }

    private fun Item.withId(id: String): Item = when (this) {
        is InkItem -> copy(id = id)
        is ImageItem -> copy(id = id)
    }

    companion object {
        const val FIND_CHUNK_PAGES = 5
        const val TEXT_PROBE_PAGES = 20

        /**
         * The pages looked at for text after a search that found nothing: every page of a short
         * file, otherwise [TEXT_PROBE_PAGES] of them spread evenly from the first to the last.
         */
        internal fun pagesToProbe(pageCount: Int): List<Int> = when {
            pageCount <= 0 -> emptyList()
            pageCount <= TEXT_PROBE_PAGES -> (0 until pageCount).toList()
            else -> (0 until TEXT_PROBE_PAGES).map { (it.toLong() * (pageCount - 1) / (TEXT_PROBE_PAGES - 1)).toInt() }
        }
        /**
         * How long after the last change the PDF is saved. Ten seconds, not three (owner,
         * 2026-11-12): every save writes the whole file again, 14 MB for a lecture deck, and
         * at three seconds each pause to think was a save. Nothing waits on it for safety: a
         * change is in the journal moments after it's recorded, and leaving the document or
         * the app saves at once ([saveNow]).
         */
        const val AUTOSAVE_DELAY_MS = 10_000L
        const val HISTORY_LIMIT = 200
        const val RETRY_DELAY_MS = 30_000L

        /** Applying changes is only logged when it takes longer than this. */
        private const val SLOW_APPLY_MS = 5L
        private const val AUTOSAVE = "autosave"
        private const val REDRAW_INK = "redraw-ink"

        /** Long enough for the first page to be drawn before old strokes are fixed. */
        const val REDRAW_INK_DELAY_MS = 1500L

        /** Strokes redrawn per worker task: about half a second of work at most. */
        const val REDRAW_CHUNK = 25

        /** How long a new session waits for the previous one on the same file to close. */
        private const val PREVIOUS_SESSION_WAIT_MS = 15_000L

        /**
         * True while any session, open or still closing, is on a file directly in [folder]
         * (its copy too, once it continues in one): one of them may be saving there, so the
         * library leaves the folder's temporary files alone.
         */
        fun anyOpenIn(folder: File): Boolean {
            val dir = folder.absoluteFile
            return OpenSessions.paths().any { File(it).parentFile == dir }
        }

        /** True while any session is open or still closing: the name index's check waits then, so saves and page reads come first. */
        fun anyOpen(): Boolean = OpenSessions.paths().isNotEmpty()

        /**
         * Waits for the session on [pdf], if there is one, to save and close: the library
         * mustn't rename, move or delete a file whose last changes are still being saved.
         * True when no session is open on it, or it closed within [timeoutMs].
         */
        fun awaitClosed(pdf: File, timeoutMs: Long): Boolean = OpenSessions.awaitReleased(pdf.absolutePath, timeoutMs)
    }
}
