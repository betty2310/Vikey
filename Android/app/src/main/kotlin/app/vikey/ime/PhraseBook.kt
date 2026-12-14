package app.vikey.ime

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Text saved once (an address, a phone number, a bank account) and put in with one tap. `shortcut`: the keys that
 *  show it as a chip in the strip ("" for none), lowercase ASCII letters. */
data class Phrase(val name: String, val text: String, val shortcut: String = "")

/**
 * Quick phrases (betty2310): the top bar's panel lists them, a typed shortcut shows one as a chip. In the order the user
 * sets, a new one on top. Kept on the phone only, in one text file that is also the export format, so an exported file
 * imports as it is. The app and the keyboard run in one process and share [get]. Not thread-safe: the main thread only.
 */
class PhraseBook(private val file: File) {
    companion object {
        const val MAX_TEXT = 5000
        private const val HEADER = "# Vikey quick phrases: name, shortcut, text (tab-separated, \\n is a new line)"
        private var shared: PhraseBook? = null
        fun get(c: Context): PhraseBook = shared ?: PhraseBook(File(c.applicationContext.filesDir, "phrases.tsv")).also { it.load(); shared = it }

        /** Shortcuts are what the keys spell before Telex (VikeyIME's wordPrefix): 2 to 30 ASCII letters. */
        fun validShortcut(s: String) = s.length in 2..30 && s.all { it in 'a'..'z' }
        fun cleanShortcut(s: String) = s.trim().lowercase()

        /** The text with its placeholders filled in, and where {cursor} was (-1: none, the cursor goes to the end).
         *  {date} is day/month/year and {time} 24-hour, as Vietnamese forms write them. A second {cursor} is dropped. */
        fun fill(text: String, now: Date = Date()): Pair<String, Int> {
            var s = text.replace("{date}", SimpleDateFormat("dd/MM/yyyy", Locale.ROOT).format(now))
                .replace("{time}", SimpleDateFormat("HH:mm", Locale.ROOT).format(now))
            val at = s.indexOf("{cursor}")
            s = s.replace("{cursor}", "")
            return s to at
        }

        private fun escape(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\r", "").replace("\n", "\\n")
        private fun unescape(s: String): String {
            val b = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '\\' && i + 1 < s.length) {
                    when (s[i + 1]) { 'n' -> b.append('\n'); 't' -> b.append('\t'); else -> b.append(s[i + 1]) }
                    i += 2
                } else { b.append(c); i++ }
            }
            return b.toString()
        }

        /** The phrases in an exported file; lines that are not phrases are skipped. */
        fun parse(s: String): List<Phrase> = s.lines().mapNotNull { l ->
            if (l.isBlank() || l.startsWith("#")) return@mapNotNull null
            val p = l.split('\t')
            if (p.size != 3) return@mapNotNull null
            val text = unescape(p[2]).take(MAX_TEXT)
            if (text.isBlank()) null else Phrase(unescape(p[0]).trim(), text, cleanShortcut(p[1]).takeIf(::validShortcut) ?: "")
        }
    }

    var entries: List<Phrase> = emptyList(); private set

    fun load() {
        entries = try { if (file.exists()) parse(file.readText()) else emptyList() } catch (_: Exception) { emptyList() }
    }

    /** The phrases as an exported file (the same text as the saved one). */
    fun export(): String = (listOf(HEADER) + entries.map { "${escape(it.name)}\t${it.shortcut}\t${escape(it.text)}" }).joinToString("\n") + "\n"

    /** The phrase whose shortcut the keys spell. */
    fun match(keys: String): Phrase? = if (keys.length < 2) null else entries.firstOrNull { it.shortcut == keys }

    /** Another phrase than `except` that has this shortcut. */
    fun owner(shortcut: String, except: Int = -1): Phrase? = entries.withIndex().firstOrNull { it.index != except && it.value.shortcut == shortcut && shortcut.isNotEmpty() }?.value

    /** Adds on top (index -1) or replaces the phrase at index. */
    fun put(p: Phrase, index: Int = -1) = save(if (index in entries.indices) entries.toMutableList().also { it[index] = p } else listOf(p) + entries)
    fun remove(index: Int) { if (index in entries.indices) save(entries.toMutableList().also { it.removeAt(index) }) }
    fun move(from: Int, to: Int) {
        if (from !in entries.indices || to !in entries.indices || from == to) return
        save(entries.toMutableList().also { it.add(to, it.removeAt(from)) })
    }

    /** Adds the file's phrases after the saved ones: a text already saved is skipped, a shortcut already taken is dropped.
     *  Returns how many were added. */
    fun import(s: String): Int {
        val list = entries.toMutableList()
        var n = 0
        for (p in parse(s)) {
            if (list.any { it.text == p.text }) continue
            list.add(if (p.shortcut.isNotEmpty() && list.any { it.shortcut == p.shortcut }) p.copy(shortcut = "") else p)
            n++
        }
        if (n > 0) save(list)
        return n
    }

    /** A copy saved as a phrase: named after its first line. */
    fun saveCopy(text: String) {
        val name = text.trim().lineSequence().first().trim().let { if (it.length > 30) it.take(29).trimEnd() + "…" else it }
        put(Phrase(name, text.take(MAX_TEXT)))
    }

    /** Written through a temporary file, so a crash mid-write never leaves half a list (small: on the caller's thread). */
    private fun save(list: List<Phrase>) {
        entries = list
        try {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(export())
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        } catch (_: Exception) {}
    }
}
