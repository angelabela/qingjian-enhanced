package app.qingjian.inputmethod.panel.clipboard

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.max

/**
 * Standalone glass clipboard item list. Blur is deliberately generated from this
 * view's own abstract color field (never samples the app behind the IME), so it
 * works on older Android releases without RenderEffect.
 *
 * Gesture contract: tap=paste; long-press arms delete; only a rightward drag
 * after the long-press threshold deletes. A short swipe/tap never deletes.
 */
class GlassClipboardPanel(
    context: Context,
    private val onPaste: (String) -> Unit,
    private val onDelete: (String) -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private val items = ArrayList<String>()
    private val rowRects = ArrayList<RectF>()
    private val rowHeight = dp(62f)
    private var scrollYpx = 0f
    private var downX = 0f
    private var downY = 0f
    private var activeIndex = -1
    private var longPressed = false
    private var swipeX = 0f
    private var pressedScale = 1f
    private var touchSpot = PointF(-1000f, -1000f)
    private var introStart = 0L
    private var deleting = false
    private val handler = Handler(Looper.getMainLooper())
    private val longPressTask = Runnable {
        if (activeIndex >= 0) {
            longPressed = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x30000000
        maskFilter = BlurMaskFilter(dp(9f), BlurMaskFilter.Blur.NORMAL)
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = 0x75FFFFFF
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF202632.toInt()
        textSize = dp(15f)
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val secondaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x88454D5A.toInt()
        textSize = dp(11f)
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, dp(72f),
            intArrayOf(0x55FFFFFF, 0x18FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, .48f, 1f), Shader.TileMode.CLAMP)
    }
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassShader = LinearGradient(0f, 0f, 0f, dp(130f),
        intArrayOf(0xA8FFFFFF.toInt(), 0x72EAF2FA, 0x58DCE7F3),
        floatArrayOf(0f, .48f, 1f), Shader.TileMode.CLAMP)
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        shader = LinearGradient(0f, 0f, dp(100f), dp(100f),
            intArrayOf(0x00FFFFFF, 0xBFFFFFFF.toInt(), 0x38FFFFFF),
            null, Shader.TileMode.CLAMP)
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        isClickable = true
        introStart = android.os.SystemClock.uptimeMillis()
    }

    fun setItems(values: List<String>) {
        items.clear()
        items.addAll(values)
        rowRects.clear()
        introStart = android.os.SystemClock.uptimeMillis()
        scrollYpx = scrollYpx.coerceIn(0f, max(0f, items.size * rowHeight - height))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bounds = RectF(0f, 0f, width.toFloat(), height.toFloat())
        // Simulated blurred backdrop made from the panel's own color field.
        // Offset it with scroll so the glass texture appears to move with content.
        canvas.save()
        canvas.clipRect(bounds)
        val offset = (scrollYpx * .22f) % dp(190f)
        bgPaint.shader = LinearGradient(0f, -offset, width * .8f, height + offset,
            intArrayOf(0xFFE0E9F4.toInt(), 0xFFD2E3F2.toInt(), 0xFFE8E5F3.toInt(), 0xFFD7E9E7.toInt()),
            floatArrayOf(0f, .35f, .72f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(bounds, bgPaint)
        val blob = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            maskFilter = BlurMaskFilter(dp(30f), BlurMaskFilter.Blur.NORMAL)
            color = 0x66FFFFFF
        }
        canvas.drawCircle(width * .22f, height * .22f - offset, dp(75f), blob)
        blob.color = 0x553D9DCC
        canvas.drawCircle(width * .82f, height * .66f + offset, dp(90f), blob)
        blob.color = 0x55B18BCC
        canvas.drawCircle(width * .48f, height * .98f - offset, dp(72f), blob)
        canvas.restore()

        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), height.toFloat())
        rowRects.clear()
        val now = android.os.SystemClock.uptimeMillis()
        items.forEachIndexed { index, item ->
            val top = dp(10f) + index * (rowHeight + dp(8f)) - scrollYpx
            val rect = RectF(dp(10f) + swipeOffsetFor(index), top, width - dp(10f) + swipeOffsetFor(index), top + rowHeight)
            rowRects += rect
            if (rect.bottom < 0 || rect.top > height) return@forEachIndexed
            val intro = ((now - introStart - index * 48L) / 340f).coerceIn(0f, 1f)
            val eased = DecelerateInterpolator().getInterpolation(intro)
            val dy = dp(20f) * (1f - eased)
            val alpha = (eased * 255).toInt()
            canvas.save()
            canvas.translate(0f, dy)
            fill.alpha = alpha
            canvas.drawRoundRect(RectF(rect.left, rect.top + dp(3f), rect.right, rect.bottom + dp(3f)), dp(16f), dp(16f), shadow)
            glassPaint.shader = glassShader
            glassPaint.alpha = alpha
            canvas.drawRoundRect(rect, dp(16f), dp(16f), glassPaint)
            fill.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
                intArrayOf(0x22FFFFFF, 0x0AFFFFFF, 0x20FFFFFF), null, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(rect, dp(16f), dp(16f), fill)
            stroke.alpha = alpha
            canvas.drawRoundRect(rect, dp(16f), dp(16f), stroke)
            highlightPaint.alpha = alpha
            canvas.drawArc(rect.left + dp(1f), rect.top + dp(1f), rect.right - dp(1f), rect.bottom - dp(1f),
                195f, 125f, false, highlightPaint)
            textPaint.alpha = alpha
            val display = item.replace('\n', ' ')
            val title = if (display.length > 88) display.take(85) + "…" else display
            canvas.drawText(title, rect.left + dp(17f), rect.top + dp(27f), textPaint)
            secondaryPaint.alpha = alpha
            canvas.drawText("点击粘贴 · 长按后右滑删除", rect.left + dp(17f), rect.top + dp(46f), secondaryPaint)
            if (index == activeIndex && pressedScale < 1f) {
                canvas.save()
                canvas.scale(pressedScale, pressedScale, rect.centerX(), rect.centerY())
                glowPaint.shader = RadialGradient(touchSpot.x, touchSpot.y, dp(72f),
                    intArrayOf(0x66FFFFFF, 0x22FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
                canvas.drawCircle(touchSpot.x, touchSpot.y, dp(72f), glowPaint)
                canvas.restore()
            }
            if (index == activeIndex && longPressed) {
                val progress = (swipeX / dp(100f)).coerceIn(0f, 1f)
                val deletePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xDFFF5A68.toInt(); setAlpha((progress * 210).toInt()) }
                canvas.drawRoundRect(RectF(rect.right - dp(58f), rect.top, rect.right, rect.bottom), dp(15f), dp(15f), deletePaint)
                val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = dp(18f); textAlign = Paint.Align.CENTER }
                canvas.drawText("×", rect.right - dp(29f), rect.centerY() + dp(6f), iconPaint)
            }
            canvas.restore()
        }
        canvas.restore()
        if (now - introStart < items.size * 48L + 360L) postInvalidateOnAnimation()
    }

    private fun swipeOffsetFor(index: Int): Float = if (index == activeIndex && longPressed) swipeX.coerceAtMost(dp(120f)) else 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x; downY = event.y; touchSpot.set(event.x, event.y)
                activeIndex = hitIndex(event.x, event.y)
                longPressed = false; swipeX = 0f; pressedScale = .965f
                if (activeIndex >= 0) handler.postDelayed(longPressTask, 480L)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                touchSpot.set(event.x, event.y)
                if (activeIndex >= 0 && longPressed) {
                    swipeX = (event.x - downX).coerceAtLeast(0f)
                    if (swipeX > dp(18f)) parent?.requestDisallowInterceptTouchEvent(true)
                } else if (abs(event.x - downX) > dp(12f) || abs(event.y - downY) > dp(12f)) {
                    handler.removeCallbacks(longPressTask)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressTask)
                val index = activeIndex
                pressedScale = 1f
                if (index >= 0 && longPressed && swipeX >= dp(82f)) {
                    deleting = true
                    val value = items.getOrNull(index)
                    if (value != null) {
                        onDelete(value)
                        items.removeAt(index)
                        introStart = android.os.SystemClock.uptimeMillis()
                    }
                } else if (index >= 0 && !longPressed && abs(event.x - downX) < dp(12f) && abs(event.y - downY) < dp(12f)) {
                    items.getOrNull(index)?.let(onPaste)
                }
                activeIndex = -1; longPressed = false; swipeX = 0f; deleting = false
                invalidate()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressTask)
                activeIndex = -1; longPressed = false; swipeX = 0f; pressedScale = 1f
                invalidate()
                return true
            }
        }
        return true
    }

    private fun hitIndex(x: Float, y: Float): Int {
        val contentY = y + scrollYpx - dp(10f)
        val stride = rowHeight + dp(8f)
        return (contentY / stride).toInt().takeIf { it in items.indices } ?: -1
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(longPressTask)
        super.onDetachedFromWindow()
    }
}
