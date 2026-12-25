package com.jd.plugins

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.jd.jdbridge.base.IBridgeCallback
import com.jd.jdbridge.base.IBridgeWebView
import org.json.JSONObject
import java.util.UUID

internal class QXPermissionPlugin(private val bluetoothPermissions: Array<String>) :
    QXPagePlugin("QXPermissionPlugin") {
    private var pending: IBridgeCallback? = null
    private var unregister: (() -> Unit)? = null
    private var timeout: Runnable? = null

    override fun handle(webView: IBridgeWebView, context: Context, action: String, params: String?,
                        callback: IBridgeCallback) {
        if (action != "checkPermission" && action != "requestPermission") {
            callback.onError(QXBridgeError.unsupported())
            return
        }
        val permission = runCatching { JSONObject(params ?: "{}").optString("permission") }.getOrNull()
        val permissions = when (permission) {
            "camera" -> arrayOf(Manifest.permission.CAMERA)
            "location" -> arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
            "bluetooth" -> bluetoothPermissions
            // chooseImage 使用系统选择器，不申请整个相册的读取权限。
            "album" -> emptyArray()
            else -> {
                callback.onError(QXBridgeError.invalidParams("无效的 permission"))
                return
            }
        }
        val activity = findActivity(context)
        val value = snapshot(context, activity, permission, permissions)
        if (action == "checkPermission" || value.getBoolean("granted") ||
            value.getString("status") == "unsupported" || Build.VERSION.SDK_INT < 23) {
            callback.onSuccess(value)
            return
        }
        if (activity !is ComponentActivity || activity.isFinishing || activity.isDestroyed) {
            callback.onError(QXBridgeError.unsupported("当前页面无法申请权限"))
            return
        }
        if (pending != null || ClosureRegistry.get("onRequestPermissionsResult") != null) {
            callback.onError(QXBridgeError.failure("已有权限申请进行中"))
            return
        }
        pending = callback
        timeout = Runnable {
            if (pending !== callback) return@Runnable
            clear()
            callback.onError(QXBridgeError.timeout("权限申请超时"))
        }.also { main.postDelayed(it, 120_000) }
        try {
            // 每次使用独立注册键，迟到的结果不能完成新页面上的申请。
            val launcher = activity.activityResultRegistry.register(
                "qx-permission-" + UUID.randomUUID(), ActivityResultContracts.StartActivityForResult()
            ) { result ->
                if (pending !== callback) return@register
                clear()
                if (result.resultCode != Activity.RESULT_OK) {
                    callback.onError(QXBridgeError.cancelled("权限申请已取消"))
                    return@register
                }
                try {
                    context.getSharedPreferences("qx_permission_requests", Context.MODE_PRIVATE)
                        .edit().putBoolean(permission, true).apply()
                    callback.onSuccess(snapshot(context, activity, permission, permissions))
                } catch (_: Exception) {
                    callback.onError(QXBridgeError.failure("系统调用失败"))
                }
            }
            unregister = { launcher.unregister() }
            launcher.launch(Intent(activity, QXPermissionActivity::class.java)
                .putExtra(QXPermissionActivity.EXTRA_PERMISSIONS, permissions))
        } catch (e: Exception) {
            clear()
            throw e
        }
    }

    override fun clear() {
        timeout?.let { main.removeCallbacks(it) }
        timeout = null
        unregister?.invoke()
        unregister = null
        pending = null
    }

    private fun snapshot(context: Context, activity: Activity?, permission: String,
                         permissions: Array<String>): JSONObject {
        val pm = context.packageManager
        fun granted(key: String) = ContextCompat.checkSelfPermission(context, key) == PackageManager.PERMISSION_GRANTED
        val status = when {
            permission == "album" -> "notRequired"
            permission == "camera" && !pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) -> "unsupported"
            permission == "bluetooth" && !pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) -> "unsupported"
            permissions.all(::granted) -> "authorized"
            permission == "location" && granted(Manifest.permission.ACCESS_COARSE_LOCATION) -> "limited"
            Build.VERSION.SDK_INT < 23 || requestedBefore(context, permission) ||
                (activity != null && permissions.any { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }) -> "denied"
            else -> "notDetermined"
        }
        val service = runCatching {
            when (permission) {
                "location" -> {
                    val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                    if (LocationManagerCompat.isLocationEnabled(manager)) "enabled" else "disabled"
                }
                "bluetooth" -> when (QXBluetoothStatePlugin.readState(context)) {
                    "on" -> "enabled"
                    "off" -> "disabled"
                    else -> "unknown"
                }
                else -> "notApplicable"
            }
        }.getOrDefault("unknown")
        return JSONObject().put("permission", permission).put("status", status)
            .put("granted", status == "authorized" || status == "limited" || status == "notRequired")
            .put("serviceStatus", service)
    }

    // 只读旧版标记，不改变旧插件自行申请权限的策略。
    private fun requestedBefore(context: Context, permission: String): Boolean {
        fun seen(store: String, key: String) =
            context.getSharedPreferences(store, Context.MODE_PRIVATE).getBoolean(key, false)
        return seen("qx_permission_requests", permission) || when (permission) {
            "bluetooth" -> seen("qx_ble_permissions", "ble_permission_requested")
            "location" -> seen("QXLocationPrefs", "hasRequestedLocationPermission")
            else -> false
        }
    }
}
