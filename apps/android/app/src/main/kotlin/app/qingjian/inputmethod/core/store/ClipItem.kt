package app.qingjian.inputmethod.core.store

/** 剪贴板历史的一条；来源包名仅对本机新采集的记录可用。 */
data class ClipItem(
    val text: String,
    val image: String?,
    val copiedAtSeconds: Long = 0L,
    val sourcePackage: String? = null,
)
