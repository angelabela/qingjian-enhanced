package app.qingjian.inputmethod.panel.animation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnimationCodecRoundTripInstrumentedTest {
    @Test
    fun allEncodersProduceFilesThatCanBeDecodedAgain() {
        val formats = listOf(
            GifAnimationEncoder.FORMAT_GIF to "gif",
            AnimatedWebPAnimationEncoder.FORMAT_WEBP to "webp",
            ApngAnimationEncoder.FORMAT_APNG to "png",
        )
        formats.forEach { (formatId, extension) ->
            val first = solidFrame(Color.RED)
            val second = solidFrame(Color.BLUE)
            val sequence = AnimationFrameSequence(
                width = 16,
                height = 12,
                frames = listOf(AnimationFrame(first, 120), AnimationFrame(second, 230)),
                loopCount = 0,
            )
            val file = File.createTempFile("qingjian-animation-", ".$extension")
            try {
                file.outputStream().buffered().use { output ->
                    AnimationEncoderRegistry.encode(formatId, sequence, output)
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
                    val firstPixel = decoded.frames[0].bitmap.getPixel(8, 6)
                    val secondPixel = decoded.frames[1].bitmap.getPixel(8, 6)
                    assertTrue("$formatId first frame should contain red pixels", Color.red(firstPixel) > Color.blue(firstPixel) + 100)
                    assertTrue("$formatId second frame should contain blue pixels", Color.blue(secondPixel) > Color.red(secondPixel) + 100)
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
                0f, 0f, 6f, 6f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GREEN },
            )
        }
        val sequence = AnimationFrameSequence(
            16, 12,
            listOf(AnimationFrame(first, 100), AnimationFrame(second, 100)),
            loopCount = 0,
        )
        val file = File.createTempFile("qingjian-alpha-", ".webp")
        try {
            file.outputStream().buffered().use { output ->
                AnimationEncoderRegistry.encode(
                    AnimatedWebPAnimationEncoder.FORMAT_WEBP,
                    sequence,
                    output,
                )
            }
            val header = file.inputStream().use { input -> ByteArray(12).also { input.read(it) } }
            assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
            assertEquals("WEBP", String(header, 8, 4, Charsets.US_ASCII))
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

    @Test
    fun apngPreservesTransparentPixelsOnAFullCanvasFrame() {
        val first = solidFrame(Color.RED)
        val second = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            Canvas(this).drawRect(
                0f, 0f, 6f, 6f,
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.GREEN },
            )
        }
        val sequence = AnimationFrameSequence(
            16, 12,
            listOf(AnimationFrame(first, 100), AnimationFrame(second, 100)),
            loopCount = 0,
        )
        val file = File.createTempFile("qingjian-alpha-", ".png")
        try {
            file.outputStream().buffered().use { output ->
                AnimationEncoderRegistry.encode(ApngAnimationEncoder.FORMAT_APNG, sequence, output)
            }
            val decoded = AnimationDecoderRegistry.decode(file, AnimationDecodeOptions(timeoutSeconds = 20))
            try {
                assertEquals(2, decoded.frames.size)
                assertEquals(0, Color.alpha(decoded.frames[1].bitmap.getPixel(12, 8)))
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
