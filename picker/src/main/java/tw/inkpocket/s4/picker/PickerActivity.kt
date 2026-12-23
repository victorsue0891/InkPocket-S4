package tw.inkpocket.s4.picker

import tw.inkpocket.search.searchDialog
import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class PickerActivity : Activity() {
    private val paths by lazy { BookPaths(Environment.getExternalStorageDirectory()) }
    private val folder get() = intent.action == Intent.ACTION_OPEN_DOCUMENT_TREE
    private val worker = Executors.newSingleThreadExecutor()
    private var revision = 0
    private var current = PRIMARY
    private var page = 0
    private var pages = 1
    private var entries = emptyList<File>()
    private var filtered = emptyList<File>()
    private var search = ""
    private var loading = false
    private var failure = false
    private val large get() = resources.configuration.fontScale > 1.12f
    private val bar get() = if (large) 64 else 56
    private val screenHeight get() = (resources.displayMetrics.heightPixels / resources.displayMetrics.density).toInt()
    private val rows get() = ((screenHeight - 4 * bar - 16) / (bar + 2)).coerceIn(1, 9)
    private val ink = Color.rgb(17, 17, 17)
    private fun dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
    private fun canRead() = checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setResult(RESULT_CANCELED)
        if (!folder && intent.action != Intent.ACTION_OPEN_DOCUMENT) { finish(); return }
        val initial = intent.getParcelableExtra<Uri>(DocumentsContract.EXTRA_INITIAL_URI)
        val start = if (initial?.authority == AUTHORITY && DocumentsContract.isTreeUri(initial))
            runCatching { DocumentsContract.getTreeDocumentId(initial) }.getOrNull() else null
        current = state?.getString("folder") ?: start ?: PRIMARY
        page = state?.getInt("page") ?: 0
        if (canRead()) load(current, page) else permissionPage()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("folder", current)
        out.putInt("page", page)
    }

    private fun permissionPage() {
        val root = column()
        root.add(label("讀取書籍", 29), bar)
        root.fill(label("請允許讀取共享儲存空間，以列出資料夾及 EPUB、TXT。\n\n只會將選取的內容以唯讀方式提供給接收 App。", 22, 12))
        root.add(button("允許讀取", true) {
            requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), 1)
        }, bar)
        root.add(button("取消") { finish() }, bar)
        setContentView(root)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (canRead()) load(current, page)
        else {
            AlertDialog.Builder(this).setMessage("沒有讀取權限。可在系統設定中允許墨間檔案選擇器讀取檔案。")
                .setPositiveButton("關閉") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
        }
    }

    private fun accepts(file: File): Boolean {
        val types = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList() ?: listOf(intent.type ?: "*/*")
        val mime = file.bookMime() ?: return false
        return types.any { it == "*/*" || it == mime || it == mime.substringBefore('/') + "/*" }
    }

    private fun load(id: String, start: Int = 0) {
        val serial = ++revision
        loading = true
        current = id
        page = start
        failure = false
        search = ""
        entries = emptyList()
        filtered = entries
        showPage()
        worker.execute {
            val result = runCatching {
                val dir = paths.resolve(id)
                check(dir.isDirectory)
                val byName = compareBy<File, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
                val (folders, files) = paths.children(dir, !folder).partition { it.isDirectory }
                val dirs = folders.sortedWith(compareBy<File> { if (dir == paths.root && it.name == "Books") 0 else 1 }
                    .then(byName))
                dirs + files.filter { accepts(it) }.sortedWith(byName)
            }
            runOnUiThread {
                if (serial == revision && !isDestroyed && !isFinishing) {
                    failure = result.isFailure
                    entries = result.getOrNull().orEmpty()
                    filtered = entries
                    loading = false
                    page = start
                    showPage()
                }
            }
        }
    }

    private fun parent() {
        if (current == PRIMARY) finish()
        else load(PRIMARY + current.removePrefix(PRIMARY).substringBeforeLast('/', ""))
    }

    override fun onBackPressed() = parent()
    override fun onDestroy() {
        revision++
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun select(id: String) {
        if (callingPackage == null || !canRead()) { finish(); return }
        val path = id.removePrefix(PRIMARY)
        if (!selectable(path)) return
        val recipient = callingPackage.orEmpty()
        val description = if (folder) "允許下列 App 讀取此資料夾及子資料夾的 EPUB、TXT？" else "允許下列 App 讀取此檔案？"
        val content = label("$description\n\n$recipient\n\n/$path", 21, Int.MAX_VALUE).apply {
            setTextIsSelectable(false)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        AlertDialog.Builder(this).setView(android.widget.ScrollView(this).apply { addView(content) })
            .setNegativeButton("取消", null).setPositiveButton("允許") { _, _ ->
                val valid = runCatching { paths.resolve(id).isDirectory == folder }.getOrDefault(false)
                if (!valid) { load(current); return@setPositiveButton }
                val uri = if (folder) DocumentsContract.buildTreeDocumentUri(AUTHORITY, id)
                    else DocumentsContract.buildDocumentUri(AUTHORITY, id)
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                setResult(RESULT_OK, Intent().setData(uri).addFlags(
                    if (folder) flags or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION else flags))
                finish()
            }.show().apply {
                getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
                for (key in listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE)) {
                    getButton(key).textSize = 22f
                    getButton(key).minHeight = dp(52)
                }
            }
    }

    private fun find() {
        searchDialog("搜尋目前資料夾", "輸入檔名或資料夾名稱", search) { term ->
            search = term
            filtered = entries.filter { it.name.contains(search, true) }
            page = 0
            showPage()
        }
    }

    private fun showPage() {
        val root = column()
        root.add(row().apply {
            fill(label(if (folder) "選擇資料夾" else "選擇單檔", if (large) 25 else 28))
            if (entries.size > rows) add(button(if (search.isBlank()) "搜尋" else "清除", search.isNotBlank()) {
                if (search.isBlank()) find() else {
                    search = ""
                    filtered = entries
                    page = 0
                    showPage()
                }
            }, 74)
            add(button("取消") { finish() }, if (large) 80 else 78)
        }, bar)
        root.rule()
        root.add(row().apply {
            val name = if (current == PRIMARY) "內部儲存空間" else "/" + current.removePrefix(PRIMARY)
            fill(label(name, 21, 2).apply { ellipsize = TextUtils.TruncateAt.START; maxLines = 1 })
            if (current != PRIMARY) add(button("上層") { parent() }, if (large) 88 else 78)
        }, bar)
        val list = column(false)
        pages = ((filtered.size + rows - 1) / rows).coerceAtLeast(1)
        page = page.coerceIn(0, pages - 1)
        val visible = filtered.subList(page * rows, minOf(filtered.size, (page + 1) * rows))
        if (filtered.isEmpty()) list.fill(label(when {
            search.isNotBlank() -> "找不到「$search」\n點清除回到清單"
            loading -> "讀取中…"
            failure -> "無法讀取，請返回上層或重新授權。"
            folder -> "沒有子資料夾\n可選取目前資料夾"
            else -> "沒有可選取的 EPUB 或 TXT"
        }, 22, 4).apply { gravity = Gravity.CENTER })
        for (file in visible) {
            val directory = file.isDirectory
            list.rule()
            list.fill(button(if (directory) "›  ${file.name}" else file.name, left = true) {
                if (directory) load(paths.id(file)) else select(paths.id(file))
            })
        }
        if (visible.isNotEmpty() && visible.size < rows) list.fill(View(this), (rows - visible.size).toFloat())
        root.fill(list)
        if (pages > 1) {
            root.rule()
            root.add(row().apply {
                fill(button("上頁", enabled = page > 0) { change(-1) })
                fill(label("${page+1}/$pages", 19).apply { gravity = Gravity.CENTER })
                fill(button("下頁", enabled = page + 1 < pages) { change(1) })
            }, bar)
        }
        if (folder) {
            val valid = !loading && !failure && selectable(current.removePrefix(PRIMARY))
            root.rule()
            root.add(button(if (valid) "使用此資料夾" else if (loading) "讀取中…" else "請選擇子資料夾",
                valid, valid) { select(current) }, bar)
        }
        setContentView(root)
    }

    private fun change(delta: Int) {
        if (page + delta in 0 until pages) { page += delta; showPage() }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val delta = when (keyCode) {
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> 1
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> -1
            else -> return super.onKeyDown(keyCode, event)
        }
        if (event.repeatCount == 0) change(delta)
        return true
    }

    private fun column(padded: Boolean = true) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        if (padded) setPadding(dp(8), 0, dp(8), 0)
    }
    private fun row() = LinearLayout(this)
    private fun LinearLayout.add(v: View, size: Int) {
        if (orientation == LinearLayout.VERTICAL) addView(v, -1, dp(size)) else addView(v, dp(size), -1)
    }
    private fun LinearLayout.fill(v: View, weight: Float = 1f) {
        val vertical = orientation == LinearLayout.VERTICAL
        addView(v, LinearLayout.LayoutParams(if (vertical) -1 else 0, if (vertical) 0 else -1, weight))
    }
    private fun LinearLayout.rule() = addView(View(context).apply { setBackgroundColor(ink) }, -1, 1)
    private fun label(value: String, sp: Int, lines: Int = 1) = TextView(this).apply {
        text = value
        textSize = sp.toFloat()
        setTextColor(ink)
        maxLines = lines
        includeFontPadding = false
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        ellipsize = TextUtils.TruncateAt.END
    }
    private fun button(value: String, inverted: Boolean = false, enabled: Boolean = true, left: Boolean = false,
                       onTap: () -> Unit) = label(value, if (large) 22 else 25).apply {
        setTypeface(typeface, Typeface.BOLD)
        if (!left) gravity = Gravity.CENTER
        setTextColor(if (!enabled) Color.GRAY else if (inverted) Color.WHITE else ink)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(Color.LTGRAY))
            addState(intArrayOf(), ColorDrawable(if (inverted) ink else Color.WHITE))
        }
        if (enabled) setOnClickListener { onTap() }
        isEnabled = enabled
        filterTouchesWhenObscured = true
    }
}
