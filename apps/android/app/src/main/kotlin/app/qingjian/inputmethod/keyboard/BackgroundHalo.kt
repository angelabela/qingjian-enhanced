package app.qingjian.inputmethod.keyboard

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.os.SystemClock

/**
 * 按键下方的背景光晕层。只绘制径向渐变，不使用 BlurMaskFilter，
 * 由 KeyboardView 在键帽绘制之前调用。
 */
internal class BackgroundHalo(private val dp: Float) {
    private data class Glow(val cx: Float, val cy: Float, val startTime: Long)

    private val glows = ArrayList<Glow>(12)
    private var currentColor = 0xFF6FB8FF.toInt()
    var color: Int
        get() = currentColor
        set(value) {
            if (currentColor != value) {
                currentColor = value
                haloShader = null
            }
        }

    val duration = 400L
    val radius = 100f * dp
    private val maxCount = 12
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private var haloShader: RadialGradient? = null

    private fun ensureShader(): RadialGradient {
        haloShader?.let { return it }
        val rgb = color and 0x00FFFFFF
        return RadialGradient(
            0f, 0f, 1f,
            intArrayOf(
                0xB0000000.toInt() or rgb,
                0x50000000 or rgb,
                rgb,
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        ).also { haloShader = it }
    }

    fun trigger(x: Float, y: Float) {
        if (glows.size >= maxCount) glows.removeAt(0)
        glows.add(Glow(x, y, SystemClock.uptimeMillis()))
    }

    fun draw(canvas: Canvas, now: Long = SystemClock.uptimeMillis()) {
        if (glows.isEmpty()) return
        val shader = ensureShader()
        for (glow in glows) {
            val t = ((now - glow.startTime) / duration.toFloat()).coerceIn(0f, 1f)
            if (t >= 1f) continue
            val ease = 1f - (1f - t) * (1f - t)
            val r = radius * (0.45f + 0.55f * ease)
            matrix.setScale(r, r)
            matrix.postTranslate(glow.cx, glow.cy)
            shader.setLocalMatrix(matrix)
            paint.shader = shader
            paint.alpha = (255f * (1f - t) * (1f - t)).toInt()
            canvas.drawCircle(glow.cx, glow.cy, r, paint)
        }
        paint.shader = null
        paint.alpha = 255
    }

    fun getDirtyRect(out: Rect, now: Long = SystemClock.uptimeMillis()): Boolean {
        var has = false
        for (glow in glows) {
            if (now - glow.startTime >= duration) continue
            val r = radius.toInt() + 2
            val left = glow.cx.toInt() - r
            val top = glow.cy.toInt() - r
            val right = glow.cx.toInt() + r
            val bottom = glow.cy.toInt() + r
            if (!has) {
                out.set(left, top, right, bottom)
                has = true
            } else {
                out.union(left, top, right, bottom)
            }
        }
        return has
    }

    fun cleanup(now: Long = SystemClock.uptimeMillis()): Boolean {
        val iterator = glows.iterator()
        while (iterator.hasNext()) {
            if (now - iterator.next().startTime >= duration) iterator.remove()
        }
        return glows.isNotEmpty()
    }

    fun clear() {
        glows.clear()
        paint.shader = null
        paint.alpha = 255
    }
}
