package app.qingjian.inputmethod.core.store

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.LruCache
import java.io.IOException
import java.util.Locale

/**
 * 本地连续联想 n-gram 存储。
 *
 * ctx 是光标前最多两个字符单元的键：双字符键用 U+0001 连接；
 * 单字符键用于二元回退，空键用于热门词兜底。个人学习记录与内置短语种子共用表，
 * 个人增量会直接叠加到同一上下文，查询只在后台线程执行。
 */
class NgramStore(
    context: Context,
    name: String = "ngram.db",
) : SQLiteOpenHelper(context.applicationContext, name, null, 1) {

    private val appContext = context.applicationContext

    private data class Row(val next: String, val count: Int, val personal: Boolean)

    private val cache = LruCache<String, List<Row>>(384)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE ngram(" +
                "ctx TEXT NOT NULL, next TEXT NOT NULL, cnt INTEGER NOT NULL, ts INTEGER NOT NULL, " +
                "PRIMARY KEY(ctx,next)) WITHOUT ROWID"
        )
        db.execSQL("CREATE INDEX idx_ngram_ctx_count ON ngram(ctx,cnt DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** 返回按上下文加权合并后的下一词；只在后台线程调用。 */
    fun next(before: String, limit: Int = 8): List<String> {
        if (limit <= 0) return emptyList()
        val keys = contextKeys(before)
        val weights = doubleArrayOf(1.0, 0.34, 0.08)
        val scores = HashMap<String, Double>(48)
        keys.forEachIndexed { index, key ->
            val rows = rowsFor(key)
            if (rows.isEmpty()) return@forEachIndexed
            val effectiveCounts = rows.map { row ->
                row.count.toDouble() * if (row.personal) PERSONAL_WEIGHT else 1.0
            }
            val total = effectiveCounts.sum().coerceAtLeast(1.0)
            // 缺少更长上下文时向后回退，不能把空上下文热门词误当成最高优先级。
            val weightIndex = (weights.size - keys.size + index).coerceIn(0, weights.lastIndex)
            val weight = weights[weightIndex]
            rows.forEachIndexed { rowIndex, row ->
                scores[row.next] = (scores[row.next] ?: 0.0) + weight * effectiveCounts[rowIndex] / total
            }
        }
        return scores.entries
            .sortedByDescending { it.value }
            .asSequence()
            .map { it.key }
            .filter(String::isNotBlank)
            .take(limit)
            .toList()
    }

    private fun rowsFor(ctx: String): List<Row> {
        cache.get(ctx)?.let { return it }
        val rows = ArrayList<Row>(16)
        readableDatabase.rawQuery(
            "SELECT next,cnt,ts FROM ngram WHERE ctx=? " +
                "ORDER BY CASE WHEN ts>0 THEN 1 ELSE 0 END DESC,cnt DESC LIMIT 16",
            arrayOf(ctx),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                rows += Row(cursor.getString(0), cursor.getInt(1), cursor.getLong(2) > 0L)
            }
        }
        cache.put(ctx, rows)
        return rows
    }

    /** 只学习用户主动确认的短词/短语；大段粘贴、空白、纯标点不进入个人词频。 */
    fun learn(before: String, committed: String, weight: Int = 3) {
        val next = normalize(committed.trim())
        if (next.isEmpty() || next.length > 12 ||
            next.any(Char::isWhitespace) ||
            next.none { Character.isLetterOrDigit(it) || Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
        ) return

        val now = System.currentTimeMillis()
        val db = writableDatabase
        db.beginTransaction()
        try {
            contextKeys(before).forEach { ctx ->
                bump(db, ctx, next, weight.coerceAtLeast(1), now)
                cache.remove(ctx)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun bump(db: SQLiteDatabase, ctx: String, next: String, weight: Int, now: Long) {
        db.compileStatement(
            "UPDATE ngram SET cnt=MIN(cnt+?,2147483647),ts=? WHERE ctx=? AND next=?"
        ).use { statement ->
            statement.bindLong(1, weight.toLong())
            statement.bindLong(2, now)
            statement.bindString(3, ctx)
            statement.bindString(4, next)
            if (statement.executeUpdateDelete() > 0) return
        }
        db.compileStatement(
            "INSERT OR IGNORE INTO ngram(ctx,next,cnt,ts) VALUES(?,?,?,?)"
        ).use { statement ->
            statement.bindString(1, ctx)
            statement.bindString(2, next)
            statement.bindLong(3, weight.toLong())
            statement.bindLong(4, now)
            statement.executeInsert()
        }
    }

    fun isEmpty(): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM ngram LIMIT 1", null).use { !it.moveToFirst() }

    /** 每行 ctx<TAB>next<TAB>count；首次安装导入内置语料。 */
    fun loadSeedIfEmpty(assetName: String = "ngram_seed.tsv") {
        if (!isEmpty()) return
        try {
            appContext.assets.open(assetName).bufferedReader(Charsets.UTF_8).use { reader ->
                val db = writableDatabase
                val statement = db.compileStatement(
                    "INSERT OR REPLACE INTO ngram(ctx,next,cnt,ts) VALUES(?,?,?,0)"
                )
                db.beginTransaction()
                try {
                    reader.lineSequence().forEach { line ->
                        val first = line.indexOf('\t')
                        val second = if (first >= 0) line.indexOf('\t', first + 1) else -1
                        if (first < 0 || second < 0) return@forEach
                        val ctx = line.substring(0, first)
                        val next = line.substring(first + 1, second)
                        val count = line.substring(second + 1).toLongOrNull() ?: return@forEach
                        if (next.isBlank() || count <= 0) return@forEach
                        statement.bindString(1, ctx)
                        statement.bindString(2, next)
                        statement.bindLong(3, count.coerceAtMost(Int.MAX_VALUE.toLong()))
                        statement.executeInsert()
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                    statement.close()
                }
            }
        } catch (_: IOException) {
            // 没有种子文件时仍可用个人学习记录工作。
        }
        cache.evictAll()
    }

    /** 清理长期未使用且仅出现一次的个人记录，不触碰内置种子。 */
    fun prune() {
        val cutoff = System.currentTimeMillis() - 90L * 24 * 60 * 60 * 1000
        writableDatabase.execSQL(
            "DELETE FROM ngram WHERE ts>0 AND cnt<=1 AND ts<?",
            arrayOf(cutoff),
        )
        cache.evictAll()
    }

    fun clearLearned() {
        writableDatabase.execSQL("DELETE FROM ngram WHERE ts>0")
        cache.evictAll()
    }

    private fun normalize(value: String): String =
        if (value.all { it.code < 128 }) value.lowercase(Locale.ROOT) else value

    companion object {
        private const val PERSONAL_WEIGHT = 1_000_000.0
        private const val SEP = '\u0001'
        private const val STOP = "。！？.!?；;\n"

        /** 最近的单元在前；连续英文/数字作为一个单元，中文字符逐字作为单元。 */
        fun tailUnits(text: String, maxUnits: Int = 2): List<String> {
            val units = ArrayList<String>(maxUnits)
            var end = text.length
            while (end > 0 && units.size < maxUnits) {
                val codePoint = text.codePointBefore(end)
                val start = end - Character.charCount(codePoint)
                val value = String(Character.toChars(codePoint))
                when {
                    value.length == 1 && value[0] in STOP -> break
                    Character.isWhitespace(codePoint) -> end = start
                    codePoint < 128 && (Character.isLetterOrDigit(codePoint) || codePoint == '\''.code) -> {
                        var cursor = start
                        while (cursor > 0) {
                            val previous = text.codePointBefore(cursor)
                            if (previous >= 128 || !(Character.isLetterOrDigit(previous) || previous == '\''.code)) break
                            cursor -= Character.charCount(previous)
                        }
                        units += text.substring(cursor, end).lowercase(Locale.ROOT)
                        end = cursor
                    }
                    else -> {
                        units += value
                        end = start
                    }
                }
            }
            return units
        }

        /** 最长双字符上下文、单字符上下文、热门词兜底。 */
        fun contextKeys(before: String): List<String> {
            val units = tailUnits(before.takeLast(32), 2)
            return buildList(3) {
                if (units.size >= 2) add(units[1] + SEP + units[0])
                if (units.isNotEmpty()) add(units[0])
                add("")
            }
        }
    }
}
