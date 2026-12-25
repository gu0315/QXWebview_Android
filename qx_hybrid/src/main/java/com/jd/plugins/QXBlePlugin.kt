import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.le.ScanFilter
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import cn.com.heaton.blelibrary.ble.Ble
import cn.com.heaton.blelibrary.ble.BleRequestImpl
import cn.com.heaton.blelibrary.ble.Options
import cn.com.heaton.blelibrary.ble.callback.BleConnectCallback
import cn.com.heaton.blelibrary.ble.callback.BleNotifyCallback
import cn.com.heaton.blelibrary.ble.callback.wrapper.BleWrapperCallback
import cn.com.heaton.blelibrary.ble.callback.BleScanCallback
import cn.com.heaton.blelibrary.ble.callback.BleWriteCallback
import cn.com.heaton.blelibrary.ble.model.BleDevice
import cn.com.heaton.blelibrary.ble.utils.ByteUtils
import cn.com.heaton.blelibrary.ble.utils.UuidUtils
import com.jd.hybrid.JDWebView
import com.jd.jdbridge.base.IBridgeCallback
import com.jd.jdbridge.base.IBridgePlugin
import com.jd.jdbridge.base.IBridgeWebView
import com.jd.jdbridge.base.callJS
import com.jd.plugins.BleNotificationWrites
import com.jd.plugins.bleConnectPermission
import com.jd.plugins.canRetryBleConnect
import com.jd.plugins.ClosureRegistry
import com.jd.plugins.QXBLEventType
import com.jd.plugins.QXBleErrorCode
import com.jd.plugins.QXBleUtils
import com.jd.plugins.QXBridgeError
import com.jd.plugins.utils.BleDataParser
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap

/**
 * 蓝牙桥接插件核心类
 *
 * 功能概述：
 * - 作为JS与Native的桥接层，提供完整的BLE操作能力
 * - 支持蓝牙设备扫描、连接、服务发现、特征读写、通知订阅等核心功能
 * - 确保跨平台一致性
 *
 * 架构设计：
 * - 基于Android-BLE库封装底层蓝牙操作
 * - 使用反射机制访问BluetoothGatt实例，实现高级功能
 * - 采用事件驱动模型，通过WebView回调通知JS层
 *
 * 线程安全：
 * - 所有蓝牙操作在主线程执行
 * - 使用WeakReference避免Activity内存泄漏
 *
 * 作者：顾钱想
 * 日期：2025/01/23
 * 版本：1.0.0
 */
class QXBlePlugin : IBridgePlugin {

    private companion object {
        const val NOTIFY_TIMEOUT = -1
        const val NOTIFY_DENIED = -2
        const val NOTIFY_LOCAL_FAILURE = -3
        const val NOTIFY_REJECTED = -4
        const val NOTIFY_DISCONNECTED = -5
        const val PLUGIN_NAME = "QXBlePlugin"

        /**
         * 发送蓝牙事件到JS
         */
        private fun sendBleEvent(webView: IBridgeWebView?, eventType: QXBLEventType, params: JSONObject) {
            val eventJson = params.apply {
                put("eventName", eventType.value)
            }
            webView?.callJS(PLUGIN_NAME, eventJson, object : IBridgeCallback {
                override fun onSuccess(result: Any?) {
                    // Log.d(PLUGIN_NAME, "事件[${eventType.value}]发送成功")
                }
                override fun onError(errMsg: String?) {
                    Log.e(PLUGIN_NAME, "事件[${eventType.value}]发送失败: $errMsg")
                }
            })
        }
    }

    // ==================== 常量定义 ====================

    /** 插件名称，用于日志标记和JS调用标识 */
    val NAME = PLUGIN_NAME

    /** 蓝牙权限请求码 */
    private val REQUEST_CODE_BLE_PERMISSIONS: Int = 1001

    /** 蓝牙开启请求码 */
    private val REQUEST_ENABLE_BT = 0x101

    /** 蓝牙权限状态缓存 */
    private val BLE_PERMISSION_PREFS = "qx_ble_permissions"
    private val KEY_BLE_PERMISSION_REQUESTED = "ble_permission_requested"
    private val INIT_RETRY_DELAY_MS = 250L
    private val CONNECT_RETRY_DELAY_MS = 400L
    private val SYSTEM_KNOWN_CONNECT_SCAN_TIMEOUT_MS = 8000L


    /**
     * Android-BLE库实例，负责底层蓝牙操作
     * 生命周期：从openBluetoothAdapter初始化，到closeBluetoothAdapter释放
     */
    private var ble: Ble<BleDevice>? = null

    /**
     * 当前Activity弱引用，避免内存泄漏
     * 用于权限请求、蓝牙开启等需要Activity上下文的操作
     */
    private var currentActivity: WeakReference<Activity>? = null

    // ==================== 设备管理 ====================

    /**
     * 已扫描到的设备列表（简化版）
     * 仅存储BleDevice对象，用于快速查找和连接
     */
    private val scannedDevices = mutableListOf<BleDevice>()


    /**
     * 蓝牙设备扩展信息数据类
     *
     * 用途：存储扫描过程中获取的完整设备信息，包括RSSI、广播数据等
     *
     * @property device BLE设备对象
     * @property rssi 信号强度（Received Signal Strength Indicator）
     * @property scanRecord 原始广播数据（包含厂商数据、服务UUID等）
     * @property timestamp 扫描时间戳，用于设备去重和排序
     */
    private data class BluetoothDeviceInfo(
        val device: BleDevice,
        val rssi: Int,
        val scanRecord: ByteArray?,
        val timestamp: Long = System.currentTimeMillis()
    ) {
        /**
         * 重写equals方法，确保设备去重逻辑正确
         * 注意：比较所有字段，包括RSSI和时间戳
         */
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false
            other as BluetoothDeviceInfo
            if (rssi != other.rssi) return false
            if (timestamp != other.timestamp) return false
            if (device != other.device) return false
            if (!scanRecord.contentEquals(other.scanRecord)) return false
            return true
        }

        /**
         * 重写hashCode方法，与equals保持一致
         */
        override fun hashCode(): Int {
            var result = rssi
            result = 31 * result + timestamp.hashCode()
            result = 31 * result + device.hashCode()
            result = 31 * result + (scanRecord?.contentHashCode() ?: 0)
            return result
        }
    }

    /**
     * 已扫描到的设备完整信息列表
     * 用于getBluetoothDevices接口返回详细设备信息
     */
    private val scannedDevicesInfo = mutableListOf<BluetoothDeviceInfo>()

    private data class SystemBluetoothDeviceInfo(
        val deviceId: String,
        val name: String,
        val rssi: Int = 0,
        val isSystemConnected: Boolean = false,
        val isBonded: Boolean = false
    )

    private val systemKnownDevicesInfo = mutableListOf<SystemBluetoothDeviceInfo>()


    override fun execute(
        webView: IBridgeWebView?,
        method: String?,
        params: String?,
        callback: IBridgeCallback?
    ): Boolean {
        // 获取Activity上下文并保存为弱引用
        val activity = (webView as? JDWebView)?.context as? Activity
        currentActivity = activity?.let { WeakReference(it) }
        Log.d(NAME, "execute $method")

        return when (method) {
            // 初始化蓝牙管理器
            "openBluetoothAdapter" -> {
                initBle(callback)
                true
            }
            // 开始扫描蓝牙设备
            "startBluetoothDevicesDiscovery" -> {
                params?.let {
                    try {
                        val json = JSONObject(it)
                        startBleScan(json, webView, callback)
                    } catch (e: Exception) {
                        callback?.onError(QXBridgeError.invalidParams("参数解析失败: ${e.message}"))
                    }
                }

                true
            }
            // 停止扫描蓝牙设备
            "stopBluetoothDevicesDiscovery" -> {
                stopBleScan(callback)
                true
            }
            // 连接蓝牙设备
            "createBLEConnection" -> {
                params?.let {
                    try {
                        val json = JSONObject(it)
                        val deviceId = json.getString("deviceId")
                        connectBle(it, webView, callback)
                    } catch (e: Exception) {
                        callback?.onError(QXBridgeError.invalidParams("参数解析失败: ${e.message}"))
                    }
                }
                true
            }
            // 获取设备服务列表
            "getBLEDeviceServices" -> {
                params?.let {
                    try {
                        val json = JSONObject(it)
                        val deviceId = json.getString("deviceId")
                        if (deviceId.isEmpty()) {
                            sendFailCallback(
                                callback,
                                QXBleErrorCode.DEVICE_NOT_FOUND,
                                "设备ID（MAC地址）不能为空"
                            )
                        } else {
                            getBLEDeviceServices(it, callback)
                        }
                    } catch (e: Exception) {
                        callback?.onError(QXBridgeError.invalidParams("参数解析失败: ${e.message}"))
                    }
                }
                true
            }
            // 获取服务下的特征值列表
            "getBLEDeviceCharacteristics" ->{
                params?.let {
                    try {
                        val json = JSONObject(it)
                        val deviceId = json.getString("deviceId")
                        if (deviceId.isEmpty()) {
                            sendFailCallback(
                                callback,
                                QXBleErrorCode.DEVICE_NOT_FOUND,
                                "设备ID（MAC地址）不能为空"
                            )
                        } else {
                            getDeviceCharacteristics(it, callback)
                        }
                    } catch (e: Exception) {
                        callback?.onError(QXBridgeError.invalidParams("参数解析失败: ${e.message}"))
                    }
                }
                true
            }
            // 断开蓝牙设备连接
            "closeBLEConnection" -> {
                params?.let {
                    try {
                        disconnectBle(it, callback)
                    } catch (e: Exception) {
                        callback?.onError(QXBridgeError.invalidParams("参数解析失败: ${e.message}"))
                    }
                }
                true
            }
            // 向特征值写入数据
            "writeBLECharacteristicValue" -> {
                params?.let {
                    try {
                        sendBleData(it, callback)
                    } catch (e: Exception) {
                        callback?.onError(QXBridgeError.invalidParams("参数解析失败: ${e.message}"))
                    }
                }
                true
            }
            // 请求更大的MTU
            "requestBLEMtu" -> {
                params?.let {
                    try {
                        val json = JSONObject(it)
                        val deviceId = json.getString("deviceId")
                        val mtu = json.optInt("mtu", 255)
                        requestMtu(deviceId, mtu, callback)
                    } catch (e: Exception) {
                        callback?.onError(QXBridgeError.invalidParams("参数解析失败: ${e.message}"))
                    }
                }
                true
            }
            // 开启/关闭特征值通知
            "notifyBLECharacteristicValueChange" -> {
                try {
                    notifyBLECharacteristicValueChange(params.orEmpty(), callback, webView)
                } catch (e: SecurityException) {
                    sendFailCallback(callback, QXBleErrorCode.PERMISSION_DENIED, "缺少蓝牙连接权限")
                } catch (e: Exception) {
                    sendFailCallback(callback, QXBleErrorCode.UNKNOWN_ERROR, "解析参数/调用方法异常：${e.message}")
                }
                true
            }
            // 请求蓝牙权限
            "requestBluetoothPermission" -> {
                requestBluetoothPermission(callback)
                true
            }
            // 检查蓝牙权限状态
            "checkBluetoothPermission" -> {
                checkBluetoothPermission(callback)
                true
            }
            // 关闭蓝牙适配器
            "closeBluetoothAdapter" -> {
                closeBluetoothAdapter(callback)
                true
            }
            // 获取蓝牙适配器状态
            "getBluetoothAdapterState" -> {
                getBluetoothAdapterState(callback)
                true
            }
            // 获取已发现的蓝牙设备
            "getBluetoothDevices" -> {
                getBluetoothDevices(callback)
                true
            }
            else -> false
        }
    }

    private fun initBle(callback: IBridgeCallback?, allowRetry: Boolean = true) {
        val activity = currentActivity?.get() ?: run {
            sendFailCallback(callback, QXBleErrorCode.PERIPHERAL_NIL, "当前Activity为空")
            return
        }
        if (checkBlePermissions(activity)) {
            if (ble != null) {
                sendSuccessCallback(callback, null, "蓝牙已初始化")
                checkBluetoothEnable(activity)
                return
            }
            // 配置蓝牙参数
            val options = Options().apply {
                setBleWrapperCallback(NotificationEvents)
                logBleEnable = true                    // 开启日志输出，便于调试
                throwBleException = true               // 抛出异常而非静默失败
                autoConnect = false                    // 禁用自动重连（由上层控制）
                connectFailedRetryCount = 0            // 关闭库内重试，统一由 connectBle 重试，避免两边同时重连误报 2030
                connectTimeout = 10000L                // 连接超时时间（10秒）
                scanPeriod = 12000L                    // 扫描周期（12秒）
                /*if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    scanFilter = buildScanFilter()
                }*/
                // 默认服务UUID（可被具体操作覆盖）
                uuidService = UUID.fromString("0000ff00-0000-1000-8000-00805f9b34fb")
                uuidWriteCha = UUID.fromString("0000ff01-0000-1000-8000-00805f9b34fb")
                uuidNotifyCha = UUID.fromString("0000ff02-0000-1000-8000-00805f9b34fb")
            }
            ble = Ble.create(activity.applicationContext, options, object : Ble.InitCallback {
                override fun success() {
                    sendSuccessCallback(callback, null, "蓝牙初始化成功")
                    checkBluetoothEnable(activity)
                }
                override fun failed(failedCode: Int) {
                    Log.w(NAME, "蓝牙初始化失败 failedCode=$failedCode, allowRetry=$allowRetry")
                    if (failedCode == 2001) {
                        ble = Ble.getInstance()
                        sendSuccessCallback(callback, null, "蓝牙已初始化")
                        checkBluetoothEnable(activity)
                        return
                    }
                    if (allowRetry && failedCode != 2005) {
                        runCatching { ble?.released() }
                        ble = null
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            initBle(callback, allowRetry = false)
                        }, INIT_RETRY_DELAY_MS)
                        return
                    }
                    val message = when (failedCode) {
                        2005 -> "设备不支持BLE"
                        2007 -> "蓝牙适配器不可用，请确认系统蓝牙已开启"
                        else -> "蓝牙初始化失败: $failedCode"
                    }
                    sendFailCallback(callback, QXBleErrorCode.UNKNOWN_ERROR, message)
                }
            })
        } else {
            val hasRequestedBefore = hasRequestedBlePermissions(activity)
            if (hasRequestedBefore) {
                sendBluetoothPermissionDenied(
                    callback,
                    "蓝牙权限被拒绝，请前往设置开启",
                    getBlePermissions().toList()
                )
            } else {
                requestBlePermissions(activity, callback, initAfterGranted = true)
                Toast.makeText(activity, "请授予APP蓝牙权限", Toast.LENGTH_SHORT).show()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.LOLLIPOP)
    private fun buildScanFilter(): ScanFilter {
        return ScanFilter.Builder().apply {
            setServiceUuid(ParcelUuid.fromString(UuidUtils.uuid16To128("180A")))
        }.build()
    }

    private fun startBleScan(jsonParams: JSONObject, webView: IBridgeWebView?, callback: IBridgeCallback?) {
        val bleInstance = ble ?: run {
            sendFailCallback(callback, QXBleErrorCode.PERIPHERAL_NIL, "蓝牙未初始化")
            return
        }
        // 清空之前的扫描结果，确保每次扫描都是全新的
        scannedDevices.clear()
        scannedDevicesInfo.clear()
        systemKnownDevicesInfo.clear()
        includeSystemKnownDevices(bleInstance, webView)
        bleInstance.startScan(object : BleScanCallback<BleDevice>() {
            /**
             * 扫描到设备回调
             *
             * @param device 扫描到的BLE设备
             * @param rssi 信号强度（负数，越接近0信号越强）
             * @param scanRecord 原始广播数据
             */
            override fun onLeScan(device: BleDevice, rssi: Int, scanRecord: ByteArray?) {
                // 设备去重：根据MAC地址判断是否已存在
                if (!scannedDevices.any { d -> d.bleAddress == device.bleAddress }) {
                    scannedDevices.add(device)
                    scannedDevicesInfo.add(BluetoothDeviceInfo(device, rssi, scanRecord))

                    // 发送设备发现事件到JS
                    sendBleEvent(
                        webView,
                        QXBLEventType.ON_BLUETOOTH_DEVICE_FOUND,
                        JSONObject().apply {
                            put("name", device.bleName ?: "")      // 设备名称（可能为空）
                            put("RSSI", rssi)                      // 信号强度
                            put("deviceId", device.bleAddress)     // MAC地址（Android唯一标识）
                        }
                    )
                }
            }

            override fun onStop() {
                sendSuccessCallback(
                    callback,
                    JSONObject().apply { put("deviceCount", scannedDevices.size) },
                    "扫描结束，共发现${scannedDevices.size}台设备"
                )
            }

            override fun onScanFailed(errorCode: Int) {
                sendFailCallback(
                    callback,
                    QXBleErrorCode.SCAN_NOT_AVAILABLE,
                    "扫描失败: $errorCode"
                )
            }
        })
        callback?.onSuccess(JSONObject().apply { put("errMsg", "startBluetoothDevicesDiscovery:ok") })
    }

    private fun includeSystemKnownDevices(bleInstance: Ble<BleDevice>, webView: IBridgeWebView?) {
        val activity = currentActivity?.get() ?: return
        val bluetoothManager = activity.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        if (!hasConnectPermission(activity)) {
            return
        }

        fun appendDevice(bluetoothDevice: android.bluetooth.BluetoothDevice, isSystemConnected: Boolean, isBonded: Boolean) {
            val deviceId = bluetoothDevice.address ?: return
            val deviceName = runCatching { bluetoothDevice.name }.getOrNull().orEmpty()
            val bleDevice = bleInstance.getBleDevice(bluetoothDevice)
            if (isSystemConnected && bleDevice != null && scannedDevices.none { it.bleAddress == deviceId }) {
                scannedDevices.add(bleDevice)
                scannedDevicesInfo.add(BluetoothDeviceInfo(bleDevice, 0, null))
            }

            val knownDevice = SystemBluetoothDeviceInfo(
                deviceId = deviceId,
                name = bleDevice?.bleName ?: deviceName,
                isSystemConnected = isSystemConnected,
                isBonded = isBonded
            )
            val knownIndex = systemKnownDevicesInfo.indexOfFirst { it.deviceId == deviceId }
            val previousKnownDevice = systemKnownDevicesInfo.getOrNull(knownIndex)
            if (knownIndex >= 0) {
                systemKnownDevicesInfo[knownIndex] = previousKnownDevice!!.copy(
                    name = knownDevice.name.ifBlank { previousKnownDevice.name },
                    isSystemConnected = previousKnownDevice.isSystemConnected || knownDevice.isSystemConnected,
                    isBonded = previousKnownDevice.isBonded || knownDevice.isBonded
                )
            } else {
                systemKnownDevicesInfo.add(knownDevice)
            }

            val mergedKnownDevice = systemKnownDevicesInfo.first { it.deviceId == deviceId }
            if (!mergedKnownDevice.isSystemConnected && mergedKnownDevice.isBonded) {
                Log.d(NAME, "跳过仅系统已配对但未GATT连接的设备展示：$deviceId")
                return
            }
            if (previousKnownDevice?.isSystemConnected == true) {
                return
            }
            sendBleEvent(
                webView,
                QXBLEventType.ON_BLUETOOTH_DEVICE_FOUND,
                JSONObject().apply {
                    put("name", mergedKnownDevice.name)
                    put("RSSI", mergedKnownDevice.rssi)
                    put("deviceId", mergedKnownDevice.deviceId)
                    put("isSystemConnected", mergedKnownDevice.isSystemConnected)
                    put("isBonded", mergedKnownDevice.isBonded)
                }
            )
        }

        runCatching {
            bluetoothManager.getConnectedDevices(BluetoothProfile.GATT)
        }.getOrDefault(emptyList()).forEach { bluetoothDevice ->
            appendDevice(bluetoothDevice, isSystemConnected = true, isBonded = bluetoothDevice.bondState == android.bluetooth.BluetoothDevice.BOND_BONDED)
        }

        runCatching {
            BluetoothAdapter.getDefaultAdapter()?.bondedDevices.orEmpty()
        }.getOrDefault(emptySet()).forEach { bluetoothDevice ->
            appendDevice(bluetoothDevice, isSystemConnected = false, isBonded = true)
        }
    }

    /**
     * 停止扫描
     */
    private fun stopBleScan(callback: IBridgeCallback?) {
        ble?.stopScan()
        sendSuccessCallback(callback, null, "已停止扫描")
    }

    /**
     * 连接设备
     */
    private fun connectBle(params: String, webView: IBridgeWebView?, callback: IBridgeCallback?) {
        val json = JSONObject(params)
        val deviceId = json.getString("deviceId")
        val activity = currentActivity?.get() ?: run {
            sendFailCallback(callback, QXBleErrorCode.PERIPHERAL_NIL, "当前Activity为空")
            return
        }
        val bluetoothAdapter = BluetoothAdapter.getDefaultAdapter()
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
            sendFailCallback(callback, QXBleErrorCode.NOT_AVAILABLE, "系统蓝牙未开启")
            checkBluetoothEnable(activity)
            return
        }

        val device = scannedDevices.firstOrNull { it.bleAddress == deviceId }
            ?: ble?.getBleDevice(deviceId)
        val systemKnownDevice = systemKnownDevicesInfo.firstOrNull { it.deviceId == deviceId }
        val requiresLiveScanBeforeConnect =
            systemKnownDevice?.isBonded == true &&
                !systemKnownDevice.isSystemConnected &&
                scannedDevices.none { it.bleAddress == deviceId }

        val connectedDevice = ble?.connectedDevices?.firstOrNull { it.bleAddress == deviceId }
        if (connectedDevice?.isConnected == true) {
            sendSuccessCallback(
                callback,
                JSONObject().apply {
                    put("deviceId", connectedDevice.bleAddress)
                    put("name", connectedDevice.bleName ?: "未知设备")
                },
                "设备已连接"
            )
            return
        }

        ble?.stopScan()

        fun clearStaleConnection(address: String, targetDevice: BleDevice?) {
            targetDevice?.let {
                runCatching { ble?.disconnect(targetDevice) }
            }
            runCatching { getBluetoothGatt(address)?.close() }
            runCatching { ble?.refreshDeviceCache(address) }
        }

        fun doConnect(targetDevice: BleDevice?, attempt: Int) {
            val connectCallback = object : BleConnectCallback<BleDevice>() {
                override fun onServicesDiscovered(device: BleDevice, gatt: BluetoothGatt) {
                    super.onServicesDiscovered(device, gatt)
                }
                override fun onConnectionChanged(device: BleDevice) {
                    if (device.isDisconnected) {
                        NotificationEvents.writes.failed(device.bleAddress, NOTIFY_DISCONNECTED)
                    }
                    sendBleEvent(
                        webView,
                        QXBLEventType.ON_BLE_CONNECTION_STATE_CHANGE,
                        JSONObject().apply {
                            put("isConnected", device.isConnected)
                            put("deviceId", device.bleAddress)
                            put("name", device.bleName)
                        }
                    )
                }

                override fun onConnectFailed(device: BleDevice, errorCode: Int) {
                    Log.w(NAME, "连接失败 attempt=$attempt, errorCode=$errorCode, deviceId=${device.bleAddress}")
                    if (canRetryBleConnect(attempt, errorCode)) {
                        clearStaleConnection(device.bleAddress, device)
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            doConnect(device, attempt + 1)
                        }, CONNECT_RETRY_DELAY_MS)
                        return
                    }
                    sendFailCallback(callback, QXBleErrorCode.CONNECT_TIMEOUT, "连接失败: $errorCode")
                }

                override fun onReady(device: BleDevice) {
                    super.onReady(device)
                    sendSuccessCallback(
                        callback,
                        JSONObject().apply {
                            put("deviceId", device.bleAddress)
                            put("name", device.bleName ?: "未知设备")
                        },
                        "设备连接成功"
                    )
                    Log.d(NAME, "设备连接成功")
                }
            }
            if (targetDevice != null) {
                ble?.connect(targetDevice, connectCallback)
            } else {
                Log.d(NAME, "扫描列表未命中，尝试通过MAC地址直连设备：$deviceId")
                ble?.connect(deviceId, connectCallback)
            }
        }

        fun connectResolvedDevice(targetDevice: BleDevice?) {
            clearStaleConnection(deviceId, targetDevice)
            doConnect(targetDevice, 1)
        }

        if (requiresLiveScanBeforeConnect) {
            scanLiveDeviceBeforeConnect(deviceId, callback) { liveDevice ->
                connectResolvedDevice(liveDevice)
            }
            return
        }

        connectResolvedDevice(device)
    }

    private fun scanLiveDeviceBeforeConnect(
        deviceId: String,
        callback: IBridgeCallback?,
        onFound: (BleDevice) -> Unit
    ) {
        val bleInstance = ble ?: run {
            sendFailCallback(callback, QXBleErrorCode.PERIPHERAL_NIL, "蓝牙未初始化")
            return
        }
        var finished = false
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        lateinit var timeoutRunnable: Runnable
        lateinit var scanCallback: BleScanCallback<BleDevice>

        fun finishWithDevice(device: BleDevice) {
            if (finished) return
            finished = true
            handler.removeCallbacks(timeoutRunnable)
            runCatching { bleInstance.stopScan() }
            if (scannedDevices.none { it.bleAddress == device.bleAddress }) {
                scannedDevices.add(device)
                scannedDevicesInfo.add(BluetoothDeviceInfo(device, 0, null))
            }
            Log.d(NAME, "系统已知设备实时扫描命中，准备连接：$deviceId")
            onFound(device)
        }

        fun finishWithTimeout() {
            if (finished) return
            finished = true
            runCatching { bleInstance.stopScan() }
            sendFailCallback(
                callback,
                QXBleErrorCode.CONNECT_TIMEOUT,
                "设备当前未广播或不可连接，请确认设备未被系统蓝牙占用后重试"
            )
        }

        timeoutRunnable = Runnable { finishWithTimeout() }
        scanCallback = object : BleScanCallback<BleDevice>() {
            override fun onLeScan(device: BleDevice, rssi: Int, scanRecord: ByteArray?) {
                if (device.bleAddress == deviceId) {
                    finishWithDevice(device)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                if (finished) return
                finished = true
                handler.removeCallbacks(timeoutRunnable)
                runCatching { bleInstance.stopScan() }
                sendFailCallback(callback, QXBleErrorCode.SCAN_NOT_AVAILABLE, "连接前扫描失败: $errorCode")
            }
        }

        Log.d(NAME, "系统已知设备连接前先扫描实时广播：$deviceId")
        bleInstance.startScan(scanCallback, SYSTEM_KNOWN_CONNECT_SCAN_TIMEOUT_MS)
        handler.postDelayed(timeoutRunnable, SYSTEM_KNOWN_CONNECT_SCAN_TIMEOUT_MS + 500L)
    }

    /**
     * 获取BLE设备的所有服务
     * @param params JSON参数：{"deviceId":"设备MAC地址"}
     */
    private fun getBLEDeviceServices(params: String, callback: IBridgeCallback?) {
        try {
            val jsonParams = JSONObject(params)
            val deviceId = jsonParams.getString("deviceId").trim()
            val bleClass = Ble::class.java
            val bleRequestImplField = bleClass.getDeclaredField("bleRequestImpl")
            bleRequestImplField.isAccessible = true
            val bleRequestImpl = bleRequestImplField.get(ble) as? BleRequestImpl<*> ?: run {
                sendFailCallback(
                    callback,
                    QXBleErrorCode.UNKNOWN_ERROR,
                    "反射获取BleRequestImpl失败，无法获取服务"
                )
                return
            }
            // 获取Gatt实例
            val gatt = bleRequestImpl.getBluetoothGatt(deviceId) ?: run {
                sendFailCallback(
                    callback,
                    QXBleErrorCode.PERIPHERAL_NIL,
                    "设备[$deviceId]的Gatt实例为空，服务获取失败"
                )
                return
            }
            if (gatt.services.isEmpty()) {
                Log.d(NAME, "设备[$deviceId]未发现服务，主动触发服务发现")
                val activity = currentActivity?.get() ?: run {
                    sendFailCallback(callback, QXBleErrorCode.PERIPHERAL_NIL, "当前Activity为空")
                    return
                }
                if (!hasConnectPermission(activity)) {
                    sendFailCallback(
                        callback,
                        QXBleErrorCode.PERMISSION_DENIED,
                        "缺少蓝牙连接权限，无法发现服务"
                    )
                    return
                }
                gatt.discoverServices()
                // 延迟1秒后重新获取服务（服务发现需要时间）
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    getServicesAfterDiscovery(gatt, deviceId, callback)
                }, 1000)
                return
            }
            getServicesAfterDiscovery(gatt, deviceId, callback)
        } catch (e: Exception){
            // JSON解析异常
            sendFailCallback(
                callback,
                QXBleErrorCode.UNKNOWN_ERROR,
                "获取服务失败${e.message}"
            )
        }
    }

    /**
     * 服务发现后（主动/被动），格式化并返回服务数据
     */
    private fun getServicesAfterDiscovery(gatt: BluetoothGatt, deviceId: String, callback: IBridgeCallback?) {
        // 格式化服务数据
        val servicesArray = JSONArray()
        gatt.services.forEach { service ->
            val serviceJson = JSONObject().apply {
                put("serviceId", service.uuid.toString())
                put("isPrimary", service.type == BluetoothGattService.SERVICE_TYPE_PRIMARY)
            }
            servicesArray.put(serviceJson)
        }

        val resultData = JSONObject().apply {
            put("services", servicesArray)
        }
        sendSuccessCallback(
            callback,
            resultData,
            "发现服务成功，共${gatt.services.size}个服务"
        )
        // Log.d(NAME, resultData.toString(2))
    }

    /**
     * 获取设备特征
     */
    private fun getDeviceCharacteristics(params: String, callback: IBridgeCallback?) {
        val json = JSONObject(params)
        val address = json.getString("deviceId").trim()
        val connectedDevices = ble?.connectedDevices ?: emptyList()
        val targetDevice = connectedDevices.find { it.bleAddress == address } ?: run {
            sendFailCallback(callback, QXBleErrorCode.DEVICE_NOT_FOUND, "未找到设备：$address")
            return
        }
        try {
            // 反射获取Gatt
            val bleClass = Ble::class.java
            val bleRequestImplField = bleClass.getDeclaredField("bleRequestImpl")
            bleRequestImplField.isAccessible = true
            val bleRequestImpl = bleRequestImplField.get(ble) as? BleRequestImpl<*> ?: run {
                sendFailCallback(callback, QXBleErrorCode.UNKNOWN_ERROR, "反射获取bleRequestImpl失败")
                return
            }
            val gatt = bleRequestImpl.getBluetoothGatt(targetDevice.bleAddress) ?: run {
                sendFailCallback(callback, QXBleErrorCode.PERIPHERAL_NIL, "Gatt实例为空")
                return
            }
            // 格式化特征数据
            val characteristicsJson = formatGattCharacteristics(gatt.services)
            sendSuccessCallback(
                callback,
                JSONObject().apply {
                    put("characteristics", characteristicsJson)
                },
                "获取特征成功，共${characteristicsJson.length()}个特征"
            )
        } catch (e: Exception) {
            sendFailCallback(callback, QXBleErrorCode.UNKNOWN_ERROR, "异常：${e.message}")
            e.printStackTrace()
        }
    }

    /**
     * 断开连接
     */
    private fun disconnectBle(params: String, callback: IBridgeCallback?) {
        val json = JSONObject(params)
        val address = json.getString("deviceId")
        val targetDevice = ble?.connectedDevices?.find { it.bleAddress == address } ?: run {
            sendFailCallback(callback, QXBleErrorCode.DEVICE_NOT_FOUND, "设备未连接")
            return
        }
        ble?.disconnect(targetDevice)
        sendSuccessCallback(callback, null, "已断开连接")
    }


    private fun sendBleData(params: String, callback: IBridgeCallback?) {
        try {
            val parsedData = try {
                BleDataParser.parseData(params)
            } catch (e: IllegalArgumentException) {
                sendFailCallback(
                    callback,
                    QXBleErrorCode.UNKNOWN_ERROR,
                    e.message ?: "参数解析失败"
                )
                return
            }

            val targetDevice = ble?.connectedDevices?.find { it.bleAddress == parsedData.deviceId } ?: run {
                sendFailCallback(callback, QXBleErrorCode.NO_CONNECTION, "当前连接已断开")
                return
            }

            Log.w(NAME, """
                开始写入蓝牙数据：
                - serviceId: ${parsedData.serviceId}
                - characteristicId: ${parsedData.characteristicId}
                - 数据长度: ${parsedData.data.size}字节
                - 数据: ${ByteUtils.bytes2HexStr(parsedData.data)}
            """.trimIndent())

            ble?.writeByUuid(
                targetDevice,
                parsedData.data,
                UUID.fromString(parsedData.serviceId),
                UUID.fromString(parsedData.characteristicId),
                object : BleWriteCallback<BleDevice>() {

                    override fun onWriteSuccess(device: BleDevice, characteristic: BluetoothGattCharacteristic) {
                        Log.w(NAME, "写入成功")
                        sendSuccessCallback(
                            callback,
                            JSONObject().apply {
                                put("characteristicId", characteristic.uuid.toString())
                                put("value", characteristic.value?.let {
                                    ByteUtils.bytes2HexStr(characteristic.value)
                                } ?: "")
                            },
                            "写入特征值成功"
                        )
                    }

                    override fun onWriteFailed(device: BleDevice, failedCode: Int) {
                        super.onWriteFailed(device, failedCode)
                        Log.w(NAME, "写入失败，错误码：$failedCode")
                        sendFailCallback(
                            callback,
                            QXBleErrorCode.SYSTEM_ERROR,
                            "数据发送失败: 错误码=$failedCode"
                        )
                    }
                }
            )
        } catch (e: Exception) {
            val errorMsg = "蓝牙数据发送异常：${e.message ?: "未知错误"}"
            Log.e(NAME, errorMsg, e)
            sendFailCallback(
                callback,
                QXBleErrorCode.UNKNOWN_ERROR,
                errorMsg
            )
        }
    }

    // Android-BLE 是进程单例。通过其全局回调收数据，避免 enableNotifyByUuid 再写一次描述符。
    private object NotificationEvents : BleWrapperCallback<BleDevice>() {
        val writes = BleNotificationWrites<BluetoothGattDescriptor>()
        val listeners = Collections.synchronizedMap(
            WeakHashMap<BluetoothGattCharacteristic, WeakReference<IBridgeWebView>>()
        )

        override fun onChanged(device: BleDevice?, characteristic: BluetoothGattCharacteristic?) {
            if (characteristic == null || device == null) return
            val webView = listeners[characteristic]?.get() ?: return
            dispatchValue(webView, device, characteristic)
        }

        fun dispatchValue(webView: IBridgeWebView, device: BleDevice, characteristic: BluetoothGattCharacteristic) {
            sendBleEvent(webView, QXBLEventType.ON_BLE_CHARACTERISTIC_VALUE_CHANGE, JSONObject().apply {
                put("deviceId", device.bleAddress)
                put("value", ByteUtils.bytes2HexStr(characteristic.value))
                put("characteristicId", characteristic.uuid.toString())
            })
        }

        override fun onDescWriteSuccess(device: BleDevice?, descriptor: BluetoothGattDescriptor?) {
            if (device != null && descriptor != null) writes.succeeded(device.bleAddress, descriptor)
        }

        override fun onDescWriteFailed(device: BleDevice?, failedCode: Int) {
            if (device != null) writes.failed(device.bleAddress, failedCode)
        }

        override fun onNotifyFailed(device: BleDevice?, failedCode: Int) {
            if (device != null) writes.failed(device.bleAddress, failedCode)
        }
    }

    private fun hasConnectPermission(activity: Activity): Boolean =
        ActivityCompat.checkSelfPermission(activity, bleConnectPermission(Build.VERSION.SDK_INT)) ==
            PackageManager.PERMISSION_GRANTED

    private fun notifyBLECharacteristicValueChange(params: String, callback: IBridgeCallback?, webView: IBridgeWebView?) {
        val json = JSONObject(params)
        val deviceId = json.getString("deviceId")
        val serviceId = UUID.fromString(json.getString("serviceId"))
        val characteristicId = UUID.fromString(json.getString("characteristicId"))
        val enable = json.getBoolean("enable")
        val activity = currentActivity?.get()
            ?: return sendFailCallback(callback, QXBleErrorCode.PERIPHERAL_NIL, "当前Activity为空")
        if (!hasConnectPermission(activity)) {
            return sendFailCallback(callback, QXBleErrorCode.PERMISSION_DENIED, "缺少蓝牙连接权限")
        }
        val instance = ble
        val device = instance?.connectedDevices?.firstOrNull { it.bleAddress == deviceId }
            ?: return sendFailCallback(callback, QXBleErrorCode.DEVICE_NOT_FOUND, "设备未连接")

        fun notifySuccess() {
            sendSuccessCallback(callback, JSONObject().apply {
                put("deviceId", deviceId)
                put("serviceId", json.getString("serviceId"))
                put("characteristicId", json.getString("characteristicId"))
                put("enabled", enable)
            }, if (enable) "通知已启用" else "通知已关闭")
        }

        // 兼容旧调用方指定的库模式，以及已由宿主自行初始化的 BLE 单例。
        val hasGlobalListener = Ble.options().bleWrapperCallback === NotificationEvents
        if (!json.optBoolean("gatt", true) || !hasGlobalListener) {
            if (NotificationEvents.writes.isPending(deviceId)) {
                return sendFailCallback(callback, QXBleErrorCode.SYSTEM_ERROR, "正在设置蓝牙通知，请稍后重试")
            }
            // 有全局回调时两条路径共用同一监听表，避免切换模式后旧监听仍向网页发送数据。
            val sharedCharacteristic = if (hasGlobalListener) {
                getBluetoothGatt(deviceId)?.getService(serviceId)?.getCharacteristic(characteristicId)
            } else null
            val forwardDirectly = sharedCharacteristic == null
            val target = WeakReference(webView)
            instance.enableNotifyByUuid(device, enable, serviceId, characteristicId, object : BleNotifyCallback<BleDevice>() {
                override fun onChanged(source: BleDevice?, characteristic: BluetoothGattCharacteristic?) {
                    if (!forwardDirectly || !enable) return
                    if (source?.bleAddress != deviceId || characteristic?.uuid != characteristicId) return
                    NotificationEvents.dispatchValue(target.get() ?: return, source, characteristic)
                }
            })
            if (sharedCharacteristic != null) {
                if (enable && webView != null) {
                    NotificationEvents.listeners[sharedCharacteristic] = WeakReference(webView)
                } else {
                    NotificationEvents.listeners.remove(sharedCharacteristic)
                }
            }
            return notifySuccess()
        }

        val gatt = getBluetoothGatt(deviceId)
            ?: return sendFailCallback(callback, QXBleErrorCode.NO_CONNECTION, "蓝牙连接已断开")
        val service = gatt.getService(serviceId)
            ?: return sendFailCallback(callback, QXBleErrorCode.NO_SERVICE, "未找到通知服务")
        val characteristic = service.getCharacteristic(characteristicId)
            ?: return sendFailCallback(callback, QXBleErrorCode.NO_CHARACTERISTIC, "未找到通知特征")
        val descriptor = characteristic.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
            ?: return sendFailCallback(callback, QXBleErrorCode.NO_CHARACTERISTIC, "未找到通知配置描述符 CCCD")
        val value = when {
            !enable -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0 ->
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            characteristic.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0 ->
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            else -> return sendFailCallback(callback, QXBleErrorCode.PROPERTY_NOT_SUPPORT, "特征不支持通知或指示")
        }

        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val listeners = NotificationEvents.listeners
        val previous = listeners[characteristic]
        val timeoutToken = Any()
        val request = NotificationEvents.writes.begin(deviceId, descriptor) { status ->
            handler.removeCallbacksAndMessages(timeoutToken)
            if (status == BluetoothGatt.GATT_SUCCESS) {
                if (!enable) listeners.remove(characteristic)
                notifySuccess()
            } else {
                if (previous == null || status == NOTIFY_DISCONNECTED) {
                    listeners.remove(characteristic)
                } else {
                    listeners[characteristic] = previous
                }
                if (status != NOTIFY_DISCONNECTED) {
                    runCatching { gatt.setCharacteristicNotification(characteristic, previous != null) }
                }
                when (status) {
                    NOTIFY_DISCONNECTED -> sendFailCallback(callback, QXBleErrorCode.NO_CONNECTION, "设置通知时蓝牙已断开")
                    NOTIFY_TIMEOUT -> sendFailCallback(callback, QXBleErrorCode.OPERATE_TIME_OUT, "CCCD 写入超时")
                    NOTIFY_DENIED -> sendFailCallback(callback, QXBleErrorCode.PERMISSION_DENIED, "缺少蓝牙连接权限")
                    NOTIFY_LOCAL_FAILURE -> sendFailCallback(callback, QXBleErrorCode.SYSTEM_ERROR, "设置本地蓝牙通知失败")
                    NOTIFY_REJECTED -> sendFailCallback(callback, QXBleErrorCode.SYSTEM_ERROR, "CCCD 写入请求未被系统受理")
                    else -> sendFailCallback(callback, QXBleErrorCode.SYSTEM_ERROR, "CCCD 写入失败，状态码=$status")
                }
            }
        } ?: return sendFailCallback(callback, QXBleErrorCode.SYSTEM_ERROR, "正在设置蓝牙通知，请稍后重试")

        handler.postAtTime({ request.timeout(NOTIFY_TIMEOUT) }, timeoutToken, android.os.SystemClock.uptimeMillis() + 5000L)
        try {
            if (!gatt.setCharacteristicNotification(characteristic, enable)) {
                return request.finish(NOTIFY_LOCAL_FAILURE)
            }
            if (enable && webView != null) listeners[characteristic] = WeakReference(webView)
            // 请求被受理后继续等待 onDescWriteSuccess / onDescWriteFailed。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val status = gatt.writeDescriptor(descriptor, value)
                if (status != android.bluetooth.BluetoothStatusCodes.SUCCESS) request.finish(status)
            } else {
                @Suppress("DEPRECATION")
                descriptor.value = value
                @Suppress("DEPRECATION")
                if (!gatt.writeDescriptor(descriptor)) request.finish(NOTIFY_REJECTED)
            }
        } catch (e: SecurityException) {
            request.finish(NOTIFY_DENIED)
        } catch (e: Exception) {
            Log.w(NAME, "设置蓝牙通知异常", e)
            request.finish(NOTIFY_REJECTED)
        }
    }

    /**
     * 通过反射获取 BluetoothGatt 实例
     * @param deviceMac 设备MAC地址
     * @return BluetoothGatt实例，失败返回null
     */
    private fun getBluetoothGatt(deviceMac: String): BluetoothGatt? {
        return try {
            val bleClass = Ble::class.java
            val bleRequestImplField = bleClass.getDeclaredField("bleRequestImpl")
            bleRequestImplField.isAccessible = true
            val bleRequestImpl = bleRequestImplField.get(ble) as? BleRequestImpl<*>
            bleRequestImpl?.getBluetoothGatt(deviceMac)
        } catch (e: Exception) {
            Log.e(NAME, "反射获取BluetoothGatt失败: ${e.message}")
            null
        }
    }

    private fun closeBluetoothAdapter(callback: IBridgeCallback?) {
        try {
            // 停止扫描
            ble?.stopScan()
            // 断开所有连接的设备
            ble?.connectedDevices?.forEach { device ->
                NotificationEvents.writes.failed(device.bleAddress, NOTIFY_DISCONNECTED)
                ble?.disconnect(device)
            }
            // 清空扫描到的设备列表
            scannedDevices.clear()
            scannedDevicesInfo.clear()
            systemKnownDevicesInfo.clear()
            NotificationEvents.listeners.clear()
            // 释放蓝牙资源
            ble?.released()
            ble = null
            sendSuccessCallback(
                callback,
                null,
                "蓝牙适配器已关闭"
            )
            Log.d(NAME, "蓝牙适配器已关闭，所有连接已断开，资源已释放")

        } catch (e: Exception) {
            sendFailCallback(
                callback,
                QXBleErrorCode.UNKNOWN_ERROR,
                "关闭蓝牙适配器失败：${e.message}"
            )
            Log.e(NAME, "关闭蓝牙适配器异常", e)
        }
    }

    private fun getBluetoothAdapterState(callback: IBridgeCallback?) {
        try {
            val activity = currentActivity?.get() ?: run {
                sendFailCallback(callback, QXBleErrorCode.SYSTEM_ERROR, "当前Activity为空")
                return
            }
            val bluetoothAdapter = BluetoothAdapter.getDefaultAdapter()
            // 检查设备是否支持蓝牙
            if (bluetoothAdapter == null) {
                sendFailCallback(callback, QXBleErrorCode.SYSTEM_NOT_SUPPORT, "设备不支持蓝牙")
                return
            }
            // 检查蓝牙权限
            val hasPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                        ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            } else {
                ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH) == PackageManager.PERMISSION_GRANTED &&
                        ContextCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_ADMIN) == PackageManager.PERMISSION_GRANTED
            }
            if (!hasPermissions) {
                sendBluetoothPermissionDenied(
                    callback,
                    "蓝牙权限未授权，请先授权",
                    getBlePermissions().toList(),
                    isNotDetermined = true
                )
                return
            }
            // 获取蓝牙状态
            val isEnabled = bluetoothAdapter.isEnabled
            val isDiscovering = try {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                    ActivityCompat.checkSelfPermission(activity, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                ) {
                    bluetoothAdapter.isDiscovering
                } else {
                    false
                }
            } catch (e: SecurityException) {
                false
            }
            // 检查BLE是否初始化
            val isBleInitialized = ble != null
            // 根据状态返回相应的错误码
            when {
                !isEnabled -> {
                    sendFailCallback(callback, QXBleErrorCode.NOT_AVAILABLE, "当前蓝牙适配器不可用")
                    return
                }
                !isBleInitialized -> {
                    sendFailCallback(callback, QXBleErrorCode.NOT_INIT, "未初始化蓝牙适配器")
                    return
                }
                else -> {
                    // 成功情况：返回标准的 uni-app 格式
                    val stateData = JSONObject().apply {
                        put("available", true)
                        put("discovering", isDiscovering)
                    }
                    sendSuccessCallback(callback, stateData, "获取蓝牙适配器状态成功")
                }
            }
            Log.d(NAME, "蓝牙适配器状态: available=$isEnabled, discovering=$isDiscovering, bleInitialized=$isBleInitialized")
        } catch (e: Exception) {
            sendFailCallback(
                callback,
                QXBleErrorCode.SYSTEM_ERROR,
                "获取蓝牙适配器状态失败：${e.message}"
            )
            Log.e(NAME, "获取蓝牙适配器状态异常", e)
        }
    }

    private fun getBluetoothDevices(callback: IBridgeCallback?) {
        try {
            // 检查蓝牙是否初始化
            if (ble == null) {
                sendFailCallback(callback, QXBleErrorCode.NOT_INIT, "未初始化蓝牙适配器")
                return
            }
            systemKnownDevicesInfo.clear()
            ble?.let { includeSystemKnownDevices(it, null) }
            val devicesArray = JSONArray()
            val emittedDeviceIds = mutableSetOf<String>()
            // 添加已扫描到的设备
            scannedDevicesInfo.forEach { deviceInfo ->
                val device = deviceInfo.device
                val systemKnownDevice = systemKnownDevicesInfo.firstOrNull { it.deviceId == device.bleAddress }
                val deviceJson = JSONObject().apply {
                    put("name", device.bleName ?: "")
                    put("RSSI", deviceInfo.rssi)
                    put("deviceId", device.bleAddress)
                    put("isSystemConnected", systemKnownDevice?.isSystemConnected == true)
                    put("isBonded", systemKnownDevice?.isBonded == true)
                }
                devicesArray.put(deviceJson)
                emittedDeviceIds.add(device.bleAddress)
            }

            systemKnownDevicesInfo.forEach { deviceInfo ->
                if (!emittedDeviceIds.contains(deviceInfo.deviceId) && deviceInfo.isSystemConnected) {
                    val deviceJson = JSONObject().apply {
                        put("name", deviceInfo.name)
                        put("RSSI", deviceInfo.rssi)
                        put("deviceId", deviceInfo.deviceId)
                        put("isSystemConnected", deviceInfo.isSystemConnected)
                        put("isBonded", deviceInfo.isBonded)
                    }
                    devicesArray.put(deviceJson)
                    emittedDeviceIds.add(deviceInfo.deviceId)
                }
            }

            // 添加已连接的设备
            ble?.connectedDevices?.forEach { connectedDevice ->
                if (!emittedDeviceIds.contains(connectedDevice.bleAddress)) {
                    val systemKnownDevice = systemKnownDevicesInfo.firstOrNull { it.deviceId == connectedDevice.bleAddress }
                    val deviceJson = JSONObject().apply {
                        put("name", connectedDevice.bleName ?: "")
                        put("RSSI", 0) // 已连接设备没有实时 RSSI
                        put("deviceId", connectedDevice.bleAddress)
                        put("isSystemConnected", systemKnownDevice?.isSystemConnected == true)
                        put("isBonded", systemKnownDevice?.isBonded == true)
                    }
                    devicesArray.put(deviceJson)
                    emittedDeviceIds.add(connectedDevice.bleAddress)
                }
            }

            val resultData = JSONObject().apply {
                put("devices", devicesArray)
            }
            sendSuccessCallback(callback, resultData, "获取已发现设备成功")
            Log.d(NAME, "获取蓝牙设备成功，共${devicesArray.length()}个设备")
        } catch (e: Exception) {
            sendFailCallback(callback, QXBleErrorCode.SYSTEM_ERROR, "获取已发现设备失败：${e.message}")
            Log.e(NAME, "获取蓝牙设备异常", e)
        }
    }

    private fun checkBluetoothPermission(callback: IBridgeCallback?) {
        val activity = currentActivity?.get() ?: run {
            sendFailCallback(callback, QXBleErrorCode.PERIPHERAL_NIL, "当前Activity为空")
            return
        }

        val bluetoothAdapter = BluetoothAdapter.getDefaultAdapter()
        val requiredPermissions = getBlePermissions()
        val grantedPermissions = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
        }
        val deniedPermissions = requiredPermissions.filterNot(grantedPermissions::contains)
        val hasPermissions = deniedPermissions.isEmpty()
        val hasRequestedBefore = hasRequestedBlePermissions(activity)

        val authorization = when {
            hasPermissions -> 1
            hasRequestedBefore -> 2
            else -> 0
        }
        val authorizationDesc = when (authorization) {
            1 -> "authorized"
            2 -> "denied"
            else -> "notDetermined"
        }

        val permissionData = JSONObject().apply {
            put("authorization", authorization)
            put("authorizationDesc", authorizationDesc)
            put("isAuthorized", hasPermissions)
            put("isDenied", !hasPermissions && hasRequestedBefore)
            put("isNotDetermined", !hasPermissions && !hasRequestedBefore)
            put("isSupported", bluetoothAdapter != null)
            put("grantedPermissions", JSONArray(grantedPermissions))
            put("deniedPermissions", JSONArray(deniedPermissions))
        }

        sendSuccessCallback(callback, permissionData, "权限检查完成")
    }

    private fun sendBluetoothPermissionDenied(
        callback: IBridgeCallback?,
        message: String,
        deniedPermissions: List<String> = emptyList(),
        isNotDetermined: Boolean = false
    ) {
        callback?.onError(
            QXBridgeError.noPermission(
                message,
                mapOf(
                    "deniedPermissions" to deniedPermissions,
                    "isAuthorized" to false,
                    "isDenied" to !isNotDetermined,
                    "isNotDetermined" to isNotDetermined
                )
            )
        )
    }

    private fun requestBluetoothPermission(callback: IBridgeCallback?) {
        val activity = currentActivity?.get() ?: run {
            sendFailCallback(callback, QXBleErrorCode.PERIPHERAL_NIL, "当前Activity为空")
            return
        }

        if (checkBlePermissions(activity)) {
            sendSuccessCallback(callback, null, "蓝牙权限已授权")
            return
        }

        requestBlePermissions(activity, callback, initAfterGranted = false)
    }

    fun getBlePermissions(): Array<String> {
        val permissions = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            permissions.add(Manifest.permission.BLUETOOTH)
            permissions.add(Manifest.permission.BLUETOOTH_ADMIN)
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return permissions.toTypedArray()
    }

    private fun checkBlePermissions(activity: Activity): Boolean {
        val permissions = getBlePermissions()
        return permissions.all {
            ContextCompat.checkSelfPermission(activity, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun hasRequestedBlePermissions(activity: Activity): Boolean {
        return activity.getSharedPreferences(BLE_PERMISSION_PREFS, Activity.MODE_PRIVATE)
            .getBoolean(KEY_BLE_PERMISSION_REQUESTED, false)
    }

    private fun markBlePermissionsRequested(activity: Activity) {
        activity.getSharedPreferences(BLE_PERMISSION_PREFS, Activity.MODE_PRIVATE)
            .edit(commit = false) {
                putBoolean(KEY_BLE_PERMISSION_REQUESTED, true)
            }
    }

    private fun requestBlePermissions(
        activity: Activity,
        callback: IBridgeCallback?,
        initAfterGranted: Boolean = true
    ) {
        ClosureRegistry.register("onRequestPermissionsResult", object : IBridgeCallback {
            override fun onSuccess(result: Any?) {
                try {
                    val resultStr = result?.toString() ?: ""
                    val json = JSONObject(resultStr)
                    val requestCode = json.getInt("requestCode")
                    if (requestCode != REQUEST_CODE_BLE_PERMISSIONS) return
                    val permissions = json.getJSONArray("permissions")
                    val grantResults = json.getJSONArray("grantResults")
                    val deniedPermissions = mutableListOf<String>()
                    for (i in 0 until grantResults.length()) {
                        if (grantResults.getInt(i) != PackageManager.PERMISSION_GRANTED) {
                            deniedPermissions.add(permissions.getString(i))
                        }
                    }
                    if (deniedPermissions.isNotEmpty()) {
                        Toast.makeText(activity, "蓝牙权限被拒绝", Toast.LENGTH_SHORT).show()
                        sendBluetoothPermissionDenied(callback, "蓝牙权限被拒绝", deniedPermissions)
                    } else {
                        if (initAfterGranted) {
                            initBle(callback)
                        } else {
                            sendSuccessCallback(callback, null, "蓝牙权限已授权")
                        }
                    }
                } catch (e: Exception) {
                    sendFailCallback(callback, QXBleErrorCode.UNKNOWN_ERROR, "权限回调解析失败: ${e.message}")
                }
            }
            override fun onError(errMsg: String?) {
                sendFailCallback(callback, QXBleErrorCode.UNKNOWN_ERROR, "权限请求失败: $errMsg")
            }
        })

        val permissions = getBlePermissions()
        markBlePermissionsRequested(activity)
        ActivityCompat.requestPermissions(activity, permissions, REQUEST_CODE_BLE_PERMISSIONS)
    }

    private fun checkBluetoothEnable(activity: Activity) {
        val bluetoothAdapter = BluetoothAdapter.getDefaultAdapter()
        if (bluetoothAdapter != null && hasConnectPermission(activity) && !bluetoothAdapter.isEnabled) {
            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
            ActivityCompat.startActivityForResult(activity, intent, REQUEST_ENABLE_BT, null)
        }
    }

    /**
     * 发送成功回调
     */
    private fun sendSuccessCallback(callback: IBridgeCallback?, data: JSONObject?, message: String) {
        callback ?: return
        val result = JSONObject().apply {
            put("code", QXBleErrorCode.SUCCESS.code)
            put("message", message)
            put("data", data ?: JSONObject())
        }
        callback.onSuccess(result)
    }

    /**
     * 发送失败回调
     */
    private fun sendFailCallback(callback: IBridgeCallback?, errorCode: QXBleErrorCode, customMessage: String?) {
        callback ?: return
        val result = JSONObject().apply {
            put("code", errorCode.code)
            put("message", customMessage ?: errorCode.message)
            put("data", JSONObject())
        }
        Log.d(NAME, result.toString())
        callback.onError(result.toString())
    }

    /**
     * 格式化特征数据
     */
    private fun formatGattCharacteristics(services: List<BluetoothGattService>?): JSONArray {
        val characteristicsArray = JSONArray()
        services?.forEach { service ->
            val serviceId = service.uuid.toString()
            service.characteristics.forEach characteristicLoop@ { characteristic ->
                try {
                    val properties = QXBleUtils.formatCharacteristicProperties(characteristic.properties)
                    val charJson = JSONObject().apply {
                        put("serviceId", serviceId)
                        put("characteristicId", characteristic.uuid.toString())
                        put("properties", properties)
                        put("isNotifying", false) // Android需要单独跟踪通知状态
                    }
                    characteristicsArray.put(charJson)
                } catch (e: Exception) {
                    Log.w("BLE", "特征${characteristic.uuid}格式化失败：${e.message}")
                    return@characteristicLoop
                }
            }
        }
        return characteristicsArray
    }

    /**
     * 请求更大的MTU
     * @param deviceId 设备MAC地址
     * @param requestedMtu 请求的MTU大小
     * @param callback 回调
     */
    private fun requestMtu(deviceId: String, requestedMtu: Int = 255, callback: IBridgeCallback?) {
        try {
            ble?.setMTU(deviceId, requestedMtu, object : cn.com.heaton.blelibrary.ble.callback.BleMtuCallback<BleDevice>() {
                override fun onMtuChanged(device: BleDevice?, mtu: Int, status: Int) {
                    if (status == 0) { // GATT_SUCCESS
                        Log.d(NAME, "MTU协商成功: $mtu")
                        sendSuccessCallback(
                            callback,
                            JSONObject().apply {
                                put("deviceId", deviceId)
                                put("requestedMtu", requestedMtu)
                                put("actualMtu", mtu)
                            },
                            "MTU协商成功，实际大小: ${mtu}字节"
                        )
                    } else {
                        Log.e(NAME, "MTU协商失败，状态码: $status")
                        sendFailCallback(callback, QXBleErrorCode.SYSTEM_ERROR, "MTU协商失败，状态码: $status")
                    }
                }
            })

            Log.d(NAME, "MTU请求已发送，请求大小: $requestedMtu")
        } catch (e: Exception) {
            sendFailCallback(callback, QXBleErrorCode.UNKNOWN_ERROR, "MTU请求异常: ${e.message}")
            Log.e(NAME, "MTU请求异常", e)
        }
    }

    fun onDestroy() {
        scannedDevices.clear()
        scannedDevicesInfo.clear()
        systemKnownDevicesInfo.clear()
        currentActivity?.clear()
    }
}
