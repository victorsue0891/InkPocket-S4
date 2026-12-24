package tw.inkpocket.s4

import android.content.*
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.*
import android.view.*
import android.widget.*
import androidx.activity.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.*
import androidx.media3.common.*
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.util.*

const val HOME = "首頁"
const val BOOKS = "書架"
const val MORE = "更多"
const val WEATHER = "天氣"
const val FEEDS = "訂閱"
const val IMPORT = "匯入"
const val DETAILS = "書籍"
const val APPS = "應用程式"
const val STORY = "選讀"
const val ORIGINAL = "文字原文"
const val PLAYER = "播放"
const val RECOVER = "桌面復原"

fun interface PageKeys { fun direction(code: Int): Int }
val defaultKeys = PageKeys { code ->
    when (code) {
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_DOWN -> 1
        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_UP -> -1
        else -> 0
    }
}

internal fun newsKeyDirection(screen: String, keyCode: Int): Int {
    if (screen != NEWS && screen != STORY && screen != ORIGINAL) return 0
    return when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP -> -1
        KeyEvent.KEYCODE_VOLUME_DOWN -> 1
        else -> 0
    }
}

open class MainActivity : ComponentActivity() {
    val app get() = application as Pocket
    val vm by viewModels<HomeViewModel>()
    open val data get() = vm.data.value
    val db get() = app.shelf
    private val root by lazy { column() }
    private val views by lazy { LauncherViews(this, root) }
    internal val standby by lazy { Standby(this) }
    internal val power by lazy { ReadingPower(this) }
    val pagination = Pagination()
    internal var browser = TextBrowser(this)
    var launchable: List<Pair<String, ComponentName>>? = null
        private set
    private var loadingApps: Job? = null
    internal var openingBook: Job? = null

    private fun loadApps(refresh: Boolean = false) {
        if ((!refresh && launchable != null) || loadingApps?.isActive == true) return
        loadingApps = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { queryLaunchableApps() }
            if (launchable != result) {
                launchable = result
                if (screen == APPS) draw()
            }
        }
    }
    lateinit var body: LinearLayout
    var screen = HOME
    var page = 0
    var rows = 4
    var large = false
    var heightDp = 0
    var selected: Book? = null
    var article: Entry? = null
    var morning: List<Entry> = emptyList()
    var favorites = false
    var radioFavorites = false
    var fromSaved = false
    var episode: Episode? = null
    var showId: String? = null
    var localOnly = false
    var turn: ((Int) -> Unit)? = null
    var keys: PageKeys = defaultKeys
    var reader: ReaderGateway = AndroidReader(this)
    var controller: MediaController? = null
    private var release: (() -> Unit)? = null
    private var pending: ((MediaController) -> Unit)? = null
    private val playback = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYER_ERROR)) {
                standby.refresh()
                vm.playingId.value = player.currentMediaItem?.mediaId?.takeUnless { it.isStationId() }
                if (screen == HOME || screen == PLAYER || screen == RADIO) draw()
            }
        }
    }
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it == null) toast("已取消，可重新選取") else scan(it)
    }
    private val tree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it == null) toast("已取消，可重新授權") else scan(it, true)
    }
    private val history = ArrayDeque<Pair<String, Int>>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root.setBackgroundColor(PAPER)
        setContentView(root)
        root.pad(GUTTER)
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (b-t != ob-ot || r-l != or-ol) root.post { draw() }
        }
        onBackPressedDispatcher.addCallback(this) {
            if (openingBook?.isActive == true) {
                openingBook?.cancel()
                toast("已取消開書")
                return@addCallback
            }
            if (power.focused) {
                power.toggleFocus()
                return@addCallback
            }
            if (screen == ORIGINAL && browser.back()) return@addCallback
            if (screen == BOOKS && vm.query.value.author != null) {
                vm.query.value = vm.query.value.backToDirectory()
                return@addCallback
            }
            if (history.isNotEmpty()) {
                if (screen == STORY) morning = emptyList()
                val last = history.removeLast()
                screen = last.first
                page = last.second
                draw()
            } else if (screen != HOME) go(HOME)
            else if (!intent.hasCategory(Intent.CATEGORY_HOME)) finish()
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { vm.data.collect { draw() } }
                launch {
                    vm.audioPage.collect { result ->
                        if (screen == EPISODES && result != null && result.first == vm.audioQuery.value) {
                            page = result.first.page
                            draw()
                        }
                    }
                }
                launch { vm.selection.collect { if (screen == PLAYER && it != null) draw() } }
                launch { app.radioRetry.collect { if (screen == HOME || screen == RADIO) draw() } }
                launch { app.message.collect { toast(it) } }
                launch { standby.showing.collectLatest { visible ->
                    if (visible) return@collectLatest
                    while (isActive) {
                        delay(60000L - System.currentTimeMillis() % 60000L)
                        if (!power.focused) draw()
                    }
                } }
            }
        }
        incoming(intent)
    }

    private fun incoming(value: Intent) {
        if (value.action == Intent.ACTION_SEND) {
            val uri = androidx.core.content.IntentCompat.getParcelableExtra(value, Intent.EXTRA_STREAM, Uri::class.java) ?: return
            if (uri.scheme == "content") confirm("將分享的 EPUB 或 TXT 複製到墨間書架？") {
                scan(uri, shared = true)
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        standby.stop()
        go(HOME)
        // A repeated HOME intent can arrive without any window focus transition.
        standby.interact()
        incoming(intent)
    }
    override fun onResume() {
        super.onResume()
        app.reading.finish()
        views.resume()
        standby.interact()
        if (screen == MORE || screen == APPS) loadApps(refresh = true)
        else launchable = null
        draw()
        app.scope.launch { app.sync.refresh() }
    }
    override fun onStart() {
        super.onStart()
        if (app.playerRunning) connectPlayer()
        else vm.playingId.value = null
    }

    fun connectPlayer(ready: ((MediaController) -> Unit)? = null) {
        controller?.let { ready?.invoke(it); return }
        if (ready != null) pending = ready
        if (release != null) return
        val future = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlayerService::class.java))).buildAsync()
        val close = { MediaController.releaseFuture(future) }
        release = close
        future.addListener({
            if (release !== close || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@addListener
            val action = pending
            pending = null
            val player = runCatching { future.get() }.getOrNull()
            if (player == null) {
                release = null
                close()
                if (action != null) toast("播放器連線失敗，請重試")
            } else {
                controller = player
                player.addListener(playback)
                vm.playingId.value = player.currentMediaItem?.mediaId?.takeUnless { it.isStationId() }
                action?.invoke(player)
                standby.refresh()
                if (screen == PLAYER || screen == HOME || screen == RADIO) draw()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        standby.interact()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        standby.interact()
    }

    override fun onStop() {
        openingBook?.cancel()
        standby.stop()
        vm.showList.value = false
        power.stop()
        message?.dismiss()
        pending = null
        controller?.removeListener(playback)
        controller = null
        val close = release
        release = null
        close?.invoke()
        super.onStop()
    }

    override fun onDestroy() {
        browser.clear()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) standby.trim()
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) views.trim(level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
    }

    // Keep each press with its original screen through repeats and release.
    private val newsKeysDown = mutableSetOf<Int>()

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.repeatCount == 0) {
                newsKeysDown.remove(keyCode)
                val direction = newsKeyDirection(screen, keyCode)
                if (direction != 0) {
                    newsKeysDown.add(keyCode)
                    turn?.invoke(direction)
                }
            }
            return keyCode in newsKeysDown || super.onKeyDown(keyCode, event)
        }
        val direction = keys.direction(keyCode)
        if (direction == 0 || turn == null) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) turn?.invoke(direction)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (newsKeysDown.remove(keyCode)) return true
        if (keys.direction(keyCode) != 0 && turn != null) return true
        return super.onKeyUp(keyCode, event)
    }

    private var message: PopupWindow? = null
    fun toast(msg: String) {
        if (isFinishing || isDestroyed || !root.isAttachedToWindow) return
        message?.dismiss()
        val text = label(msg, 14, true, 7, CENTER).apply {
            setBackgroundColor(INK)
            setTextColor(PAPER)
            pad(10, 8)
        }
        val notice = PopupWindow(text, root.width - dp(GUTTER * 2), -2, false)
        message = notice
        notice.isTouchable = false
        notice.showAtLocation(root, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dp(barDp + 6))
        root.postDelayed({ notice.dismiss() }, 4000)
    }
    fun external(intent: Intent, fallback: () -> Unit = { toast("系統沒有可用的應用程式") }) {
        try { startActivity(intent) } catch (_: Exception) { fallback() }
    }
    fun go(to: String) {
        openingBook?.cancel()
        if (screen == ORIGINAL && to != ORIGINAL) browser.clear()
        if (to in mainTabs) {
            history.clear()
            morning = emptyList()
        } else if (screen != to) history.addLast(screen to page)
        power.leaveFocus()
        screen = to
        if (to == MORE || to == APPS) loadApps()
        page = 0
        draw()
    }
    fun draw() {
        if (root.height == 0 || isFinishing || isDestroyed) return
        vm.showList.value = screen == AUDIO && !standby.visible && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (standby.visible) { standby.refresh(); return }
        power.applyProfile(root)
        heightDp = (root.height / resources.displayMetrics.density).toInt()
        large = wideType
        rows = when (screen) {
            // Headlines use two lines at normal scale and one at large scale.
            NEWS -> (listDp - barDp) / if (large) 84 else 96
            AUDIO -> ((listDp - 2 * barDp) / if (large) 103 else 83)
            EPISODES -> (listDp / if (large) 168 else 121)
            else -> ((listDp - barDp) / if (large) 108 else 88)
        }.coerceIn(1, 8)
        if (screen != EPISODES && screen != PLAYER) vm.audioQuery.value = null
        if (screen != PLAYER) vm.selectedId.value = null
        standby.refresh()
        views.render { buildScreen() }
    }

    private fun buildScreen() {
        when (screen) {
            HOME -> home()
            BOOKS -> shelf()
            IMPORT -> imports()
            DETAILS -> details()
            APPS -> apps()
            RECOVER -> recovery()
            CATALOG -> catalogScreen()
            FILTERS -> filters()
            QUOTAS -> quotas()
            STORY -> story()
            ORIGINAL -> browser.render()
            AUDIO -> podcasts()
            RADIO -> radioScreen()
            EPISODES -> episodeList()
            PLAYER -> player()
            FEEDS -> feeds()
            WEATHER -> forecast()
            MORE -> more()
            POWER -> powerScreen()
            READING -> readingScreen()
            HEALTH -> healthScreen()
        }
    }

    fun heading(name: String, action: String = "返回", onTap: () -> Unit = { onBackPressedDispatcher.onBackPressed() }) {
        body.add(row().apply {
            fill(label(name, 20, true).apply { foreground = CircuitInk.trace(this) })
            add(button(action, sp = 15, onTap = onTap), if (large) 90 else 76)
        }, headingDp)
    }
    fun controls(vararg actions: Pair<String, () -> Unit>) {
        val r = row()
        val buttons = actions.map { (title, tap) -> button(title, sp = if (large) 14 else 16, onTap = tap) }
        val widths = buttons.map { (it.paint.measureText(it.text.toString()) + dp(7)).coerceAtLeast(dp(48).toFloat()) }
        val room = resources.displayMetrics.widthPixels - dp(GUTTER) * 2
        val spare = ((room - widths.sum()) / buttons.size).coerceAtLeast(0f)
        buttons.forEachIndexed { i, b -> r.add(b, 0, widths[i] + spare) }
        body.add(r, if (large) 56 else barDp)
    }
    fun pager(next: Boolean, prev: Boolean = page > 0, change: (Int) -> Unit = { page += it; draw() }) {
        val controls = PageControls(this)
        controls.update(page, prev, next)
        turn = { if (it < 0 && prev || it > 0 && next) { change(it); power.turned() } }
    }
    fun <T> list(items: List<T>, empty: String, count: Int = rows, render: (T) -> View) {
        val size = count.coerceAtLeast(1)
        page = page.coerceIn(0, (items.size - 1).coerceAtLeast(0) / size)
        val slot = column()
        val visible = items.subList(minOf(page * size, items.size), minOf((page + 1) * size, items.size))
        if (items.isEmpty()) slot.fill(label(empty, 16, lines = 5, align = CENTER))
        visible.forEach { slot.rule(); slot.fill(render(it)) }
        if (visible.isNotEmpty() && visible.size < size) slot.add(View(this), 0, (size - visible.size).toFloat())
        body.fill(slot)
        if (items.size > size) pager((page + 1) * size < items.size)
    }
    fun item(name: String, subtitle: String, titleLines: Int = 1, onTap: () -> Unit) = column().apply {
        gravity = Gravity.CENTER_VERTICAL
        add(label(name, 16, true, titleLines))
        add(label(subtitle, 13).apply { setTextColor(MID) })
        action(name, onTap = onTap)
    }

    private fun home() {
        val focus = data.focusHome
        val playing = controller?.isPlaying == true
        val book = data.latest
        val title = book?.displayTitle ?: "墨間"
        val cta = when {
            book == null -> "匯入書籍"
            book.lastOpenedAt > 0 -> "繼續閱讀"
            else -> "開啟閱讀"
        }
        if (!focus) {
            body.add(button(summary(), sp = 15, align = LEFT) { go(WEATHER) }.apply {
                foreground = CircuitInk.trace(this)
            }, barDp)
            body.rule()
        }
        val hero = if (focus) column() else row()
        val cover = Cover(this, title, book == null && data.settings[hideCat] != true)
        book?.coverKey?.let { lifecycleScope.launch { cover.image = app.books.cover(it) } }
        if (focus) hero.fill(cover) else hero.add(cover, if (large) 80 else 94)
        val copy = column().apply {
            gravity = CENTER
            val align = if (focus) CENTER else LEFT
            if (!focus) setPadding(dp(8), 0, 0, 0)
            val titleView = label(title, if (focus) 26 else if (large) 19 else 21, true,
                if (!focus && (large || contentDp < 460)) 1 else 2, align)
            add(titleView)
            val room = resources.displayMetrics.widthPixels - dp(GUTTER * 2 + 102)
            if (focus || (!large && titleView.paint.measureText(title) <= room - dp(2))) {
                add(label(book?.let { listOf(it.displayAuthor, it.type).filter(String::isNotBlank).joinToString(" · ") }
                    ?: "EPUB / TXT", 14, align = align))
            }
            add(View(this@MainActivity), 6)
            add(label("$cta →", 16, true, 1, CENTER).apply {
                background = CircuitInk.selected(this, primary = true)
                setTextColor(PAPER)
            }, barDp)
        }
        if (focus) hero.add(copy) else hero.fill(copy)
        body.fill(hero.action(cta) { if (book == null) go(IMPORT) else open(book) })
        if (!focus) {
            body.rule(true)
            val entry = data.news.firstOrNull { it.readAt == 0L }
            body.add(button("今日選讀　全部 →", sp = 14, align = LEFT) { go(NEWS) }.apply {
                foreground = CircuitInk.trace(this)
            }, if (large) 54 else 48)
            if (entry != null) {
                body.add(button(entry.title, align = LEFT) { showStory(entry) }.apply {
                    maxLines = if (large) 1 else 2
                }, if (large) 60 else 98)
            }
        }
        val station = currentRadio
        if (!focus || playing || station != null) {
            body.rule(true)
            val ep = data.resume
            if (station != null) body.add(row().apply {
                fill(item(station.name, "$RADIO · $radioStatus") { go(RADIO) })
                add(button("停止", true, 15) { stopStation() }, if (large) 90 else 76)
            }, if (large) 110 else 92)
            else if (ep == null) body.add(button("收聽節目 →", align = LEFT) { go(AUDIO) }, barDp)
            else body.add(row().apply {
                val name = data.feeds.find { it.id == ep.feedId }?.title.orEmpty()
                val detail = if (ep.positionMs > 0 || playing) progress(ep) else name
                fill(item(ep.title, detail) { showPlayer(ep) })
                add(button(if (playing) "暫停" else "播放", true, 15) { play(ep) }, if (large) 90 else 76)
            }, if (large) 110 else 92)
        }
    }

    fun scan(uri: Uri? = null, tree: Boolean = false, rebuild: Boolean = false, shared: Boolean = false) {
        vm.query.value = ShelfQuery(rows = rows)
        app.books.scan(uri, tree, rebuild, shared)
        go(BOOKS)
    }
    private fun imports() {
        heading("匯入書籍")
        body.add(button("選擇資料夾", true) {
            try { tree.launch(null) } catch (_: Exception) { toast("無資料夾選擇器，請使用下方目錄") }
        }, barDp)
        body.add(button("選擇單檔") {
            try { picker.launch(arrayOf(EPUB, "text/plain")) } catch (_: Exception) { toast("無選擇器，可分享檔案或使用下方目錄") }
        }, barDp)
        body.rule()
        textPages("選擇資料夾會一併匯入子資料夾的 EPUB 和 TXT。新增書籍後可按「掃描」。\n\nUSB 匯入目錄\n" +
            app.books.inbox.path, 3 * barDp + 2, 15)
        controls("掃描" to { source(false) }, "重建索引" to { source(true) }, "授權" to { grants() })
    }

    private fun sourceName(uri: Uri): String {
        val label = uri.lastPathSegment?.removePrefix("primary:") ?: uri.toString()
        return if (android.provider.DocumentsContract.isTreeUri(uri)) "資料夾　$label" else "單檔　$label"
    }

    private fun grants() {
        val granted = contentResolver.persistedUriPermissions.filter { it.isReadPermission }
        if (granted.isEmpty()) return toast("尚無已授權的資料夾或檔案")
        choose("管理讀取授權", granted.map { sourceName(it.uri) }) { index ->
            val uri = granted[index].uri
            confirm("取消下次讀取的授權？\n${sourceName(uri)}\n保留書架資料與原檔，可重新選取。") {
                try {
                    contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    standby.trim()
                    toast("已取消保存的讀取授權")
                } catch (_: SecurityException) { toast("授權已失效") }
            }
        }
    }

    private fun source(force: Boolean) {
        val granted = contentResolver.persistedUriPermissions.filter { it.isReadPermission }
        if (granted.isEmpty()) return scan(rebuild = force)
        val names = granted.map { sourceName(it.uri) }
        choose("選擇來源", listOf("墨間 USB 匯入目錄") + names) { index ->
            val uri = granted.getOrNull(index - 1)?.uri
            scan(uri, uri != null && android.provider.DocumentsContract.isTreeUri(uri), force)
        }
    }
}
