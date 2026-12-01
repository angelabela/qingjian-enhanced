package app.qingjian.inputmethod.scan.v2

/**
 * Requires repeated, equivalent OCR text before presenting a result.
 *
 * OCR output often contains line-wrap and whitespace differences between adjacent frames.
 * Normalization is deliberately conservative: it normalizes whitespace only and never changes
 * the recognized characters themselves.
 */
class ScannerV2OcrResultGate(
    private val requiredHits: Int = 2,
    private val windowMillis: Long = 1_800L,
    private val maxCharacters: Int = 4_000,
) {
    init {
        require(requiredHits >= 1)
        require(windowMillis > 0)
        require(maxCharacters >= 1)
    }

    private var lastValue: String? = null
    private var lastAt = Long.MIN_VALUE
    private var hits = 0
    private var emitted = false

    @Synchronized
    fun accept(rawText: String?, nowMillis: Long): String? {
        val normalized = normalize(rawText)
        if (normalized.isEmpty()) {
            reset()
            return null
        }
        if (normalized.length > maxCharacters) {
            reset()
            return null
        }
        if (normalized == lastValue && nowMillis >= lastAt && nowMillis - lastAt <= windowMillis) {
            hits += 1
        } else {
            lastValue = normalized
            hits = 1
            emitted = false
        }
        lastAt = nowMillis
        if (hits >= requiredHits && !emitted) {
            emitted = true
            return normalized
        }
        return null
    }

    @Synchronized
    fun reset() {
        lastValue = null
        lastAt = Long.MIN_VALUE
        hits = 0
        emitted = false
    }

    private fun normalize(rawText: String?): String {
        if (rawText.isNullOrBlank()) return ""
        return rawText
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lineSequence()
            .map { it.replace(Regex("[\\t ]+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()
    }
}
