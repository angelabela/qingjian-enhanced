package app.qingjian.inputmethod.scan

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.Text

/**
 * 悬浮扫码的相册 OCR 中转 Activity。并行识别中文、日文、英文和韩文，
 * 根据文字脚本选择更合适的识别结果；识别完成后送回当前输入框。
 */
class ScanGalleryOcrActivity : Activity() {
    private lateinit var recognizers: List<TextRecognizer>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recognizers = listOf(
            TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()),
            TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build()),
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS),
            TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build()),
        )
        val picker = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        runCatching { startActivityForResult(picker, REQUEST_IMAGE) }
            .onFailure {
                Toast.makeText(this, "无法打开系统相册选择器", Toast.LENGTH_SHORT).show()
                finish()
            }
    }

    @Deprecated("Uses the system picker result for compatibility with existing Android versions.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_IMAGE) return
        if (resultCode != RESULT_OK || data?.data == null) {
            finish()
            return
        }
        val uri = data.data!!
        runCatching { InputImage.fromFilePath(this, uri) }
            .onSuccess { image ->
                val tasks = recognizers.map { it.process(image) }
                Tasks.whenAllComplete(tasks)
                    .addOnSuccessListener { completed ->
                        val candidates = completed.filter { it.isSuccessful }
                            .mapNotNull { (it.result as? Text)?.text?.trim() }
                        val text = chooseBestOcrText(candidates)
                        if (text.isBlank()) {
                            Toast.makeText(this, "图片中没有识别到文字，请确认图片清晰", Toast.LENGTH_LONG).show()
                        } else {
                            sendBroadcast(
                                Intent(ScanPreferences.ACTION_RESULT)
                                    .setPackage(packageName)
                                    .putExtra(ScanPreferences.EXTRA_TEXT, text)
                                    .putExtra(ScanPreferences.EXTRA_ENTER, false),
                            )
                            Toast.makeText(this, "已识别图片文字并发送到输入框", Toast.LENGTH_SHORT).show()
                        }
                        finish()
                    }
                    .addOnFailureListener {
                        Toast.makeText(this, "图片文字识别失败，请换一张清晰图片", Toast.LENGTH_LONG).show()
                        finish()
                    }
            }
            .onFailure {
                Toast.makeText(this, "无法读取所选图片", Toast.LENGTH_LONG).show()
                finish()
            }
    }

    private fun chooseBestOcrText(candidates: List<String>): String {
        val values = candidates.filter { it.isNotBlank() }
        if (values.isEmpty()) return ""
        fun count(value: String, predicate: (Char) -> Boolean) = value.count(predicate)
        values.filter { count(it) { ch -> ch in '\uAC00'..'\uD7AF' } > 0 }
            .maxByOrNull { count(it) { ch -> ch in '\uAC00'..'\uD7AF' } * 10 + it.length }?.let { return it }
        values.filter { count(it) { ch -> ch in '\u3040'..'\u30FF' || ch in '\u31F0'..'\u31FF' } > 0 }
            .maxByOrNull { count(it) { ch -> ch in '\u3040'..'\u30FF' || ch in '\u31F0'..'\u31FF' } * 10 + it.length }?.let { return it }
        values.filter { count(it) { ch -> ch in '\u4E00'..'\u9FFF' } > 0 }
            .maxByOrNull { count(it) { ch -> ch in '\u4E00'..'\u9FFF' } * 4 + it.length }?.let { return it }
        return values.maxByOrNull { count(it) { ch -> ch in 'A'..'Z' || ch in 'a'..'z' } * 3 + it.count(Char::isWhitespace) + it.length } ?: ""
    }

    override fun onDestroy() {
        if (::recognizers.isInitialized) recognizers.forEach { runCatching { it.close() } }
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_IMAGE = 7314
    }
}
