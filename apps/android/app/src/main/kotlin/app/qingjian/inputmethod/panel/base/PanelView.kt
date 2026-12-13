package app.qingjian.inputmethod.panel.base

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.animation.OvershootInterpolator
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import app.qingjian.inputmethod.keyboard.Haptics
import app.qingjian.inputmethod.panel.PanelActions
import app.qingjian.inputmethod.theme.Palette

/**
 * 面板的底子：盖住候选条与键盘那一整块。顶上一条与工具栏同高的表头（左边返回、中间页签、右边可选一个图标），
 * 下面由子类画。拖动交给手指落下处的那块 [ScrollState]（横或竖），没拖动就算点。
 */

/**
 * Canvas 程序绘制的麻雀 Logo。
 *
 * 采用多层羽片、胸腹渐层、翼覆羽/飞羽、眼环与喙部结构，不依赖位图素材。
 * 两个 Logo 实例共用 SystemClock 时间轴，因此工具栏与面板标题中的麻雀动作同步。
 * 所有 Paint、Path、RectF 均长期复用，绘制帧内不创建对象。
 */
internal class PanelLogoIcon {
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bellyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFFF0D8B2.toInt() }
    private val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF8B4B2D.toInt() }
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF63351F.toInt() }
    private val wingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF98603B.toInt() }
    private val featherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 0.72f; color = 0xFF553421.toInt() }
    private val featherLight = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 0.55f; color = 0xFFD4A477.toInt() }
    private val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF241A16.toInt() }
    private val eyePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF100D0B.toInt() }
    private val shinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFFFFF3D8.toInt() }
    private val beakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0xFF40312A.toInt() }
    private val legPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = 1.05f; color = 0xFF8D5940.toInt() }
    private val twigPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = 1.25f; color = 0xFF79543A.toInt() }
    private val bodyPath = Path()
    private val bellyPath = Path()
    private val wingPath = Path()
    private val tailPath = Path()
    private val headPath = Path()
    private val maskPath = Path()
    private val beakPath = Path()
    private val featherPath = Path()
    private val scratchPath = Path()
    private val tmpRect = RectF()

    private fun drawFeather(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, bend: Float, paint: Paint) {
        featherPath.rewind()
        featherPath.moveTo(x0, y0)
        featherPath.quadTo((x0 + x1) * 0.5f + bend, (y0 + y1) * 0.5f, x1, y1)
        c.drawPath(featherPath, paint)
    }

    fun draw(c: Canvas, x: Float, y: Float, size: Float, t: Float, sx: Float, sy: Float, flying: Boolean = false, wingBeat: Float = 0f) {
        val now = android.os.SystemClock.uptimeMillis()
        val sec = now / 1000f
        val breathe = kotlin.math.sin(sec * 2.15f) * 0.012f
        val headTurn = kotlin.math.sin(sec * 0.73f) * 1.35f
        val blinkPhase = now % 5100L
        val blink = if (blinkPhase in 4380L..4510L) {
            val q = ((blinkPhase - 4380L) / 130f)
            kotlin.math.sin(q * Math.PI).toFloat()
        } else 0f
        val preen = (kotlin.math.sin(sec * 0.31f + 1.4f) > 0.992f)
        val flap = if (flying) (0.5f + 0.5f * kotlin.math.sin(wingBeat)).coerceIn(0f, 1f)
            else kotlin.math.max(0f, kotlin.math.sin(sec * 1.7f - 1.2f)).let { it * it }
        val scale = size / 48f

        c.save()
        c.translate(x, y)
        c.scale(scale * sx, scale * sy)
        c.translate(-24f, -24f)

        if (!flying) {
            // 栖枝与脚爪只用于工具栏静态栖息状态；飞行时收起脚爪并移除树枝。
            c.drawLine(9f, 39.4f, 39.5f, 39.4f, twigPaint)
            c.drawLine(15f, 39.4f, 11.5f, 42f, twigPaint)
            c.drawLine(33f, 39.4f, 36.5f, 42f, twigPaint)
            c.drawLine(20.7f, 34.8f, 20.3f, 38.7f, legPaint)
            c.drawLine(20.3f, 38.7f, 17.5f, 39.5f, legPaint)
            c.drawLine(20.3f, 38.7f, 22.6f, 39.5f, legPaint)
            c.drawLine(29.1f, 34.8f, 29.4f, 38.7f, legPaint)
            c.drawLine(29.4f, 38.7f, 26.9f, 39.5f, legPaint)
            c.drawLine(29.4f, 38.7f, 31.8f, 39.5f, legPaint)
        }

        // 尾羽分层：外侧深褐、内侧暖棕，并有细羽轴。
        tailPath.rewind()
        tailPath.moveTo(17.2f, 28.4f)
        tailPath.cubicTo(13.5f, 30.3f, 8.1f, 34.3f, 5.4f, 37.2f)
        tailPath.cubicTo(11.4f, 36.9f, 17.1f, 34.4f, 21.2f, 31.2f)
        tailPath.close()
        c.drawPath(tailPath, capPaint)
        drawFeather(c, 17.8f, 30.1f, 7.8f, 35.8f, 0.6f, featherLight)
        drawFeather(c, 18.4f, 30.8f, 10.1f, 35.6f, 0.2f, featherPaint)

        // 身体轮廓和暖灰褐色背部。
        bodyPath.rewind()
        bodyPath.moveTo(13.1f, 27.1f)
        bodyPath.cubicTo(13.1f, 20.2f, 18.3f, 15.9f, 25.5f, 16.5f)
        bodyPath.cubicTo(33.2f, 17.0f, 37.2f, 22.3f, 35.5f, 29.1f)
        bodyPath.cubicTo(34.2f, 34.6f, 28.5f, 36.7f, 22.4f, 35.1f)
        bodyPath.cubicTo(17.2f, 34.4f, 14.2f, 31.9f, 13.1f, 27.1f)
        bodyPath.close()
        bodyPaint.color = 0xFF9B6847.toInt()
        c.save()
        c.scale(1f + breathe, 1f - breathe, 24f, 27f)
        c.drawPath(bodyPath, bodyPaint)

        // 腹部浅色羽区，边缘以曲线自然融入身体。
        bellyPath.rewind()
        bellyPath.moveTo(19.2f, 25.4f)
        bellyPath.cubicTo(22.5f, 23.1f, 29.4f, 24.0f, 33.3f, 27.0f)
        bellyPath.cubicTo(33.0f, 32.8f, 28.4f, 35.3f, 23.0f, 33.7f)
        bellyPath.cubicTo(19.8f, 32.7f, 18.3f, 29.2f, 19.2f, 25.4f)
        bellyPath.close()
        c.drawPath(bellyPath, bellyPaint)

        // 翼部轻微抖动，飞羽围绕肩关节抬起。
        c.save()
        c.rotate(-flap * 13f, 23f, 23f)
        wingPath.rewind()
        wingPath.moveTo(17.0f, 22.5f)
        wingPath.cubicTo(18.1f, 17.2f, 23.0f, 16.0f, 28.4f, 19.0f)
        wingPath.cubicTo(32.4f, 21.1f, 33.6f, 25.4f, 31.1f, 29.2f)
        wingPath.cubicTo(27.7f, 31.7f, 21.0f, 30.0f, 17.0f, 22.5f)
        wingPath.close()
        c.drawPath(wingPath, wingPaint)
        // 翼覆羽逐片叠压，羽轴由深浅两层表现体积。
        drawFeather(c, 19.1f, 21.1f, 28.7f, 26.9f, -1.1f, featherLight)
        drawFeather(c, 18.5f, 23.1f, 27.2f, 28.5f, -0.6f, featherPaint)
        drawFeather(c, 20.0f, 25.2f, 25.8f, 29.1f, -0.4f, featherLight)
        drawFeather(c, 21.5f, 19.4f, 30.5f, 24.7f, -1.0f, featherPaint)
        c.restore()

        // 颈侧栗色斑与喉部黑斑（树麻雀的典型识别特征）。
        maskPath.rewind()
        maskPath.moveTo(28.8f, 22.0f)
        maskPath.cubicTo(31.7f, 22.0f, 33.6f, 24.0f, 33.1f, 27.3f)
        maskPath.cubicTo(31.8f, 29.0f, 29.8f, 29.4f, 28.1f, 27.8f)
        maskPath.close()
        c.drawPath(maskPath, darkPaint)

        // 头部独立转动，偶尔低头整理胸前羽毛。
        c.save()
        c.rotate(headTurn + if (preen) 17f else 0f, 29f, 15.4f)
        headPath.rewind()
        headPath.moveTo(21.2f, 18.5f)
        headPath.cubicTo(19.7f, 13.1f, 22.7f, 8.2f, 28.1f, 7.8f)
        headPath.cubicTo(33.2f, 7.5f, 36.2f, 11.2f, 35.3f, 16.0f)
        headPath.cubicTo(34.7f, 20.4f, 30.7f, 22.7f, 26.3f, 21.3f)
        headPath.cubicTo(24.1f, 20.9f, 22.3f, 20.0f, 21.2f, 18.5f)
        headPath.close()
        c.drawPath(headPath, headPaint)
        // 栗色头顶。
        tmpRect.set(21.4f, 7.7f, 35.4f, 15.3f)
        c.drawOval(tmpRect, capPaint)
        // 白色脸颊与黑色脸斑。
        tmpRect.set(30.2f, 14.0f, 35.0f, 19.3f)
        c.drawOval(tmpRect, bellyPaint)
        tmpRect.set(31.1f, 14.8f, 34.2f, 18.6f)
        c.drawOval(tmpRect, darkPaint)
        // 粗短锥形喙。
        beakPath.rewind()
        beakPath.moveTo(35.1f, 15.2f)
        beakPath.lineTo(41.0f, 16.9f)
        beakPath.lineTo(35.0f, 18.0f)
        beakPath.close()
        c.drawPath(beakPath, beakPaint)
        // 眼睛随眨眼压扁，保留小高光。
        val eyeH = 1.15f * (1f - blink * 0.94f).coerceAtLeast(0.06f)
        tmpRect.set(30.1f, 12.6f - eyeH, 32.5f, 12.6f + eyeH)
        c.drawOval(tmpRect, eyePaint)
        tmpRect.set(30.65f, 12.0f - blink * 0.5f, 31.35f, 12.65f)
        c.drawOval(tmpRect, shinePaint)
        // 头顶羽片纹理。
        drawFeather(c, 23.1f, 10.4f, 28.2f, 9.1f, 0.1f, featherLight)
        drawFeather(c, 25.0f, 12.0f, 30.4f, 10.7f, 0.2f, featherPaint)
        c.restore()

        // 背部细羽纹理与肩部高光。
        drawFeather(c, 17.2f, 22.0f, 23.4f, 18.2f, -0.5f, featherLight)
        drawFeather(c, 16.8f, 24.0f, 21.8f, 20.5f, -0.4f, featherPaint)
        drawFeather(c, 18.2f, 30.7f, 23.0f, 32.3f, 0.2f, featherLight)

        c.restore()
        c.restore()
    }
}
internal class PanelLogoSpring(var value: Float = 1f) {
    var target = 1f
    var velocity = 0f
    private var stiffness = 520f
    private var damping = 13f
    fun step(dt: Float) {
        var left = dt
        while (left > 0f) {
            val h = min(left,1f/240f)
            velocity += (-stiffness*(value-target)-damping*velocity)*h
            value += velocity*h
            left -= h
        }
    }
    val settled get() = abs(value-target)<0.002f && abs(velocity)<0.02f
}
internal class PanelLogoAnimation {
    val sx = PanelLogoSpring()
    val sy = PanelLogoSpring()
    private var started = -1L
    fun play() { started=SystemClock.uptimeMillis(); sy.velocity-=6f; sx.velocity+=3f }
    fun nudge() { sy.velocity-=2.5f; sx.velocity+=1.2f }
    fun progress(now: Long): Float = if (started<0L) 1f else ((now-started)/650f).coerceIn(0f,1f)
    fun update(dt: Float, now: Long): Boolean {
        sx.step(dt); sy.step(dt)
        val writing = started>=0L && now-started<650L
        if (!writing) started=-1L
        return writing || !sx.settled || !sy.settled
    }
}

@SuppressLint("ViewConstructor")
abstract class PanelView(
    context: Context,
    palette: Palette,
    protected val actions: PanelActions,
    /** 表头高度，与候选条一样高，盖上去时返回键正好在 logo 的位置。 */
    protected val headerHeight: Float,
) : View(context) {
    protected val ink = Ink(palette, resources.displayMetrics.density, resources.displayMetrics.scaledDensity)
    protected val palette get() = ink.palette

    /** 一块可滚动区域：落在 [contains] 里的拖动归它。 */
    protected class Scrollable(val state: ScrollState, val horizontal: Boolean, val contains: (Float, Float) -> Boolean)

    private val scrollables = mutableListOf<Scrollable>()
    private val headerCard = RectF()
    private val panelLogo = PanelLogoIcon()
    private val panelLogoAnimation = PanelLogoAnimation()
    private var logoLastFrame = 0L
    private var entranceAnimator: ValueAnimator? = null
    private var accessibilityTabs: Tabs? = null
    private var accessibilityFocusedId = INVALID_ACCESSIBILITY_ID
    private var hoveredAccessibilityId = INVALID_ACCESSIBILITY_ID
    private var accessibilityRightLabel: String? = null
    private val accessibilityManager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager

    /** Canvas 自绘面板的可操作区域；子类按当前布局提供，TalkBack 点击仍走原有 onTap。 */
    protected data class AccessibilityElement(
        val label: String,
        val bounds: RectF,
        val selected: Boolean = false,
        /** 非空表示真实开关状态；让 TalkBack 获得可切换控件语义，而非仅朗读按钮文字。 */
        val checked: Boolean? = null,
        val enabled: Boolean = true,
        val rangeMin: Float? = null,
        val rangeMax: Float? = null,
        val rangeCurrent: Float? = null,
        val onSetProgress: ((Float) -> Unit)? = null,
        val virtualId: Int? = null,
        val onScroll: ((Int) -> Unit)? = null,
        /** Optional non-touch alternatives for drag-only operations, exposed as named TalkBack actions. */
        val onMoveUp: (() -> Unit)? = null,
        val onMoveDown: (() -> Unit)? = null,
        /** Override the default widget role for checkable Canvas controls such as toggle/radio buttons. */
        val role: String? = null,
    )

    protected open fun accessibilityElements(): List<AccessibilityElement> = emptyList()

    private fun accessibilityElementId(index: Int, element: AccessibilityElement) = element.virtualId ?: index

    private fun accessibilityElementForId(id: Int): AccessibilityElement? =
        accessibilityElements().withIndex().firstOrNull { accessibilityElementId(it.index, it.value) == id }?.value

    /** Expose a Canvas scroll viewport as a TalkBack scroll target without changing touch gestures. */
    protected fun accessibilityScrollElement(
        label: String,
        bounds: RectF,
        state: ScrollState,
        horizontal: Boolean = false,
        virtualId: Int = 1000000,
    ): AccessibilityElement? {
        if (state.max <= 0f || bounds.isEmpty) return null
        val page = (if (horizontal) bounds.width() else bounds.height()).coerceAtLeast(ink.dp(48f)) * 0.8f
        return AccessibilityElement(
            label = label,
            bounds = RectF(bounds),
            virtualId = virtualId,
            onScroll = { direction ->
                state.stop()
                state.drag(page * direction.coerceIn(-1, 1))
            },
        )
    }

    private fun hasAccessibilityNode(id: Int): Boolean {
        val node = panelAccessibilityProvider.createAccessibilityNodeInfo(id) ?: return false
        node.recycle()
        return true
    }

    /**
     * Clear focused/hovered Canvas content nodes before replacing a dynamic list whose rows
     * reuse position-based virtual IDs. This prevents TalkBack focus from silently moving
     * to a different item after deletion or reordering; header and tab focus remain intact.
     */
    protected fun clearAccessibilityElementFocusForContentReplacement() {
        val focused = accessibilityFocusedId
        if (focused >= ELEMENT_ACCESSIBILITY_BASE) {
            accessibilityFocusedId = INVALID_ACCESSIBILITY_ID
            sendPanelAccessibilityEvent(focused, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
        }
        val hovered = hoveredAccessibilityId
        if (hovered >= ELEMENT_ACCESSIBILITY_BASE) {
            hoveredAccessibilityId = INVALID_ACCESSIBILITY_ID
            sendPanelAccessibilityEvent(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        }
    }

    protected fun notifyAccessibilityContentChanged() {
        // A panel may replace its dynamic rows while TalkBack is focused on one of them.
        // Clear stale virtual focus/hover immediately so findFocus() never points at a dead node.
        val focused = accessibilityFocusedId
        if (focused != INVALID_ACCESSIBILITY_ID && !hasAccessibilityNode(focused)) {
            accessibilityFocusedId = INVALID_ACCESSIBILITY_ID
            sendPanelAccessibilityEvent(focused, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
        }
        val hovered = hoveredAccessibilityId
        if (hovered != INVALID_ACCESSIBILITY_ID && !hasAccessibilityNode(hovered)) {
            hoveredAccessibilityId = INVALID_ACCESSIBILITY_ID
            sendPanelAccessibilityEvent(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        }
        if (isAttachedToWindow && accessibilityManager.isEnabled) {
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }
    }

    private fun accessibilityNodeIdAt(x: Float, y: Float): Int {
        val elements = accessibilityElements()
        // 滚动视口常覆盖整块内容区，先命中具体控件，避免容器遮住子节点。
        for (pass in 0..1) {
            for (index in elements.indices.reversed()) {
                val element = elements[index]
                if ((element.onScroll != null) != (pass == 1)) continue
                if (element.bounds.contains(x, y)) {
                    return ELEMENT_ACCESSIBILITY_BASE + accessibilityElementId(index, element)
                }
            }
        }
        if (hasHeader && y < headerHeight && x < ink.dp(BACK_WIDTH_DP)) return BACK_ACCESSIBILITY_ID
        if (accessibilityRightLabel != null && y < headerHeight && x > width - ink.dp(BACK_WIDTH_DP)) return RIGHT_ACCESSIBILITY_ID
        val tab = accessibilityTabs
        if (tab != null) {
            for (index in tab.labels.indices) {
                if (tab.accessibilityBounds(index)?.contains(x, y) == true) return TAB_ACCESSIBILITY_BASE + index
            }
            if (tab.accessibilityScrollable && tab.bounds.contains(x, y)) return TAB_SCROLL_ACCESSIBILITY_ID
        }
        return INVALID_ACCESSIBILITY_ID
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        if (!accessibilityManager.isTouchExplorationEnabled) return super.dispatchHoverEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val next = accessibilityNodeIdAt(event.x, event.y)
                if (next != hoveredAccessibilityId) {
                    if (hoveredAccessibilityId != INVALID_ACCESSIBILITY_ID) {
                        sendPanelAccessibilityEvent(hoveredAccessibilityId, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
                    }
                    hoveredAccessibilityId = next
                    if (next != INVALID_ACCESSIBILITY_ID) {
                        sendPanelAccessibilityEvent(next, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
                    }
                }
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                if (hoveredAccessibilityId != INVALID_ACCESSIBILITY_ID) {
                    sendPanelAccessibilityEvent(hoveredAccessibilityId, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
                    hoveredAccessibilityId = INVALID_ACCESSIBILITY_ID
                }
            }
        }
        return true
    }

    /** Canvas 表头没有真实子 View，故用虚拟节点暴露返回键和每个页签。 */
    private val panelAccessibilityProvider = object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == View.NO_ID) {
                val root = AccessibilityNodeInfo.obtain()
                root.setSource(this@PanelView)
                root.packageName = context.packageName
                root.className = this@PanelView.javaClass.name
                root.isVisibleToUser = isShown
                root.isEnabled = isEnabled
                root.isFocusable = false
                root.isClickable = false
                // Keep the virtual focus order aligned with the visible header:
                // back, tabs, optional tab-scroll action, then the trailing action.
                if (hasHeader) root.addChild(this@PanelView, BACK_ACCESSIBILITY_ID)
                accessibilityTabs?.labels?.indices?.forEach { index ->
                    if (accessibilityTabs?.accessibilityBounds(index) != null) {
                        root.addChild(this@PanelView, TAB_ACCESSIBILITY_BASE + index)
                    }
                }
                if (accessibilityTabs?.accessibilityScrollable == true) {
                    root.addChild(this@PanelView, TAB_SCROLL_ACCESSIBILITY_ID)
                }
                if (accessibilityRightLabel != null) root.addChild(this@PanelView, RIGHT_ACCESSIBILITY_ID)
                accessibilityElements().forEachIndexed { index, element ->
                    if (RectF.intersects(element.bounds, RectF(0f, 0f, width.toFloat(), height.toFloat()))) {
                        root.addChild(this@PanelView, ELEMENT_ACCESSIBILITY_BASE + accessibilityElementId(index, element))
                    }
                }
                return root
            }

            val isElement = virtualViewId >= ELEMENT_ACCESSIBILITY_BASE
            val isTabScroll = virtualViewId == TAB_SCROLL_ACCESSIBILITY_ID
            val elementIndex = virtualViewId - ELEMENT_ACCESSIBILITY_BASE
            val element = if (isElement) accessibilityElementForId(elementIndex) else null
            if (isElement && element == null) return null
            val tabIndex = virtualViewId - TAB_ACCESSIBILITY_BASE
            val isBack = virtualViewId == BACK_ACCESSIBILITY_ID
            val isRight = virtualViewId == RIGHT_ACCESSIBILITY_ID
            if (isBack && !hasHeader) return null
            if (isRight && accessibilityRightLabel == null) return null
            val tab = accessibilityTabs
            if (isTabScroll && (tab == null || !tab.accessibilityScrollable)) return null
            val label: String
            val bounds = if (isElement) {
                label = element!!.label
                Rect(element.bounds.left.toInt(), element.bounds.top.toInt(), element.bounds.right.toInt(), element.bounds.bottom.toInt())
            } else if (isBack) {
                label = "返回"
                Rect(0, 0, ink.dp(BACK_WIDTH_DP).toInt(), headerHeight.toInt())
            } else if (isRight) {
                label = accessibilityRightLabel ?: return null
                Rect((width - ink.dp(BACK_WIDTH_DP)).toInt(), 0, width, headerHeight.toInt())
            } else if (isTabScroll) {
                label = tab!!.accessibilityScrollLabel
                Rect(tab.bounds.left.toInt(), tab.bounds.top.toInt(), tab.bounds.right.toInt(), tab.bounds.bottom.toInt())
            } else {
                if (tab == null || tabIndex !in tab.labels.indices) return null
                label = tab.labels[tabIndex]
                val rect = tab.accessibilityBounds(tabIndex) ?: return null
                Rect(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt())
            }
            val visibleBounds = Rect(bounds)
            if (isElement && !visibleBounds.intersect(0, 0, width, height)) return null
            val node = AccessibilityNodeInfo.obtain()
            node.setSource(this@PanelView, virtualViewId)
            node.setParent(this@PanelView)
            node.packageName = context.packageName
            node.className = when {
                isTabScroll && tab?.accessibilityScrollLabel?.contains("横向") == true -> "android.widget.HorizontalScrollView"
                isTabScroll -> "android.widget.ScrollView"
                isElement && element!!.role != null -> element!!.role!!
                isElement && element!!.onScroll != null -> "android.widget.ScrollView"
                isElement && element!!.rangeMin != null -> "android.widget.SeekBar"
                isElement && element!!.checked != null -> "android.widget.Switch"
                isBack || isRight || isElement -> "android.widget.Button"
                else -> "android.widget.TabWidget"
            }
            node.text = label
            node.contentDescription = if (isBack) "返回上一级面板" else label
            node.isEnabled = isEnabled && (!isElement || element!!.enabled)
            node.isVisibleToUser = isShown
            node.isFocusable = true
            node.isClickable = isEnabled && !isTabScroll && (!isElement || (element!!.enabled && element.rangeMin == null && element.onScroll == null))
            node.isScrollable = node.isEnabled && (isTabScroll || (isElement && element!!.onScroll != null))
            if (node.isEnabled && (isTabScroll || (isElement && element!!.onScroll != null))) {
                node.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                node.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            }
            if (isElement && element!!.rangeMin != null) {
                node.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
                    AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT,
                    element.rangeMin!!,
                    element.rangeMax ?: element.rangeMin!!,
                    element.rangeCurrent ?: element.rangeMin!!,
                )
                if (node.isEnabled) {
                    node.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
                    node.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    node.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                }
            }
            node.isSelected = if (isElement) element!!.selected else !isBack && !isRight && tab?.selected == tabIndex
            if (isElement && element!!.checked != null) {
                node.isCheckable = true
                node.isChecked = element!!.checked == true
            }
            node.isAccessibilityFocused = accessibilityFocusedId == virtualViewId
            node.setBoundsInParent(visibleBounds)
            val screen = Rect(visibleBounds)
            val location = IntArray(2)
            getLocationOnScreen(location)
            screen.offset(location[0], location[1])
            node.setBoundsInScreen(screen)
            if (node.isClickable) node.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (isElement && element!!.enabled) {
                element!!.onMoveUp?.let {
                    node.addAction(AccessibilityNodeInfo.AccessibilityAction(ACTION_MOVE_UP, "上移一位"))
                }
                element!!.onMoveDown?.let {
                    node.addAction(AccessibilityNodeInfo.AccessibilityAction(ACTION_MOVE_DOWN, "下移一位"))
                }
            }
            node.addAction(if (accessibilityFocusedId == virtualViewId)
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS
            else AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
            return node
        }

        override fun findFocus(focus: Int): AccessibilityNodeInfo? {
            if (focus != AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) return null
            val focusedId = accessibilityFocusedId
            if (focusedId == INVALID_ACCESSIBILITY_ID) return null
            return createAccessibilityNodeInfo(focusedId)
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (action == ACTION_MOVE_UP || action == ACTION_MOVE_DOWN) {
                if (!isEnabled || virtualViewId < ELEMENT_ACCESSIBILITY_BASE) return false
                val item = accessibilityElementForId(virtualViewId - ELEMENT_ACCESSIBILITY_BASE) ?: return false
                if (!item.enabled) return false
                val operation = if (action == ACTION_MOVE_UP) item.onMoveUp else item.onMoveDown
                operation ?: return false
                operation.invoke()
                sendPanelAccessibilityEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_SELECTED)
                notifyAccessibilityContentChanged()
                invalidate()
                return true
            }
            when (action) {
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                    if (!hasAccessibilityNode(virtualViewId)) return false
                    if (accessibilityFocusedId == virtualViewId) return true
                    val previous = accessibilityFocusedId
                    accessibilityFocusedId = virtualViewId
                    if (previous != INVALID_ACCESSIBILITY_ID) {
                        sendPanelAccessibilityEvent(previous, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    }
                    sendPanelAccessibilityEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                    invalidate()
                    return true
                }
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                    if (accessibilityFocusedId != virtualViewId) return false
                    accessibilityFocusedId = INVALID_ACCESSIBILITY_ID
                    sendPanelAccessibilityEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    invalidate()
                    return true
                }
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                    if (virtualViewId == TAB_SCROLL_ACCESSIBILITY_ID) {
                        if (!isEnabled) return false
                        val tabs = accessibilityTabs ?: return false
                        if (!tabs.accessibilityScrollable) return false
                        tabs.accessibilityScroll(if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1)
                        sendPanelAccessibilityEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_SCROLLED)
                        notifyAccessibilityContentChanged()
                        invalidate()
                        return true
                    }
                    if (virtualViewId < ELEMENT_ACCESSIBILITY_BASE) return false
                    val item = accessibilityElementForId(virtualViewId - ELEMENT_ACCESSIBILITY_BASE) ?: return false
                    if (!isEnabled || !item.enabled) return false
                    if (item.onScroll != null) {
                        item.onScroll.invoke(if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1)
                        sendPanelAccessibilityEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_SCROLLED)
                        notifyAccessibilityContentChanged()
                        invalidate()
                        return true
                    }
                    val setter = item.onSetProgress ?: return false
                    val min = item.rangeMin ?: return false
                    val max = item.rangeMax ?: return false
                    val current = item.rangeCurrent ?: min
                    val next = when (action) {
                        AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id ->
                            arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, current) ?: current
                        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> current + (max - min) / 20f
                        else -> current - (max - min) / 20f
                    }.coerceIn(min, max)
                    setter(next)
                    sendPanelAccessibilityEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_SELECTED)
                    notifyAccessibilityContentChanged()
                    invalidate()
                    return true
                }
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    if (!isEnabled) return false
                    when {
                        virtualViewId == BACK_ACCESSIBILITY_ID && hasHeader -> onBack()
                        virtualViewId == RIGHT_ACCESSIBILITY_ID && accessibilityRightLabel != null ->
                            onTap(width - ink.dp(BACK_WIDTH_DP) / 2f, headerHeight / 2f)
                        virtualViewId >= ELEMENT_ACCESSIBILITY_BASE -> {
                            val item = accessibilityElementForId(virtualViewId - ELEMENT_ACCESSIBILITY_BASE) ?: return false
                            if (!item.enabled || item.rangeMin != null || item.onScroll != null) return false
                            val visible = Rect(item.bounds.left.toInt(), item.bounds.top.toInt(), item.bounds.right.toInt(), item.bounds.bottom.toInt())
                            if (!visible.intersect(0, 0, width, height)) return false
                            onTap(visible.exactCenterX(), visible.exactCenterY())
                        }
                        else -> {
                            val index = virtualViewId - TAB_ACCESSIBILITY_BASE
                            val tab = accessibilityTabs ?: return false
                            val rect = tab.accessibilityBounds(index) ?: return false
                            onTap(rect.centerX(), rect.centerY())
                        }
                    }
                    sendPanelAccessibilityEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                    notifyAccessibilityContentChanged()
                    invalidate()
                    return true
                }
            }
            return false
        }
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = panelAccessibilityProvider

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        // Mirror the provider root order so framework and virtual-tree queries agree.
        if (hasHeader) info.addChild(this, BACK_ACCESSIBILITY_ID)
        accessibilityTabs?.labels?.indices?.forEach { index ->
            if (accessibilityTabs?.accessibilityBounds(index) != null) {
                info.addChild(this, TAB_ACCESSIBILITY_BASE + index)
            }
        }
        if (accessibilityTabs?.accessibilityScrollable == true) info.addChild(this, TAB_SCROLL_ACCESSIBILITY_ID)
        if (accessibilityRightLabel != null) info.addChild(this, RIGHT_ACCESSIBILITY_ID)
        accessibilityElements().forEachIndexed { index, element ->
            if (RectF.intersects(element.bounds, RectF(0f, 0f, width.toFloat(), height.toFloat()))) {
                info.addChild(this, ELEMENT_ACCESSIBILITY_BASE + accessibilityElementId(index, element))
            }
        }
    }

    private fun sendPanelAccessibilityEvent(id: Int, type: Int) {
        // Focus-cleared/hover-exit can arrive after a dynamic item has been removed.
        // Still dispatch the lifecycle event, and recycle it if the parent declines it.
        val node = panelAccessibilityProvider.createAccessibilityNodeInfo(id)
        val event = AccessibilityEvent.obtain(type)
        event.packageName = context.packageName
        event.className = node?.className ?: this@PanelView.javaClass.name
        event.setSource(this, id)
        node?.text?.let(event.text::add)
        val accepted = parent?.requestSendAccessibilityEvent(this, event) == true
        if (!accepted) event.recycle()
        node?.recycle()
    }

    protected var animatedBackgroundEnabled: Boolean = false
        private set
    private var dragging: Scrollable? = null
    private var scrollGestureMoved = false

    protected fun scrollable(
        horizontal: Boolean,
        friction: Float = 0.015f,
        elastic: Boolean = false,
        toolbarMotion: Boolean = false,
        contains: (Float, Float) -> Boolean,
    ): ScrollState {
        val state = ScrollState(context, friction, elastic, toolbarMotion) { postInvalidateOnAnimation() }
        scrollables += Scrollable(state, horizontal, contains)
        return state
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            // 只取消手指实际按中的滚动区域；点到其他位置不能中断列表自己的惯性/回弹。
            dragging = scrollables.firstOrNull { it.contains(e.x, e.y) }
            scrollGestureMoved = false
            dragging?.state?.beginDrag()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            val target = dragging ?: return false
            target.state.drag(if (target.horizontal) dx else dy)
            scrollGestureMoved = true
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            // 由 onTouchEvent 的 VelocityTracker 统一提交速度，避免 GestureDetector 的速度与拖动累计方向不一致。
            return dragging != null
        }

        override fun onLongPress(e: MotionEvent) {
            dragging = null
            onHold(e.x, e.y, e.rawX)
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            Haptics.tap(context)
            if (hasHeader && e.y < headerHeight && e.x < ink.dp(BACK_WIDTH_DP)) onBack() else onTap(e.x, e.y)
            invalidate()
            return true
        }
    })

    /** 有没有表头；没有的（符号面板）左上角不当返回键。 */
    protected open val hasHeader = true

    /** 长按（没拖动）；之后这根手指的移动与抬起由子类在 [onTouchEvent] 里接着收。 */
    protected open fun onHold(x: Float, y: Float, rawX: Float) = Unit

    /** 点了表头的返回：缺省回键盘，从别的面板进来的可以回那个面板。 */
    protected open fun onBack() = actions.closePanel()

    /** 点在返回键以外的地方。 */
    protected abstract fun onTap(x: Float, y: Float)

    /** 动态键盘背景开启时，面板底层必须透出根视图的动态背景。 */
    fun useAnimatedBackground(enabled: Boolean) {
        animatedBackgroundEnabled = enabled
        setBackgroundColor(if (enabled) Color.TRANSPARENT else palette.board)
        invalidate()
    }

    init {
        setBackgroundColor(palette.board)
    }

    /**
     * A panel can be replaced while TalkBack is focused on one of its virtual controls.
     * Stop inertial scrolling and close virtual focus/hover before the view leaves its
     * accessibility tree, so a detached panel cannot retain stale interaction state.
     */
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        entranceAnimator?.cancel()
        panelLogoAnimation.play()
        logoLastFrame = 0L
        alpha = 0.96f
        translationY = ink.dp(4f)
        scaleX = 0.99f
        scaleY = 0.99f
        entranceAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 270L
            interpolator = OvershootInterpolator(0.68f)
            addUpdateListener { animator ->
                val p = animator.animatedValue as Float
                alpha = 0.96f + 0.04f * p.coerceIn(0f, 1f)
                translationY = ink.dp(4f) * (1f - p)
                val scale = 0.99f + 0.01f * p
                scaleX = scale
                scaleY = scale
                if (p >= 1f) entranceAnimator = null
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        entranceAnimator?.cancel()
        entranceAnimator = null
        alpha = 1f
        translationY = 0f
        scaleX = 1f
        scaleY = 1f
        scrollables.forEach { it.state.stop() }
        dragging = null

        val focused = accessibilityFocusedId
        accessibilityFocusedId = INVALID_ACCESSIBILITY_ID
        if (focused != INVALID_ACCESSIBILITY_ID) {
            sendPanelAccessibilityEvent(focused, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
        }

        val hovered = hoveredAccessibilityId
        hoveredAccessibilityId = INVALID_ACCESSIBILITY_ID
        if (hovered != INVALID_ACCESSIBILITY_ID) {
            sendPanelAccessibilityEvent(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        }

        super.onDetachedFromWindow()
    }

    override fun computeScroll() {
        var moving = false
        for (scrollable in scrollables) moving = scrollable.state.compute() || moving
        if (moving) postInvalidateOnAnimation()
    }

    private var scrollVelocityTracker: VelocityTracker? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (hasHeader && event.y < headerHeight && event.x < ink.dp(BACK_WIDTH_DP)) {
                    panelLogoAnimation.play()
                    invalidate()
                }
                scrollVelocityTracker?.recycle()
                scrollVelocityTracker = VelocityTracker.obtain()
                scrollVelocityTracker?.addMovement(event)
            }
            MotionEvent.ACTION_MOVE -> scrollVelocityTracker?.addMovement(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> scrollVelocityTracker?.addMovement(event)
        }
        val handled = gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val target = dragging
            if (target != null) {
                val velocity = if (scrollGestureMoved) {
                    scrollVelocityTracker?.computeCurrentVelocity(1000)
                    if (target.horizontal) scrollVelocityTracker?.xVelocity ?: 0f
                    else scrollVelocityTracker?.yVelocity ?: 0f
                } else 0f
                target.state.fling(velocity)
            }
            notifyAccessibilityContentChanged()
            dragging = null
            scrollGestureMoved = false
            scrollVelocityTracker?.recycle()
            scrollVelocityTracker = null
        } else if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            dragging?.state?.fling(0f)
            notifyAccessibilityContentChanged()
            dragging = null
            scrollGestureMoved = false
            scrollVelocityTracker?.recycle()
            scrollVelocityTracker = null
        }
        return handled
    }

    /**
     * 表头：与工具栏同样浮起的圆角卡片，和下面的内容分出层次；左边返回（编辑类面板换成品牌色的 [leftIcon]，如完成的对勾），[rightIcon] 画在右边一格
     * （点它由子类在 [onTap] 里认 [isRightIcon]）。
     */
    protected fun drawHeader(
        canvas: Canvas,
        tabs: Tabs?,
        rightIcon: PanelIcons.Icon? = null,
        leftIcon: PanelIcons.Icon = PanelIcons.Icon.BACK,
        immersive: Boolean = false,
    ) {
        accessibilityRightLabel = rightIcon?.let { icon ->
            when (icon) {
                PanelIcons.Icon.PLUS -> "添加或新建"
                PanelIcons.Icon.TRASH -> "清空或删除"
                PanelIcons.Icon.SETTINGS -> "设置"
                PanelIcons.Icon.COPY -> "复制"
                PanelIcons.Icon.CLEAR -> "清空"
                PanelIcons.Icon.CHECK -> "完成"
                PanelIcons.Icon.PEN -> "编辑"
                PanelIcons.Icon.CLOSE -> "关闭"
                PanelIcons.Icon.SEARCH -> "搜索"
                else -> "更多操作"
            }
        }
        val inset = ink.dp(6f)
        headerCard.set(inset, inset, width - inset, headerHeight - ink.dp(4f))
        headerCard.offset(0f, ink.density)
        if (!immersive && !animatedBackgroundEnabled) {
            ink.round(canvas, headerCard, 14f, palette.keyShadow)
            headerCard.offset(0f, -ink.density)
            ink.round(canvas, headerCard, 14f, palette.surface)
        }
        val cy = headerCard.centerY()
        if (leftIcon == PanelIcons.Icon.BACK) {
            val now = SystemClock.uptimeMillis()
            val dt = if (logoLastFrame == 0L) 0.016f else min((now-logoLastFrame)/1000f,0.032f)
            logoLastFrame = now
            val logoSize = ink.dp(30f)
            panelLogo.draw(canvas, ink.dp(29f), cy, logoSize, panelLogoAnimation.progress(now), panelLogoAnimation.sx.value, panelLogoAnimation.sy.value)
            if (!panelLogoAnimation.update(dt,now)) logoLastFrame = 0L
            // 与候选栏共用麻雀动作时间轴，保持眨眼、呼吸和转头持续同步。
            postInvalidateOnAnimation()
        } else ink.icon(canvas, leftIcon, ink.dp(BACK_WIDTH_DP) / 2, cy, 24f, palette.brand)
        tabs?.let {
            it.setBounds(ink.dp(BACK_WIDTH_DP), headerCard.top, width - ink.dp(BACK_WIDTH_DP), headerCard.bottom)
            accessibilityTabs = it
            it.draw(canvas)
        } ?: run { accessibilityTabs = null }
        rightIcon?.let { ink.icon(canvas, it, width - ink.dp(BACK_WIDTH_DP) / 2, cy, 24f, palette.gloss) }
    }

    protected fun isRightIcon(x: Float, y: Float) = y < headerHeight && x > width - ink.dp(BACK_WIDTH_DP)

    protected companion object {
        const val BACK_WIDTH_DP = 56f
        private const val BACK_ACCESSIBILITY_ID = 1
        private const val RIGHT_ACCESSIBILITY_ID = 2
        private const val TAB_ACCESSIBILITY_BASE = 1000
        private const val TAB_SCROLL_ACCESSIBILITY_ID = 3
        private const val ELEMENT_ACCESSIBILITY_BASE = 20000
        private const val ACTION_MOVE_UP = 0x010F0001
        private const val ACTION_MOVE_DOWN = 0x010F0002
        private const val INVALID_ACCESSIBILITY_ID = -1
    }
}
