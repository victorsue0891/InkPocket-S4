package tw.inkpocket.s4

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.*
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

const val EPUB = "application/epub+zip"
const val NEWS = "新聞"
const val AUDIO = "收聽"
const val TAIPEI = "台北|25.033|121.5654|Asia/Taipei"
const val HOUR = 3600000L

fun rainPeak(values: List<Int?>) = values.filterNotNull().filter { it in 0..100 }.maxOrNull()
fun shouldRefresh(online: Boolean, pocket: Boolean, busy: Boolean, now: Long, last: Long?, ttl: Long) =
    online && !pocket && !busy && (last == null || last !in 0..now || now - last >= ttl)
fun seekMs(position: Long, delta: Long, duration: Long): Long {
    val p = position.coerceIn(0, duration)
    return p + delta.coerceIn(-p, duration - p)
}
fun entryKey(feed: String, vararg options: String?) =
    options.firstNotNullOfOrNull { it?.trim()?.takeIf(String::isNotEmpty) }?.let { feed to it }
fun https(url: String?) = url?.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.username.isEmpty() && it.password.isEmpty()
}?.newBuilder()?.fragment(null)?.build()?.toString()

fun InputStream.limited(max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) return out.toByteArray()
        require(n <= max - out.size()) { "資料過大" }
        out.write(buffer, 0, n)
    }
}

private fun xml(bytes: ByteArray): Element {
    val raw = bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
    require(!raw.contains("<!DOCTYPE", true) && !raw.contains("<!ENTITY", true))
    // Validate before using the tolerant XML tree parser. Never resolve external resources.
    val parser = SAXParserFactory.newInstance().newSAXParser()
    parser.parse(InputSource(StringReader(raw)), object : DefaultHandler() {
        private var depth = 0
        private var nodes = 0
        override fun resolveEntity(publicId: String?, systemId: String?) = throw IOException()
        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: org.xml.sax.Attributes?) {
            require(++depth <= 64 && ++nodes <= 30000)
        }
        override fun endElement(uri: String?, localName: String?, qName: String?) { depth-- }
    })
    return Jsoup.parse(raw, "", Parser.xmlParser()).children().first() ?: error("XML")
}

private fun Element.child(name: String) = children().firstOrNull { it.tagName().substringAfter(':') == name }
private fun Element.value(name: String) = child(name)?.text().orEmpty().trim()
private fun plain(text: String) = Jsoup.parseBodyFragment(text).text().trim()
// Keep only text supplied by the feed. No network request to article or image links.
private fun Element.articleBody(): Pair<String, String> {
    for (field in listOf("encoded", "content", "description", "summary")) {
        val element = child(field) ?: continue
        if (element.hasAttr("src") || (field == "content" && element.hasAttr("url"))) continue
        val raw = if (element.childrenSize() > 0) element.html() else element.wholeText()
        require(raw.length <= 300000)
        val html = Jsoup.parseBodyFragment(raw)
        html.select("script,style,iframe,noscript,template,object,form,svg").remove()
        html.select("br,p,li,blockquote,h1,h2,h3,h4,tr,div").forEach { it.after("\n") }
        val text = html.body().wholeText().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString("\n")
        if (text.isNotBlank()) {
            val kind = when (field) {
                "encoded", "content" -> "來源內文"
                "summary" -> "來源摘要"
                else -> "來源文字"
            }
            return text to kind
        }
    }
    return "" to "僅標題"
}

data class ParsedFeed(val title: String, val entries: List<Entry>, val episodes: List<Episode>)

fun feedTime(date: String): Long? = (runCatching { Instant.parse(date) }.getOrNull()
    ?: runCatching { ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant() }.getOrNull())
    ?.toEpochMilli()

fun parseFeed(id: String, bytes: ByteArray): ParsedFeed {
    require(bytes.size <= 2097152)
    val root = xml(bytes)
    val atom = root.tagName().substringAfter(':') == "feed"
    val channel = if (atom) root else requireNotNull(root.child("channel"))
    val entries = linkedMapOf<String, Entry>()
    val episodes = linkedMapOf<String, Episode>()
    channel.children().filter { it.tagName().substringAfter(':') == (if (atom) "entry" else "item") }
        .take(200).forEach { item ->
            val link = if (atom) item.children().firstOrNull {
                it.tagName().substringAfter(':') == "link" && it.attr("rel") in listOf("", "alternate")
            }?.attr("href") else item.value("link")
            val url = link?.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()?.toString()
            val audio = item.child("enclosure")?.takeIf {
                it.attr("type").isBlank() || it.attr("type").startsWith("audio/")
            }?.attr("url")?.let(::https)
            val key = entryKey(id, item.value(if (atom) "id" else "guid"), url, audio)?.second ?: return@forEach
            val date = item.value("pubDate").ifBlank { item.value("published") }.ifBlank { item.value("updated") }
            val time = feedTime(date)
            val title = plain(item.value("title")).ifBlank { "無標題" }
            val (body, kind) = item.articleBody()
            // Keep a single record safely below Android's cursor window.
            require(key.length <= 8192 && title.length <= 4096 && body.length <= 300000)
            entries.putIfAbsent(key, Entry(id, key, title, url, body, time, contentType = kind))
            if (audio != null) {
                episodes.putIfAbsent(key, Episode(id, key, title, audio, durationMs(item.value("duration")),
                    publishedAt = time))
            }
        }
    return ParsedFeed(plain(channel.value("title")), entries.values.toList(), episodes.values.toList())
}

data class Metadata(val title: String, val author: String, val image: ByteArray? = null)
fun decodeText(bytes: ByteArray): String = runCatching {
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
}.getOrElse { bytes.toString(Charset.forName("Big5")) }

fun epub(open: () -> InputStream): Metadata {
    // A shared expansion budget includes skipped entries across all passes.
    var remaining = 32 * 1024 * 1024
    fun member(name: String, limit: Int): ByteArray {
        require(!name.startsWith("/") && ".." !in name.split("/") && '\\' !in name)
        ZipInputStream(open().buffered()).use { zip ->
            val buffer = ByteArray(8192)
            repeat(2048) {
                val entry = zip.nextEntry ?: throw IOException()
                if (entry.name == name) return zip.limited(minOf(limit, remaining)).also { remaining -= it.size }
                while (true) {
                    val n = zip.read(buffer)
                    if (n < 0) break
                    remaining -= n
                    require(remaining >= 0)
                }
            }
            error("EPUB 項目過多")
        }
    }
    val path = xml(member("META-INF/container.xml", 65536)).selectFirst("rootfile")!!.attr("full-path")
    val opf = xml(member(path, 524288))
    val meta = requireNotNull(opf.child("metadata"))
    val image = runCatching {
        val key = meta.selectFirst("meta[name=cover]")?.attr("content")
        val ref = opf.select("item").first {
            "cover-image" in it.attr("properties").split(" ") || it.attr("id") == key
        }
        val target = URI(null, null, "/$path", null).resolve(ref.attr("href")).normalize()
        require(target.scheme == null && target.host == null)
        member(target.path.removePrefix("/"), 4 * 1024 * 1024)
    }.getOrNull()
    return Metadata(meta.value("title"), meta.value("creator"), image)
}

data class Period(val start: ZonedDateTime, val peak: Int?, val low: Double?, val high: Double?)
data class Weather(val zone: ZoneId, val current: ZonedDateTime, val temp: Double?, val feel: Double?,
                   val wind: Double?, val code: Int?, val periods: List<Period>, val days: List<String>) {
    fun next(now: Long) = periods.firstOrNull { it.start.toInstant().toEpochMilli() > now }
    fun stale(now: Long, fetched: Long) = now !in fetched until (fetched + 3 * HOUR) ||
        current.toLocalDate() != Instant.ofEpochMilli(now).atZone(zone).toLocalDate() ||
        now >= current.toInstant().toEpochMilli() + 3 * HOUR
}
fun condition(code: Int?) = when (code) {
    0 -> "晴"
    in 1..3 -> "多雲"
    45, 48 -> "霧"
    in 51..67, in 80..82 -> "雨"
    in 71..77, 85, 86 -> "雪"
    in 95..99 -> "雷雨"
    else -> "暫無資料"
}
fun Double?.degree() = this?.let { "${Math.round(it)}°" } ?: "—"
fun Int?.percent() = this?.let { "$it%" } ?: "暫無資料"
fun weather(raw: String): Weather {
    val json = JSONObject(raw)
    val zone = ZoneId.of(json.getString("timezone"))
    val cur = json.getJSONObject("current")
    fun moment(t: String) = LocalDateTime.parse(t).atZone(zone)
    fun JSONArray.number(i: Int) = optDouble(i).takeIf { it.isFinite() }
    fun JSONObject.number(key: String) = optDouble(key).takeIf { it.isFinite() }
    val hourly = json.getJSONObject("hourly")
    val times = hourly.getJSONArray("time")
    val rain = hourly.optJSONArray("precipitation_probability") ?: JSONArray()
    val temps = hourly.optJSONArray("temperature_2m") ?: JSONArray()
    val periods = (0 until times.length()).groupBy {
        val time = moment(times.getString(it))
        time.withHour(time.hour / 6 * 6).withMinute(0)
    }.map { (start, indices) ->
        val values = indices.mapNotNull { temps.number(it) }
        Period(start, rainPeak(indices.map { rain.number(it)?.toInt() }), values.minOrNull(), values.maxOrNull())
    }
    val daily = json.getJSONObject("daily")
    val dates = daily.getJSONArray("time")
    val days = (0 until minOf(7, dates.length())).map { i ->
        fun field(key: String) = daily.optJSONArray(key)?.number(i)
        dates.getString(i).takeLast(5) + "　" + condition(field("weather_code")?.toInt()) + "　" +
            field("temperature_2m_min").degree() + " – " + field("temperature_2m_max").degree()
    }
    return Weather(zone, moment(cur.getString("time")), cur.number("temperature_2m"),
        cur.number("apparent_temperature"), cur.number("wind_speed_10m"), cur.number("weather_code")?.toInt(), periods, days)
}
