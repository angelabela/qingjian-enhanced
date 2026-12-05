package app.qingjian.inputmethod.panel.animation

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * End-to-end file conversion boundary used by the custom-animation workspace.
 * Call from a worker thread; the source file is never modified.
 */
object CustomAnimationProcessor {
    fun convert(
        source: File,
        outputDirectory: File,
        formatId: String,
        decodeOptions: AnimationDecodeOptions = AnimationDecodeOptions(),
        encodeOptions: AnimationEncodeOptions = AnimationEncodeOptions(),
    ): File {
        require(source.isFile) { "Animation source file does not exist" }
        require(outputDirectory.isDirectory || outputDirectory.mkdirs()) {
            "Cannot create animation output directory"
        }

        val extension = when (formatId) {
            AnimatedWebPAnimationEncoder.FORMAT_WEBP -> "webp"
            GifAnimationEncoder.FORMAT_GIF -> "gif"
            ApngAnimationEncoder.FORMAT_APNG -> "png"
            else -> throw IllegalArgumentException("Unsupported animation format: $formatId")
        }
        val stem = source.nameWithoutExtension
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .take(48)
            .ifBlank { "animation" }
        val destination = File(outputDirectory, "${stem}_${System.currentTimeMillis()}.$extension")
        val temporary = File(outputDirectory, ".${destination.name}.part")
        var sequence: AnimationFrameSequence? = null

        try {
            val decoded = AnimationDecoderRegistry.decode(source, decodeOptions)
            sequence = decoded
            FileOutputStream(temporary).use { fileOutput ->
                val output = BufferedOutputStream(fileOutput)
                try {
                    AnimationEncoderRegistry.encode(formatId, decoded, output, encodeOptions)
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
            sequence?.frames?.forEach { frame ->
                frame.bitmap.takeIf { !it.isRecycled }?.recycle()
            }
        }
    }
}
