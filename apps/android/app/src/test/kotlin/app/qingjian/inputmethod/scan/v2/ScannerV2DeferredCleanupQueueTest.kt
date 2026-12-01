package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerV2DeferredCleanupQueueTest {
    @Test
    fun drainReturnsOnlyDetachedResourcesAndClearsQueue() {
        val queue = ScannerV2DeferredCleanupQueue<String>()
        queue.enqueue("old barcode")
        queue.enqueue("old OCR")

        assertEquals(listOf("old barcode", "old OCR"), queue.drain())
        assertTrue(queue.drain().isEmpty())
    }

    @Test
    fun resourcesFromMultipleStoppedSessionsAreNotOverwritten() {
        val queue = ScannerV2DeferredCleanupQueue<String>()
        queue.enqueue("session A barcode")
        queue.enqueue("session A OCR")
        queue.enqueue("session B barcode")

        assertEquals(
            listOf("session A barcode", "session A OCR", "session B barcode"),
            queue.drain(),
        )
    }

    @Test
    fun resourcesEnqueuedAfterDrainBelongToNextCleanupBatch() {
        val queue = ScannerV2DeferredCleanupQueue<String>()
        queue.enqueue("session A")
        assertEquals(listOf("session A"), queue.drain())

        queue.enqueue("session B")
        assertEquals(listOf("session B"), queue.drain())
    }
}
