package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.RectF
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.panel.base.PanelIcons.Icon
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.theme.Palette

/** Wi-Fi utility rendered inside the IME. Focused fields receive keys from Qingjian's existing keyboard. */
@SuppressLint("ViewConstructor")
class WifiPanel(context: Context, palette: Palette, actions: PanelActions, headerHeight: Float) :
    PanelView(context, palette, actions, headerHeight) {
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val density = resources.displayMetrics.density
    private val ssidRect = RectF()
    private val passwordRect = RectF()
    private val connectRect = RectF()
    private val rows = mutableListOf<Pair<ScanResult, RectF>>()
    private var ssid = ""
    private var password = ""
    private var editingPassword = true
    private var passwordExpanded = false
    private var shifted = false
    private var status = "选择附近网络，或点网络名称输入 SSID"
    private var security = "WPA2"

    init {
        refreshNetworks()
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestFocus()
    }

    private fun dp(value: Float) = value * density

    private fun refreshNetworks() {
        rows.clear()
        val manager = wifi
        if (manager == null) {
            status = "无法访问系统 Wi-Fi 服务"
            invalidate()
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            status = "当前 Android 版本不支持应用内网络建议"
            invalidate()
            return
        }
        val hasLocation = context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasNearby = Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(android.Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
        if (!hasLocation || !hasNearby) {
            status = "点击右上角刷新，授权后扫描附近 Wi-Fi"
            invalidate()
            return
        }
        runCatching { manager.startScan() }
        val results = runCatching { manager.scanResults }.getOrElse {
            status = "读取 Wi-Fi 列表失败：请检查系统定位开关"
            emptyList()
        }
        results.distinctBy { it.SSID }.filter { it.SSID.isNotBlank() }
            .sortedByDescending { it.level }.take(3).forEach { rows += it to RectF() }
        status = if (rows.isEmpty()) "暂时没有可见网络；可手动输入 SSID" else "选择网络后，在下方输入密码"
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        drawHeader(canvas, null, rightIcon = Icon.SEARCH)
        val left = dp(12f)
        val right = width - dp(12f)
        var y = headerHeight + dp(8f)
        ink.textStart(canvas, "附近 Wi-Fi", 13f, palette.text, left, y + dp(7f), right - left)
        y += dp(22f)
        val reservedHeight = if (passwordExpanded) 180f else 135f
        val visibleRows = ((height - headerHeight - dp(reservedHeight)) / dp(32f)).toInt().coerceIn(0, 3)
        rows.take(visibleRows).forEach { (result, rect) ->
            rect.set(left, y, right, y + dp(29f))
            ink.round(canvas, rect, 9f, if (ssid == result.SSID) palette.keyShadow else palette.surface)
            ink.icon(canvas, Icon.WIFI, left + dp(15f), rect.centerY(), 17f, palette.text)
            ink.textStart(canvas, result.SSID, 12f, palette.text, left + dp(31f), rect.centerY() + dp(4f), right - left - dp(80f))
            val strength = if (result.level >= -55) "强" else if (result.level >= -70) "中" else "弱"
            ink.text(canvas, strength, 10f, palette.gloss, right - dp(18f), rect.centerY() + dp(4f))
            y += dp(32f)
        }
        y += dp(3f)
        ssidRect.set(left, y, right, y + dp(34f))
        ink.round(canvas, ssidRect, 9f, palette.surface)
        ink.textStart(canvas, ssid.ifBlank { "SSID · 点此手动输入网络名称" }, 12f, if (ssid.isBlank()) palette.gloss else palette.text, left + dp(10f), ssidRect.centerY() + dp(4f), right - left - dp(20f))
        y += dp(40f)
        if (passwordExpanded) {
            passwordRect.set(left, y, right, y + dp(36f))
            ink.round(canvas, passwordRect, 9f, palette.surface)
            ink.textStart(canvas, password.ifBlank { "密码（明文）· 点击后使用青简键盘输入" }, 12f, if (password.isBlank()) palette.gloss else palette.text, left + dp(10f), passwordRect.centerY() + dp(4f), right - left - dp(20f))
            y += dp(42f)
            connectRect.set(left, y, right, y + dp(36f))
            ink.round(canvas, connectRect, 12f, palette.brand)
            ink.text(canvas, "提交自动连接请求", 13f, palette.onBrand, connectRect.centerX(), connectRect.centerY() + dp(4f))
            y += dp(42f)
        } else {
            passwordRect.setEmpty()
            connectRect.setEmpty()
            ink.textStart(canvas, "点击上方 Wi-Fi 网络，展开明文密码输入框", 10f, palette.gloss, left, y + dp(4f), right - left)
            y += dp(20f)
        }
        ink.textStart(canvas, status, 10f, palette.gloss, left, y + dp(3f), right - left)
        ink.textStart(canvas, if (editingPassword) "青简键盘输入目标：Wi-Fi 密码" else "青简键盘输入目标：SSID", 9f, palette.brand, left, height - dp(10f), right - left)
    }

    override fun onTap(x: Float, y: Float) {
        if (isRightIcon(x, y)) {
            val hasLocation = context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            val hasNearby = Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(android.Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED
            if (!hasLocation || !hasNearby) actions.requestWifiPermission() else refreshNetworks()
            return
        }
        rows.firstOrNull { it.second.contains(x, y) }?.let { (result, _) ->
            ssid = result.SSID
            security = when {
                result.capabilities.contains("EAP") || result.capabilities.contains("IEEE8021X") -> "ENTERPRISE"
                result.capabilities.contains("SAE") -> "WPA3"
                result.capabilities.contains("OWE") -> "OWE"
                result.capabilities.contains("WEP") -> "WEP"
                result.capabilities.contains("WPA") -> "WPA2"
                else -> "OPEN"
            }
            editingPassword = true
            passwordExpanded = true
            requestFocus()
            invalidate()
            return
        }
        when {
            ssidRect.contains(x, y) -> { editingPassword = false; passwordExpanded = true }
            passwordRect.contains(x, y) -> { editingPassword = true; passwordExpanded = true }
            connectRect.contains(x, y) -> submitSuggestion()
        }
        requestFocus()
        invalidate()
    }

    /** Consume internal typing so password characters never reach the host app's InputConnection. */
    fun handleInternalKey(key: Key): Boolean {
        when (key) {
            is Key.Letter -> append(if (shifted) key.char.uppercaseChar().toString() else key.char.toString())
            is Key.Digit -> append(key.digit.toString())
            is Key.Zhuyin -> append(key.label)
            is Key.Text -> if (key.text.isNotEmpty()) append(key.text)
            is Key.Space -> append(" ")
            Key.Backspace -> {
                if (editingPassword && password.isNotEmpty()) password = password.dropLast(1)
                else if (!editingPassword && ssid.isNotEmpty()) ssid = ssid.dropLast(1)
            }
            Key.Shift -> shifted = !shifted
            Key.Clear -> { if (editingPassword) password = "" else ssid = "" }
            is Key.Enter -> {
                if (!editingPassword) editingPassword = true else submitSuggestion()
            }
            Key.Tab, Key.TabWide, Key.TabPrevious -> editingPassword = !editingPassword
            is Key.NumberPage, is Key.SymbolPage, is Key.Letters, is Key.Symbols -> return false
            Key.Language -> return false
            else -> return true
        }
        invalidate()
        return true
    }

    private fun append(value: String) {
        if (editingPassword) password += value else ssid += value
        shifted = false
    }

    private fun submitSuggestion() {
        val manager = wifi
        if (manager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            status = "此 Android 版本无法通过应用提交 Wi-Fi 自动连接请求"
            invalidate()
            return
        }
        if (ssid.isBlank()) {
            status = "请先选择或输入 Wi-Fi 名称"
            invalidate()
            return
        }
        val open = security == "OPEN" || security == "OWE"
        if (!open && password.length !in 8..63) {
            status = "WPA 密码通常需要 8–63 个字符"
            invalidate()
            return
        }
        if (security == "WEP") {
            status = "WEP 网络不支持此自动连接方式，请使用系统网络管理"
            invalidate()
            return
        }
        val suggestion = runCatching {
            val builder = WifiNetworkSuggestion.Builder().setSsid(ssid)
            when (security) {
                "OPEN" -> Unit
                "OWE" -> {
                    check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) { "当前 Android 版本不支持增强开放网络" }
                    builder.setIsEnhancedOpen(true)
                }
                "WPA3" -> builder.setWpa3Passphrase(password)
                else -> builder.setWpa2Passphrase(password)
            }
            builder.build()
        }.getOrElse {
            status = "网络参数无效，请检查密码和加密类型"
            invalidate()
            return
        }
        val result = runCatching { manager.addNetworkSuggestions(listOf(suggestion)) }.getOrElse {
            status = "提交失败：${it.message ?: "系统拒绝"}"
            invalidate()
            return
        }
        status = when (result) {
            WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS -> "已提交「$ssid」，由 Android 在后台评估并连接"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE -> "「$ssid」已提交过；系统可能已保存该网络建议"
            else -> "Android 未接受请求（$result）；请检查 Wi-Fi 权限和系统策略"
        }
        invalidate()
        actions.toast(status)
    }
}
