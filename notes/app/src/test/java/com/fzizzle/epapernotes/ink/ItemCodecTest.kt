package com.fzizzle.epapernotes.ink

import com.fzizzle.epapernotes.geometry.Affine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemCodecTest {
    @Test fun colouredInkRoundTrips() {
        val item = ink.copy(stroke = ink.stroke.copy(widthScale = .65f, colour = 0x1f618d))
        assertEquals(item, ItemCodec.decode(ItemCodec.encode(item)))
    }

    private val ink = InkItem("0a1b2c3d4e5f", Stroke(StrokeKind.PEN, listOf(StrokePoint(10f, 20f, 0.5f), StrokePoint(30f, 40f, 1f))))
    private val image = ImageItem("ffeeddccbbaa", Box(10f, 20f, 110.5f, 220f), 1, byteArrayOf(1, 2, 3))

    @Test fun inkRoundTrips() = assertEquals(ink, ItemCodec.decode(ItemCodec.encode(ink)))

    @Test fun imageRoundTrips() = assertEquals(image, ItemCodec.decode(ItemCodec.encode(image)))

    /** The journal writes a picture once and names it afterwards (see ChangeJournal). */
    @Test fun imageRoundTripsByName() {
        val text = ItemCodec.encode(image) { "abc" }
        assertTrue(text, text.endsWith(" @abc"))
        assertEquals(image, ItemCodec.decode(text) { name -> image.png.takeIf { name == "abc" } })
    }

    /** A name nobody can turn back into a picture: no item, rather than one without its picture. */
    @Test fun aNameWithoutItsPictureIsRejected() {
        val text = ItemCodec.encode(image) { "abc" }
        assertNull(ItemCodec.decode(text))
        assertNull(ItemCodec.decode(text) { null })
    }

    @Test fun rejectsGarbage() = assertNull(ItemCodec.decode("img x"))

    @Test fun neverContainsSeparators() {
        for (item in listOf(ink, image)) {
            val text = ItemCodec.encode(item)
            assertFalse(text.contains('|'))
            assertFalse(text.contains('\n'))
        }
    }

    @Test fun transformScalesWidth() {
        val moved = ink.transformed(Affine.scale(2f), 2f) as InkItem
        assertEquals(listOf(20f, 60f), moved.stroke.points.map { it.x })
        assertEquals(listOf(40f, 80f), moved.stroke.points.map { it.y })
        assertEquals(2f, moved.stroke.widthScale, 0f)
        assertEquals(ink.id, moved.id)
    }

    @Test fun imageBoxStaysSortedWhenFlipped() {
        val flipped = image.transformed(Affine(-1f, 0f, 0f, -1f, 0f, 0f), 1f) as ImageItem
        assertEquals(Box(-110.5f, -220f, -10f, -20f), flipped.box)
    }

    /** An id with a space or a `|` would split its journal line wrongly, so it's refused. */
    @Test fun encodeRefusesOddIds() {
        for (odd in listOf("", "a b", "a|b", "Abc", "x-1")) {
            val thrown = runCatching { ItemCodec.encode(ink.copy(id = odd)) }.exceptionOrNull()
            assertTrue("'$odd'", thrown is IllegalArgumentException)
        }
        assertEquals("o12", (ItemCodec.decode(ItemCodec.encode(ink.copy(id = "o12"))) as InkItem).id)
    }

    @Test fun idsAreTwelveHexChars() {
        val id = ItemIds.next()
        assertEquals(12, id.length)
        assertEquals(true, id.all { it in '0'..'9' || it in 'a'..'f' })
    }
}
