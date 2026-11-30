package app.qingjian.inputmethod.candidates

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader

/** Layered frosted-glass capsule. Geometry remains owned by SlidingPill. */
internal class GlassCapsule(private val dp: (Float) -> Float) {
    /** Theme tint with alpha already applied; zero disables tint. */
    var tint: Int = 0
    var backdrop: ((Canvas, RectF) -> Unit)? = null
    var bodyAlpha: Int = 255

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x55000000
        maskFilter = BlurMaskFilter(dp(7f), BlurMaskFilter.Blur.NORMAL)
    }
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(5f)
        color = 0x55FFFFFF
        maskFilter = BlurMaskFilter(dp(4f), BlurMaskFilter.Blur.NORMAL)
    }
    private val hiPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val causticPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val path = Path()
    private val tmp = RectF()
    private var keyTop = Float.NaN
    private var keyHeight = Float.NaN

    private fun ensureShaders(top: Float, height: Float) {
        if (top == keyTop && height == keyHeight) return
        keyTop = top
        keyHeight = height
        val bottom = top + height
        bodyPaint.shader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(0x48FFFFFF, 0x1CFFFFFF, 0x2EFFFFFF),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        hiPaint.shader = LinearGradient(
            0f, top + dp(2f), 0f, top + height * 0.48f,
            0x88FFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP,
        )
        causticPaint.shader = LinearGradient(
            0f, bottom - dp(2f), 0f, bottom - height * 0.30f,
            0x55FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP,
        )
        rimPaint.shader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(0xDDFFFFFF.toInt(), 0x33FFFFFF, 0x77FFFFFF),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
    }

    fun draw(canvas: Canvas, r: RectF) {
        val h = r.height()
        if (h <= 0f || r.width() <= 0f) return
        val radius = h / 2f
        ensureShaders(r.top, h)
        path.reset()
        path.addRoundRect(r, radius, radius, Path.Direction.CW)

        canvas.save()
        if (android.os.Build.VERSION.SDK_INT >= 26) canvas.clipOutPath(path)
        else canvas.clipPath(path, android.graphics.Region.Op.DIFFERENCE)
        canvas.drawRoundRect(r.left, r.top + dp(3f), r.right, r.bottom + dp(3f), radius, radius, shadowPaint)
        canvas.restore()

        canvas.save()
        canvas.clipPath(path)
        backdrop?.invoke(canvas, r)
        if (tint != 0) {
            tintPaint.color = tint
            canvas.drawRoundRect(r, radius, radius, tintPaint)
        }
        bodyPaint.alpha = bodyAlpha.coerceIn(0, 255)
        canvas.drawRoundRect(r, radius, radius, bodyPaint)
        canvas.drawRoundRect(r, radius, radius, glowPaint)

        tmp.set(r.left + h * 0.30f, r.top + dp(2f), r.right - h * 0.30f, r.top + h * 0.48f)
        if (tmp.width() > dp(6f)) canvas.drawRoundRect(tmp, tmp.height() / 2f, tmp.height() / 2f, hiPaint)

        tmp.set(r.left + h * 0.45f, r.bottom - h * 0.30f, r.right - h * 0.45f, r.bottom - dp(2f))
        if (tmp.width() > dp(6f)) canvas.drawRoundRect(tmp, tmp.height() / 2f, tmp.height() / 2f, causticPaint)
        canvas.restore()

        val half = rimPaint.strokeWidth / 2f
        tmp.set(r.left + half, r.top + half, r.right - half, r.bottom - half)
        canvas.drawRoundRect(tmp, radius - half, radius - half, rimPaint)
    }
}
