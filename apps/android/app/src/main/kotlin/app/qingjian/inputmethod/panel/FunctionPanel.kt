package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.IntentFilter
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
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.animation.ValueAnimator
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt
import kotlin.math.sin
import app.qingjian.inputmethod.panel.base.PanelIcons.Icon
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.PanelMetrics
import app.qingjian.inputmethod.panel.base.Tabs
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.settings.FontRegistry
import app.qingjian.inputmethod.settings.page.FontImportActivity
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
    private var selectedCandidateSelectionEffect = readCandidateSelectionStyle()
    private var selectedFontWeight = Settings.FontWeight.of(
        Settings.preferences(context).getString(Settings.KEY_FONT_WEIGHT, null))
    private var adjustingTextSlider = -1
    private var textOptionPopup: PopupWindow? = null
    private var textOptionPopupAnimator: ValueAnimator? = null
    private var textStepperTracking = false
    private var textStepperRepeating = false
    private var textStepperKind = 0
    private var textStepperDelta = 0
    private var textStepperX = 0f
    private var textStepperY = 0f
    private val textStepperRepeat = object : Runnable {
        override fun run() {
            if (!textStepperTracking) return
            textStepperRepeating = true
            adjustTextStepper()
            postDelayed(this, 88L)
        }
    }
    private var selectedVoiceStyle = context.getSharedPreferences("voice", Context.MODE_PRIVATE).getInt(VoicePanel.PREF_STYLE, VoicePanel.ANIMATION_DISABLED)
    private var compactVoiceMode = context.getSharedPreferences("voice", Context.MODE_PRIVATE).getBoolean(VoicePanel.PREF_CANDIDATE_MODE, false)
    private var voiceGlassStrength = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
        .getInt(VoicePanel.PREF_GLASS_STRENGTH, VoicePanel.DEFAULT_GLASS_STRENGTH).coerceIn(1, 50)
    private var selectedVoiceSpectrumGradient = context.getSharedPreferences("voice", Context.MODE_PRIVATE)
        .getInt(VoicePanel.PREF_SPECTRUM_GRADIENT, 0).coerceIn(0, 11)
    private var adjustingVoiceGlass = false

    private val fontCatalogReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != FontRegistry.ACTION_FONTS_CHANGED) return
            actions.refreshTextEffects()
            invalidate()
        }
    }
    private var fontCatalogReceiverRegistered = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!fontCatalogReceiverRegistered) {
            val filter = IntentFilter(FontRegistry.ACTION_FONTS_CHANGED)
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(fontCatalogReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(fontCatalogReceiver, filter)
            }
            fontCatalogReceiverRegistered = true
        }
    }

    override fun onDetachedFromWindow() {
        if (fontCatalogReceiverRegistered) {
            runCatching { context.unregisterReceiver(fontCatalogReceiver) }
            fontCatalogReceiverRegistered = false
        }
        textOptionPopup?.dismiss()
        textOptionPopup = null
        textOptionPopupAnimator?.cancel()
        textOptionPopupAnimator = null
        super.onDetachedFromWindow()
    }

    private fun readCandidateSelectionStyle(): Int {
        val prefs = Settings.preferences(context)
        val stored = prefs.getInt(Settings.KEY_CANDIDATE_SELECTION_STYLE, 0)
        // 当前列表索引直接映射 0..10。4..6 是星屑/液态玻璃/全息，
        // 不再沿用旧列表索引迁移逻辑，避免选项被改回默认值。
        return stored.coerceIn(0, 10)
    }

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
            Settings.FontWeight.of(prefs.getString(Settings.KEY_KEYBOARD_FONT_WEIGHT, prefs.getString(Settings.KEY_FONT_WEIGHT, null))) != Settings.FontWeight.NORMAL ||
            prefs.getString(Settings.KEY_CANDIDATE_FONT_FAMILY, Settings.FontFamily.DEFAULT.name) != Settings.FontFamily.DEFAULT.name ||
            prefs.getString(Settings.KEY_KEYBOARD_FONT_FAMILY, Settings.FontFamily.DEFAULT.name) != Settings.FontFamily.DEFAULT.name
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
            val gardenEnabled = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
                .getBoolean("keyboard_garden_enabled", false)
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
                    selectedCandidateSelectionEffect = readCandidateSelectionStyle()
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
                Feature(Icon.PALETTE, "背景特效", on = app.qingjian.inputmethod.background.DynamicBackgroundActivity.displayMode(context) != app.qingjian.inputmethod.background.DynamicBackgroundActivity.MODE_NORMAL) { openPanel(PanelKind.DYNAMIC_BACKGROUND) },
                Feature(Icon.TUNE, "按键效果", on = keyEffectsActive()) { openPanel(PanelKind.KEY_EFFECTS) },
                Feature(if (gardenEnabled) Icon.OBJECTS else Icon.HOME, "我的花园", on = gardenEnabled) { openPanel(PanelKind.GARDEN) },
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
        selectedCandidateSelectionEffect = readCandidateSelectionStyle()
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
    /** 常用功能固定网格尺寸，超出可视区域时由手势上下滚动。 */
    private val featureScroll = scrollable(false) { x, y ->
        tabs.selected == 0 && !voiceEffectPage && !textEffectPage && !aiLoadingEffectPage && !toolbarIconEffectsPage && card.contains(x, y)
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
            val targetTop = card.top + ink.dp(56f) - effectScroll.offset
            val targetWidth = (card.width() - ink.dp(36f)) / 2f
            listOf("候选区", "键盘区").forEachIndexed { index, label ->
                val left = card.left + ink.dp(14f) + index * (targetWidth + ink.dp(8f))
                result += AccessibilityElement(label + if (selectedTextTarget == index) "，当前编辑区域" else "",
                    RectF(left, targetTop, left + targetWidth, targetTop + ink.dp(36f)),
                    selected = selectedTextTarget == index, virtualId = 50000 + index)
            }
            val controlsTop = card.top + ink.dp(104f) - effectScroll.offset
            val left = card.left + ink.dp(14f)
            val right = card.right - ink.dp(14f)
            result += AccessibilityElement("字体颜色恢复到主题色",
                RectF(textColorDefaultBounds(controlsTop)), virtualId = 50010)
            val colorY = controlsTop + ink.dp(49f)
            val hsv = FloatArray(3)
            Color.colorToHSV(currentTextColor(), hsv)
            result += AccessibilityElement("字体颜色色相，" + hsv[0].toInt() + "度",
                RectF(left, colorY - ink.dp(6f), right, colorY + ink.dp(6f)),
                rangeMin = 0f, rangeMax = 360f, rangeCurrent = hsv[0],
                onSetProgress = { value -> updateTextSlider(left + (right - left) * (value / 360f), 0) },
                virtualId = 50011)
            val colorSwatchY = controlsTop + ink.dp(75f)
            val swatchRight = right - ink.dp(108f)
            val swatchStep = minOf(ink.dp(22f), (swatchRight - left).coerceAtLeast(ink.dp(1f)) / TEXT_PRESET_COLORS.size)
            val swatchWidth = minOf(ink.dp(18f), swatchStep - ink.dp(2f))
            TEXT_PRESET_COLORS.forEachIndexed { index, color ->
                val swatchLeft = left + index * swatchStep
                result += AccessibilityElement(
                    "字体颜色预设 #" + Integer.toHexString(color and 0x00FFFFFF) +
                        if (currentTextColor() == color) "，已选中" else "",
                    RectF(swatchLeft, colorSwatchY - ink.dp(3f), swatchLeft + swatchWidth, colorSwatchY + ink.dp(15f)),
                    selected = currentTextColor() == color, virtualId = 50100 + index)
            }
            val mid = card.centerX()
            val sizeY = controlsTop + ink.dp(112f)
            val weightY = controlsTop + ink.dp(150f)
            val minusX = mid - ink.dp(42f)
            val plusX = mid + ink.dp(42f)
            result += AccessibilityElement("减小文字大小，当前 ${currentTextSize()}sp",
                RectF(minusX - ink.dp(16f), sizeY - ink.dp(15f), minusX + ink.dp(16f), sizeY + ink.dp(15f)),
                virtualId = 50012)
            result += AccessibilityElement("增大文字大小，当前 ${currentTextSize()}sp",
                RectF(plusX - ink.dp(16f), sizeY - ink.dp(15f), plusX + ink.dp(16f), sizeY + ink.dp(15f)),
                virtualId = 50013)
            result += AccessibilityElement("减小文字粗细，当前 ${currentTextWeight().label}",
                RectF(minusX - ink.dp(16f), weightY - ink.dp(15f), minusX + ink.dp(16f), weightY + ink.dp(15f)),
                virtualId = 50014)
            result += AccessibilityElement("增大文字粗细，当前 ${currentTextWeight().label}",
                RectF(plusX - ink.dp(16f), weightY - ink.dp(15f), plusX + ink.dp(16f), weightY + ink.dp(15f)),
                virtualId = 50015)
            val syncY = card.top + ink.dp(26f) - effectScroll.offset
            result += AccessibilityElement("候选区与键盘区同步调节，" + if (syncTextEffectsEnabled()) "已开启" else "已关闭",
                RectF(card.left + ink.dp(12f), syncY - ink.dp(16f), card.right - ink.dp(12f), syncY + ink.dp(16f)),
                selected = syncTextEffectsEnabled(), checked = syncTextEffectsEnabled(), virtualId = 50016)

            val effectTop = card.top + ink.dp(8f + 48f + 260f) - effectScroll.offset
            val fontTop = if (selectedTextTarget == 0) effectTop + ink.dp(46f + 148f) else effectTop + ink.dp(46f)
            val fontBounds = optionHeaderBounds("字体", currentTextFontFamily().label, fontTop)
            result += AccessibilityElement(
                (if (selectedTextTarget == 0) "候选栏" else "按键") + "字体，当前 ${currentTextFontFamily().label}，点击选择",
                fontBounds, selected = true, virtualId = 54000,
            )
            val effectBounds = optionHeaderBounds("文字特效", selectedTextPreset.label, effectTop)
            result += AccessibilityElement("文字特效，当前 ${selectedTextPreset.label}，点击选择",
                effectBounds, selected = true, virtualId = 51000)
            if (selectedTextTarget == 0) {
                val selectionTop = effectTop + ink.dp(46f)
                val selectionBounds = optionHeaderColumnBounds(0, selectionTop)
                result += AccessibilityElement("候选栏选中框效果，当前 ${CANDIDATE_SELECTION_LABELS[selectedCandidateSelectionEffect]}，点击选择",
                    selectionBounds, selected = true, virtualId = 52000)

                val selectionColorY = selectionTop + ink.dp(92f)
                val selectionColorLeft = card.left + ink.dp(14f)
                val selectionColorRight = card.right - ink.dp(14f)
                val selectionHsv = FloatArray(3)
                Color.colorToHSV(currentCandidateSelectionColor(), selectionHsv)
                result += AccessibilityElement("候选栏选中框颜色，色相 ${selectionHsv[0].toInt()} 度",
                    RectF(selectionColorLeft, selectionColorY - ink.dp(6f), selectionColorRight, selectionColorY + ink.dp(6f)),
                    rangeMin = 0f, rangeMax = 360f, rangeCurrent = selectionHsv[0],
                    onSetProgress = { value -> updateTextSlider(selectionColorLeft +
                        (selectionColorRight - selectionColorLeft) * (value / 360f), 3) }, virtualId = 52010)
                result += AccessibilityElement("候选栏选中框默认主题色",
                    RectF(selectionColorDefaultBounds(selectionTop)), virtualId = 52011)
                val swatchLeft = card.left + ink.dp(14f)
                val selectionSwatchStep = (card.width() - ink.dp(28f)) / TEXT_PRESET_COLORS.size
                TEXT_PRESET_COLORS.forEachIndexed { index, color ->
                    val bounds = RectF(swatchLeft + index * selectionSwatchStep,
                        selectionTop + ink.dp(120f),
                        swatchLeft + index * selectionSwatchStep + minOf(ink.dp(18f), selectionSwatchStep - ink.dp(2f)),
                        selectionTop + ink.dp(132f))
                    result += AccessibilityElement(
                        "候选栏选中框颜色预设 ${index + 1}" +
                            if (currentCandidateSelectionColor() == color) "，已选中" else "",
                        bounds, selected = currentCandidateSelectionColor() == color, virtualId = 52020 + index)
                }
                val entryTop = selectionTop
                val entrySelected = Settings.preferences(context)
                    .getInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, 12).let { if (it == 7) 5 else it.coerceIn(0, 14) }
                result += AccessibilityElement("候选栏文字入场效果，当前 ${CANDIDATE_ENTRY_LABELS.getOrElse(CANDIDATE_ENTRY_IDS.indexOf(entrySelected)) { CANDIDATE_ENTRY_LABELS[5] }}，点击选择",
                    optionHeaderColumnBounds(1, entryTop),
                    selected = true, virtualId = 53000)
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

    private fun cellHeight() = ink.dp(86f)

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
    private fun textPresetKey() = if (selectedTextTarget == 0) Settings.KEY_CANDIDATE_TEXT_PRESET else Settings.KEY_KEYBOARD_TEXT_PRESET
    private fun textWeightKey() = if (selectedTextTarget == 0) Settings.KEY_CANDIDATE_FONT_WEIGHT else Settings.KEY_KEYBOARD_FONT_WEIGHT
    private fun textFontFamilyKey() = if (selectedTextTarget == 0) Settings.KEY_CANDIDATE_FONT_FAMILY else Settings.KEY_KEYBOARD_FONT_FAMILY
    private fun currentTextFontFamily(): FontRegistry.FontOption {
        val id = Settings.preferences(context).getString(textFontFamilyKey(), Settings.FontFamily.DEFAULT.name)
        return FontRegistry.options(context).firstOrNull { it.id == id }
            ?: FontRegistry.options(context).first { it.id == Settings.FontFamily.DEFAULT.name }
    }
    private fun currentTextColor(): Int = Settings.preferences(context).getInt(textColorKey(), 0).takeIf { it != 0 } ?: palette.text
    private fun currentCandidateSelectionColor(): Int = Settings.preferences(context)
        .getInt(Settings.KEY_CANDIDATE_SELECTION_COLOR, 0).takeIf { it != 0 } ?: palette.brand

    /** 色相滑条下方统一的默认颜色框；点击后清除自定义色，恢复主题默认值。 */
    private fun textColorDefaultBounds(controlsTop: Float) = RectF(
        card.right - ink.dp(104f), controlsTop + ink.dp(75f),
        card.right - ink.dp(10f), controlsTop + ink.dp(94f),
    )

    private fun selectionColorDefaultBounds(selectionTop: Float) = RectF(
        card.right - ink.dp(58f), selectionTop + ink.dp(57f),
        card.right - ink.dp(12f), selectionTop + ink.dp(75f),
    )

    private fun drawDefaultColorBox(canvas: Canvas, bounds: RectF, color: Int) {
        ink.round(canvas, bounds, 5f, color)
        ink.fill.style = android.graphics.Paint.Style.STROKE
        ink.fill.strokeWidth = ink.dp(0.8f)
        ink.fill.color = palette.faint
        canvas.drawRoundRect(bounds, ink.dp(5f), ink.dp(5f), ink.fill)
        ink.fill.style = android.graphics.Paint.Style.FILL
        ink.text(canvas, "恢复到主题色", 9f,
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

    private fun optionHeaderBounds(title: String, value: String, y: Float): RectF {
        // 使用完整可用卡片宽度，当前选中的预设名不再因标题长度而被裁掉。
        val left = card.left + ink.dp(12f)
        val right = card.right - ink.dp(12f)
        return RectF(left, y, right, y + ink.dp(38f))
    }

    private fun optionHeaderColumnBounds(column: Int, y: Float): RectF {
        val gap = ink.dp(8f)
        val inset = ink.dp(12f)
        val columnWidth = ((card.width() - inset * 2f - gap) / 2f).coerceAtLeast(ink.dp(80f))
        val left = card.left + inset + column * (columnWidth + gap)
        return RectF(left, y, left + columnWidth, y + ink.dp(34f))
    }

    private fun drawOptionHeaderColumn(canvas: Canvas, title: String, value: String, bounds: RectF) {
        // 标题使用独立的整行绘制宽度，并按实际字宽轻微压缩，不能被值文本或箭头挤掉。
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = ink.dp(10.5f)
            color = palette.gloss
            typeface = Typeface.DEFAULT
        }
        val titleWidth = (bounds.width() - ink.dp(8f)).coerceAtLeast(ink.dp(1f))
        val measuredTitle = titlePaint.measureText(title)
        if (measuredTitle > titleWidth) titlePaint.textScaleX = titleWidth / measuredTitle
        canvas.drawText(title, bounds.left + ink.dp(2f), bounds.top + ink.dp(13f), titlePaint)

        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = ink.dp(10.5f)
            color = palette.brand
            typeface = Typeface.DEFAULT
        }
        val valueLeft = bounds.left + ink.dp(2f)
        val valueRight = bounds.right - ink.dp(20f)
        val valueWidth = (valueRight - valueLeft).coerceAtLeast(ink.dp(1f))
        val measuredValue = valuePaint.measureText(value)
        if (measuredValue > valueWidth) valuePaint.textScaleX = valueWidth / measuredValue
        canvas.drawText(value, valueLeft, bounds.top + ink.dp(29f), valuePaint)
        ink.text(canvas, "⌄", 12f, palette.brand,
            bounds.right - ink.dp(5f), bounds.top + ink.dp(29f))
        ink.fill.color = palette.faint
        ink.fill.strokeWidth = ink.dp(0.7f)
        canvas.drawLine(bounds.left, bounds.bottom - ink.dp(1f), bounds.right, bounds.bottom - ink.dp(1f), ink.fill)
    }

    private fun drawOptionHeader(canvas: Canvas, title: String, value: String, bounds: RectF) {
        // 标题和值分两行，标题不再与当前预设名称争抢横向空间。
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = ink.dp(11f)
            color = palette.gloss
            typeface = Typeface.DEFAULT
        }
        val titleWidth = (bounds.width() - ink.dp(8f)).coerceAtLeast(ink.dp(1f))
        val measuredTitle = titlePaint.measureText(title)
        if (measuredTitle > titleWidth) titlePaint.textScaleX = titleWidth / measuredTitle
        canvas.drawText(title, bounds.left + ink.dp(2f), bounds.top + ink.dp(13f), titlePaint)
        ink.textStart(canvas, value, 9.5f, palette.brand,
            bounds.left + ink.dp(2f), bounds.top + ink.dp(28f), bounds.width() - ink.dp(22f))
        ink.text(canvas, "⌄", 12f, palette.brand,
            bounds.right - ink.dp(5f), bounds.top + ink.dp(28f))
        ink.fill.color = palette.faint
        ink.fill.strokeWidth = ink.dp(0.7f)
        canvas.drawLine(bounds.left, bounds.bottom - ink.dp(1f), bounds.right, bounds.bottom - ink.dp(1f), ink.fill)
    }

    /** 复用剪贴板长按日期目录的圆角弹出列表与渐显缩放动画。 */
    private fun showTextOptionPopup(title: String, labels: List<String>, selectedIndex: Int,
        anchor: RectF, onSelected: (Int) -> Unit) {
        if (labels.isEmpty()) return
        textOptionPopup?.dismiss()
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                setColor(palette.surface)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1).coerceAtLeast(1), palette.faint)
            }
            elevation = dp(16).toFloat()
        }
        content.addView(TextView(context).apply {
            text = title
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(5), dp(10), dp(9))
        }, LinearLayout.LayoutParams(-1, -2))
        val scroll = ScrollView(context).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        labels.forEachIndexed { index, label ->
            rows.addView(TextView(context).apply {
                text = label
                textSize = 13.5f
                setSingleLine(false)
                maxLines = 2
                setTextColor(if (index == selectedIndex) palette.brand else palette.text)
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(44)
                setPadding(dp(12), dp(4), dp(12), dp(4))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(if (index == selectedIndex) (palette.brand and 0x18FFFFFF) else Color.TRANSPARENT)
                }
                setOnClickListener {
                    textOptionPopup?.dismiss()
                    textOptionPopup = null
                    onSelected(index)
                    invalidate()
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        scroll.addView(rows)
        content.addView(scroll, LinearLayout.LayoutParams(-1, dp(minOf(292, labels.size * 44))))
        val popupWidth = minOf(
            dp(210),
            (card.width() / 2f).toInt().coerceAtLeast(dp(160)),
            (resources.displayMetrics.widthPixels - dp(32)).coerceAtLeast(dp(180)),
        )
        val popup = PopupWindow(content, popupWidth, WindowManager.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(16).toFloat()
        }
        textOptionPopup = popup
        popup.setOnDismissListener {
            if (textOptionPopup === popup) textOptionPopup = null
            textOptionPopupAnimator?.cancel()
            textOptionPopupAnimator = null
        }
        val location = IntArray(2)
        getLocationOnScreen(location)
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val x = (location[0] + anchor.left.toInt())
            .coerceIn(dp(8), (screenWidth - popupWidth - dp(8)).coerceAtLeast(dp(8)))
        val y = (location[1] + (anchor.bottom - effectScroll.offset).toInt())
            .coerceIn(dp(24), (screenHeight - dp(340)).coerceAtLeast(dp(24)))
        popup.showAtLocation(this, Gravity.TOP or Gravity.START, x, y)
        content.alpha = 0f
        content.scaleX = 0.94f
        content.scaleY = 0.94f
        textOptionPopupAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520L
            interpolator = android.view.animation.DecelerateInterpolator(1.15f)
            addUpdateListener {
                val progress = it.animatedValue as Float
                content.alpha = progress
                content.scaleX = 0.94f + 0.06f * progress
                content.scaleY = 0.94f + 0.06f * progress
            }
            start()
        }
    }

    private fun adjustTextStepper() {
        if (textStepperKind == 0) {
            setTextInt(textSizeKey(), (currentTextSize() + textStepperDelta).coerceIn(1, 50))
        } else {
            val entries = Settings.FontWeight.entries
            val current = entries.indexOf(currentTextWeight()).coerceAtLeast(0)
            val next = (current + textStepperDelta).coerceIn(0, entries.lastIndex)
            setTextChoice(textWeightKey(), entries[next].name)
        }
        actions.refreshTextEffects()
        invalidate()
    }

    /** 两条色相轨统一用独立满不透明 Paint 绘制，避免复用 ink.fill 的 alpha/Shader 状态导致彩虹发暗。 */
    private fun drawHueTrack(canvas: Canvas, bounds: RectF, selectedColor: Int, centerY: Float) {
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            alpha = 255
            shader = LinearGradient(
                bounds.left, bounds.top, bounds.right, bounds.top,
                intArrayOf(
                    0xFFFF0000.toInt(), 0xFFFFD400.toInt(), 0xFF00FF00.toInt(),
                    0xFF00FFFF.toInt(), 0xFF004CFF.toInt(), 0xFFB000FF.toInt(),
                    0xFFFF0000.toInt(),
                ), null, Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(bounds, ink.dp(6f), ink.dp(6f), trackPaint)
        trackPaint.shader = null
        trackPaint.style = Paint.Style.STROKE
        trackPaint.strokeWidth = ink.dp(1f)
        trackPaint.color = palette.text
        canvas.drawRoundRect(bounds, ink.dp(6f), ink.dp(6f), trackPaint)
        val hsv = FloatArray(3)
        Color.colorToHSV(selectedColor, hsv)
        val markerX = bounds.left + bounds.width() * (hsv[0] / 360f)
        trackPaint.style = Paint.Style.FILL
        trackPaint.color = Color.WHITE
        canvas.drawCircle(markerX, centerY, ink.dp(7f), trackPaint)
        trackPaint.color = selectedColor
        canvas.drawCircle(markerX, centerY, ink.dp(4.5f), trackPaint)
    }

    private fun shiftPreview(color: Int, hueDelta: Float, alpha: Int = 0xFF): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + hueDelta + 360f) % 360f
        hsv[1] = 0.85f
        hsv[2] = 1f
        return Color.HSVToColor(alpha, hsv)
    }

    private fun drawTextEffectSettings(canvas: Canvas) {
        val viewportTop = card.top + ink.dp(6f)
        val viewportBottom = card.bottom - ink.dp(6f)
        val top = card.top + ink.dp(8f)
        val targetTop = top + ink.dp(48f)
        val controlsTop = targetTop + ink.dp(48f)
        val sizeY = controlsTop + ink.dp(112f)
        val weightY = controlsTop + ink.dp(150f)
        val syncY = top + ink.dp(18f)
        val effectTop = targetTop + ink.dp(260f)
        val selectionTop = effectTop + ink.dp(46f)
        val selectionColorY = selectionTop + ink.dp(92f)
        val swatchY = selectionTop + ink.dp(120f)
        val entryTop = selectionTop
        val fontTop = if (selectedTextTarget == 0) selectionTop + ink.dp(148f) else effectTop + ink.dp(46f)
        val contentBottom = fontTop + ink.dp(42f)
        effectScroll.max = (contentBottom - viewportBottom).coerceAtLeast(0f)

        canvas.save()
        canvas.clipRect(card.left, viewportTop, card.right, viewportBottom)
        canvas.translate(0f, -effectScroll.offset)

        val targetGap = ink.dp(8f)
        val targetWidth = (card.width() - ink.dp(28f) - targetGap) / 2f
        listOf("候选区", "键盘区").forEachIndexed { index, label ->
            val bounds = RectF(
                card.left + ink.dp(14f) + index * (targetWidth + targetGap), targetTop,
                card.left + ink.dp(14f) + index * (targetWidth + targetGap) + targetWidth,
                targetTop + ink.dp(36f),
            )
            val selected = selectedTextTarget == index
            ink.round(canvas, bounds, 10f, if (selected) palette.brand else palette.functionalKey)
            ink.text(canvas, label, 12f, if (selected) palette.onBrand else palette.text, bounds.centerX(), bounds.centerY())
        }

        val left = card.left + ink.dp(14f)
        val right = card.right - ink.dp(14f)
        val textColor = currentTextColor()
        val textSize = currentTextSize()
        val weight = currentTextWeight()
        val activeTextPreset = Settings.TextEffectPreset.of(Settings.preferences(context)
            .getString(textPresetKey(), selectedTextPreset.name))
        ink.textStart(canvas, "字体颜色 RGB", 11.5f, palette.text, left, controlsTop + ink.dp(18f), right - left)
        val colorY = controlsTop + ink.dp(49f)
        val colorRect = RectF(left, colorY - ink.dp(6f), right, colorY + ink.dp(6f))
        val rainbow = intArrayOf(0xFFFF3030.toInt(), 0xFFFFD430.toInt(), 0xFF55E85A.toInt(),
            0xFF25DDE8.toInt(), 0xFF397BFF.toInt(), 0xFFB34DFF.toInt(), 0xFFFF3030.toInt())
        drawHueTrack(canvas, colorRect, textColor, colorY)
        val swatchRight = right - ink.dp(52f)
        val swatchStep = minOf(ink.dp(22f), (swatchRight - left).coerceAtLeast(ink.dp(1f)) / TEXT_PRESET_COLORS.size)
        val swatchWidth = minOf(ink.dp(18f), swatchStep - ink.dp(2f))
        TEXT_PRESET_COLORS.forEachIndexed { index, color ->
            val bounds = RectF(left + index * swatchStep, controlsTop + ink.dp(75f),
                left + index * swatchStep + swatchWidth, controlsTop + ink.dp(87f))
            ink.fill.color = color
            canvas.drawRoundRect(bounds, ink.dp(3f), ink.dp(3f), ink.fill)
            if (textColor == color) {
                ink.fill.style = Paint.Style.STROKE
                ink.fill.strokeWidth = ink.dp(1.5f)
                ink.fill.color = palette.text
                canvas.drawRoundRect(RectF(bounds).apply { inset(-ink.dp(1.5f), -ink.dp(1.5f)) }, ink.dp(4f), ink.dp(4f), ink.fill)
                ink.fill.style = Paint.Style.FILL
            }
        }
        drawDefaultColorBox(canvas, textColorDefaultBounds(controlsTop), palette.text)

        ink.textStart(canvas, "文字大小", 11.5f, palette.text, left, sizeY + ink.dp(4f), card.centerX() - left - ink.dp(68f))
        ink.textStart(canvas, "文字粗细", 11.5f, palette.text, left, weightY + ink.dp(4f), card.centerX() - left - ink.dp(68f))
        fun stepper(y: Float, value: String) {
            val mid = card.centerX()
            val minusX = mid - ink.dp(42f)
            val plusX = mid + ink.dp(42f)
            ink.round(canvas, RectF(minusX - ink.dp(13f), y - ink.dp(12f), minusX + ink.dp(13f), y + ink.dp(12f)), 8f, palette.functionalKey)
            ink.round(canvas, RectF(plusX - ink.dp(13f), y - ink.dp(12f), plusX + ink.dp(13f), y + ink.dp(12f)), 8f, palette.functionalKey)
            ink.text(canvas, "−", 15f, palette.text, minusX, y + ink.dp(4f))
            ink.text(canvas, "+", 15f, palette.text, plusX, y + ink.dp(4f))
            ink.text(canvas, value, 10.5f, palette.brand, mid, y + ink.dp(4f))
        }
        stepper(sizeY, textSize.toString() + "sp")
        stepper(weightY, weight.label)

        // 字号、字重和文字特效共用右侧固定预览区，折叠/弹出列表不会改变它的位置。
        val mid = card.centerX()
        val previewBounds = RectF(mid + ink.dp(76f), sizeY - ink.dp(13f),
            card.right - ink.dp(12f), weightY + ink.dp(18f))
        ink.round(canvas, previewBounds, 10f, palette.surface)
        ink.fill.style = Paint.Style.STROKE
        ink.fill.strokeWidth = ink.dp(0.7f)
        ink.fill.color = palette.faint
        canvas.drawRoundRect(previewBounds, ink.dp(10f), ink.dp(10f), ink.fill)
        ink.fill.style = Paint.Style.FILL
        val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = textColor
            this.textSize = ink.dp((17f * textSize / 20f).coerceIn(10f, 27f))
            textAlign = Paint.Align.CENTER
            typeface = FontRegistry.typeface(context, currentTextFontFamily().id, weight.weight)
            isFakeBoldText = weight.weight >= 600
        }
        val previewText = "青简 Aa"
        val previewX = previewBounds.centerX()
        val previewY = previewBounds.centerY() - (previewPaint.ascent() + previewPaint.descent()) / 2f
        val outlineColor = if (textLuminance(textColor) > 0.5f) Color.BLACK else Color.WHITE
        when (activeTextPreset) {
            Settings.TextEffectPreset.BOLD_DEPTH -> {
                previewPaint.isFakeBoldText = true
                previewPaint.setShadowLayer(ink.dp(1.2f), 0f, ink.dp(1f), 0x66000000)
            }
            Settings.TextEffectPreset.SOFT_GLOW -> previewPaint.setShadowLayer(ink.dp(2.4f), 0f, 0f, textColor)
            Settings.TextEffectPreset.NEON_OUTLINE -> {
                previewPaint.style = Paint.Style.STROKE
                previewPaint.strokeWidth = ink.dp(1.8f)
                val effectHsv = FloatArray(3)
                Color.colorToHSV(textColor, effectHsv)
                effectHsv[0] = (effectHsv[0] + 155f) % 360f
                effectHsv[1] = 0.96f
                effectHsv[2] = 1f
                previewPaint.color = Color.HSVToColor(0xFF, effectHsv)
                previewPaint.setShadowLayer(ink.dp(1.9f), 0f, 0f, previewPaint.color)
            }
            Settings.TextEffectPreset.CONTRAST_OUTLINE -> {
                previewPaint.style = Paint.Style.STROKE
                previewPaint.strokeWidth = ink.dp(2.1f)
                previewPaint.color = outlineColor
            }
            Settings.TextEffectPreset.SOFT_SHADOW -> previewPaint.setShadowLayer(ink.dp(1.6f), ink.dp(0.3f), ink.dp(1.1f), 0x55000000)
            Settings.TextEffectPreset.DOUBLE_OUTLINE -> {
                previewPaint.style = Paint.Style.STROKE
                previewPaint.strokeWidth = ink.dp(2.2f)
                previewPaint.color = outlineColor
            }
            Settings.TextEffectPreset.EMBOSS -> {
                val hi = Paint(previewPaint).apply { color = 0x66FFFFFF; clearShadowLayer() }
                val lo = Paint(previewPaint).apply { color = 0x66000000; clearShadowLayer() }
                canvas.drawText(previewText, previewX - ink.dp(0.7f), previewY - ink.dp(0.7f), hi)
                canvas.drawText(previewText, previewX + ink.dp(0.9f), previewY + ink.dp(0.9f), lo)
            }
            Settings.TextEffectPreset.RAINBOW_FLOW -> {
                val w = previewPaint.measureText(previewText)
                previewPaint.shader = LinearGradient(
                    previewX - w / 2f, previewY, previewX + w / 2f, previewY,
                    intArrayOf(
                        shiftPreview(textColor, -48f), shiftPreview(textColor, -18f), textColor,
                        shiftPreview(textColor, 28f), shiftPreview(textColor, 56f),
                    ),
                    floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            Settings.TextEffectPreset.CHROMA_SPLIT -> {
                val r = Paint(previewPaint).apply { color = shiftPreview(textColor, -25f, 0x88); clearShadowLayer() }
                val b = Paint(previewPaint).apply { color = shiftPreview(textColor, 40f, 0x88); clearShadowLayer() }
                canvas.drawText(previewText, previewX - ink.dp(1.1f), previewY, r)
                canvas.drawText(previewText, previewX + ink.dp(1.1f), previewY, b)
            }
            Settings.TextEffectPreset.GOLD_LUXE -> {
                previewPaint.shader = LinearGradient(
                    previewX, previewY + previewPaint.ascent(), previewX, previewY + previewPaint.descent(),
                    intArrayOf(shiftPreview(textColor, 8f), shiftPreview(textColor, 22f), shiftPreview(textColor, 12f)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            Settings.TextEffectPreset.AURORA_GLOW -> {
                previewPaint.setShadowLayer(ink.dp(2.8f), 0f, 0f, shiftPreview(textColor, 28f, 0x66))
            }
            Settings.TextEffectPreset.CRYSTAL_EDGE -> {
                previewPaint.style = Paint.Style.STROKE
                previewPaint.strokeWidth = ink.dp(2.2f)
                previewPaint.color = Color.WHITE
            }
            else -> Unit
        }
        canvas.drawText(previewText, previewX, previewY, previewPaint)
        if (activeTextPreset in setOf(
                Settings.TextEffectPreset.NEON_OUTLINE,
                Settings.TextEffectPreset.CONTRAST_OUTLINE,
                Settings.TextEffectPreset.DOUBLE_OUTLINE,
                Settings.TextEffectPreset.CRYSTAL_EDGE,
                Settings.TextEffectPreset.GOLD_LUXE,
            )) {
            previewPaint.clearShadowLayer()
            previewPaint.shader = null
            previewPaint.style = Paint.Style.FILL
            if (activeTextPreset == Settings.TextEffectPreset.GOLD_LUXE) {
                previewPaint.shader = LinearGradient(
                    previewX, previewY + previewPaint.ascent(), previewX, previewY + previewPaint.descent(),
                    intArrayOf(shiftPreview(textColor, 8f), shiftPreview(textColor, 22f), shiftPreview(textColor, 12f)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            } else {
                previewPaint.color = textColor
            }
            canvas.drawText(previewText, previewX, previewY, previewPaint)
            previewPaint.shader = null
        }
        if (activeTextPreset == Settings.TextEffectPreset.UNDERLINE_ACCENT) {
            previewPaint.style = Paint.Style.STROKE
            previewPaint.strokeWidth = ink.dp(1.7f)
            previewPaint.color = textColor
            canvas.drawLine(previewBounds.left + ink.dp(12f), previewY + ink.dp(8f),
                previewBounds.right - ink.dp(12f), previewY + ink.dp(8f), previewPaint)
        }
        previewPaint.clearShadowLayer()
        previewPaint.shader = null
        previewPaint.style = Paint.Style.FILL

        ink.textStart(canvas, "按键区与候选区同步调节", 11.5f, palette.text,
            card.left + ink.dp(14f), syncY + ink.dp(4f), card.right - ink.dp(70f))
        drawSwitch(canvas, card.right - ink.dp(38f), syncY, syncTextEffectsEnabled())

        val effectBounds = optionHeaderBounds("文字特效", activeTextPreset.label, effectTop)
        drawOptionHeader(canvas, "文字特效", activeTextPreset.label, effectBounds)

        if (selectedTextTarget == 0) {
            val selectionLabel = CANDIDATE_SELECTION_LABELS.getOrElse(selectedCandidateSelectionEffect) { CANDIDATE_SELECTION_LABELS.first() }
            val selectionBounds = optionHeaderColumnBounds(0, selectionTop)
            drawOptionHeaderColumn(canvas, "候选栏选中框效果", selectionLabel, selectionBounds)

            ink.textStart(canvas, "候选栏选中框颜色", 11f, palette.text,
                card.left + ink.dp(14f), selectionTop + ink.dp(69f), card.right - ink.dp(70f))
            drawDefaultColorBox(canvas, selectionColorDefaultBounds(selectionTop), palette.brand)
            val selectionRect = RectF(left, selectionColorY - ink.dp(6f), right, selectionColorY + ink.dp(6f))
            drawHueTrack(canvas, selectionRect, currentCandidateSelectionColor(), selectionColorY)

            val selectionSwatchLeft = card.left + ink.dp(14f)
            val selectionSwatchRight = card.right - ink.dp(14f)
            val selectionStep = (selectionSwatchRight - selectionSwatchLeft) / TEXT_PRESET_COLORS.size
            val selectionWidth = minOf(ink.dp(18f), selectionStep - ink.dp(2f))
            TEXT_PRESET_COLORS.forEachIndexed { index, color ->
                val bounds = RectF(selectionSwatchLeft + index * selectionStep, swatchY,
                    selectionSwatchLeft + index * selectionStep + selectionWidth, swatchY + ink.dp(12f))
                ink.fill.color = color
                canvas.drawRoundRect(bounds, ink.dp(3f), ink.dp(3f), ink.fill)
                if (currentCandidateSelectionColor() == color) {
                    ink.fill.style = Paint.Style.STROKE
                    ink.fill.strokeWidth = ink.dp(1.4f)
                    ink.fill.color = palette.text
                    canvas.drawRoundRect(RectF(bounds).apply { inset(-ink.dp(1f), -ink.dp(1f)) },
                        ink.dp(4f), ink.dp(4f), ink.fill)
                    ink.fill.style = Paint.Style.FILL
                }
            }

            val selectedEntry = Settings.preferences(context).getInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, 12)
                .let { if (it == 7) 5 else it.coerceIn(0, 14) }
            val entryLabel = CANDIDATE_ENTRY_LABELS.getOrElse(CANDIDATE_ENTRY_IDS.indexOf(selectedEntry)) { CANDIDATE_ENTRY_LABELS[11] }
            val entryBounds = optionHeaderColumnBounds(1, entryTop)
            drawOptionHeaderColumn(canvas, "候选栏文字入场效果", entryLabel, entryBounds)
        }
        val fontBounds = optionHeaderBounds("字体", currentTextFontFamily().label, fontTop)
        drawOptionHeader(canvas, "字体", currentTextFontFamily().label, fontBounds)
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
        val top = card.top + ink.dp(4f)
        val cellH = cellHeight()
        val cellW = cellWidth()
        val rows = (features.size + columns - 1) / columns
        featureScroll.max = (rows * cellH - (card.height() - ink.dp(8f))).coerceAtLeast(0f)
        // 常用功能保持固定图标与文字尺寸；面板空间不足时滚动，不压缩控件。
        val iconSize = 30f
        val labelSize = 13f
        canvas.save()
        canvas.clipRect(card)
        canvas.translate(0f, -featureScroll.offset)
        features.forEachIndexed { i, feature ->
            val cx = card.left + cellW * (i % columns + 0.5f)
            val cy = top + cellH * (i / columns + 0.5f)
            val color = if (feature.on) palette.brand else palette.text
            ink.icon(canvas, feature.icon, cx, cy - cellH * 0.12f, iconSize, color)
            if (feature.on) drawBadge(canvas, cx + iconSize * 0.58f, cy - cellH * 0.34f)
            val label = if (feature.on) palette.brand else palette.gloss
            ink.text(canvas, feature.label, labelSize, label, cx, cy + cellH * 0.30f,
                maxWidth = (cellW - ink.dp(4f)).coerceAtLeast(ink.dp(12f)))
        }
        canvas.restore()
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
            if (textStepperTracking) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_MOVE -> {
                        val contentY = event.y + effectScroll.offset
                        val stillOnButton = kotlin.math.abs(event.x - textStepperX) <= ink.dp(20f) &&
                            kotlin.math.abs(contentY - textStepperY) <= ink.dp(18f)
                        if (!stillOnButton) {
                            removeCallbacks(textStepperRepeat)
                            textStepperRepeating = false
                            // 仍保留本次触摸跟踪直到抬手，防止滑出后把 ACTION_UP 误判成面板点击。
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        removeCallbacks(textStepperRepeat)
                        textStepperTracking = false
                        textStepperRepeating = false
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                return true
            }
            if (event.actionMasked == MotionEvent.ACTION_DOWN && card.contains(event.x, event.y)) {
                val targetTop = card.top + ink.dp(8f + 48f)
                val controlsTop = targetTop + ink.dp(48f)
                val sizeY = controlsTop + ink.dp(112f)
                val weightY = controlsTop + ink.dp(150f)
                val mid = card.centerX()
                val minusX = mid - ink.dp(42f)
                val plusX = mid + ink.dp(42f)
                val contentY = event.y + effectScroll.offset
                val kind = when {
                    kotlin.math.abs(contentY - sizeY) <= ink.dp(15f) -> 0
                    kotlin.math.abs(contentY - weightY) <= ink.dp(15f) -> 1
                    else -> -1
                }
                val delta = when {
                    kind >= 0 && kotlin.math.abs(event.x - minusX) <= ink.dp(16f) -> -1
                    kind >= 0 && kotlin.math.abs(event.x - plusX) <= ink.dp(16f) -> 1
                    else -> 0
                }
                if (kind >= 0 && delta != 0) {
                    textStepperTracking = true
                    textStepperRepeating = false
                    textStepperKind = kind
                    textStepperDelta = delta
                    textStepperX = if (delta < 0) minusX else plusX
                    textStepperY = if (kind == 0) sizeY else weightY
                    adjustTextStepper()
                    postDelayed(textStepperRepeat, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }

            val targetTop = card.top + ink.dp(8f + 48f)
            val controlsTop = targetTop + ink.dp(48f)
            val effectTop = targetTop + ink.dp(260f)
            val selectionTop = effectTop + ink.dp(46f)
            val contentY = event.y + effectScroll.offset
            val slider = when {
                contentY in (controlsTop + ink.dp(34f))..(controlsTop + ink.dp(62f)) -> 0
                selectedTextTarget == 0 &&
                    contentY in (selectionTop + ink.dp(76f))..(selectionTop + ink.dp(108f)) -> 3
                else -> -1
            }
            val sliderTrackY = when (slider) {
                0 -> controlsTop + ink.dp(49f)
                3 -> selectionTop + ink.dp(92f)
                else -> -1f
            }
            val nearTrack = slider >= 0 &&
                kotlin.math.abs(event.y - (sliderTrackY - effectScroll.offset)) <= ink.dp(20f) &&
                event.x in (card.left + ink.dp(4f))..(card.right - ink.dp(4f))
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
            3 -> Settings.preferences(context).edit().putInt(
                Settings.KEY_CANDIDATE_SELECTION_COLOR,
                android.graphics.Color.HSVToColor(floatArrayOf(fraction * 360f, 1f, 1f)),
            ).apply()
        }
        actions.refreshTextEffects()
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
                if (it == 1) toggleScroll.reset() else featureScroll.reset()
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
                val targetTop = card.top + ink.dp(8f + 48f)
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
                if (textColorDefaultBounds(controlsTop).contains(x, contentY)) {
                    setTextInt(textColorKey(), 0)
                    actions.refreshTextEffects()
                    invalidate()
                    return
                }
                val swatchY = controlsTop + ink.dp(75f)
                if (contentY in (swatchY - ink.dp(3f))..(swatchY + ink.dp(15f))) {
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
                if (contentY in (controlsTop + ink.dp(34f))..(controlsTop + ink.dp(62f))) {
                    updateTextSlider(x, 0)
                    return
                }
                val sizeY = controlsTop + ink.dp(112f)
                val weightY = controlsTop + ink.dp(150f)
                val mid = card.centerX()
                val stepperDelta = when {
                    kotlin.math.abs(x - (mid - ink.dp(42f))) <= ink.dp(16f) -> -1
                    kotlin.math.abs(x - (mid + ink.dp(42f))) <= ink.dp(16f) -> 1
                    else -> 0
                }
                if (stepperDelta != 0 && kotlin.math.abs(contentY - sizeY) <= ink.dp(15f)) {
                    textStepperKind = 0
                    textStepperDelta = stepperDelta
                    adjustTextStepper()
                    return
                }
                if (stepperDelta != 0 && kotlin.math.abs(contentY - weightY) <= ink.dp(15f)) {
                    textStepperKind = 1
                    textStepperDelta = stepperDelta
                    adjustTextStepper()
                    return
                }
                val syncY = card.top + ink.dp(26f)
                if (contentY in (syncY - ink.dp(16f))..(syncY + ink.dp(16f))) {
                    val enable = !syncTextEffectsEnabled()
                    Settings.preferences(context).edit().putBoolean("text_effect_sync_targets", enable).apply()
                    if (enable) {
                        // 字体族始终独立设置；同步开关只同步颜色、字号、字重和文字预设。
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

                val effectTop = targetTop + ink.dp(260f)
                val effectBounds = optionHeaderBounds("文字特效", selectedTextPreset.label, effectTop)
                if (effectBounds.contains(x, contentY)) {
                    val labels = Settings.TextEffectPreset.entries.map { it.label }
                    val selected = Settings.TextEffectPreset.entries.indexOf(selectedTextPreset).coerceAtLeast(0)
                    showTextOptionPopup("选择文字特效", labels, selected, effectBounds) { index ->
                        val preset = Settings.TextEffectPreset.entries[index]
                        selectedTextPreset = preset
                        setTextChoice(if (selectedTextTarget == 0) Settings.KEY_CANDIDATE_TEXT_PRESET else Settings.KEY_KEYBOARD_TEXT_PRESET, preset.name)
                        actions.refreshTextEffects()
                    }
                    return
                }
                if (selectedTextTarget == 0) {
                    val selectionTop = effectTop + ink.dp(46f)
                    val selectionLabel = CANDIDATE_SELECTION_LABELS.getOrElse(selectedCandidateSelectionEffect) { CANDIDATE_SELECTION_LABELS.first() }
                    val selectionBounds = optionHeaderColumnBounds(0, selectionTop)
                    if (selectionBounds.contains(x, contentY)) {
                        showTextOptionPopup("选择候选栏选中框效果", CANDIDATE_SELECTION_LABELS,
                            selectedCandidateSelectionEffect, selectionBounds) { index ->
                            selectedCandidateSelectionEffect = index
                            Settings.preferences(context).edit()
                                .putInt(Settings.KEY_CANDIDATE_SELECTION_STYLE, index).apply()
                            actions.refreshTextEffects()
                        }
                        return
                    }
                    val entrySelected = Settings.preferences(context)
                        .getInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, 12).let { if (it == 7) 5 else it.coerceIn(0, 14) }
                    val entryBounds = optionHeaderColumnBounds(1, selectionTop)
                    if (entryBounds.contains(x, contentY)) {
                        showTextOptionPopup("选择候选栏文字入场效果", CANDIDATE_ENTRY_LABELS,
                            CANDIDATE_ENTRY_IDS.indexOf(entrySelected).coerceAtLeast(0), entryBounds) { index ->
                            Settings.preferences(context).edit()
                                .putInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, CANDIDATE_ENTRY_IDS[index]).apply()
                            actions.refreshTextEffects()
                        }
                        return
                    }
                    if (selectionColorDefaultBounds(selectionTop).contains(x, contentY)) {
                        Settings.preferences(context).edit()
                            .putInt(Settings.KEY_CANDIDATE_SELECTION_COLOR, 0).apply()
                        actions.refreshTextEffects()
                        invalidate()
                        return
                    }
                    val selectionColorY = selectionTop + ink.dp(92f)
                    val selectionColorRect = RectF(card.left + ink.dp(8f), selectionColorY - ink.dp(16f),
                        card.right - ink.dp(8f), selectionColorY + ink.dp(16f))
                    if (selectionColorRect.contains(x, contentY)) {
                        updateTextSlider(x, 3)
                        invalidate()
                        return
                    }
                    val selectionSwatchY = selectionTop + ink.dp(120f)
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
                }
                val fontTop = if (selectedTextTarget == 0) effectTop + ink.dp(46f + 148f) else effectTop + ink.dp(46f)
                val fontBounds = optionHeaderBounds("字体", currentTextFontFamily().label, fontTop)
                if (fontBounds.contains(x, contentY)) {
                    val options = FontRegistry.options(context)
                    val labels = options.map { it.label } + "＋ 导入字体…"
                    val selected = options.indexOfFirst { it.id == currentTextFontFamily().id }.coerceAtLeast(0)
                    showTextOptionPopup(
                        if (selectedTextTarget == 0) "选择候选栏字体" else "选择按键字体",
                        labels,
                        selected,
                        fontBounds,
                    ) { index ->
                        if (index == options.size) {
                            context.startActivity(Intent(context, FontImportActivity::class.java)
                                .putExtra(FontRegistry.EXTRA_TARGET_KEY, textFontFamilyKey())
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        } else {
                            setTextChoice(textFontFamilyKey(), options[index].id)
                            actions.refreshTextEffects()
                            invalidate()
                        }
                    }
                    return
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
                val contentY = y + featureScroll.offset
                val row = ((contentY - card.top - ink.dp(4f)) / cellHeight()).toInt()
                val column = ((x - card.left) / cellWidth()).toInt()
                if (column in 0 until columns) features.getOrNull(row * columns + column)?.run?.invoke(actions)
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
            textOptionPopup?.dismiss()
            textOptionPopup = null
            textOptionPopupAnimator?.cancel()
            textOptionPopupAnimator = null
            removeCallbacks(textStepperRepeat)
            textStepperTracking = false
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
        val CANDIDATE_SELECTION_LABELS = listOf("弹性胶囊", "渐变玻璃胶囊", "实心强调", "简洁边框", "星屑", "液态玻璃", "全息", "聚光灯", "彗星", "霓虹", "液态")
        val CANDIDATE_ENTRY_IDS = listOf(0, 1, 2, 3, 4, 5, 6, 8, 9, 10, 11, 12, 13, 14)
        val CANDIDATE_ENTRY_LABELS = listOf(
            "淡入滑入", "上浮淡入", "缩放显现", "左侧滑入", "轻柔缩放", "无效果", "弹簧波浪",
            "模糊渐变", "逐字翻转", "共享元素过渡", "逐字形变",
            "CRISP（瀑布入场 + 3D 翻牌）", "BOUNCY（瀑布入场 + 果冻弹跳）", "FLUID（首选展开 + 液态融合）",
        )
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
