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

    /** 仅在新布局帧通过上层校验后调用；x 是候选绘制矩形中心点。 */
    fun update(targets: List<Target>, now: Long = android.os.SystemClock.uptimeMillis(), fusion: Boolean = false) {
        val interval = if (lastUpdateAt == 0L) Long.MAX_VALUE else now - lastUpdateAt
        if (interval >= 0L && interval < 80L) staggerDisabledUntil = now + 240L
        val useStagger = now >= staggerDisabledUntil
        lastUpdateAt = now

        val seen = HashMap<String, Int>()
        val next = LinkedHashMap<String, Cell>()
        targets.forEachIndexed { index, target ->
            val occurrence = seen.getOrDefault(target.text, 0)
            seen[target.text] = occurrence + 1
            val key = "${target.text}\u0000$occurrence"
            val cell = active.remove(key) ?: leaving.firstOrNull { it.key == key }?.also {
                leaving.remove(it)
                it.exiting = false
            } ?: newCell(key, target.text, target.centerX, now, target.payload, fusion)
            cell.payload = target.payload
            cell.targetX = target.centerX
            cell.targetY = 0f
            cell.targetAlpha = 1f
            cell.targetScale = 1f
            cell.exiting = false
            cell.delayUntil = if (cell.alpha.value < 0.999f && useStagger) now + index * 22L else now
            next[key] = cell
        }

        active.values.forEach { cell ->
            cell.exiting = true
            cell.targetY = if (fusion) 0f else -8f * density
            cell.targetAlpha = 0f
            cell.targetScale = if (fusion) 0.98f else 0.95f
            cell.delayUntil = now
            leaving.add(cell)
        }
        active.clear()
        active.putAll(next)
        while (leaving.size > MAX_EXITING) leaving.removeAt(0)
    }

    private fun newCell(
        key: String, text: String, centerX: Float, now: Long, payload: Any?, fusion: Boolean,
    ) = Cell(
        key, text,
        Spring(centerX, 380f, 24f),
        Spring(if (fusion) 0f else 10f * density, 420f, 26f),
        Spring(0f, 380f, 2f * sqrt(380f)),
        Spring(if (fusion) 1.08f else 0.9f, 420f, 2f * sqrt(420f)),
        centerX, 0f, 1f, 1f, now, payload = payload,
    )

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

    fun exitingTransforms(): List<Transform> = leaving.map {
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
    }

    private companion object { const val MAX_EXITING = 12 }
}
