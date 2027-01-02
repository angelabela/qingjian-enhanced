package app.qingjian.inputmethod.settings

import android.content.Context
import android.graphics.Typeface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Font catalog shared by the settings preview, candidate strip and keyboard painter.
 * Custom font files are copied into app-private storage; no external URI permission is
 * needed after import and the font never leaves the device.
 */
object FontRegistry {
    const val PREF_CUSTOM_FONTS = "custom_font_catalog"
    const val ACTION_FONTS_CHANGED = "app.qingjian.inputmethod.FONTS_CHANGED"
    const val EXTRA_TARGET_KEY = "font_target_key"

    data class FontOption(val id: String, val label: String, val family: String, val filePath: String? = null)

    private val typefaceCache = mutableMapOf<String, Typeface>()

    fun options(context: Context): List<FontOption> {
        val builtIns = Settings.FontFamily.entries.map { FontOption(it.name, it.label, it.family) }
        val raw = Settings.preferences(context).getString(PREF_CUSTOM_FONTS, null) ?: return builtIns
        val custom = runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id").takeIf { it.startsWith("custom:") } ?: return@mapNotNull null
                val file = File(fontDirectory(context), item.optString("file"))
                if (!file.isFile || file.length() <= 0L) return@mapNotNull null
                FontOption(id, item.optString("name", "自定义字体"), "", file.absolutePath)
            }
        }.getOrDefault(emptyList())
        return builtIns + custom
    }

    fun label(context: Context, id: String?): String =
        options(context).firstOrNull { it.id == id }?.label
            ?: Settings.FontFamily.of(id).label

    fun family(context: Context, id: String?): String =
        options(context).firstOrNull { it.id == id }?.family
            ?: Settings.FontFamily.of(id).family

    fun filePath(context: Context, id: String?): String? =
        options(context).firstOrNull { it.id == id }?.filePath

    @Synchronized
    fun typeface(context: Context, id: String?, weight: Int = 400): Typeface {
        val option = options(context).firstOrNull { it.id == id }
        val path = option?.filePath
        val family = option?.family?.takeIf { it.isNotBlank() } ?: Settings.FontFamily.of(id).family
        val normalizedWeight = weight.coerceIn(100, 900)
        val cacheKey = "${id ?: Settings.FontFamily.DEFAULT.name}|${path.orEmpty()}|$normalizedWeight"
        return typefaceCache.getOrPut(cacheKey) {
            val base = path?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
                ?: Typeface.create(family, Typeface.NORMAL)
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                Typeface.create(base, normalizedWeight, false)
            } else {
                Typeface.create(base, if (normalizedWeight >= 600) Typeface.BOLD else Typeface.NORMAL)
            }
        }
    }

    fun addImported(context: Context, displayName: String, source: java.io.InputStream): FontOption {
        val directory = fontDirectory(context).apply { mkdirs() }
        val id = "custom:" + java.util.UUID.randomUUID().toString().replace("-", "")
        val extension = if (displayName.substringAfterLast('.', "").lowercase() == "otf") ".otf" else ".ttf"
        val fileName = id.removePrefix("custom:") + extension
        val target = File(directory, fileName)
        try {
            source.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 32L * 1024L * 1024L) { "字体文件超过 32 MB" }
                        output.write(buffer, 0, count)
                    }
                    require(total > 0L) { "字体文件为空" }
                }
            }
            // Validate before persisting it in the catalog.
            Typeface.createFromFile(target.absolutePath)
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
        val prefs = Settings.preferences(context)
        val catalog = runCatching { JSONArray(prefs.getString(PREF_CUSTOM_FONTS, "[]")) }.getOrDefault(JSONArray())
        catalog.put(JSONObject().put("id", id).put("name", displayName.substringBeforeLast('.').take(48).ifBlank { "自定义字体" }).put("file", fileName))
        prefs.edit().putString(PREF_CUSTOM_FONTS, catalog.toString()).apply()
        return FontOption(id, displayName.substringBeforeLast('.').ifBlank { "自定义字体" }, "", target.absolutePath)
    }

    private fun fontDirectory(context: Context) = File(context.filesDir, "fonts")
}
