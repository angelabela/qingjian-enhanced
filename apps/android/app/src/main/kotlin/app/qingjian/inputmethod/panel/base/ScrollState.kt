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
    private val toolbarMotion: Boolean = false,
    private val onUpdate: () -> Unit = {},
) {
    private val holder = FloatValueHolder()
    private var maximum = 0f
    /** 手指拖动时未施加橡皮筋映射的累计位置；反向拖动可直接回到边界。 */
    private var rawDragOffset = 0f

    var overscrollLimit = 0f
        set(value) { field = value.coerceAtLeast(0f) }

    var offset = 0f
        private set

    var max: Float
        get() = maximum
        set(value) {
            val nextMaximum = value.coerceAtLeast(0f)
            if (nextMaximum == maximum) return
            maximum = nextMaximum
            if (maximum <= 0f && elastic && offset != 0f) {
                cancelAnimations()
                offset = 0f
                rawDragOffset = 0f
                holder.value = 0f
                onUpdate()
            }
            if (!elastic && (offset < 0f || offset > maximum)) {
                cancelAnimations()
                offset = offset.coerceIn(0f, maximum)
                holder.value = offset
                onUpdate()
            }
            // 布局变化时保留拖动累计值；普通重绘/arrange 不得重置橡皮筋的 raw offset。
        }

    private val springAnimation = SpringAnimation(holder).apply {
        spring = SpringForce(0f).apply {
            stiffness = if (toolbarMotion) 300f else SpringForce.STIFFNESS_MEDIUM
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
        }
        addUpdateListener { _, value, _ ->
            offset = value
            rawDragOffset = value
            onUpdate()
        }
    }

    private val flingAnimation = FlingAnimation(holder).apply {
        this.friction = (friction.coerceIn(0.003f, 0.03f) * 100f).coerceIn(0.1f, 5f)
        addUpdateListener { _, value, _ ->
            offset = value
            rawDragOffset = value
            onUpdate()
        }
        addEndListener { _, canceled, value, velocity ->
            offset = value
            if (!canceled && elastic && (offset < 0f || offset > maximum)) {
                settle(velocity)
            } else if (!canceled && toolbarMotion && maximum > 0f) {
                val atEdge = value <= 0.5f || value >= maximum - 0.5f
                if (atEdge && abs(velocity) > 300f) {
                    bounce(value.coerceIn(0f, maximum), (velocity * 0.25f).coerceIn(-overscrollLimit * 6f, overscrollLimit * 6f))
                }
            }
            onUpdate()
        }
    }

    fun reset() {
        cancelAnimations()
        offset = 0f
        rawDragOffset = 0f
        holder.value = 0f
        onUpdate()
    }

    fun stop() {
        cancelAnimations()
        rawDragOffset = offset
    }

    /** 手指按下时立即终止惯性和回弹，避免动画继续写 offset 与手势争抢。 */
    fun beginDrag() {
        cancelAnimations()
        rawDragOffset = offset
    }

    private fun cancelAnimations() {
        if (flingAnimation.isRunning) flingAnimation.cancel()
        if (springAnimation.isRunning) springAnimation.cancel()
    }

    /** delta 与滚动方向一致：手指上推时 delta 为正，offset 增大。 */
    fun drag(delta: Float) {
        if (!elastic || maximum <= 0f) {
            rawDragOffset = (offset + delta).coerceIn(0f, maximum)
            offset = rawDragOffset
            holder.value = offset
            onUpdate()
            return
        }
        rawDragOffset += delta
        val limit = overscrollLimit.coerceAtLeast(1f)
        offset = when {
            rawDragOffset < 0f -> {
                val over = -rawDragOffset
                -rubberBand(over, limit)
            }
            rawDragOffset > maximum -> {
                val over = rawDragOffset - maximum
                maximum + rubberBand(over, limit)
            }
            else -> rawDragOffset
        }
        holder.value = offset
        onUpdate()
    }

    /** iOS 风格：按累计越界距离映射显示距离，而不是逐帧缩放 delta。 */
    private fun rubberBand(over: Float, limit: Float): Float =
        limit * (1f - 1f / (over * 0.55f / limit + 1f))

    /** GestureDetector 速度方向是手指方向，滚动方向与之相反。 */
    fun fling(velocity: Float) {
        cancelAnimations()
        rawDragOffset = offset
        // VelocityTracker/手指速度与内容滚动方向相反。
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
        if (toolbarMotion) {
            flingAnimation
                .setStartValue(offset)
                .setStartVelocity(scrollVelocity)
                .setMinValue(0f)
                .setMaxValue(maximum)
                .start()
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

    private fun bounce(at: Float, velocity: Float) {
        springAnimation.spring.dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
        springAnimation.spring.finalPosition = at
        springAnimation
            .setStartValue(at)
            .setStartVelocity(velocity)
            .start()
    }

    private fun settle(velocity: Float) {
        springAnimation.spring.dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
        val target = offset.coerceIn(0f, maximum)
        if (abs(offset - target) < 0.5f) {
            offset = target
            rawDragOffset = target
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
