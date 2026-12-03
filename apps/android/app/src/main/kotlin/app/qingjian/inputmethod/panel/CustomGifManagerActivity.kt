package app.qingjian.inputmethod.panel

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.graphics.Canvas
import android.graphics.Movie
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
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
        buildUi()
        refreshSaved()
    }

    private fun buildUi() {
        val scroll = ScrollView(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
            setBackgroundColor(Color.rgb( twenty(), twenty(), twenty() ))
        }
        scroll.addView(root)
        setContentView(scroll)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        val display = resources.displayMetrics
        val windowParams = window.attributes
        windowParams.width = minOf(display.widthPixels - dp(24), dp(520))
        windowParams.height = minOf(display.heightPixels - dp(72), dp(740))
        windowParams.gravity = Gravity.CENTER
        windowParams.dimAmount = 0.28f
        window.attributes = windowParams
        root.background = GradientDrawable().apply {
            setColor(Color.rgb(24, 24, 24))
            cornerRadius = dp(20).toFloat()
        }

        addFloatingHeader()
        addText("导入已有 GIF，或从本地视频截取片段制作。保存后会自动出现在表情面板的自定义表情分类中。", 14f)
        addButton("导入本地 GIF") { chooseGif() }
        addButton("选择本地视频") { chooseVideo() }

        videoPreview = VideoView(this)
        root.addView(videoPreview, LinearLayout.LayoutParams(-1, dp(190)).apply { topMargin = dp(8) })
        status = addText("尚未选择视频", 13f)
        startBar = addSeek("开始时间", 0, 1000)
        endBar = addSeek("结束时间", 1000, 1000)
        fpsBar = addSeek("帧率", 15, 25)
        widthBar = addSeek("画面宽度", 200, 320)
        qualityBar = addSeek("量化质量", 60, 80)
        estimate = addText("预计文件大小：选择视频后计算（仅供参考）", 13f)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = ProgressBar.GONE
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(8) })
        addButton("制作并保存表情") { createGif() }
        addText("已保存的自定义表情", 18f, true)
        addText("点选已保存的表情即可尝试插入当前聊天；不支持动态图片的输入框会提供剪贴板回退。", 13f)
        updateEstimate()

        startBar.setOnSeekBarChangeListener(seekListener { updateEstimate() })
        endBar.setOnSeekBarChangeListener(seekListener { updateEstimate() })
        fpsBar.setOnSeekBarChangeListener(seekListener { updateEstimate() })
        widthBar.setOnSeekBarChangeListener(seekListener { updateEstimate() })
        qualityBar.setOnSeekBarChangeListener(seekListener { updateEstimate() })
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
        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        title.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY
                    originX = window.attributes.x; originY = window.attributes.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val params = window.attributes
                    params.x = originX + (event.rawX - downX).toInt()
                    params.y = originY + (event.rawY - downY).toInt()
                    window.attributes = params
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
        header.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(this).apply { text = "完成"; setOnClickListener { finish() } })
        root.addView(header, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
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
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/gif"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, REQUEST_GIF)
    }

    private fun chooseVideo() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "video/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, REQUEST_VIDEO)
    }

    @Deprecated("Legacy result API is used to keep this small manager compatible with the existing Activity stack.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQUEST_GIF -> {
                status.text = "正在导入 GIF…"
                thread(name = "qingjian-gif-import") {
                    val file = CustomGifStore.importGif(this, uri)
                    main.post {
                        status.text = if (file != null) "已导入自定义表情：${file.name}" else "导入失败：文件不是有效 GIF 或无法读取"
                        if (file != null) notifyCustomEmojiChanged()
                        refreshSaved()
                    }
                }
            }
            REQUEST_VIDEO -> {
                videoUri = uri
                videoPreview.setVideoURI(uri)
                videoPreview.setOnPreparedListener { player ->
                    durationMs = player.duration.toLong().coerceAtLeast(1L)
                    startBar.progress = 0
                    endBar.progress = 1000
                    status.text = "视频时长：${String.format(Locale.getDefault(), "%.1f", durationMs / 1000.0)} 秒"
                    updateEstimate()
                    videoPreview.start()
                }
            }
        }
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
                refreshSaved()
            }
        }
    }

    private fun refreshSaved() {
        root.findViewWithTag<android.view.View>(SAVED_LIST_TAG)?.let(root::removeView)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = SAVED_LIST_TAG
        }
        val items = CustomGifStore.list(this)
        if (items.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "还没有自定义表情"
                setTextColor(Color.LTGRAY)
                setPadding(0, dp(8), 0, dp(8))
            })
        } else {
            items.forEach { item ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
                val info = TextView(this).apply {
                    text = "${item.file.name}\n${formatBytes(item.bytes)}"
                    setTextColor(Color.WHITE)
                    textSize = 13f
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                }
                row.addView(GifPreviewView(this, item.file), LinearLayout.LayoutParams(dp(64), dp(64)).apply { rightMargin = dp(8) })
                row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val send = Button(this).apply {
                    text = "发送"
                    setOnClickListener { sendGif(item.file) }
                }
                row.addView(send)
                list.addView(row)
            }
        }
        root.addView(list)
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
                clipData = ClipData.newUri(contentResolver, "青简自定义动态表情", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(Intent.createChooser(fallback, "发送自定义表情")) }
                .onFailure { toast("无法打开分享界面") }
        }
    }

    private class GifPreviewView(context: android.content.Context, file: File) : View(context) {
        private val movie = runCatching { Movie.decodeFile(file.absolutePath) }.getOrNull()
        private val startedAt = SystemClock.uptimeMillis()
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val gif = movie ?: return
            val sourceWidth = gif.width().coerceAtLeast(1)
            val sourceHeight = gif.height().coerceAtLeast(1)
            val scale = minOf(width.toFloat() / sourceWidth, height.toFloat() / sourceHeight)
            canvas.save()
            canvas.translate((width - sourceWidth * scale) / 2f, (height - sourceHeight * scale) / 2f)
            canvas.scale(scale, scale)
            val duration = gif.duration().coerceAtLeast(1)
            gif.setTime(((SystemClock.uptimeMillis() - startedAt) % duration).toInt())
            gif.draw(canvas, 0f, 0f, paint)
            canvas.restore()
            postInvalidateOnAnimation()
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
        private const val SAVED_LIST_TAG = "custom-gif-saved-list"
    }
}
