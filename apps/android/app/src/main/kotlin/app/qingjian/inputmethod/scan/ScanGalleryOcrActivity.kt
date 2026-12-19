package app.qingjian.inputmethod.scan

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions

/**
 * 悬浮扫码的相册 OCR 中转 Activity。使用系统照片选择器，不申请存储权限；
 * 识别完成后通过扫码结果广播送入当前输入框，Activity 随即退出。
 */
class ScanGalleryOcrActivity : Activity() {
    private lateinit var recognizer: com.google.mlkit.vision.text.TextRecognizer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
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
                recognizer.process(image)
                    .addOnSuccessListener { result ->
                        val text = result.text.trim()
                        if (text.isBlank()) {
                            Toast.makeText(this, "图片中没有识别到文字", Toast.LENGTH_LONG).show()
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

    override fun onDestroy() {
        if (::recognizer.isInitialized) recognizer.close()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_IMAGE = 7314
    }
}
