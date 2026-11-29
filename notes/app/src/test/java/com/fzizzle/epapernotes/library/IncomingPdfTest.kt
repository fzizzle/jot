package com.fzizzle.epapernotes.library

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IncomingPdfTest {
    private val tablet = File("/storage/emulated/0")
    private val card = File("/storage/1A2B-3C4D")
    private val volumes = listOf(Volume("Tablet", tablet, true), Volume("Card", card, false))

    private fun file(path: String) = IncomingPdf.fileFor("file", null, path, null, null, volumes)
    private fun document(id: String) =
        IncomingPdf.fileFor("content", "com.android.externalstorage.documents", null, id, null, volumes)

    @Test fun aFileLinkIsItsPath() {
        assertEquals(File(tablet, "A.PDF"), file("$tablet/A.PDF"))
    }

    @Test fun aStorageDocumentOnTheTabletIsFound() {
        assertEquals(File(tablet, "Documents/a.pdf"), document("primary:Documents/a.pdf"))
    }

    @Test fun aStorageDocumentOnTheCardIsFound() {
        assertEquals(File(card, "Notes/a.pdf"), document("1A2B-3C4D:Notes/a.pdf"))
    }

    @Test fun aMediaStorePathIsUsed() {
        val pdf = File(tablet, "a.pdf")
        assertEquals(pdf, IncomingPdf.fileFor("content", "media", null, null, pdf.path, volumes))
    }

    private fun boox(path: String) = IncomingPdf.fileFor("content", "com.onyx.onyx.fileprovider", path, null, null, volumes)

    @Test fun theBooxFileManagersTabletLinkIsFound() {
        // As the tablet sent it: content://com.onyx.onyx.fileprovider/external/Download/Plan.pdf
        assertEquals(File(tablet, "Download/Plan.pdf"), boox("/external/Download/Plan.pdf"))
    }

    @Test fun theBooxFileManagersWholePathLinkIsFound() {
        assertEquals(File(card, "Notes/a.pdf"), boox("/root$card/Notes/a.pdf"))
        assertEquals(File(tablet, "a.pdf"), boox("/root$tablet/a.pdf"))
    }

    @Test fun aBooxLinkCantClimbOutOrReachPrivateFiles() {
        assertNull(boox("/external/../../data/x.pdf"))
        assertNull(boox("/root/data/data/a.pdf"))
        assertNull(boox("/files/a.pdf"))
        assertNull(boox("/external"))
        assertNull(boox(null.toString()))
    }

    @Test fun aPathOutsideTheStorageVolumesIsRefused() {
        assertNull(file("/data/data/a.pdf"))
        assertNull(file("$tablet/../../data/x.pdf"))
        assertNull(file("$tablet/./a.pdf"))
        assertNull(file("relative.pdf"))
        assertNull(document("primary:../a.pdf"))
    }

    @Test fun onlyPdfsAreOpened() {
        assertNull(file("$tablet/a.txt"))
    }

    @Test fun anUnknownLinkGivesNull() {
        assertNull(IncomingPdf.fileFor("content", "mail", "$tablet/a.pdf", null, null, volumes))
        assertNull(document("missing:a.pdf"))
    }

    @Test fun aSecondCopyOfTheSameNameGetsANumber() {
        assertEquals("Lecture 3.pdf", IncomingPdf.inboxName("Lecture 3.pdf") { false })
        assertEquals("Lecture 3 (2).pdf", IncomingPdf.inboxName("Lecture 3.pdf") { it == "Lecture 3.pdf" })
        assertEquals("Opened.pdf", IncomingPdf.inboxName(null) { false })
        assertEquals("Opened.pdf", IncomingPdf.inboxName("") { false })
    }

    @Test fun aNameWithASlashOrALeadingDotIsMadeSafe() {
        assertEquals("_week_one.pdf", IncomingPdf.inboxName(".week/one") { false })
    }
}
