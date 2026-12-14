package app.vikey.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class EmailBookTests {
    @Test fun learnsEveryAddressAndRanksByUse() {
        var saved = ""
        val book = EmailBook({ saved }) { saved = it }
        book.learn("mail me at betty@gmail.com.", 1)                        // the sentence's . is not part of it
        book.learn("work: huynh.dh2310@outlook.com, home: Betty@Gmail.com", 2)
        assertEquals(listOf("Betty@Gmail.com", "huynh.dh2310@outlook.com"), book.matches(""))
        assertEquals(listOf("huynh.dh2310@outlook.com"), book.matches("HU"))
        assertEquals(emptyList<String>(), book.matches("betty@gmail.com"))   // nothing to add to a finished address
        // what was saved comes back the same after a restart
        assertEquals(book.entries, EmailBook({ saved }) { }.entries)
    }

    @Test fun forgetRemovesAnAddress() {
        var saved = ""
        val book = EmailBook({ saved }) { saved = it }
        book.learn("a@x.io b@y.vn", 1)
        book.forget("A@X.IO")
        assertEquals(listOf("b@y.vn"), book.matches(""))
    }
}
