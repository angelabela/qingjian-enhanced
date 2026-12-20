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
        private val BODY_PTS = floatArrayOf(14f, 5f, -4f, -14f)
        private const val D2R = 0.017453292f
        private val SIDES = floatArrayOf(-1f, 1f)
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

    private fun u() = SPECIES.sizeDp * dp * scaleK / 36f      // 身体全长约 36 个单位（头尖 +17，腹末 -20）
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

    private fun restX(i: Int) = if (i < 2) 6f else -8f
    private fun restY(i: Int) = (if (i % 2 == 0) -1f else 1f) * 9.5f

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
                val rch = 26f * uu                                     // 捕捉足完全伸出时能够到的距离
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

    /** 步足：对角两条腿一组交替迈步，落脚点钉在地上。脚离髋太远（跑得太快、被挤开）时强制立刻迈一步 */
    private fun updateLegs(dt: Float, moving: Boolean) {
        val uu = u()
        for (i in 0 until 4) {
            val side = if (i % 2 == 0) -1f else 1f
            val hl = if (i < 2) 1.2f else -2.5f
            val hipX = wx(hl * uu, side * 2f * uu)
            val hipY = wy(hl * uu, side * 2f * uu)
            val hd = hypot(fx[i] - hipX, fy[i] - hipY)
            if (hd > 40f * uu) { resetFeet(); return }                 // 被推得太远（或瞬移）：脚直接回到身下
            val tooFar = hd > 16.5f * uu
            if (stepping[i]) {
                stepT[i] += dt / (if (tooFar) 0.1f else 0.2f)
                val t = min(1f, stepT[i])
                val e = t * t * (3f - 2f * t)
                fx[i] = sx0[i] + (sx1[i] - sx0[i]) * e
                fy[i] = sy0[i] + (sy1[i] - sy0[i]) * e
                if (t >= 1f) stepping[i] = false
            } else {
                val lead = if (moving) spd * 0.28f / uu else 0f
                val ix = wx((restX(i) + lead) * uu, restY(i) * uu)
                val iy = wy((restX(i) + lead) * uu, restY(i) * uu)
                if ((hypot(ix - fx[i], iy - fy[i]) > 4.5f * uu && !otherStepping(i)) || tooFar) {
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

        // 细长的影子
        c.save(); c.translate(x + 1.2f * dp, y + 1.8f * dp); c.rotate(deg(ang))
        rf.set(-17f * uu, -3f * uu, 17f * uu, 3f * uu); c.drawOval(rf, fillC(Color.argb(40, 0, 0, 0)))
        c.restore()

        for (i in 0 until 4) drawLeg(c, i, uu, pal, ox, oy)             // 步足钉在地上，用世界坐标画

        c.save()
        c.translate(x + ox, y + oy)
        c.rotate(deg(ang))
        c.scale(uu * (1f - 0.15f * rise), uu)

        drawAbdomen(c, pal)
        rf.set(-3.4f, -2.3f, 3.8f, 2.3f); c.drawOval(rf, fillC(pal[2]))          // 中后胸
        c.drawLine(-3f, 0f, 3.2f, 0f, lineC(pal[1], 0.35f))
        drawWings(c, pal)
        drawProthorax(c, pal)

        val aim = wrap(atan2(ty - y, tx - x) - ang)
        drawFore(c, -1f, pal, aim)
        drawFore(c, 1f, pal, aim)
        if (st == M_EAT) {                                                        // 前足夹着的猎物
            rf.set(17.2f, -1.0f, 20.6f, 1.0f); c.drawOval(rf, fillC(0xFF2A1E18.toInt()))
            c.drawCircle(21.1f, 0f, 0.8f, fillC(0xFF2A1E18.toInt()))
        }
        drawHead(c, pal, aim)
        c.restore()
    }

    /** 腹部：细长，向末端收窄，分节，末端一对尾须 */
    private fun drawAbdomen(c: Canvas, pal: IntArray) {
        path.reset()
        path.moveTo(-2.5f, -2.4f)
        path.cubicTo(-7f, -3.3f, -13f, -2.6f, -17.6f, -0.45f)
        path.lineTo(-17.6f, 0.45f)
        path.cubicTo(-13f, 2.6f, -7f, 3.3f, -2.5f, 2.4f)
        path.close()
        c.drawPath(path, fillC(pal[0]))
        c.drawPath(path, lineC(pal[2], 0.22f))
        for (j in 0..5) {
            val lx = -4f - j * 2.2f
            val w = 2.7f - 0.33f * j
            c.drawLine(lx, -w, lx, w, lineC(pal[2], 0.2f))
        }
        c.drawLine(-17.6f, -0.4f, -19.4f, -1.3f, lineC(pal[2], 0.3f))
        c.drawLine(-17.6f, 0.4f, -19.4f, 1.3f, lineC(pal[2], 0.3f))
    }

    /** 前胸：螳螂最有辨识度的细长"脖子"，前端略膨大，肩部连着捕捉足 */
    private fun drawProthorax(c: Canvas, pal: IntArray) {
        path.reset()
        path.moveTo(3.5f, -1.4f)
        path.cubicTo(6f, -1.0f, 9f, -1.1f, 11.2f, -1.7f)
        path.lineTo(13.2f, -1.1f)
        path.lineTo(13.2f, 1.1f)
        path.lineTo(11.2f, 1.7f)
        path.cubicTo(9f, 1.1f, 6f, 1.0f, 3.5f, 1.4f)
        path.close()
        c.drawPath(path, fillC(pal[1]))
        c.drawPath(path, lineC(pal[2], 0.22f))
        c.drawLine(4f, 0f, 12.6f, 0f, lineC(pal[2], 0.25f))
    }

    /** 一侧收拢的前翅：叶片形，外缘鼓、内缘直，带中脉和斜脉，末端尖 */
    private fun closedWing(c: Canvas, s: Float, pal: IntArray, wingFill: Int) {
        path.reset()
        path.moveTo(3.2f, s * 0.15f)
        path.cubicTo(1.5f, s * 2.9f, -10f, s * 3.1f, -20.5f, s * 0.7f)
        path.cubicTo(-12f, s * 0.55f, -3f, s * 0.2f, 3.2f, s * 0.15f)
        c.drawPath(path, fillC(wingFill))
        c.drawPath(path, lineC(pal[2], 0.2f))
        path.reset(); path.moveTo(3f, s * 0.7f); path.quadTo(-8f, s * 2.1f, -19.5f, s * 0.8f)
        c.drawPath(path, lineC(pal[2], 0.2f))
        for (j in 0..5) {
            val xx = 1f - j * 3.2f
            c.drawLine(xx, s * (1.0f + 0.2f * j), xx - 2.2f, s * (2.6f - 0.25f * j), lineC(pal[2], 0.12f))
        }
    }

    private fun drawWings(c: Canvas, pal: IntArray) {
        val wingFill = (pal[3] and 0xFFFFFF) or (0xD8 shl 24)
        if (wingOpen < 0.05f) {                                          // 平时：两片叶形前翅并拢盖在背上
            for (s in SIDES) closedWing(c, s, pal, wingFill)
            return
        }
        for (s in SIDES) {                                               // 威吓：先露出扇形的后翅，再把前翅向两侧掀开
            val px = 1.5f
            val py = s * 1.6f
            val rad = 16f * wingOpen
            val a0 = (100f - 10f * wingOpen) * D2R
            val a1 = 165f * D2R
            path.reset(); path.moveTo(px, py)
            for (k in 0..8) { val th = a0 + (a1 - a0) * k / 8f; path.lineTo(px + cos(th) * rad, py + s * sin(th) * rad) }
            path.close()
            c.drawPath(path, fillC((pal[3] and 0xFFFFFF) or (0xAA shl 24)))
            for (k in 0..8 step 2) { val th = a0 + (a1 - a0) * k / 8f; c.drawLine(px, py, px + cos(th) * rad, py + s * sin(th) * rad, lineC(pal[2], 0.15f)) }
            c.drawPath(path, lineC(pal[2], 0.22f))
            c.save()
            c.translate(3.2f, s * 0.15f); c.rotate(-s * (20f + 50f * wingOpen)); c.translate(-3.2f, -s * 0.15f)
            closedWing(c, s, pal, wingFill)
            c.restore()
        }
    }

    /** 步足：两节腿用几何法求膝盖，膝盖向身体外侧弯。脚点超出腿长时被限制在腿能够到的范围内，不会画出超长的腿 */
    private fun drawLeg(c: Canvas, i: Int, uu: Float, pal: IntArray, ox: Float, oy: Float) {
        val side = if (i % 2 == 0) -1f else 1f
        val hl = if (i < 2) 1.2f else -2.5f
        val hx = wx(hl * uu, side * 2f * uu) + ox
        val hy = wy(hl * uu, side * 2f * uu) + oy
        val l1 = 8.5f * uu
        val l2 = 9.5f * uu
        var dx = fx[i] - hx
        var dy = fy[i] - hy
        var d = hypot(dx, dy)
        val reachMax = l1 + l2 - 0.1f * uu
        if (d > reachMax) { dx *= reachMax / d; dy *= reachMax / d; d = reachMax }
        if (d < 3f * uu) { val k = 3f * uu / max(d, 0.001f); dx *= k; dy *= k; d = 3f * uu }
        val footX = hx + dx
        val footY = hy + dy
        val a = (l1 * l1 - l2 * l2 + d * d) / (2f * d)
        val h = sqrt(max(0f, l1 * l1 - a * a))
        val ux = dx / d; val uy = dy / d
        val px = -uy; val py = ux
        val outX = -sin(ang) * side; val outY = cos(ang) * side
        val sgn = if (px * outX + py * outY >= 0f) 1f else -1f
        val kx = hx + ux * a + px * h * sgn
        val ky = hy + uy * a + py * h * sgn
        val lift = if (stepping[i]) sin(min(1f, stepT[i]) * PI.toFloat()) else 0f
        val col = if (i < 2) pal[0] else pal[2]                          // 后腿颜色深一点
        c.drawLine(hx, hy, kx, ky, lineC(pal[2], 1.25f * uu))
        c.drawLine(hx, hy, kx, ky, lineC(col, 0.85f * uu))
        c.drawLine(kx, ky, footX, footY, lineC(pal[2], 0.95f * uu))
        c.drawLine(kx, ky, footX, footY, lineC(pal[1], 0.6f * uu))
        c.drawCircle(kx, ky, (0.55f + 0.25f * lift) * uu, fillC(pal[2]))     // 膝关节，迈步时更突出
        c.drawCircle(footX, footY, 0.4f * uu, fillC(pal[2]))
    }

    /** 捕捉足：基节细长，股节粗大带刺，胫节折回来夹住。收拢时前端呈 V 形"祈祷"，伸出时直指猎物 */
    private fun drawFore(c: Canvas, s: Float, pal: IntArray, aim: Float) {
        val sx = 12.2f
        val sy = s * 1.3f
        var ca0 = s * (0.45f + 0.9f * rise)
        var fa = s * (0.15f + 0.8f * rise)
        var ra = -s * (2.9f - 1.6f * rise)
        val aimC = aim.coerceIn(-0.8f, 0.8f)
        ca0 = lerp(ca0, aimC * 0.5f, reach)
        fa = lerp(fa, aimC, reach)
        ra = lerp(ra, -s * 0.05f, reach)
        if (st == M_GROOM && s < 0f) ra += 0.9f * sin(clock * 8f)         // 梳理：一只前足的胫节来回擦
        if (st == M_EAT) { ca0 = s * 0.5f; fa = s * 0.05f; ra = -s * 2.6f }  // 两只前足在嘴前合拢，抱住猎物
        val cx = sx + cos(ca0) * 4f
        val cy = sy + sin(ca0) * 4f
        val ex = cx + cos(fa) * 8f
        val ey = cy + sin(fa) * 8f
        val ta = fa + ra
        val tx2 = ex + cos(ta) * 7f
        val ty2 = ey + sin(ta) * 7f

        c.drawLine(sx, sy, cx, cy, lineC(pal[1], 1.2f))                    // 基节
        c.drawCircle(sx, sy, 0.8f, fillC(pal[2]))
        c.drawLine(cx, cy, ex, ey, lineC(pal[2], 2.5f))                    // 股节
        c.drawLine(cx, cy, ex, ey, lineC(pal[0], 1.9f))
        c.drawLine(cx, cy, ex, ey, lineC(pal[1], 0.5f))
        val na = fa - s * 1.5708f
        for (j in 1..4) {                                                  // 股节内侧的刺
            val t = j / 5f
            val bx = cx + (ex - cx) * t
            val by = cy + (ey - cy) * t
            c.drawLine(bx + cos(na) * 1.0f, by + sin(na) * 1.0f, bx + cos(na) * 2.1f + cos(fa) * 0.5f, by + sin(na) * 2.1f + sin(fa) * 0.5f, lineC(pal[2], 0.28f))
        }
        c.drawLine(ex, ey, tx2, ty2, lineC(pal[2], 1.5f))                  // 胫节
        c.drawLine(ex, ey, tx2, ty2, lineC(pal[0], 1.0f))
        val nb = ta - s * 1.5708f
        for (j in 1..5) {
            val t = j / 6f
            val bx = ex + (tx2 - ex) * t
            val by = ey + (ty2 - ey) * t
            c.drawLine(bx, by, bx + cos(nb) * 1.1f, by + sin(nb) * 1.1f, lineC(pal[2], 0.22f))
        }
        c.drawLine(tx2, ty2, tx2 + cos(ta + s * 0.6f) * 1.5f, ty2 + sin(ta + s * 0.6f) * 1.5f, lineC(pal[2], 0.45f))   // 爪钩
        c.drawCircle(ex, ey, 0.9f, fillC(pal[2]))                          // 肘关节
    }

    /** 头：倒三角形，两侧是大而鼓的复眼，细长的触角，头可以相对前胸左右转 */
    private fun drawHead(c: Canvas, pal: IntArray, aim: Float) {
        c.save()
        c.translate(15f, 0f)
        c.rotate(deg(neck))
        for (s in SIDES) {                                                // 触角
            val sw = 0.35f * sin(clock * 2f + s * 1.3f + seed)
            path.reset(); path.moveTo(0.8f, s * 0.9f)
            path.quadTo(7f, s * (2.2f + sw * 2f), 12f, s * (5.2f + sw * 4f))
            c.drawPath(path, lineC(pal[2], 0.2f))
        }
        rf.set(-3.2f, -0.9f, 0.5f, 0.9f); c.drawOval(rf, fillC(pal[1]))     // 脖子与头相接
        path.reset()
        path.moveTo(3.4f, 0f); path.lineTo(0.8f, -2.9f)
        path.quadTo(-0.8f, -3.5f, -1.9f, -2.4f)
        path.lineTo(-1.9f, 2.4f)
        path.quadTo(-0.8f, 3.5f, 0.8f, 2.9f)
        path.close()
        c.drawPath(path, fillC(pal[0]))
        c.drawPath(path, lineC(pal[2], 0.2f))
        val pdx = cos(aim - neck) * 0.55f                                  // 瞳孔偏向猎物
        val pdy = sin(aim - neck) * 0.55f
        for (s in SIDES) {
            rf.set(-1.6f, s * 3.0f - 1.7f, 1.7f, s * 3.0f + 1.7f)
            c.drawOval(rf, fillC(pal[4]))
            c.drawOval(rf, lineC(pal[2], 0.18f))
            c.drawCircle(0.1f + pdx, s * 3.0f + pdy, 0.75f, fillC(0xFF1B1B1B.toInt()))
            c.drawCircle(0.4f, s * 3.0f - 0.5f, 0.3f, fillC(Color.argb(170, 255, 255, 255)))   // 复眼的高光
        }
        c.drawCircle(0.6f, 0f, 0.35f, fillC(pal[1]))                       // 单眼
        c.drawCircle(0.2f, -0.8f, 0.28f, fillC(pal[1]))
        c.drawCircle(0.2f, 0.8f, 0.28f, fillC(pal[1]))
        c.drawLine(3.1f, -0.5f, 4.3f, -(0.3f + chew * 1.0f), lineC(pal[2], 0.3f))     // 上颚
        c.drawLine(3.1f, 0.5f, 4.3f, 0.3f + chew * 1.0f, lineC(pal[2], 0.3f))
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