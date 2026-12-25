package app.qingjian.inputmethod.keyboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

// SnowfallView 已完整移植到青简键盘包。

/*
 * 圣诞树主题，三个部分，可以分开用：
 *   1. ChristmasSceneView      键盘后面的整幅场景：夜空、月亮、雪山、一棵装饰好的大圣诞树、礼物、雪地。
 *                              树上的彩灯会闪烁或流水，打字时附近的灯跟着亮；两边挂着摇晃的圣诞球；
 *                              偶尔有圣诞老人的雪橇从顶上飞过；连续打字到一定次数，树顶的星星会闪光爆开。
 *   2. ChristmasPalette / ChristmasKeyDecorator
 *                              按键的配色，以及按键上的装饰：字母键顶上积雪，Shift 和删除是绿色糖果条纹，
 *                              回车是红色糖果加冬青叶，空格键左边系一个蝴蝶结。
 *   3. ChristmasTheme          把场景和上一轮的飘雪（SnowfallView）装在一起，一行代码启用。
 *
 * 场景里的静态部分（夜空、树、雪地）只在尺寸变化时画一次到 Bitmap，每帧只画会动的东西：灯、星、球、火花、雪橇，
 * 全部是预先画好的贴图，不新建对象。
 * 按键要做成半透明（见 ChristmasPalette），树才能从按键之间透出来。
 */

enum class LightMode { AUTO, TWINKLE, CHASE, STEADY }

class ChristmasSceneView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var lightMode = LightMode.AUTO              // AUTO：每 18 秒在 闪烁 / 流水 / 常亮 之间平滑切换
    var sleigh = true                           // 偶尔飞过的雪橇
    var paused = false
        set(v) { field = v; last = 0L; if (!v) invalidate() }

    private companion object {
        val LIGHT_COLORS = intArrayOf(0xFFFF3B30.toInt(), 0xFFFFD60A.toInt(), 0xFF0A84FF.toInt(), 0xFF34C759.toInt(), 0xFFFF6BD6.toInt())
        val BALL_COLORS = intArrayOf(0xFFD7263D.toInt(), 0xFF1E88E5.toInt(), 0xFFF2B632.toInt(), 0xFFC9D6DF.toInt())
        const val MAX_LIGHTS = 96
        const val MAX_SPARK = 48
    }

    private val dp = resources.displayMetrics.density
    private var bg: Bitmap? = null
    private lateinit var glow: Array<Bitmap>
    private lateinit var ball: Array<Bitmap>

    // 彩灯
    private var nLights = 0
    private val lx = FloatArray(MAX_LIGHTS); private val ly = FloatArray(MAX_LIGHTS)
    private val lc = IntArray(MAX_LIGHTS); private val lph = FloatArray(MAX_LIGHTS)
    private val lord = FloatArray(MAX_LIGHTS); private val flash = FloatArray(MAX_LIGHTS)
    // 夜空里闪烁的星
    private val sx = FloatArray(26); private val sy = FloatArray(26); private val sph = FloatArray(26)
    // 吊球：锚点 x、绳长、角度、角速度、颜色
    private val bx = FloatArray(4); private val bl = FloatArray(4); private val ba = FloatArray(4); private val bv = FloatArray(4)
    private val bcol = intArrayOf(0, 2, 1, 3)
    // 火花
    private val px = FloatArray(MAX_SPARK); private val py = FloatArray(MAX_SPARK)
    private val pvx = FloatArray(MAX_SPARK); private val pvy = FloatArray(MAX_SPARK)
    private val plife = FloatArray(MAX_SPARK); private val psz = FloatArray(MAX_SPARK); private val pcol = IntArray(MAX_SPARK)
    private var sparkNext = 0

    private var starX = 0f; private var starY = 0f
    private var t = 0f
    private var last = 0L
    private var activity = 0f                    // 最近打字的活跃度，越活跃灯流动得越快
    private var combo = 0
    private var lastKeyT = -10f
    private var starFlare = 0f
    private var nextSleigh = 25f
    private var sleighT = -1f                    // <0 表示不在飞
    private var trailT = 0f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val dst = RectF()
    private val path = Path()

    init { isClickable = false; isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO; buildSprites() }

    // ───────── 工具 ─────────
    private fun withA(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
    private fun mix(a: Int, b: Int, k: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(), (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt())
    private fun rnd() = Random.nextFloat()
    private fun smooth(x: Float): Float { val v = x.coerceIn(0f, 1f); return v * v * (3f - 2f * v) }

    private fun glowSprite(color: Int): Bitmap {
        val s = 48
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val r = s / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(r, r, r, intArrayOf(Color.WHITE, color, withA(color, 120), withA(color, 0)), floatArrayOf(0f, 0.18f, 0.5f, 1f), Shader.TileMode.CLAMP)
        Canvas(b).drawCircle(r, r, r, p)
        return b
    }

    /** 圣诞球：带高光、金色帽子和挂环。草图坐标 56x56，帽子顶在 (28, 约 9) */
    private fun ballSprite(color: Int): Bitmap {
        val s = 56
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val cx = s / 2f
        val r = s * 0.36f
        val cy = s * 0.62f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(cx - r * 0.35f, cy - r * 0.4f, r * 1.5f, intArrayOf(mix(color, Color.WHITE, 0.55f), color, mix(color, Color.BLACK, 0.45f)), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, p)
        p.shader = null
        p.color = 0xFFE9B949.toInt()
        c.drawRoundRect(cx - 5f, cy - r - 6f, cx + 5f, cy - r + 2f, 2f, 2f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.6f
        c.drawCircle(cx, cy - r - 8f, 3f, p)
        p.style = Paint.Style.FILL
        p.color = withA(Color.WHITE, 210)
        c.drawOval(cx - r * 0.6f, cy - r * 0.68f, cx - r * 0.1f, cy - r * 0.28f, p)
        return b
    }

    private fun buildSprites() {
        glow = Array(LIGHT_COLORS.size) { glowSprite(LIGHT_COLORS[it]) }
        ball = Array(BALL_COLORS.size) { ballSprite(BALL_COLORS[it]) }
    }

    // ───────── 静态场景 ─────────
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (w > 0 && h > 0) build(w, h)
    }

    private fun tier(c: Canvas, cx: Float, t0: Float, t1: Float, hw: Float, i: Int) {
        val n = 5 + i
        val seg = 2f * hw / n
        path.reset()
        path.moveTo(cx, t0)
        path.quadTo(cx - hw * 0.30f, t0 + (t1 - t0) * 0.55f, cx - hw, t1)
        for (k in 0 until n) path.quadTo(cx - hw + seg * (k + 0.5f), t1 + seg * 0.24f, cx - hw + seg * (k + 1), t1)       // 底边是一圈小弧，像松枝的层次
        path.quadTo(cx + hw * 0.30f, t0 + (t1 - t0) * 0.55f, cx, t0)
        path.close()
        fill.shader = LinearGradient(cx - hw, 0f, cx + hw, 0f, intArrayOf(0xFF0A3626.toInt(), 0xFF136A45.toInt(), 0xFF1F8A5A.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        fill.shader = LinearGradient(0f, t0, 0f, t1 + seg * 0.3f, withA(Color.BLACK, 0), withA(Color.BLACK, 90), Shader.TileMode.CLAMP)  // 下沿略暗，层次更清楚
        c.drawPath(path, fill)
        fill.shader = null
        // 松枝上的积雪：沿左右两条边撒一些白色小斑
        fill.color = withA(Color.WHITE, 225)
        for (side in intArrayOf(-1, 1)) for (k in 1..5) {
            val s = 0.12f + k * 0.16f
            val x = cx + side * hw * s * 0.92f
            val y = t0 + (t1 - t0) * s * 0.98f
            c.drawOval(x - 4f * dp, y - 2.2f * dp, x + 4f * dp, y + 2.2f * dp, fill)
        }
    }

    private fun gift(c: Canvas, x: Float, y: Float, s: Float, body: Int, ribbon: Int) {
        fill.shader = null
        fill.color = body
        c.drawRoundRect(x - s, y - s, x + s, y, s * 0.12f, s * 0.12f, fill)
        fill.color = ribbon
        c.drawRect(x - s * 0.16f, y - s, x + s * 0.16f, y, fill)
        c.drawRect(x - s, y - s * 0.62f, x + s, y - s * 0.40f, fill)
        c.drawOval(x - s * 0.5f, y - s * 1.32f, x, y - s * 0.95f, fill)            // 蝴蝶结的两个圈
        c.drawOval(x, y - s * 1.32f, x + s * 0.5f, y - s * 0.95f, fill)
    }

    private fun build(w: Int, h: Int) {
        bg?.recycle()
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bg = b
        val c = Canvas(b)
        val wf = w.toFloat(); val hf = h.toFloat()
        val cx = wf / 2f

        // 夜空
        fill.shader = LinearGradient(0f, 0f, 0f, hf, intArrayOf(0xFF071733.toInt(), 0xFF123B66.toInt(), 0xFF1C5663.toInt()), floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, wf, hf, fill)
        // 月光
        fill.shader = RadialGradient(wf * 0.86f, hf * 0.14f, wf * 0.38f, intArrayOf(withA(0xFFFFF3C4.toInt(), 120), withA(0xFFFFF3C4.toInt(), 0)), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, wf, hf, fill)
        fill.shader = null
        fill.color = 0xFFFFF6D6.toInt()
        c.drawCircle(wf * 0.86f, hf * 0.14f, 7f * dp, fill)
        fill.color = 0xFF071733.toInt().let { withA(it, 60) }
        c.drawCircle(wf * 0.86f + 2f * dp, hf * 0.14f - 1f * dp, 6f * dp, fill)               // 一点阴影，成了弯月的样子
        // 静态的小星星
        fill.color = withA(Color.WHITE, 150)
        val rs = Random(7)
        for (i in 0 until 40) c.drawCircle(rs.nextFloat() * wf, rs.nextFloat() * hf * 0.6f, (0.5f + rs.nextFloat() * 0.9f) * dp, fill)
        // 远山
        path.reset(); path.moveTo(0f, hf); path.lineTo(0f, hf * 0.78f)
        path.cubicTo(wf * 0.18f, hf * 0.66f, wf * 0.3f, hf * 0.8f, wf * 0.46f, hf * 0.72f)
        path.cubicTo(wf * 0.62f, hf * 0.64f, wf * 0.78f, hf * 0.78f, wf, hf * 0.68f); path.lineTo(wf, hf); path.close()
        fill.color = 0xFF1B4C73.toInt(); c.drawPath(path, fill)

        // 树
        val top = hf * 0.115f
        val bottom = hf * 0.86f
        val th = bottom - top
        c.drawRoundRect(cx - wf * 0.035f, bottom - th * 0.04f, cx + wf * 0.035f, hf * 0.97f, 3f * dp, 3f * dp, fill.also { it.color = 0xFF5A3A22.toInt() })
        nLights = 0
        for (i in 0 until 4) {
            val t0 = top + th * 0.20f * i
            val t1 = t0 + th * 0.40f
            val hw = wf * (0.13f + 0.085f * i)
            tier(c, cx, t0, t1, hw, i)
            // 金色彩带（一条下垂的弧线），彩灯沿着它挂
            val x0 = cx - hw * 0.84f; val y0 = t1 - (t1 - t0) * 0.12f
            val x2 = cx + hw * 0.84f
            val x1 = cx; val y1 = t1 + (t1 - t0) * 0.16f
            stroke.color = 0xFFE9B949.toInt(); stroke.strokeWidth = 1.6f * dp
            path.reset(); path.moveTo(x0, y0); path.quadTo(x1, y1, x2, y0); c.drawPath(path, stroke)
            val n = 7 + 2 * i
            for (k in 0 until n) {
                val s = (k + 0.5f) / n
                val u = 1f - s
                if (nLights < MAX_LIGHTS) {
                    lx[nLights] = u * u * x0 + 2f * u * s * x1 + s * s * x2
                    ly[nLights] = u * u * y0 + 2f * u * s * y1 + s * s * y0
                    lc[nLights] = (nLights * 3 + i) % LIGHT_COLORS.size
                    lph[nLights] = rnd() * 2f * PI.toFloat()
                    lord[nLights] = nLights / max(1f, 40f)
                    nLights++
                }
            }
        }
        starX = cx; starY = top - 2f * dp

        // 雪地、礼物
        path.reset(); path.moveTo(0f, hf); path.lineTo(0f, hf * 0.93f)
        path.cubicTo(wf * 0.22f, hf * 0.885f, wf * 0.40f, hf * 0.975f, wf * 0.62f, hf * 0.925f)
        path.cubicTo(wf * 0.78f, hf * 0.89f, wf * 0.9f, hf * 0.95f, wf, hf * 0.91f); path.lineTo(wf, hf); path.close()
        fill.shader = LinearGradient(0f, hf * 0.88f, 0f, hf, 0xFFF3F8FF.toInt(), 0xFFB9D3EA.toInt(), Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        fill.shader = null
        gift(c, cx - wf * 0.16f, hf * 0.975f, wf * 0.045f, 0xFFD7263D.toInt(), 0xFFF2B632.toInt())
        gift(c, cx + wf * 0.14f, hf * 0.98f, wf * 0.055f, 0xFF1E7B4A.toInt(), 0xFFD7263D.toInt())
        gift(c, cx + wf * 0.26f, hf * 0.972f, wf * 0.035f, 0xFF1E88E5.toInt(), 0xFFFFFFFF.toInt())

        // 夜空里会闪的星、吊球的位置
        for (i in sx.indices) { sx[i] = rnd() * wf; sy[i] = rnd() * hf * 0.55f; sph[i] = rnd() * 6.28f }
        val ax = floatArrayOf(0.045f, 0.115f, 0.885f, 0.955f)
        val len = floatArrayOf(22f, 34f, 30f, 20f)
        for (i in 0 until 4) { bx[i] = wf * ax[i]; bl[i] = len[i] * dp; ba[i] = 0f; bv[i] = 0f }
    }

    // ───────── 对外 ─────────
    /** 按了一个键（x、y 是这个 View 里的坐标，传按键中心）：附近的灯亮起来，火花，吊球晃一下 */
    fun onKey(x: Float, y: Float) {
        // 离按键最近的几盏灯闪一下
        for (n in 0 until 5) {
            var best = -1; var bd = Float.MAX_VALUE
            for (i in 0 until nLights) {
                if (flash[i] > 0.6f) continue
                val dx = lx[i] - x; val dy = ly[i] - y
                val d = dx * dx + dy * dy
                if (d < bd) { bd = d; best = i }
            }
            if (best >= 0) flash[best] = 1f
        }
        for (i in 0 until 6) spawn(x, y, if (i % 2 == 0) 0xFFFFE08A.toInt() else Color.WHITE, 40f, 70f)
        for (i in 0 until 4) bv[i] += (if (x < bx[i]) -1f else 1f) * 0.9f * exp(-kotlin.math.abs(x - bx[i]) / (width * 0.45f))
        activity = min(1f, activity + 0.22f)
        combo = if (t - lastKeyT < 1.2f) combo + 1 else 1
        lastKeyT = t
        if (combo >= 15) { combo = 0; starFlare = 1f; for (i in 0 until 14) spawn(starX, starY, 0xFFFFE08A.toInt(), 50f, 110f) }   // 连续打字，星星爆开
    }

    private fun spawn(x: Float, y: Float, color: Int, vMin: Float, vMax: Float) {
        val i = sparkNext; sparkNext = (sparkNext + 1) % MAX_SPARK
        val a = rnd() * 2f * PI.toFloat()
        val v = (vMin + rnd() * (vMax - vMin)) * dp
        px[i] = x; py[i] = y
        pvx[i] = kotlin.math.cos(a) * v; pvy[i] = sin(a) * v - 30f * dp
        plife[i] = 1f; psz[i] = (3f + rnd() * 4f) * dp; pcol[i] = color
    }

    // ───────── 每帧 ─────────
    private fun modeLight(mode: Int, i: Int): Float = when (mode) {
        0 -> 0.5f + 0.5f * sin(t * 2.2f + lph[i] * 1.0f)                                            // 闪烁，各自有各自的节奏
        1 -> { val w = (sin(6.2832f * (t * (0.35f + activity * 0.9f) - lord[i])) + 1f) / 2f; 0.22f + 0.78f * w * w }   // 流水，打字时流得更快
        else -> 0.9f                                                                                  // 常亮
    }

    private fun lightLevel(i: Int): Float {
        if (lightMode != LightMode.AUTO) return modeLight(lightMode.ordinal - 1, i)
        val k = t / 18f
        val a = (k.toInt()) % 3
        val f = smooth((k - k.toInt()) * 18f / 1.5f)                                                  // 每 18 秒换一次，用 1.5 秒平滑过渡
        return if (f >= 1f) modeLight((a + 1) % 3, i) else modeLight(a, i) * (1f - f) + modeLight((a + 1) % 3, i) * f
    }

    private fun step(dt: Float) {
        t += dt
        activity *= exp(-0.9f * dt)
        starFlare *= exp(-1.6f * dt)
        for (i in 0 until nLights) flash[i] = max(0f, flash[i] - dt * 2.2f)
        for (i in 0 until 4) {                                                                        // 吊球：弹簧摆，带一点阻尼和微风
            bv[i] += (-55f * ba[i] - 1.6f * bv[i] + 0.35f * sin(t * 0.8f + i)) * dt
            ba[i] += bv[i] * dt
        }
        for (i in 0 until MAX_SPARK) if (plife[i] > 0f) {
            plife[i] -= dt * 1.5f
            pvy[i] += 140f * dp * dt
            px[i] += pvx[i] * dt; py[i] += pvy[i] * dt
        }
        if (sleigh && sleighT < 0f && t > nextSleigh) { sleighT = 0f; trailT = 0f }
        if (sleighT >= 0f) {
            sleighT += dt / 9f
            trailT += dt
            if (trailT > 0.05f) { trailT = 0f; val p = sleighPos(sleighT); spawn(p[0] - 30f * dp, p[1] + 2f * dp, 0xFFFFE08A.toInt(), 4f, 14f) }
            if (sleighT > 1f) { sleighT = -1f; nextSleigh = t + 35f + rnd() * 35f }
        }
    }

    private val sp = FloatArray(2)
    private fun sleighPos(p: Float): FloatArray {
        sp[0] = -70f * dp + (width + 140f * dp) * p
        sp[1] = height * (0.085f - 0.03f * sin(p * PI.toFloat()))                                    // 弧线飞过
        return sp
    }

    private fun drawReindeer(c: Canvas, x: Float, y: Float, phase: Float, nose: Boolean) {
        fill.color = 0xFFFFF0C8.toInt(); stroke.color = 0xFFFFF0C8.toInt(); stroke.strokeWidth = 1.2f
        c.drawOval(x - 6f, y - 3f, x + 6f, y + 3f, fill)
        c.drawLine(x + 5f, y - 2f, x + 9f, y - 7f, stroke)
        c.drawCircle(x + 10f, y - 8f, 2.3f, fill)
        c.drawLine(x + 9f, y - 10f, x + 8f, y - 14f, stroke); c.drawLine(x + 8f, y - 14f, x + 10.5f, y - 15f, stroke)
        c.drawLine(x + 11f, y - 10f, x + 12f, y - 14f, stroke)
        val s = sin(phase) * 3f
        c.drawLine(x - 4f, y + 2f, x - 4f - s, y + 8f, stroke); c.drawLine(x - 2f, y + 2f, x - 2f + s, y + 8f, stroke)
        c.drawLine(x + 3f, y + 2f, x + 3f + s, y + 8f, stroke); c.drawLine(x + 5f, y + 2f, x + 5f - s, y + 8f, stroke)
        if (nose) { fill.color = 0xFFFF3B30.toInt(); c.drawCircle(x + 12.3f, y - 8f, 1.4f, fill) }
    }

    private fun drawSleigh(c: Canvas, x: Float, y: Float) {
        c.save(); c.translate(x, y); c.scale(dp, dp)
        val g = t * 14f
        drawReindeer(c, 52f, 0f, g, true); drawReindeer(c, 34f, 1f, g + 1.7f, false)
        stroke.color = 0xFFFFD98A.toInt(); stroke.strokeWidth = 0.9f
        c.drawLine(22f, -4f, 28f, -1f, stroke)                                                         // 缰绳
        fill.color = 0xFFD7263D.toInt(); c.drawRoundRect(0f, -8f, 20f, 0f, 2f, 2f, fill)              // 雪橇身体
        stroke.color = 0xFFF2B632.toInt(); stroke.strokeWidth = 1.4f
        path.reset(); path.moveTo(-3f, 3f); path.lineTo(20f, 3f); path.quadTo(25f, 3f, 24f, -3f); c.drawPath(path, stroke)
        c.drawLine(4f, 0f, 4f, 3f, stroke); c.drawLine(15f, 0f, 15f, 3f, stroke)
        fill.color = 0xFFFFD9B3.toInt(); c.drawCircle(9f, -11f, 3f, fill)                              // 圣诞老人：头、帽子
        fill.color = 0xFFD7263D.toInt()
        path.reset(); path.moveTo(5.5f, -12f); path.lineTo(12.5f, -12f); path.lineTo(14f, -18f); path.close(); c.drawPath(path, fill)
        fill.color = Color.WHITE; c.drawCircle(14f, -18f, 1.5f, fill); c.drawRect(5.5f, -13f, 12.5f, -11.5f, fill)
        c.restore()
    }

    override fun onDraw(c: Canvas) {
        if (paused || width == 0) return
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else min((now - last) / 1000f, 0.033f)
        last = now
        step(dt)
        bg?.let { c.drawBitmap(it, 0f, 0f, null) }

        // 夜空里闪烁的星
        fill.shader = null
        for (i in sx.indices) {
            fill.color = withA(Color.WHITE, (90 + 120 * (0.5f + 0.5f * sin(t * 1.7f + sph[i]))).toInt())
            c.drawCircle(sx[i], sy[i], 1.1f * dp, fill)
        }
        // 彩灯：贴图 + 亮度；亮的时候也更大
        for (i in 0 until nLights) {
            val a = min(1f, 0.12f + 0.88f * lightLevel(i) + flash[i] * 0.6f)
            val r = (4.5f + 4f * a + 5f * flash[i]) * dp
            paint.alpha = (a * 255f).toInt()
            dst.set(lx[i] - r, ly[i] - r, lx[i] + r, ly[i] + r)
            c.drawBitmap(glow[lc[i]], null, dst, paint)
        }
        // 树顶的星星：缓缓呼吸，连续打字时闪光
        val sr = (9f + 2f * sin(t * 2f) + 14f * starFlare) * dp
        paint.alpha = (200 + 55 * starFlare).toInt().coerceIn(0, 255)
        dst.set(starX - sr * 1.8f, starY - sr * 1.8f, starX + sr * 1.8f, starY + sr * 1.8f)
        c.drawBitmap(glow[1], null, dst, paint)
        fill.color = 0xFFFFE08A.toInt()
        path.reset()
        for (k in 0 until 10) {
            val ang = -PI.toFloat() / 2f + k * PI.toFloat() / 5f
            val rr = if (k % 2 == 0) 8f * dp else 3.4f * dp
            val x = starX + kotlin.math.cos(ang) * rr; val y = starY + sin(ang) * rr
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close(); c.drawPath(path, fill)

        // 吊球
        stroke.color = withA(Color.WHITE, 150); stroke.strokeWidth = 1f * dp
        val bs = 22f * dp
        for (i in 0 until 4) {
            c.save(); c.translate(bx[i], 0f); c.rotate(ba[i] * 57.3f)
            c.drawLine(0f, 0f, 0f, bl[i], stroke)
            paint.alpha = 255
            val capTop = 9f / 56f * bs                                    // 贴图里帽子顶的位置
            dst.set(-bs / 2f, bl[i] - capTop, bs / 2f, bl[i] - capTop + bs)
            c.drawBitmap(ball[bcol[i]], null, dst, paint)
            c.restore()
        }
        // 火花
        for (i in 0 until MAX_SPARK) if (plife[i] > 0f) {
            val a = plife[i].coerceIn(0f, 1f)
            val r = psz[i] * (0.4f + 0.6f * a)
            paint.alpha = (a * 255f).toInt()
            dst.set(px[i] - r, py[i] - r, px[i] + r, py[i] + r)
            c.drawBitmap(glow[1], null, dst, paint)
        }
        if (sleighT >= 0f) { val p = sleighPos(sleighT); drawSleigh(c, p[0], p[1]) }
        postInvalidateOnAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) { last = 0L; invalidate() }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean = false
}

/* ═════════════ 按键配色和装饰 ═════════════ */
object ChristmasPalette {
    // 按键做成半透明，后面的树才能透出来
    const val KEY_FACE = 0xE8F4F8FF.toInt()          // 带一点蓝的雪白
    const val KEY_FACE_PRESSED = 0xFFFFE08A.toInt()  // 按下：金色
    const val KEY_SIDE = 0xE6B7C9DA.toInt()
    const val KEY_LINE = 0xFF1F4D3A.toInt()          // 深松绿的描边
    const val LABEL = 0xFF173B2B.toInt()
    const val HINT = 0xFFB3262E.toInt()              // 上滑提示用红色
    const val RED = 0xFFD7263D.toInt()
    const val GREEN = 0xFF1E7B4A.toInt()
    const val GOLD = 0xFFF2B632.toInt()
}

enum class KeyKind { LETTER, SHIFT, DELETE, ENTER, SPACE, OTHER }

/**
 * 在键体画完之后叠加装饰：r 是键顶面的矩形，radius 是圆角。
 * 字母键顶上积雪；Shift、删除是绿色糖果条纹；回车是红色糖果加冬青叶；空格左边系蝴蝶结。
 */
class ChristmasKeyDecorator(private val dp: Float) {
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33407090 }
    private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stripe = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 5f * dp; color = 0x55FFFFFF }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val clip = Path()

    fun decorate(c: Canvas, r: RectF, radius: Float, kind: KeyKind) {
        when (kind) {
            KeyKind.LETTER -> snowCap(c, r, radius)
            KeyKind.SHIFT, KeyKind.DELETE -> candy(c, r, radius, ChristmasPalette.GREEN)
            KeyKind.ENTER -> { candy(c, r, radius, ChristmasPalette.RED); holly(c, r.right - 11f * dp, r.top + 9f * dp) }
            KeyKind.SPACE -> bow(c, r.left + 20f * dp, r.centerY())
            KeyKind.OTHER -> {}
        }
    }

    /** 键顶一圈起伏的积雪，宽度不同的键凸起个数不同，雪里有一点淡蓝的阴影 */
    private fun snowCap(c: Canvas, r: RectF, radius: Float) {
        val w = r.width()
        val n = (w / (11f * dp)).toInt().coerceIn(3, 8)
        val seg = (w - radius) / n
        val h = 4.2f * dp
        path.reset()
        path.moveTo(r.left + radius * 0.5f, r.top + 1.5f * dp)
        for (i in 0 until n) {
            val x0 = r.left + radius * 0.5f + seg * i
            val bump = h * (0.8f + 0.5f * (((i * 7 + n * 3) % 5) / 4f))                 // 每个凸起高矮不一，按位置固定，不会每帧变
            path.quadTo(x0 + seg * 0.5f, r.top + 1.5f * dp - bump * 0.2f + bump, x0 + seg, r.top + 1.5f * dp)
        }
        path.lineTo(r.right - radius * 0.5f, r.top - 0.8f * dp)
        path.lineTo(r.left + radius * 0.5f, r.top - 0.8f * dp)
        path.close()
        c.drawPath(path, shade)
        c.save(); c.translate(0f, -1.2f * dp); c.drawPath(path, white); c.restore()
    }

    private fun candy(c: Canvas, r: RectF, radius: Float, color: Int) {
        c.save()
        clip.reset(); clip.addRoundRect(r, radius, radius, Path.Direction.CW)
        c.clipPath(clip)
        tint.color = color; tint.alpha = 235
        c.drawRect(r, tint)
        var x = r.left - r.height()
        while (x < r.right) { c.drawLine(x, r.bottom, x + r.height(), r.top, stripe); x += 12f * dp }       // 45 度的白色条纹
        c.restore()
    }

    private fun holly(c: Canvas, x: Float, y: Float) {
        p.color = 0xFF2E9E4F.toInt()
        for (s in floatArrayOf(-1f, 1f)) {
            path.reset()
            path.moveTo(x, y); path.quadTo(x + s * 6f * dp, y - 5f * dp, x + s * 10f * dp, y + 1f * dp); path.quadTo(x + s * 5f * dp, y + 4f * dp, x, y)
            c.drawPath(path, p)
        }
        p.color = 0xFFFF3B30.toInt()
        c.drawCircle(x - 1.5f * dp, y + 2f * dp, 2f * dp, p); c.drawCircle(x + 2f * dp, y + 2.5f * dp, 2f * dp, p)
    }

    private fun bow(c: Canvas, x: Float, y: Float) {
        p.color = ChristmasPalette.RED
        c.drawOval(x - 12f * dp, y - 6f * dp, x - 1f * dp, y + 4f * dp, p)
        c.drawOval(x + 1f * dp, y - 6f * dp, x + 12f * dp, y + 4f * dp, p)
        p.color = 0xFFA81B2E.toInt()
        c.drawCircle(x, y - 1f * dp, 3f * dp, p)
        p.color = ChristmasPalette.RED
        c.drawRect(x - 3f * dp, y + 3f * dp, x - 0.8f * dp, y + 10f * dp, p)       // 两条垂下的飘带
        c.drawRect(x + 0.8f * dp, y + 3f * dp, x + 3f * dp, y + 10f * dp, p)
    }
}

/* ═════════════ 组合：一行启用 ═════════════ */
class ChristmasTheme(context: Context) {
    val scene = ChristmasSceneView(context)
    val snow = SnowfallView(context).apply { density = 0.7f; snowColor = 0xFFEAF4FF.toInt() }
    val decorator = ChristmasKeyDecorator(context.resources.displayMetrics.density)

    /** 装进键盘面板：场景垫在最下面（键盘后面），雪叠在最上面。panel 是放键盘的 FrameLayout */
    fun attach(panel: FrameLayout) {
        panel.addView(scene, panel.childCount, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        panel.addView(snow, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
    }

    fun detach(panel: FrameLayout) { panel.removeView(scene); panel.removeView(snow) }

    /** 按键时调用：x、y 是按键中心在面板里的坐标 */
    fun onKey(x: Float, y: Float) { scene.onKey(x, y); snow.gust(0.6f) }

    /** 手指划过时雪被推开 */
    fun feed(e: MotionEvent, source: View) { snow.feed(e, source) }

    var paused: Boolean
        get() = scene.paused
        set(v) { scene.paused = v; snow.paused = v }
}

/* ═════════════ 接入 ═════════════

val xmas = ChristmasTheme(context)
xmas.attach(panel)                                            // panel 是放键盘的 FrameLayout；键盘 View 的背景要透明

// 1. 按键配色：把你的键体颜色换成 ChristmasPalette 里的（键面半透明，树才能透出来）
//      键面 KEY_FACE，按下 KEY_FACE_PRESSED，侧面 KEY_SIDE，描边 KEY_LINE，字 LABEL，上滑提示 HINT
//    Shift、删除、回车的键面颜色另外用 GREEN、GREEN、RED（装饰器会叠上糖果条纹，所以键面本身也要用这个颜色）

// 2. 按键装饰：在你画完每个键的键体之后调用
xmas.decorator.decorate(canvas, topFaceRect, cornerRadius, kind)      // kind 按键的类型：字母、Shift、删除、回车、空格

// 3. 互动
fun onKeyPressed(keyCenterX: Float, keyCenterY: Float) = xmas.onKey(keyCenterX, keyCenterY)
keyboardView.setOnTouchListener { v, e -> xmas.feed(e, v); false }

// 4. 不需要时（密码框、省电）：xmas.paused = true

// 5. 调参
xmas.scene.lightMode = LightMode.CHASE        // 固定成流水灯；AUTO 是 闪烁 / 流水 / 常亮 自动轮换
xmas.scene.sleigh = false                     // 不要雪橇
xmas.snow.density = 0.5f                      // 雪少一点

// 说明：场景是按面板的宽高画的，键盘的高度变了（比如切换了面板）会自动重画

══════════════════════════════════════════ */