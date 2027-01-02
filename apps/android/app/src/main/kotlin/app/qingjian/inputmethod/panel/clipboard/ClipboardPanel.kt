package app.qingjian.inputmethod.panel.clipboard

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.ClipData
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.RadialGradient
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Path
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.BlurMaskFilter
import android.os.SystemClock
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.PopupWindow
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import net.sourceforge.pinyin4j.PinyinHelper
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.text.TextWatcher
import android.text.Editable
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import app.qingjian.inputmethod.core.store.ClipItem
import app.qingjian.inputmethod.panel.clipboard.ClipClassifier
import app.qingjian.inputmethod.panel.clipboard.ClipKind
import app.qingjian.inputmethod.clipboard.ClipboardImageProvider
import app.qingjian.inputmethod.core.store.ClipboardStore
import app.qingjian.inputmethod.core.store.CodeView
import app.qingjian.inputmethod.core.store.PhraseItem
import app.qingjian.inputmethod.core.store.PhrasePage
import app.qingjian.inputmethod.core.store.PhraseRules
import app.qingjian.inputmethod.core.store.SettingChoices
import app.qingjian.inputmethod.scan.ScanContent
import app.qingjian.inputmethod.scan.WifiJoinActivity
import app.qingjian.inputmethod.keyboard.Haptics
import app.qingjian.inputmethod.keyboard.layout.Key
import java.lang.ref.WeakReference
import app.qingjian.inputmethod.panel.PanelActions
import app.qingjian.inputmethod.panel.PanelKind
import app.qingjian.inputmethod.panel.base.PanelIcons.Icon
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.Tabs
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.theme.Palette
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.pow

/**
 * 剪贴板与常用语：表头三个页签，下面一张张圆角卡片，点卡片上屏，点右边 ⌄ 展开。
 * - 剪贴板：展开后 + 常用语 / 拆词 / 删除；右上角清空（点两次）。文字原样显示，像代码的用等宽字体、不重排；图片显示缩略图，长按看大图。
 * - 常用语：底下一排分组，展开后 编辑 / 移至首位 / 删除；右上角 + 新加一条。
 * 数据在 Rust 侧（[ClipboardStore]），这里每次改完拿回整份列表重画。
 */
@SuppressLint("ViewConstructor")
class ClipboardPanel(
    context: Context,
    palette: Palette,
    actions: PanelActions,
    headerHeight: Float,
    phrasesFirst: Boolean,
    private val backdropRenderer: ((Canvas, Long, Float, Float, Float) -> Unit)? = null,
) : PanelView(context, palette, actions, headerHeight) {
    /** 剪贴板与常用语由输入法通用工具栏中的两个图标分别打开，不再绘制面板内切换栏。 */
    private val showingPhrases = phrasesFirst
    override val hasHeader get() = false
    private val pageAddButton = RectF()
    private val pageAddHit = RectF()
    // 首帧不在 UI 线程同步读取 Rust 剪贴板存储；列表在后台加载完成后再填充。
    private var clips: List<ClipItem> = emptyList()
    private var clipLoading = !showingPhrases
    private var clipLoadGeneration = 0
    private var pendingClipLoad: java.util.concurrent.Future<*>? = null
    private var searchQuery = ""
    private data class ClipSearchEntry(val sourceIndex: Int, val text: String, val alternatives: Array<String>) {
        fun find(query: String): Int {
            if (query.isEmpty()) return 0
            val last = alternatives.size - query.length
            if (last < 0) return -1
            for (start in 0..last) {
                var matched = true
                for (offset in query.indices) {
                    if (query[offset] !in alternatives[start + offset]) {
                        matched = false
                        break
                    }
                }
                if (matched) return start
            }
            return -1
        }
    }
    private var clipSearchEntries: List<ClipSearchEntry> = emptyList()
    private var clipIndexGeneration = 0
    private var pendingIndex: java.util.concurrent.Future<*>? = null
    private var clipCategoryByIndex: List<Set<String>> = emptyList()
    private var categoryLabelsCache: List<Pair<String, String>> = emptyList()
    @Volatile private var visibleClipIndices: List<Int> = clips.indices.toList()
    /** 时间轴顺序独立于搜索索引：按日期分组，组内保留搜索排序。 */
    private var timelineClipIndices: List<Int> = clips.indices.toList()
    private var timelineDateKeys: List<String> = emptyList()
    private var timelineDateCounts: Map<String, Int> = emptyMap()
    private data class DateHeaderLayout(val key: String, val count: Int, val top: Float, val width: Float)
    private val dateHeaderLayouts = ArrayList<DateHeaderLayout>()
    private val collapsedDateKeys = LinkedHashSet<String>()
    private val dateCollapseProgress = HashMap<String, Float>()
    private val dateCollapseAnimators = HashMap<String, ValueAnimator>()
    private var dateItemRanks = IntArray(0)
    private var dateGroupSizes: Map<String, Int> = emptyMap()

    private fun rebuildTimelineIndices() {
        val grouped = visibleClipIndices.groupBy { sourceIndex ->
            clips.getOrNull(sourceIndex)?.let(::dateKeyOfItem) ?: "未知日期"
        }
        timelineClipIndices = grouped.entries
            .sortedByDescending { entry ->
                entry.value.maxOfOrNull { clips.getOrNull(it)?.copiedAtSeconds ?: 0L } ?: 0L
            }
            .flatMap { it.value }
        timelineDateKeys = timelineClipIndices.map { sourceIndex ->
            clips.getOrNull(sourceIndex)?.let(::dateKeyOfItem) ?: "未知日期"
        }
        timelineDateCounts = timelineDateKeys.groupingBy { it }.eachCount()
        val seen = HashMap<String, Int>()
        dateItemRanks = IntArray(timelineDateKeys.size) { index ->
            val key = timelineDateKeys[index]
            val rank = seen[key] ?: 0
            seen[key] = rank + 1
            rank
        }
        dateGroupSizes = timelineDateCounts
        collapsedDateKeys.retainAll(grouped.keys)
        dateCollapseProgress.keys.retainAll(grouped.keys)
    }

    /** 日期组错峰展开：中间条目先长出，收缩时两端先向中间消失。 */
    private fun dateItemProgress(key: String, index: Int): Float {
        val base = dateCollapseProgress[key] ?: if (key in collapsedDateKeys) 0f else 1f
        val size = dateGroupSizes[key] ?: 0
        val rank = dateItemRanks.getOrNull(index) ?: -1
        if (rank < 0 || size <= 1) return base.coerceIn(0f, 1f)
        val center = (size - 1) / 2f
        val maxDistance = center.coerceAtLeast(1f)
        val delay = (kotlin.math.abs(rank - center) / maxDistance) * 0.42f
        return ((base - delay) / (1f - delay)).coerceIn(0f, 1f)
    }

    private fun toggleDateGroup(key: String) {
        val collapsed = key in collapsedDateKeys
        val start = dateCollapseProgress[key] ?: if (collapsed) 0f else 1f
        val end = if (collapsed) 1f else 0f
        dateCollapseAnimators.remove(key)?.cancel()
        if (collapsed) collapsedDateKeys.remove(key) else collapsedDateKeys.add(key)
        dateCollapseAnimators[key] = ValueAnimator.ofFloat(start, end).apply {
            duration = 700L
            interpolator = android.view.animation.DecelerateInterpolator(1.15f)
            addUpdateListener {
                dateCollapseProgress[key] = it.animatedValue as Float
                arrange()
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    dateCollapseProgress[key] = end
                    if (end == 1f) dateCollapseProgress.remove(key)
                    dateCollapseAnimators.remove(key)
                    arrange()
                    invalidate()
                }
            })
            start()
        }
    }
    private var searchGeneration = 0
    private var pendingSearch: java.util.concurrent.Future<*>? = null

    private fun buildClipSearchEntries(items: List<ClipItem>): List<ClipSearchEntry> =
        items.mapIndexed { index, item ->
            val alternatives = ArrayList<String>(item.text.length)
            item.text.forEach { ch ->
                when {
                    ch.isWhitespace() -> Unit
                    ch in '\u4e00'..'\u9fff' -> {
                        val initials = PinyinHelper.toHanyuPinyinStringArray(ch).orEmpty()
                            .mapNotNull { it.firstOrNull()?.lowercaseChar()?.takeIf { letter -> letter in 'a'..'z' } }
                            .distinct().joinToString("")
                        alternatives += initials.ifEmpty { ch.toString() }
                    }
                    else -> alternatives += ch.lowercaseChar().toString()
                }
            }
            ClipSearchEntry(index, item.text, alternatives.toTypedArray())
        }

    /**
     * 拼音索引与智能分类都在后台构建；剪贴板条目新增/刷新时不再让主线程逐字转拼音、跑规则。
     * generation 防止较早的异步结果覆盖更新的剪贴板快照。
     */
    private fun rebuildClipSearchIndex() {
        val snapshot = clips.toList()
        val generation = ++clipIndexGeneration
        pendingSearch?.cancel(true)
        pendingIndex?.cancel(true)
        visibleClipIndices = snapshot.indices.toList()
        rebuildTimelineIndices()
        // 文本集合未变时保留 StaticLayout 缓存，显著降低打开面板首帧卡顿。
        val signature = snapshot.joinToString("\u0001") {
            "${it.copiedAtSeconds}\u0000${it.text.length}\u0000${it.image.orEmpty()}"
        }
        if (signature != clipLayoutSignature) {
            clipLayoutSignature = signature
            layouts.clear()
        }
        arrange()
        invalidate()
        pendingIndex = CLIPBOARD_INDEX_EXECUTOR.submit {
            val entries = buildClipSearchEntries(snapshot)
            if (Thread.currentThread().isInterrupted) return@submit
            val categories = snapshot.map(::categoriesForClip)
            if (Thread.currentThread().isInterrupted) return@submit
            val counts = categories.asSequence().flatten().groupingBy { it }.eachCount()
            val labels = counts.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { (id, _) -> id to id }
            post {
                if (generation != clipIndexGeneration) return@post
                pendingIndex = null
                clipSearchEntries = entries
                clipCategoryByIndex = categories
                categoryLabelsCache = labels
                lastCompletedSearchQuery = ""
                lastCompletedSearchResults = entries
                if (activeClipCategory != null && labels.none { it.first == activeClipCategory }) {
                    activeClipCategory = null
                }
                scheduleClipSearch(searchQuery)
            }
        }
    }

    private fun scheduleClipSearch(raw: String) {
        val query = raw.lowercase().filterNot(Char::isWhitespace)
        val generation = ++searchGeneration
        pendingSearch?.cancel(true)
        val category = activeClipCategory
        if (query.isEmpty()) {
            visibleClipIndices = clips.indices.filter {
                category == null || category in clipCategoryByIndex.getOrNull(it).orEmpty()
            }
            rebuildTimelineIndices()
            layouts.clear()
            arrange()
            invalidate()
            return
        }
        val allEntries = clipSearchEntries
        val categorySnapshot = clipCategoryByIndex
        val previousQuery = lastCompletedSearchQuery
        val previousResults = lastCompletedSearchResults
        val base = if (query.startsWith(previousQuery)) previousResults else allEntries
        pendingSearch = CLIPBOARD_SEARCH_EXECUTOR.submit {
            val head = ArrayList<Int>()
            val rest = ArrayList<Int>()
            for (entry in base) {
                if (Thread.currentThread().isInterrupted) return@submit
                if (category != null && category !in categorySnapshot.getOrNull(entry.sourceIndex).orEmpty()) continue
                val position = entry.find(query)
                if (position == 0) head += entry.sourceIndex
                else if (position > 0) rest += entry.sourceIndex
            }
            val result = head + rest
            val resultSet = result.toHashSet()
            val completedEntries = base.filter { it.sourceIndex in resultSet }
            post {
                if (generation != searchGeneration || !isAttachedToWindow) return@post
                lastCompletedSearchQuery = query
                lastCompletedSearchResults = completedEntries
                visibleClipIndices = result
                rebuildTimelineIndices()
                layouts.clear()
                arrange()
                invalidate()
            }
        }
    }

    private var lastCompletedSearchQuery = ""
    private var lastCompletedSearchResults: List<ClipSearchEntry> = clipSearchEntries
    private fun clipSourceIndex(index: Int): Int = timelineClipIndices.getOrNull(index) ?: -1
    private fun clipAt(index: Int): ClipItem? = clips.getOrNull(clipSourceIndex(index))
    private var searchEditing = false
    private var searchWidthProgress = 0f
    private var searchWidthAnimator: ValueAnimator? = null
    private var categoryExpanded = false
    private var categoryExpandProgress = 0f
    private var categoryExpandAnimator: ValueAnimator? = null
    private var categoryAppearStartedAt = 0L
    private var categoryAnimationSignature: List<String> = emptyList()
    private var categoryFloatPhase = 0f
    private var categoryFloatAnimator: ValueAnimator? = null
    private var activeClipCategory: String? = null
    private val sourceAppLabelCache = HashMap<String, String>()
    private var categoryListTransitionProgress = 1f
    private var categoryListTransitionAnimator: ValueAnimator? = null
    private fun animateCategoryListTransition() {
        categoryListTransitionAnimator?.cancel()
        categoryListTransitionProgress = 0f
        categoryListTransitionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 360L
            interpolator = android.view.animation.DecelerateInterpolator(1.25f)
            addUpdateListener {
                categoryListTransitionProgress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    categoryListTransitionProgress = 1f
                    categoryListTransitionAnimator = null
                    invalidate()
                }
            })
            start()
        }
    }
    private val categoryRect = RectF()
    private val categoryGridRect = RectF()
    private var categoryGridScrollOffset = 0f
    private val categoryGridScroll = scrollable(false, friction = 0.012f, elastic = true) { x, y -> categoryExpanded && categoryGridRect.contains(x, y) }
    private val categoryChipRects = ArrayList<Pair<String, RectF>>()
    private val dateHeaderRects = ArrayList<Pair<String, RectF>>()
    private var dateHeaderTouchKey: String? = null
    private var dateHeaderTouchX = 0f
    private var dateHeaderTouchY = 0f
    private var dateHeaderTouchRect = RectF()
    private var dateHeaderLongPressed = false
    private var translateActionTracking = false
    private var translateActionIndex = -1
    private var translateActionLongPressed = false
    private var translateActionDownX = 0f
    private var translateActionDownY = 0f
    private val translateActionLongPressRunnable = Runnable {
        val index = translateActionIndex
        if (translateActionTracking && index >= 0) {
            translateActionLongPressed = true
            clipAt(index)?.text?.trim()?.takeIf(String::isNotBlank)?.let(::showTranslateLanguagePicker)
        }
    }

    private var datePickerPopup: PopupWindow? = null
    private var datePickerAnimator: ValueAnimator? = null
    private var dateScrollAnimator: ValueAnimator? = null
    private val dateHeaderLongPressRunnable = Runnable {
        val key = dateHeaderTouchKey ?: return@Runnable
        dateHeaderLongPressed = true
        showDatePicker(key)
        Haptics.tap(context)
    }
    /**
     * 标签直接从每条剪贴板内容推导：先识别结构，再生成具体描述。
     * 网址标签带域名，代码标签尽量识别语言；无法细分时才回退到文本类型。
     * 分类在本机完成，不上传剪贴板原文。
     */
    // 宿主背景的 1/24 采样底片；绘制内容由 InputPanel 的真实 Stack 背景提供。
    private var glassBackdrop: Bitmap? = null
    private var glassBackdropCanvas: Canvas? = null
    private var glassBackdropShader: BitmapShader? = null
    private val glassBackdropMatrix = Matrix()
    private val glassBackdropPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        isFilterBitmap = true
    }
    private var glassBackdropAnimator: ValueAnimator? = null
    private var lastBackdropUpdateAtMs = 0L
    private val glassShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassFilmPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassPressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ink.dp(1.2f)
    }
    private val glassFilmShader = LinearGradient(
        0f, 0f, 0f, 1f,
        intArrayOf(0x48FFFFFF, 0x14FFFFFF),
        floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
    )
    private val glassRimShader = LinearGradient(
        0f, 0f, 1f, 1f,
        intArrayOf(0xCCFFFFFF.toInt(), 0x18FFFFFF, 0x66FFFFFF),
        floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
    )
    private val glassFilmMatrix = Matrix()
    private val glassRimMatrix = Matrix()
    private val glassInnerBounds = RectF()
    private val glassBackdropBounds = RectF()
    private val transitionLayerBounds = RectF()
    private val deleteLayerBounds = RectF()
    private val revealLayerBounds = RectF()
    private val bodyRevealBoundsRect = RectF()
    private val rowCardBounds = RectF()

    private fun createGlassBackdrop(w: Int, h: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(
            maxOf(1, w / 24), maxOf(1, h / 24), Bitmap.Config.ARGB_8888,
        )
        glassBackdropCanvas = Canvas(bitmap)
        return bitmap
    }

    /** 用宿主本帧的真实背景绘制器更新采样位图；不再自行生成另一套三色渐变。 */
    private fun updateBackdrop(time: Long) {
        val bmp = glassBackdrop ?: return
        val target = glassBackdropCanvas ?: return
        if (bmp.isRecycled || width <= 0 || height <= 0) return
        // 宿主动态背景本身约 32ms 一帧；按相同节奏采样，避免 60fps 重复读取视频帧。
        if (lastBackdropUpdateAtMs != 0L && time - lastBackdropUpdateAtMs < 28L) return
        lastBackdropUpdateAtMs = time
        target.drawColor(palette.board, android.graphics.PorterDuff.Mode.SRC)
        if (backdropRenderer != null) {
            val sx = bmp.width / width.toFloat()
            val sy = bmp.height / height.toFloat()
            target.save()
            target.scale(sx, sy)
            val location = IntArray(2)
            getLocationInWindow(location)
            backdropRenderer.invoke(target, time, location[0].toFloat(), location[1].toFloat(), minOf(sx, sy))
            target.restore()
        }
        glassBackdropShader?.setLocalMatrix(null)
    }

    private fun startGlassBackdropAnimation() {
        if (glassBackdropAnimator?.isRunning == true) return
        glassBackdropAnimator?.cancel()
        glassBackdropAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 12000L
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { invalidate() }
            start()
        }
    }

    private fun stopGlassBackdropAnimation() {
        glassBackdropAnimator?.cancel()
        glassBackdropAnimator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!showingPhrases && backdropRenderer != null) startGlassBackdropAnimation()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        glassBackdrop?.takeUnless { it.isRecycled }?.recycle()
        glassBackdrop = createGlassBackdrop(w, h)
        glassBackdropShader = glassBackdrop?.let {
            BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        updateBackdrop(SystemClock.uptimeMillis())
        invalidate()
    }

    /** 条目背景：半透明磨砂底色+柔和边缘描线，让面板背景透出。 */
    /** 剪贴板专用玻璃卡片：局部柔化色块 + 白膜 + 双层边缘高光。旧 Android 使用软件绘制，不依赖 RenderEffect。 */
    private fun drawGlassClipboardSurface(
        canvas: Canvas,
        rect: RectF,
        itemIndex: Int,
        enterOffset: Float,
        dx: Float,
    ) {
        val save = canvas.save()
        val radius = ink.dp(18f)
        val bounds = glassBackdropBounds.apply { set(rect) }

        // 三层柔和投影，完整保留上传文件的悬浮厚度。
        glassShadowPaint.shader = null
        glassShadowPaint.color = 0x22000000
        for (layer in 1..3) {
            val offset = layer * ink.dp(1f)
            canvas.drawRoundRect(bounds.left, bounds.top + offset, bounds.right,
                bounds.bottom + offset, radius, radius, glassShadowPaint)
        }

        // 背景位图按整张面板定位，滚动时材质不跟着卡片移动，形成透过磨砂玻璃观察底图的效果。
        val bitmap = glassBackdrop
        val shader = glassBackdropShader
        if (bitmap != null && shader != null && !bitmap.isRecycled && width > 0 && height > 0) {
            glassBackdropMatrix.setScale(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
            // 背景固定在面板坐标系：只抵消当前卡片的水平拖动/退出与入场平移。
            glassBackdropMatrix.postTranslate(-dx, -enterOffset)
            shader.setLocalMatrix(glassBackdropMatrix)
            glassBackdropPaint.shader = shader
            canvas.drawRoundRect(bounds, radius, radius, glassBackdropPaint)
        } else {
            glassBackdropPaint.shader = null
            glassBackdropPaint.color = 0xFF252B45.toInt()
            canvas.drawRoundRect(bounds, radius, radius, glassBackdropPaint)
        }

        // 玻璃白膜：顶部更亮、底部渐淡。
        glassFilmMatrix.setScale(1f, bounds.height().coerceAtLeast(1f))
        glassFilmMatrix.postTranslate(bounds.left, bounds.top)
        glassFilmShader.setLocalMatrix(glassFilmMatrix)
        glassFilmPaint.shader = glassFilmShader
        canvas.drawRoundRect(bounds, radius, radius, glassFilmPaint)

        // 手指按压光斑。长按删除的既有手势负责命中条目，这里只叠加视觉反馈。
        if (swipeTracking && swipeClipIndex == itemIndex) {
            // swipeDownX/Y 是原始触摸坐标；只抵消卡片水平位移和入场平移。
            val px = swipeDownX - dx
            val py = swipeDownY - enterOffset
            glassPressPaint.shader = RadialGradient(px, py, ink.dp(110f),
                0x55FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(bounds, radius, radius, glassPressPaint)
        }

        // 折射边缘高光：左上亮、中间暗、右下微亮。
        glassRimPaint.color = Color.WHITE
        glassRimPaint.strokeWidth = ink.dp(1.2f)
        glassRimMatrix.setScale(bounds.width().coerceAtLeast(1f), bounds.height().coerceAtLeast(1f))
        glassRimMatrix.postTranslate(bounds.left, bounds.top)
        glassRimShader.setLocalMatrix(glassRimMatrix)
        glassRimPaint.shader = glassRimShader
        canvas.drawRoundRect(bounds, radius, radius, glassRimPaint)

        // 内侧细边保留第二层玻璃边缘。
        glassRimPaint.shader = null
        glassRimPaint.color = 0x226B829B
        glassRimPaint.strokeWidth = ink.dp(0.65f)
        glassInnerBounds.set(
            bounds.left + ink.dp(1.4f), bounds.top + ink.dp(1.4f),
            bounds.right - ink.dp(1.4f), bounds.bottom - ink.dp(1.4f),
        )
        canvas.drawRoundRect(glassInnerBounds, radius - ink.dp(1.4f), radius - ink.dp(1.4f), glassRimPaint)
        glassRimPaint.strokeWidth = ink.dp(1.2f)
        canvas.restoreToCount(save)
    }

    private fun drawFrostedClipCard(canvas: Canvas, rect: RectF) {
        val base = palette.surface
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(160, Color.red(base), Color.green(base), Color.blue(base))
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(rect, ink.dp(12f), ink.dp(12f), fill)
        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(72, Color.red(palette.text), Color.green(palette.text), Color.blue(palette.text))
            style = Paint.Style.STROKE
            strokeWidth = ink.dp(0.7f)
        }
        canvas.drawRoundRect(rect, ink.dp(12f), ink.dp(12f), border)
    }

    private fun categoriesForClip(item: ClipItem): Set<String> =
        if (!item.image.isNullOrBlank()) linkedSetOf("图片内容") else categoriesForText(item.text)

    private fun categoriesForText(value: String): Set<String> {
        val result = ClipClassifier.analyze(value)
        val trimmed = value.trim()
        val hasChinese = trimmed.any { it in '\u4e00'..'\u9fff' }
        val hasLatin = trimmed.any { it in 'a'..'z' || it in 'A'..'Z' }
        val primary = when (result.kind) {
            ClipKind.PHONE -> "电话号码"
            ClipKind.URL -> "网页链接"
            ClipKind.IP -> "IP地址"
            ClipKind.EMAIL -> "邮箱地址"
            ClipKind.ADDRESS -> "地址信息"
            ClipKind.CODE -> "代码片段"
            ClipKind.VERIFY -> "验证码"
            ClipKind.ID_CARD -> "身份证"
            ClipKind.BANK_CARD -> "银行卡"
            ClipKind.EXPRESS -> "快递单号"
            ClipKind.PLATE -> "车牌号码"
            ClipKind.WIFI -> "Wi-Fi信息"
            ClipKind.SOCIAL -> "社交账号"
            ClipKind.DATE_TIME -> "日期时间"
            ClipKind.TEXT -> when {
                trimmed.length >= 180 || trimmed.contains('\n') -> "长文本"
                hasChinese && hasLatin -> "中外混合文本"
                hasChinese -> "中文文本"
                hasLatin -> "外文文本"
                else -> "文本内容"
            }
        }
        val labels = linkedSetOf(primary)
        result.contains.forEach { kind ->
            labels += when (kind) {
                ClipKind.PHONE -> "含电话号码"
                ClipKind.URL -> "含网页链接"
                ClipKind.IP -> "含IP地址"
                ClipKind.EMAIL -> "含邮箱地址"
                ClipKind.ADDRESS -> "含地址信息"
                ClipKind.CODE -> "含代码片段"
                ClipKind.VERIFY -> "含验证码"
                ClipKind.ID_CARD -> "含身份证"
                ClipKind.BANK_CARD -> "含银行卡"
                ClipKind.EXPRESS -> "含快递单号"
                ClipKind.PLATE -> "含车牌号码"
                ClipKind.WIFI -> "含Wi-Fi信息"
                ClipKind.SOCIAL -> "含社交账号"
                ClipKind.DATE_TIME -> "含日期时间"
                ClipKind.TEXT -> "文本内容"
            }
        }
        return labels
    }

    private fun availableClipCategories(): List<Pair<String, String>> = categoryLabelsCache

    private var categoryRevealAnimator: ValueAnimator? = null

    private fun restartCategoryRevealAnimation() {
        categoryRevealAnimator?.cancel()
        categoryAppearStartedAt = android.os.SystemClock.uptimeMillis()
        val count = availableClipCategories().size
        val revealDuration = ((count - 1).coerceAtLeast(0) * CATEGORY_STAGGER_MS + CATEGORY_ITEM_REVEAL_MS).coerceAtLeast(260L)
        categoryRevealAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = revealDuration
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { invalidate() }
            start()
        }
    }

    private fun startCategoryFloatAnimation() {
        if (categoryFloatAnimator?.isRunning == true) return
        categoryFloatAnimator?.cancel()
        categoryFloatAnimator = ValueAnimator.ofFloat(0f, (Math.PI * 2.0).toFloat()).apply {
            duration = 2800L
            repeatCount = ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                categoryFloatPhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopCategoryFloatAnimation() {
        categoryFloatAnimator?.cancel()
        categoryFloatAnimator = null
    }

    private fun animateCategoryExpansion(expanded: Boolean) {
        categoryExpandAnimator?.cancel()
        categoryRevealAnimator?.cancel()
        if (expanded) {
            categoryAppearStartedAt = android.os.SystemClock.uptimeMillis()
            startCategoryFloatAnimation()
        } else {
            stopCategoryFloatAnimation()
            categoryFloatPhase = 0f
        }
        val visibleCount = availableClipCategories().size
        val staggerDuration = ((visibleCount - 1).coerceAtLeast(0) * CATEGORY_STAGGER_MS + CATEGORY_ITEM_REVEAL_MS)
        categoryExpandAnimator = ValueAnimator.ofFloat(categoryExpandProgress, if (expanded) 1f else 0f).apply {
            // 展开动画覆盖最后一个标签的错开渐显时间，避免动画停止后还要靠触摸触发重绘。
            duration = if (expanded) maxOf(620L, staggerDuration) else 360L
            interpolator = android.view.animation.DecelerateInterpolator(1.15f)
            addUpdateListener { categoryExpandProgress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    /** 从左上角向外翻开的一段弧形页面边界；progress=1 时由调用方直接绘制完整内容。 */
    private fun buildCornerRevealPath(bounds: RectF, progress: Float): Path {
        val p = progress.coerceIn(0f, 1f)
        val w = bounds.width() * p
        val h = bounds.height() * p
        val right = bounds.left + w
        val bottom = bounds.top + h
        return cornerRevealPath.apply {
            reset()
            moveTo(bounds.left, bounds.top)
            lineTo(right, bounds.top)
            cubicTo(
                right,
                bounds.top + h * 0.28f,
                bounds.left + w * 0.28f,
                bottom,
                bounds.left,
                bottom,
            )
            close()
        }
    }

    /** 左上→右下的对角渐显；progress 反向运行时即右下→左上的渐隐。 */
    private fun drawDiagonalFadeMask(canvas: Canvas, bounds: RectF, progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        if (p >= 0.999f) return
        if (p <= 0.001f) {
            diagonalFadePaint.shader = null
            canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            return
        }
        val dx = bounds.width()
        val dy = bounds.height()
        val length = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val ux = dx / length
        val uy = dy / length
        val feather = ink.dp(22f).coerceAtMost(length * 0.22f)
        val center = p * length
        diagonalFadePaint.shader = LinearGradient(
            bounds.left + ux * (center - feather), bounds.top + uy * (center - feather),
            bounds.left + ux * (center + feather), bounds.top + uy * (center + feather),
            Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(bounds, diagonalFadePaint)
        diagonalFadePaint.shader = null
    }

    /** 翻页弧边的轻微描边，帮助看清页面边缘；透明度随动画进度自然淡出。 */
    private fun drawCornerRevealEdge(canvas: Canvas, bounds: RectF, progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        if (p <= 0.02f || p >= 0.98f) return
        val w = bounds.width() * p
        val h = bounds.height() * p
        val right = bounds.left + w
        val bottom = bounds.top + h
        cornerRevealEdgePath.reset()
        cornerRevealEdgePath.moveTo(right, bounds.top)
        cornerRevealEdgePath.cubicTo(
            right,
            bounds.top + h * 0.28f,
            bounds.left + w * 0.28f,
            bottom,
            bounds.left,
            bottom,
        )
        cornerRevealEdgePaint.color = palette.faint
        cornerRevealEdgePaint.strokeWidth = ink.dp(1.1f)
        cornerRevealEdgePaint.alpha = ((1f - p) * 150f).toInt().coerceIn(0, 110)
        canvas.drawPath(cornerRevealEdgePath, cornerRevealEdgePaint)
    }

    private fun animateSearchWidth(expanded: Boolean) {
        searchWidthAnimator?.cancel()
        searchWidthAnimator = ValueAnimator.ofFloat(searchWidthProgress, if (expanded) 1f else 0f).apply {
            duration = 300L
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { searchWidthProgress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    init {
        activeInstance = WeakReference(this)
        val generation = ++clipLoadGeneration
        pendingClipLoad = CLIPBOARD_LOAD_EXECUTOR.submit {
            val loadedClips = if (!showingPhrases) {
                runCatching { ClipboardStore.list(context, actions.clipboardLimit) }.getOrDefault(emptyList())
            } else emptyList()
            val loadedPage = if (showingPhrases) {
                runCatching { ClipboardStore.phrases(context) }
                    .getOrElse { PhrasePage(listOf(PhraseRules.defaultGroup), emptyList()) }
            } else null
            post {
                if (generation != clipLoadGeneration || !isAttachedToWindow) return@post
                if (showingPhrases) {
                    page = loadedPage ?: PhrasePage(listOf(PhraseRules.defaultGroup), emptyList())
                    groups.labels = visiblePhraseGroups
                    groups.selected = visiblePhraseGroups.indexOf(lastGroup).coerceAtLeast(0)
                    arrange()
                    invalidate()
                    notifyAccessibilityContentChanged()
                } else {
                    clipLoading = false
                    applyClipSnapshot(loadedClips, force = true)
                }
            }
        }
    }
    private val searchRect = RectF()
    private val floatingControlPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    // 日期分组、卡片操作区和分类标签共用同一套角点翻页裁切，复用 Path 避免逐帧分配。
    private val cornerRevealPath = Path()
    private val cornerRevealEdgePath = Path()
    private val categoryChipClipPath = Path()
    private val cornerRevealEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val searchCursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = palette.brand
        strokeWidth = ink.dp(1.3f)
    }
    private var searchCursorVisible = true
    private val searchCursorBlink = object : Runnable {
        override fun run() {
            if (!searchEditing || !isAttachedToWindow || showingPhrases) {
                searchCursorVisible = false
                return
            }
            searchCursorVisible = !searchCursorVisible
            invalidate()
            postDelayed(this, 520L)
        }
    }
    private var page: PhrasePage = PhrasePage(listOf(PhraseRules.defaultGroup), emptyList())

    // 自动记忆短语只供输入引擎召回，不作为用户管理的常用语展示。
    private val visiblePhraseGroups get() = page.groups.filterNot { it == AUTO_MEMORY_GROUP }

    private val groups = Tabs(ink, scrollable(true) { x, y -> showingPhrases && y > groupTop() }, Tabs.Style.PILL).apply {
        labels = visiblePhraseGroups
        selected = visiblePhraseGroups.indexOf(lastGroup).coerceAtLeast(0)
    }

    private val list = RectF()
    // 列表沿用顶部工具栏的跟手、惯性、边缘轻弹与弹簧回正物理参数。
    // 剪贴板与常用语共用此状态，切换输入框/单元格时保留原有偏移。
    private val listScroll = scrollable(false, friction = 0.011f, elastic = true, toolbarMotion = true) { x, y ->
        list.contains(x, y) && (showingPhrases ||
            (!searchRect.contains(x, y) && !categoryRect.contains(x, y) &&
                categoryChipRects.none { it.second.contains(x, y) } && !deleteBackwardRect.contains(x, y) &&
                !pasteToggleRect.contains(x, y) && !pasteNextCellRect.contains(x, y)))
    }
    private var restoreClipScrollPending = !phrasesFirst

    /** 展开着的那一张（列表里的下标），-1 是都收着。 */
    private var expanded = -1
    private var expansionProgress = 0f
    private var expansionAnimator: ValueAnimator? = null
    private fun animateExpansion(expand: Boolean, onFinished: (() -> Unit)? = null) {
        expansionAnimator?.cancel()
        val start = expansionProgress
        val end = if (expand) 1f else 0f
        expansionAnimator = ValueAnimator.ofFloat(start, end).apply {
            duration = 620L
            interpolator = android.view.animation.DecelerateInterpolator(1.15f)
            addUpdateListener {
                expansionProgress = it.animatedValue as Float
                arrange()
                invalidate()
            }
            if (onFinished != null) {
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (!cancelled) onFinished()
                    }
                })
            }
            start()
        }
    }

    /** 剪贴板「清空」点了第一下，等第二下确认。 */
    private var clearArmed = false

    /** 设置里的「代码高亮」；面板每次打开读一次。 */
    private val highlight = Settings.load(context).codeHighlight

    /** 数字的蓝：调色板里没有，按深浅色各取一个。 */
    private val numberColor = if (palette.dark) {
        0xFF7FA8F0.toInt()
    } else {
        0xFF2F6FDB.toInt()
    }

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val clipTimestampFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
    private val timestampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = ink.sp(11.5f)
        textAlign = Paint.Align.RIGHT
        color = palette.gloss
    }
    /** 字数标签：按 Unicode 码点计数，不把 emoji 代理对拆成两个字符。 */
    private val countPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = ink.sp(10.5f)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val countChipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val countChip = RectF()
    private val card = RectF()
    private val diagonalFadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
    }
    private val layouts = HashMap<String, StaticLayout>()
    private var clipLayoutSignature = ""
    private val thumbnails = HashMap<String, Bitmap?>()
    private val pendingThumbnails = HashSet<String>()
    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    /** 列表滚动越过顶部时，只淡出被顶边裁切的首条卡片内容与容器。 */
    private val itemFadeMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        maskFilter = BlurMaskFilter(ink.dp(4f), BlurMaskFilter.Blur.NORMAL)
    }
    /** 顶部渐隐使用 DST_IN：遮罩 alpha 从 0 连续升至 255，避免渐隐末端硬边。 */
    private val topFadeOutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        color = Color.BLACK
        alpha = 255
    }
    /** 渐变仅在尺寸变化时重建，避免每帧分配 LinearGradient。 */
    private var cachedFadeWidth = -1
    private var cachedFadeHeight = -1
    private var topFadeShader: LinearGradient? = null
    private var bottomFadeShader: LinearGradient? = null
    /** 长按打开的大图（图片完整路径），null 是没开。 */
    private var preview: String? = null
    private var previewDecoded: Pair<String, Bitmap?>? = null

    /** 剪贴板电话号码动作卡片直接挂在输入法窗口内，弹出时不启动 Activity、不卸载剪贴板页。 */
    private var phoneActionPopup: PopupWindow? = null

    /** 当前展示二维码的剪贴板文字；再次点击面板即可关闭。 */
    private var qrPreview: String? = null
    private var qrBitmapCache: Pair<String, Bitmap?>? = null

    /** 剪贴板粘贴后回车换行：全局开关，不按记录分别保存。 */
    private var pasteEnter = Settings.preferences(context).getBoolean(Settings.KEY_CLIPBOARD_PASTE_ENTER, false)
    private var pasteNextCell = Settings.preferences(context).getBoolean(Settings.KEY_CLIPBOARD_PASTE_NEXT_CELL, false)
    private val deleteBackwardRect = RectF()
    private val pasteToggleRect = RectF()
    private val pasteNextCellRect = RectF()
    private var deleteBackwardTracking = false
    private var pasteToggleTracking = false
    private var pasteNextCellTracking = false
    private var pasteSummaryTracking = false

    /** 剪贴板条目长按后左右拖动删除；拖动偏移直接作用于卡片绘制。 */
    private var swipeTracking = false
    private var swipeLongPressed = false
    private var swipeDownX = 0f
    private var swipeDownY = 0f
    private var swipeOffsetX = 0f
    private var swipeClipIndex = -1
    /** 卡片按压缩放独立于滑动删除状态，抬手后保留到回弹动画结束。 */
    private var pressScale = 1f
    private var pressedIndex = -1
    private var pressAnim: ValueAnimator? = null
    private var pressAnimGeneration = 0
    private var deleteRepeatStarted = false
    private var deletingTimelineIndex = -1
    private var deleteProgress = 0f
    private var deleteDirection = 1f
    /** 松手时保留卡片原始横向位置，避免 resetSwipeTracking 后先闪回原位。 */
    private var deleteStartOffsetX = 0f
    /** 删除项横向退出期间，后续条目/日期组同步上移的总距离。 */
    private var deleteShiftStartTop = Float.POSITIVE_INFINITY
    private var deleteShiftDistance = 0f
    private var deleteAnimator: ValueAnimator? = null
    private var springShiftStartY = Float.POSITIVE_INFINITY
    private var springShiftDistance = 0f
    private var springShiftProgress = 1f
    private var springShiftAnimator: ValueAnimator? = null

    private val activateSwipeRunnable = Runnable {
        if (swipeTracking && swipeClipIndex >= 0 && !showingPhrases) {
            swipeLongPressed = true
            parent?.requestDisallowInterceptTouchEvent(true)
            Haptics.tap(context)
            invalidate()
        }
    }

    /** 退格按钮按住后先删一次，再按固定间隔连续删除；抬起立即停止。 */
    private val deleteRepeatRunnable = object : Runnable {
        override fun run() {
            if (!pasteSummaryTracking || !deleteBackwardTracking) return
            deleteRepeatStarted = true
            actions.deleteBackward()
            postDelayed(this, DELETE_REPEAT_INTERVAL_MS)
        }
    }

    /** 每张卡片在列表内容里的上下边（不含滚动），画与点共用。 */
    private var tops = FloatArray(0)
    private var bottoms = FloatArray(0)

    private fun shownPhrases(): List<PhraseItem> {
        val group = visiblePhraseGroups.getOrNull(groups.selected) ?: PhraseRules.defaultGroup
        return page.phrases.filter { it.group == group && it.group != AUTO_MEMORY_GROUP }
    }

    private val count get() = if (showingPhrases) shownPhrases().size else timelineClipIndices.size

    // 分类栏整体上移，留出足够的完整显示空间，不贴着面板底边。
    private fun groupTop() = height - ink.dp(GROUP_BAR_DP + FLOATING_BOTTOM_SAFE_DP)

    /** 点击搜索框后弹出独立的 26 键 QWERTY 小键盘，不依赖系统输入法或输入连接。 */
    private var searchPopup: PopupWindow? = null

    private fun openSearchEditor() {
        searchPopup?.dismiss()
        searchEditing = true
        animateSearchWidth(true)
        removeCallbacks(searchCursorBlink)
        searchCursorVisible = true
        postDelayed(searchCursorBlink, 520L)
        context.getSharedPreferences(SEARCH_STATE_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(SEARCH_EDITOR_ACTIVE, true).apply()
        val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        // 顶排 QWERTY 对应 1–0：轻点输入字母，长按输入数字。
        val topRowDigits = "1234567890"
        // 次排、末排符号作为长按副字符，轻点仍输入原字母。
        val secondRowSymbols = "@#$%&-+()"
        val thirdRowSymbols = "! ?/:;'\"".replace(" ", "")
        fun alternateForKey(ch: Char): Char? {
            val row2 = rows[1].indexOf(ch)
            if (row2 >= 0) return secondRowSymbols.getOrNull(row2)
            val row3 = rows[2].indexOf(ch)
            if (row3 >= 0) return thirdRowSymbols.getOrNull(row3)
            return null
        }
        val screenWidth = resources.displayMetrics.widthPixels
        // 浮窗保留约 14% 的横向余量，允许从屏幕左侧完整拖到右侧。
        val popupWidth = minOf(
            (screenWidth - ink.dp(24f)).coerceAtLeast(ink.dp(240f)),
            maxOf(ink.dp(280f), screenWidth * 0.86f),
        ).toInt()
        val headerHeight = ink.dp(42f)
        val keyHeight = ink.dp(42f)
        val rowGap = ink.dp(6f)
        val popupHeight = (headerHeight + keyHeight * 3 + rowGap * 2 + ink.dp(16f)).toInt()
        var popupWindow: PopupWindow? = null
        var dragging = false
        var longPressTriggered = false
        var downRawX = 0f
        var downRawY = 0f
        var downKeyForLongPress: Char? = null
        var longPressDigitValue: Char? = null
        var popupStartX = 0
        var popupStartY = 0
        var popupCurrentX = 0
        var popupCurrentY = 0
        var clearPressedKey: (() -> Unit)? = null
        var downDeleteControl = false
        var downCloseControl = false
        val beginDrag = Runnable {
            if (isAttachedToWindow && !downDeleteControl && !downCloseControl) {
                val topIndex = downKeyForLongPress?.let(rows.first()::indexOf) ?: -1
                val digit = topRowDigits.getOrNull(topIndex)
                val alternate = digit ?: downKeyForLongPress?.let(::alternateForKey)
                if (alternate != null) {
                    longPressTriggered = true
                    longPressDigitValue = alternate
                    clearPressedKey?.invoke()
                } else {
                    dragging = true
                    longPressTriggered = true
                    clearPressedKey?.invoke()
                }
                Haptics.tap(context)
            }
        }
        val keyboard = object : View(context) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val keys = ArrayList<Pair<Char, RectF>>()
            private val gap = ink.dp(4f)
            private val deleteRect = RectF()
            private val closeRect = RectF()
            private var pressedKey: Char? = null
            private var downKey: Char? = null
            private var downDelete = false
            private var downClose = false
            private var headerPressed = false
            init { clearPressedKey = { pressedKey = null; headerPressed = false; invalidate() } }
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                keys.clear()
                deleteRect.set((w - ink.dp(48f)).toFloat(), ink.dp(5f).toFloat(), (w - ink.dp(7f)).toFloat(), (headerHeight - ink.dp(5f)).toFloat())
                closeRect.set(ink.dp(7f).toFloat(), ink.dp(5f).toFloat(), ink.dp(48f).toFloat(), (headerHeight - ink.dp(5f)).toFloat())
                rows.forEachIndexed { row, letters ->
                    val usable = w - ink.dp(20f)
                    val kw = (usable - gap * (letters.length - 1)) / letters.length
                    val rw = kw * letters.length + gap * (letters.length - 1)
                    val left = (w - rw) / 2f
                    val top = headerHeight + ink.dp(8f) + row * (keyHeight + rowGap)
                    letters.forEachIndexed { col, ch ->
                        val x = left + col * (kw + gap)
                        keys += ch to RectF(x, top.toFloat(), x + kw, (top + keyHeight).toFloat())
                    }
                }
            }
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                paint.style = Paint.Style.FILL
                paint.color = if (headerPressed) palette.brand else palette.surface
                canvas.drawRoundRect(RectF(ink.dp(7f).toFloat(), ink.dp(5f).toFloat(), (width - ink.dp(7f)).toFloat(), (headerHeight - ink.dp(5f)).toFloat()), ink.dp(9f).toFloat(), ink.dp(9f).toFloat(), paint)
                paint.color = if (headerPressed) palette.onBrand else palette.gloss
                paint.textSize = ink.sp(12f)
                paint.textAlign = Paint.Align.CENTER
                canvas.drawText("移动键盘：按住任意位置拖动 · 长按数字/符号输入", (width - ink.dp(82f)) / 2f, headerHeight / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
                paint.color = if (downClose) palette.brand else palette.surface
                canvas.drawRoundRect(closeRect, ink.dp(8f), ink.dp(8f), paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = ink.dp(1f)
                paint.color = if (downClose) palette.onBrand else palette.brand
                canvas.drawRoundRect(closeRect, ink.dp(8f), ink.dp(8f), paint)
                paint.style = Paint.Style.FILL
                paint.textAlign = Paint.Align.CENTER
                paint.textSize = ink.sp(18f)
                canvas.drawText("×", closeRect.centerX(), closeRect.centerY() - (paint.ascent() + paint.descent()) / 2f, paint)
                paint.color = if (downDelete) palette.gloss else palette.brand
                canvas.drawRoundRect(deleteRect, ink.dp(8f), ink.dp(8f), paint)
                paint.color = palette.onBrand
                paint.textSize = ink.sp(21f)
                canvas.drawText("⌫", deleteRect.centerX(), deleteRect.centerY() - (paint.ascent() + paint.descent()) / 2f, paint)
                keys.forEach { (ch, r) ->
                    val pressed = ch == pressedKey
                    val keyBounds = RectF(r).apply { if (pressed) offset(0f, ink.dp(1.2f).toFloat()) }
                    paint.style = Paint.Style.FILL
                    paint.color = if (pressed) palette.brand else palette.surface
                    canvas.drawRoundRect(keyBounds, ink.dp(8f), ink.dp(8f), paint)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = if (pressed) ink.dp(1.5f) else ink.dp(1f)
                    paint.color = if (pressed) palette.onBrand else palette.brand
                    canvas.drawRoundRect(keyBounds, ink.dp(8f), ink.dp(8f), paint)
                    paint.style = Paint.Style.FILL
                    val rowIndex = rows.indexOfFirst { it.contains(ch) }
                    val alternate = when (rowIndex) {
                        0 -> topRowDigits.getOrNull(rows[0].indexOf(ch))
                        1 -> secondRowSymbols.getOrNull(rows[1].indexOf(ch))
                        2 -> thirdRowSymbols.getOrNull(rows[2].indexOf(ch))
                        else -> null
                    }
                    if (alternate != null) {
                        paint.color = if (pressed) palette.onBrand else palette.gloss
                        paint.textAlign = Paint.Align.CENTER
                        paint.textSize = ink.sp(if (rowIndex == 0) 9f else 10f)
                        // 数字和符号都在键帽上方横向居中，字母留在下方。
                        canvas.drawText(alternate.toString(), r.centerX(),
                            r.top + ink.dp(11f) - (paint.ascent() + paint.descent()) / 2f, paint)
                    }
                    paint.color = if (pressed) palette.onBrand else palette.text
                    paint.textAlign = Paint.Align.CENTER
                    paint.textSize = ink.sp(18f)
                    val letterCenterY = r.centerY() + if (alternate != null) ink.dp(4f) else 0f
                    canvas.drawText(ch.toString(), r.centerX(), letterCenterY - (paint.ascent() + paint.descent()) / 2f, paint)
                }
            }
            override fun onTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        dragging = false
                        longPressTriggered = false
                        downRawX = event.rawX
                        downRawY = event.rawY
                        downKeyForLongPress = null
                        longPressDigitValue = null
                        parent?.requestDisallowInterceptTouchEvent(true)
                        downDelete = deleteRect.contains(event.x, event.y)
                        downClose = closeRect.contains(event.x, event.y)
                        downDeleteControl = downDelete
                        downCloseControl = downClose
                        headerPressed = event.y < headerHeight && !downDelete && !downClose
                        downKey = if (downDelete || downClose || headerPressed) null else keys.firstOrNull { it.second.contains(event.x, event.y) }?.first
                        downKeyForLongPress = downKey
                        pressedKey = downKey
                        invalidate()
                        popupStartX = popupCurrentX
                        popupStartY = popupCurrentY
                        postDelayed(beginDrag, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        val moved = kotlin.math.hypot(dx.toDouble(), dy.toDouble())
                        // 从键盘任意位置起步都能拖动；长按顶排按键则保留为数字输入。
                        if (!dragging && !longPressTriggered && moved > ink.dp(7f)) {
                            removeCallbacks(beginDrag)
                            dragging = true
                            longPressTriggered = true
                            longPressDigitValue = null
                            clearPressedKey?.invoke()
                        }
                        if (dragging) {
                            val screen = resources.displayMetrics
                            val maxX = (screen.widthPixels - popupWidth).coerceAtLeast(0)
                            val maxY = (screen.heightPixels - popupHeight).coerceAtLeast(0)
                            val nextX = (popupStartX + dx).toInt().coerceIn(0, maxX)
                            val nextY = (popupStartY + dy).toInt().coerceIn(0, maxY)
                            popupCurrentX = nextX
                            popupCurrentY = nextY
                            popupWindow?.update(nextX, nextY, -1, -1)
                        } else if (moved > ink.dp(8f)) {
                            pressedKey = null
                            invalidate()
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        removeCallbacks(beginDrag)
                        if (!dragging) {
                            when {
                                longPressDigitValue != null -> {
                                    updateSearchQuery(searchQuery + longPressDigitValue)
                                    Haptics.tap(context)
                                }
                                !longPressTriggered && downClose && closeRect.contains(event.x, event.y) -> {
                                    Haptics.tap(context)
                                    popupWindow?.dismiss()
                                }
                                !longPressTriggered && downDelete && deleteRect.contains(event.x, event.y) -> {
                                    if (searchQuery.isNotEmpty()) updateSearchQuery(searchQuery.dropLast(1))
                                    Haptics.tap(context)
                                }
                                !longPressTriggered -> {
                                    val releasedKey = keys.firstOrNull { it.second.contains(event.x, event.y) }?.first
                                    if (downKey != null && releasedKey == downKey) {
                                        updateSearchQuery(searchQuery + downKey)
                                        Haptics.tap(context)
                                    }
                                }
                            }
                        }
                        pressedKey = null
                        downKey = null
                        downDelete = false
                        downClose = false
                        downDeleteControl = false
                        downCloseControl = false
                        headerPressed = false
                        downKeyForLongPress = null
                        longPressDigitValue = null
                        parent?.requestDisallowInterceptTouchEvent(false)
                        invalidate()
                        dragging = false
                        longPressTriggered = false
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        removeCallbacks(beginDrag)
                        pressedKey = null
                        downKey = null
                        downDelete = false
                        downClose = false
                        downDeleteControl = false
                        downCloseControl = false
                        headerPressed = false
                        downKeyForLongPress = null
                        longPressDigitValue = null
                        parent?.requestDisallowInterceptTouchEvent(false)
                        invalidate()
                        dragging = false
                        longPressTriggered = false
                        return true
                    }
                }
                return true
            }
        }
        val popup = PopupWindow(keyboard, popupWidth, popupHeight, false).apply {
            isFocusable = false
            isTouchable = true
            isOutsideTouchable = false
            if (android.os.Build.VERSION.SDK_INT >= 29) setTouchModal(false)
            // 键盘窗口脱离输入法面板边界；已授权悬浮窗权限时使用全局 overlay 类型。
            if (android.os.Build.VERSION.SDK_INT >= 26 && android.provider.Settings.canDrawOverlays(context)) {
                setWindowLayoutType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            }
            setBackgroundDrawable(ColorDrawable(palette.board))
            elevation = ink.dp(12f)
            setClippingEnabled(false)
            setOnDismissListener {
                if (searchPopup === this) searchPopup = null
                searchEditing = false
                animateSearchWidth(false)
                removeCallbacks(searchCursorBlink)
                searchCursorVisible = false
                context.getSharedPreferences(SEARCH_STATE_PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(SEARCH_EDITOR_ACTIVE, false).apply()
            }
        }
        val location = IntArray(2)
        getLocationOnScreen(location)
        val screen = resources.displayMetrics
        val panelCenterX = location[0] + width / 2f
        val initialX = (panelCenterX - popupWidth / 2f).toInt()
            .coerceIn(0, (screen.widthPixels - popupWidth).coerceAtLeast(0))
        // 搜索浮动键盘放在输入法面板上方，避免遮挡剪贴板内容。
        val initialY = (location[1] - popupHeight - ink.dp(8f)).toInt()
            .coerceIn(0, (screen.heightPixels - popupHeight).coerceAtLeast(0))
        popupCurrentX = initialX
        popupCurrentY = initialY
        popup.showAtLocation(this, Gravity.TOP or Gravity.START, initialX, initialY)
        popupWindow = popup
        searchPopup = popup
        Haptics.tap(context)
    }

    private fun updateSearchQuery(value: String) {
        searchQuery = value
        expanded = -1
        listScroll.reset()
        searchCursorVisible = true
        removeCallbacks(searchCursorBlink)
        if (searchEditing) postDelayed(searchCursorBlink, 520L)
        scheduleClipSearch(value)
        invalidate()
    }

    private fun applySearchKey(key: Key): Boolean {
        if (!searchEditing) return false
        val next = when (key) {
            Key.Backspace -> {
                if (searchQuery.isEmpty()) {
                    searchEditing = false
                    animateSearchWidth(false)
                    removeCallbacks(searchCursorBlink)
                    searchPopup?.dismiss()
                    searchPopup = null
                    context.getSharedPreferences(SEARCH_STATE_PREFS, Context.MODE_PRIVATE)
                        .edit().putBoolean(SEARCH_EDITOR_ACTIVE, false).apply()
                    invalidate()
                    return true
                }
                searchQuery.dropLast(1)
            }
            is Key.Letter -> searchQuery + key.char
            is Key.Digit -> searchQuery + key.digit
            is Key.Text -> searchQuery + key.text
            is Key.Space -> searchQuery + " "
            is Key.Enter -> {
                searchEditing = false
                removeCallbacks(searchCursorBlink)
                searchPopup?.dismiss()
                searchPopup = null
                context.getSharedPreferences(SEARCH_STATE_PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(SEARCH_EDITOR_ACTIVE, false).apply()
                invalidate()
                return true
            }
            else -> return false
        }
        updateSearchQuery(next)
        return true
    }

    override fun onDetachedFromWindow() {
        stopGlassBackdropAnimation()
        stopCategoryFloatAnimation()
        categoryExpandAnimator?.cancel()
        categoryExpandAnimator = null
        removeCallbacks(dateHeaderLongPressRunnable)
        datePickerPopup?.dismiss()
        datePickerPopup = null
        datePickerAnimator?.cancel()
        datePickerAnimator = null
        dateScrollAnimator?.cancel()
        dateScrollAnimator = null
        phoneActionPopup?.dismiss()
        phoneActionPopup = null
        searchPopup?.dismiss()
        searchPopup = null
        searchEditing = false
        animateSearchWidth(false)
        removeCallbacks(searchCursorBlink)
        searchCursorVisible = false
        context.getSharedPreferences(SEARCH_STATE_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(SEARCH_EDITOR_ACTIVE, false).apply()
        if (activeInstance?.get() === this) activeInstance = null
        super.onDetachedFromWindow()
    }

    override fun accessibilityElements(): List<AccessibilityElement> {
        if (list.isEmpty) return emptyList()
        val elements = mutableListOf<AccessibilityElement>()
        if (!showingPhrases) {
    if (!searchRect.isEmpty) {
        elements += AccessibilityElement(
            if (searchQuery.isBlank()) "搜索剪贴板" else "搜索剪贴板，当前关键词$searchQuery",
            RectF(searchRect),
            virtualId = 1001,
        )
        elements += AccessibilityElement("删除一个字符", RectF(deleteBackwardRect), virtualId = 1002)
        elements += AccessibilityElement(
            "粘贴后${if (pasteEnter) "回车换行" else "不自动回车"}，点击切换",
            RectF(pasteToggleRect),
            selected = pasteEnter,
            checked = pasteEnter,
            virtualId = 1003,
        )
        elements += AccessibilityElement(
            "粘贴后${if (pasteNextCell) "跳到下格" else "不跳到下格"}，点击切换",
            RectF(pasteNextCellRect),
            selected = pasteNextCell,
            checked = pasteNextCell,
            virtualId = 1004,
        )
    }
        } else {
    groups.labels.indices.forEach { index ->
        groups.accessibilityBounds(index)?.let { bounds ->
            elements += AccessibilityElement(
                "常用语分组，${groups.labels[index]}" + if (index == groups.selected) "，已选中" else "",
                bounds,
                selected = index == groups.selected,
                virtualId = 2000 + index,
            )
        }
    }
            if (!pageAddHit.isEmpty) {
                elements += AccessibilityElement("新增常用语", RectF(pageAddHit), virtualId = 2005)
            }
        }
        if (!showingPhrases) {
            dateHeaderRects.forEachIndexed { index, entry ->
                elements += AccessibilityElement(
                    "日期分组，${entry.first}，${dateCount(entry.first)} 条，点击展开或收起",
                    RectF(entry.second),
                    selected = entry.first !in collapsedDateKeys,
                    virtualId = 40000 + index,
                )
            }
        }
        for (i in 0 until count) {
    if (i !in tops.indices || i !in bottoms.indices) continue
    val top = list.top + tops[i] - listScroll.offset
    val bottom = list.top + bottoms[i] - listScroll.offset
    if (bottom <= list.top || top >= list.bottom) continue
    val summary = textOf(i).replace('\n', ' ').take(48).ifBlank { "图片或空白剪贴板内容" }
    val timeLabel = timestampOf(i)?.let { "，复制时间：$it" }.orEmpty()
    val label = if (showingPhrases) "常用语：$summary" else "剪贴板：$summary$timeLabel"
    elements += AccessibilityElement(
        label + if (expanded == i) "，已展开" else "，点击上屏，右侧可展开操作",
        RectF(list.left + ink.dp(CARD_MARGIN_DP), top, list.right - ink.dp(CARD_MARGIN_DP), bottom),
        selected = expanded == i,
        virtualId = 10000 + i,
    )
    val chevronLeft = width - ink.dp(CARD_MARGIN_DP + CHEVRON_DP + 8f)
    elements += AccessibilityElement(
        if (expanded == i) "收起这条记录的操作" else "展开这条记录的操作",
        RectF(chevronLeft, top, list.right, minOf(bottom, top + ink.dp(CARD_PADDING_DP + 30f))),
        selected = expanded == i,
        virtualId = 20000 + i,
    )
    if (expanded == i && actionLabels().isNotEmpty() && expansionProgress > 0f) {
        val labels = actionLabels()
        val actionTop = bottom - ink.dp(ACTIONS_DP)
        val each = actionWidth()
        labels.forEachIndexed { actionIndex, action ->
            val left = ink.dp(CARD_MARGIN_DP + CARD_PADDING_DP) + each * actionIndex
            elements += AccessibilityElement(
                action.second,
                RectF(left, actionTop, left + each, bottom),
                virtualId = 30000 + i * 10 + actionIndex,
            )
        }
    }
        }
        accessibilityScrollElement("剪贴板和常用语列表，可滚动", RectF(list), listScroll)?.let(elements::add)
        if (showingPhrases && groups.accessibilityScrollable) {
            elements += AccessibilityElement(
                groups.accessibilityScrollLabel,
                RectF(groups.bounds),
                virtualId = 1000001,
                onScroll = groups::accessibilityScroll,
            )
        }
        return elements.mapNotNull { element ->
            if ((element.virtualId ?: -1) >= 10000 && element.virtualId != 1000001) {
                val visible = RectF(element.bounds)
                if (!visible.intersect(list)) null else element.copy(bounds = visible)
            } else element
        }
    }

    override fun onDraw(canvas: Canvas) {
        // 背景采样与本帧绘制共用同一时间戳，直接重绘宿主 Stack 的真实背景。
        val backdropFrameTime = SystemClock.uptimeMillis()
        updateBackdrop(backdropFrameTime)
        // 面板顶部由宿主显示输入法通用图标栏；本页不再绘制独立标题栏。
        val searchTop = actionRowTop()
        if (!showingPhrases) {
            // 控件悬浮在列表上方，不再为搜索栏预留独立行高。
            val collapsedWidth = ink.dp(36f)
            val expandedWidth = minOf(width * 0.34f, ink.dp(220f))
            searchRect.set(ink.dp(8f), searchTop, ink.dp(8f) + collapsedWidth + (expandedWidth - collapsedWidth) * searchWidthProgress,
                searchTop + ink.dp(34f))
            val resultLabel = "${if (searchQuery.isBlank() && activeClipCategory == null) 0 else visibleClipIndices.size}/${clips.size}"
            val counterWidth = ink.measure(resultLabel, 10.5f) + ink.dp(10f)
            val categoryLeft = searchRect.right + counterWidth + ink.dp(12f)
            categoryRect.set(categoryLeft, searchTop, categoryLeft + ink.dp(36f), searchTop + ink.dp(34f))
            dateHeaderRects.clear()
            deleteBackwardRect.set(deleteBackwardBounds())
            pasteToggleRect.set(pasteToggleBounds())
            pasteNextCellRect.set(pasteNextCellBounds())
            // 控件矩形先计算；绘制延后到列表之后，确保浮层始终位于卡片上方。
        } else {
            searchRect.setEmpty()
            categoryRect.setEmpty()
            categoryChipRects.clear()
            deleteBackwardRect.setEmpty()
            pasteToggleRect.setEmpty()
            pasteNextCellRect.setEmpty()
        }
        // 两个面板都让列表铺到面板底部；底部工具条/分类栏作为浮层绘制在列表上方。
        val listTop = 0f
        val listBottom = height - ink.dp(4f)
        list.set(0f, listTop, width.toFloat(), listBottom)
        arrange()
        if (!showingPhrases) {
            if (restoreClipScrollPending) {
                listScroll.drag(lastClipScrollOffset)
                restoreClipScrollPending = false
            }
            lastClipScrollOffset = listScroll.offset
        } else {
            restoreClipScrollPending = false
        }
        // 顶部裁切从列表真实起点开始：不能把透明遮罩区域扩展到通用图标栏，
        // 否则面板顶部与第一张卡片之间会露出一条透明带。底部仍延伸 8dp。
        val listClipBounds = RectF(
            list.left, list.top, list.right, list.bottom + ink.dp(8f),
        )
        canvas.save()
        canvas.clipRect(listClipBounds)
        // 列表底层保持面板底色，与剪贴板页一致；每张 surface 卡片因此能清楚分离。
        // 不要在常用语列表整块铺 surface，否则卡片和底板同色，会视觉上融合成一整片。
        if (count == 0) {
            val emptyMessage = when {
                showingPhrases -> "这组还没有常用语，点右下角 + 加一条"
                clipLoading -> "正在读取剪贴板…"
                else -> "复制的文字和图片会出现在这里"
            }
            ink.text(canvas, emptyMessage, 14f, palette.gloss, width / 2f, list.top + ink.dp(60f))
        }
        // 所有卡片先绘制到同一图层，再统一施加列表顶部渐隐遮罩。
        // 这样相邻卡片、卡片间距和文字共用同一条连续 alpha 曲线，不会逐项出现遮罩接缝。
        val listLayer = canvas.saveLayer(listClipBounds, null)
        if (!showingPhrases) drawDateHeaders(canvas)
        for (i in 0 until count) {
            val contentTop = tops[i]
            val springOffset = if (contentTop >= springShiftStartY) springShiftDistance * (1f - springShiftProgress) else 0f
            val deleteOffset = if (!showingPhrases && deletingTimelineIndex >= 0 && i > deletingTimelineIndex) {
                -deleteShiftDistance * deleteProgress
            } else 0f
            val top = list.top + contentTop - listScroll.offset + springOffset + deleteOffset
            val bottom = list.top + bottoms[i] - listScroll.offset + springOffset + deleteOffset
            if (bottom < list.top || top > list.bottom) continue
            val cardBounds = rowCardBounds.apply {
                set(
                    list.left + ink.dp(CARD_MARGIN_DP), top,
                    list.right - ink.dp(CARD_MARGIN_DP), bottom,
                )
            }
            if (bottom <= top) continue
            val save = canvas.save()
            val isDeleting = !showingPhrases && i == deletingTimelineIndex
            if (isDeleting) {
                val shadowBleed = ink.dp(4f)
                deleteLayerBounds.set(
                    -shadowBleed, top - shadowBleed,
                    width.toFloat() + shadowBleed, bottom + shadowBleed,
                )
                canvas.saveLayerAlpha(deleteLayerBounds, (255f * (1f - deleteProgress)).toInt().coerceIn(0, 255))
                val inheritedOffset = deleteStartOffsetX * (1f - deleteProgress)
                val exitOffset = deleteDirection * width * 0.92f * deleteProgress
                val dx = inheritedOffset + exitOffset
                canvas.translate(dx, 0f)
                drawCard(canvas, i, top, bottom, dx)
                canvas.restore()
            } else {
                val draggingThisCard = !showingPhrases && swipeLongPressed && i == swipeClipIndex && swipeOffsetX != 0f
                val dx = if (draggingThisCard) swipeOffsetX else 0f
                if (draggingThisCard) canvas.translate(dx, 0f)
                // 列表外层已有 listClipBounds；这里给卡片留出 4dp 绘制余量，避免逐项裁掉投影。
                val shadowBleed = ink.dp(4f)
                canvas.clipRect(
                    cardBounds.left - shadowBleed,
                    cardBounds.top - shadowBleed,
                    cardBounds.right + shadowBleed,
                    cardBounds.bottom + shadowBleed,
                )
                val dateKey = if (showingPhrases) null else dateKeyOf(i)
                val revealProgress = dateKey?.let { key -> dateItemProgress(key, i) } ?: 1f
                val dragAlpha = if (draggingThisCard) (1f - kotlin.math.abs(swipeOffsetX) / (width * 0.92f).coerceAtLeast(1f) * 0.78f).coerceIn(0.18f, 1f) else 1f
                val layerAlpha = (255f * dragAlpha * revealProgress).toInt().coerceIn(0, 255)
                revealLayerBounds.set(
                    cardBounds.left - shadowBleed, cardBounds.top - shadowBleed,
                    cardBounds.right + shadowBleed, cardBounds.bottom + shadowBleed,
                )
                val revealLayer = if (layerAlpha < 255) canvas.saveLayerAlpha(revealLayerBounds, layerAlpha) else -1
                if (revealProgress > 0f) {
                    val centerY = (top + bottom) / 2f
                    canvas.scale(0.72f + 0.28f * revealProgress, 0.72f + 0.28f * revealProgress, cardBounds.centerX(), centerY)
                    drawCard(canvas, i, top, bottom, dx)
                }
                if (revealLayer >= 0) canvas.restoreToCount(revealLayer)
            }
            canvas.restoreToCount(save)
        }
        val fadeBounds = listClipBounds
        val fadeEnd = barBottom()
        val fadeLen = ink.dp(28f)
        val topFadeHeight = fadeLen
        val bottomFadeHeight = if (showingPhrases) ink.dp(104f) else ink.dp(64f)
        ensureFadeShaders(topFadeHeight, bottomFadeHeight, fadeBounds.bottom)
        itemFadeMaskPaint.maskFilter = null

        // 顶部渐隐完全压在顶栏内部，终点与第一张卡片顶部严格对齐。
        topFadeOutPaint.shader = topFadeShader
        canvas.drawRect(
            listClipBounds.left, list.top,
            listClipBounds.right, fadeEnd,
            topFadeOutPaint,
        )
        topFadeOutPaint.shader = null

        // 底部同样只使用 alpha 遮罩，统一黑色色标，避免颜色值造成误读。
        itemFadeMaskPaint.shader = bottomFadeShader
        canvas.drawRect(
            fadeBounds.left,
            fadeBounds.bottom - bottomFadeHeight,
            fadeBounds.right,
            fadeBounds.bottom,
            itemFadeMaskPaint,
        )
        itemFadeMaskPaint.shader = null
        canvas.restoreToCount(listLayer)
        canvas.restore()
        if (!showingPhrases) drawClipboardSearchControls(canvas)
        if (showingPhrases) {
            // 分组标签与新增按钮和剪贴板操作栏采用相同的底部安全边距，浮动覆盖列表。
            val groupLeft = ink.dp(6f)
            val groupRight = width - ink.dp(54f)
            groups.setBounds(groupLeft, groupTop(), groupRight, height.toFloat() - ink.dp(FLOATING_BOTTOM_SAFE_DP))
            groups.draw(canvas)
            drawPhraseAddButton(canvas)
        }
        preview?.let { drawPreview(canvas, it) }
        qrPreview?.let { drawQrPreview(canvas, it) }
    }

    /** 搜索框、结果数量与三个操作按钮作为浮层绘制在滚动卡片上方。 */
    private fun drawClipboardSearchControls(canvas: Canvas) {
        if (searchRect.isEmpty) return
        drawFloatingControl(canvas, searchRect)
        ink.icon(canvas, Icon.SEARCH, searchRect.left + ink.dp(14f), searchRect.centerY(), 15f, palette.gloss)
        if (searchWidthProgress > 0.05f) {
            val queryLabel = searchQuery.ifEmpty { "搜索剪贴板" }
            ink.textStart(canvas, queryLabel, 11.5f, if (searchQuery.isEmpty()) palette.gloss else palette.text,
                searchRect.left + ink.dp(26f), searchRect.centerY() + ink.dp(1f), searchRect.right - ink.dp(30f))
        }
        if (searchEditing && searchCursorVisible) {
            val cursorX = (searchRect.left + ink.dp(26f) + ink.measure(searchQuery, 11.5f))
                .coerceAtMost(searchRect.right - ink.dp(29f))
            canvas.drawLine(cursorX, searchRect.centerY() - ink.dp(8f),
                cursorX, searchRect.centerY() + ink.dp(8f), searchCursorPaint)
        }
        if (searchWidthProgress > 0.7f && searchQuery.isNotEmpty()) ink.icon(canvas, Icon.CLOSE, searchRect.right - ink.dp(11f), searchRect.centerY(), 13f, palette.gloss)
        val resultCount = if (searchQuery.isBlank() && activeClipCategory == null) 0 else visibleClipIndices.size.coerceIn(0, clips.size)
        val resultLabel = "$resultCount/${clips.size}"
        val counterWidth = ink.measure(resultLabel, 10.5f) + ink.dp(10f)
        val counterRect = RectF(
            searchRect.right + ink.dp(6f), searchRect.top,
            searchRect.right + ink.dp(6f) + counterWidth, searchRect.bottom,
        )
        if (counterRect.right <= deleteBackwardBounds().left - ink.dp(4f)) {
            drawFloatingControl(canvas, counterRect)
            ink.text(canvas, resultLabel, 10.5f, palette.text,
                counterRect.centerX(), counterRect.centerY() + ink.dp(1f))
        }
        drawFloatingControl(canvas, deleteBackwardRect)
        ink.icon(canvas, Icon.BACKSPACE, deleteBackwardRect.centerX(), deleteBackwardRect.centerY(), 18f, palette.text)
        drawClipboardCategoryControls(canvas)
        drawFloatingControl(canvas, pasteToggleRect, active = pasteEnter)
        ink.icon(canvas, Icon.ENTER, pasteToggleRect.centerX(), pasteToggleRect.centerY(), 18f, if (pasteEnter) palette.onBrand else palette.text)
        drawFloatingControl(canvas, pasteNextCellRect, active = pasteNextCell)
        ink.icon(canvas, Icon.NEXT_CELL, pasteNextCellRect.centerX(), pasteNextCellRect.centerY(), 18f, if (pasteNextCell) palette.onBrand else palette.text)
    }

    /** 根据当前网格几何位置命中标签，不依赖上一帧绘制留下的 Rect 缓存。 */
    private fun categoryHitAt(x: Float, y: Float): String? {
        if (!categoryExpanded || categoryExpandProgress <= 0.01f || !categoryGridRect.contains(x, y)) return null
        val categories = availableClipCategories()
        val gapX = ink.dp(5f)
        val gapY = ink.dp(5f)
        val cellHeight = ink.dp(34f)
        val cellWidth = ((categoryGridRect.width() - gapX * 2f) / 3f).coerceAtLeast(ink.dp(30f))
        val localX = x - categoryGridRect.left
        val col = (localX / (cellWidth + gapX)).toInt()
        if (col !in 0..2) return null
        val row = ((y - categoryGridRect.top + categoryGridScroll.offset) / (cellHeight + gapY)).toInt()
        val index = row * 3 + col
        val chipLeft = categoryGridRect.left + col * (cellWidth + gapX)
        val chipTop = categoryGridRect.top + row * (cellHeight + gapY) - categoryGridScroll.offset
        if (x < chipLeft || x > chipLeft + cellWidth || y < chipTop || y > chipTop + cellHeight) return null
        return categories.getOrNull(index)?.first
    }

    private fun drawClipboardCategoryControls(canvas: Canvas) {
        if (categoryRect.isEmpty) return
        drawFloatingControl(canvas, categoryRect, active = categoryExpanded || activeClipCategory != null)
        val cx = categoryRect.centerX(); val cy = categoryRect.centerY()
        val p = floatingControlPaint.apply { color = if (categoryExpanded || activeClipCategory != null) palette.onBrand else palette.text; strokeWidth = ink.dp(1.5f); strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE }
        for (i in 0..2) {
            val yy = cy + (i - 1) * ink.dp(6f)
            canvas.drawLine(cx - ink.dp(9f), yy, cx + ink.dp(9f), yy, p)
            canvas.drawCircle(cx + (if (i == 1) ink.dp(3f) else -ink.dp(3f)), yy, ink.dp(2.1f), p)
        }
        p.style = Paint.Style.FILL
        categoryChipRects.clear()
        if (!categoryExpanded || categoryExpandProgress <= 0.01f) return

        val categories = availableClipCategories()
        val signature = categories.map { it.first }
        if (signature != categoryAnimationSignature) {
            categoryAnimationSignature = signature
            restartCategoryRevealAnimation()
        }

        val rightLimit = deleteBackwardBounds().left - ink.dp(6f)
        val leftStart = categoryRect.right + ink.dp(6f)
        val topLimit = barBottom() + ink.dp(3f)
        val bottomLimit = height - ink.dp(FLOATING_BOTTOM_SAFE_DP + 4f)
        val cellGapX = ink.dp(5f)
        val cellGapY = ink.dp(5f)
        val cellHeight = ink.dp(34f)
        val gridHeight = ink.dp(3 * 34f + 2 * 5f)
        val gridTop = (categoryRect.top + ink.dp(3f)).coerceIn(topLimit, (bottomLimit - gridHeight).coerceAtLeast(topLimit))
        categoryGridRect.set(leftStart, gridTop, rightLimit, (gridTop + gridHeight).coerceAtMost(bottomLimit))
        val cellWidth = ((categoryGridRect.width() - cellGapX * 2f) / 3f).coerceAtLeast(ink.dp(30f))
        val contentHeight = ((categories.size + 2) / 3) * (cellHeight + cellGapY) - cellGapY
        categoryGridScroll.max = (contentHeight - categoryGridRect.height()).coerceAtLeast(0f)
        val now = android.os.SystemClock.uptimeMillis()

        fun drawChip(index: Int, id: String, label: String, chipX: Float, chipY: Float, chipWidth: Float) {
            val elapsed = now - categoryAppearStartedAt - index * CATEGORY_STAGGER_MS
            val raw = (elapsed / CATEGORY_ITEM_REVEAL_MS.toFloat()).coerceIn(0f, 1f)
            val reveal = raw * raw * (3f - 2f * raw)
            val progress = minOf(categoryExpandProgress, reveal)
            if (progress <= 0.001f) {
                categoryChipRects += id to RectF(chipX, chipY, chipX, chipY)
                return
            }
            val floatY = kotlin.math.sin(categoryFloatPhase + index * 0.82f) * ink.dp(1.35f)
            val rect = RectF(chipX, chipY + ink.dp(7f) * (1f - progress) + floatY,
                chipX + chipWidth * progress, chipY + ink.dp(34f) * (0.92f + 0.08f * progress))
            categoryChipRects += id to rect
            val chipLayerBounds = RectF(rect).apply { inset(-ink.dp(8f), -ink.dp(8f)) }
            val chipSave = canvas.saveLayerAlpha(chipLayerBounds, (255f * progress).toInt().coerceIn(0, 255))
            val chipClip = canvas.save()
            val radius = minOf(rect.height() / 2f, rect.width() / 2f)
            categoryChipClipPath.reset()
            categoryChipClipPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
            // 分类标签直接复用剪贴板浮动图标的底色、圆角胶囊和柔和投影，
            // 选中时使用主题强调色，未选中时使用面板表面色。
            drawFloatingControl(canvas, rect, active = activeClipCategory == id)
            canvas.clipPath(categoryChipClipPath)
            if (progress > 0.72f) ink.text(canvas, label, 10.5f,
                if (activeClipCategory == id) palette.onBrand else palette.text,
                rect.centerX(), rect.centerY() + ink.dp(1f))
            if (progress < 0.999f) drawDiagonalFadeMask(canvas, rect, progress)
            canvas.restoreToCount(chipClip)
            canvas.restoreToCount(chipSave)
        }

        canvas.save()
        canvas.clipRect(categoryGridRect)
        categories.forEachIndexed { index, item ->
            val gridRow = index / 3
            val gridCol = index % 3
            val chipX = categoryGridRect.left + gridCol * (cellWidth + cellGapX)
            val chipY = categoryGridRect.top + gridRow * (cellHeight + cellGapY) - categoryGridScroll.offset
            if (chipY + cellHeight < categoryGridRect.top || chipY > categoryGridRect.bottom) return@forEachIndexed
            drawChip(index, item.first, item.second, chipX, chipY, cellWidth)
            categoryChipRects.lastOrNull()?.let { entry ->
                val clipped = RectF(entry.second)
                if (!clipped.intersect(categoryGridRect)) clipped.setEmpty()
                categoryChipRects[categoryChipRects.lastIndex] = entry.first to clipped
            }
        }
        canvas.restore()
        // 不在标签网格四周叠加遮罩或渐隐，保持标签与面板原有背景自然衔接。
        if (categoryChipRects.isEmpty()) {
            ink.textStart(canvas, "暂无可识别分类", 10.5f, palette.gloss,
                categoryRect.right + ink.dp(10f), categoryRect.centerY() + ink.dp(1f), rightLimit)
        }
    }

    /** 长按图片的大图：盖住整个面板，图按比例放到最大，底下 关闭 / 发送。 */
    private fun drawPreview(canvas: Canvas, path: String) {
        // 半透明底层保留输入法背景的色调，不再整块铺实色。
        val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.surface; alpha = 188 }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), glass)
        val barTop = height - ink.dp(PREVIEW_BAR_DP)
        val bitmap = previewBitmap(path)
        if (bitmap == null) {
            ink.text(canvas, "图片读不出来了", 15f, palette.gloss, width / 2f, barTop / 2)
        } else {
            val boxW = width - ink.dp(20f)
            val boxH = barTop - ink.dp(20f)
            val scale = minOf(boxW / bitmap.width, boxH / bitmap.height)
            val w = bitmap.width * scale
            val h = bitmap.height * scale
            card.set((width - w) / 2, (barTop - h) / 2, (width + w) / 2, (barTop + h) / 2)
            canvas.drawBitmap(bitmap, null, card, imagePaint)
        }
        val each = (width - ink.dp(20f)) / PREVIEW_BUTTONS.size
        PREVIEW_BUTTONS.forEachIndexed { i, label ->
            card.set(ink.dp(10f) + each * i + ink.dp(4f), barTop + ink.dp(8f), ink.dp(10f) + each * (i + 1) - ink.dp(4f), height - ink.dp(8f))
            val primary = i == PREVIEW_BUTTONS.lastIndex
            if (primary) ink.round(canvas, card, 12f, palette.brand) else drawFrostedClipCard(canvas, card)
            ink.text(canvas, label, 15f, if (primary) palette.onBrand else palette.text, card.centerX(), card.centerY(), bold = primary)
        }
    }

    /** 在面板内显示当前剪贴板文字的二维码，不离开输入法。 */
    private fun qrBounds(): RectF {
        val side = minOf(width - ink.dp(48f), height - ink.dp(112f)).coerceAtLeast(ink.dp(120f))
        val left = (width - side) / 2f
        val top = ((height - side) / 2f - ink.dp(18f)).coerceAtLeast(ink.dp(8f))
        return RectF(left, top, left + side, top + side)
    }

    /** 二维码只生成一次；绘制与分享共用同一张位图，避免每帧重复编码和分配。 */
    private fun qrBitmap(value: String): Bitmap? {
        qrBitmapCache?.takeIf { it.first == value }?.let { return it.second }
        qrBitmapCache?.second?.takeIf { !it.isRecycled }?.recycle()
        val bitmap = runCatching {
            val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 512, 512,
                mapOf(EncodeHintType.MARGIN to 1))
            Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888).also { result ->
                for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
                    result.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }
        }.getOrNull()
        qrBitmapCache = value to bitmap
        return bitmap
    }

    private fun drawQrPreview(canvas: Canvas, value: String) {
        canvas.drawColor(palette.board)
        val bitmap = qrBitmap(value)
        if (bitmap == null) {
            ink.text(canvas, "内容过长，无法生成二维码", 14f, palette.text, width / 2f, height / 2f)
        } else {
            val bounds = qrBounds()
            card.set(bounds)
            ink.round(canvas, card, 8f, Color.WHITE)
            canvas.drawBitmap(bitmap, null, card, imagePaint)
            ink.text(canvas, "长按二维码分享 · 点击关闭", 13f, palette.text, width / 2f, bounds.bottom + ink.dp(24f))
        }
    }

    private fun shareQrPreview(value: String) {
        val bitmap = qrBitmap(value) ?: return
        runCatching {
            val dir = ClipboardImageProvider.imageDir(context).apply { mkdirs() }
            val expiry = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
            dir.listFiles()?.filter { it.name.startsWith("qingjian-qr-") && it.lastModified() < expiry }?.forEach { it.delete() }
            val file = File.createTempFile("qingjian-qr-", ".png", dir)
            FileOutputStream(file).use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "二维码保存失败" }
            }
            val uri = ClipboardImageProvider.uriOf(file.absolutePath)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(context.contentResolver, "青简二维码", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, "分享二维码").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            android.widget.Toast.makeText(context, "二维码分享失败", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun closeQrPreview() {
        qrPreview = null
        qrBitmapCache?.second?.takeIf { !it.isRecycled }?.recycle()
        qrBitmapCache = null
        invalidate()
    }

    /** 大图按面板大小降采样解码，只留当前这一张。 */
    private fun previewBitmap(path: String): Bitmap? {
        previewDecoded?.let { (decodedPath, bitmap) -> if (decodedPath == path) return bitmap }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= width && bounds.outHeight / (sample * 2) >= height) sample *= 2
        val bitmap = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        previewDecoded = path to bitmap
        return bitmap
    }

    override fun onHold(x: Float, y: Float, rawX: Float) {
        // 二维码长按分享 PNG 图片；普通点击仍由 onTap 关闭预览。
        qrPreview?.let { value ->
            if (qrBounds().contains(x, y)) {
                Haptics.tap(context)
                shareQrPreview(value)
            }
            return
        }
        // 剪贴板卡片的长按由本面板负责：文字条目进入拖动删除，图片静止长按仍可预览。
        if (swipeLongPressed || showingPhrases || preview != null || !list.contains(x, y)) return
        val contentY = y - list.top + listScroll.offset
        val i = (0 until count).firstOrNull {
            val shift = if (tops[it] >= springShiftStartY) springShiftDistance * (1f - springShiftProgress) else 0f
            contentY >= tops[it] + shift && contentY < bottoms[it] + shift
        } ?: return
        preview = clipAt(i)?.image ?: return
        Haptics.tap(context)
        invalidate()
    }

    override fun onBack() {
        when {
            qrPreview != null -> closeQrPreview()
            preview != null -> closePreview()
            else -> super.onBack()
        }
    }

    private fun closePreview() {
        preview = null
        previewDecoded = null
        invalidate()
    }

    /** 顶栏真实底边；列表第一张卡片从此处开始，不额外叠加偏移。 */
    private fun barBottom(): Float = ink.dp(46f)

    private fun ensureFadeShaders(topHeight: Float, bottomHeight: Float, bottom: Float) {
        if (cachedFadeWidth == width && cachedFadeHeight == height &&
            topFadeShader != null && bottomFadeShader != null
        ) return
        cachedFadeWidth = width
        cachedFadeHeight = height
        // 渐隐完全位于顶栏内部：起点 18dp，终点 46dp（列表起点）。
        // DST_IN 的 alpha 色标让卡片从顶栏下缘进入时保持完整清晰。
        val fadeEnd = barBottom()
        val fadeStart = fadeEnd - ink.dp(28f)
        topFadeShader = LinearGradient(
            0f,
            fadeStart,
            0f,
            fadeEnd,
            intArrayOf(0x00000000, 0x33000000, 0xB3000000.toInt(), 0xFF000000.toInt()),
            floatArrayOf(0f, 0.35f, 0.75f, 1f),
            Shader.TileMode.CLAMP,
        )
        bottomFadeShader = LinearGradient(
            0f,
            bottom - bottomHeight,
            0f,
            bottom,
            intArrayOf(0xFF000000.toInt(), 0x66000000, 0x00000000),
            floatArrayOf(0f, 0.65f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    private fun arrange() {
        tops = FloatArray(count)
        bottoms = FloatArray(count)
        dateHeaderLayouts.clear()
        var y = barBottom()
        var previousDate: String? = null
        for (i in 0 until count) {
            val dateKey = if (showingPhrases) null else dateKeyOf(i)
            if (dateKey != null && dateKey != previousDate) {
                val dayCount = timelineDateCounts[dateKey] ?: 0
                dateHeaderLayouts += DateHeaderLayout(dateKey, dayCount, y, dateHeaderWidth(dateKey, dayCount))
                y += ink.dp(DATE_HEADER_HEIGHT_DP)
            }
            val dateProgress = if (dateKey == null) 1f else dateItemProgress(dateKey, i)
            tops[i] = y
            val actionHeight = if (i == expanded && actionLabels().isNotEmpty()) ink.dp(ACTIONS_DP) * expansionProgress else 0f
            val naturalHeight = contentHeight(i) + ink.dp(CARD_PADDING_DP) * 2 + actionHeight
            y += naturalHeight * dateProgress
            bottoms[i] = y
            y += ink.dp(CARD_GAP_DP) * dateProgress
            previousDate = dateKey
        }
        listScroll.overscrollLimit = list.height() * 0.15f
        // 为底部搜索/计数/操作浮层预留 56dp，确保最后一张卡片滚到底仍完整可见。
        y += ink.dp(56f)
        listScroll.max = (y - list.height()).coerceAtLeast(0f)
    }

    private fun textWidth() = (width - ink.dp(CARD_MARGIN_DP) * 2 - ink.dp(CARD_PADDING_DP) * 2 - ink.dp(CHEVRON_DP)).toInt()

    private fun contentHeight(i: Int): Float {
        if (showingPhrases) {
            val bodyHeight = if (i == expanded) {
                val closed = layout(i, false).height.toFloat()
                val open = layout(i, true).height.toFloat()
                closed + (open - closed) * expansionProgress
            } else layout(i, false).height.toFloat()
            return bodyHeight + (if (codeOf(i) != null) ink.dp(CODE_LINE_DP) else 0f)
        }
        val clip = clipAt(i) ?: return 0f
        val bodyHeight = if (clip.image != null) ink.dp(IMAGE_DP) else if (i == expanded) {
            val closed = layout(i, false).height.toFloat()
            val open = layout(i, true).height.toFloat()
            closed + (open - closed) * expansionProgress
        } else layout(i, false).height.toFloat()
        val hasMetadata = clip.copiedAtSeconds > 0L || clip.text.isNotEmpty()
        val metadataHeight = if (hasMetadata) ink.dp(TIME_LINE_DP) else 0f
        return bodyHeight + metadataHeight
    }

    private fun dateKeyOf(i: Int): String? = if (showingPhrases) null else timelineDateKeys.getOrNull(i)
    private fun dateKeyOfItem(item: ClipItem): String =
        if (item.copiedAtSeconds > 0L) SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(item.copiedAtSeconds * 1000L)) else "未知日期"
    /** 统计当前分类/搜索后的可见条目数，而不是原始剪贴板总数。 */
    private fun dateCount(key: String): Int = timelineDateCounts[key] ?: 0

    private fun dateHeaderWidth(key: String, count: Int): Float {
        val label = "$key  ·  $count 条"
        val desired = ink.measure(label, 11f) + ink.dp(42f)
        return desired.coerceAtMost((width - ink.dp(CARD_MARGIN_DP * 2)).coerceAtLeast(ink.dp(72f)))
    }

    /** 日期标签单独绘制、单独命中，不参与卡片滑动删除。 */
    private fun drawDateHeaders(canvas: Canvas) {
        dateHeaderRects.clear()
        for (header in dateHeaderLayouts) {
            val springOffset = if (header.top >= springShiftStartY) springShiftDistance * (1f - springShiftProgress) else 0f
            val deleteOffset = if (deletingTimelineIndex >= 0 && header.top > deleteShiftStartTop) {
                -deleteShiftDistance * deleteProgress
            } else 0f
            val top = list.top + header.top - listScroll.offset + springOffset + deleteOffset
            val height = ink.dp(24f)
            val rect = RectF(
                list.left + ink.dp(CARD_MARGIN_DP),
                top + ink.dp(3f),
                list.left + ink.dp(CARD_MARGIN_DP) + header.width,
                top + ink.dp(3f) + height,
            )
            if (rect.bottom < list.top || rect.top > list.bottom) continue
            dateHeaderRects += header.key to rect
            val progress = dateCollapseProgress[header.key]
                ?: if (header.key in collapsedDateKeys) 0f else 1f
            drawFloatingControl(canvas, rect)
            ink.textStart(canvas, "${header.key}  ·  ${header.count} 条", 11f,
                palette.text, rect.left + ink.dp(11f), rect.centerY() + ink.dp(1f),
                rect.right - ink.dp(26f))
            ink.icon(canvas, if (progress > 0.5f) Icon.COLLAPSE else Icon.EXPAND,
                rect.right - ink.dp(13f), rect.centerY(), 13f, palette.gloss)
        }
    }

    private val sourceIconCache = LruCache<String, Drawable>(48)
    private val sourceIconBaselineOffset = ink.dp(1.5f)

    private fun sourceAppIcon(packageName: String): Drawable? {
        sourceIconCache.get(packageName)?.let { return it }
        val icon = runCatching { context.packageManager.getApplicationIcon(packageName) }.getOrNull() ?: return null
        sourceIconCache.put(packageName, icon)
        return icon
    }

    /** 后台预取来源 App 图标，避免首帧绘制时在主线程同步查 PackageManager。 */
    private fun prefetchSourceIcons(items: List<ClipItem>) {
        val packages = items.mapNotNull { it.sourcePackage }.distinct()
            .filter { sourceIconCache.get(it) == null }
        if (packages.isEmpty()) return
        CLIPBOARD_INDEX_EXECUTOR.execute {
            for (pkg in packages) {
                if (Thread.currentThread().isInterrupted) return@execute
                if (sourceIconCache.get(pkg) != null) continue
                val icon = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull() ?: continue
                sourceIconCache.put(pkg, icon)
            }
            post { if (isAttachedToWindow) invalidate() }
        }
    }

    private fun sourceAppLabel(packageName: String): String =
        sourceAppLabelCache.getOrPut(packageName) {
            runCatching {
                val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
                context.packageManager.getApplicationLabel(appInfo).toString()
            }.getOrDefault(packageName)
        }

    private fun timestampOf(i: Int): String? = if (showingPhrases) null else clipAt(i)?.copiedAtSeconds
        ?.takeIf { it > 0L }
        ?.let { clipTimestampFormat.format(Date(it * 1000L)) }

    /** 按 Unicode 码点统计剪贴板文本字符数；图片条目不显示字数。 */
    private fun characterCountOf(i: Int): Int {
        if (showingPhrases) return 0
        val value = clipAt(i)?.text ?: return 0
        return value.codePointCount(0, value.length)
    }

    /** 常用语的输入码（有才画一行）。 */
    private fun codeOf(i: Int): String? = if (showingPhrases) shownPhrases()[i].code.ifEmpty { null } else null

    /** 列表展示敏感信息时打码；点击上屏、复制和编辑仍使用原始剪贴板内容。 */
    private fun textOf(i: Int): String {
        if (showingPhrases) return shownPhrases()[i].text
        val raw = clipAt(i)?.text.orEmpty()
        // 剪贴板内容由用户主动保存与查看，敏感信息按原文展示；分类仍用于自动分组。
        return raw
    }

    /**
     * 卡片里的字：收着最多 3 行、展开最多 15 行；像代码的（Core 认，见 [CodeView]）等宽、不重排，开着「代码高亮」再按片段上色。
     * 只排前一段，长文不整篇排版。
     */
    private fun layout(i: Int): StaticLayout = layout(i, i == expanded)

    private fun layout(i: Int, open: Boolean): StaticLayout {
        val text = textOf(i)
        val key = "$open|${textWidth()}|$text"
        return layouts.getOrPut(key) {
            val shown = text.take(if (open) 3000 else 600)
            val view = CodeView.of(shown)
            textPaint.textSize = ink.sp(if (view.code) 13f else 15.5f)
            textPaint.typeface = if (view.code) Typeface.MONOSPACE else Typeface.DEFAULT
            textPaint.color = palette.text
            val styled: CharSequence = if (view.code && highlight) colored(shown, view) else shown
            StaticLayout.Builder.obtain(styled, 0, styled.length, TextPaint(textPaint), textWidth().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(if (open) 15 else 3)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setLineSpacing(0f, 1.15f)
                .build()
        }
    }

    /** 按 Core 切的片段上色：关键字品牌色、字符串橙、注释灰（斜体）、数字蓝。 */
    private fun colored(text: String, view: CodeView): CharSequence {
        val styled = SpannableString(text)
        for (span in view.spans) {
            if (span.start < 0 || span.end > text.length || span.start >= span.end) continue
            val color = when (span.kind) {
                "keyword" -> palette.brand
                "string" -> palette.fresh
                "comment" -> palette.gloss
                else -> numberColor
            }
            styled.setSpan(ForegroundColorSpan(color), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (span.kind == "comment") styled.setSpan(StyleSpan(Typeface.ITALIC), span.start, span.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return styled
    }

    private fun drawCard(canvas: Canvas, i: Int, top: Float, bottom: Float, dx: Float) {
        val transitionSave = canvas.save()
        val transition = categoryListTransitionProgress.coerceIn(0f, 1f)
        // 按上传文件的错峰浮入节奏：每项下移 24dp，最多错开 6 × 40ms。
        val entryDelay = if (showingPhrases) 0f else minOf(i, 6) * 0.055f
        val itemTransition = ((transition - entryDelay) / (1f - entryDelay))
            .coerceIn(0f, 1f)
        val eased = 1f - (1f - itemTransition).toDouble().pow(4.0).toFloat()
        val enterOffset = ink.dp(24f) * (1f - eased)
        canvas.translate(0f, enterOffset)
        val shadowBleed = ink.dp(4f)
        transitionLayerBounds.set(
            -shadowBleed,
            top - shadowBleed,
            width.toFloat() + shadowBleed,
            bottom + enterOffset + shadowBleed,
        )
        val transitionLayer = if (eased < 0.999f) {
            canvas.saveLayerAlpha(transitionLayerBounds, (255f * eased).toInt().coerceIn(0, 255))
        } else {
            canvas.save()
        }
        val margin = ink.dp(CARD_MARGIN_DP)
        val padding = ink.dp(CARD_PADDING_DP)
        card.set(margin, top, width - margin, bottom)
        // 按压缩放沿用 GlassItem 的 0.96f 回弹反馈，不改变原有长按/滑动删除命中逻辑。
        val pressScaleSave = canvas.save()
        if (!showingPhrases && i == pressedIndex) {
            canvas.scale(pressScale, pressScale, card.centerX(), card.centerY())
        }
        // 剪贴板条目接入独立玻璃材质；常用语保持原卡片外观，避免改动其既有视觉。
        if (showingPhrases) drawFrostedClipCard(canvas, card)
        else drawGlassClipboardSurface(canvas, card, i, enterOffset, dx)
        val clip = if (showingPhrases) null else clipAt(i)
        val image = clip?.image
        val open = i == expanded
        val bodyHeight = if (image != null) ink.dp(IMAGE_DP) else if (open) {
            val expandedHeight = layout(i, true).height.toFloat() + (if (codeOf(i) != null) ink.dp(CODE_LINE_DP) else 0f)
            val collapsedHeight = layout(i, false).height.toFloat() + (if (codeOf(i) != null) ink.dp(CODE_LINE_DP) else 0f)
            collapsedHeight + (expandedHeight - collapsedHeight) * expansionProgress
        } else {
            layout(i, false).height.toFloat() + (if (codeOf(i) != null) ink.dp(CODE_LINE_DP) else 0f)
        }
        val metadataHeight = if (clip != null && (clip.copiedAtSeconds > 0L || clip.text.isNotEmpty())) ink.dp(TIME_LINE_DP) else 0f
        bodyRevealBoundsRect.set(
            margin + padding, top + padding, width - margin - padding,
            top + padding + bodyHeight + metadataHeight,
        )
        val bodyRevealSave = if (open && image == null && expansionProgress < 0.999f) canvas.saveLayer(bodyRevealBoundsRect, null) else canvas.save()
        if (image != null) {
            thumbnail(image)?.let { bitmap ->
                val h = ink.dp(IMAGE_DP)
                val w = (bitmap.width * h / bitmap.height).coerceAtMost(textWidth().toFloat())
                card.set(margin + padding, top + padding, margin + padding + w, top + padding + h)
                canvas.drawBitmap(bitmap, null, card, null)
            } ?: ink.textStart(canvas, "[图片]", 15f, palette.gloss, margin + padding, top + padding + ink.dp(IMAGE_DP) / 2, width - margin)
        } else {
            canvas.save()
            canvas.translate(margin + padding, top + padding)
            layout(i).draw(canvas)
            canvas.restore()
            codeOf(i)?.let { code ->
                val y = top + padding + layout(i).height + ink.dp(CODE_LINE_DP) / 2
                ink.textStart(canvas, "输入码  $code", 12.5f, palette.gloss, margin + padding, y, width - margin)
            }
        }
        val timestamp = timestampOf(i)
        val characterCount = characterCountOf(i)
        if (timestamp != null || characterCount > 0 || clip != null) {
            val centerY = top + padding + bodyHeight + ink.dp(TIME_LINE_DP) / 2f
            val left = margin + padding
            val right = width - margin - padding

            // 先设字号再计算 baseline，时间与来源统一使用 meta 行的视觉中线。
            timestampPaint.color = palette.gloss
            timestampPaint.textSize = ink.sp(10.5f)
            val baseline = centerY - (timestampPaint.ascent() + timestampPaint.descent()) / 2f
            timestampPaint.textAlign = Paint.Align.RIGHT
            val timeWidth = timestamp?.let(timestampPaint::measureText) ?: 0f
            val timeGap = if (timestamp != null) ink.dp(7f) else 0f
            val timeLeft = right - timeWidth
            timestamp?.let { canvas.drawText(it, right, baseline, timestampPaint) }

            val countLabel = if (characterCount > 0) "${characterCount}字" else null
            val countChipWidth = countLabel?.let { countPaint.measureText(it) + ink.dp(12f) } ?: 0f
            val countGap = if (countLabel != null && timestamp != null) ink.dp(7f) else 0f
            if (countLabel != null) {
                val chipHeight = ink.dp(16f)
                val chipRight = if (timestamp != null) timeLeft - timeGap - countGap else right
                countChip.set(chipRight - countChipWidth, centerY - chipHeight / 2f, chipRight, centerY + chipHeight / 2f)
                countChipPaint.color = (0x24 shl 24) or (palette.brand and 0x00FFFFFF)
                canvas.drawRoundRect(countChip, chipHeight / 2f, chipHeight / 2f, countChipPaint)
                countPaint.color = palette.brand
                countPaint.textAlign = Paint.Align.CENTER
                val countBaseline = centerY - (countPaint.ascent() + countPaint.descent()) / 2f
                canvas.drawText(countLabel, countChip.centerX(), countBaseline, countPaint)
            }

            clip?.let {
                val isVerify = "验证码" in clipCategoryByIndex.getOrNull(clipSourceIndex(i)).orEmpty()
                val sourceName = clip.sourceLabel ?: clip.sourcePackage?.let(::sourceAppLabel).orEmpty()
                val sourceLabel = when {
                    sourceName.isBlank() -> "来源：未知"
                    clip.sourceConfidence >= 80 -> "来源：$sourceName"
                    else -> "可能来自：$sourceName"
                } + (clip.sourceSite?.takeIf { it.isNotBlank() }?.let { "  链接：$it" } ?: "")
                timestampPaint.textSize = ink.sp(9.5f)
                timestampPaint.textAlign = Paint.Align.LEFT
                val metaCenterY = centerY + ink.dp(1.5f)
                val sourceRight = when {
                    countLabel != null -> countChip.left - ink.dp(7f)
                    timestamp != null -> timeLeft - timeGap
                    else -> right
                }.coerceAtLeast(left)
                val iconSize = ink.dp(12f)
                val sourceIcon = clip.sourcePackage?.let(::sourceAppIcon)
                val iconGap = if (sourceIcon != null) ink.dp(4f) else 0f
                val textLeft = left + if (sourceIcon != null) iconSize + iconGap else 0f
                // 图标与来源文字共用 meta 行垂直中线，避免 baseline 偏移导致不对齐。
                if (sourceIcon != null) {
                    val iconTop = (metaCenterY - iconSize / 2f).toInt()
                    sourceIcon.setBounds(
                        left.toInt(), iconTop,
                        (left + iconSize).toInt(), iconTop + iconSize.toInt(),
                    )
                    sourceIcon.draw(canvas)
                }
                val available = (sourceRight - textLeft).coerceAtLeast(0f)
                val suffix = "…"
                val shown = if (timestampPaint.measureText(sourceLabel) <= available) {
                    sourceLabel
                } else {
                    val fit = timestampPaint.breakText(
                        sourceLabel, true,
                        (available - timestampPaint.measureText(suffix)).coerceAtLeast(0f),
                        null,
                    )
                    if (fit > 0) sourceLabel.substring(0, fit) + suffix else ""
                }
                if (shown.isNotEmpty()) {
                    val sourceBaseline = metaCenterY - (timestampPaint.ascent() + timestampPaint.descent()) / 2f
                    canvas.drawText(shown, textLeft, sourceBaseline, timestampPaint)
                }
            }
            timestampPaint.textAlign = Paint.Align.LEFT
            timestampPaint.textSize = ink.sp(11f)
        }
        if (open && image == null && expansionProgress < 0.999f) drawDiagonalFadeMask(canvas, bodyRevealBoundsRect, expansionProgress)
        canvas.restoreToCount(bodyRevealSave)
        ink.icon(canvas, if (open) Icon.COLLAPSE else Icon.EXPAND, width - margin - ink.dp(CHEVRON_DP) / 2, top + padding + ink.dp(11f), 20f, palette.gloss)
        if (open && actionLabels().isNotEmpty() && expansionProgress > 0f) {
            val actionHeight = ink.dp(ACTIONS_DP) * expansionProgress
            val actionBounds = RectF(margin, bottom - actionHeight, width - margin, bottom)
            val save = canvas.saveLayer(actionBounds, null)
            drawActions(canvas, bottom - ink.dp(ACTIONS_DP), bottom)
            if (expansionProgress < 0.999f) drawDiagonalFadeMask(canvas, actionBounds, expansionProgress)
            canvas.restoreToCount(save)
        }
        canvas.restoreToCount(pressScaleSave)
        canvas.restoreToCount(transitionLayer)
        canvas.restoreToCount(transitionSave)
    }

    private fun actionLabels(): List<Pair<Icon, String>> {
        if (showingPhrases) return listOf(Icon.PEN to "编辑", Icon.TOP to "移至首位", Icon.TRASH to "删除")
        val clip = clipAt(expanded) ?: return emptyList()
        val phones = ScanContent.extractPhones(clip.text)
        val contextual = when {
            ScanContent.parseWifi(clip.text) != null -> listOf(Icon.LOCK to "加入 WiFi")
            ScanContent.webUrl(clip.text) != null -> listOf(Icon.GLOBE to "访问网址")
            phones.size > 1 -> listOf(Icon.PHONE to "选择号码")
            phones.size == 1 -> listOf(Icon.PHONE to "电话号码")
            else -> emptyList()
        }
        if (clip.image != null) return contextual + listOf(Icon.COPY to "复制")
        return contextual + listOf(Icon.TRANSLATE to "翻译", Icon.COPY to "复制", Icon.PEN to "编辑", Icon.PLUS to "常用语", Icon.SPLIT to "拆词", Icon.CAMERA to "二维码")
    }

    /** 每个操作的宽度：96dp，剪贴板文字的四个在窄屏上放不下时均分卡片宽度。 */
    private fun actionWidth() =
        if (actionLabels().isEmpty()) 0f else minOf(ink.dp(96f), (width - ink.dp(2 * (CARD_MARGIN_DP + CARD_PADDING_DP))) / actionLabels().size)

    private fun drawActions(canvas: Canvas, top: Float, bottom: Float) {
        val cy = (top + bottom) / 2 - ink.dp(4f)
        val buttonSize = ink.dp(22f)
        var x = ink.dp(CARD_MARGIN_DP + CARD_PADDING_DP)
        for ((icon, label) in actionLabels()) {
            // 每个操作图标独立放进半透明磨砂胶囊，避免只有整条操作区有底色。
            val iconBounds = RectF(
                x, cy - buttonSize / 2f,
                x + buttonSize, cy + buttonSize / 2f,
            )
            drawFloatingControl(canvas, iconBounds)
            ink.icon(canvas, icon, iconBounds.centerX(), iconBounds.centerY(), 14f, palette.gloss)
            ink.textStart(canvas, label, 11.5f, palette.text,
                x + buttonSize + ink.dp(4f), cy, x + actionWidth())
            x += actionWidth()
        }
    }

    /** 图片解码放到单线程后台执行，避免剪贴板面板绘制期间阻塞输入法主线程。 */
    private fun thumbnail(path: String): Bitmap? {
        if (thumbnails.containsKey(path)) return thumbnails[path]
        synchronized(pendingThumbnails) {
            if (!pendingThumbnails.add(path)) return null
        }
        IMAGE_DECODER.execute {
            val bitmap = decodeThumbnail(path)
            synchronized(pendingThumbnails) { pendingThumbnails.remove(path) }
            post {
                if (thumbnails.size >= 32 && !thumbnails.containsKey(path)) {
                    thumbnails.keys.firstOrNull()?.let { thumbnails.remove(it) }
                }
                thumbnails[path] = bitmap
                if (isAttachedToWindow) invalidate()
            }
        }
        return null
    }

    private fun decodeThumbnail(path: String): Bitmap? {
        return try {
            if (!File(path).isFile) {
                null
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                    null
                } else {
                    val target = ink.dp(IMAGE_DP).toInt().coerceAtLeast(1)
                    var sample = 1
                    while (maxOf(bounds.outWidth / (sample * 2), bounds.outHeight / (sample * 2)) >= target) {
                        sample *= 2
                    }
                    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                        inDither = true
                    })
                }
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    /** 搜索与剪贴板操作图标行悬浮覆盖列表下部，不贴列表底边，留出可见的呼吸空间。 */
    // 搜索框、计数和三个操作按钮作为整组浮层上移，避免被面板底部裁切。
    private fun actionRowTop() = height - ink.dp(132f)
    private fun actionButtonBounds(index: Int): RectF {
        // 三个独立圆形按钮：触摸区域与实际圆形底板一致，避免横向椭圆。
        val buttonSize = ink.dp(36f)
        val gap = ink.dp(6f)
        val right = width - ink.dp(8f)
        val buttonLeft = right - (3 - index) * (buttonSize + gap) + gap
        val top = actionRowTop() + (ink.dp(40f) - buttonSize) / 2f
        return RectF(buttonLeft, top, buttonLeft + buttonSize, top + buttonSize)
    }
    private fun deleteBackwardBounds(): RectF = actionButtonBounds(0)
    private fun pasteToggleBounds(): RectF = actionButtonBounds(1)
    private fun pasteNextCellBounds(): RectF = actionButtonBounds(2)

    private fun isPasteSummaryTouch(x: Float, y: Float): Boolean =
        !showingPhrases && y >= actionRowTop() && y < actionRowTop() + ink.dp(SEARCH_BAR_DP) &&
            (deleteBackwardBounds().contains(x, y) || pasteToggleBounds().contains(x, y) || pasteNextCellBounds().contains(x, y))

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        // 翻译图标短按按当前学习语言自动识别翻译；长按弹出目标语言浮动选择。
        if (translateActionTracking) {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
                    if (kotlin.math.hypot((event.x - translateActionDownX).toDouble(), (event.y - translateActionDownY).toDouble()) > slop) {
                        removeCallbacks(translateActionLongPressRunnable)
                        translateActionTracking = false
                        translateActionIndex = -1
                    }
                    return true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    removeCallbacks(translateActionLongPressRunnable)
                    val index = translateActionIndex
                    val wasLong = translateActionLongPressed
                    translateActionTracking = false
                    translateActionIndex = -1
                    translateActionLongPressed = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (!wasLong && index >= 0) {
                        val text = clipAt(index)?.text.orEmpty().trim()
                        if (text.isBlank()) actions.toast("这条剪贴板记录没有可翻译的文字")
                        else actions.translateClipboardText(text, null)
                        Haptics.tap(context)
                    }
                    return true
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(translateActionLongPressRunnable)
                    translateActionTracking = false
                    translateActionIndex = -1
                    translateActionLongPressed = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
        }
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN && !showingPhrases && expanded >= 0) {
            val contentY = event.y - list.top + listScroll.offset
            val row = (0 until count).firstOrNull { contentY >= tops[it] && contentY < bottoms[it] }
            if (row != null && row == expanded && actionLabels().any { it.second == "翻译" } &&
                contentY > bottoms[row] - ink.dp(ACTIONS_DP)) {
                val action = ((event.x - ink.dp(CARD_MARGIN_DP + CARD_PADDING_DP)) / actionWidth()).toInt()
                if (actionLabels().getOrNull(action)?.second == "翻译") {
                    translateActionTracking = true
                    translateActionIndex = row
                    translateActionLongPressed = false
                    translateActionDownX = event.x
                    translateActionDownY = event.y
                    parent?.requestDisallowInterceptTouchEvent(true)
                    postDelayed(translateActionLongPressRunnable, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                    return true
                }
            }
        }
        // 删除淡出期间锁住本面板的新触摸，避免搜索/筛选改变待删除条目的索引。
        if (deletingTimelineIndex >= 0) return true
        // 底部悬浮操作行由本面板独占处理，避免父容器抢走按钮触摸序列。
        if (pasteSummaryTracking || (event.actionMasked == android.view.MotionEvent.ACTION_DOWN &&
                isPasteSummaryTouch(event.x, event.y))) {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    pasteSummaryTracking = true
                    deleteBackwardTracking = deleteBackwardBounds().contains(event.x, event.y)
                    pasteToggleTracking = pasteToggleBounds().contains(event.x, event.y)
                    pasteNextCellTracking = pasteNextCellBounds().contains(event.x, event.y)
                    deleteRepeatStarted = false
                    if (deleteBackwardTracking) {
                        postDelayed(deleteRepeatRunnable, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                    }
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (deleteBackwardTracking && !deleteBackwardBounds().contains(event.x, event.y)) {
                        removeCallbacks(deleteRepeatRunnable)
                        deleteBackwardTracking = false
                    }
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val activateDelete = deleteBackwardTracking && deleteBackwardBounds().contains(event.x, event.y)
                    val activateEnter = pasteToggleTracking && pasteToggleBounds().contains(event.x, event.y)
                    val activateNext = pasteNextCellTracking && pasteNextCellBounds().contains(event.x, event.y)
                    removeCallbacks(deleteRepeatRunnable)
                    val repeated = deleteRepeatStarted
                    pasteSummaryTracking = false
                    deleteBackwardTracking = false
                    pasteToggleTracking = false
                    pasteNextCellTracking = false
                    deleteRepeatStarted = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (activateDelete && !repeated) {
                        actions.deleteBackward()
                        Haptics.tap(context)
                    }
                    if (activateEnter || activateNext) {
                        val prefs = Settings.preferences(context)
                        if (activateEnter) {
                            pasteEnter = !pasteEnter
                            if (pasteEnter) pasteNextCell = false
                        } else {
                            pasteNextCell = !pasteNextCell
                            if (pasteNextCell) pasteEnter = false
                        }
                        prefs.edit()
                            .putBoolean(Settings.KEY_CLIPBOARD_PASTE_ENTER, pasteEnter)
                            .putBoolean(Settings.KEY_CLIPBOARD_PASTE_NEXT_CELL, pasteNextCell)
                            .apply()
                        clearArmed = false
                        Haptics.tap(context)
                        invalidate()
                    }
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(deleteRepeatRunnable)
                    pasteSummaryTracking = false
                    deleteBackwardTracking = false
                    pasteToggleTracking = false
                    pasteNextCellTracking = false
                    deleteRepeatStarted = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return true
        }

        // 日期标签独立接管轻点/长按：长按弹出当前剪贴板日期目录，不影响卡片滑动删除。
        if (dateHeaderTouchKey != null) {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
                    if (kotlin.math.hypot(
                            (event.x - dateHeaderTouchX).toDouble(),
                            (event.y - dateHeaderTouchY).toDouble(),
                        ) > slop || !dateHeaderTouchRect.contains(event.x, event.y)
                    ) {
                        removeCallbacks(dateHeaderLongPressRunnable)
                        // 从日期标签滑出时按取消处理，不能在抬手时误触发折叠/展开。
                        dateHeaderLongPressed = true
                    }
                    return true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    removeCallbacks(dateHeaderLongPressRunnable)
                    val key = dateHeaderTouchKey
                    val wasLongPressed = dateHeaderLongPressed
                    dateHeaderTouchKey = null
                    dateHeaderLongPressed = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (!wasLongPressed && key != null) {
                        expanded = -1
                        expansionAnimator?.cancel()
                        expansionProgress = 0f
                        toggleDateGroup(key)
                        Haptics.tap(context)
                    }
                    return true
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(dateHeaderLongPressRunnable)
                    dateHeaderTouchKey = null
                    dateHeaderLongPressed = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return true
                }
            }
        }
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN &&
            !showingPhrases && preview == null && qrPreview == null
        ) {
            val header = dateHeaderRects.firstOrNull { it.second.contains(event.x, event.y) }
            if (header != null) {
                dateHeaderTouchKey = header.first
                dateHeaderTouchX = event.x
                dateHeaderTouchY = event.y
                dateHeaderTouchRect.set(header.second)
                dateHeaderLongPressed = false
                parent?.requestDisallowInterceptTouchEvent(true)
                postDelayed(dateHeaderLongPressRunnable,
                    android.view.ViewConfiguration.getLongPressTimeout().toLong())
                return true
            }
        }

        if (swipeTracking) {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - swipeDownX
                    val dy = event.y - swipeDownY
                    if (swipeLongPressed) {
                        if (kotlin.math.abs(dx) > kotlin.math.abs(dy) * SWIPE_DIRECTION_RATIO) {
                            swipeOffsetX = dx.coerceIn(-width * 0.9f, width * 0.9f)
                            invalidate()
                        }
                        return true
                    }
                    // 长按前若手指已明显移动，取消删除候选，让原有纵向列表滚动/点击识别接管。
                    val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
                    if (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) {
                        removeCallbacks(activateSwipeRunnable)
                        resetSwipeTracking()
                    }
                }
                android.view.MotionEvent.ACTION_UP -> {
                    removeCallbacks(activateSwipeRunnable)
                    if (swipeLongPressed) {
                        val index = swipeClipIndex
                        val shouldDelete = kotlin.math.abs(swipeOffsetX) >= ink.dp(SWIPE_DELETE_DP)
                        val deleteDirectionOnRelease = if (swipeOffsetX < 0f) -1f else 1f
                        val image = clipAt(index)?.image
                        val releaseOffsetX = swipeOffsetX
                        resetSwipeTracking()
                        parent?.requestDisallowInterceptTouchEvent(false)
                        if (shouldDelete) {
                            animateSwipeDelete(index, deleteDirectionOnRelease, releaseOffsetX)
                            Haptics.tap(context)
                        } else if (image != null) {
                            preview = image
                            invalidate()
                        }
                        invalidate()
                        return true
                    }
                    resetSwipeTracking()
                }
                android.view.MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(activateSwipeRunnable)
                    val consumed = swipeLongPressed
                    resetSwipeTracking()
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (consumed) return true
                }
            }
        } else if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN &&
            !showingPhrases && preview == null && qrPreview == null && list.contains(event.x, event.y) &&
            !searchRect.contains(event.x, event.y) && !categoryRect.contains(event.x, event.y) &&
            categoryChipRects.none { it.second.contains(event.x, event.y) } &&
            dateHeaderRects.none { it.second.contains(event.x, event.y) } &&
            !deleteBackwardRect.contains(event.x, event.y) && !pasteToggleRect.contains(event.x, event.y) &&
            !pasteNextCellRect.contains(event.x, event.y)) {
            val contentY = event.y - list.top + listScroll.offset
            val index = (0 until count).firstOrNull {
                val rowTop = tops.getOrElse(it) { Float.MAX_VALUE }
                val rowBottom = bottoms.getOrElse(it) { Float.MIN_VALUE }
                val shift = if (rowTop >= springShiftStartY) springShiftDistance * (1f - springShiftProgress) else 0f
                contentY >= rowTop + shift && contentY < rowBottom + shift
            } ?: -1
            if (index >= 0) {
                swipeTracking = true
                swipeLongPressed = false
                swipeOffsetX = 0f
                swipeDownX = event.x
                swipeDownY = event.y
                swipeClipIndex = index
                pressedIndex = index
                animatePress(0.96f)
                postDelayed(activateSwipeRunnable, android.view.ViewConfiguration.getLongPressTimeout().toLong())
            }
        }
        return super.dispatchTouchEvent(event)
    }

    private fun animatePress(to: Float) {
        val generation = ++pressAnimGeneration
        pressAnim?.cancel()
        pressAnim = ValueAnimator.ofFloat(pressScale, to).apply {
            duration = 220L
            interpolator = android.view.animation.OvershootInterpolator(2.5f)
            addUpdateListener {
                pressScale = it.animatedValue as Float
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    // 只允许当前这一轮回弹清理状态，避免快速二次按下被旧动画误清除。
                    if (generation == pressAnimGeneration && to >= 0.999f) {
                        pressScale = 1f
                        pressedIndex = -1
                        pressAnim = null
                        invalidate()
                    }
                }
            })
            start()
        }
    }

    private fun resetSwipeTracking() {
        removeCallbacks(activateSwipeRunnable)
        swipeTracking = false
        swipeLongPressed = false
        swipeOffsetX = 0f
        swipeClipIndex = -1
        if (pressedIndex >= 0) animatePress(1f)
    }

    private fun animateSwipeDelete(index: Int, direction: Float, startOffsetX: Float) {
        if (index !in 0 until count || deletingTimelineIndex >= 0) return
        if (clipSourceIndex(index) !in clips.indices) return
        deleteAnimator?.cancel()
        deletingTimelineIndex = index
        deleteProgress = 0f
        deleteDirection = direction
        deleteStartOffsetX = startOffsetX
        val oldTop = tops.getOrNull(index) ?: 0f
        val oldBottom = bottoms.getOrNull(index) ?: oldTop
        val deletingDateKey = dateKeyOf(index)
        val removesDateHeader = deletingDateKey?.let { (timelineDateCounts[it] ?: 0) == 1 } == true
        val rowProgress = deletingDateKey?.let { dateItemProgress(it, index) } ?: 1f
        deleteShiftStartTop = oldTop
        deleteShiftDistance = (oldBottom - oldTop + ink.dp(CARD_GAP_DP) * rowProgress +
            if (removesDateHeader) ink.dp(DATE_HEADER_HEIGHT_DP) else 0f).coerceAtLeast(ink.dp(12f))
        swipeTracking = false
        swipeLongPressed = false
        deleteAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700L
            interpolator = android.view.animation.DecelerateInterpolator(1.15f)
            addUpdateListener { deleteProgress = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    val target = deletingTimelineIndex
                    // 上方条目已经与退出动画同步移动；提交删除后直接接上新布局，不再追加第二段延迟位移动画。
                    deletingTimelineIndex = -1
                    deleteProgress = 0f
                    deleteShiftStartTop = Float.POSITIVE_INFINITY
                    deleteShiftDistance = 0f
                    deleteAnimator = null
                    swipeOffsetX = 0f
                    deleteStartOffsetX = 0f
                    if (target >= 0) deleteClipAt(target, alreadyShifted = true)
                    invalidate()
                }
            })
            start()
        }
    }

    /** 长按日期标签弹出可见剪贴板日期目录。 */
    private fun showDatePicker(anchorKey: String) {
        datePickerPopup?.dismiss()
        // 日期目录覆盖剪贴板中的全部记录，不受当前搜索词或分类筛选影响。
        val dates = clips.groupBy(::dateKeyOfItem).entries
            .sortedByDescending { entry ->
                entry.value.maxOfOrNull { it.copiedAtSeconds } ?: 0L
            }
            .map { it.key to it.value.size }
        if (dates.isEmpty()) return
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                setColor(palette.surface)
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1).coerceAtLeast(1), palette.faint)
            }
            elevation = dp(16).toFloat()
        }
        content.addView(TextView(context).apply {
            text = "选择剪贴板日期"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(5), dp(10), dp(9))
        }, LinearLayout.LayoutParams(-1, -2))
        val scroll = ScrollView(context).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        dates.forEach { (key, amount) ->
            rows.addView(TextView(context).apply {
                text = "$key    $amount 条"
                textSize = 13.5f
                setTextColor(if (key == anchorKey) palette.brand else palette.text)
                gravity = Gravity.CENTER_VERTICAL
                minHeight = dp(44)
                setPadding(dp(12), dp(4), dp(12), dp(4))
                background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(if (key == anchorKey) (palette.brand and 0x18FFFFFF) else Color.TRANSPARENT)
                }
                setOnClickListener {
                    datePickerPopup?.dismiss()
                    datePickerPopup = null
                    // 选择全部记录中的日期时，先清除会隐藏目标日期的搜索/分类筛选。
                    if (searchQuery.isNotEmpty() || activeClipCategory != null) {
                        searchQuery = ""
                        activeClipCategory = null
                        scheduleClipSearch("")
                    }
                    animateScrollToDate(key)
                    Haptics.tap(context)
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        scroll.addView(rows)
        content.addView(scroll, LinearLayout.LayoutParams(-1, dp(292)))
        val popupWidth = minOf(dp(252), (resources.displayMetrics.widthPixels - dp(32)).coerceAtLeast(dp(200)))
        val popup = PopupWindow(content, popupWidth, WindowManager.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(16).toFloat()
        }
        datePickerPopup = popup
        popup.setOnDismissListener {
            if (datePickerPopup === popup) datePickerPopup = null
            datePickerAnimator?.cancel()
            datePickerAnimator = null
        }
        val location = IntArray(2)
        getLocationOnScreen(location)
        val anchor = dateHeaderRects.firstOrNull { it.first == anchorKey }?.second
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val x = (location[0] + (anchor?.left ?: width * 0.5f).toInt())
            .coerceIn(dp(8), (screenWidth - popupWidth - dp(8)).coerceAtLeast(dp(8)))
        val y = (location[1] + (anchor?.bottom ?: height * 0.25f).toInt())
            .coerceIn(dp(24), (screenHeight - dp(340)).coerceAtLeast(dp(24)))
        popup.showAtLocation(this, Gravity.TOP or Gravity.START, x, y)
        content.alpha = 0f
        content.scaleX = 0.94f
        content.scaleY = 0.94f
        datePickerAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520L
            interpolator = android.view.animation.DecelerateInterpolator(1.15f)
            addUpdateListener {
                val p = it.animatedValue as Float
                content.alpha = p
                content.scaleX = 0.94f + 0.06f * p
                content.scaleY = 0.94f + 0.06f * p
            }
            start()
        }
    }

    /** 平滑滚动到选中的日期标题，滚动位置由共享 ScrollState 继续管理。 */
    private fun animateScrollToDate(key: String) {
        val header = dateHeaderLayouts.firstOrNull { it.key == key } ?: return
        dateScrollAnimator?.cancel()
        listScroll.stop()
        val start = listScroll.offset
        val end = (header.top - ink.dp(6f)).coerceIn(0f, listScroll.max)
        var previous = start
        dateScrollAnimator = ValueAnimator.ofFloat(start, end).apply {
            duration = 900L
            interpolator = android.view.animation.DecelerateInterpolator(1.05f)
            addUpdateListener {
                val value = it.animatedValue as Float
                listScroll.drag(value - previous)
                previous = value
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    dateScrollAnimator = null
                }
            })
            start()
        }
    }

    private fun deleteClipAt(index: Int, alreadyShifted: Boolean = false) {
        val sourceIndex = clipSourceIndex(index)
        if (sourceIndex !in clips.indices) return
        val oldTop = tops.getOrNull(index) ?: 0f
        val oldBottom = bottoms.getOrNull(index) ?: oldTop
        val removesDateHeader = !showingPhrases && dateKeyOf(index)?.let { (timelineDateCounts[it] ?: 0) == 1 } == true
        val removedHeight = (oldBottom - oldTop + ink.dp(CARD_GAP_DP) +
            if (removesDateHeader) ink.dp(DATE_HEADER_HEIGHT_DP) else 0f).coerceAtLeast(ink.dp(12f))
        clearAccessibilityElementFocusForContentReplacement()
        ClipboardStore.remove(context, sourceIndex, actions.clipboardLimit)
        // 乐观更新当前快照：保留筛选结果与分类索引，只平移被删除项之后的 sourceIndex，
        // 避免重建整份索引时短暂回到“全部条目”造成分类列表闪刷。
        clips = clips.toMutableList().also { it.removeAt(sourceIndex) }
        fun shifted(index: Int) = when {
            index < sourceIndex -> index
            index > sourceIndex -> index - 1
            else -> -1
        }
        clipSearchEntries = clipSearchEntries.mapNotNull { entry ->
            val next = shifted(entry.sourceIndex)
            if (next < 0) null else ClipSearchEntry(next, entry.text, entry.alternatives)
        }
        clipCategoryByIndex = clipCategoryByIndex.filterIndexed { index, _ -> index != sourceIndex }
        visibleClipIndices = visibleClipIndices.mapNotNull { index ->
            val next = shifted(index)
            next.takeIf { it >= 0 }
        }
        lastCompletedSearchResults = lastCompletedSearchResults.mapNotNull { entry ->
            val next = shifted(entry.sourceIndex)
            if (next < 0) null else ClipSearchEntry(next, entry.text, entry.alternatives)
        }
        categoryLabelsCache = clipCategoryByIndex.asSequence().flatten().groupingBy { it }.eachCount()
            .entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { it.key to it.key }
        // 当前分类最后一条被删除后，自动退出空分类并恢复剩余剪贴板条目。
        val selectedCategory = activeClipCategory
        if (selectedCategory != null && clipCategoryByIndex.none { selectedCategory in it }) {
            activeClipCategory = null
            visibleClipIndices = clips.indices.toList()
            lastCompletedSearchQuery = ""
            lastCompletedSearchResults = clipSearchEntries
            if (searchQuery.isNotBlank()) scheduleClipSearch(searchQuery)
        }
        rebuildTimelineIndices()
        layouts.clear()
        arrange()
        invalidate()
        app.qingjian.inputmethod.clipboard.sync.ClipboardSync.changed()
        collapse(resetScroll = false)
        springShiftAnimator?.cancel()
        if (!alreadyShifted) {
            // 展开卡片菜单中的普通删除仍保留原有弹性上移；滑动删除已同步移动过，不再二次位移。
            springShiftStartY = oldTop
            springShiftDistance = removedHeight
            springShiftProgress = 0f
            springShiftAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 520L
                interpolator = android.view.animation.OvershootInterpolator(0.72f)
                addUpdateListener { springShiftProgress = it.animatedValue as Float; invalidate() }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        springShiftProgress = 1f
                        springShiftStartY = Float.POSITIVE_INFINITY
                        springShiftDistance = 0f
                        springShiftAnimator = null
                        invalidate()
                    }
                })
                start()
            }
        } else {
            springShiftStartY = Float.POSITIVE_INFINITY
            springShiftDistance = 0f
            springShiftProgress = 1f
            springShiftAnimator = null
        }
        notifyAccessibilityContentChanged()
    }

    override fun onTap(x: Float, y: Float) {
        if (searchEditing && !searchRect.contains(x, y)) {
            animateSearchWidth(false)
            removeCallbacks(searchCursorBlink)
            searchCursorVisible = false
            searchPopup?.dismiss()
            searchPopup = null
            searchEditing = false
            context.getSharedPreferences(SEARCH_STATE_PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(SEARCH_EDITOR_ACTIVE, false).apply()
        }
        if (qrPreview != null) {
            closeQrPreview()
            return
        }
        preview?.let { path ->
            val send = y > height - ink.dp(PREVIEW_BAR_DP) && x > width / 2f
            closePreview()
            if (send) actions.commitImage(path)
            return
        }
        when {
            !showingPhrases && dateHeaderRects.firstOrNull { it.second.contains(x, y) } != null -> {
                val key = dateHeaderRects.first { it.second.contains(x, y) }.first
                expanded = -1
                expansionAnimator?.cancel()
                expansionProgress = 0f
                toggleDateGroup(key)
                Haptics.tap(context)
            }
            !showingPhrases && deleteBackwardRect.contains(x, y) -> actions.deleteBackward()
            !showingPhrases && pasteToggleRect.contains(x, y) -> {
                pasteEnter = !pasteEnter
                if (pasteEnter) pasteNextCell = false
                Settings.preferences(context).edit()
                    .putBoolean(Settings.KEY_CLIPBOARD_PASTE_ENTER, pasteEnter)
                    .putBoolean(Settings.KEY_CLIPBOARD_PASTE_NEXT_CELL, pasteNextCell)
                    .apply()
                invalidate()
            }
            !showingPhrases && pasteNextCellRect.contains(x, y) -> {
                pasteNextCell = !pasteNextCell
                if (pasteNextCell) pasteEnter = false
                Settings.preferences(context).edit()
                    .putBoolean(Settings.KEY_CLIPBOARD_PASTE_ENTER, pasteEnter)
                    .putBoolean(Settings.KEY_CLIPBOARD_PASTE_NEXT_CELL, pasteNextCell)
                    .apply()
                invalidate()
            }
            showingPhrases && pageAddHit.contains(x, y) -> {
                Haptics.tap(context)
                actions.editPhrase(null, visiblePhraseGroups.getOrNull(groups.selected) ?: PhraseRules.defaultGroup)
            }
            showingPhrases && y > groupTop() -> groups.indexAt(x)?.let { index ->
                groups.selected = index
                lastGroup = visiblePhraseGroups[index]
                collapse()
            }
            !showingPhrases && categoryHitAt(x, y) != null -> {
                val id = categoryHitAt(x, y)!!
                activeClipCategory = if (activeClipCategory == id) null else id
                expanded = -1
                    expansionAnimator?.cancel()
                    expansionProgress = 0f
                    lastCompletedSearchQuery = ""
                    lastCompletedSearchResults = clipSearchEntries
                    // 分类切换先同步刷新可见列表，避免用户必须再次点击才能看到筛选结果。
                    val category = activeClipCategory
                    if (searchQuery.isBlank()) {
                        visibleClipIndices = clips.indices.filter { index ->
                            category == null || category in clipCategoryByIndex.getOrNull(index).orEmpty()
                        }
                        rebuildTimelineIndices()
                        layouts.clear()
                        arrange()
                        invalidate()
                    } else {
                        scheduleClipSearch(searchQuery)
                    }
                animateCategoryListTransition()
                invalidate()
            }
            !showingPhrases && categoryRect.contains(x, y) -> {
                val wasExpanded = categoryExpanded
                categoryExpanded = !categoryExpanded
                categoryAnimationSignature = emptyList()
                animateCategoryExpansion(categoryExpanded)
                // 展开分类面板只显示标签，不重建/重排底层剪贴板列表，
                // 也不启动列表入场动画，避免点击分类图标时卡片闪现。
                if (wasExpanded && activeClipCategory != null) {
                    activeClipCategory = null
                    lastCompletedSearchQuery = ""
                    lastCompletedSearchResults = clipSearchEntries
                    scheduleClipSearch(searchQuery)
                    animateCategoryListTransition()
                }
                invalidate()
            }
            !showingPhrases && searchRect.contains(x, y) -> {
                if (searchWidthProgress > 0.7f && x > searchRect.right - ink.dp(26f) && searchQuery.isNotEmpty()) updateSearchQuery("")
                else openSearchEditor()
            }
            list.contains(x, y) -> tapList(x, y - list.top + listScroll.offset)
        }
        clearArmed = false
    }

    /** 搜索框、计数与底部操作图标共用玻璃底板：染色、顶光、折射边缘与柔和投影。 */
    private fun drawFloatingControl(canvas: Canvas, rect: RectF, active: Boolean = false) {
        if (rect.isEmpty) return
        val radius = rect.height() / 2f
        floatingControlPaint.style = Paint.Style.FILL
        // 先铺一层带主题色的半透明雾膜，再叠柔白折射高光，形成磨砂玻璃的厚度。
        floatingControlPaint.shader = null
        floatingControlPaint.color = (if (active) palette.brand else palette.surface) and 0x00FFFFFF or
            ((if (active) 0xA0 else 0x78) shl 24)
        canvas.drawRoundRect(rect, radius, radius, floatingControlPaint)
        floatingControlPaint.color = Color.WHITE
        floatingControlPaint.shader = LinearGradient(
            rect.left, rect.top, rect.right, rect.bottom,
            if (active) intArrayOf(0xBFFFFFFF.toInt(), 0x48FFFFFF, palette.brand)
            else intArrayOf(0xA8FFFFFF.toInt(), 0x38FFFFFF, 0x20FFFFFF),
            floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP,
        )
        floatingControlPaint.setShadowLayer(ink.dp(7f), 0f, ink.dp(2f), 0x55000000)
        canvas.drawRoundRect(rect, radius, radius, floatingControlPaint)
        floatingControlPaint.clearShadowLayer()
        floatingControlPaint.shader = null
        floatingControlPaint.style = Paint.Style.STROKE
        floatingControlPaint.strokeWidth = ink.dp(1f)
        floatingControlPaint.color = 0xA6FFFFFF.toInt()
        val rim = RectF(rect).apply { inset(ink.dp(0.6f), ink.dp(0.6f)) }
        canvas.drawRoundRect(rim, (radius - ink.dp(0.6f)).coerceAtLeast(0f),
            (radius - ink.dp(0.6f)).coerceAtLeast(0f), floatingControlPaint)
        floatingControlPaint.style = Paint.Style.FILL
        floatingControlPaint.shader = LinearGradient(rect.left, rect.top, rect.left, rect.centerY(),
            0x48FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(RectF(rect).apply {
            inset(ink.dp(2f), ink.dp(2f))
            bottom = rect.centerY()
        }, radius * 0.8f, radius * 0.8f, floatingControlPaint)
        floatingControlPaint.shader = null
    }

    /** 常用语新增入口悬浮在底部分组胶囊旁，样式与 Emoji 的浮动分类栏一致。 */
    private fun drawPhraseAddButton(canvas: Canvas) {
        val size = ink.dp(40f)
        val right = width - ink.dp(7f)
        val bottom = height - ink.dp(FLOATING_BOTTOM_SAFE_DP)
        pageAddButton.set(right - size, bottom - size, right, bottom)
        pageAddHit.set(pageAddButton)
        ink.fill.color = palette.surface
        ink.fill.setShadowLayer(ink.dp(7f), 0f, ink.dp(2f), 0x55000000)
        canvas.drawRoundRect(pageAddButton, size / 2f, size / 2f, ink.fill)
        ink.fill.clearShadowLayer()
        ink.icon(canvas, Icon.PLUS, pageAddButton.centerX(), pageAddButton.centerY(), 21f, palette.brand)
    }

    private fun collapse(resetScroll: Boolean = true) {
        expansionAnimator?.cancel()
        expansionProgress = 0f
        expanded = -1
        if (resetScroll) {
            listScroll.reset()
            lastClipScrollOffset = 0f
            restoreClipScrollPending = false
        } else if (!showingPhrases) {
            lastClipScrollOffset = listScroll.offset
        }
        layouts.clear()
    }

    private fun onRightIcon() {
        if (showingPhrases) {
            actions.editPhrase(null, visiblePhraseGroups.getOrNull(groups.selected) ?: PhraseRules.defaultGroup)
        } else if (clips.isNotEmpty()) {
            if (clearArmed) {
                clearAccessibilityElementFocusForContentReplacement()
                clips = ClipboardStore.clear(context, actions.clipboardLimit)
                rebuildClipSearchIndex()
                app.qingjian.inputmethod.clipboard.sync.ClipboardSync.changed()
                clearArmed = false
                collapse()
                notifyAccessibilityContentChanged()
            } else {
                clearArmed = true
            }
        }
    }

    /** [y] 是列表内容里的位置（已加滚动）。 */
    private fun tapList(x: Float, y: Float) {
        val i = (0 until count).firstOrNull {
            val shift = if (tops[it] >= springShiftStartY) springShiftDistance * (1f - springShiftProgress) else 0f
            y >= tops[it] + shift && y < bottoms[it] + shift
        } ?: return
        val rowShift = if (tops[i] >= springShiftStartY) springShiftDistance * (1f - springShiftProgress) else 0f
        val chevron = x > width - ink.dp(CARD_MARGIN_DP + CHEVRON_DP + 8f) && y < tops[i] + rowShift + ink.dp(CARD_PADDING_DP + 30f)
        val inActions = i == expanded && actionLabels().isNotEmpty() && y > bottoms[i] + rowShift - ink.dp(ACTIONS_DP)
        when {
            chevron -> {
                val wasExpanded = expanded == i
                if (wasExpanded) {
                    // 保留当前展开项直到反向翻页结束，避免正文瞬间跳回三行。
                    animateExpansion(false) {
                        if (expanded == i) {
                            expanded = -1
                            layouts.clear()
                            arrange()
                            invalidate()
                        }
                    }
                } else if (expanded >= 0) {
                    val previous = expanded
                    animateExpansion(false) {
                        if (expanded == previous) {
                            expanded = i
                            expansionProgress = 0f
                            layouts.clear()
                            animateExpansion(true)
                        }
                    }
                } else {
                    expanded = i
                    expansionProgress = 0f
                    layouts.clear()
                    animateExpansion(true)
                }
            }
            inActions -> onAction(i, ((x - ink.dp(CARD_MARGIN_DP + CARD_PADDING_DP)) / actionWidth()).toInt())
            showingPhrases -> actions.commitText(shownPhrases()[i].text)
            else -> clipAt(i)?.let { clip ->
                clip.image?.let(actions::commitImage) ?: actions.commitClipboardText(clip.text)
                // 表格应用会连续把多条剪贴板内容送入不同单元格；每次上屏后同步刷新列表，
                // 但保留当前面板、搜索条件与滚动位置，不要求用户重新打开剪贴板。
                refreshClips()
            }
        }
    }

    /** 在输入法窗口内部显示电话号码操作卡片；不切换 Activity，因此剪贴板页始终保留。 */
    fun showPhoneActions(numbers: List<String>) {
        val validNumbers = numbers.distinct().filter { ScanContent.extractPhones(it).singleOrNull() == it }
        if (validNumbers.isEmpty()) return
        if (validNumbers.size == 1) showPhoneActionChoices(validNumbers.single())
        else showPhoneNumberPicker(validNumbers)
    }

    private fun showPhoneNumberPicker(numbers: List<String>) {
        showPhonePopup(
            "选择电话号码",
            "检测到 ${numbers.size} 个号码，请先选择一个",
            numbers.take(20).map { number ->
                PhonePopupAction(number, primary = false) { showPhoneActionChoices(number) }
            } + PhonePopupAction("取消", primary = false) { phoneActionPopup?.dismiss() },
        )
    }

    private fun showPhoneActionChoices(number: String) {
        showPhonePopup(
            "电话号码",
            number,
            listOf(
                PhonePopupAction("粘贴号码", primary = true) {
                    phoneActionPopup?.dismiss()
                    actions.commitText(number)
                },
                PhonePopupAction("拨打电话", primary = false) {
                    phoneActionPopup?.dismiss()
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }.onFailure { actions.toast("无法打开拨号应用") }
                },
                PhonePopupAction("发送短信", primary = false) {
                    phoneActionPopup?.dismiss()
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }.onFailure { actions.toast("无法打开短信应用") }
                },
                PhonePopupAction("取消", primary = false) { phoneActionPopup?.dismiss() },
            ),
        )
    }

    private data class PhonePopupAction(
        val label: String,
        val primary: Boolean,
        val onClick: () -> Unit,
    )

    private fun showPhonePopup(
        heading: String,
        detail: String,
        options: List<PhonePopupAction>,
    ) {
        phoneActionPopup?.dismiss()
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(14), dp(14), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(palette.surface)
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1).coerceAtLeast(1), palette.faint)
            }
            elevation = dp(18).toFloat()
            isClickable = true
        }
        card.addView(TextView(context).apply {
            text = heading
            textSize = 16f
            setTextColor(palette.text)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(6))
        }, LinearLayout.LayoutParams(-1, -2))
        card.addView(TextView(context).apply {
            text = detail
            textSize = 12.5f
            setTextColor(palette.gloss)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10))
        }, LinearLayout.LayoutParams(-1, -2))
        options.forEach { option ->
            card.addView(TextView(context).apply {
                text = option.label
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                minHeight = dp(40)
                setTextColor(if (option.primary) palette.onBrand else palette.text)
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    setColor(if (option.primary) palette.brand else palette.functionalKey)
                    setStroke(dp(1).coerceAtLeast(1), if (option.primary) palette.brand else palette.faint)
                }
                setOnClickListener { option.onClick() }
            }, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(6)
            })
        }
        val popupWidth = minOf(dp(300), (resources.displayMetrics.widthPixels - dp(48)).coerceAtLeast(dp(220)))
        val popup = PopupWindow(card, popupWidth, WindowManager.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(18).toFloat()
        }
        phoneActionPopup = popup
        popup.setOnDismissListener {
            if (phoneActionPopup === popup) phoneActionPopup = null
        }
        popup.showAtLocation(this, Gravity.CENTER, 0, 0)
    }

    private fun showTranslateLanguagePicker(text: String) {
        val choices = SettingChoices.learningLanguages
        fun selectTarget(language: String?) {
            phoneActionPopup?.dismiss()
            actions.translateClipboardText(text, language)
        }
        val options = listOf(PhonePopupAction("自动识别（默认学习语言）", true) {
            selectTarget(null)
        }) + choices.filter { it.label != "不显示译文" }.map { choice ->
            PhonePopupAction(choice.label, false) { selectTarget(choice.key) }
        } + PhonePopupAction("取消", false) { phoneActionPopup?.dismiss() }
        showPhonePopup("选择翻译目标语言", "源语言由翻译引擎自动识别", options)
    }

    private fun onAction(i: Int, action: Int) {
        val labels = actionLabels()
        val label = labels.getOrNull(action)?.second ?: return
        if (showingPhrases) {
            val phrase = shownPhrases()[i]
            when (label) {
                "编辑" -> actions.editPhrase(phrase, phrase.group)
                "移至首位" -> reloadPhrases(ClipboardStore.phraseToTop(context, phrase.index))
                "删除" -> reloadPhrases(ClipboardStore.removePhrase(context, phrase.index))
            }
            return
        }
        when (label) {
            "翻译" -> {
                val text = clipAt(i)?.text.orEmpty().trim()
                if (text.isBlank()) actions.toast("这条剪贴板记录没有可翻译的文字") else actions.translateClipboardText(text)
            }
            "加入 WiFi" -> {
                val wifi = ScanContent.parseWifi(clipAt(i)?.text.orEmpty()) ?: return
                context.startActivity(Intent(context, WifiJoinActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(WifiJoinActivity.EXTRA_SSID, wifi.ssid)
                    putExtra(WifiJoinActivity.EXTRA_PASSWORD, wifi.password)
                    putExtra(WifiJoinActivity.EXTRA_SECURITY, wifi.security)
                    putExtra(WifiJoinActivity.EXTRA_HIDDEN, wifi.hidden)
                })
            }
            "访问网址" -> {
                val url = ScanContent.webUrl(clipAt(i)?.text.orEmpty()) ?: return
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "电话号码", "选择号码" -> showPhoneActions(ScanContent.extractPhones(clipAt(i)?.text.orEmpty()))
            "复制" -> copyClipToSystemClipboard(i)
            "编辑" -> clipAt(i)?.let { actions.editClip(clipSourceIndex(i), it.text) }
            "常用语" -> {
                val clipText = clipAt(i)?.text.orEmpty()
                if (clipText.isBlank()) {
                    actions.toast("这条剪贴板记录没有可添加的文字")
                    return
                }
                val group = visiblePhraseGroups.getOrNull(groups.selected) ?: PhraseRules.defaultGroup
                val updated = ClipboardStore.addPhrase(context, clipText, group, "")
                if (updated.operationSucceeded) {
                    lastGroup = group
                    reloadPhrases(updated)
                    actions.toast("已加入常用语「$group」")
                } else {
                    // 不把未持久化的内存结果显示成已保存的常用语。
                    actions.toast("常用语保存失败：${updated.operationError ?: "底层存储拒绝写入"}")
                    invalidate()
                }
            }
            "拆词" -> actions.openPieces(clipAt(i)?.text.orEmpty())
            "二维码" -> {
                qrPreview = clipAt(i)?.text.orEmpty()
                invalidate()
            }
            "删除" -> deleteClipAt(i)
        }
    }

    /** 将当前剪贴板条目复制回系统剪贴板；图片使用可授权读取的内容 URI。 */
    private fun copyClipToSystemClipboard(index: Int) {
        val item = clipAt(index) ?: return
        runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val data = if (!item.image.isNullOrBlank()) {
                val uri = ClipboardImageProvider.uriOf(item.image!!)
                android.content.ClipData.newUri(context.contentResolver, "青简剪贴板图片", uri)
            } else {
                if (item.text.isBlank()) error("这条记录没有可复制的内容")
                android.content.ClipData.newPlainText("青简剪贴板", item.text)
            }
            clipboard.setPrimaryClip(data)
            actions.toast("已复制")
        }.onFailure {
            actions.toast("复制失败：" + (it.message ?: "无法写入系统剪贴板"))
        }
    }

    /** 把快照应用到当前面板；Rust 读取与 JSON 解析均已在后台完成。 */
    private fun applyClipSnapshot(latest: List<ClipItem>, force: Boolean = false) {
        val sameContent = latest.size == clips.size && latest.indices.all { index ->
            val fresh = latest[index]
            val current = clips[index]
            fresh.text == current.text &&
                fresh.image == current.image &&
                fresh.copiedAtSeconds == current.copiedAtSeconds
        }
        val sameSources = sameContent && latest.indices.all { index ->
            val fresh = latest[index]
            val current = clips[index]
            fresh.sourcePackage == current.sourcePackage &&
                fresh.sourceLabel == current.sourceLabel &&
                fresh.sourceConfidence == current.sourceConfidence &&
                fresh.sourceSite == current.sourceSite
        }
        if (sameSources && !force) return
        // 仅来源元数据变化：不重排、不清布局缓存，避免打开后异步补来源时整页卡顿。
        if (sameContent && !force) {
            clips = latest
            prefetchSourceIcons(latest)
            invalidate()
            return
        }
        clearAccessibilityElementFocusForContentReplacement()
        val expandedItem = clips.getOrNull(expanded)
        clips = latest
        expanded = expandedItem?.let(latest::indexOf) ?: -1
        if (expanded < 0) {
            expansionAnimator?.cancel()
            expansionAnimator = null
            expansionProgress = 0f
        }
        prefetchSourceIcons(latest)
        // rebuildClipSearchIndex 已重建可见索引、日期分组、布局缓存并触发 arrange；
        // 不在这里重复做一遍整页排版，减少首次打开和刷新时的主线程工作。
        rebuildClipSearchIndex()
        invalidate()
        notifyAccessibilityContentChanged()
    }

    /** 系统剪贴板变化或连续粘贴后异步刷新；读取不会阻塞面板打开和输入线程。 */
    fun refreshClips() {
        if (showingPhrases) return
        val generation = ++clipLoadGeneration
        pendingClipLoad?.cancel(true)
        pendingClipLoad = CLIPBOARD_LOAD_EXECUTOR.submit {
            val latest = runCatching { ClipboardStore.list(context, actions.clipboardLimit) }.getOrDefault(emptyList())
            post {
                if (generation != clipLoadGeneration || !isAttachedToWindow) return@post
                clipLoading = false
                applyClipSnapshot(latest)
            }
        }
    }

    private fun reloadPhrases(page: PhrasePage) {
        val replacingVisiblePhraseRows = showingPhrases
        if (replacingVisiblePhraseRows) clearAccessibilityElementFocusForContentReplacement()
        this.page = page
        groups.labels = visiblePhraseGroups
        groups.selected = visiblePhraseGroups.indexOf(lastGroup).coerceAtLeast(0)
        actions.phrasesChanged()
        // 从剪贴板条目添加常用语时仍留在剪贴板页，不能把当前浏览位置重置到顶部。
        collapse(resetScroll = showingPhrases)
        if (replacingVisiblePhraseRows) notifyAccessibilityContentChanged()
    }

    companion object {
        private val CLIPBOARD_LOAD_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "qingjian-clipboard-load").apply { isDaemon = true }
        }
        private val CLIPBOARD_SEARCH_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "qingjian-clipboard-search").apply { isDaemon = true }
        }
        private val CLIPBOARD_INDEX_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "qingjian-clipboard-index").apply { isDaemon = true }
        }
        private val IMAGE_DECODER = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "qingjian-clipboard-image").apply { isDaemon = true }
        }
        private const val AUTO_MEMORY_GROUP = "自动记忆"
        private const val SEARCH_STATE_PREFS = "clipboard_search_state"
        private const val SEARCH_EDITOR_ACTIVE = "search_editor_active"
        private const val SEARCH_BAR_DP = 42f
        private const val GROUP_BAR_DP = 48f
        private const val FLOATING_BOTTOM_SAFE_DP = 82f
        private const val CARD_MARGIN_DP = 10f
        private const val CARD_PADDING_DP = 10f
        private const val CARD_GAP_DP = 8f
        private const val CHEVRON_DP = 32f
        private const val ACTIONS_DP = 40f
        private const val IMAGE_DP = 96f
        private const val TIME_LINE_DP = 18f
        private const val DATE_HEADER_HEIGHT_DP = 30f
        private const val CODE_LINE_DP = 24f
        private const val PREVIEW_BAR_DP = 60f
        private const val SWIPE_DELETE_DP = 64f
        private const val SWIPE_DIRECTION_RATIO = 1.25f
        private const val CATEGORY_STAGGER_MS = 86L
        private const val CATEGORY_ITEM_REVEAL_MS = 250L
        private const val DELETE_REPEAT_INTERVAL_MS = 55L
        private val PREVIEW_BUTTONS = listOf("关闭", "发送")

        private var activeInstance: WeakReference<ClipboardPanel>? = null

        fun isSearchEditorActive(context: Context): Boolean =
            activeInstance?.get()?.searchEditing == true ||
                context.getSharedPreferences(SEARCH_STATE_PREFS, Context.MODE_PRIVATE)
                    .getBoolean(SEARCH_EDITOR_ACTIVE, false)

        fun handleSearchKey(key: Key): Boolean = activeInstance?.get()?.applySearchKey(key) == true

        fun clearSearchQuery(): Boolean {
            val panel = activeInstance?.get() ?: return false
            if (!panel.searchEditing) return false
            panel.updateSearchQuery("")
            return true
        }

        /** 常用语停在哪一组：关了面板再开还在这组；加完常用语跳到它所在的组。 */
        var lastGroup = PhraseRules.defaultGroup

        /** 剪贴板在同一编辑场景重建面板时恢复滚动位置。 */
        private var lastClipScrollOffset = 0f
    }
}
