package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertEquals
import org.junit.Test

class ScannerV2DisplayBoundsTest {
    @Test fun clampsOverlayToInsetSafeArea() {
        val bounds = ScannerV2DisplayBounds(left = 24, top = 72, right = 1056, bottom = 2280)
        assertEquals(24, bounds.clampX(-40, 180))
        assertEquals(876, bounds.clampX(1200, 180))
        assertEquals(72, bounds.clampY(-20, 120))
        assertEquals(2160, bounds.clampY(2400, 120))
    }

    @Test fun safeAreaNeverReturnsZeroSizedDimensions() {
        val bounds = ScannerV2DisplayBounds(left = 10, top = 20, right = 10, bottom = 20)
        assertEquals(1, bounds.width)
        assertEquals(1, bounds.height)
        assertEquals(10, bounds.clampX(0, 100))
        assertEquals(20, bounds.clampY(0, 100))
    }

    @Test fun oversizedOverlayIsPinnedToSafeAreaOrigin() {
        val bounds = ScannerV2DisplayBounds(left = 18, top = 44, right = 400, bottom = 800)
        assertEquals(18, bounds.clampX(250, 500))
        assertEquals(44, bounds.clampY(700, 900))
    }
}
