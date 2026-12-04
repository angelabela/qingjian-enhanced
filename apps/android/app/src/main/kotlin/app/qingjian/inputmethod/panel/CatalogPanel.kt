package app.qingjian.inputmethod.panel

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.content.BroadcastReceiver
import android.content.IntentFilter
import java.io.File
import android.graphics.RectF
import android.view.MotionEvent
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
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
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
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
) : PanelView(context, palette, actions, headerHeight) {
    private val symbols = kind == PanelKind.SYMBOLS

    /** 分类竖排在左边一列（左手布局的符号面板）。 */
    private val leftColumn = symbols && leftThumb

    private val emojiWorkspace = kind == PanelKind.EMOJI
    // Do not use android.graphics.Movie here: its native GIF decoder was called from onDraw
    // and could take down the whole IME process on malformed/large user GIFs.
    // Decode only the first frame off the UI thread; the original GIF file is still sent unchanged.
    private val customGifPreviews = LinkedHashMap<String, Bitmap>(16, 0.75f, true)
    private val customGifCellAnimations = LinkedHashMap<String, AnimatedImageDrawable>(16, 0.75f, true)
    private val customGifCellAnimationLoading = mutableSetOf<String>()
    private val customGifPreviewLoading = mutableSetOf<String>()
    private val customGifPreviewFailed = mutableSetOf<String>()
    private var customGifPreviewGeneration = 0
    private val customGifPreviewExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "qingjian-gif-preview").apply { isDaemon = true }
    }
    private val customGifPreviewHandler = Handler(Looper.getMainLooper())
    private var customEmojiItems: List<CustomGifStore.GifItem> = emptyList()
    private var deleteCustomEmojiMode = false
    private var pressedCustomGif: File? = null
    private var customGifAnimatedPath: String? = null
    private var customGifAnimatedDrawable: Drawable? = null
    private var customGifAnimationGeneration = 0
    private val customEmojiReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: android.content.Intent?) {
            clearCustomGifPreviews()
            customEmojiItems = CustomGifStore.list(this@CatalogPanel.context)
            invalidate()
        }
    }

    private fun clearCustomGifPreviews() {
        customGifAnimatedDrawable?.let { (it as? AnimatedImageDrawable)?.stop(); it.callback = null }
        customGifAnimatedDrawable = null
        customGifAnimatedPath = null
        customGifCellAnimations.values.forEach { it.stop(); it.callback = null }
        customGifCellAnimations.clear()
        customGifCellAnimationLoading.clear()
        customGifAnimationGeneration++
        customGifPreviewGeneration++
        customGifPreviewLoading.clear()
        customGifPreviewFailed.clear()
        customGifPreviews.values.forEach { bitmap -> if (!bitmap.isRecycled) bitmap.recycle() }
        customGifPreviews.clear()
    }

    /** API 28+ 使用系统动画 GIF 解码器；解码放后台，限制到 512px，避免在输入法绘制线程解码。 */
    @androidx.annotation.RequiresApi(28)
    private fun requestCustomGifAnimation(file: File) {
        if (Build.VERSION.SDK_INT < 28 || !file.isFile || file.length() !in 14L..(25L * 1024L * 1024L)) return
        val path = file.absolutePath
        if (customGifAnimatedPath == path && customGifAnimatedDrawable != null) {
            (customGifAnimatedDrawable as? AnimatedImageDrawable)?.start()
            return
        }
        if (customGifAnimatedPath == path) return
        customGifAnimatedPath = path
        val generation = ++customGifAnimationGeneration
        customGifPreviewExecutor.execute {
            val drawable = runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val w = info.size.width.coerceAtLeast(1)
                    val h = info.size.height.coerceAtLeast(1)
                    val scale = min(1f, 512f / maxOf(w, h))
                    decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
                } as? AnimatedImageDrawable
            }.getOrNull()
            customGifPreviewHandler.post {
                if (generation != customGifAnimationGeneration || animatedHoldItem != path || !isAttachedToWindow) {
                    drawable?.stop()
                    return@post
                }
                customGifAnimatedDrawable?.let { (it as? AnimatedImageDrawable)?.stop(); it.callback = null }
                customGifAnimatedDrawable = drawable
                drawable?.let {
                    it.callback = this@CatalogPanel
                    it.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                    it.start()
                }
                invalidate()
            }
        }
    }

    /** 自定义 GIF 网格也使用系统动画解码器；每个可见项目独立播放，解码始终在后台线程。 */
    @androidx.annotation.RequiresApi(28)
    private fun requestCustomGifCellAnimation(file: File) {
        if (!file.isFile || file.length() !in 14L..(25L * 1024L * 1024L)) return
        val path = file.absolutePath
        customGifCellAnimations[path]?.let { if (!it.isRunning) it.start(); return }
        if (!customGifCellAnimationLoading.add(path)) return
        val generation = customGifPreviewGeneration
        customGifPreviewExecutor.execute {
            val drawable = runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val w = info.size.width.coerceAtLeast(1)
                    val h = info.size.height.coerceAtLeast(1)
                    val scale = min(1f, 256f / maxOf(w, h))
                    decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
                } as? AnimatedImageDrawable
            }.getOrNull()
            customGifPreviewHandler.post {
                customGifCellAnimationLoading.remove(path)
                if (generation != customGifPreviewGeneration || !isAttachedToWindow) {
                    drawable?.stop()
                    return@post
                }
                if (drawable == null) {
                    invalidate()
                    return@post
                }
                drawable.callback = this@CatalogPanel
                drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                customGifCellAnimations[path] = drawable
                while (customGifCellAnimations.size > 12) {
                    val eldest = customGifCellAnimations.entries.iterator()
                    if (!eldest.hasNext()) break
                    val old = eldest.next()
                    eldest.remove()
                    old.value.stop()
                    old.value.callback = null
                }
                drawable.start()
                invalidate()
            }
        }
    }

    /** Decode one bounded first-frame preview away from the IME drawing thread. */
    private fun requestCustomGifPreview(file: File) {
        val path = file.absolutePath
        if (customGifPreviews.containsKey(path) || path in customGifPreviewLoading || path in customGifPreviewFailed) return
        if (!file.isFile || file.length() !in 14L..(25L * 1024L * 1024L)) {
            customGifPreviewFailed += path
            return
        }
        customGifPreviewLoading += path
        val generation = customGifPreviewGeneration
        customGifPreviewExecutor.execute {
            val bitmap = runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || bounds.outWidth > 8192 || bounds.outHeight > 8192) {
                    null
                } else {
                    var sample = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
                    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    })
                }
            }.getOrNull()
            customGifPreviewHandler.post {
                customGifPreviewLoading.remove(path)
                if (generation != customGifPreviewGeneration || !isAttachedToWindow) {
                    bitmap?.takeUnless { it.isRecycled }?.recycle()
                    return@post
                }
                if (bitmap == null || bitmap.isRecycled) {
                    customGifPreviewFailed += path
                } else {
                    customGifPreviews[path] = bitmap
                    while (customGifPreviews.size > 32) {
                        val eldest = customGifPreviews.entries.iterator()
                        if (!eldest.hasNext()) break
                        val old = eldest.next()
                        eldest.remove()
                        if (!old.value.isRecycled) old.value.recycle()
                    }
                }
                invalidate()
            }
        }
    }

    override val hasHeader get() = !symbols && !emojiWorkspace

    private val groupName = if (symbols) Catalog.SYMBOLS else Catalog.EMOJI

    // 「常用」按用户用过的排，每次打开面板取一次；开着时不重排，格子不会在手指底下挪
    private val all: List<CatalogSection> = Catalog.group(groupName).map { section ->
        if (section.name != Catalog.COMMON) return@map section
        CatalogSection(section.group, section.name, Catalog.common(context, groupName) ?: section.items)
    }

    private val grid = RectF()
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

    private val gridScroll = scrollable(false) { x, y -> grid.contains(x, y) }

    private val top = Tabs(ink, scrollable(true) { _, _ -> false }, Tabs.Style.UNDERLINE).apply {
        labels = emptyList()
        selected = 0
    }

    private val emojiAnimationsDelegate = lazy { NotoEmojiAnimations(context, this) }
    private val emojiAnimations by emojiAnimationsDelegate

    // Emoji 分类条使用可见的独立绘制路径；保留 Tabs 的命中/无障碍布局和同一滚动状态。
    private val emojiCategoryScroll = scrollable(true) { x, y -> emojiFloatingTabs.contains(x, y) }

    private val categories = if (leftColumn) {
        Tabs(ink, scrollable(false) { x, y -> categoryColumn.contains(x, y) }, Tabs.Style.COLUMN)
    } else {
        Tabs(ink, emojiCategoryScroll, Tabs.Style.PILL)
    }.apply {
        labels = sections().map { it.name }
        selected = (if (symbols) symbolSection else emojiSection).coerceIn(0, (labels.size - 1).coerceAtLeast(0))
    }

    /** Emoji 与颜文字共用同一分类栏；颜文字作为独立分类并入 Emoji 面板。 */
    private fun sections() = if (emojiWorkspace) all + CatalogSection(Catalog.EMOJI, CUSTOM_EMOJI_CATEGORY, emptyList()) else all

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
                if (section?.name == CUSTOM_EMOJI_CATEGORY && deleteCustomEmojiMode) "退出自定义表情删除模式" else if (section?.name == CUSTOM_EMOJI_CATEGORY) "删除自定义表情" else "删除上一个字符",
                RectF(emojiDeleteKey),
                selected = deleteCustomEmojiMode && section?.name == CUSTOM_EMOJI_CATEGORY,
                virtualId = 2003,
            )
        }
        val items = section?.items.orEmpty()
        val customItems = if (section?.name == CUSTOM_EMOJI_CATEGORY) customEmojiItems else emptyList()
        val itemCount = if (section?.name == CUSTOM_EMOJI_CATEGORY) customItems.size + 1 else items.size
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
                    val item = if (section?.name == CUSTOM_EMOJI_CATEGORY) {
                        if (index == 0) "添加自定义表情" else (if (deleteCustomEmojiMode) "删除自定义表情：" else "自定义表情：") + customItems[index - 1].file.name
                    } else items.getOrNull(index) ?: break
                    val left = grid.left + column * cellWidth
                    elements += AccessibilityElement(
                        item,
                        RectF(left, y, left + cellWidth, y + rowHeight),
                        virtualId = 10000 + categories.selected * 10000 + index,
                    )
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
    }

    private fun drawGrid(canvas: Canvas) {
        val items = section?.items.orEmpty()
        val customGrid = section?.name == CUSTOM_EMOJI_CATEGORY
        val customItems = if (customGrid) customEmojiItems else emptyList()
        val itemCount = if (customGrid) customItems.size + 1 else items.size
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
                if (customGrid) {
                    drawCustomEmojiCell(canvas, customItems.getOrNull(index - 1)?.file, index == 0,
                        grid.left + cellWidth * column, y, cellWidth, rowHeight, deleteCustomEmojiMode)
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

    /** 保持 GIF 原始宽高比，在格子/长按气泡内完整显示，不拉伸、不裁切。 */
    private fun fitCenter(sourceWidth: Int, sourceHeight: Int, target: RectF): RectF {
        if (sourceWidth <= 0 || sourceHeight <= 0 || target.isEmpty) return RectF(target)
        val scale = min(target.width() / sourceWidth, target.height() / sourceHeight)
        val width = sourceWidth * scale
        val height = sourceHeight * scale
        return RectF(target.centerX() - width / 2f, target.centerY() - height / 2f,
            target.centerX() + width / 2f, target.centerY() + height / 2f)
    }

    private fun drawCustomEmojiCell(canvas: Canvas, file: File?, add: Boolean, left: Float, top: Float, cellWidth: Float, cellHeight: Float, showDelete: Boolean) {
        val inset = ink.dp(6f)
        val bounds = RectF(left + inset, top + inset, left + cellWidth - inset, top + cellHeight - inset)
        if (add) {
            // 添加入口保持透明，仅显示图标与文字，不绘制白底卡片或描边。
            ink.text(canvas, "+", 34f, palette.brand, bounds.centerX(), bounds.centerY() - ink.dp(5f))
            ink.text(canvas, "添加", 11f, palette.text, bounds.centerX(), bounds.bottom - ink.dp(8f))
            return
        }
        val source = file ?: return
        val content = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        if (Build.VERSION.SDK_INT >= 28) requestCustomGifCellAnimation(source)
        val animated = if (Build.VERSION.SDK_INT >= 28) customGifCellAnimations[source.absolutePath] else null
        if (animated != null) {
            val animatedBounds = fitCenter(
                animated.intrinsicWidth.takeIf { it > 0 } ?: 1,
                animated.intrinsicHeight.takeIf { it > 0 } ?: 1,
                content,
            )
            animated.bounds = android.graphics.Rect(
                animatedBounds.left.toInt(), animatedBounds.top.toInt(),
                animatedBounds.right.toInt(), animatedBounds.bottom.toInt(),
            )
            if (!animated.isRunning) animated.start()
            animated.draw(canvas)
        } else {
            requestCustomGifPreview(source)
            val preview = customGifPreviews[source.absolutePath]
            if (preview != null && !preview.isRecycled) {
                keyPaint.isFilterBitmap = true
                canvas.drawBitmap(preview, null, fitCenter(preview.width, preview.height, content), keyPaint)
            } else {
                ink.text(canvas, if (source.absolutePath in customGifPreviewFailed) "GIF" else "…", 20f,
                    palette.text, content.centerX(), content.centerY())
            }
        }
        if (showDelete) {
            val cx = bounds.right - ink.dp(5f)
            val cy = bounds.top + ink.dp(5f)
            ink.fill.color = 0xFFE34B55.toInt()
            canvas.drawCircle(cx, cy, ink.dp(10f), ink.fill)
            ink.text(canvas, "×", 17f, 0xFFFFFFFF.toInt(), cx, cy, bold = true)
        }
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
        ink.round(canvas, emojiDeleteKey, 12f, if (deleteCustomEmojiMode && section?.name == CUSTOM_EMOJI_CATEGORY) palette.accent else palette.surface)
        if (section?.name == CUSTOM_EMOJI_CATEGORY) {
            ink.text(canvas, if (deleteCustomEmojiMode) "完成" else "删除", 13f,
                if (deleteCustomEmojiMode) palette.onBrand else palette.text, emojiDeleteKey.centerX(), emojiDeleteKey.centerY(), bold = true)
        } else {
            keyPaint.color = palette.text
            KeyIcons.draw(canvas, Key.Backspace, emojiDeleteKey.centerX(), emojiDeleteKey.centerY(), ink.dp(21f), keyPaint)
        }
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
                    deleteCustomEmojiMode = false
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
        if (!emojiWorkspace || index !in categories.labels.indices || index == categories.selected) return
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
        if (emojiWorkspace && section?.name == CUSTOM_EMOJI_CATEGORY && deleteCustomEmojiMode) {
            if (grid.contains(x, y)) {
                val file = customGifAt(x, y)
                if (file != null) {
                    file.delete()
                    customGifPreviews.remove(file.absolutePath)?.let { if (!it.isRecycled) it.recycle() }
                    customGifPreviewFailed.remove(file.absolutePath)
                    customEmojiItems = CustomGifStore.list(context)
                    context.sendBroadcast(android.content.Intent(CUSTOM_EMOJI_CHANGED_ACTION).setPackage(context.packageName))
                } else deleteCustomEmojiMode = false
                invalidate()
                return
            }
            if (!emojiDeleteKey.contains(x, y)) { deleteCustomEmojiMode = false; invalidate(); return }
        }
        when {
            emojiWorkspace && emojiDeleteKey.contains(x, y) -> {
                if (section?.name == CUSTOM_EMOJI_CATEGORY) deleteCustomEmojiMode = !deleteCustomEmojiMode
                else actions.deleteBackward()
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
                deleteCustomEmojiMode = false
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

    private fun tapGrid(x: Float, y: Float) {
        if (emojiWorkspace && section?.name == CUSTOM_EMOJI_CATEGORY) {
            val columns = columns()
            val cellWidth = grid.width() / columns
            val height = rowHeight(columns)
            if (cellWidth <= 0f || height <= 0f) return
            val row = ((y - grid.top + gridScroll.offset) / height).toInt()
            val column = ((x - grid.left) / cellWidth).toInt().coerceIn(0, columns - 1)
            val index = row * columns + column
            if (index == 0) {
                android.util.Log.i("QJ_CUSTOM_GIF", "custom GIF add cell tapped x=$x y=$y grid=${grid.width()}x${grid.height()} attached=$isAttachedToWindow")
                actions.openCustomGifManager()
            }
            else customEmojiItems.getOrNull(index - 1)?.file?.absolutePath?.let(actions::commitCustomGif)
            return
        }
        itemAt(x, y, scratch)?.let(::commit)
    }

    private fun commit(item: String) {
        actions.commitText(item)
        Catalog.recordUse(context, item)
        if (symbols && top.selected == 0 && !locked) actions.closePanel()
    }

    /** 手指落下就在格子上方放大显示这一格：手指挡住的看得见。 */
    private fun press(x: Float, y: Float) {
        pressedCustomGif = if (emojiWorkspace && section?.name == CUSTOM_EMOJI_CATEGORY) customGifAt(x, y) else null
        pressed = if (pressedCustomGif == null) itemAt(x, y, pressedCell) else null
        if (pressedCustomGif != null) {
            val columns = columns()
            val cellWidth = grid.width() / columns
            val cellHeight = rowHeight(columns)
            val row = ((y - grid.top + gridScroll.offset) / cellHeight).toInt()
            val column = ((x - grid.left) / cellWidth).toInt().coerceIn(0, columns - 1)
            val cellTop = grid.top + row * cellHeight - gridScroll.offset
            pressedCell.set(grid.left + column * cellWidth, cellTop, grid.left + (column + 1) * cellWidth, cellTop + cellHeight)
        }
        downX = x
        downY = y
        invalidate()
    }

    private fun customGifAt(x: Float, y: Float): File? {
        if (!grid.contains(x, y) || section?.name != CUSTOM_EMOJI_CATEGORY) return null
        val columns = columns()
        val cellWidth = grid.width() / columns
        val cellHeight = rowHeight(columns)
        if (cellWidth <= 0f || cellHeight <= 0f) return null
        val row = ((y - grid.top + gridScroll.offset) / cellHeight).toInt()
        val column = ((x - grid.left) / cellWidth).toInt().coerceIn(0, columns - 1)
        val index = row * columns + column - 1
        return customEmojiItems.getOrNull(index)?.file
    }

    private fun release() {
        if (pressed == null && pressedCustomGif == null) return
        pressed = null
        pressedCustomGif = null
        customGifAnimationGeneration++
        customGifAnimatedDrawable?.let { (it as? AnimatedImageDrawable)?.stop(); it.callback = null }
        customGifAnimatedDrawable = null
        customGifAnimatedPath = null
        if (animatedHoldItem != null) {
            animatedHoldItem = null
            if (emojiAnimationsDelegate.isInitialized()) emojiAnimations.pauseAll()
        }
        invalidate()
    }

    /** 长按：弹出这一格的气泡，能接肤色的 emoji 排出五档，滑到哪个抬手上屏哪个。 */
    override fun onHold(x: Float, y: Float, rawX: Float) {
        val customFile = pressedCustomGif
        if (customFile != null && !deleteCustomEmojiMode) {
            Haptics.hold(context)
            animatedHoldItem = customFile.absolutePath
            requestCustomGifAnimation(customFile)
            postInvalidateOnAnimation()
            invalidate()
            return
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
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!categoryBarTracking) return true
                    val dx = event.x - categoryBarLastX
                    if (kotlin.math.abs(event.x - downX) > ink.dp(SLOP_DP)) categoryBarMoved = true
                    if (categoryBarMoved) {
                        emojiCategoryScroll.drag(-dx)
                        categoryBarLastX = event.x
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
                        if (index in categories.labels.indices && index != categories.selected) {
                            val currentContent = animatedContentCategory.takeIf { it >= 0 } ?: categories.selected
                            animateEmojiContent(index, currentContent)
                            categories.selected = index
                            emojiSection = index
                        }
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
        customEmojiItems = CustomGifStore.list(context)
        val filter = IntentFilter(CUSTOM_EMOJI_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(customEmojiReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(customEmojiReceiver, filter)
        if (animatedHoldItem != null && emojiAnimationsDelegate.isInitialized()) emojiAnimations.resumeAll()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        runCatching { context.unregisterReceiver(customEmojiReceiver) }
        clearCustomGifPreviews()
        customEmojiItems = emptyList()
        if (emojiAnimationsDelegate.isInitialized()) emojiAnimations.pauseAll()
        animatedHoldItem = null
        if (popup.showing) popup.finish()
    }

    private fun drawPressed(canvas: Canvas) {
        val item = pressed
        val customFile = pressedCustomGif
        if (item == null && customFile == null) return
        val gap = ink.dp(6f)
        if (customFile != null) {
            requestCustomGifPreview(customFile)
            val animated = if (customGifAnimatedPath == customFile.absolutePath)
                customGifAnimatedDrawable as? AnimatedImageDrawable else null
            val preview = customGifPreviews[customFile.absolutePath]
            val sourceW = animated?.intrinsicWidth?.takeIf { it > 0 } ?: preview?.width ?: 1
            val sourceH = animated?.intrinsicHeight?.takeIf { it > 0 } ?: preview?.height ?: 1
            val maxW = min(width.toFloat() - ink.dp(16f), maxOf(pressedCell.width() * 1.8f, ink.dp(96f)))
            val maxH = min(height.toFloat() * 0.42f, maxOf(pressedCell.height() * 1.8f, ink.dp(96f)))
            val scale = min(maxW / sourceW, maxH / sourceH).coerceAtLeast(0.01f)
            val previewW = sourceW * scale
            val previewH = sourceH * scale
            val left = (pressedCell.centerX() - previewW / 2f).coerceIn(ink.dp(4f), width - previewW - ink.dp(4f))
            val above = pressedCell.top - previewH - gap
            val top = if (above >= ink.dp(4f)) above else
                (pressedCell.bottom + gap).coerceAtMost(height - previewH - ink.dp(4f))
            bubble.set(left, top, left + previewW, top + previewH)
            val target = RectF(bubble)
            if (animated != null) {
                animated.bounds = android.graphics.Rect(target.left.toInt(), target.top.toInt(), target.right.toInt(), target.bottom.toInt())
                if (!animated.isRunning) animated.start()
                animated.draw(canvas)
                postInvalidateOnAnimation()
            } else if (preview != null && !preview.isRecycled) {
                keyPaint.isFilterBitmap = true
                canvas.drawBitmap(preview, null, target, keyPaint)
                requestCustomGifAnimation(customFile)
            } else {
                ink.text(canvas, "GIF", 18f, palette.text, bubble.centerX(), bubble.centerY())
                requestCustomGifAnimation(customFile)
            }
        } else if (item != null) {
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
    }

    private companion object {
        const val CUSTOM_EMOJI_CATEGORY = "自定义表情"
        const val CUSTOM_EMOJI_CHANGED_ACTION = "app.qingjian.inputmethod.action.CUSTOM_EMOJI_CHANGED"
        const val BOTTOM_DP = 52f
        const val EMOJI_BOTTOM_DP = 58f
        const val BOTTOM_KEY_DP = 60f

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
        var locked = false
    }
}
