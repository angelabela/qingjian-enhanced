package app.qingjian.inputmethod.keyboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.cos
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 输入法面板上的飘雪效果。
 *
 * "丝滑"来自这几件事：
 *   · 三层景深：远处的雪小、慢、淡，近处的大、快、亮，近处还有虚化的光斑和带冰晶的大雪花，层与层之间有视差
 *   · 速度全部按"每秒多少"算，和帧率无关；60Hz、120Hz 的屏幕看起来速度一样
 *   · 风是几个频率不同的正弦波叠加出来的，缓慢变化，不是随机抖动；每片雪还有自己的左右摇摆和轻微的快慢呼吸
 *   · 顶部淡入、底部淡出，不会突然出现或消失；面板显示时整体 1 秒淡入
 *   · 手指划过时雪被推开，打字时一阵微风吹过；这些都是"冲量"，会平滑衰减，不是瞬移
 *   · 雪花是预先画好的贴图（柔光圆点、六角冰晶），每帧只是贴图，不新建任何对象，不做模糊运算
 *   · 帧率不够时自动减少雪花数量，流畅了再慢慢加回来；省电模式下数量减半
 *
 * 这个 View 不拦截触摸，叠在键盘上面或者垫在键盘后面都可以。
 */
class SnowfallView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var density = 1f                         // 雪的多少：0.2 ~ 2
        set(v) { field = v.coerceIn(0.2f, 2f); applyCount() }
    var speedScale = 0.68f                      // 下落速度倍数
    var windStrength = 1f                    // 风的强度倍数，0 就没有风
    var interactive = true                   // 手指和打字是否影响雪
    var snowColor = 0xFFEAF4FF.toInt()
        set(v) { field = v; rebuildSprites(); invalidate() }
    var paused = false
        set(v) { field = v; last = 0L; if (!v) invalidate() }

    private companion object {
        const val MAX = 180
        // 三层按 8:7:5 交错排列，数量减少时三层仍然保持原来的比例
        val PATTERN = intArrayOf(0, 1, 0, 2, 0, 1, 0, 1, 2, 0, 1, 0, 2, 1, 0, 1, 2, 0, 1, 2)
        val L_SIZE = arrayOf(floatArrayOf(1.2f, 2.2f), floatArrayOf(2.2f, 3.8f), floatArrayOf(4f, 8f))       // 半径，dp
        val L_SPEED = arrayOf(floatArrayOf(18f, 32f), floatArrayOf(38f, 58f), floatArrayOf(68f, 105f))        // dp/秒
        val L_ALPHA = floatArrayOf(0.40f, 0.65f, 0.85f)
        val L_WIND = floatArrayOf(0.5f, 1.0f, 1.6f)                       // 近处的雪被风吹得更远
        val L_TOUCH = floatArrayOf(0.4f, 0.8f, 1.3f)                      // 近处的雪更容易被手指推开
    }

    private val dp = resources.displayMetrics.density
    private val fx = FloatArray(MAX); private val fy = FloatArray(MAX)
    private val ovx = FloatArray(MAX); private val ovy = FloatArray(MAX)         // 手指、打字给的冲量速度，会衰减
    private val sz = FloatArray(MAX); private val spd = FloatArray(MAX)
    private val ph = FloatArray(MAX); private val fq = FloatArray(MAX); private val am = FloatArray(MAX)
    private val rot = FloatArray(MAX); private val rs = FloatArray(MAX); private val baseA = FloatArray(MAX)
    private val layer = IntArray(MAX); private val kind = IntArray(MAX)         // kind: 0 小圆点，1 虚化光斑，2 冰晶

    private var active = 0
    private var quality = 1f
    private var t = 0f
    private var gust = 0f
    private var appear = 0f
    private var last = 0L
    private var ema = 0.016f
    private var slowT = 0f
    private var fastT = 0f
    private var powerSave = false

    private var tx = 0f; private var ty = 0f; private var tvx = 0f; private var tvy = 0f
    private var touchT = 0L
    private val locA = IntArray(2); private val locB = IntArray(2)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    private lateinit var dotSmall: Bitmap
    private lateinit var dotBig: Bitmap
    private lateinit var crystal: Bitmap

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        rebuildSprites()
    }

    // ───────── 贴图 ─────────
    private fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    private fun softDot(px: Int): Bitmap {
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val r = px / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(r, r, r, intArrayOf(withAlpha(snowColor, 255), withAlpha(snowColor, 190), withAlpha(snowColor, 0)),
            floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP)
        Canvas(b).drawCircle(r, r, r, p)
        return b
    }

    /** 六角冰晶：六条主枝，每条两对小分枝，外面一层淡淡的柔光 */
    private fun crystalSprite(px: Int): Bitmap {
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val cx = px / 2f
        val rr = px * 0.42f
        val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        glow.shader = RadialGradient(cx, cx, px / 2f, intArrayOf(withAlpha(snowColor, 110), withAlpha(snowColor, 0)), null, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cx, px / 2f, glow)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.color = withAlpha(snowColor, 255)
        p.strokeWidth = px * 0.04f
        for (k in 0 until 6) {
            c.save()
            c.rotate(60f * k, cx, cx)
            c.drawLine(cx, cx, cx, cx - rr, p)
            for (j in 0..1) {
                val at = rr * (0.40f + 0.28f * j)
                val len = rr * (0.30f - 0.07f * j)
                c.drawLine(cx, cx - at, cx - len * 0.75f, cx - at - len * 0.75f, p)
                c.drawLine(cx, cx - at, cx + len * 0.75f, cx - at - len * 0.75f, p)
            }
            c.restore()
        }
        return b
    }

    private fun rebuildSprites() {
        if (this::dotSmall.isInitialized) { dotSmall.recycle(); dotBig.recycle(); crystal.recycle() }
        dotSmall = softDot(16); dotBig = softDot(32); crystal = crystalSprite(72)
    }

    // ───────── 粒子 ─────────
    private fun rnd() = Random.nextFloat()
    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun setup(i: Int) {
        val l = PATTERN[i % PATTERN.size]
        layer[i] = l
        kind[i] = if (l == 2) (if (rnd() < 0.45f) 2 else 1) else 0
        var s = lerp(L_SIZE[l][0], L_SIZE[l][1], rnd()) * dp
        if (kind[i] == 2) s *= 1.5f                                           // 冰晶要大一些才看得清
        sz[i] = s
        spd[i] = lerp(L_SPEED[l][0], L_SPEED[l][1], rnd()) * dp
        baseA[i] = L_ALPHA_OF(l) * lerp(0.75f, 1f, rnd()) * (if (kind[i] == 1) 0.65f else 1f)
        ph[i] = rnd() * 2f * PI.toFloat()
        fq[i] = lerp(0.5f, 1.6f, rnd())
        am[i] = lerp(4f, 14f, rnd()) * dp * (0.6f + 0.2f * l)
        rot[i] = rnd() * 360f
        rs[i] = lerp(-40f, 40f, rnd())
        ovx[i] = 0f; ovy[i] = 0f
    }

    private fun L_ALPHA_OF(l: Int) = L_ALPHA[l]

    private fun place(i: Int, anywhere: Boolean) {
        fx[i] = rnd() * width
        fy[i] = if (anywhere) rnd() * height else -sz[i] * 2f - rnd() * height * 0.12f
    }

    private fun baseCount(): Int = ((width / dp) * (height / dp) / 800f).toInt().coerceIn(40, MAX)

    private fun applyCount() {
        if (width == 0) return
        val n = (baseCount() * density * quality * (if (powerSave) 0.5f else 1f)).toInt().coerceIn(0, MAX)
        for (i in active until n) place(i, false)                              // 新增加的雪片从随机位置出现，不会堆在顶部
        active = n
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        for (i in 0 until MAX) { setup(i); place(i, true) }                   // 一开始雪就铺满整个面板，不是从顶上慢慢落下来
        active = 0
        applyCount()
    }

    // ───────── 外部控制 ─────────
    /** 省电模式下减少一半雪花。可以在设置里或收到省电模式变化时调用 */
    fun setPowerSaving(on: Boolean) { powerSave = on; applyCount() }

    /** 吹一阵微风：打字时每按一个键调用一次，强度 1 左右 */
    fun gust(strength: Float = 1f) {
        if (!interactive) return
        gust += (if (Random.nextBoolean()) 1f else -1f) * 22f * dp * strength
    }

    /** 把键盘 View 的触摸事件交给它（source 是收到事件的那个 View），雪会被手指推开 */
    fun feed(e: MotionEvent, source: View) {
        if (!interactive || width == 0) return
        source.getLocationOnScreen(locA); getLocationOnScreen(locB)
        onTouch(e.rawX - locB[0], e.rawY - locB[1], e.actionMasked)
    }

    /** x、y 是这个 View 内的坐标 */
    fun onTouch(x: Float, y: Float, action: Int) {
        val now = SystemClock.uptimeMillis()
        when (action) {
            MotionEvent.ACTION_DOWN -> { tx = x; ty = y; tvx = 0f; tvy = 0f; touchT = now; push(x, y, 1f) }
            MotionEvent.ACTION_MOVE -> {
                val d = max(0.004f, (now - touchT) / 1000f)
                tvx += ((x - tx) / d - tvx) * 0.4f                              // 手指速度，平滑一下，免得抖
                tvy += ((y - ty) / d - tvy) * 0.4f
                tx = x; ty = y; touchT = now
                push(x, y, min(1f, d * 60f))
            }
        }
    }

    private fun push(x: Float, y: Float, k: Float) {
        val r = 64f * dp
        val r2 = r * r
        for (i in 0 until active) {
            val dx = fx[i] - x
            val dy = fy[i] - y
            val d2 = dx * dx + dy * dy
            if (d2 > r2 || d2 < 1f) continue
            val d = sqrt(d2)
            val f = (1f - d / r)
            val f2 = f * f * L_TOUCH[layer[i]] * k
            ovx[i] += (dx / d * 120f * dp + tvx * 0.30f) * f2                  // 从手指处向外推，再带上手指移动的方向
            ovy[i] += (dy / d * 70f * dp + tvy * 0.18f) * f2
        }
    }

    // ───────── 每帧 ─────────
    private fun smooth(x: Float): Float { val v = x.coerceIn(0f, 1f); return v * v * (3f - 2f * v) }

    /** 帧间隔太长就少画点，流畅了再慢慢加回来 */
    private fun adapt(raw: Float) {
        if (raw > 0.2f || raw <= 0f) return
        ema += (raw - ema) * 0.1f
        if (ema > 0.024f) { slowT += raw; fastT = 0f } else if (ema < 0.0185f) { fastT += raw; slowT = 0f } else { slowT = 0f; fastT = 0f }
        if (slowT > 1f && quality > 0.35f) { quality = max(0.35f, quality - 0.12f); slowT = 0f; applyCount() }
        if (fastT > 4f && quality < 1f) { quality = min(1f, quality + 0.06f); fastT = 0f; applyCount() }
    }

    private fun step(dt: Float) {
        t += dt
        appear = min(1f, appear + dt / 1.0f)
        val w = width.toFloat()
        val h = height.toFloat()
        val wind = (sin(t * 0.27f) * 9f + sin(t * 0.11f + 1.3f) * 7f + sin(t * 0.61f + 0.4f) * 2.5f) * dp * windStrength   // 三个慢波叠加成缓慢变化的风
        gust *= exp(-1.1f * dt)
        val drag = exp(-2.5f * dt)                                              // 冲量每帧的衰减，每帧只算一次
        val pad = 14f * dp
        val limit = 420f * dp
        for (i in 0 until active) {
            val l = layer[i]
            val fall = spd[i] * speedScale * (1f + 0.15f * sin(t * 0.9f + ph[i] * 2f))        // 下落速度有轻微的快慢呼吸
            val sway = cos(t * fq[i] + ph[i]) * am[i]                                          // 左右摇摆
            fy[i] += (fall + ovy[i]) * dt
            fx[i] += ((wind + gust) * L_WIND[l] + sway + ovx[i]) * dt
            ovx[i] = (ovx[i] * drag).coerceIn(-limit, limit)
            ovy[i] = (ovy[i] * drag).coerceIn(-limit, limit)
            rot[i] += rs[i] * dt
            if (fx[i] < -pad) fx[i] += w + 2f * pad else if (fx[i] > w + pad) fx[i] -= w + 2f * pad     // 左右首尾相接
            if (fy[i] > h + sz[i] * 2f) { fy[i] = -sz[i] * 2f; fx[i] = rnd() * w; ovx[i] = 0f; ovy[i] = 0f }
            else if (fy[i] < -h * 0.3f) { fy[i] = -sz[i] * 2f }                                        // 被推到很高的地方，回到顶上
        }
    }

    private fun drawFlake(c: Canvas, i: Int, h: Float) {
        val y = fy[i]
        val a = baseA[i] * appear * smooth(y / (28f * dp)) * smooth((h - y) / (36f * dp)) *
            (if (layer[i] == 0) 0.85f + 0.15f * sin(t * 3f + ph[i] * 5f) else 1f)                    // 顶部淡入、底部淡出，远处的雪微微闪烁
        if (a <= 0.01f) return
        paint.alpha = (a * 255f).toInt().coerceIn(0, 255)
        val s = sz[i] * (if (kind[i] == 2) 1f else 1.6f)                                              // 柔光圆点的可见部分比贴图小，贴图要画大一点
        val x = fx[i]
        dst.set(x - s, y - s, x + s, y + s)
        when (kind[i]) {
            0 -> c.drawBitmap(dotSmall, null, dst, paint)
            1 -> c.drawBitmap(dotBig, null, dst, paint)
            else -> { c.save(); c.rotate(rot[i], x, y); c.drawBitmap(crystal, null, dst, paint); c.restore() }   // 只有近处的冰晶旋转，数量少
        }
    }

    override fun onDraw(c: Canvas) {
        if (paused || width == 0) return
        val now = SystemClock.uptimeMillis()
        val raw = if (last == 0L) 0.016f else (now - last) / 1000f
        last = now
        adapt(raw)
        step(min(raw, 0.033f))
        val h = height.toFloat()
        for (pass in 0..2) for (i in 0 until active) if (layer[i] == pass) drawFlake(c, i, h)      // 远 → 近，近处的盖在上面
        postInvalidateOnAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) { last = 0L; appear = 0f; invalidate() }       // 重新显示时从头淡入，也不会有一个很大的时间间隔让雪突然跳一段
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) { last = 0L; appear = 0f; invalidate() }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean = false                  // 不拦截触摸
}

