package app.qingjian.inputmethod.panel.animation

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** End-to-end conversion boundary. Source files are never modified; output is atomically finalized. */
object CustomAnimationProcessor {
    fun convert(
        source: File,
        outputDirectory: File,
        formatId: String,
        decodeOptions: AnimationDecodeOptions = AnimationDecodeOptions(),
        encodeOptions: AnimationEncodeOptions = AnimationEncodeOptions(),
    ): File {
        val sequence = AnimationDecoderRegistry.decode(source, decodeOptions)
        return encodeAndSave(sequence, source, outputDirectory, formatId, encodeOptions)
    }

    fun convertVideo(
        source: File,
        outputDirectory: File,
        formatId: String,
        samplingOptions: VideoSamplingOptions = VideoSamplingOptions(),
        encodeOptions: AnimationEncodeOptions = AnimationEncodeOptions(),
    ): File {
        val sequence = VideoFrameSampler.decode(source, samplingOptions)
        return encodeAndSave(sequence, source, outputDirectory, formatId, encodeOptions)
    }

    private fun encodeAndSave(
        sequence: AnimationFrameSequence,
        source: File,
        outputDirectory: File,
        formatId: String,
        encodeOptions: AnimationEncodeOptions,
    ): File {
        require(outputDirectory.isDirectory || outputDirectory.mkdirs()) {
            "Cannot create animation output directory"
        }
        val extension = when (formatId) {
            AnimatedWebPAnimationEncoder.FORMAT_WEBP -> "webp"
            GifAnimationEncoder.FORMAT_GIF -> "gif"
            ApngAnimationEncoder.FORMAT_APNG -> "png"
            else -> {
                recycle(sequence)
                throw IllegalArgumentException("Unsupported animation format: $formatId")
            }
        }
        val stem = source.nameWithoutExtension
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(48)
            .ifBlank { "animation" }
        val destination = File(outputDirectory, "${stem}_${System.currentTimeMillis()}.$extension")
        val temporary = File(outputDirectory, ".${destination.name}.part")

        try {
            FileOutputStream(temporary).use { fileOutput ->
                val output = BufferedOutputStream(fileOutput)
                try {
                    AnimationEncoderRegistry.encode(formatId, sequence, output, encodeOptions)
                    output.flush()
                    fileOutput.fd.sync()
                } finally {
                    output.close()
                }
            }
            if (!temporary.isFile || temporary.length() <= 0L) {
                throw IOException("Animation encoder produced an empty file")
            }
            if (!temporary.renameTo(destination)) {
                throw IOException("Could not finalize converted animation")
            }
            return destination
        } catch (error: Throwable) {
            temporary.delete()
            destination.delete()
            if (error is IOException) throw error
            throw IOException("Could not convert animation: ${error.message ?: error.javaClass.simpleName}", error)
        } finally {
            recycle(sequence)
        }
    }

    private fun recycle(sequence: AnimationFrameSequence) {
        sequence.frames.forEach { frame ->
            frame.bitmap.takeIf { !it.isRecycled }?.recycle()
        }
    }
}
