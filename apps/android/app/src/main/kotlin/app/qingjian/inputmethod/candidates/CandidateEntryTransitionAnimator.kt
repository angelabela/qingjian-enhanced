package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.text.TextPaint
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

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

    fun update(items: List<Item>, now: Long = SystemClock.uptimeMillis()) {
        val gap = if (lastUpdateAt == 0L) Long.MAX_VALUE else now - lastUpdateAt
        val duration = when {
            activeEffect == EFFECT_SPEED_TICK && gap < FAST_INPUT_SKIP_MS -> SPEED_FAST_DURATION_MS
            activeEffect == EFFECT_SPEED_TICK -> SPEED_DURATION_MS
            gap < FAST_INPUT_SKIP_MS -> FAST_INPUT_DURATION_MS
            else -> DURATION_MS
        }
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
                )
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
                    tracks[item.index] = Track(
                        previousText = atIndex?.text,
                        fromRect = RectF(atIndex?.rect ?: item.rect),
                        toRect = RectF(item.rect),
                        startedAt = 0L,
                        duration = duration,
                        matchedElement = false,
                    )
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
        val next = effect.coerceIn(EFFECT_BLUR_FADE, EFFECT_SPEED_TICK)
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
        now: Long = SystemClock.uptimeMillis(),
    ): Boolean {
        val track = tracks[index] ?: return false
        track.startIfNeeded(now)
        val raw = track.rawProgress(now)
        if (raw >= 1f) return false
        val progress = smooth(raw)
        when (activeEffect) {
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
                drawSpeedTick(canvas, track, text, rect, role, styles, maxTextWidth, progress, raw)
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
     * 网速跳动：像实时 HUD 数值翻页。旧候选向上滚出，新候选从下方弹入，
     * 中段有短促的纵向压缩/回弹，并带一条扫描亮带；不改布局与 hit rect。
     */
    private fun drawSpeedTick(
        canvas: Canvas, track: Track, text: String, rect: RectF,
        role: CandidateTextStyleEngine.Role, styles: CandidateTextStyleEngine,
        maxTextWidth: Float, progress: Float, raw: Float,
    ) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val clip = canvas.save()
        canvas.clipRect(rect)
        val old = track.previousText?.takeIf { it.isNotEmpty() && it != text }
        if (old != null) {
            val oldT = smooth((progress / 0.62f).coerceIn(0f, 1f))
            val oldY = -rect.height() * 0.88f * oldT
            val oldScaleY = lerp(1f, 0.72f, oldT)
            val oldAlpha = (255f * (1f - oldT)).roundToInt().coerceIn(0, 255)
            if (oldAlpha > 2) {
                val save = canvas.save()
                canvas.translate(0f, oldY)
                canvas.scale(1.02f, oldScaleY, cx, cy + oldY)
                styles.drawReplacing(canvas, old, rect, role, eraseUnderlay = false,
                    alphaMultiplier = oldAlpha, maxTextWidth = maxTextWidth)
                canvas.restoreToCount(save)
            }
        }
        val enterT = smooth((progress / 0.78f).coerceIn(0f, 1f))
        val enterY = rect.height() * 0.82f * (1f - enterT)
        val squash = when {
            progress < 0.58f -> lerp(0.68f, 1.13f, smooth(progress / 0.58f))
            else -> lerp(1.13f, 1f, smooth(((progress - 0.58f) / 0.42f).coerceIn(0f, 1f)))
        }
        val enterAlpha = (255f * smooth((progress / 0.55f).coerceIn(0f, 1f))).roundToInt().coerceIn(0, 255)
        if (enterAlpha > 2) {
            val save = canvas.save()
            canvas.translate(0f, enterY)
            canvas.scale(1f, squash, cx, cy + enterY)
            styles.drawReplacing(canvas, text, rect, role, eraseUnderlay = false,
                alphaMultiplier = enterAlpha, maxTextWidth = maxTextWidth,
                blurRadiusPx = (1f - enterT) * 0.35f * density)
            canvas.restoreToCount(save)
        }
        if (progress in 0.12f..0.88f) {
            val scanY = rect.top + rect.height() * ((progress - 0.12f) / 0.76f)
            val scanPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = 0x66FFFFFF
                strokeWidth = max(1f, 1.2f * density)
                style = android.graphics.Paint.Style.STROKE
            }
            canvas.drawLine(rect.left + 3f * density, scanY, rect.right - 3f * density, scanY, scanPaint)
        }
        canvas.restoreToCount(clip)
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
        const val SPEED_DURATION_MS = 220L
        const val SPEED_FAST_DURATION_MS = 130L
    }
}
