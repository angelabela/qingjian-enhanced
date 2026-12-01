package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ScannerV2ResultGateEpochTest {
    @Test
    fun staleRecognitionCannotRunAfterInvalidation() {
        val epoch = ScannerV2ResultGateEpoch()
        val taskGeneration = epoch.snapshot()
        epoch.invalidate { }

        var accepted = false
        val result = epoch.runIfCurrent(taskGeneration) {
            accepted = true
            "stale"
        }

        assertNull(result)
        assertFalse(accepted)
    }

    @Test
    fun currentRecognitionCanRunUntilInvalidated() {
        val epoch = ScannerV2ResultGateEpoch()
        val taskGeneration = epoch.snapshot()

        assertEquals("current", epoch.runIfCurrent(taskGeneration) { "current" })
        epoch.invalidate { }
        assertNull(epoch.runIfCurrent(taskGeneration) { "stale" })
    }

    @Test
    fun invalidationCannotInterleaveWithCurrentResultPresentationAction() {
        val epoch = ScannerV2ResultGateEpoch()
        val generation = epoch.snapshot()
        val actionEntered = CountDownLatch(1)
        val releaseAction = CountDownLatch(1)
        val invalidationFinished = CountDownLatch(1)

        val resultThread = Thread {
            epoch.runIfCurrent(generation) {
                actionEntered.countDown()
                check(releaseAction.await(2, TimeUnit.SECONDS))
                "presented"
            }
        }
        resultThread.start()
        assertTrue(actionEntered.await(2, TimeUnit.SECONDS))

        val invalidationThread = Thread {
            epoch.invalidate { }
            invalidationFinished.countDown()
        }
        invalidationThread.start()
        try {
            assertFalse(invalidationFinished.await(100, TimeUnit.MILLISECONDS))
        } finally {
            releaseAction.countDown()
        }

        resultThread.join(2_000)
        invalidationThread.join(2_000)
        assertTrue(invalidationFinished.await(2, TimeUnit.SECONDS))
        assertNull(epoch.runIfCurrent(generation) { "stale" })
    }

    @Test
    fun staleFailureCannotInvalidateNewerGateState() {
        val epoch = ScannerV2ResultGateEpoch()
        val oldGeneration = epoch.snapshot()
        epoch.invalidate { }
        val currentGeneration = epoch.snapshot()

        assertFalse(epoch.invalidateIfCurrent(oldGeneration) { error("must not run") })
        assertEquals(currentGeneration, epoch.snapshot())

        var reset = false
        assertTrue(epoch.invalidateIfCurrent(currentGeneration) { reset = true })
        assertTrue(reset)
        assertEquals(currentGeneration + 1L, epoch.snapshot())
    }
}
