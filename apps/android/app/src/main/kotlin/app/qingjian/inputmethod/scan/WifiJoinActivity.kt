package app.qingjian.inputmethod.scan

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * Android 10+ 不允许普通应用静默切换 Wi-Fi。
 * 使用 WifiNetworkSpecifier 发起系统确认式连接请求：用户在系统弹窗确认后，
 * 系统负责连接；只有收到 onAvailable 才报告连接成功。
 */
class WifiJoinActivity : Activity() {
    private var ssid = ""
    private var password = ""
    private var security = "WPA"
    private var hidden = false
    private var permissionRequestPending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ssid = intent.getStringExtra(EXTRA_SSID).orEmpty()
        password = intent.getStringExtra(EXTRA_PASSWORD).orEmpty()
        security = intent.getStringExtra(EXTRA_SECURITY).orEmpty().ifBlank { "WPA" }
        hidden = intent.getBooleanExtra(EXTRA_HIDDEN, false)
        if (ssid.isBlank()) {
            Toast.makeText(this, "Wi-Fi 信息不完整", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        ensurePermissionThenConnect()
    }

    private fun ensurePermissionThenConnect() {
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.NEARBY_WIFI_DEVICES
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            permissionRequestPending = true
            requestPermissions(arrayOf(permission), REQUEST_WIFI_PERMISSION)
            return
        }
        connectWithSystemConfirmation()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_WIFI_PERMISSION || !permissionRequestPending) return
        permissionRequestPending = false
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            connectWithSystemConfirmation()
        } else {
            Toast.makeText(this, "需要附近 Wi-Fi 权限才能提交系统连接请求", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun connectWithSystemConfirmation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, "当前 Android 版本不支持此连接方式，请在系统 Wi-Fi 页面手动连接", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val type = security.trim().uppercase().replace(" ", "")
        val supported = type in setOf(
            "NOPASS", "OPEN", "NONE", "OWE",
            "WPA", "WPA2", "WPA-PSK", "WPA2-PSK", "WPA/WPA2", "WPA2/WPA3",
            "WPA3", "SAE", "WPA3-SAE",
        )
        if (!supported || type == "WEP" || type == "EAP") {
            Toast.makeText(this, "暂不支持 $security 网络，请在系统 Wi-Fi 页面手动连接", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val openNetwork = type in setOf("NOPASS", "OPEN", "NONE")
        if (!openNetwork && type != "OWE" && password.length !in 8..63) {
            Toast.makeText(this, "WPA 密码需要 8–63 个字符", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val specifier = runCatching {
            WifiNetworkSpecifier.Builder()
                .setSsid(ssid)
                .setIsHiddenSsid(hidden)
                .apply {
                    when {
                        openNetwork -> Unit
                        type == "OWE" -> setIsEnhancedOpen(true)
                        type in setOf("WPA3", "SAE", "WPA3-SAE") -> setWpa3Passphrase(password)
                        else -> setWpa2Passphrase(password)
                    }
                }
                .build()
        }.getOrElse {
            Toast.makeText(this, "Wi-Fi 参数无效：${it.message ?: "请检查密码"}", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val manager = getSystemService(ConnectivityManager::class.java)
        if (manager == null) {
            Toast.makeText(this, "无法访问系统网络服务", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        runCatching {
            releasePreviousRequest()
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    runOnUiThread {
                        Toast.makeText(this@WifiJoinActivity, "已连接到 Wi-Fi「$ssid」", Toast.LENGTH_LONG).show()
                        finish()
                    }
                }

                override fun onUnavailable() {
                    runOnUiThread {
                        Toast.makeText(this@WifiJoinActivity, "系统未能连接 Wi-Fi「$ssid」，请检查密码或距离", Toast.LENGTH_LONG).show()
                        releasePreviousRequest()
                        finish()
                    }
                }

                override fun onLost(network: Network) {
                    runOnUiThread {
                        Toast.makeText(this@WifiJoinActivity, "Wi-Fi「$ssid」连接已断开", Toast.LENGTH_SHORT).show()
                        releasePreviousRequest()
                    }
                }
            }
            activeManager = manager
            activeCallback = callback
            manager.requestNetwork(request, callback, REQUEST_TIMEOUT_MS)
            Toast.makeText(this, "请在 Android 系统弹窗中确认连接「$ssid」", Toast.LENGTH_LONG).show()
        }.onFailure {
            releasePreviousRequest()
            Toast.makeText(this, "无法提交系统 Wi-Fi 连接请求：${it.message ?: "系统限制"}", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun releasePreviousRequest() {
        val callback = activeCallback
        val manager = activeManager
        if (callback != null && manager != null) runCatching { manager.unregisterNetworkCallback(callback) }
        activeCallback = null
        activeManager = null
    }

    override fun onDestroy() {
        // 系统批准后的连接请求由进程级引用持有，Activity 关闭后继续维持请求。
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SSID = "wifi_ssid"
        const val EXTRA_PASSWORD = "wifi_password"
        const val EXTRA_SECURITY = "wifi_security"
        const val EXTRA_HIDDEN = "wifi_hidden"
        private const val REQUEST_WIFI_PERMISSION = 8042
        private const val REQUEST_TIMEOUT_MS = 60_000

        @Volatile private var activeManager: ConnectivityManager? = null
        @Volatile private var activeCallback: ConnectivityManager.NetworkCallback? = null
    }
}
