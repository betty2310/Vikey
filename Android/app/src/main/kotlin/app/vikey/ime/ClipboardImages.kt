package app.vikey.ime

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Copied images, beside the text history (ClipboardHistory): each image that Android's clipboard held while Vikey was
 * the keyboard, as a private copy in [dir]. The copy still pastes after the clipboard changes, after the source app
 * deletes its file, and after a restart. No time limit. The images have their own budget ([maxBytes], 30 MB), so an
 * image never deletes text and text never deletes an image. Over the budget the oldest images go: unpinned ones first,
 * pinned ones only when the newest image and the pinned ones are over it, never the newest.
 * Not thread-safe: VikeyIME uses it only on its writer thread; [entries] is an unchanging list it can hand to the UI.
 */
class ClipboardImages(private val dir: File, private val maxBytes: Long = MAX_BYTES) {
    /** [name]: the file in [dir], the content's SHA-256 (so a copy made again is the same image) and its extension. */
    data class Image(val name: String, val mime: String, val time: Long, val bytes: Long, val pinned: Boolean = false)

    companion object {
        const val MAX_BYTES = 30L * 1024 * 1024
        private const val FORMAT = 1
        private const val INDEX = "index.bin"
        private const val INCOMING = "incoming.tmp"

        /** The type from the file's first bytes: apps often give a copy only a vague image type, and a receiving app may
         *  trust the type more than the bytes. */
        fun sniff(head: ByteArray, declared: String): Pair<String, String> {
            fun at(i: Int, vararg b: Int) = b.withIndex().all { (k, v) -> head.size > i + k && (head[i + k].toInt() and 0xFF) == v }
            return when {
                at(0, 0x89, 0x50, 0x4E, 0x47) -> "image/png" to "png"
                at(0, 0xFF, 0xD8, 0xFF) -> "image/jpeg" to "jpg"
                at(0, 0x47, 0x49, 0x46, 0x38) -> "image/gif" to "gif"
                at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50) -> "image/webp" to "webp"
                at(4, 0x66, 0x74, 0x79, 0x70) -> "image/heif" to "heic"
                at(0, 0x42, 0x4D) -> "image/bmp" to "bmp"
                else -> declared to "img"
            }
        }
    }

    var entries: List<Image> = emptyList(); private set
    val bytes get() = entries.sumOf { it.bytes }

    fun file(i: Image) = File(dir, i.name)

    /** Copies an image in. The same image copied again moves to the top and keeps its pin. False when nothing changed:
     *  it is empty, over the whole budget, or already the newest. */
    fun add(input: InputStream, declaredMime: String, time: Long): Boolean {
        dir.mkdirs()
        val tmp = File(dir, INCOMING)
        val sha = MessageDigest.getInstance("SHA-256")
        val head = ByteArray(16); var headLen = 0
        var n = 0L
        tmp.outputStream().buffered().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val r = input.read(buf); if (r < 0) break
                n += r
                if (n > maxBytes) break
                if (headLen < head.size) { val k = minOf(r, head.size - headLen); System.arraycopy(buf, 0, head, headLen, k); headLen += k }
                sha.update(buf, 0, r); out.write(buf, 0, r)
            }
        }
        if (n == 0L || n > maxBytes) { tmp.delete(); return false }
        val (mime, ext) = sniff(head.copyOf(headLen), declaredMime)
        val name = sha.digest().joinToString("") { "%02x".format(it) }.take(32) + "." + ext
        if (entries.firstOrNull()?.name == name) { tmp.delete(); return false }
        val old = entries.firstOrNull { it.name == name }
        val target = File(dir, name)
        if (old == null && !tmp.renameTo(target)) { target.delete(); if (!tmp.renameTo(target)) { tmp.delete(); return false } }
        tmp.delete()
        set(listOf(Image(name, mime, time, n, old?.pinned ?: false)) + entries.filter { it.name != name })
        return true
    }

    fun remove(name: String) = set(entries.filter { it.name != name })
    fun setPinned(name: String, pinned: Boolean) = set(entries.map { if (it.name == name) it.copy(pinned = pinned) else it })

    /** Applies the budget, deletes the files no entry keeps, and saves the list. */
    private fun set(list: List<Image>) {
        val kept = list.toMutableList()
        var total = kept.sumOf { it.bytes }
        while (total > maxBytes && kept.isNotEmpty()) {
            val i = (kept.lastIndex downTo 1).firstOrNull { !kept[it].pinned } ?: kept.lastIndex
            total -= kept.removeAt(i).bytes
        }
        entries = kept
        val names = kept.mapTo(HashSet()) { it.name }
        dir.listFiles()?.forEach { f -> if (f.name != INDEX && f.name !in names) f.delete() }
        save()
    }

    /** Reads the list; an entry whose file is gone is dropped, and so is a file no entry names. */
    fun load() {
        val index = File(dir, INDEX)
        val list = try {
            DataInputStream(index.inputStream().buffered()).use { s ->
                if (s.readInt() != FORMAT) emptyList()
                else List(s.readInt()) { Image(s.readUTF(), s.readUTF(), s.readLong(), s.readLong(), s.readBoolean()) }
            }
        } catch (_: Exception) { emptyList() }   // no list yet, or a damaged one: start over rather than lose the keyboard
        if (list.isEmpty() && !dir.exists()) { entries = emptyList(); return }
        set(list.filter { File(dir, it.name).length() == it.bytes })
    }

    /** Through a temporary file, so a crash mid-write never leaves half a list. */
    private fun save() {
        dir.mkdirs()
        val index = File(dir, INDEX); val tmp = File(dir, "$INDEX.tmp")
        DataOutputStream(tmp.outputStream().buffered()).use { s ->
            s.writeInt(FORMAT); s.writeInt(entries.size)
            for (e in entries) { s.writeUTF(e.name); s.writeUTF(e.mime); s.writeLong(e.time); s.writeLong(e.bytes); s.writeBoolean(e.pinned) }
        }
        if (!tmp.renameTo(index)) { index.delete(); tmp.renameTo(index) }
    }
}
