package app.qingjian.inputmethod.keyboard

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/** 存储后端的统一接口。现在是本地文件，以后要换成云端或数据库，只要实现这个接口，其他模块不用改 */
interface RecordStore {
    fun load(): List<CreatureRecord>
    fun save(records: Collection<CreatureRecord>)
}

/**
 * 档案和 JSON 的互相转换。
 * 向前兼容：读到不认识的字段会原样存进 extras（前缀 "_u."），保存时再原样写回去，
 * 所以新版本多加的字段，旧版本打开、保存后不会丢。
 */
object RecordJson {
    const val SCHEMA = 1
    private val KNOWN = setOf("id", "species", "origin", "owner", "look", "pers", "created", "nick", "seen",
        "alive", "death", "gen", "home", "recoverAt", "stats", "extras", "schema")

    fun encode(records: Collection<CreatureRecord>): String {
        val arr = JSONArray()
        for (r in records) arr.put(toJson(r))
        val root = JSONObject()
        root.put("schema", SCHEMA)
        root.put("savedAt", System.currentTimeMillis())
        root.put("records", arr)
        return root.toString()
    }

    /** 解析失败返回 null（调用方会改读备份文件） */
    fun decode(text: String): List<CreatureRecord>? = try {
        val root = Migrations.migrate(JSONObject(text))
        val arr = root.optJSONArray("records")
        val out = ArrayList<CreatureRecord>()
        if (arr != null) for (i in 0 until arr.length()) fromJson(arr.getJSONObject(i))?.let { out.add(it) }
        out
    } catch (e: Exception) { null }

    fun encodeOne(r: CreatureRecord): String = toJson(r).toString()
    fun decodeOne(text: String): CreatureRecord? = try { fromJson(JSONObject(text)) } catch (e: Exception) { null }

    private fun toJson(r: CreatureRecord): JSONObject {
        val o = JSONObject()
        o.put("id", r.id); o.put("species", r.speciesId); o.put("origin", r.origin.name)
        r.ownerId?.let { o.put("owner", it) }
        o.put("look", r.lookSeed)
        o.put("pers", JSONArray().put(r.personality.aggression.toDouble())
            .put(r.personality.boldness.toDouble()).put(r.personality.appetite.toDouble()))
        o.put("created", r.createdAt); o.put("seen", r.lastSeenAt)
        r.nickname?.let { o.put("nick", it) }
        o.put("alive", r.alive); o.put("death", r.deathPolicy.name); o.put("gen", r.generation)
        r.remoteHome?.let { o.put("home", it) }
        o.put("recoverAt", r.recoverAt)
        val s = r.stats
        val st = JSONObject()
        st.put("power", s.power.toDouble()); st.put("maxHealth", s.maxHealth.toDouble()); st.put("health", s.health.toDouble())
        st.put("fullness", s.fullness.toDouble()); st.put("size", s.sizeScale.toDouble())
        st.put("age", s.ageSec.toDouble()); st.put("exp", s.exp.toDouble())
        st.put("wins", s.wins); st.put("losses", s.losses); st.put("kills", s.kills); st.put("escapes", s.escapes)
        o.put("stats", st)
        val ex = JSONObject()
        for ((k, v) in r.extras) {
            if (k.startsWith("_u.")) {                                          // 不认识的字段：原样写回
                val key = k.substring(3)
                try { o.put(key, JSONTokener(v).nextValue()) } catch (e: Exception) { o.put(key, v) }
            } else ex.put(k, v)
        }
        if (ex.length() > 0) o.put("extras", ex)
        return o
    }

    private fun fromJson(o: JSONObject): CreatureRecord? {
        val id = o.optString("id", "")
        val sp = o.optString("species", "")
        if (id.isEmpty() || sp.isEmpty()) return null
        val origin = try { Origin.valueOf(o.optString("origin", "WILD")) } catch (e: Exception) { Origin.WILD }
        val pa = o.optJSONArray("pers")
        val pers = Personality(
            (pa?.optDouble(0, 0.5) ?: 0.5).toFloat(), (pa?.optDouble(1, 0.5) ?: 0.5).toFloat(), (pa?.optDouble(2, 0.5) ?: 0.5).toFloat())
        val r = CreatureRecord(id, sp, origin, if (o.has("owner")) o.optString("owner") else null,
            o.optLong("look", 0L), pers, o.optLong("created", System.currentTimeMillis()))
        r.lastSeenAt = o.optLong("seen", r.createdAt)
        if (o.has("nick")) r.nickname = NameRules.sanitize(o.optString("nick"))
        r.alive = o.optBoolean("alive", true)
        r.deathPolicy = try { DeathPolicy.valueOf(o.optString("death", "RESPAWN")) } catch (e: Exception) { DeathPolicy.RESPAWN }
        r.generation = o.optInt("gen", 0)
        if (o.has("home")) r.remoteHome = o.optString("home")
        r.recoverAt = o.optLong("recoverAt", 0L)
        r.schemaVersion = RecordJson.SCHEMA
        o.optJSONObject("stats")?.let { st ->
            val s = r.stats
            s.power = st.optDouble("power", s.power.toDouble()).toFloat()
            s.maxHealth = st.optDouble("maxHealth", s.maxHealth.toDouble()).toFloat()
            s.health = st.optDouble("health", s.health.toDouble()).toFloat()
            s.fullness = st.optDouble("fullness", s.fullness.toDouble()).toFloat()
            s.sizeScale = st.optDouble("size", s.sizeScale.toDouble()).toFloat()
            s.ageSec = st.optDouble("age", 0.0).toFloat()
            s.exp = st.optDouble("exp", 0.0).toFloat()
            s.wins = st.optInt("wins", 0); s.losses = st.optInt("losses", 0)
            s.kills = st.optInt("kills", 0); s.escapes = st.optInt("escapes", 0)
        }
        o.optJSONObject("extras")?.let { ex ->
            val it = ex.keys()
            while (it.hasNext()) { val k = it.next(); r.extras[k] = ex.optString(k) }
        }
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k !in KNOWN) r.extras["_u.$k"] = o.get(k).toString()
        }
        return r
    }
}

/** 存档格式升级：以后改格式时在这里加一级，旧存档读取时会自动逐级升上来 */
object Migrations {
    fun migrate(root: JSONObject): JSONObject {
        var v = root.optInt("schema", 1)
        // if (v < 2) { ...把 1 版的字段改成 2 版的样子...; root.put("schema", 2); v = 2 }
        if (v < 1) v = 1
        return root
    }
}

/**
 * 本地文件存储。
 *   · 原子写入：先写临时文件并同步到磁盘，再替换正式文件，写到一半断电也不会把存档写坏
 *   · 自动备份：替换前把上一份存档留作 .bak，正式文件读不出来时自动改读备份
 *   · 在后台线程写，不卡界面
 */
class LocalRecordStore(context: Context, name: String = "creatures") : RecordStore {
    private val dir = context.applicationContext.filesDir
    private val main = File(dir, "$name.json")
    private val bak = File(dir, "$name.bak.json")
    private val tmp = File(dir, "$name.tmp")
    private val io = Executors.newSingleThreadExecutor()

    override fun load(): List<CreatureRecord> {
        for (f in listOf(main, bak)) {
            if (!f.exists()) continue
            val text = try { f.readText(Charsets.UTF_8) } catch (e: Exception) { continue }
            RecordJson.decode(text)?.let { return it }
        }
        return emptyList()
    }

    /** 在调用线程里生成 JSON 快照（保证数据一致），再交给后台线程写文件 */
    override fun save(records: Collection<CreatureRecord>) {
        val text = RecordJson.encode(records)
        io.execute { write(text) }
    }

    /** 同步保存：应用退到后台前调用，确保写完 */
    fun saveNow(records: Collection<CreatureRecord>) { write(RecordJson.encode(records)) }

    @Synchronized
    private fun write(text: String) {
        try {
            FileOutputStream(tmp).use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            if (main.exists()) { bak.delete(); main.renameTo(bak) }
            if (!tmp.renameTo(main)) { tmp.copyTo(main, overwrite = true); tmp.delete() }
        } catch (e: Exception) {
            // 写失败不影响游戏，下次变化时会再试
        }
    }
}

/**
 * 把 RecordBook 和存储连起来：启动时读入所有档案；之后任何新增、变化、删除都会延迟合并保存，
 * 短时间内连续变化（比如一场混战）只会写一次。
 */
class RecordPersistence(
    private val book: RecordBook,
    private val store: RecordStore,
    private val delayMs: Long = 2000L
) : RecordListener {
    private val handler = Handler(Looper.getMainLooper())
    private var scheduled = false
    private var started = false
    private fun persistable() = book.all().filter { it.origin != Origin.REMOTE }      // 来访的远程个体不存本地
    private val task = Runnable { scheduled = false; store.save(persistable()) }

    fun start() {
        if (started) return
        started = true
        FoodWeb.ensureLoaded()                                // 先把所有物种登记好，读入的档案才能校验范围
        for (r in store.load()) book.add(r)
        book.addListener(this)
    }

    /** 立即保存。应用退到后台（onPause / onStop）时调用 */
    fun flush() {
        handler.removeCallbacks(task); scheduled = false
        if (store is LocalRecordStore) store.saveNow(persistable()) else store.save(persistable())
    }

    fun stop() { flush(); book.removeListener(this); started = false }

    private fun schedule() {
        if (!scheduled) { scheduled = true; handler.postDelayed(task, delayMs) }
    }

    override fun onAdded(r: CreatureRecord) = schedule()
    override fun onChanged(r: CreatureRecord) = schedule()
    override fun onRemoved(r: CreatureRecord) = schedule()
}

/* ═════════════ 使用 ═════════════

val book = RecordBook()
val persistence = RecordPersistence(book, LocalRecordStore(context))
persistence.start()                       // 读入本地档案，之后自动保存

// 领养（用户只能选物种）
val r = book.adopt(FoodWeb.CENTIPEDE, ownerId = "user-123")

// 修改属性后通知一下，会校验范围并在 2 秒内合并保存
r?.stats?.power = r.stats.power + 0.5f
r?.let { book.markChanged(it) }

// 应用退到后台时
persistence.flush()

// 换存储后端：写一个实现 RecordStore 的类（云端、数据库……），传给 RecordPersistence 即可

══════════════════════════════════════════ */
