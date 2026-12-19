package app.qingjian.inputmethod.keyboard

import android.content.Context

/** 本机用户的身份。现在是首次启动时生成的随机 ID；以后接入账号体系，只改这里 */
class LocalIdentity(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("identity", Context.MODE_PRIVATE)
    val userId: String = sp.getString("user_id", null) ?: Ids.newId().also { sp.edit().putString("user_id", it).apply() }
    var displayName: String?                       // 预留：用户自己设置的名字
        get() = sp.getString("display_name", null)
        set(v) { sp.edit().putString("display_name", NameRules.sanitize(v)).apply() }
}

/* ═════════════ 领养 ═════════════ */

sealed class AdoptResult {
    class Ok(val record: CreatureRecord) : AdoptResult()
    object UnknownSpecies : AdoptResult()
    object NotAdoptable : AdoptResult()          // 基础物种（蚂蚁等）不能领养
    object LimitReached : AdoptResult()          // 这个物种领养数量已到上限
    object Denied : AdoptResult()                // 被策略拒绝（以后：未登录、每日次数等）
}

/** 领养策略：以后可以由服务器决定谁能领养什么 */
interface AdoptionPolicy { fun canAdopt(ownerId: String, species: Species): Boolean }
object OpenAdoptionPolicy : AdoptionPolicy { override fun canAdopt(ownerId: String, species: Species) = true }

/** 可领养物种的展示信息。用户只能看和选，不能改任何属性 */
class AdoptionOffer(val speciesId: String, val name: String, val basePower: Float, val level: Int)

class AdoptionService(
    private val book: RecordBook,
    private val ownerId: () -> String,
    var policy: AdoptionPolicy = OpenAdoptionPolicy
) {
    /** 可以领养的物种目录 */
    fun catalog(): List<AdoptionOffer> {
        FoodWeb.ensureLoaded()
        return FoodWeb.all().filter { it.kind == SpeciesKind.ADOPTABLE }.map { AdoptionOffer(it.id, it.name, it.basePower, it.level) }
    }

    fun adopt(speciesId: String): AdoptResult {
        val sp = FoodWeb.get(speciesId) ?: return AdoptResult.UnknownSpecies
        if (sp.kind != SpeciesKind.ADOPTABLE) return AdoptResult.NotAdoptable
        val me = ownerId()
        if (!policy.canAdopt(me, sp)) return AdoptResult.Denied
        val have = book.ofOwner(me).count { it.speciesId == sp.id && it.alive }
        if (have >= book.maxPerSpeciesPerOwner) return AdoptResult.LimitReached
        val r = book.adopt(sp, me) ?: return AdoptResult.Denied
        return AdoptResult.Ok(r)
    }

    /** 给自己的个体起名（预留的自定义名称入口）。物种名称不能改 */
    fun rename(recordId: String, nickname: String?): Boolean = book.rename(recordId, ownerId(), nickname)

    /** 放生：只能放生自己的 */
    fun release(recordId: String): Boolean {
        val r = book.get(recordId) ?: return false
        if (r.ownerId != ownerId()) return false
        book.remove(recordId)
        return true
    }

    fun mine(): List<CreatureRecord> = book.ofOwner(ownerId())
}

/* ═════════════ 快照与签名 ═════════════ */

/** 个体的传输快照：payload 是档案的 JSON，signature 由服务器签发 */
class CreatureSnapshot(val payload: String, val signature: String?, val fromUser: String, val issuedAt: Long)

/**
 * 签名接口。真正上线时必须换成"服务器签发、客户端用公钥验证"的实现：
 * 客户端自己能签名，就等于用户能随便改自己的攻击力。
 */
interface SnapshotSigner {
    fun sign(payload: String): String?
    fun verify(payload: String, signature: String?): Boolean
}

/** 占位：不签名、全部放行。只能用于本地测试 */
object UnsignedSigner : SnapshotSigner {
    override fun sign(payload: String): String? = null
    override fun verify(payload: String, signature: String?) = true
}

/* ═════════════ 网络接口 ═════════════ */

interface NetworkListener {
    fun onInvaderArrived(s: CreatureSnapshot) {}          // 别的用户的个体入侵过来
    fun onAuthoritativeStats(s: CreatureSnapshot) {}      // 服务器下发的权威属性（出征回来、战绩结算后）
    fun onInvaderLeft(recordId: String) {}                // 来访者被召回
}

interface NetworkBridge {
    val online: Boolean
    fun setListener(l: NetworkListener?)
    fun sendInvader(s: CreatureSnapshot, targetUserId: String?): Boolean    // 派自己的个体去入侵别人
    fun recall(recordId: String)
    fun report(ev: CombatEvent)                                              // 战报上报，服务器据此复核
}

/** 没联网时用的空实现，所有联网功能都安全地什么都不做 */
object OfflineBridge : NetworkBridge {
    override val online = false
    override fun setListener(l: NetworkListener?) {}
    override fun sendInvader(s: CreatureSnapshot, targetUserId: String?) = false
    override fun recall(recordId: String) {}
    override fun report(ev: CombatEvent) {}
}

/* ═════════════ 入侵管理 ═════════════ */

/**
 * 入侵规则：
 *   · 只有可领养物种能出征，基础物种（蚂蚁）不能
 *   · 出征的个体本地暂时消失（extras["away"]），回来或被召回后才恢复
 *   · 来访者带着服务器签名的快照，验签、校验范围后以 REMOTE 身份加入，限时停留，不存本地存档
 */
class InvasionManager(
    private val book: RecordBook,
    private val bridge: NetworkBridge,
    private val signer: SnapshotSigner,
    private val myUserId: () -> String,
    private val guard: StatsGuard = StatsGuard(),
    private val time: () -> Long = { System.currentTimeMillis() }
) : NetworkListener {
    var maxVisitors = 2
    var stayMs = 120_000L                       // 来访者停留多久
    var maxSnapshotAgeMs = 10 * 60_000L         // 快照太旧就拒收，防止重放
    var protectOwnedFromInvaders = true         // 为 true 时，入侵者不会真的吃掉用户领养的个体（见 shouldSpare）

    private val visitors = LinkedHashMap<String, Long>()     // 来访者 ID -> 离开时间

    init { bridge.setListener(this) }

    fun isAway(r: CreatureRecord) = r.extras["away"] == "1"
    fun visitorCount() = visitors.size

    /** 派自己的个体出征。成功返回 true */
    fun send(recordId: String, targetUserId: String? = null): Boolean {
        val r = book.get(recordId) ?: return false
        val sp = FoodWeb.get(r.speciesId) ?: return false
        if (!bridge.online || sp.kind != SpeciesKind.ADOPTABLE || r.origin != Origin.ADOPTED) return false
        if (r.ownerId != myUserId() || !r.alive || isAway(r)) return false
        val payload = RecordJson.encodeOne(r)
        val snap = CreatureSnapshot(payload, signer.sign(payload), myUserId(), time())
        if (!bridge.sendInvader(snap, targetUserId)) return false
        r.extras["away"] = "1"
        book.markChanged(r)
        return true
    }

    fun recall(recordId: String) {
        bridge.recall(recordId)
        book.get(recordId)?.let { if (isAway(it)) { it.extras.remove("away"); book.markChanged(it) } }
    }

    override fun onInvaderArrived(s: CreatureSnapshot) {
        if (visitors.size >= maxVisitors) return
        if (!signer.verify(s.payload, s.signature)) return
        if (time() - s.issuedAt > maxSnapshotAgeMs) return
        val src = RecordJson.decodeOne(s.payload) ?: return
        val sp = FoodWeb.get(src.speciesId) ?: return
        if (sp.kind != SpeciesKind.ADOPTABLE) return              // 基础物种不能入侵
        if (book.get(src.id) != null) return                       // ID 冲突：已经在场
        val r = CreatureRecord(src.id, src.speciesId, Origin.REMOTE, src.ownerId, src.lookSeed, src.personality, src.createdAt)
        r.stats.copyFrom(src.stats)
        r.nickname = src.nickname
        r.remoteHome = s.fromUser
        guard.clamp(sp, r.stats)                                   // 范围校验：攻击力不能超过物种上限
        book.add(r)
        visitors[r.id] = time() + stayMs
    }

    override fun onInvaderLeft(recordId: String) { dismiss(recordId) }

    /** 服务器下发的权威属性：覆盖本地数值，并让出征的个体回家 */
    override fun onAuthoritativeStats(s: CreatureSnapshot) {
        if (!signer.verify(s.payload, s.signature)) return
        val src = RecordJson.decodeOne(s.payload) ?: return
        val r = book.get(src.id) ?: return
        if (r.ownerId != myUserId()) return
        r.stats.copyFrom(src.stats)
        r.extras.remove("away")
        book.markChanged(r)
    }

    /** 每秒调用几次：来访者到时间就离开 */
    fun update() {
        if (visitors.isEmpty()) return
        val now = time()
        val it = visitors.entries.iterator()
        val leaving = ArrayList<String>()
        while (it.hasNext()) { val e = it.next(); if (e.value <= now) leaving.add(e.key) }
        for (id in leaving) dismiss(id)
    }

    private fun dismiss(id: String) {
        visitors.remove(id)
        book.remove(id)
    }

    /** 被入侵者打败时，是否手下留情（只受伤不被吃）。M6 在结算战斗时调用 */
    fun shouldSpare(loser: CreatureRecord, winner: CreatureRecord): Boolean =
        protectOwnedFromInvaders && winner.origin == Origin.REMOTE && loser.origin == Origin.ADOPTED
}

/* ═════════════ 使用 ═════════════

val identity = LocalIdentity(context)
val adoption = AdoptionService(book, ownerId = { identity.userId })

adoption.catalog()                                   // 可领养的物种列表
when (val res = adoption.adopt("centipede")) {       // 用户只能选物种
    is AdoptResult.Ok -> res.record
    AdoptResult.LimitReached -> ...
    else -> ...
}
adoption.rename(record.id, "小黑")                    // 给个体起名（预留）

// 联网接入后：
val invasion = InvasionManager(book, myBridge, serverSigner, { identity.userId })
invasion.send(record.id)                             // 出征
invasion.update()                                    // 每秒几次，来访者到点离开
// 没联网时传 OfflineBridge + UnsignedSigner 即可，所有联网功能自动空转

══════════════════════════════════════════ */
