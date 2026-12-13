package app.qingjian.inputmethod.keyboard

import android.graphics.Canvas
import app.qingjian.inputmethod.panel.base.PanelLogoIcon
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * 麻雀的独立行为状态机。
 *
 * 只通过 CritterField 的快照/捕获 API 接触蚂蚁，不读取或改写动物内部数组；
 * 键盘坐标全部由 KeyboardView 提供，动画以真实帧间隔推进。
 */
internal class SparrowBehaviorController(private val density: Float) {
    private enum class State { PERCHED, APPROACH, PECK, RETURN, SWALLOW }

    private val icon = PanelLogoIcon()
    private val birdSize = 34f * density
    private val beakOffset get() = birdSize * 0.36f

    private var state = State.PERCHED
    private var x = 0f
    private var y = 0f
    private var anchorX = 0f
    private var anchorY = 0f
    private var targetX = 0f
    private var targetY = 0f
    private var angle = 0f
    private var timer = 1.8f
    private var wingPhase = 0f
    private var carrying = false
    private var prey: CritterPreySnapshot? = null

    private fun beakX() = x + cos(angle) * beakOffset
    private fun beakY() = y + sin(angle) * beakOffset

    fun update(
        dt: Float,
        field: CritterField,
        enabled: Boolean,
        nextAnchorX: Float,
        nextAnchorY: Float,
    ): Boolean {
        val step = dt.coerceIn(0f, 0.032f)
        anchorX = nextAnchorX
        anchorY = nextAnchorY.coerceIn(0f, Float.MAX_VALUE)
        wingPhase += step * 17f

        if (!enabled || !field.active) {
            if (carrying) field.updateBirdAntCarry(beakX(), beakY(), angle, 1f, step)
            resetToPerch()
            return false
        }

        if (state == State.PERCHED) {
            x = anchorX
            y = (anchorY + birdSize * 0.48f).coerceAtMost(anchorY + birdSize)
            timer -= step
            if (timer <= 0f) {
                val found = field.findBirdPrey(anchorX, anchorY, 900f * density, CritterPreyType.ANT)
                if (found == null) {
                    timer = 1.7f
                } else {
                    prey = found
                    val dx = found.x - x
                    val dy = found.y - y
                    angle = atan2(dy, dx)
                    targetX = found.x - cos(angle) * beakOffset
                    targetY = found.y - sin(angle) * beakOffset
                    state = State.APPROACH
                }
            }
            return state != State.PERCHED
        }

        when (state) {
            State.APPROACH -> {
                val arrived = moveToward(targetX, targetY, 360f * density, step)
                if (arrived || hypot(targetX - x, targetY - y) <= 7f * density) {
                    state = State.PECK
                    timer = 0.24f
                }
            }
            State.PECK -> {
                timer -= step
                if (timer <= 0f) {
                    val victim = field.findBirdPrey(beakX(), beakY(), 24f * density, CritterPreyType.ANT)
                    carrying = victim != null && field.captureBirdAnt(victim)
                    state = State.RETURN
                    targetX = anchorX
                    targetY = (anchorY + birdSize * 0.48f).coerceAtMost(anchorY + birdSize)
                }
            }
            State.RETURN -> {
                if (carrying && !field.updateBirdAntCarry(beakX(), beakY(), angle, 0.68f, step)) {
                    carrying = false
                }
                if (moveToward(targetX, targetY, 420f * density, step)) {
                    if (carrying) {
                        state = State.SWALLOW
                        timer = 0.82f
                    } else {
                        resetToPerch()
                    }
                }
            }
            State.SWALLOW -> {
                timer = (timer - step).coerceAtLeast(0f)
                val progress = 0.68f + 0.32f * (1f - timer / 0.82f)
                if (!field.updateBirdAntCarry(beakX(), beakY(), angle, progress, step) || timer <= 0f) {
                    carrying = false
                    resetToPerch()
                }
            }
            State.PERCHED -> Unit
        }
        return state != State.PERCHED
    }

    private fun moveToward(tx: Float, ty: Float, speed: Float, dt: Float): Boolean {
        val dx = tx - x
        val dy = ty - y
        val distance = hypot(dx, dy)
        if (distance <= maxOf(1.5f * density, speed * dt)) {
            x = tx
            y = ty
            return true
        }
        angle = atan2(dy, dx)
        val travel = min(distance, speed * dt)
        x += dx / distance * travel
        y += dy / distance * travel
        return false
    }

    private fun resetToPerch() {
        state = State.PERCHED
        carrying = false
        prey = null
        timer = 1.8f
        x = anchorX
        y = anchorY + birdSize * 0.48f
    }

    fun draw(canvas: Canvas) {
        if (state == State.PERCHED) return
        canvas.save()
        canvas.rotate(Math.toDegrees(angle.toDouble()).toFloat(), x, y)
        icon.draw(canvas, x, y, birdSize, wingPhase, 1f, 1f, flying = true, wingBeat = wingPhase)
        canvas.restore()
    }
}
