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
     * Intersects a transformed floating-point ROI with the ImageProxy crop and
     * rounds outward so edge pixels are not accidentally discarded.
     */
    fun clipRoiToCrop(mapped: ScannerV2FloatRect, crop: ScannerV2IntRect): ScannerV2IntRect? {
        if (crop.right <= crop.left || crop.bottom <= crop.top) return null
        val leftF = max(mapped.left, crop.left.toFloat())
        val topF = max(mapped.top, crop.top.toFloat())
        val rightF = min(mapped.right, crop.right.toFloat())
        val bottomF = min(mapped.bottom, crop.bottom.toFloat())
        if (rightF <= leftF || bottomF <= topF) return null
        val left = floor(leftF).toInt().coerceIn(crop.left, crop.right)
        val top = floor(topF).toInt().coerceIn(crop.top, crop.bottom)
        val right = ceil(rightF).toInt().coerceIn(left, crop.right)
        val bottom = ceil(bottomF).toInt().coerceIn(top, crop.bottom)
        return if (right <= left || bottom <= top) null
        else ScannerV2IntRect(left, top, right, bottom)
    }

    /** Returns the visible scan aperture inside the decorative frame window. */
    fun frameAperture(
        containerWidth: Float, containerHeight: Float,
        horizontalInset: Float, topInset: Float, bottomInset: Float, square: Boolean,
    ): ScannerV2FloatRect {
        require(containerWidth > 0f && containerHeight > 0f)
        require(horizontalInset >= 0f && topInset >= 0f && bottomInset >= 0f)
        var left = horizontalInset
        var top = topInset
        var right = (containerWidth - horizontalInset).coerceAtLeast(left)
        var bottom = (containerHeight - bottomInset).coerceAtLeast(top)
        if (square) {
            val side = min(right - left, bottom - top)
            left = (containerWidth - side) / 2f
            right = left + side
            bottom = top + side
        }
        return ScannerV2FloatRect(left, top, right, bottom)
    }

    /** Maps preview coordinates to image pixels, accounting for scale, rotation and optional mirroring. */
    fun mapPreviewRectToImage(
        cropInPreview: ScannerV2FloatRect,
        previewWidth: Int,
        previewHeight: Int,
        imageWidth: Int,
        imageHeight: Int,
        scale: ScannerV2PreviewScale,
        rotationDegrees: Int = 0,
        mirrorHorizontal: Boolean = false,
    ): ScannerV2IntRect {
        require(previewWidth > 0 && previewHeight > 0 && imageWidth > 0 && imageHeight > 0)
        require(rotationDegrees == 0 || rotationDegrees == 90 || rotationDegrees == 180 || rotationDegrees == 270)
        val rotated = rotationDegrees == 90 || rotationDegrees == 270
        val orientedWidth = if (rotated) imageHeight else imageWidth
        val orientedHeight = if (rotated) imageWidth else imageHeight
        val sx = previewWidth.toFloat() / orientedWidth
        val sy = previewHeight.toFloat() / orientedHeight
        val factor = when (scale) {
            ScannerV2PreviewScale.FIT_CENTER -> min(sx, sy)
            ScannerV2PreviewScale.FILL_CENTER -> max(sx, sy)
        }
        val renderedWidth = orientedWidth * factor
        val renderedHeight = orientedHeight * factor
        val offsetX = (previewWidth - renderedWidth) / 2f
        val offsetY = (previewHeight - renderedHeight) / 2f
        var l = ((cropInPreview.left - offsetX) / factor).coerceIn(0f, orientedWidth.toFloat())
        var t = ((cropInPreview.top - offsetY) / factor).coerceIn(0f, orientedHeight.toFloat())
        var r = ((cropInPreview.right - offsetX) / factor).coerceIn(0f, orientedWidth.toFloat())
        var b = ((cropInPreview.bottom - offsetY) / factor).coerceIn(0f, orientedHeight.toFloat())
        if (mirrorHorizontal) {
            val previousLeft = l
            l = orientedWidth - r
            r = orientedWidth - previousLeft
        }
        val corners = listOf(Pair(l, t), Pair(r, t), Pair(l, b), Pair(r, b)).map { (x, y) ->
            when (rotationDegrees) {
                0 -> Pair(x, y)
                90 -> Pair(y, imageHeight - x)
                180 -> Pair(imageWidth - x, imageHeight - y)
                270 -> Pair(imageWidth - y, x)
                else -> error("Rotation was validated")
            }
        }
        val left = floor(corners.minOf { it.first }).toInt().coerceIn(0, imageWidth)
        val top = floor(corners.minOf { it.second }).toInt().coerceIn(0, imageHeight)
        val right = ceil(corners.maxOf { it.first }).toInt().coerceIn(left, imageWidth)
        val bottom = ceil(corners.maxOf { it.second }).toInt().coerceIn(top, imageHeight)
        return ScannerV2IntRect(left, top, right, bottom)
    }
}
