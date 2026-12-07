package app.qingjian.inputmethod.panel.animation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimationSamplingTest {
    @Test
    fun videoSamplingDefaultsToHighResolutionCanvas() {
        assertEquals(720, VideoSamplingOptions().maxDimension)
    }

    @Test
    fun keepsEveryFrameWhenFrameCountIsWithinLimit() {
        assertEquals(listOf(0, 1, 2), sampledFrameIndices(frameCount = 3, maxFrameCount = 3))
    }

    @Test
    fun oneFrameLimitNeverReturnsMoreThanOneFrame() {
        assertEquals(listOf(0), sampledFrameIndices(frameCount = 120, maxFrameCount = 1))
    }

    @Test
    fun preservesFirstAndLastFramesWhenSampling() {
        val result = sampledFrameIndices(frameCount = 10, maxFrameCount = 4)
        assertEquals(listOf(0, 3, 6, 9), result)
    }

    @Test
    fun neverExceedsRequestedMaximumForUnevenFrameCounts() {
        for (frameCount in 2..600) {
            for (limit in 1..minOf(frameCount, 25)) {
                val result = sampledFrameIndices(frameCount, limit)
                assertTrue("frameCount=$frameCount limit=$limit size=${result.size}", result.size <= limit)
                assertEquals(0, result.first())
                if (limit >= 2 && frameCount > limit) assertEquals(frameCount - 1, result.last())
                assertEquals(result.size, result.distinct().size)
            }
        }
    }

    @Test
    fun videoCanvasIntegerRoundingNeverExceedsMemoryPixelBudget() {
        val (width, height) = videoFrameCanvasSize(480, 854, maxPixels = 33_554L)
        assertTrue(width.toLong() * height.toLong() <= 33_554L)
        val sourceRatio = 480.0 / 854.0
        val outputRatio = width.toDouble() / height
        assertTrue(kotlin.math.abs(sourceRatio - outputRatio) < 0.01)
    }

    @Test
    fun videoCanvasKeepsOriginalSizeWhenAlreadyWithinBudget() {
        assertEquals(480 to 854, videoFrameCanvasSize(480, 854, 500_000L))
    }

    @Test
    fun cappedVideoSamplingSpansTheEntireClipAndPreservesDuration() {
        val timings = videoFrameTimings(durationMs = 20_000, frameCount = 100)
        assertEquals(100, timings.size)
        assertEquals(0L, timings.first().offsetMs)
        assertEquals(19_800L, timings.last().offsetMs)
        assertEquals(20_000L, timings.last().offsetMs + timings.last().durationMs)
        assertEquals(20_000L, timings.sumOf { it.durationMs.toLong() })
        assertTrue(timings.all { it.durationMs > 0 })
        assertTrue(timings.zipWithNext().all { (a, b) -> b.offsetMs > a.offsetMs })
    }

    @Test
    fun uncappedVideoSamplingKeepsEvenRationalFrameTiming() {
        val timings = videoFrameTimings(durationMs = 3_000, frameCount = 24)
        assertEquals(24, timings.size)
        assertTrue(timings.all { it.durationMs == 125 })
        assertEquals(3_000L, timings.sumOf { it.durationMs.toLong() })
    }

    @Test
    fun oneFrameVideoSamplingCoversTheWholeClip() {
        assertEquals(
            listOf(VideoFrameTiming(offsetMs = 0, durationMs = 20_000)),
            videoFrameTimings(durationMs = 20_000, frameCount = 1),
        )
    }

    @Test
    fun rejectsImpossibleVideoFrameSchedules() {
        assertThrows(IllegalArgumentException::class.java) { videoFrameTimings(0, 1) }
        val longClip = videoFrameTimings(60_000, 600)
        assertEquals(60_000L, longClip.sumOf { it.durationMs.toLong() })
        assertThrows(IllegalArgumentException::class.java) { videoFrameTimings(100, 0) }
        assertThrows(IllegalArgumentException::class.java) { videoFrameTimings(100, 101) }
        assertThrows(IllegalArgumentException::class.java) { videoFrameTimings(20_000, 601) }
    }

    @Test
    fun rejectsInvalidCounts() {
        assertThrows(IllegalArgumentException::class.java) { sampledFrameIndices(0, 1) }
        assertThrows(IllegalArgumentException::class.java) { sampledFrameIndices(1, 0) }
    }
}