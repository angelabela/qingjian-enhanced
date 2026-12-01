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


    @Test fun rejectsNonWebSchemesAndCredentialBearingUrls() {
        assertEquals(
            ScannerV2ClassifiedContent.Text("javascript:alert(1)"),
            ScannerV2ContentClassifier.classify("javascript:alert(1)"),
        )
        assertEquals(
            ScannerV2ClassifiedContent.Text("https://user:secret@example.com"),
            ScannerV2ContentClassifier.classify("https://user:secret@example.com"),
        )
    }

    @Test fun rejectsInvalidWebPortsAndMalformedHosts() {
        assertTrue(
            ScannerV2ContentClassifier.classify("https://example.com:99999") is ScannerV2ClassifiedContent.Text
        )
        assertTrue(
            ScannerV2ContentClassifier.classify("https://-bad.example") is ScannerV2ClassifiedContent.Text
        )
    }


    @Test fun rejectsInvalidDomainLabelBoundaries() {
        listOf(
            "https://-bad.example",
            "https://bad-.example",
            "https://good..example",
            "https://bad_label.example",
        ).forEach { raw ->
            assertTrue(
                "Expected ordinary text for $raw",
                ScannerV2ContentClassifier.classify(raw) is ScannerV2ClassifiedContent.Text,
            )
        }
    }

    @Test fun acceptsValidSubdomainsAndExplicitPorts() {
        assertEquals(
            ScannerV2ClassifiedContent.Url("https://shop.example.com:8443/item"),
            ScannerV2ContentClassifier.classify("https://shop.example.com:8443/item"),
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
