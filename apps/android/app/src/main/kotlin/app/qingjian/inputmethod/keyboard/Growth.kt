package app.qingjian.inputmethod.keyboard

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * 成长规则：战斗结果怎样改变个体的属性、时间怎样改变个体的状态。
 * 放在接口后面，以后可以整体替换（比如服务器下发的成长曲线），CritterField 不用改。
 */
interface GrowthRules {
    /** 一场战斗结束后调用：结算胜负双方的属性变化 */
    fun onCombat(res: CombatResult, book: RecordBook, nowMs: Long, rng: Random)

    /** 每帧调用（内部每秒才真正计算一次）：饥饿、伤势恢复、体型增长、复活 */
    fun update(book: RecordBook, dt: Float, nowMs: Long)

    /** 启动、读完存档后调用一次：按离线时间补算 */
    fun catchUp(book: RecordBook, nowMs: Long)

    /** 绘制用的体型倍数 = 成长体型 × 年龄系数（刚出生的小一点） */
    fun visualScale(r: CreatureRecord): Float
}

class DefaultGrowthRules : GrowthRules {
    var powerGainChance = 0.40f      // 胜利后获得攻击力的基础概率
    var gainMin = 0.03f              // 每次增加基础攻击力的 3%~7%
    var gainMax = 0.07f
    var defeatPenalty = 0.15f        // 战败损失已成长部分的 15%
    var hungerSecFull = 600f         // 从饱到饿大约多少秒
    var sizeFollow = 0.02f           // 体型追上目标体型的速度，越小越慢
    var maxOfflineSec = 3 * 86400f   // 离线补算最多算 3 天
    var saveEverySec = 30f           // 持续变化的属性每隔多久通知一次存储

    private var acc = 0f
    private var saveT = 0f

    override fun onCombat(res: CombatResult, book: RecordBook, nowMs: Long, rng: Random) {
        val changed = LinkedHashSet<CreatureRecord>()
        var eatenCount = 0
        var eatenSize = 0f
        for (o in res.outcomes) {
            val lr = book.get(o.fighter.recordId) ?: continue
            val sp = FoodWeb.get(lr.speciesId) ?: continue
            val s = lr.stats
            s.losses++
            when (o.kind) {
                OutcomeKind.EATEN -> { eatenCount++; eatenSize += s.sizeScale; defeat(lr, sp, nowMs) }
                OutcomeKind.ESCAPED_WOUNDED -> {
                    s.escapes++; s.exp += 1f
                    s.health = max(0.05f * s.maxHealth, s.health - o.damage * s.maxHealth)
                }
                OutcomeKind.ESCAPED_CLEAN -> { s.escapes++; s.exp += 0.5f }
            }
            changed.add(lr)
        }
        val n = max(1, res.winners.size)
        val upset = if (res.loserPower > res.winnerPower) 1.5f else 1f      // 以弱胜强，更容易成长
        for (w in res.winners) {
            val wr = book.get(w.recordId) ?: continue
            val sp = FoodWeb.get(wr.speciesId) ?: continue
            val s = wr.stats
            s.wins++
            s.exp += 2f
            if (eatenCount > 0) {
                s.kills++
                s.fullness = min(1f, s.fullness + 0.25f * eatenSize / n)
                s.health = min(s.maxHealth, s.health + 0.1f * s.maxHealth)
            }
            val room = (1f - s.power / (sp.basePower * sp.powerCap)).coerceIn(0f, 1f)   // 越接近上限越难涨
            val base = if (eatenCount > 0) 1f else 0.4f                                   // 只打跑了对方，机会小一些
            val p = powerGainChance * room * upset * base / sqrt(n.toFloat())             // 人多分功，每人机会略低
            if (rng.nextFloat() < p) {
                s.power += sp.basePower * (gainMin + (gainMax - gainMin) * rng.nextFloat())
                s.exp += 3f
            }
            changed.add(wr)
        }
        for (r in changed) book.markChanged(r)
    }

    /** 战败被吃：失去一部分成长，休养一段时间后复活（基础物种一定复活；可领养物种看 deathPolicy） */
    private fun defeat(r: CreatureRecord, sp: Species, nowMs: Long) {
        val s = r.stats
        r.alive = false
        s.power = max(sp.basePower, s.power - (s.power - sp.basePower) * defeatPenalty)
        s.health = s.maxHealth
        r.recoverAt = if (sp.kind == SpeciesKind.BASE || r.deathPolicy == DeathPolicy.RESPAWN)
            nowMs + (sp.recoverSec * 1000f).toLong() else 0L
    }

    override fun update(book: RecordBook, dt: Float, nowMs: Long) {
        acc += dt
        if (acc < 1f) return
        val step = acc
        acc = 0f
        saveT += step
        val flush = saveT >= saveEverySec
        if (flush) saveT = 0f
        for (r in book.all()) {
            if (!r.alive) {
                if (r.recoverAt in 1..nowMs) { r.alive = true; r.recoverAt = 0L; r.stats.health = r.stats.maxHealth; book.markChanged(r) }
                continue
            }
            tick(r, step, nowMs)
            if (flush) book.markChanged(r)
        }
    }

    private fun tick(r: CreatureRecord, step: Float, nowMs: Long) {
        val sp = FoodWeb.get(r.speciesId) ?: return
        val s = r.stats
        s.ageSec += step
        val hunger = (1f / hungerSecFull) * (0.7f + 0.6f * r.personality.appetite)
        s.fullness = max(0f, s.fullness - hunger * step)
        if (s.fullness > 0.3f) s.health = min(s.maxHealth, s.health + 0.01f * s.maxHealth * step)
        else if (s.fullness < 0.1f) s.health = max(0.3f * s.maxHealth, s.health - 0.002f * s.maxHealth * step)  // 饿到极限会虚弱，但不会饿死
        val span = max(0.01f, sp.powerCap - 1f)
        val t = ((s.power / sp.basePower - 1f) / span).coerceIn(0f, 1f)
        val target = 1f + (sp.sizeCap - 1f) * t                  // 攻击力越高，目标体型越大
        s.sizeScale += (target - s.sizeScale) * min(1f, sizeFollow * step)
        r.lastSeenAt = nowMs
    }

    override fun catchUp(book: RecordBook, nowMs: Long) {
        for (r in book.all()) {
            val elapsed = min(max(0f, (nowMs - r.lastSeenAt) / 1000f), maxOfflineSec)
            if (elapsed < 1f) continue
            val s = r.stats
            if (!r.alive) {
                if (r.recoverAt in 1..nowMs) { r.alive = true; r.recoverAt = 0L; s.health = s.maxHealth }
            } else {
                if (s.fullness > 0.3f) s.fullness = max(0.3f, s.fullness - elapsed / 6000f)   // 离线时当作在自己觅食，饿不到哪去
                s.health = min(s.maxHealth, s.health + 0.01f * s.maxHealth * elapsed)
            }
            r.lastSeenAt = nowMs
            book.markChanged(r)
        }
    }

    override fun visualScale(r: CreatureRecord): Float =
        r.stats.sizeScale * (0.85f + 0.15f * min(1f, r.stats.ageSec / 900f))
}

/** 把战斗事件接到成长规则上：arena.addListener(GrowthBridge(...)) 之后，每场战斗自动结算成长 */
class GrowthBridge(private val book: RecordBook, private val rules: GrowthRules) : CombatListener {
    override fun onCombat(result: CombatResult, event: CombatEvent) {
        rules.onCombat(result, book, event.timeMs, Random.Default)
    }
}

/* ═════════════ 使用 ═════════════

val growth = DefaultGrowthRules()
growth.catchUp(book, System.currentTimeMillis())             // 读完存档后补算离线时间
arena.addListener(GrowthBridge(book, growth))                // 战斗结束自动结算

// 每帧
growth.update(book, dt, System.currentTimeMillis())

// 绘制：体型倍数
val scale = growth.visualScale(record)

// 可调
growth.powerGainChance = 0.25f       // 成长更慢
growth.defeatPenalty = 0.3f          // 战败损失更多
record.deathPolicy = DeathPolicy.PERMANENT   // 某个个体战败后不再复活

══════════════════════════════════════════ */
