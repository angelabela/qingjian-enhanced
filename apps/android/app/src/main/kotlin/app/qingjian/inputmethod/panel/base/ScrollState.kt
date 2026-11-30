package app.qingjian.inputmethod.panel.base

import android.content.Context
import androidx.dynamicanimation.animation.FlingAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs
import kotlin.math.pow

/**
 * 面板列表共用滚动状态：
 * 边界内正常跟手，越界时增加阻尼；松手后惯性滚动，越界由弹簧拉回。
 */
class ScrollState(
    context: Context,
    friction: Float = 0.015f,
    private val elastic: Boolean = false,
    private val onUpdate: () -> Unit = {},
) {
    private val holder = FloatValueHolder()
    private var maximum = 0f

    var overscrollLimit = 0f
        set(value) { field = value.coerceAtLeast(0f) }

    var offset = 0f
        private set

    var max: Float
        get() = maximum
        set(value) {
            maximum = value.coerceAtLeast(0f)
            if (offset < 0f || offset > maximum) {
                stop()
                offset = offset.coerceIn(0f, maximum)
                holder.value = offset
                onUpdate()
            }
        }

    private val springAnimation = SpringAnimation(holder).apply {
        spring = SpringForce(0f).apply {
            stiffness = SpringForce.STIFFNESS_MEDIUM
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
        }
        addUpdateListener { _, value, _ ->
            offset = value
            onUpdate()
        }
    }

    private val flingAnimation = FlingAnimation(holder).apply {
        this.friction = (friction.coerceIn(0.003f, 0.03f) * 100f).coerceIn(0.1f, 5f)
        addUpdateListener { _, value, _ ->
            offset = value
            onUpdate()
        }
        addEndListener { _, canceled, value, velocity ->
            offset = value
            if (!canceled && elastic && (offset < 0f || offset > maximum)) settle(velocity)
            onUpdate()
        }
    }

    fun reset() {
        cancelAnimations()
        offset = 0f
        holder.value = 0f
        onUpdate()
    }

    fun stop() {
        cancelAnimations()
    }

    private fun cancelAnimations() {
        if (flingAnimation.isRunning) flingAnimation.cancel()
        if (springAnimation.isRunning) springAnimation.cancel()
    }

    /** delta 与滚动方向一致：手指上推时 delta 为正，offset 增大。 */
    fun drag(delta: Float) {
        cancelAnimations()
        if (!elastic || maximum <= 0f) {
            offset = (offset + delta).coerceIn(0f, maximum)
            holder.value = offset
            onUpdate()
            return
        }
        val over = when {
            offset < 0f -> -offset
            offset > maximum -> offset - maximum
            else -> 0f
        }
        val movingFurtherOut =
            (offset < 0f && delta < 0f) ||
            (offset > maximum && delta > 0f)
        val limit = overscrollLimit.coerceAtLeast(1f)
        val factor = if (over > 0f && movingFurtherOut) {
            1f / (1f + over / limit).pow(2)
        } else {
            1f
        }
        offset = (offset + delta * factor).coerceIn(-limit, maximum + limit)
        holder.value = offset
        onUpdate()
    }

    /** GestureDetector 速度方向是手指方向，滚动方向与之相反。 */
    fun fling(velocity: Float) {
        cancelAnimations()
        val scrollVelocity = -velocity
        if (maximum <= 0f || abs(scrollVelocity) < 1f) {
            settle(scrollVelocity)
            return
        }
        if (!elastic) {
            flingAnimation
                .setStartValue(offset.coerceIn(0f, maximum))
                .setStartVelocity(scrollVelocity)
                .setMinValue(0f)
                .setMaxValue(maximum)
                .start()
            return
        }
        if (offset < 0f || offset > maximum) {
            settle(scrollVelocity)
            return
        }
        val limit = overscrollLimit.coerceAtLeast(1f)
        flingAnimation
            .setStartValue(offset)
            .setStartVelocity(scrollVelocity)
            .setMinValue(-limit)
            .setMaxValue(maximum + limit)
            .start()
    }

    private fun settle(velocity: Float) {
        val target = offset.coerceIn(0f, maximum)
        if (abs(offset - target) < 0.5f) {
            offset = target
            holder.value = target
            onUpdate()
            return
        }
        cancelAnimations()
        springAnimation.spring.finalPosition = target
        springAnimation
            .setStartValue(offset)
            .setStartVelocity(velocity)
            .start()
    }

    /** DynamicAnimation 自己驱动帧回调；保留接口兼容 PanelView.computeScroll。 */
    fun compute(): Boolean = flingAnimation.isRunning || springAnimation.isRunning
}
