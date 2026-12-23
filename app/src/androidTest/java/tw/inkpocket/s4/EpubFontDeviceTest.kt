package tw.inkpocket.s4

import android.net.Uri
import androidx.core.content.FileProvider
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class EpubFontDeviceTest {
    @Test fun openReadOnlyCopyAndCheckSourceOnHits() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Pocket
        val parent = File(app.filesDir, "Books").apply { mkdirs() }
        val original = File.createTempFile("probe", ".epub", parent)
        val copies = mutableSetOf<File>()
        try {
            fun write(content: String) = ZipOutputStream(original.outputStream()).use { zip ->
                fun add(path: String, text: String) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
                add("mimetype", EPUB)
                add("META-INF/container.xml", "<container/>")
                add("book.opf", "<package/>")
                add("body.xhtml", """<p style="font-family:'Calibri',sans-serif">$content</p>""")
            }
            write("測試")
            val uri = FileProvider.getUriForFile(app, app.packageName + ".books", original)
            val b = Book(parent.path, original.name, uri.toString(), "測試", "", EPUB, original.length(), original.lastModified())
            val plain = b.copy(mime = "text/plain")
            assertEquals(plain, app.books.readerFont(plain))
            val before = original.readBytes()
            suspend fun copy(): Book {
                val result = app.books.readerFont(b)
                val path = Uri.parse(result.uri)
                assertEquals("reader", path.pathSegments.first())
                copies.add(File(app.cacheDir, "epub-font/" + path.lastPathSegment))
                return result
            }
            val first = copy()
            assertEquals(first, copy())
            assertArrayEquals(before, original.readBytes())
            ZipInputStream(app.contentResolver.openInputStream(Uri.parse(first.uri))).use { z ->
                repeat(3) { z.nextEntry }
                assertEquals("body.xhtml", z.nextEntry.name)
                assertEquals("""<p style="">測試</p>""", z.readBytes().decodeToString())
            }
            write("不同版本")
            assertNotEquals(first.uri, copy().uri)
            assertTrue(original.delete())
            assertTrue(runCatching { copy() }.isFailure)
        } finally {
            original.delete()
            copies.forEach { it.delete() }
        }
        Unit
    }
}
