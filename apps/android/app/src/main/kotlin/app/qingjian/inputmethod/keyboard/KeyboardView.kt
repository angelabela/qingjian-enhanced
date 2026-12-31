package app.qingjian.inputmethod.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.view.View
import app.qingjian.inputmethod.R
import app.qingjian.inputmethod.keyboard.layout.Key
import app.qingjian.inputmethod.keyboard.layout.KeySlot
import app.qingjian.inputmethod.keyboard.layout.KeyboardMetrics
import app.qingjian.inputmethod.keyboard.paint.KeyPainter
import app.qingjian.inputmethod.popup.ChoicePopup
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.theme.Palette
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * 自绘键盘。多指各自跟踪（快打时前一指没抬后一指已落），抬起时出键；退格长按连发；
 * 九宫格的数字键长按弹气泡选字母 / 数字；开着「上滑输入」时在键上往上一划出长按的那一项（键面角标或数字）；
 * 全键盘拼音与英文键盘开着「滑行输入」时，落在字母键上的手指挪开够远就是滑行（[SwipeTrail]）。
 * 顶排的按键气泡要画到候选条上，父容器得关 clipChildren。
 */
@SuppressLint("ViewConstructor")
class KeyboardView(
    context: Context,
    private val palette: Palette,
    private var settings: Settings,
    private val listener: Listener,
    private var transparentBackground: Boolean = settings.keyboardBackgroundEffect,
    keyBackgroundAlpha: Float = 1f,
    keyBackgroundFrosted: Boolean = false,
    keyMarqueeEnabled: Boolean = false,
) : View(context) {
    enum class EditShortcut { SELECT_ALL, CUT, COPY, PASTE }

    interface Listener {
        fun onKey(key: Key)

        /** 空格键向下滑：打开剪贴板面板。 */
        fun onOpenClipboard()
        fun onEditShortcut(action: EditShortcut)
        fun onGestureAction(action: Settings.GestureAction)

        /** 长按气泡里选了一项（字母、数字或符号）。 */
        fun onKeyChoice(text: String)

        /** 长按中英键选了第 [index] 种语言（[languageChoices] 的下标）。 */
        fun onLanguageChoice(index: Int)

        /** 长按空格左右滑：光标挪 [steps] 格，负数往左。 */
        fun onCursorMove(steps: Int)

        /** 无拼音但有候选时，空格左右滑动用于预选候选。 */
        fun onCandidateSwipeStart(): Boolean
        fun onCandidateSwipe(steps: Int)
        fun onCandidateSwipeEnd(commit: Boolean)

        /** 九宫格拼音列里点了一项。 */
        fun onSideItem(item: String)

        /** 按住空格不动到点（开着「长按空格说话」）：开始说话，返回开没开起来；没开起来照旧进挪光标。 */
        fun onVoiceHold(): Boolean

        /** 按着空格说话时手指挪到了屏幕上 ([screenX], [screenY])：语音面板按它亮起撤回或发送。 */
        fun onVoiceDrag(screenX: Float, screenY: Float)

        /** 按着空格说话的手指抬起（松在哪块上由语音面板定）；[cancel] 是手指被系统收走。 */
        fun onVoiceRelease(cancel: Boolean)

        /** 滑完一笔：[input] 是轨迹与各字母键几何的 JSON，交 Rust 解码。 */
        fun onSwipe(input: String)

        /** 新字符开始书写：取消上一个候选的自动提交。 */
        fun onHandwritingStarted() {}

        /** 手写找字：整段笔迹序列化后在抬手时提交，识别必须在后台线程进行。 */
        fun onHandwriting(strokesJson: String)

        /** 删除键按下（在它删字之前）：上划清空的撤销要记下这一刻光标前的文字。 */
        /** 返回 true 表示本次删除键按压已用于取消 AI，整个按压周期都不执行删除或连删。 */
        fun onBackspaceDown(): Boolean

        /** 在删除键上往上一划：清空整个输入框。 */
        fun onClearAll()

        /** 删除键下滑：只清空光标前面的内容，不影响光标后面的文字。 */
        fun onClearBeforeCursor()
    }

    private val metrics = KeyboardMetrics(
        resources.displayMetrics.density,
        settings.heightPercent,
        resources.displayMetrics.scaledDensity / resources.displayMetrics.density,
        settings.keyFontSize / 20f,
    )
    private val keyEffectPrefs = context.getSharedPreferences("dynamic_background", Context.MODE_PRIVATE)
    /** InputPanel 连接飘雪 View；每次实际发键时触发一阵微风。 */
    var snowfallGust: (() -> Unit)? = null
    /** 圣诞树主题接收实际按键中心坐标，用于点亮邻近彩灯与触发火花。 */
    var christmasKeyEffect: ((Float, Float) -> Unit)? = null
    private fun dispatchKey(key: Key) { snowfallGust?.invoke(); listener.onKey(key) }
    private val keyEffectsMasterEnabled get() = keyEffectPrefs.getBoolean("keyboard_key_effects_master", true)
    private val themeShowcaseFx = ThemeShowcaseFx(metrics.density)
    // BlockKeyboardView 原版上窄下宽的键帽透视；每个键按其实际 bounds 做四点映射，保留原生触摸布局。
    private val blockThemePerspective = Matrix()
    private val blockThemePerspectiveSrc = FloatArray(8)
    private val blockThemePerspectiveDst = FloatArray(8)
    /** Block 主题原版按下渐进与松手弹簧回弹的每键时间状态。 */
    private class BlockThemePressMotion(var downAt: Long = 0L, var upAt: Long = -10_000L)
    private val blockThemePressMotions = java.util.IdentityHashMap<KeySlot, BlockThemePressMotion>()
    private val backgroundHalo = BackgroundHalo(metrics.density)
    private val backgroundHaloDirty = Rect()
    @Volatile private var keyImageLoadSequence = 0
    private var loadedKeyImage: Bitmap? = null
    /** 仅在自定义键背景 URI 变化时重新解码；调色/动画等其他参数切换复用已加载位图。 */
    private var lastLoadedKeyImageUri: String? = null
    private val borderColors = intArrayOf(0, 0xFF5B8CFF.toInt(), 0xFF28D7C5.toInt(), 0xFFFFB45B.toInt(), 0xFFFF6B9A.toInt())
    private val backgroundColors = intArrayOf(0, 0x403B82F6, 0x4030CDB8, 0x40FFB45B, 0x40A78BFA)
    private val borderColor = keyEffectPrefs.getInt("keyboard_key_border_color", 0).takeIf { it != 0 }
        ?: borderColors[keyEffectPrefs.getInt("keyboard_key_border_index", 0).coerceIn(0, borderColors.lastIndex)]
    private val backgroundColor = keyEffectPrefs.getInt("keyboard_key_background_color", 0).takeIf { it != 0 }
        ?: backgroundColors[keyEffectPrefs.getInt("keyboard_key_background_index", 0).coerceIn(0, backgroundColors.lastIndex)]
    private var activeKeyBackgroundColor = backgroundColor
    private var activeKeyBackgroundAlpha = keyBackgroundAlpha.coerceIn(0f, 1f)
    private var activeKeyBackgroundFrosted = keyBackgroundFrosted
    private var renderedKeySurfaceAlpha = Float.NaN
    private val painter = KeyPainter(
        palette, metrics, settings.keyFontSize / 20f, settings.keySkin, settings.keyboardFontWeight,
        keyBackgroundAlpha, keyBackgroundFrosted, settings.keyboardTextPreset,
        borderColor,
        backgroundColor,
        settings.keyboardTextColor,
        scaledDensity = resources.displayMetrics.scaledDensity,
    )
    private var marqueeEnabled = false
    private val side = SideColumn(metrics.density) { item ->
        listener.onSideItem(item)
    }

    private var rows: List<List<Key>> = emptyList()
    private var slots: List<KeySlot> = emptyList()
    private val pressed = HashMap<Int, KeySlot>()
    private val touchAccuracy = TouchAccuracyLearner(context)
    private val accuracyDownPoints = HashMap<Int, Pair<Float, Float>>()
    private class MotionSpring(var value: Float = 0f, var target: Float = 0f) {
        var velocity = 0f
        var damping = 22f
        fun step(dt: Float, stiffness: Float = 320f) {
            velocity += (-stiffness * (value - target) - damping * velocity) * dt
            value += velocity * dt
        }
        val settled: Boolean get() = abs(value - target) < 0.002f && abs(velocity) < 0.01f
    }
    private class FloatingKeyMotion {
        val ox = MotionSpring()
        val oy = MotionSpring()
        val scale = MotionSpring(1f, 1f)
    }
    private val floatingKeyMotions = java.util.IdentityHashMap<KeySlot, FloatingKeyMotion>()
    private var floatingLastFrame = 0L
    // 弹簧卡通仅做键帽挤压、拉伸和回弹，不加载任何卡通角色素材。
    private val cartoonKeyMotions = java.util.IdentityHashMap<KeySlot, CartoonKeyMotion>()
    private val styleOnePressMotions = java.util.IdentityHashMap<KeySlot, CartoonSpring>()
    private var styleOneLastFrame = 0L
    private val cartoonDrawSlotBuffer = ArrayList<KeySlot>()
    private var cartoonLastFrame = 0L
    private val keyClickBurst = BurstFx(resources.displayMetrics.density, capacity = 64)
    private var burstLastFrame = 0L
    private var sideLastFrame = 0L
    private val jellyKeyMotions = java.util.IdentityHashMap<KeySlot, JellyKeyMotion>()
    // 滑动拉伸只作用于键帽绘制矩阵；不改变键位 bounds 和触摸命中。
    private val keyStretchMotions = java.util.IdentityHashMap<KeySlot, KeyStretchMotion>()
    private data class KeyStretchTouch(val startX: Float, val startY: Float)
    private val keyStretchTouches = HashMap<Int, KeyStretchTouch>()
    private var keyStretchLastFrame = 0L
    private val dropKeyMotions = java.util.IdentityHashMap<KeySlot, KeyDropMotion>()
    private var dropLastFrame = 0L
    private var waterSurface = WaterSurface(resources.displayMetrics.density)
    private val waterPointerKeys = HashMap<Int, Int>()
    private var waterLastFrame = 0L
    // 萤火虫是独立粒子层，不读取其他键帽效果状态。
    private val fireflyField = FireflyKeyboard(resources.displayMetrics.density)
    // 植物与花朵独立开关；顶部草丛绘制在键帽后，底部草丛绘制在键帽前。
    private val plantField = PlantField(resources.displayMetrics.density)
    private val butterflyField = ButterflyField(resources.displayMetrics.density, 4).also { it.plants = plantField }
    private var plantLastFrame = 0L
    private data class GardenEcoRuntime(val persistence: RecordPersistence, val ecosystem: Ecosystem)
    private val gardenEcoRuntime by lazy(LazyThreadSafetyMode.NONE) {
        val book = RecordBook()
        val persistence = RecordPersistence(book, LocalRecordStore(context))
        persistence.start()
        val identity = LocalIdentity(context)
        val ecosystem = Ecosystem(book, ownerId = { identity.userId })
        ecosystem.start()
        GardenEcoRuntime(persistence, ecosystem)
    }
    // 蚂蚁与蜈蚣独立于萤火虫层，关闭时只淡出自身。
    private val critterDp = resources.displayMetrics.density
    private var critterAntCountApplied = keyEffectPrefs.getInt("keyboard_key_critter_ant_count", 5).coerceIn(1, 24)
    private var geckoCreature = Gecko(critterDp)
    private var mantisCreature = Mantis(critterDp)
    private var beeCreature = Bee(critterDp).also { it.plants = plantField }
    private var critterField = CritterField(critterDp, critterAntCountApplied).apply { autoArea = false; plants = plantField; addCreature(geckoCreature); addCreature(mantisCreature); addCreature(beeCreature); attachEcosystem(gardenEcoRuntime.ecosystem) }
    private var critterPresetApplied = ""
    private val extraCentipedeFields = Array(2) { CritterField(critterDp, 0).apply { autoArea = false; plants = plantField } }
    private var critterLastFrame = 0L
    private var fireflyLastFrame = 0L
    private var fireflyWasEnabled = false
    private var fireflyOverlayInvalidate: (() -> Unit)? = null
    private var spiderOverlayInvalidate: (() -> Unit)? = null
    private var spiderOverlayOffsetX = 0f
    private var spiderOverlayOffsetY = 0f
    private var spiderOverlayWidth = 0
    private var spiderOverlayHeight = 0
    private var fireflyOverlayOffsetX = 0f
    private var fireflyOverlayOffsetY = 0f
    private var fireflyOverlayWidth = 0
    private var fireflyOverlayHeight = 0
    private val neonKeyStates = java.util.IdentityHashMap<KeySlot, NeonState>()
    private val neonPainter = NeonPainter(resources.displayMetrics.density)
    private val comboState = ComboState()
    private val neonSparks = NeonSparks(resources.displayMetrics.density)
    private var neonLastFrame = 0L
    private var jellyLastFrame = 0L
    private var jellyBreathingEnabled = true
    private val jellyDp = resources.displayMetrics.density


    /** 根据所有当前按下的键重新叠加排斥目标，支持快速多点触控。 */
    private fun updateFloatingTargets() {
        if (!keyEffectsMasterEnabled || !keyEffectPrefs.getBoolean("keyboard_key_simulated_float", false)) return
        val active = pressed.values.distinct()
        val push = metrics.density * 10f
        val range = metrics.density * 140f
        val damping = if (active.isEmpty()) 14f else 22f
        for (slot in slots) {
            val motion = floatingKeyMotions.getOrPut(slot) { FloatingKeyMotion() }
            motion.ox.damping = damping
            motion.oy.damping = damping
            motion.scale.damping = damping
            if (active.any { it === slot }) {
                motion.ox.target = 0f
                motion.oy.target = 0f
                motion.scale.target = 1.2f
                continue
            }
            var targetX = 0f
            var targetY = 0f
            var targetScale = 1f
            for (downSlot in active) {
                val dx = slot.bounds.centerX() - downSlot.bounds.centerX()
                val dy = slot.bounds.centerY() - downSlot.bounds.centerY()
                val distance = hypot(dx, dy)
                if (distance >= range || distance < 1f) continue
                val factor = 1f - distance / range
                targetX += dx / distance * push * factor
                targetY += dy / distance * push * factor
                targetScale = min(targetScale, 1f - 0.04f * factor)
            }
            // 不让边缘键被推出 View 的可绘制区域。
            motion.ox.target = targetX.coerceIn(-slot.bounds.left, width - slot.bounds.right)
            motion.oy.target = targetY.coerceIn(-slot.bounds.top, height - slot.bounds.bottom)
            motion.scale.target = targetScale
        }
        postInvalidateOnAnimation()
    }

    private data class PressGlowState(val slot: KeySlot, var releasedAt: Long = 0L)
    private val pressGlowStates = HashMap<Int, PressGlowState>()
    private data class ActiveWaveKey(
        val slot: KeySlot,
        val pointerId: Int,
        val wave: WaveKey,
    )
    private var activeWaveKey: ActiveWaveKey? = null
    private var lastWaveFrame = 0L

    private fun stopWaveAnimations() {
        activeWaveKey = null
        lastWaveFrame = 0L
    }
    private val pressGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun emitKeyClickBurst(x: Float, y: Float) {
        if (!keyEffectsMasterEnabled || !keyEffectPrefs.getBoolean("keyboard_key_click_burst", false)) return
        val shape = when (keyEffectPrefs.getInt("keyboard_key_click_burst_shape", 0).coerceIn(0, 4)) {
            1 -> BurstShape.HEART
            2 -> BurstShape.PETAL
            3 -> BurstShape.SNOWFLAKE
            4 -> BurstShape.NOTE
            else -> BurstShape.STAR
        }
        keyClickBurst.shape = shape
        keyClickBurst.notePalette = keyEffectPrefs.getInt("keyboard_key_click_burst_note_palette", 0).coerceIn(0, 3)
        keyClickBurst.enabled = true
        keyClickBurst.emit(x, y, count = 6, shapeOverride = shape, centerDeg = -90f, spreadDeg = 360f, power = 0.78f)
        burstLastFrame = 0L
        postInvalidateOnAnimation()
    }

    private fun releasePressed(pointer: Int): KeySlot? {
        pressGlowStates[pointer]?.let { state ->
            if (state.releasedAt == 0L) state.releasedAt = android.os.SystemClock.uptimeMillis()
        }
        val released = pressed.remove(pointer)
        if (released != null) {
            if (keyEffectPrefs.getInt("keyboard_key_visual_style", 0) == 11) {
                blockThemePressMotions.getOrPut(released) { BlockThemePressMotion() }.upAt =
                    android.view.animation.AnimationUtils.currentAnimationTimeMillis()
            }
            val style = if (keyEffectsMasterEnabled) keyEffectPrefs.getInt("keyboard_key_visual_style", 0) else 0
            val fxIndex = slots.indexOf(released)
            if (style in 8..10 && fxIndex >= 0) { themeShowcaseFx.onKeyUp(style, fxIndex); postInvalidateOnAnimation() }
            cartoonKeyMotions[released]?.up()
            styleOnePressMotions[released]?.target = 0f
            jellyKeyMotions[released]?.up()
            neonKeyStates[released]?.up()
            if (neonKeyStates.containsKey(released)) postInvalidateOnAnimation()
            updateFloatingTargets()
        }
        keyStretchTouches.remove(pointer)
        if (released != null && pressed.values.none { it === released }) {
            keyStretchMotions[released]?.release()
            postInvalidateOnAnimation()
        }
        if (pressed.isEmpty()) fireflyField.onUp()
        return released
    }

    private val timer = Handler(Looper.getMainLooper())
    private val fireflySkinTick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            val mode = SkinMode.of(keyEffectPrefs.getString("keyboard_key_firefly_skin_mode", "AUTO"))
            fireflyField.setSkin(DayPhase.resolve(mode))
            invalidate()
            fireflyOverlayInvalidate?.invoke()
            timer.postDelayed(this, 60_000L)
        }
    }
    private var backspaceRepeatStarted = false
    private var backspacePressConsumed = false
    private val repeatBackspace = object : Runnable {
        override fun run() {
            if (backspacePressConsumed) return
            // 先等住手势判定窗口：点按在抬手时删一次，上滑则不会先误删一个字。
            backspaceRepeatStarted = true
            listener.onKey(Key.Backspace)
            timer.postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    private val choicePopup = ChoicePopup(this, palette)
    private var choiceItems: List<String> = emptyList()

    /** 气泡是哪个键弹的：中英键选的是语言，不上屏。 */
    private var choiceKey: Key? = null
    private val screenLocation = IntArray(2)

    private val accessibilityManager =
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    private var accessibilityFocusedKey = -1
    private var accessibilityFocusedSideItem = -1
    private var accessibilityFocusedSideScroll = false
    private var hoveredAccessibilityKey = -1

    /**
     * 键盘是 Canvas 自绘，必须显式暴露每个键的虚拟节点；不改动原有触摸/滑动分发。
     * TalkBack 点击虚拟键时只执行普通点按，不伪造长按或方向手势。
     */
    private val keyboardAccessibilityProvider = object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == SIDE_ACCESSIBILITY_SCROLL_ID) {
                if (!side.accessibilityScrollable) return null
                val info = AccessibilityNodeInfo.obtain()
                info.setSource(this@KeyboardView, virtualViewId)
                info.setParent(this@KeyboardView)
                info.packageName = context.packageName
                info.className = "android.widget.ScrollView"
                info.text = "拼音或标点列表"
                info.contentDescription = "拼音或标点列表，可纵向滚动"
                info.isEnabled = this@KeyboardView.isEnabled
                info.isVisibleToUser = isShown
                info.isFocusable = true
                info.isScrollable = true
                info.isAccessibilityFocused = accessibilityFocusedSideScroll
                val bounds = Rect(side.bounds.left.toInt(), side.bounds.top.toInt(), side.bounds.right.toInt(), side.bounds.bottom.toInt())
                info.setBoundsInParent(bounds)
                val screenBounds = Rect(bounds)
                getLocationOnScreen(screenLocation)
                screenBounds.offset(screenLocation[0], screenLocation[1])
                info.setBoundsInScreen(screenBounds)
                info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                info.addAction(if (accessibilityFocusedSideScroll) AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS else AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                return info
            }
            if (virtualViewId >= SIDE_ACCESSIBILITY_BASE) {
                val index = virtualViewId - SIDE_ACCESSIBILITY_BASE
                val label = side.items.getOrNull(index) ?: return null
                val itemBounds = side.accessibilityBounds(index) ?: return null
                val info = AccessibilityNodeInfo.obtain()
                info.setSource(this@KeyboardView, virtualViewId)
                info.setParent(this@KeyboardView)
                info.packageName = context.packageName
                info.className = "android.widget.Button"
                info.text = label
                info.contentDescription = "拼音或标点候选，第" + (index + 1) + "项，" + label
                info.isEnabled = this@KeyboardView.isEnabled
                info.isVisibleToUser = isShown
                info.isFocusable = true
                info.isClickable = true
                info.isAccessibilityFocused = accessibilityFocusedSideItem == index
                val bounds = Rect(itemBounds.left.toInt(), itemBounds.top.toInt(), itemBounds.right.toInt(), itemBounds.bottom.toInt())
                info.setBoundsInParent(bounds)
                val screenBounds = Rect(bounds)
                getLocationOnScreen(screenLocation)
                screenBounds.offset(screenLocation[0], screenLocation[1])
                info.setBoundsInScreen(screenBounds)
                info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
                info.addAction(if (accessibilityFocusedSideItem == index) AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS else AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                return info
            }
            val slot = slots.getOrNull(virtualViewId) ?: return null
            val info = AccessibilityNodeInfo.obtain()
            info.setSource(this@KeyboardView, virtualViewId)
            info.setParent(this@KeyboardView)
            info.packageName = context.packageName
            info.className = "android.widget.Button"
            info.text = accessibilityLabel(slot.key)
            info.contentDescription = accessibilityLabel(slot.key)
            info.isEnabled = this@KeyboardView.isEnabled
            info.isVisibleToUser = isShown
            info.isFocusable = true
            info.isClickable = true
            info.isAccessibilityFocused = accessibilityFocusedKey == virtualViewId
            val bounds = Rect()
            slot.bounds.roundOut(bounds)
            info.setBoundsInParent(bounds)
            val screenBounds = Rect(bounds)
            getLocationOnScreen(screenLocation)
            screenBounds.offset(screenLocation[0], screenLocation[1])
            info.setBoundsInScreen(screenBounds)
            info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (accessibilityFocusedKey == virtualViewId) {
                info.addAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS)
            } else {
                info.addAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
            }
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == SIDE_ACCESSIBILITY_SCROLL_ID) {
                when (action) {
                    AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                        if (!side.accessibilityScrollable || !accessibilityManager.isEnabled || accessibilityFocusedSideScroll) return false
                        if (accessibilityFocusedKey >= 0) {
                            sendVirtualAccessibilityEvent(accessibilityFocusedKey, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                            accessibilityFocusedKey = -1
                        }
                        if (accessibilityFocusedSideItem >= 0) {
                            sendSideAccessibilityEvent(accessibilityFocusedSideItem, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                            accessibilityFocusedSideItem = -1
                        }
                        accessibilityFocusedSideScroll = true
                        sendSideScrollAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                        return true
                    }
                    AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                        if (!accessibilityFocusedSideScroll) return false
                        accessibilityFocusedSideScroll = false
                        sendSideScrollAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                        return true
                    }
                    AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                        val direction = if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1
                        if (!side.accessibilityScroll(direction)) return false
                        clearUnavailableSideAccessibilityTargets()
                        sendSideScrollAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED)
                        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
                        invalidate()
                        return true
                    }
                }
                return false
            }
            if (virtualViewId >= SIDE_ACCESSIBILITY_BASE) {
                val index = virtualViewId - SIDE_ACCESSIBILITY_BASE
                if (side.items.getOrNull(index) == null || side.accessibilityBounds(index) == null) return false
                when (action) {
                    AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                        if (!accessibilityManager.isEnabled || accessibilityFocusedSideItem == index) return false
                        if (accessibilityFocusedKey >= 0) {
                            sendVirtualAccessibilityEvent(accessibilityFocusedKey, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                            accessibilityFocusedKey = -1
                        }
                        if (accessibilityFocusedSideItem >= 0) {
                            sendSideAccessibilityEvent(accessibilityFocusedSideItem, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                        }
                        if (accessibilityFocusedSideScroll) {
                            accessibilityFocusedSideScroll = false
                            sendSideScrollAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                        }
                        accessibilityFocusedSideItem = index
                        sendSideAccessibilityEvent(index, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                        invalidate()
                        return true
                    }
                    AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                        if (accessibilityFocusedSideItem != index) return false
                        accessibilityFocusedSideItem = -1
                        sendSideAccessibilityEvent(index, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                        invalidate()
                        return true
                    }
                    AccessibilityNodeInfo.ACTION_CLICK -> {
                        if (!isEnabled || !side.clickAccessibilityItem(index)) return false
                        sendSideAccessibilityEvent(index, AccessibilityEvent.TYPE_VIEW_CLICKED)
                        return true
                    }
                }
                return false
            }
            val slot = slots.getOrNull(virtualViewId) ?: return false
            when (action) {
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                    if (!accessibilityManager.isEnabled || accessibilityFocusedKey == virtualViewId) return false
                    if (accessibilityFocusedKey >= 0) {
                        sendVirtualAccessibilityEvent(
                            accessibilityFocusedKey,
                            AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED,
                        )
                    }
                    if (accessibilityFocusedSideItem >= 0) {
                        sendSideAccessibilityEvent(accessibilityFocusedSideItem, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                        accessibilityFocusedSideItem = -1
                    }
                    if (accessibilityFocusedSideScroll) {
                        accessibilityFocusedSideScroll = false
                        sendSideScrollAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    }
                    accessibilityFocusedKey = virtualViewId
                    sendVirtualAccessibilityEvent(
                        virtualViewId,
                        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED,
                    )
                    invalidate()
                    return true
                }
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                    if (accessibilityFocusedKey != virtualViewId) return false
                    accessibilityFocusedKey = -1
                    sendVirtualAccessibilityEvent(
                        virtualViewId,
                        AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED,
                    )
                    invalidate()
                    return true
                }
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    if (!isEnabled) return false
                    tapFeedback()
                    listener.onKey(slot.key)
                    sendVirtualAccessibilityEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                    return true
                }
            }
            return false
        }

        override fun findFocus(focus: Int): AccessibilityNodeInfo? =
            if (focus == AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) {
                when {
                    accessibilityFocusedSideScroll -> createAccessibilityNodeInfo(SIDE_ACCESSIBILITY_SCROLL_ID)
                    accessibilityFocusedSideItem >= 0 -> createAccessibilityNodeInfo(SIDE_ACCESSIBILITY_BASE + accessibilityFocusedSideItem)
                    else -> createAccessibilityNodeInfo(accessibilityFocusedKey)
                }
            } else null
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = keyboardAccessibilityProvider

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (side.accessibilityScrollable) info.addChild(this, SIDE_ACCESSIBILITY_SCROLL_ID)
        side.items.indices.forEach { index ->
            if (side.accessibilityBounds(index) != null) info.addChild(this, SIDE_ACCESSIBILITY_BASE + index)
        }
        slots.indices.forEach { info.addChild(this, it) }
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (!accessibilityManager.isTouchExplorationEnabled) return super.onHoverEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                val sideIndex = side.items.indices.firstOrNull {
                    side.accessibilityBounds(it)?.contains(event.x, event.y) == true
                }
                val next = sideIndex?.let { SIDE_ACCESSIBILITY_BASE + it }
                    ?: slots.indexOfFirst { it.bounds.contains(event.x, event.y) }
                if (next != hoveredAccessibilityKey) {
                    if (hoveredAccessibilityKey >= SIDE_ACCESSIBILITY_BASE) {
                        sendSideAccessibilityEvent(hoveredAccessibilityKey - SIDE_ACCESSIBILITY_BASE, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
                    } else if (hoveredAccessibilityKey >= 0) {
                        sendVirtualAccessibilityEvent(hoveredAccessibilityKey, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
                    }
                    hoveredAccessibilityKey = next
                    if (next >= SIDE_ACCESSIBILITY_BASE) {
                        sendSideAccessibilityEvent(next - SIDE_ACCESSIBILITY_BASE, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
                    } else if (next >= 0) {
                        sendVirtualAccessibilityEvent(next, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
                    }
                }
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                if (hoveredAccessibilityKey >= SIDE_ACCESSIBILITY_BASE) {
                    sendSideAccessibilityEvent(hoveredAccessibilityKey - SIDE_ACCESSIBILITY_BASE, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
                } else if (hoveredAccessibilityKey >= 0) {
                    sendVirtualAccessibilityEvent(hoveredAccessibilityKey, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
                }
                hoveredAccessibilityKey = -1
            }
        }
        return true
    }

    private fun sendSideScrollAccessibilityEvent(eventType: Int) {
        val event = AccessibilityEvent.obtain(eventType)
        event.packageName = context.packageName
        event.className = "android.widget.ScrollView"
        event.setSource(this, SIDE_ACCESSIBILITY_SCROLL_ID)
        event.text.add("拼音或标点列表，可纵向滚动")
        event.isEnabled = isEnabled
        val accepted = parent?.requestSendAccessibilityEvent(this, event) == true
        if (!accepted) event.recycle()
    }

    private fun sendSideAccessibilityEvent(index: Int, eventType: Int) {
        val label = side.items.getOrNull(index) ?: return
        val event = AccessibilityEvent.obtain(eventType)
        event.packageName = context.packageName
        event.className = "android.widget.Button"
        event.setSource(this, SIDE_ACCESSIBILITY_BASE + index)
        event.text.add(label)
        event.isEnabled = isEnabled
        val accepted = parent?.requestSendAccessibilityEvent(this, event) == true
        if (!accepted) event.recycle()
    }

    private fun sendVirtualAccessibilityEvent(virtualViewId: Int, eventType: Int) {
        val slot = slots.getOrNull(virtualViewId) ?: return
        val event = AccessibilityEvent.obtain(eventType)
        event.packageName = context.packageName
        event.className = "android.widget.Button"
        event.setSource(this, virtualViewId)
        event.text.add(accessibilityLabel(slot.key))
        event.isEnabled = isEnabled
        val accepted = parent?.requestSendAccessibilityEvent(this, event) == true
        if (!accepted) event.recycle()
    }

    private fun accessibilityLabel(key: Key): String = when (key) {
        is Key.Letter -> key.char.uppercase()
        is Key.Digit -> "${key.letters}，数字${key.digit}"
        is Key.Zhuyin -> key.label
        is Key.Text -> key.text
        is Key.Space -> "空格"
        is Key.Enter -> "回车"
        Key.Backspace -> "删除"
        Key.Shift -> "大小写切换"
        Key.Language -> "中英文切换"
        Key.Tab, Key.TabWide -> "跳到下一格"
        Key.TabPrevious -> "跳到上一格"
        Key.Clear -> "清空输入"
        is Key.Symbols -> key.label.ifBlank { "符号" }
        is Key.SymbolPage -> key.label.ifBlank { "符号页" }
        is Key.NumberPage -> key.label.ifBlank { "数字页" }
        is Key.Letters -> key.label.ifBlank { "字母页" }
    }

    /** 在等长按的那根手指；气泡弹出后它的移动只用来选项。 */
    private var longPressPointer = -1

    /** 气泡对着的那一点（屏幕 x）；手指横向挪开 [TRACK_SLOP_DP] 才开始跟着选。 */
    private var choiceAnchorX = 0f
    private var choiceAnchorY = 0f
    private var choiceTracking = false
    private var longPressX = 0f
    private val longPress = Runnable { openChoices() }

    /**
     * 按着空格的那根手指；横着滑开就进挪光标（「空格滑动移动光标」开着时），按住不动到点进语音（关着「长按空格说话」或语音开不起来时进挪光标），
     * 这两种抬手都不出空格。
     */
    private var spacePointer = -1
    private var spaceAnchorX = 0f
    private var spaceAnchorY = 0f
    private var cursorMode = false
    private var voiceMode = false
    private var clipboardMode = false
    private var candidateSwipeMode = false
    private var candidateSwipeCancelled = false
    private var candidateSwipeLastStep = 0
    // 键盘任意按键区域横向滑动选候选；未达到阈值前仍按普通按键处理。
    private var surfaceCandidatePointer = -1
    private var surfaceCandidateStartX = 0f
    private var surfaceCandidateStartY = 0f
    private var surfaceCandidateMode = false
    private var surfaceCandidateCancelled = false
    private var surfaceCandidateLastStep = 0
    private val spaceHold = Runnable { onSpaceHold() }

    private var handwritingPointer = -1
    /** 毛笔质感的实时手写轨迹：柔和外沿、厚实主体与轻微内侧高光。 */
    private val handwritingGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = resources.displayMetrics.density * 10f
        color = palette.brand
        alpha = 58
    }
    private val handwritingBrushPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = resources.displayMetrics.density * 5.6f
        color = palette.brand
        setShadowLayer(resources.displayMetrics.density * 1.8f, 0f, resources.displayMetrics.density * 0.7f, palette.brand)
    }
    private val handwritingHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = resources.displayMetrics.density * 1.25f
        color = palette.onBrand
        alpha = 105
    }
    private val handwritingHandler = Handler(Looper.getMainLooper())
    private val handwritingFinish = Runnable { finishHandwriting() }
    private val handwritingStrokes = mutableListOf<MutableList<Pair<Float, Float>>>()
    private var handwritingCurrent: MutableList<Pair<Float, Float>>? = null
    private val handwritingEnabled: Boolean
        get() = settings.keyboardHandwriting

    /**
     * 可能是上滑的那根手指与它落下的键（[Key.flick]，开着「上滑输入」时）；-1 是没在看。
     * 往上划过 [FLICK_DP] 且一路都在往上的扇形里（[FLICK_SLOPE]）就 [flickArmed]，抬手出上滑的字，不出键本身、也不算滑行；
     * 中途偏出扇形就 [flickBroken]，这一笔不再当上滑。
     */
    private var flickPointer = -1
    private var flickSlot: KeySlot? = null
    private var flickX = 0f
    private var flickY = 0f
    private var flickArmed = false
    private var flickBroken = false
    /** 删除键滑动方向：1 上滑清空，-1 下滑恢复，0 尚未锁定。 */
    private var flickDirection = 0

    /** Z/X/C/V 键向下滑动手势；未达到阈值时仍按原有点按/滑行逻辑处理。 */
    private var editPointer = -1
    private var editAction: EditShortcut? = null
    private var editStartX = 0f
    private var editStartY = 0f
    private var editTriggered = false

    /** 这一套键位能不能滑行（全键盘拼音与英文键盘，服务按当前键盘设）；还要设置里开着「滑行输入」。 */
    var swipeLayout = false

    private val swipeOn: Boolean get() = swipeLayout && settings.swipeInput

    private val trail = SwipeTrail(palette, resources.displayMetrics.density)
    /** Shift 亮着字母画成大写，锁定时 Shift 键上另画一道横线。 */
    var shift: ShiftState
        get() = painter.shift
        set(value) {
            painter.shift = value
            invalidate()
        }

    /** 中英键上的当前语言与角上按一下切到的那种。 */
    var languageLabel: String
        get() = painter.languageLabel
        set(value) {
            painter.languageLabel = value
            invalidate()
        }

    var languageHint: String
        get() = painter.languageHint
        set(value) {
            painter.languageHint = value
            invalidate()
        }

    /** 长按中英键弹的语言（名字）与当前那个的下标。 */
    var languageChoices: List<String> = emptyList()
    var languageChoice = 0

    /** 中文模式；只影响中 / 英键上的字。 */
    var chinese: Boolean
        get() = painter.chinese
        set(value) {
            painter.chinese = value
            invalidate()
        }

    /** 回车键上的字，跟着输入框的动作走（见 `EditorInfo.enterLabel`）。 */
    var enterLabel: String?
        get() = painter.enterLabel
        set(value) {
            painter.enterLabel = value
            invalidate()
        }

    /** 100% 时键盘区的高度，拖动调高度时的位移按它换算成百分比。 */
    val baseHeight: Float get() = metrics.baseHeight

    init {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        painter.setMarqueeEnabled(false)
        refreshKeyEffects()
        setBackgroundColor(if (transparentBackground) android.graphics.Color.TRANSPARENT else palette.board)
    }

    fun setKeySurface(alpha: Float, frosted: Boolean) {
        activeKeyBackgroundAlpha = alpha.coerceIn(0f, 1f)
        activeKeyBackgroundFrosted = frosted
        renderedKeySurfaceAlpha = Float.NaN
        painter.setKeySurface(alpha, frosted)
        invalidate()
    }

    /** 每个实际键帽的矩形快照，供键盘退场动画逐键绘制独立碎片。 */
    fun keyBoundsSnapshot(): List<RectF> = slots.map { RectF(it.bounds) }

    /** 与候选栏同步切换主题实底/动态背景透明模式。 */
    fun setTransparentBackground(enabled: Boolean, backgroundColor: Int) {
        if (transparentBackground == enabled) return
        transparentBackground = enabled
        setBackgroundColor(if (enabled) android.graphics.Color.TRANSPARENT else backgroundColor)
        invalidate()
    }

    /** 将萤火虫粒子层扩展到 Stack 的完整输入面板；键位只作为吸引目标，不限制粒子游荡。 */
    fun setFireflyOverlayGeometry(
        panelWidth: Int,
        panelHeight: Int,
        keyboardOffsetX: Float,
        keyboardOffsetY: Float,
        invalidateOverlay: () -> Unit,
    ) {
        fireflyOverlayWidth = panelWidth
        fireflyOverlayHeight = panelHeight
        fireflyOverlayOffsetX = keyboardOffsetX
        fireflyOverlayOffsetY = keyboardOffsetY
        fireflyOverlayInvalidate = invalidateOverlay
        updateFireflyGeometry()
    }

    /** 蜘蛛覆盖层与 FireflyOverlay 共用 Stack 坐标，但只绘制键盘上方区域。 */
    fun setSpiderOverlayGeometry(
        panelWidth: Int,
        panelHeight: Int,
        keyboardOffsetX: Float,
        keyboardOffsetY: Float,
        invalidateOverlay: () -> Unit,
    ) {
        spiderOverlayWidth = panelWidth
        spiderOverlayHeight = panelHeight
        spiderOverlayOffsetX = keyboardOffsetX
        spiderOverlayOffsetY = keyboardOffsetY
        spiderOverlayInvalidate = invalidateOverlay
        updateSpiderOverlayArea()
    }

    private fun updateSpiderOverlayArea() {
        if (spiderOverlayWidth > 0 && spiderOverlayHeight > 0) {
            critterField.spiderOverlayArea.set(
                -spiderOverlayOffsetX,
                -spiderOverlayOffsetY,
                spiderOverlayWidth - spiderOverlayOffsetX,
                spiderOverlayHeight - spiderOverlayOffsetY,
            )
        } else {
            critterField.spiderOverlayArea.setEmpty()
        }
    }

    /** Canvas 属于 Stack；只在键盘上方的候选/工具栏区域补画蜘蛛。 */
    fun drawSpiderOverlay(canvas: Canvas) {
        if (spiderOverlayWidth <= 0 || spiderOverlayHeight <= 0 || spiderOverlayOffsetY <= 0f) return
        canvas.save()
        canvas.clipRect(0f, 0f, spiderOverlayWidth.toFloat(), spiderOverlayOffsetY)
        canvas.translate(spiderOverlayOffsetX, spiderOverlayOffsetY)
        critterField.drawSpiderOverlay(canvas)
        canvas.restore()
    }

    private fun updateFireflyGeometry() {
        if (fireflyOverlayWidth > 0 && fireflyOverlayHeight > 0) {
            fireflyField.area.set(0f, 0f, fireflyOverlayWidth.toFloat(), fireflyOverlayHeight.toFloat())
            fireflyField.setKeys(slots.map { slot ->
                android.graphics.RectF(slot.bounds).apply {
                    offset(fireflyOverlayOffsetX, fireflyOverlayOffsetY)
                }
            })
        } else {
            fireflyField.area.set(0f, 0f, width.toFloat(), height.toFloat())
            fireflyField.setKeys(slots.map { it.bounds })
        }
        // 虫子绘制在键盘自身 Canvas，始终使用键盘局部坐标，不跟随萤火虫全屏覆盖层偏移。
        val localKeys = slots.map { android.graphics.RectF(it.bounds) }
        critterField.area.set(0f, 0f, width.toFloat(), height.toFloat())
        updateSpiderOverlayArea()
        critterField.setKeys(localKeys)
        plantField.area.set(0f, 0f, width.toFloat(), height.toFloat())
        plantField.setKeys(localKeys)
        extraCentipedeFields.forEach { field ->
            field.area.set(0f, 0f, width.toFloat(), height.toFloat())
            field.setKeys(localKeys)
        }
    }

    private fun syncCritterSettings() {
        val requestedAnts = keyEffectPrefs.getInt("keyboard_key_critter_ant_count", 5).coerceIn(1, 24)
        if (requestedAnts != critterAntCountApplied) {
            critterAntCountApplied = requestedAnts
            geckoCreature = Gecko(critterDp)
            mantisCreature = Mantis(critterDp)
            beeCreature = Bee(critterDp).also { it.plants = plantField }
            critterField = CritterField(critterDp, requestedAnts).apply { autoArea = false; plants = plantField; addCreature(geckoCreature); addCreature(mantisCreature); addCreature(beeCreature); attachEcosystem(gardenEcoRuntime.ecosystem) }
            critterPresetApplied = ""
            critterField.area.set(0f, 0f, width.toFloat(), height.toFloat())
            updateSpiderOverlayArea()
            critterField.setKeys(slots.map { android.graphics.RectF(it.bounds) })
        }
        critterField.autoArea = false
        val requestedPreset = keyEffectPrefs.getString("keyboard_key_critter_preset", "NORMAL") ?: "NORMAL"
        val preset = runCatching { CritterPreset.valueOf(requestedPreset) }.getOrDefault(CritterPreset.NORMAL)
        if (preset.name != critterPresetApplied) {
            critterField.applyPreset(preset)
            critterPresetApplied = preset.name
        }
        val gentle = preset == CritterPreset.GENTLE
        val wild = preset == CritterPreset.WILD
        val defaultEatChance = if (gentle) 0 else if (wild) 60 else 35
        val defaultSnakeMin = if (wild) 15 else 30
        val defaultSnakeMax = if (wild) 40 else 80
        val defaultSpiderMin = if (gentle) 90 else if (wild) 20 else 40
        val defaultSpiderMax = if (gentle) 240 else if (wild) 50 else 120
        critterField.eatChance = keyEffectPrefs.getInt("keyboard_garden_eat_chance", defaultEatChance).coerceIn(0, 100) / 100f
        critterField.bloodEnabled = keyEffectPrefs.getBoolean("keyboard_garden_blood_enabled", !gentle)
        critterField.snakeEnabled = keyEffectPrefs.getBoolean("keyboard_garden_snake_enabled", !gentle)
        critterField.spiderHunts = keyEffectPrefs.getBoolean("keyboard_garden_spider_hunts", !gentle)
        critterField.spiderEnabled = keyEffectPrefs.getBoolean("keyboard_garden_spider_enabled", true)
        critterField.typingDim = keyEffectPrefs.getInt("keyboard_garden_typing_dim", 45).coerceIn(0, 100) / 100f
        critterField.maxCrumbs = keyEffectPrefs.getInt("keyboard_garden_max_crumbs", 2).coerceIn(0, 5)
        critterField.backChance = keyEffectPrefs.getInt("keyboard_garden_back_chance", 50).coerceIn(0, 100) / 100f
        critterField.catchChance = keyEffectPrefs.getInt("keyboard_garden_catch_chance", if (wild) 90 else 75).coerceIn(0, 100) / 100f
        critterField.snakeGapMin = keyEffectPrefs.getInt("keyboard_garden_snake_gap_min", defaultSnakeMin).coerceIn(5, 240).toFloat()
        critterField.snakeGapMax = keyEffectPrefs.getInt("keyboard_garden_snake_gap_max", defaultSnakeMax).coerceIn(10, 360).toFloat()
        critterField.snakeThickDp = keyEffectPrefs.getInt("keyboard_garden_snake_thickness", 3).coerceIn(1, 10).toFloat()
        critterField.antRecoverSec = keyEffectPrefs.getInt("keyboard_garden_ant_recover", 12).coerceIn(3, 90).toFloat()
        critterField.centipedeRecoverSec = keyEffectPrefs.getInt("keyboard_garden_centipede_recover", 26).coerceIn(3, 180).toFloat()
        critterField.alphaMul = keyEffectPrefs.getInt("keyboard_garden_alpha", 100).coerceIn(0, 100) / 100f
        critterField.lowPower = keyEffectPrefs.getBoolean("keyboard_garden_low_power", false)
        critterField.spider.gapMinSec = keyEffectPrefs.getInt("keyboard_garden_spider_gap_min", defaultSpiderMin).coerceIn(5, 300).toFloat()
        critterField.spider.gapMaxSec = keyEffectPrefs.getInt("keyboard_garden_spider_gap_max", defaultSpiderMax).coerceIn(10, 600).toFloat()
        val combatRules = gardenEcoRuntime.ecosystem.rules
        combatRules.winSharpness = keyEffectPrefs.getInt("keyboard_garden_combat_sharpness", 160).coerceIn(50, 300) / 100f
        combatRules.escapeBase = keyEffectPrefs.getInt("keyboard_garden_escape_chance", 30).coerceIn(0, 90) / 100f
        combatRules.minWin = keyEffectPrefs.getInt("keyboard_garden_min_win", 3).coerceIn(1, 20) / 100f
        combatRules.maxWin = keyEffectPrefs.getInt("keyboard_garden_max_win", 97).coerceIn(80, 99) / 100f
        combatRules.goreLevel = if (critterField.bloodEnabled) GoreLevel.FULL else GoreLevel.OFF
        (gardenEcoRuntime.ecosystem.growth as? DefaultGrowthRules)?.let { growth ->
            growth.powerGainChance = keyEffectPrefs.getInt("keyboard_garden_growth_chance", 40).coerceIn(0, 100) / 100f
            growth.gainMin = keyEffectPrefs.getInt("keyboard_garden_gain_min", 3).coerceIn(1, 20) / 100f
            growth.gainMax = keyEffectPrefs.getInt("keyboard_garden_gain_max", 7).coerceIn(1, 30) / 100f
            growth.defeatPenalty = keyEffectPrefs.getInt("keyboard_garden_defeat_penalty", 15).coerceIn(0, 100) / 100f
            growth.hungerSecFull = keyEffectPrefs.getInt("keyboard_garden_hunger_sec", 600).coerceIn(60, 1800).toFloat()
            growth.sizeFollow = keyEffectPrefs.getInt("keyboard_garden_size_follow", 2).coerceIn(1, 10) / 100f
        }
        val requestedCentipedes = keyEffectPrefs.getInt("keyboard_key_critter_centipede_count", 1).coerceIn(0, 3)
        critterField.centipedeEnabled = requestedCentipedes > 0
        val antSize = keyEffectPrefs.getInt("keyboard_key_critter_ant_size_dp", 14).coerceIn(6, 24).toFloat()
        val centipedeSize = keyEffectPrefs.getInt("keyboard_key_critter_centipede_size_dp", 74).coerceIn(40, 180).toFloat()
        val spiderSize = keyEffectPrefs.getInt("keyboard_key_critter_spider_size", 100).coerceIn(50, 200) / 100f
        val snakeSize = keyEffectPrefs.getInt("keyboard_key_critter_snake_size_dp", 120).coerceIn(60, 280).toFloat()
        val geckoSize = keyEffectPrefs.getInt("keyboard_key_critter_gecko_size_percent", 100).coerceIn(50, 400) / 100f
        geckoCreature.sizeScale = geckoSize
        critterField.antSizeDp = antSize
        critterField.centipedeLenDp = centipedeSize
        critterField.snakeLenDp = snakeSize
        critterField.spider.sizeScale = spiderSize
        extraCentipedeFields.forEachIndexed { index, field ->
            field.centipedeEnabled = index + 1 < requestedCentipedes
            field.centipedeLenDp = centipedeSize
            field.antSizeDp = antSize
            field.eatChance = critterField.eatChance
            field.bloodEnabled = critterField.bloodEnabled
            field.backChance = critterField.backChance
            field.centipedeRecoverSec = critterField.centipedeRecoverSec
            field.antRecoverSec = critterField.antRecoverSec
            field.alphaMul = critterField.alphaMul
            field.autoArea = false
            field.spiderEnabled = false
            // SnakeArt 的追猎蛇只由主场景持有；附加场景只负责额外蜈蚣，避免重复生成追猎蛇。
            field.snakeEnabled = false
            field.active = critterField.active
        }
    }

    /** 由覆盖整个输入面板的透明 View 绘制；粒子与键帽共享 Stack 坐标。 */
    fun drawFireflyOverlay(canvas: Canvas) {
        if (!isShown || !keyEffectsMasterEnabled || !keyEffectPrefs.getBoolean("keyboard_key_firefly", false)) return
        for (keyIndex in slots.indices) {
            fireflyField.drawKeyLit(canvas, keyIndex, 8f * metrics.density)
        }
        fireflyField.drawFireflies(canvas)
    }

    fun setMarqueeEnabled(enabled: Boolean) {
        marqueeEnabled = false
        painter.setMarqueeEnabled(false)
        invalidate()
    }

    /** 工具栏图标使用 KeyPainter 当前实际绘制的按键主文字颜色。 */
    fun toolbarKeyTextColor(): Int = painter.toolbarTextColor()

    /** 返回键帽实际底色（半透明自定义色与主题键面合成后），供顶部图标背景采样。 */
    fun toolbarIconBackgroundColor(): Int {
        // KeyPainter 在无自定义底色时使用当前键帽皮肤的 base；
        // 自定义色覆盖 base，并按键面透明度与键盘底板混合。
        val base = when {
            activeKeyBackgroundColor != 0 -> activeKeyBackgroundColor
            settings.keySkin == Settings.KeySkin.ORIGINAL -> palette.surface
            else -> settings.keySkin.base
        }
        // 自定义键帽颜色本身可能带 ARGB（例如预设色块的 0x40 半透明色）。
        // 旧逻辑只乘设置里的整体透明度，却把颜色自身 alpha 当成不透明，采样结果与实际键帽不一致。
        // KeyPainter.drawPlate -> scaleSurfaceAlpha() deliberately replaces the source
        // color alpha with the keyboard surface slider. Do not multiply the swatch ARGB
        // alpha again here, or toolbar sampling diverges from the pixels actually drawn.
        val alpha = activeKeyBackgroundAlpha.coerceIn(0f, 1f)
        val under = palette.board
        return android.graphics.Color.rgb(
            (android.graphics.Color.red(base) * alpha + android.graphics.Color.red(under) * (1f - alpha)).toInt(),
            (android.graphics.Color.green(base) * alpha + android.graphics.Color.green(under) * (1f - alpha)).toInt(),
            (android.graphics.Color.blue(base) * alpha + android.graphics.Color.blue(under) * (1f - alpha)).toInt(),
        )
    }

    /**
     * 按工具栏每个图标的实际横向位置，映射到当前键盘最近的键帽并读取 Painter 的真实底色。
     * 工具栏横向滚动时 sampleXs 会变化，因此不会再把同一个全局色套给所有图标。
     */
    fun toolbarIconBackgroundColors(sampleXs: FloatArray, toolbarWidth: Int): IntArray {
        if (sampleXs.isEmpty()) return intArrayOf(toolbarIconBackgroundColor())
        // 工具栏图标统一跟随当前键帽背景设置，而不是按图标横坐标取样到不同功能键。
        // toolbarIconBackgroundColor() 已按 KeyPainter 的合成规则处理主题底色、自定义色与透明度。
        val background = toolbarIconBackgroundColor()
        return IntArray(sampleXs.size) { background }
    }

    /** 只更新文字样式设置，保留键盘视图、触摸焦点和按键状态。 */
    fun refreshTextEffects(next: Settings) {
        settings = next
        painter.updateTextStyle(next)
        invalidate()
    }

    /** 设置面板广播变更后立即读取颜色/开关并更新同一个 Painter，不需要重建输入法面板。 */
    @Volatile private var effectsSuspendedForTransition = false
    @Volatile private var keyEffectsRefreshPending = false
    /** 避免 onStartInputView/onWindowShown 等重复回调时反复解码自定义键帽图片、重建 Painter 状态。 */
    private var lastKeyEffectPreferenceSignature: Int? = null

    /** 面板融合时暂停逐键动态特效，保持基础键盘绘制；结束后统一恢复并刷新。 */
    fun suspendEffectsForTransition(suspend: Boolean) {
        if (effectsSuspendedForTransition == suspend) return
        effectsSuspendedForTransition = suspend
        if (!suspend && keyEffectsRefreshPending) {
            keyEffectsRefreshPending = false
            refreshKeyEffects()
        }
        invalidate()
    }

    fun refreshKeyEffects() {
        if (effectsSuspendedForTransition) {
            keyEffectsRefreshPending = true
            return
        }
        val signature = keyEffectPrefs.all.entries
            .sortedBy { it.key }
            .fold(1) { hash, entry -> 31 * hash + entry.key.hashCode() + (entry.value?.hashCode() ?: 0) }
        if (lastKeyEffectPreferenceSignature == signature) {
            invalidate()
            return
        }
        lastKeyEffectPreferenceSignature = signature
        val customImageUri = keyEffectPrefs.getString("keyboard_key_custom_image_uri", null)
        if (customImageUri != lastLoadedKeyImageUri) {
            lastLoadedKeyImageUri = customImageUri
            loadCustomKeyBackgroundImage()
        }
        val border = keyEffectPrefs.getInt("keyboard_key_border_color", 0).takeIf { it != 0 }
            ?: borderColors[keyEffectPrefs.getInt("keyboard_key_border_index", 0).coerceIn(0, borderColors.lastIndex)]
        val background = keyEffectPrefs.getInt("keyboard_key_background_color", 0).takeIf { it != 0 }
            ?: backgroundColors[keyEffectPrefs.getInt("keyboard_key_background_index", 0).coerceIn(0, backgroundColors.lastIndex)]
        activeKeyBackgroundColor = background
        painter.setCustomKeyColors(border, background)
        painter.setBorderlessKeys(keyEffectPrefs.getBoolean("keyboard_key_borderless", false))
        painter.setKeyVisualStyle(if (keyEffectsMasterEnabled) keyEffectPrefs.getInt("keyboard_key_visual_style", 0).let { if (it in intArrayOf(0, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11)) it else 0 } else 0)
        painter.setStyleOnePreset(keyEffectPrefs.getInt("keyboard_key_style_one_preset", 0))
        painter.setKeyStyleEffects(
            edgeGlow = false,
            threeDimensional = false,
            floating = keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_floating", false),
            keyHighlight = keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_highlight", false),
        )
        invalidate()
    }

    private fun loadCustomKeyBackgroundImage() {
        val sequence = ++keyImageLoadSequence
        val uriText = keyEffectPrefs.getString("keyboard_key_custom_image_uri", null)
        if (uriText.isNullOrBlank()) {
            loadedKeyImage?.takeIf { !it.isRecycled }?.recycle()
            loadedKeyImage = null
            painter.setKeyBackgroundImage(null)
            keyEffectPrefs.edit().remove("keyboard_key_image_dominant_color").apply()
            invalidate()
            return
        }
        val uri = runCatching { Uri.parse(uriText) }.getOrNull() ?: return
        Thread({
            val decoded = runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, bounds)
                }
                var sample = 1
                while (bounds.outWidth / sample > 1600 || bounds.outHeight / sample > 1600) sample *= 2
                context.contentResolver.openInputStream(uri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, BitmapFactory.Options().apply { inSampleSize = sample })
                }
            }.getOrNull()
            post {
                if (sequence != keyImageLoadSequence) {
                    decoded?.recycle()
                    return@post
                }
                loadedKeyImage?.takeIf { !it.isRecycled }?.recycle()
                loadedKeyImage = decoded
                if (decoded != null) {
                    val focus = analyzeKeyImage(decoded)
                    painter.setKeyBackgroundImage(decoded, focus.first, focus.second)
                    keyEffectPrefs.edit().putInt("keyboard_key_image_dominant_color", focus.third).apply()
                } else {
                    painter.setKeyBackgroundImage(null)
                }
                invalidate()
            }
        }, "qingjian-key-image-loader").apply { isDaemon = true }.start()
    }

    /** 在后台线程对低分辨率采样网格估算视觉焦点与主色，避免输入时做图像分析。 */
    private fun analyzeKeyImage(bitmap: Bitmap): Triple<Float, Float, Int> {
        val cols = 24
        val rows = 16
        val luminance = Array(rows) { FloatArray(cols) }
        val saturation = Array(rows) { FloatArray(cols) }
        var red = 0L
        var green = 0L
        var blue = 0L
        var count = 0L
        for (y in 0 until rows) for (x in 0 until cols) {
            val px = ((x + 0.5f) * bitmap.width / cols).toInt().coerceIn(0, bitmap.width - 1)
            val py = ((y + 0.5f) * bitmap.height / rows).toInt().coerceIn(0, bitmap.height - 1)
            val color = bitmap.getPixel(px, py)
            val r = android.graphics.Color.red(color)
            val g = android.graphics.Color.green(color)
            val b = android.graphics.Color.blue(color)
            luminance[y][x] = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
            val hsv = FloatArray(3)
            android.graphics.Color.colorToHSV(color, hsv)
            saturation[y][x] = hsv[1]
            red += r; green += g; blue += b; count++
        }
        var weightSum = 0f
        var focusX = 0f
        var focusY = 0f
        for (y in 0 until rows) for (x in 0 until cols) {
            val left = luminance[y][(x - 1).coerceAtLeast(0)]
            val right = luminance[y][(x + 1).coerceAtMost(cols - 1)]
            val up = luminance[(y - 1).coerceAtLeast(0)][x]
            val down = luminance[(y + 1).coerceAtMost(rows - 1)][x]
            val contrast = (kotlin.math.abs(left - right) + kotlin.math.abs(up - down)).coerceIn(0f, 1f)
            val weight = 0.25f + saturation[y][x] * 0.45f + contrast * 0.30f
            focusX += (x + 0.5f) / cols * weight
            focusY += (y + 0.5f) / rows * weight
            weightSum += weight
        }
        val dominant = android.graphics.Color.rgb(
            (red / count.coerceAtLeast(1)).toInt(),
            (green / count.coerceAtLeast(1)).toInt(),
            (blue / count.coerceAtLeast(1)).toInt(),
        )
        return Triple(
            (focusX / weightSum.coerceAtLeast(0.001f)).coerceIn(0.05f, 0.95f),
            (focusY / weightSum.coerceAtLeast(0.001f)).coerceIn(0.05f, 0.95f),
            dominant,
        )
    }

    fun setInputContext(
        preedit: String,
        chinese: Boolean,
        learningAllowed: Boolean,
        nextKeyProbabilities: Map<Char, Float> = emptyMap(),
    ) {
        touchAccuracy.setInputContext(preedit, chinese, learningAllowed, nextKeyProbabilities)
    }

    fun setRows(rows: List<List<Key>>, side: Boolean = false) {
        val nextRows = if (settings.arrangement == Settings.Arrangement.LEFT_THUMB && rows.size >= 3) {
            rows.mapIndexed { index, row ->
                when {
                    index == rows.lastIndex -> row.reversed()
                    row.any { it == Key.Shift } && row.any { it == Key.Backspace } -> row.toMutableList().also { keys ->
                        val shiftIndex = keys.indexOf(Key.Shift)
                        val deleteIndex = keys.indexOf(Key.Backspace)
                        keys[shiftIndex] = Key.Backspace
                        keys[deleteIndex] = Key.Shift
                    }
                    else -> row
                }
            }
        } else rows
        // 宿主应用切换数字输入框时 showKeyboard 可能被重复调用。
        // 键位表与侧栏状态完全相同时不清空 pressed/slot、不重新 relayout，
        // 从而保留当前九宫格实例、按键动画与触摸状态。
        if (nextRows == this.rows && this.side.enabled == side) {
            invalidate()
            return
        }
        this.rows = nextRows
        this.side.enabled = side
        pressed.clear()
        accuracyDownPoints.clear()
        waterPointerKeys.values.forEach(waterSurface::onKeyUp)
        waterPointerKeys.clear()
        touchAccuracy.clearSequence()
        neonKeyStates.clear()
        neonLastFrame = 0L
        floatingKeyMotions.clear()
        floatingLastFrame = 0L
        pressGlowStates.clear()
        relayout()
    }

    private fun clearUnavailableSideAccessibilityTargets() {
        if (accessibilityFocusedSideItem >= 0 && side.accessibilityBounds(accessibilityFocusedSideItem) == null) {
            sendSideAccessibilityEvent(accessibilityFocusedSideItem, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
            accessibilityFocusedSideItem = -1
        }
        if (hoveredAccessibilityKey >= SIDE_ACCESSIBILITY_BASE && side.accessibilityBounds(hoveredAccessibilityKey - SIDE_ACCESSIBILITY_BASE) == null) {
            sendSideAccessibilityEvent(hoveredAccessibilityKey - SIDE_ACCESSIBILITY_BASE, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
            hoveredAccessibilityKey = -1
        }
        if (accessibilityFocusedSideScroll && !side.accessibilityScrollable) {
            accessibilityFocusedSideScroll = false
            sendSideScrollAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
        }
    }

    fun setSideItems(items: List<String>) {
        if (accessibilityFocusedSideItem >= 0 && side.items.getOrNull(accessibilityFocusedSideItem) != items.getOrNull(accessibilityFocusedSideItem)) {
            sendSideAccessibilityEvent(accessibilityFocusedSideItem, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
            accessibilityFocusedSideItem = -1
        }
        if (hoveredAccessibilityKey >= SIDE_ACCESSIBILITY_BASE && side.items.getOrNull(hoveredAccessibilityKey - SIDE_ACCESSIBILITY_BASE) != items.getOrNull(hoveredAccessibilityKey - SIDE_ACCESSIBILITY_BASE)) {
            sendSideAccessibilityEvent(hoveredAccessibilityKey - SIDE_ACCESSIBILITY_BASE, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
            hoveredAccessibilityKey = -1
        }
        side.items = items
        clearUnavailableSideAccessibilityTargets()
        invalidate()
        if (isAttachedToWindow && accessibilityManager.isEnabled) {
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }
    }

    /** 拖动调高度时逐帧调：键跟着拉伸，不重建视图（重建会断掉正在进行的拖动）。 */
    fun setHeightPercent(percent: Int) {
        metrics.setHeightPercent(percent)
        relayout()
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val available = if (mode == MeasureSpec.AT_MOST || mode == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else null
        metrics.setAvailableHeight(available)
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), metrics.height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        themeShowcaseFx.onSizeChanged(w, h)
        // 动态背景由 InputPanel 根容器统一绘制；键盘只绘制按键，避免上下两套动画重复刷新。
        relayout()
    }

    private fun relayout() {
        themeShowcaseFx.clear()
        neonKeyStates.clear()
        neonLastFrame = 0L
        slots = metrics.layout(rows, side.enabled, width)
        updateFireflyGeometry()
        waterSurface.area.set(0f, 0f, width.toFloat(), height.toFloat())
        waterSurface.setKeys(slots.map { it.bounds })
        fireflyLastFrame = 0L
        floatingKeyMotions.clear()
        floatingLastFrame = 0L
        side.bounds = metrics.sideBounds(width)
        clearUnavailableSideAccessibilityTargets()
        invalidate()
        if (isAttachedToWindow && accessibilityManager.isEnabled) {
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val drawStartedAtNs = android.os.SystemClock.elapsedRealtimeNanos()
        val transitionSuspended = effectsSuspendedForTransition
        painter.setChristmasEnabled(
            !transitionSuspended && keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_christmas_theme", false)
        )
        val glowEnabled = !transitionSuspended && keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_press_glow", false)
        if (!glowEnabled) pressGlowStates.clear()
        val configuredGlow = keyEffectPrefs.getInt("keyboard_key_press_glow_color", 0)
        val glowColor = configuredGlow.takeIf { it != 0 } ?: palette.brand
        val now = android.os.SystemClock.uptimeMillis()
        val sideDt = if (sideLastFrame == 0L) 0.016f
            else ((now - sideLastFrame) / 1000f).coerceIn(0f, 0.05f)
        sideLastFrame = now
        val sideAnimating = side.enabled && side.advance(sideDt)
        val backgroundHaloEnabled = !transitionSuspended && keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_background_halo", false)
        if (backgroundHaloEnabled) backgroundHalo.color = palette.brand else backgroundHalo.clear()
        val clickBurstEnabled = !transitionSuspended && keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_click_burst", false)
        keyClickBurst.enabled = clickBurstEnabled
        var clickBurstMoving = false
        if (clickBurstEnabled) {
            val burstDt = if (burstLastFrame == 0L) 0.016f
                else ((now - burstLastFrame) / 1000f).coerceIn(0f, 0.05f)
            burstLastFrame = now
            clickBurstMoving = keyClickBurst.update(burstDt)
        } else {
            burstLastFrame = 0L
            keyClickBurst.clear()
        }
        val fireflyEnabled = !transitionSuspended && keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_firefly", false)
        val keyStretchEnabled = !transitionSuspended && keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_stretch", false)
        var keyStretchMoving = false
        if (keyStretchEnabled) {
            val dt = if (keyStretchLastFrame == 0L) 0.016f
                else ((now - keyStretchLastFrame) / 1000f).coerceIn(0f, 0.032f)
            keyStretchLastFrame = now
            val iterator = keyStretchMotions.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (!entry.value.update(dt) && entry.value.settled) iterator.remove()
                else keyStretchMoving = true
            }
        } else {
            keyStretchLastFrame = 0L
            keyStretchMotions.clear()
            keyStretchTouches.clear()
        }
        fireflyField.enabled = fireflyEnabled
        if (fireflyEnabled) {
            fireflyField.setNatureEffects(
                dandelion = keyEffectPrefs.getBoolean("keyboard_key_firefly_dandelion", false),
                petals = keyEffectPrefs.getBoolean("keyboard_key_firefly_petals", false),
            )
            fireflyField.setButterflyCount(keyEffectPrefs.getInt("keyboard_key_firefly_butterfly_count", 4))
            if (!fireflyWasEnabled) {
                val mode = SkinMode.of(keyEffectPrefs.getString("keyboard_key_firefly_skin_mode", "AUTO"))
                fireflyField.setSkin(DayPhase.resolve(mode))
            }
            val dt = if (fireflyLastFrame == 0L) 0.016f
                else ((now - fireflyLastFrame) / 1000f).coerceIn(0f, 0.032f)
            fireflyLastFrame = now
            fireflyField.update(dt)
            fireflyWasEnabled = true
        } else {
            fireflyLastFrame = 0L
            if (fireflyWasEnabled) fireflyField.clear()
            fireflyWasEnabled = false
        }
        val crittersEnabled = !transitionSuspended && keyEffectPrefs.getBoolean("keyboard_garden_enabled", false) && keyEffectPrefs.getBoolean("keyboard_key_critters", false)
        syncCritterSettings()
        critterField.active = crittersEnabled
        extraCentipedeFields.forEach { it.active = crittersEnabled }
        val critterDt = if (critterLastFrame == 0L) 0.016f
            else ((now - critterLastFrame) / 1000f).coerceIn(0f, 0.032f)
        critterLastFrame = now
        var crittersMoving = critterField.update(critterDt)
        for (field in extraCentipedeFields) crittersMoving = field.update(critterDt) || crittersMoving
        val gardenEnabled = !transitionSuspended && keyEffectPrefs.getBoolean("keyboard_garden_enabled", false)
        plantField.density = keyEffectPrefs.getInt("keyboard_garden_plant_density", 14).coerceIn(2, 40)
        plantField.windStrength = keyEffectPrefs.getInt("keyboard_garden_plant_wind", 100).coerceIn(0, 200) / 100f
        plantField.flowerShare = keyEffectPrefs.getInt("keyboard_garden_flower_share", 45).coerceIn(0, 100) / 100f
        val plantsEnabled = gardenEnabled && keyEffectPrefs.getBoolean("keyboard_key_plants", false)
        plantField.enabled = true
        plantField.active = plantsEnabled
        val plantDt = if (plantLastFrame == 0L) 0.016f
            else ((now - plantLastFrame) / 1000f).coerceIn(0f, 0.05f)
        val plantsMoving = plantField.update(plantDt)
        plantLastFrame = if (plantsMoving) now else 0L
        val iterator = pressGlowStates.entries.iterator()
        while (iterator.hasNext()) {
            val state = iterator.next().value
            val alpha = if (state.releasedAt == 0L) 230 else {
                val progress = ((now - state.releasedAt).toFloat() / PRESS_GLOW_FADE_MS).coerceIn(0f, 1f)
                (230f * (1f - progress)).toInt()
            }
            if (alpha <= 0 || !glowEnabled) iterator.remove()
        }
        val keyVisualStyle = if (keyEffectsMasterEnabled) keyEffectPrefs.getInt("keyboard_key_visual_style", 0) else 0
        val cartoonSpringEnabled = keyVisualStyle == 5
        val styleOneEnabled = keyVisualStyle == 7
        val animatedNewTheme = keyVisualStyle in 8..10
        val styleOneTimeSec = now / 1000f
        var styleOneMoving = false
        if (styleOneEnabled) {
            val dt = if (styleOneLastFrame == 0L) 0.016f else ((now - styleOneLastFrame) / 1000f).coerceIn(0f, 0.032f)
            styleOneLastFrame = now
            for (slot in slots) {
                val motion = styleOnePressMotions[slot] ?: continue
                motion.step(dt)
                if (!motion.settled) styleOneMoving = true
            }
        } else {
            styleOneLastFrame = 0L
            styleOnePressMotions.clear()
        }
        val jellyEnabled = keyVisualStyle == 6
        val dropEnabled = keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_gravity_drop", false)
        val neonEnabled = !transitionSuspended && keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_neon", false) && keyVisualStyle != 10
        var neonMoving = false
        var neonSparksMoving = false
        if (neonEnabled) {
            val dt = if (neonLastFrame == 0L) 0.016f
                else ((now - neonLastFrame) / 1000f).coerceIn(0f, 0.032f)
            neonLastFrame = now
            val timeSec = now / 1000f
            for (slot in slots) {
                val state = neonKeyStates.getOrPut(slot) {
                    val hue = ((slot.bounds.centerX() / width.coerceAtLeast(1) * 300f + slot.bounds.centerY() * 0.2f) % 360f)
                    NeonState(hue)
                }
                if (state.update(dt)) neonMoving = true
            }
            if (comboState.update(dt, timeSec)) neonMoving = true
            neonSparksMoving = neonSparks.update(dt)
        } else {
            neonLastFrame = 0L
            neonKeyStates.clear()
            comboState.reset()
            neonSparks.clear()
        }
        var dropMoving = false
        if (dropEnabled) {
            val dt = if (dropLastFrame == 0L) 0.016f
                else ((now - dropLastFrame) / 1000f).coerceIn(0f, 0.032f)
            dropLastFrame = now
            val timeSec = now / 1000f
            for (slot in slots) {
                val motion = dropKeyMotions.getOrPut(slot) { KeyDropMotion() }
                if (motion.update(dt, timeSec)) dropMoving = true
            }
        } else {
            dropLastFrame = 0L
            dropKeyMotions.clear()
        }
        var jellyMoving = false
        val jellyTimeSec = now / 1000f
        if (jellyEnabled) {
            val dt = if (jellyLastFrame == 0L) 0.016f
                else ((now - jellyLastFrame) / 1000f).coerceIn(0f, 0.032f)
            jellyLastFrame = now
            for (slot in slots) {
                val motion = jellyKeyMotions.getOrPut(slot) {
                    JellyKeyMotion(slot.bounds.centerX() * 0.006f + slot.bounds.centerY() * 0.01f)
                }
                if (motion.update(dt)) jellyMoving = true
                motion.writePoints(slot.bounds)
            }
        } else {
            jellyLastFrame = 0L
            jellyKeyMotions.clear()
        }
        var cartoonMoving = false
        if (cartoonSpringEnabled) {
            val dt = if (cartoonLastFrame == 0L) 0.016f
                else ((now - cartoonLastFrame) / 1000f).coerceIn(0f, 0.032f)
            cartoonLastFrame = now
            for (slot in slots) {
                val motion = cartoonKeyMotions.getOrPut(slot) { CartoonKeyMotion() }
                if (motion.update(dt)) cartoonMoving = true
            }
        } else {
            cartoonLastFrame = 0L
            cartoonKeyMotions.clear()
        }
        val waterRippleEnabled = !transitionSuspended && keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_water_ripple", false)
        waterSurface.enabled = waterRippleEnabled
        val waterDt = if (waterLastFrame == 0L) 0.016f
            else ((now - waterLastFrame) / 1000f).coerceIn(0f, 0.05f)
        waterLastFrame = if (waterRippleEnabled) now else 0L
        val waterMoving = waterRippleEnabled && waterSurface.update(waterDt)
        val physicalPressEnabled = keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_physical_press", false)
        val clickWaveEnabled = keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_click_wave", false)
        val simulatedFloatEnabled = keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_simulated_float", false)
        var floatingMoving = false
        if (!simulatedFloatEnabled) {
            floatingKeyMotions.clear()
            floatingLastFrame = 0L
        } else {
            val dt = if (floatingLastFrame == 0L) 0.016f
                else ((now - floatingLastFrame) / 1000f).coerceIn(0f, 0.032f)
            floatingLastFrame = now
            for (slot in slots) {
                val motion = floatingKeyMotions.getOrPut(slot) { FloatingKeyMotion() }
                motion.ox.step(dt); motion.oy.step(dt); motion.scale.step(dt)
                if (!motion.ox.settled || !motion.oy.settled || !motion.scale.settled) floatingMoving = true
            }
            if (floatingMoving && isShown) postInvalidateOnAnimation() else if (!floatingMoving) floatingLastFrame = 0L
        }
        if (!clickWaveEnabled && activeWaveKey != null) stopWaveAnimations()
        val wave = activeWaveKey
        if (wave != null) {
            val dtMs = if (lastWaveFrame == 0L) 16f else (now - lastWaveFrame).toFloat()
            lastWaveFrame = now
            wave.wave.update(dtMs)
        }
        val activeFloatingSlots = if (simulatedFloatEnabled) pressed.values.distinct() else emptyList()
        val drawSlots: List<KeySlot> = when {
            cartoonSpringEnabled -> {
                // 将按下的键放到绘制队列末尾，弹簧形变时不会被相邻键盖住。
                cartoonDrawSlotBuffer.clear()
                for (slot in slots) if (pressed.values.none { it === slot }) cartoonDrawSlotBuffer.add(slot)
                for (slot in slots) if (pressed.values.any { it === slot }) cartoonDrawSlotBuffer.add(slot)
                cartoonDrawSlotBuffer
            }
            activeFloatingSlots.isEmpty() -> slots
            else -> slots.filterNot { slot -> activeFloatingSlots.any { it === slot } } +
                slots.filter { slot -> activeFloatingSlots.any { it === slot } }
        }
        if (waterRippleEnabled) {
            waterSurface.drawWater(canvas)
            waterSurface.drawKeyContact(canvas)
        }
        // 背景层光晕必须位于所有键帽底色之前，透过半透明键帽与键缝显现。
        var haloStillVisible = false
        if (backgroundHaloEnabled) {
            backgroundHalo.draw(canvas, now)
            haloStillVisible = backgroundHalo.cleanup(now)
            if (haloStillVisible && backgroundHalo.getDirtyRect(backgroundHaloDirty, now)) {
                postInvalidateOnAnimation(
                    backgroundHaloDirty.left, backgroundHaloDirty.top,
                    backgroundHaloDirty.right, backgroundHaloDirty.bottom,
                )
            }
        }
        // BlockKeyboardView 原版是在整张键盘上统一做上窄下宽透视；托盘和键帽共享该矩阵。
        val blockPerspectiveEnabled = keyEffectsMasterEnabled &&
            keyEffectPrefs.getInt("keyboard_key_visual_style", 0) == 11
        val blockCanvasSave = if (blockPerspectiveEnabled) canvas.save() else -1
        if (blockPerspectiveEnabled) {
            val fw = width.toFloat()
            val fh = height.toFloat()
            val inset = fw * 0.045f
            blockThemePerspectiveSrc[0] = 0f; blockThemePerspectiveSrc[1] = 0f
            blockThemePerspectiveSrc[2] = fw; blockThemePerspectiveSrc[3] = 0f
            blockThemePerspectiveSrc[4] = fw; blockThemePerspectiveSrc[5] = fh
            blockThemePerspectiveSrc[6] = 0f; blockThemePerspectiveSrc[7] = fh
            blockThemePerspectiveDst[0] = inset; blockThemePerspectiveDst[1] = 0f
            blockThemePerspectiveDst[2] = fw - inset; blockThemePerspectiveDst[3] = 0f
            blockThemePerspectiveDst[4] = fw; blockThemePerspectiveDst[5] = fh
            blockThemePerspectiveDst[6] = 0f; blockThemePerspectiveDst[7] = fh
            blockThemePerspective.setPolyToPoly(blockThemePerspectiveSrc, 0, blockThemePerspectiveDst, 0, 4)
            canvas.concat(blockThemePerspective)
            painter.drawBlockThemeTray(canvas, width, height)
        }
        for (slot in drawSlots) {
            // 只降低光晕实际覆盖到的键帽透明度；其他键保持原有外观不变。
            val surfaceAlpha = if (backgroundHaloEnabled && haloStillVisible &&
                backgroundHalo.affects(slot.bounds, now)
            ) activeKeyBackgroundAlpha * 0.72f else activeKeyBackgroundAlpha
            if (renderedKeySurfaceAlpha != surfaceAlpha) {
                renderedKeySurfaceAlpha = surfaceAlpha
                painter.setKeySurface(surfaceAlpha, activeKeyBackgroundFrosted)
            }
            val slotGlowAlpha = if (!glowEnabled) 0 else pressGlowStates.values
                .filter { it.slot === slot }
                .maxOfOrNull { state ->
                    if (state.releasedAt == 0L) 230 else {
                        val progress = ((now - state.releasedAt).toFloat() / PRESS_GLOW_FADE_MS).coerceIn(0f, 1f)
                        (230f * (1f - progress)).toInt()
                    }
                } ?: 0
            val down = pressed.containsValue(slot)
            val blockPressMotion = if (blockPerspectiveEnabled) blockThemePressMotions.getOrPut(slot) { BlockThemePressMotion() } else null
            val blockThemePress = if (blockPressMotion != null) {
                if (down) {
                    val press = ((now - blockPressMotion.downAt).toFloat() / 45f).coerceIn(0f, 1f)
                    if (press < 1f) postInvalidateOnAnimation()
                    press
                } else {
                    val elapsed = (now - blockPressMotion.upAt).toFloat() / 1000f
                    if (elapsed in 0f..0.4f) {
                        postInvalidateOnAnimation()
                        (kotlin.math.exp(-13f * elapsed) * kotlin.math.cos(26f * elapsed)).coerceIn(-0.25f, 1f)
                    } else 0f
                }
            } else if (down) 1f else 0f
            val keySave = canvas.save()
            // CritterField 的顶键接口按 setKeys() 的顺序使用索引，而不是 RectF.
            // 主场景与附加蜈蚣场景都使用 slots.map(bounds)，因此共享同一个 keyIndex。
            val keyIndex = slots.indexOf(slot)
            if (waterRippleEnabled) waterSurface.applyKeyTransform(canvas, keyIndex)
            var burrowLift = critterField.keyLift(keyIndex)
            var burrowTilt = critterField.keyTilt(keyIndex)
            for (field in extraCentipedeFields) {
                burrowLift = maxOf(burrowLift, field.keyLift(keyIndex))
                val candidateTilt = field.keyTilt(keyIndex)
                if (kotlin.math.abs(candidateTilt) > kotlin.math.abs(burrowTilt)) burrowTilt = candidateTilt
            }
            if (burrowTilt > 0.01f) canvas.rotate(-burrowTilt * 2.2f, slot.bounds.centerX(), slot.bounds.top)
            else if (burrowTilt < -0.01f) canvas.rotate(-burrowTilt * 2.2f, slot.bounds.centerX(), slot.bounds.bottom)
            if (burrowLift > 0.05f) canvas.translate(0f, -burrowLift)
            val cartoonMotion = if (cartoonSpringEnabled) cartoonKeyMotions.getOrPut(slot) { CartoonKeyMotion() } else null
            if (cartoonMotion != null) {
                canvas.translate(slot.bounds.centerX(), slot.bounds.bottom)
                canvas.rotate(cartoonMotion.rot.value)
                canvas.scale(cartoonMotion.sx.value, cartoonMotion.sy.value)
                canvas.translate(-slot.bounds.centerX(), -slot.bounds.bottom)
            }
            val jellyMotion = if (jellyEnabled) jellyKeyMotions.getOrPut(slot) {
                JellyKeyMotion(slot.bounds.centerX() * 0.006f + slot.bounds.centerY() * 0.01f)
            } else null
            val neonState = if (neonEnabled) neonKeyStates[slot] else null
            if (dropEnabled) {
                val drop = dropKeyMotions[slot]
                if (drop != null) {
                    val dyPx = drop.dy.value
                    val sq = drop.scale.value
                    canvas.translate(0f, dyPx)
                    canvas.scale(1f + (1f - sq) * 0.5f, sq, slot.bounds.centerX(), slot.bounds.bottom)
                }
            }
            if (jellyMotion != null) {
                painter.setJellyPoints(jellyMotion.points)
                val breathScale = if (jellyBreathingEnabled && isShown && pressed.values.none { it === slot })
                    jellyMotion.breath(jellyTimeSec) else 1f
                canvas.scale(breathScale, breathScale, slot.bounds.centerX(), slot.bounds.centerY())
            } else {
                painter.setJellyPoints(null)
            }
            val floatMotion = if (simulatedFloatEnabled) floatingKeyMotions.getOrPut(slot) { FloatingKeyMotion() } else null
            if (floatMotion != null) {
                canvas.translate(floatMotion.ox.value, floatMotion.oy.value)
                canvas.scale(floatMotion.scale.value, floatMotion.scale.value,
                    slot.bounds.centerX(), slot.bounds.centerY())
            }
            if (keyStretchEnabled) keyStretchMotions[slot]?.apply(canvas, slot.bounds)
            val slotWave = wave?.takeIf { it.slot === slot }
            if (physicalPressEnabled && down && slotWave == null) {
                val depth = resources.displayMetrics.density * 2.2f
                canvas.translate(0f, depth)
                canvas.scale(0.965f, 0.965f, slot.bounds.centerX(), slot.bounds.centerY())
            }
            if (styleOneEnabled) {
                val press = (styleOnePressMotions[slot]?.value ?: if (down) 1f else 0f).coerceIn(0f, 1f)
                if (press > 0.001f) {
                    canvas.translate(0f, 1.8f * metrics.density * press)
                    val scale = 1f - 0.035f * press
                    canvas.scale(scale, scale, slot.bounds.centerX(), slot.bounds.centerY())
                }
            }
            // 主题缩放与浮动/拉伸共用同一矩阵栈；中途 restore 会清掉这些变换。
            val showcaseScale = themeShowcaseFx.keyScale(keyVisualStyle, keyIndex)
            if (showcaseScale != 1f) {
                canvas.scale(showcaseScale, showcaseScale, slot.bounds.centerX(), slot.bounds.centerY())
            }
            // 在当前键帽及其动态变换下绘制对应植物，随后由该键帽遮住根部。
            plantField.drawBackForKey(canvas, keyIndex)
            if (neonState != null) neonPainter.drawGlow(canvas, slot.bounds, neonState, comboState)
            if (slotWave != null) {
                slotWave.wave.draw(canvas) { waveCanvas ->
                    painter.drawKey(
                        waveCanvas, slot, down = down,
                        pressGlowAlpha = slotGlowAlpha, pressGlowColor = glowColor,
                        cartoonPress = cartoonMotion?.press?.value ?: if (down) 1f else 0f,
                        neonTextColor = neonState?.let { neonPainter.colorFor(it, comboState) } ?: 0,
                        neonTextBoost = neonState?.glow?.v ?: 0f,
                        styleOneTimeSec = styleOneTimeSec,
                        styleOnePress = styleOnePressMotions[slot]?.value ?: if (down) 1f else 0f,
                        blockThemePress = blockThemePress,
                    )
                }
            } else {
                painter.drawKey(
                    canvas, slot, down = down, pressGlowAlpha = slotGlowAlpha, pressGlowColor = glowColor,
                    cartoonPress = cartoonMotion?.press?.value ?: if (down) 1f else 0f,
                    neonTextColor = neonState?.let { neonPainter.colorFor(it, comboState) } ?: 0,
                    neonTextBoost = neonState?.glow?.v ?: 0f,
                    styleOneTimeSec = styleOneTimeSec,
                    styleOnePress = styleOnePressMotions[slot]?.value ?: if (down) 1f else 0f,
                    blockThemePress = blockThemePress,
                )
            }
            if (neonState != null) neonPainter.drawCore(canvas, slot.bounds, neonState, comboState)
            painter.drawGestureHints(
                canvas, slot,
                gestureHintLabel(slot.key, upward = true),
                gestureHintLabel(slot.key, upward = false),
            )
            canvas.restoreToCount(keySave)
        }
        if (blockCanvasSave >= 0) canvas.restoreToCount(blockCanvasSave)
        if (renderedKeySurfaceAlpha != activeKeyBackgroundAlpha) {
            renderedKeySurfaceAlpha = activeKeyBackgroundAlpha
            painter.setKeySurface(activeKeyBackgroundAlpha, activeKeyBackgroundFrosted)
        }
        if (fireflyEnabled) {
            val overlayInvalidate = fireflyOverlayInvalidate
            if (overlayInvalidate != null) {
                // 粒子由 Stack 级全屏覆盖层绘制，坐标覆盖候选栏、键盘与底部操作区域。
                overlayInvalidate.invoke()
            } else {
                for (keyIndex in slots.indices) {
                    fireflyField.drawKeyLit(canvas, keyIndex, 8f * metrics.density)
                }
                fireflyField.drawFireflies(canvas)
            }
        } else {
            fireflyOverlayInvalidate?.invoke()
        }
        if (crittersMoving || crittersEnabled) {
            spiderOverlayInvalidate?.invoke()
            critterField.draw(canvas)
            for (field in extraCentipedeFields) field.draw(canvas)
        }
        // 底排前沿草丛和花瓣位于按键/虫子前方。
        plantField.drawFront(canvas)
        if (side.enabled) painter.drawSide(canvas, side)
        if (isShown && sideAnimating) postInvalidateOnAnimation()
        else if (!sideAnimating) sideLastFrame = 0L
        drawHandwriting(canvas)
        if (clickBurstEnabled) keyClickBurst.draw(canvas)
        if (keyVisualStyle in 8..10) {
            if (themeShowcaseFx.drawOverlay(canvas, keyVisualStyle)) postInvalidateOnAnimation()
        }
        if (neonEnabled) neonSparks.draw(canvas)
        if (isShown && neonEnabled && (neonMoving || neonSparksMoving)) {
            postInvalidateOnAnimation()
        } else if (!neonMoving && !neonSparksMoving) {
            neonLastFrame = 0L
        }
        if (isShown && dropEnabled && dropMoving) {
            postInvalidateOnAnimation()
        } else if (!dropMoving) {
            dropLastFrame = 0L
        }
        if (isShown && waterRippleEnabled && waterMoving) {
            // 水面波动按约 30fps 更新，避免高频全网格渲染挤占按键输入帧预算。
            postInvalidateDelayed(33L)
        } else if (!waterRippleEnabled) {
            waterLastFrame = 0L
        }
        if (isShown && keyStretchEnabled && keyStretchMoving) {
            postInvalidateOnAnimation()
        } else if (!keyStretchMoving) {
            keyStretchLastFrame = 0L
        }
        if (isShown && fireflyEnabled) {
            // 常驻萤火虫以约 30fps 更新，避免与键盘其余动画争抢 60fps 帧预算。
            postInvalidateDelayed(33L)
        }
        if (isShown && (crittersMoving || crittersEnabled)) {
            // 蚂蚁与蜈蚣按 30fps 更新，关闭后淡出完成即停止刷新。
            postInvalidateDelayed(33L)
        } else if (!crittersMoving) {
            critterLastFrame = 0L
        }
        if (isShown && plantsMoving) {
            postInvalidateDelayed(33L)
        } else if (!plantsMoving) {
            plantLastFrame = 0L
        }
        if (isShown && cartoonSpringEnabled && cartoonMoving) {
            postInvalidateOnAnimation()
        } else if (!cartoonMoving) {
            cartoonLastFrame = 0L
        }
        if (isShown && clickBurstEnabled && clickBurstMoving) {
            postInvalidateOnAnimation()
        } else if (!clickBurstMoving) {
            burstLastFrame = 0L
        }
        if (isShown && jellyEnabled && (jellyMoving || jellyBreathingEnabled)) {
            // 30fps is visually smooth for a 1.2% scale pulse and avoids a 60fps idle loop.
            postInvalidateDelayed(33L)
        } else if (!jellyMoving) {
            jellyLastFrame = 0L
        }
        if (isShown && (marqueeEnabled || (glowEnabled && pressGlowStates.isNotEmpty()))) postInvalidateDelayed(32L)
        val waveAnimating = activeWaveKey?.wave?.isAnimating == true
        if (isShown && animatedNewTheme) {
            // Water-glass sheen, star twinkle and neon trace pulse animate only for these selected skins.
            postInvalidateDelayed(33L)
        } else if (isShown && (waveAnimating || styleOneMoving || styleOneEnabled)) {
            postInvalidateOnAnimation()
        } else if (!waveAnimating && activeWaveKey != null) {
            activeWaveKey = null
            lastWaveFrame = 0L
        }
        val flicking = flickSlot?.takeIf { flickArmed }
        if (flicking == null) trail.draw(canvas)
        if (flicking != null) {
            // 上滑出的是哪个字放在气泡里；`;` 兼大写那个键划出的是 Shift，键本身亮着就够了
            // 删除键的上下滑仍执行原动作，但不再弹出「清除」浮动提示。
            if (flicking.key != Key.Backspace) {
                flicking.key.flick?.let { painter.drawBubble(canvas, flicking, width, it) }
            }
        } else {
            pressed.values.filter { slot ->
                slot.key.poppable && !choicePopup.showing && when (slot.key) {
                    is Key.Letter -> settings.letterKeyTip && !trail.swiping && !surfaceCandidateMode
                    else -> settings.keyPopup
                }
            }.forEach { painter.drawBubble(canvas, it, width) }
        }
        val drawElapsedMs = (android.os.SystemClock.elapsedRealtimeNanos() - drawStartedAtNs) / 1_000_000f
        if (drawElapsedMs >= 12f) {
            android.util.Log.w("QJ_INPUT_PERF", "keyboardDraw_ms=" +
                String.format(java.util.Locale.US, "%.2f", drawElapsedMs))
        }
    }

    private fun addHandwritingPoint(x: Float, y: Float) {
        val points = handwritingCurrent ?: return
        val previous = points.lastOrNull()
        if (previous == null || hypot(x - previous.first, y - previous.second) >= resources.displayMetrics.density * 1.15f) {
            points += x to y
            // 只刷新键盘当前帧，笔迹与按键一起重绘，不清屏、不闪烁。
            invalidate()
        }
    }

    /** 用二次曲线平滑采样点，叠加粗圆头笔锋，模拟略带墨色的毛笔轨迹。 */
    private fun drawHandwriting(canvas: Canvas) {
        if (handwritingStrokes.isEmpty()) return
        val density = resources.displayMetrics.density
        handwritingStrokes.forEach { stroke ->
            if (stroke.isEmpty()) return@forEach
            if (stroke.size == 1) {
                val point = stroke.first()
                canvas.drawCircle(point.first, point.second, density * 2.8f, handwritingBrushPaint.apply { style = Paint.Style.FILL })
                handwritingBrushPaint.style = Paint.Style.STROKE
                return@forEach
            }
            val path = Path().apply {
                moveTo(stroke.first().first, stroke.first().second)
                for (index in 1 until stroke.size) {
                    val previous = stroke[index - 1]
                    val current = stroke[index]
                    if (index == stroke.lastIndex) {
                        quadTo(previous.first, previous.second, current.first, current.second)
                    } else {
                        val next = stroke[index + 1]
                        val midX = (current.first + next.first) * 0.5f
                        val midY = (current.second + next.second) * 0.5f
                        quadTo(previous.first, previous.second, midX, midY)
                    }
                }
            }
            canvas.drawPath(path, handwritingGlowPaint)
            canvas.drawPath(path, handwritingBrushPaint)
            canvas.drawPath(path, handwritingHighlightPaint)
        }
    }

    private fun trackHandwriting(event: MotionEvent): Boolean {
        val pointerIndex = event.findPointerIndex(handwritingPointer)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> if (pointerIndex >= 0) {
                if (isInsideLetterRows(event.getX(pointerIndex), event.getY(pointerIndex))) {
                    addHandwritingPoint(event.getX(pointerIndex), event.getY(pointerIndex))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP &&
                    event.getPointerId(event.actionIndex) != handwritingPointer
                ) return true
                if (pointerIndex >= 0 && isInsideLetterRows(event.getX(pointerIndex), event.getY(pointerIndex))) {
                    addHandwritingPoint(event.getX(pointerIndex), event.getY(pointerIndex))
                }
                // 抬笔只结束当前笔画；保留之前笔画，允许同一个字分多笔写。
                handwritingPointer = -1
                handwritingCurrent = null
                handwritingHandler.removeCallbacks(handwritingFinish)
                handwritingHandler.postDelayed(handwritingFinish, HANDWRITING_PAUSE_MS)
            }
            MotionEvent.ACTION_CANCEL -> {
                clearHandwriting()
            }
        }
        return true
    }

    private fun finishHandwriting() {
        if (handwritingPointer >= 0 || handwritingStrokes.isEmpty()) return
        val valid = handwritingStrokes.filter { it.size >= 2 }
        if (valid.isEmpty()) {
            clearHandwriting()
            return
        }
        val json = buildString {
            append("{\"strokes\":[")
            valid.forEachIndexed { strokeIndex, stroke ->
                if (strokeIndex > 0) append(',')
                append('[')
                stroke.forEachIndexed { pointIndex, point ->
                    if (pointIndex > 0) append(',')
                    append('[').append(point.first).append(',').append(point.second).append(']')
                }
                append(']')
            }
            append("]}")
        }
        clearHandwriting()
        listener.onHandwriting(json)
    }

    /** 手写仅限三排字母键的整体矩形区域，侧边栏、数字/功能键不参与轨迹。 */
    private fun isInsideLetterRows(x: Float, y: Float): Boolean {
        val letters = slots.filter { it.key is Key.Letter }
        if (letters.isEmpty()) return false
        val left = letters.minOf { it.bounds.left }
        val top = letters.minOf { it.bounds.top }
        val right = letters.maxOf { it.bounds.right }
        val bottom = letters.maxOf { it.bounds.bottom }
        return x >= left && x <= right && y >= top && y <= bottom
    }

    private fun clearHandwriting() {
        handwritingHandler.removeCallbacks(handwritingFinish)
        handwritingPointer = -1
        handwritingCurrent = null
        handwritingStrokes.clear()
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // ACTION_DOWN starts a fresh gesture; clear any shortcut state left by an interrupted
        // pointer sequence before the side column or a new key can consume this event.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) endEditShortcut()
        // 手写模式独占键盘按键区域的整段单指轨迹；在抬手前不触发任何按键或滑动选词。
        if (handwritingPointer >= 0) return trackHandwriting(event)
        if (side.onTouch(event, ::invalidate)) return true
        val downX = event.getX(event.actionIndex)
        val downY = event.getY(event.actionIndex)
        if (handwritingEnabled && event.actionMasked == MotionEvent.ACTION_DOWN &&
            slotAt(downX, downY)?.key is Key.Letter && isInsideLetterRows(downX, downY)
        ) {
            // 在停笔超时前再次落笔，取消提交并把新轨迹作为同一汉字的下一笔。
            handwritingHandler.removeCallbacks(handwritingFinish)
            if (handwritingStrokes.isEmpty()) listener.onHandwritingStarted()
            handwritingPointer = event.getPointerId(event.actionIndex)
            handwritingCurrent = mutableListOf<Pair<Float, Float>>().also { handwritingStrokes += it }
            addHandwritingPoint(downX, downY)
            return true
        }
        val index = event.actionIndex
        val pointer = event.getPointerId(index)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                // 滑行中别的手指落下不算；没滑开时第二根手指落下，说明在快打，这一笔不当滑行
                if (trail.swiping) return true
                trail.clear()
                val slot = slotAt(event.getX(index), event.getY(index)) ?: return true
                if (swipeOn && slot.key is Key.Letter && pressed.isEmpty()) {
                    trail.begin(pointer, event.getX(index), event.getY(index), slot.bounds.width())
                }
                // 编辑快捷手势必须从真实键帽区域起手；slotAt 会把键缝映射到最近按键，
                // 不能让键缝上的误触被解释成 X/C 等剪切、复制动作。
                if (slot.bounds.contains(event.getX(index), event.getY(index))) {
                    editShortcutOf(slot.key)?.let { action ->
                        editPointer = pointer
                        editAction = action
                        editStartX = event.getX(index)
                        editStartY = event.getY(index)
                        editTriggered = false
                    }
                }
                pressed[pointer] = slot
                if (keyEffectPrefs.getInt("keyboard_key_visual_style", 0) == 11) {
                    blockThemePressMotions.getOrPut(slot) { BlockThemePressMotion() }.apply {
                        downAt = android.view.animation.AnimationUtils.currentAnimationTimeMillis()
                        upAt = -10_000L
                    }
                }
                val showcaseStyle = if (keyEffectsMasterEnabled) keyEffectPrefs.getInt("keyboard_key_visual_style", 0) else 0
                if (showcaseStyle in 8..10) {
                    val fxIndex = slots.indexOf(slot)
                    if (fxIndex >= 0) { themeShowcaseFx.onKeyDown(showcaseStyle, fxIndex, event.getX(index), event.getY(index), slot.bounds, slots.map { it.bounds }); postInvalidateOnAnimation() }
                }
                if (keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_background_halo", false) &&
                    slot.bounds.contains(event.getX(index), event.getY(index))
                ) {
                    backgroundHalo.trigger(event.getX(index), event.getY(index))
                    postInvalidateOnAnimation()
                }
                if (keyEffectPrefs.getInt("keyboard_key_visual_style", 0) == 7) {
                    val motion = styleOnePressMotions.getOrPut(slot) { CartoonSpring(0f, 0f, 980f, 42f) }
                    motion.target = 1f
                    postInvalidateOnAnimation()
                }
                accuracyDownPoints[pointer] = event.getX(index) to event.getY(index)
                if (slot.bounds.contains(event.getX(index), event.getY(index)) &&
                    keyEffectPrefs.getBoolean("keyboard_garden_enabled", false) && keyEffectPrefs.getBoolean("keyboard_key_critters", false)
                ) {
                    syncCritterSettings()
                    critterField.onDown(event.getX(index), event.getY(index))
                    extraCentipedeFields.forEach { it.onDown(event.getX(index), event.getY(index)) }
                    postInvalidateOnAnimation()
                }
                if (keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_stretch", false) &&
                    slot.bounds.contains(event.getX(index), event.getY(index))
                ) {
                    keyStretchTouches[pointer] = KeyStretchTouch(event.getX(index), event.getY(index))
                    keyStretchMotions.getOrPut(slot) { KeyStretchMotion() }
                }
                if (slot.bounds.contains(event.getX(index), event.getY(index)) &&
                    keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_firefly", false)
                ) {
                    fireflyField.onDown(event.getX(index) + fireflyOverlayOffsetX, event.getY(index) + fireflyOverlayOffsetY)
                    postInvalidateOnAnimation()
                }
                if (slot.bounds.contains(event.getX(index), event.getY(index)) &&
                    keyEffectPrefs.getBoolean("keyboard_garden_enabled", false) && keyEffectPrefs.getBoolean("keyboard_key_plants", false)
                ) {
                    plantField.onPress(event.getX(index), event.getY(index))
                    postInvalidateOnAnimation()
                }
                if (keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_water_ripple", false) &&
                    slot.bounds.contains(event.getX(index), event.getY(index))
                ) {
                    val waterKeyIndex = slots.indexOf(slot)
                    if (waterKeyIndex >= 0) {
                        waterPointerKeys[pointer] = waterKeyIndex
                        waterSurface.onKeyDown(waterKeyIndex)
                        waterLastFrame = 0L
                        postInvalidateOnAnimation()
                    }
                }
                if (keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_neon", false)) {
                    val neon = neonKeyStates.getOrPut(slot) {
                        val hue = ((slot.bounds.centerX() / width.coerceAtLeast(1) * 300f + slot.bounds.centerY() * 0.2f) % 360f)
                        NeonState(hue)
                    }
                    neon.down()
                    comboState.hit(android.os.SystemClock.uptimeMillis() / 1000f)
                    if (comboState.burstPending) {
                        comboState.burstPending = false
                        neonSparks.emit(slot.bounds.centerX(), slot.bounds.top, 8 + comboState.count / 4)
                    }
                    postInvalidateOnAnimation()
                }
                if (keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_gravity_drop", false) &&
                    slot.bounds.contains(event.getX(index), event.getY(index))) {
                    val density = resources.displayMetrics.density.coerceAtLeast(0.01f)
                    val originX = slot.bounds.centerX()
                    val originY = slot.bounds.centerY()
                    val triggerAt = android.os.SystemClock.uptimeMillis() / 1000f
                    for (target in slots) {
                        val distanceDp = hypot(target.bounds.centerX() - originX, target.bounds.centerY() - originY) / density
                        if (distanceDp > KeyDropMotion.MAX_RANGE_DP) continue
                        val falloff = 1f - distanceDp / KeyDropMotion.MAX_RANGE_DP
                        val power = if (target === slot) 1f else falloff * falloff * 0.8f
                        val state = dropKeyMotions.getOrPut(target) { KeyDropMotion() }
                        if (state.fireAt < 0f || power > state.power) {
                            state.fireAt = triggerAt + distanceDp / KeyDropMotion.RIPPLE_SPEED_DP_PER_SEC
                            state.power = power
                        }
                    }
                    postInvalidateOnAnimation()
                }
                when (keyEffectPrefs.getInt("keyboard_key_visual_style", 0)) {
                    5 -> {
                        cartoonKeyMotions.getOrPut(slot) { CartoonKeyMotion() }
                            .down(slot.bounds, event.getX(index))
                        postInvalidateOnAnimation()
                    }
                    6 -> {
                        jellyKeyMotions.getOrPut(slot) {
                            JellyKeyMotion(slot.bounds.centerX() * 0.006f + slot.bounds.centerY() * 0.01f)
                        }.down(slot.bounds, event.getX(index), event.getY(index), jellyDp)
                        postInvalidateDelayed(16L)
                    }
                }
                if (keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_simulated_float", false)) updateFloatingTargets()
                pressGlowStates[pointer] = PressGlowState(slot)
                if (keyEffectsMasterEnabled && keyEffectPrefs.getBoolean("keyboard_key_click_wave", false) &&
                    slot.bounds.contains(event.getX(index), event.getY(index))
                ) {
                    val density = resources.displayMetrics.density
                    val wave = WaveKey(
                        rect = RectF(slot.bounds),
                        color = palette.brand,
                        dp = density,
                        corner = metrics.radius,
                    )
                    wave.press(event.getX(index), event.getY(index))
                    activeWaveKey = ActiveWaveKey(slot, pointer, wave)
                    lastWaveFrame = 0L
                    postInvalidateOnAnimation()
                }
                if (settings.keyboardCandidateSwipe && slot.key !is Key.Space &&
                    surfaceCandidatePointer < 0 && spacePointer < 0 && pressed.size == 1
                ) {
                    surfaceCandidatePointer = pointer
                    surfaceCandidateStartX = event.getX(index)
                    surfaceCandidateStartY = event.getY(index)
                    surfaceCandidateMode = false
                    surfaceCandidateCancelled = false
                    surfaceCandidateLastStep = 0
                }
                if (flickPointer < 0 && flickable(slot.key)) {
                    flickPointer = pointer
                    flickSlot = slot
                    flickX = event.getX(index)
                    flickY = event.getY(index)
                    flickArmed = false
                    flickBroken = false
                    flickDirection = 0
                }
                if (slot.key !is Key.Space) tapFeedback()
                when {
                    slot.key == Key.Backspace -> {
                        backspaceRepeatStarted = false
                        backspacePressConsumed = listener.onBackspaceDown()
                        if (!backspacePressConsumed) timer.postDelayed(repeatBackspace, REPEAT_DELAY_MS)
                    }

                    slot.key is Key.Space -> {
                        spacePointer = pointer
                        spaceAnchorX = event.getX(index)
                        spaceAnchorY = event.getY(index)
                        cursorMode = false
                        voiceMode = false
                        clipboardMode = false
                        candidateSwipeMode = false
                        candidateSwipeCancelled = false
                        candidateSwipeLastStep = 0
                        timer.postDelayed(spaceHold, if (settings.voiceHoldSpace) VOICE_HOLD_MS else LONG_PRESS_MS)
                    }

                    choicesOf(slot.key).isNotEmpty() &&
                        (slot.key !is Key.Letter || settings.letterKeyPopup) &&
                        !choicePopup.showing -> {
                        timer.removeCallbacks(longPress)
                        longPressPointer = pointer
                        longPressX = event.getX(index)
                        timer.postDelayed(longPress, LONG_PRESS_MS)
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                trackKeyStretch(event)
                activeWaveKey?.let { waveState ->
                    val wavePointerIndex = event.findPointerIndex(waveState.pointerId)
                    if (wavePointerIndex < 0 ||
                        hypot(
                            event.getX(wavePointerIndex) - waveState.wave.rect.centerX(),
                            event.getY(wavePointerIndex) - waveState.wave.rect.centerY(),
                        ) > android.view.ViewConfiguration.get(context).scaledTouchSlop * 1.5f
                    ) {
                        waveState.wave.release()
                        postInvalidateOnAnimation()
                    }
                }
                if (trackKeyboardCandidateSwipe(event)) {
                    invalidate()
                    return true
                }
                trackEditShortcut(event)
                trackFlick(event)
                trackSwipe(event)
                trackChoices(event)
                trackCursor(event)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                waterPointerKeys.remove(pointer)?.let(waterSurface::onKeyUp)
                val accuracyPoint = accuracyDownPoints.remove(pointer)
                if (pointer == surfaceCandidatePointer) {
                    if (surfaceCandidateMode) listener.onCandidateSwipeEnd(commit = true)
                    val wasGesture = surfaceCandidateMode || surfaceCandidateCancelled
                    clearSurfaceCandidateSwipe()
                    if (wasGesture) {
                        if (pointer == editPointer) endEditShortcut()
                        releasePressed(pointer)
                        if (pointer == trail.pointer) trail.clear()
                        if (pointer == flickPointer) endFlick()
                        invalidate()
                        return true
                    }
                }
                if (pointer == editPointer) {
                    val action = editAction.takeIf { editTriggered }
                    endEditShortcut()
                    if (action != null) {
                        if (pointer == flickPointer) endFlick()
                        if (pointer == trail.pointer) trail.clear()
                        releasePressed(pointer)
                        if (longPressPointer == pointer) {
                            timer.removeCallbacks(longPress)
                            longPressPointer = -1
                        }
                        clearChoiceState()
                        listener.onEditShortcut(action)
                        invalidate()
                        return true
                    }
                }
                if (pointer == flickPointer) {
                    val flicked = flickSlot?.takeIf { flickArmed }
                    val direction = flickDirection
                    endFlick()
                    if (flicked != null) {
                        touchAccuracy.clearSequence()
                        if (pointer == editPointer) endEditShortcut()
                        if (pointer == trail.pointer) trail.clear()
                        if (flicked.key == Key.Backspace) {
                            timer.removeCallbacks(repeatBackspace)
                            backspaceRepeatStarted = false
                        }
                        if (flicked.key is Key.Space) {
                            timer.removeCallbacks(spaceHold)
                            if (voiceMode) listener.onVoiceRelease(cancel = true)
                            spacePointer = -1
                            cursorMode = false
                            voiceMode = false
                            clipboardMode = false
                        }
                        releasePressed(pointer)
                        performFlick(flicked.key, direction)
                        invalidate()
                        return true
                    }
                }
                if (pointer == trail.pointer) {
                    if (trail.swiping && choicePopup.showing && longPressPointer == pointer) {
                        val pointerIndex = event.findPointerIndex(pointer)
                        if (pointerIndex >= 0) {
                            getLocationOnScreen(screenLocation)
                            val fingerX = screenLocation[0] + event.getX(pointerIndex)
                            if (!choicePopup.containsX(fingerX)) clearChoiceState()
                        }
                    }
                    // 手指仍在长按气泡范围内时，抬手应提交气泡选项；滑出气泡后才提交整键盘滑行。
                    val choosingLongPress = choicePopup.showing && longPressPointer == pointer
                    val swiped = trail.swiping && !choosingLongPress
                    if (swiped) listener.onSwipe(trail.toJson(slots))
                    trail.clear()
                    if (swiped) {
                        if (pointer == editPointer) endEditShortcut()
                        releasePressed(pointer)
                        invalidate()
                        return true
                    }
                }
                // 松手事件的坐标可能比最后一帧 MOVE 更新；释放前再做一次按钮命中检测。
                if (pointer == spacePointer && voiceMode) trackVoice(event)
                if (pointer == spacePointer && candidateSwipeMode) trackCursor(event)
                val slot = releasePressed(pointer)
                pressGlowStates[pointer]?.let { state ->
                    if (state.releasedAt == 0L) state.releasedAt = android.os.SystemClock.uptimeMillis()
                }
                val choosing = pointer == longPressPointer && choicePopup.showing
                val movedCursor = pointer == spacePointer && cursorMode
                val spoke = pointer == spacePointer && voiceMode
                val openClipboard = pointer == spacePointer && clipboardMode
                val selectedBySwipe = pointer == spacePointer && candidateSwipeMode
                val cancelledCandidateSwipe = pointer == spacePointer && candidateSwipeCancelled
                val spaceTap = pointer == spacePointer && slot?.key is Key.Space && !cursorMode && !voiceMode && !clipboardMode && !candidateSwipeMode && !candidateSwipeCancelled
                activeWaveKey?.takeIf { it.pointerId == pointer }?.let { waveState ->
                    if (slot === waveState.slot && !choosing && !movedCursor && !spoke && !openClipboard &&
                        !selectedBySwipe && !cancelledCandidateSwipe &&
                        (pointer != spacePointer || spaceTap) &&
                        !(slot.key == Key.Backspace && backspaceRepeatStarted)
                    ) {
                        waveState.wave.release()
                        postInvalidateOnAnimation()
                    } else {
                        activeWaveKey = null
                        lastWaveFrame = 0L
                    }
                }
                if (selectedBySwipe) listener.onCandidateSwipeEnd(commit = true)
                if (pointer == spacePointer) {
                    timer.removeCallbacks(spaceHold)
                    spacePointer = -1
                    cursorMode = false
                    voiceMode = false
                    clipboardMode = false
                    candidateSwipeMode = false
                    candidateSwipeCancelled = false
                    candidateSwipeLastStep = 0
                }
                if (pointer == longPressPointer) {
                    timer.removeCallbacks(longPress)
                    longPressPointer = -1
                }
                when {
                    choosing -> {
                        touchAccuracy.clearSequence()
                        val selectedKey = choiceKey
                        val selectedIndex = choicePopup.finish()
                        val selectedText = selectedIndex?.let { choiceItems.getOrNull(it) }
                        clearChoiceState()
                        if (selectedIndex != null && selectedText != null) {
                            if (selectedKey == Key.Language) listener.onLanguageChoice(selectedIndex)
                            else listener.onKeyChoice(selectedText)
                        }
                    }
                    slot?.key == Key.Backspace -> {
                        timer.removeCallbacks(repeatBackspace)
                        if (!backspacePressConsumed && !backspaceRepeatStarted) {
                            emitKeyClickBurst(event.getX(event.actionIndex), event.getY(event.actionIndex))
                            accuracyPoint?.let { point ->
                                slot?.let {
                                    touchAccuracy.recordBackspace(
                                        android.os.SystemClock.uptimeMillis(), point.first, point.second, it.bounds,
                                    )
                                }
                            } ?: touchAccuracy.clearSequence()
                            slot?.let { christmasKeyEffect?.invoke(it.bounds.centerX(), it.bounds.centerY()) }
                            listener.onKey(Key.Backspace)
                        } else touchAccuracy.clearSequence()
                        backspaceRepeatStarted = false
                        backspacePressConsumed = false
                    }
                    openClipboard -> listener.onOpenClipboard()
                    spoke -> listener.onVoiceRelease(cancel = false)
                    selectedBySwipe -> Unit
                    cancelledCandidateSwipe -> Unit
                    movedCursor -> Unit
                    spaceTap && slot?.key is Key.Space -> {
                        accuracyPoint?.let { point ->
                            slot?.let { touchAccuracy.recordOtherTap(point.first, point.second, it.bounds) }
                        } ?: touchAccuracy.clearSequence()
                        tapFeedback()
                        emitKeyClickBurst(event.getX(event.actionIndex), event.getY(event.actionIndex))
                        slot?.let { christmasKeyEffect?.invoke(it.bounds.centerX(), it.bounds.centerY()) }
                        slot?.key?.let(listener::onKey)
                    }
                    slot != null -> {
                        when (val tappedKey = slot.key) {
                            is Key.Letter -> accuracyPoint?.let { point ->
                                touchAccuracy.recordLetterTap(
                                    tappedKey.char, point.first, point.second, slot.bounds,
                                    android.os.SystemClock.uptimeMillis(),
                                )
                            } ?: touchAccuracy.clearSequence()
                            else -> accuracyPoint?.let { point ->
                                touchAccuracy.recordOtherTap(point.first, point.second, slot.bounds)
                            } ?: touchAccuracy.clearSequence()
                        }
                        emitKeyClickBurst(event.getX(event.actionIndex), event.getY(event.actionIndex))
                        christmasKeyEffect?.invoke(slot.bounds.centerX(), slot.bounds.centerY())
                        listener.onKey(slot.key)
                    }
                }
            }

            MotionEvent.ACTION_CANCEL -> release()
        }
        invalidate()
        return true
    }

    /** 将当前触点相对按下点的位移转换为橡皮筋拉伸，不参与任何输入手势判定。 */
    private fun trackKeyStretch(event: MotionEvent) {
        if (!keyEffectsMasterEnabled || !keyEffectPrefs.getBoolean("keyboard_key_stretch", false)) return
        var changed = false
        for (index in 0 until event.pointerCount) {
            val pointer = event.getPointerId(index)
            val slot = pressed[pointer] ?: continue
            val start = keyStretchTouches[pointer] ?: continue
            val dx = event.getX(index) - start.startX
            val dy = event.getY(index) - start.startY
            keyStretchMotions.getOrPut(slot) { KeyStretchMotion() }
                .drag(dx, dy, slot.bounds, resources.displayMetrics.density * 4f)
            changed = true
        }
        if (changed) {
            keyStretchLastFrame = 0L
            postInvalidateOnAnimation()
        }
    }

    /** 只有从 Z/X/C/V 键开始并明显向下滑动才触发编辑操作；水平偏移过大则交还原手势。 */
    private fun trackEditShortcut(event: MotionEvent) {
        if (editPointer < 0 || editTriggered || editAction == null) return
        // Z/X/C/V 是固定编辑快捷键，不能被自定义下滑动作覆盖。
        val at = event.findPointerIndex(editPointer)
        if (at < 0) return
        val dx = event.getX(at) - editStartX
        val dy = event.getY(at) - editStartY
        // CUT 属于破坏性操作，采用更长距离和更窄的垂直轨迹，降低误剪切；
        // COPY / SELECT_ALL / PASTE 保留原有灵敏度。
        val cutGesture = editAction == EditShortcut.CUT
        val requiredDistance = if (cutGesture) CUT_EDIT_SWIPE_DP else EDIT_SWIPE_DP
        val maxSlope = if (cutGesture) CUT_EDIT_SWIPE_MAX_SLOPE else EDIT_SWIPE_MAX_SLOPE
        if (dy > metrics.density * requiredDistance && abs(dx) < dy * maxSlope) {
            // 记录实际命中的 Z/X/C/V 动作，便于区分复制手势是否被识别成剪切。
            android.util.Log.i("QJ_EDIT_GESTURE", "down_swipe action=$editAction dx=${dx.toInt()} dy=${dy.toInt()} cutThreshold=$requiredDistance")
            editTriggered = true
            trail.clear()
            releasePressed(editPointer)
            if (longPressPointer == editPointer) {
                timer.removeCallbacks(longPress)
                longPressPointer = -1
            }
            // Z/X/C/V 下滑一旦接管手势，就收起可能已弹出的长按提示，避免悬浮气泡挡住删除手势。
            clearChoiceState()
            if (flickPointer == editPointer) endFlick()
            invalidate()
        }
    }

    private fun editShortcutOf(key: Key): EditShortcut? = when ((key as? Key.Letter)?.char?.lowercaseChar()) {
        'z' -> EditShortcut.SELECT_ALL
        'x' -> EditShortcut.CUT
        'c' -> EditShortcut.COPY
        'v' -> EditShortcut.PASTE
        else -> null
    }

    private fun endEditShortcut() {
        editPointer = -1
        editAction = null
        editTriggered = false
    }

    /** 记着的那根手指挪动：点都记上（含两帧之间的历史点），刚挪够远就转成滑行，撤掉点按的按下态、气泡与长按。 */
    private fun clearChoiceState() {
        if (choicePopup.showing) choicePopup.finish()
        choiceKey = null
        choiceItems = emptyList()
        choiceTracking = false
        timer.removeCallbacks(longPress)
        longPressPointer = -1
    }

    private fun trackSwipe(event: MotionEvent) {
        if (trail.pointer < 0) return
        val at = event.findPointerIndex(trail.pointer)
        if (at < 0) return
        for (h in 0 until event.historySize) {
            trail.add(event.getHistoricalX(at, h), event.getHistoricalY(at, h))
        }
        trail.add(event.getX(at), event.getY(at))
        if (!trail.swiping) return
        if (choicePopup.showing && longPressPointer == trail.pointer) {
            getLocationOnScreen(screenLocation)
            val fingerX = screenLocation[0] + event.getX(at)
            // 横排气泡内继续按原逻辑选字；滑出气泡左右边界后交给整键盘滑行。
            if (choicePopup.containsX(fingerX)) return
            clearChoiceState()
        }
        releasePressed(trail.pointer)
        if (longPressPointer == trail.pointer) {
            timer.removeCallbacks(longPress)
            longPressPointer = -1
        }
    }

    private fun matchesCustomGestureKey(key: Key): Boolean =
        settings.customGestureKey.split(',').any { raw ->
            when (raw.trim()) {
                "SPACE" -> key is Key.Space
                "ENTER" -> key is Key.Enter
                "BACKSPACE" -> key == Key.Backspace
                "SYMBOLS" -> key is Key.Symbols
                "SHIFT" -> key is Key.Shift
                "LANGUAGE" -> key is Key.Language
                else -> raw.trim().startsWith("LETTER_") &&
                    (key as? Key.Letter)?.char?.uppercaseChar()?.let { raw.trim() == "LETTER_$it" } == true
            }
        }

    private fun gestureAction(key: Key, upward: Boolean): Settings.GestureAction {
        // 四个编辑快捷键的下滑动作固定；自定义手势只作用于其他按键。
        if (!upward) {
            when (editShortcutOf(key)) {
                EditShortcut.SELECT_ALL -> return Settings.GestureAction.SELECT_ALL
                EditShortcut.CUT -> return Settings.GestureAction.CUT
                EditShortcut.COPY -> return Settings.GestureAction.COPY
                EditShortcut.PASTE -> return Settings.GestureAction.PASTE
                null -> Unit
            }
        }
        if (matchesCustomGestureKey(key)) {
            val custom = if (upward) settings.customGestureUp else settings.customGestureDown
            if (custom != Settings.GestureAction.DEFAULT) return custom
        }
        return when {
            key is Key.Enter -> if (upward) settings.enterSwipeUp else settings.enterSwipeDown
            key == Key.Backspace -> if (upward) settings.backspaceSwipeUp else settings.backspaceSwipeDown
            key is Key.Space -> if (upward) settings.spaceSwipeUp else settings.spaceSwipeDown
            key is Key.Symbols -> if (upward) settings.symbolsSwipeUp else settings.symbolsSwipeDown
            else -> Settings.GestureAction.DEFAULT
        }
    }

    /** 键面提示显示实际生效的动作；默认手势也显示，显式选择 NONE 则隐藏。 */
    private fun gestureHintLabel(key: Key, upward: Boolean): String? {
        val configured = gestureAction(key, upward)
        // 内建手势也要在键帽上常驻提示：逗号上滑句号、Tab 上滑回到上一格。
        if (configured == Settings.GestureAction.DEFAULT && upward) {
            if (key == Key.Tab || key == Key.TabWide) return "上一格"
            if (key is Key.Text && settings.flickSymbols && key.flick == ".") return if (chinese) "。" else "."
        }
        val action = if (configured != Settings.GestureAction.DEFAULT) configured else when {
            key == Key.Backspace && settings.flickClear && upward -> Settings.GestureAction.CLEAR_ALL
            key == Key.Backspace && settings.flickClear && !upward -> Settings.GestureAction.RESTORE_CLEAR
            key is Key.Space && !upward -> Settings.GestureAction.OPEN_CLIPBOARD
            key is Key.Letter && !upward -> when (key.char.lowercaseChar()) {
                'z' -> Settings.GestureAction.SELECT_ALL
                'x' -> Settings.GestureAction.CUT
                'c' -> Settings.GestureAction.COPY
                'v' -> Settings.GestureAction.PASTE
                else -> Settings.GestureAction.NONE
            }
            else -> Settings.GestureAction.NONE
        }
        return when (action) {
            Settings.GestureAction.DEFAULT, Settings.GestureAction.NONE -> null
            // 直接复用设置项完整名称，避免提示文案与实际执行动作不一致。
            else -> action.label
        }
    }

    private fun flickable(key: Key): Boolean {
        val up = gestureAction(key, upward = true)
        val down = gestureAction(key, upward = false)
        // NONE 是显式禁用，但仍要接管该方向，防止落回按键原生动作。
        val custom = up != Settings.GestureAction.DEFAULT || down != Settings.GestureAction.DEFAULT
        return key == Key.Tab || key == Key.TabWide || custom || (key as? Key.Letter)?.flickShift == true ||
            (settings.flickSymbols && key.flick != null) ||
            (settings.flickClear && key == Key.Backspace)
    }

    /**
     * 上滑的那根手指挪动：只看方向不看落在哪一列，单手拇指划出的斜线也算（#882）。
     * 一离开按下的那一点就得在往上的扇形里，往上划够 [FLICK_DP] 算上滑；中途偏出扇形（横着走、往下、拐弯）就作废，
     * 交给滑行（[SwipeTrail]）或点按，所以跨键的滑行不会被当成上滑。
     * 刚往上走就撤掉等着的长按：慢慢往斜上划时长按先到点弹出气泡，手指再一歪就选上了气泡左边的大写。
     */
    private fun trackFlick(event: MotionEvent) {
        if (flickSlot == null || flickBroken) return
        // 长按空格已经进入语音模式后，所有移动都交给语音面板的撤销/完成命中检测，
        // 不再被空格上下滑手势抢占并提前关闭面板。
        if (flickSlot?.key is Key.Space && voiceMode) return
        val at = event.findPointerIndex(flickPointer)
        if (at < 0 || choicePopup.showing) return
        for (h in 0 until event.historySize) followFlick(event.getHistoricalX(at, h), event.getHistoricalY(at, h))
        followFlick(event.getX(at), event.getY(at))
    }

    private fun followFlick(x: Float, y: Float) {
        if (flickBroken) return
        val vertical = flickY - y // 正数为上滑，负数为下滑
        val side = abs(x - flickX)
        val distance = hypot(x - flickX, vertical)
        // 按下附近的抖动不算方向
        if (distance < metrics.density * TRACK_SLOP_DP) return

        val key = flickSlot?.key ?: return
        val isBackspace = key == Key.Backspace
        val downAction = gestureAction(key, upward = false)
        // Z/X/C/V 的下滑由 editPointer 专用路径处理，不交给通用 flick，避免复制被其他编辑动作覆盖。
        val allowsDown = isBackspace || (downAction != Settings.GestureAction.DEFAULT && editShortcutOf(key) == null)
        if (flickDirection == 0) {
            if (side > abs(vertical) * FLICK_SLOPE || vertical == 0f || (vertical < 0f && !allowsDown)) {
                flickBroken = true
                flickArmed = false
                return
            }
            flickDirection = if (vertical > 0f) 1 else -1
            if (isBackspace && flickDirection > 0) timer.removeCallbacks(repeatBackspace)
            if (key is Key.Space) {
                // 自定义空格上下滑优先于长按语音、剪贴板和光标手势。
                timer.removeCallbacks(spaceHold)
                if (voiceMode) listener.onVoiceRelease(cancel = true)
                spacePointer = -1
                cursorMode = false
                voiceMode = false
                clipboardMode = false
            }
        } else if ((vertical > 0f && flickDirection < 0) || (vertical < 0f && flickDirection > 0)) {
            // 方向一旦确定就不允许中途反向，避免误触发。
            flickBroken = true
            flickArmed = false
            return
        }

        if (side > abs(vertical) * FLICK_SLOPE) {
            flickBroken = true
            flickArmed = false
            return
        }
        if (longPressPointer == flickPointer) {
            timer.removeCallbacks(longPress)
            longPressPointer = -1
        }
        flickArmed = abs(vertical) > metrics.density * FLICK_DP
        // 删除键达到任一方向的阈值后停止连删，抬手执行清空或恢复。
        if (flickArmed && isBackspace) timer.removeCallbacks(repeatBackspace)
    }

    private fun endFlick() {
        flickPointer = -1
        flickSlot = null
        flickArmed = false
        flickBroken = false
        flickDirection = 0
    }

    private fun clearSurfaceCandidateSwipe() {
        surfaceCandidatePointer = -1
        surfaceCandidateMode = false
        surfaceCandidateCancelled = false
        surfaceCandidateLastStep = 0
    }

    /** 键盘区域横向滑动复用空格键候选预选回调；竖向偏移达到阈值即取消且不触发按键。 */
    private fun trackKeyboardCandidateSwipe(event: MotionEvent): Boolean {
        val pointer = surfaceCandidatePointer
        if (pointer < 0) return false
        val at = event.findPointerIndex(pointer)
        if (at < 0) return false
        val dx = event.getX(at) - surfaceCandidateStartX
        val dy = event.getY(at) - surfaceCandidateStartY
        val slop = metrics.density * TRACK_SLOP_DP
        if (surfaceCandidateCancelled) return true
        if (!surfaceCandidateMode && abs(dx) >= metrics.density * CANDIDATE_SWIPE_START_DP && abs(dx) >= abs(dy) * .65f) {
            // 达到横滑阈值后先由候选手势接管；轻微上下漂移不取消本次横滑；即使当前没有候选，也不能再把整段滑动
            // 回退成普通按键点击，否则用户会感觉手势没有生效、还会误输入一个字母。
            val started = listener.onCandidateSwipeStart()
            surfaceCandidateMode = started
            if (!started) surfaceCandidateCancelled = true
            releasePressed(pointer)
            if (pointer == trail.pointer) trail.clear()
            if (pointer == flickPointer) endFlick()
            if (pointer == editPointer) endEditShortcut()
            // Candidate swipes take ownership of this pointer. Dismiss any key-tip/long-press
            // popup at the hand-off so it cannot remain visible after the gesture ends.
            clearChoiceState()
            timer.removeCallbacks(repeatBackspace)
            backspaceRepeatStarted = false
            backspacePressConsumed = false
            if (!started) return true
        }
        if (!surfaceCandidateMode) return false
        val currentStep = (dx / (metrics.density * CANDIDATE_SWIPE_STEP_DP)).toInt()
        val delta = currentStep - surfaceCandidateLastStep
        if (delta != 0) {
            surfaceCandidateLastStep = currentStep
            listener.onCandidateSwipe(delta)
        }
        return true
    }

    /** 自定义动作优先；DEFAULT 才回退到原有按键手势，NONE 吞掉该方向但不执行动作。 */
    private fun performFlick(key: Key, direction: Int) {
        val upward = direction > 0
        val action = gestureAction(key, upward)
        if (action != Settings.GestureAction.DEFAULT) {
            if (action != Settings.GestureAction.NONE) listener.onGestureAction(action)
            return
        }
        when {
            key == Key.Backspace && !upward -> listener.onGestureAction(Settings.GestureAction.RESTORE_CLEAR)
            key == Key.Backspace -> listener.onClearAll()
            (key == Key.Tab || key == Key.TabWide) && upward -> listener.onKey(Key.TabPrevious)
            upward && (key as? Key.Letter)?.flickShift == true -> listener.onKey(Key.Shift)
            upward -> key.flick?.let(listener::onKeyChoice)
        }
    }

    /** 长按气泡里的项：中英键是语言名，其余是键自己的。 */
    private fun choicesOf(key: Key) = if (key == Key.Language) languageChoices else key.choices

    /** 长按到点：那根手指还按在这个键上就弹气泡，不滑直接抬手出 [Key.initialChoice]。字母键的气泡对着键居中。 */
    private fun openChoices() {
        val slot = pressed[longPressPointer] ?: return
        val key = slot.key
        // 该开关只控制字母键长按选择气泡；其他按键（如中英键）仍保留原有长按功能。
        if (key is Key.Letter && !settings.letterKeyPopup) return
        choiceKey = key
        choiceItems = choicesOf(key)
        if (choiceItems.isEmpty()) return
        choiceTracking = false
        Haptics.hold(context)
        getLocationOnScreen(screenLocation)
        choicePopup.show(
            choiceItems.map { ChoicePopup.Item(it) },
            initial = when {
                key == Key.Language -> languageChoice
                key is Key.Letter && settings.longPressUpper -> 0
                else -> key.initialChoice
            },
            fingerScreenX = screenLocation[0] + slot.bounds.centerX(),
            bottom = slot.bounds.top,
            centred = key is Key.Letter,
            vertical = key == Key.Language,
        )
        choiceAnchorX = screenLocation[0] + longPressX
        choiceAnchorY = screenLocation[1] + slot.bounds.centerY()
        invalidate()
    }

    /** 气泡开着：那根手指横向（中英键的语言气泡是竖排，往上）滑到哪项选哪项，往下滑出一行算取消。 */
    private fun trackChoices(event: MotionEvent) {
        if (!choicePopup.showing) return
        val at = event.findPointerIndex(longPressPointer)
        val slot = pressed[longPressPointer]
        if (at < 0 || slot == null) return
        getLocationOnScreen(screenLocation)
        val x = screenLocation[0] + event.getX(at)
        val y = screenLocation[1] + event.getY(at)
        // 手指难免抖一点，挪开一段才开始选，不然没动就跳到别的项上
        val moved = if (choiceKey == Key.Language) abs(y - choiceAnchorY) else abs(x - choiceAnchorX)
        if (moved > metrics.density * TRACK_SLOP_DP) choiceTracking = true
        if (!choiceTracking) return
        choicePopup.track(
            x,
            cancelled = event.getY(at) > slot.bounds.bottom + metrics.rowHeight,
            fingerScreenY = y,
        )
    }

    /** 按住空格不动到点：开着「长按空格说话」先试语音，开不起来（还不能用、没权限）退回挪光标（挪光标也关着就当普通空格）。 */
    private fun onSpaceHold() {
        if (spacePointer < 0 || cursorMode || voiceMode || clipboardMode) return
        if (settings.voiceHoldSpace && listener.onVoiceHold()) {
            activeWaveKey = null
            lastWaveFrame = 0L
            voiceMode = true
            Haptics.hold(context)
            invalidate()
            return
        }
        if (settings.spaceCursor) {
            activeWaveKey = null
            lastWaveFrame = 0L
            enterCursorMode()
        }
    }

    /** 按着空格说话：手指挪到哪儿交给语音面板（它盖在键盘上，按屏幕坐标对）。 */
    private fun trackVoice(event: MotionEvent) {
        val at = event.findPointerIndex(spacePointer)
        if (at < 0) return
        getLocationOnScreen(screenLocation)
        listener.onVoiceDrag(screenLocation[0] + event.getX(at), screenLocation[1] + event.getY(at))
    }

    /** 按住空格到点：进挪光标。 */
    private fun enterCursorMode() {
        if (spacePointer < 0 || cursorMode) return
        cursorMode = true
        Haptics.hold(context)
    }

    /** 按着空格横着滑：横向滑开一段（比竖向多）就进挪光标，之后每 [CURSOR_STEP_DP] 挪一格。 */
    private fun trackCursor(event: MotionEvent) {
        if (voiceMode) return trackVoice(event)
        if (clipboardMode) return
        val at = event.findPointerIndex(spacePointer)
        if (at < 0) return
        val dx = event.getX(at) - spaceAnchorX
        val step = metrics.density * CURSOR_STEP_DP
        val dy = event.getY(at) - spaceAnchorY
        // 候选横滑一旦接管，允许手指在未抬起前伴随上下漂移；抬手提交，系统取消才撤销。
        // 无拼音且存在候选时，候选滑动必须先于光标移动判断。
        // 旧逻辑等到 24dp 才尝试候选，但光标在 14dp 就已进入 cursorMode，
        // 导致后续滑动永远无法切换候选；长按已进入光标模式时也应允许候选手势接管。
        if (!candidateSwipeMode &&
            abs(dx) >= metrics.density * CANDIDATE_SWIPE_START_DP &&
            abs(dx) >= abs(dy) * .65f
        ) {
            timer.removeCallbacks(spaceHold)
            val started = listener.onCandidateSwipeStart()
            if (started) {
                candidateSwipeMode = true
                cursorMode = false
                candidateSwipeLastStep = 0
            }
        }
        if (candidateSwipeMode) {
            val currentStep = (dx / (metrics.density * CANDIDATE_SWIPE_STEP_DP)).toInt()
            val delta = currentStep - candidateSwipeLastStep
            if (delta != 0) {
                candidateSwipeLastStep = currentStep
                listener.onCandidateSwipe(delta)
            }
            return
        }
        // 空格键明显向下滑时打开剪贴板；优先于横向挪光标，且不依赖「空格移动光标」设置。
        if (!cursorMode && gestureAction(Key.Space(), upward = false) == Settings.GestureAction.DEFAULT &&
            dy > metrics.density * SPACE_CLIPBOARD_SWIPE_DP && dy > abs(dx) * SPACE_CLIPBOARD_SLOPE) {
            clipboardMode = true
            timer.removeCallbacks(spaceHold)
            invalidate()
            return
        }
        if (!cursorMode && settings.spaceCursor && abs(dx) > step && abs(dx) > abs(dy)) enterCursorMode()
        if (!cursorMode) return
        val steps = (dx / step).toInt()
        if (steps == 0) return
        spaceAnchorX += steps * step
        listener.onCursorMove(steps)
    }

    private fun release() {
        if (surfaceCandidateMode) listener.onCandidateSwipeEnd(commit = false)
        clearSurfaceCandidateSwipe()
        pressed.values.distinct().forEach { keyStretchMotions[it]?.release() }
        keyStretchTouches.clear()
        pressed.clear()
        accuracyDownPoints.clear()
        waterPointerKeys.values.forEach(waterSurface::onKeyUp)
        waterPointerKeys.clear()
        touchAccuracy.clearSequence()
        fireflyField.onUp()
        updateFloatingTargets()
        pressGlowStates.clear()
        stopWaveAnimations()
        trail.clear()
        endFlick()
        endEditShortcut()
        timer.removeCallbacks(repeatBackspace)
        backspaceRepeatStarted = false
        timer.removeCallbacks(longPress)
        timer.removeCallbacks(spaceHold)
        // 说着话的手指被系统收走（来电、键盘重建）：当取消
        if (voiceMode) listener.onVoiceRelease(cancel = true)
        if (candidateSwipeMode) listener.onCandidateSwipeEnd(commit = false)
        spacePointer = -1
        cursorMode = false
        voiceMode = false
        clipboardMode = false
        candidateSwipeMode = false
        candidateSwipeCancelled = false
        candidateSwipeLastStep = 0
        clearChoiceState()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        waterSurface = WaterSurface(resources.displayMetrics.density)
        waterSurface.area.set(0f, 0f, width.toFloat(), height.toFloat())
        waterSurface.setKeys(slots.map { it.bounds })
        timer.removeCallbacks(fireflySkinTick)
        fireflySkinTick.run()
    }

    override fun onDetachedFromWindow() {
        timer.removeCallbacks(fireflySkinTick)
        // Detached view can no longer receive ACTION_UP; reset per-key Block spring state
        // so a stale pressed/release timestamp cannot replay a spring on next attachment.
        blockThemePressMotions.clear()
        // Clear virtual accessibility state while the keyboard is still attached to its parent.
        val focusedKey = accessibilityFocusedKey
        accessibilityFocusedKey = -1
        if (focusedKey >= 0) {
            sendVirtualAccessibilityEvent(focusedKey, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
        }

        val focusedSideItem = accessibilityFocusedSideItem
        accessibilityFocusedSideItem = -1
        if (focusedSideItem >= 0) {
            sendSideAccessibilityEvent(focusedSideItem, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
        }

        if (accessibilityFocusedSideScroll) {
            accessibilityFocusedSideScroll = false
            sendSideScrollAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
        }

        val hovered = hoveredAccessibilityKey
        hoveredAccessibilityKey = -1
        if (hovered >= SIDE_ACCESSIBILITY_BASE) {
            sendSideAccessibilityEvent(hovered - SIDE_ACCESSIBILITY_BASE, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        } else if (hovered >= 0) {
            sendVirtualAccessibilityEvent(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        }

        stopWaveAnimations()
        waterSurface.release()
        gardenEcoRuntime.persistence.flush()
        fireflyField.clear()
        fireflyLastFrame = 0L
        neonPainter.clearCache()
        neonKeyStates.clear()
        neonSparks.clear()
        super.onDetachedFromWindow()
        release()
    }

    private fun tapFeedback() {
        Haptics.tap(context)
    }

    /**
     * 键之间的缝仍映射最近键；开启「按得更准」后，先按本机触点偏移平移命中区，
     * 再按当前引擎 preedit 的拼音前缀与本机纠错统计轻微扩张高概率字母键。
     * 原始绘制 bounds 不变，不影响键帽、动画、滑行轨迹与视觉布局。
     */
    private fun slotAt(x: Float, y: Float): KeySlot? {
        // 原版 BlockKeyboardView 在透视后的画面上触摸，先逆矩阵还原到布局坐标。
        var hitX = x
        var hitY = y
        if (keyEffectsMasterEnabled && keyEffectPrefs.getInt("keyboard_key_visual_style", 0) == 11) {
            val inverse = Matrix()
            if (blockThemePerspective.invert(inverse)) {
                val point = floatArrayOf(x, y)
                inverse.mapPoints(point)
                hitX = point[0]
                hitY = point[1]
            }
        }
        val offsetX = touchAccuracy.hitOffsetX()
        val offsetY = touchAccuracy.hitOffsetY()
        var best: KeySlot? = null
        var bestScore = Float.MAX_VALUE
        for (slot in slots) {
            val bounds = slot.bounds
            val shiftX = bounds.width() * offsetX
            val shiftY = bounds.height() * offsetY
            val left = bounds.left + shiftX
            val right = bounds.right + shiftX
            val top = bounds.top + shiftY
            val bottom = bounds.bottom + shiftY
            val (expandX, expandY) = (slot.key as? Key.Letter)?.let {
                touchAccuracy.expansion(it.char, bounds)
            } ?: (0f to 0f)
            val dx = maxOf(left - hitX, 0f, hitX - right)
            val dy = maxOf(top - hitY, 0f, hitY - bottom)
            val inBase = hitX >= left && hitX <= right && hitY >= top && hitY <= bottom
            val inExpanded = hitX >= left - expandX && hitX <= right + expandX &&
                hitY >= top - expandY && hitY <= bottom + expandY
            val score = when {
                inBase -> 0f
                inExpanded -> 0.0001f + dx * dx + dy * dy
                else -> {
                    val ex = maxOf(left - expandX - hitX, 0f, hitX - right - expandX)
                    val ey = maxOf(top - expandY - hitY, 0f, hitY - bottom - expandY)
                    ex * ex + ey * ey
                }
            }
            if (score < bestScore) {
                bestScore = score
                best = slot
            }
        }
        return best
    }

    private companion object {
        const val SIDE_ACCESSIBILITY_SCROLL_ID = 9999
        const val SIDE_ACCESSIBILITY_BASE = 10000
        const val HANDWRITING_PAUSE_MS = 520L
        const val PRESS_GLOW_FADE_MS = 220L
        const val REPEAT_DELAY_MS = 400L
        const val REPEAT_INTERVAL_MS = 50L
        const val LONG_PRESS_MS = 350L

        /** 按住空格不动这么久进语音（开着「长按空格说话」时）。 */
        const val VOICE_HOLD_MS = 400L
        const val TRACK_SLOP_DP = 10f

        /** 往上划多远算上滑：点按时手指一般挪不到 10dp，再长短距离一划就够不着。 */
        const val FLICK_DP = 18f
        const val EDIT_SWIPE_DP = 26f
        const val EDIT_SWIPE_MAX_SLOPE = 1.35f
        const val CUT_EDIT_SWIPE_DP = 38f
        const val CUT_EDIT_SWIPE_MAX_SLOPE = .9f

        /**
         * 上滑的扇形：横向挪的不超过往上的这么多倍，约偏离竖直 50°（tan 50° ≈ 1.2），比横竖一样多（45°）再宽一点，
         * 给单手拇指的斜线留余量；再宽就和往斜上走的滑行分不开了。
         */
        const val FLICK_SLOPE = 1.2f
        const val CURSOR_STEP_DP = 14f
        const val CANDIDATE_SWIPE_START_DP = 12f
        const val CANDIDATE_SWIPE_STEP_DP = 15f
        const val SPACE_CLIPBOARD_SWIPE_DP = 22f
        const val SPACE_CLIPBOARD_SLOPE = 1.2f
    }
}
