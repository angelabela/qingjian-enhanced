package app.qingjian.inputmethod.panel

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.content.Intent
import android.view.TextureView
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 制作 GIF 的内容区（画在浮窗里）：视频预览、播放/暂停、旋转、选时间范围、制作并保存。
 *
 * 视频画面由 ExoPlayer 渲染到 host.videoView（TextureView，在浮窗最底层）；
 * 浮窗用 holeRect 把视频区域镂空，所以 Canvas 画的控件和选区叠在视频上面。
 *
 * 默认参数：10 帧/秒，最长边 320px，选区 0.5~10 秒。（可调参数和实时体积估算放到下一步）
 * 依赖：androidx.media3:media3-exoplayer:1.3.1
 */
class GifMakerPanel(
    private val service: Context,
    private val host: FloatingPanelHost,
    private val dp: (Float) -> Float,
    private val onExit: () -> Unit,
) {
    companion object {
        const val FPS = 10
        const val MAX_SIDE = 320
        const val MIN_MS = 500L
        const val MAX_MS = 20_000L
        private const val ACCENT = 0xFFFF5CC8.toInt()
    }

    private enum class State { IDLE, LOADING, READY, GENERATING, COMPLETE, FAILED }
    private enum class Btn { NONE, BACK, PLAY, ROTATE, MUTE, MAKE, CANCEL }

    private val frame get() = host.frame
    private val videoView get() = host.videoView
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val videoListener: (Uri) -> Unit = { uri -> open(uri) }

    private var activated = false
    private var disposed = false
    private var videoWindowSized = false

    /** 必须在浮窗已 attach 后调用，避免首次启动时 ExoPlayer 绑定尚未挂载的 TextureView。 */
    fun activate() {
        if (activated || disposed) return
        activated = true
        VideoSource.addListener(videoListener)
        VideoSource.takePending()?.let(::open)
    }

    fun openPicker() {
        service.startActivity(Intent(service, VideoPickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        close()
        if (activated) VideoSource.removeListener(videoListener)
        activated = false
        worker.shutdownNow()
    }

    private var state = State.IDLE
    private var player: ExoPlayer? = null
    private var srcUri: Uri? = null
    private var durationMs = 0L
    private var vw = 0                     // 画面宽高（已按视频自带旋转摆正）
    private var vh = 0
    private var startMs = 0L
    private var endMs = 0L
    private var posMs = 0L
    private var rot = 0                    // 用户旋转角度：0 / 90 / 180 / 270
    private var playing = false
    private var ended = false
    private var muted = false
    private var createdFile: File? = null

    // 制作进度
    private var progress = 0f
    private var progressText = ""
    private var generation = 0L
    private var generationCancel: AtomicBoolean? = null

    // 每次 draw 重新计算的控件位置
    private val backRect = RectF()
    private val playRect = RectF()
    private val rotRect = RectF()
    private val muteRect = RectF()
    private val makeRect = RectF()
    private val cancelRect = RectF()
    private val videoArea = RectF()
    private val hole = RectF()
    private var trackL = 0f
    private var trackR = 0f
    private var tlTop = 0f
    private var tlH = 0f
    private var lastLayoutKey = ""

    private var pressed = Btn.NONE
    private var drag = 0                   // 0 无，1 起点，2 终点，3 拖动播放位置

    private val tmp = RectF()
    private val path = Path()
    private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26FFFFFF }
    private val btnPressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF2FFFFFF.toInt(); style = Paint.Style.STROKE
        strokeWidth = dp(2.2f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt() }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val knobRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ACCENT; style = Paint.Style.STROKE; strokeWidth = dp(2.5f)
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); strokeWidth = dp(2f)
    }
    private val dimPaint = Paint().apply { color = 0xB0000000.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = dp(13f)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAAFFFFFF.toInt(); textSize = dp(12f)
    }

    // ------------------------------------------------------------ 生命周期

    fun open(uri: Uri) {
        close()
        host.resetVideoBackdropColor()
        srcUri = uri
        state = State.LOADING
        durationMs = 0L; vw = 0; vh = 0
        startMs = 0L; endMs = 0L; posMs = 0L
        rot = 0; playing = false; ended = false
        videoWindowSized = false
        createdFile = null
        pressed = Btn.NONE; drag = 0
        lastLayoutKey = ""

        val p = ExoPlayer.Builder(service).build()
        player = p
        // 先让 TextureView 进入可见且有尺寸的状态，再绑定 ExoPlayer；否则它在 GONE/1×1 时
        // 可能拿不到 SurfaceTexture，导致 STATE_READY/视频尺寸回调无法驱动后续布局。
        videoView.visibility = View.VISIBLE
        videoView.rotation = 0f
        videoView.layoutParams = (videoView.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)).apply {
            width = FrameLayout.LayoutParams.MATCH_PARENT
            height = FrameLayout.LayoutParams.MATCH_PARENT
            leftMargin = 0
            topMargin = 0
        }
        p.volume = if (muted) 0f else 1f
        p.addListener(listener)
        p.setMediaItem(MediaItem.fromUri(uri))
        // 等 TextureView 完成首轮测量再绑定 Surface，避免首次打开时用 0×0/占位尺寸创建视频输出。
        videoView.post { bindPlayerWhenReady(p) }
        frame.invalidate()
    }

    private fun bindPlayerWhenReady(p: ExoPlayer, attempts: Int = 0) {
        if (player !== p) return
        if (videoView.width <= 0 || videoView.height <= 0) {
            if (attempts < 30) {
                videoView.postOnAnimation { bindPlayerWhenReady(p, attempts + 1) }
            } else {
                p.removeListener(listener)
                runCatching { p.clearVideoTextureView(videoView) }
                p.release()
                player = null
                state = State.FAILED
                frame.invalidate()
            }
            return
        }
        runCatching {
            p.setVideoTextureView(videoView)
            p.prepare()
        }.onFailure {
            if (player === p) {
                state = State.FAILED
                frame.invalidate()
            }
        }
    }

    /** 离开制作界面或浮窗关闭时调用：释放播放器，撤掉视频层 */
    fun close() {
        generation++
        generationCancel?.set(true)
        generationCancel = null
        playing = false
        frame.removeCallbacks(tick)
        player?.let {
            it.removeListener(listener)
            // 主动解除 TextureView 输出目标，避免 SurfaceTexture 被旧播放器继续持有。
            runCatching { it.clearVideoTextureView(videoView) }
            it.release()
        }
        player = null
        state = State.IDLE
        lastLayoutKey = ""
        frame.holeRect = null
        videoView.visibility = View.GONE
    }

    private fun exit() {
        close()
        onExit()
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = player ?: return
            if (playbackState == Player.STATE_READY && durationMs == 0L && p.duration > 0) {
                durationMs = p.duration
                startMs = 0L
                endMs = min(durationMs, 5_000L)
                posMs = 0L
                state = State.READY
            }
            if (playbackState == Player.STATE_ENDED) {
                playing = false
                ended = true
            }
            frame.invalidate()
        }

        override fun onRenderedFirstFrame() {
            // 首帧进入 TextureView 后采样缩略图中心画面，作为视频周围留白与浮窗底色。
            videoView.post {
                val bitmap = runCatching { videoView.getBitmap(16, 16) }.getOrNull() ?: return@post
                try {
                    var red = 0L
                    var green = 0L
                    var blue = 0L
                    var count = 0L
                    for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                        val pixel = bitmap.getPixel(x, y)
                        if (android.graphics.Color.alpha(pixel) < 16) continue
                        red += android.graphics.Color.red(pixel)
                        green += android.graphics.Color.green(pixel)
                        blue += android.graphics.Color.blue(pixel)
                        count++
                    }
                    if (count > 0L && player != null) {
                        host.setVideoBackdropColor(android.graphics.Color.rgb(
                            (red / count).toInt(),
                            (green / count).toInt(),
                            (blue / count).toInt(),
                        ))
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            vw = videoSize.width
            vh = videoSize.height
            // 首次拿到真实视频尺寸时，浮窗按视频宽高比调整；后续用户四角缩放不再被播放器回调覆盖。
            if (vw > 0 && vh > 0 && !videoWindowSized) {
                videoWindowSized = true
                host.resizeForVideo(vw, vh)
            }
            frame.invalidate()
        }

        override fun onPlayerError(error: PlaybackException) {
            state = State.FAILED
            frame.invalidate()
        }
    }

    // ------------------------------------------------------------ 播放控制

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (!playing) return
            posMs = p.currentPosition
            if (posMs >= endMs || ended) {                 // 播到选区结尾：停住并回到选区开头
                p.pause()
                p.seekTo(startMs)
                posMs = startMs
                playing = false
                ended = true
            }
            frame.invalidate()
            if (playing) frame.postOnAnimation(this)
        }
    }

    private fun togglePlay() {
        val p = player ?: return
        if (playing) {
            p.pause()
            playing = false
        } else {
            if (ended || posMs < startMs || posMs >= endMs - 50) {   // 播完后再点：从选区开头重新播放
                p.seekTo(startMs)
                posMs = startMs
            }
            ended = false
            p.play()
            playing = true
            frame.postOnAnimation(tick)
        }
        frame.invalidate()
    }

    private fun seekPreview(ms: Long) {
        player?.let {
            it.pause()
            it.seekTo(ms)
        }
        playing = false
        ended = false
        posMs = ms
    }

    private fun rotate() {
        rot = (rot + 90) % 360
        frame.invalidate()
    }

    // ------------------------------------------------------------ 制作

    private fun make() {
        val uri = srcUri ?: return
        player?.pause()
        playing = false
        val s = startMs
        val e = endMs
        val r = rot
        state = State.GENERATING
        progress = 0f
        progressText = "准备中"
        val token = ++generation
        val cancel = AtomicBoolean(false)
        generationCancel = cancel

        val out = runCatching { GifLibrary.newFile(service) }.getOrElse {
            state = State.READY
            Toast.makeText(service, "无法创建 GIF 文件：${it.message ?: "存储不可用"}", Toast.LENGTH_SHORT).show()
            frame.invalidate()
            return
        }
        val tmpFile = File(out.path + ".tmp")
        worker.execute {
            var done = false
            var error: String? = null
            try {
                done = GifExporter.export(
                    service, uri, s, e, r, FPS, MAX_SIDE, tmpFile,
                    onProgress = { pr, txt ->
                        main.post { if (token == generation) { progress = pr; progressText = txt; frame.invalidate() } }
                    },
                    isCancelled = { cancel.get() || Thread.currentThread().isInterrupted },
                )
                if (cancel.get()) done = false
                if (done) done = tmpFile.renameTo(out)
                if (cancel.get()) { out.delete(); done = false }
            } catch (t: Throwable) {
                error = t.message ?: "未知错误"
            }
            if (!done) tmpFile.delete()
            main.post {
                if (token != generation || state != State.GENERATING) return@post   // 旧任务不得覆盖新一轮界面状态
                generationCancel = null
                if (done) {
                    createdFile = out
                    state = State.COMPLETE
                    progress = 1f
                    progressText = "制作完成"
                    GifLibrary.notifyChanged(service)
                    Toast.makeText(service, "已保存到 GIF 面板", Toast.LENGTH_SHORT).show()
                    frame.invalidate()
                } else {
                    state = State.READY
                    Toast.makeText(
                        service,
                        if (error != null) "制作失败：$error" else "已取消",
                        Toast.LENGTH_SHORT
                    ).show()
                    frame.invalidate()
                }
            }
        }
    }

    // ------------------------------------------------------------ 绘制

    /** 在 FloatingFrameView 绘制背景前调用，先完成视频层布局与透明区域。 */
    fun prepareVideoLayout(area: RectF) {
        videoArea.set(area)
        updateVideoLayout()
    }

    fun draw(canvas: Canvas, area: RectF) {
        // 窗口越窄，操作控件越紧凑；布局始终在窗口内，不让按钮互相覆盖。
        val uiScale = (area.width() / dp(340f)).coerceIn(0.72f, 1f)
        val pad = dp(8f) * uiScale
        val rowH = dp(44f) * uiScale
        val btn = dp(40f) * uiScale
        val gap = dp(4f) * uiScale
        val infoH = dp(20f)
        tlH = dp(36f)

        val controlsTop = area.bottom - pad - rowH
        tlTop = controlsTop - gap - tlH
        val infoTop = tlTop - infoH
        videoArea.set(area)

        val rowCy = controlsTop + rowH / 2f
        var x = area.left + pad
        backRect.set(x, rowCy - btn / 2f, x + btn, rowCy + btn / 2f); x += btn + dp(6f) * uiScale
        playRect.set(x, rowCy - btn / 2f, x + btn, rowCy + btn / 2f); x += btn + dp(6f) * uiScale
        rotRect.set(x, rowCy - btn / 2f, x + btn, rowCy + btn / 2f)
        // 静音独立放在预览区右上角，窄窗口下也不会与“制作 GIF”按钮重叠。
        muteRect.set(area.right - pad - btn, area.top + pad, area.right - pad, area.top + pad + btn)
        val mw = dp(104f) * uiScale
        val mh = dp(38f) * uiScale
        makeRect.set(area.right - pad - mw, rowCy - mh / 2f, area.right - pad, rowCy + mh / 2f)
        trackL = area.left + pad + dp(12f)
        trackR = area.right - pad - dp(12f)

        when (state) {
            State.IDLE -> {
                centerText(canvas, area, "点击选择视频")
                drawBack(canvas)
            }
            State.LOADING -> {
                centerText(canvas, area, "正在读取视频…")
                drawBack(canvas)
            }
            State.FAILED -> {
                centerText(canvas, area, "视频无法读取，请返回重新选择")
                drawBack(canvas)
            }
            State.READY, State.GENERATING, State.COMPLETE -> {
                drawTimeline(canvas, area, infoTop)
                drawControls(canvas)
                if (state == State.GENERATING) drawGenerating(canvas, area)
            }
        }
    }

    private fun centerText(canvas: Canvas, area: RectF, text: String) {
        val w = textPaint.measureText(text)
        canvas.drawText(text, area.centerX() - w / 2f, area.centerY(), textPaint)
    }

    /** 视频层覆盖整个内容区，等比完整容纳；标题栏由上层 Canvas 单独绘制。 */
    private fun updateVideoLayout() {
        // LOADING 阶段也先铺满内容区，视频准备完成后只更新裁切矩阵，不切换到独立预览页。
        val ready = state != State.IDLE && state != State.FAILED && vw > 0 && vh > 0
        if (!ready) {
            frame.holeRect = null
            return
        }
        val areaW = videoArea.width().coerceAtLeast(1f)
        val areaH = videoArea.height().coerceAtLeast(1f)
        val transform = Matrix().apply {
            // TextureView 的 buffer 坐标以视频尺寸为准；先应用视频旋转，再按较小缩放比完整容纳。
            // 使用 min 而不是 max：完整保留视频四边，不裁剪、不拉伸，空余区域显示浮窗底色。
            setRotate(rot.toFloat(), vw / 2f, vh / 2f)
            val rotated = RectF(0f, 0f, vw.toFloat(), vh.toFloat())
            mapRect(rotated)
            val fitScale = minOf(areaW / rotated.width().coerceAtLeast(1f), areaH / rotated.height().coerceAtLeast(1f))
            postTranslate(-rotated.left, -rotated.top)
            postScale(fitScale, fitScale)
            postTranslate(
                (areaW - rotated.width() * fitScale) / 2f,
                (areaH - rotated.height() * fitScale) / 2f,
            )
        }
        hole.set(videoArea)
        frame.holeRect = hole
        val w = areaW.toInt().coerceAtLeast(1)
        val h = areaH.toInt().coerceAtLeast(1)
        val l = videoArea.left.toInt()
        val t = videoArea.top.toInt()
        // 视频尺寸也属于变换缓存键；某些容器先回调占位尺寸、随后才回调真实尺寸。
        val key = "$w,$h,$l,$t,$vw,$vh,$rot"
        if (key != lastLayoutKey) {
            lastLayoutKey = key
            frame.post {
                val lp = (videoView.layoutParams as? FrameLayout.LayoutParams)
                    ?: FrameLayout.LayoutParams(w, h)
                lp.width = w
                lp.height = h
                lp.leftMargin = l
                lp.topMargin = t
                videoView.layoutParams = lp
                videoView.rotation = 0f
                videoView.setTransform(transform)
                videoView.visibility = View.VISIBLE
            }
        }
    }

    private fun drawTimeline(canvas: Canvas, area: RectF, infoTop: Float) {
        // 文字信息
        val frames = (((endMs - startMs) * FPS) / 1000f).roundToInt().coerceIn(1, 200)
        val left = "${fmt(startMs)} – ${fmt(endMs)}"
        val right = if (state == State.COMPLETE) "已保存 · ${formatBytes(createdFile?.length() ?: 0L)}" else
            String.format(Locale.US, "%.1f 秒 · 约 %d 帧", (endMs - startMs) / 1000f, frames)
        val baseY = infoTop + dp(15f)
        canvas.drawText(left, trackL, baseY, subTextPaint)
        canvas.drawText(right, trackR - subTextPaint.measureText(right), baseY, subTextPaint)

        // 轨道、选区、播放位置、两端手柄
        val cy = tlTop + tlH / 2f
        tmp.set(trackL, cy - dp(3f), trackR, cy + dp(3f))
        canvas.drawRoundRect(tmp, dp(3f), dp(3f), trackPaint)

        val xs = xOf(startMs)
        val xe = xOf(endMs)
        tmp.set(xs, cy - dp(5f), xe, cy + dp(5f))
        canvas.drawRoundRect(tmp, dp(5f), dp(5f), selPaint)

        val xp = xOf(posMs.coerceIn(startMs, endMs))
        canvas.drawLine(xp, cy - dp(13f), xp, cy + dp(13f), headPaint)

        canvas.drawCircle(xs, cy, dp(10f), knobPaint)
        canvas.drawCircle(xs, cy, dp(10f), knobRing)
        canvas.drawCircle(xe, cy, dp(10f), knobPaint)
        canvas.drawCircle(xe, cy, dp(10f), knobRing)
    }

    private fun drawControls(canvas: Canvas) {
        drawBack(canvas)

        circle(canvas, playRect, pressed == Btn.PLAY)
        val cx = playRect.centerX()
        val cy = playRect.centerY()
        val d = dp(8f)
        if (playing) {
            tmp.set(cx - d * 0.85f, cy - d, cx - d * 0.2f, cy + d)
            canvas.drawRoundRect(tmp, dp(1.5f), dp(1.5f), iconFill)
            tmp.set(cx + d * 0.2f, cy - d, cx + d * 0.85f, cy + d)
            canvas.drawRoundRect(tmp, dp(1.5f), dp(1.5f), iconFill)
        } else {
            path.reset()
            path.moveTo(cx - d * 0.6f, cy - d)
            path.lineTo(cx - d * 0.6f, cy + d)
            path.lineTo(cx + d, cy)
            path.close()
            canvas.drawPath(path, iconFill)
        }

        circle(canvas, rotRect, pressed == Btn.ROTATE)
        drawRotateIcon(canvas, rotRect.centerX(), rotRect.centerY())

        circle(canvas, muteRect, pressed == Btn.MUTE)
        drawMuteIcon(canvas, muteRect.centerX(), muteRect.centerY(), muted)

        val r = makeRect.height() / 2f
        selPaint.alpha = if (pressed == Btn.MAKE) 200 else 255
        canvas.drawRoundRect(makeRect, r, r, selPaint)
        selPaint.alpha = 255
        val label = if (state == State.COMPLETE) "再次制作" else "制作 GIF"
        canvas.drawText(
            label, makeRect.centerX() - textPaint.measureText(label) / 2f,
            makeRect.centerY() + dp(4.5f), textPaint
        )
    }

    private fun drawBack(canvas: Canvas) {
        circle(canvas, backRect, pressed == Btn.BACK)
        val cx = backRect.centerX()
        val cy = backRect.centerY()
        val d = dp(7f)
        path.reset()
        path.moveTo(cx + d * 0.4f, cy - d)
        path.lineTo(cx - d * 0.6f, cy)
        path.lineTo(cx + d * 0.4f, cy + d)
        canvas.drawPath(path, iconPaint)
    }

    private fun circle(canvas: Canvas, r: RectF, isPressed: Boolean) {
        canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2f, if (isPressed) btnPressPaint else btnPaint)
    }

    private fun drawMuteIcon(c: Canvas, cx: Float, cy: Float, isMuted: Boolean) {
        val d = dp(7f)
        path.reset()
        path.moveTo(cx - d, cy - d * 0.45f)
        path.lineTo(cx - d * 0.35f, cy - d * 0.45f)
        path.lineTo(cx + d * 0.45f, cy - d)
        path.lineTo(cx + d * 0.45f, cy + d)
        path.lineTo(cx - d * 0.35f, cy + d * 0.45f)
        path.lineTo(cx - d, cy + d * 0.45f)
        path.close()
        c.drawPath(path, iconFill)
        if (isMuted) {
            c.drawLine(cx + d * 0.7f, cy - d * 0.8f, cx + d * 1.5f, cy + d * 0.8f, iconPaint)
            c.drawLine(cx + d * 1.5f, cy - d * 0.8f, cx + d * 0.7f, cy + d * 0.8f, iconPaint)
        } else {
            tmp.set(cx + d * 0.45f, cy - d * 0.7f, cx + d * 1.8f, cy + d * 0.7f)
            c.drawArc(tmp, -55f, 110f, false, iconPaint)
        }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes <= 0L -> "0 B"
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024f)
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024f * 1024f))
    }

    private fun drawRotateIcon(c: Canvas, cx: Float, cy: Float) {
        val r = dp(8f)
        tmp.set(cx - r, cy - r, cx + r, cy + r)
        c.drawArc(tmp, -60f, 270f, false, iconPaint)             // 顺时针 270° 的圆弧
        val endDeg = 210.0 * PI / 180.0
        val ex = cx + r * cos(endDeg).toFloat()
        val ey = cy + r * sin(endDeg).toFloat()
        val tDeg = 300.0 * PI / 180.0                             // 圆弧末端的顺时针切线方向
        val tx = cos(tDeg).toFloat()
        val ty = sin(tDeg).toFloat()
        path.reset()
        path.moveTo(ex + tx * dp(5f), ey + ty * dp(5f))
        path.lineTo(ex - ty * dp(4f), ey + tx * dp(4f))
        path.lineTo(ex + ty * dp(4f), ey - tx * dp(4f))
        path.close()
        c.drawPath(path, iconFill)
    }

    private fun drawGenerating(canvas: Canvas, area: RectF) {
        canvas.drawRect(area, dimPaint)
        val barW = area.width() * 0.7f
        val bx = area.centerX() - barW / 2f
        val by = area.centerY()
        tmp.set(bx, by - dp(4f), bx + barW, by + dp(4f))
        canvas.drawRoundRect(tmp, dp(4f), dp(4f), trackPaint)
        tmp.set(bx, by - dp(4f), bx + barW * progress.coerceIn(0f, 1f), by + dp(4f))
        canvas.drawRoundRect(tmp, dp(4f), dp(4f), selPaint)

        val label = "$progressText · ${(progress * 100).toInt()}%"
        canvas.drawText(label, area.centerX() - textPaint.measureText(label) / 2f, by - dp(14f), textPaint)

        val cw = dp(96f)
        val ch = dp(36f)
        cancelRect.set(area.centerX() - cw / 2f, by + dp(22f), area.centerX() + cw / 2f, by + dp(22f) + ch)
        canvas.drawRoundRect(cancelRect, ch / 2f, ch / 2f, if (pressed == Btn.CANCEL) btnPressPaint else btnPaint)
        val t = "取消"
        canvas.drawText(t, cancelRect.centerX() - textPaint.measureText(t) / 2f, cancelRect.centerY() + dp(4.5f), textPaint)
    }

    private fun xOf(ms: Long): Float =
        if (durationMs <= 0L) trackL else trackL + (trackR - trackL) * ms / durationMs

    private fun fmt(ms: Long): String {
        val m = ms / 60_000
        val s = (ms % 60_000) / 1000f
        return String.format(Locale.US, "%d:%04.1f", m, s)
    }

    // ------------------------------------------------------------ 触摸

    fun onTouch(e: MotionEvent, area: RectF): Boolean {
        val x = e.x
        val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = Btn.NONE
                drag = 0
                if (state == State.GENERATING) {
                    if (cancelRect.contains(x, y)) pressed = Btn.CANCEL
                } else {
                    when {
                        backRect.contains(x, y) -> pressed = Btn.BACK
                        (state == State.IDLE || state == State.FAILED) && videoArea.contains(x, y) -> pressed = Btn.BACK
                        state != State.READY && state != State.COMPLETE -> Unit
                        playRect.contains(x, y) -> pressed = Btn.PLAY
                        rotRect.contains(x, y) -> pressed = Btn.ROTATE
                        muteRect.contains(x, y) -> pressed = Btn.MUTE
                        makeRect.contains(x, y) -> pressed = Btn.MAKE
                        durationMs > 0 && y >= tlTop - dp(8f) && y <= tlTop + tlH + dp(8f) -> {
                            val dS = abs(x - xOf(startMs))
                            val dE = abs(x - xOf(endMs))
                            val reach = dp(22f)
                            drag = when {
                                dS <= reach && dS <= dE -> 1
                                dE <= reach -> 2
                                else -> 3
                            }
                            applyDrag(x)
                        }
                    }
                }
                frame.invalidate()
            }

            MotionEvent.ACTION_MOVE -> if (drag != 0) applyDrag(x)

            MotionEvent.ACTION_UP -> {
                val b = pressed
                pressed = Btn.NONE
                drag = 0
                when (b) {
                    Btn.BACK -> if (backRect.contains(x, y) ||
                        ((state == State.IDLE || state == State.FAILED) && videoArea.contains(x, y))) openPicker()
                    Btn.PLAY -> if (playRect.contains(x, y)) togglePlay()
                    Btn.ROTATE -> if (rotRect.contains(x, y)) rotate()
                    Btn.MUTE -> if (muteRect.contains(x, y)) {
                        muted = !muted
                        player?.volume = if (muted) 0f else 1f
                    }
                    Btn.MAKE -> if (makeRect.contains(x, y)) make()
                    Btn.CANCEL -> if (cancelRect.contains(x, y)) generationCancel?.set(true)
                    Btn.NONE -> Unit
                }
                frame.invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                pressed = Btn.NONE
                drag = 0
                frame.invalidate()
            }
        }
        return true
    }

    private fun applyDrag(x: Float) {
        if (durationMs <= 0L || trackR <= trackL) return
        val ratio = ((x - trackL) / (trackR - trackL)).coerceIn(0f, 1f)
        val ms = (ratio * durationMs).toLong()
        when (drag) {
            1 -> {                                         // 起点：不能晚于终点-0.5s，也不能早于终点-10s
                startMs = ms.coerceIn(maxOf(0L, endMs - MAX_MS), endMs - MIN_MS)
                seekPreview(startMs)
            }
            2 -> {                                         // 终点
                endMs = ms.coerceIn(startMs + MIN_MS, min(durationMs, startMs + MAX_MS))
                seekPreview(endMs)
            }
            3 -> seekPreview(ms.coerceIn(startMs, endMs))
        }
        frame.invalidate()
    }
}
