package app.qingjian.inputmethod.panel

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/** 播放进度与双端裁剪范围合一的时间轴；白色播放头可拖动，彩色两端手柄用于选择区间。 */
internal class AudioRangeSelectionView(
    context: Context,
    private val trackColor: Int,
    private val selectedColor: Int,
    private val thumbColor: Int,
    private val onRangeChanged: (Long, Long) -> Unit,
    private val onPlayheadChanged: (Long) -> Unit,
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
    private val playheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = dp(2f); strokeCap = Paint.Cap.ROUND; color = android.graphics.Color.WHITE
    }
    private var durationMs = 1L
    var startMs: Long = 0L
        private set
    var endMs: Long = 1L
        private set
    var playheadMs: Long = 0L
        private set
    private var dragMode = 0 // 1=start, 2=end, 3=playhead
    private var downX = 0f

    fun setDuration(duration: Long, reset: Boolean = true) {
        durationMs = duration.coerceAtLeast(1L)
        if (reset) {
            startMs = 0L
            endMs = durationMs
            playheadMs = 0L
        } else {
            startMs = startMs.coerceIn(0L, durationMs - 1L)
            endMs = endMs.coerceIn(startMs + 1L, durationMs)
            playheadMs = playheadMs.coerceIn(0L, durationMs)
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

    fun setPlayhead(position: Long) {
        playheadMs = position.coerceIn(0L, durationMs)
        invalidate()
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
        val px = xFor(playheadMs)
        canvas.drawLine(left, y, right, y, track)
        canvas.drawLine(sx, y, ex, y, selected)
        val radius = dp(7f)
        canvas.drawCircle(sx, y, radius, thumb)
        canvas.drawCircle(sx, y, radius, thumbBorder)
        canvas.drawCircle(ex, y, radius, thumb)
        canvas.drawCircle(ex, y, radius, thumbBorder)
        canvas.drawLine(px, y - dp(10f), px, y + dp(10f), playheadPaint)
        canvas.drawCircle(px, y, dp(3f), playheadPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                val sx = xFor(startMs)
                val ex = xFor(endMs)
                val px = xFor(playheadMs)
                val radius = dp(17f)
                dragMode = when {
                    abs(event.x - sx) <= radius && abs(event.x - sx) <= abs(event.x - ex) -> 1
                    abs(event.x - ex) <= radius -> 2
                    else -> 3
                }
                if (dragMode == 3) {
                    playheadMs = valueFor(downX)
                    onPlayheadChanged(playheadMs)
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val value = valueFor(event.x)
                when (dragMode) {
                    1 -> startMs = value.coerceIn(0L, endMs - 1L)
                    2 -> endMs = value.coerceIn(startMs + 1L, durationMs)
                    3 -> {
                        playheadMs = value
                        onPlayheadChanged(playheadMs)
                    }
                }
                invalidate()
                if (dragMode == 1 || dragMode == 2) onRangeChanged(startMs, endMs)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragMode == 3) {
                    playheadMs = valueFor(event.x)
                    onPlayheadChanged(playheadMs)
                    invalidate()
                }
                dragMode = 0
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return true
    }
}
