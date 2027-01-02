package app.qingjian.inputmethod.panel

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import app.qingjian.inputmethod.core.AppLog
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.view.Surface
import android.view.ViewGroup
import android.widget.FrameLayout
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.MediaExtractor
import android.media.MediaScannerConnection
import android.media.AudioAttributes
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import app.qingjian.inputmethod.panel.animation.AnimationEncodeOptions
import app.qingjian.inputmethod.panel.animation.CustomAnimationProcessor
import app.qingjian.inputmethod.panel.animation.VideoCropRegion
import app.qingjian.inputmethod.panel.animation.VideoSamplingOptions
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.ScrollState
import app.qingjian.inputmethod.theme.Palette
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** 自定义动画工作区：导入、视频采样参数、格式选择与统一编码。 */
class CustomAnimationPanel(context: Context, palette: Palette, actions: PanelActions, headerHeight: Float) :
    PanelView(context, palette, actions, headerHeight) {
    private val viewport = RectF()
    private val importAnimation = RectF()
    private val importVideo = RectF()
    private val fpsOptions = listOf(10, 15, 25)
    private val dimensionOptions = listOf(360, 480, 720)
    private val fpsBounds = fpsOptions.map { RectF() }
    private val dimensionBounds = dimensionOptions.map { RectF() }
    private val formatWebp = RectF()
    private val formatGif = RectF()
    private val formatApng = RectF()
    private val processBounds = RectF()
    private val previewBounds = RectF()
    private val timelineBounds = RectF()
    private val cropButtonBounds = RectF()
    private val playButtonBounds = RectF()
    private val muteButtonBounds = RectF()
    private val previewImageBounds = RectF()
    private val previewViewportBounds = RectF()
    private val previewImageArea = RectF()
    private var previewBufferSize: Pair<Int, Int>? = null
    private val progressFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF }
    private val cropBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ink.dp(2f)
        color = android.graphics.Color.WHITE
    }
    private var cropMode = false
    private var cropDragging = false
    private var cropStartX = 0f
    private var cropStartY = 0f
    private var cropRegion: VideoCropRegion? = null
    private var previewPlayer: MediaPlayer? = null
    private var previewTextureView: TextureView? = null
    /** 固定预览视口：裁剪视频层，避免 TextureView 越界覆盖面板。 */
    private var previewTextureContainer: FrameLayout? = null
    /** 播放时绘制在 TextureView 上方的视频信息覆盖层。 */
    private var previewInfoOverlay: View? = null
    private var previewSurface: Surface? = null
    private var previewStartPending = false
    /** 只有 TextureView 确认收到首帧后，才隐藏静态预览图。 */
    private var previewFirstFramePresented = false
    private var previewTextureLayoutPending = false
    @Volatile private var previewStreamWidth = 0
    @Volatile private var previewStreamHeight = 0
    private var previewLayoutRotation = 0
    private var previewLayoutLogKey: String? = null
    @Volatile private var previewPlaying = false
    @Volatile private var previewMuted = true
    private val previewHandler = Handler(Looper.getMainLooper())
    private val previewTick = Runnable { renderNextPreviewFrame() }
    private val resetConversionResult = Runnable {
        conversionResultMessage = null
        progressPercent = 0
        progressStage = "准备中"
        invalidate()
        notifyAccessibilityContentChanged()
    }
    private var timelineDragThumb = 0
    private var timelineDownX = 0f
    private var timelineDownStart = 0
    private var timelineDownEnd = 0
    private val timelineTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val timelineSelectedPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val timelineThumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val timelineThumbBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ink.dp(2f) }
    private val contentScroll: ScrollState = scrollable(
        horizontal = false, friction = 0.018f, elastic = true,
        contains = { x, y -> viewport.contains(x, y) },
    )

    private val prefs = context.getSharedPreferences("custom_animations", Context.MODE_PRIVATE)
    private var outputFormat = prefs.getString(KEY_OUTPUT_FORMAT, FORMAT_WEBP) ?: FORMAT_WEBP
    private var videoFps = prefs.getInt(KEY_VIDEO_FPS, 10).let { value -> value.takeIf { it in fpsOptions } ?: 10 }
    private var videoMaxDimension = prefs.getInt(KEY_VIDEO_SIZE, 480).let { value -> value.takeIf { it in dimensionOptions } ?: 480 }
    private var clipStartSeconds = prefs.getInt(KEY_CLIP_START, 0).coerceAtLeast(0)
    private var clipEndSeconds = prefs.getInt(KEY_CLIP_END, 0).coerceAtLeast(0)
    private var sourceDurationSeconds = 0
    private var previewBitmap: Bitmap? = null
    private var videoInfo: VideoInfo? = null
    /** 视频轨道方向；仅在解码输出尺寸与静态帧方向不一致时用于旋转 TextureView。 */
    private var previewVideoRotation = 0
    private var previewSourcePath: String? = null
    private var previewRequestKey: String? = null
    @Volatile private var previewDecodeGeneration = 0L
    private val sourceDirectory = File(context.filesDir, "custom-animations/sources")
    private val animationDirectory = File(context.filesDir, "custom-animations/library")
    @Volatile private var isProcessing = false
    @Volatile private var progressPercent = 0
    @Volatile private var progressStage = "准备中"
    @Volatile private var conversionResultMessage: String? = null
    private var selectedSourcePath: String? = null
    private var pendingReturnToEmoji = false
    private var contentBottom = 0f

    private data class VideoInfo(
        val fileName: String, val format: String, val codec: String,
        val resolution: String, val duration: String, val size: String, val bitrate: String,
        val audioCodec: String, val frameRate: String,
    )
    private data class VideoPreviewResult(
        val bitmap: Bitmap, val startSeconds: Int, val endSeconds: Int,
        val durationSeconds: Int, val info: VideoInfo, val rotation: Int,
    )

    override fun onBack() {
        // TextureView 预览容器是挂在 stack 上的独立兄弟 View，层级高于普通面板。
        // 先主动释放它，再切回表情页；不能依赖旧面板动画结束后的 detach 回调，
        // 否则动画被打断时预览层可能残留在最上方，遮住后续面板并影响点击。
        releasePreviewOverlay()
        actions.openPanel(PanelKind.EMOJI)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        viewport.set(0f, headerHeight, w.toFloat(), h.toFloat())
        layoutContent(w)
    }

    private fun layoutOptionGrid(bounds: List<RectF>, top: Float, columns: Int, panelWidth: Int, margin: Float) {
        val gap = ink.dp(8f)
        val width = (panelWidth - margin * 2f - gap * (columns - 1)) / columns
        bounds.forEachIndexed { index, rect ->
            val row = index / columns
            val column = index % columns
            val left = margin + column * (width + gap)
            val y = top + row * ink.dp(40f)
            rect.set(left, y, left + width, y + ink.dp(34f))
        }
    }

    private fun layoutContent(panelWidth: Int = width) {
        if (panelWidth <= 0) return
        val margin = ink.dp(16f)
        val gap = ink.dp(10f)
        val top = headerHeight + margin
        val cardHeight = ink.dp(64f)
        val actionWidth = (panelWidth - margin * 2f - gap) / 2f
        importAnimation.set(margin, top, margin + actionWidth, top + cardHeight)
        importVideo.set(importAnimation.right + gap, top, panelWidth - margin, top + cardHeight)

        var optionTop = importAnimation.bottom + ink.dp(42f)
        layoutOptionGrid(fpsBounds, optionTop, 3, panelWidth, margin)
        optionTop = fpsBounds.last().bottom + ink.dp(42f)
        layoutOptionGrid(dimensionBounds, optionTop, 3, panelWidth, margin)

        val formatTop = dimensionBounds.last().bottom + ink.dp(48f)
        val formatGap = ink.dp(8f)
        val formatWidth = (panelWidth - margin * 2f - formatGap * 2f) / 3f
        formatWebp.set(margin, formatTop, margin + formatWidth, formatTop + ink.dp(34f))
        formatGif.set(formatWebp.right + formatGap, formatTop, formatWebp.right + formatGap + formatWidth, formatTop + ink.dp(34f))
        formatApng.set(formatGif.right + formatGap, formatTop, panelWidth - margin, formatTop + ink.dp(34f))

        val files = sourceFiles()
        val importedVideo = prefs.getString(KEY_LAST_IMPORTED_VIDEO, null)
        if (importedVideo != null && files.any { it.absolutePath == importedVideo }) {
            selectedSourcePath = importedVideo
            prefs.edit().remove(KEY_LAST_IMPORTED_VIDEO).apply()
        }
        if (selectedSourcePath == null || files.none { it.absolutePath == selectedSourcePath }) {
            selectedSourcePath = files.firstOrNull()?.absolutePath
        }
        val importedAnimation = prefs.getString(KEY_LAST_IMPORTED_ANIMATION, null)
        if (importedAnimation != null) {
            prefs.edit().remove(KEY_LAST_IMPORTED_ANIMATION).apply()
            pendingReturnToEmoji = true
        }
        if (pendingReturnToEmoji) {
            pendingReturnToEmoji = false
            post { actions.openPanel(PanelKind.EMOJI) }
        }
        val selected = selectedSource()
        if (selected != null && isVideo(selected)) {
            if (previewSourcePath != selected.absolutePath) loadVideoPreview(selected)
        } else {
            stopPreviewPlayback()
            previewSourcePath = selected?.absolutePath
            previewRequestKey = null
            previewBitmap?.takeIf { !it.isRecycled }?.recycle()
            previewBitmap = null
            videoInfo = null
            previewVideoRotation = 0
            previewImageBounds.setEmpty()
            previewImageArea.setEmpty()
            cropRegion = null
            cropMode = false
        }
        val previewTop = formatApng.bottom + ink.dp(8f)
        val videoHeight = ink.dp(220f)
        previewViewportBounds.set(0f, previewTop, panelWidth.toFloat(), previewTop + videoHeight)
        // 左侧为独立视频信息栏，右侧视频保持固定预览高度并按源视频宽高比计算显示宽度。
        val availablePreviewWidth = (panelWidth - margin * 2f).coerceAtLeast(1f)
        val sourceFrame = previewBitmap?.takeIf { !it.isRecycled }
        val sourceRatio = sourceFrame?.let { frame ->
            val rotated = previewVideoRotation == 90 || previewVideoRotation == 270
            if (rotated) frame.height.toFloat() / frame.width.coerceAtLeast(1)
            else frame.width.toFloat() / frame.height.coerceAtLeast(1)
        } ?: (16f / 9f)
        val videoAreaWidth = (videoHeight * sourceRatio).coerceAtMost(availablePreviewWidth * 0.62f)
            .coerceAtLeast(ink.dp(72f))
        val videoLeft = (panelWidth - margin - videoAreaWidth).coerceAtLeast(margin)
        previewImageArea.set(videoLeft, previewTop, panelWidth - margin, previewTop + videoHeight)
        previewBounds.set(previewViewportBounds)
        val controlGap = ink.dp(6f)
        val controlSize = ink.dp(38f)
        val controlsWidth = controlSize * 3f + controlGap * 2f
        val rowTop = previewBounds.bottom + ink.dp(12f)
        // 时间轴与三个图标统一 38dp 高，时间轴自适应占据剩余宽度。
        timelineBounds.set(margin, rowTop, panelWidth - margin - controlsWidth - ink.dp(8f), rowTop + controlSize)
        val controlsLeft = timelineBounds.right + ink.dp(8f)
        cropButtonBounds.set(controlsLeft, rowTop, controlsLeft + controlSize, rowTop + controlSize)
        playButtonBounds.set(cropButtonBounds.right + controlGap, rowTop,
            cropButtonBounds.right + controlGap + controlSize, rowTop + controlSize)
        muteButtonBounds.set(playButtonBounds.right + controlGap, rowTop,
            playButtonBounds.right + controlGap + controlSize, rowTop + controlSize)
        val processTop = timelineBounds.bottom + ink.dp(16f)
        processBounds.set(margin, processTop, panelWidth - margin, processTop + ink.dp(64f))
        contentBottom = processBounds.bottom + margin
        contentScroll.max = (contentBottom - viewport.bottom).coerceAtLeast(0f)
    }

    override fun onDraw(canvas: Canvas) {
        drawHeader(canvas, null)
        layoutContent(width)
        canvas.save()
        canvas.clipRect(viewport)
        canvas.translate(0f, -contentScroll.offset)

        drawAction(canvas, importAnimation, "导入已有动画", "GIF · Animated WebP · APNG · PNG")
        drawAction(canvas, importVideo, "从视频制作动画", "在视频时间轴选择片段，设置帧率和尺寸")
        drawSectionLabel(canvas, "采样帧率", fpsBounds.first().top - ink.dp(12f))
        fpsBounds.forEachIndexed { index, bounds ->
            drawOption(canvas, bounds, "${fpsOptions[index]} FPS", videoFps == fpsOptions[index])
        }
        drawSectionLabel(canvas, "转换清晰度（最长边）", dimensionBounds.first().top - ink.dp(12f))
        dimensionBounds.forEachIndexed { index, bounds ->
            drawOption(canvas, bounds, when (dimensionOptions[index]) { 360 -> "标准 360px"; 480 -> "高清 480px"; else -> "超清 720px" }, videoMaxDimension == dimensionOptions[index])
        }

        drawSectionLabel(canvas, "输出格式", formatWebp.top - ink.dp(14f))
        drawFormat(canvas, formatWebp, "WebP", FORMAT_WEBP)
        drawFormat(canvas, formatGif, "GIF", FORMAT_GIF)
        drawFormat(canvas, formatApng, "APNG", FORMAT_APNG)

        previewBitmap?.takeIf { !it.isRecycled }?.let { bitmap ->
            // 静态预览按原始宽高比完整适配显示区域，不裁剪、不拉伸。
            val imageArea = RectF(previewImageArea)
            val scale = minOf(imageArea.width() / bitmap.width, imageArea.height() / bitmap.height)
            val drawWidth = bitmap.width * scale
            val drawHeight = bitmap.height * scale
            val target = RectF(imageArea.centerX() - drawWidth / 2f, imageArea.centerY() - drawHeight / 2f,
                imageArea.centerX() + drawWidth / 2f, imageArea.centerY() + drawHeight / 2f)
            previewImageBounds.set(target)
            if (!previewPlaying || !previewFirstFramePresented) canvas.drawBitmap(bitmap, null, target, null)
            // 首帧真正显示后，信息只由 TextureView 上方的覆盖层绘制，避免 Canvas 与覆盖层叠出双层背景/文字。
            cropRegion?.let { canvas.drawRect(cropRectFor(it, target), cropBorderPaint) }
            drawPreviewControlIcons(canvas)
        } ?: run {
            ink.text(canvas, "视频信息", 10f, palette.faint, previewViewportBounds.left + (previewImageArea.left - previewViewportBounds.left) / 2f, previewViewportBounds.centerY())
            ink.text(canvas, "选择视频后显示预览", 12f, palette.faint, previewImageArea.centerX(), previewImageArea.centerY())
        }
        drawSectionLabel(canvas, "拖动滑块设置开始和结束时间", timelineBounds.top - ink.dp(4f))
        drawTimeline(canvas)

        val canConvert = selectedSource() != null && !isProcessing
        ink.round(canvas, processBounds, 13f, if (canConvert || isProcessing || conversionResultMessage != null) palette.accent else palette.surface)
        if (isProcessing && progressPercent > 0) {
            val fillWidth = processBounds.width() * progressPercent.coerceIn(0, 100) / 100f
            val fill = RectF(processBounds.left, processBounds.top, processBounds.left + fillWidth, processBounds.bottom)
            canvas.save()
            canvas.clipPath(android.graphics.Path().apply {
                addRoundRect(processBounds, ink.dp(13f), ink.dp(13f), android.graphics.Path.Direction.CW)
            })
            canvas.drawRect(fill, progressFillPaint)
            canvas.restore()
        }
        val buttonLabel = when {
            isProcessing -> "${progressStage}  ${progressPercent}%"
            conversionResultMessage != null -> conversionResultMessage!!
            canConvert -> "转换并添加到自定义表情"
            else -> "请先导入动画或视频"
        }
        ink.text(canvas, buttonLabel, 13f,
            if (canConvert || isProcessing || conversionResultMessage != null) palette.onBrand else palette.faint,
            processBounds.centerX(), processBounds.centerY(), bold = canConvert || isProcessing,
            maxWidth = processBounds.width() - ink.dp(20f))
        canvas.restore()
        updatePreviewTextureBounds()
    }

    private fun drawVideoInfo(canvas: Canvas, bounds: RectF, info: VideoInfo?) {
        if (info == null || bounds.isEmpty) return
        // 信息绘制在左侧独立栏位，不覆盖右侧视频画面。
        val rows = listOf("视频格式" to info.format, "视频编码" to info.codec,
            "分辨率" to info.resolution, "视频时长" to info.duration, "视频码率" to info.bitrate,
            "音频编码" to info.audioCodec, "帧率" to info.frameRate)
        val left = bounds.left + ink.dp(4f)
        // 文件大小始终作为第一行显示，避免长文件名把它挤出固定信息栏。
        val infoFontSize = 12f
        val maxChars = ((bounds.width() - ink.dp(8f)) / ink.dp(infoFontSize)).toInt().coerceAtLeast(3)
        val prefix = "文件名："
        val firstCapacity = (maxChars - prefix.length).coerceAtLeast(1)
        val nameLines = buildList {
            add(prefix + info.fileName.take(firstCapacity))
            var remaining = info.fileName.drop(firstCapacity)
            while (remaining.isNotEmpty()) {
                add(remaining.take(maxChars))
                remaining = remaining.drop(maxChars)
            }
        }
        var baseline = bounds.top + ink.dp(17f)
        val nameLineHeight = ink.dp(16f)
        val rowLineHeight = ink.dp(15f)
        canvas.save()
        canvas.clipRect(bounds)
        ink.textStart(canvas, "大小：" + info.size, 10.5f, palette.text,
            left, baseline, bounds.right - ink.dp(4f))
        baseline += rowLineHeight
        nameLines.forEach { line ->
            ink.textStart(canvas, line, infoFontSize, palette.text, left, baseline, bounds.width() - ink.dp(8f))
            baseline += nameLineHeight
        }
        rows.forEach { row ->
            ink.textStart(canvas, "${row.first}：${row.second}", infoFontSize, palette.text, left, baseline, bounds.width() - ink.dp(8f))
            baseline += rowLineHeight
        }
        canvas.restore()
    }

    private fun drawPreviewControlIcons(canvas: Canvas) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.FILL }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill.color; style = Paint.Style.STROKE; strokeWidth = ink.dp(1.8f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        ink.round(canvas, cropButtonBounds, 9f, if (cropMode) palette.accent else palette.keyShadow)
        ink.round(canvas, playButtonBounds, 9f, palette.keyShadow)
        ink.round(canvas, muteButtonBounds, 9f, palette.keyShadow)
        val cx = cropButtonBounds.centerX(); val cy = cropButtonBounds.centerY(); val r = ink.dp(7f)
        canvas.drawLine(cx-r,cy-r/2,cx-r,cy-r,stroke); canvas.drawLine(cx-r,cy-r,cx-r/2,cy-r,stroke)
        canvas.drawLine(cx+r/2,cy-r,cx+r,cy-r,stroke); canvas.drawLine(cx+r,cy-r,cx+r,cy-r/2,stroke)
        canvas.drawLine(cx-r,cy+r/2,cx-r,cy+r,stroke); canvas.drawLine(cx-r,cy+r,cx-r/2,cy+r,stroke)
        canvas.drawLine(cx+r/2,cy+r,cx+r,cy+r,stroke); canvas.drawLine(cx+r,cy+r,cx+r,cy+r/2,stroke)
        val px=playButtonBounds.centerX(); val py=playButtonBounds.centerY()
        if (previewPlaying) {
            canvas.drawRect(px-ink.dp(5f),py-ink.dp(7f),px-ink.dp(1f),py+ink.dp(7f),fill)
            canvas.drawRect(px+ink.dp(1f),py-ink.dp(7f),px+ink.dp(5f),py+ink.dp(7f),fill)
        } else {
            val path=android.graphics.Path().apply { moveTo(px-ink.dp(5f),py-ink.dp(8f)); lineTo(px+ink.dp(7f),py); lineTo(px-ink.dp(5f),py+ink.dp(8f)); close() }
            canvas.drawPath(path,fill)
        }
        val mx=muteButtonBounds.centerX(); val my=muteButtonBounds.centerY()
        // 音量图标收进按钮安全区，避免扬声器与静音斜线被圆角按钮边缘裁掉。
        // 图标采用更紧凑的居中扬声器轮廓，并把静音斜线完全收在 38dp 按钮的安全区内。
        val speaker=android.graphics.Path().apply {
            moveTo(mx-ink.dp(5.5f),my-ink.dp(2.6f))
            lineTo(mx-ink.dp(2.5f),my-ink.dp(2.6f))
            lineTo(mx+ink.dp(1.2f),my-ink.dp(5.2f))
            lineTo(mx+ink.dp(1.2f),my+ink.dp(5.2f))
            lineTo(mx-ink.dp(2.5f),my+ink.dp(2.6f))
            lineTo(mx-ink.dp(5.5f),my+ink.dp(2.6f))
            close()
        }
        canvas.drawPath(speaker,fill)
        if (previewMuted) {
            canvas.drawLine(mx+ink.dp(2.4f),my-ink.dp(4.8f),mx+ink.dp(6.5f),my+ink.dp(4.8f),stroke)
        } else {
            canvas.drawArc(RectF(mx+ink.dp(1.8f),my-ink.dp(4f),mx+ink.dp(7f),my+ink.dp(4f)),-55f,110f,false,stroke)
        }
    }

    private fun drawTimeline(canvas: Canvas) {
        if (timelineBounds.isEmpty) return
        val duration = sourceDurationSeconds.coerceAtLeast(1)
        val left = timelineBounds.left + ink.dp(5f)
        val right = timelineBounds.right - ink.dp(5f)
        val width = (right - left).coerceAtLeast(1f)
        val startX = left + width * clipStartSeconds.coerceIn(0, duration).toFloat() / duration
        val endX = left + width * clipEndSeconds.coerceIn(0, duration).toFloat() / duration
        timelineTrackPaint.color = palette.faint
        timelineSelectedPaint.color = palette.accent
        timelineThumbPaint.color = palette.surface
        timelineThumbBorderPaint.color = palette.accent
        val labelY = timelineBounds.top + ink.dp(8f)
        val selectedDuration = (clipEndSeconds - clipStartSeconds).coerceAtLeast(0)
        // 三个状态统一在一行、统一颜色；时长仍以选区中心为锚点，并限制在中间栏避免文字互相覆盖。
        val columnWidth = width / 3f
        ink.text(canvas, "开始 " + formatTimelineTime(clipStartSeconds), 9.5f, palette.text,
            left + columnWidth * 0.5f, labelY, maxWidth = columnWidth - ink.dp(4f))
        ink.text(canvas, "时长 " + formatTimelineTime(selectedDuration), 9.5f, palette.text,
            ((startX + endX) / 2f).coerceIn(left + columnWidth * 1.15f, right - columnWidth * 1.15f),
            labelY, bold = true, maxWidth = columnWidth - ink.dp(4f))
        ink.text(canvas, "结束 " + formatTimelineTime(clipEndSeconds), 9.5f, palette.text,
            right - columnWidth * 0.5f, labelY, maxWidth = columnWidth - ink.dp(4f))
        val trackY = timelineBounds.top + ink.dp(29f)
        canvas.drawRoundRect(RectF(left, trackY - ink.dp(3f), right, trackY + ink.dp(3f)), ink.dp(3f), ink.dp(3f), timelineTrackPaint)
        canvas.drawRoundRect(RectF(startX, trackY - ink.dp(3f), endX, trackY + ink.dp(3f)), ink.dp(3f), ink.dp(3f), timelineSelectedPaint)
        canvas.drawCircle(startX, trackY, ink.dp(8f), timelineThumbPaint)
        canvas.drawCircle(startX, trackY, ink.dp(8f), timelineThumbBorderPaint)
        canvas.drawCircle(endX, trackY, ink.dp(8f), timelineThumbPaint)
        canvas.drawCircle(endX, trackY, ink.dp(8f), timelineThumbBorderPaint)
    }

    private fun formatTimelineTime(seconds: Int): String = String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)

    private fun timelineValueAt(x: Float): Int {
        val duration = sourceDurationSeconds.coerceAtLeast(1)
        val left = timelineBounds.left + ink.dp(5f)
        val width = (timelineBounds.width() - ink.dp(10f)).coerceAtLeast(1f)
        return (((x - left) / width).coerceIn(0f, 1f) * duration).toInt()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val contentY = event.y + contentScroll.offset
                if (cropMode && !cropButtonBounds.contains(event.x, contentY) && previewImageBounds.contains(event.x, contentY)) {
                    cropDragging = true
                    cropStartX = ((event.x - previewImageBounds.left) / previewImageBounds.width()).coerceIn(0f, 1f)
                    cropStartY = ((contentY - previewImageBounds.top) / previewImageBounds.height()).coerceIn(0f, 1f)
                    updateCropSelection(event.x, contentY)
                    return true
                }
                if (!isProcessing && sourceDurationSeconds > 0 && timelineBounds.contains(event.x, contentY)) {
                    val duration = sourceDurationSeconds.coerceAtLeast(1)
                    val left = timelineBounds.left + ink.dp(5f)
                    val width = (timelineBounds.width() - ink.dp(10f)).coerceAtLeast(1f)
                    val startX = left + width * clipStartSeconds.toFloat() / duration
                    val endX = left + width * clipEndSeconds.toFloat() / duration
                    val handleRadius = ink.dp(17f)
                    timelineDragThumb = when {
                        kotlin.math.abs(event.x - startX) <= handleRadius -> 1
                        kotlin.math.abs(event.x - endX) <= handleRadius -> 2
                        event.x in startX..endX -> 3
                        kotlin.math.abs(event.x - startX) <= kotlin.math.abs(event.x - endX) -> 1
                        else -> 2
                    }
                    timelineDownX = event.x
                    timelineDownStart = clipStartSeconds
                    timelineDownEnd = clipEndSeconds
                    updateTimelineDrag(event.x)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (cropDragging) { updateCropSelection(event.x, event.y + contentScroll.offset); return true }
                if (timelineDragThumb != 0) {
                    updateTimelineDrag(event.x)
                    return true
                }
            }
            MotionEvent.ACTION_UP -> if (cropDragging) {
                updateCropSelection(event.x, event.y + contentScroll.offset)
                cropDragging = false
                cropMode = false
                if (cropRegion != null && (cropRegion!!.right - cropRegion!!.left < 0.05f || cropRegion!!.bottom - cropRegion!!.top < 0.05f)) {
                    cropRegion = null
                    actions.toast("选区太小，已恢复完整画面")
                } else {
                    actions.toast(if (cropRegion == null) "已使用完整画面" else "已选择视频转换区域")
                }
                invalidate()
                notifyAccessibilityContentChanged()
                return true
            } else if (timelineDragThumb != 0) {
                updateTimelineDrag(event.x)
                timelineDragThumb = 0
                prefs.edit().putInt(KEY_CLIP_START, clipStartSeconds).putInt(KEY_CLIP_END, clipEndSeconds).apply()
                notifyAccessibilityContentChanged()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                if (cropDragging) { cropDragging = false; cropMode = false; invalidate(); return true }
                if (timelineDragThumb != 0) { timelineDragThumb = 0; return true }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateCropSelection(x: Float, y: Float) {
        val bounds = previewImageBounds
        if (bounds.isEmpty) return
        val currentX = ((x - bounds.left) / bounds.width()).coerceIn(0f, 1f)
        val currentY = ((y - bounds.top) / bounds.height()).coerceIn(0f, 1f)
        val left = minOf(cropStartX, currentX)
        val top = minOf(cropStartY, currentY)
        val right = maxOf(cropStartX, currentX)
        val bottom = maxOf(cropStartY, currentY)
        cropRegion = if (right > left && bottom > top) VideoCropRegion(left, top, right, bottom) else null
        invalidate()
    }

    private fun cropRectFor(region: VideoCropRegion, bounds: RectF) = RectF(
        bounds.left + bounds.width() * region.left,
        bounds.top + bounds.height() * region.top,
        bounds.left + bounds.width() * region.right,
        bounds.top + bounds.height() * region.bottom,
    )

    private fun updateTimelineDrag(x: Float) {
        val value = timelineValueAt(x)
        val maximum = sourceDurationSeconds.coerceAtLeast(1)
        if (timelineDragThumb == 1) {
            clipStartSeconds = value.coerceIn(0, (clipEndSeconds - 1).coerceAtLeast(0))
        } else if (timelineDragThumb == 2) {
            clipEndSeconds = value.coerceIn(clipStartSeconds + 1, maximum)
        } else if (timelineDragThumb == 3) {
            val range = (timelineDownEnd - timelineDownStart).coerceAtLeast(1)
            val width = (timelineBounds.width() - ink.dp(10f)).coerceAtLeast(1f)
            val delta = ((x - timelineDownX) / width * maximum).roundToInt()
            val start = (timelineDownStart + delta).coerceIn(0, (maximum - range).coerceAtLeast(0))
            clipStartSeconds = start
            clipEndSeconds = (start + range).coerceAtMost(maximum)
        }
        // 拖动起点/终点时预览对应边界帧；整体移动选区时预览选区中点。
        val previewTime = when (timelineDragThumb) {
            1 -> clipStartSeconds
            2 -> (clipEndSeconds - 1).coerceAtLeast(clipStartSeconds)
            3 -> (clipStartSeconds + clipEndSeconds) / 2
            else -> clipStartSeconds
        }
        selectedSource()?.takeIf(::isVideo)?.let { loadVideoPreview(it, previewTime) }
        invalidate()
    }
    private fun drawSectionLabel(canvas: Canvas, label: String, baseline: Float) {
        canvas.save()
        canvas.clipRect(viewport.left, viewport.top, viewport.right, viewport.bottom)
        ink.textStart(canvas, label, 12f, palette.text, ink.dp(16f), baseline, width - ink.dp(16f))
        canvas.restore()
    }

    private fun drawAction(canvas: Canvas, bounds: RectF, title: String, subtitle: String) {
        ink.round(canvas, bounds, 13f, palette.surface)
        canvas.save()
        canvas.clipRect(bounds)
        ink.textStart(canvas, title, 15f, palette.text, bounds.left + ink.dp(16f),
            bounds.centerY() - ink.dp(9f), bounds.right - ink.dp(12f))
        ink.textStart(canvas, subtitle, 11f, palette.faint, bounds.left + ink.dp(16f),
            bounds.centerY() + ink.dp(14f), bounds.right - ink.dp(12f))
        canvas.restore()
    }

    private fun drawOption(canvas: Canvas, bounds: RectF, label: String, selected: Boolean) {
        ink.round(canvas, bounds, 9f, if (selected) palette.accent else palette.surface)
        canvas.save()
        canvas.clipRect(bounds)
        ink.text(canvas, label, 11f, if (selected) palette.onBrand else palette.text,
            bounds.centerX(), bounds.centerY(), bold = selected, maxWidth = bounds.width() - ink.dp(6f))
        canvas.restore()
    }

    private fun drawFormat(canvas: Canvas, bounds: RectF, label: String, value: String) {
        val selected = outputFormat == value
        ink.round(canvas, bounds, 11f, if (selected) palette.accent else palette.surface)
        ink.text(canvas, label, 13f, if (selected) palette.onBrand else palette.text,
            bounds.centerX(), bounds.centerY(), bold = selected, maxWidth = bounds.width() - ink.dp(8f))
    }

    override fun accessibilityElements(): List<AccessibilityElement> {
        layoutContent(width)
        val offset = contentScroll.offset
        fun visible(rect: RectF) = RectF(rect).apply { offset(0f, -offset) }
        return buildList {
            add(AccessibilityElement("导入已有动画文件", visible(importAnimation), virtualId = 4100))
            add(AccessibilityElement("选择视频制作动画", visible(importVideo), virtualId = 4101))
            fpsBounds.forEachIndexed { i, bounds ->
                add(AccessibilityElement("视频采样帧率 ${fpsOptions[i]} FPS", visible(bounds),
                    selected = videoFps == fpsOptions[i], virtualId = 4140 + i))
            }
            dimensionBounds.forEachIndexed { i, bounds ->
                add(AccessibilityElement("视频输出最长边 ${dimensionOptions[i]} 像素", visible(bounds),
                    selected = videoMaxDimension == dimensionOptions[i], virtualId = 4150 + i))
            }
            add(AccessibilityElement("输出格式 Animated WebP", visible(formatWebp), selected = outputFormat == FORMAT_WEBP, virtualId = 4102))
            add(AccessibilityElement("输出格式 GIF", visible(formatGif), selected = outputFormat == FORMAT_GIF, virtualId = 4103))
            add(AccessibilityElement("输出格式 APNG", visible(formatApng), selected = outputFormat == FORMAT_APNG, virtualId = 4104))
            add(AccessibilityElement("选择视频转换区域", visible(cropButtonBounds),
                selected = cropRegion != null, enabled = previewBitmap != null, virtualId = 4162))
            add(AccessibilityElement(if (previewMuted) "取消视频静音" else "静音视频预览",
                visible(muteButtonBounds), selected = previewMuted, enabled = previewBitmap != null, virtualId = 4163))
            add(AccessibilityElement(if (previewPlaying) "暂停视频预览" else "播放视频预览",
                visible(playButtonBounds), selected = previewPlaying, enabled = previewBitmap != null, virtualId = 4164))
            add(AccessibilityElement("视频截取起点", visible(timelineBounds),
                enabled = sourceDurationSeconds > 0, rangeMin = 0f,
                rangeMax = sourceDurationSeconds.toFloat(), rangeCurrent = clipStartSeconds.toFloat(),
                onSetProgress = { value -> updateClipRange(value.toInt(), clipEndSeconds) }, virtualId = 4160))
            add(AccessibilityElement("视频截取终点", visible(timelineBounds),
                enabled = sourceDurationSeconds > 0, rangeMin = 1f,
                rangeMax = sourceDurationSeconds.toFloat(), rangeCurrent = clipEndSeconds.toFloat(),
                onSetProgress = { value -> updateClipRange(clipStartSeconds, value.toInt()) }, virtualId = 4161))
            add(AccessibilityElement(if (isProcessing) "动画转换进度 ${progressPercent}%" else conversionResultMessage ?: "转换并添加到自定义表情",
                visible(processBounds), enabled = selectedSource() != null && !isProcessing, virtualId = 4120))
        }
    }

    override fun onTap(x: Float, y: Float) {
        val contentY = y + contentScroll.offset
        when {
            importAnimation.contains(x, contentY) -> launchPicker(false)
            importVideo.contains(x, contentY) -> launchPicker(true)
            fpsBounds.indexOfFirst { it.contains(x, contentY) }.let { it >= 0 } ->
                selectVideoOption(KEY_VIDEO_FPS, fpsOptions[fpsBounds.indexOfFirst { it.contains(x, contentY) }])
            dimensionBounds.indexOfFirst { it.contains(x, contentY) }.let { it >= 0 } ->
                selectVideoOption(KEY_VIDEO_SIZE, dimensionOptions[dimensionBounds.indexOfFirst { it.contains(x, contentY) }])
            formatWebp.contains(x, contentY) -> selectFormat(FORMAT_WEBP)
            formatGif.contains(x, contentY) -> selectFormat(FORMAT_GIF)
            formatApng.contains(x, contentY) -> selectFormat(FORMAT_APNG)

            muteButtonBounds.contains(x, contentY) -> togglePreviewMute()
            playButtonBounds.contains(x, contentY) -> togglePreviewPlayback()
            cropButtonBounds.contains(x, contentY) -> {
                cropMode = !cropMode
                cropDragging = false
                if (cropMode) {
                    cropRegion = null
                    actions.toast("请在视频画面内拖动，框选要转换的区域")
                }
                invalidate()
                notifyAccessibilityContentChanged()
            }
            processBounds.contains(x, contentY) -> convertSelected()
            else -> Unit
        }
    }

    private fun formatFileSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.2f MB", bytes / (1024f * 1024f))
        bytes >= 1024L -> String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024f)
        else -> "$bytes B"
    }

    private fun selectVideoOption(key: String, value: Int) {
        when (key) {
            KEY_VIDEO_FPS -> videoFps = value
            KEY_VIDEO_SIZE -> videoMaxDimension = value
        }
        prefs.edit().putInt(key, value).apply()
        invalidate()
    }

    private fun updateClipRange(start: Int, end: Int) {
        val maximum = sourceDurationSeconds.takeIf { it > 0 } ?: maxOf(end, start + 1)
        clipStartSeconds = start.coerceIn(0, (maximum - 1).coerceAtLeast(0))
        clipEndSeconds = end.coerceIn(clipStartSeconds + 1, maximum)
        prefs.edit().putInt(KEY_CLIP_START, clipStartSeconds).putInt(KEY_CLIP_END, clipEndSeconds).apply()
        selectedSource()?.takeIf(::isVideo)?.let(::loadVideoPreview)
        invalidate()
        notifyAccessibilityContentChanged()
    }

    private fun loadVideoPreview(file: File, frameTimeSeconds: Int = clipStartSeconds) {
        if (!file.isFile || !isVideo(file)) return
        if (previewSourcePath != file.absolutePath) {
            stopPreviewPlayback()
            cropRegion = null
            cropMode = false
        }
        val requestedStart = clipStartSeconds
        val requestedEnd = clipEndSeconds
        val requestedDuration = DEFAULT_CLIP_SECONDS
        val requestedFrameTime = frameTimeSeconds.coerceIn(
            requestedStart, (requestedEnd - 1).coerceAtLeast(requestedStart),
        )
        val requestKey = "${file.absolutePath}:${requestedStart}:${requestedEnd}:${requestedFrameTime}:${requestedDuration}"
        if (previewRequestKey == requestKey) return
        // 起止点或拖动位置变化后停止旧预览；独立预览线程避免阻塞 GIF 编码任务。
        stopPreviewPlayback()
        previewRequestKey = requestKey
        val generation = ++previewDecodeGeneration
        PREVIEW_EXECUTOR.execute {
            if (generation != previewDecodeGeneration) return@execute
            val decoded = runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.absolutePath)
                    val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()?.takeIf { it > 0L } ?: error("无法读取视频时长")
                    val maximumSeconds = kotlin.math.ceil(durationMs / 1000.0).toInt().coerceAtLeast(1)
                    val startSeconds = requestedStart.coerceIn(0, maximumSeconds - 1)
                    val endSeconds = if (requestedEnd > startSeconds) {
                        requestedEnd.coerceIn(startSeconds + 1, maximumSeconds)
                    } else {
                        (startSeconds + requestedDuration).coerceIn(startSeconds + 1, maximumSeconds)
                    }
                    val previewTime = requestedFrameTime.coerceIn(0, maximumSeconds - 1)
                    val original = retriever.getFrameAtTime(
                        previewTime * 1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST,
                    ) ?: error("无法解码视频预览帧")
                    val frameWidth = original.width
                    val frameHeight = original.height
                    val scale = minOf(1f, 480f / maxOf(frameWidth, frameHeight).toFloat())
                    val bitmap = if (scale < 1f) {
                        Bitmap.createScaledBitmap(
                            original,
                            (original.width * scale).toInt().coerceAtLeast(1),
                            (original.height * scale).toInt().coerceAtLeast(1),
                            true,
                        ).also { if (it !== original) original.recycle() }
                    } else original
                    val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: frameWidth
                    val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: frameHeight
                    val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    val displayWidth = if (rotation == 90 || rotation == 270) height else width
                    val displayHeight = if (rotation == 90 || rotation == 270) width else height
                    val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
                    var codecMime: String? = null
                    var audioMime: String? = null
                    var trackFrameRate: Float? = null
                    var trackBitrate: Long? = null
                    runCatching {
                        val extractor = MediaExtractor()
                        try {
                            extractor.setDataSource(file.absolutePath)
                            for (index in 0 until extractor.trackCount) {
                                val trackFormat = extractor.getTrackFormat(index)
                                val trackMime = trackFormat.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                                if (trackMime.startsWith("video/") && codecMime == null) {
                                    codecMime = trackMime
                                    trackFrameRate = runCatching {
                                        trackFormat.getInteger(android.media.MediaFormat.KEY_FRAME_RATE).toFloat()
                                    }.getOrNull()
                                    trackBitrate = runCatching {
                                        trackFormat.getInteger(android.media.MediaFormat.KEY_BIT_RATE).toLong()
                                    }.getOrNull()
                                } else if (trackMime.startsWith("audio/") && audioMime == null) {
                                    audioMime = trackMime
                                }
                            }
                        } finally {
                            extractor.release()
                        }
                    }
                    val codecLabel = when (codecMime?.lowercase()) {
                        "video/avc" -> "H.264 / AVC"
                        "video/hevc" -> "H.265 / HEVC"
                        "video/av01" -> "AV1"
                        "video/mp4v-es" -> "MPEG-4"
                        "video/x-vnd.on2.vp9" -> "VP9"
                        "video/x-vnd.on2.vp8" -> "VP8"
                        else -> codecMime?.substringAfter("/")?.uppercase() ?: "未知"
                    }
                    val audioLabel = when (audioMime?.lowercase()) {
                        "audio/mp4a-latm" -> "AAC"
                        "audio/mpeg" -> "MP3"
                        "audio/opus" -> "Opus"
                        "audio/vorbis" -> "Vorbis"
                        "audio/ac3" -> "AC-3"
                        "audio/eac3" -> "E-AC-3"
                        "audio/flac" -> "FLAC"
                        else -> audioMime?.substringAfter("/")?.uppercase() ?: "无音轨 / 未知"
                    }
                    val info = VideoInfo(
                        fileName = file.name,
                        format = file.extension.uppercase().ifBlank { "未知" },
                        codec = codecLabel,
                        resolution = "${displayWidth}×${displayHeight}",
                        duration = formatTimelineTime(maximumSeconds),
                        size = formatFileSize(file.length()),
                        bitrate = (bitrate?.takeIf { it > 0 } ?: trackBitrate?.takeIf { it > 0 })
                            ?.let { "${it / 1000} kbps" } ?: "未知",
                        audioCodec = audioLabel,
                        frameRate = trackFrameRate?.takeIf { it > 0f }
                            ?.let { String.format(java.util.Locale.ROOT, "%.2f FPS", it) } ?: "未知",
                    )
                    VideoPreviewResult(bitmap, startSeconds, endSeconds, maximumSeconds, info, rotation)
                } finally {
                    runCatching { retriever.release() }
                }
            }.getOrNull()
            post {
                if (selectedSourcePath == file.absolutePath &&
                    previewRequestKey == requestKey && generation == previewDecodeGeneration) {
                    decoded?.let { preview ->
                        previewBitmap?.takeIf { !it.isRecycled }?.recycle()
                        previewBitmap = preview.bitmap
                        previewSourcePath = file.absolutePath
                        videoInfo = preview.info
                        previewVideoRotation = preview.rotation
                        sourceDurationSeconds = preview.durationSeconds
                        val startSeconds = preview.startSeconds
                        val endSeconds = preview.endSeconds
                        clipStartSeconds = startSeconds
                        clipEndSeconds = endSeconds
                        prefs.edit().putInt(KEY_CLIP_START, startSeconds).putInt(KEY_CLIP_END, endSeconds).apply()
                    }
                    invalidate()
                    notifyAccessibilityContentChanged()
                } else decoded?.bitmap?.takeIf { !it.isRecycled }?.recycle()
            }
        }
    }

    private fun togglePreviewMute() {
        previewMuted = !previewMuted
        runCatching { previewPlayer?.setVolume(if (previewMuted) 0f else 1f, if (previewMuted) 0f else 1f) }
        actions.toast(if (previewMuted) "视频预览已静音" else "视频预览已取消静音")
        invalidate()
    }

    private fun togglePreviewPlayback() {
        if (previewPlaying) {
            pausePreviewPlayback()
            return
        }
        val source = selectedSource()?.takeIf(::isVideo) ?: run {
            actions.toast("请先选择视频")
            return
        }
        val existing = previewPlayer
        if (existing != null) {
            runCatching {
                if (existing.currentPosition >= clipEndSeconds * 1000) existing.seekTo(clipStartSeconds * 1000)
                val surface = previewSurface
                if (surface == null) {
                    previewStartPending = true
                } else {
                    // 同一 Surface 上暂停恢复时保留已确认的首帧状态，避免静态图重新覆盖视频。
                    existing.setSurface(surface)
                    AppLog.info("[VIDEO_PREVIEW_SURFACE] existing player surface attached valid=${surface.isValid} firstFramePresented=$previewFirstFramePresented")
                    existing.start()
                    previewPlaying = true
                    previewHandler.removeCallbacks(previewTick)
                    previewHandler.post(previewTick)
                }
            }.onFailure { error ->
                stopPreviewPlayback()
                actions.toast("视频预览无法播放：${error.message ?: "未知错误"}")
            }
            updatePreviewTextureBounds()
            invalidate()
            return
        }
        PREVIEW_EXECUTOR.execute {
            val player = MediaPlayer()
            val result = runCatching {
                player.setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build())
                player.setDataSource(source.absolutePath)
                // 明确要求解码画面完整适配 Surface，禁止 MediaPlayer 使用裁剪填充模式。
                player.setOnVideoSizeChangedListener { _, videoWidth, videoHeight ->
                    AppLog.info("[VIDEO_PREVIEW_SURFACE] videoSizeChanged=${videoWidth}x${videoHeight}")
                    if (videoWidth > 0 && videoHeight > 0 &&
                        (previewStreamWidth != videoWidth || previewStreamHeight != videoHeight)
                    ) {
                        previewStreamWidth = videoWidth
                        previewStreamHeight = videoHeight
                        post {
                            if (selectedSourcePath == source.absolutePath) updatePreviewTextureBounds()
                        }
                    }
                }
                player.setOnInfoListener { _, what, extra ->
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                        AppLog.info("[VIDEO_PREVIEW_SURFACE] mediaPlayer videoRenderingStart extra=$extra")
                        // MediaPlayer 的信息回调线程不保证是主线程；切回宿主 View 线程更新绘制状态。
                        // Rendering-start only means the decoder began rendering; it does not
                        // prove that TextureView received a frame. Keep the static preview until
                        // onSurfaceTextureUpdated() confirms an actual texture update.
                        post {
                            if (previewPlayer === player && previewPlaying) {
                                AppLog.info("[VIDEO_PREVIEW_SURFACE] renderingStartedAwaitingTextureFrame " +
                                    "surfaceValid=${previewSurface?.isValid} textureAttached=${previewTextureView?.isAttachedToWindow}")
                            }
                        }
                    }
                    false
                }
                player.setOnErrorListener { _, what, extra ->
                    AppLog.error("[VIDEO_PREVIEW_SURFACE] mediaPlayer error what=$what extra=$extra")
                    false
                }
                player.setVolume(if (previewMuted) 0f else 1f, if (previewMuted) 0f else 1f)
                player.prepare()
                // 必须在 prepare 后设置；部分系统会在 prepare 时重置视频缩放模式。
                player.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT)
                player.seekTo(clipStartSeconds * 1000)
            }
            post {
                if (!isAttachedToWindow || selectedSourcePath != source.absolutePath || result.isFailure) {
                    runCatching { player.release() }
                    result.exceptionOrNull()?.let { actions.toast("视频预览无法播放：${it.message ?: "未知错误"}") }
                } else {
                    previewPlayer = player
                    previewFirstFramePresented = false
                    previewStreamWidth = player.videoWidth.coerceAtLeast(0)
                    previewStreamHeight = player.videoHeight.coerceAtLeast(0)
                    val surface = previewSurface
                    if (surface == null) {
                        previewStartPending = true
                    } else {
                        previewFirstFramePresented = false
                        player.setSurface(surface)
                        AppLog.info("[VIDEO_PREVIEW_SURFACE] new player surface attached valid=${surface.isValid}")
                        player.start()
                        previewPlaying = true
                        previewHandler.removeCallbacks(previewTick)
                        previewHandler.post(previewTick)
                    }
                    updatePreviewTextureBounds()
                    invalidate()
                }
            }
        }
    }

    private fun pausePreviewPlayback() {
        previewPlaying = false
        previewHandler.removeCallbacks(previewTick)
        runCatching { previewPlayer?.pause() }
        previewInfoOverlay?.alpha = if (videoInfo != null) 1f else 0f
        invalidate()
    }

    private fun stopPreviewPlayback() {
        previewPlaying = false
        previewStartPending = false
        previewFirstFramePresented = false
        previewHandler.removeCallbacks(previewTick)
        previewTextureView?.alpha = 0f
        val player = previewPlayer
        previewPlayer = null
        previewBufferSize = null
        previewStreamWidth = 0
        previewStreamHeight = 0
        previewLayoutRotation = 0
        previewLayoutLogKey = null
        previewTextureView?.setTransform(null)
        previewInfoOverlay?.alpha = if (videoInfo != null) 1f else 0f
        if (player != null) runCatching { player.release() }
    }

    private fun renderNextPreviewFrame() {
        if (!previewPlaying) return
        val player = previewPlayer ?: return
        val position = runCatching { player.currentPosition }.getOrDefault(clipStartSeconds * 1000)
        if (position >= clipEndSeconds * 1000) {
            pausePreviewPlayback()
            return
        }
        // MediaPlayer 将解码后的视频帧直接送入 TextureView 的 Surface；
        // 此处只检查选段终点，不再每 90ms 重建 Retriever 抽一张静态图。
        previewHandler.postDelayed(previewTick, 33L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val host = parent as? ViewGroup ?: return
        if (previewTextureView != null) return
        val texture = TextureView(context).apply {
            isOpaque = false
            clipToOutline = false
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            visibility = View.VISIBLE
            alpha = 0f
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surfaceTexture: android.graphics.SurfaceTexture, width: Int, height: Int) {
                    previewSurface?.release()
                    previewSurface = Surface(surfaceTexture)
                    AppLog.info("[VIDEO_PREVIEW_SURFACE] surfaceAvailable=${width}x${height} valid=${previewSurface?.isValid} player=${previewPlayer != null}")
                    previewBufferSize = null
                    previewPlayer?.let { player ->
                        val bufferWidth = player.videoWidth.takeIf { it > 0 } ?: previewStreamWidth
                        val bufferHeight = player.videoHeight.takeIf { it > 0 } ?: previewStreamHeight
                        if (bufferWidth > 0 && bufferHeight > 0) {
                            runCatching { surfaceTexture.setDefaultBufferSize(bufferWidth, bufferHeight) }
                            previewBufferSize = bufferWidth to bufferHeight
                        }
                        runCatching { player.setSurface(previewSurface) }
                                .onSuccess { AppLog.info("[VIDEO_PREVIEW_SURFACE] surface attached onAvailable valid=${previewSurface?.isValid}") }
                                .onFailure { AppLog.error("[VIDEO_PREVIEW_SURFACE] surface attach failed: ${it.stackTraceToString()}") }
                    }
                    if (previewStartPending) {
                        previewStartPending = false
                        runCatching { previewPlayer?.start() }.onSuccess {
                            AppLog.info("[VIDEO_PREVIEW_SURFACE] pending player start surfaceValid=${previewSurface?.isValid}")
                            previewFirstFramePresented = false
                            previewPlaying = true
                            previewHandler.removeCallbacks(previewTick)
                            previewHandler.post(previewTick)
                            invalidate()
                        }.onFailure { error ->
                            stopPreviewPlayback()
                            actions.toast("视频预览无法播放：${error.message ?: "未知错误"}")
                        }
                    }
                    updatePreviewTextureBounds()
                }
                // TextureView 的尺寸由 layoutPreview 单点决定；Surface 尺寸回调不再反向触发布局。
                override fun onSurfaceTextureSizeChanged(surfaceTexture: android.graphics.SurfaceTexture, width: Int, height: Int) = Unit
                override fun onSurfaceTextureUpdated(surfaceTexture: android.graphics.SurfaceTexture) {
                    if (previewPlaying && !previewFirstFramePresented) {
                        previewFirstFramePresented = true
                        // layoutPreview() initially keeps TextureView transparent until a real frame arrives.
                        // Reveal it here as well: invalidate() only redraws the Canvas and does not update View alpha.
                        val texture = previewTextureView
                        if (texture != null && previewSurface?.isValid == true && previewPlayer != null) {
                            texture.alpha = 1f
                            previewInfoOverlay?.alpha = if (videoInfo != null) 1f else 0f
                        }
                        AppLog.info("[VIDEO_PREVIEW_SURFACE] firstFramePresented texture=${width}x${height} " +
                            "surfaceValid=${previewSurface?.isValid} textureAlpha=${texture?.alpha} " +
                            "player=${previewPlayer != null} playing=$previewPlaying")
                        invalidate()
                    }
                }
                override fun onSurfaceTextureDestroyed(surfaceTexture: android.graphics.SurfaceTexture): Boolean {
                    AppLog.warn("[VIDEO_PREVIEW_SURFACE] surfaceDestroyed texture=${width}x${height} playing=$previewPlaying")
                    previewFirstFramePresented = false
                    previewStartPending = previewPlaying
                    previewPlaying = false
                    runCatching { previewPlayer?.pause() }
                    previewSurface?.release()
                    previewSurface = null
                    return true
                }
            }
        }
        previewTextureView = texture
        val previewContainer = FrameLayout(context).apply {
            clipChildren = true
            clipToPadding = true
            isClickable = false
            isFocusable = false
            elevation = maxOf(this@CustomAnimationPanel.elevation, host.elevation) + ink.dp(4f)
        }
        previewTextureContainer = previewContainer
        previewContainer.addView(texture, FrameLayout.LayoutParams(1, 1, android.view.Gravity.CENTER))
        val infoOverlay = object : View(context) {
            private val infoBounds = RectF()
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                videoInfo?.let { info ->
                    val texture = previewTextureView
                    val margin = ink.dp(8f)
                    val gap = ink.dp(10f)
                    // TextureView 位于右侧；信息栏止于视频左边缘之前，二者完全分离。
                    val videoLeft = texture?.x?.takeIf { it > 1f }
                        ?: (previewImageArea.left - previewViewportBounds.left)
                    val infoRight = (videoLeft - gap).coerceAtLeast(margin + ink.dp(24f))
                    infoBounds.set(
                        margin,
                        margin,
                        infoRight,
                        (height - margin).coerceAtLeast(margin + 1f),
                    )
                    drawVideoInfo(canvas, infoBounds, info)
                }
            }
        }.apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            alpha = 0f
        }
        previewInfoOverlay = infoOverlay
        previewContainer.addView(infoOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        ))
        host.addView(previewContainer, FrameLayout.LayoutParams(1, 1))
        AppLog.info("[VIDEO_PREVIEW_SURFACE] textureAdded clippedContainer=true " +
            "panelZ=${this.z} hostZ=${host.z} containerZ=${previewContainer.z}")
    }

    private fun updatePreviewTextureBounds() {
        val player = previewPlayer
        val videoWidth = player?.videoWidth?.takeIf { it > 0 } ?: previewStreamWidth
        val videoHeight = player?.videoHeight?.takeIf { it > 0 } ?: previewStreamHeight
        layoutPreview(videoWidth, videoHeight)
    }

    /**
     * 唯一的视频预览布局入口：
     * - 可用尺寸来自预览区域，不读取 TextureView 自身尺寸；
     * - View 尺寸负责 contain 和宽高比；
     * - TextureView 矩阵只负责必要的 90/270 度旋转，不叠加补偿缩放。
     */
    private fun layoutPreview(videoW: Int, videoH: Int) {
        val texture = previewTextureView ?: return
        val container = previewTextureContainer ?: return
        val host = container.parent as? ViewGroup ?: return
        val frame = previewBitmap?.takeIf { !it.isRecycled }
        if (frame == null || previewImageArea.isEmpty || width <= 0 || height <= 0) {
            texture.alpha = 0f
            previewInfoOverlay?.alpha = 0f
            return
        }

        // 容器尺寸等于左右信息+视频的整体预览区域；TextureView 仅占右侧视频栏。
        val availW = previewImageArea.width().roundToInt().coerceAtLeast(1)
        val availH = previewImageArea.height().roundToInt().coerceAtLeast(1)
        val containerW = previewViewportBounds.width().roundToInt().coerceAtLeast(1)
        val containerH = previewViewportBounds.height().roundToInt().coerceAtLeast(1)
        val frameW = frame.width
        val frameH = frame.height
        val frameRatio = frameW.toFloat() / frameH.coerceAtLeast(1)
        val hasVideoSize = videoW > 0 && videoH > 0
        val rawRatio = if (hasVideoSize) videoW.toFloat() / videoH else frameRatio
        val directDiff = kotlin.math.abs(rawRatio - frameRatio)
        val swappedDiff = kotlin.math.abs(1f / rawRatio - frameRatio)
        val metadataRotation = ((previewVideoRotation % 360) + 360) % 360
        val rotation = when {
            metadataRotation == 90 || metadataRotation == 270 ->
                if (swappedDiff + 0.0001f < directDiff) metadataRotation else 0
            else -> 0
        }
        previewLayoutRotation = rotation
        val sourceW = videoW.takeIf { it > 0 } ?: frameW
        val sourceH = videoH.takeIf { it > 0 } ?: frameH
        val displayW = if (rotation == 90 || rotation == 270) sourceH.toFloat() else sourceW.toFloat()
        val displayH = if (rotation == 90 || rotation == 270) sourceW.toFloat() else sourceH.toFloat()
        if (displayW <= 0f || displayH <= 0f) {
            texture.alpha = 0f
            previewInfoOverlay?.alpha = 0f
            return
        }
        val scale = minOf(availW.toFloat() / displayW, availH.toFloat() / displayH)
        val targetW = (displayW * scale).roundToInt().coerceIn(1, availW)
        val targetH = (displayH * scale).roundToInt().coerceIn(1, availH)

        val panelLocation = IntArray(2)
        val hostLocation = IntArray(2)
        getLocationInWindow(panelLocation)
        host.getLocationInWindow(hostLocation)
        val containerLeft = panelLocation[0] - hostLocation[0] + previewViewportBounds.left
        val containerTop = panelLocation[1] - hostLocation[1] + previewImageArea.top - contentScroll.offset
        val containerParams = container.layoutParams as? FrameLayout.LayoutParams ?: FrameLayout.LayoutParams(containerW, containerH)
        if (containerParams.width != containerW || containerParams.height != containerH) {
            containerParams.width = containerW; containerParams.height = containerH; container.layoutParams = containerParams
        }
        container.x = containerLeft
        container.y = containerTop
        val visibleTop = (viewport.top - (previewViewportBounds.top - contentScroll.offset)).coerceIn(0f, containerH.toFloat())
        val visibleBottom = (viewport.bottom - (previewViewportBounds.top - contentScroll.offset)).coerceIn(0f, containerH.toFloat())
        if (visibleBottom <= visibleTop) {
            container.visibility = View.INVISIBLE
            container.clipBounds = android.graphics.Rect(0, 0, 0, 0)
        } else {
            container.visibility = View.VISIBLE
            container.clipBounds = android.graphics.Rect(0, visibleTop.toInt(), containerW, visibleBottom.toInt())
        }

        val textureParams = texture.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(targetW, targetH, android.view.Gravity.CENTER)
        val textureChanged = textureParams.width != targetW || textureParams.height != targetH
        if (textureChanged) {
            textureParams.width = targetW
            textureParams.height = targetH
            texture.layoutParams = textureParams
        }
        texture.x = (previewImageArea.left - previewViewportBounds.left) + (availW - targetW) / 2f
        texture.y = (availH - targetH) / 2f
        texture.visibility = View.VISIBLE
        texture.clipToOutline = false
        texture.clipBounds = null
        previewInfoOverlay?.apply {
            alpha = if (videoInfo != null) 1f else 0f
            invalidate()
        }

        if (hasVideoSize && previewBufferSize != (videoW to videoH)) {
            runCatching { texture.surfaceTexture?.setDefaultBufferSize(videoW, videoH) }
            previewBufferSize = videoW to videoH
        }

        val logKey = "$videoW:$videoH:$rotation:$availW:$availH:$targetW:$targetH:$frameW:$frameH"
        if (previewLayoutLogKey != logKey) {
            previewLayoutLogKey = logKey
            AppLog.info("[VIDEO_PREVIEW_LAYOUT] " + "video=${videoW}x${videoH} frame=${frameW}x${frameH} rotation=$rotation " +
                "viewport=${availW}x${availH} texture=${targetW}x${targetH} container=${container.width}x${container.height}")
        }

        fun applyRotationWhenLaidOut() {
            if (!texture.isAttachedToWindow || texture.width != targetW || texture.height != targetH) return
            texture.alpha = if (previewSurface?.isValid == true && previewPlayer != null && previewFirstFramePresented) 1f else 0f
            AppLog.info("[VIDEO_PREVIEW_SURFACE] " + "textureReady size=${texture.width}x${texture.height} alpha=${texture.alpha} " +
                    "surface=${previewSurface?.isValid} player=${previewPlayer != null} playing=$previewPlaying " +
                    "firstFrame=$previewFirstFramePresented z=${texture.z}")
        }

        if (texture.width != targetW || texture.height != targetH || textureChanged) {
            if (!previewTextureLayoutPending) {
                previewTextureLayoutPending = true
                val listener = object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(
                        view: View, l: Int, t: Int, r: Int, b: Int,
                        oldL: Int, oldT: Int, oldR: Int, oldB: Int,
                    ) {
                        if (view.width == view.layoutParams.width && view.height == view.layoutParams.height) {
                            view.removeOnLayoutChangeListener(this)
                            previewTextureLayoutPending = false
                            texture.alpha = if (previewSurface?.isValid == true && previewPlayer != null && previewFirstFramePresented) 1f else 0f
                            AppLog.info("[VIDEO_PREVIEW_SURFACE] " + "textureLaidOut size=${texture.width}x${texture.height} alpha=${texture.alpha} " +
                                    "surface=${previewSurface?.isValid} player=${previewPlayer != null} playing=$previewPlaying " +
                                    "firstFrame=$previewFirstFramePresented z=${texture.z}")
                        }
                    }
                }
                texture.addOnLayoutChangeListener(listener)
                texture.requestLayout()
                texture.post {
                    if (texture.width == texture.layoutParams.width && texture.height == texture.layoutParams.height) {
                        texture.removeOnLayoutChangeListener(listener)
                        previewTextureLayoutPending = false
                        applyRotationWhenLaidOut()
                    }
                }
            }
        } else {
            applyRotationWhenLaidOut()
        }
        previewInfoOverlay?.alpha = if (videoInfo != null) 1f else 0f
    }

    /** 释放挂在面板宿主上的独立 TextureView 层，避免它越过后续面板残留显示。 */
    private fun releasePreviewOverlay() {
        stopPreviewPlayback()
        previewTextureContainer?.let { container ->
            (container.parent as? ViewGroup)?.removeView(container)
        }
        previewTextureContainer = null
        previewInfoOverlay = null
        previewTextureView = null
        previewTextureLayoutPending = false
        previewSurface?.release()
        previewSurface = null
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(resetConversionResult)
        releasePreviewOverlay()
        previewDecodeGeneration++
        previewRequestKey = null
        previewBitmap?.takeIf { !it.isRecycled }?.recycle()
        previewBitmap = null
        super.onDetachedFromWindow()
    }

    private fun sourceFiles(): List<File> =
        sourceDirectory.walkTopDown().maxDepth(2).filter { file ->
            file.isFile && !file.name.endsWith(".part", true) && isVideo(file)
        }.sortedByDescending { it.lastModified() }.toList()

    private fun selectedSource(): File? {
        val files = sourceFiles()
        return files.firstOrNull { it.absolutePath == selectedSourcePath } ?: files.firstOrNull()
    }

    private fun selectFormat(value: String) {
        outputFormat = value
        prefs.edit().putString(KEY_OUTPUT_FORMAT, value).apply()
        invalidate()
    }

    private fun convertSelected() {
        val source = selectedSource() ?: run {
            actions.toast("请先导入一个源文件")
            return
        }
        if (isProcessing) return
        val selectedFormat = outputFormat
        val encoding = AnimationEncodeOptions(
            maxOutputBytes = if (selectedFormat == FORMAT_GIF) 64 * 1024 * 1024 else AnimationEncodeOptions.MAX_OUTPUT_BYTES,
        )
        val selectedMaxDimension = videoMaxDimension
        val sampling = VideoSamplingOptions(
            durationSeconds = (clipEndSeconds - clipStartSeconds).coerceAtLeast(1),
            framesPerSecond = videoFps,
            maxDimension = selectedMaxDimension,
            startTimeMs = clipStartSeconds * 1000L,
            endTimeMs = clipEndSeconds * 1000L,
            cropRegion = cropRegion,
        )
        isProcessing = true
        removeCallbacks(resetConversionResult)
        conversionResultMessage = null
        progressPercent = 0
        progressStage = "正在读取帧"
        invalidate()
        CONVERSION_EXECUTOR.execute {
            val result = runCatching {
                val callback: (Int, String) -> Unit = { percent, stage ->
                    progressPercent = percent.coerceIn(0, 100)
                    progressStage = stage
                    postInvalidate()
                }
                val fromVideo = isVideo(source)
                val file = if (fromVideo) {
                    CustomAnimationProcessor.convertVideo(
                        source = source, outputDirectory = animationDirectory,
                        formatId = selectedFormat, samplingOptions = sampling, encodeOptions = encoding, onProgress = callback,
                    )
                } else {
                    CustomAnimationProcessor.convert(
                        source = source, outputDirectory = animationDirectory,
                        formatId = selectedFormat, onProgress = callback,
                    )
                }
                var galleryError: Throwable? = null
                val gallerySaved = if (fromVideo) {
                    runCatching { saveToSystemGallery(file) }
                        .onFailure {
                            galleryError = it
                            AppLog.error("[CUSTOM_ANIMATION_GALLERY] save failed file=${file.name}: ${it.message} ${android.util.Log.getStackTraceString(it)}")
                        }
                        .getOrDefault(false)
                } else false
                Triple(file, fromVideo, gallerySaved to galleryError)
            }
            post {
                isProcessing = false
                result.onSuccess { (file, fromVideo, galleryResult) ->
                    val (gallerySaved, galleryError) = galleryResult
                    progressPercent = 100
                    conversionResultMessage = when {
                        !fromVideo -> "转换成功 · 已添加到自定义表情"
                        gallerySaved -> "转换成功 · 自定义表情和相册均已保存"
                        else -> "已添加自定义表情 · 相册保存失败"
                    }
                    prefs.edit().putInt("$KEY_QUALITY_PREFIX${file.name}", selectedMaxDimension).apply()
                    actions.toast(
                        when {
                            !fromVideo -> "动画已添加到自定义表情：${file.name}"
                            gallerySaved -> "视频动画已添加到自定义表情，并保存到相册/Pictures/Qingjian"
                            else -> "自定义表情已保存；相册保存失败：${galleryError?.message ?: "系统存储不可用"}"
                        },
                    )
                    invalidate()
                    notifyAccessibilityContentChanged()
                    removeCallbacks(resetConversionResult)
                    postDelayed(resetConversionResult, 5_000L)
                }.onFailure { error ->
                    progressStage = "转换失败"
                    conversionResultMessage = "转换失败：${error.message ?: "未知错误"}"
                    actions.toast("动画生成失败：${error.message ?: "未知错误"}")
                    invalidate()
                    notifyAccessibilityContentChanged()
                    removeCallbacks(resetConversionResult)
                    postDelayed(resetConversionResult, 5_000L)
                }
            }
        }
    }

    /**
     * 视频转出的动画保留在自定义表情库，同时发布一份到系统公共图片库。
     * Android 10+ 使用 MediaStore pending transaction，避免相册读到半成品；
     * 旧版系统使用公共 Pictures 目录并请求媒体扫描，权限不足时不影响自定义表情保存。
     */
    private fun saveToSystemGallery(file: File): Boolean {
        require(file.isFile && file.length() > 0L) { "动画文件不存在或为空" }
        val mimeType = when (file.extension.lowercase()) {
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "png" -> "image/png"
            else -> throw IOException("不支持的动画格式：${file.extension}")
        }
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // 先写 Images 集合（相册标准读取入口）；部分 OEM 对 GIF/WebP 的 Images 插入支持不完整，
            // 再回退 Files 集合。两种路径都写入 Pictures/Qingjian，并验证 IS_PENDING 和实际字节数。
            val imageResult = runCatching {
                publishGalleryCopy(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, file, mimeType)
            }
            val savedUri = imageResult.getOrElse { imageError ->
                AppLog.warn("[CUSTOM_ANIMATION_GALLERY] Images insert failed; fallback to Files: ${imageError.message}")
                runCatching {
                    publishGalleryCopy(MediaStore.Files.getContentUri("external"), file, mimeType)
                }.getOrElse { filesError ->
                    throw IOException(
                        "图片媒体库写入失败（Images: ${imageError.message}; Files: ${filesError.message}）",
                        filesError,
                    )
                }
            }
            AppLog.info("[CUSTOM_ANIMATION_GALLERY] published uri=$savedUri name=${file.name} mime=$mimeType bytes=${file.length()}")
            return true
        }

        val pictures = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        val directory = File(pictures, "Qingjian")
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw IOException("无法创建 Pictures/Qingjian 目录")
        }
        val destination = File(directory, file.name)
        file.copyTo(destination, overwrite = true)
        if (!destination.isFile || destination.length() != file.length()) {
            throw IOException("相册文件复制校验失败")
        }
        MediaScannerConnection.scanFile(context, arrayOf(destination.absolutePath), arrayOf(mimeType), null)
        return true
    }

    /** 写入并验证一份公共媒体副本；失败时删除未发布的半成品。 */
    private fun publishGalleryCopy(
        collection: android.net.Uri,
        file: File,
        mimeType: String,
    ): android.net.Uri {
        val resolver = context.contentResolver
        val nowSeconds = System.currentTimeMillis() / 1000L
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Qingjian")
            put(MediaStore.MediaColumns.DATE_ADDED, nowSeconds)
            put(MediaStore.MediaColumns.DATE_MODIFIED, nowSeconds)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values)
            ?: throw IOException("无法创建相册媒体项目")
        var published = false
        try {
            resolver.openOutputStream(uri, "w")?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("无法打开相册文件")
            val publishValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                put(MediaStore.MediaColumns.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
            }
            resolver.update(uri, publishValues, null, null)
            val verified = resolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.IS_PENDING),
                null, null, null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) false
                else {
                    val sizeIndex = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val pendingIndex = cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                    val actualSize = if (sizeIndex >= 0) cursor.getLong(sizeIndex) else -1L
                    val pending = if (pendingIndex >= 0) cursor.getInt(pendingIndex) else 0
                    actualSize == file.length() && pending == 0
                }
            } ?: false
            if (!verified) throw IOException("相册文件发布后校验失败")
            published = true
            return uri
        } finally {
            if (!published) resolver.delete(uri, null, null)
        }
    }

    private fun launchPicker(video: Boolean) {
        // 保留制作面板归属，防止系统把文件选择器当作输入目标切换而重置回键盘。
        prefs.edit().putBoolean(KEY_PICKER_IN_PROGRESS, true).apply()
        runCatching {
            context.startActivity(Intent(context, CustomAnimationPickerActivity::class.java)
                .putExtra(CustomAnimationPickerActivity.EXTRA_VIDEO, video)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            prefs.edit().putBoolean(KEY_PICKER_IN_PROGRESS, false).apply()
            actions.toast("无法打开文件选择器：${it.message ?: "未知错误"}")
        }
    }

    private fun isVideo(file: File) = file.extension.lowercase() in VIDEO_EXTENSIONS

    companion object {
        private const val KEY_OUTPUT_FORMAT = "output_format"
        private const val KEY_LAST_IMPORTED_VIDEO = "last_imported_video_path"
        private const val KEY_PICKER_IN_PROGRESS = "picker_in_progress"
        private const val KEY_LAST_IMPORTED_ANIMATION = "last_imported_animation_path"
        private const val KEY_VIDEO_FPS = "video_frames_per_second"
        private const val KEY_VIDEO_SIZE = "video_max_dimension"
        private const val KEY_QUALITY_PREFIX = "quality_"
        private const val KEY_CLIP_START = "video_clip_start_seconds"
        private const val KEY_CLIP_END = "video_clip_end_seconds"
        private const val FORMAT_WEBP = "animated_webp"
        private const val FORMAT_GIF = "gif"
        private const val FORMAT_APNG = "apng"
        private const val DEFAULT_CLIP_SECONDS = 3
        private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "webm", "3gp", "3gpp", "mkv", "avi")
        private val SOURCE_EXTENSIONS = VIDEO_EXTENSIONS + setOf("gif", "webp", "png", "apng")
        private val PREVIEW_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "qingjian-video-preview").apply { isDaemon = true }
        }
        private val CONVERSION_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "qingjian-animation-convert").apply { isDaemon = true }
        }
    }
}