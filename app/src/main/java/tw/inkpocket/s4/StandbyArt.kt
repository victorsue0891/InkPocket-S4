package tw.inkpocket.s4

import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils

// Fixed S4 panel coordinates. Use the same bitmap for the screen and exported still.
internal object StandbyArt {
    private const val W = 480
    private const val H = 800

    fun render(card: StandbyCard, cover: Bitmap? = null): Bitmap {
        val result = Bitmap.createBitmap(W, H, Bitmap.Config.RGB_565)
        val canvas = Canvas(result)
        canvas.drawColor(Color.WHITE)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (card is StandbyCard.Reading && cover != null) {
            val scale = minOf(W.toFloat() / cover.width, H.toFloat() / cover.height)
            val x = (W - cover.width * scale) / 2
            val y = (H - cover.height * scale) / 2
            pen.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
            canvas.drawBitmap(cover, null, RectF(x, y, W - x, H - y), pen)
            return result
        }

        fun lines(text: String, max: Int, min: Int, height: Int, bold: Boolean): StaticLayout {
            val clean = text.take(1024).replace(Regex("\\s+"), " ").trim()
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            for (size in max downTo min) {
                paint.textSize = size.toFloat()
                fun layout(limit: Int) = StaticLayout.Builder.obtain(clean, 0, clean.length, paint, W - 48)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false)
                    .setLineSpacing(2f, 1f).setMaxLines(limit).setEllipsize(TextUtils.TruncateAt.END).build()
                val block = layout(Int.MAX_VALUE)
                if (block.height <= height) return block
                if (size == min) {
                    val n = (1..block.lineCount).lastOrNull { block.getLineBottom(it - 1) <= height } ?: 1
                    return layout(n)
                }
            }
            error("Invalid font range")
        }
        fun draw(block: StaticLayout, y: Int) {
            canvas.save()
            canvas.translate(24f, y.toFloat())
            block.draw(canvas)
            canvas.restore()
        }
        fun divider(y: Int) = canvas.drawRect(198f, y.toFloat(), 282f, y + 3f, pen)
        when (card) {
            is StandbyCard.Reading -> {
                val title = lines(card.title, 60, 30, 445, true)
                val author = lines(card.author, 38, 26, 164, false)
                val top = if (card.author.isBlank()) (H - title.height) / 2 else (H - title.height - 86 - author.height) / 2
                draw(title, top)
                if (card.author.isNotBlank()) {
                    divider(top + title.height + 39)
                    draw(author, top + title.height + 86)
                }
            }
            is StandbyCard.Podcast -> {
                val show = lines(card.channel, 39, 27, 104, true)
                val episode = lines(card.title, 34, 24, 242, false)
                val top = (H - 340 - 74 - show.height - episode.height) / 2
                canvas.save()
                canvas.translate(0f, top.toFloat())
                microphone(canvas)
                canvas.restore()
                draw(show, top + 376)
                divider(top + 392 + show.height)
                draw(episode, top + 414 + show.height)
            }
            is StandbyCard.Radio -> {
                val station = lines(card.name, 49, 29, 237, true)
                val top = (H - 392 - station.height) / 2
                canvas.save()
                canvas.translate(0f, top.toFloat())
                headphones(canvas)
                canvas.restore()
                draw(station, top + 392)
            }
        }
        return result
    }

    private fun microphone(c: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 6f
        }
        for (side in intArrayOf(-1, 1)) {
            intArrayOf(35, 28, 35, 25, 30, 42, 30, 16, 10).forEachIndexed { i, h ->
                val x = 240f + side * (87 + i * 13)
                c.drawLine(x, 112f - h, x, 112f + h, p)
            }
        }
        c.drawRoundRect(242f, 191f, 266f, 280f, 12f, 12f, p)
        c.save()
        c.rotate(-13f, 239f, 88f)
        c.drawRoundRect(178f, 6f, 301f, 174f, 39f, 39f, p)
        c.drawRoundRect(206f, 150f, 260f, 212f, 16f, 16f, p)
        p.color = Color.WHITE
        p.style = Paint.Style.STROKE
        for (i in 0..5) {
            val y = 42f + i * 17
            c.drawPath(Path().apply {
                moveTo(223f, y)
                quadTo(249f, y - 6f, 277f, y + 2f)
            }, p)
            if (i < 5) c.drawLine(174f, y + 4f, 201f, y - 2f, p)
            c.drawLine(292f, y + 4f, 303f, y + 7f, p)
        }
        for (i in 0..2) {
            val x = 250f + 19 * i
            c.drawPath(Path().apply {
                moveTo(x - 8, 2f)
                quadTo(x, 11f, x, 26f)
            }, p)
            c.drawPath(Path().apply {
                moveTo(x, 144f)
                quadTo(x, 166f, x - 12, 170f)
            }, p)
        }
        c.drawCircle(223f, 193f, 7f, p)
        c.restore()
        p.style = Paint.Style.FILL
        p.typeface = Typeface.DEFAULT_BOLD
        p.color = Color.BLACK
        p.textAlign = Paint.Align.CENTER
        p.textSize = 58f
        c.drawText("PODCAST", 240f, 336f, p)
    }

    private fun headphones(c: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun gray(v: Int) = Color.rgb(v, v, v)
        fun gradient(left: Float, right: Float, vararg shades: Int) =
            LinearGradient(left, 0f, right, 0f, shades.map(::gray).toIntArray(), null, Shader.TileMode.CLAMP)
        p.shader = RadialGradient(240f, 199f, 194f, intArrayOf(gray(15), gray(45), gray(122), gray(62), gray(12)),
            floatArrayOf(0f, .78f, .89f, .96f, 1f), Shader.TileMode.CLAMP)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 41f
        c.drawArc(RectF(69f, 28f, 411f, 370f), 175f, 190f, false, p)
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(120f, 133f, 335f, 342f, intArrayOf(gray(156), gray(245), gray(221), gray(163)),
            null, Shader.TileMode.CLAMP)
        c.drawRoundRect(121f, 131f, 359f, 354f, 46f, 46f, p)
        p.shader = LinearGradient(155f, 136f, 296f, 350f, gray(255), gray(207), Shader.TileMode.CLAMP)
        c.drawRoundRect(129f, 136f, 351f, 345f, 40f, 40f, p)
        for (side in 0..1) {
            c.save()
            if (side == 1) c.scale(-1f, 1f, 240f, 0f)
            c.rotate(-4f, 78f, 273f)
            p.shader = gradient(23f, 107f, 25, 96, 124, 56, 12)
            c.drawRoundRect(23f, 199f, 109f, 347f, 36f, 36f, p)
            p.shader = gradient(81f, 141f, 10, 35, 80, 90, 32, 15)
            c.drawRoundRect(81f, 189f, 141f, 356f, 28f, 28f, p)
            c.restore()
        }
        val note = Path().apply {
            moveTo(202f, 279f)
            lineTo(202f, 194f)
            quadTo(202f, 179f, 215f, 177f)
            lineTo(279f, 162f)
            quadTo(294f, 159f, 294f, 173f)
            lineTo(294f, 269f)
            lineTo(279f, 269f)
            lineTo(279f, 195f)
            lineTo(217f, 210f)
            lineTo(217f, 279f)
            close()
            addOval(165f, 263f, 217f, 311f, Path.Direction.CW)
            addOval(242f, 246f, 294f, 292f, Path.Direction.CW)
        }
        p.shader = null
        p.color = gray(154)
        c.translate(-4f, 7f)
        c.drawPath(note, p)
        c.translate(4f, -7f)
        p.shader = LinearGradient(196f, 167f, 253f, 299f, gray(85), gray(17), Shader.TileMode.CLAMP)
        c.drawPath(note, p)
    }
}
