package tw.inkpocket.s4

import android.content.Context
import android.graphics.*
import android.graphics.drawable.*
import android.view.*
import android.widget.*
import android.text.TextUtils
import kotlin.math.roundToInt

// All app-owned typography uses the original design size in sp, then the user's system scale.
const val TYPE_MULTIPLIER = 1.8f
const val GUTTER = 8
val Context.wideType get() = resources.configuration.fontScale > 1.12f
val Context.statusDp get() = if (wideType) 50 else 44
val Context.barDp get() = if (wideType) 60 else 54
val Context.headingDp get() = if (wideType) 78 else 60
val MainActivity.contentDp get() = heightDp - statusDp - barDp - 5
val MainActivity.listDp get() = contentDp - headingDp - barDp - 4
const val INK = -0xeeeeef
const val PAPER = Color.WHITE
const val MID = -0xbbbbbc
const val LEFT = Gravity.START or Gravity.CENTER_VERTICAL
const val CENTER = Gravity.CENTER
fun Context.dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
fun View.pad(x: Int, y: Int = 0) = setPadding(context.dp(x), context.dp(y), context.dp(x), context.dp(y))
fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
fun Context.row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
fun LinearLayout.add(v: View, size: Int = -2, weight: Float = 0f) {
    val dim = if (size < 0) size else context.dp(size)
    val vertical = orientation == LinearLayout.VERTICAL
    addView(v, LinearLayout.LayoutParams(if (vertical) -1 else dim, if (vertical) dim else -1, weight))
}
fun LinearLayout.fill(v: View) = add(v, 0, 1f)
fun LinearLayout.rule(dark: Boolean = false) {
    addView(View(context).apply { background = CircuitInk.rail(dark) }, -1, if (dark) context.dp(2) else 1)
}

fun Context.label(value: String, sp: Int = 16, bold: Boolean = false, lines: Int = 1, align: Int = LEFT) =
    TextView(this, null, 0).apply {
        text = value
        textSize = sp * TYPE_MULTIPLIER
        setTextColor(INK)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = false
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
        gravity = align
    }

fun <T : View> T.action(description: String, inverted: Boolean = false, onTap: () -> Unit): T = apply {
    contentDescription = description
    isFocusable = true
    minimumHeight = context.dp(48)
    val normal = if (inverted && this is TextView) CircuitInk.selected(this)
        else ColorDrawable(if (inverted) INK else PAPER)
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(0xff999999.toInt()))
        addState(intArrayOf(), normal)
    }
    setOnClickListener { onTap() }
}

fun Context.button(title: String, chosen: Boolean = false, sp: Int = 16, align: Int = CENTER,
                   onTap: () -> Unit) = label(title, sp, true, 1, align).apply {
    action(title, chosen, onTap)
    setTextColor(if (chosen) PAPER else INK)
    pad(2)
}

class PageControls(a: MainActivity) {
    private val back = a.button(if (a.large) "上頁" else "上一頁") { a.turn?.invoke(-1) }
    private val number = a.label("", 14, align = CENTER).apply { foreground = CircuitInk.brackets(this) }
    private val forward = a.button(if (a.large) "下頁" else "下一頁") { a.turn?.invoke(1) }
    init {
        a.body.rule()
        a.body.add(a.row().apply { fill(back); fill(number); fill(forward) }, a.barDp)
    }

    fun update(page: Int, prev: Boolean, next: Boolean) {
        number.text = if (page < 99) "${page+1} 頁" else (page+1).toString()
        fun TextView.enable(enabled: Boolean) {
            isEnabled = enabled
            setTextColor(if (enabled) INK else 0xff888888.toInt())
        }
        back.enable(prev)
        forward.enable(next)
    }
}

class Cover(context: Context, private val title: String, private val cat: Boolean) : View(context) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frame = RectF(0f, 0f, 120f, 180f)
    private val shape = Path()
    private fun path(block: Path.() -> Unit): Path = shape.apply { reset(); block() }
    var image: Bitmap? = null
        set(value) { field = value; invalidate() }
    override fun onDraw(c: Canvas) {
        val scale = minOf(width / 120f, (height - context.dp(8)) / 180f).coerceAtLeast(0.01f)
        c.translate((width - 120 * scale) / 2, (height - 180 * scale) / 2)
        c.scale(scale, scale)
        pen.isFakeBoldText = false
        pen.style = Paint.Style.FILL
        pen.color = INK
        if (image != null) {
            c.drawBitmap(image!!, null, frame, pen)
        } else {
            c.drawCircle(32f, 46f, 13f, pen)
            c.drawRect(5f, 0f, 6.4f, 180f, pen)
            pen.strokeWidth = 1.2f
            for (x in 1..119 step 3) {
                val y = if (x < 58) 100f - x * .43f else 75f + (x - 58) * .47f
                c.drawLine(x.toFloat(), y, x.toFloat(), 156f, pen)
            }
            val hill = path {
                moveTo(0f, 113f); lineTo(28f, 102f); lineTo(45f, 108f); lineTo(90f, 87f)
                lineTo(120f, 98f); lineTo(120f, 180f); lineTo(0f, 180f); close()
            }
            c.drawPath(hill, pen)
            pen.color = PAPER
            pen.style = Paint.Style.STROKE
            for (y in 126..174 step 9) c.drawPath(path {
                moveTo(0f, y.toFloat()); quadTo(53f, y + 12f, 120f, y - 13f)
            }, pen)
            pen.color = INK
            pen.style = Paint.Style.FILL
            pen.textSize = 14f * TYPE_MULTIPLIER
            pen.isFakeBoldText = true
            title.take(2).forEachIndexed { i, ch -> c.drawText(ch.toString(), 81f, 32f + i * 30, pen) }
            if (cat) {
                c.drawPath(path {
                    moveTo(24f, 104f); lineTo(21f, 84f); lineTo(29f, 90f); lineTo(36f, 90f)
                    lineTo(42f, 83f); lineTo(41f, 108f); close()
                }, pen)
                pen.color = PAPER
                c.drawCircle(28f, 96f, 1.5f, pen)
                c.drawCircle(36f, 96f, 1.5f, pen)
            }
        }
        pen.color = INK
        pen.style = Paint.Style.STROKE
        pen.strokeWidth = 2f
        c.drawRect(1f, 1f, 119f, 179f, pen)
    }
}
