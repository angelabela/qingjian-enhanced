package app.qingjian.inputmethod.panel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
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
    var contentPrepare: ((RectF) -> Unit)? = null
    var contentDraw: ((Canvas, RectF) -> Unit)? = null
    /** TextureView 视频层对应的透明镂空区域（浮窗本地坐标）。 */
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
    // CLEAR 只作用于 FloatingFrameView 自己的离屏层，露出其下方的 TextureView。
    private val holeClearPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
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

    // 保持硬件加速：TextureView 依赖硬件合成。CLEAR 仅作用于 onDraw 中显式创建的离屏图层。

    private fun layoutRects() {
        val w = width.toFloat()
        val h = height.toFloat()
        content.set(0f, titleH, w, h)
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
        // 先让内容控制器同步 TextureView 尺寸和镂空矩形，再绘制背景；
        // 否则首次 READY 帧会先画背景、后设置 holeRect，导致视频区域仍被面板盖住。
        contentPrepare?.invoke(content)
        // 在独立离屏层中绘制面板并 CLEAR 视频窗口；恢复图层后透明区域露出下方 TextureView。
        // 不要把整个 FrameView 强制设为 SOFTWARE layer，否则会破坏 TextureView 的硬件合成。
        val panelLayer = canvas.saveLayer(0f, 0f, w, h, null)
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, panelPaint)
        holeRect?.takeUnless { it.isEmpty }?.let { canvas.drawRect(it, holeClearPaint) }
        canvas.restoreToCount(panelLayer)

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
    private var dismissing = false
    private val prefs = context.getSharedPreferences("gif_float_panel", Context.MODE_PRIVATE)
    val isShowing: Boolean get() = popup?.isShowing == true
    var onDismiss: (() -> Unit)? = null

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

        // PopupWindow dismiss 不会自动清除子 View 的 parent；重开时必须先从旧容器解绑。
        (videoView.parent as? FrameLayout)?.removeView(videoView)
        (frame.parent as? FrameLayout)?.removeView(frame)

        val content = FrameLayout(context).apply {
            clipChildren = true
            clipToPadding = true
            addView(videoView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(frame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        container = content
        val window = PopupWindow(content, width, height, false).apply {
            isFocusable = false
            isOutsideTouchable = false
            isTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            isClippingEnabled = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        popup = window
        window.setOnDismissListener {
            if (popup === window) popup = null
            detachContentViews()
            onDismiss?.invoke()
        }
        window.showAtLocation(anchor, Gravity.TOP or Gravity.START, x, y)
    }

    fun dismiss() {
        if (dismissing) return
        dismissing = true
        try {
            save()
            val current = popup
            popup = null
            if (current?.isShowing == true) runCatching { current.dismiss() }
            detachContentViews()
        } finally {
            dismissing = false
        }
    }

    private fun detachContentViews() {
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
