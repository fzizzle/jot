package com.fzizzle.epapernotes.doc

import com.fzizzle.epapernotes.ink.InkItem
import com.fzizzle.epapernotes.ink.Stroke
import com.fzizzle.epapernotes.ink.StrokeKind
import com.fzizzle.epapernotes.ink.StrokePoint
import com.fzizzle.epapernotes.storage.FileIdentity
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JournalWriterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val base = FileIdentity(100L, 1700000000000L, "cd".repeat(32))
    private val held = HeldExecutor()
    private val failed = mutableListOf<Boolean>()
    private val file by lazy { File(tmp.root, "j.journal") }
    private val writer by lazy { JournalWriter(ChangeJournal(file), held) { failed += it } }

    private fun change(n: Int) = AddItems(n, listOf(InkItem("id$n", Stroke(StrokeKind.PEN, listOf(StrokePoint(n.toFloat(), 2f, 0.5f))))))
    private fun changesIn(file: File) = ChangeJournal(file).read()!!.changes

    private fun block() {
        file.delete()
        assertTrue(file.mkdir())
    }

    @Test fun changesWaitingTogetherAreWrittenTogetherInOrder() {
        writer.rewrite(base, emptyList()).await()
        held.holding = true
        (0 until 5).forEach { writer.append(change(it)) }
        assertEquals(1, held.waiting)
        held.runAll()
        assertEquals((0 until 5).map(::change), changesIn(file))
    }

    /** A note says how many changes come before it, so changes on either side of it must stay there. */
    @Test fun changesNeverPassANoteOrARewrite() {
        writer.rewrite(base, emptyList()).await()
        held.holding = true
        writer.append(change(0))
        writer.append(change(1))
        val noted = writer.markSaving(base, 2)
        writer.append(change(2))
        held.runAll()
        assertFalse(noted.await())
        assertEquals(listOf("add", "add", "saving", "add"), file.readLines().drop(1).map { it.substringBefore(' ') })
        held.holding = true
        writer.append(change(3))
        writer.rewrite(base, listOf(change(2), change(3)))
        writer.append(change(4))
        held.runAll()
        assertEquals(listOf(change(2), change(3), change(4)), changesIn(file))
    }

    @Test fun aFailureIsNewsOnceUntilTheJournalIsWholeAgain() {
        writer.rewrite(base, emptyList()).await()
        block()
        writer.append(change(0))
        writer.append(change(1))
        assertEquals(listOf(true, false), failed)
        assertTrue(writer.broken)
        assertFalse(writer.markSaving(base, 1).await()) // skipped: "the first 1" could be another
        file.delete()
        assertFalse(writer.rewrite(base, listOf(change(0), change(1))).await().broke)
        assertFalse(writer.broken)
        assertEquals(listOf(change(0), change(1)), changesIn(file))
        block()
        writer.append(change(2))
        assertEquals(listOf(true, false, true), failed)
    }

    @Test fun aThreadThatCanNotStartIsAFailureLikeAnyOther() {
        val none = JournalWriter(ChangeJournal(file), Executor { throw RejectedExecutionException("no thread") }) { failed += it }
        none.append(change(0))
        assertEquals(listOf(true), failed)
        assertThrows(RejectedExecutionException::class.java) { none.submit { }.await() }
        none.flush() // returns
    }

    /** Changes made while the new journal was being stored are in the old one: they move, and only then does it go. */
    @Test fun movingToAnotherJournalTakesTheLateChangesAlong() {
        writer.rewrite(base, listOf(change(0))).await()
        writer.append(change(1))
        val next = File(tmp.root, "next.journal")
        ChangeJournal(next).start(base)
        held.holding = true
        writer.append(change(2))
        writer.moveTo(ChangeJournal(next), listOf(change(1), change(2)), keepOld = false)
        writer.append(change(3))
        held.runAll()
        assertEquals(listOf(change(1), change(2), change(3)), changesIn(next))
        assertFalse(file.exists())
    }

    @Test fun theOldJournalStaysIfTheLateChangesCanNotMove() {
        writer.rewrite(base, listOf(change(0), change(1))).await()
        val next = File(tmp.root, "next.journal").apply { mkdir() }
        writer.moveTo(ChangeJournal(next), listOf(change(1)), keepOld = false).await()
        assertEquals(listOf(true), failed)
        assertTrue(writer.broken)
        assertEquals(listOf(change(0), change(1)), changesIn(file))
    }

    @Test fun whatATaskThrowsComesOutAsItIs() {
        assertEquals("full", assertThrows(IOException::class.java) { writer.submit { throw IOException("full") }.await() }.message)
    }

    @Test fun twoJournalsKeptAsideAtOnceDoNotReplaceEachOther() {
        val journal = ChangeJournal(file).apply { start(base) }
        val kept = List(3) { journal.setAside(copy = true) }
        assertEquals(3, kept.toSet().size)
        kept.forEach { assertTrue(it.exists()) }
        assertTrue(file.exists())
    }
}
