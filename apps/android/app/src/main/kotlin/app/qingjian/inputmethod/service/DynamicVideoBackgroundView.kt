package app.qingjian.inputmethod.service
import android.content.Context
import android.graphics.SurfaceTexture
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Paint
import android.os.SystemClock
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import android.os.Build
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Matrix
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import app.qingjian.inputmethod.core.AppLog

/** Muted looping MP4 background, released whenever the IME surface detaches. */
internal class DynamicVideoBackgroundView(context: Context, private val videoUri: Uri, alpha: Float, blurRadiusDp: Int = 0, filterMode: Int = 0) : TextureView(context), TextureView.SurfaceTextureListener {
    private var player: MediaPlayer? = null
    private var output: Surface? = null
    private var prepared = false
    private var pausedForVisibility = false
    private var videoWidth = 0
    private var videoHeight = 0
    private var imageBitmap: Bitmap? = null
    private var imageSource = false
    var onAverageLuminance: ((Float) -> Unit)? = null
    private var lastLuminanceSampleAt = 0L
    private var currentBlurRadiusDp = blurRadiusDp
    private var currentFilterMode = filterMode.coerceIn(0, 4)

    init {
        isOpaque = false
        this.alpha = 0f
        applyBlur(currentBlurRadiusDp)
        animateBackgroundAlpha(alpha.coerceIn(0f, 1f))
        surfaceTextureListener = this
    }

    /** Update visual effects without destroying the TextureView/Surface or restarting playback. */
    private var alphaAnimator: ValueAnimator? = null

    private fun animateBackgroundAlpha(target: Float) {
        alphaAnimator?.cancel()
        alphaAnimator = ValueAnimator.ofFloat(this.alpha, target).apply {
            duration = 420L
            interpolator = DecelerateInterpolator()
            addUpdateListener { animator -> this@DynamicVideoBackgroundView.alpha = animator.animatedValue as Float }
            start()
        }
    }

    fun updateAppearance(alpha: Float, blurRadiusDp: Int, filterMode: Int = currentFilterMode) {
        animateBackgroundAlpha(alpha.coerceIn(0f, 1f))
        val nextFilter = filterMode.coerceIn(0, 4)
        if (currentFilterMode != nextFilter) { currentFilterMode = nextFilter; applyVideoFilter(nextFilter) }
        val nextBlur = blurRadiusDp.coerceIn(0, 30)
        if (currentBlurRadiusDp != nextBlur) {
            currentBlurRadiusDp = nextBlur
            applyBlur(nextBlur)
        }
        invalidate()
    }

    private fun applyVideoFilter(mode: Int) {
        if (Build.VERSION.SDK_INT >= 31) {
            val matrix = ColorMatrix()
            when (mode) {
                1 -> matrix.setSaturation(1.45f)
                2 -> matrix.setSaturation(0f)
                3 -> matrix.set(floatArrayOf(0.92f,0f,0f,0f,8f, 0f,0.98f,0f,0f,10f, 0f,0f,1.12f,0f,14f, 0f,0f,0f,1f,0f))
                4 -> matrix.set(floatArrayOf(1.12f,0f,0f,0f,12f, 0f,0.98f,0f,0f,4f, 0f,0f,0.86f,0f,0f, 0f,0f,0f,1f,0f))
            }
            val colorEffect = if (mode == 0) null else RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(matrix))
            val blurEffect = if (currentBlurRadiusDp > 0) RenderEffect.createBlurEffect(currentBlurRadiusDp * resources.displayMetrics.density, currentBlurRadiusDp * resources.displayMetrics.density, Shader.TileMode.CLAMP) else null
            setRenderEffect(if (colorEffect != null && blurEffect != null) RenderEffect.createChainEffect(blurEffect, colorEffect) else colorEffect ?: blurEffect)
        }
    }
    private fun applyBlur(blurRadiusDp: Int) {
        if (Build.VERSION.SDK_INT >= 31) {
            applyVideoFilter(currentFilterMode)
        }
    }
    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        AppLog.info("[VIDEO_BG_DIAG] surface available view=${this.width}x${this.height} texture=${width}x${height} uriScheme=${videoUri.scheme}")
        releasePlayer()
        val target = Surface(surface)
        output = target
        val mime = runCatching { context.contentResolver.getType(videoUri) }.getOrNull().orEmpty()
        if (mime.startsWith("image/")) {
            imageSource = true
            imageBitmap = runCatching { context.contentResolver.openInputStream(videoUri)?.use { BitmapFactory.decodeStream(it) } }.getOrNull()
            imageBitmap?.let { bitmap ->
                videoWidth = bitmap.width
                videoHeight = bitmap.height
                drawImageToSurface()
                AppLog.info("[VIDEO_BG_DIAG] image background loaded")
            } ?: AppLog.warn("[VIDEO_BG_DIAG] image background decode failed")
            return
        }
        imageSource = false
        val media = MediaPlayer()
        player = media
        try {
            media.setSurface(target)
            media.setDataSource(context, videoUri)
            media.setOnVideoSizeChangedListener { _, width, height ->
                videoWidth = width
                videoHeight = height
                AppLog.info("[VIDEO_BG_DIAG] source size=${width}x${height} view=${this@DynamicVideoBackgroundView.width}x${this@DynamicVideoBackgroundView.height}")
                applyVideoTransform()
            }
            media.isLooping = true
            media.setVolume(0f, 0f)
            media.setOnPreparedListener { ready ->
                if (player !== ready) {
                    runCatching { ready.setOnPreparedListener(null); ready.setOnErrorListener(null); ready.release() }
                    return@setOnPreparedListener
                }
                if (!isAvailable || output?.isValid != true) {
                    releasePlayer()
                    return@setOnPreparedListener
                }
                prepared = true
                AppLog.info("[VIDEO_BG_DIAG] player prepared view=${this@DynamicVideoBackgroundView.width}x${this@DynamicVideoBackgroundView.height} source=${videoWidth}x${videoHeight}")
                runCatching {
                    ready.setVolume(0f, 0f)
                    // TextureView 默认按源视频比例缩放，窄屏/横屏视频会在面板右侧或底部留下空白。
                    // 让解码器按目标 Surface 做居中裁切填充，保证整个输入法窗口都有视频。
                    ready.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING)
                    if (shouldPlayNow()) {
                        ready.start()
                        pausedForVisibility = false
                    } else pausedForVisibility = true
                    invalidate()
                }.onFailure {
                    android.util.Log.w("QingjianVideoBg", "Unable to start prepared background video", it)
                    releasePlayer()
                }
            }
            media.setOnInfoListener { ready, what, _ ->
                if (player === ready && what == MediaPlayer.MEDIA_INFO_BUFFERING_END && prepared &&
                    shouldPlayNow() && !runCatching { ready.isPlaying }.getOrDefault(false)) {
                    runCatching { ready.start() }
                }
                false
            }
            media.setOnErrorListener { _, what, extra ->
                AppLog.warn("[VIDEO_BG_DIAG] MediaPlayer error what=$what extra=$extra")
                android.util.Log.w("QingjianVideoBg", "MediaPlayer error what=$what extra=$extra")
                releasePlayer()
                true
            }
            media.prepareAsync()
        } catch (error: Exception) {
            android.util.Log.w("QingjianVideoBg", "Unable to prepare background video", error)
            releasePlayer()
        }
    }
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        AppLog.info("[VIDEO_BG_DIAG] texture resized=${width}x${height} view=${this.width}x${this.height}")
        if (imageSource) drawImageToSurface() else applyVideoTransform()
    }
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        AppLog.info("[VIDEO_BG_DIAG] view size=${w}x${h} previous=${oldw}x${oldh} attached=$isAttachedToWindow")
        if (imageSource) drawImageToSurface() else applyVideoTransform()
    }

    /** 图片按面板宽高比居中裁剪填满。 */
    private fun drawImageToSurface() {
        val bitmap = imageBitmap ?: return
        val target = output ?: return
        if (!target.isValid || width <= 0 || height <= 0) return
        val canvas = runCatching { target.lockCanvas(null) }.getOrNull() ?: return
        try {
            canvas.drawColor(android.graphics.Color.BLACK)
            val scale = maxOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
            val cropWidth = width / scale
            val cropHeight = height / scale
            val left = (bitmap.width - cropWidth) / 2f
            val top = (bitmap.height - cropHeight) / 2f
            val src = Rect(left.toInt().coerceAtLeast(0), top.toInt().coerceAtLeast(0),
                (left + cropWidth).toInt().coerceAtMost(bitmap.width), (top + cropHeight).toInt().coerceAtMost(bitmap.height))
            canvas.drawBitmap(bitmap, src, RectF(0f, 0f, width.toFloat(), height.toFloat()), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } finally { runCatching { target.unlockCanvasAndPost(canvas) } }
    }

    /** 重置 TextureView 的额外变换，由 MediaPlayer 的裁切填充模式覆盖整个 Surface。 */
    private fun applyVideoTransform() {
        if (width <= 0 || height <= 0 || videoWidth <= 0 || videoHeight <= 0) return
        // TextureView 的 Matrix 作用于纹理而非 View 布局；旧的按坐标 FILL 矩阵在部分比例下
        // 会被 SurfaceTexture 再次缩放，导致右侧/底部出现未覆盖区域。使用解码器 crop-fill。
        setTransform(Matrix())
        val scale = maxOf(width.toFloat() / videoWidth, height.toFloat() / videoHeight)
        val renderedWidth = videoWidth * scale
        val renderedHeight = videoHeight * scale
        AppLog.info("[VIDEO_BG_DIAG] crop-fill view=${width}x${height} source=${videoWidth}x${videoHeight} scale=$scale rendered=${renderedWidth}x${renderedHeight}")
    }
    override fun onVisibilityChanged(changedView: android.view.View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updatePlaybackVisibility()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updatePlaybackVisibility()
    }

    private fun shouldPlayNow(): Boolean =
        isAttachedToWindow && isShown && windowVisibility == android.view.View.VISIBLE && isAvailable

    private fun updatePlaybackVisibility() {
        val media = player ?: return
        if (!prepared) return
        if (!shouldPlayNow()) {
            if (runCatching { media.isPlaying }.getOrDefault(false)) runCatching { media.pause() }
            pausedForVisibility = true
        } else if (pausedForVisibility) {
            if (runCatching { media.start() }.isSuccess) pausedForVisibility = false
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { releasePlayer(); return true }
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        val now = SystemClock.elapsedRealtime()
        // 亮度采样只用于主题适配；降低采样频率，且隐藏/脱离窗口时不再读取纹理。
        if (!isAttachedToWindow || !isShown || now - lastLuminanceSampleAt < 900L) return
        lastLuminanceSampleAt = now
        val sample = runCatching { getBitmap(8, 8) }.getOrNull() ?: return
        try {
            var total = 0f
            var count = 0
            // 使用整个 8×8 纹理采样网格，避免只取顶部局部颜色导致全键盘误判。
            for (y in 0 until sample.height) for (x in 0 until sample.width) {
                val pixel = sample.getPixel(x, y)
                val r = android.graphics.Color.red(pixel) / 255f
                val g = android.graphics.Color.green(pixel) / 255f
                val b = android.graphics.Color.blue(pixel) / 255f
                // 感知亮度近似值；采样缩小到 8×8，避免逐帧读取整张视频位图。
                total += 0.2126f * r + 0.7152f * g + 0.0722f * b
                count++
            }
            if (count > 0) onAverageLuminance?.invoke(total / count)
        } finally {
            sample.recycle()
        }
    }
    override fun onDetachedFromWindow() { releasePlayer(); super.onDetachedFromWindow() }
    private fun releasePlayer() {
        val wasPrepared = prepared
        prepared = false
        pausedForVisibility = false
        player?.let { media ->
            runCatching {
                media.setOnPreparedListener(null)
                media.setOnVideoSizeChangedListener(null)
                media.setOnInfoListener(null)
                media.setOnErrorListener(null)
            }
            if (wasPrepared) runCatching { if (media.isPlaying) media.stop() }
            runCatching { media.reset() }
            // Always release even if stop/reset throws because the player is already in an error state.
            runCatching { media.release() }
        }
        player = null
        videoWidth = 0
        videoHeight = 0
        imageBitmap?.takeUnless { it.isRecycled }?.recycle()
        imageBitmap = null
        imageSource = false
        output?.release()
        output = null
    }
}
