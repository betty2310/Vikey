package app.vikey.ime

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class ClipboardHistoryTests {
    @Test fun overTheLimitTheOldestUnpinnedGoFirst() {
        val h = ClipboardHistory(maxBytes = 10)
        h.add("aaaa", 1); h.add("bbbb", 2); h.setPinned("aaaa", true)
        h.add("cccc", 3)   // 12 bytes: "bbbb" is the oldest unpinned, so it goes; the older pinned "aaaa" stays
        assertEquals(listOf("cccc", "aaaa"), h.entries.map { it.text })
        assertEquals(8L, h.bytes)
        h.add("ddddddddd", 4)   // 9 bytes: only room for itself, the pinned one goes too
        assertEquals(listOf("ddddddddd"), h.entries.map { it.text })
    }

    @Test fun aCopyAgainMovesUpAndKeepsItsPin() {
        val h = ClipboardHistory()
        h.add("one", 1); h.add("two", 2); h.setPinned("one", true)
        h.add("one", 3)
        assertEquals(listOf("one" to true, "two" to false), h.entries.map { it.text to it.pinned })
    }

    @Test fun theHistorySurvivesARestart() {
        val file = File.createTempFile("clips", ".bin").also { it.deleteOnExit() }
        val h = ClipboardHistory()
        h.add("xin chào 👋", 1); h.add("line 1\nline 2", 2); h.setPinned("xin chào 👋", true)
        h.save(h.entries, file)
        val again = ClipboardHistory().also { it.load(file) }
        assertEquals(h.entries, again.entries)
        assertEquals(h.bytes, again.bytes)
    }
}
