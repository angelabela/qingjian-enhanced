package app.qingjian.inputmethod.keyboard

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import app.qingjian.inputmethod.keyboard.layout.KeySlot
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.roundToInt

/** 独立于果冻、呼吸和重力下坠的霓虹亮度弹簧。 */
internal class NeonState(val hue: Float) {
    class Spring(var v: Float, var target: Float, var stiffness: Float, var damping: Float) {
        var vel = 0f
        fun tune(k: Float, d: Float) { stiffness = k; damping = d }
        fun step(dt: Float) {
            var left = dt
            while (left > 0f) {
                val h = min(left, 1f / 240f)
                vel += (-stiffness * (v - target) - damping * vel) * h
                v += vel * h
                left -= h
            }
        }
        val settled: Boolean get() = kotlin.math.abs(v - target) < 0.002f && kotlin.math.abs(vel) < 0.01f
    }

    val glow = Spring(0.45f, 0.45f, 260f, 12f)
    fun down() { glow.tune(900f, 45f); glow.target = 1f }
    fun up() { glow.tune(180f, 6f); glow.target = 0.45f; glow.vel += 6f }
    fun update(dt: Float): Boolean { glow.step(dt); return !glow.settled }
}

/** 全键盘共享的连击热度；只影响霓虹色相和亮度。 */
internal class ComboState {
    class HeatSpring(var v: Float = 0f, var target: Float = 0f) {
        var vel = 0f
        val stiffness = 90f
        val damping = 12f
        fun step(dt: Float) {
            var left = dt
            while (left > 0f) {
                val h = min(left, 1f / 240f)
                vel += (-stiffness * (v - target) - damping * vel) * h
                v += vel * h
                left -= h
            }
        }
        val settled get() = kotlin.math.abs(v - target) < 0.002f && kotlin.math.abs(vel) < 0.01f
    }

    var count = 0
        private set
    private var lastHit = 0f
    val heat = HeatSpring()
    var burstPending = false
    fun hit(now: Float) {
        count = if (now - lastHit <= WINDOW) count + 1 else 1
        lastHit = now
        heat.target = (count / MAX.toFloat()).coerceIn(0f, 1f)
        if (count >= BURST_AT && (count - BURST_AT) % STEP == 0) burstPending = true
    }
    fun update(dt: Float, now: Float): Boolean {
        if (count > 0 && now - lastHit > COOL_AFTER) {
            heat.target = (heat.target - dt * 0.35f).coerceAtLeast(0f)
            if (heat.target <= 0f) count = 0
        }
        heat.step(dt)
        return count > 0 || !heat.settled
    }
    fun hue(): Float = 200f * (1f - heat.v.coerceIn(0f, 1f))
    fun reset() {
        count = 0; lastHit = 0f; burstPending = false
        heat.v = 0f; heat.target = 0f; heat.vel = 0f
    }
    companion object {
        private const val WINDOW = 0.55f
        private const val COOL_AFTER = 0.9f
        private const val MAX = 24
        private const val BURST_AT = 12
        private const val STEP = 6
    }
}

/** 预渲染光晕缓存；绘制帧只 drawBitmap，不在屏幕 Canvas 上执行模糊。 */
internal class NeonPainter(private val dp: Float) {
    private val pad = 18f * dp
    private val radius = 10f * dp
    private val cache = object : LinkedHashMap<Long, Bitmap>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Bitmap>?): Boolean {
            if (size <= MAX_CACHE) return false
            eldest?.value?.takeUnless { it.isRecycled }?.recycle()
            return true
        }
    }
    private val hsv = FloatArray(3)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * dp; strokeJoin = Paint.Join.ROUND
    }
    private val hotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 0.9f * dp; color = Color.WHITE
    }
    private val inner = RectF()

    fun colorFor(state: NeonState, combo: ComboState): Int {
        val heat = combo.heat.v.coerceIn(0f, 1f)
        val base = if (heat > 0.02f) combo.hue() else state.hue
        val hue = if (heat > 0.02f) (base + (state.hue - 200f).coerceIn(-30f, 30f) * 0.15f).coerceIn(0f, 360f) else base
        val quantized = ((hue / 30f).roundToInt() * 30) % 360
        hsv[0] = quantized.toFloat(); hsv[1] = 0.75f; hsv[2] = 1f
        return Color.HSVToColor(hsv)
    }

    private fun glowBitmap(w: Int, h: Int, color: Int): Bitmap {
        val key = (w.toLong() shl 40) xor (h.toLong() shl 24) xor (color.toLong() and 0xFFFFFFL)
        cache[key]?.let { if (!it.isRecycled) return it }
        val bw = (w + pad * 2f).toInt().coerceAtLeast(1)
        val bh = (h + pad * 2f).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f * dp
            this.color = color
            maskFilter = BlurMaskFilter(11f * dp, BlurMaskFilter.Blur.NORMAL)
        }
        canvas.drawRoundRect(pad, pad, pad + w, pad + h, radius, radius, paint)
        paint.maskFilter = null
        cache[key] = bitmap
        return bitmap
    }

    fun drawGlow(canvas: Canvas, bounds: RectF, state: NeonState, combo: ComboState) {
        val color = colorFor(state, combo)
        val g = (state.glow.v + combo.heat.v * 0.35f).coerceIn(0f, 1.6f)
        val bitmap = glowBitmap(bounds.width().toInt().coerceAtLeast(1), bounds.height().toInt().coerceAtLeast(1), color)
        val grow = 1f + 0.06f * (g - 0.45f)
        glowPaint.alpha = (255f * (g / 1.6f).coerceIn(0f, 1f) * 1.2f).toInt().coerceIn(0, 255)
        val save = canvas.save()
        canvas.scale(grow, grow, bounds.centerX(), bounds.centerY())
        canvas.drawBitmap(bitmap, bounds.left - pad, bounds.top - pad, glowPaint)
        canvas.restoreToCount(save)
    }

    fun drawCore(canvas: Canvas, bounds: RectF, state: NeonState, combo: ComboState) {
        val color = colorFor(state, combo)
        val g = (state.glow.v + combo.heat.v * 0.35f).coerceIn(0f, 1.6f)
        val inset = 0.9f * dp
        inner.set(bounds); inner.inset(inset, inset)
        corePaint.color = color
        corePaint.alpha = (170f + 85f * g.coerceAtMost(1f)).toInt().coerceIn(0, 255)
        corePaint.setShadowLayer(3.5f * dp, 0f, 0f, color)
        canvas.drawRoundRect(inner, (radius - inset).coerceAtLeast(1f), (radius - inset).coerceAtLeast(1f), corePaint)
        corePaint.clearShadowLayer()
        hotPaint.alpha = (120f + 135f * g.coerceAtMost(1f)).toInt().coerceIn(0, 255)
        inner.inset(0.5f * dp, 0.5f * dp)
        canvas.drawRoundRect(inner, (radius - 1.5f * dp).coerceAtLeast(1f), (radius - 1.5f * dp).coerceAtLeast(1f), hotPaint)
    }

    fun clearCache() {
        cache.values.forEach { if (!it.isRecycled) it.recycle() }
        cache.clear()
    }

    companion object { private const val MAX_CACHE = 96 }
}

/** 固定容量火星池；更新和绘制阶段不分配粒子对象。 */
internal class NeonSparks(private val dp: Float, capacity: Int = 64) {
    private val x = FloatArray(capacity); private val y = FloatArray(capacity)
    private val vx = FloatArray(capacity); private val vy = FloatArray(capacity)
    private val life = FloatArray(capacity); private val decay = FloatArray(capacity)
    private val size = FloatArray(capacity)
    private var cursor = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val colors = intArrayOf(0xFFFFE08A.toInt(), 0xFFFFA23C.toInt(), 0xFFFF5A2C.toInt())

    fun emit(cx: Float, cy: Float, count: Int = 10) {
        repeat(count.coerceAtMost(life.size)) {
            val i = cursor; cursor = (cursor + 1) % life.size
            val angle = Math.toRadians(-90.0 + (Math.random() - 0.5) * 140.0)
            val speed = (260f + Math.random().toFloat() * 380f) * dp
            x[i] = cx + (Math.random().toFloat() - 0.5f) * 30f * dp; y[i] = cy
            vx[i] = (cos(angle) * speed).toFloat(); vy[i] = (sin(angle) * speed).toFloat()
            size[i] = (1.4f + Math.random().toFloat() * 1.6f) * dp
            life[i] = 1f; decay[i] = 1f / (0.35f + Math.random().toFloat() * 0.35f)
        }
    }
    fun update(dt: Float): Boolean {
        var alive = false
        for (i in life.indices) {
            if (life[i] <= 0f) continue
            vy[i] += 700f * dp * dt
            vx[i] *= (1f - 1.5f * dt).coerceAtLeast(0f)
            x[i] += vx[i] * dt; y[i] += vy[i] * dt
            life[i] -= decay[i] * dt
            if (life[i] > 0f) alive = true
        }
        return alive
    }
    fun draw(canvas: Canvas) {
        for (i in life.indices) {
            val l = life[i]; if (l <= 0f) continue
            paint.color = colors[(i + (l * 3f).toInt()) % colors.size]
            paint.alpha = (255f * l.coerceAtMost(1f)).toInt()
            paint.strokeWidth = size[i] * (0.4f + l)
            canvas.drawLine(x[i], y[i], x[i] - vx[i] * 0.02f, y[i] - vy[i] * 0.02f, paint)
        }
    }
    fun clear() { life.fill(0f); cursor = 0 }
}
