package app.qingjian.inputmethod.scan.v2

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import app.qingjian.inputmethod.theme.Palette
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Camera-free Stage 2 targeting frame. Drag moves the frame; a two-finger pinch
 * resizes it; a short tap switches between landscape and square framing.
 */
internal class ScannerV2FrameView(
    context: Context,
    private val onMove: (Int, Int) -> Unit,
    private val onResize: (Float) -> Unit,
    initialSquare: Boolean = false,
    private val onShapeChanged: (Boolean) -> Unit = {},
    private val onInteractionFinished: () -> Unit = {},
    private val previewOverlay: Boolean = false,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val textScale get() = resources.displayMetrics.scaledDensity
    private val palette = runCatching { Palette.of(context) }.getOrNull()
    private val accent = palette?.brand ?: 0xFF62D6A8.toInt()
    private val label = palette?.text ?: 0xFFF5F5F5.toInt()
    private val muted = palette?.faint ?: 0xFFADB4C0.toInt()
    private val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var initialSpan = 0f
    private var moved = false
    private var pinching = false
    private var ignoreRemainder = false
    private var square = initialSquare

    private val accessibilityEnlarge = android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
        0x7f0f7001, "放大取景框",
    )
    private val accessibilityShrink = android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
        0x7f0f7002, "缩小取景框",
    )
    private val accessibilityToggleShape = android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
        0x7f0f7003, "切换取景框形状",
    )

    init {
        contentDescription = "扫描取景框。单指拖动移动，双指捏合调整大小，轻触切换方形或横向取景框"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isClickable = true
        isFocusable = true
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.addAction(accessibilityEnlarge)
        info.addAction(accessibilityShrink)
        info.addAction(accessibilityToggleShape)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            info.stateDescription = if (square) "方形取景框" else "横向取景框"
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        return when (action) {
            accessibilityEnlarge.id -> {
                onResize(1.12f)
                onInteractionFinished()
                announceForAccessibility("已放大取景框")
                true
            }
            accessibilityShrink.id -> {
                onResize(0.89f)
                onInteractionFinished()
                announceForAccessibility("已缩小取景框")
                true
            }
            accessibilityToggleShape.id -> {
                square = !square
                onShapeChanged(square)
                invalidate()
                announceForAccessibility(if (square) "已切换为方形取景框" else "已切换为横向取景框")
                true
            }
            else -> super.performAccessibilityAction(action, arguments)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = density
        val frame = scanApertureRect()
        paint.style = Paint.Style.FILL
        if (previewOverlay) {
            val mask = android.graphics.Path().apply {
                fillType = android.graphics.Path.FillType.EVEN_ODD
                addRect(0f, 0f, width.toFloat(), height.toFloat(), android.graphics.Path.Direction.CW)
                addRoundRect(frame, 14f*d, 14f*d, android.graphics.Path.Direction.CW)
            }
            paint.color = 0x99000000.toInt()
            canvas.drawPath(mask, paint)
        } else {
            paint.color = 0xA8000000.toInt()
            canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), 22f*d, 22f*d, paint)
            paint.color = 0xFF111820.toInt()
            paint.alpha = 38
            canvas.drawRoundRect(frame, 14f*d, 14f*d, paint)
            paint.alpha = 255
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f*d
        paint.color = 0x99FFFFFF.toInt()
        canvas.drawRoundRect(frame, 14f*d, 14f*d, paint)
        paint.color = accent
        paint.strokeWidth = 3.2f*d
        val corner = 22f*d
        drawCorner(canvas, frame.left, frame.top, 1f, 1f, corner)
        drawCorner(canvas, frame.right, frame.top, -1f, 1f, corner)
        drawCorner(canvas, frame.left, frame.bottom, 1f, -1f, corner)
        drawCorner(canvas, frame.right, frame.bottom, -1f, -1f, corner)
        paint.style = Paint.Style.FILL
        paint.color = accent
        canvas.drawCircle(frame.centerX(), frame.centerY(), 2.2f*d, paint)
        paint.color = 0x88FFFFFF.toInt()
        paint.strokeWidth = 1f*d
        paint.style = Paint.Style.STROKE
        canvas.drawLine(frame.centerX()-9f*d, frame.centerY(), frame.centerX()+9f*d, frame.centerY(), paint)
        canvas.drawLine(frame.centerX(), frame.centerY()-9f*d, frame.centerX(), frame.centerY()+9f*d, paint)
        paint.style = Paint.Style.FILL
        paint.color = label
        val textLeft = 16f*d
        val availableTextWidth = (width - 32f*d).coerceAtLeast(0f)
        paint.textSize = 11f*textScale
        paint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        val title = android.text.TextUtils.ellipsize(
            if (square) "方形取景框" else "智能取景区域",
            paint, availableTextWidth, android.text.TextUtils.TruncateAt.END,
        ).toString()
        canvas.drawText(title, textLeft, maxOf(21f*d, 13f*textScale), paint)
        paint.color = muted
        paint.textSize = 9f*textScale
        paint.typeface = android.graphics.Typeface.DEFAULT
        val hint = android.text.TextUtils.ellipsize(
            "拖动移动 · 双指缩放 · 轻触切换形状",
            paint, availableTextWidth, android.text.TextUtils.TruncateAt.END,
        ).toString()
        canvas.drawText(hint, textLeft, height - 8f*textScale, paint)
    }

    /** Exact scan aperture in this view's local pixel coordinates, excluding labels and decoration. */
    internal fun scanApertureRect(): RectF {
        val aperture = ScannerV2Geometry.frameAperture(
            containerWidth = width.toFloat().coerceAtLeast(1f),
            containerHeight = height.toFloat().coerceAtLeast(1f),
            horizontalInset = maxOf(15f * density, 10f * textScale),
            topInset = maxOf(35f * density, 13f * textScale + 8f * density),
            bottomInset = maxOf(24f * density, 16f * textScale),
            square = square,
        )
        return RectF(aperture.left, aperture.top, aperture.right, aperture.bottom)
    }

    private fun drawCorner(canvas: Canvas, x: Float, y: Float, sx: Float, sy: Float, length: Float) {
        canvas.drawLine(x, y, x + sx*length, y, paint)
        canvas.drawLine(x, y, x, y + sy*length, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                lastX = downX
                lastY = downY
                moved = false
                pinching = false
                ignoreRemainder = false
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    initialSpan = span(event)
                    pinching = initialSpan > 0f
                    moved = true
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (pinching) {
                    pinching = false
                    ignoreRemainder = true
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (ignoreRemainder) return true
                if (pinching && event.pointerCount >= 2) {
                    val current = span(event)
                    if (initialSpan > 0f && current > 0f) {
                        onResize((current / initialSpan).coerceIn(0.92f, 1.08f))
                        initialSpan = current
                    }
                } else if (event.pointerCount == 1) {
                    val dx = event.rawX - lastX
                    val dy = event.rawY - lastY
                    if (!moved && (abs(event.rawX-downX) > touchSlop || abs(event.rawY-downY) > touchSlop)) moved = true
                    if (moved) onMove(dx.toInt(), dy.toInt())
                    lastX = event.rawX
                    lastY = event.rawY
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) {
                    square = !square
                    onShapeChanged(square)
                    announceForAccessibility(if (square) "已切换为方形取景框" else "已切换为横向取景框")
                    invalidate()
                }
                pinching = false
                ignoreRemainder = false
                if (moved) onInteractionFinished()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pinching = false
                ignoreRemainder = false
                moved = true
                onInteractionFinished()
                return true
            }
        }
        return true
    }

    private fun span(event: MotionEvent): Float {
        if (event.pointerCount < 2) return 0f
        return hypot(event.getX(0)-event.getX(1), event.getY(0)-event.getY(1))
    }

    fun animateEntrance() {
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            alpha = 0f
            scaleX = 0.96f
            scaleY = 0.96f
            animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180L).start()
        }
    }
}
