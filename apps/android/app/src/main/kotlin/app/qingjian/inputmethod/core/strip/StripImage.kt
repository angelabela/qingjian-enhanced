package app.qingjian.inputmethod.core.strip

import android.graphics.RectF
import app.qingjian.inputmethod.core.Native
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/** Rust layout snapshot: geometry and hit regions only; glyphs are drawn by Android Canvas. */
class StripImage(
    val frameId: Long, val width: Int, val height: Int, val candidatesTop: Int,
    val background: Int, val candidateIndices: List<Int>, val candidateTexts: List<String>, val preedit: String, val hits: List<StripHit>, val wordRects: Map<Int, RectF>, val emoji: Set<Int>,
    val preeditEdges: List<Float>, val preeditTop: Float, val preeditBottom: Float,
) {
    // Serialize once per immutable frame; touch moves only cross JNI with scalar coordinates.
    private val preeditEdgesJson: String = JSONArray().apply {
        preeditEdges.forEach { put(it.toDouble()) }
    }.toString()

    fun caretAt(x: Float, y: Float): Int {
        // 英文记忆候选可能没有拼音预编辑文本，但布局帧仍残留上一帧的光标边界。
        // 必须先按当前帧文本判断，避免首个候选被误判成光标点击并吞掉第一次选择。
        if (preedit.isEmpty() || preeditEdges.size < 2) return -1
        val native = runCatching {
            Native.preeditCaretAt(preeditEdgesJson, x, y, preeditTop, preeditBottom, candidatesTop.toFloat())
        }.getOrNull()
        if (native != null) return native
        if (y >= maxOf(preeditBottom, candidatesTop.toFloat())) return -1
        return preeditEdges.indices.minBy { abs(preeditEdges[it] - x) }
    }
    fun caretNear(x: Float): Int =
        if (preedit.isEmpty() || preeditEdges.size < 2) -1
        else preeditEdges.indices.minBy { abs(preeditEdges[it] - x) }
    // 命中矩形在帧解析时序列化并缓存，避免每次触摸重新组装 JSON。
    private val primaryHitRectsJson: String = JSONArray().apply {
        hits.asSequence().filter { it.sense == null && it.candidate in candidateIndices }.forEach {
            put(JSONArray().put(it.candidate).put(it.rect.left.toDouble()).put(it.rect.right.toDouble()))
        }
    }.toString()

    // candidate_indices 是本帧真正参与 Rust 主布局的候选白名单。
    // 忽略额外/过期 hit，防止隐藏候选的残留矩形拦截相邻候选点击。
    fun candidateAt(x: Float): Int {
        val native = runCatching { Native.candidateHitTest(primaryHitRectsJson, x) }.getOrNull()
        if (native != null && native != -2) return native
        return hits.firstOrNull {
            it.sense == null && it.candidate in candidateIndices && x >= it.rect.left && x < it.rect.right
        }?.candidate ?: -1
    }
    fun wordRect(index: Int): RectF? {
        if (index !in candidateIndices) return null
        // RectF is mutable: never expose the frame's shared geometry to callers.
        // CandidateStrip adjusts vertical alignment and text-fit bounds on its copy;
        // mutating the shared map made repeated draws progressively move the selection target.
        return wordRects[index]?.let(::RectF)
    }
    companion object {
        fun parse(meta: JSONObject): StripImage {
            val hits = meta.getJSONArray("hits")
            val candidateIndicesJson = meta.getJSONArray("candidate_indices")
            val emoji = meta.getJSONArray("emoji")
            val wordRectsJson = meta.getJSONArray("word_rects")
            val candidateTextsJson = meta.getJSONArray("candidate_texts")
            val edges = meta.optJSONArray("preedit_edges") ?: JSONArray()
            val width = meta.getInt("width")
            val height = meta.getInt("height")
            require(width > 0 && height > 0) { "Invalid strip layout size: ${width}x${height}" }
            val candidateIndices = List(candidateIndicesJson.length()) { candidateIndicesJson.getInt(it) }
            val candidateTexts = List(candidateTextsJson.length()) { candidateTextsJson.getString(it) }
            val candidatesTop = meta.getInt("candidates_top")
            require(candidatesTop in 0..height) { "Candidate row starts outside strip height" }
            require(candidateIndices.distinct().size == candidateIndices.size &&
                candidateIndices.all { it in candidateTexts.indices }) {
                "Invalid candidate index list"
            }
            val parsedHits = List(hits.length()) { i ->
                val h = hits.getJSONObject(i)
                val x = h.getDouble("x").toFloat()
                val y = h.getDouble("y").toFloat()
                val w = h.getDouble("width").toFloat()
                val ht = h.getDouble("height").toFloat()
                require(x.isFinite() && y.isFinite() && w.isFinite() && ht.isFinite() &&
                    w > 0f && ht > 0f && x >= 0f && y >= 0f &&
                    x + w <= width + 1f && y + ht <= height + 1f) {
                    "Invalid strip hit rectangle at index $i"
                }
                StripHit(h.getInt("candidate"), if (h.isNull("sense")) null else h.getInt("sense"), RectF(x, y, x + w, y + ht))
            }
            require(parsedHits.all { it.candidate in candidateIndices }) {
                "Hit rectangle references candidate outside layout"
            }
            require(candidateIndices.all { index -> parsedHits.any { it.candidate == index && it.sense == null } }) {
                "Missing primary hit rectangle for candidate"
            }
            val wordRects = buildMap {
                repeat(wordRectsJson.length()) { i ->
                    val rect = wordRectsJson.getJSONObject(i)
                    val candidate = rect.getInt("candidate")
                    val x = rect.getDouble("x").toFloat()
                    val y = rect.getDouble("y").toFloat()
                    val w = rect.getDouble("width").toFloat()
                    val h = rect.getDouble("height").toFloat()
                    require(candidate in candidateIndices && !containsKey(candidate) &&
                        x.isFinite() && y.isFinite() && w.isFinite() && h.isFinite() &&
                        x >= 0f && y >= 0f && w > 0f && h > 0f &&
                        x + w <= width + 1f && y + h <= height + 1f) {
                        "Invalid strip word rectangle at index $i"
                    }
                    put(candidate, RectF(x, y, x + w, y + h))
                }
            }
            require(wordRects.keys == candidateIndices.toSet()) { "Word rectangles do not match candidate indices" }
            wordRects.forEach { (candidate, rect) ->
                val primary = parsedHits.firstOrNull { it.candidate == candidate && it.sense == null }
                    ?: error("Word rectangle has no primary hit rectangle")
                val firstSenseTop = parsedHits.asSequence()
                    .filter { it.candidate == candidate && it.sense != null }
                    .minOfOrNull { it.rect.top } ?: primary.rect.bottom
                val expectedBottom = minOf(primary.rect.bottom, firstSenseTop)
                require(kotlin.math.abs(rect.left - primary.rect.left) <= 0.01f &&
                    kotlin.math.abs(rect.top - primary.rect.top) <= 0.01f &&
                    kotlin.math.abs(rect.right - primary.rect.right) <= 0.01f &&
                    kotlin.math.abs(rect.bottom - expectedBottom) <= 0.01f) {
                    "Word rectangle does not match hit geometry for candidate $candidate"
                }
            }
            val emojiIndices = List(emoji.length()) { emoji.getInt(it) }
            require(emojiIndices.all { it in candidateTexts.indices }) { "Emoji index exceeds candidate text snapshot" }
            val preeditEdges = List(edges.length()) { edges.getDouble(it).toFloat() }
            require(preeditEdges.all { it.isFinite() && it >= 0f && it <= width + 1f } &&
                preeditEdges.zipWithNext().all { (left, right) -> right >= left }) {
                "Invalid or unordered preedit edges"
            }
            val preeditTop = meta.optDouble("preedit_top").toFloat()
            val preeditBottom = meta.optDouble("preedit_bottom").toFloat()
            require(preeditTop.isFinite() && preeditBottom.isFinite() &&
                preeditTop >= 0f && preeditBottom >= preeditTop && preeditBottom <= height + 1f) {
                "Invalid preedit bounds"
            }
            return StripImage(
                frameId = meta.getLong("frame_id"), width = width, height = height,
                candidatesTop = candidatesTop, background = meta.getLong("background").toInt(),
                candidateIndices = candidateIndices,
                candidateTexts = candidateTexts,
                preedit = meta.getString("preedit"),
                hits = parsedHits,
                wordRects = wordRects,
                emoji = emojiIndices.toSet(),
                preeditEdges = preeditEdges,
                preeditTop = preeditTop,
                preeditBottom = preeditBottom,
            )
        }
    }
}
