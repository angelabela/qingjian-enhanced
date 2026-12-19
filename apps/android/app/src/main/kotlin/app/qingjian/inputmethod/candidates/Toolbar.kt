package app.qingjian.inputmethod.candidates

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.LinearGradient
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.util.Log
import android.graphics.RuntimeShader
import android.text.TextPaint
import android.text.TextUtils
import app.qingjian.inputmethod.R
import app.qingjian.inputmethod.panel.base.PanelIcons
import app.qingjian.inputmethod.panel.base.PanelLogoIcon
import app.qingjian.inputmethod.panel.base.PanelLogoAnimation
import app.qingjian.inputmethod.panel.PhysicsWaveView
import app.qingjian.inputmethod.panel.SpectrumView
import app.qingjian.inputmethod.panel.VoicePanel
import app.qingjian.inputmethod.voice.VoiceAudioFrame
import app.qingjian.inputmethod.panel.base.PanelIcons.Icon
import app.qingjian.inputmethod.panel.PanelKind
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.settings.ToolbarTool
import app.qingjian.inputmethod.theme.Palette
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/** 双弹簧滑动选中胶囊：移动方向上的边缘更快，另一侧形成柔和拖尾。 */

private data class VoicePanelStyle(val isDisabled: Boolean, val isSpectrumGlow: Boolean, val physicsStyle: PhysicsWaveView.Style) {
    companion object {
        fun resolve(context: Context): VoicePanelStyle {
            var selected = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
                .getInt(VoicePanel.PREF_STYLE, VoicePanel.ANIMATION_DISABLED)
            if (selected == VoicePanel.ANIMATION_RANDOM_INDEX) selected = kotlin.random.Random.nextInt(16)
            val style = when (selected) {
                0 -> PhysicsWaveView.Style.SPECTRUM_BARS
                1 -> PhysicsWaveView.Style.RING_SPECTRUM
                2 -> PhysicsWaveView.Style.SPRING_BARS
                3 -> PhysicsWaveView.Style.GRAVITY_BALLS
                4 -> PhysicsWaveView.Style.PEAK_HOLD
                5 -> PhysicsWaveView.Style.ELASTIC_STRING
                6 -> PhysicsWaveView.Style.GLOW_ORBS
                7 -> PhysicsWaveView.Style.SPHERICAL_PARTICLE_MESH
                8 -> PhysicsWaveView.Style.REALTIME_WAVEFORM
                9 -> PhysicsWaveView.Style.WAVEFORM_SPECTRUM
                10 -> PhysicsWaveView.Style.MIRRORED_BARS
                11 -> PhysicsWaveView.Style.DUAL_LAYER_BARS
                12 -> PhysicsWaveView.Style.PARTICLE_MATRIX
                13 -> PhysicsWaveView.Style.STEPPED_BARS
                14 -> PhysicsWaveView.Style.PERSPECTIVE_TUNNEL
                else -> PhysicsWaveView.Style.SPECTRUM_BARS
            }
            return VoicePanelStyle(selected == VoicePanel.ANIMATION_DISABLED, selected == VoicePanel.ANIMATION_SPECTRUM_GLOW, style)
        }
    }
}

private class SlidingPill(
    private val invalidate: () -> Unit,
    private val dp: (Float) -> Float,
    private val themeColor: Int,
    private val blur: BackdropBlur?,
) {

    private var left = 0f
    private var right = 0f
    private var inited = false
    /** hide() 后保留上次位置，下一次打开其他工具时胶囊可从旧图标滑过来。 */
    private var hasPosition = false
    val hasPreviousPosition: Boolean get() = hasPosition
    /** 当前弹簧动画的实时中心，供选中图标沿胶囊坐标移动。 */
    val centerX: Float get() = (left + right) / 2f
    private val rect = RectF()
    private val glass = GlassCapsule(dp).apply {
        // 选中胶囊不再铺主题色底；只保留真实背景放大/折射、边缘高光与动态光斑。
        tint = 0
        bodyAlpha = 0
    }
    private val fast = 520f
    private val slow = 240f

    private fun newSpring(onValue: (Float) -> Unit) =
        SpringAnimation(FloatValueHolder()).apply {
            spring = SpringForce().apply {
                stiffness = fast
                dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY
            }
            setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
            addUpdateListener { _, value, _ -> onValue(value); invalidate() }
        }

    private val leftAnim = newSpring { left = it }
    private val rightAnim = newSpring { right = it }

    fun moveTo(targetCx: Float, targetW: Float, animate: Boolean = true) {
        val targetLeft = targetCx - targetW / 2f
        val targetRight = targetCx + targetW / 2f
        if (!hasPosition || !animate) {
            inited = true
            hasPosition = true
            leftAnim.cancel()
            rightAnim.cancel()
            left = targetLeft
            right = targetRight
            invalidate()
            return
        }
        // 即使中间经过无选中工具的状态，也从上一次的位置继续弹簧过渡。
        inited = true
        val movingRight = targetCx > (left + right) / 2f
        leftAnim.spring.stiffness = if (movingRight) slow else fast
        rightAnim.spring.stiffness = if (movingRight) fast else slow
        leftAnim.setStartValue(left)
        leftAnim.spring.finalPosition = targetLeft
        rightAnim.setStartValue(right)
        rightAnim.spring.finalPosition = targetRight
        leftAnim.start()
        rightAnim.start()
    }

    fun setTintColor(color: Int) {
        // 兼容旧调用入口，但选中胶囊始终保持无色透明透镜。
        glass.tint = 0
        glass.bodyAlpha = 0
        invalidate()
    }

    fun hide() {
        leftAnim.cancel()
        rightAnim.cancel()
        inited = false
        invalidate()
    }

    private fun prepareGlass(cy: Float, viewWidth: Int, viewHeight: Int, recordBackground: (Canvas) -> Unit): Boolean {
        if (!inited) return false
        val height = dp(38f)
        val safeLeft = minOf(left, right - height)
        rect.set(safeLeft, cy - height / 2f, right, cy + height / 2f)
        glass.backdrop = if (blur != null) {
            { c, pillRect -> blur.draw(c, pillRect, viewWidth, viewHeight, recordBackground) }
        } else null
        return true
    }

    fun drawBase(canvas: Canvas, cy: Float, viewWidth: Int, viewHeight: Int, recordBackground: (Canvas) -> Unit) {
        if (prepareGlass(cy, viewWidth, viewHeight, recordBackground)) glass.drawBase(canvas, rect)
    }

    fun drawOptics(canvas: Canvas, cy: Float) {
        if (!inited) return
        val phase = (SystemClock.uptimeMillis() % 2400L).toFloat() / 2400f
        glass.drawOptics(canvas, rect, phase)
    }

    fun draw(canvas: Canvas, cy: Float, viewWidth: Int, viewHeight: Int, recordBackground: (Canvas) -> Unit) {
        drawBase(canvas, cy, viewWidth, viewHeight, recordBackground)
        drawOptics(canvas, cy)
    }
}

/**
 * 不在组句时候选条的样子：左边 logo 进功能面板、右边收起键盘，两头固定、各隔一道竖线，宽度一样；
 * 中间是用户定制的 [tools]，数量不设上限；视口最多显示 [MAX_VISIBLE_SLOTS] 个槽位，超出部分横向滚动，不满时平分中间区域。
 */
class Toolbar(
    private val context: Context,
    private val palette: Palette,
    private val density: Float,
    private val barHeight: Float,
    private val tools: List<ToolbarTool>,
    invalidate: () -> Unit,
) {
    private val requestInvalidate: () -> Unit = invalidate
    private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val backdropRect = RectF()
    private var capsuleBackdrop: Bitmap? = null
    private var capsuleBackdropWidth = 0
    private val bgRecorder: (Canvas) -> Unit = { recordCanvas ->
        val bitmap = capsuleBackdrop
        if (bitmap != null && !bitmap.isRecycled && capsuleBackdropWidth > 0) {
            val sourceScale = bitmap.width.toFloat() / capsuleBackdropWidth.coerceAtLeast(1)
            backdropRect.set(
                0f, 0f, capsuleBackdropWidth.toFloat(),
                bitmap.height.toFloat() / sourceScale.coerceAtLeast(0.0001f),
            )
            recordCanvas.drawBitmap(bitmap, null, backdropRect, backdropPaint)
        } else {
            // 背景纹理暂不可用时保持真正透明，不以主题 surface 填充选中胶囊。
            recordCanvas.drawColor(Color.TRANSPARENT)
        }
    }
    private val blur = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) BackdropBlur { it * density } else null
    private val pill = SlidingPill(invalidate, { it * density }, palette.brand, blur)
    private var lastPillIndex = -1
    private val panelLogo = PanelLogoIcon()
    private val panelLogoAnimation = PanelLogoAnimation()
    private var logoAnimationStarted = false
    private var logoLastFrame = 0L
    private val logoSlot = 62f * density
    // 右侧收起图标随自定义尺寸放大时，动态扩大保留槽位，确保图标及柔光图层都在 View 内。
    private val hideSlot: Float
        get() {
            val iconSize = 24f * density * toolbarIconSizeScale
            val effectLayerPad = iconSize * 0.72f + 14f * density
            return maxOf(62f * density, effectLayerPad * 2f + 2f * density)
        }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint().apply { color = palette.faint }
    private val edgeFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val noticeText = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var adaptiveTargetColors: IntArray? = null
    private var adaptiveKeyTextColor: Int = palette.text
    private var adaptiveBackgroundColors: IntArray? = null
    private var adaptiveStartColors: IntArray? = null
    private var adaptiveTransitionStartedAt = 0L
    private var lastAdaptiveDiagnostic: String? = null
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconEffectLayerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var cachedIconSaturation = -1
    private var cachedIconBrightness = -1
    private var cachedIconSize = -1
    private var cachedIconGlow = -1
    private var cachedIconHue = -1
    private var toolbarIconSizeScale = 1f
    private var toolbarIconGlowScale = 1f
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectedIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glassEffectPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val backdropMatrix = Matrix()
    // 每个图标独立持有 RuntimeShader/Backdrop BitmapShader，避免同一 Shader 在一帧内
    // 被多个图标连续改写 uniform 与纹理矩阵，导致 GPU 延迟执行时出现串帧/闪烁。
    private val liquidGlassShaders = HashMap<Pair<Icon, Int>, RuntimeShader>()
    private var liquidGlassShaderUnavailable = false
    private var backdropShaderBitmap: Bitmap? = null
    private val backdropShaders = HashMap<Pair<Icon, Int>, BitmapShader>()
    private var backdropProvider: (() -> Bitmap?)? = null
    private val iconMaskCache = HashMap<Pair<Icon, Int>, Bitmap>()
    private val iconMaskShaderCache = HashMap<Pair<Icon, Int>, BitmapShader>()

    init {
        // 工具栏图标以键帽底色（Palette.surface）为对比度基准，而不是候选文字色或动态背景色。
        setAdaptiveColors(null)
    }

    fun setBackdropProvider(provider: (() -> Bitmap?)?) {
        backdropProvider = provider
    }

    fun setAdaptiveKeyBackground(color: Int) {
        setAdaptiveColors(IntArray(tools.size + 1) { color })
    }

    /** 直接同步键帽文字的实际颜色；背景采样只负责玻璃折射，不再改写图标色相。 */
    fun setAdaptiveKeyTextColor(color: Int) {
        if (adaptiveKeyTextColor == color) return
        adaptiveKeyTextColor = color
        setAdaptiveColors(adaptiveBackgroundColors)
    }

    private fun iconMask(icon: Icon, renderSize: Int, iconSize: Float): Bitmap {
        val key = icon to renderSize
        return iconMaskCache.getOrPut(key) {
            Bitmap.createBitmap(renderSize, renderSize, Bitmap.Config.ARGB_8888).also { bitmap ->
                val maskCanvas = Canvas(bitmap)
                val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.WHITE
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                PanelIcons.draw(maskCanvas, icon, renderSize / 2f, renderSize / 2f, iconSize, maskPaint)
            }
        }
    }

    /** 中间那排滑过去的距离（像素）。 */
    var aiMode = false
    private var activePanel: PanelKind? = null
    private var compactVoiceExpanded = false
    private var compactVoiceProgress = 0f
    private var compactVoiceAnimator: ValueAnimator? = null
    // 语音动效展开时，先把话筒工具平滑带到工具栏首槽；收起后恢复原滚动位置。
    private var compactVoiceOffsetAnimator: ValueAnimator? = null
    private var compactVoiceRestoreOffset: Float? = null
    private var compactVoicePinRequested = false
    // 手指滚动与语音图标归位时，图标群带轻微弹簧摆动并快速阻尼收敛。
    private var toolbarWobbleAmplitude = 0f
    private var toolbarWobbleProgress = 1f
    // 每次弹簧冲量使用不同起始相位，避免所有图标从同一拍同步启动。
    private var toolbarWobblePhaseOffset = 0f
    private var toolbarWobbleAnimator: ValueAnimator? = null
    private var lastDrawViewWidth = 0
    private var compactVoiceStyle = VoicePanelStyle.resolve(context)
    private val compactPhysicsView = PhysicsWaveView(context).apply {
        background = null
        setBackgroundColor(Color.TRANSPARENT)
        style = compactVoiceStyle.physicsStyle
        color = palette.brand
        spectrumGradient = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
            .getInt(VoicePanel.PREF_SPECTRUM_GRADIENT, 0).coerceIn(0, 5)
    }
    private val compactSpectrumView = SpectrumView(context).apply {
        background = null
        setBackgroundColor(Color.TRANSPARENT)
        lowColor = Color.rgb(235, 120, 40)
        highColor = Color.rgb(250, 175, 90)
        glowNearColor = Color.rgb(200, 212, 123)
        glowFarColor = Color.rgb(243, 90, 20)
        additive = true
    }

    /** 候选栏复用语音面板的原始频谱 View 与样式配置，不另画一套简化柱形。 */
    val isCompactVoiceActive: Boolean get() = compactVoiceExpanded || compactVoiceProgress > 0.001f

    /** Re-read voice animation preferences without rebuilding the candidate bar or losing its animation state. */
    fun refreshCompactVoiceStyle() {
        compactVoiceStyle = VoicePanelStyle.resolve(context)
        compactPhysicsView.style = compactVoiceStyle.physicsStyle
        compactPhysicsView.spectrumGradient = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
            .getInt(VoicePanel.PREF_SPECTRUM_GRADIENT, 0).coerceIn(0, 5)
        compactPhysicsView.listening = compactVoiceExpanded && !compactVoiceStyle.isDisabled && !compactVoiceStyle.isSpectrumGlow
        if (compactVoiceExpanded && compactVoiceStyle.isSpectrumGlow) compactSpectrumView.resetCollapse()
        requestInvalidate()
    }

    fun setCompactVoiceEffect(expanded: Boolean, bands: FloatArray? = null) {
        if (bands != null) {
            if (!compactVoiceStyle.isDisabled) {
                if (compactVoiceStyle.isSpectrumGlow) compactSpectrumView.feedBands(bands)
                else compactPhysicsView.updateSpectrum(bands)
            }
        }
        if (expanded) {
            if (!compactVoiceExpanded) {
                compactVoiceRestoreOffset = offset
                compactVoicePinRequested = true
            }
            if (!compactVoiceStyle.isDisabled) {
                if (compactVoiceStyle.isSpectrumGlow) compactSpectrumView.resetCollapse()
                else compactPhysicsView.listening = true
            }
        } else {
            if (compactVoiceExpanded) {
                // 语音胶囊消失时给图标群一个可见的弹簧回弹冲量。
                kickToolbarWobble(0f, lastDrawViewWidth, impulse = 17f)
                compactVoicePinRequested = false
                compactVoiceOffsetAnimator?.cancel()
                compactVoiceRestoreOffset?.let { saved ->
                    if (lastDrawViewWidth > 0) animateCompactVoiceOffset(saved, lastDrawViewWidth)
                }
                compactVoiceRestoreOffset = null
            }
            if (!compactVoiceStyle.isDisabled) {
                if (compactVoiceStyle.isSpectrumGlow) compactSpectrumView.collapse()
                else compactPhysicsView.listening = false
            }
        }
        if (compactVoiceExpanded != expanded) {
            compactVoiceExpanded = expanded
            compactVoiceAnimator?.cancel()
            compactVoiceAnimator = ValueAnimator.ofFloat(compactVoiceProgress, if (expanded) 1f else 0f).apply {
                duration = 520L
                interpolator = DecelerateInterpolator(1.15f)
                addUpdateListener {
                    compactVoiceProgress = it.animatedValue as Float
                    requestInvalidate()
                }
                start()
            }
        } else requestInvalidate()
    }

    fun updateCompactVoiceFrame(frame: VoiceAudioFrame) {
        if (compactVoiceStyle.isDisabled) return
        if (compactVoiceStyle.isSpectrumGlow) compactSpectrumView.feedBands(frame.spectrum)
        else {
            compactPhysicsView.updateSpectrum(frame.spectrum)
            compactPhysicsView.updateWaveform(frame.waveform, frame.rms, frame.peak)
        }
        requestInvalidate()
    }

    /** 将话筒图标所在槽位平滑移动到工具栏最左侧；循环工具栏按最短等价滚动距离移动。 */
    private fun animateCompactVoiceOffset(targetOffset: Float, viewWidth: Int) {
        if (viewWidth <= 0 || tools.isEmpty()) return
        val target = if (isLoopingScroll) {
            val cycle = (middleSlot(viewWidth) * tools.size).coerceAtLeast(1f)
            targetOffset + kotlin.math.round((offset - targetOffset) / cycle) * cycle
        } else targetOffset.coerceIn(0f, maxOffset(viewWidth))
        if (abs(target - offset) < 0.5f) return
        autoScroll.cancel()
        compactVoiceOffsetAnimator?.cancel()
        compactVoiceOffsetAnimator = ValueAnimator.ofFloat(offset, target).apply {
            duration = 420L
            // A gentle overshoot, followed by icon-group wobble, makes the microphone return feel springy.
            interpolator = android.view.animation.OvershootInterpolator(0.58f)
            addUpdateListener {
                val previous = offset
                offset = it.animatedValue as Float
                kickToolbarWobble(offset - previous, viewWidth)
                requestInvalidate()
            }
            start()
        }
    }

    private fun pinVoiceToLeadingEdge(viewWidth: Int) {
        val voiceIndex = tools.indexOf(ToolbarTool.VOICE)
        if (voiceIndex < 0) return
        // offset = voiceIndex * slot 时，话筒中心恰好落在首个可见槽位中心。
        animateCompactVoiceOffset(middleSlot(viewWidth) * voiceIndex, viewWidth)
    }

    fun setActivePanel(kind: PanelKind?) {
        // 网络表情是临时结果层，不应把工具栏 Emoji 图标保持为选中状态。
        val selectionPanel = kind?.takeUnless { it == PanelKind.NETWORK_EMOJI }
        if (activePanel == selectionPanel) {
            if (selectionPanel == null) {
                lastPillIndex = -1
                pill.hide()
            }
            return
        }
        val previousActiveTool = tools.firstOrNull { isToolActive(it) }
        activePanel = selectionPanel
        val nextActiveTool = tools.firstOrNull { isToolActive(it) }
        if (previousActiveTool != nextActiveTool) {
            previousActiveTool?.let(ToolbarMotionIcons::stop)
            nextActiveTool?.let(ToolbarMotionIcons::play)
        }
        autoScrolledSelection = -1
        autoScroll.cancel()
        if (selectionPanel == null) {
            lastPillIndex = -1
            pill.hide()
        }
    }

    private fun isToolActive(tool: ToolbarTool): Boolean = when (activePanel) {
        PanelKind.AI_CHAT -> tool == ToolbarTool.AI_CHAT
        PanelKind.AI_EXPRESSION -> tool == ToolbarTool.AI_EXPRESSION
        PanelKind.KEYBOARDS -> tool == ToolbarTool.KEYBOARDS
        PanelKind.EMOJI -> tool == ToolbarTool.EMOJI
        PanelKind.SYMBOLS -> tool == ToolbarTool.SYMBOLS
        PanelKind.CLIPBOARD -> tool == ToolbarTool.CLIPBOARD
        PanelKind.DOWNLOAD_PRO -> tool == ToolbarTool.DOWNLOAD_PRO
        PanelKind.PHRASES -> tool == ToolbarTool.PHRASES
        PanelKind.CONTEXT_TOOLS -> tool == ToolbarTool.TRANSLATE
        PanelKind.PIECES -> tool == ToolbarTool.CLIPBOARD
        PanelKind.WIFI -> tool == ToolbarTool.WIFI
        PanelKind.NETWORK_EMOJI -> tool == ToolbarTool.EMOJI
        PanelKind.DYNAMIC_BACKGROUND, PanelKind.KEY_EFFECTS, PanelKind.TOOLBAR, PanelKind.TOOLBAR_ICON_EFFECTS, PanelKind.FUNCTIONS ->
            tool == ToolbarTool.SETTINGS
        else -> false
    }

    var offset = 0f
        private set

    // 面板切换后仅在首次选中时把目标工具带入视口；用户随后手动滚动不被每帧抢回。
    private var autoScrolledSelection = -1
    // 分屏/旋转改变视口后，即使选中工具没变，也必须重新计算其可见位置。
    private var lastAutoScrollViewportWidth = -1
    private var autoScrollMax = 0f
    private val autoScrollHolder = FloatValueHolder(0f)
    private val autoScroll = SpringAnimation(autoScrollHolder).apply {
        spring = SpringForce().apply {
            // 低一些的刚度与略低阻尼，让滑动停止后保留更明显的惯性滑行。
            stiffness = 270f
            dampingRatio = 0.78f
        }
        addUpdateListener { _, value, _ ->
            offset = if (isLoopingScroll) value else value.coerceIn(0f, autoScrollMax)
            requestInvalidate()
        }
    }

    // 极窄窗口/分屏尺寸下也保持正数槽宽，避免触摸命中计算出现负数或除零。
    private fun middleWidth(viewWidth: Int) = (viewWidth - logoSlot - hideSlot).coerceAtLeast(1f)

    private fun middleSlot(viewWidth: Int) = middleWidth(viewWidth) / tools.size.coerceIn(1, MAX_VISIBLE_SLOTS)

    val isLoopingScroll: Boolean get() = tools.size > 1

    fun maxOffset(viewWidth: Int) = (middleSlot(viewWidth) * tools.size - middleWidth(viewWidth)).coerceAtLeast(0f)

    private fun nearestCycleDelta(index: Int, baseIndex: Long): Int {
        if (tools.isEmpty()) return 0
        val count = tools.size.toLong()
        val forward = Math.floorMod(index.toLong() - baseIndex, count).toInt()
        return if (forward > tools.size / 2) forward - tools.size else forward
    }

    private fun kickToolbarWobble(delta: Float, viewWidth: Int, impulse: Float = 0f) {
        if (tools.isEmpty() || viewWidth <= 0 || (abs(delta) < 0.15f && impulse == 0f)) return
        val slot = middleSlot(viewWidth).coerceAtLeast(1f)
        val scrollImpulse = if (abs(delta) >= 0.15f) {
            kotlin.math.sign(delta) * (4.2f + abs(delta) / slot * 48f)
        } else 0f
        val incoming = scrollImpulse + impulse
        toolbarWobbleAmplitude = (toolbarWobbleAmplitude * 0.34f + incoming * 1.42f).coerceIn(-58f, 58f)
        toolbarWobbleAnimator?.cancel()
        toolbarWobbleProgress = 0f
        toolbarWobblePhaseOffset = (SystemClock.uptimeMillis() % 1700L) / 1700f * 6.28318f
        toolbarWobbleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 760L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                toolbarWobbleProgress = it.animatedValue as Float
                requestInvalidate()
            }
            start()
        }
    }

    // 滑动时模拟一阵风从手指方向吹过：图标逐个错相倾斜、顺风偏移并形成柔和波浪。
    private fun iconWobbleEnvelope(relative: Int): Float =
        kotlin.math.exp(-abs(relative.toFloat()) * 0.10f)

    private fun windPhase(relative: Int): Float {
        val progress = toolbarWobbleProgress.coerceIn(0f, 1f)
        // 相位随滑动进度向前推进，风从一侧扫向另一侧，而不是每个图标同时抖动。
        return progress * 13.5f - relative * 1.08f + toolbarWobblePhaseOffset
    }

    private fun iconWobbleAngle(relative: Int): Float {
        val progress = toolbarWobbleProgress.coerceIn(0f, 1f)
        val envelope = kotlin.math.exp(-progress * 1.85f) * iconWobbleEnvelope(relative)
        return toolbarWobbleAmplitude * 0.62f * envelope * kotlin.math.sin(windPhase(relative))
    }

    private fun iconWobbleShift(relative: Int): Float {
        val progress = toolbarWobbleProgress.coerceIn(0f, 1f)
        val envelope = kotlin.math.exp(-progress * 1.85f) * iconWobbleEnvelope(relative)
        // 风向偏移加上沿图标栏传播的波峰，幅度较大但仍限制在槽位安全范围。
        val gust = kotlin.math.sin(windPhase(relative) + 0.72f)
        return toolbarWobbleAmplitude * 0.48f * density * envelope * gust
    }

    private fun iconWobbleY(relative: Int): Float {
        val progress = toolbarWobbleProgress.coerceIn(0f, 1f)
        val envelope = kotlin.math.exp(-progress * 1.85f) * iconWobbleEnvelope(relative)
        return toolbarWobbleAmplitude * 0.24f * density * envelope *
            kotlin.math.sin(windPhase(relative) + 1.9f)
    }

    private fun iconWobbleScale(relative: Int): Float {
        val progress = toolbarWobbleProgress.coerceIn(0f, 1f)
        val envelope = kotlin.math.exp(-progress * 1.85f) * iconWobbleEnvelope(relative)
        return 1f + toolbarWobbleAmplitude * 0.0018f * envelope *
            kotlin.math.sin(windPhase(relative) + 2.5f)
    }

    fun scrollTo(value: Float, viewWidth: Int) {
        val previous = offset
        autoScroll.cancel()
        compactVoiceOffsetAnimator?.cancel()
        offset = if (isLoopingScroll) value else value.coerceIn(0f, maxOffset(viewWidth))
        kickToolbarWobble(offset - previous, viewWidth)
        if (compactVoiceExpanded) compactVoiceRestoreOffset = offset
    }

    /** 无限循环模式不设边界；普通单项工具栏仍保留有限滚动与橡皮筋回弹。 */
    fun scrollToElastic(value: Float, viewWidth: Int, overscrollLimit: Float) {
        val previous = offset
        autoScroll.cancel()
        compactVoiceOffsetAnimator?.cancel()
        if (isLoopingScroll) {
            offset = value
        } else {
            val limit = overscrollLimit.coerceAtLeast(1f)
            offset = value.coerceIn(-limit, maxOffset(viewWidth) + limit)
        }
        kickToolbarWobble(offset - previous, viewWidth)
        if (compactVoiceExpanded) compactVoiceRestoreOffset = offset
    }

    /** 选中项切换到视口外时平滑滚入；不会在用户手动滚动期间持续抢夺滚动位置。 */
    private fun revealSelection(index: Int, viewWidth: Int) {
        if (lastAutoScrollViewportWidth != viewWidth) {
            lastAutoScrollViewportWidth = viewWidth
            autoScrolledSelection = -1
            autoScroll.cancel()
            if (!isLoopingScroll) offset = offset.coerceIn(0f, maxOffset(viewWidth))
        }
        if (index < 0 || index >= tools.size || index == autoScrolledSelection) return
        autoScrolledSelection = index
        val slot = middleSlot(viewWidth)
        val target = if (isLoopingScroll) {
            // 把当前面板对应的图标沿圆环最短方向带到视口中心，不会跳到有限列表的端点。
            val cycle = slot * tools.size
            val base = slot * (index + 0.5f) - middleWidth(viewWidth) / 2f
            base + kotlin.math.round((offset - base) / cycle) * cycle
        } else {
            val left = logoSlot + slot * (index + 0.5f) - offset
            val visibleLeft = logoSlot + slot * 0.55f
            val visibleRight = viewWidth - hideSlot - slot * 0.55f
            when {
                left < visibleLeft -> offset - (visibleLeft - left)
                left > visibleRight -> offset + (left - visibleRight)
                else -> offset
            }.coerceIn(0f, maxOffset(viewWidth))
        }
        if (kotlin.math.abs(target - offset) < 1f) return
        autoScroll.cancel()
        autoScrollMax = maxOffset(viewWidth)
        autoScrollHolder.value = offset
        autoScroll.spring.finalPosition = target
        autoScroll.start()
    }

    /** 为每个工具图标分别采样背景 RGB；中间图标随横向滚动更新采样位置。 */
    fun sampleXs(viewWidth: Int): FloatArray {
        val slot = middleSlot(viewWidth)
        if (!isLoopingScroll) {
            return FloatArray(tools.size + 1) { index ->
                if (index < tools.size) logoSlot + slot * (index + 0.5f) - offset
                else viewWidth - hideSlot / 2f
            }
        }
        val position = offset / slot
        val baseIndex = floor(position).toLong()
        val fraction = position - baseIndex.toFloat()
        val visibleSlots = kotlin.math.ceil(middleWidth(viewWidth) / slot).toInt().coerceAtLeast(1)
        val centerSlot = (visibleSlots - 1) / 2
        val centerBaseIndex = baseIndex + centerSlot
        return FloatArray(tools.size + 1) { index ->
            if (index < tools.size) {
                val relative = centerSlot + nearestCycleDelta(index, centerBaseIndex)
                logoSlot + slot * (relative + 0.5f - fraction)
            } else viewWidth - hideSlot / 2f
        }
    }

    /** 工具栏胶囊中的图标保留各自固定配色，不再随系统主题、键帽文字或背景采样变色。 */
    private fun fixedIconColor(tool: ToolbarTool?): Int = when (tool) {
        ToolbarTool.EMOJI -> 0xFF95664C.toInt()
        ToolbarTool.KEYBOARDS -> 0xFF579FEA.toInt()
        ToolbarTool.VOICE -> 0xFF398FE0.toInt()
        ToolbarTool.SYMBOLS -> 0xFFFFA66F.toInt()
        ToolbarTool.CLIPBOARD -> 0xFF398FE0.toInt()
        ToolbarTool.DOWNLOAD_PRO -> 0xFF269B70.toInt()
        ToolbarTool.TRANSLATE -> 0xFF55A9EA.toInt()
        ToolbarTool.AI_EXPRESSION -> 0xFF9C83E9.toInt()
        ToolbarTool.AI_CHAT -> 0xFF65BFE6.toInt()
        ToolbarTool.PHRASES -> 0xFFF19AB7.toInt()
        ToolbarTool.WIFI -> 0xFF397FCB.toInt()
        ToolbarTool.RESIZE -> 0xFF9C83E9.toInt()
        ToolbarTool.SWITCH_INPUT_METHOD -> 0xFF65BFA6.toInt()
        ToolbarTool.SETTINGS -> 0xFF9CA9C8.toInt()
        ToolbarTool.SCAN -> 0xFFA88BEF.toInt()
        null -> 0xFF9AA8C8.toInt()
    }

    private fun blendColor(background: Int, foreground: Int, amount: Float): Int {
        val a = amount.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(background) * (1f - a) + Color.red(foreground) * a).toInt(),
            (Color.green(background) * (1f - a) + Color.green(foreground) * a).toInt(),
            (Color.blue(background) * (1f - a) + Color.blue(foreground) * a).toInt(),
        )
    }

    private fun relativeLuminance(color: Int): Float {
        fun linear(channel: Int): Double {
            val value = channel / 255.0
            return if (value <= 0.04045) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
        }
        return (0.2126 * linear(Color.red(color)) + 0.7152 * linear(Color.green(color)) +
            0.0722 * linear(Color.blue(color))).toFloat()
    }

    private fun contrastRatio(first: Float, second: Float): Float {
        val lighter = maxOf(first, second)
        val darker = minOf(first, second)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

    /** 新采样色从当前显示色继续缓动，避免背景每次采样都重置动画造成跳色。 */
    fun setAdaptiveColors(backgroundColors: IntArray?) {
        adaptiveBackgroundColors = backgroundColors?.copyOf()
        val next = IntArray(tools.size + 1) { index ->
            fixedIconColor(tools.getOrNull(index))
        }
        val diagnostic = buildString {
            append("backgrounds=")
            append(backgroundColors?.joinToString(",") { "#%08X".format(it) } ?: "theme_surface")
            append(" iconColors=")
            append(next.joinToString(",") { "#%08X".format(it) })
        }
        if (diagnostic != lastAdaptiveDiagnostic) {
            lastAdaptiveDiagnostic = diagnostic
            Log.i("QJ_TOOLBAR_COLOR", diagnostic)
        }
        if (adaptiveTargetColors?.contentEquals(next) == true) return
        val now = SystemClock.uptimeMillis()
        adaptiveStartColors = animatedColors(now) ?: next.copyOf()
        adaptiveTargetColors = next
        adaptiveTransitionStartedAt = now
    }

    /** 视频层只有整帧亮度时，用中性灰还原背景明暗，再走统一主题色与对比度算法。 */
    fun setAdaptiveLuminance(luminance: Float, count: Int) {
        val channel = (luminance.coerceIn(0f, 1f) * 255f).toInt()
        val sampledBackground = Color.rgb(channel, channel, channel)
        setAdaptiveColors(IntArray(count) { sampledBackground })
    }

    private fun animatedColors(now: Long): IntArray? {
        val target = adaptiveTargetColors ?: return null
        val start = adaptiveStartColors ?: return target
        val progress = ((now - adaptiveTransitionStartedAt).toFloat() / COLOR_TRANSITION_MS).coerceIn(0f, 1f)
        val eased = progress * progress * (3f - 2f * progress)
        val colors = IntArray(target.size) { index ->
            val from = start.getOrElse(index) { target[index] }
            val to = target[index]
            Color.rgb(
                (Color.red(from) + (Color.red(to) - Color.red(from)) * eased).toInt(),
                (Color.green(from) + (Color.green(to) - Color.green(from)) * eased).toInt(),
                (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * eased).toInt(),
            )
        }
        if (progress >= 1f) adaptiveStartColors = null
        return colors
    }

    private fun iconMaskShader(icon: Icon, renderSize: Int, iconSize: Float): BitmapShader {
        val key = icon to renderSize
        return iconMaskShaderCache.getOrPut(key) {
            BitmapShader(iconMask(icon, renderSize, iconSize), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
    }

    /**
     * 让辉光沿图标真实笔画扩散，而不是在图标背后绘制一块阴影。
     * 两层柔焦都先于原图标绘制；原始彩色/线稿图标随后完整覆盖中心笔画，
     * 因此只增加边缘光晕，不改变图标本身的颜色、形状或线宽。
     */
    private fun syncToolbarIconEffects() {
        val prefs = Settings.preferences(context)
        val saturation = prefs.getInt(Settings.KEY_TOOLBAR_ICON_SATURATION, 100).coerceIn(0, 200)
        val brightness = prefs.getInt(Settings.KEY_TOOLBAR_ICON_BRIGHTNESS, 100).coerceIn(40, 160)
        val size = prefs.getInt(Settings.KEY_TOOLBAR_ICON_SIZE, 100).coerceIn(70, 130)
        val glow = prefs.getInt(Settings.KEY_TOOLBAR_ICON_GLOW, 100).coerceIn(0, 200)
        val hue = prefs.getInt(Settings.KEY_TOOLBAR_ICON_HUE, 0).coerceIn(0, 360)
        if (saturation == cachedIconSaturation && brightness == cachedIconBrightness &&
            size == cachedIconSize && glow == cachedIconGlow && hue == cachedIconHue
        ) return
        cachedIconSaturation = saturation
        cachedIconBrightness = brightness
        cachedIconSize = size
        cachedIconGlow = glow
        cachedIconHue = hue
        toolbarIconSizeScale = size / 100f
        toolbarIconGlowScale = glow / 100f
        if (saturation == 100 && brightness == 100 && hue == 0) {
            iconEffectLayerPaint.colorFilter = null
        } else {
            val sat = saturation / 100f
            val inv = 1f - sat
            val bright = brightness / 100f
            val matrix = ColorMatrix(floatArrayOf(
                (0.213f + 0.787f * sat) * bright, 0.715f * inv * bright, 0.072f * inv * bright, 0f, 0f,
                0.213f * inv * bright, (0.715f + 0.285f * sat) * bright, 0.072f * inv * bright, 0f, 0f,
                0.213f * inv * bright, 0.715f * inv * bright, (0.072f + 0.928f * sat) * bright, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ))
            val hueMatrix = ColorMatrix().apply { setRotate(0, hue.toFloat()) }
            matrix.postConcat(hueMatrix)
            iconEffectLayerPaint.colorFilter = ColorMatrixColorFilter(matrix)
        }
    }

    /** 对整枚图标统一应用饱和度、亮度、尺寸与轮廓柔光，彩色/动态图标也能保持一致。 */
    private fun drawStyledIcon(
        canvas: Canvas,
        icon: Icon,
        tool: ToolbarTool?,
        cx: Float,
        cy: Float,
        baseSize: Float,
        color: Int,
        backdrop: Bitmap?,
        viewWidth: Int,
        liquidGlassEnabled: Boolean,
        selected: Boolean = false,
    ) {
        val size = baseSize * toolbarIconSizeScale
        val pad = size * 0.72f + 14f * density
        val layer = canvas.saveLayer(cx - pad, cy - pad, cx + pad, cy + pad, iconEffectLayerPaint)
        if (selected) canvas.scale(1.035f, 1.035f, cx, cy)
        if (toolbarIconGlowScale > 0f) drawIconGlow(canvas, icon, cx, cy, size, color, toolbarIconGlowScale)
        when {
            tool != null && ToolbarMotionIcons.supports(tool) -> {
                if (ToolbarMotionIcons.draw(canvas, tool, cx, cy, size, color)) requestInvalidate()
            }
            ToolbarColorIcons.supports(icon) -> ToolbarColorIcons.draw(canvas, icon, cx, cy, size)
            liquidGlassEnabled -> drawLiquidGlassIcon(canvas, icon, cx, cy, size, backdrop, viewWidth, color)
            selected -> {
                selectedIconPaint.color = withAlpha(color, 248)
                selectedIconPaint.strokeWidth = 1.9f * density
                PanelIcons.draw(canvas, icon, cx, cy, size, selectedIconPaint)
            }
            else -> {
                stroke.shader = null
                stroke.color = color
                PanelIcons.draw(canvas, icon, cx, cy, size, stroke)
            }
        }
        canvas.restoreToCount(layer)
    }

    private fun drawIconGlow(canvas: Canvas, icon: Icon, cx: Float, cy: Float, size: Float, color: Int, strength: Float) {
        if (strength <= 0f) return
        glowPaint.style = Paint.Style.STROKE
        glowPaint.strokeCap = Paint.Cap.ROUND
        glowPaint.strokeJoin = Paint.Join.ROUND
        glowPaint.shader = null

        // 外层：低透明度、较宽的柔光，负责让发光效果在静止时也能辨认。
        glowPaint.color = withAlpha(color, (92f * strength).toInt().coerceIn(0, 255))
        glowPaint.strokeWidth = (5.4f + 0.7f * (strength - 1f)) * density
        glowPaint.maskFilter = BlurMaskFilter((4.2f * strength).coerceAtLeast(0.5f) * density, BlurMaskFilter.Blur.NORMAL)
        PanelIcons.draw(canvas, icon, cx, cy, size, glowPaint)

        // 内层：更窄、更清晰的光沿，仍然严格贴合图标笔画。
        glowPaint.color = withAlpha(color, (112f * strength).toInt().coerceIn(0, 255))
        glowPaint.strokeWidth = (3.1f + 0.35f * (strength - 1f)) * density
        glowPaint.maskFilter = BlurMaskFilter((1.65f * strength).coerceAtLeast(0.35f) * density, BlurMaskFilter.Blur.NORMAL)
        PanelIcons.draw(canvas, icon, cx, cy, size, glowPaint)

        // 清理可变 Paint 状态，避免模糊滤镜泄漏到后续图标或其它绘制。
        glowPaint.maskFilter = null
    }

    /**
     * 玻璃材质直接作用于图标笔画，不绘制圆角方框。
     * Refraction / dispersion 核心思路移植自 Kyant0/AndroidLiquidGlass (Backdrop)：
     * https://github.com/Kyant0/AndroidLiquidGlass
     * Copyright 2025 Kyant, Apache-2.0。此处改为 View/Canvas 字形 alpha mask，
     * 并由输入法当前背景纹理作为 backdrop shader，不依赖 Compose Backdrop 容器。
     */
    private fun drawLiquidGlassIcon(
        canvas: Canvas,
        icon: Icon,
        cx: Float,
        cy: Float,
        size: Float,
        backdrop: Bitmap?,
        viewWidth: Int,
        tintColor: Int,
    ) {
        val brand = tintColor
        fun drawStableGlassStroke() {
            // 软件 Canvas、纹理暂不可用或 Shader 初始化失败时，使用稳定的双层玻璃描边。
            glassPaint.style = Paint.Style.STROKE
            glassPaint.strokeCap = Paint.Cap.ROUND
            glassPaint.strokeJoin = Paint.Join.ROUND
            glassPaint.color = withAlpha(brand, 224)
            PanelIcons.draw(canvas, icon, cx, cy, size, glassPaint)
            glassPaint.color = withAlpha(Color.WHITE, 104)
            canvas.save()
            canvas.translate(-0.35f * density, -0.45f * density)
            PanelIcons.draw(canvas, icon, cx, cy, size, glassPaint)
            canvas.restore()
        }
        if (Build.VERSION.SDK_INT < 33 || !canvas.isHardwareAccelerated ||
            liquidGlassShaderUnavailable || backdrop == null || backdrop.isRecycled) {
            drawStableGlassStroke()
            return
        }

        try {
            val padding = 5.5f * density
            val renderSize = kotlin.math.ceil(size + padding * 2f).toInt().coerceAtLeast(8)
            iconMask(icon, renderSize, size)
            if (backdropShaderBitmap !== backdrop) {
                backdropShaderBitmap = backdrop
                backdropShaders.clear()
                liquidGlassShaders.clear()
            }
            val shaderKey = icon to renderSize
            val shader = liquidGlassShaders.getOrPut(shaderKey) { RuntimeShader(LIQUID_GLASS_ICON_AGSL) }
            val sourceScale = backdrop.width.toFloat() / viewWidth.coerceAtLeast(1)
            val sourceShader = backdropShaders.getOrPut(shaderKey) {
                BitmapShader(backdrop, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }

            backdropMatrix.setScale(sourceScale, sourceScale)
            backdropMatrix.postTranslate((cx - renderSize / 2f) * sourceScale, (cy - renderSize / 2f) * sourceScale)
            sourceShader.setLocalMatrix(backdropMatrix)
            shader.setInputShader("content", iconMaskShader(icon, renderSize, size))
            shader.setInputShader("backdrop", sourceShader)
            shader.setFloatUniform("size", renderSize.toFloat(), renderSize.toFloat())
            shader.setFloatUniform("refractionHeight", 5.5f * density)
            shader.setFloatUniform("refractionAmount", -4.8f * density)
            shader.setFloatUniform("depthEffect", 0.16f)
            shader.setFloatUniform("chromaticAberration", 0.72f)
            shader.setFloatUniform(
                "tint",
                Color.red(brand) / 255f,
                Color.green(brand) / 255f,
                Color.blue(brand) / 255f,
                1f,
            )
            glassEffectPaint.color = Color.WHITE
            glassEffectPaint.shader = shader
            val left = cx - renderSize / 2f
            val top = cy - renderSize / 2f
            val save = canvas.save()
            try {
                canvas.translate(left, top)
                canvas.drawRect(0f, 0f, renderSize.toFloat(), renderSize.toFloat(), glassEffectPaint)
            } finally {
                canvas.restoreToCount(save)
            }
        } catch (_: RuntimeException) {
            // 图形驱动/系统不支持当前 AGSL 时，停用故障 Shader 并保持图标可见，不让工具栏闪烁或崩溃。
            liquidGlassShaderUnavailable = true
            liquidGlassShaders.clear()
            backdropShaders.clear()
            drawStableGlassStroke()
        } finally {
            glassEffectPaint.shader = null
        }
    }

    fun onLogo(x: Float) = x < logoSlot

    fun onHide(x: Float, viewWidth: Int) = x > viewWidth - hideSlot

    /** 中间那排 [x] 处的工具；落在空处（全移除了）为 null。 */
    fun toolAt(x: Float, viewWidth: Int): ToolbarTool? {
        if (tools.isEmpty()) return null
        var hitX = x
        // 展开的频谱胶囊占用话筒右侧空间；该区域不触发工具点击，
        // 胶囊右侧的图标命中坐标反向扣除扩展宽度，与绘制位移保持一致。
        if (compactVoiceProgress > 0f) {
            val slot = middleSlot(viewWidth)
            val divider = viewWidth - hideSlot
            val visibleSlots = kotlin.math.ceil((divider - logoSlot) / slot).toInt().coerceAtLeast(1)
            val centerSlot = (visibleSlots - 1) / 2
            val baseIndex = floor(offset / slot.coerceAtLeast(1f)).toLong()
            val fraction = offset / slot.coerceAtLeast(1f) - baseIndex.toFloat()
            val voiceIndex = tools.indexOf(ToolbarTool.VOICE)
            if (voiceIndex >= 0) {
                val relative = if (isLoopingScroll) centerSlot + nearestCycleDelta(voiceIndex, baseIndex + centerSlot)
                    else voiceIndex - baseIndex.toInt()
                val voiceCx = logoSlot + slot * (relative + 0.5f - fraction)
                val width = if (voiceCx in logoSlot..divider) {
                    (divider - voiceCx - 34f * density).coerceAtLeast(0f) * compactVoiceProgress
                } else 0f
                val left = voiceCx + 20f * density
                val right = left + width
                if (width > 1f && x in left..right) return null
                if (width > 1f && x > right) hitX -= width
            }
        }
        val position = floor((hitX - logoSlot + offset) / middleSlot(viewWidth)).toLong()
        val index = if (isLoopingScroll) Math.floorMod(position, tools.size.toLong()).toInt()
            else position.toInt().coerceIn(0, tools.size - 1)
        return tools[index]
    }

    /** 工具栏位置上临时放的一句提示（功能要先去设置里配好）：左边提示图标，中间一行字，右边 ›，整条可点。 */
    fun drawNotice(canvas: Canvas, viewWidth: Int, message: String) {
        val cy = barHeight / 2
        stroke.color = palette.brand
        PanelIcons.draw(canvas, Icon.INFO, 30 * density, cy, 22 * density, stroke)
        noticeText.color = palette.text
        noticeText.textSize = 13 * density
        val left = 52 * density
        val right = viewWidth - 44 * density
        val shown = TextUtils.ellipsize(message, noticeText, right - left, TextUtils.TruncateAt.END).toString()
        canvas.drawText(shown, left, cy - (noticeText.descent() + noticeText.ascent()) / 2, noticeText)
        stroke.color = palette.gloss
        PanelIcons.draw(canvas, Icon.CHEVRON, viewWidth - 26 * density, cy, 20 * density, stroke)
    }

    fun draw(canvas: Canvas, viewWidth: Int) {
        lastDrawViewWidth = viewWidth
        syncToolbarIconEffects()
        if (compactVoiceExpanded && compactVoicePinRequested) {
            compactVoicePinRequested = false
            pinVoiceToLeadingEdge(viewWidth)
        }
        val cy = barHeight / 2
        val iconColors = animatedColors(SystemClock.uptimeMillis())
            ?: IntArray(tools.size + 1) { fixedIconColor(tools.getOrNull(it)) }
        // 与面板表头共用同一款品牌标记；首次显示时播放弹簧入场动画。
        val safeLogoSize = (barHeight - 6f * density).coerceAtLeast(16f * density)
        val logoSize = minOf(30f * density, safeLogoSize)
        val logoCentre = (logoSlot / 2).coerceAtLeast(logoSize / 2f + 2f * density)
        if (!logoAnimationStarted) {
            panelLogoAnimation.play()
            logoAnimationStarted = true
            logoLastFrame = 0L
        }
        val logoNow = SystemClock.uptimeMillis()
        val logoDt = if (logoLastFrame == 0L) 0.016f
            else ((logoNow - logoLastFrame) / 1000f).coerceIn(0f, 0.032f)
        logoLastFrame = logoNow
        panelLogo.draw(canvas, logoCentre, cy, logoSize,
            panelLogoAnimation.progress(logoNow), panelLogoAnimation.sx.value, panelLogoAnimation.sy.value)
        if (panelLogoAnimation.update(logoDt, logoNow)) {
            requestInvalidate()
        } else {
            logoLastFrame = 0L
        }

        val liquidGlassEnabled = Settings.preferences(context).getBoolean(Settings.KEY_LIQUID_GLASS_ICONS, true)
        val backdrop = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) backdropProvider?.invoke() else null
        capsuleBackdrop = backdrop
        capsuleBackdropWidth = viewWidth
        val slot = middleSlot(viewWidth)
        val divider = viewWidth - hideSlot
        val selectedIndex = tools.indexOfFirst(::isToolActive)
        if (!compactVoiceExpanded) revealSelection(selectedIndex, viewWidth)
        // 用无界偏移量计算圆环相位；逻辑索引按工具数量取模，因此左右两端都能无缝接回另一端。
        val slotPosition = offset / slot.coerceAtLeast(1f)
        val baseIndex = floor(slotPosition).toLong()
        val fraction = slotPosition - baseIndex.toFloat()
        val visibleSlots = kotlin.math.ceil((divider - logoSlot) / slot).toInt().coerceAtLeast(1)
        val centerSlot = (visibleSlots - 1) / 2
        val voiceIndex = tools.indexOf(ToolbarTool.VOICE)
        val voiceRelative = if (voiceIndex < 0) Int.MIN_VALUE else if (isLoopingScroll) {
            centerSlot + nearestCycleDelta(voiceIndex, baseIndex + centerSlot)
        } else voiceIndex - baseIndex.toInt()
        val voiceCenterX = if (voiceRelative == Int.MIN_VALUE) 0f
            else logoSlot + slot * (voiceRelative + 0.5f - fraction)
        val voiceEffectWidth = if (voiceRelative != Int.MIN_VALUE &&
            voiceCenterX in logoSlot..divider && compactVoiceProgress > 0f && !compactVoiceStyle.isDisabled
        ) (divider - voiceCenterX - 34f * density).coerceAtLeast(0f) * compactVoiceProgress else 0f
        val selectedRelative = if (selectedIndex >= 0) {
            if (isLoopingScroll) centerSlot + nearestCycleDelta(selectedIndex, baseIndex + centerSlot)
            else selectedIndex - baseIndex.toInt()
        } else Int.MIN_VALUE
        fun iconIndex(relative: Int): Int {
            val raw = baseIndex + relative
            return if (isLoopingScroll) Math.floorMod(raw, tools.size.toLong()).toInt()
                else raw.toInt().coerceIn(0, tools.lastIndex)
        }
        fun arcY(relative: Int): Float {
            val position = relative + 0.5f - fraction
            val center = (visibleSlots - 1) / 2f
            val angle = (position - center) * 0.34f
            return (1f - cos(angle)) * 3.6f * density
        }
        // 滚动时采用 LoopIconBar 的中心鱼眼 + 边缘收缩：中心图标突出，
        // 两侧逐级缩小并轻微向中心倾斜，循环槽位仍保持无缝衔接。
        fun iconDistance(relative: Int): Float {
            val position = relative + 0.5f - fraction
            val center = (visibleSlots - 1) / 2f
            return abs(position - center) / center.coerceAtLeast(1f)
        }
        fun arcScale(relative: Int): Float {
            val distance = iconDistance(relative).coerceIn(0f, 1.6f)
            val fishEye = 0.30f * kotlin.math.exp(-distance * 1.55f)
            val edgeShrink = 0.20f * (distance / 1.15f).coerceIn(0f, 1f)
            val arc = (1f - cos((relative + 0.5f - fraction - (visibleSlots - 1) / 2f) * 0.34f)) * 0.035f
            return (1f + fishEye - edgeShrink - arc).coerceIn(0.72f, 1.30f)
        }
        fun iconTilt(relative: Int): Float {
            val position = relative + 0.5f - fraction
            val center = (visibleSlots - 1) / 2f
            return ((position - center) * -8.5f).coerceIn(-24f, 24f)
        }
        fun iconFade(relative: Int): Int {
            val distance = iconDistance(relative)
            return (255f * (1f - ((distance - 0.72f) / 0.72f).coerceIn(0f, 0.42f))).toInt()
                .coerceIn(145, 255)
        }
        val selectedCx = if (selectedIndex >= 0) {
            logoSlot + slot * (selectedRelative + 0.5f - fraction) +
                if (selectedRelative > voiceRelative) voiceEffectWidth else 0f
        } else 0f
        val selectedCy = cy + if (selectedIndex >= 0) arcY(selectedRelative) else 0f
        if (selectedIndex >= 0) {
            if (lastPillIndex < 0 && !pill.hasPreviousPosition) {
                pill.moveTo(selectedCx + 14f * density, 56f * density, animate = false)
            }
            pill.moveTo(selectedCx, 56f * density, animate = true)
            lastPillIndex = selectedIndex
        } else if (lastPillIndex >= 0) {
            pill.hide()
            lastPillIndex = -1
        }

        canvas.save()
        canvas.clipRect(logoSlot, 0f, divider, barHeight)
        val contentLayer = canvas.saveLayer(logoSlot, 0f, divider, barHeight, null)
        // 选中胶囊与图标在同一条浅弧线上，弧度收敛，避免图标上下跳动过大。
        if (selectedIndex >= 0) {
            val save = canvas.save()
            pill.drawBase(canvas, selectedCy, viewWidth, barHeight.toInt().coerceAtLeast(1), bgRecorder)
            val tool = tools[selectedIndex]
            val iconColor = iconColors.getOrElse(selectedIndex) { fixedIconColor(tool) }
            canvas.translate(iconWobbleShift(selectedRelative), iconWobbleY(selectedRelative))
            canvas.rotate(iconWobbleAngle(selectedRelative), selectedCx, selectedCy)
            val wobbleScale = iconWobbleScale(selectedRelative)
            canvas.scale(wobbleScale, wobbleScale, selectedCx, selectedCy)
            drawStyledIcon(canvas, tool.icon, tool, selectedCx, selectedCy, 27 * density,
                iconColor, backdrop, viewWidth, liquidGlassEnabled, selected = true)
            pill.drawOptics(canvas, selectedCy)
            canvas.restoreToCount(save)
            requestInvalidate()
        } else {
            pill.draw(canvas, cy, viewWidth, barHeight.toInt().coerceAtLeast(1), bgRecorder)
        }

        // 每帧只画视口内外各一个缓冲槽位；图标索引循环，视觉上没有列表起点或终点。
        if (tools.isNotEmpty()) {
            for (relative in -1..(visibleSlots + 1)) {
                val index = iconIndex(relative)
                if (index == selectedIndex && relative == selectedRelative) continue
                val tool = tools[index]
                val baseCx = logoSlot + slot * (relative + 0.5f - fraction)
                val cx = when {
                    relative < voiceRelative -> baseCx
                    relative > voiceRelative -> baseCx + voiceEffectWidth
                    else -> baseCx
                }
                val iconColor = iconColors.getOrElse(index) { fixedIconColor(tool) }
                val iconCy = cy + arcY(relative)
                val save = canvas.save()
                val iconScale = arcScale(relative)
                canvas.scale(iconScale, iconScale, cx, iconCy)
                // 侧边图标做轻微 3D 翻转感；横向缩放模拟绕竖轴旋转，避免额外创建动画对象。
                canvas.scale(kotlin.math.cos(Math.toRadians(iconTilt(relative).toDouble())).toFloat(),
                    1f, cx, iconCy)
                canvas.translate(iconWobbleShift(relative), iconWobbleY(relative))
                canvas.rotate(iconWobbleAngle(relative), cx, iconCy)
                val wobbleScale = iconWobbleScale(relative)
                canvas.scale(wobbleScale, wobbleScale, cx, iconCy)
                val fadeLayer = canvas.saveLayerAlpha(
                    cx - 20f * density, iconCy - 20f * density,
                    cx + 20f * density, iconCy + 20f * density, iconFade(relative)
                )
                drawStyledIcon(canvas, tool.icon, tool, cx, iconCy, 26 * density,
                    iconColor, backdrop, viewWidth, liquidGlassEnabled)
                canvas.restoreToCount(fadeLayer)
                canvas.restoreToCount(save)
            }
        }
        if (voiceEffectWidth > 1f && voiceRelative != Int.MIN_VALUE) {
            val left = voiceCenterX + 20f * density
            val right = left + voiceEffectWidth
            val top = cy - 15f * density
            val bottom = cy + 15f * density
            // 完全透明：直接绘制语音面板原有的 PhysicsWaveView / SpectrumView。
            val effectWidth = (right - left).toInt().coerceAtLeast(1)
            val effectHeight = (30f * density).toInt().coerceAtLeast(1)
            val effectView = if (compactVoiceStyle.isSpectrumGlow) compactSpectrumView else compactPhysicsView
            effectView.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(effectWidth, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(effectHeight, android.view.View.MeasureSpec.EXACTLY),
            )
            effectView.layout(0, 0, effectWidth, effectHeight)
            val saveEffect = canvas.save()
            canvas.translate(left, cy - effectHeight / 2f)
            canvas.clipRect(0f, 0f, effectWidth.toFloat(), effectHeight.toFloat())
            effectView.draw(canvas)
            canvas.restoreToCount(saveEffect)
            requestInvalidate()
        }
        // 工具栏可横向滚动，左右边缘用连续 alpha 遮罩收口，避免图标突然被硬裁切。
        edgeFadePaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        val fadeWidth = minOf(24f * density, (divider - logoSlot) / 3f).coerceAtLeast(1f)
        edgeFadePaint.shader = LinearGradient(
            logoSlot, 0f, logoSlot + fadeWidth, 0f,
            intArrayOf(Color.TRANSPARENT, Color.WHITE), null, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(logoSlot, 0f, logoSlot + fadeWidth, barHeight, edgeFadePaint)
        edgeFadePaint.shader = LinearGradient(
            divider - fadeWidth, 0f, divider, 0f,
            intArrayOf(Color.WHITE, Color.TRANSPARENT), null, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(divider - fadeWidth, 0f, divider, barHeight, edgeFadePaint)
        edgeFadePaint.shader = null
        edgeFadePaint.xfermode = null
        canvas.restoreToCount(contentLayer)
        canvas.restore()
        val hideColor = iconColors.getOrElse(tools.size) { fixedIconColor(null) }
        drawStyledIcon(canvas, Icon.HIDE, null, viewWidth - hideSlot / 2, cy, 24 * density,
            hideColor, backdrop, viewWidth, liquidGlassEnabled)
    }

    private companion object {
        const val MAX_VISIBLE_SLOTS = 5
        const val LOGO_CYCLE_MS = 3_600L
        const val COLOR_TRANSITION_MS = 460f

        private const val LIQUID_GLASS_ICON_AGSL = """
            uniform shader content;
            uniform shader backdrop;
            uniform float2 size;
            uniform float refractionHeight;
            uniform float refractionAmount;
            uniform float depthEffect;
            uniform float chromaticAberration;
            uniform float4 tint;

            float circleMap(float x) {
                return 1.0 - sqrt(max(1.0 - x * x, 0.0));
            }

            half4 main(float2 coord) {
                half4 mask = content.eval(coord);
                if (mask.a <= 0.001) return half4(0.0);

                float2 texel = float2(1.0, 1.0);
                float gx = content.eval(coord + float2(texel.x, 0.0)).a -
                    content.eval(coord - float2(texel.x, 0.0)).a;
                float gy = content.eval(coord + float2(0.0, texel.y)).a -
                    content.eval(coord - float2(0.0, texel.y)).a;
                float2 gradient = float2(gx, gy);
                float gradientLength = length(gradient);
                float2 halfSize = size * 0.5;
                float2 centeredCoord = coord - halfSize;

                // Backdrop 的 lens() 用圆角矩形 SDF；这里以图标 alpha-mask 的梯度估算 glyph SDF，
                // 保留同一 circleMap、法线折射和色散采样流程，折射边缘跟随真实图标轮廓。
                float sd = (0.5 - mask.a) / max(gradientLength, 0.0001);
                // 胶囊玻璃内部使用以图标中心为焦点的 1.08x 背景采样，产生局部放大透镜感。\n                float2 lensCoord = halfSize + centeredCoord * 0.925;\n                half4 original = backdrop.eval(lensCoord);
                if (-sd >= refractionHeight) {
                    half3 baseColor = mix(original.rgb, tint.rgb, 0.78);
                    return half4(baseColor * mask.a, mask.a);
                }
                sd = min(sd, 0.0);

                float d = circleMap(clamp(1.0 - -sd / refractionHeight, 0.0, 1.0)) * refractionAmount;
                float2 normal = normalize(-gradient + depthEffect * normalize(centeredCoord + float2(0.0001, 0.0001)));
                float2 refractedCoord = lensCoord + d * normal;
                float dispersionIntensity = chromaticAberration *
                    ((centeredCoord.x * centeredCoord.y) / max(halfSize.x * halfSize.y, 0.0001));
                float2 dispersedCoord = d * normal * dispersionIntensity;

                half4 color = half4(0.0);
                half4 red = backdrop.eval(refractedCoord + dispersedCoord);
                color.r += red.r / 3.5;
                color.a += red.a / 7.0;

                half4 orange = backdrop.eval(refractedCoord + dispersedCoord * (2.0 / 3.0));
                color.r += orange.r / 3.5;
                color.g += orange.g / 7.0;
                color.a += orange.a / 7.0;

                half4 yellow = backdrop.eval(refractedCoord + dispersedCoord * (1.0 / 3.0));
                color.r += yellow.r / 3.5;
                color.g += yellow.g / 3.5;
                color.a += yellow.a / 7.0;

                half4 green = backdrop.eval(refractedCoord);
                color.g += green.g / 3.5;
                color.a += green.a / 7.0;

                half4 cyan = backdrop.eval(refractedCoord - dispersedCoord * (1.0 / 3.0));
                color.g += cyan.g / 3.5;
                color.b += cyan.b / 3.0;
                color.a += cyan.a / 7.0;

                half4 blue = backdrop.eval(refractedCoord - dispersedCoord * (2.0 / 3.0));
                color.b += blue.b / 3.0;
                color.a += blue.a / 7.0;

                half4 purple = backdrop.eval(refractedCoord - dispersedCoord);
                color.r += purple.r / 7.0;
                color.b += purple.b / 3.0;
                color.a += purple.a / 7.0;

                float edge = clamp(gradientLength * 1.65, 0.0, 1.0);
                float facing = max(dot(normal, normalize(float2(-0.72, -0.68))), 0.0);
                float highlight = edge * (0.12 + facing * 0.36);
                color.rgb = mix(color.rgb, tint.rgb, 0.78);
                color.rgb += half3(highlight);
                float alpha = mask.a * 0.94;
                return half4(color.rgb * alpha, alpha);
            }
        """
    }
}
