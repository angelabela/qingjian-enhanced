package app.qingjian.inputmethod.scan

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * 将 Wi-Fi 凭据提交给 Android 的自动连接候选池。
 * 普通应用不能静默强制切换系统 Wi-Fi；平台负责用户授权、网络评分和实际连接。
 */
class WifiJoinActivity : Activity() {
    private var ssid = ""
    private var password = ""
    private var security = "WPA"
    private var hidden = false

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
        ensurePermissionThenSuggest()
    }

    private fun ensurePermissionThenSuggest() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES), REQUEST_WIFI_PERMISSION)
            return
        }
        submitSuggestion()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_WIFI_PERMISSION) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            submitSuggestion()
        } else {
            Toast.makeText(this, "需要附近 Wi-Fi 权限才能提交自动连接请求", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun submitSuggestion() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Toast.makeText(this, "当前 Android 版本不支持自动连接建议，请在系统 Wi-Fi 页面手动连接", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        val type = security.trim().uppercase().replace(" ", "")
        val openNetwork = type in setOf("NOPASS", "OPEN", "NONE")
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
        if (!openNetwork && type != "OWE" && password.length !in 8..63) {
            Toast.makeText(this, "WPA 密码需要 8–63 个字符", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val suggestion = runCatching {
            val builder = WifiNetworkSuggestion.Builder()
                .setSsid(ssid)
                .setIsHiddenSsid(hidden)
                .setPriority(100)
            when {
                openNetwork -> Unit
                type == "OWE" -> builder.setIsEnhancedOpen(true)
                type in setOf("WPA3", "SAE", "WPA3-SAE") -> builder.setWpa3Passphrase(password)
                else -> builder.setWpa2Passphrase(password)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setIsInitialAutojoinEnabled(true)
                if (!openNetwork && type != "OWE") builder.setCredentialSharedWithUser(true)
            }
            builder.build()
        }.getOrElse {
            Toast.makeText(this, "Wi-Fi 参数无效：${it.message ?: "请检查密码"}", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val manager = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager
        if (manager == null) {
            Toast.makeText(this, "无法访问系统 Wi-Fi 服务", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val result = runCatching {
            manager.addNetworkSuggestions(listOf(suggestion))
        }.getOrElse {
            Toast.makeText(this, "提交自动连接请求失败：${it.message ?: "系统拒绝"}", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        when (result) {
            WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS -> {
                Toast.makeText(
                    this,
                    "已提交「$ssid」自动连接建议；请允许 Android 的青简 Wi-Fi 授权提示，系统将决定何时连接",
                    Toast.LENGTH_LONG,
                ).show()
            }
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_ADD_DUPLICATE -> {
                // 已存在相同建议时，不把重复提交误报成失败或已连接。
                Toast.makeText(
                    this,
                    "「$ssid」已在系统连接建议中；请在 Android Wi-Fi 控制授权后由系统自动连接",
                    Toast.LENGTH_LONG,
                ).show()
            }
            WifiManager.STATUS_NETWORK_SUGGESTIONS_ERROR_APP_DISALLOWED -> {
                Toast.makeText(
                    this,
                    "系统尚未允许青简提供 Wi-Fi 连接建议，请到应用的 Wi-Fi 控制权限中允许",
                    Toast.LENGTH_LONG,
                ).show()
            }
            else -> {
                Toast.makeText(this, "系统未接受 Wi-Fi 请求（$result）", Toast.LENGTH_LONG).show()
            }
        }
        finish()
    }

    companion object {
        const val EXTRA_SSID = "wifi_ssid"
        const val EXTRA_PASSWORD = "wifi_password"
        const val EXTRA_SECURITY = "wifi_security"
        const val EXTRA_HIDDEN = "wifi_hidden"
        private const val REQUEST_WIFI_PERMISSION = 8042
    }
}
