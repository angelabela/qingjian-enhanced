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

/** CRISP/BOUNCY/FLUID with per-word baselines, clipRects, and candidateIndices. */
internal class CandidateGlyphMotion(private val density: Float) {
    enum class Effect { FLIP, LIQUID, JELLY }
    enum class Intro { CASCADE, UNFOLD }
    enum class Style(val intro: Intro, val effect: Effect) {
        CRISP(Intro.CASCADE, Effect.FLIP), BOUNCY(Intro.CASCADE, Effect.JELLY), FLUID(Intro.UNFOLD, Effect.LIQUID)
    }
    var style = Style.CRISP
        set(value) { if (field != value) { field = value; intro = value.intro; effect = value.effect; clear() } }
    var reflectionEnabled: Boolean = false
    private val reflectionMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
    }
    var timeScale: Float = 1f
        set(value) { field = value.coerceIn(0.35f, 2.5f) }
    private var intro = Intro.CASCADE
    private var effect = Effect.FLIP
    private val camera = Camera()
    private val matrix = Matrix()
    private val gooPaint = Paint().apply {
        colorFilter = ColorMatrixColorFilter(floatArrayOf(1f,0f,0f,0f,0f, 0f,1f,0f,0f,0f, 0f,0f,1f,0f,0f, 0f,0f,0f,12f,-1200f))
    }
    private val staggerBase = 50L; private val enterBase = 650L; private val leaveBase = 280L; private val moveBase = 450L; private val introBase = 500L
    private fun scaled(ms: Long): Long = (ms * timeScale).toLong().coerceAtLeast(1L)
    private val stagger get() = scaled(staggerBase)
    private val enterTime get() = scaled(enterBase)
    private val leaveTime get() = scaled(leaveBase)
    private val moveTime get() = scaled(moveBase)
    private val introTime get() = scaled(introBase)
    private class Glyph(val ch: String) {
        var fromX=0f; var toX=0f; var x=0f; var moveAt=0L; var enterAt=0L; var leaveAt=0L
        var introAt=0L; var introDx=0f; var clipLeft=0f; var wordIndex=0; var lastAlpha=1f
    }
    private class Word(val text: String, val glyphs: List<Glyph>, val index: Int) {
        var baseline = 0f
        var clipRect: RectF? = null
    }
    private var words = listOf<Word>()
    private val leaving = mutableListOf<Glyph>()
    private val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var barWidth = 0f
    private var barHeight = 0f
    private var lastBaseline = 0f

    fun setTextSize(px: Float) { measurePaint.textSize = px }
    fun setTypeface(typeface: Typeface?) { measurePaint.typeface = typeface }
    fun setBarSize(width: Float, height: Float) { barWidth = width; barHeight = height }
    fun clear() { words = emptyList(); leaving.clear() }
    fun setCandidates(
        list: List<String>,
        origins: List<Float>? = null,
        baselines: List<Float>? = null,
        clipRects: List<RectF>? = null,
        candidateIndices: List<Int>? = null,
        gap: Float = 24f * density,
    ) {
        if (list == words.map { it.text } && origins == null) {
            baselines?.forEachIndexed { i, b -> words.getOrNull(i)?.let { it.baseline = b } }
            clipRects?.forEachIndexed { i, r -> words.getOrNull(i)?.let { it.clipRect = RectF(r) } }
            return
        }
        val now = clock()
        val old = words
        val oldGlyphs = old.flatMap { it.glyphs }
        val used = BooleanArray(oldGlyphs.size)
        val oldOffsets = IntArray(old.size)
        var oldFlatOffset = 0
        old.forEachIndexed { i, w -> oldOffsets[i] = oldFlatOffset; oldFlatOffset += w.glyphs.size }

        // 与原版 CandidateBarView 一致：先按整词匹配，再按相似字形匹配，最后同槽位接续。
        // 不跨候选词做全局 LCS，避免一个候选里的字被错误“搬”到另一个不相关的候选。
        val claimedOldWords = BooleanArray(old.size)
        val matchedOldWord = IntArray(list.size) { -1 }
        list.forEachIndexed { i, text ->
            val j = old.indices.firstOrNull { !claimedOldWords[it] && old[it].text == text }
            if (j != null) { matchedOldWord[i] = j; claimedOldWords[j] = true }
        }
        list.forEachIndexed { i, text ->
            if (matchedOldWord[i] >= 0) return@forEachIndexed
            val chars = split(text)
            val j = old.indices.filter { !claimedOldWords[it] && common(split(old[it].text), chars).isNotEmpty() }
                .maxByOrNull { common(split(old[it].text), chars).size * 100 - abs(it - i) }
            if (j != null) { matchedOldWord[i] = j; claimedOldWords[j] = true }
        }
        list.indices.forEach { i ->
            if (matchedOldWord[i] < 0 && i < old.size && !claimedOldWords[i]) {
                matchedOldWord[i] = i
                claimedOldWords[i] = true
            }
        }

        var autoX = gap / 2
        val result = list.mapIndexed { i, s ->
            val candIndex = candidateIndices?.getOrNull(i) ?: i
            val chars = split(s)
            val oldWordIndex = matchedOldWord[i]
            val before = old.getOrNull(oldWordIndex)?.glyphs.orEmpty()
            val kept = common(before.map { it.ch }, chars) // 新字形下标 -> 匹配词中的旧字形下标
            var inN = 0
            val originX = origins?.getOrNull(i) ?: autoX
            var utf16Offset = 0
            val glyphs = chars.mapIndexed { k, ch ->
                // 逐字动画也必须沿用整词测量的字距/kerning；累加单字宽度会让英文词组过紧。
                val targetX = originX + measurePaint.measureText(s, 0, utf16Offset)
                utf16Offset += ch.length
                val oldGlyphIndex = kept[k]
                val flatOldIndex = if (oldGlyphIndex != null && oldWordIndex >= 0) oldOffsets[oldWordIndex] + oldGlyphIndex else -1
                val g = if (flatOldIndex >= 0 && flatOldIndex < oldGlyphs.size && !used[flatOldIndex]) {
                    used[flatOldIndex] = true
                    oldGlyphs[flatOldIndex].also { existing ->
                        if (existing.ch != ch) {
                            used[flatOldIndex] = false
                            null
                        } else if (abs(existing.toX - targetX) > 0.5f) {
                            existing.fromX = existing.x
                            existing.moveAt = now
                        }
                    }
                } else null
                val resolved = g ?: Glyph(ch).also {
                    it.fromX = targetX
                    it.x = targetX
                    it.enterAt = now + inN++ * stagger
                }
                // 对 BOUNCY：词文本变化，或入场动画结束后仍被复用，都强制重新入场。
                val wordChanged = oldWordIndex >= 0 && old[oldWordIndex].text != s
                val enterFinished = resolved.enterAt > 0L && now - resolved.enterAt >= enterTime
                val neverEntered = resolved.enterAt == 0L && resolved.introAt == 0L
                if (g != null && style == Style.BOUNCY && (wordChanged || enterFinished || neverEntered)) {
                    resolved.enterAt = now + inN++ * stagger
                    resolved.introAt = 0L
                    resolved.leaveAt = 0L
                    resolved.lastAlpha = 1f
                }
                resolved.toX = targetX
                resolved.wordIndex = candIndex
                resolved
            }
            if (origins == null) autoX = originX + measurePaint.measureText(s) + gap
            Word(s, glyphs, candIndex).also {
                it.baseline = baselines?.getOrNull(i) ?: 0f
                clipRects?.getOrNull(i)?.let { r -> it.clipRect = RectF(r) }
            }
        }
        old.forEach { oldWord ->
            oldWord.glyphs.forEachIndexed { glyphIndex, glyph ->
                val flatIndex = oldGlyphs.indexOf(glyph)
                if (flatIndex >= 0 && !used[flatIndex]) {
                    leave(glyph, now + scaled(glyphIndex * staggerBase))
                }
            }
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
                else { g.introAt = now + scaled(120L) + (i - 1) * scaled(15L); g.introDx = head.toX - start; g.clipLeft = headRight + gap / 2 }
            }
        }
    }
    private fun leave(g: Glyph, at: Long) { g.leaveAt = at; leaving += g }
    fun isRunning(now: Long = clock()): Boolean =
        leaving.any { now - it.leaveAt < leaveTime } ||
        words.any { w -> w.glyphs.any { g ->
            (g.introAt > 0 && now < g.introAt + introTime) ||
            (g.enterAt > 0 && now - g.enterAt < enterTime) ||
            (now - g.moveAt < moveTime)
        } }
    fun restWordRect(wordIndex: Int, baseline: Float = lastBaseline): RectF? {
        val w = words.firstOrNull { it.index == wordIndex } ?: return null
        if (w.glyphs.isEmpty()) return null
        val left = w.glyphs.first().toX
        val right = left + measurePaint.measureText(w.text)
        val b = if (w.baseline != 0f) w.baseline else baseline
        val top = b + measurePaint.ascent()
        val bottom = b + measurePaint.descent()
        return RectF(left, top, right, bottom)
    }
    fun visualWordRect(wordIndex: Int, baseline: Float = lastBaseline): RectF? {
        val w = words.firstOrNull { it.index == wordIndex } ?: return null
        if (w.glyphs.isEmpty()) return null
        val left = w.glyphs.minOf { it.x }
        val right = left + measurePaint.measureText(w.text)
        val b = if (w.baseline != 0f) w.baseline else baseline
        val top = b + measurePaint.ascent()
        val bottom = b + measurePaint.descent()
        return RectF(left, top, right, bottom)
    }
    fun draw(canvas: Canvas, baseline: Float, paintProvider: (Int) -> Paint, now: Long = clock()): Boolean {
        lastBaseline = baseline
        var running = false
        val entering = mutableListOf<Triple<Glyph, Paint, Float>>()
        leaving.removeAll { now - it.leaveAt >= leaveTime }
        words.forEach { w ->
            val p = paintProvider(w.index)
            val wordBaseline = if (w.baseline != 0f) w.baseline else baseline
            val clip = w.clipRect?.let { source ->
                if (reflectionEnabled) RectF(source).apply { bottom = max(bottom, barHeight) } else source
            }
            val clipSave = if (clip != null) canvas.save().also { canvas.clipRect(clip) } else -1
            w.glyphs.forEach { g ->
                if (now - g.moveAt < moveTime) running = true
                val m = progress(now, g.moveAt, moveTime) * moveTime / 1000f
                val move = if (now - g.moveAt >= moveTime) 1f else 1f - (1f + 18f * m) * exp(-18.0 * m).toFloat()
                g.x = g.fromX + (g.toX - g.fromX) * move
                when {
                    g.introAt > 0 && now < g.introAt + introTime -> { running = true; drawIntro(canvas, g, wordBaseline, now, p) }
                    g.enterAt > 0 && now - g.enterAt < enterTime -> entering += Triple(g, p, wordBaseline)
                    else -> { g.lastAlpha = 1f; drawGlyph(canvas, g.ch, g.x, wordBaseline, p) }
                }
            }
            if (clipSave >= 0) canvas.restoreToCount(clipSave)
        }
        val liquid = effect == Effect.LIQUID && (entering.isNotEmpty() || leaving.isNotEmpty())
        val save = canvas.save()
        if (liquid) canvas.saveLayer(null, gooPaint)
        leaving.forEach { g ->
            running = true
            val owner = words.firstOrNull { it.index == g.wordIndex }
            val leaveBaseline = owner?.takeIf { it.baseline != 0f }?.baseline ?: baseline
            val p = owner?.let { paintProvider(it.index) } ?: measurePaint
            val clip = owner?.clipRect?.let { source ->
                if (reflectionEnabled) RectF(source).apply { bottom = max(bottom, barHeight) } else source
            }
            val cs = if (clip != null) canvas.save().also { canvas.clipRect(clip) } else -1
            drawLeave(canvas, g, leaveBaseline, progress(now, g.leaveAt, leaveTime), p)
            if (cs >= 0) canvas.restoreToCount(cs)
        }
        entering.forEach { (g, p, wordBaseline) ->
            running = true
            val owner = words.firstOrNull { it.index == g.wordIndex }
            val clip = owner?.clipRect?.let { source ->
                if (reflectionEnabled) RectF(source).apply { bottom = max(bottom, barHeight) } else source
            }
            val cs = if (clip != null) canvas.save().also { canvas.clipRect(clip) } else -1
            drawEnter(canvas, g, wordBaseline, progress(now, g.enterAt, enterTime), p)
            if (cs >= 0) canvas.restoreToCount(cs)
        }
        canvas.restoreToCount(save)
        return running || isRunning(now)
    }
    private fun drawIntro(c: Canvas, g: Glyph, b: Float, n: Long, p: Paint) {
        if (n < g.introAt) return
        val sec = progress(n, g.introAt, introTime) * introTime / 1000f
        val a = smooth(sec / 0.2f); g.lastAlpha = a; val sp = spring(sec)
        if (g.clipLeft > 0) {
            c.save(); c.clipRect(g.clipLeft, 0f, barWidth.coerceAtLeast(1f), barHeight)
            val q = 1f - (1f - min(1f, sec / 0.35f)).pow(3)
            drawGlyph(c, g.ch, g.x + g.introDx * (1 - q), b, p, a); c.restore()
        } else drawGlyph(c, g.ch, g.x, b + (if (intro == Intro.CASCADE) (1 - sp) * p.textSize * 0.6f else 0f), p, a, 0.6f + 0.4f * sp)
    }
    private fun drawEnter(c: Canvas, g: Glyph, b: Float, t: Float, p: Paint) {
        val sec = t * enterTime / 1000f; val size = p.textSize
        when (effect) {
            Effect.FLIP -> { val s = max(0f, sec - 0.1f); val v = if (t >= 1) 1f else spring(s); g.lastAlpha = smooth(s / 0.15f); drawGlyph(c, g.ch, g.x, b, p, g.lastAlpha, 1f, 1f, rotateX = -90f * (1 - v)) }
            Effect.LIQUID -> { val v = smooth(sec / 0.45f); g.lastAlpha = v; drawGlyph(c, g.ch, g.x, b, p, v, 0.7f + 0.3f * v, 1f, blur = (1 - v) * size * 0.10f) }
            Effect.JELLY -> {
                val v = smooth(sec / 0.18f); g.lastAlpha = v
                val wob = if (t >= 1) 0f else 0.38f * exp(-7.0 * sec).toFloat() * sin(22.0 * sec).toFloat()
                drawGlyph(c, g.ch, g.x, b, p, v, v * (1 + wob), v * (1 - wob), pivotBottom = true)
            }
        }
    }
    private fun drawLeave(c: Canvas, g: Glyph, b: Float, t: Float, p: Paint) {
        val e = smooth(t); g.lastAlpha = 1f - e
        when (effect) {
            Effect.FLIP -> drawGlyph(c, g.ch, g.x, b, p, 1 - e, 1f, 1f, rotateX = 90f * e)
            Effect.LIQUID -> drawGlyph(c, g.ch, g.x, b, p, 1 - e, 1f - 0.3f * e, 1f, blur = e * p.textSize * 0.10f)
            Effect.JELLY -> drawGlyph(c, g.ch, g.x, b, p, 1 - e, 1f + 0.3f * e, 1f - e, pivotBottom = true)
        }
    }
    private fun drawGlyph(c: Canvas, ch: String, x: Float, b: Float, p: Paint, a: Float = 1f, sx: Float = 1f, sy: Float = sx, blur: Float = 0f, rotateX: Float = 0f, pivotBottom: Boolean = false) {
        if (a <= 0.01f) return
        val oa = p.alpha; val om = p.maskFilter; val align = p.textAlign
        p.alpha = (oa * a).toInt().coerceIn(0, 255)
        p.maskFilter = if (blur > 0.5f) BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL) else om
        p.textAlign = Paint.Align.LEFT
        val cx = x + p.measureText(ch) / 2; val cy = if (pivotBottom) b else b - p.textSize * 0.35f
        c.save()
        if (rotateX != 0f) { camera.save(); camera.rotateX(rotateX); camera.getMatrix(matrix); camera.restore(); matrix.preTranslate(-cx, -cy); matrix.postTranslate(cx, cy); c.concat(matrix) }
        c.scale(sx, sy, cx, cy)
        c.drawText(ch, x, b, p)
        if (reflectionEnabled) {
            val fm = p.fontMetrics
            val axis = b + fm.descent + 0.35f * density
            val available = (barHeight - axis).coerceAtLeast(0f)
            val reflectionExtent = (fm.descent - fm.ascent + density).coerceAtLeast(1f)
            if (available > 1f) {
                val sy = min(0.8f, available / reflectionExtent)
                val bottom = min(barHeight, axis + reflectionExtent * sy)
                if (bottom > axis + 1f) {
                    val glyphWidth = p.measureText(ch)
                    // drawText uses LEFT alignment here, so the mask must start at x.
                    val bounds = RectF(x, axis, x + glyphWidth, bottom)
                    val reflected = Paint(p).apply {
                        shader = null
                        clearShadowLayer()
                        maskFilter = null
                        textAlign = Paint.Align.LEFT
                    }
                    val layer = c.saveLayer(bounds, null)
                    c.clipRect(bounds)
                    val band1 = axis + (bottom - axis) * 0.34f
                    val band2 = axis + (bottom - axis) * 0.68f
                    val bands = arrayOf(
                        Triple(axis, band1, 0.35f * density),
                        Triple(band1, band2, 1.0f * density),
                        Triple(band2, bottom, 2.0f * density),
                    )
                    bands.forEach { (top, end, blur) ->
                        val mirror = c.save()
                        c.clipRect(bounds.left, top, bounds.right, end)
                        reflected.maskFilter = BlurMaskFilter(blur.coerceAtLeast(0.1f), BlurMaskFilter.Blur.NORMAL)
                        c.scale(1f, -sy, cx, axis)
                        c.drawText(ch, x, b, reflected)
                        c.restoreToCount(mirror)
                    }
                    reflected.maskFilter = null
                    reflectionMaskPaint.shader = android.graphics.LinearGradient(
                        0f, axis, 0f, bottom,
                        intArrayOf((0x72 * p.alpha / 255 shl 24) or (p.color and 0x00FFFFFF), 0x00000000),
                        floatArrayOf(0f, 1f), android.graphics.Shader.TileMode.CLAMP,
                    )
                    c.drawRect(bounds, reflectionMaskPaint)
                    reflectionMaskPaint.shader = null
                    c.restoreToCount(layer)
                }
            }
        }
        c.restore()
        p.alpha = oa; p.maskFilter = om; p.textAlign = align
    }
    private fun smooth(v: Float): Float { val f = v.coerceIn(0f, 1f); return f * f * (3f - 2f * f) }
    private fun clock() = AnimationUtils.currentAnimationTimeMillis()
    private fun progress(n: Long, s: Long, d: Long) = if (s <= 0) 1f else ((n - s).toFloat() / d).coerceIn(0f, 1f)
    private fun spring(t: Float): Float { val z = 0.62f; val o = 14f; val wd = o * sqrt((1 - z * z).toDouble()).toFloat(); return (1.0 - exp((-z * o * t).toDouble()) * (cos(wd * t) + z * o / wd * sin(wd * t))).toFloat() }
    private fun split(s: String) = s.codePoints().toArray().map { String(Character.toChars(it)) }
    private fun common(a: List<String>, b: List<String>): Map<Int, Int> {
        val l = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) l[i][j] = if (a[i] == b[j]) l[i + 1][j + 1] + 1 else max(l[i + 1][j], l[i][j + 1])
        val m = HashMap<Int, Int>(); var i = 0; var j = 0
        while (i < a.size && j < b.size) { if (a[i] == b[j]) { m[j] = i; i++; j++ } else if (l[i + 1][j] >= l[i][j + 1]) i++ else j++ }
        return m
    }
}
