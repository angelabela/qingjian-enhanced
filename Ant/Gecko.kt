package com.example.keyboard   // 改成你的包名

import android.graphics.*
import kotlin.math.*
import kotlin.random.Random

/**
 * 壁虎：通过 Creature 接口接入，用法 critters.addCreature(Gecko(dp))。
 *
 * 种类随机（豹纹守宫、壁虎、昼守宫、大壁虎），每次再对颜色做小幅随机偏移。
 * 外形：头、身体、尾巴沿同一条轨迹蛇形跟随；颗粒状的皮肤、斑点或横纹；大而凸出的眼睛配竖直瞳孔；
 *       四肢各有五个张开的脚趾和趾垫。
 * 习性：
 *   · 走走停停，头左右张望；走路时四肢"对角交替"迈步（左前 + 右后，右前 + 左后）
 *   · 没有眼睑的壁虎会用舌头舔自己的眼睛
 *   · 发现蚂蚁后先定住、一小步一小步地潜行，头始终对着猎物，近了猛地扑上去一口咬住
 *   · 受惊（手指靠近、天敌靠近）就逃，逃的时候可能甩掉尾巴：断尾会在原地扭动好几秒再淡出，
 *     壁虎剩下一小截浅色的短尾，过一阵慢慢长回来
 * 食物链：吃蚂蚁（蚂蚁会自动躲它），被蛇吃（蛇还不会主动追它）。
 */
class Gecko(private val dp: Float) : Creature {
    companion object {
        val SPECIES: Species = FoodWeb.register(Species("gecko", "壁虎", 3, 30f, 30f, 110f, 80f, 140f, 25f, 40f, 40f)).also {
            FoodWeb.link(it, FoodWeb.ANT)
            FoodWeb.link(FoodWeb.SNAKE, it)
            it.kind = SpeciesKind.ADOPTABLE; it.basePower = 12f
            FoodWeb.rival(it, FoodWeb.SPIDER)
        }
        private const val PI_F = 3.1415927f
        private const val TWO_PI = 6.2831855f
        private const val HALF_PI = 1.5707964f
        private const val N = 16                 // 身体 + 尾巴的节数
        private const val BODY = 8               // 前 8 节是头和身体，后面是尾巴
        private const val SEG_U = 11.5f          // 每节长度（单位坐标）
        private const val TOTAL_U = 184f
        private const val TR = 160
        private const val STRIDE = 9f
        private const val BETA = 0.6f
        private const val G_WAIT = 0; private const val G_ENTER = 1; private const val G_WALK = 2
        private const val G_PAUSE = 3; private const val G_STALK = 4; private const val G_LUNGE = 5
        private const val G_EAT = 6; private const val G_FLEE = 7; private const val G_FREEZE = 8
        private const val G_LEAVE = 9
    }

    override val species: Species = SPECIES
    override var x = 0f
    override var y = 0f
    override val alive: Boolean get() = st != G_WAIT
    override fun sortY(): Float = gy[min(4, N - 1)]
    override val bodyPoints: Int get() = 6
    override fun bodyPoint(k: Int, out: FloatArray) { val j = min(k * 2, N - 1); out[0] = gx[j]; out[1] = gy[j] }
    override val bodyRadiusDp: Float get() = 7f
    override var scaleK: Float = 1f
    override fun nudge(dx: Float, dy: Float) { x += dx; y += dy }

    private var st = G_WAIT
    private var tailWag = 0f                 // 尾巴摆动幅度：潜行时尾巴左右摆，是壁虎逼近猎物时的特征动作
    private var headLift = 0f                // 俯卧撑展示：前身撑起，头抬高
    private var timer = 0f
    private var gap = 15f
    private var age = 0f
    private var life = 30f
    private var cd = 0f
    private var clock = 0f
    private var inited = false
    private var lastTouch = -10f

    private var ang = 0f
    private var spd = 0f
    private var want = 0f
    private var turn = 0f
    private var phase = 0f
    private var gait = 0f
    private var rest = 1f
    private var yaw = 0f
    private var elev = 0f
    private var headTurn = 0f
    private var headTilt = 0f
    private var mouth = 0f
    private var tongue = 0f
    private var tongueSide = 1f
    private var burst = true
    private var burstT = 0f
    private var pauseKind = 0
    private var pauseDur = 1.5f
    private var fleeAng = 0f
    private var fleeDur = 2f
    private var stalkT = 0f
    private var lungeT = 0f
    private var eatT = 0f
    private var blinkT = 2f
    private var tailFrac = 1f
    private var regen = false
    private var seed = 0f

    // 皮肤
    private var kind = 0
    private var base = 0; private var belly = 0; private var spotC = 0; private var bandC = 0
    private var irisC = 0; private var legC = 0; private var regenC = 0
    private var sizeDp = 30f
    private var walkSpd = 30f
    private var hasLids = false
    private val spotK = IntArray(26); private val spotL = FloatArray(26); private val spotR = FloatArray(26)

    // 身体链：头 → 尾，沿头走过的轨迹排布
    private val gx = FloatArray(N); private val gy = FloatArray(N); private val ga = FloatArray(N)
    private val tx = FloatArray(TR); private val ty = FloatArray(TR)
    private var tNew = 0
    private var tLastX = 0f
    private var tLastY = 0f

    // 断掉的尾巴
    private var dtOn = false
    private var dtT = 0f
    private val dtX = FloatArray(10); private val dtY = FloatArray(10); private val dtA = FloatArray(10)
    private var dtN = 0

    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val bodyPath = Path()
    private val dorsPath = Path()
    private val tmp = Path()
    private val rf = RectF()
    private val rr = FloatArray(N)
    private val out = FloatArray(2)
    private val antSet = setOf("ant")
    private val kneeA = FloatArray(2)
    private val headPath = Path().apply {
        moveTo(0f, -14f)
        cubicTo(4f, -14f, 8f, -9f, 8.5f, -2f)
        cubicTo(9f, 3f, 7f, 8f, 3f, 9f)
        lineTo(-3f, 9f)
        cubicTo(-7f, 8f, -9f, 3f, -8.5f, -2f)
        cubicTo(-8f, -9f, -4f, -14f, 0f, -14f)
        close()
    }

    // ───────── 工具 ─────────
    override var lookSeed = 0L                                        // 外观种子：非 0 时，种类、颜色、斑点每次出生都一样
    private var lookRng: Random = Random.Default
    private fun rnd(a: Float, b: Float) = a + lookRng.nextFloat() * (b - a)
    private fun deg(r: Float) = r * 57.29578f
    private fun unit() = sizeDp * dp * scaleK / TOTAL_U
    private fun wrap(a: Float): Float {
        var v = a
        while (v > PI_F) v -= TWO_PI
        while (v < -PI_F) v += TWO_PI
        return v
    }
    private fun turnToward(cur: Float, des: Float, rate: Float, dt: Float): Float {
        val m = rate * dt
        return cur + wrap(des - cur).coerceIn(-m, m)
    }
    private fun withAlpha(color: Int, a: Int): Int = (((color ushr 24) * a / 255) shl 24) or (color and 0x00FFFFFF)
    private fun fill(color: Int, a: Int): Paint { fillP.style = Paint.Style.FILL; fillP.color = withAlpha(color, a); return fillP }
    private fun mixC(p: Int, q: Int, t: Float): Int {
        fun ch(a: Int, b: Int) = (a + (b - a) * t).toInt()
        return Color.argb(255, ch(Color.red(p), Color.red(q)), ch(Color.green(p), Color.green(q)), ch(Color.blue(p), Color.blue(q)))
    }
    private fun jit(col: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(col, hsv)
        hsv[0] = (hsv[0] + rnd(-6f, 6f) + 360f) % 360f
        hsv[1] = (hsv[1] * rnd(0.9f, 1.1f)).coerceIn(0f, 1f)
        hsv[2] = (hsv[2] * rnd(0.92f, 1.08f)).coerceIn(0f, 1f)
        return Color.HSVToColor(Color.alpha(col), hsv)
    }
    private fun arriveSpeed(d: Float, diff: Float, maxSpd: Float, turnRate: Float): Float {
        val radius = maxSpd / turnRate
        var sp = maxSpd
        if (d < 2.5f * radius) sp = min(sp, 6f * dp + d * turnRate * 0.8f)
        if (abs(diff) > 0.8f) sp *= 1f - 0.6f * min(1f, (abs(diff) - 0.8f) / 1.5f)
        return sp
    }
    private fun nVis(): Int = BODY + max(2, (8 * tailFrac).roundToInt())

    // ───────── 出生 ─────────
    private fun spawn(env: CreatureEnv) {
        lookRng = if (lookSeed != 0L) Random(lookSeed) else Random.Default
        kind = lookRng.nextInt(4)
        seed = rnd(0f, 10f)
        when (kind) {
            0 -> { base = jit(0xFFE3C070.toInt()); belly = 0xFFF4EBD2.toInt(); spotC = jit(0xFF5A3A1E.toInt()); bandC = jit(0xFF6A4A28.toInt())
                   irisC = 0xFFC8B060.toInt(); sizeDp = 32f; walkSpd = 26f; hasLids = true }
            1 -> { base = jit(0xFFC9B9A8.toInt()); belly = 0xFFEDE3D4.toInt(); spotC = jit(0xFF7A6A5A.toInt()); bandC = jit(0xFF6A5A4A.toInt())
                   irisC = 0xFFD0B070.toInt(); sizeDp = 28f; walkSpd = 34f; hasLids = false }
            2 -> { base = jit(0xFF3DB04A.toInt()); belly = 0xFFE8EFA8.toInt(); spotC = jit(0xFFD8402A.toInt()); bandC = jit(0xFF2A8A38.toInt())
                   irisC = 0xFFE8A040.toInt(); sizeDp = 27f; walkSpd = 32f; hasLids = false }
            else -> { base = jit(0xFF6E8AA8.toInt()); belly = 0xFFDDE4EC.toInt(); spotC = jit(0xFFE07A2A.toInt()); bandC = jit(0xFF4A5E78.toInt())
                   irisC = 0xFFE0C070.toInt(); sizeDp = 34f; walkSpd = 28f; hasLids = false }
        }
        legC = mixC(base, 0xFF000000.toInt(), 0.12f)
        regenC = mixC(base, 0xFFFFFFFF.toInt(), 0.28f)
        for (i in spotK.indices) { spotK[i] = lookRng.nextInt(2, N - 1); spotL[i] = rnd(-0.75f, 0.75f); spotR[i] = rnd(0.7f, 1.8f) }
        lookRng = Random.Default
        SPECIES.sizeDp = sizeDp
        age = 0f; life = rnd(SPECIES.lifeMin, SPECIES.lifeMax); cd = 2f; timer = 0f
        spd = 0f; turn = 0f; mouth = 0f; tongue = 0f; headTurn = 0f; headTilt = 0f; dtOn = dtOn && dtT < 6f
        val left = Random.nextBoolean()
        x = if (left) env.area.left - 10f * dp else env.area.right + 10f * dp
        y = rnd(env.area.top + 0.25f * env.area.height(), env.area.bottom - 30f * dp)
        ang = if (left) 0f else PI_F
        val ds = 1.2f * dp
        for (j in 0 until TR) {                           // 身体先排在画面外，随后一节节爬进来
            val idx = TR - 1 - j
            tx[idx] = x - cos(ang) * j * ds; ty[idx] = y - sin(ang) * j * ds
        }
        tNew = TR - 1; tLastX = x; tLastY = y
        layout()
        st = G_ENTER
    }

    private fun layout() {
        val segPx = SEG_U * unit()
        gx[0] = x; gy[0] = y
        var px = x; var py = y
        var idx = tNew
        var k = 1
        var remain = segPx
        var steps = 0
        while (k < N && steps < TR) {
            val qx = tx[idx]; val qy = ty[idx]
            var d = hypot(qx - px, qy - py)
            while (k < N && d >= remain && d > 0.0001f) {
                val t = remain / d
                px += (qx - px) * t; py += (qy - py) * t
                gx[k] = px; gy[k] = py
                k++
                remain = segPx
                d = hypot(qx - px, qy - py)
            }
            remain -= d
            px = qx; py = qy
            idx = (idx - 1 + TR) % TR
            steps++
        }
        while (k < N) { gx[k] = gx[k - 1] - cos(ang) * segPx; gy[k] = gy[k - 1] - sin(ang) * segPx; k++ }
        for (j in 0 until N) {
            val p = max(j - 1, 0); val n = min(j + 1, N - 1)
            ga[j] = atan2(gy[p] - gy[n], gx[p] - gx[n])
        }
        ga[0] = ang
        if (tailWag > 0.01f) {                                   // 尾巴末段左右摆动，离身体越远摆得越大
            for (k in BODY until N) {
                val f = (k - BODY + 1f) / (N - BODY)
                val lat = sin(clock * 9f - k * 0.7f) * tailWag * 0.8f * segPx * f
                gx[k] += -sin(ga[k]) * lat; gy[k] += cos(ga[k]) * lat
            }
            for (j in BODY until N) {
                val p = j - 1; val n = min(j + 1, N - 1)
                ga[j] = atan2(gy[p] - gy[n], gx[p] - gx[n])
            }
        }
    }

    private fun pushTrail() {
        val ds = 1.2f * dp
        val dx = x - tLastX; val dy = y - tLastY
        val d = hypot(dx, dy)
        if (d < ds) return
        val n = min((d / ds).toInt(), 8)
        for (s in 1..n) { tNew = (tNew + 1) % TR; tx[tNew] = tLastX + dx / d * ds * s; ty[tNew] = tLastY + dy / d * ds * s }
        tLastX += dx / d * ds * n; tLastY += dy / d * ds * n
    }

    // ───────── 行为 ─────────
    override fun onTouch(px: Float, py: Float) {
        lastTouch = clock
        if (st == G_WAIT || st == G_LEAVE || st == G_FLEE) return
        val d = hypot(px - x, py - y)
        if (d < 70f * dp) {
            if (st == G_EAT && d > 40f * dp) return
            if (Random.nextFloat() < 0.4f) startFreeze() else startFlee(px, py)
        }
    }

    private fun startFreeze() { st = G_FREEZE; timer = 0f; pauseDur = rnd(0.8f, 1.4f); want = 0f }

    private fun startFlee(fx: Float, fy: Float) {
        st = G_FLEE; timer = 0f; fleeDur = rnd(1.5f, 2.5f)
        fleeAng = atan2(y - fy, x - fx) + rnd(-0.4f, 0.4f)
        if (tailFrac > 0.7f && !dtOn && hypot(fx - x, fy - y) < 45f * dp && Random.nextFloat() < 0.45f) dropTail()
    }

    /** 断尾求生：断掉的尾巴留在原地扭动，壁虎剩一小截浅色的短尾 */
    private fun dropTail() {
        val nv = nVis()
        dtN = min(10, nv - BODY)
        for (j in 0 until dtN) { dtX[j] = gx[BODY + j]; dtY[j] = gy[BODY + j]; dtA[j] = ga[BODY + j] }
        dtOn = true; dtT = 0f
        tailFrac = 0.25f; regen = true
    }

    private fun startPause() {
        st = G_PAUSE; timer = 0f; pauseDur = rnd(1.2f, 3f)
        pauseKind = if (!hasLids && Random.nextFloat() < 0.4f) 1 else Random.nextInt(2) * 2     // 0 张望，1 舔眼睛，2 不动
        if (pauseKind == 2 && Random.nextFloat() < 0.35f) { pauseKind = 3; pauseDur = 2.0f }      // 3 俯卧撑：壁虎的领地展示动作
        if (pauseKind == 1) { tongueSide = if (Random.nextBoolean()) 1f else -1f; pauseDur = 1.8f }
    }

    override fun update(dt: Float, env: CreatureEnv) {
        clock += dt
        if (tailFrac < 1f) tailFrac = min(1f, tailFrac + dt / 120f)            // 尾巴慢慢长回来
        if (dtOn) { dtT += dt; if (dtT > 6f) dtOn = false }
        if (!inited) { inited = true; gap = rnd(10f, 25f) }
        if (st == G_WAIT) {
            timer += dt
            if (timer >= gap && !env.area.isEmpty) spawn(env)
            return
        }
        timer += dt; age += dt; cd = max(0f, cd - dt)
        val ang0 = ang
        val px0 = x; val py0 = y
        var wave = 0f
        want = 0f
        var mouthT = 0f
        var tongueT = 0f
        var headT = 0f
        var liftT = 0f
        val area = env.area

        when (st) {
            G_ENTER -> {
                want = 34f * dp; wave = 0.5f
                if (x > area.left + 20f * dp && x < area.right - 20f * dp) { st = G_WALK; burst = true; burstT = rnd(0.8f, 1.8f); timer = 0f }
            }
            G_WALK -> {
                burstT -= dt
                if (burstT <= 0f) { if (Random.nextFloat() < 0.5f) startPause() else burstT = rnd(0.8f, 2f) }
                if (st == G_WALK) {
                    want = walkSpd * dp; wave = 0.8f
                    turn += ((Random.nextFloat() - 0.5f) * 5f - turn * 2f) * dt
                    turn = turn.coerceIn(-1.1f, 1.1f)
                    ang += turn * dt
                    val e = if (x < area.left + 28f * dp || x > area.right - 28f * dp || y < area.top + 28f * dp || y > area.bottom - 28f * dp)
                        atan2(area.centerY() - y, area.centerX() - x) else Float.NaN
                    if (!e.isNaN()) ang = turnToward(ang, e, 2f, dt)
                    if (age > life) { st = G_LEAVE; timer = 0f }
                }
                scan(env)
            }
            G_PAUSE -> {
                when (pauseKind) {
                    0 -> headT = 0.7f * sin(clock * 1.6f + seed)                       // 左右张望
                    3 -> liftT = max(0f, sin(timer * PI_F * 2.5f))                      // 连做两三个俯卧撑
                    1 -> {                                                              // 舔眼睛
                        val t = (timer / pauseDur).coerceIn(0f, 1f)
                        tongueT = sin(PI_F * t).coerceAtLeast(0f)
                        headT = 0.5f * tongueSide * sin(PI_F * t)
                    }
                }
                if (timer >= pauseDur) { st = G_WALK; burstT = rnd(0.8f, 2f); timer = 0f }
                scan(env)
            }
            G_STALK -> {
                if (!env.nearest(x, y, 170f * dp, antSet, out) || timer > 8f) { st = G_WALK; cd = 3f; timer = 0f }
                else {
                    val dx = out[0] - x; val dy = out[1] - y
                    val d = hypot(dx, dy)
                    val dir = atan2(dy, dx)
                    ang = turnToward(ang, dir, 4f, dt)
                    headT = wrap(dir - ang).coerceIn(-0.6f, 0.6f)
                    stalkT += dt
                    want = if ((stalkT % 0.8f) < 0.4f) 14f * dp else 0f             // 走一步，停一下
                    wave = 0.3f
                    if (d < 24f * dp && abs(wrap(dir - ang)) < 0.35f) { st = G_LUNGE; timer = 0f; lungeT = 0f }
                    if (env.hasThreat(x, y, SPECIES.senseDanger * dp, SPECIES, out)) startFlee(out[0], out[1])
                }
            }
            G_LUNGE -> {
                lungeT += dt
                want = 150f * dp; mouthT = 1f
                if (env.nearest(x, y, 40f * dp, antSet, out)) ang = turnToward(ang, atan2(out[1] - y, out[0] - x), 14f, dt)
                val mx = x + cos(ang) * 9f * dp; val my = y + sin(ang) * 9f * dp
                if (lungeT > 0.04f && env.eat("ant", mx, my, 10f * dp)) { st = G_EAT; timer = 0f; eatT = 0f; spd = 0f }
                else if (lungeT >= 0.22f) { st = G_PAUSE; pauseKind = 2; pauseDur = 1.2f; timer = 0f; cd = 4f }   // 扑空
            }
            G_EAT -> {
                eatT += dt
                mouthT = if ((eatT % 0.5f) < 0.2f) 0.6f else 0.05f                  // 咀嚼、吞咽
                headT = 0.15f * sin(eatT * 9f)
                if (eatT >= 2.4f) { st = G_PAUSE; pauseKind = if (hasLids) 2 else 1; tongueSide = 1f; pauseDur = 1.8f; timer = 0f; cd = 6f }
            }
            G_FLEE -> {
                want = SPECIES.fleeSpd * dp; wave = 1.6f
                ang = turnToward(ang, fleeAng, 6f, dt)
                val e = if (x < area.left + 24f * dp || x > area.right - 24f * dp || y < area.top + 24f * dp || y > area.bottom - 24f * dp)
                    atan2(area.centerY() - y, area.centerX() - x) else Float.NaN
                if (!e.isNaN()) fleeAng = e
                if (timer >= fleeDur) { st = G_WALK; burstT = rnd(0.8f, 2f); cd = 6f; timer = 0f }
            }
            G_FREEZE -> {
                headT = 0.3f * sin(clock * 3f)
                if (timer >= pauseDur) startFlee(x - cos(ang) * 30f * dp, y - sin(ang) * 30f * dp)
            }
            G_LEAVE -> {
                val left = x < area.centerX()
                ang = turnToward(ang, if (left) PI_F else 0f, 3f, dt)
                want = 40f * dp; wave = 0.8f
                val tailX = gx[N - 1]
                if ((left && tailX < area.left - 14f * dp) || (!left && tailX > area.right + 14f * dp)) {
                    st = G_WAIT; timer = 0f; gap = rnd(45f, 110f)
                }
            }
        }

        val nerv = if (clock - lastTouch < 1.2f && st != G_FREEZE) 1.1f else 1f
        val maxTurn = (spd / (12f * dp)).coerceIn(0.5f, 8f)                          // 限制最小转弯半径，避免身体打结
        spd += (want * nerv - spd) * min(1f, (if (st == G_LUNGE) 30f else 7f) * dt)
        if (wave != 0f) ang += wave * 3.2f * sin(phase) * dt * min(1f, spd / (14f * dp))     // 身体左右摆动
        phase += 7f * dt
        ang = ang0 + wrap(ang - ang0).coerceIn(-maxTurn * dt, maxTurn * dt)
        x += cos(ang) * spd * dt
        y += sin(ang) * spd * dt
        val wagT = when (st) {
            G_STALK -> 1f
            G_LUNGE -> 0.5f
            G_PAUSE -> if (pauseKind == 2 || pauseKind == 3) 0.4f else 0.15f
            else -> 0.12f
        }
        tailWag += (wagT - tailWag) * min(1f, 6f * dt)
        headLift += (liftT - headLift) * min(1f, 14f * dt)
        pushTrail(); layout()

        headTurn += (headT - headTurn) * min(1f, 8f * dt)
        mouth += (mouthT - mouth) * min(1f, 14f * dt)
        tongue += (tongueT - tongue) * min(1f, 16f * dt)
        val u = unit()
        gait += min(7f, (spd / u) * BETA / (2f * STRIDE)) * dt
        rest += ((if (spd < 3f * dp) 1f else 0f) - rest) * min(1f, 5f * dt)
        yaw += (wrap(ang - ang0) / max(dt, 0.001f) * 0.12f - yaw) * min(1f, 6f * dt)
        elev += ((if (env.onKey(gx[3], gy[3])) 1f else 0f) - elev) * min(1f, 9f * dt)
        blinkT -= dt; if (blinkT < -0.14f) blinkT = rnd(2f, 5f)
    }

    /** 发现猎物就潜行；有天敌就逃 */
    private fun scan(env: CreatureEnv) {
        if (cd <= 0f && Random.nextFloat() < 0.15f) {
            if (env.nearest(x, y, SPECIES.senseFood * dp, antSet, out)) { st = G_STALK; timer = 0f; stalkT = 0f; return }
        }
        if (env.hasThreat(x, y, SPECIES.senseDanger * dp, SPECIES, out)) startFlee(out[0], out[1])
    }

    // ───────── 绘制 ─────────
    override fun draw(c: Canvas, alpha: Int) {
        if (st == G_WAIT && !dtOn) return
        val a = alpha.coerceIn(0, 255)
        if (a <= 2) return
        if (dtOn) drawDetachedTail(c, a)
        if (st == G_WAIT) return
        val u = unit() * (1f + 0.06f * elev)
        val nv = nVis()
        for (k in 0 until N) rr[k] = radius(k, nv) * u

        val so = (1.2f + 1.8f * elev) * dp
        buildBody(bodyPath, 1f, nv)                                                // 影子
        c.save(); c.translate(so, so); c.drawPath(bodyPath, fill(0x38000000, a)); c.restore()

        drawLegs(c, a, u, nv)

        buildBody(bodyPath, 1f, nv)                                                // 腹侧浅色边缘
        c.drawPath(bodyPath, fill(belly, a))
        buildBody(dorsPath, 0.84f, nv)
        c.drawPath(dorsPath, fill(base, a))
        if (regen && nv > BODY) {                                                  // 重新长出的尾巴更浅、更光滑
            tmp.rewind()
            for (k in BODY until nv) { val r = rr[k] * 0.84f; val lx = gx[k] - sin(ga[k]) * r; val ly = gy[k] + cos(ga[k]) * r; if (k == BODY) tmp.moveTo(lx, ly) else tmp.lineTo(lx, ly) }
            for (k in nv - 1 downTo BODY) { val r = rr[k] * 0.84f; tmp.lineTo(gx[k] + sin(ga[k]) * r, gy[k] - cos(ga[k]) * r) }
            tmp.close()
            c.drawPath(tmp, fill(regenC, a))
        }
        drawPattern(c, a, u, nv)

        strokeP.color = withAlpha(0x44000000, a); strokeP.strokeWidth = 0.9f * dp     // 边缘暗线
        c.drawPath(dorsPath, strokeP)
        drawHead(c, a, u)
    }

    private fun radius(k: Int, nv: Int): Float = when (k) {
        0 -> 3.2f; 1 -> 7.5f; 2 -> 5.2f; 3 -> 7.6f; 4 -> 8.6f; 5 -> 8.4f; 6 -> 7.8f; 7 -> 6.2f
        else -> {
            val t = (k - 7f) / max(nv - 8f, 1f)
            max(1.1f, 6.2f * (1f - t * 0.92f))
        }
    }

    private fun buildBody(p: Path, f: Float, nv: Int) {
        p.rewind()
        for (k in 0 until nv) {
            val r = rr[k] * f
            val lx = gx[k] - sin(ga[k]) * r; val ly = gy[k] + cos(ga[k]) * r
            if (k == 0) p.moveTo(lx, ly) else p.lineTo(lx, ly)
        }
        for (k in nv - 1 downTo 0) { val r = rr[k] * f; p.lineTo(gx[k] + sin(ga[k]) * r, gy[k] - cos(ga[k]) * r) }
        p.close()
    }

    private fun drawPattern(c: Canvas, a: Int, u: Float, nv: Int) {
        // 斑点（豹纹、昼守宫、大壁虎的橙斑）
        if (kind != 1) {
            for (i in spotK.indices) {
                val k = spotK[i]
                if (k >= nv) continue
                val lat = rr[k] * 0.84f * spotL[i]
                val rad = spotR[i] * u * (if (kind == 2) 0.8f else 1f) * (rr[k] / (8f * u) + 0.3f)
                c.drawCircle(gx[k] - sin(ga[k]) * lat, gy[k] + cos(ga[k]) * lat, rad, fill(spotC, (a * (if (kind == 0) 0.85f else 0.9f)).toInt()))
            }
        }
        // 横纹（壁虎的身体、所有种类没断过的尾巴）
        strokeP.color = withAlpha(bandC, (a * 0.7f).toInt())
        strokeP.strokeWidth = 3.4f * u * (if (kind == 1) 1.2f else 1f)
        val from = if (kind == 1) 3 else BODY
        val to = if (regen) BODY else nv
        var k = from
        while (k < to) {
            val r = rr[k] * 0.8f
            c.drawLine(gx[k] - sin(ga[k]) * r, gy[k] + cos(ga[k]) * r, gx[k] + sin(ga[k]) * r, gy[k] - cos(ga[k]) * r, strokeP)
            k += 2
        }
        // 颗粒状的皮肤
        for (j in 2 until nv) {
            for (s in -1..1) {
                val lat = rr[j] * 0.45f * s
                c.drawCircle(gx[j] - sin(ga[j]) * lat, gy[j] + cos(ga[j]) * lat, 0.7f * u, fill(0x22000000, a))
            }
        }
        // 背脊高光
        tmp.rewind()
        for (j in 2 until nv - 1) {
            val d = -sin(ga[j]) * (-0.6f) + cos(ga[j]) * (-0.8f)
            val off = rr[j] * 0.4f * d
            val px = gx[j] - sin(ga[j]) * off; val py = gy[j] + cos(ga[j]) * off
            if (j == 2) tmp.moveTo(px, py) else tmp.lineTo(px, py)
        }
        strokeP.color = withAlpha(0x30FFFFFF, a); strokeP.strokeWidth = 2.6f * u
        c.drawPath(tmp, strokeP)
    }

    /** 四肢：对角交替迈步，每条腿两段加五个张开的脚趾和趾垫 */
    private fun drawLegs(c: Canvas, a: Int, u: Float, nv: Int) {
        val yawK = yaw.coerceIn(-0.5f, 0.5f)
        for (leg in 0..3) {
            val front = leg < 2
            val s = if (leg % 2 == 0) -1f else 1f
            val seg = if (front) 3 else 6
            // 对角步态：左前 + 右后一组，右前 + 左后一组
            var ph = gait + (if ((if (front) leg else leg - 2) % 2 == (if (front) 0 else 1)) 0f else 0.5f)
            ph -= floor(ph)
            val f: Float
            val lift: Float
            if (ph < BETA) { val t = ph / BETA; f = STRIDE * (1f - 2f * t); lift = 0f }
            else { val t = (ph - BETA) / (1f - BETA); val e = t * t * (3f - 2f * t); f = STRIDE * (-1f + 2f * e); lift = sin(PI_F * t) }
            val strideK = (1f - s * yawK).coerceIn(0.55f, 1.45f)
            val r = rr[seg] / u                                                        // 以单位坐标计的体宽
            val hipX = r * 0.8f; val hipY = 0f
            val footX = r + (if (front) 15f else 14f) - 3f * lift
            val footY = (if (front) 6f else -5f) + f * strideK * (1f - rest)
            solveOut(hipX, hipY, footX, footY, 14f, 13f)
            val kx = kneeA[0]; val ky = kneeA[1]
            strokeP.color = withAlpha(legC, a); strokeP.strokeWidth = 3.4f * u
            c.drawLine(wX(seg, s, u, hipX, hipY), wY(seg, s, u, hipX, hipY), wX(seg, s, u, kx, ky), wY(seg, s, u, kx, ky), strokeP)
            strokeP.strokeWidth = 2.6f * u
            c.drawLine(wX(seg, s, u, kx, ky), wY(seg, s, u, kx, ky), wX(seg, s, u, footX, footY), wY(seg, s, u, footX, footY), strokeP)
            // 五个张开的脚趾，末端是趾垫
            val toeDir = if (front) 0.9f else 1.1f                                     // 趾尖朝向（相对侧向，朝前）
            for (j in 0..4) {
                val ta = toeDir + (j - 2) * 0.4f
                val tl = if (j == 2) 7.5f else if (j == 1 || j == 3) 6.5f else 5f
                val lx = footX + cos(ta) * tl
                val ly = footY + sin(ta) * tl
                strokeP.color = withAlpha(legC, a); strokeP.strokeWidth = 1.3f * u
                c.drawLine(wX(seg, s, u, footX, footY), wY(seg, s, u, footX, footY), wX(seg, s, u, lx, ly), wY(seg, s, u, lx, ly), strokeP)
                c.drawCircle(wX(seg, s, u, lx, ly), wY(seg, s, u, lx, ly), 1.3f * u, fill(mixC(base, 0xFFFFFFFF.toInt(), 0.35f), a))
            }
        }
    }

    /** 腿的局部坐标（lx 向外、ly 向前，单位坐标）换算成屏幕坐标；s 为左右（-1 左、1 右） */
    private fun wX(seg: Int, s: Float, u: Float, lx: Float, ly: Float) =
        gx[seg] + (-sin(ga[seg]) * s * lx + cos(ga[seg]) * ly) * u

    private fun wY(seg: Int, s: Float, u: Float, lx: Float, ly: Float) =
        gy[seg] + (cos(ga[seg]) * s * lx + sin(ga[seg]) * ly) * u

    /** 两段腿的 IK，膝盖朝外（x 更大的那一侧）。结果在 kneeA */
    private fun solveOut(hx0: Float, hy0: Float, fx0: Float, fy0: Float, l1: Float, l2: Float) {
        var dx = fx0 - hx0; var dy = fy0 - hy0
        var d = hypot(dx, dy)
        val maxD = (l1 + l2) * 0.995f
        if (d > maxD) { dx *= maxD / d; dy *= maxD / d; d = maxD }
        if (d < 0.001f) d = 0.001f
        val aa = (l1 * l1 - l2 * l2 + d * d) / (2f * d)
        val h = sqrt(max(0f, l1 * l1 - aa * aa))
        val ux = dx / d; val uy = dy / d
        val k1x = hx0 + ux * aa - uy * h; val k1y = hy0 + uy * aa + ux * h
        val k2x = hx0 + ux * aa + uy * h; val k2y = hy0 + uy * aa - ux * h
        if (k1x >= k2x) { kneeA[0] = k1x; kneeA[1] = k1y } else { kneeA[0] = k2x; kneeA[1] = k2y }
    }

    private fun drawHead(c: Canvas, a: Int, u: Float) {
        val headAng = ga[0] + headTurn
        c.save()
        val hs = u * (1f + 0.12f * headLift)
        c.translate(gx[1], gy[1]); c.rotate(deg(headAng) + 90f); c.scale(hs, hs)
        c.drawPath(headPath, fill(mixC(base, 0xFFFFFFFF.toInt(), 0.08f), a))
        strokeP.color = withAlpha(0x44000000, a); strokeP.strokeWidth = 1f
        c.drawPath(headPath, strokeP)
        rf.set(-3f, -12f, 1f, -5f); c.drawOval(rf, fill(0xFFFFFFFF.toInt(), (a * 0.14f).toInt()))     // 头顶高光
        // 头上的斑纹
        strokeP.color = withAlpha(if (kind == 0 || kind == 1) spotC else bandC, (a * 0.6f).toInt()); strokeP.strokeWidth = 1.3f
        c.drawLine(0f, -12f, 0f, 2f, strokeP)
        c.drawLine(-4f, -4f, 0f, -1f, strokeP); c.drawLine(4f, -4f, 0f, -1f, strokeP)
        // 张嘴：粉色口腔
        if (mouth > 0.05f) {
            tmp.rewind()
            tmp.moveTo(0f, -13.5f); tmp.lineTo(6.5f * mouth, -4f); tmp.lineTo(0f, -1.5f); tmp.lineTo(-6.5f * mouth, -4f); tmp.close()
            c.drawPath(tmp, fill(0xFFD86A78.toInt(), a))
        } else {
            strokeP.color = withAlpha(0xFF3A2A20.toInt(), (a * 0.7f).toInt()); strokeP.strokeWidth = 0.9f      // 嘴线
            tmp.rewind(); tmp.moveTo(0f, -13f); tmp.quadTo(5f, -8f, 7.5f, 1f); c.drawPath(tmp, strokeP)
            tmp.rewind(); tmp.moveTo(0f, -13f); tmp.quadTo(-5f, -8f, -7.5f, 1f); c.drawPath(tmp, strokeP)
        }
        // 舌头：舔眼睛
        if (tongue > 0.03f) {
            strokeP.color = withAlpha(0xFFE07888.toInt(), a); strokeP.strokeWidth = 3f
            tmp.rewind()
            tmp.moveTo(0f, -12.5f)
            tmp.quadTo(tongueSide * 5f * tongue, -11f, tongueSide * (6.2f * tongue), -4.5f * tongue - 3f * (1f - tongue))
            c.drawPath(tmp, strokeP)
        }
        // 眼睛：凸出的大眼睛 + 竖直瞳孔
        val blink = hasLids && blinkT < 0f && blinkT > -0.14f
        for (s in floatArrayOf(-1f, 1f)) {
            c.drawCircle(s * 6.3f, -4.5f, 4.4f, fill(mixC(base, 0xFF000000.toInt(), 0.25f), a))          // 眼眶
            if (blink) {
                strokeP.color = withAlpha(0xFF2A1F18.toInt(), a); strokeP.strokeWidth = 1.2f
                c.drawLine(s * 6.3f - 3f, -4.5f, s * 6.3f + 3f, -4.5f, strokeP)
            } else {
                c.drawCircle(s * 6.3f, -4.5f, 3.4f, fill(irisC, a))
                rf.set(s * 6.3f - 0.7f, -4.5f - 3f, s * 6.3f + 0.7f, -4.5f + 3f)
                c.drawOval(rf, fill(0xFF0A0806.toInt(), a))                                                  // 竖直瞳孔
                c.drawCircle(s * 6.3f - 1f, -4.5f - 1.2f, 0.9f, fill(0xFFFFFFFF.toInt(), a))
            }
            c.drawCircle(s * 1.8f, -12f, 0.6f, fill(0xFF1A1210.toInt(), a))                                   // 鼻孔
        }
        c.restore()
    }

    /** 断掉的尾巴：在原地剧烈扭动，越来越慢，最后淡出 */
    private fun drawDetachedTail(c: Canvas, a: Int) {
        val u = unit()
        val life = (1f - dtT / 5f).coerceIn(0f, 1f)
        val fade = if (dtT > 5f) (6f - dtT).coerceIn(0f, 1f) else 1f
        val amp = 3.5f * dp * life
        val aa = (a * fade).toInt()
        tmp.rewind()
        for (j in 0 until dtN) {
            val lat = sin(clock * 18f - j * 0.9f) * amp * (j / max(1f, dtN - 1f) + 0.3f)
            val r = max(1f, 6f * (1f - j / 10f)) * u * 0.84f
            val cx = dtX[j] - sin(dtA[j]) * lat; val cy = dtY[j] + cos(dtA[j]) * lat
            val lx = cx - sin(dtA[j]) * r; val ly = cy + cos(dtA[j]) * r
            if (j == 0) tmp.moveTo(lx, ly) else tmp.lineTo(lx, ly)
        }
        for (j in dtN - 1 downTo 0) {
            val lat = sin(clock * 18f - j * 0.9f) * amp * (j / max(1f, dtN - 1f) + 0.3f)
            val r = max(1f, 6f * (1f - j / 10f)) * u * 0.84f
            tmp.lineTo(dtX[j] - sin(dtA[j]) * lat + sin(dtA[j]) * r, dtY[j] + cos(dtA[j]) * lat - cos(dtA[j]) * r)
        }
        tmp.close()
        c.save(); c.translate(1.2f * dp, 1.2f * dp); c.drawPath(tmp, fill(0x38000000, aa)); c.restore()
        c.drawPath(tmp, fill(base, aa))
        strokeP.color = withAlpha(bandC, (aa * 0.7f).toInt()); strokeP.strokeWidth = 1.6f * u
        c.drawPath(tmp, strokeP)
        if (dtN > 0) c.drawCircle(dtX[0], dtY[0], 1.3f * u * 2f, fill(0xFF8E2634.toInt(), (aa * 0.8f).toInt()))   // 断口
    }
}
