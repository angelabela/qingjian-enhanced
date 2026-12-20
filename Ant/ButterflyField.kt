package com.example.keyboard   // 改成你的包名

import android.graphics.*
import kotlin.math.*
import kotlin.random.Random

/**
 * 白天皮肤：少量逼真蝴蝶，会飞、会落在第一排按键上休息，打字靠近时受惊飞走。
 *
 * 行为状态：飞行 → 接近落点 → 降落 → 休息（翅膀慢慢开合、偶尔抖翅、触角微动）→ 起飞
 *
 * 逼真度来自三点：
 *   1. 翅膀按种类预渲染成位图（翅脉、黑边、缘斑、渐变、光泽），每帧只缩放绘制
 *   2. 前翅、后翅分开扇动，后翅相位滞后；飞行时扇翅快慢交替（扑动 + 滑翔）
 *   3. 有躯干（头、胸、分节腹部）、触角、落地阴影
 */
class ButterflyField(
    private val dp: Float,
    private val count: Int = 4          // 蝴蝶数量，默认 4 只
) {
    // ───────── 对外参数 ─────────
    var enabled = true
    var active = true                   // false：淡出并放飞停留的蝴蝶（切到夜晚时设 false）
    val area = RectF()                  // 活动区域（键盘范围）
    var sizeDp = 19f                    // 单侧翅展，整只宽约 2 倍
    var restMin = 4f                    // 每次停留最短秒数
    var restMax = 9f                    // 每次停留最长秒数
    var restYFrac = 0.34f               // 落点在键面的纵向位置（0=键顶，1=键底）
    var alphaMul = 1f

    private companion object {
        const val FLY = 0
        const val APPROACH = 1
        const val LAND = 2
        const val REST = 3
        const val TAKEOFF = 4
        const val PI_F = 3.1415927f
        const val TWO_PI = 6.2831855f
    }

    // ───────── 状态数组（零分配） ─────────
    private val x = FloatArray(count);        private val y = FloatArray(count)
    private val vx = FloatArray(count);       private val vy = FloatArray(count)
    private val heading = FloatArray(count);  private val flap = FloatArray(count)
    private val wander = FloatArray(count);   private val seed = FloatArray(count)
    private val scale = FloatArray(count);    private val fade = FloatArray(count)
    private val timer = FloatArray(count);    private val restTimer = FloatArray(count)
    private val restHead = FloatArray(count); private val restK = FloatArray(count)
    private val restKT = FloatArray(count);   private val retarget = FloatArray(count)
    private val flutter = FloatArray(count);  private val flutterCd = FloatArray(count)
    private val landCd = FloatArray(count);   private val shadowA = FloatArray(count)
    private val speed = FloatArray(count);    private val flapBase = FloatArray(count)
    private val jitter = FloatArray(count);   private val curK = FloatArray(count)
    private val state = IntArray(count)
    private val kind = IntArray(count)
    private val spot = IntArray(count) { -1 }
    private val fl = IntArray(count) { -1 }             // 停在哪朵花上（PlantField 的花序号），-1 表示没有
    var plants: PlantField? = null                       // 接上植物后，蝴蝶会飞到开着的花上停歇

    private var keys: List<RectF> = emptyList()
    private var topRow = IntArray(0)            // 第一排按键在 keys 里的下标
    private var spotOwner = IntArray(0)         // 每个落点被哪只蝴蝶占用，-1 空闲
    private var clock = 0f
    private var lastTouch = -10f
    private var mix = 0f                        // 整体淡入淡出
    private var inited = false

    // ───────── 翅膀美术（预渲染） ─────────
    private class Spec(
        val base0: Int, val base1: Int,         // 翅根 → 翅缘 渐变
        val border: Int, val borderW: Float,    // 黑边
        val vein: Int, val veinW: Float,        // 翅脉
        val spot: Int,                          // 缘斑，0 无
        val patch: Int,                         // 后翅色斑，0 无
        val tail: Boolean,                      // 后翅尾突（凤蝶）
        val tip: Int,                           // 前翅翅尖暗色，0 无
        val outline: Int                        // 外轮廓细线
    )

    private class Art(val fore: Bitmap, val hind: Bitmap)

    private val render = 0.4f * dp              // 预渲染精度（像素/单位），单位坐标：单侧翅展 ≈ 100
    private val bmpW = (120f * render).toInt() + 2
    private val bmpH = (220f * render).toInt() + 2
    private val dst = RectF(0f, -110f, bmpW / render, -110f + bmpH / render)

    private val specs = listOf(
        // 斑蝶：橙色、黑边、白色缘斑
        Spec(0xFFFFB347.toInt(), 0xFFE55F18.toInt(), 0xFF1E140E.toInt(), 8f,
            0xFF1E140E.toInt(), 2.4f, 0xFFFFF5E6.toInt(), 0, false, 0, 0xFF1E140E.toInt()),
        // 蓝闪蝶：金属蓝渐变
        Spec(0xFF8FDBFF.toInt(), 0xFF2457E6.toInt(), 0xFF14213D.toInt(), 6.5f,
            0x8014213D.toInt(), 1.6f, 0xFFEAF6FF.toInt(), 0, false, 0, 0xFF14213D.toInt()),
        // 凤蝶：黄底黑纹、蓝斑、尾突
        Spec(0xFFFFF39A.toInt(), 0xFFF5C400.toInt(), 0xFF1B1410.toInt(), 8f,
            0xFF1B1410.toInt(), 3.2f, 0xFFFFE680.toInt(), 0xFF4F9BFF.toInt(), true, 0, 0xFF1B1410.toInt()),
        // 粉蝶：白粉渐变、翅尖灰
        Spec(0xFFFFFFFF.toInt(), 0xFFFFD0E0.toInt(), 0, 0f,
            0x66A07C8C.toInt(), 1.6f, 0, 0, false, 0xFF6F5B66.toInt(), 0x66806A76.toInt())
    )

    private val foreVeins = floatArrayOf(102f, -82f, 108f, -60f, 98f, -36f, 80f, -16f, 52f, -8f)
    private val hindVeins = floatArrayOf(82f, 10f, 86f, 32f, 70f, 56f, 48f, 66f, 24f, 60f, 8f, 40f)
    private val foreDots = floatArrayOf(94f, -76f, 3.4f, 102f, -58f, 3.1f, 95f, -38f, 2.9f, 80f, -22f, 2.6f)
    private val hindDots = floatArrayOf(78f, 14f, 3f, 79f, 34f, 3f, 67f, 53f, 3f, 50f, 61f, 2.6f)

    private val arts: List<Art> = specs.map { Art(renderWing(it, true), renderWing(it, false)) }

    private fun foreWing() = Path().apply {
        moveTo(0f, -26f)
        cubicTo(26f, -64f, 76f, -100f, 108f, -86f)       // 前缘 → 翅尖
        cubicTo(114f, -58f, 100f, -26f, 74f, -12f)       // 外缘
        cubicTo(48f, -2f, 16f, -4f, 0f, -10f)            // 后缘回到身体
        close()
    }

    private fun hindWing(tail: Boolean) = Path().apply {
        moveTo(0f, -12f)
        cubicTo(36f, -26f, 80f, -16f, 86f, 12f)
        cubicTo(92f, 38f, 72f, 64f, 48f, 68f)
        if (tail) { quadTo(54f, 88f, 46f, 106f); quadTo(34f, 90f, 30f, 74f) }   // 尾突
        cubicTo(14f, 70f, 2f, 46f, 0f, 22f)
        close()
    }

    /** 画右侧一片翅膀；左侧运行时镜像 */
    private fun renderWing(sp: Spec, fore: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(render, render)
        c.translate(0f, 110f)

        val path = if (fore) foreWing() else hindWing(sp.tail)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val rx = 0f
        val ry = if (fore) -22f else -4f

        // 底色：从翅根向外渐变
        p.shader = RadialGradient(rx, ry, 135f, sp.base0, sp.base1, Shader.TileMode.CLAMP)
        c.drawPath(path, p)
        p.shader = null

        c.save()
        c.clipPath(path)

        if (fore && sp.tip != 0) {                       // 前翅翅尖暗色
            p.shader = RadialGradient(108f, -88f, 58f, sp.tip, sp.tip and 0x00FFFFFF, Shader.TileMode.CLAMP)
            c.drawRect(0f, -110f, 120f, 110f, p); p.shader = null
        }
        if (!fore && sp.patch != 0) {                    // 后翅色斑
            p.shader = RadialGradient(60f, 44f, 30f, sp.patch, sp.patch and 0x00FFFFFF, Shader.TileMode.CLAMP)
            c.drawCircle(60f, 44f, 30f, p); p.shader = null
        }
        // 鳞粉光泽
        p.shader = RadialGradient(26f, if (fore) -40f else 14f, 62f, 0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawRect(0f, -110f, 120f, 110f, p); p.shader = null

        // 翅脉：从翅根放射到边缘，带一点弯曲
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.color = sp.vein
        p.strokeWidth = sp.veinW
        val targets = if (fore) foreVeins else hindVeins
        val vp = Path()
        var i = 0
        while (i < targets.size) {
            val tx = targets[i]; val ty = targets[i + 1]
            vp.rewind(); vp.moveTo(rx, ry)
            vp.quadTo((rx + tx) / 2f, (ry + ty) / 2f - 7f, tx, ty)
            c.drawPath(vp, p)
            i += 2
        }
        // 边缘黑边（描边宽度的一半被裁剪到翅内）
        if (sp.borderW > 0f) {
            p.color = sp.border
            p.strokeWidth = sp.borderW * 2f
            c.drawPath(path, p)
        }
        // 缘斑
        if (sp.spot != 0) {
            p.style = Paint.Style.FILL
            p.color = sp.spot
            val dots = if (fore) foreDots else hindDots
            var d = 0
            while (d < dots.size) { c.drawCircle(dots[d], dots[d + 1], dots[d + 2], p); d += 3 }
        }
        c.restore()

        // 外轮廓细线，同时掩盖裁剪边缘的锯齿
        p.style = Paint.Style.STROKE
        p.color = sp.outline
        p.strokeWidth = 1.8f
        c.drawPath(path, p)
        return bmp
    }

    // ───────── 绘制资源 ─────────
    private val wingPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bodyP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2B1A12.toInt() }
    private val thoraxP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4A2E20.toInt() }
    private val eyeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF050505.toInt() }
    private val glintP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val segP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.3f; color = 0xFF6B4A38.toInt()
    }
    private val antP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.2f; strokeCap = Paint.Cap.ROUND
        color = 0xFF2B1A12.toInt()
    }
    private val shadowP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() }
    private val rf = RectF()
    private val ant = Path()
    private val abdomen = Path().apply {
        moveTo(-5f, -6f)
        cubicTo(-7f, 16f, -5f, 46f, 0f, 66f)
        cubicTo(5f, 46f, 7f, 16f, 5f, -6f)
        close()
    }
    private val thorax = RectF(-9f, -38f, 9f, -4f)

    // ───────── 外部接口 ─────────

    /** 键盘布局变化后调用。会自动识别最上面一排作为落点 */
    fun setKeys(list: List<RectF>) {
        keys = list
        topRow = if (list.isEmpty()) IntArray(0) else {
            val minTop = list.minOf { it.top }
            list.indices.filter { abs(list[it].top - minTop) < list[it].height() * 0.4f }.toIntArray()
        }
        spotOwner = IntArray(topRow.size) { -1 }
        for (i in 0 until count) {
            if (state[i] in APPROACH..REST) state[i] = FLY
            spot[i] = -1
            releaseFlower(i)
        }
    }

    /** 手指按下：靠近的蝴蝶受惊飞走 */
    fun onDown(px: Float, py: Float) {
        lastTouch = clock
        val rad = 84f * dp
        for (i in 0 until count) {
            val d = hypot(x[i] - px, y[i] - py)
            when (state[i]) {
                REST, LAND, APPROACH -> {
                    val onKey = spot[i] in topRow.indices && keys[topRow[spot[i]]].contains(px, py)
                    if (d < rad || onKey) takeoff(i, px, py, true)
                }
                FLY -> if (d < 56f * dp) {
                    val a = atan2(y[i] - py, x[i] - px)
                    vx[i] += cos(a) * 70f * dp; vy[i] += sin(a) * 70f * dp
                    wander[i] = a
                }
                else -> {}
            }
        }
    }

    /** 销毁时调用，回收位图 */
    fun release() {
        enabled = false
        for (a in arts) { a.fore.recycle(); a.hind.recycle() }
    }

    // ───────── 内部：出生与落点 ─────────
    private fun spawn(i: Int) {
        x[i] = area.left + Random.nextFloat() * area.width()
        y[i] = area.top + Random.nextFloat() * area.height()
        vx[i] = 0f; vy[i] = 0f
        heading[i] = Random.nextFloat() * TWO_PI - PI_F
        flap[i] = Random.nextFloat() * TWO_PI
        wander[i] = Random.nextFloat() * TWO_PI
        seed[i] = Random.nextFloat() * TWO_PI
        scale[i] = 0.88f + Random.nextFloat() * 0.22f
        fade[i] = 0f
        speed[i] = (30f + Random.nextFloat() * 14f) * dp
        flapBase[i] = 16f + Random.nextFloat() * 6f
        landCd[i] = 1.5f + Random.nextFloat() * 3f
        kind[i] = i % arts.size
        state[i] = FLY
        spot[i] = -1
        releaseFlower(i)
    }

    private fun releaseFlower(i: Int) {
        if (fl[i] >= 0) { plants?.occupy(fl[i], false); fl[i] = -1 }
    }

    /** 有可以停的地方：一个按键，或者一朵还开着的花 */
    private fun hasSpot(i: Int): Boolean =
        spot[i] in topRow.indices || (fl[i] >= 0 && (plants?.flowerOpen(fl[i]) ?: 0f) > 0.25f)

    private fun spotX(i: Int): Float {
        if (fl[i] >= 0) return (plants?.flowerX(fl[i]) ?: x[i]) + jitter[i] * 6f * dp       // 停在花心附近，花被风吹动时跟着动
        val r = keys[topRow[spot[i]]]
        return r.centerX() + jitter[i] * r.width()
    }

    private fun spotY(i: Int): Float {
        if (fl[i] >= 0) return (plants?.flowerY(fl[i]) ?: y[i]) - 1.5f * dp
        val r = keys[topRow[spot[i]]]
        return r.top + r.height() * restYFrac
    }

    /** 先看有没有开着的、没人停的花：有就去花上（蝴蝶更爱花），没有再找按键 */
    private fun tryLandOnFlower(i: Int): Boolean {
        val p = plants ?: return false
        if (Random.nextFloat() > 0.7f) return false
        var best = -1
        var bd = Float.MAX_VALUE
        for (j in 0 until p.flowerCount()) {
            if (p.flowerOpen(j) < 0.6f || !p.flowerFree(j)) continue
            val d = hypot(p.flowerX(j) - x[i], p.flowerY(j) - y[i]) + Random.nextFloat() * 100f * dp
            if (d < bd) { bd = d; best = j }
        }
        if (best < 0) return false
        fl[i] = best
        p.occupy(best, true)
        spot[i] = -1
        jitter[i] = (Random.nextFloat() - 0.5f) * 0.6f
        restHead[i] = (Random.nextFloat() - 0.5f) * 0.9f
        state[i] = APPROACH
        timer[i] = 0f
        return true
    }

    private fun tryLand(i: Int) {
        if (tryLandOnFlower(i)) return
        var best = -1
        var bd = Float.MAX_VALUE
        for (j in topRow.indices) {
            if (spotOwner[j] != -1) continue
            val r = keys[topRow[j]]
            val d = hypot(r.centerX() - x[i], r.centerY() - y[i]) + Random.nextFloat() * 120f * dp
            if (d < bd) { bd = d; best = j }
        }
        if (best < 0) { landCd[i] = 2f; return }
        spotOwner[best] = i
        spot[i] = best
        jitter[i] = (Random.nextFloat() - 0.5f) * 0.3f
        restHead[i] = (Random.nextFloat() - 0.5f) * 0.9f
        state[i] = APPROACH
        timer[i] = 0f
    }

    private fun release(i: Int) {
        if (spot[i] in spotOwner.indices && spotOwner[spot[i]] == i) spotOwner[spot[i]] = -1
        spot[i] = -1
        releaseFlower(i)
    }

    private fun takeoff(i: Int, fromX: Float, fromY: Float, scared: Boolean) {
        release(i)
        val ang = if (scared) atan2(y[i] - fromY, x[i] - fromX) + (Random.nextFloat() - 0.5f)
                  else -1.5708f + (Random.nextFloat() - 0.5f) * 1.6f
        val sp = 85f * dp
        vx[i] = cos(ang) * sp
        vy[i] = sin(ang) * sp - 45f * dp
        state[i] = TAKEOFF
        timer[i] = 0f
    }

    private fun wrap(a: Float): Float {
        var v = a
        while (v > PI_F) v -= TWO_PI
        while (v < -PI_F) v += TWO_PI
        return v
    }

    private fun turnTo(i: Int, target: Float, rate: Float, dt: Float) {
        heading[i] += wrap(target - heading[i]) * min(1f, rate * dt)
    }

    // ───────── 每帧更新：返回是否需要继续刷新 ─────────
    fun update(dt: Float): Boolean {
        if (!enabled) return false
        clock += dt
        mix = (mix + (if (active) dt else -dt) / 0.7f).coerceIn(0f, 1f)

        if (!inited) {
            if (area.isEmpty) return false
            for (i in 0 until count) spawn(i)
            inited = true
        }
        if (!active && mix <= 0f) {                      // 完全淡出后放飞，不再计算
            for (i in 0 until count) if (state[i] in APPROACH..REST) { release(i); state[i] = FLY }
            return false
        }

        for (i in 0 until count) {
            fade[i] = min(1f, fade[i] + dt * 1.2f)
            val st = state[i]
            if (st != LAND && st != REST) shadowA[i] = max(0f, shadowA[i] - 3f * dt)

            when (st) {
                FLY -> flyStep(i, dt)
                APPROACH -> approachStep(i, dt)
                LAND -> landStep(i, dt)
                REST -> restStep(i, dt)
                TAKEOFF -> takeoffStep(i, dt)
            }

            if (st == FLY || st == APPROACH || st == TAKEOFF) {
                x[i] += vx[i] * dt; y[i] += vy[i] * dt
                if (hypot(vx[i], vy[i]) > 6f * dp) {
                    turnTo(i, atan2(vy[i], vx[i]) + 1.5708f, 6f, dt)
                }
            } else {
                turnTo(i, restHead[i], 5f, dt)
            }
        }
        return true
    }

    private fun flyStep(i: Int, dt: Float) {
        wander[i] += (Random.nextFloat() - 0.5f) * 4.5f * dt
        val m = 20f * dp
        if (x[i] < area.left + m) wander[i] = Random.nextFloat() - 0.5f
        if (x[i] > area.right - m) wander[i] = PI_F + Random.nextFloat() - 0.5f
        if (y[i] < area.top + m) wander[i] = 1.5708f + Random.nextFloat() - 0.5f
        if (y[i] > area.bottom - m) wander[i] = -1.5708f + Random.nextFloat() - 0.5f

        val tvx = cos(wander[i]) * speed[i]
        val tvy = sin(wander[i]) * speed[i] * 0.75f
        vx[i] += (tvx - vx[i]) * min(1f, 1.5f * dt)
        vy[i] += (tvy - vy[i]) * min(1f, 1.5f * dt)

        // 扑动与滑翔交替
        val rate = flapBase[i] * (0.45f + 0.55f * (0.5f + 0.5f * sin(clock * 1.3f + seed[i])))
        flap[i] += rate * dt

        landCd[i] -= dt
        if (active && landCd[i] <= 0f && fade[i] > 0.9f && clock - lastTouch > 1.4f &&
            Random.nextFloat() < 0.5f * dt) tryLand(i)
    }

    private fun approachStep(i: Int, dt: Float) {
        if (!hasSpot(i)) { release(i); state[i] = FLY; return }
        val sx = spotX(i); val sy = spotY(i)
        val dx = sx - x[i]; val dy = sy - y[i]
        val d = hypot(dx, dy).coerceAtLeast(0.001f)
        if (d < 12f * dp) { state[i] = LAND; timer[i] = 0f; return }

        val spd = min(speed[i] * 1.3f, 14f * dp + d * 2.2f)          // 靠近时减速
        val nx = dx / d; val ny = dy / d
        val sway = sin(clock * 4.2f + seed[i]) * 26f * dp * min(1f, d / (90f * dp))  // 蛇形接近
        vx[i] += ((nx * spd - ny * sway) - vx[i]) * min(1f, 4f * dt)
        vy[i] += ((ny * spd + nx * sway) - vy[i]) * min(1f, 4f * dt)
        flap[i] += flapBase[i] * 0.75f * dt
    }

    private fun landStep(i: Int, dt: Float) {
        if (!hasSpot(i)) { release(i); state[i] = FLY; return }
        timer[i] += dt
        val e = min(1f, timer[i] / 0.7f)
        val k = min(1f, 7f * dt)
        x[i] += (spotX(i) - x[i]) * k
        y[i] += (spotY(i) - y[i]) * k
        vx[i] = 0f; vy[i] = 0f
        shadowA[i] = e
        flap[i] += (12f * (1f - e) + 2f * e) * dt
        if (timer[i] >= 0.7f) {
            state[i] = REST
            timer[i] = 0f
            restTimer[i] = restMin + Random.nextFloat() * (restMax - restMin)
            restK[i] = 0.9f; restKT[i] = 0.3f
            retarget[i] = 1.2f
            flutter[i] = 0f
            flutterCd[i] = 2f + Random.nextFloat() * 3f
        }
    }

    private fun restStep(i: Int, dt: Float) {
        if (!hasSpot(i)) { release(i); state[i] = FLY; return }
        x[i] = spotX(i); y[i] = spotY(i)
        vx[i] = 0f; vy[i] = 0f
        shadowA[i] = 1f
        timer[i] += dt
        if (fl[i] >= 0 && Random.nextFloat() < 0.35f * dt) plants?.nudge(fl[i], (if (Random.nextBoolean()) 1f else -1f) * 0.08f)   // 蝴蝶停在花上，花被压得轻轻晃

        // 翅膀多数时间合拢，偶尔张开晒一会儿
        retarget[i] -= dt
        if (retarget[i] <= 0f) {
            if (restKT[i] < 0.5f) { restKT[i] = 0.8f; retarget[i] = 1f + Random.nextFloat() * 1.2f }
            else { restKT[i] = 0.28f + Random.nextFloat() * 0.06f; retarget[i] = 2.2f + Random.nextFloat() * 2.5f }
        }
        restK[i] += (restKT[i] - restK[i]) * min(1f, 2.2f * dt)

        // 偶尔快速抖翅
        flutterCd[i] -= dt
        if (flutterCd[i] <= 0f) { flutter[i] = 0.35f; flutterCd[i] = 2.5f + Random.nextFloat() * 3.5f }
        if (flutter[i] > 0f) flutter[i] -= dt
        curK[i] = if (flutter[i] > 0f) 0.55f + 0.4f * sin(clock * 38f)
                  else restK[i] + 0.03f * sin(clock * 2f + seed[i])

        if (timer[i] >= restTimer[i]) takeoff(i, 0f, 0f, false)
    }

    private fun takeoffStep(i: Int, dt: Float) {
        timer[i] += dt
        vx[i] *= (1f - 1.2f * dt)
        vy[i] *= (1f - 1.2f * dt)
        flap[i] += (30f - 12f * min(1f, timer[i] / 0.6f)) * dt
        if (timer[i] >= 0.6f) {
            state[i] = FLY
            wander[i] = atan2(vy[i], vx[i])
            landCd[i] = 5f + Random.nextFloat() * 6f
        }
    }

    // ───────── 绘制 ─────────
    fun draw(c: Canvas) {
        if (!enabled || !inited || mix <= 0.01f) return
        // 先画停着的，再画飞着的，飞行的蝴蝶盖在上面
        for (pass in 0..1) {
            for (i in 0 until count) {
                val resting = state[i] == LAND || state[i] == REST
                if ((pass == 0) != resting) continue
                drawOne(c, i)
            }
        }
    }

    private fun wingK(i: Int, hind: Boolean): Float {
        val ph = flap[i] - (if (hind) 0.55f else 0f)            // 后翅相位滞后
        val s = 0.5f + 0.5f * cos(ph)                           // 1=张开 0=合拢
        val flapK = 0.14f + 0.86f * (s * s * (3f - 2f * s))
        return when (state[i]) {
            REST -> curK[i].coerceIn(0.1f, 1f)
            LAND -> { val e = min(1f, timer[i] / 0.7f); flapK * (1f - e) + 0.9f * e }
            else -> flapK
        }
    }

    private fun drawOne(c: Canvas, i: Int) {
        val f = fade[i] * mix * alphaMul
        if (f <= 0.01f) return
        val a = (255 * f).toInt().coerceIn(0, 255)
        val u = sizeDp * dp * scale[i] / 100f                   // 单位 → 像素
        val kF = wingK(i, false)
        val kH = wingK(i, true)
        val flying = state[i] != LAND && state[i] != REST
        val bob = if (flying) sin(flap[i]) * 1.6f * dp else 0f   // 扇翅带动身体起伏

        // 落地阴影
        if (shadowA[i] > 0.02f) {
            shadowP.alpha = (0x38 * shadowA[i] * f).toInt().coerceIn(0, 255)
            val sw = 95f * u * (0.25f + 0.75f * kF)
            rf.set(x[i] - sw + 2f * dp, y[i] - 12f * u + 4f * dp, x[i] + sw + 2f * dp, y[i] + 52f * u + 4f * dp)
            c.drawOval(rf, shadowP)
        }

        c.save()
        c.translate(x[i], y[i] + bob)
        c.rotate(Math.toDegrees(heading[i].toDouble()).toFloat())
        c.scale(u, u)

        val art = arts[kind[i]]
        wingPaint.alpha = a
        for (side in 0..1) {                                     // 后翅在下
            val sx = if (side == 0) 1f else -1f
            c.save(); c.scale(sx * kH, 0.9f + 0.1f * kH)
            c.drawBitmap(art.hind, null, dst, wingPaint)
            c.restore()
        }
        for (side in 0..1) {                                     // 前翅在上
            val sx = if (side == 0) 1f else -1f
            c.save(); c.scale(sx * kF, 0.9f + 0.1f * kF)
            c.drawBitmap(art.fore, null, dst, wingPaint)
            c.restore()
        }
        drawBody(c, i, a)
        c.restore()
    }

    /** 躯干与触角，单位坐标：头朝上，胸在原点上方 */
    private fun drawBody(c: Canvas, i: Int, a: Int) {
        bodyP.alpha = a; thoraxP.alpha = a; eyeP.alpha = a
        antP.alpha = a; segP.alpha = (a * 0.6f).toInt(); glintP.alpha = a

        // 触角：飞行时随风微摆，休息时缓慢转动探测
        val sway = sin(clock * 2.6f + seed[i]) * 2.4f +
            (if (state[i] == REST) sin(clock * 0.9f + seed[i] * 2f) * 3.5f else 0f)
        for (s in intArrayOf(-1, 1)) {
            ant.rewind()
            ant.moveTo(s * 2.6f, -46f)
            ant.quadTo(s * 9f + sway * 0.4f, -76f, s * 22f + sway, -98f)
            c.drawPath(ant, antP)
            c.drawCircle(s * 22f + sway, -98f, 2.8f, bodyP)       // 触角末端的小球
        }

        c.drawPath(abdomen, bodyP)                                 // 腹部 + 分节
        var yy = 6f
        while (yy < 60f) { c.drawLine(-5f, yy, 5f, yy, segP); yy += 8f }
        c.drawOval(thorax, thoraxP)                                // 胸部
        c.drawCircle(0f, -43f, 6.6f, bodyP)                        // 头
        for (s in intArrayOf(-1, 1)) {                             // 复眼 + 高光
            c.drawCircle(s * 3.6f, -45f, 2.2f, eyeP)
            c.drawCircle(s * 3.1f, -46f, 0.8f, glintP)
        }
    }
}

/* ═════════════ 接入键盘 View ═════════════

private val butterflies = ButterflyField(dp, count = 4)

// 布局变化时（onSizeChanged）
butterflies.area.set(0f, 0f, w.toFloat(), h.toFloat())
butterflies.setKeys(keys.map { it.rect })      // 会自动取最上面一排作为落点

// onDraw：先画键，最后画蝴蝶
butterflies.active = (skin == Skin.DAY)        // 夜晚自动淡出，萤火虫接管
val bMoving = butterflies.update(dt)
// ... 画按键 ...
butterflies.draw(canvas)
if (moving || bMoving) postInvalidateOnAnimation()

// 触摸按下
butterflies.onDown(e.x, e.y)

// 视图销毁
butterflies.release()

// FireflyKeyboard 里原来的 DAY 分支（drawButterflies）改成直接 return，
// 避免白天出现两套蝴蝶。
══════════════════════════════════════════ */
