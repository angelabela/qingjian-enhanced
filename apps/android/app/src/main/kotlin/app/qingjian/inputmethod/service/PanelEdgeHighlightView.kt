package app.qingjian.inputmethod.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

/** Lightweight, non-interactive perimeter material overlay for the IME surface. */
internal class PanelEdgeHighlightView(context: Context) : View(context) {
    private val prefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val bounds = RectF()
    private fun dp(value: Float) = value * density
    init { isClickable = false; isFocusable = false; setWillNotDraw(false) }
    fun refresh() = invalidate()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!prefs.getBoolean("panel_edge_highlight_enabled", true) || width <= 0 || height <= 0) return
        val intensity = prefs.getInt("panel_edge_highlight_intensity", 55).coerceIn(0, 100) / 100f
        val bevel = prefs.getInt("panel_edge_highlight_bevel", 4).coerceIn(0, 8).toFloat()
        val glow = prefs.getInt("panel_edge_highlight_glow", 35).coerceIn(0, 100) / 100f
        if (intensity <= 0f && glow <= 0f) return
        val color = when (prefs.getInt("panel_edge_highlight_color", 0).coerceIn(0, 2)) {
            1 -> Color.rgb(242, 249, 255)
            2 -> Color.rgb(132, 218, 255)
            else -> Color.rgb(224, 239, 255)
        }
        // 顶部高光做成可见的立体材质边，不再只是贴边的1px细线。
        val topBand = dp(3.5f + bevel * 0.55f)
        val topGlow = dp(9f + glow * 7f)
        paint.style = Paint.Style.FILL
        paint.shader = LinearGradient(0f, 0f, 0f, topBand + topGlow,
            intArrayOf(
                Color.argb((intensity * 210f).toInt().coerceIn(0, 210), 255, 255, 255),
                Color.argb((intensity * 115f).toInt().coerceIn(0, 115), Color.red(color), Color.green(color), Color.blue(color)),
                Color.argb((intensity * 24f).toInt().coerceIn(0, 24), Color.red(color), Color.green(color), Color.blue(color)),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.24f, 0.58f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, width.toFloat(), topBand + topGlow, paint)
        paint.shader = null
        paint.strokeWidth = dp(1.15f)
        paint.color = Color.argb((intensity * 235f).toInt().coerceIn(0, 235), 255, 255, 255)
        canvas.drawLine(dp(5f), dp(1f), width - dp(5f), dp(1f), paint)
        paint.strokeWidth = dp(1.8f + bevel * 0.18f)
        paint.color = Color.argb((intensity * 95f).toInt().coerceIn(0, 95), Color.red(color), Color.green(color), Color.blue(color))
        canvas.drawLine(dp(2f), topBand, width - dp(2f), topBand, paint)
        paint.strokeWidth = dp(1f)
        paint.color = Color.argb((intensity * 58f).toInt().coerceIn(0, 58), 8, 16, 28)
        canvas.drawLine(dp(1f), topBand + dp(1.5f), width - dp(1f), topBand + dp(1.5f), paint)
        // 侧边和底边保留原有立体边缘。
        val alpha = (intensity * 92f).toInt().coerceIn(0, 92)
        val radius = dp(26f)
        bounds.set(dp(1f), dp(1f), width - dp(1f), height - dp(1f))
        path.reset()
        path.moveTo(bounds.left + radius, bounds.top)
        path.lineTo(bounds.right - radius, bounds.top)
        path.quadTo(bounds.right, bounds.top, bounds.right, bounds.top + radius)
        path.lineTo(bounds.right, bounds.bottom)
        path.lineTo(bounds.left, bounds.bottom)
        path.lineTo(bounds.left, bounds.top + radius)
        path.quadTo(bounds.left, bounds.top, bounds.left + radius, bounds.top)
        path.close()
        if (glow > 0f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1.5f + bevel * 0.35f)
            paint.color = color
            paint.alpha = (glow * 45f).toInt()
            paint.maskFilter = android.graphics.BlurMaskFilter(dp(7f + glow * 5f), android.graphics.BlurMaskFilter.Blur.NORMAL)
            canvas.drawPath(path, paint)
            paint.maskFilter = null
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.1f + bevel * 0.18f)
        paint.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(),
            intArrayOf(Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color)),
                Color.argb((alpha * 0.18f).toInt(), Color.red(color), Color.green(color), Color.blue(color)),
                Color.argb((alpha * 0.62f).toInt(), 18, 30, 48)),
            floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP)
        canvas.drawPath(path, paint)
        paint.shader = null
        paint.strokeWidth = dp(0.8f)
        paint.color = Color.argb((alpha * 0.72f).toInt(), 255, 255, 255)
        canvas.drawLine(dp(18f), dp(1.7f), width - dp(18f), dp(1.7f), paint)
        paint.color = Color.argb((alpha * 0.30f).toInt(), 8, 16, 28)
        canvas.drawLine(dp(1f), height - dp(1.5f), width - dp(1f), height - dp(1.5f), paint)
        paint.style = Paint.Style.FILL
    }
}
