package tw.inkpocket.s4

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.*
import android.os.*
import android.provider.Settings
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*

private val Context.health get() = getSharedPreferences("device_health", Context.MODE_PRIVATE)
private val Context.bootCount get() = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)

internal fun Pocket.recordBoot() {
    val current = bootCount
    if (current < 0) return
    val prefs = health
    val last = prefs.getInt("count", -1)
    if (last == current) return
    val history = listOf("$current　${timestamp(System.currentTimeMillis() - SystemClock.elapsedRealtime())}") +
        prefs.getString("boots", "").orEmpty().lines().filter(String::isNotBlank)
    prefs.edit().putInt("count", current).putString("boots", history.take(6).joinToString("\n")).apply()
}

private fun Context.exits(): String {
    if (Build.VERSION.SDK_INT < 30) return "系統未開放"
    return try {
        getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(packageName, 0, 20)
            .filter { it.reason in setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE,
                ApplicationExitInfo.REASON_ANR, ApplicationExitInfo.REASON_LOW_MEMORY) }
            .take(4).joinToString("\n") {
                val reason = when (it.reason) {
                    ApplicationExitInfo.REASON_ANR -> "未回應"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "記憶體不足"
                    else -> "程式異常"
                }
                "${timestamp(it.timestamp)}　$reason"
            }.ifEmpty { "查無近期紀錄" }
    } catch (_: SecurityException) { "系統未開放" }
}

private fun Context.charge() = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
private fun Context.powered(): Boolean {
    val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    return (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1) != 0
}

internal fun MainActivity.healthScreen() {
    heading(HEALTH)
    val p = health
    val active = p.contains("start")
    val boot = bootCount
    val level = charge()
    val plugged = powered()
    val status = if (plugged) "已接電" else "電池供電"
    val sample = if (active) "起點　${p.getInt("battery", 0)}%" else p.getString("result", "尚未量測").orEmpty()
    val items = listOf<Pair<String, () -> Unit>>(
        "開機次數　$boot" to {
            showInfo("墨間觀察到的開機次數與推估時間\n" + p.getString("boots", "尚無紀錄") +
                "\n\n開機次數無法判定原因。請用電腦診斷工具查核心紀錄。")
        },
        "墨間異常紀錄" to {
            lifecycleScope.launch {
                val rows = withContext(Dispatchers.IO) { exits() }
                if (screen == HEALTH) showInfo("墨間程序異常\n$rows")
            }
        },
        "電量　$level%　$status" to { draw() },
        sample to { showInfo(p.getString("details", "請拔線後開始，保持相同使用條件，結束後再接電。中途充電會使結果失真。").orEmpty()) },
        (if (active) "結束量測" else "開始量測") to {
            val now = SystemClock.elapsedRealtime()
            val battery = charge()
            if (!active) {
                if (powered() || battery !in 0..100) toast("請拔掉充電線，確認電量後再開始")
                else {
                    p.edit().putLong("start", now).putInt("boot", bootCount).putInt("battery", battery)
                        .putString("details", "開始於 ${timestamp(System.currentTimeMillis())}，電量 $battery%").apply()
                    draw()
                }
            } else {
                val mins = (now - p.getLong("start", now)) / 60000
                val first = p.getInt("battery", 0)
                val valid = !powered() && bootCount >= 0 && bootCount == p.getInt("boot", -1) && battery in 0..first && mins > 0
                val result = if (valid) "$mins 分　降 ${first - battery}%" else "量測無效"
                val detail = if (valid) p.getString("details", "") + "\n結束於 ${timestamp(System.currentTimeMillis())}，電量 $battery%\n$result\n中途若有充電請重測。"
                    else "電量異常、接電、重開機或未滿一分鐘，請重測。"
                p.edit().remove("start").putString("result", result).putString("details", detail).apply()
                draw()
            }
        }
    )
    list(items, "", listDp / if (large) 59 else 50) { button(it.first, align = LEFT, onTap = it.second) }
}
