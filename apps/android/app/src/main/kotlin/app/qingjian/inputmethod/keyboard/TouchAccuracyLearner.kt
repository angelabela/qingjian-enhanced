package app.qingjian.inputmethod.keyboard

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import kotlin.math.max

/**
 * 「按得更准」的本机触点学习器。
 *
 * 只保存归一化触点偏移、字母转移计数和纠错计数；不保存原始输入文本、不联网。
 */
internal class TouchAccuracyLearner(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private data class TapSample(
        val key: Char,
        val x: Float,
        val y: Float,
        val at: Long,
        val centerX: Float,
        val centerY: Float,
        val width: Float,
        val height: Float,
    )

    private var lastTap: TapSample? = null
    private var pendingCorrection: TapSample? = null
    private var inputPrefix: String = ""
    private var engineNextKeyProbabilities: Map<Char, Float> = emptyMap()
    private var chineseInput: Boolean = true
    private var learningAllowed: Boolean = true
    private var observedResetVersion = prefs.getLong(KEY_RESET_VERSION, 0L)
    private var observedEnabled = prefs.getBoolean(KEY_ENABLED, true)

    private fun syncState() {
        val version = prefs.getLong(KEY_RESET_VERSION, 0L)
        val enabledNow = prefs.getBoolean(KEY_ENABLED, true)
        if (version != observedResetVersion || enabledNow != observedEnabled) {
            clearSequence()
            observedResetVersion = version
            observedEnabled = enabledNow
        }
    }

    fun setInputContext(
        preedit: String,
        chinese: Boolean,
        allowed: Boolean,
        nextKeyProbabilities: Map<Char, Float> = emptyMap(),
    ) {
        syncState()
        inputPrefix = preedit.lowercase().filter { it in 'a'..'z' }.takeLast(8)
        engineNextKeyProbabilities = if (chinese && allowed && inputPrefix.isNotEmpty()) {
            nextKeyProbabilities.filterKeys { it in 'a'..'z' }
        } else {
            emptyMap()
        }
        chineseInput = chinese
        learningAllowed = allowed
        if (!allowed || !enabled()) clearSequence()
    }

    /** 样本不足时保持原始命中区；达到门槛后逐步释放学习结果，避免新用户被少量误触带偏。 */
    private fun learningConfidence(): Float {
        val samples = prefs.getInt(KEY_SAMPLE_COUNT, 0)
        return ((samples - MIN_CONFIDENCE_SAMPLES).toFloat() /
            (FULL_CONFIDENCE_SAMPLES - MIN_CONFIDENCE_SAMPLES)).coerceIn(0f, 1f)
    }

    fun hitOffsetX(): Float {
        syncState()
        return if (enabled() && learningAllowed) {
            prefs.getFloat(KEY_OFFSET_X, 0f) * learningConfidence()
        } else 0f
    }

    fun hitOffsetY(): Float {
        syncState()
        return if (enabled() && learningAllowed) {
            prefs.getFloat(KEY_OFFSET_Y, 0f) * learningConfidence()
        } else 0f
    }

    /** 返回命中区域每侧扩张量；只扩大当前上下文里概率较高的字母键。 */
    fun expansion(slotKey: Char, bounds: RectF): Pair<Float, Float> {
        syncState()
        if (!enabled() || !learningAllowed || !slotKey.isLetter()) return 0f to 0f
        val key = slotKey.lowercaseChar()
        val probability = nextProbability(key)
        val probabilityExpansion = ((probability - 0.07f) / 0.93f).coerceIn(0f, 1f) * MAX_PROBABILITY_EXPANSION
        val correctionCount = prefs.getInt("correction_$key", 0).coerceIn(0, 24)
        val correctionExpansion = correctionCount / 24f * MAX_CORRECTION_EXPANSION
        val scale = (probabilityExpansion + correctionExpansion)
            .coerceAtMost(MAX_TOTAL_EXPANSION) * learningConfidence()
        return bounds.width() * scale to bounds.height() * scale
    }

    /** 引擎当前 preedit 约束下一个拼音字母；再叠加本机真实输入转移统计。 */
    private fun nextProbability(key: Char): Float {
        val syllablePrefix = if (chineseInput) activePinyinPrefix(inputPrefix) else null
        val pinyinProbability = syllablePrefix?.let { prefix ->
            val next = PINYIN_SYLLABLES.asSequence()
                .filter { it.startsWith(prefix) && it.length > prefix.length }
                .map { it[prefix.length] }
                .toList()
            if (next.isEmpty()) 0f else next.count { it == key }.toFloat() / next.size
        } ?: 0f

        val previous = lastTap?.key
        val learnedProbability = if (previous != null) {
            val total = prefs.getInt("pair_total_$previous", 0)
            if (total <= 0) 0f else prefs.getInt("pair_${previous}_$key", 0).toFloat() / total
        } else 0f
        val engineProbability = engineNextKeyProbabilities[key] ?: 0f
        val contextualProbability = if (engineNextKeyProbabilities.isNotEmpty()) {
            engineProbability * 0.75f + learnedProbability * 0.25f
        } else {
            max(pinyinProbability, learnedProbability)
        }
        return contextualProbability.coerceIn(0f, 1f)
    }

    private fun activePinyinPrefix(value: String): String? {
        if (value.isEmpty()) return null
        for (start in value.indices) {
            val suffix = value.substring(start)
            if (PINYIN_SYLLABLES.any { it.startsWith(suffix) }) return suffix
        }
        return null
    }

    fun recordLetterTap(char: Char, x: Float, y: Float, bounds: RectF, now: Long) {
        syncState()
        if (!enabled() || !learningAllowed || !char.isLetter()) {
            clearSequence()
            return
        }
        val key = char.lowercaseChar()

        val correction = pendingCorrection
        if (correction != null && now - correction.at in 0..CORRECTION_WINDOW_MS &&
            areAdjacent(correction, key, bounds)
        ) {
            val dx = (correction.x - correction.centerX) / correction.width.coerceAtLeast(1f)
            val dy = (correction.y - correction.centerY) / correction.height.coerceAtLeast(1f)
            updateOffset(dx, dy, CORRECTION_ALPHA)
            val correctedKey = correction.key
            prefs.edit().putInt(
                "correction_$correctedKey",
                (prefs.getInt("correction_$correctedKey", 0) + 1).coerceAtMost(24),
            ).apply()
        }
        pendingCorrection = null

        val dx = (x - bounds.centerX()) / bounds.width().coerceAtLeast(1f)
        val dy = (y - bounds.centerY()) / bounds.height().coerceAtLeast(1f)
        updateOffset(dx, dy, SAMPLE_ALPHA)

        lastTap?.takeIf { now - it.at in 0..TRANSITION_WINDOW_MS }?.let { previous ->
            if (previous.key != key) {
                val total = prefs.getInt("pair_total_${previous.key}", 0)
                val count = prefs.getInt("pair_${previous.key}_$key", 0)
                prefs.edit()
                    .putInt("pair_total_${previous.key}", (total + 1).coerceAtMost(MAX_TRANSITIONS))
                    .putInt("pair_${previous.key}_$key", (count + 1).coerceAtMost(MAX_TRANSITIONS))
                    .apply()
            }
        }
        lastTap = TapSample(key, x, y, now, bounds.centerX(), bounds.centerY(), bounds.width(), bounds.height())
    }

    fun recordBackspace(now: Long, x: Float, y: Float, bounds: RectF) {
        syncState()
        if (!enabled() || !learningAllowed) {
            clearSequence()
            return
        }
        pendingCorrection = lastTap?.takeIf { now - it.at in 0..CORRECTION_WINDOW_MS }
        // 退格后下一键是替换样本，不应把错误键到替换键当成正常字母转移。
        lastTap = null
        updateOffset(
            (x - bounds.centerX()) / bounds.width().coerceAtLeast(1f),
            (y - bounds.centerY()) / bounds.height().coerceAtLeast(1f),
            SAMPLE_ALPHA,
        )
    }

    /** 数字、空格及功能键也贡献个人触点偏移，但不参与字母转移统计。 */
    fun recordOtherTap(x: Float, y: Float, bounds: RectF) {
        syncState()
        if (!enabled() || !learningAllowed) {
            clearSequence()
            return
        }
        updateOffset(
            (x - bounds.centerX()) / bounds.width().coerceAtLeast(1f),
            (y - bounds.centerY()) / bounds.height().coerceAtLeast(1f),
            SAMPLE_ALPHA,
        )
        clearSequence()
    }

    fun clearSequence() {
        lastTap = null
        pendingCorrection = null
    }

    private fun updateOffset(dx: Float, dy: Float, alpha: Float) {
        val count = prefs.getInt(KEY_SAMPLE_COUNT, 0)
        val oldX = prefs.getFloat(KEY_OFFSET_X, 0f)
        val oldY = prefs.getFloat(KEY_OFFSET_Y, 0f)
        val nextX = oldX * (1f - alpha) + dx * alpha
        val nextY = oldY * (1f - alpha) + dy * alpha
        prefs.edit()
            .putFloat(KEY_OFFSET_X, nextX.coerceIn(-MAX_OFFSET, MAX_OFFSET))
            .putFloat(KEY_OFFSET_Y, nextY.coerceIn(-MAX_OFFSET, MAX_OFFSET))
            .putInt(KEY_SAMPLE_COUNT, (count + 1).coerceAtMost(MAX_TRANSITIONS))
            .apply()
    }

    private fun areAdjacent(previous: TapSample, currentKey: Char, current: RectF): Boolean {
        if (previous.key == currentKey) return false
        val dx = (previous.centerX - current.centerX()) /
            ((previous.width + current.width()) * 0.5f).coerceAtLeast(1f)
        val dy = (previous.centerY - current.centerY()) /
            ((previous.height + current.height()) * 0.5f).coerceAtLeast(1f)
        return dx * dx + dy * dy <= 2.8f
    }

    fun enabled(): Boolean = prefs.getBoolean(KEY_ENABLED, true)

    companion object {
        const val PREFS = "touch_accuracy"
        const val KEY_ENABLED = "enabled"
        private const val KEY_OFFSET_X = "offset_x"
        private const val KEY_OFFSET_Y = "offset_y"
        private const val KEY_SAMPLE_COUNT = "sample_count"
        private const val KEY_RESET_VERSION = "reset_version"
        private const val MAX_OFFSET = 0.18f
        private const val MAX_PROBABILITY_EXPANSION = 0.12f
        private const val MAX_CORRECTION_EXPANSION = 0.04f
        private const val MAX_TOTAL_EXPANSION = 0.14f
        private const val SAMPLE_ALPHA = 0.06f
        private const val CORRECTION_ALPHA = 0.16f
        private const val CORRECTION_WINDOW_MS = 1_800L
        private const val TRANSITION_WINDOW_MS = 2_500L
        private const val MAX_TRANSITIONS = 10_000
        private const val MIN_CONFIDENCE_SAMPLES = 12
        private const val FULL_CONFIDENCE_SAMPLES = 48



        // 与引擎当前拼音 preedit 配合：仅用于估算下一个合法拼音字母，不取代引擎候选排序。
        private val PINYIN_SYLLABLES = """
            a ai an ang ao e ei en eng er o ou
            ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu
            pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pu
            ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu
            fa fan fang fei fen feng fo fou fu
            da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo
            ta tai tan tang tao te teng ti tian tiao tie ting tong tou tu tuan tui tun tuo
            na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve
            la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve
            ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo
            ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo
            ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo
            zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo
            cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo
            sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo
            re ren reng ri rong rou ru ruan rui run ruo
            za zai zan zang zao ze zei zen zeng zi zong zou zu zuan zui zun zuo
            ca cai can cang cao ce cen ceng ci cong cou cu cuan cui cun cuo
            sa sai san sang sao se sen seng si song sou su suan sui sun suo
            ye yao yue yuan yun yin ying yi you yu
            wa wai wan wang wei wen weng wo wu
            ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun
            qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun
            xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun
            bi bie biao bian
            zong zou zui zun zuo
        """.trimIndent().split(Regex("\\s+")).distinct()

        fun isEnabled(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ENABLED, true)

        fun setEnabled(context: Context, enabled: Boolean) {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_ENABLED, enabled).apply()
        }

        /** 清除本机学习统计，但保留用户是否启用「按得更准」的选择。 */
        fun reset(context: Context) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val enabled = prefs.getBoolean(KEY_ENABLED, true)
            val resetVersion = prefs.getLong(KEY_RESET_VERSION, 0L) + 1L
            prefs.edit().clear().putBoolean(KEY_ENABLED, enabled)
                .putLong(KEY_RESET_VERSION, resetVersion).apply()
        }
    }
}
