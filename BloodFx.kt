package com.example.keyboard   // 改成你的包名

import android.graphics.*
import kotlin.math.*
import kotlin.random.Random

/**
 * 更逼真的血液：
 *   · 飞溅：大小不一的血滴（多数很小，少数大滴），沿速度方向拖出细长尾迹，大滴带高光
 *   · 落点：血滴落地后变成略带拉长的小血点，朝向与飞行方向一致
 *   · 血迹：预渲染的不规则血泊——中心厚、颜色深，边缘薄、偏亮且半透明，
 *           周围有卫星小点和细溅射线，刚溅出时有湿润反光
 *   · 变干：颜色从鲜红渐变到暗红褐色，最后淡出
 */
class BloodFx(private val dp: Float) {
    var enabled = true

    private companion object {
        const val TWO_PI = 6.2831855f
        const val P_N = 72           // 飞行中的血滴
        const val D_N = 64           // 落地的血点
        const val S_N = 8            // 血迹
        const val V_N = 3            // 血迹样式数
    }

    // 飞行中的血滴
    private val px = FloatArray(P_N);  private val py = FloatArray(P_N)
    private val pvx = FloatArray(P_N); private val pvy = FloatArray(P_N)
    private val plife = FloatArray(P_N); private val pdecay = FloatArray(P_N)
    private val psize = FloatArray(P_N)
    private val pcol = IntArray(P_N)
    private var pCur = 0

    // 落地的血点
    private val dX = FloatArray(D_N);  private val dY = FloatArray(D_N)
    private val dSize = FloatArray(D_N); private val dAng = FloatArray(D_N)
    private val dStretch = FloatArray(D_N); private val dAge = FloatArray(D_N)
    private var dCur = 0

    // 血迹
    private val sX = FloatArray(S_N);  private val sY = FloatArray(S_N)
    private val sRot = FloatArray(S_N); private val sSize = FloatArray(S_N)
    private val sAge = FloatArray(S_N)
    private val sVar = IntArray(S_N)
    private var sCur = 0

    private val fresh = intArrayOf(0xFFD0141E.toInt(), 0xFFB0101A.toInt(), 0xFF98101A.toInt())     // 鲜血：亮红
    private val dried = 0xFF4A1A14.toInt()                                                           // 干血：暗褐

    private val bs = (44f * dp).toInt().coerceAtLeast(16)      // 血迹位图边长
    private val r0px = bs * 0.28f                              // 位图里主血泊的半径
    private val half = bs / 2f
    private val stainBmp: Array<Bitmap> = Array(V_N) { renderStain(it * 37 + 5) }
    private val ageFilters: Array<ColorFilter> = Array(6) { k ->
        val t = k / 5f
        LightingColorFilter(                                       // 变干：整体变暗并偏褐
            Color.rgb((255 - 135 * t).toInt(), (255 - 185 * t).toInt(), (255 - 190 * t).toInt()),
            Color.rgb(0, (26 * t).toInt(), (9 * t).toInt())
        )
    }

    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val bmpP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rf = RectF()

    init { clear() }

    private fun rnd(a: Float, b: Float) = a + Random.nextFloat() * (b - a)
    private fun deg(r: Float) = r * 57.29578f

    private fun withAlpha(color: Int, a: Int): Int {
        val al = ((color ushr 24) * a.coerceIn(0, 255)) / 255
        return (al shl 24) or (color and 0x00FFFFFF)
    }

    private fun lerpColor(x: Int, y: Int, t: Float): Int {
        fun ch(p: Int, q: Int) = (p + (q - p) * t).toInt()
        return Color.argb(255, ch(Color.red(x), Color.red(y)), ch(Color.green(x), Color.green(y)),
            ch(Color.blue(x), Color.blue(y)))
    }

    /** 预渲染一张血泊：薄外缘 + 多个重叠的椭圆（中心深、边缘亮）+ 卫星小点 + 溅射线 + 反光 */
    private fun renderStain(seed: Int): Bitmap {
        val bmp = Bitmap.createBitmap(bs, bs, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rnd = Random(seed)
        val cx = bs / 2f
        val cy = bs / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        // 薄薄的外缘：半透明偏亮的红
        p.shader = RadialGradient(cx, cy, r0px * 1.5f,
            intArrayOf(0x66D0161F, 0x33D0161F, 0x00D0161F), floatArrayOf(0.5f, 0.8f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r0px * 1.5f, p)

        // 主血泊：7 个重叠椭圆，每个都是中心很深、边缘稍亮且半透明
        for (j in 0 until 7) {
            val ang = rnd.nextFloat() * TWO_PI
            val d = r0px * rnd.nextFloat() * 0.55f
            val rx = r0px * (0.5f + rnd.nextFloat() * 0.4f)
            val ry = rx * (0.6f + rnd.nextFloat() * 0.4f)
            c.save()
            c.translate(cx + cos(ang) * d, cy + sin(ang) * d)
            c.rotate(rnd.nextFloat() * 180f)
            p.shader = RadialGradient(0f, 0f, rx,
                intArrayOf(0xFF6E0A12.toInt(), 0xFFA80F19.toInt(), 0xE6D0161F.toInt()),
                floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            c.drawOval(RectF(-rx, -ry, rx, ry), p)
            c.restore()
        }

        // 卫星小点：沿径向拉长
        for (j in 0 until 16) {
            val ang = rnd.nextFloat() * TWO_PI
            val dist = r0px * (1.05f + rnd.nextFloat() * 0.65f)
            val rr = r0px * (0.04f + rnd.nextFloat() * rnd.nextFloat() * 0.2f)
            c.save()
            c.translate(cx + cos(ang) * dist, cy + sin(ang) * dist)
            c.rotate(deg(ang))
            p.shader = RadialGradient(0f, 0f, rr * 1.6f,
                intArrayOf(0xFF6E0A12.toInt(), 0xFFA80F19.toInt(), 0xDDD0161F.toInt()),
                floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            c.drawOval(RectF(-rr * 1.5f, -rr, rr * 1.5f, rr), p)
            c.restore()
        }

        // 溅射的细线
        p.shader = null
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        val path = Path()
        for (j in 0 until 6) {
            val ang = rnd.nextFloat() * TWO_PI
            val a0 = r0px * 0.8f
            val a1 = r0px * (1.3f + rnd.nextFloat() * 0.35f)
            val bend = (rnd.nextFloat() - 0.5f) * 0.6f
            p.color = 0xCCA80F19.toInt()
            p.strokeWidth = r0px * (0.05f + rnd.nextFloat() * 0.05f)
            path.rewind()
            path.moveTo(cx + cos(ang) * a0, cy + sin(ang) * a0)
            path.quadTo(cx + cos(ang + bend) * (a0 + a1) / 2f, cy + sin(ang + bend) * (a0 + a1) / 2f,
                cx + cos(ang) * a1, cy + sin(ang) * a1)
            c.drawPath(path, p)
        }

        return bmp
    }

    // ───────── 对外接口 ─────────

    /** 飞溅一团血滴：ang 为主方向，spread 为扩散角（弧度），speed 为最大速度（px/s） */
    fun splash(x: Float, y: Float, n: Int, ang: Float, spread: Float, speed: Float) {
        if (!enabled) return
        repeat(n) {
            val i = pCur
            pCur = (pCur + 1) % P_N
            val a = ang + (Random.nextFloat() - 0.5f) * spread
            val big = Random.nextFloat() < 0.18f
            val sp = speed * (if (big) rnd(0.35f, 0.7f) else rnd(0.5f, 1.15f))
            px[i] = x; py[i] = y
            pvx[i] = cos(a) * sp; pvy[i] = sin(a) * sp
            psize[i] = (if (big) rnd(1.5f, 2.4f) else rnd(0.45f, 1.2f)) * dp
            plife[i] = 1f
            pdecay[i] = 1f / rnd(0.35f, 0.9f)
            pcol[i] = fresh[Random.nextInt(fresh.size)]
        }
    }

    /** 留下一摊血迹，size 为血泊半径（px） */
    fun stain(x: Float, y: Float, size: Float) {
        if (!enabled) return
        val k = sCur
        sCur = (sCur + 1) % S_N
        sX[k] = x; sY[k] = y; sSize[k] = size
        sRot[k] = rnd(0f, 360f); sAge[k] = 0f
        sVar[k] = Random.nextInt(V_N)
    }

    fun clear() {
        for (i in 0 until P_N) plife[i] = 0f
        for (i in 0 until D_N) dAge[i] = 99f
        for (i in 0 until S_N) sAge[i] = 99f
    }

    private fun land(i: Int) {
        if (psize[i] < 0.5f * dp) return
        val k = dCur
        dCur = (dCur + 1) % D_N
        val sp = hypot(pvx[i], pvy[i])
        dX[k] = px[i]; dY[k] = py[i]
        dSize[k] = psize[i] * 1.15f
        dAng[k] = deg(atan2(pvy[i], pvx[i]))
        dStretch[k] = 1f + min(sp / (60f * dp), 1.2f)           // 速度越快，血点越被拉长
        dAge[k] = 0f
    }

    fun update(dt: Float) {
        val drag = max(0f, 1f - 4.2f * dt)
        for (i in 0 until P_N) {
            if (plife[i] <= 0f) continue
            pvx[i] *= drag; pvy[i] *= drag
            px[i] += pvx[i] * dt; py[i] += pvy[i] * dt
            plife[i] -= pdecay[i] * dt
            if (plife[i] <= 0f) land(i)
        }
        for (i in 0 until D_N) if (dAge[i] < 22f) dAge[i] += dt
        for (i in 0 until S_N) if (sAge[i] < 24f) sAge[i] += dt
    }

    // ───────── 绘制 ─────────

    /** 地面上的血迹和血点：画在虫子下面 */
    fun drawGround(c: Canvas, a: Int) {
        if (!enabled) return
        for (k in 0 until S_N) {
            val age = sAge[k]
            if (age > 24f) continue
            val grow = 1f - exp(-age * 5f)
            val s = sSize[k] * (0.35f + 0.65f * grow)             // 迅速扩散开
            val fade = if (age < 18f) 1f else 1f - (age - 18f) / 6f
            bmpP.colorFilter = ageFilters[min(5, (age / 3.5f).toInt())]
            bmpP.alpha = (a * fade * 0.95f).toInt().coerceIn(0, 255)
            val sc = s / r0px
            c.save()
            c.translate(sX[k], sY[k]); c.rotate(sRot[k]); c.scale(sc, sc)
            c.drawBitmap(stainBmp[sVar[k]], -half, -half, bmpP)
            if (age < 5f) {                                        // 刚溅出时表面湿润反光，随变干逐渐消失
                fillP.color = withAlpha(0xFFFFFFFF.toInt(), (a * 0.33f * (1f - age / 5f) * fade).toInt())
                rf.set(-r0px * 0.5f, -r0px * 0.55f, -r0px * 0.05f, -r0px * 0.15f)
                c.drawOval(rf, fillP)
            }
            c.restore()
        }
        bmpP.colorFilter = null

        for (i in 0 until D_N) {
            val age = dAge[i]
            if (age > 22f) continue
            val col = lerpColor(0xFFB0121A.toInt(), dried, min(1f, age / 9f))
            val fade = if (age < 16f) 1f else 1f - (age - 16f) / 6f
            val r = dSize[i]
            c.save()
            c.translate(dX[i], dY[i]); c.rotate(dAng[i])
            fillP.color = withAlpha(col, (a * fade * 0.95f).toInt())
            rf.set(-r * dStretch[i], -r * 0.75f, r * dStretch[i], r * 0.75f)
            c.drawOval(rf, fillP)
            if (age < 4f && r > 0.9f * dp) {                      // 刚落地时的湿润反光
                fillP.color = withAlpha(0xFFFFFFFF.toInt(), (a * 0.4f * (1f - age / 4f)).toInt())
                c.drawCircle(-r * dStretch[i] * 0.3f, -r * 0.25f, r * 0.22f, fillP)
            }
            c.restore()
        }
    }

    /** 空中飞溅的血滴：画在虫子上面 */
    fun drawAir(c: Canvas, a: Int) {
        if (!enabled) return
        for (i in 0 until P_N) {
            val l = plife[i]
            if (l <= 0f) continue
            val al = (a * min(1f, l * 2.5f)).toInt()
            val sp = hypot(pvx[i], pvy[i])
            val tail = min(sp * 0.04f, 9f * dp)                   // 尾迹长度随速度
            if (sp > 1f) {
                strokeP.color = withAlpha(pcol[i], (al * 0.55f).toInt())
                strokeP.strokeWidth = psize[i] * 0.85f
                c.drawLine(px[i], py[i], px[i] - pvx[i] / sp * tail, py[i] - pvy[i] / sp * tail, strokeP)
            }
            fillP.color = withAlpha(pcol[i], al)
            c.drawCircle(px[i], py[i], psize[i] * 0.62f, fillP)
            if (psize[i] > 1.3f * dp) {                           // 大滴的高光
                fillP.color = withAlpha(0xFFFFFFFF.toInt(), (al * 0.5f).toInt())
                c.drawCircle(px[i] - psize[i] * 0.2f, py[i] - psize[i] * 0.2f, psize[i] * 0.16f, fillP)
            }
        }
    }
}
