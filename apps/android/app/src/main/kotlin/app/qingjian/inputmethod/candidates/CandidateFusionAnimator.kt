package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.RectF
import android.graphics.Paint
import android.os.SystemClock
import kotlin.math.roundToInt

/**
 * 「新旧字词融合」逐字状态机：
 * 相同位置的相同字保持静止；被替换的旧字上浮、淡出并模糊，新字从下方浮起并清晰。
 * 只改变 Canvas 绘制，不改变候选布局、Rust hit rect 或候选选择下标。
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
            val t = ((now - startedAt - delayMs).toFloat() / DURATION_MS).coerceIn(0f, 1f)
            return 1f - (1f - t) * (1f - t) * (1f - t)
        }
        fun width(now: Long): Float = widthFrom + (widthTo - widthFrom) * progress(now)
    }
    private class Track {
        var text: String = ""
        val cells = ArrayList<Cell>()
        val ghosts = ArrayList<Cell>()
    }
    private val tracks = HashMap<Int, Track>()

    fun update(texts: Map<Int, String>, measurePaint: (Int) -> Paint, now: Long = SystemClock.uptimeMillis()) {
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
                    cell == null -> track.cells.add(Cell(char, null, now, position * STAGGER_MS, 0f, targetWidth))
                    cell.current != char -> {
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
            while (track.cells.size > chars.size) {
                val cell = track.cells.removeAt(track.cells.lastIndex)
                val width = cell.width(now)
                track.ghosts.add(0, Cell(null, cell.current, now, 0L, width, 0f))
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
        val paint = styles.paint(role)
        val totalWidth = (track.cells.sumOf { it.width(now).toDouble() } +
            track.ghosts.sumOf { it.width(now).toDouble() }).toFloat()
        val targetLayoutWidth = (track.cells.sumOf { it.widthTo.toDouble() } +
            track.ghosts.sumOf { it.widthFrom.toDouble() }).toFloat()
        if (totalWidth <= 0.01f || targetLayoutWidth <= 0.01f) return true
        val scale = minOf(1f, maxTextWidth / targetLayoutWidth.coerceAtLeast(1f),
            (rect.width() - 2f * density).coerceAtLeast(1f) / targetLayoutWidth.coerceAtLeast(1f))
        // 起点锚定最终文字布局，避免整体居中随动画宽度变化而让未变化的字左右漂移。
        val origin = rect.centerX() - targetLayoutWidth * scale / 2f
        val baseline = rect.centerY() - (paint.ascent() + paint.descent()) / 2f
        var x = origin
        track.cells.forEach { cell ->
            val p = cell.progress(now)
            val width = cell.width(now) * scale
            val current = cell.current
            val old = cell.old
            if (old != null && p < 1f) {
                val oldWidth = cell.widthFrom * scale
                drawGlyph(canvas, styles, old, role, x + oldWidth / 2f,
                    baseline - p * 14f * density, oldWidth, rect, (255f * (1f - p)).roundToInt(),
                    p * 7f * density)
            }
            if (current != null) {
                val targetWidth = cell.widthTo * scale
                drawGlyph(canvas, styles, current, role, x + width / 2f,
                    baseline + (1f - p) * 14f * density, targetWidth, rect,
                    (255f * p).roundToInt(), (1f - p) * 7f * density)
            }
            x += width
        }
        track.ghosts.forEach { cell ->
            val p = cell.progress(now)
            val width = cell.width(now) * scale
            val old = cell.old ?: return@forEach
            drawGlyph(canvas, styles, old, role, x + width / 2f,
                baseline - p * 14f * density, cell.widthFrom * scale, rect,
                (255f * (1f - p)).roundToInt(), p * 7f * density)
            x += width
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
        blur: Float,
    ) {
        if (alpha <= 0 || width <= 0.01f) return
        val paint = styles.paint(role)
        val charHeight = (paint.descent() - paint.ascent()).coerceAtLeast(1f)
        val charRect = RectF(
            centerX - width / 2f - density,
            baseline - charHeight / 2f - density,
            centerX + width / 2f + density,
            baseline + charHeight / 2f + density,
        )
        charRect.top = maxOf(parent.top, charRect.top)
        charRect.bottom = minOf(parent.bottom, charRect.bottom)
        styles.drawReplacing(
            canvas, glyph, charRect, role,
            eraseUnderlay = false,
            alphaMultiplier = alpha,
            maxTextWidth = width + 2f * density,
            blurRadiusPx = blur,
        )
    }

    fun advance(now: Long = SystemClock.uptimeMillis()): Boolean {
        tracks.values.forEach { track ->
            track.cells.forEach { cell ->
                if (cell.progress(now) >= 1f) cell.old = null
            }
            track.ghosts.removeAll { it.progress(now) >= 1f }
        }
        return isRunning(now)
    }

    fun isRunning(now: Long = SystemClock.uptimeMillis()): Boolean = tracks.values.any { track ->
        track.cells.any { it.old != null || it.progress(now) < 1f } || track.ghosts.isNotEmpty()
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
    }
}
