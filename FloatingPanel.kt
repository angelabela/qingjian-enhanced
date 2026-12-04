import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.PopupWindow
import kotlin.math.hypot

/**
 * Canvas 自绘的浮窗：标题栏 + 关闭按钮；按住标题栏拖动；按住四个角缩放（四角没有图标，只有热区）。
 * 内容区 = 标题栏以下的整个窗口（不留边距），内容由 contentDraw / contentTouch 自己画、自己处理。
 *
 * 视图层次（FloatingPanelHost.root）：最底层是视频 TextureView，上面是本视图。
 * 本视图用 holeRect 把视频区域镂空，露出下面的视频；控件和标签画在本视图上，所以总是盖在视频之上。
 */
class FloatingFrameView(
    context: Context,
    private val dp: (Float) -> Float,
) : View(context) {

    var title = ""
    var onClose: (() -> Unit)? = null

    /** 拖动或缩放过程中，传入新的窗口矩形（屏幕坐标）；宿主负责真正移动窗口 */
    var onRectChange: ((Rect) -> Unit)? = null
    var onGestureEnd: (() -> Unit)? = null

    /** 内容区绘制与触摸；area 是内容区矩形（= 标题栏以下的整个窗口，视图坐标） */
    var contentDraw: ((Canvas, RectF) -> Unit)? = null
    var contentTouch: ((MotionEvent, RectF) -> Boolean)? = null

    /** 当前窗口矩形（屏幕坐标），由宿主写入 */
    val windowRect = Rect()

    /** 镂空区域（视图坐标）：窗口底色不画这块，露出下面的视频 */
    var holeRect: RectF? = null

    /** 窗口底色。放视频时用纯黑，视频比例不同的地方就是黑边 */
    var bodyColor: Int = 0xF01E1B2B.toInt()

    var minWidthDp = 300f
    var minHeightDp = 400f

    private val minW get() = dp(minWidthDp).toInt()
    private val minH get() = dp(minHeightDp).toInt()
    private val screenW get() = resources.displayMetrics.widthPixels
    private val screenH get() = resources.displayMetrics.heightPixels

    private val titleH get() = dp(40f)
    private val cornerR get() = dp(22f)          // 四角缩放热区：以角点为圆心的圆形区域

    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2C2840.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(1f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = dp(15f)
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDDFFFFFF.toInt(); style = Paint.Style.STROKE
        strokeWidth = dp(2f); strokeCap = Paint.Cap.ROUND
    }
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }

    private val content = RectF()
    private val closeRect = RectF()

    private enum class Mode { NONE, DRAG, RESIZE, CLOSE, CONTENT }

    private var mode = Mode.NONE
    private var closePressed = false
    private var rl = false
    private var rt = false
    private var rr = false
    private var rb = false
    private var downRawX = 0f
    private var downRawY = 0f
    private val downRect = Rect()

    private fun layoutRects() {
        val w = width.toFloat()
        val h = height.toFloat()
        content.set(0f, titleH, w, h)
        // 关闭按钮离开右上角缩放热区，避免互相抢手势
        val right = w - cornerR - dp(2f)
        val size = dp(32f)
        closeRect.set(right - size, (titleH - size) / 2f, right, (titleH + size) / 2f)
    }

    override fun onDraw(canvas: Canvas) {
        layoutRects()
        val w = width.toFloat()
        val h = height.toFloat()
        val r = dp(14f)

        canvas.save()
        holeRect?.let { canvas.clipOutRect(it) }

        bodyPaint.color = bodyColor
        canvas.drawRoundRect(0f, 0f, w, h, r, r, bodyPaint)

        // 标题栏：顶部圆角、底部直边
        canvas.save()
        canvas.clipRect(0f, 0f, w, titleH)
        canvas.drawRoundRect(0f, 0f, w, titleH + r, r, r, titleBgPaint)
        canvas.restore()

        val fm = textPaint.fontMetrics
        canvas.drawText(title, dp(16f), titleH / 2f - (fm.ascent + fm.descent) / 2f, textPaint)

        if (closePressed) canvas.drawCircle(closeRect.centerX(), closeRect.centerY(), dp(14f), pressPaint)
        val cx = closeRect.centerX()
        val cy = closeRect.centerY()
        val d = dp(5f)
        canvas.drawLine(cx - d, cy - d, cx + d, cy + d, iconPaint)
        canvas.drawLine(cx - d, cy + d, cx + d, cy - d, iconPaint)

        // 缩放时边框变亮，作为反馈（四角本身没有图标）
        borderPaint.color = if (mode == Mode.RESIZE) 0x99FFFFFF.toInt() else 0x33FFFFFF
        val half = borderPaint.strokeWidth / 2f
        canvas.drawRoundRect(half, half, w - half, h - half, r, r, borderPaint)
        canvas.restore()

        canvas.save()
        canvas.clipRect(content)
        contentDraw?.invoke(canvas, content)
        canvas.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                layoutRects()
                downRawX = e.rawX
                downRawY = e.rawY
                downRect.set(windowRect)
                val x = e.x
                val y = e.y
                val w = width.toFloat()
                val h = height.toFloat()

                val nearL = hypot(x, y) <= cornerR || hypot(x, y - h) <= cornerR
                val nearR = hypot(x - w, y) <= cornerR || hypot(x - w, y - h) <= cornerR
                val nearT = hypot(x, y) <= cornerR || hypot(x - w, y) <= cornerR
                val nearB = hypot(x, y - h) <= cornerR || hypot(x - w, y - h) <= cornerR

                when {
                    (nearL || nearR) && (nearT || nearB) -> {      // 先判四角
                        mode = Mode.RESIZE
                        rl = nearL; rr = nearR; rt = nearT; rb = nearB
                    }
                    closeRect.contains(x, y) -> { mode = Mode.CLOSE; closePressed = true }
                    y < titleH -> mode = Mode.DRAG
                    else -> {
                        mode = Mode.CONTENT
                        contentTouch?.invoke(e, content)
                    }
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                // 用屏幕坐标算位移：窗口在动，本地坐标会变，用 rawX/rawY 才不会反馈抖动
                val dx = (e.rawX - downRawX).toInt()
                val dy = (e.rawY - downRawY).toInt()
                when (mode) {
                    Mode.DRAG -> dragTo(dx, dy)
                    Mode.RESIZE -> resizeBy(dx, dy)
                    Mode.CLOSE -> {
                        val inside = closeRect.contains(e.x, e.y)
                        if (inside != closePressed) { closePressed = inside; invalidate() }
                    }
                    Mode.CONTENT -> contentTouch?.invoke(e, content)
                    Mode.NONE -> Unit
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val up = e.actionMasked == MotionEvent.ACTION_UP
                when (mode) {
                    Mode.CLOSE -> if (up && closePressed) onClose?.invoke()
                    Mode.DRAG, Mode.RESIZE -> onGestureEnd?.invoke()
                    Mode.CONTENT -> contentTouch?.invoke(e, content)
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
        val x = (downRect.left + dx).coerceIn(0, maxOf(0, screenW - w))
        val y = (downRect.top + dy).coerceIn(0, maxOf(0, screenH - h))
        onRectChange?.invoke(Rect(x, y, x + w, y + h))
    }

    private fun resizeBy(dx: Int, dy: Int) {
        var l = downRect.left
        var t = downRect.top
        var r = downRect.right
        var b = downRect.bottom

        // 固定对角不动，只改被按住的两条边；限制最小尺寸和屏幕范围
        if (rl) l = clampTo(downRect.left + dx, maxOf(0, r - screenW), r - minW)
        if (rr) r = clampTo(downRect.right + dx, l + minW, minOf(screenW, l + screenW))
        if (rt) t = clampTo(downRect.top + dy, maxOf(0, b - screenH), b - minH)
        if (rb) b = clampTo(downRect.bottom + dy, t + minH, minOf(screenH, t + screenH))

        onRectChange?.invoke(Rect(l, t, r, b))
    }

    private fun clampTo(v: Int, lo: Int, hi: Int): Int = v.coerceIn(lo, maxOf(lo, hi))
}

/** 管理 PopupWindow：显示、移动、缩放、记住位置和大小；root 里最底层是视频 TextureView */
class FloatingPanelHost(
    private val context: Context,
    private val dp: (Float) -> Float,
    prefsName: String = "gif_maker_panel",
) {
    val frame = FloatingFrameView(context, dp)

    /** 视频预览层：在 frame 下面，frame 用 holeRect 镂空露出它 */
    val videoView = TextureView(context).apply { visibility = View.GONE }

    val root = FrameLayout(context).apply {
        addView(videoView, FrameLayout.LayoutParams(1, 1))
        addView(
            frame,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        // 整个窗口（含视频）裁成圆角
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, dp(14f))
            }
        }
        clipToOutline = true
    }

    /** 浮窗关闭时回调（点关闭按钮或调用 dismiss），用来释放内容模块的资源 */
    var onDismissed: (() -> Unit)? = null

    var defaultWidthDp = 340f
    var defaultHeightDp = 460f

    private var popup: PopupWindow? = null
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    val isShowing get() = popup?.isShowing == true

    fun show(anchor: View) {
        if (isShowing) return
        val dm = context.resources.displayMetrics
        val minW = dp(frame.minWidthDp).toInt()
        val minH = dp(frame.minHeightDp).toInt()
        val defW = minOf((dm.widthPixels * 0.92f).toInt(), dp(defaultWidthDp).toInt())
        val defH = minOf((dm.heightPixels * 0.8f).toInt(), dp(defaultHeightDp).toInt())

        val w = prefs.getInt("w", defW).coerceIn(minW, maxOf(minW, dm.widthPixels))
        val h = prefs.getInt("h", defH).coerceIn(minH, maxOf(minH, dm.heightPixels))
        val x = prefs.getInt("x", (dm.widthPixels - w) / 2).coerceIn(0, maxOf(0, dm.widthPixels - w))
        val y = prefs.getInt("y", (dm.heightPixels * 0.12f).toInt()).coerceIn(0, maxOf(0, dm.heightPixels - h))

        frame.windowRect.set(x, y, x + w, y + h)
        frame.onClose = { dismiss() }
        frame.onRectChange = { r ->
            frame.windowRect.set(r)
            popup?.update(r.left, r.top, r.width(), r.height())
        }
        frame.onGestureEnd = { save() }

        popup = PopupWindow(root, w, h, false).apply {
            isFocusable = false                       // 不抢输入框焦点
            isOutsideTouchable = false
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            isClippingEnabled = false                 // 允许按屏幕坐标自由移动
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            showAtLocation(anchor, Gravity.TOP or Gravity.START, x, y)
        }
    }

    fun dismiss() {
        if (popup == null) return
        save()
        popup?.dismiss()
        popup = null
        onDismissed?.invoke()
    }

    private fun save() {
        val r = frame.windowRect
        prefs.edit()
            .putInt("x", r.left).putInt("y", r.top)
            .putInt("w", r.width()).putInt("h", r.height())
            .apply()
    }
}
