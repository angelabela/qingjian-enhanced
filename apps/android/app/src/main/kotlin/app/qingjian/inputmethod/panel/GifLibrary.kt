package app.qingjian.inputmethod.panel

import android.content.Context
import android.content.Intent
import java.io.File
import java.util.UUID

/** 私有 GIF 库：与现有表情面板读取的 user/custom-gifs 目录保持一致。 */
internal object GifLibrary {
    private const val ACTION_CHANGED = "app.qingjian.inputmethod.action.CUSTOM_EMOJI_CHANGED"

    fun directory(context: Context): File =
        File(context.filesDir, "user/custom-gifs").apply { if (!exists()) mkdirs() }

    fun newFile(context: Context): File =
        File(directory(context), "custom-${UUID.randomUUID()}.gif")

    fun notifyChanged(context: Context) {
        context.sendBroadcast(Intent(ACTION_CHANGED).setPackage(context.packageName))
    }
}
