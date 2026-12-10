package app.qingjian.inputmethod.keyboard

import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.min

/** Four independently sprung corners plus a whole-key press spring. All frame data is reused. */
internal class JellyKeyMotion(private val phaseOffset: Float) {
    internal class Spring(
        var value: Float = 0f,
        var target: Float = 0f,
        var stiffness: Float = 420f,
        var damping: Float = 14f,
    ) {
        var velocity = 0f
        fun tune(k: Float, c: Float) { stiffness = k; damping = c }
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

    private val px = Array(4) { Spring() }
    private val py = Array(4) { Spring() }
    private val press = Spring(0f, 0f, 800f, 40f)
    private val corners = FloatArray(8)
    val points = FloatArray(8)

    fun down(rect: RectF, x: Float, y: Float, dp: Float) {
        corners[0] = rect.left; corners[1] = rect.top
        corners[2] = rect.right; corners[3] = rect.top
        corners[4] = rect.right; corners[5] = rect.bottom
        corners[6] = rect.left; corners[7] = rect.bottom
        val cx = rect.centerX()
        val cy = rect.centerY()
        val diagonal = hypot(rect.width(), rect.height()).coerceAtLeast(1f)
        for (i in 0..3) {
            px[i].tune(700f, 30f)
            py[i].tune(700f, 30f)
            val dx = x - corners[i * 2]
            val dy = y - corners[i * 2 + 1]
            val distance = hypot(dx, dy).coerceAtLeast(1f)
            val near = 1f - (distance / diagonal).coerceIn(0f, 1f)
            px[i].target = (cx - corners[i * 2]) * 0.10f * near + dx / distance * 3f * dp * near
            py[i].target = (cy - corners[i * 2 + 1]) * 0.14f * near + dy / distance * 3f * dp * near
        }
        press.target = 1f
    }

    fun up() {
        for (i in 0..3) {
            px[i].tune(300f, 7f)
            py[i].tune(300f, 7f)
            val sign = if (i % 2 == 0) 1f else -1f
            px[i].velocity += sign * 90f
            py[i].velocity -= 160f
            px[i].target = 0f
            py[i].target = 0f
        }
        press.target = 0f
    }

    fun update(dt: Float): Boolean {
        var moving = false
        for (i in 0..3) {
            px[i].step(dt); py[i].step(dt)
            if (!px[i].settled || !py[i].settled) moving = true
        }
        press.step(dt)
        if (!press.settled) moving = true
        return moving
    }

    fun writePoints(rect: RectF) {
        points[0] = rect.left + px[0].value; points[1] = rect.top + py[0].value
        points[2] = rect.right + px[1].value; points[3] = rect.top + py[1].value
        points[4] = rect.right + px[2].value; points[5] = rect.bottom + py[2].value
        points[6] = rect.left + px[3].value; points[7] = rect.bottom + py[3].value
    }

    fun breath(timeSec: Float): Float {
        val wave = sin(timeSec * 1.6f + phaseOffset)
        return 1f + 0.012f * wave * (1f - press.value.coerceIn(0f, 1f))
    }

    val pressValue: Float get() = press.value
    val settled: Boolean get() = press.settled &&
        px.indices.all { px[it].settled && py[it].settled }
}
