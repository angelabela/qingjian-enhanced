package app.qingjian.inputmethod.panel

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts

/**
 * 透明跳板 Activity：输入法服务里拿不到选择器的结果，所以拉起它，
 * 它调系统 Photo Picker（只显示视频，不需要存储权限），选完把 Uri 交给 VideoSource 后自己关闭。
 *
 * 依赖：androidx.activity:activity-ktx:1.7.0 及以上
 * 不复制视频文件，制作时直接读这个 Uri（Photo Picker 授予的读取权限在应用存活期间有效）。
 */
class VideoPickerActivity : ComponentActivity() {

    private val picker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            // 保留系统选择器授予的读取权限；不支持持久化的系统会安全回退为临时授权。
            // 必须在跳板 Activity finish 前保留 URI 读取授权；否则服务里的 ExoPlayer / GIF 导出器
            // 可能在 Activity 退出后失去访问权，表现为浮窗一直停在“读取视频”。
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } // Photo Picker 对部分 Uri 不支持持久授权，失败时保留系统授予的临时读取权限。
            VideoSource.publish(uri)
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }
    }
}

/**
 * 选中的视频从跳板 Activity 交给浮窗。
 * 浮窗在显示时 → 直接回调；浮窗不在 → 暂存，下次显示时用 takePending() 取走。
 * 全部在主线程访问。
 */
object VideoSource {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<(Uri) -> Unit>()
    private var pending: Uri? = null

    fun addListener(l: (Uri) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper()) { "VideoSource listener must be changed on main thread" }
        listeners += l
    }
    fun removeListener(l: (Uri) -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) listeners -= l
        else main.post { listeners -= l }
    }

    fun publish(uri: Uri) {
        val deliver = {
            if (listeners.isEmpty()) pending = uri
            else listeners.toList().forEach { listener -> runCatching { listener(uri) } }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) deliver() else main.post { deliver() }
    }

    fun takePending(): Uri? {
        val u = pending
        pending = null
        return u
    }
}
