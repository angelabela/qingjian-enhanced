package app.qingjian.inputmethod.settings.page

import android.content.Intent
import android.view.View
import app.qingjian.inputmethod.R
import app.qingjian.inputmethod.core.store.SettingChoices
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.clipboard.UsageAccess

/** 剪贴板二级页：记不记录、最多存多少条、代码高亮，底下是局域网同步的入口。 */
class ClipboardSettingsActivity : PageActivity() {
    override val title = R.string.section_clipboard

    override fun content(): List<View> {
        val settings = Settings.load(this)
        val rows = mutableListOf<View>(
            ui.toggle(R.string.record_clipboard_title, null, settings.recordClipboard) {
                prefs.edit().putBoolean(Settings.KEY_RECORD_CLIPBOARD, it).apply()
                rebuild()
            },
        )
        if (settings.recordClipboard) {
            rows += limitPicker(settings)
            rows += ui.toggle(R.string.code_highlight_title, R.string.code_highlight_note, settings.codeHighlight) {
                prefs.edit().putBoolean(Settings.KEY_CODE_HIGHLIGHT, it).apply()
            }
            val sourcePrefs = getSharedPreferences("clipboard_source_metadata", MODE_PRIVATE)
            val sourceTracking = sourcePrefs.getBoolean("source_tracking_enabled", true)
            rows += ui.toggle("记录剪贴板来源", "仅本机推断复制来源，保存来源名称与把握度；关闭后不读取使用情况统计。", sourceTracking, null) {
                sourcePrefs.edit().putBoolean("source_tracking_enabled", it).apply()
                rebuild()
            }
            if (sourceTracking) {
                rows += ui.link(
                    "开启「使用情况访问」",
                    if (UsageAccess.granted(this)) "已授权；可尝试识别复制时的前台 App" else "未授权时仅用内容特征和当前输入框做低把握度推断",
                ) { UsageAccess.openSettings(this) }
            }
        }
        val pasteEnter = prefs.getBoolean(Settings.KEY_CLIPBOARD_PASTE_ENTER, false)
        val pasteNextCell = prefs.getBoolean(Settings.KEY_CLIPBOARD_PASTE_NEXT_CELL, false)
        rows += ui.toggle(R.string.clipboard_paste_enter_title, R.string.clipboard_paste_enter_note, pasteEnter) {
            prefs.edit()
                .putBoolean(Settings.KEY_CLIPBOARD_PASTE_ENTER, it)
                .putBoolean(Settings.KEY_CLIPBOARD_PASTE_NEXT_CELL, false)
                .apply()
            rebuild()
        }
        rows += ui.toggle(R.string.clipboard_paste_next_cell_title, R.string.clipboard_paste_next_cell_note, pasteNextCell) {
            prefs.edit()
                .putBoolean(Settings.KEY_CLIPBOARD_PASTE_NEXT_CELL, it)
                .putBoolean(Settings.KEY_CLIPBOARD_PASTE_ENTER, false)
                .apply()
            rebuild()
        }
        return listOf(
            ui.group(null, rows, getString(R.string.record_clipboard_note)),
            ui.group(
                null,
                ui.link(R.string.page_clipboard_sync, null) { startActivity(Intent(this, ClipboardSyncActivity::class.java)) },
            ),
        )
    }

    /** 最多存多少条；改小了下次记的时候丢最旧的。 */
    private fun limitPicker(settings: Settings): View {
        val limits = SettingChoices.clipboardLimits
        val selected = limits.indexOf(settings.clipboardLimit).coerceAtLeast(0)
        return ui.picker(
            R.string.clipboard_limit, getString(R.string.clipboard_limit_value, limits[selected]),
            limits.map { getString(R.string.clipboard_limit_value, it) }, selected,
        ) {
            prefs.edit().putInt(Settings.KEY_CLIPBOARD_LIMIT, limits[it]).apply()
            rebuild()
        }
    }
}
