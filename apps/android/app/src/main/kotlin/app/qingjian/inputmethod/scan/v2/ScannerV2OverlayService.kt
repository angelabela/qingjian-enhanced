package app.qingjian.inputmethod.scan.v2

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import app.qingjian.inputmethod.theme.Palette
import kotlin.math.abs

/**
 * Isolated, camera-free V2 overlay prototype. It deliberately does not touch
 * ScanOverlayService or start a camera pipeline.
 */
class ScannerV2OverlayService : Service() {
    private lateinit var windowManager: WindowManager
    private lateinit var windowContext: Context
    private var overlay: ScannerV2OverlayView? = null
    private var frameOverlay: ScannerV2FrameView? = null
    private lateinit var frameParams: WindowManager.LayoutParams
    private lateinit var params: WindowManager.LayoutParams
    private var expanded = false
    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false
    private val accessMonitorHandler = Handler(Looper.getMainLooper())
    private val accessMonitor = object : Runnable {
        override fun run() {
            if (!Settings.canDrawOverlays(this@ScannerV2OverlayService)) {
                android.util.Log.w(TAG, "V2 overlay permission was revoked; stopping preview service")
                stopSelf()
                return
            }
            if (overlay?.isAttachedToWindow != true) {
                android.util.Log.w(TAG, "V2 entry overlay is no longer attached; stopping preview service")
                stopSelf()
                return
            }
            accessMonitorHandler.postDelayed(this, ACCESS_CHECK_INTERVAL_MS)
        }
    }
    private fun startAccessMonitor() {
        accessMonitorHandler.removeCallbacks(accessMonitor)
        accessMonitorHandler.postDelayed(accessMonitor, ACCESS_CHECK_INTERVAL_MS)
    }
    private fun stopAccessMonitor() {
        accessMonitorHandler.removeCallbacks(accessMonitor)
    }
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }
    private val density get() = currentDisplayMetrics().density

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        try {
            createNotificationChannel()
            val notification = Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("青简 · 新版浮窗扫码")
                .setContentText("V2 交互预览正在运行（尚未启动相机）")
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else startForeground(NOTIFICATION_ID, notification)
        } catch (error: RuntimeException) {
            android.util.Log.e(TAG, "Unable to start V2 preview foreground service", error)
            stopSelf()
            return
        }

        try {
            windowContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val displayManager = getSystemService(android.hardware.display.DisplayManager::class.java)
                val display = displayManager?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                    ?: run { stopSelf(); return }
                createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            } else this
            windowManager = windowContext.getSystemService(WindowManager::class.java)
            val safeBounds = currentSafeBounds()
            val width = dp(if (expanded) 276 else 64).coerceAtMost(safeBounds.width)
            val height = dp(64).coerceAtMost(safeBounds.height)
            params = WindowManager.LayoutParams(
                width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                val safe = currentSafeBounds()
                val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                x = safe.clampX(prefs.getInt(KEY_X, safe.right - width - dp(18)), width)
                y = safe.clampY(prefs.getInt(KEY_Y, safe.top + (safe.height * 0.36f).toInt()), height)
            }
            frameParams = WindowManager.LayoutParams(
                getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_FRAME_W, dp(300)),
                getSharedPreferences(PREFS, MODE_PRIVATE).getInt(KEY_FRAME_H, dp(210)),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                val safe = currentSafeBounds()
                val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                x = safe.clampX(prefs.getInt(KEY_FRAME_X, safe.left + (safe.width - width) / 2), width)
                y = safe.clampY(prefs.getInt(KEY_FRAME_Y, safe.top + (safe.height - height) / 2), height)
            }
            normalizeFrameParams(avoidEntry = false)
            overlay = ScannerV2OverlayView(windowContext).also { view ->
                view.setOnTouchListener { _, event -> handleTouch(event) }
                try {
                    windowManager.addView(view, params)
                    view.animateEntrance()
                } catch (error: RuntimeException) {
                    android.util.Log.e(TAG, "Unable to attach V2 overlay", error)
                    // addView() may have succeeded before entrance animation failed.
                    // Remove the actual View before dropping the only service reference.
                    runCatching {
                        if (view.isAttachedToWindow) windowManager.removeView(view)
                    }.onFailure { android.util.Log.w(TAG, "Unable to roll back V2 entry overlay", it) }
                    overlay = null
                    stopSelf()
                }
            }
            if (overlay?.isAttachedToWindow == true) startAccessMonitor()
        } catch (error: Exception) {
            android.util.Log.e(TAG, "Unable to initialize V2 camera-free overlay", error)
            releaseOverlayResources()
            stopSelf()
        }
    }

    private fun handleTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startX = params.x
                startY = params.y
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) dragging = true
                if (dragging) {
                    val safe = currentSafeBounds()
                    params.x = safe.clampX(startX + dx.toInt(), params.width)
                    params.y = safe.clampY(startY + dy.toInt(), params.height)
                    runCatching { windowManager.updateViewLayout(overlay, params) }
                    if (expanded) normalizeFrameParams(avoidEntry = true)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) toggleExpanded()
                else {
                    val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
                    prefs.edit().putInt(KEY_X, params.x).putInt(KEY_Y, params.y).apply()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                return true
            }
        }
        return true
    }

    private fun toggleExpanded() {
        expanded = !expanded
        val view = overlay ?: return
        val oldRight = params.x + params.width
        val safe = currentSafeBounds()
        params.width = if (expanded) expandedEntryWidth(safe.width) else dp(64).coerceAtMost(safe.width)
        params.height = entryHeight(safe.height)
        if (expanded) params.x = oldRight - params.width
        params.x = safe.clampX(params.x, params.width)
        params.y = safe.clampY(params.y, params.height)
        view.expanded = expanded
        runCatching { windowManager.updateViewLayout(view, params) }
            .onFailure { android.util.Log.w(TAG, "Unable to resize V2 overlay", it) }
        if (expanded) showFrame() else hideFrame()
        view.animateStateChange()
    }

    private fun showFrame() {
        if (frameOverlay?.isAttachedToWindow == true) return
        normalizeFrameParams(avoidEntry = true)
        val view = ScannerV2FrameView(
            windowContext,
            onMove = { dx, dy ->
                frameParams.x += dx
                frameParams.y += dy
                normalizeFrameParams(avoidEntry = true)
            },
            initialSquare = getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_FRAME_SQUARE, false),
            onShapeChanged = { square ->
                getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_FRAME_SQUARE, square).apply()
            },
            onInteractionFinished = {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putInt(KEY_FRAME_X, frameParams.x)
                    .putInt(KEY_FRAME_Y, frameParams.y)
                    .putInt(KEY_FRAME_W, frameParams.width)
                    .putInt(KEY_FRAME_H, frameParams.height)
                    .apply()
            },
            onResize = { scale ->
                val centerX = frameParams.x + frameParams.width / 2
                val centerY = frameParams.y + frameParams.height / 2
                frameParams.width = (frameParams.width * scale).toInt().coerceIn(dp(220), dp(360))
                frameParams.height = (frameParams.height * scale).toInt().coerceIn(dp(150), dp(280))
                frameParams.x = centerX - frameParams.width / 2
                frameParams.y = centerY - frameParams.height / 2
                normalizeFrameParams(avoidEntry = true)
            },
        )
        frameOverlay = view
        runCatching {
            windowManager.addView(view, frameParams)
            view.animateEntrance()
        }.onFailure { error ->
            android.util.Log.e(TAG, "Unable to attach V2 scan frame", error)
            // Keep cleanup possible even if the failure happened after addView().
            runCatching {
                if (view.isAttachedToWindow) windowManager.removeView(view)
            }.onFailure { android.util.Log.w(TAG, "Unable to roll back V2 scan frame", it) }
            frameOverlay = null
        }
    }

    private fun hideFrame() {
        frameOverlay?.let { view ->
            runCatching { if (view.isAttachedToWindow) windowManager.removeView(view) }
        }
        frameOverlay = null
    }

    /** Keep the persisted frame valid after rotation, split-screen and entry movement. */
    private fun normalizeFrameParams(avoidEntry: Boolean) {
        if (!this::windowContext.isInitialized || !this::frameParams.isInitialized) return
        val safe = currentSafeBounds()
        frameParams.width = frameParams.width.coerceAtLeast(1).coerceAtMost(safe.width)
        frameParams.height = frameParams.height.coerceAtLeast(1).coerceAtMost(safe.height)
        val bounds = ScannerV2FloatRect(safe.left.toFloat(), safe.top.toFloat(), safe.right.toFloat(), safe.bottom.toFloat())
        val requested = ScannerV2FloatRect(
            frameParams.x.toFloat(), frameParams.y.toFloat(),
            (frameParams.x + frameParams.width).toFloat(), (frameParams.y + frameParams.height).toFloat(),
        )
        var normalized = ScannerV2Geometry.clampFrame(
            requested, bounds, dp(220).toFloat(), dp(150).toFloat(), dp(360).toFloat(), dp(280).toFloat(),
        )
        if (avoidEntry && expanded && this::params.isInitialized) {
            val entry = ScannerV2FloatRect(
                params.x.toFloat(), params.y.toFloat(),
                (params.x + params.width).toFloat(), (params.y + params.height).toFloat(),
            )
            normalized = ScannerV2Geometry.avoidOverlay(normalized, entry, bounds, dp(8).toFloat())
        }
        frameParams.x = normalized.left.toInt()
        frameParams.y = normalized.top.toInt()
        frameParams.width = normalized.width.toInt().coerceAtLeast(1)
        frameParams.height = normalized.height.toInt().coerceAtLeast(1)
        frameOverlay?.let { frame ->
            if (frame.isAttachedToWindow) runCatching { windowManager.updateViewLayout(frame, frameParams) }
        }
    }

    private fun currentSafeBounds(): ScannerV2DisplayBounds =
        ScannerV2DisplayBounds.from(if (this::windowManager.isInitialized) windowManager else null, currentDisplayMetrics())

    /** Refresh display bounds instead of retaining dimensions from the original WindowContext configuration. */
    private fun currentDisplayMetrics(): android.util.DisplayMetrics {
        val displayManager = getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
        val display = displayManager?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        if (display != null) return createDisplayContext(display).resources.displayMetrics
        return if (this::windowContext.isInitialized) windowContext.resources.displayMetrics else resources.displayMetrics
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!this::windowContext.isInitialized || !this::params.isInitialized) return
        val safe = currentSafeBounds()
        val previousRight = params.x + params.width
        params.width = if (expanded) expandedEntryWidth(safe.width) else dp(64).coerceAtMost(safe.width)
        params.height = entryHeight(safe.height)
        if (expanded) params.x = previousRight - params.width
        params.x = safe.clampX(params.x, params.width)
        params.y = safe.clampY(params.y, params.height)
        overlay?.let { view -> if (view.isAttachedToWindow) runCatching { windowManager.updateViewLayout(view, params) } }
        normalizeFrameParams(avoidEntry = expanded)
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putInt(KEY_X, params.x).putInt(KEY_Y, params.y)
            .putInt(KEY_FRAME_X, frameParams.x).putInt(KEY_FRAME_Y, frameParams.y)
            .putInt(KEY_FRAME_W, frameParams.width).putInt(KEY_FRAME_H, frameParams.height)
            .apply()
    }

    private fun expandedEntryWidth(availableWidth: Int): Int {
        val fontScale = windowContext.resources.configuration.fontScale.coerceIn(1f, 2f)
        val widthDp = 276f + 84f * (fontScale - 1f)
        return (widthDp * density).toInt().coerceAtMost(availableWidth.coerceAtLeast(1))
    }

    private fun entryHeight(availableHeight: Int): Int {
        val fontScale = windowContext.resources.configuration.fontScale
        val heightDp = when {
            fontScale >= 1.6f -> 76
            fontScale >= 1.25f -> 70
            else -> 64
        }
        return dp(heightDp).coerceAtMost(availableHeight.coerceAtLeast(1))
    }

    private fun dp(value: Int) = (value * density).toInt()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    private fun releaseOverlayResources() {
        stopAccessMonitor()
        val manager = if (this::windowManager.isInitialized) windowManager else null
        val frame = frameOverlay
        frameOverlay = null
        runCatching {
            if (frame?.isAttachedToWindow == true) manager?.removeView(frame)
        }.onFailure { android.util.Log.w(TAG, "Unable to remove V2 frame overlay", it) }

        val entry = overlay
        overlay = null
        runCatching {
            if (entry?.isAttachedToWindow == true) manager?.removeView(entry)
        }.onFailure { android.util.Log.w(TAG, "Unable to remove V2 entry overlay", it) }

        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            .onFailure { android.util.Log.w(TAG, "Unable to remove V2 preview foreground notification", it) }
    }

    override fun onDestroy() {
        releaseOverlayResources()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "新版浮窗扫码预览", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private class ScannerV2OverlayView(context: Context) : View(context) {
        private val palette = runCatching { Palette.of(context) }.getOrNull()
        private val brand = palette?.brand ?: 0xFF4778D0.toInt()
        private val surface = palette?.surface ?: 0xF0222630.toInt()
        private val textColor = palette?.text ?: 0xFFF5F5F5.toInt()
        private val muted = palette?.faint ?: 0xFFADB4C0.toInt()
        private val density = resources.displayMetrics.density
        private val textScale get() = resources.displayMetrics.scaledDensity
        private val paint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG)
        var expanded = false
            set(value) { field = value; invalidate() }

        init {
            contentDescription = "新版浮窗扫码入口，拖动可移动，点击展开或收起"
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            isClickable = true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val d = density
            val cy = height / 2f
            paint.color = 0x33000000
            canvas.drawRoundRect(RectF(2f*d, 4f*d, width-1f*d, height-1f*d), 28f*d, 28f*d, paint)
            paint.color = surface
            canvas.drawRoundRect(RectF(0f, 0f, width-3f*d, height-5f*d), 27f*d, 27f*d, paint)
            paint.color = brand
            canvas.drawCircle(31f*d, cy-2f*d, 20f*d, paint)
            paint.color = 0xFFFFFFFF.toInt()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f*d
            canvas.drawRoundRect(RectF(22f*d, cy-11f*d, 40f*d, cy+7f*d), 3f*d, 3f*d, paint)
            canvas.drawLine(26f*d, cy-14f*d, 36f*d, cy-14f*d, paint)
            canvas.drawLine(31f*d, cy-14f*d, 31f*d, cy-11f*d, paint)
            paint.style = Paint.Style.FILL
            if (expanded) {
                paint.color = textColor
                paint.textSize = 13f*textScale
                paint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
                val textLeft = 61f*d
                val textRight = width - 34f*d
                val title = android.text.TextUtils.ellipsize(
                    "新版浮窗扫码", paint, (textRight - textLeft).coerceAtLeast(0f),
                    android.text.TextUtils.TruncateAt.END,
                ).toString()
                canvas.drawText(title, textLeft, cy-2f*textScale, paint)
                paint.color = muted
                paint.textSize = 10f*textScale
                paint.typeface = android.graphics.Typeface.DEFAULT
                val subtitle = android.text.TextUtils.ellipsize(
                    "交互预览 · 相机尚未启动", paint, (textRight - textLeft).coerceAtLeast(0f),
                    android.text.TextUtils.TruncateAt.END,
                ).toString()
                canvas.drawText(subtitle, textLeft, cy+15f*textScale, paint)
                paint.color = muted
                canvas.drawCircle(width-20f*d, cy-2f*d, 2f*d, paint)
                canvas.drawCircle(width-14f*d, cy-2f*d, 2f*d, paint)
            }
        }

        fun animateEntrance() {
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                alpha = 0f
                scaleX = 0.86f
                scaleY = 0.86f
                animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(190L).start()
            }
        }

        fun animateStateChange() {
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                animate().cancel()
                scaleX = 0.97f
                scaleY = 0.97f
                animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            }
            announceForAccessibility(if (expanded) "扫码预览已展开" else "扫码预览已收起")
        }
    }

    companion object {
        const val ACTION_STOP = "app.qingjian.inputmethod.scan.v2.STOP"
        private const val TAG = "QingjianScannerV2"
        private const val CHANNEL_ID = "scanner_v2_preview"
        private const val NOTIFICATION_ID = 2417
        private const val ACCESS_CHECK_INTERVAL_MS = 1_000L
        private const val PREFS = "scanner_v2_overlay"
        private const val KEY_X = "x"
        private const val KEY_Y = "y"
        private const val KEY_FRAME_X = "frame_x"
        private const val KEY_FRAME_Y = "frame_y"
        private const val KEY_FRAME_W = "frame_width"
        private const val KEY_FRAME_H = "frame_height"
        private const val KEY_FRAME_SQUARE = "frame_square"
    }
}
