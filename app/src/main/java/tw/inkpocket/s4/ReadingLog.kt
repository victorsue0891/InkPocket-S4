package tw.inkpocket.s4

import android.content.*
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import java.time.*

private val Context.readingData by preferencesDataStore("reading")
internal data class ReadingTotals(val today: Long, val week: Long, val streak: Int, val opens: Int)
private fun durationKey(d: LocalDate) = longPreferencesKey("duration/$d")
private fun openKey(d: LocalDate) = intPreferencesKey("opens/${YearMonth.from(d)}")

internal fun MutablePreferences.addDuration(start: Instant, elapsed: Long, zone: ZoneId) {
    var cursor = start
    val end = start.plusMillis(elapsed.coerceAtLeast(0))
    while (cursor < end) {
        val date = cursor.atZone(zone).toLocalDate()
        val next = minOf(end, date.plusDays(1).atStartOfDay(zone).toInstant())
        val key = durationKey(date)
        this[key] = (this[key] ?: 0L) + Duration.between(cursor, next).toMillis()
        cursor = next
    }
}

internal fun MutablePreferences.addOpening(day: LocalDate) {
    val key = openKey(day)
    this[key] = (this[key] ?: 0) + 1
}

internal fun Preferences.totals(day: LocalDate): ReadingTotals {
    fun time(d: LocalDate) = this[durationKey(d)] ?: 0L
    val week = (0 until day.dayOfWeek.value).sumOf { time(day.minusDays(it.toLong())) }
    var d = if (time(day) > 0) day else day.minusDays(1)
    var streak = 0
    while (time(d) > 0) { streak++; d = d.minusDays(1) }
    return ReadingTotals(time(day), week, streak, this[openKey(day)] ?: 0)
}

// One in-memory session per successful handoff. Never infer time across a process restart.
internal class ReadingLog(private val app: Pocket, private val store: androidx.datastore.core.DataStore<Preferences> = app.readingData) {
    private val edits = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    init {
        app.scope.launch {
            for (operation in edits) try { operation() }
            catch (_: java.io.IOException) { app.message.emit("無法更新閱讀統計") }
        }
    }
    private var active = false
    private var startTime: Instant? = null
    private var elapsed = 0L
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!active) return
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> pause()
                Intent.ACTION_SCREEN_ON -> resume()
            }
        }
    }

    fun start() {
        finish()
        val day = LocalDate.now()
        edits.trySend { store.edit { it.addOpening(day) } }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
        try {
            ContextCompat.registerReceiver(app, screen, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            active = true
            resume()
        } catch (_: SecurityException) { app.message.tryEmit("本次無法計時") }
    }

    private fun resume() {
        if (startTime != null) return
        elapsed = SystemClock.elapsedRealtime()
        startTime = Instant.now()
    }

    private fun pause() {
        val start = startTime ?: return
        startTime = null
        val ms = SystemClock.elapsedRealtime() - elapsed
        val zone = ZoneId.systemDefault()
        edits.trySend { store.edit { it.addDuration(start, ms, zone) } }
    }

    fun finish() {
        if (!active) return
        active = false
        app.unregisterReceiver(screen)
        pause()
    }

    suspend fun read(): ReadingTotals {
        val barrier = CompletableDeferred<Unit>()
        edits.send { barrier.complete(Unit) }
        barrier.await()
        return store.data.first().totals(LocalDate.now())
    }

    fun clear() { edits.trySend { store.edit { it.clear() } } }
}

private fun readingTime(ms: Long) = when {
    ms == 0L -> "0 分"
    ms < 60000 -> "不到 1 分"
    ms < HOUR -> "${ms / 60000} 分"
    else -> "${ms / HOUR} 時 ${ms / 60000 % 60} 分"
}

internal fun MainActivity.readingScreen() {
    heading(READING)
    val slot = column()
    body.fill(slot)
    lifecycleScope.launch {
        val r = try { withContext(Dispatchers.Default) { app.reading.read() } }
            catch (_: java.io.IOException) { return@launch toast("無法讀取閱讀統計") }
        if (screen != READING || slot.parent !== body) return@launch
        listOf("今日　${readingTime(r.today)}", "本週　${readingTime(r.week)}",
            "連續　${r.streak} 天", "本月開書　${r.opens} 次").forEach {
            slot.rule()
            slot.fill(label(it, if (large) 14 else 16, true))
        }
    }
    body.add(button("最近閱讀 →") {
        vm.query.value = ShelfQuery(mode = 2, rows = rows)
        go(BOOKS)
    }, barDp)
    controls("估算說明" to {
        showInfo("從墨間開書到返回的亮屏時間，週一開始計算。若切到其他程式，時間可能多算。系統終止墨間時，未結算的時間會遺失。\n\n連續天數計到今天或昨天。本月每次成功開書算一次。只儲存本機統計，最近閱讀來自書架。")
    }, "清除" to {
        confirm("清除累計時間與開書次數？書籍、最近閱讀和閱讀器進度都會保留。") {
            app.reading.clear()
            draw()
        }
    })
}
