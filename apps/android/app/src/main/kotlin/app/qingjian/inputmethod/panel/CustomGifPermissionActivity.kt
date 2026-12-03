package app.qingjian.inputmethod.panel

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast

/** 首次使用时申请悬浮窗权限；正常打开制作器不启动 Activity，因此不会抢走输入法焦点。 */
class CustomGifPermissionActivity : Activity() {
    private var launched = false
    private val targetPackage: String? by lazy { intent.getStringExtra(CustomGifManagerService.EXTRA_TARGET_PACKAGE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Settings.canDrawOverlays(this)) {
            launchOverlay()
        } else {
            startActivityForResult(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")),
                REQUEST_OVERLAY,
            )
        }
    }

    @Deprecated("Permission settings result is handled for Android versions that return it.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_OVERLAY) return
        if (Settings.canDrawOverlays(this)) launchOverlay()
        else {
            Toast.makeText(this, "需要允许青简显示在其他应用上层，才能使用自定义表情浮窗", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!launched && Settings.canDrawOverlays(this)) launchOverlay()
    }

    private fun launchOverlay() {
        if (launched) return
        launched = true
        val serviceIntent = Intent(this, CustomGifManagerService::class.java)
            .putExtra(CustomGifManagerService.EXTRA_TARGET_PACKAGE, targetPackage)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        finish()
    }

    companion object { private const val REQUEST_OVERLAY = 4201 }
}
