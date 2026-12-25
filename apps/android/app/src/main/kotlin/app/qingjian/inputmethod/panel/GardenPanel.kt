package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.RectF
import android.view.MotionEvent
import app.qingjian.inputmethod.background.DynamicBackgroundActivity
import app.qingjian.inputmethod.panel.base.PanelMetrics
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.PanelIcons.Icon

@SuppressLint("ViewConstructor")
class GardenPanel(
    context: Context,
    palette: app.qingjian.inputmethod.theme.Palette,
    actions: PanelActions,
    headerHeight: Float,
) : PanelView(context, palette, actions, headerHeight) {
    private val prefs = context.getSharedPreferences(DynamicBackgroundActivity.PREFS, Context.MODE_PRIVATE)
    private val card = RectF()
    private val scroll = scrollable(false) { x, y -> card.contains(x, y) && y > card.top + ink.dp(48f) }
    private var activeSlider = -1
    private var activeStepIndex = -1
    private var activeStepDelta = 0
    private var repeatingStep = false
    private val stepRepeat: Runnable = object : Runnable {
        override fun run() {
            if (repeatingStep && activeStepIndex >= 0) {
                adjustValue(activeStepIndex, activeStepDelta)
                postDelayed(this, 75L)
            }
        }
    }
    private var pendingTapIndex = -1
    private var downX = 0f
    private var downY = 0f
    private val masterBounds = RectF()

    private data class Row(
        val label: String,
        val key: String,
        val type: Int,
        val min: Int = 0,
        val max: Int = 100,
        val default: Int = 0,
        val suffix: String = "",
    )

    private val rows = listOf(
        Row("植物和花朵", "keyboard_key_plants", 0),
        Row("草丛数量", "keyboard_garden_plant_density", 1, 2, 40, 14, " 丛"),
        Row("风力强度", "keyboard_garden_plant_wind", 1, 0, 200, 100, "%"),
        Row("开花比例", "keyboard_garden_flower_share", 1, 0, 100, 45, "%"),
        Row("蚂蚁、蜈蚣与蜘蛛", "keyboard_key_critters", 0),
        Row("蜘蛛出现", "keyboard_garden_spider_enabled", 0),
        Row("动物行为预设", "keyboard_key_critter_preset", 2),
        Row("蚂蚁数量", "keyboard_key_critter_ant_count", 1, 1, 12, 5, " 只"),
        Row("蚂蚁大小", "keyboard_key_critter_ant_size_dp", 1, 6, 24, 14, " dp"),
        Row("蚂蚁食物数量", "keyboard_garden_max_crumbs", 1, 0, 5, 2, " 粒"),
        Row("按键背面钻出概率", "keyboard_garden_back_chance", 1, 0, 100, 50, "%"),
        Row("蜈蚣数量", "keyboard_key_critter_centipede_count", 1, 0, 3, 1, " 条"),
        Row("蜈蚣长度", "keyboard_key_critter_centipede_size_dp", 1, 40, 180, 74, " dp"),
        Row("蚂蚁恢复时间", "keyboard_garden_ant_recover", 1, 3, 90, 12, " 秒"),
        Row("蜈蚣恢复时间", "keyboard_garden_centipede_recover", 1, 3, 180, 26, " 秒"),
        Row("蜘蛛大小", "keyboard_key_critter_spider_size", 1, 50, 200, 100, "%"),
        Row("小蛇长度", "keyboard_key_critter_snake_size_dp", 1, 60, 280, 120, " dp"),
        Row("小蛇最短出现间隔", "keyboard_garden_snake_gap_min", 1, 5, 240, 30, " 秒"),
        Row("小蛇最长出现间隔", "keyboard_garden_snake_gap_max", 1, 10, 360, 80, " 秒"),
        Row("小蛇身粗细", "keyboard_garden_snake_thickness", 1, 1, 10, 3, " dp"),
        Row("蛇抓住蜈蚣概率", "keyboard_garden_catch_chance", 1, 0, 100, 75, "%"),
        Row("壁虎大小", "keyboard_key_critter_gecko_size_percent", 1, 50, 400, 100, "%"),
        Row("蜈蚣捕食概率", "keyboard_garden_eat_chance", 1, 0, 100, 35, "%"),
        Row("动物整体透明度", "keyboard_garden_alpha", 1, 0, 100, 100, "%"),
        Row("低功耗模式", "keyboard_garden_low_power", 0),
        Row("打字时动物淡化", "keyboard_garden_typing_dim", 1, 0, 100, 45, "%"),
        Row("蜘蛛最短出现间隔", "keyboard_garden_spider_gap_min", 1, 5, 300, 40, " 秒"),
        Row("蜘蛛最长出现间隔", "keyboard_garden_spider_gap_max", 1, 10, 600, 120, " 秒"),
        Row("战斗强弱差异", "keyboard_garden_combat_sharpness", 1, 50, 300, 160, "%"),
        Row("成长概率", "keyboard_garden_growth_chance", 1, 0, 100, 40, "%"),
        Row("战斗逃脱概率", "keyboard_garden_escape_chance", 1, 0, 90, 30, "%"),
        Row("最低胜率", "keyboard_garden_min_win", 1, 1, 20, 3, "%"),
        Row("最高胜率", "keyboard_garden_max_win", 1, 80, 99, 97, "%"),
        Row("攻击成长幅度下限", "keyboard_garden_gain_min", 1, 1, 20, 3, "%"),
        Row("攻击成长幅度上限", "keyboard_garden_gain_max", 1, 1, 30, 7, "%"),
        Row("饥饿周期", "keyboard_garden_hunger_sec", 1, 60, 1800, 600, " 秒"),
        Row("体型成长速度", "keyboard_garden_size_follow", 1, 1, 10, 2, "%"),
        Row("战败成长损失", "keyboard_garden_defeat_penalty", 1, 0, 100, 15, "%"),
        Row("小蛇出现", "keyboard_garden_snake_enabled", 0),
        Row("蜘蛛捕食蚂蚁", "keyboard_garden_spider_hunts", 0),
        Row("战斗血迹效果", "keyboard_garden_blood_enabled", 0),
    )
    /** type1 数值控件：每 2 个占一行；非队首高度为 0，避免空白把后面顶没。 */
    private val rowHeights: List<Float>
        get() {
            val heights = MutableList(rows.size) { 0f }
            var i = 0
            while (i < rows.size) {
                when (rows[i].type) {
                    1 -> {
                        val runEnd = (i until rows.size).firstOrNull { rows[it].type != 1 } ?: rows.size
                        var j = i
                        while (j < runEnd) {
                            heights[j] = ink.dp(78f)
                            j += 2
                        }
                        i = runEnd
                    }
                    2 -> {
                        heights[i] = ink.dp(64f)
                        i++
                    }
                    else -> {
                        heights[i] = ink.dp(50f)
                        i++
                    }
                }
            }
            return heights
        }

    private fun rowTop(index: Int): Float {
        var y = card.top + ink.dp(54f)
        for (i in 0 until index) y += rowHeights[i]
        return y
    }

    private fun presetName(): String = prefs.getString("keyboard_key_critter_preset", "NORMAL") ?: "NORMAL"
    private fun defaultValue(row: Row): Int {
        val preset = presetName()
        return when (row.key) {
            "keyboard_garden_eat_chance" -> if (preset == "GENTLE") 0 else if (preset == "WILD") 60 else 35
            "keyboard_garden_spider_gap_min" -> if (preset == "GENTLE") 90 else if (preset == "WILD") 20 else 40
            "keyboard_garden_spider_gap_max" -> if (preset == "GENTLE") 240 else if (preset == "WILD") 50 else 120
            "keyboard_garden_snake_gap_min" -> if (preset == "WILD") 15 else 30
            "keyboard_garden_snake_gap_max" -> if (preset == "WILD") 40 else 80
            "keyboard_garden_catch_chance" -> if (preset == "WILD") 90 else 75
            else -> row.default
        }
    }
    private fun value(row: Row): Int = prefs.getInt(row.key, defaultValue(row)).coerceIn(row.min, row.max)
    private fun enabled(row: Row): Boolean {
        val gentle = presetName() == "GENTLE"
        val default = when (row.key) {
            "keyboard_garden_blood_enabled", "keyboard_garden_snake_enabled", "keyboard_garden_spider_hunts" -> !gentle
            "keyboard_garden_spider_enabled" -> true
            else -> false
        }
        return prefs.getBoolean(row.key, default)
    }

    private fun notifyChanged() {
        context.sendBroadcast(Intent(DynamicBackgroundActivity.ACTION_SETTINGS_CHANGED).setPackage(context.packageName))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        drawHeader(canvas, null, Icon.SETTINGS)
        ink.text(canvas, "我的花园", 16f, palette.text, width * 0.5f, headerHeight * 0.5f)
        card.set(ink.dp(10f), headerHeight, width - ink.dp(10f), height - ink.dp(8f))
        ink.round(canvas, card, PanelMetrics.CARD_RADIUS_DP, palette.surface)

        val masterOn = prefs.getBoolean("keyboard_garden_enabled", false)
        masterBounds.set(card.left + ink.dp(12f), card.top + ink.dp(8f), card.right - ink.dp(12f), card.top + ink.dp(42f))
        ink.round(canvas, masterBounds, 10f, if (masterOn) palette.brand else palette.functionalKey)
        ink.textStart(canvas, if (masterOn) "我的花园 · 已开启" else "我的花园 · 已关闭",
            13f, if (masterOn) palette.onBrand else palette.text,
            masterBounds.left + ink.dp(12f), masterBounds.centerY() + ink.dp(4f), masterBounds.right - ink.dp(60f))
        val switch = RectF(masterBounds.right - ink.dp(48f), masterBounds.centerY() - ink.dp(11f),
            masterBounds.right - ink.dp(8f), masterBounds.centerY() + ink.dp(11f))
        ink.round(canvas, switch, 11f, if (masterOn) palette.onBrand else palette.gloss)
        ink.fill.color = if (masterOn) palette.brand else palette.surface
        canvas.drawCircle(if (masterOn) switch.right - ink.dp(11f) else switch.left + ink.dp(11f),
            switch.centerY(), ink.dp(8f), ink.fill)

        var contentHeight = 0f
        rowHeights.forEach { contentHeight += it }
        val viewport = card.bottom - ink.dp(8f) - (card.top + ink.dp(50f))
        scroll.max = (contentHeight - viewport).coerceAtLeast(0f)
        canvas.save()
        canvas.clipRect(card.left, card.top + ink.dp(50f), card.right, card.bottom - ink.dp(6f))
        canvas.translate(0f, -scroll.offset)
        rows.forEachIndexed { index, row ->
            val top = rowTop(index)
            val h = rowHeights[index]
            when (row.type) {
                0 -> {
                    ink.textStart(canvas, row.label, 12.5f, palette.text, card.left + ink.dp(14f),
                        top + h * 0.5f + ink.dp(4f), card.right - ink.dp(74f))
                    val on = enabled(row)
                    val sw = RectF(card.right - ink.dp(54f), top + h * 0.5f - ink.dp(10f),
                        card.right - ink.dp(14f), top + h * 0.5f + ink.dp(10f))
                    ink.round(canvas, sw, 10f, if (on) palette.brand else palette.functionalKey)
                    ink.fill.color = palette.surface
                    canvas.drawCircle(if (on) sw.right - ink.dp(10f) else sw.left + ink.dp(10f),
                        sw.centerY(), ink.dp(7f), ink.fill)
                }
                1 -> {
                    if (rowHeights[index] <= 0f) return@forEachIndexed
                    val cols = 2
                    val runEnd = (index until rows.size).firstOrNull { rows[it].type != 1 } ?: rows.size
                    val count = (runEnd - index).coerceAtMost(cols)
                    for (slot in 0 until count) {
                        val item = rows[index + slot]
                        val bounds = controlBounds(index + slot)
                        val v = value(item)
                        val labelMax = bounds.width() - ink.dp(8f)
                        ink.textStart(
                            canvas, item.label, 11f, palette.text,
                            bounds.left + ink.dp(4f), bounds.top + ink.dp(16f),
                            bounds.left + labelMax,
                        )
                        val bw = ink.dp(28f)
                        val by = bounds.top + ink.dp(36f)
                        val bh = ink.dp(28f)
                        val minus = RectF(bounds.left + ink.dp(4f), by, bounds.left + ink.dp(4f) + bw, by + bh)
                        val plus = RectF(bounds.right - ink.dp(4f) - bw, by, bounds.right - ink.dp(4f), by + bh)
                        ink.round(canvas, minus, 8f, palette.functionalKey)
                        ink.round(canvas, plus, 8f, palette.functionalKey)
                        ink.text(canvas, "−", 16f, palette.text, minus.centerX(), minus.centerY() + ink.dp(1f))
                        ink.text(canvas, "+", 16f, palette.text, plus.centerX(), plus.centerY() + ink.dp(1f))
                        ink.text(canvas, "${v}${item.suffix}", 12f, palette.text, bounds.centerX(), by + bh / 2f + ink.dp(1f))
                    }
                }
                else -> {
                    ink.textStart(canvas, row.label, 12f, palette.text, card.left + ink.dp(14f),
                        top + ink.dp(17f), card.right - ink.dp(10f))
                    val labels = listOf("温和", "普通", "狂野")
                    val values = listOf("GENTLE", "NORMAL", "WILD")
                    val current = prefs.getString(row.key, "NORMAL") ?: "NORMAL"
                    val gap = ink.dp(4f)
                    val chipW = (card.width() - ink.dp(28f) - gap * 2f) / 3f
                    labels.forEachIndexed { i, label ->
                        val r = RectF(card.left + ink.dp(14f) + i * (chipW + gap), top + ink.dp(30f),
                            card.left + ink.dp(14f) + i * (chipW + gap) + chipW, top + ink.dp(56f))
                        ink.round(canvas, r, 7f, if (current == values[i]) palette.brand else palette.functionalKey)
                        ink.text(canvas, label, 10f, if (current == values[i]) palette.onBrand else palette.text,
                            r.centerX(), r.centerY() + ink.dp(3f))
                    }
                }
            }
        }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN && masterBounds.contains(event.x, event.y)) {
            val enabled = prefs.getBoolean("keyboard_garden_enabled", false)
            prefs.edit().putBoolean("keyboard_garden_enabled", !enabled).apply(); notifyChanged(); return true
        }
        if (repeatingStep) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> { val hit = if (card.contains(event.x, event.y)) stepButtonAt(event.x, event.y + scroll.offset) else null; if (hit == null || hit.first != activeStepIndex || hit.second != activeStepDelta) stopStepRepeat() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stopStepRepeat()
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && card.contains(event.x, event.y)) {
            val hit = stepButtonAt(event.x, event.y + scroll.offset)
            if (hit != null) {
                activeStepIndex = hit.first; activeStepDelta = hit.second; repeatingStep = true
                parent?.requestDisallowInterceptTouchEvent(true); adjustValue(activeStepIndex, activeStepDelta)
                removeCallbacks(stepRepeat); postDelayed(stepRepeat, 420L); return true
            }
            val contentY = event.y + scroll.offset; var index = -1
            rows.forEachIndexed { i, _ -> val top = rowTop(i); if (rowHeights[i] > 0f && contentY >= top && contentY <= top + rowHeights[i]) index = i }
            pendingTapIndex = index; downX = event.x; downY = event.y; return super.onTouchEvent(event)
        }
        if (event.actionMasked == MotionEvent.ACTION_MOVE && pendingTapIndex >= 0) {
            if (kotlin.math.hypot(event.x - downX, event.y - downY) > ink.dp(9f)) pendingTapIndex = -1
            return super.onTouchEvent(event)
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val pending = pendingTapIndex; val tap = pending >= 0 && kotlin.math.hypot(event.x - downX, event.y - downY) <= ink.dp(12f)
            pendingTapIndex = -1; val handled = super.onTouchEvent(event)
            if (tap) {
                val row = rows[pending]
                when (row.type) {
                    0 -> prefs.edit().putBoolean(row.key, !enabled(row)).apply()
                    2 -> { val gap = ink.dp(4f); val chipW = (card.width() - ink.dp(28f) - gap * 2f) / 3f; val chip = ((event.x - card.left - ink.dp(14f)) / (chipW + gap)).toInt().coerceIn(0, 2); prefs.edit().putString(row.key, listOf("GENTLE", "NORMAL", "WILD")[chip]).apply() }
                }
                notifyChanged(); return true
            }
            return handled
        }
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) pendingTapIndex = -1
        return super.onTouchEvent(event)
    }

    private fun controlBounds(index: Int): RectF {
        val cols = 2
        val runStart = (0..index).lastOrNull { rows[it].type != 1 }?.plus(1) ?: 0
        val offsetInRun = (index - runStart).coerceAtLeast(0)
        val groupStart = runStart + (offsetInRun / cols) * cols
        val slot = index - groupStart
        val gap = ink.dp(8f)
        val inner = card.width() - ink.dp(28f)
        val itemWidth = (inner - gap * (cols - 1)) / cols
        val left = card.left + ink.dp(14f) + slot * (itemWidth + gap)
        return RectF(left, rowTop(groupStart), left + itemWidth, rowTop(groupStart) + ink.dp(78f))
    }

    private fun stepButtonAt(x: Float, y: Float): Pair<Int, Int>? {
        rows.indices.filter { rows[it].type == 1 }.forEach { index ->
            val b = controlBounds(index)
            val bw = ink.dp(28f)
            val by = b.top + ink.dp(36f)
            val bh = ink.dp(28f)
            val minus = RectF(b.left + ink.dp(4f), by, b.left + ink.dp(4f) + bw, by + bh)
            val plus = RectF(b.right - ink.dp(4f) - bw, by, b.right - ink.dp(4f), by + bh)
            if (minus.contains(x, y)) return index to -1
            if (plus.contains(x, y)) return index to 1
        }
        return null
    }

    private fun adjustValue(index: Int, delta: Int) {
        val row = rows.getOrNull(index) ?: return
        if (row.type != 1) return
        prefs.edit().putInt(row.key, (value(row) + delta).coerceIn(row.min, row.max)).apply()
        notifyChanged()
    }

    private fun stopStepRepeat() {
        repeatingStep = false; activeStepIndex = -1; activeStepDelta = 0; removeCallbacks(stepRepeat)
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    override fun onTap(x: Float, y: Float) = Unit

    override fun onBack() = actions.openPanel(PanelKind.FUNCTIONS)
}
