package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.BlurMaskFilter
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import app.qingjian.inputmethod.service.PasswordGuard
import kotlin.math.max

/** Password preview painter reads the zeroable buffer directly; it never builds a plaintext String. */
internal class PasswordPreview {
    enum class Mode { SHOW, LAST_ONLY, HIDE }
    var mode = Mode.SHOW
        private set

    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f }
    private val confusing = "lI1O0o|"
    private fun ColorUtilsBlend(from: Int, to: Int, amount: Float): Int = Color.argb(Color.alpha(from),
        (Color.red(from) + (Color.red(to) - Color.red(from)) * amount).toInt().coerceIn(0, 255),
        (Color.green(from) + (Color.green(to) - Color.green(from)) * amount).toInt().coerceIn(0, 255),
        (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * amount).toInt().coerceIn(0, 255))

    // 固定语义色：数字蓝、字母棕、符号橙，不随背景动态变色。
    private fun characterColor(ch: Char): Int = when {
        ch.isDigit() -> 0xFF1565C0.toInt()
        ch.isLetter() -> 0xFF5A3420.toInt()
        else -> 0xFFD84315.toInt()
    }

    // 仅保留用于下一次差异比较的 char[]，不创建明文 String；退出密码模式时立即清零。
    private var previous = CharArray(0)
    private var previousLength = 0
    private var observed = false
    private var transitionKind = 0 // 1 插入，-1 删除，2 替换
    private var transitionIndex = -1
    private var transitionChar = '\u0000'
    private var transitionStartedAt = 0L
    private val transitionDuration = 155L

    fun cycle() {
        mode = when (mode) {
            Mode.SHOW -> Mode.LAST_ONLY
            Mode.LAST_ONLY -> Mode.HIDE
            Mode.HIDE -> Mode.SHOW
        }
    }

    fun clear() {
        previous.fill('\u0000')
        previous = CharArray(0)
        previousLength = 0
        observed = false
        transitionKind = 0
        transitionIndex = -1
        transitionChar = '\u0000'
        transitionStartedAt = 0L
    }

    private fun observe(guard: PasswordGuard) {
        val currentLength = guard.buffer.length
        if (!observed) {
            previous = CharArray(currentLength) { guard.buffer.charAt(it) }
            previousLength = currentLength
            observed = true
            return
        }
        var same = previousLength == currentLength
        if (same) {
            for (i in 0 until currentLength) {
                if (previous[i] != guard.buffer.charAt(i)) { same = false; break }
            }
        }
        if (same) return

        transitionKind = 0
        transitionIndex = -1
        transitionChar = '\u0000'
        if (currentLength == previousLength + 1) {
            var index = 0
            while (index < previousLength && previous[index] == guard.buffer.charAt(index)) index++
            var suffixMatches = true
            for (oldIndex in index until previousLength) {
                if (previous[oldIndex] != guard.buffer.charAt(oldIndex + 1)) {
                    suffixMatches = false
                    break
                }
            }
            if (suffixMatches) {
                transitionKind = 1
                transitionIndex = index
            }
        } else if (currentLength + 1 == previousLength) {
            var index = 0
            while (index < currentLength && previous[index] == guard.buffer.charAt(index)) index++
            var suffixMatches = true
            for (newIndex in index until currentLength) {
                if (previous[newIndex + 1] != guard.buffer.charAt(newIndex)) {
                    suffixMatches = false
                    break
                }
            }
            if (suffixMatches) {
                transitionKind = -1
                transitionIndex = index
                transitionChar = previous[index]
            }
        } else {
            val limit = minOf(previousLength, currentLength)
            var index = 0
            while (index < limit && previous[index] == guard.buffer.charAt(index)) index++
            if (index < limit) {
                transitionKind = 2
                transitionIndex = index
                transitionChar = previous[index]
            }
        }

        previous.fill('\u0000')
        previous = CharArray(currentLength) { guard.buffer.charAt(it) }
        previousLength = currentLength
        transitionStartedAt = if (transitionKind == 0) 0L else SystemClock.uptimeMillis()
    }


    internal data class IconCenters(val eye: Float, val copy: Float, val clipboard: Float, val dice: Float)

    companion object {
        /** 密码预览图标的唯一几何来源；绘制和触摸命中必须共用。 */
        fun iconCenters(width: Float, density: Float) : IconCenters {
            val iconSize = 16f * density
            val iconGap = 8f * density
            val rightPad = 18f * density
            val eye = width - rightPad
            val copy = eye - (iconSize + iconGap)
            val clipboard = copy - (iconSize + iconGap)
            val dice = clipboard - (iconSize + iconGap)
            return IconCenters(eye, copy, clipboard, dice)
        }

        fun hitIcon(x: Float, cx: Float, density: Float): Boolean =
            x >= cx - 14f * density && x <= cx + 14f * density
    }

    private fun drawRaisedTile(
        canvas: Canvas, cx: Float, cy: Float, size: Float, density: Float, accent: Int,
        glyph: (Canvas, RectF, Paint) -> Unit,
    ) {
        val body = RectF(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)
        val r = size * 0.22f
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66000000
            maskFilter = BlurMaskFilter(2f * density, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawRoundRect(body.left + density, body.top + 1.4f * density,
            body.right + density, body.bottom + 1.4f * density, r, r, shadow)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(body.left, body.top, body.right, body.bottom,
                intArrayOf(ColorUtilsBlend(accent, Color.WHITE, 0.55f), accent,
                    ColorUtilsBlend(accent, Color.BLACK, 0.35f)),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(body, r, r, fill)
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.1f * density
            shader = LinearGradient(body.left, body.top, body.right, body.bottom,
                intArrayOf(0x88FFFFFF.toInt(), 0x22000000), null, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(body, r, r, edge)
        val gloss = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(body.left, body.top, body.left, body.top + size * 0.48f,
                intArrayOf(0x55FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(RectF(body.left + density, body.top + density,
            body.right - density, body.top + size * 0.43f), r * 0.7f, r * 0.7f, gloss)
        val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtilsBlend(Color.BLACK, accent, 0.12f)
            style = Paint.Style.STROKE
            strokeWidth = 1.45f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        glyph(canvas, body, glyphPaint)
    }

    private fun drawEyeGlyph(canvas: Canvas, body: RectF, paint: Paint, density: Float, visible: Boolean) {
        val cx = body.centerX(); val cy = body.centerY()
        val path = android.graphics.Path().apply {
            moveTo(cx - 5.2f * density, cy)
            cubicTo(cx - 2.2f * density, cy - 4.0f * density, cx + 2.2f * density, cy - 4.0f * density, cx + 5.2f * density, cy)
            cubicTo(cx + 2.2f * density, cy + 4.0f * density, cx - 2.2f * density, cy + 4.0f * density, cx - 5.2f * density, cy)
            close()
        }
        canvas.drawPath(path, paint)
        if (visible) {
            paint.style = Paint.Style.FILL
            canvas.drawCircle(cx, cy, 1.7f * density, paint)
            paint.style = Paint.Style.STROKE
        } else {
            canvas.drawLine(cx - 4f * density, cy + 4f * density, cx + 4f * density, cy - 4f * density, paint)
        }
    }

    private fun drawCopyGlyph(canvas: Canvas, body: RectF, paint: Paint, density: Float) {
        val cx = body.centerX(); val cy = body.centerY()
        val rear = RectF(cx - 1.4f * density, cy - 5.1f * density, cx + 4.8f * density, cy + 1.7f * density)
        val front = RectF(cx - 4.8f * density, cy - 1.7f * density, cx + 1.4f * density, cy + 5.1f * density)
        canvas.drawRoundRect(rear, 1.1f * density, 1.1f * density, paint)
        canvas.drawRoundRect(front, 1.1f * density, 1.1f * density, paint)
    }

    private fun drawClipboardGlyph(canvas: Canvas, body: RectF, paint: Paint, density: Float) {
        val cx = body.centerX(); val cy = body.centerY()
        val paper = RectF(cx - 4.2f * density, cy - 4.2f * density, cx + 4.2f * density, cy + 5.2f * density)
        canvas.drawRoundRect(paper, 1.2f * density, 1.2f * density, paint)
        val clip = RectF(cx - 2.2f * density, cy - 5.5f * density, cx + 2.2f * density, cy - 2.7f * density)
        canvas.drawRoundRect(clip, 1f * density, 1f * density, paint)
        canvas.drawLine(cx - 2.2f * density, cy, cx + 2.2f * density, cy, paint)
        canvas.drawLine(cx - 2.2f * density, cy + 2.8f * density, cx + 2.2f * density, cy + 2.8f * density, paint)
    }

    private fun drawDiceGlyph(canvas: Canvas, body: RectF, paint: Paint, density: Float) {
        paint.style = Paint.Style.FILL
        val r = 1.05f * density
        val inset = 3.6f * density
        val points = floatArrayOf(
            body.left + inset, body.top + inset, body.right - inset, body.top + inset,
            body.centerX(), body.centerY(),
            body.left + inset, body.bottom - inset, body.right - inset, body.bottom - inset,
        )
        for (i in 0 until 5) canvas.drawCircle(points[i * 2], points[i * 2 + 1], r, paint)
        paint.style = Paint.Style.STROKE
    }

    /** @return true while the character transition needs another animation frame. */
    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        guard: PasswordGuard,
        density: Float,
        candidateTextColor: Int,
        backgroundLuminance: Float? = null,
    ): Boolean {
        observe(guard)
        // 每帧先推进颜色过渡，即使当前没有明文字符也能在动画结束时停止刷新。
        val now = SystemClock.uptimeMillis()
        val progress = if (transitionStartedAt == 0L || transitionKind == 0) 1f
            else ((now - transitionStartedAt).toFloat() / transitionDuration).coerceIn(0f, 1f)
        if (progress >= 1f && transitionKind != 0) {
            transitionKind = 0
            transitionIndex = -1
            transitionChar = '\u0000'
            transitionStartedAt = 0L
        }
        val animating = transitionKind != 0 && progress < 1f

        val top = 2f * density
        val bottom = height - 2f * density
        val count = guard.buffer.length
        // 字符数标签略微放大，保持与密码字符和右侧图标的视觉层级协调。
        small.textSize = 13f * density
        small.color = candidateTextColor
        small.textAlign = Paint.Align.LEFT
        canvas.drawText(if (count == 0) "密码" else "$count 位", 14f * density, height / 2f + 4f * density, small)

        // 四个图标从右往左等距排列；文字只截止在骰子左侧 6dp。
        val centers = iconCenters(width, density)
        val iconSize = 16f * density
        val textStart = 64f * density
        val textEnd = centers.dice - iconSize / 2f - 6f * density
        val available = max(0f, textEnd - textStart)
        text.textSize = 18f * density
        val cell = text.measureText("M") + 2f * density
        val cursor = guard.cursor.coerceIn(0, count)
        val shift = max(0f, cursor * cell - available + cell)
        val baseline = height / 2f - (text.ascent() + text.descent()) / 2f
        val clip = canvas.save()
        canvas.clipRect(textStart, top, textEnd, bottom)

        for (i in 0 until count) {
            val baseX = textStart + i * cell + cell / 2f - shift
            val x = when {
                animating && transitionKind == 1 && i > transitionIndex ->
                    baseX - (1f - progress) * cell
                animating && transitionKind == -1 && i >= transitionIndex ->
                    baseX + (1f - progress) * cell
                else -> baseX
            }
            val visible = when (mode) {
                Mode.SHOW -> true
                Mode.LAST_ONLY -> i == count - 1
                Mode.HIDE -> false
            }
            if (visible) {
                val ch = guard.buffer.charAt(i)
                val baseColor = characterColor(ch)
                val hsv = FloatArray(3)
                Color.colorToHSV(baseColor, hsv)
                val topColor: Int
                val bottomColor: Int
                if (ch.isLetter()) {
                    // 字母使用黑灰到纯黑的纵向渐变；数字蓝色、符号橙色保持原方案。
                    topColor = 0xFF555555.toInt()
                    bottomColor = 0xFF000000.toInt()
                } else {
                    topColor = Color.HSVToColor(255, floatArrayOf(hsv[0], (hsv[1] * 0.78f).coerceIn(0f, 1f), (hsv[2] * 1.22f).coerceIn(0f, 1f)))
                    bottomColor = Color.HSVToColor(255, floatArrayOf(hsv[0], (hsv[1] * 1.08f).coerceIn(0f, 1f), (hsv[2] * 0.72f).coerceIn(0f, 1f)))
                }
                val y = baseline - if (animating && transitionKind == 1 && i == transitionIndex)
                    (1f - progress) * 7f * density else 0f
                text.shader = android.graphics.LinearGradient(x, y - 10f * density, x, y + 10f * density,
                    topColor, bottomColor, android.graphics.Shader.TileMode.CLAMP)
                text.alpha = if (animating && transitionKind == 1 && i == transitionIndex)
                    (255f * progress).toInt().coerceIn(0, 255) else 255
                val scale = if (animating && transitionKind == 1 && i == transitionIndex)
                    0.88f + 0.12f * progress else 1f
                val save = canvas.save()
                canvas.scale(scale, scale, x, y)
                canvas.drawText(charArrayOf(ch), 0, 1, x, y, text)
                canvas.restoreToCount(save)
                text.alpha = 255
                text.shader = null
                if (ch in confusing) {
                    line.color = 0xFF8A6A55.toInt()
                    canvas.drawLine(x - cell * .32f, y + 3f * density, x + cell * .32f, y + 3f * density, line)
                }
            } else {
                text.color = 0xFF5A3420.toInt()
                text.alpha = if (animating && transitionKind == 1 && i == transitionIndex)
                    (255f * progress).toInt().coerceIn(0, 255) else 255
                canvas.drawCircle(x, height / 2f, 3.5f * density, text)
                text.alpha = 255
            }
        }

        if (animating && transitionKind == -1 && transitionIndex >= 0 && mode == Mode.SHOW) {
            val x = textStart + transitionIndex * cell + cell / 2f - shift
            text.color = characterColor(transitionChar)
            text.alpha = (255f * (1f - progress)).toInt().coerceIn(0, 255)
            canvas.drawText(charArrayOf(transitionChar), 0, 1, x, baseline - progress * 7f * density, text)
            text.alpha = 255
        } else if (animating && transitionKind == 2 && transitionIndex >= 0 && mode == Mode.SHOW) {
            val x = textStart + transitionIndex * cell + cell / 2f - shift
            text.color = when {
                transitionChar.isDigit() -> 0xFF1565C0.toInt()
                transitionChar.isLetter() -> 0xFF5A3420.toInt()
                else -> 0xFFD84315.toInt()
            }
            text.alpha = (255f * (1f - progress)).toInt().coerceIn(0, 255)
            canvas.drawText(charArrayOf(transitionChar), 0, 1, x, baseline, text)
            text.alpha = 255
        }

        val caretX = textStart + cursor * cell - shift
        line.color = 0xFF2E9E4F.toInt()
        line.strokeWidth = 1.5f * density
        canvas.drawLine(caretX, height / 2f - 11f * density, caretX, height / 2f + 11f * density, line)
        canvas.restoreToCount(clip)

        val cy = height / 2f
        val blinkCycle = (SystemClock.uptimeMillis() % 3600L).toFloat() / 3600f
        val blink = if (blinkCycle in 0.78f..0.84f) {
            val t = (blinkCycle - 0.78f) / 0.06f
            if (t < 0.5f) 1f - t * 1.9f else (t - 0.5f) * 1.9f
        } else 1f
        val tile = 16f * density
        drawRaisedTile(canvas, centers.eye, cy, tile, density, candidateTextColor) { c, body, paint ->
            val save = c.save()
            c.scale(1f, blink.coerceIn(0.08f, 1f), body.centerX(), body.centerY())
            drawEyeGlyph(c, body, paint, density, mode != Mode.HIDE)
            c.restoreToCount(save)
        }
        drawRaisedTile(canvas, centers.copy, cy, tile, density, candidateTextColor) { c, body, paint ->
            drawCopyGlyph(c, body, paint, density)
        }
        drawRaisedTile(canvas, centers.clipboard, cy, tile, density, candidateTextColor) { c, body, paint ->
            drawClipboardGlyph(c, body, paint, density)
        }
        drawRaisedTile(canvas, centers.dice, cy, tile, density, candidateTextColor) { c, body, paint ->
            drawDiceGlyph(c, body, paint, density)
        }

        if (mode == Mode.LAST_ONLY) {
            small.textAlign = Paint.Align.CENTER
            canvas.drawText("1", centers.eye, cy + 17f * density, small)
            small.textAlign = Paint.Align.LEFT
        }
        if (mode == Mode.LAST_ONLY) {
            small.textAlign = Paint.Align.CENTER
            canvas.drawText("1", centers.eye, cy + 17f * density, small)
            small.textAlign = Paint.Align.LEFT
        }
        return animating || blink < 0.99f
    }
}
