package app.qingjian.inputmethod.scan.v2

import org.junit.Assert.assertEquals
import org.junit.Test

class ScannerV2CameraLaunchPolicyTest {
    @Test
    fun allowsLaunchOnlyWhenActivityIsVisibleAndCameraPermissionIsGranted() {
        assertEquals(
            ScannerV2CameraLaunchDecision.Allowed,
            ScannerV2CameraLaunchPolicy.evaluate(
                ScannerV2CameraLaunchConditions(
                    activityVisible = true,
                    cameraPermissionGranted = true,
                )
            )
        )
    }

    @Test
    fun blocksWhenActivityIsNotVisibleEvenIfPermissionWasPreviouslyGranted() {
        assertEquals(
            ScannerV2CameraLaunchDecision.Blocked(
                ScannerV2CameraLaunchBlock.ACTIVITY_NOT_VISIBLE
            ),
            ScannerV2CameraLaunchPolicy.evaluate(
                ScannerV2CameraLaunchConditions(
                    activityVisible = false,
                    cameraPermissionGranted = true,
                )
            )
        )
    }

    @Test
    fun blocksWhenCameraPermissionIsMissing() {
        assertEquals(
            ScannerV2CameraLaunchDecision.Blocked(
                ScannerV2CameraLaunchBlock.CAMERA_PERMISSION_MISSING
            ),
            ScannerV2CameraLaunchPolicy.evaluate(
                ScannerV2CameraLaunchConditions(
                    activityVisible = true,
                    cameraPermissionGranted = false,
                )
            )
        )
    }

    @Test
    fun visibilityFailureTakesPrecedenceToPreventBackgroundLaunchAttempts() {
        assertEquals(
            ScannerV2CameraLaunchDecision.Blocked(
                ScannerV2CameraLaunchBlock.ACTIVITY_NOT_VISIBLE
            ),
            ScannerV2CameraLaunchPolicy.evaluate(
                ScannerV2CameraLaunchConditions(
                    activityVisible = false,
                    cameraPermissionGranted = false,
                )
            )
        )
    }
}
