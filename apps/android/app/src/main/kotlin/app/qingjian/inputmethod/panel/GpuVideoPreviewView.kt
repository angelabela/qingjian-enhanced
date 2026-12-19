package app.qingjian.inputmethod.panel

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.view.Choreographer
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * TextureView-backed preview player.
 *
 * The view keeps its measured/layout size fixed while zooming. Scale and pan are
 * applied as render transforms and committed on display vsync, so controls and
 * surrounding panel layout are not resized for every pinch event.
 */
internal class GpuVideoPreviewView(context: Context) : TextureView(context),
    TextureView.SurfaceTextureListener, Choreographer.FrameCallback {

    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var sourceUri: Uri? = null
    private var sourceHeaders: Map<String, String> = emptyMap()
    private var prepared = false
    private var pendingStart = false
    private var pendingSeekMs = 0
    private var savedPositionMs = 0
    private var preparedListener: MediaPlayer.OnPreparedListener? = null
    private var completionListener: MediaPlayer.OnCompletionListener? = null
    private var errorListener: MediaPlayer.OnErrorListener? = null

    private var targetScale = 1f
    private var appliedScale = 1f
    private var panX = 0f
    private var panY = 0f
    private var frameScheduled = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false

    init {
        surfaceTextureListener = this
        isClickable = true
        isFocusable = true
    }

    val duration: Int
        get() = if (prepared) runCatching { player?.duration ?: 0 }.getOrDefault(0) else 0

    val currentPosition: Int
        get() = if (prepared) runCatching { player?.currentPosition ?: savedPositionMs }.getOrDefault(savedPositionMs)
        else savedPositionMs

    val isPlaying: Boolean
        get() = prepared && runCatching { player?.isPlaying == true }.getOrDefault(false)

    val videoWidth: Int
        get() = if (prepared) runCatching { player?.videoWidth ?: 0 }.getOrDefault(0) else 0

    val videoHeight: Int
        get() = if (prepared) runCatching { player?.videoHeight ?: 0 }.getOrDefault(0) else 0

    fun setOnPreparedListener(listener: MediaPlayer.OnPreparedListener?) { preparedListener = listener }
    fun setOnCompletionListener(listener: MediaPlayer.OnCompletionListener?) { completionListener = listener }
    fun setOnErrorListener(listener: MediaPlayer.OnErrorListener?) { errorListener = listener }

    fun setVideoURI(uri: Uri) = setVideoURI(uri, emptyMap())

    fun setVideoURI(uri: Uri, headers: Map<String, String>) {
        releasePlayer(clearPosition = true)
        sourceUri = uri
        sourceHeaders = headers.toMap()
        pendingSeekMs = 0
        savedPositionMs = 0
        pendingStart = false
        prepareIfPossible()
        // 初次打开面板时 TextureView 的 Surface 有时在首次绑定后才稳定；
        // 在下一轮 UI 布局及短暂延迟后补一次准备，避免必须切换面板才创建播放器。
        post { if (sourceUri == uri && isAttachedToWindow && visibility == VISIBLE) prepareIfPossible() }
        postDelayed({ if (sourceUri == uri && isAttachedToWindow && visibility == VISIBLE && player == null) prepareIfPossible() }, 300L)
    }

    fun start() {
        if (prepared) runCatching { player?.start() }
        else pendingStart = true
    }

    fun pause() {
        pendingStart = false
        if (prepared) runCatching {
            player?.pause()
            savedPositionMs = player?.currentPosition ?: savedPositionMs
        }
    }

    fun seekTo(positionMs: Int) {
        val target = positionMs.coerceAtLeast(0)
        pendingSeekMs = target
        savedPositionMs = target
        if (prepared) runCatching { player?.seekTo(target) }
    }

    fun stopPlayback() {
        sourceUri = null
        pendingStart = false
        pendingSeekMs = 0
        savedPositionMs = 0
        releasePlayer(clearPosition = true)
        setZoom(1f)
    }

    /** VideoView-compatible lifecycle hooks used when returning from the file picker. */
    fun suspendPlayback() {
        if (prepared) savedPositionMs = runCatching { player?.currentPosition ?: savedPositionMs }.getOrDefault(savedPositionMs)
        releasePlayer(clearPosition = false)
    }

    fun resume() {
        prepareIfPossible()
    }

    fun setZoom(scale: Float) {
        targetScale = scale.coerceAtLeast(0.35f)
        scheduleFrame()
    }

    private fun scheduleFrame() {
        if (!frameScheduled && isAttachedToWindow) {
            frameScheduled = true
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        frameScheduled = false
        appliedScale = targetScale
        pivotX = width / 2f
        pivotY = height / 2f
        scaleX = appliedScale
        scaleY = appliedScale
        applyPanBounds()
        if (abs(appliedScale - targetScale) > 0.0005f) scheduleFrame()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        pivotX = w / 2f
        pivotY = h / 2f
        applyPanBounds()
    }

    private fun applyPanBounds() {
        val maxX = (width * (appliedScale - 1f) / 2f).coerceAtLeast(0f)
        val maxY = (height * (appliedScale - 1f) / 2f).coerceAtLeast(0f)
        panX = panX.coerceIn(-maxX, maxX)
        panY = panY.coerceIn(-maxY, maxY)
        translationX = panX
        translationY = panY
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                if (targetScale > 1.001f) parent?.requestDisallowInterceptTouchEvent(true)
                lastX = event.x
                lastY = event.y
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (targetScale > 1.001f && event.pointerCount == 1) {
                    val dxFromDown = event.x - downX
                    val dyFromDown = event.y - downY
                    if (!dragging && (abs(dxFromDown) > touchSlop || abs(dyFromDown) > touchSlop)) {
                        dragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    if (dragging) {
                        panX += event.x - lastX
                        panY += event.y - lastY
                        applyPanBounds()
                    }
                }
                lastX = event.x
                lastY = event.y
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!dragging) performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                dragging = false
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun prepareIfPossible() {
        val uri = sourceUri ?: return
        val currentSurface = surface ?: return
        if (prepared || player != null) return
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            mp.setSurface(currentSurface)
            mp.setOnPreparedListener { ready ->
                if (player !== ready) return@setOnPreparedListener
                prepared = true
                runCatching { ready.isLooping = true }
                if (pendingSeekMs > 0) {
                    runCatching { ready.seekTo(pendingSeekMs) }
                }
                savedPositionMs = pendingSeekMs.coerceAtLeast(0)
                preparedListener?.onPrepared(ready)
                if (pendingStart) {
                    pendingStart = false
                    runCatching { ready.start() }
                }
            }
            mp.setOnCompletionListener { completed ->
                savedPositionMs = 0
                completionListener?.onCompletion(completed)
            }
            mp.setOnErrorListener { failed, what, extra ->
                if (player === failed) {
                    prepared = false
                    savedPositionMs = 0
                }
                errorListener?.onError(failed, what, extra) ?: false
            }
            mp.setDataSource(context, uri, sourceHeaders)
            mp.prepareAsync()
        } catch (error: Exception) {
            releasePlayer(clearPosition = false)
            errorListener?.onError(mp, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0) ?: false
        }
    }

    private fun releasePlayer(clearPosition: Boolean) {
        val old = player
        player = null
        prepared = false
        if (old != null) {
            if (!clearPosition) savedPositionMs = runCatching { old.currentPosition }.getOrDefault(savedPositionMs)
            runCatching { old.setOnPreparedListener(null) }
            runCatching { old.setOnCompletionListener(null) }
            runCatching { old.setOnErrorListener(null) }
            runCatching { old.reset() }
            runCatching { old.release() }
        }
        if (clearPosition) savedPositionMs = 0
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface?.release()
        surface = Surface(texture)
        prepareIfPossible()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (prepared) savedPositionMs = runCatching { player?.currentPosition ?: savedPositionMs }.getOrDefault(savedPositionMs)
        releasePlayer(clearPosition = false)
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleFrame()
        prepareIfPossible()
        post { if (isAttachedToWindow && visibility == VISIBLE) prepareIfPossible() }
    }

    override fun onVisibilityChanged(changedView: android.view.View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView === this && visibility == VISIBLE) {
            post { if (isAttachedToWindow && this.visibility == VISIBLE) prepareIfPossible() }
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (isAttachedToWindow && visibility == VISIBLE) prepareIfPossible()
    }

    override fun onDetachedFromWindow() {
        if (frameScheduled) {
            Choreographer.getInstance().removeFrameCallback(this)
            frameScheduled = false
        }
        if (prepared) savedPositionMs = runCatching { player?.currentPosition ?: savedPositionMs }.getOrDefault(savedPositionMs)
        releasePlayer(clearPosition = false)
        super.onDetachedFromWindow()
    }
}
