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

/**
 * 悬浮扫码的相册 OCR 中转 Activity。并行使用日文与中文模型，
 * 兼顾日文假名、汉字及中日混排文本；识别完成后将结果送回当前输入框。
 */
class ScanGalleryOcrActivity : Activity() {
    private lateinit var japaneseRecognizer: TextRecognizer
    private lateinit var chineseRecognizer: TextRecognizer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        japaneseRecognizer = TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        chineseRecognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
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
                val japaneseTask = japaneseRecognizer.process(image)
                val chineseTask = chineseRecognizer.process(image)
                Tasks.whenAllComplete(japaneseTask, chineseTask)
                    .addOnSuccessListener {
                        val japaneseText = if (japaneseTask.isSuccessful) {
                            japaneseTask.result.text.trim()
                        } else ""
                        val chineseText = if (chineseTask.isSuccessful) {
                            chineseTask.result.text.trim()
                        } else ""
                        // 含平假名/片假名时优先采用日文模型，纯汉字或中文场景取识别内容更完整的一份。
                        val text = when {
                            japaneseText.isBlank() -> chineseText
                            chineseText.isBlank() -> japaneseText
                            containsJapaneseKana(japaneseText) -> japaneseText
                            japaneseText.length > chineseText.length -> japaneseText
                            else -> chineseText
                        }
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

    private fun containsJapaneseKana(value: String): Boolean =
        value.any { it in '\u3040'..'\u30FF' || it in '\u31F0'..'\u31FF' }

    override fun onDestroy() {
        if (::japaneseRecognizer.isInitialized) japaneseRecognizer.close()
        if (::chineseRecognizer.isInitialized) chineseRecognizer.close()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_IMAGE = 7314
    }
}
