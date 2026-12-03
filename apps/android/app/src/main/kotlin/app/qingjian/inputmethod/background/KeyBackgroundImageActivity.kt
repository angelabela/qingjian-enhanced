package app.qingjian.inputmethod.background

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

/** 独立选择按键背景图；使用持久化 URI，图片解码由键盘后台线程完成。 */
class KeyBackgroundImageActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }, REQUEST_IMAGE)
    }

    @Deprecated("Uses document picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_IMAGE) return
        if (resultCode == RESULT_OK) {
            val uri: Uri? = data?.data
            if (uri != null && data != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    getSharedPreferences(DynamicBackgroundActivity.PREFS, MODE_PRIVATE).edit()
                        .putString(KEY_URI, uri.toString()).apply()
                    Toast.makeText(this, "按键背景图片已导入", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this, "无法读取图片，请重新选择", Toast.LENGTH_LONG).show()
                }
            }
        }
        sendBroadcast(Intent(DynamicBackgroundActivity.ACTION_SETTINGS_CHANGED).setPackage(packageName))
        finish()
    }

    companion object {
        const val KEY_URI = "keyboard_key_custom_image_uri"
        const val REQUEST_IMAGE = 732
    }
}
