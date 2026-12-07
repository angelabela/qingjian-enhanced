package app.qingjian.inputmethod.panel.animation

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import java.io.File
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

internal data class VideoFrameTiming(
    val offsetMs: Long,
    val durationMs: Int,
)

/** Evenly distributes frame timestamps and durations across the complete clip. */
internal fun videoFrameTimings(durationMs: Long, frameCount: Int): List<VideoFrameTiming> {
    require(durationMs >= 1L) { "Clip duration must be at least 1 ms" }
    require(frameCount in 1..600 && frameCount.toLong() <= durationMs) {
        "Frame count must be between 1 and min(600, clip duration in ms)"
    }
    return List(frameCount) { index ->
        val start = index.toLong() * durationMs / frameCount
        val end = (index + 1L) * durationMs / frameCount
        VideoFrameTiming(start, (end - start).toInt())
    }
}

data class VideoCropRegion(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    init {
        require(left in 0f..1f && top in 0f..1f && right in 0f..1f && bottom in 0f..1f)
        require(right > left && bottom > top)
    }
}

data class VideoSamplingOptions(
    val durationSeconds: Int = 3,
    val framesPerSecond: Int = 8,
    val maxDimension: Int = 720,
    val maxFrameCount: Int = 600,
    val maxTotalFrameBytes: Long = 64L * 1024L * 1024L,
    val startTimeMs: Long = 0L,
    val endTimeMs: Long = 0L,
    val cropRegion: VideoCropRegion? = null,
) {
    init {
        require(durationSeconds >= 1)
        require(framesPerSecond in 1..25)
        require(maxDimension in 160..720)
        require(maxFrameCount in 1..600)
        require(startTimeMs >= 0L)
        require(endTimeMs >= 0L && (endTimeMs == 0L || endTimeMs > startTimeMs))
        require(maxTotalFrameBytes in 1..(64L * 1024L * 1024L))
    }
}

/** Calculates an aspect-preserving integer canvas that cannot exceed the aggregate bitmap budget. */
internal fun videoFrameCanvasSize(width: Int, height: Int, maxPixels: Long): Pair<Int, Int> {
    require(width > 0 && height > 0 && maxPixels >= 1L)
    val sourcePixels = width.toLong() * height.toLong()
    if (sourcePixels <= maxPixels) return width to height
    val scale = kotlin.math.sqrt(maxPixels.toDouble() / sourcePixels)
    var targetWidth = (width * scale).toInt().coerceAtLeast(1)
    var targetHeight = (height * scale).toInt().coerceAtLeast(1)
    // Integer rounding must never push the final frame sequence over its byte budget.
    while (targetWidth.toLong() * targetHeight.toLong() > maxPixels) {
        if (targetWidth.toDouble() / width >= targetHeight.toDouble() / height) {
            targetWidth = (targetWidth - 1).coerceAtLeast(1)
        } else {
            targetHeight = (targetHeight - 1).coerceAtLeast(1)
        }
    }
    return targetWidth to targetHeight
}

/** Samples a short silent clip into the same full-canvas frame sequence used by GIF/WebP/APNG. */
object VideoFrameSampler {
    @Throws(IOException::class)
    fun decode(file: File, options: VideoSamplingOptions = VideoSamplingOptions(), onProgress: (Int, String) -> Unit = { _, _ -> }): AnimationFrameSequence {
        require(file.isFile) { "Video source file does not exist" }
        require(file.length() <= 64L * 1024L * 1024L) { "Video source exceeds 64 MB" }

        val retriever = MediaMetadataRetriever()
        val frames = ArrayList<AnimationFrame>()
        try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.takeIf { it > 0L }
                ?: throw IOException("Cannot read video duration")
            val clipStartMs = options.startTimeMs.coerceAtMost((durationMs - 1L).coerceAtLeast(0L))
            val requestedEndMs = if (options.endTimeMs > options.startTimeMs) options.endTimeMs else clipStartMs + options.durationSeconds * 1000L
            val clipEndMs = requestedEndMs.coerceIn(clipStartMs + 1L, durationMs)
            val clipDurationMs = clipEndMs - clipStartMs
            // No fixed clip-duration ceiling: distribute the bounded frame budget across
            // the entire user-selected range to keep long clips memory-safe.
            val requestedFrameCount = ceil(clipDurationMs.toDouble() * options.framesPerSecond / 1000.0)
                .toInt().coerceAtLeast(1)
            val frameCount = requestedFrameCount.coerceAtMost(options.maxFrameCount)
            val frameTimings = videoFrameTimings(clipDurationMs, frameCount)
            val decodedFirst = getFrame(retriever, clipStartMs, options.maxDimension)
                ?: throw IOException("Cannot decode the first video frame")
            val firstDecoded = cropFrame(decodedFirst, options.cropRegion)
            // Fit the selected frame count into the IME memory budget by reducing resolution only.
            val maxPixelsPerFrame = (options.maxTotalFrameBytes / 4L / frameCount).coerceAtLeast(1L)
            val (targetWidth, targetHeight) = videoFrameCanvasSize(
                firstDecoded.width, firstDecoded.height, maxPixelsPerFrame,
            )
            val first = if (targetWidth != firstDecoded.width || targetHeight != firstDecoded.height) {
                Bitmap.createScaledBitmap(firstDecoded, targetWidth, targetHeight, true).also {
                    if (it !== firstDecoded) firstDecoded.recycle()
                }
            } else firstDecoded
            val canvasWidth = first.width
            val canvasHeight = first.height
            val effectiveMaxDimension = minOf(options.maxDimension, max(canvasWidth, canvasHeight))
            frames += AnimationFrame(first, frameTimings[0].durationMs)
            onProgress((65 / frameCount).coerceAtLeast(1), "正在提取视频帧")
            for (index in 1 until frameCount) {
                val timeMs = clipStartMs + frameTimings[index].offsetMs.coerceAtMost(clipDurationMs - 1L)
                val decoded = getFrame(retriever, timeMs, effectiveMaxDimension)
                val bitmap = if (decoded != null) cropFrame(decoded, options.cropRegion) else
                    frames.last().bitmap.copy(Bitmap.Config.ARGB_8888, false)
                        ?: throw IOException("Cannot allocate fallback video frame")
                val frameDuration = frameTimings[index].durationMs
                // The first frame may be reduced further to satisfy the aggregate memory
                // budget. Normalize every later frame to that exact canvas size as well.
                frames += AnimationFrame(bitmap, frameDuration)
                if (bitmap.width != canvasWidth || bitmap.height != canvasHeight) {
                    val normalized = Bitmap.createScaledBitmap(bitmap, canvasWidth, canvasHeight, true)
                    if (normalized !== bitmap) bitmap.recycle()
                    frames[frames.lastIndex] = AnimationFrame(normalized, frameDuration)
                }
                onProgress(((index + 1) * 65 / frameCount).coerceIn(1, 65), "正在提取视频帧")
            }
            Log.i("QJ_ANIMATION_SIZE", "video_canvas=${canvasWidth}x${canvasHeight} frames=$frameCount fps=${options.framesPerSecond} requested_max_dimension=${options.maxDimension} clip_ms=$clipDurationMs")
            return AnimationFrameSequence(canvasWidth, canvasHeight, frames, loopCount = 0)
        } catch (error: OutOfMemoryError) {
            frames.forEach { it.bitmap.takeIf { bitmap -> !bitmap.isRecycled }?.recycle() }
            throw IOException("视频帧解码内存不足，请降低帧率或尺寸", error)
        } catch (error: Throwable) {
            frames.forEach { it.bitmap.takeIf { bitmap -> !bitmap.isRecycled }?.recycle() }
            if (error is IOException) throw error
            throw IOException("视频帧采样失败：${error.message ?: error.javaClass.simpleName}", error)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun cropFrame(bitmap: Bitmap, region: VideoCropRegion?): Bitmap {
        if (region == null) return bitmap
        val left = (bitmap.width * region.left).toInt().coerceIn(0, bitmap.width - 1)
        val top = (bitmap.height * region.top).toInt().coerceIn(0, bitmap.height - 1)
        val right = (bitmap.width * region.right).roundToInt().coerceIn(left + 1, bitmap.width)
        val bottom = (bitmap.height * region.bottom).roundToInt().coerceIn(top + 1, bitmap.height)
        val cropped = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
        if (cropped !== bitmap) bitmap.recycle()
        return cropped
    }

    private fun getFrame(
        retriever: MediaMetadataRetriever,
        timeMs: Long,
        maxDimension: Int,
    ): Bitmap? {
        val timeUs = timeMs.coerceAtLeast(0L) * 1000L
        if (Build.VERSION.SDK_INT >= 27) {
            val metadataWidth = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val metadataHeight = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            if (metadataWidth != null && metadataHeight != null && metadataWidth > 0 && metadataHeight > 0) {
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val sourceWidth = if (rotation == 90 || rotation == 270) metadataHeight else metadataWidth
                val sourceHeight = if (rotation == 90 || rotation == 270) metadataWidth else metadataHeight
                val scale = minOf(1f, maxDimension.toFloat() / max(sourceWidth, sourceHeight).toFloat())
                val targetWidth = (sourceWidth * scale).roundToInt().coerceAtLeast(1)
                val targetHeight = (sourceHeight * scale).roundToInt().coerceAtLeast(1)
                return retriever.getScaledFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST,
                    targetWidth,
                    targetHeight,
                )
            }
        }
        val original = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST) ?: return null
        val scale = minOf(1f, maxDimension.toFloat() / max(original.width, original.height).toFloat())
        if (scale >= 1f) return original
        val scaled = Bitmap.createScaledBitmap(
            original,
            (original.width * scale).roundToInt().coerceAtLeast(1),
            (original.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== original) original.recycle()
        return scaled
    }
}
