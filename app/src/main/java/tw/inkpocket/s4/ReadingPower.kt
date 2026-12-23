package tw.inkpocket.s4

import android.content.Intent
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.provider.Settings
import android.view.View
import android.view.Window
import androidx.datastore.preferences.core.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.time.*

const val POWER = "閱讀與省電"
const val HEALTH = "裝置診斷"
const val READING = "閱讀統計"
internal const val MODE_READ = 1
internal const val MODE_LISTEN = 2
internal val usageKey = intPreferencesKey("usageProfile")
internal val toneKey = intPreferencesKey("screenTone")
internal val smartKey = booleanPreferencesKey("adaptiveLight")
internal val refreshKey = intPreferencesKey("refreshPages")
internal val readerFontKey = booleanPreferencesKey("epubReaderFont")
internal val Preferences.mode get() = (this[usageKey] ?: 0).coerceIn(0, 2)
internal val Preferences.offlineMode get() = mode == MODE_READ || this[pocketKey] == true
internal val HomeData.focusHome get() = settings.mode == MODE_READ || settings[focusKey] == true
internal val Preferences.night get() = this[toneKey] == 2
internal val Preferences.smart get() = this[smartKey] != false

internal fun sourceDue(now: Long, last: Long?, ttl: Long, mode: Int, zone: ZoneId = ZoneId.systemDefault()): Boolean {
    if (mode == MODE_READ) return false
    val time = Instant.ofEpochMilli(now).atZone(zone)
    val morning = time.hour in 5..11 && (last == null ||
        last < time.toLocalDate().atTime(5, 0).atZone(zone).toInstant().toEpochMilli())
    val period = if (mode == MODE_LISTEN) (ttl * 2).coerceAtLeast(3 * HOUR) else ttl
    return morning || shouldRefresh(true, false, false, now, last, period)
}

internal fun lightLevel(system: Float, tone: Int, dim: Boolean): Float {
    if (!dim && tone == 0) return -1f
    val normal = system.coerceIn(0f, 1f).coerceAtMost(when (tone) {
        1 -> .24f
        2 -> .12f
        else -> 1f
    })
    return (if (dim) normal / 2 else normal).coerceAtLeast(.001f)
}

internal fun Window.screenLevel(value: Float) {
    val params = attributes
    if (params.screenBrightness != value) {
        params.screenBrightness = value
        attributes = params
    }
}

internal fun View.night(enable: Boolean) {
    val paint = if (enable) Paint().apply {
        colorFilter = ColorMatrixColorFilter(floatArrayOf(
            -1f,0f,0f,0f,255f, 0f,-1f,0f,0f,255f, 0f,0f,-1f,0f,255f, 0f,0f,0f,1f,0f))
    } else null
    setLayerType(if (enable) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE, paint)
}

internal class ReadingPower(private val a: MainActivity) {
    var focused = false
        private set
    var offset = 0
    var anchor: Int? = null
    private var dark = false
    private var tone = -1
    private var interval = 0
    private var count = 0
    private var refresh: Job? = null
    fun toggleFocus() {
        anchor = offset
        focused = !focused
        a.draw()
    }
    fun leaveFocus() {
        anchor = null
        focused = false
    }

    fun activeLight(dim: Boolean = false): Float {
        val profile = a.data.settings[toneKey] ?: 0
        if (profile == 0 && !dim) return -1f
        val level = Settings.System.getInt(a.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 90)
        return lightLevel(level / 255f, profile, dim)
    }

    fun applyProfile(root: View) {
        val settings = a.data.settings
        if (dark != settings.night) {
            dark = settings.night
            root.night(dark)
        }
        if (tone != (settings[toneKey] ?: 0)) {
            tone = settings[toneKey] ?: 0
            a.standby.interact()
        }
        if (interval != (settings[refreshKey] ?: 0)) {
            interval = settings[refreshKey] ?: 0
            count = 0
            refresh?.cancel()
        }
    }

    fun stop() {
        refresh?.cancel()
        a.window.screenLevel(-1f)
    }

    fun turned() {
        if (interval > 0 && ++count >= interval) fullRefresh()
    }

    fun fullRefresh() {
        count = 0
        refresh?.cancel()
        refresh = a.lifecycleScope.launch {
            delay(250)
            if (!a.hasWindowFocus() || a.standby.visible) return@launch
            // The firmware's full-refresh broadcast is protected. Only draw inside this window.
            val decor = a.window.decorView
            val first = if (dark) Color.WHITE else Color.BLACK
            val flash = ColorDrawable(first).apply { setBounds(0, 0, decor.width, decor.height) }
            decor.overlay.add(flash)
            try {
                delay(190)
                if (!a.hasWindowFocus() || a.standby.visible) return@launch
                flash.color = if (dark) Color.BLACK else Color.WHITE
                delay(190)
            } finally {
                decor.overlay.remove(flash)
            }
        }
    }
}

internal fun MainActivity.powerScreen() {
    val p = data.settings
    val modes = listOf("日常", "純閱讀", "收聽")
    val tones = listOf("系統", "日間", "夜間")
    val counts = listOf(0, 5, 10, 15, 20)
    fun every(n: Int) = if (n == 0) "關" else "每 $n 頁"
    heading(POWER)
    val items = listOf<Pair<String, () -> Unit>>(
        "模式　${modes[p.mode]}" to {
            choose("使用模式", listOf("日常　一般同步", "純閱讀　專注、停自動同步", "收聽　降低同步頻率")) {
                vm.change { prefs -> prefs[usageKey] = it }
                if (it == MODE_READ) toast("保留連線，可手動關閉 Wi-Fi 或藍牙")
                else if (p[pocketKey] == true) toast("口袋模式仍開啟，自動同步暫停")
            }
        },
        "顯示　${tones.getOrElse(p[toneKey] ?: 0) { tones.first() }}" to {
            choose("墨間顯示", listOf("系統亮度", "日間　白底黑字", "夜間　黑底白字")) {
                vm.change { prefs -> prefs[toneKey] = it }
            }
        },
        "EPUB 字型　${if (p[readerFontKey] == true) "閱讀器" else "原書"}" to {
            choose("EPUB 字型", listOf("使用閱讀器字型", "保留原書字型", "清除字型快取", "使用說明")) { choice ->
                when (choice) {
                    0 -> if (p[readerFontKey] != true) {
                        confirm("使用閱讀器字型？原書會保留。原廠閱讀器會分開記錄進度，首次開啟請跳回原章節。") {
                            vm.change { it[readerFontKey] = true }
                        }
                    }
                    1 -> vm.change { it[readerFontKey] = false }
                    2 -> confirm("清除墨間的 EPUB 排版快取？原書會保留，下次開書時重新建立。") {
                        lifecycleScope.launch {
                            val ok = withContext(Dispatchers.IO) { runCatching { app.books.fonts.clear() }.isSuccess }
                            toast(if (ok) "已清除字型快取" else "快取清除未完成")
                        }
                    }
                    else -> showInfo("選「使用閱讀器字型」後，從墨間開啟 EPUB 會忽略書內指定的字型。請在閱讀器選擇喜歡的字型。\n\n快取上限 64 MiB，單本上限 32 MiB。切換前請記下章節，閱讀器可能分開記錄進度。")
                }
            }
        },
        "閒置降光　${if (!p.smart || standbySeconds(p[idleSeconds]) == 0) "關" else if (standbySeconds(p[idleSeconds]) == DIM_AFTER) "待機時" else "$DIM_AFTER 秒"}" to {
            if (standbySeconds(p[idleSeconds]) == 0) standby.settings() else vm.change { it[smartKey] = !p.smart }
        },
        "立即黑白重繪" to { power.fullRefresh() },
        "翻頁重繪　${every(p[refreshKey] ?: 0)}" to {
            choose("墨間翻頁重繪", counts.map(::every)) { vm.change { prefs -> prefs[refreshKey] = counts[it] } }
        },
        "Wi-Fi 設定" to { external(Intent(Settings.ACTION_WIFI_SETTINGS)) },
        "藍牙設定" to { external(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
        HEALTH to { go(HEALTH) },
        "前光與休眠設定" to { external(Intent(Settings.ACTION_DISPLAY_SETTINGS)) },
        "使用說明" to {
            showInfo("待機計時開啟時，預設 $DIM_AFTER 秒降光一半，$DEFAULT_STANDBY 秒顯示待機圖並降至最低。點一下恢復。\n\n純閱讀暫停自動同步。收聽時訂閱每 3 小時、天氣每 6 小時檢查。連線由你控制。\n\n選讀可切換專注。黑白重繪會短暫閃動減輕殘影，僅計墨間內翻頁。硬體全刷與外部閱讀器請用各自設定。")
        }
    )
    list(items, "", listDp / if (large) 59 else 50) { button(it.first, align = LEFT, onTap = it.second) }
}
