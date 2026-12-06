package app.qingjian.inputmethod.candidates

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FlingAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs

/**
 * 横向工具栏滚动：跟手拖动、橡皮筋越界、Fling 惯性、撞边轻弹与弹簧回正。
 * 基于附件 InertiaScroller.kt；偏移由调用方同步到 Toolbar。
 */
internal class InertiaScroller(
    context: Context,
    private val view: View,
    private val maxScroll: () -> Float,
    private val overscrollLimit: () -> Float,
    private val onChange: (Float) -> Unit,
    private val looping: () -> Boolean = { false },
) {
    var offset = 0f
        private set
    var isDragging = false
        private set
    var wasDragged = false
        private set

    /** 数值越大停得越快。 */
    var friction = 1.1f

    private val config = ViewConfiguration.get(context)
    private val touchSlop = config.scaledTouchSlop
    private val minFlingVelocity = config.scaledMinimumFlingVelocity.toFloat()
    private val maxFlingVelocity = config.scaledMaximumFlingVelocity.toFloat()
    private var tracker: VelocityTracker? = null
    private var downRawX = 0f
    private var dragStartRawX = 0f
    private var rawStartOffset = 0f

    private val fling = FlingAnimation(FloatValueHolder()).apply {
        setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
        addUpdateListener { _, value, _ ->
            if (!isDragging) {
                offset = value
                onChange(offset)
            }
        }
        addEndListener { _, canceled, value, velocity ->
            if (canceled || isDragging) return@addEndListener
            offset = value
            if (looping()) return@addEndListener
            val max = maxScroll()
            val hitEdge = value <= 0.5f || value >= max - 0.5f
            if (hitEdge && abs(velocity) > 300f) {
                val limit = overscrollLimit()
                bounce(value, (velocity * 0.25f).coerceIn(-limit * 6f, limit * 6f))
            }
        }
    }

    private val spring = SpringAnimation(FloatValueHolder()).apply {
        spring = SpringForce().apply {
            stiffness = 300f
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
        }
        setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
        addUpdateListener { _, value, _ ->
            if (!isDragging) {
                offset = value
                onChange(offset)
            }
        }
    }

    fun stop() {
        fling.cancel()
        spring.cancel()
    }

    fun scrollTo(value: Float) {
        stop()
        offset = if (looping()) value else value.coerceIn(0f, maxScroll())
        onChange(offset)
    }

    fun onTouchEvent(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stop()
                tracker?.recycle()
                tracker = VelocityTracker.obtain().also { it.addMovement(event) }
                downRawX = event.rawX
                dragStartRawX = event.rawX
                rawStartOffset = unrubber(offset)
                wasDragged = false
                isDragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(event)
                if (!wasDragged && abs(event.rawX - dragStartRawX) > touchSlop) {
                    wasDragged = true
                    isDragging = true
                    downRawX = event.rawX
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (isDragging) {
                    val raw = rawStartOffset - (event.rawX - downRawX)
                    offset = rubberMap(raw)
                    onChange(offset)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracker?.addMovement(event)
                tracker?.computeCurrentVelocity(1000, maxFlingVelocity)
                val velocity = -(tracker?.xVelocity ?: 0f)
                tracker?.recycle()
                tracker = null
                val dragged = isDragging
                isDragging = false
                view.parent?.requestDisallowInterceptTouchEvent(false)
                if (dragged && event.actionMasked == MotionEvent.ACTION_UP) release(velocity)
                else if (dragged) release(0f)
            }
        }
    }

    private fun release(velocity: Float) {
        if (looping()) {
            // 圆环没有边缘：松手后只保留自然减速，不触发端点回弹。
            if (abs(velocity) > minFlingVelocity) {
                fling.setFriction(friction)
                fling.setStartValue(offset)
                    .setStartVelocity(velocity)
                    .setMinValue(-1_000_000_000f)
                    .setMaxValue(1_000_000_000f)
                    .start()
            }
            return
        }
        val max = maxScroll()
        when {
            offset < 0f || offset > max -> settle(velocity)
            abs(velocity) > minFlingVelocity && max > 0f -> {
                fling.setFriction(friction)
                fling.setStartValue(offset)
                    .setStartVelocity(velocity)
                    .setMinValue(0f)
                    .setMaxValue(max)
                    .start()
            }
        }
    }

    private fun settle(velocity: Float) {
        spring.cancel()
        spring.spring.dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
        spring.setStartValue(offset)
        spring.setStartVelocity(velocity)
        spring.spring.finalPosition = offset.coerceIn(0f, maxScroll())
        spring.start()
    }

    private fun bounce(at: Float, velocity: Float) {
        spring.cancel()
        spring.spring.dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
        spring.setStartValue(at)
        spring.setStartVelocity(velocity)
        spring.spring.finalPosition = at
        spring.start()
    }

    private fun rubber(over: Float): Float {
        val limit = overscrollLimit().coerceAtLeast(1f)
        return limit * (1f - 1f / (over * 0.55f / limit + 1f))
    }

    private fun rubberMap(raw: Float): Float {
        if (looping()) return raw
        val max = maxScroll()
        return when {
            raw < 0f -> -rubber(-raw)
            raw > max -> max + rubber(raw - max)
            else -> raw
        }
    }

    private fun unrubber(shown: Float): Float {
        if (looping()) return shown
        val max = maxScroll()
        val over = when {
            shown < 0f -> -shown
            shown > max -> shown - max
            else -> return shown
        }
        val limit = overscrollLimit().coerceAtLeast(1f)
        val t = (1f - over / limit).coerceAtLeast(0.001f)
        val raw = limit * (1f / t - 1f) / 0.55f
        return if (shown < 0f) -raw else max + raw
    }
}
