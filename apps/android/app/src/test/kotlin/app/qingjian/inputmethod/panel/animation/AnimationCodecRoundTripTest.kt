package app.qingjian.inputmethod.panel.animation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE)
class AnimationCodecRoundTripTest {
    @Test
    fun allEncodersProduceFilesThatCanBeDecodedAgain() {
        for ((formatId, extension) in listOf(
            GifAnimationEncoder.FORMAT_GIF to "gif",
            AnimatedWebPAnimationEncoder.FORMAT_WEBP to "webp",
            ApngAnimationEncoder.FORMAT_APNG to "png",
        )) {
            val first = solidFrame(Color.RED)
            val second = solidFrame(Color.BLUE)
            val sequence = AnimationFrameSequence(
                width = 16,
                height = 12,
                frames = listOf(
                    AnimationFrame(first, 120),
                    AnimationFrame(second, 230),
                ),
                loopCount = 0,
            )
            val file = Files.createTempFile("qingjian-animation-", ".$extension").toFile()
            try {
                try {
                    file.outputStream().buffered().use { output ->
                        AnimationEncoderRegistry.encode(formatId, sequence, output)
                    }
                } catch (error: Throwable) {
                    System.err.println("Round-trip encoder failure for format=$formatId: ${error.stackTraceToString()}")
                    throw error
                }
                assertTrue("$formatId output should not be empty", file.length() > 0L)

                val decoded = AnimationDecoderRegistry.decode(
                    file,
                    AnimationDecodeOptions(timeoutSeconds = 20),
                )
                try {
                    assertEquals("$formatId width", 16, decoded.width)
                    assertEquals("$formatId height", 12, decoded.height)
                    assertEquals("$formatId frame count", 2, decoded.frames.size)
                    assertEquals("$formatId first frame duration", 120, decoded.frames[0].durationMs)
                    assertEquals("$formatId second frame duration", 230, decoded.frames[1].durationMs)
                } finally {
                    decoded.frames.forEach { it.bitmap.recycle() }
                }
            } finally {
                sequence.frames.forEach { it.bitmap.recycle() }
                file.delete()
            }
        }
    }

    @Test
    fun animatedWebpPreservesTransparentPixelsBetweenFullCanvasFrames() {
        val first = solidFrame(Color.RED)
        val second = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            Canvas(this).drawRect(
                0f,
                0f,
                6f,
                6f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GREEN },
            )
        }
        val sequence = AnimationFrameSequence(
            16,
            12,
            listOf(AnimationFrame(first, 100), AnimationFrame(second, 100)),
            loopCount = 0,
        )
        val file = Files.createTempFile("qingjian-alpha-", ".webp").toFile()
        try {
            try {
                file.outputStream().buffered().use { output ->
                    AnimationEncoderRegistry.encode(
                        AnimatedWebPAnimationEncoder.FORMAT_WEBP,
                        sequence,
                        output,
                    )
                }
            } catch (error: Throwable) {
                System.err.println("Transparent WebP encoder failure: ${error.stackTraceToString()}")
                throw error
            }
            val decoded = AnimationDecoderRegistry.decode(file, AnimationDecodeOptions(timeoutSeconds = 20))
            try {
                assertEquals(2, decoded.frames.size)
                val transparentPixel = decoded.frames[1].bitmap.getPixel(12, 8)
                assertEquals(0, Color.alpha(transparentPixel))
                assertTrue(Color.alpha(decoded.frames[1].bitmap.getPixel(2, 2)) > 0)
            } finally {
                decoded.frames.forEach { it.bitmap.recycle() }
            }
        } finally {
            sequence.frames.forEach { it.bitmap.recycle() }
            file.delete()
        }
    }

    private fun solidFrame(color: Int): Bitmap =
        Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
}
