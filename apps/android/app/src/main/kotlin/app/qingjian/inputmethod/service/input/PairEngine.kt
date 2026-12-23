package app.qingjian.inputmethod.service.input

import android.view.KeyEvent
import android.view.inputmethod.InputConnection

/*
 * 成对符号规则：括号、引号、书名号等，中英文模式都支持。
 * 规则本身不依赖 Android（只处理字符串），所以可以单独测试；最下面的 PairApplier 才负责把结果写进输入框。
 * 规则的预期结果在 selfTest() 里，改规则前后各跑一遍。
 */

/** 引擎给出的动作，由调用方（PairApplier）执行。返回 null 表示"没有特殊处理，照常输入这个字符" */
sealed class PairAction {
    /** 提交 text，然后光标向左退 cursorBack 个字符（成对符号：提交 "()"，退 1，光标就在中间） */
    class Insert(val text: String, val cursorBack: Int) : PairAction()
    /** 不输入，光标右移一位（跳过已有的右括号） */
    object SkipOver : PairAction()
    /** 用 open + 选中的文字 + close 替换选中的文字 */
    class Wrap(val open: String, val close: String) : PairAction()
    /** 删除光标前 before 个、后 after 个字符（退格时一起删掉空的一对） */
    class DeleteAround(val before: Int, val after: Int) : PairAction()
}

/**
 * 输入时的环境。
 *   before   光标前的文字，取最近 400 个字符左右就够（用 InputConnection.getTextBeforeCursor）
 *   after    光标后的文字，取 20 个字符左右（getTextAfterCursor）
 *   selected 选中的文字，没有选中传 ""
 *   chinese  当前是不是中文标点模式（中文模式下按 ( 出 （，按 " 出 “ 或 ” …）
 *   enabled  密码框、网址框、数字框传 false，不做任何处理
 */
class PairContext(
    val before: String,
    val after: String,
    val selected: String = "",
    val chinese: Boolean = false,
    val enabled: Boolean = true
)

class PairOptions {
    var autoPair = true          // 输入左括号 / 引号时自动补右边
    var smartQuotes = true       // 中文模式下 " ' 自动分辨是左引号还是右引号
    var overtype = true          // 输入右括号时，如果后面正好是它，就跳过去而不是再输一个
    var wrapSelection = true     // 选中文字再输入左括号 / 引号，用括号把文字包起来
    var backspacePair = true     // 光标在一对空符号中间时，退格一起删掉
}

enum class PairIssueType { UNCLOSED, STRAY, MIXED }

/** 一处配对问题：UNCLOSED 没闭合，STRAY 多余的右符号，MIXED 全角半角混用（如 （abc) ） */
class PairIssue(val type: PairIssueType, val index: Int, val message: String)

class PairEngine(val opt: PairOptions = PairOptions()) {

    private companion object {
        const val WINDOW = 400
        const val SYM = "\"'`"                                   // 左右一样的符号
        val openClose: Map<Char, Char> = mapOf(
            '(' to ')', '[' to ']', '{' to '}',
            '（' to '）', '【' to '】', '｛' to '｝', '［' to '］', '《' to '》', '〈' to '〉',
            '「' to '」', '『' to '』', '〔' to '〕', '〖' to '〗', '“' to '”', '‘' to '’'
        )
        val opens: Set<Char> = openClose.keys
        val closes: Set<Char> = openClose.values.toSet()
        // 中文模式下，键盘上的 ASCII 符号变成中文符号（< 变书名号）
        val cnOpen = mapOf('(' to '（', '[' to '【', '{' to '｛', '<' to '《')
        val cnClose = mapOf(')' to '）', ']' to '】', '}' to '｝', '>' to '》')
        // 全角括号 → 对应的半角，用来判断两边能不能配成一对（允许（abc) 这种混用也配上，再提示"混用"）
        val canon = mapOf('（' to '(', '）' to ')', '【' to '[', '】' to ']', '｛' to '{', '｝' to '}', '［' to '[', '］' to ']')
        const val CN_OPENERS = "（【｛［《〈「『〔〖“‘"
        const val CN_CLOSERS = "）】｝］》〉」』〕〗”’"
        val cnPairs = mapOf('(' to "（）", '[' to "【】", '{' to "｛｝", '"' to "“”", '\'' to "‘’")
        val enPairs = mapOf('(' to "()", '[' to "[]", '{' to "{}", '"' to "\"\"", '\'' to "''")
        val cnToKey = mapOf('（' to '(', '【' to '[', '｛' to '{', '［' to '[', '“' to '"', '‘' to '\'')
    }

    // ───────── 扫描：找出每个符号的配对 ─────────
    private class Scan(val pairs: IntArray, val stack: List<Int>, val stray: List<Int>)

    private fun aln(c: Char) = c.code < 128 && c.isLetterOrDigit()      // 只算英文字母数字：汉字后面的 ' 是引号，不是撇号

    private fun apostrophe(t: String, i: Int) =
        t[i] == '\'' && i > 0 && i < t.length - 1 && aln(t[i - 1]) && aln(t[i + 1])      // don't、it's 里的撇号不算引号

    private fun canClose(o: Char, c: Char): Boolean {
        val oc = canon[o] ?: o
        val cc = canon[c] ?: c
        if (openClose[oc] == cc) return true
        return (o == '"' && c == '”') || (o == '“' && c == '"') || (o == '\'' && c == '’') || (o == '‘' && c == '\'')
    }

    private fun scan(t: String): Scan {
        val pairs = IntArray(t.length) { -1 }
        val stack = ArrayList<Int>()
        val stray = ArrayList<Int>()
        for (i in t.indices) {
            val c = t[i]
            if (c == '\n') { stack.removeAll { t[it] in SYM }; continue }            // 左右一样的引号不跨行
            if (c in SYM) {
                if (c == '\'' && apostrophe(t, i)) continue
                val top = if (stack.isEmpty()) null else t[stack.last()]
                if (top != null && (top == c || (c == '"' && top == '“') || (c == '\'' && top == '‘'))) {
                    val j = stack.removeAt(stack.size - 1); pairs[i] = j; pairs[j] = i
                } else stack.add(i)
            } else if (c in opens) stack.add(i)
            else if (c in closes) {
                if (stack.isNotEmpty() && canClose(t[stack.last()], c)) {
                    val j = stack.removeAt(stack.size - 1); pairs[i] = j; pairs[j] = i
                } else stray.add(i)
            }
        }
        return Scan(pairs, stack, stray)
    }

    // ───────── 输入一个字符 ─────────
    fun onTyped(ch: Char, c: PairContext): PairAction? {
        if (!c.enabled) return null
        val cn = c.chinese
        val b = c.before.takeLast(WINDOW)
        val next = c.after.firstOrNull()
        val top = scan(b).stack.lastOrNull()?.let { b[it] }          // 光标前最里面一个还没闭合的符号

        // 1. 右括号：后面正好是它就跳过去；中文模式把 ) ] } > 换成全角
        val closer: Char? = if (cn && ch in cnClose) cnClose[ch] else if (ch in closes) ch else null
        if (closer != null) {
            if (opt.overtype && next != null && (next == closer || next == ch) && top != null && canClose(top, next)) return PairAction.SkipOver
            return if (closer != ch) PairAction.Insert(closer.toString(), 0) else null
        }

        // 2. 左括号：选中了文字就包起来；后面紧跟字母、数字、汉字就不补（避免 foo(bar) 变成 foo()bar）
        val opener: Char? = if (cn && ch in cnOpen) cnOpen[ch] else if (ch in opens) ch else null
        if (opener != null) {
            val close = openClose[opener] ?: return null
            if (c.selected.isNotEmpty() && opt.wrapSelection) return PairAction.Wrap(opener.toString(), close.toString())
            if (!opt.autoPair || (next != null && next.isLetterOrDigit())) return if (opener != ch) PairAction.Insert(opener.toString(), 0) else null
            return PairAction.Insert("$opener$close", 1)
        }

        // 3. 引号
        if (ch == '"' || ch == '\'' || ch == '`') {
            if (cn && opt.smartQuotes && ch != '`') {                     // 中文模式：自动分左右引号
                val op = if (ch == '"') '“' else '‘'
                val cl = if (ch == '"') '”' else '’'
                if (top == op || top == ch) {                             // 已经在引号里面：这是右引号
                    return if (opt.overtype && next == cl) PairAction.SkipOver else PairAction.Insert(cl.toString(), 0)
                }
                if (ch == '\'' && b.isNotEmpty() && aln(b.last())) return null        // don't 里的撇号
                if (c.selected.isNotEmpty() && opt.wrapSelection) return PairAction.Wrap(op.toString(), cl.toString())
                if (next != null && next.isLetterOrDigit()) return PairAction.Insert(op.toString(), 0)
                return PairAction.Insert("$op$cl", 1)
            }
            // 英文模式：左右一样的引号
            val inside = top == ch || (ch == '"' && top == '“') || (ch == '\'' && top == '‘')
            if (inside) return if (opt.overtype && next == ch) PairAction.SkipOver else null
            if (c.selected.isNotEmpty() && opt.wrapSelection) return PairAction.Wrap(ch.toString(), ch.toString())
            val prev = b.lastOrNull()
            if (prev != null && (aln(prev) || prev == ch)) return null     // 5'、don't、连续三个引号（Markdown 代码块 ```）都不补
            if (!opt.autoPair || (next != null && next.isLetterOrDigit())) return null
            return PairAction.Insert("$ch$ch", 1)
        }
        return null
    }

    /** 退格：光标正好在一对空符号中间，一起删掉 */
    fun onBackspace(c: PairContext): PairAction? {
        if (!opt.backspacePair || !c.enabled || c.selected.isNotEmpty()) return null
        val b = c.before.lastOrNull() ?: return null
        val a = c.after.firstOrNull() ?: return null
        return if (openClose[b] == a || (b == a && b in SYM)) PairAction.DeleteAround(1, 1) else null
    }

    // ───────── 关联功能 ─────────

    /** 光标前所有没闭合的符号，从里到外依次补上右边的符号，如 "（你好【abc" → "】）" */
    fun closersNeeded(before: String): String {
        val w = before.takeLast(WINDOW)
        val st = scan(w).stack
        return buildString { for (i in st.indices.reversed()) { val o = w[st[i]]; append(openClose[o] ?: o) } }
    }

    /** 候选栏的"补全右边"建议：最近一个没闭合的符号；如果还有更外层的，再给"全部闭合" */
    fun suggestClosers(before: String): List<String> {
        val all = closersNeeded(before)
        if (all.isEmpty()) return emptyList()
        val first = all.substring(0, 1)
        return if (all.length > 1) listOf(first, all) else listOf(first)
    }

    /** 找配对：返回和 index 处符号配成一对的位置，没有返回 -1（用来做"跳到配对符号"和高亮） */
    fun findMatch(text: String, index: Int): Int = scan(text).pairs.getOrElse(index) { -1 }

    /** 检查整段文字的配对问题 */
    fun check(t: String): List<PairIssue> {
        val s = scan(t)
        val out = ArrayList<PairIssue>()
        for (i in s.stack) out.add(PairIssue(PairIssueType.UNCLOSED, i, "「${t[i]}」没有闭合"))
        for (i in s.stray) out.add(PairIssue(PairIssueType.STRAY, i, "多余的「${t[i]}」"))
        for (i in t.indices) {
            val j = s.pairs[i]
            if (j > i && mixedWidth(t[i], t[j])) out.add(PairIssue(PairIssueType.MIXED, i, "「${t[i]}」和「${t[j]}」全角半角混用"))
        }
        return out
    }

    private fun mixedWidth(a: Char, b: Char): Boolean =
        (a in CN_OPENERS && b in ")]}\"'") || (a in "([{\"'" && b in CN_CLOSERS)

    /**
     * 把成对的括号和引号统一成中文（全角）或英文（半角）。
     * 只改真正配成一对的；没配上的不动；（abc) 这种混用的会一起改对。书名号、直角引号没有半角对应，不动。
     * 可以用在"选中一段文字 → 转换符号"。
     */
    fun convertWidth(t: String, toChinese: Boolean): String {
        val s = scan(t)
        val r = t.toCharArray()
        for (i in t.indices) {
            val j = s.pairs[i]
            if (j <= i) continue
            val key = cnToKey[t[i]] ?: t[i]
            val m = (if (toChinese) cnPairs else enPairs)[key] ?: continue
            r[i] = m[0]; r[j] = m[1]
        }
        return String(r)
    }

    /** 候选栏里的"符号对"：点一个就插入一对，光标在中间（cursorBack = 1） */
    fun pairCandidates(chinese: Boolean): List<String> =
        if (chinese) listOf("（）", "【】", "“”", "‘’", "《》", "「」", "『』", "〈〉", "｛｝", "〔〕")
        else listOf("()", "[]", "{}", "\"\"", "''", "``", "<>")

    // ───────── 自检 ─────────
    private fun sim(before: String, after: String, ch: Char, cn: Boolean, selected: String = ""): String =
        when (val a = onTyped(ch, PairContext(before, after, selected, cn))) {
            null -> "$before$ch|$after"
            PairAction.SkipOver -> before + after.take(1) + "|" + after.drop(1)
            is PairAction.Insert -> before + a.text.dropLast(a.cursorBack) + "|" + a.text.takeLast(a.cursorBack) + after
            is PairAction.Wrap -> before + a.open + selected + a.close + "|" + after
            is PairAction.DeleteAround -> before
        }

    private fun simBs(before: String, after: String): String? =
        if (onBackspace(PairContext(before, after)) == null) null else before.dropLast(1) + "|" + after.drop(1)

    /** 自检：返回和预期不一致的用例，空列表表示全部通过。"|" 表示光标位置 */
    fun selfTest(): List<String> {
        val q = "\""
        val t = listOf(
            // 英文
            Triple("英文 (", sim("", "", '(', false), "(|)"),
            Triple("英文 ) 跳过", sim("(", ")", ')', false), "()|"),
            Triple("英文 单词后 (", sim("foo", "", '(', false), "foo(|)"),
            Triple("英文 后面紧跟字母不补", sim("", "bar", '(', false), "(|bar"),
            Triple("英文 [", sim("", "", '[', false), "[|]"),
            Triple("英文 {", sim("", "", '{', false), "{|}"),
            Triple("英文 < 不补", sim("", "", '<', false), "<|"),
            Triple("英文 嵌套", sim("f(", ")", '(', false), "f((|))"),
            // 中文
            Triple("中文 (", sim("", "", '(', true), "（|）"),
            Triple("中文 [", sim("", "", '[', true), "【|】"),
            Triple("中文 {", sim("", "", '{', true), "｛|｝"),
            Triple("中文 <", sim("", "", '<', true), "《|》"),
            Triple("中文 ) 跳过", sim("（", "）", ')', true), "（）|"),
            Triple("中文 ) 补全", sim("（你好", "", ')', true), "（你好）|"),
            Triple("中文 \" 左", sim("", "", '"', true), "“|”"),
            Triple("中文 \" 跳过右引号", sim("“你好", "”", '"', true), "“你好”|"),
            Triple("中文 \" 右", sim("“你好", "", '"', true), "“你好”|"),
            Triple("中文 ' 左", sim("", "", '\'', true), "‘|’"),
            Triple("中文 撇号", sim("don", "", '\'', true), "don'|"),
            Triple("中文 嵌套引号", sim("“他说", "”", '\'', true), "“他说‘|’”"),
            Triple("面板 「", sim("", "", '「', true), "「|」"),
            // 英文引号
            Triple("英文 \"", sim("", "", '"', false), "$q|$q"),
            Triple("英文 \" 跳过", sim("${q}hi", q, '"', false), "${q}hi$q|"),
            Triple("英文 单词后 \"", sim("say", "", '"', false), "say$q|"),
            Triple("英文 5'", sim("5", "", '\'', false), "5'|"),
            Triple("英文 连续三个引号", sim("$q$q", "", '"', false), "$q$q$q|"),
            Triple("英文 `", sim("", "", '`', false), "`|`"),
            Triple("英文 代码块 ```", sim("``", "", '`', false), "```|"),
            Triple("英文 it's", sim("it", "s", '\'', false), "it'|s"),
            Triple("汉字后 \"", sim("他说", "", '"', false), "他说$q|$q"),
            Triple("5\" 英寸", sim("5", "", '"', false), "5$q|"),
            // 包裹选中
            Triple("包裹 (", sim("", "", '(', false, "abc"), "(abc)|"),
            Triple("包裹 中文引号", sim("", "", '"', true, "abc"), "“abc”|"),
            Triple("包裹 中文括号", sim("", "", '(', true, "abc"), "（abc）|"),
            // 退格
            Triple("退格 ()", simBs("(", ")").toString(), "|"),
            Triple("退格 （）", simBs("（", "）").toString(), "|"),
            Triple("退格 引号", simBs(q, q).toString(), "|"),
            Triple("退格 “”", simBs("“", "”").toString(), "|"),
            Triple("退格 中间有字", simBs("(a", ")").toString(), "null"),
            Triple("退格 不是一对", simBs("(", "）").toString(), "null"),
            // 补全右边
            Triple("补全 中文", closersNeeded("（你好【abc"), "】）"),
            Triple("补全 英文", closersNeeded("f(a[b{"), "}])"),
            Triple("补全 引号", closersNeeded("他说“你好"), "”"),
            Triple("补全 已闭合", closersNeeded("(a)"), ""),
            Triple("补全 撇号", closersNeeded("it's fine"), ""),
            Triple("补全 引号不跨行", closersNeeded("say ${q}hi\nnext"), ""),
            // 检查
            Triple("检查 未闭合", check("(abc").joinToString { "${it.type}@${it.index}" }, "UNCLOSED@0"),
            Triple("检查 多余", check("abc)").joinToString { "${it.type}@${it.index}" }, "STRAY@3"),
            Triple("检查 混用", check("（abc)").joinToString { "${it.type}@${it.index}" }, "MIXED@0"),
            Triple("检查 正常", check("say ${q}hi$q (ok) it's").joinToString { "${it.type}@${it.index}" }, ""),
            Triple("检查 错配", check("(a]").joinToString { "${it.type}@${it.index}" }, "UNCLOSED@0, STRAY@2"),
            // 转换
            Triple("转中文", convertWidth("(a)[b]{c}${q}d$q", true), "（a）【b】｛c｝“d”"),
            Triple("转英文", convertWidth("（a）【b】｛c｝“d”", false), "(a)[b]{c}${q}d$q"),
            Triple("修正混用", convertWidth("（abc)", true), "（abc）"),
            Triple("未配对不动", convertWidth("(abc", true), "(abc"),
            Triple("撇号不动", convertWidth("it's (ok)", true), "it's （ok）"),
            // 配对位置
            Triple("配对 (", findMatch("a(b[c]d)e", 1).toString(), "7"),
            Triple("配对 [", findMatch("a(b[c]d)e", 3).toString(), "5"),
            Triple("配对 无", findMatch("a(b", 1).toString(), "-1")
        )
        return t.filter { it.second != it.third }.map { "「${it.first}」预期 ${it.third}，实际 ${it.second}" }
    }
}

/** 把引擎的动作写进输入框。selStart 是光标（或选区起点）的绝对位置，知道的话最准；不知道传 -1，会用方向键兜底 */
object PairApplier {
    fun apply(ic: InputConnection, action: PairAction, selStart: Int = -1, selected: String = "") {
        when (action) {
            is PairAction.Insert -> {
                ic.beginBatchEdit()
                ic.commitText(action.text, 1)
                if (action.cursorBack > 0) {
                    if (selStart >= 0) {
                        val p = selStart + action.text.length - action.cursorBack
                        ic.setSelection(p, p)
                    } else repeat(action.cursorBack) { key(ic, KeyEvent.KEYCODE_DPAD_LEFT) }
                }
                ic.endBatchEdit()
            }
            PairAction.SkipOver -> if (selStart >= 0) ic.setSelection(selStart + 1, selStart + 1) else key(ic, KeyEvent.KEYCODE_DPAD_RIGHT)
            is PairAction.Wrap -> {
                ic.beginBatchEdit()
                ic.commitText(action.open + selected + action.close, 1)
                if (selStart >= 0) ic.setSelection(selStart + action.open.length, selStart + action.open.length + selected.length)   // 选中里面的文字，可以继续再包一层
                ic.endBatchEdit()
            }
            is PairAction.DeleteAround -> ic.deleteSurroundingText(action.before, action.after)
        }
    }

    private fun key(ic: InputConnection, code: Int) {
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }
}

/* ═════════════ 接入 ═════════════

val pairs = PairEngine()

// 用户按了一个符号键（ch 是键盘上的字符）
fun onSymbolKey(ch: Char) {
    val ic = currentInputConnection ?: return
    val ctx = PairContext(
        before = ic.getTextBeforeCursor(400, 0)?.toString().orEmpty(),
        after = ic.getTextAfterCursor(20, 0)?.toString().orEmpty(),
        selected = ic.getSelectedText(0)?.toString().orEmpty(),
        chinese = isChinesePunctuationMode,
        enabled = !isPasswordField && !isUrlField
    )
    val action = pairs.onTyped(ch, ctx)
    if (action == null) ic.commitText(ch.toString(), 1)             // 没有特殊处理，照常输入
    else PairApplier.apply(ic, action, selStart = lastSelStart, selected = ctx.selected)
}

// 退格键
fun onBackspace() {
    val ic = currentInputConnection ?: return
    val ctx = PairContext(ic.getTextBeforeCursor(1, 0)?.toString().orEmpty(), ic.getTextAfterCursor(1, 0)?.toString().orEmpty(),
        ic.getSelectedText(0)?.toString().orEmpty(), isChinesePunctuationMode, !isPasswordField)
    val action = pairs.onBackspace(ctx)
    if (action != null) PairApplier.apply(ic, action) else defaultBackspace()
}

// 关联功能
pairs.suggestClosers(textBeforeCursor)        // 候选栏第一位显示"）"，点一下补上；有多层没闭合时再给"全部闭合"
pairs.pairCandidates(chinese)                 // 符号对列表，点一个插入一对，光标在中间（PairAction.Insert(text, 1)）
pairs.convertWidth(selectedText, true)        // 选中一段文字 → 把括号引号统一成中文；false 则统一成英文
pairs.check(wholeText)                        // 检查没闭合、多余、全半角混用，返回位置，可以用来提示
pairs.findMatch(text, cursor - 1)             // "跳到配对符号"，或者高亮配对的括号

// 调试版本启动时跑一次自检：
//   if (BuildConfig.DEBUG) pairs.selfTest().forEach { Log.w("PairSelfTest", it) }

══════════════════════════════════════════ */