package app.qingjian.inputmethod.service

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle

/** 由输入法以独立 Activity 申请定位与附近 Wi-Fi 权限，避免直接在 InputMethodService 中弹权限框。 */
class LocationPermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            val requested = mutableListOf(
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                requested += Manifest.permission.NEARBY_WIFI_DEVICES
            }
            requestPermissions(requested.toTypedArray(), REQUEST_LOCATION)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_LOCATION) finish()
    }

    companion object {
        private const val REQUEST_LOCATION = 7302
    }
}
