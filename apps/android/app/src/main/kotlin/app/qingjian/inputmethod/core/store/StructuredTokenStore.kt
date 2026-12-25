package app.qingjian.inputmethod.core.store

import android.content.Context

/**
 * 本机结构化词条。只存储用户明确输入并以空格/分隔符结束的混合字母数字符号串或 IPv4 地址；
 * 不接云端、不参与私密输入，也不写入统计数据。
 */
object StructuredTokenStore {
    private const val PREFS = "qingjian_structured_token_memory"
    private const val KEY_TOKENS = "tokens"
    private const val MAX_TOKENS = 600

    @Synchronized
    fun remember(context: Context, token: String) {
        if (!isRememberable(token)) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val tokens = LinkedHashSet(prefs.getStringSet(KEY_TOKENS, emptySet()).orEmpty())
        tokens.remove(token)
        tokens.add(token)
        while (tokens.size > MAX_TOKENS) {
            val oldest = tokens.firstOrNull() ?: break
            tokens.remove(oldest)
        }
        prefs.edit().putStringSet(KEY_TOKENS, tokens).apply()
    }

    @Synchronized
    fun forget(context: Context, token: String) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val tokens = LinkedHashSet(prefs.getStringSet(KEY_TOKENS, emptySet()).orEmpty())
        if (tokens.remove(token)) prefs.edit().putStringSet(KEY_TOKENS, tokens).apply()
    }

    @Synchronized
    fun suggest(context: Context, prefix: String): List<String> {
        if (prefix.length < 2) return emptyList()
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_TOKENS, emptySet()).orEmpty()
            .asSequence()
            .filter(::isRememberable)
            .filter { it.length > prefix.length && it.startsWith(prefix) }
            .sortedWith(compareBy<String>({ it.length }, { it }))
            .take(5)
            .toList()
    }

    private fun isRememberable(token: String): Boolean {
        if (token.length !in 4..64 || token.any { it.isWhitespace() || it.code >= 128 }) return false
        // IPv4 地址允许纯数字与点号；校验四段范围，避免把任意数字/标点串当成地址记忆。
        if (token.matches(IPV4_PATTERN)) {
            return token.split('.').all { part -> part.isNotEmpty() && part.toIntOrNull()?.let { it in 0..255 } == true }
        }
        // 其余结构化词条必须同时含字母与数字/符号，例如 aDm8h%MdA。
        val hasLetter = token.any(Char::isLetter)
        val hasDigit = token.any(Char::isDigit)
        val hasSymbol = token.any { !it.isLetterOrDigit() }
        return hasLetter && (hasDigit || hasSymbol)
    }

    private val IPV4_PATTERN = Regex("""\d{1,3}(?:\.\d{1,3}){3}""")
}
