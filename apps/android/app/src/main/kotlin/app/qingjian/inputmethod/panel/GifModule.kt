package app.qingjian.inputmethod.panel

import android.content.Context
import android.view.View

/**
 * 视频转 GIF 模块的唯一生命周期所有者。
 *
 * 由 CustomGifManagerService 持有；视频转 GIF 浮窗、Canvas 框架和编辑控制器统一由新实现承载，
 * 并在关闭时按“取消任务 → 释放播放器 → 关闭 PopupWindow”的顺序清理。
 */
internal class GifModule(
    context: Context,
    private val anchor: View,
    dp: (Float) -> Float,
    private val onClosed: () -> Unit,
) {
    private val host = VideoToGifFloatingWindow(context, dp)
    private val panel = VideoToGifEditor(context, host, dp) { close() }
    private var closed = false

    fun show(): Boolean {
        if (closed || !anchor.isAttachedToWindow) return false
        return runCatching {
            host.show(anchor)
            if (!host.isShowing) return@runCatching false

            host.onDismiss = { close() }
            host.frame.title = "视频制作 GIF"
            host.frame.contentPrepare = panel::prepareVideoLayout
            host.frame.contentDraw = panel::draw
            host.frame.contentTouch = panel::onTouch
            host.frame.onClose = { close() }
            panel.activate()
            true
        }.getOrElse {
            host.dismiss()
            false
        }
    }

    fun openPicker() {
        if (!closed && host.isShowing) panel.openPicker()
    }

    fun close() {
        if (closed) return
        closed = true
        panel.dispose()
        host.dismiss()
        onClosed()
    }
}
