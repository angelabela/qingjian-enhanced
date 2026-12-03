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
 *
 * During the spring-wave text effect the candidate itself already has a physical X/Y transform.
 * In that mode the frame follows the transformed bounds directly instead of adding a second,
 * independent spring which can overshoot past the selected candidate.
 */
internal class SlidingSelectionFrame(
    private val invalidate: () -> Unit,
) {
    private val rect = RectF()
    private var initialized = false
    private var lastTargetLeft = Float.NaN
    private var lastTargetRight = Float.NaN
    private var targetLeft = 0f
    private var targetRight = 0f
    private var targetWidth = 1f

    private val fast = 700f
    private val slow = 520f

    private fun constrainRect() {
        val overshoot = (targetWidth * 0.20f).coerceAtLeast(2f)
        rect.left = rect.left.coerceIn(targetLeft - overshoot, targetLeft + overshoot)
        rect.right = rect.right.coerceIn(targetRight - overshoot, targetRight + overshoot)

        val minWidth = (targetWidth * 0.68f).coerceAtLeast(1f)
        val maxWidth = (targetWidth * 1.32f).coerceAtLeast(minWidth)
        val currentWidth = rect.width()
        if (currentWidth < minWidth || currentWidth > maxWidth) {
            val width = currentWidth.coerceIn(minWidth, maxWidth)
            val center = rect.centerX()
            rect.left = center - width / 2f
            rect.right = center + width / 2f
        }
    }

    private fun spring(onValue: (Float) -> Unit) = SpringAnimation(FloatValueHolder()).apply {
        spring = SpringForce().apply {
            stiffness = fast
            dampingRatio = 0.88f
        }
        setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
        addUpdateListener { _, value, _ ->
            onValue(value)
            constrainRect()
            invalidate()
        }
    }

    private val leftAnim = spring { rect.left = it }
    private val rightAnim = spring { rect.right = it }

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
            targetLeft = target.left
            targetRight = target.right
            targetWidth = target.width().coerceAtLeast(1f)
            lastTargetLeft = target.left
            lastTargetRight = target.right
            return RectF(rect)
        }

        targetWidth = target.width().coerceAtLeast(1f)
        targetLeft = target.left
        targetRight = target.right

        // Wave animation already moves/scales the candidate. Do not stack a second spring on it.
        if (followWaveTransform) {
            leftAnim.cancel()
            rightAnim.cancel()
            rect.set(target)
            lastTargetLeft = target.left
            lastTargetRight = target.right
            return RectF(rect)
        }

        val currentCenter = rect.centerX()
        val targetCenter = target.centerX()
        if (abs(target.left - lastTargetLeft) > 0.5f || abs(target.right - lastTargetRight) > 0.5f) {
            lastTargetLeft = target.left
            lastTargetRight = target.right
            val movingRight = targetCenter > currentCenter
            leftAnim.spring.stiffness = if (movingRight) slow else fast
            rightAnim.spring.stiffness = if (movingRight) fast else slow
            retarget(leftAnim, rect.left, target.left)
            retarget(rightAnim, rect.right, target.right)
        }

        rect.top = target.top
        rect.bottom = target.bottom
        constrainRect()
        return RectF(rect)
    }
}
