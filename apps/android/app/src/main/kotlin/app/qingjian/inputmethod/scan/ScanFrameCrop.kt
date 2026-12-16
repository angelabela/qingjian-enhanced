package app.qingjian.inputmethod.scan

import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Binary Eye ROI 映射：把 PreviewView 中可见取景框反算到相机原始帧坐标。
 * 坐标映射顺序参考 markusfisch/BinaryEye 的 Mapping.kt（MIT License）。
 */
internal fun ImageProxy.mapViewRoiToImageRect(viewWidth: Int, viewHeight: Int, viewRoi: RectF): Rect? {
    if (width < 2 || height < 2 || viewWidth < 2 || viewHeight < 2 || viewRoi.isEmpty) return null
    val rotation = imageInfo.rotationDegrees
    val uprightWidth = if (rotation == 90 || rotation == 270) height else width
    val uprightHeight = if (rotation == 90 || rotation == 270) width else height
    if (uprightWidth < 1 || uprightHeight < 1) return null
    var coveredWidth = uprightWidth
    var coveredHeight = uprightHeight
    if (viewWidth.toLong() * coveredWidth < viewHeight.toLong() * coveredHeight) {
        coveredWidth = coveredWidth * viewHeight / coveredHeight
        coveredHeight = viewHeight
    } else {
        coveredHeight = coveredHeight * viewWidth / coveredWidth
        coveredWidth = viewWidth
    }
    val left = (viewWidth - coveredWidth) / 2
    val top = (viewHeight - coveredHeight) / 2
    val viewRect = Rect(left, top, left + coveredWidth, top + coveredHeight)
    if (viewRect.width() < 1 || viewRect.height() < 1) return null
    val matrix = Matrix().apply {
        setTranslate(-viewRect.left.toFloat(), -viewRect.top.toFloat())
        postScale(1f / viewRect.width(), 1f / viewRect.height())
        postRotate(-rotation.toFloat(), .5f, .5f)
        postScale(width.toFloat(), height.toFloat())
    }
    val mapped = RectF()
    matrix.mapRect(mapped, RectF(viewRoi))
    val original = cropRect
    // 整数像素边界向 ROI 内侧收缩，避免四舍五入把取景框外的边缘像素纳入识别。
    val l = ceil(mapped.left).toInt().coerceIn(original.left, original.right)
    val t = ceil(mapped.top).toInt().coerceIn(original.top, original.bottom)
    val r = floor(mapped.right).toInt().coerceIn(original.left, original.right)
    val b = floor(mapped.bottom).toInt().coerceIn(original.top, original.bottom)
    if (r - l < 2 || b - t < 2) return null
    return Rect(l, t, r, b)
}

/**
 * 把原始 ImageProxy 坐标中的扫描 ROI 转为 ML Kit InputImage 的旋转后坐标。
 * ML Kit 的 boundingBox 基于完整、已按 rotationDegrees 校正的图像，因此必须在同一坐标系比较。
 */
internal fun ImageProxy.mapImageRectToUpright(region: Rect): RectF? {
    val clipped = Rect(region)
    if (!clipped.intersect(cropRect) || clipped.width() < 2 || clipped.height() < 2) return null
    return when (imageInfo.rotationDegrees) {
        90 -> RectF(
            height - clipped.bottom.toFloat(), clipped.left.toFloat(),
            height - clipped.top.toFloat(), clipped.right.toFloat(),
        )
        180 -> RectF(
            width - clipped.right.toFloat(), height - clipped.bottom.toFloat(),
            width - clipped.left.toFloat(), height - clipped.top.toFloat(),
        )
        270 -> RectF(
            clipped.top.toFloat(), width - clipped.right.toFloat(),
            clipped.bottom.toFloat(), width - clipped.left.toFloat(),
        )
        else -> RectF(clipped)
    }
}

/** 把 ROI 像素复制为紧凑 NV21，ML Kit 备用通道也不会接触取景框外画面。 */
internal fun ImageProxy.toCroppedInputImage(region: Rect): InputImage? {
    return runCatching {
    if (format != android.graphics.ImageFormat.YUV_420_888 || planes.size < 3) return null
    val crop = Rect(region)
    if (!crop.intersect(cropRect)) return null
    // 色度平面为 4:2:0；向内对齐，避免把取景框外像素扩入备用识别图。
    crop.left = (crop.left + 1) and -2
    crop.top = (crop.top + 1) and -2
    crop.right = crop.right and -2
    crop.bottom = crop.bottom and -2
    val w = crop.width()
    val h = crop.height()
    if (w < 2 || h < 2) return null
    val yp = planes[0]
    val up = planes[1]
    val vp = planes[2]
    val yb = yp.buffer.duplicate()
    val ub = up.buffer.duplicate()
    val vb = vp.buffer.duplicate()
    val yBase = yb.position()
    val uBase = ub.position()
    val vBase = vb.position()
    val nv21 = ByteArray(w * h + w * h / 2)
    var out = 0
    for (row in 0 until h) {
        val start = yBase + (crop.top + row) * yp.rowStride + crop.left * yp.pixelStride
        for (col in 0 until w) nv21[out++] = yb.get(start + col * yp.pixelStride)
    }
    for (row in 0 until h / 2) {
        val sourceRow = crop.top / 2 + row
        for (col in 0 until w / 2) {
            val sourceCol = crop.left / 2 + col
            nv21[out++] = vb.get(vBase + sourceRow * vp.rowStride + sourceCol * vp.pixelStride)
            nv21[out++] = ub.get(uBase + sourceRow * up.rowStride + sourceCol * up.pixelStride)
        }
    }
    InputImage.fromByteArray(nv21, w, h, imageInfo.rotationDegrees, InputImage.IMAGE_FORMAT_NV21)
    }.getOrNull()
}
