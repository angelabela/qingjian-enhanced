package app.qingjian.inputmethod.keyboard

import android.graphics.Canvas
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 手指拖动时沿主滑动轴拉伸键帽；另一轴按面积倒数缩小，近似保持二维体积。
 * 只改变绘制矩阵，不修改 KeySlot.bounds、命中区域或输入手势判定。
 */
internal class KeyStretchMotion {
    private var value = 0f
    private var target = 0f
    private var velocity = 0f
    private var axis = 0 // 1 横向，2 纵向
    private var direction = 1f

    fun drag(dx: Float, dy: Float, bounds: RectF, slop: Float) {
        val ax = abs(dx)
        val ay = abs(dy)
        val distance = maxOf(ax, ay)
        if (distance <= slop) {
            target = 0f
            return
        }
        axis = if (ax >= ay) 1 else 2
        val primary = if (axis == 1) ax else ay
        val extent = if (axis == 1) bounds.width() else bounds.height()
        val normalized = (primary - slop) / (extent * 0.42f).coerceAtLeast(1f)
        // 橡皮筋式渐近拉伸：最大 28%，不会随长距离拖动无限放大。
        target = (0.28f * (1f - kotlin.math.exp(-normalized.coerceAtLeast(0f))))
            .coerceIn(0f, 0.28f)
        direction = if ((if (axis == 1) dx else dy) >= 0f) 1f else -1f
    }

    fun release() {
        target = 0f
    }

    fun update(dtInput: Float): Boolean {
        var left = dtInput.coerceIn(0f, 0.032f)
        while (left > 0f) {
            val h = min(left, 1f / 240f)
            val stiffness = if (target == 0f) 330f else 560f
            val damping = if (target == 0f) 17f else 28f
            velocity += (-stiffness * (value - target) - damping * velocity) * h
            value += velocity * h
            left -= h
        }
        if (abs(value - target) < 0.0015f && abs(velocity) < 0.008f) {
            value = target
            velocity = 0f
        }
        return abs(value - target) >= 0.0015f || abs(velocity) >= 0.008f
    }

    fun apply(canvas: Canvas, bounds: RectF) {
        if (value <= 0.001f || axis == 0) return
        val longScale = 1f + value
        val shortScale = 1f / sqrt(longScale) // longScale * shortScale² 不放大面积；二维键帽按主轴补偿
        if (axis == 1) {
            val pivotX = if (direction > 0f) bounds.left else bounds.right
            canvas.scale(longScale, shortScale, pivotX, bounds.centerY())
        } else {
            val pivotY = if (direction > 0f) bounds.top else bounds.bottom
            canvas.scale(shortScale, longScale, bounds.centerX(), pivotY)
        }
    }

    val settled: Boolean get() = target == 0f && abs(value) < 0.0015f && abs(velocity) < 0.008f
}
