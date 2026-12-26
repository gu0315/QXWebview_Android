package com.jd.plugins

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.jd.jdbridge.base.IBridgeCallback
import com.jd.jdbridge.base.IBridgePlugin
import com.jd.jdbridge.base.IBridgeWebView
import com.jd.plugins.location.QXLocationManager
import com.jd.plugins.sacn.QRScannerActivity
import com.jd.plugins.sacn.ScanQrBridge
import com.jd.plugins.utils.DeviceUtils
import org.json.JSONArray
import org.json.JSONObject
import android.os.Handler
import android.os.Looper
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.net.URL
import java.net.HttpURLConnection
import androidx.core.content.FileProvider
import android.os.StrictMode
import android.provider.Settings
import android.webkit.MimeTypeMap
import com.jd.hybrid.QXWebViewActivity
import com.jd.plugins.utils.OpenMapAppUtils

/**
 * QX基础插件类
 * 实现IBridgePlugin接口，提供常用功能如扫码、返回、关闭WebView、获取设备信息和定位
 */
class QXBasePlugin : IBridgePlugin {
    private val TAG = "QXBasePlugin"
    val NAME = "QXBasePlugin"

    private var context: Context? = null

    companion object {
        private const val REQUEST_CODE_CAMERA_PERMISSION = 1001
        // Web 缓存清理 token 的持久化存储
        private const val PREFS_WEB_CACHE = "qx_web_cache"
        private const val KEY_CACHE_TOKEN = "cache_purge_token"
        // H5 通过 Bridge 使用的原生 KV 存储命名空间(与 PREFS_WEB_CACHE 隔离)
        private const val PREFS_BRIDGE_STORAGE = "qx_bridge_storage"

        /**
         * 能力级别:H5 用来判断可用的新能力。1 = getSDKInfo / getSafeAreaInsets / canOpenUrl / closeWebView(三端一致)。
         * 旧版 SDK 没有 getSDKInfo,调用返回 action not found,H5 据此视为 apiLevel 0。
         */
        // 2 = 网络状态、权限管理、应用前后台、系统交互和独立蓝牙开关监听。
        // 3 = 屏幕亮度、震动、联系人选择、图片分享和容器能力。
        // 4 = 可配置原生导航栏与当前历史项替换。5 = 容器信息和右侧按钮。
        private const val API_LEVEL = 5

        internal fun supportsPageAction(name: String, action: String?): Boolean =
            action != null && SUPPORTED_ACTIONS[name]?.contains(action) == true

        /** 各插件支持的 action(与各插件 execute 的分支保持同步) */
        private val SUPPORTED_ACTIONS: Map<String, List<String>> = mapOf(
            "QXNetworkPlugin" to listOf("getNetworkStatus", "subscribeNetworkStatus", "unsubscribeNetworkStatus"),
            "QXPermissionPlugin" to listOf("checkPermission", "requestPermission"),
            "QXAppStatePlugin" to listOf("getAppState", "subscribeAppState", "unsubscribeAppState"),
            "QXSystemPlugin" to listOf(
                "setClipboardData", "share", "saveImageToAlbum", "setKeepScreenOn", "getScreenBrightness",
                "setScreenBrightness", "vibrate", "shareImage", "chooseContact",
            ),
            "QXContainerPlugin" to listOf(
                "getContainerInfo", "setNavigationBar", "replaceWebView", "canGoBack", "setStatusBarStyle", "hideKeyboard", "subscribeKeyboardHeight", "unsubscribeKeyboardHeight",
            ),
            "QXBluetoothStatePlugin" to listOf("subscribeBluetoothAdapterState", "unsubscribeBluetoothAdapterState"),
            "QXBasePlugin" to listOf(
                "scanQRCode", "goBack", "closeWebView", "getDeviceInfo", "location", "downloadAndOpenFile",
                "openMap", "setNavigationBarStyle", "openWebView", "closeWithResult", "openUrl", "chooseImage",
                "setWebCacheToken", "setStorage", "getStorage", "removeStorage", "clearStorage", "notifyFirstRender",
                "getSDKInfo", "getSafeAreaInsets", "canOpenUrl",
            ),
            "QXLifecyclePlugin" to listOf("subscribePageLifecycle", "unsubscribePageLifecycle", "getPageLifecycleState"),
            // openPage 之外的方法透传给宿主 QXWebViewHostDelegate,是否支持由宿主决定
            "QXHostBridgePlugin" to listOf("openPage"),
            "QXBlePlugin" to listOf(
                "openBluetoothAdapter", "startBluetoothDevicesDiscovery", "stopBluetoothDevicesDiscovery",
                "createBLEConnection", "getBLEDeviceServices", "getBLEDeviceCharacteristics", "closeBLEConnection",
                "writeBLECharacteristicValue", "requestBLEMtu", "notifyBLECharacteristicValueChange",
                "requestBluetoothPermission", "checkBluetoothPermission", "closeBluetoothAdapter",
                "getBluetoothAdapterState", "getBluetoothDevices",
            ),
        )
    }

    /**
     * 初始化插件
     * @param webView WebView实例
     * @param context 上下文
     */
    fun init(webView: IBridgeWebView?, context: Context?) {
        this.context = context
    }

    /**
     * 销毁插件，释放资源
     */
    fun destroy() {
        context = null
    }


    /**
     * 执行JS调用的方法
     * @param webView WebView实例
     * @param method 方法名
     * @param params 参数
     * @param callback 回调
     * @return 是否处理了该方法
     */
    override fun execute(
        webView: IBridgeWebView?,
        method: String?,
        params: String?,
        callback: IBridgeCallback?
    ): Boolean {
        when (method) {
            "scanQRCode" -> {
                handleScanQRCode(webView, params, callback)
                return true
            }

            "goBack" -> {
                handleBackClick(webView, callback)
                return true
            }

            "closeWebView" -> {
                handleCloseWebView(webView, callback)
                return true
            }

            "getDeviceInfo" -> {
                handleGetDeviceInfo(webView, callback)
                return true
            }

            "location" -> {
                handleLocationRequest(webView, params, callback)
                return true
            }

            "downloadAndOpenFile" -> {
                handleDownloadAndOpenFile(webView, params, callback)
                return true
            }

            "openMap" -> {
                handleOpenMap(webView, params, callback)
                return true
            }

            "setNavigationBarStyle" -> {
                handleSetNavigationBarStyle(webView, params, callback)
                return true
            }

            "openWebView" -> {
                handleOpenWebView(webView, params, callback)
                return true
            }

            "closeWithResult" -> {
                handleCloseWithResult(webView, params, callback)
                return true
            }

            "openUrl" -> {
                handleOpenUrl(webView, params, callback)
                return true
            }

            "chooseImage" -> {
                handleChooseImage(webView, params, callback)
                return true
            }

            "setWebCacheToken" -> {
                handleSetWebCacheToken(webView, params, callback)
                return true
            }

            "setStorage" -> {
                handleSetStorage(webView, params, callback)
                return true
            }

            "getStorage" -> {
                handleGetStorage(webView, params, callback)
                return true
            }

            "removeStorage" -> {
                handleRemoveStorage(webView, params, callback)
                return true
            }

            "clearStorage" -> {
                handleClearStorage(webView, callback)
                return true
            }

            "notifyFirstRender" -> {
                handleNotifyFirstRender(webView, callback)
                return true
            }
            // ---- 以下为新增 action,只新增分支,不改动上面任何已有 action ----
            "getSDKInfo" -> {
                handleGetSDKInfo(callback)
                return true
            }
            "getSafeAreaInsets" -> {
                handleGetSafeAreaInsets(webView, callback)
                return true
            }
            "canOpenUrl" -> {
                handleCanOpenUrl(webView, params, callback)
                return true
            }
            else -> {
                return false
            }
        }
    }

    // region 新增能力(H5 能力探测 / 安全区 / 安装检测)

    /** SDK 信息:{ platform, sdkVersion, apiLevel, actions } */
    private fun handleGetSDKInfo(callback: IBridgeCallback?) {
        val actions = JSONObject().apply {
            SUPPORTED_ACTIONS.forEach { (plugin, list) -> put(plugin, JSONArray(list)) }
        }
        callback?.onSuccess(JSONObject().apply {
            put("platform", "android")
            put("sdkVersion", com.energy.qx_hybrid.BuildConfig.QX_HYBRID_VERSION)
            put("apiLevel", API_LEVEL)
            put("actions", actions)
        })
    }

    /**
     * 安全区(dp,= CSS px):{ top, bottom, left, right, statusBarHeight }
     * 返回系统栏(状态栏 / 导航栏 / 刘海)与 WebView 实际重叠的部分:沉浸式下 top / bottom 为真实遮挡,
     * 非沉浸式(系统已避让)时为 0,H5 不会重复避让。不影响 getDeviceInfo 原有字段。
     */
    private fun handleGetSafeAreaInsets(webView: IBridgeWebView?, callback: IBridgeCallback?) {
        val view = webView?.view
        if (view == null) {
            callback?.onError(QXBridgeError.notFound("获取 WebView 失败"))
            return
        }
        view.post {
            val density = view.resources.displayMetrics.density
            val root = view.rootView
            val insets = androidx.core.view.ViewCompat.getRootWindowInsets(view)
            val type = androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            val bars = insets?.getInsets(type)
            val statusBarPx = insets?.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())?.top ?: 0
            val location = IntArray(2)
            view.getLocationInWindow(location)
            val top = if (bars == null) 0 else maxOf(0, bars.top - location[1])
            val bottom = if (bars == null) 0 else maxOf(0, bars.bottom - (root.height - (location[1] + view.height)))
            val left = if (bars == null) 0 else maxOf(0, bars.left - location[0])
            val right = if (bars == null) 0 else maxOf(0, bars.right - (root.width - (location[0] + view.width)))
            callback?.onSuccess(JSONObject().apply {
                put("top", top / density)
                put("bottom", bottom / density)
                put("left", left / density)
                put("right", right / density)
                put("statusBarHeight", statusBarPx / density)
            })
        }
    }

    /**
     * 能否打开某个 URL / scheme:{ canOpen }
     * 注意:Android 11+ 包可见性限制,第三方 scheme 需在 manifest <queries> 声明(SDK 已声明 weixin / 支付宝 / http 等),
     * 未声明的返回 false。
     */
    private fun handleCanOpenUrl(webView: IBridgeWebView?, params: String?, callback: IBridgeCallback?) {
        val url = try {
            JSONObject(params ?: "{}").optString("url").trim()
        } catch (e: Exception) {
            ""
        }
        if (url.isEmpty()) {
            callback?.onError(QXBridgeError.invalidParams("url 不能为空"))
            return
        }
        val context = webView?.view?.context ?: this.context
        if (context == null) {
            callback?.onError(QXBridgeError.notFound("获取上下文失败"))
            return
        }
        val canOpen = try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.packageManager.queryIntentActivities(intent, 0).isNotEmpty()
        } catch (e: Exception) {
            false
        }
        callback?.onSuccess(JSONObject().apply { put("canOpen", canOpen) })
    }

    // endregion

    private fun handleNotifyFirstRender(
        webView: IBridgeWebView?,
        callback: IBridgeCallback?
    ) {
        (webView?.view?.context as? QXWebViewActivity)?.firstRendered()
        callback?.onSuccess(JSONObject().apply { put("success", true) })
    }

    // region 原生 KV 存储(替代易丢失的 localStorage)

    /**
     * 解析 H5 传入的 JSON,取 key(非空字符串)。
     */
    private fun extractStorageKey(params: String?, callback: IBridgeCallback?): String? {
        val key = try {
            JSONObject(params ?: "{}").optString("key").trim()
        } catch (e: Exception) {
            ""
        }
        if (key.isEmpty()) {
            callback?.onError(QXBridgeError.invalidParams("key 不能为空"))
            return null
        }
        return key
    }

    /**
     * 获取 Bridge 存储用的 SharedPreferences。
     */
    private fun bridgeStorage(webView: IBridgeWebView?): android.content.SharedPreferences? {
        val ctx = context ?: webView?.view?.context ?: return null
        return ctx.getSharedPreferences(PREFS_BRIDGE_STORAGE, Context.MODE_PRIVATE)
    }

    /**
     * H5 调用:QXBasePlugin.setStorage({ key: "token", value: "xxx" })
     * value 支持 String / Number / Bool / Array / Dictionary。
     * 对象和数组会以 JSON 字符串落盘,getStorage 时还原成相同结构。
     */
    private fun handleSetStorage(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        val key = extractStorageKey(params, callback) ?: return
        val prefs = bridgeStorage(webView) ?: run {
            callback?.onError(QXBridgeError.notFound("获取上下文失败"))
            return
        }
        val json = try { JSONObject(params ?: "{}") } catch (e: Exception) { JSONObject() }
        val raw = json.opt("value")
        val editor = prefs.edit()
        when {
            raw == null || raw == JSONObject.NULL -> editor.remove(key)
            raw is Boolean -> editor.putBoolean(key, raw)
            raw is Int -> editor.putLong(key, raw.toLong())
            raw is Long -> editor.putLong(key, raw)
            raw is Float -> editor.putFloat(key, raw)
            raw is Double -> editor.putString(key, raw.toString())
            raw is String -> editor.putString(key, raw)
            else -> editor.putString(key, raw.toString()) // JSONObject / JSONArray 走原生 toString
        }
        editor.apply()
        callback?.onSuccess(JSONObject().apply {
            put("code", 0)
            put("msg", "ok")
            put("key", key)
        })
    }

    /**
     * H5 调用:const res = await QXBasePlugin.getStorage({ key: "token" })
     * 返回:{ code, key, value }。key 不存在时 value 为 null。
     */
    private fun handleGetStorage(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        val key = extractStorageKey(params, callback) ?: return
        val prefs = bridgeStorage(webView) ?: run {
            callback?.onError(QXBridgeError.notFound("获取上下文失败"))
            return
        }
        val raw: Any? = prefs.all[key]
        val value: Any = when (raw) {
            null -> JSONObject.NULL
            is String -> tryParseJson(raw) ?: raw
            else -> raw
        }
        callback?.onSuccess(JSONObject().apply {
            put("code", 0)
            put("key", key)
            put("value", value)
        })
    }

    /**
     * 字符串若是合法 JSON 对象/数组,反序列化;否则按字符串原样返回。
     */
    private fun tryParseJson(text: String): Any? {
        val trimmed = text.trimStart()
        return try {
            when {
                trimmed.startsWith("{") -> JSONObject(text)
                trimmed.startsWith("[") -> JSONArray(text)
                else -> null
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * H5 调用:QXBasePlugin.removeStorage({ key: "token" })
     */
    private fun handleRemoveStorage(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        val key = extractStorageKey(params, callback) ?: return
        val prefs = bridgeStorage(webView) ?: run {
            callback?.onError(QXBridgeError.notFound("获取上下文失败"))
            return
        }
        prefs.edit().remove(key).apply()
        callback?.onSuccess(JSONObject().apply {
            put("code", 0)
            put("msg", "ok")
            put("key", key)
        })
    }

    /**
     * H5 调用:QXBasePlugin.clearStorage()
     * 仅清空 Bridge 自有命名空间(qx_bridge_storage),不影响 App 其它 SharedPreferences。
     */
    private fun handleClearStorage(
        webView: IBridgeWebView?,
        callback: IBridgeCallback?
    ) {
        val prefs = bridgeStorage(webView) ?: run {
            callback?.onError(QXBridgeError.notFound("获取上下文失败"))
            return
        }
        prefs.edit().clear().apply()
        callback?.onSuccess(JSONObject().apply {
            put("code", 0)
            put("msg", "ok")
        })
    }

    // endregion

    /**
     * 获取设备信息
     */
    private fun handleGetDeviceInfo(webView: IBridgeWebView?, callback: IBridgeCallback?) {
        try {
            val systemInfo = JSONObject()
            // 原有基础字段
            systemInfo.put("model", Build.MODEL)          // 设备型号 例：MI 14、Mate60 Pro
            systemInfo.put("brand", Build.BRAND)          // 设备品牌 例：xiaomi、huawei
            systemInfo.put("systemVersion", Build.VERSION.RELEASE) // Android系统版本 例：14、13
            systemInfo.put("systemSDK", Build.VERSION.SDK_INT)      // Android SDK版本 例：34、33
            systemInfo.put("deviceModel", Build.MANUFACTURER)       // 设备厂商 例：Xiaomi、HUAWEI
            systemInfo.put("appPlatform", "android")
            systemInfo.put("OSVersion", Build.VERSION.RELEASE)
            // 只在本次调用内使用，不存到成员变量，避免插件持有页面
            val context = this.context ?: webView?.view?.context
            if (context == null) {
                callback?.onError(QXBridgeError.failure("获取设备信息失败"))
                return
            }
            systemInfo.put("appPlatform", "android")
            systemInfo.put("OSVersion", Build.VERSION.RELEASE)
            systemInfo.put("appVersion", DeviceUtils.getAppVersionName(context))
            systemInfo.put("buildVersion", DeviceUtils.getAppVersionCode(context))
            systemInfo.put("screenWidth", DeviceUtils.getScreenWidth(context))
            systemInfo.put("screenHeight", DeviceUtils.getScreenHeight(context))
            systemInfo.put("statusBarHeight", DeviceUtils.getStatusBarHeight(context))
            systemInfo.put("navBarHeight", DeviceUtils.getNavBarHeight(context))
            systemInfo.put("bottomSafeHeight", DeviceUtils.getBottomSafeHeight(context))
            systemInfo.put("locale", DeviceUtils.getSystemLocale(context))
            systemInfo.put("timezone", DeviceUtils.getSystemTimeZone())
            callback?.onSuccess(systemInfo)
        } catch (e: Exception) {
            Log.e(TAG, "获取设备信息失败", e)
            callback?.onError(QXBridgeError.failure("获取设备信息失败"))
        }
    }

    /**
     * 处理关闭WebView请求
     */
    private fun handleCloseWebView(
        webView: IBridgeWebView?,
        callback: IBridgeCallback?
    ) {
        try {
            val activity = getActivityFromWebView(webView)
            activity?.finish()
            callback?.onSuccess(null)
        } catch (e: Exception) {
            Log.e(TAG, "关闭WebView失败", e)
            callback?.onError(QXBridgeError.failure("关闭WebView失败"))
        }
    }

    /**
     * 处理返回按钮点击
     */
    private fun handleBackClick(
        webView: IBridgeWebView?,
        callback: IBridgeCallback?
    ) {
        try {
            val activity = getActivityFromWebView(webView)
            if (activity != null) {
                processBackClick(webView, activity, callback)
            } else {
                callback?.onError(QXBridgeError.notFound("获取Activity失败"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "处理返回失败", e)
            callback?.onError(QXBridgeError.failure("处理返回失败"))
        }
    }

    /**
     * 处理返回逻辑
     */
    private fun processBackClick(
        webView: IBridgeWebView?,
        activity: Activity,
        callback: IBridgeCallback?
    ) {
        try {
            // 确保在主线程中执行
            if (Looper.myLooper() == Looper.getMainLooper()) {
                executeBackLogic(webView, activity, callback)
            } else {
                Handler(Looper.getMainLooper()).post {
                    executeBackLogic(webView, activity, callback)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "处理返回逻辑失败", e)
            callback?.onError(QXBridgeError.failure("处理返回逻辑失败"))
        }
    }

    /**
     * 执行返回逻辑的具体实现
     */
    private fun executeBackLogic(
        webView: IBridgeWebView?,
        activity: Activity,
        callback: IBridgeCallback?
    ) {
        try {
            if (webView != null && webView.canGoBack()) {
                webView.goBack()
                callback?.onSuccess(true)
            } else {
                activity.finish()
                callback?.onSuccess(false)
            }
        } catch (e: Exception) {
            Log.e(TAG, "执行返回逻辑失败", e)
            callback?.onError(QXBridgeError.failure("执行返回逻辑失败"))
        }
    }

    /**
     * 判断当前是否在主线程
     */
    private fun Context.isMainThread(): Boolean {
        return Thread.currentThread().name == "main"
    }

    /**
     * 处理扫描二维码请求
     */
    private fun handleScanQRCode(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        try {
            val activity = getActivityFromWebView(webView)
            if (activity == null) {
                callback?.onError(ScanQrBridge.failJson("无法获取页面", QXBridgeErrorCode.NOT_FOUND))
                return
            }

            // 检查相机权限
            if (ContextCompat.checkSelfPermission(
                    activity,
                    Manifest.permission.CAMERA
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                requestCameraPermission(activity, callback)
            } else {
                // 权限已授予，直接启动扫描
                startScanActivity(activity, callback)
            }
        } catch (e: Exception) {
            Log.e(TAG, "处理扫描请求失败", e)
            callback?.onError(ScanQrBridge.failJson("未知错误", QXBridgeErrorCode.UNKNOWN))
        }
    }

    /**
     * 请求相机权限，复用 QXWebViewActivity 透传的 onRequestPermissionsResult 事件
     * 授权成功则启动扫描；用户拒绝或异常时都会通过 [callback] 回传失败，避免 H5 侧永久 pending
     */
    private fun requestCameraPermission(activity: Activity, callback: IBridgeCallback?) {
        ClosureRegistry.register("onRequestPermissionsResult", object : IBridgeCallback {
            override fun onSuccess(result: Any?) {
                try {
                    val json = JSONObject(result?.toString() ?: "")
                    if (json.optInt("requestCode", -1) != REQUEST_CODE_CAMERA_PERMISSION) return
                    val permissions = json.optJSONArray("permissions") ?: JSONArray()
                    val grantResults = json.optJSONArray("grantResults") ?: JSONArray()
                    var granted = false
                    for (i in 0 until permissions.length()) {
                        if (permissions.optString(i) == Manifest.permission.CAMERA) {
                            granted = grantResults.optInt(i, PackageManager.PERMISSION_DENIED) ==
                                PackageManager.PERMISSION_GRANTED
                            break
                        }
                    }
                    if (granted) {
                        startScanActivity(activity, callback)
                    } else {
                        callback?.onError(ScanQrBridge.failJson("没有相机权限", QXBridgeErrorCode.NO_PERMISSION))
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "相机权限回调解析失败", e)
                    callback?.onError(ScanQrBridge.failJson("没有相机权限", QXBridgeErrorCode.NO_PERMISSION))
                }
            }

            override fun onError(errMsg: String?) {
                callback?.onError(ScanQrBridge.failJson("没有相机权限", QXBridgeErrorCode.NO_PERMISSION))
            }
        })

        ActivityCompat.requestPermissions(
            activity,
            arrayOf(Manifest.permission.CAMERA),
            REQUEST_CODE_CAMERA_PERMISSION,
        )
    }

    /**
     * 启动扫描活动
     */
    private fun startScanActivity(activity: Activity, callback: IBridgeCallback?) {
        try {
            val intent = Intent(activity, QRScannerActivity::class.java)
            val callbackId = "scanQRCode"
            intent.putExtra(
                "params",
                JSONObject().put("callbackId", callbackId).toString(),
            )
            intent.putExtra("callbackId", callbackId)
            ClosureRegistry.register(callbackId, callback)
            activity.startActivityForResult(intent, 1002)
        } catch (e: Exception) {
            Log.e(TAG, "启动扫描活动失败", e)
            callback?.onError(ScanQrBridge.failJson("未知错误", QXBridgeErrorCode.UNKNOWN))
        }
    }

    /**
     * 处理定位请求
     */
    private fun handleLocationRequest(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        try {
            val activity = getActivityFromWebView(webView)
            if (activity == null) {
                callback?.onError(QXBridgeError.notFound("获取Activity失败"))
                return
            }
            // 解析参数，透传 requestPermission / accuracy / timeout / needAddress 等字段
            val paramsMap = parseParamsToMap(params)
            // 使用QXLocationManager获取位置信息
            val locationManager = QXLocationManager.getInstance(activity)
            // 设置回调
            locationManager.setCallback(callback)
            locationManager.getLocation(activity, paramsMap)
        } catch (e: Exception) {
            Log.e(TAG, "处理定位请求失败", e)
            callback?.onError(QXBridgeError.failure("处理定位请求失败"))
        }
    }

    private fun handleDownloadAndOpenFile(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        var urlStr = ""
        var isOpen = true
        try {
            val jsonObj = org.json.JSONObject(params ?: "")
            urlStr = jsonObj.optString("url", "")
            isOpen = jsonObj.optBoolean("isOpen", true)
        } catch (e: Exception) {
            val obj = org.json.JSONObject().apply {
                put("code", 500)
                put("msg", "参数解析失败")
            }
            callback?.onSuccess(obj)
            return
        }

        if (urlStr.isBlank() || !urlStr.startsWith("http")) {
            val obj = org.json.JSONObject().apply {
                put("code", 400)
                put("msg", "链接无效")
            }
            callback?.onSuccess(obj)
            return
        }

        // 1. 先获取上下文+判空，彻底杜绝文件路径为空的问题【核心修复】
        // 用应用级上下文：下载可能在页面关闭后才完成，不能一直持有页面
        val mContext = (context ?: webView?.view?.context)?.applicationContext ?: run {
            callback?.onSuccess(org.json.JSONObject().apply {
                put("code", 500)
                put("msg", "上下文为空，无法下载")
            })
            return
        }

        Log.e(TAG, "开始下载->" + urlStr)
        Thread {
            var conn: HttpURLConnection? = null
            try {
                val url = URL(urlStr)
                conn = url.openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                if (conn.responseCode == 200) {
                    // 获取文件名
                    val fileName = urlStr.substringAfterLast("/")
                    Log.e(TAG, "文件名->" + fileName)
                    // 非空上下文创建文件
                    val saveFile = File(mContext.filesDir, fileName)
                    // 写入文件
                    conn.inputStream.copyTo(FileOutputStream(saveFile))
                    if (saveFile.exists() && saveFile.length() > 0) {
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            callback?.onSuccess(org.json.JSONObject().apply {
                                put("code", 200)
                                put("msg", "下载成功")
                                put("filePath", saveFile.absolutePath)
                            })
                            Log.e(TAG, "下载成功->" + urlStr)
                            if (isOpen) {
                                openFileWithNoCrash(mContext, saveFile)
                            }
                        }
                    } else {
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            callback?.onSuccess(org.json.JSONObject().apply {
                                put("code", 500)
                                put("msg", "下载失败，文件为空")
                            })
                            Log.e(TAG, "失败->文件为空或不存在")
                        }
                    }
                } else {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        callback?.onSuccess(org.json.JSONObject().apply {
                            put("code", 500)
                            put("msg", "下载失败，服务器返回异常:${conn?.responseCode}")
                        })
                    }
                }
            } catch (e: Exception) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    callback?.onSuccess(org.json.JSONObject().apply {
                        put("code", 500)
                        put("msg", "下载失败：${e.message ?: "未知异常"}")
                    })
                }
                Log.e(TAG, "失败->" + e.toString())
            } finally {
                conn?.disconnect()
            }
        }.start()
    }

    private fun openFileWithNoCrash(ctx: Context, file: File) {
        if (!file.exists() || file.length() <= 0) {
            return
        }
        val mimeType = getFileMimeType(file) ?: "*/*"
        try {
            // 宿主没有配置 .fileprovider 时这里会抛异常，同样只记日志
            val uri = FileProvider.getUriForFile(
                ctx,
                ctx.packageName + ".fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_ACTIVITY_NEW_TASK
                )
            }
            ctx.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "打开文件异常", e)
        }
    }


    private fun getFileMimeType(file: File): String? {
        val extension = MimeTypeMap.getFileExtensionFromUrl(file.absolutePath)
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
    }


    private fun handleOpenMap(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        var lat = ""
        var lng = ""
        var name = "目的地"
        try {
            val jsonObj = org.json.JSONObject(params ?: "")
            lat = jsonObj.optString("latitude", "")
            lng = jsonObj.optString("longitude", "")
            name = jsonObj.optString("name", "")
        } catch (e: Exception) {
            callback?.onError(QXBridgeError.invalidParams("参数解析失败"))
            return
        }
        if (lat.isEmpty() || lng.isEmpty()) {
            callback?.onError(QXBridgeError.invalidParams("经纬度缺失"))
            return
        }
        val activity = getActivityFromWebView(webView)
        if (activity == null) {
            callback?.onError(QXBridgeError.notFound("获取Activity失败"))
            return
        }
        Log.e(TAG, name)
        OpenMapAppUtils.instance.showMapSelectSheet(
            activity,
            lat.toDoubleOrNull() ?: 0.0,
            lng.toDoubleOrNull() ?: 0.0,
            name
        )
    }

    private fun handleSetNavigationBarStyle(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        val activity = getActivityFromWebView(webView)
        if (activity !is QXWebViewActivity) {
            callback?.onError(QXBridgeError.unsupported("当前页面不支持设置导航栏样式"))
            return
        }

        val jsonObj = try {
            JSONObject(params ?: "{}")
        } catch (e: Exception) {
            callback?.onError(QXBridgeError.invalidParams("参数解析失败"))
            return
        }

        val styleValue = when {
            jsonObj.has("style") -> jsonObj.opt("style")
            jsonObj.has("barStyle") -> jsonObj.opt("barStyle")
            else -> null
        }
        val style = parseNavigationBarStyle(styleValue)
        if (style == null) {
            callback?.onError(QXBridgeError.invalidParams("style 参数仅支持 default/black 或 0/1"))
            return
        }

        val applyStyle: () -> Unit = {
            activity.setNavigationBarStyle(style)
            callback?.onSuccess(JSONObject().apply {
                put("code", 0)
                put("msg", "navigationBar.barStyle 设置成功")
                put("style", style.jsValue)
                put("rawValue", style.rawValue)
            })
            Unit
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyStyle()
        } else {
            Handler(Looper.getMainLooper()).post(applyStyle)
        }
    }

    private fun parseNavigationBarStyle(styleValue: Any?): QXWebViewActivity.NavigationBarStyle? {
        if (styleValue == null || styleValue == JSONObject.NULL) {
            return null
        }
        return when (styleValue) {
            is Number -> QXWebViewActivity.NavigationBarStyle.fromRawValue(styleValue.toInt())
            is String -> {
                styleValue.toIntOrNull()?.let { QXWebViewActivity.NavigationBarStyle.fromRawValue(it) }
                    ?: QXWebViewActivity.NavigationBarStyle.fromJsValue(styleValue)
            }
            else -> null
        }
    }

    /**
     * 打开新的 WebView 页面
     * H5 调用示例：
     * QXBasePlugin.openWebView({
     *   url: "https://xxx.com/page",
     *   query: { id: 1, from: "h5" },   // 可选，会自动拼到 url 的 query 上
     *   navHidden: true,                 // 可选，是否隐藏导航栏
     *   immersive: true,                 // 可选，是否沉浸式状态栏
     *   navTitle: "页面标题",            // 可选，原生导航栏标题
     *   presentStyle: "push",            // iOS 兼容字段，Android 忽略
     *   forResult: true                  // 可选，需要等待新页面回传时传 true，并用 await 接收
     * })
     * 等待回传示例：
     * const result = await QXBasePlugin.openWebView({ url: "https://xxx/#/pages/b/index", forResult: true })
     * // result 为新页面通过 closeWithResult 回传的数据；用户直接返回时为 { cancelled: true }
     */
    private fun handleOpenWebView(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        val jsonObj = try {
            JSONObject(params ?: "{}")
        } catch (e: Exception) {
            callback?.onError(QXBridgeError.invalidParams("参数解析失败"))
            return
        }

        val rawUrl = jsonObj.optString("url").trim()
        if (rawUrl.isEmpty()) {
            callback?.onError(QXBridgeError.invalidParams("url 不能为空"))
            return
        }

        val queryObj = jsonObj.optJSONObject("query")
        val finalUrl = appendQueryParams(rawUrl, queryObj)

        val navHidden = if (jsonObj.has("navHidden") && !jsonObj.isNull("navHidden")) {
            jsonObj.optBoolean("navHidden", false)
        } else {
            null
        }
        val immersive = if (jsonObj.has("immersive") && !jsonObj.isNull("immersive")) {
            jsonObj.optBoolean("immersive", true)
        } else {
            null
        }
        if (jsonObj.has("showReloadButton") && jsonObj.opt("showReloadButton") !is Boolean) {
            callback?.onError(QXBridgeError.invalidParams("showReloadButton 必须为布尔值"))
            return
        }
        val navigation = jsonObj.optJSONObject("navigationBar")
        if (jsonObj.has("navigationBar") && com.jd.hybrid.QXNavigationOptions().merge(navigation) == null) {
            callback?.onError(QXBridgeError.invalidParams("navigationBar 参数无效"))
            return
        }
        val navTitle = jsonObj.optString("navTitle").takeIf { it.isNotBlank() }
        // forResult=true 时挂起本次 callback，等待新页面 closeWithResult 或被返回时回传
        val forResult = jsonObj.optBoolean("forResult", false)

        val activity = getActivityFromWebView(webView)
        val launchContext: Context? = activity ?: context ?: webView?.view?.context
        if (launchContext == null) {
            callback?.onError(QXBridgeError.notFound("获取上下文失败"))
            return
        }

        val pageId = java.util.UUID.randomUUID().toString()
        val intent = Intent(launchContext, QXWebViewActivity::class.java).apply {
            putExtra(QXWebViewActivity.EXTRA_CHILD, true)
            putExtra(QXWebViewActivity.EXTRA_SHOW_RELOAD, jsonObj.optBoolean("showReloadButton", true))
            putExtra(QXWebViewActivity.EXTRA_URL, finalUrl)
            navigation?.let { putExtra(QXWebViewActivity.EXTRA_NAVIGATION, it.toString()) }
            if (forResult) {
                putExtra(PageResultCenter.EXTRA_PAGE_ID, pageId)
            }
            if (immersive != null) {
                putExtra(QXWebViewActivity.EXTRA_IMMERSIVE, immersive)
            }
            if (navHidden != null) {
                // navHidden=true 表示隐藏导航栏，对应 EXTRA_SHOW_NAV_BAR=false
                putExtra(QXWebViewActivity.EXTRA_SHOW_NAV_BAR, !navHidden)
            }
            if (navTitle != null) {
                putExtra(QXWebViewActivity.EXTRA_NAV_TITLE, navTitle)
            }
            if (launchContext !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        val launch: () -> Unit = {
            try {
                if (forResult && callback != null) {
                    PageResultCenter.suspend(pageId, callback)
                }
                launchContext.startActivity(intent)
                if (!forResult) {
                    // 非等待回传：立即返回打开成功
                    callback?.onSuccess(JSONObject().apply {
                        put("code", 0)
                        put("msg", "打开 WebView 成功")
                        put("url", finalUrl)
                    })
                }
            } catch (e: Exception) {
                Log.e(TAG, "打开 WebView 失败", e)
                if (forResult) {
                    PageResultCenter.discard(pageId)
                }
                callback?.onError(QXBridgeError.failure("打开 WebView 失败: ${e.message ?: "未知异常"}"))
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            launch()
        } else {
            Handler(Looper.getMainLooper()).post(launch)
        }
    }

    /**
     * 选择图片（相册 / 拍照）
     * H5 调用示例：
     * const res = await QXBasePlugin.chooseImage({ sourceType: ["album","camera"], maxSize: 1280 })
     * // res = { count, images: [{ base64, path, width, height, size }] }
     * // base64 形如 "data:image/jpeg;base64,..."；path 为本地 file:// 路径
     * // 用户取消时返回 { cancelled: true }
     */
    private fun handleChooseImage(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        val jsonObj = try {
            JSONObject(params ?: "{}")
        } catch (e: Exception) {
            callback?.onError(QXBridgeError.invalidParams("参数解析失败"))
            return
        }

        val sources = mutableListOf<String>()
        jsonObj.optJSONArray("sourceType")?.let { arr ->
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { sources.add(it.lowercase()) }
            }
        }
        if (sources.isEmpty()) {
            sources.add("album")
            sources.add("camera")
        }
        val maxSize = jsonObj.optInt("maxSize", 1280)
        val quality = jsonObj.optInt("quality", 80)

        val activity = getActivityFromWebView(webView)
        val launchContext: Context? = activity ?: context ?: webView?.view?.context
        if (launchContext == null) {
            callback?.onError(QXBridgeError.notFound("获取上下文失败"))
            return
        }
        if (callback == null) return

        val requestId = java.util.UUID.randomUUID().toString()
        PageResultCenter.suspend(requestId, callback)

        val intent = Intent(launchContext, ImagePickerActivity::class.java).apply {
            putExtra(ImagePickerActivity.EXTRA_SOURCES, sources.toTypedArray())
            putExtra(ImagePickerActivity.EXTRA_MAX_SIZE, maxSize)
            putExtra(ImagePickerActivity.EXTRA_QUALITY, quality)
            putExtra(ImagePickerActivity.EXTRA_REQUEST_ID, requestId)
            if (launchContext !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        val launch: () -> Unit = {
            try {
                launchContext.startActivity(intent)
            } catch (e: Exception) {
                Log.e(TAG, "打开选图失败", e)
                PageResultCenter.discard(requestId)
                callback.onError(QXBridgeError.failure("打开选图失败: ${e.message ?: "未知异常"}"))
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            launch()
        } else {
            Handler(Looper.getMainLooper()).post(launch)
        }
    }

    /**
     * 设置 Web 缓存 token（H5 控制清缓存，与 iOS 协议一致）
     * H5 调用示例（建议放在 App 入口 onLaunch / 首屏初始化处）：
     * QXBasePlugin.setWebCacheToken({ token: "2026-06-08" })
     * // token 变化时清一次 WebView HTTP 缓存（clearCache 不动 cookie / localStorage，不掉登录）；不变则跳过、零开销。
     * // 需要让所有设备强制清一次缓存时（如线上缓存异常），H5 部署时改这个 token 即可，无需 App 发版。
     * // 返回: { code, msg, cleared, token } —— cleared 表示本次是否真的清了缓存。
     */
    private fun handleSetWebCacheToken(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        val token = try {
            JSONObject(params ?: "{}").optString("token").trim()
        } catch (e: Exception) {
            ""
        }
        if (token.isEmpty()) {
            callback?.onError(QXBridgeError.invalidParams("token 不能为空"))
            return
        }

        val ctx = context ?: webView?.view?.context
        if (ctx == null) {
            callback?.onError(QXBridgeError.notFound("获取上下文失败"))
            return
        }
        val prefs = ctx.getSharedPreferences(PREFS_WEB_CACHE, Context.MODE_PRIVATE)
        // token 未变化：跳过，不清缓存
        if (prefs.getString(KEY_CACHE_TOKEN, null) == token) {
            callback?.onSuccess(JSONObject().apply {
                put("code", 0)
                put("msg", "token 未变化，已跳过")
                put("cleared", false)
                put("token", token)
            })
            return
        }

        val targetWebView = webView?.view as? android.webkit.WebView
        if (targetWebView == null) {
            callback?.onError(QXBridgeError.notFound("获取WebView失败"))
            return
        }

        val clear: () -> Unit = {
            // clearCache(true) 只清 HTTP 资源缓存（含磁盘），不动 cookie / localStorage（不掉登录）
            targetWebView.clearCache(true)
            prefs.edit().putString(KEY_CACHE_TOKEN, token).apply()
            callback?.onSuccess(JSONObject().apply {
                put("code", 0)
                put("msg", "缓存已清理")
                put("cleared", true)
                put("token", token)
            })
        }
        // clearCache 需在 WebView 所在线程（主线程）执行
        if (Looper.myLooper() == Looper.getMainLooper()) {
            clear()
        } else {
            Handler(Looper.getMainLooper()).post(clear)
        }
    }

    /**
     * 回传数据并关闭当前 WebView
     * H5 调用示例（在 B 页面）：
     * await QXBasePlugin.closeWithResult({ data: { vin: "xxx", mac: "yyy" } })
     */
    private fun handleCloseWithResult(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        val data: Any? = try {
            JSONObject(params ?: "{}").opt("data")
        } catch (e: Exception) {
            null
        }

        val run: () -> Unit = {
            val activity = getActivityFromWebView(webView)
            val pageId = activity?.intent?.getStringExtra(PageResultCenter.EXTRA_PAGE_ID)
            if (pageId != null) {
                // 回传给打开方（resolve 会从挂起表移除，onDestroy 兜底将不再触发）
                PageResultCenter.resolve(pageId, data ?: JSONObject())
            }
            activity?.finish()
            callback?.onSuccess(JSONObject().apply { put("success", true) }) // 给 B 的 ack
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            run()
        } else {
            Handler(Looper.getMainLooper()).post(run)
        }
    }

    /**
     * 打开 URL（系统设置、定位、蓝牙、电话、邮件、第三方 App 等）
     * H5 调用示例：
     * QXBasePlugin.openUrl({ type: "settings" })                   // 本 App 的设置页
     * QXBasePlugin.openUrl({ type: "location" })                   // 定位设置
     * QXBasePlugin.openUrl({ type: "notification" })               // 通知设置
     * QXBasePlugin.openUrl({ type: "bluetooth" })                  // 蓝牙
     * QXBasePlugin.openUrl({ type: "wifi" })                       // 无线局域网
     * QXBasePlugin.openUrl({ url: "tel:10086" })                   // 拨号
     * QXBasePlugin.openUrl({ url: "mailto:a@b.com" })              // 发邮件
     * QXBasePlugin.openUrl({ url: "https://xxx.com", query: {a:1}}) // 任意 URL + 拼参数
     */
    private fun handleOpenUrl(
        webView: IBridgeWebView?,
        params: String?,
        callback: IBridgeCallback?
    ) {
        val jsonObj = try {
            JSONObject(params ?: "{}")
        } catch (e: Exception) {
            callback?.onError(QXBridgeError.invalidParams("参数解析失败"))
            return
        }

        val typeString = jsonObj.optString("type").trim().lowercase()
        val inputUrl = jsonObj.optString("url").trim()
        val queryObj = jsonObj.optJSONObject("query") ?: jsonObj.optJSONObject("params")

        val activity = getActivityFromWebView(webView)
        val launchContext: Context? = activity ?: context ?: webView?.view?.context
        if (launchContext == null) {
            callback?.onError(QXBridgeError.notFound("获取上下文失败"))
            return
        }

        val intent = resolveSystemIntent(launchContext, typeString, inputUrl, queryObj)
        if (intent == null) {
            callback?.onError(QXBridgeError.invalidParams("url 或 type 不能同时为空"))
            return
        }
        if (launchContext !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val finalUrl = intent.dataString ?: inputUrl

        val launch: () -> Unit = launchBlock@{
            try {
                // 注意：不要用 resolveActivity 预检。targetSdk >= 30 时包可见性会让未在
                // <queries> 声明的三方 scheme（weixin://、alipays:// 等）查询返回 null，
                // 但隐式启动本身不受限制，因此直接 startActivity，由异常判定是否可打开。
                launchContext.startActivity(intent)
                callback?.onSuccess(JSONObject().apply {
                    put("code", 0)
                    put("msg", "打开成功")
                    if (finalUrl.isNotEmpty()) put("url", finalUrl)
                })
            } catch (e: ActivityNotFoundException) {
                Log.e(TAG, "无应用可处理该 URL: $finalUrl", e)
                callback?.onError(QXBridgeError.unsupported("当前设备无法打开此 URL"))
            } catch (e: Exception) {
                Log.e(TAG, "打开 URL 失败", e)
                callback?.onError(QXBridgeError.failure("打开失败: ${e.message ?: "未知异常"}"))
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            launch()
        } else {
            Handler(Looper.getMainLooper()).post(launch)
        }
    }

    private fun resolveSystemIntent(
        ctx: Context,
        type: String,
        fallbackUrl: String,
        queryObj: JSONObject?
    ): Intent? {
        return when (type) {
            "settings", "app-settings", "appsettings",
            "camera", "camera-settings",
            "photo", "photos", "gallery","location", "location-settings" ->
                appDetailsIntent(ctx)
            "notification", "notifications", "notification-settings" ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                } else {
                    appDetailsIntent(ctx)
                }
            "bluetooth", "ble" ->
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "wifi", "wlan" ->
                Intent(Settings.ACTION_WIFI_SETTINGS)
            "cellular", "mobile-data" ->
                Intent(Settings.ACTION_DATA_ROAMING_SETTINGS)
            "general" ->
                Intent(Settings.ACTION_SETTINGS)
            "privacy" ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.ACTION_PRIVACY_SETTINGS)
                } else {
                    Intent(Settings.ACTION_SETTINGS)
                }
            else -> buildUrlIntent(fallbackUrl, queryObj)
        }
    }

    private fun appDetailsIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", ctx.packageName, null)
        }

    private fun buildUrlIntent(url: String, queryObj: JSONObject?): Intent? {
        if (url.isBlank()) return null
        val finalUrl = appendQueryParams(url, queryObj)
        val uri = try {
            Uri.parse(finalUrl)
        } catch (e: Exception) {
            return null
        }
        return Intent(Intent.ACTION_VIEW, uri)
    }

    /**
     * 将 JSON 参数拼到已有 URL 的 query 上（保留原 query，自动做百分号编码）
     */
    private fun appendQueryParams(urlString: String, params: JSONObject?): String {
        if (params == null || params.length() == 0) return urlString
        return try {
            val uri = Uri.parse(urlString)
            val builder = uri.buildUpon()
            val keys = params.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = params.opt(key)
                if (value == null || value == JSONObject.NULL) continue
                builder.appendQueryParameter(key, value.toString())
            }
            builder.build().toString()
        } catch (e: Exception) {
            Log.d(TAG, "appendQueryParams failed: $e")
            urlString
        }
    }

    /**
     * 将 JSON 字符串安全地解析为 Map<String, Any>，供插件透传参数使用
     */
    private fun parseParamsToMap(params: String?): Map<String, Any>? {
        if (params.isNullOrBlank()) return null
        return try {
            val json = JSONObject(params)
            val map = mutableMapOf<String, Any>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = json.opt(key) ?: continue
                map[key] = value
            }
            map
        } catch (e: Exception) {
            Log.d(TAG, "parseParamsToMap failed: $e")
            null
        }
    }

    /**
     * 从WebView获取Activity实例
     */
    private fun getActivityFromWebView(webView: IBridgeWebView?): Activity? {
        val view = webView?.view ?: return null
        val context = view.context
        if (context is Activity) {
            return context
        } else if (context is android.content.ContextWrapper && context.baseContext is Activity) {
            return context.baseContext as Activity
        }
        return null
    }
}
