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

    private fun withPhrases() = book().apply {
        put(Phrase("Lời chào", "Dạ em chào anh/chị, {cursor} ạ"))
        put(Phrase("Số điện thoại", "0912 345 678", "sdt"))
        put(Phrase("Địa chỉ nhà", "Số 12 ngõ 34 Phố Huế, Hà Nội", "dchi"))
    }

    @Test fun theNameMatchesWithoutAccentsFromThreeLetters() {
        val b = withPhrases()
        // the replaced part is what names it: "địa ch", 6 characters, not the words before
        assertEquals("Địa chỉ nhà" to 6, b.find("Giao tới địa ch")?.let { it.phrase.name to it.replace })
        assertEquals("Địa chỉ nhà" to 3, b.find("DIA")?.let { it.phrase.name to it.replace })
        assertNull(b.find("so"))              // one word of 2 letters: too common
        assertEquals("Số điện thoại", b.find("ok so dien")?.phrase?.name)
        assertNull(b.find("xso dien"))        // "xso" is not the name's word "so"
        assertNull(b.find("s dien"))          // an earlier word must be whole
        assertNull(b.find("dia chi "))        // the word ended: nothing is being typed
    }

    @Test fun theReplacedLengthCountsAccentsTypedAsSeparateMarks() {
        // "ị" as i + U+0323: 7 characters on screen fold to 6
        assertEquals(7, withPhrases().find("toi di\u0323a ch")?.replace)
    }

    @Test fun theTextMatchesItsStartFromFourCharacters() {
        val b = withPhrases()
        assertEquals("0912 345 678" to 4, b.find("số của em là 0912")?.let { it.phrase.text to it.replace })
        assertNull(b.find("091"))
        assertNull(b.find("a0912"))           // not from a word's start
        assertNull(b.find("0912 345 678"))    // all of it is typed already
        // "Số 12" starts the address (accents folded), though "Số" alone is not a name match
        assertEquals("Số 12 ngõ".length, b.find("Gửi về Số 12 ngõ")?.replace)
        assertEquals("Lời chào", b.find("Dạ em chào")?.phrase?.name)   // {cursor} is not part of the match
    }

    @Test fun aNameMatchComesBeforeATextMatch() {
        val b = book()
        b.put(Phrase("Ưu tiên", "Thứ tự ưu tiên: an toàn, rồi nhanh"))
        b.put(Phrase("Thứ tự", "1, 2, 3"))
        // "thu tu" starts both the second's text and the first's name: the name wins
        assertEquals("Thứ tự", b.find("thu tu")?.phrase?.name)
    }

    @Test fun onlyLetterShortcutsOfTwoOrMore() {
        assertEquals(listOf(true, false, false, false), listOf("sdt", "s", "sd1", "đc").map(PhraseBook::validShortcut))
    }
}
