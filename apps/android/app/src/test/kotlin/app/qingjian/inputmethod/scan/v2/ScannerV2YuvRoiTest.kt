package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class ScannerV2YuvRoiTest {
    @Test fun copiesOnlyRequestedEvenAlignedRoiAsNv21() {
        val y = ScannerV2YuvRoi.Plane(ByteArray(8 * 4) { it.toByte() }, 8, 1)
        val u = ScannerV2YuvRoi.Plane(byteArrayOf(10, 11, 12, 13, 14, 15, 16, 17), 4, 1)
        val v = ScannerV2YuvRoi.Plane(byteArrayOf(20, 21, 22, 23, 24, 25, 26, 27), 4, 1)
        val result = ScannerV2YuvRoi.copyToNv21(
            y, u, v, 8, 4, ScannerV2IntRect(2, 0, 6, 4),
        )
        assertNotNull(result)
        assertEquals(4, result!!.width)
        assertEquals(4, result.height)
        assertArrayEquals(
            byteArrayOf(
                2, 3, 4, 5, 10, 11, 12, 13,
                18, 19, 20, 21, 26, 27, 28, 29,
                21, 11, 22, 12, 23, 13, 24, 14,
            ),
            result.bytes,
        )
    }

    @Test fun rejectsTooSmallOrInvalidRegion() {
        val plane = ScannerV2YuvRoi.Plane(ByteArray(16), 4, 1)
        assertNull(ScannerV2YuvRoi.copyToNv21(
            plane, plane, plane, 4, 4, ScannerV2IntRect(1, 1, 2, 2),
        ))
    }

    @Test fun gateRequiresTwoMatchingFramesAndResetsOnDifferentValue() {
        val gate = ScannerV2BarcodeResultGate()
        assertNull(gate.accept(" https://example.com ", 100))
        assertNull(gate.accept("other", 150))
        assertEquals("other", gate.accept("other", 200))
        assertNull(gate.accept("other", 250))
    }

    @Test fun gateExpiresOldHitsAndIgnoresBlankValues() {
        val gate = ScannerV2BarcodeResultGate()
        assertNull(gate.accept("code", 100))
        assertNull(gate.accept("code", 2_000))
        assertNull(gate.accept(" ", 2_010))
        assertNull(gate.accept("code", 2_020))
        assertEquals("code", gate.accept("code", 2_030))
    }
}
