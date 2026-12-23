package tw.inkpocket.s4

import android.os.BatteryManager
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

val mainTabs = listOf(HOME, BOOKS, NEWS, AUDIO, MORE)

/** Retain at most one layout per main tab, scoped to this Activity and window size. */
class LauncherViews(private val a: MainActivity, private val root: LinearLayout) {
    private val date = DateTimeFormatter.ofPattern("HH:mm  MM/dd  E", Locale.TAIWAN)
    private val clock = a.label("", 14, true)
    private val power = a.label("", 14, true)
    private val tabSp = 15
    private val tabs = a.row()
    private val content = a.column()
    private var size = 0 to 0
    private var active = ""
    private var names = mainTabs
    private var lastMinute = -1L
    private var dateText = ""
    private var battery = 0
    private data class Tab(val key: List<Any?>, val body: LinearLayout, val turn: ((Int) -> Unit)?, val page: Int,
                           val bindPage: (() -> Unit)?)
    private val cache = mutableMapOf<String, Tab>()

    init {
        clock.action("顯示待機畫面") { a.standby.show() }
        clock.foreground = CircuitInk.battery(clock) { battery }
        root.add(a.row().apply { fill(clock); add(power) }, a.statusDp)
        root.rule(true)
        root.fill(content)
        root.rule(true)
        root.add(tabs, a.barDp)
    }

    fun resume() {
        lastMinute = -1
        if (a.controller != null) cache.remove(HOME)
    }

    fun trim(keepVisible: Boolean = false) {
        if (keepVisible) cache.keys.retainAll(setOf(a.screen)) else cache.clear()
    }

    private fun header(minute: Long, playing: Boolean) {
        if (minute != lastMinute) {
            lastMinute = minute
            dateText = LocalDateTime.now().format(date)
            val previous = battery
            battery = a.getSystemService(BatteryManager::class.java)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (battery != previous) clock.invalidate()
        }
        val status = when {
            playing -> "▶ "
            a.data.settings.mode == MODE_READ -> "閱讀 "
            a.data.pocket -> "口袋 "
            else -> ""
        }
        val value = "$status$battery%"
        if (power.text != value) power.text = value
        val full = dateText
        val room = root.width - root.paddingLeft - root.paddingRight - power.paint.measureText(value) - a.dp(4)
        val shown = when {
            clock.paint.measureText(full) <= room -> full
            clock.paint.measureText(full.take(12)) <= room -> full.take(12)
            else -> full.take(5)
        }
        if (clock.text != shown) clock.text = shown
    }

    private fun navigation() {
        val dimensions = root.width to root.height
        if (dimensions != size) {
            size = dimensions
            trim()
            val titleWidth = 2 * tabSp * TYPE_MULTIPLIER * a.resources.displayMetrics.scaledDensity
            val minWidth = kotlin.math.ceil(titleWidth).toInt() + 2 * a.dp(2)
            names = if (root.width - 2 * a.dp(GUTTER) >= mainTabs.size * minWidth) mainTabs
                    else listOf(HOME, BOOKS, MORE)
            tabs.removeAllViews()
            for (name in names) tabs.fill(a.button(name, sp = tabSp) { a.go(name) })
            active = ""
        }
        val target = when (a.screen) {
            STORY, FILTERS, CATALOG, QUOTAS -> NEWS
            PLAYER, EPISODES, RADIO -> AUDIO
            IMPORT, DETAILS -> BOOKS
            in names -> a.screen
            else -> MORE
        }
        if (target == active) return
        names.forEachIndexed { i, name ->
            if (name == active || name == target) {
                val selected = name == target
                val button = tabs.getChildAt(i) as TextView
                button.action(name, selected) { a.go(name) }
                button.setTextColor(if (selected) PAPER else INK)
            }
        }
        active = target
    }

    fun render(build: () -> Unit) {
        val minute = System.currentTimeMillis() / 60000
        val playing = a.controller?.isPlaying == true
        val hidden = a.power.focused
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child !== content) child.visibility = if (hidden) android.view.View.GONE else android.view.View.VISIBLE
        }
        if (!hidden) {
            header(minute, playing)
            navigation()
        }
        val data = a.data
        val key = when (a.screen) {
            HOME -> listOf(data.settings, data.latest, data.forecast, data.news.asSequence()
                .filter { it.readAt == 0L }.take(1).toList(), data.resume, data.feeds, minute, playing, a.currentRadio, a.radioStatus)
            BOOKS -> listOf(data.books, data.authors, data.scanning, data.shelfQuery, a.vm.query.value)
            NEWS -> listOf(data.settings, data.feeds, a.favorites, if (a.favorites) data.saved else data.news)
            AUDIO -> listOf(data.feeds, data.shows)
            MORE -> listOf(data.settings)
            else -> null
        }?.takeIf { a.page == 0 || a.screen == BOOKS || a.screen == NEWS }
        val hit = if (key == null) null else cache[a.screen]?.takeIf { it.key == key }
        if (hit != null) {
            a.body = hit.body
            a.turn = hit.turn
            if (hit.bindPage != null) hit.bindPage() else a.page = hit.page
            if (hit.body.parent === content) return
        } else {
            a.body = a.column()
            a.turn = null
            val bind = if (a.screen == NEWS) a.news() else { build(); null }
            if (key != null) cache[a.screen] = Tab(key, a.body, a.turn, a.page, bind)
        }
        content.removeAllViews()
        content.fill(a.body)
    }
}
