package app.vikey.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldDeleteTests {
    private fun steps(text: String, address: Boolean = false): List<String> {
        var end = text.length
        return HeldDelete.stops(text, address).map { at -> text.substring(at, end).also { end = at } }
    }

    @Test fun aWordGoesWithItsPunctuationAndSpaces() {
        assertEquals(listOf("thoại,  ", "điện "), steps("điện thoại,  "))
        assertEquals(listOf("25°C"), steps("25°C"))
        assertEquals(emptyList<String>(), steps(""))
    }

    @Test fun eachEmojiIsAStep() {
        assertEquals(listOf("😂", "😂", "quá", "vui "), steps("vui quá😂😂"))
        assertEquals(listOf("👍🏽 ", "❤️", "ok "), steps("ok ❤️👍🏽 "))
    }

    @Test fun aLineBreakIsAStepOfItsOwn() {
        assertEquals(listOf("ba", "\n", "\n", "hai ", "một "), steps("một hai \n\nba"))
        assertEquals(listOf("  ", "\n", "a"), steps("a\n  "))
    }

    @Test fun anAddressGoesPartByPart() {
        assertEquals(listOf("b?", "a/", "vn/", "shop.", "https://"), steps("https://shop.vn/a/b?", address = true))
        assertEquals(listOf("com", "gmail.", "betty@"), steps("betty@gmail.com", address = true))
        assertEquals(listOf("https://shop.vn/a"), steps("https://shop.vn/a"))
    }

    @Test fun theFingerPicksWordsAndGivesThemBack() {
        val s = WordSlide(left = 3, right = 1, zero = 100f, step = 10f)
        fun at(x: Float): Int { s.move(x); return s.n }
        assertEquals(0, at(91f)); assertEquals(1, at(90f)); assertEquals(3, at(65f))
        assertEquals(3, at(0f))                                   // far past the last word…
        assertEquals(2, at(15f))                                  // …the way back starts there
        assertFalse(s.move(14f)); assertFalse(s.move(16f))        // resting
        assertEquals(-1, at(90f)); assertEquals(-1, at(200f)); assertEquals(0, at(189f))
    }

    @Test fun theEdgeGoesOnUntilTheTextEnds() {
        val s = WordSlide(left = 3, right = 1, zero = 100f, step = 10f)
        s.move(85f)
        assertTrue(s.further(1)); assertTrue(s.further(1)); assertFalse(s.further(1))
        assertFalse(s.move(85f)); assertEquals(3, s.n)
        s.move(97f); assertEquals(2, s.n)
        while (s.further(-1)) {}
        assertEquals(-1, s.n)
    }
}
