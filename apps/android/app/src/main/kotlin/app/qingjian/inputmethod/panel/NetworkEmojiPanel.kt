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
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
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
        resultsBounds.set(margin, headerHeight + dp(5f), w - margin, h - dp(6f))
        resultScroll.reset()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawHeader(canvas, null)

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

    private fun queryChanged() = invalidate()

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

    /** 面板入口只负责刷新当前图片网格；未经授权的网页抓取不在这里执行。 */
    fun search() {
        requestSequence.incrementAndGet()
        resultItems.clear()
        resultScroll.reset()
        invalidate()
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
