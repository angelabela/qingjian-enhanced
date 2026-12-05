package app.qingjian.inputmethod.panel.animation

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

data class VideoSamplingOptions(
    val durationSeconds: Int = 3,
    val framesPerSecond: Int = 8,
    val maxDimension: Int = 480,
    val maxFrameCount: Int = 180,
    val maxTotalFrameBytes: Long = 64L * 1024L * 1024L,
) {
    init {
        require(durationSeconds in 1..10)
        require(framesPerSecond in 1..15)
        require(maxDimension in 160..720)
        require(maxFrameCount in 1..180)
        require(maxTotalFrameBytes in 1..(64L * 1024L * 1024L))
    }
}

/** Samples a short silent clip into the same full-canvas frame sequence used by GIF/WebP/APNG. */
object VideoFrameSampler {
    @Throws(IOException::class)
    fun decode(file: File, options: VideoSamplingOptions = VideoSamplingOptions()): AnimationFrameSequence {
        require(file.isFile) { "Video source file does not exist" }
        require(file.length() <= 64L * 1024L * 1024L) { "Video source exceeds 64 MB" }

        val retriever = MediaMetadataRetriever()
        val frames = ArrayList<AnimationFrame>()
        try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.takeIf { it > 0L }
                ?: throw IOException("Cannot read video duration")
            val clipDurationMs = minOf(durationMs, options.durationSeconds * 1000L)
            val frameIntervalMs = max(1, 1000 / options.framesPerSecond)
            val frameCount = ceil(clipDurationMs.toDouble() / frameIntervalMs).toInt()
                .coerceIn(1, options.maxFrameCount)
            val first = getFrame(retriever, 0L, options.maxDimension)
                ?: throw IOException("Cannot decode the first video frame")
            val canvasWidth = first.width
            val canvasHeight = first.height
            val estimatedBytes = canvasWidth.toLong() * canvasHeight.toLong() * 4L * frameCount
            if (estimatedBytes > options.maxTotalFrameBytes) {
                first.recycle()
                throw IOException(
                    "视频帧预计占用 ${estimatedBytes / (1024L * 1024L)} MB，超过 64 MB 限制；请降低帧率或尺寸"
                )
            }

            frames += AnimationFrame(first, frameIntervalMs)
            for (index in 1 until frameCount) {
                val timeMs = minOf(index.toLong() * frameIntervalMs, clipDurationMs - 1L)
                val bitmap = getFrame(retriever, timeMs, options.maxDimension)
                    ?: frames.last().bitmap.copy(Bitmap.Config.ARGB_8888, false)
                    ?: throw IOException("Cannot allocate fallback video frame")
                if (bitmap.width != canvasWidth || bitmap.height != canvasHeight) {
                    bitmap.recycle()
                    throw IOException("Video frame dimensions changed during sampling")
                }
                frames += AnimationFrame(bitmap, frameIntervalMs)
            }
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
