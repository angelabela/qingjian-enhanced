package app.qingjian.inputmethod.panel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Movie
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Animatable
import android.os.Build
import com.github.penfeizhou.animation.FrameAnimationDrawable
import com.github.penfeizhou.animation.apng.APNGDrawable
import com.github.penfeizhou.animation.gif.GifDrawable
import com.github.penfeizhou.animation.webp.WebPDrawable
import java.nio.ByteBuffer
import android.text.Editable
import android.text.Html
import android.text.Selection
import android.text.SpannableStringBuilder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputConnection
import android.util.LruCache
import app.qingjian.inputmethod.core.AppLog
import app.qingjian.inputmethod.clipboard.ClipboardImageProvider
import app.qingjian.inputmethod.keyboard.KeyboardView
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.editor.FloatingEditor
import app.qingjian.inputmethod.theme.Palette
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.roundToInt

/** 网络表情图片网格。图片来源由经过授权的提供方填充，不在面板内显示搜索页或状态提示。 */
class NetworkEmojiPanel(
    context: Context,
    palette: Palette,
    actions: PanelActions,
    headerHeight: Float,
    initialQuery: String? = null,
    /** true 时作为 Emoji 面板内的网络分类内容绘制，不创建独立搜索结果页。 */
    private val embedded: Boolean = false,
    private val onEmbeddedContentChanged: (() -> Unit)? = null,
) : PanelView(context, palette, actions, headerHeight), FloatingEditor {

    private data class ImageResult(
        val id: String,
        val title: String,
        val url: String,
        val thumbnail: String,
        val creator: String,
        val license: String,
        val attribution: String,
        val filetype: String,
        val filesize: Long,
    )

    private val density = resources.displayMetrics.density
    private val queryText = SpannableStringBuilder(initialQuery?.trim()?.takeIf { it.isNotEmpty() }.orEmpty())
    private val resultsBounds = RectF()
    private val resultItems = mutableListOf<ImageResult>()
    private val resultScroll = scrollable(horizontal = false, friction = 0.008f) { x, y ->
        resultsBounds.contains(x, y)
    }
    private val worker = Executors.newFixedThreadPool(PREVIEW_PARALLEL)
    private val previewInflight = AtomicInteger(0)
    private val previewPending = java.util.ArrayDeque<ImageResult>()
    private var lastScheduleScroll = Float.NaN
    private val requestSequence = AtomicInteger()
    private val animationBackingFiles = mutableMapOf<String, File>()
    /** 原图发送缓存：同一 URL 再次点击时直接从本地文件提交。 */
    private val originalFileCache = mutableMapOf<String, File>()
    /** 失败项显示明确占位符，不让下载/解码失败的条目永久停留在加载省略号。 */
    private val previewFailures = mutableSetOf<String>()
    private val drawableCache = object : LruCache<String, Drawable>(48 * 1024) {
        override fun sizeOf(key: String, value: Drawable): Int = when (value) {
            is BitmapDrawable -> (value.bitmap.byteCount / 1024).coerceAtLeast(1)
            is FrameAnimationDrawable<*> -> (value.memorySize / 1024).coerceAtLeast(1)
            is AnimatedImageDrawable -> 512
            is AnimatedMovieDrawable -> 512
            else -> 256
        }
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Drawable, newValue: Drawable?) {
            if (newValue !== oldValue) {
                (oldValue as? Animatable)?.stop()
                (oldValue as? AnimatedMovieDrawable)?.stop()
                oldValue.setCallback(null)
                animationBackingFiles.remove(key)?.delete()
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    // 嵌入 Emoji 分类时本面板不在真实 View 树内，直接用主线程 Handler 驱动 Drawable 帧调度。
    private val previewDrawableCallback = object : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) { invalidatePanel() }
        override fun scheduleDrawable(who: Drawable, what: Runnable, whenMillis: Long) {
            mainHandler.postAtTime(what, whenMillis)
        }
        override fun unscheduleDrawable(who: Drawable, what: Runnable) {
            mainHandler.removeCallbacks(what)
        }
    }
    @Volatile private var detached = false

    override val enterLabel: String get() = ""

    override val connection: InputConnection = object : BaseInputConnection(this, true) {
        override fun getEditable(): Editable = queryText

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean =
            super.commitText(text, newCursorPosition).also { queryChanged() }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean =
            super.setComposingText(text, newCursorPosition).also { queryChanged() }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
            super.deleteSurroundingText(beforeLength, afterLength).also { queryChanged() }

        override fun finishComposingText(): Boolean =
            super.finishComposingText().also { queryChanged() }
    }

    init {
        // 作为 Emoji 网格的嵌入式子面板时绝不能绘制自己的不透明 View 背景。
        if (embedded) setBackgroundColor(android.graphics.Color.TRANSPARENT)
        isFocusable = true
        isFocusableInTouchMode = true
        Selection.setSelection(queryText, queryText.length)
        requestFocus()
        search()
    }

    /** 嵌入绘制时子 View 不在真实 View 树内，重绘请求同步转发给宿主面板。 */
    override fun invalidate() {
        super.invalidate()
        if (embedded) onEmbeddedContentChanged?.invoke()
    }

    override fun postInvalidateOnAnimation() {
        super.postInvalidateOnAnimation()
        if (embedded) onEmbeddedContentChanged?.invoke()
    }

    /** 保留旧调用点；嵌入模式由 invalidate() 统一通知父面板。 */
    private fun invalidatePanel() {
        invalidate()
    }

    /** AnimatedImageDrawable 通过 Drawable.Callback 驱动逐帧刷新；同步通知真正绘制它的 Emoji 宿主。 */
    override fun invalidateDrawable(who: Drawable) {
        super.invalidateDrawable(who)
        if (embedded) onEmbeddedContentChanged?.invoke()
    }

    private fun dp(value: Float) = value * density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val available = MeasureSpec.getSize(heightMeasureSpec)
        val desired = dp(PANEL_HEIGHT_DP).roundToInt()
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) desired
            else available.coerceAtLeast(dp(150f).roundToInt())
        setMeasuredDimension(width, height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val margin = dp(12f)
        // 搜索结果直接铺在原网络表情面板中，不额外占用搜索框区域。
        resultsBounds.set(margin, headerHeight + dp(5f), w - margin, h - dp(6f))
        resultScroll.reset()
    }

    override fun onDraw(canvas: Canvas) {
        // 嵌入 Emoji 网格时保持透明，直接透出输入法统一背景；独立模式才绘制面板底色。
        if (!embedded) {
            super.onDraw(canvas)
            drawHeader(canvas, null)
        }
        canvas.save()
        canvas.clipRect(resultsBounds)
        val columns = 4
        val cellWidth = resultsBounds.width() / columns
        val cellHeight = dp(CELL_HEIGHT_DP)
        resultScroll.max = (resultItems.size * 1f / columns * cellHeight - resultsBounds.height()).coerceAtLeast(0f)
        if (resultItems.isNotEmpty()) {
            val scroll = resultScroll.offset
            if (lastScheduleScroll.isNaN() ||
                kotlin.math.abs(scroll - lastScheduleScroll) >= dp(CELL_HEIGHT_DP) * 0.5f
            ) {
                lastScheduleScroll = scroll
                scheduleVisiblePreviews(force = false)
            }
        }
        resultItems.forEachIndexed { index, item ->
            val row = index / columns
            val column = index % columns
            val cellLeft = resultsBounds.left + column * cellWidth
            val cellTop = resultsBounds.top + row * cellHeight - resultScroll.offset
            val image = RectF(
                cellLeft + dp(4f), cellTop + dp(2f),
                cellLeft + cellWidth - dp(4f), cellTop + dp(64f),
            )
            val drawable = drawableCache.get(item.id)
            if (drawable != null) {
                drawPreviewDrawable(canvas, drawable, image)
            } else {
                val failed = item.id in previewFailures
                ink.text(
                    canvas,
                    if (failed) "×" else "…",
                    18f,
                    if (failed) 0xFFE07878.toInt() else palette.gloss,
                    image.centerX(),
                    image.centerY() + dp(5f),
                )
            }
        }
        canvas.restore()

    }

    private fun queryChanged() {
        // 查询词由候选栏网络表情入口传入；面板内不再提供额外搜索输入框。
        invalidatePanel()
    }

    /** 更新候选栏入口传入的关键词，并直接刷新当前网格。 */
    fun setSearchQuery(query: String?) {
        val normalized = query?.trim()?.take(120).orEmpty()
        if (queryText.toString() == normalized) {
            search()
            return
        }
        queryText.replace(0, queryText.length, normalized)
        Selection.setSelection(queryText, queryText.length)
        search()
    }

    /** 按用户配置的网址模板搜索；结果始终绘制在当前网络表情网格内。 */
    fun search() {
        val sequence = requestSequence.incrementAndGet()
        resultItems.clear()
        resultScroll.reset()
        previewFailures.clear()
        drawableCache.evictAll()
        invalidatePanel()
        val template = app.qingjian.inputmethod.settings.NetworkEmojiPreferences.searchUrl(context).trim()
        if (template.isBlank()) {
            actions.toast("请先在设置中填写网络表情搜索网址")
            return
        }
        val keyword = queryText.toString().trim().take(120)
        val searchTerm = if (keyword.isBlank()) "动态表情" else "动态表情 $keyword"
        worker.execute {
            val loaded = runCatching {
                val searchUrl = buildSearchUrl(template, searchTerm)
                parseImageResults(readSearchPage(searchUrl), searchUrl)
            }
            mainHandler.post {
                if (sequence != requestSequence.get() || detached) return@post
                loaded.onSuccess { items ->
                    resultItems.clear()
                    resultItems.addAll(items.take(MAX_RESULTS))
                    previewFailures.clear()
                    AppLog.info(
                        "[NETWORK_EMOJI] search_results count=${resultItems.size} animated=${resultItems.count { it.filetype in ANIMATED_TYPES }}",
                    )
                    scheduleVisiblePreviews(force = true)
                    invalidatePanel()
                    if (items.isEmpty()) actions.toast("没有识别到图片，请检查网址模板或网站是否允许访问")
                }.onFailure { error ->
                    actions.toast("网络表情获取失败：" + (error.message ?: "网络错误"))
                }
            }
        }
    }

    /**
     * 自动识别用户网址中的搜索占位符或常见查询参数（q、wd、query、keyword 等），
     * 保留其它筛选参数（例如 Bing 的 qft/form），不再强制把搜索词塞进 q。
     */
    private fun buildSearchUrl(template: String, term: String): String {
        val encoded = URLEncoder.encode(term, "UTF-8")
        val placeholder = Regex("""\{(?:query|keyword|q|wd|word|search|term|text|searchTerms)\}|%s|%QUERY%""", RegexOption.IGNORE_CASE)
        var expanded = placeholder.replace(template, encoded)
        if (!placeholder.containsMatchIn(template)) {
            val hashAt = expanded.indexOf('#')
            val fragment = if (hashAt >= 0) expanded.substring(hashAt) else ""
            val withoutFragment = if (hashAt >= 0) expanded.substring(0, hashAt) else expanded
            val queryAt = withoutFragment.indexOf('?')
            val base = if (queryAt >= 0) withoutFragment.substring(0, queryAt) else withoutFragment
            val query = if (queryAt >= 0) withoutFragment.substring(queryAt + 1) else ""
            val params = query.split('&').filter { it.isNotEmpty() }.toMutableList()
            val searchKeys = setOf("q", "query", "keyword", "keywords", "kw", "wd", "word", "text", "search", "s", "term", "k")
            val decodedKeys = params.map { parameter ->
                runCatching {
                    java.net.URLDecoder.decode(parameter.substringBefore('='), "UTF-8")
                }.getOrDefault(parameter.substringBefore('=')).lowercase()
            }
            val searchIndex = decodedKeys.indexOfFirst { key ->
                key in searchKeys || Regex("(search|query|keyword|word|term|text)").containsMatchIn(key)
            }.takeIf { it >= 0 } ?: params.indices.singleOrNull { index ->
                params[index].contains('=') && params[index].substringAfter('=', "").isBlank()
            } ?: -1
            if (searchIndex >= 0) {
                val key = params[searchIndex].substringBefore('=')
                params[searchIndex] = "$key=$encoded"
                expanded = base + "?" + params.joinToString("&") + fragment
            } else {
                val separator = when {
                    queryAt < 0 -> "?"
                    withoutFragment.endsWith("?") || withoutFragment.endsWith("&") -> ""
                    else -> "&"
                }
                expanded = withoutFragment + separator + "q=" + encoded + fragment
            }
        }
        var parsed = URL(expanded)
        // Bing 图片搜索的 GIF 分类对应 photo-animatedgif 筛选参数。
        // 普通图片搜索模板也自动补上它，等同于进入网页里的 GIF 标签。
        if (parsed.host.contains("bing.com", ignoreCase = true) &&
            parsed.path.contains("/images/search", ignoreCase = true)
        ) {
            val query = parsed.query.orEmpty()
            val qft = query.split('&').firstOrNull {
                it.substringBefore('=').equals("qft", ignoreCase = true)
            }?.substringAfter('=', "").orEmpty()
            val decodedQft = runCatching { java.net.URLDecoder.decode(qft, "UTF-8") }.getOrDefault(qft)
            if (!decodedQft.contains("photo-animatedgif", ignoreCase = true)) {
                val separator = if (query.isBlank()) "?" else "&"
                expanded += separator + "qft=%2Bfilterui%3Aphoto-animatedgif"
                parsed = URL(expanded)
            }
        }
        require(parsed.protocol.equals("https", ignoreCase = true) && parsed.host.isNotBlank()) {
            "搜索网址必须是有效的 HTTPS 地址"
        }
        return parsed.toString()
    }

    private fun readSearchPage(address: String): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        val host = runCatching { URL(address).host.lowercase() }.getOrDefault("")
        val isBingImages = host.contains("bing.com") && address.contains("/images/search", ignoreCase = true)
        val userAgent = if (isBingImages) {
            // 桌面结果里 murl / mediaurl 更完整；手机页经常几乎没有原图字段
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        } else {
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        }
        connection.setRequestProperty("User-Agent", userAgent)
        connection.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,image/avif,image/webp,*/*;q=0.8")
        connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7")
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("HTTP $code")
            require(connection.url.protocol.equals("https", ignoreCase = true)) { "网站跳转到了非 HTTPS 地址" }
            val bytes = connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_SEARCH_PAGE_BYTES) error("搜索页面超过大小限制")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            return String(bytes, Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Scrapling adaptive-parser concepts ported to Android:
     * 1) remember a successful image element's structural signature per host;
     * 2) try semantically stable image attributes first;
     * 3) if the original shape changes, rank current DOM elements by tag/attribute/class/parent similarity;
     * 4) keep generic OpenGraph, srcset and Bing/Baidu JSON fallbacks.
     *
     * Network fetching remains the existing bounded HTTPS request; no browser/stealth runtime is
     * started on the input thread, and the learned signature is only a local extraction hint.
     */
    private fun parseImageResults(document: String, pageUrl: String): List<ImageResult> {
        val doc = Jsoup.parse(document, pageUrl)
        val host = runCatching { URL(pageUrl).host.lowercase() }.getOrDefault("default")
        val prefs = context.getSharedPreferences("network_emoji_adaptive", Context.MODE_PRIVATE)
        val prefix = "image_signature:$host:"
        val signature = mapOf(
            "tag" to prefs.getString(prefix + "tag", "").orEmpty(),
            "attrs" to prefs.getString(prefix + "attrs", "").orEmpty(),
            "classes" to prefs.getString(prefix + "classes", "").orEmpty(),
            "parentTag" to prefs.getString(prefix + "parentTag", "").orEmpty(),
            "parentClasses" to prefs.getString(prefix + "parentClasses", "").orEmpty(),
            "alt" to prefs.getString(prefix + "alt", "").orEmpty(),
        )
        val hasSignature = signature.values.any { it.isNotBlank() }
        // 不读取 OG/Twitter 页面封面图：它们通常是网站横幅或控件素材，不是搜索结果表情。
        // 除 img 外，也读取懒加载属性、CSS 背景图和内嵌动画资源；不少站点把原 GIF 藏在 data-* 中。
        // Bing Images 把原始 GIF 地址放在结果卡片的 data-m JSON 中，img.src 通常只是静态缩略图。
        val elements = doc.select("img, picture source, [data-m], [style*=background-image], [data-gif], [data-animated], [data-original], [data-original-src]")
            .toMutableList()
        if (hasSignature) elements.sortByDescending { adaptiveImageScore(it, signature) }

        val found = LinkedHashMap<String, ImageResult>()
        val relevanceScores = HashMap<String, Int>()
        var learned: Element? = null
        for (element in elements) {
            // Bing 将原图 murl 放在结果卡片上，卡片内的 img.src 通常是静态缩略图。
            // 同时检查祖先卡片，避免遍历到子 img 时又把静态缩略图加入结果列表。
            val bingCard = if (element.hasAttr("data-m")) element
                else element.parents().firstOrNull { it.hasAttr("data-m") }
            val bingOriginalUrls = MURL_REGEX.findAll(bingCard?.attr("data-m").orEmpty())
                .mapNotNull { it.groupValues.getOrNull(1)?.takeIf { url -> url.isNotBlank() } }
                .toSet()
            val candidates = buildList {
                addAll(bingOriginalUrls)
                listOf("data-gif-url", "data-animated-src", "data-animation", "data-anim",
                    "data-original-url", "data-src-original", "data-original", "data-objurl",
                    "data-gif", "data-animated", "data-original-src", "data-full-src",
                    "data-full", "data-hires", "data-image-url", "data-url", "data-murl",
                    "data-src", "data-lazy-src", "data-thumburl", "data-image", "src", "content").forEach { key ->
                    element.attr(key).takeIf { it.isNotBlank() }?.let(::add)
                }
                element.parents().firstOrNull { it.normalName() == "a" }?.attr("href")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { href -> runCatching { URL(URL(pageUrl), href).toString() }.getOrNull() }
                    ?.takeIf { href ->
                        val ext = imageExtension(href)
                        ext == "gif" || ext == "webp" || ext == "apng" ||
                            Regex("(emoji|emoticon|sticker|smiley|表情|贴纸)", RegexOption.IGNORE_CASE).containsMatchIn(href)
                    }?.let(::add)
                element.attr("srcset").takeIf { it.isNotBlank() }?.let { srcset ->
                    addAll(srcset.split(',').map { it.trim().substringBefore(' ') }
                        .filter { it.isNotBlank() })
                }
                element.attr("data-srcset").takeIf { it.isNotBlank() }?.let { srcset ->
                    addAll(srcset.split(',').map { it.trim().substringBefore(' ') }
                        .filter { it.isNotBlank() })
                }
                // 部分表情站点不使用 img，而是把 GIF/动画 WebP 放在 CSS background-image。
                Regex("""url\((?:['"])?([^)'"]+)(?:['"])?\)""", RegexOption.IGNORE_CASE)
                    .findAll(element.attr("style")).forEach { add(it.groupValues[1]) }
            }
            val title = element.attr("alt").ifBlank { element.attr("title") }
                .ifBlank { element.parent()?.text()?.take(80).orEmpty() }
                .ifBlank { "动态表情" }
            for (raw in candidates) {
                // 对 Bing 动图卡片只保留 murl 原图，绝不把同一卡片的静态缩略图混入网格。
                if (bingOriginalUrls.isNotEmpty() && raw !in bingOriginalUrls) continue
                val isBingOriginal = raw in bingOriginalUrls
                val decoded = raw.replace("\\/", "/").replace("&amp;", "&").trim()
                // Bing murl 是原始媒体地址；不能再用卡片 img 的小尺寸/aria-hidden 属性把它误判成装饰缩略图。
                if (!isBingOriginal && isDecorativeImage(element, decoded) && !isAnimatedImageUrl(decoded)) continue
                val resolved = runCatching { URL(URL(pageUrl), decoded).toString() }.getOrNull() ?: continue
                if (!resolved.startsWith("https://", ignoreCase = true)) continue
                val extension = imageExtension(resolved)
                val id = resolved.hashCode().toUInt().toString(16)
                found.putIfAbsent(resolved, ImageResult(
                    id, title, resolved, resolved, "网络表情", "自定义网址", pageUrl, extension, 0L,
                ))
                val score = imageRelevanceScore(element, resolved) + if (isBingOriginal) 250 else 0
                relevanceScores[resolved] = maxOf(relevanceScores[resolved] ?: Int.MIN_VALUE, score)
                if (learned == null && score >= 10) learned = element
            }
        }

        // Bing 等站点可能把 JSON 属性写成 HTML 实体；先反转义，再扫文档级媒体地址。
        val unescapedDocument = Html.fromHtml(document, Html.FROM_HTML_MODE_LEGACY)
            .toString().ifBlank { document }

        fun absorbUrl(raw: String) {
            val decoded = raw
                .replace("\\/", "/")
                .replace("&amp;", "&")
                .replace("\\u0026", "&")
                .let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            addExtractedImageUrl(decoded, pageUrl, found, relevanceScores)
        }

        MURL_REGEX.findAll(document).forEach { absorbUrl(it.groupValues.getOrNull(1).orEmpty()) }
        MURL_REGEX.findAll(unescapedDocument).forEach { absorbUrl(it.groupValues.getOrNull(1).orEmpty()) }
        MEDIAURL_REGEX.findAll(document).forEach { absorbUrl(it.groupValues.getOrNull(1).orEmpty()) }
        ANIMATED_URL_REGEX.findAll(unescapedDocument).forEach { absorbUrl(it.value) }

        learned?.let { element ->
            val parent = element.parent()
            prefs.edit()
                .putString(prefix + "tag", element.normalName())
                .putString(prefix + "attrs", element.attributes().asList().map { it.key }.sorted().joinToString(","))
                .putString(prefix + "classes", element.classNames().sorted().joinToString(","))
                .putString(prefix + "parentTag", parent?.normalName().orEmpty())
                .putString(prefix + "parentClasses", parent?.classNames()?.sorted()?.joinToString(",").orEmpty())
                .putString(prefix + "alt", element.attr("alt").take(96))
                .apply()
        }
        return found.keys
            .sortedWith(
                compareByDescending<String> { isAnimatedImageUrl(it) }
                    .thenByDescending { relevanceScores[it] ?: 0 },
            )
            .take(MAX_RESULTS)
            .mapNotNull(found::get)
    }

    private fun addExtractedImageUrl(
        raw: String,
        pageUrl: String,
        found: LinkedHashMap<String, ImageResult>,
        scores: HashMap<String, Int>,
    ) {
        val cleaned = raw.trim().removeSurrounding("\"").removeSurrounding("'")
            .replace("\\/", "/").replace("&amp;", "&").replace("\\u0026", "&")
            .trimEnd(',', ';', ')', ']', '}', '.')
        val resolved = runCatching { URL(URL(pageUrl), cleaned).toString() }.getOrNull() ?: return
        if (!resolved.startsWith("https://", ignoreCase = true) || isDecorativeImageUrl(resolved)) return
        val extension = imageExtension(resolved)
        val id = resolved.hashCode().toUInt().toString(16)
        found.putIfAbsent(resolved, ImageResult(
            id, "动态表情", resolved, resolved, "网络表情", "自定义网址", pageUrl, extension, 0L,
        ))
        scores[resolved] = maxOf(scores[resolved] ?: Int.MIN_VALUE, imageUrlRelevanceScore(resolved) + 100)
    }

    private fun imageRelevanceScore(element: Element, address: String): Int {
        val semanticText = listOf(
            element.attr("alt"), element.attr("title"), element.attr("class"),
            element.attr("id"), element.attr("data-testid"),
            element.parent()?.attr("class").orEmpty(), element.parent()?.text().orEmpty(),
        ).joinToString(" ")
        val semantic = Regex("(emoji|emoticon|sticker|smiley|表情|贴纸)", RegexOption.IGNORE_CASE)
        var score = imageUrlRelevanceScore(address)
        if (semantic.containsMatchIn(semanticText)) score += 100
        if (element.hasAttr("data-original") || element.hasAttr("data-objurl") ||
            element.hasAttr("data-gif") || element.hasAttr("data-animated")
        ) score += 20
        if (element.normalName() == "img") score += 5
        return score
    }

    private fun imageUrlRelevanceScore(address: String): Int {
        val extension = imageExtension(address)
        val urlText = address.lowercase()
        val formatScore = when (extension) {
            "gif" -> 180
            "webp" -> 100
            "apng" -> 160
            else -> if (Regex("[?&](format|fm|type)=((animated-)?gif|webp|apng)", RegexOption.IGNORE_CASE).containsMatchIn(urlText)) 150 else 0
        }
        return formatScore + if (Regex("(emoji|emoticon|sticker|smiley|表情|贴纸)", RegexOption.IGNORE_CASE)
            .containsMatchIn(address)
        ) 80 else 0
    }

    private fun imageExtension(address: String): String =
        runCatching { URL(address).path.substringAfterLast('.', "").lowercase() }
            .getOrDefault("").takeIf { it in SUPPORTED_TYPES }.orEmpty()

    private fun isAnimatedImageUrl(address: String): Boolean {
        val ext = imageExtension(address)
        val queryDeclaresAnimation = Regex("[?&](format|fm|type)=((animated-)?gif|webp|apng)", RegexOption.IGNORE_CASE)
            .containsMatchIn(address)
        return ext == "gif" || ext == "webp" || ext == "apng" || queryDeclaresAnimation
    }

    /** 排除网页导航、控件和装饰图；保留搜索结果卡片中的真实表情资源。 */
    private fun isDecorativeImage(element: Element, rawUrl: String): Boolean {
        val parentTag = element.parent()?.normalName()
        if (element.normalName() == "source" && (parentTag == "video" || parentTag == "audio")) return true
        if (element.parents().any { it.normalName() == "header" || it.normalName() == "nav" || it.normalName() == "footer" }) return true
        if (rawUrl.startsWith("data:image/svg", ignoreCase = true)) return true
        if (element.attr("aria-hidden").equals("true", ignoreCase = true) ||
            element.attr("role").lowercase() in setOf("presentation", "none")
        ) return true

        fun smallDimension(name: String): Boolean {
            val value = element.attr(name).trim().removeSuffix("px").toFloatOrNull() ?: return false
            // 48px 左右的真实表情缩略图很常见，不能把它们误判成工具小图标。
            return value in 1f..23f
        }
        if (smallDimension("width") || smallDimension("height")) return true

        val semantic = Regex("(emoji|emoticon|sticker|smiley|表情|贴纸|gif)", RegexOption.IGNORE_CASE)
        val semanticDescription = listOf(
            element.attr("alt"), element.attr("title"), element.attr("class"),
            element.attr("id"), element.attr("data-testid"), element.parent()?.attr("class").orEmpty(),
        ).joinToString(" ")
        val description = "$semanticDescription $rawUrl"
        val hardDecorative = Regex("(logo|avatar|favicon|sprite|banner|advert|captcha)", RegexOption.IGNORE_CASE)
        if (hardDecorative.containsMatchIn(description)) return true
        val decorative = Regex(
            "(toolbar|button|control|arrow|close|menu|loading|placeholder|search[-_]?icon|widget|badge|nav[-_]?icon|(^|[-_\\s])icon($|[-_\\s]))",
            RegexOption.IGNORE_CASE,
        )
        return decorative.containsMatchIn(description) && !semantic.containsMatchIn(semanticDescription)
    }

    private fun isDecorativeImageUrl(address: String): Boolean {
        val path = runCatching { URL(address).path.lowercase() }.getOrDefault(address.lowercase())
        val hardBlocked = Regex("(logo|avatar|favicon|sprite|banner|advert|captcha)", RegexOption.IGNORE_CASE)
        if (hardBlocked.containsMatchIn(path)) return true
        val blocked = Regex(
            "(toolbar|button|control|arrow|close|menu|loading|placeholder|search[-_]?icon|widget|badge|(^|[-_\\s])icon($|[-_\\s]))",
            RegexOption.IGNORE_CASE,
        )
        val allowed = Regex("(emoji|emoticon|sticker|smiley|gif)", RegexOption.IGNORE_CASE)
        return blocked.containsMatchIn(path) && !allowed.containsMatchIn(path)
    }

    /** Scrapling-style fuzzy relocation score: tolerate class and wrapper changes instead of exact CSS paths. */
    private fun adaptiveImageScore(element: Element, signature: Map<String, String>): Int {
        var score = 0
        if (signature["tag"].orEmpty() == element.normalName()) score += 5
        val savedAttrs = signature["attrs"].orEmpty().split(',').filter { it.isNotBlank() }.toSet()
        val currentAttrs = element.attributes().asList().map { it.key }.toSet()
        score += savedAttrs.intersect(currentAttrs).size * 2
        val savedClasses = signature["classes"].orEmpty().split(',').filter { it.isNotBlank() }.toSet()
        score += savedClasses.intersect(element.classNames()).size * 3
        val parent = element.parent()
        if (signature["parentTag"].orEmpty().isNotBlank() &&
            signature["parentTag"] == parent?.normalName()) score += 3
        val savedParentClasses = signature["parentClasses"].orEmpty().split(',').filter { it.isNotBlank() }.toSet()
        score += savedParentClasses.intersect(parent?.classNames().orEmpty()).size * 2
        val savedAlt = signature["alt"].orEmpty().trim().lowercase()
        val currentAlt = element.attr("alt").trim().lowercase()
        if (savedAlt.isNotEmpty() && currentAlt.isNotEmpty()) {
            if (savedAlt == currentAlt) score += 6
            else if (savedAlt.split(Regex("\\s+")).intersect(currentAlt.split(Regex("\\s+")).toSet()).isNotEmpty()) score += 2
        }
        return score
    }

    private data class PreviewPayload(val bytes: ByteArray, val contentType: String, val finalUrl: String)
    private data class DecodedPreview(val drawable: Drawable, val backingFile: File? = null)

    /** 当前可见结果优先，随后预取一行，再安排其余缩略图。 */
    private fun scheduleVisiblePreviews(force: Boolean = false) {
        if (detached) return
        val columns = 4
        val cellHeight = dp(CELL_HEIGHT_DP)
        val height = resultsBounds.height().coerceAtLeast(1f)
        val firstRow = (resultScroll.offset / cellHeight).toInt().coerceAtLeast(0)
        val lastRow = ((resultScroll.offset + height) / cellHeight).toInt() + 1
        val first = (firstRow * columns).coerceAtLeast(0)
        val last = ((lastRow + 1) * columns).coerceAtMost(resultItems.size)

        val ordered = ArrayList<ImageResult>(resultItems.size)
        for (i in first until last) resultItems.getOrNull(i)?.let(ordered::add)
        for (i in resultItems.indices) {
            if (i < first || i >= last) resultItems[i].let(ordered::add)
        }

        synchronized(previewPending) {
            previewPending.clear()
            ordered.forEach { item ->
                if (drawableCache.get(item.id) != null) return@forEach
                if (!force && item.id in previewFailures) return@forEach
                previewPending.addLast(item)
            }
        }
        pumpPreviewQueue()
    }

    private fun pumpPreviewQueue() {
        while (!detached && previewInflight.get() < PREVIEW_PARALLEL) {
            val next = synchronized(previewPending) {
                if (previewPending.isEmpty()) null else previewPending.removeFirst()
            } ?: break
            if (drawableCache.get(next.id) != null) continue
            previewInflight.incrementAndGet()
            loadPreview(next, requestSequence.get())
        }
    }

    private fun loadPreview(item: ImageResult, sequence: Int) {
        worker.execute {
            // 表情网格只展示原始媒体地址；绝不以静态缩略图代替无法加载的动图源。
            val result = runCatching {
                val payload = readPreviewPayload(item.url, item.attribution)
                    ?: error("图片源没有返回内容")
                val type = detectPreviewType(payload.bytes, payload.contentType, payload.finalUrl, item.filetype)
                val decoded = decodePreviewDrawable(payload.bytes, type)
                    ?: error("格式 $type 无法解码为可显示图片")
                Triple(decoded, type, payload.bytes.size)
            }
            mainHandler.post {
                previewInflight.decrementAndGet()
                if (sequence != requestSequence.get() || detached) {
                    result.getOrNull()?.first?.let {
                        releasePreview(it.drawable)
                        it.backingFile?.delete()
                    }
                    pumpPreviewQueue()
                    return@post
                }
                result.onSuccess { (decoded, type, byteCount) ->
                    decoded.drawable.setCallback(previewDrawableCallback)
                    // 先限制解码尺寸，再启动动画，避免原始大图占满缓存。
                    decoded.drawable.setBounds(0, 0, dp(120f).roundToInt().coerceAtLeast(1), dp(64f).roundToInt().coerceAtLeast(1))
                    decoded.drawable.setVisible(true, true)
                    when (val drawable = decoded.drawable) {
                        is AnimatedImageDrawable -> {
                            drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                            drawable.start()
                        }
                        is Animatable -> drawable.start()
                        is AnimatedMovieDrawable -> drawable.start()
                    }
                    drawableCache.put(item.id, decoded.drawable)
                    decoded.backingFile?.let { animationBackingFiles[item.id] = it }
                    previewFailures.remove(item.id)
                    val animated = decoded.drawable is Animatable ||
                        decoded.drawable is AnimatedImageDrawable || decoded.drawable is AnimatedMovieDrawable
                    AppLog.info(
                        "[NETWORK_EMOJI] preview_loaded id=${item.id} type=$type animated=$animated bytes=$byteCount drawable=${decoded.drawable.javaClass.simpleName}",
                    )
                    invalidatePanel()
                }.onFailure { error ->
                    previewFailures.add(item.id)
                    AppLog.warn("[NETWORK_EMOJI] preview_failed id=${item.id} reason=${error.message ?: error.javaClass.simpleName}")
                    invalidatePanel()
                }
                pumpPreviewQueue()
            }
        }
    }

    /** 先带 Referer 请求，再无 Referer 重试；保留响应 MIME 与最终跳转地址用于识别真实文件格式。 */
    private fun readPreviewPayload(address: String, referer: String?): PreviewPayload? {
        fun fetch(ref: String?): PreviewPayload {
            require(address.startsWith("https://", ignoreCase = true)) { "只允许 HTTPS 图片地址" }
            val connection = URL(address).openConnection() as HttpURLConnection
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
            connection.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/gif,image/*,*/*;q=0.8")
            connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7")
            ref?.takeIf { it.startsWith("https://", ignoreCase = true) }?.let { connection.setRequestProperty("Referer", it) }
            try {
                val code = connection.responseCode
                if (code !in 200..299) error("HTTP $code")
                val mime = connection.contentType.orEmpty()
                if (mime.contains("text/html", ignoreCase = true)) error("图片源返回了网页而不是图片")
                val finalUrl = connection.url.toString()
                val bytes = connection.inputStream.use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_PREVIEW_BYTES) error("图片超过大小限制")
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                if (bytes.isEmpty()) error("图片内容为空")
                return PreviewPayload(bytes, mime, finalUrl)
            } finally {
                connection.disconnect()
            }
        }
        return runCatching { fetch(referer) }.getOrNull()
            ?: runCatching { fetch(null) }.getOrNull()
    }

    /** 以文件头为第一依据，MIME/最终 URL/网页声明只作兜底，避免 CDN 无扩展名时把动图当静图。 */
    private fun detectPreviewType(bytes: ByteArray, mime: String, finalUrl: String, declared: String): String {
        if (bytes.size >= 6) {
            val header = String(bytes, 0, 6, Charsets.US_ASCII)
            if (header == "GIF87a" || header == "GIF89a") return "gif"
        }
        if (bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP") return "webp"
        if (bytes.size >= 8 && bytes[0] == 0x89.toByte() && String(bytes, 1, 3, Charsets.US_ASCII) == "PNG") {
            if (containsApngControlChunk(bytes)) return "apng"
            return "png"
        }
        val content = mime.substringBefore(';').trim().lowercase()
        when {
            content == "image/gif" -> return "gif"
            content == "image/webp" -> return "webp"
            content == "image/apng" -> return "apng"
            content == "image/png" -> return "png"
            content == "image/jpeg" || content == "image/jpg" -> return "jpg"
        }
        return imageExtension(finalUrl).ifBlank { declared }
    }

    private fun containsApngControlChunk(bytes: ByteArray): Boolean {
        var offset = 8
        while (offset + 12 <= bytes.size) {
            val length = ((bytes[offset].toInt() and 0xff) shl 24) or
                ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                (bytes[offset + 3].toInt() and 0xff)
            if (length < 0 || offset.toLong() + 12L + length > bytes.size) return false
            val type = String(bytes, offset + 4, 4, Charsets.US_ASCII)
            if (type == "acTL") return true
            if (type == "IEND") return false
            offset += 12 + length
        }
        return false
    }

    private fun decodePreviewDrawable(bytes: ByteArray, type: String): DecodedPreview? {
        // Android 9+ 的 ImageDecoder 对 GIF / animated WebP 有原生逐帧解码支持。
        // 优先使用原生 AnimatedImageDrawable，避免第三方帧解码器在部分 ROM 上只停留在首帧；
        // 若系统只返回静态 Drawable，再回退到 APNG4Android。
        if (type in setOf("gif", "webp") && Build.VERSION.SDK_INT >= 28) {
            val animated = runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    val sw = info.size.width.coerceAtLeast(1)
                    val sh = info.size.height.coerceAtLeast(1)
                    val scale = min(1f, dp(120f) / maxOf(sw, sh).toFloat())
                    decoder.setTargetSize((sw * scale).roundToInt().coerceAtLeast(1), (sh * scale).roundToInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_DEFAULT
                }
            }.getOrNull()
            if (animated is AnimatedImageDrawable) return DecodedPreview(animated)
        }
        if (type in setOf("gif", "webp", "apng")) {
            val suffix = if (type == "apng") ".png" else ".$type"
            val file = runCatching { File.createTempFile("qj-network-animation-", suffix, context.cacheDir) }.getOrNull()
            if (file != null) {
                val decoded = runCatching {
                    FileOutputStream(file).use { it.write(bytes) }
                    when (type) {
                        "gif" -> GifDrawable.fromFile(file.absolutePath)
                        "webp" -> WebPDrawable.fromFile(file.absolutePath)
                        "apng" -> APNGDrawable.fromFile(file.absolutePath)
                        else -> null
                    }
                }.getOrNull()
                if (decoded != null) return DecodedPreview(decoded, file)
                file.delete()
            }
            // APNG 没有可靠的系统动画解码回退；失败时宁可不显示，也不把首帧伪装成动态表情。
            if (type == "apng") return null
            if (Build.VERSION.SDK_INT >= 28) {
                val system = runCatching {
                    ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                        val sw = info.size.width.coerceAtLeast(1)
                        val sh = info.size.height.coerceAtLeast(1)
                        val scale = min(1f, dp(120f) / maxOf(sw, sh).toFloat())
                        decoder.setTargetSize((sw * scale).roundToInt().coerceAtLeast(1), (sh * scale).roundToInt().coerceAtLeast(1))
                        decoder.allocator = ImageDecoder.ALLOCATOR_DEFAULT
                    }
                }.getOrNull()
                if (system is AnimatedImageDrawable) return DecodedPreview(system)
            }
            if (type == "gif" && bytes.size >= 6) {
                val movie = runCatching { Movie.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                if (movie != null && movie.duration() > 0) return DecodedPreview(AnimatedMovieDrawable(movie))
            }
            return null
        }
        if (Build.VERSION.SDK_INT >= 28) {
            val decoded = runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    val sw = info.size.width.coerceAtLeast(1)
                    val sh = info.size.height.coerceAtLeast(1)
                    val scale = min(1f, dp(120f) / maxOf(sw, sh).toFloat())
                    decoder.setTargetSize((sw * scale).roundToInt().coerceAtLeast(1), (sh * scale).roundToInt().coerceAtLeast(1))
                    decoder.allocator = ImageDecoder.ALLOCATOR_DEFAULT
                }
            }.getOrNull()
            if (decoded != null) return DecodedPreview(decoded)
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val target = dp(120f).roundToInt().coerceAtLeast(1)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return null
        return DecodedPreview(BitmapDrawable(resources, bitmap))
    }

    private fun releasePreview(drawable: Drawable) {
        (drawable as? Animatable)?.stop()
        (drawable as? AnimatedMovieDrawable)?.stop()
        drawable.setCallback(null)
    }

    private fun drawPreviewDrawable(canvas: Canvas, drawable: Drawable, target: RectF) {
        val sourceWidth = drawable.intrinsicWidth.takeIf { it > 0 } ?: target.width().toInt().coerceAtLeast(1)
        val sourceHeight = drawable.intrinsicHeight.takeIf { it > 0 } ?: target.height().toInt().coerceAtLeast(1)
        val scale = min(target.width() / sourceWidth, target.height() / sourceHeight)
        val drawWidth = sourceWidth * scale
        val drawHeight = sourceHeight * scale
        val left = (target.centerX() - drawWidth / 2f).roundToInt()
        val top = (target.centerY() - drawHeight / 2f).roundToInt()
        // FrameAnimationDrawable 会在 setBounds() 中设置解码采样尺寸；每次 draw 后恢复空 bounds
        // 会反复触发采样尺寸重建/解码器重启，表现为动图停在首帧或完全不动。
        // 目标 bounds 在后续帧绘制时会重新计算，因此保持最新目标矩形即可。
        drawable.setBounds(left, top, (left + drawWidth).roundToInt(), (top + drawHeight).roundToInt())
        drawable.draw(canvas)
    }

    private fun downloadOriginal(item: ImageResult) {
        val sequence = requestSequence.get()
        actions.toast("发送中…")

        originalFileCache[item.url]?.takeIf { it.isFile && it.length() > 0L }?.let { cached ->
            actions.commitImage(cached.absolutePath)
            return
        }
        animationBackingFiles[item.id]?.takeIf { it.isFile && it.length() > 0L }?.let { preview ->
            originalFileCache[item.url] = preview
            actions.commitImage(preview.absolutePath)
            return
        }

        worker.execute {
            val result = runCatching {
                val bytes = readUrlBytes(item.url, MAX_SEND_BYTES, item.attribution)
                val imageBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, imageBounds)
                if (imageBounds.outWidth <= 0 || imageBounds.outHeight <= 0) error("下载内容不是有效图片")
                val directory = ClipboardImageProvider.imageDir(context)
                if (!directory.isDirectory && !directory.mkdirs()) error("无法创建图片目录")
                val extension = detectImageType(bytes) ?: item.filetype.takeIf { it in SUPPORTED_TYPES }
                    ?: error("无法识别图片格式")
                val file = File(directory, "qj-network-${item.id}.${extension}")
                if (!file.exists() || file.length() == 0L) {
                    FileOutputStream(file).use { it.write(bytes) }
                }
                file
            }
            mainHandler.post {
                if (sequence != requestSequence.get() || (!embedded && !isAttachedToWindow) || detached) {
                    result.getOrNull()?.delete()
                    return@post
                }
                result.onSuccess { file ->
                    originalFileCache[item.url] = file
                    actions.commitImage(file.absolutePath)
                }.onFailure { error ->
                    actions.toast("网络表情发送失败：${error.message ?: "网络错误"}")
                }
            }
        }
    }

    private fun detectImageType(bytes: ByteArray): String? = when {
        bytes.size >= 6 && (String(bytes, 0, 6, Charsets.US_ASCII) == "GIF87a" ||
            String(bytes, 0, 6, Charsets.US_ASCII) == "GIF89a") -> "gif"
        bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"
        bytes.size >= 8 && bytes[0] == 0x89.toByte() &&
            String(bytes, 1, 3, Charsets.US_ASCII) == "PNG" -> "png"
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() -> "jpg"
        else -> null
    }

    private fun readUrlBytes(address: String, maxBytes: Int, referer: String? = null): ByteArray {
        require(address.startsWith("https://", ignoreCase = true)) { "只允许 HTTPS 图片地址" }
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
        connection.setRequestProperty("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
        connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7")
        referer?.takeIf { it.startsWith("https://", ignoreCase = true) }?.let {
            connection.setRequestProperty("Referer", it)
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("HTTP $code")
            connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > maxBytes) error("图片超过大小限制")
                    output.write(buffer, 0, count)
                }
                return output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    fun handleInternalKey(key: Key): Boolean {
        if (key is Key.Enter) {
            search()
            return true
        }
        return false
    }

    fun handleInternalEditShortcut(action: KeyboardView.EditShortcut): Boolean {
        val start = Selection.getSelectionStart(queryText).takeIf { it >= 0 } ?: queryText.length
        val end = Selection.getSelectionEnd(queryText).takeIf { it >= 0 } ?: start
        val from = minOf(start, end)
        val to = maxOf(start, end)
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        when (action) {
            KeyboardView.EditShortcut.SELECT_ALL -> Selection.setSelection(queryText, 0, queryText.length)
            KeyboardView.EditShortcut.COPY -> {
                if (from == to) return true
                clipboard?.setPrimaryClip(ClipData.newPlainText("网络表情搜索词", queryText.subSequence(from, to)))
            }
            KeyboardView.EditShortcut.CUT -> {
                if (from == to) return true
                clipboard?.setPrimaryClip(ClipData.newPlainText("网络表情搜索词", queryText.subSequence(from, to)))
                queryText.delete(from, to)
                Selection.setSelection(queryText, from)
                queryChanged()
            }
            KeyboardView.EditShortcut.PASTE -> {
                val value = runCatching {
                    clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                }.getOrNull().orEmpty()
                if (value.isNotEmpty()) connection.commitText(value, 1)
            }
        }
        invalidatePanel()
        return true
    }

    override fun onKey(keyCode: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> connection.deleteSurroundingText(1, 0)
            KeyEvent.KEYCODE_ENTER -> search()
        }
    }

    override fun onBack() = actions.openPanel(PanelKind.EMOJI)

    override fun onTap(x: Float, y: Float) {
        when {
            resultsBounds.contains(x, y) -> {
                val columns = 4
                val cellWidth = resultsBounds.width() / columns
                val cellHeight = dp(CELL_HEIGHT_DP)
                if (cellWidth <= 0f || cellHeight <= 0f) return
                val row = ((y - resultsBounds.top + resultScroll.offset) / cellHeight).toInt()
                val column = ((x - resultsBounds.left) / cellWidth).toInt()
                val index = row * columns + column
                resultItems.getOrNull(index)?.let(::downloadOriginal)
            }
        }
    }

    /** 供 Emoji 宿主面板释放嵌入式搜索器；可重复调用。 */
    fun dispose() {
        if (detached) return
        detached = true
        requestSequence.incrementAndGet()
        worker.shutdownNow()
        drawableCache.evictAll()
    }

    override fun onDetachedFromWindow() {
        dispose()
        super.onDetachedFromWindow()
    }

    companion object {
        private val ANIMATED_TYPES = setOf("gif", "webp", "apng")
        private const val PANEL_HEIGHT_DP = 250f
        private const val CELL_HEIGHT_DP = 88f
        private const val MAX_RESULTS = 24
        private const val PREVIEW_PARALLEL = 3
        private const val MAX_PREVIEW_BYTES = 2 * 1024 * 1024
        private const val MAX_SEARCH_PAGE_BYTES = 3 * 1024 * 1024
        private const val MAX_ORIGINAL_BYTES = 20 * 1024 * 1024
        private const val MAX_SEND_BYTES = 4 * 1024 * 1024
        private const val CONNECT_TIMEOUT_MS = 6_000
        private const val READ_TIMEOUT_MS = 10_000
        private val SUPPORTED_TYPES = setOf("jpg", "jpeg", "png", "apng", "gif", "webp")
        private val IMAGE_TAG_REGEX = Regex("""<img\b[^>]*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val ATTRIBUTE_REGEX = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
        // 兼容 "murl":"..." 与 murl&quot;:&quot;...
        private val MURL_REGEX = Regex(
            """(?:["']|&quot;)murl(?:["']|&quot;)\s*:\s*(?:["']|&quot;)([^"'&]+)(?:["']|&quot;)""",
            RegexOption.IGNORE_CASE,
        )
        // Bing 结果链里常见的 mediaurl=
        private val MEDIAURL_REGEX = Regex(
            """mediaurl=([^&"'<>\s]+)""",
            RegexOption.IGNORE_CASE,
        )
        private val ANIMATED_URL_REGEX = Regex(
            """https?:\\?/\\?/[^"'\s<>]+?\.(?:gif|webp|apng)(?:\?[^"'\s<>]*)?""",
            RegexOption.IGNORE_CASE,
        )
    }

/** 轻量 GIF 播放器：不把 GIF 首帧误当成静态 Bitmap；通过 Drawable.Callback 请求下一帧。 */
private class AnimatedMovieDrawable(private val movie: Movie) : Drawable(), Runnable {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)

    override fun getIntrinsicWidth(): Int = movie.width().coerceAtLeast(1)
    override fun getIntrinsicHeight(): Int = movie.height().coerceAtLeast(1)
    private var startedAt = 0L
    private var running = false

    fun start() {
        if (running) return
        running = true
        startedAt = SystemClock.uptimeMillis()
        scheduleSelf(this, SystemClock.uptimeMillis() + FRAME_DELAY_MS)
        invalidateSelf()
    }

    fun stop() {
        running = false
        unscheduleSelf(this)
    }

    override fun run() { if (running) invalidateSelf() }

    override fun draw(canvas: Canvas) {
        if (!running) start()
        val duration = movie.duration().coerceAtLeast(1)
        movie.setTime(((SystemClock.uptimeMillis() - startedAt) % duration).toInt())
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val save = canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        canvas.scale(b.width() / movie.width().toFloat(), b.height() / movie.height().toFloat())
        movie.draw(canvas, 0f, 0f, paint)
        canvas.restoreToCount(save)
        if (running) scheduleSelf(this, SystemClock.uptimeMillis() + FRAME_DELAY_MS)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Android")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

    private companion object { const val FRAME_DELAY_MS = 33L }
}

}
