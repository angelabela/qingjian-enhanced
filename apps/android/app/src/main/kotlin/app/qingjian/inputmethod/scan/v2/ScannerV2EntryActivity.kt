package app.qingjian.inputmethod.scan.v2

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import app.qingjian.inputmethod.theme.AppColors

/** Reversible in-app preview entry for V2; it never changes the V1 scan mode or preferences. */
class ScannerV2EntryActivity : Activity() {
    private val density get() = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).toInt()
    private var activityResumed = false
    private var cameraPermissionStatus: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val colors = AppColors.of(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
            setBackgroundColor(colors.background)
        }
        root.addView(TextView(this).apply {
            text = "新版浮窗扫码 · V2 预览"
            textSize = 22f
            setTextColor(colors.text)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "V2 悬浮入口与取景框可独立使用。获得相机权限后，点击“开始真实相机预览”才会启动独立 CameraX 服务；可在预览中切换二维码/条码识别与中文文字 OCR，识别范围仅限取景框内。不会自动启动相机，也不修改旧版扫码设置。"
            textSize = 14f
            setTextColor(colors.secondary)
            setPadding(0, dp(12), 0, dp(24))
        })
        root.addView(action("申请相机权限", colors.surface, colors.text) { requestCameraPermissionFromVisibleActivity() })
        cameraPermissionStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(colors.secondary)
            setPadding(0, 0, 0, dp(16))
        }
        root.addView(cameraPermissionStatus)
        updateCameraPermissionStatus()

        root.addView(action("启动 V2 悬浮预览", colors.brand, colors.onBrand) { startPreview() })
        root.addView(action("开始真实相机预览", colors.brand, colors.onBrand) { startCameraPreview() })
        root.addView(action("停止真实相机预览", colors.surface, colors.text) {
            stopService(Intent(this, ScannerV2CameraForegroundService::class.java).setAction(ScannerV2CameraForegroundService.ACTION_STOP))
            Toast.makeText(this, "已请求停止 V2 相机预览", Toast.LENGTH_SHORT).show()
        })
        root.addView(action("关闭 V2 悬浮预览", colors.surface, colors.text) {
            stopService(Intent(this, ScannerV2OverlayService::class.java).setAction(ScannerV2OverlayService.ACTION_STOP))
            Toast.makeText(this, "已请求关闭 V2 预览", Toast.LENGTH_SHORT).show()
        })
        root.addView(TextView(this).apply {
            text = "旧版悬浮扫码保持原样。新版功能完成并验收前，不会替换旧版入口。"
            textSize = 12f
            setTextColor(colors.secondary)
            setPadding(0, dp(20), 0, 0)
        })
        setContentView(root)
    }

    private fun action(label: String, background: Int, foreground: Int, onClick: () -> Unit) =
        TextView(this).apply {
            text = label
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(foreground)
            setBackgroundColor(background)
            isClickable = true
            isFocusable = true
            setPadding(dp(16), dp(15), dp(16), dp(15))
            val params = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
            layoutParams = params
            setOnClickListener { onClick() }
        }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        updateCameraPermissionStatus()
    }

    override fun onPause() {
        activityResumed = false
        super.onPause()
    }

    private fun hasCameraPermission(): Boolean =
        checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun updateCameraPermissionStatus() {
        cameraPermissionStatus?.text = if (hasCameraPermission()) {
            "相机权限：已授权。点击“开始真实相机预览”后才会启动独立 CameraX 服务；当前不会自动启动相机。"
        } else {
            "相机权限：尚未授权。只有点击上方按钮时才会向系统申请。"
        }
    }

    private fun requestCameraPermissionFromVisibleActivity() {
        val decision = ScannerV2CameraLaunchPolicy.evaluate(
            ScannerV2CameraLaunchConditions(
                activityVisible = activityResumed && !isFinishing,
                cameraPermissionGranted = hasCameraPermission(),
            )
        )
        if (!activityResumed || isFinishing) {
            Toast.makeText(this, "请先回到青简扫码页面，再申请相机权限", Toast.LENGTH_SHORT).show()
            return
        }
        when (decision) {
            ScannerV2CameraLaunchDecision.Allowed -> {
                Toast.makeText(this, "相机权限已授权；当前不会启动相机", Toast.LENGTH_SHORT).show()
            }
            is ScannerV2CameraLaunchDecision.Blocked -> {
                if (decision.reason == ScannerV2CameraLaunchBlock.CAMERA_PERMISSION_MISSING) {
                    requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
                }
            }
        }
    }

    @Deprecated("Legacy permission result callback for API 26+")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CAMERA) return
        val granted = grantResults.isNotEmpty() &&
            grantResults[0] == PackageManager.PERMISSION_GRANTED
        updateCameraPermissionStatus()
        Toast.makeText(
            this,
            if (granted) "相机权限已授权；暂未启动相机" else "未获得相机权限，V2 预览仍可使用",
            Toast.LENGTH_LONG,
        ).show()
    }


    private fun startCameraPreview() {
        val decision = ScannerV2CameraLaunchPolicy.evaluate(
            ScannerV2CameraLaunchConditions(
                activityVisible = activityResumed && !isFinishing,
                cameraPermissionGranted = hasCameraPermission(),
            )
        )
        when (decision) {
            is ScannerV2CameraLaunchDecision.Blocked -> {
                when (decision.reason) {
                    ScannerV2CameraLaunchBlock.ACTIVITY_NOT_VISIBLE ->
                        Toast.makeText(this, "请回到青简扫码页面后再启动相机", Toast.LENGTH_SHORT).show()
                    ScannerV2CameraLaunchBlock.CAMERA_PERMISSION_MISSING ->
                        requestCameraPermissionFromVisibleActivity()
                }
                return
            }
            ScannerV2CameraLaunchDecision.Allowed -> Unit
        }
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_OVERLAY)
            Toast.makeText(this, "请允许悬浮窗权限，然后再次点击开始真实相机预览", Toast.LENGTH_LONG).show()
            return
        }
        try {
            // The camera-free prototype and the CameraX service own separate overlay windows.
            // Stop the other mode first so their entry/frame windows cannot stack.
            stopService(Intent(this, ScannerV2OverlayService::class.java))
            val intent = Intent(this, ScannerV2CameraForegroundService::class.java)
                .setAction(ScannerV2CameraForegroundService.ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            Toast.makeText(this, "正在启动 V2 CameraX 实时预览", Toast.LENGTH_SHORT).show()
        } catch (error: SecurityException) {
            android.util.Log.e("QingjianScannerV2", "Camera foreground service start denied", error)
            Toast.makeText(this, "系统未允许启动相机服务，请确认权限后重试", Toast.LENGTH_LONG).show()
        } catch (error: IllegalStateException) {
            android.util.Log.e("QingjianScannerV2", "Camera foreground service start not allowed", error)
            Toast.makeText(this, "当前系统状态不允许启动相机，请保持青简页面在前台后重试", Toast.LENGTH_LONG).show()
        }
    }

    private fun startPreview() {
        if (!activityResumed || isFinishing) {
            Toast.makeText(this, "请回到青简扫码页面后再启动悬浮预览", Toast.LENGTH_SHORT).show()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_OVERLAY)
            return
        }
        try {
            // The camera-free prototype and the CameraX service own separate overlay windows.
            // Stop the other mode first so their entry/frame windows cannot stack.
            stopService(Intent(this, ScannerV2CameraForegroundService::class.java))
            val intent = Intent(this, ScannerV2OverlayService::class.java)
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            Toast.makeText(this, "V2 悬浮预览已启动（无相机）", Toast.LENGTH_SHORT).show()
        } catch (error: SecurityException) {
            android.util.Log.e("QingjianScannerV2", "Camera-free overlay service start denied", error)
            Toast.makeText(this, "系统未允许启动悬浮预览服务，请确认权限后重试", Toast.LENGTH_LONG).show()
        } catch (error: IllegalStateException) {
            android.util.Log.e("QingjianScannerV2", "Camera-free overlay service start not allowed", error)
            Toast.makeText(this, "当前系统状态不允许启动悬浮预览，请保持青简页面在前台后重试", Toast.LENGTH_LONG).show()
        }
    }

    @Deprecated("Legacy permission result callback for API 26+ overlay settings")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_OVERLAY && Settings.canDrawOverlays(this)) startPreview()
    }

    companion object {
        private const val REQUEST_OVERLAY = 2418
        private const val REQUEST_CAMERA = 2419
    }
}
