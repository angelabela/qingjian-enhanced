package app.qingjian.inputmethod.keyboard

import java.util.UUID
import kotlin.math.max
import kotlin.random.Random

/** 物种类别：基础物种（蚂蚁等）由系统生成，不参与用户饲养；可领养物种由用户领养并饲养 */
enum class SpeciesKind { BASE, ADOPTABLE }

/** 个体的来历：野生（系统生成）、领养（用户饲养）、远程（别的用户的个体入侵过来） */
enum class Origin { WILD, ADOPTED, REMOTE }

/** 个体被打败后的处理：先默认"休养后复活"，以后可以按产品需要改成永久死亡 */
enum class DeathPolicy { RESPAWN, PERMANENT }

/** 每个个体一个全局唯一的 ID（UUID），联网后也不会和别的用户的个体冲突 */
object Ids {
    fun newId(): String = UUID.randomUUID().toString()
}

/** 性格：出生时随机、之后不变，不能由用户设置。以后影响行为的倾向（好斗、胆大、食量） */
class Personality(val aggression: Float, val boldness: Float, val appetite: Float) {
    companion object {
        fun random(): Personality =
            Personality(rnd(0.2f, 0.8f), rnd(0.2f, 0.8f), rnd(0.3f, 0.9f))
        private fun rnd(a: Float, b: Float) = a + Random.nextFloat() * (b - a)
    }
}

/** 个体的数值属性。它们只会因为游戏内的结果（战斗、进食、时间）改变，用户不能直接设置 */
class CreatureStats {
    var power = 1f                  // 攻击力：同一物种出生时完全一样
    var maxHealth = 1f
    var health = 1f
    var fullness = 0.7f             // 饱食度 0..1，越饿越凶、越会冒险觅食
    var sizeScale = 1f              // 体型相对初始的倍数，随攻击力慢慢变大
    var ageSec = 0f                 // 累计在场时间（秒）
    var exp = 0f                    // 经验，用于成长
    var wins = 0
    var losses = 0
    var kills = 0
    var escapes = 0

    fun copyFrom(o: CreatureStats) {
        power = o.power; maxHealth = o.maxHealth; health = o.health; fullness = o.fullness
        sizeScale = o.sizeScale; ageSec = o.ageSec; exp = o.exp
        wins = o.wins; losses = o.losses; kills = o.kills; escapes = o.escapes
    }
}

/**
 * 一个个体的完整档案。以后存储、联网、界面显示都只和它打交道。
 * 预留：nickname（用户给个体起名）、ownerId / remoteHome（联网）、generation（繁殖）、extras（新字段）。
 */
class CreatureRecord(
    val id: String,                 // 全局唯一 ID
    val speciesId: String,          // 物种 ID，物种名称由系统决定，用户不能改
    val origin: Origin,
    var ownerId: String?,           // 饲养它的用户；基础物种和野生个体没有主人
    val lookSeed: Long,             // 外观种子：同一个体每次出现颜色、花纹都一样
    val personality: Personality,
    val createdAt: Long
) {
    companion object { const val SCHEMA = 1 }

    var nickname: String? = null            // 预留：用户给自己的个体起的名字（不是物种名）
    val stats = CreatureStats()
    var lastSeenAt: Long = createdAt
    var alive = true
    var deathPolicy = DeathPolicy.RESPAWN
    var generation = 0                      // 预留：繁殖代数
    var schemaVersion = SCHEMA
    var remoteHome: String? = null          // 预留：远程个体来自哪位用户 / 哪个服务器
    var recoverAt: Long = 0L                // 被打败后休养到什么时候（毫秒时间戳），0 表示不用休养
    val extras = HashMap<String, String>()  // 预留：以后新增的字段先放这里，存储时原样保存，不必改存储格式

    /** 界面上显示的名字：有昵称用昵称，没有就用物种名 */
    val displayName: String get() = nickname ?: (FoodWeb.get(speciesId)?.name ?: speciesId)
}

/** 昵称规则：长度、字符限制。以后可以接入敏感词过滤 */
object NameRules {
    const val MAX_LEN = 12

    fun sanitize(raw: String?): String? {
        val t = raw?.trim()?.filter { !it.isISOControl() } ?: return null
        if (t.isEmpty()) return null
        return t.take(MAX_LEN)
    }
}

/** 出生属性的来源。默认直接用物种表里的初始值；以后可以换成服务器下发的版本，客户端不用改 */
interface StatsFactory {
    fun create(species: Species, origin: Origin): CreatureStats
}

class DefaultStatsFactory : StatsFactory {
    override fun create(species: Species, origin: Origin): CreatureStats {
        val s = CreatureStats()
        s.power = species.basePower              // 同一物种初始攻击力完全相同
        s.maxHealth = 1f; s.health = 1f
        s.fullness = 0.7f; s.sizeScale = 1f
        return s
    }
}

/** 属性的合法范围。任何来源的数据（本地读取、网络下发）写入前都要过一遍，防止异常值 */
class StatsGuard {
    fun clamp(species: Species, s: CreatureStats) {
        s.power = s.power.coerceIn(species.basePower * 0.5f, species.basePower * species.powerCap)
        s.sizeScale = s.sizeScale.coerceIn(0.8f, species.sizeCap)
        s.maxHealth = s.maxHealth.coerceIn(0.5f, 5f)
        s.health = s.health.coerceIn(0f, s.maxHealth)
        s.fullness = s.fullness.coerceIn(0f, 1f)
        s.ageSec = max(0f, s.ageSec)
        s.exp = max(0f, s.exp)
    }
}

/** 档案变化的监听：存储模块、界面、网络同步都挂在这里，互不依赖 */
interface RecordListener {
    fun onAdded(r: CreatureRecord) {}
    fun onChanged(r: CreatureRecord) {}
    fun onRemoved(r: CreatureRecord) {}
}

/**
 * 所有个体档案的登记处。
 * 规则：
 *   · 基础物种（蚂蚁等）只能由系统生成（createBase），不能被领养
 *   · 可领养物种（蜈蚣、蛇、壁虎、蜘蛛等）用户只能"选物种领养"（adopt），不能设置任何属性
 *   · 昵称只有主人能改，并且要通过 NameRules
 */
class RecordBook(
    private val factory: StatsFactory = DefaultStatsFactory(),
    private val guard: StatsGuard = StatsGuard(),
    var time: () -> Long = { System.currentTimeMillis() }       // 时间源可替换，方便测试和服务器校时
) {
    var maxPerSpeciesPerOwner = 2           // 每位用户每个物种最多领养几只
    private val byId = LinkedHashMap<String, CreatureRecord>()
    private val listeners = ArrayList<RecordListener>()

    fun addListener(l: RecordListener) { if (!listeners.contains(l)) listeners.add(l) }
    fun removeListener(l: RecordListener) { listeners.remove(l) }

    fun get(id: String): CreatureRecord? = byId[id]
    fun all(): List<CreatureRecord> = ArrayList(byId.values)
    fun ofSpecies(speciesId: String): List<CreatureRecord> = byId.values.filter { it.speciesId == speciesId }
    fun ofOwner(ownerId: String): List<CreatureRecord> = byId.values.filter { it.ownerId == ownerId }
    val size: Int get() = byId.size

    private fun newRecord(species: Species, origin: Origin, ownerId: String?): CreatureRecord {
        val r = CreatureRecord(Ids.newId(), species.id, origin, ownerId, Random.nextLong(), Personality.random(), time())
        r.stats.copyFrom(factory.create(species, origin))
        guard.clamp(species, r.stats)
        return r
    }

    /** 系统生成一个基础物种的个体（蚂蚁等）；不是基础物种返回 null */
    fun createBase(species: Species): CreatureRecord? {
        if (species.kind != SpeciesKind.BASE) return null
        return add(newRecord(species, Origin.WILD, null))
    }

    /** 用户领养：只能选物种，属性由系统决定；不是可领养物种、或超过领养上限返回 null */
    fun adopt(species: Species, ownerId: String): CreatureRecord? {
        if (species.kind != SpeciesKind.ADOPTABLE) return null
        val have = ofOwner(ownerId).count { it.speciesId == species.id && it.alive }
        if (have >= maxPerSpeciesPerOwner) return null
        return add(newRecord(species, Origin.ADOPTED, ownerId))
    }

    /** 把一份已有的档案放进来：给本地读取和以后的网络导入用。会校验属性范围，ID 重复则覆盖 */
    fun add(r: CreatureRecord): CreatureRecord {
        FoodWeb.get(r.speciesId)?.let { guard.clamp(it, r.stats) }
        val existed = byId.put(r.id, r) != null
        for (i in listeners.indices) if (existed) listeners[i].onChanged(r) else listeners[i].onAdded(r)
        return r
    }

    /** 改昵称：只有主人能改，内容要通过规则。物种名称不能改 */
    fun rename(id: String, byOwnerId: String, raw: String?): Boolean {
        val r = byId[id] ?: return false
        if (r.ownerId == null || r.ownerId != byOwnerId) return false
        val name = NameRules.sanitize(raw)
        r.nickname = name
        notifyChanged(r)
        return true
    }

    /** 修改完属性后调用：校验范围并通知监听者（存储、界面、网络） */
    fun markChanged(r: CreatureRecord) {
        FoodWeb.get(r.speciesId)?.let { guard.clamp(it, r.stats) }
        notifyChanged(r)
    }

    fun remove(id: String) {
        val r = byId.remove(id) ?: return
        for (i in listeners.indices) listeners[i].onRemoved(r)
    }

    fun clear() { byId.clear() }

    private fun notifyChanged(r: CreatureRecord) { for (i in listeners.indices) listeners[i].onChanged(r) }
}

/* ═════════════ 整体规划与各模块预留的接口 ═════════════

M1 数据模型（本文件）
   · Ids / CreatureRecord / CreatureStats / Personality / RecordBook / NameRules
   · 预留：StatsFactory（出生属性来源，以后可换成服务器下发）、StatsGuard（范围校验）、
          RecordListener（存储、界面、网络都挂在这里）、CreatureRecord.extras / nickname / remoteHome / generation
M2 本地存储：RecordStore 接口 + LocalRecordStore（版本号 JSON、原子写入、延迟合并保存、版本迁移）
M3 战斗：CombatRules 接口 + DefaultCombatRules（群体攻击力合计、逃脱概率、血腥等级、冷却）
M4 成长：GrowthRules 接口（攻击力与体型成长、防滚雪球、饥饿、伤势恢复、离线推进）
M5 领养与联网：AdoptionService、快照 Snapshot、NetworkBridge 接口（入侵 / 被入侵）、签名校验占位
M6 接入 CritterField：每个虫子绑定一份档案；用战斗规则替换写死的概率；体型缩放；血腥分级
M7 各物种行为的真实度打磨（逐个物种）

══════════════════════════════════════════ */
