package app.qingjian.inputmethod.panel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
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
        val rotationDegrees: Int = 0,
        val cropLeft: Float = 0f,
        val cropTop: Float = 0f,
        val cropRight: Float = 1f,
        val cropBottom: Float = 1f,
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
                rotationDegrees = ((rotationDegrees % 360 + 360) % 360 / 90) * 90,
                cropLeft = cropLeft.coerceIn(0f, 0.95f),
                cropTop = cropTop.coerceIn(0f, 0.95f),
                cropRight = cropRight.coerceIn(cropLeft.coerceIn(0f, 0.95f) + 0.05f, 1f),
                cropBottom = cropBottom.coerceIn(cropTop.coerceIn(0f, 0.95f) + 0.05f, 1f),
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
        var pendingFrame: Bitmap? = null
        var pendingFingerprint = 0L
        var pendingDelayMs = 0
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
                    val cropX = (raw.width * config.cropLeft).roundToInt().coerceIn(0, raw.width - 1)
                    val cropY = (raw.height * config.cropTop).roundToInt().coerceIn(0, raw.height - 1)
                    val cropRight = (raw.width * config.cropRight).roundToInt().coerceIn(cropX + 1, raw.width)
                    val cropBottom = (raw.height * config.cropBottom).roundToInt().coerceIn(cropY + 1, raw.height)
                    val cropped = Bitmap.createBitmap(raw, cropX, cropY, cropRight - cropX, cropBottom - cropY)
                    if (cropped !== raw) raw.recycle()
                    val rotated = if (config.rotationDegrees != 0) {
                        val matrix = Matrix().apply { postRotate(config.rotationDegrees.toFloat()) }
                        Bitmap.createBitmap(cropped, 0, 0, cropped.width, cropped.height, matrix, true).also {
                            if (it !== cropped) cropped.recycle()
                        }
                    } else cropped
                    val ratio = config.width.toFloat() / maxOf(rotated.width, rotated.height).toFloat()
                    val outWidth = (rotated.width * ratio).roundToInt().coerceAtLeast(1)
                    val outHeight = (rotated.height * ratio).roundToInt().coerceAtLeast(1)
                    val frame = Bitmap.createScaledBitmap(rotated, outWidth, outHeight, true)
                    if (frame !== rotated) rotated.recycle()
                    val fingerprint = frameFingerprint(frame)
                    if (pendingFrame != null && fingerprint == pendingFingerprint) {
                        // 连续画面完全相同（采样指纹一致）时不重复写入整帧，只延长上一帧停留时间。
                        pendingDelayMs += actualDelayMs
                        frame.recycle()
                    } else {
                        pendingFrame?.let { held ->
                            encoder.setDelay(pendingDelayMs)
                            check(encoder.addFrame(held))
                            held.recycle()
                        }
                        pendingFrame = frame
                        pendingFingerprint = fingerprint
                        pendingDelayMs = actualDelayMs
                    }
                    onProgress(((index + 1) * 100 / frameCount).coerceIn(0, 100))
                }
                pendingFrame?.let { held ->
                    encoder.setDelay(pendingDelayMs)
                    check(encoder.addFrame(held))
                    held.recycle()
                    pendingFrame = null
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
            pendingFrame?.recycle()
            runCatching { retriever.release() }
        }
    }

    /** 以 8×8 固定网格生成快速指纹，过滤视频抽帧中完全静止的重复帧。 */
    private fun frameFingerprint(bitmap: Bitmap): Long {
        var hash = -0x340d631b7bdddcdbL
        for (y in 0 until 8) {
            val py = ((y + 0.5f) * bitmap.height / 8f).toInt().coerceIn(0, bitmap.height - 1)
            for (x in 0 until 8) {
                val px = ((x + 0.5f) * bitmap.width / 8f).toInt().coerceIn(0, bitmap.width - 1)
                hash = (hash xor bitmap.getPixel(px, py).toLong()) * 0x100000001b3L
            }
        }
        return hash
    }

    private fun isGif(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(6)
            input.read(header) == 6 &&
                (String(header, Charsets.US_ASCII) == "GIF87a" || String(header, Charsets.US_ASCII) == "GIF89a")
        }
    }.getOrDefault(false)
}
