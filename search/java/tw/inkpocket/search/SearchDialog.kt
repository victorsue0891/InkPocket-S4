package tw.inkpocket.search

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager.LayoutParams
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.concurrent.thread

private const val BLACK = -0xeeeeef
private const val WHITE = Color.WHITE
@Volatile private var dictionary: Map<String, String>? = null

fun Activity.searchDialog(title: String, hint: String, value: String, style: (View, android.view.Window?) -> Unit = { _, _ -> }, submit: (String) -> Unit) {
    if (!isFinishing && !isDestroyed) SearchDialog(this, title, hint, value, submit).open(style)
}

/** Local to the search window. No input service, user history or system keyboard changes. */
private class SearchDialog(
    private val host: Activity, private val title: String, hint: String, value: String,
    private val submit: (String) -> Unit
) : Dialog(host, android.R.style.Theme_Material_Light_NoActionBar_Fullscreen) {
    private val ime = Zhuyin()
    private var latin = false
    private var upper = false
    private val root = column()
    private val grid = column()
    private val info = row()
    private val actions = row()
    private val message = text("", 23)
    private val back = key("上頁", 22) {
        if (latin) { upper = !upper; rebuildKeys() } else { ime.turn(-1); update() }
    }
    private val next = key("下頁", 22) { ime.turn(1); update() }
    private val choices = List(PAGE_SIZE) { i ->
        key("", 30) {
            ime.candidate(i)?.let { char ->
                insert(char)
                ime.clear()
                update()
            }
        }
    }
    private val suggestions = column().apply {
        choices.chunked(5).forEach { group -> part(row().apply { group.forEach { part(it) } }) }
    }
    private val instructions = text("", 21).apply {
        maxLines = 2
        setTextColor(Color.DKGRAY)
    }
    private var loading = true
    private val editor = EditText(context).apply {
        setSingleLine()
        showSoftInputOnFocus = false
        imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        setTextColor(BLACK)
        setHintTextColor(Color.DKGRAY)
        textSize = size(27)
        setPadding(12, 0, 4, 0)
        this.hint = hint
        setText(value)
        setSelection(value.length)
        setOnEditorActionListener { _, _, _ -> search(); true }
    }

    fun open(style: (View, android.view.Window?) -> Unit) {
        window?.setSoftInputMode(LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        root.setBackgroundColor(WHITE)
        style(root, window)
        root.part(row().apply {
            part(text(title, 25).apply { setTypeface(null, Typeface.BOLD) }, 3f)
            part(key("取消") { dismiss() })
        }, .92f)
        root.part(row().apply {
            part(editor, 3.7f)
            part(key("退格") { erase() }.apply {
                setOnLongClickListener { clear(); true }
            })
        }, 1.1f)
        info.part(message, 2.6f)
        info.part(back)
        info.part(next)
        root.part(info)
        root.part(instructions, 2f)
        root.part(suggestions, 2f)
        root.part(grid, 4f)
        root.part(actions, 1.08f)
        setContentView(root)
        rebuildKeys()
        show()
        editor.requestFocus()
        val data = dictionary
        if (data != null) {
            loading = false
            ime.attach(data)
            update()
        } else {
            val assets = host.applicationContext.assets
            thread(name = "ZhuyinIndex") {
                val loaded = try { Zhuyin.read(assets.open("zhuyin.tsv")) }
                    catch (_: java.io.IOException) { emptyMap() }
                if (loaded.isNotEmpty()) dictionary = loaded
                host.runOnUiThread {
                    if (isShowing) {
                        loading = false
                        ime.attach(loaded)
                        update()
                    }
                }
            }
        }
    }

    private fun insert(value: String) {
        val start = editor.selectionStart.coerceAtLeast(0)
        val end = editor.selectionEnd.coerceAtLeast(0)
        editor.text.replace(minOf(start, end), maxOf(start, end), value)
        editor.setSelection(minOf(start, end) + value.length)
    }

    private fun erase() {
        if (ime.reading.isNotEmpty()) {
            ime.erase()
            update()
        } else if (editor.selectionStart != editor.selectionEnd) insert("")
        else if (editor.selectionStart > 0) {
            val end = editor.selectionStart
            editor.text.delete(Character.offsetByCodePoints(editor.text, end, -1), end)
        }
    }

    private fun clear() {
        ime.clear()
        editor.text.clear()
        update()
    }

    private fun search() {
        if (ime.reading.isNotEmpty()) {
            message.text = if (ime.pages > 0) "請先選字" else "請修正注音"
            return
        }
        val term = editor.text.toString().trim()
        dismiss()
        submit(term)
    }

    private fun rebuildKeys() {
        grid.removeAllViews()
        actions.removeAllViews()
        val layout = if (latin) listOf("1234567890", "qwertyuiop", "asdfghjkl.", "zxcvbnm-_'") else keys
        layout.forEach { line ->
            grid.part(row().apply {
                line.forEach { c ->
                    val symbol = if (upper && latin) c.uppercaseChar() else c
                    part(key(symbol.toString(), if (latin) 23 else 25) {
                        if (latin) insert(symbol.toString()) else { ime.type(symbol); update() }
                    })
                }
            })
        }
        actions.part(key(if (latin) "注音" else "英數") {
            if (ime.reading.isNotEmpty()) {
                message.text = "請先選字或退格"
            } else {
                latin = !latin
                rebuildKeys()
            }
        })
        actions.part(key(if (latin) "空格" else "一聲") {
            if (latin) insert(" ") else { ime.type('ˉ'); update() }
        })
        actions.part(key("清除") { clear() })
        actions.part(key("搜尋", dark = true) { search() })
        update()
    }

    private fun update() {
        val failed = !loading && dictionary == null
        val showChoices = !latin && ime.pages > 0
        suggestions.visibility = if (showChoices) View.VISIBLE else View.GONE
        instructions.visibility = if (!latin && !showChoices) View.VISIBLE else View.GONE
        instructions.text = when {
            failed -> "無法讀取字表，請重新開啟搜尋"
            ime.reading.isEmpty() -> "輸入注音後，點選候選字\n加上聲調可縮小範圍"
            loading -> "載入注音中"
            else -> "查無候選字\n請退格修正注音或聲調"
        }
        message.text = when {
            latin -> "英文與數字"
            ime.reading.isEmpty() -> "繁體注音"
            ime.pages == 0 -> ime.reading
            else -> ime.reading + "  " + (ime.page + 1) + "/" + ime.pages
        }
        back.text = if (!latin) "上頁" else if (upper) "小寫" else "大寫"
        next.visibility = if (latin) View.GONE else View.VISIBLE
        back.isEnabled = latin || ime.page > 0
        next.isEnabled = !latin && ime.page + 1 < ime.pages
        for (v in listOf(back, next)) v.setTextColor(if (v.isEnabled) BLACK else Color.GRAY)
        choices.forEachIndexed { i, v ->
            val option = ime.candidate(i)
            v.text = option.orEmpty()
            v.isEnabled = option != null
        }
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(context)
    private fun LinearLayout.part(v: View, weight: Float = 1f) {
        val vertical = orientation == LinearLayout.VERTICAL
        addView(v, LinearLayout.LayoutParams(if (vertical) -1 else 0, if (vertical) 0 else -1, weight))
    }
    private fun size(sp: Int) = sp / context.resources.configuration.fontScale.coerceAtLeast(1f) *
        context.resources.configuration.fontScale.coerceIn(1f, 1.08f)
    private fun text(value: String, sp: Int) = TextView(context, null, 0).apply {
        text = value
        textSize = size(sp)
        setTextColor(BLACK)
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private fun key(value: String, sp: Int = 23, dark: Boolean = false, action: () -> Unit) =
        text(value, sp).apply {
            setTextColor(if (dark) WHITE else BLACK)
            fun tile(color: Int) = GradientDrawable().apply {
                setColor(color)
                setStroke(1, 0xffb0b0b0.toInt())
            }
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), tile(Color.GRAY))
                addState(intArrayOf(), tile(if (dark) BLACK else WHITE))
            }
            isFocusable = true
            setOnClickListener { action() }
        }
}
