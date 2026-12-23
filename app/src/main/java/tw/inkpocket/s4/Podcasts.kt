package tw.inkpocket.s4

import androidx.sqlite.db.SupportSQLiteDatabase
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.*
import java.util.UUID
import javax.xml.parsers.SAXParserFactory

val podcastSources = linkedMapOf(
    "曼報" to "https://feed.firstory.me/rss/user/cmq4u0p94003n01xn3eia6e7k",
    "下一本讀什麼？" to "https://feed.firstory.me/rss/user/cl39lz2ky01co01ugaba7gr9y",
    "科技浪 Tech.wav" to "https://feed.firstory.me/rss/user/cm3o5681s06e801v3fxpjehwb",
    "游庭皓的財經皓角" to "https://feeds.soundcloud.com/users/soundcloud:users:735679489/sounds.rss",
    "硅谷101" to "https://feeds.fireside.fm/sv101/rss",
    "公視每日新聞 Daily News" to "https://anchor.fm/s/27b2c13c/podcast/rss"
)

fun seedPodcasts(db: SupportSQLiteDatabase) {
    podcastSources.forEach { (title, url) ->
        db.execSQL("INSERT OR IGNORE INTO Feed (id,kind,title,url,lastSuccess,enabled,quota) VALUES (?,?,?,?,0,1,0)",
            arrayOf(UUID.randomUUID().toString(), AUDIO, title, url))
    }
}

private const val MAX_BYTES = 12 * 1024 * 1024
private const val MAX_EPISODES = 200

// Inspect UTF-8 before passing each block to SAX, including declarations split across reads.
private class PodcastInput(input: InputStream) : FilterInputStream(input) {
    private var remaining = MAX_BYTES
    private var tail = ""
    private val one = ByteArray(1)

    override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        val n = super.read(bytes, offset, minOf(length, remaining + 1))
        if (n <= 0) return n
        remaining -= n
        require(remaining >= 0) { "Podcast 訂閱檔過大" }
        val block = tail + String(bytes, offset, n, Charsets.ISO_8859_1)
        require(!block.contains("<!DOCTYPE", true) && !block.contains("<!ENTITY", true) && '\u0000' !in block)
        tail = block.takeLast(10)
        return n
    }
}

fun parsePodcast(feedId: String, input: InputStream): ParsedFeed {
    val episodes = linkedMapOf<String, Episode>()
    var title = ""
    var hasChannel = false
    val handler = object : DefaultHandler() {
        private var nodes = 0
        private var depth = 0
        private var channel = false
        private var item = false
        private var field: String? = null
        private val text = StringBuilder()
        private val fields = mutableMapOf<String, String>()
        private var audio: String? = null

        override fun resolveEntity(publicId: String?, systemId: String?) = throw IOException("無法載入外部實體")

        override fun startElement(uri: String?, local: String?, name: String, attrs: Attributes) {
            require(++depth <= 64 && ++nodes <= 80000)
            if (depth == 2 && name == "channel") {
                hasChannel = true
                channel = true
            }
            if (!channel || episodes.size >= MAX_EPISODES) return
            if (depth == 3 && name == "item") {
                item = true
                fields.clear()
                audio = null
            }
            if (depth == 4 && item && name == "enclosure" && audio == null) {
                val type = attrs.getValue("type").orEmpty()
                if (type.isBlank() || type.startsWith("audio/", true))
                    audio = https(attrs.getValue("url")?.takeIf { it.length <= 8192 })
            }
            if ((depth == 3 && name == "title") || (depth == 4 && item &&
                    name in listOf("title", "guid", "link", "pubDate", "itunes:duration", "duration"))) {
                field = name
                text.setLength(0)
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (field != null) {
                require(text.length + length <= 8192)
                text.append(ch, start, length)
            }
        }

        override fun endElement(uri: String?, local: String?, name: String) {
            if (field == name && depth == (if (item) 4 else 3)) {
                if (item) fields[name.substringAfter(':')] = text.toString().trim()
                else title = text.toString().trim()
                field = null
            }
            if (item && depth == 3) {
                item = false
                val url = audio
                if (url != null) {
                    val key = entryKey(feedId, fields["guid"], fields["link"]?.substringBefore('#'), url)!!.second
                    val label = fields["title"].orEmpty().ifBlank { "無標題" }
                    episodes.putIfAbsent(key, Episode(feedId, key, label, url,
                        durationMs = durationMs(fields["duration"]), publishedAt = feedTime(fields["pubDate"].orEmpty())))
                }
            }
            if (depth == 2) channel = false
            depth--
        }
    }
    val source = InputSource(InputStreamReader(PodcastInput(input.buffered()), Charsets.UTF_8))
    SAXParserFactory.newInstance().newSAXParser().parse(source, handler)
    require(hasChannel) { "無法辨識 Podcast RSS" }
    return ParsedFeed(title, emptyList(), episodes.values.toList())
}

fun durationMs(value: String?): Long {
    val parts = value?.substringBefore('.')?.split(':') ?: return 0L
    if (parts.size !in 1..3) return 0L
    var seconds = 0L
    for (s in parts) {
        val part = s.toLongOrNull()?.takeIf { it in 0..604800 } ?: return 0L
        seconds = seconds * 60 + part
        if (seconds > 604800) return 0L
    }
    return seconds * 1000L
}
