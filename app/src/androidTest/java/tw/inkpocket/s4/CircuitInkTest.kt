package tw.inkpocket.s4

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.*
import org.junit.Test

/** Compare the same Android text layout with and without marks, including at 130% font scale. */
class CircuitInkTest {
    private fun render(v: TextView, w: Int, h: Int): IntArray {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(PAPER)
        v.draw(Canvas(bmp))
        val pixels = IntArray(w*h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        bmp.recycle()
        return pixels
    }

    private fun verify(v: TextView, w: Int, h: Int, selected: Boolean, visible: Boolean,
                       decoration: Drawable) {
        if (selected) v.setBackgroundColor(INK)
        val original = render(v, w, h)
        fun geometry() = listOf(v.width, v.height, v.baseline, v.paddingLeft, v.paddingRight,
            v.paddingTop, v.paddingBottom, v.lineCount, v.layout.getEllipsisCount(0))
        val before = geometry()
        if (selected) v.background = decoration else v.foreground = decoration
        val styled = render(v, w, h)
        assertEquals(before, geometry())
        val background = if (selected) INK else PAPER
        val changed = original.indices.filter { original[it] != styled[it] }
        assertEquals(v.text.toString(), visible, changed.isNotEmpty())
        assertTrue("decoration overwrote text", changed.all { original[it] == background })
    }

    @Test fun trailingSpaceAndEllipsis() {
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            scene.onActivity { a ->
                val short = a.label("書架", 20, true)
                verify(short, 350, a.dp(a.headingDp), false, true, CircuitInk.trace(short))
                val long = a.label("閱讀設定".repeat(10), 20, true)
                verify(long, 350, a.dp(a.headingDp), false, false, CircuitInk.trace(long))
                val clock = a.label("12:34", 14, true)
                verify(clock, 320, a.dp(a.statusDp), false, true, CircuitInk.battery(clock) { 67 })
                val tight = a.label("12:34", 14, true)
                verify(tight, 144, a.dp(a.statusDp), false, false, CircuitInk.battery(tight) { 67 })
            }
        }
    }

    @Test fun selectionAndPageNumber() {
        ActivityScenario.launch(LargeTextActivity::class.java).use { scene ->
            scene.onActivity { a ->
                val tab = a.button("作者", true, 15) {}
                verify(tab, 114, a.dp(a.barDp), true, true, CircuitInk.selected(tab))
                val cta = a.label("繼續閱讀 →", 16, true, 1, CENTER).apply { setTextColor(PAPER) }
                verify(cta, 458, a.dp(a.barDp), true, true, CircuitInk.selected(cta, true))
                val page = a.label("1 頁", 14, align = CENTER)
                verify(page, 152, a.dp(a.barDp), false, true, CircuitInk.brackets(page))
            }
        }
    }
}
