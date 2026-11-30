package com.fzizzle.epapernotes.check

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.artifex.mupdf.fitz.Document
import com.fzizzle.epapernotes.pdf.PdfFile
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Not a test of right and wrong: how long Find in document takes on the owner's test copy, for
 * the findings log. It times a search of every page the way the app does it (each page's text
 * read again for every search), then reading the text alone, which is nearly all of it. Lines
 * tagged `FindCheck` in the log. Skipped by the normal run (`-e notPackage …check`), and when
 * the test copy isn't on the tablet. It only reads the PDF.
 *
 * Searching text that was kept (`StructuredText.search`) is not timed: in fitz 1.28.5 that call
 * stops a debug build with "JNI DETECTED ERROR IN APPLICATION … invalid JNI transition frame
 * reference" (tablet, 2026-11-30). `Page.search`, which the app uses, is sound.
 */
@RunWith(AndroidJUnit4::class)
class FindCheck {
    @Test fun searchTimes() {
        val pdf = File("/sdcard/Documents/E-paper Notes test/PWT test copy.pdf")
        assumeTrue("the test copy isn't on the tablet", pdf.isFile)

        // As the app searches: PdfFile.searchPage, page after page.
        PdfFile.open(pdf, inMemory = true).use { file ->
            for (word in listOf(MISSING, COMMON, MISSING)) {
                val perPage = LongArray(file.pageCount)
                var hits = 0
                for (page in 0 until file.pageCount) {
                    val start = SystemClock.elapsedRealtimeNanos()
                    hits += file.searchPage(page, word).size
                    perPage[page] = SystemClock.elapsedRealtimeNanos() - start
                }
                // A file of fewer than five pages is one turn, all of it.
                val fiveInARow = (0..perPage.size - 5).maxOfOrNull { from -> (from until from + 5).sumOf { perPage[it] } } ?: perPage.sum()
                log(
                    "as the app does it, \"$word\": pages=${file.pageCount} hits=$hits total=${ms(perPage.sum())} " +
                        "median page=${ms(perPage.sorted()[perPage.size / 2])} slowest page=${ms(perPage.max())} slowest five in a row=${ms(fiveInARow)}",
                )
            }
        }

        // Reading a page's text, without searching it.
        val doc = Document.openDocument(pdf.path)
        try {
            val reading = LongArray(doc.countPages())
            var letters = 0L
            for (page in reading.indices) {
                val start = SystemClock.elapsedRealtimeNanos()
                val loaded = doc.loadPage(page)
                val text = try {
                    loaded.toStructuredText()
                } finally {
                    loaded.destroy()
                }
                reading[page] = SystemClock.elapsedRealtimeNanos() - start
                try {
                    letters += text.asText().length
                } finally {
                    text.destroy()
                }
            }
            log("reading the text: total=${ms(reading.sum())} slowest page=${ms(reading.max())} letters=$letters")
        } finally {
            doc.destroy()
        }
    }

    private fun ms(ns: Long) = "%.1f ms".format(ns / 1e6)

    private fun log(line: String) = Log.i("FindCheck", line)

    private companion object {
        /** In no document: every page is searched to its end. */
        const val MISSING = "zzqx"
        const val COMMON = "the"
    }
}
