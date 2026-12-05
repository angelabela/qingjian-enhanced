package app.qingjian.inputmethod.panel

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import app.qingjian.inputmethod.clipboard.ClipboardImageProvider
import java.io.File
import java.io.FileOutputStream

/** SAF 中转页：选中的 URI 立即复制到应用私有目录，不依赖临时授权。 */
class CustomAnimationPickerActivity : Activity() {
    private var pickerStarted = false
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState?.getBoolean(STATE_STARTED) == true) {
            pickerStarted = true
            return
        }
        launchDocumentPicker()
    }

    private fun launchDocumentPicker() {
        if (pickerStarted) return
        pickerStarted = true
        val video = intent.getBooleanExtra(EXTRA_VIDEO, false)
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (video) "video/*" else "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, if (video)
                arrayOf("video/mp4", "video/webm", "video/quicktime", "video/3gpp", "video/x-matroska", "video/x-msvideo", "video/avi")
            else arrayOf("image/gif", "image/webp", "image/apng", "image/png"))
        }
        try { startActivityForResult(picker, REQUEST_PICK) }
        catch (error: Exception) {
            Toast.makeText(this, "无法打开文件选择器：${error.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_STARTED, pickerStarted)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Legacy result API keeps this SAF trampoline dependency-free.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_PICK) return
        if (resultCode == RESULT_OK) data?.data?.let { uri ->
            val video = intent.getBooleanExtra(EXTRA_VIDEO, false)
            val saved = runCatching { copyIntoPrivateStorage(uri, video) }.getOrNull()
            if (saved != null) {
                getSharedPreferences("custom_animations", MODE_PRIVATE).edit().apply {
                    if (video) putString("last_imported_video_path", saved.absolutePath)
                    else putString("last_imported_animation_path", saved.absolutePath)
                }.apply()
            }
            val message = if (saved != null) "已导入：${saved.name}" else "导入失败，文件可能过大或无法读取"
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
        finish()
    }

    private fun copyIntoPrivateStorage(uri: Uri, video: Boolean): File {
        val displayName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }.orEmpty()
        val mime = contentResolver.getType(uri).orEmpty().lowercase()
        val extension = displayName.substringAfterLast('.', "").lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{1,8}")) }
            ?: when (mime) {
                "image/gif" -> "gif"
                "image/webp" -> "webp"
                "image/apng" -> "apng"
                "image/png" -> "png"
                "video/webm" -> "webm"
                "video/quicktime" -> "mov"
                "video/3gpp" -> "3gp"
                "video/x-matroska" -> "mkv"
                "video/x-msvideo", "video/avi" -> "avi"
                else -> if (video) "mp4" else "bin"
            }
        val directory = if (video) {
            File(filesDir, "custom-animations/sources").apply { mkdirs() }
        } else {
            ClipboardImageProvider.customAnimationDir(this).apply { mkdirs() }
        }
        val baseName = displayName.substringBeforeLast('.', displayName)
            .replace(Regex("[^A-Za-z0-9._-]"), "_").take(48)
            .ifBlank { if (video) "video" else "animation" }
        val destination = File(directory, "${System.currentTimeMillis()}_${baseName}.$extension")
        val temporary = File(directory, ".${destination.name}.part")
        try {
            val source = contentResolver.openInputStream(uri) ?: error("Cannot read selected document")
            source.use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_IMPORT_BYTES) { "File exceeds import limit" }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                }
            }
            check(temporary.renameTo(destination)) { "Cannot finalize imported file" }
            return destination
        } catch (error: Exception) {
            temporary.delete()
            destination.delete()
            throw error
        }
    }

    companion object {
        const val EXTRA_VIDEO = "custom_animation_video"
        private const val REQUEST_PICK = 7204
        private const val STATE_STARTED = "picker_started"
        private const val MAX_IMPORT_BYTES = 64L * 1024L * 1024L
    }
}
