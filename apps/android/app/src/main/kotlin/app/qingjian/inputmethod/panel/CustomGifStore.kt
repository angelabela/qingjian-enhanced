package app.qingjian.inputmethod.panel

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.bumptech.glide.gifencoder.AnimatedGifEncoder
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 本地自定义 GIF 的持久化与离线视频转码核心。
 * 所有重活由调用方放到后台线程；输入法主线程不得直接调用 createFromVideo。
 */
internal object CustomGifStore {
    data class VideoSettings(
        val startMs: Long,
        val endMs: Long,
        val framesPerSecond: Int = 12,
        val width: Int = 240,
        val quality: Int = 60,
    ) {
        fun normalized(durationMs: Long): VideoSettings {
            val start = startMs.coerceIn(0L, durationMs.coerceAtLeast(1L) - 1L)
            val end = endMs.coerceIn(start + 1L, durationMs.coerceAtLeast(start + 1L))
            return copy(
                startMs = start,
                endMs = end,
                framesPerSecond = framesPerSecond.coerceIn(5, 20),
                width = width.coerceIn(160, 360),
                quality = quality.coerceIn(20, 85),
            )
        }
    }

    data class GifItem(val file: File, val bytes: Long, val modifiedAt: Long)

    fun directory(context: Context): File =
        File(context.filesDir, "user/custom-gifs").apply { if (!exists()) mkdirs() }

    fun list(context: Context): List<GifItem> =
        directory(context).listFiles()
            .orEmpty()
            .filter { it.isFile && it.extension.equals("gif", true) && it.length() > 0L }
            .sortedByDescending { it.lastModified() }
            .map { GifItem(it, it.length(), it.lastModified()) }

    /** 导入既有 GIF：复制到应用私有目录，之后不依赖原文件授权。 */
    fun importGif(context: Context, source: Uri): File? {
        val output = File(directory(context), "custom-${UUID.randomUUID()}.gif")
        return try {
            val resolver = context.contentResolver
            resolver.openInputStream(source)?.use { input ->
                FileOutputStream(output).use { target -> input.copyTo(target) }
            } ?: return null
            if (output.length() < 14L || !isGif(output)) {
                output.delete()
                null
            } else output
        } catch (_: Exception) {
            output.delete()
            null
        }
    }

    /** 估算 GIF 文件大小：按帧数、缩放后像素量与画质给出预览值，最终大小以实际编码为准。 */
    fun estimateBytes(durationMs: Long, fps: Int, width: Int, quality: Int): Long {
        val frames = ceil(durationMs.coerceAtLeast(0L) / 1000.0 * fps.coerceIn(5, 20)).toLong().coerceAtMost(180L)
        val side = width.coerceIn(160, 360).toLong()
        val pixels = side * side
        val compressionFactor = (0.025 + quality.coerceIn(20, 85) / 100.0 * 0.075)
        return (frames * pixels * compressionFactor).toLong().coerceAtLeast(1024L)
    }

    /**
     * 使用 MediaMetadataRetriever 按指定区间与帧率抽帧并编码为 GIF。
     * quality 通过量化前缩放与调色板采样策略影响体积；透明视频按 GIF 编码器能力处理为不透明画面。
     */
    fun createFromVideo(
        context: Context,
        source: Uri,
        settings: VideoSettings,
        onProgress: (Int) -> Unit = {},
    ): File? {
        val retriever = MediaMetadataRetriever()
        val output = File(directory(context), "custom-${UUID.randomUUID()}.gif")
        var previous: Bitmap? = null
        try {
            retriever.setDataSource(context, source)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: return null
            val config = settings.normalized(duration)
            val requestedIntervalUs = 1_000_000L / config.framesPerSecond
            val startUs = config.startMs * 1000L
            val endUs = config.endMs * 1000L
            // 限制最多 180 帧；长片段自动降低有效帧率，避免长 GIF 体积失控。
            val requestedFrames = ceil((endUs - startUs).toDouble() / requestedIntervalUs).toInt().coerceAtLeast(1)
            val frameCount = requestedFrames.coerceAtMost(180)
            val sampleIntervalUs = ((endUs - startUs) / frameCount).coerceAtLeast(1L)
            val actualDelayMs = ((config.endMs - config.startMs).toDouble() / frameCount)
                .roundToInt().coerceAtLeast(20)
            FileOutputStream(output).use { stream ->
                val encoder = AnimatedGifEncoder()
                encoder.setRepeat(0)
                encoder.setDelay(actualDelayMs)
                encoder.setQuality((101 - config.quality).coerceIn(16, 81))
                check(encoder.start(stream))
                for (index in 0 until frameCount) {
                    val timeUs = (startUs + index * sampleIntervalUs).coerceAtMost(endUs - 1L)
                    val raw = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                        ?: continue
                    val ratio = config.width.toFloat() / maxOf(raw.width, raw.height).toFloat()
                    val outWidth = (raw.width * ratio).roundToInt().coerceAtLeast(1)
                    val outHeight = (raw.height * ratio).roundToInt().coerceAtLeast(1)
                    val frame = Bitmap.createScaledBitmap(raw, outWidth, outHeight, true)
                    if (frame !== raw) raw.recycle()
                    previous?.recycle()
                    previous = frame
                    check(encoder.addFrame(frame))
                    onProgress(((index + 1) * 100 / frameCount).coerceIn(0, 100))
                }
                check(encoder.finish())
            }
            return output.takeIf { it.isFile && it.length() > 100L } ?: run {
                output.delete()
                null
            }
        } catch (_: Exception) {
            output.delete()
            return null
        } finally {
            previous?.recycle()
            runCatching { retriever.release() }
        }
    }

    private fun isGif(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(6)
            input.read(header) == 6 &&
                (String(header, Charsets.US_ASCII) == "GIF87a" || String(header, Charsets.US_ASCII) == "GIF89a")
        }
    }.getOrDefault(false)
}
