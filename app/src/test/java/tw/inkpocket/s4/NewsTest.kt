package tw.inkpocket.s4

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class NewsTest {
    @Test fun sideKeysFollowPageDirectionsOnlyWhileReadingNews() {
        for (screen in listOf(NEWS, STORY, ORIGINAL)) {
            assertEquals(screen, -1, newsKeyDirection(screen, KeyEvent.KEYCODE_VOLUME_UP))
            assertEquals(screen, 1, newsKeyDirection(screen, KeyEvent.KEYCODE_VOLUME_DOWN))
            assertEquals(screen, 0, newsKeyDirection(screen, KeyEvent.KEYCODE_BACK))
        }
        for (screen in listOf(HOME, BOOKS, MORE, AUDIO, RADIO, PLAYER, FEEDS, FILTERS)) {
            assertEquals(screen, 0, newsKeyDirection(screen, KeyEvent.KEYCODE_VOLUME_UP))
            assertEquals(screen, 0, newsKeyDirection(screen, KeyEvent.KEYCODE_VOLUME_DOWN))
        }
    }

    private val feeds = (1..5).map { Feed("f$it", NEWS, "feed$it", "https://example.invalid/$it") }
    private val articles = feeds.flatMapIndexed { i, f ->
        (1..6).map { Entry(f.id, "$it", "News $i $it", null, "Body", (1000L - i * 10 - it)) }
    }

    @Test fun mergingRefreshesRowsAndInvalidatesChangedKeys() {
        val merge = NewsMerger()
        val a = articles.first().copy(title = "台灣電子紙新技術正式發表，明年量產")
        val b = a.copy(feedId = "f2")
        assertEquals(listOf(a), merge.visible(listOf(a, b)))
        val read = a.copy(readAt = 12L, starred = true)
        assertEquals(listOf(read), merge.visible(listOf(read, b)))
        val changed = b.copy(title = "完全不同的一篇新聞")
        assertEquals(listOf(read, changed), merge.visible(listOf(read, changed)))
        assertEquals(listOf(b), merge.visible(listOf(b, read)))
        val late = read.copy(publishedAt = -50 * HOUR)
        assertEquals(listOf(b, late), merge.visible(listOf(b, late)))
        val link = "https://example.invalid/story"
        val same = b.copy(url = link)
        assertEquals(listOf(same), merge.visible(listOf(same, late.copy(url = link))))
        assertEquals(emptyList<Entry>(), merge.visible(emptyList()))
    }

    @Test fun balancedMorning() {
        val result = digest(articles, feeds, emptyList())
        assertEquals(10, result.size)
        assertEquals(feeds.map { it.id }, result.take(5).map { it.feedId })
        assertTrue(result.groupingBy { it.feedId }.eachCount().values.all { it == 2 })
        val used = result.take(4).map { MorningRead(it.feedId, it.stableId, "2026-12-21") }
        val remainder = digest(articles.drop(1).filterNot { it in result.take(4) }, feeds, used)
        assertEquals(6, remainder.size)
        assertTrue(remainder.count { it.feedId == "f1" } == 1)
        assertTrue(digest(articles, feeds, used + used + used).isEmpty())
    }

    @Test fun quotasAreHardLimits() {
        val limited = listOf(feeds[0].copy(quota = 0), feeds[1].copy(quota = 3),
            feeds[2].copy(enabled = false), feeds[3].copy(kind = AUDIO))
        val result = digest(articles, limited, emptyList())
        assertEquals(3, result.size)
        assertTrue(result.all { it.feedId == "f2" })
        assertTrue(digest(articles.map { it.copy(readAt = 1L) }, feeds, emptyList()).isEmpty())
    }

    @Test fun duplicateRules() {
        val a = articles.first().copy(title = "台灣電子紙新技術正式發表，明年量產", url = "https://example.invalid/1?utm_source=abc")
        val b = a.copy(feedId = "news", title = "台灣電子紙新技術正式發表！明年量產。", url = null)
        assertEquals(listOf(a), distinctNews(listOf(a, b)))
        assertEquals(listOf(a), distinctNews(listOf(a, b.copy(title = b.title + "上市"))))
        assertEquals(1, distinctNews(listOf(a, b.copy(url = "https://example.invalid/1#scroll", title = "改寫"))).size)
        assertEquals(2, distinctNews(listOf(a, b.copy(publishedAt = -50 * HOUR))).size)
        assertEquals(2, distinctNews(listOf(a.copy(title = a.title + " 20 台"), b.copy(title = b.title + " 30 台"))).size)
        assertEquals(2, distinctNews(listOf(a, b.copy(feedId = a.feedId))).size)
        assertEquals(2, distinctNews(listOf(a, b.copy(title = "電子紙發展對台灣製造業的影響"))).size)
    }

    @Test fun includedBodyAndParagraphs() {
        val raw = """<rss xmlns:content="http://purl.org/rss/1.0/modules/content/"><channel><item>
            <guid>article</guid><title>Test</title><description>short</description>
            <content:encoded><![CDATA[<p>第一段</p><script>bad()</script><p>第二段</p>]]></content:encoded>
            </item><item><guid>link</guid><link>https://example.invalid/</link></item></channel></rss>"""
        val entries = parseFeed("test", raw.toByteArray()).entries
        assertEquals("第一段\n第二段", entries.first().text)
        assertEquals("來源內文", entries.first().contentType)
        assertEquals("僅標題", entries.last().contentType)
    }

    @Test fun catalogAndTerms() {
        assertEquals(10, catalog.distinctBy { it.url }.size)
        assertTrue(catalog.all { https(it.url) == it.url })
        assertEquals(listOf("公視新聞網","中央社國際","科技新報","INSIDE","癮科技 Cool3C","BBC 中文","紐約時報中文網"),
            catalog.filter { it.default }.map { it.name })
        assertEquals(listOf("AI","半導體","Linux","New York"), words(" AI、半導體,ai，Linux\nNew York；"))
    }
}
