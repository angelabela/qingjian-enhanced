package app.qingjian.inputmethod.panel

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.RectF
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.theme.Palette
import java.io.File

/** 自定义动画工作区；源文件导入到私有目录，后续统一帧序列与编码器在此接入。 */
class CustomAnimationPanel(context: Context, palette: Palette, actions: PanelActions, headerHeight: Float) :
    PanelView(context, palette, actions, headerHeight) {
    private val importAnimation = RectF()
    private val importVideo = RectF()
    private val formatWebp = RectF()
    private val formatGif = RectF()
    private val formatApng = RectF()
    private val prefs = context.getSharedPreferences("custom_animations", Context.MODE_PRIVATE)
    private var outputFormat = prefs.getString(KEY_OUTPUT_FORMAT, FORMAT_WEBP) ?: FORMAT_WEBP
    private val animationDirectory = File(context.filesDir, "custom-animations")

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val margin = ink.dp(16f)
        val gap = ink.dp(12f)
        val top = headerHeight + margin
        val cardHeight = ink.dp(76f)
        importAnimation.set(margin, top, w - margin, top + cardHeight)
        importVideo.set(margin, importAnimation.bottom + gap, w - margin, importAnimation.bottom + gap + cardHeight)
        val formatTop = importVideo.bottom + ink.dp(22f)
        val formatWidth = (w - margin * 2f - gap * 2f) / 3f
        formatWebp.set(margin, formatTop, margin + formatWidth, formatTop + ink.dp(48f))
        formatGif.set(formatWebp.right + gap, formatTop, formatWebp.right + gap + formatWidth, formatTop + ink.dp(48f))
        formatApng.set(formatGif.right + gap, formatTop, w - margin, formatTop + ink.dp(48f))
    }

    override fun onDraw(canvas: Canvas) {
        drawHeader(canvas, null)
        drawAction(canvas, importAnimation, "导入已有动画", "GIF · Animated WebP · APNG")
        drawAction(canvas, importVideo, "从视频制作动画", "先导入视频源，后续设置时长、帧率和尺寸")
        ink.text(canvas, "输出格式", 13f, palette.text, importAnimation.left, formatWebp.top - ink.dp(14f))
        drawFormat(canvas, formatWebp, "WebP", FORMAT_WEBP)
        drawFormat(canvas, formatGif, "GIF", FORMAT_GIF)
        drawFormat(canvas, formatApng, "APNG", FORMAT_APNG)
        val imported = animationDirectory.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()
        ink.text(canvas, "已导入 ${imported.size} 个源文件", 14f, palette.text, importAnimation.left, formatWebp.bottom + ink.dp(34f))
        imported.take(3).forEachIndexed { index, file ->
            ink.textStart(canvas, file.name, 12f, palette.faint, importAnimation.left, formatWebp.bottom + ink.dp(62f + index * 25f), width - ink.dp(28f))
        }
    }

    private fun drawAction(canvas: Canvas, bounds: RectF, title: String, subtitle: String) {
        ink.round(canvas, bounds, 14f, palette.surface)
        ink.textStart(canvas, title, 15f, palette.text, bounds.left + ink.dp(16f), bounds.centerY() - ink.dp(10f), bounds.right - ink.dp(12f))
        ink.textStart(canvas, subtitle, 11f, palette.faint, bounds.left + ink.dp(16f), bounds.centerY() + ink.dp(14f), bounds.right - ink.dp(12f))
    }

    private fun drawFormat(canvas: Canvas, bounds: RectF, label: String, value: String) {
        val selected = outputFormat == value
        ink.round(canvas, bounds, 12f, if (selected) palette.accent else palette.surface)
        ink.text(canvas, label, 13f, if (selected) palette.onBrand else palette.text, bounds.centerX(), bounds.centerY(), bold = selected)
    }

    override fun accessibilityElements(): List<AccessibilityElement> = listOf(
        AccessibilityElement("导入已有动画文件", RectF(importAnimation), virtualId = 4100),
        AccessibilityElement("选择视频制作动画", RectF(importVideo), virtualId = 4101),
        AccessibilityElement("输出格式 Animated WebP", RectF(formatWebp), selected = outputFormat == FORMAT_WEBP, virtualId = 4102),
        AccessibilityElement("输出格式 GIF", RectF(formatGif), selected = outputFormat == FORMAT_GIF, virtualId = 4103),
        AccessibilityElement("输出格式 APNG", RectF(formatApng), selected = outputFormat == FORMAT_APNG, virtualId = 4104),
    )

    override fun onTap(x: Float, y: Float) {
        when {
            importAnimation.contains(x, y) -> launchPicker(false)
            importVideo.contains(x, y) -> launchPicker(true)
            formatWebp.contains(x, y) -> selectFormat(FORMAT_WEBP)
            formatGif.contains(x, y) -> selectFormat(FORMAT_GIF)
            formatApng.contains(x, y) -> selectFormat(FORMAT_APNG)
        }
    }

    private fun selectFormat(value: String) {
        outputFormat = value
        prefs.edit().putString(KEY_OUTPUT_FORMAT, value).apply()
        invalidate()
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
    }
}
