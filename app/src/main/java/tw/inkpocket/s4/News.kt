package tw.inkpocket.s4

import androidx.datastore.preferences.core.*
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

data class NewsSource(val name: String, val url: String, val topic: String, val default: Boolean = false)

val catalog = listOf(
    NewsSource("公視新聞網", "https://news.pts.org.tw/xml/newsfeed.xml", "台灣時事", true),
    NewsSource("中央社國際", "https://feeds.feedburner.com/rsscna/intworld", "國際焦點", true),
    NewsSource("科技新報", "https://technews.tw/feed/", "半導體與產業", true),
    NewsSource("INSIDE", "https://www.inside.com.tw/feed/rss", "科技與創業", true),
    NewsSource("癮科技 Cool3C", "https://www.cool3c.com/rss", "硬體與新品", true),
    NewsSource("BBC 中文", "https://feeds.bbci.co.uk/zhongwen/trad/rss.xml", "國際觀點", true),
    NewsSource("紐約時報中文網", "https://cn.nytimes.com/rss/zh-hant/", "國際深度報導", true),
    NewsSource("中央社科技", "https://feeds.feedburner.com/rsscna/technology", "科技動態"),
    NewsSource("中央社生活", "https://feeds.feedburner.com/rsscna/lifehealth", "生活與醫藥"),
    NewsSource("報導者", "https://www.twreporter.org/a/rss2.xml", "深度報導")
)

fun Feed.label() = catalog.firstOrNull { it.url == url }?.name ?: title

// Only called on creation and the v2 -> v3 migration. A removal sticks across launches.
fun seedNews(db: SupportSQLiteDatabase) {
    for (source in catalog.filter { it.default }) {
        db.execSQL("INSERT OR IGNORE INTO Feed (id,kind,title,url,lastSuccess,enabled,quota) VALUES (?,?,?,?,0,1,2)",
            arrayOf(java.util.UUID.randomUUID().toString(), NEWS, source.name, source.url))
    }
}

val includeKey = stringPreferencesKey("include")
val excludeKey = stringPreferencesKey("exclude")
val showRepeatsKey = booleanPreferencesKey("showRepeats")
fun words(raw: String?) = raw.orEmpty().split(',', '，', '、', '\n', ';', '；')
    .map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase(Locale.ROOT) }

// Use literal, bound parameters. No need to load every full article into the launcher.
fun articleQuery(settings: Preferences): SimpleSQLiteQuery {
    val args = mutableListOf<String>()
    val sql = StringBuilder("""SELECT e.feedId,e.stableId,e.title,e.url,'' AS text,e.publishedAt,
        e.readAt,e.starred,e.contentType FROM Entry e JOIN Feed f ON e.feedId=f.id
        WHERE f.enabled=1 AND f.kind=?""")
    args += NEWS
    for (key in listOf(includeKey, excludeKey)) {
        val terms = words(settings[key]).map(NewsChinese::convert).distinct()
        if (terms.isEmpty()) continue
        sql.append(if (key == includeKey) " AND (" else " AND NOT (")
        sql.append(terms.joinToString(" OR ") {
            if (it.length <= 2 && it.all { ch -> ch in 'a'..'z' || ch in 'A'..'Z' }) {
                // An acronym between Chinese characters is a word. "Air" must not match "AI".
                args += "*[^a-z0-9]${it.lowercase(Locale.ROOT)}[^a-z0-9]*"
                "lower(' ' || e.title || ' ' || e.text || ' ') GLOB ?"
            } else {
                args += it
                args += it
                if ('台' in it || '臺' in it)
                    "(instr(replace(lower(e.title),'臺','台'),replace(lower(?),'臺','台')) > 0 OR " +
                        "instr(replace(lower(e.text),'臺','台'),replace(lower(?),'臺','台')) > 0)"
                else "(instr(lower(e.title),lower(?)) > 0 OR instr(lower(e.text),lower(?)) > 0)"
            }
        })
        sql.append(")")
    }
    sql.append(" ORDER BY e.publishedAt DESC,e.rowid DESC")
    return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
}

private fun canonicalLink(raw: String?): String? {
    val url = raw?.toHttpUrlOrNull() ?: return null
    val result = url.newBuilder().scheme("https").fragment(null)
    for (key in url.queryParameterNames) {
        if (key.startsWith("utm_", true) || key.lowercase() in setOf("fbclid","gclid","mc_cid","mc_eid"))
            result.removeAllQueryParameters(key)
    }
    return result.build().toString().trimEnd('/')
}

private val digits = Regex("[0-9]+")
private val punctuation = Regex("[^\\p{L}\\p{N}]")
private class Headline(val entry: Entry) {
    val title = Normalizer.normalize(entry.title.take(256), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(punctuation, "")
    val grams by lazy { title.windowed(2).toSet() }
    val numbers by lazy { digits.findAll(title).map { it.value }.toSet() }

    fun similar(other: Headline): Boolean {
        if (entry.feedId == other.entry.feedId || title.length < 6 || other.title.length < 6) return false
        if (title == other.title) return true
        if (minOf(title.length, other.title.length) < 12 || numbers != other.numbers) return false
        val threshold = 0.78 * (grams.size + other.grams.size)
        var possible = minOf(grams.size, other.grams.size)
        if (2 * possible < threshold) return false
        val smaller = if (grams.size <= other.grams.size) grams else other.grams
        val larger = if (smaller === grams) other.grams else grams
        for (gram in smaller) {
            if (gram !in larger && 2 * --possible < threshold) return false
        }
        return true
    }
}

// Input is newest first. Keep source rows intact so saved items and the unmerged view remain available.
fun distinctNews(entries: List<Entry>): List<Entry> {
    val links = hashSetOf<String>()
    val recent = ArrayDeque<Headline>()
    return entries.filter { e ->
        val url = canonicalLink(e.url)
        if (url != null && !links.add(url)) return@filter false
        val item = Headline(e)
        val time = e.publishedAt
        while (recent.isNotEmpty() && (recent.size >= 200 ||
                (time != null && abs((recent.first().entry.publishedAt ?: time) - time) > 48 * HOUR))) {
            recent.removeFirst()
        }
        val keep = recent.none { item.similar(it) }
        if (keep) recent.addLast(item)
        keep
    }
}

// A read/star update changes the row, but leaves all duplicate decisions intact.
// Keep just one ordered input and its visible indices per active query.
class NewsMerger {
    private var previous = emptyList<Entry>()
    private var visibleRows = emptyList<Int>()
    fun visible(entries: List<Entry>): List<Entry> {
        if (entries.size != previous.size || entries.indices.any { i ->
                val a = entries[i]
                val b = previous[i]
                a.feedId != b.feedId || a.stableId != b.stableId || a.title != b.title ||
                    a.url != b.url || a.publishedAt != b.publishedAt
            }) {
            val kept = distinctNews(entries)
            var next = 0
            visibleRows = entries.indices.filter { i ->
                if (entries[i] === kept.getOrNull(next)) { next++; true } else false
            }
            previous = entries
            return kept
        }
        return visibleRows.map { entries[it] }
    }
}

data class NewsList(val visible: List<Entry>, val saved: List<Entry>, val merged: Int)

fun digest(entries: List<Entry>, feeds: List<Feed>, alreadyRead: List<MorningRead>): List<Entry> {
    val used = alreadyRead.groupingBy { it.feedId }.eachCount()
    val limits = feeds.filter { it.kind == NEWS && it.enabled }.associate { it.id to it.quota }
    val candidates = entries.filter { it.readAt == 0L && it.feedId in limits }.groupBy { it.feedId }
    val result = mutableListOf<Entry>()
    val remaining = (10 - alreadyRead.size).coerceAtLeast(0)
    for (round in 0 until 10) {
        val batch = candidates.mapNotNull { (id, articles) ->
            if (round + (used[id] ?: 0) >= limits.getValue(id)) null else articles.getOrNull(round)
        }.sortedByDescending { it.publishedAt }
        if (batch.isEmpty()) break
        result += batch.take(remaining - result.size)
        if (result.size == remaining) break
    }
    return result
}
