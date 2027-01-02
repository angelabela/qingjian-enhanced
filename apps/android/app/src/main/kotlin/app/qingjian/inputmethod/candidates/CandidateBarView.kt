package app.qingjian.inputmethod.candidates

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.Shader
import android.view.GestureDetector
import android.view.MotionEvent
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.qingjian.inputmethod.service.PasswordGuard
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.roundToInt
import kotlin.math.max
import kotlin.math.min
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.OverScroller
import kotlin.math.sin
import app.qingjian.inputmethod.R
import app.qingjian.inputmethod.core.frame.Candidate
import app.qingjian.inputmethod.core.AppLog
import app.qingjian.inputmethod.keyboard.Haptics
import app.qingjian.inputmethod.panel.base.PanelIcons
import app.qingjian.inputmethod.panel.PanelKind
import app.qingjian.inputmethod.popup.ChoicePopup
import app.qingjian.inputmethod.settings.ToolbarTool
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.theme.Palette
import app.qingjian.inputmethod.voice.VoiceAudioFrame

/**
 * 键盘上方那一条，三种样子：组句中是候选（[CandidateStrip]，布局快照来自 [source]，横向滑动、长按弹译词气泡），
 * 平时是工具栏（[Toolbar]，中间那排可横滑），调高度时是拖动手柄（[ResizeHandle]）。
 */
@SuppressLint("ViewConstructor")
class CandidateBarView(
    context: Context,
    private val palette: Palette,
    /** 候选字号档的倍数：调大时条跟着高，候选不被截。 */
    textScale: Float,
    private val source: StripSource,
    /** 工具栏中间那排放的工具（用户定制的）。 */
    tools: List<ToolbarTool>,
    private val listener: Listener,
    fontWeight: Settings.FontWeight = Settings.FontWeight.NORMAL,
    private var transparentBackground: Boolean = false,
    private val candidateTextStyles: CandidateTextStyleEngine.Config = CandidateTextStyleEngine.Config.defaults(palette.text, fontWeight),
    private val candidateEntryEffect: Int = 0,
    private val compactFloating: Boolean = false,
    private val keepFloatingVisible: Boolean = false,
) : View(context) {
    interface Listener {
        fun onSelect(index: Int)

        /** 候选是电话/短信关键词或手机号时，交给服务展示快捷动作。 */
        fun onSmartAction(text: String, action: String)

        /** 点了拼音行：光标挪到第 [index] 个字之后。 */
        fun onMoveCaret(index: Int)

        /** 长按气泡里选了译词：上屏第 [index] 个候选的第 [sense] 条译文。 */
        fun onSelectTranslation(index: Int, sense: Int)

        /** 长按气泡里选了「删除」：删第 [index] 个候选（用户词、学习记录）。 */
        fun onForget(index: Int)

        /** 工具栏中间那排点了一个工具；调高度在这里自己处理，不会传出去。 */
        fun onToolbar(tool: ToolbarTool)

        /** 工具栏左端的 logo：进功能面板。 */
        fun openFunctions()

        /** 工具栏右端：收起键盘。 */
        fun hideKeyboard()

        fun onToolbarKeyboard()

        /** 拖动调高度：[deltaPx] 是手指相对按下处往上走的距离，[done] 表示手指抬起。 */
        fun onResizeDrag(deltaPx: Float, done: Boolean)

        /** 点了候选右端的 ⌄：展开全部候选（[CandidateGrid]）。 */
        fun onExpand()

        /** 无拼音联想栏右端的删除按钮：只收起当前候选，不删除词库记录。 */
        fun onClearCandidates()

        /** 候选中出现常见表情语义词时，点击候选栏的小表情入口联网搜索。 */
        fun onNetworkEmojiSearch(query: String)

        /** 密码回显右侧剪贴板入口：打开输入法剪贴板面板。 */
        fun onPasswordClipboard()

        /** 点击密码明文区域：把当前缓冲整段提交到输入框。 */
        fun onPasswordPreviewCommit()

        /** Generate a random password and synchronize the editor/local password echo. */
        fun onRandomPasswordGenerated(password: String)

        /** 长按骰子时由输入面板在键盘按键区域显示参数层。 */
        fun onRandomPasswordSheetRequested(config: RandomPasswordConfig)
    }

    private val density = resources.displayMetrics.density
    private val fontScale = resources.displayMetrics.scaledDensity / density
    private val aiGeneratingMessages = listOf(
        "别急，正在为你准备，很快就会完成...",
        "稍等一会儿，这边正在处理，马上就能给你看到...",
        "稍等一下下嘛，正在努力生成中～",
        "再等我一下下呀，马上就好啦～",
        "正在生成中，乖乖等我几秒钟哦～",
        "再等我一下下嘛，正在努力生成中～",
        "内容还在生成中，稍等一会儿。",
        "AI正在生成内容，马上就好。"
    )
    private var aiGeneratingText = "AI正在生成"
    private val aiGeneratingPadLeft: Float
        get() = ((width - aiGeneratingTextWidth) * 0.5f).coerceAtLeast(8f * density)
    private val aiGeneratingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 15f * resources.displayMetrics.scaledDensity
        color = palette.text
        typeface = Typeface.DEFAULT
    }
    private val aiGeneratingDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.text }
    private val aiGeneratingMatrix = Matrix()
    private var aiGeneratingWidths = FloatArray(aiGeneratingText.length)
    private var aiGeneratingCharX = FloatArray(aiGeneratingText.length)
    private var aiGeneratingTextWidth = 0f

    private fun updateAiGeneratingMetrics() {
        aiGeneratingWidths = FloatArray(aiGeneratingText.length) { index ->
            aiGeneratingPaint.measureText(aiGeneratingText, index, index + 1)
        }
        aiGeneratingCharX = FloatArray(aiGeneratingText.length).also { positions ->
            var cursor = 0f
            positions.indices.forEach { index ->
                positions[index] = cursor
                cursor += aiGeneratingWidths[index]
            }
        }
        aiGeneratingTextWidth = aiGeneratingWidths.sum()
    }
    private val aiGeneratingFlowPeriod get() = max(aiGeneratingTextWidth * 1.2f, 80f * density)
    private val aiGeneratingBand get() = max(aiGeneratingTextWidth * 0.5f, 40f * density)
    private var aiGeneratingStyle = 0
    private var aiGeneratingStartedAt = 0L
    private var aiGeneratingShader: LinearGradient? = null
    private val networkEmojiBounds = RectF()
    private val networkEmojiPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    private val accessibilityManager =
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    private var accessibilityFocusedCandidate = -1
    private var hoveredAccessibilityCandidate = -1

    /** 候选条同样是 Canvas 自绘；只把当前可见候选暴露为虚拟按钮，不改变滑动/长按逻辑。 */
    private val candidateAccessibilityProvider = object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            val candidate = strip.candidates.getOrNull(virtualViewId) ?: return null
            val bounds = candidateAccessibilityBounds(virtualViewId) ?: return null
            val info = AccessibilityNodeInfo.obtain()
            info.setSource(this@CandidateBarView, virtualViewId)
            info.setParent(this@CandidateBarView)
            info.packageName = context.packageName
            info.className = "android.widget.Button"
            info.text = candidate.text
            info.contentDescription = "候选词 ${virtualViewId + 1}，${candidate.text}"
            info.isEnabled = this@CandidateBarView.isEnabled
            info.isVisibleToUser = true
            info.isFocusable = true
            info.isClickable = true
            info.isSelected = virtualViewId == gestureSelectionIndex ||
                virtualViewId == popupIndex || (gestureSelectionIndex < 0 && popupIndex < 0 &&
                virtualViewId == strip.firstDisplayableCandidateIndex)
            info.isAccessibilityFocused = accessibilityFocusedCandidate == virtualViewId
            info.setBoundsInParent(bounds)
            val screenBounds = Rect(bounds)
            val screenLocation = IntArray(2)
            getLocationOnScreen(screenLocation)
            screenBounds.offset(screenLocation[0], screenLocation[1])
            info.setBoundsInScreen(screenBounds)
            info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (accessibilityFocusedCandidate == virtualViewId) {
                info.addAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS)
            } else {
                info.addAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
            }
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (strip.candidates.getOrNull(virtualViewId) == null ||
                candidateAccessibilityBounds(virtualViewId) == null) return false
            when (action) {
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                    if (!accessibilityManager.isEnabled || accessibilityFocusedCandidate == virtualViewId) return false
                    if (accessibilityFocusedCandidate >= 0) {
                        sendCandidateAccessibilityEvent(
                            accessibilityFocusedCandidate,
                            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED,
                        )
                    }
                    accessibilityFocusedCandidate = virtualViewId
                    sendCandidateAccessibilityEvent(
                        virtualViewId,
                        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED,
                    )
                    invalidate()
                    return true
                }
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                    if (accessibilityFocusedCandidate != virtualViewId) return false
                    accessibilityFocusedCandidate = -1
                    sendCandidateAccessibilityEvent(
                        virtualViewId,
                        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED,
                    )
                    invalidate()
                    return true
                }
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    if (!isEnabled) return false
                    Haptics.tap(context)
                    animateCandidateCommit(virtualViewId)
                    listener.onSelect(virtualViewId)
                    sendCandidateAccessibilityEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                    return true
                }
            }
            return false
        }

        override fun findFocus(focus: Int): AccessibilityNodeInfo? =
            if (focus == AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) {
                createAccessibilityNodeInfo(accessibilityFocusedCandidate)
            } else null
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = candidateAccessibilityProvider

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        visibleAccessibilityCandidates().forEach { info.addChild(this, it) }
        val canScroll = !toolbarShown && maxScroll() > 0
        info.isScrollable = canScroll
        if (canScroll) {
            info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (!toolbarShown && !resizing) {
            val page = (stripWidth * 0.8f).roundToInt().coerceAtLeast(1)
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
                    val next = (scrollX + page).coerceAtMost(maxScroll())
                    if (next == scrollX) return false
                    scrollTo(next, 0)
                    invalidate()
                    notifyAccessibilityContentChanged()
                    return true
                }
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                    val next = (scrollX - page).coerceAtLeast(0)
                    if (next == scrollX) return false
                    scrollTo(next, 0)
                    invalidate()
                    notifyAccessibilityContentChanged()
                    return true
                }
            }
        }
        return super.performAccessibilityAction(action, arguments)
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (!accessibilityManager.isTouchExplorationEnabled) return super.onHoverEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val next = visibleAccessibilityCandidates().firstOrNull { id ->
                    candidateAccessibilityBounds(id)?.contains(event.x.toInt(), event.y.toInt()) == true
                } ?: -1
                if (next != hoveredAccessibilityCandidate) {
                    if (hoveredAccessibilityCandidate >= 0) {
                        sendCandidateAccessibilityEvent(
                            hoveredAccessibilityCandidate,
                            AccessibilityEvent.TYPE_VIEW_HOVER_EXIT,
                        )
                    }
                    hoveredAccessibilityCandidate = next
                    if (next >= 0) {
                        sendCandidateAccessibilityEvent(next, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
                    }
                }
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                if (hoveredAccessibilityCandidate >= 0) {
                    sendCandidateAccessibilityEvent(
                        hoveredAccessibilityCandidate,
                        AccessibilityEvent.TYPE_VIEW_HOVER_EXIT,
                    )
                    hoveredAccessibilityCandidate = -1
                }
            }
        }
        return true
    }

    private fun visibleAccessibilityCandidates(): List<Int> =
        if (toolbarShown || resizing || strip.isEmpty) emptyList()
        else strip.candidates.indices.filter { candidateAccessibilityBounds(it) != null }

    private fun candidateAccessibilityBounds(index: Int): Rect? {
        if (toolbarShown || resizing || strip.isEmpty) return null
        val word = strip.wordRect(index) ?: return null
        val inset = strip.leftInsetPx(stripWidth)
        val bounds = Rect(
            (word.left + inset - scrollX).roundToInt(),
            word.top.roundToInt(),
            (word.right + inset - scrollX).roundToInt(),
            word.bottom.roundToInt(),
        )
        if (expandable) bounds.right = minOf(bounds.right, stripWidth)
        return bounds.takeIf { it.intersect(0, 0, stripWidth, height) && it.width() > 0 && it.height() > 0 }
    }

    private fun clearReplacedAccessibilityTargets(nextCandidates: List<Candidate>) {
        val focused = accessibilityFocusedCandidate
        if (focused >= 0 && strip.candidates.getOrNull(focused) != nextCandidates.getOrNull(focused)) {
            accessibilityFocusedCandidate = -1
            sendCandidateAccessibilityEvent(focused, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
        }
        val hovered = hoveredAccessibilityCandidate
        if (hovered >= 0 && strip.candidates.getOrNull(hovered) != nextCandidates.getOrNull(hovered)) {
            hoveredAccessibilityCandidate = -1
            sendCandidateAccessibilityEvent(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        }
    }

    private fun sendCandidateAccessibilityEvent(virtualViewId: Int, eventType: Int) {
        val candidate = strip.candidates.getOrNull(virtualViewId) ?: return
        val event = AccessibilityEvent.obtain(eventType)
        event.packageName = context.packageName
        event.className = "android.widget.Button"
        event.setSource(this, virtualViewId)
        event.text.add(candidate.text)
        event.isEnabled = isEnabled
        val accepted = parent?.requestSendAccessibilityEvent(this, event) == true
        if (!accepted) event.recycle()
    }

    private fun notifyAccessibilityContentChanged() {
        if (isAttachedToWindow && accessibilityManager.isEnabled) {
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }
    }
    private var adaptiveVideoTextColor: Int? = null
    private var passwordPreviewBackgroundLuminance: Float? = null
    // 给候选字、拼音与译文留出更充足的垂直空间；大字档按比例继续增高，避免内容被候选栏裁切。
    val barHeight = (if (compactFloating) 48f else 66f) * density * maxOf(1f, textScale * fontScale) +
        if (candidateTextStyles.preset == Settings.TextEffectPreset.REFLECTION) 0.7f * 20f * resources.displayMetrics.scaledDensity else 0f
    private val strip = CandidateStrip(
        context, this,
        density, barHeight, textScale, palette.gloss, fontWeight, transparentBackground,
        palette.brand, palette.text, candidateTextStyles, fallbackBackgroundColor = palette.board,
        scaledDensity = resources.displayMetrics.scaledDensity, entryEffect = candidateEntryEffect,
        compactInsets = compactFloating,
    )
    init {
        setLayerType(if (candidateEntryEffect == 14) View.LAYER_TYPE_SOFTWARE else View.LAYER_TYPE_HARDWARE, null)
    }
    /** 扩展候选面板直接复用候选栏的样式引擎，保证颜色、字重、字号和特效配置完全一致。 */
    val candidateTextStyleEngine: CandidateTextStyleEngine get() = strip.textStyles

    /** 更新候选区角色样式，保留候选栏与其手势状态。 */
    fun refreshTextEffects(next: Settings) {
        val color = next.candidateTextColor.takeIf { it != 0 } ?: palette.text
        passwordPreviewTextColor = color
        strip.updateTextStyle(
            next.candidateFontSize / 20f,
            next.candidateFontWeight,
            CandidateTextStyleEngine.Config.forPreset(color, next.candidateFontWeight, next.candidateTextPreset, next.candidateFontFamily, next.candidateFontFilePath),
            Settings.preferences(context).getInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, 12).let { if (it == 7) 5 else it.coerceIn(0, 14) },
        )
        val entryEffect = Settings.preferences(context).getInt(Settings.KEY_CANDIDATE_ENTRY_EFFECT, 12)
        // FLUID 的 Goo 模糊/融合需要软件层；其余效果恢复硬件层以减少 GPU/CPU 开销。
        setLayerType(if (entryEffect == 14) View.LAYER_TYPE_SOFTWARE else View.LAYER_TYPE_HARDWARE, null)
        // CandidateStrip 是数据/绘制状态对象而非 View；由外层候选栏触发 Canvas 重绘。
        invalidate()
        postInvalidateOnAnimation()
    }

    private val toolbar = Toolbar(context, palette, density, barHeight, tools) { invalidate() }
    private var adaptiveToolbarBackgroundSampler: (() -> IntArray)? = null

    /** 由输入面板提供逐图标键帽取样器；在工具栏绘制时读取当前滚动位置。 */
    fun setAdaptiveToolbarBackgroundSampler(sampler: (() -> IntArray)?) {
        adaptiveToolbarBackgroundSampler = sampler
        invalidate()
    }

    fun setAiMode(enabled: Boolean) { toolbar.aiMode = enabled; invalidate() }
    fun setActivePanel(kind: PanelKind?) { toolbar.setActivePanel(kind); invalidate() }
    /** 显示/更新候选栏精简语音频谱；false 时以动画收起并恢复原有工具槽位。 */
    fun setCompactVoiceEffect(active: Boolean, bands: FloatArray? = null) {
        if (active) toolbarInertia.stop()
        toolbar.setCompactVoiceEffect(active, bands)
        invalidate()
    }
    fun updateCompactVoiceFrame(frame: VoiceAudioFrame) {
        toolbar.updateCompactVoiceFrame(frame)
        invalidate()
    }

    /** Apply changed voice animation preferences to the already-visible compact effect. */
    fun refreshVoiceEffects() {
        toolbar.refreshCompactVoiceStyle()
        invalidate()
    }
    private val resizeHandle = ResizeHandle(
        palette, density, barHeight,
        onDrag = listener::onResizeDrag,
        onDone = { resizing = false },
    )

    private var resizing = false
        set(value) {
            field = value
            invalidate()
        }

    // 防止同一候选快照被上游重复回调时再次关闭弹层、重置滚动并触发重复布局。
    private var lastShownPreedit: String? = null
    private var lastShownCandidates: List<Candidate>? = null
    private var passwordModeGuard: PasswordGuard? = null
    private val passwordPreview = PasswordPreview()
    private val randomPasswordPrefs by lazy { context.getSharedPreferences("random_password_sheet", Context.MODE_PRIVATE) }
    private fun loadRandomPasswordConfig(): RandomPasswordConfig {
        val p = randomPasswordPrefs
        return RandomPasswordConfig(
            length = p.getInt("length", 12), useDigits = p.getBoolean("useDigits", true),
            useLetters = p.getBoolean("useLetters", true), useSymbols = p.getBoolean("useSymbols", true),
            letterCase = p.getInt("letterCase", 2), preciseCounts = p.getBoolean("preciseCounts", false),
            digitCount = p.getInt("digitCount", 4), letterCount = p.getInt("letterCount", 6),
            symbolCount = p.getInt("symbolCount", 2),
        ).also { it.clamp() }
    }
    private val randomPasswordConfig = loadRandomPasswordConfig()
    private var randomPasswordSheet: RandomPasswordSheet? = null
    private var randomIconDownAt = 0L
    private val randomIconLongMs = 380L
    private val randomIconLongPress = Runnable {
        if (randomIconDownAt != 0L && passwordModeGuard != null) {
            randomIconDownAt = 0L
            openRandomPasswordSheet()
        }
    }
    private var passwordPreviewTextColor: Int = Settings.load(context).candidateTextColor.takeIf { it != 0 } ?: palette.text
    private val popup = ChoicePopup(this, palette)
    private val idleHandler = Handler(Looper.getMainLooper())
    private var idleFadeStartedAt = 0L
    /** 用户横向浏览当前这组无拼音联想后，保持候选可见；直到候选组/输入状态真正变化。 */
    private var suppressIdleFadeForCurrentCandidates = false
    private val idleFadeDurationMs = 1_100L
    private var repaintPosted = false
    /** 帧快照与当前候选短暂不同步时，最多跨数个显示帧重试；不做无限重绘。 */
    private var layoutRetryCount = 0
    private val deferredRepaint = Runnable {
        repaintPosted = false
        if (isAttachedToWindow) repaint()
    }
    private val hideIdleCandidates = Runnable {
        if (strip.isEmpty || !isAttachedToWindow) return@Runnable
        idleFadeStartedAt = android.os.SystemClock.uptimeMillis()
        invalidate()
        postInvalidateOnAnimation()
    }
    private var commitFlyText: String? = null
    private var commitFlyStartedAt = 0L
    private var commitFlyFromX = 0f
    private var commitFlyFromY = 0f
    private val commitFlyPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.text
        textAlign = Paint.Align.CENTER
        textSize = 20f * resources.displayMetrics.scaledDensity
    }

    private val divider = Paint().apply {
        color = palette.faint
        strokeWidth = maxOf(1f, density * 0.7f)
    }
    /** A narrow clear seam prevents the candidate strip from visually touching the panel edge. */
    
    /** 与工具栏右侧固定图标槽同宽，确保候选态/工具栏态的右端图标位置一致。 */
    private val expandSlot = (if (compactFloating) 36f else 62f) * density
    private val expandFill = Paint()
    private val expandIcon = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.text }
    private val smartActionBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.brand }
    // Reuse the network emoji background Paint during repeated Canvas draws.
    private val networkEmojiBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.surface }
    private val selectionAccentHsv = FloatArray(3)
    private val smartActionText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.onBrand
        textAlign = Paint.Align.CENTER
        textSize = 11f * resources.displayMetrics.scaledDensity
    }
    /** 拼音组句时强调首候选：低透明脉冲底光 + 细描边，不遮挡候选文字。 */
    private val firstCandidateGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.brand
        style = Paint.Style.FILL
    }
    private val firstCandidateRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.brand
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val firstCandidateSheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.8f * density
    }
    // CandidateSelectBox 效果绘制器：所有 Paint/Path/PathMeasure 仅创建一次并复用。
    private val selectBoxRect = RectF()
    private val selectionGlowBounds = RectF()
    private val selectionEffectBounds = RectF()
    private val selectionLayerBounds = RectF()
    private val selectBoxShaderMatrix = Matrix()
    private val elasticShaderMatrix = Matrix()
    private var elasticGradientShader: Shader? = null
    private var elasticGradientShaderAccent = 0
    private val selectionDiagnosticRect = RectF()
    private val pulseMaskLeftMatrix = Matrix()
    private val pulseMaskRightMatrix = Matrix()
    private val pulseMaskLeftShader = LinearGradient(
        0f, 0f, 1f, 0f, intArrayOf(0x00000000, 0xFF000000.toInt()),
        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
    )
    private val pulseMaskRightShader = LinearGradient(
        0f, 0f, 1f, 0f, intArrayOf(0xFF000000.toInt(), 0x00000000),
        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
    )
    private var selectBoxShaderWidth = -1
    private var selectBoxShaderHeight = -1
    private val selectBoxPath = Path()
    private val selectBoxSegmentPath = Path()
    private val selectBoxMeasure = PathMeasure()
    private val selectBoxPosition = FloatArray(2)
    private var selectBoxPathLength = 0f
    private var selectBoxRadius = 0f
    private var neonProgress = 0f
    private var neonAccentColor = 0
    private var neonSegmentGlowColor = 0x556FB8FF
    private var neonSegmentCoreColor = 0xFFEAF6FF.toInt()
    private var neonAnimator: ValueAnimator? = null
    private var lastSelectionStyle = -1
    private val selectBoxSpotOffsets = floatArrayOf(0.04f, 0.30f, 0.55f, 0.80f)
    private val glowFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        alpha = 140
        maskFilter = android.graphics.BlurMaskFilter(16f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val innerRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val hazePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f * density
        color = 0x224A9DFF
        maskFilter = android.graphics.BlurMaskFilter(18f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val lineGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = 0x556FB8FF
        maskFilter = android.graphics.BlurMaskFilter(5f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density }
    private val selectionAccentFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val selectionAccentStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val segmentGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 4f * density
        maskFilter = android.graphics.BlurMaskFilter(6f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val segmentLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.8f * density
    }
    private val spotRadius = 2.7f * density
    private val backgroundGradientPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val backgroundGradientShader = LinearGradient(
        0f, 0f, 1f, 0f,
        intArrayOf(0xFF42D6FF.toInt(), 0xFF8B5CFF.toInt(), 0xFFFF5FA2.toInt(), 0xFFFFC45C.toInt(), 0xFF42D6FF.toInt()),
        null, Shader.TileMode.CLAMP,
    )
    private val backgroundGradientMatrix = Matrix()
    private val elasticEdgeHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        alpha = 95
        maskFilter = android.graphics.BlurMaskFilter(7f * density, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val spotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.RadialGradient(
            0f, 0f, spotRadius,
            intArrayOf(0xFFFFFFFF.toInt(), 0xCC9AD8FF.toInt(), 0x663C9CFF, 0x003C9CFF),
            floatArrayOf(0f, 0.18f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
    }
    private var activePulseIndex = -1
    private var activePulseStartedAt = 0L
    /** 同一布局帧/候选只记录一次，避免每个动画帧刷屏。 */
    private var lastPulseDiagnosticKey: String? = null
    private var lastSkippedHighlightDiagnosticKey: String? = null
    private var lastGeometryDiagnosticKey: String? = null
    private var lastGeometryFinalDiagnosticKey: String? = null
    /** 候选选中框沿用工具栏胶囊的双弹簧横向滑动；仅影响绘制，不影响命中。 */
    private val selectionFrameMotion = SlidingSelectionFrame { postInvalidateOnAnimation() }
    private val selectionFx = SelectionFx(density)
    private var lastSelectionFxFrameAt = 0L
    private var lastSelectionFxIndex = -1
    private var lastSelectionFxStyle = -1
    private var lastSelectionFxAccent = 0
    private val pulseMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
    }

    private val expandable: Boolean get() = strip.candidates.any { !it.cloud }

    /** AI 生成状态只绘制在候选栏，不再写入第三方输入框。 */
    fun showAiGenerating(style: Int) {
        aiGeneratingStyle = style.coerceIn(0, 3)
        aiGeneratingText = aiGeneratingMessages.random()
        updateAiGeneratingMetrics()
        aiGeneratingStartedAt = SystemClock.uptimeMillis()
        val flowColors = intArrayOf(0xFF4F8BFF.toInt(), 0xFFB04CFF.toInt(), 0xFFFF5C8A.toInt(), 0xFF4F8BFF.toInt())
        aiGeneratingShader = when (aiGeneratingStyle) {
            0 -> LinearGradient(0f, 0f, aiGeneratingBand, 0f,
                intArrayOf(palette.text, Color.WHITE, palette.text),
                floatArrayOf(0.2f, 0.5f, 0.8f), Shader.TileMode.CLAMP)
            1 -> LinearGradient(0f, 0f, aiGeneratingFlowPeriod, 0f, flowColors, null, Shader.TileMode.REPEAT)
            else -> null
        }
        aiGeneratingPaint.shader = aiGeneratingShader
        invalidate()
    }

    fun hideAiGenerating() {
        if (aiGeneratingStartedAt == 0L) return
        aiGeneratingStartedAt = 0L
        aiGeneratingPaint.shader = null
        aiGeneratingShader = null
        aiGeneratingPaint.alpha = 255
        aiGeneratingDotPaint.alpha = 255
        invalidate()
    }

    private fun drawAiGenerating(canvas: Canvas) {
        val progress = ((SystemClock.uptimeMillis() - aiGeneratingStartedAt) % 1800L) / 1800f
        val fm = aiGeneratingPaint.fontMetrics
        val baseline = height / 2f - (fm.ascent + fm.descent) / 2f
        val fitScale = min(1f, (width - 20f * density).coerceAtLeast(1f) / aiGeneratingTextWidth.coerceAtLeast(1f))
        canvas.save()
        canvas.scale(fitScale, fitScale, width / 2f, height / 2f)
        when (aiGeneratingStyle) {
            0 -> {
                val shader = aiGeneratingShader ?: return
                aiGeneratingMatrix.setTranslate(aiGeneratingPadLeft - aiGeneratingBand +
                    progress * (aiGeneratingTextWidth + aiGeneratingBand), 0f)
                shader.setLocalMatrix(aiGeneratingMatrix)
                aiGeneratingPaint.shader = shader
                canvas.drawText(aiGeneratingText, aiGeneratingPadLeft, baseline, aiGeneratingPaint)
            }
            1 -> {
                val shader = aiGeneratingShader ?: return
                aiGeneratingMatrix.setTranslate(aiGeneratingPadLeft + progress * aiGeneratingFlowPeriod, 0f)
                shader.setLocalMatrix(aiGeneratingMatrix)
                aiGeneratingPaint.shader = shader
                canvas.drawText(aiGeneratingText, aiGeneratingPadLeft, baseline, aiGeneratingPaint)
            }
            2 -> {
                aiGeneratingPaint.shader = null
                val amplitude = 3f * density
                aiGeneratingText.indices.forEach { index ->
                    val wave = sin(2.0 * Math.PI * (progress - index * 0.09f)).toFloat()
                    val amount = (wave + 1f) / 2f
                    aiGeneratingPaint.color = palette.text
                    aiGeneratingPaint.alpha = (255 * (0.35f + 0.65f * amount)).toInt()
                    canvas.drawText(aiGeneratingText, index, index + 1,
                        aiGeneratingPadLeft + aiGeneratingCharX[index], baseline - amplitude * amount, aiGeneratingPaint)
                }
            }
            3 -> {
                aiGeneratingPaint.shader = null
                val breathe = 0.7f + 0.3f * ((sin(2.0 * Math.PI * progress).toFloat() + 1f) / 2f)
                aiGeneratingPaint.color = palette.text
                aiGeneratingPaint.alpha = (255 * breathe).toInt()
                canvas.drawText(aiGeneratingText, aiGeneratingPadLeft, baseline, aiGeneratingPaint)
                val radius = 2.5f * density
                val gap = 8f * density
                val startX = aiGeneratingPadLeft + aiGeneratingTextWidth + 8f * density
                val centerY = height / 2f
                aiGeneratingDotPaint.color = palette.text
                repeat(3) { index ->
                    val bounce = max(0f, sin(2.0 * Math.PI * (progress - index * 0.16f)).toFloat())
                    aiGeneratingDotPaint.alpha = (255 * (0.35f + 0.65f * bounce)).toInt()
                    canvas.drawCircle(startX + index * gap, centerY - 4f * density * bounce, radius, aiGeneratingDotPaint)
                }
            }
        }
        aiGeneratingPaint.alpha = 255
        aiGeneratingDotPaint.alpha = 255
        canvas.restore()
        if (isAttachedToWindow) postInvalidateDelayed(16L)
    }

    /** 动态背景切换时统一设置候选文字颜色；传 null 会恢复主题/候选样式自身的颜色。 */
    fun setAdaptiveTextColor(color: Int?) {
        if (adaptiveVideoTextColor == color) return
        adaptiveVideoTextColor = color
        passwordPreviewTextColor = color
            ?: Settings.load(context).candidateTextColor.takeIf { it != 0 }
            ?: palette.text
        if (color == null) passwordPreviewBackgroundLuminance = null
        strip.setAdaptiveTextColor(color)
        invalidate()
    }

    /** 视频背景帧亮度变化时，自动切换候选文字的高对比颜色。 */
    fun setVideoBackgroundLuminance(luminance: Float) {
        passwordPreviewBackgroundLuminance = luminance.coerceIn(0f, 1f)
        val current = adaptiveVideoTextColor
        val next = when (current) {
            android.graphics.Color.BLACK -> if (luminance < 0.44f) android.graphics.Color.WHITE else android.graphics.Color.BLACK
            android.graphics.Color.WHITE -> if (luminance > 0.58f) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            else -> if (luminance >= 0.52f) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        setAdaptiveTextColor(next)
    }

    /** 将输入法动态/视频背景纹理提供给液态玻璃图标。 */
    fun setLiquidGlassBackdropProvider(provider: (() -> Bitmap?)?) {
        toolbar.setBackdropProvider(provider)
        invalidate()
    }

    /** 工具栏图标在当前栏宽中的背景采样横坐标。 */
    fun adaptiveToolbarSampleXs(): FloatArray = toolbar.sampleXs(width)

    /** 输入法背景采样后回填每个图标附近的真实 RGB 颜色；null 恢复主题图标色。 */
    fun setAdaptiveToolbarColors(colors: IntArray?) {
        toolbar.setAdaptiveColors(colors)
        invalidate()
    }

    /** 工具栏图标主色与键盘 KeyPainter 当前实际文字色保持一致。 */
    fun setAdaptiveToolbarKeyTextColor(color: Int) {
        toolbar.setAdaptiveKeyTextColor(color)
        invalidate()
    }

    fun setAdaptiveToolbarKeyBackground(color: Int) {
        toolbar.setAdaptiveKeyBackground(color)
        invalidate()
    }

    /** 视频层目前提供整帧亮度，以主题色相生成彩色前景并使用相同的缓动效果。 */
    fun setAdaptiveToolbarLuminance(luminance: Float) {
        toolbar.setAdaptiveLuminance(luminance, toolbar.sampleXs(width).size)
        invalidate()
    }

    /** 显示的是工具栏：横滑滑的是它中间那排图标，不是整条。 */
    /** 工具栏位置上的一句提示与点它要做的事；null 是没有提示。几秒后、出候选或点过就收起。 */
    private var notice: Pair<String, () -> Unit>? = null
    /** 验证码/剪贴板等主动提示短暂覆盖候选栏，避免下一帧候选刷新将提示立即清掉。 */
    private var noticeOverridesCandidates = false
    private var noticeFadeStartedAt = 0L
    private val noticeFadeDurationMs = 1_100L
    private val finishNoticeFade = Runnable {
        notice = null
        noticeOverridesCandidates = false
        noticeFadeStartedAt = 0L
        invalidate()
    }
    private val startNoticeFade = Runnable {
        if (notice == null || !isAttachedToWindow) return@Runnable
        noticeFadeStartedAt = android.os.SystemClock.uptimeMillis()
        removeCallbacks(finishNoticeFade)
        postDelayed(finishNoticeFade, noticeFadeDurationMs)
        invalidate()
        postInvalidateOnAnimation()
    }

    private val toolbarShown: Boolean get() = !resizing && (noticeOverridesCandidates || strip.isEmpty && notice == null)

    /** 候选能用的宽度：有 ⌄ 时让出那一格。 */
    private val stripWidth: Int get() = if (expandable) width - expandSlot.toInt() else width

    /** 气泡对着的候选下标；气泡开着时高亮跟到它上面。 */
    private var popupIndex = -1
    /** 空格左右滑动时临时预选的候选；抬手提交，滑动过程只更新高亮。 */
    private var gestureSelectionIndex = -1
    /** 当前选中项：仅用户主动横滑或打开译词气泡时离开首选项。 */
    val selectedCandidateIndex: Int
        get() {
            if (gestureSelectionIndex in strip.candidates.indices) return gestureSelectionIndex
            if (popupIndex in strip.candidates.indices) return popupIndex
            return strip.firstDisplayableCandidateIndex
        }

    /** 气泡里「删除」那一项的下标；这个候选删不了时为 -1。 */
    private var forgetItem = -1

    /** 气泡里只有「删除」（候选没有译文）。 */
    private var forgetOnly = false

    private val scroller = OverScroller(context)
    /** 工具栏专用物理滚动器；候选文字继续使用独立的 OverScroller。 */
    private val toolbarInertia = InertiaScroller(
        context,
        this,
        maxScroll = { toolbar.maxOffset(width) },
        overscrollLimit = { (height * 0.50f).coerceAtLeast(1f) },
        onChange = { offset ->
            toolbar.scrollToElastic(offset, width, (height * 0.50f).coerceAtLeast(1f))
            invalidate()
        },
        looping = { toolbar.isLoopingScroll },
    ).apply { friction = 1.28f }

    /** 这一下按在拼音行上：左右拖是挪光标，不滚候选、不弹译词。 */
    private var onPreedit = false

    /** 拖动中光标上次挪到的位置（拼音行第几个字之后）；还没挪过为 -1。 */
    private var dragCaret = -1
    /** 拼音行可见插入光标；新一轮拼音默认落在末尾，用户拖动后跟随手指。 */
    private var visibleCaretIndex = -1

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (toolbarShown) return true // 工具栏拖动由 InertiaScroller 独立处理。
            if (e1 != null && lastShownPreedit.isNullOrEmpty() &&
                kotlin.math.abs(e2.x - e1.x) > 8f * density &&
                kotlin.math.abs(e2.x - e1.x) >= kotlin.math.abs(e2.y - e1.y)
            ) {
                suppressIdleFadeForCurrentCandidates = true
                idleHandler.removeCallbacks(hideIdleCandidates)
                idleFadeStartedAt = 0L
            }
            scrollTo((scrollX + dx).toInt().coerceIn(0, maxScroll()), 0)
            syncUncomposedHighlightToViewport()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (toolbarShown) return true // InertiaScroller 在 ACTION_UP 时提交惯性速度。
            scroller.setFriction(0.015f)
            scroller.fling(scrollX, 0, -vx.toInt(), 0, 0, maxScroll(), 0, 0)
            postInvalidateOnAnimation()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val candidateIndex = strip.indexAt(e.x - strip.leftInsetPx(stripWidth) + scrollX)
            if (candidateIndex >= 0 && strip.isEmojiCandidate(candidateIndex)) {
                strip.resumeEmojiForLongPress(candidateIndex)
                invalidate()
            } else {
                openTranslations(e)
            }
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            tap(e.x, e.y)
            return true
        }
    })

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        setBackgroundColor(if (transparentBackground) android.graphics.Color.TRANSPARENT else palette.surface)
    }

    /** 拼音行右侧的提示（删候选的结果）由渲染器从 Rust 那边的帧里取，这里只要拼音和候选。 */
    // 引擎在连续退格时可能先发出一帧空候选、紧接着再发出新联想词。
    // 短暂延后空快照提交，避免候选栏瞬间切换成工具栏，再切回候选栏。
    private var pendingEmptyCandidateShow: Runnable? = null

    fun show(preedit: String, candidates: List<Candidate>, animateCandidates: Boolean = true) {
        if (preedit.isEmpty() && candidates.isEmpty() && !strip.isEmpty &&
            !lastShownCandidates.isNullOrEmpty()
        ) {
            if (pendingEmptyCandidateShow != null) return
            val pending = Runnable {
                pendingEmptyCandidateShow = null
                showNow(preedit, candidates, animateCandidates)
            }
            pendingEmptyCandidateShow = pending
            postDelayed(pending, 120L)
            return
        }
        pendingEmptyCandidateShow?.let(::removeCallbacks)
        pendingEmptyCandidateShow = null
        showNow(preedit, candidates, animateCandidates)
    }

    /** 将当前密码缓冲区复制到系统剪贴板；临时字符数组在复制调用后立即清零。 */
    private fun copyPasswordToClipboard(guard: PasswordGuard) {
        if (!guard.active || guard.buffer.length == 0) return
        val chars = CharArray(guard.buffer.length) { guard.buffer.charAt(it) }
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            clipboard.setPrimaryClip(ClipData.newPlainText("Password", String(chars)))
        } finally {
            chars.fill(0.toChar())
        }
    }

    /** Password mode renders directly from PasswordGuard's zeroable char buffer, never via strip/preedit data. */
    internal fun setPasswordMode(guard: PasswordGuard?) {
        pendingEmptyCandidateShow?.let(::removeCallbacks)
        pendingEmptyCandidateShow = null
        passwordModeGuard = guard
        if (guard == null) passwordPreview.clear()
        if (guard != null) {
            closePopup()
            idleHandler.removeCallbacks(hideIdleCandidates)
            lastShownPreedit = ""
            lastShownCandidates = emptyList()
            gestureSelectionIndex = -1
            strip.show("", emptyList())
            strip.onCandidatesChanged()
            scrollTo(0, 0)
        }
        invalidate()
    }

    fun refreshPassword() {
        passwordModeGuard?.tickIdle()
        invalidate()
    }

    /** 图标外观设置独立刷新工具栏，不触发键盘文字样式或设置面板状态刷新。 */
    fun refreshToolbarIconEffects() {
        invalidate()
        postInvalidateOnAnimation()
    }

    private fun showNow(preedit: String, candidates: List<Candidate>, animateCandidates: Boolean) {
        // 空候选快照立即生效：退格清除最后一个拼音字母/汉字时不做 320ms 延迟。
        if (lastShownPreedit == preedit && lastShownCandidates == candidates) return

        if (lastShownPreedit != preedit || lastShownCandidates != candidates) {
            // 新的候选组才重新进入闲置计时；仅浏览/滚动同一组候选不会触发自动消失。
            suppressIdleFadeForCurrentCandidates = false
        }
        val previousPreedit = lastShownPreedit.orEmpty()
        val previousSelectedIndex = selectedCandidateIndex
        val previousSelectedText = strip.candidates.getOrNull(previousSelectedIndex)?.text
        val preserveUncomposedSelection = preedit.isEmpty() && previousPreedit.isEmpty() &&
            previousSelectedIndex in strip.candidates.indices
        val wasComposing = previousPreedit.isNotEmpty()
        val preeditChanged = lastShownPreedit != preedit
        val deletingComposition = previousPreedit.isNotEmpty() &&
            preedit.isNotEmpty() && preedit.length < previousPreedit.length
        if (preedit.isEmpty()) visibleCaretIndex = -1
        else if (preeditChanged || visibleCaretIndex < 0) visibleCaretIndex = preedit.length
        else visibleCaretIndex = visibleCaretIndex.coerceIn(0, preedit.length)
        val preserveScroll = lastShownPreedit == preedit && lastShownCandidates != null
        val previousScroll = scrollX
        // 无拼音连续联想刷新时保留当前选中词；优先按文本找回，找不到才沿用原槽位。
        val restoredSelection = if (preserveUncomposedSelection && candidates.isNotEmpty()) {
            candidates.indexOfFirst { it.text == previousSelectedText }
                .takeIf { it >= 0 } ?: previousSelectedIndex.coerceIn(0, candidates.lastIndex)
        } else -1
        // 仅真正切换输入状态时重置弹簧；同一无拼音候选组更新时让选中框连续追踪新矩形。
        if (!preserveUncomposedSelection) {
            activePulseIndex = -1
            activePulseStartedAt = 0L
            selectionFrameMotion.reset()
            selectionFx.clear()
                selectionFx.spotlight.clear()
            lastSelectionFxIndex = -1
            lastSelectionFxFrameAt = 0L
        }
        lastShownPreedit = preedit
        lastShownCandidates = candidates.toList()
        gestureSelectionIndex = restoredSelection
        closePopup()
        // 只有用户真正开始组合输入时才清除提示；空 preedit 状态下的候选帧刷新不能吞掉提示。
        if (preedit.isNotEmpty()) clearNotice()
        // Clear focus/hover before replacing position-based virtual IDs with different candidates.
        clearReplacedAccessibilityTargets(candidates)
        // 拼音回退到无 preedit 联想候选时，候选差异弹簧必须重新播放入场过渡，
        // 即使上游把这次快照标记为不动画（例如后台重排路径）。
        val animatePinyinFallback = wasComposing && preedit.isEmpty() && candidates.isNotEmpty()
        val animateDeleteTransition = deletingComposition && candidates.isNotEmpty()
        // 连续词语联想没有拼音 preedit；上游在后台预测/补充结果时可能标记为不动画。
        // 只要无拼音状态下候选组确实变化，就沿用候选栏当前入场效果，避免新词突然替换。
        val animateUncomposedPrediction = preedit.isEmpty() && candidates.isNotEmpty()
        layoutRetryCount = 0
        strip.show(
            preedit,
            candidates,
            animateCandidates || animatePinyinFallback || animateDeleteTransition || animateUncomposedPrediction,
        )
        strip.onCandidatesChanged()
        idleFadeStartedAt = 0L
        idleHandler.removeCallbacks(hideIdleCandidates)
        // 自动联想候选保持可见，直到输入状态变化或用户主动清除；不再按 5 秒空闲计时自动淡出。
        scroller.forceFinished(true)
        if (preserveScroll && previousScroll > 0) {
            // 同一拼音串收到本地/AI 补充结果时，平滑回到首项；不瞬间跳回，也不锁住旧滚动位置。
            val returnFrom = previousScroll.coerceIn(0, maxScroll())
            scrollTo(returnFrom, 0)
            scroller.startScroll(returnFrom, 0, -returnFrom, 0, 180)
            postInvalidateOnAnimation()
        } else {
            scrollTo(0, 0)
        }
        // 输入连续到来时合并同一帧内的候选布局刷新，避免每个中间状态都同步调用 Rust render。
        scheduleRepaint()
        // 结构化记忆候选是当前输入的完整补全；自动滚入视口，用户无需先横向寻找它。
        if (strip.candidates.any { it.structured }) {
            scrollCandidateIntoView(strip.firstDisplayableCandidateIndex)
        }
        notifyAccessibilityContentChanged()
    }

    private data class NetworkEmojiHit(val index: Int, val query: String)

    private var lastNetworkEmojiHit: NetworkEmojiHit? = null
    private var networkEmojiAppearProgress = 1f

    private fun networkEmojiHit(): NetworkEmojiHit? {
        if (lastShownPreedit.isNullOrBlank() || strip.isEmpty) return null
        val triggers = setOf(
            "哈哈大笑", "哈哈", "微笑", "笑", "打你", "啊", "哭", "大哭",
            "生气", "无语", "惊讶", "震惊", "开心", "高兴", "可爱",
            "亲亲", "么么", "爱你", "再见", "谢谢", "晚安", "加油",
        )
        val ordered = triggers.sortedByDescending { it.length }
        strip.candidates.forEachIndexed { index, candidate ->
            val text = candidate.text.trim()
            if (text in ordered) return NetworkEmojiHit(index, text)
        }
        return null
    }

    private fun candidateDrawRect(index: Int): RectF? {
        val rect = strip.wordRect(index) ?: return null
        rect.offset(strip.leftInsetPx(stripWidth) - scrollX, 0f)
        return rect.takeIf { it.right > 0f && it.left < stripWidth && it.width() > 0f }
    }

    private fun drawNetworkEmojiAction(canvas: Canvas, alpha: Int) {
        val hit = networkEmojiHit() ?: run {
            networkEmojiBounds.setEmpty()
            lastNetworkEmojiHit = null
            return
        }
        if (hit != lastNetworkEmojiHit) {
            lastNetworkEmojiHit = hit
            networkEmojiAppearProgress = 0f
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 180L
                addUpdateListener {
                    networkEmojiAppearProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
        val rect = candidateDrawRect(hit.index) ?: run {
            networkEmojiBounds.setEmpty()
            return
        }

        // 入口始终贴在候选文字左右：优先使用空间较宽的一侧，不再移到文字上方。
        val preferredSize = 17f * density
        val gap = 3f * density
        val previousRect = candidateDrawRect(hit.index - 1)
        val nextRect = candidateDrawRect(hit.index + 1)
        val leftEdge = 3f * density
        val rightEdge = stripWidth - 3f * density
        val leftSpace = (rect.left - (previousRect?.right ?: leftEdge)).coerceAtLeast(0f)
        val rightSpace = ((nextRect?.left ?: rightEdge) - rect.right).coerceAtLeast(0f)
        val useRight = rightSpace >= leftSpace
        val available = (if (useRight) rightSpace else leftSpace) - gap
        val size = minOf(preferredSize, available).coerceAtLeast(10f * density)
        if (useRight) {
            val left = (rect.right + gap).coerceAtMost(rightEdge - size)
            networkEmojiBounds.set(left, rect.centerY() - size / 2f,
                left + size, rect.centerY() + size / 2f)
        } else {
            val right = (rect.left - gap).coerceAtLeast(leftEdge + size)
            networkEmojiBounds.set(right - size, rect.centerY() - size / 2f,
                right, rect.centerY() + size / 2f)
        }

        val progress = networkEmojiAppearProgress.coerceIn(0f, 1f)
        val elapsed = android.os.SystemClock.uptimeMillis()
        val phase = elapsed / 520.0
        val pulse = 0.88f + 0.12f * ((kotlin.math.sin(phase) + 1.0) * 0.5).toFloat()
        val appearScale = 0.72f + 0.28f * progress
        val scale = pulse * appearScale
        val cx = networkEmojiBounds.centerX()
        val cy = networkEmojiBounds.centerY()
        val color = palette.text
        val drawAlpha = (alpha * progress).toInt().coerceIn(0, 255)
        val save = canvas.save()
        canvas.scale(scale, scale, cx, cy)

        // 线稿、底色和动态提示点全部跟随候选文字颜色，适配浅色/深色主题。
        val background = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
            this.alpha = (drawAlpha * 0.10f).toInt()
        }
        val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.15f * density
            this.color = color
            this.alpha = (drawAlpha * 0.72f).toInt()
        }
        val iconRect = RectF(
            cx - size * 0.44f, cy - size * 0.44f,
            cx + size * 0.44f, cy + size * 0.44f,
        )
        canvas.drawRoundRect(iconRect, size * 0.30f, size * 0.30f, background)
        canvas.drawRoundRect(iconRect, size * 0.30f, size * 0.30f, outline)

        networkEmojiPaint.style = Paint.Style.STROKE
        networkEmojiPaint.strokeWidth = 1.45f * density
        networkEmojiPaint.strokeCap = Paint.Cap.ROUND
        networkEmojiPaint.strokeJoin = Paint.Join.ROUND
        networkEmojiPaint.color = color
        networkEmojiPaint.alpha = drawAlpha
        PanelIcons.draw(canvas, PanelIcons.Icon.EMOJI, cx, cy, size * 0.70f, networkEmojiPaint)

        // 小圆点沿右上方轻微绕行，形成持续但克制的联网搜索动效。
        val orbitAngle = phase * 1.7
        val dotX = cx + (size * 0.37f * kotlin.math.cos(orbitAngle)).toFloat()
        val dotY = cy + (size * 0.37f * kotlin.math.sin(orbitAngle)).toFloat()
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.alpha = drawAlpha
            style = Paint.Style.FILL
        }
        canvas.drawCircle(dotX, dotY, max(1.35f * density, size * 0.095f), dotPaint)
        canvas.restoreToCount(save)

        // 动画只在入口可见时刷新，不改变候选栏测量高度或布局。
        if (progress >= 1f && isShown && visibility == View.VISIBLE) postInvalidateOnAnimation()
    }

    /** 记录被点选词条；若随下一组联想结果移除，弹簧动画会让它放大上浮淡出。 */
    fun animateCandidateCommit(index: Int) {
        if (currentCandidateSelectionStyle() >= 4) selectionFx.pulse()
        strip.markCandidatePicked(index)
        commitFlyText = null
    }

    private fun drawCommitFly(canvas: Canvas) {
        val text = commitFlyText ?: return
        val elapsed = android.os.SystemClock.uptimeMillis() - commitFlyStartedAt
        val progress = (elapsed.toFloat() / 420f).coerceIn(0f, 1f)
        val eased = 1f - (1f - progress) * (1f - progress)
        val x = commitFlyFromX + (width * 0.5f - commitFlyFromX) * eased
        val y = commitFlyFromY - height * 0.78f * eased
        commitFlyPaint.alpha = ((1f - progress) * 255f).toInt().coerceIn(0, 255)
        canvas.save()
        canvas.scale(1f - 0.16f * eased, 1f - 0.16f * eased, x, y)
        canvas.drawText(text, x, y - (commitFlyPaint.ascent() + commitFlyPaint.descent()) / 2f, commitFlyPaint)
        canvas.restore()
        if (progress >= 1f) commitFlyText = null else postInvalidateOnAnimation()
    }

    /** 当前候选是否属于 Emoji；实际是否有 Noto 动画由导出时再确认。 */
    fun isEmojiCandidate(index: Int): Boolean = strip.isEmojiCandidate(index)

    /** 当前候选的本地 Noto 动画导出为 GIF。 */
    fun exportAnimatedEmoji(index: Int, output: java.io.File): Boolean =
        strip.exportAnimatedEmoji(index, output)

    /** 空格键左右滑动也属于候选浏览；本轮候选组保持可见，不启动五秒闲置淡出。 */
    fun beginCandidateBrowsing() {
        if (strip.isEmpty || !lastShownPreedit.isNullOrEmpty()) return
        suppressIdleFadeForCurrentCandidates = true
        idleHandler.removeCallbacks(hideIdleCandidates)
        idleFadeStartedAt = 0L
        invalidate()
    }

    /** 空格横滑预选候选；不重新计算 Rust 布局，只更新独立选中层。 */
    fun setGestureSelection(index: Int) {
        val next = index.takeIf { strip.isCandidateDisplayable(it) } ?: -1
        if (gestureSelectionIndex == next) return
        gestureSelectionIndex = next
        if (next >= 0) scrollCandidateIntoView(next)
        invalidate()
    }

    /**
     * 空格横滑预选到屏幕外的候选时，自动滚动候选条把该词完整带入视口。
     * 左右两侧都预留与绘制一致的内边距，避免末尾候选只露出半截。
     */
    private fun scrollCandidateIntoView(index: Int) {
        val rect = strip.wordRect(index) ?: return
        val inset = strip.leftInsetPx(stripWidth)
        val safeLeft = scrollX + inset
        val safeRight = scrollX + stripWidth - 8f * density
        val target = when {
            rect.left + inset < safeLeft -> rect.left.toInt()
            rect.right + inset > safeRight -> (rect.right + inset - stripWidth + 8f * density).toInt()
            else -> return
        }
        scroller.forceFinished(true)
        scrollTo(target.coerceIn(0, maxScroll()), 0)
    }

    /** 提交或取消空格横滑预选。 */
    fun finishGestureSelection(commit: Boolean) {
        val selected = gestureSelectionIndex
        gestureSelectionIndex = -1
        invalidate()
        if (commit && strip.isCandidateDisplayable(selected)) {
            animateCandidateCommit(selected)
            listener.onSelect(selected)
        }
    }

    /** 在工具栏的位置放一句提示 [message]，点它执行 [action]（打开对应的设置页）。 */
    fun showNotice(message: String, action: () -> Unit) {
        notice = message to action
        noticeOverridesCandidates = false
        scheduleNoticeFade(NOTICE_MS)
        invalidate()
    }

    /** 当前是否仍显示指定内容的持久提示；提示被输入动作清除后允许同一内容再次显示。 */
    fun hasPersistentNotice(message: String? = null): Boolean =
        noticeOverridesCandidates && notice != null && (message == null || notice?.first == message)

    /** 短信验证码/剪贴板等主动提示默认持续显示；可为扫码快捷动作单独指定自动收起时间。 */
    fun showPersistentNotice(message: String, autoDismissMs: Long? = null, action: () -> Unit) {
        notice = message to action
        noticeOverridesCandidates = true
        scheduleNoticeFade(autoDismissMs?.takeIf { it > 0L } ?: NOTICE_MS)
        invalidate()
    }

    /** 顶部提示闲置五秒后，与候选栏闲置动画同步淡出。 */
    private fun scheduleNoticeFade(delayMs: Long) {
        removeCallbacks(startNoticeFade)
        removeCallbacks(finishNoticeFade)
        noticeFadeStartedAt = 0L
        postDelayed(startNoticeFade, delayMs)
    }

    /** 动态背景开关变化时同步更新候选条底色及布局快照的透明背景处理。 */
    fun setTransparentBackground(enabled: Boolean, backgroundColor: Int) {
        if (transparentBackground != enabled) {
            transparentBackground = enabled
            strip.setTransparentBackground(enabled)
        }
        setBackgroundColor(if (enabled) android.graphics.Color.TRANSPARENT else backgroundColor)
        invalidate()
    }

    /** 删除键关闭剪贴板/验证码提示时，复用与候选栏闲置相同的 1.1 秒淡出节奏。 */
    fun fadeNoticeForBackspace(): Boolean {
        if (notice == null) return false
        removeCallbacks(startNoticeFade)
        removeCallbacks(finishNoticeFade)
        noticeFadeStartedAt = android.os.SystemClock.uptimeMillis()
        postDelayed(finishNoticeFade, noticeFadeDurationMs)
        invalidate()
        postInvalidateOnAnimation()
        Log.i("QJ_BAR_FADE", "reason=backspace_notice durationMs=$noticeFadeDurationMs toolbarReveal=true")
        return true
    }

    /** 没有可用剪贴板内容时立即收起旧提示，避免展示过期验证码/文本。 */
    fun clearNotice(): Boolean {
        removeCallbacks(startNoticeFade)
        removeCallbacks(finishNoticeFade)
        val hadNotice = notice != null
        notice = null
        noticeOverridesCandidates = false
        noticeFadeStartedAt = 0L
        if (hadNotice) invalidate()
        return hadNotice
    }

    /** 进入拖动调高度（功能面板里点「键盘高度」）。 */
    fun startResize() {
        resizing = true
    }

    /** 按当前高亮刷新候选条：新的一帧到了、或长按气泡换了对着的候选。 */
    private fun scheduleRepaint() {
        if (repaintPosted) return
        repaintPosted = true
        postOnAnimation(deferredRepaint)
    }

    private fun repaint() {
        // show() 可能早于 View 首次测量/挂载；宽度为 0 时不能向 Rust 请求空布局。
        // onAttachedToWindow / onSizeChanged 会在可绘制后重新调度，当前候选先由回退布局呈现。
        if (!isAttachedToWindow || width <= 0 || height <= 0 || stripWidth <= 0) return
        // 选中态统一由上层液态玻璃绘制，布局快照不再包含候选高亮像素。
        // Rust renderStrip 目前经 JNI 同步执行；记录慢调用，区分引擎计算与布局渲染耗时。
        val startedAt = android.os.SystemClock.elapsedRealtimeNanos()
        val image = if (strip.isEmpty) null else source.render(-1, palette.dark, stripWidth)
        val elapsedMs = (android.os.SystemClock.elapsedRealtimeNanos() - startedAt) / 1_000_000f
        if (elapsedMs >= 8f) {
            Log.w("QJ_INPUT_PERF", "renderStrip_ms=" + String.format(java.util.Locale.US, "%.2f", elapsedMs))
        }
        val accepted = strip.paint(image)
        if (accepted) {
            layoutRetryCount = 0
        } else if (isAttachedToWindow && layoutRetryCount < MAX_LAYOUT_RETRIES) {
            layoutRetryCount++
            AppLog.warn("[QJ_CANDIDATE_DIAG] " +
                "layout_retry attempt=$layoutRetryCount/$MAX_LAYOUT_RETRIES preeditLen=${strip.preeditLength} candidates=${strip.candidates.size}")
            // Rust 端可能正处于上一输入帧；下一显示帧重新取最新快照，避免候选栏永久停留在回退布局。
            scheduleRepaint()
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), barHeight.toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && !strip.isEmpty) scheduleRepaint()
    }

    override fun computeScroll() {
        // OverScroller 只服务候选条；工具栏的惯性与弹簧由 InertiaScroller 自己驱动。
        if (scroller.computeScrollOffset()) {
            scrollTo(scroller.currX, 0)
            syncUncomposedHighlightToViewport()
            postInvalidateOnAnimation()
        }
    }

    /** 无拼音横向浏览时，选中框始终锚定当前视口内第一个可见候选，不留在屏外。 */
    private fun syncUncomposedHighlightToViewport() {
        if (!lastShownPreedit.isNullOrEmpty() || strip.candidates.isEmpty() || popupIndex >= 0) return
        val viewportLeft = scrollX + strip.leftInsetPx(stripWidth) + 2f * density
        val viewportRight = scrollX + stripWidth.toFloat()
        val visibleIndex = strip.selectableCandidateIndices.firstOrNull { index ->
            val rect = strip.wordRect(index) ?: return@firstOrNull false
            rect.right > viewportLeft && rect.left < viewportRight
        } ?: return
        if (gestureSelectionIndex != visibleIndex) {
            gestureSelectionIndex = visibleIndex
            activePulseIndex = -1
            activePulseStartedAt = 0L
        }
    }

    override fun onDraw(canvas: Canvas) = when {
        resizing -> resizeHandle.draw(canvas, width)
        passwordModeGuard != null -> {
            passwordModeGuard?.tickIdle()
            // 直接读取候选文字样式引擎当前生效的颜色（含视频/动态背景自适应覆盖），
            // 不再使用进入密码模式时缓存的设置值，确保字符数与眼睛图标实时同步。
            passwordPreviewTextColor = strip.textStyles.paint(CandidateTextStyleEngine.Role.FIRST_CANDIDATE).color
            val animating = passwordPreview.draw(
                canvas, width.toFloat(), height.toFloat(), passwordModeGuard!!, density, passwordPreviewTextColor,
                passwordPreviewBackgroundLuminance,
            )
            if (animating) postInvalidateOnAnimation() else postInvalidateDelayed(1000L)
            Unit
        }
        aiGeneratingStartedAt != 0L -> drawAiGenerating(canvas)
        notice != null && (noticeOverridesCandidates || strip.isEmpty) -> {
            val elapsed = if (noticeFadeStartedAt == 0L) 0L else
                android.os.SystemClock.uptimeMillis() - noticeFadeStartedAt
            val progress = (elapsed / noticeFadeDurationMs.toFloat()).coerceIn(0f, 1f)
            val eased = progress * progress * (3f - 2f * progress)
            // 顶部图标与提示共享同一进度：提示淡出时工具栏图标反向淡入。
            adaptiveToolbarBackgroundSampler?.invoke()?.let(toolbar::setAdaptiveColors)
            val toolbarLayer = canvas.saveLayerAlpha(
                0f, 0f, width.toFloat(), height.toFloat(),
                (255f * eased).toInt().coerceIn(0, 255),
            )
            toolbar.draw(canvas, width)
            canvas.restoreToCount(toolbarLayer)
            val noticeLayer = canvas.saveLayerAlpha(
                0f, 0f, width.toFloat(), height.toFloat(),
                (255f * (1f - eased)).toInt().coerceIn(0, 255),
            )
            toolbar.drawNotice(canvas, width, notice!!.first)
            canvas.restoreToCount(noticeLayer)
            if (noticeFadeStartedAt != 0L && progress < 1f) postInvalidateOnAnimation()
            Unit
        }
        strip.isEmpty -> {
            adaptiveToolbarBackgroundSampler?.invoke()?.let(toolbar::setAdaptiveColors)
            toolbar.draw(canvas, width)
            drawCommitFly(canvas)
            postInvalidateOnAnimation()
        }
        else -> {
            val activeHighlightIndex = when {
                gestureSelectionIndex in strip.candidates.indices -> gestureSelectionIndex
                popupIndex in strip.candidates.indices -> popupIndex
                else -> strip.firstDisplayableCandidateIndex
            }
            val idleElapsed = if (idleFadeStartedAt == 0L) 0L else
                android.os.SystemClock.uptimeMillis() - idleFadeStartedAt
            // 使用约 1.1 秒 smoothstep 缓动，让候选文字与选中框逐渐融入下方真实面板背景。
            val idleProgress = (idleElapsed / idleFadeDurationMs.toFloat()).coerceIn(0f, 1f)
            val idleEased = idleProgress * idleProgress * (3f - 2f * idleProgress)
            val idleAlpha = if (idleFadeStartedAt == 0L) 255 else
                (255f * (1f - idleEased)).toInt().coerceIn(0, 255)
            // 候选栏闲置融入背景时，工具栏从同一动画进度反向淡入，
            // 避免 strip 清空后才进入 toolbar 分支造成图标突然出现。
            if (idleFadeStartedAt != 0L && idleEased > 0f) {
                adaptiveToolbarBackgroundSampler?.invoke()?.let(toolbar::setAdaptiveColors)
                val toolbarLayer = canvas.saveLayerAlpha(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    (255f * idleEased).toInt().coerceIn(0, 255),
                )
                toolbar.draw(canvas, width)
                canvas.restoreToCount(toolbarLayer)
            }
            // 每帧只推进一次动画；选中框先绘制，随后候选文字覆盖在它上方。
            // 这使幻彩玻璃胶囊严格位于被选中文字底层，同时仍读取同一份候选布局/变换。
            val animationWasActive = strip.advanceTextFade()
            val pulseLayer = canvas.saveLayerAlpha(
                scrollX.toFloat(), 0f, (scrollX + width).toFloat(), height.toFloat(), idleAlpha,
            )
            try {
                drawCandidatePulse(canvas, activeHighlightIndex)
            } catch (error: Exception) {
                logCandidateLayoutException("selection_draw", activeHighlightIndex, error)
            }
            canvas.restoreToCount(pulseLayer)
            val idleLayer = canvas.saveLayerAlpha(
                scrollX.toFloat(), 0f, (scrollX + width).toFloat(), height.toFloat(), idleAlpha,
            )
            try {
                val selectionStyle = currentCandidateSelectionStyle()
                strip.draw(
                    canvas, scrollX, stripWidth, activeHighlightIndex,
                    selectionTextScale = if (selectionStyle in 4..10) selectionFx.textScale() else 1f,
                    otherCandidatesAlpha = if (selectionStyle in 4..10) selectionFx.othersAlpha() else 1f,
                    spotlightLightAt = if (selectionStyle == 7) selectionFx.spotlight::lightAt else null,
                )
            } catch (error: Exception) {
                logCandidateLayoutException("candidate_draw", activeHighlightIndex, error)
            }
            if (animationWasActive || strip.isEntryTransitionActive) postInvalidateOnAnimation()
            canvas.restoreToCount(idleLayer)
            drawNetworkEmojiAction(canvas, idleAlpha)
            if (idleFadeStartedAt != 0L) {
                if (idleElapsed >= idleFadeDurationMs) {
                    idleFadeStartedAt = 0L
                    lastShownPreedit = ""
                    lastShownCandidates = emptyList()
                    strip.show("", emptyList())
                    repaint()
                } else postInvalidateOnAnimation()
            }
            if (expandable) {
                // View 的 scrollTo 会平移整个 onDraw 画布；操作图标必须抵消该偏移，固定在右端。
                val fixedActionLayer = canvas.save()
                canvas.translate(scrollX.toFloat(), 0f)
                drawExpand(canvas)
                canvas.restoreToCount(fixedActionLayer)
            }
            // 候选栏底部不再绘制横向下划分界线，避免与选中框/主题边缘产生重叠。
            drawCommitFly(canvas)
            Unit
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (passwordModeGuard != null) {
            val centers = PasswordPreview.iconCenters(width.toFloat(), density)
            // 命中区按最近中心归属，避免相邻 ±14dp 热区重叠时误触另一图标。
            val nearestCenter = listOf(centers.eye, centers.copy, centers.clipboard, centers.dice)
                .minByOrNull { kotlin.math.abs(event.x - it) }
            val hitCenter = nearestCenter?.takeIf { PasswordPreview.hitIcon(event.x, it, density) }
            val onDice = hitCenter == centers.dice
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (onDice) {
                        randomIconDownAt = SystemClock.uptimeMillis()
                        removeCallbacks(randomIconLongPress)
                        postDelayed(randomIconLongPress, randomIconLongMs)
                    } else {
                        randomIconDownAt = 0L
                        removeCallbacks(randomIconLongPress)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasShortPress = randomIconDownAt != 0L
                    randomIconDownAt = 0L
                    removeCallbacks(randomIconLongPress)
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        when {
                            wasShortPress && onDice -> applyRandomPassword()
                            hitCenter == centers.eye -> passwordPreview.cycle()
                            hitCenter == centers.copy -> copyPasswordToClipboard(passwordModeGuard!!)
                            hitCenter == centers.clipboard -> listener.onPasswordClipboard()
                            hitCenter == centers.dice -> Unit
                            else -> listener.onPasswordPreviewCommit()
                        }
                    }
                    invalidate()
                }
            }
            return true
        }
        if (!keepFloatingVisible && !strip.isEmpty && lastShownPreedit.isNullOrEmpty() &&
            event.actionMasked in setOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)
        ) {
            idleFadeStartedAt = 0L
            idleHandler.removeCallbacks(hideIdleCandidates)
            // 自动联想候选不因用户浏览/滑动后等待 5 秒而淡出。
        }
        if (toolbarShown && !resizing && !popup.showing) {
            if (toolbar.isCompactVoiceActive) {
                toolbarInertia.stop()
            } else {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) toolbarInertia.scrollTo(toolbar.offset)
                toolbarInertia.onTouchEvent(event)
            }
        }
        return when {
        resizing -> resizeHandle.onTouch(event, width)
        popup.showing -> onPopupTouch(event)
        else -> {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                onPreedit = strip.pinyinMode && strip.caretAt(event.x - strip.leftInsetPx(stripWidth), event.y) >= 0
                dragCaret = -1
                // 长按一触发 GestureDetector 就不再给拖动；按在拼音行上先停一停再拖也要跟
                gestures.setIsLongpressEnabled(!onPreedit)
            }
            val handled = gestures.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                strip.pauseEmojiAfterLongPress()
            }
            if (onPreedit && (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL)) {
                onPreedit = false
                dragCaret = -1
                gestures.setIsLongpressEnabled(true)
            }
            handled || onPreedit
        }
        }
    }

    private fun applyRandomPassword() {
        listener.onRandomPasswordGenerated(RandomPasswordGenerator.generate(randomPasswordConfig))
        invalidate()
    }

    private fun openRandomPasswordSheet() {
        val saved = loadRandomPasswordConfig()
        randomPasswordConfig.length = saved.length
        randomPasswordConfig.useDigits = saved.useDigits
        randomPasswordConfig.useLetters = saved.useLetters
        randomPasswordConfig.useSymbols = saved.useSymbols
        randomPasswordConfig.letterCase = saved.letterCase
        randomPasswordConfig.preciseCounts = saved.preciseCounts
        randomPasswordConfig.digitCount = saved.digitCount
        randomPasswordConfig.letterCount = saved.letterCount
        randomPasswordConfig.symbolCount = saved.symbolCount
        randomPasswordConfig.clamp()
        listener.onRandomPasswordSheetRequested(randomPasswordConfig)
    }

    /** 首选或当前选中词及其释义共用同一套呼吸高亮。 */
    /** 候选绘制异常只记录布局元数据和异常字符标记，不记录候选原文。 */
    private fun logCandidateLayoutException(stage: String, selectedIndex: Int, error: Exception) {
        runCatching {
            val candidate = strip.candidates.getOrNull(selectedIndex)
            val entryRect = strip.wordRect(selectedIndex)
            val selectedRect = strip.candidateEffectRect(selectedIndex, minOf((stripWidth - strip.leftInsetPx(stripWidth)).coerceAtLeast(1f) / 3f, 180f * density))
            val text = candidate?.text.orEmpty()
            val hasAnomalousChars = text.codePoints().anyMatch { cp ->
                val type = Character.getType(cp)
                type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() ||
                    type == Character.PRIVATE_USE.toInt() || type == Character.UNASSIGNED.toInt() ||
                    cp == 0xFFFD || cp == 0xFFFC || cp == 0xFEFF ||
                    cp in 0x200B..0x200F || cp in 0x202A..0x202E || cp in 0x2060..0x206F
            }
            val containsEmoji = candidate != null && strip.isEmojiCandidate(selectedIndex)
            val hasGloss = strip.hasGloss(selectedIndex)
            val glossLoaded = strip.glossLoaded(selectedIndex)
            AppLog.error(
                "QJ_CANDIDATE_LAYOUT_EXCEPTION stage=" + stage +
                    " frame=" + strip.layoutFrameId + " hasAnomalousOrHiddenChars=" + hasAnomalousChars +
                    " panelH=" + height + " rowH=" + (entryRect?.height() ?: 0f) +
                    " selectedIndex=" + selectedIndex + " selectedRect=" + (selectedRect?.toShortString() ?: "null") +
                    " entryRect=" + (entryRect?.toShortString() ?: "null") +
                    " hasGloss=" + hasGloss + " containsEmoji=" + containsEmoji +
                    " pinyinMode=" + strip.pinyinMode + " glossLoaded=" + glossLoaded +
                    " error=" + error.javaClass.simpleName + ":" + error.message.orEmpty()
            )
        }.onFailure { diagnosticError ->
            AppLog.error("QJ_CANDIDATE_LAYOUT_EXCEPTION diagnostic_failed stage=" + stage + " error=" + diagnosticError.javaClass.simpleName)
        }
    }
    private fun currentCandidateSelectionStyle(): Int {
        val prefs = Settings.preferences(context)
        val stored = prefs.getInt(Settings.KEY_CANDIDATE_SELECTION_STYLE, 0)
        // 新版 0..10 与当前面板列表一一对应；不可把 4..6 当旧版编号，
        // 否则星屑、液态玻璃、全息会被每帧重置为默认效果。
        return stored.coerceIn(0, 10)
    }

    private fun drawCandidatePulse(canvas: Canvas, index: Int) {
        // 弹簧入场期间选中框也必须立即绘制；不能等文字动画结束后才启动脉冲。
        // 高亮框仍使用已校验的当前布局矩形，不参与候选文字的触摸命中计算。
        if (index !in strip.candidates.indices) {
            val frameId = strip.layoutFrameId
            val skipKey = "$frameId:$index:${strip.candidates.size}:${strip.preeditLength}:${strip.pinyinMode}"
            if (lastSkippedHighlightDiagnosticKey != skipKey) {
                lastSkippedHighlightDiagnosticKey = skipKey
                Log.w(
                    "QJ_CANDIDATE_GEOMETRY",
                    "stage=skip reason=invalid_highlight frame=$frameId selected=$index " +
                        "candidateCount=${strip.candidates.size} firstDisplayable=${strip.firstDisplayableCandidateIndex} " +
                        "preeditLength=${strip.preeditLength} pinyinMode=${strip.pinyinMode} " +
                        "scrollX=$scrollX view=${stripWidth}x$height",
                )
            }
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        // 高亮框的动画状态绑定当前候选下标；空格手势滑到下一个词时，特效框立即跟随。
        if (activePulseIndex != index) {
            activePulseIndex = index
            activePulseStartedAt = now
        }
        val elapsed = now - activePulseStartedAt
        // 与候选字实际绘制使用同一截断宽度：先按 Rust 的 wordRect 排除释义区域，
        // 再按 Android 字形测量收紧选中框；英文释义仍由独立的下方 hit 区绘制。
        // 选中框按候选实际字形宽度计算，不再强制限制为视口的三分之一；
        // 英文长词/记忆词可横向滚动完整查看，选中框也必须完整包裹实际显示内容。
        val frameId = strip.layoutFrameId
        val rect = strip.candidateEffectRect(index)
        val geometryKey = "$frameId:$index:${strip.preeditLength}:${strip.pinyinMode}"
        // 布局几何诊断只在候选布局帧/选中项变化时记录；动画每帧仍正常绘制，
        // 避免高频输入和选中框动画把同步 Log 写入变成 UI 线程负担。
        val layoutDiagnosticKey = "$frameId:$index:layout"
        if (lastGeometryDiagnosticKey != layoutDiagnosticKey) {
            lastGeometryDiagnosticKey = layoutDiagnosticKey
            Log.i("QJ_CANDIDATE_GEOMETRY",
                "stage=layout frame=$frameId selected=$index scrollX=$scrollX inset=${strip.leftInsetPx(stripWidth)} " +
                    "view=${stripWidth}x$height ${strip.diagnosticGeometry(index, Float.MAX_VALUE)}")
        }
        if (rect == null) {
            val key = "$frameId:$index:null"
            if (lastPulseDiagnosticKey != key) {
                lastPulseDiagnosticKey = key
                Log.w("QJ_SELECTION_FRAME", "missing_rect frame=$frameId selected=$index candidates=${strip.candidates.size}")
            }
            return
        }
        // 弹簧波浪期间，高亮框同步跟随当前候选的平移与缩放，避免先出现固定框、文字再追上来。
        // 选中框必须跟随当前候选实际绘制的弹簧位移/缩放。
        // 不论是默认首选还是用户横滑预选，都使用同一变换，避免文字移动而选中框留在原位。
        // 复用当前候选文字动画的真实变换：弹簧、Steadicam、共享元素转场均不另算坐标。
        strip.selectionVisualRect(index, rect)?.let(rect::set)
        // 胶囊双弹簧是选中框自身的移动反馈，不应被文字入场动画状态整体关闭。
        // 文字的真实位置已先同步到 rect，再由胶囊弹簧产生轻微滞后与回弹。
        // 候选字词四周留出呼吸间距；仅扩大绘制框，不改变候选命中区域。
        rect.inset(-3f * density, -2.5f * density)
        // View 的滚动变换会统一作用于 onDraw 画布；这里仅补候选内容的左内边距，
        // 不能再次减 scrollX，否则滚动时选中框会比候选文字多移动一倍。
        rect.offset(strip.leftInsetPx(stripWidth), 0f)
        // 动画/横滑可能把选中候选的几何推到视口外；先确认与可见区相交，
        // 再将选中框边缘约束到候选栏视口，避免高亮跳到待显示候选的区域。
        val visibleLeft = (scrollX + strip.leftInsetPx(stripWidth)).toFloat()
        val visibleRight = (scrollX + stripWidth).toFloat()
        if (rect.right <= visibleLeft || rect.left >= visibleRight) return
        rect.left = rect.left.coerceAtLeast(visibleLeft)
        rect.right = rect.right.coerceAtMost(visibleRight)
        selectionDiagnosticRect.set(rect)
        rect.top = rect.top.coerceAtLeast(3f * density)
        rect.bottom = rect.bottom.coerceAtMost(height - 3f * density)
        if (!rect.left.isFinite() || !rect.top.isFinite() || !rect.right.isFinite() || !rect.bottom.isFinite() ||
            rect.width() <= 0f || rect.height() <= 0f
        ) {
            val key = "$frameId:$index:invalid"
            if (lastPulseDiagnosticKey != key) {
                lastPulseDiagnosticKey = key
                Log.e("QJ_SELECTION_FRAME", "invalid_rect frame=$frameId selected=$index rect=$rect")
            }
            return
        }
        if (rect.right <= scrollX.toFloat() || rect.left >= (scrollX + stripWidth).toFloat()) {
            val key = "$frameId:$index:offscreen"
            if (lastPulseDiagnosticKey != key) {
                lastPulseDiagnosticKey = key
                Log.d("QJ_SELECTION_FRAME", "offscreen frame=$frameId selected=$index rect=$rect scroll=$scrollX viewport=$stripWidth")
            }
            return
        }
        // 选中框的动画坐标逐帧变化，但诊断日志按布局帧去重；不影响坐标计算和绘制。
        val selectionDiagnosticKey = "$frameId:$index:selection"
        if (lastGeometryFinalDiagnosticKey != selectionDiagnosticKey) {
            lastGeometryFinalDiagnosticKey = selectionDiagnosticKey
            Log.i("QJ_CANDIDATE_GEOMETRY",
                "stage=selection frame=$frameId selected=$index preClamp=$selectionDiagnosticRect final=$rect " +
                    "scrollX=$scrollX inset=${strip.leftInsetPx(stripWidth)}")
        }
        val effect = currentCandidateSelectionStyle()
        val fxStyle = when (effect) {
            4 -> SelStyle.STARDUST
            5 -> SelStyle.GLASS
            6 -> SelStyle.HOLOGRAM
            7 -> SelStyle.SPOTLIGHT
            8 -> SelStyle.COMET
            9 -> SelStyle.NEON
            10 -> SelStyle.LIQUID
            else -> null
        }
        if (fxStyle == null) {
            if (lastSelectionFxStyle != -1) {
                selectionFx.clear()
                lastSelectionFxStyle = -1
                lastSelectionFxIndex = -1
                lastSelectionFxFrameAt = 0L
            }
            rect.set(selectionFrameMotion.update(rect))
        } else {
            if (lastSelectionFxStyle != effect) {
                selectionFx.clear()
                lastSelectionFxIndex = -1
                lastSelectionFxStyle = effect
                selectionFx.style = fxStyle
            }
            val prefsColor = Settings.preferences(context).getInt(Settings.KEY_CANDIDATE_SELECTION_COLOR, 0)
                .takeIf { it != 0 } ?: palette.brand
            if (lastSelectionFxAccent != prefsColor) {
                // 自定义选中框颜色优先；未设置时直接跟随当前输入法主题强调色。
                selectionFx.useAccent(prefsColor)
                selectionFx.spotlight.color = prefsColor
                lastSelectionFxAccent = prefsColor
            }
            selectionFx.setTarget(rect.left, rect.right, rect.top, rect.bottom, jump = lastSelectionFxIndex == -1)
            val fxNow = SystemClock.uptimeMillis()
            val fxDt = if (lastSelectionFxFrameAt == 0L) 0.016f else
                ((fxNow - lastSelectionFxFrameAt) / 1000f).coerceIn(0f, 0.033f)
            lastSelectionFxFrameAt = fxNow
            if (effect == 7) {
                // 聚光灯目标已由上面的 selectionFx.setTarget() 统一更新；
                // 这里只同步光束起点，动画统一交给 selectionFx.step() 每帧推进一次。
                selectionFx.spotlight.beamTopY = strip.candidatesTop.toFloat().takeIf { it > 0f } ?: rect.top
            }
            lastSelectionFxIndex = index
            selectionFx.step(fxDt)
        }
        val drawKey = "$frameId:$index:draw"
        if (lastPulseDiagnosticKey != drawKey) {
            lastPulseDiagnosticKey = drawKey
            val effectName = when (effect) {
                1 -> "gradient_glass_pill"
                2 -> "solid_emphasis"
                3 -> "simple_border"
                4 -> "stardust"
                5 -> "liquid_glass"
                6 -> "hologram"
                7 -> "spotlight"
                8 -> "comet"
                9 -> "neon"
                10 -> "liquid"
                else -> "elastic_capsule"
            }
            Log.d("QJ_SELECTION_FRAME", "draw frame=$frameId selected=$index rect=$rect effect=$effectName")
        }
        val phase = (elapsed % FIRST_CANDIDATE_PULSE_PERIOD_MS).toFloat() /
            FIRST_CANDIDATE_PULSE_PERIOD_MS
        val breath = (0.5f + 0.5f * sin(phase * (Math.PI * 2.0).toFloat()))
        if (lastSelectionStyle != effect) {
            lastSelectionStyle = effect
            updateNeonAnimator()
            setLayerType(if (effect == 0) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_SOFTWARE, null)
        }
        val accent = Settings.preferences(context).getInt(Settings.KEY_CANDIDATE_SELECTION_COLOR, 0)
            .takeIf { it != 0 } ?: palette.brand
        selectionLayerBounds.set(scrollX.toFloat(), 0f, (scrollX + stripWidth).toFloat(), height.toFloat())
        val layer = canvas.saveLayer(selectionLayerBounds, null)
        canvas.clipRect(scrollX.toFloat(), 0f, (scrollX + stripWidth).toFloat(), height.toFloat())
        when (effect) {
            1 -> {
                rebuildSelectBox(rect, effect)
                drawGradientPillSelection(canvas)
            }
            2 -> drawSolidEmphasisSelection(canvas, rect, accent)
            3 -> drawSimpleBorderSelection(canvas, rect, accent)
            in 4..6, in 8..10 -> selectionFx.draw(canvas)
            7 -> selectionFx.spotlight.draw(canvas)
            else -> drawElasticCapsuleSelection(canvas, rect, accent, breath)
        }

        // 选中框也套用候选文字相同的左右渐隐遮罩，滑到边缘时不会留下完整发光框。
        val leftEdge = scrollX + strip.leftInsetPx(stripWidth)
        val rightEdge = scrollX + stripWidth
        val fadeWidth = minOf(30f * density, stripWidth.toFloat()).coerceAtLeast(1f)
        pulseMaskLeftMatrix.setScale(fadeWidth, 1f)
        pulseMaskLeftMatrix.postTranslate(leftEdge.toFloat(), 0f)
        pulseMaskLeftShader.setLocalMatrix(pulseMaskLeftMatrix)
        pulseMaskPaint.shader = pulseMaskLeftShader
        canvas.drawRect(scrollX.toFloat(), 0f, rightEdge.toFloat(), height.toFloat(), pulseMaskPaint)
        pulseMaskRightMatrix.setScale(fadeWidth, 1f)
        pulseMaskRightMatrix.postTranslate((rightEdge - fadeWidth).toFloat(), 0f)
        pulseMaskRightShader.setLocalMatrix(pulseMaskRightMatrix)
        pulseMaskPaint.shader = pulseMaskRightShader
        canvas.drawRect(scrollX.toFloat(), 0f, rightEdge.toFloat(), height.toFloat(), pulseMaskPaint)
        pulseMaskPaint.shader = null
        canvas.restoreToCount(layer)
        // 这是选中框 Canvas 绘制完成后的最终坐标；与 stage=layout/selection 配对分析。
        val finalEffectName = when (effect) {
            1 -> "gradient_glass_pill"
            2 -> "solid_emphasis"
            3 -> "simple_border"
            4 -> "stardust"
            5 -> "liquid_glass"
            6 -> "hologram"
            7 -> "spotlight"
            8 -> "comet"
            9 -> "neon"
            10 -> "liquid"
            else -> "elastic_capsule"
        }
        val drawDiagnosticKey = "$frameId:$index:draw"
        if (lastGeometryDiagnosticKey != drawDiagnosticKey) {
            lastGeometryDiagnosticKey = drawDiagnosticKey
            Log.i("QJ_CANDIDATE_GEOMETRY",
                "stage=draw frame=$frameId selected=$index rect=$rect effect=$finalEffectName " +
                    "canvasScroll=$scrollX view=${stripWidth}x$height")
        }
        if (effect == 7 && selectionFx.spotlight.needsFrames) postInvalidateOnAnimation()
        else if ((effect in 4..6 || effect in 8..10) && selectionFx.needsFrames) postInvalidateOnAnimation()
        else if (effect < 4) postInvalidateOnAnimation()
    }

    private fun drawElasticCapsuleSelection(canvas: Canvas, rect: RectF, accent: Int, breath: Float) {
        // 基础弹性胶囊维持原有外观与颜色设置。
        selectionGlowBounds.set(rect)
        selectionGlowBounds.inset(-3.2f * density, -2.8f * density)
        elasticEdgeHaloPaint.color = accent
        canvas.drawRoundRect(selectionGlowBounds, 12f * density, 12f * density, elasticEdgeHaloPaint)
        selectionEffectBounds.set(rect)
        selectionEffectBounds.inset(-1.2f * density, -1f * density)
        if (elasticGradientShader == null || elasticGradientShaderAccent != accent) {
            elasticGradientShaderAccent = accent
            elasticGradientShader = LinearGradient(
                0f, 0f, 1f, 1f,
                intArrayOf((accent and 0x00FFFFFF) or 0x26303030, (accent and 0x00FFFFFF) or 0x50303030, (accent and 0x00FFFFFF) or 0x20303030),
                floatArrayOf(0f, 0.52f, 1f), Shader.TileMode.CLAMP,
            )
        }
        elasticShaderMatrix.setScale(selectionGlowBounds.width(), selectionGlowBounds.height())
        elasticShaderMatrix.postTranslate(selectionGlowBounds.left, selectionGlowBounds.top)
        elasticGradientShader?.setLocalMatrix(elasticShaderMatrix)
        firstCandidateGlow.shader = elasticGradientShader
        firstCandidateGlow.alpha = (175f + breath * 70f).toInt()
        firstCandidateGlow.setShadowLayer(4f * density, 0f, 0f, accent)
        canvas.drawRoundRect(selectionGlowBounds, 11f * density, 11f * density, firstCandidateGlow)
        firstCandidateGlow.clearShadowLayer()
        firstCandidateGlow.shader = null
        firstCandidateRing.color = accent
        firstCandidateRing.alpha = (135f + breath * 105f).toInt()
        firstCandidateRing.setShadowLayer(2.5f * density, 0f, 0f, accent)
        canvas.drawRoundRect(selectionEffectBounds, 9f * density, 9f * density, firstCandidateRing)
        firstCandidateRing.clearShadowLayer()
    }

    /** 依据当前候选选中框尺寸重建 CandidateSelectBox 路径和渐变；复用全部绘制对象。 */
    private fun rebuildSelectBox(rect: RectF, style: Int) {
        selectBoxRect.set(rect)
        selectBoxRadius = if (style == 1) selectBoxRect.height() / 2f else selectBoxRect.height() * 0.24f
        selectBoxPath.reset()
        selectBoxPath.addRoundRect(selectBoxRect, selectBoxRadius, selectBoxRadius, Path.Direction.CW)
        selectBoxMeasure.setPath(selectBoxPath, true)
        selectBoxPathLength = selectBoxMeasure.length
        if (selectBoxShaderWidth < 0) {
            selectBoxShaderWidth = 1
            selectBoxShaderHeight = 1
            fillPaint.shader = LinearGradient(
                0f, 0f, 1f, 0.9f,
                intArrayOf(
                    0xFFFF8A5C.toInt(), 0xFFFF4F8B.toInt(), 0xFFC04CFF.toInt(),
                    0xFF5B6BFF.toInt(), 0xFF1FD8FF.toInt(),
                ),
                floatArrayOf(0f, 0.22f, 0.5f, 0.74f, 1f), Shader.TileMode.CLAMP,
            )
            glowFillPaint.shader = fillPaint.shader
            glassPaint.shader = LinearGradient(
                0f, 0f, 0f, 1f,
                intArrayOf(0x55FFFFFF, 0x18FFFFFF, 0x00FFFFFF, 0x22000000),
                floatArrayOf(0f, 0.35f, 0.6f, 1f), Shader.TileMode.CLAMP,
            )
            rimPaint.strokeWidth = 1.6f * density
            rimPaint.shader = LinearGradient(
                0f, 0f, 0f, 1f,
                intArrayOf(0xAAFFFFFF.toInt(), 0x44FFFFFF, 0x22FFFFFF, 0x55FFFFFF),
                floatArrayOf(0f, 0.3f, 0.7f, 1f), Shader.TileMode.CLAMP,
            )
            innerRimPaint.strokeWidth = 1f * density
            innerRimPaint.shader = LinearGradient(
                0f, 0f, 0f, 0.5f,
                0x66FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP,
            )
            linePaint.shader = LinearGradient(
                0f, 0f, 1f, 0f,
                intArrayOf(0xFF8DB8E0.toInt(), 0xFFB4D6EC.toInt(), 0xFFEAF2F8.toInt(), 0xFFFFFFFF.toInt()),
                floatArrayOf(0f, 0.3f, 0.7f, 1f), Shader.TileMode.CLAMP,
            )
        }
        selectBoxShaderMatrix.setScale(selectBoxRect.width(), selectBoxRect.height())
        selectBoxShaderMatrix.postTranslate(selectBoxRect.left, selectBoxRect.top)
        fillPaint.shader?.setLocalMatrix(selectBoxShaderMatrix)
        glowFillPaint.shader?.setLocalMatrix(selectBoxShaderMatrix)
        glassPaint.shader?.setLocalMatrix(selectBoxShaderMatrix)
        rimPaint.shader?.setLocalMatrix(selectBoxShaderMatrix)
        innerRimPaint.shader?.setLocalMatrix(selectBoxShaderMatrix)
        linePaint.shader?.setLocalMatrix(selectBoxShaderMatrix)
    }

    // 效果一：完整复刻橙粉→粉→紫→蓝紫→青渐变玻璃胶囊。
    private fun drawGradientPillSelection(canvas: Canvas) {
        canvas.drawRoundRect(selectBoxRect, selectBoxRadius, selectBoxRadius, glowFillPaint)
        canvas.drawRoundRect(selectBoxRect, selectBoxRadius, selectBoxRadius, fillPaint)
        canvas.drawRoundRect(selectBoxRect, selectBoxRadius, selectBoxRadius, glassPaint)
        val inset = 2f * density
        canvas.drawRoundRect(
            selectBoxRect.left + inset, selectBoxRect.top + inset,
            selectBoxRect.right - inset, selectBoxRect.bottom - inset,
            selectBoxRadius - inset, selectBoxRadius - inset, innerRimPaint,
        )
        canvas.drawRoundRect(selectBoxRect, selectBoxRadius, selectBoxRadius, rimPaint)
    }

    // 效果二：完整复刻雾状轮廓和四个沿边缘流动的光点。
    private fun updateNeonPalette(accent: Int) {
        if (neonAccentColor == accent) return
        neonAccentColor = accent
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(accent, hsv)
        val saturation = hsv[1].coerceAtLeast(0.18f)
        val glowHsv = floatArrayOf(hsv[0], (saturation * 0.72f).coerceAtMost(0.88f), 1f)
        val coreHsv = floatArrayOf(hsv[0], (saturation * 0.28f).coerceAtMost(0.38f), 1f)
        val glow = android.graphics.Color.HSVToColor(0x66, glowHsv)
        val core = android.graphics.Color.HSVToColor(0xF5, coreHsv)
        val hot = android.graphics.Color.HSVToColor(0xFF, floatArrayOf(hsv[0], (saturation * 0.12f).coerceAtMost(0.2f), 1f))
        neonSegmentGlowColor = glow
        neonSegmentCoreColor = hot
        hazePaint.color = glow
        lineGlowPaint.color = glow
        linePaint.shader = null
        linePaint.color = core
        linePaint.strokeWidth = 1.5f * density
        segmentGlowPaint.color = glow
        segmentLinePaint.color = hot
        spotPaint.shader = android.graphics.RadialGradient(
            0f, 0f, spotRadius,
            intArrayOf(hot, core, glow, android.graphics.Color.TRANSPARENT),
            floatArrayOf(0f, 0.28f, 0.62f, 1f), Shader.TileMode.CLAMP,
        )
    }

    private fun drawNeonOutlineSelection(canvas: Canvas) {
        canvas.drawPath(selectBoxPath, hazePaint)
        canvas.drawPath(selectBoxPath, lineGlowPaint)
        canvas.drawPath(selectBoxPath, linePaint)
        if (selectBoxPathLength <= 1f) return
        // 光点仅覆盖边框附近的一小段，避免形成漂浮在边框外的大光球。
        val segmentLength = selectBoxPathLength * 0.065f
        for (i in selectBoxSpotOffsets.indices) {
            val center = (neonProgress + selectBoxSpotOffsets[i]) % 1f * selectBoxPathLength
            val breathe = 0.88f + 0.12f * sin((neonProgress * 2f + i * 0.37f) * Math.PI * 2.0).toFloat()
            val alpha = (255f * breathe).toInt().coerceIn(0, 255)
            segmentGlowPaint.color = android.graphics.Color.argb(
                (alpha * 0.48f).toInt(),
                android.graphics.Color.red(neonSegmentGlowColor),
                android.graphics.Color.green(neonSegmentGlowColor),
                android.graphics.Color.blue(neonSegmentGlowColor),
            )
            segmentLinePaint.color = android.graphics.Color.argb(
                alpha,
                android.graphics.Color.red(neonSegmentCoreColor),
                android.graphics.Color.green(neonSegmentCoreColor),
                android.graphics.Color.blue(neonSegmentCoreColor),
            )
            strokeSelectBoxSegment(canvas, center - segmentLength / 2f, center + segmentLength / 2f, segmentGlowPaint)
            strokeSelectBoxSegment(canvas, center - segmentLength / 2f, center + segmentLength / 2f, segmentLinePaint)
            selectBoxMeasure.getPosTan(center, selectBoxPosition, null)
            val save = canvas.save()
            canvas.translate(selectBoxPosition[0], selectBoxPosition[1])
            spotPaint.alpha = alpha
            canvas.drawCircle(0f, 0f, spotRadius, spotPaint)
            canvas.restoreToCount(save)
        }
    }

    /** 恢复旧版单条霓虹流光描边预设。 */
    private fun drawLegacyNeonOutlineSelection(canvas: Canvas) {
        canvas.drawPath(selectBoxPath, hazePaint)
        canvas.drawPath(selectBoxPath, lineGlowPaint)
        canvas.drawPath(selectBoxPath, linePaint)
        if (selectBoxPathLength <= 1f) return
        val length = selectBoxPathLength * 0.22f
        val start = neonProgress * selectBoxPathLength
        strokeSelectBoxSegment(canvas, start, start + length, segmentGlowPaint)
        strokeSelectBoxSegment(canvas, start, start + length, segmentLinePaint)
    }

    /** 恢复旧版沿边框流动的彩色亮边预设。 */
    private fun drawBackgroundGradientCycle(canvas: Canvas) {
        // 无描边的彩色背景，渐变横向循环流动，shader 不参与候选触摸命中。
        backgroundGradientMatrix.setScale(selectBoxRect.width(), selectBoxRect.height())
        backgroundGradientMatrix.postTranslate(selectBoxRect.left, selectBoxRect.top)
        backgroundGradientMatrix.postTranslate(-selectBoxRect.width() * neonProgress, 0f)
        backgroundGradientShader.setLocalMatrix(backgroundGradientMatrix)
        backgroundGradientPaint.shader = backgroundGradientShader
        backgroundGradientPaint.alpha = 190
        canvas.drawRoundRect(selectBoxRect, selectBoxRadius, selectBoxRadius, backgroundGradientPaint)
        backgroundGradientPaint.shader = null
    }

    private fun drawSolidEmphasisSelection(canvas: Canvas, rect: RectF, accent: Int) {
        selectionAccentFillPaint.color = (accent and 0x00FFFFFF) or 0x3A000000
        canvas.drawRoundRect(rect, rect.height() * 0.24f, rect.height() * 0.24f, selectionAccentFillPaint)
        selectionAccentStrokePaint.strokeWidth = 1.4f * density
        selectionAccentStrokePaint.color = accent
        canvas.drawRoundRect(rect, rect.height() * 0.24f, rect.height() * 0.24f, selectionAccentStrokePaint)
    }

    private fun drawSimpleBorderSelection(canvas: Canvas, rect: RectF, accent: Int) {
        selectionAccentStrokePaint.strokeWidth = 1.35f * density
        selectionAccentStrokePaint.color = accent
        canvas.drawRoundRect(rect, rect.height() * 0.24f, rect.height() * 0.24f, selectionAccentStrokePaint)
    }

    /** 沿选中框路径绘制光点线段，自动处理轮廓首尾环绕。 */
    private fun strokeSelectBoxSegment(canvas: Canvas, start: Float, end: Float, paint: Paint) {
        if (selectBoxPathLength <= 1f) return
        val startOnPath = (start % selectBoxPathLength + selectBoxPathLength) % selectBoxPathLength
        val endOnPath = startOnPath + (end - start)
        selectBoxSegmentPath.reset()
        if (endOnPath <= selectBoxPathLength) {
            selectBoxMeasure.getSegment(startOnPath, endOnPath, selectBoxSegmentPath, true)
        } else {
            selectBoxMeasure.getSegment(startOnPath, selectBoxPathLength, selectBoxSegmentPath, true)
            selectBoxMeasure.getSegment(0f, endOnPath - selectBoxPathLength, selectBoxSegmentPath, true)
        }
        canvas.drawPath(selectBoxSegmentPath, paint)
    }

    private fun updateNeonAnimator() {
        val shouldRun = false && lastSelectionStyle in 2..4 && isAttachedToWindow && windowVisibility == View.VISIBLE
        if (shouldRun && neonAnimator == null) {
            neonAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 24000L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    neonProgress = it.animatedValue as Float
                    postInvalidateOnAnimation()
                }
                start()
            }
        } else if (!shouldRun && neonAnimator != null) {
            neonAnimator?.cancel()
            neonAnimator = null
        }
    }

    /** 候选格右上角的小电话/短信入口；普通候选文字区域仍照常点击上屏。 */
    private fun smartActions(text: String): List<String> {
        val phone = Regex("(?<!\\d)(?:\\+?86[- ]?)?1[3-9]\\d{9}(?!\\d)").containsMatchIn(text)
        return when {
            phone -> listOf("phone", "sms")
            text.contains("电话") -> listOf("phone")
            text.contains("短信") -> listOf("sms")
            else -> emptyList()
        }
    }

    private fun smartActionAt(index: Int, text: String, contentX: Float, y: Float): String? {
        val actions = smartActions(text)
        if (actions.isEmpty()) return null
        val rect = strip.wordRect(index)?.apply { offset(strip.leftInsetPx(stripWidth), 0f) } ?: return null
        // 快捷按钮固定在候选格底部的独立操作行，不再压在候选文字上。
        val cy = rect.bottom - 9f * density
        if (y !in (cy - 9f * density)..(cy + 9f * density)) return null
        actions.forEachIndexed { i, action ->
            val cx = rect.right - (11f + i * 21f) * density
            if (contentX in (cx - 9f * density)..(cx + 9f * density)) return action
        }
        return null
    }

    private fun drawSmartActions(canvas: Canvas) {
        strip.candidates.forEachIndexed { index, candidate ->
            val actions = smartActions(candidate.text)
            val rect = strip.wordRect(index)?.apply { offset(strip.leftInsetPx(stripWidth), 0f) } ?: return@forEachIndexed
            actions.forEachIndexed { i, action ->
                val cx = rect.right - (11f + i * 21f) * density - scrollX
                val cy = rect.bottom - 9f * density
                canvas.drawRoundRect(
                    cx - 9f * density, cy - 8f * density,
                    cx + 9f * density, cy + 8f * density,
                    5f * density, 5f * density, smartActionBg,
                )
                canvas.drawText(if (action == "phone") "☎" else "✉", cx, cy + 4f * density, smartActionText)
            }
        }
    }

    /** 钉在右端的 ⌄：与候选行同一高度居中，左边一道短竖线隔开。 */
    private fun drawExpand(canvas: Canvas) {
        // 右端操作槽固定在 View 坐标，不跟随候选内容的 scrollX；与工具栏右侧槽完全对齐。
        val left = stripWidth.toFloat()
        if (!transparentBackground) {
            expandFill.color = strip.background
            canvas.drawRect(left, 0f, width.toFloat(), height.toFloat(), expandFill)
        }
        val cy = height / 2f
        if (lastShownPreedit.isNullOrEmpty()) {
            // 清除候选统一使用简洁的 X，不再显示垃圾桶图标。
            val cx = width - expandSlot / 2f
            val half = 5.5f * density
            expandIcon.style = Paint.Style.STROKE
            expandIcon.strokeWidth = 2.2f * density
            expandIcon.strokeCap = Paint.Cap.ROUND
            canvas.drawLine(cx - half, cy - half, cx + half, cy + half, expandIcon)
            canvas.drawLine(cx + half, cy - half, cx - half, cy + half, expandIcon)
            expandIcon.style = Paint.Style.FILL
        } else {
            // 统一为简洁的下折角“∨”，采用图标栏圆头/圆角笔画风格。
            val cx = width - expandSlot / 2f
            val halfW = 6.5f * density
            val halfH = 4.5f * density
            expandIcon.style = Paint.Style.STROKE
            expandIcon.strokeWidth = 2.25f * density
            expandIcon.strokeCap = Paint.Cap.ROUND
            expandIcon.strokeJoin = Paint.Join.ROUND
            canvas.drawLine(cx - halfW, cy - halfH, cx, cy + halfH, expandIcon)
            canvas.drawLine(cx, cy + halfH, cx + halfW, cy - halfH, expandIcon)
            expandIcon.style = Paint.Style.FILL
        }
    }

    /**
     * 沿拼音行拖：光标跟着手指落到最近的字缝，每过一格轻震一下（#881）。
     * 拼音行按视图坐标画、不随候选滚动；新的一帧到了缝的位置会变，所以每次按手指重新找。
     */
    private fun dragCaret(x: Float) {
        val caret = strip.caretNear(x - strip.leftInsetPx(stripWidth))
        if (caret < 0 || caret == dragCaret) return
        dragCaret = caret
        visibleCaretIndex = caret
        invalidate()
        Haptics.tap(context)
        listener.onMoveCaret(caret)
    }

    private fun tap(x: Float, y: Float) {
        networkEmojiHit()?.query?.takeIf { networkEmojiBounds.contains(x, y) }?.let { query ->
            listener.onNetworkEmojiSearch(query)
            return
        }
        // 主动提示显示期间，点击候选栏任意区域都执行提示动作，而不是误选被临时覆盖的候选。
        if (notice != null && noticeOverridesCandidates) {
            val action = notice!!.second
            clearNotice()
            action()
            return
        }
        if (compactFloating && !lastShownPreedit.isNullOrEmpty() && x >= stripWidth) {
            listener.hideKeyboard()
            return
        }
        if (expandable && x >= stripWidth) {
            if (lastShownPreedit.isNullOrEmpty()) listener.onClearCandidates()
            else listener.onExpand()
            return
        }
        // 拼音行钉在视口上，不随候选滚动，按视图坐标查
        val caret = strip.caretAt(x - strip.leftInsetPx(stripWidth), y)
        if (caret >= 0) {
            visibleCaretIndex = caret
            invalidate()
            listener.onMoveCaret(caret)
            return
        }
        if (!strip.isEmpty) {
            strip.indexAt(x + scrollX - strip.leftInsetPx(stripWidth)).takeIf { it >= 0 }?.let { index ->
                animateCandidateCommit(index)
                listener.onSelect(index)
            }
            return
        }
        notice?.let { (_, action) ->
            clearNotice()
            action()
            return
        }
        when {
            toolbar.onLogo(x) -> listener.openFunctions()
            toolbar.onHide(x, width) -> if (toolbar.aiMode) listener.onToolbarKeyboard() else listener.hideKeyboard()
            else -> when (val tool = toolbar.toolAt(x, width)) {
                null -> Unit
                ToolbarTool.RESIZE -> resizing = true
                else -> listener.onToolbar(tool)
            }
        }
    }

    /**
     * 长按候选：弹出它的译词，第一条对着手指；删得掉的候选（用户词、学过的词）末尾再跟一项「删除」，
     * 对应桌面端修饰键 + 数字。没有译文也删不了的候选不弹。
     */
    private fun openTranslations(event: MotionEvent) {
        if (event.x >= stripWidth) return
        val index = strip.indexAt(event.x + scrollX - strip.leftInsetPx(stripWidth))
        val candidate = strip.candidates.getOrNull(index) ?: return
        val senses = if (Settings.learningLanguage(context) == "off") emptyList() else candidate.senses
        if (senses.isEmpty() && !candidate.forgettable && !candidate.structured) return
        popupIndex = index
        repaint()
        Haptics.hold(context)
        val items = senses.map { sense ->
            ChoicePopup.Item(sense.text, listOfNotNull(sense.pos, sense.reading).joinToString(" "), sense.fresh)
        } + if (candidate.forgettable || candidate.structured) listOf(ChoicePopup.Item(context.getString(R.string.candidate_forget), context.getString(R.string.candidate_forget_note))) else emptyList()
        forgetItem = if (candidate.forgettable || candidate.structured) senses.size else -1
        forgetOnly = senses.isEmpty()
        // 只有「删除」时不预选，得滑上去才算，免得长按一松手就删了
        popup.show(items, initial = if (senses.isEmpty()) -1 else 0, fingerScreenX = event.rawX, bottom = 0f)
    }

    /** 气泡开着：横向移动只用来选项，抬手上屏；往下滑进键盘算取消。 */
    private fun onPopupTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE ->
                // 只有「删除」时手指得往上滑进气泡才算选中
                popup.track(event.rawX, cancelled = event.y > height + 24 * density || (forgetOnly && event.y > 0))

            MotionEvent.ACTION_UP -> {
                val index = popupIndex
                val forget = forgetItem
                closePopup()?.let { item ->
                    if (item == forget) listener.onForget(index) else listener.onSelectTranslation(index, item)
                }
            }

            MotionEvent.ACTION_CANCEL -> closePopup()
        }
        return true
    }

    private fun closePopup(): Int? {
        val sense = if (popup.showing) popup.finish() else null
        // 气泡对着的不是第一个候选时，高亮要回到第一个
        val moved = popupIndex > 0
        popupIndex = -1
        if (moved) repaint()
        return sense
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(deferredRepaint)
        removeCallbacks(startNoticeFade)
        removeCallbacks(finishNoticeFade)
        repaintPosted = false
        idleHandler.removeCallbacks(hideIdleCandidates)
        val focused = accessibilityFocusedCandidate
        accessibilityFocusedCandidate = -1
        if (focused >= 0) {
            sendCandidateAccessibilityEvent(focused, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
        }
        val hovered = hoveredAccessibilityCandidate
        hoveredAccessibilityCandidate = -1
        if (hovered >= 0) {
            sendCandidateAccessibilityEvent(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        }
        closePopup()
        strip.pauseAll()
        toolbarInertia.stop()
        neonAnimator?.cancel()
        neonAnimator = null
        selectionFx.clear()
        selectionFx.spotlight.clear()
        lastSelectionFxIndex = -1
        lastSelectionFxFrameAt = 0L
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (windowVisibility == View.VISIBLE) strip.resumeAll()
        updateNeonAnimator()
        if (aiGeneratingStartedAt != 0L) invalidate()
        // 候选可能在 View 尚未 attach 时已到达；之前的 postOnAnimation 会被丢弃，必须补一次布局请求。
        if (!strip.isEmpty) scheduleRepaint()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE && isAttachedToWindow) {
            strip.resumeAll()
            updateNeonAnimator()
        } else {
            strip.pauseAll()
            updateNeonAnimator()
        }
    }

    // 内容绘制从左内边距开始，因此最大滚动量也要补偿这段内边距。
    private fun maxScroll(): Int =
        (strip.contentWidth + strip.leftInsetPx(stripWidth) - stripWidth).toInt().coerceAtLeast(0)

    private companion object {
        const val NOTICE_MS = 5000L
        const val MAX_LAYOUT_RETRIES = 60
        const val FIRST_CANDIDATE_PULSE_PERIOD_MS = 620L
        // 边缘流影单独使用 2.5 倍周期：速度降为原来的 40%，呼吸节奏不变。
        const val EDGE_FLOW_PERIOD_MS = 1550L

    }
}
