package app.qingjian.inputmethod.panel

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 语音频谱动效。基础样式与新增的五种排列共用 48 段真实 FFT 频带；
 * 物理样式另用 18 个聚合频带驱动弹簧、粒子和流体运动。
 * 所有绘制都在 View 帧回调中完成，不在识别线程里创建画布对象或额外分析音频。
 */
class PhysicsWaveView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    enum class Style { SPECTRUM_BARS, RING_SPECTRUM, SPRING_BARS, GRAVITY_BALLS, PEAK_HOLD, ELASTIC_STRING, GLOW_ORBS, SPHERICAL_PARTICLE_MESH, FLOWING_RIBBONS, REALTIME_WAVEFORM, WAVEFORM_SPECTRUM, MIRRORED_BARS, DUAL_LAYER_BARS, PARTICLE_MATRIX, STEPPED_BARS, PERSPECTIVE_TUNNEL }

    private var previousStyle: Style? = null
    private var styleTransitionStart = 0L
    private val transitionPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    var style = Style.SPRING_BARS
        set(value) {
            if (field == value) return
            previousStyle = field
            styleTransitionStart = System.nanoTime()
            field = value
            resetState()
            invalidate()
        }
    var listening = false
        set(value) {
            field = value
            if (!value) {
                waveform.fill(0f)
                waveRms = 0f
                wavePeak = 0f
            }
            postInvalidateOnAnimation()
        }
    var color: Int = 0xFF3B82F6.toInt()
        set(value) { field = value; invalidate() }

    /** 0 为原有动态彩虹；1–5 为用户选择的固定渐变色带。 */
    var spectrumGradient: Int = 0
        set(value) { field = value.coerceIn(0, 11); invalidate() }

    private val count = 65
    private val levels = FloatArray(count)
    private val pos = FloatArray(count)
    private val velocity = FloatArray(count)
    private val peaks = FloatArray(count)
    private val peakVelocity = FloatArray(count)
    private val peakHold = FloatArray(count)
    private val fft = FloatArray(65)
    private val smoothFft = FloatArray(65)
    // 48 段真实频谱的峰值保持状态，与18段物理弹簧状态分离。
    private val spectrumPeaks = FloatArray(65)
    private val spectrumPeakHold = FloatArray(65)
    private val spectrumTrail = FloatArray(65)
    private val particlePhases = FloatArray(36) { i -> i * 2.3999632f }
    private val waveform = FloatArray(128)
    private val smoothWaveform = FloatArray(128)
    private var waveRms = 0f
    private var wavePeak = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()
    private val density = resources.displayMetrics.density
    private val hueSeed = kotlin.random.Random.nextFloat() * 360f
    // 光球径向渐变只创建一次；每帧仅更新矩阵，避免18个 Shader 高频分配。
    private val orbShaderMatrix = Matrix()
    private val orbShaders = Array(count) { index ->
        val c = physicalColor(index)
        android.graphics.RadialGradient(
            0f, 0f, 1.65f,
            intArrayOf(0xFFF8FDFF.toInt(), c, (c and 0x00FFFFFF) or 0x33000000),
            floatArrayOf(0f, 0.42f, 1f), android.graphics.Shader.TileMode.CLAMP,
        )
    }
    private var lastFrame = 0L
    private var time = 0f
    private val gravity = 14f

    init {
        // BlurMaskFilter 用于复刻 53 号的柔和外发光；软件图层避免硬件画布忽略模糊。
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }

    fun update(values: FloatArray) {
        for (i in 0 until count) levels[i] = (if (i < values.size) values[i] else 0f).coerceIn(0f, 1f)
        postInvalidateOnAnimation()
    }

    /**
     * 重新映射语音频谱：舍弃最底部与最顶部各 5 个极端频带，只取中间 38 段；
     * 将中频主体插值铺满 48 个显示柱，并对较弱的中高频做温和补偿。
     * 平方根压缩提升轻声/齿音细节，噪声门抑制静音底噪，避免高频柱长期趴底。
     */
    fun updateSpectrum(values: FloatArray) {
        if (values.isEmpty()) {
            fft.fill(0f)
            levels.fill(0f)
            postInvalidateOnAnimation()
            return
        }
        val firstBand = min(5, values.lastIndex)
        val lastBand = max(firstBand, values.lastIndex - 5)
        val usableSpan = (lastBand - firstBand).coerceAtLeast(0).toFloat()
        val center = fft.size / 2
        // 65 根频谱：中心为最低频，向左右两端依次排列更高频；右侧频带严格镜像到左侧。
        for (distance in 0..center) {
            val position = distance.toFloat() / center.coerceAtLeast(1)
            val sourcePosition = firstBand + usableSpan * position
            val lower = sourcePosition.toInt().coerceIn(firstBand, lastBand)
            val upper = (lower + 1).coerceAtMost(lastBand)
            val fraction = sourcePosition - lower
            val raw = values[lower].coerceIn(0f, 1f) +
                (values[upper].coerceIn(0f, 1f) - values[lower].coerceIn(0f, 1f)) * fraction
            val gated = ((raw - 0.014f) / 0.986f).coerceIn(0f, 1f)
            val compressed = sqrt(gated)
            val upperMidLift = 0.94f + position * 0.42f
            val level = (compressed * upperMidLift).coerceIn(0f, 1f)
            fft[center + distance] = level
            fft[center - distance] = level
        }
        // 物理动效（弹跳球、光球等）与柱形/环形效果使用同一份 65 段镜像频谱。
        for (i in levels.indices) levels[i] = fft[i]
        postInvalidateOnAnimation()
    }

    fun updateWaveform(samples: FloatArray, rms: Float, peak: Float) {
        // 音频回调频繁执行，直接做数组边界判断，避免 getOrElse 的默认 lambda 路径。
        for (i in waveform.indices) waveform[i] = (if (i < samples.size) samples[i] else 0f).coerceIn(-1f, 1f)
        waveRms = rms.coerceIn(0f, 1f)
        wavePeak = peak.coerceIn(0f, 1f)
        postInvalidateOnAnimation()
    }

    private fun resetState() {
        pos.fill(0f); velocity.fill(0f); peaks.fill(0f); peakVelocity.fill(0f); peakHold.fill(0f)
        smoothFft.fill(0f)
        spectrumPeaks.fill(0f); spectrumPeakHold.fill(0f); spectrumTrail.fill(0f)
        waveform.fill(0f); smoothWaveform.fill(0f)
        waveRms = 0f; wavePeak = 0f
        lastFrame = 0L
    }

    private fun isPhysicsStyle(value: Style = style): Boolean = when (value) {
        Style.SPRING_BARS, Style.GRAVITY_BALLS, Style.PEAK_HOLD,
        Style.ELASTIC_STRING, Style.GLOW_ORBS -> true
        else -> false
    }

    private fun target(i: Int): Float {
        if (!listening) return 0.035f
        return max(levels[i], 0.07f + 0.03f * sin(time * 2.2f + i * 0.9f))
    }

    private fun step(dt: Float) {
        if (style == Style.GRAVITY_BALLS) {
            for (i in 0 until count) {
                velocity[i] -= gravity * dt
                pos[i] += velocity[i] * dt
                if (pos[i] < 0f) {
                    pos[i] = 0f
                    velocity[i] = -velocity[i] * 0.55f
                    if (velocity[i] < 0.35f) velocity[i] = 0f
                }
                if (listening && levels[i] > 0.15f && pos[i] < levels[i] * 0.5f) {
                    val kick = sqrt(2f * gravity * levels[i])
                    if (velocity[i] < kick * 0.5f) velocity[i] = kick
                }
            }
        } else {
            val k = when (style) {
                Style.SPRING_BARS -> 220f
                Style.PEAK_HOLD -> 300f
                Style.ELASTIC_STRING -> 140f
                else -> 120f
            }
            val damping = when (style) {
                Style.SPRING_BARS -> 15f
                Style.PEAK_HOLD -> 26f
                Style.ELASTIC_STRING -> 9f
                else -> 12f
            }
            val coupling = when (style) {
                Style.SPRING_BARS -> 60f
                Style.ELASTIC_STRING -> 220f
                Style.PEAK_HOLD -> 0f
                else -> 30f
            }
            for (i in 0 until count) {
                val left = pos[max(0, i - 1)]
                val right = pos[min(count - 1, i + 1)]
                val acceleration = k * (target(i) - pos[i]) - damping * velocity[i] +
                    coupling * (left + right - 2f * pos[i])
                velocity[i] += acceleration * dt
                pos[i] += velocity[i] * dt
            }
        }
        if (style == Style.PEAK_HOLD) {
            for (i in 0 until count) {
                if (pos[i] >= peaks[i]) {
                    peaks[i] = pos[i]; peakVelocity[i] = 0f; peakHold[i] = 0.35f
                } else if (peakHold[i] > 0f) {
                    peakHold[i] -= dt
                } else {
                    peakVelocity[i] -= 3.2f * dt
                    peaks[i] += peakVelocity[i] * dt
                    if (peaks[i] < pos[i]) { peaks[i] = pos[i]; peakVelocity[i] = 0f }
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val now = System.nanoTime()
        val dt = if (lastFrame == 0L) 0f else ((now - lastFrame) / 1e9f).coerceAtMost(1f / 30f)
        lastFrame = now
        time += dt
        // 轻声起音更快跟手，尾音保留较柔和的回落，避免频谱抖动或迟钝。
        val attack = (1.0 - kotlin.math.exp((-dt / 0.032f).toDouble())).toFloat()
        val release = (1.0 - kotlin.math.exp((-dt / 0.15f).toDouble())).toFloat()
        for (i in smoothFft.indices) {
            val blend = if (fft[i] > smoothFft[i]) attack else release
            smoothFft[i] += (fft[i] - smoothFft[i]) * blend
        }
        for (i in smoothWaveform.indices) {
            val blend = if (abs(waveform[i]) > abs(smoothWaveform[i])) attack else release
            smoothWaveform[i] += (waveform[i] - smoothWaveform[i]) * blend
        }
        // 双层频谱的后景采用独立慢衰减轨迹，前景仍紧跟实时 FFT。
        for (i in spectrumTrail.indices) {
            spectrumTrail[i] = if (smoothFft[i] >= spectrumTrail[i]) smoothFft[i]
                else max(smoothFft[i], spectrumTrail[i] - dt * 0.48f)
        }
        if (style == Style.PEAK_HOLD) {
            for (i in smoothFft.indices) {
                val level = smoothFft[i]
                if (level >= spectrumPeaks[i]) {
                    spectrumPeaks[i] = level
                    spectrumPeakHold[i] = 0.62f
                } else if (spectrumPeakHold[i] > 0f) {
                    spectrumPeakHold[i] = (spectrumPeakHold[i] - dt).coerceAtLeast(0f)
                } else {
                    // 峰值缓慢回落，但始终不低于当前频谱柱，避免出现倒挂。
                    spectrumPeaks[i] = max(level, spectrumPeaks[i] - dt * 0.42f)
                }
            }
        }
        if (isPhysicsStyle()) {
            var remaining = dt
            while (remaining > 0f) {
                val h = min(remaining, 1f / 120f)
                step(h)
                remaining -= h
            }
        }
        // 所有样式统一限制在面板中央 80% 宽度，左右各留 10% 安全边距。
        // 物理类样式只额外压缩垂直绘制区域，避免波形与底部操作按钮重叠。
        val previous = previousStyle
        val transition = if (previous == null) 1f else
            ((now - styleTransitionStart) / 350_000_000f).coerceIn(0f, 1f)
        if (previous != null && transition < 1f) {
            transitionPaint.alpha = ((1f - transition) * 255f).toInt().coerceIn(0, 255)
            val oldLayer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), transitionPaint)
            drawStyle(canvas, previous)
            canvas.restoreToCount(oldLayer)
            transitionPaint.alpha = (transition * 255f).toInt().coerceIn(0, 255)
            val newLayer = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), transitionPaint)
            drawStyle(canvas, style)
            canvas.restoreToCount(newLayer)
        } else {
            previousStyle = null
            transitionPaint.alpha = 255
            drawStyle(canvas, style)
        }
        transitionPaint.alpha = 255

        // 音频回调只更新目标频谱；录音期间由显示刷新节奏持续推进平滑滤波和粒子动画，避免帧率跟随音频分块而抖动。
        if (listening && isAttachedToWindow) postInvalidateOnAnimation()
    }

    /** 样式切换时由同一帧时间轴交叉淡化旧、新渲染器，避免突然闪断。 */
    private fun drawStyle(canvas: Canvas, renderStyle: Style) {
        val compactPhysics = isPhysicsStyle(renderStyle)
        canvas.save()
        // 新增六组双色方案使用整个动效画布的纵向色带；单个频谱柱不再按横向频段分配颜色。
        if (spectrumGradient in 6..11) {
            paint.shader = android.graphics.LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                SPECTRUM_GRADIENT_COLORS[spectrumGradient], null,
                android.graphics.Shader.TileMode.CLAMP,
            )
        } else {
            paint.shader = null
        }
        if (renderStyle == Style.RING_SPECTRUM) {
            // 环形频谱必须保持等比例；横向留白缩放会把圆形拉成椭圆。
            drawRingSpectrum(canvas)
        } else {
            canvas.translate(width * 0.05f, 0f)
            canvas.scale(0.90f, 1f)
            if (compactPhysics) {
                canvas.translate(0f, height * 0.24f)
                canvas.scale(1f, 0.52f)
            }
            when (renderStyle) {
                Style.SPECTRUM_BARS -> drawSpectrumBars(canvas)
                Style.RING_SPECTRUM -> Unit
                Style.SPRING_BARS -> drawBars(canvas, true, false)
                Style.PEAK_HOLD -> drawPeakHoldSpectrum(canvas)
                Style.GRAVITY_BALLS -> drawBalls(canvas)
                Style.ELASTIC_STRING -> drawString(canvas)
                Style.GLOW_ORBS -> drawOrbs(canvas)
                Style.SPHERICAL_PARTICLE_MESH -> drawSphericalParticleMesh(canvas)
                Style.FLOWING_RIBBONS -> drawFlowingRibbons(canvas)
                Style.REALTIME_WAVEFORM -> drawWaveform(canvas, false)
                Style.WAVEFORM_SPECTRUM -> drawHybridVisualization(canvas)
                Style.MIRRORED_BARS -> drawMirroredBars(canvas)
                Style.DUAL_LAYER_BARS -> drawDualLayerBars(canvas)
                Style.PARTICLE_MATRIX -> drawParticleMatrix(canvas)
                Style.STEPPED_BARS -> drawSteppedBars(canvas)
                Style.PERSPECTIVE_TUNNEL -> drawPerspectiveTunnel(canvas)
            }
        }
        paint.shader = null
        canvas.restore()
    }

    /** 波形与频谱融合：上方真实时域波形，下方保留 48 段实时频谱。 */
    private fun drawHybridVisualization(canvas: Canvas) {
        canvas.save()
        canvas.translate(0f, height * 0.20f)
        drawSpectrumBars(canvas)
        canvas.restore()
        drawWaveform(canvas, true)
        drawParticleField(canvas, height * 0.53f, height * 0.12f, 0.72f)
        drawFusionCore(canvas)
    }

    /** 使用 PCM 时域采样绘制连续波形，峰值与 RMS 只调节视觉幅度和光晕。 */
    private fun drawWaveform(canvas: Canvas, compact: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || smoothWaveform.isEmpty()) return
        val centerY = h * if (compact) 0.34f else 0.50f
        val gain = (1.55f + wavePeak * 0.72f + waveRms * 0.35f).coerceIn(1.55f, 2.35f)
        val amplitude = h * (if (compact) 0.22f else 0.34f) * gain
        path.rewind()
        var previousX = 0f
        var previousY = centerY - smoothWaveform[0] * amplitude
        path.moveTo(previousX, previousY)
        for (i in 1 until smoothWaveform.size) {
            val x = w * i / (smoothWaveform.size - 1)
            val y = centerY - smoothWaveform[i] * amplitude
            val midX = (previousX + x) * 0.5f
            val midY = (previousY + y) * 0.5f
            path.quadTo(previousX, previousY, midX, midY)
            previousX = x
            previousY = y
        }
        path.lineTo(previousX, previousY)

        paint.shader = if (spectrumGradient in 6..11) {
            android.graphics.LinearGradient(
                0f, 0f, 0f, h, activeSpectrumGradientColors(), null,
                android.graphics.Shader.TileMode.CLAMP,
            )
        } else {
            android.graphics.LinearGradient(
                0f, 0f, w, 0f, activeSpectrumGradientColors(), null,
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = 7.5f * density
        paint.alpha = (38 + waveRms * 150f).toInt().coerceIn(38, 150)
        paint.maskFilter = BlurMaskFilter(8f * density, BlurMaskFilter.Blur.NORMAL)
        canvas.drawPath(path, paint)
        paint.maskFilter = null
        paint.strokeWidth = 2.2f * density
        paint.alpha = 235
        canvas.drawPath(path, paint)
        paint.shader = null
        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    /** 48 段经典垂直频谱：底部起跳，柱体带柔和外发光与流动渐变。 */
    private fun drawSpectrumBars(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = 2.2f * density
        val barWidth = ((w * 0.90f - gap * (smoothFft.size - 1)) / smoothFft.size).coerceAtLeast(1f * density)
        val left = (w - (barWidth * smoothFft.size + gap * (smoothFft.size - 1))) * 0.5f
        val baseline = h * 0.88f
        val maxHeight = h * 0.70f
        val hueShift = (time * 24f) % 360f
        for (i in smoothFft.indices) {
            val x = left + i * (barWidth + gap)
            val energy = smoothFft[i].coerceIn(0f, 1f)
            val barHeight = (2.2f * density + energy * maxHeight).coerceAtMost(maxHeight)
            paint.color = spectrumColor(i, hueShift)
            paint.style = Paint.Style.FILL
            paint.alpha = 58
            paint.maskFilter = BlurMaskFilter(4.5f * density, BlurMaskFilter.Blur.NORMAL)
            canvas.drawRoundRect(x - density, baseline - barHeight - density, x + barWidth + density, baseline + density,
                barWidth, barWidth, paint)
            paint.maskFilter = null
            paint.alpha = 245
            canvas.drawRoundRect(x, baseline - barHeight, x + barWidth, baseline,
                barWidth * 0.5f, barWidth * 0.5f, paint)
        }
        paint.alpha = 255
    }

    /** 中心镜像：48 段频谱从中轴同时向上、向下展开。 */
    private fun drawMirroredBars(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = 2.1f * density
        val barWidth = ((w * 0.90f - gap * (smoothFft.size - 1)) / smoothFft.size).coerceAtLeast(1f * density)
        val left = (w - (barWidth * smoothFft.size + gap * (smoothFft.size - 1))) * 0.5f
        val centerY = h * 0.5f
        val maxHeight = h * 0.34f
        for (i in smoothFft.indices) {
            val energy = smoothFft[i].coerceIn(0f, 1f)
            val bh = (2f * density + energy * maxHeight).coerceAtMost(maxHeight)
            val x = left + i * (barWidth + gap)
            paint.color = spectrumColor(i, time * 26f)
            paint.style = Paint.Style.FILL
            paint.alpha = 58
            paint.maskFilter = BlurMaskFilter(4.5f * density, BlurMaskFilter.Blur.NORMAL)
            canvas.drawRoundRect(x - density, centerY - bh - density, x + barWidth + density, centerY + bh + density,
                barWidth, barWidth, paint)
            paint.maskFilter = null
            paint.alpha = 242
            canvas.drawRoundRect(x, centerY - bh, x + barWidth, centerY, barWidth * 0.5f, barWidth * 0.5f, paint)
            canvas.drawRoundRect(x, centerY, x + barWidth, centerY + bh, barWidth * 0.5f, barWidth * 0.5f, paint)
        }
        paint.alpha = 255
    }

    /** 双层交错：慢衰减后景与实时前景叠加，形成能量残影。 */
    private fun drawDualLayerBars(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = 2.2f * density
        val barWidth = ((w * 0.90f - gap * (smoothFft.size - 1)) / smoothFft.size).coerceAtLeast(1f * density)
        val left = (w - (barWidth * smoothFft.size + gap * (smoothFft.size - 1))) * 0.5f
        val baseline = h * 0.82f
        val maxHeight = h * 0.68f
        for (i in smoothFft.indices) {
            val x = left + i * (barWidth + gap)
            val trailHeight = (2f * density + spectrumTrail[i] * maxHeight).coerceAtMost(maxHeight)
            val currentHeight = (2f * density + smoothFft[i] * maxHeight).coerceAtMost(maxHeight)
            paint.color = spectrumColor(i, time * 22f)
            paint.style = Paint.Style.FILL
            paint.alpha = 58
            canvas.drawRoundRect(x - barWidth * 0.22f, baseline - trailHeight, x + barWidth * 1.22f, baseline,
                barWidth, barWidth, paint)
            paint.alpha = 245
            canvas.drawRoundRect(x, baseline - currentHeight, x + barWidth, baseline,
                barWidth * 0.45f, barWidth * 0.45f, paint)
            paint.color = Color.WHITE
            paint.alpha = (55f + smoothFft[i] * 125f).toInt().coerceIn(55, 180)
            canvas.drawRoundRect(x + barWidth * 0.25f, baseline - currentHeight, x + barWidth * 0.75f,
                baseline - currentHeight + 1.4f * density, density, density, paint)
        }
        paint.alpha = 255
    }

    /** 粒子矩阵：每个频带映射成一列粒子，能量越高点亮越多。 */
    private fun drawParticleMatrix(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val columns = smoothFft.size
        val rows = 9
        val cellW = w * 0.90f / columns
        val left = w * 0.05f
        val top = h * 0.12f
        val cellH = h * 0.76f / rows
        val radius = min(cellW * 0.22f, cellH * 0.22f).coerceAtLeast(1.1f * density)
        for (column in 0 until columns) {
            val energy = smoothFft[column].coerceIn(0f, 1f)
            val litRows = (energy * rows).toInt()
            for (row in 0 until rows) {
                val x = left + cellW * (column + 0.5f)
                val y = top + cellH * (rows - row - 0.5f)
                paint.color = spectrumColor(column, time * 14f)
                paint.alpha = if (row < litRows) 235 else 24
                val pulse = if (row < litRows) 1f + 0.12f * sin(time * 3f + column * 0.31f + row) else 1f
                canvas.drawCircle(x, y, radius * pulse, paint)
            }
        }
        paint.alpha = 255
        drawParticleField(canvas, h * 0.5f, h * 0.36f, 0.28f)
    }

    /** 阶梯频谱：每列按能量点亮离散台阶，轮廓清楚且节奏感更强。 */
    private fun drawSteppedBars(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val columns = smoothFft.size
        val steps = 8
        val gap = 1.7f * density
        val cellW = w * 0.90f / columns
        val barW = (cellW - gap).coerceAtLeast(1f * density)
        val left = w * 0.05f
        val bottom = h * 0.88f
        val stepH = h * 0.72f / steps
        for (i in 0 until columns) {
            val lit = (smoothFft[i].coerceIn(0f, 1f) * steps).toInt()
            val x = left + i * cellW + (cellW - barW) / 2f
            for (step in 0 until steps) {
                paint.color = spectrumColor(i, time * 18f + step * 4f)
                paint.alpha = if (step < lit) (150 + step * 12).coerceAtMost(250) else 20
                val y = bottom - (step + 1) * stepH
                canvas.drawRoundRect(x, y + gap * 0.35f, x + barW, y + stepH - gap * 0.35f,
                    barW * 0.25f, barW * 0.25f, paint)
            }
        }
        paint.alpha = 255
    }

    /** 空间隧道：多层透视频谱向消失点收束，近景大、远景小。 */
    private fun drawPerspectiveTunnel(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val centerX = w * 0.5f
        val horizonY = h * 0.25f
        val layers = 7
        val cell = w * 0.90f / smoothFft.size
        for (depth in layers - 1 downTo 0) {
            val perspective = 1f - depth * 0.105f
            val rowY = horizonY + (depth + 1) * h * 0.085f
            val barW = (cell * 0.58f * perspective).coerceAtLeast(0.8f * density)
            val maxHeight = h * 0.22f * perspective
            val alpha = (70 + (layers - depth) * 24).coerceIn(70, 238)
            for (i in smoothFft.indices) {
                val energy = smoothFft[i].coerceIn(0f, 1f)
                val x = centerX + (i - (smoothFft.size - 1) / 2f) * cell * perspective - barW / 2f
                val bh = (1.2f * density + energy * maxHeight).coerceAtMost(maxHeight)
                paint.color = spectrumColor(i, time * 17f + depth * 5f)
                paint.alpha = alpha
                canvas.drawRoundRect(x, rowY - bh, x + barW, rowY, barW * 0.4f, barW * 0.4f, paint)
            }
        }
        // 消失点发出的细线强化空间深度，不覆盖频谱柱主体。
        paint.color = 0x557ADFFF
        paint.alpha = 105
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 0.8f * density
        for (i in 0..12) {
            val x = w * i / 12f
            canvas.drawLine(centerX, horizonY, x, h * 0.94f, paint)
        }
        paint.style = Paint.Style.FILL
        paint.alpha = 255
    }

    /** 48段真实FFT频谱柱，顶部独立峰值标记带短暂停留和缓慢衰减。 */
    private fun drawPeakHoldSpectrum(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = 2.2f * density
        val barWidth = ((w * 0.90f - gap * (smoothFft.size - 1)) / smoothFft.size).coerceAtLeast(1f * density)
        val left = (w - (barWidth * smoothFft.size + gap * (smoothFft.size - 1))) * 0.5f
        val baseline = h * 0.78f
        val maxHeight = h * 0.58f
        val hueShift = (time * 24f) % 360f
        for (i in smoothFft.indices) {
            val x = left + i * (barWidth + gap)
            val energy = smoothFft[i].coerceIn(0f, 1f)
            val barHeight = (3f * density + energy * maxHeight).coerceAtMost(maxHeight)
            val c = spectrumColor(i, hueShift)
            paint.shader = null
            paint.color = c
            paint.style = Paint.Style.FILL
            paint.alpha = 58
            canvas.drawRoundRect(x - 1.2f * density, baseline - barHeight - 3f * density,
                x + barWidth + 1.2f * density, baseline + 2f * density,
                barWidth, barWidth, paint)
            paint.alpha = 238
            canvas.drawRoundRect(x, baseline - barHeight, x + barWidth, baseline,
                barWidth * 0.5f, barWidth * 0.5f, paint)
            val peakHeight = (3f * density + spectrumPeaks[i] * maxHeight).coerceAtMost(maxHeight)
            val capY = baseline - peakHeight
            paint.alpha = if (spectrumPeakHold[i] > 0f) 255 else 190
            paint.strokeWidth = (barWidth * 1.55f).coerceAtLeast(2f * density)
            paint.strokeCap = Paint.Cap.ROUND
            paint.style = Paint.Style.STROKE
            paint.maskFilter = if (spectrumPeakHold[i] > 0f) BlurMaskFilter(3f * density, BlurMaskFilter.Blur.NORMAL) else null
            canvas.drawLine(x - barWidth * 0.22f, capY, x + barWidth * 1.22f, capY, paint)
            paint.maskFilter = null
            paint.style = Paint.Style.FILL
        }
        paint.alpha = 255
    }

    /** 53 号工作流的环形频谱：48 个真实频带沿圆周分布，颜色与频谱柱同源。 */
    private fun drawRingSpectrum(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.475f
        val radius = min(width, height) * 0.19f
        val step = (2.0 * PI / smoothFft.size).toFloat()
        val hueShift = (time * 32f) % 360f
        for (i in smoothFft.indices) {
            val angle = -PI.toFloat() / 2f + i * step
            val energy = smoothFft[i].coerceIn(0f, 1f)
            val inner = radius
            val outer = inner + 4f * density + energy * 42f * density
            val x1 = cx + cos(angle) * inner
            val y1 = cy + sin(angle) * inner
            val x2 = cx + cos(angle) * outer
            val y2 = cy + sin(angle) * outer
            paint.color = spectrumColor(i, hueShift, 3.4f)
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = 2.4f * density
            paint.alpha = 70
            paint.maskFilter = BlurMaskFilter(5f * density, BlurMaskFilter.Blur.NORMAL)
            canvas.drawLine(x1, y1, x2, y2, paint)
            paint.maskFilter = null
            paint.alpha = 245
            canvas.drawLine(x1, y1, x2, y2, paint)
        }
        paint.alpha = 255
    }

    /**
     * 多层流体声波：复刻参考视频中的彩色半透明丝带，而不是频谱柱。
     * 48 个真实 FFT 频带沿水平方向映射到波带包络，波形本身由多组相位错开的
     * 连续曲线构成；静音时保留微弱呼吸，讲话时由真实频谱推动波峰。
     */
    private fun drawFlowingRibbons(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val centerY = h * 0.46f
        val samples = 112
        val layerCount = 5
        val hueOffset = (time * 11f) % 360f
        val palette = activeSpectrumGradientColors()
        for (layer in 0 until layerCount) {
            val upper = Path()
            val lower = Path()
            val phase = layer * 1.17f
            val direction = if (layer % 2 == 0) 1f else -1f
            val layerBase = centerY + (layer - 2) * h * 0.012f
            val points = FloatArray(samples + 1)
            val thickness = FloatArray(samples + 1)
            for (i in 0..samples) {
                val u = i.toFloat() / samples
                val x = u * w
                val bin = (u * (smoothFft.size - 1)).coerceIn(0f, (smoothFft.size - 1).toFloat())
                val lo = bin.toInt()
                val hi = (lo + 1).coerceAtMost(smoothFft.lastIndex)
                val energy = smoothFft[lo] + (smoothFft[hi] - smoothFft[lo]) * (bin - lo)
                val envelope = (0.10f + energy * 1.35f).coerceIn(0.10f, 1.15f)
                val edge = sin(PI.toFloat() * u).let { it * it }
                val broad = sin(u * PI.toFloat() * (1.35f + layer * 0.11f) + time * (0.82f + layer * 0.07f) * direction + phase)
                val detail = sin(u * PI.toFloat() * (3.1f + layer * 0.23f) - time * (1.24f + layer * 0.09f) + phase * 1.7f)
                val ripple = sin(u * PI.toFloat() * 6.2f + time * 1.65f * direction + phase * 0.6f)
                val audioShape = (0.38f + energy * 1.55f)
                val displacement = (broad * 0.62f + detail * 0.27f + ripple * 0.11f) *
                    h * 0.22f * envelope * audioShape * (0.22f + edge * 0.78f)
                points[i] = layerBase + displacement + sin(time * 0.7f + phase) * h * 0.012f
                thickness[i] = h * (0.010f + energy * 0.055f) * (0.35f + edge * 0.65f)
            }
            for (i in 0..samples) {
                val x = w * i / samples
                val y = points[i] - thickness[i]
                if (i == 0) upper.moveTo(x, y) else upper.lineTo(x, y)
            }
            for (i in samples downTo 0) {
                val x = w * i / samples
                val y = points[i] + thickness[i]
                if (i == samples) lower.moveTo(x, y) else lower.lineTo(x, y)
            }
            upper.addPath(lower)
            upper.close()

            val hues = floatArrayOf(315f, 275f, 225f, 185f, 345f, 38f)
            val colors = IntArray(hues.size) { index ->
                Color.HSVToColor(floatArrayOf((hues[index] + hueOffset) % 360f, 0.72f, 1f))
            }
            paint.shader = android.graphics.LinearGradient(
                0f, 0f, w, 0f, colors, null, android.graphics.Shader.TileMode.CLAMP
            )
            paint.style = Paint.Style.FILL
            paint.alpha = 54 + layer * 4
            canvas.drawPath(upper, paint)

            // 柔和外发光与清晰丝带边缘，让重叠处呈现玻璃薄纱层次。
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = (3.2f + layer * 0.35f) * density
            paint.alpha = 54
            paint.maskFilter = BlurMaskFilter(7.5f * density, BlurMaskFilter.Blur.NORMAL)
            canvas.drawPath(upper, paint)
            paint.maskFilter = null
            paint.strokeWidth = 1.05f * density
            paint.alpha = 150
            canvas.drawPath(upper, paint)
            paint.shader = null
            paint.alpha = 255
        }
        // 中央细光轴，讲话时随整体能量轻微增强。
        val total = smoothFft.average().toFloat().coerceIn(0f, 1f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f * density
        paint.color = 0x99A8EFFF.toInt()
        paint.alpha = (55 + total * 115f).toInt()
        paint.maskFilter = BlurMaskFilter(3.5f * density, BlurMaskFilter.Blur.NORMAL)
        canvas.drawLine(w * 0.035f, centerY, w * 0.965f, centerY, paint)
        paint.maskFilter = null
        paint.alpha = 255
        paint.style = Paint.Style.FILL
        drawParticleField(canvas, h * 0.46f, h * 0.24f, 0.62f)
    }

    /** 球形流体声波：48 段真实频谱驱动球面纬线起伏，粒子经纬网格与半透明彩色丝带形成 3D 均衡器。 */
    private fun drawSphericalParticleMesh(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w * 0.5f
        val cy = h * 0.49f
        val radius = min(w, h) * 0.285f
        val rotation = time * 0.22f
        val energy = (smoothFft.average().toFloat() * 0.75f + waveRms * 0.45f).coerceIn(0f, 1f)
        val colors = intArrayOf(
            Color.rgb(37, 211, 238), Color.rgb(39, 220, 156),
            Color.rgb(244, 92, 89), Color.rgb(224, 196, 158),
        )
        fun mixColor(position: Float): Int {
            val p = (position.coerceIn(0f, 0.999f) * (colors.size - 1))
            val i = p.toInt()
            val t = p - i
            val a = colors[i]; val b = colors[i + 1]
            return Color.rgb(
                (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
                (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
                (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
            )
        }
        // 球体柔和背光与中心暗核，保留语音面板的深海军蓝底色。
        paint.shader = android.graphics.RadialGradient(
            cx, cy, radius * 1.45f,
            intArrayOf(0x2035B9D8, 0x1837C8A0, 0x0035B9D8),
            floatArrayOf(0f, 0.72f, 1f), android.graphics.Shader.TileMode.CLAMP,
        )
        paint.style = Paint.Style.FILL
        canvas.drawCircle(cx, cy, radius * 1.45f, paint)
        paint.shader = null
        val latitudes = 15
        val segments = 96
        // 球面纬线按频带能量产生轻柔呼吸，背面降低透明度，制造半透明 3D 深度。
        for (lat in 0 until latitudes) {
            val v = -1f + 2f * lat / (latitudes - 1)
            val ringRadius = kotlin.math.sqrt((1f - v * v).coerceAtLeast(0f))
            val pathLine = Path()
            var started = false
            for (i in 0..segments) {
                val u = i.toFloat() / segments
                val angle = u * 2f * PI.toFloat() + rotation + v * 0.24f
                val band = ((u * (smoothFft.size - 1)).toInt()).coerceIn(0, smoothFft.lastIndex)
                val amplitude = smoothFft[band]
                val ripple = sin(angle * 3.0f + time * 1.25f + lat * 0.42f) *
                    radius * (0.018f + amplitude * 0.075f) * (0.35f + energy)
                val x3 = cos(angle) * (ringRadius * radius + ripple)
                val y3 = v * radius
                val z3 = sin(angle) * (ringRadius * radius + ripple)
                val perspective = 3.2f / (3.2f - z3 / radius * 0.62f)
                val x = cx + x3 * perspective
                val y = cy + y3 * perspective
                if (!started) { pathLine.moveTo(x, y); started = true } else pathLine.lineTo(x, y)
            }
            val depth = (0.22f + ringRadius * 0.55f).coerceIn(0.18f, 0.8f)
            paint.color = mixColor(lat.toFloat() / (latitudes - 1))
            paint.alpha = (28 + depth * 55f + energy * 28f).toInt().coerceIn(20, 115)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = (0.7f + energy * 0.55f) * density
            paint.maskFilter = BlurMaskFilter(3.8f * density, BlurMaskFilter.Blur.NORMAL)
            canvas.drawPath(pathLine, paint)
            paint.maskFilter = null
            paint.alpha = (85 + depth * 105f).toInt().coerceIn(55, 190)
            paint.strokeWidth = 0.8f * density
            canvas.drawPath(pathLine, paint)
        }
        // 经线与节点粒子构成稠密网格；每个节点跟随对应 FFT 频带微幅脉动。
        val meridians = 32
        for (m in 0 until meridians) {
            val longitude = 2f * PI.toFloat() * m / meridians + rotation
            val meridian = Path()
            for (step in 0..64) {
                val phi = -PI.toFloat() / 2f + PI.toFloat() * step / 64f
                val band = (step * (smoothFft.size - 1) / 64).coerceIn(0, smoothFft.lastIndex)
                val amplitude = smoothFft[band]
                val r = radius * (1f + amplitude * 0.045f * sin(time * 1.8f + longitude * 2f))
                val x3 = r * cos(phi) * cos(longitude)
                val y3 = r * sin(phi)
                val z3 = r * cos(phi) * sin(longitude)
                val perspective = 3.2f / (3.2f - z3 / radius * 0.62f)
                val x = cx + x3 * perspective
                val y = cy + y3 * perspective
                if (step == 0) meridian.moveTo(x, y) else meridian.lineTo(x, y)
                if (step % 4 == 0) {
                    val front = (0.30f + ((z3 / radius + 1f) * 0.30f)).coerceIn(0.12f, 0.9f)
                    paint.color = mixColor((m.toFloat() / meridians * 0.72f + step / 64f * 0.28f))
                    paint.alpha = (55 + front * 145f + amplitude * 40f).toInt().coerceIn(40, 220)
                    paint.style = Paint.Style.FILL
                    val dot = (0.7f + amplitude * 1.35f) * density
                    canvas.drawCircle(x, y, dot, paint)
                }
            }
            paint.color = mixColor(m.toFloat() / meridians)
            paint.alpha = 52
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 0.65f * density
            canvas.drawPath(meridian, paint)
        }
        // 外缘的细光环与音频驱动的暖色粒子高光。
        paint.color = 0xFF7BDCCB.toInt()
        paint.alpha = (28 + energy * 65f).toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f * density
        paint.maskFilter = BlurMaskFilter(8f * density, BlurMaskFilter.Blur.NORMAL)
        canvas.drawCircle(cx, cy, radius * (1.02f + energy * 0.025f), paint)
        paint.maskFilter = null
        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    private fun activeSpectrumGradientColors(): IntArray =
        if (spectrumGradient == 0) {
            intArrayOf(0xFFFF5FC8.toInt(), 0xFF9B72FF.toInt(), 0xFF39C8FF.toInt(), 0xFF42F5D4.toInt())
        } else {
            SPECTRUM_GRADIENT_COLORS[spectrumGradient]
        }

    private fun spectrumColor(index: Int, shift: Float, spread: Float = 2.8f): Int {
        if (spectrumGradient == 0) {
            return Color.HSVToColor(floatArrayOf((hueSeed + shift + index * spread) % 360f, 0.78f, 1f))
        }
        val colors = SPECTRUM_GRADIENT_COLORS[spectrumGradient]
        if (spectrumGradient in 6..11) {
            // 双色预设由画布纵向 Shader 负责上下过渡，不再把颜色映射到左右频段。
            val a = colors.first()
            val b = colors.last()
            return Color.rgb(
                (((a ushr 16) and 0xFF) + (((b ushr 16) and 0xFF) - ((a ushr 16) and 0xFF)) * 0.5f).toInt(),
                (((a ushr 8) and 0xFF) + (((b ushr 8) and 0xFF) - ((a ushr 8) and 0xFF)) * 0.5f).toInt(),
                ((a and 0xFF) + ((b and 0xFF) - (a and 0xFF)) * 0.5f).toInt(),
            )
        }
        val base = index.toFloat() / (smoothFft.size - 1).coerceAtLeast(1)
        val position = ((base + shift / 360f * 0.10f) % 1f + 1f) % 1f
        val point = position * (colors.size - 1)
        val segment = point.toInt().coerceIn(0, colors.size - 2)
        val fraction = point - segment
        val a = colors[segment]
        val b = colors[segment + 1]
        fun channel(shiftBits: Int): Int {
            val from = (a ushr shiftBits) and 0xFF
            val to = (b ushr shiftBits) and 0xFF
            return (from + (to - from) * fraction).toInt().coerceIn(0, 255)
        }
        return Color.rgb(channel(16), channel(8), channel(0))
    }

    private fun drawBars(canvas: Canvas, centered: Boolean, caps: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cell = w / count
        val barW = (cell * 0.34f).coerceAtLeast(1.25f * density)
        val maxH = h * 0.58f
        paint.style = Paint.Style.FILL
        for (i in 0 until count) {
            val value = pos[i].coerceIn(0.025f, 1.05f)
            val bh = (value * maxH).coerceAtLeast(2.2f * density)
            val left = cell * i + (cell - barW) / 2f
            val top = if (centered) (h - bh) / 2f else h - bh
            val bottom = if (centered) (h + bh) / 2f else h
            val cx = left + barW / 2f
            drawPhysicalGlow(canvas, cx, (top + bottom) / 2f, barW * 0.85f, bh * 0.48f, i)
            paint.color = physicalColor(i)
            paint.alpha = (155 + 100 * value.coerceIn(0f, 1f)).toInt()
            canvas.drawRoundRect(left, top, left + barW, bottom, barW / 2f, barW / 2f, paint)
            if (caps) {
                val capY = h - peaks[i].coerceIn(0.025f, 1.05f) * maxH - 2.2f * density
                paint.alpha = 220
                canvas.drawRoundRect(left - cell * 0.06f, capY - 1.1f * density,
                    left + barW + cell * 0.06f, capY + 1.1f * density,
                    1.1f * density, 1.1f * density, paint)
            }
        }
        paint.alpha = 255
    }

    private fun drawBalls(canvas: Canvas) {
        paint.style = Paint.Style.FILL
        val cell = width.toFloat() / count
        val radius = (cell * 0.105f).coerceIn(1.7f * density, 3.6f * density)
        val travel = (height - radius * 3f).coerceAtLeast(0f)
        for (i in 0 until count) {
            val cx = cell * (i + 0.5f)
            val energy = pos[i].coerceIn(0f, 1.05f)
            val cy = height - radius * 1.5f - energy * travel
            val stretch = 1f + min(abs(velocity[i]) * 0.025f, 0.18f)
            paint.color = physicalColor(i)
            paint.alpha = 30
            canvas.drawCircle(cx, cy, radius * 2.1f, paint)
            paint.alpha = 70
            canvas.drawCircle(cx, cy, radius * 1.45f, paint)
            paint.alpha = 245
            canvas.drawOval(cx - radius / stretch, cy - radius * stretch,
                cx + radius / stretch, cy + radius * stretch, paint)
        }
        paint.alpha = 255
        drawParticleField(canvas, height * 0.54f, height * 0.30f, 0.48f)
    }

    private fun drawString(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val cell = w / count
        val mid = h * 0.5f
        val points = count + 1
        path.rewind()
        for (j in 0..count) {
            val energy = if (j == count) pos[count - 1] else pos[j]
            val x = j * cell
            val y = mid - energy.coerceIn(0.02f, 1.05f) * h * 0.34f
            if (j == 0) path.moveTo(x, y) else {
                val previousX = (j - 1) * cell
                val previousEnergy = pos[j - 1].coerceIn(0.02f, 1.05f)
                val previousY = mid - previousEnergy * h * 0.34f
                path.quadTo((previousX + x) / 2f, (previousY + y) / 2f, x, y)
            }
        }
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, w, 0f,
            intArrayOf(physicalColor(0), physicalColor(6), physicalColor(12), physicalColor(18), physicalColor(23)),
            null, android.graphics.Shader.TileMode.CLAMP,
        )
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = 5.2f * density
        paint.alpha = 32
        paint.maskFilter = BlurMaskFilter(5f * density, BlurMaskFilter.Blur.NORMAL)
        canvas.drawPath(path, paint)
        paint.maskFilter = null
        paint.strokeWidth = 2.4f * density
        paint.alpha = 225
        canvas.drawPath(path, paint)
        paint.shader = null
        paint.alpha = 255
    }

    private fun drawOrbs(canvas: Canvas) {
        val cell = width.toFloat() / count
        val mid = height * 0.5f
        val centersX = FloatArray(count)
        val centersY = FloatArray(count)
        val radii = FloatArray(count)
        // 先绘制柔性光丝，光球之间会随声音能量产生轻微牵引感。
        path.rewind()
        for (i in 0 until count) {
            val energy = pos[i].coerceIn(0f, 1.05f)
            centersX[i] = cell * (i + 0.5f)
            centersY[i] = mid + sin(time * 1.55f + i * 0.34f) * height * (0.10f + energy * 0.12f)
            radii[i] = (cell * (0.085f + energy * 0.075f)).coerceIn(2.2f * density, 7.2f * density)
            if (i == 0) path.moveTo(centersX[i], centersY[i])
            else path.quadTo((centersX[i - 1] + centersX[i]) * 0.5f,
                (centersY[i - 1] + centersY[i]) * 0.5f, centersX[i], centersY[i])
        }
        paint.shader = android.graphics.LinearGradient(0f, 0f, width.toFloat(), 0f,
            intArrayOf(0x22FF62D2, 0x559C79FF, 0x553FCBFF, 0x2244F2D2), null,
            android.graphics.Shader.TileMode.CLAMP)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 5f * density
        paint.alpha = 65
        paint.maskFilter = BlurMaskFilter(7f * density, BlurMaskFilter.Blur.NORMAL)
        canvas.drawPath(path, paint)
        paint.maskFilter = null
        paint.strokeWidth = 1.1f * density
        paint.alpha = 115
        canvas.drawPath(path, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL
        for (i in 0 until count) {
            val energy = pos[i].coerceIn(0f, 1.05f)
            val pulse = 1f + 0.10f * sin(time * 2.8f + i * 0.61f) + energy * 0.20f
            val radius = radii[i] * pulse
            val cx = centersX[i]
            val cy = centersY[i]
            val c = physicalColor(i)
            // 多层柔光 + 径向渐变主体 + 顶部高光，形成有纵深的动态玻璃光球。
            paint.color = c
            paint.alpha = (24 + energy * 34f).toInt()
            paint.maskFilter = BlurMaskFilter(radius * 2.5f, BlurMaskFilter.Blur.NORMAL)
            canvas.drawCircle(cx, cy, radius * 2.15f, paint)
            paint.maskFilter = null
            orbShaderMatrix.setScale(radius, radius)
            orbShaderMatrix.postTranslate(cx - radius * 0.28f, cy - radius * 0.32f)
            orbShaders[i].setLocalMatrix(orbShaderMatrix)
            paint.shader = orbShaders[i]
            paint.alpha = (205 + energy * 45f).toInt().coerceIn(205, 250)
            canvas.drawCircle(cx, cy, radius, paint)
            paint.shader = null
            paint.color = Color.WHITE
            paint.alpha = 125
            canvas.drawCircle(cx - radius * 0.28f, cy - radius * 0.34f, radius * 0.22f, paint)
        }
        paint.alpha = 255
        paint.maskFilter = null
        paint.shader = null
        drawParticleField(canvas, mid, height * 0.20f, 0.95f)
    }

    /** 低成本粒子层：相位确定、无逐帧随机数和对象队列，跟随频带能量轻微漂移。 */
    private fun drawParticleField(canvas: Canvas, centerY: Float, spreadY: Float, strength: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        for (i in particlePhases.indices) {
            val phase = particlePhases[i]
            val drift = time * (0.018f + (i % 5) * 0.006f)
            val u = ((i * 0.6180339f + drift) % 1f)
            val x = w * (0.035f + u * 0.93f)
            val band = (u * (smoothFft.size - 1)).toInt().coerceIn(0, smoothFft.lastIndex)
            val energy = smoothFft[band]
            val y = centerY + sin(time * (0.72f + (i % 4) * 0.13f) + phase) * spreadY *
                (0.30f + energy * 0.75f)
            val radius = (0.65f + (i % 4) * 0.34f + energy * 1.2f) * density
            val alpha = ((22f + energy * 155f) * strength).toInt().coerceIn(12, 175)
            paint.color = spectrumColor(band, time * 8f)
            paint.alpha = alpha
            if (energy > 0.12f && i % 3 == 0) {
                paint.strokeWidth = (0.7f + energy * 1.1f) * density
                paint.style = Paint.Style.STROKE
                canvas.drawLine(x, y, x - sin(phase) * radius * 2.8f, y - radius * 2.2f, paint)
                paint.style = Paint.Style.FILL
            }
            canvas.drawCircle(x, y, radius, paint)
        }
        paint.alpha = 255
        paint.style = Paint.Style.FILL
    }

    /** 融合模式中央的低亮度能量核心，把上下两层视觉连接起来。 */
    private fun drawFusionCore(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.52f
        val energy = (smoothFft.average().toFloat() * 0.7f + waveRms * 1.8f).coerceIn(0f, 1f)
        val radius = (3.5f + energy * 8f + sin(time * 1.8f) * 0.8f) * density
        paint.shader = android.graphics.RadialGradient(cx, cy, radius * 3.2f,
            intArrayOf(0xAAE8F8FF.toInt(), 0x558D7BFF, 0x0045CFFF), null,
            android.graphics.Shader.TileMode.CLAMP)
        paint.alpha = (95 + energy * 90f).toInt().coerceIn(95, 185)
        canvas.drawCircle(cx, cy, radius * 3.2f, paint)
        paint.shader = null
        paint.color = Color.WHITE
        paint.alpha = (90 + energy * 130f).toInt().coerceIn(90, 220)
        canvas.drawCircle(cx, cy, radius * 0.34f, paint)
        paint.alpha = 255
    }

    companion object {
        val SPECTRUM_GRADIENT_LABELS = listOf(
            "默认彩虹", "海洋蓝青", "日落暖橙", "极光绿紫", "霓虹粉紫", "冰晶蓝白",
            "薄荷青绿", "樱花粉蓝", "金橙紫", "翡翠蓝紫", "冰蓝银白", "红焰玫紫",
        )
        val SPECTRUM_GRADIENT_COLORS = arrayOf(
            intArrayOf(0xFFFF5FC8.toInt(), 0xFF9B72FF.toInt(), 0xFF39C8FF.toInt(), 0xFF42F5D4.toInt()),
            intArrayOf(0xFF00D4FF.toInt(), 0xFF168BFF.toInt(), 0xFF3656D6.toInt(), 0xFF42E8D8.toInt()),
            intArrayOf(0xFFFF6B6B.toInt(), 0xFFFF9F43.toInt(), 0xFFFFD166.toInt(), 0xFFFF6B9A.toInt()),
            intArrayOf(0xFF26E6C8.toInt(), 0xFF47A6FF.toInt(), 0xFF9B70FF.toInt(), 0xFF56E6A5.toInt()),
            intArrayOf(0xFFFF3BC8.toInt(), 0xFF9B5CFF.toInt(), 0xFF36D9FF.toInt(), 0xFF9CFF5A.toInt()),
            intArrayOf(0xFFEAFBFF.toInt(), 0xFF78D9FF.toInt(), 0xFF5E8BFF.toInt(), 0xFFC4B8FF.toInt()),
            // 新增六组高对比双色渐变：两端采用更鲜明、色相差更大的颜色。
            intArrayOf(0xFF00FFC2.toInt(), 0xFF006B3F.toInt()),
            intArrayOf(0xFFFF3B9D.toInt(), 0xFF126BFF.toInt()),
            intArrayOf(0xFFFFD400.toInt(), 0xFF6500FF.toInt()),
            intArrayOf(0xFF00E676.toInt(), 0xFF4B00FF.toInt()),
            intArrayOf(0xFF00CFFF.toInt(), 0xFFF4F7FF.toInt()),
            intArrayOf(0xFFFF2D2D.toInt(), 0xFFA000FF.toInt()),
        )
    }

    private fun physicalColor(index: Int): Int {
        val baseHue = (hueSeed + index * 13f) % 360f
        return Color.HSVToColor(floatArrayOf(baseHue, 0.68f, 1f))
    }

    private fun drawPhysicalGlow(canvas: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, index: Int) {
        paint.style = Paint.Style.FILL
        paint.color = physicalColor(index)
        paint.alpha = 45
        paint.maskFilter = BlurMaskFilter(7f * density, BlurMaskFilter.Blur.NORMAL)
        canvas.drawOval(cx - rx * 1.8f, cy - ry * 1.15f, cx + rx * 1.8f, cy + ry * 1.15f, paint)
        paint.maskFilter = null
        paint.alpha = 255
    }
}
