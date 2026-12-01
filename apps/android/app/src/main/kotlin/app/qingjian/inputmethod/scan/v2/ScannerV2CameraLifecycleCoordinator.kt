package app.qingjian.inputmethod.scan.v2

/**
 * Platform-neutral lifecycle gate for the future CameraX adapter.
 *
 * It owns ordering and stale-callback rejection only. Android resources remain
 * inside the adapter and are released through [Resources]. No camera is opened
 * by this class.
 */
class ScannerV2CameraLifecycleCoordinator(
    private val resources: Resources,
    private val epochs: ScannerV2SessionEpoch = ScannerV2SessionEpoch(),
) {
    enum class Phase { IDLE, STARTING, BOUND, STOPPING }

    interface Resources {
        /** Stop new frames first, before unbinding the camera use cases. */
        fun clearAnalyzer()
        fun unbindCamera()
        /** Called only after frame delivery has been stopped. */
        fun closeRecognitionClients()
        /** Called last, after no analyzer callback can be submitted. */
        fun shutdownAnalyzerExecutor()
    }

    data class Snapshot(val phase: Phase, val epoch: Long?)

    private var phase = Phase.IDLE
    private var epoch: Long? = null

    @Synchronized
    fun snapshot(): Snapshot = Snapshot(phase, epoch)

    @Synchronized
    fun begin(): Long {
        check(phase == Phase.IDLE) { "Camera lifecycle is not idle" }
        val next = epochs.beginSession()
        epoch = next
        phase = Phase.STARTING
        return next
    }

    @Synchronized
    fun onCameraBound(callbackEpoch: Long): Boolean {
        if (phase != Phase.STARTING || epoch != callbackEpoch || !epochs.isCurrent(callbackEpoch)) {
            return false
        }
        phase = Phase.BOUND
        return true
    }

    /**
     * Stops the current activation. The epoch is invalidated before any
     * potentially slow resource cleanup, so all racing callbacks are stale.
     */
    fun stop(): Boolean = stopMatchingEpoch(expectedEpoch = null)

    /** A bind failure tears down only its own still-starting activation. */
    fun onCameraFailure(callbackEpoch: Long): Boolean =
        stopMatchingEpoch(expectedEpoch = callbackEpoch, requireStarting = true)

    private fun stopMatchingEpoch(
        expectedEpoch: Long?,
        requireStarting: Boolean = false,
    ): Boolean {
        synchronized(this) {
            if (phase == Phase.IDLE || phase == Phase.STOPPING) return false
            val current = epoch ?: return false
            if (expectedEpoch != null && current != expectedEpoch) return false
            if (requireStarting && phase != Phase.STARTING) return false
            phase = Phase.STOPPING
            epochs.endSession(current)
            epoch = null
        }
        releaseResources()
        synchronized(this) { phase = Phase.IDLE }
        return true
    }

    private fun releaseResources() {
        // Keep all cleanup steps independent: one failure must not leak later resources.
        runCatching { resources.clearAnalyzer() }
        runCatching { resources.unbindCamera() }
        runCatching { resources.closeRecognitionClients() }
        runCatching { resources.shutdownAnalyzerExecutor() }
    }
}
