package app.qingjian.inputmethod.candidates

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 候选文字弹簧动画的纯状态层。
 * 只管理视觉状态，不接触 Canvas、候选布局快照或触摸命中矩形。
 * 调用方继续使用原始布局矩形处理点击；动画状态只用于绘制变换。
 * 相同文字按出现顺序复用单元；离场文字由调用方继续绘制。
 */
internal class CandidateAnimator(private val density: Float) {
    internal data class Target(val text: String, val centerX: Float, val payload: Any? = null)
    internal data class Transform(
        val centerX: Float, val offsetY: Float, val alpha: Float,
        val scale: Float, val exiting: Boolean, val payload: Any?,
    )

    private class Spring(var value: Float, private val stiffness: Float, private val damping: Float) {
        var velocity: Float = 0f
        fun step(target: Float, dt: Float) {
            val acceleration = stiffness * (target - value) - damping * velocity
            velocity += acceleration * dt
            value += velocity * dt
        }
        fun settled(target: Float): Boolean = abs(value - target) < 0.015f && abs(velocity) < 0.08f
    }

    private data class Cell(
        val key: String, val text: String,
        val x: Spring, val y: Spring, val alpha: Spring, val scale: Spring,
        var targetX: Float, var targetY: Float, var targetAlpha: Float, var targetScale: Float,
        var delayUntil: Long, var exiting: Boolean = false, var payload: Any? = null,
    )

    private val active = LinkedHashMap<String, Cell>()
    private val leaving = ArrayList<Cell>()
    private var lastUpdateAt = 0L
    private var lastStepAt = 0L
    private var staggerDisabledUntil = 0L
    private var pickedKey: String? = null

    /** 记录刚被点选的候选；它若在下一组候选中消失，会以更明显的上浮放大方式离场。 */
    fun markPicked(text: String, occurrence: Int = 0) {
        pickedKey = text + "\u0000" + occurrence.coerceAtLeast(0)
    }

    /**
     * 候选数据已更新、但新布局帧尚未到达时，先把旧候选转为可绘制残影。
     * 不更新时间戳，避免这次“等待布局”的中间步骤误判为快速输入并吞掉新词错开。
     */
    fun prepareForCandidateChange(
        nextTexts: List<String>,
        now: Long = android.os.SystemClock.uptimeMillis(),
        fusion: Boolean = false,
    ) {
        val occurrences = HashMap<String, Int>()
        val nextKeys = nextTexts.mapTo(HashSet()) { text ->
            val occurrence = occurrences.getOrDefault(text, 0)
            occurrences[text] = occurrence + 1
            text + "\u0000" + occurrence
        }
        fun keepOrExit(cell: Cell) {
            if (cell.key in nextKeys) {
                // 共有词在等待新布局期间保持可见；收到新坐标后只做位置弹簧，不重新入场。
                cell.exiting = false
                cell.targetY = 0f
                cell.targetAlpha = 1f
                cell.targetScale = 1f
                cell.delayUntil = now
            } else if (!cell.exiting) {
                val picked = cell.key == pickedKey
                cell.exiting = true
                cell.targetY = if (fusion) 0f else if (picked) -10f * density else 4f * density
                cell.targetAlpha = 0f
                cell.targetScale = if (picked) 1.16f else if (fusion) 0.98f else 0.95f
                cell.delayUntil = now
            }
        }
        active.values.forEach { cell ->
            keepOrExit(cell)
            leaving.add(cell)
        }
        active.clear()
        leaving.forEach(::keepOrExit)
        while (leaving.size > MAX_EXITING) leaving.removeAt(0)
    }

    /** 仅在新布局帧通过上层校验后调用；x 是候选绘制矩形中心点。 */
    fun update(
        targets: List<Target>,
        now: Long = android.os.SystemClock.uptimeMillis(),
        fusion: Boolean = false,
        effect: Int = 6,
        animateNew: Boolean = true,
        forceStagger: Boolean = false,
        restartReused: Boolean = false,
    ) {
        val interval = if (lastUpdateAt == 0L) Long.MAX_VALUE else now - lastUpdateAt
        if (interval >= 0L && interval < 80L && !forceStagger) staggerDisabledUntil = now + 240L
        val useStagger = forceStagger || now >= staggerDisabledUntil
        lastUpdateAt = now

        val seen = HashMap<String, Int>()
        val next = LinkedHashMap<String, Cell>()
        var enterOrdinal = 0
        targets.forEach { target ->
            val occurrence = seen.getOrDefault(target.text, 0)
            seen[target.text] = occurrence + 1
            val key = target.text + "\u0000" + occurrence
            val reused = if (restartReused) {
                val previous = active.remove(key)
                    ?: leaving.firstOrNull { it.key == key && !it.exiting }
                if (previous != null) {
                    if (previous !in leaving) leaving.add(previous)
                    val picked = previous.key == pickedKey
                    previous.exiting = true
                    previous.targetY = if (fusion) 0f else if (picked) -10f * density else 4f * density
                    previous.targetAlpha = 0f
                    previous.targetScale = if (picked) 1.16f else if (fusion) 0.98f else 0.95f
                    previous.delayUntil = now
                }
                null
            } else {
                active.remove(key) ?: leaving.firstOrNull { it.key == key }?.also {
                    leaving.remove(it)
                    it.exiting = false
                }
            }
            val isNew = reused == null
            val cell = reused ?: newCell(key, target.text, target.centerX, now, target.payload, fusion, effect, animateNew)
            cell.payload = target.payload
            cell.targetX = target.centerX
            cell.targetY = 0f
            cell.targetAlpha = 1f
            cell.targetScale = 1f
            cell.exiting = false
            // 只有真正新增的词参与错开；旧词即使正在淡出后被复用，也不会重新排队入场。
            cell.delayUntil = if (isNew && animateNew && useStagger) {
                now + enterOrdinal * if (forceStagger) 42L else 24L
            } else now
            if (isNew && animateNew) enterOrdinal++
            next[key] = cell
        }

        leaving.forEach { cell ->
            if (!cell.exiting) {
                val picked = cell.key == pickedKey
                cell.exiting = true
                cell.targetY = if (fusion) 0f else if (picked) -10f * density else 4f * density
                cell.targetAlpha = 0f
                cell.targetScale = if (picked) 1.16f else if (fusion) 0.98f else 0.95f
                cell.delayUntil = now
            }
        }
        active.values.forEach { cell ->
            val picked = cell.key == pickedKey
            cell.exiting = true
            cell.targetY = if (fusion) 0f else if (picked) -10f * density else 4f * density
            cell.targetAlpha = 0f
            cell.targetScale = if (picked) 1.16f else if (fusion) 0.98f else 0.95f
            cell.delayUntil = now
            leaving.add(cell)
        }
        active.clear()
        active.putAll(next)
        pickedKey = null
        while (leaving.size > MAX_EXITING) leaving.removeAt(0)
    }

    private fun newCell(
        key: String,
        text: String,
        centerX: Float,
        now: Long,
        payload: Any?,
        fusion: Boolean,
        effect: Int,
        animate: Boolean,
    ): Cell {
        val startX = when (effect) {
            0 -> centerX + 9f * density
            3 -> centerX - 9f * density
            else -> centerX
        }
        val startY = when {
            fusion -> 0f
            effect == 1 -> -10f * density
            effect == 4 -> -4f * density
            effect == 6 -> 10f * density
            else -> 0f
        }
        val startScale = when {
            fusion -> 1.08f
            effect == 2 -> 0.78f
            effect == 4 -> 0.88f
            effect == 6 -> 0.9f
            else -> 1f
        }
        return Cell(
            key, text,
            Spring(if (animate) startX else centerX, 380f, 24f),
            Spring(if (animate) startY else 0f, 420f, 26f),
            Spring(if (animate) 0f else 1f, 380f, 2f * sqrt(380f)),
            Spring(if (animate) startScale else 1f, 420f, 2f * sqrt(420f)),
            centerX, 0f, 1f, 1f, now, payload = payload,
        )
    }

    /** 推进物理状态；返回 true 表示仍需下一帧重绘。 */
    fun advance(now: Long = android.os.SystemClock.uptimeMillis()): Boolean {
        if (lastStepAt == 0L) lastStepAt = now
        val elapsedMs = (now - lastStepAt).coerceAtLeast(0L).coerceAtMost(48L)
        lastStepAt = now
        var remaining = elapsedMs / 1000f
        while (remaining > 0f) {
            val dt = minOf(remaining, 1f / 240f)
            active.values.forEach { if (now >= it.delayUntil) stepCell(it, dt) }
            leaving.forEach { stepCell(it, dt) }
            remaining -= dt
        }
        leaving.removeAll {
            it.alpha.settled(0f) && it.y.settled(it.targetY) && it.scale.settled(it.targetScale)
        }
        return active.values.any { !settled(it) } || leaving.isNotEmpty()
    }

    private fun stepCell(cell: Cell, dt: Float) {
        cell.x.step(cell.targetX, dt)
        cell.y.step(cell.targetY, dt)
        cell.alpha.step(cell.targetAlpha, dt)
        cell.scale.step(cell.targetScale, dt)
        cell.alpha.value = cell.alpha.value.coerceIn(0f, 1f)
        cell.scale.value = cell.scale.value.coerceIn(0.5f, 1.15f)
    }

    private fun settled(cell: Cell) =
        cell.x.settled(cell.targetX) && cell.y.settled(cell.targetY) &&
            cell.alpha.settled(cell.targetAlpha) && cell.scale.settled(cell.targetScale)

    fun transform(text: String, occurrence: Int = 0): Transform? {
        val key = "${text}\u0000$occurrence"
        val cell = active[key] ?: leaving.firstOrNull { it.key == key } ?: return null
        return Transform(cell.x.value, cell.y.value, cell.alpha.value.coerceIn(0f, 1f),
            cell.scale.value.coerceIn(0.5f, 1.15f), cell.exiting, cell.payload)
    }

    fun exitingTransforms(): List<Transform> = leaving.filter { it.exiting }.map {
        Transform(it.x.value, it.y.value, it.alpha.value.coerceIn(0f, 1f),
            it.scale.value.coerceIn(0.5f, 1.15f), true, it.payload)
    }

    fun isRunning() = active.values.any { !settled(it) } || leaving.isNotEmpty()

    fun clear() {
        active.clear()
        leaving.clear()
        lastUpdateAt = 0L
        lastStepAt = 0L
        staggerDisabledUntil = 0L
        pickedKey = null
    }

    private companion object { const val MAX_EXITING = 12 }
}
