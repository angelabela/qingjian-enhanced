package app.qingjian.inputmethod.candidates

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Region
import android.os.Build

/** Refractive glass capsule: sampled backdrop, translucent body, chromatic rim and moving specular reflections. */
internal class GlassCapsule(private val dp: (Float) -> Float) {
    var tint: Int = 0
    var backdrop: ((Canvas, RectF) -> Unit)? = null
    var bodyAlpha: Int = 104

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x44000000
        maskFilter = BlurMaskFilter(dp(8f), BlurMaskFilter.Blur.NORMAL)
    }
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(4f)
        color = 0x22FFFFFF
        maskFilter = BlurMaskFilter(dp(4f), BlurMaskFilter.Blur.NORMAL)
    }
    private val hiPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val causticPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val dispersionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.65f)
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
            intArrayOf(0x48FFFFFF, 0x20FFFFFF, 0x3AFFFFFF),
            floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP,
        )
        hiPaint.shader = LinearGradient(
            0f, top + dp(1f), 0f, top + height * 0.58f,
            intArrayOf(0xD8FFFFFF.toInt(), 0x42FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.28f, 1f), Shader.TileMode.CLAMP,
        )
        causticPaint.shader = LinearGradient(
            0f, bottom - dp(1f), 0f, bottom - height * 0.42f,
            intArrayOf(0x88FFFFFF.toInt(), 0x2AFFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
        )
        rimPaint.shader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(0xF0FFFFFF.toInt(), 0x58FFFFFF, 0xB0FFFFFF.toInt()),
            floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP,
        )
        dispersionPaint.shader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(0x88B8E7FF.toInt(), 0x00FFFFFF, 0x88FFD6EE.toInt()),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
    }

    private fun capsulePath(r: RectF): Float {
        val radius = r.height() / 2f
        path.reset()
        path.addRoundRect(r, radius, radius, Path.Direction.CW)
        return radius
    }

    /** Draws the refracted backdrop and translucent glass volume, leaving the foreground glyph visible. */
    fun drawBase(canvas: Canvas, r: RectF) {
        val h = r.height()
        if (h <= 0f || r.width() <= 0f) return
        val radius = capsulePath(r)
        ensureShaders(r.top, h)
        canvas.save()
        if (Build.VERSION.SDK_INT >= 26) canvas.clipOutPath(path) else canvas.clipPath(path, Region.Op.DIFFERENCE)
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
        canvas.restore()
    }

    /** Specular streaks and chromatic edge are drawn after the selected animated icon, like looking through glass. */
    fun drawOptics(canvas: Canvas, r: RectF, phase: Float = 0f) {
        val h = r.height()
        if (h <= 0f || r.width() <= 0f) return
        val radius = capsulePath(r)
        ensureShaders(r.top, h)
        canvas.save()
        canvas.clipPath(path)

        val sweepWidth = (r.width() * 0.34f).coerceAtLeast(dp(12f))
        val sweepX = r.left - sweepWidth + (r.width() + sweepWidth * 2f) * phase
        tmp.set(sweepX, r.top + dp(2f), sweepX + sweepWidth, r.bottom - dp(2f))
        val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                tmp.left, 0f, tmp.right, 0f,
                intArrayOf(0x00FFFFFF, 0x36FFFFFF, 0x00FFFFFF),
                null, Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(tmp, radius, radius, sweepPaint)

        tmp.set(r.left + h * 0.28f, r.top + dp(1.5f), r.right - h * 0.28f, r.top + h * 0.44f)
        if (tmp.width() > dp(6f)) canvas.drawRoundRect(tmp, tmp.height() / 2f, tmp.height() / 2f, hiPaint)

        tmp.set(r.left + h * 0.34f, r.bottom - h * 0.34f, r.right - h * 0.34f, r.bottom - dp(1.5f))
        if (tmp.width() > dp(6f)) canvas.drawRoundRect(tmp, tmp.height() / 2f, tmp.height() / 2f, causticPaint)

        val half = rimPaint.strokeWidth / 2f
        tmp.set(r.left + half, r.top + half, r.right - half, r.bottom - half)
        canvas.drawRoundRect(tmp, radius - half, radius - half, rimPaint)
        val edge = dp(1.4f)
        tmp.set(r.left + edge, r.top + edge, r.right - edge, r.bottom - edge)
        canvas.drawRoundRect(tmp, radius - edge, radius - edge, dispersionPaint)
        canvas.restore()
    }

    fun draw(canvas: Canvas, r: RectF) {
        drawBase(canvas, r)
        drawOptics(canvas, r)
    }
}
