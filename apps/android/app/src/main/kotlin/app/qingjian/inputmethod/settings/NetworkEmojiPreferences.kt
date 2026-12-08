package app.qingjian.inputmethod.settings

import android.content.Context

/** 用户自定义网络表情搜索网址。 */
object NetworkEmojiPreferences {
    const val KEY_SEARCH_URL = "network_emoji_search_url"
    fun searchUrl(context: Context): String =
        Settings.preferences(context).getString(KEY_SEARCH_URL, "").orEmpty()
}
