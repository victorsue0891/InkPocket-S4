package tw.inkpocket.s4

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.Shape
import android.widget.TextView

/** All marks use the host's original bounds. No intrinsic sizes, padding, timers or extra views. */
internal object CircuitInk {
    private fun ink(draw: Canvas.(Paint, Float, Float) -> Unit) = ShapeDrawable(object : Shape() {
        override fun draw(canvas: Canvas, paint: Paint) = canvas.draw(paint, width, height)
    }).apply {
        paint.color = INK
        paint.isAntiAlias = true
    }

    fun rail(strong: Boolean) = ink { p, w, h ->
        if (strong) {
            val step = minOf(w / 30, h * 3)
            drawRect(0f, 0f, 4 * step, h, p)
            drawRect(4.5f * step, 0f, w - 5 * step, h, p)
            repeat(3) { i ->
                val x = w - (4.5f - i * 1.5f) * step
                drawRect(x, 0f, x + step, h, p)
            }
        } else {
            val end = minOf(18f, w / 10)
            p.color = 0xffbbbbbb.toInt()
            drawRect(end, 0f, w - end, h, p)
            p.color = INK
            drawRect(0f, 0f, end, h, p)
            drawRect(w - end, 0f, w, h, p)
        }
    }

    /** Chamfers stay in the corners. Long labels get no additional edge decoration. */
    fun selected(label: TextView, primary: Boolean = false): ShapeDrawable {
        val path = Path()
        val unit = label.resources.displayMetrics.density
        return ink { p, w, h ->
            val spare = label.sideSpace()
            val cut = minOf(h * .23f, unit * 13, spare + unit * 3)
            p.color = INK
            path.rewind()
            path.moveTo(0f, 0f)
            path.lineTo(w - cut, 0f)
            path.lineTo(w, cut)
            path.lineTo(w, h)
            path.lineTo(cut, h)
            path.lineTo(0f, h - cut)
            path.close()
            drawPath(path, p)
            p.color = PAPER
            if (primary && spare >= 32 * unit) {
                // Keep the slash pattern in the margin, outside the reading action's text.
                p.strokeWidth = 3 * unit
                repeat(3) { i ->
                    val x = (6 + i * 6) * unit
                    drawLine(x, h * .64f, x + 7 * unit, h * .36f, p)
                }
                drawRect(w - 10 * unit, h - 10 * unit, w - 5 * unit, h - 5 * unit, p)
            } else if (spare > 3 * unit && h >= label.textSize + 16 * unit) {
                p.strokeWidth = 2.3f * unit
                repeat(3) { i ->
                    val x = w - (6 + 5 * i) * unit
                    drawLine(x, h - 2 * unit, x + 2 * unit, h - 6 * unit, p)
                }
            }
        }
    }

    private fun TextView.sideSpace(): Float {
        val lines = layout ?: return 0f
        if (lines.lineCount != 1 || lines.getEllipsisCount(0) > 0) return 0f
        return ((width - lines.getLineWidth(0)) / 2f).coerceAtLeast(0f)
    }

    /** A short circuit trace in unused space after a left-aligned heading. */
    fun trace(label: TextView) = trail(label) { p, room, mid, u ->
        if (room < 42 * u) return@trail
        val span = minOf(room, 100 * u)
        val y = mid + 4 * u
        val end = mid - 4 * u
        p.strokeWidth = 2 * u
        drawRect(-span, y - 2.5f*u, -span + 5*u, y + 2.5f*u, p)
        drawLine(-span + 4*u, y, -29*u, y, p)
        drawLine(-30*u, y + .3f*u, -21.5f*u, end - .3f*u, p)
        drawLine(-22*u, end, -15*u, end, p)
        p.strokeWidth = 3 * u
        repeat(2) { i ->
            val x = (-14 + i * 6) * u
            drawLine(x, mid + 2*u, x + 6*u, mid - 9*u, p)
        }
    }

    fun battery(clock: TextView, level: () -> Int) = trail(clock) { p, room, mid, u ->
        val value = level()
        if (room < 40 * u || value !in 0..100) return@trail
        val left = -39 * u
        val top = mid - 8 * u
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2 * u
        drawRect(left, top, -6*u, mid + 8*u, p)
        p.style = Paint.Style.FILL
        drawRect(-6*u, mid - 4*u, -2*u, mid + 4*u, p)
        repeat((value + 19) / 20) { i ->
            val x = left + (3 + 5.7f * i) * u
            drawRect(x, top + 3*u, x + 4*u, mid + 5*u, p)
        }
    }

    private fun trail(label: TextView, draw: Canvas.(Paint, Float, Float, Float) -> Unit): ShapeDrawable {
        val unit = label.resources.displayMetrics.density
        return ink { p, w, h ->
            val lines = label.layout ?: return@ink
            if (lines.lineCount != 1 || lines.getEllipsisCount(0) != 0 || lines.getParagraphDirection(0) < 0) return@ink
            val room = w - label.totalPaddingLeft - lines.getLineRight(0) - 12 * unit
            val saved = save()
            translate(w - 4 * unit, 0f)
            draw(p, room, h / 2f, unit)
            restoreToCount(saved)
        }
    }

    fun brackets(label: TextView): ShapeDrawable {
        val u = label.resources.displayMetrics.density
        return ink { p, w, h ->
            val x = label.sideSpace() - 9*u
            if (x < 3*u) return@ink
            val y = h / 2f
            p.strokeWidth = 2*u
            for (side in 0..1) {
                val start = if (side == 0) x else w - x
                val end = start + (if (side == 0) 5 else -5) * u
                drawLine(start, y - 9*u, start, y + 9*u, p)
                drawLine(start, y - 9*u, end, y - 9*u, p)
                drawLine(start, y + 9*u, end, y + 9*u, p)
            }
        }
    }
}
