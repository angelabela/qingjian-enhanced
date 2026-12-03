package app.qingjian.inputmethod.candidates

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.Collections
import java.util.IdentityHashMap
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieDrawable
import com.squareup.gifencoder.GifEncoder
import com.squareup.gifencoder.ImageOptions
import kotlin.math.roundToInt

/**
 * APK 内离线 Noto Emoji 动画。缓存以候选文字为键，最多保留两个 Drawable；
 * 输入停顿 300ms 后才启动，窗口隐藏/脱离时暂停，缓存淘汰时取消动画。
 */
internal class NotoEmojiAnimations(
    private val context: Context,
    private val callback: Drawable.Callback,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var typing = false
    private var paused = false
    /** 当前长按明确请求预览的 Emoji；输入候选防抖不得暂停它。 */
    private var previewText: String? = null
    private val resumeAfterTyping = Runnable {
        typing = false
        if (!paused) {
            drawables.snapshot().values.forEach { drawable ->
                drawable.resumeAnimation()
                callback.invalidateDrawable(drawable)
            }
        }
    }
    // Lottie 的 isAnimating 在暂停态并不可靠地表示“从未启动”。用 Drawable 身份记录是否已启动，
    // 绘制帧只负责 draw，不再每帧 playAnimation()/重置 progress。
    private val startedDrawables = Collections.newSetFromMap(IdentityHashMap<LottieDrawable, Boolean>())
    private val compositions = LruCache<String, LottieComposition>(24)
    private val drawables = object : LruCache<String, LottieDrawable>(16) {
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: LottieDrawable, newValue: LottieDrawable?) {
            oldValue.cancelAnimation()
            startedDrawables.remove(oldValue)
            oldValue.callback = null
        }
    }

    fun onCandidatesChanged() {
        previewText = null
        typing = true
        handler.removeCallbacks(resumeAfterTyping)
        handler.postDelayed(resumeAfterTyping, 300L)
        drawables.snapshot().values.forEach { it.pauseAnimation() }
    }

    fun pauseAll() {
        previewText = null
        typing = false
        paused = true
        handler.removeCallbacks(resumeAfterTyping)
        drawables.snapshot().values.forEach { it.pauseAnimation() }
    }

    /** View re-attachment is an explicit resume boundary; do not retain a cancelled typing debounce. */
    fun resumeAll() {
        previewText = null
        handler.removeCallbacks(resumeAfterTyping)
        typing = false
        paused = false
        drawables.snapshot().values.forEach {
            it.resumeAnimation()
            callback.invalidateDrawable(it)
        }
    }

    /** End a long-press preview without cancelling the 300ms typing debounce or lifecycle pause. */
    fun finishLongPressPreview() {
        previewText = null
        if (!paused && !typing) {
            drawables.snapshot().values.forEach {
                it.resumeAnimation()
                callback.invalidateDrawable(it)
            }
        }
    }

    /** Long-press preview is an explicit user request; do not let the typing debounce suppress it. */
    fun resumeForLongPress(text: String? = null) {
        handler.removeCallbacks(resumeAfterTyping)
        typing = false
        paused = false
        previewText = text
        // 长按时可能尚未绘制过该 Emoji，缓存里没有 Drawable；此处必须按候选文字主动加载。
        val requested = text?.let { drawables.get(it) ?: createDrawable(it) }
        requested?.apply {
            callback = this@NotoEmojiAnimations.callback
            repeatCount = LottieDrawable.INFINITE
            speed = 1f
            if (startedDrawables.add(this)) playAnimation() else resumeAnimation()
            this@NotoEmojiAnimations.callback.invalidateDrawable(this)
        }
        drawables.snapshot().values.forEach {
            if (it !== requested) it.pauseAnimation()
        }
    }

    fun draw(canvas: Canvas, text: String, rect: RectF): Boolean {
        if (paused || (typing && text != previewText) || rect.isEmpty) return false
        val drawable = drawables.get(text) ?: createDrawable(text) ?: return false
        drawable.callback = callback
        val sourceBounds = drawable.composition?.bounds ?: return false
        val sourceWidth = sourceBounds.width().toFloat()
        val sourceHeight = sourceBounds.height().toFloat()
        if (sourceWidth <= 0f || sourceHeight <= 0f) return false

        // 等比例 contain：保留 Noto 原始画布比例，禁止把方形/竖向图案横向拉伸。
        val scale = minOf(rect.width() / sourceWidth, rect.height() / sourceHeight)
        val drawWidth = sourceWidth * scale
        val drawHeight = sourceHeight * scale
        val left = (rect.centerX() - drawWidth / 2f).roundToInt()
        val top = (rect.centerY() - drawHeight / 2f).roundToInt()
        val right = (rect.centerX() + drawWidth / 2f).roundToInt()
        val bottom = (rect.centerY() + drawHeight / 2f).roundToInt()

        canvas.save()
        canvas.clipRect(rect)
        drawable.bounds = Rect(left, top, right.coerceAtLeast(left + 1), bottom.coerceAtLeast(top + 1))
        // 首次进入可视区域时启动一次；后续帧绝不重启/归零。暂停后的实例由
        // resumeAll()/防抖结束逻辑恢复，避免每次 Canvas.draw 都重置动画进度。
        drawable.repeatCount = LottieDrawable.INFINITE
        if (startedDrawables.add(drawable)) drawable.playAnimation()
        drawable.draw(canvas)
        canvas.restore()
        return true
    }

    private fun assetKeys(text: String): List<String> {
        val codepoints = text.codePoints().toArray()
        val exact = codepoints.joinToString("_") { it.toString(16) }
        val withoutVariationSelector = codepoints.filter { it != 0xFE0F }
            .joinToString("_") { it.toString(16) }
        val legacyHyphenated = codepoints.joinToString("-") { it.toString(16) }
        return listOf(exact, withoutVariationSelector, legacyHyphenated).distinct()
    }

    /**
     * 把当前离线 Lottie 动画导出成可分享的 GIF。导出在后台线程执行；
     * GIF 采用白色底图（GIF 编码器不支持 alpha），并限制尺寸/帧数，避免大文件拖慢输入法。
     */
    fun exportGif(text: String, output: File): Boolean {
        val composition = loadComposition(text) ?: return false
        val size = 128
        val durationMs = composition.duration.coerceAtLeast(800L)
        val frameCount = ((durationMs + 79L) / 80L).toInt().coerceIn(12, 36)
        val drawable = LottieDrawable().apply {
            setComposition(composition)
            bounds = Rect(0, 0, size, size)
        }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val pixels = IntArray(size * size)
        val rgb = IntArray(size * size)
        return try {
            output.parentFile?.mkdirs()
            FileOutputStream(output).use { stream ->
                val encoder = GifEncoder(stream, size, size, 0)
                val options = ImageOptions().setDelay(80L, TimeUnit.MILLISECONDS)
                repeat(frameCount) { frame ->
                    drawable.progress = frame.toFloat() / frameCount.toFloat()
                    canvas.drawColor(Color.WHITE)
                    drawable.draw(canvas)
                    bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
                    for (index in pixels.indices) rgb[index] = pixels[index] and 0x00FFFFFF
                    encoder.addImage(rgb, size, options)
                }
                encoder.finishEncoding()
            }
            output.isFile && output.length() > 100L
        } catch (_: Exception) {
            output.delete()
            false
        } finally {
            bitmap.recycle()
            drawable.callback = null
        }
    }

    private fun loadComposition(text: String): LottieComposition? {
        for (key in assetKeys(text)) {
            var composition = compositions.get(key)
            if (composition == null) {
                composition = try {
                    context.assets.open("noto-emoji/$key.json").use { input ->
                        LottieCompositionFactory.fromJsonInputStreamSync(input, key).value
                    }
                } catch (_: Exception) {
                    null
                }
                if (composition != null) compositions.put(key, composition)
            }
            if (composition != null) return composition
        }
        return null
    }

    private fun createDrawable(text: String): LottieDrawable? {
        val parsed = loadComposition(text) ?: return null
        return LottieDrawable().apply {
            setComposition(parsed)
            repeatCount = LottieDrawable.INFINITE
            callback = this@NotoEmojiAnimations.callback
            // Start only when actually drawn, so off-screen candidates do not consume frames.
        }.also { drawables.put(text, it) }
    }
}
