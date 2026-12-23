package com.fzizzle.epapernotes.doc

import com.fzizzle.epapernotes.storage.FileIdentity
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Does all of one session's journal work, one thing at a time, in the order it was asked for,
 * on a thread of its own. A sync to the storage chip can take tens of milliseconds, and more
 * while a PDF is being written: neither the pen nor the screen may wait for that.
 *
 * [append] only hands a change over, so it returns before the change is on the chip. The write
 * starts at once. Changes handed over while an earlier write is still being synced go into the
 * next one together, with one sync, so a slow chip can never build up a long queue: a change is
 * stored after at most the sync under way and its own.
 *
 * Everything else ([submit], [rewrite]...) gives a future. The document's worker waits for it
 * ([await]) where the rules need the journal to be on the chip first, never with the session's
 * lock held, as the pen takes that lock.
 *
 * [onAppendFailed] is called when changes couldn't be written, with whether that's news (the
 * journal wasn't [broken] already). It can be called from any thread, so it should only post.
 */
internal class JournalWriter(
    private var journal: ChangeJournal, // used only by the tasks, so only by one thread at a time
    private val executor: Executor = ownThread(),
    private val onAppendFailed: (news: Boolean) -> Unit,
) {
    /** What [rewrite] and [moveTo] did: the old journal if it was [kept] aside, and whether the journal [broke] just now. */
    class Outcome(val kept: File?, val broke: Boolean)

    private class Batch(val changes: MutableList<Change>)

    private val lock = Any()
    private var waiting: Batch? = null // guarded by lock: the last thing asked for, if it's appends not yet begun

    /**
     * A write failed, so the journal file may not hold the same changes as the session does.
     * True until the journal has been written whole again. Only the tasks change it.
     */
    @Volatile var broken = false
        private set

    /** Adds [change] after everything asked for so far. Never waits for the disk. */
    fun append(change: Change) {
        synchronized(lock) {
            waiting?.let { it.changes += change; return }
            val batch = Batch(mutableListOf(change)).also { waiting = it }
            try {
                executor.execute { write(batch) }
            } catch (t: Throwable) { // no thread could be started, say
                waiting = null
                appendFailed(t)
            }
        }
    }

    private fun write(batch: Batch) {
        synchronized(lock) { if (waiting === batch) waiting = null } // closed: a change from here on goes into the next
        try {
            journal.append(batch.changes)
        } catch (t: Throwable) { // out of memory too: nobody else would hear of it
            appendFailed(t)
        }
    }

    private fun appendFailed(t: Throwable) = onAppendFailed(breaks(t))

    /** Runs [task] with the journal, after everything asked for so far. Whatever it throws comes out of [await]. */
    fun <T> submit(task: (ChangeJournal) -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        synchronized(lock) {
            waiting = null // appends asked for after this go after it
            try {
                executor.execute {
                    try {
                        result.complete(task(journal))
                    } catch (t: Throwable) {
                        result.completeExceptionally(t)
                    }
                }
            } catch (t: Throwable) {
                result.completeExceptionally(t)
            }
        }
        return result
    }

    /** Waits until everything asked for so far has been written, or has failed. */
    fun flush() {
        runCatching { submit { }.await() }
    }

    /**
     * Replaces the journal with [base] and [changes], which makes a broken one whole. With
     * [keepOld] the old one is kept aside first, and if that fails nothing is replaced.
     * [changes] must not be changed afterwards.
     */
    fun rewrite(base: FileIdentity, changes: List<Change>, keepOld: Boolean = false): CompletableFuture<Outcome> = submit {
        var kept: File? = null
        try {
            // A copy: if the rewrite fails, later changes must still go into a whole journal,
            // with its header, not into a new file the next opening can't read.
            if (keepOld) kept = it.setAside(copy = true)
            it.rewrite(base, changes)
            broken = false
            Outcome(kept, broke = false)
        } catch (t: Throwable) {
            Outcome(kept, breaks(t))
        }
    }

    /** The note before a save's swap (see [ChangeJournal.markSaving]). Skipped while broken. The answer: whether it broke just now. */
    fun markSaving(result: FileIdentity, count: Int): CompletableFuture<Boolean> = submit {
        if (broken) return@submit false
        try {
            it.markSaving(result, count)
            false
        } catch (t: Throwable) {
            breaks(t)
        }
    }

    /**
     * Goes on in [next], which already holds everything but [late]: those are added, and only
     * then is the old journal removed (kept aside instead, with [keepOld]). If anything fails
     * the old one stays where it is.
     */
    fun moveTo(next: ChangeJournal, late: List<Change>, keepOld: Boolean): CompletableFuture<Outcome> = submit { old ->
        journal = next
        try {
            if (late.isNotEmpty()) next.append(late)
            broken = false
        } catch (t: Throwable) {
            appendFailed(t)
            return@submit Outcome(null, broke = false)
        }
        try {
            val kept = if (keepOld) old.setAside(copy = true) else null
            old.clear()
            Outcome(kept, broke = false)
        } catch (t: Throwable) {
            System.err.println("JournalWriter: the old journal couldn't be kept aside, so it stays: $t")
            Outcome(null, broke = false)
        }
    }

    /** Marks the journal broken. Whether that's news. */
    private fun breaks(t: Throwable): Boolean {
        System.err.println("JournalWriter: the journal couldn't be written: $t")
        return !broken.also { broken = true }
    }

    companion object {
        /** One thread, started when there's work and gone after a few idle seconds, so it needs no shutting down. */
        private fun ownThread(): Executor =
            ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "journal") }
                .apply { allowCoreThreadTimeOut(true) }
    }
}

/** The result, waited for even if this thread is interrupted (the work is under way and ends by itself), or what the task threw. */
internal fun <T> CompletableFuture<T>.await(): T = try {
    join()
} catch (e: CompletionException) {
    throw e.cause ?: e
}
