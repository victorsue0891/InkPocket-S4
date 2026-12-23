package tw.inkpocket.s4

import android.content.*
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.view.View
import android.widget.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.io.File
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.UUID

private val shortDate = DateTimeFormatter.ofPattern("MM/dd HH:mm")
fun timestamp(ms: Long?, zone: ZoneId = ZoneId.systemDefault()) =
    ms?.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).format(shortDate) }
        ?: "無時間"

fun MainActivity.sync() {
    if (data.pocket) confirm("口袋模式已開啟。仍要連線更新一次？") { app.sync.request(true) }
    else app.sync.request(true)
}

fun MainActivity.summary(): String {
    val sky = data.sky ?: return "${data.city}　天氣預報 →"
    val f = data.forecast!!
    val now = System.currentTimeMillis()
    if (sky.stale(now, f.fetchedAt)) return "${data.city}　預報已過期"
    val next = sky.next(now)
    val rain = next?.peak?.let { "雨 $it%" } ?: "預報"
    val time = if (large || next == null) "" else "${next.start.hour}時"
    return "${data.city}  ${sky.temp.degree()}  $time $rain"
}

private fun MainActivity.city() {
    val options = listOf(TAIPEI, "台中|24.1477|120.6736|Asia/Taipei", "高雄|22.6273|120.3014|Asia/Taipei",
        "花蓮|23.991|121.611|Asia/Taipei", "東京|35.676|139.65|Asia/Tokyo")
    fun use(value: String) {
        lifecycleScope.launch {
            vm.change { it[locationKey] = value }.join()
            page = 0
            app.sync.request()
        }
    }
    choose("選擇城市", options.map { it.substringBefore('|') } + "自訂座標") { i ->
        if (i < options.size) use(options[i])
        else ask("城市,緯度,經度,時區", "台北,25.033,121.5654,Asia/Taipei") { input ->
            runCatching {
                val parts = input.split(',', '，').map { it.trim() }
                require(parts.size == 4 && parts[0].isNotEmpty() && '|' !in input)
                require(parts[1].toDouble() in -90.0..90.0 && parts[2].toDouble() in -180.0..180.0)
                ZoneId.of(parts[3])
                use(parts.joinToString("|"))
            }.onFailure { toast("請檢查座標與時區") }
        }
    }
}

fun MainActivity.forecast() {
    heading(data.city, "城市") { city() }
    val f = data.forecast
    val sky = data.sky
    if (f == null || sky == null) body.fill(label("暫無資料，請連線更新", lines = 2, align = CENTER))
    else {
        val now = System.currentTimeMillis()
        val old = sky.stale(now, f.fetchedAt)
        val titleHeight = if (large) 138 else 108
        val metaHeight = 42
        body.add(label(if (old) "預報已過期\n${timestamp(f.intervalStart, sky.zone)}" else
            "${sky.temp.degree()}  ${condition(sky.code)}\n體感 ${sky.feel.degree()}", 19, true, lines = 2), titleHeight)
        val wind = "風速 ${sky.wind ?: "—"} km/h"
        val updated = "更新 ${timestamp(f.fetchedAt, sky.zone)}"
        if (!large) {
            body.add(label(wind, 14), metaHeight)
            body.add(label(updated, 12), metaHeight)
        }
        val periods = sky.periods.filter { it.start.plusHours(6).toInstant().toEpochMilli() > now }.take(5)
            .map {
                val time = it.start.format(DateTimeFormatter.ofPattern("MM/dd HH"))
                "$time–${(it.start.hour + 6)%24} 時\n${it.low.degree()}–${it.high.degree()}  雨 ${it.peak.percent()}"
            }
        val forecast = periods + sky.days + listOf("各時段顯示逐時降雨機率最高值", sky.zone.id) +
            if (large) listOf(wind, updated) else emptyList()
        list(forecast, "暫無資料", 1) {
            label(it, when (it) { wind -> 14; updated -> 12; else -> 15 }, lines = 3)
        }
    }
    controls("Open-Meteo" to { external(Intent(Intent.ACTION_VIEW, Uri.parse("https://open-meteo.com/"))) },
        "更新" to { sync() })
}

fun MainActivity.feeds() {
    heading("訂閱與同步", "更新") { sync() }
    fun add(kind: String) {
        ask("加入$kind", "https://…") { input ->
            val url = https(input)
            if (url == null) toast("僅接受 HTTPS 網址")
            else lifecycleScope.launch {
                val id = UUID.randomUUID().toString()
                if (db.add(Feed(id, kind, Uri.parse(url).host!!, url)) == -1L) toast("已訂閱此網址")
                else sync()
            }
        }
    }
    controls("推薦" to { go(CATALOG) }, "＋新聞" to { add(NEWS) }, "＋節目" to { add(AUDIO) })
    list(data.feeds, "貼上 HTTPS RSS 或 Atom 網址\n下載的單集會保留在本機") { f ->
        val status = when {
            !f.enabled -> "已停用"
            f.lastSuccess == 0L -> "待更新"
            else -> timestamp(f.lastSuccess)
        }
        item(f.label(), f.kind + (if (f.kind == NEWS && f.enabled) " ${f.quota}則 " else " ") + status) {
            choose(f.url, listOf(if (f.enabled) "停用" else "啟用", "複製網址", "修改來源網址", "移除來源")) { i ->
                when (i) {
                    0 -> lifecycleScope.launch {
                        db.toggle(f.id)
                        if (!f.enabled && !data.pocket) app.sync.subscriptionsChanged()
                    }
                    1 -> copyLink(f.url)
                    2 -> ask("修改訂閱，保留既有資料", "https://…", f.url) { input ->
                        val url = https(input)
                        if (url == null) toast("僅接受 HTTPS 網址")
                        else lifecycleScope.launch {
                            if (db.editSource(f.id, url) == 0) toast("網址已存在")
                            else if (f.enabled) sync()
                        }
                    }
                    else -> confirm("移除此來源、文章與已下載的單集？") {
                        lifecycleScope.launch {
                            val paths = db.audioPaths(f.id)
                            if (controller?.currentMediaItem?.mediaId?.startsWith(f.id + "/") == true) controller?.clearMediaItems()
                            db.remove(f.id)
                            withContext(Dispatchers.IO) { paths.forEach { File(it).delete() } }
                        }
                    }
                }
            }
        }
    }
}
private fun MainActivity.copyLink(url: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("網址", url))
    toast("已複製網址")
}

fun MainActivity.news(): (() -> Unit)? {
    val active = words(data.settings[includeKey]).isNotEmpty() || words(data.settings[excludeKey]).isNotEmpty()
    val rows = if (favorites) data.saved else data.news
    val title = when {
        favorites -> "我的收藏"
        active -> "已篩選"
        else -> "今日選讀"
    }
    val caption = if (large) title.takeLast(2) else title
    heading(if (rows.size < 10) "$caption · ${rows.size}" else "$caption ${rows.size}", FEEDS) { go(FEEDS) }
    controls("晨間十則" to { beginMorning() }, "篩選" to { go(FILTERS) },
        (if (favorites) "新聞" else "收藏") to {
        favorites = !favorites
        page = 0
        draw()
    })
    val empty = when {
        favorites -> "尚未收藏新聞"
        active -> "沒有符合的文章，請調整篩選設定"
        else -> "尚無文章\n點「訂閱」選擇來源或更新"
    }
    if (rows.isEmpty()) {
        page = 0
        body.fill(label(empty, 16, lines = 5, align = CENTER))
        return null
    }
    val count = this.rows
    val last = rows.lastIndex / count
    val slot = column()
    body.fill(slot)
    val bindings = List(count) { i ->
        val title = label("", 16, true, if (large) 1 else 2)
        val subtitle = label("", 13).apply { setTextColor(MID) }
        val line = column().apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            add(title)
            add(subtitle)
            action("") { rows.getOrNull(page * count + i)?.let { showStory(it, saved = favorites) } }
        }
        slot.rule()
        slot.fill(line)
        fun bind(e: Entry?) {
            line.visibility = if (e == null) View.INVISIBLE else View.VISIBLE
            if (e == null) return
            title.text = (if (e.starred) "★ " else "") + (if (e.readAt == 0L) "● " else "") + e.title
            line.contentDescription = title.text
            subtitle.text = data.feeds.find { it.id == e.feedId }?.label().orEmpty() + "  " + timestamp(e.publishedAt).take(5) + if (e.contentType == "來源內文") " 全文" else ""
        }
        ::bind
    }
    val controls = if (last > 0) PageControls(this) else null
    var displayed = -1
    fun bindPage() {
        page = page.coerceIn(0, last)
        if (displayed == page) return
        displayed = page
        bindings.forEachIndexed { i, bind -> bind(rows.getOrNull(page * count + i)) }
        controls?.update(page, page > 0, page < last)
    }
    if (last > 0) turn = { delta ->
        if (page + delta in 0..last) { page += delta; bindPage(); power.turned() }
    }
    bindPage()
    return ::bindPage
}
private fun MainActivity.source(e: Entry) = timestamp(e.publishedAt) + "　" + data.feeds.find { it.id == e.feedId }?.label().orEmpty()

fun MainActivity.beginMorning() {
    lifecycleScope.launch {
        val used = db.used(LocalDate.now().toString())
        val picks = digest(data.news, data.feeds, used)
        if (picks.isEmpty()) toast(if (used.isEmpty()) "目前沒有符合配額的未讀新聞" else "晨間精選已讀完")
        else showStory(picks.first(), picks)
    }
}
fun MainActivity.showStory(e: Entry, picks: List<Entry> = emptyList(), saved: Boolean = false) {
    lifecycleScope.launch {
        val entry = db.article(e.feedId, e.stableId) ?: return@launch toast("來源已移除")
        val now = System.currentTimeMillis()
        if (picks.isEmpty()) db.read(e.feedId, e.stableId, now)
        else db.readMorning(entry, LocalDate.now().toString(), now)
        article = entry
        morning = picks
        fromSaved = saved
        go(STORY)
    }
}

/** Only retain line breaks for the most recently displayed text. */
class Pagination {
    private data class Key(val text: String, val width: Int, val height: Int, val sp: Float, val gap: Float)
    private var key: Key? = null
    private var breaks: List<Int> = emptyList()
    fun offsets(text: String, view: TextView, width: Int, maxH: Int): List<Int> {
        val next = Key(text, width, maxH, view.textSize, view.lineSpacingExtra)
        if (key == next) return breaks
        // CJK fallback fonts can have taller lines than the primary Latin font.
        val builder = StaticLayout.Builder.obtain(text, 0, text.length, view.paint, width)
            .setLineSpacing(view.lineSpacingExtra, view.lineSpacingMultiplier)
            .setIncludePad(view.includeFontPadding)
            .setBreakStrategy(view.breakStrategy)
            .setHyphenationFrequency(view.hyphenationFrequency)
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            builder.setUseLineSpacingFromFallbacks(view.isFallbackLineSpacing)
        }
        val layout = builder.build()
        val offsets = mutableListOf(0)
        var top = 0
        for (i in 0 until layout.lineCount) {
            if (layout.getLineBottom(i) - top > maxH && i > 0) {
                offsets.add(layout.getLineStart(i))
                top = layout.getLineTop(i)
            }
        }
        key = next
        breaks = offsets
        return breaks
    }
}

fun MainActivity.textPages(text: String, reserved: Int, sp: Int = 17) {
    val view = label("", sp, lines = Int.MAX_VALUE, align = android.view.Gravity.TOP)
    view.ellipsize = null
    view.breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
    view.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
    view.setLineSpacing(dp(3).toFloat(), 1f)
    val width = (resources.displayMetrics.widthPixels - 2 * dp(GUTTER)).coerceAtLeast(1)
    val available = if (power.focused) heightDp - barDp - 5 else listDp - reserved - 3
    val maxH = dp(available.coerceAtLeast(48))
    val offsets = pagination.offsets(text, view, width, maxH)
    if (screen == STORY) {
        power.anchor?.let { start -> page = offsets.indexOfLast { it <= start } }
        power.anchor = null
    }
    page = page.coerceIn(0, offsets.lastIndex)
    if (screen == STORY) power.offset = offsets[page]
    val end = offsets.getOrNull(page + 1)
    val slice = text.substring(offsets[page], end ?: text.length)
    view.text = if (end == null) slice else slice.removeSuffix("\n")
    if (power.focused) view.action("離開專注") { power.toggleFocus() }
    body.fill(view)
    if (offsets.size > 1) pager(page < offsets.lastIndex)
}

fun MainActivity.story() {
    val selected = article ?: return
    val list = if (fromSaved) data.saved else data.news
    val summary = list.firstOrNull { it.feedId == selected.feedId && it.stableId == selected.stableId }
    val e = summary?.copy(text = selected.text) ?: selected
    val i = morning.indexOfFirst { it.feedId == e.feedId && it.stableId == e.stableId }
    val kind = if (e.text.isBlank()) "僅標題" else e.contentType
    if (!power.focused) body.add(row().apply {
        fill(label(if (i < 0) kind else "晨報 ${i+1}/${morning.size}", 16, true))
        add(button("專注", sp = 15) { power.toggleFocus() }, if (large) 88 else 76)
        add(button("返回", sp = 15) { onBackPressedDispatcher.onBackPressed() }, if (large) 88 else 76)
    }, headingDp)
    val text = e.title + "\n" + source(e) + (if (i >= 0) "　${e.contentType}" else "") + "\n\n" + e.text.ifBlank { "來源僅提供標題或連結，未取得內文。" }
    textPages(text, if (e.url != null) 2 * barDp else barDp)
    if (power.focused) return
    if (e.url != null) controls("原文" to {
        external(Intent(Intent.ACTION_VIEW, Uri.parse(e.url))) { toast("無瀏覽器，可複製網址") }
    }, "複製網址" to { copyLink(e.url) })
    val next = if (i >= 0) morning.getOrNull(i + 1) else summary?.let { list.getOrNull(list.indexOf(it) + 1) }
    controls((if (e.starred) "已收藏" else "收藏") to { lifecycleScope.launch { db.star(e.feedId, e.stableId) } },
        (if (next == null) "已讀完" else "下一則") to { if (next == null) go(NEWS) else showStory(next, morning, fromSaved) })
}
