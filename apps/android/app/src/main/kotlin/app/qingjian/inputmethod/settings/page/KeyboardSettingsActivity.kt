package app.qingjian.inputmethod.settings.page

import android.content.Intent
import android.view.View
import app.qingjian.inputmethod.R
import android.app.AlertDialog
import app.qingjian.inputmethod.keyboard.HapticStrength
import app.qingjian.inputmethod.keyboard.TouchAccuracyLearner
import app.qingjian.inputmethod.settings.BottomAction
import app.qingjian.inputmethod.settings.GameKeyboard
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.theme.TextSize

/**
 * 键盘二级页：管键盘本身——尺寸（高度、全面屏适配与两个角）、按键（震动、键面字号、气泡、符号面板布局）、
 * 手势（滑行、上滑、空格挪光标、长按空格说话、换语言保留中文），另有游戏键盘一页。改了马上写设置，开着的键盘跟着重建。
 */
class KeyboardSettingsActivity : PageActivity() {
    override val title = R.string.page_keyboard

    override fun content(): List<View> {
        val settings = Settings.load(this)
        return listOf(
            ui.group(
                getString(R.string.section_size),
                listOf(
                    ui.slider(
                        R.string.height_title, null,
                        Settings.HEIGHT_MIN, Settings.HEIGHT_MAX, settings.heightPercent, step = 1,
                        format = { "$it%" },
                    ) { prefs.edit().putInt(Settings.KEY_HEIGHT, it).apply() },
                    ui.toggle(R.string.fullscreen_title, null, settings.fullscreenAdapt) {
                        prefs.edit().putBoolean(Settings.KEY_FULLSCREEN, it).apply()
                        rebuild()
                    },
                ) + bottomPickers(settings),
                getString(R.string.height_note) + "\n" + getString(R.string.fullscreen_note),
            ),
            ui.group(
                getString(R.string.section_keys),
                listOfNotNull(
                    hapticRow(settings),
                    ui.toggle(R.string.key_sound_title, R.string.key_sound_note, settings.keySound) {
                        val editor = prefs.edit().putBoolean(Settings.KEY_KEY_SOUND, it)
                        editor.putBoolean(Settings.KEY_HAPTIC, false)
                        editor.apply()
                        rebuild()
                    },
                    if (settings.keySound) ui.picker(
                        R.string.key_sound_style_title,
                        settings.keySoundStyle.label,
                        Settings.KeySoundStyle.entries.map { it.label },
                        Settings.KeySoundStyle.entries.indexOf(settings.keySoundStyle),
                    ) { index ->
                        prefs.edit().putString(Settings.KEY_KEY_SOUND_STYLE, Settings.KeySoundStyle.entries[index].name).apply()
                    } else null,
                    ui.slider(
                        R.string.key_text_size_title, null,
                        1, 50, settings.keyFontSize, step = 1,
                        format = { it.toString() + "sp" },
                    ) {
                        prefs.edit().putInt(Settings.KEY_KEY_FONT_SIZE, it).apply()
                    },
                    ui.picker(
                        "键盘字体",
                        settings.keyboardFontFamily.label,
                        Settings.FontFamily.entries.map { it.label },
                        Settings.FontFamily.entries.indexOf(settings.keyboardFontFamily),
                    ) { index ->
                        prefs.edit().putString(Settings.KEY_KEYBOARD_FONT_FAMILY, Settings.FontFamily.entries[index].name).apply()
                        rebuild()
                    },
                    ui.toggle(R.string.popup_title, R.string.popup_note, settings.keyPopup) {
                        prefs.edit().putBoolean(Settings.KEY_POPUP, it).apply()
                    },
                    ui.toggle(R.string.letter_key_popup_title, R.string.letter_key_popup_note, settings.letterKeyPopup) {
                        prefs.edit().putBoolean(Settings.KEY_LETTER_KEY_POPUP, it).apply()
                    },
                    arrangementPicker(settings),
                ),
                footer = getString(R.string.arrangement_note),
            ),
            ui.group(
                R.string.section_gestures,
                ui.toggle(R.string.swipe_input_title, R.string.swipe_input_note, settings.swipeInput) {
                    prefs.edit().putBoolean(Settings.KEY_SWIPE_INPUT, it).apply()
                },
                ui.toggle(R.string.flick_symbols_title, R.string.flick_symbols_note, settings.flickSymbols) {
                    prefs.edit().putBoolean(Settings.KEY_FLICK_SYMBOLS, it).apply()
                },
                ui.toggle(R.string.long_press_upper_title, R.string.long_press_upper_note, settings.longPressUpper) {
                    prefs.edit().putBoolean(Settings.KEY_LONG_PRESS_UPPER, it).apply()
                },
                ui.toggle(R.string.flick_clear_title, R.string.flick_clear_note, settings.flickClear) {
                    prefs.edit().putBoolean(Settings.KEY_FLICK_CLEAR, it).apply()
                },
                ui.toggle(R.string.space_cursor_title, R.string.space_cursor_note, settings.spaceCursor) {
                    prefs.edit().putBoolean(Settings.KEY_SPACE_CURSOR, it).apply()
                },
                ui.toggle(R.string.keyboard_candidate_swipe_title, R.string.keyboard_candidate_swipe_note, settings.keyboardCandidateSwipe) { enabled ->
                    prefs.edit()
                        .putBoolean(Settings.KEY_KEYBOARD_CANDIDATE_SWIPE, enabled)
                        .putBoolean(Settings.KEY_KEYBOARD_HANDWRITING, false)
                        .putBoolean(Settings.KEY_KEYBOARD_HANDWRITING_WORDS, false)
                        .apply()
                    rebuild()
                },
                ui.toggle(R.string.keyboard_handwriting_title, R.string.keyboard_handwriting_note, settings.keyboardHandwriting) { enabled ->
                    prefs.edit()
                        .putBoolean(Settings.KEY_KEYBOARD_HANDWRITING, enabled)
                        .putBoolean(Settings.KEY_KEYBOARD_CANDIDATE_SWIPE, false)
                        .putBoolean(Settings.KEY_KEYBOARD_HANDWRITING_WORDS, false)
                        .apply()
                    rebuild()
                },
                ui.toggle(R.string.voice_hold_space_title, R.string.voice_hold_space_note, settings.voiceHoldSpace) {
                    prefs.edit().putBoolean(Settings.KEY_VOICE_HOLD_SPACE, it).apply()
                },
                ui.toggle(R.string.keep_chinese_title, R.string.keep_chinese_note, settings.keepChinese) {
                    prefs.edit().putBoolean(Settings.KEY_KEEP_CHINESE, it).apply()
                },
            ),
            ui.group(
                "按得更准",
                listOf(
                    ui.toggle(
                        "启用按得更准",
                        "学习个人触点偏移，并根据拼音前缀与本机纠错记录微调相邻按键命中区。学习数据只保存在本机。",
                        TouchAccuracyLearner.isEnabled(this),
                        null,
                    ) { enabled -> TouchAccuracyLearner.setEnabled(this, enabled) },
                    ui.link("重置学习数据", "清除触点偏移、按键转移和纠错统计") {
                        AlertDialog.Builder(this)
                            .setTitle("重置学习数据")
                            .setMessage("将清除本机积累的触点偏移和误触纠错记录，不会影响其他输入法设置。")
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton("重置") { _, _ -> TouchAccuracyLearner.reset(this) }
                            .show()
                    },
                ),
                footer = "输入时逐步校准触点偏移；连续删除并改按相邻键会作为纠错样本。关闭后停止学习与自适应。",
            ),
            ui.group(
                "自定义按键与手势",
                listOf(
                    customGestureKeyPicker(settings),
                    customGestureActionPicker(
                        "按键上滑", Settings.KEY_CUSTOM_GESTURE_UP,
                        displayedGestureAction(settings, effectiveGestureKeys(settings).firstOrNull() ?: "NONE", upward = true),
                        effectiveGestureKeys(settings).firstOrNull() ?: "NONE",
                    ),
                    customGestureActionPicker(
                        "按键下滑", Settings.KEY_CUSTOM_GESTURE_DOWN,
                        displayedGestureAction(settings, effectiveGestureKeys(settings).firstOrNull() ?: "NONE", upward = false),
                        effectiveGestureKeys(settings).firstOrNull() ?: "NONE",
                    ),
                ),
                footer = "先选择要配置的按键，再分别设置上滑和下滑动作。选择“沿用默认”不会覆盖该按键原有行为。",
            ),
            ui.group(
                null,
                ui.link(R.string.page_game_keyboard, getString(if (GameKeyboard.load(this).enabled) R.string.value_on else R.string.value_off)) {
                    startActivity(Intent(this, GameKeyboardActivity::class.java))
                },
            ),
        )
    }

    // 从游戏键盘页回来，右边的开关状态跟着变
    override fun onRestart() {
        super.onRestart()
        rebuild()
    }

    /** 震动开关与强度合成一个分段：关 / 轻 / 标准 / 重；关掉时强度保留，再打开回到原来的。 */
    private fun hapticRow(settings: Settings): View {
        val options = listOf(getString(R.string.value_off)) + HapticStrength.entries.map { getString(it.label) }
        val selected = if (settings.haptic) settings.hapticStrength.ordinal + 1 else 0
        return ui.segmentedRow(R.string.haptic_title, options, selected) { index ->
            val editor = prefs.edit().putBoolean(Settings.KEY_HAPTIC, index > 0)
            if (index > 0) {
                editor.putString(Settings.KEY_HAPTIC_STRENGTH, HapticStrength.entries[index - 1].key)
                editor.putBoolean(Settings.KEY_KEY_SOUND, false)
            }
            editor.apply()
            rebuild()
        }
    }

    private data class GestureKeyOption(val id: String, val label: String)

    private fun gestureKeyOptions(): List<GestureKeyOption> = buildList {
        add(GestureKeyOption("NONE", "不指定"))
        add(GestureKeyOption("SPACE", "空格键"))
        add(GestureKeyOption("ENTER", "回车键"))
        add(GestureKeyOption("BACKSPACE", "删除键"))
        add(GestureKeyOption("SYMBOLS", "符号键"))
        add(GestureKeyOption("SHIFT", "Shift 键"))
        add(GestureKeyOption("LANGUAGE", "中英文切换键"))
        ('A'..'Z').forEach { add(GestureKeyOption("LETTER_$it", "$it 键")) }
    }

    /** 已有固定按键手势时，默认把它作为当前配置对象显示，避免页面重开后落回“不指定”。 */
    private fun effectiveGestureKeys(settings: Settings): Set<String> {
        val stored = settings.customGestureKey.split(',').map(String::trim).filter { it.isNotEmpty() && it != "NONE" }.toSet()
        if (stored.isNotEmpty()) return stored
        return listOf(
            "SPACE" to (settings.spaceSwipeUp to settings.spaceSwipeDown),
            "ENTER" to (settings.enterSwipeUp to settings.enterSwipeDown),
            "BACKSPACE" to (settings.backspaceSwipeUp to settings.backspaceSwipeDown),
            "SYMBOLS" to (settings.symbolsSwipeUp to settings.symbolsSwipeDown),
        ).firstOrNull { (_, actions) ->
            actions.first != Settings.GestureAction.DEFAULT || actions.second != Settings.GestureAction.DEFAULT
        }?.first?.let(::setOf) ?: emptySet()
    }

    /** 设置栏显示所选按键真正生效的动作：自定义动作优先；沿用默认时回退到该键原有手势。 */
    private fun displayedGestureAction(settings: Settings, selectedKey: String, upward: Boolean): Settings.GestureAction {
        val custom = if (settings.customGestureKey.split(',').map(String::trim).contains(selectedKey)) {
            if (upward) settings.customGestureUp else settings.customGestureDown
        } else {
            Settings.GestureAction.DEFAULT
        }
        if (custom != Settings.GestureAction.DEFAULT) return custom

        val builtIn = when (selectedKey) {
            "SPACE" -> if (upward) settings.spaceSwipeUp else settings.spaceSwipeDown
            "ENTER" -> if (upward) settings.enterSwipeUp else settings.enterSwipeDown
            "BACKSPACE" -> if (upward) settings.backspaceSwipeUp else settings.backspaceSwipeDown
            "SYMBOLS" -> if (upward) settings.symbolsSwipeUp else settings.symbolsSwipeDown
            else -> Settings.GestureAction.DEFAULT
        }
        if (builtIn != Settings.GestureAction.DEFAULT) return builtIn

        // 同步显示键盘实际提供的内置手势，避免设置栏显示“沿用默认”却看不到真实动作。
        return when {
            selectedKey == "BACKSPACE" && settings.flickClear && upward -> Settings.GestureAction.CLEAR_ALL
            selectedKey == "BACKSPACE" && settings.flickClear && !upward -> Settings.GestureAction.RESTORE_CLEAR
            selectedKey == "SPACE" && !upward -> Settings.GestureAction.OPEN_CLIPBOARD
            selectedKey.startsWith("LETTER_") && !upward -> when (selectedKey.removePrefix("LETTER_")) {
                "Z" -> Settings.GestureAction.SELECT_ALL
                "X" -> Settings.GestureAction.CUT
                "C" -> Settings.GestureAction.COPY
                "V" -> Settings.GestureAction.PASTE
                else -> Settings.GestureAction.DEFAULT
            }
            else -> Settings.GestureAction.DEFAULT
        }
    }

    private fun customGestureKeyPicker(settings: Settings): View {
        val options = gestureKeyOptions()
        val selectedKeys = effectiveGestureKeys(settings)
        val selectedLabels = selectedKeys.mapNotNull { id -> options.firstOrNull { it.id == id }?.label }
        val selectedText = selectedLabels.takeIf { it.isNotEmpty() }?.joinToString("、") ?: "未选择"
        return ui.picker("选择自定义按键（可多选）", selectedText, options.map { it.label }, 0) { index ->
            val id = options[index].id
            val updated = selectedKeys.toMutableSet().apply {
                if (id == "NONE") clear() else {
                    remove("NONE")
                    if (!add(id)) remove(id)
                }
            }
            prefs.edit().putString(Settings.KEY_CUSTOM_GESTURE_KEY, updated.takeIf { it.isNotEmpty() }?.joinToString(",") ?: "NONE").apply()
            rebuild()
        }
    }

    private fun customGestureActionPicker(
        title: String,
        key: String,
        current: Settings.GestureAction,
        selectedKey: String,
    ): View {
        val options = Settings.GestureAction.entries
        return ui.picker(title, current.label, options.map { it.label }, options.indexOf(current)) { index ->
            prefs.edit()
                .putString(key, options[index].name)
                .apply()
            rebuild()
        }
    }

    /** 全面屏底栏左右两个角放什么；关着全面屏适配就不显示。 */
    private fun bottomPickers(settings: Settings): List<View> {
        if (!settings.fullscreenAdapt) return emptyList()
        return listOf(
            bottomPicker(R.string.bottom_left, Settings.KEY_BOTTOM_LEFT, settings.bottomLeft, Settings.KEY_BOTTOM_RIGHT, settings.bottomRight),
            bottomPicker(R.string.bottom_right, Settings.KEY_BOTTOM_RIGHT, settings.bottomRight, Settings.KEY_BOTTOM_LEFT, settings.bottomLeft),
        )
    }

    private fun bottomPicker(title: Int, key: String, current: BottomAction, otherKey: String, other: BottomAction): View {
        val options = BottomAction.entries
        return ui.picker(title, getString(current.label), options.map { getString(it.label) }, options.indexOf(current)) { index ->
            val picked = options[index]
            val editor = prefs.edit().putString(key, picked.name)
            // 两边不能一样：选了另一边正放着的，就把这边原来的换过去
            if (picked == other && picked != BottomAction.NONE) editor.putString(otherKey, current.name)
            editor.apply()
            rebuild()
        }
    }

    /** 符号面板的排法：默认一套不动，另一套改了几个键的位置（见 [Settings.Arrangement]），键盘功能面板里也能切。 */
    private fun arrangementPicker(settings: Settings): View {
        val names = listOf(R.string.arrangement_standard, R.string.arrangement_left_thumb).map(::getString)
        val selected = settings.arrangement.ordinal
        return ui.picker(R.string.arrangement_title, names[selected], names, selected) {
            prefs.edit().putString(Settings.KEY_ARRANGEMENT, Settings.Arrangement.entries[it].name).apply()
            rebuild()
        }
    }
}
