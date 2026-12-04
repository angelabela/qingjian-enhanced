package app.qingjian.inputmethod.panel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.PopupWindow
import android.widget.FrameLayout
import android.view.TextureView

/**
 * Canvas 自绘浮窗框架。窗口几何由 FloatingPanelHost 管理，内容由上层通过绘制/触摸钩子接入。
 * 此类不创建独立 Window，不获取焦点，不改变输入法的输入连接。
 */
class FloatingFrameView(
    context: Context,
    private val dp: (Float) -> Float,
) : View(context) {
    var title: String = "自定义表情 GIF"
        set(value) { field = value; invalidate() }
    var onClose: (() -> Unit)? = null
    var onRectChange: ((Rect) -> Unit)? = null
    var onGestureEnd: (() -> Unit)? = null
    var contentDraw: ((Canvas, RectF) -> Unit)? = null
    /** TextureView 视频层对应的透明镂空区域（浮窗本地坐标）。始终复制外部 RectF，避免复用对象导致变更检测失效。 */
    var holeRect: RectF? = null
        set(value) {
            val next = value?.let(::RectF)
            if (field == next) return
            field = next
            invalidate()
        }
    var contentTouch: ((MotionEvent, RectF) -> Boolean)? = null

    /** 屏幕坐标窗口矩形，由宿主同步。 */
    val windowRect = Rect()

    private val minW get() = dp(220f).toInt()
    private val minH get() = dp(180f).toInt()
    private val screenW get() = resources.displayMetrics.widthPixels
    private val screenH get() = resources.displayMetrics.heightPixels
    private val titleH get() = dp(40f)

    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF01E1B2B.toInt() }
    private val titleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2C2840.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x33FFFFFF
        strokeWidth = dp(1f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(15f)
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDDFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
        strokeCap = Paint.Cap.ROUND
    }
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }

    private val content = RectF()
    private val closeRect = RectF()
    private enum class Mode { NONE, DRAG, CLOSE, CONTENT }
    private var mode = Mode.NONE
    private var closePressed = false
    private var downRawX = 0f
    private var downRawY = 0f
    private val downRect = Rect()

    private fun layoutRects() {
        val w = width.toFloat()
        val h = height.toFloat()
        content.set(dp(8f), titleH, w - dp(8f), h - dp(8f))
        val right = w - dp(8f)
        val size = dp(32f)
        closeRect.set(right - size, (titleH - size) / 2f, right, (titleH + size) / 2f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        layoutRects()
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = dp(14f)
        canvas.save()
        holeRect?.let { canvas.clipOutRect(it) }
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, panelPaint)
        canvas.restore()

        canvas.save()
        canvas.clipRect(0f, 0f, w, titleH)
        canvas.drawRoundRect(0f, 0f, w, titleH + radius, radius, radius, titleBgPaint)
        canvas.restore()

        val metrics = textPaint.fontMetrics
        canvas.drawText(
            title,
            dp(16f),
            titleH / 2f - (metrics.ascent + metrics.descent) / 2f,
            textPaint,
        )

        if (closePressed) {
            canvas.drawCircle(closeRect.centerX(), closeRect.centerY(), dp(14f), pressPaint)
        }
        val cx = closeRect.centerX()
        val cy = closeRect.centerY()
        val cross = dp(5f)
        canvas.drawLine(cx - cross, cy - cross, cx + cross, cy + cross, iconPaint)
        canvas.drawLine(cx - cross, cy + cross, cx + cross, cy - cross, iconPaint)

        val halfStroke = borderPaint.strokeWidth / 2f
        canvas.drawRoundRect(
            halfStroke, halfStroke, w - halfStroke, h - halfStroke,
            radius, radius, borderPaint,
        )
        canvas.save()
        canvas.clipRect(content)
        contentDraw?.invoke(canvas, content)
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                layoutRects()
                downRawX = event.rawX
                downRawY = event.rawY
                downRect.set(windowRect)
                val x = event.x
                val y = event.y
                when {
                    closeRect.contains(x, y) -> {
                        mode = Mode.CLOSE
                        closePressed = true
                    }
                    y < titleH -> mode = Mode.DRAG
                    content.contains(x, y) -> {
                        mode = Mode.CONTENT
                        contentTouch?.invoke(event, content)
                    }
                    else -> mode = Mode.NONE
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - downRawX).toInt()
                val dy = (event.rawY - downRawY).toInt()
                when (mode) {
                    Mode.DRAG -> dragTo(dx, dy)
                    Mode.CLOSE -> {
                        val inside = closeRect.contains(event.x, event.y)
                        if (inside != closePressed) {
                            closePressed = inside
                            invalidate()
                        }
                    }
                    Mode.CONTENT -> contentTouch?.invoke(event, content)
                    Mode.NONE -> Unit
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val isUp = event.actionMasked == MotionEvent.ACTION_UP
                when (mode) {
                    Mode.CLOSE -> if (isUp && closePressed) onClose?.invoke()
                    Mode.DRAG -> onGestureEnd?.invoke()
                    Mode.CONTENT -> contentTouch?.invoke(event, content)
                    Mode.NONE -> Unit
                }
                mode = Mode.NONE
                closePressed = false
                invalidate()
                return true
            }
        }
        return true
    }

    private fun dragTo(dx: Int, dy: Int) {
        val w = downRect.width()
        val h = downRect.height()
        val left = (downRect.left + dx).coerceIn(0, maxOf(0, screenW - w))
        val top = (downRect.top + dy).coerceIn(0, maxOf(0, screenH - h))
        onRectChange?.invoke(Rect(left, top, left + w, top + h))
    }

}

/** PopupWindow 宿主：仅负责定位、更新窗口尺寸与持久化；始终保持非焦点。 */
class FloatingPanelHost(
    private val context: Context,
    private val dp: (Float) -> Float,
) {
    val frame = FloatingFrameView(context, dp)
    /** ExoPlayer 渲染目标，位于 Canvas 浮窗内容层下方。 */
    val videoView = TextureView(context).apply { visibility = View.GONE; isOpaque = true }
    private var container: FrameLayout? = null
    private var popup: PopupWindow? = null
    /** 浮窗关闭时通知内容控制器释放视频等资源。 */
    var onDismiss: (() -> Unit)? = null
    private val prefs = context.getSharedPreferences("gif_float_panel", Context.MODE_PRIVATE)
    val isShowing: Boolean get() = popup?.isShowing == true

    fun show(anchor: View) {
        if (isShowing || !anchor.isAttachedToWindow) return
        val metrics = context.resources.displayMetrics
        val minW = dp(220f).toInt()
        val minH = dp(180f).toInt()
        val defaultW = minOf((metrics.widthPixels * 0.9f).toInt(), dp(360f).toInt())
        val defaultH = dp(300f).toInt()
        val width = prefs.getInt("w", defaultW).coerceIn(minW, metrics.widthPixels.coerceAtLeast(minW))
        val height = prefs.getInt("h", defaultH).coerceIn(minH, metrics.heightPixels.coerceAtLeast(minH))
        val x = prefs.getInt("x", (metrics.widthPixels - width) / 2)
            .coerceIn(0, maxOf(0, metrics.widthPixels - width))
        val y = prefs.getInt("y", (metrics.heightPixels * 0.2f).toInt())
            .coerceIn(0, maxOf(0, metrics.heightPixels - height))

        frame.windowRect.set(x, y, x + width, y + height)
        frame.onClose = { dismiss() }
        frame.onRectChange = { rect ->
            frame.windowRect.set(rect)
            popup?.update(rect.left, rect.top, rect.width(), rect.height())
        }
        frame.onGestureEnd = { save() }

        // PopupWindow dismiss 后子 View 仍保留旧 parent；重开前主动解绑，防止重复 addView 崩溃。
        (videoView.parent as? FrameLayout)?.removeView(videoView)
        (frame.parent as? FrameLayout)?.removeView(frame)

        val content = FrameLayout(context).apply {
            clipChildren = true
            clipToPadding = true
            addView(videoView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(frame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        container = content
        val newPopup = PopupWindow(content, width, height, false).apply {
            isFocusable = false
            isOutsideTouchable = false
            isTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            isClippingEnabled = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            showAtLocation(anchor, Gravity.TOP or Gravity.START, x, y)
        }
        popup = newPopup
    }

    fun dismiss() {
        save()
        val oldPopup = popup
        popup = null
        runCatching { if (oldPopup?.isShowing == true) oldPopup.dismiss() }
        // 先通知内容层停止播放器，再从旧容器移除两个子 View，确保下一次 show 可安全复用。
        runCatching { onDismiss?.invoke() }
        videoView.visibility = View.GONE
        frame.holeRect = null
        (videoView.parent as? FrameLayout)?.removeView(videoView)
        (frame.parent as? FrameLayout)?.removeView(frame)
        container = null
    }

    private fun save() {
        val rect = frame.windowRect
        if (rect.width() <= 0 || rect.height() <= 0) return
        prefs.edit()
            .putInt("x", rect.left)
            .putInt("y", rect.top)
            .putInt("w", rect.width())
            .putInt("h", rect.height())
            .apply()
    }
}
