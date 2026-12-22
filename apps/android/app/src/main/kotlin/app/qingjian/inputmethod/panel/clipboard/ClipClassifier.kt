package app.qingjian.inputmethod.panel.clipboard

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * 剪贴板条目的类别。注意：上一版的 CODE 是"验证码"，现在改叫 VERIFY；CODE 现在表示"程序代码"。
 */
enum class ClipKind(val label: String) {
    PHONE("电话"), URL("网址"), IP("IP地址"), EMAIL("邮箱"), ADDRESS("地址"), CODE("代码"),
    VERIFY("验证码"), ID_CARD("身份证"), BANK_CARD("银行卡"), EXPRESS("快递单号"), PLATE("车牌"),
    WIFI("Wi-Fi"), SOCIAL("社交账号"), DATE_TIME("日期时间"), TEXT("文本")
}

/**
 * 分类结果。
 *   kind     唯一的主类别。筛选只看它，所以"点电话只会出电话"。
 *   score    把握有多大（0~1），低于 minScore 的一律算普通文本，宁可漏分也不错分。
 *   reason   为什么这样分，调试时用。
 *   contains 文字里还夹着的其他类型（比如一段话里有网址）。它不影响主类别，也不参与严格筛选，只用来打角标。
 */
class ClipInfo(val kind: ClipKind, val score: Float, val reason: String, val contains: Set<ClipKind> = emptySet())

/**
 * 严格的剪贴板分类。
 *
 * 为什么以前分类不明确：只看"像不像"，没有"整条必须是它"的要求，也没有校验。
 * 现在的规则是：
 *   1. 号码、网址、IP、邮箱、身份证、银行卡、车牌：整条必须完全符合格式，身份证和银行卡还要过校验位，IP 每段必须在 0~255
 *   2. 地址、代码：没有固定格式，用多条特征打分，达不到把握就算普通文本
 *   3. 判断有先后顺序，每条只归一个类别
 *   4. 夹在文字里的号码、网址不改变类别，单独记在 contains 里
 */
object ClipClassifier {
    /** 规则版本：以后改了规则就加 1，缓存里旧版本的结果会自动重新分析 */
    const val VERSION = 2

    var minScore = 0.7f                // 把握低于这个值的算普通文本
    var pureDigitsAsVerify = true      // 纯 4~8 位数字当验证码；复制短数字比较多的话可以关掉

    // ───────── 电话 ─────────
    private const val MOBILE = """(?:(?:\+?86|0086)[ -]?)?1[3-9]\d[ -]?\d{4}[ -]?\d{4}"""
    private const val LANDLINE = """0\d{2,3}[ -]?\d{7,8}(?:[ -]?\d{1,6})?"""
    private const val HOTLINE = """[48]00[ -]?\d{3}[ -]?\d{4}"""
    private const val ONE_PHONE = "(?:$MOBILE|$LANDLINE|$HOTLINE)"
    private const val LABEL = """(?:(?:联系电话|电话|手机号码|手机号|手机|座机|tel|phone)\s*[:：]?\s*)"""
    private val phone = Regex("""$LABEL?$ONE_PHONE(?:\s*[,，;；、/\n]\s*$LABEL?$ONE_PHONE)*""", RegexOption.IGNORE_CASE)
    private val phoneInside = Regex("""(?<!\d)(?:(?:\+?86|0086)[ -]?)?1[3-9]\d[ -]?\d{4}[ -]?\d{4}(?!\d)""")

    // ───────── 网址 ─────────
    private val tlds = setOf("com", "cn", "net", "org", "io", "co", "dev", "app", "edu", "gov", "info", "top", "xyz", "me", "tv", "cc",
        "vip", "site", "online", "tech", "cloud", "ai", "shop", "store", "club", "fun", "link", "pro", "biz", "mobi", "asia",
        "hk", "tw", "jp", "kr", "us", "uk", "de", "fr", "ru", "in")
    private val urlScheme = Regex("""[A-Za-z][A-Za-z0-9+.-]*://[^\s/?#]+(?:[/?#]\S*)?""")
    private val hostPort = Regex("""((?:[A-Za-z0-9-]+\.)+[A-Za-z0-9-]+)(?::\d{1,5})?""")
    private val urlInside = Regex("""(?i)https?://[^\s<>"']+""")

    private fun isUrl(t: String): Boolean {
        if (t.any { it.isWhitespace() }) return false
        if (urlScheme.matches(t)) return true
        // 没有协议头：必须是 www. 开头，或者最后一段是常见域名后缀（这样 main.rs、readme.md、3.14、v1.2.3 都不会被当成网址）
        val cut = t.indexOfAny(charArrayOf('/', '?', '#'))
        val host = if (cut < 0) t else t.substring(0, cut)
        val m = hostPort.matchEntire(host) ?: return false
        val labels = m.groupValues[1].lowercase().split('.')
        if (labels.any { it.isEmpty() || it.startsWith("-") || it.endsWith("-") }) return false
        if (host.startsWith("www.", ignoreCase = true)) return labels.last().all { it.isLetter() } && labels.size >= 3
        if (labels.last() !in tlds) return false
        return !labels.all { l -> l.all { it.isDigit() } }
    }

    // ───────── IP ─────────
    private val ipInside = Regex("""(?<![\d.])(?:\d{1,3}\.){3}\d{1,3}(?![\d.])""")

    private fun isIPv4(s: String): Boolean {
        val p = s.split('.')
        return p.size == 4 && p.all { it.length in 1..3 && it.all(Char::isDigit) && (it.length == 1 || it[0] != '0') && it.toInt() <= 255 }
    }

    private fun hexGroup(g: String) = g.length in 1..4 && g.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    private fun isIPv6(a: String): Boolean {
        if (!a.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' } || a.count { it == ':' } < 2) return false
        if ((a.startsWith(":") && !a.startsWith("::")) || (a.endsWith(":") && !a.endsWith("::"))) return false
        val d = a.indexOf("::")
        if (d >= 0 && a.indexOf("::", d + 1) >= 0) return false
        val parts = a.split(':')
        if (d < 0) return parts.size == 8 && parts.all { hexGroup(it) }
        val ne = parts.filter { it.isNotEmpty() }
        return ne.size <= 7 && ne.all { hexGroup(it) }
    }

    private fun portOk(p: String) = p.length in 1..5 && p.all(Char::isDigit) && p.toInt() in 1..65535

    /** IPv4（可带 :端口 或 /前缀长度）、IPv6（可写成 [地址]:端口） */
    private fun isIp(t: String): Boolean {
        if (t.startsWith("[")) {
            val e = t.indexOf(']')
            if (e < 0) return false
            val rest = t.substring(e + 1)
            if (rest.isNotEmpty() && !(rest.startsWith(":") && portOk(rest.substring(1)))) return false
            return isIPv6(t.substring(1, e))
        }
        var core = t
        var prefix: Int? = null
        val slash = core.indexOf('/')
        if (slash >= 0) {
            val ps = core.substring(slash + 1)
            if (ps.isEmpty() || !ps.all(Char::isDigit)) return false
            prefix = ps.toInt()
            core = core.substring(0, slash)
        }
        if (isIPv6(core)) return prefix == null || prefix <= 128
        var port: String? = null
        val colon = core.indexOf(':')
        if (colon >= 0) {
            port = core.substring(colon + 1)
            core = core.substring(0, colon)
            if (!portOk(port)) return false
        }
        if (!isIPv4(core)) return false
        return prefix == null || (port == null && prefix <= 32)
    }

    // ───────── 其他整条格式 ─────────
    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,24}""")
    private val emailInside = email
    private val wifiInside = Regex("""(?i)(?:Wi[ -]?Fi|无线网络|网络名称|SSID)\s*[:：]?\s*[^\s,，;；]{2,}(?:[\s,，;；]+(?:密码|password|pwd)\s*[:：]?\s*[^\s,，;；]{4,})?""")
    private val socialInside = Regex("""(?i)(?:微信号|微信|QQ号|QQ|Telegram|TG|微博|抖音号|小红书号)\s*[:：]?\s*[A-Za-z0-9_@.-]{4,32}""")
    private val dateTimeInside = Regex("""(?:(?:会议时间|时间|日期|创建时间|发送时间)\s*[:：]?\s*)?(?:20\d{2}[-/.年]\d{1,2}[-/.月]\d{1,2}日?(?:\s*[T ]?\d{1,2}:\d{2}(?::\d{2})?)?|\d{1,2}月\d{1,2}日(?:\s*\d{1,2}:\d{2})?)""")
    private val idCard = Regex("""[1-9]\d{5}(?:18|19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx]""")
    private val plate = Regex("""[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领][A-HJ-NP-Z][A-HJ-NP-Z0-9]{4,5}[A-HJ-NP-Z0-9挂学警港澳]""")
    private val codeWord = Regex("""验证码|校验码|动态码|确认码|取件码|提取码|code""", RegexOption.IGNORE_CASE)
    private val codeNumber = Regex("""(?<!\d)\d{4,8}(?!\d)""")
    private val express = Regex("""SF\d{12,15}|JD[A-Z]{0,2}\d{10,15}|YT\d{13}|[A-Z]{2}\d{9}[A-Z]{2}""")

    private fun idChecksumOk(s: String): Boolean {
        val w = intArrayOf(7, 9, 10, 5, 8, 4, 2, 1, 6, 3, 7, 9, 10, 5, 8, 4, 2)
        var sum = 0
        for (i in 0 until 17) sum += (s[i] - '0') * w[i]
        return "10X98765432"[sum % 11] == s[17].uppercaseChar()
    }

    private fun luhnOk(d: String): Boolean {
        var sum = 0
        var alt = false
        for (i in d.length - 1 downTo 0) {
            var n = d[i] - '0'
            if (alt) { n *= 2; if (n > 9) n -= 9 }
            sum += n
            alt = !alt
        }
        return sum % 10 == 0
    }

    // ───────── 地址（打分） ─────────
    private val addrLabel = Regex("""^(?:收货地址|详细地址|地址|收件地址|寄件地址)\s*[:：]\s*""")
    private val addrProv = Regex("省|自治区|特别行政区|市")
    private val addrDist = Regex("区|县|旗|盟|州")
    private val addrRoad = Regex("路|街|大道|道|巷|弄|胡同|村|镇|乡|开发区|园区|工业园|大厦|广场|小区|花园")
    private val addrNum = Regex("""\d+(?:-\d+)?\s*(?:号|栋|幢|座|单元|室|楼|层|户)|[一二三四五六七八九十百]+号""")
    private val chatWords = Regex("[我你他她它们的了吗呢吧啊]")

    private fun addressLineScore(l: String): Float {
        if (l.length < 6 || l.length > 100) return 0f
        if (l.any { it in "。！？!?;；" }) return 0f                              // 带句号的是句子，不是地址
        val ok = l.count { it in '\u4e00'..'\u9fff' || it.isDigit() || it in "-#号()（）·" }
        if (ok < l.length * 0.75f) return 0f
        val prov = addrProv.containsMatchIn(l)
        val dist = addrDist.containsMatchIn(l)
        val road = addrRoad.containsMatchIn(l)
        val num = addrNum.containsMatchIn(l)
        var s = 0f
        if (road && num) s = 0.85f
        if (prov && dist && (road || num)) s = max(s, 0.85f)
        if (prov && dist && road && num) s = 0.95f
        if (chatWords.findAll(l).count() >= 3) s -= 0.3f                          // 口语词太多，更像一句话
        return s
    }

    /** 最多 3 行：一行是地址，其余行只能是电话或很短的姓名（快递收件信息的样子） */
    private fun addressScore(t: String): Float {
        val lines = t.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty() || lines.size > 3 || t.length > 150) return 0f
        val scores = lines.map { addressLineScore(addrLabel.replace(it, "")) }
        val best = scores.maxOrNull() ?: 0f
        if (best < 0.8f) return 0f
        for ((i, l) in lines.withIndex()) {
            if (scores[i] >= 0.8f || phone.matches(l) || l.length <= 8) continue
            return 0f
        }
        return best
    }

    // ───────── 代码（打分） ─────────
    private val kwLine = Regex("""^\s*(?:import |from \w+ import |package |#include|using |namespace |public |private |protected |internal |static |final |abstract |class |interface |enum |object |fun |func |function |def |fn |let |const |var |val |return\b|if\s*\(|for\s*\(|while\s*\(|else\b|elif\b|try\b|catch\b|switch\s*\(|@\w+|//|/\*|\*/|#!)""")
    private val kwStart = Regex("""^(?:import |from [\w.]+ import |package |#include|using |public |private |protected |static |final |class |interface |enum |fun |func |function |def |fn |let |const |var |val |return\b|@\w+)""")
    private val symLine = Regex("""(?:[;{}]\s*$|=>|->|::|==|!=|&&|\|\||\+\+|\w\(.*\)\s*[;{]?\s*$)""")
    private val callRe = Regex("""[A-Za-z_]\w*\(.*\)""")
    private val assignRe = Regex("""[A-Za-z_][\w.\[\]]*\s*(?:=|\+=|-=|=>|->|==|!=)\s*\S""")
    private val methodRe = Regex("""\w(?:\.|::)\w+\(""")
    private val sqlRe = Regex("""^(?:select\s.+\sfrom\s|insert\s+into\s|update\s+\w+\s+set\s|delete\s+from\s|create\s+table\s)""", RegexOption.IGNORE_CASE)
    private val htmlTag = Regex("""<[A-Za-z!?/][^>]*>""")
    private val shellCmd = Regex("""^(?:[$#]\s+)?(git|npm|npx|yarn|pnpm|pip3?|python3?|cd|ls|cat|sudo|curl|wget|adb|docker|kubectl|cargo|rustc|gradle|\./gradlew|make|mkdir|rm|cp|mv|chmod|ssh|scp|apt(?:-get)?|brew|java|node|go|export)\s+(\S.*)$""")
    private val subCommands = setOf("clone", "install", "run", "build", "commit", "push", "pull", "status", "add", "checkout", "init",
        "start", "test", "update", "remove", "uninstall", "logcat", "shell", "devices", "reset", "log", "diff", "merge", "branch")

    private fun cjkRatio(t: String) = t.count { it in '\u4e00'..'\u9fff' }.toFloat() / max(1, t.length)

    private fun shellLike(l: String): Boolean {
        val m = shellCmd.matchEntire(l) ?: return false
        val first = m.groupValues[2].substringBefore(' ')
        return first.startsWith("-") || first.contains('/') || first.contains('.') || first in subCommands   // make sure you… 这种英文句子不算
    }

    private fun jsonOk(t: String): Boolean = try {
        if (t.startsWith("{")) JSONObject(t).length() > 0 && t.contains('"') && t.contains(':')
        else JSONArray(t).length() > 0 && t.contains(',') && (t.contains('"') || t.contains('{') || t.any { it.isDigit() })
    } catch (e: Exception) { false }

    private fun singleLineCode(l: String): Float {
        if (l.any { it in "。，！？" }) return 0f
        if (shellLike(l)) return 0.88f
        if (sqlRe.containsMatchIn(l)) return 0.9f
        var sig = 0
        val strong = kwStart.containsMatchIn(l)
        if (kwLine.containsMatchIn(l)) sig++
        if (callRe.containsMatchIn(l)) sig++
        if (assignRe.containsMatchIn(l)) sig++
        if (l.endsWith(";") || l.endsWith("{") || l.endsWith("}")) sig++
        if (methodRe.containsMatchIn(l)) sig++
        if (cjkRatio(l) > 0.2f) sig--
        if (strong && sig >= 2) return 0.85f                                      // val x = 1 这种以声明关键字开头的
        if (sig >= 3) return 0.88f
        return 0f
    }

    private fun codeScore(t: String): Float {
        if (t.length < 4) return 0f
        if (((t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))) && jsonOk(t)) return 0.95f
        if (t.startsWith("<") && t.endsWith(">") && htmlTag.findAll(t).count() >= 2) return 0.9f
        val lines = t.lines().filter { it.isNotBlank() }
        if (lines.size == 1) return singleLineCode(lines[0].trim())
        val n = lines.size.toFloat()
        val kr = lines.count { kwLine.containsMatchIn(it) } / n
        val sr = lines.count { symLine.containsMatchIn(it) } / n
        val ir = lines.count { it.startsWith("  ") || it.startsWith("\t") } / n
        var s = 0.5f * kr + 0.35f * sr + 0.15f * ir
        if (cjkRatio(t) > 0.3f && kr < 0.3f) s *= 0.5f                            // 中文占大头又没几行像代码，多半是文章
        return if (s >= 0.4f && (kr >= 0.2f || sr >= 0.5f)) min(0.97f, 0.6f + s * 0.6f) else 0f
    }

    // ───────── 对外 ─────────
    /** 全角转半角，去掉复制时常带的不可见字符 */
    private fun normalize(s: String): String = buildString(s.length) {
        for (c in s) {
            when {
                c in '０'..'９' -> append(('0'.code + (c - '０')).toChar())
                c in 'Ａ'..'Ｚ' -> append(('A'.code + (c - 'Ａ')).toChar())
                c in 'ａ'..'ｚ' -> append(('a'.code + (c - 'ａ')).toChar())
                c == '＋' -> append('+')
                c == '－' || c == '—' || c == '–' -> append('-')
                c == '\u00A0' || c == '\u3000' -> append(' ')
                c == '\u200B' || c == '\u200C' || c == '\u200D' || c == '\uFEFF' -> Unit
                else -> append(c)
            }
        }
    }

    private fun findContains(t: String): Set<ClipKind> {
        if (t.length > 5000) return emptySet()
        val s = HashSet<ClipKind>()
        if (phoneInside.containsMatchIn(t)) s.add(ClipKind.PHONE)
        if (urlInside.containsMatchIn(t)) s.add(ClipKind.URL)
        if (ipInside.findAll(t).any { isIPv4(it.value) }) s.add(ClipKind.IP)
        if (emailInside.containsMatchIn(t)) s.add(ClipKind.EMAIL)
        if (wifiInside.containsMatchIn(t)) s.add(ClipKind.WIFI)
        if (socialInside.containsMatchIn(t)) s.add(ClipKind.SOCIAL)
        if (dateTimeInside.containsMatchIn(t)) s.add(ClipKind.DATE_TIME)
        // 混合文本中的敏感号码也参与分类筛选，但先做格式校验，避免普通数字串误判。
        idCard.findAll(t).forEach { if (idChecksumOk(it.value)) s.add(ClipKind.ID_CARD) }
        Regex("""(?<!\d)(?:[3-6]\d{15,18})(?!\d)""").findAll(t).forEach {
            val digits = it.value
            if (luhnOk(digits)) s.add(ClipKind.BANK_CARD)
        }
        express.findAll(t).forEach { s.add(ClipKind.EXPRESS) }
        plate.findAll(t.uppercase()).forEach { s.add(ClipKind.PLATE) }
        if (addressScore(t) >= 0.8f) s.add(ClipKind.ADDRESS)
        if (codeScore(t) >= minScore) s.add(ClipKind.CODE)
        if (codeWord.containsMatchIn(t) && codeNumber.containsMatchIn(t)) s.add(ClipKind.VERIFY)
        return s
    }

    fun analyze(raw: String): ClipInfo {
        val t = normalize(raw).trim()
        if (t.isEmpty()) return ClipInfo(ClipKind.TEXT, 1f, "空内容")
        val contains = findContains(t)
        fun hit(k: ClipKind, s: Float, why: String): ClipInfo =
            if (s >= minScore) ClipInfo(k, s, why, contains - k) else ClipInfo(ClipKind.TEXT, 1f, "把握不足（$why）", contains)

        val oneLine = t.length <= 300 && !t.contains('\n')
        if (oneLine) {
            if (isUrl(t)) return hit(ClipKind.URL, 0.98f, "网址格式")
            if (isIp(t)) return hit(ClipKind.IP, 0.98f, "IP 格式，每段 0~255")
            if (email.matches(t)) return hit(ClipKind.EMAIL, 0.98f, "邮箱格式")
        }
        if (t.length <= 300 && phone.matches(t)) return hit(ClipKind.PHONE, 0.97f, "整条是电话号码")
        if (wifiInside.matches(t)) return hit(ClipKind.WIFI, 0.94f, "Wi-Fi名称或密码信息")
        if (socialInside.matches(t)) return hit(ClipKind.SOCIAL, 0.92f, "社交账号格式")
        if (dateTimeInside.matches(t)) return hit(ClipKind.DATE_TIME, 0.9f, "日期或时间格式")
        if (oneLine) {
            val d = t.replace(" ", "").replace("-", "")
            if (d.length == 18 && idCard.matches(d) && idChecksumOk(d)) return hit(ClipKind.ID_CARD, 0.99f, "身份证，校验位正确")
            if (d.length in 16..19 && d.all(Char::isDigit) && d[0] in '3'..'6' && luhnOk(d)) return hit(ClipKind.BANK_CARD, 0.95f, "银行卡，Luhn 校验通过")
            if (plate.matches(t.uppercase())) return hit(ClipKind.PLATE, 0.95f, "车牌格式")
            if (t.length <= 60 && codeWord.containsMatchIn(t) && codeNumber.containsMatchIn(t)) return hit(ClipKind.VERIFY, 0.95f, "带验证码字样")
            if (pureDigitsAsVerify && t.all(Char::isDigit) && t.length in 4..8) return hit(ClipKind.VERIFY, 0.7f, "纯数字短串")
            if (express.matches(t)) return hit(ClipKind.EXPRESS, 0.9f, "快递单号格式")
        }
        val code = codeScore(t)
        if (code >= minScore) return hit(ClipKind.CODE, code, "代码特征")
        val addr = addressScore(t)
        if (addr >= minScore) return hit(ClipKind.ADDRESS, addr, "地址结构")
        return ClipInfo(ClipKind.TEXT, 1f, "普通文本", contains)
    }

    fun classify(raw: String): ClipKind = analyze(raw).kind

    /** 这些类别属于敏感信息：建议不同步云端、不进联想词库，验证码几分钟后自动清掉 */
    fun isSensitive(kind: ClipKind) = kind == ClipKind.PHONE || kind == ClipKind.ID_CARD || kind == ClipKind.BANK_CARD || kind == ClipKind.VERIFY

    /** 列表里显示用的打码文本 */
    fun maskForDisplay(raw: String, kind: ClipKind): String {
        val t = normalize(raw).trim()
        val digits = t.filter { it.isDigit() }
        return when (kind) {
            ClipKind.PHONE -> if (digits.length >= 11 && !Regex("""[,，;；、/\n]""").containsMatchIn(t)) {
                val d = digits.takeLast(11)
                d.substring(0, 3) + "****" + d.substring(7)
            } else t.replace(Regex("""\d(?=\d{4})"""), "*")
            ClipKind.ID_CARD -> digits.take(6) + "********" + t.takeLast(4)
            ClipKind.BANK_CARD -> "**** **** **** " + digits.takeLast(4)
            ClipKind.VERIFY -> t.replace(Regex("""\d"""), "•")
            else -> t
        }
    }

    /**
     * 自检：返回和预期不一致的用例，空列表表示全部通过。启动时在调试版本里调用一次，
     * 以后每次改规则都跑一遍，防止"改好这个又弄坏那个"。
     */
    fun selfTest(): List<String> {
        val cases = listOf(
            "13812345678" to ClipKind.PHONE, "138 1234 5678" to ClipKind.PHONE, "+86 138-1234-5678" to ClipKind.PHONE,
            "021-12345678" to ClipKind.PHONE, "400-123-4567" to ClipKind.PHONE, "电话：13812345678" to ClipKind.PHONE,
            "13812345678,13987654321" to ClipKind.PHONE,
            "192.168.1.1" to ClipKind.IP, "192.168.1.1:8080" to ClipKind.IP, "10.0.0.0/24" to ClipKind.IP, "::1" to ClipKind.IP,
            "[2001:db8::1]:443" to ClipKind.IP, "fe80::1" to ClipKind.IP,
            "256.1.1.1" to ClipKind.TEXT, "1.2.3" to ClipKind.TEXT, "1.2.3.4.5" to ClipKind.TEXT, "3.14" to ClipKind.TEXT,
            "v1.2.3" to ClipKind.TEXT, "01.2.3.4" to ClipKind.TEXT,
            "https://www.baidu.com/s?wd=1" to ClipKind.URL, "www.baidu.com" to ClipKind.URL, "baidu.com" to ClipKind.URL,
            "weixin://dl/scan" to ClipKind.URL, "main.rs" to ClipKind.TEXT, "readme.md" to ClipKind.TEXT, "a.b" to ClipKind.TEXT,
            "abc@example.com" to ClipKind.EMAIL, "abc@" to ClipKind.TEXT,
            "11010519491231002X" to ClipKind.ID_CARD, "110105194912310021" to ClipKind.TEXT,
            "4111111111111111" to ClipKind.BANK_CARD, "4111111111111112" to ClipKind.TEXT,
            "粤B12345" to ClipKind.PLATE, "京A12345" to ClipKind.PLATE,
            "验证码 123456，5分钟内有效" to ClipKind.VERIFY, "123456" to ClipKind.VERIFY, "123" to ClipKind.TEXT,
            "SF1234567890123" to ClipKind.EXPRESS, "1700000000000" to ClipKind.TEXT,
            "北京市海淀区中关村大街1号" to ClipKind.ADDRESS, "广东省深圳市南山区科技园南路18号" to ClipKind.ADDRESS,
            "收货地址：上海市浦东新区世纪大道100号" to ClipKind.ADDRESS,
            "我在北京市出差" to ClipKind.TEXT, "知道这个道理" to ClipKind.TEXT, "今天去了朝阳路吃饭，路上很堵" to ClipKind.TEXT,
            "张三\n13812345678\n上海市浦东新区世纪大道100号3栋502室" to ClipKind.ADDRESS,
            "val x = foo(bar)" to ClipKind.CODE, "fun main() {\n    println(\"hi\")\n}" to ClipKind.CODE,
            "git clone https://github.com/a/b.git" to ClipKind.CODE, "{\"a\":1}" to ClipKind.CODE,
            "[笑]" to ClipKind.TEXT, "{abc}" to ClipKind.TEXT, "今天天气不错(哈哈)" to ClipKind.TEXT,
            "SELECT * FROM users WHERE id = 1" to ClipKind.CODE, "<div class=\"a\">hi</div>" to ClipKind.CODE,
            "let me know when you are free" to ClipKind.TEXT, "make sure you are ok" to ClipKind.TEXT, "你好，明天见" to ClipKind.TEXT,
            "def add(a, b):\n    return a + b" to ClipKind.CODE, "import os\nimport sys\nprint(os.name)" to ClipKind.CODE,
            "if (x > 1) {\n  y = 2;\n}" to ClipKind.CODE,
            "今天开会讨论了三个议题：\n1. 预算\n2. 排期\n3. 人员" to ClipKind.TEXT,
            "Hello world, this is a test (really)." to ClipKind.TEXT,
            "val x = 1" to ClipKind.CODE, "return to home (now)" to ClipKind.TEXT, "let me know (ok)" to ClipKind.TEXT,
            "const a = 5;" to ClipKind.CODE, "ls -la /sdcard" to ClipKind.CODE, "cd /sdcard/DCIM" to ClipKind.CODE,
            "Wi-Fi: HomeNet 密码: qingjian2026" to ClipKind.WIFI,
            "微信号：qingjian_88" to ClipKind.SOCIAL,
            "会议时间：2026-12-22 18:30" to ClipKind.DATE_TIME
        )
        val bad = ArrayList<String>()
        for ((text, want) in cases) {
            val got = analyze(text)
            if (got.kind != want) bad.add("「${text.replace("\n", "⏎")}」应为 $want，实际 ${got.kind}（${got.reason}）")
        }
        return bad
    }
}