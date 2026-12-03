package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.exp

/**
 * 拼音提示栏逐字符淡入淡出。
 * 前缀保持原位；新增字符从下方淡入；删除或改写的尾部向上淡出。
 */
internal class PinyinHintFader(
    private val dp: (Float) -> Float,
    private val invalidate: () -> Unit,
) {
    var rate = 22f

    private class Glyph(val ch: Char) {
        var alpha = 0f
        var targetAlpha = 1f
        var dy = 0f
        var targetDy = 0f
        var prefix = ""
        var x = 0f
        var xReady = true
    }

    private val live = ArrayList<Glyph>()
    private val dying = ArrayList<Glyph>()
    private var target = ""
    private var last = 0L
    private val one = CharArray(1)

    val hasPending: Boolean get() = live.isNotEmpty() || dying.isNotEmpty()

    fun set(text: String) {
        if (text == target) return
        var prefixLength = 0
        val common = minOf(target.length, text.length)
        while (prefixLength < common && target[prefixLength] == text[prefixLength]) prefixLength++

        for (index in live.size - 1 downTo prefixLength) {
            val glyph = live.removeAt(index)
            glyph.prefix = target.substring(0, index)
            glyph.xReady = false
            glyph.targetAlpha = 0f
            glyph.targetDy = -dp(3f)
            dying.add(glyph)
        }
        for (index in prefixLength until text.length) {
            live.add(Glyph(text[index]).apply {
                alpha = 0f
                targetAlpha = 1f
                dy = dp(3f)
                targetDy = 0f
            })
        }
        target = text
        while (dying.size > 64) dying.removeAt(0)
        invalidate()
    }

    fun draw(canvas: Canvas, x: Float, baselineY: Float, paint: Paint) {
        val now = System.nanoTime()
        val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.05f)
        last = now
        val fraction = 1f - exp(-rate * dt)
        var active = false
        live.forEach { active = step(it, fraction) || active }
        dying.forEach { active = step(it, fraction) || active }
        dying.removeAll { it.alpha < 0.02f }

        val oldAlign = paint.textAlign
        val oldAlpha = paint.alpha
        paint.textAlign = Paint.Align.LEFT
        for (glyph in dying) {
            if (!glyph.xReady) {
                glyph.x = paint.measureText(glyph.prefix)
                glyph.xReady = true
            }
            drawGlyph(canvas, glyph, x + glyph.x, baselineY, paint, oldAlpha)
        }
        for (index in live.indices) {
            val glyph = live[index]
            val glyphX = x + paint.measureText(target, 0, index)
            drawGlyph(canvas, glyph, glyphX, baselineY, paint, oldAlpha)
        }
        paint.alpha = oldAlpha
        paint.textAlign = oldAlign
        if (active) invalidate() else last = 0L
    }

    private fun step(glyph: Glyph, fraction: Float): Boolean {
        glyph.alpha += (glyph.targetAlpha - glyph.alpha) * fraction
        glyph.dy += (glyph.targetDy - glyph.dy) * fraction
        return abs(glyph.targetAlpha - glyph.alpha) > 0.01f ||
            abs(glyph.targetDy - glyph.dy) > 0.05f
    }

    private fun drawGlyph(canvas: Canvas, glyph: Glyph, x: Float, baseline: Float, paint: Paint, baseAlpha: Int) {
        paint.alpha = (baseAlpha * glyph.alpha.coerceIn(0f, 1f)).toInt()
        one[0] = glyph.ch
        canvas.drawText(one, 0, 1, x, baseline + glyph.dy, paint)
    }
}
