package app.qingjian.inputmethod.scan.v2

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Screen-space rectangle in pixels. Right and bottom are exclusive. */
data class ScannerV2FloatRect(
    val left: Float, val top: Float, val right: Float, val bottom: Float,
) {
    init {
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite())
        require(left <= right && top <= bottom)
    }
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2f
    val centerY get() = (top + bottom) / 2f
    fun intersects(other: ScannerV2FloatRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top
}

data class ScannerV2IntRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width get() = right - left
    val height get() = bottom - top
}

enum class ScannerV2PreviewScale { FIT_CENTER, FILL_CENTER }

/** Pure geometry shared by the overlay and the future CameraX image adapter. */
object ScannerV2Geometry {
    fun clampFrame(
        frame: ScannerV2FloatRect,
        bounds: ScannerV2FloatRect,
        minWidth: Float,
        minHeight: Float,
        maxWidth: Float = bounds.width,
        maxHeight: Float = bounds.height,
    ): ScannerV2FloatRect {
        require(minWidth > 0f && minHeight > 0f && maxWidth > 0f && maxHeight > 0f)
        require(bounds.width > 0f && bounds.height > 0f)
        val minW = min(minWidth, bounds.width)
        val minH = min(minHeight, bounds.height)
        val width = frame.width.coerceIn(minW, min(maxWidth, bounds.width).coerceAtLeast(minW))
        val height = frame.height.coerceIn(minH, min(maxHeight, bounds.height).coerceAtLeast(minH))
        val left = frame.centerX - width / 2f
        val top = frame.centerY - height / 2f
        val x = left.coerceIn(bounds.left, bounds.right - width)
        val y = top.coerceIn(bounds.top, bounds.bottom - height)
        return ScannerV2FloatRect(x, y, x + width, y + height)
    }

    /**
     * Move a frame away from the entry overlay using the nearest non-overlapping
     * placement. If no placement can fit, retain the clamped original position.
     */
    fun avoidOverlay(
        frame: ScannerV2FloatRect,
        overlay: ScannerV2FloatRect,
        bounds: ScannerV2FloatRect,
        gap: Float = 8f,
    ): ScannerV2FloatRect {
        val base = clampFrame(frame, bounds, 1f, 1f)
        if (!base.intersects(overlay)) return base
        val candidates = listOf(
            ScannerV2FloatRect(overlay.left - gap - base.width, base.top, overlay.left - gap, base.top + base.height),
            ScannerV2FloatRect(overlay.right + gap, base.top, overlay.right + gap + base.width, base.top + base.height),
            ScannerV2FloatRect(base.left, overlay.top - gap - base.height, base.left + base.width, overlay.top - gap),
            ScannerV2FloatRect(base.left, overlay.bottom + gap, base.left + base.width, overlay.bottom + gap + base.height),
        ).map { clampFrame(it, bounds, 1f, 1f) }
            .filterNot { it.intersects(overlay) }
        return candidates.minByOrNull {
            val dx = it.left - base.left
            val dy = it.top - base.top
            dx * dx + dy * dy
        } ?: base
    }

    /**
     * Maps a crop rectangle expressed in preview-view coordinates to source image
     * pixels. FIT_CENTER models letterboxing; FILL_CENTER models a center-cropped
     * preview. Dimensions are explicit: no camera/image size is guessed.
     */
    fun mapPreviewRectToImage(
        cropInPreview: ScannerV2FloatRect,
        previewWidth: Int,
        previewHeight: Int,
        imageWidth: Int,
        imageHeight: Int,
        scale: ScannerV2PreviewScale,
    ): ScannerV2IntRect {
        require(previewWidth > 0 && previewHeight > 0 && imageWidth > 0 && imageHeight > 0)
        val sx = previewWidth.toFloat() / imageWidth
        val sy = previewHeight.toFloat() / imageHeight
        val factor = when (scale) {
            ScannerV2PreviewScale.FIT_CENTER -> min(sx, sy)
            ScannerV2PreviewScale.FILL_CENTER -> max(sx, sy)
        }
        val renderedWidth = imageWidth * factor
        val renderedHeight = imageHeight * factor
        val offsetX = (previewWidth - renderedWidth) / 2f
        val offsetY = (previewHeight - renderedHeight) / 2f
        val l = ((cropInPreview.left - offsetX) / factor).coerceIn(0f, imageWidth.toFloat())
        val t = ((cropInPreview.top - offsetY) / factor).coerceIn(0f, imageHeight.toFloat())
        val r = ((cropInPreview.right - offsetX) / factor).coerceIn(0f, imageWidth.toFloat())
        val b = ((cropInPreview.bottom - offsetY) / factor).coerceIn(0f, imageHeight.toFloat())
        val left = floor(min(l, r)).toInt().coerceIn(0, imageWidth)
        val top = floor(min(t, b)).toInt().coerceIn(0, imageHeight)
        val right = ceil(max(l, r)).toInt().coerceIn(left, imageWidth)
        val bottom = ceil(max(t, b)).toInt().coerceIn(top, imageHeight)
        return ScannerV2IntRect(left, top, right, bottom)
    }
}
