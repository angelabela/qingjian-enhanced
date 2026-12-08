package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.text.Editable
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputConnection
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import app.qingjian.inputmethod.keyboard.KeyboardView
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.editor.FloatingEditor
import app.qingjian.inputmethod.scan.WifiJoinActivity
import app.qingjian.inputmethod.theme.Palette
import kotlin.math.sin

/** Wi-Fi utility below the shared IME toolbar. All text entry stays inside Qingjian. */
@SuppressLint("ViewConstructor")
class WifiPanel(
    context: Context,
    palette: Palette,
    actions: PanelActions,
    headerHeight: Float,
    private val onKeyboardRequested: () -> Unit = {},
) :
    PanelView(context, palette, actions, headerHeight), FloatingEditor {

    private val fieldEditable = SpannableStringBuilder()

    override val connection: InputConnection = object : BaseInputConnection(this, true) {
        override fun getEditable(): Editable = fieldEditable

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            replaceFieldText(text)
            return true
        }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
            replaceFieldText(text)
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            deleteFieldText(beforeLength, afterLength)
            return true
        }

        override fun finishComposingText(): Boolean = true
    }

    override val enterLabel: String get() = "连接"

    override fun onKey(keyCode: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> deleteFieldText(1, 0)
            KeyEvent.KEYCODE_ENTER -> if (!editingPassword) {
                editingPassword = true
                syncEditable()
            } else submitSuggestion()
        }
    }

    private fun replaceFieldText(text: CharSequence) {
        val start = Selection.getSelectionStart(fieldEditable).takeIf { it >= 0 } ?: fieldEditable.length
        val end = Selection.getSelectionEnd(fieldEditable).takeIf { it >= 0 } ?: start
        val from = minOf(start, end)
        val to = maxOf(start, end)
        fieldEditable.replace(from, to, text)
        Selection.setSelection(fieldEditable, (from + text.length).coerceIn(0, fieldEditable.length))
        saveEditable()
        selectedAll = false
        invalidate()
    }

    private fun deleteFieldText(before: Int, after: Int) {
        val start = Selection.getSelectionStart(fieldEditable).takeIf { it >= 0 } ?: fieldEditable.length
        val end = Selection.getSelectionEnd(fieldEditable).takeIf { it >= 0 } ?: start
        val from = minOf(start, end)
        val to = maxOf(start, end)
        if (from != to) {
            fieldEditable.delete(from, to)
            Selection.setSelection(fieldEditable, from)
        } else {
            val deleteFrom = (start - before.coerceAtLeast(0)).coerceAtLeast(0)
            val deleteTo = (start + after.coerceAtLeast(0)).coerceAtMost(fieldEditable.length)
            if (deleteFrom < deleteTo) {
                fieldEditable.delete(deleteFrom, deleteTo)
                Selection.setSelection(fieldEditable, deleteFrom)
            }
        }
        saveEditable()
        selectedAll = false
        invalidate()
    }

    private fun saveEditable() {
        if (editingPassword) password = fieldEditable.toString() else ssid = fieldEditable.toString()
    }

    private fun syncEditable() {
        val value = currentValue()
        fieldEditable.replace(0, fieldEditable.length, value)
        Selection.setSelection(fieldEditable, fieldEditable.length)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desired = dp(248f).toInt()
        val available = MeasureSpec.getSize(heightMeasureSpec)
        val measuredHeight = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            minOf(desired, (resources.displayMetrics.heightPixels * 0.38f).toInt())
        } else minOf(desired, available.coerceAtLeast(dp(150f).toInt()))
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), measuredHeight)
    }

    private data class NetworkRow(
        val result: ScanResult,
        val bounds: RectF = RectF(),
        val passwordBounds: RectF = RectF(),
        val pasteBounds: RectF = RectF(),
        val copyBounds: RectF = RectF(),
        val connectBounds: RectF = RectF(),
    )
    private data class SavedNetworkRow(
        val suggestion: WifiNetworkSuggestion,
        val ssid: String,
        val bounds: RectF = RectF(),
    )

    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val density = resources.displayMetrics.density
    private val networkRows = mutableListOf<NetworkRow>()
    private val savedRows = mutableListOf<SavedNetworkRow>()
    private val savedEmptyBounds = RectF()
    private val viewport = RectF()
    private val manualSsidBounds = RectF()
    private val manualPasswordBounds = RectF()
    private val manualPasteBounds = RectF()
    private val manualCopyBounds = RectF()
    private val manualConnectBounds = RectF()
    private val signalPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursorMeasurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12f * resources.displayMetrics.scaledDensity
        typeface = android.graphics.Typeface.DEFAULT
    }
    private val networkScroll = scrollable(horizontal = false, friction = 0.012f) { x, y ->
        viewport.contains(x, y)
    }

    private var ssid = ""
    private var password = ""
    private var editingPassword = true
    private var shifted = false
    private var selectedAll = false
    private var inputActive = false
    val isInputActive: Boolean get() = inputActive
    private var security = "WPA2"
    private var selectedSsid: String? = null
    private var connectedSsid: String? = null
    private var status = "正在读取附近 Wi-Fi…"
    private var contentHeight = 0f
    private var refreshGestureStartY = 0f
    private var refreshGestureEligible = false
    private var refreshGestureTriggered = false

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
        readSavedSuggestions(manager)
        if (context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            status = "需要位置权限读取附近 Wi-Fi；请下拉列表并按提示授权"
            invalidate()
            return
        }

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

    /** Only app-owned suggestions are readable; Android hides the system's manually saved networks. */
    @Suppress("DEPRECATION", "MissingPermission")
    private fun readSavedSuggestions(manager: WifiManager) {
        savedRows.clear()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val suggestions = runCatching { manager.networkSuggestions.orEmpty() }.getOrDefault(emptyList())
        suggestions.mapNotNull { suggestion ->
            val name = runCatching { suggestion.ssid }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            SavedNetworkRow(suggestion, name)
        }.distinctBy { it.ssid }
            .sortedBy { it.ssid }
            .forEach(savedRows::add)
    }

    private fun connectSaved(row: SavedNetworkRow) {
        val manager = wifi ?: return
        if (connectedSsid == row.ssid) {
            status = "「${row.ssid}」已经是当前连接的 Wi-Fi"
            invalidate()
            return
        }
        val result = runCatching {
            manager.addNetworkSuggestions(listOf(row.suggestion))
        }.getOrDefault(-1)
        status = when (result) {
            WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS ->
                "已重新提交「${row.ssid}」；请在系统网络面板确认连接"
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE ->
                "「${row.ssid}」已提交过；请在系统网络面板选择该网络"
            else -> "Android 未接受「${row.ssid}」的连接请求（$result）"
        }
        invalidate()
        if (result == WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS ||
            result == WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE
        ) openSystemWifiPanel()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = dp(14f)
        val right = width - dp(14f)
        // 顶部不再重复显示已连接状态或刷新按钮，列表内容直接上移。
        val viewportTop = dp(8f)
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
            // Selecting a network expands only its password row; the panel/network surface keeps its color.
            ink.round(canvas, row.bounds, 12f, palette.surface)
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
            if (inputActive && editingPassword) {
                signalPaint.color = palette.brand
                signalPaint.style = Paint.Style.STROKE
                signalPaint.strokeWidth = dp(1f)
                canvas.drawRoundRect(row.passwordBounds, dp(10f), dp(10f), signalPaint)
                signalPaint.style = Paint.Style.FILL
            }
                val actionWidth = dp(48f)
                row.pasteBounds.set(row.passwordBounds.right - actionWidth * 2 - dp(4f), expansionTop + dp(3f),
                    row.passwordBounds.right - actionWidth - dp(2f), expansionTop + dp(37f))
                row.copyBounds.set(row.passwordBounds.right - actionWidth, expansionTop + dp(3f),
                    row.passwordBounds.right - dp(2f), expansionTop + dp(37f))
                ink.textStart(canvas, password.ifBlank { "输入 Wi-Fi 密码（明文）" },
                    12f, if (password.isBlank()) palette.gloss else palette.text,
                    row.passwordBounds.left + dp(10f), row.passwordBounds.centerY() + dp(4f),
                    row.passwordBounds.width() - actionWidth * 2 - dp(22f))
                if (inputActive && editingPassword) {
                    signalPaint.color = palette.brand
                    signalPaint.strokeWidth = dp(1.5f)
                    val caret = Selection.getSelectionStart(fieldEditable).takeIf { it >= 0 }
                        ?.coerceIn(0, password.length) ?: password.length
                    val cursorX = (row.passwordBounds.left + dp(10f) +
                        cursorMeasurePaint.measureText(password.substring(0, caret)))
                        .coerceAtMost(row.passwordBounds.right - actionWidth * 2 - dp(12f))
                    canvas.drawLine(cursorX, row.passwordBounds.top + dp(10f), cursorX,
                        row.passwordBounds.bottom - dp(10f), signalPaint)
                }
                drawSmallAction(canvas, row.pasteBounds, "粘贴")
                drawSmallAction(canvas, row.copyBounds, "复制")
                row.connectBounds.set(left + dp(4f), expansionTop + dp(46f), right - dp(4f), expansionTop + dp(82f))
                ink.round(canvas, row.connectBounds, 12f, palette.brand)
                ink.text(canvas, if (connected) "重新提交连接请求" else "连接此 Wi-Fi",
                    13f, palette.onBrand, row.connectBounds.centerX(), row.connectBounds.centerY() + dp(4f))
                contentY += dp(88f)
            }
        }

        ink.textStart(canvas, "青简已保存", 11f, palette.gloss,
            left + dp(2f), contentY + dp(13f), right - left)
        ink.textStart(canvas, "Android 网络建议 · 点击重新提交连接", 9f, palette.gloss,
            left + dp(2f), contentY + dp(26f), right - left)
        contentY += dp(32f)
        savedRows.forEach { saved ->
            val name = saved.ssid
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
                "Android 不向普通应用开放系统手动保存列表" else "还没有青简保存的网络建议"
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
                if (inputActive && editingPassword) {
                    signalPaint.color = palette.brand
                    signalPaint.style = Paint.Style.STROKE
                    signalPaint.strokeWidth = dp(1f)
                    canvas.drawRoundRect(manualPasswordBounds, dp(10f), dp(10f), signalPaint)
                    signalPaint.style = Paint.Style.FILL
                }
                val actionWidth = dp(48f)
                manualPasteBounds.set(right - actionWidth * 2 - dp(4f), contentY + dp(3f), right - actionWidth - dp(2f), contentY + dp(37f))
                manualCopyBounds.set(right - actionWidth, contentY + dp(3f), right - dp(2f), contentY + dp(37f))
                ink.textStart(canvas, password.ifBlank { "输入 Wi-Fi 密码（明文）" }, 12f,
                    if (password.isBlank()) palette.gloss else palette.text,
                    left + dp(10f), manualPasswordBounds.centerY() + dp(4f),
                    manualPasswordBounds.width() - actionWidth * 2 - dp(22f))
                if (inputActive && editingPassword) {
                    signalPaint.color = palette.brand
                    signalPaint.strokeWidth = dp(1.5f)
                    val caret = Selection.getSelectionStart(fieldEditable).takeIf { it >= 0 }
                        ?.coerceIn(0, password.length) ?: password.length
                    val cursorX = (manualPasswordBounds.left + dp(10f) +
                        cursorMeasurePaint.measureText(password.substring(0, caret)))
                        .coerceAtMost(manualPasswordBounds.right - actionWidth * 2 - dp(12f))
                    canvas.drawLine(cursorX, manualPasswordBounds.top + dp(10f), cursorX,
                        manualPasswordBounds.bottom - dp(10f), signalPaint)
                }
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
        if (status.isNotBlank()) {
            val pulse = ((sin(SystemClock.uptimeMillis() / 320.0) + 1.0) * 0.5).toFloat()
            val alpha = (105 + pulse * 150).toInt().coerceIn(0, 255)
            val color = Color.argb(alpha, Color.red(palette.brand), Color.green(palette.brand), Color.blue(palette.brand))
            ink.textStart(canvas, status, 10f, color, left, height - dp(8f), right - left)
            postInvalidateDelayed(60L)
        }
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

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                refreshGestureStartY = event.y
                refreshGestureEligible = viewport.contains(event.x, event.y) && networkScroll.offset <= dp(1f)
                refreshGestureTriggered = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (refreshGestureEligible && !refreshGestureTriggered &&
                    event.y - refreshGestureStartY >= dp(68f) && networkScroll.offset <= dp(1f)
                ) {
                    refreshGestureTriggered = true
                    if (context.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                        actions.requestWifiPermission()
                    } else {
                        status = "正在刷新附近 Wi-Fi…"
                        refreshNetworks()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                refreshGestureEligible = false
                refreshGestureTriggered = false
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onTap(x: Float, y: Float) {
        savedRows.firstOrNull { viewport.contains(x, y) && it.bounds.contains(x, y) }?.let { saved ->
            connectSaved(saved)
            return
        }
        networkRows.firstOrNull { viewport.contains(x, y) && it.bounds.contains(x, y) }?.let { row ->
            if (selectedSsid == row.result.SSID) {
                // Tap the expanded network again to collapse its password editor without closing Wi-Fi.
                selectedSsid = null
                inputActive = false
                selectedAll = false
                ssid = ""
                password = ""
                editingPassword = false
                syncEditable()
                invalidate()
                return
            }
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
            syncEditable()
            requestFocus()
            onKeyboardRequested()
            invalidate()
            return
        }
        val selectedRow = networkRows.firstOrNull { it.result.SSID == selectedSsid }
        if (selectedRow != null) {
            when {
                // The action hit areas sit inside passwordBounds; test them first or the field swallows their taps.
                selectedRow.pasteBounds.contains(x, y) -> { editingPassword = true; syncEditable(); pasteFromClipboard() }
                selectedRow.copyBounds.contains(x, y) -> {
                    editingPassword = true
                    syncEditable()
                    copyCurrent()
                }
                selectedRow.passwordBounds.contains(x, y) -> { editingPassword = true; selectedAll = false; syncEditable() }
                selectedRow.connectBounds.contains(x, y) -> submitSuggestion()
                else -> return
            }
            inputActive = true
            syncEditable()
            requestFocus()
            onKeyboardRequested()
            invalidate()
            return
        }
        when {
            manualSsidBounds.contains(x, y) -> { editingPassword = false; selectedAll = false; syncEditable() }
            // The paste/copy buttons are children of the password field hit area.
            manualPasteBounds.contains(x, y) -> { editingPassword = true; syncEditable(); pasteFromClipboard() }
            manualCopyBounds.contains(x, y) -> {
                editingPassword = true
                syncEditable()
                copyCurrent()
            }
            manualPasswordBounds.contains(x, y) -> { editingPassword = true; selectedAll = false; syncEditable() }
            manualConnectBounds.contains(x, y) -> submitSuggestion()
            else -> return
        }
        inputActive = true
        syncEditable()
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
        syncEditable()
        invalidate()
    }

    override fun onHold(x: Float, y: Float, rawX: Float) {
        val row = networkRows.firstOrNull { it.result.SSID == selectedSsid }
        if (row?.passwordBounds?.contains(x, y) == true || manualPasswordBounds.contains(x, y)) {
            editingPassword = true
            syncEditable()
            selectedAll = true
            Selection.setSelection(fieldEditable, 0, fieldEditable.length)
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
            Key.Backspace -> deleteFieldText(1, 0)
            Key.Shift -> shifted = !shifted
            is Key.Enter -> if (!editingPassword) {
                editingPassword = true
                selectedAll = false
                syncEditable()
            } else submitSuggestion()
            Key.Tab, Key.TabWide -> {
                editingPassword = !editingPassword
                selectedAll = false
                syncEditable()
            }
            else -> return false
        }
        invalidate()
        return true
    }

    fun handleInternalEditShortcut(action: KeyboardView.EditShortcut): Boolean {
        if (!inputActive) return false
        when (action) {
            KeyboardView.EditShortcut.SELECT_ALL -> {
                selectedAll = true
                Selection.setSelection(fieldEditable, 0, fieldEditable.length)
            }
            KeyboardView.EditShortcut.COPY -> copyCurrent()
            KeyboardView.EditShortcut.CUT -> {
                copyCurrent()
                fieldEditable.clear()
                Selection.setSelection(fieldEditable, 0)
                saveEditable()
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
        if (value.isEmpty()) {
            status = "当前输入框没有可复制的内容"
            invalidate()
            return
        }
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val copied = runCatching {
            clipboard?.setPrimaryClip(ClipData.newPlainText("青简 Wi-Fi", value))
            clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                ?.coerceToText(context)?.toString() == value
        }.getOrDefault(false)
        status = if (copied) {
            if (editingPassword) "密码已复制到系统剪贴板" else "SSID 已复制到系统剪贴板"
        } else "复制失败：无法写入系统剪贴板"
        invalidate()
    }

    private fun pasteFromClipboard() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val value = runCatching {
            val item = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
            item?.text?.toString() ?: item?.coerceToText(context)?.toString()
        }.getOrNull().orEmpty()
        if (value.isEmpty()) {
            status = "剪贴板没有可粘贴的文本"
            invalidate()
            return
        }
        replaceFieldText(value)
        status = "已从系统剪贴板粘贴"
        invalidate()
    }

    private fun append(value: String) {
        replaceFieldText(value)
        shifted = false
    }

    private fun openSystemWifiPanel() {
        val panelIntent = Intent(AndroidSettings.Panel.ACTION_INTERNET_CONNECTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(panelIntent) }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(AndroidSettings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }.onFailure { error ->
                status = "连接请求已提交，但无法打开系统 Wi-Fi 面板：${error.message ?: "系统限制"}"
                invalidate()
            }
        }
    }

    private fun submitSuggestion() {
        if (wifi == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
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
        // 复用扫码流程中的系统“添加 Wi-Fi”确认 Activity：Android 11+ 通过
        // ACTION_WIFI_ADD_NETWORKS 让用户确认保存；不把“提交建议”误报为“已连接”。
        status = "正在提交 Android 系统自动连接建议…"
        invalidate()
        actions.toast("请在 Android 系统授权提示中允许青简提供 Wi-Fi 自动连接建议")
        runCatching {
            context.startActivity(
                Intent(context, WifiJoinActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(WifiJoinActivity.EXTRA_SSID, ssid)
                    putExtra(WifiJoinActivity.EXTRA_PASSWORD, password)
                    putExtra(WifiJoinActivity.EXTRA_SECURITY, security)
                    putExtra(WifiJoinActivity.EXTRA_HIDDEN, false)
                },
            )
        }.onFailure {
            status = "无法启动系统 Wi-Fi 确认流程"
            invalidate()
        }
    }
}