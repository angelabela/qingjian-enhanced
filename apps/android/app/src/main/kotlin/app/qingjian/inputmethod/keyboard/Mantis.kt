package app.qingjian.inputmethod.keyboard

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 螳螂：可领养物种，伏击型捕食者。
 *
 * 真实习性：
 *   · 走路像叶子被风吹：身体前后左右轻轻摇晃，走走停停，停下时只转头
 *   · 发现猎物后不追，而是慢慢逼近到一个前肢能够到的距离，头一直盯着猎物转，然后闪电般伸出捕捉足
 *   · 捕捉足平时收拢成"祈祷"的样子（股节朝前，胫节折回），带刺的内侧夹住猎物
 *   · 被天敌或手指惊扰时先做"威吓展示"：前身抬起，捕捉足向两侧张开，翅膀完全展开，然后才逃
 *   · 吃完会停下来梳理前足和触角
 *   · 三种体色：绿色、褐色、粉白（兰花螳螂），由个体的外观种子决定
 *
 * 接入：critters.addCreature(Mantis(dp))
 */
class Mantis(private val dp: Float) : Creature {

    companion object {
        val SPECIES: Species = FoodWeb.register(Species("mantis", "螳螂", 3, 34f, 24f, 95f, 90f, 130f, 25f, 45f, 40f)).also {
            FoodWeb.link(it, FoodWeb.ANT)               // 螳螂吃蚂蚁
            FoodWeb.link(FoodWeb.SNAKE, it)             // 蛇吃螳螂
            it.kind = SpeciesKind.ADOPTABLE
            it.basePower = 10f
            FoodWeb.rival(it, FoodWeb.SPIDER)           // 和蜘蛛互为宿敌
        }
        private const val M_WAIT = 0; private const val M_ENTER = 1; private const val M_PROWL = 2
        private const val M_AMBUSH = 3; private const val M_STRIKE = 4; private const val M_EAT = 5
        private const val M_GROOM = 6; private const val M_THREAT = 7; private const val M_FLEE = 8
        private const val M_LEAVE = 9
        private val BODY_PTS = floatArrayOf(11f, 0f, -8f, -15f)
        // 体色：身体、浅色、深色、翅膀、复眼
        private val PAL = arrayOf(
            intArrayOf(0xFF6FA83A.toInt(), 0xFF9CCB5B.toInt(), 0xFF3F6B1E.toInt(), 0x99B7E08A.toInt(), 0xFFE8E2A0.toInt()),
            intArrayOf(0xFF8A6A48.toInt(), 0xFFB08F68.toInt(), 0xFF54402B.toInt(), 0x99C9AE88.toInt(), 0xFFD9C79A.toInt()),
            intArrayOf(0xFFE6B8C8.toInt(), 0xFFF6DDE6.toInt(), 0xFFB0788C.toInt(), 0x99FFF0F5.toInt(), 0xFFF5E6B0.toInt())
        )
    }

    override val species: Species = SPECIES
    override var x = 0f
    override var y = 0f
    override val alive: Boolean get() = st != M_WAIT
    override var scaleK: Float = 1f
    override var lookSeed: Long = 0L                       // 外观种子：非 0 时体色每次出生都一样
    override val bodyPoints: Int get() = 4
    override fun bodyPoint(k: Int, out: FloatArray) { val d = BODY_PTS[k] * u(); out[0] = x + cos(ang) * d; out[1] = y + sin(ang) * d }
    override val bodyRadiusDp: Float get() = 6.5f
    override fun nudge(dx: Float, dy: Float) { x += dx; y += dy }

    private var st = M_WAIT
    private var timer = 0f
    private var clock = 0f
    private var ang = 0f
    private var spd = 0f
    private var wantSpd = 0f
    private var neck = 0f                  // 头相对身体的转角
    private var reach = 0f                 // 捕捉足伸展程度：0 收拢，1 完全伸出
    private var rise = 0f                  // 威吓时前身抬起程度
    private var wingOpen = 0f
    private var chew = 0f
    private var kind = 0
    private var seed = 0f
    private var waitT = 3f
    private var stayT = 30f
    private var tx = 0f; private var ty = 0f              // 猎物位置
    private var thrX = 0f; private var thrY = 0f          // 威胁位置
    private var wanderAng = 0f
    private var wanderT = 0f
    private var moveT = 0f
    private var restT = 0f
    private var cd = 0f                    // 捕食冷却
    private var struck = false
    private var hit = false
    private var rock = 0f
    private var gA = 255

    private val fx = FloatArray(4); private val fy = FloatArray(4)               // 四条步足的落脚点（世界坐标）
    private val sx0 = FloatArray(4); private val sy0 = FloatArray(4)
    private val sx1 = FloatArray(4); private val sy1 = FloatArray(4)
    private val stepT = FloatArray(4)
    private val stepping = BooleanArray(4)
    private val tmp = FloatArray(2)
    private val path = Path()
    private val rf = RectF()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

    private fun u() = SPECIES.sizeDp * dp * scaleK / 30f
    private fun rnd(a: Float, b: Float) = a + Random.nextFloat() * (b - a)
    private fun wrap(a: Float): Float { var r = a; while (r > PI.toFloat()) r -= 2f * PI.toFloat(); while (r < -PI.toFloat()) r += 2f * PI.toFloat(); return r }
    private fun turnToward(cur: Float, want: Float, rate: Float, dt: Float): Float {
        val d = wrap(want - cur)
        val s = rate * dt
        return cur + d.coerceIn(-s, s)
    }
    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private fun deg(r: Float) = r * 180f / PI.toFloat()
    private fun ca(color: Int): Int = Color.argb(Color.alpha(color) * gA / 255, Color.red(color), Color.green(color), Color.blue(color))

    // ───────── 出生与离开 ─────────
    private fun spawn(area: RectF) {
        val fromLeft = Random.nextBoolean()
        x = if (fromLeft) area.left - 22f * dp else area.right + 22f * dp
        y = area.top + area.height() * rnd(0.25f, 0.75f)
        ang = if (fromLeft) 0f else PI.toFloat()
        kind = if (lookSeed != 0L) Random(lookSeed).nextInt(3) else Random.nextInt(3)
        seed = rnd(0f, 10f)
        stayT = rnd(SPECIES.lifeMin, SPECIES.lifeMax)
        neck = 0f; reach = 0f; rise = 0f; wingOpen = 0f; spd = 0f; cd = 2f
        st = M_ENTER; timer = 0f
        resetFeet()
    }

    private fun wx(px: Float, py: Float, off: Float = 0f) = x - sin(ang) * off + cos(ang) * px - sin(ang) * py
    private fun wy(px: Float, py: Float, off: Float = 0f) = y + cos(ang) * off + sin(ang) * px + cos(ang) * py

    private fun restX(i: Int) = if (i < 2) 3f else -9f
    private fun restY(i: Int) = (if (i % 2 == 0) -1f else 1f) * (if (i < 2) 7f else 7.5f)

    private fun resetFeet() {
        val uu = u()
        for (i in 0 until 4) { fx[i] = wx(restX(i) * uu, restY(i) * uu); fy[i] = wy(restX(i) * uu, restY(i) * uu); stepping[i] = false }
    }

    private fun startLeave(area: RectF) {
        val dl = x - area.left; val dr = area.right - x; val dt = y - area.top; val db = area.bottom - y
        val m = min(min(dl, dr), min(dt, db))
        exitAng = when (m) { dl -> PI.toFloat(); dr -> 0f; dt -> -PI.toFloat() / 2f; else -> PI.toFloat() / 2f }
        st = M_LEAVE; timer = 0f
    }
    private var exitAng = 0f

    // ───────── 威胁 ─────────
    private fun startThreat(px: Float, py: Float) {
        thrX = px; thrY = py
        st = M_THREAT; timer = 0f
        ang = turnToward(ang, atan2(py - y, px - x), 6f, 0.1f)
    }

    override fun onTouch(px: Float, py: Float) {
        if (st == M_WAIT || st == M_ENTER || st == M_LEAVE || st == M_THREAT || st == M_FLEE) return
        if (hypot(px - x, py - y) < 55f * dp && Random.nextFloat() < 0.5f) startThreat(px, py)
    }

    // ───────── 更新 ─────────
    override fun update(dt0: Float, env: CreatureEnv) {
        val dt = min(dt0, 0.05f)
        clock += dt
        val area = env.area
        if (area.isEmpty) return
        val uu = u()
        cd = max(0f, cd - dt)
        wantSpd = 0f
        var headT = 0f
        var reachT = 0f
        var riseT = 0f
        var wingT = 0f
        var chewT = 0f

        if ((st == M_PROWL || st == M_AMBUSH || st == M_GROOM || st == M_EAT) &&
            env.hasThreat(x, y, SPECIES.senseDanger * dp, SPECIES, tmp)) startThreat(tmp[0], tmp[1])

        when (st) {
            M_WAIT -> {
                waitT -= dt
                if (waitT <= 0f) spawn(area)
            }
            M_ENTER -> {
                timer += dt
                wantSpd = SPECIES.walkSpd * dp * 1.1f
                if (x > area.left + 14f * dp && x < area.right - 14f * dp) { st = M_PROWL; timer = 0f; moveT = rnd(0.8f, 1.6f); restT = 0f }
            }
            M_PROWL -> {
                timer += dt
                stayT -= dt
                if (stayT <= 0f) { startLeave(area); return }
                // 走走停停：走一小段，停下来转头张望
                if (moveT > 0f) {
                    moveT -= dt
                    wantSpd = SPECIES.walkSpd * dp
                    wanderT -= dt
                    if (wanderT <= 0f) { wanderT = rnd(1.5f, 3.5f); wanderAng = ang + rnd(-0.9f, 0.9f) }
                    if (x < area.left + 16f * dp || x > area.right - 16f * dp || y < area.top + 12f * dp || y > area.bottom - 12f * dp)
                        wanderAng = atan2(area.centerY() - y, area.centerX() - x)
                    ang = turnToward(ang, wanderAng, 1.6f, dt)
                    if (moveT <= 0f) restT = rnd(1.0f, 2.6f)
                } else {
                    restT -= dt
                    headT = 0.55f * sin(clock * 0.9f + seed)
                    if (restT <= 0f) moveT = rnd(0.8f, 1.8f)
                    if (restT > 0.4f && Random.nextFloat() < 0.25f * dt) { st = M_GROOM; timer = 0f }
                }
                if (cd <= 0f && env.nearest(x, y, SPECIES.senseFood * dp, SPECIES.prey, tmp)) {
                    tx = tmp[0]; ty = tmp[1]
                    st = M_AMBUSH; timer = 0f; struck = false
                }
            }
            M_AMBUSH -> {
                timer += dt
                if (!env.nearest(x, y, SPECIES.senseFood * dp * 1.2f, SPECIES.prey, tmp) || timer > 14f) { st = M_PROWL; cd = 3f; moveT = 0.5f; return }
                tx = tmp[0]; ty = tmp[1]
                val bearing = atan2(ty - y, tx - x)
                val rel = wrap(bearing - ang)
                headT = rel.coerceIn(-0.9f, 0.9f)                       // 头一直盯着猎物转
                ang = turnToward(ang, bearing, 1.2f, dt)                // 身体慢慢跟着转过去
                reachT = 0.12f
                val d = hypot(tx - x, ty - y)
                val rch = 21f * uu
                if (d > rch) {
                    wantSpd = 12f * dp * (0.5f + 0.5f * sin(clock * 2.4f + seed))   // 悄悄逼近：时快时慢，像在风里摇
                } else if (abs(rel) < 0.35f && cd <= 0f) {
                    st = M_STRIKE; timer = 0f; hit = false; struck = false
                }
            }
            M_STRIKE -> {
                timer += dt
                val bearing = atan2(ty - y, tx - x)
                headT = wrap(bearing - ang).coerceIn(-0.9f, 0.9f)
                reachT = 1f
                reach += (1f - reach) * min(1f, 40f * dt)               // 捕捉足闪电般弹出，约 0.08 秒
                if (!struck && timer >= 0.09f) {
                    struck = true
                    val r = 13f * dp * scaleK
                    for (id in SPECIES.prey) if (env.eat(id, tx, ty, r)) { hit = true; break }
                }
                if (struck && hit) { st = M_EAT; timer = 0f }
                else if (struck && timer > 0.5f) { st = M_PROWL; cd = 2.5f; moveT = 0.4f }
            }
            M_EAT -> {
                timer += dt
                reachT = 0.3f
                chewT = 0.5f + 0.5f * sin(clock * 11f)
                headT = 0.15f * sin(clock * 5f)
                if (timer > 2.6f) {
                    cd = 4f
                    if (Random.nextFloat() < 0.6f) { st = M_GROOM; timer = 0f } else { st = M_PROWL; moveT = 0.6f }
                }
            }
            M_GROOM -> {
                timer += dt
                headT = 0.5f * sin(clock * 3f)
                if (timer > 2.6f) { st = M_PROWL; moveT = 0.6f }
            }
            M_THREAT -> {
                timer += dt
                riseT = 1f; wingT = 1f; reachT = 0f
                headT = wrap(atan2(thrY - y, thrX - x) - ang).coerceIn(-0.9f, 0.9f)
                ang = turnToward(ang, atan2(thrY - y, thrX - x), 3f, dt)     // 正面朝向威胁
                if (timer > 1.0f) {
                    if (hypot(thrX - x, thrY - y) < SPECIES.senseDanger * dp) { st = M_FLEE; timer = 0f } else { st = M_PROWL; cd = 2f; moveT = 0.5f }
                }
            }
            M_FLEE -> {
                timer += dt
                wantSpd = SPECIES.fleeSpd * dp
                val away = atan2(y - thrY, x - thrX)
                ang = turnToward(ang, away + 0.35f * sin(clock * 5f), 4f, dt)
                if (x < area.left + 8f * dp || x > area.right - 8f * dp || y < area.top + 8f * dp || y > area.bottom - 8f * dp) ang = turnToward(ang, atan2(area.centerY() - y, area.centerX() - x), 5f, dt)
                if (timer > 2.4f && hypot(thrX - x, thrY - y) > SPECIES.senseDanger * dp * 1.3f) { st = M_PROWL; cd = 3f; moveT = 0.6f }
                if (timer > 5f) startLeave(area)
            }
            M_LEAVE -> {
                wantSpd = SPECIES.walkSpd * dp * 1.4f
                ang = turnToward(ang, exitAng, 3f, dt)
                val m = 26f * dp
                if (x < area.left - m || x > area.right + m || y < area.top - m || y > area.bottom + m) {
                    st = M_WAIT; waitT = rnd(SPECIES.recoverSec * 0.5f, SPECIES.recoverSec)
                }
            }
        }
        if (st == M_WAIT) return

        spd += (wantSpd - spd) * min(1f, 5f * dt)
        x += cos(ang) * spd * dt
        y += sin(ang) * spd * dt
        neck += (headT - neck) * min(1f, 9f * dt)
        reach += (reachT - reach) * min(1f, (if (st == M_STRIKE) 40f else 7f) * dt)
        rise += (riseT - rise) * min(1f, 8f * dt)
        wingOpen += (wingT - wingOpen) * min(1f, 8f * dt)
        chew += (chewT - chew) * min(1f, 12f * dt)
        rock = sin(clock * (if (st == M_AMBUSH) 2.4f else 3.1f) + seed) * 0.6f * uu * (if (st == M_FLEE || st == M_STRIKE) 0.2f else 1f)
        updateLegs(dt, spd > 2f * dp)
    }

    private fun otherStepping(i: Int) = if (i == 0 || i == 3) (stepping[1] || stepping[2]) else (stepping[0] || stepping[3])

    /** 步足：对角两条腿一组交替迈步，落脚点钉在地上，身体走远了才迈下一步 */
    private fun updateLegs(dt: Float, moving: Boolean) {
        val uu = u()
        for (i in 0 until 4) {
            if (stepping[i]) {
                stepT[i] += dt / 0.2f
                val t = min(1f, stepT[i])
                val e = t * t * (3f - 2f * t)
                fx[i] = sx0[i] + (sx1[i] - sx0[i]) * e
                fy[i] = sy0[i] + (sy1[i] - sy0[i]) * e
                if (t >= 1f) stepping[i] = false
            } else {
                val lead = if (moving) spd * 0.28f / uu else 0f
                val ix = wx((restX(i) + lead) * uu, restY(i) * uu)
                val iy = wy((restX(i) + lead) * uu, restY(i) * uu)
                if (hypot(ix - fx[i], iy - fy[i]) > 4.5f * uu && !otherStepping(i)) {
                    sx0[i] = fx[i]; sy0[i] = fy[i]; sx1[i] = ix; sy1[i] = iy
                    stepT[i] = 0f; stepping[i] = true
                }
            }
        }
    }

    // ───────── 绘制 ─────────
    private fun fillC(color: Int): Paint { fill.color = ca(color); return fill }
    private fun lineC(color: Int, w: Float): Paint { line.color = ca(color); line.strokeWidth = w; return line }

    override fun draw(c: Canvas, alpha: Int) {
        if (st == M_WAIT) return
        gA = alpha
        val uu = u()
        val pal = PAL[kind]
        val ox = -sin(ang) * rock
        val oy = cos(ang) * rock

        // 影子
        rf.set(x - 15f * uu, y - 4f * uu + 1.5f * dp, x + 13f * uu, y + 4f * uu + 1.5f * dp)
        c.save(); c.rotate(deg(ang), x, y); c.drawOval(rf, fillC(Color.argb(46, 0, 0, 0))); c.restore()

        // 步足（世界坐标）
        for (i in 0 until 4) drawLeg(c, i, uu, pal, ox, oy)

        c.save()
        c.translate(x + ox, y + oy)
        c.rotate(deg(ang))
        c.scale(uu * (1f - 0.18f * rise), uu)

        // 翅膀
        drawWings(c, pal)

        // 腹部、胸
        rf.set(-17f, -2.7f, -2f, 2.7f); c.drawOval(rf, fillC(pal[0]))
        for (j in 0..3) { val lx = -5f - j * 3.1f; c.drawLine(lx, -2.2f, lx, 2.2f, lineC(pal[2], 0.28f)) }
        c.drawLine(-17f, -0.7f, -19f, -1.6f, lineC(pal[2], 0.35f)); c.drawLine(-17f, 0.7f, -19f, 1.6f, lineC(pal[2], 0.35f))
        rf.set(-3.5f, -2.2f, 2f, 2.2f); c.drawOval(rf, fillC(pal[2]))
        // 细长的前胸
        rf.set(1.5f, -1.35f, 12.6f, 1.35f); c.drawOval(rf, fillC(pal[1]))
        c.drawLine(2f, 0f, 12f, 0f, lineC(pal[2], 0.22f))

        // 捕捉足
        val aim = wrap(atan2(ty - y, tx - x) - ang)
        drawFore(c, -1f, pal, aim)
        drawFore(c, 1f, pal, aim)

        // 吃东西时前足夹着的猎物
        if (st == M_EAT) { rf.set(16.4f, -1.2f, 20.6f, 1.2f); c.drawOval(rf, fillC(0xFF2A1E18.toInt())); c.drawCircle(21f, 0f, 0.8f, fillC(0xFF2A1E18.toInt())) }

        drawHead(c, pal, aim)
        c.restore()
    }

    private fun drawWings(c: Canvas, pal: IntArray) {
        if (wingOpen < 0.05f) {                                       // 收拢在背上
            path.reset(); path.moveTo(2f, 0f)
            path.cubicTo(-2f, -3.6f, -14f, -3.2f, -18.5f, 0f)
            path.cubicTo(-14f, 3.2f, -2f, 3.6f, 2f, 0f)
            c.drawPath(path, fillC(pal[3]))
            c.drawPath(path, lineC(pal[2], 0.2f).also { it.alpha = it.alpha / 2 })
            for (j in -1..1) c.drawLine(1f, j * 0.8f, -15f, j * 1.3f, lineC(pal[2], 0.15f).also { it.alpha = it.alpha / 3 })
        } else {                                                      // 威吓：翅膀向两侧完全张开
            for (s in floatArrayOf(-1f, 1f)) {
                c.save(); c.translate(1f, s * 1.2f); c.rotate(s * (20f + 55f * wingOpen))
                path.reset(); path.moveTo(0f, 0f)
                path.cubicTo(-3f, -4.6f * wingOpen - 1f, -16f, -4f * wingOpen - 1f, -21f, 0f)
                path.cubicTo(-16f, 4f * wingOpen + 1f, -3f, 4.6f * wingOpen + 1f, 0f, 0f)
                c.drawPath(path, fillC(pal[3]))
                c.drawPath(path, lineC(pal[2], 0.22f))
                for (j in -1..1) c.drawLine(-1f, j * 0.9f, -17f, j * 1.8f * wingOpen, lineC(pal[2], 0.15f))
                c.restore()
            }
        }
    }

    /** 步足：两节腿用几何方法求膝盖位置，膝盖向身体外侧弯 */
    private fun drawLeg(c: Canvas, i: Int, uu: Float, pal: IntArray, ox: Float, oy: Float) {
        val side = if (i % 2 == 0) -1f else 1f
        val hipLocalX = if (i < 2) 0.5f else -2.5f
        val hx = wx(hipLocalX * uu, side * 1.3f * uu, 0f) + ox
        val hy = wy(hipLocalX * uu, side * 1.3f * uu, 0f) + oy
        val l1 = 7.5f * uu
        val l2 = 8.5f * uu
        var dx = fx[i] - hx
        var dy = fy[i] - hy
        var d = hypot(dx, dy)
        val reachMax = l1 + l2 - 0.05f * uu
        if (d > reachMax) { dx *= reachMax / d; dy *= reachMax / d; d = reachMax }
        if (d < 2f * uu) d = 2f * uu
        val a = (l1 * l1 - l2 * l2 + d * d) / (2f * d)
        val h = sqrt(max(0f, l1 * l1 - a * a))
        val ux = dx / d; val uy = dy / d
        val px = -uy; val py = ux
        val outX = -sin(ang) * side; val outY = cos(ang) * side
        val sgn = if (px * outX + py * outY >= 0f) 1f else -1f
        val kx = hx + ux * a + px * h * sgn
        val ky = hy + uy * a + py * h * sgn
        val lift = if (stepping[i]) sin(min(1f, stepT[i]) * PI.toFloat()) * 1.2f * uu else 0f   // 迈步时脚抬起，腿显得更粗一点
        c.drawLine(hx, hy, kx, ky, lineC(pal[2], 1.5f * uu + lift * 0.25f))
        c.drawLine(kx, ky, fx[i], fy[i], lineC(pal[0], 1.05f * uu + lift * 0.2f))
        c.drawCircle(fx[i], fy[i], 0.5f * uu, fillC(pal[2]))
    }

    /** 捕捉足：股节粗大，胫节带刺。收拢时像在祈祷，伸出时直指猎物 */
    private fun drawFore(c: Canvas, s: Float, pal: IntArray, aim: Float) {
        val sx = 11.5f
        val sy = s * 1.7f
        var fem = s * (0.30f + 0.9f * rise)
        var rel = -s * (2.65f - 1.3f * rise)
        fem = lerp(fem, (aim - neck * 0f).coerceIn(-0.8f, 0.8f) + s * 0.06f, reach)
        rel = lerp(rel, -s * 0.08f, reach)
        if (st == M_GROOM && s < 0f) rel += 0.9f * sin(clock * 8f)        // 梳理：一只前足的胫节来回擦另一只
        if (st == M_EAT) { fem = s * 0.45f; rel = -s * 1.9f }
        val ex = sx + cos(fem) * 8.5f
        val ey = sy + sin(fem) * 8.5f
        val ta = fem + rel
        val tx2 = ex + cos(ta) * 7.5f
        val ty2 = ey + sin(ta) * 7.5f
        c.drawLine(sx, sy, ex, ey, lineC(pal[0], 2.1f))                     // 股节
        c.drawLine(sx, sy, ex, ey, lineC(pal[1], 0.7f))
        c.drawLine(ex, ey, tx2, ty2, lineC(pal[2], 1.4f))                   // 胫节
        for (j in 1..4) {                                                   // 内侧的刺
            val t = j / 5f
            val bx = ex + (tx2 - ex) * t
            val by = ey + (ty2 - ey) * t
            val na = ta + s * 1.57f
            c.drawLine(bx, by, bx + cos(na) * 1.1f, by + sin(na) * 1.1f, lineC(pal[2], 0.25f))
        }
        c.drawLine(tx2, ty2, tx2 + cos(ta + s * 0.5f) * 1.1f, ty2 + sin(ta + s * 0.5f) * 1.1f, lineC(pal[2], 0.4f))   // 爪尖
    }

    private fun drawHead(c: Canvas, pal: IntArray, aim: Float) {
        c.save()
        c.translate(13f, 0f)
        c.rotate(deg(neck))
        // 触角
        for (s in floatArrayOf(-1f, 1f)) {
            val sw = 0.35f * sin(clock * 2f + s * 1.3f + seed)
            path.reset(); path.moveTo(1.5f, s * 1.1f)
            path.quadTo(7f, s * (2.6f + sw * 3f), 11f, s * (3.2f + sw * 5f))
            c.drawPath(path, lineC(pal[2], 0.22f))
        }
        // 头
        rf.set(-2f, -3.6f, 2.4f, 3.6f); c.drawOval(rf, fillC(pal[0]))
        path.reset(); path.moveTo(2.4f, -1.6f); path.lineTo(4.2f, 0f); path.lineTo(2.4f, 1.6f); path.close()
        c.drawPath(path, fillC(pal[1]))
        // 复眼和瞳孔（瞳孔偏向猎物的方向）
        val pdx = cos(aim - neck) * 0.55f
        val pdy = sin(aim - neck) * 0.55f
        for (s in floatArrayOf(-1f, 1f)) {
            rf.set(-1.5f, s * 3.0f - 1.9f, 1.9f, s * 3.0f + 1.9f); c.drawOval(rf, fillC(pal[4]))
            c.drawCircle(0.2f + pdx, s * 3.0f + pdy, 0.7f, fillC(0xFF1B1B1B.toInt()))
        }
        // 上颚
        c.drawLine(4.0f, -0.6f, 4.9f, -(0.3f + chew * 1.0f), lineC(pal[2], 0.3f))
        c.drawLine(4.0f, 0.6f, 4.9f, 0.3f + chew * 1.0f, lineC(pal[2], 0.3f))
        c.restore()
    }
}

/* ═════════════ 接入 ═════════════

critters.addCreature(Mantis(dp))
// 之后：
//   · 档案、战斗、成长、存档自动接入（绑定到 "mantis#序号"，初始攻击力 10）
//   · 螳螂吃蚂蚁的成败由战斗规则决定；螳螂被蛇吃、和蜘蛛互为宿敌
//   · 蚂蚁会自动躲开螳螂（FoodWeb 里登记了 螳螂 → 蚂蚁）
// 以后的蜜蜂：在蜜蜂模块里 FoodWeb.link(Mantis.SPECIES, 蜜蜂) 即可，螳螂会自动把蜜蜂当猎物

══════════════════════════════════════════ */
