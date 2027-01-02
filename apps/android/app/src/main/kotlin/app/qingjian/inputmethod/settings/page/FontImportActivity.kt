package app.qingjian.inputmethod.settings.page

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import app.qingjian.inputmethod.settings.FontRegistry
import app.qingjian.inputmethod.settings.Settings

/** Imports a TTF/OTF into app-private storage and assigns it to the requested text area. */
class FontImportActivity : Activity() {
    private var targetKey: String = Settings.KEY_CANDIDATE_FONT_FAMILY

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        targetKey = intent.getStringExtra(FontRegistry.EXTRA_TARGET_KEY)
            ?.takeIf { it == Settings.KEY_CANDIDATE_FONT_FAMILY || it == Settings.KEY_KEYBOARD_FONT_FAMILY }
            ?: Settings.KEY_CANDIDATE_FONT_FAMILY
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "font/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/x-font-otf", "application/octet-stream"))
        }
        runCatching { startActivityForResult(picker, REQUEST_FONT) }
            .onFailure {
                Toast.makeText(this, "无法打开字体文件选择器", Toast.LENGTH_SHORT).show()
                finish()
            }
    }

    @Deprecated("Uses the platform document picker result contract")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_FONT) return
        if (resultCode != RESULT_OK) { finish(); return }
        val uri: Uri = data?.data ?: run { finish(); return }
        val name = queryName(uri) ?: "导入字体.ttf"
        try {
            val stream = contentResolver.openInputStream(uri) ?: error("无法读取字体文件")
            val option = FontRegistry.addImported(this, name, stream)
            Settings.preferences(this).edit().putString(targetKey, option.id).apply()
            sendBroadcast(Intent(FontRegistry.ACTION_FONTS_CHANGED).setPackage(packageName))
            Toast.makeText(this, "已导入：${option.label}", Toast.LENGTH_SHORT).show()
        } catch (error: Throwable) {
            Toast.makeText(this, "字体导入失败：${error.message ?: "文件格式不受支持"}", Toast.LENGTH_LONG).show()
        } finally {
            finish()
        }
    }

    private fun queryName(uri: Uri): String? = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()

    private companion object { const val REQUEST_FONT = 7214 }
}
