package app.qingjian.inputmethod.panel

import android.animation.LayoutTransition
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Html
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebSettings
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebSettingsCompat
import androidx.webkit.UserAgentMetadata
import androidx.documentfile.provider.DocumentFile
import android.os.SystemClock
import app.qingjian.inputmethod.theme.Palette
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.mapper.VideoInfo
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.zip.ZipFile

/**
 * 下载面板进程内会话，供面板切换后恢复解析信息。
 */
private object DownloadProSession {
    var url: String = ""
    var parsedInfo: VideoInfo? = null
    var parsedReady: Boolean = false
    var douyinDownloadUrl: String? = null
    var douyinPreviewUrl: String? = null
    var douyinTitle: String? = null
    var xDownloadUrl: String? = null
    var xTitle: String? = null
    var infoText: String = ""
    var statusText: String = "粘贴视频网址后点击搜索"
    var fileSize: Long = 0L
    var lastResult: String = ""
    var audioOnly: Boolean = false
    var audioPreviewCachePath: String? = null
    var localVideoUri: String? = null
}

private data class AudioPreviewSource(
    val url: String,
    val headers: Map<String, String>,
    val rank: Double,
)

/**
 * 与剪贴板、常用语同级的独立下载面板。解析与下载在本机执行，使用 yt-dlp；下载完成后写入系统媒体库。
 * 只处理平台公开提供、用户有权保存的媒体，不绕过 DRM、付费墙或私密内容权限。
 */
class DownloadProPanel(
    context: Context,
    private val palette: Palette,
    private val onBack: () -> Unit,
    /** 输入法底部左右操作图标占用的实际高度；键盘高度调整时会同步变化。 */
    private val bottomActionsHeight: () -> Int = { 0 },
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "QingjianDownloadPro").apply { isDaemon = true }
    }
    private var parsedInfo: VideoInfo? = null
    private var parsedReady = false
    private var audioOnly = false
    private var douyinDownloadUrl: String? = null
    private var douyinPreviewUrl: String? = null
    private var douyinTitle: String? = null
    private var busy = false
    private var douyinWebView: WebView? = null
    private var douyinPollStarted = false
    private var xDownloadUrl: String? = null
    private var xTitle: String? = null
    private var parsedFileSize: Long = 0L
    private val chooseLocationButton = Button(context)
    private val openLocalVideoButton = Button(context)
    private val locationChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == DownloadProStorage.ACTION_LOCAL_VIDEO_SELECTED) {
                val saved = context?.getSharedPreferences(DownloadProStorage.PREFERENCES, Context.MODE_PRIVATE)
                    ?.getString(DownloadProStorage.LOCAL_VIDEO_URI, null)
                saved?.let { runCatching { loadLocalVideo(Uri.parse(it)) } }
            } else refreshDownloadLocationLabel()
        }
    }
    private var locationReceiverRegistered = false
    private lateinit var previewContainer: LinearLayout
    private lateinit var videoArea: FrameLayout
    private var watermarkEnabled = false
    private val watermarkSelections = mutableListOf<RectF>()
    private lateinit var watermarkSelectionOverlay: View
    private lateinit var watermarkPanel: LinearLayout
    private lateinit var watermarkToggle: Button
    private lateinit var watermarkMethodButton: Button
    private lateinit var watermarkRangeButton: Button
    private lateinit var watermarkMotionButton: Button
    private lateinit var watermarkProgressLabel: TextView
    private lateinit var watermarkProcessButton: Button
    private lateinit var watermarkClearButton: Button
    private lateinit var previewScroll: HorizontalScrollView
    private var basePreviewHeightPx = 0
    private lateinit var controlsRow: LinearLayout
    // VideoView itself does not expose videoWidth/videoHeight; cache dimensions from MediaPlayer.
    private var videoWidth = 0
    private var videoHeight = 0
    // User-adjusted preview size is persisted and reused when another video is loaded.
    // Enlarging the video expands the preview panel; the video can be panned horizontally.
    private var previewScale = context.getSharedPreferences("qingjian_download_preview", Context.MODE_PRIVATE)
        .getFloat("preview_scale", 1.55f).let { saved -> (if (saved <= 1.18f) 1.55f else saved).coerceAtLeast(0.35f) }
    private var previewPinchDetector: ScaleGestureDetector? = null
    // Pinch events are coalesced to one geometry update per display frame.
    private var previewGeometryFramePending = false
    private var previewTouchCandidate = false
    private var previewPinchInProgress = false
    /** VideoView 的 start() 只能在 MediaPlayer prepared 后调用；保存用户提前点击的播放请求。 */
    private var previewPrepared = false
    private var pendingPlaybackStart = false
    private var audioPlayer: MediaPlayer? = null
    private var audioPreviewPrepared = false
    private var audioPreviewGeneration = 0
    private var lastPreviewRangeStartMs = Long.MIN_VALUE
    private var audioPreviewCacheFile: File? = null
    private var localVideoUri: Uri? = null
    private lateinit var rangeControlRow: LinearLayout
    private lateinit var rangeSelector: AudioRangeSelectionView
    private val rangeTimeText = TextView(context)

    private val urlInput = EditText(context)
    private val searchButton = Button(context)
    private val audioArtwork = TextView(context)
    private val statusText = TextView(context)
    private val infoText = TextView(context)
    private val infoPanel = LinearLayout(context)
    private val progressInfoText = TextView(context)
    private val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val videoView = GpuVideoPreviewView(context)
    private val playOverlay = TextView(context)
    private val seekBar = SeekBar(context)
    private val downloadButton = Button(context)
    private val audioButton = Button(context)
    private val trimVideoButton = Button(context)
    private val currentTimeText = TextView(context)
    private val totalTimeText = TextView(context)
    private val clearInputButton = TextView(context)
    private val historyInputButton = TextView(context)
    private val playbackUpdate = object : Runnable {
        override fun run() {
            if (!::previewContainer.isInitialized || previewContainer.visibility != View.VISIBLE) return
            if (audioOnly) {
                val player = audioPlayer
                if (audioPreviewPrepared && player != null && player.duration > 0 && !seekBar.isPressed) {
                    seekBar.max = player.duration
                    seekBar.progress = player.currentPosition.coerceIn(0, player.duration)
                    currentTimeText.text = formatVideoTime(player.currentPosition)
                }
                if (player?.isPlaying == true) postDelayed(this, 400L)
                return
            }
            if (videoView.duration > 0 && !seekBar.isPressed) {
                val position = videoView.currentPosition.coerceIn(0, videoView.duration)
                val selectedEnd = rangeSelector.endMs.coerceAtMost(videoView.duration.toLong()).toInt()
                if (videoView.isPlaying && position >= selectedEnd) {
                    runCatching { videoView.pause() }
                    runCatching { videoView.seekTo(selectedEnd) }
                    currentTimeText.text = formatVideoTime(selectedEnd)
                    pendingPlaybackStart = false
                    showPlaybackOverlay("▶", autoHide = false)
                    return
                }
                seekBar.max = videoView.duration
                seekBar.progress = position
                currentTimeText.text = formatVideoTime(position)
            }
            if (videoView.isPlaying) postDelayed(this, 80L)
        }
    }

    init {
        orientation = VERTICAL
        // 保持宿主输入面板的动态背景透出，不再铺设不透明主题底色。
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        isFocusable = true
        isFocusableInTouchMode = true

        val scroll = object : ScrollView(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                val detector = previewPinchDetector
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        previewPinchInProgress = false
                        previewTouchCandidate = isTouchInsidePreview(this, event, 0)
                        if (previewTouchCandidate) detector?.onTouchEvent(event)
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        val bothInside = previewTouchCandidate &&
                            (0 until event.pointerCount).all { isTouchInsidePreview(this, event, it) }
                        if (bothInside) {
                            previewPinchInProgress = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            // 先向原触摸目标发送 CANCEL，结束 VideoView 的单指点击/拖动序列。
                            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            detector?.onTouchEvent(event)
                            return true
                        }
                        if (previewTouchCandidate) detector?.onTouchEvent(event)
                    }
                    else -> {
                        if (previewPinchInProgress) {
                            detector?.onTouchEvent(event)
                            if (event.actionMasked == MotionEvent.ACTION_UP ||
                                event.actionMasked == MotionEvent.ACTION_CANCEL) {
                                previewPinchInProgress = false
                                previewTouchCandidate = false
                                parent?.requestDisallowInterceptTouchEvent(false)
                            }
                            return true
                        }
                        if (previewTouchCandidate) detector?.onTouchEvent(event)
                        if (event.actionMasked == MotionEvent.ACTION_UP ||
                            event.actionMasked == MotionEvent.ACTION_CANCEL) {
                            previewTouchCandidate = false
                        }
                    }
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            clipToPadding = false
            isFillViewport = true
            isSmoothScrollingEnabled = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(40))
        }
        scroll.addView(body, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // 给面板底部内容预留系统手势区域，避免最底部控件贴近返回/主页手势边缘。
        setOnApplyWindowInsetsListener { _, insets ->
            val gestureBottom = if (Build.VERSION.SDK_INT >= 29) {
                insets.systemGestureInsets.bottom
            } else {
                insets.systemWindowInsetBottom
            }
            body.setPadding(dp(12), dp(10), dp(12), dp(40) + gestureBottom)
            insets
        }
        post { requestApplyInsets() }

        val urlRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        urlInput.apply {
            hint = "粘贴视频或音乐 App 分享链接"
            setSingleLine(true)
            textSize = 14f
            setTextColor(palette.text)
            setHintTextColor(palette.gloss)
            setPadding(dp(12), 0, dp(8), 0)
            background = rounded(palette.surface, palette.faint)
            // 该输入框用于粘贴链接，不唤起输入法自身的第二层软键盘。
            showSoftInputOnFocus = false
            isFocusable = true
            isFocusableInTouchMode = true
        }
        val inputFrame = FrameLayout(context)
        urlInput.setPadding(dp(12), 0, dp(70), 0)
        inputFrame.addView(urlInput, FrameLayout.LayoutParams(-1, -1))
        historyInputButton.apply {
            text = "▾"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(palette.gloss)
            contentDescription = "展开历史解析网址"
            isClickable = true
            setOnClickListener { showUrlHistory(inputFrame) }
        }
        inputFrame.addView(historyInputButton, FrameLayout.LayoutParams(dp(32), -1, Gravity.END or Gravity.CENTER_VERTICAL).apply {
            rightMargin = dp(34)
        })
        clearInputButton.apply {
            text = "×"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(palette.gloss)
            visibility = View.GONE
            isClickable = true
            setOnClickListener { urlInput.text.clear() }
        }
        inputFrame.addView(clearInputButton, FrameLayout.LayoutParams(dp(36), -1, Gravity.END or Gravity.CENTER_VERTICAL))
        urlRow.addView(inputFrame, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(6)
        })
        searchButton.text = "粘贴"
        stylePrimary(searchButton)
        urlRow.addView(searchButton, LinearLayout.LayoutParams(dp(76), dp(48)))
        body.addView(urlRow)

        val locationRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
        }
        chooseLocationButton.apply {
            text = "保存位置：DCIM/青简下载"
            styleSecondary(this)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
            setHorizontallyScrolling(true)
            gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(10), 0)
            setOnClickListener {
                context.getSharedPreferences(DownloadProStorage.PREFERENCES, Context.MODE_PRIVATE)
                    .edit().putBoolean(DownloadProStorage.PICKER_IN_PROGRESS, true).apply()
                runCatching {
                    context.startActivity(Intent(context, DownloadLocationPickerActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
                }.onFailure {
                    context.getSharedPreferences(DownloadProStorage.PREFERENCES, Context.MODE_PRIVATE)
                        .edit().putBoolean(DownloadProStorage.PICKER_IN_PROGRESS, false).apply()
                    Toast.makeText(context, "无法打开目录选择器：" + it.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
        openLocalVideoButton.apply {
            text = "打开本地视频"
            styleSecondary(this)
            setOnClickListener {
                context.getSharedPreferences(DownloadProStorage.PREFERENCES, Context.MODE_PRIVATE)
                    .edit().putBoolean(DownloadProStorage.PICKER_IN_PROGRESS, true).apply()
                runCatching {
                    context.startActivity(Intent(context, DownloadLocationPickerActivity::class.java)
                        .putExtra(DownloadLocationPickerActivity.EXTRA_PICK_VIDEO, true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
                }.onFailure {
                    context.getSharedPreferences(DownloadProStorage.PREFERENCES, Context.MODE_PRIVATE)
                        .edit().putBoolean(DownloadProStorage.PICKER_IN_PROGRESS, false).apply()
                    Toast.makeText(context, "无法打开本地视频选择器：" + it.message, Toast.LENGTH_SHORT).show()
                }
            }
        }
        locationRow.addView(openLocalVideoButton, LinearLayout.LayoutParams(dp(104), dp(40)).apply {
            marginEnd = dp(8)
        })
        locationRow.addView(chooseLocationButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)))
        body.addView(locationRow, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        statusText.apply {
            text = "粘贴视频网址后点击搜索"
            textSize = 12f
            setTextColor(palette.gloss)
            setPadding(dp(2), dp(8), dp(2), dp(4))
        }
        body.addView(statusText)

        infoPanel.orientation = VERTICAL
        infoPanel.visibility = View.GONE
        infoPanel.background = rounded(palette.surface, palette.faint)

        infoText.apply {
            textSize = 13f
            setTextColor(palette.text)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = null
            visibility = View.GONE
        }
        infoPanel.addView(infoText, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        progressInfoText.apply {
            textSize = 11f
            setTextColor(palette.gloss)
            setPadding(dp(10), dp(2), dp(10), dp(3))
            visibility = View.GONE
        }
        infoPanel.addView(progressInfoText, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        progressBar.max = 100
        progressBar.progress = 0
        progressBar.visibility = View.GONE
        infoPanel.addView(progressBar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply {
            leftMargin = dp(10)
            rightMargin = dp(10)
            bottomMargin = dp(9)
        })
        body.addView(infoPanel, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        previewContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            visibility = View.GONE
            // 视频视口与播放控制栏采用纵向独立布局；缩放时扩展视口高度，
            // 控制栏随视口自然下移，不再覆盖视频画面。
        }
        // Do not animate CHANGING layout bounds here: pinch zoom updates the
        // preview geometry continuously, and a 180ms layout transition would
        // restart on every touch event, making the video and controls stutter.
        body.layoutTransition = null
        // 视频画面使用独立横向滚动视口：放大后完整保留原始比例，超出屏幕宽度的部分可左右拖动。
        previewScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            // 小于视口的内容也占满布局宽度，配合 FrameLayout.CENTER 让视频画面居中。
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = true
            clipToPadding = true
            // 视口尺寸跟随缩放直接更新，避免逐帧布局动画叠加造成延迟。
        }
        videoArea = FrameLayout(context).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            clipChildren = true
            clipToPadding = true
        }
        previewScroll.addView(videoArea, FrameLayout.LayoutParams(-1, -1))
        // 水印选区覆盖在视频预览上，拖动时用半透明矩形显示，坐标按预览区域归一化保存。
        watermarkSelectionOverlay = object : View(context) {
            private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x5533B5FF }
            private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xFF33B5FF.toInt()
                style = Paint.Style.STROKE
                strokeWidth = dp(2).toFloat()
            }
            private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.WHITE
                textSize = dp(14).toFloat()
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            private var dragStartX = 0f
            private var dragStartY = 0f
            private var dragX = 0f
            private var dragY = 0f
            private var dragging = false
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                watermarkSelections.forEachIndexed { index, region ->
                    canvas.drawRect(region, fill)
                    canvas.drawRect(region, edge)
                    canvas.drawText((index + 1).toString(), region.left + dp(6), region.top + dp(18), numberPaint)
                }
                if (dragging) {
                    val current = RectF(dragStartX, dragStartY, dragX, dragY).apply { sort() }
                    canvas.drawRect(current, fill)
                    canvas.drawRect(current, edge)
                }
            }
            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (!watermarkEnabled) return false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dragStartX = event.x.coerceIn(0f, width.toFloat())
                        dragStartY = event.y.coerceIn(0f, height.toFloat())
                        dragX = dragStartX
                        dragY = dragStartY
                        dragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        invalidate()
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        dragX = event.x.coerceIn(0f, width.toFloat())
                        dragY = event.y.coerceIn(0f, height.toFloat())
                        invalidate()
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        dragX = event.x.coerceIn(0f, width.toFloat())
                        dragY = event.y.coerceIn(0f, height.toFloat())
                        val box = RectF(dragStartX, dragStartY, dragX, dragY).apply { sort() }
                        if (box.width() >= dp(12) && box.height() >= dp(12)) {
                            if (watermarkSelections.size < 8) {
                                watermarkSelections.add(RectF(box))
                                if (::watermarkClearButton.isInitialized) watermarkClearButton.text = "清空选区（" + watermarkSelections.size + "）"
                                if (::watermarkProgressLabel.isInitialized) watermarkProgressLabel.text =
                                    "已框选 " + watermarkSelections.size + " 个区域，可继续框选其他水印"
                            } else {
                                Toast.makeText(context, "最多支持同时处理 8 个水印区域", Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            Toast.makeText(context, "区域太小，请重新框选", Toast.LENGTH_SHORT).show()
                        }
                        dragging = false
                        invalidate()
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        dragging = false
                        invalidate()
                        return true
                    }
                }
                return true
            }
        }.apply { visibility = View.GONE }
        videoArea.addView(watermarkSelectionOverlay, FrameLayout.LayoutParams(-1, -1))
        previewContainer.addView(previewScroll, LinearLayout.LayoutParams(-1, dp(1)).apply {
            leftMargin = dp(8)
            rightMargin = dp(8)
            topMargin = dp(3)
        })
        videoArea.addView(videoView, FrameLayout.LayoutParams(dp(1), dp(1), Gravity.CENTER))
        previewPinchDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val next = (previewScale * detector.scaleFactor)
                    .coerceIn(0.35f, maxPreviewScale())
                if (kotlin.math.abs(next - previewScale) >= 0.002f) {
                    previewScale = next
                    // 手势期间只更新当前尺寸；避免每个触摸事件都写 SharedPreferences，
                    // 写盘放到缩放结束时，减少 UI 线程上的额外开销。
                    adjustVideoViewSize()
                }
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                context.getSharedPreferences("qingjian_download_preview", Context.MODE_PRIVATE)
                    .edit().putFloat("preview_scale", previewScale).apply()
            }
        })
        audioArtwork.apply {
            text = "♫"
            textSize = 64f
            gravity = Gravity.CENTER
            setTextColor(0xAAFFFFFF.toInt())
            visibility = View.GONE
            isClickable = false
        }
        videoArea.addView(audioArtwork, FrameLayout.LayoutParams(-1, -1))
        playOverlay.apply {
            text = "▶"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x99000000.toInt())
                setStroke(dp(1), 0x66FFFFFF)
            }
            visibility = View.GONE
            alpha = 1f
            elevation = dp(6).toFloat()
        }
        videoArea.addView(playOverlay, FrameLayout.LayoutParams(dp(58), dp(58), Gravity.CENTER))
        watermarkSelectionOverlay.bringToFront()
        controlsRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = rounded(0xCC000000.toInt(), 0x44FFFFFF)
        }
        fun timeLabel(view: TextView) {
            view.textSize = 10f
            view.setTextColor(android.graphics.Color.WHITE)
            view.gravity = Gravity.CENTER
            view.includeFontPadding = false
        }
        timeLabel(currentTimeText)
        currentTimeText.text = "00:00"
        controlsRow.addView(currentTimeText, LinearLayout.LayoutParams(dp(38), -1))
        seekBar.apply {
            max = 1
            progress = 0
            isEnabled = false
            progressTintList = android.content.res.ColorStateList.valueOf(palette.brand)
            thumbTintList = android.content.res.ColorStateList.valueOf(palette.onBrand)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x88FFFFFF.toInt())
            background = null
            setPadding(dp(5), 0, dp(5), 0)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (fromUser) currentTimeText.text = formatVideoTime(value)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) { removeCallbacks(playbackUpdate) }
                override fun onStopTrackingTouch(bar: SeekBar?) {
                    if (audioOnly) {
                        val player = audioPlayer
                        if (audioPreviewPrepared && player != null && player.duration > 0) {
                            val target = bar?.progress?.coerceIn(0, player.duration) ?: 0
                            player.seekTo(target)
                            currentTimeText.text = formatVideoTime(target)
                        }
                        if (player?.isPlaying == true) postDelayed(playbackUpdate, 250L)
                    } else {
                        if (videoView.duration > 0) {
                            val target = bar?.progress?.coerceIn(0, videoView.duration) ?: 0
                            videoView.seekTo(target)
                            currentTimeText.text = formatVideoTime(target)
                        }
                        if (videoView.isPlaying) postDelayed(playbackUpdate, 250L)
                    }
                }
            })
        }
        timeLabel(totalTimeText)
        totalTimeText.text = "00:00"
        controlsRow.addView(totalTimeText, LinearLayout.LayoutParams(dp(38), -1))
        downloadButton.apply {
            text = "下载"
            styleSecondary(this)
            visibility = View.VISIBLE
            elevation = dp(2).toFloat()
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(5), 0, dp(5), 0)
        }
        controlsRow.addView(downloadButton, LinearLayout.LayoutParams(dp(60), dp(34)).apply {
            marginStart = dp(4)
        })
        audioButton.apply {
            text = "提取音频"
            styleSecondary(this)
            visibility = View.VISIBLE
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(4), 0, dp(4), 0)
        }
        controlsRow.addView(audioButton, LinearLayout.LayoutParams(dp(76), dp(34)).apply {
            marginStart = dp(4)
        })
        trimVideoButton.apply {
            text = "截取视频"
            styleSecondary(this)
            visibility = View.GONE
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(4), 0, dp(4), 0)
        }
        controlsRow.addView(trimVideoButton, LinearLayout.LayoutParams(dp(78), dp(34)).apply {
            marginStart = dp(4)
        })
        watermarkPanel = LinearLayout(context).apply {
            orientation = VERTICAL
            background = null
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            visibility = View.GONE
            alpha = 0f
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutTransition = LayoutTransition().apply { setDuration(180) }
        }
        watermarkToggle = Button(context).apply {
            text = "视频去水印：关闭"
            styleSecondary(this)
            visibility = View.GONE
            setOnClickListener {
                watermarkEnabled = !watermarkEnabled
                text = if (watermarkEnabled) "视频去水印：开启" else "视频去水印：关闭"
                watermarkSelectionOverlay.visibility = if (watermarkEnabled) View.VISIBLE else View.GONE
                if (watermarkEnabled) {
                    watermarkPanel.visibility = View.VISIBLE
                    watermarkPanel.animate().alpha(1f).setDuration(180).start()
                    watermarkProgressLabel.text = "在上方视频画面拖动，可连续框选多个水印区域"
                } else {
                    watermarkSelections.clear()
                    watermarkClearButton.text = "清空选区"
                    watermarkSelectionOverlay.invalidate()
                    watermarkPanel.animate().alpha(0f).setDuration(180).withEndAction { watermarkPanel.visibility = View.GONE }.start()
                    watermarkProgressLabel.text = "去水印功能已关闭"
                }
            }
        }
        watermarkClearButton = Button(context).apply {
            text = "清空选区"
            styleSecondary(this)
            setOnClickListener {
                watermarkSelections.clear()
                watermarkClearButton.text = "清空选区"
                watermarkSelectionOverlay.invalidate()
                watermarkProgressLabel.text = "选区已清空，请重新框选水印区域"
            }
        }
        watermarkPanel.addView(watermarkClearButton, LinearLayout.LayoutParams(-1, dp(34)))
        watermarkMethodButton = Button(context).apply {
            text = "处理方式：时域修复（推荐固定台标）"
            styleSecondary(this)
            setOnClickListener {
                // 在输入法窗口内直接循环切换，避免 Dialog 把宿主面板关闭。
                text = when {
                    text.toString().contains("时域") -> "处理方式：智能修复（局部补画）"
                    text.toString().contains("智能修复") || text.toString().contains("补画") ->
                        "处理方式：柔化模糊遮盖"
                    else -> "处理方式：时域修复（推荐固定台标）"
                }
            }
        }
        watermarkPanel.addView(watermarkMethodButton, LinearLayout.LayoutParams(-1, dp(38)))
        watermarkRangeButton = Button(context).apply {
            text = "处理范围：整个视频"
            styleSecondary(this)
            setOnClickListener {
                // 整个视频 / 当前截取区段在按钮上直接切换，不创建独立弹窗窗口。
                text = if (text.toString().contains("当前截取区段")) {
                    "处理范围：整个视频"
                } else {
                    "处理范围：当前截取区段"
                }
            }
        }
        watermarkPanel.addView(watermarkRangeButton, LinearLayout.LayoutParams(-1, dp(38)))
        watermarkMotionButton = Button(context).apply {
            text = "水印移动：固定位置"
            styleSecondary(this)
            setOnClickListener {
                // 自动跟踪尚未实现，不展示会误导用户的可选项，也不弹出会关闭面板的对话框。
                text = "水印移动：固定位置"
                Toast.makeText(context, "当前支持固定位置水印；自动跟踪功能尚未接入", Toast.LENGTH_SHORT).show()
            }
        }
        watermarkPanel.addView(watermarkMotionButton, LinearLayout.LayoutParams(-1, dp(38)))
        watermarkProgressLabel = TextView(context).apply {
            text = "开启后可在预览画面框选水印区域"
            textSize = 11f
            setTextColor(palette.gloss)
            setPadding(dp(4), dp(5), dp(4), dp(3))
        }
        watermarkPanel.addView(watermarkProgressLabel, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        watermarkProcessButton = Button(context).apply {
            text = "开始去水印并保存"
            stylePrimary(this)
            setOnClickListener { processWatermark() }
        }
        watermarkPanel.addView(watermarkProcessButton, LinearLayout.LayoutParams(-1, dp(40)).apply {
            topMargin = dp(7)
            leftMargin = dp(4)
            rightMargin = dp(4)
            bottomMargin = dp(3)
        })
        previewContainer.addView(controlsRow, LinearLayout.LayoutParams(-1, dp(42)).apply {
            leftMargin = dp(12)
            rightMargin = dp(12)
            topMargin = dp(6)
            // Keep the existing playback-control inset; watermark expand/collapse spacing is below.
            bottomMargin = dp(40)
        })
        rangeControlRow = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), 0)
            background = rounded(0xCC000000.toInt(), 0x44FFFFFF)
            visibility = View.GONE
        }
        rangeTimeText.apply {
            text = "提取区间：00:00 – 00:00"
            textSize = 10f
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        rangeSelector = AudioRangeSelectionView(
            context,
            0x88FFFFFF.toInt(),
            palette.brand,
            android.graphics.Color.WHITE,
            onRangeChanged = { startMs, endMs ->
                rangeTimeText.text = "提取区间：${formatVideoTime(startMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())} – ${formatVideoTime(endMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())}"
                // 起始点就是预览定位点；拖动它时立即 seek 到对应视频帧，拖动结束点不改变预览位置。
                if (startMs != lastPreviewRangeStartMs) {
                    lastPreviewRangeStartMs = startMs
                    val position = startMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                    currentTimeText.text = formatVideoTime(position)
                    if (audioOnly) {
                        if (audioPreviewPrepared) runCatching { audioPlayer?.seekTo(position) }
                    } else if (previewPrepared) {
                        runCatching { videoView.seekTo(position) }
                    }
                }
            },
        )
        val timelineColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rangeTimeText.apply {
            text = "提取区间：00:00 – 00:00"
            textSize = 9f
            setTextColor(android.graphics.Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        timelineColumn.addView(rangeTimeText, LinearLayout.LayoutParams(-1, dp(13)))
        timelineColumn.addView(rangeSelector, LinearLayout.LayoutParams(-1, dp(25)))
        controlsRow.addView(timelineColumn, 1, LinearLayout.LayoutParams(0, dp(38), 1f))
        // 说明标签已彻底移除，不占用视频预览高度。
        body.addView(previewContainer, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(410)).apply {
            topMargin = dp(3)
            bottomMargin = dp(20)
        })
        // 水印入口必须位于始终可见的下载面板主体中，不能嵌套在默认 GONE 的设置面板内。
        body.addView(watermarkToggle, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply {
            topMargin = dp(8)
            leftMargin = dp(16)
            rightMargin = dp(16)
            bottomMargin = dp(8)
        })
        body.addView(watermarkPanel, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(5)
            leftMargin = dp(12)
            rightMargin = dp(12)
            bottomMargin = dp(8)
        })
        // 基础预览高度取红框剩余可视区域；放大后在基础高度上追加视频画面高度，
        // 让 ScrollView 承担纵向滚动，控制栏始终位于视频画面下方。
        fun resizePreviewToRemainingPanel() {
            if (!::previewContainer.isInitialized || scroll.height <= 0 || body.childCount < 5) return
            var occupied = body.paddingTop + body.paddingBottom
            for (index in 0 until 4) {
                val child = body.getChildAt(index)
                if (child.visibility != View.GONE) {
                    val childLp = child.layoutParams as? LinearLayout.LayoutParams
                    occupied += child.measuredHeight + (childLp?.topMargin ?: 0) + (childLp?.bottomMargin ?: 0)
                }
            }
            // previewContainer 额外包含视频视口外的顶部/底部间距、播放控制行及其外边距；
            // 从剩余高度中一并扣除，避免控件行被挤到输入法面板边界之外。
            val available = (scroll.height - occupied - dp(74)).coerceAtLeast(dp(120))
            if (basePreviewHeightPx != available) {
                basePreviewHeightPx = available
                updatePreviewGeometry()
            }
        }
        val resizePreviewListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            post { resizePreviewToRemainingPanel() }
        }
        scroll.addOnLayoutChangeListener(resizePreviewListener)
        body.addOnLayoutChangeListener(resizePreviewListener)
        addOnLayoutChangeListener(resizePreviewListener)
        post { resizePreviewToRemainingPanel() }

        searchButton.setOnClickListener {
            if (urlInput.text.isNullOrBlank()) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                val copied = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)?.coerceToText(context)?.toString()
                if (!copied.isNullOrBlank()) {
                    val extracted = extractUrl(copied)
                    if (extracted.isNotBlank()) {
                        urlInput.setText(extracted)
                        urlInput.setSelection(urlInput.text.length)
                    } else {
                        Toast.makeText(context, "剪贴板中没有识别到视频网址", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(context, "剪贴板没有可粘贴的网址", Toast.LENGTH_SHORT).show()
                }
            } else {
                searchVideo()
            }
        }
        urlInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                clearInputButton.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                updateSearchButtonLabel()
                DownloadProSession.url = s?.toString().orEmpty()
                if (parsedReady || localVideoUri != null) resetParsedState()
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        downloadButton.setOnClickListener { downloadVideo() }
        audioButton.setOnClickListener { extractAudio() }
        trimVideoButton.setOnClickListener { trimVideoClip() }
        videoView.setOnClickListener {
            if (!audioOnly) showPlaybackOverlay(if (videoView.isPlaying || pendingPlaybackStart) "Ⅱ" else "▶", autoHide = false)
        }
        playOverlay.setOnClickListener {
            val playing = if (audioOnly) audioPlayer?.isPlaying == true || pendingPlaybackStart
                else videoView.isPlaying || pendingPlaybackStart
            if (playing) {
                pendingPlaybackStart = false
                if (audioOnly) {
                    if (audioPreviewPrepared) runCatching { audioPlayer?.pause() }
                } else if (previewPrepared) {
                    runCatching { videoView.pause() }
                }
                showPlaybackOverlay("▶", autoHide = false)
            } else {
                requestPreviewPlayback()
            }
        }
        videoView.setOnPreparedListener { player ->
            previewPrepared = true
            player.isLooping = true
            videoWidth = player.videoWidth
            videoHeight = player.videoHeight
            adjustVideoViewSize()
            seekBar.max = player.duration.coerceAtLeast(1)
            seekBar.progress = 0
            seekBar.isEnabled = player.duration > 0
            currentTimeText.text = "00:00"
            totalTimeText.text = formatVideoTime(player.duration)
            if (douyinDownloadUrl != null && player.duration > 0) {
                infoText.text = "时长：${formatVideoTime(player.duration)}    画质：源站可用视频流    格式：MP4"
            }
            val hasVideoSource = parsedReady || localVideoUri != null
            updateWatermarkAvailability()
            controlsRow.visibility = if (hasVideoSource) View.VISIBLE else View.GONE
            downloadButton.visibility = if (parsedReady) View.VISIBLE else View.GONE
            downloadButton.text = "下载"
            audioButton.visibility = if (hasVideoSource && !audioOnly) View.VISIBLE else View.GONE
            trimVideoButton.visibility = if (localVideoUri != null && !audioOnly) View.VISIBLE else View.GONE
            rangeControlRow.visibility = if (hasVideoSource && !audioOnly) View.VISIBLE else View.GONE
            rangeSelector.setDuration(player.duration.toLong(), reset = true)
            if (audioOnly) {
                currentTimeText.text = "00:00"
                totalTimeText.text = formatVideoTime(player.duration)
                seekBar.max = player.duration.coerceAtLeast(1)
                seekBar.isEnabled = player.duration > 0
            }
            adjustVideoViewSize()
            if (pendingPlaybackStart) {
                pendingPlaybackStart = false
                runCatching {
                    videoView.start()
                    showPlaybackOverlay("Ⅱ", autoHide = true)
                    removeCallbacks(playbackUpdate)
                    post(playbackUpdate)
                }.onFailure {
                    statusText.text = "播放器启动失败：${it.javaClass.simpleName}"
                    showPlaybackOverlay("▶", autoHide = false)
                }
            } else {
                showPlaybackOverlay("▶", autoHide = false)
            }
        }
        videoView.setOnCompletionListener {
            pendingPlaybackStart = false
            showPlaybackOverlay("▶", autoHide = false)
        }
        videoView.setOnErrorListener { _, what, extra ->
            previewPrepared = false
            pendingPlaybackStart = false
            statusText.text = "在线试听/预览暂不可用（$what/$extra），仍可使用下方下载控件"
            playOverlay.visibility = View.GONE
            seekBar.isEnabled = false
            val hasVideoSource = parsedReady || localVideoUri != null
            updateWatermarkAvailability()
            controlsRow.visibility = if (hasVideoSource) View.VISIBLE else View.GONE
            downloadButton.visibility = if (parsedReady) View.VISIBLE else View.GONE
            downloadButton.text = "下载"
            audioButton.visibility = if (hasVideoSource && !audioOnly) View.VISIBLE else View.GONE
            trimVideoButton.visibility = if (hasVideoSource && !audioOnly) View.VISIBLE else View.GONE
            rangeControlRow.visibility = View.GONE
            true
        }
        refreshDownloadLocationLabel()
        registerLocationReceiver()
        restoreSession()
    }

    /** 判断 ScrollView 坐标系中的某个触点是否落在视频预览框内。 */
    private fun isTouchInsidePreview(scroll: View, event: MotionEvent, pointerIndex: Int): Boolean {
        if (!::previewContainer.isInitialized || previewContainer.width <= 0 || previewContainer.height <= 0) return false
        if (!::videoArea.isInitialized || videoArea.width <= 0 || videoArea.height <= 0) return false
        val previewLocation = IntArray(2)
        val scrollLocation = IntArray(2)
        videoArea.getLocationOnScreen(previewLocation)
        scroll.getLocationOnScreen(scrollLocation)
        val left = (previewLocation[0] - scrollLocation[0]).toFloat()
        val top = (previewLocation[1] - scrollLocation[1]).toFloat()
        val x = event.getX(pointerIndex)
        val y = event.getY(pointerIndex)
        return x >= left && x <= left + videoArea.width &&
            y >= top && y <= top + videoArea.height
    }

    /** 播放按钮可早于异步准备完成被点击；先记录请求，onPrepared 后再启动。 */
    private fun requestPreviewPlayback() {
        if (audioOnly) {
            val player = audioPlayer
            if (!audioPreviewPrepared || player == null) {
                pendingPlaybackStart = true
                showPlaybackOverlay("…", autoHide = false)
                statusText.text = "正在准备音频播放器…"
                return
            }
            runCatching {
                player.start()
                showPlaybackOverlay("Ⅱ", autoHide = true)
                removeCallbacks(playbackUpdate)
                post(playbackUpdate)
            }.onFailure {
                pendingPlaybackStart = false
                statusText.text = "音频播放启动失败：${it.message ?: it.javaClass.simpleName}"
                showPlaybackOverlay("▶", autoHide = false)
            }
            return
        }
        if (!previewPrepared) {
            pendingPlaybackStart = true
            showPlaybackOverlay("…", autoHide = false)
            statusText.text = "正在准备媒体预览…"
            return
        }
        runCatching {
            val startMs = rangeSelector.startMs.coerceAtMost(videoView.duration.toLong()).toInt()
            val endMs = rangeSelector.endMs.coerceAtMost(videoView.duration.toLong()).toInt()
            if (videoView.currentPosition < startMs || videoView.currentPosition >= endMs) {
                videoView.seekTo(startMs)
                currentTimeText.text = formatVideoTime(startMs)
            }
            videoView.start()
            showPlaybackOverlay("Ⅱ", autoHide = true)
            removeCallbacks(playbackUpdate)
            post(playbackUpdate)
        }.onFailure {
            pendingPlaybackStart = false
            statusText.text = "播放器启动失败：${it.javaClass.simpleName}"
            showPlaybackOverlay("▶", autoHide = false)
        }
    }

    /** 音频改用 MediaPlayer 播放；直连失败时先缓存完整音轨，再从本地文件准备播放器。 */
    private fun prepareAudioPreview(file: File) {
        prepareAudioPreview(file.absolutePath, emptyMap(), file)
    }

    private fun prepareAudioPreview(address: String, headers: Map<String, String>, cachedFile: File? = null) {
        releaseAudioPlayer()
        val generation = audioPreviewGeneration
        audioPreviewPrepared = false
        pendingPlaybackStart = false
        val player = MediaPlayer()
        audioPlayer = player
        runCatching {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            player.isLooping = true
            player.setOnPreparedListener { prepared ->
                if (audioPlayer !== prepared || generation != audioPreviewGeneration) return@setOnPreparedListener
                audioPreviewPrepared = true
                val duration = prepared.duration.coerceAtLeast(0)
                seekBar.max = duration.coerceAtLeast(1)
                seekBar.progress = 0
                seekBar.isEnabled = duration > 0
                rangeSelector.setDuration(duration.toLong(), reset = true)
                currentTimeText.text = "00:00"
                totalTimeText.text = if (duration > 0) formatVideoTime(duration) else {
                    parsedInfo?.duration?.takeIf { it > 0 }?.let { "%02d:%02d".format(it / 60, it % 60) } ?: "未知"
                }
                controlsRow.visibility = if (parsedReady) View.VISIBLE else View.GONE
                updateWatermarkAvailability()
                downloadButton.visibility = if (parsedReady) View.VISIBLE else View.GONE
                playOverlay.visibility = View.VISIBLE
                playOverlay.isEnabled = true
                playOverlay.alpha = 1f
                if (pendingPlaybackStart) {
                    pendingPlaybackStart = false
                    requestPreviewPlayback()
                } else showPlaybackOverlay("▶", autoHide = false)
                statusText.text = "音频已就绪，可以试听或拖动进度"
            }
            player.setOnCompletionListener {
                pendingPlaybackStart = false
                showPlaybackOverlay("▶", autoHide = false)
                seekBar.progress = 0
                currentTimeText.text = "00:00"
                removeCallbacks(playbackUpdate)
            }
            player.setOnErrorListener { _, what, extra ->
                if (audioPlayer === player && generation == audioPreviewGeneration) {
                    if (cachedFile == null) {
                        fallbackToCachedAudio(address, headers, player, generation, "播放器错误 $what/$extra")
                    } else {
                        audioPreviewPrepared = false
                        pendingPlaybackStart = false
                        seekBar.isEnabled = false
                        showPlaybackOverlay("▶", autoHide = false)
                        statusText.text = "本地音频缓存仍无法播放（$what/$extra），可直接下载缓存文件"
                        playOverlay.isEnabled = false
                        playOverlay.alpha = 0.45f
                    }
                }
                true
            }
            val playbackHeaders = headers.toMutableMap().apply {
                if (keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                    put("User-Agent", DESKTOP_VIDEO_UA)
                }
            }
            if (cachedFile != null) player.setDataSource(cachedFile.absolutePath)
            else player.setDataSource(context, Uri.parse(address), playbackHeaders)
            player.prepareAsync()
        }.onFailure { error ->
            if (audioPlayer === player && generation == audioPreviewGeneration) {
                if (cachedFile == null) {
                    fallbackToCachedAudio(address, headers, player, generation, error.message ?: error.javaClass.simpleName)
                } else {
                    releaseAudioPlayer()
                    statusText.text = "本地音频缓存准备失败：${error.message ?: error.javaClass.simpleName}；可直接下载缓存文件"
                    playOverlay.isEnabled = false
                    playOverlay.alpha = 0.45f
                    seekBar.isEnabled = false
                }
            }
        }
    }

    private fun fallbackToCachedAudio(
        address: String,
        headers: Map<String, String>,
        failedPlayer: MediaPlayer,
        generation: Int,
        reason: String,
    ) {
        if (audioPlayer !== failedPlayer || generation != audioPreviewGeneration) return
        releaseAudioPlayer()
        val cacheGeneration = audioPreviewGeneration
        val resumeAfterCache = pendingPlaybackStart
        pendingPlaybackStart = false
        audioPreviewPrepared = false
        playOverlay.isEnabled = false
        playOverlay.alpha = 0.55f
        seekBar.isEnabled = false
        statusText.text = "直连预览失败（$reason），正在缓存音频到本地…"
        progressInfoText.text = "正在缓存音频，缓存完成后自动准备本地播放器；下载时将复用该文件"
        progressInfoText.visibility = View.VISIBLE
        worker.execute {
            val cached = runCatching { downloadAudioPreviewToCache(address, headers) }
            cached.getOrNull()?.let { DownloadProSession.audioPreviewCachePath = it.absolutePath }
            post {
                if (!parsedReady || !audioOnly) {
                    cached.getOrNull()?.delete()
                    if (DownloadProSession.audioPreviewCachePath == cached.getOrNull()?.absolutePath) {
                        DownloadProSession.audioPreviewCachePath = null
                    }
                    return@post
                }
                if (cacheGeneration != audioPreviewGeneration) {
                    // 面板切走导致播放器释放时，保留已完成的缓存，供重新打开面板后复用。
                    audioPreviewCacheFile = cached.getOrNull()
                    return@post
                }
                cached.onSuccess { file ->
                    audioPreviewCacheFile = file
                    DownloadProSession.audioPreviewCachePath = file.absolutePath
                    progressInfoText.text = "音频已缓存（${formatFileSize(file.length())}），正在从本地准备试听…"
                    statusText.text = "音频已缓存到本地；下载按钮会直接保存这份缓存，不再重复请求源站"
                    playOverlay.isEnabled = true
                    playOverlay.alpha = 1f
                    progressBar.isIndeterminate = false
                    prepareAudioPreview(file)
                    pendingPlaybackStart = resumeAfterCache
                }.onFailure { error ->
                    progressInfoText.text = "本地缓存失败：${error.message ?: error.javaClass.simpleName}"
                    progressInfoText.visibility = View.VISIBLE
                    statusText.text = "音频直连和本地缓存均未成功；仍可尝试下载原音频"
                    playOverlay.isEnabled = false
                    playOverlay.alpha = 0.45f
                }
            }
        }
    }

    private fun downloadAudioPreviewToCache(address: String, headers: Map<String, String>): File {
        val uri = Uri.parse(address)
        val pathExt = uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
        val ext = (pathExt.takeIf { it in AUDIO_EXTENSIONS }
            ?: parsedInfo?.ext?.lowercase()?.takeIf { it in AUDIO_EXTENSIONS }
            ?: "m4a")
        val outputDir = File(context.cacheDir, "download-pro/audio-preview-${System.currentTimeMillis()}").apply { mkdirs() }
        if (pathExt in setOf("m3u8", "mpd")) {
            ensureRuntime()
            ensureFfmpeg()
            val request = YoutubeDLRequest(address).apply {
                addOption("--no-playlist")
                addOption("--no-mtime")
                addOption("-f", "bestaudio/best")
                addOption("-x")
                addOption("--audio-format", "m4a")
                addOption("--audio-quality", "0")
                addOption("-o", File(outputDir, "cached-audio.%(ext)s").absolutePath)
                headers.forEach { (name, value) -> addOption("--add-headers", "$name:$value") }
            }
            YoutubeDL.getInstance().execute(request, PROCESS_ID) { _, _, _ -> }
            return outputDir.listFiles()
                ?.filter { it.isFile && it.length() > 0L && it.name.startsWith("cached-audio") && it.extension.lowercase() in AUDIO_EXTENSIONS }
                ?.maxByOrNull { it.lastModified() }
                ?: error("音频流缓存完成但没有找到可播放文件")
        }
        val target = File(outputDir, "cached-audio-${System.currentTimeMillis()}.$ext")
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        if (headers.keys.none { it.equals("User-Agent", true) }) connection.setRequestProperty("User-Agent", DESKTOP_VIDEO_UA)
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("音频源返回 HTTP $code")
            if (connection.contentType?.contains("text/html", true) == true) error("源站返回网页而不是音频文件")
            connection.inputStream.use { input ->
                target.outputStream().buffered().use { output -> input.copyTo(output, 64 * 1024) }
            }
            if (target.length() < 1_024L) error("音频缓存文件过小，可能没有下载完整")
            val expected = connection.contentLengthLong
            if (expected > 0L && target.length() < expected) error("音频缓存未完整下载")
            return target
        } catch (error: Exception) {
            target.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun releaseAudioPlayer() {
        audioPreviewGeneration++
        audioPreviewPrepared = false
        audioPlayer?.let { player ->
            runCatching { player.setOnPreparedListener(null) }
            runCatching { player.setOnCompletionListener(null) }
            runCatching { player.setOnErrorListener(null) }
            runCatching { player.stop() }
            runCatching { player.reset() }
            runCatching { player.release() }
        }
        audioPlayer = null
    }

    private fun showPlaybackOverlay(symbol: String, autoHide: Boolean) {
        playOverlay.animate().cancel()
        playOverlay.text = symbol
        playOverlay.alpha = 1f
        playOverlay.visibility = View.VISIBLE
        if (autoHide) {
            playOverlay.animate().alpha(0f).setStartDelay(650L).setDuration(450L).withEndAction {
                val playing = if (audioOnly) audioPlayer?.isPlaying == true else videoView.isPlaying
                if (playing) playOverlay.visibility = View.GONE
            }.start()
        }
    }

    private fun formatVideoTime(milliseconds: Int): String {
        val totalSeconds = milliseconds.coerceAtLeast(0) / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
        else "%02d:%02d".format(minutes, seconds)
    }

    /** 视频在独立安全区域内等比例完整显示，底部控制条不会覆盖画面。 */
    private fun adjustVideoViewSize() {
        if (!::videoArea.isInitialized || basePreviewHeightPx <= 0 || previewGeometryFramePending) return
        // ScaleGestureDetector may deliver multiple updates between display frames.
        // Apply only the latest target once per vsync instead of forcing repeated
        // measure/layout passes on the UI thread.
        previewGeometryFramePending = true
        videoView.postOnAnimation {
            previewGeometryFramePending = false
            if (isAttachedToWindow && basePreviewHeightPx > 0) updatePreviewGeometry()
        }
    }

    /**
     * 按视频方向计算最大缩放：横屏视频以面板可用高度为上限，
     * 竖屏视频以面板可用宽度为上限；正方形视频同时受宽、高约束。
     * 这里返回相对“完整适配尺寸”的倍率，不使用固定倍数封顶。
     */
    private fun maxPreviewScale(): Float {
        if (videoWidth <= 0 || videoHeight <= 0 || basePreviewHeightPx <= 0) return 1.0f
        val parentWidth = (previewContainer.width.takeIf { it > 0 } ?: width).coerceAtLeast(dp(80))
        val availableWidth = (parentWidth - dp(32)).coerceAtLeast(dp(80))
        val availableHeight = (basePreviewHeightPx - dp(48)).coerceAtLeast(dp(80))
        val fit = minOf(
            availableWidth.toFloat() / videoWidth,
            availableHeight.toFloat() / videoHeight
        )
        val fittedWidth = videoWidth * fit
        val fittedHeight = videoHeight * fit
        val widthLimit = availableWidth / fittedWidth
        val heightLimit = availableHeight / fittedHeight
        // 最大缩放边界按视频方向选择；若基础适配已占满方向轴（上限约 1x），
        // 则切换到另一轴的剩余空间，避免横屏/方形视频被锁成只能缩小。
        // 放大后的超出部分由现有滚动视口承接，播放控件不参与缩放。
        val directionalLimit = when {
            videoWidth > videoHeight -> heightLimit
            videoHeight > videoWidth -> widthLimit
            else -> maxOf(widthLimit, heightLimit)
        }
        val alternateLimit = when {
            videoWidth > videoHeight -> widthLimit
            videoHeight > videoWidth -> heightLimit
            else -> minOf(widthLimit, heightLimit)
        }
        return maxOf(directionalLimit, alternateLimit, 1.0f)
    }

    /**
     * 缩放以未放大的可视区域为基准计算，宽度超出屏幕时由内部横向滚动视口承接，
     * 高度超出面板时由外层 ScrollView 承接；播放控件不参与视频缩放。
     */
    /**
     * 视频基础尺寸只在加载/视口变化时计算；缩放过程中不再改 LayoutParams。
     * TextureView 通过硬件合成变换缩放，控制栏与预览容器保持独立。
     */
    private fun updatePreviewGeometry() {
        if (!::previewContainer.isInitialized || !::previewScroll.isInitialized || !::videoArea.isInitialized) return
        val parentWidth = (previewContainer.width.takeIf { it > 0 } ?: width).coerceAtLeast(dp(80))
        val availableWidth = (parentWidth - dp(32)).coerceAtLeast(dp(80))
        val viewportHeight = (basePreviewHeightPx - dp(48)).coerceAtLeast(dp(80))
        val sourceW = videoWidth
        val sourceH = videoHeight

        val baseWidth: Int
        val baseHeight: Int
        if (sourceW > 0 && sourceH > 0) {
            val fit = minOf(availableWidth.toFloat() / sourceW, viewportHeight.toFloat() / sourceH)
            baseWidth = (sourceW * fit).toInt().coerceAtLeast(1)
            baseHeight = (sourceH * fit).toInt().coerceAtLeast(1)
        } else {
            baseWidth = availableWidth
            baseHeight = viewportHeight
        }

        // 放大时同步扩展独立视频视口的实际布局尺寸，而不是只放大 TextureView
        // 并让画面越界覆盖控件。控制栏位于视口之后，随视口高度一起向下移动。
        val zoomedWidth = maxOf(availableWidth, (baseWidth * previewScale).toInt())
        val zoomedHeight = maxOf(viewportHeight, (baseHeight * previewScale).toInt())
        val scrollLp = previewScroll.layoutParams as? LinearLayout.LayoutParams
            ?: LinearLayout.LayoutParams(-1, zoomedHeight)
        if (scrollLp.height != zoomedHeight) {
            scrollLp.height = zoomedHeight
            previewScroll.layoutParams = scrollLp
        }
        val areaLp = videoArea.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(zoomedWidth, zoomedHeight)
        if (areaLp.width != zoomedWidth || areaLp.height != zoomedHeight) {
            areaLp.width = zoomedWidth
            areaLp.height = zoomedHeight
            videoArea.layoutParams = areaLp
        }
        val videoLp = videoView.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(baseWidth, baseHeight, Gravity.CENTER)
        if (videoLp.width != baseWidth || videoLp.height != baseHeight || videoLp.gravity != Gravity.CENTER) {
            videoLp.width = baseWidth
            videoLp.height = baseHeight
            videoLp.gravity = Gravity.CENTER
            videoView.layoutParams = videoLp
        }
        val containerHeight = zoomedHeight + dp(3) + dp(6) + dp(42) + dp(24)
        val containerLp = previewContainer.layoutParams
        if (containerLp.height != containerHeight) {
            containerLp.height = containerHeight
            previewContainer.layoutParams = containerLp
        }
        videoView.setZoom(previewScale)
    }

    private fun rounded(fill: Int, stroke: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            setStroke(dp(1), stroke)
            cornerRadius = dp(10).toFloat()
        }

    private fun stylePrimary(button: Button) {
        button.isAllCaps = false
        button.textSize = 14f
        button.setTextColor(palette.onBrand)
        button.background = GradientDrawable().apply {
            setColor(palette.brand)
            cornerRadius = dp(11).toFloat()
        }
    }

    private fun styleSecondary(button: Button) {
        button.isAllCaps = false
        button.textSize = 13f
        button.setTextColor(palette.text)
        button.background = rounded(palette.surface, palette.faint)
    }

    /**
     * 扫描整段分享文案而不是只取第一个域名：清理零宽字符、包裹符和尾部标点，
     * 再按视频平台优先级选出一个结构有效的 URL。没有真实 URL 时返回空串。
     */
    private fun extractUrl(text: CharSequence): String {
        val source = text.toString()
            .replace(Regex("[\u200B-\u200F\uFEFF]"), "")
            .replace('\u00A0', ' ')
            .trim()
        if (source.isBlank()) return ""

        val pattern = Regex(
            """(?i)(?:https?://|//|www\.)[^\s<>"'“”‘’]+|(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z]{2,}(?::\d+)?(?:/[^\s<>"'“”‘’]*)?"""
        )
        val candidates = pattern.findAll(source).mapNotNull { match ->
            var candidate = match.value.trim().trim('(', '（', '[', '【', '{', '<', '"', '\'', '“', '‘')
            candidate = candidate.trimEnd('。', '，', ',', '.', '！', '!', '？', '?', '；', ';', '：', ':', '、', '”', '’', '"', '\'', '】', '）', ']', '}', '>')
            while (candidate.endsWith(")") && candidate.count { it == ')' } > candidate.count { it == '(' }) {
                candidate = candidate.dropLast(1)
            }
            if (candidate.isBlank()) return@mapNotNull null
            val normalized = when {
                candidate.startsWith("//") -> "https:$candidate"
                candidate.startsWith("http://", true) || candidate.startsWith("https://", true) -> candidate
                else -> "https://$candidate"
            }
            val uri = runCatching { Uri.parse(normalized) }.getOrNull() ?: return@mapNotNull null
            val host = uri.host?.lowercase().orEmpty()
            if (uri.scheme !in setOf("http", "https") ||
                host.length < 4 || !host.contains('.') ||
                host.startsWith('.') || host.endsWith('.') ||
                host.split('.').any { it.isBlank() || it.length > 63 || !it.matches(Regex("[a-z0-9-]+")) }
            ) return@mapNotNull null
            normalized
        }.distinct().toList()

        fun priority(value: String): Int {
            val host = Uri.parse(value).host.orEmpty().lowercase()
            return when {
                MusicShareLinkParser.isMusicUrl(value) -> 0
                isXHost(host) || isDouyinHost(host) -> 0
                host == "youtube.com" || host.endsWith(".youtube.com") ||
                    host == "youtu.be" || host == "bilibili.com" || host.endsWith(".bilibili.com") ||
                    host == "kuaishou.com" || host.endsWith(".kuaishou.com") -> 0
                host == "t.co" || host == "v.douyin.com" || host == "v.kuaishou.com" -> 1
                else -> 2
            }
        }
        return candidates.sortedBy(::priority).firstOrNull().orEmpty()
    }

    /** 保存最近成功解析的网址，最多保留 12 条；历史仅存本机。 */
    private fun rememberUrl(value: String) {
        val normalized = value.trim()
        if (normalized.isBlank()) return
        val prefs = context.getSharedPreferences("download_pro_history", Context.MODE_PRIVATE)
        val old = prefs.getString("urls", "").orEmpty().split("\\n").filter { it.isNotBlank() }
        val next = (listOf(normalized) + old.filterNot { it.equals(normalized, true) }).take(12)
        prefs.edit().putString("urls", next.joinToString("\\n")).apply()
    }

    /** 点击网址框内的历史图标，弹出可直接回填的最近解析网址。 */
    private fun showUrlHistory(anchor: View) {
        val prefs = context.getSharedPreferences("download_pro_history", Context.MODE_PRIVATE)
        val urls = prefs.getString("urls", "").orEmpty().split("\\n").filter { it.isNotBlank() }
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = rounded(palette.surface, palette.faint)
        }
        if (urls.isEmpty()) {
            content.addView(TextView(context).apply {
                text = "暂无历史解析网址"
                textSize = 12f
                setTextColor(palette.gloss)
                setPadding(dp(10), dp(12), dp(10), dp(12))
            })
        } else {
            urls.forEach { address ->
                content.addView(TextView(context).apply {
                    text = address
                    textSize = 12f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(palette.text)
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    isClickable = true
                    setOnClickListener {
                        urlInput.setText(address)
                        urlInput.setSelection(urlInput.text.length)
                        (tag as? android.widget.PopupWindow)?.dismiss()
                        searchVideo()
                    }
                }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                content.addView(View(context).apply {
                    setBackgroundColor(palette.faint)
                }, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
            }
        }
        val popup = android.widget.PopupWindow(
            content, (resources.displayMetrics.widthPixels - dp(28)).coerceAtLeast(dp(180)),
            ViewGroup.LayoutParams.WRAP_CONTENT, true,
        ).apply {
            elevation = dp(8).toFloat()
            isOutsideTouchable = true
            setBackgroundDrawable(rounded(palette.surface, palette.faint))
        }
        for (i in 0 until content.childCount) {
            (content.getChildAt(i) as? TextView)?.tag = popup
        }
        popup.showAsDropDown(anchor, 0, dp(4))
    }

    private fun updateWatermarkAvailability() {
        if (!::watermarkToggle.isInitialized) return
        val available = !audioOnly && previewPrepared && videoWidth > 0 && videoHeight > 0
        watermarkToggle.visibility = if (available) View.VISIBLE else View.GONE
        if (!available) {
            watermarkEnabled = false
            watermarkToggle.text = "视频去水印：关闭"
            watermarkSelections.clear()
            if (::watermarkSelectionOverlay.isInitialized) {
                watermarkSelectionOverlay.visibility = View.GONE
                watermarkSelectionOverlay.invalidate()
            }
            if (::watermarkPanel.isInitialized) {
                watermarkPanel.animate().cancel()
                watermarkPanel.alpha = 0f
                watermarkPanel.visibility = View.GONE
            }
        }
    }

    private fun resetParsedState() {
        DownloadProSession.parsedInfo = null
        DownloadProSession.parsedReady = false
        DownloadProSession.audioOnly = false
        DownloadProSession.localVideoUri = null
        localVideoUri = null
        updateWatermarkAvailability()
        context.getSharedPreferences(DownloadProStorage.PREFERENCES, Context.MODE_PRIVATE)
            .edit().remove(DownloadProStorage.LOCAL_VIDEO_URI).apply()
        DownloadProSession.audioPreviewCachePath = null
        audioPreviewCacheFile = null
        DownloadProSession.douyinDownloadUrl = null
        DownloadProSession.douyinPreviewUrl = null
        DownloadProSession.douyinTitle = null
        DownloadProSession.xDownloadUrl = null
        DownloadProSession.xTitle = null
        DownloadProSession.infoText = ""
        DownloadProSession.fileSize = 0L
        DownloadProSession.lastResult = ""
        DownloadProSession.statusText = "网址已更改，点击搜索重新解析"
        parsedFileSize = 0L
        destroyDouyinWebView()
        parsedInfo = null
        parsedReady = false
        audioOnly = false
        previewPrepared = false
        videoWidth = 0
        videoHeight = 0
        updateWatermarkAvailability()
        xDownloadUrl = null
        xTitle = null
        douyinDownloadUrl = null
        douyinPreviewUrl = null
        douyinTitle = null
        runCatching { videoView.stopPlayback() }
        releaseAudioPlayer()
        videoView.visibility = View.VISIBLE
        playOverlay.animate().cancel()
        playOverlay.visibility = View.GONE
        playOverlay.isEnabled = false
        playOverlay.alpha = 1f
        audioArtwork.visibility = View.GONE
        rangeControlRow.visibility = View.GONE
        seekBar.progress = 0
        seekBar.isEnabled = false
        controlsRow.visibility = View.GONE
        currentTimeText.text = "00:00"
        totalTimeText.text = "00:00"
        downloadButton.visibility = View.GONE
        audioButton.visibility = View.GONE
        removeCallbacks(playbackUpdate)
        updateSearchButtonLabel()
        infoText.visibility = View.GONE
        progressInfoText.visibility = View.GONE
        progressBar.visibility = View.GONE
        infoPanel.visibility = View.GONE
        previewContainer.visibility = View.GONE
        statusText.text = "网址已更改，点击搜索重新解析"
    }

    private fun searchVideo() {
        val original = urlInput.text.toString()
        val url = extractUrl(original)
        if (url.isBlank()) {
            statusText.text = "没有识别到媒体网址，请粘贴音乐或视频 App 分享链接"
            return
        }
        val musicShare = MusicShareLinkParser.parse(url)
        val sourceUrl = musicShare?.canonicalUrl ?: url
        if (sourceUrl != original.trim()) {
            urlInput.setText(sourceUrl)
            urlInput.setSelection(urlInput.text.length)
        }
        val uri = runCatching { Uri.parse(sourceUrl) }.getOrNull()
        if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            statusText.text = "请粘贴有效的 http 或 https 媒体网址"
            return
        }
        // 开始解析网络媒体时清除先前的本地文件来源，避免按钮误把网络视频当成本地视频提取。
        localVideoUri = null
        DownloadProSession.localVideoUri = null
        previewPrepared = false
        videoWidth = 0
        videoHeight = 0
        updateWatermarkAvailability()
        context.getSharedPreferences(DownloadProStorage.PREFERENCES, Context.MODE_PRIVATE)
            .edit().remove(DownloadProStorage.LOCAL_VIDEO_URI).apply()
        if (isDouyinHost(uri.host.orEmpty()) && musicShare?.platform != "汽水音乐") {
            searchDouyin(sourceUrl)
            return
        }
        val xPlatform = isXHost(uri.host.orEmpty())
        if (busy) return
        busy = true
        searchButton.isEnabled = false
        searchButton.text = "解析中…"
        infoPanel.visibility = View.VISIBLE
        infoText.visibility = View.GONE
        progressInfoText.text = "正在解析媒体信息…"
        progressInfoText.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        progressBar.visibility = View.VISIBLE
        statusText.text = if (musicShare != null) "正在解析${musicShare.platform}分享链接…" else "正在本机解析媒体信息…"
        worker.execute {
            try {
                val xInfo = if (xPlatform) {
                    post { statusText.text = "正在通过公开推文媒体接口解析 X 视频…" }
                    runCatching { resolveXVideo(sourceUrl) }.getOrNull()
                } else null
                val info = if (xInfo == null) {
                    ensureRuntime()
                    fun infoRequest() = YoutubeDLRequest(sourceUrl).apply {
                        addOption("--no-playlist")
                        addOption("-f", if (musicShare != null) "bestaudio/best" else "best[ext=mp4]/best")
                        addOption("--extractor-retries", "3")
                        if (xPlatform) {
                            addOption("--add-headers", "Referer:https://x.com/")
                            addOption("--add-headers", "User-Agent:" + DESKTOP_VIDEO_UA)
                        }
                    }
                    try {
                        YoutubeDL.getInstance().getInfo(infoRequest())
                    } catch (firstError: Exception) {
                        if (!xPlatform) throw firstError
                        post { statusText.text = "公开媒体接口暂不可用，正在尝试更新 yt-dlp 后备解析器…" }
                        val updateResult = runCatching {
                            YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, YoutubeDL.UpdateChannel.NIGHTLY)
                        }
                        if (updateResult.isFailure) post { statusText.text = "解析器更新暂不可用，继续用当前版本重试…" }
                        try {
                            YoutubeDL.getInstance().getInfo(infoRequest())
                        } catch (retryError: Exception) {
                            val updateMessage = updateResult.exceptionOrNull()?.message
                            throw IllegalStateException(
                                buildString {
                                    append("X 公开媒体接口与 yt-dlp 后备解析均失败")
                                    if (!updateMessage.isNullOrBlank()) append("；更新源：").append(updateMessage)
                                    append("；解析错误：").append(retryError.message ?: firstError.message)
                                }, retryError,
                            )
                        }
                    }
                } else null

                val parsedSize = if (xInfo != null) {
                    probeRemoteFileSize(xInfo.url, mapOf("User-Agent" to DESKTOP_VIDEO_UA, "Referer" to "https://x.com/"))
                } else {
                    val parsed = info ?: error("没有取得可用视频信息")
                    reflectedVideoSize(parsed).takeIf { it > 0L }
                        ?: parsed.url?.takeIf { it.isNotBlank() }?.let { probeRemoteFileSize(it, parsed.httpHeaders ?: emptyMap()) }
                        ?: 0L
                }

                post {
                    parsedReady = true
                    parsedFileSize = parsedSize
                    if (xInfo != null) {
                        audioArtwork.visibility = View.GONE
                        parsedInfo = null
                        xDownloadUrl = xInfo.url
                        xTitle = xInfo.title
                        infoText.text = buildString {
                            append("文件大小：").append(formatFileSize(parsedFileSize))
                            append("    时长：").append(if (xInfo.duration > 0) formatVideoTime(xInfo.duration * 1000) else "未知")
                            append("    格式：MP4")
                            append("\n画质：").append(if (xInfo.width > 0 && xInfo.height > 0) "${xInfo.width}×${xInfo.height}" else "未知")
                        }
                        progressBar.visibility = View.GONE
                        progressInfoText.visibility = View.GONE
                        infoText.visibility = View.VISIBLE
                        previewContainer.visibility = View.VISIBLE
                        playOverlay.visibility = View.GONE
                        seekBar.isEnabled = false
                        downloadButton.visibility = View.VISIBLE
                        audioButton.visibility = View.VISIBLE
                        videoWidth = 0
                        videoHeight = 0
                        videoView.setVideoURI(Uri.parse(xInfo.url), mapOf("User-Agent" to DESKTOP_VIDEO_UA, "Referer" to "https://x.com/"))
                        adjustVideoViewSize()
                        statusText.text = "X 视频解析成功；预览准备完成后显示播放按钮"
                    } else {
                        val parsed = info ?: error("没有取得可用视频信息")
                        parsedInfo = parsed
                        audioOnly = isAudioOnlyInfo(parsed, sourceUrl, musicShare != null)
                        val duration = parsed.duration.coerceAtLeast(0)
                        val durationText = "%02d:%02d".format(duration / 60, duration % 60)
                        val resolution = if (parsed.width > 0 && parsed.height > 0) "${parsed.width}×${parsed.height}" else parsed.resolution ?: "未知"
                        infoText.text = buildString {
                            append("文件大小：").append(formatFileSize(parsedFileSize))
                            append("    时长：").append(durationText)
                            append("    格式：").append(parsed.ext ?: parsed.format ?: "未知")
                            append("\n画质：").append(resolution)
                        }
                        progressBar.visibility = View.GONE
                        progressInfoText.visibility = View.GONE
                        infoText.visibility = View.VISIBLE
                        // 音频和视频统一使用同一个 VideoView、播放按钮、SeekBar 与 controlsRow。
                        // 音频只改变预览区图标和下载目标，不再生成独立功能按键或控制栏。
                        // 音频必须使用 formats 中真实音轨地址，并携带该格式自己的鉴权请求头。
                        // 不能把分享页 URL 当成音轨 URL 交给 MediaPlayer。
                        val audioPreview = if (audioOnly) reflectedAudioPreviewSource(parsed) else null
                        val previewUrl = if (audioOnly) {
                            audioPreview?.url ?: parsed.url?.takeIf {
                                isDirectAudioPreviewUrl(it, parsed.ext ?: parsed.format)
                            }
                        } else {
                            parsed.url?.takeIf { it.isNotBlank() }
                        }
                        val previewHeaders = (parsed.httpHeaders ?: emptyMap()) + (audioPreview?.headers ?: emptyMap())
                        runCatching { videoView.stopPlayback() }
                        releaseAudioPlayer()
                        previewPrepared = false
                        pendingPlaybackStart = false
                        videoView.visibility = if (audioOnly) View.GONE else View.VISIBLE
                        videoArea.visibility = View.VISIBLE
                        videoArea.setBackgroundColor(if (audioOnly) 0x33202020 else android.graphics.Color.TRANSPARENT)
                        audioArtwork.visibility = if (audioOnly) View.VISIBLE else View.GONE
                        previewContainer.visibility = View.VISIBLE
                        // 音频没有视频帧尺寸，不能等待 VideoView 的 videoWidth/videoHeight 才显示控件。
                        // 统一播放器在解析完成后立即显示；音频预览使用封面区，准备完成后再启用进度拖动。
                        controlsRow.visibility = if (audioOnly || previewUrl == null) View.VISIBLE else View.GONE
                        playOverlay.visibility = if (audioOnly) View.VISIBLE else View.GONE
                        playOverlay.isEnabled = previewUrl != null
                        playOverlay.alpha = if (previewUrl != null) 1f else 0.45f
                        seekBar.progress = 0
                        seekBar.isEnabled = false
                        currentTimeText.text = "00:00"
                        totalTimeText.text = durationText
                        downloadButton.text = "下载"
                        downloadButton.visibility = View.VISIBLE
                        audioButton.visibility = if (audioOnly) View.GONE else View.VISIBLE
                        videoWidth = 0
                        videoHeight = 0
                        if (previewUrl != null) {
                            if (audioOnly) {
                                prepareAudioPreview(previewUrl, previewHeaders)
                            } else {
                                previewPrepared = false
                                pendingPlaybackStart = false
                                videoView.setVideoURI(Uri.parse(previewUrl), parsed.httpHeaders ?: emptyMap())
                            }
                        }
                        statusText.text = when {
                            audioOnly && musicShare != null -> "已识别为${musicShare.platform}音乐分享链接；可试听或下载保存"
                            audioOnly && previewUrl != null -> "已识别为音频文件；使用与视频相同的播放控件试听和下载"
                            audioOnly -> "已识别为音频文件；当前源站未提供试听地址，仍可使用同一下载按钮保存"
                            previewUrl != null -> "解析成功；预览准备完成后显示播放按钮，可下载视频"
                            else -> "已解析到媒体信息，但没有可直接预览的单文件地址；仍可下载"
                        }
                    }
                    updateWatermarkAvailability()
                    rememberUrl(sourceUrl)
                    DownloadProSession.url = sourceUrl
                    DownloadProSession.parsedInfo = parsedInfo
                    DownloadProSession.parsedReady = true
                    DownloadProSession.audioOnly = audioOnly
                    DownloadProSession.douyinDownloadUrl = douyinDownloadUrl
                    DownloadProSession.douyinPreviewUrl = douyinPreviewUrl
                    DownloadProSession.douyinTitle = douyinTitle
                    DownloadProSession.xDownloadUrl = xDownloadUrl
                    DownloadProSession.xTitle = xTitle
                    DownloadProSession.infoText = infoText.text.toString()
                    DownloadProSession.fileSize = parsedFileSize
                    DownloadProSession.lastResult = ""
                    DownloadProSession.statusText = statusText.text.toString()
                    searchButton.text = "搜索"
                    searchButton.isEnabled = true
                    progressBar.isIndeterminate = false
                    progressBar.visibility = View.GONE
                    busy = false
                }
            } catch (error: Exception) {
                post {
                    statusText.text = if (musicShare != null)
                        "已识别为${musicShare.platform}分享链接，但当前解析器未取得公开可用音轨：${error.message?.lineSequence()?.lastOrNull()?.take(90) ?: "暂不支持"}"
                    else "解析失败：${error.message?.lineSequence()?.lastOrNull()?.take(120) ?: "当前链接暂不支持"}"
                    searchButton.text = "搜索"
                    searchButton.isEnabled = true
                    progressBar.isIndeterminate = false
                    progressBar.visibility = View.GONE
                    progressInfoText.visibility = View.GONE
                    infoPanel.visibility = View.GONE
                    busy = false
                }
            }
        }
    }

    /**
     * 抖音页面必须站点 JavaScript 才能取得作品详情。纯 HTTP 抓分享页会落到
     * byted_acrawler 校验页；这里用挂在当前面板窗口中的 1×1 透明 WebView 执行页面脚本。
     */
    private fun searchDouyin(url: String) {
        if (busy) return
        busy = true
        searchButton.isEnabled = false
        searchButton.text = "解析中…"
        infoPanel.visibility = View.VISIBLE
        infoText.visibility = View.GONE
        progressInfoText.text = "正在解析视频信息…"
        progressInfoText.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        progressBar.visibility = View.VISIBLE
        statusText.text = "正在通过页面验证并读取抖音作品信息…"

        destroyDouyinWebView()
        val web = WebView(context)
        douyinWebView = web
        douyinPollStarted = false
        web.alpha = 0f
        web.isFocusable = false
        web.isClickable = false
        web.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.databaseEnabled = true
        web.settings.useWideViewPort = true
        web.settings.loadWithOverviewMode = true
        web.settings.loadsImagesAutomatically = false
        // 抖音详情页需要桌面渲染分支；只有能同步对齐 Client Hints 时才切换桌面 UA。
        val desktopUaEnabled = WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)
        if (desktopUaEnabled) {
            val desktopUa = buildDesktopUserAgent()
            web.settings.userAgentString = desktopUa
            alignDesktopClientHints(web.settings, desktopUa)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        addView(web, LayoutParams(1, 1))

        val documentStartInstalled = if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching {
                if (desktopUaEnabled) {
                    WebViewCompat.addDocumentStartJavaScript(web, DOUYIN_PLATFORM_JS, setOf("*"))
                }
                WebViewCompat.addDocumentStartJavaScript(web, DOUYIN_DETAIL_HOOK_JS, setOf("*"))
                true
            }.getOrDefault(false)
        } else false
        if (!documentStartInstalled) statusText.text = "正在使用兼容页面解析模式…"

        val startedAt = SystemClock.elapsedRealtime()
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, pageUrl, favicon)
                if (!documentStartInstalled) {
                    // 旧版 WebView 的降级注入；若站点脚本先执行，后续仍会尝试读取 SSR/DOM 数据。
                    if (desktopUaEnabled) view?.evaluateJavascript(DOUYIN_PLATFORM_JS, null)
                    view?.evaluateJavascript(DOUYIN_DETAIL_HOOK_JS, null)
                }
            }

            override fun onPageFinished(view: WebView?, pageUrl: String?) {
                super.onPageFinished(view, pageUrl)
                if (view === douyinWebView && !douyinPollStarted) {
                    douyinPollStarted = true
                    pollDouyinPage(web, url, startedAt)
                }
            }
        }
        web.loadUrl(url)
        // 即使页面没有触发 onPageFinished，也从加载后开始轮询；避免网络加载卡住时永远没有超时。
        web.postDelayed({
            if (web === douyinWebView && !douyinPollStarted) {
                douyinPollStarted = true
                pollDouyinPage(web, url, startedAt)
            }
        }, 1_500L)
    }

    private fun pollDouyinPage(web: WebView, originalUrl: String, startedAt: Long) {
        if (web !== douyinWebView || !busy) return
        web.evaluateJavascript(DOUYIN_DETAIL_EXTRACT_JS) { raw ->
            if (web !== douyinWebView || !busy) return@evaluateJavascript
            val payloadText = runCatching {
                val parsed = org.json.JSONTokener(raw ?: "null").nextValue()
                if (parsed is String) parsed else raw
            }.getOrNull()
            val payload = runCatching {
                payloadText?.takeIf { it.isNotBlank() && it != "null" }?.let(::JSONObject)
            }.getOrNull()
            val directUrl = payload?.optString("url")?.takeIf {
                it.startsWith("https://") || it.startsWith("http://")
            }
            if (!directUrl.isNullOrBlank()) {
                val title = payload?.optString("title")?.takeIf { it.isNotBlank() } ?: "douyin_video"
                val author = payload?.optString("author").orEmpty()
                val cleanUrl = directUrl.replace("/playwm/", "/play/")
                val downloadUrl = withDouyinRatio(cleanUrl, "default")
                val previewUrl = withDouyinRatio(cleanUrl, "1080p")
                destroyDouyinWebView()
                worker.execute {
                    val size = probeRemoteFileSize(previewUrl, mapOf("User-Agent" to DOUYIN_UA, "Referer" to "https://www.douyin.com/"))
                    post {
                        parsedInfo = null
                        parsedReady = true
                        updateWatermarkAvailability()
                        parsedFileSize = size
                        douyinDownloadUrl = downloadUrl
                        douyinPreviewUrl = previewUrl
                        douyinTitle = title
                        infoText.text = "文件大小：${formatFileSize(size)}    时长：读取预览后显示    格式：MP4\n画质：源站可用视频流"
                        progressInfoText.visibility = View.GONE
                        infoText.visibility = View.VISIBLE
                        previewContainer.visibility = View.VISIBLE
                        playOverlay.visibility = View.GONE
                        seekBar.isEnabled = false
                        downloadButton.visibility = View.VISIBLE
                        audioButton.visibility = View.VISIBLE
                        videoView.setVideoURI(
                            Uri.parse(previewUrl),
                            mapOf("User-Agent" to DOUYIN_UA, "Referer" to "https://www.douyin.com/"),
                        )
                        DownloadProSession.url = originalUrl
                        DownloadProSession.parsedInfo = null
                        DownloadProSession.parsedReady = true
                        DownloadProSession.douyinDownloadUrl = downloadUrl
                        DownloadProSession.douyinPreviewUrl = previewUrl
                        DownloadProSession.douyinTitle = title
                        DownloadProSession.xDownloadUrl = null
                        DownloadProSession.xTitle = null
                        DownloadProSession.infoText = infoText.text.toString()
                        DownloadProSession.fileSize = size
                        DownloadProSession.lastResult = ""
                        searchButton.text = "搜索"
                        searchButton.isEnabled = true
                        progressBar.isIndeterminate = false
                        progressBar.visibility = View.GONE
                        progressInfoText.visibility = View.GONE
                        statusText.text = "抖音解析成功；可预览并下载源站提供的视频流"
                        DownloadProSession.statusText = statusText.text.toString()
                        busy = false
                    }
                }
            } else if (SystemClock.elapsedRealtime() - startedAt < 55_000L) {
                web.postDelayed({ pollDouyinPage(web, originalUrl, startedAt) }, 650L)
            } else {
                destroyDouyinWebView()
                post {
                    statusText.text = "抖音页面未返回可用视频直链。请确认是公开作品分享链接后重试"
                    searchButton.text = "搜索"
                    searchButton.isEnabled = true
                    progressBar.isIndeterminate = false
                    progressBar.visibility = View.GONE
                    progressInfoText.visibility = View.GONE
                    infoPanel.visibility = View.GONE
                    busy = false
                }
            }
        }
    }

    private fun buildDesktopUserAgent(): String {
        val major = runCatching {
            Regex("Chrome/(\\d+)").find(WebSettings.getDefaultUserAgent(context))?.groupValues?.get(1)
        }.getOrNull() ?: "131"
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
    }

    private fun alignDesktopClientHints(settings: WebSettings, userAgent: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        val major = Regex("Chrome/(\\d+)").find(userAgent)?.groupValues?.get(1) ?: "131"
        val full = "$major.0.0.0"
        val brands = listOf(
            Triple("Google Chrome", major, full),
            Triple("Chromium", major, full),
            Triple("Not_A Brand", "24", "24.0.0.0"),
        ).map { (brand, brandMajor, brandFull) ->
            UserAgentMetadata.BrandVersion.Builder()
                .setBrand(brand)
                .setMajorVersion(brandMajor)
                .setFullVersion(brandFull)
                .build()
        }
        val metadata = UserAgentMetadata.Builder()
            .setBrandVersionList(brands)
            .setFullVersion(full)
            .setPlatform("Windows")
            .setPlatformVersion("10.0.0")
            .setArchitecture("x86")
            .setModel("")
            .setMobile(false)
            .setWow64(false)
            .build()
        WebSettingsCompat.setUserAgentMetadata(settings, metadata)
    }

    private fun destroyDouyinWebView() {
        val web = douyinWebView ?: return
        douyinWebView = null
        douyinPollStarted = false
        runCatching { web.stopLoading() }
        runCatching { (web.parent as? ViewGroup)?.removeView(web) }
        runCatching { web.destroy() }
    }

    private fun isDouyinHost(host: String): Boolean {
        val value = host.lowercase()
        return value == "douyin.com" || value.endsWith(".douyin.com") ||
            value == "iesdouyin.com" || value.endsWith(".iesdouyin.com")
    }

    private fun isXHost(host: String): Boolean {
        val value = host.lowercase()
        return value == "x.com" || value.endsWith(".x.com") ||
            value == "twitter.com" || value.endsWith(".twitter.com")
    }

    private fun resolveDouyinId(input: String): String {
        var current = URL(input)
        repeat(8) {
            val connection = current.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 12_000
            connection.readTimeout = 12_000
            connection.setRequestProperty("User-Agent", DOUYIN_UA)
            val code = connection.responseCode
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            if (code in 300..399 && !location.isNullOrBlank()) {
                current = URL(current, location)
            } else {
                return extractAwemeId(current.toString())
                    ?: extractAwemeId(input)
                    ?: error("无法从抖音短链接中识别作品编号")
            }
        }
        return extractAwemeId(current.toString())
            ?: extractAwemeId(input)
            ?: error("抖音短链接跳转次数过多或作品编号缺失")
    }

    private fun extractAwemeId(url: String): String? {
        return Regex("/(?:video|share/video)/([0-9]+)").find(url)?.groupValues?.get(1)
            ?: Regex("[?&]modal_id=([0-9]+)").find(url)?.groupValues?.get(1)
    }

    private fun fetchDouyinSharePage(awemeId: String): String {
        val connection = URL("https://www.iesdouyin.com/share/video/$awemeId/")
            .openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("User-Agent", DOUYIN_UA)
        connection.setRequestProperty("Referer", "https://www.douyin.com/")
        connection.setRequestProperty("Accept", "text/html,application/xhtml+xml")
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("抖音分享页返回 HTTP $code")
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun parseDouyinTitle(html: String, awemeId: String): String {
        val raw = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.getOrNull(1)
        val decoded = raw?.let { Html.fromHtml(it, Html.FROM_HTML_MODE_LEGACY).toString().trim() }
            ?.takeIf { it.isNotBlank() }
            ?: "douyin_$awemeId"
        return decoded
            .replace('/', '_')
            .replace(':', '_')
            .replace('*', '_')
            .replace('?', '_')
            .replace('<', '_')
            .replace('>', '_')
            .replace('|', '_')
            .take(80)
    }

    private fun extractDouyinPlayUrl(html: String): String? {
        var searchFrom = 0
        val slash = 92.toChar().toString()
        while (searchFrom < html.length) {
            val key = html.indexOf("play_addr", searchFrom)
            if (key < 0) return null
            val start = html.indexOf('{', key)
            if (start < 0) return null
            val end = findJsonObjectEnd(html, start)
            if (end < 0) {
                searchFrom = key + "play_addr".length
                continue
            }
            val raw = html.substring(start, end + 1)
            val normalized = raw.replace(slash + "/", "/").replace(slash + "u002F", "/")
            val json = runCatching { JSONObject(normalized) }.getOrNull()
                ?: runCatching { JSONObject(normalized.replace(slash + "\"", "\"")) }.getOrNull()
            val urls = json?.optJSONArray("url_list")
            if (urls != null) {
                val candidates = (0 until urls.length()).mapNotNull { index ->
                    urls.optString(index).takeIf { it.startsWith("http://") || it.startsWith("https://") }
                }
                val preferred = candidates.firstOrNull {
                    !it.contains("playwm", ignoreCase = true) && !it.contains("watermark", ignoreCase = true)
                } ?: candidates.firstOrNull()
                if (!preferred.isNullOrBlank()) return preferred
            }
            searchFrom = key + "play_addr".length
        }
        return null
    }

    private fun findJsonObjectEnd(source: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until source.length) {
            val char = source[index]
            if (inString) {
                if (escaped) escaped = false
                else if (char.code == 92) escaped = true
                else if (char == '"') inString = false
            } else {
                when (char) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return index
                    }
                }
            }
        }
        return -1
    }

    private fun withDouyinRatio(url: String, ratio: String): String {
        val pattern = Regex("([?&]ratio=)[^&]*")
        return if (pattern.containsMatchIn(url)) {
            pattern.replace(url) { it.groupValues[1] + ratio }
        } else {
            url + (if (url.contains('?')) "&" else "?") + "ratio=" + ratio
        }
    }

    /** 从当前已解析的视频源提取独立 MP3 音轨，保存到系统音乐库。 */
    private fun extractAudio() {
        if (busy) return
        localVideoUri?.let { extractLocalAudio(it); return }
        if (!parsedReady) {
            Toast.makeText(context, "请先解析视频或打开本地视频", Toast.LENGTH_SHORT).show()
            return
        }
        val xUrl = xDownloadUrl
        val douyinUrl = douyinDownloadUrl
        val sourceUrl = when {
            !xUrl.isNullOrBlank() -> xUrl
            !douyinUrl.isNullOrBlank() -> douyinUrl
            else -> urlInput.text.toString().trim()
        }
        if (sourceUrl.isBlank()) {
            Toast.makeText(context, "请先解析视频", Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        audioButton.isEnabled = false
        audioButton.text = "提取中…"
        downloadButton.isEnabled = false
        progressInfoText.text = "正在提取音频：准备读取音轨…"
        progressInfoText.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        progressBar.visibility = View.VISIBLE
        infoPanel.visibility = View.VISIBLE
        worker.execute {
            try {
                ensureRuntime()
                ensureFfmpeg()
                val outputDir = File(context.cacheDir, "download-pro/audio-${System.currentTimeMillis()}").apply { mkdirs() }
                val request = YoutubeDLRequest(sourceUrl).apply {
                    addOption("--no-playlist")
                    addOption("--no-mtime")
                    addOption("-f", "bestaudio/best")
                    if (rangeControlRow.visibility == View.VISIBLE && rangeSelector.endMs > rangeSelector.startMs) {
                        addOption("--download-sections", "*${formatYtDlpTime(rangeSelector.startMs)}-${formatYtDlpTime(rangeSelector.endMs)}")
                        addOption("--force-keyframes-at-cuts")
                    }
                    addOption("-x")
                    addOption("--audio-format", "mp3")
                    addOption("--audio-quality", "0")
                    addOption("-o", File(outputDir, "audio.%(ext)s").absolutePath)
                    if (!xUrl.isNullOrBlank()) {
                        addOption("--add-headers", "Referer:https://x.com/")
                        addOption("--add-headers", "User-Agent:" + DESKTOP_VIDEO_UA)
                    } else if (!douyinUrl.isNullOrBlank()) {
                        addOption("--add-headers", "Referer:https://www.douyin.com/")
                        addOption("--add-headers", "User-Agent:" + DOUYIN_UA)
                    }
                }
                YoutubeDL.getInstance().execute(request, PROCESS_ID) { progress, _, line ->
                    post {
                        val percent = progress.toInt().coerceIn(0, 100)
                        progressBar.progress = percent
                        progressInfoText.text = if (line.isNotBlank()) {
                            "正在提取音频：$percent%  ${line.take(64)}"
                        } else {
                            "正在提取音频：$percent%"
                        }
                    }
                }
                val file = outputDir.listFiles()
                    ?.filter { it.isFile && it.length() > 0L && it.extension.equals("mp3", true) }
                    ?.maxByOrNull { it.lastModified() }
                    ?: error("音频提取完成，但没有找到 MP3 文件")
                val savedPath = saveAudioToDestination(file)
                val savedSize = file.length()
                file.delete()
                outputDir.deleteRecursively()
                post {
                    val resultText = "音频已保存：$savedPath\n文件大小：${formatFileSize(savedSize)}"
                    progressBar.visibility = View.GONE
                    progressInfoText.text = resultText
                    progressInfoText.visibility = View.VISIBLE
                    audioButton.text = "提取音频"
                    audioButton.isEnabled = true
                    downloadButton.isEnabled = true
                    busy = false
                    DownloadProSession.lastResult = resultText
                    DownloadProSession.statusText = "音频提取完成"
                    Toast.makeText(context, resultText, Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                post {
                    progressInfoText.text = "音频提取失败：${error.message?.lineSequence()?.lastOrNull()?.take(100) ?: "请检查网络或稍后重试"}"
                    progressInfoText.visibility = View.VISIBLE
                    progressBar.visibility = View.GONE
                    audioButton.text = "提取音频"
                    audioButton.isEnabled = true
                    downloadButton.isEnabled = true
                    busy = false
                }
            }
        }
    }

    private fun downloadVideo() {
        val xUrl = xDownloadUrl
        if (!xUrl.isNullOrBlank()) {
            downloadXVideo(xUrl, xTitle ?: "x_video")
            return
        }
        val douyinUrl = douyinDownloadUrl
        if (douyinUrl != null) {
            downloadDouyin(douyinUrl, douyinTitle ?: "douyin")
            return
        }
        if (audioOnly) {
            val cached = audioPreviewCacheFile?.takeIf { it.isFile && it.length() > 0L }
            if (cached != null) {
                saveCachedAudio(cached)
                return
            }
        }
        val info = parsedInfo ?: return
        val url = urlInput.text.toString().trim()
        if (busy) return
        busy = true
        downloadButton.isEnabled = false
        downloadButton.text = "下载中…"
        infoPanel.visibility = View.VISIBLE
        progressInfoText.text = "正在下载：准备连接视频源…"
        progressInfoText.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        progressBar.visibility = View.VISIBLE
        statusText.text = "正在获取源站最高可用画质…"
        worker.execute {
            try {
                ensureRuntime()
                ensureFfmpeg()
                val outputDir = File(context.cacheDir, "download-pro/${System.currentTimeMillis()}").apply { mkdirs() }
                val request = YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("--no-mtime")
                    if (audioOnly) {
                        addOption("-f", "bestaudio/best")
                        addOption("-x")
                        addOption("--audio-format", "mp3")
                        addOption("--audio-quality", "0")
                    } else {
                        addOption("-f", "bestvideo*+bestaudio/best")
                        addOption("--merge-output-format", "mp4")
                    }
                    addOption("-o", File(outputDir, "%(id)s.%(ext)s").absolutePath)
                }
                YoutubeDL.getInstance().execute(request, PROCESS_ID) { progress, _, line ->
                    post {
                        val percent = progress.toInt().coerceIn(0, 100)
                        progressBar.progress = percent
                        progressInfoText.text = "正在下载：$percent%"
                        if (line.isNotBlank()) progressInfoText.text = "正在下载：$percent%  ${line.take(70)}"
                    }
                }
                val file = outputDir.listFiles()
                    ?.filter { it.isFile && it.length() > 0L }
                    ?.maxByOrNull { it.lastModified() }
                    ?: error("下载完成但没有找到视频文件")
                val savedPath = if (audioOnly) saveAudioToDestination(file) else saveVideoToDestination(file)
                val savedSize = file.length()
                file.delete()
                outputDir.deleteRecursively()
                post {
                    val resultText = "已保存：$savedPath\n文件大小：${formatFileSize(savedSize)}"
                    progressBar.visibility = View.GONE
                    progressInfoText.text = resultText
                    progressInfoText.visibility = View.VISIBLE
                    downloadButton.text = "下载"
                    downloadButton.isEnabled = true
                    busy = false
                    DownloadProSession.lastResult = resultText
                    DownloadProSession.statusText = if (audioOnly) "音乐下载完成" else "视频下载完成"
                    Toast.makeText(context, resultText, Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                post {
                    progressInfoText.text = "下载失败：${error.message?.lineSequence()?.lastOrNull()?.take(100) ?: "请检查网络或稍后重试"}"
                    progressInfoText.visibility = View.VISIBLE
                    downloadButton.text = "下载"
                    downloadButton.isEnabled = true
                    progressBar.visibility = View.GONE
                    busy = false
                }
            }
        }
    }

    private fun downloadDouyin(url: String, title: String) {
        if (busy) return
        busy = true
        downloadButton.isEnabled = false
        downloadButton.text = "下载中…"
        infoPanel.visibility = View.VISIBLE
        progressInfoText.text = "正在下载抖音视频…"
        progressInfoText.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        progressBar.visibility = View.VISIBLE
        statusText.text = "正在下载抖音无水印原画…"
        worker.execute {
            var connection: HttpURLConnection? = null
            try {
                val outputDir = File(context.cacheDir, "download-pro/${System.currentTimeMillis()}").apply { mkdirs() }
                val file = File(outputDir, "douyin_${System.currentTimeMillis()}.mp4")
                connection = URL(url).openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = true
                connection.connectTimeout = 20_000
                connection.readTimeout = 30_000
                connection.setRequestProperty("User-Agent", DOUYIN_UA)
                connection.setRequestProperty("Referer", "https://www.douyin.com/")
                val code = connection.responseCode
                if (code !in 200..299) error("无水印视频源返回 HTTP $code")
                if (connection.contentType?.contains("text/html", ignoreCase = true) == true) {
                    error("抖音返回了网页而不是视频文件")
                }
                val total = connection.contentLengthLong
                connection.inputStream.use { input ->
                    file.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            copied += count
                            if (total > 0L) {
                                val percent = (copied * 100L / total).toInt().coerceIn(0, 100)
                                post {
                                    progressBar.progress = percent
                                    progressInfoText.text = "正在下载抖音原画：$percent%"
                                }
                            }
                        }
                    }
                }
                if (file.length() < 8_192L) error("无水印视频源返回的数据不完整")
                val savedPath = saveVideoToDestination(file)
                val savedSize = file.length()
                file.delete()
                outputDir.deleteRecursively()
                post {
                    val resultText = "已保存：$savedPath\n文件大小：${formatFileSize(savedSize)}"
                    progressBar.visibility = View.GONE
                    progressInfoText.text = resultText
                    progressInfoText.visibility = View.VISIBLE
                    downloadButton.text = "下载"
                    downloadButton.isEnabled = true
                    busy = false
                    DownloadProSession.lastResult = resultText
                    DownloadProSession.statusText = "抖音视频下载完成"
                    Toast.makeText(context, resultText, Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                post {
                    progressInfoText.text = "下载失败：${error.message?.lineSequence()?.lastOrNull()?.take(100) ?: "请稍后重试"}"
                    progressInfoText.visibility = View.VISIBLE
                    downloadButton.text = "下载"
                    downloadButton.isEnabled = true
                    progressBar.visibility = View.GONE
                    busy = false
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun downloadXVideo(url: String, title: String) {
        if (busy) return
        busy = true
        downloadButton.isEnabled = false
        downloadButton.text = "下载中…"
        infoPanel.visibility = View.VISIBLE
        progressInfoText.text = "正在下载 X 视频…"
        progressInfoText.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        progressBar.visibility = View.VISIBLE
        statusText.text = "正在下载 X 视频原始 MP4…"
        worker.execute {
            var connection: HttpURLConnection? = null
            var file: File? = null
            try {
                val outputDir = File(context.cacheDir, "download-pro/${System.currentTimeMillis()}").apply { mkdirs() }
                val safeTitle = title.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64).ifBlank { "x_video" }
                file = File(outputDir, "${safeTitle}.mp4")
                connection = URL(url).openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = true
                connection.connectTimeout = 20_000
                connection.readTimeout = 30_000
                connection.setRequestProperty("User-Agent", DESKTOP_VIDEO_UA)
                connection.setRequestProperty("Referer", "https://x.com/")
                val code = connection.responseCode
                if (code !in 200..299) error("X 视频源返回 HTTP $code")
                if (connection.contentType?.contains("text/html", true) == true) error("X 返回了网页而不是视频文件")
                val total = connection.contentLengthLong
                connection.inputStream.use { input ->
                    file!!.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            copied += count
                            if (total > 0L) post {
                                val percent = (copied * 100L / total).toInt().coerceIn(0, 100)
                                progressBar.progress = percent
                                progressInfoText.text = "正在下载 X 视频：$percent%"
                            }
                        }
                    }
                }
                if (file!!.length() < 8_192L) error("X 视频源返回的数据不完整")
                val savedPath = saveVideoToDestination(file!!)
                val savedSize = file!!.length()
                file!!.delete()
                outputDir.deleteRecursively()
                post {
                    val resultText = "已保存：$savedPath\n文件大小：${formatFileSize(savedSize)}"
                    progressBar.visibility = View.GONE
                    progressInfoText.text = resultText
                    progressInfoText.visibility = View.VISIBLE
                    downloadButton.text = "下载"
                    downloadButton.isEnabled = true
                    busy = false
                    DownloadProSession.lastResult = resultText
                    DownloadProSession.statusText = "X 视频下载完成"
                    Toast.makeText(context, resultText, Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                file?.delete()
                post {
                    progressInfoText.text = "下载失败：${error.message?.lineSequence()?.lastOrNull()?.take(100) ?: "请稍后重试"}"
                    progressInfoText.visibility = View.VISIBLE
                    downloadButton.text = "下载"
                    downloadButton.isEnabled = true
                    progressBar.visibility = View.GONE
                    busy = false
                }
            } finally {
                connection?.disconnect()
            }
        }
    }

    private fun resolveXVideo(inputUrl: String): XVideoInfo {
        val id = Regex("/status/(\\d+)", RegexOption.IGNORE_CASE).find(Uri.parse(inputUrl).path.orEmpty())
            ?.groupValues?.get(1) ?: error("无法从 X 链接识别推文编号")
        val failures = mutableListOf<String>()
        runCatching { fetchFxTwitterVideo(id) }.onSuccess { return it }
            .onFailure { failures += "FxTwitter：${it.message}" }
        runCatching { fetchVxTwitterVideo(id) }.onSuccess { return it }
            .onFailure { failures += "VxTwitter：${it.message}" }
        error(failures.joinToString("；").ifBlank { "没有找到公开的 MP4 视频流" })
    }

    private fun fetchFxTwitterVideo(id: String): XVideoInfo {
        val json = fetchJson("https://api.fxtwitter.com/2/status/$id", "https://x.com/")
        if (json.optInt("code", 200) !in 200..299) error("API 返回代码 ${json.optInt("code")}")
        val status = json.optJSONObject("status") ?: error("推文内容不可用")
        val media = status.optJSONObject("media") ?: error("该推文没有媒体")
        val videos = media.optJSONArray("videos")?.takeIf { it.length() > 0 }
            ?: media.optJSONArray("all")?.takeIf { it.length() > 0 }
            ?: error("该推文没有视频")
        val candidates = (0 until videos.length()).mapNotNull { index ->
            val item = videos.optJSONObject(index) ?: return@mapNotNull null
            if (item.optString("type") !in setOf("video", "gif")) return@mapNotNull null
            val formats = item.optJSONArray("formats")
            val mp4 = if (formats != null) (0 until formats.length()).mapNotNull { fi ->
                formats.optJSONObject(fi)?.takeIf { it.optString("container").equals("mp4", true) }
                    ?.let { it.optString("url") to it.optInt("bitrate") }
                    ?.takeIf { it.first.startsWith("https://") || it.first.startsWith("http://") }
            }.maxByOrNull { it.second }?.first else null
            val direct = mp4 ?: item.optString("url").takeIf {
                (it.startsWith("https://") || it.startsWith("http://")) && !it.contains(".m3u8", true)
            }
            direct?.let {
                XVideoInfo(it, status.optString("text").take(64).ifBlank { "x_$id" },
                    status.optJSONObject("author")?.optString("name").orEmpty(), item.optInt("width"),
                    item.optInt("height"), item.optInt("duration"), "FxTwitter 公开媒体接口")
            }
        }
        return candidates.firstOrNull() ?: error("FxTwitter 未返回可直接播放的 MP4")
    }

    private fun fetchVxTwitterVideo(id: String): XVideoInfo {
        val json = runCatching {
            fetchJson("https://api.vxtwitter.com/i/status/$id", "https://x.com/")
        }.getOrElse {
            fetchJson("https://api.vxtwitter.com/Twitter/status/$id", "https://x.com/")
        }
        val extended = json.optJSONArray("media_extended")
        if (extended != null) for (index in 0 until extended.length()) {
            val item = extended.optJSONObject(index) ?: continue
            val type = item.optString("type")
            val direct = item.optString("url")
            if ((type == "video" || type == "gif") &&
                (direct.startsWith("https://") || direct.startsWith("http://")) &&
                !direct.contains(".m3u8", true)
            ) {
                val size = item.optJSONObject("size")
                return XVideoInfo(direct, json.optString("text").take(64).ifBlank { "x_$id" },
                    json.optString("user_name"), size?.optInt("width") ?: item.optInt("width"),
                    size?.optInt("height") ?: item.optInt("height"),
                    item.optInt("duration_millis") / 1000, "VxTwitter 公开媒体接口")
            }
        }
        val mediaUrls = json.optJSONArray("mediaURLs")
        if (mediaUrls != null) {
            val direct = (0 until mediaUrls.length()).map { mediaUrls.optString(it) }
                .firstOrNull { it.contains("video.twimg.com", true) && it.contains(".mp4", true) }
            if (!direct.isNullOrBlank()) return XVideoInfo(direct, json.optString("text").take(64).ifBlank { "x_$id" },
                json.optString("user_name"), 0, 0, 0, "VxTwitter 公开媒体接口")
        }
        error("VxTwitter 未返回可直接播放的 MP4")
    }

    private fun fetchJson(url: String, referer: String): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("User-Agent", "QingjianAndroid/1.0 (Android)")
        connection.setRequestProperty("Referer", referer)
        connection.setRequestProperty("Accept", "application/json")
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("HTTP $code")
            return JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

    private data class XVideoInfo(
        val url: String, val title: String, val author: String,
        val width: Int, val height: Int, val duration: Int, val source: String,
    )

    private fun ensureRuntime() {
        DownloadProRuntime.ensureYoutubeDl(context.applicationContext)
    }

    private fun ensureFfmpeg() {
        DownloadProRuntime.ensureFfmpeg(context.applicationContext)
    }

    private fun saveCachedAudio(file: File) {
        if (busy) return
        busy = true
        downloadButton.isEnabled = false
        downloadButton.text = "保存缓存…"
        progressBar.isIndeterminate = true
        progressBar.visibility = View.VISIBLE
        progressInfoText.text = "正在把已缓存音频保存到下载目录…"
        progressInfoText.visibility = View.VISIBLE
        worker.execute {
            try {
                val savedPath = saveAudioPreviewToDestination(file)
                val savedSize = file.length()
                post {
                    val resultText = "已保存缓存音频：$savedPath\n文件大小：${formatFileSize(savedSize)}"
                    progressBar.visibility = View.GONE
                    progressInfoText.text = resultText
                    progressInfoText.visibility = View.VISIBLE
                    downloadButton.text = "下载"
                    downloadButton.isEnabled = true
                    busy = false
                    DownloadProSession.lastResult = resultText
                    DownloadProSession.statusText = "缓存音频已保存"
                    Toast.makeText(context, resultText, Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                post {
                    progressBar.visibility = View.GONE
                    progressInfoText.text = "保存缓存音频失败：${error.message ?: error.javaClass.simpleName}"
                    progressInfoText.visibility = View.VISIBLE
                    downloadButton.text = "下载"
                    downloadButton.isEnabled = true
                    busy = false
                }
            }
        }
    }

    private fun saveAudioToMusic(file: File): Uri {
        val mime = "audio/mpeg"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, uniqueMediaStoreName(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "${Environment.DIRECTORY_MUSIC}/青简下载", file.nameWithoutExtension + ".mp3"))
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/青简下载")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建音乐文件")
            try {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    file.inputStream().use { input -> input.copyTo(output) }
                } ?: error("无法写入音乐文件")
                context.contentResolver.update(uri, ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }, null, null)
                return uri
            } catch (error: Exception) {
                context.contentResolver.delete(uri, null, null)
                throw error
            }
        }
        val directory = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
            "青简下载",
        ).apply { mkdirs() }
        val target = uniqueFileInDirectory(directory, file.nameWithoutExtension + ".mp3")
        file.copyTo(target, overwrite = false)
        android.media.MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        return Uri.fromFile(target)
    }

    private fun saveAudioPreviewToDestination(file: File): String {
        val extension = file.extension.lowercase().ifBlank { "m4a" }
        val mime = when (extension) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "alac" -> "audio/alac"
            "aiff" -> "audio/aiff"
            "wma" -> "audio/x-ms-wma"
            "webm" -> "audio/webm"
            else -> "audio/*"
        }
        saveToCustomFolder(file, mime)?.let { return it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, uniqueMediaStoreName(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "${Environment.DIRECTORY_MUSIC}/青简下载", file.name))
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/青简下载")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建音乐文件")
            try {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    file.inputStream().use { input -> input.copyTo(output) }
                } ?: error("无法写入音乐文件")
                context.contentResolver.update(uri, ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }, null, null)
            } catch (error: Exception) {
                context.contentResolver.delete(uri, null, null)
                throw error
            }
        } else {
            val directory = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC),
                "青简下载",
            ).apply { mkdirs() }
            val target = uniqueFileInDirectory(directory, file.name)
            file.copyTo(target, overwrite = false)
            android.media.MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        }
        return "内部存储/Music/青简下载/${file.name}"
    }

    private fun saveToCustomFolder(file: File, mime: String): String? {
        val rawUri = context.getSharedPreferences(DownloadProStorage.PREFERENCES, Context.MODE_PRIVATE)
            .getString(DownloadProStorage.TREE_URI, null) ?: return null
        val tree = DocumentFile.fromTreeUri(context, Uri.parse(rawUri))
            ?: error("自定义下载目录授权已失效，请重新选择")
        if (!tree.canWrite()) error("自定义下载目录不可写，请重新选择目录")
        val safeName = uniqueDocumentName(tree, file.name)
        val target = tree.createFile(mime, safeName) ?: error("无法在自定义目录创建文件")
        try {
            context.contentResolver.openOutputStream(target.uri, "wt")?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: error("无法写入自定义下载目录")
        } catch (error: Exception) {
            target.delete()
            throw error
        }
        return (tree.name ?: "自定义目录") + "/" + (target.name ?: safeName)
    }

    /** 在目标目录中自动选择未占用的文件名，不覆盖已有媒体。 */
    private fun uniqueDocumentName(tree: DocumentFile, desiredName: String): String {
        if (tree.findFile(desiredName) == null) return desiredName
        val dot = desiredName.lastIndexOf('.')
        val base = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val extension = if (dot > 0) desiredName.substring(dot) else ""
        var index = 1
        while (index < 100_000) {
            val candidate = "$base ($index)$extension"
            if (tree.findFile(candidate) == null) return candidate
            index++
        }
        error("无法生成不重复的文件名")
    }

    private fun uniqueMediaStoreName(collection: Uri, relativePath: String, desiredName: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return desiredName
        fun exists(name: String): Boolean {
            val projection = arrayOf(MediaStore.MediaColumns._ID)
            val selection = "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?"
            return context.contentResolver.query(collection, projection, selection, arrayOf(relativePath, name), null)?.use { it.moveToFirst() } ?: false
        }
        if (!exists(desiredName)) return desiredName
        val dot = desiredName.lastIndexOf('.')
        val base = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val extension = if (dot > 0) desiredName.substring(dot) else ""
        var index = 1
        while (index < 100_000) {
            val candidate = "$base ($index)$extension"
            if (!exists(candidate)) return candidate
            index++
        }
        error("无法生成不重复的文件名")
    }

    private fun uniqueFileInDirectory(directory: File, desiredName: String): File {
        val original = File(directory, desiredName)
        if (!original.exists()) return original
        val dot = desiredName.lastIndexOf('.')
        val base = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val extension = if (dot > 0) desiredName.substring(dot) else ""
        var index = 1
        while (index < 100_000) {
            val candidate = File(directory, "$base ($index)$extension")
            if (!candidate.exists()) return candidate
            index++
        }
        error("无法生成不重复的文件名")
    }

    private fun saveVideoToDestination(file: File): String {
        val extension = file.extension.lowercase().ifBlank { "mp4" }
        val mime = when (extension) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            else -> "video/*"
        }
        saveToCustomFolder(file, mime)?.let { return it }
        saveToAlbum(file)
        return "内部存储/DCIM/青简下载/" + file.name
    }

    private fun saveAudioToDestination(file: File): String {
        val mime = if (file.extension.equals("m4a", true) || file.extension.equals("mp4", true)) "audio/mp4" else "audio/mpeg"
        saveToCustomFolder(file, mime)?.let { return it }
        saveAudioToMusic(file)
        return "内部存储/Music/青简下载/" + file.name
    }

    private fun saveToAlbum(file: File): Uri {
        val extension = file.extension.lowercase().ifBlank { "mp4" }
        val mime = when (extension) {
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            else -> "video/*"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, uniqueMediaStoreName(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "${Environment.DIRECTORY_DCIM}/青简下载", file.name))
                put(MediaStore.Video.Media.MIME_TYPE, mime)
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/青简下载")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("无法创建相册媒体文件")
            try {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    file.inputStream().use { input -> input.copyTo(output) }
                } ?: error("无法写入相册")
                context.contentResolver.update(uri, ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }, null, null)
                return uri
            } catch (error: Exception) {
                context.contentResolver.delete(uri, null, null)
                throw error
            }
        }
        val directory = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM),
            "青简下载",
        ).apply { mkdirs() }
        val target = uniqueFileInDirectory(directory, file.name)
        file.copyTo(target, overwrite = false)
        android.media.MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        return Uri.fromFile(target)
    }

    private fun formatYtDlpTime(milliseconds: Long): String {
        val totalSeconds = milliseconds.coerceAtLeast(0L) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        val millis = milliseconds.coerceAtLeast(0L) % 1000L
        return "%02d:%02d:%02d.%03d".format(java.util.Locale.ROOT, hours, minutes, seconds, millis)
    }

    private fun loadLocalVideo(uri: Uri) {
        // 每次重新选择都彻底释放上一条视频的播放器/Surface 状态，避免 VideoView 只响应首次 setVideoURI。
        removeCallbacks(playbackUpdate)
        pendingPlaybackStart = false
        previewPrepared = false
        videoWidth = 0
        videoHeight = 0
        runCatching { videoView.stopPlayback() }
        runCatching { videoView.suspendPlayback() }
        releaseAudioPlayer()
        localVideoUri = uri
        watermarkSelections.clear()
        if (::watermarkSelectionOverlay.isInitialized) watermarkSelectionOverlay.invalidate()
        if (::watermarkClearButton.isInitialized) watermarkClearButton.text = "清空选区"
        DownloadProSession.localVideoUri = uri.toString()
        parsedReady = false
        audioOnly = false
        updateWatermarkAvailability()
        DownloadProSession.parsedInfo = null
        DownloadProSession.parsedReady = false
        DownloadProSession.audioOnly = false
        DownloadProSession.xDownloadUrl = null
        DownloadProSession.douyinDownloadUrl = null
        xDownloadUrl = null
        douyinDownloadUrl = null
        infoPanel.visibility = View.VISIBLE
        infoText.text = "本地视频：${uri.lastPathSegment ?: "已选择文件"}"
        infoText.visibility = View.VISIBLE
        progressInfoText.visibility = View.GONE
        progressBar.visibility = View.GONE
        previewContainer.visibility = View.VISIBLE
        videoArea.visibility = View.VISIBLE
        videoArea.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        videoView.visibility = View.VISIBLE
        audioArtwork.visibility = View.GONE
        playOverlay.visibility = View.VISIBLE
        playOverlay.isEnabled = true
        playOverlay.alpha = 1f
        playOverlay.text = "▶"
        pendingPlaybackStart = false
        previewPrepared = false
        seekBar.progress = 0
        seekBar.isEnabled = false
        currentTimeText.text = "00:00"
        totalTimeText.text = "00:00"
        controlsRow.visibility = View.VISIBLE
        updateWatermarkAvailability()
        downloadButton.visibility = View.GONE
        audioButton.visibility = View.VISIBLE
        trimVideoButton.visibility = View.VISIBLE
        trimVideoButton.text = "截取视频"
        audioButton.text = "提取音频"
        audioButton.isEnabled = true
        rangeControlRow.visibility = View.GONE
        rangeSelector.setDuration(1L)
        statusText.text = "已打开本地视频，可播放预览并选择音频提取区间"
        // 文件选择 Activity 返回时可能伴随 Surface 重建；等当前 View 队列稳定后再绑定新 URI。
        post {
            if (localVideoUri == uri && isAttachedToWindow) {
                runCatching {
                    videoView.resume()
                    videoView.requestLayout()
                    previewContainer.requestLayout()
                    videoView.setVideoURI(uri)
                    // 文件选择器返回时 Surface 首次创建偶有延迟；准备未完成则在首轮布局后重绑定一次。
                    postDelayed({
                        if (localVideoUri == uri && !previewPrepared && videoView.isAttachedToWindow) {
                            videoView.resume()
                            videoView.requestLayout()
                            videoView.setVideoURI(uri)
                        }
                    }, 250L)
                }.onFailure {
                    statusText.text = "无法打开本地视频：${it.message ?: it.javaClass.simpleName}"
                    controlsRow.visibility = View.GONE
                }
                urlInput.clearFocus()
                clearFocus()
                requestFocus()
            }
        }
    }

    /** 从本地视频中按所选时间区间直接封装音轨，保留原始音频编码，不重新压缩。 */
    private fun extractLocalAudio(uri: Uri) {
        val startMs = rangeSelector.startMs
        val endMs = rangeSelector.endMs
        if (endMs <= startMs) {
            Toast.makeText(context, "请先选择有效的音频时间段", Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        audioButton.isEnabled = false
        audioButton.text = "提取中…"
        downloadButton.isEnabled = false
        progressInfoText.text = "正在提取本地音频：${formatVideoTime(startMs.toInt())} – ${formatVideoTime(endMs.toInt())}"
        progressInfoText.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        progressBar.visibility = View.VISIBLE
        infoPanel.visibility = View.VISIBLE
        worker.execute {
            var extractor: android.media.MediaExtractor? = null
            var muxer: android.media.MediaMuxer? = null
            val outputDir = File(context.cacheDir, "download-pro/local-audio-${System.currentTimeMillis()}").apply { mkdirs() }
            val output = File(outputDir, "audio.m4a")
            try {
                val activeExtractor = android.media.MediaExtractor().apply { setDataSource(context, uri, null) }
                extractor = activeExtractor
                val audioTrack = (0 until activeExtractor.trackCount).firstOrNull { index ->
                    activeExtractor.getTrackFormat(index).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                } ?: error("所选视频没有可提取的音轨")
                val format = activeExtractor.getTrackFormat(audioTrack)
                activeExtractor.selectTrack(audioTrack)
                val activeMuxer = android.media.MediaMuxer(output.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = activeMuxer
                val outputTrack = activeMuxer.addTrack(format)
                activeMuxer.start()
                val maxBuffer = if (format.containsKey(android.media.MediaFormat.KEY_MAX_INPUT_SIZE))
                    format.getInteger(android.media.MediaFormat.KEY_MAX_INPUT_SIZE).coerceIn(64 * 1024, 8 * 1024 * 1024)
                else 1024 * 1024
                val buffer = java.nio.ByteBuffer.allocateDirect(maxBuffer)
                val bufferInfo = android.media.MediaCodec.BufferInfo()
                val startUs = startMs * 1000L
                val endUs = endMs * 1000L
                activeExtractor.seekTo(startUs, android.media.MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                var wroteSamples = 0
                while (true) {
                    buffer.clear()
                    val size = activeExtractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val timeUs = activeExtractor.sampleTime
                    if (timeUs < 0L || timeUs >= endUs) break
                    if (timeUs >= startUs) {
                        bufferInfo.set(0, size, timeUs - startUs, activeExtractor.sampleFlags)
                        activeMuxer.writeSampleData(outputTrack, buffer, bufferInfo)
                        wroteSamples++
                    }
                    if (!activeExtractor.advance()) break
                }
                if (wroteSamples == 0) error("所选时间段内没有可提取的音频数据")
                activeMuxer.stop()
                activeMuxer.release()
                muxer = null
                activeExtractor.release()
                extractor = null
                val savedPath = saveAudioToDestination(output)
                val savedSize = output.length()
                output.delete()
                outputDir.deleteRecursively()
                post {
                    val resultText = "音频已保存：$savedPath\n时间段：${formatVideoTime(startMs.toInt())} – ${formatVideoTime(endMs.toInt())}\n文件大小：${formatFileSize(savedSize)}"
                    progressBar.visibility = View.GONE
                    progressInfoText.text = resultText
                    progressInfoText.visibility = View.VISIBLE
                    audioButton.text = "提取音频"
                    audioButton.isEnabled = true
                    downloadButton.isEnabled = true
                    busy = false
                    DownloadProSession.lastResult = resultText
                    DownloadProSession.statusText = "本地视频音频提取完成"
                    Toast.makeText(context, resultText, Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                runCatching { muxer?.stop() }
                post {
                    progressInfoText.text = "本地音频提取失败：${error.message?.lineSequence()?.lastOrNull()?.take(100) ?: error.javaClass.simpleName}"
                    progressInfoText.visibility = View.VISIBLE
                    progressBar.visibility = View.GONE
                    audioButton.text = "提取音频"
                    audioButton.isEnabled = true
                    downloadButton.isEnabled = true
                    busy = false
                }
            } finally {
                runCatching { muxer?.release() }
                runCatching { extractor?.release() }
                if (output.exists()) output.delete()
                outputDir.deleteRecursively()
            }
        }
    }


    /** 固定区域视频去水印：FFmpeg delogo 局部补画或模糊遮盖，输出到用户下载目录。 */
    private fun processWatermark() {
        if (busy) return
        val uri = localVideoUri
        if (uri == null) {
            Toast.makeText(context, "请先下载视频或点击“打开本地视频”载入文件", Toast.LENGTH_LONG).show()
            return
        }
        if (!watermarkEnabled) {
            Toast.makeText(context, "请先开启“视频去水印”", Toast.LENGTH_SHORT).show()
            return
        }
        val selectedRegions = watermarkSelections.map { RectF(it) }
        if (selectedRegions.isEmpty()) {
            Toast.makeText(context, "请先在视频画面上拖动框选至少一个水印区域", Toast.LENGTH_LONG).show()
            return
        }
        val viewWidth = videoView.width
        val viewHeight = videoView.height
        if (viewWidth <= 0 || viewHeight <= 0 || videoWidth < 2 || videoHeight < 2) {
            Toast.makeText(context, "视频画面尚未准备好，请稍后再试", Toast.LENGTH_SHORT).show()
            return
        }
        // 将所有选区映射到缩放、平移后的真实视频坐标。
        val scaleX = videoView.scaleX.coerceAtLeast(0.001f)
        val scaleY = videoView.scaleY.coerceAtLeast(0.001f)
        val contentLeft = videoView.left + videoView.pivotX * (1f - scaleX) + videoView.translationX
        val contentTop = videoView.top + videoView.pivotY * (1f - scaleY) + videoView.translationY
        val contentWidth = viewWidth * scaleX
        val contentHeight = viewHeight * scaleY
        data class WatermarkRect(val x: Int, val y: Int, val w: Int, val h: Int)
        val mappedRegions = selectedRegions.mapNotNull { selected ->
            val left = (selected.left - contentLeft).coerceAtLeast(0f)
            val top = (selected.top - contentTop).coerceAtLeast(0f)
            val right = (selected.right - contentLeft).coerceAtMost(contentWidth)
            val bottom = (selected.bottom - contentTop).coerceAtMost(contentHeight)
            if (right - left < dp(8) || bottom - top < dp(8)) return@mapNotNull null
            val x = (left / contentWidth * videoWidth).toInt().coerceIn(0, videoWidth - 2)
            val y = (top / contentHeight * videoHeight).toInt().coerceIn(0, videoHeight - 2)
            val w = ((right - left) / contentWidth * videoWidth).toInt().coerceAtMost(videoWidth - x)
            val h = ((bottom - top) / contentHeight * videoHeight).toInt().coerceAtMost(videoHeight - y)
            if (w < 2 || h < 2) null else WatermarkRect(x, y, w, h)
        }
        fun WatermarkRect.even(): WatermarkRect {
            var x = this.x and 1.inv()
            var y = this.y and 1.inv()
            var w = this.w and 1.inv()
            var h = this.h and 1.inv()
            if (w < 2) w = 2
            if (h < 2) h = 2
            if (x + w > videoWidth) w = (videoWidth - x).and(1.inv()).coerceAtLeast(2)
            if (y + h > videoHeight) h = (videoHeight - y).and(1.inv()).coerceAtLeast(2)
            return WatermarkRect(x, y, w, h)
        }
        val evenRegions = mappedRegions.map { it.even() }
        if (evenRegions.size != selectedRegions.size) {
            Toast.makeText(context, "有选区没有完整落在视频画面内，请调整后重新框选", Toast.LENGTH_LONG).show()
            return
        }
        val regions = evenRegions
        val methodText = watermarkMethodButton.text.toString()
        val blurMode = methodText.contains("模糊")
        val temporalMode = methodText.contains("时域")
        val trimMode = watermarkRangeButton.text.toString().contains("当前截取区段")
        val startMs = if (trimMode) rangeSelector.startMs.coerceAtLeast(0L) else 0L
        val endMs = if (trimMode) rangeSelector.endMs else videoView.duration.toLong()
        if (trimMode && endMs <= startMs) {
            Toast.makeText(context, "当前截取区段无效，请重新选择", Toast.LENGTH_SHORT).show()
            return
        }
        val expectedDurationMs = if (trimMode) endMs - startMs else videoView.duration.toLong()
        busy = true
        watermarkProcessButton.isEnabled = false
        watermarkProcessButton.text = "正在处理…"
        trimVideoButton.isEnabled = false
        audioButton.isEnabled = false
        downloadButton.isEnabled = false
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        progressBar.visibility = View.VISIBLE
        progressInfoText.text = "正在准备视频去水印…"
        progressInfoText.visibility = View.VISIBLE
        infoPanel.visibility = View.VISIBLE
        watermarkProgressLabel.text = "已框选 " + regions.size + " 个处理区域"
        worker.execute {
            val workDir = File(context.cacheDir, "download-pro/watermark-" + System.currentTimeMillis()).apply { mkdirs() }
            val input = File(workDir, "source-video")
            val output = File(workDir, "watermark-removed.mp4")
            var process: Process? = null
            try {
                context.contentResolver.openInputStream(uri)?.use { source ->
                    input.outputStream().use { target -> source.copyTo(target) }
                } ?: error("无法读取所选视频文件")
                if (input.length() <= 0L) error("所选视频文件为空")
                ensureFfmpeg()
                // youtubedl-android 的 libffmpeg.so 是 FFmpeg 命令程序；
                // libffmpeg.zip.so 则由 FFmpeg.getInstance().init() 解压为 usr/lib 运行库。
                val ffmpegRoot = File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg")
                val nativeDir = File(context.applicationInfo.nativeLibraryDir)
                val ffmpeg = File(nativeDir, "libffmpeg.so")
                if (!ffmpeg.isFile) error("FFmpeg 命令程序不存在：${ffmpeg.absolutePath}")
                if (!ffmpeg.canExecute()) ffmpeg.setExecutable(true, false)
                if (!ffmpeg.canExecute()) error("FFmpeg 命令程序没有执行权限")
                val ffmpegLibDir = File(ffmpegRoot, "usr/lib")
                if (!ffmpegLibDir.isDirectory) error("FFmpeg 运行库未初始化：${ffmpegLibDir.absolutePath}")
                val packagedCxx = listOf("libc++_shared.so", "libc++.so")
                    .map { File(nativeDir, it) }
                    .firstOrNull { it.isFile && it.length() > 0L }
                // ensureFfmpeg() 已尝试把它复制到 FFmpeg usr/lib；这里独立查找，避免局部变量跨函数作用域。
                val privateCxx = File(ffmpegLibDir, "libc++_shared.so")
                val preloadCxx = packagedCxx ?: privateCxx.takeIf { it.isFile && it.length() > 0L }
                // libc++_shared.so 位于 APK nativeLibraryDir，必须优先于 FFmpeg 私有库目录，
                // 避免 librubberband.so 先加载到不匹配的 C++ runtime。
                val libraryPath = listOf(nativeDir.absolutePath, ffmpegLibDir.absolutePath)
                    .joinToString(File.pathSeparator)
                fun runFfmpegProbe(vararg args: String): Pair<Int, String> {
                    val probe = ProcessBuilder(listOf(ffmpeg.absolutePath) + args)
                        .redirectErrorStream(true)
                        .apply {
                            environment()["LD_LIBRARY_PATH"] = libraryPath
                            preloadCxx?.let { environment()["LD_PRELOAD"] = it.absolutePath }
                            environment()["PATH"] = nativeDir.absolutePath + File.pathSeparator +
                                (environment()["PATH"] ?: "")
                        }
                        .start()
                    val output = probe.inputStream.bufferedReader().use { it.readText() }
                    return probe.waitFor() to output
                }
                // 先跑最轻量的 -version，优先暴露 ELF / libc++ 动态链接错误，再探测编码器。
                val (versionExit, versionOutput) = runFfmpegProbe("-hide_banner", "-version")
                if (versionExit != 0) {
                    val detail = versionOutput.takeLast(700)
                    val linkerIssue = listOf("CANNOT LINK EXECUTABLE", "ostringstream", "librubberband")
                        .any { versionOutput.contains(it, ignoreCase = true) }
                    error(
                        if (linkerIssue) "FFmpeg 运行库与 C++ runtime 不兼容，检测到 libc++/librubberband 链接异常。请更新或重新安装 App 以重新初始化 FFmpeg package。\n$detail"
                        else "FFmpeg 版本检测失败（退出码 $versionExit）：\n$detail"
                    )
                }
                // 版本探测通过后再检查编码器，避免链接失败信息被 encoders 输出掩盖。
                val (probeExit, encoderOutput) = runFfmpegProbe("-hide_banner", "-encoders")
                if (probeExit != 0) error("FFmpeg 编码器检测失败（退出码 $probeExit）：${encoderOutput.takeLast(500)}")
                val hasLibx264 = Regex("""\blibx264\b""").containsMatchIn(encoderOutput)
                val command = mutableListOf(ffmpeg.absolutePath, "-hide_banner", "-loglevel", "warning", "-y")
                if (trimMode) command.addAll(listOf("-ss", String.format(java.util.Locale.US, "%.3f", startMs / 1000.0)))
                command.addAll(listOf("-i", input.absolutePath))
                if (trimMode) command.addAll(listOf("-t", String.format(java.util.Locale.US, "%.3f", (endMs - startMs) / 1000.0)))
                val (filterProbeExit, filterOutput) = runFfmpegProbe("-hide_banner", "-filters")
                val hasTmix = filterProbeExit == 0 && Regex("""\btmix\b""").containsMatchIn(filterOutput)
                val useTemporal = temporalMode && hasTmix
                if (temporalMode && !hasTmix) {
                    post {
                        watermarkProgressLabel.text = "当前 FFmpeg 无 tmix，已降级为智能修复（delogo）"
                    }
                }
                when {
                    blurMode -> {
                        // 柔化遮盖：只模糊 ROI，区外保持原画。
                        val graph = buildString {
                            regions.forEachIndexed { index, region ->
                                val baseLabel = if (index == 0) "0:v" else "stage" + (index - 1)
                                val outputLabel = if (index == regions.lastIndex) "outv" else "stage" + index
                                append("[" + baseLabel + "]split[base" + index + "][patch" + index + "];")
                                append("[patch" + index + "]crop=" + region.w + ":" + region.h + ":" + region.x + ":" + region.y)
                                append(",boxblur=12:1[blur" + index + "];")
                                append("[base" + index + "][blur" + index + "]overlay=" + region.x + ":" + region.y + "[" + outputLabel + "]")
                                if (index != regions.lastIndex) append(";")
                            }
                        }
                        command.addAll(listOf("-filter_complex", graph, "-map", "[outv]", "-map", "0:a?"))
                    }
                    useTemporal -> {
                        // 固定水印时对 ROI 做 7 帧时间混合，再贴回原画；区外不参与修复。
                        val tmixFrames = 7
                        val weights = List(tmixFrames) { "1" }.joinToString(" ")
                        val graph = buildString {
                            regions.forEachIndexed { index, region ->
                                val baseLabel = if (index == 0) "0:v" else "stage" + (index - 1)
                                val outputLabel = if (index == regions.lastIndex) "outv" else "stage" + index
                                append("[" + baseLabel + "]split[base" + index + "][patch" + index + "];")
                                append("[patch" + index + "]crop=" + region.w + ":" + region.h + ":" + region.x + ":" + region.y)
                                append(",tmix=frames=" + tmixFrames + ":weights='" + weights + "'[fix" + index + "];")
                                append("[base" + index + "][fix" + index + "]overlay=" + region.x + ":" + region.y + "[" + outputLabel + "]")
                                if (index != regions.lastIndex) append(";")
                            }
                        }
                        command.addAll(listOf("-filter_complex", graph, "-map", "[outv]", "-map", "0:a?"))
                    }
                    else -> {
                        // 单帧 delogo 局部补画；也是 tmix 不可用时的安全降级。
                        val filters = regions.joinToString(",") { region ->
                            "delogo=x=" + region.x + ":y=" + region.y + ":w=" + region.w + ":h=" + region.h + ":show=0"
                        }
                        command.addAll(listOf("-vf", filters, "-map", "0:v:0", "-map", "0:a?"))
                    }
                }
                if (hasLibx264) {
                    // 去水印重编码时降低 CRF，medium 换取更好的压缩效率和画质。
                    command.addAll(listOf("-c:v", "libx264", "-preset", "medium", "-crf", "17"))
                } else {
                    // 精简 FFmpeg 包未编入 x264 时退回内置 MPEG-4 编码器。
                    command.addAll(listOf("-c:v", "mpeg4", "-q:v", "2"))
                }
                command.addAll(listOf(
                    "-threads", "0", "-pix_fmt", "yuv420p", "-c:a", "copy",
                    "-movflags", "+faststart", "-progress", "pipe:1", "-nostats", output.absolutePath,
                ))
                val runningProcess = ProcessBuilder(command).redirectErrorStream(true).apply {
                    environment()["LD_LIBRARY_PATH"] = libraryPath
                    packagedCxx?.let { environment()["LD_PRELOAD"] = it.absolutePath }
                    environment()["PATH"] = nativeDir.absolutePath + File.pathSeparator +
                        (environment()["PATH"] ?: "")
                    environment()["TMPDIR"] = context.cacheDir.absolutePath
                }.start()
                process = runningProcess
                var lastError = ""
                runningProcess.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (line.startsWith("out_time_ms=")) {
                            val processedUs = line.substringAfter('=').toLongOrNull() ?: 0L
                            if (expectedDurationMs > 0L) {
                                val percent = (processedUs * 100.0 / (expectedDurationMs * 1000.0)).toInt().coerceIn(0, 99)
                                post {
                                    progressBar.isIndeterminate = false
                                    progressBar.progress = percent
                                    progressInfoText.text = "正在" + (if (blurMode) "模糊处理" else if (temporalMode && hasTmix) "时域修复" else "局部修复") + "视频画面… " + percent + "%"
                                    watermarkProgressLabel.text = "视频处理进度：" + percent + "%"
                                }
                            } else {
                                post {
                                    progressBar.isIndeterminate = true
                                    progressInfoText.text = "正在处理视频画面…"
                                }
                            }
                        } else if (line.isNotBlank() && !line.contains("=")) {
                            lastError = line.take(500)
                        }
                    }
                }
                val exitCode = runningProcess.waitFor()
                if (exitCode != 0 || !output.isFile || output.length() <= 0L) {
                    error(
                        (if (hasLibx264) "FFmpeg/libx264 处理失败" else "FFmpeg/MPEG-4 处理失败") +
                            "（退出码 " + exitCode + "）：" + lastError.ifBlank { "未返回详细错误信息" } +
                            "；编码器=" + (if (hasLibx264) "libx264" else "mpeg4"),
                    )
                }
                post {
                    progressBar.progress = 100
                    progressInfoText.text = "处理完成，正在保存到下载目录…"
                    watermarkProgressLabel.text = "画面处理完成，正在保存文件"
                }
                val savedPath = saveVideoToDestination(output)
                val result = "视频去水印完成：" + savedPath + "\n文件大小：" + formatFileSize(output.length())
                post {
                    progressBar.visibility = View.GONE
                    progressInfoText.text = result
                    watermarkProgressLabel.text = "处理完成：已保存到 " + savedPath
                    DownloadProSession.lastResult = result
                    DownloadProSession.statusText = "视频去水印完成"
                    Toast.makeText(context, result, Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                runCatching { process?.destroy() }
                post {
                    progressBar.visibility = View.GONE
                    val message = error.message ?: error.javaClass.simpleName
                    progressInfoText.text = "视频去水印失败：" + message
                    watermarkProgressLabel.text = "处理失败：" + message
                }
            } finally {
                input.delete()
                output.delete()
                workDir.deleteRecursively()
                post {
                    watermarkProcessButton.isEnabled = true
                    watermarkProcessButton.text = "开始去水印并保存"
                    trimVideoButton.isEnabled = true
                    audioButton.isEnabled = true
                    downloadButton.isEnabled = true
                    busy = false
                }
            }
        }
    }

    /** Reuses the timeline range selector to trim a local video without re-encoding its tracks. */
    private fun trimVideoClip() {
        if (busy) return
        val uri = localVideoUri
        if (uri == null) {
            Toast.makeText(context, "请先打开本地视频，再选择截取区段", Toast.LENGTH_SHORT).show()
            return
        }
        val startMs = rangeSelector.startMs
        val endMs = rangeSelector.endMs
        if (endMs <= startMs) {
            Toast.makeText(context, "请先在区段选择条上选定有效视频片段", Toast.LENGTH_SHORT).show()
            return
        }
        busy = true
        trimVideoButton.isEnabled = false
        trimVideoButton.text = "截取中…"
        audioButton.isEnabled = false
        downloadButton.isEnabled = false
        progressInfoText.text = "正在截取视频：${formatVideoTime(startMs.toInt())} – ${formatVideoTime(endMs.toInt())}"
        progressInfoText.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        progressBar.visibility = View.VISIBLE
        infoPanel.visibility = View.VISIBLE
        worker.execute {
            var extractor: android.media.MediaExtractor? = null
            var muxer: android.media.MediaMuxer? = null
            val outputDir = File(context.cacheDir, "download-pro/video-clip-${System.currentTimeMillis()}").apply { mkdirs() }
            val output = File(outputDir, "clip.mp4")
            try {
                val activeExtractor = android.media.MediaExtractor().apply { setDataSource(context, uri, null) }
                extractor = activeExtractor
                val selectedTracks = (0 until activeExtractor.trackCount).filter { index ->
                    val mime = activeExtractor.getTrackFormat(index).getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                    mime.startsWith("video/") || mime.startsWith("audio/")
                }
                if (selectedTracks.none { activeExtractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true }) {
                    error("所选文件没有可截取的视频轨")
                }
                val activeMuxer = android.media.MediaMuxer(output.absolutePath, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = activeMuxer
                val trackMap = selectedTracks.associateWith { index -> activeMuxer.addTrack(activeExtractor.getTrackFormat(index)) }
                selectedTracks.forEach { activeExtractor.selectTrack(it) }
                activeMuxer.start()
                val startUs = startMs * 1000L
                val endUs = endMs * 1000L
                activeExtractor.seekTo(startUs, android.media.MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val baseUs = activeExtractor.sampleTime.coerceAtLeast(0L)
                val maxBuffer = selectedTracks.maxOf { index ->
                    val format = activeExtractor.getTrackFormat(index)
                    if (format.containsKey(android.media.MediaFormat.KEY_MAX_INPUT_SIZE))
                        format.getInteger(android.media.MediaFormat.KEY_MAX_INPUT_SIZE).coerceIn(64 * 1024, 8 * 1024 * 1024)
                    else 1024 * 1024
                }
                val buffer = java.nio.ByteBuffer.allocateDirect(maxBuffer)
                val bufferInfo = android.media.MediaCodec.BufferInfo()
                var wroteSamples = 0
                while (true) {
                    buffer.clear()
                    val size = activeExtractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    val timeUs = activeExtractor.sampleTime
                    if (timeUs < 0L || timeUs >= endUs) break
                    val outputTrack = trackMap[activeExtractor.sampleTrackIndex]
                    if (outputTrack != null && timeUs >= baseUs) {
                        bufferInfo.set(0, size, (timeUs - baseUs).coerceAtLeast(0L), activeExtractor.sampleFlags)
                        activeMuxer.writeSampleData(outputTrack, buffer, bufferInfo)
                        wroteSamples++
                    }
                    if (!activeExtractor.advance()) break
                }
                if (wroteSamples == 0) error("所选时间段内没有可封装的视频数据")
                activeMuxer.stop()
                activeMuxer.release()
                muxer = null
                activeExtractor.release()
                extractor = null
                val savedPath = saveVideoToDestination(output)
                val savedSize = output.length()
                post {
                    val resultText = "视频片段已保存：$savedPath\n选定区间：${formatVideoTime(startMs.toInt())} – ${formatVideoTime(endMs.toInt())}\n文件大小：${formatFileSize(savedSize)}"
                    progressBar.visibility = View.GONE
                    progressInfoText.text = resultText
                    progressInfoText.visibility = View.VISIBLE
                    trimVideoButton.text = "截取视频"
                    trimVideoButton.isEnabled = true
                    audioButton.isEnabled = true
                    downloadButton.isEnabled = true
                    busy = false
                    DownloadProSession.lastResult = resultText
                    DownloadProSession.statusText = "视频片段截取完成"
                    Toast.makeText(context, resultText, Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                runCatching { muxer?.stop() }
                post {
                    progressInfoText.text = "视频截取失败：${error.message?.lineSequence()?.lastOrNull()?.take(100) ?: error.javaClass.simpleName}"
                    progressInfoText.visibility = View.VISIBLE
                    progressBar.visibility = View.GONE
                    trimVideoButton.text = "截取视频"
                    trimVideoButton.isEnabled = true
                    audioButton.isEnabled = true
                    downloadButton.isEnabled = true
                    busy = false
                }
            } finally {
                runCatching { muxer?.release() }
                runCatching { extractor?.release() }
                if (output.exists()) output.delete()
                outputDir.deleteRecursively()
            }
        }
    }

    private fun updateSearchButtonLabel() {
        searchButton.text = if (urlInput.text.isNullOrBlank()) "粘贴" else "搜索"
    }

    private fun refreshDownloadLocationLabel() {
        val rawUri = context.getSharedPreferences(DownloadProStorage.PREFERENCES, Context.MODE_PRIVATE)
            .getString(DownloadProStorage.TREE_URI, null)
        val folderName = rawUri?.let {
            runCatching { DocumentFile.fromTreeUri(context, Uri.parse(it))?.name }.getOrNull()
        }
        chooseLocationButton.text = "保存位置：" + if (!folderName.isNullOrBlank()) folderName
            else "DCIM/青简下载"
        chooseLocationButton.contentDescription = "${chooseLocationButton.text}，点击更改目录"
        chooseLocationButton.post {
            val row = chooseLocationButton.parent as? ViewGroup ?: return@post
            val available = (row.width - openLocalVideoButton.width - dp(8) - row.paddingLeft - row.paddingRight)
                .coerceAtLeast(dp(80))
            val textWidth = chooseLocationButton.paint.measureText(chooseLocationButton.text.toString()).toInt()
            val desired = textWidth + chooseLocationButton.paddingLeft + chooseLocationButton.paddingRight + dp(4)
            val targetWidth = desired.coerceAtMost(available)
            val params = chooseLocationButton.layoutParams as? LinearLayout.LayoutParams ?: return@post
            if (params.width != targetWidth) {
                params.width = targetWidth
                chooseLocationButton.layoutParams = params
            }
            chooseLocationButton.isSelected = true
        }
    }

    @Suppress("DEPRECATION")
    private fun registerLocationReceiver() {
        if (locationReceiverRegistered) return
        val filter = IntentFilter(DownloadProStorage.ACTION_LOCATION_CHANGED).apply {
            addAction(DownloadProStorage.ACTION_LOCAL_VIDEO_SELECTED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(locationChangedReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(locationChangedReceiver, filter)
        }
        locationReceiverRegistered = true
    }

    private fun restoreSession() {
        val handoff = context.getSharedPreferences("download_pro_share_handoff", Context.MODE_PRIVATE)
        val pendingShare = handoff.getString("pending_url", null)?.takeIf { it.isNotBlank() }
        if (pendingShare != null) {
            handoff.edit().remove("pending_url").apply()
            urlInput.setText(pendingShare)
            statusText.text = "收到音乐 App 分享链接，正在解析…"
            post { searchVideo() }
            return
        }
        val state = DownloadProSession
        urlInput.setText(state.url)
        val savedLocalVideo = state.localVideoUri ?: context.getSharedPreferences(
            DownloadProStorage.PREFERENCES, Context.MODE_PRIVATE,
        ).getString(DownloadProStorage.LOCAL_VIDEO_URI, null)
        savedLocalVideo?.let { saved ->
            runCatching { loadLocalVideo(Uri.parse(saved)) }
            return
        }
        parsedInfo = state.parsedInfo
        parsedReady = state.parsedReady
        audioOnly = state.audioOnly
        updateWatermarkAvailability()
        audioPreviewCacheFile = state.audioPreviewCachePath?.let(::File)?.takeIf { it.isFile && it.length() > 0L }
        if (audioPreviewCacheFile == null) state.audioPreviewCachePath = null
        douyinDownloadUrl = state.douyinDownloadUrl
        douyinPreviewUrl = state.douyinPreviewUrl
        douyinTitle = state.douyinTitle
        xDownloadUrl = state.xDownloadUrl
        xTitle = state.xTitle
        parsedFileSize = state.fileSize
        statusText.text = state.statusText
        if (!parsedReady) {
            if (state.lastResult.isNotBlank()) {
                progressInfoText.text = state.lastResult
                progressInfoText.visibility = View.VISIBLE
                infoPanel.visibility = View.VISIBLE
            }
            return
        }
        infoPanel.visibility = View.VISIBLE
        infoText.text = state.infoText
        infoText.visibility = View.VISIBLE
        previewContainer.visibility = View.VISIBLE
        downloadButton.visibility = View.VISIBLE
        if (audioOnly) {
            videoArea.visibility = View.VISIBLE
            videoArea.setBackgroundColor(0x33202020)
            videoView.visibility = View.GONE
            audioArtwork.visibility = View.VISIBLE
            controlsRow.visibility = View.VISIBLE
            playOverlay.visibility = View.VISIBLE
            playOverlay.isEnabled = false
            playOverlay.alpha = 0.45f
            playOverlay.text = "▶"
            seekBar.isEnabled = false
            currentTimeText.text = "00:00"
            totalTimeText.text = parsedInfo?.duration?.let { "%02d:%02d".format(it / 60, it % 60) } ?: "未知"
            downloadButton.text = "下载"
            audioButton.visibility = View.GONE
        } else {
            videoArea.visibility = View.VISIBLE
            audioArtwork.visibility = View.GONE
            downloadButton.text = "下载"
            audioButton.visibility = View.VISIBLE
        }
        if (state.lastResult.isNotBlank()) {
            progressInfoText.text = state.lastResult
            progressInfoText.visibility = View.VISIBLE
        }
        val audioPreview = if (audioOnly) parsedInfo?.let(::reflectedAudioPreviewSource) else null
        val previewUrl = when {
            !xDownloadUrl.isNullOrBlank() -> xDownloadUrl
            !douyinPreviewUrl.isNullOrBlank() -> douyinPreviewUrl
            audioOnly -> audioPreview?.url ?: parsedInfo?.url?.takeIf {
                isDirectAudioPreviewUrl(it, parsedInfo?.ext ?: parsedInfo?.format)
            }
            else -> parsedInfo?.url?.takeIf { it.isNotBlank() }
        }
        if (audioOnly) {
            playOverlay.visibility = View.VISIBLE
            playOverlay.isEnabled = !previewUrl.isNullOrBlank()
            playOverlay.alpha = if (playOverlay.isEnabled) 1f else 0.45f
        }
        val cachedAudio = if (audioOnly) audioPreviewCacheFile?.takeIf { it.isFile && it.length() > 0L } else null
        if (cachedAudio != null) {
            videoView.visibility = View.GONE
            prepareAudioPreview(cachedAudio)
        } else if (!previewUrl.isNullOrBlank()) {
            val headers = when {
                !xDownloadUrl.isNullOrBlank() -> mapOf("User-Agent" to DESKTOP_VIDEO_UA, "Referer" to "https://x.com/")
                !douyinPreviewUrl.isNullOrBlank() -> mapOf("User-Agent" to DOUYIN_UA, "Referer" to "https://www.douyin.com/")
                else -> (parsedInfo?.httpHeaders ?: emptyMap()) +
                    (if (audioOnly) audioPreview?.headers ?: emptyMap() else emptyMap())
            }
            if (audioOnly) {
                videoView.visibility = View.GONE
                prepareAudioPreview(previewUrl, headers)
            } else {
                videoView.visibility = View.VISIBLE
                videoWidth = 0
                videoHeight = 0
                previewPrepared = false
                pendingPlaybackStart = false
                videoView.setVideoURI(Uri.parse(previewUrl), headers)
            }
        } else if (audioOnly) {
            // 音频源没有可直接播放的 URL 时仍保留统一播放器区域和下载控件；
            // 不能像无预览视频那样隐藏整个 previewContainer。
            videoView.visibility = View.GONE
            audioArtwork.visibility = View.VISIBLE
            controlsRow.visibility = View.VISIBLE
            downloadButton.visibility = View.VISIBLE
            playOverlay.visibility = View.VISIBLE
            playOverlay.isEnabled = false
            playOverlay.alpha = 0.45f
            seekBar.isEnabled = false
            previewContainer.visibility = View.VISIBLE
        } else {
            previewContainer.visibility = View.GONE
        }
    }

    /** 兼容 yt-dlp 不同版本的 VideoInfo/Format 映射：读取 formats 中可直接试听的音轨 URL。 */
    private fun reflectedValue(target: Any?, name: String): Any? {
        if (target == null) return null
        val getter = "get" + name.replaceFirstChar { it.uppercase() }
        return runCatching {
            target.javaClass.methods.firstOrNull { it.name.equals(getter, ignoreCase = true) && it.parameterCount == 0 }
                ?.invoke(target)
        }.getOrNull() ?: runCatching {
            var type: Class<*>? = target.javaClass
            while (type != null) {
                val field = type.declaredFields.firstOrNull { it.name.equals(name, ignoreCase = true) }
                if (field != null) {
                    field.isAccessible = true
                    return@runCatching field.get(target)
                }
                type = type.superclass
            }
            null
        }.getOrNull()
    }

    private fun reflectedFormats(info: VideoInfo): List<Any> {
        val value = reflectedValue(info, "formats") ?: return emptyList()
        return when (value) {
            is Iterable<*> -> value.filterNotNull()
            is Array<*> -> value.filterNotNull()
            else -> emptyList()
        }
    }

    private fun reflectedHttpHeaders(target: Any?): Map<String, String> {
        val raw = reflectedValue(target, "httpHeaders") ?: reflectedValue(target, "http_headers")
        val values = raw as? Map<*, *> ?: return emptyMap()
        return values.entries.mapNotNull { (key, value) ->
            val name = key?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val header = value?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            name to header
        }.toMap()
    }

    private fun reflectedAudioPreviewSource(info: VideoInfo): AudioPreviewSource? = reflectedFormats(info)
        .mapNotNull { format ->
            val url = reflectedValue(format, "url")?.toString()?.takeIf { it.startsWith("http", true) }
                ?: return@mapNotNull null
            val audioCodec = reflectedValue(format, "acodec")?.toString().orEmpty()
            val videoCodec = reflectedValue(format, "vcodec")?.toString().orEmpty()
            val ext = reflectedValue(format, "ext")?.toString().orEmpty().lowercase()
            val hasAudio = (audioCodec.isNotBlank() && !audioCodec.equals("none", true)) || ext in AUDIO_EXTENSIONS
            val audioOnlyFormat = videoCodec.equals("none", true) || (videoCodec.isBlank() && ext in AUDIO_EXTENSIONS)
            if (!hasAudio || !audioOnlyFormat) return@mapNotNull null
            val bitrate = (reflectedValue(format, "abr") as? Number)?.toDouble()
                ?: (reflectedValue(format, "tbr") as? Number)?.toDouble() ?: 0.0
            val compatibility = when (ext) {
                "m4a", "mp3", "aac", "wav", "ogg", "oga" -> 2
                "opus", "flac", "alac", "aiff" -> 1
                else -> 0
            }
            AudioPreviewSource(
                url = url,
                headers = reflectedHttpHeaders(format),
                rank = compatibility * 1_000_000.0 + bitrate,
            )
        }
        .maxByOrNull { it.rank }

    private fun reflectedAudioPreviewUrl(info: VideoInfo): String? =
        reflectedAudioPreviewSource(info)?.url

    private fun isDirectAudioPreviewUrl(url: String, formatHint: String?): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        if (uri.scheme !in setOf("http", "https")) return false
        val extension = uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
        val hintedExtension = formatHint.orEmpty().substringAfterLast('.').lowercase()
        return extension in AUDIO_EXTENSIONS || hintedExtension in AUDIO_EXTENSIONS ||
            extension in setOf("m3u8", "mpd")
    }

    private fun isAudioOnlyInfo(info: VideoInfo, sourceUrl: String, sharedAsMusic: Boolean): Boolean {
        if (sharedAsMusic || reflectedVideoCodec(info).equals("none", ignoreCase = true)) return true
        val ext = runCatching { Uri.parse(sourceUrl).lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase() }.getOrDefault("")
        if (ext in AUDIO_EXTENSIONS) return true
        val formats = reflectedFormats(info)
        return formats.isNotEmpty() && formats.none { format ->
            val codec = reflectedValue(format, "vcodec")?.toString().orEmpty()
            val formatExt = reflectedValue(format, "ext")?.toString().orEmpty().lowercase()
            codec.isNotBlank() && !codec.equals("none", true) && formatExt !in AUDIO_EXTENSIONS
        }
    }

    private fun reflectedVideoCodec(info: VideoInfo): String {
        val names = listOf("vcodec", "videoCodec", "video_codec")
        for (name in names) {
            val getter = "get" + name.replaceFirstChar { it.uppercase() }
            val value = runCatching { info.javaClass.methods.firstOrNull { it.name.equals(getter, ignoreCase = true) }?.invoke(info) }.getOrNull()
                ?: runCatching { info.javaClass.fields.firstOrNull { it.name.equals(name, ignoreCase = true) }?.get(info) }.getOrNull()
            if (value != null) return value.toString()
        }
        return ""
    }

    private fun reflectedVideoSize(info: VideoInfo): Long {
        val names = listOf("filesize", "filesizeApproximate", "filesize_approx", "filesize_approximate", "fileSize")
        for (name in names) {
            val getter = "get" + name.replaceFirstChar { it.uppercase() }
            val value = runCatching { info.javaClass.methods.firstOrNull { it.name == getter }?.invoke(info) }.getOrNull()
                ?: runCatching { info.javaClass.fields.firstOrNull { it.name == name }?.get(info) }.getOrNull()
            val size = (value as? Number)?.toLong() ?: value?.toString()?.toLongOrNull() ?: 0L
            if (size > 0L) return size
        }
        return 0L
    }

    private fun probeRemoteFileSize(url: String, headers: Map<String, String>): Long {
        fun request(method: String, range: Boolean): Long {
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 10_000
                headers.forEach { (key, value) -> setRequestProperty(key, value) }
                if (range) setRequestProperty("Range", "bytes=0-0")
            }
            try {
                val code = connection.responseCode
                if (code !in 200..299 && code != 206) return 0L
                val rangeSize = connection.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: 0L
                return rangeSize.takeIf { it > 0L } ?: connection.contentLengthLong.coerceAtLeast(0L)
            } finally {
                connection.disconnect()
            }
        }
        val headSize = runCatching { request("HEAD", false) }.getOrDefault(0L)
        return if (headSize > 0L) headSize else runCatching { request("GET", true) }.getOrDefault(0L)
    }

    private fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "暂不可获取"
        val units = arrayOf("B", "KB", "MB", "GB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return if (unit == 0) bytes.toString() + " B" else "%.2f %s".format(value, units[unit])
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        registerLocationReceiver()
        // 文件选择器返回时面板可能经历 detach/attach；补读最新 URI，避免广播在未注册期间丢失。
        val saved = context.getSharedPreferences(DownloadProStorage.PREFERENCES, Context.MODE_PRIVATE)
            .getString(DownloadProStorage.LOCAL_VIDEO_URI, null)
        if (!saved.isNullOrBlank() && (localVideoUri?.toString() != saved || !previewPrepared)) {
            post { runCatching { loadLocalVideo(Uri.parse(saved)) } }
        }
    }

    override fun onDetachedFromWindow() {
        if (locationReceiverRegistered) {
            runCatching { context.unregisterReceiver(locationChangedReceiver) }
            locationReceiverRegistered = false
        }
        destroyDouyinWebView()
        runCatching { videoView.stopPlayback() }
        previewPrepared = false
        pendingPlaybackStart = false
        releaseAudioPlayer()
        removeCallbacks(playbackUpdate)
        super.onDetachedFromWindow()
    }

    private companion object {
        val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac", "alac", "aiff", "wma", "webm")
        const val PROCESS_ID = "qingjian-download-pro"
        const val DESKTOP_VIDEO_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val DOUYIN_UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1"

        // 桌面 UA 下 navigator.platform 也要一致，避免页面检测到 Android WebView 环境。
        const val DOUYIN_PLATFORM_JS = """(function(){try{Object.defineProperty(navigator,'platform',{get:function(){return 'Win32';},configurable:true});}catch(e){}})();"""

        // 只捕获页面自己请求的作品详情响应，不尝试构造签名接口请求。
        const val DOUYIN_DETAIL_HOOK_JS = """
            (function () {
              try {
                if (window.__qjDetailHookInstalled) return;
                window.__qjDetailHookInstalled = true;
                var open = XMLHttpRequest.prototype.open;
                var send = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function (method, url) {
                  this.__qjUrl = String(url || '');
                  return open.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function () {
                  var xhr = this;
                  try {
                    xhr.addEventListener('load', function () {
                      try {
                        if ((xhr.__qjUrl || '').indexOf('aweme/v1/web/aweme/detail') < 0 || xhr.status !== 200) return;
                        var text = '';
                        try { text = xhr.responseText || ''; } catch (e) {}
                        if (!text && xhr.response) text = typeof xhr.response === 'string' ? xhr.response : JSON.stringify(xhr.response);
                        if (text) window.__qjAwemeDetail = text;
                      } catch (e) {}
                    });
                  } catch (e) {}
                  return send.apply(this, arguments);
                };
                if (window.fetch) {
                  var fetch0 = window.fetch;
                  window.fetch = function () {
                    var request = arguments[0];
                    var requestUrl = typeof request === 'string' ? request : (request && request.url) || '';
                    return fetch0.apply(this, arguments).then(function (response) {
                      if (String(requestUrl).indexOf('aweme/v1/web/aweme/detail') >= 0) {
                        response.clone().text().then(function (text) {
                          if (text) window.__qjAwemeDetail = text;
                        }).catch(function () {});
                      }
                      return response;
                    });
                  };
                }
              } catch (e) {}
            })();
        """

        // 优先读页面自己的详情响应，其次读 SSR；返回值只包含预览/下载所需字段。
        const val DOUYIN_DETAIL_EXTRACT_JS = """
            (function () {
              try {
                function firstUrl(node) {
                  if (!node) return '';
                  var list = node.url_list || node.urlList || node;
                  if (Array.isArray(list) && list.length) {
                    var first = list[0];
                    return String((first && (first.src || first.url)) || first || '');
                  }
                  return '';
                }
                var detail = null;
                if (window.__qjAwemeDetail) {
                  try {
                    var root = JSON.parse(window.__qjAwemeDetail);
                    detail = root.aweme_detail || root.awemeDetail || (root.data && root.data.aweme_detail) || null;
                  } catch (e) {}
                }
                if (!detail) {
                  try {
                    var node = document.querySelector('#RENDER_DATA');
                    if (node && node.textContent) {
                      var render = JSON.parse(decodeURIComponent(node.textContent));
                      detail = render && render.app && render.app.videoDetail;
                    }
                  } catch (e) {}
                }
                if (!detail) {
                  try {
                    var ssr = window.SSR_RENDER_DATA;
                    detail = ssr && ssr.app && ssr.app.videoDetail;
                  } catch (e) {}
                }
                var video = detail && detail.video;
                var url = '';
                if (video) {
                  url = firstUrl(video.play_addr) || firstUrl(video.playAddr) || firstUrl(video.play_addr_h264);
                  if (!url && video.bit_rate && video.bit_rate.length) {
                    for (var i = 0; i < video.bit_rate.length && !url; i++) {
                      url = firstUrl(video.bit_rate[i].play_addr);
                    }
                  }
                }
                url = String(url || '').replace('/playwm/', '/play/');
                var title = (detail && (detail.desc || detail.title)) || document.title || '';
                title = String(title).replace(/\s*-\s*抖音\s*$/, '').trim();
                var author = detail && detail.author ? (detail.author.nickname || detail.author.unique_id || '') : '';
                return { url: url, title: title, author: author };
              } catch (e) {
                return { url: '', error: String(e) };
              }
            })();
        """
    }
}

private object DownloadProRuntime {
    @Volatile private var youtubeDlInitialized = false
    @Volatile private var ffmpegInitialized = false

    @Synchronized
    fun ensureYoutubeDl(context: Context) {
        if (youtubeDlInitialized) return
        YoutubeDL.getInstance().init(context.applicationContext)
        youtubeDlInitialized = true
    }

    @Synchronized
    fun ensureFfmpeg(context: Context) {
        ensureYoutubeDl(context)
        if (ffmpegInitialized) return
        FFmpeg.getInstance().init(context.applicationContext)
        // FFmpeg ZIP 的 fontconfig/libsrt/x265 分别需要 Expat、OpenSSL 3 与 POSIX named semaphore。
        // APK 随包提供 arm64 动态库；拷贝到 FFmpeg 私有 usr/lib 后再执行 FFmpeg 命令。
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val ffmpegLibDir = File(context.noBackupFilesDir, "youtubedl-android/packages/ffmpeg/usr/lib")
        if (ffmpegLibDir.isDirectory) {
            // librubberband.so 位于 FFmpeg 私有目录；除 LD_LIBRARY_PATH 外，再把 APK 中的
            // libc++ runtime 放入同目录，降低 Android linker 找不到共享 C++ runtime 的概率。
            val packagedCxx = listOf("libc++_shared.so", "libc++.so")
                .map { File(nativeDir, it) }
                .firstOrNull { it.isFile && it.length() > 0L }
            val runtimeCxx = File(ffmpegLibDir, "libc++_shared.so")
            if (packagedCxx != null) {
                if (!runtimeCxx.isFile || runtimeCxx.length() != packagedCxx.length()) {
                    packagedCxx.copyTo(runtimeCxx, overwrite = true)
                }
                android.util.Log.i(
                    "QJ_FFMPEG",
                    "staged libc++_shared.so -> ${runtimeCxx.absolutePath} (${runtimeCxx.length()} bytes)",
                )
            } else {
                android.util.Log.e("QJ_FFMPEG", "libc++_shared.so missing in nativeDir=${nativeDir.absolutePath}")
            }
            listOf(
                "libexpat.so" to "libexpat.so.1",
                "libcrypto.so" to "libcrypto.so.3",
                "libandroid-posix-semaphore.so" to "libandroid-posix-semaphore.so",
            ).forEach { (packagedName, runtimeName) ->
                val packaged = File(nativeDir, packagedName)
                if (packaged.isFile) {
                    val runtime = File(ffmpegLibDir, runtimeName)
                    if (!runtime.isFile || runtime.length() != packaged.length()) {
                        packaged.copyTo(runtime, overwrite = true)
                    }
                } else {
                    android.util.Log.w("QJ_FFMPEG", "packaged dependency missing: $packagedName")
                }
            }

            // FFmpeg 0.18.1 的 libglib-2.0.so.0.8600.0 需要 libandroidsupport.so
            // (注意 FFmpeg 的 SONAME 无连字符，而 Python ZIP 中原名为 libandroid-support.so)。
            // Python runtime 可能尚未被执行过，因此不能只依赖 no_backup 下已解压的文件；
            // 直接从 APK 随包的 libpython.zip.so (ZIP 格式) 提取，确保冷启动首次检测也能准备好。
            val ffmpegSupport = File(ffmpegLibDir, "libandroidsupport.so")
            val pythonSupport = File(
                context.noBackupFilesDir,
                "youtubedl-android/packages/python/usr/lib/libandroid-support.so",
            )
            var supportCopied = false
            if (pythonSupport.isFile) {
                pythonSupport.copyTo(ffmpegSupport, overwrite = true)
                supportCopied = true
                android.util.Log.i("QJ_FFMPEG", "staged libandroidsupport.so from extracted Python runtime")
            }
            if (!supportCopied) {
                val pythonZip = File(nativeDir, "libpython.zip.so")
                if (pythonZip.isFile) {
                    runCatching {
                        ZipFile(pythonZip).use { zip ->
                            val entry = zip.entries().asSequence().firstOrNull {
                                !it.isDirectory && it.name.endsWith("usr/lib/libandroid-support.so")
                            } ?: throw IllegalStateException("libandroid-support.so not found in libpython.zip.so")
                            zip.getInputStream(entry).use { input ->
                                ffmpegSupport.outputStream().use { output -> input.copyTo(output) }
                            }
                        }
                    }.onSuccess {
                        supportCopied = ffmpegSupport.isFile && ffmpegSupport.length() > 0L
                        if (supportCopied) android.util.Log.i(
                            "QJ_FFMPEG",
                            "extracted libandroidsupport.so directly from packaged Python ZIP",
                        )
                    }.onFailure {
                        android.util.Log.e("QJ_FFMPEG", "failed to extract libandroidsupport.so from Python ZIP", it)
                    }
                } else {
                    android.util.Log.e("QJ_FFMPEG", "packaged libpython.zip.so missing from native library directory")
                }
            }
            if (!supportCopied) {
                android.util.Log.e("QJ_FFMPEG", "unable to stage required libandroidsupport.so")
            }
        } else {
            android.util.Log.w("QJ_FFMPEG", "FFmpeg runtime usr/lib directory missing")
        }
        ffmpegInitialized = true
    }
}