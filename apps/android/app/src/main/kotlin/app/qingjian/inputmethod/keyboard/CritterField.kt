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
    var active = true                    // false：淡出并全部离场
    val area = RectF()                   // 活动区域（键盘范围）
    var antSizeDp = FoodWeb.ANT.sizeDp
    var centipedeLenDp = FoodWeb.CENTIPEDE.sizeDp
    var centipedeEnabled = true
    var maxCrumbs = 2
    var eatChance = 0.35f                // 蜈蚣抓到蚂蚁后吃掉的概率，0 = 永远抓不到
    var bloodEnabled = true              // 鲜血喷溅；false 则只吃不流血
    var backChance = 0.5f                // 从按键背面（上边缘）钻出/钻入的概率，0 = 只走底部，1 = 只走背面
    var snakeEnabled = true              // 是否出现小蛇
    var snakeGapMin = 30f                // 小蛇两次出现的最短间隔（秒）
    var snakeGapMax = 80f                // 最长间隔
    var snakeLenDp = FoodWeb.SNAKE.sizeDp                // 蛇长
    var snakeThickDp = 3.4f              // 蛇身最粗处的半径
    var catchChance = 0.75f              // 扑到蜈蚣后真正咬住的概率
    var centipedeRecoverSec = FoodWeb.CENTIPEDE.recoverSec        // 蜈蚣被吃后多久重新钻出来
    var antRecoverSec = FoodWeb.ANT.recoverSec              // 蚂蚁被吃后多久重新钻出来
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
        const val CR = 8                        // 食物槽位：0..2 自然出现的面包屑，3..7 用户投的糖粒
        const val USER0 = 3
        const val P_N = 48                      // 粒子池（泥土、血滴）
        const val S_N = 8                       // 血迹数量
        const val A_ATTACK = 17                 // 蚂蚁冲向蜈蚣
        const val A_CLING = 18                  // 蚂蚁咬在蜈蚣身上
        const val C_DYING = 12                  // 蜈蚣被蚂蚁群咬死
        const val A_STUCK = 16                  // 粘在蛛网上挣扎
        const val C_CAUGHT = 11                 // 被蛇叼住
        const val C_PANIC = 10                  // 看到蛇：疯狂逃跑
        const val A_PANIC = 15                  // 蚂蚁看到蛇：疯狂逃跑
        const val S_WAIT = 0; const val S_ENTER = 1; const val S_PROWL = 2; const val S_STALK = 3
        const val S_STRIKE = 4; const val S_RECOIL = 5; const val S_SWALLOW = 6; const val S_DIGEST = 7
        const val S_LEAVE = 8
        const val N_SN = 46                     // 蛇身节数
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
    private val aGrow = FloatArray(antCount) { 1f }     // 成长带来的体型倍数（慢慢追上档案里的值）
    private val aFleeAng = FloatArray(antCount); private val aRideF = FloatArray(antCount)
    private val aRideLat = FloatArray(antCount); private val aEat = FloatArray(antCount)
    private val aHoleX = FloatArray(antCount);  private val aHoleY = FloatArray(antCount)
    private val aHoleAng = FloatArray(antCount); private val aHoleA = FloatArray(antCount)
    private val aEmitT = FloatArray(antCount)
    private val aFade = FloatArray(antCount) { 1f }
    private val aVanish = BooleanArray(antCount)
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
    private var cStraightT = 0f              // 防打转：强制直走的剩余时间
    private var cTurnAcc = 0f                // 累计转角，过大说明在原地绕圈
    private var cFade = 1f                   // 异常消失时的淡出
    private var cVanish = false
    val spider = SpiderField(dp)           // 蜘蛛（可单独配置 spider.gapMinSec 等）
    /** 蜘蛛可跨出键盘绘制范围；为空时沿用普通活动区域。 */
    val spiderOverlayArea = RectF()
    var eco: Ecosystem? = null            // 接上之后，吃与被吃由战斗规则（攻击力、群攻、逃脱概率）决定
    fun attachEcosystem(e: Ecosystem) {
        eco = e
        e.arena.engageRadius = 70f * dp
        e.arena.cooldownSec = 4f
        for (i in 0 until antCount) e.bindBase(FoodWeb.ANT.id, "ant#" + i)
        e.bindAdopted(FoodWeb.CENTIPEDE.id, "centipede")
        e.bindAdopted(FoodWeb.SNAKE.id, "snake")
        e.bindAdopted(FoodWeb.SPIDER.id, "spider")
        creatures.forEach { e.bindAdopted(it.species.id, it.species.id) }
    }
    var plants: PlantField? = null       // 接上植物后，虫子经过会拨动草丛、碰掉花瓣
    var spiderEnabled = true
    var spiderHunts = true               // 蜘蛛是否会捕食蚂蚁
    var autoArea = false                  // setKeys 时按按键范围自动收窄活动区域，虫子不会爬到候选栏、顶栏上
    var typingDim = 0.45f                // 打字时虫子变淡的程度，0 = 不变淡
    var lowPower = false                 // 省电模式：建议的刷新间隔变长
    var debug = false                    // 调试：画出活动区域、洞口和每个虫子的状态
    private var typeDim = 0f
    private val blood = BloodFx(dp)           // 逼真的血迹
    private val creatures = ArrayList<Creature>()   // 通过 addCreature 接入的新物种（最多同时绘制 8 个）
    private val creatureOut = FloatArray(2)
    private var cCoilDir = 1f                // 进食时盘卷的方向
    private var cScaleK = 1f                 // 蜈蚣、蛇的成长体型倍数
    private var snScaleK = 1f
    private var gore = 0.67f                 // 最近一场战斗的血腥程度，决定喷血量和血泊大小
    private var cHealth = 1f                 // 蜈蚣的生命值：被蚂蚁咬住的越多掉得越快
    private var alarmT = 0f                  // 警报：蚂蚁被吃或蜈蚣闯进蚁群后一段时间，附近的蚂蚁会群起攻击
    private var clingN = 0
    private var cThrashT = 0f
    private var cThrashCd = 1f
    private var cStuckT = 0f                 // 被蛛网粘住的剩余挣扎时间
    private var cWebImmune = 0f
    private var cFrantic = false             // 蜈蚣处于恐慌状态（钻洞也更快）
    private val aFrantic = BooleanArray(antCount)
    private var repX = 0f                    // 避让：汇总的排斥方向
    private var repY = 0f
    private val ordIdx = IntArray(antCount + 3 + 8)   // 按纵坐标排序后的绘制顺序
    private val ordKey = FloatArray(antCount + 3 + 8)
    private var cDrawFrom = 0                // 被吞咽时，这一节之前的身体已在蛇嘴里，不再绘制

    // ───────── 蛇 ─────────
    private val snX = FloatArray(N_SN); private val snY = FloatArray(N_SN); private val snA = FloatArray(N_SN)
    private val snTx = FloatArray(TRAIL_N); private val snTy = FloatArray(TRAIL_N)
    private var snTNew = 0
    private var snTLastX = 0f
    private var snTLastY = 0f
    private var snHx = 0f
    private var snHy = 0f
    private var snState = S_WAIT
    private var snTimer = 0f
    private var snGap = 15f
    private var snAge = 0f
    private var snLife = 30f
    private var snCd = 0f
    private var snAng = 0f
    private var snSpd = 0f
    private var snWant = 0f
    private var snTurn = 0f
    private var snPhase = 0f
    private var snMouth = 0f
    private var snFlick = 0f
    private var snFlickCd = 1f
    private var snSw = 0f
    private var snSwDur = 7f
    private var snSide = 1
    private var snElev = 0f
    private var snStrikeHit = false
    private var snStartled = false
    private var snPauseT = 0f                // 游走时停顿嗅探
    private var snSkin: SnakeSkin = SnakeSkin.random()
    private val snakeRenderer = SnakeRenderer(dp)

    // ───────── 食物渣 ─────────
    private val crX = FloatArray(CR);  private val crY = FloatArray(CR)
    private val crRot = FloatArray(CR); private val crFade = FloatArray(CR)
    private val crTimer = FloatArray(CR)
    private val crLife = FloatArray(CR)          // 用户投的糖粒的剩余寿命
    private val crKind = IntArray(CR)            // 0 面包屑，1 糖粒，2 死去的蚂蚁
    private var userFood = 0                     // 当前可被搬走的糖粒数量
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
    private fun antU(i: Int) = antSizeDp * dp * aScale[i] * aGrow[i] / 100f
    private fun cenU() = centipedeLenDp * dp * cScaleK / (N_SEG * SEG_U)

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

    /**
     * 走向目标点时的期望速度：离目标近、或还没对准方向时自动减速，
     * 保证转弯半径不大于距离，不会绕着目标点一直转圈
     */
    private fun arriveSpeed(d: Float, angDiff: Float, maxSpd: Float, turnRate: Float): Float {
        val radius = maxSpd / turnRate
        var sp = maxSpd
        if (d < 2.5f * radius) sp = min(sp, 8f * dp + d * turnRate * 0.8f)
        val mis = abs(angDiff)
        if (mis > 0.8f) sp *= 1f - 0.6f * min(1f, (mis - 0.8f) / 1.5f)
        return sp
    }

    /** 兜底：位置跑出活动区域 m 以外时返回朝向中心的角度，否则返回 NaN */
    private fun strayAngle(x: Float, y: Float, m: Float): Float =
        if (x < area.left - m || x > area.right + m || y < area.top - m || y > area.bottom + m)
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
        spider.setKeys(list)
        if (autoArea && list.isNotEmpty()) {
            var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
            for (k in list) { l = min(l, k.left); t = min(t, k.top); r = max(r, k.right); b = max(b, k.bottom) }
            area.set(l - 6f * dp, t - 16f * dp, r + 6f * dp, b + 6f * dp)      // 只在按键区域活动
        }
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
                if (r.bottom - top >= centipedeLenDp * dp * 1.45f) cent += i
            }
            if (r.top >= 20f * dp) {                           // 背面（上边缘）外面要有空间
                backAll += i
                if (bot - r.top >= centipedeLenDp * dp * 1.45f) centB += i
            }
        }
        holeKeys = ants.toIntArray()
        holeKeysC = cent.toIntArray()
        backKeys = backAll.toIntArray()
        holeKeysB = centB.toIntArray()
        // 布局变了：正在钻洞的虫子原来的洞口已经不存在，淡出再重新出生，避免凭空冒出或卡住
        for (i in 0 until antCount) if (aClip[i] || aState[i] == A_EMERGE || aState[i] == A_BURROW) aVanish[i] = true
        if (cClip || cState == C_ENTER || cState == C_BURROW) cVanish = true
    }

    /** 第 i 个按键被虫子顶起的程度 0..1。可选：画键时 translate(0, -lift * 1.8f * dp) */
    fun keyLift(i: Int): Float = if (i in lift.indices) lift[i] else 0f

    /** 带方向的顶起量：正 = 底部被顶起（虫子从底部钻出），负 = 背面（上边缘）被顶起 */
    fun keyTilt(i: Int): Float =
        if (i in lift.indices) lift[i] * (if (liftBack[i]) -1f else 1f) else 0f

    /** 手指按下：附近蚂蚁疾跑，蜈蚣窜逃；正在被吃的蚂蚁获救 */
    fun onDown(px: Float, py: Float) {
        lastTouch = clock
        spider.onDown(px, py)
        for (k in creatures.indices) creatures[k].onTouch(px, py)
        snakeOnDown(px, py)
        for (i in 0 until antCount) {
            val st = aState[i]
            if (st == A_WAIT || st == A_EMERGE || st == A_BURROW || st == A_LEAVE || st == A_EATEN || st == A_STUCK) continue
            if (hypot(aX[i] - px, aY[i] - py) < 70f * dp) {
                if (st == A_RIDE || st == A_CLING) hopOff(i)
                flee(i, px, py)
                aDur[i] = rnd(1.6f, 2.6f)
            }
        }
        if (cState != C_WAIT && cState != C_LEAVE && cState != C_BURROW && cState != C_ENTER && cState != C_CAUGHT && cState != C_PANIC) {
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

    fun release() { enabled = false; spider.release() }

    /** 接入一个新物种（见 Species.kt 里的 Creature 接口和写法骨架） */
    fun addCreature(c: Creature) { if (!creatures.contains(c)) creatures.add(c) }
    fun removeCreature(c: Creature) { creatures.remove(c) }

    /**
     * 在 (px, py) 附近投下一小撮糖粒（最多同时 5 粒）。返回是否投成功（没有空槽位时返回 false）。
     * 蚂蚁闻到糖会提前从按键底下钻出来，一粒粒搬回洞里；久无人搬的糖粒 45 秒后淡出。
     * 由宿主决定什么时候调用，比如长按按键之间的空隙或键盘背景，不要和按键自己的长按冲突。
     */
    fun dropFood(px: Float, py: Float, count: Int = 5): Boolean {
        if (!enabled || !active || area.isEmpty) return false
        var placed = 0
        for (k in USER0 until CR) {
            if (placed >= count) break
            if (crAlive[k]) continue
            val ang = rnd(0f, TWO_PI)
            val d = rnd(0f, 9f) * dp
            crX[k] = (px + cos(ang) * d).coerceIn(area.left + 4f * dp, area.right - 4f * dp)
            crY[k] = (py + sin(ang) * d).coerceIn(area.top + 4f * dp, area.bottom - 4f * dp)
            crRot[k] = rnd(0f, 360f); crFade[k] = 0f; crCarrier[k] = -1
            crKind[k] = 1; crLife[k] = 45f; crAlive[k] = true
            placed++
        }
        return placed > 0
    }

    /** 当前还在地上的糖粒数量 */
    fun foodCount(): Int = userFood

    /** 该点是否在活动区域内、且不在任何按键上（按键之间的空隙）。宿主可用它决定要不要把这次长按当成投食 */
    fun isGap(x: Float, y: Float): Boolean = area.contains(x, y) && !onKeyAt(x, y)

    // ───────── 复位 / 出生 / 洞口 ─────────
    private fun park() {
        for (i in 0 until antCount) {
            aState[i] = A_WAIT; aTimer[i] = 0f; aDur[i] = 0.6f + i * 1.6f
            aCrumb[i] = -1; aPartner[i] = -1; aTarget[i] = -1
            aSeed[i] = Random.nextFloat() * TWO_PI
            aScale[i] = rnd(0.88f, 1.12f)
            aVar[i] = Random.nextInt(3)
            aClip[i] = false; aHoleA[i] = 0f; aEat[i] = 0f; aFade[i] = 1f; aVanish[i] = false; aFrantic[i] = false
        }
        for (k in 0 until CR) { crAlive[k] = false; crCarrier[k] = -1; crTimer[k] = 3f + 4f * k }
        for (k in 0 until P_N) pLife[k] = 0f
        for (k in 0 until S_N) sAge[k] = 99f
        cState = C_WAIT; cTimer = 0f; cDur = 2.5f; cClip = false; cHoleA = 0f; cVictim = -1
        cFade = 1f; cVanish = false; cStraightT = 0f; cTurnAcc = 0f
        cDrawFrom = 0; snState = S_WAIT; snTimer = 0f; snGap = rnd(12f, 25f); cFrantic = false
        blood.clear()
        cHealth = 1f; alarmT = 0f; cStuckT = 0f; cThrashT = 0f; cWebImmune = 0f
    }

    /** 洞口是否在蛇的那个方向上（要从蛇身边跑过去才能到），这种洞口逃命时不选 */
    private fun blockedBySnake(nx: Float, ny: Float, ax: Float, ay: Float, sx: Float, sy: Float): Boolean {
        val vx = ax - nx; val vy = ay - ny
        val wx = sx - nx; val wy = sy - ny
        val lv = hypot(vx, vy); val lw = hypot(wx, wy)
        if (lv < 1f || lw < 1f || lw > lv) return false
        return (vx * wx + vy * wy) / (lv * lw) > 0.75f
    }

    /** 选一个按键边缘作洞口：返回 key*2 + (1=背面/上边缘，0=底部/下边缘)；没有可用按键返回 -1。
     *  给了 avoidX/avoidY（蛇的位置）时，会避开离蛇太近、或者在蛇那个方向上的洞口 */
    private fun chooseEdge(bottomList: IntArray, backList: IntArray, nearX: Float, nearY: Float,
                           avoidX: Float = Float.NaN, avoidY: Float = 0f): Int {
        if (bottomList.isEmpty() && backList.isEmpty()) return -1
        if (nearX.isNaN()) {
            val back = backList.isNotEmpty() && (bottomList.isEmpty() || Random.nextFloat() < backChance)
            return if (back) backList[Random.nextInt(backList.size)] * 2 + 1
                   else bottomList[Random.nextInt(bottomList.size)] * 2
        }
        var best = -1
        var bd = Float.MAX_VALUE
        for (k in bottomList) {
            val r = keys[k]
            val ax = r.centerX(); val ay = r.bottom + 12f * dp
            if (!avoidX.isNaN() && (hypot(ax - avoidX, ay - avoidY) < 60f * dp ||
                    blockedBySnake(nearX, nearY, ax, ay, avoidX, avoidY))) continue
            val d = hypot(ax - nearX, ay - nearY)
            if (d < bd) { bd = d; best = k * 2 }
        }
        for (k in backList) {
            val r = keys[k]
            val ax = r.centerX(); val ay = r.top - 12f * dp
            if (!avoidX.isNaN() && (hypot(ax - avoidX, ay - avoidY) < 60f * dp ||
                    blockedBySnake(nearX, nearY, ax, ay, avoidX, avoidY))) continue
            val d = hypot(ax - nearX, ay - nearY)
            if (d < bd) { bd = d; best = k * 2 + 1 }
        }
        if (best < 0 && !avoidX.isNaN()) return chooseEdge(bottomList, backList, nearX, nearY)
        return best
    }

    private fun pickHole(i: Int, nearX: Float, avoidX: Float = Float.NaN, avoidY: Float = 0f) {
        val code = chooseEdge(holeKeys, backKeys, nearX, aY[i], avoidX, avoidY)
        if (code >= 0) {
            val idx = code shr 1
            val back = (code and 1) == 1
            val r = keys[idx]
            aHole[i].set(r)
            aHoleX[i] = r.left + r.width() * rnd(0.22f, 0.78f)
            aHoleY[i] = if (back) r.top else r.bottom
            aHoleAng[i] = if (back) -HALF_PI else HALF_PI
            aHoleKey[i] = idx
            aHoleBack[i] = back
        } else {
            aHole[i].set(area.left - 50f * dp, area.bottom, area.right + 50f * dp, area.bottom + 400f * dp)
            aHoleX[i] = rnd(area.left + 0.08f * area.width(), area.right - 0.08f * area.width())
            aHoleY[i] = area.bottom
            aHoleAng[i] = -HALF_PI
            aHoleKey[i] = -1
            aHoleBack[i] = false
        }
    }

    private fun pickCHole(nearX: Float, avoidX: Float = Float.NaN, avoidY: Float = 0f) {
        val code = chooseEdge(holeKeysC, holeKeysB, nearX, hy, avoidX, avoidY)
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
        aScale[i] = rnd(0.88f, 1.12f)
        aVar[i] = Random.nextInt(3)
        pickHole(i, Float.NaN)
        val u = antU(i)
        val dx = cos(aHoleAng[i]); val dy = sin(aHoleAng[i])
        aX[i] = aHoleX[i] - dx * (46f * u + 2f * dp)           // 刚好整只藏在按键底下
        aY[i] = aHoleY[i] - dy * (46f * u + 2f * dp)
        aAng[i] = aHoleAng[i]
        val hx3 = aX[i] + dx * 46f * u; val hy3 = aY[i] + dy * 46f * u
        val rx3 = aX[i] - dx * 54f * u; val ry3 = aY[i] - dy * 54f * u
        if (!aHole[i].contains(hx3, hy3) || !aHole[i].contains(rx3, ry3)) {   // 没完全藏好就不出来，避免凭空冒出
            aState[i] = A_WAIT; aTimer[i] = 0f; aDur[i] = 1.5f
            return
        }
        aFade[i] = 1f; aVanish[i] = false; aFrantic[i] = false
        aSpd[i] = 0f; aTurn[i] = 0f; aYaw[i] = 0f; aElev[i] = 0f; aGroom[i] = 0f
        aGait[i] = Random.nextFloat(); aRest[i] = 0f; aEat[i] = 0f
        aState[i] = A_EMERGE; aTimer[i] = 0f; aAge[i] = 0f; aClip[i] = true; aEmitT[i] = 0f
        aPeek[i] = rnd(0.6f, 1.1f)
        aLife[i] = rnd(FoodWeb.ANT.lifeMin, FoodWeb.ANT.lifeMax); aCd[i] = 2f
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
        cState = C_ENTER; cTimer = 0f; cAge = 0f; cLife = rnd(FoodWeb.CENTIPEDE.lifeMin, FoodWeb.CENTIPEDE.lifeMax); cCd = 3f
        cTarget = -1; cVictim = -1; cClip = true; cEmitT = 0f; cStraightT = 0f; cTurnAcc = 0f
        cHealth = 1f; cStuckT = 0f; cThrashT = 0f; cWebImmune = 0f
        layoutBody()
        for (k in 0 until N_TOT) {                              // 整条身体必须都在洞口范围内，否则放弃这次出生，稍后重试
            if (!cHole.contains(segX[k], segY[k])) {
                cState = C_WAIT; cTimer = 0f; cDur = 1.5f; cClip = false
                return
            }
        }
        cFade = 1f; cVanish = false; cDrawFrom = 0; cFrantic = false
        emit(cHoleX, cHoleY, 12, 0, cHoleAng, 2f, 70f * dp)
    }

    private fun spawnCrumb(k: Int) {
        crX[k] = rnd(area.left + 24f * dp, area.right - 24f * dp)
        crY[k] = rnd(area.top + 20f * dp, area.bottom - 40f * dp)
        crRot[k] = rnd(0f, 360f)
        crFade[k] = 0f
        crCarrier[k] = -1
        crKind[k] = 0
        crAlive[k] = true
    }

    // ───────── 粒子与血迹 ─────────
    private fun emit(x: Float, y: Float, n: Int, kind: Int, ang: Float, spread: Float, speed: Float) {
        repeat(n) {
            val i = pCur
            pCur = (pCur + 1) % P_N
            val a = ang + (Random.nextFloat() - 0.5f) * spread
            val sp = speed * rnd(0.4f, 1f)
            pX[i] = x; pY[i] = y
            pVx[i] = cos(a) * sp; pVy[i] = sin(a) * sp
            pLife[i] = 1f; pDecay[i] = 1f / rnd(0.5f, 1.1f)
            pKind[i] = kind
            if (kind == 0) { pSize[i] = rnd(0.7f, 1.5f) * dp; pCol[i] = soilCols[Random.nextInt(3)] }
            else { pSize[i] = rnd(0.6f, 1.6f) * dp; pCol[i] = bloodCols[Random.nextInt(2)] }
        }
    }

    private fun addStain(x: Float, y: Float, size: Float) {
        val k = sCur
        sCur = (sCur + 1) % S_N
        sX[k] = x; sY[k] = y; sSize[k] = size
        sRot[k] = rnd(0f, 360f); sAge[k] = 0f; sSeed[k] = rnd(0f, 6f)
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
        aTurn[i] = aTurn[i].coerceIn(-2.2f, 2.2f)                // 限制转弯速度，避免原地打转
        aAng[i] += aTurn[i] * dt
        val e = edgeAngle(aX[i], aY[i], 16f * dp)
        if (!e.isNaN()) aAng[i] = turnToward(aAng[i], e, 2.6f, dt)
    }

    /** 走向洞口外侧 12dp 处（离得近或没对准会自动减速），到达后返回 true */
    private fun approachHole(i: Int, dt: Float, maxSpd: Float): Boolean {
        val ax = aHoleX[i] + cos(aHoleAng[i]) * 12f * dp
        val ay = aHoleY[i] + sin(aHoleAng[i]) * 12f * dp
        val dx = ax - aX[i]; val dy = ay - aY[i]
        val want = atan2(dy, dx)
        val d = hypot(dx, dy)
        aAng[i] = turnToward(aAng[i], want, 3.5f, dt)
        aWant[i] = arriveSpeed(d, wrap(want - aAng[i]), maxSpd, 3.5f)
        return d < 8f * dp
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
            if (active && (aTimer[i] >= aDur[i] || (userFood > 0 && aTimer[i] > 1.5f + i * 0.4f))) spawnAnt(i)   // 闻到糖，提前钻出来
            return
        }
        if (st == A_EATEN) {                                   // 被叼住：位置由蜈蚣控制，这里只让腿乱蹬
            aSpd[i] = 28f * dp; aRest[i] = 0f; aGait[i] += 9f * dt
            return
        }
        if (aVanish[i]) {                                       // 洞口失效：淡出后回到待命，不会突然消失
            aFade[i] -= dt / 0.3f
            if (aFade[i] <= 0f) {
                aVanish[i] = false; aFade[i] = 1f; aClip[i] = false
                if (aCrumb[i] >= 0) dropCrumb(i)
                aState[i] = A_WAIT; aTimer[i] = 0f; aDur[i] = 1.5f
                return
            }
        }
        aTimer[i] += dt
        aAge[i] += dt
        aCd[i] = max(0f, aCd[i] - dt)
        val a0 = aAng[i]
        val u = antU(i)
        aWant[i] = 0f

        if (snState >= S_PROWL && snState <= S_LEAVE && st != A_EMERGE && st != A_BURROW && st != A_PANIC && st != A_STUCK) {
            val rad = if (snState == S_SWALLOW) 60f * dp else FoodWeb.ANT.senseDanger * dp
            if (snakeNear(aX[i], aY[i], rad) && Random.nextFloat() < 6f * dt) { startPanic(i); return }   // 约 0.15 秒的反应时间
        }

        if (spider.visible && spider.hunter &&
            (st == A_WALK || st == A_PAUSE || st == A_SEEK || st == A_CARRY) &&
            hypot(aX[i] - spider.posX, aY[i] - spider.posY) < 28f * dp && Random.nextFloat() < 1.5f * dt) {
            flee(i, spider.posX, spider.posY); return                  // 发现跳蛛 / 狼蛛靠近，逃
        }

        if (creatures.isNotEmpty() && (st == A_WALK || st == A_PAUSE || st == A_SEEK || st == A_CARRY)) {
            for (k in creatures.indices) {                             // 新物种只要"吃蚂蚁"，蚂蚁就会躲它
                val cr = creatures[k]
                if (!cr.alive || FoodWeb.ANT.id !in cr.species.prey) continue
                if (hypot(aX[i] - cr.x, aY[i] - cr.y) < 36f * dp && Random.nextFloat() < 2f * dt) {
                    flee(i, cr.x, cr.y); return
                }
            }
        }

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
            }
            A_WALK -> {
                aWant[i] = FoodWeb.ANT.walkSpd * dp
                wanderAnt(i, dt)
                if (aAge[i] > aLife[i]) startLeave(i)
                else if (clock - lastTouch > 1.2f) {
                    if (Random.nextFloat() < 0.16f * dt) startPause(i)
                    else if (aCd[i] <= 0f) {
                        val seekChance = if (userFood > 0) 3f else 0.8f
                        val senseRange = if (userFood > 0) 300f * dp else 130f * dp
                        if (Random.nextFloat() < seekChance * dt) {
                            val c = nearestCrumb(aX[i], aY[i], senseRange)
                            if (c >= 0) { aTarget[i] = c; aState[i] = A_SEEK; aTimer[i] = 0f }
                        }
                    }
                }
            }
            A_PAUSE -> {
                if (aKind[i] == 1) aAng[i] += 0.5f * sin(clock * 3f + aSeed[i]) * dt
                if (aTimer[i] >= aDur[i]) { aState[i] = A_WALK; aTimer[i] = 0f }
            }
            A_SEEK -> {
                val c = aTarget[i]
                if (c < 0 || !crAlive[c] || crCarrier[c] >= 0 || aTimer[i] > 12f) {
                    aState[i] = A_WALK; aTimer[i] = 0f
                } else {
                    val dx = crX[c] - aX[i]; val dy = crY[c] - aY[i]
                    val want = atan2(dy, dx)
                    val d = hypot(dx, dy)
                    aAng[i] = turnToward(aAng[i], want, 5f, dt)
                    aWant[i] = arriveSpeed(d, wrap(want - aAng[i]), 46f * dp, 5f)
                    if (d < 6f * dp) {
                        crCarrier[c] = i; aCrumb[i] = c
                        pickHole(i, aX[i])                         // 叼着食物走向最近的洞口
                        aState[i] = A_CARRY; aTimer[i] = 0f
                    }
                }
            }
            A_CARRY -> {
                if (approachHole(i, dt, 30f * dp)) { aState[i] = A_BURROW; aTimer[i] = 0f; aClip[i] = true }
                else if (aTimer[i] > 14f) { pickHole(i, aX[i]); aTimer[i] = 0f }          // 太久没到，换个洞口
            }
            A_LEAVE -> {
                if (approachHole(i, dt, 40f * dp)) { aState[i] = A_BURROW; aTimer[i] = 0f; aClip[i] = true }
                else if (aTimer[i] > 14f) { pickHole(i, aX[i]); aTimer[i] = 0f }
            }
            A_BURROW -> {
                aWant[i] = if (aFrantic[i]) 55f * dp else 20f * dp
                val tdx = aHoleX[i] - cos(aHoleAng[i]) * 30f * dp - aX[i]
                val tdy = aHoleY[i] - sin(aHoleAng[i]) * 30f * dp - aY[i]
                aAng[i] = turnToward(aAng[i], atan2(tdy, tdx), 6f, dt)      // 朝洞里深处走，偏了也能修正
                if (aTimer[i] > 6f) {                                       // 兜底：钻不进去就放弃
                    if (aCrumb[i] >= 0) dropCrumb(i)
                    aClip[i] = false; aState[i] = A_WALK; aTimer[i] = 0f
                }
                aEmitT[i] -= dt
                if (aEmitT[i] <= 0f) { aEmitT[i] = 0.14f; emit(aHoleX[i], aHoleY[i], 2, 0, aHoleAng[i], 1.6f, 45f * dp) }
                val rx = aX[i] - cos(aAng[i]) * 54f * u
                val ry = aY[i] - sin(aAng[i]) * 54f * u
                val hx2 = aX[i] + cos(aAng[i]) * 46f * u
                val hy2 = aY[i] + sin(aAng[i]) * 46f * u
                if (aState[i] == A_BURROW && aHole[i].contains(rx, ry) && aHole[i].contains(hx2, hy2)) {   // 头尾都进去了才算                   // 整只钻进去了
                    val c = aCrumb[i]
                    if (c >= 0) { crAlive[c] = false; crCarrier[c] = -1; crTimer[c] = rnd(6f, 12f) }
                    aCrumb[i] = -1
                    aClip[i] = false
                    aState[i] = A_WAIT; aTimer[i] = 0f; aDur[i] = if (aFrantic[i]) rnd(8f, 14f) else rnd(5f, 12f)
                    aFrantic[i] = false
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
            A_PANIC -> {                                         // 疯狂逃跑：高速、乱窜、直奔最近且不经过蛇的洞口
                val ax = aHoleX[i] + cos(aHoleAng[i]) * 12f * dp
                val ay = aHoleY[i] + sin(aHoleAng[i]) * 12f * dp
                val dx = ax - aX[i]; val dy = ay - aY[i]
                val want = atan2(dy, dx)
                val d = hypot(dx, dy)
                aAng[i] = turnToward(aAng[i], want, 8f, dt)
                aAng[i] += ((Random.nextFloat() - 0.5f) * 8f + 0.6f * sin(clock * 21f + aSeed[i])) * dt
                aWant[i] = arriveSpeed(d, wrap(want - aAng[i]), FoodWeb.ANT.fleeSpd * dp * (0.9f + 0.2f * sin(clock * 17f + aSeed[i])), 8f)
                if (d < 8f * dp) { aState[i] = A_BURROW; aTimer[i] = 0f; aClip[i] = true }
                else if (aTimer[i] > 7f) { aFrantic[i] = false; aState[i] = A_WALK; aTimer[i] = 0f; aCd[i] = 4f }   // 跑不到洞口就放弃
            }
            A_ATTACK -> {                                        // 群起攻击：冲向蜈蚣身体
                if (cState == C_WAIT || cState == C_DYING || cState == C_BURROW || cState == C_CAUGHT || cClip || aTimer[i] > 8f) {
                    aState[i] = A_WALK; aTimer[i] = 0f; aCd[i] = 3f
                } else {
                    var bestK = 2
                    var bd = Float.MAX_VALUE
                    for (k in 2 until N_SEG - 1) {
                        val d = hypot(aX[i] - segX[k], aY[i] - segY[k])
                        if (d < bd) { bd = d; bestK = k }
                    }
                    val want = atan2(segY[bestK] - aY[i], segX[bestK] - aX[i])
                    aAng[i] = turnToward(aAng[i], want, 6f, dt)
                    aWant[i] = arriveSpeed(bd, wrap(want - aAng[i]), 62f * dp, 6f)
                    if (bd < 9f * dp) {
                        aState[i] = A_CLING; aTimer[i] = 0f
                        aRideF[i] = bestK.toFloat(); aRideLat[i] = (if (Random.nextBoolean()) 1f else -1f) * 4.5f * dp
                    }
                }
            }
            A_CLING -> clingAnt(i, dt)
            A_STUCK -> {                                         // 粘在蛛网上挣扎，等蜘蛛来
                if (Random.nextFloat() < 1.5f * dt) spider.shakeWeb()
                aWant[i] = 0f
                aAng[i] += (Random.nextFloat() - 0.5f) * 14f * dt
                aGait[i] += 11f * dt
                if (aTimer[i] > 25f || (aTimer[i] > 3f && !spider.webCatches(aX[i], aY[i]))) { aState[i] = A_WALK; aTimer[i] = 0f; aCd[i] = 4f }     // 兜底：没人来就挣脱
            }
            A_RIDE -> rideAnt(i, dt)
        }

        if (aState[i] == A_WALK || aState[i] == A_SEEK || aState[i] == A_CARRY || aState[i] == A_LEAVE ||
            aState[i] == A_FLEE || aState[i] == A_PANIC) {
            gatherRep(aX[i], aY[i], i, 24f * dp, false, true, true)           // 蜈蚣和蛇：远远绕开
            addCreatureRep(aX[i], aY[i], 24f * dp)                             // 壁虎等新物种也绕开
            var vx = repX; var vy = repY
            gatherRep(aX[i], aY[i], i, 12f * dp, true, false, false)           // 其他蚂蚁：近处错开
            vx += repX * 0.6f; vy += repY * 0.6f
            aAng[i] = steerAround(aAng[i], vx, vy, 5f, dt)
        }
        if (aState[i] == A_FLEE || aState[i] == A_SEEK || aState[i] == A_CARRY ||
            aState[i] == A_WALK || aState[i] == A_PAUSE) {
            val sa = strayAngle(aX[i], aY[i], 8f * dp)
            if (!sa.isNaN()) aAng[i] = turnToward(aAng[i], sa, 6f, dt)      // 兜底：跑出活动区域就掉头回来
        }
        if (aState[i] != A_RIDE && aState[i] != A_CLING && aState[i] != A_WAIT) {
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
        if (aState[i] == A_STUCK) aRest[i] = 0f                    // 挣扎时腿不停地蹬
        val yawRate = wrap(aAng[i] - a0) / max(dt, 0.001f)
        aYaw[i] += (yawRate * 0.12f - aYaw[i]) * min(1f, 8f * dt)
        val groomT = if (aState[i] == A_PAUSE && aKind[i] == 0) 1f else 0f
        aGroom[i] += (groomT - aGroom[i]) * min(1f, 8f * dt)
    }

    // ───────── 蜈蚣行为 ─────────
    private fun nearestAntTo(x: Float, y: Float, r: Float): Int {
        var best = -1
        var bd = r
        for (i in 0 until antCount) {
            val st = aState[i]
            if ((st < A_WALK || st > A_MEET) && st != A_ATTACK) continue
            val d = hypot(aX[i] - x, aY[i] - y)
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    private fun tryHunt(dt: Float) {
        if (cCd > 0f || clock - lastTouch < 1.0f || snState != S_WAIT) return
        if (Random.nextFloat() < 0.4f * dt) {
            val t = nearestAntTo(hx, hy, FoodWeb.CENTIPEDE.senseFood * dp)
            if (t >= 0) { cTarget = t; cState = C_HUNT; cTimer = 0f }
        }
    }

    private fun crawlSteer(dt: Float) {
        if (cStraightT > 0f) {                                  // 防打转：强制直走一小段，只允许朝活动区域内转
            val e0 = edgeAngle(hx, hy, 34f * dp)
            if (!e0.isNaN()) cAng = turnToward(cAng, e0, 1.2f, dt)
            return
        }
        cTurn += ((Random.nextFloat() - 0.5f) * 6f - cTurn * 2f) * dt
        cTurn = cTurn.coerceIn(-0.8f, 0.8f)                     // 体长 74dp，转得太急会头尾相连
        val und = 0.6f * sin(clock * 2.3f) * (cSpd / (36f * dp)).coerceIn(0f, 1.3f)
        cAng += (cTurn + und) * dt
        val e = edgeAngle(hx, hy, 34f * dp)
        if (!e.isNaN()) cAng = turnToward(cAng, e, 1.4f, dt)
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
        val segPx = centipedeLenDp * dp * cScaleK / N_SEG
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
        if (aCrumb[t] >= 0) dropCrumb(t)
        aState[t] = A_EATEN; aEat[t] = 0f; aTimer[t] = 0f; aPartner[t] = -1
        alarmT = 12f                                           // 同伴被吃，释放警报信息素
        cVictim = t
        cState = C_EAT; cTimer = 0f; cEatDur = rnd(2.0f, 2.8f); cEmitT = 0f
        cCoilDir = if (Random.nextBoolean()) 1f else -1f
        cSpd = 0f
        if (bloodOn()) {                                    // 鲜血喷溅
            blood.splash(heldX(), heldY(), (8 + 24f * gore).toInt(), cAng, 2.6f, 190f * dp)
            blood.stain(heldX(), heldY(), 7f * dp * (0.7f + 0.6f * gore))
        }
    }

    private fun finishEat(v: Int) {
        aState[v] = A_WAIT; aTimer[v] = 0f
        aDur[v] = antRecoverSec + rnd(0f, 4f)                  // 自动恢复：到时间从按键下面重新钻出来
        aEat[v] = 0f; aClip[v] = false
        if (bloodOn()) blood.stain(heldX(), heldY(), 11f * dp)
        cVictim = -1
        cState = C_PAUSE; cTimer = 0f; cDur = 1.2f; cCd = 8f
    }

    private fun releaseVictim(px: Float, py: Float) {
        val v = cVictim
        cVictim = -1
        if (v >= 0 && aState[v] == A_EATEN) {                  // 手指一按，蜈蚣松口，蚂蚁逃走
            aEat[v] = 0f
            aState[v] = A_FLEE; aTimer[v] = 0f; aDur[v] = rnd(1.4f, 2.2f)
            aFleeAng[v] = atan2(aY[v] - py, aX[v] - px)
            aCd[v] = 6f
        }
    }

    private fun updateCentipede(dt: Float) {
        if (cState == C_WAIT) {
            cTimer += dt
            if (centipedeEnabled && active && cTimer >= cDur) spawnCentipede()
            return
        }
        if (cVanish) {                                          // 洞口失效：淡出后回到待命，不会突然消失
            cFade -= dt / 0.3f
            if (cFade <= 0f) { cVanish = false; cFade = 1f; cClip = false; cState = C_WAIT; cTimer = 0f; cDur = 1.5f; return }
        }
        cTimer += dt
        cAge += dt
        cCd = max(0f, cCd - dt)
        val a0 = cAng
        cWant = 0f
        val u = cenU()
        var cn = 0
        for (i in 0 until antCount) if (aState[i] == A_CLING) cn++
        clingN = cn
        if (cn == 0 && cState != C_DYING) cHealth = min(1f, cHealth + 0.03f * dt)
        if (cState == C_CAUGHT) { updateCaught(dt); return }
        if (cState != C_DYING) {
            if (cHealth <= 0f) startDying()
            else if (clingN > 0) {
                cThrashCd -= dt
                if (cThrashCd <= 0f) {                               // 周期性地猛甩身体，把咬在身上的蚂蚁甩掉几只
                    cThrashCd = rnd(1.0f, 1.8f); cThrashT = 0.45f
                    for (i in 0 until antCount) if (aState[i] == A_CLING && Random.nextFloat() < 0.35f) flingAnt(i)
                }
                if ((clingN >= 3 || cHealth < 0.6f) && cState != C_PANIC && cState != C_BURROW && cState != C_ENTER &&
                    cState != C_LEAVE && cState != C_EAT) startCentiPanicFromAnts()
            }
        }
        if (cThrashT > 0f) { cThrashT -= dt; cAng += 3.2f * sin(clock * 22f) * dt }
        if (snState >= S_PROWL && snState <= S_LEAVE &&
            (cState == C_CRAWL || cState == C_PAUSE || cState == C_HUNT || cState == C_STRIKE ||
             cState == C_SCARED || cState == C_EAT) && snakeNear(hx, hy, FoodWeb.CENTIPEDE.senseDanger * dp)) {
            val rate = if (snState == S_STRIKE) 5f else if (cState == C_PAUSE) 0.25f
                       else if (cState == C_HUNT || cState == C_EAT) 0.3f else 0.55f     // 发呆时反应慢，会被蛇偷袭
            if (Random.nextFloat() < rate * dt) startCentiPanic()
        }

        when (cState) {
            C_ENTER -> {
                val peeking = cTimer < 0.9f                        // 先探出触角、头部张望，再爬出来
                cWant = if (peeking) 6f * dp else 40f * dp
                cAng = turnToward(cAng, cHoleAng + 0.2f * sin(clock * 1.6f), 2.5f, dt)
                cEmitT -= dt
                if (!peeking && cEmitT <= 0f) { cEmitT = 0.16f; emit(cHoleX, cHoleY, 2, 0, cHoleAng, 1.6f, 50f * dp) }
                val past = (hx - cHoleX) * cos(cHoleAng) + (hy - cHoleY) * sin(cHoleAng)
                if (past > 18f * dp) { cState = C_CRAWL; cTimer = 0f }
            }
            C_CRAWL -> {
                cWant = FoodWeb.CENTIPEDE.walkSpd * dp
                if (cClip) cAng = turnToward(cAng, cHoleAng, 3f, dt) else crawlSteer(dt)   // 身体还没完全爬出来时先直走
                if (cAge > cLife) { pickCHole(hx); cState = C_LEAVE; cTimer = 0f }
                else if (clock - lastTouch > 1.0f && Random.nextFloat() < 0.1f * dt) {
                    cState = C_PAUSE; cTimer = 0f; cDur = rnd(1.6f, 3.6f)
                } else tryHunt(dt)
            }
            C_PAUSE -> {
                if (cTimer >= cDur) { cState = C_CRAWL; cTimer = 0f } else tryHunt(dt)
            }
            C_HUNT -> {
                val t = cTarget
                if (t < 0 || cTimer > 4.2f || (aState[t] < A_WALK || aState[t] > A_FLEE) && aState[t] != A_ATTACK && aState[t] != A_CLING) {
                    cState = C_CRAWL; cTimer = 0f; cCd = 4f
                } else {
                    val dx = aX[t] - hx; val dy = aY[t] - hy
                    val want = atan2(dy, dx)
                    val d = hypot(dx, dy)
                    cAng = turnToward(cAng, want, 4.5f, dt)
                    cAng += 0.5f * sin(clock * 6f) * dt
                    cWant = arriveSpeed(d, wrap(want - cAng), 80f * dp, 4.5f)     // 靠近时减速，转弯半径够小，不会绕圈
                    if (d < 15f * dp) {
                        if (decideEat(t)) startEat(t)                   // 抓住了
                        else {                                                  // 扑空，蚂蚁闪开
                            cState = C_STRIKE; cTimer = 0f; cSpd = 110f * dp
                            flee(t, hx, hy)
                        }
                    }
                }
            }
            C_STRIKE -> {
                if (cTimer >= 0.5f) { cState = C_PAUSE; cTimer = 0f; cDur = rnd(0.8f, 1.6f); cCd = 5f }
            }
            C_EAT -> {
                val v = cVictim
                if (v < 0 || aState[v] != A_EATEN) {
                    cState = C_PAUSE; cTimer = 0f; cDur = 1f; cCd = 6f; cVictim = -1
                } else {
                    cWant = 14f * dp
                    cAng += cCoilDir * 1.7f * dt
                    cEmitT -= dt
                    if (cEmitT <= 0f) {
                        cEmitT = 0.3f
                        if (bloodOn()) blood.splash(heldX(), heldY(), 4, cAng, 2.8f, 80f * dp)
                    }
                    aEat[v] = min(1f, cTimer / cEatDur)
                    aX[v] = heldX(); aY[v] = heldY()
                    aAng[v] = cAng + HALF_PI + 0.45f * sin(clock * 17f) * (1f - aEat[v])   // 挣扎
                    if (cTimer >= cEatDur) finishEat(v)
                }
            }
            C_SCARED -> {
                cWant = 125f * dp
                val e = edgeAngle(hx, hy, 30f * dp)
                if (!e.isNaN()) cScaredAng = e
                cAng = turnToward(cAng, cScaredAng + 0.5f * sin(clock * 8f), 10f, dt)
                if (cTimer >= 1.1f) { cState = C_CRAWL; cTimer = 0f }
            }
            C_DYING -> {                                         // 倒在地上不动，蚂蚁继续啃，最后淡出
                cWant = 0f
                if (cTimer > 2f) cFade = max(0f, cFade - dt / 1.2f)
                if (cTimer >= 3.4f) finishDying()
            }
            C_PANIC -> {                                         // 疯狂逃跑：高速、身体扭动、直奔不经过蛇的洞口
                val ax = cHoleX + cos(cHoleAng) * 18f * dp
                val ay = cHoleY + sin(cHoleAng) * 18f * dp
                val dx = ax - hx; val dy = ay - hy
                val want = atan2(dy, dx)
                val d = hypot(dx, dy)
                cAng = turnToward(cAng, want, 6f, dt)
                cAng += 1.0f * sin(clock * 13f) * dt
                cWant = arriveSpeed(d, wrap(want - cAng), FoodWeb.CENTIPEDE.fleeSpd * dp, 6f)
                if (d < 14f * dp) { cState = C_BURROW; cTimer = 0f; cClip = true }
                else if (cTimer > 7f) { cFrantic = false; cState = C_CRAWL; cTimer = 0f }
            }
            C_LEAVE -> {
                val ax = cHoleX + cos(cHoleAng) * 18f * dp
                val ay = cHoleY + sin(cHoleAng) * 18f * dp
                val dx = ax - hx; val dy = ay - hy
                val want = atan2(dy, dx)
                val d = hypot(dx, dy)
                cAng = turnToward(cAng, want, 2.5f, dt)
                cWant = arriveSpeed(d, wrap(want - cAng), 40f * dp, 2.5f)    // 这里以前会绕着洞口一直转圈
                if (d < 14f * dp) { cState = C_BURROW; cTimer = 0f; cClip = true }
                else if (cTimer > 14f) { pickCHole(hx); cTimer = 0f }       // 太久没到，换个洞口
            }
            C_BURROW -> {
                cWant = if (cFrantic) 90f * dp else 36f * dp
                val tdx = cHoleX - cos(cHoleAng) * 60f * dp - hx
                val tdy = cHoleY - sin(cHoleAng) * 60f * dp - hy
                cAng = turnToward(cAng, atan2(tdy, tdx), 4f, dt)        // 朝洞里深处走，偏了也能修正
                if (cTimer > 10f) { cClip = false; cState = C_CRAWL; cTimer = 0f }   // 兜底：钻不进去就放弃
                cEmitT -= dt
                if (cEmitT <= 0f) { cEmitT = 0.16f; emit(cHoleX, cHoleY, 2, 0, cHoleAng, 1.6f, 50f * dp) }
                var allIn = true
                for (k in 0 until N_TOT) if (!cHole.contains(segX[k], segY[k])) { allIn = false; break }
                if (cState == C_BURROW && allIn) {                         // 每一节都进去了才算，不会只剩半条突然消失      // 整条都钻进去了
                    cState = C_WAIT; cTimer = 0f; cDur = if (cFrantic) rnd(14f, 22f) else rnd(8f, 16f); cClip = false
                    cFrantic = false
                }
            }
        }

        if (snState != S_WAIT && (cState == C_CRAWL || cState == C_PAUSE || cState == C_HUNT ||
                cState == C_SCARED || cState == C_PANIC)) {
            gatherRep(hx, hy, -1, 30f * dp, false, false, true)               // 绕开蛇身
            addCreatureRep(hx, hy, 30f * dp)
            cAng = steerAround(cAng, repX, repY, 3f, dt)
        }
        if (!cClip && cState != C_ENTER && cState != C_BURROW && cState != C_LEAVE) {   // 兜底：跑出活动区域就掉头
            val sa = strayAngle(hx, hy, 12f * dp)
            if (!sa.isNaN()) cAng = turnToward(cAng, sa, 3f, dt)
        }
        // 限制最小转弯半径（约 16dp）：体长 74dp，转得更急头尾就会相连打转
        val maxTurn = (cSpd / (16f * dp)).coerceIn(0.4f, 8f)
        cAng = a0 + wrap(cAng - a0).coerceIn(-maxTurn * dt, maxTurn * dt)
        // 防打转：累计转角过大，或头碰到自己的身体时，强制直走一小段
        cTurnAcc = cTurnAcc * (1f - 0.25f * dt) + wrap(cAng - a0)
        var hitK = -1
        if (cState != C_ENTER && cState != C_BURROW && cState != C_EAT) {
            for (k in 8 until N_SEG step 2) {
                if (hypot(hx - segX[k], hy - segY[k]) < 9f * dp) { hitK = k; break }
            }
        }
        if (hitK >= 0) cAng = turnToward(cAng, atan2(hy - segY[hitK], hx - segX[hitK]), 3f, dt)
        if (cStraightT <= 0f && (abs(cTurnAcc) > 4.2f || hitK >= 0)) { cStraightT = 2.2f; cTurnAcc = 0f }
        cStraightT = max(0f, cStraightT - dt)
        if (cStuckT > 0f) {                                       // 被蛛网粘住：挣扎、几乎走不动，最后把网扯破一块
            cStuckT -= dt
            cWant *= 0.15f
            cAng += 1.2f * sin(clock * 18f) * dt
            spider.shakeWeb()
            if (cStuckT <= 0f) { spider.damageWeb(0.5f); cWebImmune = 6f }
        } else {
            cWebImmune = max(0f, cWebImmune - dt)
            if (cWebImmune <= 0f && !cClip && (cState == C_CRAWL || cState == C_PAUSE || cState == C_HUNT ||
                    cState == C_SCARED || cState == C_PANIC) && spider.webCatches(hx, hy)) {
                cStuckT = rnd(2.5f, 5f); spider.shakeWeb()
            }
        }
        cSpd += (cWant - cSpd) * min(1f, (if (cState == C_SCARED) 12f else 4f) * dt)
        if (!cClip && cSpd > 5f * dp && cState != C_EAT && cState != C_DYING && cStuckT <= 0f)
            cAng += 0.9f * sin(clock * 7f) * min(1.5f, cSpd / (FoodWeb.CENTIPEDE.walkSpd * dp)) * dt
        hx += cos(cAng) * cSpd * dt
        hy += sin(cAng) * cSpd * dt
        pushTrail()
        layoutBody()
        if (cClip && cState != C_BURROW && !cHole.contains(segX[N_TOT - 1], segY[N_TOT - 1])) cClip = false

        cGait += min(if (cFrantic) 8.5f else 5.5f, cSpd / u * C_BETA / (2f * C_S)) * dt
        cRest += ((if (cSpd < 3f * dp) 1f else 0f) - cRest) * min(1f, 5f * dt)
        cYaw += (wrap(cAng - a0) / max(dt, 0.001f) * 0.1f - cYaw) * min(1f, 6f * dt)
        val jawT = if (cState == C_STRIKE) 1f
                   else if (cState == C_HUNT) (if (cTarget >= 0 && hypot(aX[cTarget] - hx, aY[cTarget] - hy) > 40f * dp) 0.3f else 1f)
                   else if (cState == C_EAT) 0.65f + 0.35f * sin(clock * 9f)     // 咀嚼
                   else 0.12f
        cJaw += (jawT - cJaw) * min(1f, 8f * dt)

        for (k in 0 until N_SEG) {
            val t = if (onKeyAt(segX[k], segY[k])) 1f else 0f
            segE[k] += (t - segE[k]) * min(1f, 9f * dt)
        }
    }

    // ───────── 小蛇 ─────────
    private fun snakeNear(x: Float, y: Float, r: Float): Boolean {
        if (snState < S_PROWL || snState > S_LEAVE) return false
        if (hypot(snX[0] - x, snY[0] - y) < r) return true
        var k = 3
        while (k < 14) {
            if (hypot(snX[k] - x, snY[k] - y) < r * 0.7f) return true
            k += 3
        }
        return false
    }

    private fun centipedeTargetable(): Boolean = !cClip && (cState == C_CRAWL || cState == C_PAUSE ||
        cState == C_HUNT || cState == C_STRIKE || cState == C_SCARED || cState == C_EAT || cState == C_PANIC)

    private fun pushSnakeTrail() {
        val ds = TRAIL_STEP_DP * dp
        val dx = snHx - snTLastX; val dy = snHy - snTLastY
        val d = hypot(dx, dy)
        if (d < ds) return
        val n = min((d / ds).toInt(), 8)
        for (s in 1..n) {
            snTNew = (snTNew + 1) % TRAIL_N
            snTx[snTNew] = snTLastX + dx / d * ds * s
            snTy[snTNew] = snTLastY + dy / d * ds * s
        }
        snTLastX += dx / d * ds * n
        snTLastY += dy / d * ds * n
    }

    /** 沿轨迹往回量，等距放置蛇身各节：蛇身严格沿着头走过的路径，才有真实的蛇行轨迹 */
    private fun layoutSnake() {
        val segPx = snakeLenDp * dp * snScaleK / N_SN
        snX[0] = snHx; snY[0] = snHy
        var px = snHx; var py = snHy
        var idx = snTNew
        var k = 1
        var remain = segPx
        var steps = 0
        while (k < N_SN && steps < TRAIL_N) {
            val qx = snTx[idx]; val qy = snTy[idx]
            var d = hypot(qx - px, qy - py)
            while (k < N_SN && d >= remain && d > 0.0001f) {
                val t = remain / d
                px += (qx - px) * t; py += (qy - py) * t
                snX[k] = px; snY[k] = py
                k++
                remain = segPx
                d = hypot(qx - px, qy - py)
            }
            remain -= d
            px = qx; py = qy
            idx = (idx - 1 + TRAIL_N) % TRAIL_N
            steps++
        }
        while (k < N_SN) {
            snX[k] = snX[k - 1] - cos(snAng) * segPx
            snY[k] = snY[k - 1] - sin(snAng) * segPx
            k++
        }
        for (j in 0 until N_SN) {
            val p = max(j - 1, 0); val n = min(j + 1, N_SN - 1)
            snA[j] = atan2(snY[p] - snY[n], snX[p] - snX[n])
        }
        snA[0] = snAng
    }

    private fun spawnSnake() {
        snSkin = recOf(FoodWeb.SNAKE, "snake")?.let { SnakeSkin.random(Random(it.lookSeed)) } ?: SnakeSkin.random()   // 有档案就用外观种子，同一条蛇每次长得一样
        snSide = if (Random.nextFloat() < 0.5f) 1 else -1
        snHx = if (snSide > 0) area.left - 8f * dp else area.right + 8f * dp
        snHy = rnd(area.top + 0.3f * area.height(), area.bottom - 30f * dp)
        snAng = if (snSide > 0) 0f else PI_F
        val ds = TRAIL_STEP_DP * dp
        for (j in 0 until TRAIL_N) {                             // 身体先排在屏幕外，随后一节节爬进来
            val idx = TRAIL_N - 1 - j
            snTx[idx] = snHx - cos(snAng) * j * ds
            snTy[idx] = snHy - sin(snAng) * j * ds
        }
        snTNew = TRAIL_N - 1; snTLastX = snHx; snTLastY = snHy
        snSpd = 0f; snPhase = rnd(0f, 6f); snMouth = 0f; snSw = 0f; snTurn = 0f
        snState = S_ENTER; snTimer = 0f; snAge = 0f; snLife = rnd(FoodWeb.SNAKE.lifeMin, FoodWeb.SNAKE.lifeMax); snCd = 0f
        snStartled = false; snPauseT = 0f; snElev = 0f
        layoutSnake()
    }

    private fun startSnakeLeave(startled: Boolean) {
        snState = S_LEAVE; snTimer = 0f; snStartled = startled
        if (startled) snSpd = max(snSpd, 80f * dp)
    }

    /** 咬住蜈蚣：蜈蚣被叼在嘴里，开始吞咽 */
    private fun grabCentipede() {
        if (cState == C_EAT) releaseVictim(snHx, snHy)
        cState = C_CAUGHT; cTimer = 0f; cTarget = -1; cDrawFrom = 1; cEmitT = 0f
        cClip = false
        snState = S_SWALLOW; snTimer = 0f; snSw = 0f; snSwDur = rnd(6f, 8f)
        if (bloodOn()) {
            val mx = snHx + cos(snAng) * 7f * dp; val my = snHy + sin(snAng) * 7f * dp
            blood.splash(mx, my, 34, snAng + PI_F, 2.2f, 200f * dp)
            blood.stain(mx, my, 10f * dp)
        }
    }

    private fun finishSwallow() {
        if (bloodOn()) blood.stain(snHx + cos(snAng) * 7f * dp, snHy + sin(snAng) * 7f * dp, 15f * dp)
        cState = C_WAIT; cTimer = 0f; cDur = centipedeRecoverSec + rnd(0f, 8f)    // 蜈蚣被吃后过一阵再从按键下钻出来
        cDrawFrom = 0; cClip = false
        snState = S_DIGEST; snTimer = 0f
    }

    private fun snakeOnDown(px: Float, py: Float) {
        if (snState != S_PROWL && snState != S_STALK && snState != S_ENTER && snState != S_RECOIL) return
        var near = false
        var k = 0
        while (k < N_SN) {
            if (hypot(snX[k] - px, snY[k] - py) < 70f * dp) { near = true; break }
            k += 4
        }
        if (near) { snMouth = 1f; startSnakeLeave(true) }        // 被手指吓到，张嘴嘶一下，然后快速溜走
    }

    private fun updateSnake(dt: Float) {
        if (snState == S_WAIT) {
            snTimer += dt
            val visible = cState == C_CRAWL || cState == C_PAUSE || cState == C_HUNT || cState == C_STRIKE
            if (snakeEnabled && active && centipedeEnabled && snTimer >= snGap && visible && !cClip) spawnSnake()
            return
        }
        snTimer += dt
        snAge += dt
        snCd = max(0f, snCd - dt)
        snPhase += 5.5f * dt
        snWant = 0f
        var wave = 0f
        var mouthT = 0f
        snFlickCd -= dt
        if (snFlickCd <= 0f) {                                   // 吐信：伸出再收回，约 0.4 秒
            snFlick = 0.4f
            snFlickCd = rnd(0.8f, 2.2f) * (if (snState == S_STALK) 0.4f else 1f)
        }
        if (snFlick > 0f) snFlick = max(0f, snFlick - dt)
        val onKey = onKeyAt(snX[12], snY[12])
        snElev += ((if (onKey) 1f else 0f) - snElev) * min(1f, 6f * dt)

        when (snState) {
            S_ENTER -> {
                snWant = 55f * dp; wave = 0.5f
                val inside = if (snSide > 0) snHx > area.left + 16f * dp else snHx < area.right - 16f * dp
                if (inside) { snState = S_PROWL; snTimer = 0f }
            }
            S_PROWL -> {
                snWant = FoodWeb.SNAKE.walkSpd * dp; wave = 1f
                snTurn += ((Random.nextFloat() - 0.5f) * 6f - snTurn * 1.8f) * dt
                snTurn = snTurn.coerceIn(-1f, 1f)
                snAng += snTurn * dt
                val e = edgeAngle(snHx, snHy, 32f * dp)
                val tgt = snCd <= 0f && centipedeTargetable()
                if (tgt) {                                       // 发现蜈蚣：朝它游去
                    val dx = segX[0] - snHx; val dy = segY[0] - snHy
                    val d = hypot(dx, dy)
                    if (d < FoodWeb.SNAKE.senseFood * dp) {
                        snAng = turnToward(snAng, atan2(dy, dx), 1.8f, dt)
                        snWant = 46f * dp
                    }
                    if (d < 80f * dp) { snState = S_STALK; snTimer = 0f }
                } else if (!e.isNaN()) snAng = turnToward(snAng, e, 1.8f, dt)
                if (snAge > snLife && !tgt) startSnakeLeave(false)
            }
            S_STALK -> {                                         // 潜行：放慢、身体蜷成 S 形，蓄势
                wave = 1.7f; snWant = 26f * dp
                if (!centipedeTargetable()) { snState = S_PROWL; snTimer = 0f; snCd = 4f }
                else {
                    val dx = segX[0] - snHx; val dy = segY[0] - snHy
                    val d = hypot(dx, dy)
                    val want = atan2(dy, dx)
                    snAng = turnToward(snAng, want, 2.6f, dt)
                    if (cState == C_SCARED || cState == C_PANIC) { snWant = 90f * dp; wave = 0.9f }    // 它跑了，追
                    if (d < 52f * dp && abs(wrap(want - snAng)) < 0.5f) {
                        snState = S_STRIKE; snTimer = 0f; snStrikeHit = false; snSpd = 230f * dp
                    } else if (snTimer > 7f) { snState = S_RECOIL; snTimer = 0f; snCd = 7f }    // 追不上，放弃
                }
            }
            S_STRIKE -> {                                        // 扑击：伸直身体、张嘴猛冲
                snWant = 230f * dp; mouthT = 1f
                val tx2 = segX[0] + cos(cAng) * cSpd * 0.12f
                val ty2 = segY[0] + sin(cAng) * cSpd * 0.12f
                snAng = turnToward(snAng, atan2(ty2 - snHy, tx2 - snHx), 14f, dt)
                if (!snStrikeHit && centipedeTargetable()) {
                    val mx = snHx + cos(snAng) * 5f * dp; val my = snHy + sin(snAng) * 5f * dp
                    var hit = false
                    for (k in 0..3) if (hypot(segX[k] - mx, segY[k] - my) < 8f * dp) hit = true
                    if (hit) {
                        snStrikeHit = true
                        if (decideCatch()) grabCentipede()
                    }
                }
                if (snState == S_STRIKE && snTimer >= 0.3f) { snState = S_RECOIL; snTimer = 0f; snCd = 7f }
            }
            S_RECOIL -> {                                        // 扑空后收势
                snWant = 5f * dp; wave = 1.2f
                if (snTimer > 1f) { snState = S_PROWL; snTimer = 0f }
            }
            S_SWALLOW -> {                                       // 吞咽：一吞一停，蜈蚣逐节被拉进嘴里
                wave = 0.4f
                val pull = (clock * 0.9f) % 1f < 0.55f
                if (pull) snSw += dt / (snSwDur * 0.55f)
                mouthT = if (pull) 0.9f else 0.35f
                if (snSw >= 1f) finishSwallow()
            }
            S_DIGEST -> {                                        // 消化：身上的凸起慢慢变小
                wave = 0.3f
                if (snTimer < 1.8f && (snTimer % 0.9f) < 0.4f) mouthT = 0.7f
                if (snTimer > 4.5f) startSnakeLeave(false)
            }
            S_LEAVE -> {
                if (snStartled && snTimer < 0.5f) { snWant = 0f; wave = 1.8f; mouthT = 1f }
                snWant = if (snStartled) FoodWeb.SNAKE.fleeSpd * dp else 55f * dp
                wave = 0.9f
                val left = snHx < area.centerX()
                snAng = turnToward(snAng, if (left) PI_F else 0f, 2.2f, dt)
                val tailX = snX[N_SN - 1]
                if ((left && tailX < area.left - 10f * dp) || (!left && tailX > area.right + 10f * dp)) {
                    snState = S_WAIT; snTimer = 0f; snGap = rnd(snakeGapMin, snakeGapMax)
                }
            }
        }

        if (snState == S_PROWL) {
            if (snPauseT > 0f) {
                snPauseT -= dt; snWant = 0f; wave = 0.15f; snTurn *= 0.9f
                snFlickCd = min(snFlickCd, 0.35f)
                if (snCd <= 0f && centipedeTargetable()) snPauseT = 0f
            } else if (!centipedeTargetable() && Random.nextFloat() < 0.14f * dt) snPauseT = rnd(1.2f, 3f)
        } else snPauseT = 0f
        snSpd += (snWant - snSpd) * min(1f, (if (snState == S_STRIKE) 30f else 4f) * dt)
        if (wave != 0f) snAng += wave * 4f * sin(snPhase) * dt * min(1f, snSpd / (20f * dp))   // 蛇行：头左右摆，身体沿同一条路径跟随
        snHx += cos(snAng) * snSpd * dt
        snHy += sin(snAng) * snSpd * dt
        pushSnakeTrail()
        layoutSnake()
        snMouth += (mouthT - snMouth) * min(1f, 12f * dt)
    }

    /** 蜈蚣被蛇叼住：第 k0 节落在蛇嘴上，随吞咽一节节消失；身体不停扭动挣扎 */
    private fun updateCaught(dt: Float) {
        cTimer += dt
        val k0 = (1 + (snSw * (N_SEG - 2)).toInt()).coerceIn(1, N_SEG - 1)
        cDrawFrom = k0
        val mx = snHx + cos(snAng) * 7f * dp
        val my = snHy + sin(snAng) * 7f * dp
        val dx = mx - segX[k0]; val dy = my - segY[k0]
        hx += dx; hy += dy
        for (j in 0 until TRAIL_N) { tx[j] += dx; ty[j] += dy }
        tLastX += dx; tLastY += dy
        layoutBody()
        val amp = 5f * dp * (1f - 0.7f * snSw)
        for (k in k0 until N_TOT) {
            val lat = sin(clock * 15f + k * 0.8f) * amp * min(1f, (k - k0) / 6f)
            segX[k] += -sin(segA[k]) * lat
            segY[k] += cos(segA[k]) * lat
        }
        for (j in 0 until N_TOT) {
            val p = max(j - 1, 0); val n = min(j + 1, N_TOT - 1)
            segA[j] = atan2(segY[p] - segY[n], segX[p] - segX[n])
        }
        cGait += 9f * dt; cSpd = 0f; cRest = 0f
        if (bloodOn()) {
            cEmitT -= dt
            if (cEmitT <= 0f) { cEmitT = 0.35f; blood.splash(mx, my, 5, snAng + PI_F, 2.8f, 90f * dp) }
        }
    }

    private fun drawSnake(c: Canvas, a: Int) {
        if (snState == S_WAIT) return
        var bAt = -1f
        var bAmp = 0f
        if (snState == S_SWALLOW) { bAt = 2.5f + 22f * snSw; bAmp = 0.55f * (1f - 0.3f * snSw) }
        else if (snState == S_DIGEST) { bAt = 24.5f; bAmp = 0.4f * (1f - min(1f, snTimer / 4.5f)) }
        val tongue = if (snFlick > 0f) sin(PI_F * (1f - snFlick / 0.4f)) else 0f
        snakeRenderer.draw(c, snSkin, snX, snY, snA, N_SN, snakeThickDp * dp * snScaleK, bAt, bAmp, snElev,
            snAng, snMouth, tongue, clock, a)
    }

    // ───────── 战斗规则接入（Ecosystem） ─────────
        /** 新增物种之间也按食物链捕食（如螳螂捕食蜜蜂、壁虎/螳螂捕食蚂蚁档案）。 */
    private fun eatCreature(id: String, x: Float, y: Float, r: Float): Boolean {
        var best = -1
        var bd = r
        for (k in creatures.indices) {
            val cr = creatures[k]
            if (!cr.alive || cr.species.id != id) continue
            val d = hypot(cr.x - x, cr.y - y)
            if (d < bd) { bd = d; best = k }
        }
        if (best < 0) return false
        val cr = creatures[best]
        if (eco != null && engage(x, y, "${cr.species.id}#$best") != OutcomeKind.EATEN) return false
        return cr.takeBy()
    }

private fun recOf(sp: Species, key: String): CreatureRecord? {
        val e = eco ?: return null
        return e.record(key) ?: (if (sp.kind == SpeciesKind.BASE) e.bindBase(sp.id, key) else e.bindAdopted(sp.id, key))
    }

    private fun addFighter(out: ArrayList<Fighter>, sp: Species, key: String, x: Float, y: Float, focus: Boolean) {
        val e = eco ?: return
        val r = recOf(sp, key) ?: return
        if (!r.alive) {
            if (sp.kind != SpeciesKind.BASE) return          // 休养中的可领养个体不参战
            r.alive = true; r.recoverAt = 0L; r.stats.health = r.stats.maxHealth   // 蚂蚁以画面里的重新出现为准
        }
        val f = Fighter(r.id, sp, e.rules.effectivePower(r), x, y, r.stats.sizeScale)
        if (focus) out.add(0, f) else out.add(f)
    }

    /** 收集 (x, y) 附近 r 范围内所有在场的虫子；被攻击的焦点排在最前面 */
    private fun fightersNear(x: Float, y: Float, r: Float, focusKey: String?): ArrayList<Fighter> {
        val out = ArrayList<Fighter>()
        for (i in 0 until antCount) {
            val st = aState[i]
            if (st == A_WAIT || st == A_EMERGE || st == A_BURROW || st == A_EATEN || st == A_RIDE) continue
            if (hypot(aX[i] - x, aY[i] - y) > r) continue
            addFighter(out, FoodWeb.ANT, "ant#$i", aX[i], aY[i], focusKey == "ant#$i")
        }
        if (cState != C_WAIT && cState != C_ENTER && cState != C_BURROW && cState != C_DYING && cState != C_CAUGHT && !cClip) {
            var bd = Float.MAX_VALUE
            var bk = 0
            for (k in 0 until N_SEG) { val d = hypot(segX[k] - x, segY[k] - y); if (d < bd) { bd = d; bk = k } }
            if (bd <= r) addFighter(out, FoodWeb.CENTIPEDE, "centipede", segX[bk], segY[bk], focusKey == "centipede")
        }
        if (snState != S_WAIT && hypot(snHx - x, snHy - y) <= r) addFighter(out, FoodWeb.SNAKE, "snake", snHx, snHy, focusKey == "snake")
        if (spider.visible && hypot(spider.posX - x, spider.posY - y) <= r)
            addFighter(out, FoodWeb.SPIDER, "spider", spider.posX, spider.posY, focusKey == "spider")
        for (c in creatures.indices) {
            val cr = creatures[c]
            if (!cr.alive || hypot(cr.x - x, cr.y - y) > r) continue
            val key = "${cr.species.id}#$c"
            addFighter(out, cr.species, key, cr.x, cr.y, focusKey == key)
        }
        return out
    }

    /** 在 (x, y) 发生一次交锋，由战斗规则结算；返回焦点个体的结局（附近没有对手或冷却中返回 null） */
    private fun engage(x: Float, y: Float, focusKey: String): OutcomeKind? {
        val e = eco ?: return null
        val near = fightersNear(x, y, 70f * dp, focusKey)
        if (near.size < 2) return null
        val results = e.arena.run(near, e.now(), e.record(focusKey)?.id)
        for (res in results) gore = res.gore
        var focusOutcome: OutcomeKind? = null
        for (res in results) {
            for (o in res.outcomes) {
                val key = e.keyOf(o.fighter.recordId) ?: continue
                if (key == focusKey) {
                    focusOutcome = o.kind
                    if (o.kind != OutcomeKind.EATEN && !key.startsWith("ant#")) applySideOutcome(key, o)
                } else applySideOutcome(key, o)
            }
        }
        return focusOutcome
    }

    /** 焦点以外的个体的结局：受伤的流血、逃跑 */
    private fun applySideOutcome(key: String, o: Outcome) {
        if (key.startsWith("ant#")) {
            val i = key.substring(4).toIntOrNull() ?: return
            if (o.kind == OutcomeKind.ESCAPED_WOUNDED) woundAnt(i, o.damage)
        } else if (key == "centipede") {
            if (o.kind == OutcomeKind.EATEN) startDying()
            else if (o.kind == OutcomeKind.ESCAPED_WOUNDED) {
                cHealth = max(0.12f, cHealth - o.damage)
                if (cState == C_CRAWL || cState == C_PAUSE || cState == C_HUNT) startCentiPanicFromAnts()
            }
        }
    }

    /** 血腥总开关：预设里的 bloodEnabled 和战斗规则里的 GoreLevel 都要允许才会出血 */
    private fun bloodOn() = bloodEnabled && eco?.rules?.goreLevel != GoreLevel.OFF

    /** 把档案里的成长体型同步到画面，慢慢变大，不会突然跳变 */
    private fun syncScales(dt: Float) {
        val e = eco ?: return
        val k = min(1f, 1.5f * dt)
        for (i in 0 until antCount) {
            val r = recOf(FoodWeb.ANT, "ant#$i") ?: continue
            aGrow[i] += (e.growth.visualScale(r) - aGrow[i]) * k
        }
        recOf(FoodWeb.CENTIPEDE, "centipede")?.let { cScaleK += (e.growth.visualScale(it) - cScaleK) * k }
        recOf(FoodWeb.SNAKE, "snake")?.let { snScaleK += (e.growth.visualScale(it) - snScaleK) * k }
        recOf(FoodWeb.SPIDER, "spider")?.let { spider.scaleK += (e.growth.visualScale(it) - spider.scaleK) * k; spider.lookSeed = it.lookSeed }
        for (c in creatures.indices) {
            val cr = creatures[c]
            val r = recOf(cr.species, "${cr.species.id}#$c") ?: continue
            cr.scaleK += (e.growth.visualScale(r) - cr.scaleK) * k
            if (cr is Gecko) cr.lookSeed = r.lookSeed
        }
    }

    private fun woundAnt(i: Int, dmg: Float) {
        if (bloodOn()) blood.splash(aX[i], aY[i], 3 + (dmg * 8f).toInt(), aAng[i], 2.2f, 60f * dp)
        startPanic(i)
    }

    /** 蜈蚣扑到蚂蚁：吃不吃由战斗规则决定（没接 Ecosystem 时沿用 eatChance） */
    private fun decideEat(t: Int): Boolean {
        if (eatChance <= 0f) return false
        if (eco == null) return Random.nextFloat() < eatChance
        return engage(hx, hy, "ant#$t") == OutcomeKind.EATEN
    }

    /** 蛇扑到蜈蚣：咬不咬得住由战斗规则决定（没接 Ecosystem 时沿用 catchChance） */
    private fun decideCatch(): Boolean {
        if (catchChance <= 0f) return false
        if (eco == null) return Random.nextFloat() < catchChance
        return engage(snHx, snHy, "centipede") == OutcomeKind.EATEN
    }

    // ───────── 蚂蚁围攻蜈蚣 ─────────
    private fun startAttack(i: Int) {
        if (aCrumb[i] >= 0) dropCrumb(i)
        aPartner[i] = -1
        aState[i] = A_ATTACK; aTimer[i] = 0f
    }

    /** 蚂蚁咬在蜈蚣身侧：跟着那一节走，脸朝着身体不停地咬，每只都让蜈蚣持续掉血 */
    private fun clingAnt(i: Int, dt: Float) {
        if (cState == C_WAIT || cState == C_BURROW || cState == C_ENTER || cState == C_CAUGHT || cClip) { hopOff(i); return }
        aRideF[i] = (aRideF[i] + (Random.nextFloat() - 0.5f) * 1.5f * dt).coerceIn(2f, (N_SEG - 3).toFloat())
        val k0 = aRideF[i].toInt()
        val k1 = min(k0 + 1, N_SEG - 1)
        val f = aRideF[i] - k0
        val sx = segX[k0] + (segX[k1] - segX[k0]) * f
        val sy = segY[k0] + (segY[k1] - segY[k0]) * f
        val sa = segA[k0]
        aX[i] = sx - sin(sa) * aRideLat[i]
        aY[i] = sy + cos(sa) * aRideLat[i]
        aAng[i] = sa + (if (aRideLat[i] > 0f) -HALF_PI else HALF_PI)
        aSpd[i] = 0f; aElev[i] = 1f
        if (cState != C_DYING) cHealth -= 0.045f * dt
        if (bloodOn() && Random.nextFloat() < 0.4f * dt) blood.splash(aX[i], aY[i], 1, aAng[i] + PI_F, 3f, 25f * dp)
        if (aTimer[i] > 12f) hopOff(i)
    }

    /** 被蜈蚣甩出去：飞出一小段，有些摔死 */
    private fun flingAnt(i: Int) {
        val ang = aAng[i] + PI_F + rnd(-0.5f, 0.5f)
        aX[i] += cos(ang) * 8f * dp; aY[i] += sin(ang) * 8f * dp
        if (Random.nextFloat() < 0.25f) killAnt(i)
        else { aState[i] = A_FLEE; aTimer[i] = 0f; aDur[i] = rnd(1f, 1.6f); aFleeAng[i] = ang; aCd[i] = 6f }
    }

    private fun spawnCorpse(x: Float, y: Float, ang: Float) {
        if (area.isEmpty) return
        for (k in USER0 until CR) {
            if (crAlive[k]) continue
            crX[k] = x.coerceIn(area.left + 4f * dp, area.right - 4f * dp)
            crY[k] = y.coerceIn(area.top + 4f * dp, area.bottom - 4f * dp)
            crRot[k] = deg(ang); crFade[k] = 0f; crCarrier[k] = -1
            crKind[k] = 2; crLife[k] = 40f; crAlive[k] = true
            return
        }
    }

    private fun killAnt(i: Int) {
        spawnCorpse(aX[i], aY[i], aAng[i])
        if (bloodOn()) { blood.splash(aX[i], aY[i], 6, aAng[i], 2.6f, 80f * dp); blood.stain(aX[i], aY[i], 2.5f * dp) }
        aState[i] = A_WAIT; aTimer[i] = 0f; aDur[i] = antRecoverSec + rnd(0f, 4f); aClip[i] = false
    }

    private fun startCentiPanicFromAnts() {
        if (cState == C_EAT) releaseVictim(hx, hy)
        pickCHole(hx)
        cFrantic = true
        cState = C_PANIC; cTimer = 0f; cTarget = -1; cStraightT = 0f
    }

    private fun startDying() {
        if (cState == C_EAT) releaseVictim(hx, hy)
        val e = eco
        if (e != null) {
            val ks = ArrayList<String>()
            for (i in 0 until antCount) if (aState[i] == A_CLING) ks.add("ant#$i")
            e.award(ks, "centipede")                         // 咬死它的蚂蚁获得成长，蜈蚣战败扣分
        }
        cState = C_DYING; cTimer = 0f; cFrantic = false; cClip = false; cVictim = -1
        if (bloodOn()) { blood.splash(hx, hy, (10 + 20f * gore).toInt(), cAng + PI_F, 3f, 120f * dp); blood.stain(hx, hy, 8f * dp * (0.7f + 0.6f * gore)) }
    }

    private fun finishDying() {
        for (i in 0 until antCount) if (aState[i] == A_CLING) hopOff(i)
        if (bloodOn()) blood.stain(segX[N_SEG / 2], segY[N_SEG / 2], 12f * dp)
        cState = C_WAIT; cTimer = 0f; cDur = centipedeRecoverSec + rnd(0f, 8f)
        cFade = 1f; cHealth = 1f; cVanish = false; cClip = false; cDrawFrom = 0; alarmT = 0f
        eco?.setRecover("centipede", cDur)
    }

    // ───────── 蛛网粘住 ─────────
    private fun trapAnt(i: Int) {
        if (!antEdible(i) || aState[i] == A_STUCK) return
        if (aCrumb[i] >= 0) dropCrumb(i)
        aPartner[i] = -1
        aState[i] = A_STUCK; aTimer[i] = 0f
    }

    /** 蚂蚁走进织好的网就会被粘住；蜈蚣更有劲，挣扎几秒会扯破一块（见 updateCentipede） */
    private fun webCatch(dt: Float) {
        for (i in 0 until antCount) {
            if (!antEdible(i) || aState[i] == A_STUCK) continue
            if (spider.webCatches(aX[i], aY[i]) && Random.nextFloat() < 3f * dt) trapAnt(i)
        }
    }

    // ───────── 恐慌 ─────────
    private fun startPanic(i: Int) {
        if (aState[i] == A_RIDE || aState[i] == A_CLING) hopOff(i)
        if (aCrumb[i] >= 0) dropCrumb(i)
        aPartner[i] = -1
        aClip[i] = false
        pickHole(i, aX[i], snX[0], snY[0])                       // 选离自己近、又不用从蛇身边跑过去的洞口
        aState[i] = A_PANIC; aTimer[i] = 0f; aFrantic[i] = true
        aAng[i] = atan2(aY[i] - snY[0], aX[i] - snX[0]) + rnd(-0.5f, 0.5f)    // 先掉头朝远离蛇的方向
    }

    private fun startCentiPanic() {
        if (cState == C_EAT) releaseVictim(snX[0], snY[0])       // 正在吃的蚂蚁趁机逃走
        pickCHole(hx, snX[0], snY[0])
        cFrantic = true
        cState = C_PANIC; cTimer = 0f; cTarget = -1; cStraightT = 0f
        cScaredAng = atan2(hy - snY[0], hx - snX[0])
    }

    // ───────── 避让与层次：个体之间不能盲目重叠 ─────────
    private fun addRep(x: Float, y: Float, ox: Float, oy: Float, range: Float) {
        val dx = x - ox; val dy = y - oy
        val d = hypot(dx, dy)
        if (d >= range || d < 0.001f) return
        val w = 1f - d / range
        repX += dx / d * w * w
        repY += dy / d * w * w
    }

    /** 汇总 (x, y) 附近其他个体的排斥方向，结果写入 repX / repY；self：蚂蚁自己的编号，不是蚂蚁传 -1 */
    private fun gatherRep(x: Float, y: Float, self: Int, range: Float, ants: Boolean, centi: Boolean, snake: Boolean) {
        repX = 0f; repY = 0f
        if (ants) {
            for (j in 0 until antCount) {
                if (j == self) continue
                val st = aState[j]
                if (st == A_WAIT || st == A_EMERGE || st == A_BURROW || st == A_RIDE || st == A_EATEN) continue
                addRep(x, y, aX[j], aY[j], range)
            }
        }
        if (centi && cState != C_WAIT) {
            var k = 0
            while (k < N_SEG) {
                if (!(cClip && cHole.contains(segX[k], segY[k]))) addRep(x, y, segX[k], segY[k], range)
                k += 2
            }
        }
        if (snake && snState != S_WAIT) {
            var k = 2
            while (k < N_SN) { addRep(x, y, snX[k], snY[k], range); k += 2 }
        }
    }

    private fun addCreatureRep(x: Float, y: Float, range: Float) {
        for (c in creatures.indices) {
            val cr = creatures[c]
            if (!cr.alive) continue
            for (b in 0 until cr.bodyPoints) { cr.bodyPoint(b, creatureOut); addRep(x, y, creatureOut[0], creatureOut[1], range) }
        }
    }

    /** 障碍在前方时，沿障碍的切线方向绕过去，而不是掉头或硬闯 */
    private fun steerAround(ang: Float, rx: Float, ry: Float, rate: Float, dt: Float): Float {
        val m = hypot(rx, ry)
        if (m < 0.05f) return ang
        val away = atan2(ry, rx)
        val dAway = wrap(away - ang)
        if (cos(dAway) >= 0.3f) return ang                       // 已经在远离障碍
        val tgt = if (cos(dAway) < -0.6f) away else (if (dAway > 0f) away - HALF_PI else away + HALF_PI)
        return turnToward(ang, tgt, rate * min(1f, m * 1.5f), dt)
    }

    private fun solid(i: Int): Boolean {
        val st = aState[i]
        return st != A_WAIT && st != A_EMERGE && st != A_BURROW && st != A_RIDE && st != A_EATEN && st != A_CLING
    }

    /** 兜底的硬分离：万一还是挤到一起，就把它们推开，保证身体不会互相穿过 */
    private fun separate(dt: Float) {
        val k = min(1f, 12f * dt)
        for (i in 0 until antCount) {
            if (!solid(i)) continue
            for (j in i + 1 until antCount) {                    // 蚂蚁 × 蚂蚁：各退一半
                if (!solid(j)) continue
                if (aState[i] == A_MEET && aPartner[i] == j) continue
                val dx = aX[j] - aX[i]; val dy = aY[j] - aY[i]
                val d = hypot(dx, dy)
                val minD = 9f * dp
                if (d < minD && d > 0.001f) {
                    val push = (minD - d) * 0.5f * k
                    aX[i] -= dx / d * push; aY[i] -= dy / d * push
                    aX[j] += dx / d * push; aY[j] += dy / d * push
                }
            }
            if (cState != C_WAIT && aState[i] != A_ATTACK) {     // 蚂蚁 × 蜈蚣：蚂蚁让开（冲上去攻击的除外）
                for (s in 0 until N_SEG) {
                    if (cClip && cHole.contains(segX[s], segY[s])) continue
                    val dx = aX[i] - segX[s]; val dy = aY[i] - segY[s]
                    val d = hypot(dx, dy)
                    if (d < 11f * dp && d > 0.001f) {
                        val push = (11f * dp - d) * k
                        aX[i] += dx / d * push; aY[i] += dy / d * push
                    }
                }
            }
            if (snState != S_WAIT) {                             // 蚂蚁 × 蛇：蚂蚁让开
                var s = 1
                while (s < N_SN) {
                    val dx = aX[i] - snX[s]; val dy = aY[i] - snY[s]
                    val d = hypot(dx, dy)
                    val minD = if (s < 30) 8.5f * dp else 6f * dp
                    if (d < minD && d > 0.001f) {
                        val push = (minD - d) * k
                        aX[i] += dx / d * push; aY[i] += dy / d * push
                    }
                    s += 2
                }
            }
        }
        if (cState != C_WAIT && cState != C_CAUGHT && cState != C_ENTER && cState != C_BURROW && snState != S_WAIT) {
            var s = 5                                            // 蜈蚣头 × 蛇身：蜈蚣让开
            while (s < N_SN) {
                val dx = hx - snX[s]; val dy = hy - snY[s]
                val d = hypot(dx, dy)
                if (d < 10f * dp && d > 0.001f) {
                    val push = (10f * dp - d) * k
                    hx += dx / d * push; hy += dy / d * push
                }
                s += 2
            }
        }
        if (cState != C_WAIT && snState != S_WAIT && snState != S_STRIKE && snState != S_SWALLOW) {
            for (s in 4 until N_SEG) {                           // 蛇头 × 蜈蚣身：蛇头绕开（扑击和吞咽时除外）
                if (cClip && cHole.contains(segX[s], segY[s])) continue
                val dx = snHx - segX[s]; val dy = snHy - segY[s]
                val d = hypot(dx, dy)
                if (d < 9f * dp && d > 0.001f) {
                    val push = (9f * dp - d) * k
                    snHx += dx / d * push; snHy += dy / d * push
                }
            }
        }
    }

    /** 壁虎等新物种的身体不能穿过蚂蚁、蜈蚣、蛇：蚂蚁让开，壁虎被挤开 */
    private fun separateCreatures(dt: Float) {
        val k = min(1f, 12f * dt)
        for (c in creatures.indices) {
            val cr = creatures[c]
            if (!cr.alive) continue
            val rad = cr.bodyRadiusDp * dp
            for (b in 0 until cr.bodyPoints) {
                cr.bodyPoint(b, creatureOut)
                val px = creatureOut[0]; val py = creatureOut[1]
                if (b > 0) {                                         // 头不推蚂蚁，免得挡住扑咬
                    for (i in 0 until antCount) {
                        if (!solid(i) || aState[i] == A_STUCK) continue
                        val dx = aX[i] - px; val dy = aY[i] - py
                        val d = hypot(dx, dy)
                        if (d < rad && d > 0.001f) { val push = (rad - d) * k; aX[i] += dx / d * push; aY[i] += dy / d * push }
                    }
                }
                if (cState != C_WAIT && cState != C_CAUGHT) {
                    var s = 0
                    while (s < N_SEG) {
                        if (!(cClip && cHole.contains(segX[s], segY[s]))) {
                            val dx = px - segX[s]; val dy = py - segY[s]
                            val d = hypot(dx, dy)
                            val minD = rad + 4f * dp
                            if (d < minD && d > 0.001f) { val push = (minD - d) * k; cr.nudge(dx / d * push, dy / d * push) }
                        }
                        s += 2
                    }
                }
                if (snState != S_WAIT) {
                    var s = 1
                    while (s < N_SN) {
                        val dx = px - snX[s]; val dy = py - snY[s]
                        val d = hypot(dx, dy)
                        val minD = rad + 3f * dp
                        if (d < minD && d > 0.001f) { val push = (minD - d) * k; cr.nudge(dx / d * push, dy / d * push) }
                        s += 2
                    }
                }
            }
        }
    }

    /** 按纵坐标从上到下依次绘制（更靠下的在前面）。骑在蜈蚣背上、被叼在嘴里的蚂蚁，永远盖在蜈蚣上面；
     *  蛇吞咽时蛇头盖住蜈蚣 */
    private fun drawCritters(c: Canvas, a: Int) {
        var n = 0
        var keyC = 0f
        if (cState != C_WAIT) { keyC = segY[N_SEG / 2]; ordIdx[n] = antCount; ordKey[n] = keyC; n++ }
        if (snState != S_WAIT) {
            var ks = snY[N_SN / 2]
            if (cState == C_CAUGHT) ks = max(ks, keyC + 0.5f)
            ordIdx[n] = antCount + 1; ordKey[n] = ks; n++
        }
        if (spider.visible) { ordIdx[n] = antCount + 2; ordKey[n] = spider.sortY; n++ }
        for (k in creatures.indices) {
            if (k >= 8) break
            val cr = creatures[k]
            if (cr.alive) { ordIdx[n] = antCount + 3 + k; ordKey[n] = cr.sortY(); n++ }
        }
        for (i in 0 until antCount) {
            val st = aState[i]
            if (st == A_WAIT) continue
            ordIdx[n] = i
            ordKey[n] = if (st == A_RIDE || st == A_EATEN || st == A_CLING) 1e6f else aY[i]
            n++
        }
        for (p in 1 until n) {                                   // 插入排序，不产生对象
            val ki = ordIdx[p]; val kk = ordKey[p]
            var q = p - 1
            while (q >= 0 && ordKey[q] > kk) { ordIdx[q + 1] = ordIdx[q]; ordKey[q + 1] = ordKey[q]; q-- }
            ordIdx[q + 1] = ki; ordKey[q + 1] = kk
        }
        for (p in 0 until n) {
            val id = ordIdx[p]
            if (id == antCount) drawCentipede(c, a) else if (id == antCount + 1) drawSnake(c, a)
            else if (id == antCount + 2) spider.drawBody(c)
            else if (id >= antCount + 3) creatures[id - antCount - 3].draw(c, a) else drawAnt(c, id, a)
        }
    }

    // ───────── 统一物种接口：食物链查询 ─────────
    private fun antEdible(i: Int): Boolean {
        val st = aState[i]
        return st == A_WALK || st == A_PAUSE || st == A_SEEK || st == A_CARRY || st == A_MEET ||
            st == A_FLEE || st == A_LEAVE || st == A_STUCK || st == A_PANIC || st == A_ATTACK
    }

    /** 蚂蚁被新物种吃掉：从场上消失，过 antRecoverSec 秒再从按键底下钻出来 */
    private fun takeAnt(i: Int): Boolean {
        if (!antEdible(i)) return false
        if (aCrumb[i] >= 0) dropCrumb(i)
        aPartner[i] = -1; aClip[i] = false; aFrantic[i] = false
        aState[i] = A_WAIT; aTimer[i] = 0f; aDur[i] = antRecoverSec + rnd(0f, 4f)
        return true
    }

    private val creatureEnv = object : CreatureEnv {
        override val area: RectF get() = this@CritterField.area
        override fun onKey(x: Float, y: Float): Boolean = onKeyAt(x, y)

        override fun nearest(x: Float, y: Float, r: Float, ids: Set<String>, out: FloatArray): Boolean {
            var bd = r
            var found = false
            if ("ant" in ids) {
                for (i in 0 until antCount) {
                    if (!antEdible(i)) continue
                    val d = hypot(aX[i] - x, aY[i] - y)
                    if (d < bd) { bd = d; out[0] = aX[i]; out[1] = aY[i]; found = true }
                }
            }
            if ("centipede" in ids && cState != C_WAIT && cState != C_ENTER && cState != C_BURROW && !cClip) {
                val d = hypot(hx - x, hy - y)
                if (d < bd) { bd = d; out[0] = hx; out[1] = hy; found = true }
            }
            if ("snake" in ids && snState != S_WAIT) {
                val d = hypot(snX[0] - x, snY[0] - y)
                if (d < bd) { bd = d; out[0] = snX[0]; out[1] = snY[0]; found = true }
            }
            if ("spider" in ids && spider.visible) {
                val d = hypot(spider.posX - x, spider.posY - y)
                if (d < bd) { bd = d; out[0] = spider.posX; out[1] = spider.posY; found = true }
            }
            for (k in creatures.indices) {
                val cr = creatures[k]
                if (!cr.alive || cr.species.id !in ids) continue
                val d = hypot(cr.x - x, cr.y - y)
                if (d < bd) { bd = d; out[0] = cr.x; out[1] = cr.y; found = true }
            }
            return found
        }

        override fun hasThreat(x: Float, y: Float, r: Float, me: Species, out: FloatArray): Boolean =
            nearest(x, y, r, me.predators, out)

        override fun eat(id: String, x: Float, y: Float, r: Float): Boolean {
            if (id != "ant") return eatCreature(id, x, y, r)
            var best = -1
            var bd = r
            for (i in 0 until antCount) {
                if (!antEdible(i)) continue
                val d = hypot(aX[i] - x, aY[i] - y)
                if (d < bd) { bd = d; best = i }
            }
            if (best < 0) return false
            if (eco != null && engage(x, y, "ant#$best") != OutcomeKind.EATEN) { startPanic(best); return false }   // 没吃到，蚂蚁逃走
            return takeAnt(best)
        }
    }

    // ───────── 蜘蛛接入 ─────────
    private val spiderWorld = object : SpiderWorld {
        override fun preyCount() = antCount
        override fun preyAvailable(i: Int): Boolean {
            if (!spiderHunts) return false
            val st = aState[i]
            return st == A_WALK || st == A_PAUSE || st == A_SEEK || st == A_CARRY || st == A_MEET ||
                st == A_FLEE || st == A_LEAVE || st == A_STUCK
        }
        override fun preyX(i: Int) = aX[i]
        override fun preyY(i: Int) = aY[i]
        override fun preyStuck(i: Int, stuck: Boolean) {
            if (stuck && preyAvailable(i) && aState[i] != A_STUCK) {
                if (aCrumb[i] >= 0) dropCrumb(i)
                aPartner[i] = -1
                aState[i] = A_STUCK; aTimer[i] = 0f
            } else if (!stuck && aState[i] == A_STUCK) { aState[i] = A_WALK; aTimer[i] = 0f; aCd[i] = 4f }
        }
        override fun preyTake(i: Int): Boolean {
            if (!preyAvailable(i)) return false
            if (aCrumb[i] >= 0) dropCrumb(i)
            aPartner[i] = -1; aClip[i] = false; aFrantic[i] = false
            aState[i] = A_WAIT; aTimer[i] = 0f; aDur[i] = antRecoverSec + rnd(0f, 4f)    // 被蜘蛛带走，过一阵再钻出来
            eco?.award(listOf("spider"), "ant#$i")
            return true
        }
        override fun threatAt(x: Float, y: Float, r: Float, out: FloatArray): Boolean {
            if (cState != C_WAIT && cState != C_ENTER && cState != C_BURROW && !cClip &&
                hypot(hx - x, hy - y) < r) { out[0] = hx; out[1] = hy; return true }
            if (snState >= S_PROWL && snState <= S_LEAVE && hypot(snX[0] - x, snY[0] - y) < r) {
                out[0] = snX[0]; out[1] = snY[0]; return true
            }
            return false
        }
    }

    private fun updateSpiderModule(dt: Float) {
        if (spider.world == null) spider.world = spiderWorld
        spider.enabled = enabled
        spider.active = active && spiderEnabled
        spider.alphaMul = alphaMul * (1f - typingDim * typeDim)
        spider.area.set(if (spiderOverlayArea.isEmpty) area else spiderOverlayArea)
        spider.update(dt)
    }

    /** 虫子走过草丛：蚂蚁轻轻拨动，蜈蚣更明显，蛇经过时草丛大幅摇晃，还可能碰掉花瓣 */
    private fun brushPlants(dt: Float) {
        val p = plants ?: return
        val k = dt * 20f
        for (i in 0 until antCount) {
            if (!solid(i) || aSpd[i] < 4f * dp) continue
            p.disturb(aX[i], aY[i], 9f * dp, 0.22f * k)
        }
        if (cState != C_WAIT && cState != C_CAUGHT && !cClip && cSpd > 4f * dp) {
            var s = 0
            while (s < N_SEG) { p.disturb(segX[s], segY[s], 13f * dp, 0.5f * k, true); s += 3 }
        }
        if (snState != S_WAIT) {
            var s = 0
            while (s < N_SN) { p.disturb(snX[s], snY[s], 16f * dp, 0.9f * k, true); s += 4 }
        }
        if (spider.visible) p.disturb(spider.posX, spider.posY, 9f * dp, 0.2f * k)
        for (c in creatures.indices) {
            val cr = creatures[c]
            if (cr.alive) p.disturb(cr.x, cr.y, 12f * dp, 0.4f * k)
        }
    }

    /** 蜘蛛和蚂蚁不重叠（被粘在网上的蚂蚁除外） */
    private fun separateSpider(dt: Float) {
        if (!spider.visible) return
        val k = min(1f, 12f * dt)
        for (i in 0 until antCount) {
            if (!solid(i) || aState[i] == A_STUCK) continue
            val dx = aX[i] - spider.posX; val dy = aY[i] - spider.posY
            val d = hypot(dx, dy)
            if (d < 10f * dp && d > 0.001f) {
                val push = (10f * dp - d) * k
                aX[i] += dx / d * push; aY[i] += dy / d * push
            }
        }
    }

    // ───────── 兜底：数值异常或状态卡死就复位 ─────────
    private fun finite(v: Float) = !v.isNaN() && abs(v) < 1e5f

    private fun sanityCheck() {
        val far = 400f * dp
        for (i in 0 until antCount) {
            if (aState[i] == A_WAIT) continue
            val bad = !finite(aX[i]) || !finite(aY[i]) || !finite(aAng[i]) ||
                aX[i] < area.left - far || aX[i] > area.right + far || aY[i] < area.top - far || aY[i] > area.bottom + far
            val stuck = aTimer[i] > 45f && aState[i] != A_WALK && aState[i] != A_RIDE
            if (bad || stuck) {
                if (aCrumb[i] >= 0) dropCrumb(i)
                aClip[i] = false; aFrantic[i] = false; aPartner[i] = -1; aVanish[i] = false; aFade[i] = 1f
                if (!finite(aX[i]) || !finite(aY[i])) { aX[i] = area.centerX(); aY[i] = area.centerY() }
                if (!finite(aAng[i])) aAng[i] = 0f
                aState[i] = A_WAIT; aTimer[i] = 0f; aDur[i] = 2f
            }
        }
        if (cState != C_WAIT) {
            val bad = !finite(hx) || !finite(hy) || !finite(cAng) ||
                hx < area.left - far || hx > area.right + far || hy < area.top - far || hy > area.bottom + far
            val stuck = cTimer > 60f && cState != C_CRAWL && cState != C_PAUSE
            if (bad || stuck) {
                val v = cVictim
                if (v >= 0 && aState[v] == A_EATEN) { aState[v] = A_WAIT; aTimer[v] = 0f; aDur[v] = 2f; aEat[v] = 0f }
                cVictim = -1; cClip = false; cFrantic = false; cDrawFrom = 0; cVanish = false; cFade = 1f
                if (snState == S_SWALLOW) { snState = S_PROWL; snTimer = 0f }
                cState = C_WAIT; cTimer = 0f; cDur = 3f
            }
        }
        if (snState != S_WAIT) {
            val bad = !finite(snHx) || !finite(snHy) || !finite(snAng) ||
                snHx < area.left - far * 2f || snHx > area.right + far * 2f || snHy < area.top - far || snHy > area.bottom + far
            val stuck = snTimer > 90f && snState != S_PROWL
            if (bad || stuck) {
                if (cState == C_CAUGHT) { cState = C_WAIT; cTimer = 0f; cDur = 3f; cDrawFrom = 0 }
                snState = S_WAIT; snTimer = 0f; snGap = rnd(snakeGapMin, snakeGapMax)
            }
        }
    }

    // ───────── 调试显示 ─────────
    private val dbgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f; textSize = 9f * dp }
    private val antNames = arrayOf("WAIT", "EMERGE", "WALK", "PAUSE", "SEEK", "CARRY", "MEET", "FLEE", "RIDE",
        "LEAVE", "BURROW", "EATEN", "-", "-", "-", "PANIC", "STUCK", "ATTACK", "CLING")
    private val cenNames = arrayOf("WAIT", "ENTER", "CRAWL", "PAUSE", "HUNT", "STRIKE", "SCARED", "LEAVE",
        "BURROW", "EAT", "PANIC", "CAUGHT", "DYING")
    private val snkNames = arrayOf("WAIT", "ENTER", "PROWL", "STALK", "STRIKE", "RECOIL", "SWALLOW", "DIGEST", "LEAVE")

    private fun drawDebug(c: Canvas) {
        dbgP.style = Paint.Style.STROKE
        dbgP.color = 0xAA00C800.toInt(); c.drawRect(area, dbgP)                      // 活动区域（绿）
        dbgP.color = 0xAAFF0000.toInt()                                              // 正在用的洞口（红）
        for (i in 0 until antCount) if (aClip[i]) c.drawRect(aHole[i], dbgP)
        if (cClip) c.drawRect(cHole, dbgP)
        dbgP.style = Paint.Style.FILL
        dbgP.color = 0xFF0050FF.toInt()
        for (i in 0 until antCount) {
            if (aState[i] == A_WAIT) continue
            c.drawText("$i ${antNames.getOrElse(aState[i]) { "?" }}", aX[i] - 12f * dp, aY[i] - 10f * dp, dbgP)
        }
        if (cState != C_WAIT) c.drawText("centi ${cenNames.getOrElse(cState) { "?" }}", hx, hy - 12f * dp, dbgP)
        if (snState != S_WAIT) c.drawText("snake ${snkNames.getOrElse(snState) { "?" }}", snHx, snHy - 12f * dp, dbgP)
        if (spider.visible) c.drawText("spider ${spider.stateName}", spider.posX, spider.posY - 12f * dp, dbgP)
    }

    /** 建议的刷新间隔（毫秒）：省电模式或超过 8 秒没人碰时降到约 30fps */
    fun frameDelayMs(): Long = if (lowPower || clock - lastTouch > 8f) 33L else 16L

    /** 一键预设：温和（无蛇、无血、无捕食）/ 默认 / 热闹（更频繁、更凶） */
    fun applyPreset(p: CritterPreset) {
        when (p) {
            CritterPreset.GENTLE -> {
                snakeEnabled = false; eatChance = 0f; bloodEnabled = false; spiderHunts = false
                spider.gapMinSec = 90f; spider.gapMaxSec = 240f
            }
            CritterPreset.NORMAL -> {
                snakeEnabled = true; eatChance = 0.35f; bloodEnabled = true; spiderHunts = true
                snakeGapMin = 30f; snakeGapMax = 80f; catchChance = 0.75f
                spider.gapMinSec = 40f; spider.gapMaxSec = 120f
            }
            CritterPreset.WILD -> {
                snakeEnabled = true; eatChance = 0.6f; bloodEnabled = true; spiderHunts = true
                snakeGapMin = 15f; snakeGapMax = 40f; catchChance = 0.9f
                spider.gapMinSec = 20f; spider.gapMaxSec = 50f
            }
        }
    }

    // ───────── 互动 ─────────
    private fun canMeet(i: Int) = (aState[i] == A_WALK || aState[i] == A_SEEK) && aCd[i] <= 0f

    private fun interact() {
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
        if (cState == C_WAIT || cState == C_ENTER || cState == C_BURROW || cState == C_CAUGHT || cState == C_DYING) return
        var nearCount = 0                                          // 蜈蚣身边聚了多少只蚂蚁
        for (i in 0 until antCount) {
            if (!solid(i)) continue
            var k = 0
            while (k < N_SEG) { if (hypot(aX[i] - segX[k], aY[i] - segY[k]) < 45f * dp) { nearCount++; break }; k += 3 }
        }
        if (nearCount >= 3) alarmT = max(alarmT, 8f)
        for (i in 0 until antCount) {
            val st = aState[i]
            val ok = st == A_WALK || st == A_PAUSE || st == A_SEEK || st == A_CARRY || st == A_LEAVE
            if (!ok || aCd[i] > 0f) continue
            var best = 0
            var bd = Float.MAX_VALUE
            for (k in 0 until N_SEG) {
                val d = hypot(aX[i] - segX[k], aY[i] - segY[k])
                if (d < bd) { bd = d; best = k }
            }
            val dHead = hypot(aX[i] - segX[0], aY[i] - segY[0])
            if ((alarmT > 0f || cHealth < 1f) && bd < 160f * dp && Random.nextFloat() < 0.03f) { startAttack(i); continue }   // 群起攻击
            if (best >= 3 && bd < 9f * dp && Random.nextFloat() < 0.3f) { rideStart(i, best); continue }
            if (dHead < 34f * dp || bd < 10f * dp) {
                if (dHead < 34f * dp && Random.nextFloat() < 0.3f) {
                    aState[i] = A_MEET; aPartner[i] = -2
                    aTimer[i] = 0f; aDur[i] = rnd(0.9f, 1.4f)
                } else flee(i, segX[best], segY[best])
            }
        }
    }

    // ───────── 每帧更新 ─────────
    fun update(rawDt: Float): Boolean {
        val dt = min(max(rawDt, 0f), 0.05f)                    // 从后台恢复、掉帧时不会瞬移
        if (!enabled) return false
        clock += dt
        typeDim += ((if (clock - lastTouch < 1.5f) 1f else 0f) - typeDim) * min(1f, 4f * dt)
        alarmT = max(0f, alarmT - dt)
        mix = (mix + (if (active) dt else -dt) / 0.8f).coerceIn(0f, 1f)
        if (!inited) {
            if (area.isEmpty) return false
            inited = true
        }
        if (!active && mix <= 0f) {
            if (!parked) { park(); parked = true }
            return false
        }
        if (active) parked = false

        for (i in 0 until antCount) updateAnt(i, dt)
        updateCentipede(dt)
        updateSnake(dt)
        updateSpiderModule(dt)
        for (k in creatures.indices) creatures[k].update(dt, creatureEnv)
        sanityCheck()
        separate(dt)
        separateSpider(dt)
        separateCreatures(dt)
        brushPlants(dt)
        webCatch(dt)
        eco?.update(dt)
        syncScales(dt)

        var uf = 0
        for (k in 0 until CR) {
            val user = k >= USER0
            if (!user && k >= maxCrumbs) { crAlive[k] = false; continue }
            if (!crAlive[k]) {
                if (!user) {
                    crTimer[k] -= dt
                    if (crTimer[k] <= 0f && active) spawnCrumb(k)
                }
            } else {
                crFade[k] = min(1f, crFade[k] + dt * (if (user) 3f else 2f))
                val ci = crCarrier[k]
                if (ci >= 0) {                                      // 跟着搬运者的上颚走
                    val u = antU(ci)
                    crX[k] = aX[ci] + cos(aAng[ci]) * 50f * u
                    crY[k] = aY[ci] + sin(aAng[ci]) * 50f * u
                } else if (user) {
                    crLife[k] -= dt
                    if (crLife[k] < 2f) crFade[k] = max(0f, crLife[k] / 2f)       // 久无人搬，慢慢淡出
                    if (crLife[k] <= 0f) crAlive[k] = false else uf++
                }
            }
        }
        userFood = uf
        interact()
        updateFx(dt)
        return true
    }

    private fun updateFx(dt: Float) {
        blood.enabled = bloodEnabled
        blood.update(dt)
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
        val a = (255 * mix * alphaMul * (1f - typingDim * typeDim)).toInt().coerceIn(0, 255)    // 打字时变淡，不挡字
        if (a <= 2) return

        for (k in 0 until CR) if (crAlive[k] && crCarrier[k] < 0) {
            val drop = if (crKind[k] == 1) -(1f - crFade[k]) * 14f * dp else 0f      // 糖粒刚投下时从上方落下
            c.save(); c.translate(crX[k], crY[k] + drop)
            paintCrumb(c, 2.6f * dp, crRot[k], (a * crFade[k]).toInt(), crKind[k])
            c.restore()
        }
        blood.drawGround(c, a)                                  // 血迹和落地的血点，在虫子下面
        spider.drawGround(c)                                    // 蛛网在地面层，虫子下面
        for (i in 0 until antCount) if (aHoleA[i] > 0.02f) drawHoleShadow(c, aHole[i], aHoleX[i], aHoleY[i], aHoleAng[i], aHoleA[i], a)
        if (cHoleA > 0.02f) drawHoleShadow(c, cHole, cHoleX, cHoleY, cHoleAng, cHoleA, a)

        drawCritters(c, a)
        drawParticles(c, a)
        blood.drawAir(c, a)                                     // 飞溅的血滴，在虫子上面
        if (debug) drawDebug(c)
    }

    /** 在键盘主绘制区域之外补画蜘蛛本体；蛛网地面层仍由 draw() 统一绘制。 */
    fun drawSpiderOverlay(c: Canvas) {
        if (!enabled || !inited || mix <= 0.01f || !spider.visible) return
        spider.drawBody(c)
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

    private fun paintCrumb(c: Canvas, rad: Float, rotDeg: Float, a: Int, kind: Int) {
        if (kind == 2) {
            c.save(); c.rotate(rotDeg); c.scale(rad * 1.7f, rad * 1.7f)
            val dark = 0xFF3B2B24.toInt()
            rf.set(-1f, -0.42f, -0.1f, 0.42f); c.drawOval(rf, fill(dark, a))
            rf.set(-0.15f, -0.25f, 0.38f, 0.25f); c.drawOval(rf, fill(dark, a))
            c.drawCircle(0.58f, 0f, 0.26f, fill(dark, a))
            strokeP.color = withAlpha(0xFF2A1E18.toInt(), a); strokeP.strokeWidth = 0.07f
            for (side in floatArrayOf(-1f, 1f)) for (j in 0..2) {
                val x0 = -0.05f + j * 0.16f
                c.drawLine(x0, side * 0.2f, x0 + 0.18f, side * 0.58f, strokeP)
                c.drawLine(x0 + 0.18f, side * 0.58f, x0 - 0.02f, side * 0.7f, strokeP)
            }
            c.restore(); return
        }
        val body = if (kind == 1) 0xFFFFF1F6.toInt() else 0xFFF3DDB0.toInt()
        val edge = if (kind == 1) 0xFFD9A8BC.toInt() else 0xFFB8935A.toInt()
        c.save()
        c.rotate(rotDeg); c.scale(rad, rad)
        c.drawPath(crumbPath, fill(body, a))
        strokeP.color = withAlpha(edge, a)
        strokeP.strokeWidth = 0.14f
        c.drawPath(crumbPath, strokeP)
        c.drawCircle(-0.3f, -0.25f, 0.18f, fill(0xFFFFFFFF.toInt(), (a * 0.7f).toInt()))
        if (kind == 1) {                                         // 糖粒：切面反光 + 一点闪烁
            strokeP.color = withAlpha(0xFFFFFFFF.toInt(), (a * 0.8f).toInt()); strokeP.strokeWidth = 0.1f
            c.drawLine(-0.5f, 0.1f, 0.2f, -0.45f, strokeP)
            c.drawLine(0.1f, 0.5f, 0.55f, 0.0f, strokeP)
            val tw = 0.5f + 0.5f * sin(clock * 5f + rotDeg)
            c.drawCircle(0.35f, -0.35f, 0.12f * tw, fill(0xFFFFFFFF.toInt(), a))
        }
        c.restore()
    }

    // ───────── 绘制：蚂蚁 ─────────
    private fun drawAnt(c: Canvas, i: Int, a0: Int) {
        val eat = if (aState[i] == A_EATEN) aEat[i] else 0f
        val a = (a0 * aFade[i] * (1f - max(0f, (eat - 0.8f) / 0.2f))).toInt()      // 被吃到最后淡出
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
        val chew = if (aCrumb[i] >= 0) 0f else if (aState[i] == A_CLING) 1.6f * sin(clock * 16f + aSeed[i]) else 0.8f * sin(clock * 6f + aSeed[i])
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
            paintCrumb(c, 13f, if (crKind[cr] == 2) -90f else crRot[cr], a, crKind[cr])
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
        if (st == A_WALK || st == A_SEEK || st == A_CARRY || st == A_LEAVE) {
            for (j in 0 until antCount) {
                if (j == i || !solid(j)) continue
                if (hypot(aX[j] - aX[i], aY[j] - aY[i]) < 16f * dp) { amp = max(amp, 0.5f); freq = max(freq, 12f); break }
            }
        }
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

    private fun drawCentipede(c: Canvas, a0: Int) {
        val a = (a0 * cFade).toInt()
        val u = cenU()
        c.save()
        if (cClip) clipOut(c, cHole)                            // 还在按键底下的部分被遮住

        for (k in N_SEG - 1 downTo cDrawFrom) {
            val so = (1.2f + 2.4f * segE[k]) * dp
            c.save(); c.translate(segX[k] + so, segY[k] + so)
            c.rotate(deg(segA[k] + HALF_PI)); c.scale(u, u)
            val w = 12f * (if (k == 0) 1.1f else taper(k))
            rf.set(-w, -7.6f, w, 7.6f); c.drawOval(rf, fill(0x38000000, a))
            c.restore()
        }
        drawTailLegs(c, u, a)
        for (k in N_SEG - 2 downTo max(1, cDrawFrom)) drawCentiLegs(c, k, u, a)
        for (k in N_SEG - 1 downTo max(1, cDrawFrom)) drawPlate(c, k, u, a)
        if (cDrawFrom == 0) drawHead(c, u, a)
        c.restore()
    }

    /** 末对长腿：沿身体走过的轨迹拖在后面，先向外张开再向内收拢 */
    private fun drawTailLegs(c: Canvas, u: Float, a: Int) {
        val base = N_SEG - 1
        val sw = if (cState == C_PAUSE || cState == C_HUNT || cState == C_EAT) 0.18f else 0.05f
        for (s in floatArrayOf(-1f, 1f)) {
            path.rewind()
            for (j in 0..N_TAIL) {
                val idx = base + j
                val ang = segA[idx]
                val t = j / N_TAIL.toFloat()
                val lat = (6f + 12f * sin(PI_F * min(1f, t * 1.1f)) + 3f * t) * u * s * (1f + sw * sin(clock * 3.2f + s * 1.3f + t * 2f))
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
            val lat = (6f + 12f * sin(PI_F * 1f) + 3f) * u * s * (1f + sw * sin(clock * 3.2f + s * 1.3f + 2f))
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

enum class CritterPreset { GENTLE, NORMAL, WILD }

/* ═════════════ 接入键盘 View（当前版本）═════════════

private val critters = CritterField(dp, antCount = 5)

// 布局变化时（onSizeChanged）：先设 area，再 setKeys。
// setKeys 会按按键范围自动收窄 area（autoArea），虫子就不会爬到候选栏、顶栏上；
// 不想自动收窄就设 critters.autoArea = false。键盘布局变了（含切换符号键盘）要重新调用 setKeys。
critters.area.set(0f, 0f, w.toFloat(), h.toFloat())
critters.setKeys(keys.map { it.rect })

// onDraw：先画按键，再画虫子
val cMoving = critters.update(dt)                // dt 单位是秒，内部限制在 0.05 以内
keys.forEachIndexed { i, k ->
    c.save()
    val tilt = critters.keyTilt(i)               // 可选：正 = 底部被顶起，负 = 背面被顶起
    if (tilt > 0f) c.translate(0f, -tilt * 1.8f * dp)
    else if (tilt < 0f) c.scale(1f, 1f - tilt * 0.08f, k.rect.centerX(), k.rect.bottom)
    // ... 画按键 ...
    c.restore()
}
critters.draw(canvas)                             // 蛛网、血迹、洞口、蚂蚁、蜈蚣、蛇、蜘蛛都在里面，已按层次排好
if (moving || cMoving) postInvalidateDelayed(critters.frameDelayMs())   // 或 postInvalidateOnAnimation()

// 触摸按下
critters.onDown(e.x, e.y)

// 视图销毁
critters.release()

// 常用开关
critters.applyPreset(CritterPreset.GENTLE)        // 温和：无蛇、无血、无捕食
critters.debug = true                              // 排查转圈、消失时打开：画出活动区域、洞口、每个虫子的状态
critters.typingDim = 0.45f                         // 打字时虫子变淡的程度，0 = 关闭
// 新物种：critters.addCreature(Gecko(dp))，写法见 Species.kt
// 投食：宿主检测到长按（长按按键之间的空隙、键盘背景，或设置里的“投食”按钮）后调用
if (critters.dropFood(e.x, e.y)) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
critters.lowPower = true                           // 省电模式
critters.spiderEnabled / snakeEnabled / bloodEnabled / eatChance / backChance / antRecoverSec ...

══════════════════════════════════════════ */
