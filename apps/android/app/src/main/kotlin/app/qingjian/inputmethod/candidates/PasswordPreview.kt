package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import app.qingjian.inputmethod.service.PasswordGuard
import app.qingjian.inputmethod.service.SecurePasswordBuffer
import kotlin.math.max

/** Password preview painter reads the zeroable buffer directly; it never builds a plaintext String. */
internal class PasswordPreview {
    enum class Mode { SHOW, LAST_ONLY, HIDE }
    var mode = Mode.SHOW
        private set
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFF4E4.toInt() }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8B5E3C.toInt(); style = Paint.Style.STROKE; strokeWidth = 1.25f
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE; textAlign = Paint.Align.CENTER
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8A6A55.toInt(); textSize = 11f; typeface = Typeface.DEFAULT_BOLD
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f }
    private val confusing = "lI1O0o|"

    fun cycle() { mode = when (mode) { Mode.SHOW -> Mode.LAST_ONLY; Mode.LAST_ONLY -> Mode.HIDE; Mode.HIDE -> Mode.SHOW } }

    fun draw(canvas: Canvas, width: Float, height: Float, guard: PasswordGuard, density: Float) {
        val left = 4f * density
        val right = width - 4f * density
        val top = 2f * density
        val bottom = height - 2f * density
        val rect = RectF(left, top, right, bottom)
        bg.color = 0xFFFFF4E4.toInt()
        canvas.drawRoundRect(rect, height * .48f, height * .48f, bg)
        canvas.drawRoundRect(rect, height * .48f, height * .48f, border)

        small.textSize = 11f * density
        small.color = 0xFF8A6A55.toInt()
        val count = guard.buffer.length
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
            val x = textStart + i * cell + cell / 2f - shift
            if (x < textStart - cell || x > textEnd + cell) continue
            val ch = guard.buffer[i]
            val visible = when (mode) {
                Mode.SHOW -> true
                Mode.LAST_ONLY -> i == count - 1
                Mode.HIDE -> false
            }
            if (visible) {
                text.color = when {
                    ch.isDigit() -> 0xFF1565C0.toInt()
                    ch.isLetter() -> 0xFF5A3420.toInt()
                    else -> 0xFFD84315.toInt()
                }
                val chars = charArrayOf(ch)
                canvas.drawText(chars, 0, 1, x, baseline, text)
                if (ch in confusing) {
                    line.color = 0xFF8A6A55.toInt()
                    canvas.drawLine(x - cell * .32f, baseline + 3f * density, x + cell * .32f, baseline + 3f * density, line)
                }
            } else {
                text.color = 0xFF5A3420.toInt()
                canvas.drawCircle(x, height / 2f, 3.5f * density, text)
            }
        }
        val caretX = textStart + cursor * cell - shift
        line.color = 0xFF2E9E4F.toInt()
        line.strokeWidth = 1.5f * density
        canvas.drawLine(caretX, height / 2f - 11f * density, caretX, height / 2f + 11f * density, line)
        canvas.restoreToCount(clip)

        val cx = width - 29f * density
        val cy = height / 2f
        line.color = 0xFF5A3420.toInt()
        line.strokeWidth = 1.5f * density
        val ew = 9f * density
        val eh = if (mode == Mode.HIDE) 0f else 5f * density
        canvas.drawLine(cx - ew, cy, cx - ew / 2, cy - eh, line)
        canvas.drawLine(cx - ew / 2, cy - eh, cx + ew / 2, cy - eh, line)
        canvas.drawLine(cx + ew / 2, cy - eh, cx + ew, cy, line)
        canvas.drawLine(cx - ew, cy, cx - ew / 2, cy + eh, line)
        canvas.drawLine(cx - ew / 2, cy + eh, cx + ew / 2, cy + eh, line)
        canvas.drawLine(cx + ew / 2, cy + eh, cx + ew, cy, line)
        if (mode != Mode.HIDE) {
            text.color = 0xFF5A3420.toInt()
            canvas.drawCircle(cx, cy, 2.2f * density, text)
        }
        if (mode == Mode.LAST_ONLY) {
            small.textAlign = Paint.Align.CENTER
            canvas.drawText("1", cx, cy + 17f * density, small)
            small.textAlign = Paint.Align.LEFT
        }
    }
}
