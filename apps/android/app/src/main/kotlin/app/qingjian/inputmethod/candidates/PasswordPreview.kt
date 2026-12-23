package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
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

    // 视频/动态背景变化时，用背景亮度驱动颜色相位和明度一起变化；不只做亮暗翻转。
    // 颜色过渡以 260ms 平滑插值，避免背景视频帧变化时字符颜色突然跳变。
    private var lastBackgroundLuminance = Float.NaN
    private var colorTransitionFrom = 0.5f
    private var colorTransitionTo = 0.5f
    private var colorTransitionStartedAt = 0L
    private val colorTransitionDuration = 260L

    private fun animatedBackgroundLuminance(candidateTextColor: Int, backgroundLuminance: Float?): Float {
        val target = backgroundLuminance?.coerceIn(0f, 1f) ?: run {
            val c = candidateTextColor
            (0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)) / 255f
        }
        if (lastBackgroundLuminance.isNaN()) {
            lastBackgroundLuminance = target
            colorTransitionFrom = target
            colorTransitionTo = target
        } else if (kotlin.math.abs(target - lastBackgroundLuminance) > 0.025f) {
            val current = currentTransitionLuminance()
            colorTransitionFrom = current
            colorTransitionTo = target
            colorTransitionStartedAt = SystemClock.uptimeMillis()
            lastBackgroundLuminance = target
        }
        return currentTransitionLuminance()
    }

    private fun currentTransitionLuminance(): Float {
        if (colorTransitionStartedAt == 0L) return colorTransitionTo
        val progress = ((SystemClock.uptimeMillis() - colorTransitionStartedAt).toFloat() /
            colorTransitionDuration).coerceIn(0f, 1f)
        if (progress >= 1f) {
            colorTransitionStartedAt = 0L
            return colorTransitionTo
        }
        val eased = progress * progress * (3f - 2f * progress)
        return colorTransitionFrom + (colorTransitionTo - colorTransitionFrom) * eased
    }

    private fun semanticColor(base: Int, candidateTextColor: Int, backgroundLuminance: Float? = null): Int {
        val bg = animatedBackgroundLuminance(candidateTextColor, backgroundLuminance)
        val dark = bg < 0.48f
        val hsv = FloatArray(3)
        Color.colorToHSV(base, hsv)
        // 背景偏暗时各语义色往明亮冷/暖色方向偏移，浅背景时往深色方向偏移；
        // 保留数字蓝、字母棕、符号橙的语义，但让颜色主动避开背景的主亮度区间。
        val hueShift = if (dark) 24f + (0.48f - bg) * 28f else -18f - (bg - 0.48f) * 26f
        hsv[0] = (hsv[0] + hueShift).mod(360f)
        hsv[1] = if (dark) (hsv[1] * 0.88f + 0.16f).coerceIn(0.62f, 1f)
            else (hsv[1] * 0.90f + 0.12f).coerceIn(0.70f, 1f)
        hsv[2] = if (dark) (0.88f + (0.48f - bg) * 0.24f).coerceIn(0.88f, 1f)
            else (0.42f - (bg - 0.48f) * 0.22f).coerceIn(0.26f, 0.48f)
        return Color.HSVToColor(Color.alpha(base), hsv)
    }

    private fun characterColor(ch: Char, candidateTextColor: Int, backgroundLuminance: Float? = null): Int = when {
        ch.isDigit() -> semanticColor(0xFF1565C0.toInt(), candidateTextColor, backgroundLuminance)
        ch.isLetter() -> semanticColor(0xFF5A3420.toInt(), candidateTextColor, backgroundLuminance)
        else -> semanticColor(0xFFD84315.toInt(), candidateTextColor, backgroundLuminance)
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
        animatedBackgroundLuminance(candidateTextColor, backgroundLuminance)
        val now = SystemClock.uptimeMillis()
        val progress = if (transitionStartedAt == 0L || transitionKind == 0) 1f
            else ((now - transitionStartedAt).toFloat() / transitionDuration).coerceIn(0f, 1f)
        if (progress >= 1f && transitionKind != 0) {
            transitionKind = 0
            transitionIndex = -1
            transitionChar = '\u0000'
            transitionStartedAt = 0L
        }
        val animating = (transitionKind != 0 && progress < 1f) || colorTransitionStartedAt != 0L

        val top = 2f * density
        val bottom = height - 2f * density
        val count = guard.buffer.length
        small.textSize = 11f * density
        small.color = candidateTextColor
        small.textAlign = Paint.Align.LEFT
        canvas.drawText(if (count == 0) "密码" else "$count 位", 14f * density, height / 2f + 4f * density, small)

        val eyeLane = 58f * density
        val textStart = 64f * density
        val textEnd = width - eyeLane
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
                text.color = characterColor(ch, candidateTextColor, backgroundLuminance)
                text.alpha = if (animating && transitionKind == 1 && i == transitionIndex)
                    (255f * progress).toInt().coerceIn(0, 255) else 255
                val y = baseline - if (animating && transitionKind == 1 && i == transitionIndex)
                    (1f - progress) * 7f * density else 0f
                val scale = if (animating && transitionKind == 1 && i == transitionIndex)
                    0.88f + 0.12f * progress else 1f
                val save = canvas.save()
                canvas.scale(scale, scale, x, y)
                canvas.drawText(charArrayOf(ch), 0, 1, x, y, text)
                canvas.restoreToCount(save)
                text.alpha = 255
                if (ch in confusing) {
                    line.color = semanticColor(0xFF8A6A55.toInt(), candidateTextColor, backgroundLuminance)
                    canvas.drawLine(x - cell * .32f, y + 3f * density, x + cell * .32f, y + 3f * density, line)
                }
            } else {
                text.color = semanticColor(0xFF5A3420.toInt(), candidateTextColor, backgroundLuminance)
                text.alpha = if (animating && transitionKind == 1 && i == transitionIndex)
                    (255f * progress).toInt().coerceIn(0, 255) else 255
                canvas.drawCircle(x, height / 2f, 3.5f * density, text)
                text.alpha = 255
            }
        }

        if (animating && transitionKind == -1 && transitionIndex >= 0 && mode == Mode.SHOW) {
            val x = textStart + transitionIndex * cell + cell / 2f - shift
            text.color = characterColor(transitionChar, candidateTextColor, backgroundLuminance)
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
        canvas.drawPath(eyePath, eyePaint)
        if (mode != Mode.HIDE) {
            eyePaint.style = Paint.Style.FILL
            canvas.drawCircle(cx, cy, 3f * density, eyePaint)
            canvas.drawCircle(cx, cy, 1.15f * density, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        } else {
            eyePaint.style = Paint.Style.STROKE
            canvas.drawLine(cx - 8f * density, cy + 8f * density, cx + 8f * density, cy - 8f * density, eyePaint)
        }
        val eyeTop = ColorUtilsBlend(candidateTextColor, Color.WHITE, 0.30f)
        val eyeBottom = ColorUtilsBlend(candidateTextColor, Color.BLACK, 0.24f)
        val gradientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
            shader = android.graphics.LinearGradient(cx, cy - 11f * density, cx, cy + 11f * density,
                intArrayOf(eyeTop, candidateTextColor, eyeBottom), floatArrayOf(0f, 0.48f, 1f), android.graphics.Shader.TileMode.CLAMP)
        }
        canvas.drawRect(cx - eyeLayerPad, cy - eyeLayerPad, cx + eyeLayerPad, cy + eyeLayerPad, gradientPaint)
        canvas.restoreToCount(eyeLayer)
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
        return animating
    }
}
