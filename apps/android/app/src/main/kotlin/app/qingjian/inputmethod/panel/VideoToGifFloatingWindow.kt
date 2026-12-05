package app.qingjian.inputmethod.panel

import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.app.ActivityOptions
import android.app.PendingIntent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import app.qingjian.inputmethod.theme.Palette
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** GIF 浮窗初始化不能因主题 JNI 暂时不可用而失败；返回值固定为不透明 ARGB。 */
private fun resolveGifPanelThemeColor(context: Context): Int {
    val color = runCatching { Palette.of(context).board }.getOrElse { error ->
        android.util.Log.e("QJ_CUSTOM_GIF", "theme palette unavailable; use fallback background", error)
        0xFF2C2840.toInt()
    }
    return Color.rgb(Color.red(color), Color.green(color), Color.blue(color))
}

/**
 * Canvas 自绘浮窗框架。窗口几何由 VideoToGifFloatingWindow 管理，内容由上层通过绘制/触摸钩子接入。
 * 此类不创建独立 Window，不获取焦点，不改变输入法的输入连接。
 */
class VideoToGifFrameView(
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

    // CLEAR 只作用于 VideoToGifFrameView 自己的离屏层，露出其下方的 TextureView。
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
class VideoToGifFloatingWindow(
    private val context: Context,
    private val dp: (Float) -> Float,
) {
    val frame = VideoToGifFrameView(context, dp)
    /** ExoPlayer 渲染目标，位于 Canvas 浮窗内容层下方。 */
    private val themeBackgroundColor = resolveGifPanelThemeColor(context)
    val videoView = TextureView(context).apply {
        visibility = View.GONE
        // TextureView 不支持 background drawable；使用透明 Surface 让底层容器背景透出。
        // 视频帧本身仍正常不透明显示，未绘制区域由容器背景负责填充。
        isOpaque = false
    }

    fun resetVideoBackdropColor() {
        frame.updateBackgroundColor(themeBackgroundColor)
        container?.setBackgroundColor(themeBackgroundColor)
    }

    fun setVideoBackdropColor(color: Int) {
        val backdrop = Color.rgb(Color.red(color), Color.green(color), Color.blue(color))
        frame.updateBackgroundColor(backdrop, animate = true)
        container?.setBackgroundColor(backdrop)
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
            override fun onViewAttachedToWindow(view: View) {
                android.util.Log.i("QJ_CUSTOM_GIF", "overlay root attached")
            }

            override fun onViewDetachedFromWindow(view: View) {
                if (dismissing || !overlayAttached || container !== content) return
                android.util.Log.w(
                    "QJ_CUSTOM_GIF",
                    "application overlay detached externally; preserve editor and attempt reattach",
                )
                overlayAttached = false
                // ColorOS/Android may detach an application-overlay root during task/IME
                // transitions. A transient detach is not a user close: do not dispose the
                // ExoPlayer/editor or notify GifModule until a reattach attempt fails.
                Handler(Looper.getMainLooper()).postDelayed({
                    if (dismissing || container !== content || overlayAttached) return@postDelayed
                    runCatching {
                        windowManager.addView(content, paramsForReattach())
                    }.onSuccess {
                        overlayAttached = true
                        android.util.Log.i("QJ_CUSTOM_GIF", "application overlay reattached; editor preserved")
                    }.onFailure { error ->
                        android.util.Log.e(
                            "QJ_CUSTOM_GIF",
                            "application overlay reattach failed; closing editor",
                            error,
                        )
                        overlayParams = null
                        detachContentViews()
                        notifyDismissed()
                    }
                }, 220L)
            }

            private fun paramsForReattach(): WindowManager.LayoutParams =
                overlayParams ?: error("overlay layout params unavailable")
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

/**
 * 制作 GIF 的内容区（画在浮窗里）：视频预览、播放/暂停、旋转、选时间范围、制作并保存。
 *
 * 视频画面由 ExoPlayer 渲染到 host.videoView（TextureView，在浮窗最底层）；
 * 浮窗用 holeRect 把视频区域镂空，所以 Canvas 画的控件和选区叠在视频上面。
 *
 * 默认参数：10 帧/秒，最长边 320px，选区 0.5~10 秒。（可调参数和实时体积估算放到下一步）
 * 依赖：androidx.media3:media3-exoplayer:1.3.1
 */
class VideoToGifEditor(
    private val service: Context,
    private val host: VideoToGifFloatingWindow,
    private val dp: (Float) -> Float,
    private val onExit: () -> Unit,
) {
    companion object {
        const val FPS = 10
        const val MAX_SIDE = 320
        const val MIN_MS = 500L
        const val MAX_MS = 20_000L
        private const val ACCENT = 0xFFFF5CC8.toInt()
        private const val VIDEO_PICKER_REQUEST_CODE = 7319
    }

    private enum class State { IDLE, LOADING, READY, GENERATING, COMPLETE, FAILED }
    private enum class Btn { NONE, BACK, PLAY, ROTATE, MUTE, MAKE, CANCEL }

    private val frame get() = host.frame
    private val videoView get() = host.videoView
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val videoListener: (Uri) -> Unit = { uri -> open(uri) }

    private var activated = false
    private var disposed = false
    private var videoWindowSized = false

    /** 必须在浮窗已 attach 后调用，避免首次启动时 ExoPlayer 绑定尚未挂载的 TextureView。 */
    fun activate() {
        if (activated || disposed) return
        activated = true
        VideoSource.addListener(videoListener)
        VideoSource.takePending()?.let(::open)
    }

    fun openPicker() {
        android.util.Log.i(
            "QJ_CUSTOM_GIF",
            "openPicker begin disposed=$disposed hostShowing=${host.isShowing} thread=${Thread.currentThread().name} sdk=${Build.VERSION.SDK_INT}",
        )
        if (disposed) {
            android.util.Log.w("QJ_CUSTOM_GIF", "openPicker aborted: editor disposed")
            return
        }
        runCatching {
            val intent = Intent(service, VideoPickerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            // GIF 管理器运行在前台 Service + TYPE_APPLICATION_OVERLAY 中，没有 Activity 窗口。
            // Android 14+ 会限制 Service 直接 startActivity；通过 PendingIntent 显式声明 BAL 许可。
            val pendingIntent = PendingIntent.getActivity(
                service,
                VIDEO_PICKER_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val options = ActivityOptions.makeBasic().apply {
                if (Build.VERSION.SDK_INT >= 34) {
                    setPendingIntentCreatorBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                    )
                }
                if (Build.VERSION.SDK_INT >= 35) {
                    setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                    )
                }
            }
            android.util.Log.i("QJ_CUSTOM_GIF", "sending video picker PendingIntent")
            pendingIntent.send(service, 0, null, null, null, null, options.toBundle())
            android.util.Log.i("QJ_CUSTOM_GIF", "video picker PendingIntent.send returned successfully")
        }.onFailure { error ->
            android.util.Log.e(
                "QJ_CUSTOM_GIF",
                "video picker launch failed: ${error.javaClass.simpleName}: ${error.message}",
                error,
            )
            Toast.makeText(service, "无法打开视频选择器，请重试", Toast.LENGTH_SHORT).show()
        }
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        close()
        if (activated) VideoSource.removeListener(videoListener)
        activated = false
        worker.shutdownNow()
    }

    private var state = State.IDLE
    private var player: ExoPlayer? = null
    private var srcUri: Uri? = null
    private var durationMs = 0L
    private var vw = 0                     // 画面宽高（已按视频自带旋转摆正）
    private var vh = 0
    private var startMs = 0L
    private var endMs = 0L
    private var posMs = 0L
    private var rot = 0                    // 用户旋转角度：0 / 90 / 180 / 270
    private var playing = false
    private var ended = false
    private var muted = false
    private var createdFile: File? = null

    // 制作进度
    private var progress = 0f
    private var progressText = ""
    private var generation = 0L
    private var generationCancel: AtomicBoolean? = null

    // 每次 draw 重新计算的控件位置
    private val backRect = RectF()
    private val playRect = RectF()
    private val rotRect = RectF()
    private val muteRect = RectF()
    private val makeRect = RectF()
    private val cancelRect = RectF()
    private val videoArea = RectF()
    private val hole = RectF()
    private var trackL = 0f
    private var trackR = 0f
    private var tlTop = 0f
    private var tlH = 0f
    private var lastLayoutKey = ""

    private var pressed = Btn.NONE
    private var drag = 0                   // 0 无，1 起点，2 终点，3 拖动播放位置

    private val tmp = RectF()
    private val path = Path()
    private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26FFFFFF }
    private val btnPressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF2FFFFFF.toInt(); style = Paint.Style.STROKE
        strokeWidth = dp(2.2f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt() }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val knobRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ACCENT; style = Paint.Style.STROKE; strokeWidth = dp(2.5f)
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); strokeWidth = dp(2f)
    }
    private val dimPaint = Paint().apply { color = 0xB0000000.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = dp(13f)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAAFFFFFF.toInt(); textSize = dp(12f)
    }

    // ------------------------------------------------------------ 生命周期

    fun open(uri: Uri) {
        close()
        host.resetVideoBackdropColor()
        srcUri = uri
        state = State.LOADING
        durationMs = 0L; vw = 0; vh = 0
        startMs = 0L; endMs = 0L; posMs = 0L
        rot = 0; playing = false; ended = false
        videoWindowSized = false
        createdFile = null
        pressed = Btn.NONE; drag = 0
        lastLayoutKey = ""

        val p = ExoPlayer.Builder(service).build()
        player = p
        // 先让 TextureView 进入可见且有尺寸的状态，再绑定 ExoPlayer；否则它在 GONE/1×1 时
        // 可能拿不到 SurfaceTexture，导致 STATE_READY/视频尺寸回调无法驱动后续布局。
        videoView.visibility = View.VISIBLE
        videoView.rotation = 0f
        videoView.layoutParams = (videoView.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)).apply {
            width = FrameLayout.LayoutParams.MATCH_PARENT
            height = FrameLayout.LayoutParams.MATCH_PARENT
            leftMargin = 0
            topMargin = 0
        }
        p.volume = if (muted) 0f else 1f
        p.addListener(listener)
        p.setMediaItem(MediaItem.fromUri(uri))
        // 等 TextureView 完成首轮测量再绑定 Surface，避免首次打开时用 0×0/占位尺寸创建视频输出。
        videoView.post { bindPlayerWhenReady(p) }
        frame.invalidate()
    }

    private fun bindPlayerWhenReady(p: ExoPlayer, attempts: Int = 0) {
        if (player !== p) return
        if (videoView.width <= 0 || videoView.height <= 0) {
            if (attempts < 30) {
                videoView.postOnAnimation { bindPlayerWhenReady(p, attempts + 1) }
            } else {
                p.removeListener(listener)
                runCatching { p.clearVideoTextureView(videoView) }
                p.release()
                player = null
                state = State.FAILED
                frame.invalidate()
            }
            return
        }
        runCatching {
            p.setVideoTextureView(videoView)
            p.prepare()
        }.onFailure {
            if (player === p) {
                state = State.FAILED
                frame.invalidate()
            }
        }
    }

    /** 离开制作界面或浮窗关闭时调用：释放播放器，撤掉视频层 */
    fun close() {
        generation++
        generationCancel?.set(true)
        generationCancel = null
        playing = false
        frame.removeCallbacks(tick)
        player?.let {
            it.removeListener(listener)
            // 主动解除 TextureView 输出目标，避免 SurfaceTexture 被旧播放器继续持有。
            runCatching { it.clearVideoTextureView(videoView) }
            it.release()
        }
        player = null
        state = State.IDLE
        lastLayoutKey = ""
        frame.holeRect = null
        videoView.visibility = View.GONE
    }

    private fun exit() {
        close()
        onExit()
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = player ?: return
            if (playbackState == Player.STATE_READY && durationMs == 0L && p.duration > 0) {
                durationMs = p.duration
                startMs = 0L
                endMs = min(durationMs, 5_000L)
                posMs = 0L
                state = State.READY
            }
            if (playbackState == Player.STATE_ENDED) {
                playing = false
                ended = true
            }
            frame.invalidate()
        }

        override fun onRenderedFirstFrame() {
            // 首帧进入 TextureView 后采样缩略图中心画面，作为视频周围留白与浮窗底色。
            videoView.post {
                val bitmap = runCatching { videoView.getBitmap(16, 16) }.getOrNull() ?: return@post
                try {
                    var red = 0L
                    var green = 0L
                    var blue = 0L
                    var count = 0L
                    for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                        val pixel = bitmap.getPixel(x, y)
                        if (android.graphics.Color.alpha(pixel) < 16) continue
                        red += android.graphics.Color.red(pixel)
                        green += android.graphics.Color.green(pixel)
                        blue += android.graphics.Color.blue(pixel)
                        count++
                    }
                    if (count > 0L && player != null) {
                        host.setVideoBackdropColor(android.graphics.Color.rgb(
                            (red / count).toInt(),
                            (green / count).toInt(),
                            (blue / count).toInt(),
                        ))
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            vw = videoSize.width
            vh = videoSize.height
            // 首次拿到真实视频尺寸时，浮窗按视频宽高比调整；后续用户四角缩放不再被播放器回调覆盖。
            if (vw > 0 && vh > 0 && !videoWindowSized) {
                videoWindowSized = true
                host.resizeForVideo(vw, vh)
            }
            frame.invalidate()
        }

        override fun onPlayerError(error: PlaybackException) {
            state = State.FAILED
            frame.invalidate()
        }
    }

    // ------------------------------------------------------------ 播放控制

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (!playing) return
            posMs = p.currentPosition
            if (posMs >= endMs || ended) {                 // 播到选区结尾：停住并回到选区开头
                p.pause()
                p.seekTo(startMs)
                posMs = startMs
                playing = false
                ended = true
            }
            frame.invalidate()
            if (playing) frame.postOnAnimation(this)
        }
    }

    private fun togglePlay() {
        val p = player ?: return
        if (playing) {
            p.pause()
            playing = false
        } else {
            if (ended || posMs < startMs || posMs >= endMs - 50) {   // 播完后再点：从选区开头重新播放
                p.seekTo(startMs)
                posMs = startMs
            }
            ended = false
            p.play()
            playing = true
            frame.postOnAnimation(tick)
        }
        frame.invalidate()
    }

    private fun seekPreview(ms: Long) {
        player?.let {
            it.pause()
            it.seekTo(ms)
        }
        playing = false
        ended = false
        posMs = ms
    }

    private fun rotate() {
        rot = (rot + 90) % 360
        frame.invalidate()
    }

    // ------------------------------------------------------------ 制作

    private fun make() {
        val uri = srcUri ?: return
        player?.pause()
        playing = false
        val s = startMs
        val e = endMs
        val r = rot
        state = State.GENERATING
        progress = 0f
        progressText = "准备中"
        val token = ++generation
        val cancel = AtomicBoolean(false)
        generationCancel = cancel

        val out = runCatching { GifLibrary.newFile(service) }.getOrElse {
            state = State.READY
            Toast.makeText(service, "无法创建 GIF 文件：${it.message ?: "存储不可用"}", Toast.LENGTH_SHORT).show()
            frame.invalidate()
            return
        }
        val tmpFile = File(out.path + ".tmp")
        worker.execute {
            var done = false
            var error: String? = null
            try {
                done = GifExporter.export(
                    service, uri, s, e, r, FPS, MAX_SIDE, tmpFile,
                    onProgress = { pr, txt ->
                        main.post { if (token == generation) { progress = pr; progressText = txt; frame.invalidate() } }
                    },
                    isCancelled = { cancel.get() || Thread.currentThread().isInterrupted },
                )
                if (cancel.get()) done = false
                if (done) done = tmpFile.renameTo(out)
                if (cancel.get()) { out.delete(); done = false }
            } catch (t: Throwable) {
                error = t.message ?: "未知错误"
            }
            if (!done) tmpFile.delete()
            main.post {
                if (token != generation || state != State.GENERATING) return@post   // 旧任务不得覆盖新一轮界面状态
                generationCancel = null
                if (done) {
                    createdFile = out
                    state = State.COMPLETE
                    progress = 1f
                    progressText = "制作完成"
                    GifLibrary.notifyChanged(service)
                    Toast.makeText(service, "已保存到 GIF 面板", Toast.LENGTH_SHORT).show()
                    frame.invalidate()
                } else {
                    state = State.READY
                    Toast.makeText(
                        service,
                        if (error != null) "制作失败：$error" else "已取消",
                        Toast.LENGTH_SHORT
                    ).show()
                    frame.invalidate()
                }
            }
        }
    }

    // ------------------------------------------------------------ 绘制

    /** 在 VideoToGifFrameView 绘制背景前调用，先完成视频层布局与透明区域。 */
    fun prepareVideoLayout(area: RectF) {
        videoArea.set(area)
        updateVideoLayout()
    }

    fun draw(canvas: Canvas, area: RectF) {
        // 窗口越窄，操作控件越紧凑；布局始终在窗口内，不让按钮互相覆盖。
        val uiScale = (area.width() / dp(340f)).coerceIn(0.72f, 1f)
        val pad = dp(8f) * uiScale
        val rowH = dp(44f) * uiScale
        val btn = dp(40f) * uiScale
        val gap = dp(4f) * uiScale
        val infoH = dp(20f)
        tlH = dp(36f)

        val controlsTop = area.bottom - pad - rowH
        tlTop = controlsTop - gap - tlH
        val infoTop = tlTop - infoH
        videoArea.set(area)

        val rowCy = controlsTop + rowH / 2f
        var x = area.left + pad
        backRect.set(x, rowCy - btn / 2f, x + btn, rowCy + btn / 2f); x += btn + dp(6f) * uiScale
        playRect.set(x, rowCy - btn / 2f, x + btn, rowCy + btn / 2f); x += btn + dp(6f) * uiScale
        rotRect.set(x, rowCy - btn / 2f, x + btn, rowCy + btn / 2f)
        // 静音独立放在预览区右上角，窄窗口下也不会与“制作 GIF”按钮重叠。
        muteRect.set(area.right - pad - btn, area.top + pad, area.right - pad, area.top + pad + btn)
        val mw = dp(104f) * uiScale
        val mh = dp(38f) * uiScale
        makeRect.set(area.right - pad - mw, rowCy - mh / 2f, area.right - pad, rowCy + mh / 2f)
        trackL = area.left + pad + dp(12f)
        trackR = area.right - pad - dp(12f)

        when (state) {
            State.IDLE -> {
                centerText(canvas, area, "点击选择视频")
                drawBack(canvas)
            }
            State.LOADING -> {
                centerText(canvas, area, "正在读取视频…")
                drawBack(canvas)
            }
            State.FAILED -> {
                centerText(canvas, area, "视频无法读取，请返回重新选择")
                drawBack(canvas)
            }
            State.READY, State.GENERATING, State.COMPLETE -> {
                drawTimeline(canvas, area, infoTop)
                drawControls(canvas)
                if (state == State.GENERATING) drawGenerating(canvas, area)
            }
        }
    }

    private fun centerText(canvas: Canvas, area: RectF, text: String) {
        val w = textPaint.measureText(text)
        canvas.drawText(text, area.centerX() - w / 2f, area.centerY(), textPaint)
    }

    /** 视频层覆盖整个内容区，等比完整容纳；标题栏由上层 Canvas 单独绘制。 */
    private fun updateVideoLayout() {
        // LOADING 阶段也先铺满内容区，视频准备完成后只更新裁切矩阵，不切换到独立预览页。
        val ready = state != State.IDLE && state != State.FAILED && vw > 0 && vh > 0
        if (!ready) {
            frame.holeRect = null
            return
        }
        val areaW = videoArea.width().coerceAtLeast(1f)
        val areaH = videoArea.height().coerceAtLeast(1f)
        val transform = Matrix().apply {
            // TextureView 的 buffer 坐标以视频尺寸为准；先应用视频旋转，再按较小缩放比完整容纳。
            // 使用 min 而不是 max：完整保留视频四边，不裁剪、不拉伸，空余区域显示浮窗底色。
            setRotate(rot.toFloat(), vw / 2f, vh / 2f)
            val rotated = RectF(0f, 0f, vw.toFloat(), vh.toFloat())
            mapRect(rotated)
            val fitScale = minOf(areaW / rotated.width().coerceAtLeast(1f), areaH / rotated.height().coerceAtLeast(1f))
            postTranslate(-rotated.left, -rotated.top)
            postScale(fitScale, fitScale)
            postTranslate(
                (areaW - rotated.width() * fitScale) / 2f,
                (areaH - rotated.height() * fitScale) / 2f,
            )
        }
        hole.set(videoArea)
        frame.holeRect = hole
        val w = areaW.toInt().coerceAtLeast(1)
        val h = areaH.toInt().coerceAtLeast(1)
        val l = videoArea.left.toInt()
        val t = videoArea.top.toInt()
        // 视频尺寸也属于变换缓存键；某些容器先回调占位尺寸、随后才回调真实尺寸。
        val key = "$w,$h,$l,$t,$vw,$vh,$rot"
        if (key != lastLayoutKey) {
            lastLayoutKey = key
            frame.post {
                val lp = (videoView.layoutParams as? FrameLayout.LayoutParams)
                    ?: FrameLayout.LayoutParams(w, h)
                lp.width = w
                lp.height = h
                lp.leftMargin = l
                lp.topMargin = t
                videoView.layoutParams = lp
                videoView.rotation = 0f
                videoView.setTransform(transform)
                videoView.visibility = View.VISIBLE
            }
        }
    }

    private fun drawTimeline(canvas: Canvas, area: RectF, infoTop: Float) {
        // 文字信息
        val frames = (((endMs - startMs) * FPS) / 1000f).roundToInt().coerceIn(1, 200)
        val left = "${fmt(startMs)} – ${fmt(endMs)}"
        val right = if (state == State.COMPLETE) "已保存 · ${formatBytes(createdFile?.length() ?: 0L)}" else
            String.format(Locale.US, "%.1f 秒 · 约 %d 帧", (endMs - startMs) / 1000f, frames)
        val baseY = infoTop + dp(15f)
        canvas.drawText(left, trackL, baseY, subTextPaint)
        canvas.drawText(right, trackR - subTextPaint.measureText(right), baseY, subTextPaint)

        // 轨道、选区、播放位置、两端手柄
        val cy = tlTop + tlH / 2f
        tmp.set(trackL, cy - dp(3f), trackR, cy + dp(3f))
        canvas.drawRoundRect(tmp, dp(3f), dp(3f), trackPaint)

        val xs = xOf(startMs)
        val xe = xOf(endMs)
        tmp.set(xs, cy - dp(5f), xe, cy + dp(5f))
        canvas.drawRoundRect(tmp, dp(5f), dp(5f), selPaint)

        val xp = xOf(posMs.coerceIn(startMs, endMs))
        canvas.drawLine(xp, cy - dp(13f), xp, cy + dp(13f), headPaint)

        canvas.drawCircle(xs, cy, dp(10f), knobPaint)
        canvas.drawCircle(xs, cy, dp(10f), knobRing)
        canvas.drawCircle(xe, cy, dp(10f), knobPaint)
        canvas.drawCircle(xe, cy, dp(10f), knobRing)
    }

    private fun drawControls(canvas: Canvas) {
        drawBack(canvas)

        circle(canvas, playRect, pressed == Btn.PLAY)
        val cx = playRect.centerX()
        val cy = playRect.centerY()
        val d = dp(8f)
        if (playing) {
            tmp.set(cx - d * 0.85f, cy - d, cx - d * 0.2f, cy + d)
            canvas.drawRoundRect(tmp, dp(1.5f), dp(1.5f), iconFill)
            tmp.set(cx + d * 0.2f, cy - d, cx + d * 0.85f, cy + d)
            canvas.drawRoundRect(tmp, dp(1.5f), dp(1.5f), iconFill)
        } else {
            path.reset()
            path.moveTo(cx - d * 0.6f, cy - d)
            path.lineTo(cx - d * 0.6f, cy + d)
            path.lineTo(cx + d, cy)
            path.close()
            canvas.drawPath(path, iconFill)
        }

        circle(canvas, rotRect, pressed == Btn.ROTATE)
        drawRotateIcon(canvas, rotRect.centerX(), rotRect.centerY())

        circle(canvas, muteRect, pressed == Btn.MUTE)
        drawMuteIcon(canvas, muteRect.centerX(), muteRect.centerY(), muted)

        val r = makeRect.height() / 2f
        selPaint.alpha = if (pressed == Btn.MAKE) 200 else 255
        canvas.drawRoundRect(makeRect, r, r, selPaint)
        selPaint.alpha = 255
        val label = if (state == State.COMPLETE) "再次制作" else "制作 GIF"
        canvas.drawText(
            label, makeRect.centerX() - textPaint.measureText(label) / 2f,
            makeRect.centerY() + dp(4.5f), textPaint
        )
    }

    private fun drawBack(canvas: Canvas) {
        circle(canvas, backRect, pressed == Btn.BACK)
        val cx = backRect.centerX()
        val cy = backRect.centerY()
        val d = dp(7f)
        path.reset()
        path.moveTo(cx + d * 0.4f, cy - d)
        path.lineTo(cx - d * 0.6f, cy)
        path.lineTo(cx + d * 0.4f, cy + d)
        canvas.drawPath(path, iconPaint)
    }

    private fun circle(canvas: Canvas, r: RectF, isPressed: Boolean) {
        canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2f, if (isPressed) btnPressPaint else btnPaint)
    }

    private fun drawMuteIcon(c: Canvas, cx: Float, cy: Float, isMuted: Boolean) {
        val d = dp(7f)
        path.reset()
        path.moveTo(cx - d, cy - d * 0.45f)
        path.lineTo(cx - d * 0.35f, cy - d * 0.45f)
        path.lineTo(cx + d * 0.45f, cy - d)
        path.lineTo(cx + d * 0.45f, cy + d)
        path.lineTo(cx - d * 0.35f, cy + d * 0.45f)
        path.lineTo(cx - d, cy + d * 0.45f)
        path.close()
        c.drawPath(path, iconFill)
        if (isMuted) {
            c.drawLine(cx + d * 0.7f, cy - d * 0.8f, cx + d * 1.5f, cy + d * 0.8f, iconPaint)
            c.drawLine(cx + d * 1.5f, cy - d * 0.8f, cx + d * 0.7f, cy + d * 0.8f, iconPaint)
        } else {
            tmp.set(cx + d * 0.45f, cy - d * 0.7f, cx + d * 1.8f, cy + d * 0.7f)
            c.drawArc(tmp, -55f, 110f, false, iconPaint)
        }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes <= 0L -> "0 B"
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024f)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024f * 1024f))
    }

    private fun drawRotateIcon(c: Canvas, cx: Float, cy: Float) {
        val r = dp(8f)
        tmp.set(cx - r, cy - r, cx + r, cy + r)
        c.drawArc(tmp, -60f, 270f, false, iconPaint)             // 顺时针 270° 的圆弧
        val endDeg = 210.0 * PI / 180.0
        val ex = cx + r * cos(endDeg).toFloat()
        val ey = cy + r * sin(endDeg).toFloat()
        val tDeg = 300.0 * PI / 180.0                             // 圆弧末端的顺时针切线方向
        val tx = cos(tDeg).toFloat()
        val ty = sin(tDeg).toFloat()
        path.reset()
        path.moveTo(ex + tx * dp(5f), ey + ty * dp(5f))
        path.lineTo(ex - ty * dp(4f), ey + tx * dp(4f))
        path.lineTo(ex + ty * dp(4f), ey - tx * dp(4f))
        path.close()
        c.drawPath(path, iconFill)
    }

    private fun drawGenerating(canvas: Canvas, area: RectF) {
        canvas.drawRect(area, dimPaint)
        val barW = area.width() * 0.7f
        val bx = area.centerX() - barW / 2f
        val by = area.centerY()
        tmp.set(bx, by - dp(4f), bx + barW, by + dp(4f))
        canvas.drawRoundRect(tmp, dp(4f), dp(4f), trackPaint)
        tmp.set(bx, by - dp(4f), bx + barW * progress.coerceIn(0f, 1f), by + dp(4f))
        canvas.drawRoundRect(tmp, dp(4f), dp(4f), selPaint)

        val label = "$progressText · ${(progress * 100).toInt()}%"
        canvas.drawText(label, area.centerX() - textPaint.measureText(label) / 2f, by - dp(14f), textPaint)

        val cw = dp(96f)
        val ch = dp(36f)
        cancelRect.set(area.centerX() - cw / 2f, by + dp(22f), area.centerX() + cw / 2f, by + dp(22f) + ch)
        canvas.drawRoundRect(cancelRect, ch / 2f, ch / 2f, if (pressed == Btn.CANCEL) btnPressPaint else btnPaint)
        val t = "取消"
        canvas.drawText(t, cancelRect.centerX() - textPaint.measureText(t) / 2f, cancelRect.centerY() + dp(4.5f), textPaint)
    }

    private fun xOf(ms: Long): Float =
        if (durationMs <= 0L) trackL else trackL + (trackR - trackL) * ms / durationMs

    private fun fmt(ms: Long): String {
        val m = ms / 60_000
        val s = (ms % 60_000) / 1000f
        return String.format(Locale.US, "%d:%04.1f", m, s)
    }

    // ------------------------------------------------------------ 触摸

    fun onTouch(e: MotionEvent, area: RectF): Boolean {
        val x = e.x
        val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = Btn.NONE
                drag = 0
                if (state == State.GENERATING) {
                    if (cancelRect.contains(x, y)) pressed = Btn.CANCEL
                } else {
                    when {
                        backRect.contains(x, y) -> pressed = Btn.BACK
                        (state == State.IDLE || state == State.FAILED) && videoArea.contains(x, y) -> pressed = Btn.BACK
                        state != State.READY && state != State.COMPLETE -> Unit
                        playRect.contains(x, y) -> pressed = Btn.PLAY
                        rotRect.contains(x, y) -> pressed = Btn.ROTATE
                        muteRect.contains(x, y) -> pressed = Btn.MUTE
                        makeRect.contains(x, y) -> pressed = Btn.MAKE
                        durationMs > 0 && y >= tlTop - dp(8f) && y <= tlTop + tlH + dp(8f) -> {
                            val dS = abs(x - xOf(startMs))
                            val dE = abs(x - xOf(endMs))
                            val reach = dp(22f)
                            drag = when {
                                dS <= reach && dS <= dE -> 1
                                dE <= reach -> 2
                                else -> 3
                            }
                            applyDrag(x)
                        }
                    }
                }
                frame.invalidate()
            }

            MotionEvent.ACTION_MOVE -> if (drag != 0) applyDrag(x)

            MotionEvent.ACTION_UP -> {
                val b = pressed
                pressed = Btn.NONE
                drag = 0
                when (b) {
                    Btn.BACK -> if (backRect.contains(x, y) ||
                        ((state == State.IDLE || state == State.FAILED) && videoArea.contains(x, y))) openPicker()
                    Btn.PLAY -> if (playRect.contains(x, y)) togglePlay()
                    Btn.ROTATE -> if (rotRect.contains(x, y)) rotate()
                    Btn.MUTE -> if (muteRect.contains(x, y)) {
                        muted = !muted
                        player?.volume = if (muted) 0f else 1f
                    }
                    Btn.MAKE -> if (makeRect.contains(x, y)) make()
                    Btn.CANCEL -> if (cancelRect.contains(x, y)) generationCancel?.set(true)
                    Btn.NONE -> Unit
                }
                frame.invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                pressed = Btn.NONE
                drag = 0
                frame.invalidate()
            }
        }
        return true
    }

    private fun applyDrag(x: Float) {
        if (durationMs <= 0L || trackR <= trackL) return
        val ratio = ((x - trackL) / (trackR - trackL)).coerceIn(0f, 1f)
        val ms = (ratio * durationMs).toLong()
        when (drag) {
            1 -> {                                         // 起点：不能晚于终点-0.5s，也不能早于终点-10s
                startMs = ms.coerceIn(maxOf(0L, endMs - MAX_MS), endMs - MIN_MS)
                seekPreview(startMs)
            }
            2 -> {                                         // 终点
                endMs = ms.coerceIn(startMs + MIN_MS, min(durationMs, startMs + MAX_MS))
                seekPreview(endMs)
            }
            3 -> seekPreview(ms.coerceIn(startMs, endMs))
        }
        frame.invalidate()
    }
}
