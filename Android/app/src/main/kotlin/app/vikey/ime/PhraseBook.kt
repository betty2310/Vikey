package app.vikey.ime

import android.content.Context
import java.io.File
import java.text.Normalizer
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

        /** `s` without case or Vietnamese accents ("Địa chỉ" is "dia chi", đ is d), and for each of its characters the
         *  index in `s` it came from: accents typed as separate marks are dropped, so the two can differ in length. */
        fun fold(s: String): Pair<String, IntArray> {
            val b = StringBuilder(s.length); val at = IntArray(s.length); var n = 0
            for ((i, c) in s.withIndex()) {
                val f = if (c == 'đ' || c == 'Đ') 'd' else Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0]
                if (Character.getType(f) == Character.NON_SPACING_MARK.toInt()) continue
                b.append(f.lowercaseChar()); at[n++] = i
            }
            return b.toString() to at.copyOf(n)
        }
        private val WORD = Regex("[\\p{L}\\p{N}]+")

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

    /** A phrase for the text before the cursor, and how many of its last characters the phrase goes in place of. */
    data class Match(val phrase: Phrase, val replace: Int)

    /** A phrase that the end of `before` (the text before the cursor) names or starts, without case or accents
     *  (betty2310: people forget shortcuts, not how their text starts). The name: the last words typed start the name's
     *  words, the earlier ones whole ("dia ch" for "Địa chỉ nhà"), at least 3 letters ("so" alone is too common). The
     *  text: the last characters typed, from a word's start and at least 4 ("0912"), start the phrase but are not all
     *  of it. Names first, then the longest text match. The exact shortcut is [match]. */
    fun find(before: String): Match? {
        val tail = before.takeLast(300)
        val (f, at) = fold(tail)
        if (f.isEmpty()) return null
        fun replace(foldedStart: Int) = tail.length - at[foldedStart]
        val words = WORD.findAll(f).toList()
        if (words.isNotEmpty() && words.last().range.last == f.lastIndex) {
            var best: Pair<Match, Int>? = null
            for (p in entries) {
                val name = WORD.findAll(fold(p.name).first).map { it.value }.toList()
                for (k in minOf(name.size, words.size) downTo 1) {
                    val t = words.takeLast(k)
                    val ok = t.indices.all { if (it < k - 1) name[it] == t[it].value else name[it].startsWith(t[it].value) }
                    if (ok && t.sumOf { it.value.length } >= 3) { if (best == null || k > best.second) best = Match(p, replace(t[0].range.first)) to k; break }
                }
            }
            best?.let { return it.first }
        }
        var best: Match? = null
        for (p in entries) {
            val text = fold(fill(p.text).first.take(300)).first
            for (start in 0..f.length - 4) {
                if (start > 0 && !f[start - 1].isWhitespace() || f[start].isWhitespace()) continue
                val typed = f.length - start
                if (typed < text.length && text.startsWith(f.substring(start))) {
                    if (best == null || replace(start) > best.replace) best = Match(p, replace(start))
                    break   // the first start is the longest for this phrase
                }
            }
        }
        return best
    }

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
