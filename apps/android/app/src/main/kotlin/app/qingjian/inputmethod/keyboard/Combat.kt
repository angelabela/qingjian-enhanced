package app.qingjian.inputmethod.keyboard

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh
import kotlin.random.Random

/** 血腥程度：整体开关。OFF 时仍会分出胜负，但没有血迹 */
enum class GoreLevel { OFF, LIGHT, FULL }

/** 被打败的一方的结局：被吃掉 / 带伤逃脱 / 毫发无伤逃脱 */
enum class OutcomeKind { EATEN, ESCAPED_WOUNDED, ESCAPED_CLEAN }

/** 参战的个体：只包含战斗要用到的信息，和界面、绘制无关 */
class Fighter(
    val recordId: String,
    val species: Species,
    var power: Float,            // 有效攻击力（已计入伤势、饥饿、各种加成）
    var x: Float,
    var y: Float,
    val size: Float = 1f
)

class Outcome(val fighter: Fighter, val kind: OutcomeKind, val damage: Float, val eatenBy: List<String>)

/** 一次战斗的结果。成长模块、血迹绘制、联网同步、战报都读它 */
class CombatResult(
    val winners: List<Fighter>,
    val losers: List<Fighter>,
    val outcomes: List<Outcome>,
    val winnerPower: Float,
    val loserPower: Float,
    val gore: Float              // 0..1，血腥程度，已经按 GoreLevel 缩放
)

/** 战斗事件的简化记录，用于战报界面和联网上报 */
class CombatEvent(
    val timeMs: Long, val winnerSpecies: String, val winnerIds: List<String>, val loserIds: List<String>,
    val eatenIds: List<String>, val escapedIds: List<String>, val gore: Float
)

interface CombatListener { fun onCombat(result: CombatResult, event: CombatEvent) }

/** 预留：给有效攻击力加修饰（夜晚加成、服务器下发的活动加成、主场优势等），不用改战斗规则 */
interface PowerModifier { fun modify(f: Fighter, power: Float): Float }

/**
 * 战斗规则。放在接口后面，以后可以换成别的版本，也可以在服务器上用同一套规则复算（resolve 只依赖输入和 rng，
 * 传入同一个种子结果就完全一样，方便联网时由服务器裁决）。
 */
interface CombatRules {
    fun hostile(a: Species, b: Species): Boolean
    fun effectivePower(r: CreatureRecord): Float
    /** focusId：这次互动的被攻击者。传入时，败方里只有它可能被吃，其余个体最多受伤 */
    fun resolve(scene: List<Fighter>, rng: Random, focusId: String? = null): List<CombatResult>
}

class DefaultCombatRules : CombatRules {
    var winSharpness = 1.6f          // 越大，攻击力高的一方越稳赢
    var minWin = 0.03f               // 再弱的一方也有这么点机会赢
    var maxWin = 0.97f               // 再强的一方也不是稳赢
    var escapeBase = 0.30f           // 被打败的一方逃脱的基础概率
    var goreLevel = GoreLevel.FULL
    val modifiers = ArrayList<PowerModifier>()

    /** 谁会攻击谁：有捕食关系，或者是宿敌。同一物种不互相攻击 */
    override fun hostile(a: Species, b: Species): Boolean {
        if (a.id == b.id) return false
        return b.id in a.prey || a.id in b.prey || b.id in a.rivals
    }

    /** 有效攻击力 = 基础攻击力 × 伤势修正 × 饥饿修正。受伤越重越弱，越饿越凶 */
    override fun effectivePower(r: CreatureRecord): Float {
        val s = r.stats
        val hurt = 0.5f + 0.5f * (s.health / max(s.maxHealth, 0.01f))
        val hungry = 1f + 0.12f * (1f - s.fullness)
        return s.power * hurt * hungry
    }

    /** A 方赢的概率：攻击力比值取对数再压缩，比值越大越接近 maxWin，但永远留一点翻盘的机会 */
    fun winChance(sumA: Float, sumB: Float): Float {
        val r = ln(max(sumA, 0.01f) / max(sumB, 0.01f))
        return (0.5f + 0.5f * tanh(winSharpness * r)).coerceIn(minWin, maxWin)
    }

    /** 被打败的个体逃脱的概率：跑得越快越容易逃，对方领先越多越难逃 */
    fun escapeChance(loser: Fighter, winners: List<Fighter>, winSum: Float, loseSum: Float): Float {
        var avg = 0f
        for (w in winners) avg += w.species.fleeSpd
        avg /= max(1, winners.size)
        val speed = (loser.species.fleeSpd / max(1f, avg)).coerceIn(0.5f, 2f)
        val gap = max(1f, winSum / max(loseSum, 0.01f))
        return (escapeBase + 0.22f * (speed - 1f) - 0.18f * ln(gap)).coerceIn(0.06f, 0.65f)
    }

    private class SpPair(val a: String, val b: String, val gap: Float)

    override fun resolve(scene: List<Fighter>, rng: Random, focusId: String?): List<CombatResult> {
        val bySp = LinkedHashMap<String, MutableList<Fighter>>()
        for (f in scene) bySp.getOrPut(f.species.id) { ArrayList() }.add(f)
        val ids = bySp.keys.toList()
        val pairs = ArrayList<SpPair>()
        for (i in ids.indices) for (j in i + 1 until ids.size) {
            val sa = bySp[ids[i]]!![0].species
            val sb = bySp[ids[j]]!![0].species
            if (hostile(sa, sb)) pairs.add(SpPair(ids[i], ids[j], abs(sum(bySp[ids[i]]!!) - sum(bySp[ids[j]]!!))))
        }
        pairs.sortByDescending { it.gap }                     // 实力悬殊的先处理
        val used = HashSet<String>()                          // 一个个体在一次结算里只打一场
        val results = ArrayList<CombatResult>()
        for (p in pairs) {
            val a = bySp[p.a]!!.filter { it.recordId !in used }
            val b = bySp[p.b]!!.filter { it.recordId !in used }
            if (a.isEmpty() || b.isEmpty()) continue
            val sumA = sum(a); val sumB = sum(b)
            val aWins = rng.nextFloat() < winChance(sumA, sumB)
            val winners = if (aWins) a else b
            val losers = if (aWins) b else a
            val winSum = if (aWins) sumA else sumB
            val loseSum = if (aWins) sumB else sumA
            val outcomes = ArrayList<Outcome>()
            val eaterIds = winners.map { it.recordId }
            var eaten = 0
            val eatCap = max(1, winners.size)                 // 同时最多吃掉的数量
            for (l in losers.sortedBy { it.power }) {         // 先从最弱的下手
                val escape = rng.nextFloat() < escapeChance(l, winners, winSum, loseSum)
                val canEat = focusId == null || l.recordId == focusId
                if (!escape && eaten < eatCap && canEat) {
                    eaten++
                    outcomes.add(Outcome(l, OutcomeKind.EATEN, 1f, eaterIds))
                } else {
                    val wounded = escape && rng.nextFloat() < 0.6f || !escape
                    val dmg = if (wounded) (0.15f + 0.35f * rng.nextFloat()) * min(2f, winSum / max(loseSum, 0.01f)) / 2f else 0f
                    outcomes.add(Outcome(l, if (wounded) OutcomeKind.ESCAPED_WOUNDED else OutcomeKind.ESCAPED_CLEAN, dmg, eaterIds))
                }
            }
            for (f in winners) used.add(f.recordId)
            for (f in losers) used.add(f.recordId)
            results.add(CombatResult(winners, losers, outcomes, winSum, loseSum, goreOf(eaten, winSum, loseSum, outcomes)))
        }
        return results
    }

    private fun sum(l: List<Fighter>): Float { var s = 0f; for (f in l) s += f.power; return s }

    private fun goreOf(eaten: Int, winSum: Float, loseSum: Float, outcomes: List<Outcome>): Float {
        val k = when (goreLevel) { GoreLevel.OFF -> 0f; GoreLevel.LIGHT -> 0.5f; GoreLevel.FULL -> 1f }
        var g = 0.35f + (if (eaten > 0) 0.4f else 0f) + 0.25f * min(1f, winSum / max(loseSum, 0.01f) / 4f)
        for (o in outcomes) if (o.kind == OutcomeKind.ESCAPED_WOUNDED) g += 0.05f
        return (g * k).coerceIn(0f, 1f)
    }

    /** 给绘制用：这次结局应该喷多少血滴、血泊多大（单位交给绘制层按 dp 换算） */
    fun splatterCount(o: Outcome, gore: Float): Int = when (o.kind) {
        OutcomeKind.EATEN -> (10 + 28 * gore).toInt()
        OutcomeKind.ESCAPED_WOUNDED -> (4 + 12 * gore).toInt()
        OutcomeKind.ESCAPED_CLEAN -> 0
    }
}

/**
 * 战场：把互相靠近的参战个体归成"场景"，交给规则结算。
 *   · 距离在 engageRadius 以内的个体连成一个场景（连锁相连也算），场景里要有敌对关系才会打
 *   · 打过的个体有冷却时间，不会连环开战
 * 位置单位和 engageRadius 一致（一般是 px，用 60f * dp）。
 */
class CombatArena(private val rules: CombatRules, var engageRadius: Float = 180f, var cooldownSec: Float = 6f) {
    private val cooldown = HashMap<String, Long>()
    private val listeners = ArrayList<CombatListener>()
    private val log = ArrayList<CombatEvent>()
    var logCapacity = 50

    fun addListener(l: CombatListener) { if (!listeners.contains(l)) listeners.add(l) }
    fun removeListener(l: CombatListener) { listeners.remove(l) }
    fun recentEvents(): List<CombatEvent> = ArrayList(log)

    fun isCoolingDown(recordId: String, nowMs: Long): Boolean = (cooldown[recordId] ?: 0L) > nowMs

    /** 把靠近的个体分成场景，只保留包含敌对双方的 */
    fun scenes(fighters: List<Fighter>): List<List<Fighter>> {
        val n = fighters.size
        val parent = IntArray(n) { it }
        fun find(i: Int): Int { var x = i; while (parent[x] != x) { parent[x] = parent[parent[x]]; x = parent[x] }; return x }
        val r2 = engageRadius * engageRadius
        for (i in 0 until n) for (j in i + 1 until n) {
            val dx = fighters[i].x - fighters[j].x; val dy = fighters[i].y - fighters[j].y
            if (dx * dx + dy * dy <= r2) parent[find(i)] = find(j)
        }
        val groups = HashMap<Int, MutableList<Fighter>>()
        for (i in 0 until n) groups.getOrPut(find(i)) { ArrayList() }.add(fighters[i])
        val out = ArrayList<List<Fighter>>()
        for (g in groups.values) {
            var hostilePair = false
            loop@ for (i in g.indices) for (j in i + 1 until g.size) {
                if (rules.hostile(g[i].species, g[j].species)) { hostilePair = true; break@loop }
            }
            if (hostilePair) out.add(g)
        }
        return out
    }

    /** 结算一轮：返回这一轮发生的所有战斗。调用频率不用高，每秒几次就够 */
    fun run(fighters: List<Fighter>, nowMs: Long, focusId: String? = null, rng: Random = Random.Default): List<CombatResult> {
        val ready = fighters.filter { !isCoolingDown(it.recordId, nowMs) }
        val all = ArrayList<CombatResult>()
        for (scene in scenes(ready)) {
            for (res in rules.resolve(scene, rng, focusId)) {
                all.add(res)
                val until = nowMs + (cooldownSec * 1000f).toLong()
                for (f in res.winners) cooldown[f.recordId] = until
                for (f in res.losers) cooldown[f.recordId] = until
                val ev = CombatEvent(nowMs, res.winners[0].species.id, res.winners.map { it.recordId }, res.losers.map { it.recordId },
                    res.outcomes.filter { it.kind == OutcomeKind.EATEN }.map { it.fighter.recordId },
                    res.outcomes.filter { it.kind != OutcomeKind.EATEN }.map { it.fighter.recordId }, res.gore)
                log.add(ev)
                if (log.size > logCapacity) log.removeAt(0)
                for (i in listeners.indices) listeners[i].onCombat(res, ev)
            }
        }
        return all
    }
}

/* ═════════════ 使用 ═════════════

val rules = DefaultCombatRules()
val arena = CombatArena(rules, engageRadius = 60f * dp, cooldownSec = 6f)

// 每秒几次：把场上的个体转成 Fighter（位置用 px，攻击力用 rules.effectivePower(record)）
val fighters = world.map { Fighter(it.record.id, species, rules.effectivePower(it.record), it.x, it.y, it.record.stats.sizeScale) }
for (res in arena.run(fighters, System.currentTimeMillis())) {
    // res.outcomes：每个失败者的结局（被吃 / 带伤逃脱 / 毫发无伤逃脱）
    // res.gore：这场的血腥程度，传给 BloodFx
    // res.winners：胜利方，交给成长模块（下一个模块）决定是否加攻击力、体型
}

// 可调
rules.goreLevel = GoreLevel.LIGHT          // 血腥分级，OFF 则没有血
rules.winSharpness = 2.0f                  // 强者更稳赢
rules.escapeBase = 0.4f                    // 弱者更容易逃脱
rules.modifiers.add(...)                   // 加成：夜晚、活动、主场优势等（预留）

// 联网：服务器用同一套规则、同一个 Random(seed) 结算，客户端只播放结果

══════════════════════════════════════════ */
