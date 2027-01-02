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
        x >= card.left && x <= card.right && y >= card.top + ink.dp(72f) && y <= card.bottom
    }
    private fun capsuleEnabled(): Boolean = Settings.preferences(context)
        .getBoolean(Settings.KEY_TOOLBAR_SELECTED_SPRING_GLASS, true)
    private fun capsuleToggleBounds() = RectF(
        card.left + ink.dp(12f), card.top + ink.dp(34f),
        card.right - ink.dp(12f), card.top + ink.dp(68f),
    )
    private var activeSlider = -1

    private val labels = listOf("色相 Hue", "饱和度 Saturation", "亮度 Value", "图标大小", "柔和光晕")
    private val keys = listOf(
        Settings.KEY_TOOLBAR_ICON_HUE,
        Settings.KEY_TOOLBAR_ICON_SATURATION,
        Settings.KEY_TOOLBAR_ICON_BRIGHTNESS,
        Settings.KEY_TOOLBAR_ICON_SIZE,
        Settings.KEY_TOOLBAR_ICON_GLOW,
    )
    private val ranges = listOf(0..360, 0..200, 40..160, 70..130, 0..200)
    // 拖动期间只改内存预览值；松手时才写入 SharedPreferences，避免每帧触发设置监听和面板重绘链。
    private val previewValues = IntArray(labels.size) { Int.MIN_VALUE }

    private fun value(index: Int): Int {
        val range = ranges[index]
        return Settings.preferences(context).getInt(keys[index], if (index == 0) 0 else 100).coerceIn(range.first, range.last)
    }

    private fun displayValue(index: Int): Int =
        previewValues[index].takeIf { it != Int.MIN_VALUE } ?: value(index)

    private fun updateValue(index: Int, raw: Int, refreshNow: Boolean = true) {
        val range = ranges[index]
        val next = raw.coerceIn(range.first, range.last)
        if (next == value(index)) return
        Settings.preferences(context).edit().putInt(keys[index], next).apply()
        previewValues[index] = Int.MIN_VALUE
        if (refreshNow) actions.refreshToolbarIconEffects()
        invalidate()
    }

    private fun updateSlider(index: Int, x: Float) {
        val left = card.left + ink.dp(16f)
        val right = card.left + card.width() * 0.86f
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
            actions.refreshToolbarIconEffects()
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        drawHeader(canvas, null, PanelIcons.Icon.SETTINGS)
        ink.text(canvas, "图标栏效果", 16f, palette.text, width * 0.5f, headerHeight * 0.5f)
        card.set(ink.dp(10f), headerHeight, width - ink.dp(10f), height - ink.dp(8f))
        ink.round(canvas, card, 16f, palette.surface)
        ink.textStart(canvas, "拖动调整数值，松手后同步应用；避免面板抖动", 11f, palette.gloss,
            card.left + ink.dp(14f), card.top + ink.dp(24f), card.right - ink.dp(12f))

        val capsuleBounds = capsuleToggleBounds()
        val capsuleOn = capsuleEnabled()
        ink.round(canvas, capsuleBounds, 10f, palette.functionalKey)
        ink.textStart(canvas, "选中图标弹簧玻璃胶囊效果", 11.5f, palette.text,
            capsuleBounds.left + ink.dp(10f), capsuleBounds.centerY() + ink.dp(4f),
            capsuleBounds.right - ink.dp(62f))
        val switchRect = RectF(capsuleBounds.right - ink.dp(48f), capsuleBounds.centerY() - ink.dp(10f),
            capsuleBounds.right - ink.dp(10f), capsuleBounds.centerY() + ink.dp(10f))
        ink.round(canvas, switchRect, 10f, if (capsuleOn) palette.brand else palette.gloss)
        ink.fill.color = palette.surface
        canvas.drawCircle(if (capsuleOn) switchRect.right - ink.dp(10f) else switchRect.left + ink.dp(10f),
            switchRect.centerY(), ink.dp(7f), ink.fill)

        val rowTop = card.top + ink.dp(76f)
        val rowStep = ink.dp(46f)
        val viewportBottom = card.bottom - ink.dp(7f)
        scroll.max = (labels.size * rowStep - (viewportBottom - rowTop)).coerceAtLeast(0f)
        canvas.save()
        canvas.clipRect(card.left, card.top + ink.dp(72f), card.right, viewportBottom)
        canvas.translate(0f, -scroll.offset)
        labels.forEachIndexed { index, label ->
            val top = rowTop + index * rowStep
            val range = ranges[index]
            val current = displayValue(index)
            val left = card.left + ink.dp(16f)
            val right = card.left + card.width() * 0.66f
            val trackY = top + ink.dp(31f)
            ink.textStart(canvas, label, 11f, palette.text, left, top + ink.dp(13f), right - left - ink.dp(40f))
            ink.text(canvas, if (index == 0) "${current}°" else "${current}%", 10f, palette.brand, right, top + ink.dp(13f))
            val fraction = (current - range.first).toFloat() / (range.last - range.first).coerceAtLeast(1)
            ink.fill.style = Paint.Style.STROKE
            ink.fill.strokeCap = Paint.Cap.ROUND
            ink.fill.strokeWidth = ink.dp(6f)
            ink.fill.color = palette.faint
            canvas.drawLine(left, trackY, right, trackY, ink.fill)
            // HSV 三要素色带：色相为完整彩虹；饱和度从纯色渐变到白色；
            // 明度从当前纯色渐变到黑色。S/V 色带随当前色相联动。
            val hue = displayValue(0).toFloat().coerceIn(0f, 360f)
            val hsvColor = android.graphics.Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
            val trackColors = when (index) {
                1 -> intArrayOf(
                    // 左侧低饱和（接近灰白），右侧逐渐增强到纯色；色带方向与滑块数值一致。
                    android.graphics.Color.WHITE,
                    android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.25f, 1f)),
                    android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.5f, 1f)),
                    android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.75f, 1f)),
                    hsvColor,
                )
                2 -> intArrayOf(
                    // 左侧低亮度（暗），右侧逐渐变亮；滑块右移时图标不再反向变黑。
                    android.graphics.Color.BLACK,
                    android.graphics.Color.HSVToColor(floatArrayOf(hue, 1f, 0.25f)),
                    android.graphics.Color.HSVToColor(floatArrayOf(hue, 1f, 0.5f)),
                    android.graphics.Color.HSVToColor(floatArrayOf(hue, 1f, 0.75f)),
                    hsvColor,
                )
                0 -> intArrayOf(
                    0xFFFF0000.toInt(), 0xFFFFD400.toInt(), 0xFF00FF00.toInt(),
                    0xFF00FFFF.toInt(), 0xFF004CFF.toInt(), 0xFFB000FF.toInt(),
                    0xFFFF3030.toInt(),
                )
                else -> intArrayOf(0xFF687482.toInt(), 0xFF48C7F4.toInt())
            }
            if (index == 0) {
                // 与文字颜色 RGB 色相条使用相同色阶和独立不透明 Paint，避免复用画笔使彩虹发暗。
                val hueTrack = RectF(left, trackY - ink.dp(8f), right, trackY + ink.dp(8f))
                val huePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    alpha = 255
                    shader = android.graphics.LinearGradient(
                        left, trackY, right, trackY, trackColors, null,
                        android.graphics.Shader.TileMode.CLAMP,
                    )
                }
                canvas.drawRoundRect(hueTrack, ink.dp(6f), ink.dp(6f), huePaint)
                huePaint.shader = null
                huePaint.style = Paint.Style.STROKE
                huePaint.strokeWidth = ink.dp(1f)
                huePaint.color = palette.text
                canvas.drawRoundRect(hueTrack, ink.dp(6f), ink.dp(6f), huePaint)
            } else {
                ink.fill.shader = android.graphics.LinearGradient(
                    left, trackY, right, trackY, trackColors, null,
                    android.graphics.Shader.TileMode.CLAMP,
                )
                canvas.drawLine(left, trackY, right, trackY, ink.fill)
                ink.fill.shader = null
            }
            ink.fill.style = Paint.Style.FILL
            // 明确的白色圆形滑块加深色描边，避免在高饱和色带上看不清位置。
            val thumbX = left + (right - left) * fraction
            ink.fill.color = android.graphics.Color.WHITE
            canvas.drawCircle(thumbX, trackY, ink.dp(7.5f), ink.fill)
            ink.fill.color = android.graphics.Color.BLACK
            ink.fill.style = Paint.Style.STROKE
            ink.fill.strokeWidth = ink.dp(1.5f)
            canvas.drawCircle(thumbX, trackY, ink.dp(7.5f), ink.fill)
            ink.fill.style = Paint.Style.FILL
        }
        canvas.restore()
        // 预览与 Toolbar.syncToolbarIconEffects 使用完全相同的颜色矩阵，
        // 避免面板 HSV 着色与工具栏 ColorMatrix 着色出现色相/亮度偏差。
        val previewCx = card.left + card.width() * 0.82f
        val previewCy = rowTop + labels.size * rowStep * 0.5f
        val saturation = displayValue(1)
        val brightness = displayValue(2)
        val hue = displayValue(0)
        val bright = brightness / 100f
        val baseHsv = FloatArray(3)
        android.graphics.Color.colorToHSV(palette.text, baseHsv)
        val colorMatrix = if (hue != 0 || saturation != 100) {
            // 预览图标通常是灰阶文字色，RGB 色相旋转无法让灰色产生色彩；改用亮度映射到目标色相。
            val brandHsv = FloatArray(3)
            android.graphics.Color.colorToHSV(palette.brand, brandHsv)
            val targetHue = if (hue != 0) hue.toFloat().coerceIn(0f, 360f) else
                if (baseHsv[1] > 0.06f) baseHsv[0] else brandHsv[0]
            val baseSaturation = if (baseHsv[1] > 0.06f) baseHsv[1] else brandHsv[1].coerceAtLeast(0.72f)
            val tint = android.graphics.Color.HSVToColor(
                floatArrayOf(targetHue, (baseSaturation * saturation / 100f).coerceIn(0f, 1f), 1f),
            )
            val red = android.graphics.Color.red(tint) / 255f * bright
            val green = android.graphics.Color.green(tint) / 255f * bright
            val blue = android.graphics.Color.blue(tint) / 255f * bright
            android.graphics.ColorMatrix(floatArrayOf(
                0.213f * red, 0.715f * red, 0.072f * red, 0f, 0f,
                0.213f * green, 0.715f * green, 0.072f * green, 0f, 0f,
                0.213f * blue, 0.715f * blue, 0.072f * blue, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ))
        } else {
            android.graphics.ColorMatrix(floatArrayOf(
                bright, 0f, 0f, 0f, 0f,
                0f, bright, 0f, 0f, 0f,
                0f, 0f, bright, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ))
        }
        val previewHsv = FloatArray(3)
        android.graphics.Color.colorToHSV(palette.text, previewHsv)
        val brandHsv = FloatArray(3)
        android.graphics.Color.colorToHSV(palette.brand, brandHsv)
        val baseSaturation = (if (previewHsv[1] > 0.06f) previewHsv[1] else brandHsv[1].coerceAtLeast(0.72f))
        val previewColor = android.graphics.Color.HSVToColor(floatArrayOf(
            if (hue != 0) hue.toFloat() else if (previewHsv[1] > 0.06f) previewHsv[0] else brandHsv[0],
            (baseSaturation * saturation / 100f).coerceIn(0f, 1f),
            (brightness / 100f).coerceIn(0f, 1f),
        ))
        // Direct icon tint makes hue/saturation/brightness preview visibly update on every drag frame.
        val previewLayerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val previewBounds = RectF(previewCx - ink.dp(34f), previewCy - ink.dp(42f),
            previewCx + ink.dp(34f), previewCy + ink.dp(42f))
        ink.round(canvas, previewBounds, 14f, palette.functionalKey)
        ink.text(canvas, "实时预览", 9.5f, palette.gloss, previewCx, previewBounds.top + ink.dp(12f))
        val sizeScale = displayValue(3) / 100f
        val iconSize = ink.dp(26f) * sizeScale
        val glow = displayValue(4) / 100f
        val iconCenterY = previewCy + ink.dp(7f)
        val layerPad = iconSize * 0.72f + ink.dp(14f)
        canvas.saveLayer(previewCx - layerPad, iconCenterY - layerPad,
            previewCx + layerPad, iconCenterY + layerPad, previewLayerPaint)
        canvas.save()
        canvas.translate(previewCx, iconCenterY)
        canvas.scale(sizeScale, sizeScale)
        if (glow > 0f) {
            val outerGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = previewColor
                alpha = (92f * glow).toInt().coerceIn(0, 255)
                strokeWidth = ink.dp(5.4f + 0.7f * (glow - 1f))
                maskFilter = android.graphics.BlurMaskFilter(
                    ink.dp(4.2f * glow).coerceAtLeast(ink.dp(0.5f)),
                    android.graphics.BlurMaskFilter.Blur.NORMAL,
                )
            }
            PanelIcons.draw(canvas, PanelIcons.Icon.KEYBOARD, 0f, 0f, ink.dp(26f), outerGlow)
            outerGlow.color = previewColor
            outerGlow.alpha = (112f * glow).toInt().coerceIn(0, 255)
            outerGlow.strokeWidth = ink.dp(3.1f + 0.35f * (glow - 1f))
            outerGlow.maskFilter = android.graphics.BlurMaskFilter(
                ink.dp(1.65f * glow).coerceAtLeast(ink.dp(0.35f)),
                android.graphics.BlurMaskFilter.Blur.NORMAL,
            )
            PanelIcons.draw(canvas, PanelIcons.Icon.KEYBOARD, 0f, 0f, ink.dp(26f), outerGlow)
        }
        val previewIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = previewColor
            strokeWidth = ink.dp(1.9f)
        }
        PanelIcons.draw(canvas, PanelIcons.Icon.KEYBOARD, 0f, 0f, ink.dp(26f), previewIconPaint)
        canvas.restore()
        canvas.restore()
    }

    override fun accessibilityElements(): List<AccessibilityElement> {
        val rowTop = card.top + ink.dp(76f) - scroll.offset
        val rowStep = ink.dp(43f)
        val left = card.left + ink.dp(16f)
        val right = card.left + card.width() * 0.66f
        val elements = labels.mapIndexed { index, label ->
            val range = ranges[index]
            AccessibilityElement(
                "$label，${value(index)}${if (index == 0) "度" else "%"}",
                RectF(left, rowTop + index * rowStep + ink.dp(18f), right,
                    rowTop + index * rowStep + ink.dp(40f)),
                rangeMin = range.first.toFloat(),
                rangeMax = range.last.toFloat(),
                rangeCurrent = value(index).toFloat(),
                onSetProgress = { next -> updateValue(index, next.roundToInt()) },
                virtualId = 35000 + index,
            )
        }.filter { RectF.intersects(it.bounds, RectF(card.left, card.top + ink.dp(38f), card.right, card.bottom)) }
        val capsuleOn = capsuleEnabled()
        val capsuleElement = AccessibilityElement(
            "选中图标弹簧玻璃胶囊效果，${if (capsuleOn) "已开启" else "已关闭"}",
            capsuleToggleBounds(), selected = capsuleOn, checked = capsuleOn, virtualId = 35010,
        )
        return listOf(capsuleElement) + elements + listOfNotNull(
            accessibilityScrollElement(
                "图标栏效果设置列表，可滚动",
                RectF(card.left, card.top + ink.dp(72f), card.right, card.bottom - ink.dp(6f)),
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
            val rowTop = card.top + ink.dp(76f)
            val rowStep = ink.dp(43f)
            val contentY = event.y + scroll.offset
            val index = ((contentY - rowTop) / rowStep).toInt()
            val trackY = rowTop + index * rowStep + ink.dp(31f)
            val sliderLeft = card.left + ink.dp(16f)
            val sliderRight = card.left + card.width() * 0.66f
            if (index in labels.indices && event.x >= sliderLeft && event.x <= sliderRight && abs(contentY - trackY) <= ink.dp(16f)) {
                activeSlider = index
                parent?.requestDisallowInterceptTouchEvent(true)
                updateSlider(index, event.x)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onTap(x: Float, y: Float) {
        if (isRightIcon(x, y)) { actions.openSettings(); return }
        if (capsuleToggleBounds().contains(x, y)) {
            Settings.preferences(context).edit()
                .putBoolean(Settings.KEY_TOOLBAR_SELECTED_SPRING_GLASS, !capsuleEnabled()).apply()
            actions.refreshToolbarIconEffects()
            invalidate()
        }
    }
}
