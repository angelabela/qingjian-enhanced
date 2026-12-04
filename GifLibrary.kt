import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.UUID

/**
 * GIF 面板的存储：制作好的 GIF 放在 filesDir/gifs/，一个文件一个 GIF。
 * 只负责列表、新建文件名、删除和变更通知；监听回调都在主线程。
 */
object GifLibrary {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()   // 仅主线程访问

    fun dir(context: Context): File = File(context.filesDir, "gifs").apply { mkdirs() }

    /** 最新制作的在前 */
    fun list(context: Context): List<File> =
        dir(context).listFiles { f -> f.isFile && f.extension == "gif" }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()

    /** 给制作结果分配一个新文件（还没有内容） */
    fun newFile(context: Context): File = File(dir(context), "${UUID.randomUUID()}.gif")

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    /** 新增或删除文件后调用，通知面板刷新（可在任意线程调用） */
    fun notifyChanged() {
        main.post { listeners.toList().forEach { it() } }
    }

    fun delete(context: Context, file: File) {
        if (file.delete()) notifyChanged()
    }
}
