package app.qingjian.inputmethod.service

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/** Wi-Fi scan permissions are requested from an Activity, never directly from InputMethodService. */
class WifiPermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val requested = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (requested.isEmpty()) {
            Toast.makeText(this, "Wi-Fi 扫描权限已授权，请返回面板刷新列表", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        requestPermissions(requested.toTypedArray(), REQUEST_WIFI)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_WIFI) return
        val granted = permissions.indices.all { index ->
            grantResults.getOrNull(index) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        Toast.makeText(
            this,
            if (granted) "Wi-Fi 扫描权限已授权，请返回面板点击刷新" else "未授权扫描权限，仍可手动输入 Wi-Fi 名称和密码",
            Toast.LENGTH_LONG,
        ).show()
        finish()
    }

    companion object {
        private const val REQUEST_WIFI = 7310
    }
}
