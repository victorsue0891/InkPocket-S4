package tw.inkpocket.s4.picker

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException

class BookPathsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun storageBoundaries() {
        for (p in listOf("", "Download", "Android/data/x", "android/obb", ".private", "Books/../Other",
            "Books//book", "/Books", "Books/.", "Books/.hidden/file", "Books\\book")) assertFalse(p, selectable(p))
        assertTrue(selectable("Download/小說"))
        assertTrue(descendant("Books/book", "Books/book/小說/a.epub"))
        assertFalse(descendant("Books/book", "Books/books/b.txt"))
        assertFalse(descendant("Books/book", "Books/book/../secret.txt"))
        assertFalse(descendant("Books/book", "Books/book"))
    }

    @Test fun readOnlyBookTypesAndStableIds() {
        val dir = tmp.newFolder("Books").canonicalFile
        val paths = BookPaths(tmp.root)
        val book = File(dir, "測試.EPUB").apply { writeText("epub") }
        File(dir, "file.TXT").writeText("txt")
        File(dir, ".hidden.epub").writeText("text")
        File(dir, "image.png").writeText("image")
        File(dir, "sub").mkdir()
        assertEquals(1, paths.children(dir, false).size)
        assertEquals(3, paths.children(dir, true).size)
        assertEquals("primary:Books/測試.EPUB", paths.id(book))
        assertEquals(book.canonicalFile, paths.resolve(paths.id(book)))
        for (id in listOf("primary:Books/.hidden.epub", "primary:Books/image.png", "usb:Books", "primary:../secret")) {
            assertThrows(FileNotFoundException::class.java) { paths.resolve(id) }
        }
    }
}
