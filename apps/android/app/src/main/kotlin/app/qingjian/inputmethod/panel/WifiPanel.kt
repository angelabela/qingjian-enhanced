package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.wifi.ScanResult
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import app.qingjian.inputmethod.keyboard.KeyboardView
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.theme.Palette

/** Wi-Fi utility below the shared IME toolbar. All text entry stays inside Qingjian. */
@SuppressLint("ViewConstructor")
class WifiPanel(
    context: Context,
    palette: Palette,
    actions: PanelActions,
    headerHeight: Float,
    private val onKeyboardRequested: () -> Unit = {},
) :
    PanelView(context, palette, actions, headerHeight) {

    private data class NetworkRow(
        val result: ScanResult,
        val bounds: RectF = RectF(),
        val passwordBounds: RectF = RectF(),
        val pasteBounds: RectF = RectF(),
        val copyBounds: RectF = RectF(),
        val connectBounds: RectF = RectF(),
    )
    private data class SavedNetworkRow(
        val config: WifiConfiguration,
        val bounds: RectF = RectF(),
    )

    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val density = resources.displayMetrics.density
    private val networkRows = mutableListOf<NetworkRow>()
    private val savedRows = mutableListOf<SavedNetworkRow>()
    private val savedEmptyBounds = RectF()
    private val viewport = RectF()
    private val refreshBounds = RectF()
    private val manualSsidBounds = RectF()
    private val manualPasswordBounds = RectF()
    private val manualPasteBounds = RectF()
    private val manualCopyBounds = RectF()
    private val manualConnectBounds = RectF()
    private val signalPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val networkScroll = scrollable(horizontal = false, friction = 0.012f) { x, y ->
        viewport.contains(x, y)
    }

    private var ssid = ""
    private var password = ""
    private var editingPassword = true
    private var shifted = false
    private var selectedAll = false
    private var inputActive = false
    private var security = "WPA2"
    private var selectedSsid: String? = null
    private var connectedSsid: String? = null
    private var status = "正在读取附近 Wi-Fi…"
    private var contentHeight = 0f

    override val hasHeader: Boolean = false

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        refreshNetworks()
    }

    private fun dp(value: Float) = value * density

    @Suppress("DEPRECATION")
    private fun readConnectedSsid(): String? {
        val raw = runCatching { wifi?.connectionInfo?.ssid }.getOrNull()
            ?.takeUnless { it.isNullOrBlank() || it == WifiManager.UNKNOWN_SSID }
            ?: return null
        return raw.removeSurrounding("\"").takeUnless { it.isBlank() }
    }

    private fun refreshNetworks() {
        val manager = wifi
        if (manager == null) {
            status = "无法访问系统 Wi-Fi 服务"
            invalidate()
            return
        }
        connectedSsid = readConnectedSsid()
        if (context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            status = "需要位置权限读取附近 Wi-Fi；点击右上角刷新并授权"
            invalidate()
            return
        }

        readSystemSavedNetworks(manager)
        runCatching { manager.startScan() }
        val results = runCatching { manager.scanResults }.getOrElse {
            status = "读取 Wi-Fi 列表失败，请检查系统定位开关"
            emptyList()
        }
        networkRows.clear()
        results.asSequence()
            .filter { it.SSID.isNotBlank() }
            .distinctBy { it.SSID }
            .sortedByDescending { it.level }
            .forEach { networkRows += NetworkRow(it) }
        status = when {
            networkRows.isNotEmpty() -> "点击附近网络展开密码框；列表可上下滑动"
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && savedRows.isEmpty() ->
                "Android 10+ 限制第三方应用读取系统已保存网络；仍可扫描附近网络或手动输入"
            else -> "暂时没有可见网络；可在下方查看系统已保存网络或手动输入 SSID"
        }
        networkScroll.reset()
        invalidate()
    }

    /** Best-effort: Android 10+ may return only app-owned configurations or an empty list. */
    @Suppress("DEPRECATION", "MissingPermission")
    private fun readSystemSavedNetworks(manager: WifiManager) {
        savedRows.clear()
        val configs = runCatching { manager.configuredNetworks.orEmpty() }.getOrDefault(emptyList())
        configs.asSequence()
            .filter { !it.SSID.isNullOrBlank() && it.SSID != "<unknown ssid>" }
            .distinctBy { it.SSID.removeSurrounding("\\\"") }
            .sortedBy { it.SSID }
            .forEach { savedRows += SavedNetworkRow(it) }
    }

    private fun savedSsid(config: WifiConfiguration): String =
        config.SSID.orEmpty().removeSurrounding("\\\"")

    private fun savedSecurity(config: WifiConfiguration): String = when {
        config.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA_EAP) ||
            config.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.IEEE8021X) -> "EAP"
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            config.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.SAE) -> "WPA3"
        config.wepKeys?.any { !it.isNullOrBlank() } == true -> "WEP"
        config.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.WPA_PSK) -> "WPA2"
        else -> "OPEN"
    }

    @Suppress("DEPRECATION", "MissingPermission")
    private fun connectSaved(row: SavedNetworkRow) {
        val manager = wifi ?: return
        val name = savedSsid(row.config)
        if (name.isBlank()) return
        if (connectedSsid == name) {
            status = "「$name」已经是当前连接的 Wi-Fi"
            invalidate()
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val accepted = runCatching {
                manager.enableNetwork(row.config.networkId, true) && manager.reconnect()
            }.getOrDefault(false)
            status = if (accepted) "已请求连接「$name」" else "系统拒绝连接「$name」"
            invalidate()
            return
        }
        val kind = savedSecurity(row.config)
        if (kind == "EAP" || kind == "WEP") {
            status = "「$name」是 $kind 网络；Android 不允许青简直接读取系统保存的凭据"
            invalidate()
            return
        }
        val passphrase = row.config.preSharedKey?.removeSurrounding("\\\"")
            ?.takeIf { it.isNotBlank() && it != "*" }
        if (kind != "OPEN" && passphrase == null) {
            status = "「$name」已保存在系统中，但 Android 10+ 不向第三方应用开放保存的密码或强制连接接口"
            invalidate()
            return
        }
        val suggestion = runCatching {
            val builder = WifiNetworkSuggestion.Builder().setSsid(name)
            when (kind) {
                "WPA3" -> builder.setWpa3Passphrase(passphrase!!)
                "WPA2" -> builder.setWpa2Passphrase(passphrase!!)
            }
            builder.build()
        }.getOrElse {
            status = "无法提交「$name」的连接请求"
            invalidate()
            return
        }
        val result = runCatching { manager.addNetworkSuggestions(listOf(suggestion)) }.getOrDefault(-1)
        status = if (result == WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS) {
            "已向 Android 提交「$name」；系统决定是否自动连接"
        } else {
            "Android 未接受「$name」的连接请求（$result）"
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = dp(14f)
        val right = width - dp(14f)
        val top = dp(8f)

        // The real IME toolbar remains visible above this panel; no duplicate Wi-Fi title/header.
        val connectedText = connectedSsid?.let { "已连接：$it" } ?: "当前未连接 Wi-Fi"
        ink.textStart(canvas, connectedText, 12f, if (connectedSsid != null) palette.brand else palette.gloss,
            left, top + dp(17f), right - left - dp(64f))
        refreshBounds.set(right - dp(44f), top, right, top + dp(34f))
        ink.round(canvas, refreshBounds, 12f, palette.surface)
        ink.text(canvas, "刷新", 11f, palette.text, refreshBounds.centerX(), refreshBounds.centerY() + dp(4f))

        val viewportTop = dp(44f)
        val viewportBottom = (height - dp(28f)).coerceAtLeast(viewportTop + dp(48f))
        viewport.set(0f, viewportTop, width.toFloat(), viewportBottom)
        canvas.save()
        canvas.clipRect(viewport)

        var contentY = viewportTop + dp(4f) - networkScroll.offset
        ink.textStart(canvas, "附近网络", 11f, palette.gloss, left + dp(2f), contentY + dp(14f), right - left)
        contentY += dp(22f)
        networkRows.forEach { row ->
            row.bounds.set(left, contentY, right, contentY + dp(54f))
            val selected = selectedSsid == row.result.SSID
            val connected = connectedSsid == row.result.SSID
            ink.round(canvas, row.bounds, 12f,
                if (selected) palette.keyShadow else palette.surface)
            val labelColor = if (connected) palette.brand else palette.text
            val band = when (row.result.frequency) {
                in 2400..2500 -> "2.4 GHz"
                in 4900..5924 -> "5 GHz"
                in 5925..7125 -> "6 GHz"
                else -> "频段未知"
            }
            ink.textStart(canvas, band, 9.5f, palette.gloss,
                left + dp(12f), row.bounds.top + dp(17f), right - left - dp(130f))
            ink.textStart(canvas, row.result.SSID + if (connected) "  已连接" else "",
                13f, labelColor, left + dp(12f), row.bounds.top + dp(39f), right - left - dp(130f))
            val level = signalLevel(row.result.level)
            drawSignal(canvas, right - dp(80f), row.bounds.centerY(), level)
            ink.text(canvas, "${row.result.level} dBm", 10f, palette.gloss,
                right - dp(35f), row.bounds.centerY() + dp(4f))

            contentY += dp(58f)
            if (selected) {
                val expansionTop = contentY
                row.passwordBounds.set(left + dp(4f), expansionTop, right - dp(4f), expansionTop + dp(40f))
                ink.round(canvas, row.passwordBounds, 10f, palette.surface)
                val actionWidth = dp(48f)
                row.pasteBounds.set(row.passwordBounds.right - actionWidth * 2 - dp(4f), expansionTop + dp(3f),
                    row.passwordBounds.right - actionWidth - dp(2f), expansionTop + dp(37f))
                row.copyBounds.set(row.passwordBounds.right - actionWidth, expansionTop + dp(3f),
                    row.passwordBounds.right - dp(2f), expansionTop + dp(37f))
                ink.textStart(canvas, password.ifBlank { "输入 Wi-Fi 密码（明文）" },
                    12f, if (password.isBlank()) palette.gloss else palette.text,
                    row.passwordBounds.left + dp(10f), row.passwordBounds.centerY() + dp(4f),
                    row.passwordBounds.width() - actionWidth * 2 - dp(22f))
                drawSmallAction(canvas, row.pasteBounds, "粘贴")
                drawSmallAction(canvas, row.copyBounds, "复制")
                row.connectBounds.set(left + dp(4f), expansionTop + dp(46f), right - dp(4f), expansionTop + dp(82f))
                ink.round(canvas, row.connectBounds, 12f, palette.brand)
                ink.text(canvas, if (connected) "重新提交连接请求" else "连接此 Wi-Fi",
                    13f, palette.onBrand, row.connectBounds.centerX(), row.connectBounds.centerY() + dp(4f))
                contentY += dp(88f)
            }
        }

        ink.textStart(canvas, "系统已保存", 11f, palette.gloss,
            left + dp(2f), contentY + dp(14f), right - left)
        contentY += dp(22f)
        savedRows.forEach { saved ->
            val name = savedSsid(saved.config)
            val connected = connectedSsid == name
            saved.bounds.set(left, contentY, right, contentY + dp(42f))
            ink.round(canvas, saved.bounds, 11f, if (connected) palette.keyShadow else palette.surface)
            ink.textStart(canvas, name + if (connected) "  已连接" else "",
                12.5f, if (connected) palette.brand else palette.text,
                left + dp(12f), saved.bounds.centerY() + dp(4f), right - left - dp(24f))
            contentY += dp(46f)
        }
        if (savedRows.isEmpty()) {
            savedEmptyBounds.set(left, contentY, right, contentY + dp(42f))
            ink.round(canvas, savedEmptyBounds, 10f, palette.surface)
            val emptyText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                "系统已保存列表受 Android 隐私限制" else "系统暂未返回已保存网络"
            ink.text(canvas, emptyText, 10.5f, palette.gloss,
                savedEmptyBounds.centerX(), savedEmptyBounds.centerY() + dp(4f))
            contentY += dp(46f)
        }

        // Hidden networks can still be entered manually; selected visible networks expand inline above.
        if (selectedSsid == null) {
            manualSsidBounds.set(left, contentY + dp(2f), right, contentY + dp(40f))
            ink.round(canvas, manualSsidBounds, 10f, palette.surface)
            ink.textStart(canvas, ssid.ifBlank { "手动输入隐藏网络 SSID" }, 12f,
                if (ssid.isBlank()) palette.gloss else palette.text,
                left + dp(10f), manualSsidBounds.centerY() + dp(4f), right - left - dp(20f))
            contentY += dp(46f)
            if (ssid.isNotBlank()) {
                manualPasswordBounds.set(left, contentY, right, contentY + dp(40f))
                ink.round(canvas, manualPasswordBounds, 10f, palette.surface)
                val actionWidth = dp(48f)
                manualPasteBounds.set(right - actionWidth * 2 - dp(4f), contentY + dp(3f), right - actionWidth - dp(2f), contentY + dp(37f))
                manualCopyBounds.set(right - actionWidth, contentY + dp(3f), right - dp(2f), contentY + dp(37f))
                ink.textStart(canvas, password.ifBlank { "输入 Wi-Fi 密码（明文）" }, 12f,
                    if (password.isBlank()) palette.gloss else palette.text,
                    left + dp(10f), manualPasswordBounds.centerY() + dp(4f),
                    manualPasswordBounds.width() - actionWidth * 2 - dp(22f))
                drawSmallAction(canvas, manualPasteBounds, "粘贴")
                drawSmallAction(canvas, manualCopyBounds, "复制")
                contentY += dp(46f)
                manualConnectBounds.set(left, contentY, right, contentY + dp(36f))
                ink.round(canvas, manualConnectBounds, 12f, palette.brand)
                ink.text(canvas, "提交连接请求", 13f, palette.onBrand,
                    manualConnectBounds.centerX(), manualConnectBounds.centerY() + dp(4f))
                contentY += dp(42f)
            }
        }
        canvas.restore()

        contentHeight = contentY - viewportTop + networkScroll.offset
        networkScroll.max = (contentHeight - viewport.height()).coerceAtLeast(0f)
        ink.textStart(canvas, status, 10f, palette.gloss, left, height - dp(8f), right - left)
    }

    private fun drawSmallAction(canvas: Canvas, bounds: RectF, label: String) {
        ink.round(canvas, bounds, 8f, palette.keyShadow)
        ink.text(canvas, label, 10f, palette.text, bounds.centerX(), bounds.centerY() + dp(3f))
    }

    private fun signalLevel(rssi: Int): Int = when {
        rssi <= -100 -> 0
        rssi >= -55 -> 4
        else -> ((rssi + 100) * 4 / 45).coerceIn(0, 4)
    }

    private fun drawSignal(canvas: Canvas, centerX: Float, centerY: Float, level: Int) {
        val barWidth = dp(3f)
        val gap = dp(2f)
        for (index in 0 until 5) {
            val barHeight = dp(4f + index * 2.4f)
            val left = centerX - dp(18f) + index * (barWidth + gap)
            signalPaint.color = if (index < level + 1) palette.brand else palette.gloss
            canvas.drawRoundRect(left, centerY + dp(9f) - barHeight, left + barWidth,
                centerY + dp(9f), dp(1.5f), dp(1.5f), signalPaint)
        }
    }

    override fun onTap(x: Float, y: Float) {
        if (refreshBounds.contains(x, y)) {
            if (context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                actions.requestWifiPermission()
            } else refreshNetworks()
            return
        }
        savedRows.firstOrNull { viewport.contains(x, y) && it.bounds.contains(x, y) }?.let { saved ->
            connectSaved(saved)
            return
        }
        networkRows.firstOrNull { viewport.contains(x, y) && it.bounds.contains(x, y) }?.let { row ->
            selectedSsid = row.result.SSID
            ssid = row.result.SSID
            security = when {
                row.result.capabilities.contains("SAE") -> "WPA3"
                row.result.capabilities.contains("WEP") -> "WEP"
                row.result.capabilities.contains("EAP") -> "EAP"
                row.result.capabilities.contains("WPA") -> "WPA2"
                else -> "OPEN"
            }
            password = ""
            selectedAll = false
            editingPassword = true
            inputActive = true
            requestFocus()
            onKeyboardRequested()
            invalidate()
            return
        }
        val selectedRow = networkRows.firstOrNull { it.result.SSID == selectedSsid }
        if (selectedRow != null) {
            when {
                selectedRow.passwordBounds.contains(x, y) -> { editingPassword = true; selectedAll = false }
                selectedRow.pasteBounds.contains(x, y) -> { editingPassword = true; pasteFromClipboard() }
                selectedRow.copyBounds.contains(x, y) -> copyCurrent()
                selectedRow.connectBounds.contains(x, y) -> submitSuggestion()
                else -> return
            }
            inputActive = true
            requestFocus()
            onKeyboardRequested()
            invalidate()
            return
        }
        when {
            manualSsidBounds.contains(x, y) -> { editingPassword = false; selectedAll = false }
            manualPasswordBounds.contains(x, y) -> { editingPassword = true; selectedAll = false }
            manualPasteBounds.contains(x, y) -> { editingPassword = true; pasteFromClipboard() }
            manualCopyBounds.contains(x, y) -> copyCurrent()
            manualConnectBounds.contains(x, y) -> submitSuggestion()
            else -> return
        }
        inputActive = true
        requestFocus()
        onKeyboardRequested()
        invalidate()
    }

    /** Explicit focus ownership survives taps on the custom keyboard surface. */
    fun activateInput() {
        inputActive = true
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocus()
        invalidate()
    }

    override fun onHold(x: Float, y: Float, rawX: Float) {
        val row = networkRows.firstOrNull { it.result.SSID == selectedSsid }
        if (row?.passwordBounds?.contains(x, y) == true || manualPasswordBounds.contains(x, y)) {
            selectedAll = true
            copyCurrent()
            status = "密码已复制到系统剪贴板"
            invalidate()
        }
    }

    /** Consume keyboard input here; never send Wi-Fi password characters to the host editor. */
    fun handleInternalKey(key: Key): Boolean {
        if (!inputActive) return false
        when (key) {
            is Key.Letter -> append(if (shifted) key.char.uppercaseChar().toString() else key.char.toString())
            is Key.Digit -> append(key.digit.toString())
            is Key.Text -> if (key.text.isNotEmpty()) append(key.text)
            is Key.Space -> append(" ")
            Key.Backspace -> {
                if (editingPassword) password = if (selectedAll) "" else password.dropLast(1)
                else ssid = if (selectedAll) "" else ssid.dropLast(1)
                selectedAll = false
            }
            Key.Shift -> shifted = !shifted
            is Key.Enter -> if (!editingPassword) editingPassword = true else submitSuggestion()
            Key.Tab, Key.TabWide -> { editingPassword = !editingPassword; selectedAll = false }
            else -> return true
        }
        invalidate()
        return true
    }

    fun handleInternalEditShortcut(action: KeyboardView.EditShortcut): Boolean {
        if (!isFocused) return false
        when (action) {
            KeyboardView.EditShortcut.SELECT_ALL -> selectedAll = true
            KeyboardView.EditShortcut.COPY -> copyCurrent()
            KeyboardView.EditShortcut.CUT -> {
                copyCurrent()
                if (editingPassword) password = "" else ssid = ""
                selectedAll = false
            }
            KeyboardView.EditShortcut.PASTE -> pasteFromClipboard()
        }
        invalidate()
        return true
    }

    private fun currentValue() = if (editingPassword) password else ssid

    private fun copyCurrent() {
        val value = currentValue()
        if (value.isNotEmpty()) {
            actions.copyToClipboard(value)
            status = if (editingPassword) "密码已复制" else "SSID 已复制"
        } else status = "当前输入框没有可复制的内容"
    }

    private fun pasteFromClipboard() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val value = runCatching {
            clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        }.getOrNull().orEmpty()
        if (value.isEmpty()) {
            status = "剪贴板没有可粘贴的文本"
            return
        }
        if (editingPassword) password = if (selectedAll) value else password + value
        else ssid = if (selectedAll) value else ssid + value
        selectedAll = false
        status = "已从剪贴板粘贴"
    }

    private fun append(value: String) {
        if (selectedAll) {
            if (editingPassword) password = "" else ssid = ""
            selectedAll = false
        }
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
            status = "请先选择网络或输入 SSID"
            invalidate()
            return
        }
        if (security == "EAP" || security == "WEP") {
            status = "$security 网络暂不支持当前自动连接方式"
            invalidate()
            return
        }
        val open = security == "OPEN"
        if (!open && password.length !in 8..63) {
            status = "WPA 密码通常需要 8–63 个字符"
            invalidate()
            return
        }
        val suggestion = runCatching {
            val builder = WifiNetworkSuggestion.Builder().setSsid(ssid)
            when (security) {
                "OPEN" -> Unit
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
            WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS ->
                "已提交「$ssid」；Android 会在后台评估连接，不代表已经连上"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE ->
                "「$ssid」已存在网络建议；当前连接状态以顶部标记为准"
            else -> "Android 未接受请求（$result）；请检查权限和系统策略"
        }
        invalidate()
        actions.toast(status)
    }
}