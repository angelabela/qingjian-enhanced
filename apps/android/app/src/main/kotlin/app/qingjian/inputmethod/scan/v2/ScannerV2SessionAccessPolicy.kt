package app.qingjian.inputmethod.scan.v2

/** Pure gate shared by the foreground service's periodic access monitor. */
internal object ScannerV2SessionAccessPolicy {
    fun shouldContinue(
        cameraPermissionGranted: Boolean,
        overlayPermissionGranted: Boolean,
    ): Boolean = cameraPermissionGranted && overlayPermissionGranted
}
