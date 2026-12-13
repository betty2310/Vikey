package app.vikey.ime

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * Clipboard history, like Gboard's but with no time limit: every text copied while Vikey is the keyboard, newest first,
 * kept on the phone only (the app has no Internet permission). When the texts pass [maxBytes] (about 10 MB), the
 * oldest go: unpinned ones first, pinned ones only when the newest copy and the pinned texts are over the limit.
 * Not thread-safe: the keyboard uses it on the main thread; [entries] is an unchanging list, saved on a background thread.
 */
class ClipboardHistory(private val maxBytes: Long = MAX_BYTES) {
    data class Entry(val text: String, val time: Long, val pinned: Boolean = false) {
        val bytes: Long = text.toByteArray(Charsets.UTF_8).size.toLong()
    }

    companion object {
        const val MAX_BYTES = 10L * 1024 * 1024
        private const val FORMAT = 1
    }

    var entries: List<Entry> = emptyList(); private set
    /** The texts' size in UTF-8, the measure for [maxBytes]. */
    var bytes = 0L; private set

    /** A new copy goes on top (a text copied again moves up and keeps its pin). False when nothing changed. */
    fun add(text: String, time: Long): Boolean {
        if (text.isBlank() || entries.firstOrNull()?.text == text) return false
        val old = entries.firstOrNull { it.text == text }
        val e = Entry(text, time, old?.pinned ?: false)
        if (e.bytes > maxBytes) return false
        set(listOf(e) + entries.filter { it.text != text })
        return true
    }

    fun remove(text: String) = set(entries.filter { it.text != text })
    fun setPinned(text: String, pinned: Boolean) = set(entries.map { if (it.text == text) it.copy(pinned = pinned) else it })

    private fun set(list: List<Entry>) {
        val kept = list.toMutableList()
        var total = kept.sumOf { it.bytes }
        while (total > maxBytes && kept.isNotEmpty()) {
            // never the newest (the copy just made); an older unpinned one if there is one, else the oldest pinned one
            val i = (kept.lastIndex downTo 1).firstOrNull { !kept[it].pinned } ?: kept.lastIndex
            total -= kept.removeAt(i).bytes
        }
        entries = kept; bytes = total
    }

    fun load(file: File) {
        if (!file.exists()) { set(emptyList()); return }
        try {
            DataInputStream(file.inputStream().buffered()).use { s ->
                if (s.readInt() != FORMAT) { set(emptyList()); return }
                val n = s.readInt()
                set(List(n) {
                    val time = s.readLong(); val pinned = s.readBoolean()
                    val b = ByteArray(s.readInt()); s.readFully(b)
                    Entry(String(b, Charsets.UTF_8), time, pinned)
                })
            }
        } catch (_: Exception) { set(emptyList()) }   // a damaged file: start over rather than lose the keyboard
    }

    /** Writes [entries] (as read earlier) through a temporary file, so a crash mid-write never leaves half a history. */
    fun save(entries: List<Entry>, file: File) {
        val tmp = File(file.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { s ->
            s.writeInt(FORMAT); s.writeInt(entries.size)
            for (e in entries) {
                val b = e.text.toByteArray(Charsets.UTF_8)
                s.writeLong(e.time); s.writeBoolean(e.pinned); s.writeInt(b.size); s.write(b)
            }
        }
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}
