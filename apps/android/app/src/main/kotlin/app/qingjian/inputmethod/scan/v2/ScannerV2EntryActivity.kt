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
            text = "当前预览包含可移动悬浮入口、智能取景框、双指缩放和形状切换。不会启动相机，不会读取屏幕内容，也不会修改旧版扫码设置。"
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
            "相机权限：已授权。当前阶段只完成授权流程，不会启动相机；CameraX 接入后才会启动独立相机服务。"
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

    private fun startPreview() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQUEST_OVERLAY)
            return
        }
        val intent = Intent(this, ScannerV2OverlayService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        Toast.makeText(this, "V2 悬浮预览已启动（无相机）", Toast.LENGTH_SHORT).show()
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
