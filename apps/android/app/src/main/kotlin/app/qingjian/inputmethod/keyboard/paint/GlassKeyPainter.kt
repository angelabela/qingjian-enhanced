package app.qingjian.inputmethod.keyboard.paint

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader

/** 玻璃键帽：染色玻璃体、顶部反光、折射描边、柔和投影与按压中心透光。 */
class GlassKeyPainter(private val density: Float) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private val r = RectF()

    private fun vertical(colors: IntArray, stops: FloatArray) =
        LinearGradient(0f, 0f, 0f, 1f, colors, stops, Shader.TileMode.CLAMP)

    private val body = vertical(
        intArrayOf(0x55FFFFFF, 0x1EFFFFFF, 0x12FFFFFF, 0x36FFFFFF),
        floatArrayOf(0f, 0.45f, 0.75f, 1f))
    private val gloss = vertical(
        intArrayOf(0x70FFFFFF, 0x08FFFFFF), floatArrayOf(0f, 1f))
    private val rim = vertical(
        intArrayOf(0xE6FFFFFF.toInt(), 0x24FFFFFF, 0x80FFFFFF.toInt()),
        floatArrayOf(0f, 0.55f, 1f))
    private val glow = RadialGradient(
        0f, 0f, 1f, Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP)

    /**
     * @param tint 键的自定义背景色
     * @param press 0 弹起，1 按到底
     * @param alpha 键背景不透明度 0~1
     */
    fun draw(canvas: Canvas, bounds: RectF, tint: Int, press: Float, alpha: Float = 1f) {
        val opacity = alpha.coerceIn(0f, 1f)
        val p = press.coerceIn(0f, 1f)
        val radius = 10f * density

        canvas.save()
        val scale = 1f - 0.05f * p
        canvas.scale(scale, scale, bounds.centerX(), bounds.centerY())

        paint.shader = null
        paint.style = Paint.Style.FILL

        // 柔和投影，按下时收浅。
        paint.color = argb(0x16 * (1f - 0.6f * p) * opacity, Color.BLACK)
        for (i in 1..3) {
            r.set(bounds)
            r.offset(0f, i * density)
            canvas.drawRoundRect(r, radius, radius, paint)
        }

        // 染色玻璃体与纵向透光层。
        paint.color = argb((60 + 50 * p) * opacity, tint)
        canvas.drawRoundRect(bounds, radius, radius, paint)
        shaded(canvas, body, bounds, bounds.top, bounds.height(), radius, opacity)

        // 顶部反光。
        r.set(bounds.left + 3 * density, bounds.top + 2 * density,
            bounds.right - 3 * density, bounds.top + bounds.height() * 0.42f)
        shaded(canvas, gloss, r, r.top, r.height(), radius * 0.7f, opacity)

        // 按下时从键帽中心向外透出柔光。
        if (p > 0.01f) {
            matrix.setScale(bounds.width() * 0.75f, bounds.height() * 0.75f)
            matrix.postTranslate(bounds.centerX(), bounds.centerY())
            glow.setLocalMatrix(matrix)
            paint.color = argb(120 * p * opacity, Color.WHITE)
            paint.shader = glow
            canvas.drawRoundRect(bounds, radius, radius, paint)
            paint.shader = null
        }

        // 折射描边：顶部最亮，向侧边与底部渐隐。
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.1f * density
        r.set(bounds)
        r.inset(0.6f * density, 0.6f * density)
        shaded(canvas, rim, r, r.top, r.height(), radius, opacity)

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.clearShadowLayer()
        canvas.restore()
    }

    private fun shaded(
        canvas: Canvas, shader: Shader, rect: RectF,
        top: Float, height: Float, radius: Float, alpha: Float
    ) {
        if (rect.isEmpty || height <= 0f) return
        matrix.setScale(1f, height)
        matrix.postTranslate(0f, top)
        shader.setLocalMatrix(matrix)
        paint.color = argb(255f * alpha, Color.WHITE)
        paint.shader = shader
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
    }

    private fun argb(a: Float, c: Int) =
        Color.argb(a.toInt().coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))
}
