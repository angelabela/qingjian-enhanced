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
                21, 11, 22, 12, 25, 15, 26, 16,
            ),
            result.bytes,
        )
    }

    @Test fun honorsInterleavedChromaPixelStrideAndOddRoiEdges() {
        val y = ScannerV2YuvRoi.Plane(ByteArray(4 * 4) { it.toByte() }, 4, 1)
        // Model the common interleaved chroma layout where each plane advances by 2 bytes.
        val u = ScannerV2YuvRoi.Plane(byteArrayOf(10, 0, 11, 0, 12, 0, 13, 0), 4, 2)
        val v = ScannerV2YuvRoi.Plane(byteArrayOf(20, 0, 21, 0, 22, 0, 23, 0), 4, 2)

        val result = ScannerV2YuvRoi.copyToNv21(
            y, u, v, 4, 4, ScannerV2IntRect(1, 1, 3, 3),
        )

        assertNotNull(result)
        // The odd ROI is expanded to even chroma boundaries before conversion.
        assertEquals(4, result!!.width)
        assertEquals(4, result.height)
        assertArrayEquals(
            byteArrayOf(
                0, 1, 2, 3, 4, 5, 6, 7,
                8, 9, 10, 11, 12, 13, 14, 15,
                20, 10, 21, 11, 22, 12, 23, 13,
            ),
            result.bytes,
        )
    }

    @Test fun rejectsPlaneBuffersTooShortForRequestedStride() {
        val y = ScannerV2YuvRoi.Plane(ByteArray(3), 4, 1)
        val chroma = ScannerV2YuvRoi.Plane(ByteArray(4), 2, 1)
        assertNull(ScannerV2YuvRoi.copyToNv21(
            y, chroma, chroma, 4, 4, ScannerV2IntRect(0, 0, 4, 4),
        ))
    }


    @Test fun planeBufferViewUsesCurrentPositionWithoutCopyingOrMutatingSource() {
        val source = java.nio.ByteBuffer.wrap(byteArrayOf(99, 1, 2, 3, 4, 88))
        source.position(1)
        source.limit(5)

        val plane = ScannerV2YuvRoi.plane(source, rowStride = 2, pixelStride = 1)
        val result = ScannerV2YuvRoi.copyToNv21(
            plane,
            ScannerV2YuvRoi.Plane(ByteArray(2), 2, 1),
            ScannerV2YuvRoi.Plane(ByteArray(2), 2, 1),
            imageWidth = 2,
            imageHeight = 2,
            requested = ScannerV2IntRect(0, 0, 2, 2),
        )

        assertEquals(1, source.position())
        assertEquals(5, source.limit())
        assertNotNull(result)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 0, 0), result!!.bytes)
        assertEquals(1, source.position())
        assertEquals(5, source.limit())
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
