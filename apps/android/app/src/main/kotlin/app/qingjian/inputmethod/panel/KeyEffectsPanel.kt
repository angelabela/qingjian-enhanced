package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import app.qingjian.inputmethod.background.DynamicBackgroundActivity
import app.qingjian.inputmethod.keyboard.KeySounds
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.PanelMetrics

/** 独立的按键外观页：按键透明度、磨砂与 26 字母跑马灯集中管理。 */
@SuppressLint("ViewConstructor")
class KeyEffectsPanel(context: Context, palette: app.qingjian.inputmethod.theme.Palette, actions: PanelActions, headerHeight: Float)
    : PanelView(context, palette, actions, headerHeight) {
    private val prefs = context.getSharedPreferences(DynamicBackgroundActivity.PREFS, Context.MODE_PRIVATE)
    private val card = RectF()
    private val scroll = scrollable(false) { x, y -> card.contains(x, y) }
    private var activeSlider = -1
    private var activeStepperIndex = -1
    private var activeStepperDelta = 0
    private var consumingStepperGesture = false
    private val critterStepperRepeat = object : Runnable {
        override fun run() {
            val index = activeStepperIndex
            if (index < 0) return
            adjustCritterControl(index, activeStepperDelta)
            postDelayed(this, 72L)
        }
    }
    private val effectsMasterEnabled get() = prefs.getBoolean(KEY_EFFECTS_MASTER, true)
    private val alpha get() = if (effectsMasterEnabled) prefs.getInt(KEY_ALPHA, 100).coerceIn(0, 100) else 100
    private val keyVisualStyle get() = prefs.getInt(KEY_VISUAL_STYLE, 0).let { if (it in KEY_STYLE_VALUES) it else 0 }
    private val keyVisualStyleIndex get() = KEY_STYLE_VALUES.indexOf(keyVisualStyle).coerceAtLeast(0)
    private val styleOnePreset get() = prefs.getInt(KEY_STYLE_ONE_PRESET, 0).coerceIn(0, 4)
    private val frosted get() = prefs.getBoolean(KEY_FROSTED, false)
    private val floatingKeys get() = prefs.getBoolean(KEY_FLOATING_KEYS, false)
    private val keyHighlight get() = prefs.getBoolean(KEY_KEY_HIGHLIGHT, false)
    private val physicalPress get() = prefs.getBoolean(KEY_PHYSICAL_PRESS, false)
    private val clickWave get() = prefs.getBoolean(KEY_CLICK_WAVE, false)
    private val waterRipple get() = prefs.getBoolean(KEY_WATER_RIPPLE, false)
    private val firefly get() = prefs.getBoolean(KEY_FIREFLY, false)
    private val dandelion get() = prefs.getBoolean(KEY_FIREFLY_DANDELION, false)
    private val fallingPetals get() = prefs.getBoolean(KEY_FIREFLY_PETALS, false)
    private val plants get() = prefs.getBoolean(KEY_PLANTS, false)
    private val critters get() = prefs.getBoolean(KEY_CRITTERS, false)
    private val critterPreset get() = prefs.getString(KEY_CRITTER_PRESET, "NORMAL") ?: "NORMAL"
    private val critterExpanded get() = prefs.getBoolean(KEY_CRITTER_EXPANDED, false)
    private val clickBurstEnabled get() = prefs.getBoolean(KEY_CLICK_BURST, false)
    private val clickBurstShape get() = prefs.getInt(KEY_CLICK_BURST_SHAPE, 0).coerceIn(0, 4)
    private val clickBurstNotePalette get() = prefs.getInt(KEY_CLICK_BURST_NOTE_PALETTE, 0).coerceIn(0, 3)
    private val critterAntSize get() = prefs.getInt(KEY_CRITTER_ANT_SIZE_DP, 14).coerceIn(6, 24)
    private val critterCentipedeSize get() = prefs.getInt(KEY_CRITTER_CENTIPEDE_SIZE_DP, 74).coerceIn(40, 180)
    private val critterSpiderSize get() = prefs.getInt(KEY_CRITTER_SPIDER_SIZE, 100).coerceIn(50, 200)
    private val critterSnakeSize get() = prefs.getInt(KEY_CRITTER_SNAKE_SIZE_DP, 120).coerceIn(60, 280)
    private val fireflySkinMode get() = prefs.getString(KEY_FIREFLY_SKIN_MODE, "AUTO") ?: "AUTO"
    private val keyStretch get() = prefs.getBoolean(KEY_STRETCH, false)
    private val gravityDrop get() = prefs.getBoolean(KEY_GRAVITY_DROP, false)
    private val neon get() = prefs.getBoolean(KEY_NEON, false)
    private val simulatedFloat get() = prefs.getBoolean(KEY_SIMULATED_FLOAT, false)
    private val borderless get() = prefs.getBoolean(KEY_BORDERLESS, false)
    private val pressGlow get() = prefs.getBoolean(KEY_PRESS_GLOW, false)
    private val backgroundHalo get() = prefs.getBoolean(KEY_BACKGROUND_HALO, false)
    private val pressGlowColor get() = prefs.getInt(KEY_PRESS_GLOW_COLOR, 0).takeIf { it != 0 } ?: palette.brand
    private val borderColor get() = prefs.getInt(KEY_BORDER_COLOR, 0).takeIf { it != 0 }
        ?: BORDER_COLORS[prefs.getInt(KEY_BORDER_INDEX, 0).coerceIn(0, BORDER_COLORS.lastIndex)]
    private val backgroundColor get() = prefs.getInt(KEY_BACKGROUND_COLOR, 0).takeIf { it != 0 }
        ?: BACKGROUND_COLORS[prefs.getInt(KEY_BACKGROUND_INDEX, 0).coerceIn(0, BACKGROUND_COLORS.lastIndex)]
    private fun top() = card.top + ink.dp(12f)
    private fun alphaTop() = top() + ink.dp(4f)
    private fun alphaTrackY() = alphaTop() + ink.dp(40f)
    private fun keyStyleTop() = alphaTop() + ink.dp(60f)
    private fun styleOnePresetTop() = keyStyleTop() + ink.dp(112f)
    private fun styleOnePresetHeight() = if (keyVisualStyle == 7) ink.dp(110f) else 0f
    private fun frostedTop() = styleOnePresetTop() + styleOnePresetHeight()
    private fun floatingKeysTop() = frostedTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun keyHighlightTop() = floatingKeysTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun physicalPressTop() = keyHighlightTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun clickWaveTop() = physicalPressTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun gravityDropTop() = clickWaveTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun waterRippleTop() = gravityDropTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun fireflyTop() = waterRippleTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun fireflySkinModeTop() = fireflyTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun fireflyModeChipWidth(): Float = ((card.width() - ink.dp(190f) - ink.dp(8f)) / 3f).coerceAtLeast(ink.dp(38f))
    private fun fireflyModeStartX(): Float = card.right - ink.dp(12f) - fireflyModeChipWidth() * 3f - ink.dp(8f)
    private fun fireflyCountTop() = fireflySkinModeTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private val fireflyButterflyCount get() = prefs.getInt(KEY_FIREFLY_BUTTERFLY_COUNT, 4).coerceIn(1, 12)
    private fun dandelionTop() = fireflyCountTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun fallingPetalsTop() = dandelionTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun plantsTop() = fallingPetalsTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun crittersTop() = plantsTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun critterPresetTop() = crittersTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun critterPresetChipWidth(): Float = ((card.width() - ink.dp(142f)) / 3f).coerceAtLeast(ink.dp(42f))
    private fun critterPresetStartX(): Float = card.right - ink.dp(12f) - critterPresetChipWidth() * 3f - ink.dp(8f)
    private fun critterControlRow(index: Int) = when (index) {
        0, 1 -> 0
        2, 3 -> 1
        4 -> 2
        5 -> 3
        else -> 4
    }
    private fun critterControlTop(index: Int) =
        critterPresetTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP * (critterControlRow(index) + 1))
    private fun critterAntCountTop() = critterControlTop(0)
    private fun critterAntSizeTop() = critterControlTop(1)
    private fun critterCentipedeCountTop() = critterControlTop(2)
    private fun critterCentipedeSizeTop() = critterControlTop(3)
    private fun critterSpiderSizeTop() = critterControlTop(4)
    private fun critterSnakeSizeTop() = critterControlTop(5)
    private val critterAntCount get() = prefs.getInt(KEY_CRITTER_ANT_COUNT, 5).coerceIn(1, 12)
    private val critterCentipedeCount get() = prefs.getInt(KEY_CRITTER_CENTIPEDE_COUNT, 1).coerceIn(0, 3)
    private fun clickBurstTop() = if (critterExpanded) critterControlTop(6) + ink.dp(PanelMetrics.CONTROL_ROW_DP)
        else crittersTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun clickBurstShapeTop() = clickBurstTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun clickBurstPaletteTop() = clickBurstShapeTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun stretchTop() = clickBurstShapeTop() + if (clickBurstEnabled) ink.dp(PanelMetrics.CONTROL_ROW_DP * if (clickBurstShape == 4) 2 else 1) else 0f
    private fun neonTop() = stretchTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun simulatedFloatTop() = neonTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun borderlessTop() = simulatedFloatTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun pressGlowTop() = borderlessTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun backgroundHaloTop() = pressGlowTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun pressGlowColorTop() = backgroundHaloTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun borderTop() = pressGlowColorTop() + ink.dp(82f)
    private fun borderTrackY() = borderTop() + ink.dp(36f)
    private fun backgroundTop() = borderTop() + ink.dp(82f)
    private fun backgroundTrackY() = backgroundTop() + ink.dp(36f)
    private fun restoreTop() = backgroundTop() + ink.dp(82f)
    private fun imageTop() = restoreTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun contentBottom() = imageTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP + 28f)

    private fun notifyChanged() {
        context.sendBroadcast(Intent(DynamicBackgroundActivity.ACTION_SETTINGS_CHANGED).setPackage(context.packageName))
        invalidate()
    }

    override fun accessibilityElements(): List<AccessibilityElement> {
        if (card.isEmpty) return emptyList()
        val offset = scroll.offset
        val left = card.left + ink.dp(8f)
        val right = card.right - ink.dp(8f)
        val elements = mutableListOf<AccessibilityElement>()
        val trackLeft = card.left + ink.dp(18f)
        val trackRight = card.right - ink.dp(18f)
        val trackY = alphaTrackY() - offset
        elements += AccessibilityElement(
            label = "按键透明度，$alpha%",
            bounds = RectF(trackLeft, trackY - ink.dp(14f), trackRight, trackY + ink.dp(14f)),
            rangeMin = 0f,
            rangeMax = 100f,
            rangeCurrent = alpha.toFloat(),
            onSetProgress = { value ->
                prefs.edit().putInt(KEY_ALPHA, value.toInt().coerceIn(0, 100)).apply()
                notifyChanged()
            },
        )
        val styleStep = (card.width() - ink.dp(28f)) / 4f
        KEY_STYLE_LABELS.forEachIndexed { index, label ->
            val row = index / 4
            val col = index % 4
            val x = card.left + ink.dp(14f) + col * styleStep
            val topY = keyStyleTop() - offset + ink.dp(25f + row * 36f)
            elements += AccessibilityElement(
                "按键风格 " + label + (if (index == keyVisualStyleIndex) "，已选中" else ""),
                RectF(x, topY, x + styleStep - ink.dp(3f), topY + ink.dp(32f)),
                selected = index == keyVisualStyleIndex,
            )
        }
        val presetStep = (card.width() - ink.dp(28f)) / 5f
        if (keyVisualStyle == 7) {
            STYLE_ONE_PRESET_LABELS.forEachIndexed { index, label ->
                val leftX = card.left + ink.dp(14f) + index * presetStep
                val topY = styleOnePresetTop() - offset + ink.dp(25f)
                elements += AccessibilityElement(
                    "样式一：$label" + if (index == styleOnePreset) "，已选中" else "",
                    RectF(leftX, topY, leftX + presetStep - ink.dp(3f), topY + ink.dp(48f)),
                    selected = index == styleOnePreset,
                )
            }
        }
        listOf(
            Triple(frostedTop(), "按键磨砂效果", frosted),
            Triple(floatingKeysTop(), "所有按键浮动效果", floatingKeys),
            Triple(keyHighlightTop(), "添加按键高光", keyHighlight),
            Triple(physicalPressTop(), "真实按键按压", physicalPress),
            Triple(clickWaveTop(), "点击形变回弹波浪", clickWave),
            Triple(gravityDropTop(), "重力下坠效果", gravityDrop),
            Triple(waterRippleTop(), "水滴涟漪效果", waterRipple),
            Triple(fireflyTop(), "萤火虫键盘", firefly),
            Triple(stretchTop(), "滑动拉伸键", keyStretch),
            Triple(neonTop(), "霓虹发光键（连击变色）", neon),
            Triple(simulatedFloatTop(), "模拟真实浮动效果", simulatedFloat),
            Triple(borderlessTop(), "去掉按键边框", borderless),
            Triple(pressGlowTop(), "按下发光效果", pressGlow),
            Triple(backgroundHaloTop(), "点击按键背景光晕", backgroundHalo),
            Triple(dandelionTop(), "蒲公英种子", dandelion),
            Triple(fallingPetalsTop(), "飘落花瓣", fallingPetals),
            Triple(plantsTop(), "植物和花朵", plants),
            Triple(crittersTop(), "蚂蚁与蜈蚣", critters),
            Triple(clickBurstTop(), "按键点击效果", clickBurstEnabled),
        ).forEach { (rowTop, label, enabled) ->
            elements += AccessibilityElement(
                "$label，${if (enabled) "已开启" else "已关闭"}",
                RectF(left, rowTop - offset, right, rowTop + ink.dp(46f) - offset),
                selected = enabled,
                checked = enabled,
            )
        }
        listOf("AUTO" to "自动", "DAY" to "白天", "NIGHT" to "夜晚").forEachIndexed { index, item ->
            val step = fireflyModeChipWidth()
            val leftX = fireflyModeStartX() + index * (step + ink.dp(4f))
            elements += AccessibilityElement(
                "萤火虫昼夜模式：${item.second}${if (fireflySkinMode == item.first) "，已选中" else ""}",
                RectF(leftX, fireflySkinModeTop() - offset + ink.dp(8f), leftX + step, fireflySkinModeTop() - offset + ink.dp(40f)),
                selected = fireflySkinMode == item.first,
            )
        }
        val countY = fireflyCountTop() - offset + ink.dp(23f)
        elements += AccessibilityElement(
            label = "白天蝴蝶数量，${fireflyButterflyCount}只",
            bounds = RectF(trackLeft, countY - ink.dp(16f), trackRight, countY + ink.dp(16f)),
            rangeMin = 1f,
            rangeMax = 12f,
            rangeCurrent = fireflyButterflyCount.toFloat(),
            onSetProgress = { value ->
                prefs.edit().putInt(KEY_FIREFLY_BUTTERFLY_COUNT, value.toInt().coerceIn(1, 12)).apply()
                notifyChanged()
            },
        )
        elements += AccessibilityElement(
            if (critterExpanded) "收起动物数量与大小设置" else "展开动物数量与大小设置",
            RectF(card.right - ink.dp(96f), crittersTop() - offset, card.right - ink.dp(60f), crittersTop() - offset + ink.dp(46f)),
            selected = critterExpanded,
        )
        if (critterExpanded) {
            listOf("GENTLE" to "温和", "NORMAL" to "普通", "WILD" to "狂野").forEachIndexed { index, item ->
                val chip = critterPresetChipWidth()
                val x = critterPresetStartX() + index * (chip + ink.dp(4f))
                elements += AccessibilityElement(
                    "动物特效预设：${item.second}${if (critterPreset == item.first) "，已选中" else ""}",
                    RectF(x, critterPresetTop() - offset + ink.dp(7f), x + chip, critterPresetTop() - offset + ink.dp(39f)),
                    selected = critterPreset == item.first,
                )
            }
            val critterRows = listOf(
                "蚂蚁数量" to critterAntCountTop(),
                "蚂蚁大小" to critterAntSizeTop(),
                "蜈蚣数量" to critterCentipedeCountTop(),
                "蜈蚣长度" to critterCentipedeSizeTop(),
                "蜘蛛大小" to critterSpiderSizeTop(),
                "蛇长度" to critterSnakeSizeTop(),
                "壁虎大小" to critterControlTop(6),
            )
            critterRows.forEachIndexed { index, row ->
                val value = critterControlValue(index)
                val (cellLeft, cellRight) = critterControlCell(index)
                elements += AccessibilityElement(
                    "${row.first}，${critterControlDisplay(index, value)}",
                    RectF(cellLeft, row.second - offset + ink.dp(7f), cellRight, row.second - offset + ink.dp(39f)),
                    rangeMin = critterControlMin(index).toFloat(),
                    rangeMax = critterControlMax(index).toFloat(),
                    rangeCurrent = value.toFloat(),
                    onSetProgress = { progress ->
                        setCritterControlValue(index, progress.toInt())
                        notifyChanged()
                    },
                )
            }
        }
        if (clickBurstEnabled) {
            val step = (card.width() - ink.dp(28f)) / 5f
            CLICK_BURST_LABELS.forEachIndexed { index, label ->
                val leftX = card.left + ink.dp(14f) + index * step
                val selected = index == clickBurstShape
                elements += AccessibilityElement(
                    "按键点击效果：$label${if (selected) "，已选中" else ""}",
                    RectF(leftX, clickBurstShapeTop() - offset + ink.dp(5f),
                        leftX + step - ink.dp(3f), clickBurstShapeTop() - offset + ink.dp(49f)),
                    selected = selected,
                )
            }
        }
        fun addColors(rowTop: Float, label: String, colors: IntArray, selected: Int) {
            val step = minOf(ink.dp(24f), (card.width() - ink.dp(28f)) / colors.size)
            val size = minOf(ink.dp(19f), step - ink.dp(2f))
            val startX = card.left + ink.dp(14f)
            val y = rowTop + ink.dp(52f) - offset
            colors.forEachIndexed { index, _ ->
                val x = startX + index * step
                elements += AccessibilityElement(
                    "$label，第${index + 1}种${if (index == selected) "，已选中" else ""}",
                    RectF(x, y - ink.dp(3f), x + size, y + size + ink.dp(3f)),
                    selected = index == selected,
                )
            }
        }
        elements += AccessibilityElement(
            "按键边框 RGB 色相，${hueOf(borderColor).toInt()}度",
            RectF(trackLeft, borderTrackY() - offset - ink.dp(12f), trackRight, borderTrackY() - offset + ink.dp(12f)),
            rangeMin = 0f, rangeMax = 360f, rangeCurrent = hueOf(borderColor),
            onSetProgress = { setColorHue(1, it) },
        )
        elements += AccessibilityElement(
            "按键背景 RGB 色相，${hueOf(backgroundColor).toInt()}度",
            RectF(trackLeft, backgroundTrackY() - offset - ink.dp(12f), trackRight, backgroundTrackY() - offset + ink.dp(12f)),
            rangeMin = 0f, rangeMax = 360f, rangeCurrent = hueOf(backgroundColor),
            onSetProgress = { setColorHue(2, it) },
        )
        addColors(pressGlowColorTop(), "按键按下发光颜色", PRESET_COLORS, PRESET_COLORS.indexOf(pressGlowColor))
        elements += AccessibilityElement(
            "按键按下发光颜色默认主题色",
            RectF(defaultColorBounds(pressGlowColorTop())).apply { offset(0f, -offset) },
        )
        addColors(borderTop(), "按键边框效果", PRESET_COLORS, PRESET_COLORS.indexOf(borderColor))
        elements += AccessibilityElement(
            "按键边框效果默认颜色",
            RectF(defaultColorBounds(borderTop())).apply { offset(0f, -offset) },
        )
        addColors(backgroundTop(), "按键背景效果", PRESET_COLORS, PRESET_COLORS.indexOf(backgroundColor and 0x00FFFFFF or 0xFF000000.toInt()))
        elements += AccessibilityElement(
            "按键背景效果默认颜色",
            RectF(defaultColorBounds(backgroundTop())).apply { offset(0f, -offset) },
        )
        elements += AccessibilityElement(
            "恢复按键边框和背景默认主题色",
            RectF(card.left + ink.dp(14f), restoreTop() - offset + ink.dp(4f), card.right - ink.dp(14f), restoreTop() - offset + ink.dp(40f)),
        )
        elements += AccessibilityElement(
            if (prefs.getString(KEY_CUSTOM_IMAGE_URI, null).isNullOrBlank()) "选择按键背景图片" else "取消图片，恢复原按键颜色",
            RectF(card.left + ink.dp(14f), imageTop() - offset + ink.dp(4f), card.right - ink.dp(14f), imageTop() - offset + ink.dp(38f)),
        )
        val viewport = RectF(card.left, card.top + ink.dp(6f), card.right, card.bottom - ink.dp(6f))
        accessibilityScrollElement("按键效果设置列表，可滚动", viewport, scroll)?.let(elements::add)
        return elements.mapNotNull { element ->
            val visible = RectF(element.bounds)
            if (!visible.intersect(viewport)) null else element.copy(bounds = visible)
        }
    }

    override fun onDraw(canvas: Canvas) {
        drawHeader(canvas, null, app.qingjian.inputmethod.panel.base.PanelIcons.Icon.SETTINGS)
        ink.text(canvas, "按键效果", 16f, palette.text, width * 0.5f, headerHeight * 0.5f)
        card.set(ink.dp(10f), headerHeight, width - ink.dp(10f), height - ink.dp(8f))
        val masterBounds = RectF(card.left + ink.dp(12f), card.top + ink.dp(8f), card.right - ink.dp(12f), card.top + ink.dp(42f))
        ink.round(canvas, card, PanelMetrics.CARD_RADIUS_DP, palette.surface)
        // 总开关必须在卡片背景之后绘制，否则按钮、提示文字和图标会被卡片盖住。
        ink.round(canvas, masterBounds, 10f, if (effectsMasterEnabled) palette.brand else palette.functionalKey)
        ink.textStart(canvas, if (effectsMasterEnabled) "按键效果总开关 · 已开启" else "按键效果总开关 · 已关闭",
            13f, if (effectsMasterEnabled) palette.onBrand else palette.text,
            masterBounds.left + ink.dp(12f), masterBounds.centerY() + ink.dp(4f), masterBounds.right - ink.dp(62f))
        val switchWidth = ink.dp(38f)
        val switchHeight = ink.dp(22f)
        val switchLeft = masterBounds.right - ink.dp(12f) - switchWidth
        val switchTop = masterBounds.centerY() - switchHeight / 2f
        val switchRect = RectF(switchLeft, switchTop, switchLeft + switchWidth, switchTop + switchHeight)
        ink.round(canvas, switchRect, 11f, if (effectsMasterEnabled) palette.onBrand else palette.gloss)
        val thumbRadius = ink.dp(8f)
        val thumbX = if (effectsMasterEnabled) switchRect.right - thumbRadius - ink.dp(3f)
            else switchRect.left + thumbRadius + ink.dp(3f)
        ink.fill.color = if (effectsMasterEnabled) palette.brand else palette.surface
        canvas.drawCircle(thumbX, switchRect.centerY(), thumbRadius, ink.fill)
        val viewportBottom = card.bottom - ink.dp(6f)
        scroll.max = (contentBottom() - viewportBottom).coerceAtLeast(0f)
        canvas.save()
        canvas.clipRect(card.left, card.top + ink.dp(46f), card.right, viewportBottom)
        canvas.translate(0f, -scroll.offset + ink.dp(38f))
        ink.textStart(canvas, "按键透明度", 13f, palette.text, card.left + ink.dp(14f), alphaTop() + ink.dp(17f), card.right - ink.dp(68f))
        ink.text(canvas, "$alpha%", 12f, palette.brand, card.right - ink.dp(28f), alphaTop() + ink.dp(17f))
        val left = card.left + ink.dp(18f)
        val right = card.right - ink.dp(18f)
        val trackY = alphaTrackY()
        ink.fill.color = palette.functionalKey
        ink.fill.strokeWidth = ink.dp(4f)
        ink.fill.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(left, trackY, right, trackY, ink.fill)
        ink.fill.color = palette.brand
        val progressX = left + (right - left) * alpha / 100f
        canvas.drawLine(left, trackY, progressX, trackY, ink.fill)
        canvas.drawCircle(progressX, trackY, ink.dp(6f), ink.fill)
        drawKeyStyleChoice(canvas, keyStyleTop())
        if (keyVisualStyle == 7) drawStyleOnePresetChoice(canvas, styleOnePresetTop())
        drawToggle(canvas, frostedTop(), "按键磨砂效果", frosted, "开启后键帽增加柔和玻璃雾面")
        drawToggle(canvas, floatingKeysTop(), "所有按键浮动效果", floatingKeys, "所有键帽悬浮于面板上方，增加柔和投影")
        drawToggle(canvas, keyHighlightTop(), "添加按键高光", keyHighlight, "在键帽上沿增加柔和反光，不影响按压发光")
        drawToggle(canvas, physicalPressTop(), "真实按键按压", physicalPress, "按住时键帽下沉并轻微缩小，松手立即回弹")
        drawToggle(canvas, clickWaveTop(), "点击形变回弹波浪", clickWave, "按压时边缘沿法线产生衰减波形，松开后弹簧回弹，水波纹裁剪在键帽内")
        drawToggle(canvas, gravityDropTop(), "重力下坠效果", gravityDrop, "按键冲击波按距离依次传播，周围键帽下沉后弹回")
        drawToggle(canvas, waterRippleTop(), "水滴涟漪效果", waterRipple, "落点扩散三圈水波；波前扫过每个键时依次轻压并弹回")
        drawToggle(canvas, fireflyTop(), "萤火虫键盘", firefly, "夜晚萤火虫、白天蝴蝶；随时间自动切换")
        drawFireflySkinMode(canvas, fireflySkinModeTop())
        drawFireflyCount(canvas, fireflyCountTop())
        drawToggle(canvas, dandelionTop(), "蒲公英种子", dandelion, "少量带冠毛的种子随风飘过，阵风时轻轻上扬")
        drawToggle(canvas, fallingPetalsTop(), "飘落花瓣", fallingPetals, "花瓣缓慢旋转、左右轻摆并自然飘落")
        drawToggle(canvas, plantsTop(), "植物和花朵", plants, "草丛从按键边缘生长，包含雏菊、波斯菊、蒲公英和郁金香")
        drawToggle(canvas, crittersTop(), "蚂蚁与蜈蚣", critters, "蚂蚁、蜈蚣和蜘蛛在整个面板活动；可切换温和、普通、狂野预设")
        val expandBounds = RectF(card.right - ink.dp(96f), crittersTop() + ink.dp(6f), card.right - ink.dp(60f), crittersTop() + ink.dp(40f))
        ink.text(canvas, if (critterExpanded) "⌃" else "⌄", 17f, palette.brand, expandBounds.centerX(), expandBounds.centerY() + ink.dp(5f))
        if (critterExpanded) {
            drawCritterPreset(canvas, critterPresetTop())
            drawCritterStepper(canvas, 0, critterAntCountTop(), "蚂蚁数量")
            drawCritterStepper(canvas, 1, critterAntSizeTop(), "蚂蚁大小")
            drawCritterStepper(canvas, 2, critterCentipedeCountTop(), "蜈蚣数量")
            drawCritterStepper(canvas, 3, critterCentipedeSizeTop(), "蜈蚣长度")
            drawCritterStepper(canvas, 4, critterSpiderSizeTop(), "蜘蛛大小")
            drawCritterStepper(canvas, 5, critterSnakeSizeTop(), "蛇长度")
            drawCritterStepper(canvas, 6, critterControlTop(6), "壁虎大小")
        }
        drawToggle(canvas, clickBurstTop(), "按键点击效果", clickBurstEnabled, "按键抬起时迸出所选图案")
        if (clickBurstEnabled) {
            drawClickBurstChoices(canvas, clickBurstShapeTop())
            if (clickBurstShape == 4) drawNotePaletteChoices(canvas, clickBurstPaletteTop())
        }
        drawToggle(canvas, stretchTop(), "滑动拉伸键", keyStretch, "手指滑动时沿方向拉长、另一方向按面积补偿收缩，松手后弹簧回弹")
        drawToggle(canvas, neonTop(), "霓虹发光键（连击变色）", neon, "预渲染彩色光晕；连续输入升温变色，连击时迸发火花")
        drawToggle(canvas, simulatedFloatTop(), "模拟真实浮动效果", simulatedFloat, "按下键帽放大，周围按键向外挤压，松手后弹簧回位")
        drawToggle(canvas, borderlessTop(), "去掉按键边框", borderless, "隐藏键帽描边，保留背景、发光、按压和形变效果")
        drawToggle(canvas, pressGlowTop(), "按下发光效果", pressGlow, "按住按键发光，松手后渐淡；关闭不影响按键触摸")
        drawToggle(canvas, backgroundHaloTop(), "点击按键背景光晕", backgroundHalo, "光晕从触点向外扩散，绘制在半透明键帽下方")
        drawColorChoice(canvas, pressGlowColorTop(), "按下发光颜色", pressGlowColor, isBackground = false)
        drawDefaultColorBox(canvas, pressGlowColorTop(), palette.brand)
        drawColorChoice(canvas, borderTop(), "按键边框效果 RGB", borderColor, isBackground = false)
        drawDefaultColorBox(canvas, borderTop(), palette.surface)
        drawColorChoice(canvas, backgroundTop(), "按键背景效果 RGB", backgroundColor, isBackground = true)
        drawDefaultColorBox(canvas, backgroundTop(), palette.surface)
        val restoreBounds = RectF(card.left + ink.dp(14f), restoreTop() + ink.dp(4f), card.right - ink.dp(14f), restoreTop() + ink.dp(40f))
        ink.round(canvas, restoreBounds, 10f, palette.functionalKey)
        ink.text(canvas, "恢复默认主题色", 12f, palette.text, restoreBounds.centerX(), restoreBounds.centerY())
        val imageBounds = RectF(card.left + ink.dp(14f), imageTop() + ink.dp(4f), card.right - ink.dp(14f), imageTop() + ink.dp(38f))
        val hasImage = !prefs.getString(KEY_CUSTOM_IMAGE_URI, null).isNullOrBlank()
        ink.round(canvas, imageBounds, 9f, palette.functionalKey)
        ink.text(canvas, if (hasImage) "取消图片，恢复原按键颜色" else "选择按键背景图片",
            10.5f, palette.text, imageBounds.centerX(), imageBounds.centerY())
        canvas.restore()
    }

    private fun defaultColorBounds(rowTop: Float) = RectF(
        card.right - ink.dp(62f), rowTop + ink.dp(65f),
        card.right - ink.dp(14f), rowTop + ink.dp(81f),
    )

    private fun drawDefaultColorBox(canvas: Canvas, rowTop: Float, color: Int) {
        val bounds = defaultColorBounds(rowTop)
        ink.round(canvas, bounds, 5f, color)
        ink.fill.style = Paint.Style.STROKE
        ink.fill.strokeWidth = ink.dp(0.8f)
        ink.fill.color = palette.faint
        canvas.drawRoundRect(bounds, ink.dp(5f), ink.dp(5f), ink.fill)
        ink.fill.style = Paint.Style.FILL
        ink.text(canvas, "默认", 8.5f,
            if (android.graphics.Color.luminance(color) > 0.55f) android.graphics.Color.BLACK else android.graphics.Color.WHITE,
            bounds.centerX(), bounds.centerY())
    }

    private fun drawColorChoice(canvas: Canvas, rowTop: Float, label: String, selectedColor: Int, isBackground: Boolean) {
        ink.textStart(canvas, label, 12.5f, palette.text, card.left + ink.dp(14f), rowTop + ink.dp(17f), card.right - ink.dp(12f))
        val left = card.left + ink.dp(18f)
        val right = card.right - ink.dp(18f)
        val trackY = rowTop + ink.dp(36f)
        val track = RectF(left, trackY - ink.dp(4f), right, trackY + ink.dp(4f))
        val rainbow = intArrayOf(
            0xFFFF3030.toInt(), 0xFFFFD430.toInt(), 0xFF55E85A.toInt(),
            0xFF25DDE8.toInt(), 0xFF397BFF.toInt(), 0xFFB34DFF.toInt(), 0xFFFF3030.toInt(),
        )
        ink.fill.shader = android.graphics.LinearGradient(track.left, 0f, track.right, 0f, rainbow, null, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawRoundRect(track, ink.dp(4f), ink.dp(4f), ink.fill)
        ink.fill.shader = null
        val markerX = left + (right - left) * (hueOf(selectedColor) / 360f)
        ink.fill.color = palette.surface
        canvas.drawCircle(markerX, trackY, ink.dp(6f), ink.fill)
        ink.fill.color = selectedColor
        canvas.drawCircle(markerX, trackY, ink.dp(4f), ink.fill)

        val swatchStep = minOf(ink.dp(24f), (card.width() - ink.dp(28f)) / PRESET_COLORS.size)
        val swatchWidth = minOf(ink.dp(19f), swatchStep - ink.dp(2f))
        val swatchHeight = ink.dp(12f)
        var x = card.left + ink.dp(14f)
        val y = rowTop + ink.dp(52f)
        PRESET_COLORS.forEach { color ->
            val bounds = RectF(x, y, x + swatchWidth, y + swatchHeight)
            ink.fill.color = if (isBackground) (color and 0x00FFFFFF) or 0x55000000 else color
            canvas.drawRoundRect(bounds, ink.dp(3f), ink.dp(3f), ink.fill)
            val selected = (selectedColor and 0x00FFFFFF) == (color and 0x00FFFFFF)
            if (selected) {
                ink.fill.style = Paint.Style.STROKE
                ink.fill.strokeWidth = ink.dp(1.5f)
                ink.fill.color = palette.text
                canvas.drawRoundRect(RectF(bounds).apply { inset(-ink.dp(1.5f), -ink.dp(1.5f)) }, ink.dp(4f), ink.dp(4f), ink.fill)
                ink.fill.style = Paint.Style.FILL
            }
            x += swatchStep
        }
    }

    private fun drawKeyStyleChoice(canvas: Canvas, rowTop: Float) {
        ink.textStart(canvas, "按键风格", 12.5f, palette.text,
            card.left + ink.dp(14f), rowTop + ink.dp(15f), card.right - ink.dp(12f))
        val step = (card.width() - ink.dp(28f)) / 4f
        KEY_STYLE_LABELS.forEachIndexed { index, label ->
            val row = index / 4
            val col = index % 4
            val left = card.left + ink.dp(14f) + col * step
            val top = rowTop + ink.dp(25f + row * 36f)
            val bounds = RectF(left, top, left + step - ink.dp(3f), top + ink.dp(32f))
            val selected = index == keyVisualStyleIndex
            ink.round(canvas, bounds, 8f, if (selected) palette.brand else palette.functionalKey)
            ink.text(canvas, label, 9.5f, if (selected) palette.onBrand else palette.text,
                bounds.centerX(), bounds.centerY())
        }
    }

    private fun drawStyleOnePresetChoice(canvas: Canvas, rowTop: Float) {
        ink.textStart(canvas, "样式一预设", 12f, palette.text,
            card.left + ink.dp(14f), rowTop + ink.dp(15f), card.right - ink.dp(12f))
        val step = (card.width() - ink.dp(28f)) / 5f
        STYLE_ONE_PRESET_LABELS.forEachIndexed { index, label ->
            val left = card.left + ink.dp(14f) + index * step
            val bounds = RectF(left, rowTop + ink.dp(25f), left + step - ink.dp(3f), rowTop + ink.dp(73f))
            val selected = index == styleOnePreset
            ink.round(canvas, bounds, 8f, if (selected) palette.brand else palette.functionalKey)
            ink.text(canvas, label, 8.5f, if (selected) palette.onBrand else palette.text, bounds.centerX(), bounds.centerY())
        }
    }

    private fun drawFireflySkinMode(canvas: Canvas, rowTop: Float) {
        ink.textStart(canvas, "昼夜切换", 12f, palette.text, card.left + ink.dp(14f), rowTop + ink.dp(28f), card.right - ink.dp(190f))
        val labels = arrayOf("自动", "白天", "夜晚")
        val values = arrayOf("AUTO", "DAY", "NIGHT")
        val gap = ink.dp(4f)
        val chipWidth = fireflyModeChipWidth()
        val startX = fireflyModeStartX()
        labels.forEachIndexed { index, label ->
            val bounds = RectF(startX + index * (chipWidth + gap), rowTop + ink.dp(8f),
                startX + index * (chipWidth + gap) + chipWidth, rowTop + ink.dp(40f))
            val selected = fireflySkinMode == values[index]
            ink.round(canvas, bounds, 9f, if (selected) palette.brand else palette.functionalKey)
            ink.text(canvas, label, 10f, if (selected) palette.onBrand else palette.text,
                bounds.centerX(), bounds.centerY() + ink.dp(3f))
        }
    }

    private fun drawFireflyCount(canvas: Canvas, rowTop: Float) {
        val cy = rowTop + ink.dp(23f)
        ink.textStart(canvas, "白天蝴蝶数量", 12f, palette.text,
            card.left + ink.dp(14f), cy + ink.dp(4f), card.right - ink.dp(154f))
        val minus = RectF(card.right - ink.dp(132f), cy - ink.dp(15f),
            card.right - ink.dp(98f), cy + ink.dp(15f))
        val value = RectF(card.right - ink.dp(94f), cy - ink.dp(15f),
            card.right - ink.dp(48f), cy + ink.dp(15f))
        val plus = RectF(card.right - ink.dp(44f), cy - ink.dp(15f),
            card.right - ink.dp(10f), cy + ink.dp(15f))
        ink.round(canvas, minus, 8f, palette.functionalKey)
        ink.round(canvas, value, 8f, palette.surface)
        ink.round(canvas, plus, 8f, palette.brand)
        ink.text(canvas, "−", 17f, palette.text, minus.centerX(), minus.centerY() + ink.dp(5f))
        ink.text(canvas, "${fireflyButterflyCount}只", 10f, palette.text, value.centerX(), value.centerY() + ink.dp(3f))
        ink.text(canvas, "+", 17f, palette.onBrand, plus.centerX(), plus.centerY() + ink.dp(5f))
    }

    private fun drawCritterPreset(canvas: Canvas, rowTop: Float) {
        val labels = arrayOf("GENTLE" to "温和", "NORMAL" to "普通", "WILD" to "狂野")
        val chip = critterPresetChipWidth()
        val start = critterPresetStartX()
        ink.textStart(canvas, "活动模式", 11f, palette.text, card.left + ink.dp(14f), rowTop + ink.dp(24f), start - card.left - ink.dp(20f))
        labels.forEachIndexed { index, item ->
            val left = start + index * (chip + ink.dp(4f))
            val bounds = RectF(left, rowTop + ink.dp(7f), left + chip, rowTop + ink.dp(39f))
            val selected = critterPreset == item.first
            ink.round(canvas, bounds, 9f, if (selected) palette.brand else palette.functionalKey)
            ink.text(canvas, item.second, 10f, if (selected) palette.onBrand else palette.text, bounds.centerX(), bounds.centerY())
        }
    }

    private fun critterControlMin(index: Int) = when (index) {
        0 -> 1
        2 -> 0
        else -> 50
    }
    private fun critterControlMax(index: Int) = when (index) {
        0 -> 12
        2 -> 3
        1 -> 170
        6 -> 400
        else -> 200
    }
    private fun critterControlStep(index: Int) = 1
    private fun percentFromDp(value: Int, base: Int, min: Int = 50, max: Int = 200): Int =
        ((value * 100f / base) + 0.5f).toInt().coerceIn(min, max)
    private fun critterControlValue(index: Int): Int = when (index) {
        0 -> critterAntCount
        1 -> prefs.getInt(KEY_CRITTER_ANT_SIZE_PERCENT, percentFromDp(critterAntSize, 14, 50, 170)).coerceIn(50, 170)
        2 -> critterCentipedeCount
        3 -> prefs.getInt(KEY_CRITTER_CENTIPEDE_SIZE_PERCENT, percentFromDp(critterCentipedeSize, 74)).coerceIn(50, 200)
        4 -> critterSpiderSize
        5 -> prefs.getInt(KEY_CRITTER_SNAKE_SIZE_PERCENT, percentFromDp(critterSnakeSize, 120)).coerceIn(50, 200)
        else -> prefs.getInt(KEY_CRITTER_GECKO_SIZE_PERCENT, 100).coerceIn(50, 400)
    }
    private fun critterControlDisplay(index: Int, value: Int): String = when (index) {
        0 -> "${value}只"
        2 -> "${value}条"
        else -> "${value}%"
    }
    private fun setCritterControlValue(index: Int, rawValue: Int) {
        val value = rawValue.coerceIn(critterControlMin(index), critterControlMax(index))
        val editor = prefs.edit()
        when (index) {
            0 -> editor.putInt(KEY_CRITTER_ANT_COUNT, value)
            1 -> editor.putInt(KEY_CRITTER_ANT_SIZE_PERCENT, value)
                .putInt(KEY_CRITTER_ANT_SIZE_DP, ((14 * value + 50) / 100).coerceIn(6, 24))
            2 -> editor.putInt(KEY_CRITTER_CENTIPEDE_COUNT, value)
            3 -> editor.putInt(KEY_CRITTER_CENTIPEDE_SIZE_PERCENT, value)
                .putInt(KEY_CRITTER_CENTIPEDE_SIZE_DP, ((74 * value + 50) / 100).coerceIn(40, 180))
            4 -> editor.putInt(KEY_CRITTER_SPIDER_SIZE, value)
            5 -> editor.putInt(KEY_CRITTER_SNAKE_SIZE_PERCENT, value)
                .putInt(KEY_CRITTER_SNAKE_SIZE_DP, ((120 * value + 50) / 100).coerceIn(60, 280))
            else -> editor.putInt(KEY_CRITTER_GECKO_SIZE_PERCENT, value)
        }
        editor.apply()
    }
    private fun critterControlCell(index: Int): Pair<Float, Float> {
        if (index < 4) {
            val cellWidth = (card.width() - ink.dp(28f)) / 2f
            val left = card.left + ink.dp(14f) + (index % 2) * cellWidth
            return left to (left + cellWidth - ink.dp(4f))
        }
        return (card.left + ink.dp(14f)) to (card.right - ink.dp(14f))
    }

    private fun critterStepperRects(index: Int, rowTop: Float): Triple<RectF, RectF, RectF> {
        val (_, cellRight) = critterControlCell(index)
        val cy = rowTop + ink.dp(23f)
        val buttonWidth = ink.dp(if (index < 4) 24f else 30f)
        val valueWidth = ink.dp(if (index < 4) 34f else 42f)
        val gap = ink.dp(3f)
        val plus = RectF(cellRight - buttonWidth, cy - ink.dp(14f), cellRight, cy + ink.dp(14f))
        val value = RectF(plus.left - gap - valueWidth, cy - ink.dp(14f), plus.left - gap, cy + ink.dp(14f))
        val minus = RectF(value.left - gap - buttonWidth, cy - ink.dp(14f), value.left - gap, cy + ink.dp(14f))
        return Triple(minus, value, plus)
    }

    private fun drawCritterStepper(canvas: Canvas, index: Int, rowTop: Float, label: String) {
        val cy = rowTop + ink.dp(23f)
        val (cellLeft, _) = critterControlCell(index)
        val (minus, valueBounds, plus) = critterStepperRects(index, rowTop)
        ink.textStart(
            canvas, label, if (index < 4) 10f else 11.5f, palette.text,
            cellLeft, cy + ink.dp(4f), (minus.left - ink.dp(5f)).coerceAtLeast(cellLeft + ink.dp(28f)),
        )
        ink.round(canvas, minus, 8f, palette.functionalKey)
        ink.round(canvas, valueBounds, 8f, palette.surface)
        ink.round(canvas, plus, 8f, palette.brand)
        ink.text(canvas, "−", 16f, palette.text, minus.centerX(), minus.centerY() + ink.dp(5f))
        ink.text(canvas, critterControlDisplay(index, critterControlValue(index)), 9.5f, palette.text,
            valueBounds.centerX(), valueBounds.centerY() + ink.dp(3f))
        ink.text(canvas, "+", 16f, palette.onBrand, plus.centerX(), plus.centerY() + ink.dp(5f))
    }

    private fun critterStepperButtonAt(x: Float, contentY: Float): Pair<Int, Int>? {
        for (index in 0..6) {
            val rowTop = critterControlTop(index)
            if (contentY < rowTop || contentY >= rowTop + ink.dp(PanelMetrics.CONTROL_ROW_DP)) continue
            val (minus, _, plus) = critterStepperRects(index, rowTop)
            if (minus.contains(x, contentY)) return index to -critterControlStep(index)
            if (plus.contains(x, contentY)) return index to critterControlStep(index)
        }
        return null
    }

    private fun isCritterStepperRow(contentY: Float): Boolean =
        (0..6).any { index ->
            val rowTop = critterControlTop(index)
            contentY >= rowTop && contentY < rowTop + ink.dp(PanelMetrics.CONTROL_ROW_DP)
        }

    private fun adjustCritterControl(index: Int, delta: Int) {
        val current = critterControlValue(index)
        val next = (current + delta).coerceIn(critterControlMin(index), critterControlMax(index))
        if (next == current) return
        setCritterControlValue(index, next)
        notifyChanged()
    }

    private fun stopCritterStepper() {
        removeCallbacks(critterStepperRepeat)
        activeStepperIndex = -1
        activeStepperDelta = 0
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    private fun handleCritterStepperTap(x: Float, contentY: Float): Boolean {
        val hit = critterStepperButtonAt(x, contentY)
        if (hit != null) adjustCritterControl(hit.first, hit.second)
        return hit != null || isCritterStepperRow(contentY)
    }

    private fun drawClickBurstChoices(canvas: Canvas, rowTop: Float) {
        val step = (card.width() - ink.dp(28f)) / 5f
        CLICK_BURST_LABELS.forEachIndexed { index, label ->
            val left = card.left + ink.dp(14f) + index * step
            val bounds = RectF(left, rowTop + ink.dp(5f), left + step - ink.dp(3f), rowTop + ink.dp(49f))
            val selected = index == clickBurstShape
            ink.round(canvas, bounds, 8f, if (selected) palette.brand else palette.functionalKey)
            ink.text(canvas, CLICK_BURST_GLYPHS[index], 16f,
                if (selected) palette.onBrand else palette.text, bounds.centerX(), bounds.top + ink.dp(17f))
            ink.text(canvas, label, 8.5f,
                if (selected) palette.onBrand else palette.text, bounds.centerX(), bounds.bottom - ink.dp(7f))
        }
    }

    private fun drawNotePaletteChoices(canvas: Canvas, rowTop: Float) {
        val labels = arrayOf("默认", "暖色", "粉彩", "霓虹")
        val swatches = arrayOf(
            intArrayOf(0xFF8E6CFF.toInt(), 0xFF4DA3FF.toInt(), 0xFF3DDBB0.toInt(), 0xFFFF7AA8.toInt()),
            intArrayOf(0xFFFF7043.toInt(), 0xFFFFB300.toInt(), 0xFFE91E63.toInt(), 0xFF8E24AA.toInt()),
            intArrayOf(0xFFFFB7C5.toInt(), 0xFFB8D8FF.toInt(), 0xFFC8E6C9.toInt(), 0xFFFFE0B2.toInt()),
            intArrayOf(0xFF00E5FF.toInt(), 0xFF76FF03.toInt(), 0xFFFF00E5.toInt(), 0xFFFFEA00.toInt())
        )
        val step = (card.width() - ink.dp(28f)) / 4f
        labels.forEachIndexed { index, label ->
            val left = card.left + ink.dp(14f) + index * step
            val bounds = RectF(left, rowTop + ink.dp(5f), left + step - ink.dp(4f), rowTop + ink.dp(49f))
            val selected = index == clickBurstNotePalette
            ink.round(canvas, bounds, 8f, if (selected) palette.brand else palette.functionalKey)
            swatches[index].forEachIndexed { colorIndex, color ->
                ink.fill.color = color
                canvas.drawCircle(bounds.left + ink.dp(9f) + colorIndex * ink.dp(9f), bounds.top + ink.dp(14f), ink.dp(3.2f), ink.fill)
            }
            ink.text(canvas, label, 9f, if (selected) palette.onBrand else palette.text,
                bounds.centerX(), bounds.bottom - ink.dp(7f))
        }
    }

    private fun drawToggle(canvas: Canvas, rowTop: Float, label: String, enabled: Boolean, note: String) {
        val cy = rowTop + ink.dp(23f)
        ink.textStart(canvas, label, 13f, palette.text, card.left + ink.dp(14f), cy - ink.dp(5f), card.right - ink.dp(78f))
        ink.textStart(canvas, note, 9.5f, palette.gloss, card.left + ink.dp(14f), cy + ink.dp(11f), card.right - ink.dp(78f))
        val cx = card.right - ink.dp(38f)
        val bounds = RectF(cx - ink.dp(20f), cy - ink.dp(12f), cx + ink.dp(20f), cy + ink.dp(12f))
        ink.round(canvas, bounds, 12f, if (enabled) palette.brand else palette.functionalKey)
        ink.fill.color = palette.surface
        canvas.drawCircle(if (enabled) cx + ink.dp(8f) else cx - ink.dp(8f), cy, ink.dp(9f), ink.fill)
    }

    override fun onTap(x: Float, y: Float) {
        if (isRightIcon(x, y)) { actions.openSettings(); return }
        if (!card.contains(x, y)) return
        val masterBounds = RectF(card.left + ink.dp(12f), card.top + ink.dp(8f), card.right - ink.dp(12f), card.top + ink.dp(42f))
        if (masterBounds.contains(x, y)) {
            prefs.edit().putBoolean(KEY_EFFECTS_MASTER, !effectsMasterEnabled).apply()
            notifyChanged()
            return
        }
        if (!card.contains(x, y)) return
        val contentY = y + scroll.offset - ink.dp(38f)
        if (contentY >= keyStyleTop() && contentY < styleOnePresetTop()) {
            val step = (card.width() - ink.dp(28f)) / 4f
            val col = ((x - card.left - ink.dp(14f)) / step.coerceAtLeast(1f)).toInt().coerceIn(0, 3)
            val row = ((contentY - keyStyleTop() - ink.dp(25f)) / ink.dp(36f)).toInt().coerceIn(0, 1)
            val index = (row * 4 + col).coerceIn(0, KEY_STYLE_VALUES.lastIndex)
            prefs.edit().putInt(KEY_VISUAL_STYLE, KEY_STYLE_VALUES[index]).apply()
            notifyChanged()
        } else if (keyVisualStyle == 7 && contentY >= styleOnePresetTop() && contentY < frostedTop()) {
            val step = (card.width() - ink.dp(28f)) / 5f
            val index = ((x - card.left - ink.dp(14f)) / step.coerceAtLeast(1f)).toInt().coerceIn(0, 4)
            prefs.edit().putInt(KEY_STYLE_ONE_PRESET, index).apply()
            notifyChanged()
        } else if (contentY >= frostedTop() && contentY < floatingKeysTop()) {
            prefs.edit().putBoolean(KEY_FROSTED, !frosted).apply()
            notifyChanged()
        } else if (contentY >= floatingKeysTop() && contentY < keyHighlightTop()) {
            prefs.edit().putBoolean(KEY_FLOATING_KEYS, !floatingKeys).apply()
            notifyChanged()
        } else if (contentY >= keyHighlightTop() && contentY < physicalPressTop()) {
            prefs.edit().putBoolean(KEY_KEY_HIGHLIGHT, !keyHighlight).apply()
            notifyChanged()
        } else if (contentY >= physicalPressTop() && contentY < clickWaveTop()) {
            prefs.edit().putBoolean(KEY_PHYSICAL_PRESS, !physicalPress).apply()
            notifyChanged()
        } else if (contentY >= clickWaveTop() && contentY < gravityDropTop()) {
            prefs.edit().putBoolean(KEY_CLICK_WAVE, !clickWave).apply()
            notifyChanged()
        } else if (contentY >= gravityDropTop() && contentY < waterRippleTop()) {
            prefs.edit().putBoolean(KEY_GRAVITY_DROP, !gravityDrop).apply()
            notifyChanged()
        } else if (contentY >= waterRippleTop() && contentY < fireflyTop()) {
            prefs.edit().putBoolean(KEY_WATER_RIPPLE, !waterRipple).apply()
            notifyChanged()
        } else if (contentY >= fireflyTop() && contentY < fireflySkinModeTop()) {
            prefs.edit().putBoolean(KEY_FIREFLY, !firefly).apply()
            notifyChanged()
        } else if (contentY >= fireflySkinModeTop() && contentY < fireflyCountTop()) {
            val values = arrayOf("AUTO", "DAY", "NIGHT")
            val relativeX = x - fireflyModeStartX()
            val chipWidth = fireflyModeChipWidth()
            val step = chipWidth + ink.dp(4f)
            val index = (relativeX / step).toInt().coerceIn(0, 2)
            if (relativeX >= 0f && relativeX <= chipWidth * 3f + ink.dp(8f)) {
                prefs.edit().putString(KEY_FIREFLY_SKIN_MODE, values[index]).apply()
                notifyChanged()
            }
        } else if (contentY >= fireflyCountTop() && contentY < dandelionTop()) {
            val minusLeft = card.right - ink.dp(132f)
            val plusLeft = card.right - ink.dp(44f)
            val next = when {
                x in minusLeft..(card.right - ink.dp(98f)) -> (fireflyButterflyCount - 1).coerceAtLeast(1)
                x in plusLeft..(card.right - ink.dp(10f)) -> (fireflyButterflyCount + 1).coerceAtMost(12)
                else -> fireflyButterflyCount
            }
            if (next != fireflyButterflyCount) {
                prefs.edit().putInt(KEY_FIREFLY_BUTTERFLY_COUNT, next).apply()
                notifyChanged()
            }
        } else if (contentY >= dandelionTop() && contentY < fallingPetalsTop()) {
            prefs.edit().putBoolean(KEY_FIREFLY_DANDELION, !dandelion).apply()
            notifyChanged()
        } else if (contentY >= fallingPetalsTop() && contentY < plantsTop()) {
            prefs.edit().putBoolean(KEY_FIREFLY_PETALS, !fallingPetals).apply()
            notifyChanged()
        } else if (contentY >= plantsTop() && contentY < crittersTop()) {
            prefs.edit().putBoolean(KEY_PLANTS, !plants).apply()
            notifyChanged()
        } else if (contentY >= crittersTop() && contentY < critterPresetTop()) {
            if (x >= card.right - ink.dp(100f) && x <= card.right - ink.dp(56f)) {
                prefs.edit().putBoolean(KEY_CRITTER_EXPANDED, !critterExpanded).apply()
            } else {
                prefs.edit().putBoolean(KEY_CRITTERS, !critters).apply()
            }
            notifyChanged()
        } else if (critterExpanded && contentY >= critterPresetTop() && contentY < critterAntCountTop()) {
            val chip = critterPresetChipWidth()
            val relativeX = x - critterPresetStartX()
            val step = chip + ink.dp(4f)
            val index = (relativeX / step).toInt().coerceIn(0, 2)
            if (relativeX >= 0f && relativeX <= chip * 3f + ink.dp(8f)) {
                val value = arrayOf("GENTLE", "NORMAL", "WILD")[index]
                prefs.edit().putString(KEY_CRITTER_PRESET, value).apply()
                notifyChanged()
            }
        } else if (critterExpanded && handleCritterStepperTap(x, contentY)) {
            // 生物数量和大小统一使用与白天蝴蝶相同的减号/数值/加号控件。
        } else if (contentY >= clickBurstTop() && contentY < clickBurstShapeTop()) {
            val enabled = !clickBurstEnabled
            prefs.edit().putBoolean(KEY_CLICK_BURST, enabled).apply()
            if (enabled) KeySounds.prepareClickBurst(context)
            notifyChanged()
        } else if (clickBurstEnabled && contentY >= clickBurstShapeTop() && contentY < clickBurstPaletteTop()) {
            val step = (card.width() - ink.dp(28f)) / 5f
            val index = ((x - card.left - ink.dp(14f)) / step.coerceAtLeast(1f)).toInt().coerceIn(0, 4)
            prefs.edit().putInt(KEY_CLICK_BURST_SHAPE, index).apply()
            KeySounds.prepareClickBurst(context)
            notifyChanged()
        } else if (clickBurstEnabled && clickBurstShape == 4 && contentY >= clickBurstPaletteTop() && contentY < stretchTop()) {
            val step = (card.width() - ink.dp(28f)) / 4f
            val index = ((x - card.left - ink.dp(14f)) / step.coerceAtLeast(1f)).toInt().coerceIn(0, 3)
            prefs.edit().putInt(KEY_CLICK_BURST_NOTE_PALETTE, index).apply()
            notifyChanged()
        } else if (contentY >= stretchTop() && contentY < neonTop()) {
            prefs.edit().putBoolean(KEY_STRETCH, !keyStretch).apply()
            notifyChanged()
        } else if (contentY >= neonTop() && contentY < simulatedFloatTop()) {
            prefs.edit().putBoolean(KEY_NEON, !neon).apply()
            notifyChanged()
        } else if (contentY >= simulatedFloatTop() && contentY < borderlessTop()) {
            prefs.edit().putBoolean(KEY_SIMULATED_FLOAT, !simulatedFloat).apply()
            notifyChanged()
        } else if (contentY >= borderlessTop() && contentY < pressGlowTop()) {
            prefs.edit().putBoolean(KEY_BORDERLESS, !borderless).apply()
            notifyChanged()
        } else if (contentY >= pressGlowTop() && contentY < backgroundHaloTop()) {
            prefs.edit().putBoolean(KEY_PRESS_GLOW, !pressGlow).apply()
            notifyChanged()
        } else if (contentY >= backgroundHaloTop() && contentY < pressGlowColorTop()) {
            prefs.edit().putBoolean(KEY_BACKGROUND_HALO, !backgroundHalo).apply()
            notifyChanged()
        } else if (contentY >= pressGlowColorTop() && contentY < borderTop()) {
            if (defaultColorBounds(pressGlowColorTop()).contains(x, contentY)) {
                prefs.edit().remove(KEY_PRESS_GLOW_COLOR).apply()
                notifyChanged()
            } else {
                selectColorAt(x, contentY, pressGlowColorTop(), KEY_PRESS_GLOW_COLOR, isBackground = false)
            }
        } else if (contentY >= borderTop() && contentY < backgroundTop()) {
            if (defaultColorBounds(borderTop()).contains(x, contentY)) {
                prefs.edit().remove(KEY_BORDER_COLOR).putInt(KEY_BORDER_INDEX, 0).apply()
                notifyChanged()
            } else {
                selectColorAt(x, contentY, borderTop(), KEY_BORDER_COLOR, isBackground = false)
            }
        } else if (contentY >= backgroundTop() && contentY < restoreTop()) {
            if (defaultColorBounds(backgroundTop()).contains(x, contentY)) {
                prefs.edit().remove(KEY_BACKGROUND_COLOR).putInt(KEY_BACKGROUND_INDEX, 0).apply()
                notifyChanged()
            } else {
                selectColorAt(x, contentY, backgroundTop(), KEY_BACKGROUND_COLOR, isBackground = true)
            }
        } else if (contentY >= restoreTop() && contentY < imageTop()) {
            restoreThemeColors()
        } else if (contentY >= imageTop() && contentY < contentBottom()) {
            if (prefs.getString(KEY_CUSTOM_IMAGE_URI, null).isNullOrBlank()) {
                context.startActivity(Intent(context, app.qingjian.inputmethod.background.KeyBackgroundImageActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                // 仅移除图片 URI；此前的按键背景颜色和其他效果保持不变。
                prefs.edit().remove(KEY_CUSTOM_IMAGE_URI).apply()
                notifyChanged()
            }
        }
    }

    /** 恢复边框与背景色的主题默认值；不改透明度、磨砂和其他按键效果。 */
    private fun restoreThemeColors() {
        prefs.edit()
            .remove(KEY_BORDER_COLOR)
            .remove(KEY_BACKGROUND_COLOR)
            .remove(KEY_PRESS_GLOW_COLOR)
            .putInt(KEY_BORDER_INDEX, 0)
            .putInt(KEY_BACKGROUND_INDEX, 0)
            .apply()
        notifyChanged()
    }

    /** 点击固定预设色，背景色保留半透明以透出主题/视频背景。 */
    private fun selectColorAt(x: Float, contentY: Float, rowTop: Float, key: String, isBackground: Boolean) {
        val swatchStep = minOf(ink.dp(24f), (card.width() - ink.dp(28f)) / PRESET_COLORS.size)
        val swatchWidth = minOf(ink.dp(19f), swatchStep - ink.dp(2f))
        val swatchHeight = ink.dp(12f)
        val startX = card.left + ink.dp(14f)
        val topY = rowTop + ink.dp(52f)
        val centerY = topY + swatchHeight / 2f
        if (kotlin.math.abs(contentY - centerY) > ink.dp(12f)) return
        val index = PRESET_COLORS.indices.minByOrNull { i ->
            kotlin.math.abs(x - (startX + i * swatchStep + swatchWidth / 2f))
        } ?: return
        val centerX = startX + index * swatchStep + swatchWidth / 2f
        if (kotlin.math.abs(x - centerX) > swatchWidth * 0.65f) return
        val color = PRESET_COLORS[index]
        val stored = if (isBackground) (color and 0x00FFFFFF) or 0x55000000 else color
        prefs.edit().putInt(key, stored)
            .putInt(if (isBackground) KEY_BACKGROUND_INDEX else KEY_BORDER_INDEX, 0)
            .apply()
        notifyChanged()
    }

    private fun hueOf(color: Int): Float {
        if (color == 0) return 210f
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color, hsv)
        return hsv[0]
    }

    private fun setColorHue(slider: Int, hue: Float) {
        val color = android.graphics.Color.HSVToColor(floatArrayOf(hue.coerceIn(0f, 360f), 0.86f, 1f))
        val key = if (slider == 1) KEY_BORDER_COLOR else KEY_BACKGROUND_COLOR
        val stored = if (slider == 2) (color and 0x00FFFFFF) or 0x55000000 else color
        prefs.edit().putInt(key, stored)
            .putInt(if (slider == 1) KEY_BORDER_INDEX else KEY_BACKGROUND_INDEX, 0)
            .apply()
        notifyChanged()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val contentY = event.y + scroll.offset
        if (event.actionMasked == MotionEvent.ACTION_DOWN && card.contains(event.x, event.y) && critterExpanded) {
            val stepperHit = critterStepperButtonAt(event.x, contentY)
            if (stepperHit != null) {
                activeStepperIndex = stepperHit.first
                activeStepperDelta = stepperHit.second
                consumingStepperGesture = true
                parent?.requestDisallowInterceptTouchEvent(true)
                adjustCritterControl(activeStepperIndex, activeStepperDelta)
                removeCallbacks(critterStepperRepeat)
                postDelayed(critterStepperRepeat, 420L)
                return true
            }
        }
        if (consumingStepperGesture) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val hit = if (card.contains(event.x, event.y)) critterStepperButtonAt(event.x, contentY) else null
                    if (hit == null || hit.first != activeStepperIndex || hit.second != activeStepperDelta) {
                        stopCritterStepper()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    stopCritterStepper()
                    consumingStepperGesture = false
                }
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && card.contains(event.x, event.y)) {
            activeSlider = when {
                kotlin.math.abs(contentY - alphaTrackY()) <= ink.dp(15f) -> 0
                kotlin.math.abs(contentY - borderTrackY()) <= ink.dp(12f) -> 1
                kotlin.math.abs(contentY - backgroundTrackY()) <= ink.dp(12f) -> 2
                else -> -1
            }
            if (activeSlider >= 0) {
                parent?.requestDisallowInterceptTouchEvent(true)
                updateSliderFromX(event.x, activeSlider)
                invalidate()
                return true
            }
        }
        if (activeSlider >= 0) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> { updateSliderFromX(event.x, activeSlider); invalidate() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    updateSliderFromX(event.x, activeSlider)
                    activeSlider = -1
                    parent?.requestDisallowInterceptTouchEvent(false)
                    notifyChanged()
                }
            }
            return true
        }
        return super.onTouchEvent(event)
    }

    private fun updateSliderFromX(x: Float, slider: Int) {
        val left = card.left + ink.dp(18f)
        val right = card.right - ink.dp(18f)
        val fraction = ((x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
        when (slider) {
            0 -> setAlphaFromX(x)
            1, 2 -> setColorHue(slider, fraction * 360f)
        }
    }

    private fun setAlphaFromX(x: Float) {
        val left = card.left + ink.dp(18f)
        val right = card.right - ink.dp(18f)
        val fraction = ((x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
        prefs.edit().putInt(KEY_ALPHA, (fraction * 100).toInt()).apply()
    }

    override fun onBack() = actions.openPanel(PanelKind.FUNCTIONS)
    private companion object {
        const val KEY_EFFECTS_MASTER = "keyboard_key_effects_master"
        const val KEY_ALPHA = "keyboard_key_alpha"
        const val KEY_VISUAL_STYLE = "keyboard_key_visual_style"
        const val KEY_STYLE_ONE_PRESET = "keyboard_key_style_one_preset"
        val KEY_STYLE_VALUES = intArrayOf(0, 2, 3, 4, 5, 6, 7)
        val KEY_STYLE_LABELS = arrayOf("原始", "五彩", "新拟态", "机械", "弹簧卡通", "果冻", "样式一")
        val STYLE_ONE_PRESET_LABELS = arrayOf("液态玻璃", "全息棱镜", "极光辉光", "悬浮 3D", "赛博霓虹")
        const val KEY_FROSTED = "keyboard_key_frosted"
        const val KEY_EDGE_GLOW = "keyboard_key_edge_glow"
        const val KEY_3D = "keyboard_key_3d"
        const val KEY_FLOATING_KEYS = "keyboard_key_floating"
        const val KEY_KEY_HIGHLIGHT = "keyboard_key_highlight"
        const val KEY_PHYSICAL_PRESS = "keyboard_key_physical_press"
        const val KEY_CLICK_WAVE = "keyboard_key_click_wave"
        const val KEY_GRAVITY_DROP = "keyboard_key_gravity_drop"
        const val KEY_WATER_RIPPLE = "keyboard_key_water_ripple"
        const val KEY_FIREFLY = "keyboard_key_firefly"
        const val KEY_FIREFLY_SKIN_MODE = "keyboard_key_firefly_skin_mode"
        const val KEY_FIREFLY_BUTTERFLY_COUNT = "keyboard_key_firefly_butterfly_count"
        const val KEY_FIREFLY_DANDELION = "keyboard_key_firefly_dandelion"
        const val KEY_FIREFLY_PETALS = "keyboard_key_firefly_petals"
        const val KEY_PLANTS = "keyboard_key_plants"
        const val KEY_CRITTERS = "keyboard_key_critters"
        const val KEY_CRITTER_EXPANDED = "keyboard_key_critter_expanded"
        const val KEY_CRITTER_PRESET = "keyboard_key_critter_preset"
        const val KEY_CRITTER_ANT_COUNT = "keyboard_key_critter_ant_count"
        const val KEY_CRITTER_CENTIPEDE_COUNT = "keyboard_key_critter_centipede_count"
        const val KEY_CRITTER_ANT_SIZE_DP = "keyboard_key_critter_ant_size_dp"
        const val KEY_CRITTER_CENTIPEDE_SIZE_DP = "keyboard_key_critter_centipede_size_dp"
        const val KEY_CRITTER_SPIDER_SIZE = "keyboard_key_critter_spider_size"
        const val KEY_CRITTER_SNAKE_SIZE_DP = "keyboard_key_critter_snake_size_dp"
        const val KEY_CRITTER_GECKO_SIZE_PERCENT = "keyboard_key_critter_gecko_size_percent"
        const val KEY_CRITTER_ANT_SIZE_PERCENT = "keyboard_key_critter_ant_size_percent"
        const val KEY_CRITTER_CENTIPEDE_SIZE_PERCENT = "keyboard_key_critter_centipede_size_percent"
        const val KEY_CRITTER_SNAKE_SIZE_PERCENT = "keyboard_key_critter_snake_size_percent"
        const val KEY_CLICK_BURST = "keyboard_key_click_burst"
        const val KEY_CLICK_BURST_SHAPE = "keyboard_key_click_burst_shape"
        const val KEY_CLICK_BURST_NOTE_PALETTE = "keyboard_key_click_burst_note_palette"
        val CLICK_BURST_GLYPHS = arrayOf("★", "♥", "❀", "❄", "♪")
        val CLICK_BURST_LABELS = arrayOf("星星", "爱心", "花瓣", "雪花", "音符")
        const val KEY_STRETCH = "keyboard_key_stretch"
        const val KEY_NEON = "keyboard_key_neon"
        const val KEY_SIMULATED_FLOAT = "keyboard_key_simulated_float"
        const val KEY_BORDERLESS = "keyboard_key_borderless"
        const val KEY_PRESS_GLOW = "keyboard_key_press_glow"
        const val KEY_BACKGROUND_HALO = "keyboard_key_background_halo"
        const val KEY_PRESS_GLOW_COLOR = "keyboard_key_press_glow_color"
        const val KEY_BORDER_INDEX = "keyboard_key_border_index"
        const val KEY_BACKGROUND_INDEX = "keyboard_key_background_index"
        const val KEY_BORDER_COLOR = "keyboard_key_border_color"
        const val KEY_BACKGROUND_COLOR = "keyboard_key_background_color"
        const val KEY_CUSTOM_IMAGE_URI = "keyboard_key_custom_image_uri"
        val PRESET_COLORS = intArrayOf(
            0xFFD4042D.toInt(), 0xFF9D1F2F.toInt(), 0xFFEB6127.toInt(),
            0xFFDB7A0E.toInt(), 0xFF5A92E5.toInt(), 0xFF5E8034.toInt(),
            0xFF6FBA2C.toInt(), 0xFF41B5C2.toInt(), 0xFFFACA2E.toInt(),
            0xFFEB6D98.toInt(), 0xFF722169.toInt(),
            0xFF000000.toInt(), 0xFFFFFFFF.toInt(),
        )
        val BORDER_COLORS = intArrayOf(0, 0xFF5B8CFF.toInt(), 0xFF28D7C5.toInt(), 0xFFFFB45B.toInt(), 0xFFFF6B9A.toInt())
        val BACKGROUND_COLORS = intArrayOf(0, 0x403B82F6, 0x4030CDB8, 0x40FFB45B, 0x40A78BFA)
    }
}