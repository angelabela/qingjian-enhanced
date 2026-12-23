package app.qingjian.inputmethod.core.store

/** 剪贴板历史一条；来源推断信息仅在本机保存，不同步到云端或局域网。 */
data class ClipItem(
    val text: String,
    val image: String?,
    val copiedAtSeconds: Long = 0L,
    val sourcePackage: String? = null,
    val sourceLabel: String? = null,
    val sourceConfidence: Int = 0,
    val sourceHow: String? = null,
    val sourceSite: String? = null,
)
