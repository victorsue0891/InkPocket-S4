package tw.inkpocket.s4

import tw.inkpocket.search.searchDialog
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.*
import android.widget.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.io.File

fun MainActivity.shelf() {
    // Always bind the results and their query together, including during page changes.
    val q = data.shelfQuery
    val style: (View, Window?) -> Unit = { view, panel ->
        view.night(data.settings.night)
        panel?.screenLevel(power.activeLight())
    }
    val authorRows = ((listDp - 2 * barDp) / if (large) 62 else 50).coerceIn(1, 10)
    val count = if (q.directory) authorRows else rows
    if (q == vm.query.value && q.rows != count) {
        vm.query.value = q.copy(rows = count, start = q.start / count * count)
    }
    fun directory() {
        vm.query.value = if (q.author != null) q.backToDirectory().copy(rows = authorRows)
            else ShelfQuery(rows = authorRows)
    }
    when {
        data.scanning -> heading("正在匯入", "取消") { app.books.cancel() }
        q.author != null -> heading(q.author, "返回") { directory() }
        else -> heading(q.q.ifBlank { "我的書架" }, "匯入") { go(IMPORT) }
    }
    val tabs = row()
    listOf("作者", "釘選", "最近", "搜尋").forEachIndexed { index, name ->
        val chosen = if (index == 3) q.q.isNotBlank() else q.mode == index && q.q.isBlank()
        tabs.fill(button(name, chosen, 15) {
            when (index) {
                0 -> directory()
                3 -> searchDialog("搜尋書名或作者", "留空清除", q.q, style) { term ->
                    vm.query.value = ShelfQuery(q = term, mode = q.mode, rows = rows)
                }
                else -> vm.query.value = ShelfQuery(mode = index, rows = rows)
            }
        })
    }
    body.add(tabs, barDp)
    if (q.directory) {
        fun find() = searchDialog("找作者", "輸入部分作者名", q.filter, style) { term ->
            vm.query.value = q.copy(filter = term, start = 0, rows = authorRows)
        }
        body.rule()
        body.add(row().apply {
            if (q.filter.isBlank()) {
                fill(button("找作者", sp = 15, align = LEFT) { find() })
                add(label("作品數 ↓", 13, align = CENTER), if (large) 136 else 112)
            } else {
                fill(button(q.filter, sp = 15, align = LEFT) { find() })
                add(button("清除", sp = 14) { directory() }, if (large) 90 else 76)
            }
        }, barDp)
    }
    val slot = column()
    body.fill(slot)
    val books = if (q.mode == 2) data.books.drop(q.start) else data.books
    val total = if (q.directory) data.authors.size else books.size
    if (total == 0) {
        val empty = when {
            q.start > 0 -> "回第一頁"
            q.filter.isNotEmpty() && q.directory -> "找不到作者，清除篩選"
            q.q.isNotEmpty() -> "找不到書籍，清除搜尋"
            q.author != null -> "回作者清單"
            q.mode != 0 -> "尚無書籍，回作者清單"
            else -> "無書籍，匯入"
        }
        slot.fill(button(empty, sp = 14) {
            when {
                q.start > 0 -> vm.query.value = q.copy(start = 0)
                q.q.isNotEmpty() -> vm.query.value = q.copy(q = "", start = 0)
                q.directory && q.filter.isEmpty() -> go(IMPORT)
                else -> directory()
            }
        }.apply { maxLines = 3 })
    }
    if (q.directory) data.authors.take(count).forEach { group ->
        slot.rule()
        slot.fill(row().apply {
            fill(label(group.name, 15, true))
            add(label("${group.total} 本  ›", 13, align = Gravity.END or Gravity.CENTER_VERTICAL))
        }.action("${group.name}，${group.total} 本") { vm.query.value = q.select(group.name, rows) })
    }
    books.take(count).forEach { b ->
        slot.rule()
        val title = b.displayTitle
        val subtitle = if (q.author != null) b.category else b.displayAuthor
        val r = row()
        val cover = Cover(this, title, false)
        b.coverKey?.let { lifecycleScope.launch { cover.image = app.books.cover(it) } }
        r.add(cover.action("開書") { open(b) }, 48)
        r.fill(item(title, listOf(b.type, subtitle).filter { it.isNotBlank() }.joinToString(" · ")) {
            selected = b
            go(DETAILS)
        }.apply { pad(7) })
        r.add(button(if (b.pinned) "已釘" else "釘選", b.pinned, 14) {
            lifecycleScope.launch { db.pin(b.sourceId, b.documentId) }
        }, if (large) 82 else 66)
        slot.fill(r)
    }
    if (total in 1 until count) slot.add(View(this), 0, (count - total).toFloat())
    page = q.start / count
    pager(total > count, q.start > 0) { vm.query.value = q.copy(start = q.start + it * count, rows = count) }
}

fun MainActivity.open(b: Book, change: Boolean = false) {
    if (openingBook?.isActive == true) return
    openingBook = lifecycleScope.launch {
        val readable = withContext(Dispatchers.IO) { runCatching { app.books.readable(b) }.getOrNull() }
        if (readable == null) {
            confirm("檔案已移動、空白或授權失效。重新匯入？") { go(IMPORT) }
            return@launch
        }
        val choices = reader.choices(readable)
        val key = readerKey(b.mime)
        fun launch(component: ComponentName, book: Book) {
            try {
                reader.open(book, component)
                app.reading.start()
                vm.change { it[key] = component.flattenToString() }
                app.scope.launch { db.opened(b.sourceId, b.documentId, System.currentTimeMillis()) }
            } catch (_: Exception) {
                if (book != readable) confirm("無法開啟字型快取。改開原書？") { launch(component, readable) }
                else toast("無法啟動，請從書籍詳細頁更換閱讀器")
            }
        }
        fun prepare(component: ComponentName) {
            if (b.mime != EPUB || data.settings[readerFontKey] != true) {
                launch(component, readable)
                return
            }
            openingBook = lifecycleScope.launch {
                val notice = launch { delay(600); toast("正在準備 EPUB 字型…") }
                val prepared = try {
                    withContext(Dispatchers.IO) { app.books.readerFont(b) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    confirm("無法套用閱讀器字型。請確認書夾授權、檔案格式及空間。改開原書？") {
                        launch(component, readable)
                    }
                    return@launch
                } finally {
                    notice.cancel()
                }
                if (data.settings[readerFontKey] == true && !standby.visible) launch(component, prepared)
            }
        }
        val current = choices.find { it.second.flattenToString() == data.settings[key] }
        when {
            choices.isEmpty() -> confirm("沒有支援 ${b.type} 的閱讀器。開啟系統設定？") {
                external(Intent(Settings.ACTION_SETTINGS))
            }
            current != null && !change -> prepare(current.second)
            else -> choose("選擇 ${b.type} 閱讀器", choices.map { it.first }) { prepare(choices[it].second) }
        }
    }
}

fun MainActivity.details() {
    val b = selected ?: return
    heading(b.type)
    val info = buildString {
        append(b.displayTitle)
        append("\n\n").append(b.displayAuthor)
        if (b.lastOpenedAt > 0) append("\n上次開啟　").append(timestamp(b.lastOpenedAt))
        if (b.sourceId == SHARED_BOOKS) {
            append("\n\nBooks/book")
            b.documentId.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let { append('/').append(it) }
        }
    }
    textPages(info, 2 * barDp)
    body.add(button("開啟閱讀", true) { open(b) }, barDp)
    controls("閱讀器" to { open(b, true) }, "移除" to {
        confirm("只移除索引，保留原檔？") {
            lifecycleScope.launch {
                db.forget(b)
                go(BOOKS)
            }
        }
    })
}

fun MainActivity.more() {
    val items = listOf<Pair<String, () -> Unit>>(
        POWER to { go(POWER) },
        "首頁模式　${if (data.focusHome) "專注" else "日常"}" to {
            if (data.settings.mode == MODE_READ) go(POWER) else {
                vm.change { it[focusKey] = it[focusKey] != true }
                go(HOME)
            }
        },
        "待機畫面" to { standby.settings() },
        "訂閱與同步" to { go(FEEDS) },
        READING to { go(READING) },
        "天氣　${data.city}" to { go(WEATHER) },
        "口袋模式　${if (data.pocket) "開" else "關"}" to {
            if (data.settings.mode == MODE_READ) go(POWER) else vm.change { it[pocketKey] = !data.pocket }
        },
        APPS to { go(APPS) },
        "系統設定" to { external(Intent(Settings.ACTION_SETTINGS)) },
        RECOVER to { go(RECOVER) },
        "晨間精選" to { beginMorning() },
        NEWS to { go(NEWS) },
        AUDIO to { go(AUDIO) },
        "貓咪圖案　${if (data.settings[hideCat] == true) "關" else "開"}" to {
            vm.change { it[hideCat] = it[hideCat] != true }
        }
    )
    heading(MORE, "同步") { sync() }
    list(items, "", (listDp / if (large) 59 else 50).coerceAtLeast(1)) {
        button(it.first, align = LEFT, onTap = it.second)
    }
}

fun MainActivity.queryLaunchableApps() =
    packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .filter { it.activityInfo.packageName != packageName }
        .mapNotNull { info ->
            runCatching {
                info.loadLabel(packageManager).toString() to ComponentName(info.activityInfo.packageName, info.activityInfo.name)
            }.getOrNull()
        }
        .sortedBy { it.first }

fun MainActivity.apps() {
    heading(APPS)
    val apps = launchable ?: return
    list(apps, "沒有可啟動的應用程式", rows + 1) {
        button(it.first, align = LEFT) { external(Intent.makeMainActivity(it.second)) }
    }
}

fun MainActivity.recovery() {
    heading(RECOVER)
    textPages("墨間可作一般 App 使用。\n\n恢復原廠時，請在主畫面設定選回原廠桌面，再按 HOME 確認。\n\n若看不到原廠選項，請勿切換。", 2 * barDp, 16)
    val alias = ComponentName(packageName, "$packageName.Home")
    val enabled = packageManager.getComponentEnabledSetting(alias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    body.add(button(if (enabled) "移出桌面候選" else "加入桌面候選") {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val current = packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
        if (enabled && current?.activityInfo?.packageName == packageName) {
            toast("請先到主畫面設定選回原廠桌面")
        } else confirm(if (enabled) "從主畫面候選清單移除墨間？" else
            "請先確認主畫面設定可用、原廠桌面仍在清單內。只將墨間加入候選，預設桌面由你在系統設定選擇。") {
            packageManager.setComponentEnabledSetting(alias,
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP)
            draw()
        }
    }, barDp)
    body.add(button("主畫面設定") {
        external(Intent(Settings.ACTION_HOME_SETTINGS)) { external(Intent(Settings.ACTION_SETTINGS)) }
    }, barDp)
}
