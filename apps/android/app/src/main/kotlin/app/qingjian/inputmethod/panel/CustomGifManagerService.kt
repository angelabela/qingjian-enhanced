package app.qingjian.inputmethod.panel

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

/**
 * 自定义 GIF 管理入口。
 *
 * 这里只保留 GIF 导入入口；视频预览、裁剪、播放和编码全部交给 GifModule，
 * 不再在本 Service 中创建 VideoView、MediaPlayer 或第二套视频浮窗。
 */
class CustomGifManagerService : Service() {
    private lateinit var windowManager: WindowManager
    private var menuView: LinearLayout? = null
    private var menuParams: WindowManager.LayoutParams? = null
    private var gifModule: GifModule? = null
    private var targetPackage: String? = null
    private var receiverRegistered = false

    private val pickerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val uri = intent?.getParcelableExtra(EXTRA_PICKER_URI) as? Uri ?: return
            if (intent.getStringExtra(EXTRA_PICKER_KIND) == PICKER_GIF) importSelectedGif(uri)
        }
    }

    override fun onCreate() {
        super.onCreate()
        android.util.Log.i("QJ_CUSTOM_GIF", "manager service onCreate instance=${System.identityHashCode(this)}")
        startManagerForeground()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val filter = IntentFilter(ACTION_PICKER_RESULT)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(pickerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(pickerReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        android.util.Log.i("QJ_CUSTOM_GIF", "manager service onStartCommand startId=$startId flags=$flags intentNull=${intent == null} moduleActive=${gifModule != null}")
        targetPackage = intent?.getStringExtra(EXTRA_TARGET_PACKAGE)
            ?: targetPackage
            ?: getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString(PREF_TARGET_PACKAGE, null)
        targetPackage?.let {
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putString(PREF_TARGET_PACKAGE, it).apply()
        }
        if (!Settings.canDrawOverlays(this)) {
            startActivity(
                Intent(this, CustomGifPermissionActivity::class.java)
                    .putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            stopSelf()
            return START_NOT_STICKY
        }
        showManagerWindow()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startManagerForeground() {
        val channelId = "custom_emoji_manager"
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(channelId, "自定义表情浮窗", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "在输入法使用期间保持自定义表情制作入口运行"
                    setShowBadge(false)
                },
            )
        }
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setSmallIcon(app.qingjian.inputmethod.R.mipmap.ic_launcher)
            .setContentTitle("自定义表情")
            .setContentText("自定义 GIF 管理入口正在运行")
            .setCategory(Notification.CATEGORY_SERVICE)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    private fun showManagerWindow() {
        if (menuView?.isAttachedToWindow == true) return
        menuView?.let { old ->
            runCatching { if (old.isAttachedToWindow) windowManager.removeViewImmediate(old) }
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(12))
            background = GradientDrawable().apply {
                setColor(0xF01B1D24.toInt())
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0x665F6878)
            }
        }
        val titleBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "自定义表情"
            textSize = 15f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(6), 0, 0, 0)
        }
        titleBar.addView(title, LinearLayout.LayoutParams(0, dp(40), 1f))
        val close = TextView(this).apply {
            text = "×"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setOnClickListener { stopSelf() }
        }
        titleBar.addView(close, LinearLayout.LayoutParams(dp(40), dp(40)))
        panel.addView(titleBar, LinearLayout.LayoutParams(-1, dp(40)))

        val importButton = actionButton("导入 GIF 图片") { chooseGif() }
        panel.addView(importButton, LinearLayout.LayoutParams(-1, dp(42)).apply {
            topMargin = dp(8)
        })
        val videoButton = actionButton("制作 GIF（选择视频）") { openVideoMaker() }
        panel.addView(videoButton, LinearLayout.LayoutParams(-1, dp(42)).apply {
            topMargin = dp(8)
        })

        val params = WindowManager.LayoutParams(
            minOf(resources.displayMetrics.widthPixels - dp(24), dp(300)),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(90)
        }
        menuView = panel
        menuParams = params
        runCatching { windowManager.addView(panel, params) }
            .onFailure {
                menuView = null
                menuParams = null
                toast("无法显示自定义表情窗口，请检查悬浮窗权限")
                stopSelf()
            }

        var downX = 0f
        var downY = 0f
        var originX = 0
        var originY = 0
        titleBar.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    originX = menuParams?.x ?: 0
                    originY = menuParams?.y ?: 0
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val p = menuParams ?: return@setOnTouchListener true
                    val metrics = resources.displayMetrics
                    p.x = (originX + event.rawX - downX).toInt()
                        .coerceIn(0, (metrics.widthPixels - p.width).coerceAtLeast(0))
                    p.y = (originY + event.rawY - downY).toInt()
                        .coerceIn(0, (metrics.heightPixels - panel.height).coerceAtLeast(0))
                    runCatching { windowManager.updateViewLayout(panel, p) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
    }

    private fun actionButton(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(0xCC343B46.toInt())
            cornerRadius = dp(10).toFloat()
        }
        setOnClickListener {
            android.util.Log.i("QJ_CUSTOM_GIF", "manager menu button clicked label=$label service=${System.identityHashCode(this@CustomGifManagerService)}")
            action()
        }
    }

    private fun chooseGif() {
        startActivity(
            Intent(this, CustomGifPickerActivity::class.java)
                .putExtra(EXTRA_PICKER_KIND, PICKER_GIF)
                .putExtra(CustomGifPickerActivity.EXTRA_MIME, "image/gif")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    private fun openVideoMaker() {
        android.util.Log.i("QJ_CUSTOM_GIF", "openVideoMaker clicked service=${System.identityHashCode(this)} menuAttached=${menuView?.isAttachedToWindow} moduleActive=${gifModule != null}")
        val anchor = menuView ?: return
        if (!anchor.isAttachedToWindow) {
            android.util.Log.e("QJ_CUSTOM_GIF", "openVideoMaker aborted: manager anchor detached")
            toast("窗口尚未就绪，请稍后重试")
            return
        }
        if (gifModule != null) {
            android.util.Log.w("QJ_CUSTOM_GIF", "openVideoMaker ignored: existing module active=${gifModule != null}")
            return
        }
        anchor.visibility = View.INVISIBLE
        lateinit var module: GifModule
        android.util.Log.i("QJ_CUSTOM_GIF", "creating GifModule anchor=${anchor.javaClass.simpleName} attached=${anchor.isAttachedToWindow}")
        module = GifModule(this, anchor, { dpFloat(it) }) {
            if (gifModule === module) gifModule = null
            if (anchor.isAttachedToWindow) anchor.visibility = View.VISIBLE
        }
        gifModule = module
        if (!module.show()) {
            android.util.Log.e("QJ_CUSTOM_GIF", "GifModule.show returned false")
            gifModule = null
            anchor.visibility = View.VISIBLE
            toast("视频制作窗口打开失败，请重试")
            return
        }
        android.util.Log.i("QJ_CUSTOM_GIF", "GIF module shown; launching video picker")
        android.util.Log.i("QJ_CUSTOM_GIF", "calling module.openPicker immediately after show")
        module.openPicker()
    }

    private fun importSelectedGif(uri: Uri) {
        thread(name = "qingjian-gif-import") {
            val file = runCatching { CustomGifStore.importGif(this, uri) }.getOrNull()
            if (file != null) GifLibrary.notifyChanged(this)
            android.os.Handler(mainLooper).post {
                toast(if (file != null) "GIF 已导入表情库" else "导入失败：无法读取有效 GIF")
            }
        }
    }

    override fun onDestroy() {
        android.util.Log.e("QJ_CUSTOM_GIF", "manager service onDestroy moduleActive=${gifModule != null} menuAttached=${menuView?.isAttachedToWindow}")
        gifModule?.close()
        gifModule = null
        menuView?.let { view ->
            runCatching { if (view.isAttachedToWindow) windowManager.removeViewImmediate(view) }
        }
        menuView = null
        menuParams = null
        if (receiverRegistered) {
            runCatching { unregisterReceiver(pickerReceiver) }
            receiverRegistered = false
        }
        super.onDestroy()
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun dpFloat(value: Float) = value * resources.displayMetrics.density

    companion object {
        const val EXTRA_TARGET_PACKAGE = "custom_gif_target_package"
        const val ACTION_PICKER_RESULT = "app.qingjian.inputmethod.action.CUSTOM_EMOJI_PICKER_RESULT"
        const val EXTRA_PICKER_KIND = "custom_emoji_picker_kind"
        const val EXTRA_PICKER_URI = "custom_emoji_picker_uri"
        const val PICKER_GIF = "gif"
        const val PICKER_VIDEO = "video"
        const val ACTION_CUSTOM_EMOJI_CHANGED = "app.qingjian.inputmethod.action.CUSTOM_EMOJI_CHANGED"
        private const val PREFS_NAME = "custom_emoji_manager"
        private const val PREF_TARGET_PACKAGE = "target_package"
        private const val FOREGROUND_NOTIFICATION_ID = 7318
    }
}
