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
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import app.qingjian.inputmethod.keyboard.ShiftState
import app.qingjian.inputmethod.keyboard.SideColumn
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.keyboard.layout.KeySlot
import app.qingjian.inputmethod.keyboard.layout.KeyboardMetrics
import app.qingjian.inputmethod.theme.Palette
import app.qingjian.inputmethod.settings.Settings

/** 画键与按键气泡。 */
class KeyPainter(
    private val palette: Palette,
    private val metrics: KeyboardMetrics,
    /** 键面字号档的倍数（键盘设置「键面字号」），键上的主字与气泡一起缩放。 */
    private var textScale: Float,
    private val keySkin: Settings.KeySkin = Settings.KeySkin.ORIGINAL,
    private var fontWeight: Settings.FontWeight = Settings.FontWeight.NORMAL,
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
    // Dedicated paints keep glow/character overlays from leaking alpha or shader state into key fills.
    private val edgeGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cartoonPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cartoonPath = Path()
    private var keyImageShader: BitmapShader? = null
    private val keyImageMatrix = Matrix()
    private var keyImageBitmap: Bitmap? = null
    private var keyImageFocusX = 0.5f
    private var keyImageFocusY = 0.5f
    private var fontTypeface = fontWeight.typeface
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
    private var keyVisualStyle = 0
    private var cartoonTheme = 0
    private val gestureHint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    /** 更新键盘文字样式；只重配当前 Painter，不重建 KeyboardView。 */
    fun updateTextStyle(settings: Settings) {
        textScale = settings.keyFontSize / 20f
        fontWeight = settings.keyboardFontWeight
        fontTypeface = fontWeight.typeface
        textEffectPreset = settings.keyboardTextPreset
        customTextColor = settings.keyboardTextColor
        ink.typeface = fontTypeface
        ink.isFakeBoldText = fontWeight.weight >= 600
    }

    fun setKeySurface(alpha: Float, frosted: Boolean) {
        keyBackgroundAlpha = alpha.coerceIn(0f, 1f)
        keyBackgroundFrosted = frosted
    }

    fun setMarqueeEnabled(enabled: Boolean) { marqueeEnabled = enabled }

    fun setKeyVisualStyle(style: Int) { keyVisualStyle = style.coerceIn(0, 4) }
    fun setCartoonTheme(theme: Int) { cartoonTheme = theme.coerceIn(0, 9) }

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
        edgeGlowEnabled = edgeGlow
        threeDimensionalEnabled = threeDimensional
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
        fill.shader = null
        fill.style = Paint.Style.FILL
        fill.color = 0x66000000
        fill.setShadowLayer(4.5f * density, 0f, 2.5f * density, 0x66000000)
        canvas.drawRoundRect(RectF(bounds.left, bounds.top + 2.5f * density, bounds.right, bounds.bottom + 2.5f * density),
            metrics.radius + density, metrics.radius + density, fill)
        fill.clearShadowLayer()
    }

    fun drawKey(canvas: Canvas, slot: KeySlot, down: Boolean, pressGlowAlpha: Int = 0, pressGlowColor: Int = palette.brand) {
        val key = slot.key
        val bounds = slot.bounds
        val brand = key is Key.Enter
        val baseFill = keyFillColor(key, down, brand)
        if (floatingKeysEnabled) drawFloatingKeyShadow(canvas, bounds)
        if (threeDimensionalEnabled) drawKeyDepth(canvas, bounds)
        drawPlate(canvas, bounds, if (customBackgroundColor != 0) customBackgroundColor else baseFill, key.hashCode())
        drawKeyBackgroundImage(canvas, bounds)
        if (keyVisualStyle == 1) drawCartoonDetails(canvas, bounds, key.hashCode(), down)
        if (keyHighlightEnabled) drawKeyHighlight(canvas, bounds)
        if (pressGlowAlpha > 0) drawInternalPressGlow(canvas, bounds, pressGlowAlpha, pressGlowColor)
        if (customBorderColor != 0) {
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
        if (threeDimensionalEnabled) drawKey3dHighlight(canvas, bounds)
        if (edgeGlowEnabled) drawKeyEdgeGlow(canvas, bounds)
        if (marqueeEnabled && key is Key.Letter) key.label.firstOrNull()?.let { drawLetterMarquee(canvas, bounds, it) }
        if (brand && down) {
            fill.color = PRESSED_BRAND_SHADE
            canvas.drawRoundRect(bounds, metrics.radius, metrics.radius, fill)
        }

        // 锁定大写：在亮着的底色上再加右上角一个品牌色小点，和「只大写一次」分开
        if (shift == ShiftState.LOCKED && (key == Key.Shift || (key as? Key.Letter)?.flickShift == true)) {
            fill.color = if (keySkin == Settings.KeySkin.ORIGINAL) palette.brand else keySkin.pressed
            canvas.drawCircle(bounds.right - LOCK_DOT_INSET_DP * density, bounds.top + LOCK_DOT_INSET_DP * density, LOCK_DOT_DP * density, fill)
        }

        // 角标先画会把 ink 换成浅色，正文的颜色另存一份
        val labelColor = if (brand) {
            if (keySkin == Settings.KeySkin.ORIGINAL) palette.onBrand else keySkin.foreground
        } else {
            customTextColor.takeIf { it != 0 } ?: if (keySkin == Settings.KeySkin.ORIGINAL) palette.text else keySkin.foreground
        }
        ink.color = labelColor
        val label = label(key)
        when {
            key is Key.Space ->
                KeyIcons.drawMicrophone(canvas, bounds.centerX(), bounds.centerY() - 1f * density, 20f * density, ink)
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
                text(canvas, label, size, if (key is Key.Space) secondaryColor else labelColor, bounds.centerX(), bounds.centerY() - if (key is Key.Space) 4f * density else 0f)
            }
        }


    }

    /** 手势提示直接显示在键帽内：上滑靠上、下滑靠下；优先完整文字，确实放不下才换语义图标。 */
    /** 立体键帽底部加深阴影，模拟独立悬浮的键帽厚度。 */
    private fun drawKeyDepth(canvas: Canvas, bounds: RectF) {
        fill.shader = null
        fill.style = Paint.Style.FILL
        val offset = 2.8f * density
        val depth = RectF(bounds.left, bounds.top + offset, bounds.right, bounds.bottom + offset)
        fill.color = Color.BLACK
        fill.setShadowLayer(2.6f * density, 0f, 1.2f * density, withAlpha(Color.BLACK, 0x72))
        canvas.drawRoundRect(depth, metrics.radius + 1.2f * density, metrics.radius + 1.2f * density, fill)
        fill.clearShadowLayer()
        fill.shader = LinearGradient(
            depth.left, depth.top, depth.left, depth.bottom,
            intArrayOf(0xFF626873.toInt(), 0xFF3A404A.toInt(), 0xFF20242B.toInt()),
            floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(depth, metrics.radius + 1.2f * density, metrics.radius + 1.2f * density, fill)
        fill.shader = null
        fill.color = withAlpha(Color.BLACK, 0x68)
        canvas.drawLine(depth.left + metrics.radius, depth.bottom - 0.8f * density,
            depth.right - metrics.radius, depth.bottom - 0.8f * density, fill)
    }

    /** 更明显的顶面倒角：上沿亮边、侧边反光、下沿深色压边形成独立键帽的立体层次。 */
    private fun drawKey3dHighlight(canvas: Canvas, bounds: RectF) {
        fill.shader = null
        fill.style = Paint.Style.STROKE
        val inset = 1.15f * density
        val inner = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        fill.strokeWidth = 0.8f * density
        fill.color = withAlpha(Color.WHITE, 0x88)
        canvas.drawRoundRect(inner, (metrics.radius - inset).coerceAtLeast(1f), (metrics.radius - inset).coerceAtLeast(1f), fill)
        fill.strokeWidth = 0.7f * density
        fill.color = withAlpha(Color.WHITE, 0x48)
        canvas.drawLine(bounds.left + metrics.radius, bounds.top + 1.4f * density,
            bounds.right - metrics.radius, bounds.top + 1.4f * density, fill)
        fill.color = withAlpha(Color.BLACK, 0x68)
        fill.strokeWidth = 0.9f * density
        canvas.drawLine(bounds.left + metrics.radius * 0.7f, bounds.bottom - 1.2f * density,
            bounds.right - metrics.radius * 0.7f, bounds.bottom - 1.2f * density, fill)
        fill.style = Paint.Style.FILL
    }

    /** Draw the halo with its own paint so it can never change the alpha/shader of rainbow keycaps. */
    private fun drawKeyEdgeGlow(canvas: Canvas, bounds: RectF) {
        val color = if (customBorderColor != 0) customBorderColor else palette.brand
        val inset = 0.9f * density
        val outline = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        val radius = (metrics.radius - inset).coerceAtLeast(1f)
        edgeGlowPaint.reset()
        edgeGlowPaint.isAntiAlias = true
        edgeGlowPaint.style = Paint.Style.STROKE
        edgeGlowPaint.strokeJoin = Paint.Join.ROUND
        edgeGlowPaint.strokeWidth = 1.1f * density
        edgeGlowPaint.color = withAlpha(color, 0xC0)
        // Broad low-opacity blur outside the edge, followed by a crisp colored rim.
        edgeGlowPaint.setShadowLayer(5.0f * density, 0f, 0f, withAlpha(color, 0xA0))
        if (keyVisualStyle == 1) canvas.drawPath(cartoonKeycapPath(bounds, cartoonTheme), edgeGlowPaint)
        else canvas.drawRoundRect(outline, radius, radius, edgeGlowPaint)
        edgeGlowPaint.clearShadowLayer()
        edgeGlowPaint.strokeWidth = 0.7f * density
        edgeGlowPaint.color = withAlpha(Color.WHITE, 0x55)
        if (keyVisualStyle == 1) canvas.drawPath(cartoonKeycapPath(bounds, cartoonTheme), edgeGlowPaint)
        else canvas.drawRoundRect(outline, radius, radius, edgeGlowPaint)
    }

    /** Build a distinct, non-square character silhouette while keeping the legend area readable. */
    private fun cartoonKeycapPath(bounds: RectF, theme: Int): Path {
        val p = Path()
        val w = bounds.width()
        val h = bounds.height()
        val d = density
        val topBody = bounds.top + h * 0.12f
        val body = RectF(bounds.left + w * 0.035f, topBody, bounds.right - w * 0.035f, bounds.bottom)
        p.addRoundRect(body, w * 0.25f, w * 0.25f, Path.Direction.CW)
        fun triangle(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            p.moveTo(x1, y1); p.lineTo(x2, y2); p.lineTo(x3, y3); p.close()
        }
        when (theme) {
            0, 1 -> { // cat / corgi ears
                triangle(bounds.left+w*.10f, topBody+h*.13f, bounds.left+w*.17f, bounds.top, bounds.left+w*.39f, topBody+h*.12f)
                triangle(bounds.right-w*.10f, topBody+h*.13f, bounds.right-w*.17f, bounds.top, bounds.right-w*.39f, topBody+h*.12f)
            }
            2, 5 -> { // panda / bear round ears
                p.addCircle(bounds.left+w*.20f, topBody+h*.03f, w*.16f, Path.Direction.CW)
                p.addCircle(bounds.right-w*.20f, topBody+h*.03f, w*.16f, Path.Direction.CW)
            }
            3 -> { // penguin: wider oval head cap
                p.addOval(RectF(bounds.left+w*.17f, bounds.top, bounds.right-w*.17f, topBody+h*.32f), Path.Direction.CW)
            }
            4 -> { // rabbit long ears
                p.addRoundRect(RectF(bounds.left+w*.17f,bounds.top,bounds.left+w*.34f,topBody+h*.22f),w*.09f,w*.09f,Path.Direction.CW)
                p.addRoundRect(RectF(bounds.right-w*.34f,bounds.top,bounds.right-w*.17f,topBody+h*.22f),w*.09f,w*.09f,Path.Direction.CW)
            }
            6 -> { // astronaut helmet
                p.addRoundRect(RectF(bounds.left+w*.12f,bounds.top+h*.015f,bounds.right-w*.12f,topBody+h*.24f),w*.24f,w*.24f,Path.Direction.CW)
            }
            7 -> { // wizard hat
                triangle(bounds.left+w*.18f,topBody+h*.18f,bounds.centerX(),bounds.top-h*.015f,bounds.right-w*.18f,topBody+h*.18f)
            }
            8 -> { // dinosaur dorsal spikes
                for (i in 0..3) {
                    val x = bounds.left+w*(.25f+i*.16f)
                    triangle(x-w*.07f,topBody+h*.13f,x+w*.01f,bounds.top+h*.015f,x+w*.09f,topBody+h*.13f)
                }
            }
            9 -> { // robot antenna and side pods
                p.addRoundRect(RectF(bounds.centerX()-d,bounds.top,bounds.centerX()+d,topBody+h*.1f),d,d,Path.Direction.CW)
                p.addCircle(bounds.centerX(),bounds.top,d*1.6f,Path.Direction.CW)
                p.addRoundRect(RectF(bounds.left,topBody+h*.24f,bounds.left+w*.12f,bounds.bottom-h*.18f),d,d,Path.Direction.CW)
                p.addRoundRect(RectF(bounds.right-w*.12f,topBody+h*.24f,bounds.right,bounds.bottom-h*.18f),d,d,Path.Direction.CW)
            }
        }
        return p
    }

    /** Character facial details sit in the upper third; the key legend remains unobstructed below. */
    private fun drawCartoonDetails(canvas: Canvas, bounds: RectF, seed: Int, pressed: Boolean) {
        val d = density
        val w = bounds.width()
        val h = bounds.height()
        val theme = cartoonTheme
        cartoonPaint.reset()
        cartoonPaint.isAntiAlias = true
        cartoonPaint.style = Paint.Style.FILL
        val eyeY = bounds.top + h * 0.29f
        val eyeR = (w * 0.035f).coerceIn(0.75f*d, 1.55f*d)
        val eyeColor = 0xFF242A35.toInt()
        cartoonPaint.color = eyeColor
        if (pressed) {
            cartoonPaint.style = Paint.Style.STROKE
            cartoonPaint.strokeWidth = 1.0f*d
            cartoonPaint.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(bounds.centerX()-w*.19f,eyeY,bounds.centerX()-w*.10f,eyeY-h*.015f,cartoonPaint)
            canvas.drawLine(bounds.centerX()+w*.10f,eyeY-h*.015f,bounds.centerX()+w*.19f,eyeY,cartoonPaint)
            cartoonPaint.style = Paint.Style.FILL
        } else {
            canvas.drawCircle(bounds.centerX()-w*.14f,eyeY,eyeR,cartoonPaint)
            canvas.drawCircle(bounds.centerX()+w*.14f,eyeY,eyeR,cartoonPaint)
            cartoonPaint.color = Color.WHITE
            canvas.drawCircle(bounds.centerX()-w*.15f,eyeY-eyeR*.25f,eyeR*.32f,cartoonPaint)
            canvas.drawCircle(bounds.centerX()+w*.13f,eyeY-eyeR*.25f,eyeR*.32f,cartoonPaint)
        }
        cartoonPaint.color = 0xFFFF91A8.toInt()
        canvas.drawOval(RectF(bounds.centerX()-w*.29f,bounds.top+h*.37f,bounds.centerX()-w*.18f,bounds.top+h*.44f),cartoonPaint)
        canvas.drawOval(RectF(bounds.centerX()+w*.18f,bounds.top+h*.37f,bounds.centerX()+w*.29f,bounds.top+h*.44f),cartoonPaint)
        cartoonPaint.color = 0xFF754A52.toInt()
        cartoonPaint.style = Paint.Style.STROKE
        cartoonPaint.strokeWidth = 0.8f*d
        cartoonPaint.strokeCap = Paint.Cap.ROUND
        val mouth = Path().apply {
            moveTo(bounds.centerX()-w*.055f,bounds.top+h*.39f)
            quadTo(bounds.centerX(),bounds.top+h*(if (pressed) .45f else .43f),bounds.centerX()+w*.055f,bounds.top+h*.39f)
        }
        canvas.drawPath(mouth,cartoonPaint)
        cartoonPaint.style = Paint.Style.FILL
        // Theme-specific accents make the selected character recognizable at a glance.
        cartoonPaint.color = when(theme) { 0 -> 0xFFFFC2D4.toInt(); 1 -> 0xFFB97845.toInt(); 2 -> 0xFF20242B.toInt(); 3 -> 0xFFFF9A32.toInt(); 4 -> 0xFFFFB7D5.toInt(); 5 -> 0xFF9B6544.toInt(); 6 -> 0xFF7DD8FF.toInt(); 7 -> 0xFFB98CFF.toInt(); 8 -> 0xFF70C77B.toInt(); else -> 0xFF58D6E8.toInt() }
        when(theme) {
            0,1,4,5 -> {
                // Ear inserts / fur tufts
                canvas.drawCircle(bounds.left+w*.20f,bounds.top+h*.12f,w*.045f,cartoonPaint)
                canvas.drawCircle(bounds.right-w*.20f,bounds.top+h*.12f,w*.045f,cartoonPaint)
            }
            2 -> {
                canvas.drawCircle(bounds.left+w*.20f,bounds.top+h*.12f,w*.07f,cartoonPaint)
                canvas.drawCircle(bounds.right-w*.20f,bounds.top+h*.12f,w*.07f,cartoonPaint)
            }
            3 -> {
                val beak=Path().apply { moveTo(bounds.centerX()-w*.045f,bounds.top+h*.34f); lineTo(bounds.centerX()+w*.045f,bounds.top+h*.34f); lineTo(bounds.centerX(),bounds.top+h*.40f); close() }
                canvas.drawPath(beak,cartoonPaint)
            }
            6 -> {
                cartoonPaint.style=Paint.Style.STROKE; cartoonPaint.strokeWidth=1.2f*d
                canvas.drawArc(RectF(bounds.left+w*.12f,bounds.top+h*.05f,bounds.right-w*.12f,bounds.top+h*.55f),190f,160f,false,cartoonPaint)
                cartoonPaint.style=Paint.Style.FILL
            }
            7 -> {
                val star=Path().apply { moveTo(bounds.centerX(),bounds.top+h*.015f); lineTo(bounds.centerX()+w*.035f,bounds.top+h*.09f); lineTo(bounds.centerX()+w*.10f,bounds.top+h*.10f); lineTo(bounds.centerX()+w*.045f,bounds.top+h*.15f); lineTo(bounds.centerX()+w*.06f,bounds.top+h*.22f); lineTo(bounds.centerX(),bounds.top+h*.17f); lineTo(bounds.centerX()-w*.06f,bounds.top+h*.22f); lineTo(bounds.centerX()-w*.045f,bounds.top+h*.15f); lineTo(bounds.centerX()-w*.10f,bounds.top+h*.10f); lineTo(bounds.centerX()-w*.035f,bounds.top+h*.09f); close() }
                canvas.drawPath(star,cartoonPaint)
            }
            8 -> for(i in 0..2) canvas.drawCircle(bounds.left+w*(.36f+i*.14f),bounds.top+h*.12f,w*.035f,cartoonPaint)
            9 -> {
                canvas.drawRoundRect(RectF(bounds.centerX()-w*.08f,bounds.top+h*.09f,bounds.centerX()+w*.08f,bounds.top+h*.17f),d,d,cartoonPaint)
                cartoonPaint.color=0xFF72FFB1.toInt()
                canvas.drawCircle(bounds.centerX(),bounds.top+h*.13f,w*.025f,cartoonPaint)
            }
        }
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
        val arrow = if (upward) "↑" else "↓"
        val fullText = "$arrow$label"
        val useText = ink.measureText(fullText) <= maxLabelWidth
        val symbolText = "$arrow${gestureHintSymbol(label, upward)}"
        val shown = when {
            punctuationOnly -> label
            useText -> fullText
            ink.measureText(symbolText) <= maxLabelWidth -> symbolText
            else -> arrow
        }
        ink.textSize = if (punctuationOnly) {
            val targetSize = 21f * textScale * scaledDensity
            val measured = ink.measureText(label).coerceAtLeast(1f)
            minOf(targetSize, targetSize * maxLabelWidth / measured)
        } else (if (useText) 8.5f else 11f) * scaledDensity
        // 句号提示单独按真实字形墨迹中心校正，修正中文字体不对称 side-bearing。
        val drawX = if (punctuationOnly) {
            ink.getTextBounds(shown, 0, shown.length, glyphBounds)
            x + ink.measureText(shown) / 2f - (glyphBounds.left + glyphBounds.right) / 2f
        } else x
        // 只有完整动作文字超出键帽可用宽度时才退化为图标。
        ink.color = if (onBrand) labelColorForBrand() else secondaryColor
        ink.clearShadowLayer()
        canvas.drawText(shown, drawX, baseline, ink)
        ink.textAlign = Paint.Align.CENTER
    }

    private fun gestureHintSymbol(label: String, upward: Boolean): String = when (label) {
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
        else -> if (upward) "↑" else "↓"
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
        fill.color = palette.functionalKey
        canvas.drawRoundRect(side.bounds, metrics.radius, metrics.radius, fill)
        canvas.save()
        canvas.clipRect(side.bounds)
        side.visibleItems { item, cy -> text(canvas, item, 17f, palette.text, side.bounds.centerX(), cy) }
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
        get() = if (customTextColor != 0) {
            (customTextColor and 0x00FFFFFF) or 0xB0000000.toInt()
        } else if (keySkin == Settings.KeySkin.ORIGINAL) palette.gloss else keySkin.secondary

    private fun labelColorForBrand(): Int =
        if (keySkin == Settings.KeySkin.ORIGINAL) palette.onBrand else keySkin.foreground

    /** 带底影与顶部柔和高光的圆角键帽；不改变原有按键形状。 */
    private fun drawPlate(canvas: Canvas, bounds: RectF, color: Int, styleSeed: Int) {
        if (keyVisualStyle != 0) { drawStyledPlate(canvas, bounds, color, styleSeed); return }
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

    private fun drawStyledPlate(canvas: Canvas, bounds: RectF, color: Int, seed: Int) {
        fill.shader = null
        fill.style = Paint.Style.FILL
        val radius = metrics.radius
        when (keyVisualStyle) {
            1 -> {
                val shape = cartoonKeycapPath(bounds, cartoonTheme)
                cartoonPaint.reset()
                cartoonPaint.isAntiAlias = true
                cartoonPaint.style = Paint.Style.FILL
                cartoonPaint.color = scaleAlpha(darken(color, 0.62f), keyBackgroundAlpha)
                cartoonPaint.setShadowLayer(2.4f*density,0f,2f*density,scaleAlpha(Color.BLACK,0.34f*keyBackgroundAlpha))
                canvas.drawPath(shape,cartoonPaint)
                cartoonPaint.clearShadowLayer()
                cartoonPaint.shader = LinearGradient(bounds.left,bounds.top,bounds.left,bounds.bottom,
                    scaleSurfaceAlpha(lighten(color,1.22f),keyBackgroundAlpha),
                    scaleSurfaceAlpha(darken(color,0.88f),keyBackgroundAlpha),Shader.TileMode.CLAMP)
                canvas.drawPath(shape,cartoonPaint)
                cartoonPaint.shader = null
                cartoonPaint.style = Paint.Style.STROKE
                cartoonPaint.strokeWidth = 1.65f*density
                cartoonPaint.color = scaleAlpha(Color.WHITE, keyBackgroundAlpha)
                canvas.drawPath(shape,cartoonPaint)
                cartoonPaint.style = Paint.Style.FILL
            }
            2 -> {
                val hue = Math.floorMod(seed, 360).toFloat()
                val top = Color.HSVToColor(floatArrayOf(hue, 0.72f, 1f))
                val bottom = Color.HSVToColor(floatArrayOf((hue + 24f) % 360f, 0.88f, 0.78f))
                fill.shader = LinearGradient(bounds.left, bounds.top, bounds.right, bounds.bottom,
                    scaleSurfaceAlpha(top, keyBackgroundAlpha), scaleSurfaceAlpha(bottom, keyBackgroundAlpha), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.shader = null
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = density
                fill.color = scaleAlpha(Color.WHITE, keyBackgroundAlpha * 0.8f)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.style = Paint.Style.FILL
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
                fill.color = scaleSurfaceAlpha(base, keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = density * 0.8f
                fill.color = scaleAlpha(Color.WHITE, 0.3f * keyBackgroundAlpha)
                canvas.drawRoundRect(bounds, radius, radius, fill)
                fill.style = Paint.Style.FILL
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
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = density * 0.8f
                fill.color = scaleAlpha(0xFF17212B.toInt(), keyBackgroundAlpha)
                canvas.drawRoundRect(face, radius - inset, radius - inset, fill)
                fill.style = Paint.Style.FILL
                fill.color = scaleAlpha(Color.WHITE, keyBackgroundAlpha * 0.55f)
                canvas.drawLine(face.left + 3f * density, face.top + density, face.right - 3f * density, face.top + density, fill)
            }
        }
        if (keyBackgroundFrosted) {
            fill.shader = null
            fill.style = Paint.Style.FILL
            fill.color = scaleAlpha(0x50FFFFFF, keyBackgroundAlpha)
            canvas.drawRoundRect(bounds, radius, radius, fill)
        }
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
            Settings.TextEffectPreset.BOLD_DEPTH -> {
                ink.isFakeBoldText = true
                ink.setShadowLayer(1.2f * density, 0f, 1f * density, 0x66000000)
                canvas.drawText(value, drawX, baseline, ink)
            }
            Settings.TextEffectPreset.SOFT_GLOW -> {
                ink.setShadowLayer(5f * density, 0f, 0f, color)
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
                ink.setShadowLayer(1f * density, 0.8f * density, 1f * density, 0x88000000)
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
