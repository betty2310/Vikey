package app.vikey.ime

import java.text.BreakIterator
import kotlin.math.floor

/** Delete held down: letters first, then whole words, both speeding up. Sliding left picks words instead ([WordSlide]).
 *  betty2310 asked for it; the timings are the ones she tried in a demo. */
object HeldDelete {
    /** From the press to the second letter, and to the first whole word (ms). */
    const val REPEATS_AFTER = 400L
    const val WORDS_AFTER = 1200L
    /** The stop at the start of a line, before the hold goes on into the line above. */
    const val LINE_PAUSE = 400L
    /** Between two words while the finger rests at the keyboard's left edge, and at its right edge, where words come back. */
    const val EDGE_GAP = 150L
    const val BACK_GAP = 250L

    /** The wait after the nth letter or word of a hold (from 0). */
    fun letterGap(n: Int) = maxOf(50L, 90L - 4 * n)
    fun wordGap(n: Int) = maxOf(100L, 200L - 10 * n)

    /** How much of the end of `text` is one step: the spaces and the word before them with its punctuation; or one emoji;
     *  or one line break. In an address, its last part: one step must not take all of it. */
    fun lastWord(text: String, address: Boolean = false): Int {
        var i = text.length
        if (text.endsWith('\n')) return 1
        while (i > 0 && text[i - 1] == ' ') i--
        var inPart = false
        val end = i
        while (i > 0 && text[i - 1] != ' ' && text[i - 1] != '\n') {
            val n = lastGrapheme(text.substring(0, i))
            val emoji = isEmoji(text.codePointAt(i - n))
            val mark = address && text[i - 1] in "/.@?&=#"
            if (i < end && (emoji || mark && inPart)) break
            i -= n
            if (emoji) break
            if (!mark) inPart = true
        }
        return text.length - i
    }

    /** Where each step back from the end of `text` lands, the nearest first. */
    fun stops(text: String, address: Boolean = false): List<Int> {
        val stops = ArrayList<Int>()
        var at = text.length
        while (at > 0) { at -= lastWord(text.substring(0, at), address); stops.add(at) }
        return stops
    }

    /** The last character as people see it: an emoji is several code units. */
    fun lastGrapheme(text: String): Int {
        val tail = text.takeLast(40)
        val it = BreakIterator.getCharacterInstance(); it.setText(tail)
        val end = tail.length; val start = it.preceding(end)
        return if (start == BreakIterator.DONE) 1 else end - start
    }

    private fun isEmoji(c: Int) = c >= 0x2190 && Character.getType(c) == Character.OTHER_SYMBOL.toInt()   // not ° or ©
}

/** The finger sliding from a held Delete: `n` words to its left are picked; below 0, words that the hold took come back.
 *  There are `left` words to pick and `right` to bring back. `x`, `zero` (where n turns from 0 to -1) and `step` in px. */
class WordSlide(val left: Int, val right: Int, private var zero: Float, private val step: Float) {
    var n = 0; private set

    /** Whether the finger at x picks another number of words. */
    fun move(x: Float): Boolean {
        val finger = (zero - x) / step
        val at = finger.coerceIn(-right.toFloat(), left + 0.9f)
        zero += (at - finger) * step   // past the last word the finger may go on: the way back starts at once
        // the way back needs a little more, so that a resting finger doesn't flicker between two words
        val next = if (at >= n + 1) floor(at).toInt() else if (at < n - 0.25f) floor(at + 0.25f).toInt() else n
        if (next == n) return false
        n = next
        return true
    }

    /** One word more (1) or less (-1) without a move. */
    fun further(by: Int): Boolean {
        if (n + by !in -right..left) return false
        n += by; zero += by * step
        return true
    }
}
