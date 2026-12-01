package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ScannerV2GeometryTest {
    @Test fun clampKeepsFrameInsideAndRespectsAvailableMinimum() {
        val bounds = ScannerV2FloatRect(0f, 0f, 400f, 800f)
        val result = ScannerV2Geometry.clampFrame(
            ScannerV2FloatRect(360f, 760f, 560f, 960f), bounds,
            minWidth = 220f, minHeight = 150f, maxWidth = 360f, maxHeight = 280f,
        )
        assertEquals(180f, result.left, 0.01f)
        assertEquals(600f, result.top, 0.01f)
        assertEquals(400f, result.right, 0.01f)
        assertEquals(800f, result.bottom, 0.01f)
    }

    @Test fun overlayAvoidanceFindsNonOverlappingPlacement() {
        val bounds = ScannerV2FloatRect(0f, 0f, 500f, 800f)
        val entry = ScannerV2FloatRect(390f, 340f, 490f, 420f)
        val frame = ScannerV2FloatRect(350f, 300f, 480f, 440f)
        val moved = ScannerV2Geometry.avoidOverlay(frame, entry, bounds, gap = 8f)
        assertFalse(moved.intersects(entry))
        assertEquals(252f, moved.left, 0.01f) // nearest valid option is left of the entry
    }

    @Test fun narrowSplitWindowReducesMinimumWithoutClippingFrame() {
        val bounds = ScannerV2FloatRect(0f, 0f, 240f, 420f)
        val result = ScannerV2Geometry.clampFrame(
            ScannerV2FloatRect(18f, 300f, 378f, 580f), bounds,
            minWidth = 220f, minHeight = 150f, maxWidth = 360f, maxHeight = 280f,
        )
        assertEquals(0f, result.left, 0.01f)
        assertEquals(240f, result.right, 0.01f)
        assertEquals(420f, result.bottom, 0.01f)
        assertEquals(240f, result.width, 0.01f)
        assertEquals(280f, result.height, 0.01f)
    }

    @Test fun landscapeShortWindowClampsFrameHeightToAvailableSpace() {
        val bounds = ScannerV2FloatRect(0f, 0f, 800f, 190f)
        val result = ScannerV2Geometry.clampFrame(
            ScannerV2FloatRect(220f, -100f, 580f, 180f), bounds,
            minWidth = 220f, minHeight = 150f, maxWidth = 360f, maxHeight = 280f,
        )
        assertEquals(0f, result.top, 0.01f)
        assertEquals(190f, result.bottom, 0.01f)
        assertEquals(190f, result.height, 0.01f)
    }

    @Test fun enlargedFontInsetsKeepFrameApertureInsideShortWindow() {
        val aperture = ScannerV2Geometry.frameAperture(
            containerWidth = 240f, containerHeight = 180f,
            horizontalInset = 30f, topInset = 60f, bottomInset = 50f, square = false,
        )
        assertEquals(30f, aperture.left, 0.01f)
        assertEquals(60f, aperture.top, 0.01f)
        assertEquals(210f, aperture.right, 0.01f)
        assertEquals(130f, aperture.bottom, 0.01f)
    }

    @Test fun fitCenterMappingRemovesLetterbox() {
        val mapped = ScannerV2Geometry.mapPreviewRectToImage(
            ScannerV2FloatRect(0f, 0f, 200f, 200f),
            previewWidth = 200, previewHeight = 200,
            imageWidth = 400, imageHeight = 200,
            scale = ScannerV2PreviewScale.FIT_CENTER,
        )
        assertEquals(ScannerV2IntRect(0, 0, 400, 200), mapped)
    }

    @Test fun fillCenterMappingAccountsForCenterCrop() {
        val mapped = ScannerV2Geometry.mapPreviewRectToImage(
            ScannerV2FloatRect(0f, 0f, 200f, 200f),
            previewWidth = 200, previewHeight = 200,
            imageWidth = 400, imageHeight = 200,
            scale = ScannerV2PreviewScale.FILL_CENTER,
        )
        assertEquals(ScannerV2IntRect(100, 0, 300, 200), mapped)
    }

    @Test fun mappedRoiIsClampedToImageBounds() {
        val mapped = ScannerV2Geometry.mapPreviewRectToImage(
            ScannerV2FloatRect(-40f, -20f, 260f, 220f),
            previewWidth = 200, previewHeight = 200,
            imageWidth = 400, imageHeight = 200,
            scale = ScannerV2PreviewScale.FILL_CENTER,
        )
        assertEquals(ScannerV2IntRect(60, 0, 360, 200), mapped)
    }
    @Test fun rotationOneEightyMapsSourceRectangleWithoutInversion() {
        val mapped = ScannerV2Geometry.mapPreviewRectToImage(
            ScannerV2FloatRect(0f, 0f, 50f, 100f),
            previewWidth = 200, previewHeight = 100,
            imageWidth = 200, imageHeight = 100,
            scale = ScannerV2PreviewScale.FIT_CENTER,
            rotationDegrees = 180,
        )
        assertEquals(ScannerV2IntRect(150, 0, 200, 100), mapped)
    }

    @Test fun rotationTwoSeventyMapsDisplayedCropBackToSourcePixels() {
        val mapped = ScannerV2Geometry.mapPreviewRectToImage(
            ScannerV2FloatRect(0f, 0f, 100f, 200f),
            previewWidth = 100, previewHeight = 200,
            imageWidth = 200, imageHeight = 100,
            scale = ScannerV2PreviewScale.FIT_CENTER,
            rotationDegrees = 270,
        )
        assertEquals(ScannerV2IntRect(0, 0, 200, 100), mapped)
    }

    @Test fun frameApertureMatchesExistingLandscapeAndSquareLayout() {
        val landscape = ScannerV2Geometry.frameAperture(300f, 210f, 15f, 35f, 24f, false)
        assertEquals(ScannerV2FloatRect(15f, 35f, 285f, 186f), landscape)
        val square = ScannerV2Geometry.frameAperture(300f, 210f, 15f, 35f, 24f, true)
        assertEquals(74.5f, square.left, 0.01f)
        assertEquals(35f, square.top, 0.01f)
        assertEquals(225.5f, square.right, 0.01f)
        assertEquals(186f, square.bottom, 0.01f)
    }

    @Test fun rotationNinetyMapsDisplayedCropBackToSourcePixels() {
        val mapped = ScannerV2Geometry.mapPreviewRectToImage(
            ScannerV2FloatRect(0f, 0f, 100f, 200f), 100, 200, 200, 100,
            ScannerV2PreviewScale.FIT_CENTER, rotationDegrees = 90,
        )
        assertEquals(ScannerV2IntRect(0, 0, 200, 100), mapped)
    }

    @Test fun mirroredPreviewMapsToOppositeSourceSide() {
        val mapped = ScannerV2Geometry.mapPreviewRectToImage(
            ScannerV2FloatRect(0f, 0f, 50f, 100f), 200, 100, 200, 100,
            ScannerV2PreviewScale.FIT_CENTER, mirrorHorizontal = true,
        )
        assertEquals(ScannerV2IntRect(150, 0, 200, 100), mapped)
    }
    @Test fun roiClipperIntersectsCropAndRoundsOutward() {
        val clipped = ScannerV2Geometry.clipRoiToCrop(
            ScannerV2FloatRect(9.2f, 19.8f, 80.1f, 90.01f),
            ScannerV2IntRect(10, 20, 100, 100),
        )
        assertEquals(ScannerV2IntRect(10, 20, 81, 91), clipped)
    }

    @Test fun roiClipperRejectsCompletelyOutsideCrop() {
        val clipped = ScannerV2Geometry.clipRoiToCrop(
            ScannerV2FloatRect(-80f, -60f, 0f, 10f),
            ScannerV2IntRect(10, 20, 100, 100),
        )
        assertEquals(null, clipped)
    }

    @Test fun roiClipperRejectsEmptyCrop() {
        val clipped = ScannerV2Geometry.clipRoiToCrop(
            ScannerV2FloatRect(10f, 10f, 20f, 20f),
            ScannerV2IntRect(30, 30, 30, 80),
        )
        assertEquals(null, clipped)
    }

    @Test fun roiClipperClampsAllEdgesToCrop() {
        val clipped = ScannerV2Geometry.clipRoiToCrop(
            ScannerV2FloatRect(-10.5f, 15.2f, 120.4f, 140.8f),
            ScannerV2IntRect(10, 20, 100, 100),
        )
        assertEquals(ScannerV2IntRect(10, 20, 100, 100), clipped)
    }

}
