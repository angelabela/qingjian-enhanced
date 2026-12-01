package app.qingjian.inputmethod.settings.page

import android.view.View
import app.qingjian.inputmethod.R
import app.qingjian.inputmethod.scan.ScanPreferences

/** 扫码模式、自动回车与成功震动的独立设置页。 */
class ScanSettingsActivity : PageActivity() {
    override val title = R.string.page_scan_settings

    override fun content(): List<View> {
        val prefs = getSharedPreferences(ScanPreferences.PREFS, MODE_PRIVATE)
        val mode = prefs.getString(ScanPreferences.KEY_MODE, ScanPreferences.MODE_FULL)
        val rows = listOf(
            ui.input(
                R.string.scan_prefix_title,
                prefs.getString(ScanPreferences.KEY_PREFIX, "").orEmpty(),
                prefs.getString(ScanPreferences.KEY_PREFIX, "").orEmpty(),
                secret = false,
            ) { value ->
                prefs.edit().putString(ScanPreferences.KEY_PREFIX, value.trim()).apply()
                rebuild()
            },
            ui.toggle(
                "悬浮扫码",
                "在当前应用上方显示可移动、可缩放的扫码窗口",
                mode == ScanPreferences.MODE_FLOATING,
                null,
            ) { enabled ->
                prefs.edit().putString(
                    ScanPreferences.KEY_MODE,
                    if (enabled) ScanPreferences.MODE_FLOATING else ScanPreferences.MODE_FULL,
                ).apply()
                if (!enabled) {
                    // 关闭悬浮扫码开关时，立即结束已运行的前台相机服务与两个悬浮窗口。
                    stopService(android.content.Intent(this, app.qingjian.inputmethod.scan.ScanOverlayService::class.java)
                        .setAction(app.qingjian.inputmethod.scan.ScanOverlayService.ACTION_STOP))
                }
                rebuild()
            },
            ui.toggle(
                R.string.scan_auto_enter_title,
                R.string.scan_auto_enter_note,
                prefs.getBoolean(ScanPreferences.KEY_AUTO_ENTER, false),
            ) { prefs.edit().putBoolean(ScanPreferences.KEY_AUTO_ENTER, it).apply() },
            ui.toggle(
                R.string.scan_vibrate_title,
                R.string.scan_vibrate_note,
                prefs.getBoolean(ScanPreferences.KEY_VIBRATE, true),
            ) { prefs.edit().putBoolean(ScanPreferences.KEY_VIBRATE, it).apply() },
        )
        val v2Preview = ui.entry(
            app.qingjian.inputmethod.panel.base.PanelIcons.Icon.QR_SCAN,
            "新版悬浮扫码 · V2 预览",
            "独立测试",
            muted = true,
        ) {
            startActivity(android.content.Intent(this, app.qingjian.inputmethod.scan.v2.ScannerV2EntryActivity::class.java))
        }
        return listOf(
            ui.group(null, rows, getString(R.string.scan_settings_note)),
            ui.group("新版功能预览", listOf(v2Preview), "仅测试新版悬浮入口；不会启动相机，也不会影响旧版扫码功能。"),
        )
    }}
