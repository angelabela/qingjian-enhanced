package app.qingjian.inputmethod.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View

/** Visible, non-interactive glass bevel overlay drawn along the IME surface perimeter. */
internal class PanelEdgeHighlightView(context: Context) : View(context) {
    private val prefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outer = RectF()
    private val inner = RectF()
    private fun dp(value: Float) = value * density
    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }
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
        val radius = dp(25f).coerceAtMost(height * 0.22f)
        // Keep the stroke inside the measured surface: the previous 1dp perimeter was
        // clipped/covered by window edges and became almost imperceptible on dark themes.
        outer.set(dp(2f), dp(2f), width - dp(2f), height - dp(2f))
        inner.set(dp(3.5f), dp(3.5f), width - dp(3.5f), height - dp(3.5f))
        val r = radius.coerceAtLeast(dp(8f))

        if (glow > 0f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2f + bevel * 0.45f)
            paint.color = color
            paint.alpha = (glow * 72f).toInt().coerceIn(0, 72)
            paint.maskFilter = android.graphics.BlurMaskFilter(dp(5f + glow * 7f), android.graphics.BlurMaskFilter.Blur.NORMAL)
            canvas.drawRoundRect(outer, r, r, paint)
            paint.maskFilter = null
        }

        // Broad, visible bevel: upper/left catch light, lower/right fall into a cool shadow.
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2f + bevel * 0.42f)
        paint.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(),
            intArrayOf(
                Color.argb((intensity * 210f).toInt(), Color.red(color), Color.green(color), Color.blue(color)),
                Color.argb((intensity * 105f).toInt(), Color.red(color), Color.green(color), Color.blue(color)),
                Color.argb((intensity * 155f).toInt(), 12, 22, 38),
            ), floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(outer, r, r, paint)
        paint.shader = null

        // Crisp inner rim and separate top specular highlight make the 3D edge readable
        // over both video and animated backgrounds without filling or dimming the panel.
        paint.strokeWidth = dp(1.15f)
        paint.color = Color.argb((intensity * 190f).toInt(), 255, 255, 255)
        canvas.drawRoundRect(inner, r - dp(1.5f), r - dp(1.5f), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.25f)
        paint.color = Color.argb((intensity * 230f).toInt(), 255, 255, 255)
        canvas.drawLine(dp(30f), dp(2.8f), width - dp(30f), dp(2.8f), paint)
        paint.color = Color.argb((intensity * 120f).toInt(), 10, 18, 32)
        canvas.drawLine(dp(8f), height - dp(3f), width - dp(8f), height - dp(3f), paint)
        paint.style = Paint.Style.FILL
    }
}
