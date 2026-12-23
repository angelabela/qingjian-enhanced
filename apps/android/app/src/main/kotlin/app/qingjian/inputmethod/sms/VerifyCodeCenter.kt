package app.qingjian.inputmethod.sms

import android.app.Notification
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.CopyOnWriteArrayList

/** 一条验证码；短信正文不保存在此对象中。 */
class VerifyCode(val code: String, val sender: String, val source: String, val time: Long, val used: Boolean = false)

object CodeExtractor {
    class Result(val code: String, val sender: String)
    private const val KW = "验证码|校验码|动态码|确认码|安全码|登录码|密码|口令|code|OTP|PIN"
    private val after = Regex("""(?:$KW)[^\d\n]{0,14}?(?:[A-Za-z]-)?(\d{4,8})(?!\d)""", RegexOption.IGNORE_CASE)
    private val before = Regex("""(?<![\d.])(?:[A-Za-z]-)?(\d{4,8})(?!\d)[^\d\n]{0,12}?(?:$KW)""", RegexOption.IGNORE_CASE)
    private val sign = Regex("""[【\[]([^】\]]{2,12})[】\]]""")
    fun extract(text: String): Result? {
        val t = text.trim()
        if (t.isEmpty() || t.length > 500) return null
        val m = after.find(t) ?: before.find(t) ?: return null
        return Result(m.groupValues[1], sign.find(t)?.groupValues?.get(1).orEmpty())
    }
}

/** 短期验证码仓库：最近 3 条、10 分钟有效、同码 60 秒去重；仅本地存储。 */
object CodeStore {
    private const val PREF = "verify_codes"
    private const val KEY = "items"
    private const val KEEP = 3
    var ttlMs = 10 * 60_000L
    private val listeners = CopyOnWriteArrayList<(VerifyCode) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    fun addListener(l: (VerifyCode) -> Unit) { if (!listeners.contains(l)) listeners.add(l) }
    fun removeListener(l: (VerifyCode) -> Unit) { listeners.remove(l) }

    @Synchronized fun put(ctx: Context, c: VerifyCode) {
        val list = load(ctx).toMutableList()
        if (list.any { it.code == c.code && c.time - it.time in 0L until 60_000L }) return
        list.add(0, c)
        save(ctx, list.take(KEEP))
        main.post { listeners.forEach { listener -> runCatching { listener(c) } } }
    }

    /** 最近一条未过期、未使用的验证码。 */
    @Synchronized fun latest(ctx: Context): VerifyCode? = load(ctx).firstOrNull { !it.used }

    @Synchronized fun markUsed(ctx: Context, code: String) {
        save(ctx, load(ctx).map { if (it.code == code) VerifyCode(it.code, it.sender, it.source, it.time, true) else it })
    }
    @Synchronized fun clear(ctx: Context) { save(ctx, emptyList()) }
    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    private fun load(ctx: Context): List<VerifyCode> {
        val raw = prefs(ctx).getString(KEY, "").orEmpty()
        if (raw.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        return raw.split('\n').mapNotNull { line ->
            val f = line.split('\u0001')
            if (f.size < 5) return@mapNotNull null
            val time = f[3].toLongOrNull() ?: return@mapNotNull null
            if (now - time > ttlMs || time > now + 60_000) null
            else VerifyCode(f[0], f[1], f[2], time, f[4] == "1")
        }
    }
    private fun save(ctx: Context, list: List<VerifyCode>) {
        val raw = list.joinToString("\n") { "${it.code}\u0001${it.sender}\u0001${it.source}\u0001${it.time}\u0001${if (it.used) "1" else "0"}" }
        prefs(ctx).edit().putString(KEY, raw).apply()
    }
}

/** Manifest 声明的 SMS_RECEIVED 接收器；和输入法窗口生命周期完全独立。 */
class VerifySmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(SmsCodeReceiver.KEY_ENABLED, false)) return
        val msgs = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val body = msgs.joinToString("") { it.messageBody.orEmpty() }
        val from = msgs.firstOrNull()?.originatingAddress.orEmpty()
        val r = CodeExtractor.extract(body) ?: return
        CodeStore.put(context, VerifyCode(r.code, r.sender.ifEmpty { from }, "sms", System.currentTimeMillis()))
    }
}

/** 从短信 App / 消息类通知提取验证码，不申请 RECEIVE_SMS 权限。 */
class CodeNotificationListener : NotificationListenerService() {
    var extraPackages: Set<String> = emptySet()
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        if (!getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean(SmsCodeReceiver.KEY_ENABLED, false)) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val smsApp = if (Build.VERSION.SDK_INT >= 19) Telephony.Sms.getDefaultSmsPackage(this) else null
        val fromMessaging = sbn.packageName == smsApp || n.category == Notification.CATEGORY_MESSAGE || sbn.packageName in extraPackages
        if (!fromMessaging) return
        val ex = n.extras ?: return
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        val r = CodeExtractor.extract(text) ?: CodeExtractor.extract("$title $text") ?: return
        CodeStore.put(this, VerifyCode(r.code, r.sender.ifEmpty { title }, "notif:" + sbn.packageName, System.currentTimeMillis()))
    }
    override fun onListenerDisconnected() {
        if (Build.VERSION.SDK_INT >= 24) requestRebind(ComponentName(this, CodeNotificationListener::class.java))
    }
}

/** 设置页权限状态与系统跳转入口。 */
object CodeAccess {
    fun smsGranted(ctx: Context) = ctx.checkSelfPermission(android.Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED
    fun notificationListenerEnabled(ctx: Context): Boolean {
        val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners").orEmpty()
        return flat.split(':').any { ComponentName.unflattenFromString(it)?.packageName == ctx.packageName }
    }
    fun openNotificationAccessSettings(ctx: Context) {
        ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    fun openAppDetails(ctx: Context) {
        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(android.net.Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
