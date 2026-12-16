package app.qingjian.inputmethod.panel

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle

/** 由输入法服务启动的轻量目录授权桥接 Activity。 */
class DownloadLocationPickerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            if (intent.getBooleanExtra(EXTRA_PICK_VIDEO, false)) {
                val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "video/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                startActivityForResult(picker, REQUEST_VIDEO)
            } else {
                val picker = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                    )
                }
                startActivityForResult(picker, REQUEST_TREE)
            }
        }
    }

    @Deprecated("Deprecated in Android API; retained for broad device compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK) {
            val uri: Uri? = data?.data
            if (uri != null && requestCode == REQUEST_TREE) {
                val flags = (data?.flags ?: 0) and
                    (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
                getSharedPreferences(DownloadProStorage.PREFERENCES, MODE_PRIVATE)
                    .edit().putString(DownloadProStorage.TREE_URI, uri.toString()).apply()
                sendBroadcast(Intent(DownloadProStorage.ACTION_LOCATION_CHANGED).setPackage(packageName))
            } else if (uri != null && requestCode == REQUEST_VIDEO) {
                val flags = (data?.flags ?: 0) and Intent.FLAG_GRANT_READ_URI_PERMISSION
                runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
                getSharedPreferences(DownloadProStorage.PREFERENCES, MODE_PRIVATE)
                    .edit().putString(DownloadProStorage.LOCAL_VIDEO_URI, uri.toString()).apply()
                sendBroadcast(Intent(DownloadProStorage.ACTION_LOCAL_VIDEO_SELECTED).setPackage(packageName))
            }
        }
        finish()
    }

    companion object {
        const val REQUEST_TREE = 8207
        const val REQUEST_VIDEO = 8208
        const val EXTRA_PICK_VIDEO = "pick_local_video"
    }
}

internal object DownloadProStorage {
    const val PREFERENCES = "download_pro_preferences"
    const val TREE_URI = "download_tree_uri"
    const val ACTION_LOCATION_CHANGED = "app.qingjian.inputmethod.action.DOWNLOAD_LOCATION_CHANGED"
    const val LOCAL_VIDEO_URI = "download_local_video_uri"
    const val PICKER_IN_PROGRESS = "picker_in_progress"
    const val ACTION_LOCAL_VIDEO_SELECTED = "app.qingjian.inputmethod.action.DOWNLOAD_LOCAL_VIDEO_SELECTED"
}
