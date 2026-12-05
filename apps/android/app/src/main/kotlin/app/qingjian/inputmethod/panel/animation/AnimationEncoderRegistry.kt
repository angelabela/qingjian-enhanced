package app.qingjian.inputmethod.panel.animation

import java.io.OutputStream

/** Central format dispatch; the custom-animation UI stores these stable format IDs. */
object AnimationEncoderRegistry {
    private val encoders: Map<String, AnimationEncoder> = listOf(
        AnimatedWebPAnimationEncoder(),
        GifAnimationEncoder(),
        ApngAnimationEncoder(),
    ).associateBy { it.formatId }

    const val DEFAULT_FORMAT = AnimatedWebPAnimationEncoder.FORMAT_WEBP

    fun supportedFormats(): Set<String> = encoders.keys

    fun encoder(formatId: String): AnimationEncoder =
        encoders[formatId] ?: throw IllegalArgumentException("Unsupported animation format: $formatId")

    fun encode(
        formatId: String,
        sequence: AnimationFrameSequence,
        output: OutputStream,
        options: AnimationEncodeOptions = AnimationEncodeOptions(),
        onProgress: (Int) -> Unit = {},
    ) {
        encoder(formatId).encode(sequence, output, options, onProgress)
    }
}
