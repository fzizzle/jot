package com.fzizzle.epapernotes.doc

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSessionsTest {
    private val path = "/OpenSessionsTest/a.pdf"
    private val copy = "/OpenSessionsTest/copy.pdf"
    private val a = OpenSessions.Claim()
    private val b = OpenSessions.Claim()
    private val c = OpenSessions.Claim()

    @After fun letGo() = listOf(a, b, c).forEach(OpenSessions::releaseAll)

    @Test fun turnsComeInTheOrderTheyWereAskedFor() {
        listOf(a, b, c).forEach { OpenSessions.queue(path, it) }
        assertTrue(OpenSessions.awaitTurn(path, a, 0))
        val bHasIt = CountDownLatch(1)
        val waiting = thread { if (OpenSessions.awaitTurn(path, b, 5000)) bHasIt.countDown() }
        assertFalse(bHasIt.await(30, TimeUnit.MILLISECONDS))
        OpenSessions.releaseAll(a)
        assertTrue(bHasIt.await(5, TimeUnit.SECONDS))
        waiting.join()
        assertFalse(OpenSessions.awaitTurn(path, c, 1))
    }

    /** The one that gave up is out of the queue: the owner still has the file, and the next in line isn't held up. */
    @Test fun givingUpChangesNothingForTheOthers() {
        listOf(a, b, c).forEach { OpenSessions.queue(path, it) }
        assertFalse(OpenSessions.awaitTurn(path, b, 1))
        assertFalse(OpenSessions.awaitReleased(path, 1))
        assertTrue(OpenSessions.awaitTurn(path, a, 0))
        OpenSessions.releaseAll(b) // closing, after giving up
        assertFalse(OpenSessions.awaitReleased(path, 1))
        OpenSessions.releaseAll(a)
        assertTrue(OpenSessions.awaitTurn(path, c, 0))
    }

    @Test fun aFileIsClaimedOnlyIfNoOneHasIt() {
        OpenSessions.queue(path, a)
        assertTrue(OpenSessions.tryClaim(copy, a))
        assertTrue(OpenSessions.tryClaim(copy, a)) // its own already
        assertFalse(OpenSessions.tryClaim(copy, b))
        OpenSessions.releaseAll(a)
        assertTrue(OpenSessions.awaitReleased(copy, 0))
        assertTrue(OpenSessions.tryClaim(copy, b))
        assertEquals(setOf(copy), OpenSessions.paths().filter { "OpenSessionsTest" in it }.toSet())
    }
}
