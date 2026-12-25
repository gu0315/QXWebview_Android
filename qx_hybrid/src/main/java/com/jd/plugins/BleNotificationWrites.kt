package com.jd.plugins

import android.Manifest
import android.os.Build
import cn.com.heaton.blelibrary.ble.BleStates
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

internal fun bleConnectPermission(sdk: Int): String =
    if (sdk >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_CONNECT
    else Manifest.permission.BLUETOOTH

// 133 等快速失败（2031/2032）最多连 4 次；超时等其他错误最多 2 次，避免 H5 等待过久。
internal fun canRetryBleConnect(attempt: Int, errorCode: Int): Boolean {
    val fastFailure = errorCode == BleStates.ConnectFailed || errorCode == BleStates.ConnectError
    return attempt < if (fastFailure) 4 else 2
}

// Android-BLE 的描述符失败回调只有设备和状态码，每台设备只允许一个在途写入。
internal class BleNotificationWrites<T : Any> {
    private val pending = ConcurrentHashMap<String, Request>()

    inner class Request(
        private val address: String,
        val descriptor: T,
        complete: (Int) -> Unit
    ) {
        private val callback = AtomicReference<((Int) -> Unit)?>(complete)

        // 超时只结束 JS 请求。底层写入无法取消，等结果或断开后才放行同设备的新请求。
        fun timeout(status: Int) {
            callback.getAndSet(null)?.invoke(status)
        }

        fun finish(status: Int) {
            val result = callback.getAndSet(null)
            pending.remove(address, this)
            result?.invoke(status)
        }
    }

    fun begin(address: String, descriptor: T, complete: (Int) -> Unit): Request? {
        val request = Request(address, descriptor, complete)
        return if (pending.putIfAbsent(address, request) == null) request else null
    }

    fun isPending(address: String) = pending.containsKey(address)

    fun succeeded(address: String, descriptor: T) {
        pending[address]?.takeIf { it.descriptor === descriptor }?.finish(0)
    }

    fun failed(address: String, status: Int) {
        pending[address]?.finish(status)
    }
}
