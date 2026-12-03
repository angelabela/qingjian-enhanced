package app.qingjian.inputmethod.panel

import android.app.Activity
import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.graphics.PixelFormat
import android.media.MediaPlayer
import android.net.Uri
import android.provider.Settings
import android.view.WindowManager
import android.widget.FrameLayout
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import android.widget.Toast
import app.qingjian.inputmethod.clipboard.ClipboardImageProvider
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

/**
 * 自定义动态表情管理器：本地 GIF 导入、视频裁剪参数预览、离线 GIF 编码和向当前聊天应用分享。
 * 编码工作始终在后台线程运行，不占用输入法窗口线程。
 */
class CustomGifManagerActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private lateinit var videoPreview: VideoView
    private lateinit var previewFrame: FrameLayout
    private lateinit var cropOverlay: View
    private lateinit var playButton: TextView
    private lateinit var resizeHandle: TextView
    private lateinit var windowManager: WindowManager
    private var overlayParams: WindowManager.LayoutParams? = null
    private var overlayView: View? = null
    private var overlayAttached = false
    private var permissionSettingsOpened = false
    private var videoPlayer: MediaPlayer? = null
    private var videoMuted = true
    private var rotationDegrees = 0
    private var cropMode = false
    private var cropLeft = 0f
    private var cropTop = 0f
    private var cropRight = 1f
    private var cropBottom = 1f
    private var cropDownX = 0f
    private var cropDownY = 0f
    private var cropCurrentX = 0f
    private var cropCurrentY = 0f
    private var videoEnded = false
    private lateinit var status: TextView
    private lateinit var estimate: TextView
    private lateinit var progress: ProgressBar
    private lateinit var startBar: SeekBar
    private lateinit var endBar: SeekBar
    private lateinit var fpsBar: SeekBar
    private lateinit var widthBar: SeekBar
    private lateinit var qualityBar: SeekBar
    private var videoUri: Uri? = null
    private var durationMs = 0L
    private var encoding = false
    private val targetPackage: String? by lazy { intent.getStringExtra(EXTRA_TARGET_PACKAGE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "自定义表情"
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.decorView.setBackgroundColor(Color.TRANSPARENT)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        setContentView(View(this))
        if (!Settings.canDrawOverlays(this)) {
            permissionSettingsOpened = true
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        showFloatingWindow()
    }

    override fun onResume() {
        super.onResume()
        if (permissionSettingsOpened && !overlayAttached) {
            if (Settings.canDrawOverlays(this)) showFloatingWindow()
            else { toast("需要允许青简显示在其他应用上层，才能使用自定义表情浮窗"); finish() }
        } else if (!overlayAttached && overlayView != null) attachOverlay()
    }

    private fun showFloatingWindow() {
        if (overlayAttached) return
        val scroll = object : ScrollView(this) {
            private var dragging = false
            private var downRawX = 0f
            private var downRawY = 0f
            private var originX = 0
            private var originY = 0
            private val startLongDrag = Runnable {
                if (!isTouchInside(previewFrame, downRawX, downRawY) &&
                    !isTouchInside(resizeHandle, downRawX, downRawY)) {
                    dragging = true
                    originX = overlayParams?.x ?: 0
                    originY = overlayParams?.y ?: 0
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                }
            }
            override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        dragging = false
                        removeCallbacks(startLongDrag)
                        if (!isTouchInside(previewFrame, downRawX, downRawY) &&
                            !isTouchInside(resizeHandle, downRawX, downRawY)) {
                            postDelayed(startLongDrag, 380L)
                        }
                    }
                    MotionEvent.ACTION_MOVE -> if (dragging) return true
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        removeCallbacks(startLongDrag)
                        if (!dragging) return super.onInterceptTouchEvent(event)
                    }
                }
                return dragging || super.onInterceptTouchEvent(event)
            }
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (!dragging) return super.onTouchEvent(event)
                when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE -> updateOverlayPosition(
                        originX + (event.rawX - downRawX).toInt(),
                        originY + (event.rawY - downRawY).toInt(),
                    )
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        removeCallbacks(startLongDrag)
                        dragging = false
                    }
                }
                return true
            }
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.rgb(27, 29, 34))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0x665F6878)
            }
        }
        scroll.addView(root, ViewGroup.LayoutParams(-1, -1))
        val closeButton = TextView(this).apply {
            text = "×"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { closeFloatingWindow() }
        }
        root.addView(closeButton, LinearLayout.LayoutParams(dp(40), dp(36)).apply { gravity = Gravity.END })
        addText("导入 GIF，或从本地视频截取片段制作。保存后自动出现在表情面板。", 12f)
        addButton("导入本地 GIF") { chooseGif() }
        addButton("选择本地视频") { chooseVideo() }

        previewFrame = FrameLayout(this).apply { clipChildren = true; clipToPadding = true }
        videoPreview = VideoView(this)
        previewFrame.addView(videoPreview, FrameLayout.LayoutParams(-1, dp(160)))
        cropOverlay = object : View(this) {
            private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x77000000 }
            private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = dp(2).toFloat()
            }
            override fun onDraw(canvas: Canvas) {
                if (!cropMode) return
                val rect = RectF(
                    minOf(cropDownX, cropCurrentX).coerceAtLeast(0f),
                    minOf(cropDownY, cropCurrentY).coerceAtLeast(0f),
                    maxOf(cropDownX, cropCurrentX).coerceAtMost(width.toFloat()),
                    maxOf(cropDownY, cropCurrentY).coerceAtMost(height.toFloat()),
                )
                canvas.drawRect(0f, 0f, width.toFloat(), rect.top, shade)
                canvas.drawRect(0f, rect.bottom, width.toFloat(), height.toFloat(), shade)
                canvas.drawRect(0f, rect.top, rect.left, rect.bottom, shade)
                canvas.drawRect(rect.right, rect.top, width.toFloat(), rect.bottom, shade)
                canvas.drawRect(rect, border)
            }
        }.apply { visibility = View.GONE }
        previewFrame.addView(cropOverlay, FrameLayout.LayoutParams(-1, dp(160)))
        cropOverlay.setOnTouchListener { _, event ->
            if (!cropMode) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cropDownX = event.x.coerceIn(0f, cropOverlay.width.toFloat())
                    cropDownY = event.y.coerceIn(0f, cropOverlay.height.toFloat())
                    cropCurrentX = cropDownX
                    cropCurrentY = cropDownY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    cropCurrentX = event.x.coerceIn(0f, cropOverlay.width.toFloat())
                    cropCurrentY = event.y.coerceIn(0f, cropOverlay.height.toFloat())
                    cropOverlay.invalidate()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    cropCurrentX = event.x.coerceIn(0f, cropOverlay.width.toFloat())
                    cropCurrentY = event.y.coerceIn(0f, cropOverlay.height.toFloat())
                    val left = minOf(cropDownX, cropCurrentX) / cropOverlay.width.coerceAtLeast(1)
                    val top = minOf(cropDownY, cropCurrentY) / cropOverlay.height.coerceAtLeast(1)
                    val right = maxOf(cropDownX, cropCurrentX) / cropOverlay.width.coerceAtLeast(1)
                    val bottom = maxOf(cropDownY, cropCurrentY) / cropOverlay.height.coerceAtLeast(1)
                    if (right - left >= 0.05f && bottom - top >= 0.05f) {
                        cropLeft = left; cropTop = top; cropRight = right; cropBottom = bottom
                        status.text = "已选取视频区域"
                    } else status.text = "选取区域太小，请重新拖动"
                    cropOverlay.invalidate()
                    true
                }
                else -> true
            }
        }
        val controlRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; }
        fun control(label: String, action: (TextView) -> Unit) = TextView(this).apply {
            text = label
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply { setColor(0xCC20242B.toInt()); cornerRadius = dp(16).toFloat() }
            setOnClickListener { action(this) }
        }
        val muteButton = control("🔇") { button ->
            videoMuted = !videoMuted
            videoPlayer?.setVolume(if (videoMuted) 0f else 1f, if (videoMuted) 0f else 1f)
            button.text = if (videoMuted) "🔇" else "🔊"
        }
        val rotateButton = control("↻") {
            rotationDegrees = (rotationDegrees + 90) % 360
            videoPreview.rotation = rotationDegrees.toFloat()
            cropLeft = 0f; cropTop = 0f; cropRight = 1f; cropBottom = 1f
            cropOverlay.invalidate()
        }
        val cropButton = control("裁剪区域") { button ->
            cropMode = !cropMode
            cropOverlay.visibility = if (cropMode) View.VISIBLE else View.GONE
            button.text = if (cropMode) "完成选区" else "裁剪区域"
            cropOverlay.invalidate()
        }
        playButton = control("▶") { button ->
            if (videoUri == null) return@control
            if (videoEnded || (durationMs > 0 && videoPreview.currentPosition >= durationMs - 120L)) {
                videoPreview.seekTo(0)
                videoEnded = false
                videoPreview.start()
                button.text = "Ⅱ"
            } else if (runCatching { videoPreview.isPlaying }.getOrDefault(false)) {
                videoPreview.pause()
                button.text = "▶"
            } else {
                videoPreview.start()
                button.text = "Ⅱ"
            }
        }
        controlRow.addView(muteButton, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(4) })
        controlRow.addView(rotateButton, LinearLayout.LayoutParams(0, dp(42), 0.7f).apply { rightMargin = dp(4) })
        controlRow.addView(cropButton, LinearLayout.LayoutParams(0, dp(42), 1.5f).apply { rightMargin = dp(4) })
        controlRow.addView(playButton, LinearLayout.LayoutParams(0, dp(42), 0.7f))
        root.addView(previewFrame, LinearLayout.LayoutParams(-1, dp(160)).apply { topMargin = dp(8) })
        root.addView(controlRow, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(4) })
        status = addText("尚未选择视频", 13f)
        startBar = addSeek("开始时间", 0, 1000)
        endBar = addSeek("结束时间", 1000, 1000)
        fpsBar = addSeek("帧率", 7, 15)
        widthBar = addSeek("画面宽度", 80, 200)
        qualityBar = addSeek("画质（越低文件越小）", 40, 65)
        estimate = addText("预计文件大小：选择视频后计算（仅供参考）", 13f)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = ProgressBar.GONE
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(8) })
        addButton("制作并保存表情") { createGif() }
        val resizeRow = FrameLayout(this)
        resizeHandle = TextView(this).apply {
            text = "◢"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(8), dp(4), dp(4), dp(4))
            background = GradientDrawable().apply { setColor(0x553A414C); cornerRadius = dp(8).toFloat() }
        }
        resizeRow.addView(resizeHandle, FrameLayout.LayoutParams(dp(44), dp(40), Gravity.END or Gravity.BOTTOM))
        root.addView(resizeRow, LinearLayout.LayoutParams(-1, dp(42)))
        var resizeX = 0f; var resizeY = 0f; var resizeW = 0; var resizeH = 0
        resizeHandle.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    resizeX = event.rawX; resizeY = event.rawY
                    resizeW = overlayParams?.width ?: dp(300); resizeH = overlayParams?.height ?: dp(390)
                    true
                }
                MotionEvent.ACTION_MOVE -> resizeOverlay(
                    resizeW + (event.rawX - resizeX).toInt(),
                    resizeH + (event.rawY - resizeY).toInt(),
                )
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
        updateEstimate()

        startBar.setOnSeekBarChangeListener(seekListener { updateEstimate() })
        endBar.setOnSeekBarChangeListener(seekListener { updateEstimate() })
        fpsBar.setOnSeekBarChangeListener(seekListener { updateEstimate() })
        widthBar.setOnSeekBarChangeListener(seekListener { updateEstimate() })
        qualityBar.setOnSeekBarChangeListener(seekListener { updateEstimate() })
        val params = WindowManager.LayoutParams(
            minOf(resources.displayMetrics.widthPixels - dp(24), dp(300)),
            minOf(resources.displayMetrics.heightPixels - dp(80), dp(390)),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(18)
            y = dp(90)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }
        overlayParams = params
        overlayView = scroll
        attachOverlay()
    }

    private fun addFloatingHeader() {
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(4), dp(4), dp(8)) }
        val title = TextView(this).apply {
            text = "自定义表情"
            textSize = 21f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(4), dp(8), dp(8), dp(8))
        }
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(this).apply { text = "完成"; setOnClickListener { closeFloatingWindow() } })
        root.addView(header, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        title.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dragDownX = event.rawX; dragDownY = event.rawY; dragOriginX = overlayParams?.x ?: 0; dragOriginY = overlayParams?.y ?: 0; true }
                MotionEvent.ACTION_MOVE -> { updateOverlayPosition(dragOriginX + (event.rawX-dragDownX).toInt(), dragOriginY + (event.rawY-dragDownY).toInt()); true }
                else -> true
            }
        }
    }

    private var dragDownX = 0f
    private var dragDownY = 0f
    private var dragOriginX = 0
    private var dragOriginY = 0

    private fun attachOverlay() {
        val view = overlayView ?: return
        if (overlayAttached) return
        val params = overlayParams ?: return
        runCatching { windowManager.addView(view, params) }
            .onSuccess { overlayAttached = true }
            .onFailure { toast("无法显示自定义表情浮窗：请检查悬浮窗权限") }
    }

    private fun hideOverlayForPicker() {
        val view = overlayView ?: return
        if (overlayAttached) runCatching { windowManager.removeView(view) }
        overlayAttached = false
    }

    private fun updateOverlayPosition(x: Int, y: Int) {
        val params = overlayParams ?: return
        val metrics = resources.displayMetrics
        params.x = x.coerceIn(0, (metrics.widthPixels - params.width).coerceAtLeast(0))
        params.y = y.coerceIn(0, (metrics.heightPixels - params.height).coerceAtLeast(0))
        runCatching { overlayView?.let { windowManager.updateViewLayout(it, params) } }
    }

    private fun resizeOverlay(width: Int, height: Int): Boolean {
        val params = overlayParams ?: return true
        val metrics = resources.displayMetrics
        params.width = width.coerceIn(dp(220), (metrics.widthPixels - dp(16)).coerceAtLeast(dp(220)))
        params.height = height.coerceIn(dp(250), (metrics.heightPixels - dp(40)).coerceAtLeast(dp(250)))
        params.x = params.x.coerceIn(0, (metrics.widthPixels - params.width).coerceAtLeast(0))
        params.y = params.y.coerceIn(0, (metrics.heightPixels - params.height).coerceAtLeast(0))
        runCatching { overlayView?.let { windowManager.updateViewLayout(it, params) } }
        return true
    }

    private fun isTouchInside(view: View, rawX: Float, rawY: Float): Boolean {
        if (!view.isLaidOut || view.visibility != View.VISIBLE) return false
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return rawX >= location[0] && rawX <= location[0] + view.width &&
            rawY >= location[1] && rawY <= location[1] + view.height
    }

    private fun closeFloatingWindow() { finish() }

    override fun onDestroy() {
        if (overlayAttached) runCatching { overlayView?.let(windowManager::removeView) }
        overlayAttached = false
        overlayView = null
        videoPlayer = null
        super.onDestroy()
    }

    private fun notifyCustomEmojiChanged() {
        sendBroadcast(Intent(ACTION_CUSTOM_EMOJI_CHANGED).setPackage(packageName))
    }
    private fun twenty() = 24

    private fun addText(value: String, size: Float, bold: Boolean = false): TextView {
        val view = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(Color.WHITE)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(7), 0, dp(7))
        }
        root.addView(view, ViewGroup.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        return view
    }

    private fun addButton(label: String, action: () -> Unit) {
        val button = Button(this).apply { text = label; setOnClickListener { action() } }
        root.addView(button, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(5) })
    }

    private fun addSeek(label: String, initial: Int, max: Int): SeekBar {
        addText("$label：$initial", 13f)
        val bar = SeekBar(this).apply {
            this.max = max
            progress = initial.coerceIn(0, max)
        }
        root.addView(bar, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        return bar
    }

    private fun seekListener(changed: () -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar, value: Int, fromUser: Boolean) {
            val title = when (seekBar) {
                startBar -> "开始时间"
                endBar -> "结束时间"
                fpsBar -> "帧率"
                widthBar -> "画面宽度"
                else -> "量化质量"
            }
            val actual: Long = when (seekBar) {
                startBar, endBar -> if (durationMs > 0) durationMs * value / 1000L else 0L
                fpsBar -> (value + 5).toLong()
                widthBar -> (value + 160).toLong()
                else -> (value + 20).toLong()
            }
            // 更新对应滑块上方的说明文字，不依赖控件 ID。
            (seekBar.parent as? LinearLayout)?.let { parent ->
                val index = parent.indexOfChild(seekBar)
                (parent.getChildAt(index - 1) as? TextView)?.text =
                    if (seekBar == startBar || seekBar == endBar) "$title：${actual / 1000.0}s" else "$title：$actual"
            }
            if (seekBar == startBar && durationMs > 0) {
                val start = durationMs * value / 1000L
                videoPreview.seekTo(start.toInt())
                if (endBar.progress < value) endBar.progress = value
            }
            if (seekBar == endBar && endBar.progress < startBar.progress) endBar.progress = startBar.progress
            changed()
        }
        override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
        override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
    }

    private fun chooseGif() {
        hideOverlayForPicker()
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/gif"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, REQUEST_GIF)
    }

    private fun chooseVideo() {
        hideOverlayForPicker()
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, REQUEST_VIDEO)
    }

    @Deprecated("Legacy result API is used to keep this small manager compatible with the existing Activity stack.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) { attachOverlay(); return }
        val uri = data?.data ?: run { attachOverlay(); return }
        when (requestCode) {
            REQUEST_GIF -> {
                status.text = "正在导入 GIF…"
                thread(name = "qingjian-gif-import") {
                    val file = CustomGifStore.importGif(this, uri)
                    main.post {
                        status.text = if (file != null) "已导入自定义表情：${file.name}" else "导入失败：文件不是有效 GIF 或无法读取"
                        if (file != null) notifyCustomEmojiChanged()
                    }
                }
            }
            REQUEST_VIDEO -> {
                videoUri = uri
                videoPreview.setVideoURI(uri)
                videoPreview.setOnPreparedListener { player ->
                    videoPlayer = player
                    player.setVolume(if (videoMuted) 0f else 1f, if (videoMuted) 0f else 1f)
                    videoEnded = false
                    playButton.text = "Ⅱ"
                    videoPreview.setOnCompletionListener {
                        videoEnded = true
                        playButton.text = "↻"
                    }
                    durationMs = player.duration.toLong().coerceAtLeast(1L)
                    startBar.progress = 0
                    endBar.progress = 1000
                    status.text = "视频时长：${String.format(Locale.getDefault(), "%.1f", durationMs / 1000.0)} 秒"
                    updateEstimate()
                    videoPreview.start()
                }
            }
        }
        attachOverlay()
    }

    private fun updateEstimate() {
        if (durationMs <= 0L) {
            estimate.text = "预计文件大小：选择视频后计算（仅供参考）"
            return
        }
        val start = durationMs * startBar.progress / 1000L
        val end = durationMs * endBar.progress / 1000L
        val span = (end - start).coerceAtLeast(100L)
        val fps = fpsBar.progress + 5
        val width = widthBar.progress + 160
        val quality = qualityBar.progress + 20
        val bytes = CustomGifStore.estimateBytes(span, fps, width, quality)
        estimate.text = "预计文件大小：${formatBytes(bytes)}（估算值；实际大小以编码结果为准） · ${fps}fps · ${width}px"
    }

    private fun createGif() {
        val source = videoUri ?: return toast("请先选择本地视频")
        if (encoding) return
        val start = durationMs * startBar.progress / 1000L
        val end = durationMs * endBar.progress / 1000L
        if (end - start < 200L) return toast("截取时长至少需要 0.2 秒")
        encoding = true
        progress.visibility = ProgressBar.VISIBLE
        progress.progress = 0
        status.text = "正在制作 GIF…"
        val settings = CustomGifStore.VideoSettings(
            startMs = start,
            endMs = end,
            framesPerSecond = fpsBar.progress + 5,
            width = widthBar.progress + 160,
            quality = qualityBar.progress + 20,
            rotationDegrees = rotationDegrees,
            cropLeft = cropLeft,
            cropTop = cropTop,
            cropRight = cropRight,
            cropBottom = cropBottom,
        )
        thread(name = "qingjian-gif-encoder") {
            val file = CustomGifStore.createFromVideo(this, source, settings) { value ->
                main.post { progress.progress = value }
            }
            main.post {
                encoding = false
                progress.visibility = ProgressBar.GONE
                status.text = if (file != null) "制作完成并已加入自定义表情：${file.name} · ${formatBytes(file.length())}"
                    else "制作失败：请缩短片段或降低尺寸、帧率后重试"
                if (file != null) notifyCustomEmojiChanged()
            }
        }
    }

    private fun sendGif(file: File) {
        val uri = ClipboardImageProvider.customGifUriOf(file.absolutePath)
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "image/gif"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(contentResolver, "青简自定义表情", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            targetPackage?.takeIf { it.isNotBlank() }?.let { setPackage(it) }
        }
        runCatching {
            grantUriPermission(targetPackage ?: packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(share)
            finish()
        }.onFailure {
            val fallback = Intent(Intent.ACTION_SEND).apply {
                type = "image/gif"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(contentResolver, "青简自定义表情", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(Intent.createChooser(fallback, "发送自定义表情")) }
                .onFailure { toast("无法打开分享界面") }
        }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(Locale.getDefault(), "%.2f MB", bytes / 1024.0 / 1024.0)
        bytes >= 1024L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_TARGET_PACKAGE = "custom_gif_target_package"
        const val ACTION_CUSTOM_EMOJI_CHANGED = "app.qingjian.inputmethod.action.CUSTOM_EMOJI_CHANGED"
        private const val REQUEST_GIF = 4101
        private const val REQUEST_VIDEO = 4102
    }
}
