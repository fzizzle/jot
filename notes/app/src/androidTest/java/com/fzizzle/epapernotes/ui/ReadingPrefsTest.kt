package com.fzizzle.epapernotes.ui

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.fzizzle.epapernotes.ink.StrokeSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadingPrefsTest {
    @Test fun penAndHighlighterStylesPersistAndDefaultCleanly() {
        val context = object : ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
            override fun getSharedPreferences(name: String, mode: Int) =
                baseContext.getSharedPreferences("test-$name", mode)
        }
        val raw = context.getSharedPreferences("reading", Context.MODE_PRIVATE)
        raw.edit().clear().commit()
        val prefs = ReadingPrefs(context)
        fun assertDefaults() {
            assertEquals(StrokeSize.MEDIUM, prefs.penSize)
            assertEquals(StrokeSize.MEDIUM, prefs.highlighterSize)
            assertNull(prefs.penColour)
            assertNull(prefs.highlighterColour)
        }
        assertDefaults()
        prefs.penSize = StrokeSize.BOLD
        prefs.penColour = 0x1f618d
        prefs.highlighterSize = StrokeSize.FINE
        prefs.highlighterColour = 0xff6b9d
        ReadingPrefs(context).apply {
            assertEquals(StrokeSize.BOLD, penSize)
            assertEquals(0x1f618d, penColour)
            assertEquals(StrokeSize.FINE, highlighterSize)
            assertEquals(0xff6b9d, highlighterColour)
            penColour = null
            highlighterColour = null
        }
        assertNull(prefs.penColour)
        assertNull(prefs.highlighterColour)
        raw.edit().putString("penSize", "huge").putInt("penColour", 0x1000000)
            .putInt("highlighterSize", 3).putString("highlighterColour", "pink").commit()
        assertDefaults()
    }
}
