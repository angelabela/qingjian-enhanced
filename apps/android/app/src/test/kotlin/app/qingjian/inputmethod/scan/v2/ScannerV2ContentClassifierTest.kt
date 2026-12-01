package app.qingjian.inputmethod.scan.v2

import app.qingjian.inputmethod.scan.WifiQrCredentials
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerV2ContentClassifierTest {
    @Test fun classifiesWifiBeforeOtherActions() {
        assertEquals(
            ScannerV2ClassifiedContent.Wifi(WifiQrCredentials("Office", "secret", "WPA", false)),
            ScannerV2ContentClassifier.classify("WIFI:T:WPA;S:Office;P:secret;;"),
        )
    }

    @Test fun classifiesUrlsAndAddsHttpsForBareDomains() {
        assertEquals(
            ScannerV2ClassifiedContent.Url("https://example.com/path"),
            ScannerV2ContentClassifier.classify("example.com/path"),
        )
        assertEquals(
            ScannerV2ClassifiedContent.Url("https://example.com"),
            ScannerV2ContentClassifier.classify("https://example.com"),
        )
    }

    @Test fun classifiesVerificationCodesOnlyWithExplicitContext() {
        assertEquals(
            ScannerV2ClassifiedContent.VerificationCode("8542"),
            ScannerV2ContentClassifier.classify("您的验证码是8542"),
        )
        assertTrue(ScannerV2ContentClassifier.classify("订单编号 8542") is ScannerV2ClassifiedContent.Text)
    }

    @Test fun classifiesSingleAndMultiplePhoneNumbers() {
        assertTrue(
            ScannerV2ContentClassifier.classify("13800138000") is ScannerV2ClassifiedContent.Phone
        )
        assertTrue(
            ScannerV2ContentClassifier.classify("13800138000，13900139000") is ScannerV2ClassifiedContent.MultiplePhones
        )
    }

    @Test fun keepsOrdinaryTextAndEmptyPayloadSafe() {
        assertEquals(
            ScannerV2ClassifiedContent.Text("hello scanner"),
            ScannerV2ContentClassifier.classify(" hello scanner "),
        )
        assertEquals(
            ScannerV2ClassifiedContent.Text(""),
            ScannerV2ContentClassifier.classify("  "),
        )
    }
}
