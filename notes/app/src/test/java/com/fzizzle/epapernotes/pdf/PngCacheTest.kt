package com.fzizzle.epapernotes.pdf

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PngCacheTest {
    @Test fun recentImagesSurviveAndOneInsertCanEvictSeveral() {
        val cache = PngCache(10)
        val first = ByteArray(3)
        cache[1] = first
        cache[2] = ByteArray(3)
        cache[3] = ByteArray(3)
        assertSame(first, cache[1])
        cache[4] = ByteArray(7)
        assertSame(first, cache[1])
        assertNull(cache[2])
        assertNull(cache[3])
    }

    @Test fun replacementRemovalAndOversizeRespectTheBudget() {
        val cache = PngCache(10)
        val keep = ByteArray(4)
        cache[1] = keep
        cache[2] = ByteArray(6)
        cache[2] = ByteArray(4)
        cache[3] = ByteArray(2)
        cache.remove(3)
        cache[2] = ByteArray(11)
        assertNull(cache[2])
        cache[4] = ByteArray(6)
        assertSame(keep, cache[1])
    }
}
