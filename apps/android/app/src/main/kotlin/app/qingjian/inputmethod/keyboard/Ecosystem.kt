package app.qingjian.inputmethod.keyboard

import kotlin.random.Random

/**
 * 生态系统：把"屏幕上的虫子"和"个体档案"连起来的一层。CritterField 只通过它读写档案，
 * 以后换战斗规则、成长规则、领养方式，都不用动 CritterField。
 *
 * 虫子用"槽位名"（key）标识：蚂蚁是 "ant#0".."ant#4"，其余是 "centipede"、"snake"、"spider"、"gecko#0"……
 *   · 基础物种（蚂蚁）：绑定系统生成的野生档案，档案不够就自动生成
 *   · 可领养物种：绑定本机用户领养的档案；还没领养时，autoAdopt = true 会自动领养一只（方便现在没有领养界面时先跑起来）
 */
class Ecosystem(
    val book: RecordBook,
    private val ownerId: () -> String,
    val rules: DefaultCombatRules = DefaultCombatRules(),
    val growth: GrowthRules = DefaultGrowthRules(),
    var now: () -> Long = { System.currentTimeMillis() }
) {
    val arena = CombatArena(rules)
    var autoAdopt = true
    private val keyToId = HashMap<String, String>()
    private val idToKey = HashMap<String, String>()
    private val rng = Random.Default

    /** 读完存档后调用一次：登记物种、补算离线、让战斗自动结算成长 */
    fun start() {
        FoodWeb.ensureLoaded()
        growth.catchUp(book, now())
        arena.addListener(GrowthBridge(book, growth))
    }

    /** 每帧调用 */
    fun update(dt: Float) { growth.update(book, dt, now()) }

    fun record(key: String): CreatureRecord? = keyToId[key]?.let { book.get(it) }
    fun keyOf(recordId: String): String? = idToKey[recordId]

    private fun bind(key: String, r: CreatureRecord): CreatureRecord {
        keyToId[key] = r.id; idToKey[r.id] = key
        return r
    }

    /** 基础物种：优先复用还没被绑定的野生档案，没有就新生成一份 */
    fun bindBase(speciesId: String, key: String): CreatureRecord? {
        val sp = FoodWeb.get(speciesId) ?: return null
        val free = book.ofSpecies(speciesId).firstOrNull { it.origin == Origin.WILD && !idToKey.containsKey(it.id) }
        val r = free ?: book.createBase(sp) ?: return null
        return bind(key, r)
    }

    /** 可领养物种：绑定本机用户领养的档案；没有且允许自动领养时领养一只 */
    fun bindAdopted(speciesId: String, key: String): CreatureRecord? {
        val sp = FoodWeb.get(speciesId) ?: return null
        val me = ownerId()
        val free = book.ofOwner(me).firstOrNull {
            it.speciesId == speciesId && it.origin == Origin.ADOPTED && !idToKey.containsKey(it.id)
        }
        val r = free ?: (if (autoAdopt) book.adopt(sp, me) else null) ?: return null
        return bind(key, r)
    }

    /**
     * 战斗以外的胜负（比如一群蚂蚁把蜈蚣咬死了）：让胜方成长、败方扣分并进入休养。
     * 走的是和普通战斗同一套成长规则。
     */
    fun award(winnerKeys: List<String>, loserKey: String) {
        val lr = record(loserKey) ?: return
        val lsp = FoodWeb.get(lr.speciesId) ?: return
        val winners = ArrayList<Fighter>()
        var wp = 0f
        for (k in winnerKeys) {
            val r = record(k) ?: continue
            val sp = FoodWeb.get(r.speciesId) ?: continue
            val p = rules.effectivePower(r)
            winners.add(Fighter(r.id, sp, p, 0f, 0f, r.stats.sizeScale))
            wp += p
        }
        if (winners.isEmpty()) return
        val lp = rules.effectivePower(lr)
        val lf = Fighter(lr.id, lsp, lp, 0f, 0f, lr.stats.sizeScale)
        val res = CombatResult(winners, listOf(lf),
            listOf(Outcome(lf, OutcomeKind.EATEN, 1f, winners.map { it.recordId })), wp, lp, 1f)
        growth.onCombat(res, book, now(), rng)
    }

    /** 让档案的休养时间和画面里的重新出现时间一致 */
    fun setRecover(key: String, sec: Float) {
        record(key)?.let { it.recoverAt = now() + (sec * 1000f).toLong() }
    }
}

/* ═════════════ 接入 ═════════════

val book = RecordBook()
val persistence = RecordPersistence(book, LocalRecordStore(context)); persistence.start()
val identity = LocalIdentity(context)
val eco = Ecosystem(book, ownerId = { identity.userId }); eco.start()
critters.attachEcosystem(eco)            // 之后蜈蚣吃蚂蚁、蛇抓蜈蚣都由战斗规则决定

// 应用退到后台
persistence.flush()

// 不接 Ecosystem（eco = null）时，CritterField 仍然按原来的 eatChance / catchChance 工作

══════════════════════════════════════════ */
