package com.fzizzle.epapernotes.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstUndoneTest {
    private val done = HashSet<Int>()
    private var asked = 0
    private val list = FirstUndone<Int> { asked++; it in done }

    @Test fun inOrderPassingOverWhatIsDone() {
        done += 2
        list.show(listOf(1, 2, 3))
        assertEquals(1, list.first())
        assertEquals(1, list.first()) // still, until it's done
        done += 1
        assertEquals(3, list.first())
        done += 3
        assertNull(list.first())
    }

    /** The point of it: a folder done one item at a time isn't looked through from the top each time. */
    @Test fun aWholeFolderIsLookedThroughOnce() {
        val folder = List(1000) { it }
        while (true) {
            list.show(folder) // as each scroll does, with the same list
            done += list.first() ?: break
        }
        assertEquals(1000, done.size)
        assertTrue("$asked looks", asked <= 2 * folder.size)
    }

    @Test fun anotherListStartsFromItsTop() {
        list.show(listOf(1, 2))
        done += 1
        assertEquals(2, list.first())
        list.show(listOf(5, 6))
        assertEquals(5, list.first())
        list.show(emptyList())
        assertNull(list.first())
    }

    /** Refresh takes items back out of what's done: they come round again, in order. */
    @Test fun againFindsWhatIsNoLongerDone() {
        list.show(listOf(1, 2, 3))
        done += listOf(1, 2, 3)
        assertNull(list.first())
        done -= 2
        list.again()
        assertEquals(2, list.first())
    }
}
