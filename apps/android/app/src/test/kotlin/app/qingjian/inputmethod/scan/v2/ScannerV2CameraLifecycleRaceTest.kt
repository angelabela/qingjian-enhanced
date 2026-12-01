package app.qingjian.inputmethod.scan.v2

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerV2CameraLifecycleRaceTest {
    @Test
    fun staleBindFailureCannotStopTheNextActivation() {
        val resources = RecordingResources()
        val coordinator = ScannerV2CameraLifecycleCoordinator(resources)
        val oldEpoch = coordinator.begin()

        assertTrue(coordinator.stop())
        val currentEpoch = coordinator.begin()

        assertFalse(coordinator.onCameraFailure(oldEpoch))
        assertEquals(
            ScannerV2CameraLifecycleCoordinator.Snapshot(
                ScannerV2CameraLifecycleCoordinator.Phase.STARTING,
                currentEpoch,
            ),
            coordinator.snapshot(),
        )
        assertTrue(coordinator.onCameraBound(currentEpoch))
        assertEquals(4, resources.releaseCalls)
    }

    @Test
    fun newActivationCannotBeginUntilPreviousCleanupHasFinished() {
        val cleanupEntered = CountDownLatch(1)
        val allowCleanupToFinish = CountDownLatch(1)
        val resources = RecordingResources {
            cleanupEntered.countDown()
            check(allowCleanupToFinish.await(10, TimeUnit.SECONDS))
        }
        val coordinator = ScannerV2CameraLifecycleCoordinator(resources)
        coordinator.begin()

        val stopThread = Thread { coordinator.stop() }
        stopThread.start()
        assertTrue("cleanup did not start", cleanupEntered.await(10, TimeUnit.SECONDS))

        var rejectedDuringCleanup = false
        try {
            coordinator.begin()
        } catch (_: IllegalStateException) {
            rejectedDuringCleanup = true
        }
        assertTrue("a new session must not overlap resource teardown", rejectedDuringCleanup)

        allowCleanupToFinish.countDown()
        stopThread.join(10_000)
        assertFalse("stop thread did not finish", stopThread.isAlive)

        val nextEpoch = coordinator.begin()
        assertNotNull(nextEpoch)
        assertEquals(ScannerV2CameraLifecycleCoordinator.Phase.STARTING, coordinator.snapshot().phase)
    }

    private class RecordingResources(
        private val beforeClear: (() -> Unit)? = null,
    ) : ScannerV2CameraLifecycleCoordinator.Resources {
        var releaseCalls = 0
            private set

        override fun clearAnalyzer() {
            beforeClear?.invoke()
            releaseCalls++
        }

        override fun unbindCamera() {
            releaseCalls++
        }

        override fun closeRecognitionClients() {
            releaseCalls++
        }

        override fun shutdownAnalyzerExecutor() {
            releaseCalls++
        }
    }
}
