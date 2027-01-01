package app.qingjian.inputmethod.candidates

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.RectF
import android.text.TextUtils
import kotlin.math.roundToInt
import android.text.TextPaint
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.core.Native
import app.qingjian.inputmethod.core.AppLog
import app.qingjian.inputmethod.core.frame.Candidate
import app.qingjian.inputmethod.core.strip.StripHit
import app.qingjian.inputmethod.core.strip.StripImage
import app.qingjian.inputmethod.panel.base.PanelIcons

/**
 * 候选条的原生绘制层：Rust 只提供布局快照与命中矩形，文字、拼音、释义和标记由 Android Canvas 绘制。
 * 拼音行钉在视口上，候选行随横向滚动；Emoji、云候选补充项和通讯录标记沿用统一样式与命中体系。
 */
class CandidateStrip(
    context: Context,
    animationCallback: Drawable.Callback,
    private val density: Float, private val barHeight: Float, textScale: Float, markColor: Int, fontWeight: Settings.FontWeight = Settings.FontWeight.NORMAL, private var transparentBackground: Boolean = false, private val glassTint: Int = markColor, candidateTextColor: Int = markColor, styleConfig: CandidateTextStyleEngine.Config = CandidateTextStyleEngine.Config.defaults(candidateTextColor, fontWeight),
    private val fallbackBackgroundColor: Int = markColor,
    private val scaledDensity: Float = density,
    /** 候选文字入场效果：0–7 为既有动画，8 模糊渐变、9 逐字翻转、10 共享元素过渡。 */
    private var entryEffect: Int = 0,
    private val compactInsets: Boolean = false) {
    private val emojiAnimations = NotoEmojiAnimations(context, animationCallback)
    /** 学习语言设为 off 时，正文、释义 hit、选中框和长按释义入口统一关闭。 */
    private val showGloss = Settings.learningLanguage(context) != "off"
    private fun glossesOf(candidate: Candidate) = if (showGloss) candidate.senses else emptyList()
    private val themeCandidateTextColor = candidateTextColor
    // Mutable: the user can change the custom color while this CandidateStrip stays alive.
    private var customTextColor = styleConfig.firstCandidate.color.takeIf { it != themeCandidateTextColor }
    val textStyles = CandidateTextStyleEngine(
        density, 20f * scaledDensity * textScale, candidateTextColor, fontWeight, styleConfig,
        preeditBaseTextSize = 16f * scaledDensity,
    )
    /** 更新字号、字重与特效配置；不替换候选帧、滚动状态或动画状态。 */
    fun updateTextStyle(textScale: Float, fontWeight: Settings.FontWeight, styleConfig: CandidateTextStyleEngine.Config, nextEntryEffect: Int) {
        val previousEffect = entryEffect
        entryEffect = nextEntryEffect.let { if (it == 7) 5 else it.coerceIn(0, 14) }
        // Apply the selected transition immediately; waiting for the next candidate frame left the animator on its previous effect.
        entryAnimator.setEffect(entryEffect)
        glyphMotion.style = when (entryEffect) { 12 -> CandidateGlyphMotion.Style.CRISP; 13 -> CandidateGlyphMotion.Style.BOUNCY; 14 -> CandidateGlyphMotion.Style.FLUID; else -> CandidateGlyphMotion.Style.CRISP }
        glyphMotion.timeScale = if (entryEffect in 12..14) 1f else glyphMotion.timeScale
        if (previousEffect in 0..6 && entryEffect !in 0..6) candidateAnimator.clear()
        // 8–14 共用入场 animator，但每个效果有不同绘制语义；切换时连同旧候选基线一起清除，
        // 防止旧 track / previousText 被新效果拿来继续翻牌或形变。
        val previousUsesEntryAnimator = previousEffect in 8..14
        val nextUsesEntryAnimator = entryEffect in 8..14
        if (previousEffect != entryEffect && (previousUsesEntryAnimator || nextUsesEntryAnimator)) {
            entryAnimator.clear()
        }
        if (entryEffect in 0..11) {
            textFadeActive = false
            textStyles.setTransitionAlpha(255)
        }
        customTextColor = styleConfig.firstCandidate.color.takeIf { it != themeCandidateTextColor }
        textStyles.updateConfig(styleConfig, 20f * scaledDensity * textScale, fontWeight)
        // updateConfig reapplies the previous adaptive override; immediately replace it with
        // the newly selected custom color (or clear it when the user returns to theme color).
        textStyles.setAdaptiveTextColor(customTextColor)
        candidateText.color = customTextColor ?: styleConfig.firstCandidate.color
        candidateText.textSize = 20f * scaledDensity * textScale
        candidateText.typeface = fontWeight.typeface
        candidateText.isFakeBoldText = fontWeight.weight >= 600
    }

    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).also { it.color = markColor }
    private val glossColor = markColor
    private val fill = Paint()
    private val leftFadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
    }
    // Reuse edge fade shaders; only update their local transform as the viewport scrolls.
    private val leftFadeShader = android.graphics.LinearGradient(
        0f, 0f, 1f, 0f, intArrayOf(0x00000000, 0xFF000000.toInt()),
        floatArrayOf(0f, 1f), android.graphics.Shader.TileMode.CLAMP,
    )
    private val rightFadeShader = android.graphics.LinearGradient(
        0f, 0f, 1f, 0f, intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt(), 0x00000000),
        floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP,
    )
    private val fadeShaderMatrix = android.graphics.Matrix()
    /** 正常候选文字由 Android 原生字体重新绘制；字号、字重与键盘文字设置保持一致。 */
    private val candidateText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = candidateTextColor
        textSize = 20f * scaledDensity * textScale
        textAlign = Paint.Align.CENTER
        typeface = fontWeight.typeface
        isFakeBoldText = fontWeight.weight >= 600
        isSubpixelText = true
    }
    private val extraFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = markColor and 0x18FFFFFF }
    private val fallbackRects = ArrayList<RectF>()
    /** 回退布局矩形对应的原始候选下标；过滤后不能再把矩形序号当作候选序号。 */
    private val fallbackCandidateIndices = ArrayList<Int>()
    /** 当前候选快照的回退布局动画只初始化一次，真实 Rust 布局抵达后仅重定目标。 */
    private var fallbackAnimationsPrepared = false
    private val caretPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = markColor
        strokeWidth = 1.6f * density
        strokeCap = Paint.Cap.ROUND
    }

    private var preedit = ""
    /** 密码框专用明文回显：绕过 Rust 拼音格宽度与候选文字等比缩放。 */
    private var passwordEcho = false
    private var image: StripImage? = null
    /** 新布局异步抵达前暂存旧候选帧，避免候选组切换时出现一帧空白。 */
    private var transitionOldImage: StripImage? = null
    private var transitionOldCandidates: List<Candidate> = emptyList()
    private var lastAcceptedFrameId = -1L
    private var awaitingCandidateFrame = false

    /** 当前一帧的候选，长按气泡要它们的译文。 */
    var candidates: List<Candidate> = emptyList()
        private set

    /** 当前候选快照中同文本候选的出现序号；避免动画绘制时重复扫描前缀列表。 */
    private var candidateTextOccurrences = IntArray(0)

    private fun rebuildCandidateTextOccurrences(items: List<Candidate>) {
        val seen = HashMap<String, Int>(items.size)
        candidateTextOccurrences = IntArray(items.size) { index ->
            val text = items[index].text
            val occurrence = seen[text] ?: 0
            seen[text] = occurrence + 1
            occurrence
        }
    }

    private fun candidateTextOccurrence(index: Int): Int =
        if (index >= 0 && index < candidateTextOccurrences.size) candidateTextOccurrences[index] else 0

    val isEmpty: Boolean get() = preedit.isEmpty() && candidates.isEmpty()

    /** 当前帧是否处于拼音预编辑；供异常布局诊断记录。 */
    val pinyinMode: Boolean get() = preedit.isNotEmpty()

    val preeditLength: Int get() = preedit.length

    /** 只输出几何和状态，不记录候选原文；用于复现拼音增删时的选中框错位。 */
    fun diagnosticGeometry(index: Int, maxTextWidth: Float): String {
        val frame = image ?: return "frame=null preeditLen=${preedit.length} candidates=${candidates.size}"
        val shift = if (frame.candidatesTop == 0) ((barHeight - frame.height) / 2f).coerceAtLeast(0f) else 0f
        val rawWord = frame.wordRect(index)
        val drawnWord = rawWord?.let { RectF(it).apply { offset(0f, shift) } }
        val virtualWord = wordRect(index)
        val glossRects = (if (showGloss) frame.hits.asSequence() else emptySequence())
            .filter { it.candidate == index && it.sense != null }
            .map { hit ->
                RectF(hit.rect).apply {
                    if (frame.candidatesTop == 0) offset(0f, shift)
                    val wordBottom = virtualWord?.bottom ?: top
                    top = maxOf(top - 2.5f * density, wordBottom + density)
                    if (bottom <= top) {
                        bottom = top + (textStyles.paint(CandidateTextStyleEngine.Role.GLOSS).fontMetrics.run { descent - ascent })
                    }
                }.toShortString()
            }.joinToString("|")
        val effect = candidateEffectRect(index, maxTextWidth)
        return "frame=${frame.frameId} size=${frame.width}x${frame.height} barH=$barHeight top=${frame.candidatesTop} shift=$shift " +
            "rawWord=${rawWord?.toShortString() ?: "null"} drawnWord=${drawnWord?.toShortString() ?: "null"} " +
            "virtualWord=${virtualWord?.toShortString() ?: "null"} effect=${effect?.toShortString() ?: "null"} " +
            "glossRects=${glossRects.ifEmpty { "none" }} preeditLen=${preedit.length} edges=${frame.preeditEdges.size} " +
            "pinyinY=${frame.preeditTop}..${frame.preeditBottom} pinyinX=${frame.preeditEdges.firstOrNull()}..${frame.preeditEdges.lastOrNull()}"
    }

    /** 释义是否已加载出可绘制文本，和候选是否预留释义行分开记录。 */
    fun hasGloss(index: Int): Boolean = candidates.getOrNull(index)?.let { glossesOf(it).any { sense -> sense.text.isNotBlank() || !sense.pos.isNullOrBlank() } } == true
    fun glossLoaded(index: Int): Boolean = candidates.getOrNull(index)?.let { glossesOf(it).isNotEmpty() } == true

    /** 首个可显示候选的原始下标；布局过滤后不能默认选原始下标 0。 */
    val firstDisplayableCandidateIndex: Int
        get() = candidates.indices.firstOrNull { candidates[it].structured && isDisplayableCandidate(candidates[it]) }
            ?: candidates.indices.firstOrNull { isDisplayableCandidate(candidates[it]) }
            ?: -1

    val hasDisplayableLocalCandidate: Boolean
        get() = candidates.indices.any { !candidates[it].cloud && isDisplayableCandidate(candidates[it]) }

    /** 候选栏当前帧中可见候选的原始下标，供空格滑动和上层选择共用。 */
    val selectableCandidateIndices: List<Int>
        get() = candidates.indices.filter { isDisplayableCandidate(candidates[it]) }

    fun isCandidateDisplayable(index: Int): Boolean =
        candidates.getOrNull(index)?.let(::isDisplayableCandidate) == true

    /** 主题底色；还没画过为透明。 */
    val background: Int get() = image?.background ?: 0

    /** 拼音行与候选行的分界（布局快照像素）。 */
    val candidatesTop: Int get() = image?.candidatesTop ?: 0

    /** 当前 Rust 几何快照编号；-1 表示尚未收到可用布局帧。 */
    val layoutFrameId: Long get() = image?.frameId ?: -1L

    /** 布局内容宽（像素），比视口宽时可以横向滚动。 */
    val contentWidth: Float
        get() {
            val frame = image ?: return fallbackWidth()
            if (extraCandidates().isEmpty()) return frame.width.toFloat()
            return frame.width + EXTRA_START_GAP_DP * density + extraTotalWidth()
        }

    fun setAdaptiveTextColor(color: Int?) {
        // 用户手动指定的文字颜色优先于视频/光效背景的自动黑白对比色。
        val effectiveColor = customTextColor ?: color
        textStyles.setAdaptiveTextColor(effectiveColor)
    }

    private var textFadeStartedAt = 0L
    private val pinyinHintFader = PinyinHintFader(
        dp = { value -> value * density },
        invalidate = { (animationCallback as? android.view.View)?.postInvalidateOnAnimation() },
    )
    private data class SpringGlossVisual(val text: String, val rect: RectF)
    private data class SpringCandidateVisual(
        val candidate: Candidate,
        val rect: RectF,
        val glosses: List<SpringGlossVisual>,
        val role: CandidateTextStyleEngine.Role,
    )
    private var pinyinLastX = 0f
    private var pinyinLastBaseline = 0f
    private var pinyinLastPositionValid = false
    /** 每个布局帧只记录一次候选绘制诊断；仅输出长度/哈希/几何，不输出用户候选原文。 */
    private var lastCandidateDrawDiagnosticFrame = Long.MIN_VALUE
    data class SelectionVisualTransform(val centerX: Float, val offsetY: Float, val scale: Float)

    /** 当前候选的选中框同步使用弹簧位移/缩放；仅供绘制，不参与命中区域。 */
    fun springSelectionTransform(index: Int): SelectionVisualTransform? {
        if (entryEffect !in 0..6) return null
        val candidate = candidates.getOrNull(index) ?: return null
        val occurrence = candidateTextOccurrence(index)
        val transform = candidateAnimator.transform(candidate.text, occurrence) ?: return null
        return SelectionVisualTransform(transform.centerX, transform.offsetY, transform.scale)
    }

    /**
     * 将选中框映射到当前文字入场动画的真实视觉位置。
     * 弹簧和入场转场动画共用文字绘制的变换，选中框同步跟随。
     */
    fun selectionVisualRect(index: Int, source: RectF, now: Long = android.os.SystemClock.uptimeMillis()): RectF? {
        val candidate = candidates.getOrNull(index) ?: return null
        val result = RectF(source)
        when (entryEffect) {
            in 0..6 -> {
                val anchor = springSelectionAnchorRect(index) ?: return null
                val transform = springSelectionTransform(index) ?: return null
                val scale = transform.scale.coerceIn(0.5f, 1.15f)
                result.set(
                    transform.centerX + (source.left - anchor.centerX()) * scale,
                    anchor.centerY() + transform.offsetY + (source.top - anchor.centerY()) * scale,
                    transform.centerX + (source.right - anchor.centerX()) * scale,
                    anchor.centerY() + transform.offsetY + (source.bottom - anchor.centerY()) * scale,
                )
            }
            10 -> {
                val anchor = springSelectionAnchorRect(index) ?: return null
                val moving = entryAnimator.visualRect(index, now) ?: return null
                val scaleX = (moving.width() / anchor.width().coerceAtLeast(1f)).coerceIn(0.5f, 2f)
                val scaleY = (moving.height() / anchor.height().coerceAtLeast(1f)).coerceIn(0.5f, 2f)
                result.set(
                    moving.centerX() + (source.left - anchor.centerX()) * scaleX,
                    moving.centerY() + (source.top - anchor.centerY()) * scaleY,
                    moving.centerX() + (source.right - anchor.centerX()) * scaleX,
                    moving.centerY() + (source.bottom - anchor.centerY()) * scaleY,
                )
            }
            in 12..14 -> {
                // 以布局选中框 source 为基准，只叠加逐字动画相对静止位的位移/缩放。
                val word = wordRect(index) ?: return null
                val role = if (index == 0) CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                    else CandidateTextStyleEngine.Role.CANDIDATE
                val paint = textStyles.paint(role)
                val fm = paint.fontMetrics
                val baseline = word.centerY() - (fm.ascent + fm.descent) / 2f
                val rest = glyphMotion.restWordRect(index, baseline) ?: return null
                val moving = glyphMotion.visualWordRect(index, baseline) ?: return null
                if (rest.width() < 1f || rest.height() < 1f) return null
                val dx = moving.centerX() - rest.centerX()
                val dy = moving.centerY() - rest.centerY()
                val scaleX = (moving.width() / rest.width()).coerceIn(0.75f, 1.35f)
                val scaleY = (moving.height() / rest.height()).coerceIn(0.75f, 1.35f)
                result.set(source)
                result.offset(dx, dy)
                if (scaleX != 1f || scaleY != 1f) {
                    val cx = result.centerX()
                    val cy = result.centerY()
                    val w = result.width() * scaleX
                    val h = result.height() * scaleY
                    result.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
                }
            }
            else -> return null
        }
        return result
    }

    private val candidateAnimator = CandidateAnimator(density)
    private val entryAnimator = CandidateEntryTransitionAnimator(density)
    private val glyphMotion = CandidateGlyphMotion(density)

    // 构造时立即同步两套动画器，避免首帧候选到来前 glyphMotion 仍停留在 CRISP 默认值。
    init {
        entryAnimator.setEffect(entryEffect)
        glyphMotion.style = when (entryEffect) {
            12 -> CandidateGlyphMotion.Style.CRISP
            13 -> CandidateGlyphMotion.Style.BOUNCY
            14 -> CandidateGlyphMotion.Style.FLUID
            else -> CandidateGlyphMotion.Style.CRISP
        }
    }

    /** 只从已通过候选快照校验的布局帧提取视觉数据；绝不改动 Rust 命中矩形。 */
    private fun springTargets(frame: StripImage): List<CandidateAnimator.Target> {
        val shift = if (frame.candidatesTop == 0) ((barHeight - frame.height) / 2).coerceAtLeast(0f) else 0f
        val glossByCandidate = HashMap<Int, MutableList<SpringGlossVisual>>()
        // 保持首次出现顺序；一次扫描完成分组，避免 filter 临时列表、Pair 键和 groupBy 二次遍历。
        val hitsByCandidateSense = java.util.LinkedHashMap<Long, MutableList<StripHit>>()
        if (showGloss) {
            for (hit in frame.hits) {
                val senseIndex = hit.sense ?: continue
                val key = (hit.candidate.toLong() shl 32) or (senseIndex.toLong() and 0xFFFFFFFFL)
                var groupedHits = hitsByCandidateSense[key]
                if (groupedHits == null) {
                    groupedHits = ArrayList()
                    hitsByCandidateSense[key] = groupedHits
                }
                groupedHits.add(hit)
            }
        }
        hitsByCandidateSense.forEach { (key, hits) ->
                val candidateIndex = (key ushr 32).toInt()
                val senseIndex = key.toInt()
                val sense = candidates.getOrNull(candidateIndex)?.let { glossesOf(it).getOrNull(senseIndex) } ?: return@forEach
                val pos = sense.pos?.trim().orEmpty()
                val gloss = sense.text.trim()
                if (pos.isEmpty() && gloss.isEmpty()) return@forEach
                val segments = if (hits.size == 1) {
                    listOf(listOf(pos, gloss).filter { it.isNotEmpty() }.joinToString("  "))
                } else {
                    listOfNotNull(pos.takeIf { it.isNotEmpty() }?.plus(" "), gloss.takeIf { it.isNotEmpty() })
                }
                hits.forEachIndexed { segmentIndex, hit ->
                    val segment = segments.getOrNull(segmentIndex) ?: return@forEachIndexed
                    val glossRect = RectF(hit.rect).apply {
                        if (frame.candidatesTop == 0) offset(0f, shift)
                        val wordBottom = wordRect(candidateIndex)?.bottom ?: top
                        top = maxOf(top - 2.5f * density, wordBottom + density)
                        if (bottom <= top) {
                            bottom = top + (textStyles.paint(CandidateTextStyleEngine.Role.GLOSS).fontMetrics.run { descent - ascent })
                        }
                    }
                    glossByCandidate.getOrPut(candidateIndex) { ArrayList() }.add(SpringGlossVisual(segment, glossRect))
                }
            }
        val extraIndices = extraCandidates()
        val extraCellRects = extraRects()
        return candidates.mapIndexedNotNull { index, candidate ->
            val rawWord = frame.wordRect(index)
            val extraPosition = if (rawWord == null) extraIndices.indexOf(index) else -1
            val extraCell = if (extraPosition >= 0) extraCellRects.getOrNull(extraPosition) else null
            if (rawWord == null && extraCell == null) return@mapIndexedNotNull null
            val rect = if (rawWord != null) {
                wordRect(index) ?: return@mapIndexedNotNull null
            } else {
                val cell = extraCell!!
                val hasGloss = glossesOf(candidate).firstOrNull() != null
                val wordBottom = if (hasGloss) cell.top + cell.height() * 0.62f else cell.bottom
                RectF(cell.left, cell.top, cell.right, wordBottom)
            }
            val role = when {
                frame.emoji.contains(index) -> CandidateTextStyleEngine.Role.EMOJI
                index == 0 -> CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                else -> CandidateTextStyleEngine.Role.CANDIDATE
            }
            val glosses = glossByCandidate[index].orEmpty().toMutableList()
            if (rawWord == null && extraCell != null) {
                glossesOf(candidate).firstOrNull()?.let { sense ->
                    val gloss = listOf(sense.pos?.trim().orEmpty(), sense.text.trim())
                        .filter { it.isNotEmpty() }.joinToString(" ")
                    if (gloss.isNotEmpty()) {
                        glosses += SpringGlossVisual(
                            gloss,
                            RectF(extraCell.left, rect.bottom, extraCell.right, extraCell.bottom),
                        )
                    }
                }
            }
            val visual = SpringCandidateVisual(candidate, rect, glosses, role)
            CandidateAnimator.Target(candidate.text, rect.centerX(), visual)
        }
    }

    private fun applySpringTransform(canvas: Canvas, anchor: RectF, transform: CandidateAnimator.Transform) {
        canvas.translate(transform.centerX - anchor.centerX(), transform.offsetY)
        if (transform.scale != 1f) canvas.scale(transform.scale, transform.scale, anchor.centerX(), anchor.centerY())
    }

    /** 离场项使用其旧帧候选、正文矩形和释义矩形绘制，和正文共享同一弹簧变换。 */
    private fun drawSpringExiting(canvas: Canvas, scrollX: Int, viewWidth: Int) {
        candidateAnimator.exitingTransforms().forEach { transform ->
            val visual = transform.payload as? SpringCandidateVisual ?: return@forEach
            if (visual.rect.right < scrollX || visual.rect.left > scrollX + viewWidth) return@forEach
            val save = canvas.save()
            applySpringTransform(canvas, visual.rect, transform)
            val alpha = (transform.alpha * 255f).roundToInt().coerceIn(0, 255)
            textStyles.drawReplacing(canvas, visual.candidate.text, visual.rect, visual.role,
                eraseUnderlay = false, alphaMultiplier = alpha,
                maxTextWidth = null)
            visual.glosses.forEach { gloss ->
                textStyles.drawReplacing(canvas, gloss.text, gloss.rect, CandidateTextStyleEngine.Role.GLOSS,
                    eraseUnderlay = false, alphaMultiplier = alpha)
            }
            canvas.restoreToCount(save)
        }
    }

    private var textFadeActive = false
    private var animateCandidateDiff = true
    private var revealDurationMs = TEXT_FADE_DURATION_MS
    private var revealStaggerMs = CANDIDATE_REVEAL_STAGGER_MS
    private var lastCandidateChangeAt = 0L

    /** 原地淡变已移除；候选布局更新时由新帧校验保护命中区域。 */
    val isEntryTransitionActive: Boolean
        get() = when (entryEffect) { in 0..6 -> candidateAnimator.isRunning(); in 12..14 -> glyphMotion.isRunning(); in 8..11 -> entryAnimator.isRunning(); else -> false }

    fun onCandidatesChanged() = emojiAnimations.onCandidatesChanged()

    /** 候选被点选时记录它的出现序号，供弹簧差异过渡绘制“送出”残影。 */
    fun markCandidatePicked(index: Int) {
        if (entryEffect !in 0..6) return
        val candidate = candidates.getOrNull(index) ?: return
        val occurrence = candidateTextOccurrence(index)
        candidateAnimator.markPicked(candidate.text, occurrence)
    }
    fun isEmojiCandidate(index: Int): Boolean {
        if (image?.emoji?.contains(index) == true) return true
        val text = candidates.getOrNull(index)?.text ?: return false
        return text.codePoints().anyMatch { codePoint ->
            codePoint in 0x1F000..0x1FAFF ||
                codePoint in 0x2600..0x27BF ||
                codePoint in 0x2300..0x23FF ||
                codePoint in 0x2B00..0x2BFF
        }
    }
    fun resumeEmojiForLongPress(index: Int) {
        val text = candidates.getOrNull(index)?.text ?: return
        emojiAnimations.resumeForLongPress(text)
    }

    /** 仅当该候选确实有本地 Noto 动画时才导出；不支持的 Emoji 交给普通文本路径。 */
    fun exportAnimatedEmoji(index: Int, output: java.io.File): Boolean {
        val text = candidates.getOrNull(index)?.text ?: return false
        if (!isEmojiCandidate(index)) return false
        return emojiAnimations.exportGif(text, output)
    }
    // 结束长按预览；普通点击抬手也会经过此回调，不能重置输入防抖或生命周期状态。
    fun pauseEmojiAfterLongPress() = emojiAnimations.finishLongPressPreview()
    fun pauseAll() = emojiAnimations.pauseAll()
    fun resumeAll() = emojiAnimations.resumeAll()

    fun show(preedit: String, candidates: List<Candidate>, animateReveal: Boolean = true, passwordEcho: Boolean = false) {
        this.passwordEcho = passwordEcho
        val changed = this.preedit != preedit || this.candidates != candidates
        // 每次从空输入进入新一轮拼写时重置文字入场动画的候选基线。否则 animator 会把上一轮
        // 已经展示过的同槽位/同文本候选当成静态旧项，后续即使重新出现也不再播放 BOUNCY 等入场效果。
        if (this.preedit.isEmpty() && preedit.isNotEmpty() && entryEffect in 8..14) {
            // A new composing session is a new glyph entrance, not a continuation of the
            // previous session's settled glyph cache.
            entryAnimator.clear()
            if (entryEffect in 12..14) glyphMotion.clear()
        }
        // 同一拼音串下切换候选组时，即使选择了「无效果」，也保留轻柔渐入，避免整组字词闪现。
        val samePreeditCandidateSwap = this.preedit == preedit && this.candidates != candidates

        if (changed) {
            fallbackAnimationsPrepared = false
            // 保存旧候选及其旧布局，仅在等待新布局的短暂窗口绘制；不把旧矩形用于新候选命中。
            if (image != null && this.candidates.isNotEmpty()) {
                transitionOldImage = image
                transitionOldCandidates = this.candidates
            }
            if (candidates.isEmpty()) {
                transitionOldImage = null
                transitionOldCandidates = emptyList()
            }
            // 新候选不能复用上一帧的矩形处理触摸；旧帧仅作为视觉过渡快照保留。
            image = null
            awaitingCandidateFrame = true
            cachedExtraCandidates = null
            cachedExtraCandidatePositions = null
            cachedExtraWidths = null
            cachedExtraLayout = null
        }
        if (this.preedit != preedit) pinyinHintFader.set(preedit)
        this.preedit = preedit
        this.candidates = candidates
        if (changed) rebuildCandidateTextOccurrences(candidates)
        if (changed && entryEffect in 0..6) {
            // 无拼音的连续联想也必须触发候选差异动画，不能依赖上游 animateReveal 标志。
            val animateThisChange = animateReveal || (preedit.isEmpty() && candidates.isNotEmpty())
            animateCandidateDiff = animateThisChange
            if (animateThisChange && (preedit.isNotEmpty() || candidates.isNotEmpty())) {
                candidateAnimator.prepareForCandidateChange(candidates.map { it.text })
            } else {
                candidateAnimator.clear()
            }
        }
        if (changed && entryEffect in 8..14 && candidates.isEmpty()) {
            entryAnimator.clear()
            glyphMotion.clear()
        }
        if (changed) {
            // 只记录形似输入残片的候选（字母混数字/分隔符），用于定位脏候选来源；
            // 不记录普通中文句子，避免日志收集大量用户输入内容。
            candidates.forEachIndexed { index, candidate ->
                val value = candidate.text
                if (!isDisplayableCandidate(candidate)) {
                    val cps = value.codePoints().toArray().joinToString("-") { it.toString(16) }
                    AppLog.warn("[QJ_CANDIDATE_DIAG] filtered malformed candidate preedit=$preedit index=$index text=$value codepoints=$cps cloud=${candidate.cloud}")
                }
            }
        }
        cachedExtraCandidates = null
        cachedExtraCandidatePositions = null
        cachedExtraWidths = null
        cachedExtraLayout = null
        if (entryEffect in 0..6 || entryEffect in 8..14) {
            // 0–6 由候选差异弹簧负责；8–11 各自的文字效果负责，避免两套透明度/缩放叠加。
            textFadeActive = false
            textStyles.setTransitionAlpha(255)
        } else if (animateReveal && changed && (entryEffect != 5 || samePreeditCandidateSwap) && (preedit.isNotEmpty() || candidates.isNotEmpty())) {
            val now = android.os.SystemClock.uptimeMillis()
            val interval = if (lastCandidateChangeAt == 0L) Long.MAX_VALUE else now - lastCandidateChangeAt
            val rapidTyping = interval in 0L..180L
            revealDurationMs = if (rapidTyping) 105L else 170L
            revealStaggerMs = if (rapidTyping) 7L else 22L
            lastCandidateChangeAt = now
            textFadeStartedAt = now
            textFadeActive = true
        } else if (!animateReveal || entryEffect == 5) {
            // AI 重排只调整既有候选顺序，不再重播第二轮逐字淡入，避免用户感觉候选刷新两遍。
            textFadeActive = false
            textStyles.setTransitionAlpha(255)
        }
    }

    /** 每个候选按自己的起始时间渐入；滚动时仍使用同一时间轴，避免动画跳帧。 */
    private fun candidateRevealProgress(index: Int): Float {
        if (!textFadeActive) return 1f
        val elapsed = android.os.SystemClock.uptimeMillis() - textFadeStartedAt
        val staggeredElapsed = elapsed - index.coerceAtLeast(0) * revealStaggerMs
        if (staggeredElapsed <= 0L) return 0f
        val fraction = (staggeredElapsed.toFloat() / revealDurationMs).coerceIn(0f, 1f)
        return 1f - (1f - fraction) * (1f - fraction) * (1f - fraction)
    }

    private fun candidateRevealAlpha(index: Int): Int {
        if (entryEffect in 6..11) return 255
        val progress = candidateRevealProgress(index)
        return (progress * 255f).roundToInt().coerceIn(0, 255)
    }

    /** 候选从右侧轻微位移并渐入，最终精确落回原布局位置。 */
    private fun candidateRevealOffset(index: Int): Float {
        val distance = (1f - candidateRevealProgress(index)) * CANDIDATE_REVEAL_OFFSET_DP * density
        return when (entryEffect.coerceIn(0, 7)) {
            0 -> distance
            3 -> -distance
            else -> 0f
        }
    }

    /** 将候选字、释义和补充候选统一应用同一入场变换，避免动画只作用于文字的一部分。 */
    private fun applyCandidateReveal(canvas: Canvas, index: Int, rect: RectF) {
        val progress = candidateRevealProgress(index)
        val remaining = 1f - progress
        val dx = when (entryEffect.coerceIn(0, 5)) {
            0 -> CANDIDATE_REVEAL_OFFSET_DP * density * remaining
            3 -> -CANDIDATE_REVEAL_OFFSET_DP * density * remaining
            else -> 0f
        }
        val dy = when (entryEffect.coerceIn(0, 5)) {
            1 -> -10f * density * remaining
            4 -> -4f * density * remaining
            else -> 0f
        }
        val scale = when (entryEffect.coerceIn(0, 5)) {
            2 -> 0.78f + 0.22f * progress
            4 -> 0.88f + 0.12f * progress
            else -> 1f
        }
        canvas.translate(dx, dy)
        if (scale != 1f) canvas.scale(scale, scale, rect.centerX(), rect.centerY())
    }

    /** 供外层 View 检查普通候选入场动画是否仍在运行；不再包含原地淡变状态机。 */
    fun advanceTextFade(): Boolean {
        if (entryEffect in 0..6) return candidateAnimator.advance()
        if (entryEffect in 12..14) return glyphMotion.isRunning()
        if (entryEffect in 8..11) return entryAnimator.advance()
        if (!textFadeActive) return false
        val elapsed = android.os.SystemClock.uptimeMillis() - textFadeStartedAt
        val staggerEnd = (candidates.size.coerceAtLeast(1) - 1) * revealStaggerMs
        if (elapsed >= revealDurationMs + staggerEnd) {
            textFadeActive = false
            textStyles.setTransitionAlpha(255)
            return false
        }
        textStyles.setTransitionAlpha(255)
        return true
    }

    /** Replace the current layout snapshot and reject stale asynchronous frames. */
    /** 与 Rust strip::displayable_candidate 保持完全一致，所有布局路径共用此准入规则。 */
    private val INVISIBLE_FORMAT_CODEPOINTS = setOf(
        0x00AD, 0x034F, 0x061C, 0x180E,
        0x200B, 0x200E, 0x200F,
        0x202A, 0x202B, 0x202C, 0x202D, 0x202E,
        0x2060, 0x2061, 0x2062, 0x2063, 0x2064, 0x2065,
        0x2066, 0x2067, 0x2068, 0x2069, 0x206A, 0x206B, 0x206C, 0x206D, 0x206E, 0x206F,
        0xFEFF, 0xFFF9, 0xFFFA, 0xFFFB,
    )

    private fun isDisplayableCandidate(candidate: Candidate): Boolean {
        val value = candidate.text.trim()
        if (value.isEmpty() || value.codePoints().anyMatch { codePoint ->
                Character.isISOControl(codePoint) || codePoint in INVISIBLE_FORMAT_CODEPOINTS
            }
        ) return false
        // 结构化词条允许混合大小写/数字/分隔符，但不能携带零宽空格、方向控制符等隐形占位字符。
        if (candidate.structured) return true
        if (value.startsWith(':')) return false
        var digits = 0
        while (digits < value.length && value[digits] in '0'..'9') digits++
        if (digits > 0 && digits < value.length && value[digits] == ':' &&
            value.getOrNull(digits + 1)?.let { it in 'A'..'Z' || it in 'a'..'z' } == true
        ) return false

        // 与 Rust strip::displayable_candidate 保持一致，避免异常云候选进入 Android 补充布局。
        val hasAsciiLetter = value.any { it in 'A'..'Z' || it in 'a'..'z' }
        val hasAsciiDigit = value.any { it in '0'..'9' }
        val hasSeparator = value.any { it == ':' || it == '.' || it == '_' || it == '-' }
        val trailingFragment = value.endsWith(':') || value.endsWith("...") || value.endsWith('…')
        var embeddedDigitRun = false
        var cursor = 0
        while (cursor < value.length) {
            if (value[cursor] in '0'..'9') {
                val start = cursor
                while (cursor < value.length && value[cursor] in '0'..'9') cursor++
                if (cursor - start >= 3 && value.substring(0, start).any { it in 'A'..'Z' || it in 'a'..'z' } &&
                    value.substring(cursor).any { it in 'A'..'Z' || it in 'a'..'z' }) {
                    embeddedDigitRun = true
                    break
                }
            } else cursor++
        }
        return !(hasAsciiLetter && ((hasAsciiDigit && hasSeparator) || trailingFragment || embeddedDigitRun))
    }

    /** 返回 false 表示当前候选快照尚未取得匹配布局；调用方应在后续动画帧有限重试。 */
    fun paint(image: StripImage?): Boolean {
        if (image != null && image.frameId < lastAcceptedFrameId) return false
        if (image == null) {
            this.image = null
            return isEmpty
        }
        if (image.width <= 0 || image.height <= 0) {
            this.image = null
            return false
        }
        // frame_id 只表示 Rust 内部先后；候选帧与布局异步抵达时，还必须确认内容本身相同。
        if (image.preedit != preedit) {
            AppLog.warn("[QJ_CANDIDATE_DIAG] layout_rejected reason=preedit frame=${image.frameId} expected=$preedit actual=${image.preedit}")
            return false
        }
        // 单次遍历构造布局协议需要的本地文本快照，避免 filterNot + map 连续创建两个临时列表。
        val currentTexts = ArrayList<String>(candidates.size)
        for (candidate in candidates) {
            if (!candidate.structured && !candidate.fullText) currentTexts.add(candidate.text)
        }
        if (image.candidateTexts != currentTexts) {
            // 只记录哈希与位置，不输出候选原文；用于区分同数量下的内容变化与顺序变化。
            val firstDiff = (0 until minOf(currentTexts.size, image.candidateTexts.size))
                .firstOrNull { currentTexts[it] != image.candidateTexts[it] }
            val expectedHash = currentTexts.hashCode().toUInt().toString(16)
            val actualHash = image.candidateTexts.hashCode().toUInt().toString(16)
            val expectedAt = firstDiff?.let { currentTexts[it].hashCode().toUInt().toString(16) } ?: "-"
            val actualAt = firstDiff?.let { image.candidateTexts[it].hashCode().toUInt().toString(16) } ?: "-"
            val structuredCount = candidates.count { it.structured }
            val cloudCount = candidates.count { it.cloud }
            AppLog.warn(
                "[QJ_CANDIDATE_DIAG] layout_rejected reason=text_snapshot frame=${image.frameId} " +
                    "expectedCount=${currentTexts.size} actualCount=${image.candidateTexts.size} " +
                    "expectedHash=$expectedHash actualHash=$actualHash firstDiff=${firstDiff ?: -1} " +
                    "expectedItemHash=$expectedAt actualItemHash=$actualAt " +
                    "structuredCount=$structuredCount cloudCount=$cloudCount"
            )
            return false
        }
        val expectedLocalCandidates = candidates.indices.filter {
            !candidates[it].cloud && !candidates[it].structured && !candidates[it].fullText && isDisplayableCandidate(candidates[it])
        }
        if (image.candidateIndices != expectedLocalCandidates) {
            val filtered = candidates.indices.filter { !isDisplayableCandidate(candidates[it]) }
                .joinToString("|") { index -> "$index:${candidates[index].text}" }
            AppLog.error("[QJ_CANDIDATE_DIAG] layout_rejected reason=index_map frame=${image.frameId} expected=${expectedLocalCandidates.joinToString(",")} actual=${image.candidateIndices.joinToString(",")} filtered=[$filtered]")
            return false
        }
        if (awaitingCandidateFrame && image.frameId <= lastAcceptedFrameId) return false
        // 本地候选缺少主矩形属于布局协议错误，不能降级伪装成云候选补充项。
        if (expectedLocalCandidates.any { image.wordRect(it) == null }) {
            AppLog.error("[QJ_CANDIDATE_DIAG] layout_rejected reason=missing_word_rect frame=${image.frameId}")
            return false
        }
        val hadFallbackAnimations = fallbackAnimationsPrepared
        this.image = image
        transitionOldImage = null
        transitionOldCandidates = emptyList()
        if (entryEffect in 0..6) {
            candidateAnimator.update(
                springTargets(image),
                effect = entryEffect,
                animateNew = animateCandidateDiff,
                // 连续联想不受快速解码帧抑制错峰；每个新词依次进入，避免整组同时闪现。
                forceStagger = preedit.isEmpty(),
                // 无拼音连续联想刷新时，共有词也重新入场；旧副本留在离场层平滑淡出。
                restartReused = preedit.isEmpty() && !hadFallbackAnimations,
            )
        } else candidateAnimator.clear()
        if (entryEffect in 12..14) {
            val shift = if (image.candidatesTop.coerceIn(0, image.height) == 0) ((barHeight - image.height) / 2f).coerceAtLeast(0f) else 0f
            glyphMotion.setTextSize(textStyles.paint(CandidateTextStyleEngine.Role.CANDIDATE).textSize)
            glyphMotion.setTypeface(textStyles.paint(CandidateTextStyleEngine.Role.CANDIDATE).typeface)
            glyphMotion.setBarSize(image.width.toFloat(), barHeight)
            val origins = candidates.mapIndexed { index, candidate ->
                val rect = image.wordRect(index)?.let { RectF(it).apply { offset(0f, shift) } }
                val role = if (index == 0) CandidateTextStyleEngine.Role.FIRST_CANDIDATE else CandidateTextStyleEngine.Role.CANDIDATE
                val p = textStyles.paint(role)
                rect?.let { it.centerX() - p.measureText(candidate.text) / 2f } ?: 0f
            }
            glyphMotion.setCandidates(candidates.map { it.text }, origins)
            entryAnimator.clear()
        } else if (entryEffect in 8..11) {
            entryAnimator.setEffect(entryEffect)
            val shift = if (image.candidatesTop.coerceIn(0, image.height) == 0) ((barHeight - image.height) / 2f).coerceAtLeast(0f) else 0f
            entryAnimator.update(
                candidates.mapIndexedNotNull { index, candidate ->
                    image.wordRect(index)?.let { rect ->
                        CandidateEntryTransitionAnimator.Item(index, candidate.text, RectF(rect).apply { offset(0f, shift) })
                    }
                },
                composingInput = preedit.isNotEmpty(),
            )
        } else {
            entryAnimator.clear(); glyphMotion.clear()
        }
        fallbackAnimationsPrepared = false
        lastAcceptedFrameId = image.frameId
        awaitingCandidateFrame = false
        cachedExtraCandidates = null
        cachedExtraCandidatePositions = null
        cachedExtraWidths = null
        cachedExtraLayout = null
        return true
    }

    /** Transparent backgrounds are handled by the parent surface. */
    fun setTransparentBackground(enabled: Boolean) {
        transparentBackground = enabled
    }

    fun indexAt(contentX: Float): Int {
        val frame = image ?: run {
            val rectIndex = fallbackRects.indexOfFirst { contentX >= it.left && contentX <= it.right }
            fallbackCandidateIndices.getOrNull(rectIndex)?.let { return it }
            // 候选文字可能已显示，但首帧回退矩形尚未完成绘制；不能让第一次点击变成空操作。
            if (fallbackRects.isNotEmpty()) return -1
            val start = (if (preedit.isNotEmpty()) 52f else 8f) * density
            if (contentX < start) return -1
            var left = start
            candidates.forEachIndexed { index, candidate ->
                if (!isDisplayableCandidate(candidate)) return@forEachIndexed
                val cellWidth = fallbackCellWidthFor(candidate.text)
                val right = left + cellWidth
                if (contentX >= left && contentX <= right) return index
                left = right
            }
            return -1
        }
        frame.candidateAt(contentX).takeIf { it >= 0 }?.let { return it }
        val extras = extraCandidates()
        val widths = extraWidths()
        val startX = frame.width.toFloat() + EXTRA_START_GAP_DP * density
        val nativeSlot = runCatching {
            val json = org.json.JSONArray().apply { widths.forEach { put(it.toDouble()) } }
            Native.candidateExtraHitTest(json.toString(), EXTRA_GAP_DP * density, startX, contentX)
        }.getOrNull()
        val slot = nativeSlot?.takeIf { it in extras.indices } ?: run {
            val relativeX = contentX - startX
            if (relativeX < 0f) return -1
            val offsets = extraOffsets()
            extras.indices.firstOrNull { relativeX >= offsets[it] && relativeX < offsets[it] + widths[it] }
                ?: return -1
        }
        return extras[slot]
    }

    private var cachedExtraCandidates: List<Int>? = null
    private var cachedExtraCandidatePositions: Map<Int, Int>? = null
    private var cachedExtraWidths: List<Float>? = null
    private var cachedExtraLayout: ExtraLayout? = null

    private data class ExtraLayout(
        val offsets: List<Float>,
        val rects: List<RectF>,
        val totalWidth: Float,
    )

    /**
     * 补充候选格允许的最大宽度：接近整栏可视宽度，放得下就不缩略。
     * 主栏绘制不依赖此硬上限，只按实际候选格 rect 判断是否省略。
     */
    private fun candidateMaxTextWidth(): Float =
        (contentWidth - 24f * density).coerceAtLeast(48f * density)

    /** 超长文本尾部省略，仅影响绘制/测宽，上屏仍用完整 candidate.text。 */
    private fun ellipsizeForCandidate(text: String, paint: Paint, maxWidth: Float): String {
        if (maxWidth <= 0f || text.isEmpty()) return text
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        val ellipsisW = paint.measureText(ellipsis)
        if (ellipsisW >= maxWidth) return ellipsis
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (paint.measureText(text, 0, mid) + ellipsisW <= maxWidth) lo = mid
            else hi = mid - 1
        }
        return if (lo <= 0) ellipsis else text.substring(0, lo) + ellipsis
    }

private fun extraCandidateWidth(index: Int): Float {
        val candidate = candidates.getOrNull(index) ?: return EXTRA_MIN_WIDTH_DP * density
        val role = if (index == 0) CandidateTextStyleEngine.Role.FIRST_CANDIDATE
            else CandidateTextStyleEngine.Role.CANDIDATE
        val wordPaint = textStyles.paint(role)
        val maxCell = candidateMaxTextWidth()
        var measured = wordPaint.measureText(candidate.text)
        if (measured > maxCell) {
            measured = wordPaint.measureText(ellipsizeForCandidate(candidate.text, wordPaint, maxCell))
        }
        glossesOf(candidate).firstOrNull()?.let { sense ->
            val gloss = buildString {
                sense.pos?.takeIf { it.isNotBlank() }?.let { append(it).append(' ') }
                append(sense.text)
            }
            val glossPaint = textStyles.paint(CandidateTextStyleEngine.Role.GLOSS)
            var glossW = glossPaint.measureText(gloss)
            if (glossW > maxCell) {
                glossW = glossPaint.measureText(ellipsizeForCandidate(gloss, glossPaint, maxCell))
            }
            measured = maxOf(measured, glossW)
        }
        return (measured + EXTRA_HORIZONTAL_PADDING_DP * density)
            .coerceIn(EXTRA_MIN_WIDTH_DP * density, maxCell + EXTRA_HORIZONTAL_PADDING_DP * density)
    }

    private fun extraWidths(): List<Float> = cachedExtraWidths ?: extraCandidates()
        .map(::extraCandidateWidth)
        .also { cachedExtraWidths = it }

    /** 补充候选布局一次性由 Rust 生成；Android 只负责测量文字和消费几何快照。 */
    private fun extraLayout(): ExtraLayout = cachedExtraLayout ?: run {
        val widths = extraWidths()
        val gap = EXTRA_GAP_DP * density
        val startX = (image?.width?.toFloat() ?: 0f) + EXTRA_START_GAP_DP * density
        val sidePadding = EXTRA_SIDE_PADDING_DP * density
        val verticalInset = (if (compactInsets) 4f else 8f) * density
        val top = verticalInset
        val bottom = barHeight - verticalInset
        val native = runCatching {
            val json = org.json.JSONArray().apply { widths.forEach { put(it.toDouble()) } }
            Native.candidateExtraLayout(json.toString(), gap, startX, sidePadding, top, bottom)
                ?.let { encoded ->
                    val root = org.json.JSONObject(encoded)
                    val offsetsJson = root.getJSONArray("offsets")
                    val rectsJson = root.getJSONArray("rects")
                    val offsets = List(offsetsJson.length()) { offsetsJson.getDouble(it).toFloat() }
                    val rects = List(rectsJson.length()) { i ->
                        val row = rectsJson.getJSONArray(i)
                        RectF(row.getDouble(0).toFloat(), row.getDouble(1).toFloat(),
                            row.getDouble(2).toFloat(), row.getDouble(3).toFloat())
                    }
                    val total = root.getDouble("total_width").toFloat()
                    ExtraLayout(offsets, rects, total)
                        .takeIf { it.offsets.size == widths.size && it.rects.size == widths.size &&
                            it.totalWidth.isFinite() && it.totalWidth >= 0f &&
                            it.rects.all { rect -> rect.width() > 0f && rect.height() > 0f } }
                }
        }.getOrNull()
        (native ?: run {
            var offset = 0f
            var left = startX
            val offsets = ArrayList<Float>(widths.size)
            val rects = ArrayList<RectF>(widths.size)
            widths.forEach { width ->
                offsets += offset
                rects += RectF(left + sidePadding, top, left + width - sidePadding, bottom)
                offset += width + gap
                left += width + gap
            }
            ExtraLayout(offsets, rects, (widths.sum() + (widths.size - 1).coerceAtLeast(0) * gap))
        }).also { cachedExtraLayout = it }
    }

    private fun extraOffsets(): List<Float> = extraLayout().offsets

    /** 补充候选矩形直接消费同一份 Rust 布局快照。 */
    private fun extraRects(): List<RectF> = extraLayout().rects

    private fun extraTotalWidth(): Float = extraLayout().totalWidth

    private fun extraCandidates(): List<Int> {
        val frame = image ?: return emptyList()
        return cachedExtraCandidates ?: candidates.indices
            .filter { index ->
                if (frame.wordRect(index) != null) return@filter false
                val candidate = candidates[index]
                if (!isDisplayableCandidate(candidate)) return@filter false
                // 没有 Rust 主布局格的补充项只允许云候选、本机结构化词条或纯标点/符号。
                // 其他本地字词若缺少有效矩形仍属于异常帧，不能悄悄追加成隐形占位。
                candidate.cloud || candidate.structured || candidate.fullText || isPunctuationOrSymbolOnly(candidate.text)
            }
            .also { extra ->
                cachedExtraCandidates = extra
                cachedExtraCandidatePositions = extra.withIndex().associate { it.value to it.index }
            }
    }

    private fun isPunctuationOrSymbolOnly(text: String): Boolean {
        val codePoints = text.codePoints().toArray()
        if (codePoints.isEmpty()) return false
        return codePoints.all { codePoint ->
            when (Character.getType(codePoint)) {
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
    }

    /** 候选文字格的实际绘制区域（已考虑无拼音行时的垂直居中偏移）。 */
    fun wordRect(index: Int): RectF? {
        val frame = image ?: run {
            val rectIndex = fallbackCandidateIndices.indexOf(index)
            return fallbackRects.getOrNull(rectIndex)?.let { RectF(it) }
        }
        val rect = frame.wordRect(index)
        if (rect != null) {
            if (frame.candidatesTop == 0) {
                rect.offset(0f, ((barHeight - frame.height) / 2).coerceAtLeast(0f))
            }
            // 释义 hit 区偶尔紧贴候选 hit 区，按两者 y 坐标相减会得到不足一行字的 wordRect。
            // drawReplacing 会按这个过矮矩形缩小候选正文，而释义仍正常显示。
            // 正文至少保留主题候选字号的一整行；释义仍独立命中和绘制，不再反向压缩正文。
            val candidate = candidates.getOrNull(index)
            if (candidate != null) {
                val role = if (index == 0) CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                    else CandidateTextStyleEngine.Role.CANDIDATE
                val metrics = textStyles.paint(role).fontMetrics
                val minWordHeight = (metrics.descent - metrics.ascent + 2f * density).coerceAtLeast(1f)
                if (rect.height() < minWordHeight) rect.bottom = rect.top + minWordHeight
            }
            return rect
        }
        // 超出 Rust 布局宽度的补充候选由 Android 绘制；同样提供稳定的命中/无障碍区域。
        val extras = extraCandidates()
        val extraIndex = cachedExtraCandidatePositions?.get(index) ?: extras.indexOf(index)
        if (extraIndex < 0) return null
        return extraRects().getOrNull(extraIndex)?.let { RectF(it) }
    }

    /**
     * 与 CandidateAnimator.springTargets() 完全一致的正文绘制锚点。
     * 不能使用 wordRect() 的最小触摸高度扩展结果，也不能使用包含释义的高亮合并框中心。
     */
    fun springSelectionAnchorRect(index: Int): RectF? {
        val frame = image ?: run {
            val fallback = wordRect(index) ?: return null
            if (candidates.getOrNull(index)?.let { glossesOf(it).firstOrNull() } != null) {
                fallback.bottom = fallback.top + fallback.height() * 0.62f
            }
            return fallback
        }
        val shift = if (frame.candidatesTop == 0) ((barHeight - frame.height) / 2).coerceAtLeast(0f) else 0f
        if (frame.wordRect(index) != null) return wordRect(index)

        // Kotlin 补充候选的弹簧锚点必须与 springTargets() 的 62% 正文区域一致，
        // 不能拿包含释义的整格中心去缩放选中框。
        val extraIndex = cachedExtraCandidatePositions?.get(index) ?: extraCandidates().indexOf(index)
        val cell = extraRects().getOrNull(extraIndex) ?: return null
        val hasGloss = candidates.getOrNull(index)?.let { glossesOf(it).isNotEmpty() } == true
        val wordBottom = if (hasGloss) cell.top + cell.height() * 0.62f else cell.bottom
        return RectF(cell.left, cell.top, cell.right, wordBottom)
    }

    /** 首选词的整体视觉区域：同时包含词条和其下方的词性/英文释义 hit 区。 */
    fun candidateEffectRect(index: Int, maxTextWidth: Float? = null): RectF? {
        val result = wordRect(index) ?: return null
        val frame = image
        if (frame == null) {
            // 必须复刻 drawFallback() 的正文 62% / 释义 38% 分区和 drawReplacing() 的缩放规则。
            // 之前这里按整格高度测量正文，实际绘制却只使用 62% 高度，选中框因此与字形错位。
            val candidate = candidates.getOrNull(index) ?: return result
            val cell = RectF(result)
            val wordBounds = RectF(cell)
            val sense = glossesOf(candidate).firstOrNull()
            if (sense != null) wordBounds.bottom = wordBounds.top + wordBounds.height() * 0.62f
            val role = if (index == 0) CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                else CandidateTextStyleEngine.Role.CANDIDATE
            val paint = textStyles.paint(role)
            val originalSize = paint.textSize
            val availableWidth = minOf(
                (wordBounds.width() - 2f * density).coerceAtLeast(1f),
                maxTextWidth?.takeIf { it > 0f } ?: Float.MAX_VALUE,
            )
            val display = candidate.text
            val measuredWidth = paint.measureText(display).coerceAtLeast(1f)
            val measuredHeight = (paint.descent() - paint.ascent()).coerceAtLeast(1f)
            val availableHeight = (wordBounds.height() - 2f * density).coerceAtLeast(1f)
            val fitScale = minOf(1f, availableWidth / measuredWidth, availableHeight / measuredHeight)
            paint.textSize = originalSize * fitScale
            val glyphWidth = paint.measureText(display)
            val metrics = paint.fontMetrics
            val pad = 2.5f * density
            result.set(
                wordBounds.centerX() - glyphWidth / 2f - pad,
                wordBounds.centerY() + (metrics.ascent - metrics.descent) / 2f - pad,
                wordBounds.centerX() + glyphWidth / 2f + pad,
                wordBounds.centerY() + (metrics.descent - metrics.ascent) / 2f + pad,
            )
            paint.textSize = originalSize
            if (sense != null) {
                val gloss = buildString {
                    sense.pos?.takeIf { it.isNotBlank() }?.let { append(it).append(' ') }
                    append(sense.text)
                }
                if (gloss.isNotBlank()) {
                    val glossRect = RectF(cell.left, wordBounds.bottom, cell.right, cell.bottom)
                    val glossPaint = textStyles.paint(CandidateTextStyleEngine.Role.GLOSS)
                    val originalGlossSize = glossPaint.textSize
                    val widthLimit = (glossRect.width() - 2f * density).coerceAtLeast(1f)
                    val heightLimit = (glossRect.height() - 2f * density).coerceAtLeast(1f)
                    val textWidth = glossPaint.measureText(gloss).coerceAtLeast(1f)
                    val textHeight = (glossPaint.descent() - glossPaint.ascent()).coerceAtLeast(1f)
                    val glossScale = minOf(1f, widthLimit / textWidth, heightLimit / textHeight)
                    glossPaint.textSize = originalGlossSize * glossScale
                    val actualWidth = glossPaint.measureText(gloss)
                    val actualHeight = glossPaint.descent() - glossPaint.ascent()
                    val pad = 2f * density
                    result.union(RectF(
                        glossRect.centerX() - actualWidth / 2f - pad,
                        glossRect.centerY() - actualHeight / 2f - pad,
                        glossRect.centerX() + actualWidth / 2f + pad,
                        glossRect.centerY() + actualHeight / 2f + pad,
                    ))
                    glossPaint.textSize = originalGlossSize
                }
            }
            return result
        }
        val candidate = candidates.getOrNull(index)
        // 正文实际绘制使用 image.wordRect + draw() 的 shift，不使用 wordRect()
        // 为防止过矮行而扩高后的 hit/accessibility 矩形。两者必须分开测量，
        // 否则选中框会按更高的虚拟矩形计算字号和 baseline，与 Canvas 字形错位。
        val rawFrameWord = frame.wordRect(index)
        // 释义垂直定位必须使用 Rust 正文真实底边；wordRect() 会为命中/无障碍
        // 最小高度而扩展，不能把扩展后的虚拟底边当成实际绘制边界。
        val rawWordBottom = rawFrameWord?.bottom?.plus(
            if (frame.candidatesTop == 0) ((barHeight - frame.height) / 2).coerceAtLeast(0f) else 0f,
        ) ?: result.bottom
        val wordBounds = if (rawFrameWord != null) {
            RectF(rawFrameWord).apply {
                if (frame.candidatesTop == 0) {
                    offset(0f, ((barHeight - frame.height) / 2).coerceAtLeast(0f))
                }
            }
        } else {
            // Kotlin 追加候选在 draw() 中把正文限制在整格高度的 62%。
            RectF(result).apply {
                if (candidate?.let { glossesOf(it).isNotEmpty() } == true) {
                    bottom = top + height() * 0.62f
                }
            }
        }
        // 高亮框按 Android 实际绘制的汉字字形收紧，避免直接沿用 Rust 单元格高度。
        if (candidate != null) {
            val role = if (index == 0) CandidateTextStyleEngine.Role.FIRST_CANDIDATE else CandidateTextStyleEngine.Role.CANDIDATE
            val paint = textStyles.paint(role)
            val originalSize = paint.textSize
            val availableWidth = minOf(
                (wordBounds.width() - 2f * density).coerceAtLeast(1f),
                maxTextWidth?.takeIf { it > 0f } ?: Float.MAX_VALUE,
            )
            val display = candidate.text
            val measuredWidth = paint.measureText(display).coerceAtLeast(1f)
            val measuredHeight = (paint.descent() - paint.ascent()).coerceAtLeast(1f)
            val availableHeight = (wordBounds.height() - 2f * density).coerceAtLeast(1f)
            val fitScale = minOf(1f, availableWidth / measuredWidth, availableHeight / measuredHeight)
            paint.textSize = originalSize * fitScale
            val glyphWidth = paint.measureText(display)
            val metrics = paint.fontMetrics
            val pad = 2.5f * density
            result.set(
                wordBounds.centerX() - glyphWidth / 2f - pad,
                wordBounds.centerY() + (metrics.ascent - metrics.descent) / 2f - pad,
                wordBounds.centerX() + glyphWidth / 2f + pad,
                wordBounds.centerY() + (metrics.descent - metrics.ascent) / 2f + pad,
            )
            paint.textSize = originalSize
        }
        // 选中框由候选字形与释义字形共同决定：宽度取两者实际绘制宽度的并集，
        // 高度覆盖两行文字；不再只围住汉字，也不沿用整格宽度。
        // 先保留候选字形的实际边界，避免把 Rust hit cell 的空白也算进选中框。
        if (candidate != null) {
            val role = if (index == 0) CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                else CandidateTextStyleEngine.Role.CANDIDATE
            val paint = textStyles.paint(role)
            val originalSize = paint.textSize
            val availableWidth = minOf(
                (wordBounds.width() - 2f * density).coerceAtLeast(1f),
                maxTextWidth?.takeIf { it > 0f } ?: Float.MAX_VALUE,
            )
            val display = TextUtils.ellipsize(candidate.text, paint, availableWidth, TextUtils.TruncateAt.END).toString()
            val measuredWidth = paint.measureText(display).coerceAtLeast(1f)
            val measuredHeight = (paint.descent() - paint.ascent()).coerceAtLeast(1f)
            val availableHeight = (wordBounds.height() - 2f * density).coerceAtLeast(1f)
            val fitScale = minOf(1f, availableWidth / measuredWidth, availableHeight / measuredHeight)
            paint.textSize = originalSize * fitScale
            val glyphWidth = paint.measureText(display)
            val metrics = paint.fontMetrics
            val glyphHeight = metrics.descent - metrics.ascent
            val wordPadding = 2.5f * density
            val wordGlyphBounds = RectF(
                wordBounds.centerX() - glyphWidth / 2f - wordPadding,
                wordBounds.centerY() + (metrics.ascent - metrics.descent) / 2f - wordPadding,
                wordBounds.centerX() + glyphWidth / 2f + wordPadding,
                wordBounds.centerY() + (metrics.descent - metrics.ascent) / 2f + wordPadding,
            )
            paint.textSize = originalSize
            result.set(wordGlyphBounds)

            if (frame.wordRect(index) == null) {
                // 云端/补充候选没有 Rust sense hit；必须从 extraRects 的同一格
                // 复现 draw() 的 62% 正文 + 38% 释义布局，不能只高亮正文。
                val extraSlot = cachedExtraCandidatePositions?.get(index)
                    ?: extraCandidates().indexOf(index)
                val fullRect = extraRects().getOrNull(extraSlot)
                val sense = glossesOf(candidate).firstOrNull()
                if (extraSlot >= 0 && fullRect != null && sense != null) {
                    val wordBottom = fullRect.top + fullRect.height() * 0.62f
                    val glossRect = RectF(fullRect.left, wordBottom, fullRect.right, fullRect.bottom)
                    // 选中框必须覆盖完整的释义行区域；只按字形测量会在字体缩放、描边和英文长释义时显得过窄。
                    val gloss = buildString {
                        sense.pos?.takeIf { it.isNotBlank() }?.let { append(it).append(' ') }
                        append(sense.text)
                    }
                    val glossPaint = textStyles.paint(CandidateTextStyleEngine.Role.GLOSS)
                    val originalGlossSize = glossPaint.textSize
                    // 释义绘制不使用候选正文的 1/3 宽度上限；它按自己的 hit 区域完整缩放。
                    // 选中框必须采用同一宽度规则，否则英文长释义会显示出来却落在框外。
                    // 与 draw() 中 GLOSS 的真实约束保持一致：释义使用完整 hit 宽度，
                    // 不套用正文候选的 maxTextWidth，否则长英文释义会超出选中框。
                    val widthLimit = (glossRect.width() - 2f * density).coerceAtLeast(1f)
                    val heightLimit = (glossRect.height() - 2f * density).coerceAtLeast(1f)
                    val textWidth = glossPaint.measureText(gloss).coerceAtLeast(1f)
                    val textHeight = (glossPaint.descent() - glossPaint.ascent()).coerceAtLeast(1f)
                    val glossScale = minOf(1f, widthLimit / textWidth, heightLimit / textHeight)
                    glossPaint.textSize = originalGlossSize * glossScale
                    val actualWidth = glossPaint.measureText(gloss)
                    val actualHeight = (glossPaint.descent() - glossPaint.ascent()).coerceAtMost(heightLimit)
                    val pad = 2f * density
                    result.union(RectF(
                        glossRect.centerX() - actualWidth / 2f - pad,
                        glossRect.centerY() - actualHeight / 2f - pad,
                        glossRect.centerX() + actualWidth / 2f + pad,
                        glossRect.centerY() + actualHeight / 2f + pad,
                    ))
                    glossPaint.textSize = originalGlossSize
                }
                return result
            }

            // 释义的 hit 矩形就是 Canvas 实际绘制的布局来源。复用同一套分段规则、
            // 垂直避让和字号缩放，计算释义字形边界，再与候选字形做 union。
            val senseHits = (if (showGloss) frame.hits.filter { it.candidate == index && it.sense != null } else emptyList())
                .groupBy { it.sense!! }
            val glossPaint = textStyles.paint(CandidateTextStyleEngine.Role.GLOSS)
            val glossMetrics = glossPaint.fontMetrics
            val glossLineHeight = (glossMetrics.descent - glossMetrics.ascent).coerceAtLeast(1f)
            // wordRect(index) 已经应用了 candidatesTop==0 时的垂直居中偏移；
            // 释义 hit 需要偏移一次以匹配 draw()，但不能在这里再偏移第二次。
            senseHits.forEach { (senseIndex, hits) ->
                val sense = glossesOf(candidate).getOrNull(senseIndex) ?: return@forEach
                val pos = sense.pos?.trim().orEmpty()
                val gloss = sense.text.trim()
                if (pos.isEmpty() && gloss.isEmpty()) return@forEach
                val segments = if (hits.size == 1) {
                    listOf(listOf(pos, gloss).filter { it.isNotEmpty() }.joinToString("  "))
                } else {
                    listOfNotNull(pos.takeIf { it.isNotEmpty() }?.plus(" "),
                        gloss.takeIf { it.isNotEmpty() })
                }
                hits.forEachIndexed { segmentIndex, hit ->
                    val segment = segments.getOrNull(segmentIndex) ?: return@forEachIndexed
                    val glossRect = RectF(hit.rect).apply {
                        if (frame.candidatesTop == 0) {
                            offset(0f, ((barHeight - frame.height) / 2).coerceAtLeast(0f))
                        }
                        top = maxOf(top - 2.5f * density, rawWordBottom + density)
                        if (bottom <= top) bottom = top + glossLineHeight
                    }
                    // 与 Canvas 释义绘制使用同一个 hit 区域，先把整行纳入选中框，再补足字形外沿。
                    val originalGlossSize = glossPaint.textSize
                    val widthLimit = (glossRect.width() - 2f * density).coerceAtLeast(1f)
                    val heightLimit = (glossRect.height() - 2f * density).coerceAtLeast(1f)
                    val textWidth = glossPaint.measureText(segment).coerceAtLeast(1f)
                    val textHeight = (glossPaint.descent() - glossPaint.ascent()).coerceAtLeast(1f)
                    val glossScale = minOf(1f, widthLimit / textWidth, heightLimit / textHeight)
                    glossPaint.textSize = originalGlossSize * glossScale
                    val actualWidth = minOf(glossPaint.measureText(segment), widthLimit)
                    val actualHeight = (glossPaint.descent() - glossPaint.ascent()).coerceAtMost(heightLimit)
                    val pad = 2f * density
                    val glossBounds = RectF(
                        glossRect.centerX() - actualWidth / 2f - pad,
                        glossRect.centerY() - actualHeight / 2f - pad,
                        glossRect.centerX() + actualWidth / 2f + pad,
                        glossRect.centerY() + actualHeight / 2f + pad,
                    )
                    result.union(glossBounds)
                    glossPaint.textSize = originalGlossSize
                }
            }
        }
        // Kotlin 追加候选没有 Rust 主布局格，仍只以实际字形为边界；上面的统一计算
        // 已覆盖这类候选，不再额外扩大成整条候选栏。
        return result
    }

    /** 候选文字显现动画当前的横向位移，供外层首选特效与文字保持同步。 */
    fun candidateRevealOffsetPx(index: Int): Float = candidateRevealOffset(index)

    /** 点在拼音行上（视图坐标，拼音行不随候选滚动）：光标该落在第几个字之后；不在拼音行上为 -1。 */
    fun caretAt(x: Float, y: Float): Int = image?.caretAt(x, y) ?: -1

    /** 拖动中：只按横坐标找最近的缝，手指上下偏出拼音行也照样跟。 */
    fun caretNear(x: Float): Int = image?.caretNear(x) ?: -1

    /** 在拼音行绘制明确的插入光标，让用户知道下一次输入/退格作用于哪个字母位置。 */
    fun drawPreeditCaret(canvas: Canvas, index: Int, leftInset: Float) {
        val frame = image ?: return
        val x = frame.preeditEdges.getOrNull(index) ?: return
        if (frame.preeditBottom <= frame.preeditTop) return
        val half = 1f * density
        val top = (frame.preeditTop - 2f * density).coerceAtLeast(0f)
        val bottom = (frame.preeditBottom + 2f * density).coerceAtMost(barHeight)
        caretPaint.alpha = 230
        canvas.drawRoundRect(
            RectF(leftInset + x - half, top, leftInset + x + half, bottom),
            half, half, caretPaint,
        )
    }

    /** 左侧内边距与触摸命中共用，避免视觉位置和点击位置产生偏差。 */
    // 左侧保留明显的安全留白，滚动候选在进入可视区时先渐显，避免贴边或露出半个字。
    fun leftInsetPx(viewWidth: Int): Float = if (compactInsets) maxOf(2f * density, viewWidth * 0.006f) else maxOf(16f * density, viewWidth * 0.045f)

    /**
     * 新候选布局等待期间绘制上一组的静态视觉快照，防止列表短暂清空造成闪白。
     * 快照不参与 hit test；新布局一旦校验通过即丢弃。
     */
    private fun drawPreviousTransitionSnapshot(canvas: Canvas, scrollX: Int, contentWidth: Int): Boolean {
        val frame = transitionOldImage ?: return false
        val oldCandidates = transitionOldCandidates
        if (oldCandidates.isEmpty()) return false
        if (!transparentBackground) {
            fill.color = frame.background
            canvas.drawRect(scrollX.toFloat(), 0f, (scrollX + contentWidth).toFloat(), barHeight, fill)
        }
        val shift = if (frame.candidatesTop == 0) ((barHeight - frame.height) / 2).coerceAtLeast(0f) else 0f
        oldCandidates.forEachIndexed { index, candidate ->
            val word = frame.wordRect(index) ?: return@forEachIndexed
            if (word.right < scrollX || word.left > scrollX + contentWidth) return@forEachIndexed
            val role = when {
                frame.emoji.contains(index) -> CandidateTextStyleEngine.Role.EMOJI
                index == 0 -> CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                else -> CandidateTextStyleEngine.Role.CANDIDATE
            }
            val rect = RectF(word).apply { offset(0f, shift) }
            textStyles.drawReplacing(
                canvas, candidate.text, rect, role,
                eraseUnderlay = false, alphaMultiplier = 255,
                maxTextWidth = null,
            )
        }
        frame.hits.filter { it.sense != null }
            .groupBy { it.candidate to it.sense!! }
            .forEach { (key, hits) ->
                val sense = oldCandidates.getOrNull(key.first)?.let { glossesOf(it).getOrNull(key.second) } ?: return@forEach
                val pos = sense.pos?.trim().orEmpty()
                val gloss = sense.text.trim()
                if (pos.isEmpty() && gloss.isEmpty()) return@forEach
                val segments = if (hits.size == 1) {
                    listOf(listOf(pos, gloss).filter { it.isNotEmpty() }.joinToString("  "))
                } else {
                    listOfNotNull(pos.takeIf { it.isNotEmpty() }?.plus(" "), gloss.takeIf { it.isNotEmpty() })
                }
                hits.forEachIndexed { i, hit ->
                    val segment = segments.getOrNull(i) ?: return@forEachIndexed
                    val rect = RectF(hit.rect).apply {
                        if (frame.candidatesTop == 0) offset(0f, shift)
                        val wordBottom = frame.wordRect(key.first)?.bottom?.plus(shift) ?: top
                        top = maxOf(top - 2.5f * density, wordBottom + density)
                    }
                    textStyles.drawReplacing(
                        canvas, segment, rect, CandidateTextStyleEngine.Role.GLOSS,
                        eraseUnderlay = false, alphaMultiplier = 255,
                    )
                }
            }
        return true
    }

    /** [scrollX] 是视图已经滚过去的距离，画布已经按它平移过。 */
    fun draw(
        canvas: Canvas,
        scrollX: Int,
        viewWidth: Int,
        selectedIndex: Int = -1,
        selectionTextScale: Float = 1f,
        otherCandidatesAlpha: Float = 1f,
        spotlightLightAt: ((Float) -> Float)? = null,
    ) {
        val frameNow = android.os.SystemClock.uptimeMillis()
        // 动画时钟由 CandidateBarView 在同一帧文字与选中框绘制前统一推进。
        val layer = canvas.saveLayer(scrollX.toFloat(), 0f, (scrollX + viewWidth).toFloat(), barHeight, null)
        val leftInset = leftInsetPx(viewWidth)
        canvas.translate(leftInset, 0f)
        val contentWidth = (viewWidth - leftInset).toInt().coerceAtLeast(1)
        // 硬裁剪候选绘制视口，滑动和入场动画中的字形、释义、图标都不能越过左侧内边距。
        canvas.clipRect(scrollX.toFloat(), 0f, (scrollX + contentWidth).toFloat(), barHeight)
        val image = image
        if (image == null) {
            // 布局帧尚未抵达或校验失败时，必须立即绘制当前候选快照。
            // 旧快照不能代替新候选：那会出现“画面还是旧词、点击却上屏新词”的错位。
            drawFallback(canvas, scrollX, contentWidth, selectedIndex, spotlightLightAt)
            if (entryEffect in 0..6) drawSpringExiting(canvas, scrollX, contentWidth)
            applyLeftFade(canvas, scrollX, contentWidth)
            canvas.restoreToCount(layer)
            return
        }
        val top = image.candidatesTop.coerceIn(0, image.height)
        if (!transparentBackground) {
            fill.color = image.background
            canvas.drawRect(scrollX.toFloat(), 0f, (scrollX + viewWidth).toFloat(), barHeight, fill)
        }
        val shift = if (top == 0) ((barHeight - image.height) / 2).coerceAtLeast(0f) else 0f
        if (entryEffect in 0..6) drawSpringExiting(canvas, scrollX, contentWidth)
        val springTransforms = HashMap<Int, CandidateAnimator.Transform>()
        val springOccurrences = HashMap<String, Int>()
        // 选中/首选高亮统一由 CandidateBarView 绘制，确保同一时刻只有一个高亮层。
        // 候选文字、拼音、释义全部由独立样式引擎覆盖绘制；Rust 只提供几何与命中区域。
        var animatedEmojiCount = 0
        val logCandidateDrawFrame = image.frameId != lastCandidateDrawDiagnosticFrame
        if (logCandidateDrawFrame) lastCandidateDrawDiagnosticFrame = image.frameId
        candidates.forEachIndexed { index, candidate ->
            val word = image.wordRect(index) ?: return@forEachIndexed
            val occurrence = springOccurrences.getOrDefault(candidate.text, 0)
            springOccurrences[candidate.text] = occurrence + 1
            if (word.right < scrollX || word.left > scrollX + contentWidth) return@forEachIndexed
            val role = when {
                image.emoji.contains(index) -> CandidateTextStyleEngine.Role.EMOJI
                index == 0 -> CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                else -> CandidateTextStyleEngine.Role.CANDIDATE
            }
            val revealSave = canvas.save()
            val candidateRect = wordRect(index) ?: return@forEachIndexed
            val candidateAlpha = if (selectedIndex >= 0 && index != selectedIndex) {
                spotlightLightAt?.invoke(candidateRect.centerX()) ?: otherCandidatesAlpha
            } else 1f
            if (candidateAlpha < 0.999f) {
                canvas.saveLayerAlpha(
                    candidateRect.left, candidateRect.top, candidateRect.right,
                    if (textStyles.config.preset == Settings.TextEffectPreset.REFLECTION)
                        barHeight else candidateRect.bottom,
                    (candidateAlpha.coerceIn(0f, 1f) * 255f).roundToInt(),
                )
            }
            if (index == selectedIndex && selectionTextScale != 1f) {
                canvas.translate(candidateRect.centerX(), candidateRect.centerY())
                canvas.scale(selectionTextScale, selectionTextScale)
                canvas.translate(-candidateRect.centerX(), -candidateRect.centerY())
            }
            // 主栏候选不使用整栏宽度硬限制；仅由实际候选格 rect 决定是否需要省略。
            val maxTextWidth: Float? = null
            if (logCandidateDrawFrame) {
                val paint = textStyles.paint(role)
                val measuredWidth = paint.measureText(candidate.text)
                val displayText = candidate.text
                val alpha = if (entryEffect in 0..6) {
                    candidateAnimator.transform(candidate.text, occurrence)?.alpha?.let { (it * 255f).roundToInt() }
                        ?: candidateRevealAlpha(index)
                } else candidateRevealAlpha(index)
                AppLog.info(
                    "[QJ_CANDIDATE_DRAW_DIAG] " +
                    "frame=${image.frameId} preeditLen=${preedit.length} preeditHash=${preedit.hashCode()} " +
                        "index=$index textLen=${candidate.text.length} textHash=${candidate.text.hashCode()} " +
                        "displayLen=${displayText.length} displayHash=${displayText.hashCode()} " +
                        "rect=${candidateRect.toShortString()} measuredW=${"%.1f".format(java.util.Locale.US, measuredWidth)} " +
                        "limitW=${"%.1f".format(java.util.Locale.US, maxTextWidth)} alpha=$alpha cloud=${candidate.cloud}",
                )
            }
            val springTransform = if (entryEffect in 0..6) candidateAnimator.transform(candidate.text, occurrence) else null
            if (springTransform != null) {
                springTransforms[index] = springTransform
                applySpringTransform(canvas, candidateRect, springTransform)
            } else applyCandidateReveal(canvas, index, candidateRect)
            // Emoji 动画与候选文字入场效果相互独立；图标边长跟随候选字号，
            // 不再随候选格高度放大，避免中英文 fallback 格高差异导致图标尺寸失衡。
            val emojiSize = textStyles.paint(CandidateTextStyleEngine.Role.CANDIDATE).textSize * 1.15f
            val emojiHalf = emojiSize / 2f
            val emojiRect = RectF(
                candidateRect.centerX() - emojiHalf,
                candidateRect.centerY() - emojiHalf,
                candidateRect.centerX() + emojiHalf,
                candidateRect.centerY() + emojiHalf,
            ).apply {
                intersect(candidateRect)
            }
            val animated =
                isEmojiCandidate(index) && animatedEmojiCount < 2 &&
                emojiAnimations.draw(canvas, candidate.text, emojiRect)
            // 只统计真正成功绘制的动画；未收录的 Emoji 静态回退，不占用另外两个动画名额。
            if (animated) {
                animatedEmojiCount++
                // 动画 Emoji 不经过 drawReplacing；单独补画同一位置的渐隐倒影。
                if (textStyles.config.preset == Settings.TextEffectPreset.REFLECTION) {
                    textStyles.drawReflectionOnly(
                        canvas, candidate.text, emojiRect, CandidateTextStyleEngine.Role.EMOJI,
                        alphaMultiplier = if (springTransform != null)
                            (springTransform.alpha * 255f).roundToInt() else candidateRevealAlpha(index),
                    )
                }
            }
            if (!animated) {
                val transitioned = entryEffect in 8..11 && entryAnimator.drawCandidate(
                    canvas, index, candidate.text, candidateRect, role, textStyles, Float.MAX_VALUE,
                    selectedIndex = selectedIndex, now = frameNow,
                )
                if (!transitioned && entryEffect !in 12..14) {
                    textStyles.drawReplacing(
                        canvas, candidate.text, candidateRect, role,
                        eraseUnderlay = false,
                        alphaMultiplier = if (springTransform != null) (springTransform.alpha * 255f).roundToInt() else candidateRevealAlpha(index),
                        maxTextWidth = null,
                    )
                }
            }
            canvas.restoreToCount(revealSave)
        }
        if (entryEffect in 12..14 && candidates.isNotEmpty()) {
            val firstRect = candidates.indices.firstNotNullOfOrNull { wordRect(it) }
            if (firstRect != null) {
                val p = textStyles.paint(CandidateTextStyleEngine.Role.CANDIDATE)
                val fm = p.fontMetrics
                val baseline = firstRect.centerY() - (fm.ascent + fm.descent) / 2f
                glyphMotion.reflectionEnabled = textStyles.config.preset == Settings.TextEffectPreset.REFLECTION
                glyphMotion.setTextSize(p.textSize)
                glyphMotion.setTypeface(p.typeface)
                glyphMotion.setBarSize(contentWidth.toFloat(), barHeight.toFloat())
                glyphMotion.draw(canvas, baseline, paintProvider = { i ->
                    val role = when {
                        i == selectedIndex -> CandidateTextStyleEngine.Role.SELECTED
                        i == 0 -> CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                        else -> CandidateTextStyleEngine.Role.CANDIDATE
                    }
                    textStyles.paint(role)
                })
            }
        }
        // 拼音数据可能比上一帧短或字符宽度发生变化。先清理整条旧拼音绘制带，
        // 再按当前 preeditEdges 重绘，避免旧字母/拼音残影留在新字符之间。
        val codePoints = preedit.codePoints().toArray()
        val edges = image.preeditEdges
        if (passwordEcho && preedit.isNotEmpty()) {
            // 密码回显不是拼音组合态：不依赖 Rust 的 preeditEdges（其长度可能只覆盖少量字母），
            // 也不调用 drawReplacing 的整串 fitScale，避免字符越多字号越小或被格宽裁断。
            val paint = textStyles.paint(CandidateTextStyleEngine.Role.PREEDIT)
            val left = 8f * density
            // Reserve a stable right-side lane for the reveal control and character counter.
            val right = (contentWidth - 64f * density).coerceAtLeast(left + 1f)
            val textWidth = paint.measureText(preedit)
            val drawX = if (textWidth > right - left) right - textWidth else left
            val baseline = image.preeditTop + (image.preeditBottom - image.preeditTop) / 2f -
                (paint.ascent() + paint.descent()) / 2f
            canvas.save()
            canvas.clipRect(left, image.preeditTop - 2f * density, right, image.preeditBottom + 2f * density)
            paint.alpha = 255
            val originalColor = paint.color
            val originalShader = paint.shader
            paint.shader = null
            var cursorX = drawX
            preedit.codePoints().toArray().forEach { codePoint ->
                val character = String(Character.toChars(codePoint))
                val color = when {
                    codePoint in '0'.code..'9'.code -> android.graphics.Color.rgb(76, 166, 255)
                    codePoint == '•'.code -> originalColor
                    Character.isLetter(codePoint) -> originalColor
                    else -> android.graphics.Color.rgb(226, 166, 104)
                }
                paint.color = color
                canvas.drawText(character, cursorX, baseline, paint)
                val charWidth = paint.measureText(character)
                if (codePoint in intArrayOf('0'.code, 'O'.code, 'o'.code, '1'.code, 'l'.code, 'I'.code, '|'.code, '5'.code, 'S'.code, 's'.code, '8'.code, 'B'.code)) {
                    val underline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        this.color = android.graphics.Color.rgb(255, 176, 92)
                        strokeWidth = maxOf(1f, density)
                        strokeCap = Paint.Cap.ROUND
                    }
                    canvas.drawLine(cursorX, baseline + 2.5f * density, cursorX + charWidth, baseline + 2.5f * density, underline)
                }
                cursorX += charWidth
            }
            paint.color = originalColor
            paint.shader = originalShader
            canvas.restore()
            pinyinLastX = left
            pinyinLastBaseline = baseline
            pinyinLastPositionValid = true
        } else if (codePoints.isNotEmpty() && edges.size >= codePoints.size + 1) {
            val topY = image.preeditTop
            val bottomY = image.preeditBottom.coerceAtLeast(topY + 1f)
            val left = edges.first()
            val right = edges[codePoints.size]
            // Rust 边界仍用于光标命中；绘制框按整串拼音的真实字宽扩展，
            // 防止首尾字母被过窄的预编辑命中区裁切。
            val preeditPaint = textStyles.paint(CandidateTextStyleEngine.Role.PREEDIT)
            // Password echo uses the entire editor text as a plain preedit line.
            // Fit it to the visible candidate-bar width so long strings remain fully readable.
            val passwordEyeReserve = if (passwordEcho) 52f * density else 0f
            val availableWidth = (contentWidth - 16f * density - passwordEyeReserve).coerceAtLeast(1f)
            val requiredWidth = (preeditPaint.measureText(preedit) + 8f * density).coerceAtMost(availableWidth)
            val displayWidth = maxOf(right - left, requiredWidth).coerceAtMost(availableWidth)
            val displayLeft = 8f * density
            val displayRight = displayLeft + displayWidth
            if (displayRight >= scrollX && displayLeft <= scrollX + contentWidth) {
                val preeditRect = RectF(displayLeft, topY, displayRight, bottomY)
                // 先擦除 Rust 上一帧的整行字形，再交给逐字符动画器绘制。
                // 只改变 Canvas 视觉层，preeditEdges 与光标命中矩形保持原样。
                textStyles.drawReplacing(
                    canvas, preedit, preeditRect,
                    CandidateTextStyleEngine.Role.PREEDIT,
                    eraseUnderlay = true,
                    alphaMultiplier = 0,
                )
                pinyinLastX = displayLeft + 4f * density
                pinyinLastBaseline = preeditRect.centerY() - (preeditPaint.ascent() + preeditPaint.descent()) / 2f
                pinyinLastPositionValid = true
                pinyinHintFader.draw(canvas, pinyinLastX, pinyinLastBaseline, preeditPaint)
            }
        }
        // 拼音被完全删除时没有新的 preeditEdges，但离场字符仍需在上次位置完成上浮淡出。
        if (codePoints.isEmpty() && pinyinHintFader.hasPending && pinyinLastPositionValid) {
            val fadingPaint = textStyles.paint(CandidateTextStyleEngine.Role.PREEDIT)
            pinyinHintFader.draw(canvas, pinyinLastX, pinyinLastBaseline, fadingPaint)
        }
        // 释义由 Candidate.senses 提供文本，Rust hit rect 只提供布局位置。
        // 一个 sense 可能被布局成「词性+译文」两个 hit，也可能只有一个合并 hit；
        // 先按 sense 分组，再按实际 hit 数量决定合并或拆分，避免只有词性、英文释义丢失。
        (if (showGloss) image.hits.filter { it.sense != null } else emptyList())
            .groupBy { it.candidate to it.sense!! }
            .forEach { (key, hits) ->
                val candidateIndex = key.first
                val senseIndex = key.second
                val sense = candidates.getOrNull(candidateIndex)?.let { glossesOf(it).getOrNull(senseIndex) } ?: return@forEach
                val pos = sense.pos?.trim().orEmpty()
                val gloss = sense.text.trim()
                if (pos.isEmpty() && gloss.isEmpty()) return@forEach
                val segments = if (hits.size == 1) {
                    listOf(listOf(pos, gloss).filter { it.isNotEmpty() }.joinToString("  "))
                } else {
                    listOfNotNull(pos.takeIf { it.isNotEmpty() }?.plus(" "), gloss.takeIf { it.isNotEmpty() })
                }
                hits.forEachIndexed { segmentIndex, hit ->
                    if (hit.rect.right < scrollX || hit.rect.left > scrollX + contentWidth) return@forEachIndexed
                    val segment = segments.getOrNull(segmentIndex) ?: return@forEachIndexed
                    val glossRect = RectF(hit.rect).apply {
                        if (image.candidatesTop == 0) offset(0f, shift)
                        // 释义保持独立一行；若 hit 区与候选正文重叠，则向下移到正文行之后。
                        // 正文绘制格可能因释义 hit 紧贴正文而被最小行高扩展；
                        // 释义必须锚定扩展后的同一底边，否则短候选会与释义重叠。
                        val wordBottom = wordRect(candidateIndex)?.bottom ?: this.top
                        // 有拼音与无拼音联想都使用正文真实底边作为锚点，固定 2dp 间距；
                        // 不再继承 Rust hit 区可能变化的 top 偏移，避免两种候选状态的释义距离不一致。
                        this.top = wordBottom + GLOSS_GAP_DP * density
                        val lineHeight = textStyles.paint(CandidateTextStyleEngine.Role.GLOSS)
                            .fontMetrics.run { descent - ascent }.coerceAtLeast(1f)
                        if (this.bottom < this.top + lineHeight) {
                            this.bottom = this.top + lineHeight
                        }
                    }
                    val revealSave = canvas.save()
                    val springTransform = springTransforms[candidateIndex]
                    if (springTransform != null) {
                        val anchor = image.wordRect(candidateIndex)?.let { RectF(it).apply { offset(0f, shift) } }
                        if (anchor != null) applySpringTransform(canvas, anchor, springTransform) else applyCandidateReveal(canvas, candidateIndex, glossRect)
                    } else applyCandidateReveal(canvas, candidateIndex, glossRect)
                    textStyles.drawReplacing(
                        canvas, segment, glossRect, CandidateTextStyleEngine.Role.GLOSS,
                        eraseUnderlay = false, alphaMultiplier = springTransform?.let { (it.alpha * 255f).roundToInt() } ?: candidateRevealAlpha(candidateIndex),
                    )
                    canvas.restoreToCount(revealSave)
                }
            }
        // Kotlin 侧补充的语义标点没有 Rust 主布局格子，直接追加绘制在主候选栏。
        val extras = extraCandidates()
        val extraStart = image.width + EXTRA_START_GAP_DP * density
        val rects = extraRects()
        extras.forEachIndexed { slot, index ->
            val rect = rects.getOrNull(slot) ?: return@forEachIndexed
            if (rect.right < scrollX || rect.left > scrollX + contentWidth) return@forEachIndexed
            val candidate = candidates.getOrNull(index) ?: return@forEachIndexed
            // 没有 Rust hit 矩形的云端/补充候选也必须走同一套 Android 样式引擎，
            // 不能再用 extraText 的 markColor + 粗体直接 drawText，否则会露出黑色粗体且丢失释义。
            val revealSave = canvas.save()
            val senses = glossesOf(candidate).firstOrNull()
            val wordBottom = if (senses == null) rect.bottom else rect.top + rect.height() * 0.62f
            val wordRect = RectF(rect.left, rect.top, rect.right, wordBottom)
            val occurrence = candidateTextOccurrence(index)
            val springTransform = if (entryEffect in 0..6) candidateAnimator.transform(candidate.text, occurrence) else null
            if (springTransform != null) applySpringTransform(canvas, wordRect, springTransform)
            else applyCandidateReveal(canvas, index, wordRect)
            val spotlightAlpha = if (selectedIndex >= 0 && index != selectedIndex) spotlightLightAt?.invoke(wordRect.centerX()) ?: otherCandidatesAlpha else 1f
            val alpha = ((springTransform?.let { (it.alpha * 255f).roundToInt() } ?: candidateRevealAlpha(index)) *
                spotlightAlpha.coerceIn(0f, 1f)).roundToInt()
            val role = when {
                image.emoji.contains(index) -> CandidateTextStyleEngine.Role.EMOJI
                index == 0 -> CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                else -> CandidateTextStyleEngine.Role.CANDIDATE
            }
            val maxTextWidth = candidateMaxTextWidth()
            val wordPaint = textStyles.paint(role)
            val displayText = candidate.text
            textStyles.drawReplacing(
                canvas, candidate.text, wordRect, role,
                eraseUnderlay = false,
                alphaMultiplier = alpha,
                maxTextWidth = null,
            )
            if (senses != null) {
                val gloss = buildString {
                    senses.pos?.takeIf { it.isNotBlank() }?.let { append(it).append(' ') }
                    append(senses.text)
                }
                val glossRect = RectF(rect.left, wordBottom + GLOSS_GAP_DP * density, rect.right, rect.bottom)
                val glossPaint = textStyles.paint(CandidateTextStyleEngine.Role.GLOSS)
                val displayGloss = ellipsizeForCandidate(gloss, glossPaint, maxTextWidth)
                textStyles.drawReplacing(
                    canvas, displayGloss, glossRect, CandidateTextStyleEngine.Role.GLOSS,
                    eraseUnderlay = false,
                    alphaMultiplier = alpha,
                    maxTextWidth = Float.MAX_VALUE,
                )
            }
            canvas.restoreToCount(revealSave)
        }
        val size = CONTACT_MARK_DP * density
        candidates.forEachIndexed { index, candidate ->
            if (!candidate.contact) return@forEachIndexed
            val word = image.wordRect(index) ?: return@forEachIndexed
            if (word.right < scrollX || word.left > scrollX + viewWidth) return@forEachIndexed
            // 格子左右各有一截内边距，人头放在右边那截里、贴着上沿
            val cx = word.right - size * 0.75f
            val cy = word.top + shift + size * 0.85f
            PanelIcons.draw(canvas, PanelIcons.Icon.USER, cx, cy, size, markPaint)
        }
        applyLeftFade(canvas, scrollX, contentWidth)
        applyRightFade(canvas, scrollX, contentWidth, (top + shift).toFloat())
        canvas.restoreToCount(layer)
    }

    /** 左侧候选区保留固定内边距，并在内容进入视口时渐显；滚动后遮罩仍锚定在内容视口边缘。 */
    private fun applyLeftFade(canvas: Canvas, scrollX: Int, viewWidth: Int) {
        val fadeWidth = minOf(16f * density, viewWidth.toFloat()).coerceAtLeast(1f)
        // draw() 已将画布向右平移 leftInset；从 scrollX 开始，正好对应候选内容的可视左边缘。
        val left = scrollX.toFloat()
        val right = scrollX.toFloat() + viewWidth
        fadeShaderMatrix.reset()
        fadeShaderMatrix.setScale(fadeWidth, 1f)
        fadeShaderMatrix.postTranslate(left, 0f)
        leftFadeShader.setLocalMatrix(fadeShaderMatrix)
        leftFadePaint.shader = leftFadeShader
        canvas.drawRect(left, 0f, right, barHeight, leftFadePaint)
        leftFadePaint.shader = null
    }

    /** 右侧紧贴候选栏竖向分隔线渐隐，候选从分隔线方向进入时由透明逐渐显现。 */
    private fun applyRightFade(canvas: Canvas, scrollX: Int, viewWidth: Int, fadeTop: Float) {
        val fadeWidth = minOf(28f * density, viewWidth.toFloat()).coerceAtLeast(1f)
        val right = (scrollX + viewWidth).toFloat()
        val left = right - fadeWidth
        fadeShaderMatrix.reset()
        fadeShaderMatrix.setScale(fadeWidth, 1f)
        fadeShaderMatrix.postTranslate(left, 0f)
        rightFadeShader.setLocalMatrix(fadeShaderMatrix)
        leftFadePaint.shader = rightFadeShader
        canvas.drawRect(left, fadeTop.coerceIn(0f, barHeight), right, barHeight, leftFadePaint)
        leftFadePaint.shader = null
    }

    /** 单个候选在 fallback 布局里的格宽；每格独立测量，短词不会被最长词撑宽。 */
    private fun fallbackCellWidthFor(text: String): Float {
        val paint = textStyles.paint(CandidateTextStyleEngine.Role.CANDIDATE)
        val measured = paint.measureText(text) + 20f * density
        return measured.coerceIn(36f * density, 160f * density)
    }

    /** 布局快照暂不可用时，仍按候选数据绘制可见、可点击的候选。 */
    private fun fallbackWidth(): Float {
        var width = if (preedit.isNotEmpty()) 52f * density else 8f * density
        candidates.filter(::isDisplayableCandidate).forEach { candidate ->
            width += fallbackCellWidthFor(candidate.text)
        }
        return width + 8f * density
    }

    /** 用与正常 Rust 布局相同的动画器，为临时回退格建立目标；后续真实布局只更新目标坐标。 */
    private fun prepareFallbackAnimations() {
        if (fallbackAnimationsPrepared) return
        val targets = fallbackCandidateIndices.mapIndexedNotNull { slot, index ->
            val candidate = candidates.getOrNull(index) ?: return@mapIndexedNotNull null
            val cell = fallbackRects.getOrNull(slot) ?: return@mapIndexedNotNull null
            val wordRect = RectF(cell)
            val sense = glossesOf(candidate).firstOrNull()
            if (sense != null) wordRect.bottom = wordRect.top + wordRect.height() * 0.62f
            val role = when {
                isEmojiCandidate(index) -> CandidateTextStyleEngine.Role.EMOJI
                index == 0 -> CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                else -> CandidateTextStyleEngine.Role.CANDIDATE
            }
            val glosses = if (sense == null) emptyList() else {
                val gloss = buildString {
                    sense.pos?.takeIf { it.isNotBlank() }?.let { append(it).append(' ') }
                    append(sense.text)
                }
                if (gloss.isBlank()) emptyList() else listOf(
                    SpringGlossVisual(gloss, RectF(cell.left, wordRect.bottom + GLOSS_GAP_DP * density, cell.right, cell.bottom)),
                )
            }
            val visual = SpringCandidateVisual(candidate, wordRect, glosses, role)
            CandidateAnimator.Target(candidate.text, wordRect.centerX(), visual)
        }
        if (entryEffect in 0..6) {
            candidateAnimator.update(
                targets,
                effect = entryEffect,
                animateNew = animateCandidateDiff,
                forceStagger = preedit.isEmpty(),
                restartReused = preedit.isEmpty(),
            )
        } else candidateAnimator.clear()
        if (entryEffect in 12..14) {
            glyphMotion.setTextSize(candidateText.textSize); glyphMotion.setBarSize(fallbackWidth(), barHeight)
            glyphMotion.setCandidates(candidates.map { it.text }, fallbackCandidateIndices.mapIndexed { slot, _ -> fallbackRects[slot].left })
            entryAnimator.clear()
        } else if (entryEffect in 8..11) {
            entryAnimator.setEffect(entryEffect)
            entryAnimator.update(
                fallbackCandidateIndices.mapIndexed { slot, index ->
                    CandidateEntryTransitionAnimator.Item(index, candidates[index].text, RectF(fallbackRects[slot]).apply {
                        if (glossesOf(candidates[index]).firstOrNull() != null) {
                            bottom = top + height() * 0.62f
                        }
                    })
                },
                composingInput = preedit.isNotEmpty(),
            )
        } else entryAnimator.clear()
        fallbackAnimationsPrepared = true
    }

    /** 布局快照暂不可用时，仍绘制当前候选；文字、动画、选中框共用同一组回退矩形。 */
    private fun drawFallback(canvas: Canvas, scrollX: Int, viewWidth: Int, selectedIndex: Int, spotlightLightAt: ((Float) -> Float)?) {
        if (!transparentBackground) {
            fill.color = fallbackBackgroundColor
            canvas.drawRect(scrollX.toFloat(), 0f, (scrollX + viewWidth).toFloat(), barHeight, fill)
        }
        fallbackRects.clear()
        fallbackCandidateIndices.clear()
        val start = if (preedit.isNotEmpty()) 52f * density else 8f * density
        if (preedit.isNotEmpty()) {
            val preeditVerticalInset = (if (compactInsets) 2f else 4f) * density
            val preeditRect = RectF(8f * density, preeditVerticalInset, start - 4f * density, barHeight * 0.52f)
            if (preeditRect.right >= scrollX && preeditRect.left <= scrollX + viewWidth) {
                textStyles.drawReplacing(
                    canvas, preedit, preeditRect,
                    CandidateTextStyleEngine.Role.PREEDIT,
                    eraseUnderlay = false,
                )
            }
        }
        val candidateVerticalInset = (if (compactInsets) 2f else 4f) * density
        var left = start
        candidates.forEachIndexed { index, candidate ->
            if (!isDisplayableCandidate(candidate)) return@forEachIndexed
            val cellWidth = fallbackCellWidthFor(candidate.text)
            fallbackRects += RectF(
                left + density, candidateVerticalInset,
                left + cellWidth - density, barHeight - candidateVerticalInset,
            )
            fallbackCandidateIndices += index
            left += cellWidth
        }
        prepareFallbackAnimations()
        val frameNow = android.os.SystemClock.uptimeMillis()
        fallbackCandidateIndices.forEachIndexed { slot, index ->
            val candidate = candidates[index]
            val cell = fallbackRects[slot]
            if (cell.right < scrollX || cell.left > scrollX + viewWidth) return@forEachIndexed
            val sense = glossesOf(candidate).firstOrNull()
            val wordRect = RectF(cell).apply {
                if (sense != null) bottom = top + height() * 0.62f
            }
            val role = when {
                isEmojiCandidate(index) -> CandidateTextStyleEngine.Role.EMOJI
                index == 0 -> CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                else -> CandidateTextStyleEngine.Role.CANDIDATE
            }
            val revealSave = canvas.save()
            val occurrence = candidateTextOccurrence(index)
            val springTransform = if (entryEffect in 0..6) candidateAnimator.transform(candidate.text, occurrence) else null
            if (springTransform != null) applySpringTransform(canvas, wordRect, springTransform)
            else applyCandidateReveal(canvas, index, wordRect)
            val spotlightAlpha = if (selectedIndex >= 0 && index != selectedIndex) spotlightLightAt?.invoke(wordRect.centerX()) ?: 1f else 1f
            val alpha = ((springTransform?.let { (it.alpha * 255f).roundToInt() } ?: candidateRevealAlpha(index)) * spotlightAlpha.coerceIn(0f, 1f)).roundToInt()
            val transitioned = entryEffect in 8..11 && entryAnimator.drawCandidate(
                canvas, index, candidate.text, wordRect, role, textStyles,
                Float.MAX_VALUE, selectedIndex = selectedIndex, now = frameNow,
            )
            if (!transitioned && entryEffect !in 12..14) {
                textStyles.drawReplacing(
                    canvas, candidate.text, wordRect, role,
                    eraseUnderlay = false, alphaMultiplier = alpha,
                    maxTextWidth = null,
                )
            }
            if (sense != null) {
                val gloss = buildString {
                    sense.pos?.takeIf { it.isNotBlank() }?.let { append(it).append(' ') }
                    append(sense.text)
                }
                if (gloss.isNotBlank()) {
                    textStyles.drawReplacing(
                        canvas, gloss, RectF(cell.left, wordRect.bottom + GLOSS_GAP_DP * density, cell.right, cell.bottom),
                        CandidateTextStyleEngine.Role.GLOSS,
                        eraseUnderlay = false, alphaMultiplier = alpha,
                    )
                }
            }
            canvas.restoreToCount(revealSave)
        }
        if (entryEffect in 12..14 && fallbackCandidateIndices.isNotEmpty()) {
            val first = fallbackRects.firstOrNull()
            if (first != null) {
                val p = textStyles.paint(CandidateTextStyleEngine.Role.CANDIDATE); val fm=p.fontMetrics
                val baseline=first.centerY()-(fm.ascent+fm.descent)/2f
                glyphMotion.draw(canvas, baseline, paintProvider = { i ->
                    val role = when {
                        i == selectedIndex -> CandidateTextStyleEngine.Role.SELECTED
                        i == 0 -> CandidateTextStyleEngine.Role.FIRST_CANDIDATE
                        else -> CandidateTextStyleEngine.Role.CANDIDATE
                    }
                    textStyles.paint(role)
                })
            }
        }
        // 布局暂缺时也保留通讯录标记；使用与触摸命中相同的回退候选矩形。
        val markerSize = CONTACT_MARK_DP * density
        candidates.forEachIndexed { index, candidate ->
            if (!candidate.contact) return@forEachIndexed
            val rectIndex = fallbackCandidateIndices.indexOf(index)
            val word = fallbackRects.getOrNull(rectIndex) ?: return@forEachIndexed
            if (word.right < scrollX || word.left > scrollX + viewWidth) return@forEachIndexed
            val cx = word.right - markerSize * 0.75f
            val cy = word.top + markerSize * 0.85f
            PanelIcons.draw(canvas, PanelIcons.Icon.USER, cx - scrollX, cy, markerSize, markPaint)
        }
    }
    private companion object {
        const val GLOSS_GAP_DP = 2f
        const val EXTRA_START_GAP_DP = 12f
        const val EXTRA_GAP_DP = 4f
        const val EXTRA_SIDE_PADDING_DP = 4f
        const val EXTRA_HORIZONTAL_PADDING_DP = EXTRA_SIDE_PADDING_DP * 2f
        const val EXTRA_MIN_WIDTH_DP = 42f
        const val EXTRA_MAX_WIDTH_DP = 420f
        const val TEXT_FADE_DURATION_MS = 220L
        const val CANDIDATE_REVEAL_STAGGER_MS = 58L
        const val CANDIDATE_REVEAL_OFFSET_DP = 9f
        /** 人头标记多大（dp）：比译文字号小一点，不抢候选字。 */
        const val CONTACT_MARK_DP = 11f
    }
}
