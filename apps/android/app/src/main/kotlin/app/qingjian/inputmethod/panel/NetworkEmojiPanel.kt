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
    private val queryText = SpannableStringBuilder(initialQuery?.trim()?.takeIf { it.isNotEmpty() } ?: RANDOM_QUERIES.random())
    private val searchBounds = RectF()
    private val searchButtonBounds = RectF()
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
        val searchTop = headerHeight + dp(5f)
        searchBounds.set(margin, searchTop, w - margin, searchTop + dp(38f))
        searchButtonBounds.set(searchBounds.right - dp(48f), searchBounds.top, searchBounds.right, searchBounds.bottom)
        resultsBounds.set(margin, searchBounds.bottom + dp(5f), w - margin, h - dp(22f))
        resultScroll.reset()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawHeader(canvas, null)
        ink.text(canvas, "网络表情", 14f, palette.text, width / 2f, headerHeight * 0.62f, bold = true)

        ink.round(canvas, searchBounds, 10f, palette.surface)
        ink.textStart(
            canvas,
            queryText.toString().ifBlank { "输入关键词搜索网络表情" },
            12f,
            if (queryText.isEmpty()) palette.gloss else palette.text,
            searchBounds.left + dp(10f),
            searchBounds.centerY() + dp(4f),
            searchButtonBounds.left - dp(6f),
        )
        ink.round(canvas, searchButtonBounds, 9f, palette.keyShadow)
        val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.text
            style = Paint.Style.STROKE
            strokeWidth = dp(1.6f)
            strokeCap = Paint.Cap.ROUND
        }
        app.qingjian.inputmethod.panel.base.PanelIcons.draw(
            canvas,
            app.qingjian.inputmethod.panel.base.PanelIcons.Icon.SEARCH,
            searchButtonBounds.centerX(),
            searchButtonBounds.centerY(),
            dp(20f),
            iconPaint,
        )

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

    /** Enter 或搜索按钮执行网络请求；打开分类时 init 已自动加载一组结果。 */
    fun search() {
        val term = queryText.toString().trim().take(120).ifBlank { "emoji sticker" }
        val sequence = requestSequence.incrementAndGet()
        status = "正在搜索：$term"
        sourceAttribution = ""
        resultItems.clear()
        resultScroll.reset()
        invalidate()
        worker.execute {
            val initial = runCatching { fetchResults(term) }.getOrElse { emptyList() }
            val usedFallback = initial.isEmpty() && term == DEFAULT_QUERY
            val found = if (usedFallback) runCatching { fetchResults("emoji sticker") }.getOrElse { emptyList() } else initial
            mainHandler.post {
                if (sequence != requestSequence.get() || detached) return@post
                resultItems.clear()
                resultItems.addAll(found)
                status = when {
                    found.isEmpty() -> "没有找到结果，试试其他关键词"
                    usedFallback -> "中文关键词暂无结果，显示通用 Emoji 图片"
                    else -> "找到 ${found.size} 张开放授权图片"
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

    private fun readUrlBytes(address: String, maxBytes: Int): ByteArray {
        require(address.startsWith("https://")) { "只允许 HTTPS 图片地址" }
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", "Qingjian-InputMethod/1.0")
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
            searchButtonBounds.contains(x, y) -> search()
            searchBounds.contains(x, y) -> {
                Selection.setSelection(queryText, queryText.length)
                requestFocus()
                onKeyboardRequested()
                invalidate()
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
