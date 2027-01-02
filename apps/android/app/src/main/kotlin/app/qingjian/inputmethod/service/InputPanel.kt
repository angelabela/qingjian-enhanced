package app.qingjian.inputmethod.service

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.Outline
import android.graphics.Shader
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.RuntimeShader
import android.os.Build
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import app.qingjian.inputmethod.candidates.CandidateBarView
import app.qingjian.inputmethod.candidates.RandomPasswordConfig
import app.qingjian.inputmethod.candidates.RandomPasswordGenerator
import app.qingjian.inputmethod.candidates.RandomPasswordSheet
import app.qingjian.inputmethod.mascot.FloatingMascotService
import app.qingjian.inputmethod.candidates.CandidateGrid
import app.qingjian.inputmethod.candidates.CloudSuggestionsView
import app.qingjian.inputmethod.cloud.AiChatGenerator
import app.qingjian.inputmethod.cloud.AiExpressionGroup
import app.qingjian.inputmethod.candidates.StripSource
import app.qingjian.inputmethod.core.frame.Candidate
import app.qingjian.inputmethod.core.AppLog
import app.qingjian.inputmethod.core.store.ClipboardStore
import app.qingjian.inputmethod.keyboard.BottomActionsView
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.keyboard.KeyboardView
import app.qingjian.inputmethod.keyboard.SnowfallView
import app.qingjian.inputmethod.keyboard.ChristmasTheme
import app.qingjian.inputmethod.panel.AiChatPanel
import app.qingjian.inputmethod.panel.AiExpressionPanel
import app.qingjian.inputmethod.panel.CatalogPanel
import app.qingjian.inputmethod.panel.ContextToolsPanel
import app.qingjian.inputmethod.panel.CustomAnimationPanel
import app.qingjian.inputmethod.panel.DownloadProPanel
import app.qingjian.inputmethod.panel.FunctionPanel
import app.qingjian.inputmethod.panel.DynamicBackgroundPanel
import app.qingjian.inputmethod.panel.KeyEffectsPanel
import app.qingjian.inputmethod.panel.GardenPanel
import app.qingjian.inputmethod.panel.NetworkEmojiPanel
import app.qingjian.inputmethod.background.DynamicBackgroundActivity
import app.qingjian.inputmethod.panel.KeyboardPickerPanel
import app.qingjian.inputmethod.panel.PanelActions
import app.qingjian.inputmethod.panel.PanelKind
import app.qingjian.inputmethod.panel.ToolbarPanel
import app.qingjian.inputmethod.panel.ToolbarIconEffectsPanel
import app.qingjian.inputmethod.panel.VoicePanel
import app.qingjian.inputmethod.panel.WifiPanel
import app.qingjian.inputmethod.panel.clipboard.ClipboardPanel
import app.qingjian.inputmethod.panel.clipboard.PiecesPanel
import app.qingjian.inputmethod.panel.editor.FloatingEditor
import app.qingjian.inputmethod.settings.BottomAction
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.theme.Palette
import app.qingjian.inputmethod.translate.TranslateBar
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.core.content.ContextCompat

/** 各动态背景的代表性亮度，用于候选文字和全局背景衬层的自适应对比度。 */
private fun backgroundEffectLuminance(style: Int): Float = when (style) {
    9 -> 0.20f
    10 -> 0.19f
    11 -> 0.88f
    12 -> 0.16f
    13 -> 0.15f
    14 -> 0.68f
    15 -> 0.43f
    16 -> 0.12f
    17 -> 0.17f
    18 -> 0.53f
    1, 4, 7, 8 -> 0.24f
    2 -> 0.46f
    else -> 0.22f
}

private fun backgroundEffectTextColor(style: Int): Int =
    if (backgroundEffectLuminance(style) >= 0.56f) Color.BLACK else Color.WHITE

/**
 * 覆盖整块输入法窗口的流动光影背景。键盘、候选工具栏和底部操作条共用同一层，
 * 避免只在 KeyboardView 自己的画布里绘制而导致上下两排仍露出纯主题色。
 */
private class FlowingKeyboardBackgroundDrawable(
    private val palette: Palette,
    private val style: Int,
    private val density: Float,
) : Drawable() {
    private val cloudAtmosphere = CloudAtmosphereRenderer(density) { invalidateSelf() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val motionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    // 动态背景的波线路径跨帧复用，避免每帧、每条波线反复分配 Path。
    private val motionPath = Path()
    private val frost = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x18FFFFFF }
    private val appearancePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var appearanceAlpha = 1f
    private var appearanceBrightness = 100
    private var drawableAlpha = 255
    private val matrix = Matrix()
    private var shader: LinearGradient? = null
    private var shaderWidth = 0
    private var shaderHeight = 0
    var onFrame: (() -> Unit)? = null
    private var sampleBitmap: Bitmap? = null
    // 与采样位图同尺寸的像素缓冲复用，避免每个图标邻域反复调用 Bitmap.getPixel。
    private var samplePixels = IntArray(0)
    private var lastFrameAtMs = 0L
    // 限频性能告警，避免慢帧连续写日志反过来加重 UI 卡顿。
    private var lastPerfLogAtMs = 0L
    private var frameTimeOverrideMs: Long? = null
    fun <T> withFrameTime(timeMs: Long, block: () -> T): T {
        val previous = frameTimeOverrideMs
        frameTimeOverrideMs = timeMs
        return try {
            block()
        } finally {
            frameTimeOverrideMs = previous
        }
    }
    private val frame: Runnable = object : Runnable {
        override fun run() {
            if (!isVisible || bounds.isEmpty) return
            val now = SystemClock.uptimeMillis()
            if (lastFrameAtMs > 0L) {
                val gapMs = now - lastFrameAtMs
                if (gapMs >= 52L && now - lastPerfLogAtMs >= 2_000L) {
                    lastPerfLogAtMs = now
                    android.util.Log.w("QJ_INPUT_PERF", "backgroundFrameGap_ms=" + gapMs + " style=" + style)
                }
            }
            lastFrameAtMs = now
            invalidateSelf()
            onFrame?.invoke()
            scheduleSelf(this, now + FRAME_DELAY_MS)
        }
    }

    /**
     * 将同一份动态背景以 1/8 分辨率绘制到小位图，读取每个图标附近的局部 RGB。
     * 采样位图持续复用，不截图窗口、不触碰输入焦点；局部平均可降低光效颗粒造成的色彩抖动。
     */
    fun sampleColors(xPositions: FloatArray, y: Float): IntArray {
        val bounds = bounds
        if (bounds.isEmpty || xPositions.isEmpty()) return IntArray(xPositions.size) { palette.brand }
        val sampleWidth = (bounds.width() / 8).coerceAtLeast(1)
        val sampleHeight = (bounds.height() / 8).coerceAtLeast(1)
        val targetBitmap = sampleBitmap?.takeIf { it.width == sampleWidth && it.height == sampleHeight }
            ?: Bitmap.createBitmap(sampleWidth, sampleHeight, Bitmap.Config.ARGB_8888).also {
                sampleBitmap?.recycle()
                sampleBitmap = it
            }
        targetBitmap.eraseColor(Color.TRANSPARENT)
        val sx = sampleWidth.toFloat() / bounds.width()
        val sy = sampleHeight.toFloat() / bounds.height()
        val sampleCanvas = Canvas(targetBitmap)
        sampleCanvas.scale(sx, sy)
        sampleCanvas.translate(-bounds.left.toFloat(), -bounds.top.toFloat())
        draw(sampleCanvas)

        val pixelCount = sampleWidth * sampleHeight
        if (samplePixels.size != pixelCount) samplePixels = IntArray(pixelCount)
        targetBitmap.getPixels(samplePixels, 0, sampleWidth, 0, 0, sampleWidth, sampleHeight)
        return IntArray(xPositions.size) { index ->
            val px = ((xPositions[index] - bounds.left) * sx).toInt().coerceIn(0, sampleWidth - 1)
            val py = ((y - bounds.top) * sy).toInt().coerceIn(0, sampleHeight - 1)
            var red = 0
            var green = 0
            var blue = 0
            var count = 0
            for (dy in -3..3) for (dx in -3..3) {
                val xx = (px + dx).coerceIn(0, sampleWidth - 1)
                val yy = (py + dy).coerceIn(0, sampleHeight - 1)
                val pixel = samplePixels[yy * sampleWidth + xx]
                red += Color.red(pixel)
                green += Color.green(pixel)
                blue += Color.blue(pixel)
                count++
            }
            Color.rgb(red / count, green / count, blue / count)
        }
    }
    override fun onBoundsChange(bounds: android.graphics.Rect) {
        super.onBoundsChange(bounds)
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0 || h <= 0) {
            unscheduleSelf(frame)
            cloudAtmosphere.setActive(false)
            sampleBitmap?.recycle()
            sampleBitmap = null
            samplePixels = IntArray(0)
            shader = null
            return
        }
        shaderWidth = w
        shaderHeight = h
        // 同一效果的渐变色只计算一次，避免重复构建颜色数组和 stop 数组。
        val gradientColors = colorsForStyle(style)
        val gradientStops = FloatArray(gradientColors.size) { index ->
            index.toFloat() / (gradientColors.size - 1).coerceAtLeast(1)
        }
        shader = LinearGradient(
            -w.toFloat(), 0f, w.toFloat(), h.toFloat(),
            gradientColors,
            gradientStops,
            Shader.TileMode.MIRROR,
        )
        cloudAtmosphere.setActive(isVisible)
        unscheduleSelf(frame)
        if (isVisible) scheduleSelf(frame, SystemClock.uptimeMillis() + FRAME_DELAY_MS)
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        unscheduleSelf(frame)
        cloudAtmosphere.setActive(visible)
        if (visible) {
            if (!bounds.isEmpty) scheduleSelf(frame, SystemClock.uptimeMillis() + FRAME_DELAY_MS)
        } else {
            // 隐藏仅暂停动画，保留小尺寸采样缓存供下次复用；永久 dispose/尺寸归零仍释放。
            lastFrameAtMs = 0L
        }
        return changed
    }

    /** The owning View is being replaced permanently; stop callbacks and drop cached sampling state. */
    fun dispose() {
        setVisible(false, false)
        unscheduleSelf(frame)
        sampleBitmap?.takeUnless { it.isRecycled }?.recycle()
        sampleBitmap = null
        samplePixels = IntArray(0)
        shader = null
        paint.shader = null
        onFrame = null
    }

    fun setAppearance(alpha: Float, brightness: Int) {
        appearanceAlpha = alpha.coerceIn(0f, 1f)
        appearanceBrightness = brightness.coerceIn(0, 200)
        updateAppearancePaint()
        invalidateSelf()
    }

    private fun updateAppearancePaint() {
        appearancePaint.alpha = (appearanceAlpha * drawableAlpha).toInt().coerceIn(0, 255)
        appearancePaint.colorFilter = if (appearanceBrightness == 100) null else {
            val scale = appearanceBrightness / 100f
            android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(floatArrayOf(
                scale, 0f, 0f, 0f, 0f,
                0f, scale, 0f, 0f, 0f,
                0f, 0f, scale, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )))
        }
    }

    override fun draw(canvas: Canvas) {
        val startedAtNs = SystemClock.elapsedRealtimeNanos()
        // 默认外观（不透明、无颜色滤镜）直接绘制，跳过每帧 saveLayer 的离屏缓冲。
        // 只有透明度/亮度确实需要合成时才创建图层。
        if (appearancePaint.alpha == 255 && appearancePaint.colorFilter == null) {
            drawBackgroundContent(canvas, frameTimeOverrideMs ?: SystemClock.uptimeMillis())
        } else {
            val save = canvas.saveLayer(android.graphics.RectF(bounds), appearancePaint)
            drawBackgroundContent(canvas, frameTimeOverrideMs ?: SystemClock.uptimeMillis())
            canvas.restoreToCount(save)
        }
        val elapsedMs = (SystemClock.elapsedRealtimeNanos() - startedAtNs) / 1_000_000f
        val nowMs = SystemClock.uptimeMillis()
        if (elapsedMs >= 12f && nowMs - lastPerfLogAtMs >= 2_000L) {
            lastPerfLogAtMs = nowMs
            // 不再为诊断日志创建格式化字符串；保留整数耗时与效果编号。
            android.util.Log.w("QJ_INPUT_PERF", "backgroundDraw_ms=" + elapsedMs.toInt() + " style=" + style)
        }
    }

    private fun drawBackgroundContent(canvas: Canvas, now: Long) {
        val bounds = bounds
        val activeShader = shader ?: return
        if (bounds.isEmpty || bounds.width() != shaderWidth || bounds.height() != shaderHeight) return
        // 多个不同周期叠加，连续运动；宿主绘制与剪贴板采样共用同一帧时间。
        fun phase(period: Long, shift: Double = 0.0): Double =
            (now % period).toDouble() / period.toDouble() * (Math.PI * 2.0) + shift
        val p = phase(BACKGROUND_CYCLE_MS)
        val driftX = kotlin.math.sin(p) * 0.66 +
            kotlin.math.sin(phase(117_000L, 1.7)) * 0.23 +
            kotlin.math.sin(phase(49_000L, 0.4)) * 0.09
        val driftY = kotlin.math.sin(phase(96_000L, 2.1)) * 0.16
        val offsetX = (driftX * shaderWidth * 1.18).toFloat()
        val offsetY = (driftY * shaderHeight * 1.18).toFloat()
        matrix.setTranslate(offsetX, offsetY)
        activeShader.setLocalMatrix(matrix)
        paint.shader = activeShader
        paint.alpha = 190
        canvas.drawColor(palette.board)
        canvas.drawRect(bounds, paint)
        paint.shader = null
        canvas.drawRect(bounds, frost)

        // 第1套保留原有极光流彩；其余三套使用不同的运动构图，而非只替换色板。
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        val t = now / 1000.0
        motionPaint.style = Paint.Style.STROKE
        when (style) {
            1 -> { // 深海蓝潮
                for (layer in 0 until 4) {
                    val path = motionPath.apply { reset() }
                    val baseY = h * (0.40f + layer * 0.16f)
                    for (step in 0..48) {
                        val x = w * step / 48f
                        val wave = kotlin.math.sin(x / w * Math.PI * 3.2 + t * (0.72 + layer * 0.09) + layer).toFloat()
                        val swell = kotlin.math.sin(x / w * Math.PI * 1.15 - t * 0.38 + layer * 0.8).toFloat()
                        val y = baseY + wave * h * 0.045f + swell * h * 0.025f
                        if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    motionPaint.color = when (layer % 2) { 0 -> 0x6654E7F2; 1 -> 0x5540A8FF; else -> 0x4478F4D8 }
                    motionPaint.strokeWidth = (2.5f + layer * 1.1f) * (h / 240f).coerceAtLeast(0.7f)
                    motionPaint.style = Paint.Style.STROKE
                    canvas.drawPath(path, motionPaint)
                }
            }
            2 -> { // 日落熔金
                val sunX = w * (0.70f + kotlin.math.sin(t * 0.19).toFloat() * 0.08f)
                val sunY = h * (0.43f + kotlin.math.sin(t * 0.23).toFloat() * 0.055f)
                drawRadialGlow(canvas, sunX, sunY, h * 0.30f, 0x66FFD16A.toInt())
                motionPaint.style = Paint.Style.FILL
                motionPaint.color = 0x66FFB45E
                canvas.drawCircle(sunX, sunY, h * 0.17f, motionPaint)
                motionPaint.color = 0x99FFE0A0.toInt()
                canvas.drawCircle(sunX, sunY, h * 0.105f, motionPaint)
                motionPaint.style = Paint.Style.STROKE
                for (ring in 0..2) {
                    motionPaint.color = (0x36 + ring * 0x0A shl 24) or 0x00FFB86B
                    motionPaint.strokeWidth = 1.5f * (ring + 1)
                    canvas.drawCircle(sunX, sunY, h * (0.21f + ring * 0.075f), motionPaint)
                }
                motionPaint.style = Paint.Style.FILL
                motionPaint.color = 0x30FF8C58
                canvas.drawRect(0f, h * 0.72f, w, h, motionPaint)
            }
            4 -> { // 冰晶星雾
                for (crystal in 0 until 9) {
                    val seed = crystal * 2.399
                    val cx = (w * (0.08 + ((crystal * 37) % 83) / 100.0) + kotlin.math.sin(t * 0.16 + seed) * w * 0.025).toFloat()
                    val cy = (h * (0.12 + ((crystal * 29) % 76) / 100.0) + kotlin.math.cos(t * 0.13 + seed) * h * 0.035).toFloat()
                    val radius = h * (0.025f + (crystal % 3) * 0.012f)
                    motionPaint.color = 0x779DDCFF
                    motionPaint.strokeWidth = 1.2f
                    motionPaint.style = Paint.Style.STROKE
                    val points = ArrayList<Pair<Float, Float>>(6)
                    for (side in 0 until 6) {
                        val a = side * Math.PI / 3.0 + t * 0.12 * if (crystal % 2 == 0) 1 else -1
                        points.add(Pair(cx + kotlin.math.cos(a).toFloat() * radius, cy + kotlin.math.sin(a).toFloat() * radius))
                    }
                    val crystalPath = Path()
                    points.forEachIndexed { index, point ->
                        if (index == 0) crystalPath.moveTo(point.first, point.second) else crystalPath.lineTo(point.first, point.second)
                    }
                    crystalPath.close()
                    canvas.drawPath(crystalPath, motionPaint)
                    for (side in 0 until 3) canvas.drawLine(cx, cy, points[side].first, points[side].second, motionPaint)
                    val twinkle = (0.5 + 0.5 * kotlin.math.sin(t * 1.2 + seed)).toFloat()
                    motionPaint.style = Paint.Style.FILL
                    motionPaint.color = (0x55 + (twinkle * 0x66).toInt() shl 24) or 0x00E7F7FF
                    canvas.drawCircle(cx, cy, radius * (0.12f + twinkle * 0.12f), motionPaint)
                }
            }
            7 -> { // 霓虹光幕
                motionPaint.style = Paint.Style.STROKE
                for (band in 0 until 8) {
                    val path = motionPath.apply { reset() }
                    val phase = t * (0.22 + band * 0.012) + band * 0.83
                    for (step in 0..32) {
                        val u = step / 32f
                        val x = w * u + kotlin.math.sin(u * Math.PI * 2.0 + phase).toFloat() * w * 0.035f
                        val y = h * (0.08f + band * 0.12f) + kotlin.math.sin(u * Math.PI * 2.0 + phase * 0.72).toFloat() * h * 0.075f
                        if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    motionPaint.color = when (band % 3) { 0 -> 0x6654E7F2; 1 -> 0x665F8FFF; else -> 0x66D76BFF }
                    motionPaint.strokeWidth = (3f + band % 3) * (h / 240f).coerceAtLeast(0.7f)
                    canvas.drawPath(path, motionPaint)
                }
            }
            8 -> { // 星环脉冲
                motionPaint.style = Paint.Style.STROKE
                val centers = arrayOf(Pair(w * 0.24f, h * 0.48f), Pair(w * 0.73f, h * 0.56f))
                centers.forEachIndexed { centerIndex, center ->
                    for (ring in 0 until 5) {
                        val phase = ((t * 0.16 + ring * 0.2 + centerIndex * 0.31) % 1.0).toFloat()
                        val radius = h * (0.06f + phase * 0.58f)
                        val alpha = ((1f - phase) * 105f).toInt().coerceIn(0, 105)
                        val rgb = if ((ring + centerIndex) % 2 == 0) 0x005CEBFF else 0x00D17BFF
                        motionPaint.color = (alpha shl 24) or rgb
                        motionPaint.strokeWidth = (1.2f + (1f - phase) * 2.2f) * (h / 240f).coerceAtLeast(0.7f)
                        canvas.drawCircle(center.first, center.second, radius, motionPaint)
                    }
                }
                motionPaint.style = Paint.Style.FILL
                val pulse = (0.5 + 0.5 * kotlin.math.sin(t * 1.15)).toFloat()
                motionPaint.color = 0x6677DFFF
                canvas.drawCircle(w * 0.24f, h * 0.48f, h * (0.035f + pulse * 0.018f), motionPaint)
                motionPaint.color = 0x66D17BFF
                canvas.drawCircle(w * 0.73f, h * 0.56f, h * (0.035f + (1f - pulse) * 0.018f), motionPaint)
            }
            in 9..18 -> {
                val save = canvas.save()
                canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
                canvas.clipRect(0f, 0f, w, h)
                drawImportedEffect(canvas, w, h, t, style)
                canvas.restoreToCount(save)
            }
        }
        motionPaint.style = Paint.Style.FILL
    }

    /** Android 13+ 使用稳定的平滑值噪声云层；旧系统继续走 Canvas 渐变云层回退。 */
    private fun drawCloudShader(canvas: Canvas, w: Float, h: Float, time: Double, style: Int): Boolean {
        // RuntimeShader 只能绘制到硬件加速 Canvas。工具栏背景采样使用 Bitmap/软件 Canvas，\n        // 必须走 Canvas 云层回退，且不能因此把硬件 Shader 全局标记为不可用。\n        if (Build.VERSION.SDK_INT < 33 || cloudShaderUnavailable || !canvas.isHardwareAccelerated) return false
        return try {
            val shader = cloudShader ?: RuntimeShader(CLOUD_AGSL).also { cloudShader = it }
            shader.setFloatUniform("iTime", time.toFloat())
            shader.setFloatUniform("iResolution", w.coerceAtLeast(1f), h.coerceAtLeast(1f))
            shader.setFloatUniform("iScene", style.toFloat())
            cloudShaderPaint.shader = shader
            canvas.drawRect(0f, 0f, w, h, cloudShaderPaint)
            true
        } catch (error: RuntimeException) {
            // 部分 GPU/系统图形驱动会在 uniform 绑定或首次 draw 时才拒绝 AGSL。
            // 不让动态背景的渲染异常带崩整个输入法进程，当前场景降级到 Canvas 云层。
            cloudShaderPaint.shader = null
            cloudShader = null
            cloudShaderUnavailable = true
            AppLog.warn("Cloud shader disabled; using Canvas fallback: ${error.message}")
            false
        } finally {
            cloudShaderPaint.shader = null
        }
    }

    private var cloudShader: RuntimeShader? = null
    private var cloudShaderUnavailable = false
    private val cloudShaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val CLOUD_AGSL = """
        uniform float iTime;
        uniform float2 iResolution;
        uniform float iScene;

        float hash(float2 p) {
            return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453);
        }
        float noise(float2 p) {
            float2 i = floor(p);
            float2 f = fract(p);
            f = f * f * (3.0 - 2.0 * f);
            return mix(mix(hash(i), hash(i + float2(1.0, 0.0)), f.x),
                       mix(hash(i + float2(0.0, 1.0)), hash(i + float2(1.0, 1.0)), f.x), f.y);
        }
        float fbm(float2 p) {
            float value = 0.0;
            float amplitude = 0.5;
            for (int i = 0; i < 5; i++) {
                value += amplitude * noise(p);
                p = p * 2.02 + float2(13.7, 9.2);
                amplitude *= 0.5;
            }
            return value;
        }
        half4 main(float2 fragCoord) {
            float2 uv = fragCoord / max(iResolution.y, 1.0);
            float scene = floor(iScene + 0.5);
            float isDusk = scene == 15.0 ? 1.0 : 0.0;
            float isNight = scene == 16.0 ? 1.0 : 0.0;
            float isGlow = scene == 18.0 ? 1.0 : 0.0;
            float isTwilight = scene == 18.0 ? 1.0 : 0.0;
            float isClear = scene == 14.0 ? 1.0 : 0.0;

            float3 skyTop = float3(0.16, 0.40, 0.76);
            float3 skyBottom = float3(0.66, 0.84, 1.00);
            skyTop = mix(skyTop, float3(0.13, 0.035, 0.22), isDusk);
            skyBottom = mix(skyBottom, float3(1.00, 0.40, 0.24), isDusk);
            skyTop = mix(skyTop, float3(0.006, 0.014, 0.050), isNight);
            skyBottom = mix(skyBottom, float3(0.045, 0.10, 0.23), isNight);
            skyTop = mix(skyTop, float3(0.14, 0.28, 0.55), isTwilight);
            skyBottom = mix(skyBottom, float3(1.00, 0.72, 0.43), isTwilight);
            float vertical = fragCoord.y / max(iResolution.y, 1.0);
            float3 sky = mix(skyTop, skyBottom, smoothstep(0.0, 1.0, vertical));

            float aspect = iResolution.x / max(iResolution.y, 1.0);
            // uv 已按屏幕高度归一化，uv.x 已包含屏幕宽高比；不能再次乘 aspect。
            // 重复乘宽高比会压缩横向噪声，形成明显的纵向幕布条纹。
            float2 cloudP = float2(uv.x, uv.y * 1.28);
            float speed = 0.018;
            speed = mix(speed, 0.010, isClear);
            speed = mix(speed, -0.007, isDusk);
            speed = mix(speed, 0.004, isNight);
            speed = mix(speed, 0.024, isTwilight);
            cloudP.x -= iTime * speed;
            cloudP.y += iTime * (0.0012 * isTwilight + 0.0005 * isDusk);
            float2 warp = float2(fbm(cloudP * 0.62 + float2(2.0, 1.0)),
                                 fbm(cloudP * 0.62 + float2(8.0, 4.0)));
            // 低频决定连续的大体积云团，高频只刻画边缘；横纵扭曲分开控制，避免条纹。
            float2 q = cloudP + (warp - 0.5) * float2(0.82, 0.34);
            float macro = fbm(q * 0.62 + float2(1.2, 2.4));
            float broad = fbm(q * 1.05 + float2(0.0, 1.4));
            float detail = fbm(q * 2.15 + float2(3.7, 6.1));
            float fine = fbm(q * 3.7 + float2(11.0, 2.0));
            float density = macro * 0.58 + broad * 0.29 + detail * 0.11 + fine * 0.02;

            float horizon = 1.0 - vertical;
            float cloudBase = 0.485;
            cloudBase = mix(cloudBase, 0.505, isClear);
            cloudBase = mix(cloudBase, 0.475, isDusk);
            cloudBase = mix(cloudBase, 0.525, isNight);
            cloudBase = mix(cloudBase, 0.465, isTwilight);
            // 阈值区间加宽，云边以连续的软过渡融合，不留下硬切口和透明断层。
            float cloudMask = smoothstep(cloudBase - 0.105, cloudBase + 0.125, density);
            cloudMask *= smoothstep(0.005, 0.16, horizon);
            cloudMask *= mix(0.88, 0.70, isNight);

            float3 lit = float3(1.0, 0.99, 0.96);
            float3 shade = float3(0.38, 0.53, 0.72);
            lit = mix(lit, float3(1.0, 0.68, 0.53), isDusk);
            shade = mix(shade, float3(0.31, 0.095, 0.22), isDusk);
            lit = mix(lit, float3(0.62, 0.73, 0.98), isNight);
            shade = mix(shade, float3(0.035, 0.060, 0.15), isNight);
            lit = mix(lit, float3(1.0, 0.91, 0.72), isTwilight);
            shade = mix(shade, float3(0.20, 0.28, 0.48), isTwilight);

            float lighting = smoothstep(0.28, 0.78, density + horizon * 0.12);
            float3 cloudColor = mix(shade, lit, lighting);
            float2 sunPos = float2((isDusk > 0.5 ? 0.50 : 0.78) * aspect,
                                   isDusk > 0.5 ? 0.82 : 0.18);
            float2 sunDelta = cloudP - sunPos;
            float glow = exp(-dot(sunDelta, sunDelta) * 5.0);
            cloudColor += float3(1.0, 0.72, 0.40) * glow * (0.12 + isClear * 0.10 + isGlow * 0.36 + isDusk * 0.24);
            // 光斑穿云：柔和斜向光束随云层遮挡，其他三景不绘制光束。
            float rayAxis = uv.x - 0.73 - (vertical - 0.22) * 0.20;
            float rays = exp(-abs(rayAxis) * 17.0) + 0.42 * exp(-abs(rayAxis - 0.12) * 22.0);
            sky += float3(1.0, 0.78, 0.52) * rays * (1.0 - cloudMask * 0.72) * isTwilight * 0.22;
            cloudColor += float3(1.0, 0.86, 0.66) * rays * cloudMask * isTwilight * 0.24;

            if (isNight > 0.5) {
                float star = step(0.9975, hash(floor(fragCoord / 2.5)));
                sky += float3(0.75, 0.84, 1.0) * star * 0.7;
                float moon = 1.0 - smoothstep(0.040, 0.047, length(uv - float2(aspect * 0.72, 0.20)));
                sky = mix(sky, float3(0.88, 0.92, 1.0), moon);
            }
            float edgeLight = smoothstep(0.54, 0.70, density) * (1.0 - smoothstep(0.78, 0.90, density));
            cloudColor += lit * edgeLight * (0.10 + isGlow * 0.20 + isDusk * 0.10);
            return half4(mix(sky, cloudColor, clamp(cloudMask, 0.0, 1.0)), 1.0);
        }
    """.trimIndent()

    /** 将 FluidGradient.kt 的 5 套流体主题与 SkyScenes 的 5 个云层/光斑场景移植为原生 Canvas 绘制。 */
    private fun drawImportedEffect(canvas: Canvas, w: Float, h: Float, t: Double, style: Int) {
        fun background(top: Int, bottom: Int) {
            paint.shader = LinearGradient(0f, 0f, 0f, h, top, bottom, Shader.TileMode.CLAMP)
            paint.alpha = 255
            canvas.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
        }
        fun fluid(bg: Int, colors: IntArray, period: Double, screen: Boolean, grain: Float) {
            canvas.drawColor(bg)
            val paths = arrayOf(
                floatArrayOf(.10f,.10f,.65f,.40f,.55f,1.00f,1.25f,1.0f),
                floatArrayOf(.90f,.35f,.20f,.55f,.55f,1.00f,.80f,1.3f),
                floatArrayOf(.30f,.95f,.75f,.60f,.55f,1.00f,1.30f,.9f),
                floatArrayOf(.85f,.90f,.30f,.55f,.40f,1.00f,.70f,1.1f)
            )
            paths.forEachIndexed { i, p ->
                val phase = t * Math.PI * 2.0 / period * p[7]
                val f = (0.5 - 0.5 * kotlin.math.cos(phase)).toFloat()
                val cx = (p[0] + (p[2] - p[0]) * f) * w
                val cy = (p[1] + (p[3] - p[1]) * f) * h
                val radius = p[4] * (maxOf(w, h)) * (p[5] + (p[6] - p[5]) * f)
                val color = colors[i]
                paint.shader = RadialGradient(cx, cy, radius,
                    intArrayOf(color, (color and 0x00FFFFFF) or 0x66000000, color and 0x00FFFFFF),
                    floatArrayOf(0f, .52f, 1f), Shader.TileMode.CLAMP)
                paint.xfermode = if (screen) PorterDuffXfermode(PorterDuff.Mode.SCREEN) else null
                canvas.drawCircle(cx, cy, radius, paint)
                paint.shader = null
                paint.xfermode = null
            }
            if (grain > 0f) {
                motionPaint.style = Paint.Style.FILL
                for (i in 0 until 90) {
                    val x = ((i * 73) % 997) / 997f * w
                    val y = ((i * 191) % 991) / 991f * h
                    val twinkle = (0.45 + 0.55 * kotlin.math.sin(t * 1.2 + i * 1.7)).toFloat()
                    motionPaint.color = Color.argb((grain * 150f * twinkle).toInt().coerceIn(1, 35), 255, 255, 255)
                    canvas.drawCircle(x, y, if (i % 5 == 0) 1.25f else .65f, motionPaint)
                }
            }
        }
        fun glow(x: Float, y: Float, radius: Float, color: Int, alpha: Int = 150) {
            drawRadialGlow(canvas, x, y, radius, (color and 0x00FFFFFF) or (alpha shl 24))
        }
        // 参考 CloudAnimation 的 TopClouds / BottomClouds 分层构图，
        // 在 Android Canvas 上以贝塞尔路径重绘云团，不引入 Compose 依赖或原项目图片资源。
        fun cloud(x: Float, y: Float, scale: Float, tint: Int, shade: Int, alpha: Int) {
            val base = (scale * h).coerceAtLeast(1f)
            val left = x - base * 1.48f
            val right = x + base * 1.48f
            val top = y - base * 0.58f
            val bottom = y + base * 0.34f
            val silhouette = Path().apply {
                moveTo(left, bottom)
                cubicTo(left - base * .16f, bottom - base * .10f, left - base * .12f, top + base * .36f, left + base * .28f, top + base * .34f)
                cubicTo(left + base * .34f, top - base * .16f, x - base * .48f, top - base * .48f, x - base * .12f, top - base * .47f)
                cubicTo(x + base * .25f, top - base * .52f, x + base * .53f, top - base * .24f, x + base * .62f, top + base * .02f)
                cubicTo(right + base * .12f, top + base * .04f, right + base * .22f, top + base * .34f, right, bottom)
                close()
            }
            motionPaint.style = Paint.Style.FILL
            motionPaint.color = (shade and 0x00FFFFFF) or ((alpha * .24f).toInt().coerceIn(0, 255) shl 24)
            canvas.drawOval(left + base * .10f, y + base * .10f, right - base * .08f, bottom + base * .18f, motionPaint)
            motionPaint.shader = LinearGradient(
                0f, top, 0f, bottom,
                intArrayOf(
                    (tint and 0x00FFFFFF) or ((alpha * .96f).toInt().coerceIn(0, 255) shl 24),
                    (tint and 0x00FFFFFF) or ((alpha * .72f).toInt().coerceIn(0, 255) shl 24),
                ),
                null,
                Shader.TileMode.CLAMP,
            )
            canvas.drawPath(silhouette, motionPaint)
            motionPaint.shader = null
            val highlight = Path().apply {
                moveTo(left + base * .38f, y - base * .02f)
                cubicTo(left + base * .48f, top + base * .22f, x - base * .34f, top - base * .28f, x - base * .05f, top - base * .26f)
                cubicTo(x + base * .20f, top - base * .30f, x + base * .40f, top - base * .08f, x + base * .48f, y - base * .02f)
            }
            motionPaint.style = Paint.Style.STROKE
            motionPaint.strokeWidth = (base * .035f).coerceAtLeast(1f)
            motionPaint.color = (0x00FFFFFF) or ((alpha * .22f).toInt().coerceIn(0, 255) shl 24)
            canvas.drawPath(highlight, motionPaint)
            motionPaint.style = Paint.Style.FILL
        }
        fun cloudLayers(tint: Int, shade: Int, dusk: Boolean = false) {
            // 以相互覆盖的宽云体组成连续云带，避免稀疏、彼此分离的小云块。
            // 四个场景采用不同漂移速度与层高：晴空轻缓、暮色舒展、月夜厚云慢流、
            // 光斑穿云则前后景反向移动，给光束留出层次。
            val sceneSpeed = when (style) {
                14 -> 0.72
                15 -> 0.56
                16 -> 0.34
                18 -> 1.08
                else -> 0.72
            }
            val layerHeights = when (style) {
                15 -> floatArrayOf(.12f, .34f, .69f, .90f)
                16 -> floatArrayOf(.08f, .28f, .62f, .84f)
                18 -> floatArrayOf(.10f, .32f, .66f, .88f)
                else -> floatArrayOf(.09f, .30f, .65f, .89f)
            }
            val scales = when (style) {
                16 -> floatArrayOf(.19f, .23f, .29f, .22f)
                18 -> floatArrayOf(.18f, .24f, .28f, .21f)
                else -> floatArrayOf(.19f, .24f, .29f, .22f)
            }
            for (layer in 0..3) {
                val count = 7
                val speed = (.0042 + layer * .0011) * sceneSpeed
                val travel = ((t * speed + layer * .137) % 1.0).toFloat()
                for (i in 0 until count) {
                    val seed = i * 1.73 + layer * 2.4
                    val fraction = if (layer % 2 == 0) {
                        (i + travel) / count
                    } else {
                        (count - 1 - i + travel) / count
                    }
                    val x = fraction * w
                    val y = h * (layerHeights[layer] +
                        kotlin.math.sin(t * (.055 + layer * .012) + seed).toFloat() * .018f)
                    val alpha = when (layer) {
                        0 -> if (dusk) 92 else 108
                        1 -> if (dusk) 116 else 138
                        2 -> if (dusk) 150 else 176
                        else -> if (dusk) 108 else 126
                    }
                    cloud(x, y, scales[layer], tint, shade, alpha)
                }
            }
        }
        fun bokeh(count: Int, colors: IntArray, speed: Float, radiusFactor: Float) {
            for (i in 0 until count) {
                val seed = i * 2.399
                val x = (((i * 73) % 101) / 101f * w + kotlin.math.sin(t * .10 + seed).toFloat() * w * .035f +
                    kotlin.math.sin(t * .018 + seed).toFloat() * w * .04f)
                val drift = ((t * speed + (i % 9) * .13) % 1.0).toFloat()
                val y = (1f - ((((i * 47) % 103) / 103f + drift) % 1f)) * h
                val r = h * radiusFactor * (0.45f + (i % 7) * .12f)
                val color = colors[i % colors.size]
                val pulse = (0.55 + 0.45 * kotlin.math.sin(t * 1.3 + seed)).toFloat()
                motionPaint.style = Paint.Style.FILL
                motionPaint.color = (color and 0x00FFFFFF) or ((90f * pulse).toInt() shl 24)
                canvas.drawCircle(x, y, r, motionPaint)
                motionPaint.style = Paint.Style.STROKE
                motionPaint.strokeWidth = (1f + r * .035f)
                motionPaint.color = (color and 0x00FFFFFF) or ((145f * pulse).toInt() shl 24)
                canvas.drawCircle(x, y, r * .72f, motionPaint)
            }
            motionPaint.style = Paint.Style.FILL
        }
        // 每个效果从干净的 Paint 状态开始，避免前一帧/旧样式遗留 alpha、Shader 或 PorterDuff 状态。
        paint.alpha = 255
        paint.colorFilter = null
        paint.xfermode = null
        paint.shader = null
        motionPaint.alpha = 255
        when (style) {
            9 -> fluid(0xFF050A1F.toInt(), intArrayOf(0xFF00E5A8.toInt(),0xFF2B6BFF.toInt(),0xFF8A3FFC.toInt(),0xFF00C2FF.toInt()), 24.0, true, .10f)
            10 -> fluid(0xFF2A0A2E.toInt(), intArrayOf(0xFFFF7A45.toInt(),0xFFFF3D81.toInt(),0xFFFFC14D.toInt(),0xFF7B2FF7.toInt()), 26.0, false, .10f)
            11 -> fluid(0xFFFDF3FF.toInt(), intArrayOf(0xFFFFB3D9.toInt(),0xFFB8C8FF.toInt(),0xFFC8FFE9.toInt(),0xFFFFE3A8.toInt()), 30.0, false, .06f)
            12 -> fluid(0xFF021A2B.toInt(), intArrayOf(0xFF0A6FB5.toInt(),0xFF14C2C9.toInt(),0xFF052F5F.toInt(),0xFF7BE0FF.toInt()), 34.0, false, .08f)
            13 -> fluid(0xFF0A0010.toInt(), intArrayOf(0xFFFF00C8.toInt(),0xFF00F0FF.toInt(),0xFF6A00FF.toInt(),0xFFFFEE00.toInt()), 12.0, true, .16f)
            14 -> cloudAtmosphere.draw(canvas, w, h, t, CloudAtmosphereRenderer.Theme.DAY)
            15 -> cloudAtmosphere.draw(canvas, w, h, t, CloudAtmosphereRenderer.Theme.SUNSET)
            16 -> {
                cloudAtmosphere.draw(canvas, w, h, t, CloudAtmosphereRenderer.Theme.NIGHT)
                for (i in 0 until 70) {
                    val seed = i * 2.399
                    val x = ((i * 47) % 101) / 101f * w
                    val y = ((i * 31) % 103) / 103f * h * .60f
                    val twinkle = (.3 + .5 * (.5 + .5 * kotlin.math.sin(t * 1.5 + seed))).toFloat()
                    motionPaint.color = Color.argb((twinkle * 255).toInt(), 255, 255, 255)
                    canvas.drawCircle(x, y, .5f + (i % 4) * .35f, motionPaint)
                }
                val mx = w * .72f
                val my = h * .22f
                glow(mx, my, maxOf(w, h) * .40f, 0xFFBED2FF.toInt(), 90)
                motionPaint.color = 0xFFF6F8FF.toInt()
                canvas.drawCircle(mx, my, minOf(w, h) * .06f, motionPaint)
            }
            17 -> {
                background(0xFF10062B.toInt(),0xFF3B1260.toInt())
                bokeh(60,intArrayOf(0xFFFF78C8.toInt(),0xFF78C8FF.toInt(),0xFFFFD278.toInt(),0xFFAA82FF.toInt(),0xFF78FFDC.toInt()),.12f,.045f)
            }
            18 -> {
                cloudAtmosphere.draw(canvas, w, h, t, CloudAtmosphereRenderer.Theme.BEAM)
                bokeh(45, intArrayOf(0xFFFFE6A0.toInt(), 0xFFFFA0BE.toInt(), 0xFFFFFFFF.toInt(), 0xFFBEAAFF.toInt()), .10f, .035f)
                bokeh(22, intArrayOf(0xFFFFF0C8.toInt(), 0xFFFFC8DC.toInt()), .16f, .018f)
            }
            19 -> { // 极光背景：多团柔和光斑沿不同正弦轨迹缓慢漂移
                val phase = t * 0.42
                drawRadialGlow(canvas, w * (0.5f + 0.42f * kotlin.math.sin(phase).toFloat()),
                    h * (0.5f + 0.38f * kotlin.math.cos(phase * 0.73 + 0.8).toFloat()),
                    maxOf(w, h) * 0.54f, 0xFF7C4DFF.toInt())
                drawRadialGlow(canvas, w * (0.5f + 0.40f * kotlin.math.sin(phase * 0.86 + 2.1).toFloat()),
                    h * (0.5f + 0.36f * kotlin.math.cos(phase * 0.67 + 2.7).toFloat()),
                    maxOf(w, h) * 0.50f, 0xFF00C2D1.toInt())
                drawRadialGlow(canvas, w * (0.5f + 0.38f * kotlin.math.sin(phase * 0.74 + 4.2).toFloat()),
                    h * (0.5f + 0.34f * kotlin.math.cos(phase * 0.91 + 1.4).toFloat()),
                    maxOf(w, h) * 0.46f, 0xFFFF4F8B.toInt())
                drawRadialGlow(canvas, w * (0.5f + 0.35f * kotlin.math.sin(phase * 0.93 + 5.1).toFloat()),
                    h * (0.5f + 0.32f * kotlin.math.cos(phase * 0.78 + 3.3).toFloat()),
                    maxOf(w, h) * 0.44f, 0xFF2E6BFF.toInt())
            }
        }
    }

    private fun drawRadialGlow(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        val centerColor = (color and 0x00FFFFFF) or 0x99000000.toInt()
        val midColor = (color and 0x00FFFFFF) or 0x44000000
        paint.shader = RadialGradient(cx, cy, radius, intArrayOf(centerColor, midColor, color and 0x00FFFFFF),
            floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        paint.xfermode = null
        canvas.drawCircle(cx, cy, radius, paint)
        paint.shader = null
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        drawableAlpha = alpha.coerceIn(0, 255)
        updateAppearancePaint()
    }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

    private companion object {
        const val FRAME_DELAY_MS = 32L
        const val BACKGROUND_CYCLE_MS = 75_000L

        private fun colorsForStyle(style: Int): IntArray {
            return when (style) {
                1 -> intArrayOf(0xC811B8A6.toInt(),0xC81D8FE8.toInt(),0xC835C6D8.toInt(),0xC8126F9A.toInt(),0xC811B8A6.toInt())
                2 -> intArrayOf(0xC8FF8A4C.toInt(),0xC8F04F8B.toInt(),0xC8B45BE8.toInt(),0xC8FFD166.toInt(),0xC8FF8A4C.toInt())
                4 -> intArrayOf(0xC8D8F3FF.toInt(),0xC887B8E8.toInt(),0xC8B7A6F6.toInt(),0xC8F4E9FF.toInt(),0xC8D8F3FF.toInt())
                7 -> intArrayOf(0xC8184268.toInt(),0xC8276F9B.toInt(),0xC83B3C91.toInt(),0xC877318D.toInt(),0xC8184268.toInt())
                8 -> intArrayOf(0xC825285B.toInt(),0xC845367E.toInt(),0xC8336E91.toInt(),0xC844387E.toInt(),0xC825285B.toInt())
                9 -> intArrayOf(0xC8050A1F.toInt(),0xC800E5A8.toInt(),0xC82B6BFF.toInt(),0xC88A3FFC.toInt(),0xC8050A1F.toInt())
                10 -> intArrayOf(0xC82A0A2E.toInt(),0xC8FF7A45.toInt(),0xC8FF3D81.toInt(),0xC8FFC14D.toInt(),0xC82A0A2E.toInt())
                11 -> intArrayOf(0xC8FDF3FF.toInt(),0xC8FFB3D9.toInt(),0xC8B8C8FF.toInt(),0xC8C8FFE9.toInt(),0xC8FDF3FF.toInt())
                12 -> intArrayOf(0xC8021A2B.toInt(),0xC80A6FB5.toInt(),0xC814C2C9.toInt(),0xC8052F5F.toInt(),0xC8021A2B.toInt())
                13 -> intArrayOf(0xC80A0010.toInt(),0xC8FF00C8.toInt(),0xC800F0FF.toInt(),0xC86A00FF.toInt(),0xC80A0010.toInt())
                14 -> intArrayOf(0xC83A7BD5.toInt(),0xC8BFE6FF.toInt(),0xC8E8F7FF.toInt(),0xC83A7BD5.toInt())
                15 -> intArrayOf(0xC82B1055.toInt(),0xC8C2477A.toInt(),0xC8FF8A5C.toInt(),0xC8FFD08A.toInt())
                16 -> intArrayOf(0xC803050F.toInt(),0xC81B2C58.toInt(),0xC803050F.toInt())
                17 -> intArrayOf(0xC810062B.toInt(),0xC83B1260.toInt(),0xC810062B.toInt())
                18 -> intArrayOf(0xC82A1A5E.toInt(),0xC8D76D77.toInt(),0xC8FFB88C.toInt(),0xC82A1A5E.toInt())
                19 -> intArrayOf(0xC8101326.toInt(),0xC87C4DFF.toInt(),0xC800C2D1.toInt(),0xC8FF4F8B.toInt(),0xC82E6BFF.toInt(),0xC8101326.toInt())
                else -> intArrayOf(0xC82DE2C5.toInt(),0xC83E8BFF.toInt(),0xC89B62FF.toInt(),0xC8FF62B5.toInt(),0xC8FFB347.toInt(),0xC82DE2C5.toInt())
            }
        }
    }
}

/**
 * 输入法的整块视图：候选条 + 键盘，全面屏适配开着且角上放了键时底下再接一条操作条，否则只让出导航栏的高度（游戏键盘里两样都不要）。
 * 面板（[PanelKind]）盖在候选条与键盘那一整块上，高度跟键盘走；底下的键盘留着占位，关面板就露出来。
 */
class InputPanel(
    private val context: Context,
    var settings: Settings,
    barListener: CandidateBarView.Listener,
    stripSource: StripSource,
    keyboardListener: KeyboardView.Listener,
    private val actions: PanelActions,
    onBottomAction: (BottomAction) -> Unit,
    onCloudSelect: (Int) -> Unit,
    private val onGenerateAiExpression: (String, (Result<List<AiExpressionGroup>>) -> Unit) -> Unit,
    private val aiChatGenerator: AiChatGenerator,
    private val onCancelAiExpression: () -> Unit,
    /** 游戏键盘里浮着用（[GameFrame]）：不接底下的操作条，也不让导航栏。 */
    private val floating: Boolean = false,
    private val onAnyPanelTouch: () -> Unit = {},
) {
    // 游戏键盘一律深色：浮在游戏画面上，浅色太扎眼
    private val palette = Palette.of(settings.theme, floating || settings.appearance.dark(context))
    private val dynamicBackgroundPrefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
    private val backgroundDisplayMode = DynamicBackgroundActivity.displayMode(context)
    private val videoBackgroundFrosted = dynamicBackgroundPrefs.getBoolean(DynamicBackgroundActivity.KEY_FROSTED, true)
    private val videoBackgroundUri = if (backgroundDisplayMode == DynamicBackgroundActivity.MODE_VIDEO) dynamicBackgroundPrefs.getString(DynamicBackgroundActivity.KEY_URI, null) else null
    private val backgroundEffectActive = backgroundDisplayMode == DynamicBackgroundActivity.MODE_EFFECT
    private var transparentBackground = backgroundEffectActive || videoBackgroundUri != null
    private val videoBackgroundAlpha = dynamicBackgroundPrefs.getInt("video_alpha", 72).coerceIn(0, 100) / 100f
    private val videoBackgroundBrightness = dynamicBackgroundPrefs.getInt("video_brightness", 100).coerceIn(0, 200)
    private val videoBackgroundBlur = if (videoBackgroundFrosted) dynamicBackgroundPrefs.getInt("video_blur", 8).coerceIn(0, 30) else 0
    private val videoBackgroundFilter = dynamicBackgroundPrefs.getInt("video_filter_mode", 0).coerceIn(0, 4)

    val candidateTextStyleConfig = app.qingjian.inputmethod.candidates.CandidateTextStyleEngine.Config.forPreset(
        settings.candidateTextColor.takeIf { it != 0 } ?: palette.text, settings.candidateFontWeight, settings.candidateTextPreset,
        settings.candidateFontFamily, settings.candidateFontFilePath,
    )
    // 候选栏与拼音位图始终透出统一面板背景，避免单独绘制第二层底色。
    val candidateEntryEffect = Settings.preferences(context)
        .getInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, 12).let { if (it == 7) 5 else it.coerceIn(0, 14) }
    val bar = CandidateBarView(context, palette, settings.candidateFontSize / 20f, stripSource, settings.toolbar, barListener,
        settings.candidateFontWeight, true, candidateTextStyleConfig, candidateEntryEffect).apply {
        setBackgroundColor(Color.TRANSPARENT)
        // 首帧尚未取得视频亮度时先按主题给出可读颜色；光效模式按配色组选择黑/白高对比文字。
        setAdaptiveTextColor(
            when {
                videoBackgroundUri != null -> if (palette.dark) Color.WHITE else Color.BLACK
                backgroundEffectActive -> backgroundEffectTextColor(settings.keyboardBackgroundStyle)
                else -> null
            },
        )
    }
    private val floatingCandidateWindow = if (settings.floatingCandidateWindow && !floating) {
        FloatingCandidateWindow(
            context, palette, settings, stripSource, barListener,
            candidateTextStyleConfig, candidateEntryEffect,
        )
    } else null
    private var lastFloatingPreedit = ""
    private var lastFloatingCandidates: List<Candidate> = emptyList()
    private var suppressFloatingRestore = false
    private val cloudSuggestions = CloudSuggestionsView(context, palette, onCloudSelect)
    /** Tips 行只占位、不绘制背景；玻璃效果由 Tips 自身的独立窗口提供。 */
    private val cloudTipsSlot = FrameLayout(context).apply {
        setBackgroundColor(Color.TRANSPARENT)
        visibility = View.INVISIBLE
        addView(
            cloudSuggestions,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                0,
                Gravity.CENTER,
            ),
        )
        cloudSuggestions.setAnchorView(this)
    }
    // 普通背景遵循键帽透明度设置；视频背景模式强制键帽不透明，避免视频透出导致颜色发灰。
    private val keyBackgroundAlpha = if (videoBackgroundUri != null) 1f
        else dynamicBackgroundPrefs.getInt("keyboard_key_alpha", 100).coerceIn(0, 100) / 100f
    private val keyBackgroundFrosted = videoBackgroundUri == null &&
        dynamicBackgroundPrefs.getBoolean("keyboard_key_frosted", false)
    val keyboard = KeyboardView(context, palette, settings, keyboardListener, transparentBackground = transparentBackground,
        keyBackgroundAlpha = keyBackgroundAlpha, keyBackgroundFrosted = keyBackgroundFrosted,
        keyMarqueeEnabled = dynamicBackgroundPrefs.getBoolean(DynamicBackgroundActivity.KEY_KEYBOARD_MARQUEE, false))

    // 宿主只负责容纳键盘与密码面板；背景特效由 Stack 的整块背景层绘制，
    // 不在键盘区域额外叠加 View，避免遮挡候选栏、图标栏或改变键盘测量高度。
    private val keyboardHost = FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
        addView(keyboard, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
    }
    private val randomPasswordSheet = RandomPasswordSheet(context, palette).apply {
        visibility = View.GONE
        elevation = 24f * context.resources.displayMetrics.density
        onRequestClose = { hideRandomPasswordSheet() }
        onChanged = { config.clamp() }
        onGenerate = {
            val password = RandomPasswordGenerator.generate(config)
            randomPasswordGenerateCallback?.invoke(password)
            hideRandomPasswordSheet()
        }
    }
    private var randomPasswordGenerateCallback: ((String) -> Unit)? = null

    /** 设置层严格跟随四排键盘的实测高度，不允许 MATCH_PARENT 将输入法窗口扩成全屏。 */
    fun showRandomPasswordSheet(config: RandomPasswordConfig, onGenerate: (String) -> Unit) {
        randomPasswordSheet.config = config
        randomPasswordGenerateCallback = onGenerate

        val measuredWidth = keyboardHost.width.takeIf { it > 0 }
            ?: keyboard.width.takeIf { it > 0 }
            ?: context.resources.displayMetrics.widthPixels
        val widthSpec = View.MeasureSpec.makeMeasureSpec(measuredWidth, View.MeasureSpec.EXACTLY)
        keyboard.measure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val keyHeight = keyboard.measuredHeight.coerceAtLeast(1)

        val hostParams = keyboardHost.layoutParams
        hostParams.height = keyHeight
        keyboardHost.layoutParams = hostParams
        keyboard.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, keyHeight,
        )

        val sheetParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, keyHeight,
        )
        if (randomPasswordSheet.parent == null) {
            keyboardHost.addView(randomPasswordSheet, sheetParams)
        } else {
            randomPasswordSheet.layoutParams = sheetParams
        }

        keyboard.isEnabled = false
        randomPasswordSheet.bringToFront()
        randomPasswordSheet.show()
        keyboardHost.requestLayout()
        main.requestLayout()
    }

    /** 关闭浮层并恢复键盘的 WRAP_CONTENT 测量策略，避免固定高度残留。 */
    fun hideRandomPasswordSheet() {
        randomPasswordSheet.hide()
        keyboard.isEnabled = true
        keyboardHost.layoutParams = keyboardHost.layoutParams.apply {
            height = ViewGroup.LayoutParams.WRAP_CONTENT
        }
        keyboard.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        keyboardHost.requestLayout()
        main.requestLayout()
    }

    /** 开着的面板；null 是键盘。 */
    var openPanel: PanelKind? = null
        private set

    /** 使异步回场动画失效，防止快速重新打开面板时旧动画覆盖新状态。 */
    private var panelTransitionGeneration = 0

    private var panelView: View? = null
    /** NETWORK_EMOJI 入口统一路由到 Emoji 面板内部的网络分类，不再创建独立结果页。 */
    private var openingNetworkEmoji = false
    /** 页面切换时暂时保留的上一页；关闭/再次切换必须一并清理。 */
    private var outgoingPanelView: View? = null
    private var chatPanel: AiChatPanel? = null
    private var expressionPanel: AiExpressionPanel? = null
    private var voiceView: VoicePanel? = null

    /** AI 对话面板接管当前输入连接，让底部实体键盘可以直接编辑面板字段。 */
    val aiChatEditor: AiChatPanel? get() = chatPanel

    /** 快捷翻译等浮动编辑条使用与键盘相同的动态光效/视频背景透明策略。 */
    val editorBackgroundTransparent: Boolean get() = transparentBackground

    private val bottomInset = navigationBarHeight(context)
    private val hasBottomActions = !floating && settings.fullscreenAdapt &&
        (settings.bottomLeft != BottomAction.NONE || settings.bottomRight != BottomAction.NONE)
    private val bottomActions = if (hasBottomActions) {
        BottomActionsView(
            context, palette, bottomInset, settings.bottomLeft, settings.bottomRight, onBottomAction,
            transparentBackground = transparentBackground,
        )
    } else null

    // 云联想使用独立悬浮 Tips，不加入垂直布局、不挤占候选栏和键盘高度。
    private val main = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        setBackgroundColor(Color.TRANSPARENT)
        addView(bar)
        addView(keyboardHost)
        bottomActions?.let { addView(it) }
    }

    // 翻译条 / Wi-Fi 编辑层不重建 KeyboardView；布局高度只在动画开始时确定一次。
    // 动画过程仅改变编辑层 clipBounds，避免每帧修改 LinearLayout 高度而反复测量键盘造成闪烁。
    private var editorHeightAnimator: android.animation.ValueAnimator? = null
    /** 防止快速反向操作时，已取消的旧动画仍执行移除回调。 */
    private var editorHeightAnimationGeneration = 0

    private fun animateFloatingEditorHeight(editor: View, expand: Boolean, removeWhenCollapsed: Boolean = false) {
        val generation = ++editorHeightAnimationGeneration
        editorHeightAnimator?.cancel()
        editorHeightAnimator = null
        val params = editor.layoutParams as? LinearLayout.LayoutParams
            ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val width = main.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
        editor.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val measuredHeight = editor.measuredHeight.coerceAtLeast(1)
        params.height = ViewGroup.LayoutParams.WRAP_CONTENT
        editor.layoutParams = params
        val clipWidth = editor.width.takeIf { it > 0 } ?: width
        // 从当前可见高度续播，快速反向操作不会先跳到全高或零高度。
        val currentVisibleHeight = (editor.clipBounds?.height()
            ?: editor.height.takeIf { it > 0 }
            ?: measuredHeight).coerceIn(0, measuredHeight)
        val start = currentVisibleHeight
        val end = if (expand) measuredHeight else 0
        editor.clipBounds = android.graphics.Rect(0, 0, clipWidth, start)
        val animator = android.animation.ValueAnimator.ofInt(start, end)
        editorHeightAnimator = animator
        animator.duration = 250L
        animator.interpolator = android.view.animation.DecelerateInterpolator(1.35f)
        animator.addUpdateListener { animation ->
            if (generation != editorHeightAnimationGeneration || editorHeightAnimator !== animator) return@addUpdateListener
            val visibleHeight = (animation.animatedValue as Int).coerceIn(0, measuredHeight)
            val currentWidth = editor.width.takeIf { it > 0 } ?: clipWidth
            editor.clipBounds = android.graphics.Rect(0, 0, currentWidth, visibleHeight)
        }
        animator.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) {
                // cancel() 也会触发 end；旧动画不能清理新动画或移除当前编辑条。
                if (generation != editorHeightAnimationGeneration || editorHeightAnimator !== animator) return
                if (editor.parent === main) {
                    if (expand) {
                        editor.clipBounds = null
                    } else if (removeWhenCollapsed) {
                        main.removeView(editor)
                    } else {
                        editor.clipBounds = android.graphics.Rect(0, 0, clipWidth, 0)
                    }
                }
                editorHeightAnimator = null
            }
        })
        animator.start()
    }

    private val videoBottomExtension = if (!floating && (!settings.fullscreenAdapt ||
        (settings.bottomLeft == BottomAction.NONE && settings.bottomRight == BottomAction.NONE))) bottomInset else 0

    private var activeFlowBackground: FlowingKeyboardBackgroundDrawable? = null
    private var currentVideoBackgroundActive = videoBackgroundUri != null
    private var lastToolbarColorSampleAt = 0L

    private val stack = Stack(
        context, main, keyboard,
        if (backgroundEffectActive) createFlowingBackground(settings.keyboardBackgroundStyle, videoBackgroundAlpha, videoBackgroundBrightness) else null,
        videoBackgroundUri, videoBackgroundAlpha, videoBackgroundBrightness, videoBackgroundBlur,
        { dynamicBackgroundPrefs.getInt("video_filter_mode", 0).coerceIn(0, 4) },
        videoBottomExtension,
        palette.dark,
        onAnyPanelTouch,
    ) { luminance -> bar.setVideoBackgroundLuminance(luminance) }.apply {
        setBackgroundColor(Color.TRANSPARENT)
        clipChildren = false
        clipToPadding = false
    }


    init {
        // 候选栏、键盘和底部操作条共享 Stack 的连续背景层；按键仍由 KeyPainter 独立绘制。
        bar.setTransparentBackground(true, palette.board)
        keyboard.setTransparentBackground(true, palette.board)
        bottomActions?.setTransparentBackground(true)
        // 每帧按工具栏当前横向滚动位置采样键帽实际底色，不再将单一颜色应用到整排图标。
        bar.setAdaptiveToolbarBackgroundSampler {
            keyboard.toolbarIconBackgroundColors(bar.adaptiveToolbarSampleXs(), bar.width)
        }
        bar.setAdaptiveToolbarKeyTextColor(keyboard.toolbarKeyTextColor())
        bar.setAdaptiveToolbarColors(keyboard.toolbarIconBackgroundColors(bar.adaptiveToolbarSampleXs(), bar.width))
        if (backgroundEffectActive) {
            stack.updateBackgroundContrast(backgroundEffectLuminance(settings.keyboardBackgroundStyle))
        }
    }

    private val root = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        // 开启外框高光时，内部底色透明，让外层缓存的玻璃渐变和反光透出来。
        background = android.graphics.drawable.ColorDrawable(
            if (dynamicBackgroundPrefs.getBoolean("panel_edge_highlight_enabled", true)) Color.TRANSPARENT else palette.board
        )
        clipChildren = false
        clipToPadding = false
        // 面板四角（包含底部）与外层玻璃悬浮框统一使用设置中的圆角参数。
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val radiusDp = dynamicBackgroundPrefs.getInt("panel_edge_highlight_corner_radius", 46).coerceIn(10, 100).toFloat()
                outline.setRoundRect(0, 0, view.width, view.height, radiusDp * context.resources.displayMetrics.density)
            }
        }
        // Tips 行本身透明且高度固定；Tips 内容在这一行水平居中，不贴靠右侧。
        addView(
            cloudTipsSlot,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )
        addView(stack)
        val inset = bottomInset
        if (floating) return@apply
        // 两个角都不放键时不要那条操作条，只让出导航栏，不留一截空白（#889）
        val corners = settings.bottomLeft != BottomAction.NONE || settings.bottomRight != BottomAction.NONE
        if (!settings.fullscreenAdapt || !corners) setPadding(0, 0, 0, inset)
    }

    private var toolbarBackdropBitmap: Bitmap? = null
    private var lastToolbarBackdropCaptureAt = 0L
    private val toolbarBackdropScale = 0.25f

    private fun captureToolbarBackdrop(): Bitmap? {
        if (root.width <= 0 || root.height <= 0 || bar.width <= 0) return null
        val now = SystemClock.uptimeMillis()
        if (now - lastToolbarBackdropCaptureAt < 32L) return toolbarBackdropBitmap
        lastToolbarBackdropCaptureAt = now
        val targetWidth = (root.width * toolbarBackdropScale).toInt().coerceAtLeast(1)
        val targetHeight = (bar.barHeight * toolbarBackdropScale).toInt().coerceAtLeast(1)
        var bitmap = toolbarBackdropBitmap
        if (bitmap == null || bitmap.isRecycled || bitmap.width != targetWidth || bitmap.height != targetHeight) {
            bitmap?.takeUnless { it.isRecycled }?.recycle()
            bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
            toolbarBackdropBitmap = bitmap
        }
        bitmap.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(bitmap)
        canvas.save()
        canvas.scale(toolbarBackdropScale, toolbarBackdropScale)
        root.background?.let { background ->
            background.setBounds(0, 0, root.width, root.height)
            background.draw(canvas)
        }
        canvas.save()
        canvas.translate(stack.left.toFloat(), stack.top.toFloat())
        stack.drawBackdropLayers(canvas, toolbarBackdropScale)
        canvas.restore()
        canvas.restore()
        return bitmap
    }

    init {
        bar.setLiquidGlassBackdropProvider(::captureToolbarBackdrop)
    }

    private fun createFlowingBackground(style: Int, alpha: Float, brightness: Int): FlowingKeyboardBackgroundDrawable =
        FlowingKeyboardBackgroundDrawable(palette, style, context.resources.displayMetrics.density).also { drawable ->
            activeFlowBackground = drawable
            drawable.setAppearance(alpha, brightness)
            // 玻璃底片直接透出同一动态背景，不再每帧读取 RGB 生成图标保护色。
            drawable.onFrame = null
        }

    /** 每 160ms 低分辨率采样一次；每个图标独立提取背景色并生成高对比彩色渐变。 */
    // 697 的逐图标 RGB 自适应采样已由液态玻璃材质取代；保留兼容入口但不再做周期采样。
    private fun updateAdaptiveToolbarColors(force: Boolean = false) {
        bar.setAdaptiveToolbarKeyBackground(keyboard.toolbarIconBackgroundColor())
    }

    /** 只替换视频/亮度层，保留键盘、候选栏和当前打开的子面板实例。 */
    fun refreshDynamicBackground() {
        val prefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
        val mode = DynamicBackgroundActivity.displayMode(context)
        val uri = if (mode == DynamicBackgroundActivity.MODE_VIDEO) prefs.getString(DynamicBackgroundActivity.KEY_URI, null) else null
        currentVideoBackgroundActive = uri != null
        val alpha = prefs.getInt("video_alpha", 72).coerceIn(0, 100) / 100f
        val brightness = prefs.getInt("video_brightness", 100).coerceIn(0, 200)
        val blur = if (prefs.getBoolean("video_frosted", true)) prefs.getInt("video_blur", 8).coerceIn(0, 30) else 0
        stack.updateVideoBackground(uri, alpha, brightness, blur)
        stack.refreshEdgeHighlight()
        // 视频透明度只作用于视频底层；键帽始终保持不透明，且不叠加键帽磨砂透明。
        val keyAlpha = if (uri != null) 1f
            else prefs.getInt("keyboard_key_alpha", 100).coerceIn(0, 100) / 100f
        val keyFrosted = uri == null && prefs.getBoolean("keyboard_key_frosted", false)
        keyboard.setKeySurface(keyAlpha, keyFrosted)
        keyboard.setMarqueeEnabled(prefs.getBoolean(DynamicBackgroundActivity.KEY_KEYBOARD_MARQUEE, false))
        // 边缘发光、立体键帽和自定义颜色在同一 Painter 中立即刷新，不依赖关闭/重开面板。
        keyboard.refreshKeyEffects()
        val settingsPrefs = Settings.preferences(context)
        val effectEnabled = mode == DynamicBackgroundActivity.MODE_EFFECT
        val style = Settings.normalizeKeyboardBackgroundStyle(settingsPrefs.getString(Settings.KEY_BACKGROUND_STYLE, settings.keyboardBackgroundStyle.toString())?.toIntOrNull() ?: settings.keyboardBackgroundStyle)
        // 视频亮度由纹理采样持续更新；纯光效则按当前效果的色彩分布设置初始对比度。
        stack.updateBackgroundContrast(if (uri == null && effectEnabled) backgroundEffectLuminance(style) else null)
        transparentBackground = effectEnabled || uri != null
        // 候选文字与背景模式同步：视频先用主题对比色并随后按视频帧亮度微调；光效按色组切换；
        // 两种动态背景都关闭时清除旧的自适应颜色，恢复当前候选文字样式配置。
        bar.setAdaptiveTextColor(
            when {
                uri != null -> if (palette.dark) Color.WHITE else Color.BLACK
                effectEnabled -> backgroundEffectTextColor(style)
                else -> null
            },
        )
        // 三个内容区始终透出 Stack 的同一背景层；动态背景开关不再切换子 View 底色造成接缝。
        bar.setTransparentBackground(true, palette.board)
        keyboard.setTransparentBackground(true, palette.board)
        bottomActions?.setTransparentBackground(true)
        when (val active = panelView) {
            is app.qingjian.inputmethod.panel.base.PanelView ->
                active.useAnimatedBackground(transparentBackground || openPanel == PanelKind.KEYBOARDS)
            is AiChatPanel -> active.setTransparentBackground(transparentBackground)
            is AiExpressionPanel -> active.setTransparentBackground(transparentBackground)
        }
        toolbarBackdropBitmap?.takeUnless { it.isRecycled }?.recycle()
        toolbarBackdropBitmap = null
        stack.updateEffectBackground(
            if (effectEnabled) createFlowingBackground(style, alpha, brightness) else null,
            blur,
        )
        if (!effectEnabled) activeFlowBackground = null
        root.background = android.graphics.drawable.ColorDrawable(
            if (dynamicBackgroundPrefs.getBoolean("panel_edge_highlight_enabled", true)) Color.TRANSPARENT else palette.board
        )
        if (uri != null || !effectEnabled) bar.setAdaptiveToolbarKeyBackground(keyboard.toolbarIconBackgroundColor())
        else updateAdaptiveToolbarColors(force = true)
        root.invalidate()
    }

    /** 云联想只进入小精灵原有圆角气泡；清除旧版独立悬浮 Tips 窗口。 */
    fun showCloudSuggestions(candidates: List<Pair<Int, String>>) {
        smartSuggestionItems = emptyList()
        smartSuggestionSelection = null
        CloudSuggestionsView.hideAllFloatingTips()
        cloudSuggestions.show(emptyList())
        val prefs = context.getSharedPreferences(FloatingMascotService.PREFS, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(FloatingMascotService.KEY_ENABLED, false) &&
            android.provider.Settings.canDrawOverlays(context)
        if (!enabled) return
        val intent = Intent(context, FloatingMascotService::class.java).apply {
            action = if (candidates.isEmpty()) FloatingMascotService.ACTION_HIDE_TIPS else FloatingMascotService.ACTION_SHOW_TIPS
            putStringArrayListExtra(FloatingMascotService.EXTRA_TIP_LABELS, ArrayList(candidates.map { it.second }))
            putIntegerArrayListExtra(FloatingMascotService.EXTRA_TIP_INDEXES, ArrayList(candidates.map { it.first }))
            putExtra(FloatingMascotService.ACTION_COLOR_SURFACE, palette.surface)
            putExtra(FloatingMascotService.ACTION_COLOR_TEXT, palette.text)
            putExtra(FloatingMascotService.ACTION_COLOR_CLOUD, palette.cloud)
            putExtra(FloatingMascotService.ACTION_COLOR_ACCENT, palette.accent)
            putExtra(FloatingMascotService.ACTION_COLOR_BORDER, palette.faint)
        }
        runCatching { ContextCompat.startForegroundService(context, intent) }
            .onFailure { android.util.Log.w("QingjianMascot", "Unable to update cloud tips bubble", it) }
    }

    /** 将云 Tips 锚定到当前编辑器光标上方；保留服务层的既有定位接口。 */
    fun updateCloudTipsAnchor(screenX: Float, screenY: Float) =
        cloudSuggestions.updateEditorAnchor(screenX, screenY)

    private var smartSuggestionItems: List<String> = emptyList()
    private var smartSuggestionSelection: ((String) -> Unit)? = null

    /** 设备信息建议也只放进小精灵气泡，不再创建独立 Tips 悬浮窗。 */
    fun showSmartSuggestions(candidates: List<String>, onSelect: (String) -> Unit) {
        CloudSuggestionsView.hideAllFloatingTips()
        cloudSuggestions.show(emptyList())
        val prefs = context.getSharedPreferences(FloatingMascotService.PREFS, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(FloatingMascotService.KEY_ENABLED, false) &&
            android.provider.Settings.canDrawOverlays(context)
        smartSuggestionItems = if (enabled) candidates.take(3) else emptyList()
        smartSuggestionSelection = if (smartSuggestionItems.isNotEmpty()) onSelect else null
        if (!enabled) return
        val intent = Intent(context, FloatingMascotService::class.java).apply {
            action = if (smartSuggestionItems.isEmpty()) FloatingMascotService.ACTION_HIDE_TIPS else FloatingMascotService.ACTION_SHOW_TIPS
            putStringArrayListExtra(FloatingMascotService.EXTRA_TIP_LABELS, ArrayList(smartSuggestionItems))
            putIntegerArrayListExtra(FloatingMascotService.EXTRA_TIP_INDEXES, ArrayList(smartSuggestionItems.indices.toList()))
            putExtra(FloatingMascotService.ACTION_COLOR_SURFACE, palette.surface)
            putExtra(FloatingMascotService.ACTION_COLOR_TEXT, palette.text)
            putExtra(FloatingMascotService.ACTION_COLOR_CLOUD, palette.cloud)
            putExtra(FloatingMascotService.ACTION_COLOR_ACCENT, palette.accent)
            putExtra(FloatingMascotService.ACTION_COLOR_BORDER, palette.faint)
        }
        runCatching { ContextCompat.startForegroundService(context, intent) }
            .onFailure { android.util.Log.w("QingjianMascot", "Unable to update smart suggestion bubble", it) }
    }

    fun selectSmartSuggestion(index: Int): Boolean {
        val value = smartSuggestionItems.getOrNull(index) ?: return false
        val select = smartSuggestionSelection ?: return false
        smartSuggestionItems = emptyList()
        smartSuggestionSelection = null
        select(value)
        return true
    }

    /** 优先在现有剪贴板页内弹出号码卡片，避免启动 Activity 导致输入法窗口被系统隐藏。 */
    fun showPhoneActions(numbers: List<String>): Boolean {
        val clipboard = panelView as? ClipboardPanel ?: return false
        clipboard.showPhoneActions(numbers)
        return true
    }

    /** 打开 [kind]；拆词要带上那段文字 [text]。 */
    fun dispatchInternalKey(key: Key): Boolean {
        if (openPanel == PanelKind.WIFI) {
            return (panelView as? WifiPanel)?.handleInternalKey(key) == true
        }
        if (openPanel == PanelKind.NETWORK_EMOJI) {
            return (panelView as? NetworkEmojiPanel)?.handleInternalKey(key) == true
        }
        return false
    }

    /** Route clipboard shortcuts to the active Wi-Fi/network search editor instead of the host editor. */
    fun dispatchInternalEditShortcut(action: KeyboardView.EditShortcut): Boolean {
        if (openPanel == PanelKind.WIFI) {
            return (panelView as? WifiPanel)?.handleInternalEditShortcut(action) == true
        }
        if (openPanel == PanelKind.NETWORK_EMOJI) {
            return (panelView as? NetworkEmojiPanel)?.handleInternalEditShortcut(action) == true
        }
        return false
    }

    /** Wi-Fi floats above the normal toolbar/keyboard stack, matching TranslateBar's editor layer. */
    val wifiEditor: WifiPanel? get() = panelView as? WifiPanel
    val networkEmojiEditor: NetworkEmojiPanel? get() = panelView as? NetworkEmojiPanel

    fun showWifiKeyboard() {
        val active = panelView as? WifiPanel ?: return
        main.visibility = View.VISIBLE
        keyboard.animate().cancel()
        keyboard.translationX = 0f
        keyboard.translationY = 0f
        keyboard.scaleX = 1f
        keyboard.scaleY = 1f
        keyboard.alpha = 1f
        keyboard.visibility = View.VISIBLE
        bottomActions?.visibility = View.VISIBLE
        active.activateInput()
        main.requestLayout()
        active.requestLayout()
        active.invalidate()
    }

    fun showNetworkEmojiKeyboard() {
        val active = panelView as? NetworkEmojiPanel ?: return
        keyboard.animate().cancel()
        keyboard.translationX = 0f
        keyboard.translationY = 0f
        keyboard.alpha = 1f
        keyboard.visibility = View.VISIBLE
        bottomActions?.visibility = View.VISIBLE
        active.search()
        main.requestLayout()
        active.requestLayout()
        active.invalidate()
    }

    fun open(kind: PanelKind, text: String = "", hasSelection: Boolean = false) {
        panelTransitionGeneration++
        if (kind == PanelKind.NETWORK_EMOJI) {
            val query = text.trim().takeIf { it.isNotEmpty() }
            if (openPanel == PanelKind.EMOJI) {
                (panelView as? CatalogPanel)?.openNetworkEmoji(query)
                return
            }
            openingNetworkEmoji = true
            try {
                open(PanelKind.EMOJI, text, hasSelection)
            } finally {
                openingNetworkEmoji = false
            }
            return
        }
        floatingCandidateWindow?.hide()
        // Repeated taps on the already-open tool must not reconstruct its view or
        // reset its internal state. A different tool replaces the current one.
        if (openPanel == kind && panelView != null) {
            // 共用输入法图标栏的面板再次点击当前图标即可收起；网络表情入口则刷新当前分类。
            if (kind == PanelKind.NETWORK_EMOJI) {
                (panelView as? NetworkEmojiPanel)?.search()
            } else if (kind == PanelKind.DOWNLOAD_PRO || kind == PanelKind.WIFI ||
                kind == PanelKind.CLIPBOARD || kind == PanelKind.PHRASES) {
                close()
            }
            return
        }
        // Rapid toolbar taps can start a second transition before the first outgoing
        // panel has finished. Remove that older page first so only one outgoing page
        // and one active page can exist in the stack.
        outgoingPanelView?.let { outgoing ->
            outgoing.animate().cancel()
            if (outgoing.parent === stack) stack.removeView(outgoing)
            else if (outgoing.parent === main) main.removeView(outgoing)
        }
        outgoingPanelView = null
        // 清理此前被中断的切换遗留的面板 View。正常路径由动画结束回调移除旧页，
        // 但连续打开/返回或系统文件选择器切回输入法时，旧回调可能已被 cancel；
        // 只保留当前活动页，避免两个 PanelView 长期叠在一起导致内容互相穿透。
        removeOrphanedPanelViews()
        // 语音页也属于当前可见面板；切出语音页时必须把它作为真实动画源，
        // 不能先 close() 把键盘带回前景，否则会在两页之间闪一下键盘。
        val previousPanel = panelView ?: voiceView
        if (previousPanel != null) {
            // 所有页面切换都保留真实上一页作为动画源，不先 close() 把界面重置成键盘。
            previousPanel.animate()?.cancel()
            (previousPanel as? AiChatPanel)?.cancelGeneration()
            (previousPanel as? AiExpressionPanel)?.cancelGeneration()
            if (voiceView != null && voiceView !== previousPanel) {
                voiceView?.let(stack::removeView)
            }
            voiceView = null
            chatPanel = null
            expressionPanel = null
        } else {
            suppressFloatingRestore = true
            try {
                close()
            } finally {
                suppressFloatingRestore = false
            }
        }
        val header = bar.barHeight
        val panel = when (kind) {
            PanelKind.FUNCTIONS -> FunctionPanel(context, palette, actions, header, settings)
            PanelKind.DYNAMIC_BACKGROUND -> DynamicBackgroundPanel(context, palette, actions, header)
            PanelKind.KEY_EFFECTS -> KeyEffectsPanel(context, palette, actions, header)
            PanelKind.GARDEN -> GardenPanel(context, palette, actions, header)
            PanelKind.KEYBOARDS -> KeyboardPickerPanel(context, palette, actions, header, settings.layout)
            PanelKind.TOOLBAR -> ToolbarPanel(context, palette, actions, header, settings.toolbar)
            PanelKind.TOOLBAR_ICON_EFFECTS -> ToolbarIconEffectsPanel(context, palette, actions, header)
            PanelKind.WIFI -> WifiPanel(context, palette, actions, header) { showWifiKeyboard() }
            PanelKind.NETWORK_EMOJI -> CatalogPanel(
                context, palette, actions, header, PanelKind.EMOJI,
                leftThumb = settings.arrangement == Settings.Arrangement.LEFT_THUMB,
                initialNetworkQuery = text.takeIf { it.isNotBlank() },
                initialNetworkTab = true,
            )
            PanelKind.SYMBOLS, PanelKind.EMOJI -> CatalogPanel(
                context, palette, actions, header, kind,
                leftThumb = settings.arrangement == Settings.Arrangement.LEFT_THUMB,
                initialNetworkQuery = text.takeIf { openingNetworkEmoji && it.isNotBlank() },
                initialNetworkTab = openingNetworkEmoji,
            )
            PanelKind.CUSTOM_ANIMATIONS -> CustomAnimationPanel(context, palette, actions, header)
            PanelKind.CANDIDATES -> CandidateGrid(context, palette, actions, header, settings.candidateFontSize / 20f, bar.candidateTextStyleEngine)
            PanelKind.CONTEXT_TOOLS -> ContextToolsPanel(
                context, palette, header, text, hasSelection, aiChatGenerator,
                actions::insertAtCursor, actions::replaceSelectedText, actions::copyToClipboard, actions::closePanel,
            )
            PanelKind.AI_CHAT -> AiChatPanel(
                context, palette, header, text, aiChatGenerator, actions::replaceInputText, actions::undoInputReplacement, actions::closePanel, transparentBackground,
            )
            PanelKind.AI_EXPRESSION -> AiExpressionPanel(
                context, palette, header, text, onGenerateAiExpression, onCancelAiExpression, actions::replaceInputText, actions::undoInputReplacement, actions::closePanel, transparentBackground,
            )
            PanelKind.CLIPBOARD, PanelKind.PHRASES -> ClipboardPanel(
                context, palette, actions, header,
                phrasesFirst = kind == PanelKind.PHRASES,
                backdropRenderer = { canvas, frameTimeMs, panelScreenX, panelScreenY, scale ->
                    val rootLocation = IntArray(2)
                    val stackLocation = IntArray(2)
                    root.getLocationInWindow(rootLocation)
                    stack.getLocationInWindow(stackLocation)

                    // 先绘制根视图底色，再按面板屏幕坐标裁取 Stack 的真实动态背景层。
                    canvas.save()
                    canvas.translate(
                        rootLocation[0] - panelScreenX,
                        rootLocation[1] - panelScreenY,
                    )
                    root.background?.let { background ->
                        background.setBounds(0, 0, root.width, root.height)
                        background.draw(canvas)
                    }
                    canvas.restore()

                    canvas.save()
                    canvas.translate(
                        stackLocation[0] - panelScreenX,
                        stackLocation[1] - panelScreenY,
                    )
                    stack.drawBackdropLayers(canvas, scale, frameTimeMs)
                    canvas.restore()
                },
            )
            PanelKind.DOWNLOAD_PRO -> DownloadProPanel(context, palette, actions::closePanel) {
                bottomActions?.let { actions ->
                    if (actions.height > 0) actions.height else actions.measuredHeight
                } ?: 0
            }
            PanelKind.PIECES -> PiecesPanel(context, palette, actions, header, text)
            // 语音面板带着回调，由 [openVoice] 盖上
            PanelKind.VOICE -> return
        }
        cover(kind, panel, previousPanel)
    }

    /** 生成跨 Android 版本一致的磨砂底图：先缩小再高质量放大，避免依赖仅部分设备生效的 RenderEffect。 */
    private fun blurVoiceBackdrop(source: Bitmap, strength: Int): Bitmap {
        val width = source.width
        val height = source.height
        val scale = 1.2f + (strength.coerceIn(1, 50) - 1) / 49f * 4.8f
        // 保留低分辨率模糊底图，由 VoicePanel 的 FIT_XY 显示拉伸；
        // 不再把小图重新放大为全尺寸 Bitmap，减少一次大像素缓冲分配。
        val blurred = Bitmap.createScaledBitmap(
            source,
            (width / scale).toInt().coerceAtLeast(1),
            (height / scale).toInt().coerceAtLeast(1),
            true,
        )
        if (blurred !== source && !source.isRecycled) source.recycle()
        return blurred
    }

    /** 盖上语音面板：右边那块写 [actionLabel]，点各块接回 [actions]。 */
    fun openVoice(actionLabel: String, actions: VoicePanel.Actions): VoicePanel {
        // 不再先调用 close()：close 会先把键盘动画带回前景，再叠加语音页，
        // 快速切入时容易露出一帧键盘。直接以当前 Stack 作为磨砂过渡底图。
        // 语音背景本身会二次模糊，直接以约 1/3 分辨率绘制快照，避免
        // 全尺寸截图 + 缩小图 + 全尺寸模糊图短时间同时驻留造成内存峰值。
        val backdrop = runCatching {
            val w = stack.width
            val h = stack.height
            if (w <= 0 || h <= 0) null else {
                // 除固定缩小外再限制最长边，避免超高分辨率设备仍生成过大的采样图。
                val sampleScale = minOf(1f / 3f, 720f / maxOf(w, h).toFloat())
                val sampleW = (w * sampleScale).toInt().coerceAtLeast(1)
                val sampleH = (h * sampleScale).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(sampleW, sampleH, Bitmap.Config.ARGB_8888).also { bitmap ->
                    val canvas = Canvas(bitmap)
                    canvas.scale(sampleW.toFloat() / w, sampleH.toFloat() / h)
                    stack.draw(canvas)
                }
            }
        }.getOrNull()
        val voicePrefs = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
        val glassStrength = voicePrefs.getInt(VoicePanel.PREF_GLASS_STRENGTH, VoicePanel.DEFAULT_GLASS_STRENGTH).coerceIn(1, 50)
        val frostedBackdrop = backdrop?.let { bitmap ->
            runCatching { blurVoiceBackdrop(bitmap, glassStrength) }.getOrElse {
                if (!bitmap.isRecycled) bitmap.recycle()
                null
            }
        }

        // 背景快照完成后暂停底层逐键动效；close() 回场时统一恢复。
        keyboard.suspendEffectsForTransition(true)
        val leaving = listOfNotNull(panelView, outgoingPanelView, voiceView).distinct()
        leaving.forEach { old ->
            old.animate().cancel()
            (old as? AiChatPanel)?.cancelGeneration()
            (old as? AiExpressionPanel)?.cancelGeneration()
        }

        return VoicePanel(
            context, palette, actionLabel, actions, frostedBackdrop,
            VoicePanel.resolveAnimationStyle(context), transparentBackground, glassStrength,
        ).also { voice ->
            applyFontWeight(voice)
            voiceView = voice
            panelView = null
            outgoingPanelView = null
            chatPanel = null
            expressionPanel = null
            openPanel = PanelKind.VOICE
            bar.setAiMode(false)
            bar.setActivePanel(null)

            val enterDistance = 10f * context.resources.displayMetrics.density
            voice.alpha = 0f
            voice.translationY = enterDistance
            stack.addView(
                voice,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            leaving.forEach { old ->
                old.animate().alpha(0f).scaleX(1.012f).scaleY(1.012f)
                    .setDuration(220L)
                    .setInterpolator(android.view.animation.AccelerateDecelerateInterpolator())
                    .withEndAction {
                        // 快速切换后旧页面可能已重新成为当前页，旧回调不能再把它移除。
                        if (old !== panelView && old !== outgoingPanelView && old !== voiceView) {
                            if (old.parent === stack) stack.removeView(old)
                            else if (old.parent === main) main.removeView(old)
                        }
                    }
                    .start()
            }
            voice.animate().cancel()
            voice.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(240L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
                .withLayer()
                .start()
            overlay?.bringToFront()
            voice.bringToFront()
        }
    }

    /**
     * Remove stale panel siblings left behind when a previous transition was cancelled.
     * Keep only the currently owned panel/voice page; non-panel children such as the
     * shared background, edge overlay, keyboard host and floating editor are untouched.
     */
    private fun removeOrphanedPanelViews() {
        val keepPanel = panelView
        val keepVoice = voiceView
        fun clean(parent: ViewGroup) {
            for (index in parent.childCount - 1 downTo 0) {
                val child = parent.getChildAt(index)
                if (child is app.qingjian.inputmethod.panel.base.PanelView &&
                    child !== keepPanel && child !== keepVoice
                ) {
                    child.animate().cancel()
                    parent.removeView(child)
                }
            }
        }
        clean(stack)
        clean(main)
    }

    private fun cover(kind: PanelKind, panel: View, previousPanel: View? = null) {
        applyFontWeight(panel)

        // Wi-Fi 是插入 main 的浮动编辑条，不覆盖整块键盘。
        if (kind == PanelKind.WIFI) {
            // Wi-Fi 是浮动编辑条，仍需要保留顶部工具栏。
            bar.visibility = View.VISIBLE
            panelView = panel
            openPanel = kind
            bar.setAiMode(false)
            bar.setActivePanel(kind)
            main.visibility = View.VISIBLE
            keyboard.animate().cancel()
            keyboard.visibility = View.VISIBLE
            if (previousPanel != null) {
                // 从覆盖式面板切到 Wi-Fi 浮动编辑条时，键盘在面板下方同步淡入。
                keyboard.alpha = 0f
                keyboard.animate()
                    .alpha(1f)
                    .setDuration(190L)
                    .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0.9f, 0.2f, 1f))
                    .withLayer()
                    .withEndAction { keyboard.suspendEffectsForTransition(false) }
                    .start()
            } else {
                keyboard.alpha = 1f
            }
            bottomActions?.visibility = View.VISIBLE
            (panel as? app.qingjian.inputmethod.panel.base.PanelView)
                ?.useAnimatedBackground(transparentBackground)
            showEditor(panel)
            panel.alpha = 0f
            panel.translationY = -12f * context.resources.displayMetrics.density
            panel.animate().alpha(1f).translationY(0f).setDuration(210L)
                .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f)).withLayer().start()
            if (previousPanel != null) {
                outgoingPanelView = previousPanel
                previousPanel.animate().cancel()
                previousPanel.animate().alpha(0f)
                    .setDuration(180L)
                    .withLayer()
                    .withEndAction {
                        if (outgoingPanelView === previousPanel) outgoingPanelView = null
                        if (previousPanel !== panelView && previousPanel !== voiceView) {
                            if (previousPanel.parent === stack) stack.removeView(previousPanel)
                            else if (previousPanel.parent === main) main.removeView(previousPanel)
                        }
                    }.start()
            }
            overlay?.bringToFront()
            return
        }

        (panel as? app.qingjian.inputmethod.panel.base.PanelView)
            ?.useAnimatedBackground(transparentBackground || kind == PanelKind.KEYBOARDS)
        if (kind == PanelKind.CLIPBOARD || kind == PanelKind.PHRASES) {
            (panel as? app.qingjian.inputmethod.panel.base.PanelView)?.useHostEntranceAnimation()
        }
        if (kind == PanelKind.AI_CHAT && panel is AiChatPanel) chatPanel = panel
        if (kind == PanelKind.AI_EXPRESSION && panel is AiExpressionPanel) expressionPanel = panel
        val isAiWorkspace = kind == PanelKind.AI_CHAT || kind == PanelKind.AI_EXPRESSION ||
            kind == PanelKind.KEYBOARDS || kind == PanelKind.EMOJI || kind == PanelKind.NETWORK_EMOJI ||
            kind == PanelKind.DOWNLOAD_PRO || kind == PanelKind.CLIPBOARD || kind == PanelKind.PHRASES
        // AI 工作区/下载页沿用原有顶部工具栏；常用功能、符号及普通功能面板
        // 隐藏整条候选/工具栏视图，但保留布局高度，避免键盘层与动态背景发生跳动。
        bar.visibility = if (isAiWorkspace) View.VISIBLE else View.INVISIBLE
        bar.setAiMode(isAiWorkspace)
        bar.setActivePanel(kind)
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ).apply {
            if (isAiWorkspace || kind == PanelKind.DOWNLOAD_PRO) topMargin = bar.barHeight.toInt()
        }
        val clipboardEnterOffset = if (kind == PanelKind.CLIPBOARD || kind == PanelKind.PHRASES) {
            12f * context.resources.displayMetrics.density
        } else 0f
        panel.alpha = 0f
        panel.translationX = 0f
        panel.translationY = clipboardEnterOffset
        panel.scaleX = 0.99f
        panel.scaleY = 0.99f
        panelView = panel
        openPanel = kind
        main.visibility = View.VISIBLE
        keyboard.animate().cancel()
        keyboard.visibility = View.VISIBLE
        keyboard.translationX = 0f
        keyboard.translationY = 0f
        keyboard.scaleX = 1f
        keyboard.scaleY = 1f

        bottomActions?.visibility = View.VISIBLE
        bottomActions?.animate()?.cancel()
        if (isAiWorkspace) {
            bottomActions?.animate()?.alpha(0f)?.setDuration(180L)?.start()
        } else {
            bottomActions?.alpha = 1f
        }

        // 普通覆盖式面板必须始终把键盘层淡出；不能只在“键盘直开面板”时执行。
        // Wi-Fi 浮动编辑条会让键盘保持可见，因此从 Wi-Fi 切到下载等面板时尤其需要这一步。
        keyboard.animate().cancel()
        keyboard.suspendEffectsForTransition(true)
        keyboard.visibility = View.VISIBLE
        keyboard.translationX = 0f
        keyboard.translationY = 0f
        keyboard.scaleX = 1f
        keyboard.scaleY = 1f
        if (previousPanel == null) keyboard.alpha = 1f
        keyboard.animate()
            .alpha(0f)
            .setDuration(210L)
            .setInterpolator(android.view.animation.PathInterpolator(0.4f, 0f, 1f, 1f))
            .withLayer()
            .start()

        if (previousPanel != null) {
            // 页面间只交叠真实 View，不再截屏；旧页面的回调必须检查所有权。
            outgoingPanelView = previousPanel
            previousPanel.animate().cancel()
            stack.addView(panel, params)
            previousPanel.animate()
                .alpha(0f)
                .scaleX(1.008f)
                .scaleY(1.008f)
                .setDuration(220L)
                .setInterpolator(android.view.animation.PathInterpolator(0.4f, 0f, 1f, 1f))
                .withLayer()
                .withEndAction {
                    if (outgoingPanelView === previousPanel) outgoingPanelView = null
                    if (previousPanel !== panelView && previousPanel !== voiceView) {
                        if (previousPanel.parent === stack) stack.removeView(previousPanel)
                        else if (previousPanel.parent === main) main.removeView(previousPanel)
                    }
                }
                .start()
        } else {
            // 键盘直开面板时沿用相同的淡出路径；动态背景/磨砂层不被不透明底色遮挡。
            stack.addView(panel, params)
        }

        panel.animate().cancel()
        panel.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(if (kind == PanelKind.CLIPBOARD || kind == PanelKind.PHRASES) 280L else 240L)
            .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0.9f, 0.2f, 1f))
            .withLayer()
            .start()
        overlay?.bringToFront()
        panel.bringToFront()
    }

    /** 一直盖在最上面的一层（同步的边缘光）。放进 [stack] 而不是在外面再包一层：输入法的视图外面多包一层，键盘就贴到屏幕顶上去了。 */
    fun addOverlay(view: View) {
        overlay = view
        stack.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private var overlay: View? = null

    private var visibilityAnimationGeneration = 0

    /** 系统显示输入法窗口后执行轻量上浮淡入；不改变键盘内部子 View 的触摸区域。 */
    fun animateIn() {
        val generation = ++visibilityAnimationGeneration
        root.animate().cancel()
        val distance = 18f * context.resources.displayMetrics.density
        root.alpha = 0f
        root.translationY = distance
        root.scaleY = 0.985f
        root.pivotY = root.height.toFloat().coerceAtLeast(1f)
        root.animate()
            .alpha(1f)
            .translationY(0f)
            .scaleY(1f)
            .setDuration(230L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
            .withEndAction {
                if (generation == visibilityAnimationGeneration) {
                    root.alpha = 1f
                    root.translationY = 0f
                    root.scaleY = 1f
                }
            }
            .start()
    }

    /** 主动收起时先做短淡出，再让系统隐藏 IME；取消/重开会使旧回调失效。 */
    fun animateOut(onEnd: () -> Unit) {
        val generation = ++visibilityAnimationGeneration
        root.animate().cancel()
        root.animate()
            .alpha(0f)
            .translationY(14f * context.resources.displayMetrics.density)
            .scaleY(0.99f)
            .setDuration(155L)
            .setInterpolator(android.view.animation.AccelerateInterpolator(1.2f))
            .withLayer()
            .withEndAction {
                if (generation == visibilityAnimationGeneration) onEnd()
            }
            .start()
    }

    /** 系统因切换应用等原因直接隐藏时，清理动画状态供下次展开复用。 */
    fun cancelVisibilityAnimation() {
        visibilityAnimationGeneration++
        root.animate().cancel()
        root.alpha = 1f
        root.translationY = 0f
        root.scaleY = 1f
    }

    val view: View get() = root

    /** 编辑条（常用语编辑框、快捷翻译、Wi-Fi、网络表情搜索）摆在键盘上方；[editor] 为 null 收起。 */
    fun showEditor(editor: View?) {
        // 编辑器显示前同步一次动态/视频背景层，避免关闭功能面板后编辑条与键盘落到黑色衬底。
        if (editor != null) refreshDynamicBackground()
        // 编辑条必须放在 Stack 的 main 内容层中；高度动画只改变顶部编辑层，不替换键盘实例。
        val previous = main.getChildAt(0)?.takeIf { it is FloatingEditor }
        if (editor == null) {
            previous?.let { animateFloatingEditorHeight(it, expand = false, removeWhenCollapsed = true) }
            return
        }
        if (previous != null && previous !== editor) {
            editorHeightAnimator?.cancel()
            main.removeView(previous)
        }
        applyFontWeight(editor)
        if (editor.parent !== main) {
            main.addView(
                editor,
                0,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            animateFloatingEditorHeight(editor, expand = true)
        }
        if (editor is TranslateBar) {
            val it = editor
                // 以弹簧位移展开翻译条：先从工具栏上方进入，再自然回到零位；淡入/缩放不参与回弹。
                it.animate().cancel()
                it.alpha = 0f
                it.scaleY = 0.975f
                it.pivotY = 0f
                it.translationY = -it.resources.displayMetrics.density * 18f
                it.animate()
                    .alpha(1f)
                    .scaleY(1f)
                    .setDuration(190L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
                    .start()
                SpringAnimation(it, DynamicAnimation.TRANSLATION_Y, 0f).apply {
                    spring = SpringForce(0f).apply {
                        stiffness = SpringForce.STIFFNESS_MEDIUM
                        dampingRatio = 0.72f
                    }
                }.start()
        }
    }

    /**
     * 从功能面板直接切换到快捷翻译编辑条，不经过 close() 的键盘回场动画。
     * 旧面板在前景淡出，键盘与新编辑条在其下方同步就位，避免先闪出键盘再展开翻译条。
     */
    fun replacePanelWithEditor(editor: View) {
        val leaving = listOfNotNull(panelView, outgoingPanelView).distinct()
        main.visibility = View.VISIBLE
        keyboard.animate().cancel()
        keyboard.alpha = 0f
        keyboard.translationX = 0f
        keyboard.translationY = 0f
        keyboard.visibility = View.VISIBLE
        bottomActions?.animate()?.cancel()
        bottomActions?.alpha = 0f
        bottomActions?.translationX = 0f
        bottomActions?.visibility = View.VISIBLE
        bar.setAiMode(false)
        bar.setActivePanel(null)
        showEditor(editor)
        // 编辑条接管后让键盘与底部操作栏同步淡入，避免 alpha 从 0 突然跳到 1。
        keyboard.animate()
            .alpha(1f)
            .setDuration(210L)
            .setInterpolator(android.view.animation.PathInterpolator(0.2f, 0.9f, 0.2f, 1f))
            .withLayer()
            .withEndAction { keyboard.suspendEffectsForTransition(false) }
            .start()
        bottomActions?.animate()
            ?.alpha(1f)
            ?.setDuration(190L)
            ?.setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
            ?.withLayer()
            ?.start()
        leaving.forEach { old ->
            old.animate().cancel()
            old.animate()
                .alpha(0f)
                .scaleX(1.012f)
                .scaleY(1.012f)
                .setDuration(230L)
                .setInterpolator(android.view.animation.AccelerateDecelerateInterpolator())
                .withEndAction {
                    if (old !== panelView && old !== outgoingPanelView && old !== voiceView) {
                        if (old.parent === stack) stack.removeView(old)
                        else if (old.parent === main) main.removeView(old)
                    }
                }
                .start()
        }
        panelView = null
        outgoingPanelView = null
        voiceView = null
        chatPanel = null
        expressionPanel = null
        openPanel = null
        overlay?.bringToFront()
    }

    /** 刷新剪贴板管理面板；不重建页面，避免 Excel 连续粘贴时丢失面板状态。 */
    fun refreshClipboard() {
        if (openPanel == PanelKind.CLIPBOARD) (panelView as? ClipboardPanel)?.refreshClips()
    }

    fun refreshFunctions() {
        (panelView as? FunctionPanel)?.refreshState()
    }

    /** 文字效果面板实时改色/字号/字重：更新现有绘制器，不重建面板或候选栏。 */
    /** 图标滑块松手后只重绘候选栏工具栏；不重建当前设置面板。 */
    fun refreshToolbarIconEffects() {
        bar.refreshToolbarIconEffects()
    }

    fun refreshTextEffects(next: Settings) {
        // 每次选择预设都从最新 Preferences 快照重配键盘与候选栏的绘制引擎，
        // 并主动请求下一帧重绘，确保效果不只更新设置页预览。
        settings = next
        keyboard.refreshTextEffects(next)
        bar.setAdaptiveToolbarKeyTextColor(keyboard.toolbarKeyTextColor())
        bar.refreshTextEffects(next)
        floatingCandidateWindow?.refreshTextEffects(next)
        keyboard.postInvalidateOnAnimation()
        bar.postInvalidateOnAnimation()
        // 不回调整个设置面板 refreshState，避免滑块/选项点击时重置焦点与滚动状态。
    }

    /** 设置面板修改按键颜色后，立即刷新当前 KeyboardView 的 Painter。 */
    fun refreshKeyEffects() {
        keyboard.refreshKeyEffects()
        bar.setAdaptiveToolbarKeyTextColor(keyboard.toolbarKeyTextColor())
        // 颜色设置变更后立即按每个图标所在键帽重新采样，避免旧的整排统一色覆盖采样结果。
        bar.setAdaptiveToolbarColors(keyboard.toolbarIconBackgroundColors(bar.adaptiveToolbarSampleXs(), bar.width))
    }

    /** 按当前模式把候选帧送到候选栏或光标旁浮动框；工具栏始终留在原位置。 */
    fun showCompositionCandidates(
        preedit: String,
        candidates: List<Candidate>,
        animateCandidates: Boolean = true,
        allowed: Boolean = true,
    ) {
        if (!allowed) {
            lastFloatingPreedit = ""
            lastFloatingCandidates = emptyList()
            floatingCandidateWindow?.clear()
            bar.show("", emptyList(), false)
            return
        }
        suppressFloatingRestore = false
        lastFloatingPreedit = preedit
        lastFloatingCandidates = candidates.toList()
        val canUseFloating = settings.floatingCandidateWindow && !floating &&
            floatingCandidateWindow?.canDisplay == true
        if (canUseFloating) {
            // 先缓存候选；若编辑器暂未提供光标坐标，暂时保留原候选栏，避免候选消失。
            floatingCandidateWindow?.show(preedit, candidates, animateCandidates)
            if (openPanel == null && floatingCandidateWindow?.hasCursor == true && candidates.isNotEmpty()) {
                bar.show("", emptyList(), false)
            } else {
                bar.show(preedit, candidates, animateCandidates)
                if (openPanel != null) floatingCandidateWindow?.hide()
            }
        } else {
            floatingCandidateWindow?.hide()
            bar.show(preedit, candidates, animateCandidates)
        }
    }

    fun updateFloatingCandidateAnchor(info: android.view.inputmethod.CursorAnchorInfo, allowed: Boolean = true) {
        if (allowed && suppressFloatingRestore) {
            floatingCandidateWindow?.hide()
            bar.show("", emptyList(), false)
            return
        }
        if (allowed && settings.floatingCandidateWindow && !floating && openPanel == null &&
            floatingCandidateWindow?.canDisplay == true && lastFloatingCandidates.isNotEmpty()
        ) {
            floatingCandidateWindow?.show(lastFloatingPreedit, lastFloatingCandidates, false)
            floatingCandidateWindow?.updateCursor(info)
            if (floatingCandidateWindow?.hasCursor == true) {
                bar.show("", emptyList(), false)
            } else {
                bar.show(lastFloatingPreedit, lastFloatingCandidates, false)
            }
        } else if (!allowed) {
            // 私密输入时不保留上一个编辑器的候选快照或光标坐标。
            lastFloatingPreedit = ""
            lastFloatingCandidates = emptyList()
            floatingCandidateWindow?.clear()
            bar.show("", emptyList(), false)
        } else {
            floatingCandidateWindow?.hide()
            if (openPanel == null) bar.show(lastFloatingPreedit, lastFloatingCandidates, false)
        }
    }

    /** 空格/键盘横滑预选同步更新主候选栏与浮动候选栏的选中框。 */
    fun beginCandidateBrowsing() {
        bar.beginCandidateBrowsing()
        floatingCandidateWindow?.beginCandidateBrowsing()
    }

    fun setCandidateGestureSelection(index: Int) {
        bar.setGestureSelection(index)
        floatingCandidateWindow?.setGestureSelection(index)
    }

    fun hideFloatingCandidateWindow() = floatingCandidateWindow?.hide()

    /** 返回手势或浮窗收起按钮只关闭候选浮窗，不关闭输入法面板。 */
    fun dismissFloatingCandidateWindow(): Boolean {
        if (floatingCandidateWindow?.isShowing != true) return false
        suppressFloatingRestore = true
        floatingCandidateWindow?.hide()
        return true
    }

    fun clearFloatingCandidates() {
        lastFloatingPreedit = ""
        lastFloatingCandidates = emptyList()
        floatingCandidateWindow?.clear()
        bar.show("", emptyList(), false)
    }

    fun destroyFloatingCandidateWindow() = floatingCandidateWindow?.destroy()

    fun animateCandidateCommit(index: Int) {
        if (settings.floatingCandidateWindow && !floating && floatingCandidateWindow?.isShowing == true) {
            floatingCandidateWindow?.animateCandidateCommit(index)
        } else {
            bar.animateCandidateCommit(index)
        }
    }

    fun refreshFloatingCandidateWindow(allowed: Boolean = true) {
        if (!allowed) {
            lastFloatingPreedit = ""
            lastFloatingCandidates = emptyList()
            floatingCandidateWindow?.clear()
            bar.show("", emptyList(), false)
            return
        }
        if (suppressFloatingRestore || openPanel != null) {
            floatingCandidateWindow?.hide()
            return
        }
        if (settings.floatingCandidateWindow && !floating &&
            lastFloatingCandidates.isNotEmpty() && floatingCandidateWindow?.canDisplay == true
        ) {
            floatingCandidateWindow?.show(lastFloatingPreedit, lastFloatingCandidates, false)
            if (floatingCandidateWindow?.hasCursor == true) bar.show("", emptyList(), false)
            else bar.show(lastFloatingPreedit, lastFloatingCandidates, false)
        } else {
            floatingCandidateWindow?.hide()
            bar.show(lastFloatingPreedit, lastFloatingCandidates, false)
        }
    }

    /** 候选展开开着时换上这一帧的拼音与候选。 */
    fun showCandidates(preedit: String, candidates: List<Candidate>, singleChars: Boolean) {
        (panelView as? CandidateGrid)?.show(preedit, candidates, singleChars)
    }

    /**
     * 将字体粗细统一应用到面板内所有 TextView/EditText/Button，递归覆盖各功能面板的文本控件。
     * 保留控件原有的粗体语义；键盘键面与候选条由各自绘制器使用同一设置。
     */
    private fun applyFontWeight(view: View) {
        val selected = settings.fontWeight.typeface
        if (view is TextView) {
            view.typeface = Typeface.create(selected, if (view.typeface?.isBold == true) Typeface.BOLD else Typeface.NORMAL)
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) applyFontWeight(view.getChildAt(index))
        }
    }

    /**
     * 同一宿主页面在多个数字输入框之间切换时，恢复现有数字键盘视图。
     * 不创建 KeyboardView/InputPanel，不重置布局、候选栏或当前九宫格页状态。
     */
    fun retainNumericKeyboard() {
        if (openPanel != null) return
        keyboard.suspendEffectsForTransition(true)
        bar.setAiMode(false)
        bar.setActivePanel(null)
        main.visibility = View.VISIBLE
        keyboard.animate().cancel()
        keyboard.setLayerType(View.LAYER_TYPE_NONE, null)
        keyboard.translationX = 0f
        keyboard.translationY = 0f
        keyboard.alpha = 1f
        keyboard.visibility = View.VISIBLE
        bottomActions?.animate()?.cancel()
        bottomActions?.translationX = 0f
        bottomActions?.translationY = 0f
        bottomActions?.alpha = 1f
        root.invalidate()
        // 数字输入框复用当前键盘视图，不存在面板过渡；保持逐键特效处于可运行状态。
        keyboard.suspendEffectsForTransition(false)
    }

    /** 删除键优先取消正在进行的 AI 一键生成；返回 true 时不删除输入框文字。 */
    fun cancelAiGeneration(): Boolean = when (openPanel) {
        PanelKind.AI_CHAT -> chatPanel?.cancelGeneration() == true
        PanelKind.AI_EXPRESSION -> expressionPanel?.cancelGeneration() == true
        else -> false
    }

    /** 回到键盘；页面淡出与键盘淡入同步执行，避免直接移除造成闪断。 */
    fun close() {
        val transitionGeneration = ++panelTransitionGeneration
        val floatingEditorOpen = openPanel == PanelKind.WIFI
        val leaving = listOfNotNull(panelView, outgoingPanelView, voiceView).distinct()
        leaving.forEach { view ->
            view.animate().cancel()
            view.animate()
                .alpha(0f)
                .translationY(-34f * context.resources.displayMetrics.density)
                .scaleX(0.955f)
                .scaleY(0.955f)
                .setDuration(390L)
                .setInterpolator(android.view.animation.PathInterpolator(0.4f, 0f, 1f, 1f))
                .withLayer()
                .withEndAction {
                    // 旧页面的结束回调不得移除后来重新打开的同一个 View。
                    if (view !== panelView && view !== outgoingPanelView && view !== voiceView) {
                        if (view.parent === stack) stack.removeView(view)
                        else if (view.parent === main) main.removeView(view)
                    }
                }
                .start()
        }
        // 返回键盘时恢复候选/工具栏，VISIBLE 与面板期间的 INVISIBLE 成对管理。
        bar.visibility = View.VISIBLE
        bar.setAiMode(false)
        bar.setActivePanel(null)

        main.visibility = View.VISIBLE
        keyboard.animate().cancel()
        keyboard.setLayerType(View.LAYER_TYPE_NONE, null)
        keyboard.translationX = 0f
        keyboard.translationY = 0f
        keyboard.scaleX = 1f
        keyboard.scaleY = 1f
        keyboard.visibility = View.VISIBLE
        if (floatingEditorOpen) {
            val floatingEditor = main.getChildAt(0)?.takeIf { it is FloatingEditor }
            if (floatingEditor != null) {
                animateFloatingEditorHeight(floatingEditor, expand = false)
            } else {
                keyboard.suspendEffectsForTransition(false)
            }
        } else {
            // 键盘从功能页下方自然回场：轻微上浮并淡入，不重建 KeyboardView，
            // 动态背景与按键状态保持原样；没有离场页面时直接就位，避免无意义动画。
            val hasPanelTransition = leaving.isNotEmpty()
            val density = context.resources.displayMetrics.density
            keyboard.alpha = if (hasPanelTransition) 0f else 1f
            keyboard.translationY = if (hasPanelTransition) 48f * density else 0f
            keyboard.scaleX = if (hasPanelTransition) 0.965f else 1f
            keyboard.scaleY = if (hasPanelTransition) 0.925f else 1f
            keyboard.pivotY = keyboard.height.toFloat().coerceAtLeast(1f)
            if (hasPanelTransition) {
                // 等 Service 的 showKeyboard() 完成按键页同步后再启动回场动画；
                // 否则同一帧的键盘布局更新会吞掉初始位移，用户只看到面板瞬间消失。
                keyboard.postOnAnimation {
                    if (transitionGeneration != panelTransitionGeneration || openPanel != null) return@postOnAnimation
                    keyboard.animate().cancel()
                    keyboard.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(430L)
                        .setInterpolator(android.view.animation.PathInterpolator(0.18f, 0.82f, 0.22f, 1f))
                        .withLayer()
                        .withEndAction {
                            if (transitionGeneration == panelTransitionGeneration) {
                                keyboard.translationY = 0f
                                keyboard.scaleX = 1f
                                keyboard.scaleY = 1f
                                keyboard.suspendEffectsForTransition(false)
                            }
                        }
                        .start()
                }
            } else {
                keyboard.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(0L)
                    .withEndAction { keyboard.suspendEffectsForTransition(false) }
                    .start()
            }
        }

        bottomActions?.animate()?.cancel()
        bottomActions?.visibility = View.VISIBLE
        bottomActions?.alpha = if (floatingEditorOpen) 1f else 0f
        bottomActions?.translationX = 0f
        bottomActions?.translationY = 0f
        if (!floatingEditorOpen) {
            bottomActions?.animate()
                ?.alpha(1f)
                ?.translationY(0f)
                ?.setDuration(if (leaving.isNotEmpty()) 190L else 0L)
                ?.setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
                ?.start()
        }

        // 关闭动作会立即释放页面所有权；动画结束回调只负责移除已失去所有权的旧页。
        panelView = null
        outgoingPanelView = null
        voiceView = null
        chatPanel = null
        expressionPanel = null
        openPanel = null
        main.requestLayout()
        refreshFloatingCandidateWindow()
    }

    /** 先量键盘那一块，面板一律量成同样高；MATCH_PARENT 在输入法窗口里会撑满整屏。 */
    private class ChatOverlay(
        context: Context,
        panel: View,
        candidateBar: View,
        candidateHeight: Int,
    ) : LinearLayout(context) {
        init {
            orientation = VERTICAL
            addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            addView(candidateBar, LayoutParams(LayoutParams.MATCH_PARENT, candidateHeight))
        }
    }

    private class Stack(
        context: Context,
        private val main: View,
        private val keyboard: KeyboardView,
        initialEffectBackground: FlowingKeyboardBackgroundDrawable?,
        videoUri: String?,
        videoAlpha: Float,
        videoBrightness: Int,
        videoBlur: Int,
        private val videoFilterModeProvider: () -> Int,
        private val videoBottomExtension: Int,
        private val contrastTextIsLight: Boolean,
        private val onAnyPanelTouch: () -> Unit,
        private val onVideoLuminance: (Float) -> Unit,
    ) : FrameLayout(context) {
        override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                runCatching { onAnyPanelTouch() }
            }
            return super.dispatchTouchEvent(event)
        }
        private val contrastVeil = View(context).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
        private var lastContrastVeilColor = Color.BLACK
        private var lastContrastVeilAlpha = 0f
        private var effectBackgroundView: View? = initialEffectBackground?.let { makeEffectBackgroundView(context, it, videoBlur) }
        // 用固定数组比较度量结果；仅尺寸真正变化时才构造诊断字符串。
        private val lastVideoMeasureValues = IntArray(8) { Int.MIN_VALUE }

        fun refreshEdgeHighlight() {
            // The edge highlight is now owned by the outer IME frame; its preference listener rebuilds it.
            invalidate()
        }

        /** 视频/光效与内容之间的自适应衬层，统一保护文字、按键字母和图标的对比度。 */
        fun updateBackgroundContrast(luminance: Float?) {
            if (luminance == null) {
                if (lastContrastVeilAlpha > 0f) {
                    lastContrastVeilAlpha = 0f
                    contrastVeil.alpha = 0f
                    contrastVeil.invalidate()
                }
                return
            }
            val level = luminance.coerceIn(0f, 1f)
            val veilColor = if (contrastTextIsLight) Color.BLACK else Color.WHITE
            val amount = if (contrastTextIsLight) {
                (0.06f + (level - 0.34f).coerceAtLeast(0f) * 0.24f).coerceIn(0.06f, 0.22f)
            } else {
                (0.06f + (0.62f - level).coerceAtLeast(0f) * 0.24f).coerceIn(0.06f, 0.22f)
            }
            // 视频亮度采样可能连续回调；忽略肉眼不可见的微小抖动，减少整层无效重绘。
            if (veilColor == lastContrastVeilColor &&
                kotlin.math.abs(amount - lastContrastVeilAlpha) < 0.012f
            ) return
            lastContrastVeilColor = veilColor
            lastContrastVeilAlpha = amount
            contrastVeil.setBackgroundColor(veilColor)
            contrastVeil.alpha = amount
            contrastVeil.invalidate()
        }
        private fun makeEffectBackgroundView(ctx: Context, drawable: FlowingKeyboardBackgroundDrawable, blurDp: Int): View =
            object : View(ctx) {
                init {
                    background = drawable
                    if (android.os.Build.VERSION.SDK_INT >= 31) {
                        val radius = blurDp.coerceIn(0, 30) * resources.displayMetrics.density
                        setRenderEffect(if (radius > 0f) {
                            android.graphics.RenderEffect.createBlurEffect(radius, radius, android.graphics.Shader.TileMode.CLAMP)
                        } else null)
                    }
                }

                private fun syncDrawableVisibility() {
                    drawable.setVisible(
                        isAttachedToWindow && isShown && windowVisibility == View.VISIBLE,
                        false,
                    )
                }

                override fun onAttachedToWindow() {
                    super.onAttachedToWindow()
                    syncDrawableVisibility()
                }

                override fun onDetachedFromWindow() {
                    drawable.setVisible(false, false)
                    super.onDetachedFromWindow()
                }

                override fun onVisibilityChanged(changedView: View, visibility: Int) {
                    super.onVisibilityChanged(changedView, visibility)
                    syncDrawableVisibility()
                }

                override fun onWindowVisibilityChanged(visibility: Int) {
                    super.onWindowVisibilityChanged(visibility)
                    syncDrawableVisibility()
                }
            }

        fun updateEffectBackground(drawable: FlowingKeyboardBackgroundDrawable?, blurDp: Int) {
            effectBackgroundView?.let { oldView ->
                removeView(oldView)
                (oldView.background as? FlowingKeyboardBackgroundDrawable)?.dispose()
            }
            effectBackgroundView = drawable?.let { makeEffectBackgroundView(this.context, it, blurDp) }
            effectBackgroundView?.let {
                addView(it, 0, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.TOP,
                ))
            }
            requestLayout()
            invalidate()
        }

        private val fireflyOverlay = object : View(context) {
            init {
                setBackgroundColor(Color.TRANSPARENT)
                isClickable = false
                isFocusable = false
            }
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                keyboard.drawFireflyOverlay(canvas)
            }
        }

                private val snowfallPrefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
        private val christmasThemePrefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
        private val christmasTheme = ChristmasTheme(context).apply {
            paused = true
            scene.visibility = View.GONE
            snow.visibility = View.GONE
        }
        private val christmasThemeConfigured get() =
            christmasThemePrefs.getBoolean("keyboard_key_effects_master", true) &&
                christmasThemePrefs.getBoolean("keyboard_key_christmas_theme", false)
        private val snowfallView = SnowfallView(context).apply {
            setPowerSaving((context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isPowerSaveMode == true)
            paused = true
            visibility = View.GONE
        }
        private fun refreshSnowfall() {
            val enabled = snowfallPrefs.getBoolean("keyboard_key_effects_master", true) &&
                snowfallPrefs.getBoolean("keyboard_key_snowfall", false) &&
                !christmasThemeConfigured &&
                keyboard.visibility == View.VISIBLE && main.visibility == View.VISIBLE
            snowfallView.visibility = if (enabled) View.VISIBLE else View.GONE
            snowfallView.paused = !enabled
            if (enabled) snowfallView.invalidate()
        }

        private fun refreshChristmasTheme() {
            val enabled = christmasThemeConfigured &&
                keyboard.visibility == View.VISIBLE && main.visibility == View.VISIBLE
            christmasTheme.scene.visibility = if (enabled) View.VISIBLE else View.GONE
            christmasTheme.snow.visibility = if (enabled) View.VISIBLE else View.GONE
            christmasTheme.paused = !enabled
            if (enabled) {
                christmasTheme.scene.invalidate()
                christmasTheme.snow.invalidate()
            }
        }

private val spiderOverlay = object : View(context) {
            init {
                setBackgroundColor(Color.TRANSPARENT)
                isClickable = false
                isFocusable = false
            }
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                keyboard.drawSpiderOverlay(canvas)
            }
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            keyboard.setFireflyOverlayGeometry(
                width, height, keyboard.left.toFloat(), keyboard.top.toFloat(),
            ) { fireflyOverlay.invalidate() }
            keyboard.setSpiderOverlayGeometry(
                width, height, keyboard.left.toFloat(), keyboard.top.toFloat(),
            ) { spiderOverlay.invalidate() }
 
            snowfallView.layout(0, 0, width, height)
            christmasTheme.scene.layout(
                keyboard.left, keyboard.top, keyboard.right, keyboard.bottom,
            )
            christmasTheme.snow.layout(
                keyboard.left, keyboard.top, keyboard.right, keyboard.bottom,
            )
            refreshSnowfall()
            refreshChristmasTheme()
        }

        private var currentVideoUri: String? = videoUri?.takeIf { it.isNotBlank() }
        private var videoBackground: DynamicVideoBackgroundView? = currentVideoUri?.let {
            DynamicVideoBackgroundView(context, Uri.parse(it), videoAlpha, videoBlur, videoFilterModeProvider()).apply {
                onAverageLuminance = { luminance ->
                    onVideoLuminance(luminance)
                    updateBackgroundContrast(luminance)
                }
            }
        }
        private var videoTint: View? = makeVideoTint(context, currentVideoUri, videoBrightness)

        /** 只绘制底层视频、色调与对比度衬层，跳过 main，避免递归采样工具栏自身。 */
        fun drawBackdropLayers(
            canvas: Canvas,
            scale: Float,
            frameTimeMs: Long = SystemClock.uptimeMillis(),
        ) {
            effectBackgroundView?.let { effectView ->
                val drawable = effectView.background as? FlowingKeyboardBackgroundDrawable
                if (drawable != null) {
                    drawable.withFrameTime(frameTimeMs) { drawChild(canvas, effectView, drawingTime) }
                } else {
                    drawChild(canvas, effectView, drawingTime)
                }
            }
            val video = videoBackground
            if (video != null && video.isAvailable) {
                val snapshotWidth = (width * scale).toInt().coerceAtLeast(1)
                val snapshotHeight = (height * scale).toInt().coerceAtLeast(1)
                val snapshot = runCatching { video.getBitmap(snapshotWidth, snapshotHeight) }.getOrNull()
                if (snapshot != null) {
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                        alpha = (video.alpha * 255f).toInt().coerceIn(0, 255)
                    }
                    canvas.drawBitmap(snapshot, null, android.graphics.RectF(0f, 0f, width.toFloat(), height.toFloat()), paint)
                    snapshot.recycle()
                }
            }
            videoTint?.let { drawChild(canvas, it, drawingTime) }
            drawChild(canvas, contrastVeil, drawingTime)
        }

        fun updateVideoBackground(uri: String?, alpha: Float, brightness: Int, blur: Int) {
            val normalizedUri = uri?.takeIf { it.isNotBlank() }
            if (normalizedUri != currentVideoUri) {
                videoBackground?.let { removeView(it) }
                currentVideoUri = normalizedUri
                videoBackground = normalizedUri?.let {
                    DynamicVideoBackgroundView(context, Uri.parse(it), alpha, blur, videoFilterModeProvider()).apply {
                        onAverageLuminance = { luminance ->
                    onVideoLuminance(luminance)
                    updateBackgroundContrast(luminance)
                }
                    }
                }
                videoBackground?.let {
                    addView(it, if (effectBackgroundView != null) 1 else 0, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        Gravity.TOP,
                    ))
                }
                AppLog.info("[VIDEO_BG_DIAG] video source changed enabled=${normalizedUri != null} viewCreated=${videoBackground != null}")
            } else {
                videoBackground?.updateAppearance(alpha, blur, videoFilterModeProvider())
            }
            videoTint?.let(::removeView)
            videoTint = makeVideoTint(context, normalizedUri, brightness)
            videoTint?.let {
                addView(it, (if (effectBackgroundView != null) 1 else 0) + if (videoBackground != null) 1 else 0, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.TOP,
                ))
            }
            requestLayout()
            invalidate()
        }

        private fun makeVideoTint(context: Context, uri: String?, brightness: Int): View? = uri?.let {
            View(context).apply {
                val amount = (kotlin.math.abs(brightness - 100) / 100f * 0.55f).coerceIn(0f, 0.55f)
                setBackgroundColor(if (brightness < 100) Color.BLACK else Color.WHITE)
                alpha = amount
            }
        }

        init {
            effectBackgroundView?.let {
                addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP))
            }
            videoBackground?.let {
                addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP))
            }
            videoTint?.let {
                addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.TOP))
            }
            // 对比度衬层位于视频/光效上方、所有文字与图标下方。
            addView(contrastVeil, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.TOP,
            ))
            // 圣诞夜景放在内容层后面；圣诞飘雪稍后移到最上层。
            christmasTheme.attach(this)
            // The keyboard content must be a child of the overlay container.
            addView(main, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP,
            ))
            // 透明、不可触摸的粒子层覆盖 Stack 全尺寸；功能子面板仍会自然绘制在其上方。
            addView(fireflyOverlay, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.TOP,
            ))
            // 蜘蛛覆盖层仅补画候选栏/工具栏区域，键盘内部仍由 KeyboardView 原层绘制。
            addView(spiderOverlay, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.TOP,
            ))
            addView(snowfallView, FrameLayout.LayoutParams(0, 0, Gravity.TOP))
            // 圣诞雪花位于所有按键与其他粒子层之上，但不拦截按键触摸。
            removeView(christmasTheme.snow)
            addView(christmasTheme.snow, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.TOP,
            ))
            keyboard.setOnTouchListener { source, event ->
                snowfallView.feed(event, source)
                christmasTheme.feed(event, source)
                false
            }
            keyboard.snowfallGust = { if (snowfallView.isShown) snowfallView.gust() }
            keyboard.christmasKeyEffect = { x, y ->
                if (christmasTheme.scene.isShown) christmasTheme.onKey(x, y)
            }
        }

        private fun Int?.orZero() = this ?: 0

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            measureChild(main, widthMeasureSpec, heightMeasureSpec)
            val contentWidth = MeasureSpec.makeMeasureSpec(main.measuredWidth, MeasureSpec.EXACTLY)
            // 视频层延伸到 root 为导航栏预留的底部 inset；宽度严格跟随实际面板内容宽度。
            val videoHeight = MeasureSpec.makeMeasureSpec(
                main.measuredHeight + videoBottomExtension,
                MeasureSpec.EXACTLY,
            )
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child === main) continue
                if (child === effectBackgroundView || child === videoBackground || child === videoTint) {
                    child.measure(contentWidth, videoHeight)
                    continue
                }
                if (child === fireflyOverlay) {
                    child.measure(contentWidth, MeasureSpec.makeMeasureSpec(main.measuredHeight, MeasureSpec.EXACTLY))
                    continue
                }
                if (child === spiderOverlay) {
                    child.measure(contentWidth, MeasureSpec.makeMeasureSpec(main.measuredHeight, MeasureSpec.EXACTLY))
                    continue
                }
                if (child is CloudSuggestionsView) {
                    // 悬浮 Tips 自己测量高度，不参与候选栏/键盘的垂直排版。
                    measureChild(child, widthMeasureSpec, heightMeasureSpec)
                    continue
                }
                val childHeight = if (child is ChatOverlay) {
                    (main.measuredHeight - (main as? LinearLayout)?.getChildAt(2)?.measuredHeight.orZero()).coerceAtLeast(0)
                } else main.measuredHeight
                child.measure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(childHeight, MeasureSpec.EXACTLY))
            }
            setMeasuredDimension(main.measuredWidth, main.measuredHeight)
            val values = lastVideoMeasureValues
            val stackWidth = measuredWidth
            val stackHeight = measuredHeight
            val mainWidth = main.measuredWidth
            val mainHeight = main.measuredHeight
            val videoWidth = videoBackground?.measuredWidth ?: 0
            val videoMeasuredHeight = videoBackground?.measuredHeight ?: 0
            val tintWidth = videoTint?.measuredWidth ?: 0
            val tintHeight = videoTint?.measuredHeight ?: 0
            val changed = values[0] != stackWidth || values[1] != stackHeight ||
                values[2] != mainWidth || values[3] != mainHeight ||
                values[4] != videoWidth || values[5] != videoMeasuredHeight ||
                values[6] != tintWidth || values[7] != tintHeight
            if (changed) {
                values[0] = stackWidth
                values[1] = stackHeight
                values[2] = mainWidth
                values[3] = mainHeight
                values[4] = videoWidth
                values[5] = videoMeasuredHeight
                values[6] = tintWidth
                values[7] = tintHeight
                AppLog.info("[VIDEO_BG_DIAG] stack=${stackWidth}x${stackHeight} main=${mainWidth}x${mainHeight} video=${videoWidth}x${videoMeasuredHeight} tint=${tintWidth}x${tintHeight} bottomExtension=$videoBottomExtension")
            }
        }
    }

    /**
     * 导航栏高度变了（换了手势 / 三键导航）：输入法进程不一定重建视图，留着旧的底边，三键的导航栏会盖住最下一排键。
     * 服务每次弹键盘时问一次，变了就重建。
     */
    fun stale(): Boolean = navigationBarHeight(context) != bottomInset

    /** 系统导航栏 / 手势条的高度。输入法窗口自己收不到这份 inset，从窗口度量里取。 */
    private fun navigationBarHeight(context: Context): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return context.getSystemService(WindowManager::class.java).currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        }
        val id = context.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) context.resources.getDimensionPixelSize(id) else 0
    }
}
