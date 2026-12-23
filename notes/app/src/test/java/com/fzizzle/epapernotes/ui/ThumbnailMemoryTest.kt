package com.fzizzle.epapernotes.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailMemoryTest {
    /** Android's levels, by number: 5, 10 and 15 while the app runs, 20 out of sight, 40 to 80 in the background. */
    @Test fun picturesAreLetGoOnlyWhenMemoryIsShort() {
        for (level in listOf(10, 15, 40, 60, 80)) assertTrue("$level", ThumbnailLoader.memoryIsShort(level))
        for (level in listOf(5, 20)) assertFalse("$level", ThumbnailLoader.memoryIsShort(level))
    }
}
