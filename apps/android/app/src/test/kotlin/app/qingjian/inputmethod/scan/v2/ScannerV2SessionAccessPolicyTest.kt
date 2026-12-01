package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerV2SessionAccessPolicyTest {
    @Test
    fun continuesOnlyWhenBothCameraAndOverlayAccessRemainGranted() {
        assertTrue(ScannerV2SessionAccessPolicy.shouldContinue(true, true))
        assertFalse(ScannerV2SessionAccessPolicy.shouldContinue(false, true))
        assertFalse(ScannerV2SessionAccessPolicy.shouldContinue(true, false))
        assertFalse(ScannerV2SessionAccessPolicy.shouldContinue(false, false))
    }
}
