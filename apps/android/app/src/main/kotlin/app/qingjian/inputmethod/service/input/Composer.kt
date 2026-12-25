package app.qingjian.inputmethod.service.input

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import app.qingjian.inputmethod.core.Engine
import app.qingjian.inputmethod.service.EnglishJoin
import app.qingjian.inputmethod.core.AppLog
import app.qingjian.inputmethod.core.InputOptions
import app.qingjian.inputmethod.core.frame.Candidate
import app.qingjian.inputmethod.core.frame.Frame
import app.qingjian.inputmethod.keyboard.ShiftState
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.keyboard.layout.KeyboardLayout
import app.qingjian.inputmethod.settings.Settings
import kotlin.math.abs

/**
 * 输入逻辑：把键盘的键翻成 Engine 操作，把帧落到输入框（组句文本）上，再让 [Host] 重画。
 * 不碰视图，也不管服务的生命周期。
 */
class Composer(private val engine: Engine, private val host: Host) {
    private data class ClearSnapshot(val text: String, val selectionStart: Int, val selectionEnd: Int)

    /** 最近六步输入前的编辑框快照；每个词/短句作为一组，撤销时逐步回退。 */
    private val undoHistory = ArrayDeque<ClearSnapshot>()
    /** 面向普通编辑的 50 步撤销/重做历史；与「撤销清空」旧快照分开。 */
    private val editHistory = InputEditHistory()
    private var lastClearSnapshot: ClearSnapshot? = null
    private var pendingBackspaceSnapshot: ClearSnapshot? = null
    /** 删除键手势开始时的快照；普通退格后仍保留，供同一次上滑清空使用。 */
    private var clearGestureSnapshot: ClearSnapshot? = null
    /** 第一次上滑清空光标左侧后，连续第二次清空光标右侧。 */
    private var clearAfterCursorNext = false
    private var undoGroupOpen = false
    private val undoGroupTimeout = Runnable { if (!composing) undoGroupOpen = false }

    private val handler = Handler(Looper.getMainLooper())

    interface Host {
        val connection: InputConnection?

        /** 当前宿主是否存在选区；选区替换不猜测原文，避免错误撤销。 */
        val selectionActive: Boolean

        /** Shift 的状态；单次的出过一个大写字母后由这边熄掉。 */
        var shift: ShiftState

        fun sendKey(keyCode: Int)

        /** 执行输入框的缺省动作（搜索、发送、下一项）；没有缺省动作返回 false。 */
        fun performEditorAction(): Boolean

        /** 优先调用宿主的上一项编辑动作；宿主不支持时再发 Shift+Tab。 */
        fun performPreviousEditorAction(): Boolean

        fun showComposition(preedit: String, candidates: List<Candidate>, animateCandidates: Boolean = true)

        /** 删除已上屏文字后刷新下一词联想；服务可为新候选组播放过渡动画。 */
        fun onCompletionsInvalidatedByDeletion() {}

        /** 键位表变了（中英、符号页、九宫格）。 */
        fun showKeyboard()

        fun showSideItems(pinyinChoices: List<String>)

        /** 打开分类符号面板。 */
        fun openSymbolPanel()

        /** 语言或中英键的另一边变了：记下来，中英键重画。 */
        fun onLanguageChanged()

        /** 一句话提示（删候选的结果）。 */
        fun showNotice(text: String)

        /** 用户确认上屏的内容：供 Android 壳保存个人短语缩写。 */
        fun onPhraseCommitted(text: String)

        /** 后台查询光标前文的下一词候选；回调必须回到主线程并校验请求上下文。 */
        fun predictNext(before: String, callback: (List<String>) -> Unit)

        /** 只学习用户主动确认的短词；服务端负责隐私检查并在后台写入。 */
        fun learnCommittedText(before: String, committed: String)

        /** 保存/查询本机的混合字母、数字与符号词条；私密输入时 Composer 不会调用。 */
        fun rememberStructuredToken(token: String)
        fun structuredTokenSuggestions(prefix: String): List<String>
    }

    private val englishComposer = EnglishComposer(object : EditorSink {
        override fun setComposing(text: String) { host.connection?.setComposingText(text, 1) }
        override fun commit(text: String) { host.connection?.commitText(text, 1) }
        override fun deleteBefore(n: Int) { host.connection?.deleteSurroundingText(n, 0) }
    }, remembered = { host.structuredTokenSuggestions(it) })
    private var englishComposerActive = false
    val isEnglishComposerActive: Boolean get() = englishComposerActive && englishComposer.composing.isNotEmpty()

    /** 密码模式切入/退出时丢弃英文候选缓冲，绝不把它提交到宿主输入框。 */
    fun resetEnglishComposer() {
        englishComposer.reset()
        englishComposerActive = false
    }

    /** 上一帧的 preedit，非空即在组句。 */
    private var preedit = ""
    /** 当前拼音预编辑串中的光标位置；-1 表示尚未初始化，默认落在末尾。 */
    private var preeditCaretIndex = -1

    /** 这段组句里最近交给输入框的几版 preedit（新的在后），重启输入后认输入框里停在哪一版，见 [resume]。 */
    private val sentPreedits = ArrayDeque<String>()

    /** 重启输入后输入框里的组合文字标记没了，下次改输入框前要先删掉留在框里的拼音，见 [resume]。 */
    private var composingLost = false

    private var pinyinChoices: List<String> = emptyList()

    /** 当前帧由 Rust 引擎候选路径推导的下一键字母概率。 */
    var nextKeyProbabilities: Map<Char, Float> = emptyMap()
        private set

    /** 外部粘贴/整段替换后暂停连续联想，直到用户重新通过键盘输入文字。 */
    private var suppressCompletionsUntilTyping = false

    /** 候选条上的下一词预测，追加在 Core 候选与标点之后。 */
    private var predictionCompletions: List<String> = emptyList()
    private var visiblePredictionCompletions: List<String> = emptyList()
    private var predictionStart = Int.MAX_VALUE
    private var predictionRequest = 0

    /** 候选条上是补全（邮箱后缀/下一词），见 [refreshCompletions]。 */
    private var completing = false

    /** 删除键按下时在组句（见 [onBackspaceDown]）。 */
    private var backspaceComposing = false

    /** 删除键按下时光标前的文字，上划清空的撤销用；组句中为 null。 */
    private var beforeBackspace: String? = null

    /** 编辑器显式要求不显示建议（TYPE_TEXT_FLAG_NO_SUGGESTIONS）。 */
    var suggestionsDisabled = false

    /** 这个输入框不过引擎，见 [wantsDirectInput]。 */
    var directInput = false

    /** 网址框：标点不转全角、敲标点时原样落下字母，见 [wantsPlainPunctuation]。 */
    var plainPunctuation = false

    /** 私密输入（不学习、不记统计与生词、不发云端），见 [wantsPrivacy]；引擎没装好时先记着，装好了在 [onEngineReady] 里补。 */
    var privateInput = false
        set(value) {
            field = value
            engine.setPrivate(value)
        }

    /** 现在用的语言。 */
    var language = Language.CHINESE
        private set

    /** 中英键按一下切到的另一种语言；与 [language] 是一对。 */
    var partner = Language.ENGLISH
        private set

    /** 长按挑语言时另一边固定是中文（缺省开）；关了就是「当前语言 ↔ 挑的那种」，见 [chooseLanguage]。 */
    var keepChinese = true

    val chinese: Boolean get() = language == Language.CHINESE

    /** 日语罗马音：敲的字母进 Core 的罗马音缓冲区，不经拼音引擎。 */
    val japanese: Boolean get() = language == Language.JAPANESE

    private val english: Boolean get() = language == Language.ENGLISH

    /** 上次点 Shift 的时刻，两次点得够近就锁定。 */
    private var lastShiftTap = 0L

    /** 键盘停在哪一页：字母、常用符号页（英文 !?#）、数字键盘（123）。 */
    enum class Page { LETTERS, SYMBOLS, NUMBERS }

    var page = Page.LETTERS
        private set

    var layout = Settings.Layout.QWERTY
        set(value) {
            if (field == value) return
            field = value
            applyScheme()
        }

    /** 候选出繁体（功能面板的「繁体」）；引擎没装好时先记着，装好了在 [onEngineReady] 里补上。 */
    var traditional = false
        set(value) {
            if (field == value) return
            field = value
            if (engine.ready) apply(engine.setTraditional(value))
        }

    /** 九宫格只管中文；英文模式退回全键盘。 */
    val nineKey: Boolean get() = layout == Settings.Layout.NINE_KEY && chinese

    /** 注音（大千）同样只管中文，英文退回全键盘。 */
    val zhuyin: Boolean get() = layout == Settings.Layout.ZHUYIN && chinese

    /** 双拼、五笔也只管中文；英文退回全键盘、英文模式。 */
    val shuangpin: Boolean get() = layout == Settings.Layout.SHUANGPIN && chinese

    val wubi: Boolean get() = layout == Settings.Layout.WUBI && chinese

    /** 双拼方案与 preedit 写法、五笔混输（键盘设置里的，同 PC 的 `[general]` 那几项）。 */
    var shuangpinScheme = Settings.DEFAULT_SHUANGPIN
    var shuangpinRawPreedit = false
    var wubiMixed = false

    /** 模糊音、中文标点全半角、打拼音时给不给英文词（键盘设置里的，交给 Core）；引擎没装好时先记着。 */
    var options = InputOptions()
        set(value) {
            if (field == value) return
            val followUpsChanged = field.followUps != value.followUps
            field = value
            if (engine.ready) apply(engine.setOptions(value))
            // 关闭连续联想要立即使在途请求失效；开启时按当前光标上下文重新计算。
            if (followUpsChanged && !composing) refreshCompletions()
        }

    /** 英文键盘也组句给英文词候选；关闭后英文逐字上屏且不显示任何联想补全。 */
    var englishCandidates = true
        set(value) {
            if (field == value) return
            field = value
            if (!value && english && !composing) refreshCompletions()
        }

    /** 敲的字母进组句：中文、日语总是进，英文看 [englishCandidates]。 */
    private val composesLetters: Boolean get() = !directInput && (chinese || japanese || englishCandidates)

    private val composing: Boolean get() = preedit.isNotEmpty()

    /** 服务层只读组合态，供预测请求判断是否应暂缓。 */
    val isComposing: Boolean get() = composing || isEnglishComposerActive

    /** 组句处在算式（`v1+2`）或码点里，见 [Frame.expression]。 */
    private var expression = false

    /** 这段组句在单字模式，见 [Frame.singleChars]。 */
    var singleChars = false
        private set

    /** 上一帧的候选。 */
    private var candidates: List<Candidate> = emptyList()
    private var localCompletionStart = Int.MAX_VALUE
    private var localCompletions: List<String> = emptyList()
    private val structuredTokenBuffer = StringBuilder()
    private var structuredCompletionStart = Int.MAX_VALUE
    private var structuredCompletions: List<String> = emptyList()

    /**
     * 滑完一笔（[input] 是轨迹与键位的 JSON）：同点字母，组句时解出的字母进组句，
     * 字母直接上屏时上屏解出的整串（Shift 单次首字母大写，锁定全大写）。
     */
    fun onSwipe(input: String) {
        if (input.isNotEmpty()) {
            lastClearSnapshot = null
            clearAfterCursorNext = false
        }
        if (!undoGroupOpen) captureUndoSnapshot()
        undoGroupOpen = true
        handler.removeCallbacks(undoGroupTimeout)
        handler.postDelayed(undoGroupTimeout, UNDO_GROUP_TIMEOUT_MS)
        if (composing || (engine.ready && composesLetters && !host.shift.on)) {
            apply(engine.swipe(input))
            return
        }
        val letters = engine.decodeSwipe(input)
        if (letters.isEmpty()) return
        commit(
            when (host.shift) {
                ShiftState.LOCKED -> letters.uppercase()
                ShiftState.ONCE -> letters.replaceFirstChar { it.uppercase() }
                ShiftState.OFF -> letters
            },
        )
        consumeShift()
    }

    /** 将本次混合编码按原样暂存；空格/普通标点等边界到来时再落入本机词库。 */
    private fun trackStructuredTokenInput(key: Key) {
        if (privateInput || directInput) {
            structuredTokenBuffer.clear()
            structuredCompletions = emptyList()
            structuredCompletionStart = Int.MAX_VALUE
            return
        }
        when (key) {
            is Key.Letter -> {
                val char = if (host.shift.on) key.char.uppercaseChar() else key.char
                structuredTokenBuffer.append(char)
            }
            is Key.Digit -> if (key.digit != SEPARATOR_DIGIT) structuredTokenBuffer.append(key.digit)
            is Key.Text -> {
                if (key.text.isNotEmpty() && key.text.all(::isStructuredTokenChar)) {
                    structuredTokenBuffer.append(key.text)
                } else {
                    flushStructuredToken()
                }
            }
            is Key.Space, is Key.Enter, Key.Tab, Key.TabWide, Key.TabPrevious -> flushStructuredToken()
            Key.Backspace -> if (structuredTokenBuffer.isNotEmpty()) {
                structuredTokenBuffer.deleteCharAt(structuredTokenBuffer.length - 1)
            }
            Key.Clear -> {
                structuredTokenBuffer.clear()
                structuredCompletions = emptyList()
                structuredCompletionStart = Int.MAX_VALUE
            }
            else -> Unit
        }
    }

    private fun isStructuredTokenChar(char: Char): Boolean =
        char.code in 33..126

    /** 混合大小写、数字或符号出现后，后续编码按原样落字，不交给中文候选改写。 */
    private fun isStructuredTokenMode(): Boolean =
        structuredTokenBuffer.any { it.isUpperCase() || it.isDigit() || !it.isLetterOrDigit() }

    /** 允许字母数字串与 IPv4 前缀在输入过程中召回；至少两个字符才开始展示，避免单键噪声。 */
    private fun canSuggestStructuredToken(prefix: String): Boolean {
        if (prefix.length < 2) return false
        if (prefix.any { it in 'A'..'Z' || it in 'a'..'z' }) return true
        return prefix.matches(Regex("""\d{1,3}(?:\.\d{0,3}){0,3}"""))
    }

    /** 兼容中文键盘把半角结构分隔符转成全角后再替换完整编码。 */
    private fun normalizeStructuredTokenText(value: String): String = value
        .replace('：', ':')
        .replace('。', '.')
        .replace('．', '.')
        .replace('％', '%')
        .replace('＿', '_')
        .replace('－', '-')

    fun finishStructuredToken() = flushStructuredToken()

    private fun flushStructuredToken() {
        val token = structuredTokenBuffer.toString()
        if (token.length in 4..64 && !privateInput && !directInput) {
            // 具体格式校验由 StructuredTokenStore 统一完成：既收混合编码，也收 IPv4 地址。
            host.rememberStructuredToken(token)
        }
        structuredTokenBuffer.clear()
        structuredCompletions = emptyList()
        structuredCompletionStart = Int.MAX_VALUE
    }

    /** 组句时把本机混合编码候选追加到 Core 候选末尾，选择后替换当前 preedit。 */
    private fun showCandidatesWithStructured(base: List<Candidate>, animateCandidates: Boolean = true) {
        val prefix = structuredTokenBuffer.toString()
        val numericOnly = page == Page.NUMBERS || (prefix.isNotEmpty() && prefix.any(Char::isDigit) && prefix.all { it.isDigit() || it in ".:/+-" })
        if (numericOnly) {
            structuredCompletions = emptyList()
            structuredCompletionStart = Int.MAX_VALUE
            candidates = emptyList()
            host.showComposition("", emptyList(), animateCandidates = false)
            return
        }
        val displayBase = base.map { candidate -> if (candidate.forgettable) candidate.copy(fullText = false) else candidate }
        val baseTexts = base.mapTo(HashSet()) { it.text }
        structuredCompletions = if (
            // 数字+冒号（如 2: / 4: / 5:）仍允许作为前缀；字母数字串与 IPv4 数字点号前缀均可召回。
            composing && !privateInput && !directInput &&
                (!chinese || isStructuredTokenMode()) && canSuggestStructuredToken(prefix)
        ) {
            host.structuredTokenSuggestions(prefix)
                .filter { it != prefix && it !in baseTexts }
                .distinct()
                .take(5)
        } else {
            emptyList()
        }
        structuredCompletionStart = if (structuredCompletions.isEmpty()) Int.MAX_VALUE else base.size
        candidates = displayBase + structuredCompletions.map { Candidate(text = it, senses = emptyList(), forgettable = true, structured = true, fullText = false) }
        host.showComposition(preedit, candidates, animateCandidates)
    }

    private fun showEnglishComposerCandidates() {
        val raw = englishComposer.composing
        if (raw.isEmpty()) {
            englishComposerActive = false
            preedit = ""
            candidates = emptyList()
            host.showComposition("", emptyList(), animateCandidates = false)
            return
        }
        // complete() 只做邮箱/网址/算式补全，不含英文词表；纯字母前缀走引擎英文模式取词典候选。
        val engineCandidates = englishDictionaryCandidates(raw)
        val rememberedTexts = host.structuredTokenSuggestions(raw).toSet()
        candidates = englishComposer.candidates(engineCandidates).map { text ->
            Candidate(
                text = text,
                senses = emptyList(),
                forgettable = text in rememberedTexts,
                // 与普通候选同一套字号/限宽/动画路径，不再强制 fullText。
                fullText = false,
            )
        }
        preedit = raw
        // 走与中文候选相同的入场动画；具体效果仍由设置里的候选动画控制。
        host.showComposition(raw, candidates, animateCandidates = true)
    }

    /**
     * 在英文模式下临时把 [raw] 推进引擎，读取英文词表候选后清空组句，不污染当前会话。
     * 含数字/符号的标识符不做词典查询（交给 TokenMemory）。
     */
    private fun englishDictionaryCandidates(raw: String): List<String> {
        if (!engine.ready || raw.isEmpty()) return emptyList()
        if (!raw.all { it.code < 128 && it.isLetter() }) return emptyList()
        return runCatching {
            engine.clear()
            var frame = Frame.EMPTY
            for (ch in raw) {
                frame = engine.push(ch.code)
            }
            val texts = frame.candidates.map { it.text }.filterNot(::containsHan)
            engine.clear()
            texts
        }.getOrDefault(emptyList())
    }

    private fun handleEnglishComposerKey(key: Key): Boolean {
        if (!english || !englishCandidates || directInput) return false
        when (key) {
            is Key.Letter -> {
                englishComposer.onChar(if (host.shift.on) key.char.uppercaseChar() else key.char)
                consumeShift()
                englishComposerActive = englishComposer.composing.isNotEmpty()
                showEnglishComposerCandidates()
                return true
            }
            is Key.Digit -> {
                if (key.digit == SEPARATOR_DIGIT) {
                    if (englishComposer.composing.isNotEmpty()) englishComposer.onChar(39.toChar())
                    else return false
                } else englishComposer.onChar(key.digit)
                englishComposerActive = englishComposer.composing.isNotEmpty()
                showEnglishComposerCandidates()
                return true
            }
            is Key.Text -> {
                key.text.forEach { englishComposer.onChar(it) }
                englishComposerActive = englishComposer.composing.isNotEmpty()
                showEnglishComposerCandidates()
                return true
            }
            is Key.Space -> {
                englishComposer.onSpace()
                englishComposerActive = false
                preedit = ""
                candidates = emptyList()
                host.showComposition("", emptyList(), animateCandidates = false)
                refreshCompletions()
                return true
            }
            Key.Backspace -> {
                if (englishComposer.composing.isEmpty()) return false
                englishComposer.onBackspace()
                englishComposerActive = englishComposer.composing.isNotEmpty()
                showEnglishComposerCandidates()
                if (!englishComposerActive) refreshCompletions()
                return true
            }
            is Key.Enter -> {
                englishComposer.flush()
                englishComposerActive = false
                preedit = ""
                candidates = emptyList()
                host.showComposition("", emptyList(), animateCandidates = false)
                if (!host.performEditorAction()) host.sendKey(KeyEvent.KEYCODE_ENTER)
                refreshCompletions()
                return true
            }
            Key.Tab, Key.TabWide -> {
                if (!englishComposer.onTab()) {
                    englishComposer.flush()
                    host.sendKey(KeyEvent.KEYCODE_TAB)
                }
                englishComposerActive = false
                preedit = ""
                candidates = emptyList()
                host.showComposition("", emptyList(), animateCandidates = false)
                refreshCompletions()
                return true
            }
            Key.TabPrevious -> {
                englishComposer.flush()
                englishComposerActive = false
                preedit = ""
                candidates = emptyList()
                host.showComposition("", emptyList(), animateCandidates = false)
                host.performPreviousEditorAction()
                refreshCompletions()
                return true
            }
            Key.Clear -> {
                if (englishComposer.composing.isEmpty()) return false
                englishComposer.pick("")
                englishComposerActive = false
                preedit = ""
                candidates = emptyList()
                host.showComposition("", emptyList(), animateCandidates = false)
                return true
            }
            is Key.Symbols, is Key.SymbolPage, is Key.NumberPage, is Key.Letters, Key.Language -> {
                englishComposer.flush()
                englishComposerActive = false
                preedit = ""
                candidates = emptyList()
                host.showComposition("", emptyList(), animateCandidates = false)
                return false
            }
            else -> return false
        }
    }

    fun onKey(key: Key) {
        if (handleEnglishComposerKey(key)) return
        // 只有新的键盘文字输入才解除外部粘贴保护；光标移动、退格和面板操作不能重新触发联想。
        if (key is Key.Letter || key is Key.Zhuyin || key is Key.Digit) {
            suppressCompletionsUntilTyping = false
        }
        if (key != Key.Backspace) {
            lastClearSnapshot = null
            clearAfterCursorNext = false
        }
        // 有本机结构化补全时，空格优先提交完整记忆词条；不要先 flush 缓冲区清掉补全。
        val preserveStructuredCompletion = key is Key.Space &&
            candidates.isNotEmpty() && structuredCompletions.isNotEmpty()
        if (!preserveStructuredCompletion) trackStructuredTokenInput(key)
        val groupedEdit = key is Key.Space || key is Key.Text
        if (groupedEdit) editHistory.beginGroup()
        try {
        if (key == Key.Backspace) {
            pendingBackspaceSnapshot?.let(::pushUndoSnapshot)
            pendingBackspaceSnapshot = null
        }
        val composingBeforeKey = composing
        // 从空缓冲区开始输入时，先用宿主编辑框的真实光标前文恢复 Core chain。
        // 此时还没有 composing/preedit，避免把预编辑拼音混进上下文。
        if (!composingBeforeKey && engine.ready && !directInput &&
            (key is Key.Letter || key is Key.Zhuyin || key is Key.Digit)
        ) {
            host.connection?.getTextBeforeCursor(16, 0)?.toString()?.let(engine::setContext)
        }
        if (key != Key.Backspace && key != Key.Clear) {
            if (!undoGroupOpen) captureUndoSnapshot()
            val continuesWord = composingBeforeKey || key is Key.Letter || key is Key.Zhuyin || key is Key.Digit
            if (continuesWord) {
                undoGroupOpen = true
                handler.removeCallbacks(undoGroupTimeout)
                handler.postDelayed(undoGroupTimeout, UNDO_GROUP_TIMEOUT_MS)
            } else if (key is Key.Space || key is Key.Text || key is Key.Enter || key == Key.Tab) {
                closeUndoGroup()
            }
        }
        // 候选条上放着电话邮箱或「撤销」时，删除、重输先只收起它们，不动输入框里的字
        if (key == Key.Clear && !composing && completing && engine.hasOffer()) {
            apply(engine.clear())
            refreshCompletions()
            return
        }
        when (key) {
            is Key.Letter -> when {
                // 中文拼音页开启大写（单次或锁定）时，字母键改为直接上屏大写字母，不再送入拼音缓冲区。
                chinese && host.shift.on -> {
                    if (composing) {
                        if (isStructuredTokenMode()) apply(engine.commitRaw()) else selectFirst()
                    }
                    commit(key.char.uppercaseChar().toString())
                    consumeShift()
                }

                // 英文的大小写跟着敲的走（`Compa` 出 Company），验证码这类大小写混着的串也在组句里敲
                english && (composing || (engine.ready && composesLetters)) -> {
                    apply(engine.push((if (host.shift.on) key.char.uppercaseChar() else key.char).code))
                    consumeShift()
                }

                composing || (engine.ready && composesLetters &&
                    (!host.shift.on || (chinese && !shuangpin && !wubi && !zhuyin))) -> {
                    // 中文全拼下 Shift 只改变键面大小写，送进拼音引擎的字母始终保持小写。
                    apply(engine.push(key.char.lowercaseChar().code))
                    consumeShift()
                }

                else -> {
                    commit(if (host.shift.on) key.label.uppercase() else key.label)
                    consumeShift()
                }
            }

            is Key.Zhuyin ->
                if (engine.ready && !directInput) apply(engine.push(key.code.code)) else commit(key.label)

            is Key.Digit -> when {
                !engine.ready -> Unit
                english && composing && key.digit != SEPARATOR_DIGIT &&
                    EnglishJoin.joins(key.digit, preedit + structuredTokenBuffer.toString()) ->
                    apply(engine.push(key.digit.code))
                key.digit != SEPARATOR_DIGIT && structuredTokenBuffer.any { it.isLetter() } -> {
                    if (composing) apply(engine.commitRaw())
                    commit(key.digit.toString())
                }
                key.digit != SEPARATOR_DIGIT -> apply(engine.push(key.digit.code))
                // 分词键只在组句中有意义
                composing -> apply(engine.push('\''.code))
            }

            is Key.Text -> {
                // 日语里的长音：罗马音的 `-`，进缓冲区转成「ー」
                if (japanese && engine.ready && !directInput && key.text in LONG_VOWEL) {
                    apply(engine.push('-'.code))
                    return
                }
                if (composing && expression) {
                    onExpressionText(key.text)
                    return
                }
                when {
                    english && composing && key.text.length == 1 &&
                        EnglishJoin.joins(key.text[0], preedit + structuredTokenBuffer.toString()) ->
                        apply(engine.push(key.text[0].code))
                    !composing -> Unit
                    // 敲邮箱：@ 前的字母是用户名，原样落下，不顶首选
                    key.text == "@" && !zhuyin -> apply(engine.commitRaw())
                    // 英文同空格：数字、标点前落下敲的字母，不换成候选（验证码、型号这类串不是词）
                    english || plainPunctuation || isStructuredTokenMode() -> apply(engine.commitRaw())
                    else -> selectFirst()
                }
                // 中文标点键：Core 按设置转全角（引号成对、数字后的点保持半角）或原样
                val punct = key.punct
                commitSymbol(
                    when {
                        punct == null -> key.text
                        // 网址框里中文键盘的「。」「，」也落半角
                        plainPunctuation -> punct.toString()
                        chinese && !directInput -> engine.punctuate(punct)
                        else -> key.text
                    },
                    pairable = !plainPunctuation && !directInput,
                )
            }

            Key.Clear -> if (composing) apply(engine.clear())

            // 中文全拼正在组合时，按 Shift 先把引擎中的原始拼音大写上屏，
            // 再继续执行原有 Shift 状态切换。直接在 Composer 内处理，避免服务层
            // 读取显示快照、手动 abandon，造成界面 preedit 与引擎组合态不同步。
            Key.Shift -> {
                if (composing && chinese && !english && !directInput && !privateInput &&
                    !shuangpin && !wubi && !zhuyin && !host.selectionActive &&
                    preedit.all { it in 'a'..'z' || it in 'A'..'Z' || it == '\'' }
                ) {
                    val rawFrame = engine.commitRaw()
                    if (rawFrame.commit.isNotEmpty()) {
                        apply(rawFrame.copy(commit = rawFrame.commit.uppercase(java.util.Locale.ROOT), preedit = ""))
                    }
                }
                if (!composing || english || (chinese && !shuangpin && !wubi && !zhuyin)) toggleShift()
            }

            Key.Backspace -> {
                if (composing) apply(engine.backspace()) else {
                    if (deleteBackward()) host.onCompletionsInvalidatedByDeletion()
                    refreshCompletions()
                }
            }

            is Key.Space -> when {
                structuredCompletions.isNotEmpty() && candidates.isNotEmpty() -> select(structuredCompletionStart)
                composing && (chinese || japanese) -> apply(engine.space())
                composing -> {
                    apply(engine.commitRaw())
                    commit(" ")
                }
                completing && candidates.isNotEmpty() -> select(0)
                else -> commit(" ")
            }

            is Key.Enter -> when {
                composing -> settle()
                !host.performEditorAction() -> host.sendKey(KeyEvent.KEYCODE_ENTER)
            }

            Key.Tab, Key.TabWide -> {
                if (composing) settle()
                host.sendKey(KeyEvent.KEYCODE_TAB)
            }

            Key.TabPrevious -> {
                if (composing) settle()
                host.performPreviousEditorAction()
            }

            is Key.Symbols -> {
                if (composing) selectFirst()
                host.openSymbolPanel()
            }

            is Key.SymbolPage, is Key.NumberPage, is Key.Letters -> {
                // 算式里换去数字键盘接着打，不顶首选
                if (composing && !expression) selectFirst()
                page = when (key) {
                    is Key.SymbolPage -> Page.SYMBOLS
                    is Key.NumberPage -> Page.NUMBERS
                    else -> Page.LETTERS
                }
                host.showKeyboard()
            }

            Key.Language -> {
                val from = language
                switchTo(partner)
                partner = from
                host.onLanguageChanged()
            }
        }
        if (key is Key.Space || key is Key.Text || key is Key.Enter || key == Key.Tab || key == Key.TabWide || key == Key.TabPrevious) closeUndoGroup()
        if (!composing && key != Key.Backspace && key != Key.Clear) refreshCompletions()
        } finally {
            if (groupedEdit) editHistory.endGroup()
        }
    }

    /** 上次用的语言与另一边（从设置里读回来）；引擎的模式在 [onEngineReady] 里补。 */
    fun restoreLanguages(language: Language, partner: Language) {
        this.language = language
        this.partner = when {
            partner != language -> partner
            language == Language.CHINESE -> Language.ENGLISH
            else -> Language.CHINESE
        }
    }

    /**
     * 长按中英键或键盘选择里挑了 [target]：切过去，并把中英键的另一边定下来。[keepChinese] 开着另一边总有中文
     * （挑中文时另一边是切走前那种）；关着另一边就是切走前的语言，英 ↔ 日 这种也行。
     */
    fun chooseLanguage(target: Language) {
        if (target == language) return
        val from = language
        partner = if (keepChinese && target != Language.CHINESE && from != Language.CHINESE) Language.CHINESE else from
        switchTo(target)
        host.onLanguageChanged()
    }

    /** 切到 [target]：离开日语先关罗马音缓冲区，进英文 / 中文换引擎的模式；组句中的输入由会话先落下。 */
    private fun switchTo(target: Language) {
        if (target == language) return
        if (englishComposerActive) {
            englishComposer.flush()
            englishComposerActive = false
            preedit = ""
            candidates = emptyList()
            host.showComposition("", emptyList(), animateCandidates = false)
        }
        if (composing && zhuyin) selectFirst()
        val wasJapanese = japanese
        language = target
        if (engine.ready) {
            if (wasJapanese) apply(engine.setJapanese(false))
            applyLanguage()
        }
        host.showKeyboard()
    }

    /** 引擎按 [language] 设好模式。 */
    private fun applyLanguage() {
        if (japanese) {
            apply(engine.setJapanese(true))
        } else {
            apply(engine.setEnglishMode(!chinese))
            applyScheme()
        }
    }

    /** 符号 / 表情面板里点的一格：组句中先顶首选再上屏。 */
    fun commitPanelText(text: String, learn: Boolean = true) {
        editHistory.beginGroup()
        try {
            if (composing) selectFirst()
            commit(text, learn)
        } finally {
            editHistory.endGroup()
        }
    }

    /** 扫码等服务侧产生的单次上屏也进入统一历史。 */
    fun commitExternalText(text: String, connection: InputConnection? = host.connection): Boolean {
        if (text.isEmpty()) return true
        val target = connection ?: return false
        if (host.selectionActive) {
            editHistory.clear()
            return target.commitText(text, 1)
        }
        val before = editHistory.capture(target)
        val committed = target.commitText(text, 1)
        if (committed) editHistory.record(before, editHistory.capture(target), insertedBefore = text)
        return committed
    }

    /** 暂时收起当前连续联想/补全；只有用户重新敲入文字才恢复。 */
    fun dismissCurrentCompletionsUntilTyping() {
        suppressCompletionsUntilTyping = true
        predictionRequest++
        predictionCompletions = emptyList()
        visiblePredictionCompletions = emptyList()
        predictionStart = Int.MAX_VALUE
        localCompletions = emptyList()
        localCompletionStart = Int.MAX_VALUE
        structuredCompletions = emptyList()
        structuredCompletionStart = Int.MAX_VALUE
        completing = false
        candidates = emptyList()
        host.showComposition("", emptyList(), animateCandidates = false)
    }

    /** 宿主应用通过剪切、粘贴或整段替换改文后，废弃无法再安全验证的旧历史。 */
    fun invalidateEditHistory() = editHistory.clear()

    /** 拼音仍在候选栏时，撤销优先取消组合；只有没有组合输入时才回退已上屏编辑。 */
    fun undo(): Boolean {
        if (composing) {
            closeUndoGroup()
            apply(engine.clear())
            return true
        }
        if (host.selectionActive) return false
        val connection = host.connection ?: return false
        return when (editHistory.undo(connection)) {
            InputEditHistory.Result.SUCCESS -> {
                refreshCompletions()
                true
            }
            InputEditHistory.Result.MISMATCH -> {
                host.showNotice("无法撤销")
                false
            }
            InputEditHistory.Result.EMPTY, InputEditHistory.Result.FAILED -> false
        }
    }

    fun redo(): Boolean {
        if (composing || host.selectionActive) return false
        val connection = host.connection ?: return false
        return when (editHistory.redo(connection)) {
            InputEditHistory.Result.SUCCESS -> {
                refreshCompletions()
                true
            }
            InputEditHistory.Result.MISMATCH -> {
                host.showNotice("无法重做")
                false
            }
            InputEditHistory.Result.EMPTY, InputEditHistory.Result.FAILED -> false
        }
    }

    /** 开始说话前：组句落下（同回车），识别出的字接在后面。 */
    fun prepareVoice() {
        if (composing) settle()
    }

    /** 识别出的字上屏：过引擎（繁体输出、输入历史与统计）；不过引擎的输入框与引擎没装好时原样上屏。 */
    fun commitVoice(text: String) {
        if (text.isNotEmpty()) lastClearSnapshot = null
        if (engine.ready && !directInput) apply(engine.commitVoice(text)) else commit(text)
    }

    /** 异步语音校正只修订紧邻光标、且仍是最近一条编辑的语音文本。 */
    fun refineCommittedVoice(original: String, corrected: String): Boolean {
        val connection = host.connection ?: return false
        return editHistory.amendLastInsertion(connection, original, corrected)
    }

    fun select(index: Int) {
        if (englishComposerActive && english && englishCandidates) {
            val text = candidates.getOrNull(index)?.text ?: return
            englishComposer.pick(text)
            englishComposerActive = false
            preedit = ""
            candidates = emptyList()
            host.showComposition("", emptyList(), animateCandidates = false)
            refreshCompletions()
            return
        }
        // 视觉候选可能经过上下文重排；优先依据候选自身的 structured 标记识别，
        // 不只依赖原始列表中的起始下标，避免点击后误送入 Rust 原生候选选择。
        val selectedStructured = candidates.getOrNull(index)
            ?.takeIf { it.structured }
            ?.text
        val structuredIndex = index - structuredCompletionStart
        val structured = selectedStructured ?: structuredCompletions.getOrNull(structuredIndex)
        if (structured != null) {
            val bufferedPrefix = structuredTokenBuffer.toString()
            val connection = host.connection
            val beforeState = connection?.let(editHistory::capture)
            structuredCompletions = emptyList()
            structuredCompletionStart = Int.MAX_VALUE
            if (connection == null) {
                structuredTokenBuffer.clear()
                return
            }
            // 先结束 composing span，但保留输入框里的所有字符；随后重新读取真实尾串，
            // 再一次性删除整个编码。这样数字/符号已单独提交、拼写部分仍处于 composing
            // 的混合输入，也能按编辑框的实际内容完成整词替换。
            connection.beginBatchEdit()
            var replacedPrefix: String? = null
            val replaced = try {
                connection.finishComposingText()
                val before = connection.getTextBeforeCursor(256, 0)?.toString().orEmpty()
                val actualAsciiSuffix = before.takeLastWhile { it.code in 33..126 }
                val normalizedCandidate = normalizeStructuredTokenText(structured)
                val actualPrefix = actualAsciiSuffix.takeIf {
                    it.isNotEmpty() && normalizedCandidate.startsWith(
                        normalizeStructuredTokenText(it), ignoreCase = true,
                    )
                }
                val typedPrefix = actualPrefix ?: bufferedPrefix
                val deleted = if (typedPrefix.isNotEmpty()) {
                    connection.getTextBeforeCursor(typedPrefix.length, 0)?.toString().orEmpty()
                } else ""
                val normalizedDeleted = normalizeStructuredTokenText(deleted)
                val normalizedExpected = normalizeStructuredTokenText(typedPrefix)
                // Android 编辑器可能在第一次 finishComposingText 后返回大小写不同的 ASCII
                // 尾串；结构化记忆本身按原样提交，但匹配输入前缀时不应因此要求用户点第二次。
                if (!normalizedDeleted.equals(normalizedExpected, ignoreCase = true)) {
                    false
                } else {
                    replacedPrefix = deleted
                    val removed = typedPrefix.isEmpty() ||
                        connection.deleteSurroundingText(deleted.length, 0)
                    // InputConnection 的布尔返回值并不总能代表编辑器实际结果。
                    // 以删除后的真实光标文本为准，避免第一次点击只删除了前缀却没有提交记忆词。
                    val expectedAfterDelete = if (deleted.isEmpty()) before else before.dropLast(deleted.length)
                    val afterDelete = connection.getTextBeforeCursor(256, 0)?.toString().orEmpty()
                    // 删除返回 true 时即视为编辑器已接受删除；部分英文输入框的光标文本快照
                    // 会滞后一帧，不能因读回暂时未更新而中止本次点击。
                    if (!removed && afterDelete != expectedAfterDelete) {
                        false
                    } else {
                        // 一次候选点击只允许一次 commitText。不能因读回延迟而重试，
                        // 否则编辑器稍后刷新时会把同一个记忆词再提交一次。
                        val accepted = connection.commitText(structured, 1)
                        val afterCommit = connection.getTextBeforeCursor(256, 0)?.toString().orEmpty()
                        val committed = accepted || (afterCommit.endsWith(structured) && afterCommit != before)
                        if (committed) {
                            true
                        } else {
                            // 只有确认仍停留在删除后的文本时才恢复前缀，绝不覆盖编辑器里的其他新内容。
                            val live = connection.getTextBeforeCursor(256, 0)?.toString().orEmpty()
                            if (live == expectedAfterDelete && deleted.isNotEmpty()) {
                                connection.commitText(deleted, 1)
                            }
                            false
                        }
                    }
                }
            } finally {
                connection.endBatchEdit()
            }
            if (replaced && composing) apply(engine.clear())
            if (replaced) {
                editHistory.record(
                    beforeState,
                    editHistory.capture(connection),
                    deletedBefore = replacedPrefix.orEmpty(),
                    insertedBefore = structured,
                )
            } else {
                host.showNotice("无法替换当前编码")
            }
            structuredTokenBuffer.clear()
            structuredCompletions = emptyList()
            structuredCompletionStart = Int.MAX_VALUE
            if (replaced) {
                // 先撤掉上一轮的记忆候选快照，再按上屏后的真实光标上下文生成新联想；
                // 防止旧前缀的记忆词在异步预测返回前继续留在候选栏。
                predictionRequest++
                predictionCompletions = emptyList()
                visiblePredictionCompletions = emptyList()
                predictionStart = Int.MAX_VALUE
                localCompletions = emptyList()
                localCompletionStart = Int.MAX_VALUE
                candidates = emptyList()
                completing = false
                host.showComposition("", emptyList(), animateCandidates = false)
            }
            refreshCompletions()
            return
        }
        structuredTokenBuffer.clear()
        structuredCompletions = emptyList()
        structuredCompletionStart = Int.MAX_VALUE
        // 结构化补全追加在 Rust 候选之后，原生候选下标保持不变。
        val nativeIndex = index
        val localIndex = nativeIndex - localCompletionStart
        val local = localCompletions.getOrNull(localIndex)
        if (local != null) {
            localCompletions = emptyList()
            localCompletionStart = Int.MAX_VALUE
            commit(local)
            refreshCompletions()
            return
        }
        val predictionIndex = index - predictionStart
        val prediction = visiblePredictionCompletions.getOrNull(predictionIndex)
        if (prediction != null) {
            predictionCompletions = emptyList()
            visiblePredictionCompletions = emptyList()
            commit(prediction)
            refreshCompletions()
            return
        }
        apply(engine.select(nativeIndex))
        if (!composing) refreshCompletions()
    }

    /** 展开面板里点了「全部 / 单字」。 */
    fun toggleSingleChars() = apply(engine.toggleSingleChars())

    /** 点了拼音行第 [index] 个字之后：光标挪进拼音里，接着敲的字、退格都在那里。 */
    fun moveCaret(index: Int) {
        if (!composing) return
        preeditCaretIndex = index.coerceIn(0, preedit.length)
        apply(engine.moveCaret(preeditCaretIndex))
    }

    fun selectTranslation(index: Int, sense: Int) = apply(engine.selectTranslation(index, sense))

    /** 拼音列：组句中点的是拼音（定下这个音节），平时点的是标点。 */
    fun onSideItem(item: String) {
        if (item in pinyinChoices) apply(engine.pin(item)) else onKey(KeyboardLayout.sideKey(item))
    }

    /** 长按候选选了「删除」：用户词整删、词库词清学习记录，结果用一句话提示。 */
    fun forget(index: Int) = apply(engine.forget(index))

    /**
     * 长按气泡里选的字符。全键盘选小写 = 照常敲这个字母；九宫格组句中选小写 = 这一位就是这个字母
     * （进缓冲区，和拼音列定音节一个道理）。其余（数字、大写、符号）先顶首选再上屏；
     * 角标里有全角写法的标点（`;` `?` 这些）同标点键一样交 Core 按设置转全角。
     */
    fun onKeyChoice(text: String) {
        val letter = text.singleOrNull()?.takeIf { it in 'a'..'z' }
        when {
            // 全键盘长按选小写 = 照常敲这个字母
            letter != null && !nineKey -> onKey(Key.Letter(letter))
            composing && letter != null && engine.ready -> apply(engine.push(letter.code))
            else -> onKey(Key.Text(text, punct = text.singleOrNull()?.takeIf { it in FULL_WIDTH_HINTS }))
        }
    }

    /**
     * 算式里按的符号键：数字与运算符进缓冲区（× ÷ 换成 Core 认的 * /）；`=` 上屏「算式=结果」那条，没有就上屏首选；
     * 别的符号先顶首选再上屏。
     */
    private fun onExpressionText(text: String) {
        val c = text.singleOrNull()?.let(engine::expressionChar)
        when {
            c != null -> apply(engine.push(c.code))
            c == '=' -> {
                val index = candidates.indexOfFirst { '=' in it.text }
                if (index >= 0) select(index) else selectFirst()
            }

            else -> {
                selectFirst()
                commit(text)
            }
        }
    }

    /** 按住空格左右滑：组句中移动拼音光标，平时移动宿主输入框光标。 */
    fun moveCursor(steps: Int) {
        if (steps == 0) return
        if (composing) {
            val current = preeditCaretIndex.takeIf { it >= 0 } ?: preedit.length
            moveCaret((current + steps).coerceIn(0, preedit.length))
            return
        }
        val code = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
        repeat(abs(steps)) { host.sendKey(code) }
    }

    /**
     * 光标停下（上屏、删字、挪光标之后）且不在组句：按光标前的文字问 Core 有没有补全（「用户名@」后的邮箱后缀），
     * 有就放在候选条上，选中走 [select]。只显示、不写输入框，所以不会再触发光标变化。
     */
    fun refreshCompletions() {
        if (suppressCompletionsUntilTyping) {
            predictionRequest++
            predictionCompletions = emptyList()
            visiblePredictionCompletions = emptyList()
            predictionStart = Int.MAX_VALUE
            localCompletions = emptyList()
            localCompletionStart = Int.MAX_VALUE
            structuredCompletions = emptyList()
            structuredCompletionStart = Int.MAX_VALUE
            completing = false
            candidates = emptyList()
            host.showComposition("", emptyList(), animateCandidates = false)
            return
        }
        if (composing) return
        // 英文候选关闭时，英文内容必须保持纯文本；退格、光标移动或提交后的
        // 通用补全刷新不能再次调用 Core.complete / 下一词预测来生成候选。
        if (english && !englishCandidates) {
            predictionRequest++
            predictionCompletions = emptyList()
            visiblePredictionCompletions = emptyList()
            predictionStart = Int.MAX_VALUE
            localCompletions = emptyList()
            localCompletionStart = Int.MAX_VALUE
            structuredCompletions = emptyList()
            structuredCompletionStart = Int.MAX_VALUE
            completing = false
            candidates = emptyList()
            host.showComposition("", emptyList(), animateCandidates = false)
            return
        }
        if (page == Page.NUMBERS) {
            predictionRequest++
            predictionCompletions = emptyList()
            visiblePredictionCompletions = emptyList()
            predictionStart = Int.MAX_VALUE
            localCompletions = emptyList()
            localCompletionStart = Int.MAX_VALUE
            structuredCompletions = emptyList()
            structuredCompletionStart = Int.MAX_VALUE
            completing = false
            candidates = emptyList()
            host.showComposition("", emptyList(), animateCandidates = false)
            return
        }
        val request = ++predictionRequest
        predictionCompletions = emptyList()
        visiblePredictionCompletions = emptyList()
        predictionStart = Int.MAX_VALUE
        if (!engine.ready || directInput || privateInput || suggestionsDisabled) {
            predictionRequest++
            predictionCompletions = emptyList()
            visiblePredictionCompletions = emptyList()
            predictionStart = Int.MAX_VALUE
            localCompletions = emptyList()
            localCompletionStart = Int.MAX_VALUE
            structuredCompletions = emptyList()
            structuredCompletionStart = Int.MAX_VALUE
            completing = false
            candidates = emptyList()
            host.showComposition("", emptyList(), animateCandidates = false)
            return
        }
        val before = host.connection?.getTextBeforeCursor(COMPLETION_CONTEXT, 0)?.toString().orEmpty()
        val numericTail = before.takeLastWhile { it.isDigit() || it in ".:/+-" }
        if (numericTail.any(Char::isDigit) && numericTail.all { it.isDigit() || it in ".:/+-" }) {
            predictionRequest++
            predictionCompletions = emptyList()
            visiblePredictionCompletions = emptyList()
            predictionStart = Int.MAX_VALUE
            localCompletions = emptyList()
            localCompletionStart = Int.MAX_VALUE
            structuredCompletions = emptyList()
            structuredCompletionStart = Int.MAX_VALUE
            completing = false
            candidates = emptyList()
            host.showComposition("", emptyList(), animateCandidates = false)
            return
        }
        if (before.isEmpty() || !Character.isLetterOrDigit(before.codePointBefore(before.length))) {
            completing = false
            localCompletions = emptyList()
            localCompletionStart = Int.MAX_VALUE
            predictionCompletions = emptyList()
            visiblePredictionCompletions = emptyList()
            predictionStart = Int.MAX_VALUE
            structuredCompletions = emptyList()
            structuredCompletionStart = Int.MAX_VALUE
            candidates = emptyList()
            host.showComposition("", emptyList(), animateCandidates = false)
            return
        }
        // Core 补全只查询一次并固定为本轮快照。异步下一词返回时只合并预测项，
        // 不再次调用 engine.complete()，避免某些引擎状态在第二次查询时返回空列表而清掉已显示候选。
        val baseCandidates = if (plainPunctuation) emptyList() else engine.complete(before).candidates
            .filterNot { candidate -> english && containsHan(candidate.text) }
        rebuildCompletions(before, baseCandidates)
        // 用户关闭连续联想时，仍保留邮箱等 Core 补全，但不查询个人 n-gram 下一词。
        if (!options.followUps) return
        // 下一词在独立后台线程查询；只接受仍对应当前光标上下文的结果。
        host.predictNext(before) { predicted ->
            if (request != predictionRequest || composing || page == Page.NUMBERS || directInput || privateInput) return@predictNext
            val liveBefore = host.connection?.getTextBeforeCursor(COMPLETION_CONTEXT, 0)?.toString().orEmpty()
            if (liveBefore != before) return@predictNext
            // 只检查光标前连续的 ASCII 字母/数字串；汉字也属于 isLetterOrDigit，不能把中英混合尾部误判为中文词。
            val latinOrNumericTail = before.takeLastWhile { it.code < 128 && it.isLetterOrDigit() }.isNotEmpty()
            predictionCompletions = predicted.asSequence()
                .filter { it.isNotBlank() && it.length <= 12 && it != before }
                .filterNot { suggestion -> (english || latinOrNumericTail) && containsHan(suggestion) }
                .distinct()
                .take(8)
                .toList()
            rebuildCompletions(before, baseCandidates)
        }
    }

    private fun containsHan(text: String): Boolean =
        text.codePoints().anyMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }

    private fun rebuildCompletions(before: String, frameCandidates: List<Candidate>) {
        // 已经完整上屏的尾词不能再作为自己的“下一词联想”留在候选栏。
        val nonEchoCandidates = frameCandidates.filterNot { it.text == before }
            .map { candidate -> if (candidate.forgettable) candidate.copy(fullText = false) else candidate }
        val symbols = if (plainPunctuation) emptyList() else punctuationSuggestions(before)
        localCompletionStart = nonEchoCandidates.size
        localCompletions = symbols
        val base = (nonEchoCandidates + symbols.filterNot { symbol -> nonEchoCandidates.any { it.text == symbol } }
            .map { Candidate(text = it, senses = emptyList(), fullText = false) }).distinctBy { it.text }
        predictionStart = base.size
        visiblePredictionCompletions = predictionCompletions.filterNot { suggestion ->
            (english && containsHan(suggestion)) || base.any { it.text == suggestion }
        }
        val withPredictions = base + visiblePredictionCompletions.map {
            Candidate(text = it, senses = emptyList(), fullText = false)
        }
        val prefix = structuredTokenBuffer.toString()
        // 连续联想只保留真正补全当前前缀的词；与已有候选去重，避免同一词出现两次。
        structuredCompletions = if (canSuggestStructuredToken(prefix)) {
            host.structuredTokenSuggestions(prefix)
                .asSequence()
                .filter { it.isNotBlank() && it != prefix }
                .distinct()
                .filterNot { suggestion -> withPredictions.any { it.text == suggestion } }
                .take(5)
                .toList()
        } else {
            emptyList()
        }
        structuredCompletionStart = if (structuredCompletions.isEmpty()) Int.MAX_VALUE else withPredictions.size
        val merged = withPredictions + structuredCompletions.map {
            Candidate(text = it, senses = emptyList(), forgettable = true, structured = true, fullText = false)
        }
        candidates = merged
        completing = merged.isNotEmpty()
        host.showComposition("", merged)
    }

    /** 依据句尾语义排序标点候选；明确问句优先问号，情绪表达优先叹号，承接语优先逗号。 */
    private fun punctuationSuggestions(before: String): List<String> {
        if (before.isEmpty() || before != before.trimEnd()) return emptyList()
        if (before.last() in "，。！？；：、,.!?;:") return emptyList()
        val tail = before.takeLast(24)
        val question = Regex("(吗|呢|么|什么|谁|哪个|哪里|何时|为什么|怎么|怎样|怎么样|怎么看|怎么回事|如何|多少|几|是否|能不能|可不可以|有没有|是不是|好不好|行不行|对不对|要不要)$")
        val excited = Regex("(太好了|太棒了|真棒|厉害|恭喜|谢谢|欢迎|完美|加油|好耶|哇|糟糕|竟然|终于)$")
        val connective = Regex("(如果|因为|但是|不过|所以|而且|例如|比如|首先|其次|然后|另外|同时|虽然|既然|一旦|的话|的时候|之后|之前)$")
        return when {
            question.containsMatchIn(tail) -> listOf("？", "。", "！")
            excited.containsMatchIn(tail) -> listOf("！", "。", "？")
            connective.containsMatchIn(tail) -> listOf("，", "。", "；")
            // 没有明确的问句、感叹或承接语义时，不再用通用标点占满候选栏；
            // 此时优先显示 Core 根据光标前文本给出的词语/短语补全。
            else -> emptyList()
        }
    }

    /** 删除键按下时记录状态；清空动作本身统一处理整个输入框。 */
    fun onBackspaceDown() {
        backspaceComposing = composing
        beforeBackspace = null
        val snapshot = readUndoSnapshot()
        pendingBackspaceSnapshot = snapshot
        clearGestureSnapshot = snapshot
        closeUndoGroup()
    }

    /** 删除键下滑：恢复最近一次上划清空前的完整文字与光标/选区。 */
    fun restoreLastClear() {
        val snapshot = lastClearSnapshot ?: run {
            host.showNotice("没有可撤销的清空")
            return
        }
        val connection = host.connection ?: return
        closeUndoGroup()
        // 清空动作可能由宿主的 selectAll 菜单完成，也可能不支持该菜单；
        // 必须验证是否真的选中了全文，否则回退到 InputConnection 的前后文删除。
        connection.beginBatchEdit()
        var restored = false
        try {
            val selectedAll = connection.performContextMenuAction(android.R.id.selectAll) &&
                !connection.getSelectedText(0).isNullOrEmpty()
            if (!selectedAll) {
                for (attempt in 0 until 100) {
                    val before = connection.getTextBeforeCursor(MAX_CLEAR, 0)?.toString().orEmpty()
                    val after = connection.getTextAfterCursor(MAX_CLEAR, 0)?.toString().orEmpty()
                    val selected = connection.getSelectedText(0)?.length ?: 0
                    if (before.isEmpty() && after.isEmpty() && selected == 0) break
                    if (selected > 0) connection.commitText("", 1)
                    else connection.deleteSurroundingText(before.length, after.length)
                    val nextBefore = connection.getTextBeforeCursor(MAX_CLEAR, 0)?.toString().orEmpty()
                    val nextAfter = connection.getTextAfterCursor(MAX_CLEAR, 0)?.toString().orEmpty()
                    if (nextBefore == before && nextAfter == after) break
                }
            }
            // 先清掉 Core 的组句状态，再恢复编辑框，避免空 preedit 覆盖恢复后的光标。
            apply(engine.clear())
            restored = connection.commitText(snapshot.text, 1)
            if (restored) {
                val start = snapshot.selectionStart.coerceIn(0, snapshot.text.length)
                val end = snapshot.selectionEnd.coerceIn(start, snapshot.text.length)
                connection.setSelection(start, end)
            }
        } finally {
            connection.endBatchEdit()
        }
        if (!restored) {
            host.showNotice("撤销清空失败，请重试")
            return
        }
        if (undoHistory.lastOrNull() == snapshot) undoHistory.removeLast() else undoHistory.remove(snapshot)
        lastClearSnapshot = null
        pendingBackspaceSnapshot = null
        clearGestureSnapshot = null
        clearAfterCursorNext = false
        closeUndoGroup()
        refreshCompletions()
    }

    /** 删除键上划：清除光标左侧全部内容，光标右侧文字保持原样。 */
    fun clearAll() {
        if (clearAfterCursorNext) {
            clearAfterCursor()
            return
        }
        val connection = host.connection ?: return
        // 第一次上滑时先看光标前方：前方为空则直接清理光标后方，
        // 不制造一次“空删除”让用户必须再做第二次手势。
        val before = connection.getTextBeforeCursor(MAX_CLEAR, 0)?.toString() ?: return
        if (before.isEmpty()) {
            val after = connection.getTextAfterCursor(MAX_CLEAR, 0)?.toString().orEmpty()
            if (after.isNotEmpty()) clearAfterCursor() else clearBeforeCursor()
        } else {
            clearBeforeCursor()
        }
    }

    /**
     * 删除键下滑：只删除光标左侧的文本，光标右侧内容保持不变。
     * 同时清理引擎组句状态与编辑历史，避免旧预编辑状态在下一次输入时重新出现。
     */
    fun clearBeforeCursor() {
        val connection = host.connection ?: return
        // 必须在任何删除/选区变更之前保存完整上下文。此前这里把 lastClearSnapshot 置空，
        // 导致「撤销清空」入口永远拿不到快照；优先复用按下退格键时捕获的同一帧。
        val snapshot = clearGestureSnapshot ?: pendingBackspaceSnapshot ?: readUndoSnapshot()
        if (snapshot == null) {
            host.showNotice("无法读取输入内容，清空已取消")
            return
        }
        lastClearSnapshot = snapshot
        pushUndoSnapshot(snapshot)
        closeUndoGroup()
        pendingBackspaceSnapshot = null
        clearGestureSnapshot = null
        beforeBackspace = null
        backspaceComposing = false
        val selected = connection.getSelectedText(0)?.toString().orEmpty()
        var changed = false
        connection.beginBatchEdit()
        try {
            // 有选区时先删除选区，再重新读取光标左侧文本；不触碰光标右侧内容。
            if (selected.isNotEmpty()) changed = connection.commitText("", 1) || changed
            repeat(100) {
                val before = connection.getTextBeforeCursor(MAX_CLEAR, 0)?.toString().orEmpty()
                if (before.isEmpty()) return@repeat
                val deleted = connection.deleteSurroundingText(before.length, 0)
                val remaining = connection.getTextBeforeCursor(MAX_CLEAR, 0)?.toString().orEmpty()
                if (deleted || remaining != before) changed = true
                if (remaining == before) return@repeat
            }
        } finally {
            connection.endBatchEdit()
        }
        clearAfterCursorNext = connection.getTextAfterCursor(MAX_CLEAR, 0)?.isNotEmpty() == true
        if (!changed) {
            lastClearSnapshot = null
            if (undoHistory.lastOrNull() == snapshot) undoHistory.removeLast()
        }
        editHistory.clear()
        apply(engine.clear())
        closeUndoGroup()
        refreshCompletions()
    }

    /** 连续第二次上滑清空时，删除光标右侧全部内容，光标左侧保持原样。 */
    private fun clearAfterCursor() {
        val connection = host.connection ?: return
        val snapshot = clearGestureSnapshot ?: pendingBackspaceSnapshot ?: readUndoSnapshot()
        if (snapshot == null) {
            host.showNotice("无法读取输入内容，清空已取消")
            clearAfterCursorNext = false
            return
        }
        lastClearSnapshot = snapshot
        pushUndoSnapshot(snapshot)
        closeUndoGroup()
        pendingBackspaceSnapshot = null
        clearGestureSnapshot = null
        beforeBackspace = null
        backspaceComposing = false
        var changed = false
        connection.beginBatchEdit()
        try {
            val selected = connection.getSelectedText(0)?.toString().orEmpty()
            if (selected.isNotEmpty()) changed = connection.commitText("", 1) || changed
            repeat(100) {
                val after = connection.getTextAfterCursor(MAX_CLEAR, 0)?.toString().orEmpty()
                if (after.isEmpty()) return@repeat
                val deleted = connection.deleteSurroundingText(0, after.length)
                val remaining = connection.getTextAfterCursor(MAX_CLEAR, 0)?.toString().orEmpty()
                if (deleted || remaining != after) changed = true
                if (remaining == after) return@repeat
            }
        } finally {
            connection.endBatchEdit()
        }
        clearAfterCursorNext = false
        if (!changed) {
            lastClearSnapshot = null
            if (undoHistory.lastOrNull() == snapshot) undoHistory.removeLast()
        }
        editHistory.clear()
        apply(engine.clear())
        closeUndoGroup()
        refreshCompletions()
    }

    /** 组句中光标被点到别处：敲的字母原样落下，不留带 ' 的显示形式。 */
    fun onCursorMovedAway() {
        clearAfterCursorNext = false
        if (composing) settle()
    }

    /**
     * 同一个输入框重新开始输入（`restartInput`）时接着组句：有的应用每改一次内容就重启一次输入
     * （支付宝里淘宝闪购的搜索框），重启后输入框里已经没有组合文字的标记，拼音还在但成了普通文字。
     * 不接上的话每敲一个字母拼音就被丢掉；只留着状态不处理，下一键的组合文字又会接在旧拼音后面再插一份。
     * 这里只记下「标记丢了」，下一次改输入框时由 [dropStalePreedit] 先删掉留在框里的那版拼音。返回是否留着当前状态。
     * 不在组句、候选条上放着补全（上屏后的联想、电话邮箱、「撤销」）时也留着：上屏这一下同样会触发重启。
     */
    fun resume(): Boolean {
        if (!composing) return completing
        composingLost = true
        return true
    }

    /**
     * 重启输入后第一次改输入框：光标前停在这段组句交过的哪一版 preedit（打得快时可能是还没轮到的旧版），先删掉它。
     * 重启那一刻新连接可能还没就绪、读不准，所以等到真正要写的时候再读；读不到或哪一版都对不上就不删。
     */
    private fun dropStalePreedit(connection: InputConnection) {
        if (!composingLost) return
        composingLost = false
        val versions = sentPreedits + preedit
        val before = connection.getTextBeforeCursor(versions.maxOf { it.length }, 0)?.toString() ?: return
        val stale = versions.filter { before.endsWith(it) }.maxByOrNull { it.length } ?: return
        connection.deleteSurroundingText(stale.length, 0)
    }

    /** 取消当前输入对应的后台候选任务轮询；不触碰 Rust 已完成的候选状态。 */
    private fun stopChoiceRescoring() {
        handler.removeCallbacks(requestChoiceRescore)
        handler.removeCallbacks(pollChoiceRescore)
        choiceRescorePolls = 0
        choiceRescoreStartedAt = 0L
    }

    /** 输入框换了或键盘收起：组句不带走。 */
    fun abandon(preservePage: Boolean = false) {
        suppressCompletionsUntilTyping = false
        predictionRequest++
        predictionCompletions = emptyList()
        visiblePredictionCompletions = emptyList()
        predictionStart = Int.MAX_VALUE
        stopChoiceRescoring()
        undoHistory.clear()
        editHistory.clear()
        lastClearSnapshot = null
        pendingBackspaceSnapshot = null
        clearAfterCursorNext = false
        closeUndoGroup()
        englishComposer.reset()
        englishComposerActive = false
        preedit = ""
        preeditCaretIndex = -1
        sentPreedits.clear()
        composingLost = false
        pinyinChoices = emptyList()
        expression = false
        candidates = emptyList()
        completing = false
        // 输入框切换时不把上一字段的结构化前缀带到新字段，尤其不能跨入私密/密码输入。
        structuredTokenBuffer.clear()
        structuredCompletions = emptyList()
        structuredCompletionStart = Int.MAX_VALUE
        engine.reset()
        host.shift = ShiftState.OFF
        host.showSideItems(pinyinChoices)
        host.showComposition("", emptyList())
        if (page != Page.LETTERS && !preservePage) {
            // 仅在真正退出当前键盘页时刷新按键行。跨同一宿主应用的数字输入框时，
            // 保留现有数字键盘 View 和 rows，避免 setRows 触发整套键帽重新加载。
            page = Page.LETTERS
            host.showKeyboard()
        }
    }

    /** 数字类输入框（电话、数字、日期时间）：直接换到数字键盘，「返回」仍可回字母。 */
    fun showNumbers() {
        if (page == Page.NUMBERS) return
        page = Page.NUMBERS
        predictionRequest++
        handler.removeCallbacks(pollPrediction)
        predictionCompletions = emptyList()
        visiblePredictionCompletions = emptyList()
        predictionStart = Int.MAX_VALUE
        if (!composing) {
            localCompletions = emptyList()
            localCompletionStart = Int.MAX_VALUE
            structuredCompletions = emptyList()
            structuredCompletionStart = Int.MAX_VALUE
            candidates = emptyList()
            completing = false
            host.showComposition("", emptyList(), animateCandidates = false)
        }
        host.showKeyboard()
    }

    /** 引擎刚装好：补上输入方案与繁体开关。 */
    fun onEngineReady() {
        engine.setPrivate(privateInput)
        applyScheme()
        if (!chinese) applyLanguage()
        if (traditional) apply(engine.setTraditional(true))
        apply(engine.setOptions(options))
    }

    /** 引擎的输入方案跟着键盘走；引擎装好、换布局、切中英时调。 */
    fun applyScheme() {
        if (!engine.ready) return
        apply(engine.setNineKey(nineKey))
        apply(engine.setZhuyin(zhuyin))
        apply(engine.setShuangpin(if (shuangpin) shuangpinScheme else "", shuangpinRawPreedit))
        apply(engine.setWubi(wubi, wubiMixed))
    }

    /**
     * 回车、挪光标时把组句落下：拼音原样落下敲的字母；注音缓冲区里是大千键位的 ASCII，落下没意义，上屏首选（与桌面端回车一致）。
     */
    private fun settle() = if (zhuyin) selectFirst() else apply(engine.commitRaw())

    /** 点 Shift：灭 → 单次；单次时紧接着再点 → 锁定，隔久了再点 → 灭；锁定时点 → 灭。 */
    private fun toggleShift() {
        val now = SystemClock.uptimeMillis()
        host.shift = when (host.shift) {
            ShiftState.OFF -> ShiftState.ONCE
            ShiftState.ONCE -> if (now - lastShiftTap < DOUBLE_TAP_MS) ShiftState.LOCKED else ShiftState.OFF
            ShiftState.LOCKED -> ShiftState.OFF
        }
        lastShiftTap = now
    }

    /** 出过一个字母：单次的 Shift 熄掉，锁定的留着。 */
    private fun consumeShift() {
        if (host.shift == ShiftState.ONCE) host.shift = ShiftState.OFF
    }

    /** 空格 / 标点顶首选；没有候选（切不动）就原样上屏。 */
    private fun selectFirst() {
        var frame = engine.select(0)
        if (frame.commit.isEmpty() && frame.preedit.isNotEmpty()) frame = engine.commitRaw()
        apply(frame)
    }

    private fun apply(frame: Frame) {
        nextKeyProbabilities = frame.nextKeyProbabilities
        val connection = host.connection ?: return
        if (frame.commit.isNotEmpty() && !undoGroupOpen) captureUndoSnapshot()
        var editBefore: InputEditHistory.CursorState? = null
        var deletedBefore = ""
        var editSucceeded = true
        var replacementSnapshotComplete = true
        if (host.selectionActive) editHistory.clear()
        // 一段组句开头：组合文字放进去之前读光标前后文，给云联想
        val surrounding = if (engine.predicting && preedit.isEmpty() && frame.preedit.isNotEmpty()) {
            (connection.getTextBeforeCursor(SURROUNDING_BEFORE, 0)?.toString().orEmpty()) to
                (connection.getTextAfterCursor(SURROUNDING_AFTER, 0)?.toString().orEmpty())
        } else {
            null
        }
        connection.beginBatchEdit()
        dropStalePreedit(connection)
        if (!host.selectionActive && (frame.commit.isNotEmpty() && frame.preedit.isEmpty() || frame.replace > 0)) {
            editBefore = editHistory.capture(connection)
        }
        if (frame.replace > 0) {
            deletedBefore = connection.getTextBeforeCursor(frame.replace, 0)?.toString().orEmpty()
            replacementSnapshotComplete = deletedBefore.length == frame.replace
            editSucceeded = connection.deleteSurroundingText(frame.replace, 0) && replacementSnapshotComplete
        }
        if (frame.commit.isNotEmpty()) {
            // 当前 composing 拼音属于待替换输入，不应混入下一词的学习上下文。
            val beforeWithPreedit = connection.getTextBeforeCursor(COMPLETION_CONTEXT + preedit.length, 0)
                ?.toString().orEmpty()
            val beforeCommittedText = if (preedit.isNotEmpty() && beforeWithPreedit.endsWith(preedit)) {
                beforeWithPreedit.dropLast(preedit.length).takeLast(COMPLETION_CONTEXT)
            } else {
                beforeWithPreedit.takeLast(COMPLETION_CONTEXT)
            }
            // 候选上屏必须替换本轮拼音，而不是把候选追加到旧拼音后面。
            // 部分宿主在 restartInput / 重新连接后会丢失 composing span，但 Composer
            // 仍保留 preedit；先结束 composing，再核对光标前的精确后缀并删除，避免
            // “如”选择“如何”变成“如如何”。只有完全匹配当前 preedit 才执行删除。
            if (preedit.isNotEmpty()) {
                connection.finishComposingText()
                val stalePreedit = connection.getTextBeforeCursor(preedit.length, 0)?.toString()
                if (stalePreedit == preedit) {
                    val removed = connection.deleteSurroundingText(preedit.length, 0)
                    editSucceeded = removed && editSucceeded
                }
            }
            val committed = connection.commitText(frame.commit, 1)
            editSucceeded = committed && editSucceeded
            if (committed) host.learnCommittedText(beforeCommittedText, frame.commit)
            host.onPhraseCommitted(frame.commit)
        }
        if (frame.preedit.isNotEmpty()) {
            connection.setComposingText(frame.preedit, 1)
        } else if (frame.commit.isEmpty()) {
            connection.setComposingText("", 1)
            connection.finishComposingText()
        }
        connection.endBatchEdit()
        if (!editSucceeded && (frame.commit.isNotEmpty() || frame.replace > 0)) editHistory.clear()
        if (editSucceeded && (frame.commit.isNotEmpty() || deletedBefore.isNotEmpty()) && frame.preedit.isEmpty()) {
            editHistory.record(
                editBefore,
                editHistory.capture(connection),
                deletedBefore = deletedBefore,
                insertedBefore = frame.commit,
            )
        }
        val previousPreedit = preedit
        preedit = frame.preedit
        if (preedit.isEmpty()) {
            preeditCaretIndex = -1
        } else {
            predictionRequest++
            predictionCompletions = emptyList()
            visiblePredictionCompletions = emptyList()
            predictionStart = Int.MAX_VALUE
        }
        if (preedit.isNotEmpty() && preedit != previousPreedit) {
            // 引擎在当前拼音光标处插入/删除时，用最长公共前后缀推算新光标，
            // 让用户在中间修正字母后仍能继续用空格滑动定位。
            var prefix = 0
            while (prefix < previousPreedit.length && prefix < preedit.length &&
                previousPreedit[prefix] == preedit[prefix]
            ) prefix++
            var suffix = 0
            while (suffix < previousPreedit.length - prefix && suffix < preedit.length - prefix &&
                previousPreedit[previousPreedit.length - 1 - suffix] == preedit[preedit.length - 1 - suffix]
            ) suffix++
            preeditCaretIndex = (prefix + preedit.length - prefix - suffix).coerceIn(0, preedit.length)
        } else if (preeditCaretIndex < 0) {
            preeditCaretIndex = preedit.length
        }
        if (frame.commit.isNotEmpty() && preedit.isEmpty()) closeUndoGroup()
        if (preedit.isEmpty()) {
            sentPreedits.clear()
        } else {
            sentPreedits.addLast(preedit)
            if (sentPreedits.size > SENT_PREEDITS) sentPreedits.removeFirst()
        }
        pinyinChoices = frame.pinyinChoices
        expression = frame.expression
        singleChars = frame.singleChars
        localCompletions = emptyList()
        localCompletionStart = Int.MAX_VALUE
        // 不在组句却带着候选：上屏通讯录名字后接着给的电话、邮箱，光标再动时要问 Core 还留不留
        completing = frame.preedit.isEmpty() && frame.candidates.isNotEmpty()
        host.showSideItems(pinyinChoices)
        showCandidatesWithStructured(frame.candidates)
        if (frame.notice.isNotEmpty()) host.showNotice(frame.notice)
        surrounding?.let { (before, after) -> engine.setSurrounding(before, after) }
        handler.removeCallbacks(pollPrediction)
        if (engine.predicting && composing && page != Page.NUMBERS) handler.postDelayed(pollPrediction, PREDICTION_POLL_MS)

        // 含章 P2C 与候选模型只在停键后后台执行；知意开关仅控制知意模型装配，不拦截含章任务。
        handler.removeCallbacks(requestChoiceRescore)
        handler.removeCallbacks(pollChoiceRescore)
        choiceRescorePolls = 0
        choiceRescoreStartedAt = 0L
        if (composing) handler.postDelayed(requestChoiceRescore, CHOICE_RESCORE_DELAY_MS)
    }

    private var choiceRescorePolls = 0
    private var choiceRescoreStartedAt = 0L
    private var choiceRescorePreedit = ""
    private var choiceRescoreCandidateSnapshot: List<String> = emptyList()
    private val requestChoiceRescore: Runnable = Runnable {
        if (composing && engine.requestRescoring()) {
            choiceRescoreStartedAt = SystemClock.elapsedRealtime()
            choiceRescorePreedit = preedit
            choiceRescoreCandidateSnapshot = candidates.map { it.text }
            choiceRescorePolls = CHOICE_RESCORE_MAX_POLLS
            AppLog.info("神经候选后台任务已提交 preedit=$choiceRescorePreedit candidate_count=${choiceRescoreCandidateSnapshot.size}")
            handler.postDelayed(pollChoiceRescore, CHOICE_RESCORE_POLL_MS)
        }
    }

    private val pollChoiceRescore: Runnable = Runnable {
        if (!composing || choiceRescorePolls <= 0) return@Runnable
        val frame = engine.pollRescoring()
        if (frame != null && frame.preedit == preedit) {
            nextKeyProbabilities = frame.nextKeyProbabilities
            candidates = frame.candidates
            host.showComposition(frame.preedit, frame.candidates, animateCandidates = false)
            val elapsed = (SystemClock.elapsedRealtime() - choiceRescoreStartedAt).coerceAtLeast(0L)
            val reordered = choiceRescoreCandidateSnapshot != frame.candidates.map { it.text }
            AppLog.info("神经候选后台任务完成 elapsed_ms=$elapsed reordered=$reordered candidate_count=${frame.candidates.size}")
            choiceRescorePolls = 0
        } else {
            choiceRescorePolls--
            if (choiceRescorePolls > 0) {
                handler.postDelayed(pollChoiceRescore, CHOICE_RESCORE_POLL_MS)
            } else if (choiceRescoreStartedAt > 0L) {
                AppLog.warn("神经候选后台任务等待超时 preedit=$choiceRescorePreedit")
                choiceRescoreStartedAt = 0L
            }
        }
    }

    /** 组句中隔一会儿取一次云联想结果；到了就插进候选重画，组句结束不再取。 */
    private val pollPrediction: Runnable = Runnable {
        if (!composing || page == Page.NUMBERS) return@Runnable
        val frame = engine.pollPrediction()
        if (frame != null && frame.preedit == preedit) {
            showCandidatesWithStructured(frame.candidates, animateCandidates = false)
        }
        if (engine.predicting && page != Page.NUMBERS) handler.postDelayed(pollPrediction, PREDICTION_POLL_MS)
    }

    private fun commit(text: String, learn: Boolean = true) {
        if (text.isEmpty()) return
        lastClearSnapshot = null
        clearAfterCursorNext = false
        if (!undoGroupOpen) captureUndoSnapshot()
        val connection = host.connection ?: return
        if (host.selectionActive) {
            editHistory.clear()
            connection.commitText(text, 1)
            return
        }
        val beforeText = connection.getTextBeforeCursor(COMPLETION_CONTEXT, 0)?.toString().orEmpty()
        val before = editHistory.capture(connection)
        if (connection.commitText(text, 1)) {
            editHistory.record(before, editHistory.capture(connection), insertedBefore = text)
            if (learn) host.learnCommittedText(beforeText, text)
        }
    }

    /** 保存当前输入框完整内容与选区；相同快照不重复入栈，最多保留六步。 */
    private fun readUndoSnapshot(): ClearSnapshot? {
        val connection = host.connection ?: return null
        val before = connection.getTextBeforeCursor(MAX_SNAPSHOT, 0)?.toString() ?: return null
        val selected = connection.getSelectedText(0)?.toString().orEmpty()
        val after = connection.getTextAfterCursor(MAX_SNAPSHOT, 0)?.toString() ?: return null
        return ClearSnapshot(before + selected + after, before.length, before.length + selected.length)
    }

    private fun captureUndoSnapshot() {
        readUndoSnapshot()?.let(::pushUndoSnapshot)
    }

    private fun pushUndoSnapshot(snapshot: ClearSnapshot) {
        if (undoHistory.lastOrNull() != snapshot) {
            undoHistory.addLast(snapshot)
            while (undoHistory.size > UNDO_HISTORY_LIMIT) undoHistory.removeFirst()
        }
    }

    private fun closeUndoGroup() {
        undoGroupOpen = false
        handler.removeCallbacks(undoGroupTimeout)
    }

    /**
     * 键盘上的标点、符号上屏。成对符号（#928）由 Core 定：左半边连右半边一起上屏、光标停在中间；
     * 补过的右半边在光标后面就跳过它，不在（挪过光标）就照常上屏。`pairable` 为假（网址框、直接输入）时照常上屏。
     */
    private fun commitSymbol(text: String, pairable: Boolean) {
        if (host.selectionActive) {
            editHistory.clear()
            commit(text)
            return
        }
        val connection = host.connection
        // 若光标右侧已经有本次左符号对应的单个右半边，只插入左半边并复用现有右半边，
        // 避免形成重复的“（）（）”或“[[]]”。
        val existingCloser = when (text) {
            "（" -> "）"; "【" -> "】"; "「" -> "」"; "『" -> "』"
            "《" -> "》"; "〈" -> "〉"; "〔" -> "〕"; "“" -> "”"; "‘" -> "’"
            "(" -> ")"; "[" -> "]"; "{" -> "}"; "\"" -> "\""
            else -> null
        }
        if (pairable && existingCloser != null && connection != null &&
            connection.getTextAfterCursor(existingCloser.length, 0)?.toString() == existingCloser
        ) {
            commit(text)
            return
        }
        val edit = if (pairable) engine.pairPunctuation(text, english) else null
        if (edit == null || connection == null) {
            commit(text)
            return
        }
        val parts = edit.split(':', limit = 3)
        when (parts[0]) {
            "insert" -> {
                val pair = parts[2]
                val back = parts[1].toInt().coerceIn(0, pair.length)
                val left = pair.dropLast(back)
                val right = pair.takeLast(back)
                val before = editHistory.capture(connection)
                connection.beginBatchEdit()
                val firstOk = connection.commitText(left, 1)
                // 光标位置 0 落在这段的开头，也就是左右两半中间
                val secondOk = connection.commitText(right, 0)
                connection.endBatchEdit()
                if (firstOk && secondOk) {
                    editHistory.record(before, editHistory.capture(connection), insertedBefore = left, insertedAfter = right)
                }
            }
            "skip" -> {
                val closer = parts[1]
                if (connection.getTextAfterCursor(closer.length, 0)?.toString() == closer) {
                    // 换掉光标后的那个再上屏同一个字：光标落到它后面，不用算绝对位置
                    val before = editHistory.capture(connection)
                    connection.beginBatchEdit()
                    val deleted = connection.deleteSurroundingText(0, closer.length)
                    val inserted = connection.commitText(closer, 1)
                    connection.endBatchEdit()
                    if (deleted && inserted) {
                        editHistory.record(before, editHistory.capture(connection), deletedAfter = closer, insertedBefore = closer)
                    }
                } else {
                    commit(closer)
                }
            }
            else -> commit(text)
        }
    }

    /** 没在组句时的退格：刚补完一对、光标前后正是这一对就一起删，否则照常退格。 */
    private fun deleteBackward(): Boolean {
        clearAfterCursorNext = false
        // 消耗 Core 中“刚插入一对”的状态，但退格始终只删除光标前的当前字符。
        engine.pairBackspace()
        val connection = host.connection ?: run {
            host.sendKey(KeyEvent.KEYCODE_DEL)
            return false
        }
        if (host.selectionActive) {
            editHistory.clear()
            host.sendKey(KeyEvent.KEYCODE_DEL)
            return true
        }
        // 退格按 Unicode 码点删除，避免把代理项拆开；每次物理退格先记为一步。
        val preceding = connection.getTextBeforeCursor(2, 0)?.toString().orEmpty()
        if (preceding.isEmpty()) {
            host.sendKey(KeyEvent.KEYCODE_DEL)
            return false
        }
        val deleted = if (preceding.length >= 2 &&
            Character.isHighSurrogate(preceding[preceding.length - 2]) &&
            Character.isLowSurrogate(preceding.last())
        ) preceding.takeLast(2) else preceding.takeLast(1)
        val before = editHistory.capture(connection)
        val removed = connection.deleteSurroundingText(deleted.length, 0)
        if (removed) {
            editHistory.record(before, editHistory.capture(connection), deletedBefore = deleted)
        }
        return removed
    }

    private companion object {
        const val SEPARATOR_DIGIT = '1'

        /** 两次点 Shift 间隔在这以内算双击（锁定大写）。 */
        const val DOUBLE_TAP_MS = 600L

        /** 云联想给的光标前后文：Engine 会按观察窗口再裁（前 64、后 32）。 */
        const val SURROUNDING_BEFORE = 64
        const val SURROUNDING_AFTER = 32

        /** 组句中取云联想结果的间隔。 */
        const val PREDICTION_POLL_MS = 150L

        /** 知意候选重排的停键防抖与结果轮询；每次最多等待约 3 秒。 */
        const val CHOICE_RESCORE_DELAY_MS = 80L
        const val CHOICE_RESCORE_POLL_MS = 25L
        const val CHOICE_RESCORE_MAX_POLLS = 120

        /** 重启输入后认输入框停在哪一版 preedit 时往回看几版：快打时在路上的改动不会更多。 */
        const val SENT_PREEDITS = 8

        /** 补全看光标前多少个字：用户名加域名前缀够了。 */
        const val COMPLETION_CONTEXT = 80

        /** 每轮清空最多删除的 UTF-16 单位；循环最多 100 轮。 */
        const val MAX_CLEAR = 5000

        /** 撤销快照读取范围，与整框清空的最多删除量（100 轮）一致。 */
        const val MAX_SNAPSHOT = MAX_CLEAR * 100
        const val UNDO_HISTORY_LIMIT = 6
        const val UNDO_GROUP_TIMEOUT_MS = 1400L

        /** 日语里当长音敲的键。 */
        val LONG_VOWEL = setOf("-", "ー")

        /**
         * 字母键角标里转全角后还是同一个符号的标点：中文键盘上划、长按出它们时按「中文标点」设置转全角。
         * `_` `^` 这类转出来是另一个符号（——、……），照键面原样上屏。
         */
        private const val FULL_WIDTH_HINTS = "!?:;()~,."
    }
}
