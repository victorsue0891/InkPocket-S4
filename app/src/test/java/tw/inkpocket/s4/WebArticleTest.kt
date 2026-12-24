package tw.inkpocket.s4

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class WebArticleTest {
    private val url = "https://example.invalid/news/1"
    private val prose = "這是一篇測試文章，分段閱讀並保留標點符號。".repeat(3)

    private fun page(html: String, type: String = "text/html", status: Int = 200): WebArticle {
        val client = secureClient.newBuilder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status).message("test").body(html.toResponseBody(type.toMediaType())).build()
        }.build()
        return readArticle(articleCall(url, client), "標題")
    }

    @Test fun articleBodyAndLinksOnly() {
        val html = """<nav>導覽</nav><article><header>標題</header>
            <div class="entry-content"><script>不要執行</script>
            <p>$prose<br>換行<a href="../two">下一篇</a></p>
            <aside><p>推薦廣告</p></aside><p hidden>隱藏</p><p style="display: none">隱藏</p>
            <h2>小標</h2><p>台湾新闻，<a href="javascript:alert(1)">文字</a></p>
            <p><a href="/two">重複網址</a></p>
            <p>同頁<a href="#more">跳轉</a></p>
            <div class="related"><p>其他新聞</p></div></div>
            <p>站內推薦</p></article><footer>頁尾</footer>"""
        val result = page(html)
        assertEquals("標題\n\n$prose\n換行下一篇\n小標\n臺灣新聞，文字\n同頁跳轉", result.text)
        assertEquals(listOf(ArticleLink("https://example.invalid/two", "下一篇")), result.links)
    }

    @Test fun publisherLayouts() {
        for (block in listOf("<main><p>$prose</p></main>",
            "<div class='post-article'><p>$prose</p></div>",
            "<div class='centralContent'><div class='paragraph'><p>$prose</p></div></div>",
            "<section class='article-body'><div class='article-paragraph'>$prose</div></section>",
            "<div id='article-content'><div class='wsw'><p>$prose</p></div></div>",
            "<article><div>$prose</div></article>")) {
            assertEquals("標題\n\n$prose", page("<p>不要顯示</p>$block").text)
        }
        assertTrue(page(prose, "text/plain; charset=utf-8").text.endsWith(prose))
        assertTrue(page("<p>$prose</p>", "text/html; charset=big5").text.endsWith(prose))
    }

    @Test fun nestedBylineAppearsOnce() {
        val result = page("""<main><ul><li><ul><li><span class="VisuallyHiddenText_visuallyHiddenText__123">Author, </span>記者</li>
            <li>編輯</li></ul></li></ul><p>$prose</p><section data-e2e="article-links-block">
            <h2>更多相關內容</h2></section><div data-testid="consentBanner"><p>提示</p></div></main>""")
        assertEquals("標題\n\n記者\n編輯\n$prose", result.text)
    }

    @Test fun unsupportedOrUnavailable() {
        assertThrows(ArticleError::class.java) { page("<article><script>$prose</script></article>") }
        assertThrows(ArticleError::class.java) { page(prose, "application/pdf") }
        assertThrows(ArticleError::class.java) { page(prose, status = 403) }
        assertThrows(ArticleError::class.java) { page("x".repeat(2097153)) }
        assertThrows(ArticleError::class.java) { page("x".repeat(60001), "text/plain") }
    }

    @Test fun onlyHttpsAndBoundedRedirects() {
        assertEquals(url, articleUrl("http://example.invalid/news/1#top"))
        for (bad in listOf("file:///tmp/1", "content://docs/1", "javascript:alert(1)", "https://me:secret@localhost/"))
            assertNull(articleUrl(bad))
        val client = secureClient.newBuilder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(302).message("redirect").header("Location", "http://example.invalid/news")
                .body("".toResponseBody()).build()
        }.build()
        assertThrows(IOException::class.java) { readArticle(articleCall(url, client), "") }
    }
}
