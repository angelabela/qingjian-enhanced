package app.qingjian.inputmethod.panel.animation

import android.graphics.Bitmap

/**
 * 统一动画帧：bitmap 始终是一张完整合成画布，不暴露 GIF/APNG/WebP 的局部帧偏移、
 * blending 或 disposal 细节；durationMs 是该帧显示时长。
 */
data class AnimationFrame(
    val bitmap: Bitmap,
    val durationMs: Int,
) {
    init {
        require(durationMs in MIN_FRAME_DURATION_MS..MAX_FRAME_DURATION_MS) {
            "Frame duration must be between $MIN_FRAME_DURATION_MS and $MAX_FRAME_DURATION_MS ms"
        }
    }

    companion object {
        const val MIN_FRAME_DURATION_MS = 1
        const val MAX_FRAME_DURATION_MS = 60_000
    }
}

/**
 * 格式无关的动画序列。所有帧必须与 width/height 相同，且为完整画布；
 * loopCount=0 表示无限循环，其余值表示播放次数。
 *
 * Bitmap 的所有权由创建本序列的解码器/编辑器持有；调用方负责在不再使用时释放。
 */
class AnimationFrameSequence(
    val width: Int,
    val height: Int,
    frames: List<AnimationFrame>,
    val loopCount: Int = 0,
) {
    val frames: List<AnimationFrame> = frames.toList()

    init {
        require(width > 0 && height > 0) { "Animation canvas must have positive dimensions" }
        require(this.frames.isNotEmpty()) { "Animation must contain at least one frame" }
        require(loopCount >= 0) { "Loop count cannot be negative" }
        require(this.frames.all { it.bitmap.width == width && it.bitmap.height == height }) {
            "Every animation frame must be a full-size composited canvas"
        }
    }

    val totalDurationMs: Long
        get() = frames.sumOf { it.durationMs.toLong() }
}
