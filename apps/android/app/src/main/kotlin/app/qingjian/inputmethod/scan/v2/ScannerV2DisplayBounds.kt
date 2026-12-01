package app.qingjian.inputmethod.scan.v2

import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowInsets
import android.view.WindowManager

/** Display-space safe area excluding persistent system bars and display cutouts. */
internal data class ScannerV2DisplayBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(1)
    val height: Int get() = (bottom - top).coerceAtLeast(1)

    fun clampX(x: Int, childWidth: Int): Int =
        x.coerceIn(left, (right - childWidth).coerceAtLeast(left))

    fun clampY(y: Int, childHeight: Int): Int =
        y.coerceIn(top, (bottom - childHeight).coerceAtLeast(top))

    companion object {
        fun from(windowManager: WindowManager?, fallback: DisplayMetrics): ScannerV2DisplayBounds {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && windowManager != null) {
                val metrics = windowManager.currentWindowMetrics
                val bounds = metrics.bounds
                val insetTypes = WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(insetTypes)
                val left = bounds.left + insets.left
                val top = bounds.top + insets.top
                val right = (bounds.right - insets.right).coerceAtLeast(left + 1)
                val bottom = (bounds.bottom - insets.bottom).coerceAtLeast(top + 1)
                return ScannerV2DisplayBounds(left, top, right, bottom)
            }
            return ScannerV2DisplayBounds(0, 0, fallback.widthPixels.coerceAtLeast(1), fallback.heightPixels.coerceAtLeast(1))
        }
    }
}
