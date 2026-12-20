package app.vikey.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ClipboardImagesTests {
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private fun image(tag: Char, size: Int) = (png + ByteArray(size - png.size) { tag.code.toByte() }).inputStream()
    private fun newDir(): File = Files.createTempDirectory("clipimages").toFile().also { it.deleteOnExit() }
    private fun ClipboardImages.sizes() = entries.map { it.bytes }

    @Test fun overTheBudgetTheOldestUnpinnedGoAndTheirFilesToo() {
        val dir = newDir()
        val images = ClipboardImages(dir, maxBytes = 100)
        images.add(image('a', 30), "image/*", 1); images.add(image('b', 31), "image/*", 2); images.add(image('c', 32), "image/*", 3)
        images.setPinned(images.entries.last().name, true)   // a, the oldest
        images.add(image('d', 33), "image/*", 4)   // 126 bytes: b is the oldest unpinned, so it goes; the older pinned a stays
        assertEquals(listOf(33L, 32L, 30L), images.sizes())
        assertEquals(images.entries.map { it.name }.toSet() + "index.bin", dir.list()!!.toSet())
        assertEquals("image/png", images.entries.first().mime)
        assertFalse(images.add(image('e', 101), "image/png", 5))   // bigger than the whole budget: not kept, nothing goes
        assertEquals(listOf(33L, 32L, 30L), images.sizes())
        images.add(image('f', 90), "image/png", 6)   // only room for itself and nothing else, so the pinned one goes too
        assertEquals(listOf(90L), images.sizes())
    }

    @Test fun anImageCopiedAgainMovesUpKeepsItsPinAndItsOneFile() {
        val dir = newDir()
        val images = ClipboardImages(dir)
        images.add(image('a', 40), "image/png", 1); images.add(image('b', 40), "image/png", 2)
        val a = images.entries.last().name
        images.setPinned(a, true)
        assertFalse(images.add(image('b', 40), "image/png", 3))   // already the newest
        images.add(image('a', 40), "image/png", 4)
        assertEquals(listOf(a to true), images.entries.take(1).map { it.name to it.pinned })
        assertEquals(listOf(4L, 2L), images.entries.map { it.time })
        assertEquals(3, dir.list()!!.size)   // two images and the list
    }

    @Test fun theImagesSurviveARestartAndAMissingFileIsDropped() {
        val dir = newDir()
        val images = ClipboardImages(dir)
        images.add(image('a', 50), "image/*", 1); images.add(image('b', 60), "image/*", 2); images.add(image('c', 70), "image/*", 3)
        images.setPinned(images.entries[1].name, true)
        images.file(images.entries[2]).delete()   // a, deleted behind the list's back
        val again = ClipboardImages(dir).also { it.load() }
        assertEquals(images.entries.take(2), again.entries)
        assertEquals(130L, again.bytes)
    }
}
