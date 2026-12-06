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
 * 与剪贴板、常用语同级的独立下载面板。解析与下载在本机执行，使用 yt-dlp；下载完成后写入系统媒体库。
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
        // 保持宿主输入面板的动态背景透出，不再铺设不透明主题底色。
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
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
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        val back = TextView(context).apply {
            text = "‹"
            textSize = 30f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            contentDescription = "返回键盘"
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

    private fun searchDouyin(url: String) {
        if (busy) return
        busy = true
        searchButton.isEnabled = false
        searchButton.text = "解析中…"
        progressBar.isIndeterminate = true
        progressBar.visibility = View.VISIBLE
        statusText.text = "正在读取抖音公开分享页…"
        worker.execute {
            try {
                val awemeId = resolveDouyinId(url)
                val html = fetchDouyinSharePage(awemeId)
                val title = parseDouyinTitle(html, awemeId)
                val playUrl = extractDouyinPlayUrl(html)
                    ?: error("分享页没有返回可用的视频播放地址")
                val noWatermarkBase = playUrl.replace("playwm", "play")
                val downloadUrl = withDouyinRatio(noWatermarkBase, "default")
                val previewUrl = withDouyinRatio(noWatermarkBase, "1080p")
                post {
                    parsedInfo = null
                    parsedReady = true
                    douyinDownloadUrl = downloadUrl
                    douyinPreviewUrl = previewUrl
                    douyinTitle = title
                    infoText.text = buildString {
                        append(title)
                        append("\n来源：抖音公开分享页")
                        append("\n画质：源站原始最高档")
                        append("\n水印：优先无水印播放地址")
                    }
                    infoText.visibility = View.VISIBLE
                    (videoView.parent as? View)?.visibility = View.VISIBLE
                    videoView.setVideoURI(
                        Uri.parse(previewUrl),
                        mapOf("User-Agent" to DOUYIN_UA, "Referer" to "https://www.douyin.com/"),
                    )
                    playButton.isEnabled = true
                    searchButton.text = "下载"
                    searchButton.isEnabled = true
                    progressBar.isIndeterminate = false
                    progressBar.visibility = View.GONE
                    statusText.text = "抖音解析成功；预览使用兼容画质，下载使用源站原始最高画质"
                    busy = false
                }
            } catch (error: Exception) {
                post {
                    statusText.text = "抖音解析失败：${error.message?.lineSequence()?.lastOrNull()?.take(120) ?: "分享链接暂不可用"}"
                    searchButton.text = "搜索"
                    searchButton.isEnabled = true
                    progressBar.isIndeterminate = false
                    progressBar.visibility = View.GONE
                    busy = false
                }
            }
        }
    }

    private fun isDouyinHost(host: String): Boolean {
        val value = host.lowercase()
        return value == "douyin.com" || value.endsWith(".douyin.com") ||
            value == "iesdouyin.com" || value.endsWith(".iesdouyin.com")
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

    private fun downloadDouyin(url: String, title: String) {
        if (busy) return
        busy = true
        searchButton.isEnabled = false
        searchButton.text = "下载中…"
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
                                    statusText.text = "正在下载抖音原画：$percent%"
                                }
                            }
                        }
                    }
                }
                if (file.length() < 8_192L) error("无水印视频源返回的数据不完整")
                saveToAlbum(file)
                file.delete()
                outputDir.delete()
                post {
                    progressBar.progress = 100
                    statusText.text = "已保存到相册：$title"
                    searchButton.text = "下载"
                    searchButton.isEnabled = true
                    busy = false
                    Toast.makeText(context, "抖音视频已保存到相册「青简下载」", Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                post {
                    statusText.text = "下载失败：${error.message?.lineSequence()?.lastOrNull()?.take(120) ?: "请稍后重试"}"
                    searchButton.text = "下载"
                    searchButton.isEnabled = true
                    progressBar.visibility = View.GONE
                    busy = false
                }
            } finally {
                connection?.disconnect()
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
        const val DOUYIN_UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.0 Mobile/15E148 Safari/604.1"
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
