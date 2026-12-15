package app.qingjian.inputmethod.keyboard

import android.graphics.*
import kotlin.math.*
import kotlin.random.Random

/**
 * 植物：在按键的边缘随机长出草丛和花朵。
 *
 * 长在哪里：
 *   · 最上面一排按键的背面（上边缘）——从按键后面探出来，可以长得比较高，有花
 *   · 两排按键之间的缝隙——只有短草，从缝里探出一点点
 *   · 最下面一排按键的底边——短草和小花，画在前景，盖住按键下沿
 * 生命周期：发芽 → 长高 → 开花 → 一段时间后枯萎（草变黄、花瓣一片片飘落）→ 缩回 → 过几秒在别处重新长出来
 * 动态：
 *   · 每株草叶、花茎按风摇摆，偶尔有阵风
 *   · 手指按键、虫子经过时，附近的草会被拨动、沙沙地抖一阵，花会掉几片花瓣
 * 花有四种：雏菊、波斯菊、蒲公英、郁金香，颜色随机。
 *
 * 分层：drawBack 画在按键之前（按键会盖住根部，看上去从按键后面长出来）；
 *       drawFront 画在虫子之后（前景的短草，能盖住从后面走过的虫子）。
 * 其他特效（蝴蝶、蚂蚁等）通过 disturb / flowerX 等接口和它互动，见文件末尾。
 */
class PlantField(private val dp: Float) {
    var enabled = true
    var active = true
    val area = RectF()                       // 活动区域，用来限制植物高度
    var density = 14                         // 同时存在的草丛数量（最多 40）
    var windStrength = 1f                    // 风的强度
    var flowerShare = 0.45f                  // 高处的草丛里长花的比例
    var alphaMul = 1f

    private companion object {
        const val MAXP = 40
        const val MAXB = 10
        const val NA = 64
        const val PI_F = 3.1415927f
        const val TWO_PI = 6.2831855f
        const val S_EMPTY = 0; const val S_GROW = 1; const val S_ALIVE = 2; const val S_WITHER = 3; const val S_SHRINK = 4
        const val F_DAISY = 0; const val F_COSMOS = 1; const val F_DANDELION = 2; const val F_TULIP = 3
        const val PET = 24
    }

    // ───────── 植物状态 ─────────
    private val bx = FloatArray(MAXP); private val by = FloatArray(MAXP)
    private val layer = IntArray(MAXP); private val state = IntArray(MAXP)
    private val timer = FloatArray(MAXP); private val g = FloatArray(MAXP)
    private val bloom = FloatArray(MAXP); private val wth = FloatArray(MAXP)
    private val life = FloatArray(MAXP); private val growDur = FloatArray(MAXP)
    private val hgt = FloatArray(MAXP)
    private val bend = FloatArray(MAXP); private val bendV = FloatArray(MAXP)
    private val rustle = FloatArray(MAXP); private val phase = FloatArray(MAXP)
    private val hasFlower = BooleanArray(MAXP)
    private val ftype = IntArray(MAXP); private val fcol = IntArray(MAXP); private val fcol2 = IntArray(MAXP)
    private val fR = FloatArray(MAXP); private val stemLen = FloatArray(MAXP); private val stemBow = FloatArray(MAXP)
    private val petalCd = FloatArray(MAXP)
    private val nBl = IntArray(MAXP)
    private val bOff = FloatArray(MAXP * MAXB); private val bAng = FloatArray(MAXP * MAXB)
    private val bLen = FloatArray(MAXP * MAXB); private val bW = FloatArray(MAXP * MAXB)
    private val bCurve = FloatArray(MAXP * MAXB); private val bCol = IntArray(MAXP * MAXB)
    private val hx = FloatArray(MAXP); private val hy = FloatArray(MAXP); private val hAng = FloatArray(MAXP)
    private val occupied = BooleanArray(MAXP)

    // 落下的花瓣
    private val pX = FloatArray(PET); private val pY = FloatArray(PET)
    private val pVx = FloatArray(PET); private val pVy = FloatArray(PET)
    private val pRot = FloatArray(PET); private val pLife = FloatArray(PET)
    private val pCol = IntArray(PET); private val pPh = FloatArray(PET)
    private var pCur = 0

    // 锚点：可以长植物的边缘线段
    private val aX0 = FloatArray(NA); private val aX1 = FloatArray(NA); private val aY = FloatArray(NA)
    private val aLayer = IntArray(NA); private val aMaxH = FloatArray(NA); private val aW = FloatArray(NA)
    private var aN = 0

    private var clock = 0f
    private var mix = 0f
    private var gustT = 4f
    private var gust = 0f
    private var relayout = false
    private val greens = intArrayOf(0xFF2E7D32.toInt(), 0xFF388E3C.toInt(), 0xFF43A047.toInt(), 0xFF4CAF50.toInt(),
        0xFF66BB6A.toInt(), 0xFF7CB342.toInt(), 0xFF558B2F.toInt())
    private val dry = 0xFFA8964A.toInt()

    init { for (i in 0 until MAXP) timer[i] = rnd(0f, 6f) }      // 开局错峰：不会所有草丛同一帧冒出来

    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private val rf = RectF()

    // ───────── 工具 ─────────
    private fun rnd(a: Float, b: Float) = a + Random.nextFloat() * (b - a)
    private fun deg(r: Float) = r * 57.29578f
    private fun withAlpha(col: Int, a: Int): Int = (((col ushr 24) * a / 255) shl 24) or (col and 0x00FFFFFF)
    private fun fill(col: Int, a: Int): Paint { fillP.style = Paint.Style.FILL; fillP.color = withAlpha(col, a); return fillP }
    private fun mixC(p: Int, q: Int, t: Float): Int {
        fun ch(x: Int, y: Int) = (x + (y - x) * t).toInt()
        return Color.argb(255, ch(Color.red(p), Color.red(q)), ch(Color.green(p), Color.green(q)), ch(Color.blue(p), Color.blue(q)))
    }
    private fun jit(col: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(col, hsv)
        hsv[0] = (hsv[0] + rnd(-5f, 5f) + 360f) % 360f
        hsv[1] = (hsv[1] * rnd(0.9f, 1.1f)).coerceIn(0f, 1f)
        hsv[2] = (hsv[2] * rnd(0.9f, 1.08f)).coerceIn(0f, 1f)
        return Color.HSVToColor(Color.alpha(col), hsv)
    }
    private fun easeOut(t: Float): Float { val u = 1f - t.coerceIn(0f, 1f); return 1f - u * u * u }

    // ───────── 布局：找出按键边缘上能长植物的地方 ─────────
    fun setKeys(list: List<RectF>) {
        aN = 0
        val keys = list.filter { it.width() > 8f * dp && it.height() > 8f * dp }
        if (keys.isEmpty()) return

        // 每株植物都锚定在真实键帽边缘，不再用整排的外接矩形作为生长区域。
        // 这样不会在键与键之间的空白处随机冒出一整丛，也能让根部被键帽自然遮住。
        val topRowTop = keys.minOf { it.top }
        val bottomRowTop = keys.maxOf { it.top }
        keys.forEach { key ->
            val inset = min(3f * dp, key.width() * 0.12f)
            val keyHeight = key.height().coerceAtLeast(1f)
            val topHeight = min(44f * dp, max(24f * dp, keyHeight * 0.78f))
            // 最上排仍从键帽背后探出；其余排改为沿键帽上沿在前景生长，
            // 避免被后续绘制的整排键帽完全盖住。
            val plantLayer = if (key.top <= topRowTop + keyHeight * 0.35f) 0 else 1
            addAnchor(
                key.left + inset, key.right - inset, key.top + 0.5f * dp,
                plantLayer, topHeight, 1.0f,
            )
            // 仅最底排键帽的下沿绘制前景草叶，避免中间缝隙出现漂浮植物。
            if (key.top >= bottomRowTop - keyHeight * 0.5f) {
                addAnchor(
                    key.left + inset, key.right - inset, key.bottom - 0.5f * dp,
                    1, min(18f * dp, keyHeight * 0.34f), 0.72f,
                )
            }
        }
        relayout = true
    }

    private fun addAnchor(x0: Float, x1: Float, y: Float, lay: Int, maxH: Float, wt: Float) {
        if (aN >= NA || x1 <= x0) return
        aX0[aN] = x0; aX1[aN] = x1; aY[aN] = y; aLayer[aN] = lay; aMaxH[aN] = maxH; aW[aN] = (x1 - x0) * wt
        aN++
    }

    // ───────── 生成一丛 ─────────
    private fun spawn(i: Int): Boolean {
        if (aN == 0) return false
        var tot = 0f
        for (k in 0 until aN) tot += aW[k]
        var tries = 0
        while (tries < 8) {                                             // 避免离别的草丛太近
            var pick = Random.nextFloat() * tot
            var a = 0
            while (a < aN - 1 && pick > aW[a]) { pick -= aW[a]; a++ }
            val x = rnd(aX0[a], aX1[a])
            var ok = true
            for (j in 0 until MAXP) if (j != i && state[j] != S_EMPTY && abs(bx[j] - x) < 12f * dp && abs(by[j] - aY[a]) < 10f * dp) ok = false
            if (ok) { build(i, a, x); return true }
            tries++
        }
        return false
    }

    private fun build(i: Int, a: Int, x: Float) {
        bx[i] = x; by[i] = aY[a] + rnd(0f, 1.5f) * dp; layer[i] = aLayer[a]
        val maxH = aMaxH[a]
        hasFlower[i] = (aLayer[a] == 0 && maxH >= 16f * dp && Random.nextFloat() < flowerShare) ||
            (aLayer[a] == 1 && Random.nextFloat() < 0.18f)
        hgt[i] = maxH * rnd(0.72f, 1f)
        nBl[i] = if (hasFlower[i]) Random.nextInt(3, 6) else Random.nextInt(6, 10)
        phase[i] = rnd(0f, TWO_PI)
        for (k in 0 until nBl[i]) {
            val id = i * MAXB + k
            val f = if (nBl[i] > 1) k / (nBl[i] - 1f) else 0.5f
            bOff[id] = rnd(-4f, 4f) * dp
            bAng[id] = (f - 0.5f) * 1.5f + rnd(-0.15f, 0.15f)
            bLen[id] = if (hasFlower[i]) rnd(0.3f, 0.55f) else rnd(0.55f, 1f)
            bW[id] = rnd(1.8f, 2.8f) * dp
            bCurve[id] = rnd(-1f, 1f)
            bCol[id] = jit(greens[Random.nextInt(greens.size)])
        }
        if (hasFlower[i]) {
            ftype[i] = Random.nextInt(4)
            when (ftype[i]) {
                F_DAISY -> { fcol[i] = if (Random.nextFloat() < 0.8f) 0xFFFFFFFF.toInt() else 0xFFFFF3C0.toInt(); fcol2[i] = 0xFFFFC107.toInt(); fR[i] = 7.5f * dp }
                F_COSMOS -> { fcol[i] = jit(intArrayOf(0xFFFF6FA5.toInt(), 0xFFFF8FB8.toInt(), 0xFFE8499A.toInt(), 0xFFFFB3CC.toInt())[Random.nextInt(4)]); fcol2[i] = 0xFFFFD54F.toInt(); fR[i] = 8.8f * dp }
                F_DANDELION -> { fcol[i] = 0xFFFFD600.toInt(); fcol2[i] = 0xFFFFA000.toInt(); fR[i] = 6.5f * dp }
                else -> { fcol[i] = jit(intArrayOf(0xFFE53935.toInt(), 0xFFFF7043.toInt(), 0xFFAB47BC.toInt(), 0xFFFFCA28.toInt())[Random.nextInt(4)]); fcol2[i] = 0xFFFFFFFF.toInt(); fR[i] = 7.5f * dp }
            }
            if (aLayer[a] == 1) fR[i] *= 0.7f
            stemLen[i] = hgt[i] * rnd(0.85f, 1f)
            stemBow[i] = rnd(-0.5f, 0.5f)
        }
        growDur[i] = if (hasFlower[i]) rnd(12f, 18f) else rnd(6f, 10f)
        life[i] = rnd(100f, 200f)
        state[i] = S_GROW; timer[i] = 0f
        g[i] = 0f; bloom[i] = 0f; wth[i] = 0f; bend[i] = 0f; bendV[i] = 0f; rustle[i] = 0f
        petalCd[i] = rnd(1f, 4f); occupied[i] = false
    }

    // ───────── 对外：互动 ─────────

    /** 按键按下：附近的草被震得摇晃，花可能掉几片花瓣 */
    fun onPress(x: Float, y: Float) = push(x, y, 46f * dp, 1f, true)

    /** 虫子、手指经过 (x, y)：r 范围内的草被拨动、沙沙作响。每次调用是一次推力，持续经过时每帧调用并把 strength 乘上 dt 即可；petals = true 时花有机会掉瓣 */
    fun disturb(x: Float, y: Float, r: Float, strength: Float, petals: Boolean = false) = push(x, y, r, strength, petals)

    private fun push(x: Float, y: Float, r: Float, s: Float, petals: Boolean) {
        for (i in 0 until MAXP) {
            if (state[i] == S_EMPTY || g[i] < 0.2f) continue
            val dx = bx[i] - x
            val d = hypot(dx, by[i] - y)
            if (d >= r) continue
            val f = 1f - d / r
            bendV[i] += (if (dx >= 0f) 1f else -1f) * f * s * 3.2f + (Random.nextFloat() - 0.5f) * 0.6f
            rustle[i] = max(rustle[i], f * min(1f, s * 4f) * 1.1f)
            if (petals && hasFlower[i] && bloom[i] > 0.8f && petalCd[i] <= 0f && Random.nextFloat() < 0.35f) {
                dropPetal(i); petalCd[i] = 3f
            }
        }
    }

    // ───────── 对外：给蝴蝶等用的花朵信息 ─────────
    fun flowerCount(): Int = MAXP
    /** 第 i 株的花开了多少（0 = 没有花或还没开，1 = 盛开） */
    fun flowerOpen(i: Int): Float =
        if (i in 0 until MAXP && hasFlower[i] && (state[i] == S_ALIVE || state[i] == S_GROW)) bloom[i] * (1f - wth[i]) else 0f
    fun flowerX(i: Int): Float = hx[i]
    fun flowerY(i: Int): Float = hy[i]
    fun flowerBack(i: Int): Boolean = layer[i] == 0
    fun flowerFree(i: Int): Boolean = !occupied[i]
    fun occupy(i: Int, on: Boolean) { if (i in 0 until MAXP) occupied[i] = on }
    /** 蝴蝶停上去或起飞时，让花茎压弯、颤动一下 */
    fun nudge(i: Int, impulse: Float) { if (i in 0 until MAXP) { bendV[i] += impulse; rustle[i] = max(rustle[i], abs(impulse) * 0.4f) } }

    // ───────── 更新 ─────────
    fun update(dt0: Float): Boolean {
        if (!enabled) return false
        val dt = min(max(dt0, 0f), 0.05f)
        clock += dt
        mix = (mix + (if (active) dt else -dt) / 0.8f).coerceIn(0f, 1f)
        gustT -= dt
        if (gustT <= 0f) { gust = 1f; gustT = rnd(5f, 12f) }
        gust = max(0f, gust - dt / 2.5f)

        val want = min(density, MAXP)
        for (i in 0 until MAXP) {
            if (relayout && state[i] != S_EMPTY && state[i] != S_SHRINK) state[i] = S_SHRINK        // 布局变了，旧的缩回去
            when (state[i]) {
                S_EMPTY -> {
                    timer[i] -= dt
                    if (active && i < want && timer[i] <= 0f && !spawn(i)) timer[i] = 1f
                }
                S_GROW -> {
                    g[i] = min(1f, g[i] + dt / growDur[i])
                    if (g[i] > 0.8f && hasFlower[i]) bloom[i] = min(1f, bloom[i] + dt / 4f)
                    if (g[i] >= 1f) { state[i] = S_ALIVE; timer[i] = 0f }
                }
                S_ALIVE -> {
                    timer[i] += dt
                    if (hasFlower[i]) bloom[i] = min(1f, bloom[i] + dt / 4f)
                    if (timer[i] > life[i] || !active) state[i] = S_WITHER
                }
                S_WITHER -> {
                    wth[i] = min(1f, wth[i] + dt / 12f)
                    petalCd[i] -= dt
                    if (hasFlower[i] && bloom[i] > 0.3f && petalCd[i] <= 0f) { dropPetal(i); petalCd[i] = rnd(0.8f, 2f) }   // 花瓣一片片落下
                    if (wth[i] >= 1f) state[i] = S_SHRINK
                }
                S_SHRINK -> {
                    g[i] = max(0f, g[i] - dt / 3f)
                    if (g[i] <= 0f) { state[i] = S_EMPTY; timer[i] = rnd(2f, 8f); wth[i] = 0f; occupied[i] = false }
                }
            }
            if (state[i] != S_EMPTY) {
                petalCd[i] = max(0f, petalCd[i] - dt * (if (state[i] == S_WITHER) 0f else 1f))
                bendV[i] += (-35f * bend[i] - 3.5f * bendV[i]) * dt          // 被拨动后像弹簧一样晃回来
                bend[i] += bendV[i] * dt
                rustle[i] *= (1f - 2.2f * dt)
                if (hasFlower[i]) computeStem(i)
            }
        }
        relayout = false
        for (k in 0 until PET) {                                              // 落花瓣
            if (pLife[k] <= 0f) continue
            pPh[k] += 3f * dt
            pVy[k] += 90f * dp * dt; pVx[k] *= (1f - 1.6f * dt); pVy[k] *= (1f - 1.2f * dt)
            pVx[k] += sin(pPh[k]) * 50f * dp * dt
            pX[k] += pVx[k] * dt; pY[k] += pVy[k] * dt
            pRot[k] += 120f * dt
            pLife[k] -= dt / 2.5f
        }
        return true
    }

    private fun windAng(i: Int): Float =
        windStrength * 0.06f * (1f + 0.9f * gust) * sin(clock * 1.3f + bx[i] * 0.015f + phase[i])

    private fun swayOf(i: Int): Float = windAng(i) + bend[i]

    /** 算出花茎和花头的位置（花头位置给蝴蝶等外部使用） */
    private fun computeStem(i: Int) {
        val gs = easeOut(g[i])
        val sl = stemLen[i] * gs
        val tip = swayOf(i) * 1.3f + stemBow[i] * 0.3f + wth[i] * 0.9f * (if (stemBow[i] >= 0f) 1f else -1f)
        hx[i] = bx[i] + sin(tip) * sl
        hy[i] = by[i] - cos(tip) * sl
        hAng[i] = tip
    }

    private fun dropPetal(i: Int) {
        val k = pCur
        pCur = (pCur + 1) % PET
        pX[k] = hx[i] + rnd(-2f, 2f) * dp; pY[k] = hy[i]
        pVx[k] = rnd(-25f, 25f) * dp; pVy[k] = rnd(-10f, 20f) * dp
        pRot[k] = rnd(0f, 360f); pPh[k] = rnd(0f, 6f); pLife[k] = 1f
        pCol[k] = fcol[i]
    }

    // ───────── 绘制 ─────────
    fun drawBack(c: Canvas) = drawLayer(c, 0)
    fun drawFront(c: Canvas) { drawLayer(c, 1); drawPetals(c) }

    private fun drawLayer(c: Canvas, lay: Int) {
        if (!enabled || mix <= 0.01f) return
        val a = (255 * mix * alphaMul).toInt().coerceIn(0, 255)
        if (a <= 2) return
        for (i in 0 until MAXP) {
            if (state[i] == S_EMPTY || layer[i] != lay || g[i] < 0.02f) continue
            drawPlant(c, i, a)
        }
    }

    private fun witherCol(col: Int, w: Float) = if (w <= 0.01f) col else mixC(col, dry, w * 0.85f)

    private fun drawPlant(c: Canvas, i: Int, a: Int) {
        val gs = easeOut(g[i])
        val w = wth[i]
        val sway = swayOf(i)
        // 根部压在键帽上沿：柔和接触阴影加一道浅色根颈高光，形成贴着键帽生长的立体感。
        rf.set(bx[i] - 5.2f * dp, by[i] - 1.1f * dp, bx[i] + 5.2f * dp, by[i] + 2.1f * dp)
        c.drawOval(rf, fill(0xFF18311D.toInt(), (a * 0.24f).toInt()))
        strokeP.color = withAlpha(0xFFC5E5A8.toInt(), (a * 0.48f).toInt())
        strokeP.strokeWidth = 0.65f * dp
        c.drawLine(bx[i] - 2.4f * dp, by[i] + 0.2f * dp, bx[i] + 2.4f * dp, by[i] + 0.2f * dp, strokeP)
        for (k in 0 until nBl[i]) {
            val id = i * MAXB + k
            val len = bLen[id] * hgt[i] * gs
            val ang = bAng[id] + (sway + rustle[i] * 0.25f * sin(clock * 13f + phase[i] * 3f + k * 1.7f)) * (0.6f + 0.6f * bLen[id])
            drawBlade(c, bx[i] + bOff[id], by[i], len, bW[id] * (0.4f + 0.6f * gs), ang + w * 0.5f * bCurve[id], bCurve[id], witherCol(bCol[id], w), a)
        }
        if (hasFlower[i]) drawFlower(c, i, gs, w, a)
    }

    /** 一片草叶：沿一条二次曲线，宽度向叶尖收窄，中间有一道浅色叶脉 */
    private fun drawBlade(c: Canvas, x0: Float, y0: Float, len: Float, wd: Float, ang: Float, curve: Float, col: Int, a: Int) {
        if (len < 1f) return
        val tx = x0 + sin(ang) * len; val ty = y0 - cos(ang) * len
        val cx = x0 + sin(ang * 0.4f) * len * 0.5f + curve * len * 0.22f; val cy = y0 - cos(ang * 0.4f) * len * 0.55f
        val dx = tx - x0; val dy = ty - y0
        val dl = max(hypot(dx, dy), 0.001f)
        val nx = -dy / dl; val ny = dx / dl
        path.rewind()
        path.moveTo(x0 - nx * wd * 0.5f, y0 - ny * wd * 0.5f)
        path.quadTo(cx - nx * wd * 0.35f, cy - ny * wd * 0.35f, tx, ty)
        path.quadTo(cx + nx * wd * 0.35f, cy + ny * wd * 0.35f, x0 + nx * wd * 0.5f, y0 + ny * wd * 0.5f)
        path.close()
        c.drawPath(path, fill(col, a))
        path.rewind(); path.moveTo(x0, y0); path.quadTo(cx, cy, tx, ty)
        strokeP.color = withAlpha(mixC(col, 0xFFFFFFFF.toInt(), 0.35f), (a * 0.5f).toInt()); strokeP.strokeWidth = max(0.6f, wd * 0.22f)
        c.drawPath(path, strokeP)
    }

    private fun drawFlower(c: Canvas, i: Int, gs: Float, w: Float, a: Int) {
        val sl = stemLen[i] * gs
        val tip = hAng[i]
        val x0 = bx[i]; val y0 = by[i]
        val x2 = hx[i]; val y2 = hy[i]
        val x1 = x0 + sin(tip * 0.3f + stemBow[i]) * sl * 0.5f; val y1 = y0 - sl * 0.55f
        val stemCol = witherCol(0xFF3E8E41.toInt(), w)
        path.rewind(); path.moveTo(x0, y0); path.quadTo(x1, y1, x2, y2)
        strokeP.color = withAlpha(stemCol, a); strokeP.strokeWidth = 1.7f * dp
        c.drawPath(path, strokeP)
        strokeP.color = withAlpha(mixC(stemCol, 0xFFFFFFFF.toInt(), 0.3f), (a * 0.45f).toInt()); strokeP.strokeWidth = 0.6f * dp
        c.drawPath(path, strokeP)
        for (k in 0..1) {                                                        // 茎上的两片叶子
            val t = 0.3f + 0.28f * k
            val lx = (1 - t) * (1 - t) * x0 + 2 * (1 - t) * t * x1 + t * t * x2
            val ly = (1 - t) * (1 - t) * y0 + 2 * (1 - t) * t * y1 + t * t * y2
            val side = if (k == 0) -1f else 1f
            drawBlade(c, lx, ly, sl * 0.4f, 3.2f * dp, side * 1.0f + swayOf(i) * 0.6f, side * 0.6f, witherCol(0xFF4CAF50.toInt(), w), a)
        }
        val open = bloom[i]
        if (open <= 0.02f) return
        val drop = w * 70f
        c.save()
        c.translate(x2, y2); c.rotate(deg(tip) + drop)
        val r = fR[i] * (0.35f + 0.65f * open)
        val keep = 1f - w * 0.85f                                                // 枯萎时花瓣越来越少
        val col = witherCol(fcol[i], w * 0.7f)
        when (ftype[i]) {
            F_DAISY -> {
                val n = max(3, (12 * keep).toInt())
                for (ring in 0..1) {
                    for (k in 0 until n) {
                        c.save(); c.rotate(k * (360f / n) + ring * 14f)
                        rf.set(-r * 0.17f, -r, r * 0.17f, -r * 0.16f)
                        c.drawOval(rf, fill(if (ring == 0) mixC(col, 0xFF000000.toInt(), 0.08f) else col, a))
                        c.restore()
                    }
                }
                c.drawCircle(0f, 0f, r * 0.38f, fill(fcol2[i], a))
                c.drawCircle(0f, 0f, r * 0.38f, fill(0x33000000, a).also { it.style = Paint.Style.FILL })
                c.drawCircle(-r * 0.08f, -r * 0.08f, r * 0.26f, fill(mixC(fcol2[i], 0xFFFFFFFF.toInt(), 0.35f), a))
            }
            F_COSMOS -> {
                val n = max(3, (8 * keep).toInt())
                for (k in 0 until n) {
                    c.save(); c.rotate(k * (360f / n))
                    rf.set(-r * 0.36f, -r, r * 0.36f, -r * 0.1f)
                    c.drawOval(rf, fill(col, a))
                    strokeP.color = withAlpha(mixC(col, 0xFF000000.toInt(), 0.3f), (a * 0.5f).toInt()); strokeP.strokeWidth = 0.6f
                    c.drawLine(0f, -r * 0.2f, 0f, -r * 0.9f, strokeP)
                    c.restore()
                }
                c.drawCircle(0f, 0f, r * 0.26f, fill(fcol2[i], a))
            }
            F_DANDELION -> {
                c.drawCircle(0f, 0f, r * 0.8f, fill(col, a))
                strokeP.color = withAlpha(mixC(col, 0xFFFFFFFF.toInt(), 0.35f), a); strokeP.strokeWidth = 0.9f
                val n = max(5, (16 * keep).toInt())
                for (k in 0 until n) {
                    val ang = k * (TWO_PI / n)
                    c.drawLine(cos(ang) * r * 0.5f, sin(ang) * r * 0.5f, cos(ang) * r * 1.02f, sin(ang) * r * 1.02f, strokeP)
                }
                c.drawCircle(0f, 0f, r * 0.3f, fill(fcol2[i], a))
            }
            else -> {                                                            // 郁金香：三片合拢的花瓣，开得越大分得越开
                val spread = 8f + 32f * open
                for (k in -1..1) {
                    c.save(); c.translate(0f, r * 0.5f); c.rotate(k * spread)
                    rf.set(-r * 0.42f, -r * 1.55f, r * 0.42f, 0f)
                    c.drawOval(rf, fill(if (k == 0) mixC(col, 0xFFFFFFFF.toInt(), 0.15f) else col, a))
                    rf.set(-r * 0.2f, -r * 1.3f, -r * 0.02f, -r * 0.6f)
                    c.drawOval(rf, fill(0x44FFFFFF, a))
                    c.restore()
                }
            }
        }
        c.restore()
    }

    private fun drawPetals(c: Canvas) {
        if (!enabled || mix <= 0.01f) return
        val a = (255 * mix * alphaMul).toInt().coerceIn(0, 255)
        for (k in 0 until PET) {
            val l = pLife[k]
            if (l <= 0f) continue
            c.save()
            c.translate(pX[k], pY[k]); c.rotate(pRot[k])
            val s = max(0.2f, abs(cos(pPh[k] * 1.3f)))
            rf.set(-2.6f * dp * s, -1.4f * dp, 2.6f * dp * s, 1.4f * dp)
            c.drawOval(rf, fill(pCol[k], (a * min(1f, l * 2.5f)).toInt()))
            c.restore()
        }
    }
}

/* ═════════════ 使用 ═════════════

private val plants = PlantField(dp)

// 布局变化时：area 和按键矩形都要设（area 用来限制顶排植物的高度，可以和 CritterField 共用同一个）
plants.area.set(critters.area)
plants.setKeys(keys.map { it.rect })

// onDraw 的顺序：
//   背景 / 水面 → plants.drawBack(canvas) → 按键 → critters.draw(canvas) → plants.drawFront(canvas)
val pMoving = plants.update(dt)
plants.drawBack(canvas)
// ... 画按键 ...
// ... critters.draw(canvas) ...
plants.drawFront(canvas)
if (moving || pMoving) postInvalidateOnAnimation()

// 触摸：按键按下时调用，附近的草摇晃，花可能掉瓣
plants.onPress(e.x, e.y)
// 手指在键盘上滑动时可以持续调用：plants.disturb(e.x, e.y, 30f * dp, 0.5f)

// 可调
plants.density = 20            // 同时存在的草丛数
plants.windStrength = 1.5f     // 风更大
plants.flowerShare = 0.6f      // 花更多

// 给其他特效用的接口（下一步接蝴蝶、蚂蚁时会用到）
//   disturb(x, y, r, strength)               虫子经过时拨动草丛
//   flowerCount() / flowerOpen(i) / flowerX(i) / flowerY(i) / flowerFree(i) / occupy(i, on) / nudge(i, impulse)

══════════════════════════════════════════ */
