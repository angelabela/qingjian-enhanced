package app.qingjian.inputmethod.panel.animation

import android.graphics.Bitmap
import com.bumptech.glide.gifencoder.AnimatedGifEncoder
import java.io.IOException
import java.io.OutputStream

/**
 * Output constraints shared by animation encoders. They are deliberately conservative because
 * encoding runs in the IME process, which has a much tighter memory budget than a media editor.
 */
data class AnimationEncodeOptions(
    val gifSamplingInterval: Int = DEFAULT_GIF_SAMPLING_INTERVAL,
    val webpQuality: Int = DEFAULT_WEBP_QUALITY,
    val maxOutputBytes: Int = MAX_OUTPUT_BYTES,
    val maxFrameCount: Int = MAX_FRAME_COUNT,
    val maxCanvasPixels: Long = MAX_CANVAS_PIXELS,
    val maxTotalFrameBytes: Long = MAX_TOTAL_FRAME_BYTES,
    val maxDimension: Int = MAX_DIMENSION,
) {
    init {
        require(gifSamplingInterval >= 1) { "GIF sampling interval must be positive" }
        require(webpQuality in 0..100) { "WebP quality must be between 0 and 100" }
        require(maxOutputBytes in 1..HARD_MAX_OUTPUT_BYTES) { "Unsupported output size limit" }
        require(maxFrameCount in 1..HARD_MAX_FRAME_COUNT) { "Unsupported frame limit" }
        require(maxCanvasPixels in 1..HARD_MAX_CANVAS_PIXELS) { "Unsupported canvas pixel limit" }
        require(maxTotalFrameBytes in 1..HARD_MAX_TOTAL_FRAME_BYTES) { "Unsupported total frame memory limit" }
        require(maxDimension in 1..HARD_MAX_DIMENSION) { "Unsupported canvas dimension limit" }
    }

    companion object {
        const val DEFAULT_GIF_SAMPLING_INTERVAL = 10
        const val DEFAULT_WEBP_QUALITY = 82
        const val MAX_OUTPUT_BYTES = 32 * 1024 * 1024
        private const val HARD_MAX_OUTPUT_BYTES = 64 * 1024 * 1024
        const val MAX_FRAME_COUNT = 600
        const val MAX_CANVAS_PIXELS = 2_097_152L
        const val MAX_TOTAL_FRAME_BYTES = 64L * 1024L * 1024L
        const val MAX_DIMENSION = 2048
        private const val HARD_MAX_FRAME_COUNT = 600
        private const val HARD_MAX_CANVAS_PIXELS = 4_194_304L
        private const val HARD_MAX_TOTAL_FRAME_BYTES = 128L * 1024L * 1024L
        private const val HARD_MAX_DIMENSION = 4096
    }
}

/** Encodes a full-canvas, format-neutral frame sequence. The caller retains stream ownership. */
interface AnimationEncoder {
    val formatId: String

    @Throws(IOException::class)
    fun encode(
        sequence: AnimationFrameSequence,
        output: OutputStream,
        options: AnimationEncodeOptions = AnimationEncodeOptions(),
        onProgress: (Int) -> Unit = {},
    )
}

internal fun validateAnimationSequence(
    sequence: AnimationFrameSequence,
    options: AnimationEncodeOptions,
) {
    require(sequence.frames.size <= options.maxFrameCount) {
        "Animation has ${sequence.frames.size} frames; limit is ${options.maxFrameCount}"
    }
    require(sequence.width <= options.maxDimension && sequence.height <= options.maxDimension) {
        "Animation dimensions exceed ${options.maxDimension}px"
    }
    val totalBitmapBytes = sequence.width.toLong() * sequence.height.toLong() * 4L * sequence.frames.size
    require(sequence.width.toLong() * sequence.height.toLong() <= options.maxCanvasPixels) {
        "Animation canvas exceeds ${options.maxCanvasPixels} pixels"
    }
    require(totalBitmapBytes <= options.maxTotalFrameBytes) {
        "Animation frames require ${totalBitmapBytes / (1024L * 1024L)} MB; memory limit is ${options.maxTotalFrameBytes / (1024L * 1024L)} MB"
    }
    sequence.frames.forEachIndexed { index, frame ->
        require(!frame.bitmap.isRecycled) { "Animation frame $index has been recycled" }
    }
}

internal class LimitedAnimationOutputStream(
    private val target: OutputStream,
    private val maxBytes: Int,
) : OutputStream() {
    private var written = 0L

    override fun write(value: Int) {
        ensureCapacity(1)
        target.write(value)
        written++
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        ensureCapacity(length)
        target.write(buffer, offset, length)
        written += length
    }

    override fun flush() = target.flush()

    private fun ensureCapacity(additional: Int) {
        require(additional >= 0 && written + additional <= maxBytes.toLong()) {
            "Animation output exceeds ${maxBytes / (1024 * 1024)} MB limit"
        }
    }
}

/**
 * Adapter for the GIF encoder already shipped with Qingjian.
 *
 * The sequence stores full composited frames, so each frame is written at (0, 0). GIF delays are
 * expressed in 10 ms units; we round to the nearest unit and clamp to the GIF minimum of 10 ms.
 */
class GifAnimationEncoder : AnimationEncoder {
    override val formatId: String = FORMAT_GIF

    override fun encode(
        sequence: AnimationFrameSequence,
        output: OutputStream,
        options: AnimationEncodeOptions,
        onProgress: (Int) -> Unit,
    ) {
        validateSequence(sequence, options)
        val boundedOutput = LimitedAnimationOutputStream(output, options.maxOutputBytes)
        val encoder = AnimatedGifEncoder()
        encoder.setSize(sequence.width, sequence.height)
        encoder.setQuality(options.gifSamplingInterval)
        // The shared model stores total plays; GIF's Netscape field stores repeats after play one.
        when {
            sequence.loopCount == 0 -> encoder.setRepeat(0)
            sequence.loopCount == 1 -> Unit // No loop extension: play once.
            else -> encoder.setRepeat((sequence.loopCount - 1).coerceAtMost(MAX_GIF_LOOP_COUNT))
        }

        var started = false
        var failure: Throwable? = null
        try {
            if (!encoder.start(boundedOutput)) {
                throw IOException("Could not start GIF encoder")
            }
            started = true

            sequence.frames.forEachIndexed { index, frame ->
                if (frame.bitmap.isRecycled) {
                    throw IllegalArgumentException("Animation frame $index has been recycled")
                }
                encoder.setDelay(frame.durationMs.coerceAtLeast(GIF_MIN_FRAME_DELAY_MS))
                if (!encoder.addFrame(frame.bitmap)) {
                    throw IOException("GIF encoder failed on frame $index")
                }
                onProgress(((index + 1) * 100 / sequence.frames.size).coerceIn(0, 100))
            }
        } catch (error: Throwable) {
            failure = error
        } finally {
            if (started && !encoder.finish()) {
                val finishError = IOException("Could not finish GIF output")
                if (failure == null) failure = finishError else failure!!.addSuppressed(finishError)
            }
        }

        failure?.let { throw it }
    }

    private fun validateSequence(
        sequence: AnimationFrameSequence,
        options: AnimationEncodeOptions,
    ) {
        validateAnimationSequence(sequence, options)
        require(sequence.loopCount <= MAX_GIF_LOOP_COUNT) {
            "GIF supports at most $MAX_GIF_LOOP_COUNT loop repetitions"
        }
    }

    companion object {
        const val FORMAT_GIF = "gif"
        private const val GIF_MIN_FRAME_DELAY_MS = 10
        private const val MAX_GIF_LOOP_COUNT = 65_535
    }
}
