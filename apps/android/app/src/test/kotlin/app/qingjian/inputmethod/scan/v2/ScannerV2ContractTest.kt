package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScannerV2ContractTest {
    private val sampleResult = ScannerV2Result(
        id = "result-1",
        payload = ScannerV2Payload.Barcode("https://example.com", "QR_CODE"),
        capturedAtEpochMillis = 1234L,
    )

    private fun openPreview(): ScannerV2UiState {
        var state = ScannerV2UiState()
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.Open)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.PermissionGranted)
        return ScannerV2Reducer.reduce(state, ScannerV2Event.CameraReady)
    }

    @Test fun openRequestsPermissionBeforeStartingCamera() {
        val state = ScannerV2Reducer.reduce(ScannerV2UiState(), ScannerV2Event.Open)
        assertEquals(ScannerV2Phase.PERMISSION_REQUIRED, state.phase)
        val afterLateCameraReady = ScannerV2Reducer.reduce(state, ScannerV2Event.CameraReady)
        assertEquals(ScannerV2Phase.PERMISSION_REQUIRED, afterLateCameraReady.phase)
        assertEquals(state, afterLateCameraReady)
    }

    @Test fun permissionGrantStartsAndCameraReadyShowsPreview() {
        var state = ScannerV2Reducer.reduce(ScannerV2UiState(), ScannerV2Event.Open)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.PermissionGranted)
        assertEquals(ScannerV2Phase.STARTING, state.phase)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.CameraReady)
        assertEquals(ScannerV2Phase.PREVIEWING, state.phase)
    }

    @Test fun permissionDenialCanBeRetried() {
        var state = ScannerV2Reducer.reduce(ScannerV2UiState(), ScannerV2Event.Open)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.PermissionDenied)
        assertEquals(ScannerV2Phase.ERROR, state.phase)
        assertEquals("camera_permission_denied", state.errorCode)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.Open)
        assertEquals(ScannerV2Phase.PERMISSION_REQUIRED, state.phase)
        assertNull(state.errorCode)
    }

    @Test fun recognitionAndResultCanReturnToPreview() {
        var state = openPreview()
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.BeginRecognition)
        assertEquals(ScannerV2Phase.RECOGNIZING, state.phase)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.ResultFound(sampleResult))
        assertEquals(ScannerV2Phase.RESULT, state.phase)
        assertEquals(sampleResult, state.result)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.DismissResult)
        assertEquals(ScannerV2Phase.PREVIEWING, state.phase)
        assertNull(state.result)
    }

    @Test fun continueScanningClearsResultWithoutClosingCamera() {
        var state = ScannerV2Reducer.reduce(openPreview(), ScannerV2Event.ResultFound(sampleResult))
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.ContinueScanning)
        assertEquals(ScannerV2Phase.PREVIEWING, state.phase)
        assertNull(state.result)
    }

    @Test fun modeChangeReturnsToPreviewAndClearsOldResult() {
        var state = ScannerV2Reducer.reduce(openPreview(), ScannerV2Event.ResultFound(sampleResult))
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.SetMode(ScannerV2Mode.OCR))
        assertEquals(ScannerV2Phase.PREVIEWING, state.phase)
        assertEquals(ScannerV2Mode.OCR, state.mode)
        assertNull(state.result)
    }

    @Test fun torchCanOnlyChangeWhileCameraIsActive() {
        var state = ScannerV2Reducer.reduce(ScannerV2UiState(), ScannerV2Event.SetTorch(true))
        assertEquals(false, state.torchEnabled)
        state = ScannerV2Reducer.reduce(openPreview(), ScannerV2Event.SetTorch(true))
        assertEquals(true, state.torchEnabled)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.Close)
        assertEquals(false, state.torchEnabled)
    }

    @Test fun closeInvalidatesLateCameraAndRecognitionEvents() {
        var state = ScannerV2Reducer.reduce(openPreview(), ScannerV2Event.Close)
        assertEquals(ScannerV2Phase.STOPPING, state.phase)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.CameraReady)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.ResultFound(sampleResult))
        assertEquals(ScannerV2Phase.STOPPING, state.phase)
        assertNull(state.result)
    }

    @Test fun closedResetsTransientStateButPreservesUserOptions() {
        var state = openPreview()
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.SetMode(ScannerV2Mode.OCR))
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.SetShape(ScannerV2Shape.SQUARE))
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.SetContinuous(false))
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.Close)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.Closed)
        assertEquals(ScannerV2UiState(
            mode = ScannerV2Mode.OCR,
            shape = ScannerV2Shape.SQUARE,
            continuousScan = false,
        ), state)
    }

    @Test fun blankFailureCodeIsNormalizedAndCanBeReopened() {
        var state = ScannerV2Reducer.reduce(openPreview(), ScannerV2Event.Failed("  "))
        assertEquals(ScannerV2Phase.ERROR, state.phase)
        assertEquals("unknown_scanner_error", state.errorCode)
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.Open)
        assertEquals(ScannerV2Phase.PERMISSION_REQUIRED, state.phase)
        assertNull(state.errorCode)
    }

    @Test fun shapeAndContinuousOptionsAreStoredWithoutStartingCamera() {
        var state = ScannerV2UiState()
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.SetShape(ScannerV2Shape.SQUARE))
        state = ScannerV2Reducer.reduce(state, ScannerV2Event.SetContinuous(false))
        assertEquals(ScannerV2Shape.SQUARE, state.shape)
        assertEquals(false, state.continuousScan)
        assertEquals(ScannerV2Phase.IDLE, state.phase)
    }
}
