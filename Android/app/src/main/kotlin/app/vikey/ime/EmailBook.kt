package app.vikey.ime

/**
 * The email addresses the user types, learned on the phone only (Gboard keeps one; betty2310 has several). Each one
 * counts its uses; the top bar offers the most used first. Saved as text lines in the keyboard's preferences.
 */
class EmailBook(private val load: () -> String, private val store: (String) -> Unit) {
    data class Entry(val address: String, val uses: Int, val last: Long)

    companion object {
        const val MAX = 30
        private val ADDRESS = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}")
        /** The addresses in a text. */
        fun find(text: String): List<String> = ADDRESS.findAll(text).map { it.value.trimEnd('.') }.toList()
    }

    var entries: List<Entry> = parse(load()); private set

    private fun parse(s: String) = s.lines().mapNotNull { l ->
        val p = l.split('\t'); if (p.size != 3) null else Entry(p[0], p[1].toIntOrNull() ?: 1, p[2].toLongOrNull() ?: 0)
    }

    /** One use of each address in `text`; the same address in another case is the same address. */
    fun learn(text: String, time: Long) {
        val found = find(text)
        if (found.isEmpty()) return
        val list = entries.toMutableList()
        for (a in found) {
            val i = list.indexOfFirst { it.address.equals(a, ignoreCase = true) }
            if (i >= 0) list[i] = list[i].copy(address = a, uses = list[i].uses + 1, last = time) else list.add(Entry(a, 1, time))
        }
        save(list)
    }

    fun forget(address: String) = save(entries.filterNot { it.address.equals(address, ignoreCase = true) })

    /** Addresses that go on from what was typed (all of them for an empty prefix), most used first, then newest. */
    fun matches(prefix: String, limit: Int = 3): List<String> = entries
        .filter { it.address.startsWith(prefix, ignoreCase = true) && !it.address.equals(prefix, ignoreCase = true) }
        .map { it.address }.take(limit)

    private fun save(list: List<Entry>) {
        // ranked on save: the list is read on every key in an email field. Over MAX, the least used goes
        entries = list.sortedWith(compareByDescending<Entry> { it.uses }.thenByDescending { it.last }).take(MAX)
        store(entries.joinToString("\n") { "${it.address}\t${it.uses}\t${it.last}" })
    }
}
