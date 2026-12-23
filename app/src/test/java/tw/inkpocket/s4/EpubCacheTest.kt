package tw.inkpocket.s4

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.util.zip.*

class EpubCacheTest {
    @get:Rule val tmp = TemporaryFolder()
    private val folder by lazy { tmp.newFolder() }
    private val cache by lazy { EpubCache(folder) }
    private val image = ByteArray(2400).apply { java.util.Random(41).nextBytes(this) }

    private fun book(css: String = "p {font-family:serif; line-height:1.4}", extra: String? = null,
                     chapter: String = "<html><body><p>繁體中文</p></body></html>"): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun add(path: String, bytes: ByteArray) {
                z.putNextEntry(ZipEntry(path))
                z.write(bytes)
                z.closeEntry()
            }
            add("mimetype", EPUB.toByteArray())
            add("META-INF/container.xml", "<container/>".toByteArray())
            add("OEBPS/book.opf", "<package/>".toByteArray())
            add("OEBPS/style.css", css.toByteArray())
            add("OEBPS/1.xhtml", chapter.toByteArray())
            add("OEBPS/nav.xhtml", """<a href="1.xhtml#one">第一章</a>""".toByteArray())
            add("OEBPS/c.jpg", image)
            if (extra != null) add(extra, byteArrayOf(0))
        }
        return out.toByteArray()
    }

    @Test fun standaloneAndInlineStylesPreserveOtherMarkup() {
        val x = """<html><style><![CDATA[p{font-family:'a;b'; color:red}]]></style>""" +
            """<body data-style="font-family:test" style="font-family:&quot;Calibri&quot;, sans-serif; margin:0">""" +
            """<p id='one' style='FONT-FAMILY : serif !important'>font-family:abc &amp; 甲</p>""" +
            """<!-- <i style="font-family:t"> --><script>var s="font-family:serif"</script></body></html>"""
        val expected = x.replace("font-family:'a;b';","")
            .replace("font-family:&quot;Calibri&quot;, sans-serif;", "").replace("FONT-FAMILY : serif !important", "")
        assertEquals(expected, EpubStyles.markup(x))
        assertEquals(expected, EpubStyles.markup(expected))
    }

    @Test fun cssKeepsFacesSizesAndData() {
        val before = """@font-face{font-family:Some;src:url(data:font/woff;base64,QQ==)}"""
        val other = """content:";font-family:x";--font-family:original;"""
        assertEquals(before + "@media screen{h1{/*x*/" + other + "}}",
            EpubStyles.css(before + "@media screen{h1{/*x*/font-family: a,b;" + other + "font-family:serif}}"))
        assertEquals("p{font-size:14px;line-height:1.5;font-style:italic;font-weight:700}",
            EpubStyles.css("p{font: italic 700 14px/1.5 Arial,sans-serif}"))
    }

    @Test fun keepBytesAndReuseUntilRevisionChanges() {
        val bytes = book()
        val file = cache.prepare("a", bytes.size.toLong(), 2) { bytes.inputStream() }!!
        ZipFile(file).use { z ->
            assertEquals("mimetype", z.entries().nextElement().name)
            assertEquals(ZipEntry.STORED, z.getEntry("mimetype").method)
            fun get(s: String) = z.getInputStream(z.getEntry("OEBPS/$s")).use { it.readBytes() }
            assertArrayEquals(image, get("c.jpg"))
            assertEquals("<package/>", get("book.opf").decodeToString())
            assertEquals("""<a href="1.xhtml#one">第一章</a>""", get("nav.xhtml").decodeToString())
            assertEquals("p { line-height:1.4}", get("style.css").decodeToString())
        }
        assertEquals(file, cache.prepare("a", bytes.size.toLong(), 2) { error("cache hit") })
        assertNotEquals(file, cache.prepare("a", bytes.size.toLong(), 3) { bytes.inputStream() })
        assertNotEquals(file, cache.prepare("b", bytes.size.toLong(), 2) { bytes.inputStream() })
        cache.clear()
        assertTrue(folder.listFiles()!!.isEmpty())
    }

    @Test fun noChangeUsesOriginal() {
        assertNull(cache.prepare("same", 1, 2) { book("p{color:red}").inputStream() })
        assertNull(cache.prepare("same", 1, 2) { error("cache hit") })
        assertFalse(folder.listFiles()!!.any { it.extension == "epub" })
    }

    @Test fun refuseUnsafeOrIncompleteAndCleanPart() {
        for (bytes in listOf(book(extra = "META-INF/encryption.xml"), book(extra = "META-INF/signatures.xml"),
            book(extra = "../escape"), book("x".repeat(2097153)), book().copyOf(34), byteArrayOf())) {
            assertThrows(Exception::class.java) { cache.prepare("a", 0, 0) { bytes.inputStream() } }
            assertTrue(folder.listFiles()!!.isEmpty())
        }
        assertThrows(IllegalArgumentException::class.java) { cache.prepare("a", 33L shl 20, 2) { error("too big") } }
    }

    @Test fun cacheBudgetAndCancellation() {
        val bounded = EpubCache(folder, 5000)
        val a = bounded.prepare("a", 1, 1) { book().inputStream() }!!
        val b = bounded.prepare("b", 1, 1) { book().inputStream() }!!
        assertFalse(a.exists())
        assertTrue(b.isFile)
        assertTrue(folder.listFiles()!!.sumOf { it.length() } <= 5000)
        assertThrows(IllegalStateException::class.java) {
            var n = 0
            cache.prepare("c", 1, 1, { if (++n == 5) error("cancel") }) { book().inputStream() }
        }
        assertTrue(folder.listFiles()!!.none { it.extension == "part" })
    }
}
