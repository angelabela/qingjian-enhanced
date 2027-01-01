package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.RectF
import android.view.MotionEvent
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import app.qingjian.inputmethod.background.DynamicBackgroundActivity
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.PanelMetrics
import app.qingjian.inputmethod.settings.Settings

/** 面板背景特效统一设置页：整合视频背景、动态光效与画面调节。 */
@SuppressLint("ViewConstructor")
class DynamicBackgroundPanel(
    context: Context,
    palette: app.qingjian.inputmethod.theme.Palette,
    actions: PanelActions,
    headerHeight: Float,
) : PanelView(context, palette, actions, headerHeight) {
    private val prefs = context.getSharedPreferences(DynamicBackgroundActivity.PREFS, Context.MODE_PRIVATE)
    private val settingsPrefs = Settings.preferences(context)
    private val card = RectF()
    private val scroll = scrollable(false) { x, y -> card.contains(x, y) }
    private var sliderTouchIndex = -1
    private var restoreScrollPending = true
    private val scrollStateKey = "dynamic_background_panel_scroll_offset"
    private val rowHeight get() = ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private val effectCellHeight get() = ink.dp(PanelMetrics.GRID_CELL_HEIGHT_DP)
    private val effectGridGap get() = ink.dp(PanelMetrics.CONTROL_GAP_DP)
    private val labels = listOf("导入或更换视频/图片", "背景显示模式", "背景磨砂效果", "背景透明度", "背景亮度", "模糊程度")
    private val effectListExpanded get() = prefs.getBoolean("background_effect_style_list_expanded", true)
    private val effectRowsMax get() = (effectStyles.size + 3) / 4
    private var effectExpansionProgress = if (effectListExpanded) 1f else 0f
    private var effectExpansionAnimator: ValueAnimator? = null
    private val effectRows get() = (1f + (effectRowsMax - 1) * effectExpansionProgress).toInt().coerceAtLeast(1)
    private fun settingsRowsTop(top: Float) = top + ink.dp(30f)
    private fun effectTitleY(top: Float) = settingsRowsTop(top) + rowHeight * (if (DynamicBackgroundActivity.displayMode(context) == DynamicBackgroundActivity.MODE_VIDEO) 4 else 3) + ink.dp(20f)
    private fun effectGridTop(top: Float) = settingsRowsTop(top) + rowHeight * (if (DynamicBackgroundActivity.displayMode(context) == DynamicBackgroundActivity.MODE_VIDEO) 4 else 3) + ink.dp(32f)
    private fun effectGridHeight() = effectCellHeight + (effectRowsMax - 1) * (effectCellHeight + effectGridGap) * effectExpansionProgress
    private fun effectGridBottom(top: Float) = effectGridTop(top) + effectGridHeight()
    private fun animateEffectList(expanded: Boolean) {
        effectExpansionAnimator?.cancel()
        val target = if (expanded) 1f else 0f
        effectExpansionAnimator = ValueAnimator.ofFloat(effectExpansionProgress, target).apply {
            duration = 280L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                effectExpansionProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }
    private fun adaptiveIconRowTop(top: Float) = effectGridBottom(top) + ink.dp(34f)
    private fun slidersTop(top: Float) = adaptiveIconRowTop(top) + rowHeight + ink.dp(20f)
    private fun sliderRowTop(top: Float, index: Int) =
        slidersTop(top) + (index - 3 + if (index >= 6) 3 else 0) * rowHeight + if (index >= 6) ink.dp(8f) else 0f
    private fun edgeSettingsTop(top: Float) = sliderRowTop(top, 5) + rowHeight + ink.dp(8f)
    private fun edgeSettingsBottom(top: Float): Float {
        val edgeTop = edgeSettingsTop(top)
        if (!edgeEnabled) return edgeTop + rowHeight
        if (!edgeSettingsExpanded) return edgeTop + rowHeight * 2
        return sliderRowTop(top, 10) + rowHeight
    }
    private val edgeSettingsExpanded get() = prefs.getBoolean("panel_edge_highlight_settings_expanded", false)
    private val edgeEnabled get() = prefs.getBoolean("panel_edge_highlight_enabled", true)
    private val edgeColorMode get() = prefs.getInt("panel_edge_highlight_color", 0).coerceIn(0, 2)
    private val edgeColorLabels = listOf("自动", "冰白", "青蓝")
    private fun edgeSliderLabel(index: Int) = when (index) { 6 -> "高光强度"; 7 -> "倒角厚度"; 8 -> "外部光晕"; 9 -> "面板圆角半径"; else -> "左右边框边距" }
    private fun edgeSliderKey(index: Int) = when (index) { 6 -> "panel_edge_highlight_intensity"; 7 -> "panel_edge_highlight_bevel"; 8 -> "panel_edge_highlight_glow"; 9 -> "panel_edge_highlight_corner_radius"; else -> "panel_edge_highlight_side_margin" }
    private fun edgeSliderMax(index: Int) = when (index) { 7 -> 8; 9 -> 100; 10 -> 40; else -> 100 }
    private fun edgeSliderDefault(index: Int) = when (index) { 6 -> 55; 7 -> 4; 8 -> 35; 9 -> 46; 10 -> 2; else -> 0 }
    private val effectStyles = listOf(
        0 to "极光流彩", 1 to "深海蓝潮", 2 to "日落熔金", 4 to "冰晶星雾",
        7 to "霓虹光幕", 8 to "星环脉冲",
        9 to "流体·极光", 10 to "流体·日落", 11 to "流体·糖果", 12 to "流体·深海", 13 to "流体·霓虹",
        14 to "晴空云海", 15 to "暮色云层", 16 to "月夜流云", 17 to "梦幻光斑", 18 to "光斑穿云",
        19 to "极光背景",
    )
    private fun selectedEffectStyle(): Int = Settings.normalizeKeyboardBackgroundStyle(
        settingsPrefs.getString(Settings.KEY_BACKGROUND_STYLE, "0")?.toIntOrNull() ?: 0
    )
    private val modeLabels = listOf("视频", "光效", "常规")
    private val videoFilterLabels = listOf("原色", "鲜明", "黑白", "冷调", "暖调")
    private fun videoFilterMode() = prefs.getInt("video_filter_mode", 0).coerceIn(0, 4)
    private fun videoFilterRowTop(top: Float) = settingsRowsTop(top) + rowHeight * 3
    private fun modeChipGap() = ink.dp(4f)
    private fun modeChipWidth(): Float = minOf(ink.dp(43f), (card.width() - ink.dp(180f) - modeChipGap() * 2f).coerceAtLeast(ink.dp(28f)) / 3f)
    private fun modeChipLeft(): Float = card.right - ink.dp(12f) - modeChipWidth() * 3f - modeChipGap() * 2f

    private fun notifyChanged() {
        context.sendBroadcast(Intent(DynamicBackgroundActivity.ACTION_SETTINGS_CHANGED).setPackage(context.packageName))
        invalidate()
    }

    private fun update(block: android.content.SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
        notifyChanged()
    }

    override fun accessibilityElements(): List<AccessibilityElement> {
        if (card.isEmpty) return emptyList()
        val top = card.top + ink.dp(8f)
        val offset = scroll.offset
        val left = card.left + ink.dp(12f)
        val right = card.right - ink.dp(12f)
        val elements = mutableListOf<AccessibilityElement>()
        val rowsTop = settingsRowsTop(top)
        elements += AccessibilityElement(
            if (prefs.getString(DynamicBackgroundActivity.KEY_URI, null) == null) "导入背景视频或图片" else "更换背景视频或图片",
            RectF(left, rowsTop - offset, right, rowsTop + rowHeight - offset),
        )
        val modeWidth = modeChipWidth()
        val modeGap = modeChipGap()
        val modeLeft = modeChipLeft()
        modeLabels.forEachIndexed { mode, label ->
            val x = modeLeft + mode * (modeWidth + modeGap)
            elements += AccessibilityElement(
                "背景显示模式，$label",
                RectF(x, rowsTop + rowHeight + ink.dp(7f) - offset,
                    x + modeWidth, rowsTop + rowHeight + ink.dp(39f) - offset),
                selected = DynamicBackgroundActivity.displayMode(context) == mode,
            )
        }
        val frostTop = rowsTop + rowHeight * 2
        elements += AccessibilityElement(
            "背景磨砂效果，${if (prefs.getBoolean(DynamicBackgroundActivity.KEY_FROSTED, true)) "开启" else "关闭"}",
            RectF(left, frostTop - offset, right, frostTop + rowHeight - offset),
            selected = prefs.getBoolean(DynamicBackgroundActivity.KEY_FROSTED, true),
            checked = prefs.getBoolean(DynamicBackgroundActivity.KEY_FROSTED, true),
        )
        val gridTop = effectGridTop(top)
        val gridLeft = card.left + ink.dp(16f)
        val cellGap = effectGridGap
        val cellWidth = (card.width() - ink.dp(32f) - cellGap * 3f) / 4f
        val selectedStyle = selectedEffectStyle()
        effectStyles.take(if (effectListExpanded) effectStyles.size else 4).forEachIndexed { index, style ->
            val row = index / 4
            val col = index % 4
            val x = gridLeft + col * (cellWidth + cellGap)
            val y = gridTop + row * (effectCellHeight + cellGap)
            elements += AccessibilityElement(
                "背景光效样式，${style.second}" + if (style.first == selectedStyle) "，已选中" else "",
                RectF(x, y - offset, x + cellWidth, y + effectCellHeight - offset),
                selected = style.first == selectedStyle,
            )
        }
        val glassTop = adaptiveIconRowTop(top)
        val glassOn = settingsPrefs.getBoolean(Settings.KEY_LIQUID_GLASS_ICONS, true)
        elements += AccessibilityElement(
            "液态玻璃图标特效，${if (glassOn) "已开启" else "已关闭"}",
            RectF(left, glassTop - offset, right, glassTop + rowHeight - offset),
            selected = glassOn,
            checked = glassOn,
        )
        for (index in 3..10) {
            val rowTop = sliderRowTop(top, index)
            val max = when (index) { 4 -> 200f; 5 -> 30f; 7 -> 8f; else -> 100f }
            val key = when (index) { 3 -> DynamicBackgroundActivity.KEY_ALPHA; 4 -> DynamicBackgroundActivity.KEY_BRIGHTNESS; 5 -> DynamicBackgroundActivity.KEY_BLUR; else -> edgeSliderKey(index) }
            val default = when (index) { 3 -> 72; 4 -> 100; 5 -> 8; else -> edgeSliderDefault(index) }
            val current = prefs.getInt(key, default).coerceIn(0, max.toInt())
            val railLeft = card.left + ink.dp(18f)
            val railRight = card.right - ink.dp(18f)
            val railY = rowTop + ink.dp(49f) - offset
            val label = if (index <= 5) labels[index] else edgeSliderLabel(index)
            elements += AccessibilityElement(
                "$label，当前$current${if (index == 5 || index == 7 || index >= 9) " dp" else "%"}",
                RectF(railLeft, railY - ink.dp(14f), railRight, railY + ink.dp(14f)),
                rangeMin = 0f,
                rangeMax = max,
                rangeCurrent = current.toFloat(),
                onSetProgress = { value ->
                    prefs.edit().putInt(key, value.toInt().coerceIn(0, max.toInt())).apply()
                    notifyChanged()
                },
            )
        }
        val edgeTop = edgeSettingsTop(top)
        elements += AccessibilityElement("面板边缘立体高光，${if (edgeEnabled) "开启" else "关闭"}",
            RectF(left, edgeTop - offset, right, edgeTop + rowHeight - offset), selected = edgeEnabled, checked = edgeEnabled)
        if (edgeEnabled && edgeSettingsExpanded) {
            elements += AccessibilityElement("边缘高光颜色，${edgeColorLabels[edgeColorMode]}",
                RectF(left, edgeTop + rowHeight * 2 - offset, right, edgeTop + rowHeight * 3 - offset))
        }
        if (edgeEnabled && edgeSettingsExpanded) for (index in 6..10) {
            val max = edgeSliderMax(index)
            val current = prefs.getInt(edgeSliderKey(index), edgeSliderDefault(index)).coerceIn(0, max)
            val rowTop = sliderRowTop(top, index)
            val railY = rowTop + ink.dp(49f) - offset
            elements += AccessibilityElement("${edgeSliderLabel(index)}，当前$current${if (index == 7 || index >= 9) " dp" else "%"}",
                RectF(card.left + ink.dp(18f), railY - ink.dp(14f), card.right - ink.dp(18f), railY + ink.dp(14f)),
                rangeMin = 0f, rangeMax = max.toFloat(), rangeCurrent = current.toFloat(),
                onSetProgress = { value -> prefs.edit().putInt(edgeSliderKey(index), value.toInt().coerceIn(0, max)).apply(); notifyChanged() })
        }
        val viewport = RectF(card.left, top, card.right, card.bottom - ink.dp(8f))
        accessibilityScrollElement("背景设置列表，可滚动", viewport, scroll)?.let(elements::add)
        return elements.mapNotNull { element ->
            val visible = RectF(element.bounds)
            if (!visible.intersect(viewport)) null else element.copy(bounds = visible)
        }
    }

    override fun onDraw(canvas: Canvas) {
        drawHeader(canvas, null)
        ink.text(canvas, "背景特效", 16f, palette.text, width * 0.5f, headerHeight * 0.5f)
        card.set(ink.dp(10f), headerHeight, width - ink.dp(10f), height - ink.dp(8f))
        ink.round(canvas, card, PanelMetrics.CARD_RADIUS_DP, palette.surface)
        val top = card.top + ink.dp(8f)
        val viewportTop = top
        val viewportBottom = card.bottom - ink.dp(20f)
        val totalHeight = edgeSettingsBottom(top) + ink.dp(18f) - top
        scroll.max = (totalHeight - (viewportBottom - viewportTop)).coerceAtLeast(0f)
        if (restoreScrollPending) {
            scroll.drag(prefs.getFloat(scrollStateKey, 0f))
            restoreScrollPending = false
        }
        canvas.save()
        canvas.clipRect(card.left, viewportTop, card.right, viewportBottom)
        canvas.translate(0f, -scroll.offset)

        // 背景显示模式与视频导入；不再提供独立的视频开关。
        ink.textStart(canvas, "背景设置", 11f, palette.gloss, card.left + ink.dp(16f), top + ink.dp(18f), card.right - ink.dp(16f))
        labels.take(3).forEachIndexed { index, label ->
            val y = settingsRowsTop(top) + index * rowHeight
            val value = when (index) {
                0 -> if (prefs.getString(DynamicBackgroundActivity.KEY_URI, null) == null) "尚未导入 · 点击选择" else "已导入视频 · 点击更换"
                1 -> modeLabels[DynamicBackgroundActivity.displayMode(context)]
                else -> if (prefs.getBoolean(DynamicBackgroundActivity.KEY_FROSTED, true)) "开启" else "关闭"
            }
            ink.textStart(canvas, label, 13f, palette.text, card.left + ink.dp(16f), y + ink.dp(22f), card.right - ink.dp(16f))
            if (index == 1) {
                val chipWidth = modeChipWidth()
                val gap = modeChipGap()
                val left = modeChipLeft()
                val selectedMode = DynamicBackgroundActivity.displayMode(context)
                modeLabels.forEachIndexed { mode, modeLabel ->
                    val bounds = RectF(left + mode * (chipWidth + gap), y + ink.dp(7f),
                        left + mode * (chipWidth + gap) + chipWidth, y + ink.dp(39f))
                    val selected = selectedMode == mode
                    ink.round(canvas, bounds, 8f, if (selected) palette.brand else palette.functionalKey)
                    ink.text(canvas, modeLabel, 10.5f, if (selected) palette.onBrand else palette.text, bounds.centerX(), bounds.centerY() + ink.dp(3f))
                }
            } else {
                ink.text(canvas, value, 12f, palette.brand, card.right - ink.dp(54f), y + ink.dp(22f))
            }
            ink.line(canvas, card.left + ink.dp(16f), y + rowHeight, card.right - ink.dp(16f), y + rowHeight, palette.faint)
        }

        if (DynamicBackgroundActivity.displayMode(context) == DynamicBackgroundActivity.MODE_VIDEO) {
            val filterTop = videoFilterRowTop(top)
            ink.textStart(canvas, "视频滤镜", 13f, palette.text, card.left + ink.dp(16f), filterTop + ink.dp(22f), card.right - ink.dp(16f))
            val gap = ink.dp(4f)
            val width = (card.width() - ink.dp(32f) - gap * 4f) / 5f
            videoFilterLabels.forEachIndexed { index, label ->
                val left = card.left + ink.dp(16f) + index * (width + gap)
                val rect = RectF(left, filterTop + ink.dp(7f), left + width, filterTop + ink.dp(39f))
                val chosen = videoFilterMode() == index
                ink.round(canvas, rect, 8f, if (chosen) palette.brand else palette.functionalKey)
                ink.text(canvas, label, 10f, if (chosen) palette.onBrand else palette.text, rect.centerX(), rect.centerY() + ink.dp(3f))
            }
            ink.line(canvas, card.left + ink.dp(16f), filterTop + rowHeight, card.right - ink.dp(16f), filterTop + rowHeight, palette.faint)
        }
        // 背景光效样式：固定四列紧凑网格；超出可视区域由整个内容区上下滚动。
        val gridTop = effectGridTop(top)
        ink.textStart(canvas, "背景光效样式", 13f, palette.text, card.left + ink.dp(16f), effectTitleY(top), card.right - ink.dp(48f))
        ink.text(canvas, if (effectListExpanded) "⌃" else "⌄", 16f, palette.gloss, card.right - ink.dp(26f), effectTitleY(top) + ink.dp(1f))
        val gridLeft = card.left + ink.dp(16f)
        val gridRight = card.right - ink.dp(16f)
        val cellGap = effectGridGap
        val cellWidth = (gridRight - gridLeft - cellGap * 3) / 4f
        val selected = selectedEffectStyle()
        // 网格裁剪高度与下方控件位置同步插值，展开/收起不再瞬间跳变。
        canvas.save()
        canvas.clipRect(card.left, gridTop, card.right, gridTop + effectGridHeight())
        effectStyles.forEachIndexed { index, style ->
            val row = index / 4
            val col = index % 4
            val left = gridLeft + col * (cellWidth + cellGap)
            val cellTop = gridTop + row * (effectCellHeight + cellGap)
            val rect = RectF(left, cellTop, left + cellWidth, cellTop + effectCellHeight)
            val isSelected = style.first == selected
            val selectedFill = (palette.brand and 0x00FFFFFF) or (0x38 shl 24)
            ink.round(canvas, rect, 10f, if (isSelected) selectedFill else palette.functionalKey)
            if (isSelected) {
                ink.fill.style = android.graphics.Paint.Style.STROKE
                ink.fill.color = palette.brand
                ink.fill.strokeWidth = ink.dp(1.5f)
                canvas.drawRoundRect(rect, ink.dp(10f), ink.dp(10f), ink.fill)
                ink.fill.style = android.graphics.Paint.Style.FILL
            }
            ink.text(canvas, style.second, 10f, if (isSelected) palette.brand else palette.text, rect.centerX(), rect.centerY() + ink.dp(4f))
        }
        canvas.restore()

        // 液态玻璃图标：半透明玻璃底片、高光与主题色图标；关闭后恢复普通主题图标。
        val adaptiveTop = adaptiveIconRowTop(top)
        val glassEnabled = settingsPrefs.getBoolean(Settings.KEY_LIQUID_GLASS_ICONS, true)
        ink.textStart(canvas, "液态玻璃图标特效", 13f, palette.text, card.left + ink.dp(16f), adaptiveTop + ink.dp(22f), card.right - ink.dp(104f))
        ink.text(canvas, if (glassEnabled) "已开启" else "已关闭", 12f,
            if (glassEnabled) palette.brand else palette.gloss, card.right - ink.dp(54f), adaptiveTop + ink.dp(22f))
        ink.line(canvas, card.left + ink.dp(16f), adaptiveTop + rowHeight, card.right - ink.dp(16f), adaptiveTop + rowHeight, palette.faint)

        // 画面调节区：与光效网格分组，滑块可拖动调整。
        ink.textStart(canvas, "画面调节", 13f, palette.text, card.left + ink.dp(16f), slidersTop(top) - ink.dp(4f), card.right - ink.dp(16f))
        for (index in 3..5) {
            val label = labels[index]
            val y = sliderRowTop(top, index)
            val value = when (index) {
                3 -> "${prefs.getInt(DynamicBackgroundActivity.KEY_ALPHA, 72).coerceIn(0, 100)}%"
                4 -> "${prefs.getInt(DynamicBackgroundActivity.KEY_BRIGHTNESS, 100).coerceIn(0, 200)}%"
                else -> "${prefs.getInt(DynamicBackgroundActivity.KEY_BLUR, 8).coerceIn(0, 30)} dp"
            }
            ink.textStart(canvas, label, 13f, palette.text, card.left + ink.dp(16f), y + ink.dp(22f), card.right - ink.dp(16f))
            ink.text(canvas, value, 12f, palette.brand, card.right - ink.dp(72f), y + ink.dp(22f))
            val left = card.left + ink.dp(18f)
            val right = card.right - ink.dp(18f)
            val cy = y + ink.dp(49f)
            val max = when (index) { 4 -> 200f; 5 -> 30f; else -> 100f }
            val current = when (index) {
                3 -> prefs.getInt(DynamicBackgroundActivity.KEY_ALPHA, 72)
                4 -> prefs.getInt(DynamicBackgroundActivity.KEY_BRIGHTNESS, 100)
                else -> prefs.getInt(DynamicBackgroundActivity.KEY_BLUR, 8)
            }.coerceIn(0, max.toInt())
            ink.fill.color = palette.functionalKey
            ink.fill.strokeWidth = ink.dp(4f)
            ink.fill.strokeCap = android.graphics.Paint.Cap.ROUND
            canvas.drawLine(left, cy, right, cy, ink.fill)
            ink.fill.color = palette.brand
            canvas.drawLine(left, cy, left + (right - left) * (current / max), cy, ink.fill)
            canvas.drawCircle(left + (right - left) * (current / max), cy, ink.dp(6f), ink.fill)
        }
        val edgeTop = edgeSettingsTop(top)
        // 第 1 行：面板边缘立体高光总开关（可见状态，点击即可开/关）。
        ink.textStart(canvas, "面板边缘立体高光", 13f, palette.text, card.left + ink.dp(16f), edgeTop + ink.dp(22f), card.right - ink.dp(104f))
        ink.text(canvas, if (edgeEnabled) "已开启" else "已关闭", 12f,
            if (edgeEnabled) palette.brand else palette.gloss, card.right - ink.dp(54f), edgeTop + ink.dp(22f))
        ink.line(canvas, card.left + ink.dp(16f), edgeTop + rowHeight, card.right - ink.dp(16f), edgeTop + rowHeight, palette.faint)
        // 第 2 行：参数折叠/展开，只在总开关开启时显示。
        if (edgeEnabled) {
            ink.textStart(canvas, "边缘高光参数", 13f, palette.text, card.left + ink.dp(16f), edgeTop + rowHeight + ink.dp(22f), card.right - ink.dp(64f))
            ink.text(canvas, if (edgeSettingsExpanded) "⌃ 收起" else "⌄ 展开", 12f, palette.gloss,
                card.right - ink.dp(54f), edgeTop + rowHeight + ink.dp(22f))
            ink.line(canvas, card.left + ink.dp(16f), edgeTop + rowHeight * 2, card.right - ink.dp(16f), edgeTop + rowHeight * 2, palette.faint)
        }
        if (edgeEnabled && edgeSettingsExpanded) {
            ink.textStart(canvas, "高光颜色", 13f, palette.text, card.left + ink.dp(16f), edgeTop + rowHeight * 2 + ink.dp(22f), card.right - ink.dp(100f))
            ink.text(canvas, edgeColorLabels[edgeColorMode], 12f, palette.brand, card.right - ink.dp(54f), edgeTop + rowHeight * 2 + ink.dp(22f))
            ink.line(canvas, card.left + ink.dp(16f), edgeTop + rowHeight * 3, card.right - ink.dp(16f), edgeTop + rowHeight * 3, palette.faint)
        }
        if (edgeEnabled && edgeSettingsExpanded) for (index in 6..10) {
            val y = sliderRowTop(top, index); val max = edgeSliderMax(index).toFloat()
            val current = prefs.getInt(edgeSliderKey(index), edgeSliderDefault(index)).coerceIn(0, max.toInt())
            ink.textStart(canvas, edgeSliderLabel(index), 13f, palette.text, card.left + ink.dp(16f), y + ink.dp(22f), card.right - ink.dp(16f))
            ink.text(canvas, if (index == 7 || index >= 9) "$current dp" else "$current%", 12f, palette.brand, card.right - ink.dp(54f), y + ink.dp(22f))
            val left = card.left + ink.dp(18f); val right = card.right - ink.dp(18f); val cy = y + ink.dp(49f)
            ink.fill.color = palette.functionalKey; ink.fill.strokeWidth = ink.dp(4f); ink.fill.strokeCap = android.graphics.Paint.Cap.ROUND
            canvas.drawLine(left, cy, right, cy, ink.fill); ink.fill.color = palette.brand
            canvas.drawLine(left, cy, left + (right - left) * (current / max), cy, ink.fill)
            canvas.drawCircle(left + (right - left) * (current / max), cy, ink.dp(6f), ink.fill)
        }
        canvas.restore()
    }

    override fun onBack() = actions.openPanel(PanelKind.FUNCTIONS)

    override fun onTap(x: Float, y: Float) {
        if (!card.contains(x, y)) return
        val top = card.top + ink.dp(8f)
        val contentY = y + scroll.offset
        val relativeY = contentY - settingsRowsTop(top)
        when {
            contentY >= settingsRowsTop(top) && relativeY < rowHeight * 3 -> {
                val index = (relativeY / rowHeight).toInt()
                when (index) {
                    0 -> context.startActivity(Intent(context, DynamicBackgroundActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    1 -> {
                        val chipWidth = modeChipWidth()
                        val gap = modeChipGap()
                        val left = modeChipLeft()
                        val mode = ((x - left) / (chipWidth + gap)).toInt()
                        if (mode in modeLabels.indices && x <= left + mode * (chipWidth + gap) + chipWidth) {
                            prefs.edit().putInt(DynamicBackgroundActivity.KEY_DISPLAY_MODE, mode).apply()
                            settingsPrefs.edit().putBoolean(Settings.KEY_BACKGROUND_EFFECT, mode == DynamicBackgroundActivity.MODE_EFFECT).apply()
                            notifyChanged()
                        }
                    }
                    2 -> update { putBoolean(DynamicBackgroundActivity.KEY_FROSTED, !prefs.getBoolean(DynamicBackgroundActivity.KEY_FROSTED, true)) }
                }
            }
            DynamicBackgroundActivity.displayMode(context) == DynamicBackgroundActivity.MODE_VIDEO &&
                contentY >= videoFilterRowTop(top) && contentY < videoFilterRowTop(top) + rowHeight -> {
                val gap = ink.dp(4f)
                val width = (card.width() - ink.dp(32f) - gap * 4f) / 5f
                val index = ((x - card.left - ink.dp(16f)) / (width + gap)).toInt()
                if (index in videoFilterLabels.indices) update { putInt("video_filter_mode", index) }
            }
            contentY >= effectTitleY(top) - ink.dp(18f) && contentY < effectTitleY(top) + ink.dp(10f) -> {
                val expanded = !effectListExpanded
                prefs.edit().putBoolean("background_effect_style_list_expanded", expanded).apply()
                animateEffectList(expanded)
                notifyChanged()
            }
            contentY >= effectGridTop(top) && contentY < effectGridBottom(top) + effectGridGap -> {
                val gridY = contentY - effectGridTop(top)
                val gridLeft = card.left + ink.dp(16f)
                val gridRight = card.right - ink.dp(16f)
                val cellGap = effectGridGap
                val cellWidth = (gridRight - gridLeft - cellGap * 3) / 4f
                val col = ((x - gridLeft) / (cellWidth + cellGap)).toInt()
                val row = (gridY / (effectCellHeight + cellGap)).toInt()
                if (col in 0..3 && row >= 0) {
                    val cellLeft = gridLeft + col * (cellWidth + cellGap)
                    val cellTop = row * (effectCellHeight + cellGap)
                    if (x >= cellLeft && x <= cellLeft + cellWidth &&
                        gridY >= cellTop && gridY <= cellTop + effectCellHeight) {
                        val style = effectStyles.getOrNull(row * 4 + col) ?: return
                        settingsPrefs.edit()
                            .putString(Settings.KEY_BACKGROUND_STYLE, style.first.toString())
                            .putBoolean(Settings.KEY_BACKGROUND_EFFECT, true)
                            .apply()
                        prefs.edit().putInt(DynamicBackgroundActivity.KEY_DISPLAY_MODE, DynamicBackgroundActivity.MODE_EFFECT).apply()
                        notifyChanged()
                    }
                }
            }
            contentY >= adaptiveIconRowTop(top) && contentY < adaptiveIconRowTop(top) + rowHeight -> {
                val enabled = settingsPrefs.getBoolean(Settings.KEY_LIQUID_GLASS_ICONS, true)
                settingsPrefs.edit().putBoolean(Settings.KEY_LIQUID_GLASS_ICONS, !enabled).apply()
                notifyChanged()
            }
            contentY >= edgeSettingsTop(top) && contentY < edgeSettingsTop(top) + rowHeight -> {
                update { putBoolean("panel_edge_highlight_enabled", !edgeEnabled) }
            }
            edgeEnabled && contentY >= edgeSettingsTop(top) + rowHeight &&
                contentY < edgeSettingsTop(top) + rowHeight * 2 -> {
                update { putBoolean("panel_edge_highlight_settings_expanded", !edgeSettingsExpanded) }
            }
            edgeEnabled && edgeSettingsExpanded &&
                contentY >= edgeSettingsTop(top) + rowHeight * 2 &&
                contentY < edgeSettingsTop(top) + rowHeight * 3 -> {
                update { putInt("panel_edge_highlight_color", (edgeColorMode + 1) % edgeColorLabels.size) }
            }
            else -> {
                val sliderIndex = (3..10).filter { it <= 5 || (edgeEnabled && edgeSettingsExpanded) }.firstOrNull { index ->
                    val rowTop = sliderRowTop(top, index)
                    contentY >= rowTop && contentY < rowTop + rowHeight
                } ?: return
                val railY = sliderRowTop(top, sliderIndex) + ink.dp(49f)
                val left = card.left + ink.dp(18f)
                val right = card.right - ink.dp(18f)
                if (kotlin.math.abs(contentY - railY) <= ink.dp(12f) && x in left..right) {
                    setSliderValue(sliderIndex, x)
                    notifyChanged()
                }
            }
        }
    }

    private fun setSliderValue(index: Int, x: Float) {
        val left = card.left + ink.dp(18f)
        val right = card.right - ink.dp(18f)
        val value = ((x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
        prefs.edit().apply {
            when (index) {
                3 -> putInt(DynamicBackgroundActivity.KEY_ALPHA, (value * 100).toInt())
                4 -> putInt(DynamicBackgroundActivity.KEY_BRIGHTNESS, (value * 200).toInt())
                5 -> putInt(DynamicBackgroundActivity.KEY_BLUR, (value * 30).toInt())
                in 6..10 -> putInt(edgeSliderKey(index), (value * edgeSliderMax(index)).toInt())
            }
        }.apply()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val top = card.top + ink.dp(8f)
        val contentY = event.y + scroll.offset
        if (event.actionMasked == MotionEvent.ACTION_DOWN && card.contains(event.x, event.y)) {
            val sliderIndex = (3..10).firstOrNull { index ->
                if (index >= 6 && (!edgeEnabled || !edgeSettingsExpanded)) return@firstOrNull false
                val rowTop = sliderRowTop(top, index)
                contentY >= rowTop && contentY < rowTop + rowHeight
            }
            if (sliderIndex != null) {
                val railY = sliderRowTop(top, sliderIndex) + ink.dp(49f)
                val left = card.left + ink.dp(18f)
                val right = card.right - ink.dp(18f)
                val max = if (sliderIndex >= 6) edgeSliderMax(sliderIndex).toFloat() else when (sliderIndex) { 4 -> 200f; 5 -> 30f; else -> 100f }
                val current = when (sliderIndex) {
                    3 -> prefs.getInt(DynamicBackgroundActivity.KEY_ALPHA, 72)
                    4 -> prefs.getInt(DynamicBackgroundActivity.KEY_BRIGHTNESS, 100)
                    5 -> prefs.getInt(DynamicBackgroundActivity.KEY_BLUR, 8)
                    else -> prefs.getInt(edgeSliderKey(sliderIndex), edgeSliderDefault(sliderIndex))
                }.coerceIn(0, max.toInt())
                val knobX = left + (right - left) * (current / max)
                val onThumb = kotlin.math.abs(contentY - railY) <= ink.dp(15f) &&
                    kotlin.math.abs(event.x - knobX) <= ink.dp(18f)
                if (onThumb) {
                    sliderTouchIndex = sliderIndex
                    setSliderValue(sliderTouchIndex, event.x)
                    invalidate()
                    return true
                }
            }
        }
        if (sliderTouchIndex >= 0) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    setSliderValue(sliderTouchIndex, event.x)
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    setSliderValue(sliderTouchIndex, event.x)
                    sliderTouchIndex = -1
                    context.sendBroadcast(Intent(DynamicBackgroundActivity.ACTION_SETTINGS_CHANGED).setPackage(context.packageName))
                    invalidate()
                }
            }
            return true
        }
        val handled = super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_MOVE ||
            event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL) {
            prefs.edit().putFloat(scrollStateKey, scroll.offset).apply()
        }
        return handled
    }
}
