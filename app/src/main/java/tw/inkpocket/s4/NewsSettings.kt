package tw.inkpocket.s4

import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import java.util.UUID

const val CATALOG = "推薦來源"
const val FILTERS = "新聞設定"
const val QUOTAS = "晨報配額"

fun MainActivity.catalogScreen() {
    heading(CATALOG)
    body.add(label("取消仍保留收藏", 14), if (large) 50 else 42)
    controls("晨報配額" to { go(QUOTAS) }, "立即更新" to { sync() })
    val size = ((listDp - barDp - 50) / if (large) 108 else 86).coerceIn(1, 5)
    list(catalog, "", size) { source ->
        val current = data.feeds.find { it.url == source.url }
        val checked = current?.enabled == true
        val name = (if (checked) "☑ " else "☐ ") + source.name
        val info = source.topic + if (checked) "  ${current!!.quota}則/日" else ""
        item(name, info) {
            lifecycleScope.launch {
                if (current == null) db.add(Feed(UUID.randomUUID().toString(), NEWS, source.name, source.url))
                else if (current.kind == NEWS) db.toggle(current.id)
                else return@launch toast("網址已用於 Podcast，請先檢查訂閱")
                if (!checked && !data.pocket) app.sync.subscriptionsChanged()
            }
        }
    }
}

fun MainActivity.quotas() {
    heading(QUOTAS)
    body.add(label("每天最多 10 則\n0 則只在清單顯示", 14, lines = 2).apply { pad(0, 3) })
    val active = data.feeds.filter { it.kind == NEWS && it.enabled }.sortedBy { feed ->
        catalog.indexOfFirst { it.url == feed.url }.takeIf { it >= 0 } ?: catalog.size
    }
    list(active, "請先啟用新聞來源", ((listDp - 100) / if (large) 116 else 84).coerceIn(1, 5)) { feed ->
        row().apply {
            fill(label(feed.label(), 16, true, 2))
            add(button("−") {
                lifecycleScope.launch { db.adjustQuota(feed.id, -1) }
            }, 48)
            add(label(feed.quota.toString(), 18, true, align = CENTER), if (large) 60 else 50)
            add(button("＋") {
                lifecycleScope.launch { db.adjustQuota(feed.id, 1) }
            }, 48)
        }
    }
}

fun MainActivity.filters() {
    heading(FILTERS)
    val prefs = data.settings
    fun edit(key: Preferences.Key<String>, title: String, hint: String) {
        body.rule()
        body.add(item(title, prefs[key].orEmpty().ifBlank { hint }) {
            ask("$title（逗號分隔）", hint, prefs[key].orEmpty()) { value ->
                val items = words(value)
                if (items.size > 16 || items.any { it.length > 48 }) toast("最多 16 個詞，每個限 48 字")
                else vm.change { it[key] = items.joinToString("、") }
            }
        }, if (large) 109 else 88)
    }
    edit(includeKey, "包含關鍵字", "例如 AI、OpenAI、半導體")
    edit(excludeKey, "排除關鍵字", "例如 股價、娛樂")
    val merge = prefs[showRepeatsKey] != true
    body.rule()
    body.add(button("合併相似　${if (merge) "開" else "關"}", align = LEFT) {
        vm.change { it[showRepeatsKey] = merge }
    }, barDp)
    controls("推薦來源" to { go(CATALOG) }, "晨報配額" to { go(QUOTAS) })
    val summary = "已合併 ${data.merged} 則"
    if (!large) body.fill(label(summary, 14))
    controls("清除" to { vm.change { it.remove(includeKey); it.remove(excludeKey) } },
        "說明" to { showInfo("$summary。新聞同步時自動簡轉繁。搜尋標題和已存文字，排除優先。短英文詞完整比對，收藏不篩選。") },
        "看新聞" to { favorites = false; go(NEWS) })
}
