package app.qingjian.inputmethod.scan

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.Manifest
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.RectF
import zxingcpp.BarcodeReader
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.IBinder
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Size
import android.util.Rational
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.ViewOutlineProvider
import android.view.ViewGroup
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Switch
import android.widget.Toast
import androidx.camera.core.Camera
import androidx.camera.camera2.interop.Camera2Interop
import android.hardware.camera2.CaptureRequest
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.transform.CoordinateTransform
import androidx.camera.view.transform.ImageProxyTransformFactory
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.ObjectDetector
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import app.qingjian.inputmethod.R
import app.qingjian.inputmethod.core.AppLog
import app.qingjian.inputmethod.theme.Palette
import app.qingjian.inputmethod.panel.base.PanelIcons
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 单窗口系统悬浮扫码窗：默认 NOT_FOCUSABLE，不干扰宿主输入框；
 * 仅编辑扫码前缀时临时取得焦点并显示系统输入法。
 */
class ScanOverlayService : Service(), LifecycleOwner {
    /** 同时写入 Android logcat 与设置中可打包的本机诊断日志；不记录扫码文本内容。 */
    private fun scanDiag(message: String, warning: Boolean = false) {
        val line = "[SCAN_DIAG] $message"
        if (warning) { AppLog.warn(line); android.util.Log.w(TAG, line) }
        else { AppLog.info(line); android.util.Log.i(TAG, line) }
    }
    private val lifecycleRegistry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry

    private lateinit var windowManager: WindowManager
    /** 悬浮窗 View 必须使用关联显示器的 WindowContext，避免 Android 16 浮动工具栏取 Display 时崩溃。 */
    private lateinit var overlayContext: Context
    private lateinit var windowParams: WindowManager.LayoutParams
    private var overlayTopY = 0
    private lateinit var headerView: View
    private lateinit var overlayRoot: FrameLayout
    private lateinit var root: FrameLayout
    private lateinit var preview: PreviewView
    private lateinit var scanArea: ScanAreaView
    private lateinit var scanner: BarcodeScanner
    private val binaryEyeReader by lazy { BarcodeReader(BarcodeReader.Options(
        formats = setOf(BarcodeReader.Format.ALL_READABLE),
        // Binary Eye 默认关闭 tryHarder（高开销），保留自动旋转/反色/降采样。
        // 先保证连续预览响应速度；低清条码仍可由 ML Kit 备用通道补识别。
        tryHarder = false, tryRotate = true, tryInvert = false, tryDownscale = true, maxNumberOfSymbols = 1,
    )) }
    private lateinit var textRecognizer: TextRecognizer
    private var imageCapture: ImageCapture? = null
    @Volatile private var ocrMode = false
    @Volatile private var objectCountEnabled = false
    @Volatile private var objectDetector: ObjectDetector? = null
    @Volatile private var lastObjectCount = -1
    private lateinit var captureButton: ScanToolbarIconView
    private lateinit var objectCountButton: ScanToolbarIconView
    private var objectCountTitle: TextView? = null
    private var compactObjectCountTitle: TextView? = null
    private lateinit var modeButton: ScanToolbarIconView
    private lateinit var shapeButton: ScanToolbarIconView
    private var squareScanShape = true
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var torchEnabled = false
    private val themePalette by lazy { runCatching { Palette.of(this) }.getOrNull() }

    /** 把当前主题品牌色融入磨砂玻璃底色，同时保留主题表面的明暗层次。 */
    private fun adaptiveGlassColor(base: Int, brand: Int, mix: Float, alpha: Int): Int {
        val amount = mix.coerceIn(0f, 1f)
        val red = (Color.red(base) * (1f - amount) + Color.red(brand) * amount).toInt()
        val green = (Color.green(base) * (1f - amount) + Color.green(brand) * amount).toInt()
        val blue = (Color.blue(base) * (1f - amount) + Color.blue(brand) * amount).toInt()
        return Color.argb(alpha.coerceIn(0, 255), red, green, blue)
    }

    private lateinit var torchButton: ScanToolbarIconView
    private var prefixEditor: EditText? = null
    private var prefixEditingRequested = false
    private var prefixEditorHadFocus = false
    private var prefixImeRequested = false
    private val executor = Executors.newSingleThreadExecutor()
    private val processing = AtomicBoolean(false)
    private val lifecycleGuard = Any()
    private val clientsClosed = AtomicBoolean(false)
    private val analyzedFrameCount = java.util.concurrent.atomic.AtomicLong()
    private val barcodeResultFrameCount = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var shuttingDown = false
    @Volatile private var startupFailed = false
    private var analysisUseCase: ImageAnalysis? = null
    // 同一条码在连续视频帧中会反复命中，短时间内只广播和震动一次。
    private val lastDeliveredAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** 首次命中先暂存，要求相邻视频帧重复识别到同一内容且位置稳定后才提交，过滤单帧误读。 */
    private data class StableBarcodeHit(val lastAt: Long, val count: Int, val centerX: Float, val centerY: Float)
    private val stableBarcodeHits = java.util.concurrent.ConcurrentHashMap<String, StableBarcodeHit>()
    @Volatile private var cameraWarmupUntil = 0L
    @Volatile private var lastMlKitFallbackAt = 0L
    // 与 Binary Eye 一样逐帧交替局部/全局二值化，避免每帧重复跑两遍完整解码。
    private var useLocalAverage = false
    private val windowPrefs by lazy { getSharedPreferences(WINDOW_PREFS, MODE_PRIVATE) }
    private val transformFactory = ImageProxyTransformFactory().apply {
        setUsingCropRect(true)
        setUsingRotationDegrees(true)
    }

    override fun onCreate() {
        super.onCreate()
        var startupStage = "initialization"
        try {
            scanDiag("onCreate pid=${android.os.Process.myPid()}")
            prefixEditingRequested = false
            prefixEditorHadFocus = false
            ScanPreferences.setPrefixEditorActive(false)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            startupStage = "notification channel"
            createNotificationChannel()
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                startupFailed = true
                scanDiag("startup stopped: CAMERA permission missing", warning = true)
                stopSelf()
                return
            }
            startupStage = "camera foreground service"
            try {
                startForeground(NOTIFICATION_ID, buildNotification())
            } catch (error: SecurityException) {
                startupFailed = true
                scanDiag("foreground service rejected: ${error.javaClass.simpleName}: ${error.message}", warning = true)
                AppLog.error("[SCAN_DIAG] foreground service stack=${android.util.Log.getStackTraceString(error)}")
                stopSelf()
                return
            }
            startupStage = "overlay window context"
            overlayContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // A Service Context may not be associated with a display on Android 11+.
                // Bind explicitly to the default display before creating the overlay WindowContext.
                val displayManager = getSystemService(android.hardware.display.DisplayManager::class.java)
                val display = displayManager?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                    ?: throw IllegalStateException("Default display is unavailable for scan overlay")
                createDisplayContext(display)
                    .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
            } else this
            windowManager = overlayContext.getSystemService(WindowManager::class.java)
            scanDiag("overlay window context created sdk=${Build.VERSION.SDK_INT} displayAssociated=${runCatching { overlayContext.display != null }.getOrDefault(false)}")
            startupStage = "barcode recognizers"
            ocrMode = false
            squareScanShape = windowPrefs.getBoolean(KEY_SQUARE_SCAN_SHAPE, false)
            windowPrefs.edit().putBoolean(KEY_OCR_MODE, false).apply()
            textRecognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            scanner = BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(
                Barcode.FORMAT_QR_CODE, Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39, Barcode.FORMAT_CODE_93,
                Barcode.FORMAT_CODABAR, Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_ITF,
                Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E, Barcode.FORMAT_PDF417, Barcode.FORMAT_AZTEC, Barcode.FORMAT_DATA_MATRIX,
            ).enableAllPotentialBarcodes().build())
            startupStage = "overlay view creation"
            buildOverlay()
            startupStage = "camera provider request"
            startCamera()
            scanDiag("scanner startup sequence accepted")
        } catch (error: Exception) {
            startupFailed = true
            val detail = "startup failed stage=$startupStage error=${error.javaClass.simpleName}: ${error.message}"
            scanDiag(detail, warning = true)
            android.util.Log.e(TAG, detail, error)
            AppLog.error("[SCAN_DIAG] $detail\n${android.util.Log.getStackTraceString(error)}")
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (startupFailed) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            scanDiag("explicit ACTION_STOP received", warning = true)
            stopSelf()
            return START_NOT_STICKY
        }
        scanDiag("onStartCommand startId=$startId flags=$flags action=${intent?.action} shuttingDown=$shuttingDown")
        // 相机悬浮服务不应在系统回收后自动重启并重新打开相机；由用户再次主动点击扫码启动。
        return START_NOT_STICKY
    }

    private fun buildOverlay() {
        val viewContext = overlayContext
        val density = viewContext.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        preview = PreviewView(viewContext).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            // 预览铺满浮窗；相机输出保持自身画幅，通过裁切填充，不留黑边、不拉伸。
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            alpha = 1f
            setBackgroundColor(Color.TRANSPARENT)
        }
        attachPreviewZoomGesture()
        scanArea = ScanAreaView(viewContext)
        root = FrameLayout(viewContext).apply {
            background = GradientDrawable().apply {
                setColor(0x01000000)
                // 相机区域顶部保持直边，与标题栏下边缘拼成一体；只圆润窗口底部。
                cornerRadii = floatArrayOf(
                    0f, 0f, 0f, 0f,
                    dp(18).toFloat(), dp(18).toFloat(),
                    dp(18).toFloat(), dp(18).toFloat(),
                )
                // 标题栏下沿由预览画面覆盖 1dp，避免两块背景边线形成视觉缝隙。
            }
            clipToOutline = true
            clipChildren = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
        }
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))
        root.addView(scanArea, FrameLayout.LayoutParams(-1, -1))

        // 自适应紧凑标题栏：宽度足够时前缀、过滤开关和图标保持同一行；不足时才换成两行。
        val prefixRow = LinearLayout(viewContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val prefixInput = EditText(viewContext).apply {
            setSingleLine(true)
            textSize = 13f
            setTextColor(themePalette?.text ?: 0xFFFFFFFF.toInt())
            setHintTextColor(themePalette?.gloss ?: themePalette?.text ?: 0xFFFFFFFF.toInt())
            hint = "输入扫码前缀"
            setPadding(dp(9), 0, dp(7), 0)
            // 输入框与标题栏共用背景，不再单独绘制色块或边框。
            setBackgroundColor(Color.TRANSPARENT)
            setText(ScanPreferences.prefix(this@ScanOverlayService))
            imeOptions = EditorInfo.IME_ACTION_DONE
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        prefixEditor = prefixInput
        prefixRow.addView(prefixInput, LinearLayout.LayoutParams(dp(112), dp(36)))

        val prefixSwitch = Switch(viewContext).apply {
            text = "过滤"
            textSize = 11f
            setTextColor(themePalette?.text ?: 0xFFFFFFFF.toInt())
            isChecked = ScanPreferences.prefixEnabled(this@ScanOverlayService)
            setOnCheckedChangeListener { _, enabled ->
                finishPrefixEditing()
                getSharedPreferences(ScanPreferences.PREFS, MODE_PRIVATE).edit()
                    .putBoolean(ScanPreferences.KEY_PREFIX_ENABLED, enabled).apply()
            }
        }
        prefixRow.addView(prefixSwitch, LinearLayout.LayoutParams(-2, dp(38)).apply { marginStart = dp(5) })

        prefixInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                // 每次输入即时保存，不依赖软键盘的完成/回车键。
                getSharedPreferences(ScanPreferences.PREFS, MODE_PRIVATE).edit()
                    .putString(ScanPreferences.KEY_PREFIX, s?.toString()?.trim().orEmpty()).apply()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        // 前缀框按实际文字宽度伸缩，避免短前缀占满整行，也避免长前缀被挤得看不清。
        fun resizePrefixEditor() {
            val contentWidth = prefixInput.paint.measureText(prefixInput.text?.toString().orEmpty())
            val hintWidth = prefixInput.paint.measureText(prefixInput.hint?.toString().orEmpty())
            val target = (maxOf(contentWidth, hintWidth) + dp(20)).toInt().coerceIn(dp(96), dp(156))
            val params = prefixInput.layoutParams as? LinearLayout.LayoutParams ?: return
            if (params.width != target || params.weight != 0f) {
                params.width = target
                params.weight = 0f
                prefixInput.layoutParams = params
            }
        }
        prefixInput.post { resizePrefixEditor() }
        prefixInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                resizePrefixEditor()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        // 第一次触摸按下就先把窗口切换为可聚焦，避免等 ACTION_UP 的 click 回调后
        // 才更新 WindowManager flags，导致用户必须再次点击才能真正进入输入状态。
        fun beginPrefixEditing() {
            scanDiag("prefix activate requested=$prefixEditingRequested focused=${prefixInput.hasFocus()} windowFocusable=${windowParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0} textLength=${prefixInput.text?.length ?: 0}")
            if (prefixEditingRequested) return
            prefixEditingRequested = true
            prefixEditorHadFocus = false
            prefixImeRequested = false
            ScanPreferences.setPrefixEditorActive(true)
            runCatching {
                windowParams.flags = windowParams.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                windowParams.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                windowManager.updateViewLayout(overlayRoot, windowParams)
                overlayRoot.requestFocusFromTouch()
                prefixInput.requestFocusFromTouch()
                prefixInput.requestFocus()
                scanDiag("prefix focus requested root=${overlayRoot.hasFocus()} editor=${prefixInput.hasFocus()} window=${overlayRoot.hasWindowFocus()}")
                fun requestPrefixImeWhenWindowReady(attempt: Int) {
                    prefixInput.postDelayed({
                        if (!prefixEditingRequested || prefixEditor !== prefixInput) return@postDelayed
                        if (!overlayRoot.hasWindowFocus()) {
                            if (attempt < 15) requestPrefixImeWhenWindowReady(attempt + 1)
                            else scanDiag("prefix window focus timeout attempts=${attempt + 1}", warning = true)
                            return@postDelayed
                        }
                        runCatching {
                            overlayRoot.requestFocusFromTouch()
                            prefixInput.requestFocusFromTouch()
                            prefixInput.requestFocus()
                            val imm = overlayContext.getSystemService(InputMethodManager::class.java)
                            val accepted = imm?.showSoftInput(prefixInput, InputMethodManager.SHOW_IMPLICIT) == true
                            prefixImeRequested = accepted
                            scanDiag("prefix IME request accepted=$accepted active=${imm?.isActive(prefixInput)} editorFocused=${prefixInput.hasFocus()} windowFocused=${overlayRoot.hasWindowFocus()} attempt=${attempt + 1}")
                            if (!accepted && attempt < 15) requestPrefixImeWhenWindowReady(attempt + 1)
                        }.onFailure {
                            prefixImeRequested = false
                            if (attempt < 15) requestPrefixImeWhenWindowReady(attempt + 1)
                            else scanDiag("prefix editor focus/IME request failed: ${it.javaClass.simpleName}", warning = true)
                        }
                    }, 60L)
                }
                requestPrefixImeWhenWindowReady(0)
            }.onFailure {
                prefixEditingRequested = false
                ScanPreferences.setPrefixEditorActive(false)
                prefixImeRequested = false
                scanDiag("prefix editor window activation failed: ${it.javaClass.simpleName}", warning = true)
            }
        }
        prefixInput.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    prefixInput.parent?.requestDisallowInterceptTouchEvent(true)
                    beginPrefixEditing()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    prefixInput.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }
        prefixInput.setOnClickListener { beginPrefixEditing() }
        prefixInput.setOnFocusChangeListener { _, focused ->
            scanDiag("prefix editor focus changed focused=$focused requested=$prefixEditingRequested imeRequested=$prefixImeRequested")
            if (focused) prefixEditorHadFocus = true
        }
        prefixInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                finishPrefixEditing()
                true
            } else false
        }

        // 标题栏用图标切换模式：扫码状态显示相机图标，识图状态显示二维码图标。
        modeButton = ScanToolbarIconView(viewContext, PanelIcons.Icon.CAMERA, "切换到拍照识图").apply {
            setOnClickListener {
                setOcrMode(!ocrMode)
                Toast.makeText(
                    this@ScanOverlayService,
                    if (ocrMode) "已切换到拍照识图，点击相机快门拍照" else "已切换到连续扫码",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }

        val toolbar = LinearLayout(viewContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        // 横向布局时用独立弹性间隔把工具按钮推到右侧，前缀区本身只占实际内容宽度。
        val headerSpacer = TextView(viewContext).apply {
            textSize = 11f
            setTextColor(themePalette?.text ?: 0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            contentDescription = "物体识别数量"
        }
        objectCountTitle = headerSpacer
        toolbar.addView(modeButton, LinearLayout.LayoutParams(dp(40), dp(40)))
        shapeButton = ScanToolbarIconView(
            this,
            if (squareScanShape) PanelIcons.Icon.SCAN_SQUARE else PanelIcons.Icon.SCAN_RECTANGLE,
            if (squareScanShape) "切换为自定义长方形扫描区域" else "切换为正方形扫描区域",
        ).apply {
            setOnClickListener { setScanShape(!squareScanShape) }
        }
        toolbar.addView(shapeButton, LinearLayout.LayoutParams(dp(40), dp(40)))
        torchButton = ScanToolbarIconView(viewContext, PanelIcons.Icon.FLASHLIGHT, "打开手电筒").apply {
            setOnClickListener { finishPrefixEditing(); toggleTorch() }
        }
        toolbar.addView(torchButton, LinearLayout.LayoutParams(dp(40), dp(40)))
        compactObjectCountTitle = TextView(viewContext).apply {
            textSize = 11f
            setTextColor(themePalette?.text ?: 0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            visibility = View.GONE
            contentDescription = "物体识别数量"
        }
        compactObjectCountTitle?.let { title ->
            toolbar.addView(title, LinearLayout.LayoutParams(0, dp(40), 1f))
        }
        captureButton = ScanToolbarIconView(viewContext, PanelIcons.Icon.CAMERA, "拍照识别文字").apply {
            setIconColor(0xFFFFFFFF.toInt())
            visibility = if (ocrMode) View.VISIBLE else View.GONE
            isEnabled = ocrMode
            alpha = if (ocrMode) 1f else 0f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC17212F.toInt())
                setStroke(dp(2), 0xEEFFFFFF.toInt())
            }
            setOnClickListener {
                finishPrefixEditing()
                setObjectCountEnabled(false)
                if (ocrMode) capturePhotoForOcr()
            }
        }
        objectCountButton = ScanToolbarIconView(viewContext, PanelIcons.Icon.OBJECTS, "识别物体数量").apply {
            setIconColor(0xFFFFFFFF.toInt())
            visibility = if (ocrMode) View.VISIBLE else View.GONE
            isEnabled = ocrMode
            alpha = if (ocrMode) 1f else 0f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC17212F.toInt())
                setStroke(dp(2), 0xEEFFFFFF.toInt())
            }
            setOnClickListener { setObjectCountEnabled(!objectCountEnabled) }
        }
        val closeButton = ScanToolbarIconView(viewContext, PanelIcons.Icon.CLOSE, "关闭扫码窗口").apply {
            setOnClickListener { scanDiag("close button tapped", warning = true); finishPrefixEditing(); stopSelf() }
        }
        toolbar.addView(closeButton, LinearLayout.LayoutParams(dp(36), dp(40)))
        // 整个标题栏由 DraggableHeaderLayout 统一处理拖动；子控件短按仍由自身接收。

        val header = object : DraggableHeaderLayout(viewContext) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
                // 340dp 默认窗口可容纳紧凑单行；只有小于约 300dp 才换成两行。
                val compact = availableWidth < dp(300)
                orientation = if (compact) VERTICAL else HORIZONTAL
                prefixRow.layoutParams = if (compact) {
                    LayoutParams(LayoutParams.MATCH_PARENT, dp(40))
                } else {
                    LayoutParams(LayoutParams.WRAP_CONTENT, dp(40))
                }
                // 紧凑布局的标题栏固定两行，不再插入额外行挤压相机预览。
                headerSpacer.visibility = if (compact) View.GONE else View.VISIBLE
                headerSpacer.layoutParams = if (compact) {
                    LayoutParams(0, 0)
                } else {
                    LayoutParams(0, dp(40), 1f)
                }
                compactObjectCountTitle?.visibility = if (compact && objectCountEnabled) View.VISIBLE else View.GONE
                compactObjectCountTitle?.layoutParams = if (compact) {
                    LayoutParams(0, dp(40), 1f)
                } else {
                    LayoutParams(0, dp(40), 0f)
                }
                toolbar.layoutParams = if (compact) {
                    LayoutParams(LayoutParams.MATCH_PARENT, dp(40))
                } else {
                    LayoutParams(LayoutParams.WRAP_CONTENT, dp(40))
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            // 标题栏使用完全不透明的主题表面色，避免相机画面从标题栏透出。
            setPadding(dp(7), dp(2), dp(7), 0)
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(themePalette?.surface ?: 0xFF303846.toInt())
                cornerRadii = floatArrayOf(
                    dp(16).toFloat(), dp(16).toFloat(),
                    dp(16).toFloat(), dp(16).toFloat(),
                    0f, 0f, 0f, 0f,
                )
                setStroke(dp(1), themePalette?.brand ?: 0xFF55E6D0.toInt())
            }
            // 使用显式凸轮廓裁剪，而不是依赖透明背景 drawable 自动生成 Outline。
            // 全透明 drawable 在部分 Android 窗口实现中没有有效 outline，移动窗口时会露出矩形角。
            clipToOutline = true
            clipChildren = true
            outlineProvider = headerOutlineProvider(dp(16).toFloat())
            addView(prefixRow)
            addView(headerSpacer)
            addView(toolbar)
        }
        // Switch 自身必须保留触摸序列；不能把它交给会消费事件的标题栏拖动监听。
        // 标题栏与相机预览属于同一窗口，不启用系统级窗口后方模糊，避免影响整块屏幕。
        headerView = header

        val resize = TextView(viewContext).apply {
            text = "↘"
            textSize = 25f
            // 仅保留中性白色的缩放提示，不给相机画面叠加主题色底块。
            setTextColor(0xCCFFFFFF.toInt())
            gravity = Gravity.CENTER
            setBackgroundColor(Color.TRANSPARENT)
            setOnTouchListener { _, event -> resizeWindow(event) }
        }
        root.addView(resize, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.RIGHT or Gravity.BOTTOM))
        // 拍照按钮属于相机画面，采用常见相机底部中央快门布局。
        root.addView(captureButton, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(14)
        })
        root.addView(objectCountButton, FrameLayout.LayoutParams(dp(60), dp(60), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(14)
        })
        objectCountButton.translationX = -dp(74).toFloat()
        attachCaptureButtonDrag()
        attachObjectCountButtonDrag()
        setOcrMode(ocrMode)
        setScanShape(squareScanShape, persist = false)

        val maxWidth = (resources.displayMetrics.widthPixels - dp(24)).coerceAtLeast(dp(220))
        val maxPreviewHeight = (resources.displayMetrics.heightPixels - dp(220)).coerceAtLeast(dp(220))
        val width = dp(windowPrefs.getInt(KEY_WIDTH_DP, 340)).coerceIn(dp(220), maxWidth)
        // 首次打开按全屏预览高度基准初始化；之后用户调整的宽高分别保存，不强制 3:4。
        val defaultPreviewHeightDp = ((width / density) * 4f / 3f).toInt()
        val previewHeight = dp(windowPrefs.getInt(KEY_HEIGHT_DP, defaultPreviewHeightDp))
            .coerceIn(dp(220), maxPreviewHeight)
        val headerHeightEstimate = dp(if (width < dp(300)) 82 else 42)
        val seamOverlap = dp(1)
        windowParams = WindowManager.LayoutParams(
            width, previewHeight + headerHeightEstimate - seamOverlap,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(windowPrefs.getInt(KEY_WINDOW_X_DP, 16))
            y = dp(windowPrefs.getInt(KEY_WINDOW_TOP_DP, 120))
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }
        // 多指缩放由扫描预览层处理为镜头变焦；窗口尺寸只由右下角手柄调整。
        overlayRoot = FrameLayout(viewContext).apply {
            isFocusableInTouchMode = true
            isClickable = true // 父容器拦截预览区双指缩放后，继续接收完整触摸序列。
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            clipChildren = false
            clipToPadding = false
            setBackgroundColor(Color.TRANSPARENT)
        }
        overlayRoot.addView(headerView, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        overlayRoot.addView(root, FrameLayout.LayoutParams(-1, -1, Gravity.TOP).apply {
            topMargin = (headerHeightEstimate - seamOverlap).coerceAtLeast(0)
        })
        overlayRoot.alpha = 0f
        overlayRoot.scaleX = 0.94f
        overlayRoot.scaleY = 0.94f
        windowManager.addView(overlayRoot, windowParams)
        scanDiag("single overlay attached width=${windowParams.width} height=${windowParams.height} type=${windowParams.type}")
        overlayRoot.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(220L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.35f))
            .start()
        restoreCaptureButtonPosition()
        var appliedHeaderHeight = headerHeightEstimate
        headerView.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val actualHeaderHeight = (bottom - top).coerceAtLeast(0)
            if (actualHeaderHeight > 0 && actualHeaderHeight != appliedHeaderHeight) {
                // 标题栏换行或尺寸变化时，预览区顶边始终精确贴合标题栏底边。
                val oldPreviewTop = (appliedHeaderHeight - seamOverlap).coerceAtLeast(0)
                val newPreviewTop = (actualHeaderHeight - seamOverlap).coerceAtLeast(0)
                val previewHeight = (windowParams.height - oldPreviewTop).coerceAtLeast(dp(220))
                val previewParams = root.layoutParams as? FrameLayout.LayoutParams
                if (previewParams != null && previewParams.topMargin != newPreviewTop) {
                    previewParams.topMargin = newPreviewTop
                    root.layoutParams = previewParams
                }
                windowParams.height = previewHeight + newPreviewTop
                appliedHeaderHeight = actualHeaderHeight
                scanDiag("header-preview bounds synchronized headerHeight=$actualHeaderHeight previewTopMargin=${previewParams?.topMargin}")
                runCatching { windowManager.updateViewLayout(overlayRoot, windowParams) }
                    .onFailure { scanDiag("header-preview layout update failed: ${it.javaClass.simpleName}", warning = true) }
            }
        }
    }

    /**
     * 子控件先正常处理点击；手指移动超过 touch slop 才由父容器拦截并拖动整个单窗口。
     * 模式、闪光灯、关闭按钮和前缀输入框因此既能短按操作，也能按住拖动。
     */
    private open inner class DraggableHeaderLayout(context: Context) : LinearLayout(context) {
        private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        private var dragging = false
        private var downRawX = 0f
        private var downRawY = 0f
        private var startX = 0
        private var startGroupY = 0
        init { isClickable = true }

        private fun captureDragStart(event: MotionEvent) {
            downRawX = event.rawX
            downRawY = event.rawY
            startX = windowParams.x
            startGroupY = windowParams.y
        }

        private fun updateDrag(event: MotionEvent) {
            windowParams.x = (startX + event.rawX - downRawX).toInt()
                .coerceIn(0, (resources.displayMetrics.widthPixels - windowParams.width).coerceAtLeast(0))
            setOverlayTop(startGroupY + (event.rawY - downRawY).toInt())
            updateOverlayPositions()
        }

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    captureDragStart(event)
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging &&
                        (kotlin.math.abs(event.rawX - downRawX) > touchSlop ||
                         kotlin.math.abs(event.rawY - downRawY) > touchSlop)) {
                        dragging = true
                        finishPrefixEditing()
                        return true
                    }
                    return dragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return dragging
            }
            return dragging
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // 空白区域没有子 View 成为 touch target，后续 MOVE 不一定再经过 onIntercept；
                    // 因此父容器自己也完整处理空白区域的长按拖动序列。
                    if (!dragging) captureDragStart(event)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging &&
                        (kotlin.math.abs(event.rawX - downRawX) > touchSlop ||
                         kotlin.math.abs(event.rawY - downRawY) > touchSlop)) {
                        dragging = true
                        finishPrefixEditing()
                    }
                    if (dragging) updateDrag(event)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) saveWindowPosition()
                    dragging = false
                    return true
                }
            }
            return true
        }
    }

    /** 拍照识字模式隐藏扫描框时，直接由 PreviewView 接管单指上下滑动变焦。 */
    private fun attachPreviewZoomGesture() {
        var downX = 0f
        var downY = 0f
        var downZoomRatio = 1f
        var verticalZoomGesture = false
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        preview.isClickable = true
        preview.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downZoomRatio = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
                    verticalZoomGesture = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (!verticalZoomGesture && kotlin.math.abs(dy) > slop &&
                        kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.15f
                    ) verticalZoomGesture = true
                    if (verticalZoomGesture) {
                        val activeCamera = camera
                        val zoom = activeCamera?.cameraInfo?.zoomState?.value
                        if (activeCamera != null && zoom != null) {
                            val travel = (preview.height * 0.55f).coerceAtLeast(1f)
                            val scale = kotlin.math.exp((-dy / travel).toDouble()).toFloat()
                            val next = (downZoomRatio * scale).coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio)
                            activeCamera.cameraControl.setZoomRatio(next)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    verticalZoomGesture = false
                    true
                }
                else -> true
            }
        }
    }

    private fun saveWindowPosition() {
        if (!::windowParams.isInitialized) return
        val density = resources.displayMetrics.density.coerceAtLeast(0.1f)
        windowPrefs.edit()
            .putInt(KEY_WINDOW_X_DP, (windowParams.x / density).toInt())
            .putInt(KEY_WINDOW_TOP_DP, (windowParams.y / density).toInt())
            .apply()
    }

    /** 恢复拍照按钮在预览区域内的位置；比例坐标可适配窗口尺寸变化。 */
    private fun restoreCaptureButtonPosition() {
        if (!::root.isInitialized || !::captureButton.isInitialized ||
            captureButton.visibility != View.VISIBLE ||
            !windowPrefs.contains(KEY_CAPTURE_X_RATIO) || !windowPrefs.contains(KEY_CAPTURE_Y_RATIO)) return
        root.post {
            if (root.width <= 0 || root.height <= 0 || captureButton.width <= 0 || captureButton.height <= 0) {
                // 首次布局或从扫码模式切到拍照模式时，等预览与快门完成测量再恢复。
                root.post { restoreCaptureButtonPosition() }
                return@post
            }
            val maxX = (root.width - captureButton.width).coerceAtLeast(0)
            val maxY = (root.height - captureButton.height).coerceAtLeast(0)
            val x = (windowPrefs.getFloat(KEY_CAPTURE_X_RATIO, 0.5f) * maxX).toInt().coerceIn(0, maxX)
            val y = (windowPrefs.getFloat(KEY_CAPTURE_Y_RATIO, 1f) * maxY).toInt().coerceIn(0, maxY)
            (captureButton.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                params.gravity = Gravity.TOP or Gravity.START
                params.leftMargin = x
                params.topMargin = y
                params.rightMargin = 0
                params.bottomMargin = 0
                captureButton.layoutParams = params
            }
        }
    }

    /** 恢复物体数量图标位置；默认位于快门左侧，比例坐标可适配窗口尺寸变化。 */
    private fun restoreObjectCountButtonPosition() {
        if (!::root.isInitialized || !::objectCountButton.isInitialized || objectCountButton.visibility != View.VISIBLE) return
        root.post {
            if (root.width <= 0 || root.height <= 0 || objectCountButton.width <= 0 || objectCountButton.height <= 0) {
                root.post { restoreObjectCountButtonPosition() }
                return@post
            }
            if (windowPrefs.contains(KEY_OBJECT_X_RATIO) && windowPrefs.contains(KEY_OBJECT_Y_RATIO)) {
                val maxX = (root.width - objectCountButton.width).coerceAtLeast(0)
                val maxY = (root.height - objectCountButton.height).coerceAtLeast(0)
                val x = (windowPrefs.getFloat(KEY_OBJECT_X_RATIO, 0.35f) * maxX).toInt().coerceIn(0, maxX)
                val y = (windowPrefs.getFloat(KEY_OBJECT_Y_RATIO, 1f) * maxY).toInt().coerceIn(0, maxY)
                (objectCountButton.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                    params.gravity = Gravity.TOP or Gravity.START
                    params.leftMargin = x
                    params.topMargin = y
                    params.rightMargin = 0
                    params.bottomMargin = 0
                    objectCountButton.translationX = 0f
                    objectCountButton.layoutParams = params
                }
            } else objectCountButton.translationX = -(74f * resources.displayMetrics.density)
            separateCameraControls(objectCountButton, captureButton)
        }
    }

    private fun attachObjectCountButtonDrag() {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        var dragging = false
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        objectCountButton.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = view.x
                    startY = view.y
                    dragging = false
                    captureButton.animate().alpha(0.32f).scaleX(0.9f).scaleY(0.9f).setDuration(100L).start()
                    view.animate().scaleX(1.08f).scaleY(1.08f).setDuration(100L).start()
                    view.elevation = 18f * resources.displayMetrics.density
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop)) dragging = true
                    if (dragging) {
                        val maxX = (root.width - view.width).coerceAtLeast(0)
                        val maxY = (root.height - view.height).coerceAtLeast(0)
                        val params = view.layoutParams as FrameLayout.LayoutParams
                        params.gravity = Gravity.TOP or Gravity.START
                        params.leftMargin = (startX + dx).toInt().coerceIn(0, maxX)
                        params.topMargin = (startY + dy).toInt().coerceIn(0, maxY)
                        params.rightMargin = 0
                        params.bottomMargin = 0
                        view.translationX = 0f
                        view.layoutParams = params
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        captureButton.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120L).start()
                        view.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                        view.elevation = 8f * resources.displayMetrics.density
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        view.performClick()
                        return@setOnTouchListener true
                    }
                    separateCameraControls(view, captureButton)
                    val maxX = (root.width - view.width).coerceAtLeast(1)
                    val maxY = (root.height - view.height).coerceAtLeast(1)
                    val settled = view.layoutParams as FrameLayout.LayoutParams
                    windowPrefs.edit().putFloat(KEY_OBJECT_X_RATIO, settled.leftMargin.toFloat() / maxX)
                        .putFloat(KEY_OBJECT_Y_RATIO, settled.topMargin.toFloat() / maxY).apply()
                    dragging = false
                    captureButton.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120L).start()
                    view.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    view.elevation = 8f * resources.displayMetrics.density
                    view.isPressed = false
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    captureButton.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120L).start()
                    view.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    view.elevation = 8f * resources.displayMetrics.density
                    view.isPressed = false
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> true
            }
        }
    }

    private fun separateCameraControls(moving: View, stationary: View) {
        if (!::root.isInitialized || moving.width <= 0 || stationary.width <= 0) return
        val gap = 10f * resources.displayMetrics.density
        val a = RectF(moving.x, moving.y, moving.x + moving.width, moving.y + moving.height)
        val b = RectF(stationary.x, stationary.y, stationary.x + stationary.width, stationary.y + stationary.height)
        if (!RectF.intersects(a, b)) return
        val candidates = listOf(
            (stationary.x - moving.width - gap) to moving.y,
            (stationary.x + stationary.width + gap) to moving.y,
            moving.x to (stationary.y - moving.height - gap),
            moving.x to (stationary.y + stationary.height + gap),
        )
        val maxX = (root.width - moving.width).coerceAtLeast(0)
        val maxY = (root.height - moving.height).coerceAtLeast(0)
        val point = candidates.firstOrNull { (x, y) -> x >= 0f && y >= 0f && x <= maxX && y <= maxY }
            ?: (0f to moving.y.coerceIn(0f, maxY.toFloat()))
        val params = moving.layoutParams as? FrameLayout.LayoutParams ?: return
        params.gravity = Gravity.TOP or Gravity.START
        params.leftMargin = point.first.toInt().coerceIn(0, maxX)
        params.topMargin = point.second.toInt().coerceIn(0, maxY)
        params.rightMargin = 0
        params.bottomMargin = 0
        moving.translationX = 0f
        moving.translationY = 0f
        moving.layoutParams = params
    }

    /** 拍照按钮可在预览区拖动；靠近底部中央时吸附回标准快门位置。 */
    private fun attachCaptureButtonDrag() {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        var dragging = false
        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop
        captureButton.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = view.x
                    startY = view.y
                    dragging = false
                    objectCountButton.animate().alpha(0.32f).scaleX(0.9f).scaleY(0.9f).setDuration(100L).start()
                    view.animate().scaleX(1.08f).scaleY(1.08f).setDuration(100L).start()
                    view.elevation = 18f * resources.displayMetrics.density
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop)) {
                        dragging = true
                        view.isPressed = false
                    }
                    if (dragging) {
                        val maxX = (root.width - view.width).coerceAtLeast(0)
                        val maxY = (root.height - view.height).coerceAtLeast(0)
                        val x = (startX + dx).toInt().coerceIn(0, maxX)
                        val y = (startY + dy).toInt().coerceIn(0, maxY)
                        val params = view.layoutParams as FrameLayout.LayoutParams
                        params.gravity = Gravity.TOP or Gravity.START
                        params.leftMargin = x
                        params.topMargin = y
                        params.rightMargin = 0
                        params.bottomMargin = 0
                        view.layoutParams = params
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        objectCountButton.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120L).start()
                        view.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                        view.elevation = 8f * resources.displayMetrics.density
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                        view.performClick()
                        return@setOnTouchListener true
                    }
                    val params = view.layoutParams as FrameLayout.LayoutParams
                    val centerX = params.leftMargin + view.width / 2f
                    val bottomDistance = root.height - (params.topMargin + view.height)
                    var savedX = params.leftMargin.toFloat()
                    var savedY = params.topMargin.toFloat()
                    if (kotlin.math.abs(centerX - root.width / 2f) <= root.width * 0.18f &&
                        bottomDistance <= root.height * 0.22f) {
                        params.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                        params.leftMargin = 0
                        params.topMargin = 0
                        params.rightMargin = 0
                        params.bottomMargin = (14f * resources.displayMetrics.density).toInt()
                        savedX = (root.width - view.width) / 2f
                        savedY = (root.height - view.height - params.bottomMargin).coerceAtLeast(0).toFloat()
                        view.layoutParams = params
                    }
                    separateCameraControls(view, objectCountButton)
                    val settled = view.layoutParams as FrameLayout.LayoutParams
                    if (settled.gravity == (Gravity.TOP or Gravity.START)) {
                        savedX = settled.leftMargin.toFloat()
                        savedY = settled.topMargin.toFloat()
                    }
                    val maxX = (root.width - view.width).coerceAtLeast(1)
                    val maxY = (root.height - view.height).coerceAtLeast(1)
                    windowPrefs.edit()
                        .putFloat(KEY_CAPTURE_X_RATIO, savedX / maxX)
                        .putFloat(KEY_CAPTURE_Y_RATIO, savedY / maxY)
                        .apply()
                    dragging = false
                    objectCountButton.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120L).start()
                    view.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    view.elevation = 8f * resources.displayMetrics.density
                    view.isPressed = false
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    objectCountButton.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(120L).start()
                    view.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    view.elevation = 8f * resources.displayMetrics.density
                    view.isPressed = false
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    true
                }
                else -> true
            }
        }
    }

    /** 单窗口统一维护坐标，预览始终位于标题栏下方。 */
    private fun setOverlayTop(requestedTop: Int) {
        if (!::windowParams.isInitialized || !::overlayRoot.isInitialized) return
        val displayHeight = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windowManager.currentWindowMetrics.bounds.height()
        } else {
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            metrics.heightPixels
        }
        overlayTopY = requestedTop.coerceIn(0, (displayHeight - windowParams.height).coerceAtLeast(0))
        windowParams.y = overlayTopY
    }

    private fun updateOverlayPositions() {
        if (!::overlayRoot.isInitialized || !::windowParams.isInitialized) return
        setOverlayTop(windowParams.y)
        runCatching { windowManager.updateViewLayout(overlayRoot, windowParams) }
    }

    /** 标题栏在统一窗口中仍保留顶部圆角裁剪轮廓。 */
    private fun headerOutlineProvider(radiusPx: Float): ViewOutlineProvider =
        object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                if (view.width <= 0 || view.height <= 0) {
                    outline.setEmpty()
                    return
                }
                val radius = radiusPx.coerceAtMost(view.width / 2f)
                outline.setRoundRect(0, 0, view.width, view.height + radius.toInt(), radius)
                outline.alpha = 1f
            }
        }

    private fun setScanShape(square: Boolean, persist: Boolean = true) {
        squareScanShape = square
        if (persist) windowPrefs.edit().putBoolean(KEY_SQUARE_SCAN_SHAPE, square).apply()
        if (::shapeButton.isInitialized) {
            shapeButton.setIcon(
                if (square) PanelIcons.Icon.SCAN_SQUARE else PanelIcons.Icon.SCAN_RECTANGLE,
                if (square) "切换为自定义长方形扫描区域" else "切换为正方形扫描区域",
            )
        }
        if (::scanArea.isInitialized) scanArea.post {
            // 强制按当前开关重建扫描框：首次创建时 squareMode 的默认值并不代表
            // SharedPreferences 中上一次保存的形状，不能因状态值相同而跳过矩形恢复。
            if (squareScanShape == square) scanArea.setShape(square, force = true)
        }
    }

    private fun finishPrefixEditing() {
        scanDiag("finish prefix editing requested=$prefixEditingRequested hadFocus=$prefixEditorHadFocus imeRequested=$prefixImeRequested")
        val editor = prefixEditor
        // 预览层也会调用本方法。只有用户确实编辑过前缀时，才允许隐藏软键盘；
        // 否则悬浮标题栏的 windowToken 可能连带关闭微信/Excel 当前使用的输入法。
        val wasEditing = prefixEditingRequested || prefixEditorHadFocus || editor?.hasFocus() == true
        if (!wasEditing) return

        prefixEditingRequested = false
        prefixEditorHadFocus = false
        prefixImeRequested = false
        ScanPreferences.setPrefixEditorActive(false)
        if (editor?.hasFocus() == true) {
            runCatching {
                (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)
                    ?.hideSoftInputFromWindow(editor.windowToken, 0)
            }
            editor.clearFocus()
        }
        if (::windowParams.isInitialized && ::overlayRoot.isInitialized) {
            windowParams.flags = windowParams.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            updateOverlayPositions()
        }
    }

    /** 与青简 App 面板共用 PanelIcons 的 24dp 线框图标绘制风格。 */
    private inner class ScanToolbarIconView(
        context: Context,
        private var icon: PanelIcons.Icon,
        description: String,
    ) : View(context) {
        private var iconColorOverride: Int? = null
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = themePalette?.text ?: 0xFFFFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1.8f * resources.displayMetrics.density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        init {
            contentDescription = description
            isClickable = true
            isFocusable = true
        }

        fun setIcon(next: PanelIcons.Icon, description: String) {
            icon = next
            contentDescription = description
            invalidate()
        }

        fun setIconColor(color: Int?) {
            iconColorOverride = color
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            iconPaint.color = iconColorOverride ?: if (isEnabled) {
                themePalette?.text ?: 0xFFFFFFFF.toInt()
            } else 0x66FFFFFF
            PanelIcons.draw(
                canvas, icon, width / 2f, height / 2f,
                21f * resources.displayMetrics.density, iconPaint,
            )
        }
    }

    private var moveRawX = 0f
    private var moveRawY = 0f
    private var moveStartX = 0
    private var moveStartY = 0

    private fun moveWindow(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                moveRawX = event.rawX
                moveRawY = event.rawY
                moveStartX = windowParams.x
                moveStartY = windowParams.y
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                windowParams.x = (moveStartX + event.rawX - moveRawX).toInt()
                    .coerceIn(0, (resources.displayMetrics.widthPixels - windowParams.width).coerceAtLeast(0))
                setOverlayTop(moveStartY + (event.rawY - moveRawY).toInt())
                updateOverlayPositions()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> return true
        }
        return true
    }

    private var resizeRawX = 0f
    private var resizeRawY = 0f
    private var resizeStartW = 0
    private var resizeStartH = 0

    private fun resizeWindow(event: MotionEvent): Boolean {
        val density = resources.displayMetrics.density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resizeRawX = event.rawX
                resizeRawY = event.rawY
                resizeStartW = windowParams.width
                resizeStartH = windowParams.height
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val headerHeight = if (::headerView.isInitialized) headerView.height else (42 * density).toInt()
                val availableHeight = (resources.displayMetrics.heightPixels - windowParams.y - (100 * density).toInt())
                    .coerceAtLeast((headerHeight + 220 * density).toInt())
                val maxW = (resources.displayMetrics.widthPixels - windowParams.x).coerceAtLeast((220 * density).toInt())
                val minWidth = (220 * density).toInt()
                val minHeight = (headerHeight + 220 * density).toInt()
                val deltaX = event.rawX - resizeRawX
                val deltaY = event.rawY - resizeRawY
                windowParams.width = (resizeStartW + deltaX).toInt().coerceIn(minWidth, maxOf(minWidth, maxW))
                windowParams.height = (resizeStartH + deltaY).toInt().coerceIn(minHeight, availableHeight)
                updateOverlayPositions()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                saveWindowSize()
                return true
            }
        }
        return true
    }

    private fun saveWindowSize() {
        if (!::windowParams.isInitialized) return
        val density = resources.displayMetrics.density.coerceAtLeast(0.1f)
        windowPrefs.edit()
            .putInt(KEY_WIDTH_DP, (windowParams.width / density).toInt())
            .putInt(KEY_HEIGHT_DP, ((windowParams.height - (if (::headerView.isInitialized) headerView.height else 0)).coerceAtLeast(0) / density).toInt())
            .apply()
    }

    /**
     * 请求相机连续自动对焦与高质量边缘/降噪处理。由设备 ISP 执行，
     * Camera2 不支持这些模式时 CameraX 会按设备能力回退，不影响扫码流程。
     */
    private fun applyScanCaptureQuality(builder: Preview.Builder) {
        Camera2Interop.Extender(builder)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
            .setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
    }

    private fun applyScanCaptureQuality(builder: ImageAnalysis.Builder) {
        Camera2Interop.Extender(builder)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            // 分析流优先低延迟；预览/拍照流仍保留高画质配置。
            .setCaptureRequestOption(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
            .setCaptureRequestOption(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
    }

    private fun closeMlKitClients() {
        if (!clientsClosed.compareAndSet(false, true)) return
        if (::scanner.isInitialized) runCatching { scanner.close() }
        if (::textRecognizer.isInitialized) runCatching { textRecognizer.close() }
        val detector = objectDetector
        objectDetector = null
        runCatching { detector?.close() }
    }

    private fun getOrCreateObjectDetector(): ObjectDetector {
        objectDetector?.let { return it }
        val options = ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .enableMultipleObjects()
            .enableClassification()
            .build()
        return ObjectDetection.getClient(options).also { objectDetector = it }
    }

    private fun setObjectCountEnabled(enabled: Boolean) {
        if (enabled && (!ocrMode || shuttingDown)) return
        if (enabled) {
            try {
                getOrCreateObjectDetector()
            } catch (error: Exception) {
                android.util.Log.w(TAG, "Unable to initialize on-device object detector", error)
                Toast.makeText(this, "物体识别暂不可用", Toast.LENGTH_SHORT).show()
                return
            }
        }
        objectCountEnabled = enabled
        lastObjectCount = -1
        updateObjectCountTitle(null)
        if (::objectCountButton.isInitialized) {
            objectCountButton.setIcon(PanelIcons.Icon.OBJECTS, if (enabled) "停止物体数量识别" else "开始物体数量识别")
            objectCountButton.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC17212F.toInt())
                setStroke((2f * resources.displayMetrics.density).toInt().coerceAtLeast(1),
                    if (enabled) (themePalette?.brand ?: 0xFF55E6D0.toInt()) else 0xEEFFFFFF.toInt())
            }
            objectCountButton.isSelected = enabled
        }
        if (::headerView.isInitialized) headerView.requestLayout()
    }

    private fun updateObjectCountTitle(count: Int?) {
        val title = objectCountTitle ?: return
        if (!objectCountEnabled) {
            title.text = ""
            title.contentDescription = "物体识别未开启"
            compactObjectCountTitle?.text = ""
            compactObjectCountTitle?.contentDescription = "物体识别未开启"
            compactObjectCountTitle?.visibility = View.GONE
            return
        }
        if (count != null) lastObjectCount = count
        // 标题栏视觉标签只显示数字；完整描述保留给无障碍服务读取。
        val label = if (lastObjectCount < 0) "…" else lastObjectCount.toString()
        val description = if (lastObjectCount < 0) "正在识别物体数量" else "识别到 $lastObjectCount 个物体"
        title.text = label
        title.contentDescription = description
        compactObjectCountTitle?.text = label
        compactObjectCountTitle?.contentDescription = description
        compactObjectCountTitle?.visibility = if (ocrMode) View.VISIBLE else View.GONE
    }

    private fun startCamera() {
        if (shuttingDown) return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (shuttingDown || lifecycle.currentState == Lifecycle.State.DESTROYED) return@addListener
            try {
            val provider = future.get()
            cameraProvider = provider
            val maxResolution = ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .build()
            val previewBuilder = Preview.Builder()
                .setResolutionSelector(maxResolution)
            applyScanCaptureQuality(previewBuilder)
            val cameraPreview = previewBuilder.build().also {
                it.setSurfaceProvider(preview.surfaceProvider)
            }
            // 扫码分析不再跟随相机最高 2K/4K 分辨率：1280×960 足以解码常见二维码与一维码，
            // 同时降低每帧 YUV 读取、ZXing-C++ 与 ML Kit 的处理成本；预览和拍照仍保留最高画质。
            val analysisResolution = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        android.util.Size(1280, 960),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                    ),
                )
                .build()
            val analysisBuilder = ImageAnalysis.Builder()
                .setResolutionSelector(analysisResolution)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            applyScanCaptureQuality(analysisBuilder)
            val analysis = analysisBuilder.build()
            analysisUseCase = analysis
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setResolutionSelector(maxResolution)
                .build()
            imageCapture = capture
            analysis.setAnalyzer(executor) { proxy ->
                val media = proxy.image
                val accepted = synchronized(lifecycleGuard) {
                    !shuttingDown && (!ocrMode || objectCountEnabled) &&
                        media != null && processing.compareAndSet(false, true)
                }
                if (!accepted || media == null) {
                    // 识图模式暂停条码分析；忙碌、无图像或服务退出时立即释放当前帧。
                    runCatching { proxy.close() }
                } else {
                    try {
                        val frameNumber = analyzedFrameCount.incrementAndGet()
                        if (frameNumber == 1L || frameNumber % 120L == 0L) {
                            scanDiag("camera analysis active frames=" + frameNumber + " size=" + proxy.width + "x" + proxy.height +
                                " rotation=" + proxy.imageInfo.rotationDegrees + " ocrMode=" + ocrMode + " objectCount=" + objectCountEnabled)
                        }

                        // 拍照识字模式下，物体数量按钮开启后对实时预览帧运行本机 ML Kit 物体检测。
                        if (ocrMode && objectCountEnabled) {
                            val detector = objectDetector
                            if (detector == null) {
                                processing.set(false)
                                runCatching { proxy.close() }
                                return@setAnalyzer
                            }
                            detector.process(InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees))
                                .addOnSuccessListener(ContextCompat.getMainExecutor(this@ScanOverlayService)) { objects ->
                                    if (!shuttingDown && objectCountEnabled && ::preview.isInitialized) {
                                        val transform = preview.outputTransform?.let { output ->
                                            runCatching { CoordinateTransform(transformFactory.getOutputTransform(proxy), output) }.getOrNull()
                                        }
                                        val previewBounds = RectF(0f, 0f, preview.width.toFloat(), preview.height.toFloat())
                                        val count = objects.count { detected ->
                                            val bounds = RectF(detected.boundingBox)
                                            if (transform != null) transform.mapRect(bounds)
                                            RectF.intersects(previewBounds, bounds)
                                        }
                                        updateObjectCountTitle(count)
                                    }
                                }
                                .addOnFailureListener(ContextCompat.getMainExecutor(this@ScanOverlayService)) { error ->
                                    if (!shuttingDown && objectCountEnabled) android.util.Log.w(TAG, "Live object-count recognition failed", error)
                                }
                                .addOnCompleteListener(ContextCompat.getMainExecutor(this@ScanOverlayService)) {
                                    processing.set(false)
                                    runCatching { proxy.close() }
                                    if (shuttingDown) closeMlKitClients()
                                }
                            return@setAnalyzer
                        }

                        // 先将屏幕取景框映射成真实图像 ROI；映射失败时不做整帧扫描兜底。
                        val scanCrop = if (!ocrMode) {
                            proxy.mapViewRoiToImageRect(preview.width, preview.height, scanArea.boundsInView())
                        } else null
                        if (!ocrMode && scanCrop == null) {
                            processing.set(false)
                            runCatching { proxy.close() }
                            return@setAnalyzer
                        }
                        // Binary Eye 同源 ZXing-C++ 只读取 scanCrop 内的像素。
                        val nativeDecoded = if (android.os.SystemClock.elapsedRealtime() >= cameraWarmupUntil && scanCrop != null) {
                            decodeWithZxing(proxy, scanCrop)
                        } else {
                            null
                        }
                        if (nativeDecoded != null) {
                            val value = nativeDecoded
                            // ZXing-C++ 只读取取景框 ROI；有效结果直接提交，不再用旋转后的条码坐标二次过滤。
                            ContextCompat.getMainExecutor(this@ScanOverlayService).execute {
                                try {
                                    handleZxingResult(value)
                                } finally {
                                    processing.set(false)
                                    runCatching { proxy.close() }
                                    if (shuttingDown) closeMlKitClients()
                                }
                            }
                            return@setAnalyzer
                        }

                        // ZXing-C++ 已逐帧尝试；ML Kit 作为备用通道限频，避免持续占用相机分析线程。
                        // 先判断是否需要备用识别，再复制 ROI 的 NV21，避免跳过帧仍执行整段像素拷贝。
                        val fallbackNow = android.os.SystemClock.elapsedRealtime()
                        if (fallbackNow - lastMlKitFallbackAt < 120L) {
                            processing.set(false)
                            runCatching { proxy.close() }
                            return@setAnalyzer
                        }
                        lastMlKitFallbackAt = fallbackNow
                        // ML Kit 备用通道同样只接收取景框裁剪后的 NV21，不再分析整张预览图。
                        val mlKitImage = scanCrop?.let { proxy.toCroppedInputImage(it) }
                        if (mlKitImage == null) {
                            processing.set(false)
                            runCatching { proxy.close() }
                            if (shuttingDown) closeMlKitClients()
                            return@setAnalyzer
                        }
                        scanner.process(mlKitImage)
                            .addOnSuccessListener { codes ->
                                // Task 可能在 Service 销毁后才完成；先检查生命周期，禁止销毁后的诊断/UI访问。
                                if (shuttingDown || lifecycle.currentState == Lifecycle.State.DESTROYED) {
                                    return@addOnSuccessListener
                                }
                                if (codes.isNotEmpty()) {
                                    val hits = barcodeResultFrameCount.incrementAndGet()
                                    scanDiag("ML Kit fallback returned ${codes.size} barcode candidates; hitFrames=$hits")
                                }
                                if (!::preview.isInitialized || !::scanArea.isInitialized || scanCrop == null) return@addOnSuccessListener
                                runCatching {
                                    if (android.os.SystemClock.elapsedRealtime() < cameraWarmupUntil) return@runCatching
                                    val outputWidth = if (proxy.imageInfo.rotationDegrees == 90 || proxy.imageInfo.rotationDegrees == 270) scanCrop.height() else scanCrop.width()
                                    val outputHeight = if (proxy.imageInfo.rotationDegrees == 90 || proxy.imageInfo.rotationDegrees == 270) scanCrop.width() else scanCrop.height()
                                    val croppedBounds = RectF(0f, 0f, outputWidth.toFloat(), outputHeight.toFloat())
                                    codes.forEach { code ->
                                        val value = (code.rawValue ?: code.displayValue)?.trim().orEmpty()
                                        if (value.isBlank() || !ScanPreferences.accepts(this@ScanOverlayService, value)) return@forEach
                                        val bounds = code.boundingBox?.let { RectF(it) }
                                        if (bounds != null && !croppedBounds.contains(bounds)) return@forEach
                                        val centerX = bounds?.centerX() ?: outputWidth / 2f
                                        val centerY = bounds?.centerY() ?: outputHeight / 2f
                                        if (!hasStableBarcode(value, centerX, centerY)) return@forEach
                                        scanDiag("strict ROI ML Kit accepted crop=" + scanCrop.width() + "x" + scanCrop.height())
                                        if (shouldDeliverCode(value)) deliverResult(value)
                                    }
                                }.onFailure { android.util.Log.w(TAG, "Barcode ROI fallback failed", it) }
                            }
                            .addOnFailureListener { error ->
                                if (shuttingDown || lifecycle.currentState == Lifecycle.State.DESTROYED) {
                                    return@addOnFailureListener
                                }
                                scanDiag("ML Kit fallback frame analysis failed: ${error.javaClass.simpleName}: ${error.message}", warning = true)
                            }
                            .addOnCompleteListener {
                                processing.set(false)
                                runCatching { proxy.close() }
                                if (shuttingDown) closeMlKitClients()
                            }
                    } catch (error: Throwable) {
                        processing.set(false)
                        runCatching { proxy.close() }
                        android.util.Log.e(TAG, "Unable to submit barcode frame to ZXing-C++ / ML Kit", error)
                        if (shuttingDown) closeMlKitClients()
                    }
                }
            }
            provider.unbindAll()
            // 拍照识字与实际浮窗预览使用同一视口比例。ImageCapture 会按该 ViewPort 裁切，
            // 避免识别到预览窗口之外、用户根本看不到的画面。
            val displayMetrics = resources.displayMetrics
            val estimatedHeaderHeight = headerView.height.takeIf { it > 0 }
                ?: (if (windowParams.width < 300f * displayMetrics.density) 82f else 42f)
                    .let { (it * displayMetrics.density).toInt() }
            val previewWidth = preview.width.takeIf { it > 0 } ?: windowParams.width.coerceAtLeast(1)
            val previewHeight = preview.height.takeIf { it > 0 }
                ?: (windowParams.height - estimatedHeaderHeight).coerceAtLeast(1)
            val previewAspect = Rational(previewWidth, previewHeight)
            val windowViewPort = ViewPort.Builder(
                previewAspect,
                preview.display?.rotation ?: android.view.Surface.ROTATION_0,
            ).setScaleType(ViewPort.FILL_CENTER).build()
            val cameraUseCases = UseCaseGroup.Builder()
                .setViewPort(windowViewPort)
                .addUseCase(cameraPreview)
                .addUseCase(analysis)
                .addUseCase(capture)
                .build()
            camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, cameraUseCases)
            scanDiag("camera bound lens=back viewport=window:" + previewWidth + "x" + previewHeight + " preview=highest analysis=1280x960 capture=highest")
            cameraWarmupUntil = android.os.SystemClock.elapsedRealtime() + CAMERA_WARMUP_MS
            // 对准用户实际调整的扫描框中心触发一次主动对焦；之后仍保持连续自动对焦。
            preview.post {
                if (shuttingDown || preview.width <= 0 || preview.height <= 0) return@post
                runCatching {
                    val roi = scanArea.boundsInView()
                    val point = preview.meteringPointFactory.createPoint(roi.centerX(), roi.centerY())
                    val action = FocusMeteringAction.Builder(point)
                        .setAutoCancelDuration(3, TimeUnit.SECONDS)
                        .build()
                    camera?.cameraControl?.startFocusAndMetering(action)
                }.onFailure { android.util.Log.w(TAG, "Initial scan focus request failed", it) }
            }
            torchButton.isEnabled = camera?.cameraInfo?.hasFlashUnit() == true
            torchButton.alpha = if (torchButton.isEnabled) 1f else 0.4f
            torchButton.contentDescription = if (torchButton.isEnabled) "打开手电筒" else "当前摄像头没有闪光灯"
            } catch (error: Exception) {
                val detail = "camera binding failed: ${error.javaClass.simpleName}: ${error.message}"
                scanDiag(detail, warning = true)
                android.util.Log.e(TAG, detail, error)
                AppLog.error("[SCAN_DIAG] $detail\n${android.util.Log.getStackTraceString(error)}")
                stopSelf()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Binary Eye 同款 ZXing-C++ 兜底：直接读取 CameraX Y 平面，启用困难识别、旋转、反色与降采样。 */
    private fun decodeWithZxing(proxy: androidx.camera.core.ImageProxy, scanCrop: android.graphics.Rect): String? {
        if (proxy.planes.firstOrNull() == null || scanCrop.width() < 2 || scanCrop.height() < 2) return null
        useLocalAverage = !useLocalAverage
        val binarizer = if (useLocalAverage) BarcodeReader.Binarizer.LOCAL_AVERAGE else BarcodeReader.Binarizer.GLOBAL_HISTOGRAM
        val originalCrop = android.graphics.Rect(proxy.cropRect)
        val result = try {
            proxy.cropRect.set(scanCrop)
            binaryEyeReader.options.binarizer = binarizer
            binaryEyeReader.read(proxy).firstOrNull()
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Binary Eye ZXing-C++ ROI decode failed", error)
            null
        } finally {
            proxy.cropRect.set(originalCrop)
        } ?: return null
        val value = result.text?.trim().orEmpty()
        if (value.isEmpty()) return null
        // ZXing-C++ 已经只读取 scanCrop 中的像素，结果天然不可能来自取景框外。
        // 不再把旋转后的 ROI 坐标当成原始帧坐标二次映射，避免 90°/270° 时误拒绝有效条码。
        return value
    }

    private fun handleZxingResult(value: String) {
        if (shuttingDown || lifecycle.currentState == Lifecycle.State.DESTROYED ||
            !ScanPreferences.accepts(this, value)
        ) return
        scanDiag("ZXing-C++ accepted via strict cropped ROI")
        if (shouldDeliverCode(value)) deliverResult(value)
    }

    /** 两种扫描模式明确互斥：拍照识图时暂停条码分析并显示拍照按钮。 */
    private fun setOcrMode(enabled: Boolean) {
        scanDiag("scan mode changed mode=" + (if (enabled) "ocr" else "barcode"))
        ocrMode = enabled
        windowPrefs.edit().putBoolean(KEY_OCR_MODE, enabled).apply()
        if (::modeButton.isInitialized) {
            modeButton.setIcon(
                if (enabled) PanelIcons.Icon.QR_SCAN else PanelIcons.Icon.CAMERA,
                if (enabled) "切换到连续扫码" else "切换到拍照识图",
            )
        }
        if (::captureButton.isInitialized) {
            captureButton.visibility = if (enabled) View.VISIBLE else View.GONE
            captureButton.isEnabled = enabled
            captureButton.alpha = if (enabled) 1f else 0f
            if (enabled) captureButton.post { restoreCaptureButtonPosition() }
        }
        if (::objectCountButton.isInitialized) {
            if (!enabled) setObjectCountEnabled(false)
            objectCountButton.visibility = if (enabled) View.VISIBLE else View.GONE
            objectCountButton.isEnabled = enabled
            objectCountButton.alpha = if (enabled) 1f else 0f
            if (enabled) objectCountButton.post { restoreObjectCountButtonPosition() }
        }
        if (::scanArea.isInitialized) {
            // 拍照识图模式不显示扫码框；切回连续扫码时恢复。
            scanArea.visibility = if (enabled) View.GONE else View.VISIBLE
            scanArea.invalidate()
        }
    }

    /** 拍照识图仅在本机运行 ML Kit；识别完成后将整段文字写入当前输入框。 */
    private fun capturePhotoForOcr() {
        if (shuttingDown) return
        val capture = imageCapture ?: run {
            Toast.makeText(this, "相机尚未准备好，请稍后再试", Toast.LENGTH_SHORT).show()
            return
        }
        if (!processing.compareAndSet(false, true)) {
            if (objectCountEnabled) setObjectCountEnabled(false)
            android.os.Handler(mainLooper).postDelayed({
                if (!shuttingDown && ocrMode) capturePhotoForOcr()
            }, 90L)
            return
        }
        capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: androidx.camera.core.ImageProxy) {
                if (shuttingDown) {
                    runCatching { image.close() }
                    processing.set(false)
                    closeMlKitClients()
                    return
                }
                val media = image.image
                if (media == null) {
                    runCatching { image.close() }
                    processing.set(false)
                    if (shuttingDown) closeMlKitClients()
                    android.os.Handler(mainLooper).post {
                        if (!shuttingDown) Toast.makeText(this@ScanOverlayService, "照片读取失败，请重试", Toast.LENGTH_SHORT).show()
                    }
                    return
                }
                textRecognizer.process(InputImage.fromMediaImage(media, image.imageInfo.rotationDegrees))
                    .addOnSuccessListener { result ->
                        val recognized = result.text.trim()
                        android.os.Handler(mainLooper).post {
                            if (shuttingDown) return@post
                            if (recognized.isBlank()) {
                                Toast.makeText(this@ScanOverlayService, "没有识别到文字，请调整角度后重拍", Toast.LENGTH_SHORT).show()
                            } else {
                                deliverResult(recognized)
                                Toast.makeText(this@ScanOverlayService, "已识别文字并粘贴到输入框", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .addOnFailureListener {
                        android.os.Handler(mainLooper).post {
                            if (!shuttingDown) {
                                Toast.makeText(this@ScanOverlayService, "文字识别失败，请重试", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .addOnCompleteListener {
                        runCatching { image.close() }
                        processing.set(false)
                        if (shuttingDown) closeMlKitClients()
                    }
            }

            override fun onError(exception: ImageCaptureException) {
                processing.set(false)
                if (shuttingDown) closeMlKitClients()
                android.os.Handler(mainLooper).post {
                    if (!shuttingDown) Toast.makeText(this@ScanOverlayService, "拍照失败：${exception.message ?: "请重试"}", Toast.LENGTH_SHORT).show()
                }
            }
        })
    }

    /** 扫描框移动/调整后把自动对焦与测光点重新放到当前识别区域中心。 */
    private fun focusOnScanArea() {
        if (shuttingDown || !::preview.isInitialized || !::scanArea.isInitialized) return
        val activeCamera = camera ?: return
        runCatching {
            val roi = scanArea.boundsInView()
            val point = preview.meteringPointFactory.createPoint(roi.centerX(), roi.centerY())
            val action = FocusMeteringAction.Builder(point)
                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                .build()
            activeCamera.cameraControl.startFocusAndMetering(action)
            scanDiag("scan area focus requested center=${roi.centerX().toInt()},${roi.centerY().toInt()}")
        }.onFailure { android.util.Log.w(TAG, "Scan-area autofocus request failed", it) }
    }

    private fun toggleTorch() {
        val activeCamera = camera ?: return
        if (!activeCamera.cameraInfo.hasFlashUnit()) {
            Toast.makeText(this, "当前摄像头没有闪光灯", Toast.LENGTH_SHORT).show()
            return
        }
        torchEnabled = !torchEnabled
        activeCamera.cameraControl.enableTorch(torchEnabled)
        torchButton.setIcon(
            if (torchEnabled) PanelIcons.Icon.FLASHLIGHT_ON else PanelIcons.Icon.FLASHLIGHT,
            if (torchEnabled) "关闭手电筒" else "打开手电筒",
        )
        torchButton.isSelected = torchEnabled
    }

    /** 条码完整边界必须落在用户指定的取景框内。 */
    private fun isBarcodeInsideScanArea(roi: RectF, bounds: RectF): Boolean =
        !bounds.isEmpty && roi.contains(bounds)

    /**
     * 对同一内容做跨帧确认；放宽轻微抖动和跨帧时间窗口，避免小码/手持抖动时难以命中。
     * 仍要求连续两帧识别到同一内容，避免单帧误读。
     */
    private fun hasStableBarcode(value: String, centerX: Float, centerY: Float): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val previous = stableBarcodeHits[value]
        val tolerance = (minOf(preview.width, preview.height) * 0.18f).coerceAtLeast(36f)
        val stable = previous != null &&
            now - previous.lastAt <= STABLE_HIT_WINDOW_MS &&
            kotlin.math.hypot((centerX - previous.centerX).toDouble(), (centerY - previous.centerY).toDouble()) <= tolerance
        val count = if (stable) previous!!.count + 1 else 1
        stableBarcodeHits[value] = StableBarcodeHit(now, count, centerX, centerY)
        if (stableBarcodeHits.size > MAX_TRACKED_CODES) {
            val cutoff = now - DUPLICATE_CACHE_TTL_MS
            stableBarcodeHits.entries.removeAll { it.value.lastAt < cutoff }
        }
        return count >= STABLE_HIT_COUNT
    }

    /**
     * 抑制连续帧重复结果，并限制缓存容量；持续扫描大量不同条码时不会无限增长。
     * 同一条码在抑制窗口内不刷新时间戳，避免连续命中导致永远无法再次提交。
     */
    private fun shouldDeliverCode(value: String): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        // 按完整原始内容去重，不使用前缀/后缀包含关系。
        val exactKey = value
        val previous = lastDeliveredAt[exactKey]
        if (previous != null && now - previous < DUPLICATE_SUPPRESS_MS) return false
        lastDeliveredAt[exactKey] = now
        if (lastDeliveredAt.size > MAX_TRACKED_CODES) {
            val cutoff = now - DUPLICATE_CACHE_TTL_MS
            lastDeliveredAt.entries.removeAll { it.value < cutoff }
            val excess = lastDeliveredAt.size - MAX_TRACKED_CODES
            if (excess > 0) lastDeliveredAt.keys.take(excess).forEach(lastDeliveredAt::remove)
        }
        return true
    }

    private fun deliverResult(value: String) {
        if (shuttingDown) return
        android.os.Handler(mainLooper).post {
            if (shuttingDown) return@post
            // 剪贴板补录统一由输入法服务按内容去重后完成，扫描端不覆盖现有剪贴板。
            scanDiag("broadcast scan result length=${value.length} editorPrefixActive=${ScanPreferences.isPrefixEditorActive()}")
            sendBroadcast(
                Intent(ScanPreferences.ACTION_RESULT)
                    .setPackage(packageName)
                    .putExtra(ScanPreferences.EXTRA_TEXT, value)
                    // 只有悬浮扫描模式才允许自动回车；普通扫描模式保留原有输入行为。
                    .putExtra(ScanPreferences.EXTRA_ENTER, ScanPreferences.autoEnter(this)),
            )
            if (ScanPreferences.vibrate(this)) {
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (vibrator?.hasVibrator() == true) {
                    vibrator.vibrate(VibrationEffect.createOneShot(55L, VibrationEffect.DEFAULT_AMPLITUDE))
                }
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "扫码悬浮窗", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder.setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("青简正在持续扫码")
            .setContentText("悬浮扫码窗不会切换当前输入框焦点")
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        scanDiag("onDestroy shuttingDown=$shuttingDown processing=${processing.get()} prefixEditing=$prefixEditingRequested rootAttached=${::root.isInitialized && root.isAttachedToWindow}", warning = true)
        synchronized(lifecycleGuard) { shuttingDown = true }
        prefixEditingRequested = false
        prefixEditorHadFocus = false
        ScanPreferences.setPrefixEditorActive(false)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        runCatching { analysisUseCase?.clearAnalyzer() }
        runCatching { cameraProvider?.unbindAll() }
        // 正在处理的 ML Kit Task 完成后才关闭识别器，避免 close 与识别任务竞争。
        if (!processing.get()) closeMlKitClients()
        saveWindowSize()
        if (::overlayRoot.isInitialized) runCatching { windowManager.removeView(overlayRoot) }
        executor.shutdown()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private inner class ScanAreaView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val prefs = getSharedPreferences("barcode_scan_area", MODE_PRIVATE)
        private val rect = RectF()
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = themePalette?.brand ?: 0xFF55E6D0.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
        }
        private val outsideShade = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xA8000000.toInt()
            style = Paint.Style.FILL
        }
        private val insideGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (themePalette?.brand ?: 0xFF55E6D0.toInt()).let { (it and 0x00FFFFFF) or 0x10000000 }
            style = Paint.Style.FILL
        }
        private val crosshair = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66FFFFFF
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        private val cornerMarks = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = themePalette?.brand ?: 0xFF55E6D0.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 3f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        // Binary Eye 式单点裁切手柄：手柄固定在取景框右下角，拖动时以框中心为锚点扩张/收缩。
        private val handleShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66000000
            style = Paint.Style.FILL
        }
        private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF7F9FC.toInt()
            style = Paint.Style.FILL
        }
        private val handleBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCC263445.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
        }
        private val handleGrip = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF657386.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
            strokeCap = Paint.Cap.ROUND
        }
        private var downX = 0f
        private var downY = 0f
        private var start = RectF()
        private var resizing = false
        private var squareMode = false
        private var touchInScanArea = false
        private var downZoomRatio = 1f
        private var verticalZoomGesture = false
        private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
        private val handleHitRadius = 30f * density
        private val handleDrawRadius = 11f * density
        private val edgeInset = 10f * density
        private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val activeCamera = camera ?: return false
                val zoom = activeCamera.cameraInfo.zoomState.value ?: return false
                val next = (zoom.zoomRatio * detector.scaleFactor)
                    .coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio)
                activeCamera.cameraControl.setZoomRatio(next)
                return true
            }
        })

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            if (w <= 0 || h <= 0) return
            if (rect.isEmpty) {
                rect.set(
                    prefs.getFloat("left", .12f) * w,
                    prefs.getFloat("top", .30f) * h,
                    prefs.getFloat("right", .88f) * w,
                    prefs.getFloat("bottom", .68f) * h,
                )
                clampRect()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            // Binary Eye 风格：框外压暗、框内保持清晰；四角短线与单个右下角拖动手柄明确表示 ROI。
            val mask = android.graphics.Path().apply {
                fillType = android.graphics.Path.FillType.EVEN_ODD
                addRect(0f, 0f, width.toFloat(), height.toFloat(), android.graphics.Path.Direction.CW)
                addRoundRect(rect, 8f * density, 8f * density, android.graphics.Path.Direction.CW)
            }
            canvas.drawPath(mask, outsideShade)
            canvas.drawRoundRect(rect, 8f * density, 8f * density, insideGlow)
            canvas.drawRoundRect(rect, 8f * density, 8f * density, stroke)

            canvas.drawLine(rect.centerX(), rect.top + 8f * density, rect.centerX(), rect.bottom - 8f * density, crosshair)
            canvas.drawLine(rect.left + 8f * density, rect.centerY(), rect.right - 8f * density, rect.centerY(), crosshair)
            val corner = 22f * density
            val inset = 1.5f * density
            val l = rect.left + inset
            val t = rect.top + inset
            val r = rect.right - inset
            val b = rect.bottom - inset
            canvas.drawLine(l, t + corner, l, t, cornerMarks); canvas.drawLine(l, t, l + corner, t, cornerMarks)
            canvas.drawLine(r - corner, t, r, t, cornerMarks); canvas.drawLine(r, t, r, t + corner, cornerMarks)
            canvas.drawLine(l, b - corner, l, b, cornerMarks); canvas.drawLine(l, b, l + corner, b, cornerMarks)
            canvas.drawLine(r - corner, b, r, b, cornerMarks); canvas.drawLine(r, b - corner, r, b, cornerMarks)

            val handleX = rect.right
            val handleY = rect.bottom
            canvas.drawCircle(handleX + 1f * density, handleY + 2f * density, handleDrawRadius + 1f * density, handleShadow)
            canvas.drawCircle(handleX, handleY, handleDrawRadius, handleFill)
            canvas.drawCircle(handleX, handleY, handleDrawRadius, handleBorder)
            val gripOffset = 4f * density
            canvas.drawLine(handleX - gripOffset, handleY + gripOffset, handleX + gripOffset, handleY - gripOffset, handleGrip)
            canvas.drawLine(handleX - gripOffset * .25f, handleY + gripOffset, handleX + gripOffset, handleY - gripOffset * .25f, handleGrip)
        }

        fun boundsInView(): RectF = RectF(rect)

        fun setShape(square: Boolean, force: Boolean = false) {
            if (width <= 0 || height <= 0 || (!force && square == squareMode)) return
            val centerX = if (rect.isEmpty) width / 2f else rect.centerX()
            val centerY = if (rect.isEmpty) height / 2f else rect.centerY()
            if (square) {
                // 只有用户从长方形主动切到正方形时才保存当前框；
                // 窗口重建时 rect 先读到的是上次显示的正方形，不能覆盖已保存的长方形。
                if (!force) saveCustomRect()
                val side = minOf(width * 0.68f, height * 0.68f)
                rect.set(centerX - side / 2f, centerY - side / 2f,
                    centerX + side / 2f, centerY + side / 2f)
            } else if (prefs.contains("custom_left") && prefs.contains("custom_top") &&
                prefs.contains("custom_right") && prefs.contains("custom_bottom")) {
                rect.set(
                    prefs.getFloat("custom_left", .12f) * width,
                    prefs.getFloat("custom_top", .30f) * height,
                    prefs.getFloat("custom_right", .88f) * width,
                    prefs.getFloat("custom_bottom", .68f) * height,
                )
            } else {
                val targetWidth = width * 0.76f
                val targetHeight = height * 0.38f
                rect.set(centerX - targetWidth / 2f, centerY - targetHeight / 2f,
                    centerX + targetWidth / 2f, centerY + targetHeight / 2f)
            }
            squareMode = square
            clampRect()
            saveRect()
            invalidate()
        }

        private fun saveCustomRect() {
            if (width <= 0 || height <= 0) return
            prefs.edit()
                .putFloat("custom_left", rect.left / width)
                .putFloat("custom_top", rect.top / height)
                .putFloat("custom_right", rect.right / width)
                .putFloat("custom_bottom", rect.bottom / height)
                .apply()
        }

        private fun clampRect() {
            val minW = 100f * density
            val minH = 48f * density
            if (width <= 0 || height <= 0) return
            val minX = edgeInset.coerceAtMost(width / 4f)
            val minY = edgeInset.coerceAtMost(height / 4f)
            rect.left = rect.left.coerceIn(minX, (width - minX - minW).coerceAtLeast(minX))
            rect.top = rect.top.coerceIn(minY, (height - minY - minH).coerceAtLeast(minY))
            rect.right = rect.right.coerceIn(rect.left + minW, (width - minX).coerceAtLeast(rect.left + minW))
            rect.bottom = rect.bottom.coerceIn(rect.top + minH, (height - minY).coerceAtLeast(rect.top + minH))
        }

        private fun resizeFromHandle(x: Float, y: Float) {
            val centerX = start.centerX()
            val centerY = start.centerY()
            val minHalfW = 50f * density
            val minHalfH = 24f * density
            val maxHalfW = minOf(centerX - edgeInset, width - edgeInset - centerX).coerceAtLeast(minHalfW)
            val maxHalfH = minOf(centerY - edgeInset, height - edgeInset - centerY).coerceAtLeast(minHalfH)
            val halfW: Float
            val halfH: Float
            if (squareMode) {
                // 正方形模式按较短轴约束，拖动手柄不会把扫描框拉成矩形。
                val maxHalf = minOf(maxHalfW, maxHalfH)
                val requested = minOf(kotlin.math.abs(x - centerX), kotlin.math.abs(y - centerY))
                val half = requested.coerceIn(minOf(minHalfW, maxHalf), maxHalf)
                halfW = half
                halfH = half
            } else {
                halfW = kotlin.math.abs(x - centerX).coerceIn(minHalfW, maxHalfW)
                halfH = kotlin.math.abs(y - centerY).coerceIn(minHalfH, maxHalfH)
            }
            rect.set(centerX - halfW, centerY - halfH, centerX + halfW, centerY + halfH)
            invalidate()
        }

        private fun saveRect() {
            if (width <= 0 || height <= 0) return
            prefs.edit().putFloat("left", rect.left / width).putFloat("top", rect.top / height)
                .putFloat("right", rect.right / width).putFloat("bottom", rect.bottom / height).apply()
            if (!squareMode) saveCustomRect()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            scaleDetector.onTouchEvent(event)
            // 双指捏合只调整镜头变焦倍率，不改变悬浮窗尺寸；窗口大小与相机视野倍率互不绑定。
            if (event.pointerCount > 1 || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN ||
                event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) touchInScanArea = false
                return true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    finishPrefixEditing()
                    downX = event.x
                    downY = event.y
                    start = RectF(rect)
                    downZoomRatio = camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f
                    verticalZoomGesture = false
                    val handleDx = event.x - start.right
                    val handleDy = event.y - start.bottom
                    resizing = kotlin.math.hypot(handleDx.toDouble(), handleDy.toDouble()) <= handleHitRadius
                    touchInScanArea = rect.contains(event.x, event.y) || resizing
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (!resizing && !verticalZoomGesture &&
                        kotlin.math.abs(dy) > touchSlop &&
                        kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.15f
                    ) {
                        verticalZoomGesture = true
                    }
                    if (verticalZoomGesture) {
                        val activeCamera = camera ?: return true
                        val zoom = activeCamera.cameraInfo.zoomState.value ?: return true
                        val travel = (height * 0.55f).coerceAtLeast(1f)
                        val scale = kotlin.math.exp((-dy / travel).toDouble()).toFloat()
                        val next = (downZoomRatio * scale)
                            .coerceIn(zoom.minZoomRatio, zoom.maxZoomRatio)
                        activeCamera.cameraControl.setZoomRatio(next)
                        return true
                    }
                    if (!touchInScanArea) return true
                    if (resizing) {
                        // 与 Binary Eye 一样：单一角点手柄拖动，以扫描框中心为锚点改变 ROI。
                        resizeFromHandle(event.x, event.y)
                    } else {
                        val w = start.width()
                        val h = start.height()
                        rect.set(
                            (start.left + dx).coerceIn(edgeInset, (width - edgeInset - w).coerceAtLeast(edgeInset)),
                            (start.top + dy).coerceIn(edgeInset, (height - edgeInset - h).coerceAtLeast(edgeInset)),
                            0f,
                            0f,
                        )
                        rect.right = rect.left + w
                        rect.bottom = rect.top + h
                    }
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (touchInScanArea && !verticalZoomGesture) {
                        saveRect()
                        focusOnScanArea()
                    }
                    touchInScanArea = false
                    resizing = false
                    verticalZoomGesture = false
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    touchInScanArea = false
                    resizing = false
                    verticalZoomGesture = false
                    return true
                }
            }
            return true
        }
    }

    companion object {
        private const val TAG = "QingjianScan"
        private const val NOTIFICATION_ID = 2921
        private const val CHANNEL_ID = "qingjian_scan_overlay"
        private const val WINDOW_PREFS = "scan_overlay_window"
        private const val KEY_WIDTH_DP = "width_dp"
        private const val KEY_HEIGHT_DP = "height_dp"
        private const val KEY_WINDOW_X_DP = "window_x_dp"
        private const val KEY_WINDOW_TOP_DP = "window_top_dp"
        private const val KEY_CAPTURE_X_RATIO = "capture_x_ratio"
        private const val KEY_CAPTURE_Y_RATIO = "capture_y_ratio"
        private const val KEY_OBJECT_X_RATIO = "object_x_ratio"
        private const val KEY_OBJECT_Y_RATIO = "object_y_ratio"
        private const val KEY_OCR_MODE = "ocr_mode"
        private const val KEY_SQUARE_SCAN_SHAPE = "square_scan_shape"
        const val ACTION_STOP = "app.qingjian.inputmethod.action.STOP_SCAN_OVERLAY"
        private const val DUPLICATE_SUPPRESS_MS = 1_500L
        private const val DUPLICATE_CACHE_TTL_MS = 15_000L
        private const val MAX_TRACKED_CODES = 128
        private const val CAMERA_WARMUP_MS = 300L
        private const val STABLE_HIT_WINDOW_MS = 1_500L
        private const val STABLE_HIT_COUNT = 1
    }
}
