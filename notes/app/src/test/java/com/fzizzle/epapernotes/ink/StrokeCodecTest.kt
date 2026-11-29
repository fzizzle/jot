package com.fzizzle.epapernotes.ink

import java.util.Locale
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StrokeCodecTest {

    @Test fun colouredStrokeEmitsPn4AndRoundTrips() {
        for ((kind, scale, colour) in listOf(Triple(StrokeKind.PEN, 1.5f, 0x1f618d), Triple(StrokeKind.HIGHLIGHTER, .65f, 0x4ce062))) {
            for (minimum in listOf(null, 1.95f)) {
                val stroke = Stroke(kind, pen.points.take(1), scale, minimum, colour)
                val encoded = StrokeCodec.encode(stroke)
                assertEquals("pn4", encoded.substringBefore(' '))
                assertEquals(stroke, StrokeCodec.decode(encoded))
                val plain = stroke.copy(colour = null)
                assertEquals(if (minimum == null) "pn2" else "pn3", StrokeCodec.encode(plain).substringBefore(' '))
                assertEquals(plain, StrokeCodec.decode(StrokeCodec.encode(plain)))
            }
        }
        assertNull(StrokeCodec.decode("pn1 pen 1,2,1")!!.colour)
    }

    @Test fun badHexColourInPn4IsNull() {
        for (hex in listOf("12345", "1234567", "12345g", "-12345", "#1f618d"))
            assertNull(StrokeCodec.decode("pn4 pen 1 1.95 $hex 1,2,1"))
    }

    @Test fun decodesRandomPn4StrokesExactlyAsReference() {
        val random = Random(83)
        repeat(500) {
            val legacy = StrokeCodec.encode(pen.copy(widthScale = random.nextFloat()))
            val colour = random.nextInt(0x1000000)
            val encoded = legacy.split(' ', limit = 4)
            val hex = colour.toString(16).padStart(6, '0').uppercase(Locale.ROOT)
            assertEquals(referenceDecode(legacy)!!.copy(minWidth = 1.95f, colour = colour),
                StrokeCodec.decode("pn4 pen ${encoded[2]} 1.950 $hex ${encoded[3]}"))
        }
    }

    private val pen = Stroke(StrokeKind.PEN, listOf(StrokePoint(10f, 20.5f, 0.25f), StrokePoint(11.126f, 21f, 1f)))

    @Test fun encodesPen() = assertEquals("pn2 pen 1.000 10.00,20.50,0.250 11.13,21.00,1.000", StrokeCodec.encode(pen))

    @Test fun readsPn1AsWidthOne() =
        assertEquals(1f, StrokeCodec.decode("pn1 pen 1.00,2.00,0.500")!!.widthScale, 0f)

    @Test fun widthScaleRoundTrips() {
        val s = Stroke(StrokeKind.PEN, listOf(StrokePoint(10f, 20.5f, 0.25f)), widthScale = 1.5f)
        assertEquals(s, StrokeCodec.decode(StrokeCodec.encode(s)))
    }

    /** A stroke with its own minimum width (pen ink written on a page shown small) is pn3; others stay pn2. */
    @Test fun minWidthRoundTripsAsPn3() {
        val s = pen.copy(minWidth = 1.95f)
        assertEquals("pn3 pen 1.000 1.950 10.00,20.50,0.250 11.13,21.00,1.000", StrokeCodec.encode(s))
        assertEquals(s.copy(points = StrokeCodec.decode(StrokeCodec.encode(s))!!.points), StrokeCodec.decode(StrokeCodec.encode(s)))
        assertEquals(1.95f, StrokeCodec.decode(StrokeCodec.encode(s))!!.minWidth!!, 0f)
    }

    @Test fun pn2HasNoMinWidth() = assertNull(StrokeCodec.decode("pn2 pen 1.000 1.00,2.00,0.500")!!.minWidth)

    @Test fun pn3WithoutPointsIsNull() = assertNull(StrokeCodec.decode("pn3 pen 1.000 1.950"))

    @Test fun roundTrip() = assertEquals(2, StrokeCodec.decode(StrokeCodec.encode(pen))!!.points.size)

    @Test fun highlighterKind() =
        assertEquals(StrokeKind.HIGHLIGHTER, StrokeCodec.decode("pn1 hl 1.00,2.00,0.500")!!.kind)

    @Test fun singlePointStroke() = assertEquals(1, StrokeCodec.decode("pn1 pen 5.00,5.00,0.100")!!.points.size)

    @Test fun unknownVersionIsNull() = assertNull(StrokeCodec.decode("pn9 pen 1,2,3"))

    @Test fun garbageIsNull() = assertNull(StrokeCodec.decode("pn1 pen 1.00,abc"))

    @Test fun emptyPointsIsNull() = assertNull(StrokeCodec.decode("pn1 pen"))

    /** The decoder before it was made fast: plain split and toFloatOrNull. The fast one must agree with it exactly. */
    private fun referenceDecode(text: String): Stroke? {
        val parts = text.trim().split(' ')
        val version2 = parts.firstOrNull() == "pn2"
        if (!version2 && parts.firstOrNull() != "pn1") return null
        val pointsFrom = if (version2) 3 else 2
        if (parts.size <= pointsFrom) return null
        val kind = when (parts[1]) { "pen" -> StrokeKind.PEN; "hl" -> StrokeKind.HIGHLIGHTER; else -> return null }
        val widthScale = if (version2) parts[2].toFloatOrNull() ?: return null else 1f
        val points = parts.drop(pointsFrom).map { t ->
            val n = t.split(',')
            if (n.size != 3) return null
            StrokePoint(n[0].toFloatOrNull() ?: return null, n[1].toFloatOrNull() ?: return null, n[2].toFloatOrNull() ?: return null)
        }
        return Stroke(kind, points, widthScale)
    }

    private fun assertSameAsReference(text: String) {
        val expected = referenceDecode(text)
        val actual = StrokeCodec.decode(text)
        assertEquals(text, expected, actual)
        // Same bits too, so -0.0 and 0.0 aren't taken for each other.
        expected?.points?.zip(actual!!.points)?.forEach { (e, a) ->
            assertEquals(text, e.x.toRawBits(), a.x.toRawBits())
            assertEquals(text, e.y.toRawBits(), a.y.toRawBits())
            assertEquals(text, e.pressure.toRawBits(), a.pressure.toRawBits())
        }
    }

    @Test fun decodesExactlyAsBeforeOnRandomStrokes() {
        val r = Random(7)
        repeat(3000) {
            val points = List(r.nextInt(1, 40)) { StrokePoint(r.nextFloat() * 1600f - 50f, r.nextFloat() * 2400f - 50f, r.nextFloat()) }
            val kind = if (r.nextBoolean()) StrokeKind.PEN else StrokeKind.HIGHLIGHTER
            assertSameAsReference(StrokeCodec.encode(Stroke(kind, points, r.nextFloat() * 3f)))
        }
    }

    @Test fun decodesExactlyAsBeforeOnUnusualText() {
        listOf(
            "pn2 pen 1.000 -0.00,0.00,0.000", "pn2 pen 1 10,20,1", "pn2 pen 1.5 .5,5.,0.5", "pn2 pen 1.000 +1.00,2.00,0.500",
            "pn2 pen 1.000 1e2,2.00,0.500", "pn2 pen 1.000 123456789.123,2.00,0.5", "pn2 pen 1.000 0.12345678901,1,1",
            "pn2 pen 1.000 NaN,1,1", "pn2 pen 1.000 1.00,2.00", "pn2 pen 1.000 1.00,2.00,0.5,7", "pn2 pen 1.000  1.00,2.00,0.5",
            "pn2 pen 1.000 1.00,2.00,0.5 ", " pn2 pen 1.000 1.00,2.00,0.5", "pn2 pen 1.000 1.00,,0.5", "pn2 pen 1.000 -,1,1",
            "pn2 pen 1.000 1.-0,1,1", "pn2 pen x 1,1,1", "pn1 hl 3.25,4.5,0.125 7,8,9", "pn2 pen 1.000 99999999,1,1",
            "pn2 pen 1.000 16777217,1,1", "pn2 pen 1.000 1.00\t,2,3",
        ).forEach { assertSameAsReference(it) }
    }

    @Test fun ignoresDeviceLocale() {
        val old = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("pn2 pen 1.000 10.00,20.50,0.250 11.13,21.00,1.000", StrokeCodec.encode(pen))
        } finally {
            Locale.setDefault(old)
        }
    }
}
