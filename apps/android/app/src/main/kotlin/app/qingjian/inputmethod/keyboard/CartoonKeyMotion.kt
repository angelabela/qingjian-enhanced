package app.qingjian.inputmethod.keyboard

import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.min

/** Retargetable damped spring; velocity is retained when a press is interrupted. */
internal class CartoonSpring(
    var value: Float = 0f,
    var target: Float = 0f,
    var stiffness: Float = 700f,
    var damping: Float = 34f,
) {
    var velocity = 0f

    fun tune(k: Float, c: Float) {
        stiffness = k
        damping = c
    }

    fun step(dt: Float) {
        var left = dt
        while (left > 0f) {
            val h = min(left, 1f / 240f)
            velocity += (-stiffness * (value - target) - damping * velocity) * h
            value += velocity * h
            left -= h
        }
    }

    val settled: Boolean
        get() = abs(value - target) < 0.002f && abs(velocity) < 0.02f
}

/** Spring squash/stretch and slight rotation for a pressed key. No character artwork is used. */
internal class CartoonKeyMotion {
    val sx = CartoonSpring(1f, 1f)
    val sy = CartoonSpring(1f, 1f)
    val press = CartoonSpring(0f, 0f)
    val rot = CartoonSpring(0f, 0f)

    fun down(bounds: RectF, x: Float) {
        sx.tune(900f, 38f)
        sy.tune(900f, 38f)
        press.tune(900f, 40f)
        rot.tune(600f, 30f)
        sx.target = 1.08f
        sy.target = 0.84f
        press.target = 1f
        rot.target = ((x - bounds.centerX()) / (bounds.width() / 2f).coerceAtLeast(1f))
            .coerceIn(-1f, 1f) * 4f
    }

    fun up() {
        sx.tune(380f, 11f)
        sy.tune(380f, 11f)
        press.tune(450f, 16f)
        rot.tune(380f, 12f)
        sx.target = 1f
        sy.target = 1f
        press.target = 0f
        rot.target = 0f
        sy.velocity += 5f
        sx.velocity -= 3f
    }

    fun update(dt: Float): Boolean {
        sx.step(dt)
        sy.step(dt)
        press.step(dt)
        rot.step(dt)
        return !(sx.settled && sy.settled && press.settled && rot.settled)
    }
}
