package tw.inkpocket.s4

import org.junit.Assert.*
import org.junit.Test

class AuthorsTest {
    @Test fun strictBaseNameAndLastSeparator() {
        val expected = BookLabel("小說", "時光-A.B", "作者名")
        assertEquals(expected, fileLabel("資料-夾/子目錄/[小說]-時光-A.B-作者名.epub"))
        assertEquals(expected, fileLabel("primary:[小說] - 時光-A.B - 作者名.TXT"))
        assertEquals(expected, fileLabel("D:\\藏書\\[小說]-時光-A.B-作者名.EPUB"))
        assertEquals("甲:乙", fileLabel("[類別]-甲:乙-丙.txt")!!.title)
        for (name in listOf("a.epub", "[]-title-author.epub", "[類]-書-.txt", "[類]--作者.txt",
            "[類]-書-作者.pdf", "資料夾/[類]-書-作者.epub/作品.txt")) assertNull(fileLabel(name))
    }

    @Test fun filenameWinsWithoutReplacingOriginalData() {
        val raw = Book("source", "opaque-id", "content://example/abc", "內嵌書名", "舊作者",
            EPUB, 12, 33, "cover", 42, true)
        val item = raw.withFileName("[推理]-迷霧-甲.epub").indexed()
        assertEquals("迷霧", item.shelfTitle)
        assertEquals("甲", item.shelfAuthor)
        assertEquals("推理", item.category)
        assertEquals(raw, item.copy(shelfAuthor = "", shelfTitle = "", category = ""))
        assertEquals("舊作者", raw.indexed().shelfAuthor)
        assertEquals(UNKNOWN_AUTHOR, raw.copy(author = " ").indexed().shelfAuthor)
    }

    @Test fun parentPositionSurvivesPaging() {
        val query = ShelfQuery(filter = "阿", start = 10, rows = 5)
        val author = query.select("阿明", 3)
        assertFalse(author.directory)
        assertEquals(0, author.start)
        val back = author.copy(start = 12).backToDirectory()
        assertTrue(back.directory)
        assertEquals(10, back.start)
        assertEquals("阿", back.filter)
    }
}
