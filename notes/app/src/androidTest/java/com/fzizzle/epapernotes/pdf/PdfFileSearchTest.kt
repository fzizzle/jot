package com.fzizzle.epapernotes.pdf

import androidx.test.platform.app.InstrumentationRegistry
import com.fzizzle.epapernotes.ink.Box
import org.junit.Assert.*
import org.junit.Test

class PdfFileSearchTest {
    private val dir get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    private fun pixels(word: String, query: String, rotate: Int = 0, crop: Box? = null) {
        PdfFile.open(TestPdfs.withText(dir, listOf(listOf(word)), crop, rotate)).use { pdf ->
            val box = pdf.searchPage(0, query).single().single()
            val size = pdf.displaySize(0)
            assertTrue(box.x0 >= 0 && box.y0 >= 0 && box.x1 <= size.width && box.y1 <= size.height)
            val bmp = pdf.render(0, size.width.toInt())
            try {
                assertTrue((box.y0.toInt() until box.y1.toInt()).any { y ->
                    (box.x0.toInt() until box.x1.toInt()).any { x -> TestPdfs.isDark(bmp.getPixel(x, y)) }
                })
            } finally {
                bmp.recycle()
            }
        }
    }

    @Test fun findsTextAndBoxesLandOnRenderedPixels() = pixels("Thermodynamics", "thermo")
    @Test fun rotatedPageBoxesLandOnTheText() {
        for (angle in listOf(90, 270)) pixels("Entropy", "entropy", angle)
    }
    @Test fun croppedPageBoxesLandOnTheText() = pixels("Entropy", "entropy", crop = Box(60f,80f,552f,712f))
    @Test fun ignoresCaseAndDiacritics() {
        pixels("Résumé", "resume")
        pixels("Résumé", "RÉSUMÉ")
    }
    @Test fun wrappedMatchStaysOneHitWithTwoBoxes() {
        PdfFile.open(TestPdfs.withText(dir, listOf(listOf("heat", "transfer")))).use {
            val boxes = it.searchPage(0, "heat transfer").single()
            assertEquals(2, boxes.size)
            assertTrue(boxes.first().y0 < boxes.last().y0)
        }
    }
    @Test fun maxHitsCapsOccurrences() {
        PdfFile.open(TestPdfs.withText(dir, listOf(List(10) { "ion" }))).use {
            assertEquals(3, it.searchPage(0, "ion", 3).size)
        }
    }
    @Test fun earlyExitLeavesNativeTextUsableForTheNextSearch() {
        PdfFile.open(TestPdfs.withText(dir, listOf(listOf("aaaa", "Résumé", "heat", "transfer")))).use {
            repeat(3) { _ ->
                assertEquals(1, it.searchPage(0, "a", 1).size)
                assertEquals(1, it.searchPage(0, "resume").size)
                assertEquals(2, it.searchPage(0, "heat transfer").single().size)
            }
        }
    }

    @Test fun blankQueryAndImageOnlyPageReturnEmpty() {
        val scan = TestPdfs.imageOnly(dir)
        val doc = com.artifex.mupdf.fitz.Document.openDocument(scan.path)
        try {
            val page = doc.loadPage(0)
            try {
                val raw = page.search("hello")
                android.util.Log.i("Notes", "Page.search on an image-only page: " +
                    (raw?.let { "array of size ${it.size}" } ?: "null"))
                assertTrue(raw.isNullOrEmpty())
            } finally {
                page.destroy()
            }
        } finally {
            doc.destroy()
        }
        PdfFile.open(scan).use {
            assertTrue(it.searchPage(0, "   ").isEmpty())
            assertTrue(it.searchPage(0, "hello").isEmpty())
        }
    }

    @Test fun hasTextTellsATextPageFromAnImageOnlyOne() {
        PdfFile.open(TestPdfs.withText(dir, listOf(listOf("Entropy")))).use {
            assertTrue(it.hasText(0))
            assertFalse(it.hasText(5))
        }
        PdfFile.open(TestPdfs.imageOnly(dir)).use {
            assertFalse(it.hasText(0))
        }
    }
}
