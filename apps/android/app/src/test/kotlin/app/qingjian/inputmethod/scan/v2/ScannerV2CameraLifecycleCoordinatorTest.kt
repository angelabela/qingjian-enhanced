package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerV2CameraLifecycleCoordinatorTest {
    private class FakeResources(
        private val failAt: String? = null,
    ) : ScannerV2CameraLifecycleCoordinator.Resources {
        val calls = mutableListOf<String>()
        private fun record(name: String) {
            calls += name
            check(failAt != name) { "simulated $name failure" }
        }
        override fun clearAnalyzer() = record("clearAnalyzer")
        override fun unbindCamera() = record("unbindCamera")
        override fun closeRecognitionClients() = record("closeRecognitionClients")
        override fun shutdownAnalyzerExecutor() = record("shutdownAnalyzerExecutor")
    }

    @Test fun bindingOnlyAcceptsCurrentStartingSession() {
        val resources = FakeResources()
        val coordinator = ScannerV2CameraLifecycleCoordinator(resources)
        val epoch = coordinator.begin()
        assertTrue(coordinator.onCameraBound(epoch))
        assertEquals(ScannerV2CameraLifecycleCoordinator.Phase.BOUND, coordinator.snapshot().phase)
        assertFalse(coordinator.onCameraBound(epoch + 1))
    }

    @Test fun stopReleasesResourcesInSafeOrderExactlyOnce() {
        val resources = FakeResources()
        val coordinator = ScannerV2CameraLifecycleCoordinator(resources)
        coordinator.begin()
        assertTrue(coordinator.stop())
        assertFalse(coordinator.stop())
        assertEquals(
            listOf("clearAnalyzer", "unbindCamera", "closeRecognitionClients", "shutdownAnalyzerExecutor"),
            resources.calls,
        )
        assertEquals(ScannerV2CameraLifecycleCoordinator.Phase.IDLE, coordinator.snapshot().phase)
    }

    @Test fun lateBindFromPreviousSessionCannotBindNewSession() {
        val resources = FakeResources()
        val coordinator = ScannerV2CameraLifecycleCoordinator(resources)
        val oldEpoch = coordinator.begin()
        coordinator.stop()
        val newEpoch = coordinator.begin()
        assertFalse(coordinator.onCameraBound(oldEpoch))
        assertTrue(coordinator.onCameraBound(newEpoch))
    }

    @Test fun bindFailureTearsDownOnlyMatchingStartingSession() {
        val resources = FakeResources()
        val coordinator = ScannerV2CameraLifecycleCoordinator(resources)
        val epoch = coordinator.begin()
        assertFalse(coordinator.onCameraFailure(epoch + 1))
        assertTrue(coordinator.onCameraFailure(epoch))
        assertEquals(ScannerV2CameraLifecycleCoordinator.Phase.IDLE, coordinator.snapshot().phase)
        assertEquals(4, resources.calls.size)
    }

    @Test fun cleanupContinuesWhenOneReleaseStepThrows() {
        val resources = FakeResources(failAt = "unbindCamera")
        val coordinator = ScannerV2CameraLifecycleCoordinator(resources)
        coordinator.begin()
        assertTrue(coordinator.stop())
        assertEquals(
            listOf("clearAnalyzer", "unbindCamera", "closeRecognitionClients", "shutdownAnalyzerExecutor"),
            resources.calls,
        )
    }
}
