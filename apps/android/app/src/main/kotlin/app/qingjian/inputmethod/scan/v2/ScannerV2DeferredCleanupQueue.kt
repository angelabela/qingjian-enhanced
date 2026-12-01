package app.qingjian.inputmethod.scan.v2

/**
 * Holds resources whose release must wait for an in-flight asynchronous task.
 *
 * Callers provide synchronization around enqueue/drain. Keeping this queue
 * separate from the current session's live resource fields prevents an old
 * task from closing resources installed by a newer session.
 */
internal class ScannerV2DeferredCleanupQueue<T> {
    private val pending = mutableListOf<T>()

    fun enqueue(resource: T) {
        pending += resource
    }

    fun drain(): List<T> {
        val resources = pending.toList()
        pending.clear()
        return resources
    }
}
