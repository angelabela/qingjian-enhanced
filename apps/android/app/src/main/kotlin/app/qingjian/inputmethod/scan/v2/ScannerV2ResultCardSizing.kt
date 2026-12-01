package app.qingjian.inputmethod.scan.v2

import kotlin.math.roundToInt

/** Keeps the OCR body scrollable within the available preview-window height. */
object ScannerV2ResultCardSizing {
    fun bodyMaxHeightPx(
        containerHeightPx: Int,
        density: Float,
        maxBodyHeightDp: Int = 168,
        reservedChromeDp: Int = 118,
        minBodyHeightDp: Int = 24,
    ): Int {
        require(density > 0f)
        require(maxBodyHeightDp >= minBodyHeightDp)
        require(reservedChromeDp >= 0)
        val maximum = (maxBodyHeightDp * density).roundToInt()
        if (containerHeightPx <= 0) return maximum
        val minimum = (minBodyHeightDp * density).roundToInt()
        val available = containerHeightPx - (reservedChromeDp * density).roundToInt()
        return minOf(maximum, available.coerceAtLeast(minimum))
    }
}
