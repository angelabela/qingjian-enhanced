package app.qingjian.inputmethod.panel

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Editable
import android.text.Html
import android.text.Selection
import android.text.SpannableStringBuilder
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputConnection
import android.util.LruCache
import app.qingjian.inputmethod.clipboard.ClipboardImageProvider
import app.qingjian.inputmethod.keyboard.KeyboardView
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.panel.base.PanelIcons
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
    private val onKeyboardRequested: () -> Unit = {},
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
    private val queryBounds = RectF()
    private val resultsBounds = RectF()
    private val resultItems = mutableListOf<ImageResult>()
    private val resultScroll = scrollable(horizontal = false, friction = 0.012f) { x, y ->
        resultsBounds.contains(x, y)
    }
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val worker = Executors.newFixedThreadPool(4)
    private val requestSequence = AtomicInteger()
    private val bitmapCache = object : LruCache<String, Bitmap>(12 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            if (newValue !== oldValue) oldValue.takeUnless { it.isRecycled }?.recycle()
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val searchDebounce = Runnable { if (!detached) search() }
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
        isFocusable = true
        isFocusableInTouchMode = true
        Selection.setSelection(queryText, queryText.length)
        requestFocus()
        search()
    }

    fun activateInput() {
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        Selection.setSelection(queryText, queryText.length)
        invalidate()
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
        queryBounds.set(margin, headerHeight + dp(4f), w - margin, headerHeight + dp(38f))
        resultsBounds.set(margin, headerHeight + dp(44f), w - margin, h - dp(6f))
        resultScroll.reset()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawHeader(canvas, null)
        // 搜索输入框与结果网格共处一个面板；输入、搜索和结果展示不再跳转独立结果页。
        ink.round(canvas, queryBounds, 11f, palette.surface)
        ink.icon(canvas, PanelIcons.Icon.SEARCH, queryBounds.left + dp(18f), queryBounds.centerY(), 17f, palette.gloss)
        val query = queryText.toString().ifBlank { "搜索网络表情…" }
        ink.textStart(canvas, query, 12f, if (queryText.isEmpty()) palette.gloss else palette.text,
            queryBounds.left + dp(34f), queryBounds.centerY() + dp(4f), queryBounds.width() - dp(44f))

        canvas.save()
        canvas.clipRect(resultsBounds)
        val columns = 4
        val cellWidth = resultsBounds.width() / columns
        val cellHeight = dp(CELL_HEIGHT_DP)
        resultScroll.max = (resultItems.size * 1f / columns * cellHeight - resultsBounds.height()).coerceAtLeast(0f)
        resultItems.forEachIndexed { index, item ->
            val row = index / columns
            val column = index % columns
            val cellLeft = resultsBounds.left + column * cellWidth
            val cellTop = resultsBounds.top + row * cellHeight - resultScroll.offset
            val image = RectF(
                cellLeft + dp(4f), cellTop + dp(2f),
                cellLeft + cellWidth - dp(4f), cellTop + dp(64f),
            )
            val bitmap = bitmapCache.get(item.id)
            if (bitmap != null && !bitmap.isRecycled) {
                val scale = min(image.width() / bitmap.width, image.height() / bitmap.height)
                val drawW = bitmap.width * scale
                val drawH = bitmap.height * scale
                val target = RectF(
                    image.centerX() - drawW / 2f,
                    image.centerY() - drawH / 2f,
                    image.centerX() + drawW / 2f,
                    image.centerY() + drawH / 2f,
                )
                canvas.drawBitmap(bitmap, null, target, imagePaint)
            } else {
                ink.text(canvas, "…", 18f, palette.gloss, image.centerX(), image.centerY() + dp(5f))
            }
            val creator = item.creator.ifBlank { item.license.uppercase() }
            ink.text(canvas, creator, 9f, palette.gloss,
                cellLeft + cellWidth / 2f, cellTop + dp(80f), maxWidth = cellWidth - dp(6f))
        }
        canvas.restore()

    }

    private fun queryChanged() {
        invalidate()
        mainHandler.removeCallbacks(searchDebounce)
        // 输入时在当前面板内自动刷新；回车仍可立即搜索。
        mainHandler.postDelayed(searchDebounce, SEARCH_DEBOUNCE_MS)
    }

    /** 按用户配置的网址模板搜索；只在用户打开网络表情面板时请求。 */
    fun search() {
        mainHandler.removeCallbacks(searchDebounce)
        val sequence = requestSequence.incrementAndGet()
        resultItems.clear()
        resultScroll.reset()
        bitmapCache.evictAll()
        invalidate()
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
                    resultItems.forEach { loadPreview(it, sequence) }
                    invalidate()
                    if (items.isEmpty()) actions.toast("没有识别到图片，请检查网址模板或网站是否允许访问")
                }.onFailure { error ->
                    actions.toast("网络表情获取失败：" + (error.message ?: "网络错误"))
                }
            }
        }
    }

    /** 模板可用 {query} 或 {keyword}；不带占位符时自动追加 q= 参数。 */
    private fun buildSearchUrl(template: String, term: String): String {
        val encoded = URLEncoder.encode(term, "UTF-8")
        val expanded = when {
            template.contains("{query}") -> template.replace("{query}", encoded)
            template.contains("{keyword}") -> template.replace("{keyword}", encoded)
            template.endsWith("?") || template.endsWith("&") -> template + "q=" + encoded
            template.contains("?") -> template + "&q=" + encoded
            else -> template + "?q=" + encoded
        }
        val parsed = URL(expanded)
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
        connection.setRequestProperty("User-Agent", "Qingjian-InputMethod/1.0")
        connection.setRequestProperty("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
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
        val elements = doc.select("img, source, meta[property=og:image], meta[name=twitter:image]")
            .toMutableList()
        if (hasSignature) elements.sortByDescending { adaptiveImageScore(it, signature) }

        val found = LinkedHashMap<String, ImageResult>()
        var learned: Element? = null
        for (element in elements) {
            val candidates = buildList {
                listOf("data-objurl", "data-original", "data-src", "data-lazy-src",
                    "data-thumburl", "data-image", "src", "content").forEach { key ->
                    element.attr(key).takeIf { it.isNotBlank() }?.let(::add)
                }
                element.attr("srcset").takeIf { it.isNotBlank() }?.let { srcset ->
                    addAll(srcset.split(',').map { it.trim().substringBefore(' ') }
                        .filter { it.isNotBlank() })
                }
                element.attr("data-srcset").takeIf { it.isNotBlank() }?.let { srcset ->
                    addAll(srcset.split(',').map { it.trim().substringBefore(' ') }
                        .filter { it.isNotBlank() })
                }
            }
            val title = element.attr("alt").ifBlank { element.attr("title") }
                .ifBlank { element.parent()?.text()?.take(80).orEmpty() }
                .ifBlank { "动态表情" }
            for (raw in candidates) {
                val decoded = raw.replace("\\/", "/").replace("&amp;", "&").trim()
                val resolved = runCatching { URL(URL(pageUrl), decoded).toString() }.getOrNull() ?: continue
                if (!resolved.startsWith("https://", ignoreCase = true)) continue
                val extension = runCatching { URL(resolved).path.substringAfterLast('.', "").lowercase() }
                    .getOrDefault("").takeIf { it in SUPPORTED_TYPES } ?: "jpg"
                val id = resolved.hashCode().toUInt().toString(16)
                found.putIfAbsent(resolved, ImageResult(
                    id, title, resolved, resolved, "网络表情", "自定义网址", pageUrl, extension, 0L,
                ))
                if (learned == null) learned = element
            }
        }

        // JSON image-search APIs commonly embed the original URL as murl (Bing and several mirrors).
        MURL_REGEX.findAll(document).forEach { match ->
            val decoded = match.groupValues.getOrNull(1).orEmpty()
                .replace("\\/", "/").replace("&amp;", "&")
            val resolved = runCatching { URL(URL(pageUrl), decoded).toString() }.getOrNull() ?: return@forEach
            if (!resolved.startsWith("https://", ignoreCase = true)) return@forEach
            val extension = runCatching { URL(resolved).path.substringAfterLast('.', "").lowercase() }
                .getOrDefault("").takeIf { it in SUPPORTED_TYPES } ?: "jpg"
            val id = resolved.hashCode().toUInt().toString(16)
            found.putIfAbsent(resolved, ImageResult(
                id, "动态表情", resolved, resolved, "网络表情", "自定义网址", pageUrl, extension, 0L,
            ))
        }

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
        return found.values.take(MAX_RESULTS)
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

    private fun loadPreview(item: ImageResult, sequence: Int) {
        worker.execute {
            // Prefer the original source image for the visible result; fall back to the provider thumbnail only when it is too large or unavailable.
            val bytes = runCatching { readUrlBytes(item.url, MAX_PREVIEW_BYTES) }.getOrNull()
                ?: item.thumbnail.takeIf { it.startsWith("https://") }?.let { thumbnail ->
                    runCatching { readUrlBytes(thumbnail, MAX_PREVIEW_BYTES) }.getOrNull()
                }
            val bitmap = bytes?.let(::decodePreview)
            if (bitmap == null) return@execute
            mainHandler.post {
                if (sequence != requestSequence.get() || detached) {
                    bitmap.recycle()
                    return@post
                }
                bitmapCache.put(item.id, bitmap)
                invalidate()
            }
        }
    }

    private fun decodePreview(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val target = dp(120f).roundToInt().coerceAtLeast(1)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    }

    private fun downloadOriginal(item: ImageResult) {
        val sequence = requestSequence.get()
        worker.execute {
            val result = runCatching {
                val bytes = readUrlBytes(item.url, MAX_ORIGINAL_BYTES)
                val imageBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, imageBounds)
                if (imageBounds.outWidth <= 0 || imageBounds.outHeight <= 0) error("下载内容不是有效图片")
                val directory = ClipboardImageProvider.imageDir(context)
                if (!directory.isDirectory && !directory.mkdirs()) error("无法创建图片目录")
                val cleanupBefore = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
                directory.listFiles()?.filter {
                    it.name.startsWith("qj-network-") && it.lastModified() < cleanupBefore
                }?.forEach { it.delete() }
                val extension = item.filetype.takeIf { it in SUPPORTED_TYPES } ?: "jpg"
                val file = File(directory, "qj-network-${System.currentTimeMillis()}.${extension}")
                FileOutputStream(file).use { it.write(bytes) }
                file
            }
            mainHandler.post {
                if (sequence != requestSequence.get() || !isAttachedToWindow) {
                    result.getOrNull()?.delete()
                    return@post
                }
                result.onSuccess { file ->
                    actions.commitImage(file.absolutePath)
                }.onFailure { error ->
                    actions.toast("网络表情下载失败：${error.message ?: "网络错误"}")
                }
            }
        }
    }

    private fun readUrlBytes(address: String, maxBytes: Int): ByteArray {
        require(address.startsWith("https://")) { "只允许 HTTPS 图片地址" }
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Qingjian-InputMethod/1.0")
        connection.setRequestProperty("Accept", "image/*")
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
        invalidate()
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
            queryBounds.contains(x, y) -> {
                activateInput()
                onKeyboardRequested()
            }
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

    override fun onDetachedFromWindow() {
        detached = true
        mainHandler.removeCallbacks(searchDebounce)
        requestSequence.incrementAndGet()
        worker.shutdownNow()
        bitmapCache.evictAll()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val PANEL_HEIGHT_DP = 250f
        private const val CELL_HEIGHT_DP = 88f
        private const val SEARCH_DEBOUNCE_MS = 450L
        private const val MAX_RESULTS = 20
        private const val MAX_PREVIEW_BYTES = 8 * 1024 * 1024
        private const val MAX_SEARCH_PAGE_BYTES = 3 * 1024 * 1024
        private const val MAX_ORIGINAL_BYTES = 20 * 1024 * 1024
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 15_000
        private val SUPPORTED_TYPES = setOf("jpg", "jpeg", "png", "gif", "webp")
        private val IMAGE_TAG_REGEX = Regex("""<img\b[^>]*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val ATTRIBUTE_REGEX = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""")
        private val MURL_REGEX = Regex("""["']murl["']\s*:\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    }
}
