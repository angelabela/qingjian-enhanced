package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.RectF
import android.text.TextUtils
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.text.TextPaint
import app.qingjian.inputmethod.settings.Settings

/**
 * 候选栏文字样式引擎。
 *
 * 五种语义角色各自持有独立配置：首选词、普通候选、拼音、释义、选中候选。
 * Rust 只提供字符串、布局矩形和命中区域；所有文字样式由 Android Canvas 在此处绘制。
 * 后续设置页只需生成 Config，不需要修改 Rust/JNI 或候选布局。
 */
class CandidateTextStyleEngine(
    private val density: Float,
    private var baseTextSize: Float,
    private val defaultColor: Int,
    private var defaultWeight: Settings.FontWeight,
    var config: Config = Config.defaults(defaultColor, defaultWeight),
    /** 拼音字号独立于候选字号；候选字号滑块和输入长度变化都不能改变它。 */
    private val preeditBaseTextSize: Float = baseTextSize,
) {
    enum class Role { FIRST_CANDIDATE, CANDIDATE, PREEDIT, GLOSS, SELECTED, EMOJI }

    data class Style(
        val color: Int,
        val sizeScale: Float = 1f,
        val weight: Int = 400,
        val typefaceFamily: String = "sans-serif",
        val strokeColor: Int? = null,
        val strokeWidthDp: Float = 0f,
        val shadowColor: Int? = null,
        val shadowRadiusDp: Float = 0f,
        val shadowDxDp: Float = 0f,
        val shadowDyDp: Float = 0f,
        val alpha: Int = 255,
    )

    data class Config(
        val firstCandidate: Style,
        val candidate: Style,
        val preedit: Style,
        val gloss: Style,
        val selected: Style,
        val preset: Settings.TextEffectPreset = Settings.TextEffectPreset.STANDARD,
    ) {
        fun style(role: Role): Style = when (role) {
            Role.FIRST_CANDIDATE -> firstCandidate
            Role.CANDIDATE -> candidate
            Role.PREEDIT -> preedit
            Role.GLOSS -> gloss
            Role.SELECTED -> selected
            Role.EMOJI -> candidate
        }

        companion object {
            fun defaults(
                color: Int,
                weight: Settings.FontWeight,
                family: Settings.FontFamily = Settings.FontFamily.DEFAULT,
            ) = Config(
                firstCandidate = Style(color, 1f, weight.weight, family.family),
                candidate = Style(color, 1f, weight.weight, family.family),
                preedit = Style(color, 0.92f, 400, typefaceFamily = family.family),
                gloss = Style(color, 0.62f, 400, typefaceFamily = family.family),
                selected = Style(color, 1.08f, maxOf(600, weight.weight), family.family),
            )

            fun forPreset(
                color: Int,
                weight: Settings.FontWeight,
                preset: Settings.TextEffectPreset,
                family: Settings.FontFamily = Settings.FontFamily.DEFAULT,
                familyOverride: String? = null,
            ): Config {
                val resolvedFamily = familyOverride?.takeIf { it.isNotBlank() } ?: family.family
                val base = defaults(color, weight, family).let { config ->
                    config.copy(
                        firstCandidate = config.firstCandidate.copy(typefaceFamily = resolvedFamily),
                        candidate = config.candidate.copy(typefaceFamily = resolvedFamily),
                        preedit = config.preedit.copy(typefaceFamily = resolvedFamily),
                        gloss = config.gloss.copy(typefaceFamily = resolvedFamily),
                        selected = config.selected.copy(typefaceFamily = resolvedFamily),
                    )
                }
                fun styled(style: Style): Style = when (preset) {
                    Settings.TextEffectPreset.STANDARD -> style
                    Settings.TextEffectPreset.BOLD_DEPTH -> style.copy(
                        sizeScale = style.sizeScale * 1.04f, weight = maxOf(700, style.weight),
                        shadowColor = 0x66000000, shadowRadiusDp = 1.2f, shadowDyDp = 1f,
                    )
                    Settings.TextEffectPreset.SOFT_GLOW -> style.copy(
                        shadowColor = (color and 0x00FFFFFF) or (0x70 shl 24),
                        shadowRadiusDp = 2.4f, shadowDxDp = 0f, shadowDyDp = 0f,
                    )
                    Settings.TextEffectPreset.NEON_OUTLINE -> style.copy(
                        strokeColor = color, strokeWidthDp = 1.05f,
                        shadowColor = (color and 0x00FFFFFF) or (0x40 shl 24), shadowRadiusDp = 1.4f,
                    )
                    Settings.TextEffectPreset.CONTRAST_OUTLINE -> style.copy(
                        strokeColor = android.graphics.Color.WHITE,
                        strokeWidthDp = 2.0f,
                    )
                    Settings.TextEffectPreset.SOFT_SHADOW -> style.copy(
                        shadowColor = 0x55000000, shadowRadiusDp = 1.6f, shadowDxDp = 0.3f, shadowDyDp = 1.1f,
                    )
                    Settings.TextEffectPreset.DOUBLE_OUTLINE -> style.copy(
                        strokeColor = android.graphics.Color.BLACK, strokeWidthDp = 2.2f,
                    )
                    Settings.TextEffectPreset.UNDERLINE_ACCENT -> style
                    Settings.TextEffectPreset.EMBOSS -> style
                    Settings.TextEffectPreset.RAINBOW_FLOW -> style.copy(weight = maxOf(500, style.weight))
                    Settings.TextEffectPreset.CHROMA_SPLIT -> style.copy(weight = maxOf(500, style.weight))
                    Settings.TextEffectPreset.GOLD_LUXE -> style.copy(
                        strokeColor = color, strokeWidthDp = 1.25f,
                        shadowColor = (color and 0x00FFFFFF) or (0x44 shl 24),
                        shadowRadiusDp = 1.5f, shadowDyDp = 0.5f,
                    )
                    Settings.TextEffectPreset.AURORA_GLOW -> style.copy(
                        shadowColor = (color and 0x00FFFFFF) or (0x55 shl 24),
                        shadowRadiusDp = 2.6f,
                    )
                    Settings.TextEffectPreset.CRYSTAL_EDGE -> style.copy(
                        strokeColor = android.graphics.Color.WHITE, strokeWidthDp = 2.0f,
                    )
                    Settings.TextEffectPreset.REFLECTION -> style
                }
                return Config(styled(base.firstCandidate), styled(base.candidate),
                    // 拼音保持常规字重，不跟随候选字的粗体预设一起加粗。
                    styled(base.preedit).copy(weight = 400, typefaceFamily = resolvedFamily),
                    styled(base.gloss), styled(base.selected), preset)
            }
        }
    }

    private var adaptiveTextColor: Int? = null
    private var transitionAlpha: Int = 255

    /** 候选文字淡入透明度；不影响候选格背景与分隔线。 */
    fun setTransitionAlpha(alpha: Int) {
        transitionAlpha = alpha.coerceIn(0, 255)
    }

    /** Replace all role paints in place so an open panel and candidate strip keep identity/focus. */
    fun updateConfig(next: Config, nextBaseTextSize: Float? = null, nextDefaultWeight: Settings.FontWeight? = null) {
        config = next
        if (nextBaseTextSize != null) baseTextSize = nextBaseTextSize.coerceAtLeast(1f)
        if (nextDefaultWeight != null) defaultWeight = nextDefaultWeight
        paints.forEach { (role, paint) ->
            applyStyle(role, paint, next.style(role))
            adaptiveTextColor?.let { paint.color = it }
        }
    }
    private val paints = Role.entries.associateWith { role ->
        TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { applyStyle(role, this, config.style(role)) }
    }
    private val clearPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.TRANSPARENT
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    private val reflectionMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }

    /**
     * Draw into a bounded offscreen layer, mirror the glyph, then apply the fade in
     * untransformed strip coordinates. This avoids shader/local-matrix inversion
     * changing the fade direction when the canvas is flipped.
     */
    private fun drawReflection(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        source: Paint,
        clipBottom: Float,
        left: Float,
        right: Float,
    ) {
        val metrics = source.fontMetrics
        val axis = baseline + metrics.descent + 0.35f * density
        val available = (clipBottom - axis).coerceAtLeast(0f)
        if (available <= 1f) return
        val reflectionExtent = (metrics.descent - metrics.ascent + density).coerceAtLeast(1f)
        val scaleY = minOf(0.8f, available / reflectionExtent)
        val reflectionBottom = minOf(clipBottom, axis + reflectionExtent * scaleY)
        if (reflectionBottom <= axis + 1f) return

        val layerBounds = RectF(left, axis, right, reflectionBottom)
        val layer = canvas.saveLayer(layerBounds, null)
        canvas.clipRect(layerBounds)
        val reflected = TextPaint(source).apply {
            shader = null
            clearShadowLayer()
            maskFilter = null
            style = Paint.Style.FILL
        }
        // Reflection is split into three horizontal bands: the farther band is
        // progressively softer, while the existing DST_IN mask fades it to zero.
        val band1 = axis + (reflectionBottom - axis) * 0.34f
        val band2 = axis + (reflectionBottom - axis) * 0.68f
        val bands = arrayOf(
            Triple(axis, band1, 0.35f * density),
            Triple(band1, band2, 1.0f * density),
            Triple(band2, reflectionBottom, 2.0f * density),
        )
        bands.forEach { (top, bottom, blur) ->
            val pass = canvas.save()
            canvas.clipRect(left, top, right, bottom)
            reflected.maskFilter = BlurMaskFilter(blur.coerceAtLeast(0.1f), BlurMaskFilter.Blur.NORMAL)
            canvas.scale(1f, -scaleY, x, axis)
            canvas.drawText(text, x, baseline, reflected)
            canvas.restoreToCount(pass)
        }
        reflected.maskFilter = null

        reflectionMaskPaint.shader = android.graphics.LinearGradient(
            0f, axis, 0f, reflectionBottom,
            intArrayOf(
                (0x72 shl 24) or (source.color and 0x00FFFFFF),
                0x00000000,
            ),
            floatArrayOf(0f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
        canvas.drawRect(layerBounds, reflectionMaskPaint)
        reflectionMaskPaint.shader = null
        canvas.restoreToCount(layer)
    }

    private fun applyStyle(role: Role, paint: TextPaint, style: Style) {
        paint.color = style.color
        // 绘制坐标统一使用候选格中心；测量与绘制必须共享同一对齐方式。
        paint.textAlign = Paint.Align.CENTER
        paint.alpha = style.alpha.coerceIn(0, 255)
        val roleBaseSize = if (role == Role.PREEDIT) preeditBaseTextSize else baseTextSize
        paint.textSize = roleBaseSize * style.sizeScale.coerceIn(0.5f, 2.5f)
        paint.typeface = if (style.typefaceFamily.startsWith("/")) {\n            runCatching { android.graphics.Typeface.createFromFile(style.typefaceFamily) }.getOrElse {\n                android.graphics.Typeface.create("sans-serif", if (style.weight >= 600) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)\n            }\n        } else android.graphics.Typeface.create(style.typefaceFamily, if (style.weight >= 600) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        paint.isFakeBoldText = style.weight >= 600
        paint.style = Paint.Style.FILL
        paint.clearShadowLayer()
        style.shadowColor?.takeIf { style.shadowRadiusDp > 0f }?.let {
            paint.setShadowLayer(style.shadowRadiusDp * density, style.shadowDxDp * density, style.shadowDyDp * density, it)
        }
    }

    fun setAdaptiveTextColor(color: Int?) {
        adaptiveTextColor = color
        paints.forEach { (role, paint) -> paint.color = color ?: config.style(role).color }
    }

    fun paint(role: Role): TextPaint = paints.getValue(role)

    private fun shiftTone(color: Int, hueDelta: Float, sat: Float, value: Float, alpha: Int = 0xFF): Int {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + hueDelta + 360f) % 360f
        hsv[1] = sat.coerceIn(0f, 1f)
        hsv[2] = value.coerceIn(0f, 1f)
        return android.graphics.Color.HSVToColor(alpha, hsv)
    }

    private fun rainbowStops(base: Int): IntArray = intArrayOf(
        shiftTone(base, -48f, 0.88f, 1f),
        shiftTone(base, -18f, 0.80f, 1f),
        base or (0xFF shl 24),
        shiftTone(base, 28f, 0.82f, 1f),
        shiftTone(base, 56f, 0.90f, 1f),
    )

    private fun goldStops(base: Int): IntArray {
        val lum = relativeLuminance(base)
        return if (lum > 0.55f) intArrayOf(
            shiftTone(base, 8f, 0.25f, 1f),
            shiftTone(base, 18f, 0.55f, 0.92f),
            shiftTone(base, 12f, 0.35f, 1f),
        ) else intArrayOf(
            shiftTone(base, 22f, 0.45f, 0.95f),
            shiftTone(base, 32f, 0.70f, 0.78f),
            shiftTone(base, 18f, 0.50f, 0.98f),
        )
    }

    private fun relativeLuminance(color: Int): Float {
        fun channel(value: Int): Float {
            val c = value / 255f
            return if (c <= 0.04045f) c / 12.92f else Math.pow(((c + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
        }
        return 0.2126f * channel(android.graphics.Color.red(color)) +
            0.7152f * channel(android.graphics.Color.green(color)) +
            0.0722f * channel(android.graphics.Color.blue(color))
    }

    /** 清除旧位图字形并按指定角色重绘；调用方需在已绘制 Rust 位图的 saveLayer 内使用。 */
    fun drawReplacing(
        canvas: Canvas,
        text: String,
        rect: RectF,
        role: Role,
        eraseUnderlay: Boolean = true,
        alphaMultiplier: Int = 255,
        maxTextWidth: Float? = null,
        blurRadiusPx: Float = 0f,
        reflectionClipBottom: Float = rect.bottom,
    ) {
        if (text.isEmpty() || rect.isEmpty) return
        val paint = paint(role)
        val x = rect.centerX()
        val originalSize = paint.textSize
        val originalAlpha = paint.alpha
        val originalMaskFilter = paint.maskFilter
        paint.maskFilter = blurRadiusPx.takeIf { it > 0f }?.let { android.graphics.BlurMaskFilter(it, android.graphics.BlurMaskFilter.Blur.NORMAL) }
        paint.alpha = (originalAlpha * transitionAlpha * alphaMultiplier.coerceIn(0, 255) / 65_025).coerceIn(0, 255)
        // 候选正文：固定字号 + 尾部省略，避免长词/记忆词/常用语越长越小。
        // 拼音/释义等其它角色仍可按格宽、格高缩放。
        val availableWidth = minOf(
            (rect.width() - 2f * density).coerceAtLeast(1f),
            maxTextWidth?.takeIf { it > 0f } ?: Float.MAX_VALUE,
        )
        val availableHeight = (rect.height() - 2f * density + if (role == Role.PREEDIT) 6f * density else 0f)
            .coerceAtLeast(1f)
        val isCandidateRole = role == Role.FIRST_CANDIDATE || role == Role.CANDIDATE ||
            role == Role.SELECTED || role == Role.EMOJI

        val displayText: String
        val fitScale: Float
        if (isCandidateRole) {
            val measuredWidth = paint.measureText(text).coerceAtLeast(1f)
            val measuredHeight = (paint.descent() - paint.ascent()).coerceAtLeast(1f)
            val isMostlyLatin = text.all { it.code <= 0x7F } && text.any { it.isLetter() }
            if (isMostlyLatin) {
                // 英文优先保留完整单词，通过轻微缩字适配候选格，避免 hel… 这类假缩写。
                displayText = text
                fitScale = minOf(
                    1f,
                    availableWidth / measuredWidth,
                    availableHeight / measuredHeight,
                ).coerceAtLeast(0.72f)
            } else {
                val ellipsis = "…"
                if (measuredWidth <= availableWidth) {
                    displayText = text
                } else {
                    val ellipsisW = paint.measureText(ellipsis)
                    if (ellipsisW >= availableWidth) {
                        displayText = ellipsis
                    } else {
                        var lo = 0
                        var hi = text.length
                        while (lo < hi) {
                            val mid = (lo + hi + 1) / 2
                            if (paint.measureText(text, 0, mid) + ellipsisW <= availableWidth) lo = mid
                            else hi = mid - 1
                        }
                        displayText = if (lo <= 0) ellipsis else text.substring(0, lo) + ellipsis
                    }
                }
                // 中文等仍按原有策略：只允许因格高不足略缩，不因字数整体缩小。
                fitScale = minOf(1f, availableHeight / measuredHeight).coerceAtLeast(0.92f)
            }
        } else {
            displayText = text
            val measuredHeight = (paint.descent() - paint.ascent()).coerceAtLeast(1f)
            fitScale = minOf(
                1f,
                availableWidth / paint.measureText(displayText).coerceAtLeast(1f),
                availableHeight / measuredHeight,
            )
        }
        paint.textSize = originalSize * fitScale
        val displayWidth = paint.measureText(displayText)
        val style = config.style(role)
        // ShadowLayer 的颜色 alpha 在部分 Android GPU/硬件加速路径上不会随 Paint.alpha 同步淡出，
        // 会先于正文露出一排模糊字形。将阴影 alpha 绑定到当前候选实际显现 alpha，
        // 并在文字尚未进入可见阶段时关闭阴影，避免候选入场前出现黑色重影。
        val shadowColor = style.shadowColor
        if (shadowColor != null && style.shadowRadiusDp > 0f && paint.alpha >= 96) {
            val shadowAlpha = (android.graphics.Color.alpha(shadowColor) * paint.alpha / 255)
                .coerceIn(0, 255)
            val synchronizedShadow = (shadowColor and 0x00FFFFFF) or (shadowAlpha shl 24)
            paint.setShadowLayer(
                style.shadowRadiusDp * density,
                style.shadowDxDp * density,
                style.shadowDyDp * density,
                synchronizedShadow,
            )
        } else {
            paint.clearShadowLayer()
        }
        val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
        canvas.save()
        val clipRect = when {
            role == Role.PREEDIT ->
                // 保持每个字母的真实边界，不向左右扩展侵入相邻字母。
                RectF(rect.left, rect.top - 2f * density, rect.right, rect.bottom + 2f * density)
            config.preset == Settings.TextEffectPreset.REFLECTION && isCandidateRole ->
                // Only the reflection may use the strip's existing lower space; the bar itself is not resized.
                RectF(rect.left, rect.top, rect.right, maxOf(rect.bottom, reflectionClipBottom))
            else -> rect
        }
        canvas.clipRect(clipRect)
        // 仅拼音行仍保留 Rust 字形，需要擦除后覆盖；候选词和注释已在 Rust 主题层关闭文字绘制，
        // 不再用 CLEAR 擦背景，避免把高亮底色擦出透明洞。
        if (eraseUnderlay) {
            clearPaint.textSize = when (role) {
                Role.FIRST_CANDIDATE, Role.CANDIDATE, Role.SELECTED, Role.EMOJI -> baseTextSize * 0.95f
                // Rust strip_top 使用 annotation 字号（12dp × 1.25），约为基础候选字号的 0.75。
                Role.PREEDIT -> baseTextSize * 1.12f
                Role.GLOSS -> baseTextSize * 0.575f
            }
            clearPaint.textAlign = Paint.Align.CENTER
            clearPaint.typeface = android.graphics.Typeface.create(
                "sans-serif",
                if (defaultWeight.weight >= 600) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL,
            )
            clearPaint.isFakeBoldText = defaultWeight.weight >= 600
            clearPaint.style = Paint.Style.STROKE
            clearPaint.strokeWidth = 4f * density
            val eraseBaseline = rect.centerY() - (clearPaint.ascent() + clearPaint.descent()) / 2f
            canvas.drawText(text, x, eraseBaseline, clearPaint)
            clearPaint.style = Paint.Style.FILL
            canvas.drawText(text, x, eraseBaseline, clearPaint)
        }
        paint.shader = null
        if (paint.textSize > 0f) {
            val effectiveTextColor = adaptiveTextColor ?: style.color
            val strokeColor = when (config.preset) {
                Settings.TextEffectPreset.CONTRAST_OUTLINE ->
                    if (relativeLuminance(effectiveTextColor) > 0.5f) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                Settings.TextEffectPreset.NEON_OUTLINE -> {
                    // 霓虹描边使用与正文分离的互补色，避免同色描边与字形融为一体。
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(effectiveTextColor, hsv)
                    hsv[0] = (hsv[0] + 155f) % 360f
                    hsv[1] = 0.96f
                    hsv[2] = 1f
                    android.graphics.Color.HSVToColor(0xFF, hsv)
                }
                Settings.TextEffectPreset.GOLD_LUXE ->
                    shiftTone(effectiveTextColor, 12f, 0.55f, 0.32f)
                Settings.TextEffectPreset.CRYSTAL_EDGE ->
                    android.graphics.Color.WHITE
                else -> style.strokeColor
            }
            if (config.preset == Settings.TextEffectPreset.EMBOSS) {
                val embossAlpha = paint.alpha
                val shade = TextPaint(paint).apply {
                    shader = null
                    color = 0xFF20242A.toInt()
                    alpha = (embossAlpha * 105 / 255).coerceIn(0, 255)
                    clearShadowLayer()
                }
                val highlight = TextPaint(paint).apply {
                    shader = null
                    color = android.graphics.Color.WHITE
                    alpha = (embossAlpha * 115 / 255).coerceIn(0, 255)
                    clearShadowLayer()
                }
                canvas.drawText(displayText, x, baseline + density, shade)
                canvas.drawText(displayText, x, baseline - density, highlight)
            }
            if (config.preset == Settings.TextEffectPreset.DOUBLE_OUTLINE) {
                val lightEdge = if (relativeLuminance(effectiveTextColor) > 0.5f)
                    android.graphics.Color.WHITE else android.graphics.Color.BLACK
                val outer = TextPaint(paint).apply {
                    shader = null
                    color = if (relativeLuminance(effectiveTextColor) > 0.5f)
                        android.graphics.Color.BLACK else android.graphics.Color.WHITE
                    alpha = paint.alpha
                    this.style = Paint.Style.STROKE
                    strokeWidth = 2.35f * density
                    strokeJoin = Paint.Join.ROUND
                    clearShadowLayer()
                }
                canvas.drawText(displayText, x, baseline, outer)
                val inner = TextPaint(paint).apply {
                    shader = null
                    color = lightEdge
                    alpha = paint.alpha
                    this.style = Paint.Style.STROKE
                    strokeWidth = 0.85f * density
                    strokeJoin = Paint.Join.ROUND
                    clearShadowLayer()
                }
                canvas.drawText(displayText, x, baseline, inner)
            } else if (strokeColor != null) {
                // 描边透明度与正文同步；霓虹光晕降低强度和半径，避免字形发糊。
                val stroke = TextPaint(paint).apply {
                    shader = null
                    color = strokeColor
                    alpha = paint.alpha
                    this.style = Paint.Style.STROKE
                    strokeWidth = when (config.preset) {
                        Settings.TextEffectPreset.NEON_OUTLINE -> 1.15f * density
                        Settings.TextEffectPreset.CONTRAST_OUTLINE -> 2.1f * density
                        Settings.TextEffectPreset.GOLD_LUXE -> 1.25f * density
                        Settings.TextEffectPreset.CRYSTAL_EDGE -> 2.3f * density
                        else -> style.strokeWidthDp.coerceAtLeast(0f) * density
                    }
                    strokeJoin = Paint.Join.ROUND
                    strokeMiter = 2f
                    clearShadowLayer()
                    if (config.preset == Settings.TextEffectPreset.NEON_OUTLINE && paint.alpha >= 112) {
                        val glowAlpha = (0x66 * paint.alpha / 255).coerceIn(0, 0x66)
                        val boundedGlowAlpha = (0x55 * paint.alpha / 255).coerceIn(0, 0x55)
                        setShadowLayer(1.4f * density, 0f, 0f,
                            (strokeColor and 0x00FFFFFF) or (boundedGlowAlpha shl 24))
                    }
                }
                canvas.drawText(displayText, x, baseline, stroke)
            }
            when (config.preset) {
                Settings.TextEffectPreset.RAINBOW_FLOW -> {
                    val half = displayWidth * 0.5f
                    paint.shader = android.graphics.LinearGradient(
                        x - half, baseline, x + half, baseline,
                        rainbowStops(effectiveTextColor),
                        floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
                        android.graphics.Shader.TileMode.CLAMP,
                    )
                }
                Settings.TextEffectPreset.GOLD_LUXE -> {
                    paint.shader = android.graphics.LinearGradient(
                        x, baseline + paint.ascent(), x, baseline + paint.descent(),
                        goldStops(effectiveTextColor),
                        floatArrayOf(0f, 0.55f, 1f),
                        android.graphics.Shader.TileMode.CLAMP,
                    )
                }
                Settings.TextEffectPreset.CHROMA_SPLIT -> {
                    val r = TextPaint(paint).apply {
                        shader = null
                        color = shiftTone(effectiveTextColor, -25f, 0.95f, 1f, (0x88 * paint.alpha / 255).coerceIn(0, 0x88))
                        clearShadowLayer()
                    }
                    val b = TextPaint(paint).apply {
                        shader = null
                        color = shiftTone(effectiveTextColor, 40f, 0.90f, 1f, (0x88 * paint.alpha / 255).coerceIn(0, 0x88))
                        clearShadowLayer()
                    }
                    canvas.drawText(displayText, x - 1.15f * density, baseline, r)
                    canvas.drawText(displayText, x + 1.15f * density, baseline, b)
                }
                Settings.TextEffectPreset.AURORA_GLOW -> {
                    val g1 = TextPaint(paint).apply {
                        shader = null
                        color = shiftTone(effectiveTextColor, 28f, 0.75f, 1f, (0x55 * paint.alpha / 255).coerceIn(0, 0x55))
                        clearShadowLayer()
                        setShadowLayer(3.0f * density, 0f, 0f, shiftTone(effectiveTextColor, 28f, 0.7f, 1f, 0x66))
                    }
                    val g2 = TextPaint(paint).apply {
                        shader = null
                        color = shiftTone(effectiveTextColor, -35f, 0.70f, 1f, (0x44 * paint.alpha / 255).coerceIn(0, 0x44))
                        clearShadowLayer()
                        setShadowLayer(2.2f * density, 0.7f * density, -0.4f * density, shiftTone(effectiveTextColor, -35f, 0.65f, 1f, 0x55))
                    }
                    canvas.drawText(displayText, x, baseline, g1)
                    canvas.drawText(displayText, x, baseline, g2)
                }
                Settings.TextEffectPreset.CRYSTAL_EDGE -> {
                    val outer = TextPaint(paint).apply {
                        shader = null; color = android.graphics.Color.WHITE; alpha = paint.alpha
                        this.style = Paint.Style.STROKE; strokeWidth = 2.3f * density; strokeJoin = Paint.Join.ROUND
                        clearShadowLayer()
                    }
                    val inner = TextPaint(paint).apply {
                        shader = null; color = effectiveTextColor
                        alpha = (paint.alpha * 0.50f).toInt().coerceIn(0, 255)
                        this.style = Paint.Style.STROKE; strokeWidth = 0.95f * density; strokeJoin = Paint.Join.ROUND
                        clearShadowLayer()
                    }
                    canvas.drawText(displayText, x, baseline, outer)
                    canvas.drawText(displayText, x, baseline, inner)
                }
                else -> Unit
            }
            canvas.drawText(displayText, x, baseline, paint)
            if (config.preset == Settings.TextEffectPreset.REFLECTION && isCandidateRole) {
                val half = displayWidth * 0.5f + 2f * density
                drawReflection(
                    canvas, displayText, x, baseline, paint, reflectionClipBottom,
                    (x - half).coerceAtLeast(rect.left), (x + half).coerceAtMost(rect.right),
                )
            }
            if (config.preset == Settings.TextEffectPreset.UNDERLINE_ACCENT) {
                val underline = TextPaint(paint).apply {
                    shader = null
                    color = effectiveTextColor
                    alpha = paint.alpha
                    this.style = Paint.Style.STROKE
                    strokeWidth = 1.7f * density
                    strokeCap = Paint.Cap.ROUND
                    clearShadowLayer()
                }
                val halfWidth = minOf(displayWidth * 0.46f, rect.width() * 0.42f)
                val underlineY = (baseline + paint.descent() * 0.48f).coerceAtMost(rect.bottom - density)
                canvas.drawLine(x - halfWidth, underlineY, x + halfWidth, underlineY, underline)
            }
        } else {
            canvas.drawText(displayText, x, baseline, paint)
        }
        paint.shader = null
        paint.textSize = originalSize
        paint.alpha = originalAlpha
        paint.maskFilter = originalMaskFilter
        canvas.restore()
    }
}
