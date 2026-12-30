package app.qingjian.inputmethod.candidates

import android.graphics.BlurMaskFilter
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.animation.AnimationUtils
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * CRISP（瀑布 + 3D 翻牌）、BOUNCY（瀑布 + 果冻）、FLUID（展开 + 液态融合）。
 * 逐字 LCS 匹配；[timeScale] 统一缩放时长；[visualWordRect] 供选中框跟随。
 */
internal class CandidateGlyphMotion(private val density: Float) {
    enum class Effect { FLIP, LIQUID, JELLY }
    enum class Intro { CASCADE, UNFOLD }
    enum class Style(val intro: Intro, val effect: Effect) {
        CRISP(Intro.CASCADE, Effect.FLIP),
        BOUNCY(Intro.CASCADE, Effect.JELLY),
        FLUID(Intro.UNFOLD, Effect.LIQUID),
    }

    var style = Style.CRISP
        set(value) {
            if (field != value) {
                field = value
                intro = value.intro
                effect = value.effect
                clear()
            }
        }

    /** 全局时间倍率：1 = demo 默认；0.8 更快；1.2 更慢。 */
    var timeScale: Float = 1f
        set(value) {
            field = value.coerceIn(0.35f, 2.5f)
        }

    private var intro = Intro.CASCADE
    private var effect = Effect.FLIP
    private val camera = Camera()
    private val matrix = Matrix()
    private val gooPaint = Paint().apply {
        colorFilter = ColorMatrixColorFilter(
            floatArrayOf(
                1f, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                0f, 0f, 1f, 0f, 0f,
                0f, 0f, 0f, 12f, -1200f,
            ),
        )
    }
    private val staggerBase = 50L
    private val enterBase = 650L
    private val leaveBase = 280L
    private val moveBase = 450L
    private val introBase = 500L

    private fun scaled(ms: Long): Long = (ms * timeScale).toLong().coerceAtLeast(1L)
    private val stagger get() = scaled(staggerBase)
    private val enterTime get() = scaled(enterBase)
    private val leaveTime get() = scaled(leaveBase)
    private val moveTime get() = scaled(moveBase)
    private val introTime get() = scaled(introBase)

    private class Glyph(val ch: String) {
        var fromX = 0f
        var toX = 0f
        var x = 0f
        var moveAt = 0L
        var enterAt = 0L
        var leaveAt = 0L
        var introAt = 0L
        var introDx = 0f
        var clipLeft = 0f
        var wordIndex = 0
        var lastAlpha = 1f
    }

    private class Word(val text: String, val glyphs: List<Glyph>, val index: Int)

    private var words = listOf<Word>()
    private val leaving = mutableListOf<Glyph>()
    private var barHeight = 48f * density
    private var barWidth = 0f
    private var lastBaseline = 0f
    private val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 20f * density
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun setTextSize(px: Float) { measurePaint.textSize = px }
    fun setTypeface(typeface: Typeface?) { measurePaint.typeface = typeface }
    fun setBarSize(width: Float, height: Float) { barWidth = width; barHeight = height }
    fun clear() { words = emptyList(); leaving.clear() }

    fun setCandidates(list: List<String>, origins: List<Float>? = null, gap: Float = 24f * density) {
        if (list == words.map { it.text } && origins == null) return
        val now = clock()
        val old = words
        val used = BooleanArray(old.size)
        val match = IntArray(list.size) { -1 }
        fun claim(i: Int, j: Int) { match[i] = j; used[j] = true }
        list.forEachIndexed { i, s ->
            old.indices.firstOrNull { !used[it] && old[it].text == s }?.let { claim(i, it) }
        }
        list.forEachIndexed { i, s ->
            if (match[i] < 0) {
                val j = old.indices.filter { !used[it] && common(split(old[it].text), split(s)).isNotEmpty() }
                    .maxByOrNull { common(split(old[it].text), split(s)).size * 100 - abs(it - i) }
                if (j != null) claim(i, j)
            }
        }
        list.indices.forEach { i -> if (match[i] < 0 && i < old.size && !used[i]) claim(i, i) }
        var autoX = gap / 2
        val result = list.mapIndexed { i, s ->
            val chars = split(s)
            val before = if (match[i] >= 0) old[match[i]].glyphs else emptyList()
            val kept = common(before.map { it.ch }, chars)
            var inN = 0
            var x = origins?.getOrNull(i) ?: autoX
            val glyphs = chars.mapIndexed { k, ch ->
                val targetX = x
                val g = kept[k]?.let { before[it] }?.also { existing ->
                    // Repeated layout snapshots often carry identical origins. Only restart
                    // the position spring when the target actually moved; otherwise the
                    // per-frame update would keep resetting moveAt and the motion never settles.
                    if (abs(existing.toX - targetX) > 0.5f) {
                        existing.fromX = existing.x
                        existing.moveAt = now
                    }
                } ?: Glyph(ch).also {
                    it.fromX = targetX; it.x = targetX; it.enterAt = now + inN++ * stagger
                }
                g.toX = targetX
                g.wordIndex = i
                x += measurePaint.measureText(ch)
                g
            }
            var outN = 0
            before.forEachIndexed { k, g -> if (k !in kept.values) leave(g, now + outN++ * stagger) }
            if (origins == null) autoX = x + gap
            Word(s, glyphs, i)
        }
        old.indices.filter { !used[it] }.forEach { j ->
            old[j].glyphs.forEachIndexed { k, g -> leave(g, now + k * stagger) }
        }
        words = result
        if (old.isEmpty() && list.isNotEmpty()) startIntro(now, gap)
    }

    private fun startIntro(now: Long, gap: Float) {
        val head = words.firstOrNull()?.glyphs?.firstOrNull() ?: return
        val headRight = head.toX + measurePaint.measureText(words[0].text)
        words.forEachIndexed { i, w ->
            val start = w.glyphs.firstOrNull()?.toX ?: return@forEachIndexed
            w.glyphs.forEach { g ->
                g.enterAt = 0L
                if (intro == Intro.CASCADE) g.introAt = now + i * scaled(20L)
                else if (i == 0) g.introAt = now
                else {
                    g.introAt = now + scaled(120L) + (i - 1) * scaled(15L)
                    g.introDx = head.toX - start
                    g.clipLeft = headRight + gap / 2
                }
            }
        }
    }

    private fun leave(g: Glyph, at: Long) { g.leaveAt = at; leaving += g }

    fun isRunning(now: Long = clock()): Boolean =
        leaving.any { now - it.leaveAt < leaveTime } ||
            words.any { w ->
                w.glyphs.any { g ->
                    now - g.moveAt < moveTime ||
                        (g.introAt > 0 && now < g.introAt + introTime) ||
                        (g.enterAt > 0 && now - g.enterAt < enterTime)
                }
            }

    fun restWordRect(wordIndex: Int, baseline: Float = lastBaseline): RectF? {
        val w = words.getOrNull(wordIndex) ?: return null
        if (w.glyphs.isEmpty()) return null
        val left = w.glyphs.minOf { it.toX }
        val right = w.glyphs.maxOf { it.toX + measurePaint.measureText(it.ch) }
        val size = measurePaint.textSize
        return RectF(left, baseline - size * 0.85f, right, baseline + size * 0.25f)
    }

    fun visualWordRect(wordIndex: Int, baseline: Float = lastBaseline): RectF? {
        val w = words.getOrNull(wordIndex) ?: return null
        if (w.glyphs.isEmpty()) return null
        val now = clock()
        val size = measurePaint.textSize
        var result: RectF? = null
        w.glyphs.forEach { g ->
            val glyphWidth = measurePaint.measureText(g.ch).coerceAtLeast(0.1f)
            var left = g.x
            var right = g.x + glyphWidth
            var top = baseline - size * 0.85f
            var bottom = baseline + size * 0.25f

            // 逐字同步瀑布/展开位移；不能只取首字的动画进度代表整词。
            if (g.introAt > 0L && now >= g.introAt && now < g.introAt + introTime) {
                val sec = progress(now, g.introAt, introTime) * introTime / 1000f
                if (intro == Intro.CASCADE) {
                    val dy = (1f - spring(sec)) * size * 0.6f
                    top += dy
                    bottom += dy
                } else {
                    val q = 1f - (1f - min(1f, sec / 0.35f)).pow(3)
                    val dx = g.introDx * (1f - q)
                    left += dx
                    right += dx
                }
            }

            // 选中框使用与字形绘制相同的缩放/翻转支点，避免三种新效果下框体滞后。
            if (g.enterAt > 0L && now >= g.enterAt && now < g.enterAt + enterTime) {
                val t = progress(now, g.enterAt, enterTime)
                val sec = t * enterTime / 1000f
                val cx = (left + right) * 0.5f
                when (effect) {
                    Effect.FLIP -> {
                        val s = max(0f, sec - 0.1f)
                        val v = if (t >= 1f) 1f else spring(s)
                        val projected = abs(cos(Math.toRadians((90f * (1f - v)).toDouble()).toDouble()).toFloat())
                        val pivotY = baseline - size * 0.35f
                        top = pivotY + (top - pivotY) * projected
                        bottom = pivotY + (bottom - pivotY) * projected
                    }
                    Effect.LIQUID -> {
                        val v = smooth(sec / 0.45f)
                        val sx = 0.7f + 0.3f * v
                        left = cx + (left - cx) * sx
                        right = cx + (right - cx) * sx
                    }
                    Effect.JELLY -> {
                        val v = smooth(sec / 0.18f)
                        val wob = if (t >= 1f) 0f else 0.38f * exp(-7.0 * sec).toFloat() * sin(22.0 * sec).toFloat()
                        val sx = v * (1f + wob)
                        val sy = v * (1f - wob)
                        left = cx + (left - cx) * sx
                        right = cx + (right - cx) * sx
                        top = baseline + (top - baseline) * sy
                        bottom = baseline + (bottom - baseline) * sy
                    }
                }
            }
            val glyphRect = RectF(left, top, right, bottom)
            if (result == null) result = glyphRect else result!!.union(glyphRect)
        }
        return result
    }

    fun draw(
        canvas: Canvas,
        baseline: Float,
        paintProvider: (Int) -> Paint,
        now: Long = clock(),
    ): Boolean {
        lastBaseline = baseline
        var running = false
        val entering = mutableListOf<Pair<Glyph, Paint>>()
        leaving.removeAll { now - it.leaveAt >= leaveTime }
        words.forEach { w ->
            val p = paintProvider(w.index)
            w.glyphs.forEach { g ->
                if (now - g.moveAt < moveTime) running = true
                val m = progress(now, g.moveAt, moveTime) * moveTime / 1000f
                val move = if (now - g.moveAt >= moveTime) 1f
                else 1f - (1f + 18f * m) * exp(-18.0 * m).toFloat()
                g.x = g.fromX + (g.toX - g.fromX) * move
                when {
                    g.introAt > 0 && now < g.introAt + introTime -> {
                        running = true
                        drawIntro(canvas, g, baseline, now, p)
                    }
                    g.enterAt > 0 && now - g.enterAt < enterTime -> entering += g to p
                    else -> {
                        g.lastAlpha = 1f
                        drawGlyph(canvas, g.ch, g.x, baseline, p)
                    }
                }
            }
        }
        val liquid = effect == Effect.LIQUID && (entering.isNotEmpty() || leaving.isNotEmpty())
        val save = canvas.save()
        if (liquid) canvas.saveLayer(null, gooPaint)
        leaving.forEach { g ->
            running = true
            val p = words.firstOrNull()?.let { paintProvider(it.index) } ?: measurePaint
            drawLeave(canvas, g, baseline, progress(now, g.leaveAt, leaveTime), p)
        }
        entering.forEach { (g, p) ->
            running = true
            drawEnter(canvas, g, baseline, progress(now, g.enterAt, enterTime), p)
        }
        canvas.restoreToCount(save)
        return running || isRunning(now)
    }

    private fun drawIntro(c: Canvas, g: Glyph, b: Float, n: Long, p: Paint) {
        if (n < g.introAt) return
        val sec = progress(n, g.introAt, introTime) * introTime / 1000f
        val a = smooth(sec / 0.2f)
        g.lastAlpha = a
        val sp = spring(sec)
        if (g.clipLeft > 0) {
            c.save()
            c.clipRect(g.clipLeft, 0f, barWidth.coerceAtLeast(1f), barHeight)
            val q = 1f - (1f - min(1f, sec / 0.35f)).pow(3)
            drawGlyph(c, g.ch, g.x + g.introDx * (1 - q), b, p, a)
            c.restore()
        } else {
            drawGlyph(
                c, g.ch, g.x,
                b + (if (intro == Intro.CASCADE) (1 - sp) * p.textSize * 0.6f else 0f),
                p, a, 0.6f + 0.4f * sp,
            )
        }
    }

    private fun drawEnter(c: Canvas, g: Glyph, b: Float, t: Float, p: Paint) {
        val sec = t * enterTime / 1000f
        val size = p.textSize
        when (effect) {
            Effect.FLIP -> {
                val s = max(0f, sec - 0.1f)
                val v = if (t >= 1) 1f else spring(s)
                g.lastAlpha = smooth(s / 0.15f)
                drawGlyph(c, g.ch, g.x, b, p, g.lastAlpha, 1f, 1f, rotateX = -90f * (1 - v))
            }
            Effect.LIQUID -> {
                val v = smooth(sec / 0.45f)
                g.lastAlpha = v
                drawGlyph(c, g.ch, g.x, b, p, v, 0.7f + 0.3f * v, 1f, blur = (1 - v) * size * 0.10f)
            }
            Effect.JELLY -> {
                val v = smooth(sec / 0.18f)
                g.lastAlpha = v
                val wob = if (t >= 1) 0f else 0.38f * exp(-7.0 * sec).toFloat() * sin(22.0 * sec).toFloat()
                drawGlyph(c, g.ch, g.x, b, p, v, v * (1 + wob), v * (1 - wob), pivotBottom = true)
            }
        }
    }

    private fun drawLeave(c: Canvas, g: Glyph, b: Float, t: Float, p: Paint) {
        val e = smooth(t)
        g.lastAlpha = 1f - e
        when (effect) {
            Effect.FLIP -> drawGlyph(c, g.ch, g.x, b, p, 1 - e, 1f, 1f, rotateX = 90f * e)
            Effect.LIQUID -> drawGlyph(c, g.ch, g.x, b, p, 1 - e, 1f - 0.3f * e, 1f, blur = e * p.textSize * 0.10f)
            Effect.JELLY -> drawGlyph(c, g.ch, g.x, b, p, 1 - e, 1f + 0.3f * e, 1f - e, pivotBottom = true)
        }
    }

    /** 使用 CandidateTextStyleEngine.paint 的 Paint，保留字重/阴影/颜色，与 drawReplacing 视觉对齐。 */
    private fun drawGlyph(
        c: Canvas, ch: String, x: Float, b: Float, p: Paint,
        a: Float = 1f, sx: Float = 1f, sy: Float = sx,
        blur: Float = 0f, rotateX: Float = 0f, pivotBottom: Boolean = false,
    ) {
        if (a <= 0.01f) return
        val oa = p.alpha
        val om = p.maskFilter
        val align = p.textAlign
        val shadowR = p.shadowLayerRadius
        val shadowDx = p.shadowLayerDx
        val shadowDy = p.shadowLayerDy
        val shadowColor = p.shadowLayerColor
        p.alpha = (oa * a).toInt().coerceIn(0, 255)
        p.maskFilter = if (blur > 0.5f) BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL) else om
        p.textAlign = Paint.Align.LEFT
        val cx = x + p.measureText(ch) / 2
        val cy = if (pivotBottom) b else b - p.textSize * 0.35f
        c.save()
        if (rotateX != 0f) {
            camera.save()
            camera.rotateX(rotateX)
            camera.getMatrix(matrix)
            camera.restore()
            matrix.preTranslate(-cx, -cy)
            matrix.postTranslate(cx, cy)
            c.concat(matrix)
        }
        c.scale(sx, sy, cx, cy)
        c.drawText(ch, x, b, p)
        c.restore()
        p.alpha = oa
        p.maskFilter = om
        p.textAlign = align
        if (shadowR > 0f) p.setShadowLayer(shadowR, shadowDx, shadowDy, shadowColor)
    }

    private fun smooth(v: Float): Float {
        val f = v.coerceIn(0f, 1f)
        return f * f * (3f - 2f * f)
    }

    private fun clock() = AnimationUtils.currentAnimationTimeMillis()
    private fun progress(n: Long, s: Long, d: Long) =
        if (s <= 0) 1f else ((n - s).toFloat() / d).coerceIn(0f, 1f)

    private fun spring(t: Float): Float {
        val z = 0.62f
        val o = 14f
        val wd = o * sqrt((1 - z * z).toDouble()).toFloat()
        return (1.0 - exp((-z * o * t).toDouble()) * (cos(wd * t) + z * o / wd * sin(wd * t))).toFloat()
    }

    private fun split(s: String) = s.codePoints().toArray().map { String(Character.toChars(it)) }

    private fun common(a: List<String>, b: List<String>): Map<Int, Int> {
        val l = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            l[i][j] = if (a[i] == b[j]) l[i + 1][j + 1] + 1 else max(l[i + 1][j], l[i][j + 1])
        }
        val m = HashMap<Int, Int>()
        var i = 0
        var j = 0
        while (i < a.size && j < b.size) {
            if (a[i] == b[j]) { m[j] = i; i++; j++ }
            else if (l[i + 1][j] >= l[i][j + 1]) i++ else j++
        }
        return m
    }
}
