package app.qingjian.inputmethod.keyboard

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * 蜜蜂：基础物种（和蚂蚁一样由系统生成，不能领养）。会飞，不和地面的虫子互相推挤。
 *
 * 真实习性：
 *   · 从屏幕边缘飞进来，在按键上空飞行，转弯时身体倾斜
 *   · 找开着的花：停在花上方悬停，伸出喙采蜜，后腿的花粉篮慢慢鼓起来，花被碰得轻轻晃动
 *   · 采过几朵花、带着花粉时，会在原地跳"八字摆尾舞"（蜜蜂告诉同伴花在哪的方式），然后飞回去
 *   · 被打字的手指或天敌（螳螂）惊动会急速逃开，之后才回来
 *   · 螳螂会把蜜蜂当猎物；螳螂吃蜜蜂的成败由战斗规则决定
 *
 * 接入（建议放 2~3 只，最多同时 8 个新物种）：
 *   repeat(3) { critters.addCreature(Bee(dp).also { it.plants = plantField }) }
 *   没有植物模块时不设 plants，蜜蜂会在按键上空随意飞行、悬停。
 */
class Bee(private val dp: Float) : Creature {

    companion object {
        val SPECIES: Species = FoodWeb.register(Species("bee", "蜜蜂", 1, 11f, 60f, 130f, 70f, 100f, 35f, 70f, 25f)).also {
            it.kind = SpeciesKind.BASE                      // 基础物种
            it.basePower = 1.5f
            FoodWeb.link(Mantis.SPECIES, it)                // 螳螂吃蜜蜂
        }
        private const val B_WAIT = 0; private const val B_ENTER = 1; private const val B_FLY = 2
        private const val B_HOVER = 3; private const val B_DANCE = 4; private const val B_FLEE = 5
        private const val B_LEAVE = 6
        private val AMBER = intArrayOf(0xFFF2B01E.toInt(), 0xFFE89A12.toInt(), 0xFFF7C948.toInt())
    }

    var plants: PlantField? = null                          // 接上植物后，蜜蜂会去采花

    override val species: Species = SPECIES
    override var x = 0f
    override var y = 0f
    override val alive: Boolean get() = st != B_WAIT
    override val airborne: Boolean get() = true
    override fun sortY(): Float = y + 100000f               // 在空中，画在所有地面虫子的上面
    override val bodyRadiusDp: Float get() = 3.5f
    override fun nudge(dx: Float, dy: Float) { x += dx; y += dy }
    override var scaleK: Float = 1f
    override var lookSeed: Long = 0L

    private var st = B_WAIT
    private var timer = 0f
    private var clock = 0f
    private var ang = 0f
    private var spd = 0f
    private var bank = 0f                  // 转弯时的倾斜
    private var alt = 12f                  // 飞行高度（dp）
    private var flap = 0f
    private var seed = 0f
    private var tone = 0
    private var waitT = 2f
    private var tx = 0f; private var ty = 0f
    private var flower = -1
    private var hoverDur = 2f
    private var pollen = 0f
    private var visits = 0
    private var maxVisits = 3
    private var cx = 0f; private var cy = 0f               // 舞蹈的中心
    private var thrX = 0f; private var thrY = 0f
    private var exitAng = 0f
    private var gA = 255
    private val tmp = FloatArray(2)
    private val rf = RectF()
    private val clipP = android.graphics.Path()          // 复用，避免每帧新建对象
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    private fun u() = SPECIES.sizeDp * dp * scaleK / 11f
    private fun rnd(a: Float, b: Float) = a + Random.nextFloat() * (b - a)
    private fun wrap(a: Float): Float { var r = a; while (r > PI.toFloat()) r -= 2f * PI.toFloat(); while (r < -PI.toFloat()) r += 2f * PI.toFloat(); return r }
    private fun turnToward(cur: Float, want: Float, rate: Float, dt: Float): Float {
        val s = rate * dt
        return cur + wrap(want - cur).coerceIn(-s, s)
    }
    private fun deg(r: Float) = r * 180f / PI.toFloat()
    private fun ca(color: Int): Int = Color.argb(Color.alpha(color) * gA / 255, Color.red(color), Color.green(color), Color.blue(color))

    // ───────── 出生、离开、被吃 ─────────
    private fun spawn(area: RectF) {
        val side = Random.nextInt(3)                       // 左、右、上
        when (side) {
            0 -> { x = area.left - 20f * dp; y = area.top + area.height() * rnd(0.1f, 0.9f); ang = 0f }
            1 -> { x = area.right + 20f * dp; y = area.top + area.height() * rnd(0.1f, 0.9f); ang = PI.toFloat() }
            else -> { x = area.left + area.width() * rnd(0.1f, 0.9f); y = area.top - 20f * dp; ang = PI.toFloat() / 2f }
        }
        tone = if (lookSeed != 0L) Random(lookSeed).nextInt(3) else Random.nextInt(3)
        seed = rnd(0f, 10f)
        pollen = 0f; visits = 0; maxVisits = Random.nextInt(2, 5); flower = -1
        spd = SPECIES.walkSpd * dp; alt = 14f
        st = B_ENTER; timer = 0f
        tx = area.left + area.width() * rnd(0.2f, 0.8f); ty = area.top + area.height() * rnd(0.2f, 0.8f)
    }

    private fun releaseFlower() {
        if (flower >= 0) plants?.occupy(flower, false)
        flower = -1
    }

    private fun startLeave(area: RectF) {
        releaseFlower()
        val dl = x - area.left; val dr = area.right - x; val dt = y - area.top
        val m = min(dl, min(dr, dt))
        exitAng = when (m) { dl -> PI.toFloat(); dr -> 0f; else -> -PI.toFloat() / 2f }
        st = B_LEAVE; timer = 0f
    }

    private fun startFlee(px: Float, py: Float) {
        releaseFlower()
        thrX = px; thrY = py
        st = B_FLEE; timer = 0f
    }

    /** 被螳螂吃掉：自己消失，过一阵再有蜜蜂飞进来 */
    override fun takeBy(): Boolean {
        if (st == B_WAIT) return false
        releaseFlower()
        st = B_WAIT; waitT = SPECIES.recoverSec
        return true
    }

    override fun onTouch(px: Float, py: Float) {
        if (st == B_WAIT || st == B_FLEE || st == B_LEAVE) return
        if (hypot(px - x, py - y) < 45f * dp && Random.nextFloat() < 0.6f) startFlee(px, py)
    }

    // ───────── 选目标 ─────────
    private fun pickTarget(area: RectF) {
        releaseFlower()
        val p = plants
        if (p != null) {
            var best = -1
            var bd = Float.MAX_VALUE
            for (i in 0 until p.flowerCount()) {
                if (p.flowerOpen(i) < 0.6f || !p.flowerFree(i)) continue
                val d = hypot(p.flowerX(i) - x, p.flowerY(i) - y) + Random.nextFloat() * 90f * dp      // 加点随机，不总去最近的
                if (d < bd) { bd = d; best = i }
            }
            if (best >= 0) {
                flower = best
                p.occupy(best, true)
                tx = p.flowerX(best); ty = p.flowerY(best)
                return
            }
        }
        tx = area.left + area.width() * rnd(0.08f, 0.92f)               // 没有花：在按键上空随便找个点
        ty = area.top + area.height() * rnd(0.1f, 0.9f)
    }

    // ───────── 更新 ─────────
    override fun update(dt0: Float, env: CreatureEnv) {
        val dt = min(dt0, 0.05f)
        clock += dt
        flap += dt * 38f
        val area = env.area
        if (area.isEmpty) return
        var wantSpd = 0f
        var altT = 12f
        var turnRate = 3.2f
        var steer = true

        if ((st == B_ENTER || st == B_FLY || st == B_HOVER || st == B_DANCE) &&
            env.hasThreat(x, y, SPECIES.senseDanger * dp, SPECIES, tmp)) startFlee(tmp[0], tmp[1])

        when (st) {
            B_WAIT -> { waitT -= dt; if (waitT <= 0f) spawn(area); return }
            B_ENTER -> {
                timer += dt
                wantSpd = SPECIES.walkSpd * dp; altT = 14f
                if (x > area.left + 10f * dp && x < area.right - 10f * dp && y > area.top + 6f * dp) { st = B_FLY; timer = 0f; pickTarget(area) }
            }
            B_FLY -> {
                timer += dt
                val p = plants
                if (flower >= 0 && p != null) { tx = p.flowerX(flower); ty = p.flowerY(flower) - 2f * dp }
                val d = hypot(tx - x, ty - y)
                wantSpd = min(SPECIES.walkSpd * dp, 18f * dp + d * 1.8f)       // 临近目标时减速
                altT = 12f + 3f * sin(clock * 1.7f + seed)
                if (d < 6f * dp) { st = B_HOVER; timer = 0f; hoverDur = if (flower >= 0) rnd(2.0f, 3.6f) else rnd(0.8f, 1.6f) }
                if (timer > 12f) pickTarget(area)
            }
            B_HOVER -> {
                timer += dt
                steer = false
                altT = 5f
                val p = plants
                var hx = x; var hy = y
                if (flower >= 0 && p != null) {
                    if (p.flowerOpen(flower) < 0.3f) { visits++; pickTarget(area); st = B_FLY; return }   // 花谢了，换一朵
                    hx = p.flowerX(flower) + 1.5f * dp * sin(clock * 4f + seed)
                    hy = p.flowerY(flower) - 3f * dp + 1.2f * dp * sin(clock * 5.3f)
                    pollen = min(1f, pollen + 0.28f * dt)
                    if (Random.nextFloat() < 1.2f * dt) p.nudge(flower, (if (Random.nextBoolean()) 1f else -1f) * 0.12f)   // 蜜蜂一动，花跟着晃
                } else {
                    hx = x + 0.6f * dp * sin(clock * 6f + seed); hy = y + 0.5f * dp * sin(clock * 7.3f)
                }
                x += (hx - x) * min(1f, 6f * dt); y += (hy - y) * min(1f, 6f * dt)
                spd *= 0.85f
                if (timer > hoverDur) {
                    visits++
                    releaseFlower()
                    if (visits >= maxVisits && pollen > 0.4f) { st = B_DANCE; timer = 0f; cx = x; cy = y }
                    else if (visits >= maxVisits + 1) startLeave(area)
                    else { st = B_FLY; timer = 0f; pickTarget(area) }
                }
            }
            B_DANCE -> {                                         // 八字摆尾舞：沿一个横着的"8"字飞，同时腹部摆动
                timer += dt
                steer = false
                altT = 12f
                val t = timer * 4.2f
                val nx = cx + 7f * dp * sin(t)
                val ny = cy + 4f * dp * sin(2f * t)
                val vx = nx - x; val vy = ny - y
                if (hypot(vx, vy) > 0.01f) ang = turnToward(ang, atan2(vy, vx), 14f, dt)
                x = nx; y = ny
                if (timer > 1.9f) startLeave(area)
            }
            B_FLEE -> {
                timer += dt
                wantSpd = SPECIES.fleeSpd * dp; altT = 16f; turnRate = 7f
                val away = atan2(y - thrY, x - thrX) + 0.5f * sin(clock * 9f + seed)       // 受惊后之字形急逃
                ang = turnToward(ang, away, 7f, dt)
                steer = false
                if (timer > 1.8f && hypot(thrX - x, thrY - y) > SPECIES.senseDanger * dp * 1.3f) { st = B_FLY; timer = 0f; pickTarget(area) }
                if (timer > 5f) startLeave(area)
            }
            B_LEAVE -> {
                wantSpd = SPECIES.walkSpd * dp * 1.2f; altT = 14f
                ang = turnToward(ang, exitAng, 3f, dt); steer = false
                val m = 26f * dp
                if (x < area.left - m || x > area.right + m || y < area.top - m || y > area.bottom + m) {
                    st = B_WAIT; waitT = rnd(SPECIES.recoverSec * 0.5f, SPECIES.recoverSec); pollen = 0f
                    return
                }
            }
        }

        if (steer) {
            val bearing = atan2(ty - y, tx - x)
            val diff = wrap(bearing - ang)
            ang = turnToward(ang, bearing, turnRate, dt)
            bank += (diff.coerceIn(-1f, 1f) * 0.45f - bank) * min(1f, 6f * dt)      // 转弯时向内侧倾斜
        } else bank += (0f - bank) * min(1f, 6f * dt)
        spd += (wantSpd - spd) * min(1f, 3.5f * dt)
        if (st != B_HOVER && st != B_DANCE) {
            x += cos(ang) * spd * dt
            y += sin(ang) * spd * dt
        }
        alt += (altT - alt) * min(1f, 3f * dt)
    }

    // ───────── 绘制 ─────────
    private fun fillC(color: Int): Paint { fill.color = ca(color); return fill }
    private fun lineC(color: Int, w: Float): Paint { line.color = ca(color); line.strokeWidth = w; return line }

    override fun draw(c: Canvas, alpha: Int) {
        if (st == B_WAIT) return
        gA = alpha
        val uu = u() * (1f + alt * 0.012f)

        // 影子：飞得越高，离身体越远、越小越淡
        c.save()
        c.translate(x + alt * dp * 0.35f, y + alt * dp * 0.6f)
        c.rotate(deg(ang))
        val sa = (52f * (1f - min(1f, alt / 40f))).toInt()
        rf.set(-5f * uu * 0.8f, -2.2f * uu * 0.8f, 5f * uu * 0.8f, 2.2f * uu * 0.8f)
        c.drawOval(rf, fillC(Color.argb(sa, 0, 0, 0)))
        c.restore()

        c.save()
        c.translate(x, y)
        c.rotate(deg(ang))
        c.scale(uu, uu * (1f - 0.12f * kotlin.math.abs(bank)))         // 倾斜时从上面看身体变窄一点
        val amber = AMBER[tone]
        val dark = 0xFF2B1B0E.toInt()

        // 腿（悬在身体下面），后腿的花粉篮
        for (s in floatArrayOf(-1f, 1f)) {
            for (j in 0..2) {
                val lx = 2.2f - j * 1.3f
                c.drawLine(lx, s * 0.9f, lx - 0.6f + 0.2f * sin(clock * 9f + j), s * (2.3f + 0.2f * j), lineC(dark, 0.22f))
            }
            if (pollen > 0.08f) c.drawCircle(0.3f, s * 2.5f, 0.45f + 0.75f * pollen, fillC(0xFFFFD54F.toInt()))
        }

        // 腹部（带黑色条纹）
        c.save()
        rf.set(-7.6f, -2.6f, -0.4f, 2.6f)
        clipP.rewind(); clipP.addOval(rf, android.graphics.Path.Direction.CW)
        c.clipPath(clipP)
        c.drawRect(rf, fillC(amber))
        c.drawRect(-3.7f, -3f, -2.7f, 3f, fillC(dark))
        c.drawRect(-5.7f, -3f, -4.7f, 3f, fillC(dark))
        c.drawRect(-8f, -3f, -6.9f, 3f, fillC(dark))
        c.restore()
        // 胸（毛茸茸的深色）
        c.drawCircle(1.6f, 0f, 2.4f, fillC(0xFFB8791A.toInt()))
        c.drawCircle(1.6f, 0f, 1.3f, fillC(0xFF7A4E10.toInt()))
        // 头、复眼、触角、喙
        c.drawCircle(4.7f, 0f, 1.75f, fillC(dark))
        rf.set(4.3f, -1.9f, 5.6f, -0.6f); c.drawOval(rf, fillC(0xFF4A3520.toInt()))
        rf.set(4.3f, 0.6f, 5.6f, 1.9f); c.drawOval(rf, fillC(0xFF4A3520.toInt()))
        c.drawLine(5.9f, -0.6f, 8.2f, -1.7f + 0.3f * sin(clock * 6f), lineC(dark, 0.2f))
        c.drawLine(5.9f, 0.6f, 8.2f, 1.7f + 0.3f * sin(clock * 6f + 1f), lineC(dark, 0.2f))
        if (st == B_HOVER && flower >= 0) c.drawLine(6.2f, 0f, 8.6f, 0f, lineC(0xFF8A5A20.toInt(), 0.25f))   // 采蜜时伸出喙

        // 翅膀：快速拍动，用两层半透明模拟动态模糊
        val wing = 0x66DDEEFF
        for (s in floatArrayOf(-1f, 1f)) {
            val th = 95f + 35f * sin(flap + (if (s > 0f) 0.6f else 0f)) + deg(bank) * 0.6f * s
            for (g in 0..1) {
                val th2 = if (g == 0) th else 95f + 35f * sin(flap - 1.2f + (if (s > 0f) 0.6f else 0f))
                c.save()
                c.translate(1.8f, s * 1.4f)
                c.rotate(s * th2)
                rf.set(0f, -1.4f, 8.2f, 1.4f)
                c.drawOval(rf, fillC(if (g == 0) wing else 0x33DDEEFF))
                c.restore()
            }
            c.save()                                                   // 后翅更小
            c.translate(1.0f, s * 1.3f); c.rotate(s * (th + 18f))
            rf.set(0f, -1.0f, 5.6f, 1.0f); c.drawOval(rf, fillC(0x55DDEEFF))
            c.restore()
        }
        c.restore()
    }
}

/* ═════════════ 接入 ═════════════

repeat(3) { critters.addCreature(Bee(dp).also { it.plants = plantField }) }

// 之后：
//   · 每只蜜蜂在档案里是一个基础物种个体（初始攻击力 1.5），战斗、成长、存档自动接入
//   · 螳螂会把蜜蜂当猎物；被吃的蜜蜂过一阵会有新的飞进来
//   · 蜜蜂是空中单位：不会和地面的蚂蚁、蜈蚣、蛇互相推挤，蚂蚁也不会躲它
//   · 蜜蜂悬停在花上时会让花轻轻晃动（需要先给 PlantField 一个引用）

══════════════════════════════════════════ */
