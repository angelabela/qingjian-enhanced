package app.qingjian.inputmethod.panel

import android.content.ContentValues
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.text.Html
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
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

/**
 * 剪贴板后的下载子面板。解析与下载在本机执行，使用 yt-dlp；下载完成后写入系统媒体库。
 * 只处理平台公开提供、用户有权保存的媒体，不绕过 DRM、付费墙或私密内容权限。
 */
class DownloadProPanel(
    context: Context,
    private val palette: Palette,
    private val onBack: () -> Unit,
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()

    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "QingjianDownloadPro").apply { isDaemon = true }
    }
    private var parsedInfo: VideoInfo? = null
    private var parsedReady = false
    private var douyinDownloadUrl: String? = null
    private var douyinPreviewUrl: String? = null
    private var douyinTitle: String? = null
    private var busy = false

    private val urlInput = EditText(context)
    private val searchButton = Button(context)
    private val pasteButton = Button(context)
    private val statusText = TextView(context)
    private val infoText = TextView(context)
    private val progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal)
    private val videoView = VideoView(context)
    private val playButton = Button(context)

    init {
        orientation = VERTICAL
        setBackgroundColor(palette.board)
        isFocusable = true
        isFocusableInTouchMode = true

        addView(buildHeader(), LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)))
        val scroll = ScrollView(context).apply {
            clipToPadding = false
            isFillViewport = true
        }
        val body = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(18))
        }
        scroll.addView(body, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
        ))
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val urlRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        urlInput.apply {
            hint = "粘贴抖音、X、YouTube 视频网址"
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
        urlRow.addView(urlInput, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            marginEnd = dp(7)
        })
        pasteButton.text = "粘贴"
        styleSecondary(pasteButton)
        urlRow.addView(pasteButton, LinearLayout.LayoutParams(dp(64), dp(48)))
        body.addView(urlRow)

        searchButton.text = "搜索"
        stylePrimary(searchButton)
        body.addView(searchButton, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply {
            topMargin = dp(10)
        })

        statusText.apply {
            text = "粘贴视频网址后点击搜索"
            textSize = 12f
            setTextColor(palette.gloss)
            setPadding(dp(2), dp(8), dp(2), dp(4))
        }
        body.addView(statusText)

        progressBar.max = 100
        progressBar.progress = 0
        progressBar.visibility = View.GONE
        body.addView(progressBar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)).apply {
            topMargin = dp(3)
        })

        infoText.apply {
            textSize = 13f
            setTextColor(palette.text)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = rounded(palette.surface, palette.faint)
            visibility = View.GONE
        }
        body.addView(infoText, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8)
        })

        val preview = FrameLayout(context).apply {
            setBackgroundColor(0xFF101010.toInt())
            visibility = View.GONE
        }
        preview.addView(videoView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        body.addView(preview, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(184)).apply {
            topMargin = dp(10)
        })
        playButton.text = "播放"
        styleSecondary(playButton)
        playButton.isEnabled = false
        body.addView(playButton, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply {
            topMargin = dp(8)
        })

        val note = TextView(context).apply {
            text = "优先获取源站提供的最高画质；无水印仅限源站提供无水印视频流，不会移除画面内嵌水印。部分平台受地区或网络限制；不支持私密、DRM 或付费保护视频。"
            textSize = 11f
            setTextColor(palette.gloss)
            setPadding(dp(2), dp(10), dp(2), 0)
        }
        body.addView(note)

        pasteButton.setOnClickListener {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            val copied = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
            if (!copied.isNullOrBlank()) {
                urlInput.setText(extractUrl(copied))
                urlInput.setSelection(urlInput.text.length)
            } else {
                Toast.makeText(context, "剪贴板没有可粘贴的网址", Toast.LENGTH_SHORT).show()
            }
        }
        urlInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (parsedReady) resetParsedState()
            }
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        searchButton.setOnClickListener {
            if (!parsedReady) searchVideo() else downloadVideo()
        }
        playButton.setOnClickListener {
            if (videoView.isPlaying) {
                videoView.pause()
                playButton.text = "播放"
            } else {
                videoView.start()
                playButton.text = "暂停"
            }
        }
        videoView.setOnPreparedListener { player ->
            player.isLooping = true
            playButton.isEnabled = true
        }
        videoView.setOnCompletionListener {
            playButton.text = "播放"
        }
        videoView.setOnErrorListener { _, what, extra ->
            statusText.text = "在线预览暂不可用（$what/$extra），仍可尝试下载"
            playButton.isEnabled = false
            true
        }
    }

    private fun buildHeader(): View {
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(12), 0)
            setBackgroundColor(palette.board)
        }
        val back = TextView(context).apply {
            text = "‹"
            textSize = 30f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            contentDescription = "返回剪贴板"
            setOnClickListener { onBack() }
        }
        header.addView(back, LayoutParams(dp(42), ViewGroup.LayoutParams.MATCH_PARENT))
        val title = TextView(context).apply {
            text = "下载pro"
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(palette.text)
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(title, LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        return header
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

    private fun extractUrl(text: CharSequence): String {
        val match = Regex("https?://[^\\s<>\\\"']+").find(text)
        return match?.value?.trimEnd('。', '，', ',', '.', ')', '）', '】') ?: text.toString().trim()
    }

    private fun resetParsedState() {
        parsedInfo = null
        parsedReady = false
        douyinDownloadUrl = null
        douyinPreviewUrl = null
        douyinTitle = null
        runCatching { videoView.stopPlayback() }
        playButton.isEnabled = false
        playButton.text = "播放"
        searchButton.text = "搜索"
        infoText.visibility = View.GONE
        (videoView.parent as? View)?.visibility = View.GONE
        statusText.text = "网址已更改，点击搜索重新解析"
    }

    private fun searchVideo() {
        val url = urlInput.text.toString().trim()
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            statusText.text = "请粘贴有效的 http 或 https 视频网址"
            return
        }
        if (isDouyinHost(uri.host.orEmpty())) {
            searchDouyin(url)
            return
        }
        if (busy) return
        busy = true
        searchButton.isEnabled = false
        searchButton.text = "解析中…"
        progressBar.isIndeterminate = true
        progressBar.visibility = View.VISIBLE
        statusText.text = "正在本机解析视频信息…"
        worker.execute {
            try {
                ensureRuntime()
                val request = YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("-f", "best[ext=mp4]/best")
                }
                val info = YoutubeDL.getInstance().getInfo(request)
                post {
                    parsedInfo = info
                    parsedReady = true
                    val title = info.title?.takeIf { it.isNotBlank() } ?: "未获取到标题"
                    val duration = info.duration.coerceAtLeast(0)
                    val durationText = "%02d:%02d".format(duration / 60, duration % 60)
                    val resolution = if (info.width > 0 && info.height > 0) "${info.width}×${info.height}" else info.resolution ?: "未知"
                    infoText.text = buildString {
                        append(title)
                        append("\n来源：").append(info.extractor ?: "未知")
                        if (!info.uploader.isNullOrBlank()) append("\n作者：").append(info.uploader)
                        append("\n时长：").append(durationText)
                        append("    画质：").append(resolution)
                        append("\n格式：").append(info.ext ?: info.format ?: "未知")
                    }
                    infoText.visibility = View.VISIBLE
                    val preview = videoView.parent as? View
                    if (!info.url.isNullOrBlank()) {
                        preview?.visibility = View.VISIBLE
                        videoView.setVideoURI(Uri.parse(info.url), info.httpHeaders ?: emptyMap())
                        playButton.isEnabled = true
                        statusText.text = "解析成功，已找到可用视频；点击下方播放预览或下载"
                    } else {
                        preview?.visibility = View.GONE
                        playButton.isEnabled = false
                        statusText.text = "已解析到视频信息，但该格式没有可直接预览的单文件地址；仍可下载"
                    }
                    searchButton.text = "下载"
                    searchButton.isEnabled = true
                    progressBar.isIndeterminate = false
                    progressBar.visibility = View.GONE
                    busy = false
                }
            } catch (error: Exception) {
                post {
                    statusText.text = "解析失败：${error.message?.lineSequence()?.lastOrNull()?.take(120) ?: "当前链接暂不支持"}"
                    searchButton.text = "搜索"
                    searchButton.isEnabled = true
                    progressBar.isIndeterminate = false
                    progressBar.visibility = View.GONE
                    busy = false
                }
            }
        }
    }

    private fun downloadVideo() {
        val douyinUrl = douyinDownloadUrl
        if (douyinUrl != null) {
            downloadDouyin(douyinUrl, douyinTitle ?: "douyin")
            return
        }
        val info = parsedInfo ?: return
        val url = urlInput.text.toString().trim()
        if (busy) return
        busy = true
        searchButton.isEnabled = false
        searchButton.text = "下载中…"
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        progressBar.visibility = View.VISIBLE
        statusText.text = "正在获取源站最高可用画质…"
        worker.execute {
            try {
                ensureRuntime()
                val outputDir = File(context.cacheDir, "download-pro/${System.currentTimeMillis()}").apply { mkdirs() }
                val request = YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("--no-mtime")
                    addOption("-f", "bestvideo*+bestaudio/best")
                    addOption("--merge-output-format", "mp4")
                    addOption("-o", File(outputDir, "%(id)s.%(ext)s").absolutePath)
                }
                YoutubeDL.getInstance().execute(request, PROCESS_ID) { progress, _, line ->
                    post {
                        progressBar.progress = progress.toInt().coerceIn(0, 100)
                        if (line.isNotBlank()) statusText.text = line.take(120)
                    }
                }
                val file = outputDir.listFiles()
                    ?.filter { it.isFile && it.length() > 0L }
                    ?.maxByOrNull { it.lastModified() }
                    ?: error("下载完成但没有找到视频文件")
                saveToAlbum(file)
                file.delete()
                outputDir.delete()
                post {
                    progressBar.progress = 100
                    statusText.text = "已保存到相册：${file.name}"
                    searchButton.text = "下载"
                    searchButton.isEnabled = true
                    busy = false
                    Toast.makeText(context, "视频已保存到相册「青简下载」", Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                post {
                    statusText.text = "下载失败：${error.message?.lineSequence()?.lastOrNull()?.take(120) ?: "请检查网络或稍后重试"}"
                    searchButton.text = "下载"
                    searchButton.isEnabled = true
                    progressBar.visibility = View.GONE
                    busy = false
                }
            }
        }
    }

    private fun ensureRuntime() {
        DownloadProRuntime.ensure(context.applicationContext)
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
                put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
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
        val target = File(directory, file.name)
        file.copyTo(target, overwrite = true)
        android.media.MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mime), null)
        return Uri.fromFile(target)
    }

    override fun onDetachedFromWindow() {
        runCatching { videoView.stopPlayback() }
        super.onDetachedFromWindow()
    }

    private companion object {
        const val PROCESS_ID = "qingjian-download-pro"
    }
}

private object DownloadProRuntime {
    @Volatile private var initialized = false

    @Synchronized
    fun ensure(context: Context) {
        if (initialized) return
        YoutubeDL.getInstance().init(context.applicationContext)
        FFmpeg.getInstance().init(context.applicationContext)
        initialized = true
    }
}
