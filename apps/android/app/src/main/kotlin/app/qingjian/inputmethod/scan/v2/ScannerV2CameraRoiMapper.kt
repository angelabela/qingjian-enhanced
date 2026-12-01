package app.qingjian.inputmethod.scan.v2

import android.graphics.Rect
import android.graphics.RectF
import androidx.camera.core.ImageProxy
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.TransformExperimental
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.camera.view.transform.OutputTransform

/**
 * Maps the visible PreviewView aperture into the original ImageProxy buffer.
 * Both use cases must belong to the same CameraX UseCaseGroup/ViewPort.
 */
@OptIn(TransformExperimental::class)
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
            val clipped = ScannerV2Geometry.clipRoiToCrop(
                ScannerV2FloatRect(mapped.left, mapped.top, mapped.right, mapped.bottom),
                ScannerV2IntRect(crop.left, crop.top, crop.right, crop.bottom),
            ) ?: return null
            Rect(clipped.left, clipped.top, clipped.right, clipped.bottom)
        }.getOrNull()
    }
}
