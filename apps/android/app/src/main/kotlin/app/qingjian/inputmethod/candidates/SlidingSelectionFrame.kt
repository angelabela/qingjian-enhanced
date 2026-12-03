package app.qingjian.inputmethod.candidates

import android.graphics.RectF
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs

/**
 * Candidate selection frame motion matching the toolbar capsule's asymmetric double-spring slide.
 * Only visual bounds are animated; candidate hit rectangles remain owned by CandidateStrip.
 */
internal class SlidingSelectionFrame(
    private val invalidate: () -> Unit,
) {
    private val rect = RectF()
    private var initialized = false
    private var lastTargetLeft = Float.NaN
    private var lastTargetRight = Float.NaN
    private val fast = 640f
    private val slow = 360f

    private fun spring(onValue: (Float) -> Unit) = SpringAnimation(FloatValueHolder()).apply {
        spring = SpringForce().apply {
            stiffness = fast
            dampingRatio = 0.78f
        }
        setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
        addUpdateListener { _, value, _ ->
            onValue(value)
            invalidate()
        }
    }

    private val leftAnim = spring { rect.left = it }
    private val rightAnim = spring { rect.right = it }

    /**
     * Retarget a live spring without resetting its animated value or velocity.
     * setStartValue() is only valid before an animation starts; using it while
     * running can leave rapid candidate changes stuck at the previous target.
     */
    private fun retarget(animation: SpringAnimation, current: Float, target: Float) {
        if (animation.isRunning) {
            animation.animateToFinalPosition(target)
        } else {
            animation.setStartValue(current)
            animation.spring.finalPosition = target
            animation.start()
        }
    }

    fun reset() {
        leftAnim.cancel()
        rightAnim.cancel()
        initialized = false
        lastTargetLeft = Float.NaN
        lastTargetRight = Float.NaN
        rect.setEmpty()
    }

    /** Returns a visual copy of [target], smoothly following horizontal candidate changes. */
    fun update(target: RectF, followWaveTransform: Boolean = false): RectF {
        if (!initialized) {
            initialized = true
            rect.set(target)
            lastTargetLeft = target.left
            lastTargetRight = target.right
            return RectF(rect)
        }

        val targetLeft = target.left
        val targetRight = target.right
        if (followWaveTransform) {
            // The spring-wave animator already moves/scales this candidate. Do not add a second
            // horizontal spring behind it: doing so makes the highlight lag and appear to vanish.
            leftAnim.cancel()
            rightAnim.cancel()
            rect.set(target)
            lastTargetLeft = targetLeft
            lastTargetRight = targetRight
            return RectF(rect)
        }
        val currentCenter = rect.centerX()
        val targetCenter = target.centerX()
        if (abs(targetLeft - lastTargetLeft) > 0.5f || abs(targetRight - lastTargetRight) > 0.5f) {
            lastTargetLeft = targetLeft
            lastTargetRight = targetRight
            val movingRight = targetCenter > currentCenter
            leftAnim.spring.stiffness = if (movingRight) slow else fast
            rightAnim.spring.stiffness = if (movingRight) fast else slow
            retarget(leftAnim, rect.left, targetLeft)
            retarget(rightAnim, rect.right, targetRight)
        }

        // Keep the two independently animated edges ordered and prevent a collapsed frame.
        val minimumWidth = minOf(target.width().coerceAtLeast(1f), 2f)
        if (rect.right - rect.left < minimumWidth) {
            val center = (rect.left + rect.right) * 0.5f
            rect.left = center - minimumWidth * 0.5f
            rect.right = center + minimumWidth * 0.5f
        }
        if (rect.left > rect.right) {
            val center = (rect.left + rect.right) * 0.5f
            rect.left = center - minimumWidth * 0.5f
            rect.right = center + minimumWidth * 0.5f
        }
        // Vertical geometry is not animated: candidate row height and insets stay exact.
        rect.top = target.top
        rect.bottom = target.bottom
        return RectF(rect)
    }
}
