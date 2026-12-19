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
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * 输入法面板边缘立体高光。
 *
 * 光晕、倒角和内阴影只在尺寸/参数变化时绘制到位图；动画帧只贴图并绘制扫光，
 * 避免每帧重复执行 BlurMaskFilter。视图不接收触摸，不改变键盘子 View 的触摸区域。
 */
internal class PanelEdgeHighlightView(context: Context) : View(context),
    SharedPreferences.OnSharedPreferenceChangeListener {

    private val prefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
    private val density = resources.displayMetrics.density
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

    private fun dp(value: Float) = value * density

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false)
        prefs.registerOnSharedPreferenceChangeListener(this)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == null || key.startsWith("panel_edge_highlight_")) refresh()
    }

    fun refresh() {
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

    private fun edgeColor(): Int = when (prefs.getInt("panel_edge_highlight_color", 0).coerceIn(0, 2)) {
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
        val bevel = prefs.getInt("panel_edge_highlight_bevel", 4).coerceIn(0, 8) * density
        val color = edgeColor()
        val g = dp(14f + glow * 7f)
        val radius = dp(26f)
        val wf = w.toFloat()
        val hf = h.toFloat()

        // 底边延伸到视图外，只保留顶部左右圆角；输入法底部仍贴齐屏幕边缘。
        bounds.set(g, g, wf - g, hf + radius * 2f)
        path.rewind()
        path.addRoundRect(bounds, radius, radius, Path.Direction.CW)
        inversePath.rewind()
        inversePath.addPath(path)
        inversePath.fillType = Path.FillType.INVERSE_WINDING

        val glowLayer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val bevelLayer = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        glowBitmap = glowLayer
        bevelBitmap = bevelLayer

        // 三层外发光：由宽到窄、由柔到亮。
        val glowCanvas = Canvas(glowLayer)
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(g, 0f, wf - g, 0f,
                intArrayOf(Color.rgb(124, 77, 255), Color.rgb(0, 229, 255), Color.rgb(255, 64, 129)),
                null, Shader.TileMode.CLAMP)
        }
        val layers = arrayOf(1.0f to 0.42f, 0.58f to 0.62f, 0.28f to 0.88f)
        layers.forEach { (blurScale, alphaScale) ->
            glowPaint.maskFilter = BlurMaskFilter(max(1f, g * blurScale), BlurMaskFilter.Blur.OUTER)
            glowPaint.alpha = (255f * alphaScale * glow.coerceAtLeast(0.18f)).toInt().coerceIn(0, 255)
            glowCanvas.drawPath(path, glowPaint)
        }
        glowPaint.maskFilter = null

        // 机身本身保持透明，只在边缘叠加内阴影、斜面高光和细边，绝不遮住键盘内容。
        val bevelCanvas = Canvas(bevelLayer)
        bevelCanvas.save()
        bevelCanvas.clipPath(path)
        val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        inner(bevelCanvas, innerPaint, 0f, 0f, max(dp(1f), bevel * 3f), Color.argb((intensity * 90f).toInt(), 0, 0, 0))
        inner(bevelCanvas, innerPaint, 0f, max(dp(1f), bevel * 0.9f), max(dp(1f), bevel * 0.8f),
            Color.argb((intensity * 180f).toInt(), 255, 255, 255))
        inner(bevelCanvas, innerPaint, max(dp(1f), bevel * 0.7f), 0f, max(dp(1f), bevel * 0.8f),
            Color.argb((intensity * 92f).toInt(), 255, 255, 255))
        inner(bevelCanvas, innerPaint, -max(dp(1f), bevel * 0.8f), 0f, max(dp(1f), bevel * 0.9f),
            Color.argb((intensity * 135f).toInt(), 0, 0, 0))

        val glossHeight = (hf - g) * 0.22f
        val gloss = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(0f, g, 0f, g + glossHeight,
                Color.argb((intensity * 52f).toInt(), 255, 255, 255),
                Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
        bevelCanvas.drawRect(g, g, wf - g, g + glossHeight, gloss)
        bevelCanvas.restore()

        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1f)
            shader = LinearGradient(0f, g, 0f, hf,
                Color.argb((intensity * 176f).toInt(), 255, 255, 255),
                Color.argb((intensity * 48f).toInt(), 255, 255, 255), Shader.TileMode.CLAMP)
        }
        bevelCanvas.drawPath(path, rim)

        shimmerLength = wf * 0.35f
        shimmerShader = LinearGradient(0f, 0f, shimmerLength, 0f,
            intArrayOf(Color.TRANSPARENT, Color.argb(210, 255, 255, 255), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP)
        shimmerPaint.shader = shimmerShader
        shimmerPaint.strokeWidth = max(dp(1f), bevel * 1.4f)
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
        } else 255
        canvas.drawBitmap(glow, 0f, 0f, bitmapPaint)
        bitmapPaint.alpha = 255
        canvas.drawBitmap(bevel, 0f, 0f, bitmapPaint)

        val shimmerEnabled = prefs.getBoolean("panel_edge_highlight_shimmer", true)
        if (shimmerEnabled && shimmerShader != null) {
            val x = ((elapsed % 3.6f) / 3.6f) * (width + shimmerLength) - shimmerLength
            shimmerMatrix.setTranslate(x, 0f)
            shimmerShader?.setLocalMatrix(shimmerMatrix)
            canvas.save()
            canvas.clipPath(path)
            canvas.drawPath(path, shimmerPaint)
            canvas.restore()
        }
        if (glowEnabled || shimmerEnabled) postInvalidateOnAnimation()
    }
}
