package app.qingjian.inputmethod.keyboard

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Canvas 按键波浪对象：只管理按键轮廓、波相位、按压弹簧和水波纹。
 * 键帽本身仍由 KeyPainter 绘制，确保皮肤、文字、边框和无障碍表现不变。
 */
class WaveKey(
    rect: RectF,
    var color: Int = 0xFF6200EE.toInt(),
    var text: String = "",
    private val dp: Float = 1f,
    var corner: Float = rect.height() / 2f,
) {
    val rect: RectF = RectF(rect)
    var maxAmp = 6f * dp
    var waves = 6f
    var phaseSpeed = 7f

    private var phase = 0f
    private var ampK = 0f
    private var pressed = false
    private var sx = 1f
    private var vx = 0f
    private var sy = 1f
    private var vy = 0f
    private var rx = 0f
    private var ry = 0f
    private var rp = 1f

    private val ripple = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 1.6f * dp
    }
    private val base = Path()
    private val wavy = Path()
    private val measure = PathMeasure()
    private val pos = FloatArray(2)
    private val tan = FloatArray(2)

    fun hit(x: Float, y: Float): Boolean = rect.contains(x, y)

    fun press(x: Float, y: Float) {
        pressed = true
        sx = 0.92f
        sy = 0.86f
        vx = 0f
        vy = 0f
        rx = x
        ry = y
        rp = 0f
    }

    fun release() {
        pressed = false
    }

    fun update(dtMs: Float) {
        val dt = min(dtMs.coerceAtLeast(0f), 32f) / 1000f
        phase = (phase + phaseSpeed * dt) % (2f * PI.toFloat())
        val target = if (pressed) 0.6f else 0f
        val rate = if (pressed) 12f else 3.5f
        ampK += (target - ampK) * min(1f, rate * dt)

        val k = 180f
        val damping = 6f
        vx += (-k * (sx - 1f) - damping * vx) * dt
        sx += vx * dt
        vy += (-k * (sy - 1f) - damping * vy) * dt
        sy += vy * dt

        if (rp < 1f) rp = min(1f, rp + dt / 0.55f)
    }

    val isAnimating: Boolean
        get() = pressed || ampK > 0.005f ||
            abs(sx - 1f) > 0.001f || abs(sy - 1f) > 0.001f ||
            abs(vx) > 0.01f || abs(vy) > 0.01f || rp < 1f

    private fun buildPath() {
        base.reset()
        base.addRoundRect(rect, corner, corner, Path.Direction.CW)
        val amplitude = maxAmp * ampK
        if (amplitude < 0.1f) {
            wavy.set(base)
            return
        }

        measure.setPath(base, true)
        val length = measure.length
        if (length <= 0f) {
            wavy.set(base)
            return
        }
        val step = (3f * dp).coerceAtLeast(1f)
        wavy.reset()
        var distance = 0f
        while (distance <= length) {
            measure.getPosTan(distance, pos, tan)
            val offset = amplitude * sin(2f * PI.toFloat() * waves * distance / length - phase)
            val x = pos[0] + tan[1] * offset
            val y = pos[1] - tan[0] * offset
            if (distance == 0f) wavy.moveTo(x, y) else wavy.lineTo(x, y)
            distance += step
        }
        wavy.close()
    }

    /**
     * 在波浪轮廓内调用原键帽绘制器。这样波浪不替换原键帽，而是包裹它，
     * 原有渐变、卡通图案、按键文字、边框和其他效果仍由 KeyPainter 完整绘制。
     */
    fun draw(canvas: Canvas, drawKey: (Canvas) -> Unit) {
        buildPath()
        val save = canvas.save()
        canvas.scale(sx, sy, rect.centerX(), rect.centerY())
        canvas.save()
        canvas.clipPath(wavy)
        drawKey(canvas)
        if (rp < 1f) {
            ripple.alpha = ((1f - rp) * 90f).toInt().coerceIn(0, 90)
            canvas.drawCircle(rx, ry, rect.width() * rp, ripple)
        }
        canvas.restore()
        edge.color = color
        edge.alpha = (ampK * 180f).toInt().coerceIn(0, 180)
        canvas.drawPath(wavy, edge)
        canvas.restoreToCount(save)
    }
}
