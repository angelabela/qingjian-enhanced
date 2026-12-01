package app.qingjian.inputmethod.scan.v2

import android.graphics.Rect
import android.graphics.RectF
import androidx.camera.core.ImageProxy
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ExperimentalTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.camera.view.transform.OutputTransform
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Maps the visible PreviewView aperture into the original ImageProxy buffer.
 * Both use cases must belong to the same CameraX UseCaseGroup/ViewPort.
 */
@OptIn(ExperimentalTransform::class)
internal object ScannerV2CameraRoiMapper {
    private val imageTransformFactory = ImageProxyTransformFactory().apply {
        setUsingCropRect(false)
        setUsingRotationDegrees(false)
    }

    fun mapPreviewApertureToImage(
        apertureInPreview: RectF,
        previewOutputTransform: OutputTransform,
        imageProxy: ImageProxy,
    ): Rect? {
        if (apertureInPreview.isEmpty || imageProxy.width <= 0 || imageProxy.height <= 0) return null
        return runCatching {
            val imageOutputTransform = imageTransformFactory.getOutputTransform(imageProxy)
            val mapped = RectF(apertureInPreview)
            CoordinateTransform(previewOutputTransform, imageOutputTransform).mapRect(mapped)
            val crop = imageProxy.cropRect
            if (!mapped.intersect(
                    crop.left.toFloat(), crop.top.toFloat(),
                    crop.right.toFloat(), crop.bottom.toFloat(),
                )
            ) return null
            val left = floor(mapped.left).toInt().coerceIn(crop.left, crop.right)
            val top = floor(mapped.top).toInt().coerceIn(crop.top, crop.bottom)
            val right = ceil(mapped.right).toInt().coerceIn(left, crop.right)
            val bottom = ceil(mapped.bottom).toInt().coerceIn(top, crop.bottom)
            if (right <= left || bottom <= top) null else Rect(left, top, right, bottom)
        }.getOrNull()
    }
}
