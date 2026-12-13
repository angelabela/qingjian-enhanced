package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import app.qingjian.inputmethod.background.DynamicBackgroundActivity
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.PanelMetrics

/** 独立的按键外观页：按键透明度、磨砂与 26 字母跑马灯集中管理。 */
@SuppressLint("ViewConstructor")
class KeyEffectsPanel(context: Context, palette: app.qingjian.inputmethod.theme.Palette, actions: PanelActions, headerHeight: Float)
    : PanelView(context, palette, actions, headerHeight) {
    private val prefs = context.getSharedPreferences(DynamicBackgroundActivity.PREFS, Context.MODE_PRIVATE)
    private val card = RectF()
    private val cartoonPreviewPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val cartoonThemeBitmaps: List<Bitmap?> by lazy {
        CARTOON_THEME_FILES.map { file -> runCatching {
            context.assets.open("key_cartoon/$file.png").use { input ->
                BitmapFactory.decodeStream(input, null, BitmapFactory.Options().apply { inSampleSize = 4 })
            }
        }.getOrNull() }
    }
    private val scroll = scrollable(false) { x, y -> card.contains(x, y) }
    private var activeSlider = -1
    private val alpha get() = prefs.getInt(KEY_ALPHA, 100).coerceIn(0, 100)
    private val keyVisualStyle get() = prefs.getInt(KEY_VISUAL_STYLE, 0).coerceIn(0, 6)
    private val cartoonTheme get() = prefs.getInt(KEY_CARTOON_THEME, 0).coerceIn(0, 9)
    private val frosted get() = prefs.getBoolean(KEY_FROSTED, false)
    private val floatingKeys get() = prefs.getBoolean(KEY_FLOATING_KEYS, false)
    private val keyHighlight get() = prefs.getBoolean(KEY_KEY_HIGHLIGHT, false)
    private val physicalPress get() = prefs.getBoolean(KEY_PHYSICAL_PRESS, false)
    private val clickWave get() = prefs.getBoolean(KEY_CLICK_WAVE, false)
    private val waterRipple get() = prefs.getBoolean(KEY_WATER_RIPPLE, false)
    private val firefly get() = prefs.getBoolean(KEY_FIREFLY, false)
    private val dandelion get() = prefs.getBoolean(KEY_FIREFLY_DANDELION, false)
    private val fallingPetals get() = prefs.getBoolean(KEY_FIREFLY_PETALS, false)
    private val critters get() = prefs.getBoolean(KEY_CRITTERS, false)
    private val critterPreset get() = prefs.getString(KEY_CRITTER_PRESET, "NORMAL") ?: "NORMAL"
    private val critterExpanded get() = prefs.getBoolean(KEY_CRITTER_EXPANDED, false)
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
    private val pressGlowColor get() = prefs.getInt(KEY_PRESS_GLOW_COLOR, 0).takeIf { it != 0 } ?: palette.brand
    private val borderColor get() = prefs.getInt(KEY_BORDER_COLOR, 0).takeIf { it != 0 }
        ?: BORDER_COLORS[prefs.getInt(KEY_BORDER_INDEX, 0).coerceIn(0, BORDER_COLORS.lastIndex)]
    private val backgroundColor get() = prefs.getInt(KEY_BACKGROUND_COLOR, 0).takeIf { it != 0 }
        ?: BACKGROUND_COLORS[prefs.getInt(KEY_BACKGROUND_INDEX, 0).coerceIn(0, BACKGROUND_COLORS.lastIndex)]
    private fun top() = card.top + ink.dp(12f)
    private fun alphaTop() = top() + ink.dp(4f)
    private fun alphaTrackY() = alphaTop() + ink.dp(40f)
    private fun keyStyleTop() = alphaTop() + ink.dp(60f)
    private fun cartoonThemeTop() = keyStyleTop() + ink.dp(112f)
    private fun frostedTop() = cartoonThemeTop() + ink.dp(110f)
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
    private fun crittersTop() = fallingPetalsTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun critterPresetTop() = crittersTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun critterPresetChipWidth(): Float = ((card.width() - ink.dp(142f)) / 3f).coerceAtLeast(ink.dp(42f))
    private fun critterPresetStartX(): Float = card.right - ink.dp(12f) - critterPresetChipWidth() * 3f - ink.dp(8f)
    private fun critterAntCountTop() = critterPresetTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun critterAntSizeTop() = critterAntCountTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun critterCentipedeCountTop() = critterAntSizeTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun critterCentipedeSizeTop() = critterCentipedeCountTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun critterSpiderSizeTop() = critterCentipedeSizeTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun critterSnakeSizeTop() = critterSpiderSizeTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private val critterAntCount get() = prefs.getInt(KEY_CRITTER_ANT_COUNT, 5).coerceIn(1, 12)
    private val critterCentipedeCount get() = prefs.getInt(KEY_CRITTER_CENTIPEDE_COUNT, 1).coerceIn(0, 3)
    private fun stretchTop() = if (critterExpanded) critterSnakeSizeTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
        else crittersTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun neonTop() = stretchTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun simulatedFloatTop() = neonTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun borderlessTop() = simulatedFloatTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun pressGlowTop() = borderlessTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun pressGlowColorTop() = pressGlowTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun borderTop() = pressGlowColorTop() + ink.dp(82f)
    private fun borderTrackY() = borderTop() + ink.dp(36f)
    private fun backgroundTop() = borderTop() + ink.dp(82f)
    private fun backgroundTrackY() = backgroundTop() + ink.dp(36f)
    private fun restoreTop() = backgroundTop() + ink.dp(82f)
    private fun imageTop() = restoreTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)
    private fun contentBottom() = imageTop() + ink.dp(PanelMetrics.CONTROL_ROW_DP)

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
                "按键风格 " + label + (if (index == keyVisualStyle) "，已选中" else ""),
                RectF(x, topY, x + styleStep - ink.dp(3f), topY + ink.dp(32f)),
                selected = index == keyVisualStyle,
            )
        }
        val themeStep = (card.width() - ink.dp(28f)) / 5f
        CARTOON_THEME_LABELS.forEachIndexed { index, label ->
            val row = index / 5
            val col = index % 5
            val leftX = card.left + ink.dp(14f) + col * themeStep
            val topY = cartoonThemeTop() - offset + ink.dp(25f + row * 34f)
            elements += AccessibilityElement(
                "卡通角色 " + label + if (index == cartoonTheme) "，已选中" else "",
                RectF(leftX, topY, leftX + themeStep - ink.dp(3f), topY + ink.dp(30f)),
                selected = index == cartoonTheme,
            )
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
            Triple(dandelionTop(), "蒲公英种子", dandelion),
            Triple(fallingPetalsTop(), "飘落花瓣", fallingPetals),
            Triple(crittersTop(), "蚂蚁与蜈蚣", critters),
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
            fun addCritterSlider(rowTop: Float, label: String, value: Int, minValue: Int, maxValue: Int, key: String, unit: String) {
                val cy = rowTop - offset + ink.dp(35f)
                elements += AccessibilityElement(
                    "$label，$value$unit",
                    RectF(trackLeft, cy - ink.dp(14f), trackRight, cy + ink.dp(14f)),
                    rangeMin = minValue.toFloat(), rangeMax = maxValue.toFloat(),
                    rangeCurrent = value.toFloat(),
                    onSetProgress = { progress ->
                        prefs.edit().putInt(key, progress.toInt().coerceIn(minValue, maxValue)).apply()
                        notifyChanged()
                    },
                )
            }
            addCritterSlider(critterAntCountTop(), "蚂蚁数量", critterAntCount, 1, 12, KEY_CRITTER_ANT_COUNT, "只")
            addCritterSlider(critterAntSizeTop(), "蚂蚁大小", critterAntSize, 6, 24, KEY_CRITTER_ANT_SIZE_DP, "dp")
            addCritterSlider(critterCentipedeCountTop(), "蜈蚣数量", critterCentipedeCount, 0, 3, KEY_CRITTER_CENTIPEDE_COUNT, "条")
            addCritterSlider(critterCentipedeSizeTop(), "蜈蚣长度", critterCentipedeSize, 40, 180, KEY_CRITTER_CENTIPEDE_SIZE_DP, "dp")
            addCritterSlider(critterSpiderSizeTop(), "蜘蛛大小", critterSpiderSize, 50, 200, KEY_CRITTER_SPIDER_SIZE, "%")
            addCritterSlider(critterSnakeSizeTop(), "蛇长度", critterSnakeSize, 60, 280, KEY_CRITTER_SNAKE_SIZE_DP, "dp")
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
        ink.round(canvas, card, PanelMetrics.CARD_RADIUS_DP, palette.surface)
        val viewportBottom = card.bottom - ink.dp(6f)
        scroll.max = (contentBottom() - viewportBottom).coerceAtLeast(0f)
        canvas.save()
        canvas.clipRect(card.left, card.top + ink.dp(6f), card.right, viewportBottom)
        canvas.translate(0f, -scroll.offset)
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
        drawCartoonThemeChoice(canvas, cartoonThemeTop())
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
        drawToggle(canvas, crittersTop(), "蚂蚁与蜈蚣", critters, "蚂蚁、蜈蚣和蜘蛛在整个面板活动；可切换温和、普通、狂野预设")
        val expandBounds = RectF(card.right - ink.dp(96f), crittersTop() + ink.dp(6f), card.right - ink.dp(60f), crittersTop() + ink.dp(40f))
        ink.text(canvas, if (critterExpanded) "⌃" else "⌄", 17f, palette.brand, expandBounds.centerX(), expandBounds.centerY() + ink.dp(5f))
        if (critterExpanded) {
            drawCritterPreset(canvas, critterPresetTop())
            drawCritterSlider(canvas, critterAntCountTop(), "蚂蚁数量", critterAntCount, 1, 12, "只")
            drawCritterSlider(canvas, critterAntSizeTop(), "蚂蚁大小", critterAntSize, 6, 24, "dp")
            drawCritterSlider(canvas, critterCentipedeCountTop(), "蜈蚣数量", critterCentipedeCount, 0, 3, "条")
            drawCritterSlider(canvas, critterCentipedeSizeTop(), "蜈蚣长度", critterCentipedeSize, 40, 180, "dp")
            drawCritterSlider(canvas, critterSpiderSizeTop(), "蜘蛛大小", critterSpiderSize, 50, 200, "%")
            drawCritterSlider(canvas, critterSnakeSizeTop(), "蛇长度", critterSnakeSize, 60, 280, "dp")
        }
        drawToggle(canvas, stretchTop(), "滑动拉伸键", keyStretch, "手指滑动时沿方向拉长、另一方向按面积补偿收缩，松手后弹簧回弹")
        drawToggle(canvas, neonTop(), "霓虹发光键（连击变色）", neon, "预渲染彩色光晕；连续输入升温变色，连击时迸发火花")
        drawToggle(canvas, simulatedFloatTop(), "模拟真实浮动效果", simulatedFloat, "按下键帽放大，周围按键向外挤压，松手后弹簧回位")
        drawToggle(canvas, borderlessTop(), "去掉按键边框", borderless, "隐藏键帽描边，保留背景、发光、按压和形变效果")
        drawToggle(canvas, pressGlowTop(), "按下发光效果", pressGlow, "按住按键发光，松手后渐淡；关闭不影响按键触摸")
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
            val selected = index == keyVisualStyle
            ink.round(canvas, bounds, 8f, if (selected) palette.brand else palette.functionalKey)
            ink.text(canvas, label, 9.5f, if (selected) palette.onBrand else palette.text,
                bounds.centerX(), bounds.centerY())
        }
    }

    private fun drawCartoonThemeChoice(canvas: Canvas, rowTop: Float) {
        ink.textStart(canvas, "卡通角色（10选1）", 12f, palette.text,
            card.left + ink.dp(14f), rowTop + ink.dp(15f), card.right - ink.dp(12f))
        val step = (card.width() - ink.dp(28f)) / 5f
        CARTOON_THEME_LABELS.forEachIndexed { index, label ->
            val row = index / 5
            val col = index % 5
            val left = card.left + ink.dp(14f) + col * step
            val top = rowTop + ink.dp(25f + row * 34f)
            val bounds = RectF(left, top, left + step - ink.dp(3f), top + ink.dp(30f))
            val selected = index == cartoonTheme
            ink.round(canvas, bounds, 7f, if (selected) palette.brand else palette.functionalKey)
            cartoonThemeBitmaps.getOrNull(index)?.let { bitmap ->
                val iconSize = ink.dp(18f)
                val iconBounds = RectF(bounds.centerX() - iconSize * 0.5f, bounds.top + ink.dp(1f),
                    bounds.centerX() + iconSize * 0.5f, bounds.top + ink.dp(19f))
                canvas.drawBitmap(bitmap, null, iconBounds, cartoonPreviewPaint)
            }
            ink.text(canvas, label, 8.5f, if (selected) palette.onBrand else palette.text,
                bounds.centerX(), bounds.bottom - ink.dp(4f))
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

    private fun drawCritterSlider(canvas: Canvas, rowTop: Float, label: String, value: Int, minValue: Int, maxValue: Int, unit: String) {
        val labelY = rowTop + ink.dp(14f)
        ink.textStart(canvas, label, 10.5f, palette.text, card.left + ink.dp(14f), labelY, card.right - ink.dp(72f))
        ink.text(canvas, "$value$unit", 10.5f, palette.brand, card.right - ink.dp(28f), labelY)
        val left = card.left + ink.dp(18f)
        val right = card.right - ink.dp(18f)
        val trackY = rowTop + ink.dp(35f)
        val fraction = ((value - minValue).toFloat() / (maxValue - minValue).coerceAtLeast(1)).coerceIn(0f, 1f)
        ink.fill.color = palette.functionalKey
        ink.fill.strokeWidth = ink.dp(3f)
        ink.fill.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(left, trackY, right, trackY, ink.fill)
        ink.fill.color = palette.brand
        val x = left + (right - left) * fraction
        canvas.drawLine(left, trackY, x, trackY, ink.fill)
        canvas.drawCircle(x, trackY, ink.dp(5f), ink.fill)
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

    private fun adjustCritterCount(x: Float, key: String, current: Int, min: Int, max: Int) {
        val next = when {
            x in (card.right - ink.dp(132f))..(card.right - ink.dp(98f)) -> (current - 1).coerceAtLeast(min)
            x in (card.right - ink.dp(44f))..(card.right - ink.dp(10f)) -> (current + 1).coerceAtMost(max)
            else -> current
        }
        if (next != current) {
            prefs.edit().putInt(key, next).apply()
            notifyChanged()
        }
    }

    override fun onTap(x: Float, y: Float) {
        if (isRightIcon(x, y)) { actions.openSettings(); return }
        if (!card.contains(x, y)) return
        val contentY = y + scroll.offset
        if (contentY >= keyStyleTop() && contentY < cartoonThemeTop()) {
            val step = (card.width() - ink.dp(28f)) / 4f
            val col = ((x - card.left - ink.dp(14f)) / step.coerceAtLeast(1f)).toInt().coerceIn(0, 3)
            val row = ((contentY - keyStyleTop() - ink.dp(25f)) / ink.dp(36f)).toInt().coerceIn(0, 1)
            val index = (row * 4 + col).coerceIn(0, KEY_STYLE_LABELS.lastIndex)
            prefs.edit().putInt(KEY_VISUAL_STYLE, index).apply()
            notifyChanged()
        } else if (contentY >= cartoonThemeTop() && contentY < frostedTop()) {
            val step = (card.width() - ink.dp(28f)) / 5f
            val col = ((x - card.left - ink.dp(14f)) / step.coerceAtLeast(1f)).toInt().coerceIn(0, 4)
            val row = ((contentY - cartoonThemeTop() - ink.dp(25f)) / ink.dp(34f)).toInt().coerceIn(0, 1)
            prefs.edit().putInt(KEY_CARTOON_THEME, row * 5 + col).apply()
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
        } else if (contentY >= fallingPetalsTop() && contentY < crittersTop()) {
            prefs.edit().putBoolean(KEY_FIREFLY_PETALS, !fallingPetals).apply()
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
        } else if (critterExpanded && contentY >= critterAntCountTop() && contentY < critterCentipedeCountTop()) {
            adjustCritterCount(x, KEY_CRITTER_ANT_COUNT, critterAntCount, 1, 12)
        } else if (critterExpanded && contentY >= critterCentipedeCountTop() && contentY < stretchTop()) {
            adjustCritterCount(x, KEY_CRITTER_CENTIPEDE_COUNT, critterCentipedeCount, 0, 3)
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
        } else if (contentY >= pressGlowTop() && contentY < pressGlowColorTop()) {
            prefs.edit().putBoolean(KEY_PRESS_GLOW, !pressGlow).apply()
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
        if (event.actionMasked == MotionEvent.ACTION_DOWN && card.contains(event.x, event.y)) {
            activeSlider = when {
                kotlin.math.abs(contentY - alphaTrackY()) <= ink.dp(15f) -> 0
                kotlin.math.abs(contentY - borderTrackY()) <= ink.dp(12f) -> 1
                kotlin.math.abs(contentY - backgroundTrackY()) <= ink.dp(12f) -> 2
                critterExpanded && kotlin.math.abs(contentY - (critterAntCountTop() + ink.dp(35f))) <= ink.dp(14f) -> 3
                critterExpanded && kotlin.math.abs(contentY - (critterAntSizeTop() + ink.dp(35f))) <= ink.dp(14f) -> 4
                critterExpanded && kotlin.math.abs(contentY - (critterCentipedeCountTop() + ink.dp(35f))) <= ink.dp(14f) -> 5
                critterExpanded && kotlin.math.abs(contentY - (critterCentipedeSizeTop() + ink.dp(35f))) <= ink.dp(14f) -> 6
                critterExpanded && kotlin.math.abs(contentY - (critterSpiderSizeTop() + ink.dp(35f))) <= ink.dp(14f) -> 7
                critterExpanded && kotlin.math.abs(contentY - (critterSnakeSizeTop() + ink.dp(35f))) <= ink.dp(14f) -> 8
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
            3 -> prefs.edit().putInt(KEY_CRITTER_ANT_COUNT, (1 + fraction * 11f).toInt().coerceIn(1, 12)).apply()
            4 -> prefs.edit().putInt(KEY_CRITTER_ANT_SIZE_DP, (6 + fraction * 18f).toInt().coerceIn(6, 24)).apply()
            5 -> prefs.edit().putInt(KEY_CRITTER_CENTIPEDE_COUNT, (fraction * 3f).toInt().coerceIn(0, 3)).apply()
            6 -> prefs.edit().putInt(KEY_CRITTER_CENTIPEDE_SIZE_DP, (40 + fraction * 140f).toInt().coerceIn(40, 180)).apply()
            7 -> prefs.edit().putInt(KEY_CRITTER_SPIDER_SIZE, (50 + fraction * 150f).toInt().coerceIn(50, 200)).apply()
            8 -> prefs.edit().putInt(KEY_CRITTER_SNAKE_SIZE_DP, (60 + fraction * 220f).toInt().coerceIn(60, 280)).apply()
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
        const val KEY_ALPHA = "keyboard_key_alpha"
        const val KEY_VISUAL_STYLE = "keyboard_key_visual_style"
        const val KEY_CARTOON_THEME = "keyboard_key_cartoon_theme"
        val KEY_STYLE_LABELS = arrayOf("原始", "卡通按键", "五彩按键", "新拟态按键", "机械按键", "弹簧卡通", "果冻呼吸")
        val CARTOON_THEME_LABELS = arrayOf("猫咪", "小狗", "小熊", "熊猫", "企鹅", "兔子", "机器人", "狐狸", "猫头鹰", "小龙")
        val CARTOON_THEME_FILES = arrayOf("cat", "dog", "bear", "panda", "penguin", "rabbit", "robot", "fox", "owl", "dragon")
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
        const val KEY_CRITTERS = "keyboard_key_critters"
        const val KEY_CRITTER_EXPANDED = "keyboard_key_critter_expanded"
        const val KEY_CRITTER_PRESET = "keyboard_key_critter_preset"
        const val KEY_CRITTER_ANT_COUNT = "keyboard_key_critter_ant_count"
        const val KEY_CRITTER_CENTIPEDE_COUNT = "keyboard_key_critter_centipede_count"
        const val KEY_CRITTER_ANT_SIZE_DP = "keyboard_key_critter_ant_size_dp"
        const val KEY_CRITTER_CENTIPEDE_SIZE_DP = "keyboard_key_critter_centipede_size_dp"
        const val KEY_CRITTER_SPIDER_SIZE = "keyboard_key_critter_spider_size"
        const val KEY_CRITTER_SNAKE_SIZE_DP = "keyboard_key_critter_snake_size_dp"
        const val KEY_STRETCH = "keyboard_key_stretch"
        const val KEY_NEON = "keyboard_key_neon"
        const val KEY_SIMULATED_FLOAT = "keyboard_key_simulated_float"
        const val KEY_BORDERLESS = "keyboard_key_borderless"
        const val KEY_PRESS_GLOW = "keyboard_key_press_glow"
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