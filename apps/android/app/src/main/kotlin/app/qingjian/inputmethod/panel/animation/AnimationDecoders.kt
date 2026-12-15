package app.qingjian.inputmethod.panel.animation

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import com.github.penfeizhou.animation.apng.decode.APNGDecoder
import com.github.penfeizhou.animation.decode.FrameSeqDecoder
import com.github.penfeizhou.animation.gif.decode.GifDecoder
import com.github.penfeizhou.animation.loader.FileLoader
import com.github.penfeizhou.animation.webp.decode.WebPDecoder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.roundToInt

data class AnimationDecodeOptions(
    val maxFrameCount: Int = 600,
    val maxCanvasPixels: Long = 2_097_152L,
    val maxTotalFrameBytes: Long = 64L * 1024L * 1024L,
    val maxDimension: Int = 2048,
    val maxSourceBytes: Long = 64L * 1024L * 1024L,
    val timeoutSeconds: Long = 90,
    val sampleExcessFrames: Boolean = false,
    /** Optional smaller output canvas for UI previews; source frames are still decoded safely. */
    val outputMaxDimension: Int? = null,
) {
    init {
        require(maxFrameCount in 1..600)
        require(maxCanvasPixels in 1..4_194_304L)
        require(maxTotalFrameBytes in 1..(128L * 1024L * 1024L))
        require(maxDimension in 1..4096)
        require(maxSourceBytes in 1..(128L * 1024L * 1024L))
        require(timeoutSeconds in 1..300)
        require(outputMaxDimension == null || outputMaxDimension in 1..2048)
    }
}

data class AnimationMetadata(
    val width: Int,
    val height: Int,
    val frameCount: Int,
    val totalDurationMs: Long,
    val loopCount: Int,
)

/** Decodes GIF, Animated WebP, APNG, and still PNG into complete composited canvas frames. */
interface AnimationDecoder {
    fun canDecode(file: File): Boolean

    /** Must run on a worker thread; frame rendering is collected from the decoder's worker. */
    @Throws(IOException::class)
    fun decode(file: File, options: AnimationDecodeOptions = AnimationDecodeOptions(), onProgress: (Int) -> Unit = {}): AnimationFrameSequence
}

object AnimationDecoderRegistry {
    private val decoders: List<AnimationDecoder> = listOf(
        GifSequenceDecoder(),
        WebPSequenceDecoder(),
        ApngSequenceDecoder(),
    )

    fun decoderFor(file: File): AnimationDecoder =
        decoders.firstOrNull { it.canDecode(file) }
            ?: throw IllegalArgumentException("Unsupported animation file: ${file.name}")

    fun decode(file: File, options: AnimationDecodeOptions = AnimationDecodeOptions(), onProgress: (Int) -> Unit = {}): AnimationFrameSequence {
        require(file.isFile) { "Animation source file does not exist" }
        require(file.length() <= options.maxSourceBytes) { "Animation source file is too large" }
        return decoderFor(file).decode(file, options, onProgress)
    }

    /** Reads container timing and dimensions without allocating/rendering every animation frame. */
    fun inspect(file: File): AnimationMetadata {
        require(file.isFile) { "Animation source file does not exist" }
        require(file.length() <= 64L * 1024L * 1024L) { "Animation source file is too large" }
        val decoder = decoderFor(file) as? FrameSequenceDecoderAdapter
            ?: throw IOException("Animation metadata inspection is unavailable")
        return decoder.inspect(file)
    }
}

private abstract class FrameSequenceDecoderAdapter : AnimationDecoder {
    protected abstract fun createDecoder(
        file: File,
        listener: FrameSeqDecoder.RenderListener,
    ): CapturingDecoder

    fun inspect(file: File): AnimationMetadata {
        val listener = object : FrameSeqDecoder.RenderListener {
            override fun onStart() = Unit
            override fun onRender(buffer: ByteBuffer) = Unit
            override fun onEnd() = Unit
        }
        val decoder = createDecoder(file, listener)
        try {
            val (bounds, count) = readDecoderMetadata(decoder)
            if (bounds.width() <= 0 || bounds.height() <= 0 || count <= 0) {
                throw IOException("Animation has no readable frame metadata")
            }
            val duration = (0 until count).sumOf { index ->
                decoder.frame(index)?.frameDuration?.coerceAtLeast(1)?.toLong() ?: 100L
            }
            return AnimationMetadata(bounds.width(), bounds.height(), count, duration.coerceAtLeast(1L),
                decoder.loopCountValue().coerceAtLeast(0))
        } catch (error: Throwable) {
            if (error is IOException) throw error
            throw IOException("Could not inspect animation metadata", error)
        } finally {
            runCatching { decoder.stop() }
        }
    }

    override fun decode(file: File, options: AnimationDecodeOptions, onProgress: (Int) -> Unit): AnimationFrameSequence {
        require(file.isFile) { "Animation source file does not exist" }
        require(file.length() <= options.maxSourceBytes) { "Animation source file is too large" }

        lateinit var decoder: CapturingDecoder
        val latch = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        var sourceFrameWidth = 0
        var sourceFrameHeight = 0
        var frameWidth = 0
        var frameHeight = 0
        var frameCount = 0
        var loopCount = 0
        var durations = IntArray(0)
        var sampledIndices: List<Int> = emptyList()
        val captured = AtomicReference<Array<AnimationFrame?>>(emptyArray())
        val completed = BooleanArray(1)

        val listener = object : FrameSeqDecoder.RenderListener {
            override fun onStart() = Unit

            override fun onRender(buffer: ByteBuffer) {
                try {
                    val sourceIndex = decoder.readFrameIndex()
                    val index = sampledIndices.binarySearch(sourceIndex)
                    if (index < 0) return
                    val target = captured.get()
                    if (index !in target.indices || target[index] != null) return
                    val sourceBitmap = Bitmap.createBitmap(sourceFrameWidth, sourceFrameHeight, Bitmap.Config.ARGB_8888)
                    val pixels = buffer.duplicate()
                    pixels.rewind()
                    sourceBitmap.copyPixelsFromBuffer(pixels)
                    val bitmap = if (frameWidth == sourceFrameWidth && frameHeight == sourceFrameHeight) {
                        sourceBitmap
                    } else {
                        Bitmap.createScaledBitmap(sourceBitmap, frameWidth, frameHeight, true).also {
                            if (it !== sourceBitmap) sourceBitmap.recycle()
                        }
                    }
                    target[index] = AnimationFrame(bitmap, durations[index].coerceAtLeast(1))
                    onProgress((target.count { it != null } * 100 / target.size).coerceIn(0, 100))
                    if (target.all { it != null } && !completed[0]) {
                        completed[0] = true
                        decoder.stop()
                        latch.countDown()
                    }
                } catch (error: Throwable) {
                    failure.compareAndSet(null, error)
                    if (!completed[0]) {
                        completed[0] = true
                        runCatching { decoder.stop() }
                        latch.countDown()
                    }
                }
            }

            override fun onEnd() {
                latch.countDown()
            }
        }

        decoder = createDecoder(file, listener)
        val bounds: Rect = try {
            readDecoderMetadata(decoder).first
        } catch (error: Throwable) {
            runCatching { decoder.stop() }
            throw IOException("Could not read animation header", error)
        }
        sourceFrameWidth = bounds.width()
        sourceFrameHeight = bounds.height()
        frameWidth = sourceFrameWidth
        frameHeight = sourceFrameHeight
        frameCount = readDecoderMetadata(decoder).second
        if (frameWidth <= 0 || frameHeight <= 0 || frameCount <= 0) {
            decoder.stop()
            throw IOException("Animation has no decodable frames")
        }
        if (frameWidth > options.maxDimension || frameHeight > options.maxDimension ||
            frameWidth.toLong() * frameHeight.toLong() > options.maxCanvasPixels
        ) {
            decoder.stop()
            throw IOException("Animation dimensions exceed the safe decoding limit")
        }
        if (frameCount > options.maxFrameCount && !options.sampleExcessFrames) {
            decoder.stop()
            throw IOException("Animation has $frameCount frames; limit is ${options.maxFrameCount}")
        }
        options.outputMaxDimension?.let { targetMax ->
            val scale = minOf(1f, targetMax.toFloat() / maxOf(sourceFrameWidth, sourceFrameHeight).toFloat())
            frameWidth = (sourceFrameWidth * scale).roundToInt().coerceAtLeast(1)
            frameHeight = (sourceFrameHeight * scale).roundToInt().coerceAtLeast(1)
        }
        sampledIndices = sampledFrameIndices(frameCount, options.maxFrameCount)
        val estimatedFrameBytes = frameWidth.toLong() * frameHeight.toLong() * 4L * sampledIndices.size
        if (estimatedFrameBytes > options.maxTotalFrameBytes) {
            decoder.stop()
            throw IOException("Animation frames require ${estimatedFrameBytes / (1024L * 1024L)} MB; memory limit is ${options.maxTotalFrameBytes / (1024L * 1024L)} MB")
        }

        durations = IntArray(sampledIndices.size) { slot ->
            val start = sampledIndices[slot]
            val end = sampledIndices.getOrNull(slot + 1) ?: frameCount
            (start until end).sumOf { index ->
                (decoder.frame(index)?.frameDuration?.coerceAtLeast(1) ?: 100).toLong()
            }.coerceIn(1L, AnimationFrame.MAX_FRAME_DURATION_MS.toLong()).toInt()
        }
        loopCount = decoder.loopCountValue()
        captured.set(arrayOfNulls(sampledIndices.size))

        try {
            decoder.start()
            if (!latch.await(options.timeoutSeconds, TimeUnit.SECONDS)) {
                decoder.stop()
                throw IOException("Animation decoding timed out")
            }
            failure.get()?.let { throw IOException("Animation frame decoding failed", it) }
            val frames = captured.get().mapIndexed { index, frame ->
                frame ?: throw IOException("Animation decoder omitted frame $index")
            }
            return AnimationFrameSequence(frameWidth, frameHeight, frames, loopCount.coerceAtLeast(0))
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            decoder.stop()
            recycleCaptured(captured.get())
            throw IOException("Animation decoding was interrupted", error)
        } catch (error: Throwable) {
            decoder.stop()
            recycleCaptured(captured.get())
            if (error is IOException) throw error
            throw IOException("Animation decoding failed", error)
        }
    }

    /**
     * APNG4Android initializes bounds/frame metadata on its own HandlerThread. Its getBounds()
     * waits with LockSupport.park(), which may return spuriously; retry empty metadata briefly
     * instead of treating a still-initializing decoder as a corrupt/zero-frame animation.
     */
    private fun readDecoderMetadata(decoder: CapturingDecoder): Pair<Rect, Int> {
        val deadline = SystemClock.elapsedRealtime() + 3_000L
        var bounds = decoder.readBounds()
        var count = decoder.readFrameCount()
        while ((bounds.width() <= 0 || bounds.height() <= 0 || count <= 0) &&
            SystemClock.elapsedRealtime() < deadline
        ) {
            SystemClock.sleep(8L)
            bounds = decoder.readBounds()
            count = decoder.readFrameCount()
        }
        return bounds to count
    }

    private fun recycleCaptured(frames: Array<AnimationFrame?>) {
        frames.forEach { frame ->
            frame?.bitmap?.takeIf { !it.isRecycled }?.recycle()
        }
    }
}

private interface CapturingDecoder {
    fun readBounds(): Rect
    fun readFrameCount(): Int
    fun readFrameIndex(): Int
    fun frame(index: Int): com.github.penfeizhou.animation.decode.Frame<*, *>?
    fun loopCountValue(): Int
    fun start()
    fun stop()
}

private class CapturingGifDecoder(file: File, listener: FrameSeqDecoder.RenderListener) :
    GifDecoder(FileLoader(file.absolutePath), listener), CapturingDecoder {
    override fun readBounds(): Rect = getBounds()
    override fun readFrameCount(): Int = getFrameCount()
    override fun readFrameIndex(): Int = getFrameIndex()
    override fun frame(index: Int) = getFrame(index)
    override fun loopCountValue() = getLoopCount()
    override fun start() = super.start()
    override fun stop() = super.stop()
}

private class CapturingWebPDecoder(file: File, listener: FrameSeqDecoder.RenderListener) :
    WebPDecoder(FileLoader(file.absolutePath), listener), CapturingDecoder {
    override fun readBounds(): Rect = getBounds()
    override fun readFrameCount(): Int = getFrameCount()
    override fun readFrameIndex(): Int = getFrameIndex()
    override fun frame(index: Int) = getFrame(index)
    override fun loopCountValue() = getLoopCount()
    override fun start() = super.start()
    override fun stop() = super.stop()
}

private class CapturingApngDecoder(file: File, listener: FrameSeqDecoder.RenderListener) :
    APNGDecoder(FileLoader(file.absolutePath), listener), CapturingDecoder {
    override fun readBounds(): Rect = getBounds()
    override fun readFrameCount(): Int = getFrameCount()
    override fun readFrameIndex(): Int = getFrameIndex()
    override fun frame(index: Int) = getFrame(index)
    override fun loopCountValue() = getLoopCount()
    override fun start() = super.start()
    override fun stop() = super.stop()
}

private class GifSequenceDecoder : FrameSequenceDecoderAdapter() {
    override fun canDecode(file: File): Boolean = file.extension.equals("gif", true) ||
        hasPrefix(file, "GIF8")

    override fun createDecoder(file: File, listener: FrameSeqDecoder.RenderListener): CapturingDecoder =
        CapturingGifDecoder(file, listener)
}

private class WebPSequenceDecoder : FrameSequenceDecoderAdapter() {
    override fun canDecode(file: File): Boolean = file.extension.equals("webp", true) ||
        hasPrefix(file, "RIFF", "WEBP", 12)

    override fun createDecoder(file: File, listener: FrameSeqDecoder.RenderListener): CapturingDecoder =
        CapturingWebPDecoder(file, listener)
}

private class ApngSequenceDecoder : FrameSequenceDecoderAdapter() {
    override fun canDecode(file: File): Boolean = file.extension.equals("png", true) || file.extension.equals("apng", true) ||
        hasPngSignature(file)

    override fun createDecoder(file: File, listener: FrameSeqDecoder.RenderListener): CapturingDecoder =
        CapturingApngDecoder(file, listener)
}

private fun hasPrefix(file: File, first: String, second: String? = null, totalBytes: Int = first.length + (second?.length ?: 0)): Boolean {
    val prefix = readPrefix(file, totalBytes)
    if (prefix.size < totalBytes) return false
    return String(prefix, 0, first.length, Charsets.US_ASCII) == first &&
        (second == null || String(prefix, first.length + 4, second.length, Charsets.US_ASCII) == second)
}

private fun hasPngSignature(file: File): Boolean = readPrefix(file, 8).contentEquals(
    byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a),
)

private fun readPrefix(file: File, size: Int): ByteArray = file.inputStream().use { input ->
    val buffer = ByteArray(size)
    var offset = 0
    while (offset < size) {
        val count = input.read(buffer, offset, size - offset)
        if (count < 0) break
        offset += count
    }
    if (offset == size) buffer else buffer.copyOf(offset)
}

/** Returns at most [maxFrameCount] evenly distributed frame indices, preserving both ends when possible. */
internal fun sampledFrameIndices(frameCount: Int, maxFrameCount: Int): List<Int> {
    require(frameCount > 0) { "frameCount must be positive" }
    require(maxFrameCount > 0) { "maxFrameCount must be positive" }
    if (frameCount <= maxFrameCount) return (0 until frameCount).toList()
    if (maxFrameCount == 1) return listOf(0)
    val step = kotlin.math.ceil((frameCount - 1).toDouble() / (maxFrameCount - 1)).toInt().coerceAtLeast(1)
    return (0 until frameCount step step).toMutableList().apply {
        if (lastOrNull() != frameCount - 1) add(frameCount - 1)
    }.take(maxFrameCount)
}
