package app.qingjian.inputmethod.keyboard

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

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

/** Fixed-size particle pool; no per-frame object or collection allocation. */
internal class CartoonStarBurst(private val dp: Float, capacity: Int = 48) {
    private val x = FloatArray(capacity)
    private val y = FloatArray(capacity)
    private val vx = FloatArray(capacity)
    private val vy = FloatArray(capacity)
    private val rotation = FloatArray(capacity)
    private val spin = FloatArray(capacity)
    private val life = FloatArray(capacity)
    private val decay = FloatArray(capacity)
    private val size = FloatArray(capacity)
    private val colors = IntArray(capacity)
    private val palette = intArrayOf(
        0xFFFFC93C.toInt(), 0xFFFF8A5B.toInt(), 0xFFFF6B9A.toInt(), 0xFFFFFFFF.toInt(),
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * dp
        strokeJoin = Paint.Join.ROUND
        color = 0xFF5A3420.toInt()
    }
    private val star = Path()
    private var cursor = 0

    fun clear() { life.fill(0f) }

    fun emit(cx: Float, cy: Float, count: Int = 7) {
        repeat(count) {
            val i = cursor
            cursor = (cursor + 1) % life.size
            val angle = Math.toRadians(-90.0 + (Math.random() - 0.5) * 120.0)
            val speed = (180f + Math.random().toFloat() * 260f) * dp
            x[i] = cx + (Math.random().toFloat() - 0.5f) * 24f * dp
            y[i] = cy
            vx[i] = (cos(angle) * speed).toFloat()
            vy[i] = (sin(angle) * speed).toFloat()
            rotation[i] = Math.random().toFloat() * 72f
            spin[i] = (Math.random().toFloat() - 0.5f) * 540f
            size[i] = (4f + Math.random().toFloat() * 4f) * dp
            colors[i] = palette[(Math.random() * palette.size).toInt()]
            life[i] = 1f
            decay[i] = 1f / (0.45f + Math.random().toFloat() * 0.3f)
        }
    }

    fun update(dt: Float): Boolean {
        var alive = false
        for (i in life.indices) {
            if (life[i] <= 0f) continue
            vy[i] += 900f * dp * dt
            vx[i] *= (1f - 2.2f * dt)
            vy[i] *= (1f - 1.2f * dt)
            x[i] += vx[i] * dt
            y[i] += vy[i] * dt
            rotation[i] += spin[i] * dt
            life[i] -= decay[i] * dt
            if (life[i] > 0f) alive = true
        }
        return alive
    }

    fun draw(canvas: Canvas) {
        for (i in life.indices) {
            val l = life[i]
            if (l <= 0f) continue
            val pop = if (l > 0.85f) 1f - (l - 0.85f) / 0.15f else 1f
            val radius = size[i] * pop * min(1f, l * 3f)
            if (radius < 0.5f) continue
            val save = canvas.save()
            canvas.translate(x[i], y[i])
            canvas.rotate(rotation[i])
            buildStar(radius)
            paint.color = colors[i]
            canvas.drawPath(star, paint)
            canvas.drawPath(star, outline)
            canvas.restoreToCount(save)
        }
    }

    private fun buildStar(radius: Float) {
        star.rewind()
        val inner = radius * 0.45f
        for (k in 0 until 10) {
            val r = if (k % 2 == 0) radius else inner
            val angle = (-90 + k * 36) * (PI / 180.0)
            val px = (cos(angle) * r).toFloat()
            val py = (sin(angle) * r).toFloat()
            if (k == 0) star.moveTo(px, py) else star.lineTo(px, py)
        }
        star.close()
    }
}
