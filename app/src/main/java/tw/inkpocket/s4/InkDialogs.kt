package tw.inkpocket.s4

import android.app.Dialog
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView

/** Keep the actions visible while a long feed address or the keyboard takes up space. */
private fun MainActivity.prompt(title: String, titleSp: Int, fields: LinearLayout.(Dialog) -> Unit,
                                submit: (() -> Unit)? = null) {
    if (isFinishing || isDestroyed) return
    val dialog = Dialog(this)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val copy = column().apply {
        add(label(title, titleSp, true, Int.MAX_VALUE).apply { pad(3, 9) })
        fields(dialog)
    }
    val layout = column().apply {
        pad(9, 6)
        background = GradientDrawable().apply { setColor(PAPER); setStroke(dp(2), INK) }
        add(ScrollView(this@prompt).apply { addView(copy) }, -2, 1f)
        rule(true)
        add(row().apply {
            fill(button("取消", sp = 14) { dialog.dismiss() })
            if (submit != null) fill(button("確定", true, 14) { dialog.dismiss(); submit() })
        }, barDp)
    }
    layout.night(data.settings.night)
    dialog.setContentView(layout)
    dialog.window?.apply {
        screenLevel(power.activeLight())
        setBackgroundDrawable(ColorDrawable(if (data.settings.night) INK else PAPER))
        setLayout(resources.displayMetrics.widthPixels - dp(18), -2)
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    dialog.show()
}

fun MainActivity.showInfo(message: String) = prompt(message, 16, {})

fun MainActivity.confirm(msg: String, action: () -> Unit) = prompt(msg, 16, {}, action)

fun MainActivity.choose(title: String, items: List<String>, select: (Int) -> Unit) {
    prompt(title, 20, { dialog ->
        items.forEachIndexed { i, name ->
            rule()
            add(button(name, sp = 18, align = LEFT) { dialog.dismiss(); select(i) }.apply {
                maxLines = Int.MAX_VALUE
                pad(3, 6)
            })
        }
    })
}

fun MainActivity.ask(title: String, hintText: String, value: String = "", uri: Boolean = false, submit: (String) -> Unit) {
    val edit = EditText(this).apply {
        textSize = 18 * TYPE_MULTIPLIER
        if (uri) inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        hint = hintText
        setText(value)
        maxLines = 4
        setTextColor(INK)
        setHintTextColor(MID)
        minimumHeight = dp(barDp)
    }
    prompt(title, 20, { add(edit) }) { submit(edit.text.toString().trim()) }
}
