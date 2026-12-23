package tw.inkpocket.s4

import org.junit.Assert.*
import org.junit.Test

class NewsChineseTest {
    @Test fun phrasesAndMixedText() {
        assertEquals("理髮師發現頭髮", NewsChinese.convert("理发师发现头发"))
        assertEquals("台灣里長\n美國新聞 📰 https://example.org/头发?q=新闻\nAI 2026",
            NewsChinese.convert("台灣里長\n美国新闻 📰 https://example.org/头发?q=新闻\nAI 2026"))
        val traditional = "台灣里長、皇后、股價與財經新聞"
        assertSame(traditional, NewsChinese.convert(traditional))
        assertEquals("國際新聞", NewsChinese.convert("國際新闻"))
    }

    @Test fun rssAndAtomKeepIdentity() {
        val rss = """<rss><channel><title>美国之音</title><item><title>科技发展</title>
            <guid>新闻1</guid><link>https://example.org/story/01</link>
            <description>国际新闻</description></item></channel></rss>"""
        val atom = """<feed><title>美国之音</title><entry><title>科技发展</title>
            <id>新闻1</id><link href="https://example.org/story/01"/>
            <content>国际新闻</content></entry></feed>"""
        for (raw in listOf(rss, atom)) {
            val transport = Transport { _, _ -> Payload(raw.toByteArray(), "tag") }
            val response = transport.subscription(Feed("f", NEWS, "", "https://example.org"))
            assertEquals("tag", response.tag)
            val data = response.data!!
            assertEquals("美國之音", data.title)
            val article = data.entries.single()
            assertEquals("科技發展", article.title)
            assertEquals("國際新聞", article.text)
            assertEquals("新闻1", article.stableId)
            assertEquals("https://example.org/story/01", article.url)
        }
    }

    @Test fun podcastsAreUnchanged() {
        val rss = """<rss><channel><title>新闻</title><item><title>头发</title>
            <enclosure type="audio/mpeg" url="https://example.org/1.mp3"/></item></channel></rss>"""
        val data = Transport { _, _ -> Payload(rss.toByteArray(), null) }
            .subscription(Feed("f", AUDIO, "", "https://example.org")).data!!
        assertEquals("新闻", data.title)
        assertEquals("头发", data.episodes.single().title)
    }
}
