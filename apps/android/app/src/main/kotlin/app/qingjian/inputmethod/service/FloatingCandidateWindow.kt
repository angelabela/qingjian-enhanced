package app.qingjian.inputmethod.service

import android.app.Dialog
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.view.inputmethod.CursorAnchorInfo
import app.qingjian.inputmethod.candidates.CandidateBarView
import app.qingjian.inputmethod.candidates.CandidateTextStyleEngine
import app.qingjian.inputmethod.candidates.StripSource
import app.qingjian.inputmethod.core.frame.Candidate
import app.qingjian.inputmethod.settings.Settings
import app.qingjian.inputmethod.settings.ToolbarTool
import app.qingjian.inputmethod.theme.Palette
import kotlin.math.roundToInt
import kotlin.math.max

/**
 * 光标旁的候选浮窗。内容直接复用 CandidateBarView，因此候选入场、文字样式、
 * 选中框、横向滑动、长按释义和候选点击都与原候选栏使用同一套实现。
 */
internal class FloatingCandidateWindow(
    private val context: Context,
    palette: Palette,
    settings: Settings,
    source: StripSource,
    listener: CandidateBarView.Listener,
    textStyles: CandidateTextStyleEngine.Config,
    entryEffect: Int,
) {
    private val density = context.resources.displayMetrics.density
    // 保留构造时传入的主题底色，供浮窗设置变更时重绘背景使用。
    private val surfaceColor = palette.surface
    private fun dp(value: Float): Int = (value * density).roundToInt()
    private val candidateView = CandidateBarView(
        context,
        palette,
        settings.candidateFontSize / 20f,
        source,
        emptyList(),
        listener,
        settings.candidateFontWeight,
        true,
        textStyles,
        entryEffect,
        compactFloating = true,
        keepFloatingVisible = true,
    ).apply {
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private var visualSettings = settings
    private val windowBackground = GradientDrawable().apply {
        val alpha = (settings.floatingCandidateOpacity.coerceIn(20, 95) * 255 / 100).coerceIn(1, 255)
        setColor((palette.surface and 0x00FFFFFF) or (alpha shl 24))
        cornerRadius = dp(18f).toFloat()
        setStroke(dp(1f), palette.brand and 0x88FFFFFF.toInt())
    }
    // 外框独立于候选绘制层，模糊与半透明背景只属于这个小窗口。
    private val windowContent = FrameLayout(context).apply {
        background = android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT)
        elevation = dp(12f).toFloat()
        clipToOutline = false
        addView(candidateView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        ).apply { setMargins(dp(1f), dp(1f), dp(1f), dp(1f)) })
    }

    private val screenWidth = context.resources.displayMetrics.widthPixels
    private val screenHeight = context.resources.displayMetrics.heightPixels
    private val windowWidth = minOf(dp(320f), (screenWidth - dp(16f)).coerceAtLeast(dp(160f)))
    private val windowHeight = candidateView.barHeight.roundToInt() + dp(2f)
    @Suppress("DEPRECATION")
    private val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        WindowManager.LayoutParams.TYPE_PHONE
    }
    // 用真正的浮动 Window 承载内容，才能调用 Window.setBackgroundBlurRadius；
    // 该 API 只模糊窗口边界内的背景，不会像 LayoutParams.setBlurBehindRadius 那样模糊整屏。
    private val dialog = Dialog(context, android.R.style.Theme_Translucent_NoTitleBar).apply {
        setContentView(windowContent)
        setCancelable(false)
        setCanceledOnTouchOutside(false)
    }
    private val overlayWindow = requireNotNull(dialog.window).apply {
        // 系统背景模糊默认按窗口矩形计算；让 DecorView 的 outline 使用同一圆角背景，
        // 使背景模糊、窗口内容与触摸/绘制裁剪共享圆角边界。
        decorView.background = windowBackground
        decorView.clipToOutline = true
        decorView.outlineProvider = ViewOutlineProvider.BACKGROUND
        (decorView as? ViewGroup)?.apply {
            clipChildren = true
            clipToPadding = true
        }
    }
    private val params = (overlayWindow.attributes as WindowManager.LayoutParams).apply {
        width = windowWidth
        height = windowHeight
        type = windowType
        flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        format = PixelFormat.TRANSLUCENT
        gravity = Gravity.TOP or Gravity.START
        title = "QingjianFloatingCandidates"
    }.also {
        overlayWindow.setBackgroundDrawable(windowBackground)
        overlayWindow.decorView.background = windowBackground
        overlayWindow.decorView.clipToOutline = true
        overlayWindow.decorView.outlineProvider = ViewOutlineProvider.BACKGROUND
        (overlayWindow.decorView as? ViewGroup)?.apply {
            clipChildren = true
            clipToPadding = true
        }
        overlayWindow.setDimAmount(0f)
        if (Build.VERSION.SDK_INT >= 31) {
            overlayWindow.setBackgroundBlurRadius(dp(settings.floatingCandidateBlurRadius.toFloat()))
        }
        overlayWindow.attributes = it
    }

    private var cursorKnown = false
    private var requestedVisible = false
    private var cursorX = 0
    private var cursorTop = 0
    private var cursorBottom = 0
    private var lastPreedit = ""
    private var lastCandidates: List<Candidate> = emptyList()

    val canDisplay: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            android.provider.Settings.canDrawOverlays(context)
    val hasCursor: Boolean get() = cursorKnown
    val isShowing: Boolean get() = dialog.isShowing

    fun show(preedit: String, candidates: List<Candidate>, animate: Boolean = true) {
        val latestSettings = Settings.load(context)
        if (latestSettings.floatingCandidateBlurRadius != visualSettings.floatingCandidateBlurRadius ||
            latestSettings.floatingCandidateOpacity != visualSettings.floatingCandidateOpacity
        ) refreshAppearance(latestSettings)
        lastPreedit = preedit
        lastCandidates = candidates.toList()
        if (lastCandidates.isEmpty() || !canDisplay) {
            hide()
            return
        }
        requestedVisible = true
        candidateView.show("", lastCandidates, animate)
        if (cursorKnown) attachOrUpdate()
    }

    fun updateCursor(info: CursorAnchorInfo) {
        if (!canDisplay) {
            cursorKnown = false
            removeView()
            return
        }
        // 删除文本/编辑器重排光标时，系统可能短暂报告不可见区域。
        // 已有有效锚点时保留上一次位置，不 dismiss Dialog，避免下一帧重新创建窗口。
        if (info.insertionMarkerFlags and CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION != 0) {
            if (!cursorKnown) removeView()
            return
        }
        val marker = floatArrayOf(
            info.insertionMarkerHorizontal,
            info.insertionMarkerTop,
            info.insertionMarkerHorizontal,
            info.insertionMarkerBottom,
        )
        info.matrix.mapPoints(marker)
        if (marker.any { !it.isFinite() } || marker[0] < 0f || marker[1] < 0f || marker[3] < marker[1]) {
            // 短暂无效的坐标不应关闭已显示的候选窗；等下一帧有效坐标再更新位置。
            if (!cursorKnown) removeView()
            return
        }
        cursorX = marker[0].roundToInt()
        cursorTop = marker[1].roundToInt()
        cursorBottom = marker[3].roundToInt()
        cursorKnown = true
        if (lastCandidates.isNotEmpty()) attachOrUpdate()
    }

    private fun attachOrUpdate() {
        if (!requestedVisible || !cursorKnown || lastCandidates.isEmpty() || !canDisplay) {
            removeView()
            return
        }
        val gap = dp(8f)
        val margin = dp(8f)
        val rightSpace = (screenWidth - cursorX - gap - margin).coerceAtLeast(0)
        val leftSpace = (cursorX - gap - margin).coerceAtLeast(0)
        val belowSpace = (screenHeight - cursorBottom - gap - margin).coerceAtLeast(0)
        val aboveSpace = (cursorTop - gap - margin).coerceAtLeast(0)
        val side = when {
            rightSpace >= dp(150f) -> "right"
            leftSpace >= dp(150f) -> "left"
            belowSpace >= windowHeight -> "below"
            aboveSpace >= windowHeight -> "above"
            maxOf(rightSpace, leftSpace) >= maxOf(belowSpace, aboveSpace) ->
                if (rightSpace >= leftSpace) "right" else "left"
            else -> if (belowSpace >= aboveSpace) "below" else "above"
        }
        when (side) {
            "right" -> {
                params.width = minOf(windowWidth, rightSpace.coerceAtLeast(dp(96f)))
                params.height = windowHeight
                params.x = (cursorX + gap).coerceIn(margin, (screenWidth - params.width - margin).coerceAtLeast(margin))
                params.y = (((cursorTop + cursorBottom) / 2) - params.height / 2)
                    .coerceIn(margin, (screenHeight - params.height - margin).coerceAtLeast(margin))
            }
            "left" -> {
                params.width = minOf(windowWidth, leftSpace.coerceAtLeast(dp(96f)))
                params.height = windowHeight
                params.x = (cursorX - params.width - gap).coerceIn(margin, (screenWidth - params.width - margin).coerceAtLeast(margin))
                params.y = (((cursorTop + cursorBottom) / 2) - params.height / 2)
                    .coerceIn(margin, (screenHeight - params.height - margin).coerceAtLeast(margin))
            }
            "below" -> {
                params.width = windowWidth
                params.height = minOf(windowHeight, belowSpace.coerceAtLeast(dp(44f)))
                params.x = (cursorX - params.width / 2).coerceIn(margin, (screenWidth - params.width - margin).coerceAtLeast(margin))
                params.y = (cursorBottom + gap).coerceIn(margin, (screenHeight - params.height - margin).coerceAtLeast(margin))
            }
            else -> {
                params.width = windowWidth
                params.height = minOf(windowHeight, aboveSpace.coerceAtLeast(dp(44f)))
                params.x = (cursorX - params.width / 2).coerceIn(margin, (screenWidth - params.width - margin).coerceAtLeast(margin))
                params.y = (cursorTop - params.height - gap).coerceIn(margin, (screenHeight - params.height - margin).coerceAtLeast(margin))
            }
        }
        runCatching {
            if (!dialog.isShowing) dialog.show()
            overlayWindow.attributes = params
        }
    }

    fun refreshTextEffects(settings: Settings) {
        candidateView.refreshTextEffects(settings)
        refreshAppearance(settings)
    }

    /** 实时更新浮窗自身的磨砂半径与底色透明度，不改变宿主屏幕或输入法面板背景。 */
    fun refreshAppearance(next: Settings) {
        visualSettings = next
        val alpha = (next.floatingCandidateOpacity.coerceIn(20, 95) * 255 / 100).coerceIn(1, 255)
        windowBackground.setColor((surfaceColor and 0x00FFFFFF) or (alpha shl 24))
        if (Build.VERSION.SDK_INT >= 31) {
            // 只模糊浮窗矩形范围内透出的背景，不对窗口后方整屏启用模糊。
            overlayWindow.setBackgroundBlurRadius(dp(next.floatingCandidateBlurRadius.toFloat()))
        }
        windowContent.invalidate()
        if (dialog.isShowing) runCatching { overlayWindow.attributes = params }
    }

    fun beginCandidateBrowsing() = candidateView.beginCandidateBrowsing()

    fun setGestureSelection(index: Int) = candidateView.setGestureSelection(index)

    fun animateCandidateCommit(index: Int) = candidateView.animateCandidateCommit(index)

    private fun removeView() {
        runCatching {
            if (dialog.isShowing) dialog.dismiss()
        }
    }

    fun hide() {
        requestedVisible = false
        removeView()
    }

    fun clear() {
        hide()
        cursorKnown = false
        cursorX = 0
        cursorTop = 0
        cursorBottom = 0
        lastPreedit = ""
        lastCandidates = emptyList()
    }

    fun destroy() = clear()
}
