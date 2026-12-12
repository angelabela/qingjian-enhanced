package app.qingjian.inputmethod.keyboard

import android.graphics.*
import android.os.Build
import kotlin.math.*
import kotlin.random.Random

/**
 * 蚂蚁 + 蜈蚣 v2
 *
 * 本版新增：
 *   1. 蜈蚣有完整的尾部：身体越往后越窄，末节带尾尖，末对长腿沿身体走过的轨迹拖在后面
 *   2. 从按键底部"钻出来 / 钻进去"：虫子从某个按键下面的缝里爬出来，露出的部分才可见，
 *      仍在按键下的部分被按键遮住，像从石头或土里钻出来；洞口有暗影，并溅起泥土碎屑；
 *      按键会被顶起一点（keyLift，可选接入），显得按键是立体的
 *   3. 蜈蚣抓到蚂蚁有概率吃掉（eatChance）：蚂蚁被叼在毒颚里挣扎，鲜血喷溅，地上留下血迹，
 *      腿一条条消失、身体缩小；手指按下蜈蚣受惊会松口，蚂蚁带伤逃走
 *   4. 蚂蚁被吃后自动恢复：antRecoverSec 秒后从按键底部重新钻出来
 *   5. 也可以从按键“背面”（远离打字者的上边缘）钻出来：先探出触角、头部张望一会儿，
 *      再慢慢爬出来，同时按键背面被顶起；backChance 控制背面钻出的占比，钻入时同理
 */
class CritterField(
    private val dp: Float,
    private val antCount: Int = 5
) {
    var enabled = true
    var centipedeOnly = false
    var antSource: CritterField? = null
    var active = true                    // false：淡出并全部离场
    val area = RectF()                   // 活动区域（键盘范围）
    var antSizeDp = 14f
    var centipedeLenDp = 74f
    var centipedeEnabled = true
        set(value) {
            field = value
            if (!value && cState != C_WAIT && cState != C_BURROW && cState != C_LEAVE) {
                pickCHole(hx)
                cState = C_LEAVE
                cTimer = 0f
            }
        }
    var maxCrumbs = 2
    var eatChance = 0.35f                // 蜈蚣抓到蚂蚁后吃掉的概率，0 = 永远抓不到
    var bloodEnabled = true              // 鲜血喷溅；false 则只吃不流血
    var backChance = 0.5f                // 从按键背面（上边缘）钻出/钻入的概率，0 = 只走底部，1 = 只走背面
    var antRecoverSec = 12f              // 蚂蚁被吃后多久重新钻出来
    var alphaMul = 1f

    private companion object {
        const val PI_F = 3.1415927f
        const val TWO_PI = 6.2831855f
        const val HALF_PI = 1.5707964f
        // 蚂蚁状态
        const val A_WAIT = 0; const val A_EMERGE = 1; const val A_WALK = 2; const val A_PAUSE = 3
        const val A_SEEK = 4; const val A_CARRY = 5; const val A_MEET = 6; const val A_FLEE = 7
        const val A_RIDE = 8; const val A_LEAVE = 9; const val A_BURROW = 10; const val A_EATEN = 11
        // 蜈蚣状态
        const val C_WAIT = 0; const val C_ENTER = 1; const val C_CRAWL = 2; const val C_PAUSE = 3
        const val C_HUNT = 4; const val C_STRIKE = 5; const val C_SCARED = 6; const val C_LEAVE = 7
        const val C_BURROW = 8; const val C_EAT = 9

        const val N_SEG = 18
        const val N_TAIL = 4                    // 末对长腿沿轨迹延伸出的虚拟节数
        const val N_TOT = N_SEG + N_TAIL
        const val SEG_U = 14f
        const val TRAIL_N = 256
        const val TRAIL_STEP_DP = 1.6f
        const val ANT_S = 14f
        const val ANT_BETA = 0.62f
        const val C_S = 9f
        const val C_BETA = 0.55f
        const val CR = 3
        const val P_N = 48                      // 粒子池（泥土、血滴）
        const val S_N = 8                       // 血迹数量
    }

    // ───────── 公共状态 ─────────
    private var keys: List<RectF> = emptyList()
    private var holeKeys = IntArray(0)          // 下方还有按键的键：蚂蚁可从其底部进出
    private var holeKeysB = IntArray(0)         // 蜈蚣可从其背面（上边缘）进出的键
    private var backKeys = IntArray(0)          // 蚂蚁可从其背面进出的键
    private var stripBottom = FloatArray(0)
    private var holeKeysC = IntArray(0)         // 上方按键列足够长的键：蜈蚣可从其底部进出
    private var stripTop = FloatArray(0)
    private var lift = FloatArray(0)
    private var liftT = FloatArray(0)
    private var liftBack = BooleanArray(0)
    private var clock = 0f
    private var mix = 0f
    private var lastTouch = -10f
    private var inited = false
    private var parked = false

    // ───────── 蚂蚁 ─────────
    private val aX = FloatArray(antCount);      private val aY = FloatArray(antCount)
    private val aAng = FloatArray(antCount);    private val aSpd = FloatArray(antCount)
    private val aWant = FloatArray(antCount);   private val aTurn = FloatArray(antCount)
    private val aGait = FloatArray(antCount);   private val aRest = FloatArray(antCount)
    private val aYaw = FloatArray(antCount);    private val aElev = FloatArray(antCount)
    private val aGroom = FloatArray(antCount);  private val aTimer = FloatArray(antCount)
    private val aDur = FloatArray(antCount);    private val aAge = FloatArray(antCount)
    private val aLife = FloatArray(antCount);   private val aCd = FloatArray(antCount)
    private val aScale = FloatArray(antCount);  private val aSeed = FloatArray(antCount)
    private val aFleeAng = FloatArray(antCount); private val aRideF = FloatArray(antCount)
    private val aRideLat = FloatArray(antCount); private val aEat = FloatArray(antCount)
    private val aHoleX = FloatArray(antCount);  private val aHoleY = FloatArray(antCount)
    private val aHoleAng = FloatArray(antCount); private val aHoleA = FloatArray(antCount)
    private val aEmitT = FloatArray(antCount)
    private val aPeek = FloatArray(antCount)
    private val aHoleBack = BooleanArray(antCount)
    private val aHole = Array(antCount) { RectF() }
    private val aClip = BooleanArray(antCount)
    private val aState = IntArray(antCount)
    private val aPartner = IntArray(antCount) { -1 }     // -1 无，-2 表示蜈蚣
    private val aCrumb = IntArray(antCount) { -1 }
    private val aTarget = IntArray(antCount) { -1 }
    private val aHoleKey = IntArray(antCount) { -1 }
    private val aVar = IntArray(antCount)
    private val aKind = IntArray(antCount)               // 驻足类型：0 梳理触角，1 环顾

    // ───────── 蜈蚣 ─────────
    private val segX = FloatArray(N_TOT); private val segY = FloatArray(N_TOT)
    private val segA = FloatArray(N_TOT); private val segE = FloatArray(N_SEG)
    private val tx = FloatArray(TRAIL_N); private val ty = FloatArray(TRAIL_N)
    private var tNew = 0
    private var tLastX = 0f
    private var tLastY = 0f
    private var hx = 0f
    private var hy = 0f
    private var cState = C_WAIT
    private var cTimer = 0f
    private var cDur = 2.5f
    private var cAge = 0f
    private var cLife = 30f
    private var cCd = 0f
    private var cAng = HALF_PI
    private var cSpd = 0f
    private var cWant = 0f
    private var cGait = 0f
    private var cRest = 1f
    private var cTurn = 0f
    // 头部靠近后半段身体时短暂脱离，避免头尾闭环后持续绕圈。
    private var cLoopEscape = 0f
    private var cLoopEscapeAng = 0f
    // 额外检测持续绕圈：累计转角 + 固定观察窗内位移，避免只靠头部碰到身体才逃逸。
    private var cLoopWatchTime = 0f
    private var cLoopTurn = 0f
    private var cLoopStartX = 0f
    private var cLoopStartY = 0f
    private var cLoopPrevAng = 0f
    private var cLoopCooldown = 0f
    private var cYaw = 0f
    private var cJaw = 0f
    private var cTarget = -1
    private var cVictim = -1
    private var cEatDur = 2.4f
    private var cEmitT = 0f
    private var cScaredAng = 0f
    private val cHole = RectF()
    private var cHoleX = 0f
    private var cHoleY = 0f
    private var cHoleAng = HALF_PI
    private var cHoleKey = -1
    private var cHoleBack = false
    private var cHoleA = 0f
    private var cClip = false

    // ───────── 食物渣 ─────────
    private val crX = FloatArray(CR);  private val crY = FloatArray(CR)
    private val crRot = FloatArray(CR); private val crFade = FloatArray(CR)
    private val crTimer = FloatArray(CR)
    private val crAlive = BooleanArray(CR)
    private val crCarrier = IntArray(CR) { -1 }

    // ───────── 粒子（泥土 / 血滴）与血迹 ─────────
    private val pX = FloatArray(P_N);    private val pY = FloatArray(P_N)
    private val pVx = FloatArray(P_N);   private val pVy = FloatArray(P_N)
    private val pLife = FloatArray(P_N); private val pDecay = FloatArray(P_N)
    private val pSize = FloatArray(P_N)
    private val pKind = IntArray(P_N)
    private val pCol = IntArray(P_N)
    private var pCur = 0
    private val sX = FloatArray(S_N);    private val sY = FloatArray(S_N)
    private val sRot = FloatArray(S_N);  private val sSize = FloatArray(S_N)
    private val sAge = FloatArray(S_N);  private val sSeed = FloatArray(S_N)
    private var sCur = 0
    private val soilCols = intArrayOf(0xFF5A4030.toInt(), 0xFF7A5A40.toInt(), 0xFF3F2C20.toInt())
    private val bloodCols = intArrayOf(0xFFB3121A.toInt(), 0xFF7A0C12.toInt())
    private val bloodFx = BloodFx(dp)

    // ───────── 绘制资源 ─────────
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val rf = RectF()
    private val path = Path()
    private val legBuf = FloatArray(4)

    private val antBody = intArrayOf(0xFF1C1612.toInt(), 0xFF7C2F15.toInt(), 0xFF3B2416.toInt())
    private val antHi = intArrayOf(0xFF6A584A.toInt(), 0xFFC4623A.toInt(), 0xFF8A6648.toInt())
    private val antLeg = intArrayOf(0xFF2A211B.toInt(), 0xFF6A2610.toInt(), 0xFF4A3322.toInt())
    private val hipY = floatArrayOf(-9f, 0f, 9f)
    private val restX = floatArrayOf(26f, 31f, 25f)
    private val restY = floatArrayOf(-24f, 4f, 30f)
    private val kneeKd = floatArrayOf(-1f, 0.5f, 1f)

    private val plateCol = IntArray(N_SEG)
    private val plateEdge = IntArray(N_SEG)
    private val headCol = 0xFFA94A22.toInt()
    private val centiLeg = 0xFFD9A441.toInt()
    private val centiClaw = 0xFF3A0F08.toInt()

    private val crumbPath = Path().apply {
        val r = floatArrayOf(1f, 0.82f, 0.95f, 0.78f, 0.9f, 0.84f, 0.97f)
        for (j in r.indices) {
            val ang = j * TWO_PI / r.size
            val px = cos(ang) * r[j]; val py = sin(ang) * r[j]
            if (j == 0) moveTo(px, py) else lineTo(px, py)
        }
        close()
    }

    init {
        for (k in 0 until N_SEG) {
            val t = k / (N_SEG - 1f)
            var col = lerpColor(0xFFB5532A.toInt(), 0xFF6B3018.toInt(), t)
            if (k % 2 == 0) col = lerpColor(col, 0xFF000000.toInt(), 0.12f)
            plateCol[k] = col
            plateEdge[k] = lerpColor(col, 0xFF000000.toInt(), 0.55f)
        }
        park()
    }

    // ───────── 工具 ─────────
    private fun deg(r: Float) = r * 57.29578f
    private fun rnd(a: Float, b: Float) = a + Random.nextFloat() * (b - a)
    private fun antU(i: Int) = antSizeDp * dp * aScale[i] / 100f
    // 每吃掉一只蚂蚁就增长；限制最大体型，避免身体超出键盘活动区域。
    // cGrowth 是当前绘制体型，cGrowthTarget 是进食后要达到的体型；两者分离以便平滑成长。
    private var cGrowth = 1f
    private var cGrowthTarget = 1f
    private fun cenU() = centipedeLenDp * dp * cGrowth / (N_SEG * SEG_U)
    private fun randomAntScale(): Float {
        val r = Random.nextFloat()
        return when {
            r < 0.22f -> rnd(0.68f, 0.84f)   // 小蚂蚁
            r < 0.78f -> rnd(0.88f, 1.12f)   // 中等蚂蚁
            else -> rnd(1.18f, 1.42f)        // 大蚂蚁
        }
    }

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

    private fun withAlpha(color: Int, a: Int): Int {
        val al = ((color ushr 24) * a) / 255
        return (al shl 24) or (color and 0x00FFFFFF)
    }

    private fun fill(color: Int, a: Int): Paint {
        fillP.style = Paint.Style.FILL
        fillP.color = withAlpha(color, a)
        return fillP
    }

    private fun lerpColor(x: Int, y: Int, t: Float): Int {
        fun ch(p: Int, q: Int) = (p + (q - p) * t).toInt()
        return Color.argb(ch(Color.alpha(x), Color.alpha(y)), ch(Color.red(x), Color.red(y)),
            ch(Color.green(x), Color.green(y)), ch(Color.blue(x), Color.blue(y)))
    }

    private fun onKeyAt(px: Float, py: Float): Boolean {
        for (r in keys) if (r.contains(px, py)) return true
        return false
    }

    private fun edgeAngle(x: Float, y: Float, m: Float): Float =
        if (x < area.left + m || x > area.right - m || y < area.top + m || y > area.bottom - m)
            atan2(area.centerY() - y, area.centerX() - x) else Float.NaN

    @Suppress("DEPRECATION")
    private fun clipOut(c: Canvas, r: RectF) {
        if (Build.VERSION.SDK_INT >= 26) c.clipOutRect(r) else c.clipRect(r, Region.Op.DIFFERENCE)
    }

    private fun solveLeg(hx0: Float, hy0: Float, fx0: Float, fy0: Float, l1: Float, l2: Float, bend: Float) {
        var dx = fx0 - hx0
        var dy = fy0 - hy0
        var d = hypot(dx, dy)
        val maxD = (l1 + l2) * 0.995f
        if (d > maxD) { dx *= maxD / d; dy *= maxD / d; d = maxD }
        if (d < 0.001f) d = 0.001f
        val aa = (l1 * l1 - l2 * l2 + d * d) / (2f * d)
        val h = sqrt(max(0f, l1 * l1 - aa * aa))
        val ux = dx / d; val uy = dy / d
        legBuf[0] = hx0 + ux * aa - uy * h * bend
        legBuf[1] = hy0 + uy * aa + ux * h * bend
        legBuf[2] = hx0 + dx
        legBuf[3] = hy0 + dy
    }

    // ───────── 对外接口 ─────────

    /** 键盘布局变化后调用：识别哪些按键下面可以钻出/钻进虫子 */
    fun setKeys(list: List<RectF>) {
        keys = list
        val n = list.size
        lift = FloatArray(n); liftT = FloatArray(n); stripTop = FloatArray(n)
        liftBack = BooleanArray(n); stripBottom = FloatArray(n)
        val gapMax = 28f * dp
        val ants = ArrayList<Int>()
        val cent = ArrayList<Int>()
        val backAll = ArrayList<Int>()
        val centB = ArrayList<Int>()
        for (i in 0 until n) {
            val r = list[i]
            var below = false
            for (j in 0 until n) {
                if (j == i) continue
                val q = list[j]
                val ov = min(r.right, q.right) - max(r.left, q.left)
                if (q.top >= r.bottom - 2f * dp && q.top - r.bottom < gapMax && ov > 0.3f * r.width()) {
                    below = true; break
                }
            }
            var top = r.top                                   // 同一列向上延伸，得到蜈蚣能藏身的范围
            var changed = true
            while (changed) {
                changed = false
                for (j in 0 until n) {
                    val q = list[j]
                    val ov = min(r.right, q.right) - max(r.left, q.left)
                    if (q.bottom <= top + 2f * dp && top - q.bottom < gapMax && ov > 0.3f * r.width() &&
                        q.top < top - 1f) { top = q.top; changed = true }
                }
            }
            stripTop[i] = top
            var bot = r.bottom                                // 同一列向下延伸，供蜈蚣从背面钻出时藏身
            changed = true
            while (changed) {
                changed = false
                for (j in 0 until n) {
                    val q = list[j]
                    val ov = min(r.right, q.right) - max(r.left, q.left)
                    if (q.top >= bot - 2f * dp && q.top - bot < gapMax && ov > 0.3f * r.width() &&
                        q.bottom > bot + 1f) { bot = q.bottom; changed = true }
                }
            }
            stripBottom[i] = bot
            if (below) {
                ants += i
                if (r.bottom - top >= centipedeLenDp * dp * 1.25f) cent += i
            }
            if (r.top >= 20f * dp) {                           // 背面（上边缘）外面要有空间
                backAll += i
                if (bot - r.top >= centipedeLenDp * dp * 1.25f) centB += i
            }
        }
        holeKeys = ants.toIntArray()
        holeKeysC = cent.toIntArray()
        backKeys = backAll.toIntArray()
        holeKeysB = centB.toIntArray()
    }

    /** 第 i 个按键被虫子顶起的程度 0..1。可选：画键时 translate(0, -lift * 1.8f * dp) */
    fun keyLift(i: Int): Float = if (i in lift.indices) lift[i] else 0f

    /** 带方向的顶起量：正 = 底部被顶起（虫子从底部钻出），负 = 背面（上边缘）被顶起 */
    fun keyTilt(i: Int): Float =
        if (i in lift.indices) lift[i] * (if (liftBack[i]) -1f else 1f) else 0f

    /** 兼容 KeyboardView 的按键绘制接口：返回按键上抬的像素量。 */
    fun keyLiftFor(bounds: RectF): Float {
        val i = keys.indexOfFirst { it == bounds }
        return if (i >= 0) keyLift(i) * 2f * dp else 0f
    }

    /** 正值表示底部翘起，负值表示背面（上边缘）翘起。 */
    fun keyTiltFor(bounds: RectF): Float {
        val i = keys.indexOfFirst { it == bounds }
        return if (i >= 0) keyTilt(i) else 0f
    }

    /** 手指按下：附近蚂蚁疾跑，蜈蚣窜逃；正在被吃的蚂蚁获救 */
    fun onDown(px: Float, py: Float) {
        lastTouch = clock
        if (!centipedeOnly) for (i in 0 until antCount) {
            val st = aState[i]
            if (st == A_WAIT || st == A_EMERGE || st == A_BURROW || st == A_LEAVE || st == A_EATEN) continue
            if (hypot(aX[i] - px, aY[i] - py) < 70f * dp) {
                if (st == A_RIDE) hopOff(i)
                flee(i, px, py)
                aDur[i] = rnd(1.6f, 2.6f)
            }
        }
        if (cState != C_WAIT && cState != C_LEAVE && cState != C_BURROW && cState != C_ENTER) {
            for (k in 0 until N_SEG) {
                if (hypot(segX[k] - px, segY[k] - py) < 80f * dp) {
                    if (cState == C_EAT) releaseVictim(px, py)
                    cState = C_SCARED; cTimer = 0f
                    cScaredAng = atan2(hy - py, hx - px)
                    break
                }
            }
        }
    }

    fun release() { enabled = false }

    // ───────── 复位 / 出生 / 洞口 ─────────
    private fun park() {
        for (i in 0 until antCount) {
            aState[i] = A_WAIT; aTimer[i] = 0f; aDur[i] = 0.6f + i * 1.6f
            aCrumb[i] = -1; aPartner[i] = -1; aTarget[i] = -1
            aSeed[i] = Random.nextFloat() * TWO_PI
            aScale[i] = randomAntScale()
            aVar[i] = Random.nextInt(3)
            aClip[i] = false; aHoleA[i] = 0f; aEat[i] = 0f
        }
        for (k in 0 until CR) { crAlive[k] = false; crCarrier[k] = -1; crTimer[k] = 3f + 4f * k }
        for (k in 0 until P_N) pLife[k] = 0f
        for (k in 0 until S_N) sAge[k] = 99f
        bloodFx.clear()
        cGrowth = 1f
        cGrowthTarget = 1f
        cState = C_WAIT; cTimer = 0f; cDur = 2.5f; cClip = false; cHoleA = 0f; cVictim = -1
        cLoopEscape = 0f; cLoopEscapeAng = 0f
    }

    /** 选一个按键边缘作洞口：返回 key*2 + (1=背面/上边缘，0=底部/下边缘)；没有可用按键返回 -1 */
    private fun chooseEdge(bottomList: IntArray, backList: IntArray, nearX: Float, nearY: Float): Int {
        if (bottomList.isEmpty() && backList.isEmpty()) return -1
        if (nearX.isNaN()) {                                     // 出生：随机选边
            val back = backList.isNotEmpty() && (bottomList.isEmpty() || Random.nextFloat() < backChance)
            return if (back) backList[Random.nextInt(backList.size)] * 2 + 1
                   else bottomList[Random.nextInt(bottomList.size)] * 2
        }
        var best = -1                                            // 离场：选离自己最近的边
        var bd = Float.MAX_VALUE
        for (k in bottomList) {
            val r = keys[k]
            val d = hypot(r.centerX() - nearX, r.bottom + 12f * dp - nearY)
            if (d < bd) { bd = d; best = k * 2 }
        }
        for (k in backList) {
            val r = keys[k]
            val d = hypot(r.centerX() - nearX, r.top - 12f * dp - nearY)
            if (d < bd) { bd = d; best = k * 2 + 1 }
        }
        return best
    }

    private fun pickHole(i: Int, nearX: Float) {
        val code = chooseEdge(holeKeys, backKeys, nearX, aY[i])
        if (code >= 0) {
            val idx = code shr 1
            val back = (code and 1) == 1
            val r = keys[idx]
            aHole[i].set(r)
            aHoleX[i] = r.left + r.width() * rnd(0.22f, 0.78f)
            aHoleY[i] = if (back) r.top else r.bottom
            aHoleAng[i] = if (back) -HALF_PI else HALF_PI        // 背面向上钻出，底部向下钻出
            aHoleKey[i] = idx
            aHoleBack[i] = back
        } else {                                                 // 没有按键信息：退回到键盘底部进出
            aHole[i].set(area.left - 50f * dp, area.bottom, area.right + 50f * dp, area.bottom + 400f * dp)
            aHoleX[i] = rnd(area.left + 0.08f * area.width(), area.right - 0.08f * area.width())
            aHoleY[i] = area.bottom
            aHoleAng[i] = -HALF_PI
            aHoleKey[i] = -1
            aHoleBack[i] = false
        }
    }

    private fun pickCHole(nearX: Float) {
        val code = chooseEdge(holeKeysC, holeKeysB, nearX, hy)
        if (code >= 0) {
            val idx = code shr 1
            val back = (code and 1) == 1
            val r = keys[idx]
            if (back) cHole.set(r.left - 2f * dp, r.top, r.right + 2f * dp, stripBottom[idx])
            else cHole.set(r.left - 2f * dp, stripTop[idx], r.right + 2f * dp, r.bottom)
            cHoleX = r.left + r.width() * rnd(0.35f, 0.65f)
            cHoleY = if (back) r.top else r.bottom
            cHoleAng = if (back) -HALF_PI else HALF_PI
            cHoleKey = idx
            cHoleBack = back
        } else {
            cHole.set(area.left - 50f * dp, area.bottom, area.right + 50f * dp, area.bottom + 600f * dp)
            cHoleX = rnd(area.left + 0.2f * area.width(), area.right - 0.2f * area.width())
            cHoleY = area.bottom
            cHoleAng = -HALF_PI
            cHoleKey = -1
            cHoleBack = false
        }
    }

    private fun spawnAnt(i: Int) {
        aScale[i] = randomAntScale()
        aVar[i] = Random.nextInt(3)
        pickHole(i, Float.NaN)
        val u = antU(i)
        val dx = cos(aHoleAng[i]); val dy = sin(aHoleAng[i])
        aX[i] = aHoleX[i] - dx * (46f * u + 2f * dp)           // 刚好整只藏在按键底下
        aY[i] = aHoleY[i] - dy * (46f * u + 2f * dp)
        aAng[i] = aHoleAng[i]
        aSpd[i] = 0f; aTurn[i] = 0f; aYaw[i] = 0f; aElev[i] = 0f; aGroom[i] = 0f
        aGait[i] = Random.nextFloat(); aRest[i] = 0f; aEat[i] = 0f
        aState[i] = A_EMERGE; aTimer[i] = 0f; aAge[i] = 0f; aClip[i] = true; aEmitT[i] = 0f
        aPeek[i] = rnd(0.6f, 1.1f)
        aLife[i] = rnd(22f, 45f); aCd[i] = 2f
        aPartner[i] = -1; aCrumb[i] = -1; aTarget[i] = -1
        emit(aHoleX[i], aHoleY[i], 8, 0, aHoleAng[i], 1.8f, 60f * dp)   // 钻出时溅起泥土
    }

    private fun spawnCentipede() {
        pickCHole(Float.NaN)
        val u = cenU()
        val dx = cos(cHoleAng); val dy = sin(cHoleAng)
        hx = cHoleX - dx * (25f * u + 2f * dp)
        hy = cHoleY - dy * (25f * u + 2f * dp)
        cAng = cHoleAng
        val ds = TRAIL_STEP_DP * dp
        for (j in 0 until TRAIL_N) {                           // 预填轨迹：整条身体先藏在按键下面
            val idx = TRAIL_N - 1 - j
            tx[idx] = hx - dx * j * ds
            ty[idx] = hy - dy * j * ds
        }
        tNew = TRAIL_N - 1; tLastX = hx; tLastY = hy
        cSpd = 0f; cJaw = 0f; cTurn = 0f; cYaw = 0f; cRest = 1f
        cLoopEscape = 0f; cLoopEscapeAng = 0f
        cLoopWatchTime = 0f; cLoopTurn = 0f; cLoopStartX = hx; cLoopStartY = hy
        cLoopPrevAng = cAng; cLoopCooldown = 0f
        cLoopWatchTime = 0f; cLoopTurn = 0f; cLoopStartX = hx; cLoopStartY = hy
        cLoopPrevAng = cAng; cLoopCooldown = 0f
        cState = C_ENTER; cTimer = 0f; cAge = 0f; cLife = rnd(26f, 42f); cCd = 3f
        cTarget = -1; cVictim = -1; cClip = true; cEmitT = 0f
        layoutBody()
        emit(cHoleX, cHoleY, 12, 0, cHoleAng, 2f, 70f * dp)
    }

    private fun spawnCrumb(k: Int) {
        crX[k] = rnd(area.left + 24f * dp, area.right - 24f * dp)
        crY[k] = rnd(area.top + 20f * dp, area.bottom - 40f * dp)
        crRot[k] = rnd(0f, 360f)
        crFade[k] = 0f
        crCarrier[k] = -1
        crAlive[k] = true
    }

    // ───────── 粒子与血迹 ─────────
    private fun emit(x: Float, y: Float, n: Int, kind: Int, ang: Float, spread: Float, speed: Float) {
        if (kind == 1) {
            bloodFx.enabled = bloodEnabled
            bloodFx.splash(x, y, n, ang, spread, speed)
            return
        }
        repeat(n) {
            val i = pCur
            pCur = (pCur + 1) % P_N
            val a = ang + (Random.nextFloat() - 0.5f) * spread
            val sp = speed * rnd(0.4f, 1f)
            pX[i] = x; pY[i] = y
            pVx[i] = cos(a) * sp; pVy[i] = sin(a) * sp
            pLife[i] = 1f; pDecay[i] = 1f / rnd(0.5f, 1.1f)
            pKind[i] = 0
            pSize[i] = rnd(0.7f, 1.5f) * dp
            pCol[i] = soilCols[Random.nextInt(3)]
        }
    }

    private fun addStain(x: Float, y: Float, size: Float) {
        bloodFx.enabled = bloodEnabled
        bloodFx.stain(x, y, size)
    }

    // ───────── 蚂蚁行为 ─────────
    private fun startPause(i: Int) {
        aState[i] = A_PAUSE; aTimer[i] = 0f
        aDur[i] = rnd(1.4f, 3.4f)
        aKind[i] = if (Random.nextFloat() < 0.55f) 0 else 1
    }

    private fun startLeave(i: Int) {
        pickHole(i, aX[i])
        aState[i] = A_LEAVE; aTimer[i] = 0f
    }

    private fun flee(i: Int, fx: Float, fy: Float) {
        if (aCrumb[i] >= 0) dropCrumb(i)
        aState[i] = A_FLEE; aTimer[i] = 0f; aDur[i] = rnd(1.2f, 2.2f)
        aFleeAng[i] = atan2(aY[i] - fy, aX[i] - fx) + rnd(-0.4f, 0.4f)
        aPartner[i] = -1
    }

    private fun dropCrumb(i: Int) {
        val c = aCrumb[i]
        if (c >= 0) crCarrier[c] = -1
        aCrumb[i] = -1
    }

    private fun nearestCrumb(x: Float, y: Float, r: Float): Int {
        var best = -1
        var bd = r
        for (c in 0 until CR) {
            if (!crAlive[c] || crCarrier[c] >= 0 || crFade[c] < 0.6f) continue
            val d = hypot(crX[c] - x, crY[c] - y)
            if (d < bd) { bd = d; best = c }
        }
        return best
    }

    private fun startMeet(i: Int, j: Int) {
        val dur = rnd(1.2f, 2.4f)
        aState[i] = A_MEET; aState[j] = A_MEET
        aPartner[i] = j; aPartner[j] = i
        aTimer[i] = 0f; aTimer[j] = 0f
        aDur[i] = dur; aDur[j] = dur
    }

    private fun endMeet(i: Int) {
        val p = aPartner[i]
        aPartner[i] = -1
        if (p == -2) { flee(i, segX[0], segY[0]); return }
        aState[i] = A_WALK; aTimer[i] = 0f; aCd[i] = 6f
        aAng[i] += (if (Random.nextFloat() < 0.5f) 1f else -1f) * rnd(0.5f, 1.0f)
    }

    private fun rideStart(i: Int, k: Int) {
        if (aCrumb[i] >= 0) dropCrumb(i)
        aState[i] = A_RIDE; aTimer[i] = 0f; aDur[i] = rnd(3f, 6f)
        aRideF[i] = k.toFloat(); aRideLat[i] = rnd(-3f, 3f) * dp
        aPartner[i] = -1
    }

    private fun hopOff(i: Int) {
        val side = if (Random.nextFloat() < 0.5f) 1f else -1f
        aFleeAng[i] = aAng[i] + side * HALF_PI + rnd(-0.3f, 0.3f)
        aX[i] += cos(aFleeAng[i]) * 6f * dp
        aY[i] += sin(aFleeAng[i]) * 6f * dp
        aState[i] = A_FLEE; aTimer[i] = 0f; aDur[i] = rnd(0.8f, 1.4f)
        aCd[i] = 8f
        aSpd[i] = 40f * dp
    }

    private fun wanderAnt(i: Int, dt: Float) {
        aTurn[i] += ((Random.nextFloat() - 0.5f) * 14f - aTurn[i] * 2.2f) * dt
        aAng[i] += aTurn[i] * dt
        val e = edgeAngle(aX[i], aY[i], 16f * dp)
        if (!e.isNaN()) aAng[i] = turnToward(aAng[i], e, 2.6f, dt)
    }

    /** 走向洞口外侧 12dp 处，到达后返回 true */
    private fun approachHole(i: Int, dt: Float): Boolean {
        val ax = aHoleX[i] + cos(aHoleAng[i]) * 12f * dp
        val ay = aHoleY[i] + sin(aHoleAng[i]) * 12f * dp
        val dx = ax - aX[i]; val dy = ay - aY[i]
        aAng[i] = turnToward(aAng[i], atan2(dy, dx), 3.5f, dt)
        return hypot(dx, dy) < 6f * dp
    }

    private fun rideAnt(i: Int, dt: Float) {
        if (cState == C_WAIT) { hopOff(i); return }
        aRideF[i] = (aRideF[i] + (Random.nextFloat() - 0.45f) * 4f * dt)
            .coerceIn(2f, (N_SEG - 3).toFloat())
        val k0 = aRideF[i].toInt()
        val k1 = min(k0 + 1, N_SEG - 1)
        val f = aRideF[i] - k0
        val sx = segX[k0] + (segX[k1] - segX[k0]) * f
        val sy = segY[k0] + (segY[k1] - segY[k0]) * f
        val sa = segA[k0]
        aX[i] = sx - sin(sa) * aRideLat[i]
        aY[i] = sy + cos(sa) * aRideLat[i]
        aAng[i] = sa + 0.1f * sin(clock * 2f + aSeed[i])
        aSpd[i] = 7f * dp
        aElev[i] = 1f
        if (aTimer[i] >= aDur[i]) hopOff(i)
    }

    private fun updateAnt(i: Int, dt: Float) {
        val st = aState[i]
        if (st == A_WAIT) {
            aTimer[i] += dt
            if (active && aTimer[i] >= aDur[i]) spawnAnt(i)
            return
        }
        if (st == A_EATEN) {                                   // 被叼住：位置由蜈蚣控制，这里只让腿乱蹬
            aSpd[i] = 28f * dp; aRest[i] = 0f; aGait[i] += 9f * dt
            return
        }
        aTimer[i] += dt
        aAge[i] += dt
        aCd[i] = max(0f, aCd[i] - dt)
        val a0 = aAng[i]
        val u = antU(i)
        aWant[i] = 0f

        when (st) {
            A_EMERGE -> {
                val peeking = aTimer[i] < aPeek[i]                 // 先探出触角、头部张望一会儿
                aWant[i] = if (peeking) 7f * dp else 20f * dp
                aAng[i] = turnToward(aAng[i], aHoleAng[i], 6f, dt)
                aEmitT[i] -= dt
                if (!peeking && aEmitT[i] <= 0f) { aEmitT[i] = 0.14f; emit(aHoleX[i], aHoleY[i], 2, 0, aHoleAng[i], 1.6f, 45f * dp) }
                val rx = aX[i] - cos(aAng[i]) * 54f * u
                val ry = aY[i] - sin(aAng[i]) * 54f * u
                if (!aHole[i].contains(rx, ry)) { aState[i] = A_WALK; aTimer[i] = 0f; aClip[i] = false }
                else if (aTimer[i] > 5f) {
                    // 出生动画异常卡住时解除洞口裁剪，避免蚂蚁长期藏在按键下面。
                    aState[i] = A_WALK; aTimer[i] = 0f; aClip[i] = false
                }
            }
            A_WALK -> {
                aWant[i] = 38f * dp
                wanderAnt(i, dt)
                if (aAge[i] > aLife[i]) startLeave(i)
                else if (clock - lastTouch > 1.2f) {
                    if (Random.nextFloat() < 0.16f * dt) startPause(i)
                    else if (aCd[i] <= 0f && Random.nextFloat() < 0.8f * dt) {
                        val c = nearestCrumb(aX[i], aY[i], 130f * dp)
                        if (c >= 0) { aTarget[i] = c; aState[i] = A_SEEK; aTimer[i] = 0f }
                    }
                }
            }
            A_PAUSE -> {
                if (aKind[i] == 1) aAng[i] += 0.5f * sin(clock * 3f + aSeed[i]) * dt
                if (aTimer[i] >= aDur[i]) { aState[i] = A_WALK; aTimer[i] = 0f }
            }
            A_SEEK -> {
                val c = aTarget[i]
                if (c < 0 || !crAlive[c] || crCarrier[c] >= 0) {
                    aState[i] = A_WALK; aTimer[i] = 0f
                } else {
                    val dx = crX[c] - aX[i]; val dy = crY[c] - aY[i]
                    aAng[i] = turnToward(aAng[i], atan2(dy, dx), 5f, dt)
                    aWant[i] = 46f * dp
                    if (hypot(dx, dy) < 5f * dp) {
                        crCarrier[c] = i; aCrumb[i] = c
                        pickHole(i, aX[i])                         // 叼着食物走向最近的洞口
                        aState[i] = A_CARRY; aTimer[i] = 0f
                    }
                }
            }
            A_CARRY -> {
                aWant[i] = 30f * dp
                if (approachHole(i, dt)) { aState[i] = A_BURROW; aTimer[i] = 0f; aClip[i] = true }
            }
            A_LEAVE -> {
                aWant[i] = 40f * dp
                if (approachHole(i, dt)) {
                    aState[i] = A_BURROW; aTimer[i] = 0f; aClip[i] = true
                } else if (aTimer[i] > 8f) {
                    // 洞口寻路超时：不允许蚂蚁一直追着错误目标跑出键盘。
                    aState[i] = A_WALK; aTimer[i] = 0f; aClip[i] = false
                    aAng[i] = atan2(area.centerY() - aY[i], area.centerX() - aX[i])
                    aAge[i] = max(0f, aAge[i] - 8f)
                }
            }
            A_BURROW -> {
                aWant[i] = 20f * dp
                aAng[i] = turnToward(aAng[i], aHoleAng[i] + PI_F, 6f, dt)
                aEmitT[i] -= dt
                if (aEmitT[i] <= 0f) { aEmitT[i] = 0.14f; emit(aHoleX[i], aHoleY[i], 2, 0, aHoleAng[i], 1.6f, 45f * dp) }
                val rx = aX[i] - cos(aAng[i]) * 54f * u
                val ry = aY[i] - sin(aAng[i]) * 54f * u
                if (aHole[i].contains(rx, ry)) {                   // 整只钻进去了
                    val c = aCrumb[i]
                    if (c >= 0) { crAlive[c] = false; crCarrier[c] = -1; crTimer[c] = rnd(6f, 12f) }
                    aCrumb[i] = -1
                    aClip[i] = false
                    aState[i] = A_WAIT; aTimer[i] = 0f; aDur[i] = rnd(5f, 12f)
                } else if (aTimer[i] > 7f) {
                    // 钻入状态异常卡住时恢复到键盘内，避免一直被裁剪成“消失”。
                    aClip[i] = false
                    aX[i] = aX[i].coerceIn(area.left + 14f * dp, area.right - 14f * dp)
                    aY[i] = aY[i].coerceIn(area.top + 14f * dp, area.bottom - 14f * dp)
                    aAng[i] = atan2(area.centerY() - aY[i], area.centerX() - aX[i])
                    aState[i] = A_WALK; aTimer[i] = 0f
                    aAge[i] = max(0f, aAge[i] - 8f)
                }
            }
            A_MEET -> {
                val p = aPartner[i]
                var ok = aTimer[i] < aDur[i]
                if (p >= 0 && aState[p] != A_MEET) ok = false
                if (!ok) endMeet(i)
                else {
                    val px2 = if (p >= 0) aX[p] else segX[0]
                    val py2 = if (p >= 0) aY[p] else segY[0]
                    aAng[i] = turnToward(aAng[i], atan2(py2 - aY[i], px2 - aX[i]), 6f, dt)
                }
            }
            A_FLEE -> {
                aWant[i] = 95f * dp
                aAng[i] = turnToward(aAng[i], aFleeAng[i] + 0.35f * sin(clock * 9f + aSeed[i]), 9f, dt)
                val e = edgeAngle(aX[i], aY[i], 12f * dp)
                if (!e.isNaN()) aFleeAng[i] = e
                if (aTimer[i] >= aDur[i]) { aState[i] = A_WALK; aTimer[i] = 0f; aCd[i] = 4f }
            }
            A_RIDE -> rideAnt(i, dt)
        }

        if (aState[i] != A_RIDE && aState[i] != A_WAIT) {
            val elevT = if (onKeyAt(aX[i], aY[i])) 1f else 0f
            aElev[i] += (elevT - aElev[i]) * min(1f, 9f * dt)
            val slow = 1f - 0.4f * abs(elevT - aElev[i])
            val nerv = if (clock - lastTouch < 1.2f && aState[i] != A_PAUSE) 1.25f else 1f
            aSpd[i] += (aWant[i] * nerv * slow - aSpd[i]) * min(1f, 7f * dt)
            aX[i] += cos(aAng[i]) * aSpd[i] * dt
            aY[i] += sin(aAng[i]) * aSpd[i] * dt
        }

        val vUnits = aSpd[i] / u
        aGait[i] += min(6.5f, vUnits * ANT_BETA / (2f * ANT_S)) * dt
        aRest[i] += ((if (aSpd[i] < 3f * dp) 1f else 0f) - aRest[i]) * min(1f, 5f * dt)
        val yawRate = wrap(aAng[i] - a0) / max(dt, 0.001f)
        aYaw[i] += (yawRate * 0.12f - aYaw[i]) * min(1f, 8f * dt)
        val groomT = if (aState[i] == A_PAUSE && aKind[i] == 0) 1f else 0f
        aGroom[i] += (groomT - aGroom[i]) * min(1f, 8f * dt)
    }

    // ───────── 蜈蚣行为 ─────────
    private fun nearestAntTo(x: Float, y: Float, r: Float): Int {
        val ants = antSource ?: this
        var best = -1
        var bd = r
        for (i in 0 until ants.antCount) {
            val st = ants.aState[i]
            if (st < A_WALK || st > A_MEET || st == A_EATEN) continue
            val d = hypot(ants.aX[i] - x, ants.aY[i] - y)
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    private fun tryHunt(dt: Float) {
        if (cCd > 0f || clock - lastTouch < 1.0f) return
        if (Random.nextFloat() < 0.4f * dt) {
            val t = nearestAntTo(hx, hy, 100f * dp)
            if (t >= 0) { cTarget = t; cState = C_HUNT; cTimer = 0f }
        }
    }

    private fun crawlSteer(dt: Float) {
        // 双重检测：身体自交距离 + 观察窗内累计转角。即使头部没有碰到身体，
        // 只要持续绕小圈、累计转向接近一整圈且位移很小，也会主动脱离。
        cLoopCooldown = max(0f, cLoopCooldown - dt)
        cLoopWatchTime += dt
        cLoopTurn += abs(wrap(cAng - cLoopPrevAng))
        cLoopPrevAng = cAng
        if (cLoopWatchTime >= 3.0f) {
            val drift = hypot(hx - cLoopStartX, hy - cLoopStartY)
            if (cLoopCooldown <= 0f && cSpd > 10f * dp && cLoopTurn >= 4.8f && drift < 54f * dp) {
                val dx = hx - area.centerX()
                val dy = hy - area.centerY()
                val outward = if (hypot(dx, dy) > 18f * dp) atan2(dy, dx) else cAng + PI_F * 0.5f
                cLoopEscapeAng = outward + (if (Random.nextBoolean()) 1f else -1f) * 0.38f
                cLoopEscape = 1.35f
                cLoopCooldown = 3.2f
                cTurn = 0f
            }
            cLoopWatchTime = 0f
            cLoopTurn = 0f
            cLoopStartX = hx
            cLoopStartY = hy
        }
        // 头部若贴近身体中后段，说明轨迹正在折回自身（常见表现是头尾围成圈）。
        // 暂时朝远离最近身体节的方向脱离；只跳过头部附近的自然相邻节，避免误触发。
        if (cLoopEscape > 0f) {
            cLoopEscape = max(0f, cLoopEscape - dt)
            cAng = turnToward(cAng, cLoopEscapeAng, 6.2f, dt)
            cTurn *= 0.35f
        } else {
            var nearestBody = Float.MAX_VALUE
            var nearestIndex = -1
            for (k in 6 until N_SEG) {
                val d = hypot(hx - segX[k], hy - segY[k])
                if (d < nearestBody) {
                    nearestBody = d
                    nearestIndex = k
                }
            }
            val selfClearance = max(17f * dp, cenU() * 2.25f)
            if (nearestIndex >= 0 && nearestBody < selfClearance && cSpd > 8f * dp) {
                val dx = hx - segX[nearestIndex]
                val dy = hy - segY[nearestIndex]
                // 从身体节向外脱离，并略微偏转，避免只沿着闭环切线继续转。
                val outward = atan2(dy, dx)
                cLoopEscapeAng = outward + (if (Random.nextBoolean()) 1f else -1f) * 0.28f
                cLoopEscape = 1.05f
                cTurn = 0f
                cAng = turnToward(cAng, cLoopEscapeAng, 6.2f, dt)
            } else {
                // 使用均值回归的转向噪声，避免随机角速度长期累积成固定圆周运动。
                // 限制最大曲率，同时保留轻微左右摆动，让蜈蚣仍然自然探索。
                cTurn += ((Random.nextFloat() - 0.5f) * 5.2f - cTurn * 3.4f) * dt
                cTurn = cTurn.coerceIn(-1.15f, 1.15f)
                val und = 0.55f * sin(clock * 2.3f) * (cSpd / (36f * dp)).coerceIn(0f, 1.15f)
                cAng += (cTurn + und) * dt
            }
        }

        // 提前避让边缘；越接近边界转向越强，避免贴边绕圈。
        val margin = 42f * dp
        val nearest = minOf(hx - area.left, area.right - hx, hy - area.top, area.bottom - hy)
        val e = edgeAngle(hx, hy, margin)
        if (!e.isNaN()) {
            val urgency = (1f - (nearest / margin).coerceIn(0f, 1f))
            cAng = turnToward(cAng, e, 3.8f + 3.0f * urgency, dt)
            cTurn *= (1f - 2.0f * dt).coerceAtLeast(0f)
        }
    }

    private fun resetCrawlSteering() {
        // 离开追逐/受惊/停顿状态后清除残余转向惯性，避免带着旧弯道继续兜圈。
        cTurn *= 0.18f
        cLoopWatchTime = 0f
        cLoopTurn = 0f
        cLoopStartX = hx
        cLoopStartY = hy
        cLoopPrevAng = cAng
    }

    private fun pushTrail() {
        val ds = TRAIL_STEP_DP * dp
        val dx = hx - tLastX; val dy = hy - tLastY
        val d = hypot(dx, dy)
        if (d < ds) return
        val n = min((d / ds).toInt(), 8)
        for (s in 1..n) {
            tNew = (tNew + 1) % TRAIL_N
            tx[tNew] = tLastX + dx / d * ds * s
            ty[tNew] = tLastY + dy / d * ds * s
        }
        tLastX += dx / d * ds * n
        tLastY += dy / d * ds * n
    }

    /** 沿轨迹往回量，等距放置身体各节，再多放 N_TAIL 个虚拟节给末对长腿用 */
    private fun layoutBody() {
        val segPx = centipedeLenDp * dp * cGrowth / N_SEG
        segX[0] = hx; segY[0] = hy
        var px = hx; var py = hy
        var idx = tNew
        var k = 1
        var remain = segPx
        var steps = 0
        while (k < N_TOT && steps < TRAIL_N) {
            val qx = tx[idx]; val qy = ty[idx]
            var d = hypot(qx - px, qy - py)
            while (k < N_TOT && d >= remain && d > 0.0001f) {
                val t = remain / d
                px += (qx - px) * t; py += (qy - py) * t
                segX[k] = px; segY[k] = py
                k++
                remain = segPx
                d = hypot(qx - px, qy - py)
            }
            remain -= d
            px = qx; py = qy
            idx = (idx - 1 + TRAIL_N) % TRAIL_N
            steps++
        }
        while (k < N_TOT) {
            segX[k] = segX[k - 1] - cos(cAng) * segPx
            segY[k] = segY[k - 1] - sin(cAng) * segPx
            k++
        }
        for (j in 0 until N_TOT) {
            val p = max(j - 1, 0); val n = min(j + 1, N_TOT - 1)
            segA[j] = atan2(segY[p] - segY[n], segX[p] - segX[n])
        }
        segA[0] = cAng
    }

    private fun heldX() = hx + cos(cAng) * 20f * cenU()
    private fun heldY() = hy + sin(cAng) * 20f * cenU()

    private fun startEat(t: Int) {
        val ants = antSource ?: this
        if (t !in 0 until ants.antCount) return
        if (ants.aCrumb[t] >= 0) ants.dropCrumb(t)
        ants.aState[t] = A_EATEN; ants.aEat[t] = 0f; ants.aTimer[t] = 0f; ants.aPartner[t] = -1
        cVictim = t
        cState = C_EAT; cTimer = 0f; cEatDur = rnd(2.0f, 2.8f); cEmitT = 0f
        cSpd = 0f
        if (bloodEnabled) {
            emit(heldX(), heldY(), 18, 1, cAng, 2.4f, 170f * dp)
            addStain(heldX(), heldY(), 6f * dp)
        }
    }

    private fun finishEat(v: Int) {
        val ants = antSource ?: this
        if (v in 0 until ants.antCount) {
            ants.aState[v] = A_WAIT; ants.aTimer[v] = 0f
            ants.aDur[v] = antRecoverSec + rnd(0f, 4f)
            ants.aEat[v] = 0f; ants.aClip[v] = false
        }
        if (bloodEnabled) addStain(heldX(), heldY(), 9f * dp)
        // 成功进食只更新目标体型；updateCentipede 会用缓动把身体宽度和节间距
        // 同步过渡到新尺寸，避免吃完的一帧突然变长、变粗。
        cGrowthTarget = (cGrowthTarget + 0.12f).coerceAtMost(2.4f)
        cVictim = -1
        cState = C_PAUSE; cTimer = 0f; cDur = 1.2f; cCd = 8f
    }

    private fun releaseVictim(px: Float, py: Float) {
        val ants = antSource ?: this
        val v = cVictim
        cVictim = -1
        if (v in 0 until ants.antCount && ants.aState[v] == A_EATEN) {
            ants.aEat[v] = 0f
            ants.aState[v] = A_FLEE; ants.aTimer[v] = 0f; ants.aDur[v] = rnd(1.4f, 2.2f)
            ants.aFleeAng[v] = atan2(ants.aY[v] - py, ants.aX[v] - px)
            ants.aCd[v] = 6f
        }
    }

    private fun updateCentipede(dt: Float) {
        val ants = antSource ?: this
        // 约 0.8 秒完成一次成长，指数缓出；dt 已在外层限幅，动画不会因掉帧跳变。
        val growthBlend = (1f - exp(-dt * 3.8f)).coerceIn(0f, 1f)
        cGrowth += (cGrowthTarget - cGrowth) * growthBlend
        if (abs(cGrowthTarget - cGrowth) < 0.001f) cGrowth = cGrowthTarget
        if (cState == C_WAIT) {
            cTimer += dt
            if (centipedeEnabled && active && cTimer >= cDur) spawnCentipede()
            return
        }
        cTimer += dt
        cAge += dt
        cCd = max(0f, cCd - dt)
        val a0 = cAng
        cWant = 0f
        val u = cenU()
        when (cState) {
            C_ENTER -> {
                val peeking = cTimer < 0.9f
                cWant = if (peeking) 6f * dp else 40f * dp
                cAng = turnToward(cAng, cHoleAng + 0.2f * sin(clock * 1.6f), 2.5f, dt)
                cEmitT -= dt
                if (!peeking && cEmitT <= 0f) { cEmitT = 0.16f; emit(cHoleX, cHoleY, 2, 0, cHoleAng, 1.6f, 50f * dp) }
                val past = (hx - cHoleX) * cos(cHoleAng) + (hy - cHoleY) * sin(cHoleAng)
                if (past > 18f * dp) { cState = C_CRAWL; cTimer = 0f }
                else if (cTimer > 8f) {
                    // 蜈蚣出生路径卡住时解除裁剪并恢复活动，不让它永久藏在按键下。
                    cClip = false; cState = C_CRAWL; cTimer = 0f
                    cAng = atan2(area.centerY() - hy, area.centerX() - hx)
                }
            }
            C_CRAWL -> {
                cWant = 36f * dp
                crawlSteer(dt)
                if (cAge > cLife) { pickCHole(hx); cState = C_LEAVE; cTimer = 0f }
                else if (clock - lastTouch > 1.0f && Random.nextFloat() < 0.1f * dt) {
                    cState = C_PAUSE; cTimer = 0f; cDur = rnd(1.6f, 3.6f)
                } else tryHunt(dt)
            }
            C_PAUSE -> {
                if (cTimer >= cDur) { resetCrawlSteering(); cState = C_CRAWL; cTimer = 0f } else tryHunt(dt)
            }
            C_HUNT -> {
                val t = cTarget
                if (t !in 0 until ants.antCount || cTimer > 4.2f ||
                    ants.aState[t] < A_WALK || ants.aState[t] > A_FLEE || ants.aState[t] == A_EATEN) {
                    resetCrawlSteering(); cState = C_CRAWL; cTimer = 0f; cCd = 4f
                } else {
                    val dx = ants.aX[t] - hx; val dy = ants.aY[t] - hy
                    cAng = turnToward(cAng, atan2(dy, dx), 4.5f, dt)
                    cAng += 0.5f * sin(clock * 6f) * dt
                    cWant = 80f * dp
                    if (hypot(dx, dy) < 13f * dp) {
                        if (Random.nextFloat() < eatChance) startEat(t)
                        else { cState = C_STRIKE; cTimer = 0f; cSpd = 110f * dp; ants.flee(t, hx, hy) }
                    }
                }
            }
            C_STRIKE -> if (cTimer >= 0.5f) { cState = C_PAUSE; cTimer = 0f; cDur = rnd(0.8f, 1.6f); cCd = 5f }
            C_EAT -> {
                val v = cVictim
                if (v !in 0 until ants.antCount || ants.aState[v] != A_EATEN) {
                    cState = C_PAUSE; cTimer = 0f; cDur = 1f; cCd = 6f; cVictim = -1
                } else {
                    cEmitT -= dt
                    if (cEmitT <= 0f) { cEmitT = 0.3f; if (bloodEnabled) emit(heldX(), heldY(), 3, 1, cAng, 2.8f, 80f * dp) }
                    ants.aEat[v] = min(1f, cTimer / cEatDur)
                    ants.aX[v] = heldX(); ants.aY[v] = heldY()
                    ants.aAng[v] = cAng + HALF_PI + 0.45f * sin(clock * 17f) * (1f - ants.aEat[v])
                    if (cTimer >= cEatDur) finishEat(v)
                }
            }
            C_SCARED -> {
                cWant = 125f * dp
                val e = edgeAngle(hx, hy, 30f * dp)
                if (!e.isNaN()) cScaredAng = e
                cAng = turnToward(cAng, cScaredAng + 0.5f * sin(clock * 8f), 10f, dt)
                if (cTimer >= 1.1f) { resetCrawlSteering(); cState = C_CRAWL; cTimer = 0f }
            }
            C_LEAVE -> {
                cWant = 40f * dp
                val ax = cHoleX + cos(cHoleAng) * 18f * dp
                val ay = cHoleY + sin(cHoleAng) * 18f * dp
                val dx = ax - hx; val dy = ay - hy
                cAng = turnToward(cAng, atan2(dy, dx), 2.5f, dt)
                if (hypot(dx, dy) < 9f * dp) { cState = C_BURROW; cTimer = 0f; cClip = true }
            }
            C_BURROW -> {
                cWant = 36f * dp
                cAng = turnToward(cAng, cHoleAng + PI_F, 4f, dt)
                cEmitT -= dt
                if (cEmitT <= 0f) { cEmitT = 0.16f; emit(cHoleX, cHoleY, 2, 0, cHoleAng, 1.6f, 50f * dp) }
                if (cHole.contains(segX[N_TOT - 1], segY[N_TOT - 1])) {
                    cState = C_WAIT; cTimer = 0f; cDur = rnd(8f, 16f); cClip = false
                } else if (cTimer > 12f) {
                    // 蜈蚣尾部未能完全钻入时解除裁剪并折返，避免整条身体消失在屏幕外。
                    cClip = false; cState = C_CRAWL; cTimer = 0f
                    cAng = atan2(area.centerY() - hy, area.centerX() - hx)
                    cAge = max(0f, cLife - 8f); cCd = 2f
                }
            }
        }
        cSpd += (cWant - cSpd) * min(1f, (if (cState == C_SCARED) 12f else 4f) * dt)
        hx += cos(cAng) * cSpd * dt; hy += sin(cAng) * cSpd * dt
        pushTrail(); layoutBody()
        if (cClip && cState != C_BURROW && !cHole.contains(segX[N_TOT - 1], segY[N_TOT - 1])) cClip = false
        cGait += min(5.5f, cSpd / u * C_BETA / (2f * C_S)) * dt
        cRest += ((if (cSpd < 3f * dp) 1f else 0f) - cRest) * min(1f, 5f * dt)
        cYaw += (wrap(cAng - a0) / max(dt, 0.001f) * 0.1f - cYaw) * min(1f, 6f * dt)
        val jawT = if (cState == C_HUNT || cState == C_STRIKE) 1f else if (cState == C_EAT) 0.65f + 0.35f * sin(clock * 9f) else 0.12f
        cJaw += (jawT - cJaw) * min(1f, 8f * dt)
        for (k in 0 until N_SEG) {
            val t = if (onKeyAt(segX[k], segY[k])) 1f else 0f
            segE[k] += (t - segE[k]) * min(1f, 9f * dt)
        }
    }

    // ───────── 互动 ─────────
    private fun canMeet(i: Int) = (aState[i] == A_WALK || aState[i] == A_SEEK) && aCd[i] <= 0f

    private fun interact() {
        val ants = antSource ?: this
        if (!centipedeOnly) {
            for (i in 0 until antCount) {
                if (!canMeet(i)) continue
                for (j in i + 1 until antCount) {
                    if (!canMeet(j)) continue
                    if (hypot(aX[i] - aX[j], aY[i] - aY[j]) < 15f * dp * (antSizeDp / 14f)) {
                        if (Random.nextFloat() < 0.7f) startMeet(i, j)
                        else { aCd[i] = 2.5f; aCd[j] = 2.5f }
                        break
                    }
                }
            }
        }
        if (cState == C_WAIT || cState == C_ENTER || cState == C_BURROW) return
        for (i in 0 until ants.antCount) {
            val st = ants.aState[i]
            val ok = st == A_WALK || st == A_PAUSE || st == A_SEEK || st == A_CARRY || st == A_LEAVE
            if (!ok || ants.aCd[i] > 0f || st == A_EATEN) continue
            var best = 0
            var bd = Float.MAX_VALUE
            for (k in 0 until N_SEG) {
                val d = hypot(ants.aX[i] - segX[k], ants.aY[i] - segY[k])
                if (d < bd) { bd = d; best = k }
            }
            val dHead = hypot(ants.aX[i] - segX[0], ants.aY[i] - segY[0])
            if (!centipedeOnly && best >= 3 && bd < 9f * dp && Random.nextFloat() < 0.3f) {
                rideStart(i, best); continue
            }
            if (dHead < 34f * dp || bd < 10f * dp) {
                if (dHead < 34f * dp && Random.nextFloat() < 0.3f) {
                    ants.aState[i] = A_MEET; ants.aPartner[i] = -2
                    ants.aTimer[i] = 0f; ants.aDur[i] = rnd(0.9f, 1.4f)
                } else ants.flee(i, segX[best], segY[best])
            }
        }
    }

    // ───────── 每帧更新 ─────────
    fun update(dt: Float): Boolean {
        if (!enabled) return false
        // 屏幕掉帧时限制单帧位移，避免虫子一步跨出活动区域或轨迹缓存追不上头部。
        val frameDt = dt.coerceIn(0f, 0.05f)
        clock += frameDt
        mix = (mix + (if (active) frameDt else -frameDt) / 0.8f).coerceIn(0f, 1f)
        if (!inited) { if (area.isEmpty) return false; inited = true }
        if (!active && mix <= 0f) {
            if (!parked) { park(); parked = true }
            return false
        }
        if (active) parked = false
        if (!centipedeOnly) for (i in 0 until antCount) updateAnt(i, frameDt)
        updateCentipede(frameDt)
        if (!centipedeOnly) {
            for (k in 0 until CR) {
                if (k >= maxCrumbs) { crAlive[k] = false; continue }
                if (!crAlive[k]) {
                    crTimer[k] -= frameDt
                    if (crTimer[k] <= 0f && active) spawnCrumb(k)
                } else {
                    crFade[k] = min(1f, crFade[k] + frameDt * 2f)
                    val ci = crCarrier[k]
                    if (ci >= 0) {
                        val u = antU(ci)
                        crX[k] = aX[ci] + cos(aAng[ci]) * 50f * u
                        crY[k] = aY[ci] + sin(aAng[ci]) * 50f * u
                    }
                }
            }
        }
        interact()
        updateFx(frameDt)
        return true
    }

    private fun updateFx(dt: Float) {
        bloodFx.enabled = bloodEnabled
        bloodFx.update(dt)
        val drag = max(0f, 1f - 3.2f * dt)
        for (i in 0 until P_N) {
            if (pLife[i] <= 0f) continue
            pVx[i] *= drag; pVy[i] *= drag
            pX[i] += pVx[i] * dt; pY[i] += pVy[i] * dt
            pLife[i] -= pDecay[i] * dt
        }
        for (k in 0 until S_N) if (sAge[k] < 14f) sAge[k] += dt
        for (i in 0 until antCount) {
            val on = aState[i] == A_EMERGE || aState[i] == A_BURROW
            aHoleA[i] += ((if (on) 1f else 0f) - aHoleA[i]) * min(1f, 3f * dt)
        }
        val cOn = cClip || cState == C_ENTER || cState == C_BURROW
        cHoleA += ((if (cOn) 1f else 0f) - cHoleA) * min(1f, 3f * dt)

        liftT.fill(0f)                                          // 钻出/钻入时，对应按键被顶起
        for (i in 0 until antCount) {
            if ((aState[i] == A_EMERGE || aState[i] == A_BURROW) && aHoleKey[i] in liftT.indices) {
                liftT[aHoleKey[i]] = 1f
                liftBack[aHoleKey[i]] = aHoleBack[i]
            }
        }
        if (cClip && cHoleKey in liftT.indices) { liftT[cHoleKey] = 1f; liftBack[cHoleKey] = cHoleBack }
        for (k in lift.indices) lift[k] += (liftT[k] - lift[k]) * min(1f, 6f * dt)
    }

    // ───────── 绘制 ─────────
    fun draw(c: Canvas) {
        if (!enabled || !inited || mix <= 0.01f) return
        val a = (255 * mix * alphaMul).toInt().coerceIn(0, 255)
        if (a <= 2) return
        if (!centipedeOnly) {
            for (k in 0 until CR) if (crAlive[k] && crCarrier[k] < 0) {
                c.save(); c.translate(crX[k], crY[k]); paintCrumb(c, 2.6f * dp, crRot[k], (a * crFade[k]).toInt()); c.restore()
            }
        }
        bloodFx.drawGround(c, a)
        if (!centipedeOnly) for (i in 0 until antCount) if (aHoleA[i] > 0.02f)
            drawHoleShadow(c, aHole[i], aHoleX[i], aHoleY[i], aHoleAng[i], aHoleA[i], a)
        if (cHoleA > 0.02f) drawHoleShadow(c, cHole, cHoleX, cHoleY, cHoleAng, cHoleA, a)
        if (cState != C_WAIT) drawCentipede(c, a)
        if (!centipedeOnly) {
            for (i in 0 until antCount) {
                val st = aState[i]
                if (st != A_WAIT && st != A_RIDE) drawAnt(c, i, a)
            }
            for (i in 0 until antCount) if (aState[i] == A_RIDE) drawAnt(c, i, a)
        }
        drawParticles(c, a)
        bloodFx.drawAir(c, a)
    }

    private fun drawHoleShadow(c: Canvas, hole: RectF, x: Float, y: Float, ang: Float, al: Float, a: Int) {
        val o = if (sin(ang) >= 0f) 1f else -1f                 // 向下钻出 +1；从背面向上钻出 -1
        c.save()
        clipOut(c, hole)                                        // 只露出按键边缘以外的部分
        var y0 = y - 3f * dp * o; var y1 = y + 6f * dp * o
        rf.set(x - 12f * dp, min(y0, y1), x + 12f * dp, max(y0, y1))
        c.drawOval(rf, fill(0x66000000, (a * al).toInt()))
        y0 = y - 1f * dp * o; y1 = y + 4f * dp * o
        rf.set(x - 7f * dp, min(y0, y1), x + 7f * dp, max(y0, y1))
        c.drawOval(rf, fill(0x88000000.toInt(), (a * al).toInt()))
        c.restore()
    }

    private fun drawParticles(c: Canvas, a: Int) {
        for (i in 0 until P_N) {
            val l = pLife[i]
            if (l <= 0f) continue
            val al = (a * min(1f, l * 2f)).toInt()
            if (pKind[i] == 0) {
                c.drawCircle(pX[i], pY[i], pSize[i], fill(pCol[i], al))
            } else {
                strokeP.color = withAlpha(pCol[i], al)
                strokeP.strokeWidth = pSize[i] * 1.4f
                c.drawLine(pX[i], pY[i], pX[i] - pVx[i] * 0.035f, pY[i] - pVy[i] * 0.035f, strokeP)
            }
        }
    }

    private fun drawStain(c: Canvas, k: Int, a: Int) {
        val age = sAge[k]
        if (age > 14f) return
        val fade = if (age < 8f) 1f else 1f - (age - 8f) / 6f
        val al = (a * fade).toInt()
        val s = sSize[k] * min(1f, 0.4f + age * 2f)            // 迅速扩散
        c.save()
        c.translate(sX[k], sY[k]); c.rotate(sRot[k])
        rf.set(-s, -s * 0.7f, s, s * 0.7f)
        c.drawOval(rf, fill(0xFF8E0F17.toInt(), (al * 0.85f).toInt()))
        for (j in 0 until 6) {                                  // 周围的小血点
            val ang = j * 1.047f + sSeed[k]
            val d = s * (1.1f + 0.5f * sin(sSeed[k] * 3f + j * 2f))
            val r = s * (0.18f + 0.1f * abs(sin(sSeed[k] + j * 1.7f)))
            c.drawCircle(cos(ang) * d, sin(ang) * d, r, fill(0xFF8E0F17.toInt(), (al * 0.8f).toInt()))
        }
        if (age < 3f) {                                         // 刚溅出时有湿润反光
            rf.set(-s * 0.5f, -s * 0.4f, -s * 0.1f, -s * 0.15f)
            c.drawOval(rf, fill(0xFFFFFFFF.toInt(), (al * 0.3f).toInt()))
        }
        c.restore()
    }

    private fun paintCrumb(c: Canvas, rad: Float, rotDeg: Float, a: Int) {
        c.save()
        c.rotate(rotDeg); c.scale(rad, rad)
        c.drawPath(crumbPath, fill(0xFFF3DDB0.toInt(), a))
        strokeP.color = withAlpha(0xFFB8935A.toInt(), a)
        strokeP.strokeWidth = 0.14f
        c.drawPath(crumbPath, strokeP)
        c.drawCircle(-0.3f, -0.25f, 0.18f, fill(0xFFFFFFFF.toInt(), (a * 0.7f).toInt()))
        c.restore()
    }

    // ───────── 绘制：蚂蚁 ─────────
    private fun drawAnt(c: Canvas, i: Int, a0: Int) {
        val eat = if (aState[i] == A_EATEN) aEat[i] else 0f
        val a = (a0 * (1f - max(0f, (eat - 0.8f) / 0.2f))).toInt()      // 被吃到最后淡出
        val u = antU(i) * (1f + 0.1f * aElev[i]) * (1f - 0.7f * eat * eat)
        val body = antBody[aVar[i]]; val hi = antHi[aVar[i]]; val leg = antLeg[aVar[i]]
        val rot = deg(aAng[i] + HALF_PI)

        c.save()
        if (aClip[i]) clipOut(c, aHole[i])                      // 还在按键底下的部分被遮住

        val so = (1.2f + 2.4f * aElev[i]) * dp
        c.save(); c.translate(aX[i] + so, aY[i] + so); c.rotate(rot); c.scale(u, u)
        rf.set(-13f, 18f, 13f, 54f); c.drawOval(rf, fill(0x40000000, a))
        rf.set(-8f, -15f, 8f, 15f); c.drawOval(rf, fill(0x40000000, a))
        rf.set(-9f, -38.5f, 9f, -19.5f); c.drawOval(rf, fill(0x40000000, a))
        c.restore()

        c.save(); c.translate(aX[i], aY[i]); c.rotate(rot); c.scale(u, u)
        drawAntLegs(c, i, leg, a, eat)

        rf.set(-13f, 18f, 13f, 54f); c.drawOval(rf, fill(body, a))
        strokeP.color = withAlpha(hi, (a * 0.22f).toInt()); strokeP.strokeWidth = 1.1f
        for (yy in floatArrayOf(27f, 35f, 43f)) {
            val w = 13f * sqrt(max(0f, 1f - ((yy - 36f) / 18f) * ((yy - 36f) / 18f))) - 1.5f
            c.drawLine(-w, yy, w, yy, strokeP)
        }
        rf.set(-8f, 22f, -2f, 42f); c.drawOval(rf, fill(hi, (a * 0.45f).toInt()))
        c.drawCircle(0f, 17f, 3.8f, fill(body, a))
        rf.set(-8f, -15f, 8f, 15f); c.drawOval(rf, fill(body, a))
        rf.set(-5f, -11f, -0.5f, 6f); c.drawOval(rf, fill(hi, (a * 0.45f).toInt()))
        rf.set(-9f, -38.5f, 9f, -19.5f); c.drawOval(rf, fill(body, a))
        rf.set(-5.5f, -35f, -1f, -27f); c.drawOval(rf, fill(hi, (a * 0.4f).toInt()))
        for (s in floatArrayOf(-1f, 1f)) {
            c.drawCircle(s * 7.4f, -31f, 2.3f, fill(0xFF050505.toInt(), a))
            c.drawCircle(s * 6.9f, -32f, 0.8f, fill(0xCCFFFFFF.toInt(), a))
        }
        strokeP.color = withAlpha(leg, a); strokeP.strokeWidth = 1.9f
        val chew = if (aCrumb[i] >= 0) 0f else 0.8f * sin(clock * 6f + aSeed[i])
        for (s in floatArrayOf(-1f, 1f)) {
            path.rewind()
            path.moveTo(s * 3.5f, -38f)
            path.quadTo(s * (6.2f + chew), -42f, s * (2.2f + chew * 0.5f), -46f)
            c.drawPath(path, strokeP)
        }
        drawAntAntennae(c, i, leg, a)

        val cr = aCrumb[i]
        if (cr >= 0) {
            c.save(); c.translate(0f, -50f)
            paintCrumb(c, 13f, crRot[cr], a)
            c.restore()
        }
        if (eat > 0f) {                                         // 身上的血
            val br = (a * min(1f, eat * 3f) * 0.55f).toInt()
            rf.set(-9f, 22f, 9f, 50f); c.drawOval(rf, fill(0xFF9E1018.toInt(), br))
            rf.set(-6f, -12f, 6f, 10f); c.drawOval(rf, fill(0xFF9E1018.toInt(), br))
        }
        c.restore()
        c.restore()
    }

    private fun drawAntLegs(c: Canvas, i: Int, leg: Int, a: Int, eat: Float) {
        val yawK = aYaw[i].coerceIn(-0.45f, 0.45f)
        val rest = aRest[i]
        val groom = aGroom[i]
        val legsLeft = 6 - (eat * 6f).toInt()                   // 被吃时腿一条条消失
        strokeP.color = withAlpha(leg, a)
        for (p in 0..2) {
            for (si in 0..1) {
                if (p * 2 + si >= legsLeft) continue
                val s = if (si == 0) -1f else 1f
                var ph = aGait[i] + (if ((p + si) % 2 == 0) 0f else 0.5f)
                ph -= floor(ph)
                val f: Float
                val lift: Float
                if (ph < ANT_BETA) {
                    val t = ph / ANT_BETA
                    f = ANT_S * (1f - 2f * t); lift = 0f
                } else {
                    val t = (ph - ANT_BETA) / (1f - ANT_BETA)
                    val e = t * t * (3f - 2f * t)
                    f = ANT_S * (-1f + 2f * e); lift = sin(PI_F * t)
                }
                val strideK = (1f - s * yawK).coerceIn(0.55f, 1.45f)
                var fx = s * (restX[p] - 3f * lift)
                var fy = restY[p] - f * strideK * (1f - rest)
                if (p == 0 && groom > 0.01f) {
                    val gx = s * (7.5f + 2f * sin(clock * 13f + si * PI_F))
                    val gy = -40f + 4f * sin(clock * 13f + si * PI_F + 1.2f)
                    fx += (gx - fx) * groom; fy += (gy - fy) * groom
                }
                val hx0 = s * 6f
                solveLeg(hx0, hipY[p], fx, fy, 20f, 24f, s * kneeKd[p])
                val kx = legBuf[0]; val ky = legBuf[1]; val ex = legBuf[2]; val ey = legBuf[3]
                strokeP.strokeWidth = 3f; c.drawLine(hx0, hipY[p], kx, ky, strokeP)
                strokeP.strokeWidth = 2.2f; c.drawLine(kx, ky, ex, ey, strokeP)
                val dx = ex - kx; val dy = ey - ky
                val dl = max(hypot(dx, dy), 0.001f)
                strokeP.strokeWidth = 1.4f
                c.drawLine(ex, ey, ex + dx / dl * 4f, ey + dy / dl * 4f, strokeP)
            }
        }
    }

    private fun drawAntAntennae(c: Canvas, i: Int, leg: Int, a: Int) {
        val st = aState[i]
        var amp = 0.28f
        var freq = 8f
        if (st == A_EMERGE && aTimer[i] < aPeek[i]) { amp = 0.75f; freq = 4f }
        else if (st == A_MEET) { amp = 0.55f; freq = 13f }
        else if (st == A_PAUSE) { if (aKind[i] == 1) { amp = 0.8f; freq = 3.5f } else { amp = 0.12f; freq = 6f } }
        else if (st == A_CARRY) { amp = 0.15f; freq = 6f }
        else if (st == A_FLEE || st == A_EATEN) { amp = 0.35f; freq = 18f }
        strokeP.color = withAlpha(leg, a)
        strokeP.strokeWidth = 1.7f
        for (si in 0..1) {
            val s = if (si == 0) -1f else 1f
            val sw = amp * sin(clock * freq + aSeed[i] + si * 1.7f)
            var phi = s * 0.5f + sw
            var px = s * 3.2f
            var py = -37f
            path.rewind(); path.moveTo(px, py)
            px += sin(phi) * 17f; py -= cos(phi) * 17f
            path.lineTo(px, py)
            phi -= s * 0.95f
            for (k in 0 until 4) {
                phi -= s * 0.1f
                phi += 0.1f * sin(clock * freq * 0.5f + k + si)
                px += sin(phi) * 6.2f; py -= cos(phi) * 6.2f
                path.lineTo(px, py)
            }
            c.drawPath(path, strokeP)
            c.drawCircle(px, py, 1.3f, fill(leg, a))
        }
    }

    // ───────── 绘制：蜈蚣 ─────────
    /** 体宽系数：前段最宽，越往尾部越窄，形成尾巴 */
    private fun taper(k: Int) = 1f - 0.45f * max(0f, (k - 7f) / (N_SEG - 8f))

    private fun drawCentipede(c: Canvas, a: Int) {
        val u = cenU()
        c.save()
        // 只有从指定按键下方钻出/钻入时，才把洞口范围内的身体藏在键帽后面。
        // 正常爬行、追逐和进食阶段不裁剪键帽区域，让蜈蚣显示在按键表面。
        // 不能逐个 clipOut 所有键帽，否则整只蜈蚣都会被按键遮住。
        if (cClip && (cState == C_ENTER || cState == C_BURROW)) clipOut(c, cHole)

        for (k in N_SEG - 1 downTo 0) {
            val so = (1.2f + 2.4f * segE[k]) * dp
            c.save(); c.translate(segX[k] + so, segY[k] + so)
            c.rotate(deg(segA[k] + HALF_PI)); c.scale(u, u)
            val w = 12f * (if (k == 0) 1.1f else taper(k))
            rf.set(-w, -7.6f, w, 7.6f); c.drawOval(rf, fill(0x38000000, a))
            c.restore()
        }
        drawTailLegs(c, u, a)
        for (k in N_SEG - 2 downTo 1) drawCentiLegs(c, k, u, a)
        for (k in N_SEG - 1 downTo 1) drawPlate(c, k, u, a)
        drawHead(c, u, a)
        c.restore()
    }

    /** 末对长腿：沿身体走过的轨迹拖在后面，先向外张开再向内收拢 */
    private fun drawTailLegs(c: Canvas, u: Float, a: Int) {
        val base = N_SEG - 1
        for (s in floatArrayOf(-1f, 1f)) {
            path.rewind()
            for (j in 0..N_TAIL) {
                val idx = base + j
                val ang = segA[idx]
                val t = j / N_TAIL.toFloat()
                val lat = (6f + 12f * sin(PI_F * min(1f, t * 1.1f)) + 3f * t) * u * s
                val px = segX[idx] - sin(ang) * lat
                val py = segY[idx] + cos(ang) * lat
                if (j == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            strokeP.color = withAlpha(centiLeg, a); strokeP.strokeWidth = 3f * u
            c.drawPath(path, strokeP)
            strokeP.color = withAlpha(0xFFF1CE7A.toInt(), (a * 0.5f).toInt()); strokeP.strokeWidth = 1.1f * u
            c.drawPath(path, strokeP)
            val idx = base + N_TAIL                             // 末端爪尖
            val ang = segA[idx]
            val lat = (6f + 12f * sin(PI_F * 1f) + 3f) * u * s
            c.drawCircle(segX[idx] - sin(ang) * lat, segY[idx] + cos(ang) * lat, 1.6f * u, fill(centiClaw, a))
        }
    }

    private fun drawCentiLegs(c: Canvas, k: Int, u: Float, a: Int) {
        val sc = u * (1f + 0.08f * segE[k])
        c.save()
        c.translate(segX[k], segY[k]); c.rotate(deg(segA[k] + HALF_PI)); c.scale(sc, sc)
        strokeP.color = withAlpha(centiLeg, a)
        val legK = 0.85f + 0.35f * k / (N_SEG - 1f)
        val hipX = 8f * taper(k)
        for (si in 0..1) {
            val s = if (si == 0) -1f else 1f
            var ph = cGait - k * 0.16f + si * 0.5f
            ph -= floor(ph)
            val f: Float
            val lift: Float
            if (ph < C_BETA) {
                val t = ph / C_BETA
                f = C_S * (1f - 2f * t); lift = 0f
            } else {
                val t = (ph - C_BETA) / (1f - C_BETA)
                val e = t * t * (3f - 2f * t)
                f = C_S * (-1f + 2f * e); lift = sin(PI_F * t)
            }
            val fx = s * ((10f + 22f * legK) - 4f * lift)
            val fy = -f * (1f - cRest)
            solveLeg(s * hipX, 0f, fx, fy, 13f * legK, 15f * legK, s * 0.8f)
            val kx = legBuf[0]; val ky = legBuf[1]; val ex = legBuf[2]; val ey = legBuf[3]
            strokeP.strokeWidth = 2.3f; c.drawLine(s * hipX, 0f, kx, ky, strokeP)
            strokeP.strokeWidth = 1.8f; c.drawLine(kx, ky, ex, ey, strokeP)
            c.drawCircle(ex, ey, 1.2f, fill(centiClaw, a))
        }
        c.restore()
    }

    private fun drawPlate(c: Canvas, k: Int, u: Float, a: Int) {
        val sc = u * (1f + 0.08f * segE[k])
        val w = 12f * taper(k)
        c.save()
        c.translate(segX[k], segY[k]); c.rotate(deg(segA[k] + HALF_PI)); c.scale(sc, sc)
        if (k == N_SEG - 1) {                                   // 尾尖：末节后面再接一个小尖尾
            path.rewind()
            path.moveTo(-w * 0.6f, 6f)
            path.quadTo(0f, 20f, w * 0.6f, 6f)
            path.close()
            c.drawPath(path, fill(plateCol[k], a))
            strokeP.color = withAlpha(plateEdge[k], a); strokeP.strokeWidth = 1.2f
            c.drawPath(path, strokeP)
            for (s in floatArrayOf(-1f, 1f)) {                  // 一对短尾须
                c.drawLine(s * 2.5f, 15f, s * 5.5f, 22f, strokeP)
            }
        }
        rf.set(-w, -7.6f, w, 7.6f)
        c.drawRoundRect(rf, 6.5f, 6.5f, fill(plateCol[k], a))
        strokeP.color = withAlpha(plateEdge[k], a); strokeP.strokeWidth = 1.4f
        c.drawRoundRect(rf, 6.5f, 6.5f, strokeP)
        rf.set(-w * 0.66f, -5.6f, w * 0.5f, 0.4f)
        c.drawOval(rf, fill(0xFFFFFFFF.toInt(), (a * 0.16f).toInt()))
        strokeP.color = withAlpha(plateEdge[k], (a * 0.5f).toInt()); strokeP.strokeWidth = 1f
        c.drawLine(0f, -6f, 0f, 6f, strokeP)
        c.restore()
    }

    private fun drawHead(c: Canvas, u: Float, a: Int) {
        val sc = u * (1f + 0.08f * segE[0] + 0.05f * cJaw)
        c.save()
        c.translate(segX[0], segY[0]); c.rotate(deg(cAng + HALF_PI)); c.scale(sc, sc)

        val scan = if (cState == C_PAUSE || (cState == C_ENTER && cTimer < 0.9f)) 0.5f else 0.22f
        strokeP.color = withAlpha(0xFF5A2A14.toInt(), a)
        strokeP.strokeWidth = 1.6f
        for (si in 0..1) {
            val s = if (si == 0) -1f else 1f
            var phi = s * 0.55f
            var px = s * 8f
            var py = -9f
            path.rewind(); path.moveTo(px, py)
            for (j in 0 until 9) {
                phi += scan * 0.28f * sin(clock * 3.3f + j * 0.55f + si) - s * 0.03f
                px += sin(phi) * 6f; py -= cos(phi) * 6f
                path.lineTo(px, py)
            }
            c.drawPath(path, strokeP)
        }

        rf.set(-13f, -11f, 13f, 10f)
        c.drawRoundRect(rf, 8f, 8f, fill(headCol, a))
        strokeP.color = withAlpha(lerpColor(headCol, 0xFF000000.toInt(), 0.55f), a)
        strokeP.strokeWidth = 1.4f
        c.drawRoundRect(rf, 8f, 8f, strokeP)
        rf.set(-8f, -8f, 6f, -1f)
        c.drawOval(rf, fill(0xFFFFFFFF.toInt(), (a * 0.18f).toInt()))
        for (s in floatArrayOf(-1f, 1f)) {
            c.drawCircle(s * 9f, -5f, 1.3f, fill(0xFF0A0504.toInt(), a))
            c.drawCircle(s * 10f, -2.2f, 1.2f, fill(0xFF0A0504.toInt(), a))
            c.drawCircle(s * 9.4f, 0.8f, 1.1f, fill(0xFF0A0504.toInt(), a))
        }

        val jaw = cJaw
        val bloody = cState == C_EAT
        for (s in floatArrayOf(-1f, 1f)) {
            path.rewind()
            path.moveTo(s * 2f, -9f)
            path.quadTo(s * (3f + 8f * jaw), -17f, s * (1f + 9f * jaw), -25f)
            path.quadTo(s * (8f + 6f * jaw), -16f, s * 8f, -9f)
            path.close()
            c.drawPath(path, fill(if (bloody) 0xFF7A0C12.toInt() else centiClaw, a))
        }
        c.restore()
    }
}

/* ═════════════ 接入键盘 View ═════════════

private val critters = CritterField(dp, antCount = 5)

// 布局变化时（onSizeChanged）
critters.area.set(0f, 0f, w.toFloat(), h.toFloat())
critters.setKeys(keys.map { it.rect })          // 必须：用于判断从哪些按键底部钻出/钻入

// onDraw：先画按键，最后画虫子
critters.active = (dayEffect == DayEffect.CRITTERS)
val cMoving = critters.update(dt)
keys.forEachIndexed { i, k ->
    c.save()
    val tilt = critters.keyTilt(i)              // 可选：正 = 底部被顶起，负 = 背面被顶起
    if (tilt > 0f) c.translate(0f, -tilt * 1.8f * dp)
    else if (tilt < 0f) c.scale(1f, 1f - tilt * 0.08f, k.rect.centerX(), k.rect.bottom)   // 背面翘起
    // ... 画按键 ...
    c.restore()
    /** 与旧键盘绘制接口兼容：按键矩形匹配当前布局索引。 */
    fun keyLiftFor(bounds: RectF): Float {
        val i = keys.indexOfFirst { it == bounds }
        return if (i >= 0) keyLift(i) * 2f * dp else 0f
    }
    fun keyTiltFor(bounds: RectF): Float {
        val i = keys.indexOfFirst { it == bounds }
        return if (i >= 0) keyTilt(i) else 0f
    }

}
critters.draw(canvas)
if (moving || cMoving) postInvalidateOnAnimation()

// 触摸按下
critters.onDown(e.x, e.y)

// 可调：
//   critters.eatChance = 0.35f        蜈蚣吃掉蚂蚁的概率（0 = 不吃）
//   critters.bloodEnabled = false     只吃不流血
//   critters.backChance = 0.5f       从按键背面钻出/钻入的占比（0 只走底部，1 只走背面）
//   critters.antRecoverSec = 12f      蚂蚁被吃后多久重新钻出来
//   critters.antSizeDp / centipedeLenDp / maxCrumbs / centipedeEnabled
══════════════════════════════════════════ */
