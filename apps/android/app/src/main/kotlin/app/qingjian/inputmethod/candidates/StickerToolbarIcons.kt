package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import app.qingjian.inputmethod.panel.base.PanelIcons.Icon
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * StickerIcons.bin 的原生 Canvas 移植。
 * 保留原稿的柔和彩色层、局部高光和轻量动作；不引入 Compose，也不使用厚重阴影。
 * 所有图标共用 100×100 设计坐标，最后统一缩放到工具栏槽位。
 */
internal object StickerToolbarIcons {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 4f
    }
    private val rect = RectF()
    private val path = Path()

    private const val LINE = 0xFF67564D.toInt()
    private const val ORANGE = 0xFFFF9A55.toInt()
    private const val YELLOW = 0xFFFFD66F.toInt()
    private const val CREAM = 0xFFFFF0CC.toInt()
    private const val MINT = 0xFF8BDDC3.toInt()
    private const val CYAN = 0xFF72C9E8.toInt()
    private const val PINK = 0xFFF29DB7.toInt()
    private const val PURPLE = 0xFFA58BE8.toInt()

    private val supported = setOf(
        Icon.MIC, Icon.EMOJI, Icon.KEYBOARD, Icon.CLIPBOARD, Icon.TRANSLATE,
        Icon.SYMBOLS, Icon.DOWNLOAD, Icon.CLOUD, Icon.AI_CHAT, Icon.RESIZE,
        Icon.PHRASES, Icon.GLOBE, Icon.SETTINGS, Icon.CAMERA, Icon.WIFI, Icon.HIDE,
    )

    fun supports(icon: Icon): Boolean = icon in supported

    fun draw(canvas: Canvas, icon: Icon, cx: Float, cy: Float, size: Float, progress: Float = 1f) {
        val t = progress.coerceIn(0f, 1f)
        val save = canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(size / 100f, size / 100f)
        when (icon) {
            Icon.WIFI -> wifi(canvas, t)
            Icon.MIC -> voice(canvas, t)
            Icon.KEYBOARD -> keyboard(canvas, t)
            Icon.EMOJI -> emoji(canvas, t)
            Icon.CLIPBOARD -> clipboard(canvas, t)
            Icon.TRANSLATE -> translate(canvas, t)
            Icon.DOWNLOAD -> download(canvas, t)
            Icon.PHRASES -> phrases(canvas, t)
            Icon.CLOUD -> aiScene(canvas, t)
            Icon.AI_CHAT -> aiChat(canvas, t)
            Icon.SYMBOLS -> symbols(canvas)
            Icon.RESIZE -> resize(canvas)
            Icon.GLOBE -> globe(canvas)
            Icon.SETTINGS -> settings(canvas, t)
            Icon.CAMERA -> camera(canvas)
            Icon.HIDE -> hide(canvas)
            else -> Unit
        }
        canvas.restoreToCount(save)
    }

    private fun color(p: Paint, value: Int, style: Paint.Style = Paint.Style.FILL, width: Float = 4f) {
        p.shader = null
        p.clearShadowLayer()
        p.color = value
        p.style = style
        p.strokeWidth = width
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
    }

    private fun round(c: Canvas, l: Float, t: Float, r: Float, b: Float, radius: Float, value: Int) {
        color(fill, value)
        c.drawRoundRect(l, t, r, b, radius, radius, fill)
    }

    private fun disc(c: Canvas, x: Float, y: Float, radius: Float, value: Int, alpha: Int = 255) {
        color(fill, value)
        fill.alpha = alpha.coerceIn(0, 255)
        c.drawCircle(x, y, radius, fill)
        fill.alpha = 255
    }

    private fun line(c: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, value: Int = LINE, width: Float = 4f) {
        color(stroke, value, Paint.Style.STROKE, width)
        c.drawLine(x1, y1, x2, y2, stroke)
    }

    private fun arc(c: Canvas, l: Float, t: Float, r: Float, b: Float, start: Float, sweep: Float, value: Int, width: Float = 4f) {
        rect.set(l, t, r, b)
        color(stroke, value, Paint.Style.STROKE, width)
        c.drawArc(rect, start, sweep, false, stroke)
    }

    private fun oval(c: Canvas, l: Float, t: Float, r: Float, b: Float, value: Int, width: Float = 4f) {
        rect.set(l, t, r, b)
        color(stroke, value, Paint.Style.STROKE, width)
        c.drawOval(rect, stroke)
    }

    private fun filledPath(c: Canvas, value: Int, alpha: Int = 255, block: Path.() -> Unit) {
        path.rewind()
        path.block()
        color(fill, value)
        fill.alpha = alpha.coerceIn(0, 255)
        c.drawPath(path, fill)
        fill.alpha = 255
    }

    private fun strokedPath(c: Canvas, value: Int, width: Float = 4f, block: Path.() -> Unit) {
        path.rewind()
        path.block()
        color(stroke, value, Paint.Style.STROKE, width)
        c.drawPath(path, stroke)
    }

    private fun starPath(cx: Float, cy: Float, outer: Float, inner: Float, points: Int = 4): Path =
        Path().apply {
            for (i in 0 until points * 2) {
                val a = (-PI / 2.0 + i * PI / points).toFloat()
                val r = if (i % 2 == 0) outer else inner
                val x = cx + cos(a) * r
                val y = cy + sin(a) * r
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }

    private fun sparkle(c: Canvas, x: Float, y: Float, r: Float, value: Int) {
        color(fill, value)
        c.drawPath(starPath(x, y, r, r * 0.22f), fill)
    }

    private fun wifi(c: Canvas, t: Float) {
        // 三层弧线由内向外点亮，连接时中心节点轻轻扩散。
        arc(c, 27f, 28f, 73f, 74f, 225f, 90f, ORANGE, 9f)
        arc(c, 17f, 18f, 83f, 84f, 225f, 90f, YELLOW, 8f)
        arc(c, 7f, 8f, 93f, 94f, 225f, 90f, CREAM, 7f)
        val pulse = max(0f, sin((t * 2f * PI).toFloat()))
        disc(c, 50f, 76f, 7f + pulse * 2f, CYAN)
        disc(c, 47f, 73f, 2f, Color.WHITE, 210)
    }

    private fun voice(c: Canvas, t: Float) {
        val wave = 0.5f + 0.5f * sin((t * 2f * PI).toFloat())
        for (side in 0..1) {
            val x = if (side == 0) 15f else 85f
            val h = 12f + 18f * wave
            round(c, x - 3f, 47f - h / 2f, x + 3f, 47f + h / 2f, 3f, if (side == 0) MINT else CYAN)
        }
        round(c, 38f, 9f, 62f, 57f, 12f, YELLOW)
        line(c, 44f, 24f, 56f, 24f, CREAM, 3f)
        line(c, 44f, 35f, 56f, 35f, CREAM, 3f)
        arc(c, 29f, 29f, 71f, 72f, 0f, 180f, LINE, 4f)
        line(c, 50f, 72f, 50f, 88f, LINE, 4f)
        line(c, 36f, 89f, 64f, 89f, LINE, 4f)
    }

    private fun keyboard(c: Canvas, t: Float) {
        // 键盘按键逐颗下沉，右上齿轮短促旋转。
        round(c, 5f, 46f, 83f, 91f, 11f, YELLOW)
        round(c, 10f, 51f, 78f, 86f, 7f, CREAM)
        for (i in 0..3) {
            val x = 19f + i * 15f
            val dip = if (t > 0f && t < 1f) 3f * max(0f, sin((PI * (t * 4f - i * 0.12f)).toFloat())) else 0f
            round(c, x - 5f, 57f + dip, x + 5f, 67f + dip, 3f, CYAN)
        }
        round(c, 25f, 73f, 61f, 80f, 3f, MINT)
        gear(c, 73f, 30f, 18f, ORANGE, t * 45f)
        disc(c, 73f, 30f, 6f, CYAN)
        disc(c, 70f, 27f, 2f, Color.WHITE, 210)
    }

    private fun gear(c: Canvas, cx: Float, cy: Float, radius: Float, value: Int, rotation: Float = 0f) {
        val p = Path()
        for (i in 0 until 8) {
            val base = Math.toRadians((i * 45f + rotation).toDouble()).toFloat()
            for ((offset, r) in listOf(-0.30f to radius * 0.76f, -0.17f to radius, 0.17f to radius, 0.30f to radius * 0.76f)) {
                val a = base + offset
                val x = cx + cos(a) * r
                val y = cy + sin(a) * r
                if (i == 0 && offset == -0.30f) p.moveTo(x, y) else p.lineTo(x, y)
            }
        }
        p.close()
        color(fill, value)
        c.drawPath(p, fill)
    }

    private fun emoji(c: Canvas, t: Float) {
        val blink = if (t in 0.22f..0.42f) 0.12f else 1f
        disc(c, 50f, 52f, 39f, YELLOW)
        arc(c, 13f, 15f, 87f, 89f, 205f, 130f, ORANGE, 2.5f)
        disc(c, 27f, 62f, 6f, PINK, 185)
        disc(c, 73f, 62f, 6f, PINK, 185)
        line(c, 34f, 40f, 34f, 40f + 9f * blink, LINE, 6f)
        line(c, 66f, 40f, 66f, 40f + 9f * blink, LINE, 6f)
        arc(c, 32f, 43f, 68f, 75f, 28f, 124f, LINE, 4f)
        if (t < 1f) sparkle(c, 84f, 18f, 7f * (0.55f + 0.45f * t), CYAN)
        disc(c, 22f, 27f, 2.5f, Color.WHITE, 180)
    }

    private fun clipboard(c: Canvas, t: Float) {
        round(c, 20f, 16f, 80f, 91f, 12f, YELLOW)
        round(c, 29f, 8f, 71f, 28f, 8f, MINT)
        round(c, 36f, 13f, 64f, 24f, 5f, CYAN)
        val a = t.coerceIn(0f, 1f)
        line(c, 34f, 43f, 34f + 34f * a, 43f, LINE, 3f)
        line(c, 34f, 57f, 34f + 27f * ((a - 0.15f) / 0.85f).coerceIn(0f, 1f), 57f, LINE, 3f)
        line(c, 34f, 71f, 34f + 31f * ((a - 0.3f) / 0.7f).coerceIn(0f, 1f), 71f, LINE, 3f)
        filledPath(c, ORANGE) {
            moveTo(80f, 68f); lineTo(67f, 68f); quadTo(61f, 68f, 61f, 75f)
            lineTo(61f, 88f); close()
        }
        line(c, 62f, 76f, 78f, 91f, 0xFFFFE3B4.toInt(), 2f)
    }

    private fun translate(c: Canvas, t: Float) {
        val swap = (0.5f - 0.5f * cos((t * 2f * PI).toFloat())).coerceIn(0f, 1f)
        val leftX = 8f + 34f * swap
        val rightX = 44f - 34f * swap
        round(c, leftX, 15f, leftX + 48f, 63f, 10f, YELLOW)
        round(c, rightX, 37f, rightX + 48f, 85f, 10f, CYAN)
        // 文
        line(c, leftX + 24f, 25f, leftX + 24f, 30f, LINE, 3.5f)
        line(c, leftX + 12f, 34f, leftX + 36f, 34f, LINE, 3.5f)
        line(c, leftX + 17f, 35f, leftX + 31f, 52f, LINE, 3.5f)
        line(c, leftX + 31f, 35f, leftX + 17f, 52f, LINE, 3.5f)
        // A
        line(c, rightX + 24f, 48f, rightX + 13f, 74f, LINE, 4f)
        line(c, rightX + 24f, 48f, rightX + 35f, 74f, LINE, 4f)
        line(c, rightX + 17f, 66f, rightX + 31f, 66f, LINE, 4f)
    }

    private fun download(c: Canvas, t: Float) {
        round(c, 9f, 55f, 91f, 91f, 11f, ORANGE)
        round(c, 18f, 69f, 82f, 85f, 6f, YELLOW)
        val dy = if (t < 0.5f) 20f * t * t * 2f else -12f * (1f - t) * (1f - t) * 2f
        val alpha = if (t < 0.5f) (255f * (1f - t * 1.2f)).toInt() else (255f * ((t - 0.5f) * 2f)).toInt()
        c.save()
        c.translate(0f, dy)
        filledPath(c, CYAN, alpha) {
            moveTo(40f, 9f); lineTo(60f, 9f); lineTo(60f, 39f); lineTo(73f, 39f)
            lineTo(50f, 62f); lineTo(27f, 39f); lineTo(40f, 39f); close()
        }
        c.restore()
        line(c, 27f, 75f, 73f, 75f, 0xFFFFF5D8.toInt(), 3f)
    }

    private fun phrases(c: Canvas, t: Float) {
        round(c, 8f, 17f, 87f, 72f, 13f, YELLOW)
        filledPath(c, YELLOW) {
            moveTo(26f, 68f); lineTo(20f, 89f); lineTo(47f, 70f); close()
        }
        line(c, 24f, 35f, 69f, 35f, LINE, 3.5f)
        line(c, 24f, 48f, 58f, 48f, LINE, 3.5f)
        line(c, 24f, 60f, 49f, 60f, LINE, 3.5f)
        val scale = 0.45f + 0.55f * t
        sparkle(c, 78f, 23f, 15f * scale, ORANGE)
        disc(c, 83f, 14f, 2.5f, CREAM)
    }

    private fun aiScene(c: Canvas, t: Float) {
        round(c, 9f, 22f, 87f, 82f, 11f, YELLOW)
        c.save()
        rect.set(13f, 26f, 83f, 78f)
        c.clipRect(rect)
        val sunY = 42f + 12f * (1f - t)
        disc(c, 34f, sunY, 9f, ORANGE)
        filledPath(c, MINT) {
            moveTo(8f, 82f); lineTo(8f, 66f); lineTo(32f, 48f); lineTo(49f, 65f)
            lineTo(63f, 51f); lineTo(92f, 73f); lineTo(92f, 90f); close()
        }
        filledPath(c, CYAN) {
            moveTo(9f, 83f); lineTo(9f, 75f); lineTo(31f, 63f); lineTo(50f, 78f)
            lineTo(68f, 65f); lineTo(91f, 82f); close()
        }
        c.restore()
        sparkle(c, 78f, 20f, 13f, CYAN)
        sparkle(c, 17f, 13f, 6f, MINT)
    }

    private fun aiChat(c: Canvas, t: Float) {
        round(c, 38f, 9f, 91f, 48f, 11f, CYAN)
        round(c, 8f, 31f, 72f, 78f, 12f, YELLOW)
        filledPath(c, YELLOW) {
            moveTo(22f, 73f); lineTo(16f, 89f); lineTo(42f, 75f); close()
        }
        for (i in 0..2) {
            val dy = 5f * max(0f, sin((2f * PI * (t - i * 0.18f)).toFloat()))
            disc(c, 25f + i * 14f, 54f - dy, 3.6f, LINE)
        }
        sparkle(c, 81f, 18f, 8f, ORANGE)
    }

    private fun symbols(c: Canvas) {
        round(c, 8f, 8f, 92f, 92f, 22f, ORANGE)
        line(c, 40f, 24f, 32f, 76f, CREAM, 7f)
        line(c, 66f, 24f, 58f, 76f, CREAM, 7f)
        line(c, 22f, 43f, 78f, 43f, CREAM, 7f)
        line(c, 19f, 60f, 75f, 60f, CREAM, 7f)
    }

    private fun resize(c: Canvas) {
        round(c, 14f, 9f, 86f, 91f, 20f, PURPLE)
        line(c, 50f, 25f, 50f, 75f, CREAM, 6f)
        line(c, 35f, 40f, 50f, 25f, CREAM, 6f)
        line(c, 65f, 40f, 50f, 25f, CREAM, 6f)
        line(c, 35f, 60f, 50f, 75f, CREAM, 6f)
        line(c, 65f, 60f, 50f, 75f, CREAM, 6f)
    }

    private fun globe(c: Canvas) {
        disc(c, 50f, 50f, 39f, MINT)
        oval(c, 31f, 12f, 69f, 88f, CREAM, 4f)
        oval(c, 13f, 31f, 87f, 69f, CREAM, 4f)
        line(c, 12f, 50f, 88f, 50f, CREAM, 3f)
        line(c, 50f, 12f, 50f, 88f, CREAM, 3f)
        arc(c, 18f, 18f, 82f, 82f, 200f, 140f, 0xFF5CB99A.toInt(), 2.5f)
    }

    private fun settings(c: Canvas, t: Float) {
        gear(c, 50f, 50f, 37f, ORANGE, 18f * sin((2f * PI * t).toFloat()))
        disc(c, 50f, 50f, 14f, CYAN)
        disc(c, 46f, 45f, 4f, Color.WHITE, 210)
    }

    private fun camera(c: Canvas) {
        round(c, 10f, 28f, 90f, 82f, 13f, PURPLE)
        round(c, 31f, 18f, 63f, 33f, 5f, CYAN)
        disc(c, 51f, 55f, 22f, CREAM)
        disc(c, 51f, 55f, 15f, CYAN)
        disc(c, 51f, 55f, 8f, PURPLE)
        disc(c, 76f, 39f, 3f, YELLOW)
    }

    private fun hide(c: Canvas) {
        strokedPath(c, 0xFF9AA8C8.toInt(), 7f) {
            moveTo(18f, 38f); quadTo(50f, 75f, 82f, 38f)
        }
    }
}
