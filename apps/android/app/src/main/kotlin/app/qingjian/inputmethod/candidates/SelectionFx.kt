package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

enum class SelStyle { LIQUID, NEON, COMET, SPOTLIGHT, HOLOGRAM, GLASS, STARDUST }

/**
 * Candidate selection effects. The four edges use independent springs so the
 * leading edge arrives first and the trailing edge follows with a liquid pull.
 * Paints, paths, shaders and the 40-particle pool are reused between frames.
 */
internal class SelectionFx(private val dp: Float) {
    var style = SelStyle.LIQUID
    var colorA = 0xFF7C4DFF.toInt()
    var colorB = 0xFF00E5FF.toInt()
    var colorC = 0xFFFF4081.toInt()
        set(value) { field = value; rebuildShaders() }

    private class Spring {
        var value = 0f
        var velocity = 0f
        var target = 0f
        var stiffness = 400f
        fun snap(next: Float) { value = next; target = next; velocity = 0f }
        fun step(dt: Float, damping: Float) {
            val c = 2f * damping * sqrt(stiffness)
            velocity += (stiffness * (target - value) - c * velocity) * dt
            value += velocity * dt
        }
        val settled get() = abs(value - target) < 0.2f && abs(velocity) < 2f
    }

    private val sl = Spring()
    private val sr = Spring()
    private val st = Spring()
    private val sb = Spring()
    private var hasTarget = false
    private var time = 0f
    private var pulseAmount = 0f

    val left get() = sl.value
    val right get() = sr.value
    val top get() = st.value
    val bottom get() = sb.value
    val moving get() = !(sl.settled && sr.settled && st.settled && sb.settled)

    fun setTarget(l: Float, r: Float, t: Float, b: Float, jump: Boolean = false) {
        if (!hasTarget || jump) {
            sl.snap(l); sr.snap(r); st.snap(t); sb.snap(b)
            hasTarget = true
            return
        }
        val moveRight = l + r > sl.value + sr.value
        val fast = 640f
        val slow = 170f
        sl.stiffness = if (moveRight) slow else fast
        sr.stiffness = if (moveRight) fast else slow
        st.stiffness = 380f
        sb.stiffness = 380f
        sl.target = l; sr.target = r; st.target = t; sb.target = b
        if (style == SelStyle.STARDUST) burst(10, if (moveRight) r else l, (t + b) / 2f, if (moveRight) 1f else -1f)
    }

    fun clear() { hasTarget = false }

    fun pulse() {
        pulseAmount = 1f
        if (style == SelStyle.STARDUST) {
            burst(18, (sl.value + sr.value) / 2f, (st.value + sb.value) / 2f, 0f)
        }
    }

    fun textScale(): Float = (if (style == SelStyle.GLASS) 1.06f else 1f) + pulseAmount * 0.04f
    fun othersAlpha(): Float = if (style == SelStyle.SPOTLIGHT) 0.55f else 1f
    val needsFrames: Boolean get() = hasTarget && (moving || pulseAmount > 0.01f || style != SelStyle.LIQUID || particlesAlive())

    private val particleCount = 40
    private val px = FloatArray(particleCount)
    private val py = FloatArray(particleCount)
    private val vx = FloatArray(particleCount)
    private val vy = FloatArray(particleCount)
    private val life = FloatArray(particleCount)
    private val size = FloatArray(particleCount)
    private val particleColor = IntArray(particleCount)
    private var nextParticle = 0

    private fun particlesAlive(): Boolean = life.any { it > 0f }

    fun burst(count: Int, x: Float, y: Float, direction: Float) {
        repeat(count) { i ->
            val k = nextParticle
            nextParticle = (nextParticle + 1) % particleCount
            val angle = Random.nextFloat() * 2f * PI.toFloat()
            val speed = (30f + Random.nextFloat() * 90f) * dp
            px[k] = x; py[k] = y
            vx[k] = cos(angle) * speed + direction * 60f * dp
            vy[k] = sin(angle) * speed - 20f * dp
            life[k] = 1f
            size[k] = (1.6f + Random.nextFloat() * 2.2f) * dp
            particleColor[k] = when (i % 4) {
                0 -> colorA
                1 -> colorB
                2 -> colorC
                else -> Color.WHITE
            }
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val matrix = Matrix()
    private val rect = RectF()
    private val path = Path()
    private val clip = Path()
    private val point = FloatArray(2)
    private lateinit var rainbow: LinearGradient
    private lateinit var glassTop: LinearGradient
    private lateinit var rim: LinearGradient
    private lateinit var tail: LinearGradient
    private lateinit var beam: LinearGradient

    private val trailCount = 7
    private val trailLeft = FloatArray(trailCount)
    private val trailRight = FloatArray(trailCount)
    private val trailTop = FloatArray(trailCount)
    private val trailBottom = FloatArray(trailCount)
    private var trailSize = 0
    private var trailHead = 0
    private var trailTimer = 0f

    init { rebuildShaders() }

    private fun rebuildShaders() {
        rainbow = LinearGradient(0f, 0f, 1f, 0f, intArrayOf(colorA, colorB, colorC), null, Shader.TileMode.CLAMP)
        glassTop = LinearGradient(0f, 0f, 0f, 1f, Color.argb(120, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
        rim = LinearGradient(0f, 0f, 0f, 1f, Color.argb(230, 255, 255, 255), Color.argb(50, 255, 255, 255), Shader.TileMode.CLAMP)
        tail = LinearGradient(0f, 0f, 1f, 0f, Color.argb(0, 255, 255, 255), Color.WHITE, Shader.TileMode.CLAMP)
        beam = LinearGradient(0f, 0f, 0f, 1f, Color.argb(90, 255, 255, 255), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP)
    }

    private fun withAlpha(color: Int, alpha: Int) =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun mix(a: Int, b: Int, amount: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * amount).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * amount).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * amount).toInt(),
    )

    fun step(dtInput: Float) {
        val dt = min(dtInput, 0.033f)
        time += dt
        pulseAmount = max(0f, pulseAmount - dt * 3f)
        val iterations = if (dt > 0.017f) 2 else 1
        repeat(iterations) {
            val d = dt / iterations
            sl.step(d, 0.55f); sr.step(d, 0.55f); st.step(d, 0.7f); sb.step(d, 0.7f)
        }
        for (i in 0 until particleCount) if (life[i] > 0f) {
            life[i] -= dt * 1.4f
            vy[i] += 120f * dp * dt
            px[i] += vx[i] * dt
            py[i] += vy[i] * dt
        }
        trailTimer += dt
        if (trailTimer > 0.022f) {
            trailTimer = 0f
            trailLeft[trailHead] = sl.value
            trailRight[trailHead] = sr.value
            trailTop[trailHead] = st.value
            trailBottom[trailHead] = sb.value
            trailHead = (trailHead + 1) % trailCount
            trailSize = min(trailCount, trailSize + 1)
        }
    }

    private fun capsule(canvas: Canvas, l: Float, t: Float, r: Float, b: Float, paint: Paint) {
        rect.set(l, t, r, b)
        val radius = (b - t) / 2f
        canvas.drawRoundRect(rect, radius, radius, paint)
    }

    private fun shade(shader: Shader, width: Float, height: Float, x: Float, y: Float) {
        matrix.setScale(max(1f, width), max(1f, height))
        matrix.postTranslate(x, y)
        shader.setLocalMatrix(matrix)
    }

    fun draw(canvas: Canvas) {
        if (!hasTarget) return
        val l = sl.value; val r = sr.value; val t = st.value; val b = sb.value
        val width = r - l; val height = b - t
        val speed = (sl.velocity + sr.velocity) / 2f / dp
        val squash = 1f - min(0.28f, abs(speed) / 5000f)
        val centerY = (t + b) / 2f
        val halfHeight = height / 2f * squash + pulseAmount * 1.5f * dp
        when (style) {
            SelStyle.LIQUID -> {
                shade(rainbow, width, 1f, l, 0f)
                fill.shader = rainbow; fill.alpha = 235
                capsule(canvas, l - pulseAmount * 2f * dp, centerY - halfHeight, r + pulseAmount * 2f * dp, centerY + halfHeight, fill)
                fill.shader = null
                fill.color = Color.argb(70, 255, 255, 255)
                rect.set(l + width * 0.08f, centerY - halfHeight * 0.85f, r - width * 0.08f, centerY - halfHeight * 0.1f)
                canvas.drawRoundRect(rect, halfHeight * 0.45f, halfHeight * 0.45f, fill)
            }
            SelStyle.NEON -> {
                val hue = mix(colorA, colorB, 0.5f + 0.5f * sin(time * 2f))
                for (i in 0 until trailSize) {
                    val k = (trailHead - 1 - i + trailCount * 2) % trailCount
                    line.color = withAlpha(hue, 70 - i * 10)
                    line.strokeWidth = 1.6f * dp
                    line.shader = null
                    rect.set(trailLeft[k], trailTop[k] + 1f, trailRight[k], trailBottom[k] - 1f)
                    canvas.drawRoundRect(rect, (trailBottom[k] - trailTop[k]) / 2f, (trailBottom[k] - trailTop[k]) / 2f, line)
                }
                val widths = floatArrayOf(11f, 6.5f, 3.4f, 1.8f)
                val alphas = intArrayOf(22, 50, 120, 255)
                for (i in 0 until 4) {
                    line.shader = null
                    line.color = withAlpha(hue, alphas[i])
                    line.strokeWidth = widths[i] * dp
                    capsule(canvas, l, centerY - halfHeight, r, centerY + halfHeight, line)
                }
                perimeter(l, centerY - halfHeight, r, centerY + halfHeight, time * 0.5f)
                fill.shader = null; fill.color = Color.WHITE
                canvas.drawCircle(point[0], point[1], 2.6f * dp, fill)
                fill.color = withAlpha(hue, 150)
                canvas.drawCircle(point[0], point[1], 5.5f * dp, fill)
                fill.color = withAlpha(hue, 28)
                capsule(canvas, l, centerY - halfHeight, r, centerY + halfHeight, fill)
            }
            SelStyle.COMET -> {
                fill.shader = null; fill.color = withAlpha(colorB, 34)
                capsule(canvas, l, t, r, b, fill)
                line.shader = null; line.color = withAlpha(colorB, 90); line.strokeWidth = 1.2f * dp
                capsule(canvas, l, t, r, b, line)
                val headRight = sl.velocity + sr.velocity >= 0f
                val y = b + 3.5f * dp
                val glide = if (moving) 1f else 0.5f + 0.5f * sin(time * 2.6f)
                val start = if (headRight) l else r
                val end = if (headRight) r else l
                matrix.reset(); matrix.setScale(end - start, 1f); matrix.postTranslate(start, 0f)
                tail.setLocalMatrix(matrix)
                line.shader = tail; line.strokeWidth = 3.2f * dp
                line.alpha = (255f * (0.55f + 0.45f * glide)).toInt()
                canvas.drawLine(l, y, r, y, line)
                line.shader = null
                fill.color = Color.WHITE; canvas.drawCircle(end, y, 3f * dp, fill)
                fill.color = withAlpha(colorB, 120); canvas.drawCircle(end, y, 7f * dp, fill)
            }
            SelStyle.SPOTLIGHT -> {
                val centerX = (l + r) / 2f
                path.reset()
                path.moveTo(centerX - width * 0.12f, t - 38f * dp)
                path.lineTo(centerX + width * 0.12f, t - 38f * dp)
                path.lineTo(r + 4f * dp, b); path.lineTo(l - 4f * dp, b); path.close()
                matrix.reset(); matrix.setScale(1f, 38f * dp + height); matrix.postTranslate(0f, t - 38f * dp)
                beam.setLocalMatrix(matrix)
                fill.shader = beam; canvas.drawPath(path, fill); fill.shader = null
                fill.color = withAlpha(colorB, 60); capsule(canvas, l, t, r, b, fill)
                fill.color = Color.argb(70, 255, 255, 255); capsule(canvas, l, t + 1f, r, b - 1f, fill)
                line.shader = null; line.color = Color.argb(200, 255, 255, 255); line.strokeWidth = 1.4f * dp
                capsule(canvas, l, t, r, b, line)
            }
            SelStyle.HOLOGRAM -> {
                val flicker = 0.88f + 0.12f * sin(time * 38f)
                fill.shader = null; fill.color = withAlpha(colorB, (26 * flicker).toInt())
                capsule(canvas, l, t, r, b, fill)
                line.shader = null; line.color = withAlpha(colorB, (210 * flicker).toInt()); line.strokeWidth = 1.3f * dp
                capsule(canvas, l, t, r, b, line)
                canvas.save()
                clip.reset(); rect.set(l, t, r, b)
                clip.addRoundRect(rect, height / 2f, height / 2f, Path.Direction.CW)
                canvas.clipPath(clip)
                val scanY = t + height * ((time * 0.9f) % 1f)
                line.color = withAlpha(Color.WHITE, 150); line.strokeWidth = 1.6f * dp
                canvas.drawLine(l, scanY, r, scanY, line)
                line.color = withAlpha(colorB, 60); line.strokeWidth = 7f * dp
                canvas.drawLine(l, scanY - 4f * dp, r, scanY - 4f * dp, line)
                canvas.restore()
                line.color = withAlpha(colorB, 255); line.strokeWidth = 1.8f * dp
                val corner = 6f * dp; val offset = 3f * dp
                canvas.drawLine(l - offset, t - offset, l - offset + corner, t - offset, line)
                canvas.drawLine(l - offset, t - offset, l - offset, t - offset + corner, line)
                canvas.drawLine(r + offset, t - offset, r + offset - corner, t - offset, line)
                canvas.drawLine(r + offset, t - offset, r + offset, t - offset + corner, line)
                canvas.drawLine(l - offset, b + offset, l - offset + corner, b + offset, line)
                canvas.drawLine(l - offset, b + offset, l - offset, b + offset - corner, line)
                canvas.drawLine(r + offset, b + offset, r + offset - corner, b + offset, line)
                canvas.drawLine(r + offset, b + offset, r + offset, b + offset - corner, line)
            }
            SelStyle.GLASS -> {
                fill.shader = null
                for (i in 3 downTo 1) {
                    fill.color = Color.argb(14, 0, 0, 0)
                    capsule(canvas, l - i * dp, t + i * 1.3f * dp, r + i * dp, b + i * 1.8f * dp, fill)
                }
                fill.color = Color.argb(46, 255, 255, 255)
                capsule(canvas, l, centerY - halfHeight, r, centerY + halfHeight, fill)
                shade(glassTop, 1f, halfHeight * 1.1f, 0f, centerY - halfHeight)
                fill.shader = glassTop
                capsule(canvas, l + 1f, centerY - halfHeight + 1f, r - 1f, centerY + halfHeight * 0.1f, fill)
                fill.shader = null
                line.shader = null; line.strokeWidth = 1f * dp
                line.color = Color.argb(80, 255, 60, 90)
                capsule(canvas, l - 0.6f * dp, centerY - halfHeight, r - 0.6f * dp, centerY + halfHeight, line)
                line.color = Color.argb(80, 60, 140, 255)
                capsule(canvas, l + 0.6f * dp, centerY - halfHeight, r + 0.6f * dp, centerY + halfHeight, line)
                shade(rim, 1f, halfHeight * 2f, 0f, centerY - halfHeight)
                line.shader = rim; line.strokeWidth = 1.3f * dp
                capsule(canvas, l, centerY - halfHeight, r, centerY + halfHeight, line)
                line.shader = null
                fill.color = Color.argb(200, 255, 255, 255)
                rect.set(l + height * 0.35f, centerY - halfHeight + 2f * dp,
                    l + height * 0.35f + 9f * dp, centerY - halfHeight + 4.2f * dp)
                canvas.drawRoundRect(rect, 2f * dp, 2f * dp, fill)
            }
            SelStyle.STARDUST -> {
                shade(rainbow, width, 1f, l, 0f)
                fill.shader = rainbow; fill.alpha = 215
                capsule(canvas, l, centerY - halfHeight, r, centerY + halfHeight, fill)
                fill.shader = null
                fill.color = Color.argb(60, 255, 255, 255)
                capsule(canvas, l + 2f * dp, centerY - halfHeight + 2f * dp, r - 2f * dp, centerY - 1f * dp, fill)
            }
        }
        for (i in 0 until particleCount) if (life[i] > 0f) {
            val alpha = life[i].coerceIn(0f, 1f)
            fill.shader = null
            fill.color = withAlpha(particleColor[i], (alpha * 255f).toInt())
            canvas.drawCircle(px[i], py[i], size[i] * (0.5f + 0.5f * alpha), fill)
            fill.color = withAlpha(particleColor[i], (alpha * 70f).toInt())
            canvas.drawCircle(px[i], py[i], size[i] * 2.4f * alpha, fill)
        }
    }

    private fun perimeter(l: Float, t: Float, r: Float, b: Float, progress: Float) {
        val height = b - t
        val radius = height / 2f
        val straight = max(0f, (r - l) - height)
        val total = 2f * straight + 2f * PI.toFloat() * radius
        var distance = (progress - floor(progress)) * total
        if (distance < straight) { point[0] = l + radius + distance; point[1] = t; return }
        distance -= straight
        if (distance < PI.toFloat() * radius) {
            val angle = -PI.toFloat() / 2f + distance / radius
            point[0] = r - radius + cos(angle) * radius
            point[1] = t + radius + sin(angle) * radius
            return
        }
        distance -= PI.toFloat() * radius
        if (distance < straight) { point[0] = r - radius - distance; point[1] = b; return }
        distance -= straight
        val angle = PI.toFloat() / 2f + distance / radius
        point[0] = l + radius + cos(angle) * radius
        point[1] = t + radius + sin(angle) * radius
    }
}
