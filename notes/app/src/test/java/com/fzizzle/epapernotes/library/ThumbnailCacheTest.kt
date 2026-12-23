package com.fzizzle.epapernotes.library

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThumbnailCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_000_000L
    private val dir by lazy { tmp.newFolder("thumbs") }
    private val cache by lazy { ThumbnailCache(dir) { now } }

    private fun pdf(path: String, size: Long = 10, modified: Long = 5) =
        PdfEntry(File(path), File(path).nameWithoutExtension, size, modified)

    private fun prefix(f: File) = f.name.substringBefore('-')

    @Test fun changedFileGetsANewName() {
        val a = cache.fileFor(pdf("/s/a.pdf", 10, 5))
        assertEquals(a, cache.fileFor(pdf("/s/a.pdf", 10, 5)))
        assertNotEquals(a, cache.fileFor(pdf("/s/a.pdf", 11, 5)))
        assertNotEquals(a, cache.fileFor(pdf("/s/a.pdf", 10, 6)))
        assertEquals(prefix(a), prefix(cache.fileFor(pdf("/s/a.pdf", 11, 6))))
        assertNotEquals(prefix(a), prefix(cache.fileFor(pdf("/s/b.pdf"))))
        assertTrue(Regex("[0-9a-f]{16}-10-5\\.png").matches(a.name))
    }

    @Test fun storeReplacesTheOldThumbnail() {
        val old = pdf("/s/a.pdf", 10, 5)
        val new = pdf("/s/a.pdf", 12, 7)
        val other = pdf("/s/b.pdf")
        assertNull(cache.cached(old))
        cache.store(old, byteArrayOf(1))
        cache.store(other, byteArrayOf(3))
        assertEquals(1, cache.cached(old)!!.readBytes().size)
        cache.store(new, byteArrayOf(2, 2))
        assertNull(cache.cached(old))
        assertEquals(2, cache.cached(new)!!.readBytes().size)
        assertTrue(cache.cached(other) != null)
        assertTrue(dir.list()!!.none { it.endsWith(".tmp") })
    }

    private fun real(name: String): PdfEntry {
        val f = tmp.newFile(name)
        return PdfEntry(f, f.nameWithoutExtension, 10, 5)
    }

    @Test fun pruneRemovesThumbnailsOfMissingFiles() {
        val gone = real("gone.pdf")
        cache.store(gone, byteArrayOf(1))
        gone.file.delete()
        cache.pruneMissing()
        assertNull(cache.cached(gone))
        assertTrue(dir.list()!!.none { it.endsWith(".path") })
    }

    /**
     * The app started with the memory card out: none of the card's PDFs can be found, but
     * they aren't deleted. Their thumbnails must still be there when the card is back.
     */
    @Test fun pruneKeepsThumbnailsWhoseStorageIsOut() {
        val onCard = pdf("/storage/3331-3031/Workbooks/a.pdf")
        val deleted = real("gone.pdf")
        cache.store(onCard, byteArrayOf(1))
        cache.store(deleted, byteArrayOf(2))
        cache.pruneMissing(exists = { false }, storageIn = { !it.path.startsWith("/storage/3331-3031") })
        assertTrue(cache.cached(onCard) != null)
        assertNull(cache.cached(deleted))
    }

    @Test fun storeSweepsOnlyThisFilesOlderVersions() {
        val old = pdf("/s/a.pdf", 10, 5)
        val others = listOf(pdf("/s/b.pdf"), pdf("/s/c.pdf", 3, 3))
        others.forEach { cache.store(it, byteArrayOf(9)); cache.storeFacts(it, PdfFacts(2, false)) }
        cache.store(old, byteArrayOf(1))
        cache.storeFacts(old, PdfFacts(4, true))
        cache.store(pdf("/s/a.pdf", 12, 7), byteArrayOf(2))
        assertNull(cache.cached(old))
        assertNull(cache.facts(old))
        others.forEach { assertTrue(cache.cached(it) != null); assertEquals(PdfFacts(2, false), cache.facts(it)) }
    }

    @Test fun factsAreStoredBesideTheThumbnail() {
        val a = pdf("/s/a.pdf", 10, 5)
        assertNull(cache.facts(a))
        cache.store(a, byteArrayOf(1))
        cache.storeFacts(a, PdfFacts(30, true))
        assertEquals(PdfFacts(30, true), cache.facts(a))
        assertTrue(cache.cached(a) != null)
    }

    /** The facts are of one version of the file: a changed file has none until it's looked at again. */
    @Test fun aChangedFileHasNoFactsYet() {
        val old = pdf("/s/a.pdf", 10, 5)
        val new = pdf("/s/a.pdf", 12, 7)
        cache.store(old, byteArrayOf(1))
        cache.storeFacts(old, PdfFacts(30, false))
        assertNull(cache.facts(new))
        cache.store(new, byteArrayOf(2))
        assertNull(cache.facts(old)) // swept with the old thumbnail
    }

    @Test fun pruneRemovesOrphanedFacts() {
        val gone = real("gone.pdf")
        cache.store(gone, byteArrayOf(1))
        cache.storeFacts(gone, PdfFacts(3, true))
        gone.file.delete()
        cache.pruneMissing()
        assertNull(cache.facts(gone))
        assertTrue(dir.list()!!.none { it.endsWith(".facts") })
    }

    // ---- Facts with no thumbnail beside them (the list view draws no pictures)

    @Test fun factsWithNoThumbnailOutliveThePrune() {
        val live = real("live.pdf")
        cache.storeFacts(live, PdfFacts(3, true))
        cache.pruneMissing()
        assertEquals(PdfFacts(3, true), cache.facts(live))
    }

    @Test fun pruneRemovesFactsWithNoThumbnailOnceTheFileIsGone() {
        val gone = real("gone.pdf")
        cache.storeFacts(gone, PdfFacts(3, true))
        gone.file.delete()
        cache.pruneMissing()
        assertNull(cache.facts(gone))
        assertTrue(dir.list()!!.none { it.endsWith(".path") || it.endsWith(".facts") })
    }

    @Test fun factsAloneSweepTheOlderVersion() {
        val old = pdf("/s/a.pdf", 10, 5)
        val new = pdf("/s/a.pdf", 12, 7)
        cache.store(old, byteArrayOf(1))
        cache.storeFacts(old, PdfFacts(3, false))
        cache.storeFacts(new, PdfFacts(4, false))
        assertNull(cache.cached(old))
        assertNull(cache.facts(old))
        assertEquals(PdfFacts(4, false), cache.facts(new))
    }

    @Test fun factsKeepTheThumbnailOfTheSameVersion() {
        val a = pdf("/s/a.pdf")
        cache.store(a, byteArrayOf(1))
        cache.storeFacts(a, PdfFacts(3, false))
        cache.storeFacts(a, PdfFacts(3, true))
        assertTrue(cache.cached(a) != null)
    }

    // ---- The folder is read once, not for every thumbnail

    /** Counts how often the cache folder is read. */
    private class CountedDir(dir: File) : File(dir.path) {
        var reads = 0
        override fun list(): Array<String>? { reads++; return super.list() }
        override fun list(filter: java.io.FilenameFilter?): Array<String>? { reads++; return super.list(filter) }
        override fun listFiles(): Array<File>? { reads++; return super.listFiles() }
    }

    @Test fun storingManyReadsTheFolderOnce() {
        val counted = CountedDir(dir)
        val cache = ThumbnailCache(counted) { now }
        repeat(50) {
            cache.store(pdf("/s/$it.pdf"), byteArrayOf(1))
            cache.storeFacts(pdf("/s/$it.pdf"), PdfFacts(1, false))
        }
        assertTrue("read ${counted.reads} times", counted.reads <= 1)
    }

    /** Versions left by an earlier run of the app, more than one of them, are swept too. */
    @Test fun versionsFromAnEarlierRunAreSwept() {
        val old = pdf("/s/a.pdf", 10, 5)
        cache.store(old, byteArrayOf(1))
        cache.storeFacts(old, PdfFacts(1, false))
        val older = File(dir, cache.fileFor(pdf("/s/a.pdf", 9, 4)).name).apply { writeBytes(byteArrayOf(1)) }
        val other = pdf("/s/b.pdf")
        cache.store(other, byteArrayOf(1))

        val restarted = ThumbnailCache(dir) { now }
        val new = pdf("/s/a.pdf", 12, 7)
        restarted.store(new, byteArrayOf(2))
        assertNull(restarted.cached(old))
        assertNull(restarted.facts(old))
        assertFalse(older.exists())
        assertTrue(restarted.cached(new) != null)
        assertTrue(restarted.cached(other) != null)
    }

    /** Each new version sweeps the one before, going back to an earlier one included. */
    @Test fun aFilePutBackAsItWasIsKept() {
        val a = pdf("/s/a.pdf", 10, 5)
        val b = pdf("/s/a.pdf", 12, 7)
        cache.store(a, byteArrayOf(1))
        cache.store(b, byteArrayOf(2))
        cache.store(a, byteArrayOf(3))
        assertTrue(cache.cached(a) != null)
        assertNull(cache.cached(b))
    }

    /** Android may empty the app's cache folder at any time. */
    @Test fun theFolderEmptiedMeanwhileIsFilledAgain() {
        val a = pdf("/s/a.pdf")
        cache.store(a, byteArrayOf(1))
        dir.deleteRecursively()
        assertNull(cache.cached(a))
        cache.store(a, byteArrayOf(1))
        assertTrue(cache.cached(a) != null)
        assertTrue(dir.list()!!.any { it.endsWith(".path") })
    }

    @Test fun pruneKeepsLiveOnes() {
        val live = real("live.pdf")
        val gone = real("gone.pdf")
        cache.store(live, byteArrayOf(1))
        cache.store(gone, byteArrayOf(1))
        gone.file.delete()
        cache.pruneMissing()
        assertTrue(cache.cached(live) != null)
        assertNull(cache.cached(gone))
    }

    @Test fun pruneRunsAtMostDaily() {
        val a = real("a.pdf")
        cache.store(a, byteArrayOf(1))
        cache.pruneMissing()
        a.file.delete()
        now += 60_000
        cache.pruneMissing() // too soon
        assertTrue(cache.cached(a) != null)
        now += 24 * 60 * 60 * 1000L
        cache.pruneMissing()
        assertNull(cache.cached(a))
    }

    @Test fun pruneClearsOldTempFiles() {
        now = System.currentTimeMillis()
        val old = File(dir, ".thumb1.tmp").apply { writeBytes(byteArrayOf(1)); setLastModified(now - 2 * 3600_000L) }
        val fresh = File(dir, ".thumb2.tmp").apply { writeBytes(byteArrayOf(1)); setLastModified(now - 60_000L) }
        cache.pruneMissing()
        assertFalse(old.exists())
        assertTrue(fresh.exists())
    }

    @Test fun twoStoresAtOnceLeaveAWholePng() {
        val a = pdf("/s/a.pdf")
        val x = ByteArray(200_000) { 1 }
        val y = ByteArray(300_000) { 2 }
        repeat(20) {
            val go = java.util.concurrent.CountDownLatch(1)
            val ts = listOf(x, y).map { b -> Thread { go.await(); cache.store(a, b) }.apply { start() } }
            go.countDown()
            ts.forEach { it.join() }
            val got = cache.cached(a)!!.readBytes()
            assertTrue(got.contentEquals(x) || got.contentEquals(y))
        }
        assertTrue(dir.list()!!.none { it.endsWith(".tmp") })
    }

    /**
     * Review 2.3: with no limit on height, a few very tall first pages overflowed the picture
     * memory, and the loader then drew tiles again and again.
     */
    @Test fun tallPageGetsANarrowerThumbnail() {
        // Made at the size a tile shows them (lighter thumbnails plan, decision 3): 240 by at most 340.
        assertEquals(240, THUMB_WIDTH_PX)
        assertEquals(340, THUMB_MAX_HEIGHT_PX)
        assertEquals(240, thumbWidthPx(612f, 792f)) // an ordinary page
        assertEquals(240, thumbWidthPx(960f, 540f)) // a slide
        assertEquals(240, thumbWidthPx(240f, 340f)) // exactly at the limit
        assertEquals(226, thumbWidthPx(300f, 450f)) // a little taller: a little narrower
        // A long page, but not so long that the 20 px floor is reached (that's the next line).
        val narrow = thumbWidthPx(300f, 3000f)
        assertTrue("$narrow px wide", narrow > 20 && narrow * 3000f / 300f <= THUMB_MAX_HEIGHT_PX)
        assertEquals(20, thumbWidthPx(300f, 600_000f)) // never too thin to see
        assertEquals(THUMB_WIDTH_PX, thumbWidthPx(0f, 0f)) // a page with no size: nothing to work out
    }
}
