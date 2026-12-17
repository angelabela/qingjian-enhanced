package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import app.qingjian.inputmethod.panel.base.PanelIcons
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.ScrollState
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.theme.Palette
import kotlin.math.abs
import kotlin.math.roundToInt

/** 工具栏图标外观设置：拖动只预览，松手一次性保存并应用，不重建键盘或工具栏。 */
@SuppressLint("ViewConstructor")
class ToolbarIconEffectsPanel(
    context: android.content.Context,
    palette: Palette,
    actions: PanelActions,
    headerHeight: Float,
) : PanelView(context, palette, actions, headerHeight) {
    private val card = RectF()
    private val scroll = scrollable(false) { x, y ->
        x >= card.left && x <= card.right && y >= card.top + ink.dp(38f) && y <= card.bottom
    }
    private var activeSlider = -1

    private val labels = listOf("图标饱和度", "图标亮度", "图标大小", "图标柔和光晕", "图标色相")
    private val keys = listOf(
        Settings.KEY_TOOLBAR_ICON_SATURATION,
        Settings.KEY_TOOLBAR_ICON_BRIGHTNESS,
        Settings.KEY_TOOLBAR_ICON_SIZE,
        Settings.KEY_TOOLBAR_ICON_GLOW,
        Settings.KEY_TOOLBAR_ICON_HUE,
    )
    private val ranges = listOf(0..200, 40..160, 70..130, 0..200, 0..360)
    // 拖动期间只改内存预览值；松手时才写入 SharedPreferences，避免每帧触发设置监听和面板重绘链。
    private val previewValues = IntArray(labels.size) { Int.MIN_VALUE }

    private fun value(index: Int): Int {
        val range = ranges[index]
        return Settings.preferences(context).getInt(keys[index], if (index == 4) 0 else 100).coerceIn(range.first, range.last)
    }

    private fun displayValue(index: Int): Int =
        previewValues[index].takeIf { it != Int.MIN_VALUE } ?: value(index)

    private fun updateValue(index: Int, raw: Int, refreshNow: Boolean = true) {
        val range = ranges[index]
        val next = raw.coerceIn(range.first, range.last)
        if (next == value(index)) return
        Settings.preferences(context).edit().putInt(keys[index], next).apply()
        previewValues[index] = Int.MIN_VALUE
        if (refreshNow) actions.refreshTextEffects()
        invalidate()
    }

    private fun updateSlider(index: Int, x: Float) {
        val left = card.left + ink.dp(18f)
        val right = card.right - ink.dp(18f)
        val fraction = ((x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val range = ranges[index]
        val next = (range.first + fraction * (range.last - range.first)).roundToInt()
        if (displayValue(index) == next) return
        previewValues[index] = next
        invalidate()
    }

    private fun finishSlider(index: Int, commit: Boolean) {
        val preview = previewValues[index]
        previewValues[index] = Int.MIN_VALUE
        if (commit && preview != Int.MIN_VALUE && preview != value(index)) {
            Settings.preferences(context).edit().putInt(keys[index], preview).apply()
            actions.refreshTextEffects()
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        drawHeader(canvas, null, PanelIcons.Icon.SETTINGS)
        ink.text(canvas, "图标栏效果", 16f, palette.text, width * 0.5f, headerHeight * 0.5f)
        card.set(ink.dp(10f), headerHeight, width - ink.dp(10f), height - ink.dp(8f))
        ink.round(canvas, card, 16f, palette.surface)
        ink.textStart(canvas, "拖动调整数值，松手后同步应用；避免面板抖动", 11f, palette.gloss,
            card.left + ink.dp(14f), card.top + ink.dp(25f), card.right - ink.dp(12f))

        val rowTop = card.top + ink.dp(42f)
        val rowStep = ink.dp(54f)
        val viewportBottom = card.bottom - ink.dp(8f)
        scroll.max = (labels.size * rowStep - (viewportBottom - rowTop)).coerceAtLeast(0f)
        canvas.save()
        canvas.clipRect(card.left, rowTop, card.right, viewportBottom)
        canvas.translate(0f, -scroll.offset)
        labels.forEachIndexed { index, label ->
            val top = rowTop + index * rowStep
            val range = ranges[index]
            val current = displayValue(index)
            val left = card.left + ink.dp(18f)
            val right = card.right - ink.dp(18f)
            val trackY = top + ink.dp(39f)
            ink.textStart(canvas, label, 12f, palette.text, left, top + ink.dp(16f), right - ink.dp(54f))
            ink.text(canvas, if (index == 4) "${current}°" else "${current}%", 11f, palette.brand, right - ink.dp(2f), top + ink.dp(16f))
            val fraction = (current - range.first).toFloat() / (range.last - range.first).coerceAtLeast(1)
            ink.fill.style = Paint.Style.STROKE
            ink.fill.strokeCap = Paint.Cap.ROUND
            ink.fill.strokeWidth = ink.dp(4f)
            ink.fill.color = palette.faint
            canvas.drawLine(left, trackY, right, trackY, ink.fill)
            ink.fill.color = palette.brand
            canvas.drawLine(left, trackY, left + (right - left) * fraction, trackY, ink.fill)
            ink.fill.style = Paint.Style.FILL
            canvas.drawCircle(left + (right - left) * fraction, trackY, ink.dp(6f), ink.fill)
        }
        canvas.restore()
    }

    override fun accessibilityElements(): List<AccessibilityElement> {
        val rowTop = card.top + ink.dp(42f) - scroll.offset
        val rowStep = ink.dp(54f)
        val left = card.left + ink.dp(18f)
        val right = card.right - ink.dp(18f)
        val elements = labels.mapIndexed { index, label ->
            val range = ranges[index]
            AccessibilityElement(
                "$label，${value(index)}${if (index == 4) "度" else "%"}",
                RectF(left, rowTop + index * rowStep + ink.dp(25f), right,
                    rowTop + index * rowStep + ink.dp(50f)),
                rangeMin = range.first.toFloat(),
                rangeMax = range.last.toFloat(),
                rangeCurrent = value(index).toFloat(),
                onSetProgress = { next -> updateValue(index, next.roundToInt()) },
                virtualId = 35000 + index,
            )
        }.filter { RectF.intersects(it.bounds, RectF(card.left, card.top + ink.dp(38f), card.right, card.bottom)) }
        return elements + listOfNotNull(
            accessibilityScrollElement(
                "图标栏效果设置列表，可滚动",
                RectF(card.left, card.top + ink.dp(38f), card.right, card.bottom - ink.dp(6f)),
                scroll,
                virtualId = 1000005,
            ),
        )
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (activeSlider >= 0) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> updateSlider(activeSlider, event.x)
                MotionEvent.ACTION_UP -> {
                    updateSlider(activeSlider, event.x)
                    finishSlider(activeSlider, commit = true)
                    activeSlider = -1
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
                MotionEvent.ACTION_CANCEL -> {
                    finishSlider(activeSlider, commit = false)
                    activeSlider = -1
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && card.contains(event.x, event.y)) {
            val rowTop = card.top + ink.dp(42f)
            val rowStep = ink.dp(54f)
            val contentY = event.y + scroll.offset
            val index = ((contentY - rowTop) / rowStep).toInt()
            val trackY = rowTop + index * rowStep + ink.dp(39f)
            if (index in labels.indices && abs(contentY - trackY) <= ink.dp(18f)) {
                activeSlider = index
                parent?.requestDisallowInterceptTouchEvent(true)
                updateSlider(index, event.x)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onTap(x: Float, y: Float) {
        if (isRightIcon(x, y)) actions.openSettings()
    }
}
