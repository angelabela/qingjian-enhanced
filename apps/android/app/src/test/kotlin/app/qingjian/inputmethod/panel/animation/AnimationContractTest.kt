package app.qingjian.inputmethod.panel.animation

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimationContractTest {
    @Test
    fun defaultOutputOptionsStayWithinImeSafeBudgets() {
        val options = AnimationEncodeOptions()
        assertEquals(82, options.webpQuality)
        assertEquals(600, options.maxFrameCount)
        assertEquals(2_097_152L, options.maxCanvasPixels)
        assertEquals(64L * 1024L * 1024L, options.maxTotalFrameBytes)
        assertEquals(32 * 1024 * 1024, options.maxOutputBytes)
    }

    @Test
    fun rejectsInvalidEncoderOptionsAtConstruction() {
        assertThrows(IllegalArgumentException::class.java) { AnimationEncodeOptions(webpQuality = -1) }
        assertThrows(IllegalArgumentException::class.java) { AnimationEncodeOptions(webpQuality = 101) }
        assertThrows(IllegalArgumentException::class.java) { AnimationEncodeOptions(maxFrameCount = 0) }
        assertThrows(IllegalArgumentException::class.java) { AnimationEncodeOptions(maxCanvasPixels = 0) }
        assertThrows(IllegalArgumentException::class.java) { AnimationEncodeOptions(maxOutputBytes = 0) }
        assertThrows(IllegalArgumentException::class.java) { AnimationEncodeOptions(maxDimension = 4097) }
    }

    @Test
    fun videoSamplingOptionsAcceptRequestedDurationAndFpsRange() {
        for (fps in 1..25) {
            val options = VideoSamplingOptions(durationSeconds = 20, framesPerSecond = fps)
            assertEquals(fps, options.framesPerSecond)
            assertEquals(20, options.durationSeconds)
        }
    }

    @Test
    fun rejectsVideoSamplingOutsideSupportedLimits() {
        assertThrows(IllegalArgumentException::class.java) { VideoSamplingOptions(durationSeconds = 0) }
        for (duration in listOf(21, 60, 120)) {
            assertEquals(duration, VideoSamplingOptions(durationSeconds = duration).durationSeconds)
        }
        assertThrows(IllegalArgumentException::class.java) { VideoSamplingOptions(framesPerSecond = 0) }
        assertThrows(IllegalArgumentException::class.java) { VideoSamplingOptions(framesPerSecond = 26) }
        assertThrows(IllegalArgumentException::class.java) { VideoSamplingOptions(maxDimension = 159) }
        assertThrows(IllegalArgumentException::class.java) { VideoSamplingOptions(endTimeMs = 1, startTimeMs = 1) }
        assertThrows(IllegalArgumentException::class.java) { VideoSamplingOptions(maxTotalFrameBytes = 0) }
    }

    @Test
    fun encoderRegistryExposesAllThreeStableFormatsAndWebpDefault() {
        assertEquals(setOf("animated_webp", "gif", "apng"), AnimationEncoderRegistry.supportedFormats())
        assertEquals("animated_webp", AnimationEncoderRegistry.DEFAULT_FORMAT)
        assertEquals("animated_webp", AnimationEncoderRegistry.encoder("animated_webp").formatId)
        assertEquals("gif", AnimationEncoderRegistry.encoder("gif").formatId)
        assertEquals("apng", AnimationEncoderRegistry.encoder("apng").formatId)
        assertThrows(IllegalArgumentException::class.java) {
            AnimationEncoderRegistry.encoder("unknown")
        }
    }

    @Test
    fun limitedOutputStreamAllowsExactLimitAndRejectsOverflow() {
        val target = ByteArrayOutputStream()
        val limited = LimitedAnimationOutputStream(target, 4)
        limited.write(byteArrayOf(1, 2))
        limited.write(3)
        limited.write(4)
        assertEquals(4, target.size())
        assertThrows(IllegalArgumentException::class.java) { limited.write(5) }
        assertTrue(target.toByteArray().contentEquals(byteArrayOf(1, 2, 3, 4)))
    }
}
