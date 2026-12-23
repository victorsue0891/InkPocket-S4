package tw.inkpocket.s4

import org.junit.Assert.*
import org.junit.Test

class PodcastTest {
    private fun parse(raw: String) = parsePodcast("test", raw.byteInputStream())

    @Test fun largeFeed() {
        val body = "x".repeat(12500)
        val items = (1..205).joinToString("") { i ->
            """<item><guid>$i</guid><title>Episode $i</title><description>$body</description>
               <itunes:duration>1:30:57</itunes:duration><pubDate>Sun, 20 Dec 2026 15:00:00 -0800</pubDate>
               <enclosure type="audio/mpeg" url="https://example.invalid/$i.mp3"/></item>"""
        }
        val data = parse("""<rss xmlns:itunes="urn:test"><channel><title>Test</title>$items</channel></rss>""")
        assertEquals(200, data.episodes.size)
        assertTrue(data.entries.isEmpty())
        val e = data.episodes.first()
        assertNotNull(e.publishedAt)
        assertEquals(5457000L, e.durationMs)
        assertEquals(2117000L, durationMs("2117"))
        assertEquals(223000L, durationMs("03:43"))
        assertEquals(0L, durationMs("-10"))
        assertEquals("200", data.episodes.last().stableId)
    }
    @Test fun rejectInvalid() {
        assertThrows(Exception::class.java) { parse("<!DOCTYPE rss><rss><channel/></rss>") }
        assertThrows(Exception::class.java) { parse("<rss><channel>") }
        assertThrows(Exception::class.java) { parse("<rss><channel>" + "x".repeat(12 * 1024 * 1024) + "</channel></rss>") }
        val item = """<item><guid>one</guid><enclosure url="https://example.invalid/one.mp3"/></item>"""
        val bad = """<item><enclosure url="http://example.invalid/bad.mp3"/></item>"""
        assertEquals(1, parse("<rss><channel>$item$item$bad</channel></rss>").episodes.size)
    }
}
