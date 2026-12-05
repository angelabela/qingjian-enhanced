package app.qingjian.inputmethod.panel.animation

import android.graphics.Bitmap
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream

/**
 * Animated WebP muxer. Android encodes each complete frame as a still WebP bitstream; this class
 * wraps those VP8/VP8L (and optional ALPH) chunks in the standard RIFF animation container.
 * The animation canvas is full-frame, so every ANMF uses no-blend and no-disposal flags.
 */
class AnimatedWebPAnimationEncoder : AnimationEncoder {
    override val formatId: String = FORMAT_WEBP

    override fun encode(
        sequence: AnimationFrameSequence,
        output: OutputStream,
        options: AnimationEncodeOptions,
        onProgress: (Int) -> Unit,
    ) {
        validateAnimationSequence(sequence, options)
        require(sequence.loopCount <= MAX_LOOP_COUNT) {
            "Animated WebP supports at most $MAX_LOOP_COUNT loop repetitions"
        }

        val muxed = LimitedByteArrayOutputStream(options.maxOutputBytes)
        muxed.writeAscii("RIFF")
        muxed.write(byteArrayOf(0, 0, 0, 0))
        muxed.writeAscii("WEBP")
        val hasTransparency = sequence.frames.any { frame -> containsTransparency(frame.bitmap) }
        muxed.writeChunk("VP8X", extendedHeader(sequence.width, sequence.height, hasTransparency))
        muxed.writeChunk("ANIM", animationHeader(sequence.loopCount))

        sequence.frames.forEachIndexed { index, frame ->
            if (frame.durationMs > MAX_FRAME_DURATION_MS) {
                throw IllegalArgumentException("Animated WebP frame duration exceeds 24-bit milliseconds")
            }
            val stillWebp = encodeStillFrame(frame.bitmap, options.webpQuality, options.maxOutputBytes)
            val imageChunks = parseStillWebP(stillWebp)
            val frameData = LimitedByteArrayOutputStream(options.maxOutputBytes)
            frameData.write(frameHeader(sequence.width, sequence.height, frame.durationMs))
            imageChunks.forEach { chunk -> frameData.writeChunk(chunk.first, chunk.second) }
            muxed.writeChunk("ANMF", frameData.toByteArray())
            onProgress(((index + 1) * 100 / sequence.frames.size).coerceIn(0, 100))
        }

        muxed.patchUInt32LittleEndian(4, (muxed.size() - 8).toLong())
        muxed.writeTo(output)
        output.flush()
    }

    private fun encodeStillFrame(bitmap: Bitmap, quality: Int, maxBytes: Int): ByteArray {
        val normalized = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        try {
            normalized.setHasAlpha(true)
            android.graphics.Canvas(normalized).drawBitmap(bitmap, 0f, 0f, null)
            val bytes = LimitedByteArrayOutputStream(maxBytes)
            if (!normalized.compress(Bitmap.CompressFormat.WEBP, quality, bytes)) {
                throw IOException("Android WebP encoder rejected an animation frame")
            }
            return bytes.toByteArray()
        } finally {
            normalized.recycle()
        }
    }

    private fun parseStillWebP(bytes: ByteArray): List<Pair<String, ByteArray>> {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val riff = ByteArray(4)
        input.readFully(riff)
        if (String(riff, Charsets.US_ASCII) != "RIFF") throw IOException("Invalid still WebP RIFF header")
        val riffSize = readUInt32LittleEndian(input)
        if (riffSize + 8L != bytes.size.toLong()) throw IOException("Invalid still WebP RIFF size")
        val webp = ByteArray(4)
        input.readFully(webp)
        if (String(webp, Charsets.US_ASCII) != "WEBP") throw IOException("Invalid still WebP signature")

        val chunks = ArrayList<Pair<String, ByteArray>>()
        var hasBitstream = false
        while (input.available() >= 8) {
            val typeBytes = ByteArray(4)
            input.readFully(typeBytes)
            val type = String(typeBytes, Charsets.US_ASCII)
            val length = readUInt32LittleEndian(input)
            if (length > input.available().toLong() || length > Int.MAX_VALUE) {
                throw IOException("Invalid still WebP chunk length")
            }
            val data = ByteArray(length.toInt())
            input.readFully(data)
            if ((length and 1L) != 0L) {
                if (input.read() < 0) throw IOException("Truncated still WebP padding")
            }
            when (type) {
                "ALPH" -> chunks += type to data
                "VP8 ", "VP8L" -> {
                    if (hasBitstream) throw IOException("Still WebP contains multiple image bitstreams")
                    chunks += type to data
                    hasBitstream = true
                }
                // Strip still-image container and metadata chunks; the animation container owns VP8X.
                else -> Unit
            }
        }
        if (!hasBitstream) throw IOException("Still WebP has no VP8/VP8L image data")
        if (chunks.any { it.first == "VP8L" } && chunks.any { it.first == "ALPH" }) {
            throw IOException("Lossless WebP must not contain a separate ALPH chunk")
        }
        return chunks
    }

    private fun containsTransparency(bitmap: Bitmap): Boolean {
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            if (row.any { (it ushr 24) < 0xff }) return true
        }
        return false
    }

    private fun extendedHeader(width: Int, height: Int, hasTransparency: Boolean): ByteArray =
        ByteArray(10).also {
            it[0] = (0x02 or (if (hasTransparency) 0x10 else 0x00)).toByte() // animation + optional alpha
            putUInt24LittleEndian(it, 4, width - 1)
            putUInt24LittleEndian(it, 7, height - 1)
        }

    private fun animationHeader(loopCount: Int): ByteArray =
        ByteArray(6).also {
            // Transparent BGRA canvas background.
            it[4] = (loopCount and 0xff).toByte()
            it[5] = ((loopCount ushr 8) and 0xff).toByte()
        }

    private fun frameHeader(width: Int, height: Int, durationMs: Int): ByteArray =
        ByteArray(16).also {
            putUInt24LittleEndian(it, 0, 0) // x / 2
            putUInt24LittleEndian(it, 3, 0) // y / 2
            putUInt24LittleEndian(it, 6, width - 1)
            putUInt24LittleEndian(it, 9, height - 1)
            putUInt24LittleEndian(it, 12, durationMs)
            it[15] = 0x02 // no blending (ANMF blend_method=1), no disposal
        }

    private fun readUInt32LittleEndian(input: DataInputStream): Long {
        val b0 = input.readUnsignedByte().toLong()
        val b1 = input.readUnsignedByte().toLong()
        val b2 = input.readUnsignedByte().toLong()
        val b3 = input.readUnsignedByte().toLong()
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun putUInt24LittleEndian(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value and 0xff).toByte()
        target[offset + 1] = ((value ushr 8) and 0xff).toByte()
        target[offset + 2] = ((value ushr 16) and 0xff).toByte()
    }

    private class LimitedByteArrayOutputStream(private val limit: Int) : ByteArrayOutputStream() {
        override fun write(value: Int) {
            ensureCapacityFor(1)
            super.write(value)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            ensureCapacityFor(length)
            super.write(buffer, offset, length)
        }

        fun writeAscii(value: String) = write(value.toByteArray(Charsets.US_ASCII))

        fun writeChunk(type: String, data: ByteArray) {
            writeAscii(type)
            writeUInt32LittleEndian(data.size.toLong())
            write(data)
            if ((data.size and 1) != 0) write(0)
        }

        fun patchUInt32LittleEndian(offset: Int, value: Long) {
            for (index in 0..3) {
                buf[offset + index] = (value ushr (index * 8)).toByte()
            }
        }

        override fun writeTo(output: OutputStream) {
            output.write(buf, 0, count)
        }

        private fun writeUInt32LittleEndian(value: Long) {
            for (index in 0..3) write(((value ushr (index * 8)) and 0xff).toInt())
        }

        private fun ensureCapacityFor(additional: Int) {
            require(additional >= 0 && count.toLong() + additional <= limit.toLong()) {
                "Animated WebP output exceeds ${limit / (1024 * 1024)} MB limit"
            }
        }
    }

    companion object {
        const val FORMAT_WEBP = "animated_webp"
        private const val MAX_LOOP_COUNT = 65_535
        private const val MAX_FRAME_DURATION_MS = 0xFF_FFFF
    }
}
