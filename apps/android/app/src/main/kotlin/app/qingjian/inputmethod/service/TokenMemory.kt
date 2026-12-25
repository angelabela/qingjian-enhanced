package app.qingjian.inputmethod.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import app.qingjian.inputmethod.panel.clipboard.ClipClassifier
import kotlin.math.exp
import kotlin.math.ln

/**
 * 英文模式的账号/混合编码连续组词规则。
 * 字母和数字始终接入；'、_、- 仅在前一位是 ASCII 字母/数字时接入；
 * 其余账号符号仅在串中已有数字或内部大写时接入，普通英文标点仍作边界。
 */
object EnglishJoin {
    private const val SYMBOLS = "@#$%^&*_-+=~!.:/\\|"
    fun joins(ch: Char, composing: String): Boolean {
        if (ch.code < 128 && ch.isLetterOrDigit()) return true
        if (composing.isEmpty()) return false
        if (ch == '\'' || ch == '_' || ch == '-') {
            return composing.last().let { it.code < 128 && it.isLetterOrDigit() }
        }
        if (ch in SYMBOLS) return composing.any { it.isDigit() } || composing.drop(1).any { it.isUpperCase() }
        return false
    }
}

/** 本地英文 token 记忆的规则层：只记非普通词库串，并排除剪贴板分类器识别的敏感类型。 */
object TokenRules {
    fun qualifies(t: String, isSensitive: (String) -> Boolean = { false }): Boolean {
        if (t.length !in 4..64 || !t.all { it.code in 33..126 } || !t.any { it.isLetter() }) return false
        val innerUpper = t.drop(1).any { it.isUpperCase() }
        val hasDigit = t.any { it.isDigit() }
        val hasSymbol = t.any { !it.isLetterOrDigit() }
        if (!(innerUpper || hasDigit || hasSymbol)) return false
        return !isSensitive(t)
    }

    fun stripTail(t: String): String =
        t.trimEnd(',', '.', ';', ':', '?', '，', '。', '；', '：', '？', '、')
}

/** 纯 Kotlin 记忆索引，包含计数、最近时间、容量淘汰和前缀建议。 */
class TokenIndex(var capacity: Int = 500) {
    private data class Entry(var count: Int, var last: Long)
    private val map = LinkedHashMap<String, Entry>()
    val size: Int get() = map.size

    fun learn(t: String, now: Long) {
        map[t]?.let { it.count++; it.last = now } ?: run { map[t] = Entry(1, now); evict() }
    }
    fun forget(t: String) {
        map.remove(t)
        if (map.isEmpty()) return
        val lower = t.lowercase()
        map.keys.filter { it.lowercase() == lower }.toList().forEach { map.remove(it) }
    }
    fun clear() = map.clear()

    fun suggest(typed: String, now: Long, limit: Int = 3, minCount: Int = 1): List<String> {
        if (typed.length < 2) return emptyList()
        val p = typed.lowercase()
        return map.entries.asSequence()
            .filter { it.value.count >= minCount }
            .filter { (t, _) -> (t.lowercase().startsWith(p) && t.length > typed.length) || (t.lowercase() == p && t != typed) }
            .map { (t, e) ->
                (ln(1.0 + e.count) + (if (t.startsWith(typed)) 1.0 else 0.0) +
                    exp(-(now - e.last).coerceAtLeast(0L) / 604_800_000.0)) to t
            }
            .sortedByDescending { it.first }
            .take(limit)
            .map { it.second }
            .toList()
    }

    private fun evict() {
        if (map.size <= capacity) return
        val victim = map.entries.minWithOrNull(compareBy({ it.value.count }, { it.value.last })) ?: return
        map.remove(victim.key)
    }

    fun serialize(): String = map.entries.joinToString("\n") { "${it.key}\u0001${it.value.count}\u0001${it.value.last}" }

    fun load(raw: String) {
        map.clear()
        if (raw.isEmpty()) return
        raw.split('\n').forEach { line ->
            val f = line.split('\u0001')
            if (f.size < 3) return@forEach
            val count = f[1].toIntOrNull() ?: return@forEach
            val last = f[2].toLongOrNull() ?: return@forEach
            if (f[0].isNotEmpty()) map[f[0]] = Entry(count.coerceAtLeast(1), last)
        }
        evict()
    }
}

/**
 * 从真实编辑框光标前文本学习完整 token，不依赖 Composer 内部缓冲区。
 * 密码、无痕、私密和直接输入字段都拒绝学习/提示；数据只写本机 SharedPreferences。
 */
class TokenMemory(
    ctx: Context,
    private val isSensitive: (String) -> Boolean = { ClipClassifier.isSensitive(ClipClassifier.classify(it)) }
) {
    var enabled = true
    var minCountToSuggest = 1
    private val index = TokenIndex()
    private val prefs = ctx.applicationContext.getSharedPreferences("token_memory", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private var saving = false

    init { index.load(prefs.getString("items", "").orEmpty()) }

    fun canLearn(info: EditorInfo?, passwordActive: Boolean, privateActive: Boolean = false, directInput: Boolean = false): Boolean {
        if (!enabled || passwordActive || privateActive || directInput || info == null) return false
        if (PasswordGuard.isPassword(info)) return false
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0) return false
        return true
    }

    fun onCommitted(ic: InputConnection?, committed: CharSequence, canLearn: Boolean) {
        if (!canLearn || ic == null || committed.isEmpty() || !committed.last().isWhitespace()) return
        // 有些编辑器 commitText 后立即读取会拿到旧快照；分时补读，成功记忆同一 token 不会重复增加次数。
        learnBeforeCursor(ic)
        main.postDelayed({ learnBeforeCursor(ic) }, 80L)
        main.postDelayed({ learnBeforeCursor(ic) }, 260L)
    }

    fun onFinishInput(ic: InputConnection?, canLearn: Boolean) {
        if (!canLearn || ic == null) return
        // 结束输入时先同步读取，再趁 InputConnection 尚有效补读一次。
        learnBeforeCursor(ic)
        main.postDelayed({ learnBeforeCursor(ic) }, 120L)
    }

    private fun learnBeforeCursor(ic: InputConnection) {
        val before = runCatching { ic.getTextBeforeCursor(160, 0)?.toString() }.getOrNull() ?: return
        // 不依赖 Composer 的内部 token buffer：以编辑框真实光标前内容为准，取最后一个空白分隔片段。
        val raw = before.trimEnd().takeLastWhile { !it.isWhitespace() }
        val token = TokenRules.stripTail(raw)
        if (TokenRules.qualifies(token, isSensitive)) learn(token)
    }

    fun learn(token: String) {
        if (!TokenRules.qualifies(token, isSensitive)) return
        index.learn(token, System.currentTimeMillis())
        scheduleSave()
    }

    fun suggest(typed: String, passwordActive: Boolean, privateActive: Boolean = false, limit: Int = 3): List<String> {
        if (!enabled || passwordActive || privateActive) return emptyList()
        return index.suggest(typed, System.currentTimeMillis(), limit, minCountToSuggest)
    }

    fun forget(token: String) { index.forget(token); scheduleSave() }
    fun clear() { index.clear(); scheduleSave() }
    val count: Int get() = index.size

    private fun scheduleSave() {
        if (saving) return
        saving = true
        main.postDelayed({
            saving = false
            prefs.edit().putString("items", index.serialize()).apply()
        }, 2_000L)
    }

    fun selfTest(): List<String> {
        val bad = ArrayList<String>()
        fun join(s: String): String {
            var current = ""
            for (ch in s) { if (EnglishJoin.joins(ch, current)) current += ch else break }
            return current
        }
        val joins = listOf("CMCCAdmin" to "CMCCAdmin", "aDm8H%MdA" to "aDm8H%MdA", "Hello, world" to "Hello",
            "hello! x" to "hello", "abc123" to "abc123", "I'm" to "I'm", "iPhone!" to "iPhone!", "e-mail" to "e-mail")
        joins.forEach { (input, expected) -> if (join(input) != expected) bad.add("EnglishJoin $input: expected $expected, got ${join(input)}") }
        val qualifies = listOf("CMCCAdmin" to true, "aDm8H%MdA" to true, "hello" to false, "Hello" to false,
            "12345678" to false, "abc123" to true, "a1" to false, "中文abc1" to false, "wifi_pwd" to true)
        qualifies.forEach { (token, expected) -> if (TokenRules.qualifies(token) != expected) bad.add("TokenRules $token expected $expected") }
        if (TokenRules.qualifies("Abc12345") { true }) bad.add("sensitive token should not qualify")
        val ix = TokenIndex()
        ix.learn("CMCCAdmin", 0); ix.learn("aDm8H%MdA", 0); ix.learn("CMCCAdmin", 0)
        val cases = listOf("cm" to listOf("CMCCAdmin"), "aD" to listOf("aDm8H%MdA"), "c" to emptyList(),
            "CMCCAdmin" to emptyList(), "cmccadmin" to listOf("CMCCAdmin"), "zz" to emptyList())
        cases.forEach { (typed, expected) -> if (ix.suggest(typed, 0) != expected) bad.add("TokenIndex $typed expected $expected got ${ix.suggest(typed, 0)}") }
        return bad
    }
}
