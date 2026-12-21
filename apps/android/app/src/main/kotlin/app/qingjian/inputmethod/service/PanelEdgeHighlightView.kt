package app.qingjian.inputmethod.service

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * 输入法面板外框：子 View 放在光晕与倒角内侧，四角统一圆角，四边包含底部留白。
 * 光晕/斜面缓存到 Bitmap；动画帧只贴图和绘制扫光，不重复执行模糊。
 */
internal class PanelEdgeHighlightView(context: Context, content: View) : FrameLayout(context),
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val prefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
    private val density = resources.displayMetrics.density
    private val glowDp = 18f
    private val bevelDp = 3f
    private val path = Path()
    private val inversePath = Path()
    private val bounds = RectF()
    private var glowBitmap: Bitmap? = null
    private var bevelBitmap: Bitmap? = null
    private var dirty = true
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shimmerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val shimmerMatrix = Matrix()
    private var shimmerShader: LinearGradient? = null
    private var shimmerLength = 0f
    private val startedAtNanos = System.nanoTime()

    val contentTopInset: Int get() = paddingTop

    private fun dp(value: Float) = value * density
    private fun dpInt(value: Float) = (value * density).toInt()

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        applyStyle()
        addView(content, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        prefs.registerOnSharedPreferenceChangeListener(this)
    }

    private fun applyStyle() {
        val bevel = prefs.getInt("panel_edge_highlight_bevel", 4).coerceIn(0, 8).toFloat()
        val enabled = prefs.getBoolean("panel_edge_highlight_enabled", true)
        val verticalInset = if (enabled) dpInt(glowDp + bevel) else 0
        val sideMargin = dpInt(prefs.getInt("panel_edge_highlight_side_margin", 0).coerceIn(0, 40).toFloat())
        // 左右边距只由用户参数控制；不再叠加 18dp 的光晕预留，避免设为 0 仍有大块空白。
        setPadding(sideMargin, verticalInset, sideMargin, verticalInset)
        (getChildAt(0))?.invalidateOutline()
        dirty = true
        requestLayout()
        invalidate()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == null || key == "panel_edge_highlight_enabled" || key == "panel_edge_highlight_bevel" || key == "panel_edge_highlight_corner_radius" || key == "panel_edge_highlight_side_margin") applyStyle()
        else if (key.startsWith("panel_edge_highlight_")) rebuild()
    }

    fun rebuild() {
        dirty = true
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        dirty = true
    }

    override fun onDetachedFromWindow() {
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        releaseBitmaps()
        dirty = true
        super.onDetachedFromWindow()
    }

    private fun releaseBitmaps() {
        glowBitmap?.takeUnless { it.isRecycled }?.recycle()
        bevelBitmap?.takeUnless { it.isRecycled }?.recycle()
        glowBitmap = null
        bevelBitmap = null
    }

    private fun selectedGlowColor(): Int = when (prefs.getInt("panel_edge_highlight_color", 0).coerceIn(0, 2)) {
        1 -> Color.rgb(242, 249, 255)
        2 -> Color.rgb(132, 218, 255)
        else -> Color.rgb(224, 239, 255)
    }

    private fun buildBitmaps() {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        releaseBitmaps()
        dirty = false

        val glow = prefs.getInt("panel_edge_highlight_glow", 35).coerceIn(0, 100) / 100f
        val intensity = prefs.getInt("panel_edge_highlight_intensity", 55).coerceIn(0, 100) / 100f
        val bevel = dp(prefs.getInt("panel_edge_highlight_bevel", 4).coerceIn(0, 8).toFloat())
        val color = selectedGlowColor()
        val g = dp(glowDp)
        val radius = dp(prefs.getInt("panel_edge_highlight_corner_radius", 46).coerceIn(10, 100).toFloat())
        val sideMargin = dp(prefs.getInt("panel_edge_highlight_side_margin", 0).coerceIn(0, 40).toFloat())
        val wf = w.toFloat()
        val hf = h.toFloat()

        bounds.set(sideMargin.toFloat(), g, wf - sideMargin, hf - g)
        path.rewind()
        path.addRoundRect(bounds, radius, radius, Path.Direction.CW)
        inversePath.rewind()
        inversePath.addPath(path)
        inversePath.fillType = Path.FillType.INVERSE_WINDING

        val glowLayer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val bevelLayer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        glowBitmap = glowLayer
        bevelBitmap = bevelLayer

        val glowCanvas = Canvas(glowLayer)
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(g, 0f, wf - g, 0f,
                intArrayOf(color, color, Color.WHITE), null, Shader.TileMode.CLAMP)
        }
        val layers = arrayOf(1.0f to 0.42f, 0.58f to 0.62f, 0.28f to 0.88f)
        layers.forEach { (blurScale, alphaScale) ->
            glowPaint.maskFilter = BlurMaskFilter(max(1f, g * blurScale), BlurMaskFilter.Blur.OUTER)
            glowPaint.alpha = (255f * alphaScale * glow.coerceAtLeast(0.18f)).toInt().coerceIn(0, 255)
            glowCanvas.drawPath(path, glowPaint)
        }
        glowPaint.maskFilter = null

        val bevelCanvas = Canvas(bevelLayer)
        bevelCanvas.save()
        bevelCanvas.clipPath(path)

        // Glass-panel base: translucent warm gray at the top, gradually deepening toward the bottom.
        // Keep opacity modest so the existing keyboard/background effects remain visible underneath.
        val glassFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, bounds.top, 0f, bounds.bottom,
                intArrayOf(
                    Color.argb((intensity * 78f).toInt(), 0x6E, 0x71, 0x6D),
                    Color.argb((intensity * 96f).toInt(), 0x4A, 0x4C, 0x4A),
                    Color.argb((intensity * 112f).toInt(), 0x1C, 0x1C, 0x1E),
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        bevelCanvas.drawPath(path, glassFill)

        // Retain the existing soft inner bevel, but layer it over the glass tint.
        val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        inner(bevelCanvas, innerPaint, 0f, 0f, bevel * 3f, Color.argb((intensity * 68f).toInt(), 0, 0, 0))
        inner(bevelCanvas, innerPaint, 0f, bevel * 0.9f, bevel * 0.8f,
            Color.argb((intensity * 145f).toInt(), 255, 255, 255))
        inner(bevelCanvas, innerPaint, bevel * 0.7f, 0f, bevel * 0.8f,
            Color.argb((intensity * 78f).toInt(), 255, 255, 255))
        inner(bevelCanvas, innerPaint, -bevel * 0.8f, 0f, bevel * 0.9f,
            Color.argb((intensity * 112f).toInt(), 0, 0, 0))

        // A faint top reflection, clipped to the rounded panel silhouette.
        val glossHeight = (hf - g) * 0.22f
        val gloss = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, bounds.top, 0f, bounds.top + glossHeight,
                Color.argb((intensity * 46f).toInt(), 255, 255, 255),
                Color.TRANSPARENT, Shader.TileMode.CLAMP,
            )
        }
        bevelCanvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.top + glossHeight, gloss)
        bevelCanvas.restore()

        // Fine glass rim: strongest at the top, fading down and gently brightening at the bottom edge.
        val rimBounds = RectF(bounds)
        val rimWidth = dp(1.2f)
        rimBounds.inset(rimWidth / 2f, rimWidth / 2f)
        val rimPath = Path().apply {
            addRoundRect(rimBounds, max(0f, radius - rimWidth / 2f), max(0f, radius - rimWidth / 2f), Path.Direction.CW)
        }
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = rimWidth
            shader = LinearGradient(
                0f, bounds.top, 0f, bounds.bottom,
                intArrayOf(
                    Color.argb((intensity * 176f).toInt(), 255, 255, 255),
                    Color.argb((intensity * 62f).toInt(), 255, 255, 255),
                    Color.argb((intensity * 30f).toInt(), 255, 255, 255),
                    Color.argb((intensity * 72f).toInt(), Color.red(color), Color.green(color), Color.blue(color)),
                ),
                floatArrayOf(0f, 0.14f, 0.78f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        bevelCanvas.drawPath(rimPath, rim)

        shimmerLength = wf * 0.35f
        shimmerShader = LinearGradient(0f, 0f, shimmerLength, 0f,
            intArrayOf(Color.TRANSPARENT, Color.argb(210, 255, 255, 255), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP)
        shimmerPaint.shader = shimmerShader
        shimmerPaint.strokeWidth = bevel * 1.4f
    }

    private fun inner(canvas: Canvas, paint: Paint, dx: Float, dy: Float, blur: Float, color: Int) {
        paint.shader = null
        paint.color = color
        paint.maskFilter = BlurMaskFilter(max(1f, blur), BlurMaskFilter.Blur.NORMAL)
        canvas.save()
        canvas.translate(dx, dy)
        canvas.drawPath(inversePath, paint)
        canvas.restore()
        paint.maskFilter = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!prefs.getBoolean("panel_edge_highlight_enabled", true)) return
        if (dirty) buildBitmaps()
        val glow = glowBitmap ?: return
        val bevel = bevelBitmap ?: return
        val elapsed = (System.nanoTime() - startedAtNanos) / 1_000_000_000f
        val glowEnabled = prefs.getInt("panel_edge_highlight_glow", 35) > 0
        bitmapPaint.alpha = if (glowEnabled) {
            (255f * (0.78f + 0.22f * sin(elapsed * 2f * PI.toFloat() / 3f))).toInt()
        } else 0
        canvas.drawBitmap(glow, 0f, 0f, bitmapPaint)
        bitmapPaint.alpha = 255
        canvas.drawBitmap(bevel, 0f, 0f, bitmapPaint)

        if (prefs.getBoolean("panel_edge_highlight_shimmer", true) && shimmerShader != null) {
            val x = ((elapsed % 3.6f) / 3.6f) * (width + shimmerLength) - shimmerLength
            shimmerMatrix.setTranslate(x, 0f)
            shimmerShader?.setLocalMatrix(shimmerMatrix)
            canvas.save()
            canvas.clipPath(path)
            canvas.drawPath(path, shimmerPaint)
            canvas.restore()
        }
        if (glowEnabled || prefs.getBoolean("panel_edge_highlight_shimmer", true)) postInvalidateOnAnimation()
    }
}
