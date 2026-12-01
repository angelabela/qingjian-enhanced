package app.qingjian.inputmethod.scan.v2

import kotlin.math.ceil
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

    fun actionRowHeightPx(
        density: Float,
        scaledDensity: Float,
        textSizeSp: Float = 13f,
        verticalPaddingDp: Int = 12,
        minHeightDp: Int = 48,
    ): Int {
        require(density > 0f)
        require(scaledDensity > 0f)
        val textHeight = (textSizeSp * scaledDensity).roundToInt()
        val paddedHeight = textHeight + (verticalPaddingDp * density).roundToInt()
        return maxOf((minHeightDp * density).roundToInt(), paddedHeight)
    }

    fun reservedChromeDp(density: Float, scaledDensity: Float): Int {
        require(density > 0f)
        val actionHeight = actionRowHeightPx(density, scaledDensity)
        return ceil(actionHeight / density.toDouble()).toInt() + 70
    }
}
