package app.qingjian.inputmethod.candidates

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Paint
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
import com.bumptech.glide.gifencoder.AnimatedGifEncoder
import android.graphics.PorterDuff
import kotlin.math.roundToInt

/**
 * APK 内离线 Noto Emoji 动画。缓存以候选文字为键，最多保留两个 Drawable；
 * 输入停顿 300ms 后才启动，窗口隐藏/脱离时暂停，缓存淘汰时取消动画。
 */
internal class NotoEmojiAnimations(
    private val context: Context,
    private val callback: Drawable.Callback?,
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
                callback?.invalidateDrawable(drawable)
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
            callback?.invalidateDrawable(it)
        }
    }

    /** End a long-press preview without cancelling the 300ms typing debounce or lifecycle pause. */
    fun finishLongPressPreview() {
        previewText = null
        if (!paused && !typing) {
            drawables.snapshot().values.forEach {
                it.resumeAnimation()
                callback?.invalidateDrawable(it)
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
            this@NotoEmojiAnimations.callback?.invalidateDrawable(this)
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

    /**
     * Mirrors the currently active Lottie frame without changing its progress.
     * The mask is applied after restoring the mirror transform, so it always fades
     * from the icon edge to transparent toward the fixed bottom of the candidate strip.
     */
    fun drawReflection(canvas: Canvas, text: String, rect: RectF, clipBottom: Float): Boolean {
        if (paused || (typing && text != previewText) || rect.isEmpty) return false
        val drawable = drawables.get(text) ?: return false
        val sourceBounds = drawable.composition?.bounds ?: return false
        val sourceWidth = sourceBounds.width().toFloat()
        val sourceHeight = sourceBounds.height().toFloat()
        if (sourceWidth <= 0f || sourceHeight <= 0f) return false

        val scale = minOf(rect.width() / sourceWidth, rect.height() / sourceHeight)
        val drawWidth = sourceWidth * scale
        val drawHeight = sourceHeight * scale
        val left = (rect.centerX() - drawWidth / 2f).roundToInt()
        val top = (rect.centerY() - drawHeight / 2f).roundToInt()
        val right = (rect.centerX() + drawWidth / 2f).roundToInt()
        val bottom = (rect.centerY() + drawHeight / 2f).roundToInt()
        val drawBounds = Rect(left, top, right.coerceAtLeast(left + 1), bottom.coerceAtLeast(top + 1))
        val axis = drawBounds.bottom.toFloat() + 0.35f
        val available = (clipBottom - axis).coerceAtLeast(0f)
        if (available <= 1f) return false
        val reflectionExtent = drawHeight + 1f
        val reflectionHeight = minOf(reflectionExtent * 0.8f, available)
        if (reflectionHeight <= 1f) return false
        val reflectionBottom = axis + reflectionHeight
        val layerBounds = RectF(rect.left, axis, rect.right, reflectionBottom)

        drawable.bounds = drawBounds
        val layer = canvas.saveLayer(layerBounds, null)
        canvas.clipRect(layerBounds)
        val transform = canvas.save()
        canvas.scale(1f, -reflectionHeight / drawHeight, rect.centerX(), axis)
        drawable.draw(canvas)
        canvas.restoreToCount(transform)

        val mask = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(
                0f, axis, 0f, reflectionBottom,
                intArrayOf(0x72000000, 0x00000000),
                floatArrayOf(0f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
            xfermode = android.graphics.PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        canvas.drawRect(layerBounds, mask)
        canvas.restoreToCount(layer)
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
     * Export the bundled Lottie animation as a transparent 256px GIF.
     * GIF transparency is binary; an ordered alpha threshold matrix preserves
     * partial edge coverage as a stable fine pattern instead of adding a white matte.
     */
    fun exportGif(text: String, output: File): Boolean {
        val composition = loadComposition(text) ?: return false
        val size = 256
        val durationMs = composition.duration.coerceAtLeast(800f)
        // 40ms/frame ≈ 25fps，明显减少原 80ms/12.5fps 的跳帧；按原动画时长采样。
        val frameCount = kotlin.math.ceil(durationMs / 40f).toInt().coerceIn(18, 120)
        // 帧数达到上限时允许帧间隔随动画总时长增长，避免 100ms 上限截短长动画。
        val frameDelayMs = (durationMs / frameCount).roundToInt().coerceAtLeast(40)
        val drawable = LottieDrawable().apply {
            setComposition(composition)
            bounds = Rect(0, 0, size, size)
        }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val pixels = IntArray(size * size)
        val bayer4 = intArrayOf(
            0, 8, 2, 10,
            12, 4, 14, 6,
            3, 11, 1, 9,
            15, 7, 13, 5,
        )
        return try {
            output.parentFile?.mkdirs()
            FileOutputStream(output).use { stream ->
                val encoder = AnimatedGifEncoder()
                encoder.setSize(size, size)
                encoder.setRepeat(0)
                // AnimatedGifEncoder.setDelay() 接收毫秒，并在内部转换为 1/100 秒；这里不能提前除以 10。
                encoder.setDelay(frameDelayMs)
                // GIF 只有单色透明索引；显式设置透明键，避免编码器把 alpha=0 像素量化成可见底色。
                encoder.setTransparent(Color.TRANSPARENT)
                encoder.setDispose(2)
                check(encoder.start(stream)) { "GIF encoder could not start" }
                repeat(frameCount) { frame ->
                    drawable.progress = frame.toFloat() / frameCount.toFloat()
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    drawable.draw(canvas)
                    bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
                    for (index in pixels.indices) {
                        val pixel = pixels[index]
                        val alpha = pixel ushr 24
                        val x = index % size
                        val y = index / size
                        val threshold = 16 + bayer4[(y and 3) * 4 + (x and 3)] * 14
                        pixels[index] = if (alpha >= threshold) {
                            pixel or (0xFF shl 24)
                        } else {
                            Color.TRANSPARENT
                        }
                    }
                    bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
                    check(encoder.addFrame(bitmap)) { "GIF frame encoding failed at $frame" }
                }
                check(encoder.finish()) { "GIF finalization failed" }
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
