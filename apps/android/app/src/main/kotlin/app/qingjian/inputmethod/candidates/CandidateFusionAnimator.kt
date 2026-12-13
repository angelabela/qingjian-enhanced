package app.qingjian.inputmethod.candidates

import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import kotlin.math.roundToInt

/**
 * 稳定器运镜式候选转场：旧词在原位轻柔退场，新词沿同一条平滑轨迹进入。
 * 整个词组作为一个稳定画面移动，不逐字抖动、不改变 Rust 候选命中矩形。
 */
internal class CandidateSteadicamAnimator(private val density: Float) {
    private data class Track(
        var current: String,
        var previous: String?,
        var startedAt: Long,
    ) {
        fun progress(now: Long): Float =
            ((now - startedAt).toFloat() / DURATION_MS).coerceIn(0f, 1f)
    }

    private val tracks = HashMap<Int, Track>()

    data class SelectionTransform(val translateX: Float, val translateY: Float, val scale: Float)

    /** 与 drawCandidate() 完全相同的平移/缩放，供候选选中框同步使用。 */
    fun selectionTransform(index: Int, text: String, now: Long = SystemClock.uptimeMillis()): SelectionTransform? {
        val track = tracks[index] ?: return null
        if (track.current != text) return null
        val raw = track.progress(now)
        if (raw >= 1f) return null
        val progress = raw * raw * (3f - 2f * raw)
        val cameraTravel = (1f - progress) * CAMERA_TRAVEL_DP * density
        val cameraSettle = kotlin.math.sin(progress * Math.PI).toFloat() * CAMERA_SETTLE_DP * density
        val scale = 0.988f + 0.012f * progress
        return SelectionTransform(cameraTravel, -cameraSettle * 0.35f, scale)
    }

    fun update(
        texts: Map<Int, String>,
        @Suppress("UNUSED_PARAMETER") measurePaint: (Int) -> android.graphics.Paint,
        now: Long = SystemClock.uptimeMillis(),
    ) {
        tracks.keys.toList().filter { it !in texts.keys }.forEach(tracks::remove)
        texts.forEach { (index, text) ->
            val track = tracks[index]
            if (track == null) {
                // 首次出现的连续联想候选也要真正入场，不能用已完成的时间戳直接显示。
                tracks[index] = Track(text, null, now)
            } else if (track.current != text) {
                track.previous = track.current
                track.current = text
                track.startedAt = now
            }
        }
    }

    fun drawCandidate(
        canvas: Canvas,
        index: Int,
        text: String,
        rect: RectF,
        role: CandidateTextStyleEngine.Role,
        styles: CandidateTextStyleEngine,
        maxTextWidth: Float,
        now: Long = SystemClock.uptimeMillis(),
    ): Boolean {
        val track = tracks[index] ?: return false
        if (track.current != text || rect.isEmpty) return false

        val raw = track.progress(now)
        // smoothstep 模拟稳定器平滑跟随：起步、减速均连续，不产生突然位移。
        val progress = raw * raw * (3f - 2f * raw)
        val cameraTravel = (1f - progress) * CAMERA_TRAVEL_DP * density
        val cameraSettle = kotlin.math.sin(progress * Math.PI).toFloat() * CAMERA_SETTLE_DP * density
        val scale = 0.988f + 0.012f * progress

        track.previous?.let { previous ->
            if (raw < 1f) {
                val save = canvas.save()
                canvas.translate(-cameraTravel * 0.32f, cameraSettle)
                canvas.scale(scale, scale, rect.centerX(), rect.centerY())
                styles.drawReplacing(
                    canvas, previous, rect, role, eraseUnderlay = false,
                    alphaMultiplier = (255f * (1f - progress)).roundToInt(),
                    maxTextWidth = maxTextWidth,
                    blurRadiusPx = progress * 0.65f * density,
                )
                canvas.restoreToCount(save)
            }
        }

        val save = canvas.save()
        canvas.translate(cameraTravel, -cameraSettle * 0.35f)
        canvas.scale(scale, scale, rect.centerX(), rect.centerY())
        styles.drawReplacing(
            canvas, text, rect, role, eraseUnderlay = false,
            alphaMultiplier = (255f * progress).roundToInt(),
            maxTextWidth = maxTextWidth,
            blurRadiusPx = (1f - progress) * 0.45f * density,
        )
        canvas.restoreToCount(save)
        return true
    }

    fun advance(now: Long = SystemClock.uptimeMillis()): Boolean {
        tracks.values.forEach { track ->
            if (track.progress(now) >= 1f) track.previous = null
        }
        return isRunning(now)
    }

    fun isRunning(now: Long = SystemClock.uptimeMillis()): Boolean =
        tracks.values.any { it.previous != null || it.progress(now) < 1f }

    fun clear() = tracks.clear()

    private companion object {
        const val DURATION_MS = 230L
        const val CAMERA_TRAVEL_DP = 10f
        const val CAMERA_SETTLE_DP = 1.2f
    }
}
