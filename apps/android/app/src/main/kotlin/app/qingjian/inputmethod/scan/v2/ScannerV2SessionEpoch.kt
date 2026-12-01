package app.qingjian.inputmethod.scan.v2

/**
 * Identifies one concrete scanner activation.
 *
 * CameraProvider futures, analyzer frames, and ML Kit tasks can complete after the
 * user closes the scanner. A monotonically increasing token prevents callbacks from
 * an older activation from mutating a later activation's UI or resources.
 *
 * This class is platform-neutral so its concurrency and stale-callback rules can be
 * tested on the JVM before CameraX is connected.
 */
class ScannerV2SessionEpoch {
    private var nextEpoch = 0L
    private var activeEpoch: Long? = null

    @Synchronized
    fun beginSession(): Long {
        check(activeEpoch == null) { "A scanner session is already active" }
        nextEpoch += 1L
        activeEpoch = nextEpoch
        return nextEpoch
    }

    @Synchronized
    fun isCurrent(epoch: Long): Boolean = activeEpoch == epoch

    /**
     * Ends only the matching session. A late completion from an older session
     * cannot accidentally end a newer one.
     */
    @Synchronized
    fun endSession(epoch: Long): Boolean {
        if (activeEpoch != epoch) return false
        activeEpoch = null
        return true
    }

    /** Invalidates the active session immediately; safe to call more than once. */
    @Synchronized
    fun invalidateCurrent(): Long? {
        val previous = activeEpoch
        activeEpoch = null
        return previous
    }
}
