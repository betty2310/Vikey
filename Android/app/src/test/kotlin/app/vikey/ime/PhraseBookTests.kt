package app.vikey.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.util.Calendar

class PhraseBookTests {
    private fun book() = PhraseBook(File.createTempFile("phrases", ".tsv").also { it.delete(); it.deleteOnExit() })

    @Test fun phrasesSurviveARestartWithLineBreaksTabsAndBackslashes() {
        val file = File.createTempFile("phrases", ".tsv").also { it.delete(); it.deleteOnExit() }
        val b = PhraseBook(file)
        // "\n" typed as two characters (a Windows path) must not come back as a line break
        b.put(Phrase("Thư mục", "C:\\new\\tmp", "tm"))
        b.put(Phrase("Địa chỉ\tnhà", "Số 12 ngõ 34\nPhố Huế\n\nHà Nội", "dchi"))
        val again = PhraseBook(file).also { it.load() }
        assertEquals(b.entries, again.entries)
        assertEquals("C:\\new\\tmp", again.entries[1].text)
    }

    @Test fun aNewPhraseGoesOnTopAndMoveKeepsTheRest() {
        val b = book()
        b.put(Phrase("a", "1")); b.put(Phrase("b", "2")); b.put(Phrase("c", "3"))
        assertEquals(listOf("c", "b", "a"), b.entries.map { it.name })
        b.move(0, 2)
        assertEquals(listOf("b", "a", "c"), b.entries.map { it.name })
        b.put(Phrase("A", "1"), 1)   // an edit stays where it is
        assertEquals(listOf("b", "A", "c"), b.entries.map { it.name })
    }

    @Test fun importSkipsSavedTextsAndDropsATakenShortcut() {
        val b = book()
        b.put(Phrase("Phone", "0912 345 678", "sdt"))
        val other = book()
        other.put(Phrase("Phone again", "0912 345 678", "")); other.put(Phrase("Work phone", "024 3333 4444", "sdt")); other.put(Phrase("Bank", "VCB 0123", "stk"))
        assertEquals(2, b.import(other.export()))
        assertEquals(listOf("Phone" to "sdt", "Bank" to "stk", "Work phone" to ""), b.entries.map { it.name to it.shortcut })
    }

    @Test fun aShortcutMatchesOnlyTheWholeKeys() {
        val b = book()
        b.put(Phrase("Address", "Số 12", "dchi"))
        assertEquals("Số 12", b.match("dchi")?.text)
        assertNull(b.match("dch"))
        assertNull(b.match("dchii"))
    }

    @Test fun placeholdersFillAndTheCursorIndexCountsTheFilledText() {
        val now = Calendar.getInstance().apply { set(2026, Calendar.JANUARY, 5, 9, 7) }.time
        // the date before {cursor} is longer than "{date}": the index must count the filled text
        val (text, at) = PhraseBook.fill("Ngày {date}, {cursor} lúc {time}", now)
        assertEquals("Ngày 05/01/2026,  lúc 09:07", text)
        assertEquals("Ngày 05/01/2026, ".length, at)
        assertEquals("Xin chào" to -1, PhraseBook.fill("Xin chào", now))
    }

    @Test fun onlyLetterShortcutsOfTwoOrMore() {
        assertEquals(listOf(true, false, false, false), listOf("sdt", "s", "sd1", "đc").map(PhraseBook::validShortcut))
    }
}
