package com.fzizzle.epapernotes.doc

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Which session owns each file. Only the owner may open the file's journal or write into the
 * file. Sessions on one file stand in a queue, in the order they were started: the first in it
 * is the owner, and the next one's turn comes when the owner lets go, never before. A session
 * that gives up waiting leaves the queue without touching anything.
 *
 * A session can own several files: the one it opened and each "(my edits …)" copy it went on
 * in. They're keyed by path as given, like the journals (never canonicalized, Ruling L1).
 */
internal object OpenSessions {
    /** One session's place, in the queue of every file it holds or waits for. */
    class Claim

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val queues = HashMap<String, MutableList<Claim>>()

    /** Joins the queue for [path], behind whoever is there. */
    fun queue(path: String, claim: Claim): Unit = lock.withLock { queues.getOrPut(path) { mutableListOf() } += claim }

    /** Waits until [claim] owns [path]. If it doesn't within [timeoutMs], it leaves the queue and this is false. */
    fun awaitTurn(path: String, claim: Claim, timeoutMs: Long): Boolean = lock.withLock {
        var owns = false
        try {
            owns = awaitWhile(timeoutMs) { queues[path]?.first() !== claim }
            owns
        } finally {
            if (!owns) leave(path, claim) // interrupted too: a session that never got its turn holds up no one
        }
    }

    /** Takes [path] if no session has it or waits for it. True if [claim] owns it now. */
    fun tryClaim(path: String, claim: Claim): Boolean = lock.withLock {
        queues.getOrPut(path) { mutableListOf(claim) }.first() === claim
    }

    fun release(path: String, claim: Claim): Unit = lock.withLock { leave(path, claim) }

    /** Lets go of every file [claim] has. */
    fun releaseAll(claim: Claim): Unit = lock.withLock { queues.keys.toList().forEach { leave(it, claim) } }

    /** Waits until every session now on [path], the waiting ones too, has let go. False if [timeoutMs] runs out first. */
    fun awaitReleased(path: String, timeoutMs: Long): Boolean = lock.withLock {
        val now = queues[path].orEmpty().toList()
        awaitWhile(timeoutMs) { queues[path].orEmpty().any { it in now } }
    }

    /** Every file a session has or waits for. */
    fun paths(): Set<String> = lock.withLock { queues.keys.toSet() }

    private fun leave(path: String, claim: Claim) {
        val queue = queues[path] ?: return
        if (!queue.remove(claim)) return
        if (queue.isEmpty()) queues.remove(path)
        changed.signalAll()
    }

    /** With [lock] held. False if [busy] still holds after [timeoutMs]. */
    private inline fun awaitWhile(timeoutMs: Long, busy: () -> Boolean): Boolean {
        var left = TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (busy()) {
            if (left <= 0) return false
            left = changed.awaitNanos(left)
        }
        return true
    }
}
