package app.qingjian.inputmethod.keyboard

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import app.qingjian.inputmethod.R
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.settings.Settings
import java.io.File
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

/** 系统模式沿用 Android 系统按键音；其他模式播放 APK 内置短音。 */
object KeySounds {
    @Volatile private var pool: SoundPool? = null
    private val loadedSamples = mutableSetOf<Int>()
    private var sampleIds: Map<Settings.KeySoundStyle, Int> = emptyMap()
    private var burstSampleIds: Map<Int, Int> = emptyMap()
    private var burstLoadStarted = false
    private val assetLoader = Executors.newSingleThreadExecutor { task ->
        Thread(task, "key-sound-assets").apply { isDaemon = true }
    }

    /** 输入法启动时预热已有按键音；迸出音效资源在后台解压，不阻塞键盘首帧。 */
    fun preload(context: Context) {
        val prefs = Settings.preferences(context)
        if (!prefs.getBoolean(Settings.KEY_KEY_SOUND, false)) return
        ensurePool(context.applicationContext) ?: return
        val effectPrefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
        if (effectPrefs.getBoolean(KEY_CLICK_BURST, false)) scheduleBurstSamples(context.applicationContext)
    }

    fun play(context: Context, key: Key) {
        val prefs = Settings.preferences(context)
        if (!prefs.getBoolean(Settings.KEY_KEY_SOUND, false)) return
        // 点击粒子效果设置保存在 dynamic_background；声音总开关/普通音色仍在 settings。
        val effectPrefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
        if (effectPrefs.getBoolean(KEY_CLICK_BURST, false)) {
            val shape = effectPrefs.getInt(KEY_CLICK_BURST_SHAPE, 0).coerceIn(0, 4)
            if (playBurst(context.applicationContext, shape)) return
        }
        val style = Settings.KeySoundStyle.of(prefs.getString(Settings.KEY_KEY_SOUND_STYLE, null))
        if (style == Settings.KeySoundStyle.SYSTEM) playSystem(context, key) else playBundled(context, style)
    }

    /** 特效开关打开或切换形状时提前准备五种独立音效，避免首次点击等待解压。 */
    fun prepareClickBurst(context: Context) {
        ensurePool(context.applicationContext) ?: return
        scheduleBurstSamples(context.applicationContext)
    }

    private fun playBurst(context: Context, shape: Int): Boolean {
        val soundPool = ensurePool(context) ?: return false
        scheduleBurstSamples(context)
        val sample = synchronized(this) { burstSampleIds[shape] }
        if (sample != null && synchronized(this) { sample in loadedSamples }) {
            soundPool.play(sample, 0.68f, 0.68f, 2, 0, 1f)
        }
        // 资源后台加载期间不叠加系统音或默认音，避免一次按键发出两种声音。
        return true
    }

    private fun playSystem(context: Context, key: Key) {
        val effect = when (key) {
            is Key.Space -> AudioManager.FX_KEYPRESS_SPACEBAR
            is Key.Enter -> AudioManager.FX_KEYPRESS_RETURN
            Key.Backspace -> AudioManager.FX_KEYPRESS_DELETE
            else -> AudioManager.FX_KEYPRESS_STANDARD
        }
        val enabled = runCatching {
            android.provider.Settings.System.getInt(
                context.contentResolver,
                android.provider.Settings.System.SOUND_EFFECTS_ENABLED,
                1,
            ) != 0
        }.getOrDefault(true)
        if (enabled) runCatching { context.getSystemService(AudioManager::class.java)?.playSoundEffect(effect) }
    }

    @Synchronized
    private fun playBundled(context: Context, style: Settings.KeySoundStyle) {
        val soundPool = ensurePool(context) ?: return
        val sample = sampleIds[style] ?: return
        if (sample in loadedSamples) soundPool.play(sample, 0.62f, 0.62f, 1, 0, 1f)
    }

    @Synchronized
    private fun ensurePool(context: Context): SoundPool? {
        pool?.let { return it }
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val created = SoundPool.Builder().setMaxStreams(6).setAudioAttributes(attributes).build()
        created.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) synchronized(this) { loadedSamples += sampleId }
        }
        pool = created
        sampleIds = mapOf(
            Settings.KeySoundStyle.CRISP to created.load(context, R.raw.key_sound_crisp, 1),
            Settings.KeySoundStyle.SOFT to created.load(context, R.raw.key_sound_soft, 1),
            Settings.KeySoundStyle.MECHANICAL to created.load(context, R.raw.key_sound_mechanical, 1),
            Settings.KeySoundStyle.BUBBLE to created.load(context, R.raw.key_sound_bubble, 1),
        )
        return created
    }

    @Synchronized
    private fun scheduleBurstSamples(context: Context) {
        if (burstLoadStarted || burstSampleIds.size == 5) return
        val targetPool = ensurePool(context) ?: return
        burstLoadStarted = true
        assetLoader.execute {
            val extracted = runCatching { extractBurstFiles(context) }.getOrElse {
                synchronized(this) { if (pool === targetPool) burstLoadStarted = false }
                return@execute
            }
            synchronized(this) {
                if (pool !== targetPool) return@synchronized
                burstSampleIds = extracted.mapValues { (_, file) -> targetPool.load(file.absolutePath, 1) }
                if (burstSampleIds.size != 5) burstLoadStarted = false
            }
        }
    }

    private fun extractBurstFiles(context: Context): Map<Int, File> {
        val directory = File(context.cacheDir, "key_sounds_ime_v3")
        if (!directory.exists() && !directory.mkdirs()) error("Cannot create key sound cache")
        val result = linkedMapOf<Int, File>()
        ZipInputStream(context.assets.open("key_sounds_ime_v3.zip")).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (!entry.isDirectory && entry.name.startsWith("key_sounds/")) {
                    val baseName = entry.name.substringAfterLast('/').lowercase()
                    val shape = when {
                        baseName.startsWith("star_") -> 0
                        baseName.startsWith("heart_") -> 1
                        baseName.startsWith("petal_") -> 2
                        baseName.startsWith("snowflake_") -> 3
                        baseName.startsWith("note_") -> 4
                        else -> -1
                    }
                    if (shape >= 0) {
                        val file = File(directory, listOf("star", "heart", "petal", "snowflake", "note")[shape] + ".wav")
                        file.outputStream().use { output -> zip.copyTo(output) }
                        if (file.length() > 44L) result[shape] = file
                    }
                }
                zip.closeEntry()
            }
        }
        check(result.size == 5) { "Expected five click sound files, found ${result.size}" }
        return result
    }

    @Synchronized
    fun release() {
        pool?.release()
        pool = null
        loadedSamples.clear()
        sampleIds = emptyMap()
        burstSampleIds = emptyMap()
        burstLoadStarted = false
    }

    private const val KEY_CLICK_BURST = "keyboard_key_click_burst"
    private const val KEY_CLICK_BURST_SHAPE = "keyboard_key_click_burst_shape"
}
