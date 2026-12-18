package app.qingjian.inputmethod.panel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/** 双端选取时间轴；仅保留起始点和结束点，播放位置不再显示独立指针。 */
internal class AudioRangeSelectionView(
    context: Context,
    private val trackColor: Int,
    private val selectedColor: Int,
    private val thumbColor: Int,
    private val onRangeChanged: (Long, Long) -> Unit,
) : View(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(4f); strokeCap = Paint.Cap.ROUND; color = trackColor
    }
    private val selected = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(5f); strokeCap = Paint.Cap.ROUND; color = selectedColor
    }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = thumbColor
    }
    private val thumbBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = dp(2f); color = selectedColor
    }
    private var durationMs = 1L
    var startMs: Long = 0L
        private set
    var endMs: Long = 1L
        private set
    private var dragMode = 0 // 1=start, 2=end, 3=move whole range
    private var downX = 0f
    private var downStartMs = 0L
    private var downEndMs = 1L

    fun setDuration(duration: Long, reset: Boolean = true) {
        durationMs = duration.coerceAtLeast(1L)
        if (reset) {
            startMs = 0L
            endMs = durationMs
        } else {
            startMs = startMs.coerceIn(0L, durationMs - 1L)
            endMs = endMs.coerceIn(startMs + 1L, durationMs)
        }
        invalidate()
        onRangeChanged(startMs, endMs)
    }

    fun setRange(start: Long, end: Long) {
        startMs = start.coerceIn(0L, durationMs - 1L)
        endMs = end.coerceIn(startMs + 1L, durationMs)
        invalidate()
        onRangeChanged(startMs, endMs)
    }

    private fun trackLeft() = paddingLeft + dp(12f)
    private fun trackRight() = (width - paddingRight - dp(12f)).coerceAtLeast(trackLeft() + 1f)
    private fun xFor(value: Long): Float =
        trackLeft() + (trackRight() - trackLeft()) * value.toFloat() / durationMs.toFloat()
    private fun valueFor(x: Float): Long =
        (((x - trackLeft()) / (trackRight() - trackLeft())).coerceIn(0f, 1f) * durationMs).toLong()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val y = height / 2f
        val left = trackLeft()
        val right = trackRight()
        val sx = xFor(startMs)
        val ex = xFor(endMs)
        canvas.drawLine(left, y, right, y, track)
        canvas.drawLine(sx, y, ex, y, selected)
        val radius = dp(7f)
        canvas.drawCircle(sx, y, radius, thumb)
        canvas.drawCircle(sx, y, radius, thumbBorder)
        canvas.drawCircle(ex, y, radius, thumb)
        canvas.drawCircle(ex, y, radius, thumbBorder)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downStartMs = startMs
                downEndMs = endMs
                val sx = xFor(startMs)
                val ex = xFor(endMs)
                val radius = dp(17f)
                dragMode = when {
                    abs(event.x - sx) <= radius && abs(event.x - sx) <= abs(event.x - ex) -> 1
                    abs(event.x - ex) <= radius -> 2
                    event.x > sx && event.x < ex -> 3
                    abs(event.x - sx) <= abs(event.x - ex) -> 1
                    else -> 2
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                when (dragMode) {
                    1 -> startMs = valueFor(event.x).coerceIn(0L, endMs - 1L)
                    2 -> endMs = valueFor(event.x).coerceIn(startMs + 1L, durationMs)
                    3 -> {
                        val span = (downEndMs - downStartMs).coerceIn(1L, durationMs)
                        val delta = valueFor(event.x) - valueFor(downX)
                        val movedStart = (downStartMs + delta).coerceIn(0L, durationMs - span)
                        startMs = movedStart
                        endMs = movedStart + span
                    }
                }
                invalidate()
                if (dragMode in 1..3) onRangeChanged(startMs, endMs)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragMode = 0
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return true
    }
}
