package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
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
 *   HOLOGRAM   全息：青色细线框，四角有取景框，一条扫描线反复扫过，轻微闪烁
 *   GLASS      液态玻璃：半透明、顶部高光、边沿有彩色折射的细边，文字略微放大像透过玻璃看（用 textScale()）
 *   STARDUST   星屑：每次移动，前沿迸出一团彩色星屑，点选上屏时再炸开一团
 *
 * 所有颜色渐变都是画一次、每帧只改变换矩阵，不新建对象；星屑是固定大小的粒子池。
 */
enum class SelStyle { LIQUID, NEON, COMET, SPOTLIGHT, HOLOGRAM, GLASS, STARDUST }

class SelectionFx(private val dp: Float) {
    var style = SelStyle.LIQUID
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
        transitionEnergy = 1f
        transitionDirection = if (moveRight) 1f else -1f
        transitionX = if (moveRight) r else l
        transitionY = (t + b) / 2f
        if (style == SelStyle.STARDUST) burst(10, transitionX, transitionY, transitionDirection)
    }

    fun clear() { has = false }

    /** 点选上屏：边沿一闪，轻微鼓一下；星屑效果会炸开 */
    fun pulse() {
        pulse = 1f
        if (style == SelStyle.STARDUST) burst(18, (sl.v + sr.v) / 2f, (st.v + sb.v) / 2f, 0f)
    }

    /** 外面画文字用：选中项的文字放大倍数（液态玻璃会放大一点） */
    fun textScale(): Float = (if (style == SelStyle.GLASS) 1.06f else 1f) + pulse * 0.04f

    /** 外面画其他候选文字用：聚光灯时其他候选变暗 */
    fun othersAlpha(): Float = if (style == SelStyle.SPOTLIGHT) 0.55f else 1f

    /** 是否需要持续刷新（流光、扫描线、残影这些在静止时也在动） */
    val needsFrames: Boolean get() = has && (moving || pulse > 0.01f || style != SelStyle.LIQUID || particlesAlive())

    // ───────── 粒子池（星屑） ─────────
    private val N = 40
    private val ppx = FloatArray(N); private val ppy = FloatArray(N); private val pvx = FloatArray(N); private val pvy = FloatArray(N)
    private val plife = FloatArray(N); private val psz = FloatArray(N); private val pcol = IntArray(N)
    private var pnext = 0

    private fun particlesAlive(): Boolean { for (i in 0 until N) if (plife[i] > 0f) return true; return false }

    fun burst(n: Int, x: Float, y: Float, dir: Float) {
        for (i in 0 until n) {
            val k = pnext; pnext = (pnext + 1) % N
            val a = Random.nextFloat() * 2f * PI.toFloat()
            val v = (30f + Random.nextFloat() * 90f) * dp
            ppx[k] = x; ppy[k] = y
            pvx[k] = cos(a) * v + dir * 60f * dp; pvy[k] = sin(a) * v - 20f * dp
            plife[k] = 1f; psz[k] = (1.6f + Random.nextFloat() * 2.2f) * dp
            pcol[k] = when (i % 4) { 0 -> colorA; 1 -> colorB; 2 -> colorC; else -> Color.WHITE }
        }
    }

    // ───────── 绘制用的公共对象 ─────────
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; isDither = true }
    private val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    private val glowGradient = RadialGradient(0f, 0f, 1f, intArrayOf(Color.WHITE, Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
    private val motionPath = Path()
    private val pulseRing = RectF()
    private var transitionEnergy = 0f
    private var transitionDirection = 1f
    private var transitionX = 0f
    private var transitionY = 0f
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
    private lateinit var transitionSweep: LinearGradient // 候选切换时扫过的柔和高光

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
        transitionSweep = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(Color.TRANSPARENT, Color.WHITE, Color.TRANSPARENT), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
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
        transitionEnergy = max(0f, transitionEnergy - dt * 1.75f)
        val n = if (dt > 0.017f) 2 else 1                                      // 帧间隔长一点就多算一步，弹簧更稳
        for (i in 0 until n) { val d = dt / n; sl.step(d, 0.55f); sr.step(d, 0.55f); st.step(d, 0.7f); sb.step(d, 0.7f) }
        for (i in 0 until N) if (plife[i] > 0f) {
            plife[i] -= dt * 1.4f; pvy[i] += 120f * dp * dt; ppx[i] += pvx[i] * dt; ppy[i] += pvy[i] * dt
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
        val transition = transitionEnergy.coerceIn(0f, 1f)
        val haloAlpha = (transition * 82f + pulse * 110f).toInt().coerceIn(0, 180)
        if (haloAlpha > 0) {
            glow.shader = glowGradient
            glow.color = withA(colorB, haloAlpha)
            m.setScale(max(1f, w * 0.62f), max(1f, h * 2.8f))
            m.postTranslate(transitionX, transitionY)
            glowGradient.setLocalMatrix(m)
            c.drawRoundRect(l - 5f * dp, t - 4f * dp, r + 5f * dp, b + 4f * dp, h * 0.72f, h * 0.72f, glow)
            glow.shader = null
        }
        if (transition > 0.02f) {
            val sweepX = if (transitionDirection > 0f) l + w * (1f - transition) else r - w * (1f - transition)
            m.setScale(44f * dp, 1f)
            m.postTranslate(sweepX - 22f * dp, 0f)
            transitionSweep.setLocalMatrix(m)
            highlight.shader = transitionSweep
            highlight.alpha = (transition * 175f).toInt()
            highlight.color = Color.WHITE
            c.drawRoundRect(l, t, r, b, h / 2f, h / 2f, highlight)
            highlight.shader = null
        }
        when (style) {
            SelStyle.LIQUID -> {
                shade(rainbowH, w, 1f, l, 0f)
                fill.shader = rainbowH; fill.alpha = 235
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
                val y = b + 3.5f * dp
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
                val flick = 0.88f + 0.12f * sin(time * 38f)
                fill.shader = null; fill.color = withA(colorB, (26 * flick).toInt()); capsule(c, l, t, r, b, fill)
                line.shader = null; line.color = withA(colorB, (210 * flick).toInt()); line.strokeWidth = 1.3f * dp; capsule(c, l, t, r, b, line)
                c.save()                                                           // 扫描线：只在胶囊里面
                clip.reset(); rf.set(l, t, r, b); clip.addRoundRect(rf, h / 2f, h / 2f, Path.Direction.CW); c.clipPath(clip)
                val sy = t + h * ((time * 0.9f) % 1f)
                line.color = withA(Color.WHITE, 150); line.strokeWidth = 1.6f * dp; c.drawLine(l, sy, r, sy, line)
                line.color = withA(colorB, 60); line.strokeWidth = 7f * dp; c.drawLine(l, sy - 4f * dp, r, sy - 4f * dp, line)
                c.restore()
                line.color = withA(colorB, 255); line.strokeWidth = 1.8f * dp                  // 四角的取景框
                val q = 6f * dp; val o = 3f * dp
                c.drawLine(l - o, t - o, l - o + q, t - o, line); c.drawLine(l - o, t - o, l - o, t - o + q, line)
                c.drawLine(r + o, t - o, r + o - q, t - o, line); c.drawLine(r + o, t - o, r + o, t - o + q, line)
                c.drawLine(l - o, b + o, l - o + q, b + o, line); c.drawLine(l - o, b + o, l - o, b + o - q, line)
                c.drawLine(r + o, b + o, r + o - q, b + o, line); c.drawLine(r + o, b + o, r + o, b + o - q, line)
            }
            SelStyle.GLASS -> {
                fill.shader = null
                for (i in 3 downTo 1) { fill.color = Color.argb(14, 0, 0, 0); capsule(c, l - i * dp, t + i * 1.3f * dp, r + i * dp, b + i * 1.8f * dp, fill) }   // 一层层叠出柔和的投影
                fill.color = Color.argb(46, 255, 255, 255); capsule(c, l, cy - hh, r, cy + hh, fill)
                shade(glassTopV, 1f, hh * 1.1f, 0f, cy - hh); fill.shader = glassTopV
                capsule(c, l + 1f, cy - hh + 1f, r - 1f, cy + hh * 0.1f, fill); fill.shader = null
                // 边沿的色散：红、蓝各偏一点点，像玻璃的折射
                line.shader = null; line.strokeWidth = 1f * dp
                line.color = Color.argb(80, 255, 60, 90); capsule(c, l - 0.6f * dp, cy - hh, r - 0.6f * dp, cy + hh, line)
                line.color = Color.argb(80, 60, 140, 255); capsule(c, l + 0.6f * dp, cy - hh, r + 0.6f * dp, cy + hh, line)
                shade(rimV, 1f, hh * 2f, 0f, cy - hh); line.shader = rimV; line.strokeWidth = 1.3f * dp
                capsule(c, l, cy - hh, r, cy + hh, line); line.shader = null
                fill.color = Color.argb(200, 255, 255, 255)
                rf.set(l + h * 0.35f, cy - hh + 2f * dp, l + h * 0.35f + 9f * dp, cy - hh + 4.2f * dp); c.drawRoundRect(rf, 2f * dp, 2f * dp, fill)   // 一小段高光
            }
            SelStyle.STARDUST -> {
                shade(rainbowH, w, 1f, l, 0f)
                fill.shader = rainbowH; fill.alpha = 215
                capsule(c, l, cy - hh, r, cy + hh, fill)
                fill.shader = null
                fill.color = Color.argb(60, 255, 255, 255); capsule(c, l + 2f * dp, cy - hh + 2f * dp, r - 2f * dp, cy - 1f * dp, fill)
            }
        }
        // 粒子：星屑效果，其他效果点选时也可以调用 burst
        for (i in 0 until N) if (plife[i] > 0f) {
            val a = plife[i].coerceIn(0f, 1f)
            fill.shader = null; fill.color = withA(pcol[i], (a * 255f).toInt()); c.drawCircle(ppx[i], ppy[i], psz[i] * (0.5f + 0.5f * a), fill)
            fill.color = withA(pcol[i], (a * 70f).toInt()); c.drawCircle(ppx[i], ppy[i], psz[i] * 2.4f * a, fill)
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