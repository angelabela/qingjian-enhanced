package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import app.qingjian.inputmethod.mascot.FloatingMascotService
import app.qingjian.inputmethod.mascot.MascotPermissionActivity
import app.qingjian.inputmethod.candidates.CloudSuggestionsView
import app.qingjian.inputmethod.background.DynamicBackgroundActivity
import app.qingjian.inputmethod.scan.BarcodeScannerActivity
import app.qingjian.inputmethod.sms.SmsCodeSettingsActivity
import app.qingjian.inputmethod.sms.SmsCodeReceiver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.graphics.RectF
import android.view.MotionEvent
import kotlin.math.roundToInt
import kotlin.math.sin
import app.qingjian.inputmethod.panel.base.PanelIcons.Icon
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.PanelMetrics
import app.qingjian.inputmethod.panel.base.Tabs
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.settings.page.AppearanceActivity
import app.qingjian.inputmethod.theme.Palette

/**
 * 点工具栏 logo 进的功能面板：「常用功能」是图标宫格，「键盘设置」是就地改的开关；
 * 右上角进完整设置页。整块圆角卡片垫在键盘底色上。
 */
@SuppressLint("ViewConstructor")
class FunctionPanel(
    context: Context,
    palette: Palette,
    actions: PanelActions,
    headerHeight: Float,
    private val settings: Settings,
) : PanelView(context, palette, actions, headerHeight) {
    // 动效子页自己处理返回热区，避免通用表头手势误吞设置区触摸。
    override val hasHeader: Boolean
        get() = !(voiceEffectPage || textEffectPage || aiLoadingEffectPage || toolbarIconEffectsPage)

    /** 一格功能；[on] 是开关类功能开着（品牌色加对勾，同键盘选择）。 */
    private class Feature(
        val icon: Icon,
        val label: String,
        val on: Boolean = false,
        /** Non-null only when this grid item directly toggles a persistent boolean setting. */
        val checked: Boolean? = null,
        val run: PanelActions.() -> Unit,
    )

    private class Toggle(val key: String, val label: String, val note: String, val on: Boolean)

    private var voiceEffectPage = false
    // 消费一次性恢复标记；刷新时旧面板可能收到 onBack，新面板仍需继承该子页。
    private var textEffectPage = restoreTextEffectPage.also { restoreTextEffectPage = false }
    private var aiLoadingEffectPage = false
    private var toolbarIconEffectsPage = false
    private var adjustingToolbarIconSlider = -1
    private var selectedAiLoadingStyle = Settings.preferences(context).getInt(Settings.KEY_AI_LOADING_EFFECT, 0).coerceIn(0, 3)
    /** 0 候选区，1 键盘区；两个范围分别保存预设。 */
    private var selectedTextTarget = 0
    private var selectedTextPreset = Settings.TextEffectPreset.of(
        Settings.preferences(context).getString(Settings.KEY_CANDIDATE_TEXT_PRESET, null).let { it }
    )
    private var selectedCandidateFontSize = Settings.preferences(context)
        .getInt(Settings.KEY_CANDIDATE_FONT_SIZE, 20).coerceIn(1, 50)
    private var selectedCandidateSelectionEffect = Settings.preferences(context)
        .getInt(Settings.KEY_CANDIDATE_SELECTION_STYLE, 0).coerceIn(0, 6)
    private var selectedFontWeight = Settings.FontWeight.of(
        Settings.preferences(context).getString(Settings.KEY_FONT_WEIGHT, null))
    private var adjustingCandidateFontSize = false
    private var adjustingTextSlider = -1
    private var textEffectsExpanded = false
    private var selectedVoiceStyle = context.getSharedPreferences("voice", Context.MODE_PRIVATE).getInt(VoicePanel.PREF_STYLE, VoicePanel.ANIMATION_DISABLED)
    private var compactVoiceMode = context.getSharedPreferences("voice", Context.MODE_PRIVATE).getBoolean(VoicePanel.PREF_CANDIDATE_MODE, false)
    private var voiceGlassStrength = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
        .getInt(VoicePanel.PREF_GLASS_STRENGTH, VoicePanel.DEFAULT_GLASS_STRENGTH).coerceIn(1, 50)
    private var selectedVoiceSpectrumGradient = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
        .getInt(VoicePanel.PREF_SPECTRUM_GRADIENT, 0).coerceIn(0, 11)
    private var adjustingVoiceGlass = false

    private fun textEffectsActive(): Boolean {
        val prefs = Settings.preferences(context)
        return Settings.TextEffectPreset.of(prefs.getString(Settings.KEY_CANDIDATE_TEXT_PRESET, null)) != Settings.TextEffectPreset.STANDARD ||
            Settings.TextEffectPreset.of(prefs.getString(Settings.KEY_KEYBOARD_TEXT_PRESET, null)) != Settings.TextEffectPreset.STANDARD ||
            prefs.getInt(Settings.KEY_CANDIDATE_FONT_SIZE, 20) != 20 ||
            prefs.getInt(Settings.KEY_KEY_FONT_SIZE, 20) != 20 ||
            prefs.getInt(Settings.KEY_CANDIDATE_TEXT_COLOR, 0) != 0 ||
            prefs.getInt(Settings.KEY_KEYBOARD_TEXT_COLOR, 0) != 0 ||
            prefs.getInt(Settings.KEY_CANDIDATE_SELECTION_STYLE, 0) != 0 ||
            prefs.getInt(Settings.KEY_CANDIDATE_SELECTION_COLOR, 0) != 0 ||
            Settings.FontWeight.of(prefs.getString(Settings.KEY_CANDIDATE_FONT_WEIGHT, prefs.getString(Settings.KEY_FONT_WEIGHT, null))) != Settings.FontWeight.NORMAL ||
            Settings.FontWeight.of(prefs.getString(Settings.KEY_KEYBOARD_FONT_WEIGHT, prefs.getString(Settings.KEY_FONT_WEIGHT, null))) != Settings.FontWeight.NORMAL
    }

    private fun keyEffectsActive(): Boolean {
        val prefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
        return prefs.getInt("keyboard_key_alpha", 100) < 100 ||
            prefs.getBoolean("keyboard_key_frosted", false) ||
            prefs.getBoolean("keyboard_key_marquee", false) ||
            prefs.getBoolean("keyboard_key_edge_glow", false) ||
            prefs.getBoolean("keyboard_key_3d", false) ||
            prefs.getBoolean("keyboard_key_press_glow", false) ||
            prefs.getInt("keyboard_key_border_index", 0) != 0 ||
            prefs.getInt("keyboard_key_background_index", 0) != 0 ||
            prefs.getInt("keyboard_key_border_color", 0) != 0 ||
            prefs.getInt("keyboard_key_background_color", 0) != 0
    }

    private fun smsMonitoringEnabled(): Boolean =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getBoolean(SmsCodeReceiver.KEY_ENABLED, false)

    private val features: List<Feature>
        get() {
            val smsEnabled = smsMonitoringEnabled()
            val mascotEnabled = context.getSharedPreferences(FloatingMascotService.PREFS, Context.MODE_PRIVATE)
                .getBoolean(FloatingMascotService.KEY_ENABLED, false)
            return listOf(
                Feature(Icon.TRANSLATE, "文字工具") { openPanel(PanelKind.CONTEXT_TOOLS) },
                Feature(Icon.CAMERA, "扫码") {
                    context.startActivity(Intent(context, BarcodeScannerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                },
                Feature(
                    Icon.WAVEFORM,
                    "悬浮小精灵",
                    on = mascotEnabled,
                    checked = mascotEnabled,
                ) {
                    val prefs = context.getSharedPreferences(FloatingMascotService.PREFS, Context.MODE_PRIVATE)
                    val enabled = prefs.getBoolean(FloatingMascotService.KEY_ENABLED, false)
                    if (enabled) {
                        prefs.edit().putBoolean(FloatingMascotService.KEY_ENABLED, false).apply()
                        context.stopService(Intent(context, FloatingMascotService::class.java))
                        CloudSuggestionsView.hideAllFloatingTips()
                    } else if (android.provider.Settings.canDrawOverlays(context)) {
                        prefs.edit().putBoolean(FloatingMascotService.KEY_ENABLED, true).apply()
                        context.startForegroundService(Intent(context, FloatingMascotService::class.java))
                    } else {
                        context.startActivity(
                            Intent(context, MascotPermissionActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                    invalidate()
                },
                Feature(if (smsEnabled) Icon.LOCK else Icon.UNLOCK, "验证码", on = smsEnabled) {
                    context.startActivity(Intent(context, SmsCodeSettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                },
                Feature(Icon.PALETTE, "皮肤") {
                    context.startActivity(
                        Intent(context, AppearanceActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                },
                Feature(Icon.PALETTE, "文字效果", on = textEffectsActive()) {
                    val textPrefs = Settings.preferences(context)
                    selectedTextTarget = 0
                    selectedTextPreset = Settings.TextEffectPreset.of(
                        textPrefs.getString(Settings.KEY_CANDIDATE_TEXT_PRESET, null))
                    selectedCandidateFontSize = textPrefs.getInt(Settings.KEY_CANDIDATE_FONT_SIZE, 20).coerceIn(1, 50)
                    selectedCandidateSelectionEffect = textPrefs.getInt(Settings.KEY_CANDIDATE_SELECTION_STYLE, 0).coerceIn(0, 6)
                    selectedFontWeight = Settings.FontWeight.of(textPrefs.getString(Settings.KEY_FONT_WEIGHT, null))
                    textEffectPage = true
                    restoreTextEffectPage = true
                    voiceEffectPage = false
                    invalidate()
                },
                Feature(Icon.WAVEFORM, "AI等待特效", on = selectedAiLoadingStyle in 0..15) {
                    selectedAiLoadingStyle = Settings.preferences(context).getInt(Settings.KEY_AI_LOADING_EFFECT, 0).coerceIn(0, 3)
                    aiLoadingEffectPage = true
                    voiceEffectPage = false
                    textEffectPage = false
                    effectScroll.reset()
                    invalidate()
                },
                Feature(Icon.TUNE, "图标栏效果", on = toolbarIconEffectsActive()) {
                    openPanel(PanelKind.TOOLBAR_ICON_EFFECTS)
                },
                Feature(Icon.PALETTE, "背景特效") { openPanel(PanelKind.DYNAMIC_BACKGROUND) },
                Feature(Icon.TUNE, "按键效果", on = keyEffectsActive()) { openPanel(PanelKind.KEY_EFFECTS) },
                Feature(Icon.KEYBOARD, "切换键盘") { openPanel(PanelKind.KEYBOARDS) },
                Feature(Icon.TRADITIONAL, "繁体", on = settings.traditional, checked = settings.traditional) {
                    setToggle(Settings.KEY_TRADITIONAL, !settings.traditional)
                },
                // 两套键位排法之间切，见 Settings.Arrangement
                Feature(Icon.LEFT_HAND, "左手布局", on = settings.arrangement == Settings.Arrangement.LEFT_THUMB,
                    checked = settings.arrangement == Settings.Arrangement.LEFT_THUMB) {
                    val next = if (settings.arrangement == Settings.Arrangement.LEFT_THUMB) Settings.Arrangement.STANDARD else Settings.Arrangement.LEFT_THUMB
                    setChoice(Settings.KEY_ARRANGEMENT, next.name)
                },
                Feature(Icon.RESIZE, "键盘高度") { startResize() },
                Feature(Icon.TUNE, "定制工具栏") { openPanel(PanelKind.TOOLBAR) },
                Feature(Icon.WAVEFORM, "语音动效", on = selectedVoiceStyle != VoicePanel.ANIMATION_DISABLED) {
                    selectedVoiceStyle = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
                        .getInt(VoicePanel.PREF_STYLE, VoicePanel.ANIMATION_DISABLED)
                    voiceEffectPage = true
                    effectScroll.reset()
                    invalidate()
                },
                Feature(Icon.GLOBE, "切换输入法") { switchInputMethod() },
                Feature(Icon.SETTINGS, "设置") { openSettings() },
            ) + listOfNotNull(
                actions.gameKeyboard?.let { on -> Feature(Icon.GAMEPAD, "游戏键盘", on = on, checked = on) { toggleGameKeyboard() } },
            )
        }

    fun refreshState() {
        val prefs = Settings.preferences(context)
        selectedAiLoadingStyle = prefs.getInt(Settings.KEY_AI_LOADING_EFFECT, 0).coerceIn(0, 3)
        selectedVoiceStyle = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
            .getInt(VoicePanel.PREF_STYLE, VoicePanel.ANIMATION_DISABLED)
        compactVoiceMode = context.getSharedPreferences("voice", Context.MODE_PRIVATE).getBoolean(VoicePanel.PREF_CANDIDATE_MODE, false)
        selectedVoiceSpectrumGradient = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
            .getInt(VoicePanel.PREF_SPECTRUM_GRADIENT, 0).coerceIn(0, 11)
        selectedCandidateFontSize = prefs.getInt(Settings.KEY_CANDIDATE_FONT_SIZE, 20).coerceIn(1, 50)
        selectedCandidateSelectionEffect = prefs.getInt(Settings.KEY_CANDIDATE_SELECTION_STYLE, 0).coerceIn(0, 6)
        selectedFontWeight = Settings.FontWeight.of(prefs.getString(Settings.KEY_FONT_WEIGHT, null))
        selectedTextPreset = Settings.TextEffectPreset.of(prefs.getString(
            if (selectedTextTarget == 0) Settings.KEY_CANDIDATE_TEXT_PRESET else Settings.KEY_KEYBOARD_TEXT_PRESET, null))
        if (restoreTextEffectPage) textEffectPage = true
        invalidate()
    }

    private val toggles
        get() = listOf(
            Toggle(Settings.KEY_FLOATING_CANDIDATES, "光标旁浮动候选框", "将候选选择框显示在输入光标旁；需要允许青简显示在其他应用上层", settings.floatingCandidateWindow),
            Toggle(Settings.KEY_HAPTIC, "按键震动", "", settings.haptic),
            Toggle(Settings.KEY_POPUP, "功能键气泡", "控制非字母按键的放大提示", settings.keyPopup),
            Toggle(Settings.KEY_LETTER_KEY_TIP, "字母按键短按弹出 Tips", "关闭后仅隐藏短按提示，长按和滑动不受影响", settings.letterKeyTip),
            Toggle(Settings.KEY_FULLSCREEN, "全面屏适配", "手势条那一截不留白，两个角各放一个键", settings.fullscreenAdapt),
            Toggle(Settings.KEY_KEEP_CHINESE, "换语言时保留中文", "开着时总在中文和选的语言之间切", settings.keepChinese),
            Toggle(Settings.KEY_VOICE_HOLD_SPACE, "长按空格说话", "按住空格键启动语音输入", settings.voiceHoldSpace),
            Toggle(Settings.KEY_KEYBOARD_CANDIDATE_SWIPE, "键盘区域滑动选词", "在键盘按键区域左右滑动预选候选词", settings.keyboardCandidateSwipe),
            Toggle(Settings.KEY_KEYBOARD_HANDWRITING, "键盘区域手写找字", "仅在三排字母键区域内书写，停笔后识别；可在这里快速开关", settings.keyboardHandwriting),
        )

    private val tabs = Tabs(ink, scrollable(true) { x, y -> y < headerHeight && x > ink.dp(BACK_WIDTH_DP) }, Tabs.Style.UNDERLINE)
        .apply {
            labels = listOf("常用功能", "键盘设置")
            selected = lastTab
        }

    private val card = RectF()
    private val knob = RectF()
    // 两个动效选择页共用竖向惯性滚动，内容始终裁切在面板卡片内部。
    private val effectScroll = scrollable(false) { x, y ->
        (voiceEffectPage || textEffectPage || aiLoadingEffectPage || toolbarIconEffectsPage) &&
            x >= card.left && x <= card.right &&
            y >= card.top + ink.dp(38f) && y <= card.bottom - ink.dp(6f)
    }
    /** 键盘设置项目独立滚动，避免小屏幕上八项开关挤在同一屏。 */
    private val toggleScroll = scrollable(false) { x, y ->
        tabs.selected == 1 && card.contains(x, y)
    }

    private val columns = 5

    override fun onDraw(canvas: Canvas) {
        drawHeader(canvas, if (voiceEffectPage || textEffectPage || aiLoadingEffectPage || toolbarIconEffectsPage) null else tabs, Icon.SETTINGS)
        if (voiceEffectPage) {
            ink.text(canvas, "语音面板动效", 16f, palette.text, width * 0.5f, headerHeight * 0.5f)
        } else if (textEffectPage) {
            ink.text(canvas, "文字效果", 16f, palette.text, width * 0.5f, headerHeight * 0.5f)
        } else if (aiLoadingEffectPage) {
            ink.text(canvas, "AI等待特效", 16f, palette.text, width * 0.5f, headerHeight * 0.5f)
        } else if (toolbarIconEffectsPage) {
            ink.text(canvas, "图标栏效果", 16f, palette.text, width * 0.5f, headerHeight * 0.5f)
        }
        card.set(ink.dp(10f), headerHeight, width - ink.dp(10f), height - ink.dp(8f))
        ink.round(canvas, card, PanelMetrics.CARD_RADIUS_DP, palette.surface)
        if (tabs.selected == 0) {
            if (voiceEffectPage) drawVoiceEffectSettings(canvas)
            else if (textEffectPage) drawTextEffectSettings(canvas)
            else if (aiLoadingEffectPage) drawAiLoadingEffectSettings(canvas)
            else if (toolbarIconEffectsPage) drawToolbarIconEffects(canvas)
            else drawFeatures(canvas)
        } else drawToggles(canvas)
    }

    override fun accessibilityElements(): List<AccessibilityElement> {
        if (width <= 0 || height <= 0 || card.isEmpty) return emptyList()
        if (voiceEffectPage) {
            val result = mutableListOf<AccessibilityElement>()
            val labels = VoicePanel.ANIMATION_STYLE_LABELS
            val rowTop = card.top + ink.dp(84f)
            val columns = 3
            val rows = (labels.size + columns - 1) / columns
            val rowStep = ink.dp(82f)
            val itemHeight = ink.dp(76f)
            val gapX = ink.dp(8f)
            val itemWidth = (card.width() - ink.dp(24f) - gapX * 2f) / columns
            val viewportBottom = card.bottom - ink.dp(6f)
            result += AccessibilityElement(
                "语音动效显示在候选栏，${if (compactVoiceMode) "已开启" else "已关闭"}",
                RectF(card.left + ink.dp(12f), card.top + ink.dp(36f), card.right - ink.dp(12f), card.top + ink.dp(68f)),
                selected = compactVoiceMode, virtualId = 9000,
            )
            labels.forEachIndexed { index, label ->
                val column = index % columns
                val row = index / columns
                val left = card.left + ink.dp(12f) + column * (itemWidth + gapX)
                val top = rowTop + row * rowStep - effectScroll.offset + ink.dp(1f)
                val bounds = RectF(left, top, left + itemWidth, top + itemHeight)
                val visible = RectF(bounds)
                if (visible.intersect(RectF(card.left, rowTop, card.right, viewportBottom))) {
                    val selected = (if (selectedVoiceStyle == -1) VoicePanel.ANIMATION_RANDOM_INDEX else selectedVoiceStyle) == index
                    result += AccessibilityElement(label + if (selected) "，已选中" else "", visible, selected = selected, virtualId = 10000 + index)
                }
            }
            val gradientTop = rowTop + rows * rowStep + ink.dp(10f) - effectScroll.offset
            val swatchLeft = card.left + ink.dp(12f)
            val swatchGap = ink.dp(4f)
            val swatchWidth = (card.width() - ink.dp(24f) - swatchGap * 5f) / 6f
            for (index in PhysicsWaveView.SPECTRUM_GRADIENT_LABELS.indices) {
                val row = index / 6
                val column = index % 6
                val left = swatchLeft + column * (swatchWidth + swatchGap)
                val top = gradientTop + ink.dp(17f + row * 32f)
                val bounds = RectF(left, top, left + swatchWidth, top + ink.dp(24f))
                if (RectF.intersects(bounds, RectF(card.left, rowTop, card.right, viewportBottom))) {
                    result += AccessibilityElement(
                        "频谱渐变颜色，${PhysicsWaveView.SPECTRUM_GRADIENT_LABELS[index]}" +
                            if (selectedVoiceSpectrumGradient == index) "，已选中" else "",
                        bounds, selected = selectedVoiceSpectrumGradient == index, virtualId = 20000 + index,
                    )
                }
            }
            val gradientContentTop = rowTop + rows * rowStep + ink.dp(10f) - effectScroll.offset
            val sliderY = gradientContentTop + ink.dp(112f)
            val left = card.left + ink.dp(18f)
            val right = card.right - ink.dp(18f)
            result += AccessibilityElement(
                "语音面板磨砂强度，$voiceGlassStrength/50",
                RectF(left, sliderY - ink.dp(10f), right, sliderY + ink.dp(10f)),
                rangeMin = 1f, rangeMax = 50f, rangeCurrent = voiceGlassStrength.toFloat(),
                onSetProgress = { value -> updateVoiceGlassStrength(left + (right - left) * ((value - 1f) / 49f)) },
                virtualId = 30000,
            )
            accessibilityScrollElement(
                "语音动效样式与设置，可滚动浏览",
                RectF(card.left, rowTop, card.right, viewportBottom),
                effectScroll, virtualId = 1000001,
            )?.let(result::add)
            return result
        }
        if (toolbarIconEffectsPage) {
            val labels = listOf("图标饱和度", "图标亮度", "图标大小", "图标柔和光晕")
            val rowTop = card.top + ink.dp(42f) - effectScroll.offset
            val rowStep = ink.dp(54f)
            val left = card.left + ink.dp(18f)
            val right = card.right - ink.dp(18f)
            val result = labels.mapIndexed { index, label ->
                val range = toolbarIconRange(index)
                val value = toolbarIconValue(index)
                val top = rowTop + index * rowStep
                AccessibilityElement(
                    "$label，${value}%",
                    RectF(left, top + ink.dp(25f), right, top + ink.dp(50f)),
                    rangeMin = range.first.toFloat(),
                    rangeMax = range.last.toFloat(),
                    rangeCurrent = value.toFloat(),
                    onSetProgress = { next -> setToolbarIconValue(index, next.roundToInt()) },
                    virtualId = 35000 + index,
                )
            }.filter { RectF.intersects(it.bounds, RectF(card.left, card.top + ink.dp(38f), card.right, card.bottom)) }
            val mutable = result.toMutableList()
            accessibilityScrollElement(
                "图标栏效果设置列表，可滚动",
                RectF(card.left, card.top + ink.dp(38f), card.right, card.bottom - ink.dp(6f)),
                effectScroll,
                virtualId = 1000005,
            )?.let(mutable::add)
            return mutable
        }
        if (aiLoadingEffectPage) {
            val labels = listOf("流光扫字", "渐变流动", "逐字波浪", "呼吸文字 + 三点弹跳")
            val rowTop = card.top + ink.dp(38f)
            val rowStep = ink.dp(PanelMetrics.EFFECT_CARD_ROW_DP)
            val gapX = ink.dp(PanelMetrics.CONTROL_GAP_DP)
            val itemWidth = (card.width() - ink.dp(20f) - gapX) / 2f
            val result = labels.mapIndexed { index, label ->
                val col = index % 2
                val row = index / 2
                val left = card.left + ink.dp(10f) + col * (itemWidth + gapX)
                val top = rowTop + row * rowStep - effectScroll.offset
                AccessibilityElement(
                    label + if (selectedAiLoadingStyle == index) "，已选中" else "",
                    RectF(left, top, left + itemWidth, top + ink.dp(PanelMetrics.EFFECT_CARD_HEIGHT_DP)),
                    selected = selectedAiLoadingStyle == index,
                    virtualId = 40000 + index,
                )
            }.filter { RectF.intersects(it.bounds, RectF(card.left, rowTop, card.right, card.bottom - ink.dp(6f))) }
                .mapNotNull { element ->
                    val visible = RectF(element.bounds)
                    if (!visible.intersect(RectF(card.left, rowTop, card.right, card.bottom - ink.dp(6f)))) null
                    else element.copy(bounds = visible)
                }.toMutableList()
            accessibilityScrollElement(
                "文字动效样式列表，可滚动",
                RectF(card.left, rowTop, card.right, card.bottom - ink.dp(6f)),
                effectScroll,
                virtualId = 1000002,
            )?.let(result::add)
            return result
        }
        if (textEffectPage) {
            val result = mutableListOf<AccessibilityElement>()
            val targetTop = card.top + ink.dp(36f) - effectScroll.offset
            val targetWidth = (card.width() - ink.dp(36f)) / 2f
            listOf("候选区", "键盘区").forEachIndexed { index, label ->
                val left = card.left + ink.dp(14f) + index * (targetWidth + ink.dp(8f))
                result += AccessibilityElement(label + if (selectedTextTarget == index) "，当前编辑区域" else "",
                    RectF(left, targetTop, left + targetWidth, targetTop + ink.dp(PanelMetrics.CONTROL_HEIGHT_DP)),
                    selected = selectedTextTarget == index, virtualId = 50000 + index)
            }
            val controlsTop = card.top + ink.dp(84f) - effectScroll.offset
            val left = card.left + ink.dp(14f)
            val right = card.right - ink.dp(14f)
            result += AccessibilityElement("字体颜色默认主题色",
                RectF(textColorDefaultBounds(controlsTop)), virtualId = 50010)
            val colorY = controlsTop + ink.dp(49f)
            val hsv = FloatArray(3)
            android.graphics.Color.colorToHSV(currentTextColor(), hsv)
            result += AccessibilityElement("字体颜色色相，" + hsv[0].toInt() + "度",
                RectF(left, colorY - ink.dp(6f), right, colorY + ink.dp(6f)),
                rangeMin = 0f, rangeMax = 360f, rangeCurrent = hsv[0],
                onSetProgress = { value -> updateTextSlider(left + (right - left) * (value / 360f), 0) }, virtualId = 50011)
            val colorSwatchY = controlsTop + ink.dp(68f)
            val swatchRight = right - ink.dp(52f)
            val swatchStep = minOf(ink.dp(22f), (swatchRight - left).coerceAtLeast(ink.dp(1f)) / TEXT_PRESET_COLORS.size)
            val swatchWidth = minOf(ink.dp(18f), swatchStep - ink.dp(2f))
            TEXT_PRESET_COLORS.forEachIndexed { index, color ->
                val swatchLeft = left + index * swatchStep
                result += AccessibilityElement(
                    "字体颜色预设 #" + Integer.toHexString(color and 0x00FFFFFF) +
                        if (currentTextColor() == color) "，已选中" else "",
                    RectF(swatchLeft, colorSwatchY - ink.dp(3f), swatchLeft + swatchWidth, colorSwatchY + ink.dp(15f)),
                    selected = currentTextColor() == color, virtualId = 50100 + index,
                )
            }
            val currentSize = currentTextSize().toFloat()
            val weightIndex = Settings.FontWeight.entries.indexOf(currentTextWeight()).coerceAtLeast(0)
            val fontTrackY = controlsTop + ink.dp(118f)
            val mid = card.centerX()
            val sizeLeft = left + ink.dp(4f)
            val sizeRight = mid - ink.dp(8f)
            val weightLeft = mid + ink.dp(8f)
            val weightRight = right - ink.dp(4f)
            result += AccessibilityElement("字体字号，" + currentSize.toInt() + "sp",
                RectF(sizeLeft, fontTrackY - ink.dp(14f), sizeRight, fontTrackY + ink.dp(14f)),
                rangeMin = 1f, rangeMax = 50f, rangeCurrent = currentSize,
                onSetProgress = { value -> updateTextSlider(sizeLeft + (sizeRight - sizeLeft) * ((value - 1f) / 49f), 1) }, virtualId = 50012)
            result += AccessibilityElement("字体粗细，" + currentTextWeight().label,
                RectF(weightLeft, fontTrackY - ink.dp(14f), weightRight, fontTrackY + ink.dp(14f)),
                rangeMin = 0f,
                rangeMax = (Settings.FontWeight.entries.size - 1).coerceAtLeast(1).toFloat(),
                rangeCurrent = weightIndex.toFloat(),
                onSetProgress = { value ->
                    val fraction = value / (Settings.FontWeight.entries.size - 1).coerceAtLeast(1)
                    updateTextSlider(weightLeft + (weightRight - weightLeft) * fraction, 2)
                }, virtualId = 50013)
            val syncY = controlsTop + ink.dp(151f)
            result += AccessibilityElement("候选区与键盘区同步调节，" + if (syncTextEffectsEnabled()) "已开启" else "已关闭",
                RectF(card.left + ink.dp(12f), syncY - ink.dp(16f), card.right - ink.dp(12f), syncY + ink.dp(16f)),
                selected = syncTextEffectsEnabled(), checked = syncTextEffectsEnabled(), virtualId = 50014)
            val rowTop = card.top + ink.dp(254f) - effectScroll.offset
            val rowStep = ink.dp(PanelMetrics.CONTROL_ROW_DP)
            val itemGap = ink.dp(8f)
            val itemWidth = (card.width() - ink.dp(24f) - itemGap * 2f) / 3f
            Settings.TextEffectPreset.entries.forEachIndexed { index, preset ->
                val col = index % 3
                val row = index / 3
                val itemLeft = card.left + ink.dp(12f) + col * (itemWidth + itemGap)
                val top = rowTop + row * rowStep
                result += AccessibilityElement("文字效果，" + preset.label + if (selectedTextPreset == preset) "，已选中" else "",
                    RectF(itemLeft, top, itemLeft + itemWidth, top + ink.dp(74f)),
                    selected = selectedTextPreset == preset, virtualId = 51000 + index)
            }
            val selectionTop = rowTop + (if (textEffectsExpanded) ((Settings.TextEffectPreset.entries.size + 2) / 3) * rowStep else ink.dp(34f)) + ink.dp(8f)
            CANDIDATE_SELECTION_LABELS.forEachIndexed { index, label ->
                result += AccessibilityElement(
                    "候选栏选中效果，$label" + if (selectedCandidateSelectionEffect == index) "，已选中" else "",
                    candidateSelectionBounds(index, selectionTop),
                    selected = selectedCandidateSelectionEffect == index, virtualId = 52000 + index,
                )
            }
            val entryTop = selectionTop + ink.dp(253f)
            val entryLabels = listOf("淡入滑入", "上浮淡入", "缩放显现", "左侧滑入", "轻柔缩放", "无效果", "弹簧波浪", "斯坦尼康运镜", "模糊渐变", "逐字翻转", "共享元素过渡")
            val selectedEntry = Settings.preferences(context)
                .getInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, 5).coerceIn(0, 10)
            val entryGap = ink.dp(6f)
            val entryWidth = (card.width() - ink.dp(24f) - entryGap * 2f) / 3f
            entryLabels.forEachIndexed { index, label ->
                val col = index % 3
                val row = index / 3
                val itemLeft = card.left + ink.dp(12f) + col * (entryWidth + entryGap)
                val itemTop = entryTop + ink.dp(18f) + row * ink.dp(30f)
                result += AccessibilityElement(
                    "候选文字入场效果，$label" + if (selectedEntry == index) "，已选中" else "",
                    RectF(itemLeft, itemTop, itemLeft + entryWidth, itemTop + ink.dp(26f)),
                    selected = selectedEntry == index, virtualId = 53000 + index,
                )
            }
            val selectionColorTop = selectionTop + ink.dp(199f)
            val selectionColorLeft = card.left + ink.dp(14f)
            val selectionColorRight = card.right - ink.dp(14f)
            val selectionHsv = FloatArray(3)
            android.graphics.Color.colorToHSV(currentCandidateSelectionColor(), selectionHsv)
            result += AccessibilityElement("候选栏选中框颜色，色相 ${selectionHsv[0].toInt()} 度",
                RectF(selectionColorLeft, selectionColorTop - ink.dp(6f), selectionColorRight, selectionColorTop + ink.dp(6f)),
                rangeMin = 0f, rangeMax = 360f, rangeCurrent = selectionHsv[0],
                onSetProgress = { value -> updateTextSlider(selectionColorLeft +
                    (selectionColorRight - selectionColorLeft) * (value / 360f), 3) }, virtualId = 52010)
            result += AccessibilityElement("候选栏选中框默认主题色",
                RectF(selectionColorDefaultBounds(selectionTop)),
                virtualId = 52011)
            val swatchLeft = card.left + ink.dp(14f)
            val selectionSwatchStep = (card.width() - ink.dp(28f)) / TEXT_PRESET_COLORS.size
            TEXT_PRESET_COLORS.forEachIndexed { index, color ->
                val bounds = RectF(
                    swatchLeft + index * selectionSwatchStep,
                    selectionTop + ink.dp(232f),
                    swatchLeft + index * selectionSwatchStep + minOf(ink.dp(18f), selectionSwatchStep - ink.dp(2f)),
                    selectionTop + ink.dp(244f),
                )
                result += AccessibilityElement(
                    "候选栏选中框颜色预设 ${index + 1}" + if (currentCandidateSelectionColor() == color) "，已选中" else "",
                    bounds, selected = currentCandidateSelectionColor() == color, virtualId = 52020 + index,
                )
            }
            val viewport = RectF(card.left, card.top + ink.dp(6f), card.right, card.bottom - ink.dp(6f))
            accessibilityScrollElement("文字效果设置列表，可滚动", viewport, effectScroll, virtualId = 1000003)?.let(result::add)
            return result.mapNotNull { element ->
                val visible = RectF(element.bounds)
                if (!visible.intersect(viewport)) null else element.copy(bounds = visible)
            }
        }
        return if (tabs.selected == 0) {
            val top = card.top + ink.dp(8f)
            features.mapIndexed { index, feature ->
                val row = index / columns
                val column = index % columns
                AccessibilityElement(
                    label = feature.label,
                    bounds = RectF(
                        card.left + cellWidth() * column,
                        top + cellHeight() * row,
                        card.left + cellWidth() * (column + 1),
                        top + cellHeight() * (row + 1),
                    ),
                    selected = feature.on && feature.checked == null,
                    checked = feature.checked,
                    role = if (feature.checked != null) "android.widget.ToggleButton" else null,
                    virtualId = 60000 + index,
                )
            }
        } else {
            toggles.mapIndexedNotNull { index, toggle ->
                val top = card.top + rowHeight() * index - toggleScroll.offset
                val visible = RectF(card.left, top, card.right, top + rowHeight())
                if (!visible.intersect(card)) null else AccessibilityElement(
                    label = toggle.label + if (toggle.on) "，已开启" else "，已关闭",
                    bounds = visible,
                    selected = toggle.on,
                    checked = toggle.on,
                    virtualId = 70000 + index,
                )
            } + listOfNotNull(
                accessibilityScrollElement("键盘设置列表，可滚动", RectF(card), toggleScroll, virtualId = 1000004)
            )
        }
    }

    private fun cellWidth() = card.width() / columns

    private fun cellHeight() = minOf(ink.dp(86f), card.height() / maxOf(2, (features.size + columns - 1) / columns))

    private fun drawVoiceEffectSettings(canvas: Canvas) {
        val top = card.top + ink.dp(8f)
        ink.textStart(canvas, "再次点击已选效果可关闭；候选栏模式使用精简实时频谱", 11f, palette.gloss,
            card.left + ink.dp(16f), top + ink.dp(22f), card.right - ink.dp(12f))

        val labels = VoicePanel.ANIMATION_STYLE_LABELS
        val modeY = top + ink.dp(49f)
        ink.textStart(canvas, "候选栏显示语音动效", 11.5f, palette.text,
            card.left + ink.dp(14f), modeY + ink.dp(4f), card.right - ink.dp(70f))
        drawSwitch(canvas, card.right - ink.dp(38f), modeY, compactVoiceMode)

        // 三列网格直接展开到面板主体的完整高度；整页统一滚动，不再把样式塞进窄小的短列表。
        val rowTop = top + ink.dp(76f)
        val columns = 3
        val rows = (labels.size + columns - 1) / columns
        val rowStep = ink.dp(82f)
        val itemHeight = ink.dp(76f)
        val gapX = ink.dp(8f)
        val itemWidth = (card.width() - ink.dp(24f) - gapX * 2f) / columns
        val gridBottom = rowTop + rows * rowStep
        val gradientTop = gridBottom + ink.dp(10f)
        val viewportBottom = card.bottom - ink.dp(6f)
        val sliderLabelY = gradientTop + ink.dp(88f)
        val sliderY = gradientTop + ink.dp(112f)
        val contentBottom = sliderY + ink.dp(24f)
        effectScroll.max = (contentBottom - viewportBottom).coerceAtLeast(0f)

        canvas.save()
        canvas.clipRect(card.left, rowTop, card.right, viewportBottom)
        canvas.translate(0f, -effectScroll.offset)

        labels.forEachIndexed { index, label ->
            val column = index % columns
            val row = index / columns
            val left = card.left + ink.dp(12f) + column * (itemWidth + gapX)
            val rowY = rowTop + row * rowStep
            val bounds = RectF(left, rowY + (rowStep - itemHeight) / 2f,
                left + itemWidth, rowY + (rowStep + itemHeight) / 2f)
            val selected = (if (selectedVoiceStyle == -1) VoicePanel.ANIMATION_RANDOM_INDEX else selectedVoiceStyle) == index
            ink.round(canvas, bounds, 10f, if (selected) palette.functionalKey else palette.surface)
            ink.fill.style = android.graphics.Paint.Style.STROKE
            ink.fill.strokeWidth = ink.dp(if (selected) 1.35f else 0.65f)
            ink.fill.color = if (selected) palette.brand else palette.faint
            canvas.drawRoundRect(bounds, ink.dp(10f), ink.dp(10f), ink.fill)
            ink.fill.style = android.graphics.Paint.Style.FILL

            val previewBounds = RectF(bounds.centerX() - ink.dp(22f), bounds.top + ink.dp(5f),
                bounds.centerX() + ink.dp(22f), bounds.top + ink.dp(49f))
            canvas.save()
            canvas.scale(1.18f, 1.18f, previewBounds.centerX(), previewBounds.centerY())
            drawVoiceStylePreview(canvas, previewBounds, index, selected)
            canvas.restore()
            ink.text(canvas, label, 10.5f, if (selected) palette.brand else palette.text,
                bounds.centerX(), bounds.bottom - ink.dp(10f))
            if (selected) {
                ink.fill.color = palette.brand
                canvas.drawCircle(bounds.right - ink.dp(7f), bounds.top + ink.dp(7f), ink.dp(2.4f), ink.fill)
            }
        }

        // 频谱配色保留在网格下方，随整页一起滚动，不挤占样式网格的可视高度。
        ink.textStart(canvas, "频谱渐变颜色", 10.5f, palette.gloss,
            card.left + ink.dp(14f), gradientTop + ink.dp(10f), card.right - ink.dp(10f))
        val swatchLeft = card.left + ink.dp(12f)
        val swatchGap = ink.dp(4f)
        val swatchWidth = (card.width() - ink.dp(24f) - swatchGap * 5f) / 6f
        PhysicsWaveView.SPECTRUM_GRADIENT_COLORS.forEachIndexed { index, stops ->
            val row = index / 6
            val column = index % 6
            val swatchTop = gradientTop + ink.dp(17f + row * 32f)
            val left = swatchLeft + column * (swatchWidth + swatchGap)
            val bounds = RectF(left, swatchTop, left + swatchWidth, swatchTop + ink.dp(13f))
            ink.fill.style = android.graphics.Paint.Style.STROKE
            ink.fill.strokeWidth = ink.dp(if (selectedVoiceSpectrumGradient == index) 1.5f else 0.55f)
            ink.fill.color = if (selectedVoiceSpectrumGradient == index) palette.brand else palette.faint
            canvas.drawRoundRect(bounds, ink.dp(4f), ink.dp(4f), ink.fill)
            ink.fill.style = android.graphics.Paint.Style.FILL
            val inset = ink.dp(1.5f)
            ink.fill.shader = if (index >= 6) {
                android.graphics.LinearGradient(0f, bounds.top + inset, 0f, bounds.bottom - inset,
                    stops, null, android.graphics.Shader.TileMode.CLAMP)
            } else {
                android.graphics.LinearGradient(bounds.left + inset, 0f, bounds.right - inset, 0f,
                    stops, null, android.graphics.Shader.TileMode.CLAMP)
            }
            canvas.drawRoundRect(RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset),
                ink.dp(3f), ink.dp(3f), ink.fill)
            ink.fill.shader = null
            ink.text(canvas, PhysicsWaveView.SPECTRUM_GRADIENT_LABELS[index], 7.5f,
                if (selectedVoiceSpectrumGradient == index) palette.brand else palette.gloss,
                bounds.centerX(), swatchTop + ink.dp(22f))
        }

        ink.textStart(canvas, "语音面板磨砂强度", 12f, palette.text,
            card.left + ink.dp(16f), sliderLabelY, card.right - ink.dp(64f))
        ink.text(canvas, "$voiceGlassStrength/50", 11f, palette.gloss,
            card.right - ink.dp(32f), sliderLabelY)
        val sliderLeft = card.left + ink.dp(18f)
        val sliderRight = card.right - ink.dp(18f)
        val track = RectF(sliderLeft, sliderY - ink.dp(2f), sliderRight, sliderY + ink.dp(2f))
        ink.round(canvas, track, 2f, palette.faint)
        val progressX = sliderLeft + (sliderRight - sliderLeft) * ((voiceGlassStrength - 1) / 49f)
        val progress = RectF(sliderLeft, sliderY - ink.dp(2f), progressX, sliderY + ink.dp(2f))
        ink.round(canvas, progress, 2f, palette.brand)
        ink.fill.color = palette.brand
        canvas.drawCircle(progressX, sliderY, ink.dp(6f), ink.fill)
        canvas.restore()
    }

    /** 迷你频谱预览使用当前主题色绘制，选中态不引入独立配色。 */
    private fun drawVoiceStylePreview(canvas: Canvas, bounds: RectF, index: Int, selected: Boolean) {
        val cx = bounds.left + ink.dp(22f)
        val cy = bounds.centerY()
        val accent = if (selected) palette.brand else palette.gloss
        val secondary = if (selected) palette.accent else palette.faint
        ink.fill.style = android.graphics.Paint.Style.FILL
        if (index == 10) {
            // 中心对称频谱
            val heights = floatArrayOf(3f, 6f, 10f, 7f, 4f)
            heights.forEachIndexed { i, height ->
                val x = cx + (i - 2) * ink.dp(4.2f)
                val half = ink.dp(height)
                ink.fill.color = if (i % 2 == 0) secondary else accent
                canvas.drawRoundRect(x - ink.dp(1f), cy - half, x + ink.dp(1f), cy + half,
                    ink.dp(1f), ink.dp(1f), ink.fill)
            }
            return
        }
        if (index == 11) {
            // 双层交错频谱
            val heights = floatArrayOf(5f, 9f, 13f, 8f, 5f)
            heights.forEachIndexed { i, height ->
                val x = cx + (i - 2) * ink.dp(4.2f)
                ink.fill.color = secondary
                ink.fill.alpha = 70
                canvas.drawRoundRect(x - ink.dp(1.6f), cy - ink.dp(height + 3f), x + ink.dp(1.6f), cy + ink.dp(height + 3f),
                    ink.dp(1.5f), ink.dp(1.5f), ink.fill)
                ink.fill.color = accent
                ink.fill.alpha = 255
                canvas.drawRoundRect(x - ink.dp(1f), cy - ink.dp(height), x + ink.dp(1f), cy + ink.dp(height),
                    ink.dp(1f), ink.dp(1f), ink.fill)
            }
            return
        }
        if (index == 12) {
            // 粒子矩阵
            for (column in 0..6) for (row in 0..4) {
                ink.fill.color = if ((column + row) % 3 == 0) accent else secondary
                ink.fill.alpha = if (row <= (column % 4) + 1) 230 else 38
                canvas.drawCircle(cx - ink.dp(10f) + column * ink.dp(3.2f),
                    cy + ink.dp(8f) - row * ink.dp(4f), ink.dp(0.9f), ink.fill)
            }
            ink.fill.alpha = 255
            return
        }
        if (index == 15) {
            val heights = floatArrayOf(2f, 4f, 7f, 11f, 15f, 11f, 7f, 4f, 2f)
            heights.forEachIndexed { i, height ->
                val x = cx + (i - 4) * ink.dp(3.1f)
                ink.fill.color = accent
                ink.fill.alpha = 65
                canvas.drawRoundRect(x - ink.dp(1.3f), cy - ink.dp(height + 2f), x + ink.dp(1.3f), cy + ink.dp(height + 2f), ink.dp(1.3f), ink.dp(1.3f), ink.fill)
                ink.fill.color = if (i in 3..5) Color.rgb(250, 175, 90) else Color.rgb(235, 120, 40)
                ink.fill.alpha = 255
                canvas.drawRoundRect(x - ink.dp(0.8f), cy - ink.dp(height), x + ink.dp(0.8f), cy + ink.dp(height), ink.dp(0.8f), ink.dp(0.8f), ink.fill)
            }
            return
        }
        if (index == 13) {
            // 阶梯频谱
            val heights = intArrayOf(2, 4, 6, 5, 3)
            for (i in heights.indices) for (step in 0 until heights[i]) {
                ink.fill.color = if (step % 2 == 0) accent else secondary
                val x = cx + (i - 2) * ink.dp(4.2f)
                val y = cy + ink.dp(10f) - step * ink.dp(3f)
                canvas.drawRoundRect(x - ink.dp(1f), y - ink.dp(2f), x + ink.dp(1f), y,
                    ink.dp(0.8f), ink.dp(0.8f), ink.fill)
            }
            return
        }
        if (index == 14) {
            // 透视空间隧道
            ink.fill.style = android.graphics.Paint.Style.STROKE
            for (i in 0..3) {
                val inset = ink.dp(i * 3f)
                ink.fill.color = if (i % 2 == 0) accent else secondary
                ink.fill.alpha = 210 - i * 35
                canvas.drawRoundRect(RectF(cx - ink.dp(12f) + inset, cy - ink.dp(11f) + inset,
                    cx + ink.dp(12f) - inset, cy + ink.dp(11f) - inset),
                    ink.dp(2f), ink.dp(2f), ink.fill)
            }
            ink.fill.alpha = 255
            ink.fill.style = android.graphics.Paint.Style.FILL
            return
        }
        if (index == 1) {
            ink.fill.color = accent
            ink.fill.style = android.graphics.Paint.Style.STROKE
            ink.fill.strokeWidth = ink.dp(1.4f)
            canvas.drawCircle(cx, cy, ink.dp(5.5f), ink.fill)
            ink.fill.style = android.graphics.Paint.Style.FILL
            for (i in 0 until 8) {
                val angle = Math.PI * 2.0 * i / 8.0
                val x1 = cx + kotlin.math.cos(angle).toFloat() * ink.dp(7f)
                val y1 = cy + kotlin.math.sin(angle).toFloat() * ink.dp(7f)
                val x2 = cx + kotlin.math.cos(angle).toFloat() * ink.dp(10f)
                val y2 = cy + kotlin.math.sin(angle).toFloat() * ink.dp(10f)
                ink.fill.color = secondary
                ink.fill.strokeWidth = ink.dp(1.1f)
                canvas.drawLine(x1, y1, x2, y2, ink.fill)
            }
            return
        }
        if (index == 8 || index == 9) {
            val wave = android.graphics.Path()
            for (step in 0..24) {
                val u = step / 24f
                val x = bounds.left + ink.dp(8f) + u * ink.dp(28f)
                val cycles = if (index == 8) 2.5 else 3.2
                val y = cy + kotlin.math.sin(u * Math.PI * cycles).toFloat() *
                    ink.dp(if (index == 8) 5.5f else 3.8f)
                if (step == 0) wave.moveTo(x, y) else wave.lineTo(x, y)
            }
            ink.fill.style = android.graphics.Paint.Style.STROKE
            ink.fill.strokeCap = android.graphics.Paint.Cap.ROUND
            ink.fill.strokeJoin = android.graphics.Paint.Join.ROUND
            ink.fill.strokeWidth = ink.dp(2.8f)
            ink.fill.color = secondary
            ink.fill.alpha = 80
            canvas.drawPath(wave, ink.fill)
            ink.fill.strokeWidth = ink.dp(1.2f)
            ink.fill.color = accent
            ink.fill.alpha = 255
            canvas.drawPath(wave, ink.fill)
            if (index == 9) {
                for (i in 0..4) {
                    val x = cx - ink.dp(9f) + i * ink.dp(4.5f)
                    val barH = ink.dp(floatArrayOf(3f, 7f, 11f, 6f, 4f)[i])
                    ink.fill.strokeWidth = ink.dp(1.4f)
                    canvas.drawLine(x, cy + ink.dp(12f) - barH, x, cy + ink.dp(12f) + barH, ink.fill)
                }
            }
            ink.fill.style = android.graphics.Paint.Style.FILL
            return
        }
        if (index == 7) {
            val wave = android.graphics.Path()
            for (step in 0..28) {
                val u = step / 28f
                val x = bounds.left + ink.dp(8f) + u * ink.dp(28f)
                val y = cy + kotlin.math.sin(u * Math.PI * 3.0).toFloat() * ink.dp(5f) +
                    kotlin.math.sin(u * Math.PI * 6.0 + 0.8).toFloat() * ink.dp(2.2f)
                if (step == 0) wave.moveTo(x, y) else wave.lineTo(x, y)
            }
            ink.fill.style = android.graphics.Paint.Style.STROKE
            ink.fill.strokeCap = android.graphics.Paint.Cap.ROUND
            ink.fill.strokeJoin = android.graphics.Paint.Join.ROUND
            ink.fill.strokeWidth = ink.dp(3.2f)
            ink.fill.color = secondary
            ink.fill.alpha = 95
            canvas.drawPath(wave, ink.fill)
            ink.fill.strokeWidth = ink.dp(1.3f)
            ink.fill.color = accent
            ink.fill.alpha = 255
            canvas.drawPath(wave, ink.fill)
            ink.fill.style = android.graphics.Paint.Style.FILL
            return
        }
        val heights = when (index) {
            0 -> floatArrayOf(5f, 9f, 13f, 8f, 5f)
            2 -> floatArrayOf(4f, 10f, 14f, 9f, 4f)
            3 -> floatArrayOf(3f, 7f, 11f, 7f, 3f)
            4 -> floatArrayOf(7f, 12f, 9f, 12f, 7f)
            5 -> floatArrayOf(5f, 10f, 13f, 10f, 5f)
            6 -> floatArrayOf(4f, 8f, 11f, 8f, 4f)
            else -> floatArrayOf(5f, 11f, 6f, 13f, 8f)
        }
        for (i in heights.indices) {
            val x = cx + (i - 2) * ink.dp(4.2f)
            val half = ink.dp(heights[i] * 0.5f)
            ink.fill.color = if (i % 2 == 0) secondary else accent
            canvas.drawRoundRect(x - ink.dp(1f), cy - half, x + ink.dp(1f), cy + half,
                ink.dp(1f), ink.dp(1f), ink.fill)
        }
    }


    /** 六套文字效果预设；候选区与键盘区独立存储，切换范围不会覆盖另一边。 */
    private fun textLuminance(color: Int): Float {
        fun channel(value: Int): Float {
            val c = value / 255f
            return if (c <= 0.04045f) c / 12.92f else Math.pow(((c + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
        }
        return 0.2126f * channel(android.graphics.Color.red(color)) +
            0.7152f * channel(android.graphics.Color.green(color)) +
            0.0722f * channel(android.graphics.Color.blue(color))
    }

    private fun textColorKey() = if (selectedTextTarget == 0) Settings.KEY_CANDIDATE_TEXT_COLOR else Settings.KEY_KEYBOARD_TEXT_COLOR
    private fun textSizeKey() = if (selectedTextTarget == 0) Settings.KEY_CANDIDATE_FONT_SIZE else Settings.KEY_KEY_FONT_SIZE
    private fun textWeightKey() = if (selectedTextTarget == 0) Settings.KEY_CANDIDATE_FONT_WEIGHT else Settings.KEY_KEYBOARD_FONT_WEIGHT
    private fun currentTextColor(): Int = Settings.preferences(context).getInt(textColorKey(), 0).takeIf { it != 0 } ?: palette.text
    private fun currentCandidateSelectionColor(): Int = Settings.preferences(context)
        .getInt(Settings.KEY_CANDIDATE_SELECTION_COLOR, 0).takeIf { it != 0 } ?: palette.brand

    /** 色相滑条下方统一的默认颜色框；点击后清除自定义色，恢复主题默认值。 */
    private fun textColorDefaultBounds(controlsTop: Float) = RectF(
        card.right - ink.dp(56f), controlsTop + ink.dp(55f),
        card.right - ink.dp(10f), controlsTop + ink.dp(68f),
    )

    /** 候选栏选中效果预设三列换行，窄屏也不会横向溢出。 */
    private fun candidateSelectionBounds(index: Int, selectionTop: Float): RectF {
        val gap = ink.dp(6f)
        val itemWidth = (card.width() - ink.dp(24f) - gap * 2f) / 3f
        val column = index % 3
        val row = index / 3
        val left = card.left + ink.dp(12f) + column * (itemWidth + gap)
        val top = selectionTop + ink.dp(22f) + row * ink.dp(44f)
        return RectF(left, top, left + itemWidth, top + ink.dp(38f))
    }

    private fun selectionColorDefaultBounds(selectionTop: Float) = RectF(
        card.right - ink.dp(58f), selectionTop + ink.dp(209f),
        card.right - ink.dp(12f), selectionTop + ink.dp(227f),
    )

    private fun drawDefaultColorBox(canvas: Canvas, bounds: RectF, color: Int) {
        ink.round(canvas, bounds, 5f, color)
        ink.fill.style = android.graphics.Paint.Style.STROKE
        ink.fill.strokeWidth = ink.dp(0.8f)
        ink.fill.color = palette.faint
        canvas.drawRoundRect(bounds, ink.dp(5f), ink.dp(5f), ink.fill)
        ink.fill.style = android.graphics.Paint.Style.FILL
        ink.text(canvas, "默认", 8f,
            if (textLuminance(color) > 0.55f) android.graphics.Color.BLACK else android.graphics.Color.WHITE,
            bounds.centerX(), bounds.centerY())
    }
    private fun currentTextSize(): Int = Settings.preferences(context).getInt(textSizeKey(),
        if (selectedTextTarget == 0) selectedCandidateFontSize else Settings.preferences(context).getInt(Settings.KEY_KEY_FONT_SIZE, 20)).coerceIn(1, 50)
    private fun currentTextWeight(): Settings.FontWeight = Settings.FontWeight.of(
        Settings.preferences(context).getString(textWeightKey(), Settings.preferences(context).getString(Settings.KEY_FONT_WEIGHT, null)))

    private fun pairedTextKey(key: String): String? = when (key) {
        Settings.KEY_CANDIDATE_TEXT_COLOR -> Settings.KEY_KEYBOARD_TEXT_COLOR
        Settings.KEY_KEYBOARD_TEXT_COLOR -> Settings.KEY_CANDIDATE_TEXT_COLOR
        Settings.KEY_CANDIDATE_FONT_SIZE -> Settings.KEY_KEY_FONT_SIZE
        Settings.KEY_KEY_FONT_SIZE -> Settings.KEY_CANDIDATE_FONT_SIZE
        Settings.KEY_CANDIDATE_FONT_WEIGHT -> Settings.KEY_KEYBOARD_FONT_WEIGHT
        Settings.KEY_KEYBOARD_FONT_WEIGHT -> Settings.KEY_CANDIDATE_FONT_WEIGHT
        Settings.KEY_CANDIDATE_TEXT_PRESET -> Settings.KEY_KEYBOARD_TEXT_PRESET
        Settings.KEY_KEYBOARD_TEXT_PRESET -> Settings.KEY_CANDIDATE_TEXT_PRESET
        else -> null
    }

    private fun syncTextEffectsEnabled(): Boolean =
        Settings.preferences(context).getBoolean("text_effect_sync_targets", false)

    /**
     * 文字效果是原位预览设置：直接写入偏好，不调用通用 setChoice/setIntChoice。
     * 后两者会设置 reopenPanel 标记，导致宿主后续重建输入视图时重新装载整个面板。
     */
    private fun setTextInt(key: String, value: Int) {
        val edit = Settings.preferences(context).edit().putInt(key, value)
        if (syncTextEffectsEnabled()) pairedTextKey(key)?.let { edit.putInt(it, value) }
        edit.apply()
    }

    private fun setTextChoice(key: String, value: String) {
        val edit = Settings.preferences(context).edit().putString(key, value)
        if (syncTextEffectsEnabled()) pairedTextKey(key)?.let { edit.putString(it, value) }
        edit.apply()
    }

    private fun drawTextEffectSettings(canvas: Canvas) {
        val viewportTop = card.top + ink.dp(6f)
        val viewportBottom = card.bottom - ink.dp(6f)
        val targetTopForScroll = card.top + ink.dp(8f + 28f)
        val presetRowTop = targetTopForScroll + ink.dp(218f)
        val rowStepForScroll = ink.dp(PanelMetrics.CONTROL_ROW_DP)
        val selectionTopForScroll = presetRowTop + ((Settings.TextEffectPreset.entries.size + 2) / 3) * rowStepForScroll + ink.dp(8f)
        val contentBottom = selectionTopForScroll + ink.dp(470f)
        effectScroll.max = (contentBottom - viewportBottom).coerceAtLeast(0f)
        canvas.save()
        canvas.clipRect(card.left, viewportTop, card.right, viewportBottom)
        canvas.translate(0f, -effectScroll.offset);
        val top = card.top + ink.dp(8f)
        ink.textStart(canvas, "分别调节候选区与键盘区的字体颜色、字号和粗细", 11f, palette.gloss,
            card.left + ink.dp(14f), top + ink.dp(18f), card.right - ink.dp(12f))
        // 全局实时预览：显示当前目标区域的颜色、字号、字重和已选文字效果。
        val livePreview = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = currentTextColor()
            textSize = ink.dp((17f * currentTextSize() / 20f).coerceIn(10f, 28f))
            textAlign = android.graphics.Paint.Align.RIGHT
            typeface = currentTextWeight().typeface
            isFakeBoldText = currentTextWeight().weight >= 600
        }
        when (selectedTextPreset) {
            Settings.TextEffectPreset.BOLD_DEPTH -> livePreview.setShadowLayer(ink.dp(1.2f), 0f, ink.dp(1f), 0x66000000)
            Settings.TextEffectPreset.SOFT_GLOW -> livePreview.setShadowLayer(ink.dp(3f), 0f, 0f, livePreview.color)
            Settings.TextEffectPreset.SOFT_SHADOW -> livePreview.setShadowLayer(ink.dp(1.6f), ink.dp(0.3f), ink.dp(1.1f), 0x55000000)
            Settings.TextEffectPreset.EMBOSS -> livePreview.setShadowLayer(ink.dp(1f), ink.dp(0.8f), ink.dp(1f), 0x88000000)
            Settings.TextEffectPreset.NEON_OUTLINE -> {
                livePreview.style = android.graphics.Paint.Style.STROKE
                livePreview.strokeWidth = ink.dp(1.8f)
                val hsv = FloatArray(3)
                android.graphics.Color.colorToHSV(livePreview.color, hsv)
                hsv[0] = (hsv[0] + 155f) % 360f
                hsv[1] = 0.96f
                hsv[2] = 1f
                livePreview.color = android.graphics.Color.HSVToColor(0xFF, hsv)
            }
            Settings.TextEffectPreset.CONTRAST_OUTLINE -> {
                livePreview.style = android.graphics.Paint.Style.STROKE
                livePreview.strokeWidth = ink.dp(2f)
                livePreview.color = if (textLuminance(livePreview.color) > 0.5f) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
            Settings.TextEffectPreset.DOUBLE_OUTLINE -> {
                livePreview.style = android.graphics.Paint.Style.STROKE
                livePreview.strokeWidth = ink.dp(2.2f)
                livePreview.color = if (textLuminance(livePreview.color) > 0.5f) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
            else -> Unit
        }
        canvas.drawText("青简 Aa", card.right - ink.dp(14f), top + ink.dp(22f), livePreview)
        if (livePreview.style == android.graphics.Paint.Style.STROKE) {
            livePreview.style = android.graphics.Paint.Style.FILL
            livePreview.color = currentTextColor()
            livePreview.clearShadowLayer()
            canvas.drawText("青简 Aa", card.right - ink.dp(14f), top + ink.dp(22f), livePreview)
        }
        livePreview.clearShadowLayer()
        val targetTop = top + ink.dp(28f)
        val gap = ink.dp(8f)
        val targetWidth = (card.width() - ink.dp(28f) - gap) / 2f
        listOf("候选区", "键盘区").forEachIndexed { index, label ->
            val bounds = RectF(card.left + ink.dp(14f) + index * (targetWidth + gap), targetTop,
                card.left + ink.dp(14f) + index * (targetWidth + gap) + targetWidth, targetTop + ink.dp(36f))
            val selected = selectedTextTarget == index
            ink.round(canvas, bounds, 10f, if (selected) palette.brand else palette.functionalKey)
            ink.text(canvas, label, 12f, if (selected) palette.onBrand else palette.text, bounds.centerX(), bounds.centerY())
        }
        val controlsTop = targetTop + ink.dp(48f)
        val left = card.left + ink.dp(14f)
        val right = card.right - ink.dp(14f)
        val textColor = currentTextColor()
        val textSize = currentTextSize()
        val weight = currentTextWeight()

        // RGB 色带：触摸时按色相连续取色，颜色即时写入当前区域。
        ink.textStart(canvas, "字体颜色 RGB", 11.5f, palette.text,
            card.left + ink.dp(14f), controlsTop + ink.dp(18f), card.right - ink.dp(14f))
        // 默认颜色框固定在色相滑条正下方，不挤占预设色行。
        val colorY = controlsTop + ink.dp(49f)
        val colorRect = RectF(left, colorY - ink.dp(6f), right, colorY + ink.dp(6f))
        val rainbow = intArrayOf(0xFFFF3030.toInt(), 0xFFFFD430.toInt(), 0xFF55E85A.toInt(),
            0xFF25DDE8.toInt(), 0xFF397BFF.toInt(), 0xFFB34DFF.toInt(), 0xFFFF3030.toInt())
        ink.fill.shader = android.graphics.LinearGradient(colorRect.left, 0f, colorRect.right, 0f,
            rainbow, null, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawRoundRect(colorRect, ink.dp(6f), ink.dp(6f), ink.fill)
        ink.fill.shader = null
        ink.fill.style = android.graphics.Paint.Style.STROKE
        ink.fill.strokeWidth = ink.dp(1f)
        ink.fill.color = palette.text
        canvas.drawRoundRect(colorRect, ink.dp(6f), ink.dp(6f), ink.fill)
        ink.fill.style = android.graphics.Paint.Style.FILL
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(textColor, hsv)
        val colorMarker = left + (right - left) * (hsv[0] / 360f)
        ink.fill.color = android.graphics.Color.WHITE
        canvas.drawCircle(colorMarker, colorY, ink.dp(7f), ink.fill)
        ink.fill.color = textColor
        canvas.drawCircle(colorMarker, colorY, ink.dp(4.5f), ink.fill)
        drawDefaultColorBox(canvas, textColorDefaultBounds(controlsTop), palette.text)

        // 固定预设色保留在默认颜色框下一行。
        val swatchY = controlsTop + ink.dp(68f)
        val swatchRight = right - ink.dp(52f)
        val swatchWidth = minOf(ink.dp(18f), (swatchRight - left).coerceAtLeast(ink.dp(1f)) / TEXT_PRESET_COLORS.size - ink.dp(2f))
        val swatchHeight = ink.dp(12f)
        val swatchStep = minOf(ink.dp(22f), (swatchRight - left).coerceAtLeast(ink.dp(1f)) / TEXT_PRESET_COLORS.size)
        TEXT_PRESET_COLORS.forEachIndexed { index, color ->
            val swatchLeft = left + index * swatchStep
            val bounds = RectF(swatchLeft, swatchY, swatchLeft + swatchWidth, swatchY + swatchHeight)
            ink.fill.color = color
            canvas.drawRoundRect(bounds, ink.dp(3f), ink.dp(3f), ink.fill)
            if (textColor == color) {
                ink.fill.style = android.graphics.Paint.Style.STROKE
                ink.fill.strokeWidth = ink.dp(1.5f)
                ink.fill.color = palette.text
                canvas.drawRoundRect(RectF(bounds).apply { inset(-ink.dp(1.5f), -ink.dp(1.5f)) }, ink.dp(4f), ink.dp(4f), ink.fill)
                ink.fill.style = android.graphics.Paint.Style.FILL
            }
        }

        // 字号与字重改为两行短加减控件，预览横向居中靠右。
        val mid = card.centerX()
        val sizeY = controlsTop + ink.dp(100f)
        val weightY = controlsTop + ink.dp(128f)
        ink.textStart(canvas, "文字大小", 11f, palette.text, left, sizeY + ink.dp(4f), mid - left - ink.dp(40f))
        ink.textStart(canvas, "文字粗细", 11f, palette.text, left, weightY + ink.dp(4f), mid - left - ink.dp(40f))
        fun stepper(y: Float, value: String) {
            val minusX = mid - ink.dp(18f)
            val plusX = mid + ink.dp(18f)
            ink.round(canvas, RectF(minusX - ink.dp(11f), y - ink.dp(10f), minusX + ink.dp(11f), y + ink.dp(10f)), 7f, palette.functionalKey)
            ink.round(canvas, RectF(plusX - ink.dp(11f), y - ink.dp(10f), plusX + ink.dp(11f), y + ink.dp(10f)), 7f, palette.functionalKey)
            ink.text(canvas, "−", 14f, palette.text, minusX, y + ink.dp(4f))
            ink.text(canvas, "+", 14f, palette.text, plusX, y + ink.dp(4f))
            ink.text(canvas, value, 10f, palette.brand, mid + ink.dp(54f), y + ink.dp(4f))
        }
        stepper(sizeY, textSize.toString() + "sp")
        stepper(weightY, weight.label)
        val centeredPreview = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            this.textSize = ink.dp((17f * textSize / 20f).coerceIn(10f, 28f))
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = weight.typeface
            isFakeBoldText = weight.weight >= 600
        }
        canvas.drawText("青简 Aa", right - ink.dp(44f), sizeY + ink.dp(12f), centeredPreview)
        canvas.drawText("青简 Aa", right - ink.dp(44f), weightY + ink.dp(12f), centeredPreview)
        val syncY = controlsTop + ink.dp(151f)
        ink.textStart(canvas, "按键区与候选区同步调节", 11.5f, palette.text,
            card.left + ink.dp(14f), syncY + ink.dp(4f), card.right - ink.dp(70f))
        drawSwitch(canvas, card.right - ink.dp(38f), syncY, syncTextEffectsEnabled())

        val labels = Settings.TextEffectPreset.entries
        val rowTop = targetTop + ink.dp(218f)
        val rowStep = ink.dp(PanelMetrics.CONTROL_ROW_DP)
        val itemGap = ink.dp(PanelMetrics.CONTROL_GAP_DP)
        val itemWidth = (card.width() - ink.dp(24f) - itemGap * 2f) / 3f
        val effectHeader = RectF(card.left + ink.dp(12f), rowTop, card.right - ink.dp(12f), rowTop + ink.dp(34f))
        ink.round(canvas, effectHeader, 9f, palette.functionalKey)
        ink.textStart(canvas, "文字特效", 12f, palette.text, effectHeader.left + ink.dp(10f), effectHeader.centerY() + ink.dp(4f), effectHeader.width() - ink.dp(64f))
        ink.text(canvas, selectedTextPreset.label, 10f, palette.brand, effectHeader.right - ink.dp(28f), effectHeader.centerY() + ink.dp(4f))
        ink.text(canvas, if (textEffectsExpanded) "⌃" else "⌄", 14f, palette.text, effectHeader.right - ink.dp(10f), effectHeader.centerY() + ink.dp(4f))
        if (textEffectsExpanded) {
        labels.forEachIndexed { index, preset ->
            val column = index % 3
            val row = index / 3
            val itemLeft = card.left + ink.dp(12f) + column * (itemWidth + itemGap)
            val itemTop = rowTop + ink.dp(34f) + row * rowStep
            val bounds = RectF(itemLeft, itemTop,
                itemLeft + itemWidth, itemTop + ink.dp(44f))
            val selected = selectedTextPreset == preset
            ink.round(canvas, bounds, 11f, if (selected) palette.functionalKey else palette.surface)
            ink.fill.style = android.graphics.Paint.Style.STROKE
            ink.fill.strokeWidth = ink.dp(if (selected) 1.3f else 0.6f)
            ink.fill.color = if (selected) palette.brand else palette.faint
            canvas.drawRoundRect(bounds, 11f, 11f, ink.fill)
            ink.fill.style = android.graphics.Paint.Style.FILL
            val sample = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.textSize = ink.dp((15f * textSize / 20f).coerceIn(10f, 25f))
                textAlign = android.graphics.Paint.Align.CENTER
                color = textColor
                typeface = weight.typeface
                isFakeBoldText = weight.weight >= 600
            }
            val sampleX = bounds.centerX()
            val sampleY = bounds.top + ink.dp(21f)
            when (preset) {
                Settings.TextEffectPreset.BOLD_DEPTH -> { sample.isFakeBoldText = true; sample.setShadowLayer(1.2f * ink.dp(1f), 0f, ink.dp(1f), 0x66000000) }
                Settings.TextEffectPreset.SOFT_GLOW -> sample.setShadowLayer(ink.dp(3f), 0f, 0f, textColor)
                Settings.TextEffectPreset.SOFT_SHADOW -> sample.setShadowLayer(ink.dp(1.6f), 0f, ink.dp(1.1f), 0x66000000)
                Settings.TextEffectPreset.EMBOSS -> sample.setShadowLayer(ink.dp(1f), 0f, ink.dp(1f), 0x77000000)
                Settings.TextEffectPreset.DOUBLE_OUTLINE -> {
                    sample.style = android.graphics.Paint.Style.STROKE
                    sample.strokeWidth = ink.dp(2.4f)
                    sample.color = if (textLuminance(textColor) > 0.5f) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                }
                Settings.TextEffectPreset.UNDERLINE_ACCENT -> Unit
                Settings.TextEffectPreset.NEON_OUTLINE -> {
                    sample.style = android.graphics.Paint.Style.STROKE
                    sample.strokeWidth = ink.dp(1.8f)
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(textColor, hsv)
                    hsv[0] = (hsv[0] + 155f) % 360f
                    hsv[1] = 0.96f
                    hsv[2] = 1f
                    sample.color = android.graphics.Color.HSVToColor(0xFF, hsv)
                    sample.setShadowLayer(ink.dp(1.9f), 0f, 0f, sample.color)
                }
                Settings.TextEffectPreset.CONTRAST_OUTLINE -> {
                    sample.style = android.graphics.Paint.Style.STROKE
                    sample.strokeWidth = ink.dp(2.1f)
                    sample.color = if (textLuminance(textColor) > 0.5f) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                }
                Settings.TextEffectPreset.SOFT_SHADOW -> {
                    sample.setShadowLayer(ink.dp(1.6f), ink.dp(0.3f), ink.dp(1.1f), 0x55000000)
                }
                Settings.TextEffectPreset.DOUBLE_OUTLINE -> {
                    sample.style = android.graphics.Paint.Style.STROKE
                    sample.strokeWidth = ink.dp(2.2f)
                    sample.color = if (textLuminance(textColor) > 0.5f) android.graphics.Color.BLACK else android.graphics.Color.WHITE
                }
                Settings.TextEffectPreset.UNDERLINE_ACCENT -> Unit
                Settings.TextEffectPreset.EMBOSS -> {
                    sample.setShadowLayer(ink.dp(1f), ink.dp(0.8f), ink.dp(1f), 0x88000000)
                }
                else -> Unit
            }
            canvas.drawText("青简 Aa", sampleX, sampleY, sample)
            if (preset == Settings.TextEffectPreset.NEON_OUTLINE ||
                preset == Settings.TextEffectPreset.CONTRAST_OUTLINE ||
                preset == Settings.TextEffectPreset.DOUBLE_OUTLINE
            ) {
                sample.style = android.graphics.Paint.Style.FILL
                sample.color = textColor
                canvas.drawText("青简 Aa", sampleX, sampleY, sample)
            }
            if (preset == Settings.TextEffectPreset.UNDERLINE_ACCENT) {
                sample.style = android.graphics.Paint.Style.STROKE
                sample.strokeWidth = ink.dp(1.7f)
                sample.color = textColor
                canvas.drawLine(bounds.left + ink.dp(13f), sampleY + ink.dp(5f),
                    bounds.right - ink.dp(13f), sampleY + ink.dp(5f), sample)
            }
            sample.clearShadowLayer()
            sample.shader = null
            ink.text(canvas, preset.label, 10.5f, if (selected) palette.brand else palette.text,
                bounds.centerX(), bounds.bottom - ink.dp(5f), maxWidth = itemWidth - ink.dp(10f))
            if (selected) {
                ink.fill.color = palette.brand
                canvas.drawCircle(bounds.right - ink.dp(8f), bounds.top + ink.dp(8f), ink.dp(3f), ink.fill)
            }
        }
        }
        if (selectedTextTarget == 0) {
        val selectionTop = rowTop + ink.dp(34f) + (if (textEffectsExpanded) ((labels.size + 2) / 3) * rowStep else 0f) + ink.dp(8f)
        ink.textStart(canvas, "候选栏选中效果", 11f, palette.text,
            card.left + ink.dp(14f), selectionTop + ink.dp(13f), card.right - ink.dp(14f))
        CANDIDATE_SELECTION_LABELS.forEachIndexed { index, label ->
            val bounds = candidateSelectionBounds(index, selectionTop)
            val selectionWidth = bounds.width()
            val selected = selectedCandidateSelectionEffect == index
            ink.round(canvas, bounds, 8f, if (selected) palette.functionalKey else palette.surface)
            ink.fill.style = android.graphics.Paint.Style.STROKE
            ink.fill.strokeWidth = ink.dp(if (selected) 1.25f else 0.6f)
            ink.fill.color = if (selected) currentCandidateSelectionColor() else palette.faint
            canvas.drawRoundRect(bounds, ink.dp(8f), ink.dp(8f), ink.fill)
            ink.fill.style = android.graphics.Paint.Style.FILL
            val preview = RectF(bounds.left + ink.dp(8f), bounds.top + ink.dp(4f),
                bounds.right - ink.dp(8f), bounds.top + ink.dp(19f))
            when (index) {
                1 -> {
                    val radius = preview.height() / 2f
                    ink.fill.shader = android.graphics.LinearGradient(
                        preview.left, preview.top, preview.right, preview.bottom * 0.9f,
                        intArrayOf(
                            0xFFFF8A5C.toInt(), 0xFFFF4F8B.toInt(), 0xFFC04CFF.toInt(),
                            0xFF5B6BFF.toInt(), 0xFF1FD8FF.toInt(),
                        ),
                        floatArrayOf(0f, 0.22f, 0.5f, 0.74f, 1f), android.graphics.Shader.TileMode.CLAMP,
                    )
                    canvas.drawRoundRect(preview, radius, radius, ink.fill)
                    ink.fill.shader = android.graphics.LinearGradient(
                        0f, preview.top, 0f, preview.bottom,
                        intArrayOf(0x55FFFFFF, 0x18FFFFFF, 0x00FFFFFF, 0x22000000),
                        floatArrayOf(0f, 0.35f, 0.6f, 1f), android.graphics.Shader.TileMode.CLAMP,
                    )
                    canvas.drawRoundRect(preview, radius, radius, ink.fill)
                    ink.fill.shader = null
                    ink.fill.style = android.graphics.Paint.Style.STROKE
                    ink.fill.strokeWidth = ink.dp(1f)
                    ink.fill.color = 0xAAFFFFFF.toInt()
                    canvas.drawRoundRect(preview, radius, radius, ink.fill)
                    ink.fill.style = android.graphics.Paint.Style.FILL
                }
                2 -> {
                    val radius = preview.height() * 0.24f
                    val accent = currentCandidateSelectionColor()
                    val hsv = FloatArray(3)
                    android.graphics.Color.colorToHSV(accent, hsv)
                    val glow = android.graphics.Color.HSVToColor(0x55, floatArrayOf(hsv[0], 0.72f, 1f))
                    val bright = android.graphics.Color.HSVToColor(0xFF, floatArrayOf(hsv[0], 0.28f, 1f))
                    ink.fill.style = android.graphics.Paint.Style.STROKE
                    ink.fill.strokeWidth = ink.dp(2.2f)
                    ink.fill.color = glow
                    canvas.drawRoundRect(preview, radius, radius, ink.fill)
                    ink.fill.strokeWidth = ink.dp(1.2f)
                    ink.fill.color = bright
                    canvas.drawRoundRect(preview, radius, radius, ink.fill)
                    ink.fill.style = android.graphics.Paint.Style.FILL
                    ink.fill.color = bright
                    canvas.drawCircle(preview.centerX(), preview.top, ink.dp(1.4f), ink.fill)
                    canvas.drawCircle(preview.right, preview.centerY(), ink.dp(1.4f), ink.fill)
                }
                3 -> {
                    val radius = preview.height() * 0.24f
                    ink.fill.style = android.graphics.Paint.Style.STROKE
                    ink.fill.strokeWidth = ink.dp(2.2f)
                    ink.fill.color = currentCandidateSelectionColor()
                    canvas.drawRoundRect(preview, radius, radius, ink.fill)
                    ink.fill.strokeWidth = ink.dp(4f)
                    ink.fill.alpha = 75
                    canvas.drawRoundRect(preview, radius, radius, ink.fill)
                    ink.fill.alpha = 255
                    ink.fill.style = android.graphics.Paint.Style.FILL
                }
                4 -> {
                    val radius = preview.height() * 0.24f
                    ink.fill.style = android.graphics.Paint.Style.STROKE
                    ink.fill.strokeWidth = ink.dp(1.4f)
                    ink.fill.color = currentCandidateSelectionColor()
                    canvas.drawRoundRect(preview, radius, radius, ink.fill)
                    val flowX = preview.left + preview.width() * 0.66f
                    ink.fill.strokeWidth = ink.dp(3f)
                    canvas.drawLine(flowX - ink.dp(4f), preview.top, flowX + ink.dp(4f), preview.top, ink.fill)
                    ink.fill.style = android.graphics.Paint.Style.FILL
                }
                5 -> {
                    ink.fill.color = (currentCandidateSelectionColor() and 0x00FFFFFF) or 0x55303030
                    canvas.drawRoundRect(preview, preview.height() * 0.24f, preview.height() * 0.24f, ink.fill)
                    ink.fill.style = android.graphics.Paint.Style.STROKE
                    ink.fill.strokeWidth = ink.dp(1.2f)
                    ink.fill.color = currentCandidateSelectionColor()
                    canvas.drawRoundRect(preview, preview.height() * 0.24f, preview.height() * 0.24f, ink.fill)
                    ink.fill.style = android.graphics.Paint.Style.FILL
                }
                6 -> {
                    ink.fill.style = android.graphics.Paint.Style.STROKE
                    ink.fill.strokeWidth = ink.dp(1.2f)
                    ink.fill.color = currentCandidateSelectionColor()
                    canvas.drawRoundRect(preview, preview.height() * 0.24f, preview.height() * 0.24f, ink.fill)
                    ink.fill.style = android.graphics.Paint.Style.FILL
                }
                else -> {
                    ink.fill.color = (currentCandidateSelectionColor() and 0x00FFFFFF) or 0x55303030
                    canvas.drawRoundRect(preview, preview.height() / 2f, preview.height() / 2f, ink.fill)
                    ink.fill.style = android.graphics.Paint.Style.STROKE
                    ink.fill.strokeWidth = ink.dp(1f)
                    ink.fill.color = currentCandidateSelectionColor()
                    canvas.drawRoundRect(preview, preview.height() / 2f, preview.height() / 2f, ink.fill)
                    ink.fill.style = android.graphics.Paint.Style.FILL
                }
            }
            ink.text(canvas, label, 8.5f, if (selected) currentCandidateSelectionColor() else palette.text,
                bounds.centerX(), bounds.bottom - ink.dp(5f), maxWidth = selectionWidth - ink.dp(3f))
        }
        val selectionColor = currentCandidateSelectionColor()
        ink.text(canvas, "候选栏选中框颜色", 11f, palette.text,
            card.left + ink.dp(14f) + ink.dp(43f), selectionTop + ink.dp(160f))
        drawDefaultColorBox(canvas, selectionColorDefaultBounds(selectionTop), palette.brand)
        val selectionColorY = selectionTop + ink.dp(199f)
        val selectionColorRect = RectF(left, selectionColorY - ink.dp(6f), right, selectionColorY + ink.dp(6f))
        ink.fill.shader = android.graphics.LinearGradient(selectionColorRect.left, 0f, selectionColorRect.right, 0f,
            rainbow, null, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawRoundRect(selectionColorRect, ink.dp(6f), ink.dp(6f), ink.fill)
        ink.fill.shader = null
        ink.fill.style = android.graphics.Paint.Style.STROKE
        ink.fill.strokeWidth = ink.dp(1f)
        ink.fill.color = palette.text
        canvas.drawRoundRect(selectionColorRect, ink.dp(6f), ink.dp(6f), ink.fill)
        ink.fill.style = android.graphics.Paint.Style.FILL
        val selectionHsv = FloatArray(3)
        android.graphics.Color.colorToHSV(selectionColor, selectionHsv)
        val selectionMarkerX = left + (right - left) * (selectionHsv[0] / 360f)
        ink.fill.color = android.graphics.Color.WHITE
        canvas.drawCircle(selectionMarkerX, selectionColorY, ink.dp(7f), ink.fill)
        ink.fill.color = selectionColor
        canvas.drawCircle(selectionMarkerX, selectionColorY, ink.dp(4.5f), ink.fill)

        // 与字体颜色预设一致：选中框颜色滑条下方提供快速颜色块。
        val selectionSwatchY = selectionTop + ink.dp(232f)
        val selectionSwatchLeft = card.left + ink.dp(14f)
        val selectionSwatchRight = card.right - ink.dp(14f)
        val selectionSwatchStep = (selectionSwatchRight - selectionSwatchLeft) / TEXT_PRESET_COLORS.size
        val selectionSwatchWidth = minOf(ink.dp(18f), selectionSwatchStep - ink.dp(2f))
        TEXT_PRESET_COLORS.forEachIndexed { index, color ->
            val swatchLeft = selectionSwatchLeft + index * selectionSwatchStep
            val bounds = RectF(swatchLeft, selectionSwatchY, swatchLeft + selectionSwatchWidth,
                selectionSwatchY + ink.dp(12f))
            ink.fill.color = color
            canvas.drawRoundRect(bounds, ink.dp(3f), ink.dp(3f), ink.fill)
            if (selectionColor == color) {
                ink.fill.style = android.graphics.Paint.Style.STROKE
                ink.fill.strokeWidth = ink.dp(1.4f)
                ink.fill.color = palette.text
                canvas.drawRoundRect(RectF(bounds).apply { inset(-ink.dp(1f), -ink.dp(1f)) },
                    ink.dp(4f), ink.dp(4f), ink.fill)
                ink.fill.style = android.graphics.Paint.Style.FILL
            }
        }

        // 候选文字入场动画：独立于字形特效，修改后刷新候选栏以立即预览。
        val entryTop = selectionTop + ink.dp(253f)
        ink.textStart(canvas, "候选文字入场效果", 11f, palette.text,
            card.left + ink.dp(14f), entryTop + ink.dp(10f), card.right - ink.dp(14f))
        val entryLabels = listOf("淡入滑入", "上浮淡入", "缩放显现", "左侧滑入", "轻柔缩放", "无效果", "弹簧波浪", "斯坦尼康运镜", "模糊渐变", "逐字翻转", "共享元素过渡")
        val selectedEntry = Settings.preferences(context).getInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, 5).coerceIn(0, 10)
        val entryGap = ink.dp(6f)
        val entryWidth = (card.width() - ink.dp(24f) - entryGap * 2f) / 3f
        entryLabels.forEachIndexed { index, label ->
            val col = index % 3
            val row = index / 3
            val itemLeft = card.left + ink.dp(12f) + col * (entryWidth + entryGap)
            val rowTop = entryTop + ink.dp(18f) + row * ink.dp(30f)
            val bounds = RectF(
                itemLeft,
                rowTop,
                itemLeft + entryWidth,
                rowTop + ink.dp(26f),
            )
            val selected = selectedEntry == index
            ink.round(canvas, bounds, 7f, if (selected) palette.functionalKey else palette.surface)
            ink.fill.style = android.graphics.Paint.Style.STROKE
            ink.fill.strokeWidth = ink.dp(if (selected) 1.2f else 0.5f)
            ink.fill.color = if (selected) palette.brand else palette.faint
            canvas.drawRoundRect(bounds, ink.dp(7f), ink.dp(7f), ink.fill)
            ink.fill.style = android.graphics.Paint.Style.FILL
            ink.text(canvas, label, 8f, if (selected) palette.brand else palette.text,
                bounds.centerX(), bounds.centerY(), maxWidth = entryWidth - ink.dp(2f))
        }
        }
        canvas.restore()
    }

    private val aiPreviewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = ink.dp(10f)
    }

    /** 四种 AI 生成动效的小样；绘制范围限制在各自卡片内部。 */
    private fun drawAiLoadingPreview(canvas: Canvas, bounds: RectF, style: Int, phase: Float) {
        val save = canvas.save()
        canvas.clipRect(bounds)
        val label = "AI正在生成"
        val base = palette.text
        val colors = intArrayOf(0xFF4F8BFF.toInt(), 0xFFB04CFF.toInt(), 0xFFFF5C8A.toInt(), 0xFF4F8BFF.toInt())
        aiPreviewPaint.textSize = ink.dp(10f)
        aiPreviewPaint.style = Paint.Style.FILL
        aiPreviewPaint.shader = null
        val widths = FloatArray(label.length) { aiPreviewPaint.measureText(label, it, it + 1) }
        val total = widths.sum()
        var x = bounds.left + ink.dp(8f)
        val baseline = bounds.centerY() + aiPreviewPaint.textSize * 0.34f
        label.forEachIndexed { index, char ->
            val position = index.toFloat() / (label.length - 1).coerceAtLeast(1)
            val wave = (sin(2.0 * Math.PI * (phase - index * 0.09f)).toFloat() + 1f) / 2f
            aiPreviewPaint.color = when (style) {
                0 -> blendPreviewColor(base, Color.WHITE, (1f - kotlin.math.abs(position - phase) * 5f).coerceIn(0f, 1f))
                1 -> {
                    val p = ((position + phase) % 1f) * (colors.size - 1)
                    val segment = p.toInt().coerceIn(0, colors.size - 2)
                    blendPreviewColor(colors[segment], colors[segment + 1], p - segment)
                }
                else -> base
            }
            aiPreviewPaint.alpha = when (style) {
                2 -> (90 + 165 * wave).toInt()
                3 -> (180 + 75 * (0.5f + 0.5f * sin(phase * Math.PI * 2.0))).toInt()
                else -> 255
            }
            canvas.drawText(char.toString(), x, baseline - if (style == 2) ink.dp(2f) * wave else 0f, aiPreviewPaint)
            x += widths[index]
        }
        if (style == 3) {
            val radius = ink.dp(2f)
            val dotStart = (bounds.left + ink.dp(8f) + total + ink.dp(7f)).coerceAtMost(bounds.right - ink.dp(25f))
            repeat(3) { index ->
                val bounce = maxOf(0f, sin(2.0 * Math.PI * (phase - index * 0.16f)).toFloat())
                aiPreviewPaint.color = base
                aiPreviewPaint.alpha = (90 + 165 * bounce).toInt()
                canvas.drawCircle(dotStart + index * ink.dp(8f), bounds.centerY() - ink.dp(3f) * bounce, radius, aiPreviewPaint)
            }
        }
        aiPreviewPaint.alpha = 255
        canvas.restoreToCount(save)
    }

    private fun blendPreviewColor(from: Int, to: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(from) + (Color.red(to) - Color.red(from)) * t).toInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * t).toInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t).toInt(),
        )
    }

    /** 仅保留与 AiGeneratingView 对应的四种生成状态。 */
    private fun drawAiLoadingEffectSettings(canvas: Canvas) {
        val labels = listOf("流光扫字", "渐变流动", "逐字波浪", "呼吸文字 + 三点弹跳")
        val descriptions = listOf("高光带从文字左侧扫向右侧", "蓝紫粉渐变连续无缝流动",
            "字符依次起伏并明暗变化", "文字呼吸，三个光点依次弹跳")
        ink.textStart(canvas, "AI 一键生成期间显示；颜色随键盘主题文字色调整", 11f, palette.gloss,
            card.left + ink.dp(14f), card.top + ink.dp(24f), card.right - ink.dp(12f))
        val rowTop = card.top + ink.dp(38f)
        val rowStep = ink.dp(76f)
        val gapX = ink.dp(8f)
        val itemHeight = ink.dp(68f)
        val itemWidth = (card.width() - ink.dp(20f) - gapX) / 2f
        val viewportBottom = card.bottom - ink.dp(6f)
        effectScroll.max = (2 * rowStep - (viewportBottom - rowTop)).coerceAtLeast(0f)
        canvas.save()
        canvas.clipRect(card.left, rowTop, card.right, viewportBottom)
        canvas.translate(0f, -effectScroll.offset)
        labels.forEachIndexed { index, label ->
            val column = index % 2
            val row = index / 2
            val left = card.left + ink.dp(10f) + column * (itemWidth + gapX)
            val top = rowTop + row * rowStep
            val bounds = RectF(left, top, left + itemWidth, top + itemHeight)
            val selected = selectedAiLoadingStyle == index
            ink.round(canvas, bounds, 10f, if (selected) palette.functionalKey else palette.surface)
            ink.fill.style = Paint.Style.STROKE
            ink.fill.strokeWidth = ink.dp(if (selected) 1.3f else 0.65f)
            ink.fill.color = if (selected) palette.brand else palette.faint
            canvas.drawRoundRect(bounds, ink.dp(10f), ink.dp(10f), ink.fill)
            ink.fill.style = Paint.Style.FILL
            val preview = RectF(bounds.left + ink.dp(7f), bounds.top + ink.dp(5f),
                bounds.right - ink.dp(7f), bounds.top + ink.dp(32f))
            drawAiLoadingPreview(canvas, preview, index, (SystemClock.uptimeMillis() % 1800L) / 1800f)
            ink.textStart(canvas, label, 10.5f, if (selected) palette.brand else palette.text,
                bounds.left + ink.dp(7f), bounds.top + ink.dp(46f), bounds.right - ink.dp(5f))
            ink.textStart(canvas, descriptions[index], 8.5f, palette.gloss,
                bounds.left + ink.dp(7f), bounds.top + ink.dp(59f), bounds.right - ink.dp(5f))
            if (selected) {
                ink.fill.color = palette.brand
                canvas.drawCircle(bounds.right - ink.dp(7f), bounds.top + ink.dp(7f), ink.dp(2.4f), ink.fill)
            }
        }
        canvas.restore()
        if (aiLoadingEffectPage && isAttachedToWindow && windowVisibility == VISIBLE) postInvalidateDelayed(40L)
    }

    private fun toolbarIconEffectsActive(): Boolean {
        val prefs = Settings.preferences(context)
        return prefs.getInt(Settings.KEY_TOOLBAR_ICON_SATURATION, 100) != 100 ||
            prefs.getInt(Settings.KEY_TOOLBAR_ICON_BRIGHTNESS, 100) != 100 ||
            prefs.getInt(Settings.KEY_TOOLBAR_ICON_SIZE, 100) != 100 ||
            prefs.getInt(Settings.KEY_TOOLBAR_ICON_GLOW, 100) != 100
    }

    private fun toolbarIconRange(index: Int): IntRange = when (index) {
        0 -> 0..200
        1 -> 40..160
        2 -> 70..130
        else -> 0..200
    }

    private fun toolbarIconValue(index: Int): Int {
        val prefs = Settings.preferences(context)
        return when (index) {
            0 -> prefs.getInt(Settings.KEY_TOOLBAR_ICON_SATURATION, 100).coerceIn(0, 200)
            1 -> prefs.getInt(Settings.KEY_TOOLBAR_ICON_BRIGHTNESS, 100).coerceIn(40, 160)
            2 -> prefs.getInt(Settings.KEY_TOOLBAR_ICON_SIZE, 100).coerceIn(70, 130)
            else -> prefs.getInt(Settings.KEY_TOOLBAR_ICON_GLOW, 100).coerceIn(0, 200)
        }
    }

    private fun setToolbarIconValue(index: Int, rawValue: Int) {
        val range = toolbarIconRange(index)
        val value = rawValue.coerceIn(range.first, range.last)
        if (value == toolbarIconValue(index)) return
        val key = when (index) {
            0 -> Settings.KEY_TOOLBAR_ICON_SATURATION
            1 -> Settings.KEY_TOOLBAR_ICON_BRIGHTNESS
            2 -> Settings.KEY_TOOLBAR_ICON_SIZE
            else -> Settings.KEY_TOOLBAR_ICON_GLOW
        }
        Settings.preferences(context).edit().putInt(key, value).apply()
        actions.refreshTextEffects()
        invalidate()
    }

    private fun updateToolbarIconSlider(x: Float, index: Int) {
        val left = card.left + ink.dp(18f)
        val right = card.right - ink.dp(18f)
        val fraction = ((x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val range = toolbarIconRange(index)
        setToolbarIconValue(index, (range.first + fraction * (range.last - range.first)).roundToInt())
    }

    private fun drawToolbarIconEffects(canvas: Canvas) {
        ink.textStart(canvas, "调整后立即应用；图标栏和动态彩色图标同步生效", 11f, palette.gloss,
            card.left + ink.dp(14f), card.top + ink.dp(25f), card.right - ink.dp(12f))
        val labels = listOf("图标饱和度", "图标亮度", "图标大小", "图标柔和光晕")
        val rowTop = card.top + ink.dp(42f)
        val rowStep = ink.dp(54f)
        val viewportBottom = card.bottom - ink.dp(8f)
        effectScroll.max = (labels.size * rowStep - (viewportBottom - rowTop)).coerceAtLeast(0f)
        canvas.save()
        canvas.clipRect(card.left, rowTop, card.right, viewportBottom)
        canvas.translate(0f, -effectScroll.offset)
        labels.forEachIndexed { index, label ->
            val top = rowTop + index * rowStep
            val range = toolbarIconRange(index)
            val value = toolbarIconValue(index)
            val left = card.left + ink.dp(18f)
            val right = card.right - ink.dp(18f)
            val trackY = top + ink.dp(39f)
            ink.textStart(canvas, label, 12f, palette.text, left, top + ink.dp(16f), right - ink.dp(54f))
            ink.text(canvas, "${value}%", 11f, palette.brand, right - ink.dp(2f), top + ink.dp(16f))
            val fraction = (value - range.first).toFloat() / (range.last - range.first).coerceAtLeast(1)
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

    private fun drawFeatures(canvas: Canvas) {
        val top = card.top + ink.dp(8f)
        features.forEachIndexed { i, feature ->
            val cx = card.left + cellWidth() * (i % columns + 0.5f)
            val cy = top + cellHeight() * (i / columns + 0.5f)
            val color = if (feature.on) palette.brand else palette.text
            ink.icon(canvas, feature.icon, cx, cy - ink.dp(12f), 30f, color)
            if (feature.on) drawBadge(canvas, cx + ink.dp(18f), cy - ink.dp(26f))
            val label = if (feature.on) palette.brand else palette.gloss
            ink.text(canvas, feature.label, 13f, label, cx, cy + ink.dp(20f), maxWidth = cellWidth() - ink.dp(4f))
        }
    }

    private fun drawBadge(canvas: Canvas, cx: Float, cy: Float) {
        ink.fill.color = palette.brand
        canvas.drawCircle(cx, cy, ink.dp(7.5f), ink.fill)
        ink.icon(canvas, Icon.CHECK, cx, cy, 13f, palette.onBrand)
    }

    private fun rowHeight() = ink.dp(64f)

    private fun drawToggles(canvas: Canvas) {
        val row = rowHeight()
        toggleScroll.max = (toggles.size * row - card.height()).coerceAtLeast(0f)
        canvas.save()
        canvas.clipRect(card)
        canvas.translate(0f, -toggleScroll.offset)
        toggles.forEachIndexed { i, toggle ->
            val top = card.top + row * i
            val cy = top + row / 2
            val left = card.left + ink.dp(16f)
            val textRight = card.right - ink.dp(82f)
            if (toggle.note.isEmpty()) {
                ink.textStart(canvas, toggle.label, 14f, palette.text, left, cy + ink.dp(1f), textRight)
            } else {
                ink.textStart(canvas, toggle.label, 14f, palette.text, left, cy - ink.dp(7f), textRight)
                ink.textStart(canvas, toggle.note, 10f, palette.gloss, left, cy + ink.dp(13f), textRight)
            }
            drawSwitch(canvas, card.right - ink.dp(42f), cy, toggle.on)
            if (i > 0) ink.line(canvas, left, top, card.right - ink.dp(16f), top, palette.faint)
        }
        canvas.restore()
    }

    private fun drawLeft(canvas: Canvas, value: String, sp: Float, color: Int, left: Float, cy: Float) {
        val width = ink.measure(value, sp)
        ink.text(canvas, value, sp, color, left + width / 2, cy)
    }

    private fun drawSwitch(canvas: Canvas, cx: Float, cy: Float, on: Boolean) {
        knob.set(cx - ink.dp(22f), cy - ink.dp(13f), cx + ink.dp(22f), cy + ink.dp(13f))
        ink.round(canvas, knob, 13f, if (on) palette.brand else palette.functionalKey)
        val kx = if (on) cx + ink.dp(9f) else cx - ink.dp(9f)
        ink.fill.color = palette.surface
        canvas.drawCircle(kx, cy, ink.dp(10f), ink.fill)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (toolbarIconEffectsPage && tabs.selected == 0) {
            val rowTop = card.top + ink.dp(42f)
            val rowStep = ink.dp(54f)
            if (adjustingToolbarIconSlider >= 0) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE -> updateToolbarIconSlider(event.x, adjustingToolbarIconSlider)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        updateToolbarIconSlider(event.x, adjustingToolbarIconSlider)
                        adjustingToolbarIconSlider = -1
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                return true
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN && card.contains(event.x, event.y)) {
                val contentY = event.y + effectScroll.offset
                val index = ((contentY - rowTop) / rowStep).toInt()
                val trackY = rowTop + index * rowStep + ink.dp(39f)
                if (index in 0..3 && kotlin.math.abs(contentY - trackY) <= ink.dp(18f)) {
                    adjustingToolbarIconSlider = index
                    parent?.requestDisallowInterceptTouchEvent(true)
                    updateToolbarIconSlider(event.x, index)
                    return true
                }
            }
        }
        if (textEffectPage && tabs.selected == 0) {
            val targetTop = card.top + ink.dp(8f + 28f)
            val rowTopForRgb = targetTop + ink.dp(218f)
            val selectionTopForRgb = rowTopForRgb +
                ((Settings.TextEffectPreset.entries.size + 2) / 3) * ink.dp(52f) + ink.dp(8f)
            val rgbY = selectionTopForRgb + ink.dp(199f) - effectScroll.offset
            val rgbHit = RectF(card.left + ink.dp(8f), rgbY - ink.dp(18f),
                card.right - ink.dp(8f), rgbY + ink.dp(18f))
            if (selectedTextTarget == 0 && event.actionMasked == MotionEvent.ACTION_DOWN && card.contains(event.x, event.y) &&
                rgbHit.contains(event.x, event.y)) {
                adjustingTextSlider = 3
                parent?.requestDisallowInterceptTouchEvent(true)
                updateTextSlider(event.x, 3)
                return true
            }
            val controlsTop = targetTop + ink.dp(48f)
            val contentY = event.y + effectScroll.offset
            val slider = when {
                contentY in (controlsTop + ink.dp(34f))..(controlsTop + ink.dp(62f)) -> 0
                contentY in (controlsTop + ink.dp(104f))..(controlsTop + ink.dp(132f)) ->
                    if (event.x < card.centerX()) 1 else 2
                else -> {
                    val rowTop = targetTop + ink.dp(218f)
                    val selectionTop = rowTop + ((Settings.TextEffectPreset.entries.size + 2) / 3) * ink.dp(52f) + ink.dp(8f)
                    if (selectedTextTarget == 0 && contentY in (selectionTop + ink.dp(104f))..(selectionTop + ink.dp(136f))) 3 else -1
                }
            }
            val sliderTrackY = when (slider) {
                0 -> controlsTop + ink.dp(49f)
                1, 2 -> controlsTop + ink.dp(118f)
                3 -> targetTop + ink.dp(218f) + ((Settings.TextEffectPreset.entries.size + 2) / 3) * ink.dp(52f) + ink.dp(207f)
                else -> -1f
            }
            val trackLeft = when (slider) {
                1 -> card.left + ink.dp(18f)
                2 -> card.centerX() + ink.dp(8f)
                else -> card.left + ink.dp(14f)
            }
            val trackRight = when (slider) {
                1 -> card.centerX() - ink.dp(8f)
                2 -> card.right - ink.dp(18f)
                else -> card.right - ink.dp(14f)
            }
            val nearTrack = slider >= 0 &&
                kotlin.math.abs(event.y - (sliderTrackY - effectScroll.offset)) <= ink.dp(20f) &&
                event.x in (trackLeft - ink.dp(16f))..(trackRight + ink.dp(16f))
            if (event.actionMasked == MotionEvent.ACTION_DOWN && card.contains(event.x, event.y) && nearTrack) {
                adjustingTextSlider = slider
                parent?.requestDisallowInterceptTouchEvent(true)
                updateTextSlider(event.x, slider)
                return true
            }
            if (adjustingTextSlider >= 0) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE -> updateTextSlider(event.x, adjustingTextSlider)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        updateTextSlider(event.x, adjustingTextSlider)
                        adjustingTextSlider = -1
                        parent?.requestDisallowInterceptTouchEvent(false)
                        // 只结束本次拖动；文字样式已在每个 MOVE 中原位应用，保留当前页面和焦点。
                    }
                }
                return true
            }
        }
        if (voiceEffectPage && tabs.selected == 0) {
            val rows = (VoicePanel.ANIMATION_STYLE_LABELS.size + 2) / 3
            val rowTop = card.top + ink.dp(8f + 76f)
            val gridBottom = rowTop + rows * ink.dp(82f)
            val sliderY = gridBottom + ink.dp(10f + 112f) - effectScroll.offset
            val sliderTop = sliderY - ink.dp(16f)
            if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                card.contains(event.x, event.y) && event.y >= sliderTop && event.y <= sliderY + ink.dp(16f)
            ) {
                adjustingVoiceGlass = true
                updateVoiceGlassStrength(event.x)
                return true
            }
            if (adjustingVoiceGlass) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE -> updateVoiceGlassStrength(event.x)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        updateVoiceGlassStrength(event.x)
                        adjustingVoiceGlass = false
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun isTextEffectOptionHit(x: Float, y: Float): Boolean {
        if (!card.contains(x, y) || selectedTextTarget != 0) return false
        val targetTop = card.top + ink.dp(8f + 28f)
        val rowTop = targetTop + ink.dp(218f)
        val rowStep = ink.dp(52f)
        val selectionTop = rowTop + ((Settings.TextEffectPreset.entries.size + 2) / 3) * rowStep + ink.dp(8f)
        val contentY = y + effectScroll.offset
        val selectionHit = contentY in (selectionTop + ink.dp(18f))..(selectionTop + ink.dp(170f))
        val entryTop = selectionTop + ink.dp(253f)
        val entryHit = contentY in (entryTop + ink.dp(14f))..(entryTop + ink.dp(140f))
        return x in (card.left + ink.dp(10f))..(card.right - ink.dp(10f)) && (selectionHit || entryHit)
    }

    private fun updateTextSlider(x: Float, slider: Int) {
        val (left, right) = when (slider) {
            1 -> (card.left + ink.dp(18f)) to (card.centerX() - ink.dp(8f))
            2 -> (card.centerX() + ink.dp(8f)) to (card.right - ink.dp(18f))
            else -> (card.left + ink.dp(14f)) to (card.right - ink.dp(14f))
        }
        val fraction = ((x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
        when (slider) {
            0 -> {
                val color = android.graphics.Color.HSVToColor(floatArrayOf(fraction * 360f, 0.86f, 1f))
                setTextInt(textColorKey(), color)
            }
            1 -> setTextInt(textSizeKey(), (1 + fraction * 49f).roundToInt().coerceIn(1, 50))
            2 -> {
                val index = (fraction * (Settings.FontWeight.entries.size - 1)).roundToInt()
                setTextChoice(textWeightKey(), Settings.FontWeight.entries[index].name)
            }
            3 -> Settings.preferences(context).edit().putInt(
                Settings.KEY_CANDIDATE_SELECTION_COLOR,
                android.graphics.Color.HSVToColor(floatArrayOf(fraction * 360f, 1f, 1f)),
            ).apply()
        }
        actions.refreshTextEffects()
        invalidate()
    }

    private fun updateCandidateFontSize(x: Float) {
        val left = card.left + ink.dp(18f)
        val right = card.right - ink.dp(18f)
        val fraction = ((x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val value = (1 + fraction * 49f).roundToInt().coerceIn(1, 50)
        if (value == selectedCandidateFontSize) return
        selectedCandidateFontSize = value
        actions.setIntChoice(Settings.KEY_CANDIDATE_FONT_SIZE, value)
        invalidate()
    }

    private fun updateVoiceGlassStrength(x: Float) {
        val left = card.left + ink.dp(18f)
        val right = card.right - ink.dp(18f)
        val fraction = ((x - left) / (right - left).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val value = (1 + fraction * 49f).roundToInt().coerceIn(1, 50)
        if (value == voiceGlassStrength) return
        voiceGlassStrength = value
        context.getSharedPreferences("voice", Context.MODE_PRIVATE).edit()
            .putInt(VoicePanel.PREF_GLASS_STRENGTH, value).apply()
        invalidate()
    }

    override fun onTap(x: Float, y: Float) {
        when {
            (voiceEffectPage || textEffectPage || aiLoadingEffectPage || toolbarIconEffectsPage) &&
                y < headerHeight && x < ink.dp(48f) -> onBack()
            isRightIcon(x, y) -> actions.openSettings()
            y < headerHeight -> if (!voiceEffectPage && !textEffectPage && !aiLoadingEffectPage && !toolbarIconEffectsPage) tabs.indexAt(x)?.let {
                tabs.selected = it
                lastTab = it
                if (it == 1) toggleScroll.reset()
                voiceEffectPage = false
            }

            !card.contains(x, y) -> Unit
            tabs.selected == 0 && toolbarIconEffectsPage -> Unit
            tabs.selected == 0 && aiLoadingEffectPage -> {
                val rowTop = card.top + ink.dp(38f)
                val rowStep = ink.dp(76f)
                val gapX = ink.dp(8f)
                val itemWidth = (card.width() - ink.dp(20f) - gapX) / 2f
                if (y >= rowTop - effectScroll.offset) {
                    val row = ((y + effectScroll.offset - rowTop) / rowStep).toInt()
                    val col = if (x < card.left + ink.dp(10f) + itemWidth) 0 else 1
                    val index = row * 2 + col
                    if (index in 0 until 4) {
                        selectedAiLoadingStyle = index
                        Settings.preferences(context).edit()
                            .putInt(Settings.KEY_AI_LOADING_EFFECT, index).apply()
                        invalidate()
                    }
                }
            }
            tabs.selected == 0 && textEffectPage -> {
                val contentY = y + effectScroll.offset
                val targetTop = card.top + ink.dp(8f + 28f)
                if (contentY in targetTop..(targetTop + ink.dp(36f))) {
                    selectedTextTarget = if (x < card.centerX()) 0 else 1
                    selectedTextPreset = Settings.TextEffectPreset.of(Settings.preferences(context).getString(
                        if (selectedTextTarget == 0) Settings.KEY_CANDIDATE_TEXT_PRESET else Settings.KEY_KEYBOARD_TEXT_PRESET, null))
                    selectedCandidateFontSize = Settings.preferences(context).getInt(Settings.KEY_CANDIDATE_FONT_SIZE, 20).coerceIn(1, 50)
                    effectScroll.reset()
                    invalidate()
                    return
                }
                val controlsTop = targetTop + ink.dp(48f)
                val restoreThemeRect = textColorDefaultBounds(controlsTop)
                if (restoreThemeRect.contains(x, contentY)) {
                    // 写入 0 表示不保存自定义色，绘制与输入时自动跟随当前主题色。
                    setTextInt(textColorKey(), 0)
                    actions.refreshTextEffects()
                    if (selectedTextTarget == 0) Settings.preferences(context).edit()
                        .putInt(Settings.KEY_CANDIDATE_SELECTION_COLOR, 0).apply()
                    invalidate()
                    return
                }
                val swatchY = controlsTop + ink.dp(68f)
                if (contentY in (swatchY - ink.dp(3f))..(swatchY + ink.dp(17f))) {
                    val swatchLeft = card.left + ink.dp(14f)
                    val swatchRight = card.right - ink.dp(14f) - ink.dp(52f)
                    val swatchStep = minOf(ink.dp(22f), (swatchRight - swatchLeft).coerceAtLeast(ink.dp(1f)) / TEXT_PRESET_COLORS.size)
                    val index = ((x - swatchLeft) / swatchStep.coerceAtLeast(1f)).toInt()
                    if (index in TEXT_PRESET_COLORS.indices) {
                        setTextInt(textColorKey(), TEXT_PRESET_COLORS[index])
                        actions.refreshTextEffects()
                        invalidate()
                    }
                    return
                }
                val colorSlider = contentY in (controlsTop + ink.dp(34f))..(controlsTop + ink.dp(62f))
                if (colorSlider) {
                    updateTextSlider(x, 0)
                    return
                }
                val sizeY = controlsTop + ink.dp(100f)
                val weightY = controlsTop + ink.dp(128f)
                if (contentY in (sizeY - ink.dp(12f))..(sizeY + ink.dp(12f))) {
                    val delta = if (x >= card.centerX()) 1 else -1
                    val value = (currentTextSize() + delta).coerceIn(1, 50)
                    setTextInt(textSizeKey(), value)
                    actions.refreshTextEffects()
                    invalidate()
                    return
                }
                if (contentY in (weightY - ink.dp(12f))..(weightY + ink.dp(12f))) {
                    val entries = Settings.FontWeight.entries
                    val current = entries.indexOf(currentTextWeight()).coerceAtLeast(0)
                    val next = (current + if (x >= card.centerX()) 1 else -1).coerceIn(0, entries.lastIndex)
                    setTextChoice(textWeightKey(), entries[next].name)
                    actions.refreshTextEffects()
                    invalidate()
                    return
                }
                val syncY = controlsTop + ink.dp(151f)
                if (contentY in (syncY - ink.dp(16f))..(syncY + ink.dp(16f))) {
                    val enable = !syncTextEffectsEnabled()
                    Settings.preferences(context).edit().putBoolean("text_effect_sync_targets", enable).apply()
                    if (enable) {
                        val sourceKeys = listOf(textColorKey(), textSizeKey(), textWeightKey(),
                            if (selectedTextTarget == 0) Settings.KEY_CANDIDATE_TEXT_PRESET else Settings.KEY_KEYBOARD_TEXT_PRESET)
                        sourceKeys.forEach { key ->
                            val paired = pairedTextKey(key) ?: return@forEach
                            when (key) {
                                Settings.KEY_CANDIDATE_TEXT_COLOR, Settings.KEY_KEYBOARD_TEXT_COLOR,
                                Settings.KEY_CANDIDATE_FONT_SIZE, Settings.KEY_KEY_FONT_SIZE ->
                                    Settings.preferences(context).edit()
                                        .putInt(paired, Settings.preferences(context).getInt(key, 20)).apply()
                                else -> Settings.preferences(context).edit().putString(
                                    paired,
                                    Settings.preferences(context).getString(key, null)
                                        ?: if (key.contains("PRESET")) Settings.TextEffectPreset.STANDARD.name else Settings.FontWeight.NORMAL.name,
                                ).apply()
                            }
                        }
                    }
                    actions.refreshTextEffects()
                    invalidate()
                    return
                }
                val rowTop = targetTop + ink.dp(218f)
                if (contentY in rowTop..(rowTop + ink.dp(34f))) {
                    textEffectsExpanded = !textEffectsExpanded
                    invalidate()
                    return
                }
                if (!textEffectsExpanded) return
                val rowStep = ink.dp(52f)
                val row = ((contentY - rowTop) / rowStep).toInt()
                val gridGap = ink.dp(8f)
                val gridWidth = (card.width() - ink.dp(24f) - gridGap * 2f) / 3f
                val column = ((x - (card.left + ink.dp(12f))) / (gridWidth + gridGap)).toInt()
                val index = row * 3 + column
                val preset = Settings.TextEffectPreset.entries.getOrNull(index)
                if (preset != null && row >= 0 && column in 0..2 && contentY >= rowTop &&
                    contentY < rowTop + ((Settings.TextEffectPreset.entries.size + 2) / 3) * rowStep &&
                    x in (card.left + ink.dp(12f))..(card.right - ink.dp(12f))) {
                    selectedTextPreset = preset
                    setTextChoice(if (selectedTextTarget == 0) Settings.KEY_CANDIDATE_TEXT_PRESET else Settings.KEY_KEYBOARD_TEXT_PRESET, preset.name)
                    // 候选栏与键盘样式引擎原位接收新预设，不重建输入视图。
                    actions.refreshTextEffects()
                    invalidate()
                    return
                }
                if (selectedTextTarget == 0) {
                val selectionTop = rowTop + ((Settings.TextEffectPreset.entries.size + 2) / 3) * rowStep + ink.dp(8f)
                if (contentY in (selectionTop + ink.dp(18f))..(selectionTop + ink.dp(152f)) &&
                    x in (card.left + ink.dp(10f))..(card.right - ink.dp(10f))) {
                    val index = CANDIDATE_SELECTION_LABELS.indices.firstOrNull {
                        candidateSelectionBounds(it, selectionTop).contains(x, contentY)
                    } ?: -1
                    if (index in CANDIDATE_SELECTION_LABELS.indices) {
                        selectedCandidateSelectionEffect = index
                        Settings.preferences(context).edit()
                            .putInt(Settings.KEY_CANDIDATE_SELECTION_STYLE, index).apply()
                        actions.refreshTextEffects()
                        invalidate()
                    }
                    return
                }
                val selectionRestoreRect = selectionColorDefaultBounds(selectionTop)
                if (selectionRestoreRect.contains(x, contentY)) {
                    Settings.preferences(context).edit()
                        .putInt(Settings.KEY_CANDIDATE_SELECTION_COLOR, 0).apply()
                    actions.refreshTextEffects()
                    // 恢复主题色只更新本页预览，不重建输入视图，焦点留在文字效果页。
                    invalidate()
                    return
                }
                // 选中框 RGB 色带既支持拖动，也支持单击定位；单击必须在本面板内消费，
                // 不能落入 PanelView 的默认点击/返回处理。
                val selectionColorY = selectionTop + ink.dp(199f)
                val selectionColorRect = RectF(
                    card.left + ink.dp(14f), selectionColorY - ink.dp(16f),
                    card.right - ink.dp(14f), selectionColorY + ink.dp(16f),
                )
                if (selectionColorRect.contains(x, contentY)) {
                    updateTextSlider(x, 3)
                    invalidate()
                    return
                }
                val selectionSwatchY = selectionTop + ink.dp(232f)
                if (contentY in selectionSwatchY..(selectionSwatchY + ink.dp(15f))) {
                    val swatchLeft = card.left + ink.dp(14f)
                    val swatchStep = (card.width() - ink.dp(28f)) / TEXT_PRESET_COLORS.size
                    val index = ((x - swatchLeft) / swatchStep.coerceAtLeast(1f)).toInt()
                    if (index in TEXT_PRESET_COLORS.indices) {
                        Settings.preferences(context).edit()
                            .putInt(Settings.KEY_CANDIDATE_SELECTION_COLOR, TEXT_PRESET_COLORS[index]).apply()
                        actions.refreshTextEffects()
                        invalidate()
                    }
                    return
                }
                val entryTop = selectionTop + ink.dp(253f)
                if (contentY in (entryTop + ink.dp(14f))..(entryTop + ink.dp(140f))) {
                    val gap = ink.dp(6f)
                    val width = (card.width() - ink.dp(24f) - gap * 2f) / 3f
                    val col = ((x - (card.left + ink.dp(12f))) / (width + gap)).toInt()
                    val row = ((contentY - (entryTop + ink.dp(18f))) / ink.dp(30f)).toInt()
                    val index = row * 3 + col
                    if (col in 0..2 && row in 0..3 && index in 0..10) {
                        Settings.preferences(context).edit()
                            .putInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, index).apply()
                        actions.refreshTextEffects()
                        invalidate()
                    }
                    return
                }
            }
                }
            tabs.selected == 0 && voiceEffectPage -> {
                val modeY = card.top + ink.dp(8f + 49f)
                if (y in (modeY - ink.dp(17f))..(modeY + ink.dp(17f))) {
                    compactVoiceMode = !compactVoiceMode
                    context.getSharedPreferences("voice", Context.MODE_PRIVATE).edit()
                        .putBoolean(VoicePanel.PREF_CANDIDATE_MODE, compactVoiceMode).apply()
                    invalidate()
                    return
                }
                val contentY = y + effectScroll.offset
                val rowTop = card.top + ink.dp(8f + 76f)
                val columns = 3
                val rows = (VoicePanel.ANIMATION_STYLE_LABELS.size + columns - 1) / columns
                val rowStep = ink.dp(82f)
                val gapX = ink.dp(8f)
                val itemWidth = (card.width() - ink.dp(24f) - gapX * 2f) / columns
                val gridBottom = rowTop + rows * rowStep
                if (contentY >= rowTop && contentY < gridBottom &&
                    x in (card.left + ink.dp(12f))..(card.right - ink.dp(12f))
                ) {
                    val row = ((contentY - rowTop) / rowStep).toInt()
                    val column = ((x - (card.left + ink.dp(12f))) / (itemWidth + gapX)).toInt()
                    val index = row * columns + column
                    if (column in 0 until columns && index in VoicePanel.ANIMATION_STYLE_LABELS.indices) {
                        selectedVoiceStyle = when {
                            selectedVoiceStyle == VoicePanel.ANIMATION_DISABLED ->
                                if (index == VoicePanel.ANIMATION_RANDOM_INDEX) -1 else index
                            (index == VoicePanel.ANIMATION_RANDOM_INDEX && selectedVoiceStyle == -1) ||
                                (index == selectedVoiceStyle) -> VoicePanel.ANIMATION_DISABLED
                            index == VoicePanel.ANIMATION_RANDOM_INDEX -> -1
                            else -> index
                        }
                        context.getSharedPreferences("voice", Context.MODE_PRIVATE).edit()
                            .putInt(VoicePanel.PREF_STYLE, selectedVoiceStyle).apply()
                        invalidate()
                    }
                    return
                }
                val gradientTop = gridBottom + ink.dp(10f)
                val swatchTop = gradientTop + ink.dp(17f)
                val swatchGap = ink.dp(4f)
                val swatchWidth = (card.width() - ink.dp(24f) - swatchGap * 5f) / 6f
                if (contentY in swatchTop..(swatchTop + ink.dp(64f))) {
                    val row = ((contentY - swatchTop) / ink.dp(32f)).toInt()
                    val column = ((x - (card.left + ink.dp(12f))) / (swatchWidth + swatchGap)).toInt()
                    val index = row * 6 + column
                    if (row in 0..1 && column in 0..5 && index in 0..11) {
                        selectedVoiceSpectrumGradient = index
                        context.getSharedPreferences("voice", Context.MODE_PRIVATE).edit()
                            .putInt(VoicePanel.PREF_SPECTRUM_GRADIENT, index).apply()
                        invalidate()
                    }
                    return
                }
            }
            tabs.selected == 0 -> {
                val row = ((y - card.top - ink.dp(8f)) / cellHeight()).toInt()
                val column = ((x - card.left) / cellWidth()).toInt()
                features.getOrNull(row * columns + column)?.run?.invoke(actions)
            }

            else -> toggles.getOrNull(((y - card.top + toggleScroll.offset) / rowHeight()).toInt())?.let {
                actions.setToggle(it.key, !it.on)
                // 浮动候选框开关会改变悬浮窗创建/销毁状态；重建并恢复当前功能面板。
                // 其他既有开关沿用原来的原位刷新路径。
                if (it.key == Settings.KEY_FLOATING_CANDIDATES) actions.refreshKeyboardSettings()
                else actions.refreshTextEffects()
            }
        }
    }

    override fun onBack() {
        // 键盘设置刷新会重建面板并先通知旧面板返回；若有待恢复标记，此次返回仅让位给新实例。
        if (restoreTextEffectPage) restoreTextEffectPage = false
        if (voiceEffectPage || textEffectPage || aiLoadingEffectPage || toolbarIconEffectsPage) {
            val leavingTextEffects = textEffectPage
            voiceEffectPage = false
            textEffectPage = false
            aiLoadingEffectPage = false
            toolbarIconEffectsPage = false
            adjustingToolbarIconSlider = -1
            if (leavingTextEffects) {
                restoreTextEffectPage = false
                effectScroll.reset()
                // 原位刷新文字绘制设置，不关闭或重建当前功能面板。
                actions.refreshTextEffects()
            }
            invalidate()
        } else {
            super.onBack()
        }
    }

    private companion object {
        /** 文字颜色滑块下方的固定预设色。 */
        val CANDIDATE_SELECTION_LABELS = listOf("弹性胶囊", "渐变玻璃胶囊", "四点流光霓虹", "霓虹描边", "边缘流彩", "实心强调", "简洁边框")
        val TEXT_PRESET_COLORS = intArrayOf(
            0xFFD4042D.toInt(), 0xFF9D1F2F.toInt(), 0xFFEB6127.toInt(),
            0xFFDB7A0E.toInt(), 0xFF5A92E5.toInt(), 0xFF5E8034.toInt(),
            0xFF6FBA2C.toInt(), 0xFF41B5C2.toInt(), 0xFFFACA2E.toInt(),
            0xFFEB6D98.toInt(), 0xFF722169.toInt(),
            0xFF000000.toInt(), 0xFFFFFFFF.toInt(),
        )
        /** 上次停在哪一页；改开关会重建键盘，回来时还在这页。 */
        var lastTab = 0
        /** 重建输入视图后恢复文字特效子页面，避免每次应用设置都退回功能宫格。 */
        var restoreTextEffectPage = false
    }
}
