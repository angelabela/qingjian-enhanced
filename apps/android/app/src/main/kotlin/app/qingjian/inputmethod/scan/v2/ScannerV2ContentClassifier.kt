package app.qingjian.inputmethod.scan.v2

import app.qingjian.inputmethod.scan.ScanContent
import app.qingjian.inputmethod.scan.WifiQrCredentials
import java.net.URI

/** A typed, privacy-conscious interpretation of a successfully decoded barcode payload. */
sealed interface ScannerV2ClassifiedContent {
    data class Wifi(val credentials: WifiQrCredentials) : ScannerV2ClassifiedContent
    data class Url(val value: String) : ScannerV2ClassifiedContent
    data class VerificationCode(val value: String) : ScannerV2ClassifiedContent
    data class Phone(val value: String) : ScannerV2ClassifiedContent
    data class MultiplePhones(val values: List<String>) : ScannerV2ClassifiedContent
    data class Text(val value: String) : ScannerV2ClassifiedContent
}

/**
 * Reuses the established V1 content rules without changing V1 UI or dispatch behavior.
 * Wi-Fi payloads are classified first and must never be exposed as ordinary text by callers.
 */
object ScannerV2ContentClassifier {
    fun classify(raw: String): ScannerV2ClassifiedContent {
        val value = raw.trim()
        if (value.isEmpty()) return ScannerV2ClassifiedContent.Text("")

        ScanContent.parseWifi(value)?.let { return ScannerV2ClassifiedContent.Wifi(it) }
        ScanContent.extractSmsCode(value)?.let {
            return ScannerV2ClassifiedContent.VerificationCode(it)
        }
        normalizeUrl(value)?.let { return ScannerV2ClassifiedContent.Url(it) }

        val phones = ScanContent.extractPhones(value)
        if (phones.size == 1) return ScannerV2ClassifiedContent.Phone(phones.first())
        if (phones.size > 1) return ScannerV2ClassifiedContent.MultiplePhones(phones)
        return ScannerV2ClassifiedContent.Text(value)
    }

    private fun normalizeUrl(raw: String): String? {
        if (raw.any(Char::isWhitespace)) return null
        val candidate = when {
            raw.startsWith("https://", true) || raw.startsWith("http://", true) -> raw
            DOMAIN.matches(raw) -> "https://$raw"
            else -> return null
        }
        return runCatching { URI(candidate) }.getOrNull()?.takeIf {
            (it.scheme.equals("http", true) || it.scheme.equals("https", true)) &&
                !it.host.isNullOrBlank() &&
                it.rawUserInfo == null &&
                (it.port == -1 || it.port in 1..65535)
        }?.toASCIIString()
    }

    private val DOMAIN = Regex(
        "^(?:www\\.)?(?:[A-Za-z0-9-]+\\.)+[A-Za-z]{2,}(?::\\d+)?(?:/[^\\s]*)?(?:\\?[^\\s]*)?(?:#[^\\s]*)?$"
    )
}
