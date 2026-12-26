package app.qingjian.inputmethod.clipboard

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.util.LruCache

/** 来源推断结果。系统没有公开剪贴板来源包名 API，因此每条结果带置信度，避免误报。 */
data class ClipSourceInfo(
    val pkg: String?,
    val label: String,
    val confidence: Int,
    val how: String,
    val site: String = "",
) {
    fun display(): String = when {
        label.isEmpty() -> "来源：未知"
        confidence >= 80 -> "来源：$label"
        else -> "可能来自：$label"
    }
}

object UsageAccess {
    fun granted(ctx: Context): Boolean {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun openSettings(ctx: Context) {
        ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

object ContentHints {
    private val taobaoCode = Regex("""[￥€\( ¢£]\s?[0-9A-Za-z]{8,16}\s?[￥€ \)¢£]""")
    private val rules = listOf(
        Regex("""复制这段描述|复制整段话|打开.{0,6}淘宝|手机淘宝""") to "淘宝",
        Regex("""在抖音|抖音搜索|Dou音|v\.douyin\.com""") to "抖音",
        Regex("""小红书|xhslink\.com""") to "小红书",
        Regex("""分享自.{0,6}微博|m\.weibo\.cn|weibo\.com""") to "微博",
        Regex("""b23\.tv|bilibili\.com""") to "哔哩哔哩",
        Regex("""mp\.weixin\.qq\.com""") to "微信公众号",
        Regex("""快手.{0,8}复制|v\.kuaishou\.com""") to "快手",
        Regex("""【拼多多】|pinduoduo\.com""") to "拼多多",
        Regex("""【美团】|meituan\.com""") to "美团",
        Regex("""jd\.com|3\.cn""") to "京东",
        Regex("""zhihu\.com""") to "知乎",
        Regex("""github\.com""") to "GitHub",
        Regex("""baidu\.com""") to "百度",
    )
    private val labelToPackage = mapOf(
        "淘宝" to "com.taobao.taobao",
        "抖音" to "com.ss.android.ugc.aweme",
        "小红书" to "com.xingin.xhs",
        "微博" to "com.sina.weibo",
        "哔哩哔哩" to "tv.danmaku.bili",
        "微信公众号" to "com.tencent.mm",
        "快手" to "com.smile.gifmaker",
        "拼多多" to "com.xunmeng.pinduoduo",
        "美团" to "com.sankuai.meituan",
        "京东" to "com.jingdong.app.mall",
        "知乎" to "com.zhihu.android",
        "GitHub" to "com.github.android",
        "百度" to "com.baidu.searchbox",
    )

    fun packageOf(label: String): String? = labelToPackage[label]

    private val sites = listOf(
        Regex("""taobao\.com|tmall\.com|tb\.cn""") to "淘宝",
        Regex("""jd\.com|3\.cn""") to "京东",
        Regex("""douyin\.com""") to "抖音",
        Regex("""zhihu\.com""") to "知乎",
        Regex("""github\.com""") to "GitHub",
        Regex("""baidu\.com""") to "百度",
        Regex("""weibo\.com|weibo\.cn""") to "微博",
        Regex("""xiaohongshu\.com""") to "小红书",
    )
    private val urlHost = Regex("""(?i)https?://([^/\s:?#]+)""")

    fun guess(text: String): String? {
        if (text.length > 600) return null
        if (taobaoCode.containsMatchIn(text)) return "淘宝"
        return rules.firstOrNull { it.first.containsMatchIn(text) }?.second
    }

    fun siteOf(text: String): String {
        val host = urlHost.find(text.trim())?.groupValues?.get(1)?.lowercase() ?: return ""
        return sites.firstOrNull { it.first.containsMatchIn(host) }?.second ?: host.removePrefix("www.")
    }
}

class ClipSourceResolver(private val ctx: Context) {
    companion object {
        const val OWN_LABEL = "ime_clip"
        private val known = mapOf(
            "com.tencent.mm" to "微信", "com.tencent.mobileqq" to "QQ", "com.eg.android.AlipayGphone" to "支付宝",
            "com.taobao.taobao" to "淘宝", "com.ss.android.ugc.aweme" to "抖音", "com.xingin.xhs" to "小红书",
            "com.sina.weibo" to "微博", "com.android.chrome" to "Chrome", "com.tencent.mtt" to "QQ浏览器",
            "com.UCMobile" to "UC浏览器", "com.baidu.searchbox" to "百度", "com.zhihu.android" to "知乎",
            "com.jingdong.app.mall" to "京东", "tv.danmaku.bili" to "哔哩哔哩", "com.tencent.wework" to "企业微信",
            "com.alibaba.android.rimet" to "钉钉", "com.ss.android.lark" to "飞书", "com.android.mms" to "短信",
            "com.google.android.apps.messaging" to "信息", "com.android.browser" to "浏览器", "com.miui.notes" to "笔记",
            "com.tencent.docs" to "腾讯文档", "com.google.android.gm" to "Gmail", "org.telegram.messenger" to "Telegram",
        )
        private val surfaces = setOf(
            "com.android.systemui", "com.android.launcher", "com.android.launcher3", "com.miui.home",
            "com.huawei.android.launcher", "com.oppo.launcher", "com.bbk.launcher2", "com.sec.android.app.launcher",
        )
    }

    private val pm = ctx.packageManager
    private val labelCache = HashMap<String, String>()
    private val iconCache = LruCache<String, Drawable>(48)

    fun resolve(clip: ClipData?, now: Long, editorPkg: String?): ClipSourceInfo {
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
        val site = ContentHints.siteOf(text)
        if (clip?.description?.label?.toString() == OWN_LABEL)
            return ClipSourceInfo(ctx.packageName, "青简输入法", 100, "own", site)

        val copiedAt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            clip?.description?.timestamp?.takeIf { it > 0L } ?: now
        } else now

        if (UsageAccess.granted(ctx)) {
            val hit = foregroundAt(copiedAt)
            if (hit != null) {
                val (pkg, resumedAt) = hit
                if (pkg != ctx.packageName && !isSurface(pkg)) {
                    val delta = kotlin.math.abs(copiedAt - resumedAt)
                    val confidence = when {
                        delta <= 5_000L -> 90
                        delta <= 30_000L -> 78
                        delta <= 5 * 60_000L -> 62
                        else -> 52
                    }
                    // 保留命中的包名，即使置信度较低也能显示应用图标。
                    return ClipSourceInfo(pkg, labelOf(pkg), confidence, "usage", site)
                }
            }
        }

        ContentHints.guess(text)?.let { label ->
            val pkg = ContentHints.packageOf(label)
            return ClipSourceInfo(pkg, label, 70, "content", site)
        }

        // 这是弱回退，只在 Usage 与内容规则均无法判断时使用，明确标记低置信度。
        if (editorPkg != null && editorPkg != ctx.packageName && !isSurface(editorPkg)) {
            return ClipSourceInfo(editorPkg, labelOf(editorPkg), 40, "editor", site)
        }
        return ClipSourceInfo(null, "", 0, "unknown", site)
    }

    private fun isSurface(pkg: String) = pkg in surfaces || pkg.startsWith("com.android.launcher")

    /** 返回复制时刻前台应用及其最近一次进入前台的时间。 */
    private fun foregroundAt(t: Long): Pair<String, Long>? {
        for (window in longArrayOf(10 * 60_000L, 60 * 60_000L, 6 * 60 * 60_000L)) {
            scanForeground(t, window)?.let { return it }
        }
        return null
    }

    private fun scanForeground(t: Long, window: Long): Pair<String, Long>? {
        val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return null
        val events = try { usm.queryEvents(t - window, t + 500) } catch (_: Exception) { return null }
        val event = UsageEvents.Event()
        val resumed = if (Build.VERSION.SDK_INT >= 29) UsageEvents.Event.ACTIVITY_RESUMED else UsageEvents.Event.MOVE_TO_FOREGROUND
        val paused = if (Build.VERSION.SDK_INT >= 29) UsageEvents.Event.ACTIVITY_PAUSED else UsageEvents.Event.MOVE_TO_BACKGROUND
        var foreground: String? = null
        var resumedAt = 0L
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.timeStamp > t) break
            val pkg = event.packageName ?: continue
            if (event.eventType == resumed) {
                foreground = pkg
                resumedAt = event.timeStamp
            } else if (event.eventType == paused && foreground == pkg) {
                foreground = null
            }
        }
        val pkg = foreground ?: return null
        return pkg to resumedAt
    }

    fun labelOf(pkg: String): String = labelCache.getOrPut(pkg) {
        try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }
        catch (_: Exception) { known[pkg] ?: pkg.substringAfterLast('.') }
    }

    fun iconOf(pkg: String): Drawable? {
        iconCache.get(pkg)?.let { return it }
        val drawable = try { pm.getApplicationIcon(pkg) } catch (_: Exception) { return null }
        iconCache.put(pkg, drawable)
        return drawable
    }
}
