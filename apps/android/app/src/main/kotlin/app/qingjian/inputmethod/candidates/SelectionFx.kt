package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Region
import android.os.Build
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/*
 * 候选栏选中框的七种效果，可以随时切换（fx.style = ...）。
 *
 * 它们共用同一套"运动"：选中框的左、右、上、下四条边各是一根弹簧。
 *   · 往右移的时候，右边（前沿）弹簧硬、先到，左边（后沿）弹簧软、慢慢跟上：选中框会先被拉长，再收拢，
 *     像一滴液体拖着尾巴过去，这是比"整个胶囊一起弹"更有生命力的地方
 *   · 移动越快，选中框越扁（体积守恒），停下来时有一点回弹
 * 各种效果只是在这个运动上用不同的方式"画"：
 *
 *   LIQUID     液态：渐变流动的胶囊，移动时被拉长压扁，表面有一道高光
 *   NEON       霓虹：多层发光描边，一个亮点绕着边沿跑，移动时留下渐隐的残影
 *   COMET      彗星：胶囊本身淡淡的，下面有一条彗星拖尾的线，头在移动的方向，尾巴越来越淡
 *   SPOTLIGHT  聚光灯：顶上打下来一束光，照亮选中的这一项，其他候选变暗（用 othersAlpha() 画其他文字）
 *   HOLOGRAM   全息：软呼吸膜、色散描边、往返软扫描带、角标光晕与沿边流光
 *   GLASS      液态玻璃：半透明、顶部高光、边沿有彩色折射的细边，文字略微放大像透过玻璃看（用 textScale()）
 *   STARDUST   星屑：半透明彩膜胶囊 + 前沿喷洒星尘；静止微闪；点选径向爆开
 *
 * 所有颜色渐变都是画一次、每帧只改变换矩阵，不新建对象；星屑是固定大小的粒子池。
 */
enum class SelStyle { LIQUID, NEON, COMET, SPOTLIGHT, HOLOGRAM, GLASS, STARDUST }

class SelectionFx(private val dp: Float) {
    var style = SelStyle.LIQUID
    var fillAlpha = 205                          // 液态、星屑的胶囊不透明度（0~255）。调低一点，里面的文字更清楚
    var underlineGapDp = 3.5f                    // 彗星的尾线离胶囊底边多远
    var colorA = 0xFF7C4DFF.toInt()
    var colorB = 0xFF00E5FF.toInt()
    var colorC = 0xFFFF4081.toInt()
        set(v) { field = v; rebuildShaders() }

    // ───────── 弹簧 ─────────
    private class Sp {
        var v = 0f; var vel = 0f; var target = 0f; var k = 400f
        fun snap(x: Float) { v = x; target = x; vel = 0f }
        fun step(dt: Float, zeta: Float) {
            val c = 2f * zeta * sqrt(k)
            vel += (k * (target - v) - c * vel) * dt
            v += vel * dt
        }
        val settled get() = abs(v - target) < 0.2f && abs(vel) < 2f
    }

    private val sl = Sp(); private val sr = Sp(); private val st = Sp(); private val sb = Sp()
    private var has = false
    private var time = 0f
    private var pulse = 0f

    /** 选中框当前画在哪里（可以给外面用，比如对齐文字） */
    val left get() = sl.v; val right get() = sr.v; val top get() = st.v; val bottom get() = sb.v
    val moving get() = !(sl.settled && sr.settled && st.settled && sb.settled)

    /** 选中项的位置变了：设新目标。jump = true 表示直接跳过去（第一次出现、或者整排候选刷新时），没有动画 */
    fun setTarget(l: Float, r: Float, t: Float, b: Float, jump: Boolean = false) {
        if (!has || jump) {
            sl.snap(l); sr.snap(r); st.snap(t); sb.snap(b); has = true; return
        }
        val moveRight = (l + r) > (sl.v + sr.v)
        val fast = 640f; val slow = 170f                                        // 前沿快、后沿慢
        sl.k = if (moveRight) slow else fast
        sr.k = if (moveRight) fast else slow
        st.k = 380f; sb.k = 380f
        sl.target = l; sr.target = r; st.target = t; sb.target = b
        if (style == SelStyle.STARDUST) {
            val edgeX = if (moveRight) r else l
            val midY = (t + b) / 2f
            burst(8, edgeX, midY, if (moveRight) 1f else -1f, 0.7f, 28f, 95f, 0.45f, 0.85f)
        }
    }

    fun clear() {
        has = false
        for (i in 0 until N) plife[i] = 0f
        ambientAcc = 0f
    }

    /** 点选上屏：边沿一闪，轻微鼓一下；星屑效果会炸开 */
    fun pulse() {
        pulse = 1f
        if (style == SelStyle.STARDUST) {
            val cx = (sl.v + sr.v) / 2f
            val cy = (st.v + sb.v) / 2f
            burst(14, cx, cy, 0f, 1f, 40f, 130f, 0.6f, 1.05f)
            burst(8, cx, cy, 0f, 1f, 10f, 40f, 0.8f, 1.2f)
        }
    }

    /** 外面画文字用：选中项的文字放大倍数（液态玻璃会放大一点） */
    fun textScale(): Float = (if (style == SelStyle.GLASS) 1.06f else 1f) + pulse * 0.04f

    /** 外面画其他候选文字用：聚光灯时其他候选变暗 */
    fun othersAlpha(): Float = if (style == SelStyle.SPOTLIGHT) 0.55f else 1f

    /** 是否需要持续刷新（流光、扫描线、残影这些在静止时也在动） */
    val needsFrames: Boolean get() = has && (moving || pulse > 0.01f || style != SelStyle.LIQUID || particlesAlive())

    // ───────── 粒子池（星屑） ─────────
    // ───────── 粒子池（星屑） ─────────
    private val N = 64
    private val ppx = FloatArray(N)
    private val ppy = FloatArray(N)
    private val pvx = FloatArray(N)
    private val pvy = FloatArray(N)
    private val plife = FloatArray(N)
    private val pmax = FloatArray(N)
    private val psz = FloatArray(N)
    private val pcol = IntArray(N)
    private val pkind = IntArray(N)
    private var pnext = 0
    private var ambientAcc = 0f

    private fun particlesAlive(): Boolean {
        for (i in 0 until N) if (plife[i] > 0f) return true
        return false
    }

    fun burst(n: Int, x: Float, y: Float, dir: Float = 0f, spread: Float = 1f,
        speedMin: Float = 24f, speedMax: Float = 110f, lifeMin: Float = 0.55f, lifeMax: Float = 1f) {
        for (i in 0 until n) {
            val k = pnext
            pnext = (pnext + 1) % N
            val base = if (dir != 0f) {
                val half = (0.55f + 0.75f * spread) * PI.toFloat()
                -half + Random.nextFloat() * 2f * half
            } else Random.nextFloat() * 2f * PI.toFloat()
            val a = if (dir != 0f) (if (dir > 0f) 0f else PI.toFloat()) + base * 0.85f else base
            val v = (speedMin + Random.nextFloat() * (speedMax - speedMin)) * dp
            val kind = when {
                Random.nextFloat() < 0.12f -> 2
                Random.nextFloat() < 0.45f -> 1
                else -> 0
            }
            ppx[k] = x + (Random.nextFloat() - 0.5f) * 4f * dp
            ppy[k] = y + (Random.nextFloat() - 0.5f) * 6f * dp
            pvx[k] = cos(a) * v + dir * (40f + Random.nextFloat() * 50f) * dp
            pvy[k] = sin(a) * v * 0.85f - (15f + Random.nextFloat() * 35f) * dp
            val life = lifeMin + Random.nextFloat() * (lifeMax - lifeMin)
            plife[k] = life
            pmax[k] = life
            psz[k] = when (kind) {
                2 -> (2.4f + Random.nextFloat() * 2.0f) * dp
                1 -> (1.5f + Random.nextFloat() * 1.6f) * dp
                else -> (0.9f + Random.nextFloat() * 1.2f) * dp
            }
            pkind[k] = kind
            pcol[k] = when (kind) {
                2 -> Color.WHITE
                1 -> when (i % 3) { 0 -> colorA; 1 -> colorB; else -> colorC }
                else -> mix(colorB, Color.WHITE, 0.35f + Random.nextFloat() * 0.4f)
            }
        }
    }

    // ───────── 绘制用的公共对象 ─────────
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val m = Matrix()
    private val rf = RectF()
    private val path = Path()
    private val clip = Path()
    private val pt = FloatArray(2)
    private lateinit var rainbowH: LinearGradient     // 0..1 横向三色渐变
    private lateinit var glassTopV: LinearGradient    // 0..1 纵向：顶部白色 → 透明
    private lateinit var rimV: LinearGradient         // 0..1 纵向：边沿描边，上亮下暗
    private lateinit var tailH: LinearGradient        // 0..1 横向：透明 → 不透明（彗星的尾巴到头）
    private lateinit var beamV: LinearGradient        // 0..1 纵向：聚光灯光束，上亮下淡
    private lateinit var holoScanV: LinearGradient    // 全息扫描带：透明→亮→透明
    private lateinit var holoFillV: LinearGradient    // 全息内部淡青填充

    // 残影：最近几帧选中框的位置
    private val TR = 7
    private val trl = FloatArray(TR); private val trr = FloatArray(TR); private val trt = FloatArray(TR); private val trb = FloatArray(TR)
    private var trCount = 0; private var trHead = 0; private var trTimer = 0f

    init { rebuildShaders() }

    private fun rebuildShaders() {
        rainbowH = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(colorA, colorB, colorC), null, Shader.TileMode.CLAMP)
        glassTopV = LinearGradient(0f, 0f, 0f, 1f, Color.argb(120, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
        rimV = LinearGradient(0f, 0f, 0f, 1f, Color.argb(230, 255, 255, 255), Color.argb(50, 255, 255, 255), Shader.TileMode.CLAMP)
        tailH = LinearGradient(0f, 0f, 1f, 0f, Color.argb(0, 255, 255, 255), Color.WHITE, Shader.TileMode.CLAMP)
        beamV = LinearGradient(0f, 0f, 0f, 1f, Color.argb(90, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
        holoScanV = LinearGradient(
            0f, 0f, 0f, 1f,
            intArrayOf(
                Color.argb(0, 255, 255, 255),
                Color.argb(40, Color.red(colorB), Color.green(colorB), Color.blue(colorB)),
                Color.argb(200, 255, 255, 255),
                Color.argb(40, Color.red(colorB), Color.green(colorB), Color.blue(colorB)),
                Color.argb(0, 255, 255, 255),
            ),
            floatArrayOf(0f, 0.28f, 0.5f, 0.72f, 1f),
            Shader.TileMode.CLAMP,
        )
        holoFillV = LinearGradient(
            0f, 0f, 0f, 1f,
            Color.argb(36, Color.red(colorB), Color.green(colorB), Color.blue(colorB)),
            Color.argb(10, Color.red(colorA), Color.green(colorA), Color.blue(colorA)),
            Shader.TileMode.CLAMP,
        )
    }

    private fun smooth01(x: Float): Float {
        val t = x.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun withA(c: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))
    private fun mix(a: Int, b: Int, k: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(), (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt())

    // ───────── 每帧 ─────────
    fun step(dtIn: Float) {
        val dt = min(dtIn, 0.033f)
        time += dt
        pulse = max(0f, pulse - dt * 3f)
        val n = if (dt > 0.017f) 2 else 1                                      // 帧间隔长一点就多算一步，弹簧更稳
        for (i in 0 until n) { val d = dt / n; sl.step(d, 0.55f); sr.step(d, 0.55f); st.step(d, 0.7f); sb.step(d, 0.7f) }
        for (i in 0 until N) if (plife[i] > 0f) {
            val drag = 1f - 2.8f * dt
            pvx[i] *= drag
            pvy[i] = pvy[i] * drag + 55f * dp * dt
            ppx[i] += pvx[i] * dt
            ppy[i] += pvy[i] * dt
            val decay = when (pkind[i]) { 2 -> 0.85f; 1 -> 1.15f; else -> 1.45f }
            plife[i] -= dt * decay
        }
        if (style == SelStyle.STARDUST && has && !moving) {
            ambientAcc += dt
            if (ambientAcc > 0.11f) {
                ambientAcc = 0f
                perimeter(sl.v, st.v, sr.v, sb.v, time * 0.07f)
                burst(2, pt[0], pt[1], 0f, 0.4f, 8f, 28f, 0.4f, 0.7f)
            }
        }
        trTimer += dt                                                           // 每 22ms 记一次残影
        if (trTimer > 0.022f) {
            trTimer = 0f
            trl[trHead] = sl.v; trr[trHead] = sr.v; trt[trHead] = st.v; trb[trHead] = sb.v
            trHead = (trHead + 1) % TR; trCount = min(TR, trCount + 1)
        }
    }

    private fun capsule(c: Canvas, l: Float, t: Float, r: Float, b: Float, p: Paint) {
        rf.set(l, t, r, b); val rad = (b - t) / 2f; c.drawRoundRect(rf, rad, rad, p)
    }

    private fun shade(sh: Shader, w: Float, h: Float, x: Float, y: Float) {
        m.setScale(max(1f, w), max(1f, h)); m.postTranslate(x, y); sh.setLocalMatrix(m)
    }

    /** 画选中框。画在候选文字下面；颜色渐变都是半透明的，文字仍然清楚 */
    fun draw(c: Canvas) {
        if (!has) return
        val l = sl.v; val r = sr.v; val t = st.v; val b = sb.v
        val w = r - l; val h = b - t
        val speed = (sl.vel + sr.vel) / 2f / dp                                  // dp/秒，带方向
        val squash = 1f - min(0.28f, abs(speed) / 5000f)                         // 移动越快越扁
        val cy = (t + b) / 2f
        val hh = h / 2f * squash + pulse * 1.5f * dp
        when (style) {
            SelStyle.LIQUID -> {
                shade(rainbowH, w, 1f, l, 0f)
                fill.shader = rainbowH; fill.alpha = fillAlpha
                capsule(c, l - pulse * 2f * dp, cy - hh, r + pulse * 2f * dp, cy + hh, fill)
                fill.shader = null
                // 高光：胶囊上半部一块淡白的椭圆，随着拉伸变长
                fill.color = Color.argb(70, 255, 255, 255)
                rf.set(l + w * 0.08f, cy - hh * 0.85f, r - w * 0.08f, cy - hh * 0.1f); c.drawRoundRect(rf, hh * 0.45f, hh * 0.45f, fill)
            }
            SelStyle.NEON -> {
                val hue = mix(colorA, colorB, 0.5f + 0.5f * sin(time * 2f))
                for (i in 0 until trCount) {                                      // 残影：越老越淡
                    val k = (trHead - 1 - i + TR * 2) % TR
                    line.color = withA(hue, 70 - i * 10); line.strokeWidth = 1.6f * dp; line.shader = null
                    rf.set(trl[k], trt[k] + 1f, trr[k], trb[k] - 1f); c.drawRoundRect(rf, (trb[k] - trt[k]) / 2f, (trb[k] - trt[k]) / 2f, line)
                }
                val widths = floatArrayOf(11f, 6.5f, 3.4f, 1.8f); val alphas = intArrayOf(22, 50, 120, 255)
                for (i in 0 until 4) {                                            // 多层描边叠出光晕，不用模糊
                    line.shader = null; line.color = withA(hue, alphas[i]); line.strokeWidth = widths[i] * dp
                    capsule(c, l, cy - hh, r, cy + hh, line)
                }
                perimeter(l, cy - hh, r, cy + hh, time * 0.5f)
                fill.shader = null; fill.color = Color.WHITE
                c.drawCircle(pt[0], pt[1], 2.6f * dp, fill)                       // 绕着边沿跑的亮点
                fill.color = withA(hue, 150); c.drawCircle(pt[0], pt[1], 5.5f * dp, fill)
                fill.color = withA(hue, 28); capsule(c, l, cy - hh, r, cy + hh, fill)
            }
            SelStyle.COMET -> {
                fill.shader = null; fill.color = withA(colorB, 34); capsule(c, l, t, r, b, fill)
                line.shader = null; line.color = withA(colorB, 90); line.strokeWidth = 1.2f * dp; capsule(c, l, t, r, b, line)
                val headRight = (sl.vel + sr.vel) >= 0f
                val y = b + underlineGapDp * dp
                val glide = if (moving) 1f else 0.5f + 0.5f * sin(time * 2.6f)       // 静止时，亮度缓慢起伏
                val x0 = if (headRight) l else r; val x1 = if (headRight) r else l
                m.reset(); m.setScale(x1 - x0, 1f); m.postTranslate(x0, 0f); tailH.setLocalMatrix(m)   // 尾巴到头，由淡到亮
                line.shader = tailH; line.strokeWidth = 3.2f * dp; line.alpha = (255 * (0.55f + 0.45f * glide)).toInt()
                c.drawLine(l, y, r, y, line)
                line.shader = null
                fill.color = Color.WHITE; c.drawCircle(x1, y, 3f * dp, fill)
                fill.color = withA(colorB, 120); c.drawCircle(x1, y, 7f * dp, fill)
            }
            SelStyle.SPOTLIGHT -> {
                val cx = (l + r) / 2f
                path.reset()
                path.moveTo(cx - w * 0.12f, t - 38f * dp); path.lineTo(cx + w * 0.12f, t - 38f * dp)
                path.lineTo(r + 4f * dp, b); path.lineTo(l - 4f * dp, b); path.close()
                m.reset(); m.setScale(1f, 38f * dp + h); m.postTranslate(0f, t - 38f * dp); beamV.setLocalMatrix(m)
                fill.shader = beamV; c.drawPath(path, fill)                        // 光束
                fill.shader = null; fill.color = withA(colorB, 60); capsule(c, l, t, r, b, fill)
                fill.color = Color.argb(70, 255, 255, 255); capsule(c, l, t + 1f, r, b - 1f, fill)
                line.shader = null; line.color = Color.argb(200, 255, 255, 255); line.strokeWidth = 1.4f * dp; capsule(c, l, t, r, b, line)
            }
            SelStyle.HOLOGRAM -> {
                // 慢呼吸与柔和往返扫描：避免高频闪烁和扫描位置突跳。
                val breath = 0.92f + 0.08f * sin(time * 2.2f)
                val pulseBoost = pulse * pulse
                val scanPhase = smooth01((time * 0.35f) % 1f)
                val scanT = if (((time * 0.35f).toInt() % 2) == 0) scanPhase else 1f - scanPhase

                val rad = h / 2f
                val inset = 0.8f * dp

                // 外圈两层柔和的全息散射光晕。
                fill.shader = null
                fill.color = withA(colorB, (18 * breath + 20 * pulseBoost).toInt())
                capsule(c, l - 2.2f * dp, t - 2.2f * dp, r + 2.2f * dp, b + 2.2f * dp, fill)
                fill.color = withA(colorB, (12 * breath).toInt())
                capsule(c, l - 1.1f * dp, t - 1.1f * dp, r + 1.1f * dp, b + 1.1f * dp, fill)

                // 内部半透明青紫渐变薄膜。
                shade(holoFillV, 1f, h, 0f, t)
                fill.shader = holoFillV
                fill.alpha = (32 * breath + 28 * pulseBoost).toInt().coerceIn(0, 80)
                capsule(c, l, t, r, b, fill)
                fill.shader = null
                fill.alpha = 255

                // RGB 色散描边，轻微错位形成干涉感。
                line.shader = null
                line.strokeCap = Paint.Cap.ROUND
                line.strokeJoin = Paint.Join.ROUND
                val ox = 0.55f * dp
                line.strokeWidth = 1.05f * dp
                line.color = withA(0xFFFF4D6D.toInt(), (70 * breath).toInt())
                capsule(c, l - ox, t, r - ox, b, line)
                line.color = withA(0xFF4FC3F7.toInt(), (70 * breath).toInt())
                capsule(c, l + ox, t, r + ox, b, line)
                line.strokeWidth = 1.25f * dp
                line.color = withA(colorB, (200 * breath + 40 * pulseBoost).toInt())
                capsule(c, l, t, r, b, line)

                // 软扫描带与稀疏干涉纹只绘制在胶囊内部。
                c.save()
                clip.reset()
                rf.set(l + inset, t + inset, r - inset, b - inset)
                clip.addRoundRect(rf, rad - inset, rad - inset, Path.Direction.CW)
                c.clipPath(clip)

                val bandH = max(10f * dp, h * 0.28f)
                val sy = t + (h - bandH) * scanT
                shade(holoScanV, max(1f, r - l), bandH, l, sy)
                fill.shader = holoScanV
                fill.alpha = (160 * breath).toInt().coerceIn(0, 200)
                c.drawRect(l, sy, r, sy + bandH, fill)
                fill.shader = null
                fill.alpha = 255

                val coreY = sy + bandH * 0.5f
                line.strokeWidth = 1.1f * dp
                line.color = withA(Color.WHITE, (110 * breath).toInt())
                c.drawLine(l + rad * 0.35f, coreY, r - rad * 0.35f, coreY, line)

                line.strokeWidth = 0.7f * dp
                val stripeAlpha = (22 * breath).toInt()
                var stripeY = t + 3f * dp
                var stripeI = 0
                while (stripeY < b - 3f * dp) {
                    line.color = withA(colorB, if (stripeI % 2 == 0) stripeAlpha else stripeAlpha / 2)
                    c.drawLine(l + 2f * dp, stripeY, r - 2f * dp, stripeY, line)
                    stripeY += 3.2f * dp
                    stripeI++
                }
                c.restore()

                // 四角取景角标与微亮端点。
                val q = 7f * dp
                val o = 2.5f * dp
                line.strokeWidth = 1.7f * dp
                line.color = withA(colorB, (230 * breath + 25 * pulseBoost).toInt())
                c.drawLine(l - o, t - o, l - o + q, t - o, line); c.drawLine(l - o, t - o, l - o, t - o + q, line)
                c.drawLine(r + o, t - o, r + o - q, t - o, line); c.drawLine(r + o, t - o, r + o, t - o + q, line)
                c.drawLine(l - o, b + o, l - o + q, b + o, line); c.drawLine(l - o, b + o, l - o, b + o - q, line)
                c.drawLine(r + o, b + o, r + o - q, b + o, line); c.drawLine(r + o, b + o, r + o, b + o - q, line)

                fill.shader = null
                fill.color = withA(Color.WHITE, (90 * breath + 50 * pulseBoost).toInt())
                val dotR = 1.35f * dp
                c.drawCircle(l - o, t - o, dotR, fill)
                c.drawCircle(r + o, t - o, dotR, fill)
                c.drawCircle(l - o, b + o, dotR, fill)
                c.drawCircle(r + o, b + o, dotR, fill)

                // 沿边慢速流光点，以及反向稍慢的干涉点。
                perimeter(l, t, r, b, time * 0.12f)
                fill.color = withA(Color.WHITE, (140 * breath).toInt())
                c.drawCircle(pt[0], pt[1], 1.8f * dp, fill)
                fill.color = withA(colorB, (70 * breath).toInt())
                c.drawCircle(pt[0], pt[1], 3.6f * dp, fill)

                perimeter(l, t, r, b, 0.5f - time * 0.08f)
                fill.color = withA(colorC, (50 * breath).toInt())
                c.drawCircle(pt[0], pt[1], 2.2f * dp, fill)
            }
            SelStyle.GLASS -> {
                fill.shader = null
                // 投影只画在胶囊外面：把里面挖掉再画，否则几层阴影会透过半透明的玻璃，把里面染成灰色
                c.save()
                clip.reset(); rf.set(l, cy - hh, r, cy + hh); clip.addRoundRect(rf, hh, hh, Path.Direction.CW)
                if (Build.VERSION.SDK_INT >= 26) c.clipOutPath(clip) else @Suppress("DEPRECATION") c.clipPath(clip, Region.Op.DIFFERENCE)
                for (i in 3 downTo 1) { fill.color = Color.argb(14, 0, 0, 0); capsule(c, l - i * dp, t + i * 1.3f * dp, r + i * dp, b + i * 1.8f * dp, fill) }   // 一层层叠出柔和的投影
                c.restore()
                fill.color = Color.argb(46, 255, 255, 255); capsule(c, l, cy - hh, r, cy + hh, fill)
                shade(glassTopV, 1f, hh * 1.1f, 0f, cy - hh); fill.shader = glassTopV
                capsule(c, l + 1f, cy - hh + 1f, r - 1f, cy + hh * 0.1f, fill); fill.shader = null
                // 边沿的色散：红、蓝各偏一点点，像玻璃的折射
                line.shader = null; line.strokeWidth = 1f * dp
                line.color = Color.argb(80, 255, 60, 90); capsule(c, l - 0.6f * dp, cy - hh, r - 0.6f * dp, cy + hh, line)
                line.color = Color.argb(80, 60, 140, 255); capsule(c, l + 0.6f * dp, cy - hh, r + 0.6f * dp, cy + hh, line)
                shade(rimV, 1f, hh * 2f, 0f, cy - hh); line.shader = rimV; line.strokeWidth = 1.3f * dp
                capsule(c, l, cy - hh, r, cy + hh, line); line.shader = null
                fill.color = Color.argb(150, 255, 255, 255)
                rf.set(l + h * 0.45f, cy - hh + 2.2f * dp, min(r - h * 0.45f, l + h * 0.45f + 18f * dp), cy - hh + 3.8f * dp); c.drawRoundRect(rf, 1.6f * dp, 1.6f * dp, fill)   // 顶部一小段高光，细一点长一点
            }
            SelStyle.STARDUST -> {
                val breath = 0.94f + 0.06f * sin(time * 2.6f)
                val pulseBoost = pulse * pulse
                fill.shader = null
                fill.color = withA(colorA, (16 * breath + 18 * pulseBoost).toInt())
                capsule(c, l - 1.6f * dp, t - 1.6f * dp, r + 1.6f * dp, b + 1.6f * dp, fill)
                shade(rainbowH, w, 1f, l, 0f)
                fill.shader = rainbowH
                fill.alpha = (min(fillAlpha, 160) * breath + 30 * pulseBoost).toInt().coerceIn(0, 200)
                capsule(c, l, cy - hh, r, cy + hh, fill)
                fill.shader = null
                fill.alpha = 255
                fill.color = Color.argb((55 * breath).toInt().coerceIn(0, 80), 255, 255, 255)
                capsule(c, l + 2f * dp, cy - hh + 1.5f * dp, r - 2f * dp, cy - hh + hh * 0.55f, fill)
                line.shader = null
                line.strokeWidth = 1.15f * dp
                line.color = withA(colorB, (160 * breath + 40 * pulseBoost).toInt())
                capsule(c, l, cy - hh, r, cy + hh, line)
                perimeter(l, t, r, b, time * 0.15f)
                fill.color = withA(Color.WHITE, (130 * breath).toInt())
                c.drawCircle(pt[0], pt[1], 1.6f * dp, fill)
                fill.color = withA(colorC, (60 * breath).toInt())
                c.drawCircle(pt[0], pt[1], 3.2f * dp, fill)
            }
        }
        // 粒子：软芯 + 光晕；亮星加细十字闪光
        for (i in 0 until N) if (plife[i] > 0f) {
            val maxL = pmax[i].coerceAtLeast(0.001f)
            val tLife = (plife[i] / maxL).coerceIn(0f, 1f)
            val a = tLife * tLife * (3f - 2f * tLife)
            val sz = psz[i] * (0.55f + 0.55f * a)
            fill.shader = null
            fill.color = withA(pcol[i], (a * 55f).toInt())
            c.drawCircle(ppx[i], ppy[i], sz * 2.6f, fill)
            fill.color = withA(pcol[i], (a * 240f).toInt())
            c.drawCircle(ppx[i], ppy[i], sz, fill)
            if (pkind[i] >= 1 && a > 0.25f) {
                line.shader = null
                line.strokeWidth = max(0.7f * dp, sz * 0.25f)
                line.color = withA(Color.WHITE, (a * 180f).toInt())
                val arm = sz * (1.8f + pkind[i] * 0.4f)
                c.drawLine(ppx[i] - arm, ppy[i], ppx[i] + arm, ppy[i], line)
                c.drawLine(ppx[i], ppy[i] - arm, ppx[i], ppy[i] + arm, line)
            }
        }
    }

    /** 沿胶囊边沿一圈走到 p（0..1，顺时针，从顶边左端开始）的位置，结果放在 pt */
    private fun perimeter(l: Float, t: Float, r: Float, b: Float, p: Float) {
        val h = b - t; val rad = h / 2f
        val straight = max(0f, (r - l) - h)
        val total = 2f * straight + 2f * PI.toFloat() * rad
        var d = (p - floor(p)) * total
        if (d < straight) { pt[0] = l + rad + d; pt[1] = t; return }
        d -= straight
        if (d < PI.toFloat() * rad) { val a = -PI.toFloat() / 2f + d / rad; pt[0] = r - rad + cos(a) * rad; pt[1] = t + rad + sin(a) * rad; return }
        d -= PI.toFloat() * rad
        if (d < straight) { pt[0] = r - rad - d; pt[1] = b; return }
        d -= straight
        val a = PI.toFloat() / 2f + d / rad
        pt[0] = l + rad + cos(a) * rad; pt[1] = t + rad + sin(a) * rad
    }
}

/* ═════════════ 接入 ═════════════

val fx = SelectionFx(dp)
fx.style = SelStyle.GLASS                      // 七种随便选；也可以做成设置里的选项

// 1. 选中项变了（用户滑动选择、候选刷新、第一次出现）：告诉它新的位置
fx.setTarget(chip.left, chip.right, chip.top, chip.bottom)                   // 有动画
fx.setTarget(chip.left, chip.right, chip.top, chip.bottom, jump = true)      // 整排候选刷新了，直接跳过去

// 2. onDraw：在画候选文字之前画选中框，之后画文字
fx.step(dt)
fx.draw(canvas)
// 选中项的文字：canvas.scale(fx.textScale(), ...)；其他候选的文字：alpha 乘 fx.othersAlpha()
if (fx.needsFrames) postInvalidateOnAnimation()           // 流光、扫描线这些静止时也在动，所以要一直刷新

// 3. 点选上屏：fx.pulse()
// 4. 没有候选时：fx.clear()

// 性能：每帧不新建对象；星屑粒子池固定 40 个；残影只保留最近 7 帧的位置
// 想要"打字很快时"省电：needsFrames 在 LIQUID 之外的效果里静止也返回 true，可以在省电模式下强制用 LIQUID

══════════════════════════════════════════ */
