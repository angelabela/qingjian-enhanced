package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertEquals
import org.junit.Test

class ScannerV2ResultCardSizingTest {
    @Test fun usesConfiguredCapWhenPreviewIsLarge() {
        assertEquals(168, ScannerV2ResultCardSizing.bodyMaxHeightPx(400, 1f))
    }

    @Test fun reducesBodyHeightForCompactPreview() {
        assertEquals(32, ScannerV2ResultCardSizing.bodyMaxHeightPx(150, 1f))
    }

    @Test fun preservesMinimumScrollableBodyForVerySmallPreview() {
        assertEquals(24, ScannerV2ResultCardSizing.bodyMaxHeightPx(100, 1f))
    }

    @Test fun scalesDimensionsWithDisplayDensity() {
        assertEquals(64, ScannerV2ResultCardSizing.bodyMaxHeightPx(300, 2f))
    }

    @Test fun unknownContainerSizeUsesSafeMaximum() {
        assertEquals(168, ScannerV2ResultCardSizing.bodyMaxHeightPx(0, 1f))
    }
}
