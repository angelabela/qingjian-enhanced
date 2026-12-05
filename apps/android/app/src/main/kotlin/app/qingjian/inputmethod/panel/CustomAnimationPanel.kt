package app.qingjian.inputmethod.panel

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.RectF
import app.qingjian.inputmethod.panel.animation.CustomAnimationProcessor
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.ScrollState
import app.qingjian.inputmethod.theme.Palette
import java.io.File
import java.util.concurrent.Executors

/** 自定义动画工作区：导入、选择输出格式，并通过统一帧模型转换后保存。 */
class CustomAnimationPanel(context: Context, palette: Palette, actions: PanelActions, headerHeight: Float) :
    PanelView(context, palette, actions, headerHeight) {
    private val viewport = RectF()
    private val importAnimation = RectF()
    private val importVideo = RectF()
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
        val gap = ink.dp(12f)
        val top = headerHeight + margin
        val cardHeight = ink.dp(68f)
        importAnimation.set(margin, top, panelWidth - margin, top + cardHeight)
        importVideo.set(margin, importAnimation.bottom + gap, panelWidth - margin, importAnimation.bottom + gap + cardHeight)
        val formatTop = importVideo.bottom + ink.dp(22f)
        val formatWidth = (panelWidth - margin * 2f - gap * 2f) / 3f
        formatWebp.set(margin, formatTop, margin + formatWidth, formatTop + ink.dp(46f))
        formatGif.set(formatWebp.right + gap, formatTop, formatWebp.right + gap + formatWidth, formatTop + ink.dp(46f))
        formatApng.set(formatGif.right + gap, formatTop, panelWidth - margin, formatTop + ink.dp(46f))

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
        drawAction(canvas, importVideo, "从视频制作动画", "选择视频源，视频帧采样接入中")
        ink.text(canvas, "输出格式", 13f, palette.text, importAnimation.left, formatWebp.top - ink.dp(14f))
        drawFormat(canvas, formatWebp, "WebP", FORMAT_WEBP)
        drawFormat(canvas, formatGif, "GIF", FORMAT_GIF)
        drawFormat(canvas, formatApng, "APNG", FORMAT_APNG)

        val files = sourceFiles()
        ink.text(canvas, "可转换的动画源（${files.size}）", 13f, palette.text, importAnimation.left, formatWebp.bottom + ink.dp(30f))
        if (files.isEmpty()) {
            ink.textStart(canvas, "先导入 GIF、WebP 或 PNG 动画文件", 12f, palette.faint,
                importAnimation.left, formatWebp.bottom + ink.dp(58f), width - ink.dp(32f))
        }
        sourceRows.forEach { (file, bounds) ->
            val selected = selectedSourcePath == file.absolutePath
            ink.round(canvas, bounds, 9f, if (selected) palette.accent else palette.surface)
            ink.textStart(canvas, file.name, 12f, if (selected) palette.onBrand else palette.text,
                bounds.left + ink.dp(12f), bounds.centerY(), bounds.width() - ink.dp(24f))
        }
        val canConvert = selectedSource() != null && !isProcessing
        ink.round(canvas, processBounds, 13f, if (canConvert) palette.accent else palette.surface)
        ink.text(canvas,
            if (isProcessing) "正在解码并生成…" else "转换并保存动画",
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

    private fun sourceFiles(): List<File> =
        animationDirectory.listFiles()
            ?.filter { file ->
                file.isFile && !file.name.endsWith(".part", true) &&
                    file.extension.lowercase() in IMAGE_EXTENSIONS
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
            actions.toast("请先导入一个动画文件")
            return
        }
        if (isProcessing) return
        val selectedFormat = outputFormat
        isProcessing = true
        invalidate()
        CONVERSION_EXECUTOR.execute {
            val result = runCatching {
                CustomAnimationProcessor.convert(
                    source = source,
                    outputDirectory = File(animationDirectory, "library"),
                    formatId = selectedFormat,
                )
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

    companion object {
        private const val KEY_OUTPUT_FORMAT = "output_format"
        private const val FORMAT_WEBP = "animated_webp"
        private const val FORMAT_GIF = "gif"
        private const val FORMAT_APNG = "apng"
        private const val MAX_VISIBLE_SOURCES = 5
        private val IMAGE_EXTENSIONS = setOf("gif", "webp", "png", "apng")
        private val CONVERSION_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "qingjian-animation-convert").apply { isDaemon = true }
        }
    }
}
