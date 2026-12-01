package app.qingjian.inputmethod.scan.v2

import android.app.Activity
import android.content.Intent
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

    companion object { private const val REQUEST_OVERLAY = 2418 }
}
