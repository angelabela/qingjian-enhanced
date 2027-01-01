package app.qingjian.inputmethod.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.PowerManager
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 流动极光背景：几团大色块沿正弦轨迹慢慢漂移，约 30 帧 */
class AuroraBackgroundView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var baseColor = 0xFF101326.toInt()
        set(v) { field = v; invalidate() }
    var colors = intArrayOf(
        0xFF7C4DFF.toInt(), 0xFF00C2D1.toInt(), 0xFFFF4F8B.toInt(), 0xFF2E6BFF.toInt())
        set(v) { field = v.copyOf(); buildShaders(); invalidate() }
    var speed = 1f
    var strength = 0.6f
    var animated = true
        set(v) { field = v; lastFrame = 0L; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private var shaders = emptyList<RadialGradient>()
    private var glowShader = radial(Color.WHITE)
    private var time = 0f
    private var lastFrame = 0L
    private var powerSave = false
    private var glowX = 0f
    private var glowY = 0f
    private var glowAt = -10_000L

    init { buildShaders() }

    private fun radial(c: Int) = RadialGradient(
        0f, 0f, 1f,
        intArrayOf(c, (c and 0x00FFFFFF) or (0x8C shl 24), c and 0x00FFFFFF),
        floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)

    private fun buildShaders() {
        shaders = colors.map { radial(it) }
    }

    /** 打字时在触点附近微微亮一下（坐标相对本 View） */
    fun glow(x: Float, y: Float) {
        glowX = x
        glowY = y
        glowAt = SystemClock.uptimeMillis()
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) return
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        powerSave = pm.isPowerSaveMode
        lastFrame = 0L
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val moving = animated && !powerSave
        if (moving && lastFrame != 0L) {
            time += min((now - lastFrame) / 1000f, 0.1f) * speed
        }
        lastFrame = now

        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(baseColor)

        shaders.forEachIndexed { i, shader ->
            val a = time * (0.45f - i % 4 * 0.07f) + i * 1.9f
            val x = w * (0.5f + 0.42f * sin(a))
            val y = h * (0.5f + 0.40f * cos(a * 0.73f + i))
            val r = max(w, h) * (0.48f + 0.08f * sin(a * 1.3f))
            blob(canvas, shader, x, y, r, r * 0.75f, strength)
        }

        val age = (now - glowAt) / 500f
        val glowing = age < 1f
        if (glowing) {
            val fade = (1f - age) * (1f - age)
            val r = (40f + 50f * age) * resources.displayMetrics.density
            blob(canvas, glowShader, glowX, glowY, r, r, 0.35f * fade)
        }

        when {
            !isShown -> lastFrame = 0L
            glowing -> postInvalidateOnAnimation()
            moving -> postInvalidateDelayed(33L)
        }
    }

    private fun blob(
        canvas: Canvas, shader: Shader,
        x: Float, y: Float, rx: Float, ry: Float, alpha: Float
    ) {
        paint.shader = shader
        paint.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(rx, ry)
        canvas.drawCircle(0f, 0f, 1f, paint)
        canvas.restore()
    }
}
