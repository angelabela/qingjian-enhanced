package app.qingjian.inputmethod.keyboard.paint

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.os.SystemClock
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.Shader
import android.graphics.SweepGradient
import app.qingjian.inputmethod.keyboard.ShiftState
import app.qingjian.inputmethod.keyboard.ChristmasKeyDecorator
import app.qingjian.inputmethod.keyboard.ChristmasPalette
import app.qingjian.inputmethod.keyboard.KeyKind
import app.qingjian.inputmethod.keyboard.SideColumn
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.keyboard.layout.KeySlot
import app.qingjian.inputmethod.keyboard.layout.KeyboardMetrics
import app.qingjian.inputmethod.theme.Palette
import app.qingjian.inputmethod.settings.Settings
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** 画键与按键气泡。 */
class KeyPainter(
    private val palette: Palette,
    private val metrics: KeyboardMetrics,
    /** 键面字号档的倍数（键盘设置「键面字号」），键上的主字与气泡一起缩放。 */
    private var textScale: Float,
    private var keySkin: Settings.KeySkin = Settings.KeySkin.ORIGINAL,
    private var fontWeight: Settings.FontWeight = Settings.FontWeight.NORMAL,
    private var fontFamily: Settings.FontFamily = Settings.FontFamily.DEFAULT,
    private var fontFilePath: String? = null,
    private var keyBackgroundAlpha: Float = 1f,
    private var keyBackgroundFrosted: Boolean = false,
    private var textEffectPreset: Settings.TextEffectPreset = Settings.TextEffectPreset.STANDARD,
    private var customBorderColor: Int = 0,
    private var customBackgroundColor: Int = 0,
    private var customTextColor: Int = 0,
    private val scaledDensity: Float = metrics.density,
) {
    private val density = metrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    // Floating shadows must never mutate the key fill paint: rainbow/image shaders are stateful.
    private val floatingShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val floatingShadowBounds = RectF()
    // Dedicated paint keeps the halo independent from key fill alpha and shaders.
    private val edgeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val depthPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val depthHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val waveEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ripplePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val styleOneMatrix = Matrix()
    private val styleOneGlowBounds = RectF()
    private val cartoonShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
    private val cartoonSidePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cartoonFacePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cartoonOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.5f * density
        color = 0xFF5A3420.toInt()
    }
    private val cartoonShinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.4f * density
        color = 0xAAFFFFFF.toInt()
    }
    private val cartoonFaceBounds = RectF()
    private val cartoonSideBounds = RectF()
    private var cartoonPressAmount = 0f
    private val waveBasePath = Path()
    private val waveEdgePath = Path()
    private val wavePathMeasure = PathMeasure()
    private val wavePosition = FloatArray(2)
    private val waveTangent = FloatArray(2)
    private var keyImageShader: BitmapShader? = null
    private val keyImageMatrix = Matrix()
    private var keyImageBitmap: Bitmap? = null
    private var keyImageFocusX = 0.5f
    private var keyImageFocusY = 0.5f
    private var fontTypeface = resolveFontTypeface()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = fontTypeface
        // 对中粗、粗体再叠加轻微合成加粗，低端字体没有可变字重时也能明显区分。
        isFakeBoldText = fontWeight.weight >= 600
    }
    private val bubble = RectF()
    private val glyphBounds = android.graphics.Rect()
    private var marqueeEnabled = false
    private var edgeGlowEnabled = false
    private var threeDimensionalEnabled = false
    private var floatingKeysEnabled = false
    private var keyHighlightEnabled = false
    private var borderlessKeys = false
    private var keyVisualStyle = 0
    private var styleOnePreset = 0
    private var jellyPoints: FloatArray? = null
    private val jellyPath = Path()
    private val gestureClipPath = Path()
    private val jellyMatrix = android.graphics.Matrix()
    private val jellyGradient = LinearGradient(0f, 0f, 0f, 1f,
        0xFFFF8FB1.toInt(), 0xFFE0568A.toInt(), Shader.TileMode.CLAMP)
    private val jellyGradientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = jellyGradient }
    private val jellyEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x55FFFFFF
    }
    private val jellyShinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val gestureHint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var christmasEnabled = false
    private val christmasDecorator = ChristmasKeyDecorator(density)
    private val glassKeyPainter = GlassKeyPainter(density)

    fun setChristmasEnabled(enabled: Boolean) {
        if (christmasEnabled == enabled) return
        christmasEnabled = enabled
    }

    private fun drawChristmasPlate(canvas: Canvas, bounds: RectF, color: Int) {
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.clearShadowLayer()
        fill.color = scaleAlpha(ChristmasPalette.KEY_SIDE, keyBackgroundAlpha)
        val side = RectF(bounds.left, bounds.top + 1.8f * density, bounds.right, bounds.bottom + 1.8f * density)
        canvas.drawRoundRect(side, metrics.radius, metrics.radius, fill)
        fill.color = scaleAlpha(color, keyBackgroundAlpha)
        canvas.drawRoundRect(bounds, metrics.radius, metrics.radius, fill)
        if (!borderlessKeys) {
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 0.9f * density
            fill.color = scaleAlpha(ChristmasPalette.KEY_LINE, keyBackgroundAlpha)
            val inset = fill.strokeWidth / 2f
            canvas.drawRoundRect(
                RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset),
                (metrics.radius - inset).coerceAtLeast(1f), (metrics.radius - inset).coerceAtLeast(1f), fill,
            )
            fill.style = Paint.Style.FILL
        }
    }

    private fun christmasKind(key: Key): KeyKind = when (key) {
        is Key.Letter -> KeyKind.LETTER
        Key.Shift -> KeyKind.SHIFT
        Key.Backspace -> KeyKind.DELETE
        is Key.Enter -> KeyKind.ENTER
        is Key.Space -> KeyKind.SPACE
        else -> KeyKind.OTHER
    }

    private fun resolveFontTypeface(): Typeface {
        val base = fontFilePath?.takeIf { it.isNotBlank() }?.let { path ->
            runCatching { Typeface.createFromFile(path) }.getOrNull()
        } ?: Typeface.create(fontFamily.family, Typeface.NORMAL)
        return if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(base, fontWeight.weight, false)
        else Typeface.create(base, if (fontWeight.weight >= 600) Typeface.BOLD else Typeface.NORMAL)
    }

    /** 更新键盘文字样式；只重配当前 Painter，不重建 KeyboardView。 */
    fun updateTextStyle(settings: Settings) {
        textScale = settings.keyFontSize / 20f
        fontWeight = settings.keyboardFontWeight
        fontFamily = settings.keyboardFontFamily
        fontFilePath = settings.keyboardFontFilePath
        fontTypeface = resolveFontTypeface()
        textEffectPreset = settings.keyboardTextPreset
        keySkin = settings.keySkin
        customTextColor = settings.keyboardTextColor
        ink.typeface = fontTypeface
        ink.isFakeBoldText = fontWeight.weight >= 600
    }

    /** 与键帽主文字完全相同的颜色解析规则，供工具栏图标直接复用。 */
    fun toolbarTextColor(): Int = customTextColor.takeIf { it != 0 }
        ?: if (keySkin == Settings.KeySkin.ORIGINAL) palette.text else keySkin.foreground

    fun setKeySurface(alpha: Float, frosted: Boolean) {
        keyBackgroundAlpha = alpha.coerceIn(0f, 1f)
        keyBackgroundFrosted = frosted
    }

    fun setMarqueeEnabled(enabled: Boolean) { marqueeEnabled = false }

    fun setKeyVisualStyle(style: Int) { keyVisualStyle = style.coerceIn(0, 12) }
    fun setStyleOnePreset(preset: Int) { styleOnePreset = preset.coerceIn(0, 4) }
    fun setJellyPoints(points: FloatArray?) { jellyPoints = points }
    fun setBorderlessKeys(enabled: Boolean) { borderlessKeys = enabled }

    fun setCustomKeyColors(borderColor: Int, backgroundColor: Int) {
        customBorderColor = borderColor
        customBackgroundColor = backgroundColor
    }

    fun setKeyBackgroundImage(bitmap: Bitmap?, focusX: Float = 0.5f, focusY: Float = 0.5f) {
        if (keyImageBitmap === bitmap && keyImageFocusX == focusX && keyImageFocusY == focusY) return
        keyImageBitmap = bitmap
        keyImageFocusX = focusX.coerceIn(0f, 1f)
        keyImageFocusY = focusY.coerceIn(0f, 1f)
        keyImageShader = bitmap?.takeIf { !it.isRecycled }?.let {
            BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
    }

    private fun drawKeyBackgroundImage(canvas: Canvas, bounds: RectF) {
        val bitmap = keyImageBitmap ?: return
        if (bitmap.isRecycled || canvas.width <= 0 || canvas.height <= 0) return
        val scale = maxOf(canvas.width.toFloat() / bitmap.width, canvas.height.toFloat() / bitmap.height)
        val scaledWidth = bitmap.width * scale
        val scaledHeight = bitmap.height * scale
        val minDx = canvas.width - scaledWidth
        val minDy = canvas.height - scaledHeight
        val dx = (canvas.width * 0.5f - keyImageFocusX * scaledWidth).coerceIn(minDx, 0f)
        val dy = (canvas.height * 0.5f - keyImageFocusY * scaledHeight).coerceIn(minDy, 0f)
        keyImageMatrix.setScale(scale, scale)
        keyImageMatrix.postTranslate(dx, dy)
        val shader = keyImageShader ?: return
        shader.setLocalMatrix(keyImageMatrix)
        fill.shader = shader
        fill.alpha = (255f * keyBackgroundAlpha.coerceIn(0f, 1f)).toInt()
        canvas.save()
        val clip = Path().apply {
            addRoundRect(bounds, metrics.radius, metrics.radius, Path.Direction.CW)
        }
        canvas.clipPath(clip)
        canvas.drawRect(bounds, fill)
        canvas.restore()
        fill.alpha = 255
        fill.shader = null
        if (keyBackgroundFrosted) {
            fill.color = scaleAlpha(0x48FFFFFF, keyBackgroundAlpha)
            canvas.drawRoundRect(bounds, metrics.radius, metrics.radius, fill)
        }
    }

    fun setKeyStyleEffects(edgeGlow: Boolean, threeDimensional: Boolean, floating: Boolean = false, keyHighlight: Boolean = false) {
        edgeGlowEnabled = false
        threeDimensionalEnabled = false
        floatingKeysEnabled = floating
        keyHighlightEnabled = keyHighlight
    }

    var shift = ShiftState.OFF
    var chinese = true

    /** 中英键上的字（当前语言）与角上的小字（按一下切到的那种）。 */
    var languageLabel = "中"
    var languageHint = ""

    /** 回车键上的字（发送、搜索…）；null 画回车图标。 */
    var enterLabel: String? = null

    private fun drawKeyHighlight(canvas: Canvas, bounds: RectF) {
        fill.shader = LinearGradient(bounds.left, bounds.top, bounds.left, bounds.top + bounds.height() * 0.58f,
            intArrayOf(0x55FFFFFF, 0x18FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        fill.style = Paint.Style.FILL
        canvas.drawRoundRect(RectF(bounds.left + density, bounds.top + density, bounds.right - density,
            bounds.top + bounds.height() * 0.58f), metrics.radius, metrics.radius, fill)
        fill.shader = null
    }

    private fun drawFloatingKeyShadow(canvas: Canvas, bounds: RectF) {
        floatingShadowPaint.reset()
        floatingShadowPaint.isAntiAlias = true
        floatingShadowPaint.style = Paint.Style.FILL
        floatingShadowPaint.color = 0x66000000
        floatingShadowPaint.setShadowLayer(4.5f * density, 0f, 2.5f * density, 0x66000000)
        floatingShadowBounds.set(
            bounds.left,
            bounds.top + 2.5f * density,
            bounds.right,
            bounds.bottom + 2.5f * density,
        )
        canvas.drawRoundRect(
            floatingShadowBounds,
            metrics.radius + density,
            metrics.radius + density,
            floatingShadowPaint,
        )
        floatingShadowPaint.clearShadowLayer()
    }

    fun drawKey(
        canvas: Canvas, slot: KeySlot, down: Boolean,
        pressGlowAlpha: Int = 0, pressGlowColor: Int = palette.brand,
        neonTextColor: Int = 0,
        neonTextBoost: Float = 0f,
        cartoonPress: Float = if (down) 1f else 0f,
        styleOneTimeSec: Float = 0f,
        styleOnePress: Float = 0f,
        blockThemePress: Float = if (down) 1f else 0f,
    ) {
        val key = slot.key
        val bounds = slot.bounds
        val brand = key is Key.Enter
        cartoonPressAmount = cartoonPress.coerceIn(0f, 1.15f)
        val baseFill = if (christmasEnabled) {
            when (key) {
                Key.Shift, Key.Backspace -> ChristmasPalette.GREEN
                is Key.Enter -> ChristmasPalette.RED
                else -> if (down) ChristmasPalette.KEY_FACE_PRESSED else ChristmasPalette.KEY_FACE
            }
        } else keyFillColor(key, down, brand)
        if (floatingKeysEnabled) drawFloatingKeyShadow(canvas, bounds)
        if (christmasEnabled) drawChristmasPlate(canvas, bounds, baseFill)
        else if (keyVisualStyle == 11) {
            drawBlockThemePlate(canvas, bounds,
                if (customBackgroundColor != 0) customBackgroundColor else baseFill,
                blockThemePress.coerceIn(-0.25f, 1f))
        } else if (keyVisualStyle == 12) {
            glassKeyPainter.draw(
                canvas, bounds,
                if (customBackgroundColor != 0) customBackgroundColor else baseFill,
                if (down) 1f else 0f,
                keyBackgroundAlpha,
            )
        } else {
            drawPlate(canvas, bounds, if (customBackgroundColor != 0) customBackgroundColor else baseFill,
                key.hashCode(), down, styleOneTimeSec, styleOnePress.coerceIn(0f, 1f), blockThemePress.coerceIn(-0.25f, 1f))
        }
        if (!christmasEnabled && keyVisualStyle != 6 && keyVisualStyle != 12) drawKeyBackgroundImage(canvas, bounds)
        if (keyHighlightEnabled && keyVisualStyle != 12) drawKeyHighlight(canvas, bounds)
        if (neonTextColor != 0) {
            fill.shader = null
            fill.style = Paint.Style.FILL
            fill.color = 0x700B0B14
            canvas.drawRoundRect(bounds, metrics.radius, metrics.radius, fill)
        }
        // 五彩键帽的渐变本身就是完整底色；回车键再叠加品牌色径向按压光会把渐变压暗，
        // 造成只有回车键在按下时突然变深。五彩回车保留波浪轮廓反馈，但不叠加这层染色。
        if (pressGlowAlpha > 0 && keyVisualStyle != 12 && !(brand && keyVisualStyle == 2)) {
            drawInternalPressGlow(canvas, bounds, pressGlowAlpha, pressGlowColor)
        }
        if (christmasEnabled) christmasDecorator.decorate(canvas, bounds, metrics.radius, christmasKind(key))
        if (!christmasEnabled && keyVisualStyle != 12 && customBorderColor != 0 && !borderlessKeys) {
            fill.shader = null
            fill.style = Paint.Style.STROKE
            fill.strokeWidth = 1.25f * density
            fill.color = customBorderColor
            val inset = fill.strokeWidth / 2f
            canvas.drawRoundRect(
                RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset),
                (metrics.radius - inset).coerceAtLeast(1f), (metrics.radius - inset).coerceAtLeast(1f), fill,
            )
            fill.style = Paint.Style.FILL
        }
        // 五彩键帽已经通过 HSV 渐变表达按压状态；再叠加黑色品牌按压遮罩会让回车键
        // 单独变成深色。其他皮肤仍保留原有品牌键按压反馈。
        if (!christmasEnabled && brand && down && keyVisualStyle != 2 && keyVisualStyle != 7 && keyVisualStyle != 12) {
            fill.shader = null
            fill.style = Paint.Style.FILL
            fill.color = PRESSED_BRAND_SHADE
            canvas.drawRoundRect(bounds, metrics.radius, metrics.radius, fill)
        }

        // 锁定大写：在亮着的底色上再加右上角一个品牌色小点，和「只大写一次」分开
        if (shift == ShiftState.LOCKED && (key == Key.Shift || (key as? Key.Letter)?.flickShift == true)) {
            fill.color = if (keySkin == Settings.KeySkin.ORIGINAL) palette.brand else keySkin.pressed
            canvas.drawCircle(bounds.right - LOCK_DOT_INSET_DP * density, bounds.top + LOCK_DOT_INSET_DP * density, LOCK_DOT_DP * density, fill)
        }

        // 角标先画会把 ink 换成浅色，正文的颜色另存一份
        val baseLabelColor = if (christmasEnabled) ChristmasPalette.LABEL else if (keyVisualStyle == 7) styleOnePrimaryColor() else if (keyVisualStyle == 6) {
            0xFF5A3420.toInt()
        } else {
            // 回车主文字与字母键统一走普通键文字色；回车键帽仍保留 brand 底色。
            customTextColor.takeIf { it != 0 } ?: if (keySkin == Settings.KeySkin.ORIGINAL) palette.text else keySkin.foreground
        }
        val labelColor = if (neonTextColor != 0) blendNeonText(baseLabelColor, neonTextColor, (neonTextBoost - 0.45f).coerceIn(0f, 1f)) else baseLabelColor
        val previousTypeface = ink.typeface
        if (keyVisualStyle == 7) ink.typeface = styleOneTypeface()
        ink.color = labelColor
        val label = label(key)
        val blockDepth = bounds.height() * 0.17f
        val blockDy = blockThemePress.coerceIn(-0.25f, 1f) * blockDepth * 0.75f
        canvas.save()
        if (keyVisualStyle == 11) canvas.translate(0f, blockDy - blockDepth / 2f)
        when {
            key is Key.Space -> Unit
            label.isEmpty() ->
                KeyIcons.draw(canvas, key, bounds.centerX(), bounds.centerY(), 24 * density, ink, shift)
            // 兼作大写的 `;`：上方小 Shift 图标（上滑出它），中间 `;`，下方韵母
            key is Key.Letter && key.flickShift -> {
                ink.color = secondaryColor
                KeyIcons.draw(canvas, Key.Shift, bounds.centerX(), bounds.top + bounds.height() * 0.22f, 13 * density, ink, shift)
                text(canvas, label, 19f, labelColor, bounds.centerX(), bounds.top + bounds.height() * 0.5f)
                fitted(canvas, key.finals, 9f, secondaryColor, bounds.centerX(), bounds.top + bounds.height() * 0.8f, bounds.width() * 0.92f)
            }

            // 双拼：上方翘舌声母（没有就印角标），中间字母，下方韵母
            key is Key.Letter && (key.initial.isNotEmpty() || key.finals.isNotEmpty()) -> {
                val top = key.initial.ifEmpty { key.hint }
                val topColor = if (keySkin == Settings.KeySkin.ORIGINAL && key.initial.isNotEmpty()) palette.brand else secondaryColor
                text(canvas, top, 10f, topColor, bounds.centerX(), bounds.top + bounds.height() * 0.2f)
                text(canvas, label, 19f, labelColor, bounds.centerX(), bounds.top + bounds.height() * 0.5f)
                fitted(canvas, key.finals, 9f, secondaryColor, bounds.centerX(), bounds.top + bounds.height() * 0.8f, bounds.width() * 0.92f)
            }

            key is Key.Letter && key.hint.isNotEmpty() -> {
                text(canvas, key.hint, 11f, secondaryColor, bounds.centerX(), bounds.top + bounds.height() * 0.24f)
                text(canvas, label, 21f, labelColor, bounds.centerX(), bounds.top + bounds.height() * 0.54f)
            }

            // 逗号键同时承载上滑句号：逗号与字母主字对齐，句号提示由 drawGestureHints 放在上方。
            key is Key.Text && key.choices.isNotEmpty() -> {
                text(canvas, label, 21f, labelColor, bounds.centerX(), bounds.centerY())
            }

            // 中英键：角上写按一下会切到哪种语言，长按换
            key == Key.Language && languageHint.isNotEmpty() -> {
                text(canvas, languageHint, 10f, secondaryColor, bounds.right - bounds.width() * 0.22f, bounds.top + bounds.height() * 0.24f)
                text(canvas, label, 17f, labelColor, bounds.centerX(), bounds.centerY())
            }

            key is Key.Digit -> {
                text(canvas, key.digit.toString(), 11f, secondaryColor, bounds.centerX(), bounds.top + bounds.height() * 0.24f)
                text(canvas, label, 18f, labelColor, bounds.centerX(), bounds.top + bounds.height() * belowHint)
            }

            else -> {
                val size = when (key) {
                    is Key.Letter -> 22f
                    is Key.Zhuyin -> 20f
                    is Key.Text -> 20f
                    is Key.Space -> 13f
                    else -> 15f
                }
                text(canvas, label, size, if (key is Key.Space) secondaryColor else labelColor, bounds.centerX(), (bounds.centerY() - if (key is Key.Space) 4f * density else 0f))
            }
        }
        canvas.restore()
        ink.typeface = previousTypeface
    }

    private fun blendNeonText(base: Int, neon: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        val hueMix = 0.35f + t * 0.35f
        val r = Color.red(base) + (Color.red(neon) - Color.red(base)) * hueMix
        val g = Color.green(base) + (Color.green(neon) - Color.green(base)) * hueMix
        val b = Color.blue(base) + (Color.blue(neon) - Color.blue(base)) * hueMix
        val white = t * 0.55f
        return Color.rgb(
            (r + (255f - r) * white).toInt(),
            (g + (255f - g) * white).toInt(),
            (b + (255f - b) * white).toInt(),
        )
    }

    /** 手势提示直接显示在键帽内：上滑靠上、下滑靠下；优先完整文字，确实放不下才换语义图标。 */
    /** 立体键帽底部加深阴影，模拟独立悬浮的键帽厚度。 */
    private fun drawKeyDepth(canvas: Canvas, bounds: RectF) {
        // 立体厚度使用独立画笔，避免污染五彩键帽的渐变填充状态。
        depthPaint.reset()
        depthPaint.isAntiAlias = true
        depthPaint.style = Paint.Style.FILL
        val offset = 2.8f * density
        val depth = RectF(bounds.left, bounds.top + offset, bounds.right, bounds.bottom + offset)
        depthPaint.color = Color.BLACK
        depthPaint.setShadowLayer(2.6f * density, 0f, 1.2f * density, withAlpha(Color.BLACK, 0x72))
        canvas.drawRoundRect(depth, metrics.radius + 1.2f * density, metrics.radius + 1.2f * density, depthPaint)
        depthPaint.clearShadowLayer()
        depthPaint.shader = LinearGradient(
            depth.left, depth.top, depth.left, depth.bottom,
            intArrayOf(0xFF626873.toInt(), 0xFF3A404A.toInt(), 0xFF20242B.toInt()),
            floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(depth, metrics.radius + 1.2f * density, metrics.radius + 1.2f * density, depthPaint)
        depthPaint.shader = null
        depthPaint.color = withAlpha(Color.BLACK, 0x68)
        canvas.drawLine(depth.left + metrics.radius, depth.bottom - 0.8f * density,
            depth.right - metrics.radius, depth.bottom - 0.8f * density, depthPaint)
    }

    /** 更明显的顶面倒角：上沿亮边、侧边反光、下沿深色压边形成独立键帽的立体层次。 */
    private fun drawKey3dHighlight(canvas: Canvas, bounds: RectF) {
        // 五彩键帽本身已是高饱和渐变；立体层只强调轮廓，不再用大面积白边冲淡颜色。
        val rainbow = keyVisualStyle == 2
        depthHighlightPaint.reset()
        depthHighlightPaint.isAntiAlias = true
        depthHighlightPaint.style = Paint.Style.STROKE
        val inset = 1.15f * density
        val inner = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        depthHighlightPaint.strokeWidth = 0.8f * density
        depthHighlightPaint.color = withAlpha(Color.WHITE, if (rainbow) 0x38 else 0x68)
        canvas.drawRoundRect(inner, (metrics.radius - inset).coerceAtLeast(1f), (metrics.radius - inset).coerceAtLeast(1f), depthHighlightPaint)
        depthHighlightPaint.strokeWidth = 0.7f * density
        depthHighlightPaint.color = withAlpha(Color.WHITE, if (rainbow) 0x18 else 0x38)
        canvas.drawLine(bounds.left + metrics.radius, bounds.top + 1.4f * density,
            bounds.right - metrics.radius, bounds.top + 1.4f * density, depthHighlightPaint)
        depthHighlightPaint.color = withAlpha(Color.BLACK, if (rainbow) 0x38 else 0x58)
        depthHighlightPaint.strokeWidth = 0.9f * density
        canvas.drawLine(bounds.left + metrics.radius * 0.7f, bounds.bottom - 1.2f * density,
            bounds.right - metrics.radius * 0.7f, bounds.bottom - 1.2f * density, depthHighlightPaint)
    }

    /** Draw the halo with its own paint so it can never change the alpha/shader of rainbow keycaps. */
    private fun drawKeyEdgeGlow(canvas: Canvas, bounds: RectF, keyColor: Int, styleSeed: Int) {
        // 光晕颜色与当前可见边框同步：自定义 RGB 边框优先；五彩风格按每个键的色相变化。
        val color = when {
            customBorderColor != 0 -> customBorderColor
            keyVisualStyle == 2 -> Color.HSVToColor(floatArrayOf(Math.floorMod(styleSeed, 360).toFloat(), 0.72f, 1f))
            else -> keyColor
        }
        val inset = 0.9f * density
        val outline = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        val radius = (metrics.radius - inset).coerceAtLeast(1f)
        edgeGlowPaint.reset()
        edgeGlowPaint.isAntiAlias = true
        edgeGlowPaint.style = Paint.Style.STROKE
        edgeGlowPaint.strokeJoin = Paint.Join.ROUND
        edgeGlowPaint.strokeWidth = 1.15f * density
        edgeGlowPaint.color = withAlpha(color, 0xD0)
        // 三层同色柔光，边框颜色变化时光晕同步变化，不覆盖键帽填充。
        edgeGlowPaint.setShadowLayer(8f * density, 0f, 0f, withAlpha(color, 0xA8))
        canvas.drawRoundRect(outline, radius, radius, edgeGlowPaint)
        edgeGlowPaint.clearShadowLayer()
        edgeGlowPaint.strokeWidth = 0.7f * density
        edgeGlowPaint.color = withAlpha(color, 0x88)
        edgeGlowPaint.setShadowLayer(3.5f * density, 0f, 0f, withAlpha(color, 0x78))
        canvas.drawRoundRect(outline, radius, radius, edgeGlowPaint)
        edgeGlowPaint.clearShadowLayer()
    }

    /**
     * 先按实时波形裁剪键帽，再绘制键面与裁剪后的水波纹，使波形成为真实轮廓而非额外装饰线。
     */
    fun drawKeyWithWave(
        canvas: Canvas,
        slot: KeySlot,
        down: Boolean,
        pressGlowAlpha: Int,
        pressGlowColor: Int,
        x: Float,
        y: Float,
        phase: Float,
        amplitudeFactor: Float,
        rippleElapsedMs: Long,
    ) {
        val path = buildKeyWavePath(slot.bounds, x, y, phase, amplitudeFactor)
        val save = canvas.save()
        canvas.clipPath(path)
        drawKey(canvas, slot, down, pressGlowAlpha, pressGlowColor)
        canvas.restoreToCount(save)
        drawKeyWave(canvas, path, slot.bounds, x, y, rippleElapsedMs, amplitudeFactor)
    }

    private fun buildKeyWavePath(bounds: RectF, x: Float, y: Float, phase: Float, amplitudeFactor: Float): Path {
        // 按键比独立按钮小，振幅按键帽尺寸自适应，避免波形侵入相邻按键。
        val maxAmp = minOf(8f * density, bounds.height() * 0.14f, bounds.width() * 0.10f)
        waveBasePath.reset()
        waveBasePath.addRoundRect(bounds, metrics.radius, metrics.radius, Path.Direction.CW)
        wavePathMeasure.setPath(waveBasePath, true)
        val length = wavePathMeasure.length
        waveEdgePath.reset()
        if (length <= 0f) return waveEdgePath

        val amplitude = maxAmp * amplitudeFactor.coerceIn(0f, 1f)
        var distanceAlong = 0f
        val step = 2f * density
        while (distanceAlong <= length) {
            wavePathMeasure.getPosTan(distanceAlong, wavePosition, waveTangent)
            val distanceFromTouch = hypot(wavePosition[0] - x, wavePosition[1] - y)
            // 波从触点向轮廓传播；指数包络限制影响范围，phase 连续循环不重置。
            val envelope = exp(-distanceFromTouch / (200f * density))
            val offset = amplitude * envelope *
                sin(distanceFromTouch / (14f * density) - phase)
            val px = wavePosition[0] + waveTangent[1] * offset
            val py = wavePosition[1] - waveTangent[0] * offset
            if (distanceAlong == 0f) waveEdgePath.moveTo(px, py) else waveEdgePath.lineTo(px, py)
            distanceAlong += step
        }
        waveEdgePath.close()
        return waveEdgePath
    }

    private fun drawKeyWave(
        canvas: Canvas,
        path: Path,
        bounds: RectF,
        x: Float,
        y: Float,
        elapsedMs: Long,
        amplitudeFactor: Float,
    ) {
        val rippleProgress = (elapsedMs / 550f).coerceIn(0f, 1f)
        val clipSave = canvas.save()
        canvas.clipPath(path)
        if (rippleProgress < 1f) {
            val radiusPx = maxOf(bounds.width(), bounds.height()) * rippleProgress
            ripplePaint.style = Paint.Style.FILL
            ripplePaint.shader = null
            ripplePaint.color = withAlpha(Color.WHITE, ((1f - rippleProgress) * 58f).toInt())
            canvas.drawCircle(x, y, radiusPx, ripplePaint)
            ripplePaint.style = Paint.Style.STROKE
            ripplePaint.strokeWidth = 1.6f * density
            ripplePaint.color = withAlpha(customBorderColor.takeIf { it != 0 } ?: palette.brand,
                ((1f - rippleProgress) * 165f).toInt())
            canvas.drawCircle(x, y, radiusPx, ripplePaint)
        }
        canvas.restoreToCount(clipSave)

        waveEdgePaint.style = Paint.Style.STROKE
        waveEdgePaint.strokeJoin = Paint.Join.ROUND
        waveEdgePaint.strokeCap = Paint.Cap.ROUND
        waveEdgePaint.strokeWidth = 1.8f * density
        val edgeColor = customBorderColor.takeIf { it != 0 } ?: palette.brand
        val edgeStrength = amplitudeFactor.coerceIn(0f, 1f)
        waveEdgePaint.color = withAlpha(edgeColor, (edgeStrength * 210f).toInt())
        waveEdgePaint.setShadowLayer(3.5f * density * edgeStrength, 0f, 0f,
            withAlpha(edgeColor, (edgeStrength * 150f).toInt()))
        canvas.drawPath(path, waveEdgePaint)
        waveEdgePaint.clearShadowLayer()
        waveEdgePaint.style = Paint.Style.FILL
    }
    /** A-Z 字母按顺序追逐发光，带渐隐光尾；功能键不参与。 */
    private fun drawLetterMarquee(canvas: Canvas, bounds: RectF, letter: Char) {
        // 按真实 QWERTY 键位依次追逐：先 QWERTY 顶排，再 ASDF...、ZXCV...
        val index = QWERTY_ORDER.indexOf(letter.lowercaseChar())
        if (index < 0) return
        val now = SystemClock.uptimeMillis()
        // 6.5s -> 13s：在现有基础上再减速 50%，保留亮度与拖尾观感。
        val phase = (now % MARQUEE_CYCLE_MS).toFloat() / MARQUEE_STEP_MS
        val trail = (phase - index + 26f) % 26f
        if (trail > 4.8f) return
        val travelStrength = (1f - trail / 4.8f).coerceIn(0f, 1f)
        // 呼吸光：缓慢明暗起伏，不改变字母追逐顺序。
        val breathePhase = (now % BREATH_CYCLE_MS).toFloat() / BREATH_CYCLE_MS
        val breathe = 0.68f + 0.32f * (0.5f + 0.5f * kotlin.math.sin(breathePhase * (2f * Math.PI).toFloat()))
        val strength = travelStrength * breathe
        val hue = (172f + phase * (360f / 26f)) % 360f
        val color = Color.HSVToColor((48 + 207 * strength).toInt(), floatArrayOf(hue, 0.92f, 1f))
        val inset = 0.8f * density
        val outline = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        fill.shader = null
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = (0.7f + 1.5f * strength) * density
        fill.color = color
        fill.setShadowLayer(4.5f * density * strength, 0f, 0f, color)
        canvas.drawRoundRect(outline, (metrics.radius - inset).coerceAtLeast(1f), (metrics.radius - inset).coerceAtLeast(1f), fill)
        fill.clearShadowLayer()
        fill.style = Paint.Style.FILL
    }

    fun drawGestureHints(canvas: Canvas, slot: KeySlot, upLabel: String?, downLabel: String?) {
        if (upLabel == null && downLabel == null) return
        val b = slot.bounds
        val save = canvas.save()
        if (keyVisualStyle == 6 && (jellyPoints?.size ?: 0) >= 8) {
            buildJellyPath(jellyPoints!!, b)
            canvas.clipPath(jellyPath)
        } else {
            gestureClipPath.rewind()
            gestureClipPath.addRoundRect(b, metrics.radius, metrics.radius, Path.Direction.CW)
            canvas.clipPath(gestureClipPath)
        }
        val onBrand = slot.key is Key.Enter
        val hintWidth = (b.width() - 8f * density).coerceAtLeast(10f * density)
        if (upLabel != null) {
            drawGestureHint(
                canvas, b.centerX(),
                if (upLabel == "。" || upLabel == ".") b.top + b.height() * 0.24f else b.top + 11f * density,
                upLabel, upward = true, onBrand = onBrand, maxLabelWidth = hintWidth,
            )
        }
        if (downLabel != null) {
            drawGestureHint(
                canvas, b.centerX(), b.bottom - 4f * density, downLabel,
                upward = false, onBrand = onBrand, maxLabelWidth = hintWidth,
            )
        }
        canvas.restoreToCount(save)
    }

    private fun drawGestureHint(
        canvas: Canvas,
        x: Float,
        baseline: Float,
        label: String,
        upward: Boolean,
        onBrand: Boolean,
        maxLabelWidth: Float,
    ) {
        ink.typeface = fontTypeface
        ink.textAlign = Paint.Align.CENTER
        ink.textSize = 8.5f * scaledDensity
        val punctuationOnly = upward && (label == "。" || label == ".")
        val fullText = label
        val useText = ink.measureText(fullText) <= maxLabelWidth
        val symbolText = gestureHintSymbol(label, upward)
        val shown = when {
            punctuationOnly -> label
            useText -> fullText
            symbolText != null && ink.measureText(symbolText) <= maxLabelWidth -> symbolText
            else -> fullText
        }
        ink.textSize = if (punctuationOnly) {
            val targetSize = 21f * textScale * scaledDensity
            val measured = ink.measureText(label).coerceAtLeast(1f)
            minOf(targetSize, targetSize * maxLabelWidth / measured)
        } else (if (useText) 8.5f else 10f) * scaledDensity
        // 句号提示单独按真实字形墨迹中心校正，修正中文字体不对称 side-bearing。
        val drawX = if (punctuationOnly) {
            ink.getTextBounds(shown, 0, shown.length, glyphBounds)
            x + ink.measureText(shown) / 2f - (glyphBounds.left + glyphBounds.right) / 2f
        } else x
        // 只有完整动作文字超出键帽可用宽度时才退化为图标。
        // Gesture labels share the upward-flick symbol's secondary/adaptive color.
        ink.color = secondaryColor
        ink.clearShadowLayer()
        ink.shader = null
        ink.style = Paint.Style.FILL
        ink.isFakeBoldText = fontWeight.weight >= 600
        when (textEffectPreset) {
            Settings.TextEffectPreset.STANDARD, Settings.TextEffectPreset.REFLECTION ->
                canvas.drawText(shown, drawX, baseline, ink)
            Settings.TextEffectPreset.BOLD_DEPTH -> {
                ink.isFakeBoldText = true
                ink.setShadowLayer(1.2f * density, 0f, density, 0x66000000)
                canvas.drawText(shown, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.SOFT_GLOW, Settings.TextEffectPreset.AURORA_GLOW -> {
                ink.setShadowLayer(2.6f * density, 0f, 0f, withAlpha(secondaryColor, 0x88))
                canvas.drawText(shown, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.NEON_OUTLINE, Settings.TextEffectPreset.CRYSTAL_EDGE -> {
                ink.setShadowLayer(1.6f * density, 0f, 0f, withAlpha(secondaryColor, 0x72))
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = if (textEffectPreset == Settings.TextEffectPreset.CRYSTAL_EDGE) 1.6f * density else 0.75f * density
                canvas.drawText(shown, drawX, baseline, ink)
                ink.style = Paint.Style.FILL
                canvas.drawText(shown, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.CONTRAST_OUTLINE, Settings.TextEffectPreset.DOUBLE_OUTLINE -> {
                val edge = if (android.graphics.Color.luminance(secondaryColor) > 0.5f)
                    android.graphics.Color.BLACK else android.graphics.Color.WHITE
                ink.color = edge
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = if (textEffectPreset == Settings.TextEffectPreset.DOUBLE_OUTLINE) 2f * density else 1.35f * density
                canvas.drawText(shown, drawX, baseline, ink)
                ink.color = secondaryColor
                ink.style = Paint.Style.FILL
                canvas.drawText(shown, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.SOFT_SHADOW -> {
                ink.setShadowLayer(1.6f * density, 0.3f * density, 1.1f * density, 0x55000000)
                canvas.drawText(shown, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.UNDERLINE_ACCENT -> {
                canvas.drawText(shown, drawX, baseline, ink)
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 1.5f * density
                val width = ink.measureText(shown) * 0.42f
                canvas.drawLine(drawX - width, baseline + ink.descent() * 0.45f,
                    drawX + width, baseline + ink.descent() * 0.45f, ink)
            }
            Settings.TextEffectPreset.EMBOSS -> {
                val highlight = Paint(ink).apply { color = 0x66FFFFFF; clearShadowLayer() }
                val shade = Paint(ink).apply { color = 0x66000000; clearShadowLayer() }
                canvas.drawText(shown, drawX - 0.7f * density, baseline - 0.7f * density, highlight)
                canvas.drawText(shown, drawX + 0.9f * density, baseline + 0.9f * density, shade)
                canvas.drawText(shown, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.RAINBOW_FLOW, Settings.TextEffectPreset.GOLD_LUXE -> {
                val w = ink.measureText(shown)
                ink.shader = LinearGradient(drawX - w / 2f, baseline, drawX + w / 2f, baseline,
                    textEffectRainbowStops(secondaryColor), floatArrayOf(0f, .25f, .5f, .75f, 1f), Shader.TileMode.CLAMP)
                canvas.drawText(shown, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.CHROMA_SPLIT -> {
                val red = Paint(ink).apply { color = textEffectShift(secondaryColor, -25f, .95f, 1f, 0x88); clearShadowLayer() }
                val blue = Paint(ink).apply { color = textEffectShift(secondaryColor, 40f, .90f, 1f, 0x88); clearShadowLayer() }
                canvas.drawText(shown, drawX - 1.1f * density, baseline, red)
                canvas.drawText(shown, drawX + 1.1f * density, baseline, blue)
                canvas.drawText(shown, drawX, baseline, ink)
            }
        }
        ink.shader = null
        ink.style = Paint.Style.FILL
        ink.clearShadowLayer()
        ink.textAlign = Paint.Align.CENTER
    }

    private fun gestureHintSymbol(label: String, upward: Boolean): String? = when (label) {
        "清空输入", "删除一个字" -> "⌫"
        "撤销清空", "撤销" -> "↶"
        "重做" -> "↷"
        "打开剪贴板" -> "▤"
        "全选" -> "▣"
        "剪切" -> "✂"
        "复制" -> "▢"
        "粘贴" -> "▣"
        "打开符号面板" -> "⌘"
        "选择皮肤" -> "◈"
        "执行回车" -> "↵"
        "切换中英文" -> "文"
        "打开扫码" -> "▦"
        "选中候选栏文字上屏" -> "↥"
        "AI 对话一键生成" -> "✧"
        "AI 情景表达一键生成" -> "✦"
        else -> null
    }

    /** 按下的键上方放大显示 [text]（缺省是键面的字，上滑时是要出的那个）；顶排的气泡会画到候选条上。 */
    fun drawBubble(canvas: Canvas, slot: KeySlot, viewWidth: Int, text: String = label(slot.key)) {
        val bounds = slot.bounds
        val grow = 7f * density
        bubble.set(
            (bounds.left - grow).coerceAtLeast(metrics.gapX),
            bounds.top - metrics.rowHeight - 2 * density,
            (bounds.right + grow).coerceAtMost(viewWidth - metrics.gapX),
            bounds.top - 4 * density,
        )
        drawPlate(canvas, bubble, if (keySkin == Settings.KeySkin.ORIGINAL) palette.surface else keySkin.base, text.hashCode())
        text(canvas, text, 30f, if (keySkin == Settings.KeySkin.ORIGINAL) palette.text else keySkin.foreground, bubble.centerX(), bubble.centerY())
    }

    /** 拼音列：一块圆角面板，项目竖排。 */
    fun drawSide(canvas: Canvas, side: SideColumn) {
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.color = scaleAlpha(
            if (keySkin == Settings.KeySkin.ORIGINAL) palette.surface else keySkin.base,
            keyBackgroundAlpha,
        )
        canvas.drawRoundRect(side.bounds, metrics.radius, metrics.radius, fill)

        val sideLabelColor = customTextColor.takeIf { it != 0 }
            ?: if (keySkin == Settings.KeySkin.ORIGINAL) palette.text else keySkin.foreground
        canvas.save()
        canvas.clipRect(side.bounds)
        side.visibleItems { item, cy, alpha ->
            val color = (sideLabelColor and 0x00FFFFFF) or
                ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)
            text(canvas, item, 17f, color, side.bounds.centerX(), cy)
        }
        canvas.restore()
    }

    private fun label(key: Key) = when (key) {
        // 字母键始终跟随 Shift 显示大小写；中文拼音状态默认小写。
        is Key.Letter -> if (shift.on) key.label.uppercase() else key.label.lowercase()
        Key.Language -> languageLabel
        is Key.Enter -> enterLabel.orEmpty()
        else -> key.label
    }

    /** 空格键剪贴板手势只显示文字，不再绘制剪贴板和箭头图标。 */
    private fun drawClipboardSwipeHint(canvas: Canvas, bounds: RectF) {
        ink.typeface = fontTypeface
        ink.textSize = 8f * scaledDensity
        ink.color = secondaryColor
        ink.clearShadowLayer()
        canvas.drawText("剪贴板", bounds.centerX(), bounds.bottom - 5f * density, ink)
        ink.textAlign = Paint.Align.CENTER
    }

    /** 按下时只在键帽内部形成柔和呼吸光，松手后的透明度由 KeyboardView 缓慢衰减。 */
    private fun drawInternalPressGlow(canvas: Canvas, bounds: RectF, baseAlpha: Int, color: Int) {
        val now = SystemClock.uptimeMillis()
        val phase = (now % 1_180L).toFloat() / 1_180f
        val breathe = 0.78f + 0.22f * (0.5f - 0.5f * kotlin.math.cos(phase * (2f * Math.PI).toFloat()))
        val alpha = (baseAlpha * 1.22f * breathe).toInt().coerceIn(0, 255)
        if (alpha <= 0) return
        val inset = 0.8f * density
        val inner = RectF(bounds).apply { inset(inset, inset) }
        val radius = (metrics.radius - inset).coerceAtLeast(1f)
        val save = canvas.save()
        val clip = Path().apply {
            addRoundRect(bounds, metrics.radius, metrics.radius, Path.Direction.CW)
        }
        canvas.clipPath(clip)
        fill.shader = RadialGradient(
            inner.centerX(), inner.centerY(), maxOf(inner.width(), inner.height()) * 0.76f,
            intArrayOf(
                (color and 0x00FFFFFF) or (alpha shl 24),
                (color and 0x00FFFFFF) or ((alpha * 0.68f).toInt() shl 24),
                (color and 0x00FFFFFF) or ((alpha * 0.16f).toInt() shl 24),
            ),
            floatArrayOf(0f, 0.66f, 1f), Shader.TileMode.CLAMP,
        )
        fill.style = Paint.Style.FILL
        canvas.drawRoundRect(inner, radius, radius, fill)
        fill.shader = null
        canvas.restoreToCount(save)
    }

    /** 键帽颜色跟随皮肤变化；轮廓、边界与圆角半径始终沿用原来的 bounds。 */
    /**
     * 返回键帽中心实际绘制出来的底色，用于工具栏图标逐位置取样。
     * 复用 keyFillColor / drawPlate 的皮肤、功能键、品牌键、透明度与雾面规则，
     * 避免另写一套近似颜色公式导致图标颜色和键帽不一致。
     */
    fun sampleSurfaceColor(slot: KeySlot): Int {
        val key = slot.key
        val raw = if (customBackgroundColor != 0) customBackgroundColor
            else keyFillColor(key, down = false, brand = key is Key.Enter)
        val center = if (keySkin == Settings.KeySkin.ORIGINAL) raw
            else blendOpaque(lighten(raw, 1.28f), darken(raw, 0.86f), 0.5f)
        var result = blendOver(center, palette.board, keyBackgroundAlpha)
        if (keySkin == Settings.KeySkin.ORIGINAL && keyBackgroundFrosted) {
            result = blendOver(0xFFFFFFFF.toInt(), result, 0x50 / 255f * keyBackgroundAlpha)
        }
        return result
    }

    private fun blendOver(foreground: Int, background: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(foreground) * t + Color.red(background) * (1f - t)).toInt(),
            (Color.green(foreground) * t + Color.green(background) * (1f - t)).toInt(),
            (Color.blue(foreground) * t + Color.blue(background) * (1f - t)).toInt(),
        )
    }

    private fun blendOpaque(first: Int, second: Int, amount: Float): Int =
        blendOver(first, second, amount)

    private fun keyFillColor(key: Key, down: Boolean, brand: Boolean): Int {
        if (keySkin == Settings.KeySkin.ORIGINAL) return when {
            brand -> palette.brand
            down || ((key == Key.Shift || (key as? Key.Letter)?.flickShift == true) && shift.on) -> palette.accent
            key.functional -> palette.functionalKey
            else -> palette.surface
        }
        return when {
            down || ((key == Key.Shift || (key as? Key.Letter)?.flickShift == true) && shift.on) -> keySkin.pressed
            brand -> keySkin.pressed
            key.functional -> keySkin.functional
            else -> keySkin.base
        }
    }

    private val secondaryColor: Int
        get() = if (keyVisualStyle == 7) styleOneSecondaryColor() else if (customTextColor != 0) {
            (customTextColor and 0x00FFFFFF) or 0xB0000000.toInt()
        } else if (keySkin == Settings.KeySkin.ORIGINAL) palette.gloss else keySkin.secondary

    private fun labelColorForBrand(): Int =
        if (keySkin == Settings.KeySkin.ORIGINAL) palette.onBrand else keySkin.foreground

    /** 带底影与顶部柔和高光的圆角键帽；不改变原有按键形状。 */
    private fun drawPlate(canvas: Canvas, bounds: RectF, color: Int, styleSeed: Int, down: Boolean = false, styleOneTimeSec: Float = 0f, styleOnePress: Float = if (down) 1f else 0f, blockThemePress: Float = if (down) 1f else 0f) {
        if (keyVisualStyle != 0) { drawStyledPlate(canvas, bounds, color, styleSeed, down, styleOneTimeSec, styleOnePress, blockThemePress); return }
        // Paint.color 会覆盖 Paint.alpha；之前先设置 alpha、再设置 color，导致滑块值
        // 被颜色赋值重置为 255，按键透明度看起来完全没有变化。
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.color = scaleAlpha(palette.keyShadow, keyBackgroundAlpha)
        canvas.drawRoundRect(
            bounds.left, bounds.top + metrics.shadowOffset,
            bounds.right, bounds.bottom + metrics.shadowOffset,
            metrics.radius, metrics.radius, fill,
        )

        if (keySkin == Settings.KeySkin.ORIGINAL) {
            fill.color = scaleSurfaceAlpha(color, keyBackgroundAlpha)
            canvas.drawRoundRect(bounds, metrics.radius, metrics.radius, fill)
            if (keyBackgroundFrosted) {
                // 玻璃雾面层使用真正带 alpha 的颜色，不依赖 Paint.alpha 的残留状态。
                fill.color = scaleAlpha(0x50FFFFFF, keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, metrics.radius, metrics.radius, fill)
                fill.color = scaleAlpha(0x30FFFFFF, keyBackgroundAlpha)
                val inset = 1f * density
                val highlight = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.top + bounds.height() * 0.42f)
                canvas.drawRoundRect(highlight, (metrics.radius - inset).coerceAtLeast(1f), (metrics.radius - inset).coerceAtLeast(1f), fill)
            }
            return
        }

        // 液态玻璃键帽：渐层、高光、反射和描边都乘以同一透明度，避免只有底色变化。
        val top = scaleSurfaceAlpha(lighten(color, 1.28f), keyBackgroundAlpha)
        val bottom = scaleSurfaceAlpha(darken(color, 0.86f), keyBackgroundAlpha)
        fill.shader = LinearGradient(bounds.left, bounds.top, bounds.left, bounds.bottom, top, bottom, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(bounds, metrics.radius, metrics.radius, fill)
        fill.shader = null

        val inset = 1.2f * density
        val innerRadius = (metrics.radius - inset).coerceAtLeast(1f)
        fill.shader = LinearGradient(
            bounds.left, bounds.top + inset, bounds.left, bounds.top + bounds.height() * 0.48f,
            intArrayOf(
                scaleAlpha(0x72FFFFFF, keyBackgroundAlpha),
                scaleAlpha(0x28FFFFFF, keyBackgroundAlpha),
                scaleAlpha(0x00FFFFFF, keyBackgroundAlpha),
            ), null, Shader.TileMode.CLAMP,
        )
        val shine = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.top + bounds.height() * 0.48f)
        canvas.drawRoundRect(shine, innerRadius, innerRadius, fill)
        fill.shader = null

        fill.shader = LinearGradient(
            bounds.left, bounds.bottom - bounds.height() * 0.24f, bounds.left, bounds.bottom,
            scaleAlpha(0x00FFFFFF, keyBackgroundAlpha),
            scaleAlpha(0x30FFFFFF, keyBackgroundAlpha),
            Shader.TileMode.CLAMP,
        )
        val reflection = RectF(bounds.left + inset, bounds.bottom - bounds.height() * 0.24f, bounds.right - inset, bounds.bottom - inset)
        canvas.drawRoundRect(reflection, innerRadius, innerRadius, fill)
        fill.shader = null

        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 0.8f * density
        fill.color = scaleAlpha(0x88FFFFFF.toInt(), keyBackgroundAlpha)
        canvas.drawRoundRect(
            bounds.left + inset / 2, bounds.top + inset / 2,
            bounds.right - inset / 2, bounds.bottom - inset / 2,
            (metrics.radius - inset / 2).coerceAtLeast(1f),
            (metrics.radius - inset / 2).coerceAtLeast(1f), fill,
        )
        fill.style = Paint.Style.FILL

        if (keyBackgroundFrosted) {
            fill.color = scaleAlpha(0x50FFFFFF, keyBackgroundAlpha)
            canvas.drawRoundRect(bounds, metrics.radius, metrics.radius, fill)
        }
    }

    private fun buildJellyPath(q: FloatArray, bounds: RectF) {
        jellyPath.rewind()
        val t = 0.28f
        val x0=q[0]; val y0=q[1]; val x1=q[2]; val y1=q[3]
        val x2=q[4]; val y2=q[5]; val x3=q[6]; val y3=q[7]
        jellyPath.moveTo(x0+(x1-x0)*t, y0+(y1-y0)*t)
        jellyPath.lineTo(x1+(x0-x1)*t, y1+(y0-y1)*t)
        jellyPath.quadTo(x1,y1,x1+(x2-x1)*t,y1+(y2-y1)*t)
        jellyPath.lineTo(x2+(x1-x2)*t,y2+(y1-y2)*t)
        jellyPath.quadTo(x2,y2,x2+(x3-x2)*t,y2+(y3-y2)*t)
        jellyPath.lineTo(x3+(x2-x3)*t,y3+(y2-y3)*t)
        jellyPath.quadTo(x3,y3,x3+(x0-x3)*t,y3+(y0-y3)*t)
        jellyPath.lineTo(x0+(x3-x0)*t,y0+(y3-y0)*t)
        jellyPath.quadTo(x0,y0,x0+(x1-x0)*t,y0+(y1-y0)*t)
        jellyPath.close()
    }

    /** Block 单键立体键帽：投影、侧壁、凸边与顶面渐变。 */
    private fun drawBlockThemePlate(canvas: Canvas, bounds: RectF, color: Int, press: Float) {
        val radius = 6f * density
        val depth = bounds.height() * 0.17f
        val dy = press.coerceIn(-0.25f, 1f) * depth * 0.75f
        val face = RectF(bounds.left + 1.5f * density, bounds.top + dy,
            bounds.right - 1.5f * density, bounds.bottom - depth + dy)

        // 往白/黑混色，保留自定义颜色的透明度
        fun tone(target: Int, k: Float) = Color.argb(
            Color.alpha(color),
            (Color.red(color) + (Color.red(target) - Color.red(color)) * k).toInt(),
            (Color.green(color) + (Color.green(target) - Color.green(color)) * k).toInt(),
            (Color.blue(color) + (Color.blue(target) - Color.blue(color)) * k).toInt())

        fill.shader = null
        fill.style = Paint.Style.FILL
        fun block(l: Float, t: Float, r: Float, b: Float, c: Int) {
            fill.color = scaleSurfaceAlpha(c, keyBackgroundAlpha)
            canvas.drawRoundRect(l, t, r, b, radius, radius, fill)
        }

        // 投影、深色侧壁、中间凸边
        fill.color = scaleAlpha(0x66000000, keyBackgroundAlpha)
        canvas.drawRoundRect(bounds.left + 2 * density, bounds.top + depth,
            bounds.right + 3 * density, bounds.bottom + 3 * density, radius, radius, fill)
        block(bounds.left, face.top + depth * 0.4f, bounds.right, bounds.bottom,
            tone(Color.BLACK, 0.42f))
        block(bounds.left, face.bottom - radius, bounds.right,
            face.bottom + depth * 0.45f, tone(Color.BLACK, 0.12f))

        // 顶面：上亮下实
        fill.color = Color.WHITE
        fill.shader = LinearGradient(0f, face.top, 0f, face.bottom,
            scaleSurfaceAlpha(tone(Color.WHITE, 0.35f), keyBackgroundAlpha),
            scaleSurfaceAlpha(color, keyBackgroundAlpha), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(face, radius, radius, fill)
        fill.shader = null
    }

    private fun drawStyledPlate(canvas: Canvas, bounds: RectF, color: Int, seed: Int, down: Boolean, styleOneTimeSec: Float = 0f, styleOnePress: Float = if (down) 1f else 0f, blockThemePress: Float = if (down) 1f else 0f) {
        fill.shader = null
        fill.style = Paint.Style.FILL
        val radius = metrics.radius
        when (keyVisualStyle) {
            5 -> {
                // 与 2989 工作流一致：厚实侧壁、奶油色键面、深色轮廓与按压时收拢的投影。
                val press = cartoonPressAmount.coerceIn(0f, 1f)
                val depth = 5f * density * (1f - press)
                cartoonShadowPaint.alpha = (0x33 * (1f - 0.6f * press)).toInt().coerceIn(0, 0x33)
                val shadowWidth = bounds.width() * (0.46f - 0.06f * press)
                canvas.drawOval(bounds.centerX() - shadowWidth, bounds.bottom - density,
                    bounds.centerX() + shadowWidth, bounds.bottom + 5f * density, cartoonShadowPaint)
                cartoonSideBounds.set(bounds.left, bounds.top + depth, bounds.right, bounds.bottom)
                cartoonSidePaint.color = scaleAlpha(0xFFE8B98A.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(cartoonSideBounds, radius, radius, cartoonSidePaint)
                cartoonOutlinePaint.strokeWidth = 2.5f * density
                canvas.drawRoundRect(cartoonSideBounds, radius, radius, cartoonOutlinePaint)
                cartoonFaceBounds.set(bounds.left, bounds.top, bounds.right, bounds.bottom - depth)
                cartoonFacePaint.color = scaleSurfaceAlpha(0xFFFFF4E6.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(cartoonFaceBounds, radius, radius, cartoonFacePaint)
                canvas.drawRoundRect(cartoonFaceBounds, radius, radius, cartoonOutlinePaint)
                cartoonShinePaint.strokeWidth = 2.4f * density
                canvas.drawLine(cartoonFaceBounds.left + 10f * density, cartoonFaceBounds.top + 8f * density,
                    cartoonFaceBounds.left + 22f * density, cartoonFaceBounds.top + 8f * density, cartoonShinePaint)
            }
            6 -> {
                val q = jellyPoints
                if (q != null && q.size >= 8) {
                    buildJellyPath(q, bounds)
                    jellyMatrix.setScale(1f, bounds.height())
                    jellyMatrix.postTranslate(0f, bounds.top)
                    jellyGradient.setLocalMatrix(jellyMatrix)
                    jellyGradientPaint.alpha = (255f * keyBackgroundAlpha).toInt().coerceIn(0, 255)
                    canvas.drawPath(jellyPath, jellyGradientPaint)
                    jellyEdgePaint.strokeWidth = 1.8f * density
                    canvas.drawPath(jellyPath, jellyEdgePaint)
                    jellyShinePaint.strokeWidth = 2.4f * density
                    val hx = q[0] + bounds.width() * 0.16f
                    val hy = q[1] + bounds.height() * 0.20f
                    canvas.drawLine(hx, hy, hx + bounds.width() * 0.22f, hy, jellyShinePaint)
                } else {
                    fill.color = scaleSurfaceAlpha(color, keyBackgroundAlpha)
                    canvas.drawRoundRect(bounds, radius, radius, fill)
                }
            }
            2 -> {
                val hue = Math.floorMod(seed, 360).toFloat()
                val top = Color.HSVToColor(floatArrayOf(hue, 0.72f, 1f))
                val bottom = Color.HSVToColor(floatArrayOf((hue + 24f) % 360f, 0.88f, 0.78f))
                fill.shader = LinearGradient(bounds.left, bounds.top, bounds.right, bounds.bottom,
                    scaleSurfaceAlpha(top, keyBackgroundAlpha), scaleSurfaceAlpha(bottom, keyBackgroundAlpha), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.shader = null
                if (!borderlessKeys) {
                    fill.style = Paint.Style.STROKE
                    fill.strokeWidth = density
                    fill.color = scaleAlpha(Color.WHITE, keyBackgroundAlpha * 0.8f)
                    canvas.drawRoundRect(bounds, radius, radius, fill)
                    fill.style = Paint.Style.FILL
                }
            }
            3 -> {
                val r = (Color.red(color) * 0.82f + Color.red(palette.board) * 0.18f).toInt()
                val g = (Color.green(color) * 0.82f + Color.green(palette.board) * 0.18f).toInt()
                val b = (Color.blue(color) * 0.82f + Color.blue(palette.board) * 0.18f).toInt()
                val base = Color.rgb(r, g, b)
                fill.color = scaleAlpha(darken(base, 0.7f), keyBackgroundAlpha)
                fill.setShadowLayer(4f * density, 2f * density, 2f * density, scaleAlpha(Color.BLACK, 0.3f))
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.clearShadowLayer()
                fill.color = scaleAlpha(base, keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                if (!borderlessKeys) {
                    fill.style = Paint.Style.STROKE
                    fill.strokeWidth = density * 0.8f
                    fill.color = scaleAlpha(Color.WHITE, 0.3f * keyBackgroundAlpha)
                    canvas.drawRoundRect(bounds, radius, radius, fill)
                    fill.style = Paint.Style.FILL
                }
            }
            4 -> {
                fill.color = scaleAlpha(0xFF252D36.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius + density, radius + density, fill)
                val inset = density * 1.6f
                val face = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
                fill.shader = LinearGradient(face.left, face.top, face.left, face.bottom,
                    scaleSurfaceAlpha(0xFFE7EDF2.toInt(), keyBackgroundAlpha),
                    scaleSurfaceAlpha(0xFF667482.toInt(), keyBackgroundAlpha), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(face, radius - inset, radius - inset, fill)
                fill.shader = null
                if (!borderlessKeys) {
                    fill.style = Paint.Style.STROKE
                    fill.strokeWidth = density * 0.8f
                    fill.color = scaleAlpha(0xFF17212B.toInt(), keyBackgroundAlpha)
                    canvas.drawRoundRect(face, radius - inset, radius - inset, fill)
                    fill.style = Paint.Style.FILL
                }
                fill.color = scaleAlpha(Color.WHITE, keyBackgroundAlpha * 0.55f)
                canvas.drawLine(face.left + 3f * density, face.top + density, face.right - 3f * density, face.top + density, fill)
            }
            7 -> drawStyleOnePlate(canvas, bounds, down, styleOneTimeSec, styleOnePress)
            11 -> drawBlockThemePlate(canvas, bounds, color, blockThemePress)
            8 -> {
                val phase = (styleOneTimeSec * 0.38f) % 1f
                fill.shader = LinearGradient(bounds.left, bounds.top + bounds.height() * phase, bounds.right, bounds.bottom - bounds.height() * phase, intArrayOf(0x5522DDF5, 0x884C7BFF.toInt(), 0x6678E8D5), null, Shader.TileMode.CLAMP)
                canvas.drawRoundRect(bounds, radius + 2f * density, radius + 2f * density, fill)
                fill.shader = null
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = (1.2f + styleOnePress) * density
                fill.color = scaleAlpha(0xCCB9F8FF.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius + 2f * density, radius + 2f * density, fill)
                fill.style = Paint.Style.FILL
                fill.color = scaleAlpha(0x66FFFFFF, keyBackgroundAlpha)
                canvas.drawRoundRect(RectF(bounds.left + 2*density, bounds.top + 2*density, bounds.right - 2*density, bounds.top + bounds.height()*0.32f), radius, radius, fill)
            }
            9 -> {
                fill.shader = LinearGradient(bounds.left, bounds.top, bounds.right, bounds.bottom, scaleSurfaceAlpha(0xFF050818.toInt(), keyBackgroundAlpha), scaleSurfaceAlpha(0xFF1A1D4A.toInt(), keyBackgroundAlpha), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.shader = null
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = density
                fill.color = scaleAlpha(0xFF9AB8FF.toInt(), keyBackgroundAlpha * (0.45f + 0.45f * abs(sin(styleOneTimeSec * 1.8f + seed))))
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.style = Paint.Style.FILL
                repeat(5) { n ->
                    val px = bounds.left + bounds.width() * (((seed * 13 + n * 37) % 97) / 100f)
                    val py = bounds.top + bounds.height() * (((seed * 7 + n * 19) % 89) / 100f)
                    fill.color = scaleAlpha(Color.WHITE, keyBackgroundAlpha * (0.2f + 0.8f * abs(sin(styleOneTimeSec * (1.2f + n * 0.13f) + seed + n))))
                    canvas.drawCircle(px, py, (0.7f + (n % 3) * 0.4f) * density, fill)
                }
            }
            10 -> {
                fill.color = scaleAlpha(0xFF07060F.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                val neon = if (seed % 2 == 0) 0xFF00E5FF.toInt() else 0xFFB44CFF.toInt()
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = (2.4f + styleOnePress) * density
                fill.color = scaleAlpha(neon, keyBackgroundAlpha * (0.5f + 0.5f * abs(sin(styleOneTimeSec * 2.2f + seed))))
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.strokeWidth = 0.8f * density
                fill.color = scaleAlpha(0xFFEAFBFF.toInt(), keyBackgroundAlpha * 0.8f)
                val mid = bounds.centerY()
                canvas.drawLine(bounds.left + radius, mid, bounds.centerX() - 3*density, mid, fill)
                canvas.drawLine(bounds.centerX() + 3*density, mid, bounds.right - radius, mid, fill)
                canvas.drawLine(bounds.centerX(), bounds.top + radius, bounds.centerX(), mid - 3*density, fill)
                canvas.drawLine(bounds.centerX(), mid + 3*density, bounds.centerX(), bounds.bottom - radius, fill)
                fill.style = Paint.Style.FILL
            }
        }
        if (keyBackgroundFrosted) {
            fill.shader = null
            fill.style = Paint.Style.FILL
            fill.color = scaleAlpha(0x50FFFFFF, keyBackgroundAlpha)
            canvas.drawRoundRect(bounds, radius, radius, fill)
        }
    }


    private fun styleOnePrimaryColor(): Int = when (styleOnePreset) {
        0 -> 0xFFF8F8FA.toInt()
        1 -> 0xFFFFE8A3.toInt()
        2 -> 0xFFE0F7FA.toInt()
        3 -> 0xFFF2F2F7.toInt()
        else -> 0xFF00E5FF.toInt()
    }

    private fun styleOneSecondaryColor(): Int = when (styleOnePreset) {
        0 -> 0xCCFFFFFF.toInt()
        1 -> 0xFFFFD700.toInt()
        2 -> 0xFF80DEEA.toInt()
        3 -> 0xFFAEAEB2.toInt()
        else -> 0xFF00B8D4.toInt()
    }

    private fun styleOneTypeface(): Typeface = when (styleOnePreset) {
        1, 2, 4 -> Typeface.create("sans-serif-medium", Typeface.BOLD)
        else -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /** 五种独立材质：每帧只更新 Shader 参数，按键几何与命中区域完全不变。 */
    private fun drawStyleOnePlate(canvas: Canvas, bounds: RectF, down: Boolean, timeSec: Float, pressValue: Float) {
        val p = pressValue.coerceIn(0f, 1f)
        val cx = bounds.centerX()
        val cy = bounds.centerY()
        val w = bounds.width()
        val h = bounds.height()
        val radius = when (styleOnePreset) {
            0 -> 12f * density
            1 -> 10f * density
            2 -> 10f * density
            3 -> 8f * density
            else -> 10f * density
        }
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.alpha = 255
        fill.clearShadowLayer()

        when (styleOnePreset) {
            // Liquid Glass：半透明玻璃、移动的宽幅高光和细腻折射边缘。
            0 -> {
                fill.color = scaleAlpha(0x33000000, 1f - p * 0.45f)
                fill.setShadowLayer(9f * density * (1f - p * 0.55f), 0f, 3f * density, 0x55000000)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.clearShadowLayer()
                fill.color = scaleSurfaceAlpha(0xBFFFFFFF.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                val phase = (timeSec * 0.22f % 1f)
                val shineY = bounds.top + h * (0.08f + phase * 0.72f)
                fill.shader = LinearGradient(bounds.left, shineY - h * 0.32f, bounds.left, shineY + h * 0.38f,
                    intArrayOf(0x00FFFFFF, 0xAAFFFFFF.toInt(), 0x44FFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.36f, 0.62f, 1f), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.shader = null
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = 1.1f * density
                fill.color = scaleAlpha(0xCCFFFFFF.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius, radius, fill)
            }
            // Holographic Prism：连续旋转的彩虹棱镜，按下时中心出现柔和光爆。
            1 -> {
                fill.color = scaleSurfaceAlpha(0xFF141428.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                val sweep = SweepGradient(cx, cy, intArrayOf(
                    0xFFFF5E7E.toInt(), 0xFFFFD166.toInt(), 0xFF06D6A0.toInt(),
                    0xFF118AB2.toInt(), 0xFF9B5DE5.toInt(), 0xFFFF5E7E.toInt()
                ), null)
                styleOneMatrix.setRotate((timeSec * 25f) % 360f, cx, cy)
                sweep.setLocalMatrix(styleOneMatrix)
                fill.shader = sweep
                fill.alpha = ((150f + p * 70f) * keyBackgroundAlpha).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.shader = null
                fill.alpha = 255
                if (p > 0.01f) {
                    fill.shader = RadialGradient(cx, cy, w * (0.18f + p * 0.55f),
                        intArrayOf(0x77FFFFFF, 0x22FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
                    canvas.drawRoundRect(bounds, radius, radius, fill)
                    fill.shader = null
                }
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = 1.4f * density
                fill.color = scaleAlpha(0xEEFFFFFF.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius, radius, fill)
            }
            // Aurora Glow：呼吸式青蓝紫极光，能量从键面中心缓慢扩散。
            2 -> {
                val breath = 0.94f + 0.06f * kotlin.math.sin(timeSec * 1.1f)
                val expand = 5f * density * breath
                styleOneGlowBounds.set(bounds.left - expand, bounds.top - expand, bounds.right + expand, bounds.bottom + expand)
                fill.shader = RadialGradient(cx, cy, w * 0.92f * breath,
                    intArrayOf(0x6640E0D0, 0x443FC4FF, 0x337B68EE, 0x115E60CE, 0x00000000),
                    floatArrayOf(0f, 0.32f, 0.58f, 0.8f, 1f), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(styleOneGlowBounds, radius + expand, radius + expand, fill)
                fill.shader = null
                fill.color = scaleSurfaceAlpha(0xFF0B132B.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.shader = RadialGradient(cx, cy, w * (0.32f + p * 0.58f),
                    intArrayOf(0x6640E0D0, 0x3340C4FF, 0x007B68EE), null, Shader.TileMode.CLAMP)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.shader = null
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = 0.8f * density
                fill.color = scaleAlpha(0x6680DEEA, keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius, radius, fill)
            }
            // Floating 3D Depth：底部厚度、柔和投影与顶沿高光，按压时阴影收近。
            3 -> {
                val shadowBlur = 12f * density * (1f - p * 0.55f)
                val shadowDy = 5f * density * (1f - p * 0.62f)
                styleOneGlowBounds.set(bounds.left, bounds.top + shadowDy, bounds.right, bounds.bottom + shadowDy + 2f * density)
                fill.color = 0xAA000000.toInt()
                fill.setShadowLayer(shadowBlur, 0f, shadowDy, 0x99000000.toInt())
                canvas.drawRoundRect(styleOneGlowBounds, radius, radius, fill)
                fill.clearShadowLayer()
                fill.shader = LinearGradient(bounds.left, bounds.top, bounds.left, bounds.bottom,
                    intArrayOf(0xFF4A4A4C.toInt(), 0xFF2E2E30.toInt(), 0xFF1A1A1C.toInt()),
                    floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.shader = null
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = 1f * density
                fill.color = scaleAlpha(0x66FFFFFF, 1f - p * 0.65f)
                canvas.drawLine(bounds.left + 7f * density, bounds.top + 3f * density,
                    bounds.right - 7f * density, bounds.top + 3f * density, fill)
                fill.style = Paint.Style.FILL
            }
            // Cyber Neon Core：青色脉冲光晕、中心能量核与双层霓虹描边。
            else -> {
                val pulse = 0.75f + 0.25f * kotlin.math.sin(timeSec * 2.22f)
                val glowAlpha = (48f * pulse * (1f + p)).toInt().coerceIn(0, 110)
                styleOneGlowBounds.set(bounds.left - 2f * density, bounds.top - 2f * density,
                    bounds.right + 2f * density, bounds.bottom + 2f * density)
                fill.color = Color.argb(glowAlpha, 0, 229, 255)
                fill.setShadowLayer(10f * density * pulse, 0f, 0f, 0xFF00E5FF.toInt())
                canvas.drawRoundRect(styleOneGlowBounds, radius, radius, fill)
                fill.clearShadowLayer()
                fill.color = scaleSurfaceAlpha(0xFF050505.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.shader = RadialGradient(cx, cy, w * (0.42f + p * 0.24f),
                    intArrayOf(0xCC00E5FF.toInt(), 0x6600B8D4, 0x22008C9E, 0x00008C9E),
                    floatArrayOf(0f, 0.3f, 0.65f, 1f), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.shader = null
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = 2f * density
                fill.color = scaleAlpha(0xFF00E5FF.toInt(), keyBackgroundAlpha)
                fill.setShadowLayer(7f * density, 0f, 0f, 0xFF00E5FF.toInt())
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.clearShadowLayer()
                fill.strokeWidth = 0.7f * density
                fill.color = scaleAlpha(0x90FFFFFF.toInt(), keyBackgroundAlpha)
                val inset = 3.5f * density
                styleOneGlowBounds.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
                canvas.drawRoundRect(styleOneGlowBounds, (radius - inset).coerceAtLeast(1f), (radius - inset).coerceAtLeast(1f), fill)
                fill.style = Paint.Style.FILL
            }
        }
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.alpha = 255
        fill.clearShadowLayer()
    }

    /** 主键帽底色按滑块百分比设置最终不透明度；100% 始终是完全不透明。 */
    private fun scaleSurfaceAlpha(color: Int, factor: Float): Int {
        val alpha = (255f * factor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }

    private fun scaleAlpha(color: Int, factor: Float): Int {
        val original = (color ushr 24) and 0xFF
        val alpha = (original * factor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }

    private fun textEffectShift(color: Int, hueDelta: Float, sat: Float, value: Float, alpha: Int = 0xFF): Int {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + hueDelta + 360f) % 360f
        hsv[1] = sat.coerceIn(0f, 1f)
        hsv[2] = value.coerceIn(0f, 1f)
        return android.graphics.Color.HSVToColor(alpha, hsv)
    }

    private fun textEffectRainbowStops(base: Int): IntArray = intArrayOf(
        textEffectShift(base, -48f, 0.88f, 1f),
        textEffectShift(base, -18f, 0.80f, 1f),
        base or (0xFF shl 24),
        textEffectShift(base, 28f, 0.82f, 1f),
        textEffectShift(base, 56f, 0.90f, 1f),
    )

    private fun textEffectGoldStops(base: Int): IntArray {
        val lum = (0.2126f * android.graphics.Color.red(base) +
            0.7152f * android.graphics.Color.green(base) +
            0.0722f * android.graphics.Color.blue(base)) / 255f
        return if (lum > 0.55f) intArrayOf(
            textEffectShift(base, 8f, 0.25f, 1f),
            textEffectShift(base, 18f, 0.55f, 0.92f),
            textEffectShift(base, 12f, 0.35f, 1f),
        ) else intArrayOf(
            textEffectShift(base, 22f, 0.45f, 0.95f),
            textEffectShift(base, 32f, 0.70f, 0.78f),
            textEffectShift(base, 18f, 0.50f, 0.98f),
        )
    }

    private fun withAlpha(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)

    private fun lighten(color: Int, factor: Float): Int = tint(color, factor)
    private fun darken(color: Int, factor: Float): Int = tint(color, factor)

    private fun tint(color: Int, factor: Float): Int {
        fun channel(shift: Int) = (((color ushr shift) and 0xFF) * factor).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private fun text(canvas: Canvas, value: String, sp: Float, color: Int, cx: Float, cy: Float) {
        // 每次绘制主字都强制以键位中心为锚点，避免上一次绘制状态污染标点键对齐。
        ink.textAlign = Paint.Align.CENTER
        ink.textSize = sp * scaledDensity * scaleOf(sp) * rowFitScale(sp)
        ink.color = color
        ink.shader = null
        ink.style = Paint.Style.FILL
        ink.clearShadowLayer()
        if (keyVisualStyle == 7) {
            when (styleOnePreset) {
                0 -> ink.setShadowLayer(2.5f * density, 0f, 1f * density, 0x50000000)
                1 -> ink.setShadowLayer(8f * density, 0f, 0f, 0x99FFD166.toInt())
                2 -> ink.setShadowLayer(13f * density, 0f, 0f, 0xFF40E0D0.toInt())
                3 -> ink.setShadowLayer(5f * density, 0f, 2f * density, 0xAA000000.toInt())
                else -> ink.setShadowLayer(14f * density, 0f, 0f, 0xFF00E5FF.toInt())
            }
        }
        ink.isFakeBoldText = fontWeight.weight >= 600
        val baseline = cy - (ink.descent() + ink.ascent()) / 2
        // 标点字体常带不对称 side-bearing：按真实墨迹边界做光学居中，
        // 不只依赖 advance width 的数学中心。仅修正单个逗号/句号，避免影响普通文字。
        val punctuation = value.length == 1 && value[0] in charArrayOf(',', '.', '，', '。', '、')
        val drawX = if (punctuation) {
            ink.getTextBounds(value, 0, value.length, glyphBounds)
            cx + ink.measureText(value) / 2f - (glyphBounds.left + glyphBounds.right) / 2f
        } else cx
        when (textEffectPreset) {
            Settings.TextEffectPreset.STANDARD -> canvas.drawText(value, drawX, baseline, ink)
            // 倒影只用于候选栏；键帽文字保持普通绘制，避免影响键盘布局。
            Settings.TextEffectPreset.REFLECTION -> canvas.drawText(value, drawX, baseline, ink)
            Settings.TextEffectPreset.BOLD_DEPTH -> {
                ink.isFakeBoldText = true
                ink.setShadowLayer(1.2f * density, 0f, 1f * density, 0x66000000)
                canvas.drawText(value, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.SOFT_GLOW -> {
                ink.setShadowLayer(2.6f * density, 0f, 0f, withAlpha(color, 0x88))
                canvas.drawText(value, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.NEON_OUTLINE -> {
                // 降低外发光半径、透明度与描边宽度，保留霓虹轮廓但避免压住字形。
                ink.setShadowLayer(1.6f * density, 0f, 0f, withAlpha(color, 0x72))
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 0.75f * density
                canvas.drawText(value, drawX, baseline, ink)
                ink.style = Paint.Style.FILL
                canvas.drawText(value, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.CONTRAST_OUTLINE -> {
                val luminance = (0.2126f * android.graphics.Color.red(color) +
                    0.7152f * android.graphics.Color.green(color) +
                    0.0722f * android.graphics.Color.blue(color)) / 255f
                ink.color = if (luminance > 0.5f) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 1.35f * density
                canvas.drawText(value, drawX, baseline, ink)
                ink.color = color
                ink.style = Paint.Style.FILL
                canvas.drawText(value, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.SOFT_SHADOW -> {
                ink.setShadowLayer(1.6f * density, 0.3f * density, 1.1f * density, 0x55000000)
                canvas.drawText(value, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.DOUBLE_OUTLINE -> {
                val edge = if (android.graphics.Color.luminance(color) > 0.5f)
                    android.graphics.Color.BLACK else android.graphics.Color.WHITE
                ink.color = edge
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 2.2f * density
                canvas.drawText(value, drawX, baseline, ink)
                ink.color = color
                ink.strokeWidth = 0.8f * density
                canvas.drawText(value, drawX, baseline, ink)
                ink.style = Paint.Style.FILL
                canvas.drawText(value, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.UNDERLINE_ACCENT -> {
                canvas.drawText(value, drawX, baseline, ink)
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 1.5f * density
                canvas.drawLine(drawX - ink.measureText(value) * 0.42f, baseline + ink.descent() * 0.45f,
                    drawX + ink.measureText(value) * 0.42f, baseline + ink.descent() * 0.45f, ink)
            }
            Settings.TextEffectPreset.EMBOSS -> {
                val embossInk = Paint(ink)
                embossInk.clearShadowLayer()
                embossInk.color = 0x66FFFFFF
                canvas.drawText(value, drawX - 0.7f * density, baseline - 0.7f * density, embossInk)
                embossInk.color = 0x66000000
                canvas.drawText(value, drawX + 0.9f * density, baseline + 0.9f * density, embossInk)
                ink.clearShadowLayer()
                canvas.drawText(value, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.RAINBOW_FLOW -> {
                val w = ink.measureText(value)
                ink.shader = LinearGradient(
                    drawX - w / 2f, baseline, drawX + w / 2f, baseline,
                    textEffectRainbowStops(color),
                    floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
                    Shader.TileMode.CLAMP,
                )
                canvas.drawText(value, drawX, baseline, ink)
                ink.shader = null
            }
            Settings.TextEffectPreset.CHROMA_SPLIT -> {
                val r = Paint(ink).apply { this.color = textEffectShift(color, -25f, 0.95f, 1f, 0x88); clearShadowLayer() }
                val b = Paint(ink).apply { this.color = textEffectShift(color, 40f, 0.90f, 1f, 0x88); clearShadowLayer() }
                canvas.drawText(value, drawX - 1.1f * density, baseline, r)
                canvas.drawText(value, drawX + 1.1f * density, baseline, b)
                canvas.drawText(value, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.GOLD_LUXE -> {
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 1.2f * density
                ink.color = textEffectShift(color, 12f, 0.55f, 0.32f)
                ink.shader = null
                canvas.drawText(value, drawX, baseline, ink)
                ink.style = Paint.Style.FILL
                ink.shader = LinearGradient(
                    drawX, baseline + ink.ascent(), drawX, baseline + ink.descent(),
                    textEffectGoldStops(color), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
                )
                canvas.drawText(value, drawX, baseline, ink)
                ink.shader = null
            }
            Settings.TextEffectPreset.AURORA_GLOW -> {
                val g1 = Paint(ink).apply {
                    this.color = textEffectShift(color, 28f, 0.75f, 1f, 0x55)
                    setShadowLayer(2.8f * density, 0f, 0f, textEffectShift(color, 28f, 0.7f, 1f, 0x66))
                }
                val g2 = Paint(ink).apply {
                    this.color = textEffectShift(color, -35f, 0.70f, 1f, 0x44)
                    setShadowLayer(2.0f * density, 0.6f * density, -0.3f * density, textEffectShift(color, -35f, 0.65f, 1f, 0x55))
                }
                canvas.drawText(value, drawX, baseline, g1)
                canvas.drawText(value, drawX, baseline, g2)
                canvas.drawText(value, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.CRYSTAL_EDGE -> {
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 2.2f * density
                ink.color = Color.WHITE
                canvas.drawText(value, drawX, baseline, ink)
                ink.strokeWidth = 0.9f * density
                ink.color = withAlpha(color, 0x88)
                canvas.drawText(value, drawX, baseline, ink)
                ink.style = Paint.Style.FILL
                ink.color = color
                canvas.drawText(value, drawX, baseline, ink)
            }
        }
        ink.style = Paint.Style.FILL
        ink.shader = null
        ink.clearShadowLayer()
        ink.isFakeBoldText = fontWeight.weight >= 600
    }

    /** 同 [text]，放不下 [maxWidth] 就缩小字号（双拼韵母一个键可能有两三个）。 */
    private fun fitted(canvas: Canvas, value: String, sp: Float, color: Int, cx: Float, cy: Float, maxWidth: Float) {
        ink.textAlign = Paint.Align.CENTER
        ink.textSize = sp * scaledDensity * scaleOf(sp) * rowFitScale(sp)
        val width = ink.measureText(value)
        text(canvas, value, if (width > maxWidth) sp * maxWidth / width else sp, color, cx, cy)
    }

    /** Reduce oversized key labels only when the actual row is too short (landscape, split-screen or 5-row layouts). */
    private fun rowFitScale(sp: Float): Float {
        val available = (metrics.effectiveRowHeight - 6f * density).coerceAtLeast(1f)
        val requested = (sp * scaledDensity * scaleOf(sp)).coerceAtLeast(1f)
        return (available / requested).coerceIn(0.35f, 1f)
    }

    /** 带角标的键上主字的纵向位置（占键高的比例）：字放大时往下让一点，不顶到角标。 */
    private val belowHint = 0.6f + (textScale - 1f).coerceAtLeast(0f) * 0.15f

    /** 键面字号只放大键上的主字；角标、双拼韵母这类小字（[HINT_MAX_SP] 以下）不跟，放大了会和主字挤在一起。 */
    private fun scaleOf(sp: Float) = if (sp > HINT_MAX_SP) textScale else 1f

    private companion object {
        const val MARQUEE_CYCLE_MS = 13_000L
        const val MARQUEE_STEP_MS = 500f
        const val BREATH_CYCLE_MS = 2_400L
        const val QWERTY_ORDER = "qwertyuiopasdfghjklzxcvbnm"
        val EDIT_GESTURE_KEYS = setOf('z', 'x', 'c', 'v')
        const val PRESSED_BRAND_SHADE = 0x33000000

        const val HINT_MAX_SP = 11f

        /** 锁定大写的小点：半径与离键右上角的距离。 */
        const val LOCK_DOT_DP = 3.5f
        const val LOCK_DOT_INSET_DP = 9f
    }
}
