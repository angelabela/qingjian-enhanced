package app.qingjian.inputmethod.scan.v2

/**
 * Serializes result-gate access and invalidation across analyzer and ML Kit callback threads.
 *
 * A recognition task captures [snapshot]. If an ROI/mode/session reset happens before that
 * task completes, [runIfCurrent] rejects its late result instead of repopulating a cleared gate.
 */
class ScannerV2ResultGateEpoch {
    private var generation = 0L

    @Synchronized
    fun snapshot(): Long = generation

    @Synchronized
    fun <T> runIfCurrent(expectedGeneration: Long, action: () -> T): T? {
        if (generation != expectedGeneration) return null
        return action()
    }

    @Synchronized
    fun invalidate(action: () -> Unit) {
        generation += 1L
        action()
    }

    @Synchronized
    fun invalidateIfCurrent(expectedGeneration: Long, action: () -> Unit): Boolean {
        if (generation != expectedGeneration) return false
        generation += 1L
        action()
        return true
    }
}
