package app.qingjian.inputmethod.keyboard

import android.graphics.Canvas
import android.graphics.RectF

/**
 * 一个物种的可调数值和食物链关系。速度单位 dp/s，距离单位 dp，时间单位秒。
 * 数值都是 var，设置页可以直接改（比如整体放慢、把某个物种的感知范围调小）。
 */
class Species(
    val id: String,
    val name: String,
    val level: Int,                 // 营养级：1 底层 / 食腐，2 中型捕食者，3 大型捕食者
    var sizeDp: Float,              // 体长
    var walkSpd: Float,             // 平时的速度
    var fleeSpd: Float,             // 受惊、恐慌时的速度
    var senseDanger: Float,         // 多远能察觉天敌
    var senseFood: Float,           // 多远能发现猎物或食物
    var lifeMin: Float,             // 每次在场的最短时间
    var lifeMax: Float,             // 每次在场的最长时间
    var recoverSec: Float           // 被吃掉后多久重新出现
) {
    val prey: MutableSet<String> = HashSet()          // 能吃谁
    val predators: MutableSet<String> = HashSet()     // 被谁吃

    var kind: SpeciesKind = SpeciesKind.BASE          // 基础物种（系统生成）/ 可领养物种（用户饲养）
    var basePower: Float = 1f                         // 初始攻击力：同一物种的所有个体完全一样
    var powerCap: Float = 4f                          // 攻击力上限 = basePower × powerCap
    var sizeCap: Float = 1.8f                         // 体型上限（相对初始体型的倍数）
    val rivals: MutableSet<String> = HashSet()        // 见面就会互相攻击的物种（不一定是捕食关系）
}

/** 食物链：所有物种登记在这里，捕食关系是一张表，新增物种只需要登记并 link */
object FoodWeb {
    private val all = LinkedHashMap<String, Species>()

    fun register(s: Species): Species { all[s.id] = s; return s }
    fun get(id: String): Species? = all[id]
    fun all(): Collection<Species> = all.values
    fun link(predator: Species, prey: Species) { predator.prey.add(prey.id); prey.predators.add(predator.id) }
    /** 两个物种天生互相敌对：见面就会攻击对方，由攻击力决定谁赢 */
    fun rival(a: Species, b: Species) { a.rivals.add(b.id); b.rivals.add(a.id) }

    /** 确保所有内置物种都已登记（读取存档、领养前调用一次） */
    fun ensureLoaded() { listOf(ANT, CENTIPEDE, SNAKE, SPIDER, Gecko.SPECIES, Mantis.SPECIES, Bee.SPECIES).size }
    fun eats(predator: String, prey: String): Boolean = all[predator]?.prey?.contains(prey) == true

    //                                      id           名称    级 体长   走    逃     察觉天敌 察觉猎物 在场(最短,最长) 恢复
    val ANT = register(Species("ant", "蚂蚁", 1, 14f, 38f, 125f, 95f, 130f, 22f, 45f, 12f))
    val CENTIPEDE = register(Species("centipede", "蜈蚣", 2, 74f, 36f, 150f, 75f, 100f, 26f, 42f, 26f))
    val SNAKE = register(Species("snake", "小蛇", 3, 120f, 38f, 95f, 0f, 200f, 30f, 48f, 0f))
    val SPIDER = register(Species("spider", "蜘蛛", 2, 12f, 30f, 95f, 95f, 120f, 35f, 60f, 60f))

    init {
        link(CENTIPEDE, ANT)       // 蜈蚣吃蚂蚁
        link(SNAKE, CENTIPEDE)     // 蛇吃蜈蚣
        link(SPIDER, ANT)          // 蜘蛛吃蚂蚁
        ANT.kind = SpeciesKind.BASE; ANT.basePower = 1f                       // 基础物种：系统生成，不参与领养
        SPIDER.kind = SpeciesKind.ADOPTABLE; SPIDER.basePower = 4f
        CENTIPEDE.kind = SpeciesKind.ADOPTABLE; CENTIPEDE.basePower = 8f
        SNAKE.kind = SpeciesKind.ADOPTABLE; SNAKE.basePower = 16f
        rival(CENTIPEDE, SPIDER)                                               // 蜈蚣和蜘蛛天生互相攻击
    }
}

/**
 * 新物种的统一接口。调用 critters.addCreature(它) 之后，它会自动：
 *   · 每帧更新（update）
 *   · 和蚂蚁、蜈蚣、蛇、蜘蛛按纵坐标一起分层绘制（draw / sortY）
 *   · 收到手指按下的通知（onTouch）
 *   · 通过 env 查询食物链：附近有没有猎物、有没有天敌，并吃掉猎物
 * 蚂蚁等现有物种会自动躲开"以蚂蚁为食"的新物种（FoodWeb.link(新物种, FoodWeb.ANT)）。
 */
interface Creature {
    val species: Species
    val x: Float
    val y: Float
    val alive: Boolean                          // 是否在场（不在场的不画、不参与查询）
    fun update(dt: Float, env: CreatureEnv)     // 不在场时也会被调用，用来计时和出生
    fun draw(c: Canvas, alpha: Int)
    fun sortY(): Float = y                      // 分层排序用的纵坐标
    /** 身体上用来做"不互相穿过"判断的点（默认只有头一个点）。蜈蚣、蛇、蚂蚁走到这些点附近会被推开 */
    val bodyPoints: Int get() = 1
    fun bodyPoint(k: Int, out: FloatArray) { out[0] = x; out[1] = y }
    val bodyRadiusDp: Float get() = 6f
    /** 被别的虫子挤开时，把自己平移 (dx, dy) */
    fun nudge(dx: Float, dy: Float) {}
    /** 成长带来的体型倍数，由 CritterField 每帧同步（默认忽略，实现了就会跟着档案变大） */
    var scaleK: Float
        get() = 1f
        set(_) {}
    /** 外观种子：来自个体档案，非 0 时每次出生的外观（种类、颜色）都一样 */
    var lookSeed: Long
        get() = 0L
        set(_) {}
    /** 在空中飞的物种：不参与地面的"不互相穿过"，地面的虫子也不会绕开它 */
    val airborne: Boolean get() = false
    /** 被捕食者吃掉：个体自己处理消失，成功返回 true */
    fun takeBy(): Boolean = false
    fun onTouch(px: Float, py: Float)
}

/** 新物种能看到的外部世界 */
interface CreatureEnv {
    val area: RectF
    fun onKey(x: Float, y: Float): Boolean
    /** r 范围内、物种 id 在 ids 里的最近个体：找到返回 true，位置写进 out[0]、out[1] */
    fun nearest(x: Float, y: Float, r: Float, ids: Set<String>, out: FloatArray): Boolean
    /** me 的天敌是否在 r 范围内（按食物链判断），位置写进 out */
    fun hasThreat(x: Float, y: Float, r: Float, me: Species, out: FloatArray): Boolean
    /** 吃掉 (x, y) 附近 r 范围内的一只 id 物种（目前支持 "ant"），成功返回 true；被吃的会从按键底下重新出来 */
    fun eat(id: String, x: Float, y: Float, r: Float): Boolean
}

/* ═════════════ 新增一个物种的写法（骨架）═════════════

val GECKO = FoodWeb.register(Species("gecko", "壁虎", 3, 30f, 30f, 120f, 80f, 140f, 25f, 40f, 40f))
FoodWeb.link(GECKO, FoodWeb.ANT)               // 壁虎吃蚂蚁；蚂蚁会自动躲它
FoodWeb.link(FoodWeb.SNAKE, GECKO)             // 蛇吃壁虎（hasThreat 会把蛇当成壁虎的天敌）

class Gecko(private val dp: Float) : Creature {
    override val species = GECKO
    override var x = 0f; override var y = 0f
    override var alive = false
    override fun update(dt: Float, env: CreatureEnv) { ... 出生、游走、捕猎、逃跑 ... }
    override fun draw(c: Canvas, alpha: Int) { ... }
    override fun onTouch(px: Float, py: Float) { ... }
}

critters.addCreature(Gecko(dp))

══════════════════════════════════════════ */
