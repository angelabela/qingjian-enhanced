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
    private val fast = 520f
    private val slow = 240f

    private fun spring(onValue: (Float) -> Unit) = SpringAnimation(FloatValueHolder()).apply {
        spring = SpringForce().apply {
            stiffness = fast
            dampingRatio = SpringForce.DAMPING_RATIO_LOW_BOUNCY
        }
        setMinimumVisibleChange(DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS)
        addUpdateListener { _, value, _ ->
            onValue(value)
            invalidate()
        }
    }

    private val leftAnim = spring { rect.left = it }
    private val rightAnim = spring { rect.right = it }

    fun reset() {
        leftAnim.cancel()
        rightAnim.cancel()
        initialized = false
        lastTargetLeft = Float.NaN
        lastTargetRight = Float.NaN
        rect.setEmpty()
    }

    /** Returns a visual copy of [target], smoothly following horizontal candidate changes. */
    fun update(target: RectF): RectF {
        if (!initialized) {
            initialized = true
            rect.set(target)
            return RectF(rect)
        }

        val targetLeft = target.left
        val targetRight = target.right
        val currentCenter = rect.centerX()
        val targetCenter = target.centerX()
        if (abs(targetLeft - lastTargetLeft) > 0.5f || abs(targetRight - lastTargetRight) > 0.5f) {
            lastTargetLeft = targetLeft
            lastTargetRight = targetRight
            val movingRight = targetCenter > currentCenter
            leftAnim.spring.stiffness = if (movingRight) slow else fast
            rightAnim.spring.stiffness = if (movingRight) fast else slow
            leftAnim.setStartValue(rect.left)
            leftAnim.spring.finalPosition = targetLeft
            rightAnim.setStartValue(rect.right)
            rightAnim.spring.finalPosition = targetRight
            leftAnim.start()
            rightAnim.start()
        }

        // Vertical geometry is not animated: candidate row height and insets stay exact.
        rect.top = target.top
        rect.bottom = target.bottom
        return RectF(rect)
    }
}
