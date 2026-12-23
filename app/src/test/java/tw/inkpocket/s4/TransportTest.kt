package tw.inkpocket.s4

import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class TransportTest {
    private val endpoint = "https://example.invalid/feed"
    private fun client(block: (Request) -> Response) =
        Web(secureClient.newBuilder().addInterceptor { block(it.request()) }.build())

    private fun Request.reply(status: Int, target: String? = null) =
        Response.Builder().request(this).protocol(Protocol.HTTP_1_1).code(status).message("test")
            .apply { if (target != null) header("Location", target) }
            .header("ETag", "new").body("payload".toResponseBody()).build()

    @Test fun conditionalRequestAndRedirect() {
        val seen = mutableListOf<String?>()
        val remote = client {
            seen.add(it.header("If-None-Match"))
            if (it.url.encodedPath == "/feed") it.reply(302, "/result") else it.reply(200)
        }
        val payload = remote.fetch(endpoint, "old")
        assertEquals(listOf("old", null), seen)
        assertEquals("new", payload.tag)
        assertEquals("payload", payload.bytes!!.decodeToString())
        assertEquals(Payload(null, "old"), client { it.reply(304) }.fetch(endpoint, "old"))
    }

    @Test fun timeoutAndDowngrade() {
        assertThrows(SocketTimeoutException::class.java) { client { throw SocketTimeoutException() }.fetch(endpoint, null) }
        var calls = 0
        val unsafe = client { calls++; it.reply(301, "http://example.invalid/clear") }
        assertThrows(IOException::class.java) { unsafe.fetch(endpoint, null) }
        assertEquals(1, calls)
        val loop = client { it.reply(302, "/loop") }
        assertThrows(IOException::class.java) { loop.fetch(endpoint, null) }
    }

    @Test fun plainTextAndMissingKeys() {
        val input = """<rss><channel><title>Test</title>
            <item><title>no ID</title></item>
            <item><guid>a</guid><description><![CDATA[<script>alert(1)</script><b>safe</b>]]></description></item>
            <item><link>https://example.invalid/page#anchor</link></item>
            <item><link>https://example.invalid/page</link></item>
            <item><enclosure type="audio/mpeg" url="http://example.invalid/sound" /></item>
            </channel></rss>"""
        val parsed = parseFeed("source", input.toByteArray())
        assertEquals(2, parsed.entries.size)
        assertEquals("safe", parsed.entries.first().text)
        assertTrue(parsed.episodes.isEmpty())
    }
}
