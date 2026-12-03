package app.qingjian.inputmethod.panel

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/** 仅负责系统文件选择器；选择完成后把 Uri 交回常驻的悬浮窗 Service。 */
class CustomGifPickerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            val mime = intent.getStringExtra(EXTRA_MIME) ?: "*/*"
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mime
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }, REQUEST_PICK)
        }
    }

    @Deprecated("The system document picker returns the selected Uri through this activity.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_PICK && resultCode == RESULT_OK) {
            val uri: Uri? = data?.data
            if (uri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val kind = intent.getStringExtra(CustomGifManagerService.EXTRA_PICKER_KIND)
                    ?: CustomGifManagerService.PICKER_GIF
                sendBroadcast(Intent(CustomGifManagerService.ACTION_PICKER_RESULT).apply {
                    setPackage(packageName)
                    putExtra(CustomGifManagerService.EXTRA_PICKER_KIND, kind)
                    putExtra(CustomGifManagerService.EXTRA_PICKER_URI, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                })
            }
        }
        finish()
    }

    companion object {
        const val EXTRA_MIME = "custom_emoji_picker_mime"
        private const val REQUEST_PICK = 4202
    }
}
