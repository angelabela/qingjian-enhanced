import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.Toast
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * "自定义表情 GIF"：浮窗内容区。
 *
 *  - 打开时提示"请选择视频"；选好后视频铺满标题栏以下的整个窗口（等比居中，其余是黑边）。
 *  - 所有控件和标签都画在视频层之上：
 *      右侧：旋转、框选转换区域、静音、重新选视频
 *      底部：时间范围（两端手柄）、帧率 / 宽度 / 颜色数、播放暂停、预计文件大小、制作按钮
 *  - 框选区域：点"裁剪"图标后，在视频上拖动画出要转换的区域。
 *  - 文件大小是实时估算的：改任何参数后约 0.35 秒内重新估算，制作完成后以实际文件为准。
 *  - 静音只影响预览（GIF 本身没有声音）。
 *
 * 依赖：androidx.media3:media3-exoplayer:1.3.1
 */
class GifMakerPanel(
    private val service: InputMethodService,
    private val host: FloatingPanelHost,
    private val dp: (Float) -> Float,
    private val onPickVideo: () -> Unit,
) {
    companion object {
        val FPS_OPTIONS = intArrayOf(5, 8, 10, 12, 15, 20)
        val SIZE_OPTIONS = intArrayOf(160, 240, 320, 480)       // 输出最长边
        val COLOR_OPTIONS = intArrayOf(32, 64, 128, 256)
        const val MIN_MS = 500L
        const val MAX_MS = 15_000L
        private val ACCENT = 0xFFFF5CC8.toInt()
        private val WARN = 0xFFFFB74D.toInt()
        private const val WARN_BYTES = 8L * 1024 * 1024         // 超过 8MB 标橙色提醒
    }

    private enum class State { PROMPT, LOADING, READY, GENERATING, FAILED }
    private enum class Btn {
        NONE, PICK, ROTATE, CROP, MUTE, REPICK, CLEAR, PLAY, MAKE, CANCEL, FPS, SIZE, COLORS, VIDEO
    }

    private val frame get() = host.frame
    private val videoView get() = host.videoView
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()       // 制作
    private val estExec = Executors.newSingleThreadExecutor()      // 体积估算
    private val slop = ViewConfiguration.get(service).scaledTouchSlop

    // ---- 视频与播放 ----
    private var state = State.PROMPT
    private var player: ExoPlayer? = null
    private var srcUri: Uri? = null
    private var durationMs = 0L
    private var vw = 0                 // 画面原始分辨率（已按视频自带旋转摆正）
    private var vh = 0
    private var startMs = 0L
    private var endMs = 0L
    private var posMs = 0L
    private var playing = false
    private var ended = false
    private var muted = false

    // ---- 编辑参数 ----
    private var rot = 0                // 用户旋转：0 / 90 / 180 / 270
    private val crop = RectF(0f, 0f, 1f, 1f)     // 转换区域，0~1，基于旋转后的画面
    private var cropDraft: RectF? = null
    private var cropMode = false
    private var fpsIdx = 2
    private var sizeIdx = 2
    private var colorIdx = 3

    // ---- 体积估算 ----
    private var estimator: SizeEstimator? = null
    private var estBytes = -1L
    private var estimating = false
    private var estToken = 0
    private var estStarted = false
    private val estRunnable = Runnable { runEstimate() }

    // ---- 制作进度 ----
    private var progress = 0f
    private var progressText = ""
    @Volatile private var cancelled = false

    // ---- 每次 draw 重新计算的位置 ----
    private val videoRect = RectF()
    private val playRect = RectF()
    private val makeRect = RectF()
    private val cancelRect = RectF()
    private val pickRect = RectF()
    private val clearRect = RectF()
    private val hintRect = RectF()
    private val sideRects = Array(4) { RectF() }
    private val sideBtns = arrayOf(Btn.ROTATE, Btn.CROP, Btn.MUTE, Btn.REPICK)
    private val chipRects = Array(3) { RectF() }
    private val chipBtns = arrayOf(Btn.FPS, Btn.SIZE, Btn.COLORS)
    private var trackL = 0f
    private var trackR = 0f
    private var trackCy = 0f
    private var scrimTop = 0f
    private var lastLayoutKey = ""
    private var lastScrimTop = -1f
    private var lastScrimBottom = -1f

    // ---- 触摸状态 ----
    private var pressed = Btn.NONE
    private var drag = 0               // 1 起点手柄，2 终点手柄，3 拖动播放位置，4 框选区域
    private var downX = 0f
    private var downY = 0f
    private var anchorX = 0f
    private var anchorY = 0f

    private val tmp = RectF()
    private val path = Path()

    private val scrimPaint = Paint()
    private val btnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55000000 }
    private val btnPressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99000000.toInt() }
    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
    private val chipPressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x70FFFFFF }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF2FFFFFF.toInt(); style = Paint.Style.STROKE
        strokeWidth = dp(2.2f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt() }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x44FFFFFF }
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
    private val knobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val knobRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ACCENT; style = Paint.Style.STROKE; strokeWidth = dp(2.5f)
    }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); strokeWidth = dp(2f)
    }
    private val dimPaint = Paint().apply { color = 0xB0000000.toInt() }
    private val cropDim = Paint().apply { color = 0x99000000.toInt() }
    private val cropBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = dp(2f)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = dp(13f)
    }
    private val bigTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = dp(18f)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xB3FFFFFF.toInt(); textSize = dp(11.5f)
    }
    private val sizePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); textSize = dp(15f); isFakeBoldText = true
    }

    // ------------------------------------------------------------ 生命周期

    /** 进入"请选择视频"提示状态 */
    fun showPrompt() {
        close()
        state = State.PROMPT
        frame.invalidate()
    }

    fun open(uri: Uri) {
        close()
        srcUri = uri
        state = State.LOADING
        durationMs = 0L; vw = 0; vh = 0
        startMs = 0L; endMs = 0L; posMs = 0L
        rot = 0; playing = false; ended = false
        crop.set(0f, 0f, 1f, 1f); cropDraft = null; cropMode = false
        estBytes = -1L; estimating = false; estStarted = false
        pressed = Btn.NONE; drag = 0
        lastLayoutKey = ""
        cancelled = false

        estimator = SizeEstimator(service.applicationContext, uri)

        val p = ExoPlayer.Builder(service).build()
        player = p
        p.volume = if (muted) 0f else 1f
        p.setVideoTextureView(videoView)
        p.addListener(listener)
        p.setMediaItem(MediaItem.fromUri(uri))
        p.prepare()
        frame.invalidate()
    }

    /** 离开或浮窗关闭时调用：释放播放器和估算器，撤掉视频层 */
    fun close() {
        cancelled = true
        playing = false
        estToken++
        main.removeCallbacks(estRunnable)
        frame.removeCallbacks(tick)
        player?.let {
            it.removeListener(listener)
            it.release()
        }
        player = null
        val est = estimator
        estimator = null
        if (est != null) estExec.execute { est.close() }
        state = State.PROMPT
        lastLayoutKey = ""
        frame.holeRect = null
        videoView.visibility = View.GONE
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
                maybeFirstEstimate()
            }
            if (playbackState == Player.STATE_ENDED) {
                playing = false
                ended = true
            }
            frame.invalidate()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            vw = videoSize.width
            vh = videoSize.height
            maybeFirstEstimate()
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

    private fun toggleMute() {
        muted = !muted
        player?.volume = if (muted) 0f else 1f
        frame.invalidate()
    }

    private fun rotate() {
        rot = (rot + 90) % 360
        // 顺时针转 90°：画面里的点 (x, y) 变成 (1-y, x)，转换区域跟着画面一起转
        val l = crop.left; val t = crop.top; val r = crop.right; val b = crop.bottom
        crop.set(1f - b, l, 1f - t, r)
        scheduleEstimate()
        frame.invalidate()
    }

    private fun hasCrop() =
        crop.left > 0.001f || crop.top > 0.001f || crop.right < 0.999f || crop.bottom < 0.999f

    // ------------------------------------------------------------ 体积估算

    private fun dispW() = if (rot % 180 == 0) vw else vh
    private fun dispH() = if (rot % 180 == 0) vh else vw

    private fun params() = GifParams(
        startMs, endMs, rot, crop.left, crop.top, crop.right, crop.bottom,
        FPS_OPTIONS[fpsIdx], SIZE_OPTIONS[sizeIdx], COLOR_OPTIONS[colorIdx],
    )

    private fun maybeFirstEstimate() {
        if (!estStarted && state == State.READY && vw > 0 && vh > 0) {
            estStarted = true
            scheduleEstimate()
        }
    }

    /** 参数变化后调用；防抖 350ms，后台估算，过期的结果会被丢弃 */
    private fun scheduleEstimate() {
        if (state != State.READY || vw <= 0) return
        estimating = true
        estToken++
        main.removeCallbacks(estRunnable)
        main.postDelayed(estRunnable, 350)
        frame.invalidate()
    }

    private fun runEstimate() {
        val est = estimator ?: return
        val p = params()
        val dW = dispW()
        val dH = dispH()
        val token = estToken
        estExec.execute {
            val bytes = try {
                est.estimate(p, dW, dH) { token != estToken }
            } catch (t: Throwable) {
                null
            }
            main.post {
                if (token == estToken) {
                    estimating = false
                    if (bytes != null) estBytes = bytes
                    frame.invalidate()
                }
            }
        }
    }

    // ------------------------------------------------------------ 制作

    private fun make() {
        val uri = srcUri ?: return
        val p = params()
        val dW = dispW()
        val dH = dispH()
        player?.pause()
        playing = false
        estToken++                                   // 取消正在进行的估算
        main.removeCallbacks(estRunnable)
        estimating = false
        state = State.GENERATING
        progress = 0f
        progressText = "准备中"
        cancelled = false

        val out = GifLibrary.newFile(service)
        val tmpFile = File(out.path + ".tmp")
        worker.execute {
            var done = false
            var error: String? = null
            try {
                done = GifExporter.export(
                    service, uri, p, dW, dH, tmpFile,
                    onProgress = { pr, txt ->
                        main.post { progress = pr; progressText = txt; frame.invalidate() }
                    },
                    isCancelled = { cancelled },
                )
                if (done) done = tmpFile.renameTo(out)
            } catch (t: Throwable) {
                error = t.message ?: "未知错误"
            }
            if (!done) tmpFile.delete()
            main.post {
                if (state != State.GENERATING) return@post        // 期间已经关闭
                state = State.READY
                if (done) {
                    GifLibrary.notifyChanged()
                    Toast.makeText(
                        service, "已保存到 GIF 面板（${fmtSize(out.length())}）", Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(
                        service, if (error != null) "制作失败：$error" else "已取消", Toast.LENGTH_SHORT
                    ).show()
                }
                frame.invalidate()
            }
        }
    }

    // ------------------------------------------------------------ 布局

    private fun layout(area: RectF) {
        val m = dp(16f)              // 左右边距，大于四角缩放热区，避免抢手势
        val mb = dp(14f)
        val rowCH = dp(44f)
        val rowBH = dp(30f)
        val trackH = dp(34f)
        val labelH = dp(16f)

        val rowCTop = area.bottom - mb - rowCH
        val rowBTop = rowCTop - dp(8f) - rowBH
        val trackTop = rowBTop - dp(6f) - trackH
        val labelTop = trackTop - labelH
        scrimTop = labelTop - dp(12f)
        val rowCy = rowCTop + rowCH / 2f

        val btn = dp(40f)
        playRect.set(area.left + m, rowCy - btn / 2f, area.left + m + btn, rowCy + btn / 2f)
        val mw = dp(100f)
        val mh = dp(40f)
        makeRect.set(area.right - m - mw, rowCy - mh / 2f, area.right - m, rowCy + mh / 2f)

        val gap = dp(8f)
        val chipW = (area.width() - 2 * m - 2 * gap) / 3f
        for (i in 0..2) {
            val l = area.left + m + i * (chipW + gap)
            chipRects[i].set(l, rowBTop, l + chipW, rowBTop + rowBH)
        }

        trackL = area.left + m + dp(8f)
        trackR = area.right - m - dp(8f)
        trackCy = trackTop + trackH / 2f

        val sb = dp(36f)
        val sg = dp(6f)
        var y = area.top + dp(12f)
        val x = area.right - m - sb
        for (r in sideRects) {
            r.set(x, y, x + sb, y + sb)
            y += sb + sg
        }

        // 左上角：框选提示 + 清除选区
        var ty = area.top + dp(12f)
        if (cropMode) {
            hintRect.set(area.left + m, ty, area.left + m + dp(150f), ty + dp(32f))
            ty += dp(32f) + dp(6f)
        } else {
            hintRect.setEmpty()
        }
        if (hasCrop()) clearRect.set(area.left + m, ty, area.left + m + dp(92f), ty + dp(32f)) else clearRect.setEmpty()

        pickRect.set(
            area.centerX() - dp(64f), area.centerY() + dp(10f),
            area.centerX() + dp(64f), area.centerY() + dp(10f) + dp(44f)
        )
    }

    /** 视频铺满标题栏以下的整个窗口：等比居中，设置镂空区域和 TextureView 位置 */
    private fun updateVideoLayout(area: RectF) {
        val ready = (state == State.READY || state == State.GENERATING) && vw > 0 && vh > 0
        if (!ready) {
            frame.holeRect = null
            videoRect.setEmpty()
            return
        }
        val rw = dispW()
        val rh = dispH()
        val f = min(area.width() / rw, area.height() / rh)
        if (f <= 0f) return
        val cx = area.centerX()
        val cy = area.centerY()
        videoRect.set(cx - rw * f / 2f, cy - rh * f / 2f, cx + rw * f / 2f, cy + rh * f / 2f)
        frame.holeRect = videoRect

        // TextureView 按未旋转的尺寸摆放，再用 View.rotation 绕中心转，转完刚好落在镂空区域里
        val dw = (vw * f).toInt()
        val dh = (vh * f).toInt()
        val l = (cx - dw / 2f).toInt()
        val t = (cy - dh / 2f).toInt()
        val key = "$dw,$dh,$l,$t,$rot"
        if (key != lastLayoutKey) {
            lastLayoutKey = key
            val r = rot
            frame.post {
                val lp = (videoView.layoutParams as? FrameLayout.LayoutParams)
                    ?: FrameLayout.LayoutParams(dw, dh)
                lp.width = dw
                lp.height = dh
                lp.leftMargin = l
                lp.topMargin = t
                videoView.layoutParams = lp
                videoView.rotation = r.toFloat()
                videoView.visibility = View.VISIBLE
            }
        }
    }

    // ------------------------------------------------------------ 绘制

    fun draw(canvas: Canvas, area: RectF) {
        layout(area)
        when (state) {
            State.PROMPT -> {
                updateVideoLayout(area)
                drawPrompt(canvas, area, "请选择视频", "支持手机相册里的视频", "选择视频")
            }
            State.FAILED -> {
                updateVideoLayout(area)
                drawPrompt(canvas, area, "视频无法读取", "请重新选择", "重新选择")
            }
            State.LOADING -> {
                updateVideoLayout(area)
                ctext(canvas, "正在读取视频…", area.centerX(), area.centerY(), textPaint)
            }
            State.READY, State.GENERATING -> {
                updateVideoLayout(area)
                drawCropOverlay(canvas)
                drawScrim(canvas, area)
                drawTrim(canvas, area)
                drawChips(canvas)
                drawBottomRow(canvas)
                drawSideButtons(canvas)
                drawTopLeft(canvas)
                if (state == State.GENERATING) drawGenerating(canvas, area)
            }
        }
    }

    private fun drawPrompt(canvas: Canvas, area: RectF, title: String, sub: String, button: String) {
        ctext(canvas, title, area.centerX(), area.centerY() - dp(34f), bigTextPaint)
        ctext(canvas, sub, area.centerX(), area.centerY() - dp(8f), subTextPaint)
        val r = pickRect.height() / 2f
        selPaint.alpha = if (pressed == Btn.PICK) 200 else 255
        canvas.drawRoundRect(pickRect, r, r, selPaint)
        selPaint.alpha = 255
        ctext(canvas, button, pickRect.centerX(), pickRect.centerY(), textPaint)
    }

    private fun drawCropOverlay(canvas: Canvas) {
        val c = cropDraft ?: crop
        val full = c.left <= 0.001f && c.top <= 0.001f && c.right >= 0.999f && c.bottom >= 0.999f
        if (full && !cropMode) return
        val vr = videoRect
        tmp.set(
            vr.left + c.left * vr.width(), vr.top + c.top * vr.height(),
            vr.left + c.right * vr.width(), vr.top + c.bottom * vr.height()
        )
        if (full && cropDraft == null) return          // 框选模式下还没画框：不压暗
        canvas.drawRect(vr.left, vr.top, vr.right, tmp.top, cropDim)
        canvas.drawRect(vr.left, tmp.bottom, vr.right, vr.bottom, cropDim)
        canvas.drawRect(vr.left, tmp.top, tmp.left, tmp.bottom, cropDim)
        canvas.drawRect(tmp.right, tmp.top, vr.right, tmp.bottom, cropDim)
        canvas.drawRect(tmp, cropBorder)
    }

    private fun drawScrim(canvas: Canvas, area: RectF) {
        val top = scrimTop - dp(30f)
        if (scrimTop != lastScrimTop || area.bottom != lastScrimBottom) {
            lastScrimTop = scrimTop
            lastScrimBottom = area.bottom
            scrimPaint.shader = LinearGradient(
                0f, top, 0f, area.bottom, 0x00000000, 0xD9000000.toInt(), Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(area.left, top, area.right, area.bottom, scrimPaint)
    }

    private fun drawTrim(canvas: Canvas, area: RectF) {
        val baseY = scrimTop + dp(12f) + dp(13f)
        val left = "${fmtTime(startMs)} – ${fmtTime(endMs)}"
        val right = String.format(Locale.US, "%.1f 秒", (endMs - startMs) / 1000f)
        canvas.drawText(left, area.left + dp(16f), baseY, subTextPaint)
        canvas.drawText(right, area.right - dp(16f) - subTextPaint.measureText(right), baseY, subTextPaint)

        tmp.set(trackL, trackCy - dp(3f), trackR, trackCy + dp(3f))
        canvas.drawRoundRect(tmp, dp(3f), dp(3f), trackPaint)

        val xs = xOf(startMs)
        val xe = xOf(endMs)
        tmp.set(xs, trackCy - dp(5f), xe, trackCy + dp(5f))
        canvas.drawRoundRect(tmp, dp(5f), dp(5f), selPaint)

        val xp = xOf(posMs.coerceIn(startMs, endMs))
        canvas.drawLine(xp, trackCy - dp(13f), xp, trackCy + dp(13f), headPaint)

        canvas.drawCircle(xs, trackCy, dp(10f), knobPaint)
        canvas.drawCircle(xs, trackCy, dp(10f), knobRing)
        canvas.drawCircle(xe, trackCy, dp(10f), knobPaint)
        canvas.drawCircle(xe, trackCy, dp(10f), knobRing)
    }

    private fun drawChips(canvas: Canvas) {
        val labels = arrayOf(
            "帧率 ${FPS_OPTIONS[fpsIdx]}",
            "宽度 ${SIZE_OPTIONS[sizeIdx]}",
            "颜色 ${COLOR_OPTIONS[colorIdx]}",
        )
        for (i in 0..2) {
            val r = chipRects[i]
            canvas.drawRoundRect(r, r.height() / 2f, r.height() / 2f, if (pressed == chipBtns[i]) chipPressPaint else chipPaint)
            ctext(canvas, labels[i], r.centerX(), r.centerY(), textPaint)
        }
    }

    private fun drawBottomRow(canvas: Canvas) {
        // 播放 / 暂停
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

        // 预计文件大小 + 帧数/输出尺寸
        val tx = playRect.right + dp(10f)
        val line1 = when {
            estBytes < 0 -> "估算中…"
            estimating -> "预计 ${fmtSize(estBytes)}…"
            else -> "预计 ${fmtSize(estBytes)}"
        }
        sizePaint.color = if (estBytes > WARN_BYTES) WARN else 0xFFFFFFFF.toInt()
        canvas.drawText(line1, tx, playRect.centerY() - dp(2f), sizePaint)
        if (vw > 0 && vh > 0) {
            val p = params()
            val (ow, oh) = GifExporter.outputSize(p, dispW(), dispH())
            canvas.drawText(
                "${GifExporter.frameCount(p)} 帧 · ${ow}×${oh}",
                tx, playRect.centerY() + dp(14f), subTextPaint
            )
        }

        // 制作按钮
        val r = makeRect.height() / 2f
        selPaint.alpha = if (pressed == Btn.MAKE) 200 else 255
        canvas.drawRoundRect(makeRect, r, r, selPaint)
        selPaint.alpha = 255
        ctext(canvas, "制作 GIF", makeRect.centerX(), makeRect.centerY(), textPaint)
    }

    private fun drawSideButtons(canvas: Canvas) {
        for (i in 0..3) circle(canvas, sideRects[i], pressed == sideBtns[i])

        drawRotateIcon(canvas, sideRects[0].centerX(), sideRects[0].centerY())

        val cropOn = cropMode || hasCrop()
        drawCropIcon(canvas, sideRects[1].centerX(), sideRects[1].centerY(), cropOn)

        drawMuteIcon(canvas, sideRects[2].centerX(), sideRects[2].centerY())
        drawFolderIcon(canvas, sideRects[3].centerX(), sideRects[3].centerY())
    }

    private fun drawTopLeft(canvas: Canvas) {
        if (!hintRect.isEmpty) {
            canvas.drawRoundRect(hintRect, hintRect.height() / 2f, hintRect.height() / 2f, btnPaint)
            ctext(canvas, "在视频上拖动框选", hintRect.centerX(), hintRect.centerY(), textPaint)
        }
        if (!clearRect.isEmpty) {
            canvas.drawRoundRect(
                clearRect, clearRect.height() / 2f, clearRect.height() / 2f,
                if (pressed == Btn.CLEAR) btnPressPaint else btnPaint
            )
            ctext(canvas, "清除选区", clearRect.centerX(), clearRect.centerY(), textPaint)
        }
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

        ctext(canvas, "$progressText · ${(progress * 100).toInt()}%", area.centerX(), by - dp(18f), textPaint)

        val cw = dp(96f)
        val ch = dp(36f)
        cancelRect.set(area.centerX() - cw / 2f, by + dp(22f), area.centerX() + cw / 2f, by + dp(22f) + ch)
        canvas.drawRoundRect(cancelRect, ch / 2f, ch / 2f, if (pressed == Btn.CANCEL) chipPressPaint else chipPaint)
        ctext(canvas, "取消", cancelRect.centerX(), cancelRect.centerY(), textPaint)
    }

    // ---- 图标 ----

    private fun circle(canvas: Canvas, r: RectF, isPressed: Boolean) {
        canvas.drawCircle(r.centerX(), r.centerY(), r.width() / 2f, if (isPressed) btnPressPaint else btnPaint)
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

    private fun drawCropIcon(c: Canvas, cx: Float, cy: Float, active: Boolean) {
        iconPaint.color = if (active) ACCENT else 0xF2FFFFFF.toInt()      // 框选中或已有选区时高亮
        val a = dp(8f)
        val b = dp(4f)
        path.reset()
        path.moveTo(cx - b, cy - a); path.lineTo(cx - b, cy + b); path.lineTo(cx + a, cy + b)
        path.moveTo(cx - a, cy - b); path.lineTo(cx + b, cy - b); path.lineTo(cx + b, cy + a)
        c.drawPath(path, iconPaint)
        iconPaint.color = 0xF2FFFFFF.toInt()
    }

    private fun drawMuteIcon(c: Canvas, cx: Float, cy: Float) {
        path.reset()
        path.moveTo(cx - dp(8f), cy - dp(3f)); path.lineTo(cx - dp(4f), cy - dp(3f))
        path.lineTo(cx + dp(1f), cy - dp(7f)); path.lineTo(cx + dp(1f), cy + dp(7f))
        path.lineTo(cx - dp(4f), cy + dp(3f)); path.lineTo(cx - dp(8f), cy + dp(3f))
        path.close()
        c.drawPath(path, iconFill)
        if (muted) {
            val x0 = cx + dp(4f)
            val d = dp(4f)
            c.drawLine(x0, cy - d, x0 + 2 * d, cy + d, iconPaint)
            c.drawLine(x0, cy + d, x0 + 2 * d, cy - d, iconPaint)
        } else {
            tmp.set(cx - dp(5f), cy - dp(6f), cx + dp(7f), cy + dp(6f))
            c.drawArc(tmp, -45f, 90f, false, iconPaint)
        }
    }

    private fun drawFolderIcon(c: Canvas, cx: Float, cy: Float) {
        path.reset()
        path.moveTo(cx - dp(9f), cy - dp(5f)); path.lineTo(cx - dp(9f), cy + dp(7f))
        path.lineTo(cx + dp(9f), cy + dp(7f)); path.lineTo(cx + dp(9f), cy - dp(5f))
        path.lineTo(cx - dp(1f), cy - dp(5f)); path.lineTo(cx - dp(3f), cy - dp(8f))
        path.lineTo(cx - dp(9f), cy - dp(8f)); path.lineTo(cx - dp(9f), cy - dp(5f))
        c.drawPath(path, iconPaint)
    }

    /** 文字按中心点居中（水平 + 垂直） */
    private fun ctext(c: Canvas, text: String, cx: Float, cy: Float, paint: Paint) {
        val fm = paint.fontMetrics
        c.drawText(text, cx - paint.measureText(text) / 2f, cy - (fm.ascent + fm.descent) / 2f, paint)
    }

    private fun xOf(ms: Long): Float =
        if (durationMs <= 0L) trackL else trackL + (trackR - trackL) * ms / durationMs

    private fun fmtTime(ms: Long): String {
        val m = ms / 60_000
        val s = (ms % 60_000) / 1000f
        return String.format(Locale.US, "%d:%04.1f", m, s)
    }

    private fun fmtSize(bytes: Long): String =
        if (bytes < 1024L * 1024) String.format(Locale.US, "%d KB", max(1L, bytes / 1024))
        else String.format(Locale.US, "%.1f MB", bytes / 1048576f)

    // ------------------------------------------------------------ 触摸

    fun onTouch(e: MotionEvent, area: RectF): Boolean {
        val x = e.x
        val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = Btn.NONE
                drag = 0
                downX = x
                downY = y
                when (state) {
                    State.GENERATING -> if (cancelRect.contains(x, y)) pressed = Btn.CANCEL
                    State.PROMPT, State.FAILED -> if (pickRect.contains(x, y)) pressed = Btn.PICK
                    State.LOADING -> Unit
                    State.READY -> hitReady(x, y)
                }
                frame.invalidate()
            }

            MotionEvent.ACTION_MOVE -> {
                if (drag in 1..3) applyTrimDrag(x)
                else if (drag == 4) applyCropDrag(x, y)
            }

            MotionEvent.ACTION_UP -> {
                val b = pressed
                val d = drag
                pressed = Btn.NONE
                drag = 0
                if (d in 1..3) scheduleEstimate()
                if (d == 4) finishCropDrag()
                when (b) {
                    Btn.PICK -> if (pickRect.contains(x, y)) onPickVideo()
                    Btn.ROTATE -> if (sideRects[0].contains(x, y)) rotate()
                    Btn.CROP -> if (sideRects[1].contains(x, y)) { cropMode = !cropMode; cropDraft = null }
                    Btn.MUTE -> if (sideRects[2].contains(x, y)) toggleMute()
                    Btn.REPICK -> if (sideRects[3].contains(x, y)) onPickVideo()
                    Btn.CLEAR -> if (clearRect.contains(x, y)) { crop.set(0f, 0f, 1f, 1f); scheduleEstimate() }
                    Btn.PLAY -> if (playRect.contains(x, y)) togglePlay()
                    Btn.MAKE -> if (makeRect.contains(x, y)) make()
                    Btn.CANCEL -> if (cancelRect.contains(x, y)) cancelled = true
                    Btn.FPS -> if (chipRects[0].contains(x, y)) { fpsIdx = (fpsIdx + 1) % FPS_OPTIONS.size; scheduleEstimate() }
                    Btn.SIZE -> if (chipRects[1].contains(x, y)) { sizeIdx = (sizeIdx + 1) % SIZE_OPTIONS.size; scheduleEstimate() }
                    Btn.COLORS -> if (chipRects[2].contains(x, y)) { colorIdx = (colorIdx + 1) % COLOR_OPTIONS.size; scheduleEstimate() }
                    Btn.VIDEO ->                                     // 点一下视频：播放 / 暂停
                        if (hypot(x - downX, y - downY) < slop && videoRect.contains(x, y)) togglePlay()
                    Btn.NONE -> Unit
                }
                frame.invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                pressed = Btn.NONE
                drag = 0
                cropDraft = null
                frame.invalidate()
            }
        }
        return true
    }

    /** 编辑状态下按下：先判控件，再判时间轴，最后才是视频区域 */
    private fun hitReady(x: Float, y: Float) {
        if (!clearRect.isEmpty && clearRect.contains(x, y)) { pressed = Btn.CLEAR; return }
        for (i in 0..3) if (sideRects[i].contains(x, y)) { pressed = sideBtns[i]; return }
        if (playRect.contains(x, y)) { pressed = Btn.PLAY; return }
        if (makeRect.contains(x, y)) { pressed = Btn.MAKE; return }
        for (i in 0..2) if (chipRects[i].contains(x, y)) { pressed = chipBtns[i]; return }

        // 时间轴：就近选手柄，否则拖动播放位置
        if (durationMs > 0 && abs(y - trackCy) <= dp(18f) && x >= trackL - dp(14f) && x <= trackR + dp(14f)) {
            val dS = abs(x - xOf(startMs))
            val dE = abs(x - xOf(endMs))
            val reach = dp(22f)
            drag = when {
                dS <= reach && dS <= dE -> 1
                dE <= reach -> 2
                else -> 3
            }
            applyTrimDrag(x)
            return
        }

        // 底部控件区和右侧按钮列的空隙：不当作点视频
        if (y >= scrimTop) return
        if (x >= sideRects[0].left - dp(6f) && y <= sideRects[3].bottom + dp(6f)) return

        if (videoRect.contains(x, y)) {
            if (cropMode) {
                drag = 4
                anchorX = x.coerceIn(videoRect.left, videoRect.right)
                anchorY = y.coerceIn(videoRect.top, videoRect.bottom)
                cropDraft = RectF()
            } else {
                pressed = Btn.VIDEO
            }
        }
    }

    private fun applyTrimDrag(x: Float) {
        if (durationMs <= 0L || trackR <= trackL) return
        val ratio = ((x - trackL) / (trackR - trackL)).coerceIn(0f, 1f)
        val ms = (ratio * durationMs).toLong()
        when (drag) {
            1 -> {                                         // 起点：不能晚于终点-0.5s，也不能早于终点-15s
                startMs = ms.coerceIn(max(0L, endMs - MAX_MS), endMs - MIN_MS)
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

    private fun applyCropDrag(x: Float, y: Float) {
        val cx = x.coerceIn(videoRect.left, videoRect.right)
        val cy = y.coerceIn(videoRect.top, videoRect.bottom)
        val vr = videoRect
        val d = cropDraft ?: return
        d.set(
            (min(anchorX, cx) - vr.left) / vr.width(), (min(anchorY, cy) - vr.top) / vr.height(),
            (max(anchorX, cx) - vr.left) / vr.width(), (max(anchorY, cy) - vr.top) / vr.height()
        )
        frame.invalidate()
    }

    private fun finishCropDrag() {
        val d = cropDraft
        cropDraft = null
        cropMode = false                                   // 画完自动退出框选模式
        if (d != null && d.width() >= 0.08f && d.height() >= 0.08f) {
            crop.set(d)
            scheduleEstimate()
        }
    }
}
