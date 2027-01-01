package app.qingjian.inputmethod.service

import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.os.Build
import android.net.Uri
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import app.qingjian.inputmethod.R
import app.qingjian.inputmethod.BuildConfig
import app.qingjian.inputmethod.candidates.CandidateBarView
import app.qingjian.inputmethod.candidates.RandomPasswordConfig
import app.qingjian.inputmethod.candidates.NotoEmojiAnimations
import app.qingjian.inputmethod.cloud.AiChatGenerator
import app.qingjian.inputmethod.cloud.CandidateContextReranker
import app.qingjian.inputmethod.cloud.CloudConfig
import app.qingjian.inputmethod.cloud.Network
import app.qingjian.inputmethod.cloud.AiExpressionGenerator
import app.qingjian.inputmethod.clipboard.ClipboardImageProvider
import app.qingjian.inputmethod.clipboard.sync.ClipboardSync
import app.qingjian.inputmethod.clipboard.ClipboardWatcher
import app.qingjian.inputmethod.clipboard.ClipSourceResolver
import app.qingjian.inputmethod.clipboard.sync.NeonEdgeView
import org.json.JSONObject
import android.icu.text.Transliterator
import android.icu.text.BreakIterator
import java.text.Normalizer
import app.qingjian.inputmethod.contacts.ContactsSync
import app.qingjian.inputmethod.core.AppLog
import app.qingjian.inputmethod.localai.LocalAiModelManager
import app.qingjian.inputmethod.core.Engine
import app.qingjian.inputmethod.core.TranslationEngine
import app.qingjian.inputmethod.core.InputOptions
import app.qingjian.inputmethod.core.frame.Candidate
import app.qingjian.inputmethod.core.store.ClipboardStore
import app.qingjian.inputmethod.core.store.NgramStore
import app.qingjian.inputmethod.core.store.StructuredTokenStore
import app.qingjian.inputmethod.core.store.PhraseItem
import app.qingjian.inputmethod.core.store.PhraseRules
import app.qingjian.inputmethod.core.store.Shuangpin
import app.qingjian.inputmethod.keyboard.KeyboardView
import app.qingjian.inputmethod.keyboard.ShiftState
import app.qingjian.inputmethod.keyboard.KeySounds
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.keyboard.layout.KeyboardLayout
import app.qingjian.inputmethod.panel.PanelActions
import app.qingjian.inputmethod.panel.PanelKind
import app.qingjian.inputmethod.panel.VoicePanel
import app.qingjian.inputmethod.panel.clipboard.ClipboardPanel
import app.qingjian.inputmethod.panel.editor.FloatingEditor
import app.qingjian.inputmethod.panel.editor.PhraseEditor
import app.qingjian.inputmethod.service.input.Composer
import app.qingjian.inputmethod.service.input.PairContext
import app.qingjian.inputmethod.service.input.PairApplier
import app.qingjian.inputmethod.service.input.PairEngine
import app.qingjian.inputmethod.service.input.Language
import app.qingjian.inputmethod.service.input.enterLabel
import app.qingjian.inputmethod.service.input.wantsDirectInput
import app.qingjian.inputmethod.service.input.wantsPlainPunctuation
import app.qingjian.inputmethod.service.input.wantsNumbers
import app.qingjian.inputmethod.service.input.wantsPrivacy
import app.qingjian.inputmethod.service.input.wantsPasswordSuggestions
import app.qingjian.inputmethod.settings.BottomAction
import app.qingjian.inputmethod.settings.GameKeyboard
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.settings.ToolbarTool
import app.qingjian.inputmethod.settings.home.MainActivity
import app.qingjian.inputmethod.settings.page.AppearanceActivity
import app.qingjian.inputmethod.settings.page.CloudSettingsActivity
import app.qingjian.inputmethod.settings.page.VoiceSettingsActivity
import app.qingjian.inputmethod.theme.Palette
import app.qingjian.inputmethod.translate.QuickTranslate
import app.qingjian.inputmethod.translate.TranslateBar
import app.qingjian.inputmethod.voice.VoiceAudioFrame
import app.qingjian.inputmethod.voice.VoiceInput
import app.qingjian.inputmethod.scan.BarcodeScannerActivity
import app.qingjian.inputmethod.scan.ScanPreferences
import app.qingjian.inputmethod.scan.ScanContent
import app.qingjian.inputmethod.scan.WifiJoinActivity
import app.qingjian.inputmethod.scan.ScanOverlayService
import androidx.core.content.ContextCompat
import java.io.File
import app.qingjian.inputmethod.sms.SmsCodeReceiver
import app.qingjian.inputmethod.sms.CodeStore
import app.qingjian.inputmethod.sms.VerifyCode

/** 输入法服务：管生命周期、设置与视图，输入逻辑在 [Composer]。 */
class QingjianInputMethodService :
    InputMethodService(), Composer.Host, CandidateBarView.Listener, KeyboardView.Listener, PanelActions, VoiceInput.Host,
    GameMode.Host {
    private lateinit var engine: Engine
    private var cursorGlowOverlay: CursorGlowOverlay? = null
    /** 普通输入法面板的外层立体高光框；游戏键盘使用自己的全屏容器。 */
    private var panelGlowFrame: PanelEdgeHighlightView? = null
    private val phraseTransliterator by lazy { Transliterator.getInstance("Han-Latin; Latin-ASCII") }
    private lateinit var composer: Composer
    private lateinit var tokens: TokenMemory
    /** 直接输入符号时统一由移植的 PairEngine 处理；不与 Core 的旧配对动作叠加。 */
    private val pairEngine = PairEngine()
    /** InputMethodService.onUpdateSelection 提供的编辑器绝对光标位置；不可用时 PairApplier 会方向键兜底。 */
    private var pairSelectionStart: Int = -1
    private var panel: InputPanel? = null
    private var hasActiveSelection = false
    /** 密码框仅把当前输入内容临时显示在候选栏，不进入 Composer 候选、学习或日志。 */
    private var passwordEchoEnabled = false
    /** Password echo source is kept in a zeroable buffer and wiped at input lifecycle boundaries. */
    private val passwordGuard = PasswordGuard()
    /** Password raw-token composing state; wiped when the password editor lifecycle ends. */
    private val passwordComposing = StringBuilder()
    /** 已 finishComposing / commit 的密码明文；与 passwordComposing 拼接后驱动候选栏回显。 */
    private val passwordCommitted = StringBuilder()
    /** Password fields temporarily use English keys; restore the user's prior language on exit. */
    private var passwordPreviousLanguage: Language? = null
    private var passwordLastShiftTapAt = 0L
    /** 候选栏紧凑语音动效占用候选区时，暂停所有文字联想与候选重排。 */
    private var compactVoiceEffectActive = false
    private var lastInputEditorPackage: String? = null
    private var lastInputEditorFieldId: Int? = null
    private var quickAiSequence = 0
    @Volatile private var handwritingRequestId = 0
    private val handwritingAutoCommitHandler = Handler(Looper.getMainLooper())
    private var handwritingAutoCommit: Runnable? = null
    private var handwritingCandidates: List<String>? = null
    private var quickAiLoadingConnection: InputConnection? = null

    override val selectionActive: Boolean get() = hasActiveSelection

    private val game = GameMode(this, this)

    private lateinit var cloud: CloudServices
    private lateinit var aiExpression: AiExpressionGenerator
    private lateinit var aiChat: AiChatGenerator

    private lateinit var candidateReranker: CandidateContextReranker
    private val candidateRerankHandler = Handler(Looper.getMainLooper())
    // 常用语自动记忆包含拼音转换与磁盘写入，必须串行放后台，不能阻塞输入法主线程。
    private val phraseMemoryThread = HandlerThread("qingjian-phrase-memory").apply { start() }
    private val phraseMemoryHandler = Handler(phraseMemoryThread.looper)
    // n-gram 查询独立线程，避免被常用语分词/拼音生成任务排队阻塞。
    private val ngramThread = HandlerThread("qingjian-ngram").apply { start() }
    private val ngramHandler = Handler(ngramThread.looper)
    private lateinit var ngramStore: NgramStore
    private var ngramPredictionSequence = 0
    private var lastNgramContext: String? = null
    private var lastNgramSuggestionCount = 0
    // GIF 帧渲染/量化在独立线程运行，绝不占用输入法主线程。
    private val animatedEmojiThread = HandlerThread("qingjian-emoji-export").apply { start() }
    private val animatedEmojiHandler = Handler(animatedEmojiThread.looper)
    // 表情面板直接点击也走同一套离线 Lottie -> GIF 导出；无预览 View 时不需要 Drawable.Callback。
    private val panelEmojiExporter by lazy { NotoEmojiAnimations(this, null) }
    private var candidateRerankRunnable: Runnable? = null
    /** 30 秒批量落盘：只写学习表，不重置输入中的组句。 */
    private val learningFlushRunnable = object : Runnable {
        override fun run() {
            if (::engine.isInitialized) engine.flushLearning()
            candidateRerankHandler.postDelayed(this, 30_000L)
        }
    }
    private var candidateRerankSequence = 0
    /** 显示顺序到 Rust 原始候选下标的映射，确保重排后点击仍选中正确候选。 */
    private var candidateIndexMap: List<Int> = emptyList()
    /** 空格左右滑动时预选的后续候选下标；只在无拼音候选态启用。 */
    private var spaceCandidateSwipeIndex = -1

    /** 当前输入框的回车键文字，见 [enterLabel]。 */
    private var enterLabel: String? = null

    /** 候选条上最新的拼音与候选，展开候选时交给 [CandidateGrid][app.qingjian.inputmethod.candidates.CandidateGrid]。 */
    private var shownPreedit = ""
    private var shownCandidates: List<Candidate> = emptyList()
    /** 退格删除已上屏文字后，下一组联想候选强制播放候选组过渡。 */
    private var animateNextCompletionGroupChange = false
    private var pendingCandidateCommitIndex = -1
    private var pendingNetworkEmojiQuery: String? = null

    /** 拖动调高度开始时的百分比；拖动中不为 null。 */
    private var resizeFrom: Int? = null

    /** 就地改设置会重建键盘，重建完重新打开这个面板。 */
    private var reopenPanel: PanelKind? = null
    /** 当前由用户选择并应保持显示的面板；系统输入连接重启不能擅自清除此状态。 */
    private var activePanelState: PanelKind? = null
    /** 当前功能面板所属宿主应用；同一应用切换输入框/表格单元格时不重置面板。 */
    private var activePanelEditorPackage: String? = null
    /** 剪贴板面板所属编辑器；同一应用的 InputConnection 重启 / 表格单元格更新仍视为同一场景。 */
    private var clipboardPanelEditorPackage: String? = null
    private var clipboardPanelOwnerFieldId: Int? = null

    private fun isClipboardPanel(kind: PanelKind? = activePanelState): Boolean =
        kind == PanelKind.CLIPBOARD || kind == PanelKind.PHRASES

    private var numberPageOwnerPackage: String? = null
    /** 同一宿主的数字输入框切换会触发 IME 窗口短暂隐藏/重显；下一次重显跳过整面板入场动画。 */
    private var skipNextNumericWindowShowAnimation = false
    /** 同一宿主按回车提交后短暂结束并重显 IME 时，不重新播放整套键盘入场动画。 */
    private var sameEditorFinishPackage: String? = null
    private var sameEditorFinishAtMs = 0L
    /** Tab / 回车在同一宿主的不同字段间跳转时，保留当前输入视图实例。 */
    private var sameAppFieldHandoffPending = false
    private var skipNextSameAppFieldShowAnimation = false
    /** 显式设置/配置变更允许重建；系统因同页字段切换再次请求 View 时复用现有数字键盘。 */
    private var forceInputViewRebuild = false

    private fun createInputViewForRebuild(): View {
        forceInputViewRebuild = true
        return try {
            onCreateInputView()
        } finally {
            forceInputViewRebuild = false
        }
    }

    private fun shouldKeepActivePanel(info: EditorInfo): Boolean {
        // SAF 文件选择期间允许系统短暂切换到 DocumentsUI/文件提供器，但不丢弃原宿主的制作面板状态。
        val customPickerHoldingPanel = getSharedPreferences("custom_animations", MODE_PRIVATE)
            .getBoolean("picker_in_progress", false) && activePanelState == PanelKind.CUSTOM_ANIMATIONS
        val downloadPickerHoldingPanel = getSharedPreferences("download_pro_preferences", MODE_PRIVATE)
            .getBoolean("picker_in_progress", false) && activePanelState == PanelKind.DOWNLOAD_PRO
        if (customPickerHoldingPanel || downloadPickerHoldingPanel) return true
        // 九宫格数字页是同一宿主应用内的显式面板状态，不依赖 fieldId；
        // 表格/表单切换单元格时保留现有 InputPanel 实例和滚动状态。
        if (composer.page == Composer.Page.NUMBERS &&
            numberPageOwnerPackage != null &&
            numberPageOwnerPackage == info.packageName
        ) return true
        val kind = activePanelState ?: return false
        if (kind == PanelKind.VOICE) return false
        // 剪贴板搜索框是输入法自己的临时编辑器，焦点切入时仍属于当前剪贴板面板。
        if (info.packageName == packageName && ClipboardPanel.isSearchEditorActive(this)) return true
        if (isClipboardPanel(kind)) {
            val variation = info.inputType and android.text.InputType.TYPE_MASK_VARIATION
            val password = variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            val privateField = password || info.wantsPrivacy()
            // 只在打开面板的同一宿主应用内跨 fieldId 保留。Excel/表格切换单元格、
            // 同一页面切换输入框都不重建；切到其他应用或私密/密码框则正常收起。
            val ownerPackage = clipboardPanelEditorPackage ?: activePanelEditorPackage
            return !privateField && ownerPackage != null && ownerPackage == info.packageName
        }
        return activePanelEditorPackage == info.packageName
    }

    private val clipboardWatcher by lazy { ClipboardWatcher(this, onSourceUpdated = { panel?.refreshClipboard() }, editorPackageProvider = { currentInputEditorInfo?.packageName }) }
    /** 最近一次由键盘快捷手势复制的选区；短时间内防止后续误触 CUT 把原文删除。 */
    private var lastCopiedSelection: String? = null
    private var lastCopiedSelectionAt = 0L
    private var clipboardNoticeRetryPending = false
    // 输入法启动时的候选栏可见性重试共用一个 Handler；新会话会取消旧会话遗留的回调。
    private val clipboardNoticeHandler = Handler(Looper.getMainLooper())
    private var clipboardNoticeGeneration = 0L
    // 剪贴板监听器可能在短时间连续触发；用单条可复用轮询任务替代每次事件堆积 5 个 Runnable。
    private val clipboardEventHandler = Handler(Looper.getMainLooper())
    private val clipboardEventPollDelays = longArrayOf(120L, 360L, 720L, 1_200L, 1_800L)
    private var clipboardEventPollIndex = 0
    private val clipboardEventPoll = object : Runnable {
        override fun run() {
            if (!isInputViewShown) return
            // 延迟任务只负责更新提示，不重新读取并收录系统剪贴板。
            // 新复制内容由 ClipboardWatcher 的系统变化监听器负责收录。
            if (shownPreedit.isEmpty()) showLatestClipboardNotice()
            else clipboardNoticePending = true
            if (clipboardEventPollIndex < clipboardEventPollDelays.size) {
                clipboardEventHandler.postDelayed(this, clipboardEventPollDelays[clipboardEventPollIndex++])
            }
        }
    }
    /** 自上次提示显示后是否真的收到过新的系统剪贴板事件；不依赖提示 View 当前是否可见。 */
    private var clipboardNoticeEventPending = false
    /** 输入组合期间收到新剪贴板/验证码事件时，等组合结束再显示。 */
    private var clipboardNoticePending = false
    private var pendingClipboardNoticeCode: String? = null

    /** 候选栏在输入法窗口刚显示时可能仍不可见；等待布局完成后再展示最新剪贴板。 */
    private fun scheduleClipboardNoticeRetry(preferredCode: String? = null) {
        if (clipboardNoticeRetryPending) return
        clipboardNoticeRetryPending = true
        val delays = longArrayOf(80L, 180L, 360L, 700L, 1_200L, 1_800L)
        fun retry(index: Int) {
            if (index >= delays.size) {
                clipboardNoticeRetryPending = false
                AppLog.info("[CLIPBOARD_NOTICE] retry exhausted while candidate bar stayed hidden")
                return
            }
            clipboardNoticeHandler.postDelayed({
                if (!isInputViewShown || shownPreedit.isNotEmpty()) {
                    clipboardNoticeRetryPending = false
                    return@postDelayed
                }
                val bar = panel?.bar
                if (bar?.isAttachedToWindow == true && bar.isShown) {
                    clipboardNoticeRetryPending = false
                    AppLog.info("[CLIPBOARD_NOTICE] candidate bar became visible; retrying latest content")
                    showLatestClipboardNotice(preferredCode)
                } else retry(index + 1)
            }, delays[index])
        }
        retry(0)
    }

    private val clipboardPhoneListener = ClipboardManager.OnPrimaryClipChangedListener {
        // 只在系统真正发出剪贴板变化事件时放行相同文本；重新打开键盘的重复读取不会重新提示。
        clipboardNoticeEventPending = true
        // ClipboardWatcher 已独立注册系统变化监听器并负责收录；这里仅处理提示和列表刷新。
        // 避免同一剪贴板事件被两个监听器重复 capture。
        // Excel 等表格应用会连续替换系统剪贴板内容；保持剪贴板页打开时同步更新记录。
        panel?.refreshClipboard()
        if (isInputViewShown && shownPreedit.isEmpty()) {
            showLatestClipboardNotice()
            // 新事件取代旧轮询，避免快速复制时堆积多个延迟任务并重复读取/刷新。
            clipboardEventHandler.removeCallbacks(clipboardEventPoll)
            clipboardEventPollIndex = 0
            clipboardEventHandler.postDelayed(clipboardEventPoll, clipboardEventPollDelays[clipboardEventPollIndex++])
        } else if (isInputViewShown) {
            // 用户正在组句时不覆盖输入内容；记录事件，等 preedit 清空后再显示最新剪贴板。
            clipboardEventHandler.removeCallbacks(clipboardEventPoll)
            clipboardNoticePending = true
        } else {
            clipboardEventHandler.removeCallbacks(clipboardEventPoll)
        }
    }

    /** 短信验证码只通过本机广播送到候选条；短信正文不进入输入法服务。 */
    /** 验证码仓库监听常驻输入法服务生命周期；键盘隐藏时仍接收，显示时才刷新候选提示。 */
    private val verifyCodeStoreListener: (VerifyCode) -> Unit = { code ->
        if (isInputViewShown && shownPreedit.isEmpty()) showLatestClipboardNotice(preferredCode = code.code, preferredVerifyCode = code)
        else if (isInputViewShown) { pendingClipboardNoticeCode = code.code; clipboardNoticePending = true }
    }

    private val smsCodeListener = object : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            val rawCode = intent.getStringExtra(SmsCodeReceiver.EXTRA_CODE)
            val code = rawCode?.takeIf { it.matches(Regex("\\d{4,6}")) }
            if (code == null) {
                AppLog.warn("[SMS_CODE_DIAG] code-ready listener received invalid payload present=${rawCode != null} length=${rawCode?.length ?: 0}")
                return
            }
            val visible = isInputViewShown
            val emptyPreedit = shownPreedit.isEmpty()
            AppLog.info("[SMS_CODE_DIAG] code-ready listener received length=${code.length} inputViewShown=$visible emptyPreedit=$emptyPreedit")
            if (visible && emptyPreedit) showLatestClipboardNotice(preferredCode = code)
            else if (visible) {
                pendingClipboardNoticeCode = code
                clipboardNoticePending = true
                AppLog.info("[SMS_CODE_DIAG] notice deferred until composition ends")
            } else AppLog.info("[SMS_CODE_DIAG] notice deferred by input state")
        }
    }

    /**
     * 键盘每次打开都直接读取系统剪贴板最新文本，不依赖面板打开时才开始监听。
     * 短信验证码优先按验证码样式展示；普通文本作为剪贴板快捷上屏入口。
     */
    private fun showLatestClipboardNotice(preferredCode: String? = null, preferredVerifyCode: VerifyCode? = null) {
        val bar = panel?.bar
        if (bar == null) {
            AppLog.debug("[CLIPBOARD_NOTICE] skip: candidate bar missing panel=${panel != null} panelKind=${activePanelState}")
            return
        }
        // 剪贴板/常用语列表本身就是当前内容，不允许启动/焦点切换时的历史提示覆盖工具栏。
        if (isClipboardPanel()) {
            bar.clearNotice()
            return
        }
        if (shownPreedit.isNotEmpty()) {
            // 输入法从后台重新显示时，旧 InputConnection 的 preedit 可能尚未清空。
            // 此时不能丢掉后台接收器持久化的验证码，等本轮组句结束后再补显。
            val prefs = getSharedPreferences("settings", MODE_PRIVATE)
            val storedCode = prefs.getString(SmsCodeReceiver.KEY_LATEST, null)
                ?.takeIf { it.matches(Regex("\\d{4,6}")) }
            val storedAt = prefs.getLong(SmsCodeReceiver.KEY_LATEST_AT, 0L)
            val storedFresh = storedCode != null && storedAt > 0L &&
                (System.currentTimeMillis() - storedAt) in 0L..(10L * 60L * 1000L)
            val deferredCode = preferredCode ?: storedCode.takeIf { storedFresh }
            if (deferredCode != null) {
                pendingClipboardNoticeCode = deferredCode
                clipboardNoticePending = true
                AppLog.info("[SMS_CODE_DIAG] persisted code deferred until composition ends length=${deferredCode.length}")
            } else {
                AppLog.debug("[CLIPBOARD_NOTICE] skip: preedit not empty length=${shownPreedit.length}")
            }
            return
        }
        // 某些输入框切换/面板初始化期间 CandidateBarView 已创建但还未挂载到可见窗口；
        // 这种情况下不能提前记录 lastHash，否则窗口真正显示后同一条新剪贴板会被当成旧提示跳过。
        if (!bar.isAttachedToWindow || !bar.isShown) {
            AppLog.info("[CLIPBOARD_NOTICE] defer: attached=${bar.isAttachedToWindow} shown=${bar.isShown} visibility=${bar.visibility} size=${bar.width}x${bar.height} preferredCode=${preferredCode != null}")
            scheduleClipboardNoticeRetry(preferredCode)
            return
        }

        val manager = getSystemService(ClipboardManager::class.java)
        val clip = runCatching { manager?.primaryClip }
            .onFailure { AppLog.warn("[CLIPBOARD_NOTICE] primaryClip read failed: ${it.javaClass.simpleName}") }
            .getOrNull()
        val description = clip?.description
        val sensitive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true
        AppLog.info("[CLIPBOARD_NOTICE] clipPresent=${clip != null} itemCount=${clip?.itemCount ?: -1} timestamp=${description?.timestamp ?: -1L} sensitive=$sensitive preferredCode=${preferredCode != null}")

        val noticePrefs = getSharedPreferences("settings", MODE_PRIVATE)
        val storedCode = noticePrefs.getString(SmsCodeReceiver.KEY_LATEST, null)
            ?.takeIf { it.matches(Regex("\\d{4,6}")) }
        val storedAt = noticePrefs.getLong(SmsCodeReceiver.KEY_LATEST_AT, 0L)
        val storedCodeFresh = storedCode != null && storedAt > 0L &&
            (System.currentTimeMillis() - storedAt) in 0L..(10L * 60L * 1000L)
        if (storedCode != null && !storedCodeFresh) {
            noticePrefs.edit().remove(SmsCodeReceiver.KEY_LATEST)
                .remove(SmsCodeReceiver.KEY_LATEST_AT).apply()
            AppLog.info("[SMS_CODE_DIAG] discarded expired stored code")
        }
        // 动态广播只在输入法服务存活时可达；接收器持久化的短期验证码在下次显示时补取。
        val codeForNotice = preferredVerifyCode?.code ?: preferredCode ?: storedCode.takeIf { storedCodeFresh }

        // 敏感剪贴板不能回退显示历史中的旧内容；可信的短信验证码允许直接显示。
        if (codeForNotice == null && clip != null && (sensitive || clip.itemCount <= 0)) {
            clipboardNoticeEventPending = false
            AppLog.info("[CLIPBOARD_NOTICE] clear: sensitive=$sensitive itemCount=${clip.itemCount}")
            bar.clearNotice()
            return
        }
        val item = clip?.takeIf { !sensitive && it.itemCount > 0 }?.getItemAt(0)
        val systemText = runCatching { item?.coerceToText(this)?.toString()?.trim() }
            .onFailure { AppLog.warn("[CLIPBOARD_NOTICE] text conversion failed: ${it.javaClass.simpleName}") }
            .getOrNull()?.takeIf { it.isNotEmpty() }
        AppLog.debug("[CLIPBOARD_NOTICE] system text length=${systemText?.length ?: 0}")

        // 系统 primaryClip 是当前剪贴板的唯一实时来源；历史列表可能因 ROM 时间戳异常、
        // JNI 写入延迟或同步排序而暂时停留在旧条目，因此只能作为系统读取失败时的兜底。
        val settings = Settings.load(this)
        val historyText = if (settings.recordClipboard) {
            runCatching {
                app.qingjian.inputmethod.core.store.ClipboardStore
                    .list(this, settings.clipboardLimit)
                    .firstOrNull()?.text?.trim()
            }.getOrNull()?.takeIf { it.isNotEmpty() }
        } else null
        val text = codeForNotice?.trim()?.takeIf { it.isNotEmpty() }
            ?: systemText
            ?: historyText
        val source = when {
            codeForNotice != null -> "sms_persisted_or_broadcast"
            systemText != null -> "system_primary_clip"
            historyText != null -> "history_fallback"
            else -> "none"
        }
        AppLog.info("[CLIPBOARD_NOTICE] selected source=$source length=${text?.length ?: 0} historyLength=${historyText?.length ?: 0}")
        if (text.isNullOrEmpty()) {
            clipboardNoticeEventPending = false
            AppLog.info("[CLIPBOARD_NOTICE] clear: no usable text")
            bar.clearNotice()
            return
        }

        val clipTimestamp = description?.timestamp ?: 0L
        val contentHash = java.security.MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val lastHash = noticePrefs.getString("clipboard_notice_last_hash", null)
        val lastTimestamp = noticePrefs.getLong("clipboard_notice_last_timestamp", 0L)
        // 提示是否已显示由持久化指纹判断，不再依赖提示 View 是否仍在屏幕上。
        // 新的系统剪贴板事件可放行相同文本（例如再次复制同一个验证码）；普通重开/延迟重试则跳过。
        // SMS receiver 与通知监听可能在短时间内重复触发同一码；单独按验证码内容去重，保留当前 UI。
        if (codeForNotice != null) {
            val previousCode = noticePrefs.getString("sms_notice_last_code", null)
            val previousAt = noticePrefs.getLong("sms_notice_last_at", 0L)
            val now = System.currentTimeMillis()
            if (previousCode == codeForNotice && now - previousAt in 0L..8_000L) {
                AppLog.info("[SMS_CODE_DIAG] duplicate notice suppressed length=${codeForNotice.length}")
                return
            }
            noticePrefs.edit().putString("sms_notice_last_code", codeForNotice).putLong("sms_notice_last_at", now).apply()
        }
        val sameClipboardContent = lastHash == contentHash &&
            (clipTimestamp <= 0L || clipTimestamp == lastTimestamp)
        if (codeForNotice == null && sameClipboardContent && !clipboardNoticeEventPending) {
            // 同一条剪贴板内容只提示一次。输入法窗口重建后不补显旧内容；
            // 只有系统再次发出新的剪贴板变更事件，才允许相同文本重新提示。
            AppLog.info("[CLIPBOARD_NOTICE] duplicate suppressed: already shown; reopen must stay silent source=$source length=${text.length}")
            return
        }
        // 结构化内容只显示类型提示；Wi-Fi 密码、路由器管理密码和设备标识不会展示或写入日志。
        val smartAction = codeForNotice?.let { ScanContent.ClipboardAction.SmsCode(it) }
            ?: ScanContent.detectClipboardAction(text)
        val notice = when (smartAction) {
            is ScanContent.ClipboardAction.Wifi -> "发现 Wi-Fi「" + smartAction.credentials.ssid + "」，点击连接"
            is ScanContent.ClipboardAction.Url -> "发现网址，点击打开"
            is ScanContent.ClipboardAction.SmsCode -> "发现短信验证码：" + smartAction.code + (preferredVerifyCode?.sender?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") + "，点击填入"
            is ScanContent.ClipboardAction.Phone -> "发现电话号码：" + smartAction.number + "，点击选择拨号或短信"
            is ScanContent.ClipboardAction.Phones -> "发现 " + smartAction.numbers.size + " 个电话号码，点击选择号码"
            null -> text
        }
        // 验证码与剪贴板提示持续显示，不再 5 秒自动收起。
        bar.showPersistentNotice(notice) {
            when (val action = smartAction) {
                is ScanContent.ClipboardAction.Wifi -> startActivity(
                    Intent(this, WifiJoinActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        putExtra(WifiJoinActivity.EXTRA_SSID, action.credentials.ssid)
                        putExtra(WifiJoinActivity.EXTRA_PASSWORD, action.credentials.password)
                        putExtra(WifiJoinActivity.EXTRA_SECURITY, action.credentials.security)
                        putExtra(WifiJoinActivity.EXTRA_HIDDEN, action.credentials.hidden)
                    },
                )
                is ScanContent.ClipboardAction.Url -> runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(action.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure {
                    Toast.makeText(this, "无法打开此网址", Toast.LENGTH_SHORT).show()
                }
                is ScanContent.ClipboardAction.SmsCode -> { commitText(action.code); CodeStore.markUsed(this, action.code) }
                is ScanContent.ClipboardAction.Phone -> openPhoneActions(listOf(action.number))
                is ScanContent.ClipboardAction.Phones -> openPhoneActions(action.numbers)
                null -> commitText(text)
            }
        }
        if (codeForNotice == null) clipboardNoticeEventPending = false
        if (codeForNotice != null && noticePrefs.getString(SmsCodeReceiver.KEY_LATEST, null) == codeForNotice) {
            noticePrefs.edit().remove(SmsCodeReceiver.KEY_LATEST)
                .remove(SmsCodeReceiver.KEY_LATEST_AT).apply()
            AppLog.info("[SMS_CODE_DIAG] persisted code consumed by visible notice")
        }
        AppLog.info("[CLIPBOARD_NOTICE] displayed source=$source length=${text.length} attached=${bar.isAttachedToWindow} shown=${bar.isShown}")
        noticePrefs.edit()
            .putLong("clipboard_notice_last_timestamp", clipTimestamp)
            .putString("clipboard_notice_last_hash", contentHash)
            .apply()
    }

    private fun openPhoneActions(numbers: List<String>) {
        val valid = numbers.distinct().filter { ScanContent.extractPhones(it).singleOrNull() == it }
        if (valid.isEmpty()) return
        // 当前正在剪贴板页时复用页内 PopupWindow；号码卡片出现不应关闭输入法或切走面板。
        if (panel?.showPhoneActions(valid) == true) return
        startActivity(Intent(this, SmartActionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putStringArrayListExtra(SmartActionActivity.EXTRA_NUMBERS, ArrayList(valid))
        })
    }

    /** 短信验证码开关变化时只刷新常用功能图标，不重建输入法窗口。 */
    private val smsStateListener = object : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            panel?.refreshFunctions()
        }
    }

    /** 视频背景设置变化只更新现有背景层，绝不重建输入视图或当前设置面板。 */
    private val dynamicBackgroundListener = object : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            panel?.refreshDynamicBackground()
            panel?.refreshKeyEffects()
            panel?.bar?.refreshVoiceEffects()
            panel?.refreshFunctions()
        }
    }

    /** Voice animation preferences are a separate SharedPreferences file, so observe them directly. */
    private val voiceAnimationSettingsListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == app.qingjian.inputmethod.panel.VoicePanel.PREF_STYLE ||
                key == app.qingjian.inputmethod.panel.VoicePanel.PREF_SPECTRUM_GRADIENT
            ) {
                panel?.bar?.refreshVoiceEffects()
            }
        }

    /** 扫码 Activity 将识别结果发回当前输入法服务，由当前 InputConnection 直接上屏。 */
    /** Wi-Fi / 网址扫码结果复用验证码提示栏，持续显示直到用户点击或被新内容替换。 */
    private fun showScanActionNotice(value: String) {
        val bar = panel?.bar ?: return
        val wifi = ScanContent.parseWifi(value)
        if (wifi != null) {
            bar.showPersistentNotice("发现 Wi-Fi「${wifi.ssid}」，点击加入") {
                startActivity(Intent(this, WifiJoinActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(WifiJoinActivity.EXTRA_SSID, wifi.ssid)
                    putExtra(WifiJoinActivity.EXTRA_PASSWORD, wifi.password)
                    putExtra(WifiJoinActivity.EXTRA_SECURITY, wifi.security)
                    putExtra(WifiJoinActivity.EXTRA_HIDDEN, wifi.hidden)
                })
            }
            return
        }
        val url = ScanContent.webUrl(value) ?: return
        bar.showPersistentNotice("发现网址，点击访问") {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure {
                android.widget.Toast.makeText(this, "无法打开此网址", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val scanResultListener = object : BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            val value = intent.getStringExtra(ScanPreferences.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
                ?: run { AppLog.warn("[SCAN_DIAG] result broadcast empty"); return }
            ensureScanResultInClipboard(value)
            commitScanResult(value, intent.getBooleanExtra(ScanPreferences.EXTRA_ENTER, false), 0)
            showScanActionNotice(value)
        }
    }

    /** 扫码结果独立补入系统剪贴板：即使编辑框暂不可用，也不丢失剪贴板记录。 */
    private fun ensureScanResultInClipboard(value: String) {
        runCatching {
            val clipboard = getSystemService(ClipboardManager::class.java)
            val current = clipboard?.primaryClip
            val currentText = current?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (currentText != value.trim()) {
                clipboard?.setPrimaryClip(ClipData.newPlainText("扫码结果", value))
                AppLog.info("[SCAN_DIAG] clipboard filled from scan result length=${value.length}")
            } else {
                AppLog.info("[SCAN_DIAG] clipboard already contains scan result; no duplicate")
            }
        }.onFailure { android.util.Log.w("QingjianScan", "Unable to fill system clipboard", it) }
    }

    /**
     * 悬浮扫码结果可能恰好落在宿主切换焦点、InputConnection 短暂为空的窗口期。
     * 不把第一次广播直接丢弃：短间隔重试，且每次先检查光标附近文本，避免重复上屏。
     */
    private fun commitScanResult(value: String, enter: Boolean, attempt: Int) {
        val connection = currentInputConnection
        if (connection == null) {
            if (attempt < SCAN_COMMIT_RETRIES) {
                AppLog.warn("[SCAN_DIAG] InputConnection unavailable; retry scan commit attempt=${attempt + 1}")
                Handler(mainLooper).postDelayed({ commitScanResult(value, enter, attempt + 1) }, SCAN_COMMIT_RETRY_MS)
            } else {
                AppLog.error("[SCAN_DIAG] scan commit abandoned: InputConnection stayed null")
            }
            return
        }
        AppLog.info("[SCAN_DIAG] result received length=${value.length} editor=${currentInputEditorInfo?.packageName} field=${currentInputEditorInfo?.fieldId} connection=${connection.javaClass.simpleName}")
        val before = runCatching { connection.getTextBeforeCursor(10000, 0)?.toString().orEmpty() }.getOrDefault("")
        val selected = runCatching { connection.getSelectedText(0)?.toString().orEmpty() }.getOrDefault("")
        val after = runCatching { connection.getTextAfterCursor(10000, 0)?.toString().orEmpty() }.getOrDefault("")
        // 只按完整码边界去重，不把长串中的短后缀误判为重复。
        fun isCodeChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '-' || ch == '_' || ch == '.'
        fun containsWholeCode(source: String): Boolean {
            var from = 0
            while (from <= source.length - value.length) {
                val found = source.indexOf(value, from)
                if (found < 0) return false
                val end = found + value.length
                val leftBoundary = found == 0 || !isCodeChar(source[found - 1])
                val rightBoundary = end == source.length || !isCodeChar(source[end])
                if (leftBoundary && rightBoundary) return true
                from = found + 1
            }
            return false
        }
        val fieldAlreadyHasCode = containsWholeCode(before + selected + after)
        if (fieldAlreadyHasCode) {
            AppLog.info("[SCAN_DIAG] duplicate scan ignored fieldMatch=true editor=${currentInputEditorInfo?.packageName}")
            return
        }

        // 扫码是外部文本注入，不走 Composer 的编辑历史快照。
        // 微信输入框、Excel 单元格等宿主对文本快照支持不一致，直接 commitText 并隔离 Binder 异常。
        val committed = runCatching { connection.commitText(value, 1) }
            .onFailure { AppLog.error("[SCAN_DIAG] commitText threw editor=${currentInputEditorInfo?.packageName}: ${it.javaClass.simpleName}") }
            .getOrDefault(false)
        if (!committed) {
            if (attempt < SCAN_COMMIT_RETRIES) {
                AppLog.warn("[SCAN_DIAG] host rejected scan text; retry attempt=${attempt + 1} editor=${currentInputEditorInfo?.packageName}")
                Handler(mainLooper).postDelayed({ commitScanResult(value, enter, attempt + 1) }, SCAN_COMMIT_RETRY_MS)
            } else {
                AppLog.error("[SCAN_DIAG] scan commit failed after retries editor=${currentInputEditorInfo?.packageName}")
            }
            return
        }

        if (enter) {
            val newlineCommitted = runCatching { connection.commitText("\n", 1) }.getOrDefault(false)
            if (!newlineCommitted) runCatching {
                connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            }
        }
    }

    private companion object {
        const val SCAN_COMMIT_RETRIES = 10
        const val SCAN_COMMIT_RETRY_MS = 220L
    }

    private var neon: NeonEdgeView? = null

    /** 同步的事件：键盘边缘亮灯，收到内容后开着的剪贴板面板重读。 */
    private val syncListener = object : ClipboardSync.Listener {
        override fun onSyncEvent(type: String, event: JSONObject) {
            val glow = neon?.takeIf { ClipboardSync.neonEnabled(this@QingjianInputMethodService) }
            when (type) {
                "started" -> glow?.start()
                "progress" -> glow?.speed(event.optLong("speed"))
                "finished" -> {
                    glow?.finish(true)
                    AppLog.info("[CLIPBOARD_SYNC_UI] receive finished hasText=${!event.isNull("text")} panel=${panel?.openPanel} active=$activePanelState")
                    panel?.refreshClipboard()
                }
                "failed" -> glow?.finish(false)
            }
        }
    }

    /** AI 整段替换前保存的原文与光标位置，仅保留最近一次，供撤销使用。 */
    private var aiReplacementUndo: Pair<String, Int>? = null

    /** 浮在键盘上方接管打字的编辑条（常用语编辑框、快捷翻译）；null 是没开。 */
    private var editor: FloatingEditor? = null

    private lateinit var quickTranslate: QuickTranslate
    private var clipboardTranslationEngine: TranslationEngine? = null

    /** 语音输入：长按空格、工具栏话筒、全面屏底栏的语音键都进它。 */
    private lateinit var voice: VoiceInput
    private val smartInfo by lazy { SmartInfoProvider(this) }
    private var smartInfoSequence = 0
    private var localAiSuggestionSequence = 0
    /** 外部粘贴后暂停候选栏之外的本地 AI 联想，直到用户重新敲入文字。 */
    private var suppressLocalAiUntilTyping = false

    /** 返回键关了面板，它的抬起也要吞掉。 */
    private var backConsumed = false

    /** 自己写设置（拖完高度）时不重建键盘。 */
    private var writingSettings = false

    override fun writeSettings(block: () -> Unit) {
        writingSettings = true
        try {
            block()
        } finally {
            writingSettings = false
        }
    }

    /** 设置页改了就重建键盘，开着键盘能马上看到。 */
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        // 剪贴板面板内的开关也保存在 Settings.preferences 中，但它不是键盘布局设置。
        // 若按通用设置变更逻辑重建 InputView，正在显示的面板会被销毁并退回键盘。
        // 因此这类面板状态只持久化，不触发整套输入法视图重建。
        if (key == Settings.KEY_CLIPBOARD_PASTE_ENTER ||
            key == Settings.KEY_CLIPBOARD_PASTE_NEXT_CELL ||
            key == SmsCodeReceiver.KEY_ENABLED ||
            key == Settings.KEY_CANDIDATE_TEXT_COLOR ||
            key == Settings.KEY_KEYBOARD_TEXT_COLOR ||
            key == Settings.KEY_CANDIDATE_FONT_SIZE ||
            key == Settings.KEY_KEY_FONT_SIZE ||
            key == Settings.KEY_CANDIDATE_FONT_WEIGHT ||
            key == Settings.KEY_KEYBOARD_FONT_WEIGHT ||
            key == Settings.KEY_CANDIDATE_TEXT_PRESET ||
            key == Settings.KEY_KEYBOARD_TEXT_PRESET ||
            key == Settings.KEY_CANDIDATE_SELECTION_EFFECT ||
            key == Settings.KEY_CANDIDATE_SELECTION_COLOR ||
            key == Settings.KEY_CANDIDATE_ENTRY_EFFECT ||
            key == Settings.KEY_AI_LOADING_EFFECT ||
            key == "text_effect_sync_targets"
        ) return@OnSharedPreferenceChangeListener
        contacts.sync()
        if (!writingSettings) setInputView(createInputViewForRebuild())
    }

    /** 通讯录里的名字（设置里开了才读）。 */
    private lateinit var contacts: ContactsSync

    override fun onCreate() {
        super.onCreate()
        AppLog.info("ime create")
        CodeStore.addListener(verifyCodeStoreListener)
        KeySounds.preload(this)
        engine = Engine(this) {
            composer.onEngineReady()
            cloud.sync()
            cloud.syncVoice()
            contacts.sync()
        }
        contacts = ContactsSync(this, engine)
        cloud = CloudServices(this, engine)
        aiExpression = AiExpressionGenerator(this)
        aiChat = AiChatGenerator(this)
        candidateReranker = CandidateContextReranker(this)
        composer = Composer(engine, this)
        tokens = TokenMemory(this)
        if (BuildConfig.DEBUG) {
            tokens.selfTest().forEach { AppLog.warn("[TOKEN_MEMORY_TEST] $it") }
            app.qingjian.inputmethod.service.input.englishComposerSelfTest().forEach {
                AppLog.warn("[EnglishComposerTest] $it")
            }
        }
        ngramStore = NgramStore(this)
        ngramHandler.post {
            runCatching { ngramStore.loadSeedIfEmpty(); ngramStore.prune() }
                .onFailure { AppLog.warn("[NGRAM] seed initialization failed: ${it.javaClass.simpleName}") }
        }
        quickTranslate = QuickTranslate(engine) { currentInputConnection }
        voice = VoiceInput(this, engine, this)
        Settings.load(this).let { settings ->
            composer.restoreLanguages(
                Language.of(settings.language, Language.CHINESE),
                Language.of(settings.partner, Language.ENGLISH),
            )
        }
        Settings.preferences(this).registerOnSharedPreferenceChangeListener(settingsListener)
        getSharedPreferences("voice", MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(voiceAnimationSettingsListener)
        val smsFilter = IntentFilter(SmsCodeReceiver.ACTION_CODE_READY)
        // 动态广播仅允许本应用接收方处理，兼容 Android 8+，避免旧系统默认导出带来的伪造广播风险。
        ContextCompat.registerReceiver(this, smsCodeListener, smsFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(
            this,
            smsStateListener,
            IntentFilter(app.qingjian.inputmethod.sms.SmsCodeSettingsActivity.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val scanFilter = IntentFilter(ScanPreferences.ACTION_RESULT)
        ContextCompat.registerReceiver(this, scanResultListener, scanFilter, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(
            this,
            dynamicBackgroundListener,
            IntentFilter(app.qingjian.inputmethod.background.DynamicBackgroundActivity.ACTION_SETTINGS_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        cloud.start()
        clipboardWatcher.start()
        getSystemService(ClipboardManager::class.java)?.addPrimaryClipChangedListener(clipboardPhoneListener)
        ClipboardSync.addListener(syncListener)
        ClipboardSync.apply(this)
    }

    override fun onDestroy() {
        AppLog.info("ime destroy")
        CodeStore.removeListener(verifyCodeStoreListener)
        panel?.destroyFloatingCandidateWindow()
        ngramPredictionSequence++
        clipboardWatcher.stop()
        clipboardNoticeHandler.removeCallbacksAndMessages(null)
        clipboardEventHandler.removeCallbacks(clipboardEventPoll)
        getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(clipboardPhoneListener)
        contacts.stop()
        ClipboardSync.removeListener(syncListener)
        Settings.preferences(this).unregisterOnSharedPreferenceChangeListener(settingsListener)
        getSharedPreferences("voice", MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(voiceAnimationSettingsListener)
        runCatching { unregisterReceiver(smsCodeListener) }
        runCatching { unregisterReceiver(smsStateListener) }
        runCatching { unregisterReceiver(scanResultListener) }
        runCatching { unregisterReceiver(dynamicBackgroundListener) }
        candidateRerankHandler.removeCallbacksAndMessages(null)
        LocalAiModelManager.releaseRuntime()
        KeySounds.release()
        phraseMemoryHandler.removeCallbacksAndMessages(null)
        phraseMemoryThread.quitSafely()
        // 保留队列中已经确认的个人学习写入；先排入 close，再安全退出后台线程。
        if (::ngramStore.isInitialized) ngramHandler.post { ngramStore.close() }
        ngramThread.quitSafely()
        candidateRerankSequence++
        localAiSuggestionSequence++
        stopQuickAiLoading(clearText = true)
        cloud.stop()
        engine.close()
        cursorGlowOverlay?.destroy()
        cursorGlowOverlay = null
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        // 同一宿主页面的数字字段切换可能让系统再次请求输入视图。
        // 非显式重建时直接返回现有 View，保留九宫格布局、面板滚动和动画状态。
        val numericOwner = currentInputEditorInfo?.packageName
        if (!forceInputViewRebuild && ::composer.isInitialized &&
            composer.page == Composer.Page.NUMBERS &&
            numericOwner != null && numericOwner == numberPageOwnerPackage &&
            this.panel != null
        ) {
            AppLog.info("[NUMERIC_LIFECYCLE] reuse existing InputPanel editor=$numericOwner panelId=" + System.identityHashCode(this.panel!!))
            this.panel?.retainNumericKeyboard()
            return panelGlowFrame ?: this.panel!!.view
        }
        // 输入法窗口本身必须透明，否则视频 TextureView 的半透明画面会与系统主题底色混合，
        // 造成候选栏、键盘与底部操作区仍像覆盖着一层纯主题色。
        window?.window?.setBackgroundDrawableResource(android.R.color.transparent)
        val viewBuildStartedAt = android.os.SystemClock.elapsedRealtime()
        // 键盘重建，开着的语音面板跟着没了
        voice.cancel()
        val target = game.target()
        AppLog.info("create input view${if (target != null) " (game keyboard)" else ""}")
        val gameSettings = target?.let { GameKeyboard.load(this) }
        val settings = Settings.load(this).let { settings ->
            gameSettings ?: return@let settings
            settings.copy(heightPercent = gameSettings.size.heightPercent, fullscreenAdapt = false)
        }
        composer.layout = settings.layout
        composer.traditional = settings.traditional
        composer.keepChinese = settings.keepChinese
        composer.shuangpinScheme = settings.shuangpinScheme
        composer.shuangpinRawPreedit = settings.shuangpinRawPreedit
        composer.wubiMixed = settings.wubiMixed
        composer.options = settings.inputOptions.let { options ->
            if (gameSettings?.glosses == false) options.copy(learningLanguage = InputOptions.LEARNING_OFF) else options
        }
        composer.englishCandidates = settings.englishCandidates
        engine.setAppearance(settings.theme, settings.candidateFontSize / 20f, settings.candidateFontWeight.weight)
        // 云配置由 Engine.onReady 与 CloudServices 配置监听器同步；这里不再重复解密/装配，
        // 避免输入法首次显示键盘时在主线程做额外配置工作。
        // 布局没变时 layout 的 setter 不会重设方案，双拼方案、混输这些改了也得补上
        composer.applyScheme()
        val panelToRestore = reopenPanel ?: activePanelState?.takeIf { it != PanelKind.VOICE }
        AppLog.info("[CLIPBOARD_LIFECYCLE] createInputView oldPanel=${this.panel?.openPanel} active=$activePanelState reopen=$reopenPanel restore=$panelToRestore oldPanelId=${this.panel?.let { System.identityHashCode(it) }}")
        // InputView 重建时先移除旧 InputPanel 持有的系统悬浮候选窗，避免旧窗口残留在新键盘上方。
        this.panel?.destroyFloatingCandidateWindow()
        val panel = InputPanel(
            this, settings, this,
            stripSource = { highlighted, dark, visibleWidth -> engine.renderStrip(highlighted, dark, visibleWidth) },
            keyboardListener = this,
            actions = this,
            onBottomAction = ::onBottomAction,
            onCloudSelect = { composer.select(originalCandidateIndex(it)) },
            onGenerateAiExpression = { source, callback -> aiExpression.generate(source, callback) },
            aiChatGenerator = aiChat,
            onCancelAiExpression = aiExpression::cancelCurrentRequest,
            floating = target != null,
            onAnyPanelTouch = voice::finishFromPanelTap,
        )
        this.panel = panel
        showKeyboard()
        // 延后到首帧之后同步设置，既保留 cloudPredict 等开关的即时生效，也不阻塞键盘首屏显示。
        Handler(mainLooper).post { if (engine.ready) cloud.sync(settings) }
        showSideItems(emptyList())
        panelToRestore?.let(panel::open)
        reopenPanel = null
        game.wrap(target, settings, gameSettings, panel.view)?.let { frame ->
            panelGlowFrame = null
            neon = null
            return frame
        }
        val glowFrame = PanelEdgeHighlightView(this, panel.view)
        panelGlowFrame = glowFrame
        val glow = NeonEdgeView(this)
        neon = glow
        panel.addOverlay(glow)
        AppLog.info("input view ready in ${android.os.SystemClock.elapsedRealtime() - viewBuildStartedAt}ms engineReady=${engine.ready}")
        return glowFrame
    }

    /** 游戏键盘不进横屏的全屏编辑（那会盖住游戏），其余照系统的判断。 */
    override fun onEvaluateFullscreenMode(): Boolean = game.target() == null && super.onEvaluateFullscreenMode()

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        game.computeInsets(outInsets, window.window?.decorView?.height)
        // 外框顶部的光晕不应让宿主应用额外上移；只按内框内容顶部计算可见区域。
        panelGlowFrame?.let { frame ->
            val location = IntArray(2)
            frame.getLocationInWindow(location)
            val contentTop = location[1] + frame.contentTopInset
            if (contentTop > 0) {
                outInsets.contentTopInsets = contentTop
                outInsets.visibleTopInsets = contentTop
            }
        }
    }

    override val editorPackage: String? get() = currentInputEditorInfo?.packageName

    override fun rebuild() {
        closePanel()
        setInputView(createInputViewForRebuild())
        updateFullscreenMode()
    }

    override fun hide() = onHideKeyboard()

    override val gameKeyboard: Boolean? get() = game.enabledHere

    override fun toggleGameKeyboard() = game.toggle()

    /** 深浅色跟着系统变。 */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        setInputView(createInputViewForRebuild())
    }

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        AppLog.info("[IME_LIFECYCLE] onStartInput restarting=$restarting next=${attribute.packageName}/${attribute.fieldId} inputType=${attribute.inputType} previous=${lastInputEditorPackage}/${lastInputEditorFieldId} panelId=${panel?.let { System.identityHashCode(it) }} page=${if (::composer.isInitialized) composer.page else "uninitialized"}")
        // 输入目标变化时清除旧输入框里的 AI 动画，防止异步结果写入新输入框。
        stopQuickAiLoading(clearText = true)
        // 在系统切换 InputConnection 前取消语音会话，防止迟到 AI 回复写入新输入框。
        voice.cancel()
        super.onStartInput(attribute, restarting)
        // 同一密码编辑过程可能因系统重启 InputConnection；此时保留本地 commitText 明文。
        val wasPasswordEchoEnabled = passwordEchoEnabled
        val passwordCursorBeforeRestart = passwordGuard.cursor
        val samePasswordRestart = restarting && passwordEchoEnabled && PasswordGuard.isPassword(attribute) &&
            lastInputEditorPackage == attribute.packageName && lastInputEditorFieldId == attribute.fieldId
        runCatching { currentInputConnection?.finishComposingText() }
        passwordComposing.setLength(0)
        if (!samePasswordRestart) passwordCommitted.setLength(0)
        passwordEchoEnabled = PasswordGuard.isPassword(attribute)
        passwordGuard.begin(passwordEchoEnabled)
        if (samePasswordRestart && passwordCommitted.isNotEmpty()) {
            passwordGuard.mirrorFrom(passwordCommitted)
            passwordGuard.setCursor(passwordCursorBeforeRestart)
        }
        if (::composer.isInitialized) {
            if (passwordEchoEnabled) {
                composer.resetEnglishComposer()
                composer.englishCandidates = false
            } else if (wasPasswordEchoEnabled) {
                composer.resetEnglishComposer()
                composer.englishCandidates = Settings.load(this).englishCandidates
            }
        }
        pairSelectionStart = -1 // 不把上一个编辑器的绝对光标位置带入新输入框
        ngramPredictionSequence++
        lastNgramContext = null
        lastNgramSuggestionCount = 0
        val nextEditorPackage = attribute.packageName
        val nextFieldId = attribute.fieldId
        if (nextEditorPackage != numberPageOwnerPackage) {
            skipNextNumericWindowShowAnimation = false
        }
        if (nextEditorPackage != sameEditorFinishPackage) {
            sameEditorFinishPackage = null
            sameEditorFinishAtMs = 0L
        }
        val previousEditorPackage = lastInputEditorPackage
        val previousFieldId = lastInputEditorFieldId
        // 同应用数字页切换字段：复用现有 Composer/键盘，避免 abandon、语言选择与智能候选重置。
        // 不包含密码/隐私框；跨应用仍走完整生命周期。
        val numericInputHandoff = attribute.wantsNumbers() &&
            previousEditorPackage == attribute.packageName &&
            composer.page == Composer.Page.NUMBERS &&
            numberPageOwnerPackage == attribute.packageName &&
            !attribute.wantsPrivacy() && !attribute.wantsPasswordSuggestions()
        AppLog.info(
            "[NUMERIC_LIFECYCLE] startInputState page=${composer.page} owner=$numberPageOwnerPackage " +
                "previous=$previousEditorPackage/$previousFieldId next=$nextEditorPackage/$nextFieldId " +
                "restarting=$restarting inputType=0x${Integer.toHexString(attribute.inputType)}",
        )
        AppLog.info(
            "[IME_DIAG] startInput previous=$previousEditorPackage/$previousFieldId next=$nextEditorPackage/$nextFieldId " +
                "restarting=$restarting inputType=0x${Integer.toHexString(attribute.inputType)} " +
                "imeOptions=0x${Integer.toHexString(attribute.imeOptions)} private=${attribute.wantsPrivacy()} " +
                "password=${attribute.wantsPasswordSuggestions()} floating=${ScanPreferences.isFloating(this)} " +
                "prefixEditing=${ScanPreferences.isPrefixEditorActive()}",
        )
        val editingOwnScanPrefix = nextEditorPackage == packageName && ScanPreferences.isPrefixEditorActive()
        val editingClipboardSearch = nextEditorPackage == packageName && ClipboardPanel.isSearchEditorActive(this)
        val editingInternalEditor = editingOwnScanPrefix || editingClipboardSearch
        val targetChanged = previousEditorPackage != null &&
            (previousEditorPackage != nextEditorPackage || (previousFieldId != null && previousFieldId != nextFieldId))
        val editorClass = attribute.inputType and android.text.InputType.TYPE_MASK_CLASS
        val isFormEditor = editorClass == android.text.InputType.TYPE_CLASS_TEXT ||
            editorClass == android.text.InputType.TYPE_CLASS_NUMBER ||
            editorClass == android.text.InputType.TYPE_CLASS_PHONE ||
            editorClass == android.text.InputType.TYPE_CLASS_DATETIME
        // WebView/网页表单中的多个 HTML 输入框可能共用同一个 fieldId，
        // Tab、回车或脚本切焦点也不一定设置 IME_ACTION_NEXT。
        // 同一应用的文本、数字、电话和日期字段切换统一复用当前输入视图；
        // EditorInfo 与 Composer 仍按新字段更新，不沿用上一个输入框的输入模式。
        sameAppFieldHandoffPending = previousEditorPackage != null &&
            previousEditorPackage == nextEditorPackage &&
            (previousFieldId != nextFieldId || isFormEditor)
        if (targetChanged || attribute.wantsPrivacy() || attribute.wantsPasswordSuggestions()) {
            panel?.clearFloatingCandidates()
        }
        if (!restarting && !editingInternalEditor && targetChanged && ScanPreferences.isFloating(this)) {
            AppLog.info("[SCAN_DIAG] stop floating scanner: input target changed $previousEditorPackage/$previousFieldId -> $nextEditorPackage/$nextFieldId")
            // 直接停止已运行的前台悬浮服务；不要为了发送 ACTION_STOP 再 startService，
            // Android 12+ 可能因此触发前台服务启动限制并影响输入法生命周期。
            runCatching {
                stopService(Intent(this, ScanOverlayService::class.java))
            }.onFailure { AppLog.warn("[SCAN_DIAG] unable to stop floating scanner: ${it.message}") }
        }
        if (!editingInternalEditor) {
            lastInputEditorPackage = nextEditorPackage
            lastInputEditorFieldId = nextFieldId
        }
        quickAiSequence++
        // 在计算是否保留面板之前先确认数字页归属；部分宿主会在同页切换字段时
        // 先触发 onStartInput，再触发 onStartInputView，不能等到后面才登记 owner。
        if (composer.page == Composer.Page.NUMBERS &&
            previousEditorPackage != null &&
            previousEditorPackage == nextEditorPackage
        ) numberPageOwnerPackage = nextEditorPackage
        val keepActivePanel = shouldKeepActivePanel(attribute)
        if (activePanelState != null && !keepActivePanel) {
            AppLog.info(
                "active panel released: panel=$activePanelState owner=$activePanelEditorPackage " +
                    "next=${attribute.packageName}/${attribute.fieldId}, restarting=$restarting",
            )
            activePanelState = null
            activePanelEditorPackage = null
            clipboardPanelEditorPackage = null
            clipboardPanelOwnerFieldId = null
            panel?.close()
        } else if (keepActivePanel) {
            AppLog.info("active panel retained: panel=$activePanelState app=${attribute.packageName} field=${attribute.fieldId}")
        }
        hasActiveSelection = false
        updatePasswordWindowSecurity(passwordEchoEnabled)
        if (wasPasswordEchoEnabled && !passwordEchoEnabled) {
            panel?.bar?.show("", emptyList(), animateCandidates = false)
        }
        if (passwordEchoEnabled) {
            shownPreedit = ""
            shownCandidates = emptyList()
            candidateIndexMap = emptyList()
            candidateRerankSequence++
            candidateRerankRunnable?.let(candidateRerankHandler::removeCallbacks)
            candidateRerankRunnable = null
        }
        val passwordSuggestions = attribute.wantsPasswordSuggestions()
        // 密码框完全走 commitText 明文路径，不进入拼音组句或英文候选；邮箱等其他直输框行为不变。
        composer.directInput = attribute.wantsDirectInput() && !passwordSuggestions
        composer.suggestionsDisabled =
            attribute.inputType and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
        composer.plainPunctuation = attribute.wantsPlainPunctuation()
        composer.privateInput = attribute.wantsPrivacy() || passwordSuggestions
        enterLabel = attribute.enterLabel()
        panel?.keyboard?.enterLabel = enterLabel
        // 数字页归属已在 keepActivePanel 判断前登记，避免输入视图重建决策读到旧 owner。
        val preserveNumberPage = previousEditorPackage != null &&
            previousEditorPackage == nextEditorPackage &&
            composer.page == Composer.Page.NUMBERS
        if (!numericInputHandoff) {
            if (!(restarting && composer.resume())) composer.abandon(preservePage = preserveNumberPage)
        } else {
            AppLog.info("[NUMERIC_LIFECYCLE] startInput fastHandoff field=$nextFieldId")
        }
        if (passwordEchoEnabled) {
            if (passwordPreviousLanguage == null) passwordPreviousLanguage = composer.language
            composer.chooseLanguage(Language.ENGLISH)
            panel?.keyboard?.shift = ShiftState.OFF
        } else {
            passwordPreviousLanguage?.let { previous ->
                passwordPreviousLanguage = null
                composer.chooseLanguage(previous)
            }
        }
        if (attribute.wantsNumbers()) {
            // 同应用数字页交接保留原数字布局，不重复清智能候选/重建数字页。
            if (!numericInputHandoff) {
                localAiSuggestionSequence++
                panel?.showSmartSuggestions(emptyList()) {}
                composer.showNumbers()
            }
            numberPageOwnerPackage = nextEditorPackage
        } else if (previousEditorPackage != nextEditorPackage) {
            numberPageOwnerPackage = null
        } else if (composer.page != Composer.Page.NUMBERS) {
            numberPageOwnerPackage = null
        }
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        AppLog.info("[IME_LIFECYCLE] onStartInputView enter restarting=$restarting editor=${info.packageName}/${info.fieldId} inputType=${info.inputType} panelId=${panel?.let { System.identityHashCode(it) }} page=${if (::composer.isInitialized) composer.page else "uninitialized"} activePanel=$activePanelState")
        super.onStartInputView(info, restarting)

        // 同应用数字 → 数字字段交接的轻量路径：输入视图仍有效时只同步字段状态，
        // 保留数字键盘/侧栏，不触发设置、剪贴板、通讯录或云服务初始化。
        val samePackage = info.packageName == lastInputEditorPackage
        val numericHandoff = samePackage &&
            info.wantsNumbers() &&
            composer.page == Composer.Page.NUMBERS &&
            numberPageOwnerPackage == info.packageName &&
            panel != null &&
            panel?.stale() != true &&
            !PasswordGuard.isPassword(info)
        if (numericHandoff) {
            numberPageOwnerPackage = info.packageName
            enterLabel = info.enterLabel()
            panel?.keyboard?.enterLabel = editor?.enterLabel ?: enterLabel
            passwordEchoEnabled = PasswordGuard.isPassword(info)
            panel?.bar?.setPasswordMode(if (passwordEchoEnabled) passwordGuard else null)
            composer.directInput = info.wantsDirectInput() && !info.wantsPasswordSuggestions()
            composer.privateInput = info.wantsPrivacy() || info.wantsPasswordSuggestions()
            panel?.retainNumericKeyboard()
            runCatching {
                currentInputConnection?.requestCursorUpdates(
                    InputConnection.CURSOR_UPDATE_MONITOR or InputConnection.CURSOR_UPDATE_IMMEDIATE
                )
            }
            lastInputEditorFieldId = info.fieldId
            AppLog.info("[NUMERIC_LIFECYCLE] fastHandoff field=${info.fieldId}")
            return
        }

        // 同一次密码编辑的输入视图重启不能清空本地 commitText 明文。
        val wasPasswordEchoEnabled = passwordEchoEnabled
        val passwordCursorBeforeViewRestart = passwordGuard.cursor
        val stillSamePassword =
            restarting && passwordEchoEnabled && PasswordGuard.isPassword(info)
        passwordComposing.setLength(0)
        if (!stillSamePassword) passwordCommitted.setLength(0)
        passwordGuard.begin(PasswordGuard.isPassword(info))
        passwordEchoEnabled = PasswordGuard.isPassword(info)
        if (passwordEchoEnabled && stillSamePassword && passwordCommitted.isNotEmpty()) {
            passwordGuard.mirrorFrom(passwordCommitted)
            passwordGuard.setCursor(passwordCursorBeforeViewRestart)
        }
        if (::composer.isInitialized) {
            if (passwordEchoEnabled) {
                composer.resetEnglishComposer()
                composer.englishCandidates = false
            } else if (wasPasswordEchoEnabled) {
                composer.resetEnglishComposer()
                composer.englishCandidates = Settings.load(this).englishCandidates
            }
        }
        updatePasswordWindowSecurity(passwordEchoEnabled)
        AppLog.info(
            "start input view: ${info.packageName}, inputType 0x${Integer.toHexString(info.inputType)}, " +
                "imeOptions 0x${Integer.toHexString(info.imeOptions)}, restarting $restarting",
        )
        game.rememberLandscapeApp(info.packageName)
        // Keep plaintext echo active; CandidateBarView draws it directly without the capsule background.
        panel?.bar?.setPasswordMode(if (passwordEchoEnabled) passwordGuard else null)
        if (passwordEchoEnabled) {
            Handler(mainLooper).post { refreshPasswordEcho() }
        }
        val keepActivePanel = shouldKeepActivePanel(info)
        val customPickerHoldingPanel = getSharedPreferences("custom_animations", MODE_PRIVATE)
            .getBoolean("picker_in_progress", false) && activePanelState == PanelKind.CUSTOM_ANIMATIONS
        val downloadPickerHoldingPanel = getSharedPreferences("download_pro_preferences", MODE_PRIVATE)
            .getBoolean("picker_in_progress", false) && activePanelState == PanelKind.DOWNLOAD_PRO
        val pickerHoldingPanel = customPickerHoldingPanel || downloadPickerHoldingPanel
        val returningToPickerOwner = pickerHoldingPanel && info.packageName == activePanelEditorPackage
        val inputPanelStale = panel?.stale() == true
        AppLog.info("[CLIPBOARD_LIFECYCLE] startInputView editor=${info.packageName}/${info.fieldId} restarting=$restarting active=$activePanelState open=${panel?.openPanel} keep=$keepActivePanel picker=$pickerHoldingPanel stale=$inputPanelStale panelId=${panel?.let { System.identityHashCode(it) }}")
        if (pickerHoldingPanel && !returningToPickerOwner) {
            // 文件提供器自己的搜索框仍使用普通键盘；只暂时收起制作页，不清除原宿主面板状态。
            panel?.close()
            AppLog.info("[CUSTOM_ANIMATION_PICKER] temporarily show keyboard for picker editor=${info.packageName}")
        } else if (keepActivePanel && panel?.openPanel != activePanelState) {
            // 部分应用（尤其表格）会在切换单元格后重启输入视图；恢复用户当前面板，而非重置到键盘。
            activePanelState?.let { panel?.open(it) }
            showKeyboard()
            AppLog.info("restored active panel after input view restart: $activePanelState")
        }
        if (returningToPickerOwner) {
            if (customPickerHoldingPanel) {
                getSharedPreferences("custom_animations", MODE_PRIVATE).edit()
                    .putBoolean("picker_in_progress", false).apply()
                AppLog.info("[CUSTOM_ANIMATION_PICKER] restored maker panel to owner=${info.packageName}")
            }
            if (downloadPickerHoldingPanel) {
                getSharedPreferences("download_pro_preferences", MODE_PRIVATE).edit()
                    .putBoolean("picker_in_progress", false).apply()
                AppLog.info("[DOWNLOAD_PRO_PICKER] restored download panel to owner=${info.packageName}")
            }
        }
        // Same-app field/cell changes are common in spreadsheets and forms. Even if
        // Android briefly reports a different navigation inset during that hand-off,
        // do not replace the live InputPanel: doing so discards clipboard scroll,
        // selection and panel animation state. Reconcile stale insets on the next
        // ordinary editor session instead.
        val keepNumericKeyboardForSameEditor = composer.page == Composer.Page.NUMBERS &&
            numberPageOwnerPackage == info.packageName
        val sameAppFieldHandoff = sameAppFieldHandoffPending && info.packageName == lastInputEditorPackage
        sameAppFieldHandoffPending = false
        if (sameAppFieldHandoff) {
            skipNextSameAppFieldShowAnimation = true
            panel?.cancelVisibilityAnimation()
        }
        val sameEditorHandoff = sameAppFieldHandoff || (sameEditorFinishAtMs > 0L &&
            android.os.SystemClock.uptimeMillis() - sameEditorFinishAtMs in 0L..900L &&
            sameEditorFinishPackage == info.packageName)
        if (keepNumericKeyboardForSameEditor) {
            // 部分宿主在同页字段切换时会短暂隐藏输入视图；复用原来的九宫格键盘实例，
            // 只恢复可见性，不调用 setInputView/onCreateInputView，避免重新加载与跳页。
            panel?.retainNumericKeyboard()
            AppLog.info("[NUMERIC_LIFECYCLE] retained existing numeric keyboard editor=${info.packageName}/${info.fieldId} panelId=${panel?.let { System.identityHashCode(it) }}")
        }
        val gameTarget = game.target()
        // 回车导致同一应用快速切到下一个输入框时，复用现有输入视图；showKeyboard 会按新 EditorInfo 更新键位，
        // 不需要为了短暂的 inset 差异重新 setInputView，否则整套键盘会闪退再闪入。
        val stalePanelRebuild = !keepActivePanel && inputPanelStale &&
            !keepNumericKeyboardForSameEditor && !sameEditorHandoff
        val gameModeRebuild = gameTarget != game.packageName && !keepNumericKeyboardForSameEditor && !sameEditorHandoff
        AppLog.info("[IME_LIFECYCLE] onStartInputView decision editor=${info.packageName}/${info.fieldId} restarting=$restarting panelId=${panel?.let { System.identityHashCode(it) }} keepActive=$keepActivePanel stale=$inputPanelStale numericReuse=$keepNumericKeyboardForSameEditor sameEditorHandoff=$sameEditorHandoff rebuild=${stalePanelRebuild || gameModeRebuild}")
        AppLog.info(
            "[NUMERIC_LIFECYCLE] rebuildCheck page=${composer.page} " +
                "owner=$numberPageOwnerPackage editor=${info.packageName}/${info.fieldId} " +
                "keepActive=$keepActivePanel stale=$inputPanelStale " +
                "keepNumeric=$keepNumericKeyboardForSameEditor " +
                "gameTarget=$gameTarget gamePackage=${game.packageName} " +
                "staleRebuild=$stalePanelRebuild gameRebuild=$gameModeRebuild"
        )
        if (stalePanelRebuild || gameModeRebuild) {
            AppLog.info("[CLIPBOARD_LIFECYCLE] rebuildingInputView keep=$keepActivePanel stale=$inputPanelStale active=$activePanelState open=${panel?.openPanel}")
            setInputView(createInputViewForRebuild())
            updateFullscreenMode()
        }
        // 从按键效果设置页返回时，重新读取自定义键帽颜色并同步工具栏图标对比色。
        panel?.refreshKeyEffects()
        // 网络可能换了（「只在 Wi-Fi 下使用」）
        cloud.sync()
        // 上次读通讯录时系统给了空结果（「仅在使用中允许」时后台读不到），键盘弹出时再读
        contacts.retryIfEmpty()
        // 键盘弹出只读取最新内容用于提示，不写入剪贴板历史。
        // 历史收录仅由真实剪贴板变化监听器和输入法主动复制出口负责。
        // 键盘弹出时从独立验证码仓库取未使用、未过期的最近记录；接收不依赖键盘界面。
        val latestVerifyCode = CodeStore.latest(this)
        if (latestVerifyCode != null) showLatestClipboardNotice(preferredCode = latestVerifyCode.code, preferredVerifyCode = latestVerifyCode)
        else showLatestClipboardNotice()
        // 部分系统在输入法窗口启动的首帧仍返回旧剪贴板；稍后重读一次，避免捕获时序竞态。
        // 每次输入视图启动只保留当前会话的重试，旧 View 的延迟回调不能在新会话重复更新候选栏。
        clipboardNoticeHandler.removeCallbacksAndMessages(null)
        clipboardNoticeRetryPending = false
        // 新输入会话不继承上一会话未完成的剪贴板轮询链。
        clipboardEventHandler.removeCallbacks(clipboardEventPoll)
        clipboardEventPollIndex = 0
        val noticeGeneration = ++clipboardNoticeGeneration
        listOf(180L, 420L, 800L).forEach { delay ->
            clipboardNoticeHandler.postDelayed({
                if (noticeGeneration == clipboardNoticeGeneration &&
                    isInputViewShown && shownPreedit.isEmpty()
                ) showLatestClipboardNotice()
            }, delay)
        }
        // 订阅编辑器光标坐标；云 Tips 根据插入光标实时浮在输入框上方。
        runCatching { currentInputConnection?.requestCursorUpdates(InputConnection.CURSOR_UPDATE_MONITOR or InputConnection.CURSOR_UPDATE_IMMEDIATE) }
        // 进程可能刚被系统杀过又拉起，或同步开关刚改过：只校准服务启停状态。
        // 不能在每次输入框获得焦点时调用 changed()：那会把焦点切换伪装成剪贴板内容变更，
        // 通知远端设备启动同步，随后 ReceiveFinished 又触发当前剪贴板面板刷新/重读。
        ClipboardSync.apply(this)
    }

    /** 系统问「该不该显示键盘」：接着实体键盘时缺省不显示，有时候弹不出来先看这一条。 */
    override fun onEvaluateInputViewShown(): Boolean {
        val shown = super.onEvaluateInputViewShown()
        if (!shown) {
            val config = resources.configuration
            AppLog.warn("input view not shown: keyboard ${config.keyboard}, hardKeyboardHidden ${config.hardKeyboardHidden}")
        }
        return shown
    }

    override fun onWindowShown() {
        super.onWindowShown()
        val privateCandidateField = !::composer.isInitialized || composer.privateInput ||
            currentInputEditorInfo?.wantsPrivacy() == true
        panel?.refreshFloatingCandidateWindow(allowed = !privateCandidateField)
        AppLog.info("[NUMERIC_LIFECYCLE] windowShown page=${composer.page} owner=$numberPageOwnerPackage editor=${currentInputEditorInfo?.packageName}/${currentInputEditorInfo?.fieldId} panelId=${panel?.let { System.identityHashCode(it) }}")
        val skipNumericShowAnimation = skipNextNumericWindowShowAnimation &&
            composer.page == Composer.Page.NUMBERS &&
            numberPageOwnerPackage != null &&
            numberPageOwnerPackage == currentInputEditorInfo?.packageName
        val now = android.os.SystemClock.uptimeMillis()
        val skipSameAppFieldAnimation = skipNextSameAppFieldShowAnimation &&
            currentInputEditorInfo?.packageName == lastInputEditorPackage
        skipNextSameAppFieldShowAnimation = false
        val skipSameEditorShowAnimation = sameEditorFinishAtMs > 0L &&
            now - sameEditorFinishAtMs in 0L..900L &&
            sameEditorFinishPackage != null &&
            sameEditorFinishPackage == currentInputEditorInfo?.packageName
        skipNextNumericWindowShowAnimation = false
        sameEditorFinishPackage = null
        sameEditorFinishAtMs = 0L
        if (skipNumericShowAnimation || skipSameEditorShowAnimation || skipSameAppFieldAnimation) {
            // 同一应用的回车提交/字段交接会短暂隐藏并重显 IME；复用根视图原位显示，避免整套键盘闪现。
            panel?.cancelVisibilityAnimation()
            if (skipSameAppFieldAnimation) {
                AppLog.info("[IME_LIFECYCLE] skipped same-app field handoff animation editor=${currentInputEditorInfo?.packageName}/${currentInputEditorInfo?.fieldId}")
            } else if (skipNumericShowAnimation) {
                AppLog.info("[NUMERIC_LIFECYCLE] skipped numeric window show animation editor=${currentInputEditorInfo?.packageName}/${currentInputEditorInfo?.fieldId}")
            } else {
                AppLog.info("[IME_LIFECYCLE] skipped same-editor window show animation editor=${currentInputEditorInfo?.packageName}/${currentInputEditorInfo?.fieldId}")
            }
        } else {
            panel?.animateIn()
        }
        // 某些 ROM 从设置页返回时不重新触发输入视图创建，只触发窗口显示。
        panel?.refreshKeyEffects()
        AppLog.info("window shown")
        // 同一编辑器中再次展开键盘时也刷新一次最新验证码/剪贴板内容。
        showLatestClipboardNotice()
        // 定时学习数据落盘只在键盘可见期间运行；隐藏后由 onFinishInputView 负责最终落盘。
        candidateRerankHandler.removeCallbacks(learningFlushRunnable)
        candidateRerankHandler.postDelayed(learningFlushRunnable, 30_000L)
    }

    override fun onWindowHidden() {
        runCatching { currentInputConnection?.finishComposingText() }
        passwordComposing.setLength(0)
        passwordCommitted.setLength(0)
        passwordGuard.end()
        if (passwordEchoEnabled) panel?.bar?.setPasswordMode(null)
        super.onWindowHidden()
        AppLog.info("[NUMERIC_LIFECYCLE] windowHidden page=${composer.page} owner=$numberPageOwnerPackage editor=${currentInputEditorInfo?.packageName}/${currentInputEditorInfo?.fieldId} panelId=${panel?.let { System.identityHashCode(it) }}")
        panel?.cancelVisibilityAnimation()
        panel?.hideFloatingCandidateWindow()
        clipboardNoticeGeneration++
        clipboardNoticeHandler.removeCallbacksAndMessages(null)
        clipboardNoticeRetryPending = false
        clipboardEventHandler.removeCallbacks(clipboardEventPoll)
        cursorGlowOverlay?.hide()
        AppLog.info("window hidden")
        // 提示只展示一个输入法会话；隐藏窗口时清掉 UI，已显示指纹仍保留在设置中。
        panel?.bar?.clearNotice()
        android.util.Log.w("QingjianScanDiag", "IME window hidden editor=${currentInputEditorInfo?.packageName} field=${currentInputEditorInfo?.fieldId}")
        // 隐藏键盘后停止周期性落盘，取消未执行的候选重排，并释放常驻本地 AI 引擎。
        candidateRerankHandler.removeCallbacks(learningFlushRunnable)
        cancelPendingCandidateRerank()
        localAiSuggestionSequence++
        LocalAiModelManager.releaseRuntime()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        tokens.onFinishInput(connection, tokenInfoCanLearn)
        runCatching { currentInputConnection?.finishComposingText() }
        passwordComposing.setLength(0)
        passwordCommitted.setLength(0)
        passwordGuard.end()
        if (passwordEchoEnabled && ::composer.isInitialized) {
            composer.resetEnglishComposer()
            composer.englishCandidates = Settings.load(this).englishCandidates
        }
        passwordEchoEnabled = false
        updatePasswordWindowSecurity(false)
        panel?.bar?.setPasswordMode(null)
        AppLog.info("[NUMERIC_LIFECYCLE] finishInputView page=${composer.page} owner=$numberPageOwnerPackage finishing=$finishingInput editor=${currentInputEditorInfo?.packageName}/${currentInputEditorInfo?.fieldId} panelId=${panel?.let { System.identityHashCode(it) }}")
        AppLog.info("finish input view: finishingInput=$finishingInput, editor=${currentInputEditorInfo?.packageName}, panel=${panel?.openPanel}, clipboardOwner=$clipboardPanelEditorPackage")
        android.util.Log.w("QingjianScanDiag", "finishInputView finishing=$finishingInput editor=${currentInputEditorInfo?.packageName} field=${currentInputEditorInfo?.fieldId}")
        super.onFinishInputView(finishingInput)
        panel?.hideFloatingCandidateWindow()
        cursorGlowOverlay?.hide()
        voice.cancel()
        closeEditor()
        // 部分编辑器（尤其表格单元格）在提交文本后会以 finishingInput=true
        // 结束当前输入视图，但焦点仍属于同一个编辑器。剪贴板面板需要跨过这次
        // 生命周期抖动；切换到另一个应用时再由 onStartInput 按 package 清理。
        val keepNumericPage = composer.page == Composer.Page.NUMBERS &&
            numberPageOwnerPackage != null &&
            numberPageOwnerPackage == currentInputEditorInfo?.packageName
        skipNextNumericWindowShowAnimation = keepNumericPage
        sameEditorFinishPackage = (currentInputEditorInfo?.packageName ?: lastInputEditorPackage)
            .takeIf { finishingInput }
        sameEditorFinishAtMs = if (finishingInput && sameEditorFinishPackage != null) {
            android.os.SystemClock.uptimeMillis()
        } else 0L
        val keepActivePanel = (activePanelState != null && activePanelState != PanelKind.VOICE) || keepNumericPage
        if (finishingInput && !keepActivePanel) {
            activePanelState = null
            activePanelEditorPackage = null
            panel?.close()
        } else if (keepActivePanel) {
            AppLog.info("keeping active panel/page through finishInputView; panel=$activePanelState numeric=$keepNumericPage owner=$numberPageOwnerPackage finishingInput=$finishingInput")
        }
        composer.finishStructuredToken()
        // 输入视图隐藏不等于编辑器会话结束；保留当前数字/符号页，真正切换输入框时由 onStartInput 重置。
        composer.abandon(preservePage = true)
        // 即使本轮没有触发 reset，输入视图结束时也确保学习数据立即落盘。
        engine.flushLearning()
    }

    override fun onFinishInput() {
        runCatching { currentInputConnection?.finishComposingText() }
        passwordComposing.setLength(0)
        passwordCommitted.setLength(0)
        passwordGuard.end()
        if (passwordEchoEnabled && ::composer.isInitialized) {
            composer.resetEnglishComposer()
            composer.englishCandidates = Settings.load(this).englishCandidates
        }
        if (passwordEchoEnabled) {
            passwordEchoEnabled = false
            panel?.bar?.show("", emptyList(), animateCandidates = false)
        }
        AppLog.info("[NUMERIC_LIFECYCLE] finishInput page=${composer.page} owner=$numberPageOwnerPackage editor=${currentInputEditorInfo?.packageName}/${currentInputEditorInfo?.fieldId} panelId=${panel?.let { System.identityHashCode(it) }}")
        AppLog.info("finish input: editor=${currentInputEditorInfo?.packageName}, panelState=$activePanelState")
        super.onFinishInput()
        // 不在这里清理剪贴板状态：Excel 会先结束 InputConnection，再用同一应用重新启动。
        // 真正切换应用时由下一次 onStartInput 按 packageName / fieldId 判断并清理。
    }

    override fun onUpdateCursorAnchorInfo(cursorAnchorInfo: CursorAnchorInfo) {
        super.onUpdateCursorAnchorInfo(cursorAnchorInfo)
        val x = cursorAnchorInfo.insertionMarkerHorizontal
        val y = cursorAnchorInfo.insertionMarkerTop
        if (x.isFinite() && y.isFinite() && y >= 0f) {
            panel?.updateCloudTipsAnchor(x, y)
        }
        val enabled = getSharedPreferences(app.qingjian.inputmethod.mascot.MascotAssistActivity.PREFS, MODE_PRIVATE)
            .getBoolean("cursor_glow_enabled", false)
        val privateField = !::composer.isInitialized || composer.privateInput || currentInputEditorInfo?.wantsPrivacy() == true
        // 密码框的回显独占候选栏。浮动候选锚点更新在私密字段会调用 bar.show("", …)，
        // 会把刚显示的密码文字清空，造成输入时候选栏闪一下又消失。
        if (passwordEchoEnabled) {
            panel?.hideFloatingCandidateWindow()
            cursorGlowOverlay?.hide()
            return
        }
        panel?.updateFloatingCandidateAnchor(cursorAnchorInfo, allowed = !privateField && isInputViewShown)
        if (enabled && !privateField && android.provider.Settings.canDrawOverlays(this)) {
            if (cursorGlowOverlay == null) cursorGlowOverlay = CursorGlowOverlay(this)
            cursorGlowOverlay?.update(cursorAnchorInfo)
        } else {
            cursorGlowOverlay?.hide()
        }
    }

    private fun isPasswordField(info: EditorInfo?): Boolean = PasswordGuard.isPassword(info)

    /** Prevent screenshots/recents previews while a password editor owns the IME window. */
    private fun updatePasswordWindowSecurity(enabled: Boolean) {
        val imeWindow = window.window ?: return
        val secureFlag = android.view.WindowManager.LayoutParams.FLAG_SECURE
        if (enabled) imeWindow.setFlags(secureFlag, secureFlag)
        else imeWindow.clearFlags(secureFlag)
    }

    /**
     * Password echo is sourced through PasswordGuard's zeroable buffer. It stays on
     * the candidate strip only; no candidate generation, persistence or input logging.
     */
    /** Apply the exact EnglishJoin rule to password text: replace the entire composing token each time. */
    /** 候选栏明文只来自本地，不依赖密码框 IC，也不走 composing。 */
    private fun mirrorPasswordEcho() {
        passwordGuard.mirrorFrom(passwordCommitted)
    }

    private fun passwordInputChar(ch: Char) {
        val connection = currentInputConnection ?: return
        // commitText 始终写在编辑器真实光标处；本地明文按同一 UTF-16 光标插入。
        connection.commitText(ch.toString(), 1)
        val at = passwordGuard.cursor.coerceIn(0, passwordCommitted.length)
        passwordCommitted.insert(at, ch)
        passwordGuard.mirrorFrom(passwordCommitted)
        passwordGuard.setCursor(at + 1)
    }

    private fun passwordBackspace() {
        val connection = currentInputConnection ?: return
        val at = passwordGuard.cursor.coerceIn(0, passwordCommitted.length)
        if (at > 0 && passwordCommitted.isNotEmpty()) {
            passwordCommitted.deleteCharAt(at - 1)
            connection.deleteSurroundingText(1, 0)
            passwordGuard.mirrorFrom(passwordCommitted)
            passwordGuard.setCursor(at - 1)
        } else {
            connection.deleteSurroundingText(1, 0)
        }
    }

    private fun passwordClearAll() {
        currentInputConnection?.finishComposingText()
        currentInputConnection?.deleteSurroundingText(32768, 32768)
        passwordCommitted.setLength(0)
        passwordComposing.setLength(0)
        passwordGuard.mirrorFrom("", keepCursor = false)
        passwordGuard.setCursor(0)
        panel?.bar?.refreshPassword()
    }

    private fun finishPasswordComposing() {
        // 不再使用 composing；保留空实现以免其它调用点报错。
        currentInputConnection?.finishComposingText()
    }

    private fun refreshPasswordEcho() {
        if (!passwordEchoEnabled || !::composer.isInitialized) return
        val bar = panel?.bar ?: return
        passwordGuard.refresh(currentInputConnection)

        val local = passwordCommitted.toString()
        val remoteLen = passwordGuard.buffer.length
        when {
            local.length >= remoteLen -> passwordGuard.mirrorFrom(local)
            remoteLen > local.length -> {
                // IC 偶尔能读到更长内容时，补进本地，避免候选栏比编辑框短。
                val sb = StringBuilder(remoteLen)
                for (i in 0 until remoteLen) sb.append(passwordGuard.buffer.charAt(i))
                passwordCommitted.setLength(0)
                passwordCommitted.append(sb)
                passwordGuard.mirrorFrom(passwordCommitted)
            }
        }
        // mirrorFrom 默认保留 refresh 从 ExtractedText.selectionStart 校准出的光标。
        passwordGuard.setCursor(passwordGuard.cursor.coerceIn(0, passwordCommitted.length))
        bar.refreshPassword()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int,
        newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(
            oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd,
        )
        pairSelectionStart = newSelStart.takeIf { it >= 0 } ?: -1
        hasActiveSelection = newSelStart >= 0 && newSelEnd >= 0 && newSelStart != newSelEnd
        AppLog.debug(
            "[IME_DIAG] selection old=$oldSelStart/$oldSelEnd new=$newSelStart/$newSelEnd " +
                "candidates=$candidatesStart/$candidatesEnd selected=$hasActiveSelection editor=${currentInputEditorInfo?.packageName}",
        )
        // 密码框只回显当前字段内容；不进入普通联想、补全或 AI 建议流程。
        if (passwordEchoEnabled) {
            refreshPasswordEcho()
            return
        }
        if (passwordEchoEnabled) {
            // 密码框回显只展示当前编辑内容；不触发普通候选栏与工具栏的切换。
            refreshPasswordEcho()
            return
        }
        // 表格粘贴后可能连续触发多次 selection 更新；只更新选区状态，不重建候选或切换面板。
        if (isClipboardPanel()) return
        if (editor != null) return
        val moved = newSelStart != candidatesEnd || newSelEnd != candidatesEnd
        if (candidatesEnd != -1 && moved) composer.onCursorMovedAway()
        // 只要光标折叠且已离开拼音组合态，就刷新下一词预测；覆盖外部粘贴、删除与光标跳转。
        if (!compactVoiceEffectActive && newSelStart == newSelEnd && !composer.isComposing && shownPreedit.isEmpty() &&
            panel?.openPanel == null
        ) {
            composer.refreshCompletions()
        }
        // 外部粘贴后的文本不是用户正在输入的上下文，不启动本地 AI 联想。
        if (!suppressLocalAiUntilTyping) refreshSmartInfoSuggestions()
    }


    /** 保留本地 AI 联想；设备信息关键词不再生成任何浮窗或候选 Tips。 */
    private fun suppressSuggestionsUntilTyping() {
        composer.dismissCurrentCompletionsUntilTyping()
        suppressLocalAiUntilTyping = true
        localAiSuggestionSequence++
        panel?.showSmartSuggestions(emptyList()) {}
    }

    private fun refreshSmartInfoSuggestions() {
        if (suppressLocalAiUntilTyping) return
        val currentPanel = panel ?: return
        if (composer.page == Composer.Page.NUMBERS) {
            localAiSuggestionSequence++
            currentPanel.showSmartSuggestions(emptyList()) {}
            return
        }
        if (editor != null || currentPanel.openPanel != null || shownPreedit.isNotEmpty()) return
        val before = currentInputConnection?.getTextBeforeCursor(160, 0)?.toString().orEmpty()
        if (SmartInfoProvider.TRIGGERS.any { before.endsWith(it) }) {
            smartInfoSequence++
            return
        }
        scheduleLocalAiSuggestions(before, currentPanel)
    }

    /**
     * 输入停顿后触发本地联想/整句续写。只追加用户点击的续写，不替换或自动提交已有文字。
     * 请求带序号与上下文二次校验，防止慢推理结果覆盖用户后续输入。
     */
    private fun scheduleLocalAiSuggestions(before: String, currentPanel: InputPanel) {
        val request = ++localAiSuggestionSequence
        // 只检查光标前连续的 ASCII 字母/数字串；汉字也属于 isLetterOrDigit，不能把中英混合尾部误判为中文词。
        val latinOrNumericTail = before.takeLastWhile { it.code < 128 && it.isLetterOrDigit() }.isNotEmpty()
        // 本地 AI 续写只服务中文输入；英文模式或光标前是英文/数字串时不生成汉字联想。
        if (composer.page == Composer.Page.NUMBERS || !composer.chinese || !composer.options.followUps || composer.suggestionsDisabled || latinOrNumericTail ||
            before.length < 3 || !hasWordImmediatelyBeforeCursor(before) ||
            endsWithSymbolOrPunctuation(before) || isNgramPredictionDisabled()
        ) {
            currentPanel.showSmartSuggestions(emptyList()) {}
            return
        }
        candidateRerankHandler.postDelayed({
            if (request != localAiSuggestionSequence || panel !== currentPanel ||
                editor != null || currentPanel.openPanel != null || shownPreedit.isNotEmpty() ||
                composer.page == Composer.Page.NUMBERS
            ) return@postDelayed
            val liveConnection = currentInputConnection ?: return@postDelayed
            val liveBefore = runCatching {
                liveConnection.getTextBeforeCursor(160, 0)?.toString().orEmpty()
            }.getOrDefault("")
            if (liveBefore != before) return@postDelayed
            // 本地 n-gram 已有至少 3 条可用方向时，不再启动额外 AI 推理。
            if (lastNgramContext == liveBefore.takeLast(80) && lastNgramSuggestionCount >= 3) {
                currentPanel.showSmartSuggestions(emptyList()) {}
                return@postDelayed
            }
            val deliver: (List<String>) -> Unit = { suggestions ->
                if (request == localAiSuggestionSequence && panel === currentPanel &&
                    currentInputConnection === liveConnection && editor == null &&
                    currentPanel.openPanel == null && shownPreedit.isEmpty() &&
                    composer.page != Composer.Page.NUMBERS
                ) {
                    val latest = runCatching {
                        currentInputConnection?.getTextBeforeCursor(160, 0)?.toString().orEmpty()
                    }.getOrDefault("")
                    if (latest == before) {
                        currentPanel.showSmartSuggestions(suggestions) { selected ->
                            if (selected.isBlank() || request != localAiSuggestionSequence) return@showSmartSuggestions
                            val connection = currentInputConnection ?: return@showSmartSuggestions
                            val currentText = runCatching {
                                connection.getTextBeforeCursor(160, 0)?.toString().orEmpty()
                            }.getOrDefault("")
                            if (currentText != before) return@showSmartSuggestions
                            connection.commitText(selected, 1)
                            currentPanel.showSmartSuggestions(emptyList()) {}
                        }
                    }
                }
            }
            // 本地模型优先；未安装、关闭或推理失败时回退到用户已配置的云端模型。
            LocalAiModelManager.generateSuggestions(this, before) { localResult ->
                val local = localResult.getOrDefault(emptyList())
                if (localResult.isSuccess && local.isNotEmpty()) {
                    deliver(local)
                } else {
                    val cloudSettings = Settings.load(this)
                    val cloudAllowed = cloudSettings.cloudPredict &&
                        (!cloudSettings.cloudWifiOnly || Network.onWifi(this))
                    if (cloudAllowed) {
                        // 只有用户主动开启「云联想与整句补全」后，才把最多 160 字上下文发给云端。
                        aiChat.suggestInputContinuations(before) { cloudResult ->
                            deliver(cloudResult.getOrDefault(emptyList()))
                        }
                    } else {
                        deliver(emptyList())
                    }
                }
            }
        }, 750L)
    }

    // 翻译条与 Wi-Fi 面板都通过 FloatingEditor/InputConnection 接收键盘输入。
    override val connection: InputConnection?
        get() = panel?.wifiEditor?.takeIf { panel?.openPanel == PanelKind.WIFI && it.isInputActive }?.connection
            ?: editor?.connection ?: currentInputConnection

    override var shift: ShiftState
        get() = panel?.keyboard?.shift ?: ShiftState.OFF
        set(value) {
            panel?.keyboard?.shift = value
        }

    override fun sendKey(keyCode: Int) {
        val wifi = panel?.wifiEditor?.takeIf { panel?.openPanel == PanelKind.WIFI && it.isInputActive }
        when {
            wifi != null -> wifi.onKey(keyCode)
            editor != null -> editor?.onKey(keyCode)
            else -> sendDownUpKeyEvents(keyCode)
        }
    }

    override fun performEditorAction(): Boolean {
        val wifiOwnsInput = panel?.wifiEditor?.let { panel?.openPanel == PanelKind.WIFI && it.isInputActive } == true
        return editor == null && !wifiOwnsInput && sendDefaultEditorAction(true)
    }

    override fun performPreviousEditorAction(): Boolean {
        val target = connection ?: return false
        if (runCatching { target.performEditorAction(EditorInfo.IME_ACTION_PREVIOUS) }.getOrDefault(false)) {
            return true
        }
        val downTime = android.os.SystemClock.uptimeMillis()
        target.sendKeyEvent(KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON))
        target.sendKeyEvent(KeyEvent(downTime, android.os.SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON))
        return true
    }

    override fun onCompletionsInvalidatedByDeletion() {
        animateNextCompletionGroupChange = true
    }

    override fun showComposition(preedit: String, candidates: List<Candidate>, animateCandidates: Boolean) {
        panel?.keyboard?.setInputContext(preedit, composer.chinese, !composer.privateInput, composer.nextKeyProbabilities)
        val animateDeletedCompletionGroup = animateNextCompletionGroupChange
        animateNextCompletionGroupChange = false
        // 所有候选确认路径（四码直上屏、空格、点击、手势）在候选清空前捕获当前候选并统一飞出。
        if (preedit.isEmpty() && candidates.isEmpty() && shownCandidates.isNotEmpty()) {
            panel?.animateCandidateCommit(pendingCandidateCommitIndex.takeIf { it >= 0 } ?: 0)
            pendingCandidateCommitIndex = -1
        }
        // 引擎在同一轮输入中可能重复发出完全相同的快照；不重复 render/JNI 绘制，
        // 避免候选条二次闪现。Candidate 是 data class，比较包含候选文字、云端标记及释义。
        val visibleCandidates = if (compactVoiceEffectActive || passwordEchoEnabled) emptyList() else candidates
        if (shownPreedit == preedit && shownCandidates == visibleCandidates) {
            AppLog.debug("candidate render skipped: identical snapshot size=${candidates.size}")
            return
        }
        candidateRerankSequence++
        candidateRerankRunnable?.let(candidateRerankHandler::removeCallbacks)
        candidateRerankRunnable = null
        shownPreedit = preedit
        shownCandidates = visibleCandidates
        candidateIndexMap = visibleCandidates.indices.toList()
        renderShownComposition(preedit, visibleCandidates, animateCandidates || animateDeletedCompletionGroup)
        // 组合输入期间若收到复制/验证码事件，等输入结束后再显示系统当前剪贴板。
        if (passwordEchoEnabled) {
            // 密码框只回显当前内容，跳过剪贴板提示、普通候选及其重排更新。
            refreshPasswordEcho()
            return
        }
        if (preedit.isEmpty() && clipboardNoticePending) {
            clipboardNoticePending = false
            val preferredCode = pendingClipboardNoticeCode
            pendingClipboardNoticeCode = null
            Handler(mainLooper).post {
                if (isInputViewShown && shownPreedit.isEmpty()) showLatestClipboardNotice(preferredCode)
            }
        }
        if (!compactVoiceEffectActive) scheduleCandidateRerank(preedit, visibleCandidates)
    }

    /** 只重画显示层；candidateIndexMap 保证视觉重排不会改变引擎原始候选的选择下标。 */
    private fun renderShownComposition(preedit: String, candidates: List<Candidate>, animateCandidates: Boolean = true) {
        // 密码框回显内容由 refreshPasswordEcho 独占；普通组合输入不再向密码栏推送空候选。
        // 语音紧凑动效占用候选栏时同样清空候选，避免联想插入频谱区域。
        if (passwordEchoEnabled) return
        val displayCandidates = if (compactVoiceEffectActive) emptyList() else candidates
        panel?.showCompositionCandidates(
            preedit, displayCandidates, animateCandidates,
            allowed = (!composer.privateInput || passwordEchoEnabled) && currentInputEditorInfo?.wantsPrivacy() != true,
        )
        panel?.showCloudSuggestions(displayCandidates.mapIndexedNotNull { index, candidate ->
            if (candidate.cloud) index to candidate.text else null
        })
        if (panel?.openPanel == PanelKind.CANDIDATES) {
            if (displayCandidates.isEmpty()) closePanel() else panel?.showCandidates(preedit, displayCandidates, composer.singleChars)
        }
    }

    /**
     * 停止输入 650ms 后才请求一次。结合光标前 64 字与后 32 字判断搭配、句法和指代；
     * 私密/密码/直接输入不读取、不上传上下文。
     */
    private fun scheduleCandidateRerank(preedit: String, candidates: List<Candidate>) {
        if (candidates.size < 2 || preedit.isBlank() || composer.privateInput ||
            composer.directInput || !composer.chinese || editor != null) return
        val input = currentInputConnection ?: return
        val before = runCatching { input.getTextBeforeCursor(96, 0)?.toString().orEmpty() }.getOrDefault("")
        val after = runCatching { input.getTextAfterCursor(48, 0)?.toString().orEmpty() }.getOrDefault("")
        if (before.isBlank() && after.isBlank()) return
        val candidateTexts = candidates.map { it.text }
        if (candidateTexts.distinct().size != candidateTexts.size) return
        // 上下文重排只处理当前候选前 12 项；尾部候选保持 Rust 原顺序。
        // 避免把 60 项完整候选交给模型，降低请求体、输出截断和晚到重排的概率。
        val rankableTexts = candidateTexts.take(12)
        val requestSequence = candidateRerankSequence
        val editorPackage = currentInputEditorInfo?.packageName
        val task = Runnable {
            val applyRanking: (List<String>?) -> Unit = { ranked ->
                if (ranked != null && ranked.size == rankableTexts.size &&
                    ranked.toSet() == rankableTexts.toSet() &&
                    requestSequence == candidateRerankSequence &&
                    shownPreedit == preedit && shownCandidates.map { it.text } == candidateTexts &&
                    currentInputEditorInfo?.packageName == editorPackage
                ) {
                    val liveInput = currentInputConnection
                    val liveBefore = runCatching { liveInput?.getTextBeforeCursor(96, 0)?.toString().orEmpty() }.getOrDefault("")
                    val liveAfter = runCatching { liveInput?.getTextAfterCursor(48, 0)?.toString().orEmpty() }.getOrDefault("")
                    if (liveBefore == before && liveAfter == after) {
                        // Rust 原始排序已包含读音结构、词库词频和个人学习；保护前三个本地候选，
                        // 只让上下文模型调整后续候选，避免一次语义推断把高频首选整体挤下去。
                        val protectedCount = minOf(3, rankableTexts.size)
                        val protectedPrefix = rankableTexts.take(protectedCount)
                        val remaining = rankableTexts.drop(protectedCount).toMutableList()
                        val rankedTail = ranked.mapNotNull { value ->
                            remaining.firstOrNull { it == value }?.also { remaining.remove(it) }
                        }
                        val rankedStable = protectedPrefix + rankedTail
                        val remainingIndices = candidates.indices.drop(rankableTexts.size)
                        val order = rankedStable.map { value -> candidates.indexOfFirst { it.text == value } } + remainingIndices
                        if (rankedStable.size == rankableTexts.size &&
                            order.size == candidates.size && order != candidates.indices.toList()
                        ) {
                            // Rust 布局只包含非结构化候选；先把显示顺序压缩成同一份原生候选索引。
                            val nativeIndexByCandidateIndex = IntArray(candidates.size) { -1 }
                            var nativeIndex = 0
                            candidates.forEachIndexed { index, candidate ->
                                if (!candidate.structured && !candidate.cloud && !candidate.fullText) nativeIndexByCandidateIndex[index] = nativeIndex++
                            }
                            val nativeOrder = order.mapNotNull { index ->
                                nativeIndexByCandidateIndex.getOrNull(index)?.takeIf { it >= 0 }
                            }
                            val nativeTexts = candidates.filterNot { it.structured || it.cloud || it.fullText }.map { it.text }
                            if (nativeOrder.size == nativeTexts.size && engine.reorderStrip(nativeOrder, nativeTexts)) {
                                candidateIndexMap = order
                                shownCandidates = order.map(candidates::get)
                                renderShownComposition(preedit, shownCandidates, animateCandidates = false)
                            } else {
                                AppLog.warn("[QJ_CANDIDATE_DIAG] rerank_layout_sync_rejected nativeOrder=${nativeOrder.size} nativeTexts=${nativeTexts.size}")
                            }
                        }
                    }
                }
            }
            // 本地模型优先；不可用或输出不合规时再回退原有云端重排。
            // 本地推理可能在用户继续输入后才返回；过期请求不再启动云端网络请求。
            LocalAiModelManager.rerankCandidates(this, before, after, preedit, rankableTexts) { localRanked ->
                if (requestSequence != candidateRerankSequence) return@rerankCandidates
                if (localRanked != null) applyRanking(localRanked)
                else candidateReranker.rerank(before, after, preedit, rankableTexts, applyRanking)
            }
        }
        candidateRerankRunnable = task
        candidateRerankHandler.postDelayed(task, 650L)
    }

    private fun originalCandidateIndex(displayIndex: Int): Int =
        candidateIndexMap.getOrNull(displayIndex) ?: displayIndex

    private fun cancelPendingCandidateRerank() {
        candidateRerankSequence++
        candidateRerankRunnable?.let(candidateRerankHandler::removeCallbacks)
        candidateRerankRunnable = null
    }

    override fun onExpand() {
        openPanel(PanelKind.CANDIDATES)
        panel?.showCandidates(shownPreedit, shownCandidates, composer.singleChars)
    }

    override fun onClearCandidates() {
        cancelPendingCandidateRerank()
        suppressSuggestionsUntilTyping()
    }

    override fun onNetworkEmojiSearch(query: String) {
        pendingNetworkEmojiQuery = query
        openPanel(PanelKind.NETWORK_EMOJI)
    }

    override fun selectCandidate(index: Int) { cancelPendingCandidateRerank(); composer.select(originalCandidateIndex(index)) }

    override fun toggleSingleChars() = composer.toggleSingleChars()

    override fun clearComposition() = composer.onKey(Key.Clear)

    override fun showKeyboard() {
        val panel = panel ?: return
        val keyboard = panel.keyboard
        val settings = panel.settings
        keyboard.setInputContext(shownPreedit, composer.chinese, !composer.privateInput, composer.nextKeyProbabilities)
        keyboard.chinese = composer.chinese
        keyboard.languageLabel = composer.language.key
        keyboard.languageHint = composer.partner.key
        keyboard.languageChoices = Language.entries.map { it.title }
        keyboard.languageChoice = composer.language.ordinal
        keyboard.enterLabel = editor?.enterLabel ?: enterLabel
        val fullWidth = composer.options.fullWidthPunctuation
        // 滑行只给拼音全键盘与英文键盘（常用语编辑条的英文键盘也算）：双拼、五笔、日语的字母不是这样拼词的
        keyboard.swipeLayout = composer.page == Composer.Page.LETTERS && (
            editor?.lettersOnly == true || (!composer.nineKey && !composer.zhuyin && !composer.shuangpin && !composer.wubi && !composer.japanese)
        )
        when {
            composer.page == Composer.Page.NUMBERS -> keyboard.setRows(KeyboardLayout.numbers(), side = true)
            composer.page == Composer.Page.SYMBOLS -> keyboard.setRows(KeyboardLayout.symbols(composer.chinese, fullWidth))
            // 常用语的输入码只收字母，九宫格、注音打不出来，换成英文全键盘
            editor?.lettersOnly == true -> keyboard.setRows(KeyboardLayout.qwerty(chinese = false))
            composer.nineKey -> keyboard.setRows(KeyboardLayout.nineKey(), side = true)
            composer.zhuyin -> keyboard.setRows(KeyboardLayout.zhuyin(fullWidth))
            composer.shuangpin -> keyboard.setRows(
                KeyboardLayout.shuangpin(
                    Shuangpin.keycaps(composer.shuangpinScheme), composer.shuangpinScheme, fullWidth,
                    hints = settings.shuangpinHints,
                ),
            )
            else -> keyboard.setRows(KeyboardLayout.qwerty(composer.chinese, composer.japanese, fullWidth))
        }
        showSideItems(emptyList())
    }

    /** 左列：数字键盘上是符号，九宫格组句中是同码拼音，平时是标点。 */
    override fun showSideItems(pinyinChoices: List<String>) {
        panel?.keyboard?.setSideItems(
            when {
                composer.page == Composer.Page.NUMBERS -> KeyboardLayout.NUMBER_SIDE
                else -> pinyinChoices.ifEmpty { KeyboardLayout.sidePunctuation(composer.options.fullWidthPunctuation) }
            },
        )
    }

    override fun onKey(key: Key) {
        if (key is Key.Letter || key is Key.Zhuyin || key is Key.Digit) {
            suppressLocalAiUntilTyping = false
        }
        KeySounds.play(this, key)
        // Password input is exclusive: do not let panel handlers or either composer consume its keys.
        if (passwordEchoEnabled) {
            when (key) {
                is Key.Letter -> {
                    val ch = if (shift.on) key.char.uppercaseChar() else key.char.lowercaseChar()
                    passwordInputChar(ch)
                    if (shift == ShiftState.ONCE) panel?.keyboard?.shift = ShiftState.OFF
                    refreshPasswordEcho()
                    return
                }
                is Key.Digit -> {
                    passwordInputChar(key.digit)
                    if (shift == ShiftState.ONCE) panel?.keyboard?.shift = ShiftState.OFF
                    refreshPasswordEcho()
                    return
                }
                is Key.Text -> {
                    key.text.forEach(::passwordInputChar)
                    if (shift == ShiftState.ONCE) panel?.keyboard?.shift = ShiftState.OFF
                    refreshPasswordEcho()
                    return
                }
                is Key.Space -> {
                    passwordInputChar(' ')
                    if (shift == ShiftState.ONCE) panel?.keyboard?.shift = ShiftState.OFF
                    refreshPasswordEcho()
                    return
                }
                Key.Backspace -> {
                    passwordBackspace()
                    refreshPasswordEcho()
                    return
                }
                Key.Clear -> {
                    passwordClearAll()
                    refreshPasswordEcho()
                    return
                }
                Key.Shift -> {
                    val now = android.os.SystemClock.uptimeMillis()
                    panel?.keyboard?.shift = when (shift) {
                        ShiftState.OFF -> ShiftState.ONCE
                        ShiftState.ONCE -> if (now - passwordLastShiftTapAt < 350L) ShiftState.LOCKED else ShiftState.OFF
                        ShiftState.LOCKED -> ShiftState.OFF
                    }
                    passwordLastShiftTapAt = now
                    return
                }
                is Key.NumberPage, is Key.SymbolPage, is Key.Letters, is Key.Symbols -> {
                    // 密码模式只切换键盘页，不触碰本地明文状态。
                    composer.onKey(key)
                    showKeyboard()
                    refreshPasswordEcho()
                    return
                }
                is Key.Enter -> {
                    val ic = currentInputConnection
                    ic?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                    ic?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                    return
                }
                else -> {
                    // 密码模式不再把字符键交给 Composer / EnglishComposer。
                    return
                }
            }
        }
        if (panel?.dispatchInternalKey(key) == true) return
        if (ClipboardPanel.handleSearchKey(key)) return
        // 无组句时优先检查空的一对；普通退格和组句退格仍由 Composer 原逻辑处理。
        if (key == Key.Backspace && !composer.isComposing && pairFeatureEnabled()) {
            val connection = currentInputConnection
            if (connection != null) {
                val ctx = pairContext(connection, beforeCount = 1, afterCount = 1)
                val action = pairEngine.onBackspace(ctx)
                if (action != null) {
                    PairApplier.apply(connection, action, selStart = pairApplierSelectionStart(), selected = ctx.selected)
                    composer.invalidateEditHistory()
                    composer.refreshCompletions()
                    return
                }
            }
        }
        // 成对符号引擎先在光标上下文中判断；返回 null 就保留原来的 Composer/Core 标点流程。
        // 组句状态先按当前候选栏高亮项上屏，随后再读取编辑器真实光标上下文。
        val isPunctuation = key is Key.Text && key.text.isNotEmpty() &&
            key.text.all { !it.isLetterOrDigit() && !it.isWhitespace() }
        if (isPunctuation && shownPreedit.isNotEmpty() && shownCandidates.isNotEmpty() && !composer.isEnglishComposerActive) {
            val selectedIndex = (panel?.bar?.selectedCandidateIndex ?: 0)
                .coerceIn(0, shownCandidates.lastIndex)
            pendingCandidateCommitIndex = selectedIndex
            panel?.bar?.animateCandidateCommit(selectedIndex)
            cancelPendingCandidateRerank()
            // 把当前高亮词与随后标点放进同一批编辑，确保顺序为“词语 + 标点”。
            val target = currentInputConnection
            target?.beginBatchEdit()
            try {
                composer.select(originalCandidateIndex(selectedIndex))
                if (!tryPairSymbol(key, preferAbsoluteSelection = false)) processComposerKey(key)
            } finally {
                target?.endBatchEdit()
            }
            return
        }
        // 空格优先确认本机结构化记忆候选（若存在），否则沿用首选；清空快照前捕获正确下标。
        if (key is Key.Space && shownCandidates.isNotEmpty()) {
            val structuredIndex = shownCandidates.indexOfFirst { it.structured }
            pendingCandidateCommitIndex = structuredIndex.takeIf { it >= 0 } ?: 0
            panel?.bar?.animateCandidateCommit(pendingCandidateCommitIndex)
        }
        if (tryPairSymbol(key)) return
        processComposerKey(key)
    }

    /** 只对真实可上屏的单字符符号启用；密码、网址、数字、私密字段与内部编辑条不接管。 */
    private fun pairFeatureEnabled(): Boolean {
        if (!::composer.isInitialized || composer.privateInput || composer.directInput ||
            composer.page == Composer.Page.NUMBERS || editor != null || isPasswordField(currentInputEditorInfo)
        ) return false
        val info = currentInputEditorInfo ?: return false
        val variation = info.inputType and android.text.InputType.TYPE_MASK_VARIATION
        val uriField = variation == android.text.InputType.TYPE_TEXT_VARIATION_URI ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        if (uriField || info.wantsPlainPunctuation()) return false
        return if (composer.chinese) composer.options.pairPunctuation
        else composer.options.englishPairPunctuation
    }

    /** WebView/网页编辑器常对绝对 setSelection 支持不完整；这些场景交给 PairApplier 用方向键定位。 */
    private fun pairApplierSelectionStart(): Int {
        val info = currentInputEditorInfo ?: return -1
        val variation = info.inputType and android.text.InputType.TYPE_MASK_VARIATION
        return if (variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_URI ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        ) -1 else pairSelectionStart
    }

    private fun pairContext(
        connection: InputConnection,
        beforeCount: Int = 400,
        afterCount: Int = 20,
    ): PairContext = PairContext(
        before = runCatching { connection.getTextBeforeCursor(beforeCount, 0)?.toString().orEmpty() }.getOrDefault(""),
        after = runCatching { connection.getTextAfterCursor(afterCount, 0)?.toString().orEmpty() }.getOrDefault(""),
        selected = runCatching { connection.getSelectedText(0)?.toString().orEmpty() }.getOrDefault(""),
        chinese = composer.chinese,
        enabled = pairFeatureEnabled(),
    )

    /** Key.Text 的 punct 是键位原始符号，优先用它以便 PairEngine 按中文模式转换全角。 */
    private fun tryPairSymbol(key: Key, preferAbsoluteSelection: Boolean = true): Boolean {
        val textKey = key as? Key.Text ?: return false
        if (!pairFeatureEnabled()) return false
        val ch = textKey.punct ?: textKey.text.singleOrNull() ?: return false
        val connection = currentInputConnection ?: return false
        val ctx = pairContext(connection)
        val action = pairEngine.onTyped(ch, ctx) ?: return false
        composer.finishStructuredToken()
        PairApplier.apply(connection, action, selStart = if (preferAbsoluteSelection) pairApplierSelectionStart() else -1, selected = ctx.selected)
        // PairApplier 直接编辑宿主 InputConnection；清除可能失配的 Composer 编辑历史，避免撤销误覆盖。
        composer.invalidateEditHistory()
        composer.refreshCompletions()
        return true
    }

    private fun processComposerKey(key: Key) {
        val startedAtNs = android.os.SystemClock.elapsedRealtimeNanos()
        try {
            composer.onKey(key)
        } finally {
            val elapsedMs = (android.os.SystemClock.elapsedRealtimeNanos() - startedAtNs) / 1_000_000f
            if (elapsedMs >= 8f) {
                android.util.Log.w("QJ_INPUT_PERF", "composerOnKey_ms=" +
                    String.format(java.util.Locale.US, "%.2f", elapsedMs) + " key=" + key)
            }
            if (passwordEchoEnabled) refreshPasswordEcho()
        }
    }

    override fun onOpenClipboard() = clipboard()

    /** 四个功能键的自定义上 / 下滑动作，复用输入法已有的操作入口。 */
    override fun onGestureAction(action: Settings.GestureAction) {
        when (action) {
            Settings.GestureAction.DEFAULT, Settings.GestureAction.NONE -> Unit
            Settings.GestureAction.CLEAR_ALL -> onClearAll()
            Settings.GestureAction.CLEAR_BEFORE_CURSOR -> onClearBeforeCursor()
            // 保留旧配置枚举兼容性，但不再执行删除键下滑撤销清空动作。
            Settings.GestureAction.RESTORE_CLEAR -> composer.restoreLastClear()
            Settings.GestureAction.UNDO -> composer.undo()
            Settings.GestureAction.REDO -> composer.redo()
            Settings.GestureAction.OPEN_CLIPBOARD -> onOpenClipboard()
            Settings.GestureAction.SELECT_ALL -> onEditShortcut(KeyboardView.EditShortcut.SELECT_ALL)
            Settings.GestureAction.CUT -> onEditShortcut(KeyboardView.EditShortcut.CUT)
            Settings.GestureAction.COPY -> onEditShortcut(KeyboardView.EditShortcut.COPY)
            Settings.GestureAction.PASTE -> onEditShortcut(KeyboardView.EditShortcut.PASTE)
            Settings.GestureAction.OPEN_SYMBOLS -> openPanel(PanelKind.SYMBOLS)
            Settings.GestureAction.OPEN_SCANNER -> openBarcodeScanner()
            Settings.GestureAction.OPEN_THEME_PICKER -> startActivity(Intent(this, AppearanceActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Settings.GestureAction.ENTER -> composer.onKey(Key.Enter())
            Settings.GestureAction.SWITCH_LANGUAGE -> composer.onKey(Key.Language)
            Settings.GestureAction.BACKSPACE -> composer.onKey(Key.Backspace)
            Settings.GestureAction.COMMIT_SELECTED_CANDIDATE -> commitSelectedCandidateToEditor()
            Settings.GestureAction.AI_CHAT_QUICK -> runQuickAiChat()
            Settings.GestureAction.AI_EXPRESSION_QUICK -> runQuickAiExpression()
        }
    }

    /** 将候选栏当前选中的词提交到当前编辑框；保留重排后的显示索引映射。 */
    private fun commitSelectedCandidateToEditor() {
        if (shownCandidates.isEmpty()) return
        val index = (panel?.bar?.selectedCandidateIndex ?: 0).coerceIn(0, shownCandidates.lastIndex)
        pendingCandidateCommitIndex = index
        panel?.bar?.animateCandidateCommit(index)
        cancelPendingCandidateRerank()
        composer.select(originalCandidateIndex(index))
    }

    /** 输入框优先；输入框为空时才读取系统剪贴板最新的纯文本内容。 */
    private fun quickAiSource(connection: InputConnection): String {
        val fieldText = (
            connection.getTextBeforeCursor(3000, 0)?.toString().orEmpty() +
                connection.getSelectedText(0)?.toString().orEmpty() +
                connection.getTextAfterCursor(1500, 0)?.toString().orEmpty()
            ).trim()
        if (fieldText.isNotBlank()) return fieldText.takeLast(4500)
        return runCatching {
            val clip = getSystemService(ClipboardManager::class.java)?.primaryClip ?: return@runCatching ""
            if (clip.itemCount <= 0) return@runCatching ""
            clip.getItemAt(0).coerceToText(this).toString().trim().takeLast(4500)
        }.getOrDefault("")
    }

    /** AI 生成期间只在候选栏显示动效，不改写用户当前输入框的 composing 文本。 */
    private fun showQuickAiLoading(connection: InputConnection) {
        stopQuickAiLoading(clearText = true)
        quickAiLoadingConnection = connection
        val style = Settings.preferences(this).getInt(Settings.KEY_AI_LOADING_EFFECT, 0).coerceIn(0, 3)
        panel?.bar?.showAiGenerating(style)
    }

    /** 停止候选栏等待动效；输入框内容完全不受等待提示影响。 */
    private fun stopQuickAiLoading(clearText: Boolean, connection: InputConnection? = quickAiLoadingConnection) {
        val active = quickAiLoadingConnection
        if (connection != null && active != null && connection !== active) return
        quickAiLoadingConnection = null
        panel?.bar?.hideAiGenerating()
    }

    private fun finishQuickAiGeneration(connection: InputConnection, text: String?, error: String?) {
        if (quickAiLoadingConnection !== connection) return
        quickAiLoadingConnection = null
        panel?.bar?.hideAiGenerating()
        val committed = runCatching { connection.commitText(text.orEmpty(), 1) }.getOrDefault(false)
        if (text.isNullOrBlank()) {
            toast(error ?: "AI 没有生成可用内容")
        } else if (!committed) {
            toast("AI 结果上屏失败")
        }
    }

    private fun runQuickAiChat() {
        val connection = currentInputConnection ?: run { toast("当前没有可用的输入框"); return }
        val info = currentInputEditorInfo ?: run { toast("无法识别当前输入框"); return }
        if (composer.privateInput || composer.directInput || info.wantsPrivacy() ||
            (info.inputType and android.text.InputType.TYPE_MASK_VARIATION) in setOf(
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            )
        ) { toast("当前输入框不支持 AI 快捷生成"); return }
        val contextText = quickAiSource(connection)
        if (contextText.isBlank()) { toast("输入框和剪贴板都没有可用内容"); return }
        val targetPackage = info.packageName
        val targetField = info.fieldId
        val sequence = ++quickAiSequence
        showQuickAiLoading(connection)
        aiChat.suggestReplies(contextText) { result ->
            if (sequence != quickAiSequence) return@suggestReplies
            val current = currentInputEditorInfo
            if (current == null || current.packageName != targetPackage || current.fieldId != targetField || currentInputConnection !== connection) return@suggestReplies
            result.onSuccess { replies ->
                val reply = replies.firstOrNull()?.trim().orEmpty()
                finishQuickAiGeneration(connection, reply.takeIf(String::isNotEmpty), if (reply.isEmpty()) "AI 对话没有生成可用内容" else null)
            }.onFailure { finishQuickAiGeneration(connection, null, it.message ?: "AI 对话生成失败") }
        }
    }

    private fun runQuickAiExpression() {
        val connection = currentInputConnection ?: run { toast("当前没有可用的输入框"); return }
        val info = currentInputEditorInfo ?: run { toast("无法识别当前输入框"); return }
        if (composer.privateInput || composer.directInput || info.wantsPrivacy() ||
            (info.inputType and android.text.InputType.TYPE_MASK_VARIATION) in setOf(
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            )
        ) { toast("当前输入框不支持 AI 快捷生成"); return }
        val contextText = quickAiSource(connection)
        if (contextText.isBlank()) { toast("输入框和剪贴板都没有可用内容"); return }
        val targetPackage = info.packageName
        val targetField = info.fieldId
        val sequence = ++quickAiSequence
        showQuickAiLoading(connection)
        aiExpression.generate(contextText) { result ->
            if (sequence != quickAiSequence) return@generate
            val current = currentInputEditorInfo
            if (current == null || current.packageName != targetPackage || current.fieldId != targetField || currentInputConnection !== connection) return@generate
            result.onSuccess { groups ->
                val expression = groups.firstNotNullOfOrNull { group -> group.items.firstOrNull()?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
                finishQuickAiGeneration(connection, expression.takeIf(String::isNotEmpty), if (expression.isEmpty()) "AI 情景表达没有生成可用内容" else null)
            }.onFailure { finishQuickAiGeneration(connection, null, it.message ?: "AI 情景表达生成失败") }
        }
    }

    /** 用户确认上屏后，把连续两词及以上的短语缩写写入本机常用语词库。 */
    override fun onPhraseCommitted(text: String) {
        // 只在主线程读取 Core 当前输入模式并取得分词结果；逐字转拼音、组合码生成和文件写入移到后台。
        if (text.isBlank() || composer.privateInput || composer.directInput || !composer.chinese) return
        phraseMemoryHandler.post { rememberPhraseShortcuts(text) }
    }

    /** 密码、NO_SUGGESTIONS、NO_PERSONALIZED_LEARNING 与直输框均关闭本地联想和学习。 */
    private fun isNgramPredictionDisabled(info: EditorInfo? = currentInputEditorInfo): Boolean {
        if (info == null || !::composer.isInitialized) return true
        val type = info.inputType
        val inputClass = type and android.text.InputType.TYPE_MASK_CLASS
        val variation = type and android.text.InputType.TYPE_MASK_VARIATION
        val password = (inputClass == android.text.InputType.TYPE_CLASS_TEXT &&
            variation in setOf(
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            )) || (inputClass == android.text.InputType.TYPE_CLASS_NUMBER &&
            variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        val noSuggestions = inputClass == android.text.InputType.TYPE_CLASS_TEXT &&
            type and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
        return password || noSuggestions || info.wantsPrivacy() ||
            composer.privateInput || composer.directInput || compactVoiceEffectActive
    }

    /** 光标前紧邻字符必须是文字或数字；空白、标点、符号及空上下文均不触发联想。 */
    private fun hasWordImmediatelyBeforeCursor(text: String): Boolean {
        if (text.isEmpty()) return false
        val codePoint = text.codePointBefore(text.length)
        return Character.isLetterOrDigit(codePoint)
    }

    /** 光标紧邻标点/符号时停止连续联想，避免把符号当成词语上下文。 */
    private fun endsWithSymbolOrPunctuation(text: String): Boolean {
        if (text.isEmpty()) return false
        val codePoint = text.codePointBefore(text.length)
        return when (Character.getType(codePoint)) {
            Character.CONNECTOR_PUNCTUATION.toInt(),
            Character.DASH_PUNCTUATION.toInt(),
            Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
            Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.MATH_SYMBOL.toInt(),
            Character.CURRENCY_SYMBOL.toInt(),
            Character.MODIFIER_SYMBOL.toInt(),
            Character.OTHER_SYMBOL.toInt() -> true
            else -> false
        }
    }

    override fun predictNext(before: String, callback: (List<String>) -> Unit) {
        val connection = currentInputConnection ?: return
        if (!hasWordImmediatelyBeforeCursor(before) || endsWithSymbolOrPunctuation(before)) {
            ngramPredictionSequence++
            lastNgramContext = null
            lastNgramSuggestionCount = 0
            callback(emptyList())
            return
        }
        if (!::ngramStore.isInitialized || !isInputViewShown ||
            isNgramPredictionDisabled() || hasActiveSelection || panel?.openPanel != null
        ) {
            callback(emptyList())
            return
        }
        val request = ++ngramPredictionSequence
        ngramHandler.post {
            val result = runCatching { ngramStore.next(before, 8) }.getOrDefault(emptyList())
            candidateRerankHandler.post {
                if (request != ngramPredictionSequence || !::composer.isInitialized ||
                    !isInputViewShown || currentInputConnection !== connection || composer.isComposing ||
                    isNgramPredictionDisabled() || hasActiveSelection || panel?.openPanel != null ||
                    shownPreedit.isNotEmpty()
                ) return@post
                val liveBefore = runCatching {
                    connection.getTextBeforeCursor(80, 0)?.toString().orEmpty()
                }.getOrDefault("")
                if (liveBefore == before) {
                    lastNgramContext = before.takeLast(80)
                    lastNgramSuggestionCount = result.size
                    callback(result)
                }
            }
        }
    }

    override fun learnCommittedText(before: String, committed: String) {
        tokens.onCommitted(connection, committed, tokenInfoCanLearn)
        if (!::ngramStore.isInitialized || isNgramPredictionDisabled() ||
            !composer.options.learning || committed.isBlank() || committed.length > 12 ||
            committed.any(Char::isWhitespace)
        ) return
        ngramHandler.post {
            runCatching { ngramStore.learn(before, committed) }
                .onFailure { AppLog.warn("[NGRAM] personal learning failed: ${it.javaClass.simpleName}") }
        }
    }

    override fun rememberStructuredToken(token: String) {
        if (::composer.isInitialized && !composer.privateInput && !composer.directInput) {
            // 同时写入 TokenMemory 与旧 StructuredTokenStore；前者用于统一前缀计数/近期排序，
            // 后者保留原有格式匹配与结构化编码补全，避免只进一套索引导致“已输入却没记忆”。
            if (::tokens.isInitialized && tokenInfoCanLearn) tokens.learn(token)
            StructuredTokenStore.remember(this, token)
        }
    }

    override fun structuredTokenSuggestions(prefix: String): List<String> {
        if (!::composer.isInitialized || composer.privateInput || composer.directInput) return emptyList()
        val remembered = if (::tokens.isInitialized) tokens.suggest(prefix, passwordEchoEnabled, composer.privateInput) else emptyList()
        return (remembered + StructuredTokenStore.suggest(this, prefix)).distinct().take(5)
    }

    private val tokenInfoCanLearn: Boolean
        get() = ::composer.isInitialized && tokens.canLearn(currentInputEditorInfo, passwordEchoEnabled, composer.privateInput, composer.directInput)

    /**
     * 复制后主动折叠仍然存在的选区到选区末尾。
     *
     * 某些宿主（尤其是自定义编辑框）在复制后仍保留选区；紧接着的键盘滑行输入
     * 会被宿主当作替换选区，从而让刚复制的原文看起来“消失”。这里只移动光标，
     * 不提交文本、不删除内容，也不改变后续滑行输入本身。
     */
    private fun collapseCopiedSelectionAtEnd(expectedText: String): Boolean {
        val connection = currentInputConnection ?: return false
        val extracted = runCatching {
            connection.getExtractedText(ExtractedTextRequest(), 0)
        }.getOrNull() ?: return false
        val snapshot = extracted.text?.toString().orEmpty()
        val start = minOf(extracted.selectionStart, extracted.selectionEnd)
        val end = maxOf(extracted.selectionStart, extracted.selectionEnd)
        if (start < 0 || end <= start || end > snapshot.length) {
            AppLog.info("[EDIT_SHORTCUT] copy_selection_collapse skipped reason=no_valid_selection")
            return false
        }
        val selected = snapshot.substring(start, end)
        if (selected != expectedText) {
            AppLog.info("[EDIT_SHORTCUT] copy_selection_collapse skipped reason=selection_changed selectedLength=${selected.length} expectedLength=${expectedText.length}")
            return false
        }
        // ExtractedText 的 selection 偏移相对于 startOffset；setSelection 使用编辑框绝对偏移。
        val cursor = extracted.startOffset + end
        val collapsed = runCatching { connection.setSelection(cursor, cursor) }.getOrDefault(false)
        AppLog.info("[EDIT_SHORTCUT] copy_selection_collapse result=$collapsed startOffset=${extracted.startOffset} selectionEnd=$end cursor=$cursor")
        return collapsed
    }

    /** Z/X/C/V 下滑编辑操作：交由当前输入框执行系统标准上下文菜单动作。 */
    override fun onEditShortcut(action: KeyboardView.EditShortcut) {
        // The Wi-Fi panel owns its own focused field; never let clipboard shortcuts edit the host app.
        if (panel?.dispatchInternalEditShortcut(action) == true) return
        if (ClipboardPanel.isSearchEditorActive(this)) return
        AppLog.info("[EDIT_SHORTCUT] action=${action} editor=${currentInputEditorInfo?.packageName} field=${currentInputEditorInfo?.fieldId}")
        // COPY 独立走只读选区读取，绝不调用 cut/copy 上下文菜单，也不向 InputConnection 提交或删除文字。
        if (action == KeyboardView.EditShortcut.COPY) {
            val info = currentInputEditorInfo
            val variation = info?.inputType?.and(android.text.InputType.TYPE_MASK_VARIATION) ?: 0
            val passwordField = variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            if (passwordField || composer.privateInput || composer.directInput) {
                toast("当前输入框不允许复制")
                return
            }
            val connection = currentInputConnection
            // 只通过 ExtractedText 快照读取选区；不调用可能被宿主自定义实现的 getSelectedText，
            // 不调用 cut、commitText 或任何删除动作，避免表格/富文本编辑器的选区副作用。
            val textToCopy = runCatching {
                val extracted = connection?.getExtractedText(ExtractedTextRequest(), 0)
                    ?: return@runCatching ""
                val snapshot = extracted.text?.toString().orEmpty()
                val start = minOf(extracted.selectionStart, extracted.selectionEnd)
                val end = maxOf(extracted.selectionStart, extracted.selectionEnd)
                AppLog.info("[EDIT_SHORTCUT] copy_selection startOffset=${extracted.startOffset} selectionStart=${extracted.selectionStart} selectionEnd=${extracted.selectionEnd} snapshotLength=${snapshot.length}")
                if (start >= 0 && end > start && end <= snapshot.length) snapshot.substring(start, end)
                else ""
            }.getOrDefault("")
            if (textToCopy.isEmpty()) {
                toast("请先选中要复制的文字")
                return
            }
            copyToClipboard(textToCopy)
            lastCopiedSelection = textToCopy
            lastCopiedSelectionAt = android.os.SystemClock.elapsedRealtime()
            val selectionCollapsed = collapseCopiedSelectionAtEnd(textToCopy)
            AppLog.info("[EDIT_SHORTCUT] copy_completed length=${textToCopy.length} selectionCollapsed=$selectionCollapsed; editor text preserved")
            return
        }

        if (action == KeyboardView.EditShortcut.PASTE) {
            // 纯文本粘贴直接提交到当前 InputConnection，避免部分宿主（微信等）
            // 在 performContextMenuAction(paste) 时短暂切换焦点并触发 IME 窗口闪现。
            val connection = currentInputConnection
            val clipText = runCatching {
                getSystemService(ClipboardManager::class.java)
                    ?.primaryClip
                    ?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)
                    ?.coerceToText(this)
                    ?.toString()
            }.getOrNull()
            if (connection != null && !clipText.isNullOrEmpty()) {
                // 剪贴板是外部整段文本，不把它误当成用户逐词输入的联想上下文。
                suppressSuggestionsUntilTyping()
                val pasted = runCatching { connection.commitText(clipText, 1) }.getOrDefault(false)
                if (pasted) {
                    composer.invalidateEditHistory()
                    return
                }
            }
        }

        // 复制后微信等编辑器可能仍保留原选区；紧接着的误触 CUT 会让用户误以为复制内容丢失。
        // 若剪切目标仍是刚复制的同一段文字，短暂拦截破坏性操作，要求重新选择后再剪切。
        if (action == KeyboardView.EditShortcut.CUT) {
            val copied = lastCopiedSelection
            val age = android.os.SystemClock.elapsedRealtime() - lastCopiedSelectionAt
            if (!copied.isNullOrEmpty() && age in 0L..5_000L) {
                val selectedNow = runCatching {
                    val extracted = currentInputConnection?.getExtractedText(ExtractedTextRequest(), 0)
                        ?: return@runCatching ""
                    val snapshot = extracted.text?.toString().orEmpty()
                    val start = minOf(extracted.selectionStart, extracted.selectionEnd)
                    val end = maxOf(extracted.selectionStart, extracted.selectionEnd)
                    if (start >= 0 && end > start && end <= snapshot.length) snapshot.substring(start, end) else ""
                }.getOrDefault("")
                if (selectedNow == copied) {
                    AppLog.warn("[EDIT_SHORTCUT] cut_blocked_recent_copy ageMs=$age length=${copied.length}")
                    toast("刚复制的文字已保留；如需剪切，请重新选择后操作")
                    return
                }
            }
        }

        val actionId = when (action) {
            KeyboardView.EditShortcut.SELECT_ALL -> android.R.id.selectAll
            KeyboardView.EditShortcut.CUT -> android.R.id.cut
            KeyboardView.EditShortcut.COPY -> android.R.id.copy
            KeyboardView.EditShortcut.PASTE -> android.R.id.paste
        }
        if (action == KeyboardView.EditShortcut.PASTE) {
            // 系统上下文菜单粘贴也可能只触发 selection 更新；先设置保护，阻止其触发下一词联想。
            suppressSuggestionsUntilTyping()
        }
        if (currentInputConnection?.performContextMenuAction(actionId) != true) {
            toast("当前输入框暂不支持此操作")
        } else if (action == KeyboardView.EditShortcut.CUT || action == KeyboardView.EditShortcut.PASTE) {
            composer.invalidateEditHistory()
        }
    }
    override fun onKeyChoice(text: String) {
        // 字母键上滑选标点走 onKeyChoice，而不是 onKey；先确认候选栏当前高亮的字词，不能让 Composer 直接 selectFirst() 上屏拼音。
        val isPunctuation = text.isNotEmpty() &&
            text.all { !it.isLetterOrDigit() && !it.isWhitespace() }
        if (isPunctuation && shownPreedit.isNotEmpty() && shownCandidates.isNotEmpty() && !composer.isEnglishComposerActive) {
            val selectedIndex = (panel?.bar?.selectedCandidateIndex ?: 0)
                .coerceIn(0, shownCandidates.lastIndex)
            pendingCandidateCommitIndex = selectedIndex
            panel?.bar?.animateCandidateCommit(selectedIndex)
            cancelPendingCandidateRerank()
            val target = currentInputConnection
            target?.beginBatchEdit()
            try {
                composer.select(originalCandidateIndex(selectedIndex))
                composer.onKeyChoice(text)
            } finally {
                target?.endBatchEdit()
            }
            return
        }
        composer.onKeyChoice(text)
    }

    override fun onLanguageChoice(index: Int) = composer.chooseLanguage(Language.entries[index])

    /** 语言换了：记进设置（自己写的不重建键盘），中英键跟着重画。 */
    override fun onLanguageChanged() {
        writeSettings {
            Settings.preferences(this).edit()
                .putString(Settings.KEY_LANGUAGE, composer.language.name)
                .putString(Settings.KEY_PARTNER, composer.partner.name)
                .commit()
        }
        showKeyboard()
    }

    override fun onCursorMove(steps: Int) {
        if (passwordEchoEnabled) {
            if (steps == 0) return
            val code = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            repeat(kotlin.math.abs(steps)) {
                val ic = currentInputConnection
                ic?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                ic?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            }
            val next = (passwordGuard.cursor + steps).coerceIn(0, passwordCommitted.length)
            passwordGuard.setCursor(next)
            panel?.bar?.refreshPassword()
            return
        }
        composer.moveCursor(steps)
    }

    override fun onCandidateSwipeStart(): Boolean {
        if (shownCandidates.isEmpty() || panel?.openPanel != null) return false
        // 空格键与键盘面板共用同一个预选会话；避免上一笔未结束的索引残留。
        if (spaceCandidateSwipeIndex >= 0) onCandidateSwipeEnd(commit = false)
        spaceCandidateSwipeIndex = (panel?.bar?.selectedCandidateIndex ?: 0)
            .takeIf { it in shownCandidates.indices } ?: 0
        panel?.beginCandidateBrowsing()
        panel?.setCandidateGestureSelection(spaceCandidateSwipeIndex)
        return true
    }

    override fun onCandidateSwipe(steps: Int) {
        if (spaceCandidateSwipeIndex < 0 || shownCandidates.isEmpty()) return
        val next = (spaceCandidateSwipeIndex + steps).coerceIn(0, shownCandidates.lastIndex)
        if (next == spaceCandidateSwipeIndex) return
        spaceCandidateSwipeIndex = next
        panel?.setCandidateGestureSelection(next)
    }

    override fun onCandidateSwipeEnd(commit: Boolean) {
        val selected = spaceCandidateSwipeIndex
        spaceCandidateSwipeIndex = -1
        panel?.setCandidateGestureSelection(-1)
        if (commit && selected in shownCandidates.indices) {
            // 与点按共用提交入口；动画 Emoji 会在这里导出并发送，不能绕过 trySendAnimatedEmoji。
            onSelect(selected)
        }
    }

    override fun onSideItem(item: String) = composer.onSideItem(item)

    override fun onSelect(index: Int) {
        if (trySendAnimatedEmoji(index)) return
        val handwriting = handwritingCandidates
        if (handwriting != null) {
            handwritingAutoCommit?.let(handwritingAutoCommitHandler::removeCallbacks)
            handwritingAutoCommit = null;
            val text = handwriting.getOrNull(index) ?: return
            handwritingCandidates = null
            handwritingRequestId++
            val committed = runCatching { currentInputConnection?.commitText(text, 1) == true }.getOrDefault(false)
            if (committed) {
                // 让宿主 selection 更新触发联想；同时主动刷新本地 completion，候选栏不再被手写分支清空。
                panel?.bar?.setGestureSelection(-1)
                composer.refreshCompletions()
            }
            return
        }
        pendingCandidateCommitIndex = index
        panel?.bar?.animateCandidateCommit(index)
        cancelPendingCandidateRerank()
        composer.select(originalCandidateIndex(index))
    }

    /**
     * 动画 Emoji 的发送策略：
     * 1) 编辑器声明 image/gif 时先用 commitContent；
     * 2) 否则探测当前应用是否注册 image/gif 的 ACTION_SEND 接收器（微信等）；
     * 3) 两者都不支持时不拦截原有 Unicode 候选选择。
     */
    private fun trySendAnimatedEmoji(index: Int): Boolean {
        // Emoji 联想本来就可能处于拼音预编辑状态；不能因 shownPreedit 非空而绕过 GIF 发送。
        val candidate = shownCandidates.getOrNull(index) ?: return false
        val bar = panel?.bar ?: return false
        if (!bar.isEmojiCandidate(index)) return false
        val editor = currentInputEditorInfo ?: return false
        val targetPackage = editor.packageName ?: return false
        val acceptsGifContent = editor.contentMimeTypes?.any {
            it.equals("image/gif", ignoreCase = true) || it.equals("image/*", ignoreCase = true)
        } == true
        val sendProbe = Intent(Intent.ACTION_SEND).setType("image/gif")
        val canReceiveGifShare = runCatching {
            packageManager.queryIntentActivities(sendProbe, 0)
                .any { it.activityInfo?.packageName == targetPackage }
        }.getOrDefault(false)
        if (!acceptsGifContent && !canReceiveGifShare && targetPackage != "com.tencent.mm") return false

        val outputDir = ClipboardImageProvider.imageDir(this)
        if (!outputDir.exists() && !outputDir.mkdirs()) return false
        val cleanupBefore = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        outputDir.listFiles()?.filter {
            it.name.startsWith("qj-emoji-") && it.name.endsWith(".gif") && it.lastModified() < cleanupBefore
        }?.forEach { it.delete() }
        val output = File(outputDir, "qj-emoji-${System.currentTimeMillis()}.gif")
        val editorPackageAtStart = targetPackage
        animatedEmojiHandler.post {
            val exported = runCatching { bar.exportAnimatedEmoji(index, output) }.getOrDefault(false)
            Handler(mainLooper).post {
                // 异步导出期间可能切换了应用或候选页；绝不把动画误发到另一个输入框。
                if (currentInputEditorInfo?.packageName != editorPackageAtStart ||
                    shownCandidates.getOrNull(index)?.text != candidate.text
                ) {
                    output.delete()
                    return@post
                }
                if (!exported) {
                    AppLog.info("[EMOJI_SEND] export_failed editor=$editorPackageAtStart candidate=$candidate")
                    output.delete()
                    toast("这个 Emoji 暂无动画素材，已按普通表情发送")
                    composer.select(originalCandidateIndex(index))
                    return@post
                }
                AppLog.info("[EMOJI_SEND] export_ok editor=$editorPackageAtStart bytes=${output.length()} mime=image/gif")
                val uri = ClipboardImageProvider.uriOf(output.absolutePath)
                val connection = currentInputConnection

                // 微信聊天编辑器即使接受 commitContent，也可能把 GIF 当作静态图片插入。
                // 对微信优先走应用分享入口，让微信按 GIF 文件导入并由用户选择聊天对象确认发送。
                val shouldTryAppShare = canReceiveGifShare || editorPackageAtStart == "com.tencent.mm"
                val shared = if (shouldTryAppShare) runCatching {
                    grantUriPermission(
                        editorPackageAtStart, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                    val share = Intent(Intent.ACTION_SEND).apply {
                        setPackage(editorPackageAtStart)
                        type = "image/gif"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newUri(contentResolver, "青简动画表情", uri)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(share)
                    true
                }.getOrDefault(false) else false
                if (shared) {
                    AppLog.info("[EMOJI_SEND] mode=app_share editor=$editorPackageAtStart mime=image/gif bytes=${output.length()}")
                    return@post
                }

                // 其他明确支持富媒体的编辑器，才尝试直接 commitContent。
                val committed = if (acceptsGifContent && connection != null) {
                    runCatching {
                        val description = ClipDescription("青简动画表情", arrayOf("image/gif"))
                        val content = InputContentInfo(uri, description)
                        connection.commitContent(
                            content,
                            InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                            null,
                        )
                    }.getOrDefault(false)
                } else false
                if (committed) {
                    AppLog.info("[EMOJI_SEND] mode=commitContent editor=$editorPackageAtStart mime=image/gif bytes=${output.length()}")
                    return@post
                }

                AppLog.info("[EMOJI_SEND] no_gif_transport editor=$editorPackageAtStart shareReceiver=$canReceiveGifShare acceptsContent=$acceptsGifContent")
                output.delete()
                toast("当前应用不支持发送 GIF，已按普通表情发送")
                composer.select(originalCandidateIndex(index))
            }
        }
        return true
    }

    override fun onSmartAction(text: String, action: String) {
        val number = Regex("(?<!\\d)(?:\\+?86[- ]?)?(1[3-9]\\d{9})(?!\\d)")
            .find(text)?.groupValues?.getOrNull(1)
        val intent = if (action == "phone") {
            Intent(Intent.ACTION_DIAL, Uri.parse(if (number == null) "tel:" else "tel:$number"))
        } else {
            Intent(Intent.ACTION_SENDTO, Uri.parse(if (number == null) "smsto:" else "smsto:$number"))
        }
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onMoveCaret(index: Int) = composer.moveCaret(index)

    override fun onSelectTranslation(index: Int, sense: Int) { cancelPendingCandidateRerank(); composer.selectTranslation(originalCandidateIndex(index), sense) }

    override fun onForget(index: Int) {
        cancelPendingCandidateRerank()
        val candidate = shownCandidates.getOrNull(index) ?: return
        val text = candidate.text

        // 英文记忆常只有 forgettable、没有 structured；两套本机索引都删
        if (candidate.structured || candidate.forgettable) {
            if (::tokens.isInitialized) tokens.forget(text)
            StructuredTokenStore.forget(this, text)
        }

        if (candidate.structured) {
            composer.refreshCompletions()
        } else {
            runCatching { composer.forget(originalCandidateIndex(index)) }
        }

        // 立刻从当前栏去掉，避免点了删除仍挂着
        val remaining = shownCandidates.filterNot {
            it.text == text && (it.structured || it.forgettable)
        }
        showComposition(shownPreedit, remaining, animateCandidates = false)
        if (::composer.isInitialized) composer.refreshCompletions()
        toast("已删除")
    }

    override fun showNotice(text: String) = toast(text)

    override fun openSymbolPanel() = openPanel(PanelKind.SYMBOLS)

    override fun onToolbar(tool: ToolbarTool) {
        // 再点当前已打开面板对应的工具图标：直接回到键盘，而不是重复打开同一面板。
        val current = activePanelState
        val tappedCurrentPanel = when (tool) {
            ToolbarTool.EMOJI -> current == PanelKind.EMOJI
            ToolbarTool.KEYBOARDS -> current == PanelKind.KEYBOARDS
            ToolbarTool.SYMBOLS -> current == PanelKind.SYMBOLS
            ToolbarTool.CLIPBOARD -> current == PanelKind.CLIPBOARD || current == PanelKind.PIECES
            ToolbarTool.DOWNLOAD_PRO -> current == PanelKind.DOWNLOAD_PRO
            ToolbarTool.TRANSLATE -> current == PanelKind.CONTEXT_TOOLS
            ToolbarTool.AI_EXPRESSION -> current == PanelKind.AI_EXPRESSION
            ToolbarTool.AI_CHAT -> current == PanelKind.AI_CHAT
            ToolbarTool.PHRASES -> current == PanelKind.PHRASES
            ToolbarTool.SETTINGS -> current == PanelKind.FUNCTIONS || current == PanelKind.DYNAMIC_BACKGROUND ||
                current == PanelKind.KEY_EFFECTS || current == PanelKind.TOOLBAR
            ToolbarTool.WIFI -> current == PanelKind.WIFI
            else -> false
        }
        if (tappedCurrentPanel) {
            onToolbarKeyboard()
            return
        }
        when (tool) {
            ToolbarTool.EMOJI -> openPanel(PanelKind.EMOJI)
            ToolbarTool.KEYBOARDS -> openPanel(PanelKind.KEYBOARDS)
            ToolbarTool.VOICE -> voiceInput()
            ToolbarTool.SYMBOLS -> openPanel(PanelKind.SYMBOLS)
            ToolbarTool.CLIPBOARD -> clipboard()
            ToolbarTool.DOWNLOAD_PRO -> openPanel(PanelKind.DOWNLOAD_PRO)
            ToolbarTool.TRANSLATE -> toggleTranslate()
            ToolbarTool.AI_EXPRESSION -> openPanel(PanelKind.AI_EXPRESSION)
            ToolbarTool.AI_CHAT -> openPanel(PanelKind.AI_CHAT)
            ToolbarTool.RESIZE -> startResize()
            ToolbarTool.PHRASES -> openPanel(PanelKind.PHRASES)
            ToolbarTool.SWITCH_INPUT_METHOD -> switchInputMethod()
            ToolbarTool.SETTINGS -> openSettings()
            ToolbarTool.SCAN -> openBarcodeScanner()
            ToolbarTool.WIFI -> openPanel(PanelKind.WIFI)
        }
    }

    override fun onToolbarKeyboard() {
        closePanel()
        // 面板遮住候选栏期间收到的验证码先留在本机；返回键盘后立即补显。
        Handler(mainLooper).post { showLatestClipboardNotice() }
    }

    override fun openFunctions() = openPanel(PanelKind.FUNCTIONS)

    override fun onPasswordClipboard() = openPanel(PanelKind.CLIPBOARD)

    /** 密码候选栏点击明文：将本地完整缓冲替换当前密码输入内容并提交。 */
    override fun onRandomPasswordSheetRequested(config: RandomPasswordConfig) {
        panel?.showRandomPasswordSheet(config) { generated -> onRandomPasswordGenerated(generated) }
    }

    /** Random password: sync editor text and local password echo buffer in one batch. */
    override fun onRandomPasswordGenerated(password: String) {
        if (!passwordEchoEnabled) return
        val ic = currentInputConnection ?: return
        passwordCommitted.setLength(0)
        passwordCommitted.append(password)
        passwordGuard.mirrorFrom(passwordCommitted)
        passwordGuard.setCursor(password.length)
        try {
            ic.beginBatchEdit()
            ic.finishComposingText()
            val before = runCatching { ic.getTextBeforeCursor(2048, 0)?.length ?: 0 }.getOrDefault(0)
            val after = runCatching { ic.getTextAfterCursor(2048, 0)?.length ?: 0 }.getOrDefault(0)
            if (before > 0 || after > 0) ic.deleteSurroundingText(before, after)
            ic.commitText(password, 1)
        } finally {
            runCatching { ic.endBatchEdit() }
        }
        panel?.bar?.refreshPassword()
    }

    override fun onPasswordPreviewCommit() {
        if (!passwordEchoEnabled) return
        val ic = currentInputConnection ?: return
        if (passwordCommitted.isEmpty()) return
        val text = passwordCommitted.toString()
        try {
            ic.beginBatchEdit()
            ic.finishComposingText()
            val before = runCatching { ic.getTextBeforeCursor(2048, 0)?.length ?: 0 }.getOrDefault(0)
            val after = runCatching { ic.getTextAfterCursor(2048, 0)?.length ?: 0 }.getOrDefault(0)
            if (before > 0 || after > 0) ic.deleteSurroundingText(before, after)
            ic.commitText(text, 1)
        } finally {
            runCatching { ic.endBatchEdit() }
        }
        passwordGuard.mirrorFrom(passwordCommitted)
        panel?.bar?.refreshPassword()
    }

    private fun openBarcodeScanner() {
        // 悬浮扫码直接从输入法服务启动非焦点前台服务，不经过 Activity。
        // Activity 即使只闪现一帧也可能让微信/企业微信暂时收起输入法或切换编辑器焦点。
        if (ScanPreferences.isFloating(this) &&
            android.provider.Settings.canDrawOverlays(this) &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                ContextCompat.startForegroundService(this, Intent(this, ScanOverlayService::class.java))
            }.onFailure {
                AppLog.error("[SCAN_DIAG] direct floating scanner start failed: ${it.javaClass.simpleName}: ${it.message}")
                toast("悬浮扫码启动失败，请检查相机和悬浮窗权限")
            }
            return
        }
        // 普通全屏模式或尚未授权时沿用 Activity 流程（Activity 会处理权限申请）。
        startActivity(Intent(this, BarcodeScannerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun openPanel(kind: PanelKind) {
        AppLog.info("[CLIPBOARD_LIFECYCLE] openPanel requested=$kind previous=${panel?.openPanel} active=$activePanelState editor=${currentInputEditorInfo?.packageName}/${currentInputEditorInfo?.fieldId}")
        // 翻译条是独立浮层，不属于普通面板栈；切换到任意功能页时先收起它。
        if (editor is TranslateBar) closeEditor()
        activePanelState = kind
        activePanelEditorPackage = currentInputEditorInfo?.packageName
        if (isClipboardPanel(kind)) {
            clipboardPanelEditorPackage = currentInputEditorInfo?.packageName
            clipboardPanelOwnerFieldId = currentInputEditorInfo?.fieldId
        } else {
            clipboardPanelEditorPackage = null
            clipboardPanelOwnerFieldId = null
        }
        val needsContext = kind == PanelKind.AI_EXPRESSION || kind == PanelKind.AI_CHAT ||
            kind == PanelKind.CONTEXT_TOOLS
        val info = currentInputEditorInfo
        val variation = info?.inputType?.and(android.text.InputType.TYPE_MASK_VARIATION) ?: 0
        val passwordField = variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        // 不从密码、私密或直接输入框读取上下文。文字工具优先取用户明确选中的文字，
        // 没有选区时只读取光标前最多 800 字；打开面板本身不会触发任何云端请求。
        val safeToRead = needsContext && !composer.privateInput && !composer.directInput && !passwordField
        val selected = if (safeToRead && kind == PanelKind.CONTEXT_TOOLS) {
            currentInputConnection?.getSelectedText(0)?.toString().orEmpty()
        } else ""
        val source = if (safeToRead) {
            val input = currentInputConnection
            if (kind == PanelKind.CONTEXT_TOOLS) {
                selected.takeIf { it.isNotBlank() }
                    ?: input?.getTextBeforeCursor(800, 0)?.toString().orEmpty().takeLast(800)
            } else {
                val before = input?.getTextBeforeCursor(2500, 0)?.toString().orEmpty()
                val after = input?.getTextAfterCursor(1500, 0)?.toString().orEmpty()
                (before + after).takeLast(4000)
            }
        } else ""
        // 文字工具仅展示本地识别结果；只有用户点击具体 AI 操作时才会请求云端。
        val panelText = if (kind == PanelKind.NETWORK_EMOJI) {
            // 候选栏入口传入明确命中的表情词；从 Emoji 分类进入时，回退当前首个候选词。
            pendingNetworkEmojiQuery?.takeIf { it.isNotBlank() }
                ?: shownCandidates.firstOrNull()?.text.orEmpty()
        } else source
        if (kind == PanelKind.NETWORK_EMOJI) pendingNetworkEmojiQuery = null
        panel?.open(kind, panelText, selected.isNotBlank())
        showKeyboard()
        if (kind == PanelKind.CLIPBOARD) {
            // 打开历史面板只刷新列表，不向历史写入。
            // 系统剪贴板的新内容仍由 OnPrimaryClipChangedListener 收录。
            // 用户在面板里删除的条目，不会因为再次打开而被补录回来。
            panel?.refreshClipboard()
        }
    }

    override fun closePanel() {
        // 返回键关的是语音面板：这一段不要了
        if (voice.active) {
            voice.cancel()
            return
        }
        val candidates = panel?.openPanel == PanelKind.CANDIDATES
        activePanelState = null
        activePanelEditorPackage = null
        clipboardPanelEditorPackage = null
        clipboardPanelOwnerFieldId = null
        panel?.close()
        if (panel?.openPanel != PanelKind.WIFI) editor = null
        showKeyboard()
        // 单字是展开面板里的筛选：收起就回到全部候选
        if (candidates && composer.singleChars) composer.toggleSingleChars()
        // 从剪贴板/工具面板返回键盘后，按粘贴后的光标上下文立即恢复下一词联想。
        if (!composer.isComposing) composer.refreshCompletions()
    }

    override fun commitText(text: String) {
        // 表情面板点击不能只提交 Unicode 字符；有本地动画资源时导出 GIF 并交给宿主应用发送。
        if (panel?.openPanel == PanelKind.EMOJI && trySendAnimatedEmojiText(text)) return
        // 其他面板（符号、颜文字等）维持原有提交逻辑。
        composer.commitPanelText(sanitizeClipboardForCommit(text))
    }

    /** 表情面板的格子点击入口。候选栏选择由 trySendAnimatedEmoji(index) 处理。 */
    private fun trySendAnimatedEmojiText(text: String): Boolean {
        val isEmoji = text.codePoints().anyMatch { codePoint ->
            codePoint in 0x1F000..0x1FAFF ||
                codePoint in 0x2600..0x27BF ||
                codePoint in 0x2300..0x23FF ||
                codePoint in 0x2B00..0x2BFF
        }
        if (!isEmoji) return false
        val editor = currentInputEditorInfo ?: return false
        val targetPackage = editor.packageName ?: return false
        val acceptsGifContent = editor.contentMimeTypes?.any {
            it.equals("image/gif", ignoreCase = true) || it.equals("image/*", ignoreCase = true)
        } == true
        val sendProbe = Intent(Intent.ACTION_SEND).setType("image/gif")
        val canReceiveGifShare = runCatching {
            packageManager.queryIntentActivities(sendProbe, 0)
                .any { it.activityInfo?.packageName == targetPackage }
        }.getOrDefault(false)
        if (!acceptsGifContent && !canReceiveGifShare && targetPackage != "com.tencent.mm") return false

        val outputDir = ClipboardImageProvider.imageDir(this)
        if (!outputDir.exists() && !outputDir.mkdirs()) return false
        val cleanupBefore = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        outputDir.listFiles()?.filter {
            it.name.startsWith("qj-emoji-") && it.name.endsWith(".gif") && it.lastModified() < cleanupBefore
        }?.forEach { it.delete() }
        val output = File(outputDir, "qj-emoji-${System.currentTimeMillis()}.gif")
        val editorPackageAtStart = targetPackage
        animatedEmojiHandler.post {
            val exported = runCatching { panelEmojiExporter.exportGif(text, output) }.getOrDefault(false)
            Handler(mainLooper).post {
                if (currentInputEditorInfo?.packageName != editorPackageAtStart) {
                    output.delete()
                    return@post
                }
                if (!exported) {
                    AppLog.info("[EMOJI_SEND] panel_export_failed editor=$editorPackageAtStart text=$text")
                    output.delete()
                    toast("这个 Emoji 暂无动画素材，已按普通表情发送")
                    composer.commitPanelText(text)
                    return@post
                }

                AppLog.info("[EMOJI_SEND] panel_export_ok editor=$editorPackageAtStart bytes=${output.length()} mime=image/gif")
                val uri = ClipboardImageProvider.uriOf(output.absolutePath)
                val connection = currentInputConnection
                val shouldTryAppShare = canReceiveGifShare || editorPackageAtStart == "com.tencent.mm"
                val shared = if (shouldTryAppShare) runCatching {
                    grantUriPermission(editorPackageAtStart, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val share = Intent(Intent.ACTION_SEND).apply {
                        setPackage(editorPackageAtStart)
                        type = "image/gif"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newUri(contentResolver, "青简动画表情", uri)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(share)
                    true
                }.getOrDefault(false) else false
                if (shared) {
                    AppLog.info("[EMOJI_SEND] panel_mode=app_share editor=$editorPackageAtStart mime=image/gif bytes=${output.length()}")
                    return@post
                }

                val committed = if (acceptsGifContent && connection != null) runCatching {
                    val description = ClipDescription("青简动画表情", arrayOf("image/gif"))
                    connection.commitContent(
                        InputContentInfo(uri, description),
                        InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
                        null,
                    )
                }.getOrDefault(false) else false
                if (committed) {
                    AppLog.info("[EMOJI_SEND] panel_mode=commitContent editor=$editorPackageAtStart mime=image/gif bytes=${output.length()}")
                    return@post
                }

                AppLog.info("[EMOJI_SEND] panel_no_transport editor=$editorPackageAtStart shareReceiver=$canReceiveGifShare acceptsContent=$acceptsGifContent")
                output.delete()
                toast("当前应用不支持发送 GIF，已按普通表情发送")
                composer.commitPanelText(text)
            }
        }
        return true
    }

    override fun insertAtCursor(text: String) {
        val ic = currentInputConnection ?: return
        runCatching {
            val selected = ic.getSelectedText(0)?.isNotEmpty() == true
            if (selected) {
                val extracted = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return
                val end = maxOf(extracted.selectionStart, extracted.selectionEnd)
                if (end >= 0) {
                    ic.setSelection(end, end)
                    hasActiveSelection = false
                } else return
            }
            if (!composer.commitExternalText(text, ic)) {
                toast("插入失败，当前输入框不支持此操作")
            }
        }.onFailure { toast("插入失败，当前输入框不支持此操作") }
    }

    override fun replaceSelectedText(text: String): Boolean {
        val ic = currentInputConnection ?: return false
        if (ic.getSelectedText(0).isNullOrEmpty()) return false
        // 选区替换暂不纳入普通撤销栈，避免在受限 InputConnection 上猜测被选中的原文。
        composer.invalidateEditHistory()
        val replaced = runCatching { ic.commitText(text, 1) }.getOrDefault(false)
        if (replaced) hasActiveSelection = false
        return replaced
    }

    override fun translateClipboardText(text: String, targetLanguage: String?) {
        val source = text.trim()
        if (source.isBlank()) {
            toast("这条剪贴板记录没有可翻译的文字")
            return
        }
        val config = CloudConfig.load(this)
        if (!config.ready) {
            needsSetup(getString(R.string.translate_needs_setup), CloudSettingsActivity::class.java)
            return
        }
        val target = currentInputConnection
        if (target == null) {
            toast("当前输入框暂不可用")
            return
        }
        clipboardTranslationEngine?.close()
        clipboardTranslationEngine = null
        toast("正在翻译剪贴板内容…")
        val request = TranslationEngine(this, targetLanguage) { ready ->
            val active = clipboardTranslationEngine ?: return@TranslationEngine
            if (!ready) {
                clipboardTranslationEngine = null
                active.close()
                toast("翻译引擎初始化失败")
                return@TranslationEngine
            }
            if (!active.translate(config, source)) {
                clipboardTranslationEngine = null
                active.close()
                toast("翻译请求发送失败")
                return@TranslationEngine
            }
            pollClipboardTranslation(active, target, 0)
        }
        clipboardTranslationEngine = request
    }

    private fun pollClipboardTranslation(engine: TranslationEngine, target: InputConnection, attempt: Int) {
        if (clipboardTranslationEngine !== engine) return
        val translated = runCatching { engine.poll() }.getOrNull()
        if (translated != null) {
            clipboardTranslationEngine = null
            engine.close()
            if (translated.isBlank()) toast("翻译失败，没有收到译文")
            else {
                runCatching { target.commitText(translated, 1) }
                    .onSuccess { toast("翻译已发送到当前输入框") }
                    .onFailure { toast("译文生成成功，但发送到输入框失败") }
            }
            return
        }
        if (attempt >= 150) {
            clipboardTranslationEngine = null
            engine.close()
            toast("翻译超时，请重试")
            return
        }
        Handler(mainLooper).postDelayed({ pollClipboardTranslation(engine, target, attempt + 1) }, 100L)
    }

/** 剪贴板上屏前移除双向控制符、零宽字符与 BOM；不改变正常空格/标点/国际号码前缀。 */
private fun sanitizeClipboardForCommit(raw: String): String = buildString(raw.length) {
    raw.forEach { ch ->
        val code = ch.code
        val invisible = code == 0x061C ||
            code in 0x200B..0x200F && code != 0x200D ||
            code in 0x202A..0x202E ||
            code in 0x2060..0x206F ||
            code == 0xFEFF
        if (!invisible) append(ch)
    }
}

    override fun commitClipboardText(text: String) {
        val prefs = Settings.preferences(this)
        val connection = currentInputConnection
        AppLog.info("clipboard commit: editor=${currentInputEditorInfo?.packageName}, enter=${prefs.getBoolean(Settings.KEY_CLIPBOARD_PASTE_ENTER, false)}, nextCell=${prefs.getBoolean(Settings.KEY_CLIPBOARD_PASTE_NEXT_CELL, false)}, panel=${panel?.openPanel}")
        // 点击项目只执行粘贴与可选的 Enter/Tab；绝不主动关闭剪贴板面板。
        // 剪贴板面板保持当前状态，用户只有点击面板返回键才会回到键盘。
        suppressSuggestionsUntilTyping()
        composer.commitPanelText(sanitizeClipboardForCommit(text), learn = false)
        if (connection != null) {
            when {
                prefs.getBoolean(Settings.KEY_CLIPBOARD_PASTE_NEXT_CELL, false) -> {
                    connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB))
                    connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TAB))
                }
                prefs.getBoolean(Settings.KEY_CLIPBOARD_PASTE_ENTER, false) -> {
                    if (!composer.commitExternalText("\n", connection)) {
                        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                        connection.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                    }
                }
            }
        }
        AppLog.info("clipboard paste completed; panel remains open")
    }

    override fun replaceInputText(text: String): Boolean {
        val ic = currentInputConnection ?: return false
        val before = ic.getTextBeforeCursor(10000, 0)?.toString() ?: return false
        val after = ic.getTextAfterCursor(10000, 0)?.toString() ?: return false
        val cursor = before.length
        aiReplacementUndo = (before + after) to cursor
        composer.invalidateEditHistory()
        return runCatching {
            ic.beginBatchEdit()
            try {
                if (!ic.performContextMenuAction(android.R.id.selectAll)) return false
                ic.commitText(text, 1)
            } finally {
                ic.endBatchEdit()
            }
        }.getOrDefault(false)
    }

    override fun undoInputReplacement(): Boolean {
        val saved = aiReplacementUndo ?: return false
        val ic = currentInputConnection ?: return false
        return runCatching {
            ic.beginBatchEdit()
            try {
                if (!ic.performContextMenuAction(android.R.id.selectAll)) return false
                ic.commitText(saved.first, 1)
                val position = saved.second.coerceIn(0, saved.first.length)
                ic.setSelection(position, position)
                aiReplacementUndo = null
                true
            } finally {
                ic.endBatchEdit()
            }
        }.getOrDefault(false)
    }

    override fun deleteBackward() = composer.onKey(Key.Backspace)

    override fun startResize() {
        closePanel()
        panel?.bar?.startResize()
    }

    override fun switchInputMethod() {
        getSystemService(InputMethodManager::class.java).showInputMethodPicker()
    }

    override fun chooseLayout(layout: Settings.Layout) {
        closePanel()
        composer.chooseLanguage(Language.CHINESE)
        Settings.preferences(this).edit().putString(Settings.KEY_LAYOUT, layout.name).apply()
    }

    override fun chooseEnglish() {
        closePanel()
        composer.chooseLanguage(Language.ENGLISH)
    }

    override fun chooseJapanese() {
        closePanel()
        composer.chooseLanguage(Language.JAPANESE)
    }

    override val english: Boolean get() = !composer.chinese && !composer.japanese

    override val japanese: Boolean get() = composer.japanese

    override fun setToggle(key: String, on: Boolean) {
        reopenPanel = panel?.openPanel
        val edit = Settings.preferences(this).edit().putBoolean(key, on)
        if (key == Settings.KEY_KEYBOARD_HANDWRITING) {
            edit.putBoolean(Settings.KEY_KEYBOARD_HANDWRITING_WORDS, false)
            if (on) edit.putBoolean(Settings.KEY_KEYBOARD_CANDIDATE_SWIPE, false)
        } else if (on && key == Settings.KEY_KEYBOARD_CANDIDATE_SWIPE) {
            edit.putBoolean(Settings.KEY_KEYBOARD_HANDWRITING, false)
                .putBoolean(Settings.KEY_KEYBOARD_HANDWRITING_WORDS, false)
        }
        edit.apply()
    }

    override fun setChoice(key: String, value: String) {
        reopenPanel = panel?.openPanel
        Settings.preferences(this).edit().putString(key, value).apply()
    }

    override fun setIntChoice(key: String, value: Int) {
        reopenPanel = panel?.openPanel
        Settings.preferences(this).edit().putInt(key, value).apply()
    }

    override fun refreshKeyboardSettings() {
        reopenPanel = panel?.openPanel
        // 重新读取 Settings 快照并创建绘制层；onCreateInputView 会按 reopenPanel 恢复当前设置面板。
        setInputView(createInputViewForRebuild())
    }

    override fun refreshToolbarIconEffects() {
        panel?.refreshToolbarIconEffects()
    }

    override fun refreshTextEffects() {
        panel?.refreshTextEffects(Settings.load(this))
    }

    /** 面板开着时系统返回键先关面板。 */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // 翻译条是自绘编辑器，Ctrl+V 必须由它消费，不能落到宿主当前输入框。
        if (keyCode == KeyEvent.KEYCODE_V && event.isCtrlPressed && editor is TranslateBar) {
            return (editor as? TranslateBar)?.pasteClipboard() == true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0 && panel?.dismissFloatingCandidateWindow() == true) {
            backConsumed = true
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && event.repeatCount == 0 && panel?.openPanel != null) {
            closePanel()
            backConsumed = true
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && backConsumed) {
            backConsumed = false
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun openSettings() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_TAB, MainActivity.TAB_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        )
    }

    private fun onHideKeyboard() {
        val current = panel
        if (current?.dismissFloatingCandidateWindow() == true) return
        if (current == null) {
            requestHideSelf(0)
            return
        }
        current.animateOut { requestHideSelf(0) }
    }

    private fun onBottomAction(action: BottomAction) = when (action) {
        BottomAction.SWITCH_INPUT_METHOD -> switchInputMethod()
        BottomAction.VOICE -> voiceInput()
        BottomAction.CLIPBOARD -> clipboard()
        BottomAction.HIDE_KEYBOARD -> onHideKeyboard()
        BottomAction.NONE -> Unit
    }

    /** 工具栏、全面屏底栏与空格键下滑的剪贴板入口。 */
    private fun clipboard() = openPanel(PanelKind.CLIPBOARD)

    /**
     * 将用户确认上屏的中文按 Core 分词，保存所有连续二词及以上片段的逐字拼音首字母。
     * 使用常用语的本机存储，因此可随既有短语备份/恢复，并由 Core 作为个人候选召回。
     */
    private fun rememberPhraseShortcuts(text: String) {
        if (text.isBlank()) return
        // 使用 Android ICU 中文分词器在后台切词，避免为了自动记忆再次同步调用 Core/JNI。
        val iterator = BreakIterator.getWordInstance(java.util.Locale.CHINA)
        iterator.setText(text)
        val pieces = mutableListOf<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val piece = text.substring(start, end)
            if (piece.any { char -> isHanCodePoint(char.code) }) pieces += piece
            start = end
            end = iterator.next()
        }
        if (pieces.isEmpty()) return
        val maxCode = PhraseRules.maxCode.takeIf { it > 0 } ?: 32
        val known = ClipboardStore.phrases(this).phrases
            .mapTo(mutableSetOf()) { it.text to it.code }
        var changed = false
        // 同时保存单个词和连续 2～5 词组合；这样“安装包”这类单个分词也能记住 azb。
        // 5 词以上另外保存完整短句，避免超长句产生大量重复条目。
        val spans = mutableListOf<Pair<Int, Int>>()
        for (start in pieces.indices) {
            for (length in 1..minOf(5, pieces.size - start)) {
                spans += start to (start + length)
            }
        }
        if (pieces.size > 5) spans += 0 to pieces.size
        for ((start, end) in spans) {
            val phrase = pieces.subList(start, end).joinToString("")
            // 同一词保存多种可输入码：全拼首字母，以及从前往后逐步展开的混合简拼。
            // 例如“主题色”会记住 zts、zhuts、zhutis、zhutise，方便用户按习惯缩写召回。
            for (code in pinyinShortcutVariants(phrase)) {
                if (code.length !in 2..maxCode || !known.add(phrase to code)) continue
                ClipboardStore.addPhrase(this, phrase, "自动记忆", code)
                changed = true
            }
        }
        if (changed) candidateRerankHandler.post { if (::engine.isInitialized) engine.reloadPhrases(ClipboardStore.userDir(this)) }
    }

    private fun isHanCodePoint(codePoint: Int): Boolean =
        Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN

    /** 逐字取得无声调拼音，保留音节边界供多种简拼编码使用。 */
    private fun pinyinSyllables(text: String): List<String> =
        text.codePoints().toArray().asSequence().mapNotNull { codePoint ->
            if (!isHanCodePoint(codePoint)) return@mapNotNull null
            val raw = phraseTransliterator.transliterate(String(Character.toChars(codePoint))).lowercase()
            Normalizer.normalize(raw, Normalizer.Form.NFD)
                .filter { it in 'a'..'z' }
                .takeIf(String::isNotEmpty)
        }.toList()

    /**
     * 生成逐步展开的简拼：首字母码 + 前缀音节逐个展开的混合码。
     * 三字词“主题色”对应 zts / zhuts / zhutis / zhutise。
     * 长句不做指数级组合，只保存逐段展开码，控制个人词库体积。
     */
    private fun pinyinShortcutVariants(text: String): Set<String> {
        val syllables = pinyinSyllables(text)
        if (syllables.isEmpty()) return emptySet()
        val variants = linkedSetOf(syllables.joinToString("") { it.first().toString() })
        if (syllables.size <= 6) {
            val combinations = 1 shl syllables.size
            for (mask in 1 until combinations) {
                variants += syllables.mapIndexed { index, syllable ->
                    if ((mask and (1 shl index)) != 0) syllable else syllable.first().toString()
                }.joinToString("")
            }
        } else {
            for (expanded in 1..syllables.size) {
                variants += syllables.mapIndexed { index, syllable ->
                    if (index < expanded) syllable else syllable.first().toString()
                }.joinToString("")
            }
            variants += syllables.joinToString("")
        }
        return variants
    }

    override val clipboardLimit: Int get() = Settings.load(this).clipboardLimit

    override fun openPieces(text: String) {
        panel?.open(PanelKind.PIECES, text)
    }

    override fun textPieces(text: String): List<String> = engine.textPieces(text)

    override fun phrasesChanged() = engine.reloadPhrases(ClipboardStore.userDir(this))

    override fun requestWifiPermission() {
        startActivity(Intent(this, LocationPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun voiceNeedsSetup() = needsSetup(getString(R.string.voice_needs_setup), VoiceSettingsActivity::class.java)

    /**
     * 要先配好才能用的功能（语音、快捷翻译）：在工具栏的位置放一句提示，点它打开 [page]；
     * 不只弹 toast：toast 一闪就过，也没有去设置的路。键盘没建起来时退回 toast。
     */
    private fun needsSetup(message: String, page: Class<*>) {
        val bar = panel?.bar ?: return toast(message)
        closePanel()
        bar.showNotice(message) {
            startActivity(Intent(this, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun composeText(text: String) {
        currentInputConnection?.setComposingText(text, 1)
    }

    override fun finishComposeText() {
        currentInputConnection?.finishComposingText()
    }

    override fun copyToClipboard(text: String) {
        // 复制出口也统一规范化：历史记录的号码清理不能代替系统剪贴板实际写入。
        // 仅当整段内容可识别为单个电话号码时去掉空白，普通文本保持原样。
        val clipboardText = ScanContent.normalizePhoneSpacing(text)
        val manager = getSystemService(ClipboardManager::class.java)
        if (manager == null) {
            AppLog.error("[EDIT_SHORTCUT] copy_failed reason=clip_manager_unavailable")
            toast("复制失败：系统剪贴板不可用")
            return
        }
        runCatching {
            manager.setPrimaryClip(ClipData.newPlainText(ClipSourceResolver.OWN_LABEL, clipboardText))
            val readBack = manager.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(this)?.toString()
            AppLog.info("[EDIT_SHORTCUT] clip_write length=${clipboardText.length} verified=${readBack == clipboardText}")
            // 主动捕获一次，避免 ROM 未及时派发 OnPrimaryClipChanged 回调时历史记录漏项。
            // Watcher 的短时去重会合并这次主动捕获与系统回调。
            clipboardWatcher.capture()
            toast("已复制")
        }.onFailure {
            AppLog.error("[EDIT_SHORTCUT] copy_failed reason=${it.javaClass.simpleName}: ${it.message}")
            toast("复制失败，请重试")
        }
    }

    /**
     * 剪贴板里点了图片：输入框收图片就用 `commitContent` 发过去（对方经 [ClipboardImageProvider] 临时授权读），
     * 不收的就放回系统剪贴板，让用户长按粘贴。
     */
    override fun commitImage(path: String) {
        val uri = ClipboardImageProvider.uriOf(path)
        val mime = ClipboardImageProvider.mimeOf(path)
        val editorPackage = currentInputEditorInfo?.packageName
        val connection = currentInputConnection

        // GIF 在微信等编辑器中即使 commitContent 返回 true，也可能只按静态图片导入。
        // 对明确支持 GIF 分享的目标优先交给目标应用按动画文件导入。
        if (mime.equals("image/gif", ignoreCase = true) && !editorPackage.isNullOrBlank()) {
            val shareProbe = Intent(Intent.ACTION_SEND).setType("image/gif")
            val canReceiveGifShare = runCatching {
                packageManager.queryIntentActivities(shareProbe, 0)
                    .any { it.activityInfo?.packageName == editorPackage }
            }.getOrDefault(false)
            if (canReceiveGifShare || editorPackage == "com.tencent.mm") {
                val shared = runCatching {
                    grantUriPermission(editorPackage, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val share = Intent(Intent.ACTION_SEND).apply {
                        setPackage(editorPackage)
                        type = "image/gif"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newUri(contentResolver, "青简动画表情", uri)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(share)
                    true
                }.getOrDefault(false)
                if (shared) return
            }
        }

        val accepts = currentInputEditorInfo?.contentMimeTypes.orEmpty()
            .any { ClipDescription.compareMimeTypes(mime, it) }
        if (accepts && connection != null) {
            val info = InputContentInfo(uri, ClipDescription("图片", arrayOf(mime)), null)
            if (connection.commitContent(info, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)) return
        }
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newUri(contentResolver, "图片", uri))
        toast("这里不能直接发图片，已放进剪贴板，长按输入框粘贴")
    }

    /** 加 / 改常用语：收起面板，键盘上方摆编辑框，打的字进编辑框；完成或收起回常用语页。 */
    override fun editPhrase(phrase: PhraseItem?, group: String) {
        closeEditor()
        closePanel()
        composer.abandon()
        val groups = ClipboardStore.phrases(this).groups.let { if (group in it) it else it + group }
        val editor = PhraseEditor(
            this, Palette.of(this), groups, phrase, group,
            onDone = { text, chosenGroup, code ->
                val saved = if (phrase == null) {
                    ClipboardStore.addPhrase(this, text, chosenGroup, code)
                } else {
                    ClipboardStore.updatePhrase(this, phrase.index, text, chosenGroup, code)
                }
                if (!saved.operationSucceeded) {
                    toast(if (text.isBlank()) "常用语内容不能为空" else saved.operationError ?: "常用语保存失败，详细原因请查看 qingjian-phrases 日志")
                } else {
                    ClipboardPanel.lastGroup = chosenGroup.trim().ifEmpty { PhraseRules.defaultGroup }
                    phrasesChanged()
                    closeEditor()
                    openPanel(PanelKind.PHRASES)
                }
            },
            onCancel = {
                closeEditor()
                openPanel(PanelKind.PHRASES)
            },
            onFocusCode = { code ->
                composer.abandon()
                composer.directInput = code || currentInputEditorInfo?.wantsDirectInput() == true
                showKeyboard()
            },
        )
        engine.setMetered(false)
        this.editor = editor
        panel?.showEditor(editor)
    }

    override fun editClip(index: Int, text: String) {
        closeEditor()
        closePanel()
        composer.abandon()
        // 关面板后恢复动态/主题背景，避免键盘与编辑条落到黑色衬底
        panel?.refreshDynamicBackground()
        val editor = PhraseEditor(
            this, Palette.of(this), emptyList(), null, "",
            onDone = { edited, _, _ ->
                ClipboardStore.edit(this, index, text, edited, clipboardLimit)
                ClipboardSync.changed()
                closeEditor()
                openPanel(PanelKind.CLIPBOARD)
            },
            onCancel = {
                closeEditor()
                openPanel(PanelKind.CLIPBOARD)
            },
            onFocusCode = {},
            clip = text,
        )
        engine.setMetered(false)
        this.editor = editor
        panel?.showEditor(editor)
    }
    /**
     * 工具栏的翻译：开快捷翻译条（再点一下收起，译文留着）。没配云端就提示去设置。
     * 方向胶囊写学习语言。
     */
    private fun toggleTranslate(initialText: String? = null) {
        if (editor is TranslateBar) {
            closeEditor()
            panel?.bar?.setActivePanel(null)
            return
        }
        if (!cloud.sync(translate = true)) {
            needsSetup(getString(R.string.translate_needs_setup), CloudSettingsActivity::class.java)
            return
        }
        closeEditor()
        val replacingFunctionPanel = panel?.openPanel != null
        if (replacingFunctionPanel) {
            activePanelState = null
            activePanelEditorPackage = null
            clipboardPanelEditorPackage = null
            clipboardPanelOwnerFieldId = null
        }
        // 每次打开翻译前从设置重新同步 Stack 的视频/光效层，避免沿用旧面板状态。
        panel?.refreshDynamicBackground()
        composer.abandon()
        val bar = TranslateBar(
            this,
            Palette.of(this),
            partner = "英",
            onSource = quickTranslate::onSource,
            onConfirm = { closeEditor() },
            onCancel = {
                quickTranslate.discard()
                closeEditor()
            },
            initialText = initialText.orEmpty(),
        )
        quickTranslate.bar = bar
        engine.setMetered(false)
        editor = bar
        if (replacingFunctionPanel) panel?.replacePanelWithEditor(bar)
        else panel?.showEditor(bar)
        panel?.bar?.setActivePanel(PanelKind.CONTEXT_TOOLS)
        showKeyboard()
    }

    private fun closeEditor() {
        if (editor == null) return
        val closingTranslate = editor is TranslateBar
        // 快捷翻译收起（确定、再点图标、换输入框）都把已有的译文落定；取消在这之前已经撤掉了
        if (closingTranslate) quickTranslate.finish()
        composer.abandon()
        // 编辑条里打的字不进应用，不算「打了多少字」；收起后照常记
        engine.setMetered(true)
        editor = null
        composer.directInput = currentInputEditorInfo?.wantsDirectInput() == true
        panel?.showEditor(null)
        if (closingTranslate) panel?.bar?.setActivePanel(null)
        showKeyboard()
    }

    /** 工具栏的话筒、全面屏底栏的语音键：点一下开始说，说完点「完成」。 */
    private fun voiceInput() {
        voice.toggle()
    }

    override fun onVoiceHold(): Boolean = voice.start(holding = true)

    override fun onVoiceDrag(screenX: Float, screenY: Float) = voice.drag(screenX, screenY)

    override fun onVoiceRelease(cancel: Boolean) = voice.release(cancel)

    override fun onSwipe(input: String) {
        if (input.isNotEmpty()) suppressLocalAiUntilTyping = false
        composer.onSwipe(input)
    }

    /** 新一轮书写开始时，取消上一个字符候选的自动上屏倒计时。 */
    override fun onHandwritingStarted() {
        // 新一笔落下意味着上一字已完成：若仍有手写候选，默认确认首选后再开始采集新字。
        handwritingAutoCommit?.let(handwritingAutoCommitHandler::removeCallbacks)
        handwritingAutoCommit = null
        if (!handwritingCandidates.isNullOrEmpty()) onSelect(0)
        handwritingRequestId++
    }

    /** 后台执行本机 StrokeTransformer 识别；几何重采样保留笔画曲线，本地上下文模型只重排已有候选。 */
    override fun onHandwriting(strokesJson: String) {
        val request = ++handwritingRequestId
        val connection = currentInputConnection
        val before = runCatching { connection?.getTextBeforeCursor(96, 0)?.toString().orEmpty() }.getOrDefault("")
        val after = runCatching { connection?.getTextAfterCursor(48, 0)?.toString().orEmpty() }.getOrDefault("")
        val strokeStats = runCatching {
            val strokes = org.json.JSONObject(strokesJson).getJSONArray("strokes")
            var points = 0
            for (i in 0 until strokes.length()) points += strokes.getJSONArray(i).length()
            "strokes=${strokes.length()} points=$points"
        }.getOrDefault("stroke_stats=invalid")
        android.util.Log.i("QJ_HANDWRITING", "request mode=offline-hybrid $strokeStats context_before=${before.length} context_after=${after.length}")
        Thread({
            val inference = runCatching { engine.recognizeHandwriting(strokesJson) }
            inference.exceptionOrNull()?.let { android.util.Log.e("QJ_HANDWRITING", "offline character recognition failed", it) }
            val raw = inference.getOrNull()
            if (raw == null) android.util.Log.e("QJ_HANDWRITING", "offline character recognition returned null")
            val parsed = runCatching {
                val array = org.json.JSONArray(raw ?: return@runCatching emptyList<Pair<String, Double>>())
                buildList {
                    for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        val text = item.optString("label")
                        val score = item.optDouble("score", 0.0).takeIf { it.isFinite() } ?: 0.0
                        if (text.isNotBlank() && text != "?" && none { it.first == text }) add(text to score)
                    }
                }
            }.getOrDefault(emptyList())
            val texts = parsed.map { it.first }
            val topScore = parsed.firstOrNull()?.second ?: 0.0
            Handler(Looper.getMainLooper()).post {
                if (request != handwritingRequestId || !isInputViewShown) return@post
                if (texts.isEmpty()) {
                    toast("没有识别到字符，请放慢书写并稍后停笔")
                    return@post
                }
                fun display(ranked: List<String>) {
                    if (request != handwritingRequestId || !isInputViewShown) return
                    val finalTexts = ranked.filter { it in texts }.distinct() + texts.filterNot { it in ranked }
                    handwritingCandidates = finalTexts
                    shownPreedit = ""
                    shownCandidates = finalTexts.map { Candidate(it, emptyList()) }
                    candidateIndexMap = shownCandidates.indices.toList()
                    panel?.bar?.show("", shownCandidates)
                    AppLog.info("[HANDWRITING] mode=offline-hybrid candidate_count=${finalTexts.size} top_score=${"%.4f".format(java.util.Locale.ROOT, topScore)} context_rerank=${ranked != texts}")
                    // 低置信度时不自动提交，保留候选让用户确认，避免模型猜错后直接上屏。
                    // 上下文模型正在重排时也不提前提交，防止旧顺序抢先上屏。
                    if (topScore >= 0.92 && !(LocalAiModelManager.isEnabled(this@QingjianInputMethodService) &&
                                LocalAiModelManager.isInstalled(this@QingjianInputMethodService) &&
                                finalTexts.size > 1 && (before.isNotBlank() || after.isNotBlank()))
                    ) {
                        val autoCommit = Runnable {
                            if (request == handwritingRequestId && handwritingCandidates === finalTexts) onSelect(0)
                        }
                        handwritingAutoCommit = autoCommit
                        handwritingAutoCommitHandler.postDelayed(autoCommit, 900L)
                    }
                }
                handwritingCandidates = texts
                shownPreedit = ""
                shownCandidates = texts.map { Candidate(it, emptyList()) }
                candidateIndexMap = shownCandidates.indices.toList()
                panel?.bar?.show("", shownCandidates)
                val useLocalContext = texts.size > 1 && (before.isNotBlank() || after.isNotBlank()) &&
                    LocalAiModelManager.isEnabled(this@QingjianInputMethodService) &&
                    LocalAiModelManager.isInstalled(this@QingjianInputMethodService)
                if (useLocalContext) {
                    // 此模型只在本地已安装且用户启用时运行；不发网络请求、不生成新字，只能重排识别候选。
                    LocalAiModelManager.rerankCandidates(
                        this@QingjianInputMethodService, before, after, "手写识别", texts,
                    ) { ranked ->
                        if (request != handwritingRequestId || !isInputViewShown) return@rerankCandidates
                        display(ranked ?: texts)
                    }
                } else {
                    display(texts)
                }
            }
        }, "qingjian-handwriting").start()
    }

    /** 删除键可中止面板 AI，也可中止空格手势触发的快捷 AI 请求。 */
    private fun cancelQuickAiGeneration(): Boolean {
        val connection = quickAiLoadingConnection ?: return false
        quickAiSequence++
        aiChat.cancelCurrentRequest()
        aiExpression.cancelCurrentRequest()
        stopQuickAiLoading(clearText = true, connection = connection)
        toast("已取消 AI 生成")
        return true
    }

    override fun onBackspaceDown(): Boolean {
        if (ClipboardPanel.isSearchEditorActive(this)) return false
        // 删除键优先清除候选栏上方的临时提示，不触碰系统剪贴板或历史记录。
        if (panel?.bar?.fadeNoticeForBackspace() == true) return true
        // 剪贴板/常用语面板打开时，删除键先收起该面板，不误删宿主输入框文字。
        if (isClipboardPanel()) {
            closePanel()
            return true
        }
        // AI 取消必须消费整次按压（包括长按连删），不能在松手时继续删除输入框字符。
        if (panel?.cancelAiGeneration() == true) return true
        if (cancelQuickAiGeneration()) return true
        // 无拼音时删除键不再清空候选栏或触发淡出；正常删除后由 Composer 按新光标上下文刷新联想。
        composer.onBackspaceDown()
        return false
    }

    override fun onClearAll() {
        if (passwordEchoEnabled) {
            passwordClearAll()
            return
        }
        if (!ClipboardPanel.clearSearchQuery()) composer.clearAll()
    }

    override fun onClearBeforeCursor() {
        if (passwordEchoEnabled) {
            val at = passwordGuard.cursor.coerceIn(0, passwordCommitted.length)
            if (at > 0) {
                passwordCommitted.delete(0, at)
                currentInputConnection?.deleteSurroundingText(at, 0)
                passwordGuard.mirrorFrom(passwordCommitted)
                passwordGuard.setCursor(0)
                panel?.bar?.refreshPassword()
            }
            return
        }
        if (!ClipboardPanel.clearSearchQuery()) composer.clearBeforeCursor()
    }


    // 回车键写的字（发送、搜索…）照搬到面板右边的键上；多行框没有动作，写「完成」
    override fun openVoicePanel(actions: VoicePanel.Actions): VoicePanel? =
        panel?.openVoice((editor?.enterLabel ?: enterLabel) ?: getString(R.string.voice_done), actions)

    override fun showCompactVoiceEffect(): Boolean {
        val bar = panel?.bar ?: return false
        compactVoiceEffectActive = true
        // 使已经排队的异步重排失效，避免旧联想在语音动效启动后迟到并重新出现。
        candidateRerankSequence++
        candidateRerankRunnable?.let(candidateRerankHandler::removeCallbacks)
        candidateRerankRunnable = null
        // 进入语音动效时立即清空旧联想，避免语音实时转写期间候选词突然插入。
        shownCandidates = emptyList()
        candidateIndexMap = emptyList()
        renderShownComposition(shownPreedit, emptyList(), animateCandidates = false)
        bar.setCompactVoiceEffect(true)
        return true
    }

    override fun updateCompactVoiceEffect(bands: FloatArray) {
        panel?.bar?.setCompactVoiceEffect(true, bands)
    }

    override fun updateCompactVoiceFrame(frame: VoiceAudioFrame) {
        panel?.bar?.updateCompactVoiceFrame(frame)
    }

    override fun hideCompactVoiceEffect() {
        compactVoiceEffectActive = false
        panel?.bar?.setCompactVoiceEffect(false)
        // 语音结束后恢复正常联想；只在光标已折叠且没有拼音组句时刷新。
        if (::composer.isInitialized && !composer.isComposing && shownPreedit.isEmpty()) {
            composer.refreshCompletions()
        }
    }

    override fun hideKeyboard() = onHideKeyboard()

    override fun closeVoicePanel() {
        panel?.close()
    }

    override fun canStartVoice(): Boolean {
        val info = currentInputEditorInfo ?: return false
        val variation = info.inputType and android.text.InputType.TYPE_MASK_VARIATION
        val passwordField = variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        return !passwordField && !composer.privateInput && !composer.directInput
    }

    override fun correctVoiceText(text: String, callback: (Result<String>) -> Unit) {
        aiChat.correctVoiceText(text, callback)
    }

    override fun refineCommittedVoice(original: String, corrected: String): Boolean =
        composer.refineCommittedVoice(original, corrected)

    override fun undoVoice(): Boolean = composer.undo()

    override fun redoVoice(): Boolean = composer.redo()

    override fun prepareVoice() = composer.prepareVoice()

    // 走 [connection]：快捷翻译、常用语编辑条开着时字进编辑条
    override fun composeVoice(text: String) {
        val connection = connection ?: return
        connection.setComposingText(text, 1)
        if (text.isEmpty()) connection.finishComposingText()
    }

    override fun commitVoice(text: String) = composer.commitVoice(text)

    override fun performVoiceAction() {
        if (editor == null && enterLabel != null) performEditorAction()
    }

    override fun onResizeDrag(deltaPx: Float, done: Boolean) {
        val keyboard = panel?.keyboard ?: return
        val from = resizeFrom ?: Settings.load(this).heightPercent.also { resizeFrom = it }
        val percent = (from + deltaPx / keyboard.baseHeight * 100).toInt()
            .coerceIn(Settings.HEIGHT_MIN, Settings.HEIGHT_MAX)
        keyboard.setHeightPercent(percent)
        if (done) {
            resizeFrom = null
            writeSettings { Settings.preferences(this).edit().putInt(Settings.KEY_HEIGHT, percent).commit() }
        }
    }
}
