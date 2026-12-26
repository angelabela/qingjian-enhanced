package app.qingjian.inputmethod.clipboard

import app.qingjian.inputmethod.clipboard.sync.ClipboardSync
import java.util.concurrent.Executors
import app.qingjian.inputmethod.scan.ScanContent
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.text.Html
import android.os.Handler
import android.os.Looper
import app.qingjian.inputmethod.core.AppLog
import app.qingjian.inputmethod.core.store.ClipboardStore
import app.qingjian.inputmethod.settings.Settings

/**
 * 盯着系统剪贴板，只将文字记进剪贴板历史；图片一律忽略。默认输入法读剪贴板不要权限（安卓 10 起只有它和前台应用能读）。
 * 标了敏感的（密码管理器复制的密码，安卓 13 的 `EXTRA_IS_SENSITIVE`）不记；设置里关了「记录剪贴板」也不记历史。
 * 图片内容不读取、不下载，也不保存。
 * 历史记录按内容指纹去重；新文字预览独立于历史记录开关。
 */
class ClipboardWatcher(
    private val context: Context,
    private val onNewText: (String) -> Unit = {},
    private val onSourceUpdated: () -> Unit = {},
    private val editorPackageProvider: () -> String? = { null },
) {
    private val manager = context.getSystemService(ClipboardManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val sourceResolver = ClipSourceResolver(context)
    private val sourceExecutor = Executors.newSingleThreadExecutor()
    @Volatile private var started = false
    // 只抑制同一次 setPrimaryClip 引发的短时间重复回调；不能永久按正文去重，
    // 否则用户删除历史后再次复制相同文字，历史记录会永远无法重新加入。
    @Volatile private var recentFingerprint: String? = null
    @Volatile private var recentFingerprintAt = 0L
    private val listener = ClipboardManager.OnPrimaryClipChangedListener {
        AppLog.info("[CLIPBOARD_DIAG] system primary clip changed")
        capture()
    }

    fun start() {
        val available = manager != null
        manager?.addPrimaryClipChangedListener(listener)
        started = available
        AppLog.info("[CLIPBOARD_DIAG] watcher started managerAvailable=$available")
    }

    fun stop() {
        manager?.removePrimaryClipChangedListener(listener)
        sourceExecutor.shutdownNow()
        started = false
        AppLog.info("[CLIPBOARD_DIAG] watcher stopped")
    }

    /** 读取系统当前剪贴板；新文字预览独立于历史记录开关。 */
    fun capture() {
        AppLog.debug("[CLIPBOARD_DIAG] capture invoked thread=${Thread.currentThread().name} listenerRegistered=$started")
        val settings = Settings.load(context)
        if (!settings.recordClipboard) {
            AppLog.debug("[CLIPBOARD_DIAG] history recording disabled; checking preview only")
        }
        val clip = runCatching { manager?.primaryClip }
            .onFailure { AppLog.warn("[CLIPBOARD_DIAG] primaryClip read failed: ${it.javaClass.simpleName}") }
            .getOrNull() ?: run {
                AppLog.debug("[CLIPBOARD_DIAG] capture skipped: primaryClip unavailable")
                return
            }
        AppLog.info("[CLIPBOARD_DIAG] primaryClip available itemCount=${clip.itemCount} timestamp=${clip.description.timestamp} mimeTypes=${clip.description.mimeTypeCount}")
        if (clip.itemCount == 0) {
            AppLog.debug("[CLIPBOARD_DIAG] capture skipped: clip has no items")
            return
        }
        if (sensitive(clip.description)) {
            AppLog.info("[CLIPBOARD_DIAG] capture skipped: system marked clip sensitive")
            return
        }
        val item = clip.getItemAt(0)
        val uri = item.uri
        val mime = uri?.let { runCatching { context.contentResolver.getType(it) }.getOrNull() }
        AppLog.debug("[CLIPBOARD_DIAG] first item uriPresent=${uri != null} mime=${mime ?: "none"} textPresent=${item.text != null}")
        // 只跳过纯图片项目；如果同一项目同时带有文字和图片 MIME，仍保留其中的文字。
        val hasTextPayload = item.text != null || item.htmlText != null
        val hasImageMime = (0 until clip.description.mimeTypeCount).any { index ->
            clip.description.getMimeType(index)?.startsWith("image/") == true
        }
        val isImageOnly = !hasTextPayload &&
            (mime?.startsWith("image/") == true || hasImageMime)
        if (isImageOnly) {
            AppLog.info("[CLIPBOARD_DIAG] image-only clip ignored: text-only clipboard history")
            return
        }
        // 某些应用复制的是 URI/Intent：text 为空时仍允许系统转换成可粘贴文本。
        // ClipData 可能同时携带 Spannable 样式或 HTML 富文本；只保存可见纯文本，不保留任何格式标记。
        val text = runCatching {
            val plain = item.text?.toString()
                ?: item.htmlText?.let { html ->
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY) else Html.fromHtml(html)).toString()
                }
                ?: item.coerceToText(context)?.toString()
            plain?.let(ScanContent::normalizePhoneSpacing)
        }
            .onFailure { AppLog.warn("[CLIPBOARD_DIAG] clip text conversion failed: ${it.javaClass.simpleName}") }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: run {
                AppLog.debug("[CLIPBOARD_DIAG] capture skipped: item has no convertible text")
                return
            }
        if (ScanContent.parseWifi(text) != null) {
            AppLog.info("[CLIPBOARD_DIAG] Wi-Fi configuration omitted from clipboard history and sync")
            return
        }
        if (!firstSeen("text:$text")) {
            AppLog.debug("[CLIPBOARD_DIAG] duplicate text clip ignored length=${text.length}")
            return
        }
        if (text == ClipboardSync.lastReceived) {
            AppLog.debug("[CLIPBOARD_DIAG] clip ignored: identical to last synchronized item length=${text.length}")
            return
        }
        // 新内容预览不依赖「记录剪贴板」开关；只在主线程触碰输入法 UI。
        if (Looper.myLooper() == Looper.getMainLooper()) onNewText(text)
        else main.post { onNewText(text) }
        if (settings.recordClipboard) {
            ClipboardStore.add(context, text, settings.clipboardLimit)
            AppLog.info("[CLIPBOARD_DIAG] text clip stored length=${text.length} timestamp=${clip.description.timestamp} source=pending-inference")
            // 来源访问统计是敏感使用习惯信息；用户关闭记录来源时，不查询 UsageStats。
            if (context.getSharedPreferences("clipboard_source_metadata", Context.MODE_PRIVATE)
                    .getBoolean("source_tracking_enabled", true)) {
                val now = System.currentTimeMillis()
                val editorPkg = editorPackageProvider()
                sourceExecutor.execute {
                    // resolve 内部会优先使用 ClipDescription.timestamp，避免把当前编辑器当成来源
                    var source = runCatching { sourceResolver.resolve(clip, now, editorPkg) }
                        .getOrElse { ClipSourceInfo(null, "", 0, "unknown") }
                    if (source.how == "unknown" || source.confidence < 70) {
                        try { Thread.sleep(400L) } catch (_: InterruptedException) { return@execute }
                        val retry = runCatching { sourceResolver.resolve(clip, now, editorPkg) }.getOrNull()
                        if (retry != null && retry.confidence > source.confidence) source = retry
                    }
                    runCatching { ClipboardStore.setSource(context, text, source, settings.clipboardLimit) }
                    AppLog.info("[CLIP_SOURCE] source=${source.label.ifEmpty { "unknown" }} confidence=${source.confidence} how=${source.how} site=${source.site}")
                    main.post {
                        onSourceUpdated()
                        onNewText(text)
                    }
                }
            }
            ClipboardSync.changed()
        } else {
            AppLog.info("[CLIPBOARD_DIAG] text clip previewed only length=${text.length}")
        }
    }

    /**
     * 用内容指纹短时抑制同一次剪贴板事件的重复回调。
     * 不做跨进程/永久去重：相同文字再次复制，必须允许重新进入剪贴板历史。
     */
    private fun firstSeen(identity: String): Boolean {
        val fingerprint = java.security.MessageDigest.getInstance("SHA-256")
            .digest(identity.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(this) {
            if (recentFingerprint == fingerprint && now - recentFingerprintAt < 900L) {
                AppLog.debug("[CLIPBOARD_DIAG] duplicate callback suppressed within 900ms")
                return false
            }
            recentFingerprint = fingerprint
            recentFingerprintAt = now
            return true
        }
    }

    private fun sensitive(description: ClipDescription): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true

    private companion object
}
