package app.qingjian.inputmethod.panel.animation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimationSamplingTest {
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
    fun rejectsInvalidCounts() {
        assertThrows(IllegalArgumentException::class.java) { sampledFrameIndices(0, 1) }
        assertThrows(IllegalArgumentException::class.java) { sampledFrameIndices(1, 0) }
    }
}