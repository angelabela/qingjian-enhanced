package app.qingjian.inputmethod.settings.page

import android.view.View
import app.qingjian.inputmethod.R
import app.qingjian.inputmethod.settings.NetworkEmojiPreferences
import app.qingjian.inputmethod.settings.Settings

/** 用户自定义网络表情图片搜索网址。 */
class NetworkEmojiSettingsActivity : PageActivity() {
    override val title = R.string.page_network_emoji_settings

    override fun content(): List<View> {
        val prefs = Settings.preferences(this)
        val current = NetworkEmojiPreferences.searchUrl(this)
        return listOf(
            ui.group(
                null,
                ui.input(
                    "搜索网址模板",
                    current,
                    "填写你有权访问的图片搜索网址；在需要插入关键词的位置写 {query}。程序会自动把“动态表情”和当前候选词合并后编码填入。若不写占位符，则自动追加 q= 参数。",
                    secret = false,
                ) { value ->
                    prefs.edit().putString(NetworkEmojiPreferences.KEY_SEARCH_URL, value.trim()).apply()
                },
                footer = "仅在点击候选栏表情图标或打开网络表情分类时请求。网址必须使用 HTTPS；网站需在返回页面中提供可识别的图片地址。网站登录、验证码、动态脚本加载或访问限制不会被绕过。",
            ),
        )
    }
}
