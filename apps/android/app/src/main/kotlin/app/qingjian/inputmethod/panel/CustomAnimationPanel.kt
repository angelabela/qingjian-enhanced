package app.qingjian.inputmethod.panel

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.RectF
import app.qingjian.inputmethod.panel.animation.CustomAnimationProcessor
import app.qingjian.inputmethod.panel.animation.VideoSamplingOptions
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.ScrollState
import app.qingjian.inputmethod.theme.Palette
import java.io.File
import java.util.concurrent.Executors

/** 自定义动画工作区：导入、视频采样参数、格式选择与统一编码。 */
class CustomAnimationPanel(context: Context, palette: Palette, actions: PanelActions, headerHeight: Float) :
    PanelView(context, palette, actions, headerHeight) {
    private val viewport = RectF()
    private val importAnimation = RectF()
    private val importVideo = RectF()
    private val durationOptions = listOf(2, 3, 4, 6)
    private val fpsOptions = listOf(6, 8, 10)
    private val dimensionOptions = listOf(320, 420, 480)
    private val durationBounds = durationOptions.map { RectF() }
    private val fpsBounds = fpsOptions.map { RectF() }
    private val dimensionBounds = dimensionOptions.map { RectF() }
    private val formatWebp = RectF()
    private val formatGif = RectF()
    private val formatApng = RectF()
    private val processBounds = RectF()
    private val sourceRows = ArrayList<Pair<File, RectF>>()
    private val contentScroll: ScrollState = scrollable(
        horizontal = false,
        friction = 0.018f,
        elastic = true,
        contains = { x, y -> viewport.contains(x, y) },
    )

    private val prefs = context.getSharedPreferences("custom_animations", Context.MODE_PRIVATE)
    private var outputFormat = prefs.getString(KEY_OUTPUT_FORMAT, FORMAT_WEBP) ?: FORMAT_WEBP
    private var videoDurationSeconds = prefs.getInt(KEY_VIDEO_DURATION, 3).coerceIn(2, 6)
    private var videoFps = prefs.getInt(KEY_VIDEO_FPS, 8).coerceIn(6, 10)
    private var videoMaxDimension = prefs.getInt(KEY_VIDEO_SIZE, 420).coerceIn(320, 480)
    private val animationDirectory = File(context.filesDir, "custom-animations")
    @Volatile private var isProcessing = false
    private var selectedSourcePath: String? = null
    private var contentBottom = 0f

    override fun onBack() {
        actions.openPanel(PanelKind.EMOJI)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        viewport.set(0f, headerHeight, w.toFloat(), h.toFloat())
        layoutContent(w)
    }

    private fun layoutContent(panelWidth: Int = width) {
        if (panelWidth <= 0) return
        sourceRows.clear()
        val margin = ink.dp(16f)
        val gap = ink.dp(10f)
        val top = headerHeight + margin
        val cardHeight = ink.dp(64f)
        importAnimation.set(margin, top, panelWidth - margin, top + cardHeight)
        importVideo.set(margin, importAnimation.bottom + gap, panelWidth - margin, importAnimation.bottom + gap + cardHeight)

        val optionWidth = (panelWidth - margin * 2f - ink.dp(8f) * 3f) / 4f
        var optionTop = importVideo.bottom + ink.dp(28f)
        durationBounds.forEachIndexed { index, bounds ->
            val left = margin + index * (optionWidth + ink.dp(8f))
            bounds.set(left, optionTop, left + optionWidth, optionTop + ink.dp(34f))
        }
        optionTop += ink.dp(58f)
        val fpsWidth = (panelWidth - margin * 2f - ink.dp(8f) * 2f) / 3f
        fpsBounds.forEachIndexed { index, bounds ->
            val left = margin + index * (fpsWidth + ink.dp(8f))
            bounds.set(left, optionTop, left + fpsWidth, optionTop + ink.dp(34f))
        }
        optionTop += ink.dp(58f)
        dimensionBounds.forEachIndexed { index, bounds ->
            val left = margin + index * (fpsWidth + ink.dp(8f))
            bounds.set(left, optionTop, left + fpsWidth, optionTop + ink.dp(34f))
        }

        val formatTop = dimensionBounds.last().bottom + ink.dp(48f)
        val formatWidth = (panelWidth - margin * 2f - gap * 2f) / 3f
        formatWebp.set(margin, formatTop, margin + formatWidth, formatTop + ink.dp(44f))
        formatGif.set(formatWebp.right + gap, formatTop, formatWebp.right + gap + formatWidth, formatTop + ink.dp(44f))
        formatApng.set(formatGif.right + gap, formatTop, panelWidth - margin, formatTop + ink.dp(44f))

        val files = sourceFiles()
        if (selectedSourcePath == null || files.none { it.absolutePath == selectedSourcePath }) {
            selectedSourcePath = files.firstOrNull()?.absolutePath
        }
        val listTop = formatWebp.bottom + ink.dp(42f)
        val rowHeight = ink.dp(38f)
        files.take(MAX_VISIBLE_SOURCES).forEachIndexed { index, file ->
            val rowTop = listTop + ink.dp(12f) + index * rowHeight
            sourceRows += file to RectF(margin, rowTop, panelWidth - margin, rowTop + rowHeight - ink.dp(4f))
        }
        val processTop = listTop + ink.dp(16f) + minOf(files.size, MAX_VISIBLE_SOURCES) * rowHeight
        processBounds.set(margin, processTop, panelWidth - margin, processTop + ink.dp(54f))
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
        drawAction(canvas, importVideo, "从视频制作动画", "截取时长、帧率和尺寸可调，静音导出")
        ink.text(canvas, "视频截取时长", 12f, palette.text, importAnimation.left, durationBounds.first().top - ink.dp(8f))
        durationBounds.forEachIndexed { index, bounds ->
            drawOption(canvas, bounds, "${durationOptions[index]} 秒", videoDurationSeconds == durationOptions[index])
        }
        ink.text(canvas, "采样帧率", 12f, palette.text, importAnimation.left, fpsBounds.first().top - ink.dp(8f))
        fpsBounds.forEachIndexed { index, bounds ->
            drawOption(canvas, bounds, "${fpsOptions[index]} FPS", videoFps == fpsOptions[index])
        }
        ink.text(canvas, "输出最长边", 12f, palette.text, importAnimation.left, dimensionBounds.first().top - ink.dp(8f))
        dimensionBounds.forEachIndexed { index, bounds ->
            drawOption(canvas, bounds, "${dimensionOptions[index]} px", videoMaxDimension == dimensionOptions[index])
        }

        ink.text(canvas, "输出格式", 13f, palette.text, importAnimation.left, formatWebp.top - ink.dp(14f))
        drawFormat(canvas, formatWebp, "WebP", FORMAT_WEBP)
        drawFormat(canvas, formatGif, "GIF", FORMAT_GIF)
        drawFormat(canvas, formatApng, "APNG", FORMAT_APNG)

        val files = sourceFiles()
        ink.text(canvas, "已导入源文件（${files.size}）", 13f, palette.text, importAnimation.left, formatWebp.bottom + ink.dp(30f))
        if (files.isEmpty()) {
            ink.textStart(canvas, "先导入动画文件或选择视频", 12f, palette.faint,
                importAnimation.left, formatWebp.bottom + ink.dp(58f), width - ink.dp(32f))
        }
        sourceRows.forEach { (file, bounds) ->
            val selected = selectedSourcePath == file.absolutePath
            ink.round(canvas, bounds, 9f, if (selected) palette.accent else palette.surface)
            val type = if (isVideo(file)) "视频" else file.extension.uppercase()
            ink.textStart(canvas, "[$type] ${file.name}", 12f, if (selected) palette.onBrand else palette.text,
                bounds.left + ink.dp(12f), bounds.centerY(), bounds.width() - ink.dp(24f))
        }
        val canConvert = selectedSource() != null && !isProcessing
        ink.round(canvas, processBounds, 13f, if (canConvert) palette.accent else palette.surface)
        ink.text(canvas,
            if (isProcessing) "正在采样并生成…" else "转换并保存动画",
            14f,
            if (canConvert) palette.onBrand else palette.faint,
            processBounds.centerX(),
            processBounds.centerY(),
            bold = canConvert,
        )
        canvas.restore()
    }

    private fun drawAction(canvas: Canvas, bounds: RectF, title: String, subtitle: String) {
        ink.round(canvas, bounds, 13f, palette.surface)
        ink.textStart(canvas, title, 15f, palette.text, bounds.left + ink.dp(16f), bounds.centerY() - ink.dp(9f), bounds.right - ink.dp(12f))
        ink.textStart(canvas, subtitle, 11f, palette.faint, bounds.left + ink.dp(16f), bounds.centerY() + ink.dp(14f), bounds.right - ink.dp(12f))
    }

    private fun drawOption(canvas: Canvas, bounds: RectF, label: String, selected: Boolean) {
        ink.round(canvas, bounds, 9f, if (selected) palette.accent else palette.surface)
        ink.text(canvas, label, 11f, if (selected) palette.onBrand else palette.text, bounds.centerX(), bounds.centerY(), bold = selected)
    }

    private fun drawFormat(canvas: Canvas, bounds: RectF, label: String, value: String) {
        val selected = outputFormat == value
        ink.round(canvas, bounds, 11f, if (selected) palette.accent else palette.surface)
        ink.text(canvas, label, 13f, if (selected) palette.onBrand else palette.text, bounds.centerX(), bounds.centerY(), bold = selected)
    }

    override fun accessibilityElements(): List<AccessibilityElement> {
        layoutContent(width)
        val scrollOffset = contentScroll.offset
        fun visible(rect: RectF) = RectF(rect).apply { offset(0f, -scrollOffset) }
        return buildList {
            add(AccessibilityElement("导入已有动画文件", visible(importAnimation), virtualId = 4100))
            add(AccessibilityElement("选择视频制作动画", visible(importVideo), virtualId = 4101))
            durationBounds.forEachIndexed { index, bounds ->
                add(AccessibilityElement("视频截取时长 ${durationOptions[index]} 秒", visible(bounds),
                    selected = videoDurationSeconds == durationOptions[index], virtualId = 4130 + index))
            }
            fpsBounds.forEachIndexed { index, bounds ->
                add(AccessibilityElement("视频采样帧率 ${fpsOptions[index]} FPS", visible(bounds),
                    selected = videoFps == fpsOptions[index], virtualId = 4140 + index))
            }
            dimensionBounds.forEachIndexed { index, bounds ->
                add(AccessibilityElement("视频输出最长边 ${dimensionOptions[index]} 像素", visible(bounds),
                    selected = videoMaxDimension == dimensionOptions[index], virtualId = 4150 + index))
            }
            add(AccessibilityElement("输出格式 Animated WebP", visible(formatWebp), selected = outputFormat == FORMAT_WEBP, virtualId = 4102))
            add(AccessibilityElement("输出格式 GIF", visible(formatGif), selected = outputFormat == FORMAT_GIF, virtualId = 4103))
            add(AccessibilityElement("输出格式 APNG", visible(formatApng), selected = outputFormat == FORMAT_APNG, virtualId = 4104))
            sourceRows.forEachIndexed { index, (file, bounds) ->
                add(AccessibilityElement("选择源文件 ${file.name}", visible(bounds), selected = selectedSourcePath == file.absolutePath, virtualId = 4110 + index))
            }
            add(AccessibilityElement("转换并保存动画", visible(processBounds), enabled = selectedSource() != null && !isProcessing, virtualId = 4120))
        }
    }

    override fun onTap(x: Float, y: Float) {
        val contentY = y + contentScroll.offset
        when {
            importAnimation.contains(x, contentY) -> launchPicker(false)
            importVideo.contains(x, contentY) -> launchPicker(true)
            durationBounds.indexOfFirst { it.contains(x, contentY) }.let { it >= 0 } ->
                selectVideoOption(KEY_VIDEO_DURATION, durationOptions[durationBounds.indexOfFirst { it.contains(x, contentY) }])
            fpsBounds.indexOfFirst { it.contains(x, contentY) }.let { it >= 0 } ->
                selectVideoOption(KEY_VIDEO_FPS, fpsOptions[fpsBounds.indexOfFirst { it.contains(x, contentY) }])
            dimensionBounds.indexOfFirst { it.contains(x, contentY) }.let { it >= 0 } ->
                selectVideoOption(KEY_VIDEO_SIZE, dimensionOptions[dimensionBounds.indexOfFirst { it.contains(x, contentY) }])
            formatWebp.contains(x, contentY) -> selectFormat(FORMAT_WEBP)
            formatGif.contains(x, contentY) -> selectFormat(FORMAT_GIF)
            formatApng.contains(x, contentY) -> selectFormat(FORMAT_APNG)
            processBounds.contains(x, contentY) -> convertSelected()
            else -> {
                val row = sourceRows.firstOrNull { it.second.contains(x, contentY) }
                if (row != null) {
                    selectedSourcePath = row.first.absolutePath
                    invalidate()
                    notifyAccessibilityContentChanged()
                }
            }
        }
    }

    private fun selectVideoOption(key: String, value: Int) {
        when (key) {
            KEY_VIDEO_DURATION -> videoDurationSeconds = value
            KEY_VIDEO_FPS -> videoFps = value
            KEY_VIDEO_SIZE -> videoMaxDimension = value
        }
        prefs.edit().putInt(key, value).apply()
        invalidate()
    }

    private fun sourceFiles(): List<File> =
        animationDirectory.listFiles()
            ?.filter { file ->
                file.isFile && !file.name.endsWith(".part", true) &&
                    file.extension.lowercase() in SOURCE_EXTENSIONS
            }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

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
        val source = selectedSource()
        if (source == null) {
            actions.toast("请先导入一个源文件")
            return
        }
        if (isProcessing) return
        val selectedFormat = outputFormat
        val sampling = VideoSamplingOptions(
            durationSeconds = videoDurationSeconds,
            framesPerSecond = videoFps,
            maxDimension = videoMaxDimension,
        )
        isProcessing = true
        invalidate()
        CONVERSION_EXECUTOR.execute {
            val result = runCatching {
                if (isVideo(source)) {
                    CustomAnimationProcessor.convertVideo(
                        source = source,
                        outputDirectory = File(animationDirectory, "library"),
                        formatId = selectedFormat,
                        samplingOptions = sampling,
                    )
                } else {
                    CustomAnimationProcessor.convert(
                        source = source,
                        outputDirectory = File(animationDirectory, "library"),
                        formatId = selectedFormat,
                    )
                }
            }
            post {
                isProcessing = false
                result.onSuccess { file -> actions.toast("动画已生成：${file.name}") }
                    .onFailure { error -> actions.toast("动画生成失败：${error.message ?: "未知错误"}") }
                invalidate()
                notifyAccessibilityContentChanged()
            }
        }
    }

    private fun launchPicker(video: Boolean) {
        runCatching {
            context.startActivity(Intent(context, CustomAnimationPickerActivity::class.java)
                .putExtra(CustomAnimationPickerActivity.EXTRA_VIDEO, video)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { actions.toast("无法打开文件选择器：${it.message ?: "未知错误"}") }
    }

    private fun isVideo(file: File) = file.extension.lowercase() in VIDEO_EXTENSIONS

    companion object {
        private const val KEY_OUTPUT_FORMAT = "output_format"
        private const val KEY_VIDEO_DURATION = "video_duration_seconds"
        private const val KEY_VIDEO_FPS = "video_frames_per_second"
        private const val KEY_VIDEO_SIZE = "video_max_dimension"
        private const val FORMAT_WEBP = "animated_webp"
        private const val FORMAT_GIF = "gif"
        private const val FORMAT_APNG = "apng"
        private const val MAX_VISIBLE_SOURCES = 5
        private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "webm", "3gp", "3gpp", "mkv", "avi")
        private val SOURCE_EXTENSIONS = VIDEO_EXTENSIONS + setOf("gif", "webp", "png", "apng")
        private val CONVERSION_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "qingjian-animation-convert").apply { isDaemon = true }
        }
    }
}
