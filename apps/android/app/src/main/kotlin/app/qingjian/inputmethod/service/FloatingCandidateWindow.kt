package app.qingjian.inputmethod.service

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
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
    private fun dp(value: Float): Int = (value * density).roundToInt()
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val candidateView = CandidateBarView(
        context,
        palette,
        settings.candidateFontSize / 20f,
        source,
        settings.toolbar,
        listener,
        settings.candidateFontWeight,
        false,
        textStyles,
        entryEffect,
    ).apply {
        background = GradientDrawable().apply {
            setColor(palette.surface)
            cornerRadius = dp(18f).toFloat()
            setStroke(dp(1f), palette.brand and 0x55FFFFFF)
        }
        elevation = dp(12f).toFloat()
        clipToOutline = true
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private val screenWidth = context.resources.displayMetrics.widthPixels
    private val screenHeight = context.resources.displayMetrics.heightPixels
    private val windowWidth = minOf(dp(320f), (screenWidth - dp(24f)).coerceAtLeast(dp(180f)))
    private val windowHeight = candidateView.barHeight.roundToInt().coerceAtLeast(dp(52f))
    @Suppress("DEPRECATION")
    private val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        WindowManager.LayoutParams.TYPE_PHONE
    }
    private val params = WindowManager.LayoutParams(
        windowWidth,
        windowHeight,
        windowType,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "QingjianFloatingCandidates"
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
    val isShowing: Boolean get() = candidateView.isAttachedToWindow

    fun show(preedit: String, candidates: List<Candidate>, animate: Boolean = true) {
        lastPreedit = preedit
        lastCandidates = candidates.toList()
        if (lastCandidates.isEmpty() || !canDisplay) {
            hide()
            return
        }
        requestedVisible = true
        candidateView.show(lastPreedit, lastCandidates, animate)
        if (cursorKnown) attachOrUpdate()
    }

    fun updateCursor(info: CursorAnchorInfo) {
        if (!canDisplay ||
            info.insertionMarkerFlags and CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION != 0
        ) {
            cursorKnown = false
            removeView()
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
            cursorKnown = false
            hide()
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
        val rightSpace = screenWidth - cursorX - gap - margin
        val leftSpace = cursorX - gap - margin
        val placeRight = rightSpace >= leftSpace
        params.width = minOf(windowWidth, max(leftSpace, rightSpace).coerceAtLeast(dp(180f)))
        val desiredX = if (placeRight) cursorX + gap else cursorX - params.width - gap
        val desiredY = ((cursorTop + cursorBottom) / 2) - windowHeight / 2
        params.x = desiredX.coerceIn(margin, (screenWidth - params.width - margin).coerceAtLeast(margin))
        params.y = desiredY.coerceIn(margin, (screenHeight - windowHeight - margin).coerceAtLeast(margin))
        runCatching {
            if (candidateView.isAttachedToWindow) {
                windowManager.updateViewLayout(candidateView, params)
            } else {
                windowManager.addView(candidateView, params)
            }
        }
    }

    fun refreshTextEffects(settings: Settings) {
        candidateView.refreshTextEffects(settings)
    }

    fun animateCandidateCommit(index: Int) {
        candidateView.animateCandidateCommit(index)
    }

    private fun removeView() {
        runCatching {
            if (candidateView.isAttachedToWindow) windowManager.removeView(candidateView)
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
