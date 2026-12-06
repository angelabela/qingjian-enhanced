package app.qingjian.inputmethod.candidates

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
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
import android.util.Log
import android.graphics.RuntimeShader
import android.text.TextPaint
import android.text.TextUtils
import app.qingjian.inputmethod.R
import app.qingjian.inputmethod.panel.base.PanelIcons
import app.qingjian.inputmethod.panel.base.PanelIcons.Icon
import app.qingjian.inputmethod.panel.PanelKind
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.settings.ToolbarTool
import app.qingjian.inputmethod.theme.Palette
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** 双弹簧滑动选中胶囊：移动方向上的边缘更快，另一侧形成柔和拖尾。 */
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
        tint = (0x38 shl 24) or (themeColor and 0x00FFFFFF)
        // Keep the capsule translucent even on API 21–30, where realtime backdrop blur is unavailable.
        bodyAlpha = if (blur != null) 154 else 184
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
        glass.tint = if (color == 0) (0x38 shl 24) or (themeColor and 0x00FFFFFF)
            else (0x38 shl 24) or (color and 0x00FFFFFF)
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
            recordCanvas.drawColor(palette.surface)
        }
    }
    private val blur = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) BackdropBlur { it * density } else null
    private val pill = SlidingPill(invalidate, { it * density }, palette.brand, blur)
    private val capsuleColorPrefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
    private var lastCapsuleColor = Int.MIN_VALUE
    private var lastPillIndex = -1
    private val logo = context.getDrawable(R.drawable.ic_launcher_foreground)
    private val logoSlot = 62f * density
    private val hideSlot = 62f * density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint().apply { color = palette.faint }
    private val edgeFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val noticeText = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var adaptiveTargetColors: IntArray? = null
    private var adaptiveStartColors: IntArray? = null
    private var adaptiveTransitionStartedAt = 0L
    private var lastAdaptiveDiagnostic: String? = null
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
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

    fun setActivePanel(kind: PanelKind?) {
        if (activePanel == kind) return
        activePanel = kind
        autoScrolledSelection = -1
        autoScroll.cancel()
        if (kind == null) {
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
        PanelKind.CLIPBOARD -> tool == ToolbarTool.CLIPBOARD || tool == ToolbarTool.PHRASES
        PanelKind.PHRASES -> tool == ToolbarTool.PHRASES || tool == ToolbarTool.CLIPBOARD
        PanelKind.CONTEXT_TOOLS -> tool == ToolbarTool.TRANSLATE
        PanelKind.PIECES -> tool == ToolbarTool.CLIPBOARD
        PanelKind.DYNAMIC_BACKGROUND, PanelKind.KEY_EFFECTS, PanelKind.TOOLBAR, PanelKind.FUNCTIONS ->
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
            stiffness = 430f
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
        }
        addUpdateListener { _, value, _ ->
            offset = value.coerceIn(0f, autoScrollMax)
            requestInvalidate()
        }
    }

    // 极窄窗口/分屏尺寸下也保持正数槽宽，避免触摸命中计算出现负数或除零。
    private fun middleWidth(viewWidth: Int) = (viewWidth - logoSlot - hideSlot).coerceAtLeast(1f)

    private fun middleSlot(viewWidth: Int) = middleWidth(viewWidth) / tools.size.coerceIn(1, MAX_VISIBLE_SLOTS)

    fun maxOffset(viewWidth: Int) = (middleSlot(viewWidth) * tools.size - middleWidth(viewWidth)).coerceAtLeast(0f)

    fun scrollTo(value: Float, viewWidth: Int) {
        autoScroll.cancel()
        offset = value.coerceIn(0f, maxOffset(viewWidth))
    }

    /** 手指拖动/惯性阶段允许有限越界；回弹完成后仍由 scrollTo 收回正常范围。 */
    fun scrollToElastic(value: Float, viewWidth: Int, overscrollLimit: Float) {
        autoScroll.cancel()
        val limit = overscrollLimit.coerceAtLeast(1f)
        offset = value.coerceIn(-limit, maxOffset(viewWidth) + limit)
    }

    /** 选中项切换到视口外时平滑滚入；不会在用户手动滚动期间持续抢夺滚动位置。 */
    private fun revealSelection(index: Int, viewWidth: Int) {
        if (lastAutoScrollViewportWidth != viewWidth) {
            lastAutoScrollViewportWidth = viewWidth
            autoScrolledSelection = -1
            autoScroll.cancel()
            offset = offset.coerceIn(0f, maxOffset(viewWidth))
        }
        if (index < 0 || index >= tools.size || index == autoScrolledSelection) return
        autoScrolledSelection = index
        val slot = middleSlot(viewWidth)
        val left = logoSlot + slot * (index + 0.5f) - offset
        val visibleLeft = logoSlot + slot * 0.55f
        val visibleRight = viewWidth - hideSlot - slot * 0.55f
        val target = when {
            left < visibleLeft -> offset - (visibleLeft - left)
            left > visibleRight -> offset + (left - visibleRight)
            else -> offset
        }.coerceIn(0f, maxOffset(viewWidth))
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
        return FloatArray(tools.size + 1) { index ->
            if (index < tools.size) logoSlot + slot * (index + 0.5f) - offset
            else viewWidth - hideSlot / 2f
        }
    }

    /**
     * 根据主题主色/辅助色与局部背景计算图标色。
     * 选中项按玻璃胶囊合成后的近似底色计算，避免胶囊覆盖后对比度骤降。
     */
    private fun adaptiveIconColor(background: Int, selected: Boolean = false): Int {
        val effectiveBackground = if (selected) {
            // 胶囊实际由主题染色层、背景透射和白色高光叠加；此处采用保守近似，
            // 使图标颜色在浅/深主题以及旧系统无实时模糊时仍有足够对比度。
            val tinted = blendColor(background, palette.brand, 0.22f)
            blendColor(tinted, Color.WHITE, 0.10f)
        } else background
        val bgLuminance = relativeLuminance(effectiveBackground)
        val brandHsv = FloatArray(3).also { Color.colorToHSV(palette.brand, it) }
        val accentHsv = FloatArray(3).also { Color.colorToHSV(palette.accent, it) }
        val bgHsv = FloatArray(3).also { Color.colorToHSV(effectiveBackground, it) }
        val themeHue = if (bgHsv[1] < 0.12f) brandHsv[0] else {
            // 主色与辅助色的圆周中间色，保留主题色彩倾向而不机械复制背景色相。
            val delta = ((accentHsv[0] - brandHsv[0] + 540f) % 360f) - 180f
            (brandHsv[0] + delta * 0.35f + 360f) % 360f
        }
        val hues = floatArrayOf(
            brandHsv[0], accentHsv[0], themeHue,
            (themeHue + 28f) % 360f, (themeHue - 28f + 360f) % 360f,
            (themeHue + 180f) % 360f,
        )
        val saturations = floatArrayOf(
            maxOf(brandHsv[1], 0.62f).coerceAtMost(0.92f),
            maxOf(accentHsv[1], 0.62f).coerceAtMost(0.92f),
            0.78f, 0.88f, 0.70f,
        )
        val values = floatArrayOf(0.98f, 0.86f, 0.72f, 0.56f, 0.40f, 0.28f)
        var best = if (bgLuminance < 0.18f) Color.WHITE else Color.BLACK
        var bestScore = Float.NEGATIVE_INFINITY
        for ((hueIndex, hue) in hues.withIndex()) {
            for (sat in saturations) for (value in values) {
                val candidate = Color.HSVToColor(floatArrayOf(hue, sat, value))
                val contrast = contrastRatio(bgLuminance, relativeLuminance(candidate))
                if (contrast < 4.5f) continue
                val hueDistance = minOf(
                    abs(hue - brandHsv[0]),
                    360f - abs(hue - brandHsv[0]),
                ) / 180f
                val themeAffinity = if (hueIndex == 0 || hueIndex == 1) 1f else 0f
                val score = contrast * 0.72f + themeAffinity * 1.2f - hueDistance * 0.45f
                if (score > bestScore) {
                    bestScore = score
                    best = candidate
                }
            }
        }
        // 极端背景下若主题彩色候选无法达到 4.5:1，使用黑/白保证可读性。
        if (bestScore == Float.NEGATIVE_INFINITY) {
            val blackContrast = contrastRatio(bgLuminance, 0f)
            val whiteContrast = contrastRatio(bgLuminance, 1f)
            best = if (whiteContrast >= blackContrast) Color.WHITE else Color.BLACK
        }
        return best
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
        val selectedIndex = tools.indexOfFirst(::isToolActive)
        val next = IntArray(tools.size + 1) { index ->
            val background = backgroundColors?.getOrElse(index) { palette.surface } ?: palette.surface
            adaptiveIconColor(background, selected = index == selectedIndex)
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
        return tools[((x - logoSlot + offset) / middleSlot(viewWidth)).toInt().coerceIn(0, tools.size - 1)]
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
        val capsuleColor = capsuleColorPrefs.getInt("toolbar_capsule_custom_color", 0)
        if (capsuleColor != lastCapsuleColor) {
            lastCapsuleColor = capsuleColor
            pill.setTintColor(capsuleColor)
        }
        val cy = barHeight / 2
        val iconColors = animatedColors(SystemClock.uptimeMillis())
            ?: IntArray(tools.size + 1) { adaptiveIconColor(palette.surface) }
        // 左侧 APP 标识保留资源自身的原始颜色，不参与工具栏图标自适应染色。
        // 改为轻柔的呼吸悬浮：缩放与上下浮动错相循环，不再旋转图标，也不加辉光。
        // 某些紧凑键盘高度下，固定 30dp 图标再叠加呼吸浮动会越过工具栏上下边缘。
        // 根据实际绘制高度限制图标尺寸与浮动幅度，保证主图标始终完整留在左侧槽位内。
        val safeLogoSize = (barHeight - 6f * density).coerceAtLeast(16f * density)
        val logoSize = minOf(30f * density, safeLogoSize).toInt()
        val logoCentre = (logoSlot / 2).coerceAtLeast(logoSize / 2 + 2f * density)
        val phase = (SystemClock.uptimeMillis() % LOGO_CYCLE_MS).toFloat() / LOGO_CYCLE_MS
        val scale = 0.92f + 0.08f * (0.5f - 0.5f * cos(phase * 2f * Math.PI).toFloat())
        val maxFloatY = ((barHeight - logoSize * scale) / 2f - 1f * density).coerceAtLeast(0f)
        val floatY = sin(phase * 2f * Math.PI).toFloat() * minOf(1.4f * density, maxFloatY)
        canvas.save()
        canvas.translate(logoCentre, cy + floatY)
        canvas.scale(scale, scale)
        canvas.translate(-logoCentre, -cy)
        logo?.alpha = 255
        logo?.setBounds(
            (logoCentre - logoSize / 2).toInt(), (cy - logoSize / 2).toInt(),
            (logoCentre + logoSize / 2).toInt(), (cy + logoSize / 2).toInt(),
        )
        logo?.draw(canvas)
        canvas.restore()

        val liquidGlassEnabled = Settings.preferences(context).getBoolean(Settings.KEY_LIQUID_GLASS_ICONS, true)
        val backdrop = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) backdropProvider?.invoke() else null
        capsuleBackdrop = backdrop
        capsuleBackdropWidth = viewWidth
        val slot = middleSlot(viewWidth)
        val divider = viewWidth - hideSlot
        val selectedIndex = tools.indexOfFirst(::isToolActive)
        revealSelection(selectedIndex, viewWidth)
        if (selectedIndex >= 0) {
            val targetCx = logoSlot + slot * (selectedIndex + 0.5f)
            if (lastPillIndex < 0 && !pill.hasPreviousPosition) {
                // 首次进入面板也要有可见的弹簧位移；已有上次位置时则直接从旧图标滑来。
                pill.moveTo(targetCx + 18f * density, 56f * density, animate = false)
            }
            pill.moveTo(targetCx, 56f * density, animate = true)
            lastPillIndex = selectedIndex
        } else if (lastPillIndex >= 0) {
            pill.hide()
            lastPillIndex = -1
        }
        // 横滑时让图标产生错相上下波浪和轻微弹性缩放；幅度限制在安全绘制区域内。
        val scrollWavePhase = offset / slot.coerceAtLeast(1f) * 1.15f
        canvas.save()
        canvas.clipRect(logoSlot, 0f, divider, barHeight)
        val contentLayer = canvas.saveLayer(logoSlot, 0f, divider, barHeight, null)
        // 胶囊、图标共用内容坐标系，横向拖动时一起移动。
        canvas.translate(-offset, 0f)
        // 胶囊先采样并折射底层背景；选中图标随后画入玻璃体积，最后叠加反光/色散边缘。
        // 这样背景采样不会把图标擦掉，非「切换键盘」工具也能透过胶囊看见动画图标。
        if (selectedIndex >= 0) {
            val wave = sin(selectedIndex * 0.92f - scrollWavePhase)
            val save = canvas.save()
            canvas.translate(0f, wave * 3.8f * density)
            pill.drawBase(canvas, cy, viewWidth, barHeight.toInt().coerceAtLeast(1), bgRecorder)
            val tool = tools[selectedIndex]
            val cx = pill.centerX
            val iconColor = iconColors.getOrElse(selectedIndex) { adaptiveIconColor(palette.surface) }
            canvas.save()
            canvas.scale(1f + kotlin.math.abs(wave) * 0.055f, 1f + kotlin.math.abs(wave) * 0.055f, cx, cy)
            // 选中图标也进入玻璃折射层；横滑时与胶囊同步产生轻微弹性。
            if (liquidGlassEnabled) {
                drawLiquidGlassIcon(canvas, tool.icon, cx, cy, 27 * density, backdrop, viewWidth, iconColor)
            } else {
                selectedIconPaint.color = withAlpha(iconColor, 248)
                selectedIconPaint.strokeWidth = 1.9f * density
                PanelIcons.draw(canvas, tool.icon, cx, cy, 27 * density, selectedIconPaint)
            }
            canvas.restore()
            pill.drawOptics(canvas, cy)
            canvas.restoreToCount(save)
            requestInvalidate()
        } else {
            pill.draw(canvas, cy, viewWidth, barHeight.toInt().coerceAtLeast(1), bgRecorder)
        }
        // 未选中图标按槽位错相上下起伏，横滑时形成连续波浪而不是整排僵硬平移。
        tools.forEachIndexed { i, tool ->
            if (i == selectedIndex) return@forEachIndexed
            val cx = logoSlot + slot * (i + 0.5f)
            val iconColor = iconColors.getOrElse(i) { adaptiveIconColor(palette.surface) }
            val wave = sin(i * 0.92f - scrollWavePhase)
            val save = canvas.save()
            canvas.translate(0f, wave * 4.2f * density)
            val elasticScale = 1f + kotlin.math.abs(wave) * 0.075f
            canvas.scale(elasticScale, elasticScale, cx, cy)
            if (liquidGlassEnabled) {
                drawLiquidGlassIcon(canvas, tool.icon, cx, cy, 26 * density, backdrop, viewWidth, iconColor)
            } else {
                stroke.shader = null
                stroke.color = iconColor
                PanelIcons.draw(canvas, tool.icon, cx, cy, 26 * density, stroke)
            }
            canvas.restoreToCount(save)
        }
        // 工具栏可横向滚动，左右边缘用连续 alpha 遮罩收口，避免图标突然被硬裁切。
        canvas.translate(offset, 0f)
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
        val hideColor = iconColors.getOrElse(tools.size) { adaptiveIconColor(palette.surface) }
        if (liquidGlassEnabled) drawLiquidGlassIcon(canvas, Icon.HIDE, viewWidth - hideSlot / 2, cy, 24 * density, backdrop, viewWidth, hideColor)
        else {
            stroke.shader = null
            stroke.color = hideColor
            PanelIcons.draw(canvas, Icon.HIDE, viewWidth - hideSlot / 2, cy, 24 * density, stroke)
        }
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
                    half3 baseColor = mix(original.rgb, tint.rgb, 0.16);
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
                color.rgb = mix(color.rgb, tint.rgb, 0.16);
                color.rgb += half3(highlight);
                float alpha = mask.a * 0.94;
                return half4(color.rgb * alpha, alpha);
            }
        """
    }
}
