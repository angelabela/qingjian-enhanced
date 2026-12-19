package com.example.keyboard   // 改成你的包名

import android.graphics.*
import kotlin.math.*
import kotlin.random.Random

/**
 * 蜘蛛要了解的外部世界（猎物 = 蚂蚁，威胁 = 蜈蚣 / 蛇）。由 CritterField 实现后赋给 spider.world；
 * world 为 null 时蜘蛛只会爬行、织网、休息，不捕猎也不躲避。
 */
interface SpiderWorld {
    fun preyCount(): Int
    fun preyAvailable(i: Int): Boolean            // 猎物是否活着、可见、没被抓
    fun preyX(i: Int): Float
    fun preyY(i: Int): Float
    fun preyStuck(i: Int, stuck: Boolean)         // 被蛛网粘住：世界应让它停下并挣扎
    fun preyTake(i: Int): Boolean                 // 被蜘蛛抓走：世界让它消失（蜘蛛自己画被叼着/被包裹的猎物）
    /** r 范围内有威胁（蜈蚣、蛇）时返回 true，并把威胁的位置写进 out[0]、out[1] */
    fun threatAt(x: Float, y: Float, r: Float, out: FloatArray): Boolean
}

enum class SpiderKind { ORB, JUMPING, WOLF, COBWEB }

/**
 * 蜘蛛。每次出现随机一个种类：
 *   ORB      园蛛：圆腹、背上有白色十字斑，用蛛丝织圆形蛛网，倒挂在网中央等猎物
 *   JUMPING  跳蛛：短粗的腿，一对大大的前眼，不织网，悄悄接近再猛地跳扑；跳的时候拖着保险丝
 *   WOLF     狼蛛：多毛、身上有浅色纵纹，在地面快速奔跑，追上猎物扑咬
 *   COBWEB   球腹蛛：圆滚的腹部、细长的腿，织不规则的乱丝网
 *
 * 习性：
 *   · 保险丝：走到哪里都从纺器拖出一根细丝，丝会慢慢变淡
 *   · 垂丝降落：从键盘上方吊着一根丝慢慢放下来；离开时也会吐丝、顺着丝爬上去
 *   · 织网：先拉外框，再从中心向外拉辐条，最后从外向内盘旋拉捕丝，蜘蛛沿着刚织的丝一路走过去，
 *           网上还会挂露珠；织好后头朝下倒挂在中心，一段时间后把网吃掉
 *   · 捕猎：网上的猎物被粘住，蜘蛛沿着丝冲过去咬住、边转边吐丝包成茧、拖回中心吃；
 *           跳蛛和狼蛛则潜行、对准、下蹲、跳扑，咬住后直接吃
 *   · 停顿：左右张望、用前腿梳理、僵住不动；受惊时逃跑，有时装死（腿蜷起来）
 *   · 步态：八条腿按"四足交替"迈步（L1 R2 L3 R4 与 R1 L2 R3 L4 轮流），前腿会向前探路
 *
 * 用法见文件末尾。
 */
class SpiderField(private val dp: Float) {
    var enabled = true
    var active = true
    val area = RectF()                       // 活动区域
    var world: SpiderWorld? = null
    var gapMinSec = 40f                      // 两次出现的间隔
    var gapMaxSec = 120f
    var alphaMul = 1f
    var silkColor = 0xFFE9EEF5.toInt()       // 蛛丝颜色。浅色键盘可换成偏灰的 0xFFB8C4D4
    val visible: Boolean get() = st != S_WAIT
    val stateName: String get() = arrayOf("WAIT", "DROP", "ENTER", "WALK", "PAUSE", "STALK", "POUNCE", "EAT", "FLEE", "FREEZE",
        "GOWEB", "BUILD", "SIT", "RUSH", "WRAP", "CARRY", "TEAR", "LEAVE", "CLIMB")[st.coerceIn(0, 18)]

    private companion object {
        const val PI_F = 3.1415927f
        const val TWO_PI = 6.2831855f
        const val HALF_PI = 1.5707964f
        const val S_WAIT = 0; const val S_DROP = 1; const val S_ENTER = 2; const val S_WALK = 3
        const val S_PAUSE = 4; const val S_STALK = 5; const val S_POUNCE = 6; const val S_EAT = 7
        const val S_FLEE = 8; const val S_FREEZE = 9; const val S_GOWEB = 10; const val S_BUILD = 11
        const val S_SIT = 12; const val S_RUSH = 13; const val S_WRAP = 14; const val S_CARRY = 15
        const val S_TEAR = 16; const val S_LEAVE = 17; const val S_CLIMB = 18
        const val SEG_MAX = 300
        const val N_FR = 6
        const val N_SP = 11
        const val TR_N = 48
        const val STRIDE = 14f
        const val BETA = 0.6f
    }

    // ───────── 蜘蛛状态 ─────────
    private var st = S_WAIT
    private var timer = 0f
    private var gap = 20f
    private var age = 0f
    private var life = 40f
    private var cd = 0f
    private var clock = 0f
    private var mix = 0f
    private var inited = false
    private var lastTouch = -10f
    private var prevSt = S_WALK
    private var freezeDur = 1f
    private var dead = false

    private var x = 0f
    private var y = 0f
    private var ang = 0f
    private var spd = 0f
    private var want = 0f
    private var turn = 0f
    private var gait = 0f
    private var rest = 1f
    private var yaw = 0f
    private var elev = 0f
    private var curl = 0f             // 腿蜷缩（受惊 / 装死 / 吊在丝上）
    private var crouch = 0f           // 跳前下蹲
    private var liftH = 0f            // 跳跃高度 0..1
    private var probe = 0f            // 前腿探路
    private var groom = 0f            // 前腿梳理
    private var pauseKind = 0
    private var burst = true
    private var burstT = 0f
    private var fleeAng = 0f
    private var fleeDur = 2f

    // ───────── 种类参数 ─────────
    private var kind = SpiderKind.ORB
    var scaleK = 1f                          // 成长带来的体型倍数
    private var sizeDp = 15f
    private var legK = 1f
    private var legW = 1f
    private var abdL = 42f
    private var abdW = 23f
    private var cepW = 12f
    private var hairy = 0f
    private var walkSpd = 22f
    private var colA = 0; private var colB = 0; private var colC = 0
    private var colCep = 0; private var colLeg = 0; private var colLeg2 = 0
    private var abdShader: Shader? = null
    private var cepShader: Shader? = null
    private var seedF = 0f

    // ───────── 丝：保险丝、垂丝 ─────────
    private val trX = FloatArray(TR_N)
    private val trY = FloatArray(TR_N)
    private var trN = 0
    private var trLastX = 0f
    private var trLastY = 0f
    private var dlAx = 0f             // 垂丝 / 保险丝的固定端
    private var dlAy = 0f
    private var dlFade = 0f
    private var dropX = 0f
    private var dropY = 0f
    private var dropAnchorY = 0f
    private var climbAx = 0f
    private var climbAy = 0f
    private var hang = 0f

    // ───────── 蛛网 ─────────
    private var webOn = false
    private var webAlpha = 1f
    private var webFading = false
    private var building = false
    private var hubX = 0f
    private var hubY = 0f
    private var webR = 30f
    private var buildDur = 30f
    private var buildT = 0f
    private var webL = 1f
    private var webShake = 0f
    private var sensing = false                // 正在"听"网上的振动、判断猎物在哪个方向
    private var senseT = 0f
    private var webAge = 0f
    private var webLife = 90f
    private val frX = FloatArray(N_FR); private val frY = FloatArray(N_FR)
    private val frA = FloatArray(N_FR); private val frR = FloatArray(N_FR)
    private val segX1 = FloatArray(SEG_MAX); private val segY1 = FloatArray(SEG_MAX)
    private val segX2 = FloatArray(SEG_MAX); private val segY2 = FloatArray(SEG_MAX)
    private val segLen = FloatArray(SEG_MAX); private val segCum = FloatArray(SEG_MAX)
    private val segType = IntArray(SEG_MAX)       // 0 外框，1 辐条 / 乱丝，2 螺旋，3 只走不画
    private var nSeg = 0
    private var pathX = 0f
    private var pathY = 0f
    private var pathAng = 0f

    // ───────── 猎物 ─────────
    private var tgt = -1
    private var preyMode = 0           // 0 无，1 被叼着，2 被包裹
    private var wrapT = 0f
    private var eatT = 0f
    private var eatDur = 6f
    private var stalkT = 0f
    private var jx0 = 0f; private var jy0 = 0f; private var jx1 = 0f; private var jy1 = 0f
    private var pT = 0f

    private var keys: List<RectF> = emptyList()
    private val thr = FloatArray(2)
    private val blobX = FloatArray(7); private val blobY = FloatArray(7); private val blobR = FloatArray(7)

    // ───────── 绘制资源 ─────────
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val rf = RectF()
    private val legBuf = FloatArray(4)
    private val hipYs = floatArrayOf(-20f, -13f, -6f, 1f)
    private val restXs = floatArrayOf(42f, 64f, 62f, 44f)
    private val restYs = floatArrayOf(-66f, -34f, 8f, 54f)

    // ───────── 工具 ─────────
    var lookSeed = 0L                                        // 外观种子：非 0 时，种类和颜色每次出生都一样
    private var lookRng: Random = Random.Default
    private fun rnd(a: Float, b: Float) = a + lookRng.nextFloat() * (b - a)
    private fun deg(r: Float) = r * 57.29578f
    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun unit() = sizeDp * dp * scaleK / 70f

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
        fillP.shader = null
        fillP.color = withAlpha(color, a)
        return fillP
    }

    private fun jit(col: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(col, hsv)
        hsv[0] = (hsv[0] + rnd(-7f, 7f) + 360f) % 360f
        hsv[1] = (hsv[1] * rnd(0.9f, 1.1f)).coerceIn(0f, 1f)
        hsv[2] = (hsv[2] * rnd(0.9f, 1.1f)).coerceIn(0f, 1f)
        return Color.HSVToColor(Color.alpha(col), hsv)
    }

    private fun mixCol(x0: Int, y0: Int, t: Float): Int {
        fun ch(p: Int, q: Int) = (p + (q - p) * t).toInt()
        return Color.argb(255, ch(Color.red(x0), Color.red(y0)), ch(Color.green(x0), Color.green(y0)),
            ch(Color.blue(x0), Color.blue(y0)))
    }

    private fun arriveSpeed(d: Float, angDiff: Float, maxSpd: Float, turnRate: Float): Float {
        val radius = maxSpd / turnRate
        var sp = maxSpd
        if (d < 2.5f * radius) sp = min(sp, 6f * dp + d * turnRate * 0.8f)
        val mis = abs(angDiff)
        if (mis > 0.8f) sp *= 1f - 0.6f * min(1f, (mis - 0.8f) / 1.5f)
        return sp
    }

    private fun edgeAngle(px: Float, py: Float, m: Float): Float =
        if (px < area.left + m || px > area.right - m || py < area.top + m || py > area.bottom - m)
            atan2(area.centerY() - py, area.centerX() - px) else Float.NaN

    private fun onKeyAt(px: Float, py: Float): Boolean {
        for (r in keys) if (r.contains(px, py)) return true
        return false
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
    fun setKeys(list: List<RectF>) { keys = list }

    /** 手指按下：蛛网会震动；蜘蛛受惊（逃跑、僵住、装死） */
    fun onDown(px: Float, py: Float) {
        lastTouch = clock
        if (st == S_WAIT) return
        val d = hypot(px - x, py - y)
        if (webOn && hypot(px - hubX, py - hubY) < webR + 20f * dp) webShake = 1f
        when (st) {
            S_SIT, S_BUILD, S_TEAR -> if (d < 70f * dp) startFreeze(rnd(1f, 2f), false)
            S_WALK, S_PAUSE, S_STALK, S_ENTER, S_GOWEB -> if (d < 60f * dp) {
                if (Random.nextFloat() < 0.3f) startFreeze(rnd(2f, 3.5f), true)         // 装死
                else startFlee(px, py)
            }
            else -> {}
        }
    }

    fun release() { enabled = false }

    // ───────── 出生 / 复位 ─────────
    private fun reset() {
        st = S_WAIT; timer = 0f; gap = rnd(gapMinSec, gapMaxSec)
        webOn = false; building = false; preyMode = 0; tgt = -1; dlFade = 0f
    }

    private fun spawn() {
        lookRng = if (lookSeed != 0L) Random(lookSeed) else Random.Default
        kind = when (lookRng.nextInt(10)) {
            0, 1, 2 -> SpiderKind.ORB
            3, 4, 5 -> SpiderKind.JUMPING
            6, 7 -> SpiderKind.WOLF
            else -> SpiderKind.COBWEB
        }
        seedF = rnd(0f, 10f)
        when (kind) {
            SpiderKind.ORB -> {
                sizeDp = 15f; legK = 1f; legW = 1f; abdL = 42f; abdW = 23f; cepW = 12f; hairy = 0.4f; walkSpd = 22f
                colA = jit(0xFFA07C4C.toInt()); colB = jit(0xFF5A4126.toInt()); colC = 0xFFF4EBD6.toInt()
                colCep = jit(0xFF6B4B2A.toInt()); colLeg = jit(0xFF8A6238.toInt()); colLeg2 = jit(0xFF3A2614.toInt())
            }
            SpiderKind.JUMPING -> {
                sizeDp = 9.5f; legK = 0.62f; legW = 1.55f; abdL = 30f; abdW = 14f; cepW = 13f; hairy = 1f; walkSpd = 28f
                colA = jit(0xFF17130F.toInt()); colB = jit(0xFF0A0806.toInt()); colC = 0xFFF0EBDD.toInt()
                colCep = jit(0xFF1A1511.toInt()); colLeg = jit(0xFF2A221B.toInt()); colLeg2 = 0xFFE8E2D0.toInt()
            }
            SpiderKind.WOLF -> {
                sizeDp = 14f; legK = 0.95f; legW = 1.3f; abdL = 40f; abdW = 17f; cepW = 14f; hairy = 1f; walkSpd = 40f
                colA = jit(0xFF7A5C3A.toInt()); colB = jit(0xFF3E2C1A.toInt()); colC = jit(0xFFCDB588.toInt())
                colCep = jit(0xFF5E4630.toInt()); colLeg = jit(0xFF7A5C3A.toInt()); colLeg2 = jit(0xFF3A2A1A.toInt())
            }
            SpiderKind.COBWEB -> {
                sizeDp = 10.5f; legK = 1.15f; legW = 0.7f; abdL = 34f; abdW = 21f; cepW = 10f; hairy = 0.2f; walkSpd = 24f
                colA = jit(0xFF8C7A64.toInt()); colB = jit(0xFF4A3C2E.toInt()); colC = 0xFFD8CBB0.toInt()
                colCep = jit(0xFFB08A50.toInt()); colLeg = jit(0xFFB0804A.toInt()); colLeg2 = jit(0xFF4A3420.toInt())
            }
        }
        lookRng = Random.Default
        val ac = abdL * 0.42f
        abdShader = RadialGradient(-abdW * 0.3f, ac - abdL * 0.15f, abdL * 0.8f,
            intArrayOf(mixCol(colA, 0xFFFFFFFF.toInt(), 0.22f), colA, colB),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        cepShader = RadialGradient(-cepW * 0.25f, -20f, 26f,
            intArrayOf(mixCol(colCep, 0xFFFFFFFF.toInt(), 0.2f), colCep, mixCol(colCep, 0xFF000000.toInt(), 0.45f)),
            floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)

        age = 0f; life = rnd(35f, 60f); cd = 2f; timer = 0f; webOn = false
        for (k in 0 until 7) { blobX[k] = rnd(-0.65f, 0.65f) * abdW; blobY[k] = rnd(2f, 0.8f * abdL); blobR[k] = rnd(2.5f, 5.5f) }
        spd = 0f; turn = 0f; curl = 0f; crouch = 0f; liftH = 0f; probe = 0f; groom = 0f; hang = 0f
        rest = 1f; gait = Random.nextFloat(); dead = false; preyMode = 0; tgt = -1; trN = 0; dlFade = 0f
        if (Random.nextFloat() < (if (isWeb()) 0.65f else 0.3f)) {         // 垂丝降落
            dropX = rnd(area.left + 0.2f * area.width(), area.right - 0.2f * area.width())
            dropAnchorY = area.top - 40f * dp
            dropY = rnd(area.top + 0.25f * area.height(), area.top + 0.6f * area.height())
            x = dropX; y = area.top - 22f * dp; ang = HALF_PI
            hang = 1f; curl = 0.6f
            dlAx = dropX; dlAy = dropAnchorY; dlFade = 1f
            st = S_DROP
        } else {                                                           // 从左右边缘爬进来
            val left = Random.nextBoolean()
            x = if (left) area.left - 14f * dp else area.right + 14f * dp
            y = rnd(area.top + 0.25f * area.height(), area.bottom - 30f * dp)
            ang = if (left) 0f else PI_F
            st = S_ENTER
        }
        trLastX = x; trLastY = y
    }

    private fun isWeb() = kind == SpiderKind.ORB || kind == SpiderKind.COBWEB

    private fun afterArrive() {
        if (isWeb()) {
            hubX = rnd(area.left + 0.22f * area.width(), area.right - 0.22f * area.width())
            hubY = rnd(area.top + 0.3f * area.height(), area.bottom - 0.3f * area.height())
            webR = min(if (kind == SpiderKind.ORB) 30f * dp else 22f * dp, area.height() * 0.3f)
            buildDur = if (kind == SpiderKind.ORB) 30f else 16f
            buildWeb()
            st = S_GOWEB
        } else {
            st = S_WALK; burst = true; burstT = rnd(0.8f, 2f)
        }
        timer = 0f
    }

    // ───────── 蛛网几何 ─────────
    private fun addSeg(x1: Float, y1: Float, x2: Float, y2: Float, type: Int) {
        if (nSeg >= SEG_MAX) return
        segX1[nSeg] = x1; segY1[nSeg] = y1; segX2[nSeg] = x2; segY2[nSeg] = y2
        segLen[nSeg] = hypot(x2 - x1, y2 - y1)
        segType[nSeg] = type
        nSeg++
    }

    private fun rimRadius(angIn: Float): Float {
        var a = angIn % TWO_PI
        if (a < 0f) a += TWO_PI
        for (j in 0 until N_FR) {
            val a0 = frA[j]
            var a1 = frA[(j + 1) % N_FR]
            if (j == N_FR - 1) a1 += TWO_PI
            var aa = a
            if (aa < frA[0]) aa += TWO_PI
            if (aa >= a0 && aa <= a1) {
                val f = (aa - a0) / max(a1 - a0, 0.001f)
                return lerp(frR[j], frR[(j + 1) % N_FR], f)
            }
        }
        return webR
    }

    private fun buildWeb() {
        nSeg = 0
        for (j in 0 until N_FR) {                                          // 外框顶点（角度保持递增）
            val a = j * TWO_PI / N_FR + rnd(0f, 0.5f)
            val r = webR * rnd(0.95f, 1.2f)
            frA[j] = a; frR[j] = r
            frX[j] = hubX + cos(a) * r; frY[j] = hubY + sin(a) * r
        }
        for (j in 0 until N_FR) {
            val n = (j + 1) % N_FR
            addSeg(frX[j], frY[j], frX[n], frY[n], 0)
        }
        if (kind == SpiderKind.ORB) {
            addSeg(frX[0], frY[0], hubX, hubY, 3)                          // 走到中心
            for (j in 0 until N_SP) {                                      // 辐条：中心 → 边缘，再走回来
                val a = j * TWO_PI / N_SP + rnd(-0.1f, 0.1f)
                val r = rimRadius(a)
                val ex = hubX + cos(a) * r; val ey = hubY + sin(a) * r
                addSeg(hubX, hubY, ex, ey, 1)
                addSeg(ex, ey, hubX, hubY, 3)
            }
            val steps = 160                                                // 螺旋：从外向内盘旋
            val th0 = rnd(0f, TWO_PI)
            var px = hubX; var py = hubY
            for (k in 0..steps) {
                val t = k / steps.toFloat()
                val a = th0 + t * 8f * TWO_PI
                val r = rimRadius(a) * (0.92f * (1f - t) + 0.06f)
                val sx = hubX + cos(a) * r; val sy = hubY + sin(a) * r
                if (k == 0) addSeg(hubX, hubY, sx, sy, 3) else addSeg(px, py, sx, sy, 2)
                px = sx; py = sy
            }
        } else {                                                           // 乱丝网：在外框与内部点之间乱拉
            var cx = frX[0]; var cy = frY[0]
            for (k in 0 until 16) {
                val fromFrame = k % 2 == 0
                val ax: Float; val ay: Float
                if (fromFrame) { val j = Random.nextInt(N_FR); ax = frX[j]; ay = frY[j] }
                else { val a = rnd(0f, TWO_PI); val r = webR * rnd(0.1f, 0.75f); ax = hubX + cos(a) * r; ay = hubY + sin(a) * r }
                val bx: Float; val by: Float
                if (fromFrame) { val a = rnd(0f, TWO_PI); val r = webR * rnd(0.1f, 0.75f); bx = hubX + cos(a) * r; by = hubY + sin(a) * r }
                else { val j = Random.nextInt(N_FR); bx = frX[j]; by = frY[j] }
                addSeg(cx, cy, ax, ay, 3)
                addSeg(ax, ay, bx, by, 1)
                cx = bx; cy = by
            }
            addSeg(cx, cy, hubX, hubY, 3)
        }
        var cum = 0f
        for (s in 0 until nSeg) { cum += segLen[s]; segCum[s] = cum }
        webL = max(cum, 1f)
    }

    private fun startBuild() {
        webOn = true; webAlpha = 1f; webFading = false; building = true
        buildT = 0f; webShake = 0f; webAge = 0f; webLife = rnd(70f, 120f)
    }

    private fun pathAt(dist: Float) {
        var s = 0
        while (s < nSeg - 1 && segCum[s] < dist) s++
        val start = segCum[s] - segLen[s]
        val f = if (segLen[s] > 0.001f) ((dist - start) / segLen[s]).coerceIn(0f, 1f) else 1f
        pathX = lerp(segX1[s], segX2[s], f)
        pathY = lerp(segY1[s], segY2[s], f)
        pathAng = atan2(segY2[s] - segY1[s], segX2[s] - segX1[s])
    }

    // ───────── 状态切换 ─────────
    private fun startFreeze(dur: Float, playDead: Boolean) {
        if (st == S_FREEZE) return
        prevSt = st; st = S_FREEZE; timer = 0f; freezeDur = dur; dead = playDead
    }

    private fun startFlee(fx: Float, fy: Float) {
        st = S_FLEE; timer = 0f; fleeDur = rnd(1.5f, 2.5f)
        fleeAng = atan2(y - fy, x - fx) + rnd(-0.4f, 0.4f)
    }

    private fun startPause() {
        st = S_PAUSE; timer = 0f
        pauseKind = Random.nextInt(3)                     // 0 张望，1 梳理，2 僵住
        freezeDur = rnd(1.2f, 3f)
    }

    private fun startLeave() {
        if (webOn) { webFading = true; building = false }
        if (isWeb() || Random.nextFloat() < 0.4f) {       // 吐丝顺着丝爬上去
            climbAx = x.coerceIn(area.left + 30f * dp, area.right - 30f * dp)
            climbAy = area.top - 40f * dp
        } else climbAx = Float.NaN
        st = S_LEAVE; timer = 0f; preyMode = 0
    }

    private fun finish() {
        st = S_WAIT; timer = 0f; gap = rnd(gapMinSec, gapMaxSec); preyMode = 0; tgt = -1
        if (webOn) webFading = true
    }

    private fun nearestPrey(px: Float, py: Float, r: Float): Int {
        val w = world ?: return -1
        var best = -1
        var bd = r
        for (i in 0 until w.preyCount()) {
            if (!w.preyAvailable(i)) continue
            val d = hypot(w.preyX(i) - px, w.preyY(i) - py)
            if (d < bd) { bd = d; best = i }
        }
        return best
    }

    // ───────── 每帧更新 ─────────
    fun update(rawDt: Float): Boolean {
        val dt = min(max(rawDt, 0f), 0.05f)              // 从后台恢复、掉帧时不会瞬移
        if (!enabled) return false
        clock += dt
        mix = (mix + (if (active) dt else -dt) / 0.8f).coerceIn(0f, 1f)
        if (!inited) {
            if (area.isEmpty) return false
            inited = true; gap = rnd(10f, 25f)
        }
        if (!active && mix <= 0f) {
            if (st != S_WAIT || webOn) reset()
            return false
        }
        if (webOn && webFading) {
            webAlpha -= dt / 22f
            if (webAlpha <= 0f) { webOn = false; webFading = false }
        }
        webShake = max(0f, webShake - dt / 1.6f)
        dlFade = max(0f, dlFade - dt / 4f)
        updateSpider(dt)
        return true
    }

    private fun updateSpider(dt: Float) {
        if (st == S_WAIT) {
            timer += dt
            if (active && timer >= gap) spawn()
            return
        }
        timer += dt; age += dt; cd = max(0f, cd - dt)
        val px0 = x; val py0 = y; val ang0 = ang
        val w = world
        want = 0f
        if ((st == S_SIT || st == S_BUILD) && !webOn) startLeave()      // 网被扯没了，蜘蛛离开
        var controlled = false                           // 位置由状态自己控制，不走统一的速度积分

        when (st) {
            S_DROP -> {
                controlled = true
                val remain = dropY - y
                y += min(38f * dp, 6f * dp + remain * 1.6f) * dt
                x = dropX + sin(clock * 1.7f + seedF) * 1.4f * dp
                ang = HALF_PI + 0.25f * sin(clock * 0.7f + seedF)
                if (remain < 1.5f * dp) {
                    dlAx = dropX; dlAy = dropAnchorY; dlFade = 1f
                    afterArrive()
                }
            }
            S_ENTER -> {
                want = 32f * dp
                if (x > area.left + 18f * dp && x < area.right - 18f * dp) afterArrive()
            }
            S_WALK, S_PAUSE -> {
                if (st == S_WALK) {
                    burstT -= dt
                    if (burstT <= 0f) {                              // 走走停停
                        if (Random.nextFloat() < 0.45f) startPause() else burstT = rnd(0.8f, 2.2f)
                    }
                    if (st == S_WALK) {
                        want = walkSpd * dp
                        turn += ((Random.nextFloat() - 0.5f) * 6f - turn * 2f) * dt
                        turn = turn.coerceIn(-1.4f, 1.4f)
                        ang += turn * dt
                        val e = edgeAngle(x, y, 28f * dp)
                        if (!e.isNaN()) ang = turnToward(ang, e, 2f, dt)
                        if (age > life) startLeave()
                    }
                } else {
                    when (pauseKind) {
                        0 -> ang += 0.6f * sin(clock * 2.2f + seedF) * dt           // 左右张望
                        else -> {}
                    }
                    if (timer >= freezeDur) { st = S_WALK; burstT = rnd(0.8f, 2.2f); timer = 0f }
                }
                if (w != null && (st == S_WALK || st == S_PAUSE) && !isWeb()) {
                    if (cd <= 0f && Random.nextFloat() < 4f * dt) {   // 发现猎物
                        val r = if (kind == SpiderKind.WOLF) 150f * dp else 120f * dp
                        val p = nearestPrey(x, y, r)
                        if (p >= 0) { tgt = p; st = S_STALK; timer = 0f; stalkT = 0f }
                    }
                    if (st != S_STALK && w.threatAt(x, y, 95f * dp, thr)) startFlee(thr[0], thr[1])
                }
            }
            S_STALK -> {
                val ww = w
                if (ww == null || tgt < 0 || !ww.preyAvailable(tgt) || timer > 7f) { st = S_WALK; cd = 3f; timer = 0f }
                else {
                    val dx = ww.preyX(tgt) - x; val dy = ww.preyY(tgt) - y
                    val d = hypot(dx, dy)
                    val dir = atan2(dy, dx)
                    val diff = wrap(dir - ang)
                    ang = turnToward(ang, dir, if (kind == SpiderKind.JUMPING) 9f else 5f, dt)
                    if (kind == SpiderKind.JUMPING) {                // 跳蛛：一小步一小步地潜行，停顿时死盯着猎物
                        stalkT += dt
                        want = if ((stalkT % 0.6f) < 0.35f) 34f * dp else 0f
                        probe = 0.5f
                    } else want = arriveSpeed(d, diff, 78f * dp, 5f)
                    val jr = if (kind == SpiderKind.JUMPING) 24f * dp else 20f * dp
                    if (d < jr && abs(diff) < 0.3f) {
                        st = S_POUNCE; pT = 0f; timer = 0f
                        jx0 = x; jy0 = y
                        val len = min(d, 30f * dp)
                        jx1 = x + cos(dir) * len; jy1 = y + sin(dir) * len
                    }
                    if (st == S_STALK && ww.threatAt(x, y, 80f * dp, thr)) startFlee(thr[0], thr[1])
                }
            }
            S_POUNCE -> {
                controlled = true
                pT += dt
                if (pT < 0.28f) {                                    // 下蹲蓄力，对准目标
                    crouch = pT / 0.28f
                    w?.let { if (tgt >= 0 && it.preyAvailable(tgt)) ang = turnToward(ang, atan2(it.preyY(tgt) - y, it.preyX(tgt) - x), 12f, dt) }
                } else {
                    val lt = ((pT - 0.28f) / 0.22f).coerceIn(0f, 1f)
                    val e = 1f - (1f - lt) * (1f - lt)
                    x = lerp(jx0, jx1, e); y = lerp(jy0, jy1, e)
                    liftH = sin(PI_F * lt)
                    crouch = max(0f, crouch - dt * 8f)
                    dlAx = jx0; dlAy = jy0; dlFade = 1f              // 跳跃时拖着保险丝
                    if (lt >= 1f) {
                        liftH = 0f
                        val ww = w
                        if (ww != null && tgt >= 0 && ww.preyAvailable(tgt) &&
                            hypot(ww.preyX(tgt) - x, ww.preyY(tgt) - y) < 11f * dp && Random.nextFloat() < 0.85f && ww.preyTake(tgt)) {
                            st = S_EAT; timer = 0f; eatT = 0f; eatDur = rnd(5f, 7f); preyMode = 1
                        } else { st = S_PAUSE; pauseKind = 2; freezeDur = 1.2f; timer = 0f; cd = 3f }   // 扑空
                    }
                }
            }
            S_EAT -> {
                eatT += dt
                if (eatT >= eatDur) {
                    preyMode = 0; cd = 6f; timer = 0f
                    if (isWeb()) { st = S_SIT; timer = 0f } else { st = S_WALK; burstT = rnd(0.8f, 2f) }
                }
            }
            S_FLEE -> {
                want = 95f * dp
                ang = turnToward(ang, fleeAng + 0.3f * sin(clock * 10f), 10f, dt)
                val e = edgeAngle(x, y, 24f * dp)
                if (!e.isNaN()) fleeAng = e
                if (timer >= fleeDur) { st = S_WALK; burstT = rnd(0.8f, 2f); cd = 5f; timer = 0f }
            }
            S_FREEZE -> {
                if (timer >= freezeDur) { st = prevSt; timer = 0f; dead = false }
            }
            S_GOWEB -> {                                         // 先走到外框的起点，再开始织
                val dx = frX[0] - x; val dy = frY[0] - y
                val d = hypot(dx, dy)
                val dir = atan2(dy, dx)
                ang = turnToward(ang, dir, 4f, dt)
                want = arriveSpeed(d, wrap(dir - ang), walkSpd * 1.4f * dp, 4f)
                if (d < 5f * dp) { startBuild(); st = S_BUILD; timer = 0f }
            }
            S_BUILD -> {
                controlled = true
                buildT += dt
                val prog = (buildT / buildDur).coerceIn(0f, 1f)
                pathAt(prog * webL)
                x = pathX; y = pathY
                ang = turnToward(ang, pathAng, 14f, dt)
                if (prog >= 1f) { building = false; st = S_SIT; timer = 0f }
            }
            S_SIT -> {
                x += (hubX - x) * min(1f, 4f * dt); y += (hubY - y) * min(1f, 4f * dt)
                if (!sensing) ang = turnToward(ang, HALF_PI, 3f, dt)  // 头朝下倒挂
                probe = 0.35f + 0.25f * sin(clock * 1.3f)
                webAge += dt
                if (w != null && cd <= 0f) {                          // 有猎物撞上网：先靠腿感知振动，判断方向，再扑过去
                    val p = nearestPrey(hubX, hubY, webR * 0.85f)
                    if (p >= 0) {
                        if (!sensing) { sensing = true; senseT = rnd(0.7f, 1.3f) }
                        senseT -= dt
                        ang = turnToward(ang, atan2(w.preyY(p) - y, w.preyX(p) - x), 4f, dt)   // 把身体转向振动传来的方向
                        probe = 0.7f + 0.2f * sin(clock * 14f)                                  // 前腿紧张地颤动
                        if (senseT <= 0f) {
                            sensing = false
                            tgt = p; w.preyStuck(p, true); webShake = 1f; st = S_RUSH; timer = 0f
                        }
                    } else sensing = false
                } else sensing = false
                if (webAge > webLife) { st = S_TEAR; timer = 0f }
                if (w != null && w.threatAt(hubX, hubY, 60f * dp, thr)) startLeave()
            }
            S_RUSH -> {
                sensing = false
                val ww = w
                if (ww == null || tgt < 0 || !ww.preyAvailable(tgt)) { st = S_SIT; timer = 0f; cd = 3f }
                else {
                    val dx = ww.preyX(tgt) - x; val dy = ww.preyY(tgt) - y
                    val d = hypot(dx, dy)
                    val dir = atan2(dy, dx)
                    ang = turnToward(ang, dir, 8f, dt)
                    want = arriveSpeed(d, wrap(dir - ang), 70f * dp, 8f)
                    webShake = max(webShake, 0.6f)
                    if (d < 7f * dp) {
                        if (ww.preyTake(tgt)) { st = S_WRAP; wrapT = 0f; preyMode = 2; timer = 0f }
                        else { ww.preyStuck(tgt, false); st = S_SIT; timer = 0f; cd = 3f }
                    }
                }
            }
            S_WRAP -> {
                wrapT = min(1f, wrapT + dt / 4.5f)
                ang += 1.6f * sin(clock * 5f) * dt                    // 边转边吐丝
                if (wrapT >= 1f) { st = S_CARRY; timer = 0f }
            }
            S_CARRY -> {
                val dx = hubX - x; val dy = hubY - y
                val d = hypot(dx, dy)
                val dir = atan2(dy, dx)
                ang = turnToward(ang, dir, 5f, dt)
                want = arriveSpeed(d, wrap(dir - ang), 40f * dp, 5f)
                if (d < 4f * dp) { st = S_EAT; eatT = 0f; eatDur = 8f; timer = 0f }
            }
            S_TEAR -> {
                x += (hubX - x) * min(1f, 4f * dt); y += (hubY - y) * min(1f, 4f * dt)
                webFading = true; webAlpha = max(0f, webAlpha - dt / 5f)
                probe = 0.3f
                if (webAlpha <= 0f) { webOn = false; webFading = false; startLeave() }
            }
            S_LEAVE -> {
                if (climbAx.isNaN()) {                                // 走出画面
                    val left = x < area.centerX()
                    ang = turnToward(ang, if (left) PI_F else 0f, 3f, dt)
                    want = 45f * dp
                    if (x < area.left - 24f * dp || x > area.right + 24f * dp) finish()
                } else {                                              // 先走到上方，再吐丝爬上去
                    val tx = climbAx; val ty = area.top + 34f * dp
                    val dx = tx - x; val dy = ty - y
                    val d = hypot(dx, dy)
                    val dir = atan2(dy, dx)
                    ang = turnToward(ang, dir, 4f, dt)
                    want = arriveSpeed(d, wrap(dir - ang), 40f * dp, 4f)
                    if (d < 6f * dp) { st = S_CLIMB; timer = 0f }
                }
            }
            S_CLIMB -> {
                controlled = true
                ang = turnToward(ang, -HALF_PI, 6f, dt)
                y -= 26f * dp * dt
                x += (climbAx - x) * min(1f, 3f * dt)
                dlAx = climbAx; dlAy = climbAy; dlFade = 1f
                if (y < area.top - 24f * dp) finish()
            }
        }

        // 统一的移动与步态
        if (!controlled) {
            val nerv = if (clock - lastTouch < 1.2f && st != S_FREEZE) 1.15f else 1f
            spd += (want * nerv - spd) * min(1f, 7f * dt)
            x += cos(ang) * spd * dt
            y += sin(ang) * spd * dt
        } else {
            spd += (hypot(x - px0, y - py0) / max(dt, 0.001f) - spd) * min(1f, 10f * dt)
        }
        val u = unit()
        gait += min(7f, (spd / u) * BETA / (2f * STRIDE * legK)) * dt
        rest += ((if (spd < 3f * dp) 1f else 0f) - rest) * min(1f, 5f * dt)
        yaw += (wrap(ang - ang0) / max(dt, 0.001f) * 0.12f - yaw) * min(1f, 6f * dt)
        val onKey = onKeyAt(x, y)
        elev += ((if (onKey) 1f else 0f) - elev) * min(1f, 9f * dt)

        // 姿态的平滑过渡
        val curlT = when {
            st == S_FREEZE -> if (dead) 1f else 0.75f
            st == S_DROP -> 0.6f
            else -> 0f
        }
        curl += (curlT - curl) * min(1f, 8f * dt)
        if (st != S_POUNCE) crouch = max(0f, crouch - dt * 6f)
        if (st != S_STALK && st != S_SIT && st != S_TEAR) probe = max(0f, probe - dt * 3f)
        val groomT = if (st == S_PAUSE && pauseKind == 1) 1f else 0f
        groom += (groomT - groom) * min(1f, 8f * dt)
        if (st != S_DROP) hang = max(0f, hang - dt * 2f)

        // 保险丝：走路时一路拖着一根细丝
        if (!controlled && st != S_FREEZE) {
            if (hypot(x - trLastX, y - trLastY) > 2.4f * dp) {
                if (trN < TR_N) trN++
                for (k in trN - 1 downTo 1) { trX[k] = trX[k - 1]; trY[k] = trY[k - 1] }
                trX[0] = x; trY[0] = y
                trLastX = x; trLastY = y
            }
        }
    }

    // ───────── 绘制 ─────────
    val posX: Float get() = x
    val posY: Float get() = y
    val sortY: Float get() = y                       // 与其他虫子按纵坐标排序时用
    val hunter: Boolean get() = !isWeb()             // 跳蛛、狼蛛会主动捕猎，蚂蚁靠近会躲

    /** 点 (x, y) 是否落在一张织好的网上：蚂蚁、蜈蚣走进去会被粘住 */
    fun webCatches(px: Float, py: Float): Boolean {
        if (!webOn || webAlpha < 0.4f) return false
        if (building && buildT / buildDur < 0.6f) return false
        return hypot(px - hubX, py - hubY) < webR * 0.95f
    }

    /** 有东西在网上挣扎，整张网颤动 */
    fun shakeWeb() { webShake = max(webShake, 0.8f) }

    /** 网被扯破一部分（amount 0..1）；破得太厉害整张网就没了 */
    fun damageWeb(amount: Float) {
        webAlpha -= amount
        if (webAlpha <= 0.05f) { webOn = false; building = false; webFading = false } else webShake = 1f
    }

    /** 地面层：蛛网。要画在虫子下面 */
    fun drawGround(c: Canvas) {
        if (!enabled || !inited || mix <= 0.01f) return
        val a = (255 * mix * alphaMul).toInt().coerceIn(0, 255)
        if (a > 2) drawWeb(c, a)
    }

    /** 蜘蛛本体和身后的丝 */
    fun drawBody(c: Canvas) {
        if (!enabled || !inited || mix <= 0.01f || st == S_WAIT) return
        val a = (255 * mix * alphaMul).toInt().coerceIn(0, 255)
        if (a <= 2) return
        drawThreads(c, a)
        drawSpider(c, a)
    }

    /** 单独使用时一次画完 */
    fun draw(c: Canvas) { drawGround(c); drawBody(c) }

    private fun silk(a: Int, alphaF: Float, width: Float) {
        strokeP.color = withAlpha(silkColor, (a * alphaF).toInt())
        strokeP.strokeWidth = width
    }

    /** 蛛网：按织网进度逐段画出；织好后挂露珠；被碰到时整体颤动 */
    private fun drawWeb(c: Canvas, a: Int) {
        if (!webOn || webAlpha <= 0.01f) return
        val aw = (a * webAlpha).toInt()
        val dist = if (building) (buildT / buildDur).coerceIn(0f, 1f) * webL else webL
        c.save()
        if (webShake > 0.02f) {
            c.scale(1f + 0.025f * webShake * sin(clock * 26f), 1f + 0.025f * webShake * sin(clock * 26f + 1f), hubX, hubY)
            c.rotate(1.2f * webShake * sin(clock * 19f), hubX, hubY)
        }
        path.rewind()
        var lx = Float.NaN
        var ly = Float.NaN
        for (s in 0 until nSeg) {
            val start = segCum[s] - segLen[s]
            if (dist <= start) break
            if (segType[s] == 3) continue
            val f = ((dist - start) / max(segLen[s], 0.001f)).coerceIn(0f, 1f)
            val ex = lerp(segX1[s], segX2[s], f); val ey = lerp(segY1[s], segY2[s], f)
            if (lx.isNaN() || abs(segX1[s] - lx) > 0.01f || abs(segY1[s] - ly) > 0.01f) path.moveTo(segX1[s], segY1[s])
            path.lineTo(ex, ey)
            lx = ex; ly = ey
        }
        c.save()
        c.translate(0.6f * dp, 0.8f * dp)                              // 丝的暗影，让白丝在浅色按键上也看得见
        strokeP.color = withAlpha(0x66506070, aw); strokeP.strokeWidth = 0.7f * dp
        c.drawPath(path, strokeP)
        c.restore()
        silk(aw, 0.85f, 0.5f * dp)
        c.drawPath(path, strokeP)
        for (s in 0 until nSeg) {                                      // 螺旋丝上的露珠
            if (segType[s] != 2 || s % 6 != 0) continue
            if (dist < segCum[s]) break
            c.drawCircle(segX2[s], segY2[s], 0.85f * dp, fill(0x66DDEEFF, aw))
            c.drawCircle(segX2[s] - 0.25f * dp, segY2[s] - 0.25f * dp, 0.3f * dp, fill(0xCCFFFFFF.toInt(), aw))
        }
        c.restore()
    }

    /** 保险丝、垂丝、爬行时的丝 */
    private fun drawThreads(c: Canvas, a: Int) {
        if (st == S_DROP || st == S_CLIMB || dlFade > 0.02f) {
            val k = if (st == S_DROP || st == S_CLIMB) 1f else dlFade
            silk(a, 0.8f * k, 0.55f * dp)
            c.drawLine(dlAx, dlAy, x, y, strokeP)
        }
        if (trN > 1 && st != S_DROP && st != S_CLIMB) {                 // 身后拖着的保险丝，越远越淡
            val chunk = max(1, trN / 4)
            for (q in 0 until 4) {
                val s0 = q * chunk
                if (s0 >= trN - 1) break
                val s1 = min(trN - 1, (q + 1) * chunk)
                path.rewind()
                path.moveTo(trX[s0], trY[s0])
                for (k in s0 + 1..s1) path.lineTo(trX[k], trY[k])
                silk(a, 0.45f - 0.1f * q, 0.4f * dp)
                c.drawPath(path, strokeP)
            }
        }
    }

    private fun drawSpider(c: Canvas, a: Int) {
        val u = unit() * (1f + 0.07f * elev) * (1f + 0.3f * liftH) * (1f - 0.06f * crouch)
        val rot = deg(ang + HALF_PI)
        val so = (1.2f + 1.8f * elev) * dp * (1f - 0.5f * liftH)
        val lift = liftH * 12f * dp
        val fade = if (st == S_FREEZE && dead) 1f else 1f

        c.save()                                                       // 影子留在地面
        c.translate(x + so, y + so); c.rotate(rot); c.scale(unit(), unit())
        rf.set(-cepW, -31f, cepW, -1f); c.drawOval(rf, fill(0x30000000, (a * (1f - 0.5f * liftH)).toInt()))
        rf.set(-abdW, -2f, abdW, abdL - 2f); c.drawOval(rf, fill(0x30000000, (a * (1f - 0.5f * liftH)).toInt()))
        c.restore()

        c.save()
        c.translate(x, y - lift); c.rotate(rot); c.scale(u, u)
        val swing = if (st == S_DROP) 4f * sin(clock * 1.7f + seedF) else 0f
        if (swing != 0f) c.rotate(swing)
        drawLegs(c, a)
        drawAbdomen(c, a)
        drawCephalothorax(c, a)
        c.restore()
        if (preyMode != 0) drawPrey(c, a)
    }

    private fun drawLegs(c: Canvas, a: Int) {
        val yawK = yaw.coerceIn(-0.5f, 0.5f)
        val bobT = if (st == S_EAT || st == S_WRAP) 1f else 0f
        for (p in 0..3) {
            for (si in 0..1) {
                val s = if (si == 0) -1f else 1f
                var ph = gait + (if ((p + si) % 2 == 0) 0f else 0.5f)    // 四足交替：L1 R2 L3 R4 / R1 L2 R3 L4
                ph -= floor(ph)
                val f: Float
                val lft: Float
                if (ph < BETA) { val t = ph / BETA; f = STRIDE * legK * (1f - 2f * t); lft = 0f }
                else {
                    val t = (ph - BETA) / (1f - BETA); val e = t * t * (3f - 2f * t)
                    f = STRIDE * legK * (-1f + 2f * e); lft = sin(PI_F * t)
                }
                val strideK = (1f - s * yawK).coerceIn(0.55f, 1.45f)
                var fx = s * (restXs[p] * legK - 5f * lft)
                var fy = restYs[p] * legK - f * strideK * (1f - rest)
                if (crouch > 0f) { fx *= 1f - 0.3f * crouch; fy = lerp(fy, hipYs[p] + (p - 1.5f) * 10f, 0.35f * crouch) }
                if (curl > 0f) {                                           // 蜷缩：腿收向身体
                    fx *= 1f - 0.6f * curl
                    fy = lerp(fy, hipYs[p] + (p - 1.5f) * 9f, 0.6f * curl)
                }
                if (p == 0) {                                              // 前腿：探路 / 梳理 / 进食时扒住猎物
                    if (probe > 0.01f) {
                        fy -= probe * (7f + 6f * sin(clock * 8f + si * PI_F))
                        fx += s * probe * 7f * sin(clock * 5.5f + si * 1.3f)
                    }
                    if (groom > 0.01f) {
                        val gx = s * 5f; val gy = -34f + 3f * sin(clock * 12f + si * PI_F)
                        fx += (gx - fx) * groom; fy += (gy - fy) * groom
                    }
                    if (bobT > 0f) { fx = s * 9f; fy = -40f + 2.5f * sin(clock * 9f + si * PI_F) }
                }
                solveLeg(s * 9f, hipYs[p], fx, fy, 40f * legK, 44f * legK, s * (if (p < 2) -1f else 1f))
                val kx = legBuf[0] + s * 6f * legK; val ky = legBuf[1]       // 膝盖向外拱起
                val ex = legBuf[2]; val ey = legBuf[3]
                val dx = ex - kx; val dy = ey - ky
                val dl = max(hypot(dx, dy), 0.001f)
                val ax = ex - dx / dl * 14f * legK; val ay = ey - dy / dl * 14f * legK   // 跗节起点
                strokeP.color = withAlpha(colLeg, a); strokeP.strokeWidth = 3.2f * legW
                c.drawLine(s * 9f, hipYs[p], kx, ky, strokeP)
                strokeP.strokeWidth = 2.5f * legW
                c.drawLine(kx, ky, ax, ay, strokeP)
                strokeP.color = withAlpha(colLeg2, a)                          // 腿上的深色 / 浅色环纹
                strokeP.strokeWidth = 2.7f * legW
                c.drawLine(kx + (ax - kx) * 0.35f, ky + (ay - ky) * 0.35f, kx + (ax - kx) * 0.52f, ky + (ay - ky) * 0.52f, strokeP)
                strokeP.strokeWidth = 1.5f * legW
                c.drawLine(ax, ay, ex, ey, strokeP)
                c.drawLine(ex, ey, ex + dx / dl * 3f, ey + dy / dl * 3f, strokeP)
                c.drawCircle(kx, ky, 2.1f * legW, fill(colLeg2, a))
                if (hairy > 0.05f) {                                           // 腿上的刚毛
                    strokeP.color = withAlpha(colLeg2, (a * 0.5f * hairy).toInt()); strokeP.strokeWidth = 0.6f
                    for (q in 1..3) {
                        val t = q / 4f
                        val mx = kx + (ax - kx) * t; val my = ky + (ay - ky) * t
                        c.drawLine(mx, my, mx - dy / dl * 3.5f * s, my + dx / dl * 3.5f * s, strokeP)
                        c.drawLine(mx, my, mx + dy / dl * 3.5f * s, my - dx / dl * 3.5f * s, strokeP)
                    }
                }
            }
        }
    }

    private fun drawAbdomen(c: Canvas, a: Int) {
        val wig = 0.05f * sin(gait * TWO_PI * 2f) * (1f - rest) + (if (st == S_WRAP) 0.12f * sin(clock * 7f) else 0f)
        c.save()
        c.rotate(deg(wig), 0f, -2f)
        rf.set(-abdW, -2f, abdW, abdL - 2f)
        fillP.style = Paint.Style.FILL; fillP.shader = abdShader; fillP.color = withAlpha(0xFFFFFFFF.toInt(), a)
        c.drawOval(rf, fillP)
        fillP.shader = null
        val my = abdL * 0.5f
        when (kind) {
            SpiderKind.ORB -> {
                rf.set(-6f, 3f, 6f, abdL - 8f); c.drawOval(rf, fill(colB, (a * 0.3f).toInt()))     // 背中线
                val sx = floatArrayOf(0f, 0f, 0f, -8f, 8f, -5f, 5f, -10f, 10f)                    // 十字形白斑
                val sy = floatArrayOf(8f, 16f, 26f, 15f, 15f, 6f, 6f, 25f, 25f)
                val sr = floatArrayOf(3.4f, 2.5f, 3f, 2.7f, 2.7f, 1.9f, 1.9f, 1.9f, 1.9f)
                for (k in sx.indices) {
                    c.drawCircle(sx[k], sy[k], sr[k] * 1.5f, fill(colC, (a * 0.25f).toInt()))
                    c.drawCircle(sx[k], sy[k], sr[k], fill(colC, (a * 0.92f).toInt()))
                }
            }
            SpiderKind.JUMPING -> {
                for (k in 0..2) c.drawCircle(0f, 9f + k * 7.5f, 2.6f - k * 0.45f, fill(colC, (a * 0.9f).toInt()))   // 背上的白点
                strokeP.color = withAlpha(colC, (a * 0.6f).toInt()); strokeP.strokeWidth = 1.6f
                for (s in floatArrayOf(-1f, 1f)) c.drawLine(s * abdW * 0.72f, 4f, s * abdW * 0.6f, 22f, strokeP)
                rf.set(-abdW * 0.55f, 2f, abdW * 0.2f, abdL * 0.4f); c.drawOval(rf, fill(0xFFFFFFFF.toInt(), (a * 0.1f).toInt()))
            }
            SpiderKind.WOLF -> {
                rf.set(-4.5f, 2f, 4.5f, abdL * 0.62f); c.drawOval(rf, fill(colC, (a * 0.85f).toInt()))   // 中央浅色矛形纹
                strokeP.color = withAlpha(colB, (a * 0.8f).toInt()); strokeP.strokeWidth = 1.7f
                for (k in 0..3) {
                    val yy = abdL * 0.5f + k * 5.2f
                    c.drawLine(0f, yy, -abdW * 0.6f, yy + 4f, strokeP); c.drawLine(0f, yy, abdW * 0.6f, yy + 4f, strokeP)
                }
            }
            SpiderKind.COBWEB -> {
                for (k in 0 until 7) c.drawCircle(blobX[k], blobY[k], blobR[k], fill(colB, (a * 0.45f).toInt()))   // 杂色斑块
                strokeP.color = withAlpha(colC, (a * 0.7f).toInt()); strokeP.strokeWidth = 1.5f
                for (k in 0..2) { val yy = 8f + k * 7f; c.drawLine(0f, yy, -9f, yy + 4f, strokeP); c.drawLine(0f, yy, 9f, yy + 4f, strokeP) }
            }
        }
        rf.set(-abdW * 0.6f, 2f, -abdW * 0.05f, abdL * 0.35f)                                       // 高光
        c.drawOval(rf, fill(0xFFFFFFFF.toInt(), (a * (if (kind == SpiderKind.COBWEB) 0.22f else 0.12f)).toInt()))
        if (hairy > 0.3f) {                                                                         // 腹部边缘的绒毛
            strokeP.color = withAlpha(colLeg2, (a * 0.4f).toInt()); strokeP.strokeWidth = 0.6f
            for (k in 0 until 18) {
                val th = k * TWO_PI / 18f
                val ex = cos(th) * abdW; val ey = my - 2f + sin(th) * abdL * 0.5f
                c.drawLine(ex, ey, ex * 1.07f, ey + (ey - my + 2f) * 0.07f, strokeP)
            }
        }
        strokeP.color = withAlpha(0x33000000, a); strokeP.strokeWidth = 1f                           // 腹部轮廓线
        c.drawOval(rf.apply { set(-abdW, -2f, abdW, abdL - 2f) }, strokeP)
        c.restore()
        c.drawCircle(0f, abdL - 3f, 2.2f, fill(colB, a))                                             // 纺器
    }

    private fun drawCephalothorax(c: Canvas, a: Int) {
        rf.set(-cepW, -32f, cepW, -1f)
        fillP.style = Paint.Style.FILL; fillP.shader = cepShader; fillP.color = withAlpha(0xFFFFFFFF.toInt(), a)
        c.drawOval(rf, fillP)
        fillP.shader = null
        strokeP.color = withAlpha(0x33000000, a); strokeP.strokeWidth = 0.9f                         // 头胸部的沟
        c.drawLine(0f, -14f, 0f, -4f, strokeP)
        for (s in floatArrayOf(-1f, 1f)) c.drawLine(s * 2f, -10f, s * cepW * 0.8f, -16f, strokeP)
        if (kind == SpiderKind.WOLF) {                                                                // 狼蛛头胸部两条浅色纵纹
            strokeP.color = withAlpha(colC, (a * 0.75f).toInt()); strokeP.strokeWidth = 2.6f
            for (s in floatArrayOf(-1f, 1f)) c.drawLine(s * 6f, -28f, s * 6.5f, -6f, strokeP)
        }
        if (kind == SpiderKind.ORB) {
            rf.set(-4f, -20f, 4f, -6f); c.drawOval(rf, fill(colC, (a * 0.35f).toInt()))
        }

        // 螯肢与须肢
        val chew = if (st == S_EAT) 0.9f * sin(clock * 14f) else 0f
        val chelCol = if (kind == SpiderKind.JUMPING) 0xFF2FD0A0.toInt() else mixCol(colCep, 0xFF000000.toInt(), 0.35f)
        for (s in floatArrayOf(-1f, 1f)) {
            strokeP.color = withAlpha(chelCol, a); strokeP.strokeWidth = 3.4f
            c.drawLine(s * 2.6f, -30f, s * 2.6f, -36f + chew * s, strokeP)
            if (kind == SpiderKind.JUMPING) {                                                         // 跳蛛螯肢的金属光泽
                strokeP.color = withAlpha(0xCCFFFFFF.toInt(), (a * 0.5f).toInt()); strokeP.strokeWidth = 0.9f
                c.drawLine(s * 2.2f, -31f, s * 2.2f, -35f, strokeP)
            }
            strokeP.color = withAlpha(0xFF2A1208.toInt(), a); strokeP.strokeWidth = 1.2f
            c.drawLine(s * 2.6f, -36f + chew * s, s * 1.8f, -39f, strokeP)                           // 毒牙
            val tw = sin(clock * 4.5f + s) * 1.2f * (1f + probe) + (if (st == S_EAT) 1.5f * sin(clock * 11f) else 0f)
            path.rewind()
            path.moveTo(s * 5.5f, -30f)
            path.quadTo(s * (9f + tw), -37f, s * (8f + tw), -44f)
            strokeP.color = withAlpha(colLeg, a); strokeP.strokeWidth = 2.3f
            c.drawPath(path, strokeP)
            c.drawCircle(s * (8f + tw), -44f, 1.9f, fill(colLeg2, a))                                // 须肢末端
        }

        // 眼睛：按种类排布，黑色玻璃质感 + 高光
        val eye = 0xFF050505.toInt()
        val ex: FloatArray; val ey: FloatArray; val er: FloatArray
        when (kind) {
            SpiderKind.JUMPING -> {
                ex = floatArrayOf(3.2f, -3.2f, 8.5f, -8.5f, 8.6f, -8.6f, 9.5f, -9.5f)
                ey = floatArrayOf(-27.5f, -27.5f, -25f, -25f, -17f, -17f, -13.5f, -13.5f)
                er = floatArrayOf(3.7f, 3.7f, 2.6f, 2.6f, 1f, 1f, 2.2f, 2.2f)
            }
            SpiderKind.WOLF -> {
                ex = floatArrayOf(3.5f, -3.5f, 7.5f, -7.5f, 5.5f, -5.5f, 9.5f, -9.5f)
                ey = floatArrayOf(-27f, -27f, -26f, -26f, -20f, -20f, -14f, -14f)
                er = floatArrayOf(1.4f, 1.4f, 1.4f, 1.4f, 3f, 3f, 2.2f, 2.2f)
            }
            else -> {
                ex = floatArrayOf(2.2f, -2.2f, 2.2f, -2.2f, 6.5f, -6.5f, 6.5f, -6.5f)
                ey = floatArrayOf(-26.5f, -26.5f, -23.5f, -23.5f, -25.5f, -25.5f, -22.5f, -22.5f)
                er = floatArrayOf(1.5f, 1.5f, 1.5f, 1.5f, 1.4f, 1.4f, 1.4f, 1.4f)
            }
        }
        for (k in ex.indices) {
            if (kind == SpiderKind.JUMPING && k < 2) c.drawCircle(ex[k], ey[k], er[k] + 0.8f, fill(0xFF6B5A3A.toInt(), (a * 0.7f).toInt()))   // 大眼的虹彩圈
            c.drawCircle(ex[k], ey[k], er[k], fill(eye, a))
            c.drawCircle(ex[k] - er[k] * 0.3f, ey[k] - er[k] * 0.3f, er[k] * 0.28f, fill(0xFFFFFFFF.toInt(), a))
        }
        if (kind == SpiderKind.JUMPING) {                                                             // 眼周的白色绒毛
            strokeP.color = withAlpha(colC, (a * 0.7f).toInt()); strokeP.strokeWidth = 0.9f
            for (k in 0 until 7) { val th = -2.6f + k * 0.35f; c.drawLine(cos(th) * 7f, -26f + sin(th) * 4f, cos(th) * 10f, -26f + sin(th) * 6f, strokeP) }
        }
    }

    /** 被叼着或被包裹的猎物（蚂蚁大小） */
    private fun drawPrey(c: Canvas, a: Int) {
        val u = unit()
        val front = if (preyMode == 2 && st == S_CARRY) 44f else 40f
        val mx = x + cos(ang) * front * u
        val my = y + sin(ang) * front * u
        val shrink = if (st == S_EAT) 1f - 0.85f * (eatT / eatDur) else 1f
        val len = 14f * dp * shrink
        val wid = 5f * dp * shrink
        val wp = if (preyMode == 2) (if (st == S_WRAP) wrapT else 1f) else 0f
        c.save()
        c.translate(mx, my); c.rotate(deg(ang) + (if (preyMode == 1) 90f else 0f))
        if (wp < 1f) {                                              // 还没被完全包住：能看到蚂蚁在挣扎
            val struggle = (1f - wp) * (if (preyMode == 1) 0.6f else 1f)
            rf.set(-len * 0.5f, -wid * 0.5f, len * 0.5f, wid * 0.5f)
            c.drawOval(rf, fill(0xFF2A1F18.toInt(), (a * (1f - wp * 0.8f)).toInt()))
            c.drawCircle(len * 0.5f, 0f, wid * 0.42f, fill(0xFF2A1F18.toInt(), (a * (1f - wp * 0.8f)).toInt()))
            strokeP.color = withAlpha(0xFF2A1F18.toInt(), (a * (1f - wp)).toInt()); strokeP.strokeWidth = 0.7f * dp
            for (k in 0..2) for (sd in floatArrayOf(-1f, 1f)) {
                val lx = (-0.25f + k * 0.25f) * len
                c.drawLine(lx, 0f, lx + 2f * dp * sin(clock * 22f + k) * struggle, sd * wid * (0.9f + 0.4f * sin(clock * 18f + k + sd) * struggle), strokeP)
            }
        }
        if (wp > 0.02f) {                                           // 白色的丝茧，越裹越厚
            rf.set(-len * 0.62f, -wid * 0.75f, len * 0.62f, wid * 0.75f)
            c.drawOval(rf, fill(0xFFF2F4F7.toInt(), (a * min(1f, wp * 1.1f)).toInt()))
            strokeP.color = withAlpha(0xFFB9C2CE.toInt(), (a * wp).toInt()); strokeP.strokeWidth = 0.5f * dp
            for (k in 0..5) {
                val t = -0.5f + k / 5f
                val sh = sin(clock * 6f + k) * 0.15f * wid
                c.drawLine(t * len, -wid * 0.7f + sh, t * len + len * 0.12f, wid * 0.7f - sh, strokeP)
            }
            strokeP.color = withAlpha(0x33000000, (a * wp).toInt()); strokeP.strokeWidth = 0.6f * dp
            c.drawOval(rf, strokeP)
        }
        c.restore()
    }
}

/* ═════════════ 使用 ═════════════

// 单独使用（先预览外观和行为，蜘蛛只会爬、织网、休息）
private val spider = SpiderField(dp)

// 布局变化时
spider.area.set(0f, 0f, w.toFloat(), h.toFloat())
spider.setKeys(keys.map { it.rect })

// onDraw：先画按键，再画蜘蛛（蛛网和蜘蛛都画在按键上面）
val moving = spider.update(dt)
// ... 画按键 ...
spider.draw(canvas)
if (moving) postInvalidateOnAnimation()

// 触摸按下
spider.onDown(e.x, e.y)

// 接入蚂蚁 / 蜈蚣：让 CritterField 实现 SpiderWorld，再 spider.world = critters
//   preyCount()         = antCount
//   preyAvailable(i)    = 蚂蚁 i 处于 WALK / PAUSE / SEEK / CARRY 等可见且没被抓的状态
//   preyX / preyY       = aX[i] / aY[i]
//   preyStuck(i, true)  = 让蚂蚁停下并挣扎（false 则恢复）
//   preyTake(i)         = 蚂蚁消失（和被蜈蚣吃掉一样走"被吃"流程，血迹可复用 BloodFx）
//   threatAt(x,y,r,out) = 蜈蚣、蛇是否在附近，并给出它的位置
// 绘制顺序：蛛网在最下，蚂蚁蜈蚣蛇在中间，蜘蛛按纵坐标一起参与排序（见 CritterField.drawCritters）。

// 可调：
//   spider.gapMinSec / gapMaxSec   出现间隔
//   spider.silkColor               蛛丝颜色
═══════════════════════════════════ */
