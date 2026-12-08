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
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.editor.FloatingEditor
import app.qingjian.inputmethod.theme.Palette
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 网络表情页：以 Openverse 的开放授权图片为来源。搜索页本身浮在键盘上方，
 * 输入仍走当前青简键盘；图片无卡片底色，点选时下载原始文件并交给既有图片发送链路。
 */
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
    @Volatile private var detached = false
    private var status = "正在搜索网络表情…"
    private var sourceAttribution = ""

    override val enterLabel: String get() = "搜索"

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
        // 网络表情分类不再显示搜索框，结果网格直接从面板标题下方开始。
        resultsBounds.set(margin, headerHeight + dp(5f), w - margin, h - dp(22f))
        resultScroll.reset()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawHeader(canvas, null)
        ink.text(canvas, "网络表情", 14f, palette.text, width / 2f, headerHeight * 0.62f, bold = true)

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

        val footer = if (sourceAttribution.isNotBlank()) "$status · $sourceAttribution" else status
        ink.textStart(canvas, footer, 9f, palette.gloss, dp(12f), height - dp(6f), width - dp(12f))
    }

    private fun queryChanged() {
        sourceAttribution = ""
        invalidate()
    }

    /** 根据候选词映射为可检索的表情语义；空查询时自动加载一组热门反应图。 */
    private fun resolveSearchTerm(): String {
        val raw = queryText.toString().trim().take(120)
        if (raw.isBlank()) return RANDOM_QUERIES.random()
        val lower = raw.lowercase()
        val hasChinese = raw.any { it.code in 0x3400..0x9FFF }
        if (!hasChinese) return raw
        return when {
            listOf("哈哈", "笑", "微笑", "笑死", "开心", "好笑").any(lower::contains) -> "laughing funny reaction meme"
            listOf("打你", "生气", "愤怒", "气死", "讨厌").any(lower::contains) -> "angry funny reaction meme"
            listOf("无语", "尴尬", "服了", "沉默").any(lower::contains) -> "speechless awkward reaction meme"
            listOf("啊", "震惊", "惊讶", "不会吧").any(lower::contains) -> "surprised shocked reaction meme"
            listOf("想你", "爱你", "喜欢", "抱抱").any(lower::contains) -> "cute love hug reaction sticker"
            listOf("哭", "难过", "伤心", "委屈").any(lower::contains) -> "crying sad reaction meme"
            listOf("谢谢", "感谢").any(lower::contains) -> "thank you cute reaction sticker"
            else -> "funny reaction meme"
        }
    }

    /** 打开网络表情入口时自动检索；不再要求用户手动输入关键词。 */
    fun search() {
        val term = resolveSearchTerm()
        val sequence = requestSequence.incrementAndGet()
        status = "正在搜索：$term"
        sourceAttribution = ""
        resultItems.clear()
        resultScroll.reset()
        invalidate()
        worker.execute {
            // 官方 API 并行检索；不抓取搜索引擎/图库网页，也不做后台预加载。
            val openverse = runCatching { fetchResults(term) }.getOrElse { emptyList() }
            val commons = runCatching { fetchWikimediaResults(term) }.getOrElse { emptyList() }
            val merged = (openverse + commons)
                .distinctBy { it.url.substringBefore('?').lowercase() }
                .take(MAX_RESULTS)
            val usedFallback = merged.isEmpty() && term == DEFAULT_QUERY
            val found = if (usedFallback) {
                val fallbackOpenverse = runCatching { fetchResults("emoji sticker") }.getOrElse { emptyList() }
                val fallbackCommons = runCatching { fetchWikimediaResults("emoji sticker") }.getOrElse { emptyList() }
                (fallbackOpenverse + fallbackCommons)
                    .distinctBy { it.url.substringBefore('?').lowercase() }
                    .take(MAX_RESULTS)
            } else merged
            mainHandler.post {
                if (sequence != requestSequence.get() || detached) return@post
                resultItems.clear()
                resultItems.addAll(found)
                status = when {
                    found.isEmpty() -> "没有找到结果，试试其他关键词"
                    usedFallback -> "中文关键词暂无结果，显示通用表情图片"
                    else -> "找到 ${found.size} 张开放授权图片（Openverse / Commons）"
                }
                resultScroll.reset()
                invalidate()
                found.forEach { item -> loadPreview(item, sequence) }
            }
        }
    }

    private fun fetchResults(term: String): List<ImageResult> {
        val encoded = URLEncoder.encode(term, Charsets.UTF_8.name())
        val endpoint = "https://api.openverse.org/v1/images/?q=$encoded&page_size=20&mature=false&filter_dead=true"
        val json = JSONObject(String(readUrlBytes(endpoint, 2 * 1024 * 1024), Charsets.UTF_8))
        val array = json.optJSONArray("results") ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val url = item.optString("url")
                val thumbnail = item.optString("thumbnail")
                if (!url.startsWith("https://")) continue
                val type = item.optString("filetype").lowercase()
                if (type !in SUPPORTED_TYPES) continue
                add(
                    ImageResult(
                        id = item.optString("id").ifBlank { url },
                        title = item.optString("title"),
                        url = url,
                        thumbnail = thumbnail,
                        creator = item.optString("creator"),
                        license = item.optString("license"),
                        attribution = item.optString("attribution"),
                        filetype = type,
                        filesize = item.optLong("filesize", -1L),
                    ),
                )
                if (size >= MAX_RESULTS) break
            }
        }
    }

    /**
     * Wikimedia Commons 官方 MediaWiki API 适配器。
     * 只调用公开 API，不抓取网页；只接收可识别的 CC/公有领域许可结果。
     */
    private fun fetchWikimediaResults(term: String): List<ImageResult> {
        val params = listOf(
            "action=query",
            "generator=search",
            "gsrnamespace=6",
            "gsrlimit=20",
            "gsrsearch=" + URLEncoder.encode("filetype:bitmap $term", Charsets.UTF_8.name()),
            "prop=imageinfo",
            "iiprop=url|extmetadata",
            "iiurlwidth=320",
            "format=json",
            "formatversion=2",
        ).joinToString("&")
        val endpoint = "https://commons.wikimedia.org/w/api.php?$params"
        val json = JSONObject(String(readUrlBytes(endpoint, 2 * 1024 * 1024, isWikimediaApi = true), Charsets.UTF_8))
        val pages = json.optJSONObject("query")?.optJSONArray("pages") ?: return emptyList()
        return buildList {
            for (index in 0 until pages.length()) {
                val page = pages.optJSONObject(index) ?: continue
                val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                val metadata = info.optJSONObject("extmetadata") ?: JSONObject()
                fun metadataValue(key: String): String =
                    metadata.optJSONObject(key)?.optString("value").orEmpty()
                        .replace(Regex("<[^>]*>"), " ")
                        .replace("&amp;", "&")
                        .replace("&quot;", "\"")
                        .trim()
                val license = metadataValue("LicenseShortName")
                val licenseLower = license.lowercase()
                val isReusable = licenseLower.contains("cc0") ||
                    licenseLower.contains("public domain") ||
                    licenseLower.contains("cc by") ||
                    licenseLower.contains("cc-by")
                if (!isReusable) continue
                val url = info.optString("url")
                val thumbnail = info.optString("thumburl").ifBlank { url }
                if (!url.startsWith("https://") || !thumbnail.startsWith("https://")) continue
                val mime = info.optString("mime").lowercase()
                val type = when (mime) {
                    "image/jpeg" -> "jpg"
                    "image/png" -> "png"
                    "image/gif" -> "gif"
                    "image/webp" -> "webp"
                    else -> continue
                }
                val title = page.optString("title").removePrefix("File:")
                val creator = metadataValue("Artist").ifBlank { "Wikimedia Commons 作者" }
                val attribution = "$title · $creator · $license"
                add(
                    ImageResult(
                        id = "commons:${page.optLong("pageid")}",
                        title = title,
                        url = url,
                        thumbnail = thumbnail,
                        creator = creator,
                        license = license,
                        attribution = attribution,
                        filetype = type,
                        filesize = -1L,
                    ),
                )
                if (size >= MAX_RESULTS) break
            }
        }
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
        sourceAttribution = item.attribution.ifBlank {
            "${item.title.ifBlank { "网络表情" }} · ${item.creator.ifBlank { "Openverse" }} · ${item.license.uppercase()}"
        }
        status = "正在下载原图…"
        invalidate()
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
                    status = "原图已下载，正在发送"
                    invalidate()
                    actions.commitImage(file.absolutePath)
                }.onFailure { error ->
                    status = "原图下载失败：${error.message ?: "网络错误"}"
                    invalidate()
                }
            }
        }
    }

    private fun readUrlBytes(address: String, maxBytes: Int, isWikimediaApi: Boolean = false): ByteArray {
        require(address.startsWith("https://")) { "只允许 HTTPS 图片地址" }
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty(
            "User-Agent",
            if (isWikimediaApi) "Qingjian-InputMethod/1.0 (https://github.com/angelabela/qingjian-enhanced)"
            else "Qingjian-InputMethod/1.0",
        )
        connection.setRequestProperty("Accept", "image/*,application/json")
        try {
            val code = connection.responseCode
            if (code !in 200..299) error("HTTP $code")
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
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
        requestSequence.incrementAndGet()
        worker.shutdownNow()
        bitmapCache.evictAll()
        super.onDetachedFromWindow()
    }

    companion object {
        private val RANDOM_QUERIES = listOf(
            "funny reaction meme",
            "laughing face sticker",
            "cute smile emoji",
            "surprised reaction sticker",
            "happy cartoon reaction",
            "funny animal meme",
        )
        private const val DEFAULT_QUERY = "emoji sticker"
        private const val PANEL_HEIGHT_DP = 250f
        private const val CELL_HEIGHT_DP = 88f
        private const val MAX_RESULTS = 20
        private const val MAX_PREVIEW_BYTES = 8 * 1024 * 1024
        private const val MAX_ORIGINAL_BYTES = 20 * 1024 * 1024
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val READ_TIMEOUT_MS = 15_000
        private val SUPPORTED_TYPES = setOf("jpg", "jpeg", "png", "gif", "webp")
    }
}
