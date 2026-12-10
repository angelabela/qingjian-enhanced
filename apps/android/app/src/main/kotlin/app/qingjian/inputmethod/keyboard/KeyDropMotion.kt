package app.qingjian.inputmethod.keyboard

import kotlin.math.abs
import kotlin.math.min

/** Independent per-key gravity impulse. It never writes to JellyKeyMotion's springs. */
internal class KeyDropMotion {
    internal class Spring(
        var value: Float,
        var target: Float,
        var stiffness: Float = 520f,
        var damping: Float = 15f,
    ) {
        var velocity = 0f
        fun step(dt: Float) {
            var left = dt
            while (left > 0f) {
                val h = min(left, 1f / 240f)
                velocity += (-stiffness * (value - target) - damping * velocity) * h
                value += velocity * h
                left -= h
            }
        }
        val settled: Boolean get() = abs(value - target) < 0.01f && abs(velocity) < 0.05f
    }

    val dy = Spring(0f, 0f)
    val scale = Spring(1f, 1f)
    var fireAt = -1f
    var power = 0f

    fun update(dt: Float, now: Float): Boolean {
        if (fireAt >= 0f && now >= fireAt) {
            dy.velocity += power * 620f
            scale.velocity -= power * 1.6f
            fireAt = -1f
        }
        dy.step(dt)
        scale.step(dt)
        return fireAt >= 0f || !dy.settled || !scale.settled
    }

    companion object {
        const val RIPPLE_SPEED_DP_PER_SEC = 900f
        const val MAX_RANGE_DP = 260f
    }
}
