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
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebSettings
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebSettingsCompat
import androidx.webkit.UserAgentMetadata
import android.os.SystemClock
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
    private var douyinWebView: WebView? = null
    private var douyinPollStarted = false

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
    private fun resetParsedState() {
        destroyDouyinWebView()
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
        val original = urlInput.text.toString()
        val url = extractUrl(original)
        if (url.isBlank()) {
            statusText.text = "没有识别到视频网址，请粘贴分享链接或完整网址"
            return
        }
        if (url != original.trim()) {
            urlInput.setText(url)
            urlInput.setSelection(urlInput.text.length)
        }
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            statusText.text = "请粘贴有效的 http 或 https 视频网址"
            return
        }
        if (isDouyinHost(uri.host.orEmpty())) {
            searchDouyin(url)
            return
        }
        val xPlatform = isXHost(uri.host.orEmpty())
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
                fun infoRequest() = YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("-f", "best[ext=mp4]/best")
                    addOption("--extractor-retries", "3")
                    if (xPlatform) {
                        addOption("--add-headers", "Referer:https://x.com/")
                        addOption("--add-headers", "User-Agent:" + DESKTOP_VIDEO_UA)
                    }
                }
                val info = try {
                    YoutubeDL.getInstance().getInfo(infoRequest())
                } catch (firstError: Exception) {
                    if (!xPlatform) throw firstError
                    post { statusText.text = "X 视频解析器可能过旧，正在更新后重试…" }
                    // X 的公开视频提取接口会变化；只在 X 首次解析失败时更新 yt-dlp Nightly，
                    // 不影响其他平台的离线运行，也不在每次搜索时重复更新。
                    // 更新仅作为增强步骤：网络、GitHub 或 CDN 不可用时，不应阻断当前版本解析。
                    val updateResult = runCatching {
                        YoutubeDL.getInstance().updateYoutubeDL(
                            context.applicationContext,
                            YoutubeDL.UpdateChannel.NIGHTLY,
                        )
                    }
                    if (updateResult.isFailure) {
                        post { statusText.text = "解析器更新暂不可用，正在用当前版本重试…" }
                    }
                    try {
                        YoutubeDL.getInstance().getInfo(infoRequest())
                    } catch (retryError: Exception) {
                        val updateMessage = updateResult.exceptionOrNull()?.message
                        if (!updateMessage.isNullOrBlank()) {
                            throw IllegalStateException(
                                "X 视频解析失败；更新源暂不可用：$updateMessage；当前解析错误：${retryError.message ?: firstError.message}",
                                retryError,
                            )
                        }
                        throw retryError
                    }
                }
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

    /**
     * 抖音页面必须执行站点 JavaScript 才能取得作品详情。纯 HTTP 抓分享页会落到
     * byted_acrawler 校验页；这里用挂在当前面板窗口中的 1×1 透明 WebView 执行页面脚本。
     */
    private fun searchDouyin(url: String) {
        if (busy) return
        busy = true
        searchButton.isEnabled = false
        searchButton.text = "解析中…"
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
                post {
                    parsedInfo = null
                    parsedReady = true
                    douyinDownloadUrl = downloadUrl
                    douyinPreviewUrl = previewUrl
                    douyinTitle = title
                    infoText.text = buildString {
                        append(title)
                        if (author.isNotBlank()) append("\n作者：").append(author)
                        append("\n来源：抖音页面解析")
                        append("\n画质：源站可用视频流")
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
                    statusText.text = "抖音解析成功；可预览并下载源站提供的视频流"
                    busy = false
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
                ensureFfmpeg()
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
        DownloadProRuntime.ensureYoutubeDl(context.applicationContext)
    }

    private fun ensureFfmpeg() {
        DownloadProRuntime.ensureFfmpeg(context.applicationContext)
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
        destroyDouyinWebView()
        runCatching { videoView.stopPlayback() }
        super.onDetachedFromWindow()
    }

    private companion object {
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
        ffmpegInitialized = true
    }
}
