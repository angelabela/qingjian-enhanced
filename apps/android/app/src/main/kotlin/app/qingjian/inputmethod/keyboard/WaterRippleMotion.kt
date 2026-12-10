package app.qingjian.inputmethod.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Color
import app.qingjian.inputmethod.keyboard.layout.KeySlot
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/** A per-key damped spring kicked once when an expanding water front reaches the key. */
internal class RippleKeyState {
    internal class Spring(var value: Float, var target: Float, private val stiffness: Float = 480f, private val damping: Float = 13f) {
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
        val settled: Boolean get() = abs(value - target) < 0.002f && abs(velocity) < 0.02f
    }

    val dy = Spring(0f, 0f)
    val scale = Spring(1f, 1f)

    fun kick(power: Float) {
        dy.velocity += power * 420f
        scale.velocity -= power * 1.1f
    }

    fun update(dt: Float): Boolean {
        dy.step(dt)
        scale.step(dt)
        return !dy.settled || !scale.settled
    }
}

/** Expanding concentric rings plus one-shot key impulses; bounded to six overlapping touches. */
internal class RippleField(private val dp: Float) {
    private data class Ripple(val x: Float, val y: Float, val startedAt: Float, val power: Float, val hit: BooleanArray)

    private val speed = 520f * dp
    private val life = 1.1f
    private val maxRadius = 340f * dp
    private val ringGap = 0.09f
    private val ringCount = 3
    private val ripples = ArrayList<Ripple>(6)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
    }
    private val dropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

    fun spawn(x: Float, y: Float, now: Float, power: Float = 1f) {
        if (ripples.size >= 6) ripples.removeAt(0)
        ripples.add(Ripple(x, y, now, power.coerceIn(0.15f, 1.5f), BooleanArray(64)))
    }

    fun update(now: Float, keys: List<KeySlot>, states: java.util.IdentityHashMap<KeySlot, RippleKeyState>): Boolean {
        val iterator = ripples.iterator()
        while (iterator.hasNext()) {
            val ripple = iterator.next()
            val age = (now - ripple.startedAt).coerceAtLeast(0f)
            if (age > life) {
                iterator.remove()
                continue
            }
            val front = speed * age
            for (index in keys.indices) {
                if (index >= ripple.hit.size || ripple.hit[index]) continue
                val key = keys[index]
                val distance = hypot(key.bounds.centerX() - ripple.x, key.bounds.centerY() - ripple.y)
                if (distance <= front && distance <= maxRadius) {
                    ripple.hit[index] = true
                    val falloff = 1f - distance / maxRadius
                    states.getOrPut(key) { RippleKeyState() }.kick(ripple.power * falloff * falloff * 0.9f)
                }
            }
        }
        return ripples.isNotEmpty()
    }

    fun draw(canvas: Canvas, now: Float) {
        for (ripple in ripples) {
            val age = (now - ripple.startedAt).coerceAtLeast(0f)
            for (ringIndex in 0 until ringCount) {
                val ringAge = age - ringIndex * ringGap
                if (ringAge <= 0f || ringAge >= life) continue
                val progress = (ringAge / life).coerceIn(0f, 1f)
                val alpha = (150f * (1f - progress) * (1f - progress) * ripple.power /
                    (1f + ringIndex * 0.6f)).toInt().coerceIn(0, 255)
                ringPaint.alpha = alpha
                ringPaint.strokeWidth = (3.2f - ringIndex * 0.8f).coerceAtLeast(1f) * dp * (1f - progress * 0.5f)
                canvas.drawCircle(ripple.x, ripple.y, speed * ringAge, ringPaint)
            }
            val dropProgress = (age / 0.18f).coerceIn(0f, 1f)
            if (dropProgress < 1f) {
                dropPaint.alpha = (180f * (1f - dropProgress)).toInt()
                canvas.drawCircle(ripple.x, ripple.y, (4f + 10f * dropProgress) * dp, dropPaint)
            }
        }
    }

    fun clear() = ripples.clear()
}
