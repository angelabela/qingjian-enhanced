package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.BlurMaskFilter
import android.graphics.RectF
import android.os.SystemClock
import android.text.TextPaint
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.exp
import kotlin.math.abs

/**
 * Short candidate text transitions. Visual-only: the source layout and all hit rectangles remain untouched.
 * Effects 8/9 transition changed text at the same slot; effect 10 follows identical words between slots.
 */
internal class CandidateEntryTransitionAnimator(private val density: Float) {
    data class Item(val index: Int, val text: String, val rect: RectF)

    private data class Track(
        val previousText: String?,
        val fromRect: RectF,
        val toRect: RectF,
        var startedAt: Long,
        val duration: Long,
        val matchedElement: Boolean,
        /** BOUNCY 输入过程中同槽位的前缀增长：短淡入，避免每个拼音中间态整词重新弹跳。 */
        val prefixRefresh: Boolean = false,
        val animationDuration: Long = duration,
        val staggerStepMs: Float = 0f,
    ) {
        fun startIfNeeded(now: Long) {
            if (startedAt == 0L) startedAt = now
        }

        fun rawProgress(now: Long): Float =
            if (startedAt == 0L) 0f else ((now - startedAt).toFloat() / duration).coerceIn(0f, 1f)
    }

    private var previousItems: List<Item> = emptyList()
    private val tracks = HashMap<Int, Track>()
    private val scratch = RectF()
    private var lastUpdateAt = 0L

    private fun currentRect(track: Track, now: Long, out: RectF): RectF {
        val p = ease(track.rawProgress(now))
        out.set(
            lerp(track.fromRect.left, track.toRect.left, p),
            lerp(track.fromRect.top, track.toRect.top, p),
            lerp(track.fromRect.right, track.toRect.right, p),
            lerp(track.fromRect.bottom, track.toRect.bottom, p),
        )
        return out
    }

    private fun rectDistanceSquared(a: RectF, b: RectF): Float {
        val dx = a.centerX() - b.centerX()
        val dy = a.centerY() - b.centerY()
        return dx * dx + dy * dy
    }

    fun update(items: List<Item>, now: Long = SystemClock.uptimeMillis(), composingInput: Boolean = false) {
        val gap = if (lastUpdateAt == 0L) Long.MAX_VALUE else now - lastUpdateAt
        val baseDuration = when {
            activeEffect == EFFECT_SPEED_TICK && gap < FAST_INPUT_SKIP_MS -> SPEED_FAST_DURATION_MS
            activeEffect == EFFECT_SPEED_TICK -> SPEED_DURATION_MS
            activeEffect in EFFECT_CRISP..EFFECT_FLUID && composingInput -> STYLE_COMPOSING_DURATION_MS
            activeEffect in EFFECT_CRISP..EFFECT_FLUID && gap < FAST_INPUT_SKIP_MS -> STYLE_FAST_DURATION_MS
            activeEffect in EFFECT_CRISP..EFFECT_FLUID -> STYLE_DURATION_MS
            gap < FAST_INPUT_SKIP_MS -> FAST_INPUT_DURATION_MS
            else -> DURATION_MS
        }
        // CRISP/BOUNCY/FLUID 按候选序号错峰，track 生命周期也要覆盖最后一项的入场延迟。
        // 否则前面的候选已经结束、后面的还没弹完时，Animator 会提前回收轨迹，
        // 绘制循环中断，用户看到逐字/逐段静态与残影交替。
        val staggerStepMs = when (activeEffect) {
            EFFECT_CRISP -> if (composingInput) 20L else 28L
            EFFECT_BOUNCY -> if (composingInput) 22L else 30L
            EFFECT_FLUID -> if (composingInput) 32L else 45L
            else -> 0L
        }
        val animationDuration = baseDuration + if (activeEffect == EFFECT_FLUID) {
            if (composingInput) 35L else 45L
        } else 0L
        val staggerPad = if (activeEffect in EFFECT_CRISP..EFFECT_FLUID) {
            (items.size - 1).coerceAtLeast(0) * staggerStepMs
        } else 0L
        val duration = animationDuration + staggerPad
        val runningTracks = tracks.toMap()
        tracks.clear()
        if (previousItems.isEmpty() && items.isNotEmpty()) {
            // 第一帧候选可能来自无拼音的连续联想；没有旧布局时仍让新词从轻微位移/透明状态进入。
            items.forEach { item ->
                val from = RectF(item.rect).apply { offset(0f, 5f * density) }
                tracks[item.index] = Track(
                    previousText = null,
                    fromRect = from,
                    toRect = RectF(item.rect),
                    startedAt = 0L,
                    duration = duration,
                    matchedElement = false,
                    animationDuration = animationDuration,
                    staggerStepMs = staggerStepMs.toFloat(),
                )
            }
        } else if (previousItems.isNotEmpty() && activeEffect == EFFECT_SPEED_TICK) {
            // 先按整词匹配：词序变化只沿用旧词，不触发逐字重播。
            val claimed = BooleanArray(previousItems.size)
            val matchedOld = IntArray(items.size) { -1 }
            items.forEachIndexed { i, item ->
                val j = previousItems.indices.firstOrNull { !claimed[it] && previousItems[it].text == item.text }
                if (j != null) { matchedOld[i] = j; claimed[j] = true }
            }
            // 剩余候选按字形公共度匹配，给部分替换的词提供旧字基线。
            items.forEachIndexed { i, item ->
                if (matchedOld[i] >= 0) return@forEachIndexed
                val newChars = splitGlyphs(item.text)
                val j = previousItems.indices.filter { !claimed[it] }
                    .maxByOrNull { commonGlyphCount(splitGlyphs(previousItems[it].text), newChars) * 100 - kotlin.math.abs(it - i) }
                if (j != null && commonGlyphCount(splitGlyphs(previousItems[j].text), newChars) > 0) {
                    matchedOld[i] = j; claimed[j] = true
                }
            }
            items.forEachIndexed { i, item ->
                val j = matchedOld[i]
                if (j < 0) {
                    tracks[item.index] = Track(null, RectF(item.rect), RectF(item.rect), 0L, duration, false, animationDuration = animationDuration, staggerStepMs = staggerStepMs.toFloat())
                } else if (previousItems[j].text != item.text) {
                    tracks[item.index] = Track(previousItems[j].text, RectF(previousItems[j].rect), RectF(item.rect), 0L, duration, false, animationDuration = animationDuration, staggerStepMs = staggerStepMs.toFloat())
                }
            }
        } else if (previousItems.isNotEmpty()) {
            items.forEach { item ->
                val atIndex = previousItems.firstOrNull { it.index == item.index }
                val matched = previousItems.asSequence()
                    .filter { it.text == item.text }
                    .minByOrNull { rectDistanceSquared(it.rect, item.rect) }
                if (EFFECT_SHARED_ELEMENT == activeEffect) {
                    if (matched != null) {
                        val running = runningTracks[matched.index]
                        val from = if (running != null && running.matchedElement) {
                            RectF(currentRect(running, now, scratch))
                        } else {
                            RectF(matched.rect)
                        }
                        if (!sameRect(from, item.rect)) {
                            tracks[item.index] = Track(
                                previousText = null,
                                fromRect = from,
                                toRect = RectF(item.rect),
                                startedAt = 0L,
                                duration = duration,
                                matchedElement = true,
                            )
                        }
                    } else {
                        tracks[item.index] = Track(
                            previousText = atIndex?.text,
                            fromRect = RectF(atIndex?.rect ?: item.rect),
                            toRect = RectF(item.rect),
                            startedAt = 0L,
                            duration = duration,
                            matchedElement = false,
                        )
                    }
                } else if (atIndex?.text != item.text) {
                    val oldText = atIndex?.text.orEmpty()
                    val rapidPrefixGrowth = activeEffect == EFFECT_BOUNCY &&
                        gap < PREFIX_REFRESH_WINDOW_MS &&
                        oldText.isNotEmpty() && item.text.startsWith(oldText)
                    // BOUNCY 连续拼写时，ni→nin→ning 等中间态不再每次从 0 整词果冻弹跳；
                    // 只做短淡入。真正候选组变化/新词仍走完整错峰果冻入场。
                    tracks[item.index] = Track(
                        previousText = if (rapidPrefixGrowth) null else atIndex?.text,
                        fromRect = RectF(atIndex?.rect ?: item.rect),
                        toRect = RectF(item.rect),
                        startedAt = 0L,
                        duration = if (rapidPrefixGrowth) PREFIX_REFRESH_DURATION_MS else duration,
                        matchedElement = false,
                        prefixRefresh = rapidPrefixGrowth,
                        animationDuration = if (rapidPrefixGrowth) PREFIX_REFRESH_DURATION_MS else animationDuration,
                        staggerStepMs = staggerStepMs.toFloat(),
                    )
                } else {
                    // 候选布局会在输入过程中高频更新（光标、测量、滚动、选中态等）。
                    // update() 每帧先清空 tracks；若只保留“文字刚变化”的轨迹，
                    // 下一次相同候选布局更新就会把仍在播放的入场动画抹掉。
                    // 同一槽位、同一文本时延续尚未完成的轨迹，直到自然结束。
                    runningTracks[item.index]?.takeIf { it.rawProgress(now) < 1f }?.let { running ->
                        tracks[item.index] = running
                    }
                }
            }
        }
        previousItems = items.map { it.copy(rect = RectF(it.rect)) }
        lastUpdateAt = now
    }

    private var activeEffect: Int = EFFECT_BLUR_FADE

    /** 当前候选文字在共享元素转场中的实际绘制矩形；选中框据此复用同一轨迹。 */
    fun visualRect(index: Int, now: Long = SystemClock.uptimeMillis()): RectF? {
        val track = tracks[index] ?: return null
        track.startIfNeeded(now)
        if (track.rawProgress(now) >= 1f) return null
        val current = if (track.matchedElement) currentRect(track, now, scratch) else track.toRect
        return RectF(current)
    }

    fun setEffect(effect: Int) {
        val next = effect.coerceIn(EFFECT_BLUR_FADE, EFFECT_FLUID)
        // CandidateStrip.paint 可能因重绘重复设置同一个效果；相同配置不能清空正在播放的轨迹。
        if (activeEffect == next) return
        activeEffect = next
        tracks.clear()
    }

    fun drawCandidate(
        canvas: Canvas,
        index: Int,
        text: String,
        rect: RectF,
        role: CandidateTextStyleEngine.Role,
        styles: CandidateTextStyleEngine,
        maxTextWidth: Float,
        selectedIndex: Int = 0,
        now: Long = SystemClock.uptimeMillis(),
    ): Boolean {
        val track = tracks[index] ?: return false
        track.startIfNeeded(now)
        val raw = track.rawProgress(now)
        if (raw >= 1f) return false
        val progress = smooth(raw)
        when (activeEffect) {
            EFFECT_CRISP -> drawWaterfallFlip(canvas, track, index, text, rect, role, styles, maxTextWidth, raw, selectedIndex)
            EFFECT_BOUNCY -> if (track.prefixRefresh) {
                // 同槽位快速前缀增长只淡入新候选，避免输入过程中的每个字符都引发整词形变。
                styles.drawReplacing(canvas, text, rect, role, eraseUnderlay = false,
                    alphaMultiplier = (255f * smooth(raw)).roundToInt(), maxTextWidth = maxTextWidth)
            } else drawWaterfallJelly(canvas, track, index, text, rect, role, styles, maxTextWidth, raw, selectedIndex)
            EFFECT_FLUID -> drawFluidEntry(canvas, track, index, text, rect, role, styles, maxTextWidth, raw, selectedIndex)
            EFFECT_BLUR_FADE -> {
                val blur = 1.25f * density
                if (index == 0) {
                    track.previousText?.takeIf { it.isNotEmpty() }?.let { old ->
                        styles.drawReplacing(
                            canvas, old, rect, role, eraseUnderlay = false,
                            alphaMultiplier = (255f * (1f - progress)).roundToInt(),
                            maxTextWidth = maxTextWidth,
                            blurRadiusPx = progress * blur,
                        )
                    }
                    styles.drawReplacing(
                        canvas, text, rect, role, eraseUnderlay = false,
                        alphaMultiplier = (255f * progress).roundToInt(),
                        maxTextWidth = maxTextWidth,
                        blurRadiusPx = (1f - progress) * blur,
                    )
                } else {
                    styles.drawReplacing(
                        canvas, text, rect, role, eraseUnderlay = false,
                        alphaMultiplier = (255f * progress).roundToInt(),
                        maxTextWidth = maxTextWidth,
                        blurRadiusPx = (1f - progress) * 0.45f * density,
                    )
                }
            }
            EFFECT_CHARACTER_FLIP -> {
                if (index == 0) {
                    drawCharacterFlip(canvas, track.previousText, text, rect, styles.paint(role), maxTextWidth, raw)
                } else {
                    styles.drawReplacing(canvas, text, rect, role, eraseUnderlay = false,
                        alphaMultiplier = (255f * progress).roundToInt(), maxTextWidth = maxTextWidth)
                }
            }
            EFFECT_SPEED_TICK -> {
                drawMorphTransition(canvas, track, text, rect, role, styles, maxTextWidth, raw)
            }
            EFFECT_SHARED_ELEMENT -> {
                val from = track.fromRect
                val to = track.toRect
                val moving = currentRect(track, now, scratch)
                if (!track.matchedElement) {
                    track.previousText?.takeIf { it.isNotEmpty() }?.let { old ->
                        val oldAlpha = (255f * (1f - (progress * 1.8f).coerceAtMost(1f))).roundToInt()
                        styles.drawReplacing(canvas, old, from, role, eraseUnderlay = false,
                            alphaMultiplier = oldAlpha, maxTextWidth = maxTextWidth)
                    }
                }
                val target = if (track.matchedElement) moving else to
                // Keep glyph edges crisp: shared-element motion uses position and alpha only.
                val save = canvas.save()
                styles.drawReplacing(
                    canvas, text, target, role, eraseUnderlay = false,
                    alphaMultiplier = if (track.matchedElement) 255 else if (index == 0) {
                        (255f * smooth((progress * 1.4f).coerceAtMost(1f))).roundToInt()
                    } else (255f * progress).roundToInt(),
                    maxTextWidth = maxTextWidth,
                )
                canvas.restoreToCount(save)
            }
        }
        return true
    }

    /**
     * 逐字形变转场：按 LCS 保留相同字形并平滑移位，新字从上方模糊淡入，
     * 被替换字向下淡出。文字由 CandidateTextStyleEngine 提供 Paint，
     * 因此候选文字面板的颜色、字号、字重/文字预设均实时生效。
     */
    /** CRISP: staggered waterfall entrance with vertical 3D-style flip. */
    private fun drawWaterfallFlip(canvas: Canvas, track: Track, index: Int, text: String, rect: RectF,
        role: CandidateTextStyleEngine.Role, styles: CandidateTextStyleEngine, maxTextWidth: Float, raw: Float, selectedIndex: Int) {
        val p = staggered(raw, index, selectedIndex, track.animationDuration, track.staggerStepMs)
        val old = track.previousText.orEmpty()
        if (old.isNotEmpty()) drawTransformed(canvas, rect, old, role, styles, maxTextWidth,
            (255f * (1f - smooth(p))).roundToInt(), sy = abs(cos(smooth(p) * Math.PI / 2.0)).toFloat().coerceAtLeast(0.025f))
        val enter = smooth(p)
        drawTransformed(canvas, rect, text, role, styles, maxTextWidth, (255f * enter).roundToInt(),
            sy = abs(cos((1f - enter) * Math.PI / 2.0)).toFloat().coerceAtLeast(0.025f))
    }

    /** BOUNCY: waterfall stagger with elastic jelly overshoot; hit rectangles remain fixed. */
    private fun drawWaterfallJelly(canvas: Canvas, track: Track, index: Int, text: String, rect: RectF,
        role: CandidateTextStyleEngine.Role, styles: CandidateTextStyleEngine, maxTextWidth: Float, raw: Float, selectedIndex: Int) {
        val p = staggered(raw, index, selectedIndex, track.animationDuration, track.staggerStepMs)
        val spring = jellySpring(p)
        val alpha = smooth((p / 0.28f).coerceIn(0f, 1f))
        val wobble = if (p >= 1f) 0f else 0.22f * exp(-7f * p) * sin(23f * p)
        drawTransformed(canvas, rect, text, role, styles, maxTextWidth, (255f * alpha).roundToInt(),
            sx = (0.72f + 0.28f * spring) * (1f + wobble),
            sy = (0.55f + 0.45f * spring) * (1f - wobble),
            dy = (1f - spring) * rect.height() * 0.35f)
    }

    /** FLUID: selected candidate unfolds first, others diffuse and sharpen from blur. */
    private fun drawFluidEntry(canvas: Canvas, track: Track, index: Int, text: String, rect: RectF,
        role: CandidateTextStyleEngine.Role, styles: CandidateTextStyleEngine, maxTextWidth: Float, raw: Float, selectedIndex: Int) {
        val primary = index == selectedIndex
        val p = staggered(raw, index, selectedIndex, track.animationDuration, track.staggerStepMs)
        val alpha = smooth((p / 0.42f).coerceIn(0f, 1f))
        val sx = if (primary) 0.62f + 0.38f * smooth(p) else 0.68f + 0.32f * smooth(p)
        val paint = styles.paint(role)
        val previousMask = paint.maskFilter
        val blur = (1f - alpha) * 1.15f * density
        paint.maskFilter = if (blur > 0.5f) BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL) else null
        drawTransformed(canvas, rect, text, role, styles, maxTextWidth, (255f * alpha).roundToInt(), sx = sx, sy = 0.88f + 0.12f * smooth(p))
        paint.maskFilter = previousMask
    }

    private fun staggered(raw: Float, index: Int, selectedIndex: Int, duration: Long, staggerMs: Float): Float {
        val order = if (index == selectedIndex) 0 else index + 1
        val delay = (order.coerceAtLeast(0) * staggerMs).coerceAtMost(duration * 0.72f)
        return ((raw * duration - delay) / (duration - delay).coerceAtLeast(1f)).coerceIn(0f, 1f)
    }

    private fun drawTransformed(canvas: Canvas, rect: RectF, text: String, role: CandidateTextStyleEngine.Role,
        styles: CandidateTextStyleEngine, maxTextWidth: Float, alpha: Int,
        sx: Float = 1f, sy: Float = 1f, dy: Float = 0f) {
        if (alpha <= 0) return
        val save = canvas.save()
        canvas.translate(rect.centerX(), rect.centerY() + dy)
        canvas.scale(sx, sy)
        canvas.translate(-rect.centerX(), -rect.centerY())
        styles.drawReplacing(canvas, text, rect, role, eraseUnderlay = false, alphaMultiplier = alpha, maxTextWidth = maxTextWidth)
        canvas.restoreToCount(save)
    }

    private fun jellySpring(t: Float): Float {
        val u = t.coerceIn(0f, 1f)
        return if (u >= 1f) 1f else 1f - exp(-8f * u) * cos(18f * u)
    }

    private fun drawMorphTransition(
        canvas: Canvas,
        track: Track,
        text: String,
        rect: RectF,
        role: CandidateTextStyleEngine.Role,
        styles: CandidateTextStyleEngine,
        maxTextWidth: Float,
        raw: Float,
    ) {
        val paint = styles.paint(role)
        val current = text.codePoints().toArray().map { String(Character.toChars(it)) }
        val previous = track.previousText.orEmpty().codePoints().toArray().map { String(Character.toChars(it)) }
        val oldSize = paint.textSize
        val oldAlpha = paint.alpha
        val oldAlign = paint.textAlign
        val oldMask = paint.maskFilter
        paint.textAlign = android.graphics.Paint.Align.LEFT
        paint.maskFilter = null

        // Keep the candidate's configured text size and fit behavior; only animate glyphs.
        val widths = current.map { paint.measureText(it) }
        val oldWidths = previous.map { paint.measureText(it) }
        val currentWidth = widths.sum()
        val oldWidth = oldWidths.sum()
        val currentStart = rect.centerX() - currentWidth / 2f
        val oldStart = rect.centerX() - oldWidth / 2f
        val metrics = paint.fontMetrics
        val baseline = rect.centerY() - (metrics.ascent + metrics.descent) / 2f
        val lcs = Array(previous.size + 1) { IntArray(current.size + 1) }
        for (i in previous.indices.reversed()) for (j in current.indices.reversed()) {
            lcs[i][j] = if (previous[i] == current[j]) lcs[i + 1][j + 1] + 1
                else max(lcs[i + 1][j], lcs[i][j + 1])
        }
        val matches = HashMap<Int, Int>()
        var i = 0
        var j = 0
        while (i < previous.size && j < current.size) {
            if (previous[i] == current[j]) {
                matches[j] = i
                i++; j++
            } else if (lcs[i + 1][j] >= lcs[i][j + 1]) i++ else j++
        }

        val saveClip = canvas.save()
        canvas.clipRect(rect)
        var x = currentStart
        current.forEachIndexed { index, glyph ->
            val width = widths[index]
            val oldIndex = matches[index]
            val delay = index * 50f
            val t = ((raw * MORPH_DURATION_MS - delay) / (MORPH_DURATION_MS - delay)).coerceIn(0f, 1f)
            val p = if (t >= 1f) 1f else morphSpring(t)
            val clarity = ((t * MORPH_CLARITY_MS / 380f).coerceIn(0f, 1f)).let { it * it * (3f - 2f * it) }
            if (oldIndex != null) {
                val oldX = oldStart + oldWidths.take(oldIndex).sum()
                val gx = oldX + (x - oldX) * p
                paint.alpha = oldAlpha
                canvas.drawText(glyph, gx, baseline, paint)
            } else {
                val alpha = clarity.coerceIn(0f, 1f)
                if (alpha > 0.01f) {
                    val blur = (1f - alpha) * oldSize * 0.22f
                    paint.alpha = (oldAlpha * alpha).toInt()
                    paint.maskFilter = if (blur > 0.5f) BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL) else null
                    val dy = -(1f - p) * oldSize * 0.55f
                    val scale = 0.4f + 0.6f * p
                    val gx = x
                    canvas.save()
                    canvas.scale(scale, scale, gx + width / 2f, baseline - oldSize * 0.35f + dy)
                    canvas.drawText(glyph, gx, baseline + dy, paint)
                    canvas.restore()
                    paint.maskFilter = null
                }
            }
            x += width
        }

        // Removed/replaced glyphs continue downward and blur out, staggered just like the uploaded source.
        var oldX = oldStart
        previous.forEachIndexed { index, glyph ->
            if (index !in matches.values) {
                val delay = index * 50f
                val t = ((raw * LEAVE_DURATION_MS - delay) / (LEAVE_DURATION_MS - delay)).coerceIn(0f, 1f)
                val p = if (t >= 1f) 1f else morphSpring(t)
                val alpha = (1f - p).coerceIn(0f, 1f)
                if (alpha > 0.01f) {
                    val blur = p * oldSize * 0.18f
                    paint.alpha = (oldAlpha * alpha).toInt()
                    paint.maskFilter = if (blur > 0.5f) BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL) else null
                    val dy = p * oldSize * 0.6f
                    val scale = 1f - 0.5f * p
                    canvas.save()
                    canvas.scale(scale, scale, oldX + oldWidths[index] / 2f, baseline + dy - oldSize * 0.35f)
                    canvas.drawText(glyph, oldX, baseline + dy, paint)
                    canvas.restore()
                    paint.maskFilter = null
                }
            }
            oldX += oldWidths[index]
        }
        canvas.restoreToCount(saveClip)
        paint.textSize = oldSize
        paint.alpha = oldAlpha
        paint.textAlign = oldAlign
        paint.maskFilter = oldMask
    }

    private fun morphSpring(t: Float): Float {
        val zeta = 0.72f
        val omega = 20f
        val wd = omega * kotlin.math.sqrt(1f - zeta * zeta)
        return 1f - exp(-zeta * omega * t) *
            (cos(wd * t) + zeta * omega / wd * sin(wd * t))
    }

    private fun drawCharacterFlip(
        canvas: Canvas,
        previous: String?,
        current: String,
        rect: RectF,
        paint: TextPaint,
        maxTextWidth: Float,
        rawProgress: Float,
    ) {
        val oldSize = paint.textSize
        val oldAlpha = paint.alpha
        val oldMask = paint.maskFilter
        val oldAlign = paint.textAlign
        val oldText = previous.orEmpty()
        val newChars = current.codePoints().toArray().map { String(Character.toChars(it)) }
        val oldChars = oldText.codePoints().toArray().map { String(Character.toChars(it)) }
        val maxWidth = min(rect.width() - 2f * density, maxTextWidth).coerceAtLeast(1f)
        val widest = max(paint.measureText(current), paint.measureText(oldText)).coerceAtLeast(1f)
        val metricsBefore = paint.fontMetrics
        val height = (rect.height() - 2f * density).coerceAtLeast(1f)
        val fit = min(1f, min(maxWidth / widest, height / (metricsBefore.descent - metricsBefore.ascent).coerceAtLeast(1f)))
        paint.textSize = oldSize * fit
        paint.textAlign = android.graphics.Paint.Align.CENTER
        paint.maskFilter = null
        val metrics = paint.fontMetrics
        val centerY = rect.centerY()
        val baseline = centerY - (metrics.ascent + metrics.descent) / 2f
        val prefix = commonPrefix(oldChars, newChars)
        val suffix = commonSuffix(oldChars, newChars, prefix)
        val save = canvas.save()
        canvas.clipRect(rect)
        val baseAlpha = oldAlpha
        // Unchanged prefix/suffix are redrawn in place without flipping.
        drawStableCharacters(canvas, newChars, 0, prefix, rect.centerX(), baseline, paint, baseAlpha)
        drawStableCharacters(canvas, newChars, newChars.size - suffix, newChars.size, rect.centerX(), baseline, paint, baseAlpha)
        // Only the changed characters turn over. A tiny per-character offset keeps the motion readable.
        drawFlippingCharacters(canvas, oldChars, prefix, oldChars.size - suffix, rect.centerX(), baseline, centerY, paint, baseAlpha, rawProgress, entering = false)
        drawFlippingCharacters(canvas, newChars, prefix, newChars.size - suffix, rect.centerX(), baseline, centerY, paint, baseAlpha, rawProgress, entering = true)
        canvas.restoreToCount(save)
        paint.textSize = oldSize
        paint.alpha = oldAlpha
        paint.maskFilter = oldMask
        paint.textAlign = oldAlign
    }

    private fun drawStableCharacters(
        canvas: Canvas, chars: List<String>, start: Int, end: Int, centerX: Float,
        baseline: Float, paint: TextPaint, alpha: Int,
    ) {
        if (start >= end) return
        val widths = chars.map { paint.measureText(it) }
        val total = widths.sum()
        var x = centerX - total / 2f
        for (i in chars.indices) {
            val width = widths[i]
            if (i in start until end) {
                paint.alpha = alpha
                canvas.drawText(chars[i], x + width / 2f, baseline, paint)
            }
            x += width
        }
    }

    private fun drawFlippingCharacters(
        canvas: Canvas, chars: List<String>, start: Int, end: Int, centerX: Float,
        baseline: Float, centerY: Float, paint: TextPaint, baseAlpha: Int,
        rawProgress: Float, entering: Boolean,
    ) {
        if (start >= end) return
        val widths = chars.map { paint.measureText(it) }
        val total = widths.sum()
        var x = centerX - total / 2f
        for (i in chars.indices) {
            val width = widths[i]
            if (i in start until end) {
                val delay = min(0.06f, (i - start) * 0.012f)
                val p = ((rawProgress - delay) / (1f - delay)).coerceIn(0f, 1f)
                val alpha = if (entering) p else 1f - p
                if (alpha > 0.01f) {
                    val fold = if (entering) sin(p * Math.PI / 2.0).toFloat() else cos(p * Math.PI / 2.0).toFloat()
                    val charX = x + width / 2f
                    val save = canvas.save()
                    canvas.translate(charX, centerY)
                    canvas.scale(1f, fold.coerceAtLeast(0.025f))
                    canvas.translate(-charX, -centerY)
                    paint.alpha = (baseAlpha * alpha).roundToInt()
                    canvas.drawText(chars[i], charX, baseline, paint)
                    canvas.restoreToCount(save)
                }
            }
            x += width
        }
    }

    fun advance(now: Long = SystemClock.uptimeMillis()): Boolean {
        tracks.entries.removeAll { (_, track) -> track.startedAt != 0L && track.rawProgress(now) >= 1f }
        return isRunning(now)
    }

    fun isRunning(now: Long = SystemClock.uptimeMillis()): Boolean =
        tracks.values.any { it.startedAt == 0L || it.rawProgress(now) < 1f }

    fun clear() {
        tracks.clear()
        previousItems = emptyList()
        lastUpdateAt = 0L
    }

    private fun sameRect(a: RectF, b: RectF): Boolean =
        kotlin.math.abs(a.left - b.left) < 1f && kotlin.math.abs(a.top - b.top) < 1f &&
            kotlin.math.abs(a.right - b.right) < 1f && kotlin.math.abs(a.bottom - b.bottom) < 1f

    private fun commonPrefix(a: List<String>, b: List<String>): Int {
        var i = 0
        while (i < a.size && i < b.size && a[i] == b[i]) i++
        return i
    }

    private fun commonSuffix(a: List<String>, b: List<String>, prefix: Int): Int {
        var i = 0
        while (i < a.size - prefix && i < b.size - prefix &&
            a[a.lastIndex - i] == b[b.lastIndex - i]) i++
        return i
    }

    private fun splitGlyphs(text: String): List<String> = text.codePoints().toArray().map { String(Character.toChars(it)) }
    private fun commonGlyphCount(a: List<String>, b: List<String>): Int {
        val dp = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else max(dp[i + 1][j], dp[i][j + 1])
        }
        return dp[0][0]
    }
    private fun smooth(value: Float): Float = value * value * (3f - 2f * value)
    private fun ease(value: Float): Float {
        val u = 1f - value
        return 1f - u * u * u
    }
    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private companion object {
        const val DURATION_MS = 185L
        const val FAST_INPUT_SKIP_MS = 82L
        const val FAST_INPUT_DURATION_MS = 110L
        const val EFFECT_BLUR_FADE = 8
        const val EFFECT_CHARACTER_FLIP = 9
        const val EFFECT_SHARED_ELEMENT = 10
        const val EFFECT_SPEED_TICK = 11
        const val EFFECT_CRISP = 12
        const val EFFECT_BOUNCY = 13
        const val EFFECT_FLUID = 14
        const val STYLE_DURATION_MS = 420L
        const val STYLE_FAST_DURATION_MS = 260L
        const val STYLE_COMPOSING_DURATION_MS = 330L
        const val PREFIX_REFRESH_WINDOW_MS = 100L
        const val PREFIX_REFRESH_DURATION_MS = 115L
        const val SPEED_DURATION_MS = 220L
        const val SPEED_FAST_DURATION_MS = 130L
        const val MORPH_DURATION_MS = 650f
        const val MORPH_CLARITY_MS = 380f
        const val LEAVE_DURATION_MS = 280f
    }
}
