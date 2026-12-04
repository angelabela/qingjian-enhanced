package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import kotlin.math.roundToInt

/**
 * 「新旧字词融合」逐字原位交叉淡化。
 *
 * 同一候选相同位置的相同字符不重播动画；替换字符在同一中心点交叉淡化，
 * 不做平移或缩放。新增/删除字符只改变对应字格宽度，并在 450ms 内平滑伸缩。
 *
 * 这里只改变 Canvas 绘制，不改候选布局快照、Rust hit rect 或候选选择下标。
 */
internal class CandidateFusionAnimator(private val density: Float) {
    private class Cell(
        var current: String?,
        var old: String?,
        var startedAt: Long,
        var delayMs: Long,
        var widthFrom: Float,
        var widthTo: Float,
    ) {
        fun progress(now: Long): Float {
            val t = ((now - startedAt - delayMs).toFloat() / DURATION_MS)
                .coerceIn(0f, 1f)
            // easeOutCubic：开头柔和进入，结尾自然收稳。
            return 1f - (1f - t) * (1f - t) * (1f - t)
        }

        fun width(now: Long): Float {
            val p = progress(now)
            return widthFrom + (widthTo - widthFrom) * p
        }
    }

    private class Track {
        var text: String = ""
        val cells = ArrayList<Cell>()
        val ghosts = ArrayList<Cell>()
    }

    private val tracks = HashMap<Int, Track>()

    fun update(
        texts: Map<Int, String>,
        measurePaint: (Int) -> android.graphics.Paint,
        now: Long = SystemClock.uptimeMillis(),
    ) {
        val keep = texts.keys
        tracks.keys.toList().filter { it !in keep }.forEach { tracks.remove(it) }

        texts.forEach { (index, text) ->
            val track = tracks.getOrPut(index) { Track() }
            if (track.text == text) return@forEach

            val chars = splitCodePoints(text)
            chars.forEachIndexed { position, char ->
                val cell = track.cells.getOrNull(position)
                val targetWidth = measurePaint(index).measureText(char)
                when {
                    cell == null -> {
                        // 新字符从透明状态原位显现，同时把字格从 0 宽平滑展开。
                        track.cells.add(
                            Cell(char, null, now, position * STAGGER_MS, 0f, targetWidth),
                        )
                    }
                    cell.current != char -> {
                        // 中断中的动画从当前可见宽度接续，不突然跳回旧宽度。
                        val currentWidth = cell.width(now)
                        cell.old = cell.current
                        cell.current = char
                        cell.widthFrom = currentWidth
                        cell.widthTo = targetWidth
                        cell.startedAt = now
                        cell.delayMs = position * STAGGER_MS
                    }
                }
            }

            // 末尾删除的字符作为 ghost 留在原候选末尾淡出，宽度同步收缩。
            while (track.cells.size > chars.size) {
                val cell = track.cells.removeAt(track.cells.lastIndex)
                val currentWidth = cell.width(now)
                track.ghosts.add(
                    0,
                    Cell(null, cell.current, now, 0L, currentWidth, 0f),
                )
            }
            track.text = text
        }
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
        if (track.text != text || rect.isEmpty) return false

        val totalWidth = (
            track.cells.sumOf { it.width(now).toDouble() } +
                track.ghosts.sumOf { it.width(now).toDouble() }
            ).toFloat()
        val targetLayoutWidth = (
            track.cells.sumOf { it.widthTo.toDouble() } +
                track.ghosts.sumOf { it.widthFrom.toDouble() }
            ).toFloat()

        if (totalWidth <= 0.01f || targetLayoutWidth <= 0.01f) return true

        // 以最终文字宽度确定缩放比例和起点；动画期间只伸缩字格，不缩放字形。
        val scale = minOf(
            1f,
            maxTextWidth / targetLayoutWidth.coerceAtLeast(1f),
            (rect.width() - 2f * density).coerceAtLeast(1f) /
                targetLayoutWidth.coerceAtLeast(1f),
        )
        val origin = rect.centerX() - targetLayoutWidth * scale / 2f
        val paint = styles.paint(role)
        val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
        var x = origin

        track.cells.forEach { cell ->
            val progress = cell.progress(now)
            val animatedWidth = cell.width(now) * scale
            // 新旧字符共用同一个中心点，彻底去掉旧版的上下浮动和缩放感。
            val centerX = x + animatedWidth / 2f

            cell.old?.let { old ->
                if (progress < 1f) {
                    drawGlyph(
                        canvas, styles, old, role, centerX, baseline,
                        cell.widthFrom * scale, rect,
                        (255f * (1f - progress)).roundToInt(),
                        if (blurEnabled) progress * MAX_BLUR_DP * density else 0f,
                    )
                }
            }
            cell.current?.let { current ->
                drawGlyph(
                    canvas, styles, current, role, centerX, baseline,
                    cell.widthTo * scale, rect,
                    (255f * progress).roundToInt(),
                    if (blurEnabled) (1f - progress) * MAX_BLUR_DP * density else 0f,
                )
            }
            x += animatedWidth
        }

        track.ghosts.forEach { cell ->
            val progress = cell.progress(now)
            val animatedWidth = cell.width(now) * scale
            val centerX = x + animatedWidth / 2f
            val old = cell.old
            if (old != null && progress < 1f) {
                drawGlyph(
                    canvas, styles, old, role, centerX, baseline,
                    cell.widthFrom * scale, rect,
                    (255f * (1f - progress)).roundToInt(),
                    if (blurEnabled) progress * MAX_BLUR_DP * density else 0f,
                )
            }
            x += animatedWidth
        }
        return true
    }

    private fun drawGlyph(
        canvas: Canvas,
        styles: CandidateTextStyleEngine,
        glyph: String,
        role: CandidateTextStyleEngine.Role,
        centerX: Float,
        baseline: Float,
        width: Float,
        parent: RectF,
        alpha: Int,
        blurRadiusPx: Float,
    ) {
        if (alpha <= 0 || width <= 0.01f) return
        val paint = styles.paint(role)
        val glyphHeight = (paint.descent() - paint.ascent()).coerceAtLeast(1f)
        val glyphRect = RectF(
            centerX - width / 2f - density,
            baseline - glyphHeight / 2f - density,
            centerX + width / 2f + density,
            baseline + glyphHeight / 2f + density,
        )
        glyphRect.top = maxOf(parent.top, glyphRect.top)
        glyphRect.bottom = minOf(parent.bottom, glyphRect.bottom)

        styles.drawReplacing(
            canvas,
            glyph,
            glyphRect,
            role,
            eraseUnderlay = false,
            alphaMultiplier = alpha,
            maxTextWidth = width + 2f * density,
            blurRadiusPx = blurRadiusPx,
        )
    }

    /** 清理完成的旧字并判断是否还需要下一帧重绘。 */
    fun advance(now: Long = SystemClock.uptimeMillis()): Boolean {
        tracks.values.forEach { track ->
            track.cells.forEach { cell ->
                if (cell.progress(now) >= 1f) cell.old = null
            }
            track.ghosts.removeAll { it.progress(now) >= 1f }
        }
        return isRunning(now)
    }

    fun isRunning(now: Long = SystemClock.uptimeMillis()): Boolean =
        tracks.values.any { track ->
            track.cells.any { it.old != null || it.progress(now) < 1f } ||
                track.ghosts.isNotEmpty()
        }

    fun clear() = tracks.clear()

    private fun splitCodePoints(value: String): List<String> {
        val result = ArrayList<String>()
        var offset = 0
        while (offset < value.length) {
            val end = offset + Character.charCount(value.codePointAt(offset))
            result += value.substring(offset, end)
            offset = end
        }
        return result
    }

    private companion object {
        const val DURATION_MS = 450L
        const val STAGGER_MS = 50L
        const val MAX_BLUR_DP = 0.8f
        // 与参考实现一致，默认关闭模糊，避免低端设备额外的离屏绘制开销。
        const val blurEnabled = false
    }
}
