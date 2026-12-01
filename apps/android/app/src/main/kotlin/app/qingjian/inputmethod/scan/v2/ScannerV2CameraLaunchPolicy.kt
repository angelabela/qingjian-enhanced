package app.qingjian.inputmethod.scan.v2

/**
 * Pure launch gate for the future camera foreground-service adapter.
 *
 * Android 14+ enforces camera's while-in-use permission when a camera FGS is
 * created. The caller must evaluate this immediately before starting/binding
 * the camera service from a currently visible Activity.
 */
enum class ScannerV2CameraLaunchBlock {
    ACTIVITY_NOT_VISIBLE,
    CAMERA_PERMISSION_MISSING,
}

sealed interface ScannerV2CameraLaunchDecision {
    data object Allowed : ScannerV2CameraLaunchDecision
    data class Blocked(val reason: ScannerV2CameraLaunchBlock) : ScannerV2CameraLaunchDecision
}

data class ScannerV2CameraLaunchConditions(
    val activityVisible: Boolean,
    val cameraPermissionGranted: Boolean,
)

object ScannerV2CameraLaunchPolicy {
    fun evaluate(conditions: ScannerV2CameraLaunchConditions): ScannerV2CameraLaunchDecision {
        if (!conditions.activityVisible) {
            return ScannerV2CameraLaunchDecision.Blocked(
                ScannerV2CameraLaunchBlock.ACTIVITY_NOT_VISIBLE
            )
        }
        if (!conditions.cameraPermissionGranted) {
            return ScannerV2CameraLaunchDecision.Blocked(
                ScannerV2CameraLaunchBlock.CAMERA_PERMISSION_MISSING
            )
        }
        return ScannerV2CameraLaunchDecision.Allowed
    }
}
