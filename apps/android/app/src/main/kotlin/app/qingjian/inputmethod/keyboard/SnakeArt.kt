package app.qingjian.inputmethod.keyboard

import android.graphics.*
import kotlin.math.*
import kotlin.random.Random

/** 蛇的花纹类型 */
enum class SnakeKind { STRIPED, SADDLED, BANDED, GREEN }

/**
 * 一条蛇的皮肤：种类和颜色。每次出现调用 SnakeSkin.random() 随机生成，
 * 共 11 种配色（束带蛇、红侧束带蛇、玉米蛇、鼠蛇、牛蛇、奶蛇、王蛇、翠青蛇……），
 * 每种再对色相、饱和度、明度做小幅随机偏移，所以几乎不会两次一样。
 */
class SnakeSkin(
    val kind: SnakeKind,
    val base: Int,        // 背部底色
    val belly: Int,       // 腹部 / 身体两侧边缘的颜色
    val pattern: Int,     // 主花纹色（条纹 / 鞍斑 / 斑点）
    val pattern2: Int,    // 次花纹色（脊线 / 横纹）
    val outline: Int,     // 花纹描边色
    val iris: Int,        // 虹膜颜色
    val head: Int,        // 头部底色
    val bands: IntArray   // 环带颜色序列（仅 BANDED 使用）
) {
    companion object {
        private var cur: Random = Random.Default          // 生成皮肤时临时换成带种子的随机源
        private fun rnd(a: Float, b: Float) = a + cur.nextFloat() * (b - a)
        private fun c(v: Long) = v.toInt()

        private fun jit(col: Int): Int {
            val hsv = FloatArray(3)
            Color.colorToHSV(col, hsv)
            hsv[0] = (hsv[0] + rnd(-6f, 6f) + 360f) % 360f
            hsv[1] = (hsv[1] * rnd(0.9f, 1.1f)).coerceIn(0f, 1f)
            hsv[2] = (hsv[2] * rnd(0.92f, 1.08f)).coerceIn(0f, 1f)
            return Color.HSVToColor(Color.alpha(col), hsv)
        }

        private fun mk(kind: SnakeKind, base: Long, belly: Long, pattern: Long, pattern2: Long,
                       outline: Long, iris: Long, head: Long, bands: IntArray = IntArray(0)) =
            SnakeSkin(kind, jit(c(base)), jit(c(belly)), jit(c(pattern)), jit(c(pattern2)),
                c(outline), c(iris), jit(c(head)), bands)

        /** 传入带种子的 Random（Random(档案.lookSeed)），同一个体每次生成的种类、颜色、深浅都一样 */
        fun random(rng: Random = Random.Default): SnakeSkin {
            cur = rng
            try { return pick() } finally { cur = Random.Default }
        }

        private fun pick(): SnakeSkin = when (cur.nextInt(11)) {
            0 -> mk(SnakeKind.STRIPED, 0xFF4E5A2E, 0xFFD9D9A0, 0xFFE6D44A, 0xFFEDE060, 0xFF1E2410, 0xFF5A3A12, 0xFF3F4A24)   // 束带蛇
            1 -> mk(SnakeKind.STRIPED, 0xFF16120E, 0xFFE8E2C8, 0xFFD6342C, 0xFFF0EAD2, 0xFF000000, 0xFF3A2A18, 0xFF1E1A14)   // 红侧束带蛇
            2 -> mk(SnakeKind.STRIPED, 0xFF3E2A1E, 0xFFEFD9A0, 0xFFE88A2A, 0xFFEBD9A0, 0xFF1A100A, 0xFF4A2C10, 0xFF3A261A)   // 带蛇
            3 -> mk(SnakeKind.SADDLED, 0xFFE0872E, 0xFFF1E3C4, 0xFFC9301E, 0xFFC9301E, 0xFF1A1210, 0xFFB86A1A, 0xFFE8A04A)   // 玉米蛇
            4 -> mk(SnakeKind.SADDLED, 0xFF8A8A7A, 0xFFE6E2D2, 0xFF4A3C32, 0xFF4A3C32, 0xFF241C16, 0xFF9A8A5A, 0xFF7A7A6A)   // 灰鼠蛇
            5 -> mk(SnakeKind.SADDLED, 0xFFD6B25A, 0xFFF0E6B8, 0xFF6B4A22, 0xFF6B4A22, 0xFF2A1C0E, 0xFF8A6A2A, 0xFFC8A04A)   // 牛蛇
            6 -> mk(SnakeKind.BANDED, 0xFFC6281E, 0xFFF4EBCF, 0xFFF0D860, 0xFF15110F, 0xFF0A0806, 0xFF3A2A18, 0xFF15110F,   // 奶蛇
                intArrayOf(c(0xFFC6281E), c(0xFF15110F), c(0xFFF0D860), c(0xFF15110F)))
            7 -> mk(SnakeKind.BANDED, 0xFF2B2018, 0xFF3A2A1E, 0xFFF1E9D2, 0xFFF1E9D2, 0xFF000000, 0xFF2A1A0E, 0xFF241A12,    // 王蛇
                intArrayOf(c(0xFF2B2018), c(0xFF2B2018), c(0xFFF1E9D2), c(0xFF2B2018)))
            8 -> mk(SnakeKind.GREEN, 0xFF2FAF4A, 0xFFC9E8A0, 0xFF9BE0A0, 0xFF166B2C, 0xFF0F4A1E, 0xFFE8C030, 0xFF2A9A42)       // 翠青蛇
            9 -> mk(SnakeKind.GREEN, 0xFF3AA58C, 0xFFE8F0B0, 0xFFE2F2A0, 0xFF1E6A58, 0xFF124A3C, 0xFFD8B030, 0xFF3A9A82)       // 青竹蛇
            else -> mk(SnakeKind.GREEN, 0xFFA8C438, 0xFFF0F0A0, 0xFFF2F08A, 0xFF5E7A1C, 0xFF3E5210, 0xFFE0A030, 0xFF98B430)   // 黄绿蛇
        }
    }
}

/**
 * 小蛇的绘制：
 *   · 身体按轨迹采样的点连成多边形，腹部颜色打底、背部颜色压在上面，边缘露出一圈浅色腹鳞
 *   · 花纹：条纹 / 鞍斑 / 环带 / 斑点，按蛇的种类绘制
 *   · 每节一道鳞片弧线、背脊高光、边缘暗线、落地阴影
 *   · 头：泪滴形头部、复眼（虹膜 + 瞳孔 + 高光）、鼻孔、会分叉吐信的舌头、张嘴时露出口腔和细牙
 *   · 吞咽时身体上有一个沿着身体向后移动的凸起
 */
class SnakeRenderer(private val dp: Float) {
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val body = Path()
    private val dors = Path()
    private val tmp = Path()
    private val rr = FloatArray(64)
    private val rf = RectF()

    // 头部轮廓（单位坐标：朝上，吻端在 y = -3.3）
    private val headPath = Path().apply {
        moveTo(0f, -3.3f)
        cubicTo(0.95f, -3.15f, 1.4f, -1.7f, 1.3f, -0.2f)
        cubicTo(1.25f, 0.9f, 0.8f, 1.7f, 0f, 1.8f)
        cubicTo(-0.8f, 1.7f, -1.25f, 0.9f, -1.3f, -0.2f)
        cubicTo(-1.4f, -1.7f, -0.95f, -3.15f, 0f, -3.3f)
        close()
    }

    private fun smooth(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3f - 2f * t) }

    /** 身体粗细：颈部略细，中段最粗，尾部逐渐收尖。t: 0 头 → 1 尾 */
    private fun profile(t: Float): Float =
        (0.62f + 0.38f * smooth(t / 0.2f)) * (1f - 0.93f * smooth((t - 0.5f) / 0.5f))

    private fun withAlpha(color: Int, a: Int): Int {
        val al = ((color ushr 24) * a) / 255
        return (al shl 24) or (color and 0x00FFFFFF)
    }

    private fun fill(color: Int, a: Int): Paint {
        fillP.style = Paint.Style.FILL
        fillP.color = withAlpha(color, a)
        return fillP
    }

    private fun buildBody(p: Path, f: Float, x: FloatArray, y: FloatArray, a: FloatArray, n: Int) {
        p.rewind()
        for (k in 0 until n) {
            val r = rr[k] * f
            val lx = x[k] - sin(a[k]) * r
            val ly = y[k] + cos(a[k]) * r
            if (k == 0) p.moveTo(lx, ly) else p.lineTo(lx, ly)
        }
        for (k in n - 1 downTo 0) {
            val r = rr[k] * f
            p.lineTo(x[k] + sin(a[k]) * r, y[k] - cos(a[k]) * r)
        }
        p.close()
    }

    /**
     * x, y, a：每一节的位置和行进方向（下标 0 是头）；n 节数（最多 64）
     * rMax：身体最粗处的半径（px）
     * bulgeAt / bulgeAmp：吞咽时的凸起位置（节下标）和幅度，bulgeAmp = 0 表示没有
     * elev：身体是否在按键上（0..1），影响阴影偏移
     * headAng：头的朝向；mouth：张嘴程度 0..1；tongue：舌头伸出程度 0..1
     */
    fun draw(c: Canvas, skin: SnakeSkin, x: FloatArray, y: FloatArray, a: FloatArray, n: Int,
             rMax: Float, bulgeAt: Float, bulgeAmp: Float, elev: Float,
             headAng: Float, mouth: Float, tongue: Float, clock: Float, alpha: Int) {
        val cnt = min(n, 64)
        for (k in 0 until cnt) {
            val t = k / (cnt - 1f)
            var r = rMax * profile(t)
            if (bulgeAmp > 0f) { val d = (k - bulgeAt) / 2.6f; r *= 1f + bulgeAmp * exp(-d * d) }
            rr[k] = r
        }

        buildBody(body, 1f, x, y, a, cnt)                                   // 阴影
        val so = (1.4f + 1.8f * elev) * dp
        c.save(); c.translate(so, so); c.drawPath(body, fill(0x3A000000, alpha)); c.restore()
        c.drawPath(body, fill(skin.belly, alpha))                           // 腹侧浅色边缘
        buildBody(dors, 0.84f, x, y, a, cnt)
        c.drawPath(dors, fill(skin.base, alpha))                            // 背部

        when (skin.kind) {
            SnakeKind.STRIPED -> stripes(c, skin, x, y, a, cnt, rMax, alpha)
            SnakeKind.SADDLED -> saddles(c, skin, x, y, a, cnt, alpha)
            SnakeKind.BANDED -> bands(c, skin, x, y, a, cnt, alpha)
            SnakeKind.GREEN -> green(c, skin, x, y, a, cnt, rMax, alpha)
        }
        scales(c, x, y, a, cnt, alpha)
        highlights(c, x, y, a, cnt, rMax, alpha)

        strokeP.color = withAlpha(0x44000000, alpha)                        // 边缘暗线
        strokeP.strokeWidth = 1f * dp
        c.drawPath(dors, strokeP)

        drawHead(c, skin, x[0], y[0], headAng, rMax * 0.9f, mouth, tongue, clock, alpha)
    }

    private fun stripes(c: Canvas, skin: SnakeSkin, x: FloatArray, y: FloatArray, a: FloatArray,
                        cnt: Int, rMax: Float, alpha: Int) {
        val end = (cnt * 0.92f).toInt()
        strokeP.strokeWidth = rMax * 0.32f
        for (s in 0..2) {
            val frac = if (s == 0) 0f else if (s == 1) -0.6f else 0.6f
            strokeP.color = withAlpha(if (s == 0) skin.pattern2 else skin.pattern, alpha)
            tmp.rewind()
            for (k in 4 until end) {
                val r = rr[k] * 0.84f * frac
                val px = x[k] - sin(a[k]) * r
                val py = y[k] + cos(a[k]) * r
                if (k == 4) tmp.moveTo(px, py) else tmp.lineTo(px, py)
            }
            c.drawPath(tmp, strokeP)
        }
    }

    private fun saddles(c: Canvas, skin: SnakeSkin, x: FloatArray, y: FloatArray, a: FloatArray,
                        cnt: Int, alpha: Int) {
        val end = (cnt * 0.9f).toInt()
        var k = 5
        while (k < end) {
            val sp = hypot(x[k] - x[k + 1], y[k] - y[k + 1])
            val wa = rr[k] * 0.84f * 0.8f
            val la = sp * 1.7f
            c.save()
            c.translate(x[k], y[k]); c.rotate(a[k] * 57.29578f)
            rf.set(-la, -wa, la, wa)
            c.drawOval(rf, fill(skin.pattern, alpha))
            strokeP.color = withAlpha(skin.outline, alpha); strokeP.strokeWidth = 0.9f * dp
            c.drawOval(rf, strokeP)
            c.restore()
            val k2 = k + 2                                                   // 两个鞍斑之间的侧斑
            if (k2 < end) {
                for (s in intArrayOf(-1, 1)) {
                    val lat = rr[k2] * 0.84f * 0.82f * s
                    c.drawCircle(x[k2] - sin(a[k2]) * lat, y[k2] + cos(a[k2]) * lat,
                        rr[k2] * 0.2f, fill(skin.outline, (alpha * 0.8f).toInt()))
                }
            }
            k += 4
        }
    }

    private fun bands(c: Canvas, skin: SnakeSkin, x: FloatArray, y: FloatArray, a: FloatArray,
                      cnt: Int, alpha: Int) {
        if (skin.bands.isEmpty()) return
        var k = 2
        var idx = 0
        while (k < cnt - 1) {
            val e = min(k + 2, cnt - 1)
            tmp.rewind()
            for (j in k..e) {
                val r = rr[j] * 0.98f
                val lx = x[j] - sin(a[j]) * r; val ly = y[j] + cos(a[j]) * r
                if (j == k) tmp.moveTo(lx, ly) else tmp.lineTo(lx, ly)
            }
            for (j in e downTo k) {
                val r = rr[j] * 0.98f
                tmp.lineTo(x[j] + sin(a[j]) * r, y[j] - cos(a[j]) * r)
            }
            tmp.close()
            c.drawPath(tmp, fill(skin.bands[idx % skin.bands.size], alpha))
            idx++
            k = e
        }
    }

    private fun green(c: Canvas, skin: SnakeSkin, x: FloatArray, y: FloatArray, a: FloatArray,
                      cnt: Int, rMax: Float, alpha: Int) {
        for (k in 3 until cnt - 2 step 2) {                                  // 浅色斑点，左右交错
            val side = if ((k / 2) % 2 == 0) 1f else -1f
            val lat = rr[k] * 0.84f * 0.45f * side
            c.drawCircle(x[k] - sin(a[k]) * lat, y[k] + cos(a[k]) * lat,
                rMax * 0.13f * (rr[k] / rMax + 0.3f), fill(skin.pattern, (alpha * 0.45f).toInt()))
        }
        strokeP.color = withAlpha(skin.pattern2, (alpha * 0.2f).toInt())    // 深色细横纹
        strokeP.strokeWidth = 0.6f * dp
        for (k in 4 until cnt - 3 step 3) {
            val r = rr[k] * 0.84f * 0.7f
            c.drawLine(x[k] - sin(a[k]) * r, y[k] + cos(a[k]) * r,
                x[k] + sin(a[k]) * r, y[k] - cos(a[k]) * r, strokeP)
        }
    }

    /** 每节一道朝前的弧线，模拟背鳞 */
    private fun scales(c: Canvas, x: FloatArray, y: FloatArray, a: FloatArray, cnt: Int, alpha: Int) {
        tmp.rewind()
        for (k in 2 until cnt - 1) {
            val r = rr[k] * 0.78f
            val sp = hypot(x[k] - x[k + 1], y[k] - y[k + 1]).coerceAtLeast(0.5f)
            val fx = cos(a[k]); val fy = sin(a[k])
            val px = -sin(a[k]); val py = cos(a[k])
            tmp.moveTo(x[k] + px * r - fx * sp * 0.5f, y[k] + py * r - fy * sp * 0.5f)
            tmp.lineTo(x[k] + fx * sp * 0.35f, y[k] + fy * sp * 0.35f)
            tmp.lineTo(x[k] - px * r - fx * sp * 0.5f, y[k] - py * r - fy * sp * 0.5f)
        }
        strokeP.color = withAlpha(0x22000000, alpha)
        strokeP.strokeWidth = 0.7f * dp
        c.drawPath(tmp, strokeP)
    }

    /** 背脊高光：光从左上来，高光线偏向受光的一侧 */
    private fun highlights(c: Canvas, x: FloatArray, y: FloatArray, a: FloatArray, cnt: Int,
                           rMax: Float, alpha: Int) {
        for (pass in 0..1) {
            tmp.rewind()
            for (k in 3 until cnt - 2) {
                val d = -sin(a[k]) * (-0.6f) + cos(a[k]) * (-0.8f)
                val off = rr[k] * (if (pass == 0) 0.38f else 0.5f) * d
                val px = x[k] - sin(a[k]) * off
                val py = y[k] + cos(a[k]) * off
                if (k == 3) tmp.moveTo(px, py) else tmp.lineTo(px, py)
            }
            strokeP.strokeWidth = if (pass == 0) rMax * 0.5f else rMax * 0.2f
            strokeP.color = withAlpha(if (pass == 0) 0x28FFFFFF else 0x48FFFFFF, alpha)
            c.drawPath(tmp, strokeP)
        }
    }

    private fun drawHead(c: Canvas, skin: SnakeSkin, x0: Float, y0: Float, ang: Float, h: Float,
                         mouth: Float, tongue: Float, clock: Float, alpha: Int) {
        c.save()
        c.translate(x0, y0); c.rotate(ang * 57.29578f + 90f); c.scale(h, h)

        if (tongue > 0.02f) {                                               // 分叉的舌头，快速颤动
            val ext = tongue * 3.6f
            val wob = sin(clock * 38f) * 0.12f * tongue
            val fl = 0.9f * tongue
            strokeP.color = withAlpha(0xFFC4202F.toInt(), alpha); strokeP.strokeWidth = 0.15f
            c.drawLine(0f, -3.25f, wob, -3.25f - ext, strokeP)
            c.drawLine(wob, -3.25f - ext, wob - sin(0.5f) * fl, -3.25f - ext - cos(0.5f) * fl, strokeP)
            c.drawLine(wob, -3.25f - ext, wob + sin(0.5f) * fl, -3.25f - ext - cos(0.5f) * fl, strokeP)
        }

        c.drawPath(headPath, fill(skin.head, alpha))
        strokeP.color = withAlpha(skin.belly, (alpha * 0.55f).toInt()); strokeP.strokeWidth = 0.16f   // 唇线
        c.drawPath(headPath, strokeP)

        strokeP.color = withAlpha(0x2A000000, alpha); strokeP.strokeWidth = 0.07f                      // 头鳞接缝
        c.drawLine(-0.8f, -2.4f, 0f, -2.0f, strokeP)
        c.drawLine(0f, -2.0f, 0.8f, -2.4f, strokeP)
        c.drawLine(0f, -2.0f, 0f, -0.5f, strokeP)
        if (skin.kind == SnakeKind.SADDLED || skin.kind == SnakeKind.STRIPED) {                        // 眼后暗纹
            strokeP.color = withAlpha(skin.outline, (alpha * 0.7f).toInt()); strokeP.strokeWidth = 0.18f
            for (s in intArrayOf(-1, 1)) c.drawLine(s * 0.9f, -1.35f, s * 1.25f, 0.2f, strokeP)
        }
        rf.set(-0.65f, -2.2f, -0.05f, -1.4f)                                                           // 头顶高光
        c.drawOval(rf, fill(0x38FFFFFF, alpha))

        if (mouth > 0.05f) {                                                // 张嘴：口腔 + 细牙
            tmp.rewind()
            tmp.moveTo(0f, -3.25f)
            tmp.lineTo(1.05f * mouth, -1.3f); tmp.lineTo(0f, -0.7f); tmp.lineTo(-1.05f * mouth, -1.3f)
            tmp.close()
            c.drawPath(tmp, fill(0xFF8E2634.toInt(), alpha))
            strokeP.color = withAlpha(0xFFF4F0E4.toInt(), (alpha * mouth).toInt()); strokeP.strokeWidth = 0.09f
            for (t in 0..4) {
                val f = t / 4f
                for (s in intArrayOf(-1, 1)) {
                    val px = s * 1.05f * mouth * f; val py = -3.25f + 1.95f * f
                    c.drawLine(px, py, px - s * 0.12f, py + 0.2f, strokeP)
                }
            }
        }

        for (s in intArrayOf(-1, 1)) {                                      // 眼睛：虹膜 + 圆瞳孔 + 高光
            c.drawCircle(s * 0.86f, -1.55f, 0.36f, fill(skin.iris, alpha))
            c.drawCircle(s * 0.86f, -1.55f, 0.2f, fill(0xFF050505.toInt(), alpha))
            c.drawCircle(s * 0.78f, -1.65f, 0.07f, fill(0xFFFFFFFF.toInt(), alpha))
            c.drawCircle(s * 0.28f, -2.85f, 0.06f, fill(0xFF1A1210.toInt(), alpha))    // 鼻孔
        }
        c.restore()
    }
}
