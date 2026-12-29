package app.qingjian.inputmethod.candidates

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import app.qingjian.inputmethod.theme.Palette
import kotlin.math.abs
import kotlin.math.max

/** 键盘四排区域内的随机密码设置浮层；内容可滚动，底部生成按钮固定。 */
class RandomPasswordSheet(context: Context, private var palette: Palette) : View(context) {
    private data class SheetColors(
        val primaryText: Int, val label: Int, val chipOff: Int,
        val chipOn: Int, val chipOnText: Int, val chipOffText: Int,
        val card: Int, val stroke: Int, val stepBtn: Int, val stepGlyph: Int,
    )
    private fun resolveColors(): SheetColors {
        val board = palette.board
        val accent = palette.brand
        fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt().coerceIn(0, 255),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt().coerceIn(0, 255),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt().coerceIn(0, 255),
        )
        fun luminance(c: Int): Float = (0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)) / 255f
        val lightBg = luminance(board) > 0.55f
        val chipOff = if (lightBg) Color.argb(0x24, 0, 0, 0) else Color.argb(0x38, 255, 255, 255)
        val stepBtn = if (lightBg) Color.argb(0xD9, 255, 255, 255) else Color.argb(0xCC, 40, 44, 52)
        val stepGlyph = if (luminance(stepBtn) > 0.55f) 0xFF1A1A1A.toInt() else 0xFFF5F5F5.toInt()
        val light = !palette.dark
        return SheetColors(
            primaryText = palette.text, label = Color.argb(0xAA, Color.red(palette.text), Color.green(palette.text), Color.blue(palette.text)),
            chipOff = chipOff,
            chipOn = accent, chipOnText = palette.onBrand, chipOffText = palette.text,
            card = blend(board, Color.BLACK, if (light) 0.08f else 0.22f),
            stroke = blend(palette.text, board, 0.82f), stepBtn = stepBtn, stepGlyph = stepGlyph,
        )
    }
    fun applyPalette(p: Palette) {
        palette = p
        invalidate()
    }
    private val prefs: SharedPreferences by lazy { context.getSharedPreferences("random_password_sheet", Context.MODE_PRIVATE) }
    private fun loadConfig(): RandomPasswordConfig {
        val p = prefs
        return RandomPasswordConfig(
            length = p.getInt("length", 12), useDigits = p.getBoolean("useDigits", true),
            useLetters = p.getBoolean("useLetters", true), useSymbols = p.getBoolean("useSymbols", true),
            letterCase = p.getInt("letterCase", 2), preciseCounts = p.getBoolean("preciseCounts", false),
            digitCount = p.getInt("digitCount", 4), letterCount = p.getInt("letterCount", 6),
            symbolCount = p.getInt("symbolCount", 2),
        ).also { it.clamp() }
    }
    private fun saveConfig(c: RandomPasswordConfig) {
        c.clamp()
        prefs.edit().putInt("length", c.length).putBoolean("useDigits", c.useDigits)
            .putBoolean("useLetters", c.useLetters).putBoolean("useSymbols", c.useSymbols)
            .putInt("letterCase", c.letterCase).putBoolean("preciseCounts", c.preciseCounts)
            .putInt("digitCount", c.digitCount).putInt("letterCount", c.letterCount)
            .putInt("symbolCount", c.symbolCount).apply()
    }
    var config = RandomPasswordConfig()
    var onChanged: (() -> Unit)? = null
    var onRequestClose: (() -> Unit)? = null
    var onGenerate: (() -> Unit)? = null

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density
    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var contentScroll = 0f
    private var contentHeight = 0f
    private var cardRect = RectF()
    private var scrollRect = RectF()
    private var footerRect = RectF()
    private var contentHitStart = 0
    private val hits = mutableListOf<Pair<RectF, () -> Unit>>()
    private var downY = 0f
    private var lastY = 0f
    private var downX = 0f
    private var dragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF2F4F8.toInt()
        textSize = dp(13f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFADB5C2.toInt()
        textSize = dp(11f)
    }
    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val buttonPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    val isOpen: Boolean get() = visibility == VISIBLE

    fun show() {
        config = loadConfig()
        visibility = VISIBLE
        animator?.cancel()
        progress = 0f
        invalidate()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun hide(animated: Boolean = true) {
        animator?.cancel()
        if (!animated) {
            progress = 0f
            visibility = GONE
            contentScroll = 0f
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(progress, 0f).apply {
            duration = 220L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
                if (progress <= 0.01f) {
                    visibility = GONE
                    contentScroll = 0f
                }
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (visibility != VISIBLE || progress <= 0.001f) return
        hits.clear()
        val t = progress.coerceIn(0f, 1f)
        val slide = (1f - t) * dp(18f)
        val alpha = (t * 255f).toInt().coerceIn(0, 255)
        val layer = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), alpha)
        canvas.translate(0f, slide)
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(8f)
        cardRect.set(pad, pad, w - pad, h - pad)
        cardPaint.color = resolveColors().card
        cardPaint.setShadowLayer(dp(10f), 0f, dp(3f), 0x66000000)
        canvas.drawRoundRect(cardRect, dp(16f), dp(16f), cardPaint)
        cardPaint.clearShadowLayer()
        val cardStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1f)
            color = resolveColors().stroke
        }
        canvas.drawRoundRect(cardRect, dp(16f), dp(16f), cardStroke)

        textPaint.color = resolveColors().primaryText
        textPaint.textSize = dp(15f)
        canvas.drawText("随机密码", cardRect.left + dp(16f), cardRect.top + dp(27f), textPaint)
        textPaint.textSize = dp(18f)
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("×", cardRect.right - dp(24f), cardRect.top + dp(27f), textPaint)
        textPaint.textAlign = Paint.Align.LEFT
        val closeRect = RectF(cardRect.right - dp(44f), cardRect.top + dp(6f),
            cardRect.right - dp(6f), cardRect.top + dp(42f))
        addHit(closeRect) { onRequestClose?.invoke() }

        val buttonHeight = dp(42f)
        footerRect = RectF(cardRect.left + dp(12f), cardRect.bottom - buttonHeight - dp(10f),
            cardRect.right - dp(12f), cardRect.bottom - dp(10f))
        buttonPaint.shader = LinearGradient(footerRect.left, footerRect.top, footerRect.right, footerRect.bottom,
            intArrayOf(0xFF4388F5.toInt(), 0xFF245FD6.toInt()), null, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(footerRect, dp(11f), dp(11f), buttonPaint)
        buttonPaint.shader = null
        textPaint.color = Color.WHITE
        textPaint.textSize = dp(13f)
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("生成并填入密码框", footerRect.centerX(), footerRect.centerY() + dp(4.5f), textPaint)
        textPaint.textAlign = Paint.Align.LEFT
        addHit(footerRect) { onGenerate?.invoke() }

        scrollRect = RectF(cardRect.left + dp(8f), cardRect.top + dp(48f),
            cardRect.right - dp(8f), footerRect.top - dp(8f))
        contentHitStart = hits.size
        val contentSave = canvas.save()
        canvas.clipRect(scrollRect)
        canvas.translate(0f, -contentScroll)
        var y = scrollRect.top + dp(20f)
        drawStep(canvas, "密码长度", config.length.toString(), y,
            { config.length = (config.length - 1).coerceIn(4, 20); changed() },
            { config.length = (config.length + 1).coerceIn(4, 20); changed() })
        y += dp(42f)

        drawSectionLabel(canvas, "字符类型", y)
        var x = controlsLeft()
        x = drawChip(canvas, x, y - dp(16f), "数字", config.useDigits) {
            config.useDigits = !config.useDigits; changed()
        }
        x = drawChip(canvas, x, y - dp(16f), "字母", config.useLetters) {
            config.useLetters = !config.useLetters; changed()
        }
        drawChip(canvas, x, y - dp(16f), "符号", config.useSymbols) {
            config.useSymbols = !config.useSymbols; changed()
        }
        y += dp(44f)

        if (config.useLetters) {
            drawSectionLabel(canvas, "字母大小写", y)
            x = controlsLeft()
            x = drawChip(canvas, x, y - dp(16f), "小写", config.letterCase == 0) {
                config.letterCase = 0; changed()
            }
            x = drawChip(canvas, x, y - dp(16f), "大写", config.letterCase == 1) {
                config.letterCase = 1; changed()
            }
            drawChip(canvas, x, y - dp(16f), "混合", config.letterCase == 2) {
                config.letterCase = 2; changed()
            }
            y += dp(44f)
        }

        val preciseY = y
        drawChip(canvas, controlsLeft(), preciseY - dp(16f), "指定各类字符数量", config.preciseCounts) {
            config.preciseCounts = !config.preciseCounts; changed()
        }
        y += dp(44f)

        if (config.preciseCounts) {
            if (config.useDigits) {
                drawStep(canvas, "数字数量", config.digitCount.toString(), y,
                    { config.adjustCount(0, -1); changed(clampConfig = false) },
                    { config.adjustCount(0, +1); changed(clampConfig = false) })
                y += dp(40f)
            }
            if (config.useLetters) {
                drawStep(canvas, "字母数量", config.letterCount.toString(), y,
                    { config.adjustCount(1, -1); changed(clampConfig = false) },
                    { config.adjustCount(1, +1); changed(clampConfig = false) })
                y += dp(40f)
            }
            if (config.useSymbols) {
                drawStep(canvas, "符号数量", config.symbolCount.toString(), y,
                    { config.adjustCount(2, -1); changed(clampConfig = false) },
                    { config.adjustCount(2, +1); changed(clampConfig = false) })
                y += dp(40f)
            }
        }

        contentHeight = y - scrollRect.top + dp(12f)
        val maxScroll = max(0f, contentHeight - scrollRect.height())
        contentScroll = contentScroll.coerceIn(0f, maxScroll)
        canvas.restoreToCount(contentSave)
        canvas.restoreToCount(layer)
        // 内容 hitRect 保留未滚动的内容坐标；ACTION_UP 时转换触摸坐标进行命中。
    }


    private fun drawSectionLabel(canvas: Canvas, text: String, y: Float) {
        labelPaint.color = resolveColors().label
        labelPaint.textSize = dp(11f)
        canvas.drawText(text, cardRect.left + dp(14f), y, labelPaint)
    }

    private fun controlsLeft(): Float = cardRect.left + dp(92f)

    private fun drawStep(
        canvas: Canvas, title: String, value: String, y: Float,
        minus: () -> Unit, plus: () -> Unit,
    ) {
        val colors = resolveColors()
        textPaint.color = colors.label
        textPaint.textSize = dp(12f)
        canvas.drawText(title, cardRect.left + dp(14f), y + dp(4f), textPaint)
        val btnW = dp(30f)
        val gap = dp(6f)
        val top = y - dp(14f)
        val bottom = y + dp(14f)
        val left = controlsLeft()
        val minusRect = RectF(left, top, left + btnW, bottom)
        val valueRect = RectF(minusRect.right + gap, top, minusRect.right + gap + dp(36f), bottom)
        val plusRect = RectF(valueRect.right + gap, top, valueRect.right + gap + btnW, bottom)
        chipPaint.color = colors.stepBtn
        canvas.drawRoundRect(minusRect, dp(8f), dp(8f), chipPaint)
        canvas.drawRoundRect(plusRect, dp(8f), dp(8f), chipPaint)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = colors.stepGlyph
        textPaint.textSize = dp(15f)
        canvas.drawText("−", minusRect.centerX(), minusRect.centerY() + dp(5f), textPaint)
        canvas.drawText("+", plusRect.centerX(), plusRect.centerY() + dp(5f), textPaint)
        textPaint.textSize = dp(13f)
        canvas.drawText(value, valueRect.centerX(), valueRect.centerY() + dp(4f), textPaint)
        textPaint.textAlign = Paint.Align.LEFT
        addHit(minusRect, minus)
        addHit(plusRect, plus)
    }

    private fun drawChip(
        canvas: Canvas, x: Float, y: Float, title: String, selected: Boolean, action: () -> Unit,
    ): Float {
        val colors = resolveColors()
        textPaint.textSize = dp(11f)
        val width = textPaint.measureText(title) + dp(18f)
        val rect = RectF(x, y, x + width, y + dp(30f))
        chipPaint.color = if (selected) colors.chipOn else colors.chipOff
        canvas.drawRoundRect(rect, dp(10f), dp(10f), chipPaint)
        textPaint.color = if (selected) colors.chipOnText else colors.chipOffText
        textPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(title, rect.centerX(), rect.centerY() + dp(4f), textPaint)
        textPaint.textAlign = Paint.Align.LEFT
        addHit(rect, action)
        return rect.right + dp(7f)
    }

    private fun addHit(rect: RectF, action: () -> Unit) {
        hits += RectF(rect) to action
    }

    private fun changed(clampConfig: Boolean = true) {
        if (clampConfig) config.clamp()
        saveConfig(config)
        onChanged?.invoke()
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isOpen) return false
        // 浮层一旦开始出现就接管触摸，避免动画前 95% 的点击穿透到底层键盘。
        if (progress < 0.95f) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastY = event.y
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrollRect.contains(downX, downY) && abs(event.y - downY) > touchSlop) dragging = true
                if (dragging) {
                    contentScroll = (contentScroll + lastY - event.y).coerceIn(
                        0f, max(0f, contentHeight - scrollRect.height()))
                    lastY = event.y
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) return true
                if (!cardRect.contains(event.x, event.y)) {
                    onRequestClose?.invoke()
                    return true
                }
                // 标题关闭和底部生成按钮固定在视口坐标，不随内容滚动。
                for (i in 0 until contentHitStart) {
                    val hit = hits[i]
                    if (hit.first.contains(event.x, event.y)) {
                        hit.second.invoke()
                        return true
                    }
                }
                // 内容 hitRect 保持绘制时的内容坐标；先限制在滚动窗口，再把屏幕 Y 转为内容 Y。
                if (scrollRect.contains(event.x, event.y)) {
                    val contentY = event.y + contentScroll
                    for (i in contentHitStart until hits.size) {
                        val (rect, action) = hits[i]
                        if (event.x >= rect.left && event.x <= rect.right &&
                            contentY >= rect.top && contentY <= rect.bottom
                        ) {
                            action.invoke()
                            return true
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                return true
            }
        }
        return true
    }
}
