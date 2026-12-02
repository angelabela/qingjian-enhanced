package app.qingjian.inputmethod.scan.v2

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.provider.Settings
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.HorizontalScrollView
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.camera.view.TransformExperimental
import androidx.camera.view.transform.OutputTransform
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.LiveData
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * V2-only camera foreground service. It owns a real CameraX preview and a
 * frame overlay in one window, performs ROI-only barcode or Chinese OCR recognition, and presents typed results.
 */
@OptIn(TransformExperimental::class)
class ScannerV2CameraForegroundService : LifecycleService() {
    private var windowManager: WindowManager? = null
    private var previewWindowContext: Context? = null
    private var previewWindow: View? = null
    private var previewView: PreviewView? = null
    private var frameView: ScannerV2FrameView? = null
    private var resultCard: LinearLayout? = null
    // Keep the pending accessibility announcement cancellable when a card is dismissed.
    private var resultAnnouncement: Runnable? = null
    private var previewTransformLayoutListener: View.OnLayoutChangeListener? = null
    // Removed explicitly if a session stops before PreviewView exposes its ViewPort.
    private var previewBindLayoutListener: View.OnLayoutChangeListener? = null
    // LiveData observers belong to a camera activation, not to the lifetime of this Service.
    private var previewStreamState: LiveData<PreviewView.StreamState>? = null
    private var cameraState: LiveData<CameraState>? = null
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var analyzerExecutor: ExecutorService? = null
    private var cameraBound = false
    private var barcodeScanner: BarcodeScanner? = null
    private var textRecognizer: TextRecognizer? = null
    @Volatile private var recognitionMode = ScannerV2Mode.BARCODE
    private val recognitionInFlight = AtomicBoolean(false)
    private val resultGateEpoch = ScannerV2ResultGateEpoch()
    private val barcodeResultGate = ScannerV2BarcodeResultGate()
    private val ocrResultGate = ScannerV2OcrResultGate()
    private val scannerCloseLock = Any()
    private data class RecognitionClients(val barcode: BarcodeScanner?, val text: TextRecognizer?)
    // Old ML Kit tasks may outlive a scan activation. Keep their clients detached
    // from the fields used by a subsequently started activation.
    private val pendingRecognitionClients = ScannerV2DeferredCleanupQueue<RecognitionClients>()
    private var barcodeModeButton: Button? = null
    private var ocrModeButton: Button? = null
    private data class PreviewGeometrySnapshot(val aperture: RectF, val outputTransform: OutputTransform)
    @Volatile private var previewGeometry: PreviewGeometrySnapshot? = null
    @Volatile private var latestRoi: Rect? = null
    @Volatile private var roiTransformWarningLogged = false
    @Volatile private var showingResult = false
    private var stopping = false
    private val epochs = ScannerV2SessionEpoch()
    private lateinit var lifecycleCoordinator: ScannerV2CameraLifecycleCoordinator
    private var sessionEpoch: Long? = null
    private val accessMonitorHandler = Handler(Looper.getMainLooper())
    private var accessMonitorEpoch: Long? = null
    private val accessMonitor = object : Runnable {
        override fun run() {
            val epoch = accessMonitorEpoch ?: return
            if (stopping || !epochs.isCurrent(epoch)) return
            val accessGranted = ScannerV2SessionAccessPolicy.shouldContinue(
                cameraPermissionGranted = checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
                overlayPermissionGranted = Settings.canDrawOverlays(this@ScannerV2CameraForegroundService),
            )
            if (!accessGranted) {
                android.util.Log.w(TAG, "V2 camera session access was revoked; stopping session")
                failSession(epoch)
                return
            }
            accessMonitorHandler.postDelayed(this, ACCESS_CHECK_INTERVAL_MS)
        }
    }

    private fun startAccessMonitor(epoch: Long) {
        accessMonitorEpoch = epoch
        accessMonitorHandler.removeCallbacks(accessMonitor)
        accessMonitorHandler.postDelayed(accessMonitor, ACCESS_CHECK_INTERVAL_MS)
    }

    private fun stopAccessMonitor() {
        accessMonitorEpoch = null
        accessMonitorHandler.removeCallbacks(accessMonitor)
    }

    override fun onCreate() {
        super.onCreate()
        lifecycleCoordinator = ScannerV2CameraLifecycleCoordinator(
            resources = object : ScannerV2CameraLifecycleCoordinator.Resources {
                override fun clearAnalyzer() {
                    // Detach the service reference even if CameraX cleanup throws.
                    val currentAnalysis = analysis
                    analysis = null
                    currentAnalysis?.clearAnalyzer()
                }
                override fun unbindCamera() {
                    val currentProvider = provider
                    if (currentProvider != null) {
                        runCatching { currentProvider.unbindAll() }
                    }
                    provider = null
                    cameraBound = false
                }
                override fun closeRecognitionClients() {
                    synchronized(scannerCloseLock) {
                        val clients = detachRecognitionClients()
                        if (recognitionInFlight.get()) {
                            // Defer only these detached instances; a rapid restart may
                            // already have installed a different pair in the live fields.
                            pendingRecognitionClients.enqueue(clients)
                        } else {
                            closeRecognitionClientsNow(clients)
                        }
                    }
                    resetResultGates()
                }
                override fun shutdownAnalyzerExecutor() {
                    // Do not retain a terminated executor if shutdown reports an error.
                    val currentExecutor = analyzerExecutor
                    analyzerExecutor = null
                    currentExecutor?.shutdownNow()
                }
            },
            epochs = epochs,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopCameraSession()
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_START, null -> startCameraSession()
        }
        return START_NOT_STICKY
    }

    private fun startCameraSession() {
        if (sessionEpoch != null || stopping) return
        if (!Settings.canDrawOverlays(this) ||
            checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return
        }
        try {
            createNotificationChannel()
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (error: RuntimeException) {
            android.util.Log.e(TAG, "Unable to promote V2 camera service", error)
            stopSelf()
            return
        }

        val epoch = runCatching { lifecycleCoordinator.begin() }.getOrElse {
            android.util.Log.e(TAG, "Unable to begin V2 camera session", it)
            stopSelf()
            return
        }
        sessionEpoch = epoch
        startAccessMonitor(epoch)
        try {
            attachPreviewWindow()
            barcodeScanner = BarcodeScanning.getClient(
                BarcodeScannerOptions.Builder().setBarcodeFormats(
                    Barcode.FORMAT_QR_CODE, Barcode.FORMAT_CODE_128, Barcode.FORMAT_CODE_39,
                    Barcode.FORMAT_CODE_93, Barcode.FORMAT_CODABAR, Barcode.FORMAT_EAN_13,
                    Barcode.FORMAT_EAN_8, Barcode.FORMAT_ITF, Barcode.FORMAT_UPC_A,
                    Barcode.FORMAT_UPC_E, Barcode.FORMAT_PDF417, Barcode.FORMAT_AZTEC,
                    Barcode.FORMAT_DATA_MATRIX,
                ).build(),
            )
            val executor = Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "scanner-v2-analysis").apply { isDaemon = true }
            }
            analyzerExecutor = executor
            val analysisResolution = ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                .build()
            val analysisUseCase = ImageAnalysis.Builder()
                .setResolutionSelector(analysisResolution)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis = analysisUseCase
            analysisUseCase.setAnalyzer(executor) { image ->
                var ownsRecognitionSlot = false
                fun releaseRecognitionSlot() {
                    if (ownsRecognitionSlot) {
                        ownsRecognitionSlot = false
                        finishRecognitionTask()
                    }
                }
                try {
                    if (!epochs.isCurrent(epoch) || showingResult) return@setAnalyzer
                    if (image.image == null) return@setAnalyzer
                    if (checkSelfPermission(android.Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED ||
                        !Settings.canDrawOverlays(this@ScannerV2CameraForegroundService)
                    ) {
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            if (epochs.isCurrent(epoch)) failSession(epoch)
                        }
                        return@setAnalyzer
                    }
                    val frameMode = recognitionMode
                    // One atomic snapshot prevents mixing coordinates from different layout passes.
                    val geometry = previewGeometry ?: return@setAnalyzer
                    val roi = ScannerV2CameraRoiMapper.mapPreviewApertureToImage(
                        RectF(geometry.aperture), geometry.outputTransform, image,
                    )
                    if (roi == null) {
                        if (!roiTransformWarningLogged) {
                            roiTransformWarningLogged = true
                            android.util.Log.w(TAG, "V2 preview-to-image ROI transform is not ready or outside the camera crop")
                        }
                        resetResultGates()
                        return@setAnalyzer
                    }
                    latestRoi = roi
                    if (!tryAcquireRecognitionSlot(epoch)) return@setAnalyzer
                    ownsRecognitionSlot = true
                    val planes = image.planes
                    if (planes.size < 3) {
                        releaseRecognitionSlot()
                        return@setAnalyzer
                    }
                    val nv21 = ScannerV2YuvRoi.copyToNv21(
                        ScannerV2YuvRoi.plane(planes[0].buffer, planes[0].rowStride, planes[0].pixelStride),
                        ScannerV2YuvRoi.plane(planes[1].buffer, planes[1].rowStride, planes[1].pixelStride),
                        ScannerV2YuvRoi.plane(planes[2].buffer, planes[2].rowStride, planes[2].pixelStride),
                        image.width, image.height,
                        ScannerV2IntRect(roi.left, roi.top, roi.right, roi.bottom),
                    )
                    if (nv21 == null) {
                        releaseRecognitionSlot()
                        return@setAnalyzer
                    }
                    val input = InputImage.fromByteArray(
                        nv21.bytes, nv21.width, nv21.height,
                        image.imageInfo.rotationDegrees, InputImage.IMAGE_FORMAT_NV21,
                    )
                    if (!epochs.isCurrent(epoch) || stopping || recognitionMode != frameMode) {
                        releaseRecognitionSlot()
                        return@setAnalyzer
                    }
                    val gateGeneration = resultGateEpoch.snapshot()
                    when (frameMode) {
                        ScannerV2Mode.BARCODE -> {
                            // Submit the ML Kit task while holding the teardown lock.
                            // Otherwise stop could detach/close this client after it is read
                            // but before process(input) is submitted.
                            val task = synchronized(scannerCloseLock) {
                                if (!epochs.isCurrent(epoch) || stopping || recognitionMode != frameMode) {
                                    null
                                } else {
                                    barcodeScanner?.process(input)
                                }
                            }
                            if (task == null) {
                                releaseRecognitionSlot()
                                return@setAnalyzer
                            }
                            task.addOnSuccessListener(mainExecutor) { results ->
                                    if (!epochs.isCurrent(epoch) || stopping || recognitionMode != frameMode) {
                                        return@addOnSuccessListener
                                    }
                                    val value = results.firstNotNullOfOrNull { code ->
                                        (code.rawValue ?: code.displayValue)?.trim()?.takeIf { it.isNotEmpty() }
                                    }
                                    // Keep acceptance and presentation in the same epoch critical section.
                                    // A concurrent Continue/Mode/ROI reset must happen either before
                                    // this block (rejecting the callback) or after the card is shown.
                                    resultGateEpoch.runIfCurrent(gateGeneration) {
                                        val stable = barcodeResultGate.accept(
                                            value, android.os.SystemClock.elapsedRealtime(),
                                        )
                                        if (stable != null) {
                                            // Payloads can contain OTPs or Wi-Fi secrets; never log them.
                                            presentStableResult(ScannerV2ContentClassifier.classify(stable))
                                        }
                                    }
                                }
                                .addOnFailureListener(mainExecutor) { error ->
                                    if (epochs.isCurrent(epoch) && !stopping && recognitionMode == frameMode) {
                                        // A failed frame breaks the consecutive-hit confirmation sequence.
                                        resetResultGatesIfCurrent(gateGeneration)
                                        android.util.Log.w(TAG, "V2 ROI barcode recognition failed", error)
                                    }
                                }
                                .addOnCompleteListener(mainExecutor) { finishRecognitionTask() }
                        }
                        ScannerV2Mode.OCR -> {
                            // Stop invalidates the session before detaching recognizers.
                            // Check the epoch under the same lock used by teardown so a
                            // late analyzer frame cannot create an OCR client after cleanup.
                            // Client creation and task submission are one teardown-locked
                            // operation, so stop cannot close the recognizer in between.
                            val task = synchronized(scannerCloseLock) {
                                if (!epochs.isCurrent(epoch) || stopping || recognitionMode != frameMode) {
                                    null
                                } else {
                                    val recognizer = textRecognizer ?: TextRecognition.getClient(
                                        ChineseTextRecognizerOptions.Builder().build(),
                                    ).also { textRecognizer = it }
                                    recognizer.process(input)
                                }
                            }
                            if (task == null) {
                                releaseRecognitionSlot()
                                return@setAnalyzer
                            }
                            task.addOnSuccessListener(mainExecutor) { result ->
                                    if (!epochs.isCurrent(epoch) || stopping || recognitionMode != frameMode) {
                                        return@addOnSuccessListener
                                    }
                                    // Keep acceptance and presentation in the same epoch critical section.
                                    // A concurrent Continue/Mode/ROI reset must happen either before
                                    // this block (rejecting the callback) or after the card is shown.
                                    resultGateEpoch.runIfCurrent(gateGeneration) {
                                        val stable = ocrResultGate.accept(
                                            result.text, android.os.SystemClock.elapsedRealtime(),
                                        )
                                        if (stable != null) {
                                            // OCR text stays on-device; the result card exposes copy only on user action.
                                            presentStableResult(ScannerV2ContentClassifier.classify(stable))
                                        }
                                    }
                                }
                                .addOnFailureListener(mainExecutor) { error ->
                                    if (epochs.isCurrent(epoch) && !stopping && recognitionMode == frameMode) {
                                        // Do not confirm text across an OCR frame that failed to process.
                                        resetResultGatesIfCurrent(gateGeneration)
                                        android.util.Log.w(TAG, "V2 ROI OCR recognition failed", error)
                                    }
                                }
                                .addOnCompleteListener(mainExecutor) { finishRecognitionTask() }
                        }
                    }
                } catch (error: Exception) {
                    // Keep an unexpected frame-processing exception from escaping the
                    // single-thread analyzer executor. ImageProxy is still closed below.
                    releaseRecognitionSlot()
                    android.util.Log.w(TAG, "V2 ROI analysis frame rejected", error)
                } finally {
                    // ML Kit receives an owned NV21 copy of the ROI, never the ImageProxy itself.
                    image.close()
                }
            }
            val future = ProcessCameraProvider.getInstance(this)
            future.addListener({
                if (!epochs.isCurrent(epoch) || stopping) return@addListener
                try {
                    val cameraProvider = future.get()
                    provider = cameraProvider
                    val maxResolution = ResolutionSelector.Builder()
                        .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                        .build()
                    val preview = Preview.Builder()
                        .setResolutionSelector(maxResolution)
                        .build().also {
                        it.setSurfaceProvider(previewView?.surfaceProvider)
                    }
                    val view = previewView ?: error("PreviewView is unavailable")
                    previewStreamState = view.previewStreamState
                    previewStreamState?.observe(this@ScannerV2CameraForegroundService) {
                        if (epochs.isCurrent(epoch) && !stopping) publishPreviewGeometry()
                    }
                    val layoutListener = object : View.OnLayoutChangeListener {
                        override fun onLayoutChange(
                            v: View, left: Int, top: Int, right: Int, bottom: Int,
                            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
                        ) {
                            if (!epochs.isCurrent(epoch) || stopping) {
                                view.removeOnLayoutChangeListener(this)
                                if (previewBindLayoutListener === this) previewBindLayoutListener = null
                                return
                            }
                            previewGeometry = null
                            // PreviewView can report a null ViewPort during an early layout pass.
                            // Keep this listener attached so a later layout can retry the CameraX bind.
                            val viewport = view.viewPort ?: return
                            view.removeOnLayoutChangeListener(this)
                            if (previewBindLayoutListener === this) previewBindLayoutListener = null
                            try {
                                val group = UseCaseGroup.Builder()
                                    .setViewPort(viewport)
                                    .addUseCase(preview)
                                    .addUseCase(analysisUseCase)
                                    .build()
                                val boundCamera = cameraProvider.bindToLifecycle(
                                    this@ScannerV2CameraForegroundService,
                                    CameraSelector.DEFAULT_BACK_CAMERA, group,
                                )
                                cameraState = boundCamera.cameraInfo.cameraState
                                cameraState?.observe(this@ScannerV2CameraForegroundService) { state ->
                                    if (state.error != null && epochs.isCurrent(epoch) && !stopping) {
                                        android.util.Log.e(TAG, "V2 camera entered error state: " + state.error)
                                        failSession(epoch)
                                    }
                                }
                                if (lifecycleCoordinator.onCameraBound(epoch)) {
                                    cameraBound = true
                                    // Keep transforms in sync when the overlay is resized or the
                                    // display configuration changes after the initial bind.
                                    val transformListener = object : View.OnLayoutChangeListener {
                                        override fun onLayoutChange(
                                            v: View, left: Int, top: Int, right: Int, bottom: Int,
                                            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
                                        ) {
                                            if (!epochs.isCurrent(epoch) || stopping) return
                                            // Invalidate now; republish only after the layout pass completes.
                                            previewGeometry = null
                                            view.post {
                                                // A layout callback may already have queued this work
                                                // when stop/restart replaces the PreviewView. Publish only
                                                // for the same still-active camera activation and view.
                                                if (epochs.isCurrent(epoch) && !stopping && previewView === view) {
                                                    publishPreviewGeometry()
                                                }
                                            }
                                        }
                                    }
                                    previewTransformLayoutListener = transformListener
                                    view.addOnLayoutChangeListener(transformListener)
                                    view.post {
                                        if (epochs.isCurrent(epoch) && !stopping) {
                                            publishPreviewGeometry()
                                        }
                                    }
                                } else {
                                    // A failed/stale bind callback must never tear down a newer
                                    // activation. Only the still-current activation may stop itself.
                                    if (epochs.isCurrent(epoch)) failSession(epoch)
                                }
                            } catch (error: Exception) {
                                // CameraX can report camera contention/unavailability through
                                // checked exceptions as well as runtime binding failures. Both
                                // must tear down this activation instead of leaving a live overlay.
                                android.util.Log.e(TAG, "Unable to bind V2 CameraX use cases", error)
                                failSession(epoch)
                            }
                        }
                    }
                    previewBindLayoutListener = layoutListener
                    view.addOnLayoutChangeListener(layoutListener)
                    // The PreviewView may already have completed its first layout before
                    // the provider future resolves; explicitly retry on the next UI turn.
                    view.post {
                        if (view.width > 0 && view.height > 0) {
                            layoutListener.onLayoutChange(
                                view, view.left, view.top, view.right, view.bottom,
                                view.left, view.top, view.right, view.bottom,
                            )
                        }
                    }
                } catch (error: Exception) {
                    android.util.Log.e(TAG, "Unable to obtain V2 CameraX provider", error)
                    failSession(epoch)
                }
            }, mainExecutor)
        } catch (error: Exception) {
            android.util.Log.e(TAG, "Unable to initialize V2 camera preview", error)
            failSession(epoch)
        }
    }

    private fun currentDisplayBounds(): ScannerV2DisplayBounds {
        val context = previewWindowContext
        val wm = context?.getSystemService(WindowManager::class.java)
        return ScannerV2DisplayBounds.from(wm, currentDisplayMetrics())
    }

    /** Resolve fresh logical bounds from the active display instead of a cached WindowContext snapshot. */
    private fun currentDisplayMetrics(): android.util.DisplayMetrics {
        val displayManager = getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
        val display = displayManager?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        return display?.let { createDisplayContext(it).resources.displayMetrics } ?: resources.displayMetrics
    }

    /** Publish the aperture and CameraX transform as one coherent snapshot on the UI thread. */
    private fun publishPreviewGeometry() {
        val view = previewView
        val frame = frameView
        val transform = if (view?.previewStreamState?.value == PreviewView.StreamState.STREAMING) {
            view.outputTransform
        } else null
        val aperture = frame?.scanApertureRect()
        previewGeometry = if (transform != null && aperture != null) {
            PreviewGeometrySnapshot(RectF(aperture), transform)
        } else null
    }

    private fun attachPreviewWindow() {
        if (!Settings.canDrawOverlays(this)) error("Overlay permission is missing")
        val displayContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val display = getSystemService(android.hardware.display.DisplayManager::class.java)
                ?.getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: error("Default display is unavailable")
            createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else this
        val wm = displayContext.getSystemService(WindowManager::class.java)
            ?: error("WindowManager is unavailable")
        windowManager = wm
        previewWindowContext = displayContext
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        recognitionMode = prefs.getString(KEY_RECOGNITION_MODE, ScannerV2Mode.BARCODE.name)
            ?.let { runCatching { ScannerV2Mode.valueOf(it) }.getOrNull() } ?: ScannerV2Mode.BARCODE
        val density = displayContext.resources.displayMetrics.density
        val metrics = displayContext.resources.displayMetrics
        val safe = ScannerV2DisplayBounds.from(wm, metrics)
        val availableWidth = safe.width
        val availableHeight = safe.height
        // Split-screen and compact displays can be smaller than nominal minimums.
        val minFrameWidth = (220 * density).toInt().coerceAtMost(availableWidth).coerceAtLeast(1)
        val maxFrameWidth = (360 * density).toInt().coerceAtMost(availableWidth).coerceAtLeast(minFrameWidth)
        val minFrameHeight = (150 * density).toInt().coerceAtMost(availableHeight).coerceAtLeast(1)
        val maxFrameHeight = (280 * density).toInt().coerceAtMost(availableHeight).coerceAtLeast(minFrameHeight)
        val width = prefs.getInt(KEY_FRAME_W, (300 * density).toInt()).coerceIn(minFrameWidth, maxFrameWidth)
        val height = prefs.getInt(KEY_FRAME_H, (210 * density).toInt()).coerceIn(minFrameHeight, maxFrameHeight)
        val x = safe.clampX(prefs.getInt(KEY_FRAME_X, safe.left + (safe.width - width) / 2), width)
        val y = safe.clampY(prefs.getInt(KEY_FRAME_Y, safe.top + (safe.height - height) / 2), height)
        val root = FrameLayout(displayContext)
        val cameraPreview = PreviewView(displayContext).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            contentDescription = "青简新版扫码相机实时预览"
        }
        previewView = cameraPreview
        root.addView(cameraPreview, FrameLayout.LayoutParams(-1, -1))
        lateinit var frame: ScannerV2FrameView
        frame = ScannerV2FrameView(
            displayContext,
            onMove = { dx, dy ->
                val layout = previewWindow?.layoutParams as? WindowManager.LayoutParams ?: return@ScannerV2FrameView
                val currentSafe = currentDisplayBounds()
                layout.x = currentSafe.clampX(layout.x + dx, layout.width)
                layout.y = currentSafe.clampY(layout.y + dy, layout.height)
                runCatching { wm.updateViewLayout(previewWindow, layout) }
            },
            onResize = { scale ->
                val layout = previewWindow?.layoutParams as? WindowManager.LayoutParams ?: return@ScannerV2FrameView
                val centerX = layout.x + layout.width / 2
                val centerY = layout.y + layout.height / 2
                val currentMetrics = currentDisplayMetrics()
                val currentSafe = currentDisplayBounds()
                val currentWidth = currentSafe.width
                val currentHeight = currentSafe.height
                val currentMinWidth = (220 * currentMetrics.density).toInt().coerceAtMost(currentWidth).coerceAtLeast(1)
                val currentMaxWidth = (360 * currentMetrics.density).toInt().coerceAtMost(currentWidth).coerceAtLeast(currentMinWidth)
                val currentMinHeight = (150 * currentMetrics.density).toInt().coerceAtMost(currentHeight).coerceAtLeast(1)
                val currentMaxHeight = (280 * currentMetrics.density).toInt().coerceAtMost(currentHeight).coerceAtLeast(currentMinHeight)
                layout.width = (layout.width * scale).toInt().coerceIn(currentMinWidth, currentMaxWidth)
                layout.height = (layout.height * scale).toInt().coerceIn(currentMinHeight, currentMaxHeight)
                layout.x = currentSafe.clampX(centerX - layout.width / 2, layout.width)
                layout.y = currentSafe.clampY(centerY - layout.height / 2, layout.height)
                runCatching { wm.updateViewLayout(previewWindow, layout) }
            },
            initialSquare = prefs.getBoolean(KEY_FRAME_SQUARE, false),
            onShapeChanged = { square ->
                prefs.edit().putBoolean(KEY_FRAME_SQUARE, square).apply()
                previewGeometry = null
                frame.post { publishPreviewGeometry() }
            },
            onInteractionFinished = {
                val layout = previewWindow?.layoutParams as? WindowManager.LayoutParams
                if (layout != null) prefs.edit()
                    .putInt(KEY_FRAME_X, layout.x).putInt(KEY_FRAME_Y, layout.y)
                    .putInt(KEY_FRAME_W, layout.width).putInt(KEY_FRAME_H, layout.height).apply()
            },
            previewOverlay = true,
        )
        frameView = frame
        root.addView(frame, FrameLayout.LayoutParams(-1, -1))
        attachRecognitionModeToolbar(root, displayContext)
        frame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            previewGeometry = null
            frame.post { publishPreviewGeometry() }
        }
        previewGeometry = null
        val params = WindowManager.LayoutParams(
            width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
        }
        previewWindow = root
        wm.addView(root, params)
        frame.animateEntrance()
    }


    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (previewWindowContext == null) return
        val wm = windowManager ?: return
        val root = previewWindow ?: return
        val layout = root.layoutParams as? WindowManager.LayoutParams ?: return
        val metrics = currentDisplayMetrics()
        val safe = currentDisplayBounds()
        val availableWidth = safe.width
        val availableHeight = safe.height
        val density = metrics.density
        val minWidth = (220 * density).toInt().coerceAtMost(availableWidth).coerceAtLeast(1)
        val maxWidth = (360 * density).toInt().coerceAtMost(availableWidth).coerceAtLeast(minWidth)
        val minHeight = (150 * density).toInt().coerceAtMost(availableHeight).coerceAtLeast(1)
        val maxHeight = (280 * density).toInt().coerceAtMost(availableHeight).coerceAtLeast(minHeight)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val centerX = layout.x + layout.width / 2
        val centerY = layout.y + layout.height / 2
        layout.width = prefs.getInt(KEY_FRAME_W, layout.width).coerceIn(minWidth, maxWidth)
        layout.height = prefs.getInt(KEY_FRAME_H, layout.height).coerceIn(minHeight, maxHeight)
        layout.x = safe.clampX(centerX - layout.width / 2, layout.width)
        layout.y = safe.clampY(centerY - layout.height / 2, layout.height)
        runCatching { wm.updateViewLayout(root, layout) }
            .onFailure { android.util.Log.w(TAG, "Unable to adapt camera preview window after configuration change", it) }
        previewGeometry = null
        latestRoi = null
        roiTransformWarningLogged = false
        // Invalidate in-flight ML Kit callbacks captured against the previous geometry.
        resetResultGates()
        previewView?.requestLayout()
        // Re-measure the existing result card against the new preview-window height.
        root.requestLayout()
        resultCard?.requestLayout()
        frameView?.let { frame ->
            frame.requestLayout()
            frame.invalidate()
            frame.post {
                if (!stopping && frame === frameView) publishPreviewGeometry()
            }
        }
        prefs.edit()
            .putInt(KEY_FRAME_X, layout.x).putInt(KEY_FRAME_Y, layout.y)
            .putInt(KEY_FRAME_W, layout.width).putInt(KEY_FRAME_H, layout.height)
            .apply()
    }

    private fun attachRecognitionModeToolbar(root: FrameLayout, context: Context) {
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(4), dp(5), dp(4))
            background = GradientDrawable().apply {
                setColor(0xE6222630.toInt())
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), 0x665F8FE8)
            }
            elevation = dp(8).toFloat()
            contentDescription = "识别模式切换"
        }
        fun createModeButton(label: String, mode: ScannerV2Mode): Button {
            return Button(context).apply {
                text = label
                isAllCaps = false
                textSize = 13f
                minHeight = dp(40)
                minimumHeight = dp(40)
                minWidth = dp(76)
                minimumWidth = dp(76)
                setPadding(dp(10), 0, dp(10), 0)
                setOnClickListener { setRecognitionMode(mode) }
            }
        }
        barcodeModeButton = createModeButton("二维码 / 条码", ScannerV2Mode.BARCODE)
        ocrModeButton = createModeButton("文字 OCR", ScannerV2Mode.OCR)
        toolbar.addView(barcodeModeButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(42),
        ))
        toolbar.addView(ocrModeButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, dp(42),
        ).apply { marginStart = dp(4) })
        root.addView(toolbar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply { topMargin = dp(8) })
        updateRecognitionModeToolbar()
    }

    private fun setRecognitionMode(mode: ScannerV2Mode) {
        if (recognitionMode == mode) return
        recognitionMode = mode
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_RECOGNITION_MODE, mode.name)
            .apply()
        resetResultGates()
        clearResultCard(resetGates = false)
        updateRecognitionModeToolbar()
    }

    private fun updateRecognitionModeToolbar() {
        fun style(button: Button?, selected: Boolean) {
            button ?: return
            val density = button.resources.displayMetrics.density
            button.background = GradientDrawable().apply {
                setColor(if (selected) 0xFF456FC2.toInt() else 0xFF343B49.toInt())
                cornerRadius = 18f * density
            }
            button.setTextColor(Color.WHITE)
            button.isSelected = selected
            button.alpha = if (selected) 1f else 0.78f
        }
        style(barcodeModeButton, recognitionMode == ScannerV2Mode.BARCODE)
        style(ocrModeButton, recognitionMode == ScannerV2Mode.OCR)
    }

    private fun resetResultGates() {
        resultGateEpoch.invalidate {
            barcodeResultGate.reset()
            ocrResultGate.reset()
        }
    }

    private fun resetResultGatesIfCurrent(expectedGeneration: Long) {
        resultGateEpoch.invalidateIfCurrent(expectedGeneration) {
            barcodeResultGate.reset()
            ocrResultGate.reset()
        }
    }

    /**
     * Serialize slot acquisition with completion and teardown. In particular,
     * an old task's completion must not clear the occupied flag of a task that
     * a newly-started session has just acquired.
     */
    private fun tryAcquireRecognitionSlot(epoch: Long): Boolean =
        synchronized(scannerCloseLock) {
            epochs.isCurrent(epoch) && !stopping &&
                recognitionInFlight.compareAndSet(false, true)
        }

    private fun finishRecognitionTask() {
        synchronized(scannerCloseLock) {
            recognitionInFlight.set(false)
            // Close only the clients detached by the session that requested
            // teardown. Never read the live fields here: they may belong to a
            // newer session after a stop/restart race.
            pendingRecognitionClients.drain().forEach(::closeRecognitionClientsNow)
        }
    }

    private fun detachRecognitionClients(): RecognitionClients {
        val clients = RecognitionClients(barcodeScanner, textRecognizer)
        barcodeScanner = null
        textRecognizer = null
        return clients
    }

    private fun closeRecognitionClientsNow(clients: RecognitionClients) {
        // Close independently. A failure in one ML Kit client must never prevent
        // releasing the other client from the same activation.
        runCatching { clients.barcode?.close() }
            .onFailure { android.util.Log.w(TAG, "Unable to close V2 barcode recognizer", it) }
        runCatching { clients.text?.close() }
            .onFailure { android.util.Log.w(TAG, "Unable to close V2 text recognizer", it) }
    }

    /**
     * A stable payload is considered presented only after its card is attached.
     * If the overlay root disappeared during teardown/layout changes, clear the
     * emitted gate so the same still-visible content can be recognized again.
     * Called from inside resultGateEpoch.runIfCurrent().
     */
    /**
     * Clear service state before touching Window/View hierarchy. removeView can fail
     * during window teardown; that must not leave scanning permanently paused or
     * let a stale card reference be reused by a later result.
     */
    private fun clearResultCard(resetGates: Boolean) {
        val card = resultCard
        val announcement = resultAnnouncement
        resultCard = null
        resultAnnouncement = null
        showingResult = false
        // View.post() callbacks are not guaranteed to disappear when a child is removed.
        // Cancel the queued announcement explicitly before detaching the card.
        runCatching { if (card != null && announcement != null) card.removeCallbacks(announcement) }
            .onFailure { android.util.Log.w(TAG, "Unable to cancel V2 result announcement", it) }
        val root = previewWindow as? FrameLayout
        runCatching {
            if (card != null && card.parent === root) root?.removeView(card)
        }.onFailure { android.util.Log.w(TAG, "Unable to detach V2 result card", it) }
        if (resetGates) resetResultGates()
    }

    private fun presentStableResult(content: ScannerV2ClassifiedContent) {
        if (showingResult) return
        val shown = runCatching { showResultCard(content) }
            .onFailure { android.util.Log.w(TAG, "Unable to attach V2 scan result card", it) }
            .getOrDefault(false)
        if (shown) {
            showingResult = true
        } else {
            resetResultGates()
        }
    }

    private fun showResultCard(content: ScannerV2ClassifiedContent): Boolean {
        val root = previewWindow as? FrameLayout ?: return false
        // Detach any previous card through the same failure-isolated path.
        clearResultCard(resetGates = false)
        val density = root.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val card = LinearLayout(root.context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                setColor(0xF2222630.toInt())
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0x665F8FE8)
            }
            elevation = dp(12).toFloat()
            contentDescription = "扫码识别结果"
            isFocusable = true
        }
        val title = TextView(root.context).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val body = TextView(root.context).apply {
            textSize = 14f
            setTextColor(0xFFE4E8F0.toInt())
            setPadding(0, dp(6), 0, dp(10))
            setTextIsSelectable(true)
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        }
        // Keep long OCR captures readable without allowing the card to cover the whole preview.
        // Short captures should keep a compact card; long OCR text grows only to the
        // configured cap and then scrolls inside the result card.
        val bodyScroll = object : ScrollView(root.context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val bodyMaxHeight = ScannerV2ResultCardSizing.bodyMaxHeightPx(
                    containerHeightPx = root.height,
                    density = density,
                    maxBodyHeightDp = MAX_RESULT_BODY_HEIGHT_DP,
                    reservedChromeDp = ScannerV2ResultCardSizing.reservedChromeDp(
                        density = density,
                        scaledDensity = root.resources.displayMetrics.scaledDensity,
                    ),
                )
                val cappedHeightSpec = View.MeasureSpec.makeMeasureSpec(
                    bodyMaxHeight,
                    View.MeasureSpec.AT_MOST,
                )
                super.onMeasure(widthMeasureSpec, cappedHeightSpec)
            }
        }.apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            addView(body, android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        val actions = LinearLayout(root.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val actionsScroll = HorizontalScrollView(root.context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
            addView(actions, android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            ))
        }
        fun addAction(label: String, action: () -> Unit) {
            val button = Button(root.context).apply {
                text = label
                isAllCaps = false
                textSize = 13f
                minHeight = dp(42)
                minimumHeight = dp(42)
                setPadding(dp(10), dp(6), dp(10), dp(6))
                setOnClickListener { action() }
            }
            actions.addView(button, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginStart = dp(6) })
        }
        fun copy(label: String, value: String) {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
            Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
        }

        when (content) {
            is ScannerV2ClassifiedContent.Wifi -> {
                title.text = "Wi-Fi 网络"
                body.text = "名称：${content.credentials.ssid}\n安全性：${content.credentials.security}\n密码：已隐藏"
                if (content.credentials.password.isNotEmpty()) {
                    addAction("复制密码") { copy("Wi-Fi 密码", content.credentials.password) }
                }
                addAction("复制名称") { copy("Wi-Fi 名称", content.credentials.ssid) }
            }
            is ScannerV2ClassifiedContent.Url -> {
                title.text = "网址"
                body.text = content.value
                addAction("打开") {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(content.value))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure {
                        Toast.makeText(this, "无法打开此网址", Toast.LENGTH_SHORT).show()
                    }
                }
                addAction("复制") { copy("网址", content.value) }
            }
            is ScannerV2ClassifiedContent.VerificationCode -> {
                title.text = "短信验证码"
                body.text = content.value
                addAction("复制验证码") { copy("验证码", content.value) }
            }
            is ScannerV2ClassifiedContent.Phone -> {
                title.text = "电话号码"
                body.text = content.value
                addAction("拨号") {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(content.value)}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure {
                        Toast.makeText(this, "无法打开拨号界面", Toast.LENGTH_SHORT).show()
                    }
                }
                addAction("复制") { copy("电话号码", content.value) }
            }
            is ScannerV2ClassifiedContent.MultiplePhones -> {
                title.text = "发现多个电话号码"
                body.text = content.values.joinToString("\n")
                addAction("复制全部") { copy("电话号码", content.values.joinToString("\n")) }
            }
            is ScannerV2ClassifiedContent.Text -> {
                title.text = "识别文本"
                body.text = content.value
                addAction("复制文本") { copy("扫码文本", content.value) }
            }
        }
        val continueButton = Button(root.context).apply {
            text = "继续扫描"
            isAllCaps = false
            textSize = 13f
            minHeight = dp(42)
            minimumHeight = dp(42)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                clearResultCard(resetGates = true)
            }
        }
        actions.addView(continueButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(6) })
        card.addView(title)
        card.addView(bodyScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
        card.addView(actionsScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            ScannerV2ResultCardSizing.actionRowHeightPx(
                density = density,
                scaledDensity = root.resources.displayMetrics.scaledDensity,
            ),
        ))
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        ).apply {
            leftMargin = dp(10)
            rightMargin = dp(10)
            bottomMargin = dp(10)
        }
        try {
            root.addView(card, params)
        } catch (error: Exception) {
            // A failed attach can occur while WindowManager is tearing down the
            // parent. Roll back a partially attached child before allowing the
            // stable-result gate to retry this payload.
            runCatching {
                if (card.parent === root) root.removeView(card)
            }.onFailure {
                android.util.Log.w(TAG, "Unable to roll back partially attached V2 result card", it)
            }
            throw error
        }
        resultCard = card
        // Announce only after the overlay child is attached; do not speak the
        // decoded payload, which may contain a password or verification code.
        lateinit var announcement: Runnable
        announcement = Runnable {
            try {
                if (resultCard === card && card.isAttachedToWindow) {
                    card.announceForAccessibility("识别完成，结果已显示")
                }
            } finally {
                if (resultAnnouncement === announcement) resultAnnouncement = null
            }
        }
        resultAnnouncement = announcement
        if (!card.post(announcement)) resultAnnouncement = null
        return true
    }

    private fun failSession(epoch: Long) {
        if (!epochs.isCurrent(epoch)) return
        stopCameraSession()
        stopSelf()
    }

    private fun stopCameraSession() {
        if (stopping) return
        stopping = true
        try {
            runCatching { stopAccessMonitor() }
                .onFailure { android.util.Log.w(TAG, "Unable to stop V2 access monitor", it) }

            // Detach observer references before unregistering. Each teardown step
            // is isolated so one platform callback failure cannot strand the
            // remaining camera, overlay, or foreground-service resources.
            val streamState = previewStreamState
            previewStreamState = null
            runCatching { streamState?.removeObservers(this) }
                .onFailure { android.util.Log.w(TAG, "Unable to remove V2 preview observers", it) }
            val activeCameraState = cameraState
            cameraState = null
            runCatching { activeCameraState?.removeObservers(this) }
                .onFailure { android.util.Log.w(TAG, "Unable to remove V2 camera observers", it) }

            // Remove the result child and cancel its posted TalkBack announcement
            // while the preview root is still available for a targeted detach.
            clearResultCard(resetGates = false)
            previewGeometry = null
            latestRoi = null
            roiTransformWarningLogged = false
            runCatching { lifecycleCoordinator.stop() }
                .onFailure { android.util.Log.w(TAG, "V2 camera cleanup reported an error", it) }
            sessionEpoch = null

            val attachedWindow = previewWindow
            previewWindow = null
            val activeWindowManager = windowManager
            windowManager = null
            previewWindowContext = null
            runCatching {
                if (attachedWindow?.isAttachedToWindow == true) {
                    activeWindowManager?.removeView(attachedWindow)
                }
            }.onFailure { android.util.Log.w(TAG, "Unable to remove V2 camera overlay window", it) }

            val cameraPreview = previewView
            previewView = null
            val bindListener = previewBindLayoutListener
            previewBindLayoutListener = null
            val transformListener = previewTransformLayoutListener
            previewTransformLayoutListener = null
            if (cameraPreview != null) {
                runCatching { bindListener?.let(cameraPreview::removeOnLayoutChangeListener) }
                    .onFailure { android.util.Log.w(TAG, "Unable to remove V2 preview bind listener", it) }
                runCatching { transformListener?.let(cameraPreview::removeOnLayoutChangeListener) }
                    .onFailure { android.util.Log.w(TAG, "Unable to remove V2 preview transform listener", it) }
            }

            frameView = null
            resultCard = null
            resultAnnouncement = null
            barcodeModeButton = null
            ocrModeButton = null
            // Drop the display-specific context after detaching the window manager reference.
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                .onFailure { android.util.Log.w(TAG, "Unable to remove V2 camera foreground notification", it) }
        } finally {
            // Never leave this Service instance permanently marked as stopping:
            // Android may deliver a later ACTION_START before onDestroy completes.
            stopping = false
        }
    }

    override fun onDestroy() {
        stopCameraSession()
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val stopIntent = PendingIntent.getService(
            this, REQUEST_STOP,
            Intent(this, ScannerV2CameraForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("青简 · 新版扫码")
            .setContentText("正在识别取景框内的二维码、条码或文字")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "停止扫描", stopIntent).build())
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "新版扫码相机", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    companion object {
        const val ACTION_START = "app.qingjian.inputmethod.scan.v2.CAMERA_START"
        const val ACTION_STOP = "app.qingjian.inputmethod.scan.v2.CAMERA_STOP"
        private const val TAG = "QingjianScannerV2Cam"
        private const val CHANNEL_ID = "scanner_v2_camera"
        private const val NOTIFICATION_ID = 2420
        private const val ACCESS_CHECK_INTERVAL_MS = 1_000L
        private const val REQUEST_STOP = 2421
        private const val PREFS = "scanner_v2_overlay"
        private const val KEY_FRAME_X = "frame_x"
        private const val KEY_FRAME_Y = "frame_y"
        private const val KEY_FRAME_W = "frame_width"
        private const val KEY_FRAME_H = "frame_height"
        private const val KEY_FRAME_SQUARE = "frame_square"
        private const val KEY_RECOGNITION_MODE = "recognition_mode"
        private const val MAX_RESULT_BODY_HEIGHT_DP = 168
    }
}
