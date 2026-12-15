package app.qingjian.inputmethod.panel

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/** Android Sharesheet 接收器：把音乐/视频 App 的分享网址交给下载面板。 */
class DownloadShareReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        val extracted = MusicShareLinkParser.extractUrl(sharedText)
        if (extracted.isBlank()) {
            Toast.makeText(this, "分享内容中没有识别到音乐或视频链接", Toast.LENGTH_SHORT).show()
        } else {
            val normalized = MusicShareLinkParser.parse(extracted)?.canonicalUrl ?: extracted
            getSharedPreferences("download_pro_share_handoff", Context.MODE_PRIVATE)
                .edit().putString("pending_url", normalized).apply()
            Toast.makeText(this, "已接收分享链接，打开青简下载面板将自动解析", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
