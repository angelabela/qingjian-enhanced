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


    private fun drawDiceIcon(canvas: Canvas, cx: Float, cy: Float, density: Float, accent: Int) {
        val s = 15f * density
        val r = 3.6f * density
        val body = RectF(cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f)
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66000000
            maskFilter = BlurMaskFilter(2.2f * density, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawRoundRect(body.left + 1.2f * density, body.top + 1.6f * density,
            body.right + 1.2f * density, body.bottom + 1.6f * density, r, r, shadow)
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(body.left, body.top, body.right, body.bottom,
                intArrayOf(ColorUtilsBlend(accent, Color.WHITE, 0.55f), accent,
                    ColorUtilsBlend(accent, Color.BLACK, 0.35f)), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(body, r, r, bodyPaint)
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.1f * density
            shader = LinearGradient(body.left, body.top, body.right, body.bottom,
                intArrayOf(0x88FFFFFF.toInt(), 0x22000000), null, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(body, r, r, edge)
        val gloss = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(body.left, body.top, body.left, body.top + s * 0.45f,
                intArrayOf(0x55FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        }
        canvas.drawRoundRect(RectF(body.left + density, body.top + density,
            body.right - density, body.top + s * 0.42f), r * 0.7f, r * 0.7f, gloss)
        val dotR = 1.35f * density
        val inset = 3.8f * density
        val dots = floatArrayOf(body.left + inset, body.top + inset,
            body.right - inset, body.top + inset, body.centerX(), body.centerY(),
            body.left + inset, body.bottom - inset, body.right - inset, body.bottom - inset)
        val dotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtilsBlend(Color.BLACK, accent, 0.15f); alpha = 200
        }
        val dotHi = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
        for (i in 0 until 5) {
            val dx = dots[i * 2]; val dy = dots[i * 2 + 1]
            canvas.drawCircle(dx, dy, dotR, dotFill)
            canvas.drawCircle(dx - dotR * 0.25f, dy - dotR * 0.3f, dotR * 0.35f, dotHi)
        }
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

        // 右侧依次预留复制与显隐图标；密码文字不会滑入两个按钮的触摸区域。
        val eyeLane = 145f * density
        val textStart = 64f * density
        val textEnd = width - eyeLane - 87f * density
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

        val cx = width - 29f * density
        val cy = height / 2f
        val eyeSize = 22f * density
        val eyeLayerPad = eyeSize * 0.72f
        val blinkCycle = (SystemClock.uptimeMillis() % 3600L).toFloat() / 3600f
        val blink = if (blinkCycle in 0.78f..0.84f) {
            val t = (blinkCycle - 0.78f) / 0.06f
            if (t < 0.5f) 1f - t * 1.9f else (t - 0.5f) * 1.9f
        } else 1f
        val eyeLayer = canvas.saveLayer(cx - eyeLayerPad, cy - eyeLayerPad, cx + eyeLayerPad, cy + eyeLayerPad, null)
        val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = candidateTextColor
            style = Paint.Style.STROKE
            strokeWidth = 1.9f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val eyePath = android.graphics.Path().apply {
            moveTo(cx - 10f * density, cy)
            cubicTo(cx - 5.5f * density, cy - 7f * density, cx + 5.5f * density, cy - 7f * density, cx + 10f * density, cy)
            cubicTo(cx + 5.5f * density, cy + 7f * density, cx - 5.5f * density, cy + 7f * density, cx - 10f * density, cy)
            close()
        }
        val eyeSave = canvas.save()
        canvas.scale(1f, blink.coerceIn(0.08f, 1f), cx, cy)
        canvas.drawPath(eyePath, eyePaint)
        if (mode != Mode.HIDE) {
            eyePaint.style = Paint.Style.FILL
            canvas.drawCircle(cx, cy, 3f * density, eyePaint)
            canvas.drawCircle(cx, cy, 1.15f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        } else {
            eyePaint.style = Paint.Style.STROKE
            canvas.drawLine(cx - 8f * density, cy + 8f * density, cx + 8f * density, cy - 8f * density, eyePaint)
        }
        canvas.restoreToCount(eyeSave)
        val eyeTop = ColorUtilsBlend(candidateTextColor, Color.WHITE, 0.30f)
        val eyeBottom = ColorUtilsBlend(candidateTextColor, Color.BLACK, 0.24f)
        val gradientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
            shader = android.graphics.LinearGradient(cx, cy - 11f * density, cx, cy + 11f * density,
                intArrayOf(eyeTop, candidateTextColor, eyeBottom), floatArrayOf(0f, 0.48f, 1f), android.graphics.Shader.TileMode.CLAMP)
        }
        canvas.drawRect(cx - eyeLayerPad, cy - eyeLayerPad, cx + eyeLayerPad, cy + eyeLayerPad, gradientPaint)
        canvas.restoreToCount(eyeLayer)

        // 复制/随机/剪贴板图标共用线条渐变 Paint。
        val copyCx = width - 72f * density
        val copyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.9f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            shader = android.graphics.LinearGradient(
                copyCx, cy - 13f * density, copyCx, cy + 13f * density,
                intArrayOf(eyeTop, candidateTextColor, eyeBottom),
                floatArrayOf(0f, 0.48f, 1f), android.graphics.Shader.TileMode.CLAMP,
            )
        }
        // 立体圆角色子：短按生成 / 长按打开参数层。
        val diceCx = width - 160f * density
        drawDiceIcon(canvas, diceCx, cy, density, candidateTextColor)

        // 复制图标与眼睛使用相同线宽、圆角和纵向渐变，位置在显隐图标左侧。
        val copyWidth = 10f * density
        val copyHeight = 12f * density
        val rear = RectF(
            copyCx - copyWidth * 0.30f, cy - copyHeight * 0.62f,
            copyCx + copyWidth * 0.70f, cy + copyHeight * 0.38f,
        )
        val front = RectF(
            copyCx - copyWidth * 0.70f, cy - copyHeight * 0.38f,
            copyCx + copyWidth * 0.30f, cy + copyHeight * 0.62f,
        )
        canvas.drawRoundRect(rear, 2f * density, 2f * density, copyPaint)
        canvas.drawRoundRect(front, 2f * density, 2f * density, copyPaint)

        // 剪贴板入口：与眼睛/复制图标共用同一线宽、圆角和纵向渐变。
        val clipboardCx = width - 116f * density
        val clipboardWidth = 13f * density
        val clipboardHeight = 16f * density
        val clipboardRect = RectF(
            clipboardCx - clipboardWidth / 2f, cy - clipboardHeight / 2f + 1f * density,
            clipboardCx + clipboardWidth / 2f, cy + clipboardHeight / 2f + 1f * density,
        )
        canvas.drawRoundRect(clipboardRect, 2.2f * density, 2.2f * density, copyPaint)
        val clipTop = RectF(
            clipboardCx - 4f * density, clipboardRect.top - 2.2f * density,
            clipboardCx + 4f * density, clipboardRect.top + 3f * density,
        )
        canvas.drawRoundRect(clipTop, 1.8f * density, 1.8f * density, copyPaint)
        canvas.drawLine(
            clipboardCx - 3.5f * density, cy - 1f * density,
            clipboardCx + 3.5f * density, cy - 1f * density, copyPaint,
        )
        canvas.drawLine(
            clipboardCx - 3.5f * density, cy + 3f * density,
            clipboardCx + 3.5f * density, cy + 3f * density, copyPaint,
        )
        if (mode == Mode.LAST_ONLY) {
            small.textAlign = Paint.Align.CENTER
            canvas.drawText("1", cx, cy + 17f * density, small)
            small.textAlign = Paint.Align.LEFT
        }
        if (mode == Mode.LAST_ONLY) {
            small.textAlign = Paint.Align.CENTER
            canvas.drawText("1", cx, cy + 17f * density, small)
            small.textAlign = Paint.Align.LEFT
        }
        return animating || blink < 0.99f
    }
}
