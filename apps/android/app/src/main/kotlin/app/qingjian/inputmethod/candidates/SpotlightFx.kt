package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/*
 * 聚光灯，按真实舞台灯的样子做，不是"一个会移动的亮块"：
 *
 *   · 灯是固定在上方的，选中项变了，是"灯头转过去"。电机有速度上限和加速度上限，所以起步慢、中间快、到位前减速，
 *     走出一条 S 形曲线，到位时极轻微地过冲再回正，不是弹簧那种来回晃
 *   · 灯头转动时会稍微失焦：光斑变大变淡，到位后重新对焦收紧，像真的在"对焦"
 *   · 灯泡有热惯性：第一次亮起有 0.1 秒的升温，带一点灯丝的闪烁；熄灭时慢慢暗下去，颜色从白变回暖黄（钨丝灯的特性）
 *   · 光束有体积感：边缘柔和（几层叠出来的渐变），从上往下由虚到实，到光斑处最亮
 *   · 斜着照的时候光斑被拉长、亮度按余弦定律降低：灯在正上方，所以屏幕两端的候选被照得略暗略宽
 *   · 光束里有灰尘：尘埃固定在空间里缓缓漂浮，只有光束扫过时才被照亮；灯转动时，灰尘一闪一闪地出现又消失，
 *     这是最能让人觉得"这是真的光"的细节
 *   · 其他候选按到光斑中心的距离变暗，是平滑的明暗过渡，不是统一变暗
 *   · 点选上屏时灯泡闪一下，光斑中心拉出一道横向的光芒（像镜头里的光晕）
 *
 * 光和光束用 SCREEN（滤色）混合，叠在任何背景上都只会变亮，不会发灰。所有渐变都画一次、每帧只改变换矩阵。
 */
class SpotlightFx(private val dp: Float) {

    var color = 0xFFFFF1D6.toInt()               // 灯光颜色：偏暖的白
        set(v) { field = v; rebuild() }
    var ambient = 0.58f                           // 完全没被照到的候选，文字亮度保留多少
    var beamTopY = Float.NaN                      // 光束从这个 y 往下才可见（避开上面的拼音行）。NaN 表示从画布顶部开始
    var intensity = 1f                            // 总亮度倍数

    // ───────── 状态 ─────────
    private var has = false
    private var ax = 0f; private var av = 0f                          // 灯头瞄准的位置（光斑中心的 x）和它的速度
    private var tcx = 0f; private var tcy = 0f; private var tw = 0f; private var th = 0f
    private var poolWidth = 0f; private var poolWv = 0f; private var poolH = 0f; private var cy = 0f
    private var lamp = 0f                                              // 灯泡亮度 0..1，有热惯性
    private var flash = 0f
    private var time = 0f
    private var speedN = 0f

    val needsFrames: Boolean get() = has || lamp > 0.005f
    val textBoost: Float get() = lamp

    // ───────── 灰尘 ─────────
    private val M = 26
    private val mx = FloatArray(M); private val my = FloatArray(M)
    private val mvx = FloatArray(M); private val mvy = FloatArray(M)
    private val mph = FloatArray(M); private val msz = FloatArray(M)
    private var motesReady = false

    // ───────── 绘制用对象 ─────────
    private val screen = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN) }
    private val mat = Matrix()
    private val path = Path()
    private val bounds = Rect()
    private val rect = RectF()
    private lateinit var poolN: RadialGradient; private lateinit var poolW: RadialGradient          // 中性白 / 暖黄 两套
    private lateinit var beamN: LinearGradient; private lateinit var beamW: LinearGradient

    private val layerScale = floatArrayOf(1.00f, 1.10f, 1.24f, 1.42f)     // 光束的四层：越往外越宽越淡，叠出柔和的边缘
    private val layerAlpha = intArrayOf(30, 20, 13, 8)

    init { rebuild() }

    private fun withA(c: Int, a: Int) = Color.argb(a.coerceIn(0, 255), Color.red(c), Color.green(c), Color.blue(c))
    private fun mix(a: Int, b: Int, k: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * k).toInt(), (Color.green(a) + (Color.green(b) - Color.green(a)) * k).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).toInt())
    private fun smooth(x: Float): Float { val v = x.coerceIn(0f, 1f); return v * v * (3f - 2f * v) }

    private fun rebuild() {
        val warm = mix(color, 0xFFFF9A3C.toInt(), 0.65f)                  // 灯丝没烧到全亮时是橙黄色
        poolN = pool(color); poolW = pool(warm)
        beamN = beam(color); beamW = beam(warm)
    }

    private fun pool(c: Int) = RadialGradient(0f, 0f, 1f,
        intArrayOf(withA(c, 255), withA(c, 205), withA(c, 95), withA(c, 0)), floatArrayOf(0f, 0.30f, 0.65f, 1f), Shader.TileMode.CLAMP)

    private fun beam(c: Int) = LinearGradient(0f, 0f, 0f, 1f,
        intArrayOf(withA(c, 0), withA(c, 255), withA(c, 215)), floatArrayOf(0f, 0.38f, 1f), Shader.TileMode.CLAMP)

    // ───────── 外部接口 ─────────
    /** 选中项的位置：灯头会转过去。第一次出现时灯泡从暗开始升温 */
    fun setTarget(l: Float, r: Float, t: Float, b: Float, jump: Boolean = false) {
        tcx = (l + r) / 2f; tcy = (t + b) / 2f; tw = r - l; th = b - t
        if (!has) { ax = tcx; av = 0f; poolWidth = wanted(); poolWv = 0f; poolH = th * 1.2f + 8f * dp; cy = tcy }
        has = true
    }

    /** 候选没有了：灯熄灭（慢慢暗下去，不是突然消失） */
    fun clear() { has = false }

    /** 点选上屏：灯泡闪一下 */
    fun pulse() { flash = 1f }

    /** 某个 x 位置被照亮的程度（0 ~ 1）。用来决定这个位置上的候选文字多亮：没被照到的是 ambient，光斑中心是 1 */
    fun lightAt(x: Float): Float {
        val d = (x - ax) / (max(poolWidth, 1f) * 0.95f)
        return ambient + (1f - ambient) * lamp * exp(-d * d * 1.6f)
    }

    private fun wanted() = tw * 1.18f + 14f * dp

    /**
     * 文字的实体投影：光线从灯头射向候选，投影落在文字背光侧。
     * 横向方向取光线的反向；文字相当于离开投影面的微小高度，
     * 斜入射时影子拉长，正上方照射时影子短。不是贴字描边/发光。
     */
    fun textCastShadow(centerX: Float, maxOffsetDp: Float = 16f): FloatArray {
        if (!has && lamp < 0.02f) return floatArrayOf(0f, 0f, 0f)
        val srcY = if (beamTopY.isNaN()) bounds.top.toFloat() else max(beamTopY, bounds.top.toFloat())
        val lx = bounds.exactCenterX()
        val lightHeight = (cy - srcY).coerceAtLeast(24f * dp)
        val horizontal = centerX - lx
        // 光线斜率决定投影长度：越靠近侧向照射，阴影越长；正顶光则收短。
        val incidence = (abs(horizontal) / lightHeight).coerceIn(0f, 1.8f)
        val textHeight = 20f * dp
        val projectedLength = (textHeight * incidence * 0.72f + 3.5f * dp)
            .coerceIn(3.5f * dp, maxOffsetDp * dp)
        val lit = lightAt(centerX).coerceIn(0f, 1f)
        val focus = (1f - speedN * 0.35f).coerceIn(0.55f, 1f)
        val strength = (lit * lamp * focus * intensity).coerceIn(0f, 1f)
        // 反向于光束横向投射；垂直落在文字下方，形成离开字形的真实 cast shadow。
        val dx = -kotlin.math.sign(horizontal) * projectedLength
        val dy = (2.5f + incidence * 5.5f) * dp
        val alpha = (0.22f + 0.38f * strength).coerceIn(0.12f, 0.62f)
        return floatArrayOf(dx, dy, alpha)
    }

    /** 投影边缘自然柔化，灯头转动时略微失焦，但保留字形主体。 */
    fun textCastShadowBlur(): Float = (1.4f + speedN * 1.2f) * dp

    // ───────── 每帧 ─────────
    fun step(dtIn: Float) {
        val dt = min(dtIn, 0.033f)
        time += dt
        val n = if (dt > 0.017f) 2 else 1
        for (i in 0 until n) sub(dt / n)
        // 灯泡：升温快（0.1 秒），降温慢（0.42 秒）
        val tgt = if (has) 1f else 0f
        val tau = if (tgt > lamp) 0.10f else 0.42f
        lamp += (tgt - lamp) * (1f - exp(-dt / tau))
        flash = max(0f, flash - dt * 3.5f)
        stepMotes(dt)
    }

    private fun sub(dt: Float) {
        // 电机：位置误差 → 期望速度（限速）→ 加速度（限加速度），走出 S 形曲线
        val err = tcx - ax
        val vMax = 900f * dp
        val aMax = 7000f * dp
        val vDes = (err * 9f).coerceIn(-vMax, vMax)
        val a = ((vDes - av) * 15f).coerceIn(-aMax, aMax)
        av += a * dt
        ax += av * dt
        if (abs(err) < 0.05f * dp && abs(av) < 2f * dp) { ax = tcx; av = 0f }       // 到位后不再蠕动
        speedN = min(1f, abs(av) / (520f * dp))
        // 对焦：转动时稍微失焦（光斑变大），到位后重新收紧；变化用一个略欠阻尼的弹簧，收紧时有极轻微的过冲
        val wT = wanted() * (1f + 0.14f * speedN)
        poolWv += (160f * (wT - poolWidth) - 2f * 0.8f * sqrt(160f) * poolWv) * dt
        poolWidth += poolWv * dt
        val k = 1f - exp(-dt * 14f)
        poolH += (th * 1.2f + 8f * dp - poolH) * k
        cy += (tcy - cy) * (1f - exp(-dt * 16f))
    }

    private fun stepMotes(dt: Float) {
        if (!motesReady) return
        val damp = exp(-0.8f * dt)
        for (i in 0 until M) {
            mvx[i] = (mvx[i] + (Random.nextFloat() - 0.5f) * 10f * dp * dt) * damp          // 布朗运动，很缓慢
            mvy[i] = (mvy[i] + (Random.nextFloat() - 0.5f) * 7f * dp * dt + 0.6f * dp * dt) * damp   // 极缓慢地下沉
            mx[i] += mvx[i] * dt; my[i] += mvy[i] * dt
            val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
            if (mx[i] < bounds.left) mx[i] += w else if (mx[i] > bounds.right) mx[i] -= w
            if (my[i] < bounds.top) my[i] += h else if (my[i] > bounds.bottom) my[i] -= h
        }
    }

    private fun shade(sh: Shader, sx: Float, sy: Float, tx: Float, ty: Float) { mat.setScale(sx, sy); mat.postTranslate(tx, ty); sh.setLocalMatrix(mat) }

    private fun layerPaint(warmShader: Shader, neutralShader: Shader, m: Float, alpha: Float, draw: () -> Unit) {
        // 灯泡没亮到全亮时，叠两层：暖黄的占 (1-m)，中性白的占 m，颜色随亮度从暖黄平滑过渡到白
        if (m < 0.999f) { screen.shader = warmShader; screen.alpha = (alpha * (1f - m) * 255f).toInt().coerceIn(0, 255); draw() }
        if (m > 0.001f) { screen.shader = neutralShader; screen.alpha = (alpha * m * 255f).toInt().coerceIn(0, 255); draw() }
    }

    fun draw(c: Canvas) {
        if (lamp < 0.004f) return
        c.getClipBounds(bounds)
        if (!motesReady && bounds.width() > 0) {
            for (i in 0 until M) {
                mx[i] = bounds.left + Random.nextFloat() * bounds.width(); my[i] = bounds.top + Random.nextFloat() * bounds.height()
                mph[i] = Random.nextFloat() * 6.28f; msz[i] = (0.8f + Random.nextFloat() * 1.0f) * dp
            }
            motesReady = true
        }
        val sx = bounds.exactCenterX()                                  // 灯固定在面板上方正中
        val H = max(150f * dp, bounds.width() * 0.6f)                   // 灯到光斑平面的距离
        val srcY = cy - H
        val tanP = (ax - sx) / H
        val cosP = 1f / sqrt(1f + tanP * tanP)                          // 光线与平面法线夹角的余弦
        val wd = poolWidth / (0.35f + 0.65f * cosP)                         // 斜着照，光斑被拉长
        val flick = 1f + (1f - lamp) * 0.10f * sin(time * 70f) + 0.008f * sin(time * 53f + 1f)   // 升温阶段灯丝的闪烁
        val e = lamp * intensity * (0.62f + 0.38f * cosP * cosP * cosP) *                          // 余弦定律：斜着照更暗
            (1f - 0.12f * speedN) * (1f + 0.6f * flash) * flick                                  // 转动时能量分散，亮度略降；上屏时闪一下
        val m = smooth(lamp)

        beam(c, sx, srcY, wd, e, m)
        poolDraw(c, wd, e, m)
        motes(c, sx, srcY, wd, e)
        if (flash > 0.02f) {                                            // 光芒：光斑中心一道很细的横向亮线，一闪而过
            shade(poolN, wd * 0.95f, 2.2f * dp, ax, cy)
            screen.shader = poolN; screen.alpha = (flash * 0.8f * 255f).toInt().coerceIn(0, 255)
            rect.set(ax - wd, cy - 5f * dp, ax + wd, cy + 5f * dp); c.drawRect(rect, screen)
        }
        screen.shader = null
    }

    /** 光束：一个由灯指向光斑的梯形，四层叠加出柔和的边缘，从上往下由虚到实 */
    private fun beam(c: Canvas, sx: Float, srcY: Float, wd: Float, e: Float, m: Float) {
        val topY = if (beamTopY.isNaN()) bounds.top.toFloat() else max(beamTopY, bounds.top.toFloat())
        val bottomY = cy + poolH * 0.25f
        val span = cy - srcY
        val tTop = (topY - srcY) / span
        val tBot = (bottomY - srcY) / span
        for (i in layerScale.indices) {
            val half = wd / 2f * layerScale[i]
            val axisTop = sx + (ax - sx) * tTop; val axisBot = sx + (ax - sx) * tBot
            path.reset()
            path.moveTo(axisTop - half * tTop, topY); path.lineTo(axisTop + half * tTop, topY)
            path.lineTo(axisBot + half * tBot, bottomY); path.lineTo(axisBot - half * tBot, bottomY); path.close()
            shade(beamW, 1f, bottomY - topY, 0f, topY); shade(beamN, 1f, bottomY - topY, 0f, topY)
            layerPaint(beamW, beamN, m, layerAlpha[i] / 255f * e * 4f) { c.drawPath(path, screen) }
        }
    }

    /** 光斑：三层椭圆（外晕、主光斑、中心热点），都是径向渐变 */
    private fun poolDraw(c: Canvas, wd: Float, e: Float, m: Float) {
        val s = floatArrayOf(1.9f, 1.0f, 0.55f)
        val a = floatArrayOf(0.22f, 0.62f, 0.50f)
        for (i in 0 until 3) {
            val rw = wd / 2f * s[i]; val rh = poolH / 2f * s[i]
            shade(poolW, rw, rh, ax, cy); shade(poolN, rw, rh, ax, cy)
            rect.set(ax - rw, cy - rh, ax + rw, cy + rh)
            layerPaint(poolW, poolN, m, a[i] * e) { c.drawOval(rect, screen) }
        }
    }

    /** 灰尘：固定在空间里，只有落在光束内才被照亮；灯一转，它们就一闪一闪地出现和消失 */
    private fun motes(c: Canvas, sx: Float, srcY: Float, wd: Float, e: Float) {
        if (!motesReady) return
        val span = cy - srcY
        for (i in 0 until M) {
            val t = (my[i] - srcY) / span
            if (t <= 0f || t > 1.2f) continue
            val axis = sx + (ax - sx) * t
            val half = max(1f, wd / 2f * t)
            val d = abs(mx[i] - axis) / half
            val lit = smooth(1.15f - d)                                   // 光束里面亮，边缘渐隐
            if (lit <= 0.01f) continue
            val tw = 0.55f + 0.45f * sin(time * 2.1f + mph[i] * 3f)       // 每颗灰尘自己的明暗起伏
            val a = (lit * tw * min(1f, e) * 0.85f * 255f).toInt().coerceIn(0, 255)
            dot.color = Color.argb(a, 255, 248, 232)
            c.drawCircle(mx[i], my[i], msz[i], dot)
        }
    }
}

/* ═════════════ 单独使用 ═════════════

val spot = SpotlightFx(dp)
spot.beamTopY = pinyinRow.bottom.toFloat()         // 光束从拼音行下面开始，不照到拼音文字

spot.setTarget(chip.left, chip.right, chip.top, chip.bottom)     // 选中项变了：灯头转过去
spot.step(dt); spot.draw(canvas)                                  // 先画光，再画候选文字
// 每个候选文字的亮度：textPaint.alpha = (255 * spot.lightAt(chipCenterX)).toInt()
// 选中项文字再提亮一点：spot.textBoost（0 ~ 1）
spot.pulse()                                                      // 点选上屏
spot.clear()                                                      // 没有候选：灯慢慢熄灭
if (spot.needsFrames) postInvalidateOnAnimation()                 // 灰尘一直在飘，亮着的时候要持续刷新

══════════════════════════════════════════ */