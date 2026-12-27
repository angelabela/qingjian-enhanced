package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Canvas
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.os.SystemClock
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.util.LruCache
import app.qingjian.inputmethod.clipboard.ClipboardImageProvider
import app.qingjian.inputmethod.core.store.Catalog
import app.qingjian.inputmethod.core.store.CatalogSection
import app.qingjian.inputmethod.candidates.NotoEmojiAnimations
import app.qingjian.inputmethod.keyboard.Haptics
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.keyboard.paint.KeyIcons
import app.qingjian.inputmethod.panel.base.PanelIcons.Icon
import app.qingjian.inputmethod.panel.base.PanelView
import app.qingjian.inputmethod.panel.base.Tabs
import app.qingjian.inputmethod.popup.ChoicePopup
import app.qingjian.inputmethod.theme.Palette
import app.qingjian.inputmethod.panel.animation.AnimationDecodeOptions
import app.qingjian.inputmethod.panel.animation.AnimationDecoderRegistry
import app.qingjian.inputmethod.panel.animation.AnimationFrame
import app.qingjian.inputmethod.panel.animation.AnimationFrameSequence
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 符号与表情面板，内容是 Core 的面板目录（[Catalog]），点一格上屏。
 * - 符号：不要表头，细线分格，偶数列（成对的括号引号在目录里从偶数位起，不会被拆到两行）；右边一列 返回 / 删除 / 锁定，
 *   没锁上屏一个就回键盘；底下横排分类。[leftThumb]（左手布局）时分类竖排在左边一列、左下角是返回，右边一列只剩删除 / 锁定。
 * - 表情：表头是 Emoji / 颜文字 两大类，底下横排小类，右下角删除；上屏后留在面板里接着选。
 */
@SuppressLint("ViewConstructor")
class CatalogPanel(
    context: Context,
    palette: Palette,
    actions: PanelActions,
    headerHeight: Float,
    kind: PanelKind,
    leftThumb: Boolean,
    private val initialNetworkQuery: String? = null,
    private val initialNetworkTab: Boolean = false,
) : PanelView(context, palette, actions, headerHeight) {
    private val symbols = kind == PanelKind.SYMBOLS

    /** 分类竖排在左边一列（左手布局的符号面板）。 */
    private val leftColumn = symbols && leftThumb

    private val emojiWorkspace = kind == PanelKind.EMOJI
    override val hasHeader get() = !symbols && !emojiWorkspace

    private val groupName = if (symbols) Catalog.SYMBOLS else Catalog.EMOJI

    // 「常用」按用户用过的排，每次打开面板取一次；开着时不重排，格子不会在手指底下挪
    private val all: List<CatalogSection> = Catalog.group(groupName).map { section ->
        if (section.name != Catalog.COMMON) return@map section
        CatalogSection(section.group, section.name, Catalog.common(context, groupName) ?: section.items)
    }

    private val grid = RectF()
    /** 网络搜索结果直接嵌入当前 Emoji 网格，不再切换到独立结果页。 */
    private var networkResultsPanel: NetworkEmojiPanel? = null
    private var networkGestureActive = false
    private val bottom = RectF()
    /** Emoji 分类悬浮条独立于底部操作键区，避开宿主面板的底边裁剪。 */
    private val emojiFloatingTabs = RectF()
    /** 分类条右侧独立删除键；缩短标签视口，避免与分类文字争抢空间。 */
    private val emojiDeleteKey = RectF()
    private val side = RectF()

    /** 左手布局：左边一列的分类与左下角的返回。 */
    private val categoryColumn = RectF()
    private val back = RectF()
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val popup = ChoicePopup(this, palette, titleSp = 26f)
    private var choices: List<String> = emptyList()
    private var pressed: String? = null
    private val pressedCell = RectF()
    private val scratch = RectF()
    private val bubble = RectF()
    private var downX = 0f
    private var downY = 0f
    private var categorySwipeEligible = false
    private var categorySwipeConsumed = false
    private var categoryBarTracking = false
    private var categoryBarMoved = false
    private var categoryBarLastX = 0f
    private var categoryAnimator: ValueAnimator? = null
    private var categoryFadeAnimator: ValueAnimator? = null
    private var animatedContentCategory = -1
    private var categoryContentAlpha = 1f
    private var categoryIndicatorX = Float.NaN
    private var holdRawX = 0f
    private var tracking = false
    private var animatedHoldItem: String? = null
    private val location = IntArray(2)

    private val gridScroll = scrollable(false) { x, y ->
        // 网络表情分类时滚动交给 NetworkEmojiPanel，Catalog 不再抢手势
        section?.name != NETWORK_EMOJI_CATEGORY && grid.contains(x, y)
    }

    private val top = Tabs(ink, scrollable(true) { _, _ -> false }, Tabs.Style.UNDERLINE).apply {
        labels = emptyList()
        selected = 0
    }

    private val emojiAnimationsDelegate = lazy { NotoEmojiAnimations(context, this) }
    private val emojiAnimations by emojiAnimationsDelegate

    private val customAnimationDirectory = ClipboardImageProvider.customAnimationDir(context)
    private val customAnimationThumbCache = object : LruCache<String, Bitmap>(4 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            if (newValue !== oldValue) oldValue.takeUnless { it.isRecycled }?.recycle()
        }
    }
    private val customAnimationSequenceCache = object : LruCache<String, AnimationFrameSequence>(24 * 1024) {
        override fun sizeOf(key: String, value: AnimationFrameSequence): Int =
            (value.frames.sumOf { it.bitmap.byteCount.toLong() } / 1024L).toInt().coerceAtLeast(1)
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: AnimationFrameSequence, newValue: AnimationFrameSequence?) {
            if (newValue !== oldValue) oldValue.frames.forEach { it.bitmap.takeUnless { bitmap -> bitmap.isRecycled }?.recycle() }
        }
    }
    private val customAnimationThumbLoads = ConcurrentHashMap.newKeySet<String>()
    private val customAnimationNativeLoads = ConcurrentHashMap.newKeySet<String>()
    private val customAnimationNativeErrors = ConcurrentHashMap.newKeySet<String>()
    private val customAnimationNativeCache = object : LruCache<String, Drawable>(32) {
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Drawable, newValue: Drawable?) {
            if (newValue !== oldValue) (oldValue as? AnimatedImageDrawable)?.stop()
        }
    }
    private val customAnimationThumbErrors = ConcurrentHashMap<String, String>()
    private val customAnimationStartTimes = ConcurrentHashMap<String, Long>()
    private var deleteAnimationPath: String? = null
    private var customAnimationInfoText: String? = null
    private val customAnimationInfoBounds = RectF()
    private val customAnimationInfoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = ink.dp(12f) }
    private val customAnimationThumbPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    // Emoji 分类条使用可见的独立绘制路径；保留 Tabs 的命中/无障碍布局和同一滚动状态。
    private val emojiCategoryScroll = scrollable(true) { x, y -> emojiFloatingTabs.contains(x, y) }

    private val categories = if (leftColumn) {
        Tabs(ink, scrollable(false) { x, y -> categoryColumn.contains(x, y) }, Tabs.Style.COLUMN)
    } else {
        Tabs(ink, emojiCategoryScroll, Tabs.Style.PILL)
    }.apply {
        labels = sections().map { it.name }
        val savedEmojiIndex = emojiSectionName?.let { name -> sections().indexOfFirst { it.name == name } } ?: -1
        selected = (if (symbols) symbolSection else savedEmojiIndex.takeIf { it >= 0 } ?: emojiSection)
            .coerceIn(0, (labels.size - 1).coerceAtLeast(0))
        if (emojiWorkspace && initialNetworkTab) {
            selected = labels.indexOf(NETWORK_EMOJI_CATEGORY).takeIf { it >= 0 } ?: selected
        }
    }

    init {
        if (emojiWorkspace && initialNetworkTab) {
            emojiSection = categories.selected
            emojiSectionName = NETWORK_EMOJI_CATEGORY
            ensureNetworkResultsPanel(initialNetworkQuery)
        }
    }

    private fun ensureNetworkResultsPanel(query: String? = null): NetworkEmojiPanel {
        val current = networkResultsPanel
        if (current != null) {
            if (query != null) current.setSearchQuery(query)
            return current
        }
        return NetworkEmojiPanel(
            context, palette, actions, 0f,
            initialQuery = query,
            embedded = true,
            onEmbeddedContentChanged = { postInvalidateOnAnimation() },
        ).also { networkResultsPanel = it }
    }

    /** 候选栏网络表情入口也复用当前 Emoji 面板，只切到网络分类并刷新结果。 */
    fun openNetworkEmoji(query: String? = null) {
        if (!emojiWorkspace) return
        val index = categories.labels.indexOf(NETWORK_EMOJI_CATEGORY)
        if (index < 0) return
        moveEmojiCategoryIndicator(index)
        emojiSection = index
        emojiSectionName = NETWORK_EMOJI_CATEGORY
        animatedContentCategory = -1
        categoryContentAlpha = 1f
        categoryFadeAnimator?.cancel()
        val current = networkResultsPanel
        if (current == null) ensureNetworkResultsPanel(query)
        else if (query != null) current.setSearchQuery(query) else current.search()
        invalidate()
    }

    /** 自定义表情固定排在第二位，网络表情紧随其后；其他内置分类顺序保持不变。 */
    private fun sections(): List<CatalogSection> {
        if (!emojiWorkspace) return all
        val custom = CatalogSection(Catalog.EMOJI, CUSTOM_EMOJI_CATEGORY, emptyList())
        val network = CatalogSection(Catalog.EMOJI, NETWORK_EMOJI_CATEGORY, emptyList())
        return all.toMutableList().apply {
            add(1.coerceAtMost(size), custom)
            add(2.coerceAtMost(size), network)
        }
    }

    private val section get() = sections().getOrNull(
        if (emojiWorkspace && animatedContentCategory >= 0) animatedContentCategory else categories.selected
    )

    private fun bottomTabsContain(x: Float, y: Float) = emojiFloatingTabs.contains(x, y)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val bottomHeight = ink.dp(if (emojiWorkspace) EMOJI_BOTTOM_DP else BOTTOM_DP)
        bottom.set(0f, h - bottomHeight, w.toFloat(), h.toFloat())
        if (leftColumn) {
            // 没有底排：左列分类 + 左下返回，中间网格，右列删除 / 锁定，都占满整高
            val sideWidth = w / SIDE_FRACTION
            bottom.set(0f, h.toFloat(), w.toFloat(), h.toFloat())
            categoryColumn.set(0f, 0f, sideWidth, h - bottomHeight)
            back.set(0f, h - bottomHeight, sideWidth, h.toFloat())
            side.set(w - sideWidth, 0f, w.toFloat(), h - bottomHeight)
            grid.set(sideWidth, 0f, side.left, h - bottomHeight)
            categories.setBounds(categoryColumn.left, categoryColumn.top, categoryColumn.right, categoryColumn.bottom)
        } else if (symbols) {
            side.set(w - w / SIDE_FRACTION, 0f, w.toFloat(), h - bottomHeight)
            grid.set(0f, 0f, side.left, h - bottomHeight)
        } else {
            // Emoji 分类条浮在底部操作区上方，独立占一行；网格不再延伸到标签后面。
            val tabHeight = ink.dp(40f)
            // 分类条整体上移，避开屏幕底部系统手势区域。
            val tabGap = ink.dp(18f)
            emojiFloatingTabs.set(
                ink.dp(6f),
                bottom.top - tabHeight - tabGap,
                w - ink.dp(56f),
                bottom.top - tabGap,
            )
            emojiDeleteKey.set(
                w - ink.dp(50f),
                bottom.top - tabHeight - tabGap,
                w - ink.dp(6f),
                bottom.top - tabGap,
            )
            grid.set(0f, 0f, w.toFloat(), emojiFloatingTabs.top - ink.dp(4f))
            categories.setBounds(
                emojiFloatingTabs.left, emojiFloatingTabs.top,
                emojiFloatingTabs.right, emojiFloatingTabs.bottom,
            )
        }
        gridScroll.reset()
    }

    /** 一行几格：emoji 八格；符号一字一格六格（网格窄了四格），宽的（颜文字、单位）四格或两格，总是偶数。 */
    private fun columns(): Int {
        val section = section ?: return 1
        if (emojiWorkspace && section.name == CUSTOM_EMOJI_CATEGORY) return 4
        if (!symbols) return if (section.name == Catalog.KAOMOJI) 3 else 8
        val widest = section.items.maxOfOrNull { item -> item.sumOf { if (it.code < 0x80) 6 else 10 } } ?: 10
        return when {
            widest <= 20 -> if (grid.width() / 6 >= ink.dp(MIN_CELL_DP)) 6 else 4
            widest <= 50 -> 4
            else -> 2
        }
    }

    private fun rowHeight(columns: Int) = when {
        emojiWorkspace && section?.name == CUSTOM_EMOJI_CATEGORY -> ink.dp(82f)
        columns == 8 -> grid.width() / 8
        else -> ink.dp(52f)
    }

    override fun accessibilityElements(): List<AccessibilityElement> {
        if (grid.isEmpty) return emptyList()
        val elements = mutableListOf<AccessibilityElement>()
        if (symbols) {
            top.labels.indices.forEach { index ->
                top.accessibilityBounds(index)?.let { bounds ->
                    elements += AccessibilityElement(
                        top.labels[index] + if (index == top.selected) "，当前页面" else "",
                        bounds, selected = index == top.selected, virtualId = 3000 + index,
                    )
                }
            }
        }
        categories.labels.indices.forEach { index ->
            categories.accessibilityBounds(index)?.let { bounds ->
                elements += AccessibilityElement(
                    "分类，${categories.labels[index]}" + if (index == categories.selected) "，已选中" else "",
                    bounds,
                    selected = index == categories.selected,
                    virtualId = 1000 + index,
                )
            }
        }
        if (symbols) {
            val slotHeight = side.height() / sideSlots()
            if (!leftColumn) {
                elements += AccessibilityElement("返回键盘", RectF(side.left, side.top, side.right, side.top + slotHeight), virtualId = 2000)
            } else {
                elements += AccessibilityElement("返回键盘", RectF(back), virtualId = 2000)
            }
            val firstAction = if (leftColumn) 0 else 1
            elements += AccessibilityElement(
                "删除上一个字符",
                RectF(side.left, side.top + slotHeight * firstAction, side.right, side.top + slotHeight * (firstAction + 1)),
                virtualId = 2001,
            )
            elements += AccessibilityElement(
                if (locked) "解除符号面板锁定" else "锁定符号面板",
                RectF(side.left, side.top + slotHeight * (firstAction + 1), side.right, side.bottom),
                selected = locked,
                checked = locked,
                virtualId = 2002,
            )
        } else {
            val keyLeft = bottom.right - ink.dp(BOTTOM_KEY_DP)
            elements += AccessibilityElement(
                "删除上一个字符",
                RectF(keyLeft, bottom.top, bottom.right, bottom.bottom),
                virtualId = 2001,
            )
            if (emojiWorkspace) elements += AccessibilityElement(
                "删除上一个字符", RectF(emojiDeleteKey), virtualId = 2003,
            )
        }
        val customAnimationCategory = emojiWorkspace && section?.name == CUSTOM_EMOJI_CATEGORY
        val items = section?.items.orEmpty()
        val customFiles = if (customAnimationCategory) customAnimationFiles() else emptyList()
        val itemCount = if (customAnimationCategory) 1 + customFiles.size else items.size
        val columnCount = columns()
        val cellWidth = grid.width() / columnCount
        val rowHeight = rowHeight(columnCount)
        if (cellWidth > 0f && rowHeight > 0f) {
            val firstRow = (gridScroll.offset / rowHeight).toInt().coerceAtLeast(0)
            val lastRow = ((gridScroll.offset + grid.height()) / rowHeight).toInt().coerceAtMost(
                (itemCount + columnCount - 1) / columnCount - 1
            )
            for (row in firstRow..lastRow) {
                val y = grid.top + row * rowHeight - gridScroll.offset
                for (column in 0 until columnCount) {
                    val index = row * columnCount + column
                    if (index >= itemCount) break
                    val left = grid.left + column * cellWidth
                    val label = if (customAnimationCategory) {
                        if (index == 0) {
                            "添加自定义表情动画"
                        } else {
                            val file = customFiles.getOrNull(index - 1) ?: continue
                            "发送自定义动画 ${file.name}"
                        }
                    } else items.getOrNull(index) ?: break
                    val cellBounds = RectF(left, y, left + cellWidth, y + rowHeight)
                    elements += AccessibilityElement(label, cellBounds,
                        virtualId = 10000 + categories.selected * 10000 + index)
                    if (customAnimationCategory && index > 0) {
                        val file = customFiles.getOrNull(index - 1)
                        if (file != null && deleteAnimationPath == file.absolutePath) elements += AccessibilityElement(
                            "删除自定义动画 ${file.name}",
                            customAnimationDeleteRect(RectF(cellBounds).apply { inset(ink.dp(6f), ink.dp(6f)) }),
                            virtualId = 20000 + categories.selected * 10000 + index,
                        )
                    }
                }
            }
        }
        accessibilityScrollElement("分类内容网格，可滚动", RectF(grid), gridScroll)?.let(elements::add)
        if (categories.accessibilityScrollable) {
            elements += AccessibilityElement(
                categories.accessibilityScrollLabel,
                RectF(categories.bounds),
                virtualId = 1000001,
                onScroll = categories::accessibilityScroll,
            )
        }
        return elements.mapNotNull { element ->
            if ((element.virtualId ?: -1) >= 10000 && element.virtualId != 1000001) {
                val visible = RectF(element.bounds)
                if (!visible.intersect(grid)) null else element.copy(bounds = visible)
            } else element
        }
    }

    override fun onDraw(canvas: Canvas) {
        drawGrid(canvas)
        if (symbols) drawSide(canvas)
        drawBottom(canvas)
        if (emojiWorkspace) {
            drawEmojiFloatingCategories(canvas)
            drawEmojiDeleteKey(canvas)
        }
        drawPressed(canvas)
        drawCustomAnimationInfoOverlay(canvas)
    }

    private fun drawCustomAnimationInfoOverlay(canvas: Canvas) {
        val info = customAnimationInfoText ?: return
        val lines = info.lines().filter { it.isNotBlank() }
        val cardWidth = minOf(width - ink.dp(28f), ink.dp(340f)).coerceAtLeast(ink.dp(180f))
        val cardHeight = ink.dp((lines.size.coerceAtMost(5) * 19f + 36f).coerceAtLeast(104f))
        customAnimationInfoBounds.set(
            (width - cardWidth) / 2f, (height - cardHeight) / 2f,
            (width + cardWidth) / 2f, (height + cardHeight) / 2f,
        )
        ink.round(canvas, customAnimationInfoBounds, 16f, palette.surface)
        ink.fill.color = palette.text
        customAnimationInfoPaint.color = palette.text
        val left = customAnimationInfoBounds.left + ink.dp(14f)
        var baseline = customAnimationInfoBounds.top + ink.dp(24f)
        lines.take(5).forEachIndexed { index, line ->
            customAnimationInfoPaint.textSize = ink.dp(if (index == 0) 13f else 11.5f)
            customAnimationInfoPaint.typeface = if (index == 0) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            val maxWidth = customAnimationInfoBounds.width() - ink.dp(28f)
            canvas.save()
            canvas.clipRect(left, baseline - ink.dp(15f), customAnimationInfoBounds.right - ink.dp(12f), baseline + ink.dp(4f))
            canvas.drawText(ellipsizeInfoLine(line, maxWidth, customAnimationInfoPaint), left, baseline, customAnimationInfoPaint)
            canvas.restore()
            baseline += ink.dp(18f)
        }
        customAnimationInfoPaint.textSize = ink.dp(10f)
        customAnimationInfoPaint.typeface = android.graphics.Typeface.DEFAULT
        customAnimationInfoPaint.color = palette.faint
        canvas.drawText("点击任意位置关闭", left, customAnimationInfoBounds.bottom - ink.dp(10f), customAnimationInfoPaint)
    }

    private fun drawGrid(canvas: Canvas) {
        if (emojiWorkspace && section?.name == NETWORK_EMOJI_CATEGORY) {
            if (grid.isEmpty) return
            val network = ensureNetworkResultsPanel()
            val childWidth = grid.width().toInt().coerceAtLeast(1)
            val childHeight = grid.height().toInt().coerceAtLeast(1)
            if (network.width != childWidth || network.height != childHeight) {
                network.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(childWidth, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(childHeight, android.view.View.MeasureSpec.EXACTLY),
                )
                network.layout(0, 0, childWidth, childHeight)
            }
            canvas.save()
            canvas.clipRect(grid)
            canvas.translate(grid.left, grid.top)
            network.draw(canvas)
            canvas.restore()
            return
        }
        val customAnimationCategory = emojiWorkspace && section?.name == CUSTOM_EMOJI_CATEGORY
        val items = section?.items.orEmpty()
        val customFiles = if (customAnimationCategory) customAnimationFiles() else emptyList()
        val itemCount = if (customAnimationCategory) 1 + customFiles.size else items.size
        val columns = columns()
        val cellWidth = grid.width() / columns
        val rowHeight = rowHeight(columns)
        val rows = (itemCount + columns - 1) / columns
        gridScroll.max = rows * rowHeight - grid.height()
        val textSize = when {
            columns == 8 -> 27f
            columns >= 5 -> 22f
            else -> 16f
        }
        canvas.saveLayerAlpha(grid, (categoryContentAlpha * 255f).toInt().coerceIn(0, 255))
        canvas.clipRect(grid)
        val first = (gridScroll.offset / rowHeight).toInt()
        val last = ((gridScroll.offset + grid.height()) / rowHeight).toInt()
        for (row in first..minOf(last, rows - 1)) {
            val y = grid.top + row * rowHeight - gridScroll.offset
            for (column in 0 until columns) {
                val index = row * columns + column
                if (index >= itemCount) break
                if (customAnimationCategory) {
                    val left = grid.left + cellWidth * column
                    val inset = ink.dp(6f)
                    val cell = RectF(left + inset, y + inset, left + cellWidth - inset, y + rowHeight - inset)
                    if (index == 0) {
                        ink.text(canvas, "+", 34f, palette.brand, cell.centerX(), cell.centerY() - ink.dp(5f))
                        ink.text(canvas, "添加", 11f, palette.text, cell.centerX(), cell.bottom - ink.dp(8f))
                    } else {
                        drawCustomAnimationCell(canvas, customFiles[index - 1], cell)
                    }
                    continue
                }
                val item = items.getOrNull(index) ?: break
                val cx = grid.left + cellWidth * (column + 0.5f)
                ink.text(canvas, item, textSize, palette.text, cx, y + rowHeight / 2,
                    maxWidth = cellWidth - ink.dp(8f))
            }
            if (symbols) ink.line(canvas, grid.left, y + rowHeight, grid.right, y + rowHeight, palette.faint)
        }
        if (symbols) {
            for (column in 1 until columns) {
                val x = grid.left + cellWidth * column
                ink.line(canvas, x, grid.top, x, grid.bottom, palette.faint)
            }
        }
        canvas.restore()
    }

    private fun drawSide(canvas: Canvas) {
        // 动态背景开启时右侧操作栏只保留轻薄遮罩，视频/光效可完整透出。
        ink.fill.color = if (animatedBackgroundEnabled) 0x66000000 else palette.functionalKey
        canvas.drawRect(side, ink.fill)
        val cx = side.centerX()
        val slots = sideSlots()
        val slot = side.height() / slots
        // 左手布局的返回在左下角，右列不再放
        val first = if (leftColumn) 0 else 1
        if (!leftColumn) ink.text(canvas, "返回", 16f, palette.text, cx, side.top + slot * 0.5f)
        keyPaint.color = palette.text
        KeyIcons.draw(canvas, Key.Backspace, cx, side.top + slot * (first + 0.5f), ink.dp(24f), keyPaint)
        ink.icon(
            canvas, if (locked) Icon.LOCK else Icon.UNLOCK, cx, side.top + slot * (first + 1.5f), 24f,
            if (locked) palette.brand else palette.text,
        )
        for (i in 1 until slots) ink.line(canvas, side.left, side.top + slot * i, side.right, side.top + slot * i, palette.faint)
    }

    /** 右列几格：返回 / 删除 / 锁定，左手布局去掉返回。 */
    private fun sideSlots() = if (leftColumn) 2 else 3

    private fun drawLeftColumn(canvas: Canvas) {
        // 左手布局的分类列与返回区同样跟随动态背景开关。
        ink.fill.color = if (animatedBackgroundEnabled) 0x66000000 else palette.functionalKey
        canvas.drawRect(categoryColumn, ink.fill)
        canvas.drawRect(back, ink.fill)
        categories.draw(canvas)
        ink.line(canvas, back.left + ink.dp(12f), back.top, back.right - ink.dp(12f), back.top, palette.faint)
        ink.text(canvas, "返回", 16f, palette.text, back.centerX(), back.centerY())
    }

    /**
     * 分类标签作为独立悬浮卡片绘制在表情网格下沿，和底部删除键区分层。
     * 视口、滚动偏移和 Tabs 命中区域共用 emojiFloatingTabs。
     */
    private fun drawEmojiDeleteKey(canvas: Canvas) {
        if (emojiDeleteKey.isEmpty) return
        ink.round(canvas, emojiDeleteKey, 12f, palette.surface)
        keyPaint.color = palette.text
        KeyIcons.draw(canvas, Key.Backspace, emojiDeleteKey.centerX(), emojiDeleteKey.centerY(), ink.dp(21f), keyPaint)
    }

    private fun drawEmojiFloatingCategories(canvas: Canvas) {
        val labels = categories.labels
        if (labels.isEmpty() || emojiFloatingTabs.isEmpty) return
        val card = RectF(emojiFloatingTabs)
        ink.fill.color = palette.surface
        ink.fill.setShadowLayer(ink.dp(7f), 0f, ink.dp(2f), 0x55000000)
        canvas.drawRoundRect(card, ink.dp(13f), ink.dp(13f), ink.fill)
        ink.fill.clearShadowLayer()
        ink.fill.style = Paint.Style.STROKE
        ink.fill.strokeWidth = ink.dp(0.7f)
        ink.fill.color = palette.faint
        canvas.drawRoundRect(card, ink.dp(13f), ink.dp(13f), ink.fill)
        ink.fill.style = Paint.Style.FILL

        val textSize = 14f
        val padding = ink.dp(13f)
        val edgeInset = ink.dp(10f)
        val widths = labels.map { ink.measure(it, textSize, bold = true) + padding * 2f }
        val availableWidth = (emojiFloatingTabs.width() - edgeInset * 2f).coerceAtLeast(1f)
        emojiCategoryScroll.max = (widths.sum() - availableWidth).coerceAtLeast(0f)
        val roundedClip = Path().apply {
            addRoundRect(card, ink.dp(13f), ink.dp(13f), Path.Direction.CW)
        }
        canvas.save()
        canvas.clipPath(roundedClip)
        val selectedIndex = categories.selected.coerceIn(0, (widths.size - 1).coerceAtLeast(0))
        val selectedContentLeft = edgeInset + widths.take(selectedIndex).sum()
        val selectedScreenLeft = emojiFloatingTabs.left + selectedContentLeft - emojiCategoryScroll.offset
        if (categoryIndicatorX.isNaN()) categoryIndicatorX = selectedScreenLeft
        // 选中胶囊独立绘制并由动画驱动，避免分类文字切换时胶囊瞬间跳变。
        val indicator = RectF(
            categoryIndicatorX + ink.dp(2f), emojiFloatingTabs.centerY() - ink.dp(14f),
            categoryIndicatorX + widths.getOrElse(selectedIndex) { 0f } - ink.dp(2f),
            emojiFloatingTabs.centerY() + ink.dp(14f),
        )
        if (!indicator.isEmpty) ink.round(canvas, indicator, 9f, palette.accent)
        var x = emojiFloatingTabs.left + edgeInset - emojiCategoryScroll.offset
        labels.forEachIndexed { index, label ->
            val itemWidth = widths[index]
            val itemLeft = x
            val itemRight = x + itemWidth
            if (itemRight >= emojiFloatingTabs.left && itemLeft <= emojiFloatingTabs.right) {
                val centerX = (itemLeft + itemRight) / 2f
                val centerY = emojiFloatingTabs.centerY()
                val selected = index == selectedIndex
                ink.text(
                    canvas, label, textSize,
                    if (selected) palette.onBrand else palette.text,
                    centerX, centerY, bold = selected,
                )
            }
            x += itemWidth
        }
        canvas.restore()
    }

    /** 网络分类也必须同步滚动分类条和选中胶囊，不能只改 selected 索引。 */
    private fun moveEmojiCategoryIndicator(index: Int) {
        if (!emojiWorkspace || index !in categories.labels.indices || emojiFloatingTabs.isEmpty) {
            categories.selected = index
            return
        }
        val widths = categories.labels.map { ink.measure(it, 14f, bold = true) + ink.dp(26f) }
        val edgeInset = ink.dp(10f)
        val available = (emojiFloatingTabs.width() - edgeInset * 2f).coerceAtLeast(1f)
        val maximum = (widths.sum() - available).coerceAtLeast(0f)
        emojiCategoryScroll.max = maximum

        val oldIndex = categories.selected.coerceIn(0, (widths.size - 1).coerceAtLeast(0))
        val oldOffset = emojiCategoryScroll.offset
        val targetStart = widths.take(index).sum()
        val targetEnd = targetStart + widths[index]
        val targetOffset = when {
            targetStart < oldOffset -> targetStart
            targetEnd > oldOffset + available -> targetEnd - available
            else -> oldOffset
        }.coerceIn(0f, maximum)
        val fromIndicator = if (categoryIndicatorX.isNaN()) {
            emojiFloatingTabs.left + edgeInset + widths.take(oldIndex).sum() - oldOffset
        } else categoryIndicatorX
        val toIndicator = emojiFloatingTabs.left + edgeInset + targetStart - targetOffset

        categoryAnimator?.cancel()
        categories.selected = index
        if (oldIndex == index && kotlin.math.abs(oldOffset - targetOffset) < 0.5f) {
            categoryIndicatorX = toIndicator
            invalidate()
            return
        }
        val fromOffset = oldOffset
        var lastOffset = fromOffset
        categoryAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                val desiredOffset = fromOffset + (targetOffset - fromOffset) * fraction
                emojiCategoryScroll.drag(desiredOffset - lastOffset)
                lastOffset = desiredOffset
                categoryIndicatorX = fromIndicator + (toIndicator - fromIndicator) * fraction
                invalidate()
            }
            start()
        }
    }

    /** 内容先淡出，再切换数据源，最后淡入；快速连续切换时从当前显示分类平滑接续。 */
    private fun animateEmojiContent(index: Int, currentIndex: Int) {
        if (!emojiWorkspace || index !in categories.labels.indices) return
        categoryFadeAnimator?.cancel()
        categoryFadeAnimator = null
        if (index == currentIndex) {
            // 手指快速反向拖回当前内容分类时，取消尚未完成的淡入淡出，避免结束时跳回旧目标。
            animatedContentCategory = -1
            categoryContentAlpha = 1f
            invalidate()
            return
        }
        animatedContentCategory = currentIndex
        categoryContentAlpha = 1f
        // 先完整淡出，在全透明帧切换内容，再完整淡入，确保分类变化清晰可见。
        categoryFadeAnimator = ValueAnimator.ofFloat(1f, 0f, 0f, 1f).apply {
            duration = 360L
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { animator ->
                val fraction = animator.animatedFraction
                if (fraction >= 0.5f && animatedContentCategory != index) {
                    animatedContentCategory = index
                    gridScroll.reset()
                            }
                categoryContentAlpha = animator.animatedValue as Float
                if (fraction >= 1f) {
                    animatedContentCategory = -1
                    categoryContentAlpha = 1f
                    categoryFadeAnimator = null
                }
                invalidate()
            }
            start()
        }
    }

    /** 切换分类时同时缓动底部胶囊与分类条滚动位置，确保目标标签完整留在可视区。 */
    private fun selectEmojiCategory(index: Int) {
        if (!emojiWorkspace || index !in categories.labels.indices) return
        val networkIndex = categories.labels.indexOf(NETWORK_EMOJI_CATEGORY)
        if (index == networkIndex) {
            moveEmojiCategoryIndicator(index)
            emojiSection = index
            emojiSectionName = NETWORK_EMOJI_CATEGORY
            animatedContentCategory = -1
            categoryContentAlpha = 1f
            categoryFadeAnimator?.cancel()
            val current = networkResultsPanel
            if (current == null) ensureNetworkResultsPanel()
            else current.search()
            invalidate()
            return
        }
        if (index == categories.selected) return
        val labels = categories.labels
        val textSize = 14f
        val padding = ink.dp(13f)
        val edgeInset = ink.dp(10f)
        val widths = labels.map { ink.measure(it, textSize, bold = true) + padding * 2f }
        val available = (emojiFloatingTabs.width() - edgeInset * 2f).coerceAtLeast(1f)
        val maximum = (widths.sum() - available).coerceAtLeast(0f)
        emojiCategoryScroll.max = maximum

        val oldIndex = categories.selected.coerceIn(0, (widths.size - 1).coerceAtLeast(0))
        val oldContentIndex = (animatedContentCategory.takeIf { it >= 0 } ?: oldIndex)
            .coerceIn(0, (widths.size - 1).coerceAtLeast(0))
        val oldOffset = emojiCategoryScroll.offset
        val targetStart = widths.take(index).sum()
        val targetEnd = targetStart + widths[index]
        val targetOffset = when {
            targetStart < oldOffset -> targetStart
            targetEnd > oldOffset + available -> targetEnd - available
            else -> oldOffset
        }.coerceIn(0f, maximum)
        val fromIndicator = emojiFloatingTabs.left + edgeInset + widths.take(oldIndex).sum() - oldOffset
        val toIndicator = emojiFloatingTabs.left + edgeInset + targetStart - targetOffset

        categoryAnimator?.cancel()
        categoryAnimator = null
        animateEmojiContent(index, oldContentIndex)
        categories.selected = index
        emojiSection = index
        emojiSectionName = categories.labels.getOrNull(index)

        val fromOffset = oldOffset
        var lastOffset = fromOffset
        categoryAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260L
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { animator ->
                val fraction = animator.animatedValue as Float
                val desiredOffset = fromOffset + (targetOffset - fromOffset) * fraction
                emojiCategoryScroll.drag(desiredOffset - lastOffset)
                lastOffset = desiredOffset
                categoryIndicatorX = fromIndicator + (toIndicator - fromIndicator) * fraction
                invalidate()
            }
            start()
        }
        invalidate()
    }

    private fun drawBottom(canvas: Canvas) {
        if (leftColumn) return drawLeftColumn(canvas)
        // 底部分类栏不再遮住视频/流光背景。
        ink.fill.color = if (animatedBackgroundEnabled) 0x66000000 else palette.functionalKey
        canvas.drawRect(bottom, ink.fill)
        val keyLeft = bottom.right - ink.dp(BOTTOM_KEY_DP)
        if (symbols) {
            categories.setBounds(bottom.left, bottom.top, keyLeft, bottom.bottom)
            categories.draw(canvas)
            ink.line(canvas, keyLeft, bottom.top + ink.dp(12f), keyLeft, bottom.bottom - ink.dp(12f), palette.faint)
            ink.icon(canvas, Icon.KEYBOARD, (keyLeft + bottom.right) / 2f, bottom.centerY(), 24f, palette.text)
        } else {
            keyPaint.color = palette.text
            KeyIcons.draw(canvas, Key.Backspace, (keyLeft + bottom.right) / 2f, bottom.centerY(), ink.dp(24f), keyPaint)
        }
    }

    override fun onTap(x: Float, y: Float) {
        when {
            emojiWorkspace && emojiDeleteKey.contains(x, y) -> {
                actions.deleteBackward()
                invalidate()
            }
            y > bottom.top && x > bottom.right - ink.dp(BOTTOM_KEY_DP) ->
                if (symbols) actions.closePanel() else actions.deleteBackward()

            emojiWorkspace && emojiFloatingTabs.contains(x, y) ||
                y > bottom.top || categoryColumn.contains(x, y) -> categories.indexAt(x, y)?.let {
                if (emojiWorkspace) {
                    selectEmojiCategory(it)
                } else {
                    categories.selected = it
                    symbolSection = it
                }
                gridScroll.reset()
            }

            back.contains(x, y) -> actions.closePanel()

            symbols && side.contains(x, y) -> {
                val slot = ((y - side.top) / (side.height() / sideSlots())).toInt()
                when (if (leftColumn) slot + 1 else slot) {
                    0 -> actions.closePanel()
                    1 -> actions.deleteBackward()
                    else -> locked = !locked
                }
            }

            grid.contains(x, y) -> tapGrid(x, y)
        }
    }

    /** 落在网格哪一格：条目与它的格子（视图坐标）。 */
    private fun itemAt(x: Float, y: Float, cell: RectF): String? {
        if (!grid.contains(x, y)) return null
        val columns = columns()
        val rowHeight = rowHeight(columns)
        val cellWidth = grid.width() / columns
        val row = ((y - grid.top + gridScroll.offset) / rowHeight).toInt()
        val column = ((x - grid.left) / cellWidth).toInt().coerceIn(0, columns - 1)
        val item = section?.items?.getOrNull(row * columns + column) ?: return null
        val top = grid.top + row * rowHeight - gridScroll.offset
        cell.set(grid.left + cellWidth * column, top, grid.left + cellWidth * (column + 1), top + rowHeight)
        return item
    }

    private fun customAnimationFileAt(x: Float, y: Float): File? {
        if (!grid.contains(x, y) || !emojiWorkspace || section?.name != CUSTOM_EMOJI_CATEGORY) return null
        val count = columns()
        val cellWidth = grid.width() / count
        val cellHeight = rowHeight(count)
        if (cellWidth <= 0f || cellHeight <= 0f) return null
        val row = ((y - grid.top + gridScroll.offset) / cellHeight).toInt()
        val column = ((x - grid.left) / cellWidth).toInt().coerceIn(0, count - 1)
        val index = row * count + column
        return if (index <= 0) null else customAnimationFiles().getOrNull(index - 1)
    }

    private fun tapGrid(x: Float, y: Float) {
        if (emojiWorkspace && section?.name == CUSTOM_EMOJI_CATEGORY) {
            val columnCount = columns()
            val cellWidth = grid.width() / columnCount
            val cellHeight = rowHeight(columnCount)
            if (cellWidth <= 0f || cellHeight <= 0f) return
            val row = ((y - grid.top + gridScroll.offset) / cellHeight).toInt()
            val column = ((x - grid.left) / cellWidth).toInt().coerceIn(0, columnCount - 1)
            val index = row * columnCount + column
            if (index == 0) {
                actions.openPanel(PanelKind.CUSTOM_ANIMATIONS)
            } else {
                val file = customAnimationFiles().getOrNull(index - 1) ?: return
                val cell = RectF(
                    grid.left + cellWidth * column,
                    grid.top + row * cellHeight - gridScroll.offset,
                    grid.left + cellWidth * (column + 1),
                    grid.top + (row + 1) * cellHeight - gridScroll.offset,
                ).apply { inset(ink.dp(6f), ink.dp(6f)) }
                if (customAnimationDeleteRect(cell).contains(x, y)) {
                    deleteAnimationPath = null
                    deleteCustomAnimation(file)
                } else {
                    deleteAnimationPath = null
                    sendCustomAnimation(file)
                }
            }
            return
        }
        itemAt(x, y, scratch)?.let(::commit)
    }

    /**
     * Messaging apps commonly advertise still-image WebP support while decoding only frame one.
     * Keep the library's Animated WebP/APNG intact, but create a temporary animated GIF for
     * the send path so apps with GIF support receive the complete frame sequence.
     */
    private fun sendCustomAnimation(file: File) {
        val extension = file.extension.lowercase()
        if (extension == "gif") {
            actions.commitImage(file.absolutePath)
            return
        }
        // 只扫描容器头部：静态 WebP/PNG 直接交给宿主，不再启动完整动画解码。
        val animated = runCatching { isAnimatedContainer(file, extension) }.getOrDefault(false)
        if (!animated) {
            actions.commitImage(file.absolutePath)
            return
        }
        // 只有真正的动画 WebP/APNG 才需要转 GIF 兼容微信等只读取首帧的应用。
        CUSTOM_SEND_EXECUTOR.execute {
            val result = runCatching {
                val outputDirectory = ClipboardImageProvider.imageDir(context)
                require(outputDirectory.isDirectory || outputDirectory.mkdirs()) { "无法创建图片发送缓存目录" }
                app.qingjian.inputmethod.panel.animation.CustomAnimationProcessor.convert(
                    file,
                    outputDirectory,
                    "gif",
                    AnimationDecodeOptions(maxFrameCount = 600, sampleExcessFrames = true),
                )
            }
            post {
                result.onSuccess { gif ->
                    actions.commitImage(gif.absolutePath)
                }.onFailure { error ->
                    actions.toast("动画兼容转换失败：${error.message ?: "未知错误"}")
                }
            }
        }
    }

    /** WebP 的 VP8X animation flag／ANIM chunk，APNG 的 acTL chunk 都位于文件前部。 */
    private fun isAnimatedContainer(file: File, extension: String): Boolean {
        if (!file.isFile || file.length() < 16L) return false
        return file.inputStream().buffered().use { input ->
            when (extension) {
                "webp" -> {
                    val header = ByteArray(12)
                    if (!readAnimationBytes(input, header) ||
                        String(header, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                        String(header, 8, 4, Charsets.US_ASCII) != "WEBP"
                    ) return@use false
                    var consumed = 12L
                    while (consumed + 8L <= file.length()) {
                        val chunk = ByteArray(8)
                        if (!readAnimationBytes(input, chunk)) break
                        val type = String(chunk, 0, 4, Charsets.US_ASCII)
                        val size = (chunk[4].toLong() and 0xff) or
                            ((chunk[5].toLong() and 0xff) shl 8) or
                            ((chunk[6].toLong() and 0xff) shl 16) or
                            ((chunk[7].toLong() and 0xff) shl 24)
                        consumed += 8L
                        if (size < 0L || size > file.length() - consumed) break
                        if (type == "ANIM") return@use true
                        if (type == "VP8X" && size > 0L) {
                            val flags = input.read()
                            if (flags < 0) break
                            if ((flags and 0x02) != 0) return@use true
                            if (!skipAnimationBytes(input, size - 1L + (size and 1L))) break
                        } else if (!skipAnimationBytes(input, size + (size and 1L))) {
                            break
                        }
                        consumed += size + (size and 1L)
                    }
                    false
                }
                "png", "apng" -> {
                    val signature = ByteArray(8)
                    if (!readAnimationBytes(input, signature) || !signature.contentEquals(PNG_SIGNATURE)) return@use false
                    var consumed = 8L
                    while (consumed + 8L <= file.length()) {
                        val chunk = ByteArray(8)
                        if (!readAnimationBytes(input, chunk)) break
                        val size = ((chunk[0].toLong() and 0xff) shl 24) or
                            ((chunk[1].toLong() and 0xff) shl 16) or
                            ((chunk[2].toLong() and 0xff) shl 8) or
                            (chunk[3].toLong() and 0xff)
                        val type = String(chunk, 4, 4, Charsets.US_ASCII)
                        consumed += 8L
                        if (type == "acTL") return@use true
                        if (type == "IDAT" || type == "IEND" || size < 0L || size > file.length() - consumed - 4L) {
                            return@use false
                        }
                        if (!skipAnimationBytes(input, size + 4L)) break
                        consumed += size + 4L
                    }
                    false
                }
                else -> false
            }
        }
    }

    private fun readAnimationBytes(input: java.io.InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val count = input.read(buffer, offset, buffer.size - offset)
            if (count < 0) return false
            offset += count
        }
        return true
    }

    private fun skipAnimationBytes(input: java.io.InputStream, byteCount: Long): Boolean {
        var remaining = byteCount
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                if (input.read() < 0) return false
                remaining--
            }
        }
        return true
    }

    private fun customAnimationFiles(): List<File> {
        migrateLegacyCustomAnimations()
        return customAnimationDirectory.listFiles()
            ?.filter { file ->
                file.isFile && !file.name.endsWith(".part", true) && !file.name.startsWith("send_") &&
                    file.extension.lowercase() in setOf("gif", "webp", "png", "apng")
            }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }

    /** 旧版本导入器写在 custom-animations 根目录；统一迁入 provider 白名单目录。 */
    private fun migrateLegacyCustomAnimations() {
        val legacy = File(context.filesDir, "custom-animations")
        if (legacy.canonicalFile == customAnimationDirectory.canonicalFile) return
        customAnimationDirectory.mkdirs()
        legacy.listFiles().orEmpty()
            .filter { it.isFile && it.extension.lowercase() in setOf("gif", "webp", "png", "apng") }
            .forEach { source ->
                val target = File(customAnimationDirectory, source.name)
                val destination = if (target.exists()) {
                    File(customAnimationDirectory, "${System.currentTimeMillis()}_${source.name}")
                } else target
                if (!source.renameTo(destination)) {
                    runCatching { source.copyTo(destination, overwrite = false); source.delete() }
                }
            }
    }

    private fun customAnimationDeleteRect(cell: RectF): RectF {
        // Keep the visible × compact, but give fingers a reliable touch target.
        val size = ink.dp(32f)
        return RectF(cell.right - size - ink.dp(2f), cell.top + ink.dp(2f),
            cell.right - ink.dp(2f), cell.top + size + ink.dp(2f))
    }

    private fun deleteCustomAnimation(file: File) {
        val removed = runCatching { file.delete() }.getOrDefault(false)
        if (removed) {
            customAnimationThumbCache.remove(file.absolutePath)?.takeUnless { it.isRecycled }?.recycle()
            (customAnimationNativeCache.remove(file.absolutePath) as? AnimatedImageDrawable)?.stop()
            customAnimationNativeLoads.remove(file.absolutePath)
            customAnimationNativeErrors.remove(file.absolutePath)
            customAnimationThumbErrors.remove(file.absolutePath)
            customAnimationSequenceCache.remove(file.absolutePath)
            customAnimationStartTimes.remove(file.absolutePath)
            customAnimationThumbLoads.remove(file.absolutePath)
            actions.toast("已删除动画：${file.name}")
        } else {
            actions.toast("删除失败，文件可能正在使用")
        }
        invalidate()
        notifyAccessibilityContentChanged()
    }

    /** 先用系统图像解码器快速生成首帧缩略图，再在后台解码完整动画序列。 */
    private fun decodeCustomAnimationThumbnail(file: File): Bitmap? {
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            runCatching {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val sourceWidth = info.size.width.coerceAtLeast(1)
                    val sourceHeight = info.size.height.coerceAtLeast(1)
                    val scale = minOf(1f, 96f / maxOf(sourceWidth, sourceHeight).toFloat())
                    decoder.setTargetSize(
                        (sourceWidth * scale).roundToInt().coerceAtLeast(1),
                        (sourceHeight * scale).roundToInt().coerceAtLeast(1),
                    )
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()?.let { return it }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 192) sample *= 2
        return BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    }

    private fun drawCustomAnimationCell(canvas: Canvas, file: File, cell: RectF) {
        ink.round(canvas, cell, 9f, palette.surface)
        val key = file.absolutePath
        val preview = RectF(cell.left + ink.dp(4f), cell.top + ink.dp(4f),
            cell.right - ink.dp(4f), cell.bottom - ink.dp(23f))
        val sequence = customAnimationSequenceCache.get(key)
        val native = customAnimationNativeCache.get(key)
        if (native != null) {
            drawAnimationDrawable(canvas, native, preview)
        } else if (android.os.Build.VERSION.SDK_INT >= 28 && !customAnimationNativeErrors.contains(key)) {
            if (customAnimationNativeLoads.add(key)) {
                CUSTOM_THUMB_EXECUTOR.execute {
                    val decoded = runCatching {
                        ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                            val sourceWidth = info.size.width.coerceAtLeast(1)
                            val sourceHeight = info.size.height.coerceAtLeast(1)
                            val scale = minOf(1f, 128f / maxOf(sourceWidth, sourceHeight).toFloat())
                            decoder.setTargetSize(
                                (sourceWidth * scale).roundToInt().coerceAtLeast(1),
                                (sourceHeight * scale).roundToInt().coerceAtLeast(1),
                            )
                            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        }
                    }.getOrNull()
                    post {
                        if (decoded != null && file.isFile) {
                            decoded.callback = this
                            if (decoded is AnimatedImageDrawable) {
                                decoded.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                                decoded.start()
                            }
                            customAnimationNativeCache.put(key, decoded)
                        } else {
                            customAnimationNativeErrors.add(key)
                        }
                        customAnimationNativeLoads.remove(key)
                        invalidate()
                    }
                }
            }
            val thumb = customAnimationThumbCache.get(key)
            if (thumb != null) drawAnimationBitmap(canvas, thumb, preview)
            else ink.text(canvas, "加载 ${file.extension.uppercase()}", 10f, palette.faint, preview.centerX(), preview.centerY())
        } else if (sequence != null) {
            val total = sequence.totalDurationMs.coerceAtLeast(1L)
            val started = customAnimationStartTimes.putIfAbsent(key, SystemClock.uptimeMillis())
                ?: customAnimationStartTimes[key] ?: SystemClock.uptimeMillis()
            val elapsed = (SystemClock.uptimeMillis() - started).coerceAtLeast(0L)
            val frame = if (sequence.loopCount > 0 && elapsed >= total * sequence.loopCount) {
                sequence.frames.last()
            } else {
                var cursor = elapsed % total
                sequence.frames.firstOrNull { item ->
                    cursor -= item.durationMs
                    cursor < 0L
                } ?: sequence.frames.last()
            }
            drawAnimationBitmap(canvas, frame.bitmap, preview)
            if (sequence.frames.size > 1 && (sequence.loopCount == 0 || elapsed < total * sequence.loopCount)) postInvalidateOnAnimation()
        } else {
            if (!customAnimationThumbErrors.containsKey(key) && customAnimationThumbLoads.add(key)) {
                // Start the animation clock when decoding is requested, not after the full frame sequence loads.
                customAnimationStartTimes.putIfAbsent(key, SystemClock.uptimeMillis())
                CUSTOM_THUMB_EXECUTOR.execute {
                    val thumbnail = runCatching { decodeCustomAnimationThumbnail(file) }.getOrNull()
                    if (thumbnail != null) {
                        customAnimationThumbCache.put(key, thumbnail)
                        postInvalidate()
                    }
                    val decoded = runCatching {
                        AnimationDecoderRegistry.decode(
                            file,
                            AnimationDecodeOptions(
                                maxFrameCount = 48,
                                sampleExcessFrames = true,
                                maxCanvasPixels = 1_048_576L,
                                maxTotalFrameBytes = 12L * 1024L * 1024L,
                                maxDimension = 720,
                                outputMaxDimension = 96,
                            ),
                        )
                    }.onFailure { error ->
                        customAnimationThumbErrors[key] = error.message ?: "无法解码动画"
                        post { actions.toast("动画预览加载失败：${error.message ?: "文件格式或帧数据异常"}") }
                    }.getOrNull()
                    if (decoded != null) {
                        customAnimationThumbErrors.remove(key)
                        customAnimationSequenceCache.put(key, decoded)
                    }
                    customAnimationThumbLoads.remove(key)
                    postInvalidate()
                }
            }
            val thumb = customAnimationThumbCache.get(key)
            if (thumb != null) drawAnimationBitmap(canvas, thumb, preview)
            else {
                val failed = customAnimationThumbErrors.containsKey(key)
                ink.text(canvas, if (failed) "动画加载失败" else "加载 ${file.extension.uppercase()}",
                    10f, if (failed) palette.text else palette.faint, preview.centerX(), preview.centerY())
            }
        }
        ink.text(canvas, formatCustomAnimationSize(file.length()), 9f, palette.text, cell.centerX(),
            cell.bottom - ink.dp(7f), maxWidth = cell.width() - ink.dp(6f))
        if (deleteAnimationPath == key) {
            val delete = customAnimationDeleteRect(cell)
            ink.round(canvas, delete, 7f, 0xCC9B3030.toInt())
            ink.text(canvas, "×", 13f, 0xFFFFFFFF.toInt(), delete.centerX(), delete.centerY(), bold = true)
        }
    }

    private fun showCustomAnimationInfo(file: File) {
        customAnimationInfoText = "正在读取动画信息…"
        invalidate()
        CUSTOM_THUMB_EXECUTOR.execute {
            val metadata = runCatching { AnimationDecoderRegistry.inspect(file) }.getOrNull()
            val storedQuality = context.getSharedPreferences("custom_animations", Context.MODE_PRIVATE)
                .getInt("quality_${file.name}", 0)
            val qualityLabel = when (storedQuality) {
                360 -> "标准（最长边 360px）"
                480 -> "高清（最长边 480px）"
                720 -> "超清（最长边 720px）"
                else -> "原始文件／未记录"
            }
            val info = if (metadata == null) {
                "文件名：${file.name}\n格式：${file.extension.uppercase()}\n${formatCustomAnimationSize(file.length())} · 无法读取动画帧信息\n清晰度：$qualityLabel"
            } else {
                val duration = metadata.totalDurationMs.coerceAtLeast(1L)
                val fps = metadata.frameCount * 1000.0 / duration.toDouble()
                val fpsText = String.format(java.util.Locale.ROOT, "%.1f FPS", fps)
                val seconds = String.format(java.util.Locale.ROOT, "%.2f 秒", duration / 1000.0)
                "文件名：${file.name}\n格式：${file.extension.uppercase()}\n${formatCustomAnimationSize(file.length())} · ${metadata.width}×${metadata.height}\n清晰度：$qualityLabel\n${metadata.frameCount} 帧 · $fpsText · $seconds"
            }
            post { if (file.isFile) { customAnimationInfoText = info; invalidate(); notifyAccessibilityContentChanged() } }
        }
    }
    private fun ellipsizeInfoLine(value: String, maxWidth: Float, paint: Paint): String {
        if (paint.measureText(value) <= maxWidth) return value
        val suffix = "…"
        var end = value.length
        while (end > 0 && paint.measureText(value.substring(0, end) + suffix) > maxWidth) end--
        return value.substring(0, end) + suffix
    }

    private fun formatCustomAnimationSize(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.2f MB", bytes / (1024f * 1024f))
        bytes >= 1024L -> String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024f)
        else -> "$bytes B"
    }

    /** Draw animated and still assets with the same fit-center geometry; never distort their source ratio. */
    private fun drawAnimationDrawable(canvas: Canvas, drawable: Drawable, target: RectF) {
        if (target.isEmpty) return
        val sourceWidth = drawable.intrinsicWidth.takeIf { it > 0 }
            ?: drawable.bounds.width().takeIf { it > 0 }
            ?: target.width().toInt().coerceAtLeast(1)
        val sourceHeight = drawable.intrinsicHeight.takeIf { it > 0 }
            ?: drawable.bounds.height().takeIf { it > 0 }
            ?: target.height().toInt().coerceAtLeast(1)
        val scale = minOf(target.width() / sourceWidth, target.height() / sourceHeight)
        val drawWidth = sourceWidth * scale
        val drawHeight = sourceHeight * scale
        val left = (target.centerX() - drawWidth / 2f).roundToInt()
        val top = (target.centerY() - drawHeight / 2f).roundToInt()
        drawable.bounds = android.graphics.Rect(left, top,
            (left + drawWidth).roundToInt(), (top + drawHeight).roundToInt())
        drawable.draw(canvas)
    }

    private fun drawAnimationBitmap(canvas: Canvas, bitmap: Bitmap, target: RectF) {
        if (bitmap.isRecycled || target.isEmpty) return
        val scale = minOf(target.width() / bitmap.width, target.height() / bitmap.height)
        val drawWidth = bitmap.width * scale
        val drawHeight = bitmap.height * scale
        val destination = RectF(target.centerX() - drawWidth / 2f, target.centerY() - drawHeight / 2f,
            target.centerX() + drawWidth / 2f, target.centerY() + drawHeight / 2f)
        canvas.drawBitmap(bitmap, null, destination, customAnimationThumbPaint)
    }

    private fun commit(item: String) {
        actions.commitText(item)
        Catalog.recordUse(context, item)
        if (symbols && top.selected == 0 && !locked) actions.closePanel()
    }

    /** 手指落下就在格子上方放大显示这一格：手指挡住的看得见。 */
    private fun press(x: Float, y: Float) {
        // Keep the long-press delete affordance until the visible delete target is tapped.
        pressed = itemAt(x, y, pressedCell)
        downX = x
        downY = y
        invalidate()
    }

    private fun release() {
        if (pressed == null) return
        pressed = null
        if (animatedHoldItem != null) {
            animatedHoldItem = null
            if (emojiAnimationsDelegate.isInitialized()) emojiAnimations.pauseAll()
        }
        invalidate()
    }

    /** 长按：弹出这一格的气泡，能接肤色的 emoji 排出五档，滑到哪个抬手上屏哪个。 */
    override fun onHold(x: Float, y: Float, rawX: Float) {
        if (emojiWorkspace && section?.name == CUSTOM_EMOJI_CATEGORY) {
            customAnimationFileAt(x, y)?.let { file ->
                deleteAnimationPath = file.absolutePath
                pressed = null
                Haptics.hold(context)
                showCustomAnimationInfo(file)
                invalidate()
                notifyAccessibilityContentChanged()
                return
            }
        }
        val item = pressed ?: return
        Haptics.hold(context)
        holdRawX = rawX
        tracking = false
        choices = listOf(item) + if (symbols) emptyList() else Catalog.skinTones(item)
        if (!symbols && section?.name != Catalog.KAOMOJI) {
            animatedHoldItem = item
            emojiAnimations.resumeForLongPress(item)
            postInvalidateOnAnimation()
        }
        if (choices.size > 1) {
            popup.show(
                choices.map { ChoicePopup.Item(it) }, initial = 0,
                fingerScreenX = screenCentreX(), bottom = pressedCell.top, centred = true,
            )
        }
        invalidate()
    }

    /** 按住那一格的中线在屏幕上的 x：气泡对着格子居中，不对着手指偏到格子边上的位置。 */
    private fun screenCentreX(): Float {
        getLocationOnScreen(location)
        return location[0] + pressedCell.centerX()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (emojiWorkspace && section?.name == NETWORK_EMOJI_CATEGORY) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                networkGestureActive = grid.contains(event.x, event.y)
            }
            if (networkGestureActive) {
                val network = ensureNetworkResultsPanel()
                val forwarded = MotionEvent.obtain(event)
                forwarded.offsetLocation(-grid.left, -grid.top)
                network.dispatchTouchEvent(forwarded)
                forwarded.recycle()
                invalidate() // 跟手重绘父面板，嵌入网络结果才能连续可见
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    networkGestureActive = false
                    // 松手后继续请求几帧重绘，让子面板的惯性滚动显示出来
                    postInvalidateOnAnimation()
                }
                return true
            }
        }
        if (customAnimationInfoText != null) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                customAnimationInfoText = null
                invalidate()
                notifyAccessibilityContentChanged()
            }
            return true
        }
        // 分类条采用同一条手势链路驱动滚动偏移、选中索引和内容页，避免只移动胶囊。
        if (categoryBarTracking || (event.actionMasked == MotionEvent.ACTION_DOWN &&
                emojiWorkspace && emojiFloatingTabs.contains(event.x, event.y))) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    categoryAnimator?.cancel()
                    categoryAnimator = null
                    categoryBarTracking = true
                    categoryBarMoved = false
                    categoryBarLastX = event.x
                    downX = event.x
                    downY = event.y
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!categoryBarTracking) return true
                    val totalX = event.x - downX
                    val totalY = event.y - downY
                    if (kotlin.math.hypot(totalX.toDouble(), totalY.toDouble()) > ink.dp(CATEGORY_SLOP_DP).toDouble()) {
                        categoryBarMoved = true
                    }
                    if (categoryBarMoved && kotlin.math.abs(totalX) > kotlin.math.abs(totalY)) {
                        val dx = event.x - categoryBarLastX
                        emojiCategoryScroll.drag(-dx)
                        categoryBarLastX = event.x
                        val widths = categories.labels.map {
                            ink.measure(it, 14f, bold = true) + ink.dp(26f)
                        }
                        // 横向拖动只负责滚动分类条，不在手指经过的标签上触发切页；
                        // 只有抬手前没有越过触摸阈值时，才按点击命中分类。
                        val selectedLeft = ink.dp(10f) + widths.take(categories.selected).sum()
                        categoryIndicatorX = emojiFloatingTabs.left + selectedLeft - emojiCategoryScroll.offset
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!categoryBarMoved) {
                        val widths = categories.labels.map {
                            ink.measure(it, 14f, bold = true) + ink.dp(26f)
                        }
                        val contentX = event.x - emojiFloatingTabs.left + emojiCategoryScroll.offset - ink.dp(10f)
                        var cursor = 0f
                        val index = widths.indexOfFirst { width ->
                            val hit = contentX >= cursor && contentX < cursor + width
                            cursor += width
                            hit
                        }
                        if (index in categories.labels.indices) selectEmojiCategory(index)
                    } else {
                        val widths = categories.labels.map {
                            ink.measure(it, 14f, bold = true) + ink.dp(26f)
                        }
                        val target = emojiFloatingTabs.left + ink.dp(10f) +
                            widths.take(categories.selected).sum() - emojiCategoryScroll.offset
                        val start = categoryIndicatorX
                        ValueAnimator.ofFloat(start, target).apply {
                            duration = 150L
                            interpolator = DecelerateInterpolator()
                            addUpdateListener { animator ->
                                categoryIndicatorX = animator.animatedValue as Float
                                invalidate()
                            }
                            start()
                        }
                    }
                    categoryBarTracking = false
                    categoryBarMoved = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    categoryBarTracking = false
                    categoryBarMoved = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
            }
            return true
        }
        if (popup.showing) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    // 长按时手指难免抖一点，横向挪开一段才开始选，不然没动就跳到别的肤色上
                    if (abs(event.rawX - holdRawX) > ink.dp(SLOP_DP)) tracking = true
                    if (tracking) popup.track(event.rawX, cancelled = event.y > pressedCell.bottom + pressedCell.height())
                }

                MotionEvent.ACTION_UP -> {
                    popup.finish()?.let { commit(choices[it]) }
                    animatedHoldItem = null
                    if (emojiAnimationsDelegate.isInitialized()) emojiAnimations.pauseAll()
                    release()
                }

                MotionEvent.ACTION_CANCEL -> {
                    popup.finish()
                    animatedHoldItem = null
                    if (emojiAnimationsDelegate.isInitialized()) emojiAnimations.pauseAll()
                    release()
                }
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                categorySwipeEligible = emojiWorkspace && grid.contains(event.x, event.y)
                categorySwipeConsumed = false
                press(event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> {
                if (categorySwipeConsumed) return true
                val dx = event.x - downX
                val dy = event.y - downY
                val threshold = ink.dp(SLOP_DP)
                // 只在表情网格区域识别明显的横向手势；竖向移动仍交给原有网格滚动。
                if (categorySwipeEligible && abs(dx) > threshold && abs(dx) > abs(dy) * 1.2f) {
                    val next = (categories.selected + if (dx < 0f) 1 else -1)
                        .coerceIn(0, (categories.labels.size - 1).coerceAtLeast(0))
                    if (next != categories.selected) {
                        selectEmojiCategory(next)
                        categorySwipeConsumed = true
                        release()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        invalidate()
                        return true
                    }
                }
                if (hypot(dx, dy) > threshold) release()
            }
            MotionEvent.ACTION_UP -> {
                if (categorySwipeConsumed) {
                    categorySwipeEligible = false
                    categorySwipeConsumed = false
                    release()
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                val consumed = categorySwipeConsumed
                categorySwipeEligible = false
                categorySwipeConsumed = false
                release()
                if (consumed) return true
            }
        }
        val handled = super.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            categorySwipeEligible = false
            categorySwipeConsumed = false
            release()
        }
        return handled
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (animatedHoldItem != null && emojiAnimationsDelegate.isInitialized()) emojiAnimations.resumeAll()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (emojiAnimationsDelegate.isInitialized()) emojiAnimations.pauseAll()
        animatedHoldItem = null
        if (popup.showing) popup.finish()
        networkResultsPanel?.dispose()
        networkResultsPanel = null
        customAnimationSequenceCache.evictAll()
        customAnimationThumbCache.evictAll()
        customAnimationStartTimes.clear()
        customAnimationThumbLoads.clear()
    }

    private fun drawPressed(canvas: Canvas) {
        val item = pressed ?: return
        val gap = ink.dp(6f)
        val bubbleWidth = maxOf(pressedCell.width() * 1.55f, ink.dp(58f)).coerceAtMost(width.toFloat())
        val bubbleHeight = maxOf(pressedCell.height() * 1.15f, ink.dp(48f))
        val left = (pressedCell.centerX() - bubbleWidth / 2f).coerceIn(0f, (width - bubbleWidth).coerceAtLeast(0f))
        val top = (pressedCell.top - bubbleHeight - gap).coerceAtLeast(0f)
        bubble.set(left, top, left + bubbleWidth, top + bubbleHeight)
        ink.round(canvas, bubble, 12f, palette.keyShadow)
        ink.round(canvas, bubble, 12f, palette.surface)
        val animated = animatedHoldItem == item && !symbols && emojiAnimations.draw(canvas, item, bubble)
        if (animated) postInvalidateOnAnimation()
        if (!animated) ink.text(canvas, item, if (symbols) 26f else 36f, palette.text, bubble.centerX(), bubble.centerY(), maxWidth = bubble.width() - ink.dp(8f))
    }

    private companion object {
        val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        const val CUSTOM_EMOJI_CATEGORY = "自定义表情"
        const val NETWORK_EMOJI_CATEGORY = "网络表情"
        const val BOTTOM_DP = 52f
        const val EMOJI_BOTTOM_DP = 58f
        const val BOTTOM_KEY_DP = 60f

        /** 分类条专用阈值：超过后只滚动分类，不再触发标签点击。 */
        const val CATEGORY_SLOP_DP = 16f

        /** 手指移出这么远就算拖动，收起放大的格子。 */
        const val SLOP_DP = 10f

        /** 符号面板右边功能列（左手布局另有左边分类列）占整宽的几分之一。 */
        const val SIDE_FRACTION = 5.5f

        /** 符号一格至少这么宽，六格放不下就排四格。 */
        const val MIN_CELL_DP = 40f

        // 面板每次打开都新建，停在哪一类、锁没锁记在这里
        var symbolSection = 0
        var symbolEmojiPage = 0
        var emojiSection = 0
        var emojiSectionName: String? = null
        var locked = false
        // 多个可见动画并行解码，避免一个大 GIF 阻塞整屏其它缩略动画。
        val CUSTOM_THUMB_EXECUTOR = Executors.newFixedThreadPool(3) { runnable ->
            Thread(runnable, "qingjian-custom-emoji-thumb").apply { isDaemon = true }
        }
        val CUSTOM_SEND_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "qingjian-custom-emoji-send").apply { isDaemon = true }
        }
    }
}
