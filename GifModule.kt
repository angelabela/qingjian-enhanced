import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.view.View

/**
 * "自定义表情 GIF"功能入口：把浮窗、选视频、制作面板串起来。
 *
 * 用法（在 InputMethodService 里）：
 *   private val gifModule = GifModule(this) { ink.dp(it) }
 *
 *   gifModule.show(inputView)        // 打开面板：先提示"请选择视频"
 *   gifModule.dismiss()              // 也可以由用户点标题栏的关闭按钮关闭
 *   // onDestroy 里也调用一次 dismiss()
 *
 * 制作好的 GIF 保存在 GifLibrary（filesDir/gifs/）；你的 GIF 面板读 GifLibrary.list(context) 即可显示，
 * 并用 GifLibrary.addListener 在新增或删除时刷新。
 */
class GifModule(
    private val service: InputMethodService,
    private val dp: (Float) -> Float,
) {
    val host = FloatingPanelHost(service, dp)

    private val maker = GifMakerPanel(service, host, dp) { openPicker() }

    // 跳板 Activity 选好视频后回调到这里
    private val videoListener: (Uri) -> Unit = { uri -> maker.open(uri) }

    init {
        host.onDismissed = {
            VideoSource.removeListener(videoListener)
            maker.close()
        }
    }

    val isShowing get() = host.isShowing

    fun show(anchor: View) {
        if (host.isShowing) return

        host.frame.title = "自定义表情 GIF"
        host.frame.bodyColor = 0xFF000000.toInt()          // 纯黑底，视频比例不同的地方就是黑边
        host.frame.minWidthDp = 300f                       // 底部控件需要的最小尺寸
        host.frame.minHeightDp = 400f
        host.frame.contentDraw = { canvas, area -> maker.draw(canvas, area) }
        host.frame.contentTouch = { e, area -> maker.onTouch(e, area) }

        host.show(anchor)
        VideoSource.addListener(videoListener)

        // 之前选过但浮窗不在时暂存的视频：直接打开；否则提示"请选择视频"
        val pending = VideoSource.takePending()
        if (pending != null) maker.open(pending) else maker.showPrompt()
    }

    fun dismiss() = host.dismiss()

    private fun openPicker() {
        service.startActivity(
            Intent(service, VideoPickerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
