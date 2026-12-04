package app.qingjian.inputmethod.panel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.animation.ValueAnimator
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.PopupWindow
import android.widget.FrameLayout
import android.view.TextureView
import app.qingjian.inputmethod.theme.Palette

/** GIF 浮窗初始化不能因主题 JNI 暂时不可用而失败；返回值固定为不透明 ARGB。 */
private fun resolveGifPanelThemeColor(context: Context): Int {
    val color = runCatching { Palette.of(context).board }.getOrElse { error ->
        android.util.Log.e("QJ_CUSTOM_GIF", "theme palette unavailable; use fallback background", error)
        0xFF2C2840.toInt()
    }
    return Color.rgb(Color.red(color), Color.green(color), Color.blue(color))
}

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

    private val panelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = resolveGifPanelThemeColor(context) }
    private var backgroundAnimator: ValueAnimator? = null

    /** 背景色始终强制不透明；主题配色 JNI 暂不可用时回退到稳定的深色底板，不能阻断浮窗创建。 */
    fun updateBackgroundColor(color: Int, animate: Boolean = true) {
        val target = Color.rgb(Color.red(color), Color.green(color), Color.blue(color))
        backgroundAnimator?.cancel()
        if (!animate || !isAttachedToWindow) {
            panelPaint.color = target
            invalidate()
            return
        }
        val start = panelPaint.color
        if (start == target) return
        backgroundAnimator = ValueAnimator.ofArgb(start, target).apply {
            duration = 260L
            addUpdateListener {
                panelPaint.color = it.animatedValue as Int
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        backgroundAnimator?.cancel()
        backgroundAnimator = null
        super.onDetachedFromWindow()
    }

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
    private enum class Mode { NONE, DRAG, RESIZE, CLOSE, CONTENT }
    private var mode = Mode.NONE
    private var closePressed = false
    private var downRawX = 0f
    private var downRawY = 0f
    private val downRect = Rect()
    private var resizeLeft = false
    private var resizeTop = false
    private var resizeRight = false
    private var resizeBottom = false
    private val resizeTouchSize get() = dp(28f)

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
                val edge = resizeTouchSize
                val nearLeft = x <= edge
                val nearRight = x >= width - edge
                val nearTop = y <= edge
                val nearBottom = y >= height - edge
                when {
                    // 关闭按钮优先于右上角缩放热区；命中关闭按钮时绝不启动窗口缩放。
                    closeRect.contains(x, y) -> {
                        mode = Mode.CLOSE
                        closePressed = true
                    }
                    (nearLeft || nearRight) && (nearTop || nearBottom) -> {
                        mode = Mode.RESIZE
                        resizeLeft = nearLeft
                        resizeRight = nearRight
                        resizeTop = nearTop
                        resizeBottom = nearBottom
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
                    Mode.RESIZE -> resizeTo(dx, dy)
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
                    Mode.DRAG, Mode.RESIZE -> onGestureEnd?.invoke()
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

    private fun resizeTo(dx: Int, dy: Int) {
        val minW = dp(220f).toInt()
        val minH = dp(180f).toInt()
        var left = downRect.left
        var top = downRect.top
        var right = downRect.right
        var bottom = downRect.bottom
        if (resizeLeft) left = (downRect.left + dx).coerceIn(0, right - minW)
        if (resizeRight) right = (downRect.right + dx).coerceIn(left + minW, screenW)
        if (resizeTop) top = (downRect.top + dy).coerceIn(0, bottom - minH)
        if (resizeBottom) bottom = (downRect.bottom + dy).coerceIn(top + minH, screenH)
        onRectChange?.invoke(Rect(left, top, right, bottom))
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
    private val themeBackgroundColor = resolveGifPanelThemeColor(context)
    val videoView = TextureView(context).apply {
        visibility = View.GONE
        isOpaque = true
        setBackgroundColor(themeBackgroundColor)
    }

    fun resetVideoBackdropColor() {
        frame.updateBackgroundColor(themeBackgroundColor)
        videoView.setBackgroundColor(themeBackgroundColor)
    }

    fun setVideoBackdropColor(color: Int) {
        frame.updateBackgroundColor(color, animate = true)
        videoView.setBackgroundColor(Color.rgb(Color.red(color), Color.green(color), Color.blue(color)))
    }
    /**
     * Android 11+ 的 TYPE_APPLICATION_OVERLAY 应从 display-associated WindowContext 获取 WindowManager。
     * 直接使用 IME Service Context 在部分 ROM 上会出现 addView 被系统拒绝或窗口不显示。
     */
    private val overlayWindowContext: Context by lazy {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val displayManager = context.getSystemService(android.hardware.display.DisplayManager::class.java)
                val display = displayManager?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                    ?: error("default display unavailable for GIF overlay")
                context.createDisplayContext(display)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            }.onFailure {
                android.util.Log.e("QJ_CUSTOM_GIF", "unable to create overlay WindowContext; fallback to service context", it)
            }.getOrElse { context }
        } else context
    }
    private val windowManager = overlayWindowContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var container: FrameLayout? = null
    private var popup: PopupWindow? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayAttached = false
    private var dismissing = false
    private var dismissNotified = false
    private val prefs = context.getSharedPreferences("gif_float_panel", Context.MODE_PRIVATE)
    val isShowing: Boolean get() = overlayAttached || popup?.isShowing == true
    var onDismiss: (() -> Unit)? = null

    fun show(anchor: View) {
        if (isShowing) {
            android.util.Log.w("QJ_CUSTOM_GIF", "show skipped: host already showing")
            return
        }
        check(anchor.isAttachedToWindow) { "GIF anchor detached before Window attach" }
        android.util.Log.i("QJ_CUSTOM_GIF", "host show begin anchor=${anchor.javaClass.simpleName} token=${anchor.windowToken != null} overlayPermission=${Settings.canDrawOverlays(context)}")
        dismissNotified = false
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
            updateWindow(rect)
        }
        frame.onGestureEnd = { save() }

        // PopupWindow dismiss 不会自动清除子 View 的 parent；重开时必须先从旧容器解绑。
        (videoView.parent as? FrameLayout)?.removeView(videoView)
        (frame.parent as? FrameLayout)?.removeView(frame)

        val content = FrameLayout(context).apply {
            setBackgroundColor(themeBackgroundColor)
            clipChildren = true
            clipToPadding = true
            addView(videoView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            addView(frame, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        container = content
        // 独立悬浮窗可能被系统/ROM 在服务仍存活时移除；不能只依赖主动 dismiss 回调。
        content.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                if (!dismissing && overlayAttached && container === content) {
                    android.util.Log.w("QJ_CUSTOM_GIF", "application overlay detached externally")
                    overlayAttached = false
                    overlayParams = null
                    detachContentViews()
                    notifyDismissed()
                }
            }
        })
        // IME 浮动键盘的 Window token 在部分系统上不能可靠地承载 PopupWindow 子窗口。
        // 已授权悬浮窗时改用独立 TYPE_APPLICATION_OVERLAY，避免依赖 IME decor 的 token；
        // 未授权时仍保留原 PopupWindow 路径，不额外强制用户授予权限。
        val useOverlay = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            Settings.canDrawOverlays(context)
        if (useOverlay) {
            val params = WindowManager.LayoutParams(
                width,
                height,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                this.x = x
                this.y = y
            }
            runCatching { windowManager.addView(content, params) }
                .onSuccess {
                    overlayParams = params
                    overlayAttached = true
                    android.util.Log.i("QJ_CUSTOM_GIF", "floating window attached mode=application_overlay x=$x y=$y w=$width h=$height")
                }
                .onFailure { error ->
                    android.util.Log.w("QJ_CUSTOM_GIF", "application overlay attach failed; fallback to PopupWindow", error)
                }
        }
        if (!overlayAttached) {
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
                notifyDismissed()
            }
            android.util.Log.i("QJ_CUSTOM_GIF", "floating window attach mode=popup anchor=" + anchor.javaClass.simpleName + " attached=" + anchor.isAttachedToWindow)
            try {
                window.showAtLocation(anchor.rootView, Gravity.TOP or Gravity.START, x, y)
                android.util.Log.i("QJ_CUSTOM_GIF", "PopupWindow showAtLocation returned isShowing=${window.isShowing}")
            } catch (error: Throwable) {
                popup = null
                android.util.Log.e("QJ_CUSTOM_GIF", "PopupWindow showAtLocation failed token=${anchor.rootView.windowToken != null}", error)
                throw error
            }
        }
    }

    /** 按视频实际分辨率设置首次浮窗尺寸；保留标题栏高度，视频内容区与源视频同宽高比。 */
    fun resizeForVideo(videoWidth: Int, videoHeight: Int) {
        if (!isShowing || videoWidth <= 0 || videoHeight <= 0) return
        val metrics = context.resources.displayMetrics
        val maxW = (metrics.widthPixels * 0.92f).toInt()
        val title = dp(40f).toInt()
        val maxContentH = (metrics.heightPixels * 0.68f).toInt().coerceAtLeast(dp(180f).toInt())
        val aspect = videoWidth.toFloat() / videoHeight.toFloat()
        var contentW = maxW.toFloat()
        var contentH = contentW / aspect
        if (contentH > maxContentH) {
            contentH = maxContentH.toFloat()
            contentW = contentH * aspect
        }
        val minW = dp(220f).toInt()
        val minH = dp(180f).toInt()
        val w = contentW.toInt().coerceIn(minW, maxW)
        val h = (contentH.toInt() + title).coerceIn(minH, metrics.heightPixels)
        val old = frame.windowRect
        val left = old.left.coerceIn(0, maxOf(0, metrics.widthPixels - w))
        val top = old.top.coerceIn(0, maxOf(0, metrics.heightPixels - h))
        val next = Rect(left, top, left + w, top + h)
        frame.windowRect.set(next)
        updateWindow(next)
        save()
    }

    fun dismiss() {
        if (dismissing) return
        dismissing = true
        try {
            save()
            if (overlayAttached) {
                overlayAttached = false
                overlayParams = null
                val view = container
                if (view?.isAttachedToWindow == true) {
                    runCatching { windowManager.removeViewImmediate(view) }
                }
                detachContentViews()
                notifyDismissed()
            } else {
                val current = popup
                popup = null
                if (current?.isShowing == true) runCatching { current.dismiss() }
                detachContentViews()
                notifyDismissed()
            }
        } finally {
            dismissing = false
        }
    }

    private fun notifyDismissed() {
        if (dismissNotified) return
        dismissNotified = true
        onDismiss?.invoke()
    }

    private fun updateWindow(rect: Rect) {
        if (overlayAttached) {
            val params = overlayParams ?: return
            params.x = rect.left
            params.y = rect.top
            params.width = rect.width()
            params.height = rect.height()
            runCatching { container?.let { windowManager.updateViewLayout(it, params) } }
                .onFailure { android.util.Log.e("QJ_CUSTOM_GIF", "floating overlay update failed", it) }
        } else {
            popup?.update(rect.left, rect.top, rect.width(), rect.height())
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
